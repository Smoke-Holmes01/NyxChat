package io.nyxchat.android

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.*
import org.junit.Assert.*

class NyxAiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun registerDiscoverStreamAndLogout() {
        Assume.assumeTrue(Build.HARDWARE.startsWith("ranchu") &&
            InstrumentationRegistry.getArguments().getString("nyxBridge") == "true")
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(15000) { vm.engine.ready.value }
        val app = vm.app
        val old = app.api.nyx
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            check(req.url.host == "api.awesomenyx.online")
            chain.proceed(req.newBuilder().url("http://127.0.0.1:19742" + req.url.encodedPath).build())
        }.build()
        val testApi = OpenAI(app.pictures::file, { Options() }, http)
        val client = NyxAi(app, testApi)
        testApi.nyx = client
        app.api.nyx = client
        val user = "朋友 + " + uid()
        val password = "7"
        try {
            if (client.account != null) runBlocking { client.logout() }
            rule.onNodeWithContentDescription("打开菜单").performClick()
            rule.onNodeWithTag("profile").performClick()
            rule.waitUntil(10000) { rule.onNodeWithTag("nyxai").isDisplayed() }
            rule.onNodeWithTag("nyxai").performClick()
            rule.onNodeWithText("没有账号？注册").performClick()
            rule.onNode(hasSetTextAction() and hasText("用户名")).performTextInput(user)
            rule.onNode(hasSetTextAction() and hasText("密码")).performTextInput(password)
            rule.onNodeWithTag("nyxai-submit").performScrollTo().performClick()
            rule.waitUntil(15000) { vm.models.value.any { it.alias=="Demo Chat" } }
            val catalog = vm.models.value.filter { it.provider.startsWith(NYX_PREFIX) }
            val model = catalog.single { it.chatCandidate() }
            val art = catalog.single { it.drawingCandidate() }
            assertEquals("Demo Art", art.label())
            assertEquals(3, catalog.size)
            val provider = vm.dao.provider(model.provider)!!
            assertEquals("", Vault.open(provider))
            assertEquals(user, NyxAi(app, testApi).account)
            runBlocking {
                client.setEnabled(false)
                client.refresh()
                assertFalse(vm.dao.provider(provider.id)!!.enabled)
                client.setEnabled(true)
                assertTrue(vm.dao.provider(provider.id)!!.enabled)
            }
            val target = Target(model,provider)
            val reply = runBlocking { testApi.complete(target,"",listOf(Line(USER,"hello")),true).toList() }
            assertEquals("Nyx test",reply.joinToString("") { it.text })
            assertEquals(15L,reply.mapNotNull { it.tokens }.last())
            runBlocking {
                val targetArt = Target(art, provider)
                val (first, usage) = testApi.draw(targetArt, Drawing("demo", emptyList(), ""), app.pictures)
                try {
                    assertEquals(10L, usage.tokens)
                    val ref = NumberedImage(1, first, "test", 1L, true)
                    val (edited, _) = testApi.draw(targetArt, Drawing("edit", listOf(ref to "subject"), ""), app.pictures)
                    assertTrue(app.pictures.file(edited).length() > 0)
                    app.pictures.file(edited).delete()
                } finally { app.pictures.file(first).delete() }
            }
            rule.onNodeWithText("退出登录").performScrollTo().performClick()
            rule.waitUntil(12000) { client.account == null && vm.models.value.none { it.provider.startsWith(NYX_PREFIX) } }
            runBlocking {
                client.login(user,password,false)
                assertEquals(3,client.refresh())
                assertTrue(client.logout())
            }
        } finally {
            app.api.nyx = old
            if(client.account!=null) runBlocking { client.logout() }
        }
    }
}
