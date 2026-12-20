package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class ReadingScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun unavailableOrInvalidPreviewKeepsSourceAndReturnsToChat() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val noProvider = rule.runOnUiThread { android.webkit.WebView.getCurrentWebViewPackage() == null }
        val reason = if (noProvider) "系统 WebView 不可用，已显示原文" else "预览失败，已显示原文"
        val chat = Chat(assistant = "main", title = "预览回退")
        // On a device with WebView, front matter is rejected before graph rendering.
        val source = if (noProvider) "flowchart LR\nA --> B" else "---\n配置\n---\nflowchart LR\nA --> B"
        val message = Message(chat = chat.id, role = BOT, seq = 1, body = "~~~mermaid\n$source\n~~~")
        vm.dao.put(chat)
        vm.dao.put(message)
        try {
            rule.runOnUiThread { vm.open(chat) }
            text(reason).performScrollTo().assertIsDisplayed()
            rule.onNode(hasText("A --> B", substring = true)).performScrollTo().assertIsDisplayed()
            text("Mermaid 图表").performScrollTo().performClick()
            val dialog = hasAnyAncestor(isDialog())
            rule.waitUntil(20000) { rule.onAllNodes(hasText(reason) and dialog).fetchSemanticsNodes().isNotEmpty() }
            rule.onNode(hasText("A --> B", substring = true) and dialog).assertIsDisplayed()
            rule.onAllNodes(hasText("导出 PNG") and dialog).assertCountEquals(0)
            rule.onNode(hasContentDescription("返回") and dialog).performClick()
            rule.onNodeWithContentDescription("代码选项").performScrollTo().performClick()
            text("展开代码").performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithText("A --> B", substring = true).fetchSemanticsNodes().size >= 2 }
            assertEquals(message.body, vm.dao.message(message.id)!!.body)
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.dao.removeChat(chat.id)
        }
    }

    @Test fun validFontSurvivesBadReplacementAndReload() {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, uid()).apply { mkdirs() }
        try {
            val font = LocalFont(root)
            val system = File("/system/fonts").listFiles()!!.first { it.extension == "ttf" && it.length() in 10000..2000000 }
            system.inputStream().use { font.import(it) }
            assertNotNull(font.read())
            assertTrue(runCatching { font.import("fake typeface".byteInputStream()) }.isFailure)
            assertArrayEquals(system.readBytes(), font.file.readBytes())
            assertNotNull(LocalFont(root).read())
        } finally { root.deleteRecursively() }
    }

    @Test fun importedPhotosBelongToTheSelectedAssistantAndPersonalProfile() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val dao = vm.dao
        val app = vm.app
        val old = runBlocking { app.prefs.values.first() }
        val owner = Assistant(name = "背景测试", animated = true)
        dao.put(owner)
        val original = File(app.cacheDir, uid() + ".jpg")
        val imported = mutableListOf<String>()
        try {
            original.outputStream().use {
                android.graphics.Bitmap.createBitmap(20, 20, android.graphics.Bitmap.Config.ARGB_8888)
                    .compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it)
            }
            runBlocking {
                app.importDecoration(android.net.Uri.fromFile(original), owner.id)
                app.importDecoration(android.net.Uri.fromFile(original), null)
            }
            val options = runBlocking { dao.options().first()!! }
            val changed = dao.assistant(owner.id)!!
            imported.add(changed.wallpaper!!)
            imported.add(options.myPortrait!!)
            assertEquals(2, imported.distinct().size)
            assertFalse(changed.animated!!)
            assertTrue(options.showUser!!)
            assertTrue(imported.all { app.pictures.file(it).isFile && it in dao.attachments() })
            assertTrue(original.exists())
        } finally {
            runBlocking { app.storageAction { dao.removeAssistant(owner.id); dao.restoreOptions(old) } }
            imported.forEach { app.pictures.file(it).delete() }
            original.delete()
        }
    }

    @Test fun horizontalCodeScrollDoesNotOpenMapAndPlainTextRespectsPreference() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val before = runBlocking { vm.app.prefs.values.first() }
        val chat = Chat(assistant = "main", title = "横向阅读")
        val code = "val longLine = " + "1234567890".repeat(35)
        val prose = "在普通正文上向左滑动，打开对话地图"
        fun swipeSetting(enabled: Boolean) {
            vm.app.edit { it.copy(swipeMap = enabled) }
            rule.waitUntil(8000) { vm.options.value.swipeMap == enabled }
            rule.waitForIdle()
        }
        try {
            vm.dao.put(chat)
            vm.dao.put(Message(chat = chat.id, seq = 1, role = BOT,
                body = "```kotlin\n$code\n```\n\n$prose"))
            swipeSetting(true)
            rule.runOnUiThread { vm.open(chat) }
            text(prose).assertIsDisplayed()
            val horizontal = SemanticsProperties.HorizontalScrollAxisRange
            val block = rule.onNode(SemanticsMatcher.keyIsDefined(horizontal) and
                (hasText(code, substring = true) or hasAnyDescendant(hasText(code, substring = true))))
            fun offset() = block.fetchSemanticsNode().config[horizontal].value()
            assertEquals(0f, offset(), 0.1f)
            block.performTouchInput { swipeLeft() }
            rule.waitUntil(5000) { offset() > 0f }
            rule.onNodeWithText("搜索当前对话").assertDoesNotExist()
            swipeSetting(false)
            text(prose).performTouchInput { swipeLeft() }
            rule.onNodeWithText("搜索当前对话").assertDoesNotExist()
            swipeSetting(true)
            // Separate the two gestures on selectable text from a double tap.
            text(prose).performTouchInput { advanceEventTime(800); swipeLeft() }
            text("搜索当前对话").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.app.edit { before }
            rule.waitUntil(8000) { vm.options.value == before }
            vm.dao.removeChat(chat.id)
        }
    }

    @Test fun readingPreferencesAndGestureReachTheMap() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val dao = vm.dao
        val before = runBlocking { vm.app.prefs.values.first() }
        val chat = Chat(assistant = "main", title = "阅读测试")
        dao.put(chat)
        for (i in 1..14) {
            dao.put(Message(chat = chat.id, seq = i * 2L, role = USER, body = "问题$i"))
            dao.put(Message(chat = chat.id, seq = i * 2L + 1, role = BOT, body = "第$i 段\n\n第二部分$i",
                source = "本机模型", thought = "过程$i"))
        }
        try {
            rule.runOnUiThread { vm.page = Page.APPEARANCE }
            text("仅模型").performScrollTo().assertIsDisplayed().performClick()
            rule.waitUntil(8000) { vm.options.value.identity == "model" }
            text("左侧").performScrollTo().assertIsDisplayed().performClick()
            rule.waitUntil(8000) { vm.options.value.navigation == "left" && vm.options.value.identity == "model" }
            vm.app.edit { it.copy(swipeMap = true, splitParagraphs = true, stepCards = true, foldThought = false,
                highlightQuotes = true, glassInput = true, fontFace = "serif", modelIcon = true) }
            rule.waitUntil(8000) { vm.options.value.swipeMap == true }
            rule.activityRule.scenario.recreate()
            rule.runOnUiThread { vm.open(chat) }
            text("第二部分14")
            text("过程14")
            rule.onNodeWithContentDescription("上一条提问").performClick()
            rule.waitUntil(8000) { vm.focus != null }
            val index = dao.message(vm.focus!!)!!.seq / 2
            text("问题$index").assertIsDisplayed()
            rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("问题$index"))).performTouchInput { swipeLeft() }
            text("搜索当前对话")
            assertEquals("left", runBlocking { dao.options().first()!!.navigation })
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.app.edit { before }
            rule.waitUntil(8000) { vm.options.value == before }
            dao.removeChat(chat.id)
        }
    }
}
