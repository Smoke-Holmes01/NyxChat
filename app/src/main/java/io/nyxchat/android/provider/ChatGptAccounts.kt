package io.nyxchat.android

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

@Serializable
private class Grant(val access: String, val refresh: String?, val identity: String,
    val scope: String, val expires: Long, val earliest: Long)

@Serializable
private class Registration(val client: String, val subject: String, val email: String?, val grant: Grant? = null, val paused: Boolean = false) {
    fun seal(id: String) = ChatGptLogin(id, Vault.seal(Json.encodeToString(this), "chatgpt:$id"))
}

private fun ChatGptLogin.read(): Registration =
    Json.decodeFromString(Vault.open(sealed, "chatgpt:$id"))

internal class PlanProfile(val email: String?, val connected: Boolean, val paused: Boolean)
internal fun ChatGptLogin.profile() = read().let { PlanProfile(it.email, it.grant != null, it.paused) }
internal class PlanRequest(val provider: String, val revision: String)
private class InvalidGrant : Exception()
private class Unavailable : IOException()

internal class ChatGptAccounts(context: Context, private val db: NyxDatabase, private val api: OpenAI) {
    private val dao = db.store()
    private val preferences = context.getSharedPreferences("chatgpt-host", Context.MODE_PRIVATE)
    private val host by lazy {
        preferences.getString("host", null) ?: "urn:uuid:${uid()}".also {
            if (!preferences.edit().putString("host", it).commit()) throw Problem("无法保存本机标识")
        }
    }
    private val locks = ConcurrentHashMap<String, Mutex>()
    private fun lock(id: String) = locks.computeIfAbsent(id) { Mutex() }
    private val active = ConcurrentHashMap<Call, String>()
    private fun seconds() = System.currentTimeMillis() / 1000

    // Register before checking the revision so a concurrent sign-out cannot miss the call.
    fun start(call: Call, tag: PlanRequest) {
        active[call] = tag.provider
        if (dao.chatGptLogin(tag.provider)?.sealed != tag.revision) throw Problem("ChatGPT 授权已更新，请重试")
    }

    fun finish(call: Call) { active.remove(call) }

    fun pause(tag: PlanRequest) {
        db.runInTransaction {
            val record = dao.chatGptLogin(tag.provider)
            if (record != null && record.sealed == tag.revision) {
                val user = record.read()
                dao.saveChatGpt(Registration(user.client, user.subject, user.email, user.grant, true).seal(record.id))
            }
        }
    }

    suspend fun resume(id: String) = withContext(Dispatchers.IO) {
        lock(id).withLock {
            val record = dao.chatGptLogin(id) ?: return@withLock
            val user = record.read()
            if (user.paused) replace(record, Registration(user.client, user.subject, user.email, user.grant))
        }
    }

