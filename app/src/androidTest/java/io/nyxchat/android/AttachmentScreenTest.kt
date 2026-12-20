package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AttachmentScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun pasteOpenDraftEditAndSend() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val dao = vm.dao
        LocalModel().use { server ->
            val provider = Provider(name = "paste-local", base = server.base)
            val model = Model(provider = provider.id, remote = "sample")
            val owner = Assistant(name = "附件测试", model = model.id)
            val chat = Chat(assistant = owner.id)
            dao.put(provider)
            dao.put(model)
            dao.put(owner)
            try {
                rule.runOnUiThread { vm.open(chat) }
                text("sample")
                rule.typeInComposer("甲".repeat(2200))
                rule.waitUntil(10000) { dao.chat(chat.id)?.pasted?.length == 2200 }
                text("文字附件 · 2200 字符")
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                rule.runOnUiThread { vm.openId(chat.id) }
                text("文字附件 · 2200 字符").performClick()
                rule.onNode(hasText("甲".repeat(2200)) and hasSetTextAction()).performTextReplacement("附件内容")
                text("保存").performClick()
                text("文字附件 · 4 字符")
                rule.typeInComposer("请阅读")
                rule.waitUntil(8000) { dao.chat(chat.id)?.draft == "请阅读" }
                rule.onNodeWithContentDescription("发送").assertIsDisplayed().performClick()
                text("收到！")
                assertTrue("附件内容" in server.requests.single())
                assertEquals("请阅读", dao.history(chat.id).first().body)
                assertNull(dao.chat(chat.id)!!.pasted)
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

    @Test fun reorderedSlidesAppendToDraftAndOnlyReviewedTextIsSent() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = vm.app
        val file = File.createTempFile("deck-", ".pptx", File(app.cacheDir, "work-share").apply { mkdirs() })
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        ZipOutputStream(file.outputStream()).use { zip ->
            fun part(name: String, xml: String) {
                zip.putNextEntry(ZipEntry("ppt/$name"))
                zip.write(xml.toByteArray())
                zip.closeEntry()
            }
            part("presentation.xml", """<presentation xmlns:r="$rel"><sldIdLst>
                <sldId id="257" r:id="b"/><sldId id="256" r:id="a"/></sldIdLst></presentation>""")
            part("_rels/presentation.xml.rels", """<Relationships>
                <Relationship Id="a" Type="$rel/slide" Target="slides/slide1.xml"/>
                <Relationship Id="b" Type="$rel/slide" Target="slides/slide2.xml"/></Relationships>""")
            part("slides/slide1.xml", "<p><t>待删段落</t></p>")
            part("slides/slide2.xml", "<p><t>保留段落</t></p>")
            part("slides/slide3.xml", "<p><t>孤立页</t></p>")
        }
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", file)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) Instrumentation.ActivityResult(
                    Activity.RESULT_OK, Intent().setData(uri)
                ) else null
        }
        val enter = vm.options.value.enterSend
        LocalModel().use { server ->
            val provider = Provider(name = "doc-local", base = server.base)
            val model = Model(provider = provider.id, remote = "sample")
            val owner = Assistant(name = "导入测试", model = model.id)
            val chat = Chat(assistant = owner.id)
            vm.dao.put(provider)
            vm.dao.put(model)
            vm.dao.put(owner)
            instrument.addMonitor(monitor)
            try {
                app.edit { it.copy(enterSend = true) }
                rule.runOnUiThread { vm.open(chat) }
                text("sample")
                rule.typeInComposer("请概括")
                rule.waitUntil(8000) { vm.dao.chat(chat.id)?.draft == "请概括" }
                rule.onNodeWithContentDescription("扩展功能").assertIsDisplayed().performClick()
                text("导入文档").performClick()
                rule.waitUntil(12000) { vm.dao.chat(chat.id)?.draft?.contains("【文件结束】") == true }
                val draft = vm.dao.chat(chat.id)!!.draft
                assertTrue(draft.startsWith("请概括\n\n【文件：${file.name}】"))
                assertTrue(draft.indexOf("保留段落") in 0 until draft.indexOf("待删段落"))
                assertFalse(draft.contains("孤立页"))
                assertTrue(server.requests.isEmpty())
                text("完成")
                val reviewed = "请概括\n保留段落"
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement(reviewed)
                text("完成").performClick()
                rule.waitUntil(8000) { vm.options.value.enterSend == true }
                rule.onNode(hasSetTextAction() and hasText(reviewed)).performImeAction()
                text("收到！")
                assertEquals(reviewed, vm.dao.history(chat.id).first().body)
                val request = server.requests.single()
                assertTrue("保留段落" in request)
                assertFalse("待删段落" in request || "孤立页" in request || file.name in request)
            } finally {
                instrument.removeMonitor(monitor)
                file.delete()
                app.edit { it.copy(enterSend = enter) }
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                vm.engine.deleteChat(chat.id)
                vm.engine.removeAssistant(owner.id) {}
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(10000) { vm.providers.value.none { it.id == provider.id } && vm.options.value.enterSend == enter }
            }
        }
    }
}
