package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SummaryScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    private fun open(compressed: Boolean) {
        // Room and the engine can finish before the editor window gives focus
        // back to the chat. Wait for the visible idle composer before tapping.
        val extension = rule.onNodeWithContentDescription("扩展功能")
        val send = rule.onNodeWithContentDescription("发送")
        rule.waitUntil(10000) {
            rule.runOnUiThread { rule.activity.hasWindowFocus() } &&
                rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                send.isDisplayed() && extension.isDisplayed()
        }
        extension.performClick()
        text("手动压缩、查看或编辑摘要")
        text(if (compressed) "对话摘要（已压缩）" else "压缩历史 / 对话摘要").performScrollTo().performClick()
        text("对话摘要")
    }

    @Test fun previewFocusSaveAndCancelBeforeDeletingSummary() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val dao = vm.dao
        LocalModel().use { server ->
            val provider = Provider(name = "summary-local", base = server.base)
            val model = Model(provider = provider.id, remote = "sample")
            val owner = Assistant(name = "摘要测试", model = model.id)
            val chat = Chat(assistant = owner.id, draft = "不要动草稿")
            val rows = listOf("第一问", "第一答", "第二问", "第二答").mapIndexed { i, value ->
                Message(chat = chat.id, role = if (i % 2 == 0) USER else BOT, seq = i + 1L, body = value)
            }
            vm.app.db.runInTransaction {
                dao.put(provider)
                dao.put(model)
                dao.put(owner)
                dao.put(chat)
                rows.forEach { dao.put(it) }
            }
            try {
                rule.runOnUiThread { vm.open(chat) }
                text("sample")
                open(false)
                val keep = rule.onNode(hasText("保留最近消息条数") and hasSetTextAction())
                keep.performScrollTo().performTextReplacement("")
                text("开始压缩").assertIsNotEnabled()
                keep.performTextReplacement("4")
                text("开始压缩").assertIsNotEnabled()
                keep.performTextReplacement("2")
                text("本次压缩 2 条，至第 2 条，保留最近 2 条。")
                rule.onNode(hasText("摘要重点（可选）") and hasSetTextAction()).performScrollTo().performTextReplacement("保留日期")
                val start = text("开始压缩").assertIsEnabled()
                // Align the bottom once, including when the sheet shrinks around a focused editor.
                val sheet = rule.onNode(hasScrollAction() and hasAnyDescendant(hasText("开始压缩")) and hasAnyAncestor(isDialog()))
                sheet.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 5000f) }
                rule.waitUntil(8000) { start.isDisplayed() }
                start.performSemanticsAction(SemanticsActions.OnClick)
                rule.waitUntil(12000) { dao.chat(chat.id)?.through == 2L && chat.id !in vm.engine.active.value }
                val request = server.requests.single()
                assertTrue("第一问" in request && "第一答" in request && "保留日期" in request)
                assertFalse("第二问" in request || "第二答" in request || chat.draft in request)
                open(true)
                rule.onNode(hasText("摘要完成！") and hasSetTextAction()).performTextReplacement("核对后的摘要")
                text("开始压缩").assertIsNotEnabled()
                text("保存修改").assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
                rule.waitUntil(10000) { dao.chat(chat.id)?.summary == "核对后的摘要" }
                open(true)
                text("删除摘要").assertIsDisplayed().performClick()
                text("取消").performClick()
                assertEquals("核对后的摘要", dao.chat(chat.id)!!.summary)
                text("删除摘要").assertIsDisplayed().performClick()
                text("确认删除").performClick()
                rule.waitUntil(10000) { dao.chat(chat.id)?.through == 0L }
                assertEquals("", dao.chat(chat.id)!!.summary)
                assertEquals(chat.draft, dao.chat(chat.id)!!.draft)
                assertEquals(rows, dao.history(chat.id))
                assertEquals(1, server.requests.size)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                vm.engine.deleteChat(chat.id)
                vm.engine.removeAssistant(owner.id) {}
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(10000) { vm.providers.value.none { it.id == provider.id } }
            }
        }
    }
}
