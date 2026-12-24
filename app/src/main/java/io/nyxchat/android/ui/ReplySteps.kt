package io.nyxchat.android

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

internal sealed interface CotStep {
    val key: String

    data class Reasoning(
        val text: String,
        val thinking: Boolean,
        val durationMs: Long? = null,
        override val key: String = "reasoning_0",
    ) : CotStep

    data class Tool(
        val step: ToolStep,
        val index: Int,
        override val key: String = "tool_${index}_${step.callId.ifBlank { step.name }}",
    ) : CotStep

    data class ReceivingArgs(
        override val key: String = "receiving_args",
    ) : CotStep
}

internal sealed interface MessageBlock {
    val key: String

    data class Thinking(
        val steps: List<CotStep>,
        override val key: String,
    ) : MessageBlock

    data class Chart(
        val step: ToolStep,
        val data: ChartData,
        val index: Int,
        override val key: String = "chart_$index",
    ) : MessageBlock

    data class GeneratedImages(
        val images: List<NumberedImage>,
        override val key: String = "generated_images",
    ) : MessageBlock

    data class Prose(
        val text: String,
        val isTrailingStream: Boolean,
        override val key: String,
    ) : MessageBlock
}

internal fun List<ToolStep>.hasActiveTool(): Boolean =
    lastOrNull()?.status.let { it == "执行中" || it == "等待批准" }

private fun ToolStep.parsedChartOrNull(): ChartData? {
    if (status != "已完成" || name != LocalTool.CHART.id) return null
    return runCatching { Json.parseToJsonElement(input).jsonObject.chartData() }.getOrNull()
}

/**
 * Groups an assistant [Message] into ordered [MessageBlock]s matching rikkahub 9527:
 * - Consecutive reasoning and tool calls form a [MessageBlock.Thinking] rendered outside bubbles.
 * - Completed charts ([LocalTool.CHART]) break out into inline [MessageBlock.Chart] cards.
 * - Interleaved multi-round prose slices appear in chronological order via [ToolStep.textOffset].
 * - Generated images appear as standalone [MessageBlock.GeneratedImages] cards.
 */
internal fun groupMessageBlocks(
    m: Message,
    steps: List<ToolStep>,
    numbers: List<NumberedImage>,
    receiving: Boolean,
): List<MessageBlock> {
    val running = m.status == RUNNING
    val body = m.body
    val thought = m.thought.orEmpty()
    val blocks = mutableListOf<MessageBlock>()
    val currentCot = mutableListOf<CotStep>()

    fun flushCot() {
        if (currentCot.isNotEmpty()) {
            blocks.add(MessageBlock.Thinking(currentCot.toList(), key = "cot_${blocks.size}"))
            currentCot.clear()
        }
    }

    val hasRoundMetadata = steps.any { it.textOffset > 0 || !it.thoughtSegment.isNullOrBlank() }

    if (!hasRoundMetadata) {
        if (thought.isNotBlank()) {
            val activelyThinking = running && body.isBlank() && !receiving && steps.isEmpty()
            currentCot.add(CotStep.Reasoning(thought.trimEnd(), activelyThinking, key = "reasoning_main"))
        }
        steps.forEachIndexed { idx, step ->
            val chart = step.parsedChartOrNull()
            if (chart != null) {
                flushCot()
                blocks.add(MessageBlock.Chart(step, chart, idx))
            } else {
                currentCot.add(CotStep.Tool(step, idx))
            }
        }
        if (running && receiving) {
            currentCot.add(CotStep.ReceivingArgs())
        }
        flushCot()

        if (body.isNotEmpty()) {
            blocks.add(MessageBlock.Prose(body, isTrailingStream = running, key = "prose_main"))
        }
    } else {
        var textCursor = 0
        var consumedThoughtChars = 0

        steps.forEachIndexed { idx, step ->
            val targetOffset = step.textOffset.coerceIn(textCursor, body.length)
            if (targetOffset > textCursor) {
                val proseChunk = body.substring(textCursor, targetOffset).trim('\r', '\n')
                if (proseChunk.isNotEmpty()) {
                    flushCot()
                    blocks.add(MessageBlock.Prose(proseChunk, isTrailingStream = false, key = "prose_before_$idx"))
                }
                textCursor = targetOffset
            }
            if (!step.thoughtSegment.isNullOrBlank()) {
                val seg = step.thoughtSegment.trimEnd()
                consumedThoughtChars += step.thoughtSegment.length + 1
                currentCot.add(
                    CotStep.Reasoning(
                        text = seg,
                        thinking = false,
                        durationMs = step.thoughtDurationMs,
                        key = "reasoning_round_$idx",
                    ),
                )
            }
            val chart = step.parsedChartOrNull()
            if (chart != null) {
                flushCot()
                blocks.add(MessageBlock.Chart(step, chart, idx))
            } else {
                currentCot.add(CotStep.Tool(step, idx))
            }
        }

        val remainingThought = if (consumedThoughtChars < thought.length) {
            thought.substring(consumedThoughtChars.coerceAtLeast(0)).trim()
        } else {
            ""
        }
        if (remainingThought.isNotEmpty()) {
            val activelyThinking = running && textCursor >= body.length && !receiving && !steps.hasActiveTool()
            currentCot.add(CotStep.Reasoning(remainingThought, activelyThinking, key = "reasoning_tail"))
        }
        if (running && receiving) {
            currentCot.add(CotStep.ReceivingArgs())
        }
        flushCot()

        if (textCursor < body.length) {
            val trailing = body.substring(textCursor).trimStart('\r', '\n')
            if (trailing.isNotEmpty()) {
                blocks.add(MessageBlock.Prose(trailing, isTrailingStream = running, key = "prose_tail"))
            }
        }
    }

    if (numbers.isNotEmpty()) {
        blocks.add(MessageBlock.GeneratedImages(numbers))
    }

    return blocks
}

