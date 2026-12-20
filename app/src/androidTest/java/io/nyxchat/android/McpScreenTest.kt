package io.nyxchat.android

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class McpScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(10000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun reviewCancelDeniedCallbackAndDisconnect() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val app = vm.app
        val before = vm.dao.assistant("main")!!
        val server = McpServer("demo-oauth", "https://tools.example/mcp")
        val owner = Assistant().servers(listOf(server))
        vm.dao.put(owner)
        try {
            rule.runOnUiThread { vm.openTools(owner.id, 2) }
            text("OAuth 登录").performScrollTo().performClick()
            text("查找授权方")
            text("取消").performClick()
            val issuer = "https://auth.example"
            val info = McpAuthority(McpResource(server.url, listOf(issuer), ""), issuer,
                "$issuer/authorize".toHttpUrl(), "$issuer/token".toHttpUrl(), null, false)
            val attempt = McpAttempt(info, "test", "")
            rule.runOnUiThread { app.mcpSignIn.start(owner.id, server, attempt) {} }
            text("取消本次登录")
            fun callback(state: String) {
                val uri = Uri.parse("${info.redirect}?error=access_denied&state=$state")
                val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(app.packageName)
                    .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                assertEquals(MainActivity::class.java.name, intent.resolveActivity(app.packageManager)?.className)
                rule.runOnUiThread { rule.activity.startActivity(intent) }
                rule.waitForIdle()
            }
            callback("wrong")
            assertNotNull(app.mcpSignIn.waiting.value)
            callback(attempt.state)
            rule.waitUntil(5000) { app.mcpSignIn.waiting.value == null }
            assertEquals(server, vm.dao.assistant(owner.id)!!.servers().single())
            val linked = app.mcpAccounts.connect(owner.id, server, McpTokens(issuer, "$issuer/token",
                "local", server.url, "read", "dummy", "dummy-refresh", null, 0))
            text("OAuth 已连接")
            text("断开授权").performScrollTo().performClick()
            text("断开").performClick()
            rule.waitUntil(5000) { vm.dao.login(linked.loginId!!, "main") == null }
            assertFalse(vm.dao.assistant(owner.id)!!.servers().single().enabled)
        } finally {
            rule.runOnUiThread { app.mcpSignIn.cancelLogin(); vm.newChat("main") }
            vm.dao.removeAssistant(owner.id)
            vm.dao.put(before)
        }
    }
}
