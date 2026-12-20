package io.nyxchat.android

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*

/** Only run on a dedicated headless test emulator. Writes synthetic code to its clipboard. */
class TrialTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val node = rule.onNode(matcher)
        rule.waitUntil(12000) { node.isDisplayed() }
        return node
    }

    @Test fun switchTwiceSendWithoutHistoryAndCopyTwoSeparateBlocks() {
        Assume.assumeTrue(Build.HARDWARE.startsWith("ranchu") &&
            InstrumentationRegistry.getArguments().getString("nyxClipboard") == "true")
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val dao = vm.dao
        val nonce = uid().take(6)
        LocalModel().use { server ->
            val provider = Provider(name = "本机$nonce", base = server.base)
            val model = Model(provider = provider.id, remote = "test-vision", vision = true)
            val a = Assistant(name = "写作$nonce", prompt = "writer-$nonce", model = model.id)
            val b = Assistant(name = "编程$nonce", prompt = "coder-$nonce", model = model.id)
            val previous = listOf(a, b).map { Chat(assistant = it.id, title = it.name, model = model.id) }
            val bitmap = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
            val image = try { vm.app.pictures.save(bitmap) } finally { bitmap.recycle() }
            val old = previous.mapIndexed { index, chat ->
                Message(chat = chat.id, seq = 1, role = USER, body = "private-$nonce-$index", pictures = image)
            }
            val created = mutableListOf<Chat>()
            val first = "\tval a = 7  \r\n\r\nprintln(a)\r\n"
            val second = "if True:\n    print('two')\n"
            val markdown = "# 示例\n- 第一段\n~~~kotlin\n$first~~~\n- 第二段\n~~~python\n$second~~~\n"
            try {
                vm.app.db.runInTransaction {
                    dao.put(provider)
                    dao.put(model)
                    dao.put(a)
                    dao.put(b)
                    previous.forEach { dao.put(it) }
                    old.forEach { dao.put(it) }
                }
                rule.waitUntil(12000) { b in vm.assistants.value && model in vm.models.value }
                rule.runOnUiThread { vm.open(previous.first()) }
                visible(hasText(old.first().body))
                for (owner in listOf(b, a)) {
                    visible(hasContentDescription("打开菜单")).performClick()
                    visible(hasContentDescription("切换助手")).performClick()
                    val picker = hasTestTag("assistant-switcher")
                    val item = hasText(owner.name) and hasText(owner.prompt) and hasClickAction()
                    visible(picker).performScrollToNode(item)
                    rule.onNode(hasAnyAncestor(picker) and item).performScrollTo().performClick()
                    rule.waitUntil(12000) {
                        vm.initial.assistant == owner.id && rule.onAllNodes(picker).fetchSemanticsNodes().isEmpty()
                    }
                    val fresh = vm.initial
                    assertTrue((previous + created).none { it.id == fresh.id })
                    created.add(fresh)
                    assertTrue(dao.history(fresh.id).isEmpty())
                    assertTrue(fresh.draft.isEmpty() && fresh.pictures.isEmpty())
                    val prompt = "new-$nonce-" + created.size
                    server.replyText = if (owner == a) markdown else "ok"
                    vm.engine.send(fresh, Options(global = model.id, auto = false), prompt)
                    rule.waitUntil(15000) {
                        dao.history(fresh.id).lastOrNull()?.status == COMPLETE &&
                            dao.history(fresh.id).size == 2 && fresh.id !in vm.engine.active.value
                    }
                    val request = server.requests.single { prompt in it }
                    assertTrue(owner.prompt in request)
                    assertFalse((if (owner == a) b else a).prompt in request)
                    assertFalse("private-$nonce" in request || "image_url" in request)
                    if (owner == a) assertFalse("new-$nonce-1" in request)
                }
                val buttons = rule.onAllNodesWithContentDescription("复制代码")
                rule.waitUntil(12000) { buttons.fetchSemanticsNodes().size == 2 }
                for ((index, code) in listOf(first, second).withIndex()) {
                    buttons[index].performScrollTo().assertIsDisplayed().performClick()
                    rule.runOnUiThread { assertCopiedText(code) }
                }
                for (msg in old) {
                    val original = checkNotNull(dao.chat(msg.chat))
                    rule.runOnUiThread { vm.open(original) }
                    visible(hasText(msg.body))
                    assertEquals(listOf(msg), dao.history(msg.chat))
                }
                assertTrue(vm.app.pictures.file(image).isFile)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                vm.app.db.runInTransaction {
                    (previous + created).forEach { dao.removeChat(it.id) }
                    dao.removeAssistant(a.id)
                    dao.removeAssistant(b.id)
                    dao.removeModel(model.id)
                    dao.removeProvider(provider.id)
                }
                vm.app.pictures.file(image).delete()
            }
        }
    }
}