private const val COLLAPSED_CARD_VISIBLE_STEPS = 2

@Composable
internal fun ThinkingBlockView(
    m: Message,
    cotSteps: List<CotStep>,
    options: Options,
    font: FontFamily?,
    pendingApproval: Approval?,
    onQuickApprove: ((Approval) -> Unit)?,
    onQuickDeny: ((Approval, String) -> Unit)?,
    onQuickAskSubmit: ((Approval, List<String>) -> Unit)?,
    onInspectApproval: (() -> Unit)?,
) {
    if (cotSteps.isEmpty()) return
    val running = m.status == RUNNING
    val style = if (options.stepCards == true) ChainOfThoughtStyle.CARD else ChainOfThoughtStyle.TEXT
    val bubbleOpacity = (options.bubbleOpacity ?: 100) / 100f
    val isReasoningOnly = cotSteps.all { it is CotStep.Reasoning }
    val firstPendingIdx = cotSteps.indexOfFirst {
        it is CotStep.Tool && it.step.effectiveStatus(running) == "等待批准"
    }
    val pendingCount = if (firstPendingIdx == -1) 0 else cotSteps.size - firstPendingIdx
    val isSingleStep = cotSteps.size == 1

    val collapsedVisibleCount = when (style) {
        ChainOfThoughtStyle.CARD -> maxOf(COLLAPSED_CARD_VISIBLE_STEPS, pendingCount)
        ChainOfThoughtStyle.TEXT -> if (isSingleStep) 1 else pendingCount
    }

    ChainOfThought(
        modifier = Modifier.animateContentSize(),
        steps = cotSteps,
        collapsedVisibleCount = collapsedVisibleCount,
        collapsedAdaptiveWidth = isReasoningOnly,
        style = style,
        bubbleOpacity = bubbleOpacity,
        collapsedSummary = if (isSingleStep) null else ({
            ThinkingStepsSummary(steps = cotSteps, messageRunning = running, font = font)
        }),
    ) { step ->
        when (step) {
            is CotStep.Reasoning -> key(step.key) {
                CotReasoningStep(
                    thought = step.text,
                    thinking = step.thinking,
                    durationMs = step.durationMs,
                    foldThought = options.foldThought != false,
                    font = font,
                    collapsedAdaptiveWidth = isReasoningOnly,
                )
            }
            is CotStep.Tool -> key(step.key) {
                val matchingApproval = pendingApproval?.takeIf {
                    step.step.effectiveStatus(running) == "等待批准" &&
                        (step.step.callId.isEmpty() || it.call.id == step.step.callId || it.call.name == step.step.name)
                }
                CotToolStep(
                    step = step.step,
                    index = step.index,
                    messageRunning = running,
                    pendingApproval = matchingApproval,
                    onQuickApprove = onQuickApprove,
                    onQuickDeny = onQuickDeny,
                    onQuickAskSubmit = onQuickAskSubmit,
                    onInspectApproval = onInspectApproval,
                )
            }
            is CotStep.ReceivingArgs -> key(step.key) {
                ChainOfThoughtStep(
                    icon = { DotLoading(size = 10.dp) },
                    label = {
                        Text(
                            text = "接收工具参数…",
                            style = stepLabelTextStyle,
                            color = stepLabelColor(),
                            modifier = Modifier.shimmerLabel(true),
                            maxLines = 1,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun ThinkingStepsSummary(
    steps: List<CotStep>,
    messageRunning: Boolean,
    font: FontFamily?,
) {
    val activeStep = steps.lastOrNull()?.takeIf { step ->
        messageRunning && when (step) {
            is CotStep.Reasoning -> step.thinking
            is CotStep.Tool -> step.step.effectiveStatus(true) == "执行中"
            is CotStep.ReceivingArgs -> true
        }
    }

    AnimatedContent(
        targetState = activeStep,
        contentKey = { step ->
            when (step) {
                is CotStep.Reasoning -> "r:${step.key}:${step.text.extractThinkingTitle()}"
                is CotStep.Tool -> "t:${step.key}"
                is CotStep.ReceivingArgs -> "recv"
                null -> "done:${steps.size}"
            }
        },
        transitionSpec = {
            (slideInVertically { it } + fadeIn())
                .togetherWith(slideOutVertically { -it } + fadeOut())
                .using(SizeTransform(clip = true))
        },
        label = "cot_summary_switch",
    ) { step ->
        val textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = font)
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        when (step) {
            is CotStep.Reasoning -> {
                val startAnchor = remember(step.key) { System.currentTimeMillis() }
                val elapsedMs by produceState(0L, step.key) {
                    while (true) {
                        value = (System.currentTimeMillis() - startAnchor).coerceAtLeast(0L)
                        delay(100)
                    }
                }
                val title = step.text.extractThinkingTitle()
                Row(
                    modifier = Modifier.shimmerLabel(true),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title ?: formatChineseThinkingSeconds(elapsedMs),
                        style = textStyle,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (title != null) {
                        Text(formatDurationSeconds(elapsedMs), style = textStyle, color = color, maxLines = 1)
                    }
                }
            }
            is CotStep.Tool -> {
                val argsObj = remember(step.step.input) {
                    runCatching { Json.parseToJsonElement(step.step.input).jsonObject }.getOrNull()
                }
                val ctx = remember(step, argsObj) { ToolUIContext(step.step, step.index, true, argsObj) }
                val title = ToolUIRegistry.resolve(step.step.name).title(ctx)
                Text(
                    text = title,
                    style = textStyle,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.shimmerLabel(true),
                )
            }
            is CotStep.ReceivingArgs -> {
                Text(
                    text = "接收工具参数…",
                    style = textStyle,
                    color = color,
                    maxLines = 1,
                    modifier = Modifier.shimmerLabel(true),
                )
            }
            null -> {
                val summary = remember(steps, messageRunning) { buildFinishedSummary(steps, messageRunning) }
                val hasError = remember(steps, messageRunning) {
                    steps.any { it is CotStep.Tool && it.step.effectiveStatus(messageRunning) in setOf("失败", "已拒绝", "已中断") }
                }
                Text(
                    text = summary,
                    style = textStyle,
                    color = if (hasError) MaterialTheme.colorScheme.error else color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun buildFinishedSummary(steps: List<CotStep>, messageRunning: Boolean): String {
    val reasonings = steps.filterIsInstance<CotStep.Reasoning>()
    val tools = steps.filterIsInstance<CotStep.Tool>()
    val totalThoughtMs = reasonings.sumOf { it.durationMs ?: 0L }
    val interrupted = tools.any { it.step.effectiveStatus(messageRunning) == "已中断" }
    val failed = tools.any { it.step.effectiveStatus(messageRunning) == "失败" }
    val denied = tools.any { it.step.effectiveStatus(messageRunning) == "已拒绝" }

    val parts = buildList {
        if (reasonings.isNotEmpty()) {
            if (totalThoughtMs >= 100L) add(formatChineseThinkingSeconds(totalThoughtMs))
            else add("已深度思考")
        }
        if (tools.isNotEmpty()) {
            add("调用了 ${tools.size} 个工具")
        }
        when {
            interrupted -> add("已中断")
            failed -> add("部分失败")
            denied -> add("已拒绝")
        }
    }
    return parts.joinToString(" · ").ifEmpty { "${steps.size} 个步骤" }
}

@Composable
internal fun ChartCardBlock(data: ChartData, modifier: Modifier = Modifier) {
    val tokens = LocalNyxTokens.current
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = tokens.glassSurfaceStrong,
        border = BorderStroke(1.dp, glassBorderBrush(tokens)),
        modifier = modifier.widthIn(max = 680.dp).fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ToolChart(data)
        }
    }
}
