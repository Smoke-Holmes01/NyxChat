package io.nyxchat.android

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class McpOAuthTest {
    private val server = McpServer("tools", "https://tools.example/mcp")
    private val issuer = "https://auth.example/tenant"
    private val resource = McpResource(server.url, listOf(issuer), "read")
    private val authority = McpAuthority(resource, issuer, "$issuer/auth".toHttpUrl(), "$issuer/token".toHttpUrl(),
        "$issuer/register".toHttpUrl(), true)
    private val metadata = """{"issuer":"$issuer","authorization_endpoint":"$issuer/auth",
        "token_endpoint":"$issuer/token","registration_endpoint":"$issuer/register",
        "code_challenge_methods_supported":["S256"],"authorization_response_iss_parameter_supported":true}"""

    private fun api(handle: (Request) -> Response) = OpenAI({ error("photo") }, { Options() },
        OkHttpClient.Builder().followRedirects(false).addInterceptor { handle(it.request()) }.build())

    private fun Request.reply(text: String, code: Int = 200, auth: String? = null): Response =
        Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).code(code).request(this).message("test")
            .apply { if (auth != null) header("WWW-Authenticate", auth) }
            .body(text.toResponseBody("application/json".toMediaType())).build()

    @Test fun challengeDiscoveryPkceDynamicRegistrationAndRotation() = runBlocking {
        val paths = mutableListOf<String>()
        val api = api { request ->
            paths.add(request.url.encodedPath)
            assertNull(request.header("Authorization"))
            when (request.url.encodedPath) {
                "/mcp" -> request.reply("", 401, """Bearer resource_metadata="https://tools.example/metadata", scope="files.read" """.trim())
                "/metadata" -> request.reply("""{"resource":"${server.url}","authorization_servers":["$issuer"],"scopes_supported":["admin"]}""")
                "/.well-known/oauth-authorization-server/tenant" -> request.reply(metadata)
                "/tenant/register" -> {
                    val json = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    assertTrue(json.contains(authority.redirect))
                    assertFalse("client_secret" in json)
                    request.reply("""{"client_id":"test","redirect_uris":["${authority.redirect}"],"token_endpoint_auth_method":"none"}""", 201)
                }
                "/tenant/token" -> {
                    val body = request.body as FormBody
                    val params = (0 until body.size).associate { body.name(it) to body.value(it) }
                    assertEquals(server.url, params["resource"])
                    assertEquals("test", params["client_id"])
                    if (params["grant_type"] == "authorization_code") {
                        assertEquals("sample-code", params["code"])
                        assertEquals(authority.redirect, params["redirect_uri"])
                        assertEquals(43, params.getValue("code_verifier").length)
                        request.reply("""{"access_token":"first","refresh_token":"next","token_type":"Bearer","expires_in":120}""")
                    } else {
                        assertEquals("refresh_token", params["grant_type"])
                        assertEquals("next", params["refresh_token"])
                        request.reply("""{"access_token":"second","refresh_token":"rotated","token_type":"bearer","expires_in":3600}""")
                    }
                }
                else -> error("unexpected route")
            }
        }
        val config = api.mcpResource(server)
        assertEquals("files.read", config.scopes)
        val discovered = api.mcpAuthority(config, issuer)
        val attempt = api.mcpAttempt(discovered, "", config.scopes)
        val browser = attempt.browser()
        assertEquals(server.url, browser.queryParameter("resource"))
        assertEquals("files.read", browser.queryParameter("scope"))
        assertEquals("S256", browser.queryParameter("code_challenge_method"))
        assertEquals(s256(attempt.verifier), browser.queryParameter("code_challenge"))
        assertFalse(attempt.verifier in browser.toString())
        val code = attempt.callback("${authority.redirect}?state=${attempt.state}&iss=$issuer&code=sample-code")!!
        val tokens = api.mcpExchange(attempt, code)
        assertEquals("first", tokens.access)
        assertFalse(tokens.needsRefresh(tokens.issued))
        assertTrue(tokens.needsRefresh(tokens.issued + 115))
        val next = api.mcpRefresh(tokens)
        assertEquals("second", next.access)
        assertEquals("rotated", next.refresh)
        assertEquals(6, paths.size)
    }

    @Test fun pathFallbackOidcAndFixedClient() = runBlocking {
        val paths = mutableListOf<String>()
        val api = api { request ->
            paths.add(request.url.encodedPath)
            when (request.url.encodedPath) {
                "/mcp" -> request.reply("", 405)
                "/.well-known/oauth-protected-resource" ->
                    request.reply("""{"resource":"${server.url}","authorization_servers":["$issuer"],"scopes_supported":["read","read","list"]}""")
                "/tenant/.well-known/openid-configuration" -> request.reply(metadata)
                else -> request.reply("", 404)
            }
        }
        val result = api.mcpResource(server)
        val attempt = api.mcpAttempt(api.mcpAuthority(result, issuer), "fixed", result.scopes)
        assertEquals("fixed", attempt.browser().queryParameter("client_id"))
        assertEquals("read list", result.scopes)
        assertEquals(listOf("/mcp", "/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-protected-resource",
            "/.well-known/oauth-authorization-server/tenant", "/.well-known/openid-configuration/tenant",
            "/tenant/.well-known/openid-configuration"), paths)
    }

    @Test fun callbackMustMatchIssuerStateAndOneCode() {
        val attempt = McpAttempt(authority, "public", "read")
        val name = authority.redirect
        val valid = "$name?state=${attempt.state}&iss=$issuer&code=abc"
        assertEquals("abc", attempt.callback(valid))
        assertNull(attempt.callback(valid.replace(name, "$name/other")))
        assertNull(attempt.callback(valid + "&state=extra"))
        assertNull(attempt.callback(valid + "#fragment"))
        assertNull(attempt.callback(valid.replace(attempt.state, "wrong")))
        for (url in listOf(valid.replace(issuer,"https://other.example"), valid + "&code=second",
            valid.replace("&iss=$issuer",""), valid + "&error=access_denied"))
            assertThrows(Problem::class.java) { attempt.callback(url) }
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            s256("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun mismatchedResourceAndUnsupportedMetadataStopBeforeRegistration() {
        for (invalid in listOf(metadata.replace("S256", "plain"), metadata.replace("https:", "http:"),
            metadata.replace("$issuer/auth","$issuer/auth?state=bad"), metadata.replace("$issuer\"", "other\""))) {
            val api = api { it.reply(invalid) }
            assertThrows(Problem::class.java) { runBlocking { api.mcpAuthority(resource, issuer) } }
        }
        val mismatch = api { it.reply("""{"resource":"https://other.example","authorization_servers":["$issuer"]}""") }
        assertThrows(Problem::class.java) { runBlocking { mismatch.mcpResource(server) } }
        assertThrows(Problem::class.java) { runBlocking { mismatch.mcpResource(server.copy(headers = "existing")) } }
        assertThrows(Problem::class.java) { runBlocking { mismatch.mcpResource(server.copy(url = "http://localhost")) } }
        val redirect = api { it.reply("", 302) }
        assertThrows(Problem::class.java) { runBlocking { redirect.mcpAuthority(resource, issuer) } }
    }
}
