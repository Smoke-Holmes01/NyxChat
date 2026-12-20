package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.*
import org.junit.Assert.*

abstract class LocalToolFixture {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected lateinit var vm: Workspace
    protected val dao get() = vm.dao
    protected val server = LocalModel()
    protected val provider = Provider(name = "本机模拟", base = server.base)
    protected val model = Model(provider = provider.id, remote = "tool-local", tools = true)
    protected val owner = Assistant(name = "本机测试", model = model.id)
    protected val chat = Chat(assistant = owner.id)
    protected val dialog = hasAnyAncestor(isDialog())

    @Before fun setUp() {
        vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        dao.put(provider)
        dao.put(model)
        dao.put(owner)
        dao.put(chat)
        rule.waitUntil(8000) { owner in vm.assistants.value && model in vm.models.value }
        rule.runOnUiThread { vm.open(chat) }
        find(hasText("tool-local"))
    }

    @After fun cleanup() {
        server.close()
        if (!::vm.isInitialized) return
        rule.runOnUiThread { vm.newChat("main") }
        rule.waitForIdle()
        vm.engine.deleteChat(chat.id)
        vm.engine.removeAssistant(owner.id) {}
        vm.engine.deleteProvider(provider.id)
        rule.waitUntil(10000) { vm.providers.value.none { it.id == provider.id } }
    }

    protected fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(matcher).onFirst()
    }

    protected fun button(label: String) =
        find(dialog and hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    protected fun field(label: String) = find(dialog and hasSetTextAction() and hasText(label))
    protected fun request(tool: LocalTool, args: String, enable: Boolean = true) {
        if (enable) dao.put(owner.withTools(setOf(tool)))
        val before = server.requests.size
        server.localCall = tool to args
        vm.engine.send(dao.chat(chat.id)!!, vm.options.value, "使用工具")
        rule.waitUntil(10000) { vm.engine.approvals.value[chat.id]?.call?.name == tool.id }
        find(dialog and hasText(tool.title))
        assertEquals(before + 1, server.requests.size)
    }

    protected fun result(status: String = "已完成"): ToolStep {
        rule.waitUntil(12000) { chat.id !in vm.engine.active.value }
        val reply = dao.history(chat.id).last()
        assertEquals(reply.error, COMPLETE, reply.status)
        assertEquals("工具完成", reply.body)
        val step = reply.steps().single()
        assertEquals(step.output, status, step.status)
        return step
    }

}

class LocalToolsScreenTest : LocalToolFixture() {
    @Test fun streamingRendersMarkdownAndCollapsesToolData() {
        val message = Message(chat = chat.id, seq = 1, role = BOT, status = RUNNING,
            thought = "检查已提供的条件", source = "本机模拟 · tool-local")
        dao.put(message)
        find(hasText("思考中")).assertIsDisplayed()
        val trace = listOf(ToolStep("time", "查询时间", "{}", "已完成", "12:30"),
            ToolStep("lookup", "查找资料", "{}", "执行中"))
        val reply = message.copy(body = "## 查询结果\n**有两条记录**", trace = kotlinx.serialization.json.Json.encodeToString(trace))
        dao.put(reply)
        find(hasText("查找资料 · 第 2 步") and hasText("执行中")).assertIsDisplayed()
        find(hasText("查询结果\n有两条记录")).assertIsDisplayed()
        rule.onNodeWithText("12:30").assertDoesNotExist()
        rule.onNodeWithContentDescription("分享文字").assertDoesNotExist()
        dao.put(reply.copy(status = STOPPED))
        find(hasText("工具调用 · 2 步") and hasText("已中断")).performClick()
        find(hasText("1. 查询时间")).performClick()
        find(hasText("12:30")).assertIsDisplayed()
        find(hasContentDescription("分享文字")).assertIsDisplayed()
    }

