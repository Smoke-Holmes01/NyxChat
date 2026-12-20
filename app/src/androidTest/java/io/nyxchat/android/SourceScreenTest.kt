package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class SourceScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun onlyNumericInRangeReferencesOutsideCodeAreInteractive() {
        val body = "引用 **[2]** 和 [1]，`[1]` 不算。[3] [0] [2](foo) ![1] \\[1]"
        val marked = rich(body, 2, Color.Blue) {}.markQuotes(true)
        val links = marked.getLinkAnnotations(0, marked.length)
        assertEquals(listOf("[2]", "[1]"), links.map { marked.text.substring(it.start, it.end) })
        val plain = rich("[1]", 0, Color.Blue) {}
        assertTrue(plain.getLinkAnnotations(0, plain.length).isEmpty())
    }

    @Test fun tapCitationShowsOnlyItsStoredSourceAndRequiresExplicitBrowserAction() = verifyCitation("")

    @Test fun citationOnLastSliceStillOpensTheRightSource() = verifyCitation("正文\n".repeat(96 * 22))

    private fun verifyCitation(prefix: String) {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(8000) { vm.engine.ready.value }
        val chat = Chat(assistant = "main")
        val first = Reference("第一项", "https://first.example.org/", "摘录\n".repeat(12))
        val second = Reference("第二项", "https://news.example.org/article?item=2#page", "实际引用")
        val body = "答案见 [2]。"
        vm.dao.put(chat)
        vm.dao.put(Message(chat = chat.id, seq = 1, role = BOT, body = prefix + body,
            sources = Json.encodeToString(listOf(first, second))))
        val opened = CopyOnWriteArrayList<Intent>()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                opened.add(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        fun find(label: String): SemanticsNodeInteraction {
            rule.waitUntil(8000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            return rule.onNodeWithText(label)
        }
        instrument.addMonitor(monitor)
        try {
            rule.runOnUiThread { vm.open(chat) }
            val answer = find(body)
            val layouts = mutableListOf<TextLayoutResult>()
            answer.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val pos = layouts.single().getBoundingBox(body.indexOf('2')).center
            answer.performTouchInput { click(pos) }
            find("来源 2").assertIsDisplayed()
            find("[2] 第二项")
            rule.onNodeWithText("[1] 第一项").assertDoesNotExist()
            find(second.url)
            assertTrue(opened.isEmpty())
            find("打开原文 ↗").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(8000) { opened.size == 1 }
            assertTrue(opened.single().hasCategory(Intent.CATEGORY_BROWSABLE))
            assertEquals(second.url, opened.single().dataString)
            find("关闭").performClick()
            find("查看来源 · 2").performClick()
            find("[1] 第一项")
            find("展开摘要和网址").performSemanticsAction(SemanticsActions.OnClick)
            find(first.url)
            find("[2] 第二项")
            find("关闭").performClick()
            assertEquals(1, opened.size)
        } finally {
            instrument.removeMonitor(monitor)
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            vm.dao.removeChat(chat.id)
        }
    }
}
