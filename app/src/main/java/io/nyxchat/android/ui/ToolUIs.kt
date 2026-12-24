package io.nyxchat.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

internal data class ToolUIContext(
    val step: ToolStep,
    val index: Int,
    val messageRunning: Boolean,
    val arguments: JsonObject?,
) {
    val effectiveStatus: String = step.effectiveStatus(messageRunning)
    val isExecuting: Boolean = effectiveStatus == "执行中"
    val isPending: Boolean = effectiveStatus == "等待批准"
    val isFailed: Boolean = effectiveStatus in setOf("失败", "已拒绝", "已中断")
}

internal fun ToolStep.effectiveStatus(messageRunning: Boolean): String =
    if (!messageRunning && (status == "执行中" || status == "等待批准")) "已中断" else status

private val prettyJson = Json { prettyPrint = true }

internal fun prettyFormatJsonOrText(raw: String): Pair<String, String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "" to "text"
    return runCatching {
        prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(trimmed)) to "json"
    }.getOrElse { raw to "text" }
}

internal interface ToolUIRenderer {
    fun matches(toolName: String): Boolean
    fun icon(ctx: ToolUIContext): ImageVector = NyxIcons.Wrench
    fun title(ctx: ToolUIContext): String = ctx.step.title.ifBlank { ctx.step.name }
    fun hasSummary(ctx: ToolUIContext): Boolean = false

    @Composable
    fun Summary(ctx: ToolUIContext) {}

    @Composable
    fun Preview(ctx: ToolUIContext) {
        DefaultToolPreview(ctx)
    }
}

internal object ToolUIRegistry {
    private val renderers: List<ToolUIRenderer> = listOf(
        TimeToolUI,
        CalculateToolUI,
        ClipboardReadToolUI,
        ClipboardWriteToolUI,
        CalendarEventsToolUI,
        CalendarCreateToolUI,
        UsageStatsToolUI,
        ChartToolUI,
        DrawToolUI,
        SkillToolUI,
        MemoryToolUI,
        EditFileToolUI,
        WorkspaceFileToolUI,
        TerminalToolUI,
        PhoneAssistToolUI,
        McpToolUI,
    )

    fun resolve(toolName: String): ToolUIRenderer =
        renderers.firstOrNull { it.matches(toolName) } ?: DefaultToolUIRenderer
}

private object DefaultToolUIRenderer : ToolUIRenderer {
    override fun matches(toolName: String): Boolean = true
}

