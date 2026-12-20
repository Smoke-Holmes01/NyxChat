package io.nyxchat.android

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.*
import org.junit.Test

class ReadingTest {
    @Test fun paragraphsNeverBreakCodeOrMathAndAreBounded() {
        assertEquals(listOf("A\nB", "C", "D"), "A\nB\n\nC\r\n  \r\nD".paragraphs())
        for (text in listOf("代码\n\n```js\n1\n\n2\n```", "公式\n\n\\[a+b\\]"))
            assertEquals(listOf(text), text.paragraphs())
        val many = List(1000) { "行$it" }.joinToString("\n\n")
        assertEquals(80, many.paragraphs().size)
        assertEquals(many, many.paragraphs().joinToString("\n\n"))
    }

    @Test fun quotedWordsKeepTheirOriginalText() {
        val sample = AnnotatedString("这是“第一段”和「第二段」以及 \"English\"")
        assertSame(sample, sample.markQuotes(false))
        val styled = sample.markQuotes(true)
        assertEquals(sample.text, styled.text)
        assertEquals(3, styled.spanStyles.size)
    }
}
