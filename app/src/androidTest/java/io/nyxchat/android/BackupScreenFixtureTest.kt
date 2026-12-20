package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import org.junit.*
import org.junit.Assert.*

// Destructive restore exercise. Run only on a fresh disposable test AVD.
class BackupScreenFixtureTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun reviewCancelAndConfirmOnFreshEmulator() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("backupFixture") == "empty-avd" &&
            Build.MODEL == "sdk_gphone64_x86_64" && Build.VERSION.SDK_INT == 35)
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value && vm.assistants.value.isNotEmpty() }
        val app = vm.app
        val dao = vm.dao
        for (table in listOf("Chat","Message","Provider","Model","Memory","WorkArea","ChatGptLogin","McpLogin")) {
            app.db.openHelper.readableDatabase.query("SELECT count(*) FROM $table").use {
                assertTrue(it.moveToFirst())
                assertEquals(table, 0L, it.getLong(0))
            }
        }
        // NyxApp records one local launch even when the database was freshly created.
        app.db.openHelper.readableDatabase.query("SELECT purpose,chat,source FROM Usage").use {
            assertEquals(1, it.count)
            assertTrue(it.moveToFirst())
            assertEquals("launch", it.getString(0))
            assertEquals("", it.getString(1))
            assertEquals("", it.getString(2))
        }
        assertEquals("main", vm.assistants.value.single().id)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val zip = File.createTempFile("roundtrip-", ".zip", File(app.cacheDir, "work-share").apply { mkdirs() })
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", zip)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                when (intent.action) {
                    Intent.ACTION_CREATE_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT ->
                        Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
                    else -> null
                }
        }
        fun find(text: String) = rule.onNodeWithText(text).also {
            rule.waitUntil(12000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }
        fun click(label: String) = find(label).performSemanticsAction(SemanticsActions.OnClick)
        val chat = Chat(assistant = "main", draft = "已备份草稿", title = "本地恢复测试")
        val testProvider = Provider(name = "模拟配置", base = "https://example.org/v1")
        dao.put(testProvider.copy(encryptedKey = Vault.seal("backup-fixture-only", testProvider.id)))
        dao.put(chat)
        val file = app.pictures.save(android.graphics.Bitmap.createBitmap(12, 12, android.graphics.Bitmap.Config.ARGB_8888))
        dao.put(Message(chat = chat.id, seq = 1, role = USER, body = "带图提问", pictures = file))
        instrument.addMonitor(monitor)
        try {
            rule.runOnUiThread { vm.page = Page.BACKUP }
            click("导出完整备份")
            click("取消")
            assertEquals(0L, zip.length())
            click("导出完整备份")
            click("选择保存位置")
            find("已导出完整备份，请妥善保管 ZIP 文件。")
            ZipFile(zip).use { archive ->
                assertNotNull(archive.getEntry("manifest.json"))
                val json = archive.getInputStream(archive.getEntry("data.json")).bufferedReader().use { it.readText() }
                assertTrue("backup-fixture-only" in json && "已备份草稿" in json)
                assertTrue(archive.entries().asSequence().any { it.name == "pictures/$file" })
            }
            dao.put(chat.copy(draft = "导出后修改的草稿"))
            click("从备份恢复")
            find("覆盖本机数据？")
            click("取消")
            assertEquals("导出后修改的草稿", dao.chat(chat.id)!!.draft)
            click("从备份恢复")
            find("覆盖本机数据？")
            assertEquals("导出后修改的草稿", dao.chat(chat.id)!!.draft)
            click("覆盖并恢复")
            find("备份已恢复。会话联网已关闭，请核对模型、联网地址和自定义规则。")
            assertEquals(chat.draft, dao.chat(chat.id)!!.draft)
            val message = dao.history(chat.id).single()
            assertEquals("带图提问", message.body)
            assertTrue(app.pictures.file(message.pictures).isFile)
            assertNotEquals(file, message.pictures)
            assertEquals("backup-fixture-only", Vault.open(dao.provider(testProvider.id)!!))
        } finally {
            instrument.removeMonitor(monitor)
            zip.delete()
        }
    }
}
