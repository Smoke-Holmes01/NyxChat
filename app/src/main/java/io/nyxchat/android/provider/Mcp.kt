package io.nyxchat.android

import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource

@Serializable
data class McpTool(val name: String, val description: String, val schema: JsonObject,
    val enabled: Boolean = false, val approve: Boolean = true)

@Serializable
data class McpServer(
    val name: String, val url: String, val legacy: Boolean = false, val headers: String = "",
    val tools: List<McpTool> = emptyList(), val id: String = uid(), val enabled: Boolean = true,
    val loginId: String? = null,
) {
    val binding get() = "mcp:$id:$url"
    fun address(): HttpUrl {
        val address = url.toHttpUrlOrNull() ?: throw Problem("MCP 地址无效")
        if ((!address.isHttps && address.host !in setOf("127.0.0.1", "localhost", "::1")) ||
            address.fragment != null || address.query != null || address.username.isNotEmpty() ||
            address.password.isNotEmpty() || url.length > 2048)
            throw Problem("请使用 HTTPS 地址，认证信息放在请求头内")
        return address
    }

    fun withoutLogin(): McpServer = if (loginId == null) this else copy(
        loginId = null, enabled = false, tools = tools.map { it.copy(enabled = false, approve = true) })

    fun credentials(export: Boolean): McpServer {
        if (loginId != null) {
            if (!export) throw Problem("备份不能携带本机 OAuth 授权")
            return withoutLogin()
        }
        if (headers.isEmpty()) return this
        val plain = if (export) Vault.open(headers, binding) else headers
        validateHeaders(plain)
        return copy(headers = if (export) plain else Vault.seal(plain, binding))
    }

    fun catalog() = if (!enabled) emptyList() else tools.mapIndexedNotNull { index, tool ->
        if (!tool.enabled) null else {
            val tag = tool.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32)
            McpEntry(this, tool, ToolSpec("mcp_${id.take(12)}_${index}_$tag", "$name · ${tool.name} ${tool.description}", tool.schema))
        }
    }
}

internal fun McpServer.refreshed(found: List<McpTool>): McpServer {
    val known = tools.associateBy { it.name }
    return copy(tools = found.map {
        val fresh = it.copy(enabled = false, approve = true)
        known[it.name]?.takeIf { old -> old.copy(enabled = false, approve = true) == fresh } ?: fresh
    })
}

internal fun List<McpServer>.replaceServer(old: McpServer, edit: (McpServer) -> McpServer): List<McpServer> {
    if (old !in this) throw Problem("服务配置已变更，请核对后重试")
    return map { if (it == old) edit(it) else it }
}

data class McpEntry(val server: McpServer, val tool: McpTool, val spec: ToolSpec)
fun Assistant.servers(): List<McpServer> = mcp?.let { Json.decodeFromString<List<McpServer>>(it) }.orEmpty()
fun Assistant.catalog() = servers().flatMap { it.catalog() }
fun Assistant.servers(value: List<McpServer>): Assistant {
    if (value.size > 20 || value.distinctBy { it.id }.size != value.size || value.distinctBy { it.name }.size != value.size)
        throw Problem("服务器重名或超过 20 个")
    for (s in value) {
        s.address()
        if (s.loginId != null && (s.headers.isNotEmpty() || !s.address().isHttps ||
            !s.loginId.matches(Regex("[0-9a-f-]{36}")))) throw Problem("MCP 授权配置无效")
        if (!s.id.matches(Regex("[A-Za-z0-9_-]{1,64}")) || s.name.isBlank() || s.name.length > 60 ||
            s.tools.size > 150 || s.tools.distinctBy { it.name }.size != s.tools.size ||
            s.tools.any { it.name.length !in 1..128 || it.description.length > 15000 })
            throw Problem("MCP 名称、工具数量或描述无效")
    }
    val data = if (value.isEmpty()) null else Json.encodeToString(value)
    if ((data?.length ?: 0) > 250000) throw Problem("MCP 配置过大，请减少工具或服务器数量")
    return copy(mcp = data)
}