    @Test fun streamingToolProgressSurvivesRecreationAndFinishesOnce() {
        dao.put(owner.withTools(setOf(LocalTool.TIME)))
        vm.engine.send(chat, vm.options.value, "tool-stream-ui")
        find(hasText("正在查询", substring = true)).assertIsDisplayed()
        find(hasText("接收工具参数…")).assertIsDisplayed()
        rule.onAllNodes(isDialog()).assertCountEquals(0)
        rule.activityRule.scenario.recreate()
        find(hasText("接收工具参数…")).assertIsDisplayed()
        assertEquals(1, server.requests.size)
        server.gate.countDown()
        find(dialog and hasText("日期与时间"))
        button("仅批准这一次")
        find(hasText("当前", substring = true) and !hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertEquals("正在查询\n\n当前", dao.history(chat.id).last().body)
        server.finalGate.countDown()
        rule.waitUntil(10000) { chat.id !in vm.engine.active.value }
        find(hasText("当前时间", substring = true)).assertIsDisplayed()
        val reply = dao.history(chat.id).last()
        assertEquals(COMPLETE, reply.status)
        assertEquals("正在查询\n\n当前时间", reply.body)
        assertEquals("已完成", reply.steps().single().status)
        assertEquals(2, server.requests.size)
    }

    @Test fun askEachQuestionAndRejectWithoutSharingDraftAnswers() {
        val questions = """{"questions":["预算是多少？","偏好什么颜色？"]}"""
        request(LocalTool.ASK, questions)
        field("回答 1").performTextReplacement("仅本地草稿")
        button("提交回答")
        rule.waitForIdle()
        assertTrue(chat.id in vm.engine.approvals.value)
        assertEquals(1, server.requests.size)
        button("拒绝调用")
        field("拒绝原因（选填）").performTextReplacement("不提供")
        button("确认拒绝")
        assertTrue("不提供" in result("已拒绝").output)
        assertFalse("仅本地草稿" in server.requests.last())
        assertTrue("不提供" in server.requests.last())
        request(LocalTool.ASK, questions)
        field("回答 1").performTextReplacement("三百")
        field("回答 2").performTextReplacement("绿色")
        button("取消")
        find(hasText("待处理 · 补充提问")).performSemanticsAction(SemanticsActions.OnClick)
        field("回答 1").assertTextContains("三百")
        field("回答 2").assertTextContains("绿色")
        button("提交回答")
        val output = org.json.JSONArray(result().output)
        assertEquals("三百", output.getJSONObject(0).getString("answer"))
        assertEquals("绿色", output.getJSONObject(1).getString("answer"))
        assertTrue("绿色" in server.requests.last() && "三百" in server.requests.last())
        assertEquals(4, server.requests.size)
    }

    @Test fun settingsArePerAssistantAndTimeIncludesTheDeviceZone() {
        val main = dao.assistant("main")!!.localTools()
        rule.runOnUiThread { vm.openTools(owner.id) }
        find(hasText("日期与时间"))
        find(isToggleable() and hasAnySibling(hasText("日期与时间"))).assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(8000) { dao.assistant(owner.id)?.localTools() == setOf(LocalTool.TIME) }
        assertEquals(main, dao.assistant("main")!!.localTools())
        rule.runOnUiThread { vm.navigateBack() }
        request(LocalTool.TIME, "{}", enable = false)
        button("仅批准这一次")
        val step = result()
        assertTrue(step.output.endsWith(java.time.ZoneId.systemDefault().id))
        assertTrue(step.output in server.requests.last())
        assertTrue(LocalTool.TIME.id in server.requests.first())
        assertTrue((LocalTool.entries - LocalTool.TIME).none { it.id in server.requests.first() })
    }

    @Test fun chartPreviewAndReplyAllowPointSelectionAndDataTable() {
        for ((kind, label) in listOf("line" to "折线图", "bar" to "柱状图", "scatter" to "散点图")) {
            val title = "温度-$kind"
            request(LocalTool.CHART, """{"title":"$title","kind":"$kind","x":[1,2,3],"y":[-5,0,5]}""")
            val chart = hasContentDescription("$label · $title")
            find(dialog and chart).performScrollTo().assertIsDisplayed().performTouchInput { click(center) }
            find(dialog and hasText("第 2 点 · X = 2.0 · Y = 0.0"))
            button("上一点")
            find(dialog and hasText("第 1 点 · X = 1.0 · Y = -5.0"))
            button("下一点")
            button("查看数据")
            find(dialog and hasText("3.  X = 3.0    Y = 5.0", substring = true))
            button("仅批准这一次")
            assertEquals("已显示图表「$title」", result().output)
            find(chart and !dialog)
            val request = server.requests.last()
            assertTrue("已显示图表「$title」" in request)
        }
    }

    @Test fun calendarShowsActualDraftAndDoesNotSaveAnEvent() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val opened = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_INSERT) return null
                opened.add(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrument.addMonitor(monitor)
        try {
            val args = """{"title":"评审会议","start":"2027-01-02T08:30:00+08:00","minutes":45}"""
            request(LocalTool.CREATE_EVENT, args)
            find(dialog and hasText("评审会议"))
            find(dialog and hasText("设备时区", substring = true))
            assertTrue(opened.isEmpty())
            button("仅批准这一次")
            assertTrue("需用户在日历中确认" in result().output)
            val intent = opened.single()
            assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
            assertEquals("评审会议", intent.getStringExtra(CalendarContract.Events.TITLE))
            assertEquals(Instant.parse("2027-01-02T00:30:00Z").toEpochMilli(),
                intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0L))
            assertEquals(Instant.parse("2027-01-02T01:15:00Z").toEpochMilli(),
                intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0L))
        } finally { instrument.removeMonitor(monitor) }
    }

    @Test fun javascriptRunsAfterApprovalAndResultIsShownInTrace() {
        val expression = "[1,2,3].reduce((a,b) => a + b, 0) * 7"
        request(LocalTool.CALCULATE, """{"expression":"$expression"}""")
        find(dialog and hasText(expression))
        button("仅批准这一次")
        if (!androidx.javascriptengine.JavaScriptSandbox.isSupported()) {
            assertTrue("JavaScript" in result("失败").output)
            return
        }
        assertEquals("42", result().output)
        assertTrue("已完成：42" in server.requests.last())
        find(hasText("JavaScript 计算") and hasText("已完成")).performSemanticsAction(SemanticsActions.OnClick)
        find(hasText("结果"))
        find(hasText("42"))
    }
}
