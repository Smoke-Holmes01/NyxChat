package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class FlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun waitText(label: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun waitDesc(desc: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun click(label: String) {
        waitText(label)
        rule.onAllNodesWithText(label).onFirst().performClick()
    }
    private fun clickDesc(desc: String) {
        waitDesc(desc)
        rule.onAllNodesWithContentDescription(desc).onFirst().performClick()
    }
    @After fun resetToolSelection() {
        val dao = (rule.activity.application as NyxApp).engine.dao
        dao.assistant("main")?.let { dao.put(it.withTools(emptySet())) }
    }

    private fun fields() = rule.onAllNodes(hasSetTextAction())

    @Test fun configureSendAndRestoreDraft() {
        LocalModel().use { server ->
            val prompt = "first${uid().take(6)}"
            val app = rule.activity.application as NyxApp
            val previousDefault = runBlocking { app.prefs.values.first().global }
            clickDesc("打开菜单")
            clickDesc("设置")
            waitText("备份与存储")
            rule.onNodeWithText("备份与存储").performScrollTo().performClick()
            click("导出完整备份")
            waitText("选择保存位置")
            click("取消")
            click("清理无引用附件")
            click("取消")
            clickDesc("返回")
            waitText("联网搜索服务")
            rule.onNodeWithText("联网搜索服务").performScrollTo().performClick()
            waitText("保存联网配置")
            fields()[0].performTextReplacement(server.base + "/lookup")
            fields()[0].assertTextContains(server.base + "/lookup")
            // The keyboard can still be moving this bottom button after editing the URL.
            rule.onNodeWithText("保存联网配置").assertIsDisplayed().assertIsEnabled()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitText("模型服务商")
            rule.onNodeWithText("模型服务商").performScrollTo().performClick()
            click("+ 添加")
            click("GPT 兼容")
            click("接口协议 · Chat Completions  ▾")
            click("Claude Messages")
            click("1 小时")
            fields()[2].assertTextContains(Protocol.CLAUDE.base)
            click("接口协议 · Claude Messages  ▾")
            click("Google Gemini")
            fields()[2].assertTextContains(Protocol.GEMINI.base)
            click("接口协议 · Google Gemini  ▾")
            click("OpenAI Responses")
            fields()[3].assertTextContains("responses")
            click("接口协议 · OpenAI Responses  ▾")
            click("Chat Completions")
            fields()[0].performTextReplacement("Loopback")
            fields()[1].performTextReplacement("local-test")
            fields()[2].performTextReplacement(server.base)
            fields()[2].assertTextContains(server.base)
            rule.onNodeWithText("保存").assertIsEnabled().assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitDesc("删除服务商")
            click("模型列表")
            waitDesc("连接与列表")
            rule.onNodeWithContentDescription("连接与列表").assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            click("test-vision")
            click("保存")
            // A second run on the same test installation already has a default.
            // Verify that adding a provider preserves it, then choose this run's server.
            if (previousDefault != null) {
                waitDesc("模型操作")
                assertEquals(previousDefault, runBlocking { app.prefs.values.first().global })
                rule.onAllNodesWithText("✓ 全局默认").assertCountEquals(0)
                clickDesc("模型操作")
                click("设为全局默认")
            }
            waitText("✓ 全局默认")
            clickDesc("返回")
            clickDesc("返回")
            clickDesc("返回")
            waitText("test-vision")
            rule.typeInComposer(prompt)
            fields()[0].assertTextContains(prompt)
            clickDesc("发送")
            waitText("收到！")
            clickDesc("更多选项")
            click("置顶对话")
            clickDesc("更多选项")
            waitText("取消置顶")
            click("对话地图")
            click("跳到开头")
            rule.waitUntil(10000) { rule.onAllNodesWithText("跳到开头").fetchSemanticsNodes().isEmpty() }
            // The IME can still be resizing the editor after the sheet leaves the window.
            rule.onNodeWithContentDescription("全屏编辑").assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            click("完成")
            rule.typeInComposer("second")
            fields()[0].assertTextContains("second")
            clickDesc("发送")
            rule.waitUntil(10000) { server.requests.size == 3 }
            waitDesc("重新生成")
            rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasContentDescription("重新生成"))).performScrollToIndex(0)
            clickDesc("↩ 返回")
            click("取消")
            clickDesc("↩ 返回")
            click("确认")
            waitText(prompt)
            fields()[0].assertTextContains(prompt)
            assertEquals(3, server.requests.size)
            assertTrue(prompt in server.requests.last() && "second" in server.requests.last())
            clickDesc("新对话")
            fields()[0].assert(SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
            rule.onAllNodesWithText(prompt).assertCountEquals(0)
            clickDesc("打开菜单")
            click("未发送的草稿")
            waitText(prompt)
            fields()[0].assertTextContains(prompt)
            clickDesc("扩展功能")
            click("联网搜索")
            click("外部搜索 · Tavily")
            click("应用")
            waitText("外部搜索 · Tavily")
            clickDesc("发送")
            waitText("查看来源 · 1")
            click("查看来源 · 1")
            waitText("[1] 本地测试")
            click("关闭")
            assertTrue(server.requests.any { "/lookup" in it && prompt in it })
            click("外部搜索 · Tavily")
            click("关闭联网")
            click("应用")
            clickDesc("扩展功能")
            waitText("扩展工具")
            rule.onNodeWithText("扩展工具").performScrollTo().performClick()
            waitText("日期与时间")
            rule.onAllNodes(isToggleable()).onFirst().performClick()
            clickDesc("返回")
            waitText("test-vision")
            rule.typeInComposer("time")
            fields()[0].assertTextContains("time")
            clickDesc("发送")
            click("仅批准这一次")
            waitText("工具完成")
            waitText("日期与时间")
            rule.onNodeWithText("日期与时间")
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitText("结果")
        }
    }
}


