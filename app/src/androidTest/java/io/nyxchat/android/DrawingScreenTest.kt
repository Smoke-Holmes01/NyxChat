package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import okio.ByteString.Companion.toByteString
import java.io.File
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DrawingScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun reviewQueuedReferenceWithoutSendingOrUsingDraftPictures() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(8000) { vm.engine.ready.value }
        val dao = vm.dao
        val pictures = vm.app.pictures
        val names = List(3) { pictures.save(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)) }
        val request = "修改背景".withReferences(listOf(ImageUse(3, "主体")))
        val chat = Chat(assistant = "main", draft = "保留这份草稿", pictures = names.last(), boundary = 1,
            queue = listOf(request.changedImages(2)).encodeQueue())
        try {
            dao.put(chat)
            dao.put(Message(chat = chat.id, seq = 1, role = BOT, pictures = names.first()))
            dao.put(Message(chat = chat.id, seq = 2, role = BOT, pictures = names[1], body = "可用图片"))
            rule.runOnUiThread { vm.open(chat) }
            text("可用图片")
            text("追问 1").performClick()
            text("编辑").performClick()
            text("核对改图参考").performSemanticsAction(SemanticsActions.OnClick)
            text("图 3 已不可用")
            val dialog = hasAnyAncestor(isDialog())
            rule.onNode(dialog and hasText("图 1")).assertDoesNotExist()
            rule.onNode(dialog and hasText("图 3")).assertDoesNotExist()
            text("写入追问").performSemanticsAction(SemanticsActions.OnClick)
            text("参考图已变更或不可用，请重新选择")
            text("移除").performSemanticsAction(SemanticsActions.OnClick)
            rule.onNode(dialog and hasText("图 2")).performSemanticsAction(SemanticsActions.OnClick)
            rule.onNode(hasSetTextAction() and hasText("图 2 的用途")).performTextReplacement("主体")
            text("写入追问").performSemanticsAction(SemanticsActions.OnClick)
            text("保存到队列").performSemanticsAction(SemanticsActions.OnClick)
            val updated = "修改背景".withReferences(listOf(ImageUse(2, "主体")))
            rule.waitUntil(8000) { dao.chat(chat.id)?.queued() == listOf(updated) }
            assertEquals(chat.copy(queue = listOf(updated).encodeQueue()), dao.chat(chat.id))
            assertEquals(2, dao.history(chat.id).size)
            assertFalse(chat.id in vm.engine.playing.value)
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            dao.removeChat(chat.id)
            names.forEach { pictures.file(it).delete() }
        }
    }

    @Test fun chooseReorderAndApproveOnlyTheSpecifiedImages() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(8000) { vm.engine.ready.value }
        val dao = vm.dao
        LocalModel().use { server ->
            val provider = Provider(name = "local-images", base = server.base)
            val model = Model(provider = provider.id, remote = "sample", vision = true)
            val owner = Assistant(name = "图片顺序", model = model.id, drawing = true, imageModel = model.id)
            val pictures = vm.app.pictures
            fun sample(color: Int): String {
                val bitmap = Bitmap.createBitmap(36, 30, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(color)
                return pictures.save(bitmap)
            }
            val excluded = sample(android.graphics.Color.GRAY)
            val generated = sample(android.graphics.Color.RED)
            val fresh = sample(android.graphics.Color.BLUE)
            server.jpeg = pictures.file(fresh).readBytes()
            server.drawArgs = """{"prompt":"合成海报","references":[3,2],"purposes":["模型猜测","模型猜测"]}"""
            val chat = Chat(assistant = owner.id, draft = "draw-test", pictures = fresh, boundary = 1)
            dao.put(provider)
            dao.put(model)
            dao.put(owner)
            dao.put(chat)
            dao.put(Message(chat = chat.id, seq = 1, role = BOT, pictures = excluded))
            dao.put(Message(chat = chat.id, seq = 2, role = BOT, pictures = generated))
            val dialog = hasAnyAncestor(isDialog())
            fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                rule.waitUntil(8000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
                return rule.onAllNodes(matcher).onFirst()
            }
            fun press(label: String) = find(dialog and hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
            fun open() {
                rule.onNodeWithContentDescription("扩展功能").performClick()
                find(hasText("改图参考")).performScrollTo().assertIsDisplayed().performClick()
                find(dialog and hasText("写入草稿"))
            }
            try {
                rule.runOnUiThread { vm.open(chat) }
                text("sample")
                open()
                rule.onNode(dialog and hasText("图 1")).assertDoesNotExist()
                press("图 2")
                press("图 3")
                press("写入草稿")
                text("请为每张参考图填写用途")
                find(dialog and hasText("图 2 的用途") and hasSetTextAction()).performTextReplacement("原图背景")
                find(dialog and hasText("图 3 的用途") and hasSetTextAction()).performTextReplacement("新增主体")
                press("上移")
                press("写入草稿")
                val uses = listOf(ImageUse(3, "新增主体"), ImageUse(2, "原图背景"))
                val expected = chat.draft.withReferences(uses)
                rule.waitUntil(8000) { dao.chat(chat.id)?.draft == expected }
                // The draft can reach Room before the dialog and its IME finish closing.
                rule.waitUntil(8000) {
                    rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                        rule.onNode(hasSetTextAction() and hasText(expected)).isDisplayed()
                }
                rule.waitForStablePosition(hasContentDescription("扩展功能"))
                open()
                press("移除")
                press("取消")
                rule.waitForIdle()
                assertEquals(expected, dao.chat(chat.id)?.draft)
                assertTrue(server.requests.isEmpty())
                rule.onNodeWithContentDescription("发送").assertIsDisplayed().performClick()
                text("1. 图 3 · 新增主体")
                text("2. 图 2 · 原图背景")
                assertEquals(1, server.requests.size)
                assertFalse("图1(" in server.requests.first())
                assertNull(server.editBody)
                press("仅批准这一次")
                rule.waitUntil(12000) { chat.id !in vm.engine.active.value }
                val reply = dao.history(chat.id).last()
                assertEquals(reply.error, COMPLETE, reply.status)
                assertTrue(reply.pictures.isNotBlank())
                val bytes = checkNotNull(server.editBody)
                fun offset(name: String) = bytes.indexOf(pictures.file(name).readBytes().toByteString())
                assertTrue(offset(fresh) in 0 until offset(generated))
                assertEquals(-1, offset(excluded))
                assertTrue("输入图片1（图3）：新增主体" in bytes.utf8())
                assertFalse("模型猜测" in bytes.utf8())
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                val names = dao.history(chat.id).flatMap { it.pictures.images() } + fresh
                vm.engine.deleteChat(chat.id)
                vm.engine.removeAssistant(owner.id) {}
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(8000) { vm.providers.value.none { it.id == provider.id } }
                names.forEach { pictures.file(it).delete() }
            }
        }
    }

    @Test fun approveOpenPreviewAndShowSaveAction() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val dao = vm.dao
        LocalModel().use { server ->
            val provider = Provider(name = "art-local", base = server.base)
            val model = Model(provider = provider.id, remote = "sample")
            val owner = Assistant(name = "绘图测试", model = model.id, drawing = true, imageModel = model.id)
            val chat = Chat(assistant = owner.id)
            val file = vm.app.pictures.save(Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888))
            server.jpeg = vm.app.pictures.file(file).readBytes()
            dao.put(provider)
            dao.put(model)
            dao.put(owner)
            try {
                rule.runOnUiThread { vm.open(chat) }
                text("sample")
                rule.typeInComposer("draw-test")
                rule.waitUntil(8000) { dao.chat(chat.id)?.draft == "draw-test" }
                rule.onNodeWithContentDescription("发送").assertIsDisplayed().performClick()
                text("仅使用文字，不附参考图")
                text("一只鸟")
                assertEquals(1, server.requests.size)
                text("仅批准这一次").performClick()
                text("图 1")
                rule.waitUntil(10000) { chat.id !in vm.engine.active.value && vm.engine.approvals.value[chat.id] == null }
                rule.onNodeWithContentDescription("查看图片").performScrollTo().assertIsDisplayed().performClick()
                val dest = File.createTempFile("save-photo-", ".jpg", File(vm.app.cacheDir, "work-share").apply { mkdirs() })
                val uri = FileProvider.getUriForFile(vm.app, vm.app.packageName + ".capture", dest)
                dest.writeText("keep")
                val instrument = InstrumentationRegistry.getInstrumentation()
                val monitor = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                        if (intent.action != Intent.ACTION_CREATE_DOCUMENT || intent.type != "image/jpeg") return null
                        return Instrumentation.ActivityResult(if (hits == 0) Activity.RESULT_CANCELED else Activity.RESULT_OK, Intent().setData(uri))
                    }
                }
                instrument.addMonitor(monitor)
                try {
                    text("保存图片").assertIsDisplayed().performClick()
                    rule.waitUntil(8000) { monitor.hits == 1 && vm.saves.pending == null }
                    assertEquals("keep", dest.readText())
                    text("保存图片").performClick()
                    rule.waitUntil(8000) { monitor.hits == 2 && vm.saves.pending == null }
                    assertArrayEquals(vm.app.pictures.file(dao.history(chat.id).last().pictures).readBytes(), dest.readBytes())
                } finally {
                    instrument.removeMonitor(monitor)
                    dest.delete()
                }
                rule.onNodeWithContentDescription("关闭").performClick()
                assertEquals(2, server.requests.size)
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
