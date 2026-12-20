package io.nyxchat.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test

class ExtensionScreenTest : LocalToolFixture() {
    private var original = listOf<Assistant>()
    @org.junit.Before fun rememberLibrary() {
        original = dao.allAssistants().filter { it.id != owner.id }
    }
    @org.junit.After fun restoreLibrary() {
        original.forEach { a ->
            dao.assistant(a.id)?.let { dao.put(it.copy(skillsJson = a.skillsJson, mcp = a.mcp)) }
        }
    }

    @Test fun assistantCardsOnlyChangeOwnSwitches() {
        val skill = SkillPack("摘要", "生成摘要", "简明扼要")
        val server = McpServer("文档", "https://example.org/mcp", enabled = false)
        dao.put(dao.assistant("main")!!.skills(listOf(skill)).servers(listOf(server)))
        rule.runOnUiThread { vm.openTools(owner.id, picking = true) }
        find(hasText("摘要") and isToggleable()).performClick()
        find(hasText("文档") and isToggleable()).performClick()
        rule.waitUntil(6000) { current().skills().single().enabled && current().servers().single().enabled }
        rule.onNodeWithText("新建").assertDoesNotExist()
        rule.onNodeWithText("导入").assertDoesNotExist()
        val main = dao.assistant("main")!!
        assertFalse(main.skills().single().enabled)
        assertFalse(main.servers().single().enabled)
        vm.app.db.runInTransaction { dao.publishExtensions(main.skills(listOf(skill.copy(description = "新版摘要")))) }
        find(hasText("新版摘要"))
        assertTrue(current().skills().single().enabled)
    }

