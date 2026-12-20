package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExportScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val chat = Chat(assistant = "main", title = "标题含隐私")
    private val first = Message(chat = chat.id, seq = 1, role = USER, body = "未选中的内容", pasted = "隐私附件")
    private val answer = Message(chat = chat.id, seq = 2, role = BOT, body = "公开回答", thought = "仅供思考\n".repeat(4))
    private val opened = CopyOnWriteArrayList<Pair<String?, String?>>()
    @Volatile private var cancel = false
    private lateinit var vm: Workspace
    private lateinit var dest: File

    private fun fixture(messages: List<Message>, test: () -> Unit) {
        vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val app = vm.app
        dest = File.createTempFile("test-export-", ".tmp", File(app.cacheDir, "work-share").apply { mkdirs() })
        dest.writeText("原文件")
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", dest)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                opened.add(intent.type to intent.getStringExtra(Intent.EXTRA_TITLE))
                return if (cancel) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, Intent().setData(uri))
                    else Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrument.addMonitor(monitor)
        try {
            app.db.runInTransaction {
                vm.dao.put(chat)
                messages.forEach { vm.dao.put(it) }
            }
            rule.runOnUiThread { vm.open(chat) }
            rule.waitUntil(8000) { rule.onAllNodesWithContentDescription("更多操作").fetchSemanticsNodes().isNotEmpty() }
            test()
        } finally {
            instrument.removeMonitor(monitor)
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            vm.dao.removeChat(chat.id)
            dest.delete()
        }
    }

    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val node = rule.onNode(matcher)
        rule.waitUntil(8000) { node.isDisplayed() }
        return node
    }
    private fun click(text: String) = visible(hasText(text)).performClick()
    private fun more() {
        visible(hasContentDescription("更多选项")).performClick()
        click("导出对话")
        visible(hasText("Markdown"))
    }
    private fun save(label: String) {
        val before = opened.size
        click(label)
        rule.waitUntil(10000) { opened.size == before + 1 && vm.saves.pending == null }
        rule.waitForIdle()
    }

    @Test fun cancelReselectAndSavePartialMarkdownWithoutOriginalTitle() = fixture(listOf(first, answer)) {
        more()
        click("全不选")
        visible(hasText("导出 0 条消息")).assertIsNotEnabled()
        visible(hasText("公开回答") and hasAnyAncestor(isDialog())).performClick()
        cancel = true
        save("导出 1 条消息")
        assertEquals("原文件", dest.readText())
        cancel = false
        save("导出 1 条消息")
        assertEquals("text/markdown" to "NyxChat.md", opened.last())
        val md = dest.readText()
        assertTrue(md.contains("公开回答"))
        assertTrue(listOf("隐私", "未选中", "仅供思考").none { it in md })
        more()
        rule.onNode(isToggleable() and hasAnyAncestor(isDialog())).performClick()
        save("导出 2 条消息")
        val full = dest.readText()
        assertTrue(full.contains(chat.title) && full.contains(first.pasted!!) && full.contains(answer.thought!!))
        assertTrue(full.indexOf(first.body) in 0 until full.indexOf(answer.body))
    }

    @Test fun fullMarkdownIncludesOlderPagesAndUntruncatedAttachment() {
        val attachment = "旧页附件".repeat(900) + "末尾标记"
        val rows = listOf(first.copy(pasted = attachment)) + (2L..72L).map {
            answer.copy(id = uid(), seq = it, body = "回答第${it}条")
        }
        fixture(rows) {
            more()
            save("导出 72 条消息")
            val text = dest.readText()
            assertTrue(attachment in text)
            assertTrue(rows.zipWithNext().all { (a, b) -> text.indexOf(a.body) in 0 until text.indexOf(b.body) })
            assertFalse("仅供思考" in text)
        }
    }

    @Test fun keywordSelectionReadsOldAttachmentsAndNeverExportsHiddenRows() {
        val old = answer.copy(body = "首条回答", pasted = "长".repeat(3000) + "ÄBC-末尾", seq = 1)
        val recent = answer.copy(id = uid(), body = "最新äbc", seq = 71, thought = null)
        val hidden = (2L..70L).map { first.copy(id = uid(), seq = it) }
        fixture(listOf(old) + hidden + recent) {
            more()
            click("筛选")
            val input = rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            input.performTextReplacement("仅供思考")
            visible(hasText("没有匹配的消息"))
            visible(hasText("导出 0 条消息")).assertIsNotEnabled()
            input.performTextReplacement("äbc")
            visible(hasText("全选匹配") and isEnabled()).performClick()
            visible(hasText("导出 2 条消息")).assertIsEnabled()
            input.performTextReplacement("末尾")
            visible(hasText("导出 0 条消息")).assertIsNotEnabled()
            click("退出筛选")
            visible(hasText("导出 0 条消息")).assertIsNotEnabled()
            click("筛选")
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("äbc")
            visible(hasText("全选匹配") and isEnabled()).performClick()
            rule.onNode(isToggleable() and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            save("导出 2 条消息")
            val text = dest.readText()
            assertTrue(old.pasted!! in text && old.thought!! in text)
            assertTrue(text.indexOf(old.body) in 0 until text.indexOf(recent.body))
            assertFalse("隐私" in text || first.body in text)
        }
    }

    @Test fun stalePickerAndDuplicateResultCannotOverwriteDestination() = fixture(listOf(first, answer)) {
        val uri = FileProvider.getUriForFile(vm.app, vm.app.packageName + ".capture", dest)
        fun attempt(change: () -> Unit) {
            val frame = runBlocking { vm.app.db.watchFrame(chat.id).first() }
            val request = selectionExport(chat, frame, setOf(answer.id), false, false)
            rule.runOnUiThread { vm.saves.launch(vm.app, request) {} }
            change()
            rule.runOnUiThread {
                vm.saves.finish(vm, uri)
                vm.saves.finish(vm, uri)
            }
            rule.waitUntil(8000) { vm.saves.pending == null }
        }
        val before = vm.saves.completed
        attempt { vm.dao.put(answer.copy(body = "不同的末条")) }
        assertEquals("原文件", dest.readText())
        attempt {
            vm.app.db.runInTransaction {
                vm.dao.removeChat(chat.id)
                vm.dao.put(chat)
                vm.dao.put(first)
                vm.dao.put(answer)
            }
        }
        assertEquals("原文件", dest.readText())
        assertEquals(before, vm.saves.completed)
        attempt {}
        assertEquals(before + 1, vm.saves.completed)
        assertTrue(answer.body in dest.readText())
    }

    @Test fun pngUsesOnlySelectedMessagesAndExplicitThoughts() = fixture(listOf(first, answer)) {
        fun export(thoughts: Boolean): Int {
            more()
            click("PNG")
            click("全不选")
            visible(hasText("公开回答") and hasAnyAncestor(isDialog())).performClick()
            if (thoughts) rule.onNode(isToggleable() and hasAnyAncestor(isDialog())).performClick()
            save("导出 1 条消息")
            assertEquals("image/png" to "NyxChat.png", opened.last())
            val actual = BitmapFactory.decodeFile(dest.path)!!
            val out = ByteArrayOutputStream()
            renderPng(out, "NyxChat 对话节选", listOf(answer), thoughts, vm.app.pictures)
            val expected = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())!!
            try {
                assertTrue(actual.sameAs(expected))
                return actual.height
            } finally { actual.recycle(); expected.recycle() }
        }
        val compact = export(false)
        assertTrue(export(true) > compact)
    }

    private fun assertTailPainted(marker: String) {
        rule.runOnUiThread { vm.locate(answer.id, end = true) }
        visible(hasContentDescription("更多操作"))
        val end = visible(hasText(marker, substring = true))
        val pixels = end.captureToImage().toPixelMap()
        var min = 1f
        var max = 0f
        for (y in (pixels.height - 110).coerceAtLeast(0) until pixels.height) {
            for (x in 4 until pixels.width - 4) {
                val value = pixels[x, y].luminance()
                min = minOf(min, value)
                max = maxOf(max, value)
            }
        }
        assertTrue("Unpainted $marker at ${pixels.width}x${pixels.height} ($min..$max)", max - min > .25f)
    }

    @Test fun tallCodeKeepsOneToolbarAndFullSource() {
        val raw = "// " + "wide".repeat(90) + "\r\n" + "val x = 1\r\n".repeat(2198) + "val tail = 42\r\n"
        val msg = answer.copy(body = "开头\n~~~kotlin\r\n$raw~~~", thought = null)
        fixture(listOf(msg)) {
            fun menu() {
                rule.runOnUiThread { vm.locate(answer.id) }
                visible(hasContentDescription("代码选项")).performClick()
            }
            assertTailPainted("val tail = 42")
            // Only the first slice has a wide line. The last must share its scroll range.
            val horizontal = SemanticsProperties.HorizontalScrollAxisRange
            val scroll = rule.onNode(SemanticsMatcher.keyIsDefined(horizontal) and
                hasAnyDescendant(hasText("val tail = 42", substring = true)))
            visible(hasText("val tail = 42", substring = true)).performTouchInput { swipeLeft() }
            rule.waitUntil(5000) { scroll.fetchSemanticsNode().config[horizontal].value() > 0f }
            menu()
            click("显示行号")
            menu()
            click("自动换行")
            assertTailPainted("2200  val tail = 42")
            menu()
            click("折叠代码")
            rule.onAllNodesWithText("val tail", substring = true).assertCountEquals(0)
            rule.onAllNodesWithContentDescription("复制代码").assertCountEquals(1)
            if (InstrumentationRegistry.getArguments().getString("nyxClipboard") == "true") {
                visible(hasContentDescription("复制代码")).performClick()
                rule.runOnUiThread { assertCopiedText(raw) }
            }
            menu()
            save("保存代码")
            assertEquals("text/plain" to "code.kt", opened.single())
            assertArrayEquals(raw.toByteArray(), dest.readBytes())
            assertEquals(msg.body, vm.dao.message(msg.id)!!.body)
        }
    }

    @Test fun longExplanationAfterFenceStillPaintsLastLine() {
        val body = "~~~kt\nval x = 1\n~~~\n" + "说明文字\n".repeat(2200) + "**最后说明**"
        fixture(listOf(answer.copy(body = body, thought = null))) {
            assertTailPainted("最后说明")
            rule.onAllNodesWithContentDescription("复制代码").assertCountEquals(1)
        }
    }

    @Test fun sourceSurvivesNumberingWrappingAndCollapse() {
        val raw = "\tval text = \"你好\"  \r\n\r\nprintln(text)\r\n"
        fixture(listOf(answer.copy(body = "~~~~kotlin\r\n$raw~~~~", thought = null))) {
            fun menu() = rule.onNodeWithContentDescription("代码选项").performScrollTo().assertIsDisplayed().performClick()
            menu()
            click("显示行号")
            val numbered = "1  \tval text = \"你好\"  \n2  \n3  println(text)"
            rule.onNodeWithText(numbered).assertExists()
            menu()
            click("自动换行")
            menu()
            click("折叠代码")
            rule.onNodeWithText(numbered).assertDoesNotExist()
            menu()
            save("保存代码")
            assertEquals("text/plain" to "code.kt", opened.single())
            assertArrayEquals(raw.toByteArray(), dest.readBytes())
            menu()
            click("展开代码")
            rule.onNodeWithText(numbered).assertExists()
        }
    }

    @Test fun missingImagesAndOverlongPngNeverTruncateDestination() = fixture(listOf(answer)) {
        fun write(row: Message, png: Boolean) {
            vm.dao.put(row)
            val frame = runBlocking { vm.app.db.watchFrame(chat.id).first() }
            val request = selectionExport(chat, frame, setOf(row.id), false, png)
            rule.runOnUiThread {
                vm.saves.launch(vm.app, request) {
                    vm.saves.finish(vm, FileProvider.getUriForFile(vm.app, vm.app.packageName + ".capture", dest))
                }
            }
            rule.waitUntil(8000) { vm.saves.pending == null }
            assertEquals("原文件", dest.readText())
        }
        val before = vm.app.cacheDir.list().orEmpty().filter { it.startsWith("export-") }.toSet()
        write(answer.copy(pictures = uid() + ".jpg"), false)
        write(answer.copy(body = "段落\n".repeat(600)), true)
        assertEquals(before, vm.app.cacheDir.list().orEmpty().filter { it.startsWith("export-") }.toSet())
    }

    @Test fun metricsCombineToolAndReplyAndIgnoreUnrelatedRequests() {
        val step = ToolStep("nyx_time", "读取时间", "{}", "已完成", "10:00")
        fixture(listOf(answer.copy(thought = null, trace = Json.encodeToString(listOf(step))))) {
            val rows = listOf(
                Usage(uid(), chat.id, "sample", "tool", 15, input = 10, output = 5, cached = 0, elapsed = 500, replyId = answer.id),
                Usage(answer.id, chat.id, "sample", "chat", 45, input = 30, output = 15, cached = 20, elapsed = 2000),
                Usage(uid(), chat.id, "sample", "chat", 999, input = 998, output = 1)
            )
            try {
                rows.forEach { vm.dao.record(it) }
                rule.onNodeWithContentDescription("回答用量").performScrollTo().performClick()
                visible(hasText("工具步骤 1 · 已记录 2 次模型调用"))
                rule.onNodeWithText("共 60 Token · 输入 40 · 输出 20").assertExists()
                rule.onNodeWithText("缓存命中 ${"%.1f".format(50.0)}% · 复用 20 Token", substring = true).assertExists()
                rule.onNodeWithText("总耗时 ${"%.2f".format(2.0)} 秒").assertExists()
                rule.onNodeWithText("平均输出 ${"%.1f".format(10.0)} Token / 秒（含等待）").assertExists()
                click("关闭")
            } finally {
                rows.forEach { vm.app.db.openHelper.writableDatabase.execSQL("DELETE FROM Usage WHERE request=?", arrayOf(it.request)) }
            }
        }
    }
}
