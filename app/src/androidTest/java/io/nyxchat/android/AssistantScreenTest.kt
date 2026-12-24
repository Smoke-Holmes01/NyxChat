package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AssistantScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private lateinit var vm: Workspace
    private val dao get() = vm.dao
    private val dialog get() = hasAnyAncestor(isDialog())
    private fun find(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        rule.waitUntil(8000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return rule.onAllNodes(matcher).onFirst()
    }
    private fun tap(label: String) = find(hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun button(label: String) = find(dialog and hasText(label)).performSemanticsAction(SemanticsActions.OnClick)
    private fun field(label: String) = find(dialog and hasSetTextAction() and hasText(label))
    private fun input(label: String, value: String) = field(label).performTextReplacement(value)
    private fun search(value: String) = find(hasTestTag("assistant-search")).performTextReplacement(value)
    private fun menu(owner: Assistant) {
        val matcher = hasTestTag("assistant-menu-${owner.id}")
        find(hasTestTag("assistant-list")).performScrollToNode(matcher)
        find(matcher).performSemanticsAction(SemanticsActions.OnClick)
    }
    private fun setup() {
        vm = rule.runOnUiThread { ViewModelProvider(rule.activity)[Workspace::class.java] }
        rule.waitUntil(10000) { vm.engine.ready.value }
        rule.runOnUiThread { vm.page = Page.ASSISTANTS }
        find(hasTestTag("assistant-search"))
    }
    private fun cleanup() {
        rule.runOnUiThread { vm.newChat("main") }
        rule.waitForIdle()
    }

    @Test fun drawingOverrideOnlyEnablesCompatibleProviders() {
        setup()
        val good = Provider(name = "兼容样例")
        val wrong = Provider(name = "协议样例").switchTo(Protocol.CLAUDE)
        val off = Provider(name = "停用样例", enabled = false)
        val providers = listOf(good, wrong, off)
        val art = Model(provider = good.id, remote = "demo-drawing", kind = ModelKind.IMAGE)
        val chatOnly = Model(provider = good.id, remote = "demo-chat", kind = ModelKind.CHAT)
        val excluded = listOf(chatOnly, art.copy(id = uid(), provider = off.id, remote = "off-image"),
            art.copy(id = uid(), provider = wrong.id, remote = "other-image"))
        val owner = Assistant(name = "选择绘图")
        val original = vm.options.value.imageModel
        try {
            providers.forEach { dao.put(it) }
            (excluded + art).forEach { dao.put(it) }
            dao.put(owner)
            rule.waitUntil(8000) { owner in vm.assistants.value && art in vm.models.value }
            rule.runOnUiThread { vm.openAssistant(owner.id) }
            tap("基础设置")
            find(dialog and isToggleable()).assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
            button("跟随全局生图模型")
            find(hasText("选择模型"))
            find(hasSetTextAction() and hasText("筛选服务商或模型…")).performTextReplacement("样例")
            find(hasText(art.remote))
            var query = "样例"
            for (item in excluded) {
                find(hasSetTextAction() and hasText(query)).performTextReplacement(item.remote)
                find(hasText(item.remote) and !hasSetTextAction()).assertIsNotEnabled()
                query = item.remote
            }
            find(hasSetTextAction() and hasText(query)).performTextReplacement(art.remote)
            find(hasText(art.remote) and !hasSetTextAction()).performSemanticsAction(SemanticsActions.OnClick)
            find(dialog and hasText("兼容样例 · demo-drawing"))
            button("保存")
            rule.waitUntil(8000) { dao.assistant(owner.id)?.imageModel == art.id }
            assertEquals(true, dao.assistant(owner.id)?.drawing)
            assertEquals(original, vm.options.value.imageModel)
        } finally {
            cleanup()
            dao.removeAssistant(owner.id)
            providers.forEach { dao.removeModelsForProvider(it.id); dao.removeProvider(it.id) }
        }
    }

    @Test fun tagSearchCopyPrivateNotesAndDeleteWithDraftTransfer() {
        setup()
        val source = Assistant(name = "资料助手", tag = "文献", prompt = "Review papers", memory = "private")
        val other = Assistant(name = "Review other", tag = "写作")
        val note = Memory(owner = source.id, title = "偏好", summary = "先看摘要")
        val handoff = uid()
        var copied: Assistant? = null
        try {
            dao.put(source)
            dao.put(other)
            dao.put(note)
            search(" REVIEW ")
            find(hasText(source.name))
            find(hasText(other.name))
            find(hasText("文献") and !hasAnyAncestor(hasTestTag("assistant-list"))).performScrollTo().performClick()
            rule.waitUntil(8000) { rule.onAllNodesWithText(other.name).fetchSemanticsNodes().isEmpty() }
            search("不存在")
            find(hasText("没有匹配的助手"))
            tap("清除筛选")
            search(source.name)
            menu(source)
            tap("复制助手")
            input("名称", "独立副本")
            rule.onAllNodes(dialog and hasSetTextAction() and hasText("系统提示词")).assertCountEquals(0)
            find(dialog and isToggleable()).performSemanticsAction(SemanticsActions.OnClick)
            button("保存")
            rule.waitUntil(8000) { vm.assistants.value.any { it.name == "独立副本" } }
            val copy = vm.assistants.value.single { it.name == "独立副本" }
            copied = copy
            assertNull(copy.memory)
            assertEquals(source.prompt, copy.prompt)
            assertEquals(note.title, dao.library(copy.id).single().title)
            assertNotEquals(note.id, dao.library(copy.id).single().id)
            dao.put(Chat(id = handoff, assistant = copy.id, draft = "本地草稿"))
            search(copy.name)
            menu(copy)
            tap("删除助手")
            button("取消")
            assertEquals(copy, dao.assistant(copy.id))
            menu(copy)
            tap("删除助手")
            button("删除")
            rule.waitUntil(8000) { dao.assistant(copy.id) == null }
            assertEquals("main", dao.chat(handoff)!!.assistant)
            assertEquals("本地草稿", dao.chat(handoff)!!.draft)
            assertTrue(dao.library(copy.id).isEmpty())
            assertEquals(note, dao.library(source.id).single())
            assertEquals(source, dao.assistant(source.id))
        } finally {
            cleanup()
            dao.removeChat(handoff)
            listOfNotNull(source, other, copied).forEach { dao.removePrivate(it.id); dao.removeAssistant(it.id) }
        }
    }

    @Test fun createConfigureAndReplacePortraitWithoutLosingHistoryLimit() {
        setup()
        val name = "头像助手" + uid().take(6)
        val app = vm.app
        val inputFile = File.createTempFile("source-", ".jpg", File(app.cacheDir, "work-share").apply { mkdirs() })
        fun photo(width: Int) {
            val bitmap = Bitmap.createBitmap(width, 36, Bitmap.Config.ARGB_8888)
            inputFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
            bitmap.recycle()
        }
        photo(50)
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", inputFile)
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) Instrumentation.ActivityResult(Activity.RESULT_OK,
                    Intent().setData(uri)) else null
        }
        val files = mutableSetOf<String>()
        instrument.addMonitor(monitor)
        try {
            find(hasContentDescription("新建助手")).performClick()
            input("名称", name)
            input("分类标签（可选）", "审稿")
            rule.onAllNodes(dialog and hasText("头像文字或表情")).assertCountEquals(0)
            button("选择图片")
            find(dialog and hasText("移除"))
            input("历史条数，0 为不限", "-5")
            button("保存")
            find(hasText("历史条数需为非负整数"))
            assertTrue(vm.assistants.value.none { it.name == name })
            input("历史条数，0 为不限", "4")
            input("随机性 temperature（0–2）", "0.4")
            input("采样范围 top_p（0–1）", "0.8")
            input("最大输出 Token（正整数）", "256")
            button("保存")
            rule.waitUntil(8000) { vm.assistants.value.any { it.name == name } }
            val original = vm.assistants.value.single { it.name == name }
            val originalPhoto = original.portrait!!
            files.add(originalPhoto)
            assertEquals(50, BitmapFactory.decodeFile(app.pictures.file(originalPhoto).path).width)
            assertEquals(4, original.limit)
            assertEquals(0.4, original.temperature!!, 0.0)
            assertEquals(0.8, original.topP!!, 0.0)
            assertEquals(256, original.maxTokens)
            search(name)
            find(hasText(name) and hasAnyAncestor(hasTestTag("assistant-list"))).performSemanticsAction(SemanticsActions.OnClick)
            tap("基础设置")
            rule.onAllNodes(dialog and hasText("头像图片链接")).assertCountEquals(0)
            button("移除")
            photo(88)
            button("选择图片")
            find(dialog and hasText("移除"))
            button("保存")
            rule.waitUntil(10000) { dao.assistant(original.id)?.portrait != originalPhoto }
            val edited = dao.assistant(original.id)!!
            val replacement = edited.portrait!!
            files.add(replacement)
            assertEquals(88, BitmapFactory.decodeFile(app.pictures.file(replacement).path).width)
            assertEquals(original.copy(portrait = replacement), edited)
            tap("系统提示词")
            find(hasTestTag("assistant-prompt")).performTextReplacement("第一行\n第二行")
            button("保存")
            rule.waitUntil(8000) { dao.assistant(original.id)?.prompt == "第一行\n第二行" }
        } finally {
            instrument.removeMonitor(monitor)
            cleanup()
            inputFile.delete()
            dao.allAssistants().filter { it.name == name }.forEach { it.portrait?.let(files::add); dao.removeAssistant(it.id) }
            files.forEach { app.pictures.file(it).delete() }
        }
    }
}
