package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class BackupDialogTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun visible(label: String, part: Boolean = false): SemanticsNodeInteraction {
        val node = rule.onNodeWithText(label, substring = part)
        rule.waitUntil(15000) { node.isDisplayed() }
        return node
    }

    private fun warning(end: String) {
        val text = visible(end, true)
        val layouts = mutableListOf<TextLayoutResult>()
        text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse("Truncated warning: $end", layout.hasVisualOverflow)
        assertTrue(layout.layoutInput.text.text.endsWith(end))
        visible("取消").performClick()
        rule.waitUntil(8000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun cancelExportAndPagedPreviewWithoutReplacingLocalData() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val app = vm.app
        val original = Chat(assistant = "main", draft = "本地保留")
        val restored = Chat(assistant = "main", draft = "不应覆盖")
        val header = Snapshot(Options(), emptyList(), emptyList(), listOf(Assistant("main")),
            listOf(restored), emptyList(), emptyList())
        val cache = File(app.cacheDir, "work-share").apply { mkdirs() }
        val zip = File.createTempFile("dialog-", ".zip", cache)
        val scratch = File(app.noBackupFilesDir, "restore")
        val before = scratch.list().orEmpty().toSet()
        try {
            vm.dao.put(original)
            Archive.write({ error("no attachments") }, zip.outputStream()) { write ->
                write(header, (1L..2).asSequence().map { seq ->
                    BackupPage(listOf(Message(chat = restored.id, seq = seq, role = USER, body = "正文$seq")), emptyList())
                })
            }
            val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", zip)
            rule.runOnUiThread { vm.page = Page.BACKUP }
            visible("导出完整备份").performClick()
            visible("选择保存位置").assertIsEnabled()
            warning("任何拿到文件的人都能读取这些内容。")
            rule.runOnUiThread { vm.backupActions.inspect(uri) }
            visible("覆盖本机数据？")
            visible("2 条消息", true)
            visible("覆盖并恢复").assertIsEnabled()
            assertNotNull(vm.backupActions.pending)
            warning("无法撤销。")
            rule.waitUntil(8000) { vm.backupActions.pending == null && scratch.list().orEmpty().toSet() == before }
            assertEquals(original, vm.dao.chat(original.id))
            assertNull(vm.dao.chat(restored.id))
        } finally {
            rule.runOnUiThread {
                vm.backupActions.discard()
                vm.newChat("main")
            }
            vm.dao.removeChat(original.id)
            zip.delete()
        }
    }
}
