package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okio.*
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import java.util.concurrent.atomic.AtomicInteger

class ChatTest {
    private val provider = Provider(id = "p", name = "test")
    private val model = Model(id = "m", provider = "p", remote = "m")
    private val chat = Chat("c", "a", provider = "p")
    private val a = Assistant("a", prompt = "policy")
    private val history = (1L..6L).map { Message(chat = "c", seq = it, role = if (it % 2L == 1L) USER else BOT, body = "m$it") }
    private val question = Message(chat = "c", seq = 7, role = USER, body = "ask")

    @Test fun modelPrecedenceAndDisabledProvider() {
        assertEquals("m", selected(chat, a, "m"))
        assertEquals("a", selected(chat, a.copy(model = "a"), "m"))
        assertEquals("c", selected(chat.copy(model = "c"), a.copy(model = "a"), "m"))
        assertThrows(Problem::class.java) { resolve(null, provider, false) }
        assertThrows(Problem::class.java) { resolve(model, provider.copy(enabled = false), false) }
    }

    @Test fun crossProviderBoundaryPersists() {
        val old = chat.copy(summary = "private", through = 4)
        val next = Target(model.copy(provider = "q"), provider.copy(id = "q"))
        assertEquals("private", old.forTarget(next, 6, true).summary)
        val cut = old.forTarget(next, 6, false)
        assertEquals("", cut.summary)
        assertEquals(listOf("policy", "ask"), cut.context(a, history, question).map { it.text })
        val later = question.copy(seq = 8, body = "next")
        val again = cut.forTarget(next, 7, true)
        assertEquals(listOf("policy","ask","next"), again.context(a, history + question, later).map { it.text })
    }

    @Test fun scopeLimitAndRewind() {
        val old = chat.copy(summary = "edited", through = 4)
        val other = question.copy(chat = "other", seq = 6, body = "secret")
        val lines = old.context(a.copy(limit = 1), history + other, question)
        assertEquals(listOf("policy", "此前对话摘要：\nedited", "m6", "ask"), lines.map { it.text })
        val restored = old.rewind(history[2].copy(pictures = "b,a"), history.take(2))
        assertEquals("", restored.summary)
        assertEquals(listOf("b","a"), restored.pictures.images())
        assertEquals("m3", restored.draft)
        assertEquals("edited", old.rewind(history[4], history.take(4)).summary)
    }

    @Test fun compressionExcludesTailAndCanBeRemoved() {
        val plan = chat.compress(a, history, 2, "focus")
        assertEquals(4L, plan.through)
        assertTrue(plan.lines.last().text.contains("focus"))
        assertFalse(plan.lines.any { it.text == "m5" })
        val summarized = chat.copy(through = plan.through, summary = "ok")
        assertEquals(listOf("m5", "m6", "ask"), summarized.context(a, history, question).takeLast(3).map { it.text })
        assertEquals(8, summarized.noSummary().context(a, history, question).size)
    }

    @Test fun threshold() {
        assertFalse(shouldSummarize(true,7999,10000,80))
        assertTrue(shouldSummarize(true,8000,10000,80))
        assertFalse(shouldSummarize(false,8000,10000,80))
        assertFalse(shouldSummarize(true,null,10000,80))
        assertFalse(shouldSummarize(true,8000,0,80))
    }

    @Test fun invalidCatalogWindowsCannotBecomeModelLimits() {
        for (raw in listOf("-1", "0", "1.5", "2147483648", "\"1,024\"", "null", "true", "[]")) {
            val catalogs = listOf(
                Protocol.CHAT to """{"data":[{"id":"m","context_length":$raw}]}""",
                Protocol.CLAUDE to """{"data":[{"id":"m","context_length":$raw}]}""",
                Protocol.CHATGPT to """{"models":[{"slug":"m","visibility":"list","context_window":$raw}]}""",
                Protocol.GEMINI to """{"models":[{"name":"models/m","inputTokenLimit":$raw}]}"""
            )
            for ((protocol, body) in catalogs) {
                val remote = protocol.modelPage(body).models.single()
                assertNull("$protocol $raw", remote.window)
                assertEquals(0, remote.update(model).window)
                assertEquals(16384, remote.update(model.copy(window = 16384)).window)
            }
        }
        assertNull("+1".positiveWindow())
        assertEquals(8192, " 8192 ".positiveWindow())
        assertEquals(Int.MAX_VALUE, "2147483647".positiveWindow())
    }

    @Test fun contextLabelsPreserveCountsAndLongUsage() {
        assertEquals("4096", formatContextWindow(4096))
        assertEquals("32K", formatContextWindow(32000))
        assertEquals("1500K", formatContextWindow(1500000))
        assertEquals("2M", formatContextWindow(2000000))
        assertEquals("2147483648", formatContextWindow(2147483648L))
        assertEquals("0", formatContextWindow(0))
    }

    @Test fun overridesSurviveRefresh() {
        val r = parseModels("""{"data":[{"id":"m","capabilities":{"vision":false,"tools":true},"context_length":9000}]}""").single()
        val refreshed = r.update(model.copy(vision = true))
        assertEquals(true, refreshed.canSee())
        assertEquals(true, refreshed.autoTools)
        assertEquals(false, refreshed.copy(vision = null).canSee())
        assertEquals(9000, refreshed.window)
        assertNull(model.canSee())
        assertThrows(Problem::class.java) { resolve(model,provider,true) }
        assertThrows(Problem::class.java) { resolve(model.copy(vision = false),provider,true) }
        assertEquals(refreshed, resolve(refreshed,provider,true).model)
    }

