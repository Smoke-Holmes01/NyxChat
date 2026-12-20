package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ChatGptProtocolTest {
    @Test fun callbackRejectsWrongStateDuplicatesAndSwappedAccounts() {
        val first = ChatGptAttempt("http://127.0.0.1:1455/auth/callback", null)
        val path = "/auth/callback?code=test&state=${first.state}"
        assertNull(first.callback("/callback?code=test&state=${first.state}"))
        assertNull(first.callback(path + "b"))
        assertNull(first.callback("$path&state=${first.state}"))
        assertThrows(Problem::class.java) { first.callback(path) }
        assertThrows(Problem::class.java) { first.callback("$path&client_id=dynamic_agent_client") }
        assertThrows(Problem::class.java) { first.callback("$path&error=access_denied") }
        assertEquals("issued" to "test", first.callback("$path&client_id=issued"))
        val next = ChatGptAttempt(first.redirect, "issued")
        val valid = "/auth/callback?code=test&state=${next.state}"
        assertNull(next.callback(path))
        assertEquals("issued" to "test", next.callback(valid))
        assertThrows(Problem::class.java) { next.callback("$valid&client_id=wrong") }
    }

    @Test fun catalogAndEndpointRules() {
        val catalog = Protocol.CHATGPT.modelPage("""{"models":[{"slug":"z","display_name":"Zed","visibility":"list"},
            {"slug":"private","visibility":"hidden"},{"slug":"a","visibility":"list"}]}""").models
        assertEquals(listOf("z", "a"), catalog.map { it.name })
        assertEquals("Zed", catalog.first().update(Model(provider = "p")).label())
        assertEquals("My", catalog.first().update(Model(provider = "p", alias = "My")).label())
        val p = Provider(encryptedKey = "test").switchTo(Protocol.CHATGPT)
        assertEquals("", p.encryptedKey)
        assertThrows(Problem::class.java) { p.copy(base = "https://example.org").validateProtocol() }
        assertThrows(Problem::class.java) { p.copy(sealedHeaders = "x").validateProtocol() }
        assertThrows(Problem::class.java) { p.authorize(p.catalogUrl(), "key") }
        assertThrows(Problem::class.java) { p.card(emptyList()).validate() }
    }

    @Test fun noToolExecutionOrCompletionWithoutTerminalSuccess() {
        val partial = """data: {"type":"response.output_text.delta","delta":"hello"}""" + "\n\n"
        val failed = """data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}""" + "\n\n"
        val error = assertThrows(Problem::class.java) { Buffer().writeUtf8(partial + failed).chatGptResult() }
        assertTrue(error.detail.contains("Manage usage"))
        for (end in listOf("", failed, "data: {\"type\":\"response.incomplete\"}\n\n")) {
            assertThrows(Problem::class.java) { Buffer().writeUtf8(partial + end).chatGptResult() }
            val seen = mutableListOf<String>()
            assertThrows(Problem::class.java) {
                runBlocking { parseCompletion(Buffer().writeUtf8(partial + end), true, Protocol.CHATGPT) { seen.add(it.text) } }
            }
            assertEquals("hello", seen.first())
        }
        val raw = """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","name":"nyx_time","call_id":"abc","arguments":"{}"}]}}"""
        val decision = Protocol.CHATGPT.decision(Buffer().writeUtf8(raw + "\n\n").chatGptResult())
        assertEquals("nyx_time", decision.calls.single().name)
    }
}