private fun validateHeaders(text: String): Map<String, String> {
    if (text.isBlank()) return emptyMap()
    if (text.length > 12000) throw Problem("MCP 请求头过长")
    val map = Json.decodeFromString<Map<String, String>>(text)
    if (map.keys.distinctBy { it.lowercase() }.size != map.size) throw Problem("MCP 请求头名称重复")
    for ((name, value) in map) {
        if (!name.matches(Regex("[A-Za-z][A-Za-z0-9_-]{0,79}")) ||
            name.lowercase() in setOf("host", "content-length", "transfer-encoding", "connection",
                "mcp-session-id", "mcp-protocol-version", "accept", "content-type", "proxy-authorization") ||
            value.any { it.code !in 32..126 }) throw Problem("MCP 请求头格式无效或与保留字段冲突")
    }
    return map
}

fun parseServers(text: String): List<McpServer> {
    if (text.length > 100000) throw Problem("配置过长")
    val root = Json.parseToJsonElement(text).jsonObject
    val rows = root.obj("mcpServers") ?: root
    if (rows.size !in 1..20) throw Problem("请输入 1 至 20 项服务配置")
    return rows.map { (name, data) ->
        val entry = data.jsonObject
        val url = entry.string("url") ?: throw Problem("只接受带 url 的 HTTP 或 SSE 服务配置")
        val type = entry.string("type") ?: entry.string("transport") ?: "http"
        if (type.lowercase() !in listOf("streamablehttp","streamable-http","http","sse"))
            throw Problem("暂不支持此传输方式")
        val headers = entry["headers"]
        if (headers != null && headers !is JsonObject) throw Problem("MCP 请求头必须是 JSON 对象")
        val raw = headers?.takeIf { it != JsonObject(emptyMap()) }?.toString().orEmpty()
        McpServer(name, url, type.equals("sse", true), raw).also { it.address(); validateHeaders(raw) }
    }.also { Assistant().servers(it) }
}

private fun BufferedSource.nextEvent(): Pair<String, String> {
    var type = "message"
    val parts = StringBuilder()
    while (true) {
        val line = readUtf8LineStrict(1048576L)
        if (line.isBlank()) {
            if (parts.isNotEmpty()) return type to parts.toString().trim()
            type = "message"
        } else if (line.startsWith("event:")) type = line.substringAfter(':').trim()
        else if (line.startsWith("data:")) {
            parts.appendLine(line.substringAfter(':').trimStart())
            if (parts.length > 1048576) throw Problem("MCP 事件过大")
        }
    }
}

private fun BufferedSource.receive(id: Int): JsonObject {
    repeat(200) {
        val (type, data) = nextEvent()
        if (type == "message") {
            val obj = Json.parseToJsonElement(data).jsonObject
            if (obj.string("id") == id.toString() && obj["method"] == null) return obj
        }
    }
    throw Problem("MCP 服务未返回对应结果")
}

private class McpConnection(val api: OpenAI, val server: McpServer, val access: McpAccess?) {
    private var url = server.address()
    private val headers = validateHeaders(Vault.open(server.headers, server.binding))
    private var version = if (server.legacy) "2024-11-05" else "2025-11-25"
    private var session: String? = null
    private var events: BufferedSource? = null
    private var counter = 0

    private suspend fun request() = Request.Builder().url(url).apply {
        if (server.loginId != null) {
            val token = access?.bearer(server, url) ?: throw Problem("MCP 需要授权，请返回助手设置")
            header("Authorization", "Bearer $token")
        }
        headers.forEach { (name, value) -> header(name, value) }
        header("Accept", "application/json, text/event-stream")
        session?.let { header("Mcp-Session-Id", it) }
    }

    private suspend fun inspect(response: Response) {
        if (access == null) return
        if (response.code == 401) {
            response.request.header("Authorization")?.removePrefix("Bearer ")?.let { access.invalidate(it) }
            throw Problem("MCP 授权失效，未自动重复请求。请重试或重新登录")
        }
        if (response.code == 403) throw Problem("MCP 权限不足，请核对账号和授权范围")
    }

