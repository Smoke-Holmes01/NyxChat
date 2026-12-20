package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class ChatGptTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = openNyxDatabase(app, null)
    private val dao = db.store()
    private val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private var subject = "person"
    private var permission = true
    private var host: String? = null
    private lateinit var auth: HttpUrl
    private var badNonce = false
    private var revocations = 0
    private var renewals = 0
    private var offline = false
    private var limited = false
    private var expired = false
    private var client = "issued"
    private fun jwt(): String {
        val header = encode("""{"alg":"RS256","kid":"one"}""".toByteArray())
        val now = System.currentTimeMillis() / 1000
        val nonce = if (badNonce) "wrong" else auth.queryParameter("nonce")
        val body = encode("""{"iss":"$OPENAI_ISSUER","sub":"$subject","email":"test@example.org","aud":"$client","iat":$now,"exp":${now + 3600},"nonce":"$nonce"}""".toByteArray())
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initSign(pair.private)
        signature.update("$header.$body".toByteArray())
        return "$header.$body." + encode(signature.sign())
    }

    private val fake = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        assertTrue(url.isHttps)
        val form = request.body as? FormBody
        fun field(name: String): String? = form?.let { body ->
            (0 until body.size).singleOrNull { body.name(it) == name }?.let { body.value(it) }
        }
        if (url.host == "auth.openai.com") assertNull(request.header("Authorization"))
        var code = 200
        var mime = "application/json"
        val raw = when (url.toString()) {
            "$OPENAI_ISSUER/.well-known/openid-configuration" ->
                """{"issuer":"$OPENAI_ISSUER","jwks_uri":"$OPENAI_ISSUER/.well-known/jwks.json","revocation_endpoint":"$OPENAI_ISSUER/api/accounts/oauth/revoke"}"""
            "$OPENAI_ISSUER/.well-known/jwks.json" -> {
                val key = pair.public as RSAPublicKey
                """{"keys":[{"kty":"RSA","kid":"one","n":"${encode(key.modulus.toByteArray())}","e":"AQAB"}]}"""
            }
            "$OPENAI_ISSUER/api/accounts/oauth/token" -> {
                assertEquals(client, field("client_id"))
                assertEquals(GPT_RESOURCE, field("resource"))
                assertNull(field("client_secret"))
                if (field("grant_type") == "refresh_token") {
                    if (expired) {
                        code = 400
                        return@addInterceptor Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                            .code(code).message("test").body("""{"error":{"code":"refresh_token_reused"}}""".toResponseBody()).build()
                    }
                    renewals++
                    assertEquals("first-$client", field("refresh_token"))
                    assertNull(field("scope"))
                    """{"access_token":"fresh-$client","refresh_token":"second-$client","token_type":"Bearer","expires_in":3600}"""
                } else {
                    assertEquals("authorization_code", field("grant_type"))
                    assertEquals("success", field("code"))
                    assertEquals(auth.queryParameter("redirect_uri"), field("redirect_uri"))
                    assertEquals(auth.queryParameter("code_challenge"), s256(field("code_verifier")!!))
                    val scope = if (permission) "openid offline_access resource.invoke chatgpt.tokens.use.direct" else "openid"
                    """{"access_token":"temporary","refresh_token":"first-$client","token_type":"Bearer","expires_in":20,"scope":"$scope","id_token":"${jwt()}"}"""
                }
            }
            "$GPT_RESOURCE/models" -> {
                assertEquals("Bearer fresh-$client", request.header("Authorization"))
                """{"models":[{"visibility":"list","slug":"test","display_name":"Sample"}]}"""
            }
            "$GPT_RESOURCE/responses" -> {
                assertEquals("Bearer fresh-$client", request.header("Authorization"))
                val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                assertTrue("\"stream\":true" in payload && "\"store\":false" in payload)
                mime = "text/event-stream"
                if (limited) """data: {"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded"}}}""" + "\n\n"
                else if ("nyx_time" in payload)
                    """data: {"type":"response.output_text.delta","delta":"准备"}""" + "\n\n" +
                    """data: {"type":"response.function_call_arguments.delta","delta":"{}"}""" + "\n\n" +
                    """data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"准备"}]},{"type":"function_call","call_id":"clock","name":"nyx_time","arguments":"{}"}]}}""" + "\n\n"
                else """data: {"type":"response.completed","response":{"status":"completed","output":[{"content":[{"type":"output_text","text":"ok"}]}]}}""" + "\n\n"
            }
            "$OPENAI_ISSUER/api/accounts/oauth/revoke" -> {
                assertEquals(client, field("client_id"))
                assertEquals("second-$client", field("token"))
                assertEquals("refresh_token", field("token_type_hint"))
                revocations++
                if (offline || revocations == 1) code = 503
                ""
            }
            else -> error("unexpected endpoint")
        }
        Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(code)
            .message("test").body(raw.toResponseBody(mime.toMediaType())).build()
    }.build()
    private val api = OpenAI({ error("no files") }, { Options() }, fake)
    private val accounts = ChatGptAccounts(app, db, api).also { api.accounts = it }

    private suspend fun login(saved: Provider? = null, hint: Boolean = false) = accounts.signIn(saved) { url ->
        auth = url.toHttpUrl()
        assertEquals("$OPENAI_ISSUER/api/accounts/authorize", url.substringBefore('?'))
        val isNew = saved == null
        assertEquals(if (isNew) "dynamic_agent_client" else client, auth.queryParameter("client_id"))
        assertEquals(if (isNew) "NyxChat" else null, auth.queryParameter("agent_name_hint"))
        assertEquals(hint, auth.queryParameter("id_token_hint") != null)
        assertEquals("S256", auth.queryParameter("code_challenge_method"))
        val current = auth.queryParameter("ext_agent_host_id")!!
        assertTrue(current.startsWith("urn:uuid:"))
        if (host != null) assertEquals(host, current)
        host = current
        val redirect = auth.queryParameter("redirect_uri")!!.toHttpUrl()
        assertEquals("127.0.0.1", redirect.host)
        assertEquals("/auth/callback", redirect.encodedPath)
        val suffix = if (isNew) "&client_id=$client" else ""
        for (state in listOf("wrong", auth.queryParameter("state"))) {
            Socket(redirect.host, redirect.port).use { socket ->
                socket.getOutputStream().write(("GET /auth/callback?code=success&state=$state$suffix HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:${redirect.port}\r\n\r\n").toByteArray())
            }
        }
    }

    @After fun close() { db.close() }

    @Test fun oauthBrowserRefreshStreamRevokeAndReturn() = runBlocking {
        val p = login()
        val record = dao.chatGptLogin(p.id)!!
        assertFalse(record.sealed.contains("temporary"))
        assertEquals("test@example.org", record.profile().email)
        awaitAll(async { api.models(p, "") }, async { api.models(p, "") })
        assertEquals(1, renewals)
        val target = Target(Model(provider = p.id, remote = "test"), p)
        for (stream in listOf(true, false)) {
            val result = api.complete(target, "", listOf(Line(USER, "test")), stream).toList()
            assertEquals("ok", result.single().text)
            val seen = mutableListOf<String>()
            val decision = api.decide(target, "", listOf(Line(USER, "time")), Assistant(stream = stream), null,
                ToolSession(listOf(LocalTool.TIME.spec()))) { piece, _ -> seen += piece.text }
            assertEquals("clock", decision.calls.single().id)
            assertEquals("准备", decision.delta.text)
            assertEquals(if (stream) "准备" else "", seen.joinToString(""))
        }
        assertTrue(runCatching { accounts.authorize(p, "https://example.com/v1/responses".toHttpUrl()) }.exceptionOrNull() is Problem)
        val old = api.authorized(p, p.catalogUrl(), "").build()
        assertTrue(accounts.signOut(p.id))
        assertEquals(2, revocations)
        assertFalse(dao.chatGptLogin(p.id)!!.profile().connected)
        assertTrue(runCatching { api.perform(old) { } }.exceptionOrNull() is Problem)
        assertTrue(runCatching { api.models(p, "") }.exceptionOrNull() is Problem)
        assertFalse(dao.provider(p.id)!!.enabled)
        assertEquals(p, login(dao.provider(p.id)))
        dao.removeProvider(p.id)
        assertNull(dao.chatGptLogin(p.id))
    }

    @Test fun terminalRefreshRejectionClearsCredentials() = runBlocking {
        val p = login()
        expired = true
        assertTrue(runCatching { api.models(p, "") }.exceptionOrNull() is Problem)
        assertFalse(dao.chatGptLogin(p.id)!!.profile().connected)
        assertEquals(p, login(p))
    }

    @Test fun lateLimitPausesUntilExplicitResume() = runBlocking {
        val p = login()
        val target = Target(Model(provider = p.id, remote = "test"), p)
        limited = true
        val error = runCatching { api.complete(target, "", listOf(Line(USER, "test")), true).toList() }.exceptionOrNull()
        assertEquals("subscription_sharing_usage_limit_exceeded", (error as Problem).serviceCode)
        assertTrue(dao.chatGptLogin(p.id)!!.profile().paused)
        assertTrue(runCatching { api.models(p, "") }.exceptionOrNull() is Problem)
        accounts.resume(p.id)
        assertEquals("Sample", api.models(p, "").single().displayName)
    }

    @Test fun failedIdentityOrMissingPermissionNeverAuthorizes() = runBlocking {
        badNonce = true
        assertTrue(runCatching { login() }.exceptionOrNull() is Problem)
        assertTrue(dao.chatGptLogins().isEmpty())
        badNonce = false
        permission = false
        assertTrue(runCatching { login() }.exceptionOrNull() is Problem)
        val saved = dao.allProviders().single()
        assertFalse(saved.enabled)
        assertTrue(runCatching { api.models(saved, "") }.exceptionOrNull() is Problem)
        permission = true
        val p = login(saved)
        val before = dao.chatGptLogin(p.id)
        subject = "stranger"
        assertTrue(runCatching { login(p, true) }.exceptionOrNull() is Problem)
        assertEquals(before, dao.chatGptLogin(p.id))
    }

    @Test fun distinctRegistrationsAndOfflineLogoutStayIsolated() = runBlocking {
        val one = login()
        api.models(one, "")
        client = "other-client"
        val two = login()
        assertNotEquals(one.name, two.name)
        api.models(two, "")
        offline = true
        assertFalse(accounts.signOut(two.id))
        assertEquals(2, revocations)
        client = "issued"
        assertEquals("Sample", api.models(one, "").single().displayName)
        assertFalse(dao.chatGptLogin(two.id)!!.profile().connected)
    }
}
