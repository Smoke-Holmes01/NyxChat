package io.nyxchat.android

import kotlinx.serialization.json.*
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ThinkingTest {
    private fun request(protocol: Protocol, id: String, choice: String? = null, capable: Boolean? = null,
        stream: Boolean = false, tools: Boolean = false): JsonObject {
        val p = Provider().switchTo(protocol).let {
            if (protocol == Protocol.VERTEX) it.copy(base = VertexLocation("test-project", "global").base()) else it
        }
        val owner = Assistant(effort = "low")
        val m = Model(provider = p.id, remote = id, reasoning = capable)
        val chat = Chat(assistant = owner.id, effort = choice)
        val session = if (tools) ToolSession(listOf(ToolSpec("test", "test", buildJsonObject { put("type", "object") }))) else null
        val body = ChatBody(id, listOf(Line(USER, "hello")), stream, chat.parameters(owner, m), p,
            tools = session, output = ReplyFormat.JSON) { error("no image") }
        return Json.parseToJsonElement(Buffer().also { body.writeTo(it) }.readUtf8()).jsonObject
    }

    @Test fun geminiLevelBudgetAndOutputSurviveToolEncoding() {
        for (p in listOf(Protocol.GEMINI, Protocol.VERTEX)) {
            for ((choice, budget) in mapOf(null to 1024, "medium" to 4096, "high" to 8192)) {
                val old = request(p, "models/gemini-2.5-flash-lite", choice, stream = true)
                val config = old.getValue("generationConfig").jsonObject
                assertEquals("application/json", config.string("responseMimeType"))
                val thinking = config.getValue("thinkingConfig").jsonObject
                assertEquals(setOf("thinkingBudget"), thinking.keys)
                assertEquals(budget, thinking.getValue("thinkingBudget").jsonPrimitive.int)
                val modern = request(p, "gemini-3.1-pro-preview", choice, tools = true)
                val level = modern.obj("generationConfig")!!.obj("thinkingConfig")!!
                assertEquals(setOf("thinkingLevel"), level.keys)
                assertEquals(choice?.uppercase() ?: "LOW", level.string("thinkingLevel"))
                assertNotNull(modern.array("tools"))
            }
        }
    }

    @Test fun claudeAndOpenAiUseSeparateParameters() {
        val claude = request(Protocol.CLAUDE, "claude-sonnet-4-6", "medium", tools = true)
        assertEquals("adaptive", claude.obj("thinking")!!.string("type"))
        assertEquals("medium", claude.obj("output_config")!!.string("effort"))
        assertFalse("reasoning_effort" in claude)
        val responses = request(Protocol.RESPONSES, "o3", "high")
        assertEquals("high", responses.obj("reasoning")!!.string("effort"))
        assertEquals("low", request(Protocol.CHAT, "o3").string("reasoning_effort"))
    }

    @Test fun explicitDefaultDisabledCapabilityAndUnknownFamiliesSendNothing() {
        for (p in listOf(Protocol.CLAUDE, Protocol.GEMINI, Protocol.VERTEX)) {
            val id = if (p == Protocol.CLAUDE) "claude-opus-4-7" else "gemini-2.5-pro"
            for (body in listOf(request(p, id, "default"), request(p, id, "high", false),
                request(p, "custom", "high", true), request(p, "gemini-3-pro-image", "low", true))) {
                assertNull(body.obj("generationConfig")?.obj("thinkingConfig"))
                assertNull(body.obj("thinking"))
                assertNull(body.obj("output_config"))
            }
        }
        assertNull(request(Protocol.RESPONSES, "o3", "default").obj("reasoning"))
        assertNull(request(Protocol.CHAT, "o3", "high", false).string("reasoning_effort"))
    }
}
