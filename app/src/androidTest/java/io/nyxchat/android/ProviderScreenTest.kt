package io.nyxchat.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ProviderScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun text(label: String): SemanticsNodeInteraction {
        rule.waitUntil(12000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        return rule.onNodeWithText(label)
    }

    @Test fun templateCreatesIndependentCardAndSupportsLocalIcon() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val app = vm.app
        var created: String? = null
        val file = java.io.File(java.io.File(app.cacheDir, "camera").apply { mkdirs() }, uid() + ".png")
        file.outputStream().use {
            android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".capture", file)
        androidx.test.runner.intent.IntentStubberRegistry.load { intent ->
            if (intent.action == android.content.Intent.ACTION_OPEN_DOCUMENT)
                android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, android.content.Intent().setData(uri))
            else null
        }
        try {
            rule.runOnUiThread { vm.page = Page.PROVIDERS }
            text("NyxAI").assertIsDisplayed()
            rule.onNodeWithTag("nyxai").assertDoesNotExist()
            text("Anthropic").performClick()
            text("接口协议 · Claude Messages  ▾").assertIsDisplayed()
            val id = rule.runOnUiThread { vm.providerDraft!!.id }
            created = id
            text("保存").performClick()
            rule.waitUntil(10000) { vm.providers.value.any { it.id == id } }
            val saved = vm.providers.value.single { it.id == id }
            assertEquals(Protocol.CLAUDE, saved.protocol)
            assertEquals("messages", saved.chatPath)
            val local = app.getSharedPreferences("provider-icons", 0)
            text("更换图标").performClick()
            rule.waitUntil(8000) { local.contains(saved.id) }
            val icon = java.io.File(app.noBackupFilesDir, "provider-icons/" + local.getString(saved.id, null))
            assertTrue(icon.isFile)
            text("恢复默认").performClick()
            rule.waitUntil(8000) { !local.contains(saved.id) && !icon.exists() }
            rule.runOnUiThread { vm.navigateBack() }
            rule.waitUntil(8000) { rule.onNodeWithTag("provider-enabled-${saved.id}").isDisplayed() }
        } finally {
            androidx.test.runner.intent.IntentStubberRegistry.reset()
            rule.runOnUiThread { vm.newChat("main") }
            file.delete()
            created?.let { vm.dao.removeProvider(it) }
        }
    }

    @Test fun filterProvidersByAddressModelAndAliasThenToggleOnlyTheMatch() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        val first = Provider(name = "Catalog A", base = "https://one.example.org")
        val second = Provider(name = "Catalog B", base = "https://two.example.org")
        val model = Model(provider = first.id, remote = "demo-remote", alias = "演示模型")
        val other = Model(provider = second.id, remote = "sample-b")
        val global = vm.options.value.global
        try {
            vm.dao.put(first)
            vm.dao.put(second)
            vm.dao.put(model)
            vm.dao.put(other)
            rule.waitUntil(8000) { first in vm.providers.value && other in vm.models.value }
            rule.runOnUiThread { vm.page = Page.PROVIDERS }
            rule.waitUntil(8000) { rule.onAllNodesWithTag("provider-search").fetchSemanticsNodes().isNotEmpty() }
            val search = rule.onNodeWithTag("provider-search")
            for (term in listOf("  CATALOG a ", "one.example", "DEMO-remote", "演示模型")) {
                search.performTextReplacement(term)
                text(first.name).assertIsDisplayed()
                rule.onNodeWithText(second.name).assertDoesNotExist()
            }
            val toggle = rule.onNodeWithTag("provider-enabled-${first.id}")
            toggle.assertIsOn().performClick()
            rule.waitUntil(8000) { first.copy(enabled = false) in vm.providers.value }
            toggle.assertIsOff().performClick()
            rule.waitUntil(8000) { first in vm.providers.value }
            assertEquals(second, vm.dao.provider(second.id))
            assertEquals(model, vm.dao.forProvider(first.id).single())
            assertEquals(global, vm.options.value.global)
            search.performTextReplacement("missing-catalog")
            text("没有匹配的服务商").assertIsDisplayed()
            rule.onNodeWithContentDescription("清除搜索").performClick()
            search.assertTextContains("")
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            rule.waitForIdle()
            for (provider in listOf(first, second)) {
                vm.dao.removeModelsForProvider(provider.id)
                vm.dao.removeProvider(provider.id)
            }
        }
    }

    @Test fun chatGptPlanHasDedicatedEditorAndLoginDisclosure() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val provider = Provider(name = "Plan demo", enabled = false).switchTo(Protocol.CHATGPT)
        vm.dao.put(provider)
        try {
            rule.waitUntil(10000) { vm.providers.value.any { it.id == provider.id } }
            rule.runOnUiThread { vm.openProvider(provider.id) }
            text("尚未授权使用套餐").assertIsDisplayed()
            text("Manage usage").performScrollTo().assertIsDisplayed()
            rule.onAllNodesWithText("API 密钥").assertCountEquals(0)
            rule.onAllNodesWithText("接口路径").assertCountEquals(0)
            text("登录或重新授权").performScrollTo().performClick()
            text("Continue with ChatGPT").performScrollTo().assertIsDisplayed()
            text("关闭").performClick()
            text("高级设置").performClick()
            text("ChatGPT 固定使用 OpenAI 的模型目录与 Responses 接口，按套餐授权。")
            rule.runOnUiThread { vm.navigateBack() }
            text("+ 添加").performClick()
            text("添加 ChatGPT 账号").performScrollTo().performClick()
            text("Continue with ChatGPT").performScrollTo().assertIsDisplayed()
            rule.onAllNodesWithText("关闭").onLast().performClick()
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.dao.removeProvider(provider.id)
        }
    }

    @Test fun vertexDocumentPreviewAndClearLocalKey() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val app = vm.app
        val previous = vm.dao.allProviders().map { it.id }.toSet()
        val raw = sampleVertexCredential()
        val file = java.io.File(java.io.File(app.cacheDir, "camera").apply { mkdirs() }, uid() + ".json")
        file.writeText(raw)
        val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".capture", file)
        val stub = androidx.test.runner.intent.IntentStubber { intent ->
            if (intent.action == android.content.Intent.ACTION_OPEN_DOCUMENT)
                android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, android.content.Intent().setData(uri))
            else null
        }
        androidx.test.runner.intent.IntentStubberRegistry.load(stub)
        try {
            rule.runOnUiThread { vm.openProvider(null) }
            text("接口协议 · Chat Completions  ▾").performClick()
            text("Google Vertex AI").performClick()
            text("导入服务账号 JSON").performScrollTo().assertIsDisplayed().performClick()
            text("核对服务账号")
            text("tester@demo-vertex.iam.gserviceaccount.com")
            assertTrue(vm.dao.allProviders().none { it.protocol == Protocol.VERTEX && "demo-vertex" in it.base })
            text("使用此账号").performClick()
            text("待保存 · tester@demo-vertex.iam.gserviceaccount.com")
            text("保存").performClick()
            rule.waitUntil(10000) { vm.providers.value.any { it.protocol == Protocol.VERTEX && "demo-vertex" in it.base } }
            val saved = vm.providers.value.single { it.protocol == Protocol.VERTEX && "demo-vertex" in it.base }
            assertTrue(saved.enabled)
            assertEquals(raw, Vault.open(saved.encryptedKey, "vertex:${saved.id}"))
            text("清除服务账号并停用").performScrollTo()
            rule.onAllNodes(isToggleable()).onLast().performScrollTo().assertIsDisplayed().performClick()
            text("保存后清除本机凭据")
            text("保存").performClick()
            rule.waitUntil(10000) { vm.dao.provider(saved.id)?.encryptedKey == "" }
            assertFalse(vm.dao.provider(saved.id)!!.enabled)
        } finally {
            androidx.test.runner.intent.IntentStubberRegistry.reset()
            file.delete()
            rule.runOnUiThread { vm.newChat("main") }
            vm.dao.allProviders().filter { it.id !in previous && it.protocol == Protocol.VERTEX && "demo-vertex" in it.base }
                .forEach { vm.engine.deleteProvider(it.id) }
        }
    }

    @Test fun vertexEditorIsSeparateFromApiKeys() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.runOnUiThread { vm.openProvider(null) }
        text("接口协议 · Chat Completions  ▾").performClick()
        text("Google Vertex AI").performClick()
        text("导入服务账号 JSON").performScrollTo().assertIsDisplayed()
        rule.onAllNodesWithText("API 密钥").assertCountEquals(0)
        val enabled = rule.onNodeWithContentDescription("启用服务商")
        enabled.performScrollTo().assertIsOn().performClick()
        enabled.assertIsOff()
        val project = rule.onNode(hasSetTextAction() and hasText("项目 ID 或编号"))
        project.performScrollTo().performTextInput("sample-project")
        project.assertTextContains("sample-project")
        text("保存").performClick()
        rule.waitUntil(10000) { vm.providers.value.any { it.protocol == Protocol.VERTEX && "sample-project" in it.base } }
        val saved = vm.providers.value.single { it.protocol == Protocol.VERTEX && "sample-project" in it.base }
        try {
            assertFalse(saved.enabled)
            assertEquals("", saved.encryptedKey)
            assertEquals("global", saved.vertexLocation().region)
            text("高级设置").performClick()
            text("Vertex AI 使用固定的 Google 接口和服务账号认证。")
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.engine.deleteProvider(saved.id)
            rule.waitUntil(10000) { vm.providers.value.none { it.id == saved.id } }
        }
    }

    @Test fun importReviewShareAndStoreHeaders() {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        val raw = Provider(name = "扫码样例", base = "https://sample.invalid/v1").card(emptyList()).encode()
        rule.runOnUiThread { vm.page = Page.PROVIDERS }
        text("导入").performClick()
        text("从相册识别")
        rule.onNode(hasSetTextAction() and hasText("粘贴配置")).performTextInput(raw)
        text("预览配置").performScrollTo().performClick()
        text("确认导入服务商")
        assertTrue(vm.dao.allProviders().none { it.name == "扫码样例" })
        text("新建并停用").performClick()
        text("高级设置")
        rule.waitUntil(12000) { vm.providers.value.any { it.name == "扫码样例" } }
        val saved = vm.dao.allProviders().single { it.name == "扫码样例" }
        try {
            assertFalse(saved.enabled)
            rule.onNodeWithContentDescription("分享配置").performClick()
            rule.waitUntil(10000) { rule.onAllNodesWithContentDescription("服务商配置二维码").fetchSemanticsNodes().isNotEmpty() }
            text("关闭").performClick()
            text("高级设置").performClick()
            text("自定义请求头").performClick()
            rule.onNode(hasSetTextAction() and hasText("请求头 JSON")).performTextInput("""{"X-Project":"test-header"}""")
            text("保存").performClick()
            rule.waitUntil(12000) { vm.dao.provider(saved.id)?.sealedHeaders != null }
            assertEquals("test-header", providerHeaders(vm.dao.provider(saved.id)!!.headersText())["X-Project"])
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.engine.deleteProvider(saved.id)
            rule.waitUntil(10000) { vm.providers.value.none { it.id == saved.id } }
        }
    }
}
