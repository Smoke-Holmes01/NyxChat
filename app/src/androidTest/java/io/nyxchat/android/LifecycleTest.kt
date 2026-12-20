package io.nyxchat.android

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.*
import org.junit.Assert.*

/** Run on a disposable emulator with notifications enabled. */
class LifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as NyxApp
    private val engine = app.engine
    private val dao = engine.dao
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private fun await(check: () -> Boolean) {
        val end = System.currentTimeMillis() + 7000
        while (!check()) {
            if (System.currentTimeMillis() > end) fail("Did not reach expected lifecycle state")
            Thread.sleep(40)
        }
    }
    private fun configure(server: LocalModel): Model {
        val p = Provider(name = "lifecycle", base = server.base)
        val model = Model(provider = p.id, remote = "local")
        dao.put(p)
        dao.put(model)
        return model
    }
    private fun start(model: Model): String {
        val chat = Chat(assistant = "main", model = model.id)
        engine.send(chat, Options(), "hold")
        await { dao.history(chat.id).lastOrNull()?.body == "收到" }
        return chat.id
    }

    // Engine.send's Options do not override the persisted setting observed by NyxApp.
    private fun withoutBackground(block: () -> Unit) {
        val original = runBlocking { app.prefs.values.first() }
        android.util.Log.i("NyxLifecycleTest", "initial background=${original.background}")
        try {
            runBlocking { app.prefs.save(original.copy(background = false)) }
            instrumentation.waitForIdleSync()
            assertFalse(runBlocking { app.prefs.values.first().background })
            block()
        } finally {
            engine.stopAll()
            runBlocking { app.prefs.save(original) }
            assertEquals(original.background, runBlocking { app.prefs.values.first().background })
        }
    }

    @Test fun rotateThenHideStopsPartialReply() = withoutBackground {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            LocalModel().use { server ->
                val id = start(configure(server))
                scenario.recreate()
                assertTrue(id in engine.active.value)
                scenario.moveToState(Lifecycle.State.CREATED)
                await { id !in engine.active.value }
                assertEquals(STOPPED, dao.history(id).last().status)
                assertEquals("收到", dao.history(id).last().body)
                scenario.moveToState(Lifecycle.State.RESUMED)
            }
        }
    }

    @Test fun keepRunningAndCancelFromNotification() {
        Assume.assumeTrue(notifications.areNotificationsEnabled())
        val settings = runBlocking { app.prefs.values.first() }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                runBlocking { app.prefs.save(settings.copy(background = true, notify = true)) }
                LocalModel().use { server ->
                    val model = configure(server)
                    val first = start(model)
                    val next = start(model)
                    await { notifications.activeNotifications.count { it.id == 3 } == 2 }
                    scenario.moveToState(Lifecycle.State.CREATED)
                    assertEquals(2, engine.active.value.size)
                    val item = notifications.activeNotifications.first { it.tag == first }
                    item.notification.actions.first().actionIntent.send()
                    await { first !in engine.active.value }
                    assertTrue(next in engine.active.value)
                    server.gate.countDown()
                    await { notifications.activeNotifications.any { it.tag == "done.$next" } }
                    assertEquals(STOPPED, dao.history(first).last().status)
                    assertEquals(COMPLETE, dao.history(next).last().status)
                    notifications.cancel("done.$next", 2)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                }
            }
        } finally {
            runBlocking { app.prefs.save(settings) }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 36)
    @Test fun promoteOnlyWhileWaitingForUser() {
        Assume.assumeTrue(notifications.areNotificationsEnabled())
        val original = runBlocking { app.prefs.values.first() }
        val enabled = app.taskSettings.promoted.value
        val options = original.copy(background = true, auto = false)
        fun current(id: String) = notifications.activeNotifications.singleOrNull {
            it.id == 3 && it.tag == id
        }?.notification
        fun requested(id: String) = current(id)?.let { NotificationCompat.isRequestPromotedOngoing(it) }
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                runBlocking { app.prefs.save(options) }
                app.taskSettings.promote(true)
                LocalModel().use { server ->
                    val model = configure(server)
                    val owner = Assistant().withTools(setOf(LocalTool.TIME, LocalTool.ASK))
                    dao.put(owner)
                    val generating = start(model)
                    await { current(generating) != null }
                    assertEquals(false, requested(generating))
                    for ((input, chip) in listOf("questions-test" to "待回答", "time" to "待批准")) {
                        val chat = Chat(assistant = owner.id, model = model.id)
                        engine.send(chat, options, input)
                        await { requested(chat.id) == true }
                        val posted = current(chat.id)!!
                        assertEquals(chip, posted.shortCriticalText)
                        val promoted = posted.flags and Notification.FLAG_PROMOTED_ONGOING != 0
                        android.util.Log.i("NyxPromotion", "$chip allowed=${notifications.canPostPromotedNotifications()} eligible=${posted.hasPromotableCharacteristics()} promoted=$promoted")
                        // The initial API 36 image lacks live updates. The ordinary
                        // notification must still offer cancellation in that case.
                        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1 ||
                            notifications.canPostPromotedNotifications()) assertTrue(posted.hasPromotableCharacteristics())
                        if (!notifications.canPostPromotedNotifications()) assertFalse(promoted)
                        assertTrue(posted.flags and Notification.FLAG_ONGOING_EVENT != 0)
                        assertNotNull(posted.contentIntent)
                        app.taskSettings.promote(false)
                        await { requested(chat.id) == false }
                        assertEquals(0, current(chat.id)!!.flags and Notification.FLAG_PROMOTED_ONGOING)
                        assertTrue(chat.id in engine.approvals.value)
                        current(chat.id)!!.actions.single().actionIntent.send()
                        await { chat.id !in engine.approvals.value && current(chat.id) == null }
                        app.taskSettings.promote(true)
                        assertEquals(false, requested(generating))
                    }
                    engine.stop(generating)
                    await { current(generating) == null }
                }
            }
        } finally {
            engine.stopAll()
            app.taskSettings.promote(enabled)
            runBlocking { app.prefs.save(original) }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 36)
    @Test fun reconcileStalePromotionWithoutRepostingDismissedCard() {
        Assume.assumeTrue(notifications.areNotificationsEnabled())
        val original = runBlocking { app.prefs.values.first() }
        val enabled = app.taskSettings.promoted.value
        val options = original.copy(background = true, auto = false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                runBlocking { app.prefs.save(options) }
                app.taskSettings.promote(true)
                LocalModel().use { server ->
                    val model = configure(server)
                    val owner = Assistant().withTools(setOf(LocalTool.ASK))
                    dao.put(owner)
                    val chat = Chat(assistant = owner.id, model = model.id)
                    fun current() = notifications.activeNotifications.singleOrNull {
                        it.id == 3 && it.tag == chat.id
                    }?.notification
                    fun requested() = current()?.let { NotificationCompat.isRequestPromotedOngoing(it) }
                    engine.send(chat, options, "questions-test")
                    await { requested() == true }
                    val stale = current()!!
                    app.taskSettings.promote(false)
                    await { requested() == false }
                    // Simulate an out-of-date card still held by the system after
                    // the display setting changed, without changing the app state.
                    notifications.notify(chat.id, 3, stale)
                    await { requested() == true }
                    await { requested() == false }
                    notifications.cancel(chat.id, 3)
                    await { current() == null }
                    Thread.sleep(2700) // the second scheduled verification must leave it absent
                    assertNull(current())
                    assertTrue(chat.id in engine.approvals.value)
                    engine.stop(chat.id)
                    await { chat.id !in engine.active.value }
                }
            }
        } finally {
            engine.stopAll()
            app.taskSettings.promote(enabled)
            runBlocking { app.prefs.save(original) }
        }
    }

    @Test fun rapidRepliesRetireForegroundServiceAfterStart() {
        val original = runBlocking { app.prefs.values.first() }
        val options = original.copy(background = true, auto = false)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                runBlocking { app.prefs.save(options) }
                LocalModel().use { server ->
                    val model = configure(server)
                    repeat(12) {
                        val chat = Chat(assistant = "main", model = model.id)
                        engine.send(chat, options, "short")
                        await { dao.history(chat.id).lastOrNull()?.status == COMPLETE && chat.id !in engine.active.value }
                    }
                    await { !app.serviceRequested.value && notifications.activeNotifications.none { it.id == 1 || it.id == 3 } }
                }
            }
        } finally {
            runBlocking { app.prefs.save(original) }
        }
    }

    @Test fun emulatorScreenOffStopsAll() = withoutBackground {
        Assume.assumeTrue(Build.MODEL.contains("sdk_gphone") && Build.VERSION.SDK_INT >= 30)
        val power = app.getSystemService(PowerManager::class.java)
        fun command(cmd: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd))
                .use { it.readBytes() }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            LocalModel().use { server ->
                val model = configure(server)
                val first = start(model)
                val next = start(model)
                try {
                    command("input keyevent KEYCODE_SLEEP")
                    await { !power.isInteractive && engine.active.value.isEmpty() }
                    assertEquals(STOPPED, dao.history(first).last().status)
                    assertEquals(STOPPED, dao.history(next).last().status)
                } finally {
                    command("input keyevent KEYCODE_WAKEUP")
                    command("wm dismiss-keyguard")
                    await { power.isInteractive }
                }
            }
        }
    }
}
