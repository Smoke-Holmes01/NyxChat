package io.nyxchat.android

import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import okio.Buffer

class RuleTest {
    @Test fun customRulesTransformOnlyData() {
        if (!JavaScriptSandbox.isSupported()) {
            android.util.Log.i("NyxRuleTest", "fallback")
            assertThrows(Problem::class.java) { runBlocking { LocalScript.evaluate("1+1") } }
            return
        }
        val access = WebAccess(WebService.CUSTOM, "https://example.org/search")
        val input = """a "quoted" query"""
        val body = runBlocking {
            val request = access.request(input, 4, "secret")
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            buffer.readUtf8()
        }
        assertTrue(body.contains("quoted") && body.contains("limit"))
        assertFalse(body.contains("secret"))
        val result = runBlocking {
            access.parse(input, 4, """{"results":[{"title":"sample","url":"https://example.org","content":"evidence"}]}""")
        }
        assertEquals("evidence", result.single().content)
        val reader = WebAccess(WebService.CUSTOM_READ, "https://reader.example.org/parse")
        val page = "https://example.org/doc?q=1"
        val read = runBlocking {
            val request = reader.request(page, 1, "synthetic")
            val payload = Buffer()
            request.body!!.writeTo(payload)
            assertEquals("""{"url":"$page"}""", payload.readUtf8())
            assertEquals("Bearer synthetic", request.header("Authorization"))
            reader.parse(page, 1, """{"text":"custom-body"}""").single()
        }
        assertEquals(page, read.ref.url)
        assertEquals("custom-body", read.content)
        val type = runBlocking { LocalScript.evaluate("typeof fetch + ',' + typeof document") }
        assertEquals("undefined,undefined", type)
        android.util.Log.i("NyxRuleTest", "isolate verified")
    }
}
