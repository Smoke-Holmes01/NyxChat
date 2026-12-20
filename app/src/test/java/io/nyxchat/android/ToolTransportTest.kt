package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ToolTransportTest {
    private val spec = LocalTool.TIME.spec()
    private val lines = listOf(Line(USER, "几点"))
    private val requests = mutableListOf<JsonObject>()
    private val urls = mutableListOf<String>()
    private var mime = "text/event-stream"
    private var result = ""
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        urls += request.url.toString()
        requests += Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200)
            .message("test").body(result.toResponseBody(mime.toMediaType())).build()
    }.build()
    private val api = OpenAI({ error("unexpected image") }, { Options(retryConnect = true) }, client)

    private fun call(protocol: Protocol, stream: Boolean = true, history: List<JsonObject> = emptyList(),
        preview: suspend (Delta, Boolean) -> Unit = { _, _ -> }) = runBlocking {
        val provider = Provider(base = "https://test.invalid/v1").switchTo(protocol)
        val target = Target(Model(provider = provider.id, remote = "test", tools = true), provider)
        api.decide(target, "", lines, Assistant(stream = stream), null, ToolSession(listOf(spec), history), preview)
    }
    private fun events(vararg data: String) {
        result = data.joinToString("") { "data: $it\n\n" }
    }

    @Test fun claudeSecondRoundReplaysTheExactToolIdAndResult() {
        events(
            """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"id-1","name":"nyx_time","input":{}}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
            """{"type":"message_stop"}"""
        )
        val p = Protocol.CLAUDE
        val first = call(p)
        val history = first.echo + p.results(listOf(first.calls.single() to "12:11"))
        events(
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"12点"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            """{"type":"message_stop"}"""
        )
        val shown = StringBuilder()
        val answer = call(p, history = history) { d, _ -> shown.append(d.text) }
        assertEquals("12点", answer.delta.text)
        assertEquals(answer.delta.text, shown.toString())
        assertTrue(requests.all { it.string("stream") == "true" })
        val messages = requests.last().array("messages")!!
        assertEquals(history, messages.drop(1))
        val output = messages.last().jsonObject.array("content")!!.single().jsonObject
        assertEquals("id-1", output.string("tool_use_id"))
        assertEquals("12:11", output.string("content"))
    }

    @Test fun geminiUsesSseRouteAndAcceptsACompleteJsonFallback() {
        val p = Protocol.GEMINI
        val body = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"nyx_time","args":{}},"thoughtSignature":"opaque"}]},"finishReason":"STOP"}]}"""
        events(body)
        val first = call(p)
        assertTrue(urls.single().endsWith("test:streamGenerateContent?alt=sse"))
        assertTrue("functionDeclarations" in requests.single().toString())
        mime = "application/json"
        result = body
        assertEquals(first, call(p) { _, _ -> fail("whole JSON has no preview") })
        assertEquals(first, call(p, false))
        assertTrue(urls.last().endsWith("test:generateContent"))
    }

    @Test fun responsesDisconnectNeverRetriesOrUsesAnUncommittedTool() {
        events(
            """{"type":"response.output_text.delta","delta":"等待"}""",
            """{"type":"response.output_item.done","item":{"type":"function_call","name":"nyx_time","call_id":"a","arguments":"{}"}}"""
        )
        val seen = StringBuilder()
        assertThrows(Problem::class.java) {
            call(Protocol.RESPONSES) { d, _ -> seen.append(d.text) }
        }
        assertEquals("等待", seen.toString())
        assertEquals("true", requests.single().string("stream"))
        assertEquals("false", requests.single().string("store"))
        assertEquals(1, urls.size)
    }

    @Test fun disabledStreamingHidesUnsolicitedEventsAndRejectsOversizeBatches() {
        events("""{"choices":[{"delta":{"content":"answer"},"finish_reason":"stop"}]}""", "[DONE]")
        assertEquals("answer", call(Protocol.CHAT, false) { _, _ -> fail("preview disabled") }.delta.text)
        assertEquals("false", requests.single().string("stream"))
        val large = """{"choices":[{"delta":{"content":"${"x".repeat(1048576)}"}}]}"""
        events(large, large, large, large, "[DONE]")
        assertThrows(Problem::class.java) { call(Protocol.CHAT) }
        assertEquals(2, urls.size)
    }
}
