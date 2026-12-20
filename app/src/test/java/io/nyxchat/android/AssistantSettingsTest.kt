package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test

class AssistantSettingsTest {
    @Test fun editorAcceptsExplicitZeroAndRejectsInvalidOrOverflowingHistory() {
        val owner = Assistant(name = "  测试  ", tag = "   ", limit = 7)
        assertEquals(owner.copy(name = "测试", tag = null, limit = 0), owner.withEditorValues("0", "", "", ""))
        for (value in listOf("", "-1", "1.5", "4294967297", "abc"))
            assertThrows(Problem::class.java) { owner.withEditorValues(value, "", "", "") }
        val saved = owner.withEditorValues(" 16 ", "2", "0", "256")
        assertEquals(16, saved.limit)
        assertEquals(2.0, saved.temperature!!, 0.0)
        assertEquals(0.0, saved.topP!!, 0.0)
        assertEquals(256, saved.maxTokens)
        for (value in listOf("NaN", "Infinity", "-0.1", "2.1", "x"))
            assertThrows(Problem::class.java) { owner.withEditorValues("7", value, "", "") }
        assertThrows(Problem::class.java) { owner.withEditorValues("7", "", "1.1", "") }
        assertThrows(Problem::class.java) { owner.withEditorValues("7", "", "", "0") }
    }

    @Test fun customTagsAndPromptSearchAreCombinedWithoutConfusingAll() {
        val a = Assistant(name = "Review", prompt = "代码审查")
        val b = Assistant(name = "读书", prompt = "review", tag = "书单")
        val c = Assistant(name = "另一个", tag = "全部")
        val owners = listOf(a,b,c)
        assertEquals(listOf(a,b), owners.findAssistants(" REVIEW ", null))
        assertEquals(listOf(a), owners.findAssistants("review", "编程"))
        assertEquals(listOf(b), owners.findAssistants("review", "书单"))
        assertEquals(listOf(c), owners.findAssistants("", "全部"))
        assertEquals(owners, owners.findAssistants("", null))
    }
}