    private suspend fun rpc(method: String, params: JsonObject, notify: Boolean = false): JsonObject {
        val id = ++counter
        val body = buildJsonObject {
            put("jsonrpc","2.0")
            if (!notify) put("id", id)
            put("method", method)
            put("params", params)
        }
        val post = request()
        if (id > 1 && !server.legacy) post.header("MCP-Protocol-Version", version)
        val req = post.post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val result = api.perform(req, inspect = ::inspect, responseHeaders = { h ->
            if (id == 1 && !server.legacy) session = h["Mcp-Session-Id"]
        }) { response ->
            when {
                notify || server.legacy -> null
                response.contentType()?.subtype == "event-stream" -> response.source().receive(id)
                response.source().request(1048577) -> throw Problem("MCP 响应过大")
                else -> Json.parseToJsonElement(response.string()).jsonObject
            }
        }
        if (notify) return buildJsonObject {}
        val reply = result ?: events?.receive(id) ?: throw Problem("MCP 响应缺失")
        if (reply.string("id") != id.toString() || reply.string("jsonrpc") != "2.0" || reply.obj("error") != null)
            throw Problem("MCP 请求失败，请核对服务器与参数")
        return reply.obj("result") ?: throw Problem("MCP 返回格式异常")
    }

    private suspend fun initialize() {
        val info = rpc("initialize", buildJsonObject {
            put("protocolVersion", version)
            putJsonObject("capabilities") {}
            putJsonObject("clientInfo") { put("name","NyxChat"); put("version", BuildConfig.VERSION_NAME) }
        })
        version = info.string("protocolVersion")?.takeIf {
            it in setOf("2024-11-05","2025-03-26","2025-06-18","2025-11-25")
        } ?: throw Problem("暂不支持服务器协商的 MCP 版本")
        rpc("notifications/initialized", buildJsonObject {}, true)
    }

    suspend fun <T> use(block: suspend McpConnection.() -> T): T = withContext(Dispatchers.IO) {
        withTimeoutOrNull(90000) {
            if (!server.legacy) {
                initialize()
                block()
            } else api.perform(request().header("Accept","text/event-stream").build(), inspect = ::inspect) { response ->
                val stream = response.source()
                val (type, data) = stream.nextEvent()
                val address = url.resolve(data)
                if (type != "endpoint" || address == null || address.scheme != url.scheme || address.host != url.host ||
                    address.port != url.port || address.username.isNotEmpty() || address.password.isNotEmpty())
                    throw Problem("SSE 服务的消息地址必须与服务器同源")
                url = address
                events = stream
                initialize()
                block()
            }
        } ?: throw Problem("MCP 请求超时")
    }

    suspend fun list(): List<McpTool> {
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        repeat(15) {
            val page = rpc("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            val entries = page.array("tools") ?: throw Problem("服务器没有工具列表")
            for (item in entries) {
                val obj = item.jsonObject
                // Some legacy SSE servers omit inputSchema for tools with no arguments.
                val schema = when (val input = obj["inputSchema"]) {
                    null -> buildJsonObject {
                        put("type", "object")
                        putJsonObject("properties") {}
                        put("additionalProperties", false)
                    }
                    is JsonObject -> input
                    else -> throw Problem("工具参数定义无效")
                }
                tools.add(McpTool(obj.textArgument("name"), obj.string("description").orEmpty(), schema))
                if (tools.size > 150) throw Problem("单个服务最多支持 150 个工具")
            }
            cursor = page.string("nextCursor")?.takeIf { it.isNotBlank() } ?: return tools
        }
        throw Problem("工具列表页数过多")
    }

    suspend fun invoke(tool: McpTool, args: JsonObject): String {
        val result = rpc("tools/call", buildJsonObject { put("name", tool.name); put("arguments", args) })
        if (result.string("isError") == "true") throw Problem("MCP 工具报告执行失败")
        return result.obj("structuredContent")?.toString() ?: result.array("content").orEmpty()
            .mapNotNull { it.jsonObject.string("text") }.joinToString("\n").ifBlank { "工具未返回文本" }
    }
}

internal suspend fun OpenAI.discover(server: McpServer, access: McpAccess? = null) = McpConnection(this, server, access).use { list() }
internal suspend fun OpenAI.invoke(entry: McpEntry, input: JsonObject, access: McpAccess? = null) = McpConnection(this, entry.server, access).use { invoke(entry.tool, input) }

