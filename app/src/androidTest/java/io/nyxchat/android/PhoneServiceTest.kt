package io.nyxchat.android

import android.app.UiAutomation
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test

// Opt-in only on the disposable API 35 AVD. Never enables any system permission.
class PhoneServiceTest {
    // The host toggles only the disposable emulator's service after each status.
    @Test fun reconnectRequiresFreshGrant() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phoneFixture") == "reconnect")
        Assume.assumeTrue(Build.MODEL == "sdk_gphone64_x86_64" && Build.VERSION.SDK_INT == 35)
        val instrument = InstrumentationRegistry.getInstrumentation()
        instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val app = instrument.targetContext.applicationContext as NyxApp
        val control = app.engine.phone
        val fixture = app.phoneApps().single { it.pkg == app.packageName + ".test" }
        val chat = Chat(assistant = "main")
        val tools = setOf(PhoneTool.READ)
        fun signal(step: String) = instrument.sendStatus(1, android.os.Bundle().apply {
            putString("phoneFixtureStep", step)
        })
        runBlocking {
            assertNull(control.connection.value)
            signal("connect")
            val first = withTimeout(30000) { control.connection.filterNotNull().first() }
            try {
                val grant = control.arm(chat, fixture, tools, first)
                assertSame(grant, control.available(chat))
                signal("disconnect")
                withTimeout(30000) {
                    control.connection.first { it == null }
                    control.permit.first { it == null }
                }
                signal("reconnect")
                val second = withTimeout(30000) { control.connection.filterNotNull().first() }
                assertNotSame(first, second)
                assertNull(control.available(chat))
                assertTrue(runCatching { control.arm(chat, fixture, tools, first) }.exceptionOrNull() is Problem)
                assertNull(control.permit.value)
                val fresh = control.arm(chat, fixture, tools, second)
                assertSame(fresh, control.available(chat))
            } finally { control.revoke() }
        }
    }

    @Test fun isolatedFixtureWindow() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("phoneFixture") == "enabled")
        Assume.assumeTrue(Build.MODEL == "sdk_gphone64_x86_64" && Build.VERSION.SDK_INT == 35)
        val instrument = InstrumentationRegistry.getInstrumentation()
        // Instrumentation restarts the app. Let Android rebind enabled services after this restart.
        instrument.uiAutomation.waitForIdle(300, 3000)
        val ui = instrument.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ui.serviceInfo = ui.serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val app = instrument.targetContext.applicationContext as NyxApp
        val control = app.engine.phone
        val fixture = app.phoneApps().single { it.pkg == app.packageName + ".test" }
        check(fixture.component.className == "io.nyxchat.android.PhoneFixtureActivity")
        fun open(private: Boolean = false, secure: Boolean = false) {
            ui.executeShellCommand("am start -W -f 0x10008000 -n ${fixture.component.flattenToString()} --ez private $private --ez secure $secure")
                .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { stream ->
                    val launch = stream.readBytes().decodeToString()
                    check("Status: ok" in launch) { launch }
                } }
            Thread.sleep(550)
        }
        fun press(title: String) {
            repeat(45) {
                val button = ui.windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                    .mapNotNull { it.root }.filter { it.packageName == app.packageName }
                    .flatMap { it.findAccessibilityNodeInfosByText(title).asSequence() }
                    .firstOrNull { it.isEnabled && it.text?.toString() == title }
                if (button != null && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
                Thread.sleep(90)
            }
            error("Missing confirmation: $title, windows=" + ui.windows.map { it.type to it.root?.packageName })
        }
        runBlocking {
            val connection = withTimeout(65000) { control.connection.filterNotNull().first() }
            val gateway = connection.gateway
            val permit = control.arm(Chat(assistant = "main"), fixture, PhoneTool.entries.toSet(), connection)
            suspend fun exercise(action: PhoneTool, node: Int? = null, direction: String? = null,
                input: String? = null, refuse: Boolean = false, confirmShare: Boolean = true): PhoneResult = supervisorScope {
                val command = action.command(buildJsonObject {
                    node?.let { put("node", it) }
                    direction?.let { put("direction", it) }
                    input?.let { put("text", it) }
                })
                val reply = async(Dispatchers.Default) {
                    gateway.confirm(permit, command, "Test model") { control.permit.value === permit }
                }
                if (action == PhoneTool.READ || action == PhoneTool.CAPTURE) {
                    press("预览")
                    if (confirmShare) {
                        press(if (refuse) "拒绝" else "发送一次")
                    }
                } else press(if (refuse) "拒绝" else "执行一次")
                withTimeout(8000) { reply.await() }.also { permit.tree = it.tree }
            }
            suspend fun read(): PhoneTree = checkNotNull(exercise(PhoneTool.READ).tree)
            fun PhoneTree.find(tool: PhoneTool) = (rows.indexOfFirst { tool in it.actions } + 1).also { check(it > 0) }
            try {
                open()
                val start = read()
                assertTrue(start.describe(), "Demo page" in start.describe())
                exercise(PhoneTool.TAP, start.rows.indexOfFirst { it.label.equals("Try action", true) } + 1)
                delay(300)
                val tapped = read()
                assertTrue(tapped.describe(), "Tap worked" in tapped.describe())
                permit.tree = start
                val stale = runCatching {
                    exercise(PhoneTool.TAP, start.rows.indexOfFirst { it.label.equals("Try action", true) } + 1)
                }.exceptionOrNull()
                assertTrue("Changed window must fail: $stale", stale is Problem)
                permit.tree = tapped
                exercise(PhoneTool.HOLD, tapped.rows.indexOfFirst { it.label.equals("Try action", true) } + 1)
                delay(300)
                val held = read()
                assertTrue(held.describe(), "Hold worked" in held.describe())
                exercise(PhoneTool.TYPE, held.find(PhoneTool.TYPE), input = "test input")
                delay(350)
                val typed = read()
                assertTrue(typed.describe(), "test input" in typed.describe())
                exercise(PhoneTool.SCROLL, typed.find(PhoneTool.SCROLL), "forward")
                delay(550)
                val scrolled = read()
                assertNotEquals(typed.describe(), scrolled.describe())
                exercise(PhoneTool.SWIPE, direction = "up")
                delay(650)
                assertNotEquals(scrolled.describe(), read().describe())
                val image = checkNotNull(exercise(PhoneTool.CAPTURE).jpeg)
                val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size)
                assertTrue(bitmap.height in 1..1400 && bitmap.width in 1..1400)
                assertTrue(exercise(PhoneTool.READ, refuse = true).declined)
                open(secure = true)
                val protectedWindow = runCatching { exercise(PhoneTool.CAPTURE, confirmShare = false) }.exceptionOrNull()
                assertTrue("Secure window capture should fail: $protectedWindow", protectedWindow is Problem)
                open(private = true)
                val failure = runCatching { exercise(PhoneTool.READ, confirmShare = false) }.exceptionOrNull()
                assertTrue("Expected privacy rejection: $failure", failure is Problem && "敏感" in failure.detail)
                open()
                assertTrue("接受" in exercise(PhoneTool.HOME).message)
                delay(550)
                val wrong = runCatching { exercise(PhoneTool.READ, confirmShare = false) }.exceptionOrNull()
                assertTrue("Expected rejection outside selected app: $wrong", wrong is Problem)
                exercise(PhoneTool.OPEN)
                delay(800)
                assertTrue("Demo page" in read().describe())
                assertTrue("接受" in exercise(PhoneTool.NOTIFICATIONS).message)
                delay(600)
                ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                delay(600)
                assertTrue("接受" in exercise(PhoneTool.BACK).message)
            } finally { control.revoke() }
        }
    }
}
