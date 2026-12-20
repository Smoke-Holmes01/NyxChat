package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ToolStreamTest {
    private val shown = mutableListOf<Delta>()
    private var receiving = false
    private fun read(protocol: Protocol, vararg events: String): Decision = runBlocking {
        shown.clear()
        receiving = false
        val body = Buffer().writeUtf8(": keep-alive\r\n\r\n")
        events.forEach { body.writeUtf8("event: message\r\ndata: $it\r\n\r\n") }
        body.toolStream(protocol) { delta, pending ->
            shown.add(delta)
            receiving = receiving || pending
        }
    }

    private fun choice(delta: String, end: String? = null) =
        """{"choices":[{"index":0,"delta":$delta,"finish_reason":${Json.encodeToString(end)}}]}"""

    private fun call(index: Int, fields: String) = choice("""{"tool_calls":[{"index":$index,$fields}]}""")
    private val first = call(0, """"id":"x","function":{"name":"nyx_","arguments":"{\"days\":"}""")
    private val second = call(1, """"id":"y","function":{"name":"nyx_time","arguments":"{}"}""")
    private val tail = call(0, """"function":{"name":"events","arguments":"2}"}""")
    private val done = choice("{}", "tool_calls")

    @Test fun interleavedChatCallsKeepIndicesUsageAndReasoningWithoutLeakingParameters() {
        val result = read(Protocol.CHAT, choice("""{"content":"查看","reasoning_content":"先确认"}"""),
            first, second, tail, done,
            """{"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":4}}}""", "[DONE]")
        assertEquals(listOf("nyx_events", "nyx_time"), result.calls.map { it.name })
        assertEquals(listOf("x", "y"), result.calls.map { it.id })
        assertEquals("2", result.calls.first().args.string("days"))
        assertEquals(Delta("查看", 14, 11, 3, 4, "先确认"), result.delta)
        assertEquals("先确认", result.echo.single().string("reasoning_content"))
        assertFalse("index" in result.echo.toString())
        assertEquals("查看", shown.joinToString("") { it.text })
        assertFalse("days" in shown.toString())
        assertTrue(receiving)
    }

    @Test fun incompleteOrAmbiguousChatBatchesFailClosed() {
        for (events in listOf(
            listOf(first, done), listOf(first, tail), listOf(first, tail, "[DONE]"), listOf(first, tail, choice("{}", "length")),
            listOf(first, tail, choice("{}", "stop")), listOf(second, done),
            listOf(first, tail, second.replace("\"y\"", "\"x\""), done),
            listOf(first, tail.replace("\"function\"", "\"id\":\"z\",\"function\""), done),
            listOf(first, tail, done, second), listOf(first, tail, """{"error":{"message":"bad"}}"""),
            listOf(first, tail.replace("2}", "2".repeat(12001) + "}"), done)
        )) assertThrows(Problem::class.java) { read(Protocol.CHAT, *events.toTypedArray()) }
    }

    @Test fun responsesUseOnlyCompletedCallsAndPreserveSignedHistoryAndSources() {
        val delta = """{"type":"response.output_text.delta","delta":"提前"}"""
        val part = """{"type":"response.function_call_arguments.delta","delta":"{\"a\":"}"""
        val end = """{"type":"response.completed","response":{"status":"completed","output":[{"type":"reasoning","encrypted_content":"opaque"},{"type":"message","content":[{"type":"output_text","text":"提前显示"}]},{"type":"function_call","status":"completed","name":"clock","arguments":"{}","call_id":"c1"}],"usage":{"total_tokens":15}}}"""
        for (protocol in listOf(Protocol.RESPONSES, Protocol.CHATGPT)) {
            val result = read(protocol, delta, part,
                """{"type":"response.output_text.annotation.added","annotation":{"url":"https://example.org/topic"}}""", end)
            assertEquals("提前", shown.joinToString("") { it.text })
            assertEquals("提前显示", result.delta.text)
            assertTrue(receiving)
            assertEquals("c1", result.calls.single().id)
            assertTrue("opaque" in result.echo.toString())
            assertEquals(15L, result.delta.tokens)
            assertEquals("https://example.org/topic", result.delta.sources.single().url)
            assertThrows(Problem::class.java) { read(protocol, delta, part) }
            assertThrows(Problem::class.java) { read(protocol, part, """{"type":"response.incomplete"}""") }
            assertThrows(Problem::class.java) { read(protocol, part, end.replace("\"status\":\"completed\",\"name\"", "\"status\":\"incomplete\",\"name\"")) }
        }
    }

    @Test fun claudeBlocksKeepSignaturesPartialJsonAndCumulativeUsage() {
        val events = listOf(
            """{"type":"message_start","message":{"usage":{"input_tokens":4,"cache_read_input_tokens":8}}}""",
            """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"想"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"signed"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","name":"tool","id":"a","input":{}}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"test\":"}}""",
            """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"3}"}}""",
            """{"type":"content_block_stop","index":1}""",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":9}}""",
            """{"type":"message_stop"}"""
        )
        fun parse(chunks: List<String>) = read(Protocol.CLAUDE, *chunks.toTypedArray())
        val result = parse(events)
        assertEquals("3", result.calls.single().args.string("test"))
        assertEquals("想", shown.joinToString("") { it.thought })
        assertFalse("test" in shown.toString())
        assertTrue("signed" in result.echo.toString())
        assertEquals(Delta("", 21, 12, 9, 8, "想"), result.delta)
        for (idx in listOf(4, 5, 6, 7, 8, 9, 10))
            assertThrows(Problem::class.java) { parse(events.filterIndexed { i, _ -> i != idx }) }
        assertThrows(Problem::class.java) { parse(events.map { it.replace("stop_reason\":\"tool_use", "stop_reason\":\"max_tokens") }) }
    }

    @Test fun googleKeepsPartOrderSignaturesAndFinalUsage() {
        val start = """{"candidates":[{"content":{"parts":[{"text":"等待"}]}}]}"""
        val call = """{"candidates":[{"content":{"parts":[{"functionCall":{"id":"f","name":"clock","args":{}},"thoughtSignature":"sig"}]},"finishReason":"STOP"}]}"""
        val usage = """{"usageMetadata":{"totalTokenCount":18,"candidatesTokenCount":6,"thoughtsTokenCount":3}}"""
        for (p in listOf(Protocol.GEMINI, Protocol.VERTEX)) {
            val result = read(p, start, call, usage)
            assertEquals("等待", result.delta.text)
            assertEquals(18L, result.delta.tokens)
            assertEquals(9L, result.delta.output)
            assertEquals("f", result.calls.single().id)
            assertTrue("sig" in result.echo.single().array("parts")!!.last().toString())
            assertTrue(receiving)
            assertThrows(Problem::class.java) { read(p, start, call.replace("STOP", "MAX_TOKENS")) }
            assertThrows(Problem::class.java) { read(p, start, call.replace("STOP", "FINISH_REASON_UNSPECIFIED")) }
            assertThrows(Problem::class.java) { read(p, call, call) }
            assertThrows(Problem::class.java) { read(p, call.replace("\"args\":{}", "\"partialArgs\":[]")) }
        }
    }

    @Test fun textOnlyToolRoundsCanFinishWithoutCalls() {
        assertEquals("完成", read(Protocol.CHAT, choice("""{"content":"完"}"""),
            choice("""{"content":"成"}""", "stop"), "[DONE]").delta.text)
        assertFalse(receiving)
        val result = read(Protocol.CLAUDE,
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"文"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"本"}}""",
            """{"type":"content_block_stop","index":0}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            """{"type":"message_stop"}""")
        assertEquals("文本", result.delta.text)
        assertTrue(result.calls.isEmpty())
    }
}
