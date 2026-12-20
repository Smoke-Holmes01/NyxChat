package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import java.io.File

class WorkScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun text(value: String): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(value)
    }

    @Test fun createBindChangeFolderEditAndDelete() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value && vm.assistants.value.isNotEmpty() }
        val dao = vm.dao
        val owner = Assistant(name = "试用工作区")
        dao.put(owner)
        val chat = Chat(assistant = owner.id)
        val title = "工作区" + uid().take(5)
        rule.runOnUiThread { vm.open(chat); vm.openWork() }
        fun areas() = runBlocking { dao.areas().first() }
        try {
            text("新建工作区").performScrollTo().assertIsDisplayed().performClick()
            rule.onNode(hasSetTextAction()).performTextInput(title)
            text("创建").performClick()
            text(title)
            // The assistant chips wrap and the keyboard can still be closing
            // after creation. Scroll the new row into view before tapping.
            text("绑定助手").performScrollTo().assertIsDisplayed().performClick()
            text("确认").performClick()
            rule.waitUntil(8000) { dao.grant(owner.id) != null }
            text("浏览文件").performScrollTo().assertIsDisplayed().performClick()
            text("新建目录").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("drafts")
            text("保存").performClick()
            text("drafts").performClick()
            text("设为本会话工作目录").performClick()
            rule.waitUntil(8000) { dao.directory(chat.id)?.path == "drafts" }
            text("新建文件").performClick()
            rule.onAllNodes(hasSetTextAction())[0].performTextInput("notes.md")
            rule.onAllNodes(hasSetTextAction())[1].performTextInput("草稿")
            text("保存").performClick()
            text("notes.md").performClick()
            text("查看或编辑文本").performClick()
            text("UTF-8 文本")
            rule.onNode(hasSetTextAction()).performTextReplacement("新内容")
            text("保存").performClick()
            val area = areas().single { it.title == title }
            rule.waitUntil(8000) { FileOperations.run(vm.app, area, "drafts") { it.read("notes.md") } == "新内容" }
            text("notes.md").performClick()
            text("删除文件").performClick()
            text("永久删除").performClick()
            text("空目录")
            assertTrue(FileOperations.run(vm.app, area, "drafts") { it.list("").isEmpty() })
            dao.removeChat(chat.id)
            assertNull(dao.directory(chat.id))
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            dao.removeChat(chat.id)
            dao.removeAssistant(owner.id)
            areas().find { it.title == title }?.let {
                dao.dropArea(it.id)
                File(vm.app.noBackupFilesDir, "areas/" + it.id).deleteRecursively()
            }
        }
    }

    // Dedicated English AVD with an empty /sdcard/NyxWorkFixture84.
    private fun approveFixture() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun tap(buttons: List<String>) {
            rule.waitUntil(15000) {
                val root = automation.rootInActiveWindow ?: return@waitUntil false
                if (root.packageName.toString() !in setOf("com.android.documentsui", "com.google.android.documentsui"))
                    return@waitUntil false
                if (root.findAccessibilityNodeInfosByText("NyxWorkFixture84").none {
                        it.isVisibleToUser && "NyxWorkFixture84" in it.text.toString()
                    }) return@waitUntil false
                val button = buttons.flatMap { root.findAccessibilityNodeInfosByText(it) }.firstOrNull { node ->
                    node.isVisibleToUser && node.isEnabled && node.isClickable &&
                        buttons.any { it.equals(node.text.toString(), ignoreCase = true) }
                }
                button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            tap(listOf("Use this folder"))
            tap(listOf("Allow"))
        } else tap(listOf("Select", "Select NyxWorkFixture84"))
    }

    @Test fun renewPickerGrantWithOpenDraft() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("mount") == "renew" &&
            Build.HARDWARE.startsWith("ranchu"))
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val resolver = vm.app.contentResolver
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:NyxWorkFixture84")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val instrument = InstrumentationRegistry.getInstrumentation()
        val other = DocumentsContract.buildTreeDocumentUri(tree.authority!!, "primary:Wrong-" + uid())
        val initial = DocumentsContract.buildDocumentUri(tree.authority!!, DocumentsContract.getTreeDocumentId(tree))
        val monitor = object : Instrumentation.ActivityMonitor() {
            var requests = 0
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return null
                // Only seed the first visit. Renewal must open the right location on its own.
                requests++
                if (requests == 1) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                else assertEquals(initial, IntentCompat.getParcelableExtra(intent, DocumentsContract.EXTRA_INITIAL_URI, android.net.Uri::class.java))
                return when (requests) {
                    2 -> Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                    3 -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(other).addFlags(flags))
                    else -> null
                }
            }
        }
        fun held() = resolver.persistedUriPermissions.find { it.uri == tree }
        val uri = tree.toString()
        assertNull(held())
        assertNull(vm.dao.byTree(uri))
        val title = "Renew-" + uid().take(6)
        val filename = "$title.txt"
        val draft = "保留草稿🌙"
        val owner = Assistant(name = title)
        val chat = Chat(assistant = owner.id)
        fun press(label: String) = text(label).performSemanticsAction(SemanticsActions.OnClick)
        fun rejected(block: () -> Any?) {
            val failure = runCatching(block).exceptionOrNull()
            assertTrue("Expected a denied operation, received $failure", failure is Problem)
        }
        instrument.addMonitor(monitor)
        try {
            rule.runOnUiThread { vm.openWork() }
            press("挂载手机目录")
            rule.onNode(hasSetTextAction()).performTextInput(title)
            press("选择目录")
            approveFixture()
            rule.waitUntil(10000) { vm.dao.byTree(uri) != null }
            val area = vm.dao.byTree(uri)!!
            assertEquals(title, area.title)
            vm.dao.put(owner)
            vm.dao.bind(owner.id, area.id)
            vm.dao.saveGrant(vm.dao.grant(owner.id)!!.change(FileTool.WRITE, true, true))
            vm.dao.chooseDirectory(chat, area.id, "")
            val access = vm.dao.fileAccess(owner.id, chat.id)!!
            assertTrue(access.prompt(FileTool.WRITE))
            FileOperations.run(vm.app, area) {
                assertTrue(it.list("").isEmpty())
                it.save(filename, "原文")
            }
            press("浏览文件")
            press(filename)
            press("查看或编辑文本")
            text("UTF-8 文本")
            rule.onNode(hasSetTextAction()).performTextReplacement(draft)
            val stale = workBackend(vm.app, area)
            val entry = stale.list(stale.root).single()
            resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertTrue(held()!!.isReadPermission && !held()!!.isWritePermission)
            press("保存")
            text("目录只有读取权限，请重新授权后再保存")
            FileOperations.run(vm.app, area) { assertEquals("原文", it.read(filename)) }
            rejected { stale.delete(entry) }
            rejected {
                FileOperations.run(vm.app, area) {
                    val value = it.read(filename)
                    assertEquals("原文", value)
                    resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    value
                }
            }
            assertNull(held())
            rejected { stale.list(stale.root) }
            rejected { stale.open(entry).use { it.read() } }
            rule.activityRule.scenario.recreate()
            text(draft)
            press("保存")
            text("目录授权已失效，请重新选择原目录")
            press("重新授权")
            rule.runOnIdle { assertEquals(2, monitor.requests) }
            text(draft)
            assertNull(held())
            press("重新授权")
            text("所选目录与原工作区不符，请重新选择原目录")
            assertNull(held())
            assertNull(vm.dao.byTree(other.toString()))
            assertTrue(resolver.persistedUriPermissions.none { it.uri == other })
            text(draft)
            press("重新授权")
            approveFixture()
            rule.waitUntil(10000) { held()?.isWritePermission == true }
            assertEquals(area, vm.dao.byTree(uri))
            assertEquals(access, vm.dao.fileAccess(owner.id, chat.id))
            FileOperations.run(vm.app, area) { assertEquals("原文", it.read(filename)) }
            text(draft)
            press("保存")
            rule.waitUntil(10000) { FileOperations.run(vm.app, area) { it.read(filename) == draft } }
            rule.waitUntil(8000) { rule.onAllNodesWithText("编辑文本").fetchSemanticsNodes().isEmpty() }
            press(filename)
            press("查看或编辑文本")
            text("UTF-8 文本")
            rule.onNode(hasSetTextAction()).performTextReplacement("未提交的第二稿")
            rule.activityRule.scenario.recreate()
            text("未提交的第二稿")
            FileOperations.run(vm.app, area) { it.save(filename, "另一个应用写入的内容", draft) }
            press("保存")
            text("文件已变化，请刷新")
            text("未提交的第二稿")
            FileOperations.run(vm.app, area) { assertEquals("另一个应用写入的内容", it.read(filename)) }
        } finally {
            instrument.removeMonitor(monitor)
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            vm.dao.removeChat(chat.id)
            vm.dao.removeAssistant(owner.id)
            vm.dao.byTree(uri)?.takeIf { it.title == title }?.let { area ->
                if (held()?.isWritePermission == true) FileOperations.run(vm.app, area) { files ->
                    if (files.list("").any { it.name == filename }) files.delete(filename)
                }
                vm.dao.dropArea(area.id)
            }
            if (held() != null) resolver.releasePersistableUriPermission(tree, flags)
        }
    }

    @Test fun missingGrantAndSymbolicLinkCannotExposeFiles() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val missing = WorkArea(title = "no-grant", tree = "content://io.nyxchat.invalid/tree/" + uid())
        assertTrue(runCatching { FileOperations.run(vm.app, missing) { it.list("") } }.exceptionOrNull() is Problem)
        val root = File(vm.app.cacheDir, uid()).apply { mkdirs() }
        try {
            val target = File(root, "outside.txt").apply { writeText("private") }
            val dir = File(root, "inside").apply { mkdirs() }
            java.nio.file.Files.createSymbolicLink(File(dir, "link").toPath(), target.toPath())
            val fs = WorkFiles(PrivateFiles(dir), root)
            assertTrue(fs.list("").isEmpty())
            assertTrue(runCatching { fs.read("link") }.isFailure)
            assertTrue(runCatching { fs.save("link", "overwrite") }.isFailure)
            assertEquals("private", target.readText())
        } finally { root.deleteRecursively() }
    }

    // Explicit emulator-only probe. The system picker must grant the empty fixture directory.
    @Test fun mountPickerFixture() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("mount") == "picker" &&
            Build.HARDWARE.startsWith("ranchu"))
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val instrument = InstrumentationRegistry.getInstrumentation()
        val initial = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:NyxWorkFixture84")
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT_TREE)
                    intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial)
                return null
            }
        }
        fun find() = runBlocking { vm.dao.areas().first().find { it.title == "TestSAF" } }
        val resolver = vm.app.contentResolver
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:NyxWorkFixture84")
        fun unmount(area: WorkArea) {
            assertEquals(tree.toString(), area.tree)
            assertEquals(area, vm.dao.byTree(tree.toString()))
            text("卸载目录").performScrollTo().assertIsDisplayed().performClick()
            text("解除所有助手对「TestSAF」的绑定并释放系统授权。保留手机上的原文件。").assertIsDisplayed()
            text("确认").performClick()
            rule.waitUntil(8000) { find() == null && resolver.persistedUriPermissions.none { it.uri == tree } }
            assertTrue(runCatching { FileOperations.run(vm.app, area) { it.list("") } }.isFailure)
            rule.waitUntil(8000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
        rule.runOnUiThread { vm.openWork() }
        // A prior interrupted run can leave this test's grant behind.
        find()?.let { unmount(it) }
        assertTrue(resolver.persistedUriPermissions.none { it.uri == tree })
        text("挂载手机目录").performScrollTo().assertIsDisplayed().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("TestSAF")
        instrument.addMonitor(monitor)
        try {
            text("选择目录").performClick()
            approveFixture()
        } finally { instrument.removeMonitor(monitor) }
        rule.waitUntil(10000) { find() != null }
        val area = find()!!
        assertEquals(tree.toString(), area.tree)
        try {
            FileOperations.run(vm.app, area) { f ->
                assertTrue(f.list("").isEmpty())
                f.save("test.txt", "old")
                f.save("test.txt", "updated", "old")
                f.move("test.txt", "sample.txt")
                assertEquals("updated", f.read("sample.txt"))
                f.delete("sample.txt")
                assertTrue(f.list("").isEmpty())
            }
        } finally { unmount(area) }
    }
}
