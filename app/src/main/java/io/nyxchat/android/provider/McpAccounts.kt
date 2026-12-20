package io.nyxchat.android

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import java.util.concurrent.Callable

internal class McpAccess(
    private val accounts: McpAccounts,
    private val owner: String,
    private val server: McpServer,
) {
    suspend fun bearer(target: McpServer, url: HttpUrl): String {
        val base = server.address()
        if (target != server || !url.isHttps || url.host != base.host || url.port != base.port ||
            (!server.legacy && url != base) || url.fragment != null || url.username.isNotEmpty() || url.password.isNotEmpty())
            throw Problem("MCP 授权与目标地址不匹配")
        return accounts.token(owner, server)
    }
    suspend fun invalidate(bearer: String) = accounts.invalidate(owner, server, bearer)
}

internal fun McpServer.aad(owner: String, login: String) =
    "mcp-oauth:" + Json.encodeToString(listOf(owner, id, url, legacy.toString(), login))

internal class McpAccounts(private val db: NyxDatabase, private val api: OpenAI) {
    private val dao = db.store()
    private val refreshLocks = Array(16) { Mutex() }
    private fun lock(server: McpServer) = refreshLocks[server.loginId.hashCode() and 15]

    fun access(owner: String, server: McpServer) =
        if (server.loginId == null) null else McpAccess(this, owner, server)

    private fun requireOwner(owner: String, server: McpServer): Assistant {
        val current = dao.assistant(owner)
        if (current == null || server !in current.servers()) throw Problem("MCP 配置已变更，请重试")
        return current
    }

    fun connect(owner: String, server: McpServer, tokens: McpTokens): McpServer {
        checkResource(server, tokens)
        val id = uid()
        return db.runInTransaction(Callable {
            val current = requireOwner(owner, server)
            val shared = dao.assistant("main")?.servers()?.any { it.copy(enabled = server.enabled) == server } == true
            val key = if (shared) "main" else owner
            val row = McpLogin(id, key, Vault.seal(Json.encodeToString(tokens), server.aad(key, id)))
            val next = server.copy(loginId = id, tools = emptyList())
            dao.addLogin(row)
            val updated = current.servers(current.servers().map { if (it == server) next else it })
            if (shared) dao.publishExtensions(updated) else dao.put(updated)
            server.loginId?.let { dao.removeLogin(it, key) }
            next
        })
    }

    fun disconnect(owner: String, server: McpServer, remove: Boolean) {
        db.runInTransaction {
            val current = requireOwner(owner, server)
            val servers = current.servers().mapNotNull {
                when {
                    it != server -> it
                    remove -> null
                    else -> it.copy(loginId = null, enabled = false, tools = emptyList())
                }
            }
            val shared = dao.assistant("main")?.servers()?.any { it.copy(enabled = server.enabled) == server } == true
            if (shared) dao.publishExtensions(current.servers(servers), server.id) else dao.put(current.servers(servers))
            server.loginId?.let { dao.removeLogin(it, if (shared) "main" else owner) }
        }
    }

    private fun checkResource(server: McpServer, tokens: McpTokens) {
        val address = server.address()
        if (server.headers.isNotEmpty() || !address.isHttps ||
            (if (address.encodedPath == "/") address.toString().removeSuffix("/") else address.toString()) != tokens.resource)
            throw Problem("MCP OAuth 资源不匹配")
    }

    private fun read(owner: String, server: McpServer): Pair<McpLogin, McpTokens> {
        requireOwner(owner, server)
        val row = server.loginId?.let { id ->
            dao.login(id, owner) ?: dao.login(id, "main")?.takeIf {
                dao.assistant("main")?.servers()?.any { it.copy(enabled = server.enabled) == server } == true
            }
        } ?: throw Problem("MCP 授权已断开，请重新登录")
        val tokens = Json.decodeFromString<McpTokens>(Vault.open(row.sealed, server.aad(row.owner, row.id)))
        checkResource(server, tokens)
        return row to tokens
    }