    @Test fun imagesKeepOrder() {
        val body = payload("m", listOf(Line(USER,"?",listOf("b","a"))), false) { it }
        val parts = body["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray
        assertEquals(3, parts.size)
        assertTrue(parts[1].toString().contains("base64,b"))
        assertTrue(parts[2].toString().contains("base64,a"))
    }

    @Test fun streamingRequestMatchesJsonIncludingBase64Padding() {
        val photo = java.io.File.createTempFile("nyx", ".jpg")
        try {
            val lines = listOf(Line(USER, "图片🌙", listOf("1", "2")), Line(BOT, "hello"))
            for (length in listOf(1,2,3,8193)) {
                val bytes = ByteArray(length) { it.toByte() }
                photo.writeBytes(bytes)
                val request = ChatBody("model", lines, true) { photo }
                val buffer = Buffer()
                request.writeTo(buffer)
                assertEquals(request.contentLength(), buffer.size)
                assertEquals(payload("model", lines, true) {
                    java.util.Base64.getEncoder().encodeToString(bytes)
                }.toString(), buffer.readUtf8())
            }
        } finally { photo.delete() }
    }

    @Test fun thoughtsCacheAndReplayOptIn() = runBlocking {
        val raw = Buffer().writeUtf8("""{"choices":[{"message":{"reasoning_content":"thought-test","content":"yes"}}],"usage":{"prompt_tokens":20,"completion_tokens":4,"prompt_tokens_details":{"cached_tokens":15}}}""")
        parseCompletion(raw, false) {
            assertEquals(Delta("yes", 24, 20, 4, 15, "thought-test"), it)
        }
        val reply = history[1].copy(thought = "thought-test")
        val owner = Assistant("a", effort = "high")
        val noSupport = Model(provider = "p", reasoning = false)
        val params = chat.parameters(owner, noSupport)
        val lines = chat.context(owner, listOf(reply), question)
        val request = payload("m", lines, true, params) { it }.toString()
        assertFalse("reasoning" in request)
        val optIn = chat.context(owner, listOf(reply), question, true)
        assertTrue("thought-test" in payload("m", optIn, true) { it }.toString())
    }

    @Test fun splitBytesAndUsage() = runBlocking {
        val raw = Buffer().writeUtf8(": ping\r\n\r\ndata: {\"choices\":[{\"delta\":{}}]}\n\n" +
            "data: {\"choices\":[{\"delta\":{\"content\":\"中文🌙\"}}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":9,\"completion_tokens\":1}}\n\ndata: [DONE]\n\n")
        val source = object : ForwardingSource(raw) {
            override fun read(sink: Buffer, byteCount: Long) = super.read(sink, 1)
        }.buffer()
        val chunks = mutableListOf<Delta>()
        parseCompletion(source, true) { chunks.add(it) }
        assertEquals(listOf(Delta("中文🌙"),Delta("",10,9,1)), chunks)
    }

    @Test fun nonStreamingAndMissingUsage() = runBlocking {
        parseCompletion(Buffer().writeUtf8("""{"choices":[{"message":{"content":"ok"}}]}"""), false) {
            assertEquals(Delta("ok"), it)
        }
    }

    @Test fun abruptEofPreservesPartial() {
        var text = ""
        assertThrows(Problem::class.java) {
            runBlocking {
                parseCompletion(Buffer().writeUtf8("data: {\"choices\":[{\"delta\":{\"content\":\"early\"}}]}\n\n"), true) {
                    text += it.text
                }
            }
        }
        assertEquals("early", text)
    }

    @Test fun endpointAndErrorPrivacy() {
        assertEquals("https://example.com/a/v1/chat/foo", endpoint(provider.copy(base = "https://example.com/a/v1/"), "/chat/foo").toString())
        assertThrows(Problem::class.java) { endpoint(provider, "https://elsewhere.test") }
        assertFalse(failure(401,"test-key").detail.contains("test-key"))
        assertTrue(failure(429, "").detail.contains("限流"))
    }

    @Test fun overflowSendsOnceWithoutPreflight() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var body = ""
        server.createContext("/prefix/v1/chat/completions") { exchange ->
            calls.incrementAndGet()
            body = exchange.requestBody.bufferedReader().readText()
            val response = """{"error":{"code":"context_length_exceeded"}}""".toByteArray()
            exchange.sendResponseHeaders(400, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val target = Target(model.copy(window = 32000), provider.copy(base = "http://127.0.0.1:${server.address.port}/prefix/v1"))
            val switched = chat.forTarget(target, 6, true)
            val lines = switched.context(a, listOf(history.first().copy(body = "长".repeat(100000))), question)
            assertEquals(0, calls.get())
            val error = assertThrows(Problem::class.java) {
                runBlocking { OpenAI { error("unexpected attachment") }.complete(target, "", lines, true).toList() }
            }
            assertTrue(error.detail.contains("超限"))
            assertEquals(1, calls.get())
            assertTrue(body.contains("长".repeat(100000)))
        } finally { server.stop(0) }
    }

    @Test fun independentCodeBlocksKeepWhitespace() {
        val fence = "\u0060\u0060\u0060"
        val result = blocks("## Title\n${fence}kt\n  val a = 1\n$fence\ntext\n${fence}js\nx()\n$fence")
        assertEquals(listOf("  val a = 1\n","x()\n"), result.filter { it.code }.map { it.body })
    }
}
