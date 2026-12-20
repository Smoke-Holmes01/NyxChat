package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Test
import org.junit.Assert.*

class ToolsTest {
    @Test fun nativeTransportRoundTripsIdsAndSignatures() {
        val fixtures = mapOf(
            Protocol.CHAT to """{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"tx","type":"function","function":{"name":"nyx_time","arguments":"{}"}}]}}]}""",
            Protocol.CLAUDE to """{"content":[{"type":"tool_use","id":"tx","name":"nyx_time","input":{}}]}""",
            Protocol.GEMINI to """{"candidates":[{"content":{"role":"model","parts":[{"thoughtSignature":"signature","functionCall":{"id":"tx","name":"nyx_time","args":{}}}]},"finishReason":"STOP"}]}""",
            Protocol.RESPONSES to """{"status":"completed","output":[{"type":"reasoning","encrypted_content":"signature"},{"type":"function_call","call_id":"tx","name":"nyx_time","arguments":"{}"}]}""",
        )
        for ((p, fixture) in fixtures) {
            val decision = p.decision(fixture)
            val call = decision.calls.single()
            assertEquals("tx", call.id)
            assertEquals("nyx_time", call.name)
            val params = Provider().switchTo(p).withTestProject().encodeChat("test", listOf(Line(USER,"hello")), false, null) { "" }
            val outputs = p.results(listOf(call to "date"))
            val next = params.withTools(p, ToolSession(listOf(LocalTool.TIME.spec()), decision.echo + outputs))
            val key = when (p) {
                Protocol.CHAT -> "tool_call_id"
                Protocol.CLAUDE -> "tool_use_id"
                Protocol.GEMINI, Protocol.VERTEX -> "functionResponse"
                Protocol.RESPONSES, Protocol.CHATGPT -> "function_call_output"
            }
            assertTrue("tx" in outputs.toString() && "date" in outputs.toString() && key in outputs.toString())
            assertTrue("nyx_time" in next.array("tools").toString())
            assertTrue("hello" in next.toString())
            if (p.responsesFormat || p.geminiFormat) assertTrue("signature" in next.toString())
            assertEquals(params, params.withTools(p, null))
        }
    }

    @Test fun invalidArgumentsAndQuestionCountsRejected() {
        assertThrows(Problem::class.java) { Invocation("nyx_ask", buildJsonObject {}, "tx").questions() }
        assertThrows(Problem::class.java) { Json.parseToJsonElement("""{"kind":"line","x":[1],"y":[1,2]}""").jsonObject.chartData() }
        for (type in listOf("line","bar","scatter")) {
            val chart = Json.parseToJsonElement("""{"kind":"$type","x":[1,2],"y":[-5,10]}""").jsonObject.chartData()
            assertEquals(listOf(-5.0, 10.0), chart.y)
        }
        assertThrows(Problem::class.java) { Protocol.CHAT.decision("""{"choices":[{"message":{"tool_calls":[{"function":{"name":"nyx_time","arguments":"{}"}}]}}]}""") }
    }

    @Test fun rejectMalformedDeviceRequestsBeforeApproval() {
        fun invalid(tool: LocalTool, json: String) {
            val call = Invocation(tool.id, Json.parseToJsonElement(json).jsonObject, "t")
            assertThrows(Problem::class.java) { tool.validate(call) }
        }
        for (arg in listOf("null", "1", "{}", "\"\"", "false"))
            invalid(LocalTool.ASK, """{"questions":[$arg]}""")
        for (arg in listOf("null", "true", "{}", "\"3\"", "1.5", "-1", "0", "32"))
            invalid(LocalTool.EVENTS, """{"days":$arg}""")
        invalid(LocalTool.USAGE, """{"days":8}""")
        invalid(LocalTool.CREATE_EVENT, """{"title":"x","start":"2026-12-12T13:45","minutes":15}""")
        invalid(LocalTool.CREATE_EVENT, """{"title":"x","start":"2026-12-12T13:45+08:00","minutes":10081}""")
        invalid(LocalTool.CREATE_EVENT, """{"title":"x","start":"+999999999-12-01T10:30Z","minutes":15}""")
        invalid(LocalTool.CALCULATE, """{"expression":123}""")
        invalid(LocalTool.WRITE_CLIP, """{"text":null}""")
        for (arg in listOf("null", "\"NaN\"", "{}", "\"2\"", "1e900"))
            invalid(LocalTool.CHART, """{"title":"图","kind":"bar","x":[1,2],"y":[0,$arg]}""")
    }

    @Test fun calendarDraftUsesTheOffsetAndRejectsTimeOverflow() {
        fun draft(time: String) = Json.parseToJsonElement(
            """{"title":"会议","start":"$time","minutes":90}""").jsonObject.calendarDraft()
        val event = draft("2026-12-12T00:30:00+08:00")
        assertEquals(draft("2026-12-11T16:30Z"), event)
        assertEquals(5400000L, event.end - event.start)
        assertThrows(Problem::class.java) { draft("+292278994-08-17T07:12:55Z") }
    }

    @Test fun chartSelectionUsesPositionsEvenWithNegativeAndCoincidentAxes() {
        val bars = ChartData("类别", "bar", listOf(3.0, -1.0, 2.0), listOf(-5.0, 5.0, 1.0))
        assertEquals(.5, bars.row(0.0), 0.0)
        assertEquals(1, bars.nearest(160f, 0f, 300, 100))
        assertEquals(2, bars.nearest(240f, 100f, 300, 100))
        val vertical = ChartData("垂直", "scatter", listOf(2.0, 2.0), listOf(-1.0, 3.0))
        assertEquals(1, vertical.nearest(80f, 5f, 300, 100))
        assertEquals(0, vertical.nearest(220f, 90f, 300, 100))
        val flat = ChartData("恒定", "line", listOf(3.0, 2.0, 1.0), listOf(0.0, 0.0, 0.0))
        assertEquals(.5, flat.row(0.0), 0.0)
        assertEquals(0, flat.nearest(295f, 25f, 300, 100))
        assertEquals(2, flat.nearest(5f, 25f, 300, 100))
    }

    @Test fun clipboardRequiresAnExplicitNonBlankApprovedSnapshot() {
        for (answer in listOf(Answer(true), Answer(false, clipboardText = "不可发"), Answer(true, clipboardText = "   "),
            Answer(true, clipboardText = "文".repeat(4001))))
            assertThrows(Problem::class.java) { answer.reviewedClip() }
        assertEquals("  原文\n", Answer(true, clipboardText = "  原文\n").reviewedClip())
    }

    @Test fun toolAssignmentRoundTripsAndDefaultsToOff() {
        val a = Assistant()
        assertTrue(a.localTools().isEmpty())
        assertEquals(LocalTool.entries.toSet(), a.withTools(LocalTool.entries.toSet()).localTools())
        assertEquals(LocalTool.entries.size, LocalTool.entries.map { it.id }.distinct().size)
    }
}