private object TimeToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.TIME.id || toolName == "time"
    override fun icon(ctx: ToolUIContext) = NyxIcons.HistoryClock
    override fun title(ctx: ToolUIContext) = ctx.step.title.ifBlank { "日期与时间" }
    override fun hasSummary(ctx: ToolUIContext) = ctx.step.output.isNotBlank() && !ctx.isFailed

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        Text(
            text = ctx.step.output,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private object CalculateToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.CALCULATE.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.Code
    override fun title(ctx: ToolUIContext) = "JavaScript 计算"
    override fun hasSummary(ctx: ToolUIContext) =
        !ctx.arguments?.string("expression").isNullOrBlank() || (ctx.step.output.isNotBlank() && !ctx.isFailed)

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val expr = ctx.arguments?.string("expression")
        val out = ctx.step.output.takeIf { it.isNotBlank() && !ctx.isFailed }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (!expr.isNullOrBlank()) {
                Text(
                    text = expr,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (out != null) {
                Text(
                    text = "= $out",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private object ClipboardReadToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.READ_CLIP.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.Clipboard
    override fun title(ctx: ToolUIContext) = "读取剪贴板"
}

private object ClipboardWriteToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.WRITE_CLIP.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.Clipboard
    override fun title(ctx: ToolUIContext) = "写入剪贴板"
    override fun hasSummary(ctx: ToolUIContext) = !ctx.arguments?.string("text").isNullOrBlank()

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        Text(
            text = ctx.arguments?.string("text").orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private object CalendarEventsToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.EVENTS.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.Calendar
    override fun title(ctx: ToolUIContext): String {
        val days = ctx.arguments?.get("days")?.jsonPrimitive?.intOrNull
        return if (days != null) "查询日历 · 未来 $days 天" else "查询日历"
    }

    override fun hasSummary(ctx: ToolUIContext) = ctx.step.output.isNotBlank() && !ctx.isFailed

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val lines = remember(ctx.step.output) { ctx.step.output.lines().filter { it.isNotBlank() } }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            lines.take(3).forEach { item ->
                Text(
                    text = item,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (lines.size > 3) {
                Text(
                    text = "+${lines.size - 3} 项日程",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private object CalendarCreateToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.CREATE_EVENT.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.Calendar
    override fun title(ctx: ToolUIContext): String {
        val eventTitle = ctx.arguments?.string("title")?.takeIf { it.isNotBlank() }
        return if (eventTitle != null) "新建日程 · $eventTitle" else "新建日程"
    }
}

private data class AppUsageRow(val pkg: String, val minutes: Long)

private fun parseUsageRows(output: String): List<AppUsageRow> {
    val pattern = Regex("""^(\S+)\s+约\s+(\d+)\s+分钟$""")
    return output.lineSequence().mapNotNull { line ->
        val m = pattern.matchEntire(line.trim()) ?: return@mapNotNull null
        AppUsageRow(m.groupValues[1], m.groupValues[2].toLongOrNull() ?: 0L)
    }.toList()
}

private fun formatMinutesLabel(minutes: Long): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

private object UsageStatsToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.USAGE.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.PhoneTheme
    override fun title(ctx: ToolUIContext): String {
        val days = ctx.arguments?.get("days")?.jsonPrimitive?.intOrNull
        return if (days != null) "应用使用时间 · 近 $days 天" else "应用使用时间"
    }

    override fun hasSummary(ctx: ToolUIContext) = parseUsageRows(ctx.step.output).isNotEmpty()

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val rows = remember(ctx.step.output) { parseUsageRows(ctx.step.output) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            rows.take(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = row.pkg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatMinutesLabel(row.minutes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }

    @Composable
    override fun Preview(ctx: ToolUIContext) {
        val rows = remember(ctx.step.output) { parseUsageRows(ctx.step.output) }
        if (rows.isEmpty()) {
            DefaultToolPreview(ctx)
            return
        }
        val maxMinutes = rows.maxOfOrNull { it.minutes }?.coerceAtLeast(1L) ?: 1L
        val total = rows.sumOf { it.minutes }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(title(ctx), style = MaterialTheme.typography.titleLarge)
                    Text("合计 ${formatMinutesLabel(total)}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            items(rows) { item ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(item.pkg, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(formatMinutesLabel(item.minutes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinearProgressIndicator(
                        progress = { (item.minutes.toFloat() / maxMinutes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50)),
                    )
                }
            }
        }
    }
}

private object ChartToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == LocalTool.CHART.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.ChartStats
    override fun title(ctx: ToolUIContext): String {
        val chartTitle = ctx.arguments?.string("title")?.takeIf { it.isNotBlank() }
        return if (chartTitle != null) "绘制图表 · $chartTitle" else "绘制图表"
    }
}

private object DrawToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == DRAW
    override fun icon(ctx: ToolUIContext) = NyxIcons.Gallery
    override fun title(ctx: ToolUIContext) = ctx.step.title.ifBlank { "生成图片" }
    override fun hasSummary(ctx: ToolUIContext) = ctx.step.input.isNotBlank()

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val promptLine = remember(ctx.step.input) {
            ctx.step.input.lines().drop(1).joinToString(" ").ifBlank { ctx.step.input }
        }
        Text(
            text = promptLine,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private object SkillToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName.startsWith("nyx_skill_")
    override fun icon(ctx: ToolUIContext): ImageVector =
        if (ctx.step.name == "nyx_skill_nyx_chat_guide") NyxIcons.Book else NyxIcons.MagicWand

    override fun title(ctx: ToolUIContext): String {
        val skillName = ctx.step.title.removePrefix("读取技能 · ").ifBlank {
            ctx.step.name.removePrefix("nyx_skill_").replace('_', '-')
        }
        val path = ctx.arguments?.string("path")?.takeIf { it.isNotBlank() && it != "SKILL.md" }
        return if (path != null) "Skill: $skillName / $path" else "Skill: $skillName"
    }
}

private object MemoryToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == MEMORY_ACTION
    override fun icon(ctx: ToolUIContext): ImageVector = when (ctx.arguments?.string("action")) {
        "delete" -> NyxIcons.Delete
        "edit" -> NyxIcons.Edit
        else -> NyxIcons.Book
    }

    override fun title(ctx: ToolUIContext): String {
        val actionLabel = when (ctx.arguments?.string("action")) {
            "add" -> "新增记忆"
            "edit" -> "修改记忆"
            "delete" -> "删除记忆"
            else -> ctx.step.title.ifBlank { "管理记忆" }
        }
        val memTitle = ctx.arguments?.string("title")?.takeIf { it.isNotBlank() }
        return if (memTitle != null) "$actionLabel · $memTitle" else actionLabel
    }
}

private data class SimpleDiffLine(val prefix: Char, val text: String)

private fun buildCompactDiff(before: String, after: String): Pair<Pair<Int, Int>, List<SimpleDiffLine>> {
    val oldLines = before.replace("\r\n", "\n").lines()
    val newLines = after.replace("\r\n", "\n").lines()
    var commonStart = 0
    while (commonStart < oldLines.size && commonStart < newLines.size && oldLines[commonStart] == newLines[commonStart]) {
        commonStart++
    }
    var oldEnd = oldLines.lastIndex
    var newEnd = newLines.lastIndex
    while (oldEnd >= commonStart && newEnd >= commonStart && oldLines[oldEnd] == newLines[newEnd]) {
        oldEnd--
        newEnd--
    }
    val removed = if (oldEnd >= commonStart) oldLines.subList(commonStart, oldEnd + 1) else emptyList()
    val added = if (newEnd >= commonStart) newLines.subList(commonStart, newEnd + 1) else emptyList()
    val lines = buildList {
        if (commonStart > 0) add(SimpleDiffLine(' ', oldLines[commonStart - 1]))
        removed.forEach { add(SimpleDiffLine('-', it)) }
        added.forEach { add(SimpleDiffLine('+', it)) }
        if (oldEnd + 1 < oldLines.size) add(SimpleDiffLine(' ', oldLines[oldEnd + 1]))
    }
    return (added.size to removed.size) to lines
}

private object EditFileToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName == FileTool.EDIT.id
    override fun icon(ctx: ToolUIContext) = NyxIcons.FileEdit
    override fun title(ctx: ToolUIContext): String {
        val path = ctx.arguments?.string("path")?.takeIf { it.isNotBlank() }
        return if (path != null) "编辑文件 · $path" else ctx.step.title
    }

    override fun hasSummary(ctx: ToolUIContext) =
        ctx.arguments?.string("before") != null && ctx.arguments.string("after") != null

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val before = ctx.arguments?.string("before") ?: return
        val after = ctx.arguments.string("after") ?: return
        val (stats, diffLines) = remember(before, after) { buildCompactDiff(before, after) }
        val tokens = LocalNyxTokens.current
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("+${stats.first}", style = MaterialTheme.typography.labelSmall, color = tokens.greenFg)
                Text("-${stats.second}", style = MaterialTheme.typography.labelSmall, color = tokens.softErrorFg)
            }
            DiffBlock(diffLines, maxLines = 8)
        }
    }

    @Composable
    override fun Preview(ctx: ToolUIContext) {
        val before = ctx.arguments?.string("before")
        val after = ctx.arguments?.string("after")
        if (before == null || after == null) {
            DefaultToolPreview(ctx)
            return
        }
        val (stats, diffLines) = remember(before, after) { buildCompactDiff(before, after) }
        val tokens = LocalNyxTokens.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 540.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title(ctx), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("+${stats.first}", style = MaterialTheme.typography.labelMedium, color = tokens.greenFg)
                Text("-${stats.second}", style = MaterialTheme.typography.labelMedium, color = tokens.softErrorFg)
            }
            DiffBlock(diffLines, maxLines = Int.MAX_VALUE)
            if (ctx.step.output.isNotBlank()) {
                Text("结果 · ${ctx.step.output}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DiffBlock(lines: List<SimpleDiffLine>, maxLines: Int) {
    val tokens = LocalNyxTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.codeBg)
            .border(1.dp, Color(0xFF343046), RoundedCornerShape(10.dp))
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
    ) {
        lines.take(maxLines).forEach { line ->
            val bg = when (line.prefix) {
                '+' -> Color(0x2E3FB950)
                '-' -> Color(0x2EF85149)
                else -> Color.Transparent
            }
            val fg = when (line.prefix) {
                '+' -> Color(0xFF8CE99A)
                '-' -> Color(0xFFFFA8A8)
                else -> Color(0xFFB4AECC)
            }
            Text(
                text = "${line.prefix} ${line.text}",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = fg,
                softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(bg)
                    .padding(horizontal = 10.dp, vertical = 1.dp),
            )
        }
        if (lines.size > maxLines) {
            Text(
                text = "… 其余 ${lines.size - maxLines} 行（点击查看完整变更）",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = Color(0xFF9A94AD),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
            )
        }
    }
}

