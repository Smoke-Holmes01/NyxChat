package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HistoryScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val list get() = rule.onNodeWithTag("history-list")
    private val drawer = hasAnyAncestor(hasTestTag("history-list"))
    private fun visible(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(matcher).onFirst()
    }
    private fun click(label: String) = visible(hasText(label)).performClick()
    private fun icon(label: String) = visible(hasContentDescription(label)).performClick()
    private fun menu(label: String) {
        icon("历史管理")
        click(label)
    }
    private fun result(label: String) = visible(drawer and hasText(label))

    private val token = uid().take(7)
    private val a = Assistant(name = "历史甲", prompt = "甲组-$token")
    private val b = Assistant(name = "历史乙", prompt = "乙组-$token")
    private val base = System.currentTimeMillis()
    private val first = Chat(assistant = a.id, title = "甲旧", created = base - 2000, updated = base, draft = "私有草稿")
    private val second = Chat(assistant = a.id, title = "甲新", created = base - 1000, updated = base - 1000)
    private val other = Chat(assistant = b.id, title = "乙会话", updated = base - 3000)
    private val tail = "长对话第21条" + "\n很长的末条消息".repeat(55)
    private val anchor = Message(chat = first.id, seq = 1, role = USER, body = "定位$token")
    private fun fixture(extra: Int = 0, test: (Workspace) -> Unit) {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val owners = listOf(a) + List(extra) {
            if (it == 0) Assistant(name = b.name, prompt = "同名助手") else Assistant(name = "临时$it")
        } + b
        try {
            vm.app.db.runInTransaction {
                owners.forEach { vm.dao.put(it) }
                listOf(first, second, other).forEach { vm.dao.put(it) }
                vm.dao.put(anchor)
                for (seq in 2L..21L) vm.dao.put(Message(chat = first.id, seq = seq, role = USER, body = if (seq == 21L) tail else "长对话第${seq}条"))
                vm.dao.put(Message(chat = second.id, seq = 1, role = USER, body = "$token $token"))
                vm.dao.put(Message(chat = other.id, seq = 1, role = USER, body = "跨助手$token"))
            }
            rule.waitUntil(8000) { b in vm.assistants.value }
            rule.runOnUiThread { vm.newChat(a.id) }
            rule.waitForIdle()
            test(vm)
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.app.db.runInTransaction {
                listOf(first, second, other).forEach { vm.dao.removeChat(it.id) }
                owners.forEach { vm.dao.removeAssistant(it.id) }
            }
        }
    }

    @Test fun drawerLongPressCanRenamePinAndDelete() = fixture { vm ->
        fun row(name: String) = visible(hasAnyAncestor(hasTestTag("drawer-list")) and hasText(name))
        icon("打开菜单")
        rule.onAllNodesWithContentDescription("历史管理").assertCountEquals(0)
        row("甲旧").performTouchInput { longClick() }
        click("重命名")
        visible(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("改名后")
        click("保存")
        row("改名后").performTouchInput { longClick() }
        click("置顶对话")
        rule.waitUntil(8000) { vm.dao.chat(first.id)?.pinned == true }
        row("改名后").performTouchInput { longClick() }
        click("删除")
        visible(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        rule.waitUntil(8000) { vm.dao.chat(first.id) == null }
        assertEquals(second, vm.dao.chat(second.id))
        row("甲新").performTouchInput { longClick() }
        click("多选")
        visible(hasText("删除 1")).assertIsDisplayed()
        assertEquals(Page.HISTORY, vm.page)
    }

    @Test fun newChatAndThreeTurnActionPlacement() = fixture { vm ->
        val current = vm.initial
        assertTrue(vm.dao.history(current.id).isEmpty())
        vm.dao.put(current.copy(title = "三轮对话"))
        for (i in 1L..3L) {
            vm.dao.put(Message(chat = current.id, seq = 2 * i - 1, role = USER, body = "Q$i"))
            vm.dao.put(Message(chat = current.id, seq = 2 * i, role = BOT, body = "A$i"))
        }
        try {
            val chat = hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list")
            val messages = visible(chat)
            messages.performScrollToIndex(4)
            icon("编辑")
            visible(hasText("编辑最后一次提问")).assertIsDisplayed()
            click("取消")
            for (i in listOf(0, 2)) {
                messages.performScrollToIndex(i)
                visible(hasContentDescription("↩ 返回")).performClick()
                visible(hasText("返回到发送前")).assertIsDisplayed()
                click("取消")
            }
            messages.performScrollToIndex(4)
            icon("编辑")
            click("确认")
            rule.waitUntil(10000) { vm.dao.chat(current.id)?.draft == "Q3" }
            assertEquals(4, vm.dao.history(current.id).size)
            assertTrue(vm.engine.active.value.isEmpty())
        } finally { vm.dao.removeChat(current.id) }
    }

    @Test fun filteredBatchIsBoundToItsAssistantAndCancellingKeepsDraft() = fixture(16) { vm ->
        fun switch(to: Assistant) {
            icon("返回")
            icon("打开菜单")
            icon("切换助手")
            val picker = hasTestTag("assistant-switcher")
            // An earlier row deliberately shares the name. Select by both visible fields.
            val target = hasText(to.name) and hasText(to.prompt) and hasClickAction()
            visible(picker).performScrollToNode(target)
            visible(hasAnyAncestor(picker) and target).performScrollTo().assertIsDisplayed().performClick()
            rule.waitUntil(10000) { vm.initial.assistant == to.id }
            rule.waitUntil(10000) { rule.onAllNodes(picker).fetchSemanticsNodes().isEmpty() }
            rule.waitForIdle()
            assertEquals("", vm.initial.draft)
            assertTrue(vm.dao.history(vm.initial.id).isEmpty())
        }
        icon("打开菜单")
        click("聊天历史")
        menu("只看当前助手")
        result("甲旧").assertIsDisplayed()
        rule.onAllNodes(drawer and hasText("乙会话")).assertCountEquals(0)
        menu("批量管理")
        click("全选")
        click("删除 2")
        visible(hasText("仅删除当前助手「历史甲」的所选对话。")).assertIsDisplayed()
        click("取消")
        assertEquals(first, vm.dao.chat(first.id))
        switch(b)
        icon("打开菜单")
        click("聊天历史")
        result("乙会话").assertIsDisplayed()
        rule.onAllNodesWithText("删除 2").assertCountEquals(0)
        menu("批量管理")
        visible(hasText("删除 0")).assertIsNotEnabled()
        switch(a)
        icon("打开菜单")
        click("聊天历史")
        result("甲旧").performClick()
        visible(hasText(first.draft)).assertIsDisplayed()
        icon("打开菜单")
        click("聊天历史")
        menu("只看当前助手")
        menu("批量管理")
        result("甲新").performClick()
        visible(hasText("删除 1")).assertIsEnabled()
        click("全选")
        click("删除 2")
        click("删除")
        rule.waitUntil(10000) { vm.dao.chat(first.id) == null && vm.initial.id != first.id }
        assertNull(vm.dao.chat(second.id))
        assertEquals(other, vm.dao.chat(other.id))
        assertEquals("跨助手$token", vm.dao.history(other.id).single().body)
        assertEquals(a.id, vm.initial.assistant)
        assertTrue(vm.initial.draft.isEmpty())
    }

    @Test fun longChatKeepsReadingPositionAndShowsLatestReplyWhenReturningToEnd() = fixture { vm ->
        val latest = Message(chat = first.id, seq = 1201, role = BOT, status = RUNNING, body = "回复开始")
        val background = Message(chat = other.id, seq = 2, role = BOT, status = RUNNING)
        vm.app.db.runInTransaction {
            for (seq in 22L..1200L) vm.dao.put(Message(chat = first.id, seq = seq,
                role = if (seq % 2 == 0L) USER else BOT, body = "长会话第${seq}条"))
            vm.dao.put(latest)
            vm.dao.put(background)
        }
        val chat = hasAnyAncestor(hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list"))
        rule.runOnUiThread { vm.open(first) }
        rule.waitUntil(10000) { rule.onNode(chat and hasText(latest.body)).isDisplayed() }
        val middle = vm.dao.history(first.id)[599]
        rule.runOnUiThread { vm.locate(middle.id) }
        val reading = rule.onNode(chat and hasText(middle.body))
        rule.waitUntil(10000) { reading.isDisplayed() }
        val top = reading.fetchSemanticsNode().boundsInRoot.top
        for (i in 1..8) {
            vm.dao.put(background.copy(body = "后台片段$i"))
            vm.dao.put(latest.copy(body = "前台片段$i"))
        }
        // A visible non-tail update is a barrier for delivery of earlier writes.
        vm.dao.put(middle.copy(body = "定位内容已更新"))
        val changed = rule.onNode(chat and hasText("定位内容已更新"))
        rule.waitUntil(10000) { changed.isDisplayed() }
        assertEquals(top, changed.fetchSemanticsNode().boundsInRoot.top, 1f)
        icon("回到底部")
        rule.waitUntil(10000) { rule.onNode(chat and hasText("前台片段8")).isDisplayed() }
        vm.dao.put(latest.copy(body = "前台已完整回复", status = COMPLETE))
        rule.waitUntil(10000) { rule.onNode(chat and hasText("前台已完整回复")).isDisplayed() }
        rule.onAllNodes(chat and hasText("后台片段", substring = true)).assertCountEquals(0)
    }

    @Test fun oldPageOpensAtMatchScrollsAcrossTailAndSearchesWholeConversation() = fixture { vm ->
        val older = Message(chat = first.id, seq = 40, role = USER, body = "第40条", pasted = "页外附件$token")
        vm.app.db.runInTransaction {
            for (i in 22L..130L) {
                if (i == 40L) vm.dao.put(older)
                else vm.dao.put(Message(chat = first.id, seq = i, role = USER, body = "分页记录$i"))
            }
        }
        val chat = hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list")
        fun shown(label: String) = rule.waitUntil(10000) {
            rule.onNode(hasAnyAncestor(chat) and hasText(label)).isDisplayed()
        }
        rule.runOnUiThread { vm.open(first, older.id) }
        shown(older.body)
        for (seq in listOf(97, 100, 61, 25, 129)) {
            rule.onNode(chat).performScrollToIndex(seq - 1)
            shown("分页记录$seq")
        }
        icon("更多选项")
        click("对话地图")
        visible(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("页外附件$token")
        val before = vm.focusRequest
        val hit = hasText("页外附件$token", substring = true) and hasText("#40 · 我") and
            hasAnyAncestor(isDialog()) and hasClickAction() and !hasSetTextAction()
        visible(hit).assertIsDisplayed().performClick()
        rule.waitUntil(8000) { vm.focusRequest > before && rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        shown(older.body)
        assertEquals(older.id, vm.focus)
        icon("回到底部")
        shown("分页记录130")
    }

    @Test fun jumpToEndReachesActionsBelowVeryTallMessage() = fixture { vm ->
        val tall = Message(chat = first.id, seq = 22, role = USER, body = "长消息\n".repeat(2200) + "末行")
        vm.dao.put(tall)
        rule.runOnUiThread { vm.open(first, anchor.id) }
        val chat = hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list")
        visible(hasAnyAncestor(chat) and hasText(anchor.body)).assertIsDisplayed()
        icon("更多选项")
        click("对话地图")
        click("跳到末尾")
        rule.waitUntil(10000) { vm.focus == tall.id && vm.focusEnd }
        val edit = rule.onNode(hasAnyAncestor(chat) and hasContentDescription("编辑"))
        rule.waitUntil(6000) { edit.isDisplayed() }
        edit.assertIsDisplayed()

        // A visible action row alone doesn't prove that the renderer painted
        // the last lines. Sample only the text area, away from the bubble edges.
        val end = rule.onNode(hasAnyAncestor(chat) and hasText("末行", substring = true))
        rule.waitUntil(6000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        rule.waitForIdle()
        val image = end.assertIsDisplayed().captureToImage()
        val pixels = image.toPixelMap()
        var darkest = 1f
        var lightest = 0f
        for (y in (pixels.height - 100).coerceAtLeast(0) until pixels.height) {
            for (x in 0 until pixels.width) {
                val value = pixels[x, y].luminance()
                darkest = minOf(darkest, value)
                lightest = maxOf(lightest, value)
            }
        }
        assertTrue("Blank last lines ${image.width}x${image.height} ($darkest..$lightest)", lightest - darkest > 0.25f)
        assertEquals(tall.body, vm.dao.message(tall.id)!!.body)
        rule.onAllNodes(hasAnyAncestor(chat) and hasContentDescription("编辑")).assertCountEquals(1)

        // Resizing the composer while reading earlier lines must not steal the scroll.
        val messages = rule.onNode(chat)
        messages.performTouchInput { swipeDown() }
        rule.waitUntil(5000) { !edit.isDisplayed() }
        val height = messages.fetchSemanticsNode().boundsInRoot.height
        rule.typeInComposer("一\n二\n三\n四")
        rule.waitUntil(6000) { messages.fetchSemanticsNode().boundsInRoot.height < height }
        edit.assertIsNotDisplayed()
        icon("回到底部")
        rule.waitUntil(6000) { edit.isDisplayed() }
    }

    @Test fun twoFollowUpsFromGlobalSearchKeepThreeConversationsIsolated() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val dao = vm.dao
        LocalModel().use { server ->
            val provider = Provider(name = "历史续聊", base = server.base)
            val model = Model(provider = provider.id, remote = "shared", vision = true)
            val owners = listOf(a.copy(model = model.id, prompt = "writer-$token"),
                b.copy(model = model.id, prompt = "coder-$token"))
            val chats = listOf(first, second, other).map { it.copy(draft = "", provider = provider.id) }
            val photo = vm.app.pictures.save(android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888))
            val questions = chats.mapIndexed { i, chat ->
                Message(chat = chat.id, seq = 1, role = USER, body = "search$token-$i", pictures = if (i == 1) photo else "")
            }
            try {
                vm.app.db.runInTransaction {
                    dao.put(provider)
                    dao.put(model)
                    owners.forEach { dao.put(it) }
                    chats.forEach { dao.put(it) }
                    questions.forEachIndexed { i, question ->
                        dao.put(question)
                        dao.put(Message(chat = question.chat, seq = 2, role = BOT, body = "reply-$i"))
                    }
                }
                rule.waitUntil(10000) { model in vm.models.value && owners.all { it in vm.assistants.value } }
                for (i in listOf(1, 2, 0)) {
                    val chat = chats[i]
                    icon("打开菜单")
                    click("聊天历史")
                    icon("搜索历史")
                    visible(hasTestTag("history-query")).performTextReplacement("search$token")
                    result(questions[i].body).performClick()
                    rule.waitUntil(8000) { vm.initial.id == chat.id && vm.focus == questions[i].id }
                    assertEquals(chat.assistant, vm.initial.assistant)
                    rule.waitForIdle()
                    repeat(2) { turn ->
                        val prompt = "follow-$i-$turn"
                        val field = visible(hasSetTextAction() and !hasTestTag("history-query"))
                        field.performTextInput(prompt)
                        val count = server.requests.size
                        icon("发送")
                        rule.waitUntil(10000) {
                            server.requests.size > count && chat.id !in vm.engine.active.value &&
                                dao.history(chat.id).size == 4 + 2 * turn
                        }
                        assertEquals(COMPLETE, dao.history(chat.id).last().status)
                        val request = server.requests[count]
                        for (j in chats.indices) {
                            assertEquals(i == j, questions[j].body in request)
                            assertEquals(i == j, "reply-$j" in request)
                            assertEquals(i == j, "follow-$j-0" in request)
                        }
                        assertTrue(prompt in request)
                        assertEquals(i == 1, "data:image/jpeg;base64," in request)
                        owners.forEach { assertEquals(it.id == chat.assistant, it.prompt in request) }
                    }
                }
                assertEquals(6, server.requests.size)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                chats.forEach { vm.engine.deleteChat(it.id) }
                owners.forEach { vm.engine.removeAssistant(it.id) {} }
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(10000) {
                    dao.provider(provider.id) == null && owners.none { dao.assistant(it.id) != null }
                }
                vm.app.pictures.file(photo).delete()
            }
        }
    }

    @Test fun sortSearchLocateAgainAndJumpThroughMap() = fixture { vm ->
        fun above(top: String, bottom: String) {
            rule.waitUntil(8000) {
                val rows = rule.onAllNodes(drawer and (hasText(top) or hasText(bottom))).fetchSemanticsNodes()
                rows.size == 2 && rows.minBy { it.boundsInRoot.top }.id ==
                    rule.onNode(drawer and hasText(top)).fetchSemanticsNode().id
            }
        }
        icon("打开菜单")
        click("聊天历史")
        menu("只看当前助手")
        above("甲旧", "甲新")
        menu("按创建时间排序")
        above("甲新", "甲旧")
        icon("搜索历史")
        rule.onNodeWithTag("history-query").performTextReplacement(token)
        result(anchor.body)
        above("甲旧", "甲新")
        menu("搜索按相关度排序")
        above("甲新", "甲旧")
        menu("显示全部助手")
        result("跨助手$token")
        result(anchor.body).performClick()
        rule.waitUntil(8000) { vm.initial.id == first.id && vm.focus == anchor.id }
        val chat = hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list")
        visible(chat).performScrollToIndex(20)
        rule.waitUntil(10000) { rule.onNode(hasText(tail)).isDisplayed() }
        icon("打开菜单")
        click("聊天历史")
        icon("搜索历史")
        visible(hasTestTag("history-query")).performTextReplacement(token)
        result(anchor.body).performClick()
        val inChat = hasAnyAncestor(chat)
        fun assertLocated(label: String, seq: Long) {
            val node = rule.onNode(inChat and hasText(label))
            // A prefetched item can enter the semantics tree before the scroll has placed it.
            rule.waitUntil(10000) { node.isDisplayed() }
            node.assertIsDisplayed()
            assertEquals(seq, vm.dao.message(vm.focus!!)!!.seq)
        }
        assertLocated(anchor.body, 1)
        icon("更多选项")
        click("对话地图")
        click("跳到末尾")
        assertLocated(tail, 21)
        val edit = rule.onNode(inChat and hasContentDescription("编辑"))
        try {
            rule.waitUntil(6000) { edit.isDisplayed() }
        } finally {
            android.util.Log.i("NyxMapTest", "end=${vm.focusEnd} list=${rule.onNode(chat).fetchSemanticsNode().boundsInRoot} edit=${edit.fetchSemanticsNode().positionInRoot} body=${rule.onNode(hasText(tail)).fetchSemanticsNode().positionInRoot}")
        }
        icon("更多选项")
        click("对话地图")
        visible(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("第11条")
        visible(hasText("长对话第11条") and hasAnyAncestor(isDialog())).performClick()
        assertLocated("长对话第11条", 11)
        icon("更多选项")
        click("重命名")
        visible(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("更新后的标题")
        click("保存")
        rule.waitUntil(8000) { vm.dao.chat(first.id)?.customTitle == "更新后的标题" }
    }
}
