package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test

class TemplateTest {
    @Test fun presetsHaveProtocolPathsAndNoCredentials() {
        val presets = providerTemplates.associateBy { it.name }
        assertEquals(providerTemplates.size, presets.size)
        assertEquals(Protocol.GEMINI, presets.getValue("Google").protocol)
        assertEquals(Protocol.CLAUDE, presets.getValue("Anthropic").protocol)
        for (p in providerTemplates) {
            assertEquals(p.protocol.path, p.chatPath)
            assertTrue(p.encryptedKey.isEmpty())
            assertNotNull(p.name, brandIcon(p.name))
            if (p != azureWeb) assertTrue(p.base.startsWith("https://"))
        }
    }

    @Test fun brandsAndUnicodeInitials() {
        assertEquals(R.drawable.brand_claude, brandIcon("anthropic/claude-3"))
        assertEquals(R.drawable.brand_openai, brandIcon("o4-mini"))
        assertEquals(R.drawable.brand_zhipu, brandIcon("THUDM/GLM-4"))
        assertEquals(R.drawable.brand_gemini, brandIcon("google/gemini-2.5"))
        assertEquals(R.drawable.brand_deepseek, brandIcon("DeepSeek-R1"))
        assertNull(brandIcon("unknown"))
        assertEquals("N", nameInitial(" nyx"))
        assertEquals("测", nameInitial("测试"))
        assertEquals("🌙", nameInitial("🌙夜晚"))
    }
}
