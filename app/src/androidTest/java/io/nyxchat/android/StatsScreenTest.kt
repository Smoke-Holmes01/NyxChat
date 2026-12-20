package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class StatsScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun shown(label: String, part: Boolean = false): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label, substring = part).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodesWithText(label, substring = part).onFirst()
    }

    @Test fun datesAndModelCacheDetails() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val today = LocalDate.now()
        val source = "统计测试-" + uid().take(5)
        val first = Usage(uid(), "", source, "chat", 200000, input = 180000, output = 20000, cached = 72000)
        val second = first.copy(request = uid(), purpose = "tool",
            time = today.minusDays(8).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli())
        try {
            vm.dao.record(first)
            vm.dao.record(second)
            rule.runOnUiThread { vm.page = Page.SETTINGS }
            shown("使用统计").performScrollTo().performClick()
            shown("30 天").assertIsSelected()
            val list = rule.onNodeWithTag("usage-report")
            shown("条用量记录", true)
            list.performScrollToNode(hasText("前一天"))
            shown("前一天").performScrollTo().performClick()
            shown("${today.minusDays(1)} · 完成", true).assertIsDisplayed()
            shown("今天").performScrollTo().assertIsDisplayed().performClick()
            shown("$today · 完成", true).assertIsDisplayed()
            list.performScrollToNode(hasText("$source · 2 次"))
            shown("$source · 2 次").assertIsDisplayed()
            val expected = "%,d".format(144000)
            val details = hasText("复用 $expected Token", substring = true) and hasAnySibling(hasText("$source · 2 次"))
            list.performScrollToNode(details)
            rule.onNode(details).assertIsDisplayed()
            list.performScrollToIndex(0)
            shown("7 天").performClick()
            shown("7 天").assertIsSelected()
            rule.waitForIdle()
            list.performScrollToNode(hasText("$source · 1 次"))
            shown("$source · 1 次").assertIsDisplayed()
            for (tab in listOf("按用途", "按日", "按月", "按模型")) {
                list.performScrollToIndex(3)
                shown(tab).performScrollTo().performClick()
                shown(tab).assertIsSelected()
            }
        } finally {
            vm.app.db.openHelper.writableDatabase.execSQL("DELETE FROM Usage WHERE request IN (?,?)",
                arrayOf(first.request, second.request))
        }
    }
}
