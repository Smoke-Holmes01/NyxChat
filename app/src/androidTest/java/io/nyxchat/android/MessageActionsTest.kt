package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

// Opt in only on disposable emulators. Reading follows a deliberate copy in the foreground.
internal fun assertCopiedText(expected: String) {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    val clipboard = app.getSystemService(ClipboardManager::class.java)
    val clip = checkNotNull(clipboard.primaryClip)
    assertEquals(1, clip.itemCount)
    assertEquals("NyxChat", clip.description.label.toString())
    assertTrue("Clipboard text differs from source", expected == clip.getItemAt(0).text.toString())
}

class MessageActionsTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(8000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    private fun fixture(body: (Workspace, Chat) -> Unit) {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val chat = Chat(assistant = "main", draft = "local-draft")
        vm.dao.put(chat)
        rule.runOnUiThread { vm.open(chat) }
        try {
            text("local-draft")
            body(vm, chat)
        } finally {
            vm.dao.removeChat(chat.id)
        }
    }

    @Test fun selectionAndWholeMessageShareOnlyExplicitText() = verifyShare("")

    @Test fun selectionAcrossDisplayedSlicesUsesOriginalMarkdown() = verifyShare("前文\n".repeat(95))

    private fun verifyShare(prefix: String) = fixture { vm, chat ->
        val body = prefix + "line one\n**two**\nlast line"
        val msg = Message(chat = chat.id, role = BOT, seq = 1, body = body,
            pasted = "do not share this file", thought = "do not share thoughts")
        vm.dao.put(msg)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val sent = java.util.concurrent.CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            @Suppress("DEPRECATION")
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                sent.add(checkNotNull(intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrument.addMonitor(monitor)
        try {
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("分享文字").fetchSemanticsNodes().isNotEmpty() }
            val checkCopy = InstrumentationRegistry.getArguments().getString("nyxClipboard") == "true"
            if (checkCopy) {
                rule.onNodeWithContentDescription("复制").performScrollTo().performClick()
                rule.runOnUiThread { assertCopiedText(body) }
            }
            rule.onNodeWithContentDescription("分享文字").performScrollTo().performClick()
            rule.onNodeWithContentDescription("更多操作").performScrollTo().performClick()
            text("选取原文").performClick()
            text("分享选区").assertIsNotEnabled()
            val field = rule.onNode(hasText(body) and hasAnyAncestor(isDialog()))
            field.performTextInputSelection(TextRange(prefix.length + 5, prefix.length + 16))
            if (checkCopy) {
                text("复制选区").performScrollTo().performClick()
                rule.runOnUiThread { assertCopiedText("one\n**two**") }
            }
            text("分享选区").performScrollTo().performClick()
            text("全选原文").performScrollTo().performClick()
            text("分享选区").performScrollTo().performClick()
            assertEquals(listOf(body, "one\n**two**", body), sent.map { it.getStringExtra(Intent.EXTRA_TEXT) })
            assertTrue(sent.all { it.action == Intent.ACTION_SEND && it.type == "text/plain" &&
                !it.hasExtra(Intent.EXTRA_STREAM) && it.data == null })
            assertEquals(msg, vm.dao.message(msg.id))
            text("关闭").performClick()
        } finally {
            instrument.removeMonitor(monitor)
        }
    }

    @Test fun longToolNameLeavesStopAndExtensionsVisible() = fixture { vm, chat ->
        val task = Active(uid(), "demo", false, "等待批准 · " + "long tool name ".repeat(20))
        val active = vm.engine.active
        try {
            active.value = active.value + (chat.id to task)
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("停止").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("扩展功能").assertIsDisplayed().assertWidthIsAtLeast(30.dp)
            rule.onNodeWithContentDescription("停止").assertIsDisplayed().assertWidthIsAtLeast(30.dp)
        } finally {
            active.value = active.value - chat.id
        }
    }

    @Test fun editAndWithdrawPendingQuestionsWithoutSendingDraft() = fixture { vm, chat ->
        rule.onNodeWithContentDescription("更多选项").performClick()
        text("追问队列").performClick()
        text("新增追问").performClick()
        val field = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        field.performTextReplacement("first")
        text("保存到队列").performClick()
        text("1. first").assertIsDisplayed()
        text("编辑").performClick()
        text("编辑追问")
        field.performTextReplacement("replacement")
        text("保存到队列").performClick()
        text("1. replacement").assertIsDisplayed()
        assertEquals(listOf("replacement"), vm.dao.chat(chat.id)!!.queued())
        text("撤回").performClick()
        text("追问队列 · 0").assertIsDisplayed()
        text("开始 / 继续").assertIsNotEnabled()
        assertEquals("local-draft", vm.dao.chat(chat.id)!!.draft)
        assertNull(vm.dao.chat(chat.id)!!.queue)
        assertTrue(vm.dao.history(chat.id).isEmpty())
    }
}
