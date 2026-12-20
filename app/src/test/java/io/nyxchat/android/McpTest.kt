package io.nyxchat.android

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class McpTest {
    @Test fun previewKeepsTheWholeCharacterAndCountsTheNoticeAgainstTheLimit() {
        val full = "x".repeat(7998) + "📌"
        assertEquals(full, full.toolOutput())
        for (prefix in listOf("", "中")) {
            val raw = prefix + "📌".repeat(5000)
            val output = raw.toolOutput()
            assertTrue(output.length in 7999..8000)
            assertTrue(output.startsWith("【工具结果过长"))
            assertTrue(raw.startsWith(output.substringAfter('\n')))
            assertEquals(output, output.toByteArray().decodeToString(throwOnInvalidSequence = true))
            assertEquals(output, output.toolOutput())
        }
    }

    @Test fun httpJsonAndStreamResponses() = transport(false)
    @Test fun legacyEndpointAndMessages() = transport(true)

    private fun transport(legacy: Boolean) {
        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        val messages = LinkedBlockingQueue<String>()
        val methods = CopyOnWriteArrayList<String>()
        val sessions = CopyOnWriteArrayList<String>()
        server.createContext("/sse") { x ->
            x.responseHeaders.set("Content-Type", "text/event-stream")
            x.sendResponseHeaders(200, 0)
            x.responseBody.use { out ->
                out.write("event: endpoint\ndata: /messages?client=test\n\n".toByteArray())
                out.flush()
                repeat(2) {
                    val event = messages.poll(5, TimeUnit.SECONDS) ?: return@use
                    out.write("event: message\ndata: $event\n\n".toByteArray())
                    out.flush()
                }
            }
        }
        server.createContext("/messages") { x ->
            val body = Json.parseToJsonElement(x.requestBody.bufferedReader().readText()).jsonObject
            val method = body.string("method")!!
            methods.add(method)
            val id = body.string("id")
            if (method == "initialize") x.responseHeaders.set("Mcp-Session-Id","session")
            else sessions.add(x.requestHeaders.getFirst("Mcp-Session-Id").orEmpty() + ":" +
                x.requestHeaders.getFirst("MCP-Protocol-Version").orEmpty())
            val result = when (method) {
                "initialize" -> """{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}"""
                "tools/list" -> """{"tools":[{"name":"sample","description":"echo","inputSchema":{"type":"object"}}]}"""
                "tools/call" -> """{"content":[{"type":"text","text":"value"}]}"""
                else -> "{}"
            }
            val msg = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
            if (id == null || legacy) {
                if (legacy && id != null) messages.add(msg)
                x.sendResponseHeaders(202, -1)
                x.close()
            } else {
                val stream = method != "initialize"
                val bytes = (if (stream) ": keepalive\n\nevent: message\ndata: $msg\n\n" else msg).toByteArray()
                x.responseHeaders.set("Content-Type", if (stream) "text/event-stream" else "application/json")
                x.sendResponseHeaders(200, bytes.size.toLong())
                x.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val config = McpServer("test", base + if (legacy) "/sse" else "/messages", legacy)
            val api = OpenAI { error("image") }
            val found = runBlocking { api.discover(config) }.single()
            assertFalse(found.enabled)
            assertTrue(found.approve)
            val active = config.copy(tools = listOf(found.copy(enabled = true)))
            val entry = active.catalog().single()
            val value = runBlocking { api.invoke(entry, buildJsonObject {}) }
            assertEquals("value", value)
            assertEquals(listOf("initialize","notifications/initialized","tools/list","initialize",
                "notifications/initialized","tools/call"), methods)
            if (!legacy) assertTrue(sessions.all { it == "session:2025-06-18" })
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test fun importValidatesBeforeUseAndGrantsStayScoped() {
        val servers = parseServers("""{"mcpServers":{"one":{"url":"https://example.org/mcp","headers":{"X-Token":"fake"}},"two":{"url":"https://example.net/sse","type":"sse"}}}""")
        assertEquals(2, servers.size)
        assertTrue(servers.last().legacy)
        assertTrue(Assistant().servers(servers).catalog().isEmpty())
        assertThrows(Problem::class.java) { parseServers("""{"bad":{"url":"http://example.org"}}""") }
        assertThrows(Problem::class.java) { parseServers("""{"bad":{"url":"https://example.org","headers":{"Host":"other"}}}""") }
        assertThrows(Problem::class.java) { parseServers("""{"bad":{"command":"local"}}""") }
    }

    @Test fun invalidHeaderTypesAndConflictingNamesFailImport() {
        for (bad in listOf("null", "[]", """{"X-Key":"a","x-key":"b"}"""))
            assertThrows(Problem::class.java) { parseServers("""{"demo":{"url":"https://example.org/mcp","headers":$bad}}""") }
        val empty = parseServers("""{"demo":{"url":"https://example.org/mcp","headers":{}}}""")
        assertEquals("", empty.single().headers)
    }

    @Test fun refreshAndStaleConfirmationNeverGrantChangedTools() {
        val safe = McpTool("sample", "inspect", buildJsonObject { put("type","object") })
        val enabled = safe.copy(enabled = true, approve = false)
        val old = McpServer("demo","https://example.org/mcp", tools = listOf(enabled))
        assertEquals(old, old.refreshed(listOf(safe)))
        for (change in listOf(enabled.copy(description = "edit"), enabled.copy(schema = buildJsonObject {}))) {
            val fresh = old.refreshed(listOf(change))
            assertFalse(fresh.tools.single().enabled)
            assertTrue(fresh.tools.single().approve)
            assertThrows(Problem::class.java) { listOf(fresh).replaceServer(old) { old } }
        }
        assertThrows(Problem::class.java) { emptyList<McpServer>().replaceServer(old) { old } }
    }
}
