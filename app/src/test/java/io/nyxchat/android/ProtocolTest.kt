package io.nyxchat.android

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ProtocolTest {
    @get:Rule val files = TemporaryFolder()
    private val turns = listOf(Line("system", "policy"), Line(USER, "old"),
        Line(BOT, "answer", thought = "hidden"), Line(USER, "image", listOf("a")))
    private val params = Assistant(maxTokens = 123, effort = "low", temperature = 0.5)

    private fun events(type: Protocol, vararg lines: String) = runBlocking {
        val buffer = Buffer()
        for (data in lines) buffer.writeUtf8("data: $data\n\n")
        val all = mutableListOf<Delta>()
        parseCompletion(buffer, true, type) { all.add(it) }
        all
    }

    @Test fun responsesNeedsCompletedAndDoesNotRepeatFinalText() {
        val part = """{"type":"response.output_text.delta","delta":"OK"}"""
        val end = """{"type":"response.completed","response":{"output":[{"content":[{"type":"output_text","text":"OK"}]}],"usage":{"input_tokens":4,"output_tokens":2,"total_tokens":6,"input_tokens_details":{"cached_tokens":1}}}}"""
        val deltas = events(Protocol.RESPONSES, part, end)
        assertEquals("OK", deltas.joinToString("") { it.text })
        assertEquals(Delta("", 6, 4, 2, 1), deltas.last())
        for (tail in listOf("""{"type":"response.incomplete"}""", """{"type":"response.failed"}""",
            """{"type":"response.output_text.done"}""")) {
            assertThrows(Problem::class.java) { events(Protocol.RESPONSES, part, tail) }
        }
    }

    @Test fun claudeUsesCumulativeTokensAndCache() {
        val start = """{"type":"message_start","message":{"usage":{"input_tokens":2,"cache_read_input_tokens":5,"cache_creation_input_tokens":3,"output_tokens":1}}}"""
        val text = """{"type":"content_block_delta","delta":{"type":"text_delta","text":"答"}}"""
        val result = events(Protocol.CLAUDE, start, """{"type":"ping"}""", text,
            """{"type":"message_delta","usage":{"output_tokens":4}}""", """{"type":"message_stop"}""")
        assertEquals("答", result.joinToString("") { it.text })
        assertEquals(Delta("", 14, 10, 4, 5), result.last())
        assertThrows(Problem::class.java) { events(Protocol.CLAUDE, start, text) }
        assertThrows(Problem::class.java) { events(Protocol.CLAUDE, text, """{"type":"error"}""") }
    }

    @Test fun geminiSeparatesThoughtAndRejectsBlockedResult() {
        val result = events(Protocol.GEMINI,
            """{"candidates":[{"content":{"parts":[{"text":"想","thought":true},{"text":"答"}]}}]}""",
            """{"candidates":[{"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":3,"thoughtsTokenCount":2,"totalTokenCount":10}}""")
        assertEquals(Delta("答", thought = "想"), result.first())
        assertEquals(Delta("", 10, 5, 5), result.last())
        assertThrows(Problem::class.java) { events(Protocol.GEMINI, """{"promptFeedback":{"blockReason":"SAFETY"}}""") }
        assertThrows(Problem::class.java) { events(Protocol.GEMINI, """{"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}""") }
    }

    @Test fun nativeLimitsKeepPartialTextAndFailTheTurn() {
        val truncated = mapOf(
            Protocol.CLAUDE to """{"content":[{"text":"part"}],"stop_reason":"max_tokens"}""",
            Protocol.GEMINI to """{"candidates":[{"content":{"parts":[{"text":"part"}]},"finishReason":"MAX_TOKENS"}]}""",
            Protocol.RESPONSES to """{"status":"incomplete","output":[{"content":[{"type":"output_text","text":"part"}]}]}""",
        )
        for ((protocol, body) in truncated) {
            val text = StringBuilder()
            assertThrows(Problem::class.java) {
                runBlocking { parseCompletion(Buffer().writeUtf8(body), false, protocol) { text.append(it.text) } }
            }
            assertEquals("part", text.toString())
        }
    }

    @Test fun allNativeHttpRequestsUseCorrectHeadersAndImageBody() {
        val photo = files.newFile().apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        val api = OpenAI { photo }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = java.util.concurrent.LinkedBlockingQueue<String>()
        server.createContext("/") { x ->
            val h = x.requestHeaders
            val record = listOf("Authorization", "x-goog-api-key", "x-api-key", "anthropic-version")
                .map { h.getFirst(it) }.joinToString("|")
            requests.add("${x.requestURI} $record " + x.requestBody.bufferedReader().readText())
            val body = when {
                x.requestURI.path.endsWith("responses") ->
                    """{"status":"completed","output":[{"content":[{"type":"output_text","text":"OK"}]}]}"""
                x.requestURI.path.endsWith("messages") -> """{"content":[{"type":"text","text":"OK"}]}"""
                else -> """{"candidates":[{"content":{"parts":[{"text":"OK"}]},"finishReason":"STOP"}]}"""
            }.toByteArray()
            x.responseHeaders.set("Content-Type", "application/json")
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            for (protocol in Protocol.entries - setOf(Protocol.CHAT, Protocol.VERTEX, Protocol.CHATGPT)) {
                val p = Provider(base = "http://127.0.0.1:${server.address.port}/v1").switchTo(protocol)
                    .copy(cacheTtl = "1h".takeIf { protocol == Protocol.CLAUDE })
                val model = Model(provider = p.id, remote = "test")
                val result = runBlocking { api.complete(Target(model, p), "fake", turns, false, params).toList() }
                assertEquals("OK", result.single().text)
                val body = requests.remove()
                for (field in listOf("policy", "AAECAw==", "123", "answer")) assertTrue(body, field in body)
                assertFalse("hidden" in body)
                when (protocol) {
                    Protocol.GEMINI -> {
                        assertTrue(body.startsWith("/v1/models/test:generateContent null|fake|null|null"))
                        assertTrue("inlineData" in body && "systemInstruction" in body)
                        assertTrue(p.chatUrl("models/test", true).toString().endsWith("/models/test:streamGenerateContent?alt=sse"))
                    }
                    Protocol.CLAUDE -> {
                        assertTrue(body.startsWith("/v1/messages null|null|fake|2023-06-01"))
                        assertTrue("cache_control" in body && "1h" in body && "max_tokens" in body)
                    }
                    else -> {
                        assertTrue(body.startsWith("/v1/responses Bearer fake|null|null|null"))
                        assertTrue("input_image" in body && "instructions" in body && "\"store\":false" in body && "low" in body)
                    }
                }
            }
        } finally { server.stop(0) }
    }

    @Test fun compatiblePresetsUseTheirOwnPathsKeysAndModelIds() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = java.util.concurrent.LinkedBlockingQueue<String>()
        server.createContext("/") { x ->
            val path = x.requestURI.path
            val key = x.requestHeaders.getFirst("Authorization")
            requests.add("$path $key " + x.requestBody.bufferedReader().readText())
            val body = when {
                path.endsWith("/catalog") -> """{"data":[{"id":"custom-model"}]}"""
                path.endsWith("/responses") ->
                    """{"status":"completed","output":[{"content":[{"type":"output_text","text":"OK"}]}]}"""
                else -> """{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"""
            }.toByteArray()
            x.responseHeaders.set("Content-Type", "application/json")
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val api = OpenAI { error("image") }
            val address = "http://127.0.0.1:${server.address.port}"
            for ((preset, path, modelId) in listOf(
                Triple(deepSeek, "/chat/completions", "deepseek-chat"),
                Triple(grok, "/v1/chat/completions", "grok-test"),
                Triple(grokWeb, "/v1/responses", "grok-web-test"),
                Triple(Provider(base = "https://example.org/gateway", chatPath = "ask", modelsPath = "catalog"),
                    "/gateway/ask", "custom-model"),
            )) {
                assertEquals(path, endpoint(preset, preset.chatPath).encodedPath)
                val root = java.net.URI(preset.base).path
                val local = preset.copy(base = address + root)
                val key = "test-$modelId"
                if (local.modelsPath == "catalog") {
                    assertEquals(modelId, runBlocking { api.models(local, key).single().name })
                    assertEquals("/gateway/catalog Bearer $key ", requests.remove())
                }
                val target = Target(Model(provider = local.id, remote = modelId), local)
                assertEquals("OK", runBlocking {
                    api.complete(target, key, listOf(Line(USER, "hello")), false, null).toList()
                }.single().text)
                val request = requests.remove()
                assertTrue(request, request.startsWith("$path Bearer $key "))
                assertTrue(request, "\"model\":\"$modelId\"" in request && "hello" in request)
            }
        } finally { server.stop(0) }
    }

    @Test fun geminiPaginatesFiltersAndDeduplicatesModels() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/models") { x ->
            val body = if (x.requestURI.query == null)
                """{"models":[{"name":"models/z","inputTokenLimit":64000},{"name":"models/audio","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"a&b"}"""
            else if (x.requestURI.rawQuery == "pageToken=a%26b") """{"models":[{"name":"models/a"},{"name":"models/z"}]}"""
            else "{}"
            x.sendResponseHeaders(200, body.length.toLong())
            x.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val p = Provider(base = "http://127.0.0.1:${server.address.port}").switchTo(Protocol.GEMINI)
            val models = runBlocking { OpenAI { error("image") }.models(p, "fake") }
            assertEquals(listOf("a","z"), models.map { it.name })
            assertEquals(64000, models.last().window)
        } finally { server.stop(0) }
    }

    @Test fun switchesPreserveCustomAddressAndProtectSavedKey() {
        val saved = Provider(encryptedKey = "saved").switchTo(Protocol.RESPONSES)
        val changed = saved.switchTo(Protocol.GEMINI)
        assertThrows(Problem::class.java) { changed.checkKeyReuse(saved, false, false) }
        changed.checkKeyReuse(saved, true, false)
        changed.checkKeyReuse(saved, false, true)
        assertThrows(Problem::class.java) { changed.chatUrl("../other", false) }
        val custom = saved.copy(base = "https://example.org/v1")
        assertEquals(custom.base, custom.switchTo(Protocol.CLAUDE).base)
        assertThrows(Problem::class.java) { custom.copy(cacheTtl = "1h").validateProtocol() }
    }
}
