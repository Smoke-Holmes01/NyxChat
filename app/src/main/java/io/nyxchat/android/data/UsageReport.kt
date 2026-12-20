package io.nyxchat.android

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal enum class UsageGroup(val label: String) {
    MODEL("按模型"), PURPOSE("按用途"), DAY("按日"), MONTH("按月");

    fun key(row: Usage, day: LocalDate) = when (this) {
        MODEL -> row.source.ifBlank { "未记录模型" }
        PURPOSE -> when (row.purpose) {
            "chat" -> "聊天"
            "summary" -> "摘要"
            "title" -> "生成标题"
            "ocr" -> "识别文字"
            "tool" -> "工具步骤"
            "memory" -> "记忆整理"
            "drawing" -> "聊天绘图"
            else -> row.purpose.ifBlank { "未记录用途" }
        }
        DAY -> day.toString()
        MONTH -> YearMonth.from(day).toString()
    }
}

internal data class TokenSummary(
    val count: Int,
    val total: BigInteger?,
    val input: BigInteger?,
    val output: BigInteger?,
    val cacheSamples: Int,
    val reused: BigInteger,
    val eligible: BigInteger,
) {
    val hitRate: Double? get() = if (eligible.signum() == 0) null else reused.toDouble() / eligible.toDouble()
    val uncached get() = eligible - reused
}

internal fun List<Usage>.tokenSummary(): TokenSummary {
    var total: BigInteger? = null
    var input: BigInteger? = null
    var output: BigInteger? = null
    var samples = 0
    var reused = BigInteger.ZERO
    var eligible = BigInteger.ZERO
    fun BigInteger?.include(value: Long?) = if (value == null || value < 0) this
        else (this ?: BigInteger.ZERO) + value.toBigInteger()
    for (row in this) {
        total = total.include(row.tokens)
        input = input.include(row.input)
        output = output.include(row.output)
        // A missing cache field is unknown. Do not turn it into a cache miss.
        val prompt = row.input ?: continue
        val hit = row.cached ?: continue
        if (prompt > 0 && hit in 0..prompt) {
            samples++
            reused += hit.toBigInteger()
            eligible += prompt.toBigInteger()
        }
    }
    return TokenSummary(size, total, input, output, samples, reused, eligible)
}

internal data class UsageReport(
    val launches: Int,
    val summary: TokenSummary,
    val groups: List<Pair<String, TokenSummary>>,
    val activity: Map<LocalDate, Int>,
)

internal fun List<Usage>.report(today: LocalDate, zone: ZoneId, days: Int, group: UsageGroup): UsageReport {
    val first = if (days == 0) LocalDate.MIN else today.minusDays(days - 1L)
    val heatStart = today.minusDays(90)
    val activity = mutableMapOf<LocalDate, Int>()
    val selected = mutableListOf<Usage>()
    val buckets = mutableMapOf<String, MutableList<Usage>>()
    var launches = 0
    for (row in this) {
        val day = Instant.ofEpochMilli(row.time).atZone(zone).toLocalDate()
        if (row.purpose == "chat" && day in heatStart..today) activity[day] = (activity[day] ?: 0) + 1
        if (days != 0 && day !in first..today) continue
        if (row.purpose == "launch") {
            launches++
            continue
        }
        selected.add(row)
        buckets.getOrPut(group.key(row, day)) { mutableListOf() }.add(row)
    }
    val groups = buckets.map { it.key to it.value.tokenSummary() }
    val sorted = if (group == UsageGroup.DAY || group == UsageGroup.MONTH) groups.sortedByDescending { it.first }
        else groups.sortedWith(compareByDescending<Pair<String, TokenSummary>> { it.second.total }.thenBy { it.first })
    return UsageReport(launches, selected.tokenSummary(), sorted, activity)
}
