package io.nyxchat.android

import android.os.Bundle
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class StartupTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun workspace() = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }

    private fun fixture(check: (Workspace, Chat, Message) -> Unit) {
        val vm = workspace()
        rule.waitUntil(10000) { vm.engine.ready.value }
        val owner = Assistant(name = "任务恢复")
        val chat = Chat(assistant = owner.id, draft = "原任务草稿")
        val anchor = Message(chat = chat.id, seq = 1, role = USER, body = "定位消息")
        try {
            vm.dao.put(owner)
            vm.dao.put(chat)
            vm.dao.put(anchor)
            rule.waitUntil(10000) { owner in vm.assistants.value }
            rule.runOnUiThread { vm.open(chat, anchor.id, end = true) }
            rule.waitUntil(10000) { rule.onAllNodes(hasSetTextAction() and hasText(chat.draft)).fetchSemanticsNodes().isNotEmpty() }
            check(vm, chat, anchor)
        } finally {
            val current = workspace()
            rule.runOnUiThread { current.newChat("main") }
            vm.dao.removeChat(chat.id)
            vm.dao.removeAssistant(owner.id)
        }
    }

    // Recreate the Activity with Android's saved state, discarding its retained ViewModels.
    private fun rebuild(): Workspace {
        val previous = workspace()
        rule.runOnUiThread { rule.activity.viewModelStore.clear() }
        rule.activityRule.scenario.recreate()
        val current = workspace()
        assertNotSame(previous, current)
        rule.waitUntil(10000) { !current.restoring }
        return current
    }

    @Test fun retainedWorkspaceKeepsSettingsAndReturnsToChat() = fixture { vm, chat, _ ->
        rule.runOnUiThread { vm.page = Page.SETTINGS }
        rule.activityRule.scenario.recreate()
        assertSame(vm, workspace())
        assertEquals(Page.SETTINGS, vm.page)
        rule.runOnUiThread { vm.navigateBack() }
        assertEquals(chat.id, vm.initial.id)
        assertEquals(0, vm.approvalRoute)
    }

    @Test fun restoredRouteReadsLatestRowAndValidatesAnchor() = fixture { vm, chat, anchor ->
        val saved = Bundle()
        rule.runOnUiThread { vm.saveRoute(saved) }
        assertEquals(setOf("nyx.chat", "nyx.owner", "nyx.anchor", "nyx.end"), saved.keySet())
        val updated = chat.copy(draft = "数据库中的新草稿", revision = 4)
        vm.dao.put(updated)
        val current = rebuild()
        assertEquals(updated, current.initial)
        assertEquals(anchor.id, current.focus)
        assertTrue(current.focusEnd)
        assertEquals(0, current.approvalRoute)
        rule.waitUntil(10000) { rule.onAllNodes(hasSetTextAction() and hasText(updated.draft)).fetchSemanticsNodes().isNotEmpty() }
        vm.dao.remove(anchor.id)
        val next = rebuild()
        assertEquals(updated, next.initial)
        assertNull(next.focus)
        assertFalse(next.focusEnd)
    }

    @Test fun missingChatAndOwnerFallBackWithoutRecreatingDeletedRows() = fixture { vm, chat, _ ->
        vm.dao.removeChat(chat.id)
        val current = rebuild()
        assertNotEquals(chat.id, current.initial.id)
        assertEquals(chat.assistant, current.initial.assistant)
        assertEquals("", current.initial.draft)
        assertNull(current.focus)
        vm.dao.removeAssistant(chat.assistant)
        val next = rebuild()
        assertEquals("main", next.initial.assistant)
        assertNull(vm.dao.chat(chat.id))
        assertNull(vm.dao.chat(current.initial.id))
    }

    @Test fun notificationRevealsChatWhenHistoryWasOpen() = fixture { vm, chat, _ ->
        rule.runOnUiThread { vm.newChat("main") }
        rule.waitUntil(10000) { rule.onAllNodesWithContentDescription("打开菜单").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("打开菜单").performClick()
        val search = rule.onNodeWithTag("profile")
        rule.waitUntil(8000) { search.isDisplayed() }
        rule.onNodeWithContentDescription("切换助手").performClick()
        val picker = rule.onNodeWithTag("assistant-switcher")
        rule.waitUntil(8000) { picker.isDisplayed() }
        vm.app.openIntent(chat.id).send()
        rule.waitUntil(10000) { vm.initial.id == chat.id && vm.approvalRoute == 1 }
        rule.waitForIdle()
        picker.assertDoesNotExist()
        search.assertIsNotDisplayed()
        rule.waitUntil(8000) { rule.onNode(hasSetTextAction() and hasText(chat.draft)).isDisplayed() }
        rule.onNodeWithContentDescription("打开菜单").performClick()
        rule.waitUntil(8000) { search.isDisplayed() }
    }

    @Test fun manualSelectionWinsEvenAfterLookupWasQueued() = fixture { vm, chat, _ ->
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val drained = CountDownLatch(1)
        vm.engine.run {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val selected = try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            rule.runOnUiThread { vm.openId(chat.id) }
            // A second main-thread event runs after resolve has dispatched its Room read.
            rule.runOnUiThread {
                vm.newChat("main")
                vm.engine.run { drained.countDown() }
                vm.initial.id
            }
        } finally {
            release.countDown()
        }
        assertTrue(drained.await(5, TimeUnit.SECONDS))
        rule.waitForIdle()
        assertEquals(selected, vm.initial.id)
        assertEquals(0, vm.approvalRoute)
    }

    @Test fun newerNotificationAndManualNavigationWinPendingLookups() = fixture { vm, chat, _ ->
        val other = Chat(assistant = "main", draft = "通知草稿")
        try {
            vm.dao.put(other)
            rule.runOnUiThread {
                vm.openId(chat.id)
                vm.openId(other.id)
            }
            rule.waitUntil(10000) { vm.initial.id == other.id }
            assertEquals(1, vm.approvalRoute)
            rule.runOnUiThread {
                vm.openId(chat.id)
                vm.newChat("main")
            }
            rule.waitUntil(10000) { rule.onAllNodes(hasSetTextAction() and hasText("")).fetchSemanticsNodes().isNotEmpty() }
            assertNotEquals(chat.id, vm.initial.id)
            assertEquals(1, vm.approvalRoute)
        } finally {
            vm.dao.removeChat(other.id)
        }
    }
}
