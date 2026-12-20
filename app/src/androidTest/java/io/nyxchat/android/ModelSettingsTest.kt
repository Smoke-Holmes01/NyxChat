package io.nyxchat.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ModelSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val dialog get() = hasAnyAncestor(isDialog())
    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.waitUntil(8000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(matcher).onFirst()
    }
    private fun tap(label: String) = find(hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun button(label: String) = find(dialog and hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun field(label: String) = find(dialog and hasSetTextAction() and hasText(label))
    private fun workspace(): Workspace {
        val vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        return vm
    }

    @Test fun batchFiltersCatalogAndManualSettingsSurviveRefresh() {
        val vm = workspace()
        val dao = vm.dao
        val global = vm.options.value.global
        LocalModel().use { server ->
            val provider = Provider(name = "模型筛选", base = server.base)
            server.catalog = """{"data":[{"id":"pick-one","context_length":4096,"capabilities":{"vision":true}},
                {"id":"pick-two"},{"id":"pick-saved","context_length":8192},{"id":"exclude"}]}"""
            val saved = Model(provider = provider.id, remote = "pick-saved", window = 16000)
            dao.put(provider)
            dao.put(saved)
            try {
                rule.waitUntil(8000) { provider in vm.providers.value && saved in vm.models.value }
                rule.runOnUiThread { vm.openProvider(provider.id) }
                tap("模型列表")
                fun catalog() {
                    find(hasContentDescription("连接与列表")).performSemanticsAction(SemanticsActions.OnClick)
                    find(dialog and hasText("连接成功，共 4 个模型"))
                }
                catalog()
                field("筛选模型 ID").performTextReplacement("PICK-")
                find(dialog and isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
                button("全选筛选结果（2）")
                button("添加已选 2 个模型")
                rule.waitUntil(8000) { vm.models.value.count { it.provider == provider.id } == 3 }
                val rows = dao.forProvider(provider.id)
                assertEquals(setOf("pick-saved", "pick-one", "pick-two"), rows.map { it.remote }.toSet())
                assertEquals(saved.id, rows.single { it.remote == "pick-saved" }.id)
                assertEquals(16000, dao.model(saved.id)?.window)
                val one = rows.single { it.remote == "pick-one" }
                assertEquals(4096, one.window)
                assertEquals(true, one.canSee())
                tap("pick-one")
                field("显示名称（可选）").performTextReplacement("手动配置")
                for (bad in listOf("-1", "64k", "2147483648", "0")) {
                    field("上下文窗口，留空为未知").performTextReplacement(bad)
                    field("上下文窗口，留空为未知").assertTextContains(bad)
                    find(dialog and hasText("上下文窗口请留空", substring = true))
                    button("保存")
                    rule.waitForIdle()
                    field("上下文窗口，留空为未知").assertTextContains(bad)
                    assertEquals(one, dao.model(one.id))
                }
                field("上下文窗口，留空为未知").performTextReplacement("32000")
                button("对话")
                button("JSON 对象")
                button("不支持")
                button("保存")
                rule.waitUntil(8000) { vm.models.value.any { it.id == one.id && it.alias == "手动配置" } }
                catalog()
                button("关闭")
                tap("添加新模型")
                field("模型 ID").performTextReplacement("local-manual")
                button("保存")
                rule.waitUntil(8000) { dao.forProvider(provider.id).size == 4 }
                val configured = dao.model(one.id)!!
                assertEquals(ModelKind.CHAT, configured.kind)
                assertEquals(ReplyFormat.JSON, configured.output)
                assertEquals(false, configured.canSee())
                assertEquals(true, configured.autoVision)
                assertEquals(32000, configured.window)
                assertEquals("手动配置", configured.alias)
                assertTrue(dao.forProvider(provider.id).any { it.remote == "local-manual" })
                assertEquals(2, server.requests.size)
            } finally {
                rule.runOnUiThread { vm.newChat("main") }
                rule.waitForIdle()
                vm.app.edit { it.copy(global = global) }
                vm.engine.deleteProvider(provider.id)
                rule.waitUntil(8000) { provider !in vm.providers.value && vm.options.value.global == global }
            }
        }
    }

    @Test fun editAndRestoreTitleAndOcrPromptsIndependently() {
        val vm = workspace()
        val original = vm.options.value
        rule.runOnUiThread { vm.page = Page.DEFAULT_MODEL }
        try {
            fun save(label: String, value: String?, expected: String) {
                find(hasText(label) and !dialog).performSemanticsAction(SemanticsActions.OnClick)
                if (value == null) button("恢复默认") else field(label).performTextReplacement(value)
                field(label).assertTextContains(expected)
                button("保存")
                rule.waitUntil(8000) { rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
            save("标题提示词", "新标题", "新标题")
            rule.waitUntil(8000) { vm.options.value.titlePrompt == "新标题" }
            save("识别提示词", "图片转写", "图片转写")
            rule.waitUntil(8000) { vm.options.value.ocrPrompt == "图片转写" }
            save("标题提示词", null, TITLE_PROMPT)
            rule.waitUntil(8000) { vm.options.value.titlePrompt == null }
            assertEquals("图片转写", vm.options.value.ocrPrompt)
            save("识别提示词", null, OCR_PROMPT)
            rule.waitUntil(8000) { vm.options.value.ocrPrompt == null }
        } finally {
            rule.runOnUiThread { vm.newChat("main") }
            vm.app.edit { it.copy(titlePrompt = original.titlePrompt, ocrPrompt = original.ocrPrompt) }
            rule.waitUntil(8000) { vm.options.value.let { it.titlePrompt == original.titlePrompt && it.ocrPrompt == original.ocrPrompt } }
        }
    }
}
