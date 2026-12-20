package io.nyxchat.android

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

/** Disposable API 35 emulator only. The runner configures the overlay app-op. */
class OverlayTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as NyxApp
    private val engine = app.engine
    private val dao = engine.dao
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val options = Options(background = true, auto = false)

    private fun await(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 7000
        while (!check()) {
            if (System.currentTimeMillis() > end) fail("Task display timeout")
            Thread.sleep(40)
        }
    }

    private fun view(text: String, click: Boolean = false, fill: String? = null): Boolean {
        var found = false
        instrumentation.runOnMainSync {
            fun locate(v: View): TextView? {
                if (v is TextView) {
                    val matches = when {
                        fill != null -> (v is EditText)
                        !click -> (text in v.text)
                        !v.isClickable -> false
                        text == "切换" -> v.text.startsWith(text)
                        text in listOf("NyxChat", "2 字", "回复完成") -> text in v.text
                        else -> text == v.text.toString()
                    }
                    if (matches) return v
                }
                if (v is ViewGroup) for (i in 0 until v.childCount) locate(v.getChildAt(i))?.let { return it }
                return null
            }
            val root = WindowInspector.getGlobalWindowViews().firstOrNull {
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }
            val item = root?.let(::locate)
            if (item != null) {
                found = true
                if (click) item.performClick()
                if (fill != null) item.text = fill
            }
        }
        return found
    }

    private fun fixture(block: (ActivityScenario<MainActivity>, Model, LocalModel) -> Unit) {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= 29 && Build.MODEL.contains("sdk_gphone") && Settings.canDrawOverlays(app))
        val original = runBlocking { app.prefs.values.first() }
        val overlay = app.taskSettings.overlay.value
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                runBlocking { app.prefs.save(options) }
                app.taskSettings.overlay(true)
                LocalModel().use { server ->
                    val p = Provider(name = "display", base = server.base)
                    val model = Model(provider = p.id, remote = "local")
                    dao.put(p)
                    dao.put(model)
                    try { block(scenario, model, server) }
                    finally { scenario.moveToState(Lifecycle.State.RESUMED) }
                    await { !view("NyxChat") }
                }
            }
        } finally {
            engine.stopAll()
            app.taskSettings.overlay(overlay)
            runBlocking { app.prefs.save(original) }
            await { engine.active.value.isEmpty() }
        }
    }

    @Test fun progressAndFollowUpPreserveDraftAcrossCompletion() = fixture { scenario, model, server ->
        val chat = Chat(assistant = "main", model = model.id)
        val id = chat.id
        engine.send(chat, options, "hold")
        await { engine.progress.value[id]?.characters == 2 }
        engine.saveDraft(dao.chat(id)!!, text = "unsent-draft")
        await { manager.activeNotifications.any { it.tag == id &&
            it.notification.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) &&
            "2 字" in it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() } }
        assertFalse(view("NyxChat"))
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("2 字", true) }
        assertTrue(view("追问", true))
        assertTrue(view("", fill = "follow-up"))
        assertTrue(view("发送", true))
        await { dao.chat(id)?.queued() == listOf("follow-up") }
        assertEquals(2, dao.history(id).size)
        server.gate.countDown()
        await { dao.history(id).size == 4 && id !in engine.active.value }
        assertEquals("unsent-draft", dao.chat(id)!!.draft)
        assertTrue(server.requests.none { "unsent-draft" in it })
        await { view("回复完成") }
        if (!view("追问")) assertTrue(view("回复完成", true))
        assertTrue(view("追问", true))
        assertTrue(view("", fill = "after"))
        assertTrue(view("发送", true))
        await { dao.history(id).size == 6 && id !in engine.active.value }
        assertEquals("after", dao.history(id)[4].body)
        assertEquals(COMPLETE, dao.history(id).last().status)
        assertEquals("unsent-draft", dao.chat(id)!!.draft)
        await { view("回复完成") }
    }

    @Test fun multiChatActionsNeverApproveOrStopAnotherRequest() = fixture { scenario, model, _ ->
        val owner = Assistant().withTools(setOf(LocalTool.TIME, LocalTool.ASK))
        dao.put(owner)
        val first = Chat(assistant = owner.id, model = model.id)
        val second = first.copy(id = uid())
        engine.send(first, options, "time")
        engine.send(second, options, "questions-test")
        await { engine.approvals.value.size == 2 }
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("NyxChat", true) }
        assertTrue(view("查看审批"))
        assertFalse(view("追问"))
        assertTrue(view("切换", true))
        assertTrue(view("回答问题"))
        assertFalse(view("追问"))
        assertEquals(2, engine.approvals.value.size)
        assertTrue(view("停止", true))
        await { second.id !in engine.active.value }
        assertEquals(setOf(first.id), engine.approvals.value.keys)
        await { view("查看审批") }
        assertTrue(view("隐藏", true))
        await { !view("NyxChat") }
        assertTrue(first.id in engine.active.value)
    }

    @Test fun openQuestionReturnsToItsChatWithoutAnswering() = fixture { scenario, model, _ ->
        val owner = Assistant().withTools(setOf(LocalTool.ASK))
        dao.put(owner)
        val chat = Chat(assistant = owner.id, model = model.id)
        engine.send(chat, options, "questions-test")
        await { chat.id in engine.approvals.value }
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("NyxChat", true) }
        assertTrue(view("回答问题", true))
        await {
            var opened = false
            instrumentation.runOnMainSync {
                val active = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                opened = active.filterIsInstance<MainActivity>().any {
                    androidx.lifecycle.ViewModelProvider(it)[Workspace::class.java].initial.id == chat.id
                }
            }
            opened
        }
        assertTrue(chat.id in engine.approvals.value)
        assertFalse(view("NyxChat"))
        // Finish the pending turn before ActivityScenario waits for an idle main queue.
        // The foreground progress indicator otherwise animates until approval expires.
        engine.stop(chat.id)
        await { chat.id !in engine.active.value && chat.id !in engine.approvals.value }
        assertEquals(STOPPED, dao.history(chat.id).last().status)
    }

    @Test fun modelChangeWhileVisibleCannotRedirectReply() = fixture { scenario, model, server ->
        val chat = Chat(assistant = "main", model = model.id)
        engine.send(chat, options, "hold")
        await { engine.progress.value[chat.id]?.characters == 2 }
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("NyxChat") }
        val card = engine.progress.value.getValue(chat.id)
        dao.put(model.copy(remote = "changed"))
        val failure = runCatching { runBlocking { engine.quickReply(chat.id, card, options, "extra") } }.exceptionOrNull()
        assertTrue(failure is Problem)
        assertNull(dao.chat(chat.id)!!.queue)
        assertEquals(1, server.requests.size)
    }

    @Test fun lockedScreenHidesWindowButKeepsRequest() = fixture { scenario, model, _ ->
        fun command(cmd: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd))
                .use { while (it.read() != -1) { /* Drain the command output. */ } }
        }
        val chat = Chat(assistant = "main", model = model.id)
        engine.send(chat, options, "hold")
        await { engine.progress.value[chat.id]?.characters == 2 }
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("NyxChat") }
        try {
            command("input keyevent KEYCODE_SLEEP")
            await { !view("NyxChat") }
            assertTrue(chat.id in engine.active.value)
        } finally {
            command("input keyevent KEYCODE_WAKEUP")
            command("wm dismiss-keyguard")
        }
        await { view("NyxChat") }
    }

    @Test fun staleOrPausedCardCannotTriggerNetwork() = fixture { scenario, model, server ->
        val chat = Chat(assistant = "main", model = model.id)
        engine.send(chat, options, "hold")
        await { engine.progress.value[chat.id]?.characters == 2 }
        val card = engine.progress.value.getValue(chat.id)
        scenario.moveToState(Lifecycle.State.CREATED)
        await { view("NyxChat") }
        engine.queue(dao.chat(chat.id)!!, listOf("paused"))
        await { dao.chat(chat.id)?.queue != null }
        fun blocked() {
            val failure = runCatching { runBlocking { engine.quickReply(chat.id, card, options, "extra") } }.exceptionOrNull()
            assertTrue(failure is Problem)
        }
        blocked()
        assertEquals(listOf("paused"), dao.chat(chat.id)!!.queued())
        engine.queue(dao.chat(chat.id)!!, emptyList())
        await { dao.chat(chat.id)?.queue == null }
        app.taskSettings.overlay(false)
        await { !view("NyxChat") }
        engine.stop(chat.id)
        await { chat.id !in engine.active.value }
        blocked()
        assertEquals(1, server.requests.size)
    }
}
