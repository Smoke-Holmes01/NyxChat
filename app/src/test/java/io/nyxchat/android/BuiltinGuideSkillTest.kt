package io.nyxchat.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class BuiltinGuideSkillTest {
    @After fun restoreDefaults() {
        BuiltinSkills.setEnabled(null, "test-assistant-a", NYX_GUIDE_SKILL_ID, true)
        BuiltinSkills.setEnabled(null, "test-assistant-b", NYX_GUIDE_SKILL_ID, true)
    }

    @Test fun loadsNyxChatGuideWithAllReferenceChapters() {
        val all = BuiltinSkills.all(null)
        val guide = all.firstOrNull { it.id == NYX_GUIDE_SKILL_ID }
        assertNotNull("Expected built-in nyx-chat-guide skill to load from assets", guide)
        guide!!
        guide.validate()

        val expectedFiles = setOf(
            "references/drawing-and-media.md",
            "references/providers-and-models.md",
            "references/tools-mcp-terminal.md",
            "references/backup-and-settings.md",
        )
        assertEquals(expectedFiles, guide.files.keys)

        val firstPage = guide.read(buildJsonObject {})
        assertFalse("Main SKILL.md should fit in a single excerpt page without pagination", "后续内容请从 offset=" in firstPage)
        assertTrue(
            "Main manual must cover image generation troubleshooting",
            "生图" in firstPage && "默认生图模型" in firstPage && "聊天绘图" in firstPage,
        )

        val drawingChapter = guide.read(buildJsonObject { put("path", "references/drawing-and-media.md") })
        assertTrue("Drawing reference chapter must load cleanly", "参考图" in drawingChapter || "绘图" in drawingChapter)
    }

    @Test fun perAssistantToggleAndUserSkillShadowing() {
        val ownerA = Assistant(id = "test-assistant-a", name = "助手A")
        val ownerB = Assistant(id = "test-assistant-b", name = "助手B")

        assertEquals(1, BuiltinSkills.effectiveFor(null, ownerA).size)
        assertEquals(1, BuiltinSkills.effectiveFor(null, ownerB).size)

        BuiltinSkills.setEnabled(null, ownerA.id, NYX_GUIDE_SKILL_ID, false)
        assertTrue(BuiltinSkills.effectiveFor(null, ownerA).isEmpty())
        assertEquals(1, BuiltinSkills.effectiveFor(null, ownerB).size)

        BuiltinSkills.setEnabled(null, ownerA.id, NYX_GUIDE_SKILL_ID, true)
        val customOverride = SkillPack(
            name = "nyx-chat-guide",
            description = "用户自定义覆盖版本",
            body = "自定义内容",
            id = NYX_GUIDE_SKILL_ID,
        )
        val shadowedOwner = ownerA.copy(skillsJson = Json.encodeToString(listOf(customOverride)))
        assertTrue(
            "User-defined skill with same ID/name should shadow built-in skill",
            BuiltinSkills.effectiveFor(null, shadowedOwner).isEmpty(),
        )
    }

    @Test fun modelToolCapabilityFilterSkipsUnsupportedSyntheticModels() {
        val stdProvider = Provider(name = "OpenAI", base = "https://api.openai.com/v1")
        val nyxProvider = Provider(id = "nyxai-main", name = "NyxAI · 官方")
        val geminiProvider = Provider(name = "Gemini").switchTo(Protocol.GEMINI)

        assertTrue(Model(provider = stdProvider.id, remote = "gpt-4.1").supportsToolsForBuiltin(stdProvider, null))
        assertTrue(Model(provider = stdProvider.id, remote = "claude-sonnet-4-5").supportsToolsForBuiltin(stdProvider, null))
        assertTrue(Model(provider = stdProvider.id, remote = "deepseek-chat").supportsToolsForBuiltin(stdProvider, null))
        assertTrue(Model(provider = nyxProvider.id, remote = "custom-nyx-model").supportsToolsForBuiltin(nyxProvider, null))
        assertTrue(Model(provider = stdProvider.id, remote = "local-llm", tools = true).supportsToolsForBuiltin(stdProvider, null))

        assertFalse(Model(provider = stdProvider.id, remote = "gpt-4.1", tools = false).supportsToolsForBuiltin(stdProvider, null))
        assertFalse(Model(provider = stdProvider.id, remote = "gpt-image-1", kind = ModelKind.IMAGE).supportsToolsForBuiltin(stdProvider, null))
        assertFalse(Model(provider = geminiProvider.id, remote = "gemini-2.5-flash").supportsToolsForBuiltin(geminiProvider, WebMode.NATIVE))
        assertFalse(Model(provider = stdProvider.id, remote = "test-vision").supportsToolsForBuiltin(stdProvider, null))
    }
}
