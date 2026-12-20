package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class MemoryScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    private fun tap(label: String) {
        text(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test fun privateMemoryRetryAndGlobalSwitch() {
        val app = rule.activity.application as NyxApp
        val dao = app.engine.dao
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        LocalModel().use { server ->
            val provider = Provider(name = "local-memory", base = server.base)
            val model = Model(provider = provider.id, remote = "sample")
            val owner = Assistant(name = "记忆测试", model = model.id)
            dao.put(provider)
            dao.put(model)
            dao.put(owner)
            rule.waitUntil(10000) { vm.assistants.value.any { it.id == owner.id } }
            rule.runOnUiThread { vm.memories(owner.id) }
            tap("私有")
            text("记忆整理 · 待处理 0 轮")
            val chat = Chat(assistant = owner.id, title = "口味")
            dao.put(chat)
            dao.put(Message(chat = chat.id, role = USER, seq = 1, body = "黑咖啡"))
            dao.put(Message(chat = chat.id, role = BOT, seq = 2, body = "好", pendingLibrary = owner.id))
            text("记忆整理 · 待处理 1 轮")
            server.memoryResult = "bad"
            tap("立即整理")
            text("重试整理")
            server.memoryResult = """[{"title":"口味","summary":"黑咖啡"}]"""
            tap("重试整理")
            text("记忆整理 · 待处理 0 轮")
            assertEquals("口味", dao.library(owner.id).single().title)
            tap("全局")
            tap("使用全局")
            rule.waitUntil(12000) { vm.assistants.value.first { it.id == owner.id }.libraryId() == GLOBAL_LIBRARY }
            text("全局").assertIsSelected()
            assertEquals(GLOBAL_LIBRARY, dao.assistant(owner.id)?.libraryId())
            assertTrue(dao.library(GLOBAL_LIBRARY).none { it.title == "口味" })
            assertEquals(2, server.requests.size)
        }
    }
}
