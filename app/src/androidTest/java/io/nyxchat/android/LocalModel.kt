package io.nyxchat.android

import java.net.*
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okio.buffer
import okio.source

/** Only listens on the emulator's loopback interface. */
class LocalModel(port: Int = 0) : Closeable {
    private val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}/custom/v1"
    @Volatile var catalog = """{"data":[{"id":"test-vision","capabilities":{"vision":true}}]}"""
    @Volatile var receivedTestAgent = false
    @Volatile var skillArgs = "{}"
    @Volatile var toolDescription = "列出样本"
    @Volatile var toolResult = "mcp-evidence"
    @Volatile var headerCount = 0
    @Volatile var replyText: String? = null
    @Volatile var wrongMode = false
    @Volatile var receivedTestKey = false
    val requests = CopyOnWriteArrayList<String>()
    val gate = CountDownLatch(1)
    val finalGate = CountDownLatch(1)
    @Volatile var memoryResult = """[{"title":"咖啡","summary":"喜欢黑咖啡","category":"个人信息"}]"""
    @Volatile var editBody: okio.ByteString? = null
    @Volatile var localCall: Pair<LocalTool, String>? = null
    @Volatile var fileCall: Pair<FileTool, String>? = null
    @Volatile var drawArgs = """{"prompt":"一只鸟","references":[],"purposes":[]}"""
    @Volatile var terminalArgs = """{"command":"echo isolated-output; exit 17"}"""
    @Volatile var terminalTool = "nyx_terminal_run"
    @Volatile var memoryHold = false
    @Volatile var memoryAction = "add"
    @Volatile var jpeg: ByteArray? = null
    @Volatile var failSummary = false
    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching { client.use { serve(it) } }
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.source().buffer()
        val path = input.readUtf8LineStrict()
        var size = 0L
        while (true) {
            val header = input.readUtf8LineStrict()
            if (header.isEmpty()) break
            if (header == "X-Project: test-header") headerCount++
            if (header == "User-Agent: Nyx-Test") receivedTestAgent = true
            if (header == "Authorization: Bearer fake-migration-test") receivedTestKey = true
            if (header.startsWith("Content-Length:", true)) size = header.substringAfter(":").trim().toLong()
        }
        val request = if (path.contains("/custom/v1/images/edits"))
            input.readByteString(size).also { editBody = it }.utf8() else input.readUtf8(size)
        requests.add(path + "\n" + request)
        val output = socket.getOutputStream()
        fun send(data: String) { output.write(data.toByteArray()); output.flush() }
        if ("/custom/v1/responses" in path && "native-page-test" in request) {
            send("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
            fun event(json: String) = send("data: $json\n\n")
            event("""{"type":"response.output_text.delta","delta":"网页回答 [1]"}""")
            event("""{"type":"response.output_text.annotation.added","annotation":{"type":"url_citation","url":"https://example.org/doc"}}""")
            event("""{"type":"response.completed","response":{"status":"completed","output":[{"content":[{"type":"output_text","text":"网页回答 [1]","annotations":[{"url":"https://example.org/doc","title":"原文标题","cited_text":"网页节选"}]}]}]}}""")
            return
        }
        if (":streamGenerateContent" in path) {
            send("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
            send("""data: {"candidates":[{"content":{"parts":[{"text":"视频收到"}]},"finishReason":"STOP"}]}""" + "\n\n")
            return
        }
        if (path.contains("/custom/v1/images/")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            val data = java.util.Base64.getEncoder().encodeToString(jpeg ?: ByteArray(0))
            send("""{"data":[{"b64_json":"$data"}],"usage":{"input_tokens":21,"output_tokens":9,"total_tokens":30}}""")
            return
        }
        if (path.contains("/custom/v1/portrait")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nConnection: close\r\n\r\n")
            output.write(jpeg ?: ByteArray(0))
            return
        }
        if (MEMORY_WORK in request) {
            if (memoryHold) gate.await(10, TimeUnit.SECONDS)
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"choices":[{"message":{"role":"assistant","content":${kotlinx.serialization.json.Json.encodeToString(memoryResult)}}}],"usage":{"prompt_tokens":10,"completion_tokens":4}}""")
            return
        }
        if (path.contains("/custom/v1/mcp")) {
            if ("notifications/initialized" in request) {
                send("HTTP/1.1 202 Accepted\r\nConnection: close\r\n\r\n")
                return
            }
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            if ("tools/list" in request)
                send("""{"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"sample","description":"$toolDescription","inputSchema":{"type":"object"}},{"name":"other","description":"第二个工具","inputSchema":{"type":"object"}}]}}""")
            else if ("tools/call" in request)
                send("""{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":${kotlinx.serialization.json.Json.encodeToString(toolResult)}}]}}""")
            else send("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}""")
            return
        }
        if (path.contains("/custom/v1/kimi-pro")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"search_results":[{"url":"https://example.org/answer","title":"Kimi test","chunks":[{"text":"evidence-a"},{"text":"evidence-b"}]}]}""")
            return
        }
        if (path.contains("/custom/v1/tiny-fetch")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"results":[{"url":"https://example.org/one","title":"Tiny test","text":"tiny-body"}]}""")
            return
        }
        if (path.contains("/custom/v1/scrape")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"success":true,"data":{"markdown":"page-body","metadata":{"title":"web"}}}""")
            return
        }
        if (path.contains("/custom/v1/lookup")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            if (request.contains("no-results")) send("""{"results":[]}""")
            else send("""{"results":[{"title":"本地测试","url":"https://example.org/test","content":"evidence-3481"}]}""")
            return
        }
        if (path.startsWith("GET /custom/v1/user/balance ")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"balance_infos":[{"total_balance":"19.30","currency":"CNY"}]}""")
            return
        }
        if (path.startsWith("GET ")) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send(catalog)
            return
        }
        if ("\"tools\"" in request && "tool-stream-" in request && "\"stream\":true" in request) {
            send("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
            fun event(json: String) = send("data: $json\n\n")
            if ("\"role\":\"tool\"" in request) {
                event("""{"choices":[{"delta":{"content":"当前"}}]}""")
                finalGate.await(15, TimeUnit.SECONDS)
                event("""{"choices":[{"delta":{"content":"时间"},"finish_reason":"stop"}]}""")
            } else {
                event("""{"choices":[{"delta":{"content":"正在查询","reasoning_content":"需要时间"}}]}""")
                if ("tool-stream-mixed" in request) {
                    event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"m1","function":{"name":"mcp_demo_0_sample","arguments":"{}"}},{"index":1,"id":"m2","function":{"name":"unknown","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""")
                    event("[DONE]")
                    return
                }
                event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"type":"function","id":"clock-1","function":{"name":"nyx_time","arguments":"{"}}]}}]}""")
                gate.await(15, TimeUnit.SECONDS)
                event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]}}]}""")
                if ("tool-stream-cut" in request) return
                event("""{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
            }
            event("""{"choices":[],"usage":{"prompt_tokens":22,"completion_tokens":7}}""")
            event("[DONE]")
            return
        }
        if ("\"tools\"" in request) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            val simulated = localCall?.let { it.first.id to it.second } ?: fileCall?.let { it.first.id to it.second }
            val name = simulated?.first ?: when {
                "phone-read-test" in request -> PhoneTool.READ.id
                "phone-image-test" in request -> PhoneTool.CAPTURE.id
                "terminal-run-test" in request -> terminalTool
                "work-write-test" in request -> "nyx_file_write"
                "work-read-test" in request -> "nyx_file_read"
                "forbidden-test" in request -> "nyx_read_clip"
                "questions-test" in request -> "nyx_ask"
                "mcp-test" in request -> "mcp_demo_0_sample"
                "skill-test" in request -> "nyx_skill_demo"
                "draw-test" in request -> DRAW
                "memory-test" in request -> MEMORY_ACTION
                else -> "nyx_time"
            }
            val args = simulated?.second ?: when (name) {
                "nyx_skill_demo" -> skillArgs
                terminalTool -> terminalArgs
                "nyx_file_write" -> """{"path":"note.md","content":"created-in-folder"}"""
                "nyx_file_read" -> """{"path":"note.md","offset":0}"""
                "nyx_ask" -> """{"questions":["一","二"]}"""
                DRAW -> drawArgs
                MEMORY_ACTION -> """{"action":"$memoryAction","title":"偏好","summary":"$memoryAction","category":"个人信息"}"""
                else -> "{}"
            }
            if ("\"role\":\"tool\"" in request && "infinite-test" !in request)
                send("""{"choices":[{"message":{"role":"assistant","content":"工具完成"}}],"usage":{"prompt_tokens":10,"completion_tokens":1}}""")
            else send("""{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"id1","type":"function","function":{"name":"$name","arguments":${kotlinx.serialization.json.Json.encodeToString(args)}}}]}}],"usage":{"prompt_tokens":8,"completion_tokens":1}}""")
            return
        }
        if ("请只回答 OK" in request && (wrongMode || "\"stream\":false" in request)) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"choices":[{"message":{"role":"assistant","content":"OK"}}]}""")
            return
        }
        if ("format-test-good" in request && "response_format" in request) {
            send("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n")
            send("""{"choices":[{"message":{"role":"assistant","content":"{\"ok\":true}"}}]}""")
            return
        }
        val summary = request.contains("只输出摘要")
        if (summary && failSummary) {
            send("HTTP/1.1 500 Error\r\nConnection: close\r\n\r\n{}")
            return
        }
        send("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n")
        val body = if (summary) "摘要完成" else replyText ?: "收到"
        send("data: {\"choices\":[{\"delta\":{\"content\":${kotlinx.serialization.json.Json.encodeToString(body)}}}]}\n\n")
        if (request.contains("hold")) gate.await(12, TimeUnit.SECONDS)
        send("data: {\"choices\":[{\"delta\":{\"content\":\"！\"}}]}\n\n")
        send("data: {\"choices\":[],\"usage\":{\"prompt_tokens\":7999,\"completion_tokens\":1}}\n\ndata: [DONE]\n\n")
    }

    override fun close() {
        gate.countDown()
        finalGate.countDown()
        server.close()
    }
}


