package io.nyxchat.android

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit, anonymous live read. The fixture never saves, enables or executes a skill. */
class GithubImportTest {
    @Test fun previewPublicTextDirectory() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("github") == "public")
        val api = OpenAI({ error("unexpected attachment access") }) { Options() }
        val skill = runBlocking {
            api.githubSkill("https://github.com/anthropics/skills/tree/main/skills/brand-guidelines")
        }
        assertFalse(skill.enabled)
        assertEquals("brand-guidelines", skill.name)
        assertTrue(skill.description.isNotBlank())
        assertTrue(skill.body.isNotBlank())
        assertTrue(skill.files.getValue("LICENSE.txt").isNotBlank())
        assertEquals(skill, Assistant().skills(listOf(skill)).skills().single())
    }
}
