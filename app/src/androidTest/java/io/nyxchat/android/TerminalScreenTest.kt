package io.nyxchat.android

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class TerminalScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun text(value: String, partial: Boolean = false): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(value, substring = partial).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(value, substring = partial)
    }
    @Test fun draftsAndSelectedTabSurviveNavigationAndRotation() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val api = vm.app.terminal
        Assume.assumeTrue(api.available())
        rule.waitUntil(12000) { vm.engine.ready.value }
        val initial = runBlocking { api.call("install") }
        val first = runBlocking { api.call("spawn") }
        val one = first.getString("id")!!
        val two = runBlocking { api.call("spawn") }.getString("id")!!
        val name = first.getStringArrayList("names")!!.last()
        val draft = "echo draft-only"
        try {
            rule.runOnUiThread { vm.openTerminal() }
            text("输入 shell 命令…")
            rule.onNode(hasSetTextAction()).performTextReplacement("echo second")
            text(name).performScrollTo().performClick()
            text("输入 shell 命令…")
            rule.onNode(hasSetTextAction()).performTextReplacement(draft)
            rule.activityRule.scenario.recreate()
            text(draft).assertIsDisplayed()
            rule.runOnUiThread { vm.navigateBack() }
            rule.waitUntil(8000) { rule.onAllNodesWithText("组件许可").fetchSemanticsNodes().isEmpty() }
            rule.runOnUiThread { vm.openTerminal() }
            text(draft).assertIsDisplayed()
            assertFalse(runBlocking { api.call(id = one) }.getString("log").orEmpty().contains("draft-only"))
            val other = runBlocking { api.call(id = two) }.getStringArrayList("names")!!.last()
            text(other).performScrollTo().performClick()
            text("echo second").assertIsDisplayed()
            rule.onNodeWithContentDescription("执行").performClick()
            text("输入 shell 命令…")
            text("second", true)
            text(name).performScrollTo().performClick()
            text(draft).assertIsDisplayed()
        } finally {
            runBlocking { api.call("close", one); api.call("close", two) }
            assertEquals(initial.getStringArrayList("ids"), runBlocking { api.call() }.getStringArrayList("ids"))
        }
    }

    @Test fun closedTabDoesNotPassADraftToItsReplacement() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val api = vm.app.terminal
        Assume.assumeTrue(api.available())
        rule.waitUntil(12000) { vm.engine.ready.value }
        runBlocking { api.call("install") }
        val original = runBlocking { api.call("spawn") }.getString("id")!!
        var replacement: String? = null
        try {
            rule.runOnUiThread { vm.openTerminal() }
            text("输入 shell 命令…")
            rule.onNode(hasSetTextAction()).performTextReplacement("discard-on-close")
            rule.runOnUiThread { vm.navigateBack() }
            rule.waitUntil(8000) { rule.onAllNodesWithText("组件许可").fetchSemanticsNodes().isEmpty() }
            runBlocking { api.call("close", original) }
            replacement = runBlocking { api.call("spawn") }.getString("id")!!
            rule.runOnUiThread { vm.openTerminal() }
            text("输入 shell 命令…").assertIsDisplayed()
            rule.runOnIdle {
                assertEquals(replacement, vm.terminalTabs.selected)
                assertFalse(original in vm.terminalTabs.commands)
            }
            rule.onNodeWithText("discard-on-close").assertDoesNotExist()
        } finally {
            runBlocking {
                if (original in api.call().getStringArrayList("ids").orEmpty()) api.call("close", original)
                replacement?.let { api.call("close", it) }
            }
        }
    }

    @Test fun tallJobShowsLastLineAndExit() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val api = vm.app.terminal
        Assume.assumeTrue(api.available())
        rule.waitUntil(12000) { vm.engine.ready.value }
        runBlocking { api.call("install") }
        val scope = uid().replace("-", "").repeat(2)
        val job = runBlocking {
            api.call("spawn", scope = scope, text = "seq 1 4600; echo end | tr a-z A-Z; exit 23")
        }.getString("id")!!
        try {
            rule.runOnUiThread { vm.openTerminal() }
            text("退出码 23")
            val tail = text("4600\nEND", true)
            rule.waitUntil(8000) { tail.isDisplayed() }
            val pixels = tail.captureToImage().toPixelMap()
            var brightest = 0f
            for (y in (pixels.height - 190).coerceAtLeast(0) until pixels.height) {
                for (x in 5 until pixels.width - 5) brightest = maxOf(brightest, pixels[x, y].luminance())
            }
            assertTrue("No visible terminal text ($brightest)", brightest > 0.32f)
        } finally { runBlocking { api.call("close", job, scope) } }
    }

    // Only run on a dedicated, disposable emulator with no other terminal sessions.
    @Test fun reconnectAfterServiceStopsDoesNotReplayInput() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("terminalRestart") == "empty-avd" &&
            Build.HARDWARE.startsWith("ranchu"))
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val api = vm.app.terminal
        val initial = runBlocking { api.call("install") }
        assertTrue(initial.getStringArrayList("ids").isNullOrEmpty())
        rule.runOnUiThread { vm.openTerminal() }
        text("+ 新建终端").performClick()
        text("输入 shell 命令…")
        rule.onNode(hasSetTextAction()).performTextReplacement("echo stale-command")
        val original = rule.runOnIdle { vm.terminalTabs.selected }
        assertTrue(original.isNotEmpty())
        val processes = vm.app.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
        val service = processes.single { it.processName == "${vm.app.packageName}:linux" && it.uid == android.os.Process.myUid() }
        android.os.Process.killProcess(service.pid)
        text("重新连接").performClick()
        rule.waitUntil(12000) {
            rule.runOnUiThread { !vm.terminalTabs.busy && vm.terminalTabs.selected.isEmpty() }
        }
        rule.runOnIdle { assertTrue(vm.terminalTabs.commands.isEmpty()) }
        text("+ 新建终端").performClick()
        text("输入 shell 命令…")
        val current = rule.runOnIdle { vm.terminalTabs.selected }
        try {
            assertNotEquals(original, current)
            rule.onNodeWithText("echo stale-command").assertDoesNotExist()
            val content = runBlocking { api.call(id = current) }.getString("log").orEmpty()
            assertFalse("stale-command" in content)
        } finally { runBlocking { api.call("close", current) } }
    }

    // Opt in on an isolated emulator. Leave the app behind the launcher without polling the service.
    @Test fun backgroundJobFinishesWhileAway() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("terminalBackground") == "avd" &&
            Build.HARDWARE.startsWith("ranchu"))
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(12000) { vm.engine.ready.value }
        val api = vm.app.terminal
        runBlocking { api.call("install") }
        val scope = uid().replace("-", "").repeat(2)
        val command = "echo started; for i in 1 2 3; do sleep 60; date +%s; done; exit 19"
        val job = runBlocking { api.call("spawn", scope = scope, text = command) }.getString("id")!!
        try {
            rule.runOnUiThread { vm.openTerminal() }
            text("started\n", true)
            assertTrue(rule.runOnUiThread { rule.activity.moveTaskToBack(true) })
            val scenario = rule.activityRule.scenario
            rule.waitUntil(10000) { scenario.state == Lifecycle.State.CREATED }
            val lastVisible = rule.runOnUiThread { vm.terminalTabs.result }
            val hidden = System.currentTimeMillis() / 1000
            repeat(7) {
                SystemClock.sleep(30000)
                assertEquals(Lifecycle.State.CREATED, scenario.state)
                assertSame(lastVisible, rule.runOnUiThread { vm.terminalTabs.result })
            }
            val returned = System.currentTimeMillis() / 1000
            val launch = "am start -n io.nyxchat.android/.MainActivity"
            val reply = ParcelFileDescriptor.AutoCloseInputStream(instrument.uiAutomation.executeShellCommand(launch))
                .bufferedReader().use { it.readText() }
            assertFalse(reply, "Error" in reply)
            rule.waitUntil(10000) { scenario.state == Lifecycle.State.RESUMED }
            text("退出码 19").assertIsDisplayed()
            val status = runBlocking { api.call(id = job, scope = scope) }
            assertEquals(19, status.getInt("exit"))
            val times = status.getString("log")!!.transcript().lines().mapNotNull { it.toLongOrNull() }
            assertEquals(3, times.size)
            assertTrue(times.all { it in hidden until returned })
            assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 59 })
            android.util.Log.i("NyxTerminalTest", "hidden=$hidden ticks=$times resumed=$returned exit=19")
        } finally { runBlocking { api.call("close", job, scope) } }
    }

    @Test fun onlyModelJobStopsAtFifteenMinutes() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("terminalDeadline") == "avd" &&
            Build.HARDWARE.startsWith("ranchu"))
        val api = rule.runOnUiThread { (rule.activity.application as NyxApp).terminal }
        val scope = uid().replace("-", "").repeat(2)
        runBlocking {
            api.call("install")
            val manual = api.call("spawn").getString("id")!!
            try {
                val start = SystemClock.uptimeMillis()
                val job = api.call("spawn", scope = scope, text = "echo waiting; sleep 1200; echo unexpected")
                    .getString("id")!!
                try {
                    val deadline = start + 900_000L
                    // Handler deadlines use uptime. Sample just before the real service timer.
                    for (offset in listOf(5_000L, 300_000L, 600_000L, 895_000L)) {
                        SystemClock.sleep((start + offset - SystemClock.uptimeMillis()).coerceAtLeast(0))
                        val status = api.call(id = job, scope = scope)
                        assertTrue("waiting" in status.getString("log").orEmpty())
                        assertFalse(status.containsKey("exit") || status.getBoolean("stopped"))
                        android.util.Log.i("NyxTerminalTest", "running after ${SystemClock.uptimeMillis() - start} ms")
                    }
                    var status = api.call(id = job, scope = scope)
                    while (!status.containsKey("exit") && SystemClock.uptimeMillis() < deadline + 15_000) {
                        SystemClock.sleep(250)
                        status = api.call(id = job, scope = scope)
                        if (status.getBoolean("stopped")) assertTrue(SystemClock.uptimeMillis() >= deadline)
                    }
                    assertTrue(status.getBoolean("stopped") && status.containsKey("exit"))
                    assertFalse("unexpected" in status.getString("log").orEmpty())
                    android.util.Log.i("NyxTerminalTest", "stopped after ${SystemClock.uptimeMillis() - start} ms, exit=${status.getInt("exit")}")
                    api.call("input", manual, text = "echo alive | tr a-z A-Z\n")
                    rule.waitUntil(8000) { "ALIVE" in runBlocking { api.call(id = manual) }.getString("log").orEmpty() }
                } finally { api.call("close", job, scope) }
            } finally { api.call("close", manual) }
        }
    }

    @Test fun openSwitchExecuteAndClose() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val api = vm.app.terminal
        Assume.assumeTrue(api.available())
        rule.waitUntil(12000) { vm.engine.ready.value }
        val initial = runBlocking { api.call() }
        val older = initial.getStringArrayList("ids").orEmpty()
        rule.runOnUiThread { vm.openWork() }
        text("Linux 终端").performClick()
        if (!initial.getBoolean("ready")) text("安装 Ubuntu").performClick()
        fun ids() = runBlocking { api.call().getStringArrayList("ids")!!.filter { it !in older } }
        try {
            text("+ 新建终端").performClick()
            text("输入 shell 命令…")
            val command = "echo first | tr a-z A-Z"
            rule.typeInComposer(command)
            rule.onNode(hasSetTextAction()).assertTextContains(command)
            rule.onNodeWithContentDescription("执行").assertIsDisplayed().assertIsEnabled().performClick()
            text("FIRST", true)
            text("+ 新建终端").performClick()
            rule.waitUntil(12000) { ids().size == 2 }
            val first = runBlocking { api.call().getStringArrayList("names")!![older.size] }
            text(first).performClick()
            text("FIRST", true)
            text("关闭标签").performScrollTo().performClick()
            text("确认").performClick()
            rule.waitUntil(8000) { ids().size == 1 }
            // The service can remove a tab before Compose has switched to the next one.
            rule.waitUntil(8000) {
                rule.onAllNodesWithText(first).fetchSemanticsNodes().isEmpty() &&
                    rule.onAllNodesWithText("确认").fetchSemanticsNodes().isEmpty()
            }
            text("停止进程").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            text("停止当前终端？")
            text("确认").performClick()
            text("退出码", true)
            text("关闭标签").performScrollTo().performClick()
            rule.waitUntil(8000) { ids().isEmpty() }
        } finally {
            ids().forEach { runBlocking { api.call("close", it) } }
        }
    }
}
