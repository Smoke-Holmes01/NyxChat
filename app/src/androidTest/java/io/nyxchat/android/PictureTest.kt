package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.serialization.json.*
import java.io.File
import org.junit.*
import org.junit.Assert.*

class PictureTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun pickerExplainsUnavailableChoicesAndSwitchesToVisionWithoutResendingHistory() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val dao = vm.dao
        LocalModel().use { local ->
            val provider = Provider(name = "模型切换", base = local.base)
            val prefix = uid().take(6)
            val current = Model(provider = provider.id, remote = "$prefix-current", vision = true)
            val text = Model(provider = provider.id, remote = "$prefix-text", vision = false)
            val unknown = Model(provider = provider.id, remote = "$prefix-unknown")
            val good = Model(provider = provider.id, remote = "$prefix-good", autoVision = true)
            val owner = Assistant(name = "切换测试", model = text.id)
            val chat = Chat(assistant = owner.id, provider = provider.id, model = current.id,
                boundary = 2, draft = "新问题", title = "图像测试")
            val photo = vm.app.pictures.save(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888))
            val question = Message(chat = chat.id, seq = 1, role = USER, pictures = photo, body = "旧图说明")
            try {
                dao.put(provider)
                listOf(current, text, unknown, good).forEach { dao.put(it) }
                dao.put(owner)
                dao.put(chat)
                dao.put(question)
                dao.put(Message(chat = chat.id, seq = 2, role = BOT, body = "历史回答"))
                rule.waitUntil(8000) { good in vm.models.value && owner in vm.assistants.value }
                rule.runOnUiThread { vm.open(chat) }
                rule.waitUntil(8000) { rule.onAllNodesWithText("历史回答").fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithContentDescription("切换模型").performClick()
                rule.waitUntil(8000) { rule.onAllNodesWithText("选择模型").fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText("恢复默认模型").assertIsNotEnabled()
                var query = "筛选服务商或模型…"
                fun filter(model: Model): SemanticsNodeInteraction {
                    rule.onNode(hasSetTextAction() and hasText(query)).performTextReplacement(model.remote)
                    query = model.remote
                    val item = hasClickAction() and hasText(model.remote) and !hasSetTextAction()
                    rule.waitUntil(8000) { rule.onAllNodes(item).fetchSemanticsNodes().isNotEmpty() }
                    return rule.onNode(item)
                }
                filter(text).assertIsNotEnabled().assertTextContains("对话包含图片，无法使用纯文字模型")
                filter(unknown).assertIsNotEnabled().assertTextContains("对话包含图片，请先在模型设置中确认图片输入能力")
                assertEquals(chat, dao.chat(chat.id))
                filter(good).assertIsEnabled().performClick()
                rule.waitUntil(8000) { dao.chat(chat.id)?.model == good.id }
                rule.waitUntil(8000) { rule.onAllNodesWithText("选择模型").fetchSemanticsNodes().isEmpty() }
                assertTrue(local.requests.isEmpty())
                assertEquals(question, dao.message(question.id))
                assertEquals(chat.draft, dao.chat(chat.id)!!.draft)
                rule.onNodeWithContentDescription("发送").performClick()
                rule.waitUntil(10000) {
                    val history = dao.history(chat.id)
                    history.size == 4 && history.last().status != RUNNING && chat.id !in vm.engine.active.value
                }
                val reply = dao.history(chat.id).last()
                assertEquals(reply.error, COMPLETE, reply.status)
                val request = local.requests.single()
                assertTrue(good.remote in request && chat.draft in request)
                assertFalse("旧图说明" in request || "历史回答" in request || "data:image" in request)
                assertEquals("收到！", reply.body)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                dao.removeChat(chat.id)
                dao.removeAssistant(owner.id)
                dao.removeModelsForProvider(provider.id)
                dao.removeProvider(provider.id)
                vm.app.pictures.file(photo).delete()
            }
        }
    }

    @Test fun cropAndMarkSendOnlyRenderedPixelsAndRewindInOrder() {
        val app = rule.activity.application as NyxApp
        val dao = app.engine.dao
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        LocalModel().use { server ->
            val provider = Provider(name = "photo", base = server.base)
            val model = Model(provider = provider.id, remote = "photo", vision = true)
            dao.put(provider)
            dao.put(model)
            val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            android.graphics.Canvas(bitmap).drawRect(0f, 0f, 65f, 400f, android.graphics.Paint().apply { color = Color.BLUE })
            val original = File(app.cacheDir, "sample.png")
            original.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val first = app.pictures.import(Uri.fromFile(original))
            val second = app.pictures.save(bitmap)
            val chat = Chat(assistant = "main", pictures = "$first,$second", model = model.id)
            dao.put(chat)
            rule.runOnUiThread { vm.open(chat) }
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("编辑图片").fetchSemanticsNodes().size == 2 }
            rule.onAllNodesWithContentDescription("编辑图片")[0].performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("图像编辑区").fetchSemanticsNodes().isNotEmpty() }
            val canvas = rule.onNodeWithContentDescription("图像编辑区")
            canvas.performTouchInput {
                swipe(Offset(width * 0.25f, height * 0.25f), Offset(width * 0.85f, height * 0.85f), 500)
            }
            rule.onNodeWithText("标注").performClick()
            canvas.performTouchInput {
                swipe(Offset(width * 0.3f, height * 0.5f), Offset(width * 0.8f, height * 0.5f), 500)
            }
            rule.onNodeWithText("应用").performClick()
            rule.waitUntil(5000) { dao.chat(chat.id)?.pictures != chat.pictures }
            val edited = dao.chat(chat.id)!!.pictures
            assertEquals(second, edited.images().last())
            rule.onNodeWithContentDescription("发送").performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithText("收到！").fetchSemanticsNodes().isNotEmpty() }
            val request = Json.parseToJsonElement(server.requests.single().substringAfter('\n')).jsonObject
            val parts = request["messages"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray
            assertEquals(2, parts.size)
            parts.forEachIndexed { i, element ->
                val uri = element.jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
                val bytes = Base64.decode(uri.substringAfter(','), Base64.DEFAULT)
                assertArrayEquals(app.pictures.file(edited.images()[i]).readBytes(), bytes)
                val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (i == 0) {
                    assertTrue("cropped width ${image.width}", image.width in 180..290)
                    val pixels = IntArray(image.width * image.height)
                    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
                    assertFalse("blue strip survived crop", pixels.any { Color.blue(it) - Color.red(it) > 100 })
                    assertTrue("red markup missing", pixels.any { Color.red(it) - Color.green(it) > 100 })
                } else assertEquals(400, image.width)
            }
            rule.onNodeWithContentDescription("编辑").performClick()
            rule.onNodeWithText("确认").performClick()
            rule.waitUntil(5000) { dao.history(chat.id).isEmpty() }
            assertEquals(edited, dao.chat(chat.id)!!.pictures)
            assertEquals(1, server.requests.size)
        }
    }

    @Test fun captureAndGalleryKeepDraftOrderAndDiscardTemporaryPhoto() {
        val app = rule.activity.application as NyxApp
        Assume.assumeTrue(app.checkSelfPermission(android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val chat = Chat(assistant = "main", draft = "比较三张图")
        vm.dao.put(chat)
        val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
        val input = listOf(100, 120, 140).map { width ->
            val file = File.createTempFile("image-", ".jpg", dir)
            val bitmap = Bitmap.createBitmap(width, 64, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.GREEN)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
            file
        }
        fun uri(i: Int) = FileProvider.getUriForFile(app, app.packageName + ".capture", input[i])
        val instrument = InstrumentationRegistry.getInstrumentation()
        val captured = java.util.concurrent.atomic.AtomicReference<Uri>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            @Suppress("DEPRECATION")
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                val result = Intent()
                when (intent.action) {
                    MediaStore.ACTION_IMAGE_CAPTURE -> {
                        val out = checkNotNull(intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT))
                        check(out.authority == app.packageName + ".capture")
                        captured.set(out)
                        checkNotNull(app.contentResolver.openOutputStream(out)).use { it.write(input.first().readBytes()) }
                    }
                    Intent.ACTION_GET_CONTENT -> {
                        check(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
                        result.clipData = ClipData.newRawUri("photos", uri(1)).apply { addItem(ClipData.Item(uri(2))) }
                    }
                    else -> return null
                }
                return Instrumentation.ActivityResult(Activity.RESULT_OK, result)
            }
        }
        fun choose(label: String, count: Int) {
            rule.onNodeWithContentDescription("扩展功能").performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(label).performClick()
            rule.waitUntil(12000) { vm.dao.chat(chat.id)?.pictures?.images()?.size == count }
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("编辑图片").fetchSemanticsNodes().size == count }
        }
        instrument.addMonitor(monitor)
        try {
            rule.runOnUiThread { vm.open(chat) }
            rule.waitUntil(8000) { rule.onAllNodesWithText(chat.draft).fetchSemanticsNodes().isNotEmpty() }
            choose("拍照", 1)
            val name = checkNotNull(captured.get().lastPathSegment)
            assertFalse(File(app.cacheDir, "camera/$name").exists())
            choose("相册", 3)
            val saved = vm.dao.chat(chat.id)!!
            assertEquals(chat.draft, saved.draft)
            assertTrue(vm.dao.history(chat.id).isEmpty())
            assertEquals(listOf(100, 120, 140), saved.pictures.images().map {
                BitmapFactory.decodeFile(app.pictures.file(it).absolutePath).width
            })
        } finally {
            instrument.removeMonitor(monitor)
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            val names = vm.dao.chat(chat.id)?.pictures?.images().orEmpty()
            vm.dao.removeChat(chat.id)
            names.forEach { app.pictures.file(it).delete() }
            input.forEach { it.delete() }
        }
    }
}

