package io.nyxchat.android

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

// Limit the animated layer to the small live label, even for very long replies.
@Composable
private fun Modifier.shimmerLabel(active: Boolean): Modifier {
    if (!active) return this
    val phase by rememberInfiniteTransition(label = "步骤").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1550, easing = LinearEasing)), label = "进度高光"
    )
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val band = 46.dp.toPx()
        val light = Brush.horizontalGradient(listOf(Color.Transparent, Color.White, Color.Transparent),
            startX = -band, endX = band)
        onDrawWithContent {
            drawContent()
            val shift = (size.width + 2 * band) * phase - band
            translate(shift) {
                drawRect(light, topLeft = Offset(-shift, 0f), alpha = .62f, blendMode = BlendMode.SrcAtop)
            }
        }
    }
}

@Composable
private fun StepHeader(
    icon: ImageVector, title: String, active: Boolean, expanded: Boolean,
    status: String = "", toggle: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    val (bg, fg) = when (status) {
        "已完成" -> tokens.greenBg to tokens.greenFg
        "等待批准", "已拒绝" -> tokens.amberBg to tokens.amberFg
        "已中断", "失败" -> tokens.softErrorBg to tokens.softErrorFg
        else -> tokens.glassTint to scheme.primary
    }
    val angle by animateFloatAsState(if (expanded) 90f else 0f, tween(180), label = "展开步骤")
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = toggle)
        .heightIn(min = 38.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (active) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        else Icon(icon, null, Modifier.size(16.dp), tint = scheme.primary)
        Text(title, Modifier.weight(1f).shimmerLabel(active), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (active) scheme.primary else scheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        if (status.isNotEmpty()) {
            Text(status, Modifier.background(bg, RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
                color = fg, style = MaterialTheme.typography.labelSmall)
        }
        Icon(NyxIcons.ChevronRight, null, Modifier.size(16.dp).graphicsLayer { rotationZ = angle },
            tint = scheme.onSurfaceVariant)
    }
}

@Composable
private fun StepBody(content: @Composable ColumnScope.() -> Unit) {
    val line = MaterialTheme.colorScheme.primary.copy(alpha = .28f)
    Column(Modifier.fillMaxWidth().drawWithCache {
        val x = 12.dp.toPx()
        val width = 2.dp.toPx()
        onDrawBehind { drawLine(line, Offset(x, 0f), Offset(x, size.height), width, StrokeCap.Round) }
    }.padding(start = 28.dp, top = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content)
}

@Composable
private fun ThoughtStep(thought: String, thinking: Boolean, fold: Boolean) {
    var expanded by remember(thinking, fold) { mutableStateOf(!thinking && !fold) }
    StepHeader(NyxIcons.ThinkingSpark, when {
        thinking -> "思考中"
        expanded -> "思考过程 · 收起"
        else -> "思考过程 · 展开"
    }, thinking, expanded) { expanded = !expanded }
    AnimatedVisibility(expanded || thinking, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        StepBody {
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            if (expanded) SelectionContainer {
                Column {
                    remember(thought) { androidx.compose.ui.text.AnnotatedString(thought).readingSlices() }.forEach {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = color)
                    }
                }
            } else {
                val tail = thought.takeLast(120).trimStart { it.isLowSurrogate() }.trimEnd()
                val style = MaterialTheme.typography.bodySmall
                val height = with(androidx.compose.ui.platform.LocalDensity.current) { style.lineHeight.toDp() * 2 }
                Text(tail, style = style, color = color, modifier = Modifier.heightIn(max = height)
                    .clipToBounds().wrapContentHeight(Alignment.Bottom, unbounded = true))
            }
        }
    }
}

private fun ToolStep.statusLabel(running: Boolean) =
    if (!running && (status == "执行中" || status == "等待批准")) "已中断" else status

@Composable
private fun ToolDetail(step: ToolStep) {
    StepBody {
        val input = step.input.takeUnless { it.isBlank() || it == "{}" }
        val output = step.output.takeIf { it.isNotBlank() }
        if (input == null && output == null) Text("无参数", style = MaterialTheme.typography.bodySmall)
        for ((label, value) in listOf("参数" to input, "结果" to output)) {
            if (value == null) continue
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            SelectionContainer {
                Column {
                    remember(value) { androidx.compose.ui.text.AnnotatedString(value).readingSlices() }.forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolSteps(steps: List<ToolStep>, running: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    val last = steps.last()
    val lastStatus = last.statusLabel(running)
    val busy = lastStatus == "执行中" || lastStatus == "等待批准"
    val status = if (busy) lastStatus else steps.firstOrNull { it.status != "已完成" }?.statusLabel(running) ?: lastStatus
    val title = when {
        steps.size == 1 -> last.title
        busy -> "${last.title} · 第 ${steps.size} 步"
        else -> "工具调用 · ${steps.size} 步"
    }
    StepHeader(NyxIcons.Wrench, title, lastStatus == "执行中", expanded, status) { expanded = !expanded }
    AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        if (steps.size == 1) ToolDetail(last)
        else StepBody {
            steps.forEachIndexed { index, step ->
                var open by remember { mutableStateOf(false) }
                val label = step.statusLabel(running)
                StepHeader(if (label == "已完成") NyxIcons.Check else NyxIcons.Wrench, "${index + 1}. ${step.title}",
                    label == "执行中", open, label) { open = !open }
                if (open) ToolDetail(step)
            }
        }
    }
}

internal fun List<ToolStep>.hasActiveTool() = lastOrNull()?.status.let { it == "执行中" || it == "等待批准" }

@Composable
internal fun ReplySteps(m: Message, steps: List<ToolStep>, options: Options, receiving: Boolean) {
    val running = m.status == RUNNING
    val thought = m.thought
    if (!thought.isNullOrBlank() || steps.isNotEmpty()) {
        StepContainer(options.stepCards == true) {
            if (!thought.isNullOrBlank()) ThoughtStep(thought,
                running && m.body.isBlank() && !receiving && steps.isEmpty(), options.foldThought != false)
            if (steps.isNotEmpty()) ToolSteps(steps, running)
        }
    }
    for (step in steps) {
        if (step.status == "已完成" && step.name == LocalTool.CHART.id) {
            val chart = remember(step.input) { runCatching { Json.parseToJsonElement(step.input).jsonObject.chartData() }.getOrNull() }
            chart?.let { ToolChart(it) }
        }
    }
    if (running && !steps.hasActiveTool() && (receiving || (m.body.isEmpty() && (thought.isNullOrBlank() || steps.isNotEmpty())))) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val color = MaterialTheme.colorScheme.primary
            Icon(if (receiving) NyxIcons.Wrench else NyxIcons.ThinkingSpark, null, Modifier.size(16.dp), tint = color)
            Text(when {
                receiving -> "接收工具参数…"
                steps.isNotEmpty() -> "整理结果…"
                else -> "正在生成…"
            }, Modifier.shimmerLabel(true), color = color, style = MaterialTheme.typography.labelLarge)
        }
    }
}
