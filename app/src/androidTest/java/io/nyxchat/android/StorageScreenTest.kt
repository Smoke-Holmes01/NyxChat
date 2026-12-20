package io.nyxchat.android

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StorageScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(value: String, part: Boolean = false): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(value, substring = part).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(value, substring = part)
    }

    @Test fun aboutRebuildAndConfirmOnlySelected() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        rule.runOnUiThread { vm.page = Page.SETTINGS }
        text("关于 NyxChat").performScrollTo().performClick()
        text("复制版本与系统信息")
        text("KaTeX").performScrollTo().performClick()
        text("Copyright", true)
        text("关闭").performClick()
        rule.onNodeWithContentDescription("返回").performClick()
        text("备份与存储").performScrollTo().performClick()
        val name = uid() + ".jpg"
        val copy = vm.app.pictures.file(name)
        val chat = Chat(assistant = "main", title = "清理测试", pictures = name)
        try {
            copy.outputStream().use { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
            vm.dao.put(chat)
            text("重建全文索引").performScrollTo().performClick()
            text("已重建", true)
            text("附件管理").performScrollTo().performClick()
            // Small files can be off screen after previous conversations. Match
            // the generated name as well as the draft before selecting anything.
            val draft = hasText(name) and hasText("草稿 · 清理测试")
            rule.waitUntil(12000) {
                rule.onAllNodes(hasText("全选本类") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(isToggleable())).performScrollToNode(draft)
            rule.onNode(draft).assertIsDisplayed().performClick()
            text("清理 1 项", true).performClick()
            text("取消").performClick()
            assertTrue(copy.exists())
            text("清理 1 项", true).performClick()
            text("确认清理").performClick()
            text("已清理 1 个文件", true)
            assertFalse(copy.exists())
            assertEquals("", vm.dao.chat(chat.id)!!.pictures)
            rule.onNodeWithContentDescription("返回").performClick()
            text("重建全文索引")
        } finally {
            vm.dao.removeChat(chat.id)
            copy.delete()
        }
    }
}
