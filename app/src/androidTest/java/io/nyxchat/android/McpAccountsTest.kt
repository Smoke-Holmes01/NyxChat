package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import java.util.concurrent.atomic.AtomicInteger

class McpAccountsTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = openNyxDatabase(app, null)
    private val dao = db.store()
    private val owner = "owner"
    private val server = McpServer("example", "https://tools.example/mcp")
    private val issuer = "https://auth.example"
    private val resource = McpResource(server.url, listOf(issuer), "read")
    private val authority = McpAuthority(resource, issuer, "$issuer/auth".toHttpUrl(), "$issuer/token".toHttpUrl(), null, false)
    private val attempt = McpAttempt(authority, "client", "read")
    private val tokenRequests = AtomicInteger()
    private val calls = AtomicInteger()
    private val modelCalls = AtomicInteger()
    @Volatile private var reject = false
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        var status = 200
        var mime = "application/json"
        val answer = when (request.url.host) {
            "model.example" -> {
                val input = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                assertFalse("grant-0" in input || "rotate-0" in input || "tools.example" in input)
                val count = modelCalls.incrementAndGet()
                if (count == 1)
                    """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"id1","type":"function","function":{"name":"mcp_demo_0_sample","arguments":"{}"}}]}}]}"""
                else {
                    assertTrue("done" in input)
                    """{"choices":[{"message":{"role":"assistant","content":"finished"}}]}"""
                }
            }
            "auth.example" -> {
                assertNull(request.header("Authorization"))
                val count = tokenRequests.incrementAndGet()
                """{"token_type":"Bearer","access_token":"grant-$count","refresh_token":"rotate-$count","expires_in":3600}"""
            }
            "tools.example" -> {
                val count = tokenRequests.get()
                assertEquals("Bearer grant-$count", request.header("Authorization"))
                calls.incrementAndGet()
                when {
                    reject -> { status = 401; "{}" }
                    request.method == "GET" -> {
                        mime = "text/event-stream"
                        "event: endpoint\ndata: /events?client=1\n\n" +
                            "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2024-11-05\"}}\n\n" +
                            "data: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"test\"}]}}\n\n"
                    }
                    request.url.encodedPath == "/events" -> { status = 202; "" }
                    else -> {
                        val body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                        val rpc = Json.parseToJsonElement(body).jsonObject
                        val result = when (rpc.string("method")) {
                            "initialize" -> """{"protocolVersion":"2025-11-25"}"""
                            "tools/list" -> """{"tools":[{"name":"test","inputSchema":{"type":"object"}}]}"""
                            "tools/call" -> """{"content":[{"type":"text","text":"done"}]}"""
                            "notifications/initialized" -> "{}"
                            else -> error("Unexpected method")
                        }
                        """{"jsonrpc":"2.0","id":${rpc.string("id")},"result":$result}"""
                    }
                }
            }
            else -> error("Unexpected host")
        }
        Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).message("test").code(status)
            .body(answer.toResponseBody(mime.toMediaType())).build()
    }.build()
    private val api = OpenAI({ error("unexpected image") }, { Options() }, client)
    private val accounts = McpAccounts(db, api)
    private fun grant(expired: Boolean = false) = McpTokens(issuer, "$issuer/token", "client", server.url,
        "read", "grant-0", "rotate-0", if (expired) 1L else null, 0)
    private fun save(s: McpServer) = dao.put(Assistant(owner).servers(listOf(s)))

    @Before fun setup() = save(server)
    @After fun close() = db.close()

    @Test fun sharedServiceRetainsAccountAfterRemovingOriginalAssistant() = runBlocking {
        dao.put(Assistant("main"))
        val connected = accounts.connect(owner, server, grant())
        dao.put(Assistant("new"))
        db.runInTransaction { dao.prepareExtensions() }
        val other = dao.assistant("new")!!
        assertFalse(other.servers().single().enabled)
        dao.put(other.servers(listOf(connected.copy(enabled = true))))
        dao.removeAssistant(owner)
        val selected = dao.assistant("new")!!.servers().single()
        assertEquals("grant-0", accounts.token("new", selected))
        accounts.disconnect("new", selected, remove = false)
        assertNull(dao.assistant("main")!!.servers().single().loginId)
        assertNull(dao.login(connected.loginId!!, "main"))
    }

    @Test fun engineApprovalAndAssistantCopyNeverExposeAccount() = runBlocking {
        val engine = Engine(db, api, Pictures(app, java.io.File(app.cacheDir, uid())), { error(it) }, {})
        withTimeout(5000) { engine.ready.first { it } }
        val base = server.copy(id = "demo")
        save(base)
        val linked = engine.mcpAccounts.connect(owner, base, grant())
        val tool = McpTool("sample", "sample", buildJsonObject {}, enabled = true)
        save(linked.copy(tools = listOf(tool)))
        val original = dao.assistant(owner)!!
        engine.saveAssistant(original.copy(id = "copy"), null)
        val copy = withTimeout(5000) { dao.assistants().first { rows -> rows.any { it.id == "copy" } } }
            .single { it.id == "copy" }.servers().single()
        assertFalse(copy.enabled)
        assertNull(copy.loginId)
        assertFalse(copy.tools.single().enabled)
        dao.put(Provider("provider", "test", "https://model.example/v1"))
        dao.put(Model("model", "provider", "test"))
        val chat = Chat(assistant = owner, model = "model")
        engine.send(chat, Options(auto = false), "question")
        val approval = withTimeout(5000) { engine.approvals.first { chat.id in it }.getValue(chat.id) }
        assertEquals(0, calls.get())
        engine.answer(approval, Answer(true))
        withTimeout(5000) { engine.active.first { chat.id !in it } }
        assertEquals(3, calls.get())
        assertEquals(2, modelCalls.get())
        assertEquals("finished", dao.history(chat.id).last().body)
    }

    @Test fun allCallsAuthorizedWithSingleRefreshAndNoReplay() = runBlocking {
        val linked = accounts.connect(owner, server, grant(expired = true))
        assertTrue(linked.tools.isEmpty())
        val access = accounts.access(owner, linked)!!
        val many = (1..6).map { async { access.bearer(linked, server.address()) } }.awaitAll()
        assertTrue(many.all { it == "grant-1" })
        assertEquals(1, tokenRequests.get())
        val tool = api.discover(linked, access).single()
        val active = linked.copy(tools = listOf(tool.copy(enabled = true)))
        save(active)
        val entry = active.catalog().single()
        val current = accounts.access(owner, active)!!
        assertEquals("done", api.invoke(entry, buildJsonObject {}, current))
        assertEquals(6, calls.get())
        reject = true
        assertTrue(runCatching { api.discover(active, current) }.exceptionOrNull() is Problem)
        assertEquals(7, calls.get())
        assertEquals(1, tokenRequests.get())
        reject = false
        assertEquals(tool, api.discover(active, current).single())
        assertEquals(2, tokenRequests.get())
        assertEquals(10, calls.get())
    }

    @Test fun legacyStreamAndEveryPostRequireLogin() = runBlocking {
        val before = server.copy(legacy = true)
        save(before)
        val linked = accounts.connect(owner, before, grant())
        val access = accounts.access(owner, linked)!!
        val legacy = api.discover(linked, access).single()
        assertEquals("test", legacy.name)
        assertEquals(false, legacy.schema["additionalProperties"]!!.jsonPrimitive.boolean)
        assertFalse(legacy.enabled)
        assertTrue(legacy.approve)
        assertEquals(4, calls.get())
        assertTrue(runCatching { access.bearer(linked, "https://other.example/events".toHttpUrl()) }.exceptionOrNull() is Problem)
        assertTrue(runCatching { api.discover(linked) }.exceptionOrNull() is Problem)
        assertEquals(4, calls.get())
    }

    @Test fun wrongOwnerDetachedLoginAndRemovalStayIsolated() = runBlocking {
        val linked = accounts.connect(owner, server, grant())
        val login = linked.loginId!!
        val row = dao.login(login, owner)!!
        assertFalse(row.sealed.contains("grant-0"))
        assertFalse(dao.assistant(owner)!!.mcp!!.contains("rotate-0"))
        dao.put(Assistant("other").servers(listOf(linked)))
        assertTrue(runCatching { accounts.token("other", linked) }.exceptionOrNull() is Problem)
        val copy = linked.credentials(true)
        assertFalse(copy.enabled)
        assertNull(copy.loginId)
        assertTrue(runCatching { linked.credentials(false) }.exceptionOrNull() is Problem)
        val current = accounts.connect(owner, linked, grant())
        assertNull(dao.login(login, owner))
        assertTrue(runCatching { accounts.token(owner, linked) }.exceptionOrNull() is Problem)
        accounts.disconnect(owner, current, remove = false)
        assertNull(dao.login(current.loginId!!, owner))
        val detached = dao.assistant(owner)!!.servers().single()
        assertFalse(detached.enabled)
        assertTrue(detached.tools.isEmpty())
        assertTrue(runCatching { accounts.token(owner, current) }.exceptionOrNull() is Problem)
        val renewed = accounts.connect(owner, detached, grant())
        dao.removeAssistant(owner)
        assertNull(dao.login(renewed.loginId!!, owner))
    }

    @Test fun callbackConsumedOnceAndCannotReviveRemovedServer() = runBlocking {
        val reports = mutableListOf<String>()
        val signIn = McpSignIn(accounts, api, this, { reports.add(it) }, Dispatchers.IO)
        val url = "${authority.redirect}?code=test&state=${attempt.state}"
        signIn.start(owner, server, attempt) { assertEquals(attempt.browser(), it) }
        signIn.receive(url + "invalid")
        assertNotNull(signIn.waiting.value)
        assertEquals(0, tokenRequests.get())
        signIn.receive(url)
        signIn.receive(url)
        withTimeout(5000) { signIn.waiting.first { it == null } }
        assertEquals(1, tokenRequests.get())
        val linked = dao.assistant(owner)!!.servers().single()
        assertEquals("grant-1", accounts.token(owner, linked))
        signIn.start(owner, linked, attempt) {}
        accounts.disconnect(owner, linked, true)
        signIn.receive(url)
        withTimeout(5000) { signIn.waiting.first { it == null } }
        assertTrue(dao.assistant(owner)!!.servers().isEmpty())
        assertNull(dao.login(linked.loginId!!, owner))
        assertTrue(reports.last().contains("变更"))
    }
}
