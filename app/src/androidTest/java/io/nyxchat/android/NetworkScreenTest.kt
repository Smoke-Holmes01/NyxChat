package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NetworkScreenTest : LocalToolFixture() {
    private fun toggle(label: String) = find(hasContentDescription(label) and isToggleable())
        .performSemanticsAction(SemanticsActions.OnClick)
    private fun press(label: String) = find(hasText(label) and hasClickAction())
        .performSemanticsAction(SemanticsActions.OnClick)

    // Terminate a single no-auth SOCKS5 connection locally. Never forward traffic.
    @Test fun socksProbeUsesConfiguredAgentAndSavesOnlyAfterConfirmation() {
        val before = runBlocking { vm.app.prefs.values.first() }
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 15000
            val capture = FutureTask {
                listener.accept().use { peer ->
                    peer.soTimeout = 6000
                    val input = DataInputStream(peer.getInputStream())
                    val out = peer.getOutputStream()
                    assertEquals(5, input.readUnsignedByte())
                    val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
                    assertTrue(0.toByte() in methods)
                    out.write(byteArrayOf(5, 0))
                    out.flush()
                    assertEquals(5, input.readUnsignedByte())
                    assertEquals(1, input.readUnsignedByte())
                    assertEquals(0, input.readUnsignedByte())
                    val host = when (input.readUnsignedByte()) {
                        1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
                        3 -> ByteArray(input.readUnsignedByte()).also(input::readFully).decodeToString()
                        else -> error("Expected a loopback host")
                    }
                    assertEquals("127.0.0.1", host)
                    assertEquals(java.net.URI(server.base).port, input.readUnsignedShort())
                    out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 1))
                    out.flush()
                    val lines = peer.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
                    out.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    lines
                }
            }
            thread(isDaemon = true) { capture.run() }
            try {
                dao.put(provider.copy(encryptedKey = Vault.seal("fixture-secret", provider.id)))
                rule.runOnUiThread { vm.page = Page.PREFERENCES }
                press("代理与网络重试")
                button("SOCKS5")
                field("主机名或 IP").performTextReplacement("127.0.0.1")
                field("端口").performTextReplacement("123456")
                button("保存")
                find(dialog and hasText("请填写代理主机名", substring = true))
                assertEquals(before, vm.options.value)
                field("端口").performTextReplacement(listener.localPort.toString())
                field("User-Agent，留空使用默认值").performTextReplacement("Nyx-Proxy-Test")
                toggle("连接失败时重试一次")
                button(provider.name)
                button("测试连接")
                find(hasText("地址可达，未验证模型权限"))
                val lines = capture.get(3, TimeUnit.SECONDS)
                assertEquals("GET /custom/v1/models HTTP/1.1", lines.first())
                assertTrue("User-Agent: Nyx-Proxy-Test" in lines)
                assertTrue(lines.none { "fixture-secret" in it || it.startsWith("Authorization:", true) })
                assertTrue(server.requests.isEmpty())
                assertEquals(before, vm.options.value)
                button("保存")
                rule.waitUntil(6000) { vm.options.value.userAgent == "Nyx-Proxy-Test" }
                val saved = vm.options.value
                assertEquals("SOCKS5", saved.proxyType)
                assertEquals(listener.localPort, saved.proxyPort)
                assertTrue(saved.retryConnect == true)
            } finally {
                vm.app.edit { before }
                rule.waitUntil(6000) { vm.options.value == before }
            }
        }
    }

    @Test fun pinnedQuestionAndFollowingAnswerHaveDistinctScrollPositions() {
        val before = runBlocking { vm.app.prefs.values.first() }
        try {
            server.replyText = (1..90).joinToString("\n") { "回复第 $it 行" }
            rule.runOnUiThread { vm.page = Page.PREFERENCES }
            find(hasContentDescription("自动跟随回复") and isOn())
            toggle("自动跟随回复")
            rule.waitUntil(6000) { vm.options.value.followAnswer == false }
            rule.runOnUiThread { vm.open(chat) }
            vm.engine.send(chat, vm.options.value, "hold 固定提问")
            find(hasText("回复第 90 行", substring = true))
            val inMessages = hasAnyAncestor(hasScrollToIndexAction() and !hasTestTag("history-list") and !hasTestTag("drawer-list"))
            val question = inMessages and hasText("hold 固定提问")
            find(question).assertIsDisplayed()
            find(hasContentDescription("回到底部")).performClick()
            rule.waitUntil(5000) {
                !rule.onNode(question).isDisplayed() &&
                    rule.onAllNodesWithContentDescription("回到底部").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(false, vm.options.value.followAnswer)
            assertTrue(chat.id in vm.engine.active.value)
            server.gate.countDown()
            rule.waitUntil(8000) { chat.id !in vm.engine.active.value }
            rule.runOnUiThread { vm.page = Page.PREFERENCES }
            toggle("自动跟随回复")
            rule.waitUntil(6000) { vm.options.value.followAnswer == true }
            rule.runOnUiThread { vm.open(chat) }
            vm.engine.send(dao.chat(chat.id)!!, vm.options.value, "跟随测试")
            rule.waitUntil(8000) { dao.history(chat.id).size == 4 && chat.id !in vm.engine.active.value }
            find(hasText("回复第 90 行！", substring = true)).assertIsDisplayed()
            rule.onNode(inMessages and hasText("跟随测试")).assertIsNotDisplayed()
            rule.onNodeWithContentDescription("回到底部").assertDoesNotExist()
        } finally {
            server.gate.countDown()
            vm.app.edit { before }
            rule.waitUntil(6000) { vm.options.value == before }
        }
    }
}
