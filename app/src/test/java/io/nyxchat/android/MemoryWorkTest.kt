package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MemoryWorkTest {
    @Test fun pendingTurnsAreBoundedAndUnrelatedTurnsNeverEnterPrompt() {
        val user = Message(chat = "c", seq = 1, role = USER, body = "x".repeat(2700), pictures = "test.jpg")
        val reply = Message(chat = "c", seq = 2, role = BOT, body = "a".repeat(1800), thought = "private reasoning")
        val other = user.copy(seq = 3, body = "unrelated")
        val data = memoryLines(listOf(user,reply,other), listOf(reply),
            listOf(Memory(owner = "b", title = "title only", detail = "private detail"))).last().text
        val obj = Json.parseToJsonElement(data).jsonObject
        val turn = obj.array("turns")!!.single().jsonObject
        assertEquals(1800, turn.string("question")!!.length)
        assertEquals(1200, turn.string("answer")!!.length)
        assertTrue("title only" in data)
        assertTrue(listOf("private reasoning","unrelated","test.jpg","private detail").none { it in data })
    }

    @Test fun organizerCannotOverwriteMoveOrDelete() {
        val known = listOf(Memory(owner = "main", title = "保留"))
        val result = memoryUpdates("""[{"title":"保留","summary":"rewrite"},{"title":"新","summary":"s","category":"话题"},{"title":"新","summary":"dup"}]""","main",known)
        assertEquals("新", result.single().title)
        assertEquals("main", result.single().owner)
        for (raw in listOf("bad", """[{"title":"a","owner":"b","summary":"s"}]""",
            """[{"action":"delete","title":"保留"}]""", """[{"title":"a","summary":"s","category":"unknown"}]"""))
            assertThrows(Problem::class.java) { memoryUpdates(raw, "main", known) }
    }

    @Test fun timeHintRequiresGapAndExplicitOptIn() {
        val input = listOf(Line(USER, "time"))
        val now = 1800000000000L
        assertEquals(input, input.withTimeHint(false, now - 30000000, now))
        assertEquals(input, input.withTimeHint(true, null, now))
        assertEquals(input, input.withTimeHint(true, now - 60000, now))
        assertEquals("system", input.withTimeHint(true, now - 21600000, now).first().role)
    }
}
