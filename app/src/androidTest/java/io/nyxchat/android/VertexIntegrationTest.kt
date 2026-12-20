package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64

internal fun sampleVertexCredential(): String {
    val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
    return buildJsonObject {
        put("type", "service_account")
        put("project_id", "demo-vertex")
        put("client_email", "tester@demo-vertex.iam.gserviceaccount.com")
        put("private_key", "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getEncoder().encodeToString(privateKey.encoded) + "\n-----END PRIVATE KEY-----")
        put("token_uri", "https://oauth2.googleapis.com/token")
    }.toString()
}

class VertexIntegrationTest {
    @Test fun importListChatToolAndRefreshWithoutNetwork() {
        val draft = Provider(name = "Vertex test").switchTo(Protocol.VERTEX)
        val raw = sampleVertexCredential()
        val account = raw.byteInputStream().use { it.readServiceAccount(draft.id) }
        assertNotEquals(raw, account.encrypted)
        val provider = VertexForm(account.project, "global", account).configure(draft, false)
        assertEquals("", Vault.open(provider))
        assertEquals(raw, Vault.open(provider.encryptedKey, "vertex:${draft.id}"))
        assertTrue(runCatching { Vault.open(provider.encryptedKey, "vertex:other") }.exceptionOrNull() is Problem)
        assertTrue(runCatching { ByteArray(32769).inputStream().readServiceAccount(draft.id) }.exceptionOrNull() is Problem)
        val shared = provider.card(emptyList()).encode()
        assertFalse("private_key" in shared || account.email in shared || account.encrypted in shared)
        val target = Target(Model(provider = draft.id, remote = "gemini-test"), provider)
        val sample = """{"candidates":[{"content":{"parts":[{"text":"OK"}]},"finishReason":"STOP"}]}"""
        val tool = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"nyx_time","args":{}}}]},"finishReason":"STOP"}]}"""
        var grants = 0
        var calls = 0
        var reject = false
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            val body = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
            assertFalse("PRIVATE KEY" in body || "private_key" in body)
            var code = 200
            var mime = "application/json"
            val response = if (url.host == "oauth2.googleapis.com") {
                grants++
                assertEquals("/token", url.encodedPath)
                assertNull(request.header("Authorization"))
                assertTrue("assertion=" in body && "grant_type=" in body)
                """{"access_token":"test-grant-$grants","expires_in":3600,"token_type":"Bearer"}"""
            } else {
                calls++
                assertEquals("aiplatform.googleapis.com", url.host)
                assertEquals("Bearer test-grant-$grants", request.header("Authorization"))
                assertNull(request.header("x-goog-api-key"))
                when {
                    reject -> { code = 401; "{}" }
                    url.encodedPath == "/v1beta1/publishers/google/models" -> if (url.query == null)
                        """{"publisherModels":[{"name":"publishers/google/models/gemini-test"}],"nextPageToken":"a&b"}"""
                    else {
                        assertEquals("a&b", url.queryParameter("pageToken"))
                        """{"publisherModels":[{"name":"publishers/google/models/gemini-second"}]}"""
                    }
                    else -> {
                        assertTrue(url.encodedPath.startsWith("/v1/projects/demo-vertex/locations/global/publishers/google/models/gemini-test:"))
                        assertTrue("contents" in body)
                        when {
                            url.encodedPath.endsWith(":streamGenerateContent") -> {
                                assertEquals("sse", url.queryParameter("alt"))
                                mime = "text/event-stream"
                                if ("functionDeclarations" in body) "data: $tool\n\n" else "data: $sample\n\n"
                            }
                            "functionDeclarations" in body -> tool
                            else -> sample
                        }
                    }
                }
            }
            Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(code)
                .message("local").body(response.toResponseBody(mime.toMediaType())).build()
        }.build()
        val api = OpenAI({ error("unexpected photo") }, { Options() }, http)
        runBlocking {
            assertEquals(listOf("gemini-second", "gemini-test"), api.models(provider, "").map { it.name })
            assertEquals("OK", api.diagnose(target, TestMode.STREAM) {})
            assertEquals("OK", api.diagnose(target, TestMode.SINGLE) {})
            assertTrue("nyx_time" in api.diagnose(target, TestMode.TOOL) {})
            assertEquals(1, grants)
            assertEquals(5, calls)
            reject = true
            assertTrue(runCatching { api.diagnose(target, TestMode.SINGLE) {} }.exceptionOrNull() is Problem)
            assertEquals(6, calls)
            reject = false
            assertEquals("OK", api.diagnose(target, TestMode.SINGLE) {})
            assertEquals(2, grants)
            var pending = false
            val decision = api.decide(target, "", listOf(Line(USER, "time")), Assistant(), null,
                ToolSession(listOf(LocalTool.TIME.spec()))) { _, receiving -> pending = receiving }
            assertTrue(pending)
            assertEquals("nyx_time", decision.calls.single().name)
            assertEquals(2, grants)
        }
    }
}
