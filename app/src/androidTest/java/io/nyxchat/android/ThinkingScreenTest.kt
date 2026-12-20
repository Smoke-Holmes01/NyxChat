package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ThinkingScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String) = rule.onNodeWithText(label, substring = true)

    @Test fun mergedChannelsKeepSelectionAndCollapse() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val prefs = vm.app.getSharedPreferences("model_picker", 0)
        val previous = prefs.getStringSet("collapsed", emptySet()).orEmpty()
        val providers = (1..3).map { Provider(id = "nyxai-fixture-$it", name = "NyxAI · 渠道 $it") }
        val models = providers.mapIndexed { i, p ->
            Model(provider = p.id, remote = listOf("gpt-4.1", "gemini-3.1-flash-image", "grok-4.7")[i], kind = ModelKind.CHAT)
        }
        val chat = Chat(assistant = "main")
        fun open() {
            rule.waitUntil(8000) { rule.onAllNodesWithText("选择模型").fetchSemanticsNodes().isEmpty() }
            rule.onNodeWithContentDescription("切换模型").performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithText("NyxAI").fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            prefs.edit().putStringSet("collapsed", previous - NYX_PREFIX).apply()
            providers.forEach { vm.dao.put(it) }
            models.forEach { vm.dao.put(it) }
            vm.dao.put(chat)
            rule.waitUntil(10000) { vm.models.value.containsAll(models) }
            rule.runOnUiThread { vm.open(chat) }
            open()
            rule.onNodeWithText("gemini-3.1-flash-image").assertDoesNotExist()
            rule.onNodeWithText("2 个模型").assertExists()
            rule.onNodeWithText("NyxAI").performClick()
            rule.onNodeWithText("gpt-4.1").assertDoesNotExist()
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            open()
            rule.onNodeWithText("2 个 · 已折叠").assertExists()
            rule.onNodeWithText("NyxAI").performClick()
            rule.onNodeWithText("grok-4.7").performScrollTo().performClick()
            rule.waitUntil(8000) { vm.dao.chat(chat.id)?.model == models.last().id }
        } finally {
            prefs.edit().putStringSet("collapsed", previous).apply()
            vm.dao.removeChat(chat.id)
            models.forEach { vm.dao.removeModel(it.id) }
            providers.forEach { vm.dao.removeProvider(it.id) }
        }
    }

    @Test fun choosesBudgetAndRestoresDefaultForOnlyThisChat() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val provider = Provider(name = "Test Gemini").switchTo(Protocol.GEMINI)
        val model = Model(provider = provider.id, remote = "gemini-2.5-flash")
        val chat = Chat(assistant = "main", model = model.id)
        val owner = vm.dao.assistant("main")!!
        try {
            vm.dao.put(provider)
            vm.dao.put(model)
            vm.dao.put(chat)
            rule.waitUntil(10000) { model in vm.models.value && provider in vm.providers.value }
            rule.runOnUiThread { vm.open(chat) }
            fun openThinking() {
                val button = rule.onNodeWithContentDescription("思考强度")
                rule.waitUntil(10000) {
                    vm.initial.id == chat.id && rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() &&
                        button.isDisplayed()
                }
                button.performClick()
            }
            rule.waitUntil(8000) { rule.onAllNodes(hasContentDescription("切换模型") and hasText(model.remote))
                .fetchSemanticsNodes().size == 1 }
            rule.onAllNodesWithText(model.remote).assertCountEquals(1)
            rule.onNodeWithText("Nyx / gemini-2.5-flash (Test Gemini)").assertDoesNotExist()
            openThinking()
            rule.onNodeWithText("中").performClick()
            rule.waitUntil(8000) { vm.dao.chat(chat.id)?.effort == "medium" }
            rule.onNodeWithText("中").assertIsSelected()
            rule.onNodeWithText("保存").assertDoesNotExist()
            rule.onNodeWithText("模型默认").performClick()
            rule.waitUntil(8000) { vm.dao.chat(chat.id)?.effort == "default" }
            assertEquals(owner.effort, vm.dao.assistant("main")!!.effort)
        } finally {
            vm.dao.removeChat(chat.id)
            vm.dao.removeModel(model.id)
            vm.dao.removeProvider(provider.id)
        }
    }
}
