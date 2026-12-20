package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    @Test fun everySubstringHitsItsDocument() {
        val body = "My项目📌测试/[]%_ AND *"
        val document = searchTerms(body, "附加文本AbC").split(' ').toSet()
        for (start in body.indices) for (end in start + 1..body.length) {
            val query = searchQuery(body.substring(start, end).lowercase())
            assertTrue(query, document.containsAll(query.split(' ')))
        }
        assertTrue(document.containsAll(searchQuery("本aBc").split(' ')))
        assertEquals("", searchQuery(""))
        assertEquals(12, searchQuery("0123456789abcdefghij".repeat(50)).split(' ').size)
    }

    @Test fun mapPreviewIncludesPastedText() {
        val msg = Message(chat = "a", seq = 1, role = USER, body = "hi", pasted = "甲".repeat(500) + "目标\n目标")
        assertEquals("…" + "甲".repeat(16) + "目标 目标", msg.hitPreview("目标"))
        assertEquals("hi", msg.hitPreview("HI"))
        val emoji = msg.copy(body = "📌".repeat(25) + "hit" + "📌".repeat(110))
        assertEquals("…" + "📌".repeat(16) + "hit" + "📌".repeat(101), emoji.hitPreview("hit"))
    }

    @Test fun localDatesCrossYearAndTimeZones() {
        val instant = java.time.Instant.parse("2025-12-31T17:15:00Z").toEpochMilli()
        val today = java.time.LocalDate.of(2026, 1, 1)
        assertEquals("今天", dayGroupLabel(instant, today, java.time.ZoneId.of("Asia/Shanghai")))
        assertEquals("昨天", dayGroupLabel(instant, today, java.time.ZoneId.of("America/Los_Angeles")))
        assertEquals("更早", dayGroupLabel(instant, today.plusDays(1), java.time.ZoneOffset.UTC))
    }
}
