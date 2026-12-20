package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WebScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun click(label: String) {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        val node = rule.onNodeWithText(label)
        if (label != "关闭") node.performScrollTo()
        node.assertIsDisplayed().performClick()
    }

    @Test fun modeSelectionRejectsIncompatibleProtocolWithoutChangingTheChat() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(8000) { vm.engine.ready.value }
        val p = Provider(name = "local-switch", base = "https://example.org")
        val m = Model(provider = p.id, remote = "mode-test")
        val chat = Chat(assistant = "main", model = m.id, draft = "仅保存模式")
        vm.dao.put(p)
        vm.dao.put(m)
        vm.dao.put(chat)
        fun press(text: String) {
            rule.waitUntil(8000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodesWithText(text).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        }
        fun open() {
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("扩展功能").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("扩展功能").performClick()
            press("联网搜索")
        }
        try {
            rule.waitUntil(8000) { m in vm.models.value && p in vm.providers.value }
            rule.runOnUiThread { vm.open(chat) }
            open()
            press("模型搜索")
            press("应用")
            rule.onNodeWithText("Chat Completions 未接入模型联网。请切换模型，或选择外部搜索或读取网页。").assertExists()
            assertNull(vm.dao.chat(chat.id)?.webMode)
            press("取消")
            val next = p.switchTo(Protocol.RESPONSES)
            vm.dao.put(next)
            rule.waitUntil(8000) { next in vm.providers.value }
            for ((label, mode) in listOf("模型搜索" to WebMode.NATIVE, "模型读网址" to WebMode.URL, "关闭联网" to null)) {
                open()
                press(label)
                press("应用")
                rule.waitUntil(8000) { vm.dao.chat(chat.id)?.webMode == mode }
                rule.waitForIdle()
            }
            assertEquals(chat.draft, vm.dao.chat(chat.id)?.draft)
            assertTrue(vm.dao.history(chat.id).isEmpty())
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            vm.dao.removeChat(chat.id)
            vm.engine.deleteProvider(p.id)
        }
    }

    @Test fun testSearchAndFetchDraftsWithoutSaving() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val before = vm.options.value.web
        val config = vm.options.value.webConfig()
        fun field(i: Int) = rule.onAllNodes(hasSetTextAction())[i]
        LocalModel().use { server ->
            rule.runOnUiThread { vm.openWeb() }
            click("服务 · ${config.search.service.title}  ▾")
            click("Kimi Pro")
            field(0).assertTextContains(WebService.KIMI_PRO.url)
            field(1).performTextReplacement("temporary")
            field(0).performTextReplacement(server.base + "/kimi-pro")
            field(1).assertTextContains("")
            rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(
                config.count.toFloat(), 1f..10f, 8))).performSemanticsAction(SemanticsActions.SetProgress) { it(3f) }
            rule.onNodeWithText("最多 3 条结果").assertExists()
            field(2).performScrollTo().performTextReplacement("search-now")
            click("测试搜索")
            click("关闭")
            assertTrue(server.requests.single().contains("search-now"))
            assertTrue(server.requests.single().contains("\"limit\":3"))
            rule.onNodeWithText("网页抓取").performClick()
            click("服务 · ${config.reader.service.title}  ▾")
            click("TinyFish · TinyFetch")
            field(0).assertTextContains(WebService.TINYFETCH.url)
            field(0).performTextReplacement(server.base + "/tiny-fetch")
            field(2).performScrollTo().performTextReplacement("https://example.org/one")
            click("测试读取")
            click("关闭")
            assertEquals(2, server.requests.size)
            assertTrue("\"urls\"" in server.requests.last())
            assertFalse("search-now" in server.requests.last())
            rule.onNodeWithText("外部搜索").performClick()
            field(0).assertTextContains(server.base + "/kimi-pro")
            assertEquals(before, vm.options.value.web)
            rule.runOnUiThread { vm.navigateBack() }
        }
    }
}
