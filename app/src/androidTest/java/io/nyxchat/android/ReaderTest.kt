package io.nyxchat.android

import android.graphics.BitmapFactory
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.ui.test.*
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun page(text: String, mode: ReadMode, check: (WebView, ArrayBlockingQueue<String>) -> Unit) {
        val events = ArrayBlockingQueue<String>(10)
        val view = rule.runOnUiThread {
            val host = rule.activity
            readerView(host, text, mode, false, false) { events.offer(it) }.apply {
                host.addContentView(this, FrameLayout.LayoutParams(700, 850))
            }
        }
        try {
            val event = events.poll(20, TimeUnit.SECONDS).orEmpty()
            assertTrue("Render: $event " + js(view,"document.body.innerText.slice(0,120)"), event.startsWith("nyx-ready-"))
            check(view, events)
        } finally {
            rule.runOnUiThread {
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
            }
        }
    }

    private fun js(view: WebView, expression: String): String {
        val result = ArrayBlockingQueue<String>(1)
        rule.runOnUiThread { view.evaluateJavascript(expression) { result.offer(it ?: "null") } }
        return result.poll(8, TimeUnit.SECONDS) ?: error("no result")
    }

    @Test fun openGraphFromChatAndReturnToSource() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val chat = Chat(assistant = "main", title = "图表测试")
        vm.dao.put(chat)
        vm.dao.put(Message(chat = chat.id, role = BOT, seq = 1, body = "```mermaid\nflowchart LR\nA --> B\n```"))
        try {
            rule.runOnUiThread { vm.open(chat) }
            rule.waitUntil(15000) { rule.onAllNodesWithText("Mermaid 图表").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Mermaid 图表").performScrollTo().performClick()
            rule.waitUntil(20000) { rule.onAllNodes(hasText("导出 PNG") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithContentDescription("返回").performClick()
            rule.waitForIdle()
            rule.onNodeWithContentDescription("代码选项").performScrollTo().performClick()
            rule.onNodeWithText("展开代码").performClick()
            rule.onNodeWithText("A --> B", substring = true).assertExists()
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.engine.deleteChat(chat.id)
        }
    }

    @Test fun mathAndMarkdownAreRenderedOffline() {
        page("# 数学\n\n行内 \$x^2\$ 和 \\(a+b\\)\n\n\$\$\\frac{a}{b}\$\$", ReadMode.PAGE) { view, _ ->
            assertEquals("3", js(view, "document.querySelectorAll('.katex').length"))
            assertEquals("1", js(view, "document.querySelectorAll('h1').length"))
            assertEquals("true", js(view, "document.fonts.check('16px KaTeX_Main')"))
        }
    }

    @Test fun unsafeMarkupAndRemoteRequestsAreBlocked() {
        LocalModel().use { server ->
            val html = """<h2>safe</h2><script>window.injected=1</script>
                <img src="${server.base}/private" onerror="window.injected=1">
                <iframe src="${server.base}/frame"></iframe><a href="${server.base}/exit">go</a>"""
            page(html, ReadMode.HTML) { view, _ ->
                assertEquals("\"safe\"", js(view,"document.querySelector('h2').textContent"))
                assertEquals("0", js(view, "document.querySelectorAll('main script,iframe,[onerror],a[href]').length"))
                assertEquals("true", js(view, "window.injected===undefined && document.querySelector('img').complete"))
                assertTrue(server.requests.isEmpty())
            }
        }
    }

    @Test fun mermaidRendersAndExportsRealPng() {
        page("flowchart LR\nA[输入] --> B[输出]", ReadMode.GRAPH) { view, events ->
            assertEquals("true", js(view,"document.querySelectorAll('main svg .node').length===2"))
            js(view,"nyxExport();true")
            assertEquals("nyx-exported", events.poll(12, TimeUnit.SECONDS))
            val queue = ArrayBlockingQueue<ByteArray>(1)
            rule.runOnUiThread { view.readExport { queue.offer(it ?: byteArrayOf()) } }
            val png = queue.poll(8, TimeUnit.SECONDS)!!
            val image = BitmapFactory.decodeByteArray(png, 0, png.size)!!
            assertTrue(image.width > 100 && image.height > 30)
            assertTrue((0 until image.width step 3).any { x ->
                (0 until image.height step 3).any { y -> image.getPixel(x, y) != android.graphics.Color.WHITE }
            })
            image.recycle()
        }
    }
}
