package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppearanceScreenTest : LocalToolFixture() {
    private fun press(label: String) = find(hasText(label) and hasClickAction())
        .performSemanticsAction(SemanticsActions.OnClick)
    private fun toggle(label: String) = find(hasContentDescription(label) and isToggleable())
        .performSemanticsAction(SemanticsActions.OnClick)
    private fun update(check: (Options) -> Boolean) = rule.waitUntil(8000) { check(vm.options.value) }
    private fun preferences(test: () -> Unit) {
        val before = runBlocking { vm.app.prefs.values.first() }
        try {
            vm.app.edit { Options() }
            update { it == Options() }
            test()
        } finally {
            rule.runOnUiThread { vm.open(chat) }
            vm.app.edit { before }
            update { it == before }
        }
    }

    @Test fun wallpaperPreviewIsSavedPerAssistant() {
        val name = vm.app.pictures.save(android.graphics.Bitmap.createBitmap(500, 800, android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.MAGENTA) })
        val other = dao.assistant("main")
        dao.put(owner.copy(wallpaper = name, opacity = 60))
        rule.runOnUiThread { vm.openAppearance() }
        press("预览与调整")
        press("完整显示")
        press("保存")
        rule.waitUntil(6000) { dao.assistant(owner.id)?.wallpaperFit == true }
        press("预览与调整")
        press("铺满")
        press("取消")
        assertTrue(dao.assistant(owner.id)?.wallpaperFit == true)
        assertEquals(other, dao.assistant("main"))
        rule.runOnUiThread { vm.open(chat) }
        find(hasContentDescription("思考强度")).assertIsDisplayed()
        rule.waitForIdle()
    }

    @Test fun themeProfileTypographyAndAssistantBackground() = preferences {
        rule.runOnUiThread { vm.page = Page.SETTINGS }
        for ((label, index) in listOf("深色" to 2, "浅色" to 1, "跟随系统" to 0)) {
            press("颜色模式")
            find(hasText(label)).assertIsDisplayed().performClick()
            update { it.theme == index }
        }
        val main = dao.assistant("main")!!
        rule.runOnUiThread { vm.open(chat) }
        find(hasContentDescription("打开菜单")).performClick()
        find(hasTestTag("profile")).performClick()
        find(hasSetTextAction() and hasText("昵称")).performTextReplacement("  测试昵称  ")
        find(hasSetTextAction() and hasText("头像文字或表情")).performTextReplacement("星")
        press("保存")
        update { it.nickname == "测试昵称" }
        find(hasContentDescription("设置")).performClick()
        press("外观与阅读")
        toggle("显示我的头像和昵称")
        press("115%")
        press("等宽")
        press("动态渐变")
        update { it.nickname == "测试昵称" && it.avatar == "星" && it.showUser == true &&
            it.fontScale == 115 && it.fontFace == "mono" }
        rule.waitUntil(8000) { dao.assistant(owner.id)?.animated == true }
        val slider = find(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(30f, 0f..100f, 19)))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(45f) }
        rule.waitUntil(8000) { dao.assistant(owner.id)?.opacity == 45 }
        assertEquals(main, dao.assistant("main"))
        press("清除背景")
        rule.waitUntil(8000) { dao.assistant(owner.id)?.animated == false }
        dao.put(Message(chat = chat.id, seq = 1, role = USER, body = "身份显示"))
        rule.runOnUiThread { vm.open(chat) }
        find(hasText("身份显示"))
        find(hasText("测试昵称"))
        find(hasText("星"))
    }

    @Test fun messageIdentityTimeTokensThoughtAndBubbles() = preferences {
        val moment = 1710889123456L
        val formatted = android.text.format.DateFormat.format("MM-dd HH:mm", moment).toString()
        dao.put(Message(chat = chat.id, seq = 1, role = BOT, body = "第一段\n\n第二段",
            source = "模型样本", tokens = 137, thought = "内部过程样本", sentAt = moment))
        rule.runOnUiThread { vm.openAppearance() }
        press("仅模型")
        toggle("模型图标")
        update { it.modelIcon == false }
        for (label in listOf("模型图标","消息时间","回答 Token 数","按空行拆分气泡","突出引号内文字",
            "思考与工具使用卡片","玻璃输入框")) toggle(label)
        find(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(100f, 0f..100f, 19)))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(75f) }
        update { it.identity == "model" && it.modelIcon == true && it.showTime == true && it.showTokens == true &&
            it.splitParagraphs == true && it.highlightQuotes == true && it.stepCards == true &&
            it.glassInput == false && it.bubbleOpacity == 75 }
        rule.runOnUiThread { vm.open(chat) }
        find(hasText("模型样本"))
        find(hasContentDescription("模型图标"))
        find(hasText("第一段"))
        find(hasText("第二段"))
        find(hasText("$formatted · 137 Token"))
        find(hasText("思考过程 · 展开"))
        rule.onNodeWithText("内部过程样本").assertDoesNotExist()
        press("思考过程 · 展开")
        find(hasText("内部过程样本"))
        rule.runOnUiThread { vm.openAppearance() }
        press("仅助手")
        for (label in listOf("消息时间","回答 Token 数","完成后收起思考","显示气泡","玻璃输入框")) toggle(label)
        update { it.identity == "assistant" && it.showTime == false && it.showTokens == false &&
            it.bubbles == false && it.foldThought == false && it.glassInput == true }
        rule.runOnUiThread { vm.open(chat) }
        find(hasText(owner.name))
        find(hasText("内部过程样本"))
        rule.onNodeWithText("模型样本").assertDoesNotExist()
        rule.onNodeWithContentDescription("模型图标").assertDoesNotExist()
        rule.onNodeWithText("$formatted · 137 Token").assertDoesNotExist()
    }

    @Test fun contextAndMessageCountersCanBeHiddenIndependently() = preferences {
        dao.put(Message(chat = chat.id, seq = 1, role = USER, body = "计数测试"))
        find(hasText("计数测试"))
        find(hasContentDescription("扩展功能")).performClick()
        find(hasText("1 条消息"))
        find(hasText("上下文未知"))
        vm.app.edit { it.copy(showWindow = false) }
        update { it.showWindow == false }
        rule.waitUntil(5000) { rule.onAllNodesWithText("上下文未知").fetchSemanticsNodes().isEmpty() }
        find(hasText("1 条消息"))
        vm.app.edit { it.copy(showCount = false, showWindow = true) }
        update { it.showCount == false && it.showWindow == true }
        find(hasText("上下文未知"))
        rule.onNodeWithText("1 条消息").assertDoesNotExist()
    }
}
