package io.nyxchat.android

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

internal fun Provider.withTestProject() = if (protocol == Protocol.VERTEX)
    copy(base = VertexLocation("sample-app", "global").base()) else this

class VertexTest {
    private val provider = Provider(name = "vertex").switchTo(Protocol.VERTEX)
        .withTestProject().copy(encryptedKey = "sealed")
    private val keys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val credential by lazy {
        buildJsonObject {
            put("type", "service_account")
            put("project_id", "sample-app")
            put("client_email", "test@sample-app.iam.gserviceaccount.com")
            put("token_uri", "https://oauth2.googleapis.com/token")
            put("private_key_id", "local-id")
            put("private_key", "-----BEGIN PRIVATE KEY-----\n" +
                Base64.getEncoder().encodeToString(keys.private.encoded) + "\n-----END PRIVATE KEY-----")
        }.toString()
    }

    @Test fun endpointConfinementAndSharing() {
        val base = "https://aiplatform.googleapis.com/v1/projects/sample-app/locations/global/publishers/google"
        assertEquals(base, provider.base)
        val stream = provider.chatUrl("models/gemini-test", true)
        assertEquals("$base/models/gemini-test:streamGenerateContent?alt=sse", stream.toString())
        val local = provider.copy(base = VertexLocation("sample-app", "us-central1").base())
        assertTrue(local.chatUrl("gemini-test", false).toString().startsWith("https://us-central1-aiplatform.googleapis.com/"))
        assertEquals("https://us-central1-aiplatform.googleapis.com/v1beta1/publishers/google/models", local.catalogUrl().toString())
        local.checkVertexDestination(local.catalogUrl().newBuilder().addQueryParameter("pageToken", "a&b").build())
        for (url in listOf(local.catalogUrl(), stream.newBuilder().host("example.org").build(),
            stream.newBuilder().port(8443).build(), stream.newBuilder().addQueryParameter("key", "test").build(),
            "$base/models/other:predict".toHttpUrl(), "$base/models/gemini-test:generateContent#extra".toHttpUrl()))
            assertThrows(Problem::class.java) { provider.checkVertexDestination(url) }
        for (bad in listOf(provider.copy(base = base.replace("googleapis.com", "example.org")),
            provider.copy(chatPath = "other"), provider.copy(sealedHeaders = "fake"),
            provider.copy(base = base.replace("sample-app", "../test")), provider.copy(balancePath = "foo")))
            assertThrows(Problem::class.java) { bad.validateProtocol() }
        assertThrows(Problem::class.java) { provider.authorize(stream, "not-a-key") }
        assertTrue(provider.switchTo(Protocol.CHAT).encryptedKey.isEmpty())
        val card = provider.card(emptyList())
        assertFalse(card.encode().contains("sealed"))
        assertFalse(decodeProviderCard(card.encode()).create().enabled)
        assertThrows(Problem::class.java) { card.copy(apiKey = "key").validate() }
    }

    @Test fun jwtSignatureAndRejectedCredentials() {
        val account = ServiceAccount.parse(credential)
        val request = account.exchange(1234)
        assertEquals("https://oauth2.googleapis.com/token", request.url.toString())
        val form = request.body as FormBody
        assertEquals("urn:ietf:params:oauth:grant-type:jwt-bearer", form.value(0))
        assertEquals("assertion", form.name(1))
        val parts = form.value(1).split('.')
        assertEquals(3, parts.size)
        val decoder = Base64.getUrlDecoder()
        fun part(index: Int) = Json.parseToJsonElement(decoder.decode(parts[index]).decodeToString()).jsonObject
        assertEquals("RS256", part(0).string("alg"))
        assertEquals("local-id", part(0).string("kid"))
        assertEquals(account.email, part(1).string("iss"))
        assertEquals(request.url.toString(), part(1).string("aud"))
        assertEquals("1234", part(1).string("iat"))
        assertEquals("1834", part(1).string("exp"))
        assertNull(part(1)["sub"])
        assertTrue(Signature.getInstance("SHA256withRSA").run {
            initVerify(keys.public)
            update((parts[0] + "." + parts[1]).toByteArray())
            verify(decoder.decode(parts[2]))
        })
        val bad = listOf("{}", credential.replace("service_account", "authorized_user"),
            credential.replace("oauth2.googleapis.com", "example.org"), credential.replace("BEGIN PRIVATE", "BEGIN BAD"),
            credential.replace("gserviceaccount.com", "example.org"), "a".repeat(32769))
        bad.forEach { assertThrows(Problem::class.java) { ServiceAccount.parse(it) } }
    }

    @Test fun parallelRequestsShareUntilExpiryAndRevocation() = runBlocking {
        var now = 1000L
        var count = 0
        val cache = VertexTokens({ credential }, { now }) {
            delay(10)
            count++
            """{"access_token":"local-$count","expires_in":3600,"token_type":"Bearer"}"""
        }
        suspend fun auth(p: Provider = provider) = cache.authorize(p, p.chatUrl("gemini-test", false)).build()
        val many = (1..8).map { async { auth() } }.awaitAll()
        assertEquals(1, count)
        assertTrue(many.all { it.header("Authorization") == "Bearer local-1" && it.header("x-goog-api-key") == null })
        now += 3540
        assertEquals("Bearer local-2", auth().header("Authorization"))
        cache.rejected(many.first())
        val valid = auth()
        assertEquals(2, count)
        cache.rejected(valid)
        assertEquals("Bearer local-3", auth().header("Authorization"))
        assertEquals("Bearer local-4", auth(provider.copy(encryptedKey = "rotated")).header("Authorization"))
        assertTrue(runCatching { auth(provider.copy(encryptedKey = "")) }.exceptionOrNull() is Problem)
        assertEquals(4, count)
    }

    @Test fun rejectMalformedTokensAndFilterCatalog() = runBlocking {
        val cache = VertexTokens(open = { credential }) { """{"access_token":"bad token","expires_in":3600,"token_type":"Bearer"}""" }
        assertTrue(runCatching { cache.authorize(provider, provider.catalogUrl()) }.exceptionOrNull() is Problem)
        val page = Protocol.VERTEX.modelPage("""{"publisherModels":[{"name":"publishers/google/models/gemini-test@001"},
            {"name":"publishers/google/models/gemini-embedding-001"},{"name":"publishers/other/models/gemini-test"},
            {"name":"publishers/google/models/text-bison"}],"nextPageToken":"x&y"}""")
        assertEquals("gemini-test", page.models.single().name)
        assertEquals("x&y", page.next)
    }
}