    private fun save(row: McpLogin, server: McpServer, tokens: McpTokens) {
        val sealed = Vault.seal(Json.encodeToString(tokens), server.aad(row.owner, row.id))
        db.runInTransaction {
            if (dao.assistant(row.owner)?.servers()?.none { it.copy(enabled = server.enabled) == server } != false)
                throw Problem("MCP 授权已变更，请重试")
            if (dao.renewLogin(row.id, row.owner, row.sealed, sealed) != 1)
                throw Problem("MCP 授权已变更，请重试")
        }
    }

    suspend fun clientFor(owner: String, server: McpServer, issuer: String): String = withContext(Dispatchers.IO) {
        if (server.loginId == null) return@withContext ""
        val old = read(owner, server).second
        old.clientId.takeIf { old.issuer == issuer }.orEmpty()
    }

    suspend fun token(owner: String, server: McpServer): String = withContext(Dispatchers.IO) {
        lock(server).withLock {
            val (row, tokens) = read(owner, server)
            if (!tokens.needsRefresh(System.currentTimeMillis() / 1000)) return@withLock tokens.access
            val next = api.mcpRefresh(tokens)
            save(row, server, next)
            next.access
        }
    }

    suspend fun invalidate(owner: String, server: McpServer, rejected: String) = withContext(Dispatchers.IO) {
        lock(server).withLock {
            val (row, tokens) = read(owner, server)
            if (tokens.access == rejected) save(row, server, McpTokens(tokens.issuer, tokens.tokenUrl,
                tokens.clientId, tokens.resource, tokens.scope, "", tokens.refresh, 0, 0))
        }
    }
}

internal data class WaitingLogin(val owner: String, val serverId: String, val exchanging: Boolean)

// Accessed on the main thread. Never persist an authorization code, verifier or pending URI.
internal class McpSignIn(
    private val accounts: McpAccounts, private val api: OpenAI,
    private val scope: CoroutineScope, private val report: (String) -> Unit,
    private val serial: CoroutineDispatcher,
) {
    private class Pending(val owner: String, val server: McpServer, val attempt: McpAttempt) {
        val started = System.nanoTime()
    }

    private var pending: Pending? = null
    private var timer: Job? = null
    private var exchange: Job? = null
    val waiting = MutableStateFlow<WaitingLogin?>(null)

    fun start(owner: String, server: McpServer, attempt: McpAttempt, launch: (HttpUrl) -> Unit) {
        if (pending != null) throw Problem("请先完成或取消上一次 MCP 登录")
        val login = Pending(owner, server, attempt)
        pending = login
        waiting.value = WaitingLogin(owner, server.id, false)
        timer = scope.launch {
            delay(300_000)
            if (pending === login) {
                cancelLogin()
                report("MCP 登录超时，请重新发起")
            }
        }
        try { launch(attempt.browser()) }
        catch (_: Exception) {
            cancelLogin()
            throw Problem("没有可用的浏览器，请检查系统默认浏览器")
        }
    }

    fun cancelLogin() {
        timer?.cancel()
        exchange?.cancel()
        pending = null
        waiting.value = null
    }

    fun receive(url: String) {
        val login = pending ?: return report("未找到有效的 MCP 登录请求，请重新发起")
        if (waiting.value?.exchanging == true) return
        if (System.nanoTime() - login.started !in 0..300_000_000_000L) {
            cancelLogin()
            return report("MCP 登录已过期")
        }
        val code = try { login.attempt.callback(url) }
        catch (e: Problem) { cancelLogin(); return report(e.detail) }
        if (code == null) return report("MCP 回调与本次登录不匹配")
        waiting.value = WaitingLogin(login.owner, login.server.id, true)
        exchange = scope.launch {
            try {
                val tokens = api.mcpExchange(login.attempt, code)
                ensureActive()
                withContext(serial) { accounts.connect(login.owner, login.server, tokens) }
                report("MCP 已授权，请重新获取工具并逐项启用")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report(e.explain()) }
            finally {
                if (pending === login) {
                    pending = null
                    waiting.value = null
                    timer?.cancel()
                }
            }
        }
    }
}