    private suspend fun exchange(request: Request, revoke: Boolean = false): JsonObject =
        api.perform(request, inspect = { response ->
            if (response.code >= 500) throw Unavailable()
            if (response.code != 200) {
                val error = runCatching { Json.parseToJsonElement(response.peekBody(8192).string()).jsonObject }.getOrNull()
                val kind = error?.obj("error")?.string("code") ?: error?.string("error") ?: error?.string("code")
                if (kind in setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
                        "refresh_token_invalidated", "refresh_token_reused")) throw InvalidGrant()
                throw Problem("ChatGPT 授权失败（${response.code}），请检查套餐和授权状态")
            }
        }) {
            if (revoke) return@perform JsonObject(emptyMap())
            if (it.source().request(262145)) throw Problem("ChatGPT 身份响应过大")
            Json.parseToJsonElement(it.string()).jsonObject
        }

    private suspend fun discovery(): JsonObject {
        val config = exchange(Request.Builder().url("$OPENAI_ISSUER/.well-known/openid-configuration").build())
        if (config.string("issuer") != OPENAI_ISSUER) throw Problem("ChatGPT 身份服务地址异常")
        return config
    }

    private suspend fun tokens(client: String, old: Registration?, attempt: ChatGptAttempt? = null,
        code: String? = null): Registration {
        val previous = old?.grant
        val form = FormBody.Builder().add("client_id", client).add("resource", GPT_RESOURCE).apply {
            if (attempt != null) {
                add("grant_type", "authorization_code")
                add("code", checkNotNull(code))
                add("code_verifier", attempt.verifier)
                add("redirect_uri", attempt.redirect)
            } else {
                add("grant_type", "refresh_token")
                add("refresh_token", previous?.refresh ?: throw InvalidGrant())
            }
        }.build()
        val now = seconds()
        val json = exchange(Request.Builder().url("$OPENAI_ISSUER/api/accounts/oauth/token").post(form).build())
        val jwt = json.string("id_token")
        val identity = if (jwt != null) {
            val keys = discovery().string("jwks_uri")
            if (keys != "$OPENAI_ISSUER/.well-known/jwks.json") throw Problem("ChatGPT 签名服务地址异常")
            verifiedChatGptIdentity(jwt, exchange(Request.Builder().url(keys).build()), client, attempt?.nonce, seconds())
        } else null
        if (attempt != null && identity == null) throw Problem("缺少 ChatGPT 身份信息")
        val subject = identity?.string("sub") ?: old?.subject ?: throw InvalidGrant()
        if (old != null && (old.subject != subject || old.client != client))
            throw Problem("登录账号与原授权不匹配，请添加独立账号")
        val email = identity?.string("email") ?: old?.email
        val scope = json.string("scope") ?: previous?.scope?.takeIf { attempt == null }.orEmpty()
        if ("chatgpt.tokens.use.direct" !in scope.split(' ')) return Registration(client, subject, email)
        val access = json.string("access_token")
        val lifetime = json.string("expires_in")?.toLongOrNull()
        if (access.isNullOrBlank() || lifetime == null || lifetime !in 1..86400 ||
            !json.string("token_type").equals("Bearer", true)) throw Problem("ChatGPT 授权信息不完整，请重新登录")
        val earliest = json.string("earliest_refresh_at")?.toLongOrNull() ?: 0L
        return Registration(client, subject, email, Grant(access, json.string("refresh_token")?.takeIf { it.isNotBlank() },
            jwt ?: checkNotNull(previous).identity, scope, now + lifetime, earliest))
    }

    suspend fun signIn(existing: Provider?, browser: suspend (String) -> Unit): Provider = withContext(Dispatchers.IO) {
        val id = existing?.id ?: uid()
        val before = dao.chatGptLogin(id)
        val account = before?.read()
        val profile = try {
            browserGrant(host, account?.client, account?.grant?.identity, browser) { attempt, client, code ->
                tokens(client, account, attempt, code)
            }
        } catch (_: InvalidGrant) { throw Problem("ChatGPT 授权码已失效，请重新登录") }
        val provider = existing ?: Provider(id = id, name = "ChatGPT · ${id.take(8)}").switchTo(Protocol.CHATGPT)
        require(provider.protocol == Protocol.CHATGPT)
        provider.validateProtocol()
        val next = provider.copy(enabled = profile.grant != null)
        lock(id).withLock {
            db.runInTransaction {
                if (dao.provider(id) != existing || dao.chatGptLogin(id) != before)
                    throw Problem("登录期间账号已变更，请重试")
                if (dao.chatGptLogins().any { it.id != id && it.read().client == profile.client })
                    throw Problem("该 ChatGPT 授权已保存在其他账号中")
                dao.put(next)
                dao.saveChatGpt(profile.seal(id))
            }
        }
        if (profile.grant == null) throw Problem("已关联账号，尚未允许使用 ChatGPT 套餐，请重新授权")
        next
    }

    private fun replace(before: ChatGptLogin, next: Registration): ChatGptLogin {
        val record = next.seal(before.id)
        db.runInTransaction {
            if (dao.chatGptLogin(before.id) != before) throw Problem("账号已变更，请重试")
            dao.saveChatGpt(record)
        }
        return record
    }

    suspend fun authorize(provider: Provider, url: HttpUrl): Request.Builder = withContext(Dispatchers.IO) {
        provider.validateProtocol()
        if (url.toString() !in setOf("$GPT_RESOURCE/models", "$GPT_RESOURCE/responses"))
            throw Problem("ChatGPT 只能访问官方模型与对话接口")
        lock(provider.id).withLock {
            val login = dao.chatGptLogin(provider.id) ?: throw Problem("请先在服务商设置登录 ChatGPT")
            val profile = login.read()
            if (profile.paused) throw Problem("已暂停 ChatGPT 请求，请查看 Manage usage 后在服务商设置恢复")
            val grant = profile.grant ?: throw Problem("请重新授权 ChatGPT 套餐")
            var revision = login
            val now = seconds()
            val access = when {
                now + 60 < grant.expires -> grant.access
                now < grant.expires && (grant.refresh == null || now < grant.earliest) -> grant.access
                now < grant.earliest -> throw Problem("尚不能续期，请检查设备时间")
                else -> {
                    val next = try { tokens(profile.client, profile) } catch (_: InvalidGrant) {
                        replace(login, Registration(profile.client, profile.subject, profile.email))
                        throw Problem("ChatGPT 授权过期，请重新登录")
                    }
                    revision = replace(login, next)
                    next.grant?.access ?: throw Problem("请重新授权 ChatGPT 套餐")
                }
            }
            Request.Builder().url(url).header("Authorization", "Bearer $access")
                .tag(PlanRequest::class.java, PlanRequest(provider.id, revision.sealed))
        }
    }

    private suspend fun revoke(profile: Registration): Boolean {
        val refresh = profile.grant?.refresh ?: return true
        val body = FormBody.Builder().add("client_id", profile.client).add("token", refresh)
            .add("token_type_hint", "refresh_token").build()
        repeat(2) { index ->
            try {
                val endpoint = discovery().string("revocation_endpoint")
                if (endpoint != "$OPENAI_ISSUER/api/accounts/oauth/revoke") return false
                exchange(Request.Builder().url(endpoint).post(body).build(), revoke = true)
                return true
            } catch (_: IOException) {
                if (index == 0) delay(750)
            }
        }
        return false
    }

    suspend fun signOut(id: String): Boolean = withContext(Dispatchers.IO + NonCancellable) {
        lock(id).withLock {
            active.forEach { (call, owner) -> if (owner == id) call.cancel() }
            val saved = dao.chatGptLogin(id) ?: return@withLock true
            val profile = saved.read()
            val confirmed = try { withTimeoutOrNull(18000) { revoke(profile) } == true } catch (_: Exception) { false }
            db.runInTransaction {
                replace(saved, Registration(profile.client, profile.subject, profile.email))
                dao.provider(id)?.let { dao.put(it.copy(enabled = false)) }
            }
            confirmed
        }
    }
}
