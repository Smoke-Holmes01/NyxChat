package io.nyxchat.android

import java.time.OffsetDateTime
import java.time.DateTimeException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class LocalTool(val title: String, val description: String, vararg val fields: Pair<String,String>) {
    TIME("日期与时间", "读取设备当前日期、时间、星期和时区"),
    ASK("补充提问", "让用户逐一回答需要澄清的问题，最多 6 个", "questions" to "strings"),
    CALCULATE("JavaScript 计算", "在隔离环境计算 JavaScript 表达式，返回 JSON 结果，无浏览器和网络", "expression" to "string"),
    CHART("绘制图表", "在会话显示折线、柱状或散点图。kind 取 line/bar/scatter，x 和 y 为等长数字数组，2 至 80 个点",
        "kind" to "string", "title" to "string", "x" to "numbers", "y" to "numbers"),
    READ_CLIP("读取剪贴板", "请求用户预览并分享剪贴板纯文本，最多 4000 字，用户可删改或拒绝"),
    WRITE_CLIP("写入剪贴板", "用指定的纯文本替换剪贴板", "text" to "string"),
    EVENTS("查询日历", "读取从现在起 days 天内最多 20 项日历事件的时间和标题，days 为 1 至 31", "days" to "integer"),
    CREATE_EVENT("新建日程", "打开系统日历由用户确认保存。start 为含时区偏移的 ISO 8601 时间，minutes 为时长",
        "title" to "string", "start" to "string", "minutes" to "integer"),
    USAGE("应用使用时间", "查询过去 days 天使用时间最多的 20 个应用的包名和前台分钟数，days 为 1 至 7", "days" to "integer");

    val id get() = "nyx_" + name.lowercase()
    fun spec() = ToolSpec(id, description, buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            for ((field, kind) in fields) putJsonObject(field) {
                if (kind == "numbers" || kind == "strings") {
                    put("type", "array")
                    putJsonObject("items") { put("type", if (kind == "numbers") "number" else "string") }
                } else put("type", kind)
            }
        }
        if (fields.isNotEmpty()) putJsonArray("required") { fields.forEach { add(it.first) } }
    })
}

fun Assistant.localTools(): Set<LocalTool> = enabledTools?.let { Json.decodeFromString<Set<LocalTool>>(it) }.orEmpty()
fun Assistant.withTools(tools: Set<LocalTool>) = copy(enabledTools = tools.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) })

@Serializable
data class ToolStep(
    val name: String,
    val title: String,
    val input: String,
    val status: String,
    val output: String = "",
    val callId: String = "",
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val textOffset: Int = 0,
    val thoughtSegment: String? = null,
    val thoughtDurationMs: Long? = null,
)
internal const val TOOL_OUTPUT_LIMIT = 8000
private const val PARTIAL_RESULT = "【工具结果过长，仅保留开头片段，末尾已省略】\n"

