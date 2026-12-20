package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhoneScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(8000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun disclosureSelectAndSwitchRevokes() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val original = runBlocking { vm.app.prefs.values.first().background }
        val target = vm.app.packageName + ".test"
        assertTrue(vm.app.phoneApps().any { it.pkg == target })
        val phone = vm.engine.phone
        val fake = object : PhoneGateway {
            override suspend fun confirm(permit: PhonePermit, command: PhoneCommand, model: String,
                current: () -> Boolean): PhoneResult = error("sheet never triggers an operation")
        }
        rule.runOnUiThread { vm.openTools("main") }
        text("了解并开启无障碍服务").performScrollTo().performClick()
        text("设备协助权限").assertIsDisplayed()
        text("取消").performClick()
        rule.waitUntil(8000) { rule.onAllNodesWithText("设备协助权限").fetchSemanticsNodes().isEmpty() }
        try {
            phone.connect(fake)
            vm.app.edit { it.copy(background = true) }
            rule.waitUntil(8000) { vm.options.value.background }
            val toggle = rule.onNode(isToggleable() and hasText("点击控件"))
            fun select() {
                text("选择协助应用").performScrollTo().assertIsEnabled().assertIsDisplayed().performClick()
                text("仅列出可启动的非系统应用。应用列表只在本机展示。").assertIsDisplayed()
                rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(target)
                val choice = hasText(target) and !hasSetTextAction() and hasClickAction() and hasAnyAncestor(isDialog())
                rule.waitUntil(8000) { rule.onAllNodes(choice).fetchSemanticsNodes().size == 1 }
                rule.onNode(choice).performScrollTo().performClick()
                text("选择本次操作").assertIsDisplayed()
                toggle.performScrollTo().assertIsOff().performClick()
                rule.onNode(isToggleable() and hasText("读取界面文字")).assertIsOn()
            }
            select()
            rule.runOnUiThread {
                phone.disconnect(fake)
                phone.connect(fake)
            }
            rule.waitUntil(8000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            assertNull(phone.permit.value)
            select()
            phone.disconnect(fake)
            text("了解并开启无障碍服务").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("仅授权下一条消息").assertDoesNotExist()
            assertNull(phone.permit.value)
            phone.connect(fake)
            select()
            text("仅授权下一条消息").performClick()
            text("停止协助").assertIsDisplayed()
            val selected = phone.permit.value!!
            assertEquals("io.nyxchat.android.test", selected.app.pkg)
            assertEquals(setOf(PhoneTool.READ, PhoneTool.TAP), selected.tools)
            rule.runOnUiThread { vm.newChat("main") }
            assertNull(phone.permit.value)
        } finally {
            phone.disconnect(fake)
            vm.app.edit { it.copy(background = original) }
            rule.waitUntil(8000) { vm.options.value.background == original }
        }
    }
}
