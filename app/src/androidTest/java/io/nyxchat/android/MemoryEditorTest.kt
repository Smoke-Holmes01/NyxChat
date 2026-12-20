package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MemoryEditorTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val dialog get() = hasAnyAncestor(isDialog())
    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.waitUntil(8000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(matcher).onFirst()
    }
    private fun tap(label: String) = find(hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun button(label: String) = find(dialog and hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun input(label: String, value: String) =
        find(dialog and hasSetTextAction() and hasText(label)).performTextReplacement(value)

    @Test fun privateEditorKeepsCategoryAndSearchesHiddenFields() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val dao = vm.dao
        val owner = Assistant(name = "手动记忆", memory = "private")
        dao.put(owner)
        try {
            rule.waitUntil(8000) { owner in vm.assistants.value }
            rule.runOnUiThread { vm.memories(owner.id) }
            val list = find(hasTestTag("memory-list"))
            list.performScrollToIndex(2)
            tap("话题")
            tap("添加记忆")
            find(dialog and hasText("话题")).assertIsSelected()
            input("标题", "  手冲  ")
            input("摘要", "咖啡")
            input("别名，用逗号分隔", "V60, 滤杯")
            input("详情", "浅烘焙")
            button("保存")
            rule.waitUntil(8000) { dao.library(owner.id).size == 1 }
            val saved = dao.library(owner.id).single()
            assertEquals("手冲", saved.title)
            assertEquals("话题", saved.category)
            assertEquals("咖啡", saved.summary)
            fun search(value: String) {
                list.performScrollToIndex(2)
                find(hasText("搜索记忆") and hasSetTextAction()).performTextReplacement(value)
            }
            search("  v60 ")
            find(hasText("手冲"))
            search("浅烘焙")
            find(hasText("手冲"))
            tap("事务")
            find(hasText("暂无匹配的记忆"))
            tap("清除筛选")
            list.performScrollToNode(hasText("查看与编辑"))
            tap("查看与编辑")
            button("人物")
            input("标题", "咖啡师")
            button("保存")
            rule.waitUntil(8000) { dao.library(owner.id).singleOrNull()?.title == "咖啡师" }
            val edited = dao.library(owner.id).single()
            assertEquals(saved.copy(title = "咖啡师", category = "人物", updated = edited.updated), edited)
            list.performScrollToNode(hasText("删除"))
            tap("删除")
            button("取消")
            assertEquals(edited, dao.library(owner.id).single())
            tap("删除")
            button("删除")
            rule.waitUntil(8000) { dao.library(owner.id).isEmpty() }
            find(hasText("还没有记忆"))
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            dao.removePrivate(owner.id)
            dao.removeAssistant(owner.id)
        }
    }
}