// Keep the model and the saved transcript in agreement, including the notice.
// A prefix prevents truncated JSON from looking like a complete structured result.
internal fun String.toolOutput(): String {
    if (length <= TOOL_OUTPUT_LIMIT) return this
    var end = TOOL_OUTPUT_LIMIT - PARTIAL_RESULT.length
    if (this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end--
    return PARTIAL_RESULT + substring(0, end)
}

fun Message.steps(): List<ToolStep> = trace?.let { Json.decodeFromString<List<ToolStep>>(it) }.orEmpty()

data class Approval(val token: String, val chatId: String, val requestId: String, val model: String, val title: String,
    val call: Invocation, val questions: List<String> = emptyList(), val drawing: Drawing? = null,
    val excerpt: SkillExcerpt? = null)
data class Answer(val approved: Boolean, val reason: String = "", val values: List<String> = emptyList(),
    val clipboardText: String? = null)

internal const val CLIP_LIMIT = 4000

internal fun Answer.reviewedClip(): String =
    clipboardText?.takeIf { approved && it.isNotBlank() && it.length <= CLIP_LIMIT }
        ?: throw Problem("请先在本机预览，并确认要发送的文字")

internal fun JsonObject.textArgument(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
        ?: throw Problem("请检查文本参数 $key")

internal fun JsonObject.intArgument(key: String, range: IntRange): Int =
    (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in range }
        ?: throw Problem("参数 $key 需要是 ${range.first} 至 ${range.last} 的整数")

internal data class CalendarDraft(val title: String, val start: Long, val end: Long)

internal fun JsonObject.calendarDraft(): CalendarDraft {
    val title = textArgument("title")
    val minutes = intArgument("minutes", 1..10080)
    val message = "日程开始时间需包含有效日期、时间和时区偏移"
    return try {
        val start = OffsetDateTime.parse(textArgument("start")).toInstant().toEpochMilli()
        CalendarDraft(title, start, Math.addExact(start, minutes * 60000L))
    } catch (_: DateTimeException) { throw Problem(message) }
    catch (_: ArithmeticException) { throw Problem(message) }
}

// Validate the exact payload before asking for any device permission or approval.
internal fun LocalTool.validate(call: Invocation) {
    if (id != call.name) throw Problem("工具名称不符")
    when (this) {
        LocalTool.ASK -> call.questions()
        LocalTool.CHART -> call.args.chartData()
        LocalTool.CALCULATE -> call.args.textArgument("expression")
        LocalTool.WRITE_CLIP -> call.args.textArgument("text")
        LocalTool.EVENTS -> call.args.intArgument("days", 1..31)
        LocalTool.USAGE -> call.args.intArgument("days", 1..7)
        LocalTool.CREATE_EVENT -> call.args.calendarDraft()
        LocalTool.READ_CLIP, LocalTool.TIME -> Unit
    }
}

fun Invocation.questions(): List<String> {
    val list = args.array("questions")?.map {
        (it as? JsonPrimitive)?.takeIf { q -> q.isString }?.content?.trim() ?: throw Problem("补充问题必须为文字")
    }.orEmpty()
    if (list.size !in 1..6 || list.any { it.isBlank() || it.length > 500 }) throw Problem("补充问题数量或长度不符合要求")
    return list
}

data class ChartData(val title: String, val kind: String, val x: List<Double>, val y: List<Double>) {
    val bars get() = kind == "bar"
    val label get() = when (kind) { "bar" -> "柱状图"; "line" -> "折线图"; else -> "散点图" }
    val left = x.min()
    val right = x.max()
    val low = if (bars) minOf(0.0, y.min()) else y.min()
    val high = if (bars) maxOf(0.0, y.max()) else y.max()

    fun column(i: Int) = when {
        bars -> (i + .5) / x.size
        right == left -> .5
        else -> (x[i] - left) / (right - left)
    }
    fun row(value: Double) = if (high == low) .5 else (high - value) / (high - low)

    fun nearest(tapX: Float, tapY: Float, width: Int, height: Int): Int = x.indices.minBy { i ->
        val dx = column(i) * width - tapX
        val dy = if (bars) 0.0 else row(y[i]) * height - tapY
        dx * dx + dy * dy
    }
}

fun JsonObject.chartData(): ChartData {
    val title = if ("title" in this) textArgument("title").take(80) else "图表"
    val kind = string("kind").orEmpty()
    fun numbers(name: String) = array(name)?.map {
        (it as? JsonPrimitive)?.takeUnless { n -> n.isString }?.doubleOrNull ?: throw Problem("图表坐标必须为数字")
    }.orEmpty()
    val x = numbers("x")
    val y = numbers("y")
    if (kind !in setOf("line", "bar", "scatter") || x.size !in 2..80 || y.size != x.size ||
        (x + y).any { !it.isFinite() || kotlin.math.abs(it) > 1e15 }) throw Problem("图表参数无效")
    return ChartData(title, kind, x, y)
}
