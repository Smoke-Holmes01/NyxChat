package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Read-only integration check. No local account, assistant, conversation or user network settings. */
class PublicMcpTest {
    @Test fun publicDocumentationDiscoveryAndRead() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mcp") == "learn")
        val api = OpenAI({ error("unexpected attachment access") }) { Options() }
        val server = McpServer("Learn", "https://learn.microsoft.com/api/mcp")
        val tools = runBlocking { api.discover(server) }
        assertTrue(tools.isNotEmpty())
        assertTrue(tools.all { !it.enabled && it.approve })
        assertTrue(Assistant().servers(listOf(server.refreshed(tools))).catalog().isEmpty())
        val search = tools.single { it.name == "microsoft_docs_search" }
        assertTrue("query" in search.schema.obj("properties").orEmpty())
        val entry = server.copy(tools = listOf(search.copy(enabled = true))).catalog().single()
        val response = runBlocking {
            api.invoke(entry, buildJsonObject { put("query", "Azure Functions quickstart") })
        }
        assertTrue("learn.microsoft.com/" in response)
        assertTrue("functions" in response.lowercase())
        android.util.Log.i("NyxMcpCheck", "discovered=${tools.size} searchChars=${response.length}")
    }
}