private object WorkspaceFileToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName.startsWith("nyx_file_") && toolName != FileTool.EDIT.id
    override fun icon(ctx: ToolUIContext): ImageVector = when (ctx.step.name) {
        FileTool.LIST.id, FileTool.MKDIR.id -> NyxIcons.Folder
        FileTool.DELETE.id -> NyxIcons.Delete
        else -> NyxIcons.FileDoc
    }

    override fun title(ctx: ToolUIContext): String {
        val tool = FileTool.entries.firstOrNull { it.id == ctx.step.name }
        val path = ctx.arguments?.string("path")?.takeIf { it.isNotBlank() }
        return if (tool != null && path != null) "${tool.title} · $path" else ctx.step.title
    }
}

private object TerminalToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName.startsWith("nyx_terminal_")
    override fun icon(ctx: ToolUIContext) = NyxIcons.Terminal
    override fun title(ctx: ToolUIContext): String {
        val cmd = ctx.arguments?.string("command")?.trim()?.lineSequence()?.firstOrNull()?.take(48)
        return if (!cmd.isNullOrBlank()) "终端 · $cmd" else ctx.step.title
    }

    override fun hasSummary(ctx: ToolUIContext) = !ctx.arguments?.string("command").isNullOrBlank()

    @Composable
    override fun Summary(ctx: ToolUIContext) {
        val cmd = ctx.arguments?.string("command").orEmpty()
        Text(
            text = "$ $cmd",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private object PhoneAssistToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = PhoneTool.entries.any { it.id == toolName }
    override fun icon(ctx: ToolUIContext) = NyxIcons.PhoneTheme
    override fun title(ctx: ToolUIContext) = ctx.step.title
}

private object McpToolUI : ToolUIRenderer {
    override fun matches(toolName: String) = toolName.startsWith("mcp_")
    override fun icon(ctx: ToolUIContext) = NyxIcons.LinkMcp
    override fun title(ctx: ToolUIContext) = ctx.step.title.substringBefore(" @ ").ifBlank { ctx.step.name }
}

@Composable
internal fun DefaultToolPreview(ctx: ToolUIContext) {
    val tokens = LocalNyxTokens.current
    val scheme = MaterialTheme.colorScheme
    val (prettyIn, _) = remember(ctx.step.input) { prettyFormatJsonOrText(ctx.step.input) }
    val (prettyOut, _) = remember(ctx.step.output) { prettyFormatJsonOrText(ctx.step.output) }
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = ctx.step.title.ifBlank { ctx.step.name },
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            val (bg, fg) = when (ctx.effectiveStatus) {
                "已完成" -> tokens.greenBg to tokens.greenFg
                "等待批准" -> tokens.amberBg to tokens.amberFg
                "执行中" -> tokens.blueBg to tokens.blueFg
                else -> tokens.softErrorBg to tokens.softErrorFg
            }
            CapabilityTag(ctx.effectiveStatus, bg, fg)
        }
        Text(
            text = "工具标识 · ${ctx.step.name}",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = scheme.onSurfaceVariant,
        )

        ToolCodeSection(
            label = "参数",
            content = prettyIn.takeUnless { it.isBlank() || it == "{}" } ?: "无参数",
            onCopy = prettyIn.takeUnless { it.isBlank() || it == "{}" }?.let { raw -> { copyText(context, raw) } },
        )

        if (prettyOut.isNotBlank()) {
            ToolCodeSection(
                label = "结果",
                content = prettyOut,
                onCopy = { copyText(context, ctx.step.output) },
            )
        }
    }
}

