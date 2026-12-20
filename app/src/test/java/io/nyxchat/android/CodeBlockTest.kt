package io.nyxchat.android

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.*
import org.junit.Test

class CodeBlockTest {
    @Test fun scrollingCodeKeepsWideLinesAndContinuousLineNumbers() {
        val wide = "val data = \"" + "a".repeat(5000) + "\""
        val raw = ("val x = 1\r\n".repeat(95) + wide + "\r\nreturn 42\r\n")
        val block = blocks("~~~kotlin\r\n$raw~~~").single()
        val code = highlight(block.display(true))
        val slices = code.readingSlices(wrap = false)
        assertEquals(2, slices.size)
        assertEquals("96  $wide", slices.first().text.lines().last())
        assertEquals("97  return 42", slices.last().text)
        assertEquals(code.text, slices.joinToString("\n") { it.text })
        assertTrue(slices.last().spanStyles.any { slices.last().text.substring(it.start, it.end) == "return" })
        assertTrue(code.readingSlices().all { it.length <= 4096 })
        assertEquals(raw, block.body)
    }

    @Test fun longMessageLayoutsKeepBlankLinesAndStyles() {
        val lines = List(2201) { if (it % 7 == 0) "" else "第 $it 行" }
        val original = lines.joinToString("\r\n")
        val text = buildAnnotatedString {
            append(original)
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), 0, length)
        }
        val slices = text.readingSlices()
        assertTrue(slices.size > 1)
        assertEquals(original, slices.joinToString("\r\n") { it.text })
        assertTrue(slices.all { it.spanStyles.single().end == it.length && it.text.lines().size <= 96 })
        assertEquals(original, text.text)
    }

    @Test fun singleLongLineKeepsEmojiAndCombiningMarksTogether() {
        for (symbol in listOf("🌙", "e\u0301")) {
            val original = "x".repeat(4095) + symbol + "y".repeat(4400)
            val parts = AnnotatedString(original).readingSlices()
            assertEquals(original, parts.joinToString("") { it.text })
            assertTrue(parts[1].text.startsWith(symbol))
        }
    }

    @Test fun nestedFencesKeepOriginalLineEndingsAndWhitespace() {
        val lines = "\tval x = 12  \r\n\r\n```\r\n~~~\r\n"
        val text = "前文\r\n````Kotlin title=test\r\n$lines  ````` \r\n后文"
        val parsed = blocks(text)
        assertEquals(3, parsed.size)
        assertEquals("前文", parsed.first().body)
        assertEquals("后文", parsed.last().body)
        val code = parsed[1]
        assertTrue(code.code)
        assertEquals("code.kt", code.filename())
        assertEquals(lines, code.body)
        assertEquals("1  \tval x = 12  \n2  \n3  ```\n4  ~~~", code.display(true))
        assertEquals(lines.dropLast(2), code.display(false))
    }

    @Test fun alternativeFenceCanBeUnclosedAndNeverSplitsIntoBubbles() {
        val text = "~~~python\n  print('hello')\n\n~~~not-a-closer\nlast"
        assertEquals(listOf(text), text.paragraphs())
        val code = blocks(text).single()
        assertEquals("code.py", code.filename())
        assertEquals(text.substringAfter('\n'), code.body)
        assertFalse(blocks("inline ```x```").single().code)
        assertFalse(blocks("```not`a`language\ntail").single().code)
        assertEquals("code.txt", Block(true, "../../bad", "x").filename())
    }

    @Test fun highlightKeepsLongStringsCommentsAndNumbersIntact() {
        val data = "val x = \"" + "a".repeat(65000) + "\\\"text\"\nreturn 123 // note"
        val styled = highlight(data)
        assertEquals(data, styled.text)
        val spans = styled.spanStyles.map { data.substring(it.start, it.end) }
        assertEquals(listOf("val", "return", "123", "// note"), spans.filter { it.length < 20 })
        assertTrue(spans.any { it.length > 65000 })
    }

    @Test fun exportRejectsMissingForeignAndChangingMessages() {
        val chat = Chat(assistant = "main")
        val message = Message(chat = chat.id, seq = 1, role = USER, body = "text")
        for (row in listOf(message.copy(chat = "foreign"), message.copy(status = RUNNING), message.copy(id = "replaced"))) {
            val frame = HistoryFrame(HistoryVersion(chat.id, "v", 0), emptyList(), listOf(row))
            assertThrows(Problem::class.java) { selectionExport(chat, frame, setOf(message.id), false, false) }
        }
    }
}