    private fun openExtensions() {
        rule.runOnUiThread { vm.openTools(owner.id) }
        find(hasText("本地工具"))
    }
    private fun press(text: String) = find(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
    private fun toggle(text: String) = find(isToggleable() and hasContentDescription(text))
        .performSemanticsAction(SemanticsActions.OnClick)
    private fun current() = dao.assistant(owner.id)!!
    private fun tools() = current().servers().first().tools

    @Test fun batchImportDiscoverFilterAndResetPermissionOnChange() {
        openExtensions()
        press("MCP")
        press("导入")
        field("粘贴配置").performTextReplacement("""{"mcpServers":{"本地":{"url":"${server.base}/mcp","headers":{"X-Project":"test-header"}},"旧服务":{"url":"https://example.org/sse","type":"sse"}}}""")
        button("添加")
        find(hasText("旧服务"))
        assertTrue(current().servers().last().legacy)
        assertFalse("test-header" in current().mcp!!)
        assertTrue(server.requests.isEmpty())
        press("获取工具")
        find(hasText("列出样本"))
        assertEquals(3, server.headerCount)
        assertTrue(current().catalog().isEmpty())
        val filter = find(hasText("搜索 本地 的工具") and hasSetTextAction())
        filter.performTextReplacement("未知")
        find(hasText("没有匹配的工具"))
        filter.performTextReplacement(" 样本 ")
        find(hasText("清除筛选 · 1/2"))
        rule.onNodeWithText("other").assertDoesNotExist()
        toggle("sample")
        rule.waitUntil(5000) { tools().first().enabled }
        find(hasText("每次批准"))
        assertTrue(current().catalog().single().tool.approve)
        toggle("每次批准")
        button("取消")
        assertTrue(tools().first().approve)
        toggle("每次批准")
        find(dialog and hasText("参数定义"))
        button("允许此工具")
        rule.waitUntil(8000) { !tools().first().approve }
        press("清除筛选 · 1/2")
        press("获取工具")
        rule.waitUntil(8000) { server.headerCount == 6 }
        find(hasText("获取工具") and isEnabled())
        find(hasText("other"))
        assertFalse(tools().first().approve)
        server.toolDescription = "修改样本"
        press("获取工具")
        find(hasText("修改样本"))
        assertTrue(tools().first().approve)
        assertTrue(current().catalog().isEmpty())
        val shared = dao.assistant("main")!!
        assertEquals(current().servers().map { it.copy(enabled = false) }, shared.servers())
        assertTrue(shared.catalog().isEmpty())
    }

    @Test fun manuallyCreatedSkillStaysWithItsAssistant() {
        openExtensions()
        press("Skill")
        press("新建")
        field("名称").performTextReplacement("流程")
        field("简介").performTextReplacement("说明")
        field("SKILL.md 正文").performTextReplacement("先询问")
        button("保存")
        find(hasText("流程"))
        toggle("流程")
        rule.waitUntil(8000) { current().skills().single().enabled }
        press("编辑 · 0 个附件")
        field("名称").performTextReplacement("不应串到另一个助手")
        rule.runOnUiThread { vm.toolOwner = "main" }
        find(hasText("技能包 ·", substring = true))
        rule.onNodeWithText("编辑技能包").assertDoesNotExist()
        assertEquals(current().skills().single().copy(enabled = false), dao.assistant("main")!!.skills().single())
        assertEquals("流程", current().skills().single().name)
    }

    @Test fun buildPasteEditAndSearchByAttachment() {
        openExtensions()
        press("Skill")
        press("内置编写助手")
        field("名称").assertTextContains("skill-author")
        toggle("为此助手启用")
        button("保存")
        find(hasText("skill-author"))
        assertTrue(current().skills().single().enabled)
        press("粘贴")
        field("内容").performTextReplacement("---\nname: guide\ndescription: 样例手册\n---\n按顺序检查")
        button("读取预览")
        field("SKILL.md 正文").assertTextContains("按顺序检查")
        button("添加附属文件")
        field("相对路径").performTextReplacement("../oops")
        field("文本内容").performTextReplacement("记录")
        button("保存")
        find(hasText("请使用有效的相对路径，不能覆盖 SKILL.md"))
        field("相对路径").performTextReplacement("ref/Demo.md")
        button("保存")
        find(hasText("ref/Demo.md"))
        button("保存")
        find(hasText("guide"))
        assertFalse(current().skills().last().enabled)
        val search = find(hasText("搜索技能") and hasSetTextAction())
        search.performTextReplacement(" demo.MD ")
        find(hasText("清除搜索 · 1/2"))
        rule.onNodeWithText("skill-author").assertDoesNotExist()
        press("编辑 · 1 个附件")
        field("简介").performTextReplacement("新说明")
        button("ref/Demo.md")
        field("相对路径").performTextReplacement("ref/Other.md")
        button("保存")
        find(hasText("ref/Other.md"))
        button("保存")
        find(hasText("没有匹配的技能"))
        assertEquals(mapOf("ref/Other.md" to "记录"), current().skills().last().files)
        search.performTextReplacement("新说明")
        press("删除")
        button("取消")
        assertEquals(2, current().skills().size)
        press("删除")
        button("删除")
        rule.waitUntil(8000) { current().skills().size == 1 }
    }

    @Test fun pickerPreviewsZipBeforeSavingAndEditingCannotRestoreDeletedSkills() {
        val app = vm.app
        val file = File.createTempFile("skill-", ".zip", File(app.cacheDir, "work-share").apply { mkdirs() })
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uri = FileProvider.getUriForFile(app, app.packageName + ".capture", file)
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) Instrumentation.ActivityResult(
                    Activity.RESULT_OK, Intent().setData(uri)) else null
        }
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((path, text) in mapOf("SKILL.md" to "---\nname: ZipSkill\ndescription: 示例\n---\n导入预览", "ref/a" to "资料")) {
                    zip.putNextEntry(ZipEntry("zip/$path"))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            instrumentation.addMonitor(monitor)
            openExtensions()
            press("Skill")
            press("导入文件或 ZIP")
            field("SKILL.md 正文").assertTextContains("导入预览")
            assertTrue(current().skills().isEmpty())
            button("保存")
            find(hasText("ZipSkill"))
            assertFalse(current().skills().single().enabled)
            assertEquals("资料", current().skills().single().files["ref/a"])
            press("编辑 · 1 个附件")
            field("名称").performTextReplacement("新名称")
            dao.put(current().skills(emptyList()))
            find(hasText("技能包 · 已启用 0/0", substring = true))
            button("保存")
            find(hasText("技能已更新或删除，请重新打开"))
            assertTrue(current().skills().isEmpty())
            button("取消")
        } finally {
            instrumentation.removeMonitor(monitor)
            file.delete()
        }
    }

    @Test fun confirmOnlyThePreviewedAttachmentPage() {
        val skill = SkillPack("手册", "样例", "未请求的正文",
            mapOf("refs/demo.md" to "前缀仅本次发送", "other" to "不可见附件"), true, "demo")
        dao.put(owner.skills(listOf(skill)))
        server.skillArgs = """{"path":"refs/demo.md","offset":2}"""
        fun ask() {
            vm.engine.send(dao.chat(chat.id)!!, vm.options.value, "skill-test")
            find(dialog and hasText("refs/demo.md · 起始位置 2"))
            find(dialog and hasText("仅本次发送"))
            assertTrue(server.requests.none { "仅本次发送" in it })
        }
        ask()
        button("拒绝调用")
        button("确认拒绝")
        assertFalse("仅本次发送" in result("已拒绝").output)
        ask()
        button("仅批准这一次")
        assertEquals("仅本次发送", result().output)
        assertTrue("仅本次发送" in server.requests.last())
        assertTrue(server.requests.none { "前缀" in it || "不可见附件" in it || "未请求的正文" in it })
    }
}
