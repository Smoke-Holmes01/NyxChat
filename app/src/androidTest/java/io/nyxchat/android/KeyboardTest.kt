package io.nyxchat.android

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class KeyboardTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun press(code: Int, shift: Boolean = false, repeat: Int = 0) {
        val meta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        rule.runOnUiThread {
            val time = SystemClock.uptimeMillis()
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                rule.activity.dispatchKeyEvent(KeyEvent(time, time, action, code,
                    if (action == KeyEvent.ACTION_DOWN) repeat else 0, meta,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
            }
        }
        rule.waitForIdle()
    }

    @Test fun enterRespectsPreferenceAndShift() = exercise(KeyEvent.KEYCODE_ENTER)
    @Test fun numberPadRespectsPreferenceAndShift() = exercise(KeyEvent.KEYCODE_NUMPAD_ENTER)

    @Test fun rewindIntoEmptyEditorRestoresCursorAndEmptiesList() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val chat = Chat(assistant = "main")
        try {
            repeat(6) { round ->
                val question = Message(chat = chat.id, seq = 1, role = USER, body = "first-$round-原提问")
                vm.app.db.runInTransaction {
                    vm.dao.put(chat.copy(revision = 2L * round))
                    vm.dao.put(question)
                    vm.dao.put(Message(chat = chat.id, seq = 2, role = BOT, body = "回复"))
                }
                if (round == 0) rule.runOnUiThread { vm.open(chat) }
                val field = rule.onNode(hasSetTextAction())
                val edit = rule.onNodeWithContentDescription("编辑")
                rule.waitUntil(8000) {
                    edit.isDisplayed() && rule.onNode(hasText(question.body)).isDisplayed() &&
                        rule.onNode(hasSetTextAction() and hasText("")).isDisplayed()
                }
                field.performClick()
                edit.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                rule.onNodeWithText("确认").performClick()
                rule.waitUntil(8000) {
                    rule.onNode(hasSetTextAction() and hasText(question.body)).isDisplayed() &&
                        vm.dao.history(chat.id).isEmpty()
                }
                field.performTextInput("追加")
                val expected = question.body + "追加"
                field.assertTextEquals(expected)
                rule.waitUntil(8000) { vm.dao.chat(chat.id)?.draft == expected }
            }
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.engine.deleteChat(chat.id)
        }
    }

    private fun exercise(key: Int) {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value && vm.assistants.value.isNotEmpty() }
        val original = vm.options.value.enterSend
        LocalModel().use { server ->
            val provider = Provider(name = "keyboard", base = server.base)
            val model = Model(provider = provider.id, remote = "keys")
            val chat = Chat(assistant = "main", model = model.id)
            vm.dao.put(provider)
            vm.dao.put(model)
            try {
                vm.app.edit { it.copy(enterSend = false) }
                rule.runOnUiThread { vm.open(chat) }
                rule.waitUntil(10000) {
                    vm.options.value.enterSend == false &&
                        rule.onAllNodesWithText("keys", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                rule.typeInComposer("第一行")
                press(key)
                val field = rule.onNode(hasSetTextAction())
                field.assertTextEquals("第一行\n")
                field.performTextInput("第二行")
                vm.app.edit { it.copy(enterSend = true) }
                rule.waitUntil(8000) { vm.options.value.enterSend == true }
                rule.waitForIdle()
                press(key, shift = true)
                field.assertTextEquals("第一行\n第二行\n")
                field.performTextInput("第三行")
                press(key, repeat = 1)
                val expected = "第一行\n第二行\n第三行"
                field.assertTextEquals(expected)
                assertTrue(server.requests.isEmpty())
                press(key)
                rule.waitUntil(10000) { vm.dao.history(chat.id).lastOrNull()?.status == COMPLETE && server.requests.isNotEmpty() }
                assertEquals(expected, vm.dao.history(chat.id).first().body)
                assertTrue(server.requests.single().contains(expected.replace("\n", "\\n")))
                assertEquals("", vm.dao.chat(chat.id)!!.draft)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                vm.app.edit { it.copy(enterSend = original) }
                vm.engine.deleteChat(chat.id)
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(10000) { vm.dao.provider(provider.id) == null && vm.options.value.enterSend == original }
            }
        }
    }
}