@Composable
private fun ToolCodeSection(label: String, content: String, onCopy: (() -> Unit)?) {
    val tokens = LocalNyxTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            if (onCopy != null) {
                TextButton(onClick = onCopy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                    Icon(NyxIcons.Copy, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = tokens.codeBg,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF343046)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SelectionContainer {
                val highlighted = remember(content) { highlight(content.replace("\r\n", "\n")) }
                val slices = remember(highlighted) { highlighted.readingSlices(wrap = true) }
                Column(Modifier.padding(12.dp)) {
                    slices.forEach { slice ->
                        Text(
                            text = slice,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFFEAE6F5),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberStepDurationMs(step: ToolStep, active: Boolean): Long? {
    val start = step.startedAt ?: return null
    val end = step.finishedAt
    val elapsed by produceState(
        initialValue = (end ?: System.currentTimeMillis()) - start,
        key1 = start,
        key2 = end,
        key3 = active,
    ) {
        if (end != null || !active) {
            value = ((end ?: start) - start).coerceAtLeast(0L)
        } else {
            while (true) {
                value = (System.currentTimeMillis() - start).coerceAtLeast(0L)
                delay(100)
            }
        }
    }
    return elapsed.takeIf { it >= 100L }
}

@Composable
internal fun ChainOfThoughtScope.CotToolStep(
    step: ToolStep,
    index: Int,
    messageRunning: Boolean,
    pendingApproval: Approval? = null,
    onQuickApprove: ((Approval) -> Unit)? = null,
    onQuickDeny: ((Approval, String) -> Unit)? = null,
    onQuickAskSubmit: ((Approval, List<String>) -> Unit)? = null,
    onInspectApproval: (() -> Unit)? = null,
) {
    val argsObj = remember(step.input) {
        runCatching { Json.parseToJsonElement(step.input).jsonObject }.getOrNull()
    }
    val ctx = remember(step, index, messageRunning, argsObj) {
        ToolUIContext(step, index, messageRunning, argsObj)
    }

    if (step.name == LocalTool.ASK.id) {
        CotAskUserStep(
            ctx = ctx,
            pendingApproval = pendingApproval,
            onSubmit = onQuickAskSubmit,
            onDeny = onQuickDeny,
        )
        return
    }

    val renderer = remember(step.name) { ToolUIRegistry.resolve(step.name) }
    val durationMs = rememberStepDurationMs(step, ctx.isExecuting)
    var showDetailSheet by remember { mutableStateOf(false) }
    var showDenyDialog by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(style == ChainOfThoughtStyle.CARD) }

    val androidContext = LocalContext.current
    val needsInspectionBeforeApprove = remember(step.name) {
        step.name == LocalTool.READ_CLIP.id ||
            (step.name == LocalTool.EVENTS.id &&
                androidContext.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
    }

    val hasSummary = renderer.hasSummary(ctx) || ctx.isFailed
    val alwaysShowContent = ctx.isPending || ctx.isFailed

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        contentVisible = expanded || alwaysShowContent,
        icon = {
            if (ctx.isExecuting) {
                DotLoading(size = 10.dp)
            } else {
                Icon(
                    imageVector = if (ctx.isFailed && style == ChainOfThoughtStyle.TEXT) NyxIcons.AlertCircle else renderer.icon(ctx),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = stepIconTint(failed = ctx.isFailed),
                )
            }
        },
        label = {
            Text(
                text = renderer.title(ctx),
                style = stepLabelTextStyle,
                color = stepLabelColor(failed = ctx.isFailed),
                modifier = Modifier.shimmerLabel(ctx.isExecuting),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        extra = when {
            ctx.isPending && pendingApproval != null && onQuickApprove != null && onQuickDeny != null -> {
                {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilledTonalIconButton(
                            onClick = { showDenyDialog = true },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(NyxIcons.Close, contentDescription = "拒绝工具调用", modifier = Modifier.size(14.dp))
                        }
                        FilledTonalIconButton(
                            onClick = {
                                if (needsInspectionBeforeApprove) onInspectApproval?.invoke()
                                else onQuickApprove(pendingApproval)
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(NyxIcons.Check, contentDescription = "批准工具调用", modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
            durationMs != null -> {
                {
                    Text(
                        text = formatDurationSeconds(durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = stepLabelColor(),
                        modifier = Modifier.shimmerLabel(ctx.isExecuting),
                    )
                }
            }
            ctx.effectiveStatus == "已中断" -> {
                {
                    Text("已中断", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }
            else -> null
        },
        onClick = {
            if (ctx.isPending && onInspectApproval != null) onInspectApproval()
            else showDetailSheet = true
        },
        content = if (hasSummary) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (renderer.hasSummary(ctx)) renderer.Summary(ctx)
                    if (ctx.isFailed) {
                        val reason = step.output.removePrefix("用户拒绝了本次操作，不要重试。").trim()
                        Text(
                            text = if (reason.isNotBlank()) "${ctx.effectiveStatus}：$reason" else ctx.effectiveStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            null
        },
    )

    if (showDenyDialog && pendingApproval != null && onQuickDeny != null) {
        var reason by remember { mutableStateOf("") }
        Sheet(
            title = "拒绝本次工具调用",
            close = { showDenyDialog = false },
            action = "拒绝",
            accept = {
                showDenyDialog = false
                onQuickDeny(pendingApproval, reason)
            },
        ) {
            Field("拒绝原因（选填）", reason, multiline = true) { reason = it.take(500) }
        }
    }

    if (showDetailSheet) {
        NyxBottomSheet(onDismissRequest = { showDetailSheet = false }) {
            renderer.Preview(ctx)
        }
    }
}

@Composable
private fun ChainOfThoughtScope.CotAskUserStep(
    ctx: ToolUIContext,
    pendingApproval: Approval?,
    onSubmit: ((Approval, List<String>) -> Unit)?,
    onDeny: ((Approval, String) -> Unit)?,
) {
    val questions = remember(ctx.arguments, pendingApproval) {
        pendingApproval?.questions?.takeIf { it.isNotEmpty() }
            ?: ctx.arguments?.array("questions")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    }
    var answers by remember(questions) { mutableStateOf(List(questions.size) { "" }) }
    var expanded by remember(ctx.isPending) { mutableStateOf(style == ChainOfThoughtStyle.CARD || ctx.isPending) }
    var showDetail by remember { mutableStateOf(false) }

    val labelText = when {
        questions.size == 1 -> questions.single()
        questions.size > 1 -> "补充提问 · ${questions.size} 个问题"
        else -> "补充提问"
    }

    ControlledChainOfThoughtStep(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        icon = {
            if (ctx.isExecuting) DotLoading(size = 10.dp)
            else Icon(NyxIcons.BubbleQuestion, null, Modifier.size(16.dp), tint = stepIconTint(failed = ctx.isFailed))
        },
        label = {
            Text(
                text = labelText,
                style = stepLabelTextStyle,
                color = stepLabelColor(failed = ctx.isFailed),
                maxLines = stepLabelMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
        },
        onClick = if (!ctx.isPending && ctx.step.output.isNotBlank()) ({ showDetail = true }) else null,
        content = if (questions.isNotEmpty()) {
            {
                StepContentBlock {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        questions.forEachIndexed { idx, q ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${idx + 1}. $q", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                if (ctx.isPending && pendingApproval != null && onSubmit != null) {
                                    OutlinedTextField(
                                        value = answers.getOrElse(idx) { "" },
                                        onValueChange = { v ->
                                            answers = answers.toMutableList().apply { set(idx, v.take(1000)) }
                                        },
                                        placeholder = { Text("输入回答…", style = MaterialTheme.typography.bodySmall) },
                                        textStyle = MaterialTheme.typography.bodySmall,
                                        shape = RoundedCornerShape(12.dp),
                                        minLines = 1,
                                        maxLines = 3,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                        if (ctx.isPending && pendingApproval != null && onSubmit != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            ) {
                                if (onDeny != null) {
                                    TextButton(onClick = { onDeny(pendingApproval, "") }) {
                                        Text("拒绝")
                                    }
                                }
                                FilledTonalButton(
                                    enabled = answers.size == questions.size && answers.all { it.isNotBlank() },
                                    onClick = { onSubmit(pendingApproval, answers) },
                                ) {
                                    Icon(NyxIcons.Check, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("提交回答")
                                }
                            }
                        }
                    }
                }
            }
        } else null,
    )

    if (showDetail) {
        NyxBottomSheet(onDismissRequest = { showDetail = false }) {
            DefaultToolPreview(ctx)
        }
    }
}
