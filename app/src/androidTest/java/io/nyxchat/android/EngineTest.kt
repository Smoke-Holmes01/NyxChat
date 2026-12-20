package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class EngineTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as NyxApp
    private val server = LocalModel()
    private val db = openNyxDatabase(app, null)
    private val dao = db.store()
    private val files = Pictures(app, File(app.cacheDir, "test-images"))
    private val errors = CopyOnWriteArrayList<String>()
    private val engine = Engine(db, OpenAI(files::file), files, { errors.add(it) }, {}, device = app, memoryDelayMs = 300)
    private val o = Options(global = "m", auto = false)
    private val model = Model("m", "p", "test-vision", window = 10000, vision = true)
    private val p = Provider("p", "local", server.base)

    private fun await(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10000
        while (!check()) {
            if (System.currentTimeMillis() > end) fail("Timeout. Errors=$errors, requests=${server.requests.size}")
            Thread.sleep(30)
        }
    }

    @Before fun setup() {
        await { engine.ready.value }
        dao.put(p)
        dao.put(model)
        dao.put(Assistant("b", "B", prompt = "isolated"))
    }

    @After fun cleanup() {
        server.close()
        engine.stopAll()
        await { engine.active.value.isEmpty() }
        db.close()
    }

    private fun startClock(mode: String, stream: Boolean = true): Chat {
        dao.put(Assistant("b", "B", stream = stream).withTools(setOf(LocalTool.TIME)))
        val chat = Chat(assistant = "b")
        engine.send(chat, o, "tool-stream-$mode")
        await { server.requests.isNotEmpty() }
        assertTrue(server.requests.single().contains("\"stream\":$stream"))
        return chat
    }

    @Test fun toolTextArrivesBeforeApprovalAndFinalUsageIsCountedOnce() {
        val id = startClock("success").id
        await { dao.history(id).lastOrNull()?.body == "正在查询" && engine.active.value[id]?.label?.contains("接收工具参数") == true }
        val early = dao.history(id).last()
        assertEquals("需要时间", early.thought)
        assertNull(early.trace)
        assertTrue(engine.approvals.value.isEmpty())
        assertEquals(1, server.requests.size)
        server.gate.countDown()
        await { id in engine.approvals.value }
        assertEquals("等待批准", dao.history(id).last().steps().single().status)
        engine.answer(engine.approvals.value.getValue(id), Answer(true))
        await { dao.history(id).last().body == "正在查询\n\n当前" }
        assertEquals(RUNNING, dao.history(id).last().status)
        assertEquals(2, server.requests.size)
        assertTrue("\"tool_call_id\":\"clock-1\"" in server.requests.last())
        assertTrue("\"arguments\":\"{}\"" in server.requests.last())
        server.finalGate.countDown()
        await { dao.history(id).last().status == COMPLETE }
        val reply = dao.history(id).last()
        assertEquals("正在查询\n\n当前时间", reply.body)
        assertEquals("需要时间\n", reply.thought)
        assertEquals(29L, reply.tokens)
        assertEquals(mapOf("tool" to 29L, "chat" to 29L),
            dao.turnMetrics(reply.id).also { assertEquals(2, it.size) }.associate { it.purpose to it.tokens })
        assertEquals("已完成", reply.steps().single().status)
    }

    @Test fun disconnectedToolStreamNeverRequestsApprovalEvenWithCompleteArguments() {
        val id = startClock("cut").id
        server.gate.countDown()
        await { dao.history(id).lastOrNull()?.status == FAILED }
        val reply = dao.history(id).last()
        assertEquals("正在查询", reply.body)
        assertNull(reply.trace)
        assertTrue(engine.approvals.value.isEmpty())
        assertEquals(1, server.requests.size)
    }

    @Test fun stoppingDuringArgumentsKeepsOnlyVisibleText() {
        val id = startClock("stop").id
        await { engine.active.value[id]?.label?.contains("接收工具参数") == true }
        engine.stop(id)
        await { dao.history(id).last().status == STOPPED }
        server.gate.countDown()
        assertEquals("正在查询", dao.history(id).last().body)
        assertNull(dao.history(id).last().trace)
        assertTrue(engine.approvals.value.isEmpty())
        assertEquals(1, server.requests.size)
    }

    @Test fun assistantCanDisableToolStreaming() {
        val id = startClock("single", stream = false).id
        await { id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(id), Answer(false))
        await { dao.history(id).last().status == COMPLETE }
        assertEquals("工具完成", dao.history(id).last().body)
        assertEquals("已拒绝", dao.history(id).last().steps().single().status)
        assertTrue(server.requests.all { "\"stream\":false" in it })
    }

    private val fixture = PhoneApp(android.content.ComponentName("io.nyxchat.android.test",
        "io.nyxchat.android.PhoneFixtureActivity"), "Test page")
    private class FakePhone : PhoneGateway {
        val calls = CopyOnWriteArrayList<PhoneCommand>()
        var hold = false
        override suspend fun confirm(permit: PhonePermit, command: PhoneCommand, model: String, current: () -> Boolean): PhoneResult {
            check(current())
            calls.add(command)
            if (hold) awaitCancellation()
            return if (command.tool == PhoneTool.CAPTURE) PhoneResult("shared", "temporary-image".toByteArray())
                else PhoneResult("mock-visible-label")
        }
    }

    @Test fun deviceApprovalIsBoundToOneTurnAndLeaksNoUiIntoTrace() {
        val a = Chat(assistant = "b")
        val b = Chat(assistant = "b")
        val gateway = FakePhone()
        engine.phone.connect(gateway)
        engine.phone.arm(a, fixture, setOf(PhoneTool.READ))
        assertNull(engine.phone.available(b))
        assertNull(engine.phone.available(a.copy(assistant = "main")))
        engine.send(b, o, "ordinary")
        await { dao.history(b.id).lastOrNull()?.status == COMPLETE }
        assertFalse("nyx_phone" in server.requests.single())
        val settings = o.copy(background = true)
        engine.send(a, settings, "phone-read-test")
        await { a.id in engine.approvals.value }
        val approval = engine.approvals.value.getValue(a.id)
        engine.answer(approval.copy(chatId = b.id), Answer(true))
        engine.answer(approval.copy(token = uid()), Answer(true))
        runBlocking { delay(100) }
        assertTrue(gateway.calls.isEmpty())
        engine.answer(approval, Answer(true))
        engine.answer(approval, Answer(true))
        await { dao.history(a.id).lastOrNull()?.status == COMPLETE }
        assertEquals(1, gateway.calls.size)
        assertTrue("mock-visible-label" in server.requests.last())
        assertFalse("mock-visible-label" in dao.history(a.id).last().trace.orEmpty())
        assertNull(engine.phone.permit.value)
        engine.send(dao.chat(a.id)!!, settings, "later")
        await { dao.history(a.id).size == 4 && dao.history(a.id).last().status == COMPLETE }
        assertFalse("mock-visible-label" in server.requests.last())
        assertFalse("nyx_phone" in server.requests.last())
    }

    @Test fun reconnectRejectsStaleChoiceWithoutRevokingNewGrant() {
        val phone = engine.phone
        val chat = Chat(assistant = "b")
        val gateway = FakePhone()
        val old = FakePhone()
        phone.connect(old)
        phone.connect(gateway)
        val stale = phone.connection.value!!
        phone.disconnect(gateway)
        phone.connect(gateway)
        val tools = setOf(PhoneTool.READ)
        val fresh = phone.arm(chat, fixture, tools, phone.connection.value)
        assertTrue(runCatching { phone.arm(chat, fixture, tools, stale) }.exceptionOrNull() is Problem)
        phone.interrupt(old)
        phone.disconnect(old)
        assertSame(fresh, phone.available(chat))
        phone.interrupt(gateway)
        assertNull(phone.permit.value)
        assertSame(gateway, phone.connection.value?.gateway)
        phone.disconnect(gateway)
        assertNull(phone.connection.value)
    }

    @Test fun deviceRefusalStopAndRevocationAreFinal() {
        val gateway = FakePhone()
        engine.phone.connect(gateway)
        fun ask(): Approval {
            val chat = Chat(assistant = "b")
            engine.phone.arm(chat, fixture, setOf(PhoneTool.READ))
            engine.send(chat, o.copy(background = true), "phone-read-test")
            await { chat.id in engine.approvals.value }
            return engine.approvals.value.getValue(chat.id)
        }
        val denied = ask()
        engine.answer(denied, Answer(false))
        await { engine.active.value.isEmpty() }
        assertEquals("已拒绝", dao.history(denied.chatId).last().steps().single().status)
        val stopped = ask()
        engine.stop(stopped.chatId)
        await { engine.active.value.isEmpty() && engine.phone.permit.value == null }
        engine.answer(stopped, Answer(true))
        assertTrue(gateway.calls.isEmpty())
        gateway.hold = true
        val revoked = ask()
        engine.answer(revoked, Answer(true))
        await { gateway.calls.size == 1 }
        engine.phone.disconnect(gateway)
        await { engine.active.value.isEmpty() }
        assertEquals(STOPPED, dao.history(revoked.chatId).last().status)
        assertNull(engine.phone.permit.value)
        assertEquals(3, server.requests.size)
    }

    @Test fun approvedWindowImageIsOnlyInToolFollowup() {
        val gateway = FakePhone()
        val chat = Chat(assistant = "b")
        engine.phone.connect(gateway)
        engine.phone.arm(chat, fixture, setOf(PhoneTool.CAPTURE, PhoneTool.READ))
        engine.send(chat, o.copy(background = true), "phone-image-test")
        await { chat.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(chat.id), Answer(true))
        await { dao.history(chat.id).lastOrNull()?.status == COMPLETE }
        val encoded = java.util.Base64.getEncoder().encodeToString("temporary-image".toByteArray())
        assertTrue("data:image/jpeg;base64,$encoded" in server.requests.last())
        assertFalse(encoded in server.requests.first())
        assertTrue(dao.history(chat.id).all { encoded !in it.toString() && it.pictures.isEmpty() })
    }

    @Test fun commandLogAndStopAcrossChatTurns() {
        Assume.assumeTrue(app.terminal.available())
        val client = app.terminal
        runBlocking { client.call("install") }
        val area = WorkArea(title = "后台任务")
        dao.addArea(area)
        dao.bind("b", area.id)
        dao.saveGrant(dao.grant("b")!!.change(FileTool.RUN, true, true))
        val chat = Chat(assistant = "b")
        val key = dao.fileAccess("b", chat.id)!!.terminalScope(chat.id)
        server.terminalArgs = """{"command":"echo LOG_BEGIN; seq 1 8000; echo JOB_ALIVE; sleep 120"}"""
        fun sendAndAwait(turn: Int) {
            engine.send(dao.chat(chat.id) ?: chat, o, "terminal-run-test")
            await { dao.history(chat.id).let { it.size == turn * 2 && it.last().status == COMPLETE } && chat.id !in engine.active.value }
        }
        sendAndAwait(1)
        val task = runBlocking { client.call(scope = key).getStringArrayList("ids")!!.single() }
        try {
            await { runBlocking { client.call(id = task, scope = key) }.getString("log").orEmpty().contains("JOB_ALIVE") }
            dao.saveGrant(dao.grant("b")!!.change(FileTool.LOG, true, true).change(FileTool.STOP, true, true))
            server.terminalArgs = """{"task":"$task"}"""
            server.terminalTool = "nyx_terminal_log"
            sendAndAwait(2)
            val log = dao.history(chat.id).last().steps().single()
            assertTrue(log.output.endsWith("8000\nJOB_ALIVE\n"))
            assertTrue(log.output.startsWith("任务 $task · 后台运行中\n【仅显示最近的终端日志】\n"))
            assertFalse("LOG_BEGIN" in log.output)
            assertTrue(log.output.length <= TOOL_OUTPUT_LIMIT)
            assertTrue(kotlinx.serialization.json.Json.encodeToString("已完成：${log.output}") in server.requests.last())
            server.terminalTool = "nyx_terminal_stop"
            sendAndAwait(3)
            assertEquals("已完成", dao.history(chat.id).last().steps().single().status)
            await { runBlocking { client.call(id = task, scope = key).containsKey("exit") } }
        } finally { runBlocking { client.call("close", task) } }
    }

    @Test fun commandApprovalAndDenial() {
        Assume.assumeTrue(app.terminal.available())
        val client = app.terminal
        runBlocking { client.call("install") }
        val space = WorkArea(title = "命令")
        dao.addArea(space)
        dao.bind("b", space.id)
        dao.saveGrant(dao.grant("b")!!.change(FileTool.RUN, true))
        val first = Chat(assistant = "b")
        val access = dao.fileAccess("b", first.id)!!
        val scope = access.terminalScope(first.id)
        engine.send(first, o, "terminal-run-test")
        await { first.id in engine.approvals.value }
        assertTrue(runBlocking { client.call(scope = scope).getStringArrayList("ids")!!.isEmpty() })
        val approval = engine.approvals.value.getValue(first.id)
        assertEquals("nyx_terminal_run", approval.call.name)
        engine.answer(approval, Answer(false))
        await { dao.history(first.id).last().status == COMPLETE }
        assertTrue(runBlocking { client.call(scope = scope).getStringArrayList("ids")!!.isEmpty() })
        val next = Chat(assistant = "b")
        engine.send(next, o, "terminal-run-test")
        await { next.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(next.id), Answer(true))
        await { dao.history(next.id).last().status == COMPLETE }
        val token = access.terminalScope(next.id)
        val task = runBlocking { client.call(scope = token).getStringArrayList("ids")!!.single() }
        try {
            assertTrue(server.requests.last().contains("任务 "))
            assertTrue(server.requests.last().contains("退出码 17"))
            assertTrue(server.requests.last().contains("isolated-output"))
            assertTrue(runCatching { runBlocking { client.call(id = task, scope = scope) } }.isFailure)
            assertTrue(runCatching { runBlocking { client.call("stop", task, scope) } }.isFailure)
        } finally { runBlocking { client.call("close", task) } }
    }

    @Test fun workspaceToolsOperateInTheChosenFolderAcrossTurns() {
        val area = WorkArea(title = "工作区流程")
        val root = File(app.noBackupFilesDir, "areas/" + area.id)
        val chat = Chat(assistant = "b")
        val folder = File(root, "chosen")
        fun turn(tool: FileTool, args: String, approve: Boolean = true): String {
            server.fileCall = tool to args
            val count = dao.history(chat.id).size
            engine.send(dao.chat(chat.id) ?: chat, o, "文件工具 ${tool.title}")
            await { chat.id in engine.approvals.value }
            val pending = engine.approvals.value.getValue(chat.id)
            assertEquals(tool.id, pending.call.name)
            assertTrue(pending.title, "工作区流程/chosen" in pending.title)
            engine.answer(pending, Answer(approve))
            await {
                val messages = dao.history(chat.id)
                messages.size == count + 2 && messages.last().status == COMPLETE && chat.id !in engine.active.value
            }
            val step = dao.history(chat.id).last().steps().single()
            assertEquals(if (approve) "已完成" else "已拒绝", step.status)
            val response = kotlinx.serialization.json.Json.encodeToString("${step.status}：${step.output}")
            assertTrue(response in server.requests.last())
            return step.output
        }
        try {
            dao.addArea(area)
            dao.bind("b", area.id)
            val grant = FileTool.entries.filterNot { it.terminal }.fold(dao.grant("b")!!) { grant, tool ->
                grant.change(tool, true)
            }
            dao.saveGrant(grant)
            FileOperations.run(app, area) { it.mkdir("chosen"); it.save("outside.txt", "private-parent") }
            dao.chooseDirectory(chat, area.id, "chosen")
            turn(FileTool.MKDIR, """{"path":"notes"}""")
            assertTrue(File(folder, "notes").isDirectory)
            turn(FileTool.WRITE, """{"path":"notes/a.txt","content":"one moon"}""")
            assertTrue("a.txt" in turn(FileTool.LIST, """{"path":"notes","offset":0}"""))
            turn(FileTool.EDIT, """{"path":"notes/a.txt","before":"moon","after":"🌙"}""")
            assertEquals("one 🌙", File(folder, "notes/a.txt").readText())
            turn(FileTool.MOVE, """{"path":"notes/a.txt","destination":"b.txt"}""")
            assertFalse(File(folder, "notes/a.txt").exists())
            assertTrue("one 🌙" in turn(FileTool.READ, """{"path":"b.txt","offset":0}"""))
            turn(FileTool.DELETE, """{"path":"b.txt"}""", approve = false)
            assertEquals("one 🌙", File(folder, "b.txt").readText())
            turn(FileTool.DELETE, """{"path":"b.txt"}""")
            assertFalse(File(folder, "b.txt").exists())
            assertEquals("private-parent", File(root, "outside.txt").readText())
            assertTrue(server.requests.none { "private-parent" in it || root.path in it })
        } finally { root.deleteRecursively() }
    }

    @Test fun fileScopeAndRevocationAreCheckedAtApprovalAndReadback() {
        val space = WorkArea(title = "测试工作区")
        val chat = Chat(assistant = "b")
        val root = File(app.noBackupFilesDir, "areas/" + space.id)
        try {
            dao.addArea(space)
            dao.bind("b", space.id)
            dao.saveGrant(dao.grant("b")!!.change(FileTool.WRITE, true).change(FileTool.READ, true, true))
            dao.chooseDirectory(chat, space.id, "sub")
            FileOperations.run(app, space) { it.mkdir("sub"); it.save("note.md", "not-for-model") }
            engine.send(chat, o, "work-write-test")
            await { chat.id in engine.approvals.value }
            val call = engine.approvals.value.getValue(chat.id)
            assertTrue("测试工作区/sub" in call.title)
            assertFalse(File(root, "sub/note.md").exists())
            engine.answer(call, Answer(true))
            await { dao.history(chat.id).last().status == COMPLETE }
            assertEquals("created-in-folder", File(root, "sub/note.md").readText())
            assertEquals("not-for-model", File(root,"note.md").readText())
            val reader = Chat(assistant = "b")
            dao.chooseDirectory(reader, space.id, "sub")
            engine.send(reader, o, "work-read-test")
            await { dao.history(reader.id).lastOrNull()?.status == COMPLETE }
            assertTrue("created-in-folder" in server.requests.last())
            assertTrue(server.requests.none { "not-for-model" in it })
            val revoked = Chat(assistant = "b")
            engine.send(revoked, o, "work-write-test")
            await { revoked.id in engine.approvals.value }
            val pending = engine.approvals.value.getValue(revoked.id)
            dao.bind("b", null)
            assertNull(dao.directory(chat.id))
            engine.answer(pending, Answer(true))
            await { dao.history(revoked.id).last().status == FAILED }
            assertEquals("not-for-model", File(root, "note.md").readText())
            assertNull(dao.fileAccess("main", revoked.id))
        } finally { root.deleteRecursively() }
    }

    @Test fun searchAndFetchUseDistinctRequestsWithoutLeakingHistory() {
        val config = WebConfig(
            WebAccess(WebService.KIMI_PRO, server.base + "/kimi-pro"),
            WebAccess(WebService.TINYFETCH, server.base + "/tiny-fetch"), count = 3
        )
        val options = o.copy(web = kotlinx.serialization.json.Json.encodeToString(config))
        val chat = Chat("web-switch", "b", webMode = WebMode.SEARCH)
        dao.put(chat)
        engine.send(chat, options, "lookup-first")
        await { dao.history(chat.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
        assertTrue(server.requests.first().contains("\"text_query\":\"lookup-first\""))
        assertTrue(server.requests.first().contains("\"limit\":3"))
        assertTrue(server.requests[1].contains("evidence-a") && server.requests[1].contains("evidence-b"))
        assertEquals("Kimi test", dao.history(chat.id).last().references().single().title)
        val read = dao.chat(chat.id)!!.copy(webMode = WebMode.READ)
        dao.put(read)
        engine.send(read, options, "private-prompt https://example.org/one https://example.org/two")
        await { dao.history(chat.id).size == 4 && dao.history(chat.id).last().status == COMPLETE }
        assertEquals(4, server.requests.size)
        assertEquals("""{"urls":["https://example.org/one"]}""", server.requests[2].substringAfter('\n'))
        assertTrue("tiny-body" in server.requests.last())
        assertFalse("evidence-a" in server.requests.last())
        assertEquals("https://example.org/one", dao.history(chat.id).last().references().single().url)
    }

    @Test fun nativeReadChecksTheUrlBeforeSendingAndMergesLateCitations() {
        dao.put(p.switchTo(Protocol.RESPONSES))
        val chat = Chat(assistant = "b", webMode = WebMode.URL)
        engine.send(chat, o, "native-page-test")
        await { errors.isNotEmpty() }
        assertTrue(server.requests.isEmpty())
        assertTrue(dao.history(chat.id).isEmpty())
        engine.send(chat, o, "native-page-test 请读 https://example.org/doc")
        // The initial transaction inserts the RUNNING placeholder before
        // the active task is published. Only inspect a terminal reply.
        await { dao.history(chat.id).let { it.size == 2 && it.last().status != RUNNING } && engine.active.value.isEmpty() }
        val answer = dao.history(chat.id).last()
        assertEquals(answer.error, COMPLETE, answer.status)
        assertEquals("网页回答 [1]", answer.body)
        assertEquals(Reference("原文标题", "https://example.org/doc", "网页节选"), answer.references().single())
        val request = server.requests.single()
        assertTrue(request.startsWith("POST /custom/v1/responses "))
        assertTrue("web_search" in request && "https://example.org/doc" in request)
        assertTrue("请用可用的网页工具" in request)
    }

    @Test fun externalLookupOnlyReceivesCurrentTextAndPersistsSources() {
        val config = WebConfig(WebAccess(WebService.TAVILY, server.base + "/lookup"))
        val options = o.copy(web = kotlinx.serialization.json.Json.encodeToString(config))
        val first = Chat("web", "b", webMode = WebMode.SEARCH)
        dao.put(first)
        dao.put(Message(chat = first.id, seq = 1, role = USER, body = "previous-turn"))
        dao.put(Memory(owner = "b", title = "private-note"))
        dao.put(dao.assistant("b")!!.copy(memory = "private"))
        engine.send(first, options, "query-now")
        await { dao.history(first.id).lastOrNull()?.let { it.role == BOT && it.status == COMPLETE } == true }
        assertEquals(2, server.requests.size)
        val lookup = server.requests.first()
        assertTrue("/lookup" in lookup && "query-now" in lookup)
        assertFalse(listOf("isolated", "previous-turn", "private-note").any { it in lookup })
        val answer = server.requests.last()
        assertTrue(listOf("isolated", "previous-turn", "private-note", "evidence-3481").all { it in answer })
        assertEquals("https://example.org/test", dao.history(first.id).last().references().single().url)
        assertEquals("query-now", dao.history(first.id)[1].body)
        engine.send(dao.chat(first.id)!!, options, "no-results")
        await { dao.history(first.id).lastOrNull()?.status == FAILED }
        assertEquals(3, server.requests.size)
        assertFalse("evidence-3481" in server.requests.last())
        assertTrue(dao.history(first.id).last().error.contains("未找到"))
    }

    @Test fun readerReceivesOnlyFirstUrlAndDoesNotReplayWebEvidence() {
        val config = WebConfig(reader = WebAccess(WebService.FIRECRAWL, server.base + "/scrape"))
        val options = o.copy(web = kotlinx.serialization.json.Json.encodeToString(config))
        val first = Chat("read", "b", webMode = WebMode.READ)
        engine.send(first, options, "summarize https://example.org/news and https://second.test")
        await { dao.history(first.id).lastOrNull()?.let { it.role == BOT && it.status == COMPLETE } == true }
        val request = server.requests.first()
        assertTrue("https://example.org/news" in request && "/scrape" in request)
        assertFalse("summarize" in request || "second.test" in request || "isolated" in request)
        assertTrue("page-body" in server.requests.last())
        assertEquals("web", dao.history(first.id).last().references().single().title)
        val off = dao.chat(first.id)!!.copy(webMode = null)
        dao.put(off)
        engine.send(off, options, "continue")
        await { dao.history(first.id).let { it.size == 4 && it.last().status == COMPLETE } && engine.active.value.isEmpty() }
        assertFalse("page-body" in server.requests.last())
        assertEquals(3, server.requests.size)
    }

    private fun withTools() {
        dao.put(dao.assistant("b")!!.withTools(setOf(LocalTool.TIME, LocalTool.ASK)))
    }

    @Test fun approvalIsOneShotIsolatedAndRevokedOnStop() {
        withTools()
        val first = Chat("approve-1", "b")
        val second = Chat("approve-2", "b")
        engine.send(first, o, "time")
        engine.send(second, o, "time")
        await { engine.approvals.value.size == 2 }
        val a = engine.approvals.value.getValue(first.id)
        val b = engine.approvals.value.getValue(second.id)
        assertEquals(2, server.requests.size)
        engine.answer(a.copy(chatId = second.id), Answer(true))
        engine.stop(second.id)
        engine.answer(b, Answer(true))
        engine.answer(a, Answer(true))
        engine.answer(a, Answer(true))
        await { engine.active.value.isEmpty() }
        assertEquals(3, server.requests.size)
        assertEquals("工具完成", dao.history(first.id).last().body)
        assertEquals(2, dao.turnMetrics(dao.history(first.id).last().id).size)
        val result = dao.history(first.id).last().steps().single()
        assertEquals("已完成", result.status)
        assertTrue(result.output in server.requests.last())
        assertEquals(STOPPED, dao.history(second.id).last().status)
        assertTrue(engine.approvals.value.isEmpty())
    }

    @Test fun refusalAndQuestionsAreReturnedToModel() {
        withTools()
        val c = Chat("deny", "b")
        engine.send(c, o, "time")
        await { c.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(c.id), Answer(false, "不需要"))
        await { engine.active.value.isEmpty() }
        assertEquals("已拒绝", dao.history(c.id).last().steps().single().status)
        assertTrue("不需要" in server.requests.last())
        engine.send(Chat("ask", "b"), o, "questions-test")
        await { "ask" in engine.approvals.value }
        val pending = engine.approvals.value.getValue("ask")
        assertEquals(listOf("一","二"), pending.questions)
        engine.answer(pending, Answer(true, values = listOf("春", "秋")))
        await { engine.active.value.isEmpty() }
        assertTrue("春" in server.requests.last() && "秋" in server.requests.last())
    }

    @Test fun disabledOrRevokedToolNeverExecutes() {
        withTools()
        engine.send(Chat("disabled", "b"), o, "forbidden-test")
        await { dao.history("disabled").lastOrNull()?.status == FAILED }
        assertTrue(engine.approvals.value.isEmpty())
        engine.send(Chat("revoke", "b"), o, "time")
        await { "revoke" in engine.approvals.value }
        dao.put(dao.assistant("b")!!.withTools(emptySet()))
        engine.answer(engine.approvals.value.getValue("revoke"), Answer(true))
        await { engine.active.value.isEmpty() }
        assertEquals(FAILED, dao.history("revoke").last().status)
        assertEquals(2, server.requests.size)
    }

    @Test fun invalidArgumentsAndChangedSkillCannotExposePrivateData() {
        val skill = SkillPack("sample", "help", "private_old", enabled = true, id = "demo")
        dao.put(dao.assistant("b")!!.skills(listOf(skill)).withTools(setOf(LocalTool.ASK)))
        server.localCall = LocalTool.ASK to """{"questions":[123]}"""
        engine.send(Chat("malformed", "b"), o, "invalid")
        await { dao.history("malformed").lastOrNull()?.status == FAILED }
        assertTrue(engine.approvals.value.isEmpty())
        server.localCall = null
        val chat = Chat("changed-skill", "b")
        engine.send(chat, o, "skill-test")
        await { chat.id in engine.approvals.value }
        val approval = engine.approvals.value.getValue(chat.id)
        assertEquals("private_old", approval.excerpt?.output)
        dao.put(dao.assistant("b")!!.skills(listOf(skill.copy(body = "private_new"))))
        engine.answer(approval, Answer(true))
        await { dao.history(chat.id).lastOrNull()?.status == FAILED }
        assertEquals(2, server.requests.size)
        assertTrue(server.requests.none { "private_" in it })
        assertTrue(dao.history(chat.id).none { "private_" in it.trace.orEmpty() })
    }

    @Test fun skillBodyNotSharedBeforeApproval() {
        val skill = SkillPack("sample", "help", "private_instructions", enabled = true, id = "demo")
        dao.put(dao.assistant("b")!!.skills(listOf(skill)))
        val c = Chat("skill", "b")
        engine.send(c, o, "skill-test")
        await { c.id in engine.approvals.value }
        assertFalse("private_instructions" in server.requests.single())
        engine.answer(engine.approvals.value.getValue(c.id), Answer(true))
        await { engine.active.value.isEmpty() }
        assertTrue("private_instructions" in server.requests.last())
        assertEquals(COMPLETE, dao.history(c.id).last().status)
    }

    @Test fun longMcpResultIsMarkedOnceInBothTraceAndModelInput() {
        val tool = McpTool("sample", "sample", kotlinx.serialization.json.buildJsonObject {}, enabled = true)
        val config = McpServer("test", server.base + "/mcp", tools = listOf(tool), id = "demo")
        dao.put(dao.assistant("b")!!.servers(listOf(config)))
        server.toolResult = "mcp-evidence-" + "📌".repeat(11000) + "-end-marker"
        val chat = Chat(assistant = "b")
        engine.send(chat, o, "mcp-test")
        await { chat.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(chat.id), Answer(true))
        await { chat.id !in engine.active.value }
        val reply = dao.history(chat.id).last()
        assertEquals(reply.error, COMPLETE, reply.status)
        val step = reply.steps().single()
        assertEquals("已完成", step.status)
        assertTrue(step.output.startsWith("【工具结果过长"))
        assertEquals(server.toolResult.toolOutput(), step.output)
        assertFalse("-end-marker" in step.output)
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(server.requests.last().substringAfter('\n'))
            as kotlinx.serialization.json.JsonObject
        val messages = payload.array("messages")!!.map { it as kotlinx.serialization.json.JsonObject }
        val actual = messages.single { it.string("role") == "tool" }.string("content")
        assertEquals("已完成：${step.output}", actual)
        assertEquals(1, server.requests.count { "tools/call" in it })
    }

    @Test fun unknownSecondToolPreventsAutomaticMcpCallInSameBatch() {
        val tool = McpTool("sample", "sample", kotlinx.serialization.json.buildJsonObject {}, enabled = true, approve = false)
        val config = McpServer("test", server.base + "/mcp", tools = listOf(tool), id = "demo")
        dao.put(dao.assistant("b")!!.servers(listOf(config)))
        val chat = Chat(assistant = "b")
        engine.send(chat, o, "tool-stream-mixed")
        await { dao.history(chat.id).lastOrNull()?.status == FAILED }
        val reply = dao.history(chat.id).last()
        assertTrue(reply.error.orEmpty().contains("未启用"))
        assertEquals("正在查询\n\n", reply.body)
        assertNull(reply.trace)
        assertEquals(1, server.requests.size)
        assertTrue(engine.approvals.value.isEmpty())
    }

    @Test fun remoteServerCalledOnlyAfterApproval() {
        val tool = McpTool("sample", "sample", kotlinx.serialization.json.buildJsonObject {}, enabled = true)
        val config = McpServer("test", server.base + "/mcp", tools = listOf(tool), id = "demo")
        dao.put(dao.assistant("b")!!.servers(listOf(config)))
        val c = Chat("remote", "b")
        engine.send(c, o, "mcp-test")
        await { c.id in engine.approvals.value }
        assertEquals(1, server.requests.size)
        engine.answer(engine.approvals.value.getValue(c.id), Answer(true))
        await { engine.active.value.isEmpty() }
        assertTrue("mcp-evidence" in server.requests.last())
        assertEquals(1, server.requests.count { "tools/call" in it })
        assertEquals(COMPLETE, dao.history(c.id).last().status)
    }

    @Test fun deletingAnEarlierPictureInvalidatesShiftedDraftNumbersBeforeAnyRequest() {
        dao.put(dao.assistant("b")!!.copy(drawing = true))
        val draft = "合成".withReferences(listOf(ImageUse(2, "主体")))
        val chat = Chat(assistant = "b", draft = draft)
        dao.put(chat)
        val rows = (1L..3L).map { Message(chat = chat.id, seq = it, role = BOT, pictures = "$it.jpg") }
        rows.forEach { dao.put(it) }
        engine.delete(chat.id, rows.first())
        await { dao.history(chat.id).size == 2 }
        val next = dao.chat(chat.id)!!
        assertTrue(next.draft.needsImageReview())
        assertEquals(draft.drawingDraft(), next.draft.drawingDraft())
        engine.send(next, o, next.draft)
        await { errors.size == 1 }
        assertTrue("重新核对" in errors.single())
        val invalid = "合成".withReferences(listOf(ImageUse(3, "不存在")))
        engine.send(next, o, invalid)
        await { errors.size == 2 }
        assertTrue("重新选择" in errors.last())
        assertTrue(server.requests.isEmpty())
        assertEquals(next, dao.chat(chat.id))
    }

    @Test fun retryOrQueuedDrawingCannotReuseTheNumberOfADraftPicture() {
        val draft = "海报".withReferences(listOf(ImageUse(1, "主体")))
        val chat = Chat(assistant = "b", draft = draft)
        val answer = Message(chat = chat.id, role = BOT, seq = 2, pictures = "art.jpg")
        dao.put(chat)
        dao.put(Message(chat = chat.id, role = USER, seq = 1, body = "again"))
        dao.put(answer)
        engine.send(chat, o, "", answer.id)
        await { dao.history(chat.id).last().id != answer.id && engine.active.value.isEmpty() }
        assertTrue(dao.chat(chat.id)!!.draft.needsImageReview())
        dao.put(dao.assistant("b")!!.copy(drawing = true, imageModel = "m"))
        val queued = Chat(assistant = "b", draft = draft, pictures = "next.jpg", queue = listOf("draw-test").encodeQueue())
        dao.put(queued)
        engine.resume(queued, o)
        await { queued.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(queued.id), Answer(false))
        await { queued.id !in engine.active.value }
        val saved = dao.chat(queued.id)!!
        assertTrue(saved.draft.needsImageReview())
        assertEquals(draft.drawingDraft(), saved.draft.drawingDraft())
        assertEquals("next.jpg", saved.pictures)
    }

    @Test fun drawingUsesAssistantOverrideAndApprovedReferenceOrder() {
        LocalModel().use { art ->
            val source = files.save(android.graphics.Bitmap.createBitmap(12, 7, android.graphics.Bitmap.Config.ARGB_8888))
            art.jpeg = files.file(source).readBytes()
            dao.put(Provider("art", "drawing", art.base))
            dao.put(Model("im", "art", "image-special"))
            dao.put(dao.assistant("b")!!.copy(drawing = true, imageModel = "im"))
            val chat = Chat("canvas", "b")
            engine.send(chat, o.copy(imageModel = "missing"), "draw-test")
            await { chat.id in engine.approvals.value }
            val plan = engine.approvals.value.getValue(chat.id)
            assertTrue(plan.drawing!!.refs.isEmpty())
            assertTrue(art.requests.isEmpty())
            engine.answer(plan, Answer(true))
            await { engine.active.value.isEmpty() }
            val first = dao.history(chat.id).last()
            assertEquals(first.error, COMPLETE, first.status)
            assertTrue(files.file(first.pictures).isFile)
            assertTrue(art.requests.single().contains("/images/generations"))
            assertTrue("image-special" in art.requests.single())
            assertEquals(30L, dao.allUsage().single { it.purpose == "drawing" }.tokens)
            dao.put(dao.chat(chat.id)!!.copy(pictures = source))
            server.drawArgs = """{"prompt":"融合","references":[2,1],"purposes":["主体","背景"]}"""
            engine.send(dao.chat(chat.id)!!, o, "图 2 用作主体，图 1 用作背景")
            await { chat.id in engine.approvals.value }
            val edit = engine.approvals.value.getValue(chat.id)
            assertEquals(listOf(source, first.pictures), edit.drawing!!.refs.map { it.first.file })
            engine.answer(edit, Answer(true))
            await { engine.active.value.isEmpty() }
            val reply = dao.history(chat.id).last()
            assertEquals(reply.error, COMPLETE, reply.status)
            assertTrue(files.file(reply.pictures).isFile)
            assertNotEquals(first.pictures, reply.pictures)
            val upload = art.requests.last()
            assertTrue("/images/edits" in upload && "图2" in upload && "图1" in upload)
            assertTrue(upload.indexOf("reference-1.jpg") in 1 until upload.indexOf("reference-2.jpg"))
            assertFalse("isolated" in upload || "draw-test" in upload)
            engine.send(dao.chat(chat.id)!!, o, "改一下这张")
            await { dao.history(chat.id).last().body == CLARIFY_DRAW }
            assertEquals(2, art.requests.size)
            assertTrue(engine.approvals.value.isEmpty())
        }
    }

    @Test fun drawingRejectAndStaleConfigurationNeverUpload() {
        dao.put(dao.assistant("b")!!.copy(drawing = true))
        val chat = Chat("reject-art", "b")
        val opts = o.copy(imageModel = "m")
        engine.send(chat, opts, "draw-test")
        await { chat.id in engine.approvals.value }
        val approval = engine.approvals.value.getValue(chat.id)
        engine.answer(approval, Answer(false))
        await { engine.active.value.isEmpty() }
        assertEquals("已拒绝", dao.history(chat.id).last().steps().single().status)
        engine.send(dao.chat(chat.id)!!, opts, "draw-test")
        await { chat.id in engine.approvals.value }
        val second = engine.approvals.value.getValue(chat.id)
        dao.put(dao.assistant("b")!!.copy(drawing = false))
        engine.answer(second, Answer(true))
        await { engine.active.value.isEmpty() }
        assertEquals(FAILED, dao.history(chat.id).last().status)
        assertTrue(server.requests.none { "/images/" in it })
    }

    @Test fun memoryToolsRequireApprovalForAllWrites() {
        val owner = dao.assistant("b")!!.copy(memory = "private", memoryTools = true)
        dao.put(owner)
        val chat = Chat("m-tools", "b")
        fun request(action: String, approve: Boolean) {
            server.memoryAction = action
            engine.send(dao.chat(chat.id) ?: chat, o, "memory-test")
            await { chat.id in engine.approvals.value }
            val approval = engine.approvals.value.getValue(chat.id)
            assertEquals("修改私有记忆", approval.title)
            engine.answer(approval, Answer(approve))
            await { engine.active.value.isEmpty() }
            assertNull(dao.history(chat.id).last().pendingLibrary)
        }
        request("add", false)
        assertTrue(dao.library("b").isEmpty())
        request("add", true)
        assertEquals("add", dao.library("b").single().summary)
        request("edit", true)
        assertEquals("edit", dao.library("b").single().summary)
        request("delete", false)
        assertEquals(1, dao.library("b").size)
        request("delete", true)
        assertTrue(dao.library("b").isEmpty())
        assertTrue(dao.library(GLOBAL_LIBRARY).isEmpty())
    }

    @Test fun memoryBatchUsesSelectedModelAndRetriesWithoutLosingTurns() {
        val owner = dao.assistant("b")!!.copy(memory = "private")
        val c = Chat("m-work", "b")
        dao.put(owner)
        dao.put(Memory(owner = GLOBAL_LIBRARY, title = "global-only"))
        dao.put(Memory(owner = "main", title = "private-A"))
        dao.put(model.copy(id = "mm", remote = "organizer"))
        engine.send(c, o, "我喜欢黑咖啡")
        await { dao.history(c.id).lastOrNull()?.pendingLibrary == "b" && engine.active.value.isEmpty() }
        val opts = o.copy(memoryModel = "mm")
        server.memoryResult = "bad"
        engine.organize(c.id, owner, opts)
        await { dao.chat(c.id)?.memoryFailure != null && engine.active.value.isEmpty() }
        val pending = runBlocking { dao.pendingTurns("b", "b").first() }
        assertEquals(1, pending.single().count)
        assertTrue(dao.library("b").isEmpty())
        assertTrue("organizer" in server.requests.last() && "我喜欢黑咖啡" in server.requests.last())
        assertFalse("private-A" in server.requests.last() || "global-only" in server.requests.last())
        server.memoryResult = """[{"title":"咖啡","summary":"黑咖啡"}]"""
        engine.organize(c.id, owner, opts)
        await { dao.library("b").isNotEmpty() && engine.active.value.isEmpty() }
        assertNull(dao.chat(c.id)!!.memoryFailure)
        assertTrue(runBlocking { dao.pendingTurns("b","b").first() }.isEmpty())
        assertEquals(2, dao.allUsage().count { it.purpose == "memory" })
    }

    @Test fun autoMemoryHonorsIdleAndScopeChangeWhileResponseInFlight() {
        dao.put(dao.assistant("b")!!.copy(memory = "private", autoMemory = true))
        val c = Chat("m-auto", "b")
        server.memoryHold = true
        engine.send(c, o, "first coffee")
        await { server.requests.any { MEMORY_WORK in it } }
        engine.updateMemorySettings("b") { it.copy(memory = "global") }
        await { engine.active.value.isEmpty() && dao.assistant("b")!!.memory == "global" }
        server.gate.countDown()
        assertTrue(dao.allMemories().isEmpty())
        assertEquals("b", dao.history(c.id).last().pendingLibrary)
        assertTrue(runBlocking { dao.pendingTurns("b",GLOBAL_LIBRARY).first() }.isEmpty())
        engine.send(dao.chat(c.id)!!, o, "second coffee")
        await { dao.library(GLOBAL_LIBRARY).isNotEmpty() && engine.active.value.isEmpty() }
        assertTrue("second coffee" in server.requests.last())
        assertFalse("first coffee" in server.requests.last())
        assertTrue(dao.library("b").isEmpty())
        assertEquals(1, runBlocking { dao.pendingTurns("b","b").first().single().count })
    }

    @Test fun rejectingMemoryWriteDoesNotTriggerAutoOrganizer() {
        dao.put(dao.assistant("b")!!.copy(memory = "private", memoryTools = true, autoMemory = true))
        val c = Chat("m-rejected", "b")
        engine.send(c, o, "memory-test")
        await { c.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(c.id), Answer(false))
        await { engine.active.value.isEmpty() }
        Thread.sleep(650)
        assertFalse(server.requests.any { MEMORY_WORK in it })
        assertTrue(dao.library("b").isEmpty())
    }

    @Test fun staleBatchDoesNotCancelOrDeleteOtherConversations() {
        val first = Chat(assistant = "main")
        val other = Chat(assistant = "b", title = "other")
        val keep = Chat(assistant = "b", title = "keep")
        dao.put(other)
        dao.put(keep)
        engine.send(first, o, "hold-batch")
        await { dao.history(first.id).lastOrNull()?.body == "收到" }
        val snapshot = mapOf(first.id to first.assistant, other.id to other.assistant)
        dao.put(other.copy(assistant = "main"))
        engine.removeChats(snapshot)
        await { errors.any { "所属助手已变更" in it } }
        assertTrue(first.id in engine.active.value)
        assertEquals(RUNNING, dao.history(first.id).last().status)
        assertNotNull(dao.chat(other.id))
        engine.removeChats(snapshot + (other.id to "main"))
        await { dao.chat(first.id) == null && dao.chat(other.id) == null }
        assertTrue(dao.history(first.id).isEmpty())
        assertTrue(engine.active.value.isEmpty())
        assertEquals(keep, dao.chat(keep.id))
    }

    @Test fun threeParallelStopOneRewindAnother() {
        val chats = listOf(Chat("first", "main"), Chat("second", "main"), Chat("third", "b"))
        chats.forEach { engine.send(it, o, "hold-" + it.id) }
        await { chats.all { dao.history(it.id).lastOrNull()?.body == "收到" } }
        assertEquals(3, engine.active.value.size)
        assertTrue(server.requests.all { it.startsWith("POST /custom/v1/chat/completions") })
        assertEquals(1, server.requests.count { "isolated" in it })
        assertTrue(server.requests.all { Regex("hold-").findAll(it).count() == 1 })
        engine.stop("first")
        engine.rewind("second", dao.history("second").first().id)
        await { engine.active.value.size == 1 }
        server.gate.countDown()
        await { engine.active.value.isEmpty() }
        assertEquals(STOPPED, dao.history("first").last().status)
        assertEquals("收到", dao.history("first").last().body)
        assertTrue(dao.history("second").isEmpty())
        assertEquals("hold-second", dao.chat("second")!!.draft)
        assertEquals("收到！", dao.history("third").last().body)
        assertEquals(COMPLETE, dao.history("third").last().status)
    }

    @Test fun toolBatchSummarizesOnlyPreviouslySentHistoryAndKeepsCurrentTurn() {
        withTools()
        dao.put(dao.assistant("b")!!.copy(limit = 2))
        dao.put(model.copy(window = 11))
        val chat = Chat("tool-summary", "b")
        dao.put(chat)
        val old = listOf("private-old", "private-response", "prior-question", "prior-reply")
        old.forEachIndexed { i, text ->
            dao.put(Message(chat = chat.id, seq = i + 1L, role = if (i % 2 == 0) USER else BOT, body = text))
        }
        engine.send(chat, o.copy(auto = true, threshold = 80), "current-time")
        await { chat.id in engine.approvals.value }
        assertEquals(1, server.requests.size)
        assertTrue("prior-question" in server.requests.single())
        engine.answer(engine.approvals.value.getValue(chat.id), Answer(true))
        await { engine.active.value.isEmpty() }
        assertTrue(errors.toString(), errors.isEmpty())
        assertEquals(3, server.requests.size)
        val summary = server.requests[1]
        assertTrue("只输出摘要" in summary && "prior-question" in summary && "prior-reply" in summary)
        assertFalse("current-time" in summary || "nyx_time" in summary)
        assertTrue(server.requests.none { "private-" in it })
        val last = server.requests.last()
        assertTrue("摘要完成" in last && "prior-question" !in last && "current-time" in last)
        assertTrue("id1" in last && "isolated" in last)
        val saved = dao.history(chat.id)
        assertEquals(old, saved.take(4).map { it.body })
        assertEquals("工具完成", saved.last().body)
        assertTrue(saved.last().steps().single().output in last)
        assertEquals(4L, dao.chat(chat.id)!!.through)
        assertEquals(1, dao.allUsage().count { it.purpose == "summary" })
    }

    @Test fun failedToolSummaryKeepsOriginalContextWithoutRetryOrReexecution() {
        withTools()
        dao.put(model.copy(window = 11))
        server.failSummary = true
        val chat = Chat("fail-tool-summary", "b")
        dao.put(chat)
        dao.put(Message(chat = chat.id, seq = 1L, role = USER, body = "old-fact"))
        engine.send(chat, o.copy(auto = true), "current-time")
        await { chat.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(chat.id), Answer(true))
        await { engine.active.value.isEmpty() }
        assertEquals(3, server.requests.size)
        assertTrue("只输出摘要" in server.requests[1])
        assertTrue("old-fact" in server.requests.last() && "current-time" in server.requests.last())
        assertEquals(0L, dao.chat(chat.id)!!.through)
        assertTrue(errors.single().contains("自动压缩失败"))
        val reply = dao.history(chat.id).last()
        assertEquals("工具完成", reply.body)
        assertEquals(COMPLETE, reply.status)
        assertEquals(1, reply.steps().size)
        assertEquals(0, dao.allUsage().count { it.purpose == "summary" })
    }

    @Test fun firstToolTurnWaitsUntilFinalAnswerToSummarize() {
        withTools()
        dao.put(model.copy(window = 11))
        val chat = Chat("first-tool-summary", "b")
        engine.send(chat, o.copy(auto = true), "first-time")
        await { chat.id in engine.approvals.value }
        engine.answer(engine.approvals.value.getValue(chat.id), Answer(true))
        await { engine.active.value.isEmpty() }
        assertEquals(3, server.requests.size)
        assertTrue("只输出摘要" !in server.requests[1] && "id1" in server.requests[1])
        val summary = server.requests.last()
        assertTrue("只输出摘要" in summary && "first-time" in summary && "工具完成" in summary)
        assertEquals(2L, dao.chat(chat.id)!!.through)
    }

    @Test fun staleCompressionRangeAndSummaryEditsDoNotMutateNewerContent() {
        val chat = Chat("stale", "b")
        dao.put(chat)
        val first = Message(chat = chat.id, seq = 1, role = USER, body = "旧消息")
        dao.put(first)
        dao.put(Message(chat = chat.id, seq = 2, role = BOT, body = "新增回复"))
        engine.compress(chat, o, 0, "测试", listOf(first.id))
        await { errors.size == 1 }
        assertTrue(errors[0].contains("重新核对"))
        assertTrue(server.requests.isEmpty())
        val saved = chat.copy(summary = "新摘要", through = 2L)
        dao.put(saved)
        engine.editSummary(chat.id, "", saved.copy(summary = "旧摘要"))
        await { errors.size == 2 }
        assertEquals(saved, dao.chat(chat.id))
        engine.editSummary(chat.id, "过时的修改", saved.copy(revision = saved.revision + 1))
        await { errors.size == 3 }
        assertEquals(saved, dao.chat(chat.id))
    }

    @Test fun automaticSummaryOneCallAndEditRewind() {
        engine.send(Chat("x","main"), o.copy(auto = true), "one")
        await { dao.chat("x")?.summary == "摘要完成！" && engine.active.value.isEmpty() }
        assertEquals(2, server.requests.size)
        assertTrue(server.requests.all { "\"model\":\"test-vision\"" in it })
        engine.editSummary("x", "edited")
        await { dao.chat("x")?.summary == "edited" }
        engine.send(dao.chat("x")!!, o, "two")
        await { dao.history("x").size == 4 && engine.active.value.isEmpty() && server.requests.size == 3 }
        assertTrue("edited" in server.requests.last())
        assertFalse("\"one\"" in server.requests.last())
        engine.rewind("x", dao.history("x").first().id)
        await { dao.history("x").isEmpty() }
        assertEquals("", dao.chat("x")!!.summary)
        assertEquals("one", dao.chat("x")!!.draft)
    }

    @Test fun summaryFailureRetainsAnswer() {
        server.failSummary = true
        engine.send(Chat("x","main"), o.copy(auto = true), "keep")
        await { errors.isNotEmpty() && engine.active.value.isEmpty() }
        assertEquals(2, server.requests.size)
        assertEquals("收到！", dao.history("x").last().body)
        assertEquals("", dao.chat("x")!!.summary)
    }

    @Test fun audioAndPasteSurviveUnsuitableModelQueueRetrySearchAndRewind() {
        val file = uid() + ".wav"
        files.file(file).writeText("RIFF0000WAVEdata")
        val chat = Chat("mixed", "b", pasted = "attachment-secret", media = file, draft = "提问")
        dao.put(chat)
        engine.send(chat, o, chat.draft)
        await { errors.isNotEmpty() }
        assertTrue("音频" in errors.single())
        assertTrue(server.requests.isEmpty())
        assertEquals(chat, dao.chat(chat.id))
        dao.put(model.copy(audio = true))
        val queued = chat.copy(queue = listOf("queue-only").encodeQueue())
        dao.put(queued)
        engine.resume(queued, o)
        await { server.requests.size == 1 && engine.active.value.isEmpty() }
        assertFalse("attachment-secret" in server.requests.single() || "input_audio" in server.requests.single())
        assertEquals(file, dao.chat(chat.id)!!.media)
        engine.send(dao.chat(chat.id)!!, o, "提问")
        await { server.requests.size == 2 && engine.active.value.isEmpty() }
        val q = dao.history(chat.id)[2]
        assertEquals(file, q.media)
        val found = runBlocking { dao.search("attachment-secret", null).first().single() }
        assertEquals(q, dao.message(found.id))
        assertTrue("attachment-secret" in found.preview)
        assertNull(dao.chat(chat.id)!!.media)
        assertNull(dao.chat(chat.id)!!.pasted)
        engine.send(dao.chat(chat.id)!!, o, "", dao.history(chat.id).last().id)
        await { server.requests.size == 3 && engine.active.value.isEmpty() }
        for (request in server.requests.drop(1)) {
            assertTrue("attachment-secret" in request && "input_audio" in request)
            assertTrue(java.util.Base64.getEncoder().encodeToString(files.file(file).readBytes()) in request)
        }
        engine.rewind(chat.id, q.id)
        await { dao.chat(chat.id)?.pasted != null }
        assertEquals(file, dao.chat(chat.id)!!.media)
        assertEquals("提问", dao.chat(chat.id)!!.draft)
    }

    @Test fun videoOnlyRequiresMatchingProtocolAndCapability() {
        val video = uid() + ".mp4"
        files.file(video).writeText("1234ftypisom1234")
        val chat = Chat("video", "b", media = video)
        dao.put(chat)
        dao.put(model.copy(video = true))
        engine.send(chat, o, "")
        await { errors.isNotEmpty() }
        assertTrue(server.requests.isEmpty())
        dao.put(p.switchTo(Protocol.GEMINI))
        engine.send(chat, o, "")
        await { dao.history(chat.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
        assertTrue("video/mp4" in server.requests.single())
        assertEquals("视频收到", dao.history(chat.id).last().body)
    }

    @Test fun replyFormatCheckPreservesBadOutputAndExcludesUtilityCalls() {
        dao.put(model.copy(output = ReplyFormat.JSON))
        val bad = Chat("jsonbad", "main")
        engine.send(bad, o, "format-test-bad")
        await { dao.history(bad.id).lastOrNull()?.status == FAILED }
        assertEquals("收到！", dao.history(bad.id).last().body)
        assertTrue("JSON" in dao.history(bad.id).last().error)
        val good = Chat("jsongood", "main")
        engine.send(good, o.copy(autoTitle = true), "format-test-good")
        await { server.requests.size == 3 && engine.active.value.isEmpty() }
        assertEquals("""{"ok":true}""", dao.history(good.id).last().body)
        assertEquals(COMPLETE, dao.history(good.id).last().status)
        assertFalse("response_format" in server.requests.last())
    }

    @Test fun incompatibleMediaSwitchKeepsSelectionAndTheWholeDraft() {
        val video = uid() + ".mp4"
        files.file(video).writeText("1234ftypisom1234")
        val chat = Chat(assistant = "main", provider = "p", draft = "视频", media = video, pasted = "文字附件")
        dao.put(chat)
        val provider = p.copy(id = "other").switchTo(Protocol.GEMINI).copy(base = server.base)
        dao.put(provider)
        dao.put(model.copy(id = "wrongProtocol", remote = "wrong", video = true))
        dao.put(model.copy(provider = provider.id, id = "wrongCapability", remote = "unknown", video = false))
        dao.put(model.copy(provider = provider.id, id = "compatible", remote = "compatible", video = true))
        val options = o.copy(inherit = false)
        for (choice in listOf("wrongProtocol", "wrongCapability")) {
            val count = errors.size
            engine.switch(chat, choice, options)
            await { errors.size > count || dao.chat(chat.id) != chat }
            assertEquals(chat, dao.chat(chat.id))
        }
        engine.switch(chat, "compatible", options)
        await { dao.chat(chat.id)?.model == "compatible" }
        assertTrue(server.requests.isEmpty())
        val switched = dao.chat(chat.id)!!
        assertEquals(chat.copy(model = "compatible", provider = provider.id), switched)
        engine.send(switched, options, switched.draft)
        await { dao.history(chat.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
        assertTrue("video/mp4" in server.requests.single() && "文字附件" in server.requests.single())
    }

    @Test fun hiddenImageStillBlocksSecondSwitchAndDefaultFallback() {
        LocalModel().use { other ->
            val next = p.copy(id = "other", base = other.base)
            val visual = model.copy(id = "visual", provider = next.id)
            val text = visual.copy(id = "text", remote = "text", vision = false)
            val unknown = visual.copy(id = "unknown", remote = "unclassified", vision = null)
            dao.put(next)
            listOf(visual, text, unknown).forEach { dao.put(it) }
            val photo = files.save(android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888))
            val original = Chat(assistant = "main", pictures = photo)
            val options = o.copy(inherit = false)
            engine.send(original, options, "private-picture")
            await { dao.history(original.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
            val first = dao.chat(original.id)!!
            engine.switch(first, visual.id, options)
            await { dao.chat(first.id)?.model == visual.id }
            val switched = dao.chat(first.id)!!
            assertEquals(2L, switched.boundary)
            val history = dao.history(first.id)
            for (choice in listOf(text.id, unknown.id, null)) {
                val count = errors.size
                engine.switch(switched, choice, options.copy(global = text.id))
                await { errors.size > count || dao.chat(first.id) != switched }
                assertEquals(switched, dao.chat(first.id))
                assertTrue("图片" in errors.last())
                assertEquals(history, dao.history(first.id))
                assertTrue(other.requests.isEmpty())
            }
            engine.send(switched, options, "fresh-turn")
            await { other.requests.size == 1 && engine.active.value.isEmpty() }
            assertTrue("fresh-turn" in other.requests.single())
            assertFalse("private-picture" in other.requests.single() || "data:image" in other.requests.single())
            assertEquals(photo, dao.history(first.id).first().pictures)
        }
    }

    @Test fun missingPhotoCannotConsumeDraftOrReplaceAnswerOnRetry() {
        val photo = uid() + ".jpg"
        val draft = Chat(assistant = "main", pictures = photo, draft = "等我重新选择", pasted = "保留附件")
        dao.put(draft)
        engine.send(draft, o, draft.draft)
        await { errors.isNotEmpty() || dao.history(draft.id).isNotEmpty() }
        assertEquals(draft, dao.chat(draft.id))
        assertTrue(dao.history(draft.id).isEmpty())
        assertTrue("图片" in errors.single())
        val bitmap = android.graphics.Bitmap.createBitmap(12, 12, android.graphics.Bitmap.Config.ARGB_8888)
        val replacement = files.save(bitmap)
        val ready = draft.copy(pictures = replacement)
        dao.put(ready)
        engine.send(ready, o, ready.draft)
        await { dao.history(draft.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
        val history = dao.history(draft.id)
        val sent = dao.chat(draft.id)!!
        assertTrue(files.file(replacement).delete())
        engine.send(sent, o, "", history.last().id)
        await { errors.size == 2 || dao.chat(sent.id) != sent }
        assertEquals(history, dao.history(sent.id))
        assertEquals(sent, dao.chat(sent.id))
        assertEquals(1, server.requests.size)
    }

    @Test fun deletingEarlierImageStopsRetryAndFlagsRestoredQuestion() {
        dao.put(dao.assistant("b")!!.copy(drawing = true, imageModel = "m"))
        val chat = Chat(assistant = "b")
        val body = "请重新绘制".withReferences(listOf(ImageUse(2, "主体")))
        val prior = Message(chat = chat.id, seq = 1, role = BOT, pictures = "old.jpg")
        val question = Message(chat = chat.id, seq = 3, role = USER, body = body)
        val answer = Message(chat = chat.id, seq = 4, role = BOT, body = "原回复")
        dao.put(chat)
        dao.put(prior)
        dao.put(Message(chat = chat.id, seq = 2, role = BOT, pictures = "subject.jpg,other.jpg"))
        dao.put(question)
        dao.put(answer)
        engine.delete(chat.id, prior)
        await { dao.chat(chat.id)!!.revision != chat.revision }
        val edited = dao.chat(chat.id)!!
        engine.send(edited, o, "", answer.id)
        await { errors.isNotEmpty() || dao.message(answer.id) == null }
        assertEquals(answer, dao.message(answer.id))
        assertTrue("核对" in errors.single())
        assertEquals(body, dao.message(question.id)!!.body)
        assertTrue(server.requests.isEmpty())
        engine.rewind(chat.id, question.id)
        await { dao.chat(chat.id)!!.draft.isNotEmpty() }
        val restored = dao.chat(chat.id)!!.draft
        assertTrue(restored.needsImageReview())
        assertEquals(body.drawingDraft(), restored.drawingDraft())
    }

    @Test fun imagesAndSwitchGuard() {
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        val pic = files.save(bitmap)
        val chat = Chat("c", "main", pictures = pic)
        engine.send(chat, o, "photo")
        await { dao.history("c").lastOrNull()?.status == COMPLETE && server.requests.size == 1 && engine.active.value.isEmpty() }
        assertTrue(server.requests.single().contains("data:image/jpeg;base64,"))
        dao.put(model.copy(id = "txt", remote = "text", vision = false))
        engine.switch(dao.chat("c")!!, "txt", o.copy(inherit = false))
        await { errors.isNotEmpty() }
        assertNull(dao.chat("c")!!.model)
        engine.rewind("c", dao.history("c").first().id)
        await { dao.history("c").isEmpty() }
        assertEquals(pic, dao.chat("c")!!.pictures)
    }

    @Test fun twoProvidersReceiveOnlyTheSelectedHistoryOnBothFollowups() {
        LocalModel().use { target ->
            dao.put(p.copy(id = "second", base = target.base))
            dao.put(model.copy(id = "second-model", provider = "second"))
            for (inherit in listOf(true, false)) {
                val options = o.copy(inherit = inherit)
                val chat = Chat(assistant = "b")
                val question = "draft-request-" + uid()
                val draft = "private-draft-" + uid()
                val before = target.requests.size
                server.replyText = draft
                engine.send(chat, options, question)
                await { dao.history(chat.id).lastOrNull()?.status == COMPLETE && engine.active.value.isEmpty() }
                engine.switch(dao.chat(chat.id)!!, "second-model", options)
                await { dao.chat(chat.id)?.model == "second-model" }
                assertEquals(before, target.requests.size)
                for (turn in 1..2) {
                    engine.send(dao.chat(chat.id)!!, options, "followup-$turn")
                    await { target.requests.size == before + turn && engine.active.value.isEmpty() }
                    val request = target.requests.last()
                    assertEquals(inherit, draft in request)
                    assertEquals(inherit, question in request)
                    assertTrue("followup-1" in request && "followup-$turn" in request)
                    assertEquals(COMPLETE, dao.history(chat.id).last().status)
                }
                assertEquals(draft + "！", dao.history(chat.id)[1].body)
            }
            assertEquals(2, server.requests.size)
            assertTrue(server.requests.none { "followup-" in it })
        }
    }

    @Test fun threeChatsKeepTheirOwnTextAndImageAfterReopenAndRewind() {
        val database = "test-" + uid()
        val chats = listOf(Chat(assistant = "main"), Chat(assistant = "main"), Chat(assistant = "b"))
        var image: String? = null
        val tags = chats.map { "private-" + uid() }
        fun open(block: (Engine, Store) -> Unit) {
            val disk = openNyxDatabase(app, database)
            try {
                val local = Engine(disk, OpenAI(files::file), files, { errors.add(it) }, {})
                await { local.ready.value }
                block(local, local.dao)
                assertTrue(errors.toString(), errors.isEmpty())
            } finally { disk.close() }
        }
        fun send(local: Engine, chat: Chat, prompt: String, answer: String): String {
            val count = server.requests.size
            server.replyText = answer
            local.send(chat, o, prompt)
            await { server.requests.size == count + 1 && local.active.value.isEmpty() }
            assertEquals(answer + "！", local.dao.history(chat.id).last().body)
            return server.requests.last()
        }
        try {
            open { local, store ->
                store.put(p)
                store.put(model)
                store.put(Assistant("b", "编程", prompt = "programmer-only"))
                // Import after startup removes orphaned attachments, as the UI does.
                val picture = files.save(android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888))
                image = picture
                chats.forEachIndexed { index, chat ->
                    val initial = if (index == 1) chat.copy(pictures = picture) else chat
                    send(local, initial, tags[index], "first-answer-$index")
                }
            }
            open { local, store ->
                for ((index, chat) in chats.withIndex()) {
                    val request = send(local, store.chat(chat.id)!!, "second-question-$index", "second-answer-$index")
                    for ((other, tag) in tags.withIndex()) {
                        assertEquals(index == other, tag in request)
                        assertEquals(index == other, "first-answer-$other" in request)
                    }
                    assertEquals(index == 1, "data:image/jpeg;base64," in request)
                    assertEquals(index == 2, "programmer-only" in request)
                }
                val id = chats[1].id
                send(local, store.chat(id)!!, "third-question", "third-answer")
                val history = store.history(id)
                val count = server.requests.size
                local.rewind(id, history[2].id)
                await { store.chat(id)?.draft == "second-question-1" }
                assertEquals(history.take(2), store.history(id))
                assertEquals(count, server.requests.size)
                val request = send(local, store.chat(id)!!, "revised-question", "revised-answer")
                assertTrue(listOf(tags[1], "first-answer-1", "data:image/jpeg;base64,", "revised-question").all { it in request })
                assertTrue(listOf("second-question", "second-answer", "third-question", "third-answer").none { it in request })
            }
            open { _, store ->
                assertEquals(listOf(tags[1], "first-answer-1！", "revised-question", "revised-answer！"),
                    store.history(chats[1].id).map { it.body })
                for (other in listOf(0, 2)) assertEquals("second-answer-$other！", store.history(chats[other].id).last().body)
            }
        } finally {
            image?.let { files.file(it).delete() }
            app.deleteDatabase(database)
        }
    }

    @Test fun manualSummaryBoundaryAndNextTwoTurns() {
        fun send(text: String, expected: Int) {
            engine.send(dao.chat("x") ?: Chat("x", "main"), o, text)
            await { server.requests.size == expected && engine.active.value.isEmpty() }
        }
        send("secret-a", 1)
        send("recent", 2)
        engine.compress(dao.chat("x")!!, o, 2, "重点")
        await { server.requests.size == 3 && engine.active.value.isEmpty() }
        assertTrue("secret-a" in server.requests.last())
        assertFalse("recent" in server.requests.last())
        assertEquals(2, dao.chat("x")!!.through.toInt())
        send("after-summary", 4)
        assertTrue("摘要完成" in server.requests.last())
        assertTrue("recent" in server.requests.last())
        assertFalse("secret-a" in server.requests.last())
        engine.editSummary("x", "")
        await { dao.chat("x")!!.through == 0L }
        send("raw-again", 5)
        assertTrue("secret-a" in server.requests.last())
        dao.put(p.copy(id = "other"))
        dao.put(model.copy(id = "other", provider = "other"))
        engine.switch(dao.chat("x")!!, "other", o.copy(inherit = false))
        await { dao.chat("x")!!.model == "other" }
        assertEquals(5, server.requests.size)
        send("public-1", 6)
        send("public-2", 7)
        assertTrue(server.requests.takeLast(2).none { "secret-a" in it || "recent" in it || "raw-again" in it })
        assertTrue("public-1" in server.requests.last())
        assertEquals(12, dao.history("x").size)
    }

    @Test fun stopRetryDeleteAndSearch() {
        engine.send(Chat("x","main"), o, "hold question")
        await { dao.history("x").lastOrNull()?.body == "收到" }
        engine.stop("x")
        await { engine.active.value.isEmpty() }
        server.gate.countDown()
        val stopped = dao.history("x").last()
        engine.send(dao.chat("x")!!, o, "", stopped.id)
        await { server.requests.size == 2 && engine.active.value.isEmpty() }
        val answer = dao.history("x").last()
        assertEquals(2, dao.history("x").size)
        assertEquals(COMPLETE, answer.status)
        assertNotEquals(stopped.id, answer.id)
        assertTrue(runBlocking { dao.search("question","b").first() }.isEmpty())
        assertEquals("x", runBlocking { dao.search("question",null).first() }.single().chat)
        engine.delete("x", answer)
        await { dao.history("x").size == 1 }
        assertEquals(USER, dao.history("x").single().role)
    }

    @Test fun queuePreservesDraftPausesAndConsumesOnce() {
        val chat = Chat("queue", "main", draft = "private-draft", pictures = "should-not-read.jpg")
        engine.queue(chat, listOf("hold-first", "second", "withdraw"))
        await { dao.chat(chat.id)?.queue != null }
        engine.resume(dao.chat(chat.id)!!, o)
        await { server.requests.size == 1 && dao.history(chat.id).lastOrNull()?.body == "收到" }
        engine.pause(chat.id)
        await { chat.id !in engine.playing.value }
        server.gate.countDown()
        await { engine.active.value.isEmpty() }
        assertEquals(1, server.requests.size)
        val current = dao.chat(chat.id)!!
        assertEquals(listOf("second", "withdraw"), current.queued())
        engine.queue(current, listOf("edited", "last"))
        await { dao.chat(chat.id)!!.queued().first() == "edited" }
        engine.resume(dao.chat(chat.id)!!, o)
        await { server.requests.size == 3 && engine.active.value.isEmpty() }
        assertEquals(listOf("hold-first", "edited", "last"), dao.history(chat.id).filter { it.role == USER }.map { it.body })
        assertTrue(server.requests.none { "private-draft" in it || "withdraw" in it })
        assertEquals("private-draft", dao.chat(chat.id)!!.draft)
        assertEquals("should-not-read.jpg", dao.chat(chat.id)!!.pictures)
        assertNull(dao.chat(chat.id)!!.queue)
    }

    @Test fun queueStopsOnFailureOrExplicitStop() {
        val chat = Chat("queue", "main")
        engine.queue(chat, listOf("hold-stop", "later"))
        await { dao.chat(chat.id)?.queue != null }
        engine.resume(dao.chat(chat.id)!!, o)
        await { server.requests.size == 1 }
        engine.stop(chat.id)
        await { engine.active.value.isEmpty() }
        assertTrue(engine.playing.value.isEmpty())
        assertEquals(listOf("later"), dao.chat(chat.id)!!.queued())
        engine.resume(dao.chat(chat.id)!!, o.copy(global = "missing"))
        await { errors.isNotEmpty() }
        assertEquals(1, server.requests.size)
        assertEquals(listOf("later"), dao.chat(chat.id)!!.queued())
    }

    @Test fun proxyProbeUsesChosenRouteAndNoKey() {
        val options = Options(proxyType = "HTTP", proxyHost = "127.0.0.1",
            proxyPort = java.net.URI(server.base).port, userAgent = "Nyx-Test")
        runBlocking {
            OpenAI(files::file).probe(p.copy(base = "http://localhost:12345/v1",
                encryptedKey = Vault.seal("fake-migration-test", p.id)), options)
        }
        assertTrue(server.requests.single().startsWith("GET http://localhost:12345/v1/models"))
        assertTrue(server.receivedTestAgent)
        assertFalse(server.receivedTestKey)
    }

    @Test fun quickTitleAndOcrUseDedicatedTargetAndOnlySelectedData() {
        LocalModel().use { other ->
            dao.put(Provider("other", "utility", other.base))
            dao.put(Model("quick", "other", "utility", vision = true))
            val opts = o.copy(autoTitle = true, quickModel = "quick", ocrModel = "quick",
                titlePrompt = "custom-title-instruction", ocrPrompt = "custom-ocr-instruction")
            val file = files.save(android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888))
            val chat = Chat("special", "main", pictures = file)
            engine.send(chat, opts, "hello-title")
            await { other.requests.size == 1 && engine.active.value.isEmpty() }
            val current = dao.chat(chat.id)!!
            assertEquals("收到！", current.title)
            assertEquals(1, server.requests.size)
            assertTrue("hello-title" in other.requests[0] && "image_url" !in other.requests[0])
            val results = CopyOnWriteArrayList<String>()
            engine.ocr(current, opts, file) { results.add(it) }
            await { results.isNotEmpty() }
            assertEquals("收到！", results.single())
            assertTrue("image_url" in other.requests[1] && "hello-title" !in other.requests[1])
            assertTrue("custom-title-instruction" in other.requests[0] && "custom-ocr-instruction" !in other.requests[0])
            assertTrue("custom-ocr-instruction" in other.requests[1] && "custom-title-instruction" !in other.requests[1])
            assertEquals(listOf("chat", "title", "ocr"), dao.allUsage().map { it.purpose })
            assertEquals(2, dao.history(chat.id).size)
        }
    }

    @Test fun memoryScopesAndChatParameters() {
        dao.put(Memory(owner = "main", title = "only-A"))
        dao.put(Memory(owner = "b", title = "only-B"))
        dao.put(Memory(owner = GLOBAL_LIBRARY, title = "shared-test"))
        dao.put(model.copy(reasoning = true))
        fun ask(id: String, scope: String?, expected: String?) {
            dao.put(dao.assistant(id)!!.copy(memory = scope, temperature = 0.3, topP = 0.75, maxTokens = 55, effort = "low"))
            val chat = Chat(assistant = id, prompt = "custom-test", effort = "high")
            engine.send(chat, o, "hello")
            await { dao.history(chat.id).lastOrNull()?.let { it.role == BOT && it.status == COMPLETE } == true && engine.active.value.isEmpty() }
            val body = server.requests.last()
            for (word in listOf("only-A", "only-B", "shared-test")) assertEquals(word == expected, word in body)
            assertTrue("custom-test" in body && "isolated" !in body && "high" in body && "0.3" in body)
            val request = org.json.JSONObject(body.substringAfter('\n'))
            assertEquals(0.3, request.getDouble("temperature"), 0.0)
            assertEquals(0.75, request.getDouble("top_p"), 0.0)
            assertEquals(55, request.getInt("max_completion_tokens"))
            val usage = dao.metrics(dao.history(chat.id).last().id)!!
            assertEquals(7999L, usage.input)
            assertEquals(1L, usage.output)
            assertNotNull(usage.elapsed)
        }
        ask("main", null, null)
        ask("main", "private", "only-A")
        ask("b", "private", "only-B")
        ask("main", "global", "shared-test")
        ask("b", "global", "shared-test")
        ask("b", "private", "only-B")
    }

    @Test fun historicalThinkingIsOptInAndHonorsTheProviderBoundary() {
        fun check(replay: Boolean?, boundary: Long) {
            val chat = Chat(assistant = "main", boundary = boundary)
            dao.put(chat)
            dao.put(Message(chat = chat.id, seq = 1, role = USER, body = "old-question"))
            dao.put(Message(chat = chat.id, seq = 2, role = BOT, body = "old-answer", thought = "old-thought"))
            val prompt = "follow-up-${chat.id}"
            engine.send(chat, o.copy(replayThought = replay), prompt)
            await { dao.history(chat.id).let { it.size == 4 && it.last().status == COMPLETE } &&
                chat.id !in engine.active.value }
            val body = server.requests.single { prompt in it }
            assertEquals(boundary == 0L, "old-answer" in body)
            assertEquals(replay == true && boundary == 0L, "old-thought" in body)
            assertEquals(replay == true && boundary == 0L, "reasoning_content" in body)
        }
        check(null, 0L)
        check(true, 0L)
        check(false, 0L)
        check(true, 2L)
    }

    @Test fun retryPastSummarySendsOnlyLastEligibleMessagesAndRestoresTimeHint() {
        val owner = dao.assistant("b")!!.copy(limit = 2, timeHint = true)
        val chat = Chat(assistant = owner.id, summary = "旧摘要", through = 102)
        val old = System.currentTimeMillis() - 8L * 3600000
        val question = Message(chat = chat.id, seq = 101, role = USER, body = "重新回答", pasted = "本次附件")
        val reply = Message(chat = chat.id, seq = 102, role = BOT, body = "被替换")
        db.runInTransaction {
            dao.put(owner)
            dao.put(chat)
            for (i in 1L..95L) dao.put(Message(chat = chat.id, seq = i, role = USER, body = "早先内容$i"))
            dao.put(Message(chat = chat.id, seq = 96, role = USER, body = "应带问题"))
            dao.put(Message(chat = chat.id, seq = 97, role = BOT, body = "已停止的片段", status = STOPPED))
            dao.put(Message(chat = chat.id, seq = 98, role = BOT, body = "不带失败", status = FAILED))
            dao.put(Message(chat = chat.id, seq = 99, role = BOT, status = STOPPED, sentAt = old))
            dao.put(question)
            dao.put(reply)
        }
        engine.send(chat, o, "", reply.id)
        await { server.requests.size == 1 && chat.id !in engine.active.value }
        val request = server.requests.single()
        for (value in listOf("应带问题", "已停止的片段", "重新回答", "本次附件", "距离上次对话已超过 6 小时"))
            assertTrue(value, value in request)
        for (value in listOf("不带失败", "早先内容", "被替换", "旧摘要")) assertFalse(value, value in request)
        assertEquals(0L, dao.chat(chat.id)!!.through)
        assertEquals(COMPLETE, dao.lastMessage(chat.id)!!.status)
    }

    @Test fun timeHintRequiresOptInAndHistoryInsideBoundary() {
        val hint = "距离上次对话已超过 6 小时，当前设备时间为"
        fun check(enabled: Boolean, boundary: Long, expected: Boolean) {
            dao.put(dao.assistant("b")!!.copy(timeHint = enabled))
            val chat = Chat(assistant = "b", boundary = boundary)
            dao.put(chat)
            dao.put(Message(chat = chat.id, role = USER, seq = 1, body = "过去",
                sentAt = System.currentTimeMillis() - 7L * 3600000))
            val prompt = "现在-${chat.id}"
            engine.send(chat, o, prompt)
            await { dao.history(chat.id).let { it.size == 3 && it.last().role == BOT && it.last().status == COMPLETE } &&
                chat.id !in engine.active.value }
            val body = server.requests.single { prompt in it }
            assertEquals(expected, hint in body)
            assertEquals(boundary == 0L, "过去" in body)
            assertTrue(dao.history(chat.id).none { hint in it.body })
        }
        check(true, 0, true)
        check(false, 0, false)
        check(true, 1, false)
    }

    @Test fun staleProviderSwitchCannotOverwriteSettingsOrRestoreDeletedProvider() {
        val changed = p.copy(name = "已更新")
        dao.put(changed)
        engine.setProviderEnabled(p, false)
        await { errors.size == 1 }
        assertEquals(changed, dao.provider(p.id))
        engine.setProviderEnabled(changed, false)
        await { dao.provider(p.id)?.enabled == false }
        engine.send(Chat(assistant = "main"), o, "不应发送")
        await { errors.size == 2 }
        assertTrue(server.requests.isEmpty())
        engine.deleteProvider(p.id)
        await { dao.provider(p.id) == null }
        engine.setProviderEnabled(changed.copy(enabled = false), true)
        await { errors.size == 3 }
        assertNull(dao.provider(p.id))
    }

    @Test fun staleAssistantAndMemoryEditsCannotOverwriteNewValues() {
        val owner = dao.assistant("b")!!.copy(memory = "private", limit = 5)
        val newer = owner.copy(limit = 3)
        dao.put(newer)
        engine.saveAssistant(owner.copy(prompt = "过期"), null, expected = owner)
        await { errors.size == 1 }
        engine.removeAssistant(owner.id, owner) { fail("stale deletion") }
        await { errors.size == 2 }
        assertEquals(newer, dao.assistant("b"))
        val original = Memory(owner = "b", title = "原名")
        val latest = original.copy(title = "新标题")
        dao.put(latest)
        engine.changeMemory(newer, original, original.copy(detail = "过期修改"))
        await { errors.size == 3 }
        engine.changeMemory(newer, original, null)
        await { errors.size == 4 }
        dao.put(newer.copy(memoryEpoch = uid()))
        engine.changeMemory(newer, latest, null)
        await { errors.size == 5 }
        assertEquals(listOf(latest), dao.library("b"))
    }

    @Test fun copyAndRemoveAssistantReassignsChatWithoutPrivateNotes() {
        dao.put(Memory(owner = "b", title = "test"))
        engine.saveAssistant(Assistant("new"), "b")
        await { dao.library("new").size == 1 }
        assertNotEquals(dao.library("new").first().id, dao.library("b").first().id)
        dao.put(Chat("x", "new", draft = "unsent", pinned = true, customTitle = "title"))
        engine.removeAssistant("new") {}
        await { dao.assistant("new") == null }
        assertTrue(dao.library("new").isEmpty())
        assertEquals(1, dao.library("b").size)
        assertEquals("main", dao.chat("x")!!.assistant)
        assertEquals("title", dao.chat("x")!!.label())
        assertEquals("unsent", dao.chat("x")!!.draft)
    }

    @Test fun threeTurnsEditRetryDeleteAndRegenerateTitleSurviveReopen() {
        val name = "test-" + uid()
        val original = Chat(assistant = "main")
        val id = original.id
        try {
            val disk = openNyxDatabase(app, name)
            try {
                val local = Engine(disk, OpenAI(files::file), files, { errors.add(it) }, {})
                await { local.ready.value }
                val store = local.dao
                store.put(p)
                store.put(model)
                fun send(text: String, expected: Int) {
                    local.send(store.chat(id) ?: original, o, text)
                    await { local.active.value.isEmpty() && store.history(id).let {
                        it.size == expected && it.last().status == COMPLETE
                    } }
                }
                send("first-round", 2)
                send("second-round", 4)
                send("obsolete-third", 6)
                val old = store.history(id)
                local.rewind(id, old[4].id)
                await { store.chat(id)?.draft == "obsolete-third" }
                assertEquals(old.take(4), store.history(id))
                assertEquals(3, server.requests.size)
                send("edited-third", 6)
                assertTrue("edited-third" in server.requests.last())
                assertFalse("obsolete-third" in server.requests.last())
                val reply = store.history(id).last()
                local.send(store.chat(id)!!, o, "", reply.id)
                await { local.active.value.isEmpty() && store.history(id).last().let {
                    it.id != reply.id && it.status == COMPLETE
                } }
                assertEquals(6, store.history(id).size)
                local.delete(id, store.history(id).last())
                await { store.history(id).size == 5 }
                local.configure(store.chat(id)!!) { it.copy(customTitle = "manual") }
                await { store.chat(id)?.label() == "manual" }
                local.title(store.chat(id)!!, o)
                await { local.active.value.isEmpty() && store.chat(id)?.label() == "收到！" }
                assertTrue("first-round" in server.requests.last())
                assertFalse("edited-third" in server.requests.last())
                assertTrue(errors.isEmpty())
            } finally { disk.close() }
            val reopened = openNyxDatabase(app, name)
            try {
                val store = reopened.store()
                assertEquals("收到！", store.chat(id)!!.label())
                assertEquals(listOf("first-round", "收到！", "second-round", "收到！", "edited-third"),
                    store.history(id).map { it.body })
                assertTrue(runBlocking { store.search("obsolete-third", null).first() }.isEmpty())
                assertEquals(1, runBlocking { store.search("edited-third", null).first() }.size)
            } finally { reopened.close() }
        } finally {
            app.deleteDatabase(name)
        }
    }

    @Test fun roomReopenEncryptedCredentialAndInterruptedReply() {
        val name = "test-" + uid()
        val encrypted = Vault.seal("local-test", "p")
        assertNotEquals("local-test", encrypted)
        val first = openNyxDatabase(app, name)
        first.store().put(p.copy(encryptedKey = encrypted))
        first.store().put(Chat("x", "main", title = "X", draft = "draft"))
        first.store().put(Message(chat = "x", role = BOT, seq = 1, body = "partial", status = RUNNING))
        first.close()
        val second = openNyxDatabase(app, name)
        val store = second.store()
        store.interrupt()
        assertEquals("draft", store.chat("x")!!.draft)
        assertEquals("local-test", Vault.open(store.provider("p")!!))
        assertEquals(STOPPED, store.history("x").single().status)
        assertEquals("partial", store.history("x").single().body)
        second.close()
        app.deleteDatabase(name)
    }
}
