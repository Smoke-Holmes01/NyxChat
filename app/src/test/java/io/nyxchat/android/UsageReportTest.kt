package io.nyxchat.android

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class UsageReportTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 3, 9)

    private fun row(age: Long, purpose: String = "chat", model: String = "alpha", count: Long = 100) =
        Usage("$age-$purpose", "deleted", model, purpose, count,
            today.minusDays(age).atStartOfDay(zone).toInstant().toEpochMilli(), input = count, output = 0)

    @Test fun localCalendarWindowsAndActivityAreIndependent() {
        val records = listOf(0L, 6, 7, 29, 30, 89, 90, 91).map { row(it) } +
            listOf(row(6, "launch"), row(7, "launch"), row(0, "summary"), row(0, "tool"))
        for ((days, expected) in listOf(7 to 4, 30 to 6, 90 to 8, 0 to 10)) {
            val report = records.report(today, zone, days, UsageGroup.DAY)
            assertEquals(expected, report.summary.count)
            assertEquals(if (days == 7) 1 else 2, report.launches)
            assertEquals(7, report.activity.size)
            assertEquals(1, report.activity[today])
            assertEquals(1, report.activity[today.minusDays(90)])
            assertEquals("2026-03-09", report.groups.first().first)
            assertEquals(3, report.groups.first().second.count)
            assertEquals(expected - 2, report.groups.size)
        }
        val months = records.report(today, zone, 0, UsageGroup.MONTH).groups
        assertEquals(listOf("2026-03", "2026-02", "2025-12"), months.map { it.first })
        assertEquals(listOf(5, 2, 3), months.map { it.second.count })
    }

    @Test fun modelAndPurposeTotalsIncludeAllRecordedCalls() {
        val purposes = listOf("chat", "title", "summary", "memory", "ocr", "drawing", "tool")
        val rows = purposes.map { row(0, it) } + row(2, model = "beta", count = 900)
        val report = rows.report(today, zone, 30, UsageGroup.MODEL)
        assertEquals(listOf("beta", "alpha"), report.groups.map { it.first })
        assertEquals(1600.toBigInteger(), report.summary.input)
        assertEquals(0.toBigInteger(), report.summary.output)
        assertEquals(700.toBigInteger(), report.groups.last().second.total)
        val byUse = rows.report(today, zone, 30, UsageGroup.PURPOSE).groups.toMap()
        assertEquals(setOf("聊天", "生成标题", "摘要", "记忆整理", "识别文字", "聊天绘图", "工具步骤"), byUse.keys)
        assertEquals(2, byUse.getValue("聊天").count)
    }

    @Test fun weightedHitRateExcludesInvalidOrAbsentFieldsAndRetainsZero() {
        val base = row(0)
        val partial = listOf(base, base.copy(cached = -1), base.copy(cached = 101),
            base.copy(input = null, cached = 1), base.copy(input = 0, cached = 0))
        assertNull(partial.tokenSummary().hitRate)
        assertNull(emptyList<Usage>().tokenSummary().input)
        val report = (partial + base.copy(cached = 80) + base.copy(input = 300, cached = 0)).tokenSummary()
        assertEquals(2, report.cacheSamples)
        assertEquals(0.2, report.hitRate!!, 0.00001)
        assertEquals(80.toBigInteger(), report.reused)
        assertEquals(320.toBigInteger(), report.uncached)
        assertEquals(700.toBigInteger(), report.input)
        val huge = base.copy(input = Long.MAX_VALUE, cached = Long.MAX_VALUE)
        assertEquals(1.0, listOf(huge, huge).tokenSummary().hitRate!!, 0.0)
    }
}
