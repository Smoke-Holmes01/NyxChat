package io.nyxchat.android

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*

// Run only on the disposable, headless API 35 test AVD using -e deviceTools fixture.
// Never grant permissions from the application or include real device data in assertions.
class DeviceToolFixtureTest : LocalToolFixture() {
    @Before fun checkFixture() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("deviceTools") == "fixture" &&
            Build.MODEL == "sdk_gphone64_x86_64" && Build.VERSION.SDK_INT == 35)
    }

    @Test fun clipboardRoundTripSendsOnlyReviewedTextAndRejectSharesNothing() {
        val clipboard = vm.app.getSystemService(ClipboardManager::class.java)
        fun put(value: String) = rule.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("synthetic", value)) }
        val secret = "仅用于模拟器预览"
        try {
            request(LocalTool.WRITE_CLIP, """{"text":"已批准写入"}""")
            find(dialog and hasText("已批准写入"))
            button("仅批准这一次")
            result()
            assertEquals("已批准写入", rule.runOnUiThread { previewClipboard(vm.app) })
            put(secret + "文".repeat(4200))
            request(LocalTool.READ_CLIP, "{}")
            val requests = server.requests.size
            button("本机预览")
            find(dialog and hasText("4000 / 4000"))
            field("将发送的文字").assertTextContains(secret, substring = true).performTextReplacement("审核后的文字")
            put("预览后的新剪贴板")
            assertEquals(requests, server.requests.size)
            button("发送所示文字")
            assertEquals("审核后的文字", result().output)
            assertTrue("审核后的文字" in server.requests.last())
            put("拒绝时也不能泄露")
            request(LocalTool.READ_CLIP, "{}")
            button("本机预览")
            field("将发送的文字").assertTextContains("拒绝时也不能泄露")
            button("拒绝调用")
            button("确认拒绝")
            result("已拒绝")
            for (sensitive in listOf(secret, "预览后的新剪贴板", "拒绝时也不能泄露")) {
                assertTrue(server.requests.none { sensitive in it })
                assertTrue(dao.history(chat.id).none { sensitive in it.trace.orEmpty() || sensitive in it.body })
            }
        } finally { rule.runOnUiThread { clipboard.clearPrimaryClip() } }
    }

    @Test fun emptyCalendarAndUsageReportRequireSeparateApprovals() {
        request(LocalTool.EVENTS, """{"days":3}""")
        find(dialog and hasText("接下来 3 天", substring = true))
        button("仅批准这一次")
        assertEquals("所选时段无日程", result().output)
        request(LocalTool.USAGE, """{"days":1}""")
        find(dialog and hasText("近 1 天", substring = true))
        button("仅批准这一次")
        val output = result().output
        assertTrue(output.lines().size in 1..20)
        assertTrue(output.lines().all { it.endsWith(" 分钟") && " 约 " in it })
        assertTrue(server.requests.last().contains(" 分钟"))
    }

    @Test fun missingUsageAccessDoesNotReturnAnyAppNames() {
        request(LocalTool.USAGE, """{"days":1}""")
        button("仅批准这一次")
        assertEquals("未开启使用情况访问权限，请在扩展功能中前往系统授权", result("失败").output)
    }
}
