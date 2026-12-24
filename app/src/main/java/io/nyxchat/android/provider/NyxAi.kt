package io.nyxchat.android

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal const val NYX_BASE = "https://api.awesomenyx.online"
internal const val NYX_PREFIX = "nyxai-"
internal val Provider.managedNyx get() = id.startsWith(NYX_PREFIX)

internal class NyxAi(private val app: NyxApp, private val api: OpenAI) {
    private val store = app.getSharedPreferences("nyxai_login", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val dao get() = app.db.store()
    val account get() = store.getString("name", null)
    private val owner get() = store.getLong("uid", 0L)
    private fun token(): String {
        val value = Vault.open(store.getString("session", "").orEmpty(), "nyxai:session:$owner")
        return value.ifBlank { throw Problem("请在侧栏个人资料中登录 NyxAI") }
    }

    suspend fun authorize(p: Provider, url: HttpUrl): Request.Builder = withContext(Dispatchers.IO) {
        val userId = owner
        if (p.protocol != Protocol.CHAT || p.base != "$NYX_BASE/v1" ||
            !p.id.startsWith("$NYX_PREFIX$userId-") || url.toString() !in setOf("$NYX_BASE/v1/chat/completions", "$NYX_BASE/v1/models",
                "$NYX_BASE/v1/images/generations", "$NYX_BASE/v1/images/edits"))
            throw Problem("NyxAI 登录账号或服务地址不匹配，请刷新模型")
        val session = token()
        if (owner != userId) throw Problem("NyxAI 账号已切换，请重新选择模型")
        Request.Builder().url(url).header("Authorization", "Bearer $session")
    }

    private suspend fun request(path: String, data: JSONObject? = null, bearer: String? = null): JSONObject {
        val req = Request.Builder().url(NYX_BASE + path)
        if (bearer != null) req.header("Authorization", "Bearer $bearer")
        if (data != null) req.post(data.toString().toRequestBody("application/json".toMediaType()))
        return api.perform(req.build(), inspect = { response ->
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(response.peekBody(4096).string()).getJSONObject("error").getString("message") }.getOrNull()
                throw Problem(message ?: "NyxAI 服务错误（${response.code}）")
            }
        }) {
            if (it.source().request(8_388_609)) throw Problem("NyxAI 模型列表过大")
            JSONObject(it.string())
        }
    }

    suspend fun login(name: String, password: String, register: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            val user = name.trim()
            val auth = request(if (register) "/register" else "/login", JSONObject().put("name",user).put("password",password))
            val id = auth.getLong("id")
            val sealed = Vault.seal(auth.getString("token"), "nyxai:session:$id")
            val changed = owner != 0L && owner != id
            check(store.edit().putString("name", user).putLong("uid", id).putString("session", sealed).commit())
            changed
        }
    }

    suspend fun setEnabled(enabled: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            withContext(app.engine.serial) {
                app.db.runInTransaction {
                    dao.allProviders().filter { it.managedNyx }.forEach { dao.put(it.copy(enabled = enabled)) }
                }
                store.edit { putBoolean("enabled", enabled) }
            }
        }
    }

    suspend fun refresh(): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            if (account == null) return@withLock 0
            app.modelsDev.awaitLocalLoaded()
            val list = request("/v1/models", bearer = token()).getJSONArray("data")
            val incoming = List(list.length()) { i ->
                val item = list.getJSONObject(i)
                val provider = "$NYX_PREFIX$owner-${item.getLong("channel")}"
                val remote = item.getString("id")
                Model(id = "$provider-$remote", provider = provider, remote = remote, alias = item.getString("name"))
                    .withNyxCapabilities(item.getString("remote"))
            }
            sync(incoming)
            incoming.size
        }
    }

    private suspend fun sync(incoming: List<Model>) = withContext(app.engine.serial) {
        val enabled = store.getBoolean("enabled", true)
        val ids = incoming.map { it.id }.toSet()
        val channels = incoming.map { it.provider }.distinct()
        app.db.runInTransaction {
            val old = dao.allModels().filter { it.provider.startsWith(NYX_PREFIX) }.associateBy { it.id }
            old.keys.filterNot { it in ids }.forEach { dao.removeModel(it) }
            dao.allProviders().filter { it.managedNyx && it.id !in channels }.forEach { dao.removeProvider(it.id) }
            channels.forEach { id ->
                val p = Provider(id = id, enabled = enabled, name = if (channels.size == 1) "NyxAI" else "NyxAI · 渠道 ${id.substringAfterLast('-')}", base = "$NYX_BASE/v1")
                if (dao.provider(id) != p) dao.put(p)
            }
            incoming.forEach { model ->
                val previous = old[model.id]
                val next = previous?.copy(
                    alias = model.alias,
                    kind = if (model.kind != ModelKind.CHAT) model.kind else (previous.kind ?: model.kind),
                    window = previous.window.takeIf { it > 0 } ?: model.window,
                    autoVision = model.autoVision,
                    autoReasoning = model.autoReasoning,
                    autoTools = model.autoTools,
                    autoAudio = model.autoAudio,
                    autoVideo = model.autoVideo,
                ) ?: model
                if (previous != next) dao.put(next)
            }
        }
        app.edit { opts ->
            val selected = opts.global
            if (selected == null || (selected.startsWith(NYX_PREFIX) && incoming.none { it.id == selected && it.chatCandidate() }))
                opts.copy(global = incoming.firstOrNull { it.chatCandidate() }?.id?.takeIf { enabled })
            else opts
        }
    }

    suspend fun logout(): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val previous = runCatching { token() }.getOrNull()
            check(store.edit().remove("name").remove("session").commit())
            withContext(NonCancellable) { sync(emptyList()) }
            previous != null && runCatching { withTimeout(8000) { request("/logout", JSONObject(), previous) } }.isSuccess
        }
    }
}
