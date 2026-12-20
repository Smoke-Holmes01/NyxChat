package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.*
import org.junit.Assert.*

class WorkTransferTest : LocalToolFixture() {
    private val area = WorkArea(title = "文件传输验证")
    private val replacement = WorkArea(title = "另一个工作区")
    private val app get() = vm.app

    @Before fun bind() {
        dao.addArea(area)
        dao.addArea(replacement)
        dao.bind(owner.id, area.id)
    }

    @After fun unbind() {
        rule.runOnUiThread { vm.navigateBack() }
        rule.waitForIdle()
        for (item in listOf(area, replacement)) {
            dao.dropArea(item.id)
            File(app.noBackupFilesDir, "areas/" + item.id).deleteRecursively()
        }
    }

    private fun press(label: String) = find(hasText(label) and hasClickAction() and isEnabled())
        .performSemanticsAction(SemanticsActions.OnClick)

    @Test fun automaticAccessRequiresExplicitConfirmationAndDisablingRevokesIt() {
        val tool = FileTool.RUN
        rule.runOnUiThread { vm.openWork() }
        fun toggle(label: String) = find(isToggleable() and hasContentDescription(label))
            .performSemanticsAction(SemanticsActions.OnClick)
        toggle(tool.title)
        toggle("每次确认")
        button("取消")
        assertTrue(dao.grant(owner.id)!!.needsApproval(tool, area))
        toggle("每次确认")
        button("允许")
        rule.waitUntil(5000) { !dao.grant(owner.id)!!.needsApproval(tool, area) }
        find(hasContentDescription("每次确认") and isOff())
        toggle(tool.title)
        rule.waitUntil(5000) { !dao.grant(owner.id)!!.allows(tool) }
        find(hasContentDescription(tool.title) and isOff())
        toggle(tool.title)
        find(hasContentDescription("每次确认") and isOn())
        val grant = dao.grant(owner.id)!!
        assertTrue(grant.needsApproval(tool, area))
        assertFalse(grant.allows(FileTool.WRITE))
        assertTrue(server.requests.isEmpty())
    }

    @Test fun oldGrantCannotEnableAutomaticWritesInNewArea() {
        val tool = FileTool.WRITE
        dao.saveGrant(dao.grant(owner.id)!!.change(tool, true))
        rule.runOnUiThread { vm.openWork() }
        find(isToggleable() and hasContentDescription("每次确认")).assertIsOn()
            .performSemanticsAction(SemanticsActions.OnClick)
        find(dialog and hasText("允许自动写入文件？"))
        dao.bind(owner.id, replacement.id)
        find(hasText("工作区工具 · ${owner.name} / ${replacement.title}"))
        if (rule.onAllNodes(hasText("允许") and dialog).fetchSemanticsNodes().isNotEmpty()) button("允许")
        val idle = java.util.concurrent.CountDownLatch(1)
        vm.engine.run { idle.countDown() }
        assertTrue(idle.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val binding = dao.grant(owner.id)!!
        assertEquals(replacement.id, binding.area)
        assertFalse(binding.allows(tool))
        assertTrue(binding.needsApproval(tool, replacement))
    }

    @Suppress("DEPRECATION")
    @Test fun importRenameCancelExportAndShareOnlyACopy() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
        val src = File.createTempFile("from-", ".bin", dir)
        val dest = File.createTempFile("to-", ".bin", dir)
        val bytes = ByteArray(90003) { (it % 251).toByte() }
        src.writeBytes(bytes)
        dest.writeText("保留")
        fun uri(file: File) = FileProvider.getUriForFile(app, app.packageName + ".capture", file)
        val sends = CopyOnWriteArrayList<Intent>()
        val exports = CopyOnWriteArrayList<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                return when (intent.action) {
                    Intent.ACTION_OPEN_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri(src)))
                    Intent.ACTION_CREATE_DOCUMENT -> {
                        exports.add(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty())
                        if (exports.size == 1) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                        else Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri(dest)))
                    }
                    Intent.ACTION_CHOOSER -> {
                        sends.add(checkNotNull(intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)))
                        Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                    }
                    else -> null
                }
            }
        }
        instrument.addMonitor(monitor)
        try {
            rule.runOnUiThread { vm.openWork(browse = true) }
            find(hasText("空目录"))
            press("导入文件")
            field("文件名").assertTextContains(src.name).performTextReplacement("导入.bin")
            button("保存")
            press("导入.bin")
            button("移动或重命名")
            field("相对工作区根目录的目标路径").performTextReplacement("backup.bin")
            button("保存")
            press("backup.bin")
            button("导出文件")
            rule.waitUntil(5000) { exports.size == 1 }
            rule.waitForIdle()
            assertEquals("保留", dest.readText())
            button("导出文件")
            rule.waitUntil(8000) { dest.length() == bytes.size.toLong() }
            assertEquals(listOf("backup.bin", "backup.bin"), exports.toList())
            assertArrayEquals(bytes, dest.readBytes())
            press("backup.bin")
            button("分享副本")
            rule.waitUntil(8000) { sends.size == 1 }
            val send = sends.single()
            assertEquals(Intent.ACTION_SEND, send.action)
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val shared = checkNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            assertEquals("content", shared.scheme)
            assertEquals(app.packageName + ".capture", shared.authority)
            FileOperations.run(app, area) { it.delete("backup.bin") }
            assertArrayEquals(bytes, app.contentResolver.openInputStream(shared)!!.use { it.readBytes() })
            assertArrayEquals(bytes, src.readBytes())
        } finally {
            instrument.removeMonitor(monitor)
            src.delete()
            dest.delete()
        }
    }
}
