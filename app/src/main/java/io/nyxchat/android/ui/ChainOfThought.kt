package io.nyxchat.android

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.Locale

enum class ChainOfThoughtStyle {
    CARD,
    TEXT,
}

@Composable
internal fun Modifier.shimmerLabel(active: Boolean): Modifier {
    if (!active) return this
    val phase by rememberInfiniteTransition(label = "cot_shimmer").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
        label = "cot_shimmer_phase",
    )
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithCache {
        val band = 48.dp.toPx()
        val light = Brush.horizontalGradient(
            colors = listOf(Color.Transparent, Color.White, Color.Transparent),
            startX = -band,
            endX = band,
        )
        onDrawWithContent {
            drawContent()
            val shift = (size.width + 2 * band) * phase - band
            translate(shift) {
                drawRect(light, topLeft = Offset(-shift, 0f), alpha = 0.62f, blendMode = BlendMode.SrcAtop)
            }
        }
    }
}

@Composable
internal fun DotLoading(
    size: Dp = 10.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "dot_loading")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(960, easing = LinearEasing)),
        label = "dot_phase",
    )
    Row(
        modifier = modifier.height(size),
        horizontalArrangement = Arrangement.spacedBy(2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dotSize = (size.value * 0.42f).dp.coerceAtLeast(3.5.dp)
        for (i in 0..2) {
            val offset = ((phase - i * 0.2f) + 1f) % 1f
            val pulse = if (offset < 0.5f) offset * 2f else (1f - offset) * 2f
            val alpha = 0.28f + 0.72f * pulse
            val scale = 0.78f + 0.28f * pulse
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        this.alpha = alpha
                    }
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

internal interface ChainOfThoughtScope {
    val style: ChainOfThoughtStyle

    @Composable
    fun ChainOfThoughtStep(
        icon: (@Composable () -> Unit)? = null,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        collapsedAdaptiveWidth: Boolean = false,
        content: (@Composable () -> Unit)? = null,
    )

    @Composable
    fun ControlledChainOfThoughtStep(
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        icon: (@Composable () -> Unit)? = null,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)? = null,
        onClick: (() -> Unit)? = null,
        collapsedAdaptiveWidth: Boolean = false,
        contentVisible: Boolean = expanded,
        content: (@Composable () -> Unit)? = null,
    )
}

internal val ChainOfThoughtScope.stepLabelTextStyle: TextStyle
    @Composable get() = when (style) {
        ChainOfThoughtStyle.CARD -> MaterialTheme.typography.titleSmall
        ChainOfThoughtStyle.TEXT -> MaterialTheme.typography.bodyMedium
    }

internal val ChainOfThoughtScope.stepLabelMaxLines: Int
    get() = when (style) {
        ChainOfThoughtStyle.CARD -> 2
        ChainOfThoughtStyle.TEXT -> 1
    }

@Composable
internal fun ChainOfThoughtScope.stepLabelColor(failed: Boolean = false): Color = when (style) {
    ChainOfThoughtStyle.CARD -> if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
    ChainOfThoughtStyle.TEXT -> if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun ChainOfThoughtScope.stepIconTint(
    cardTint: Color = LocalContentColor.current.copy(alpha = 0.75f),
    failed: Boolean = false,
): Color = when (style) {
    ChainOfThoughtStyle.CARD -> if (failed) MaterialTheme.colorScheme.error else cardTint
    ChainOfThoughtStyle.TEXT -> if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun ChainOfThoughtScope.StepContentBlock(content: @Composable () -> Unit) {
    when (style) {
        ChainOfThoughtStyle.CARD -> content()
        ChainOfThoughtStyle.TEXT -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.88f))
                .border(1.dp, LocalNyxTokens.current.cardBorder.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            content()
        }
    }
}

private val ChainOfThoughtStyle.iconColumnWidth: Dp
    get() = when (this) {
        ChainOfThoughtStyle.CARD -> 24.dp
        ChainOfThoughtStyle.TEXT -> 20.dp
    }

@Composable
internal fun <T> ChainOfThought(
    steps: List<T>,
    modifier: Modifier = Modifier,
    collapsedVisibleCount: Int = 2,
    collapsedAdaptiveWidth: Boolean = false,
    style: ChainOfThoughtStyle = ChainOfThoughtStyle.TEXT,
    bubbleOpacity: Float = 1f,
    collapsedSummary: (@Composable () -> Unit)? = null,
    content: @Composable ChainOfThoughtScope.(T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val canCollapse = steps.size > collapsedVisibleCount
    val visibleSteps = if (expanded || !canCollapse) steps else steps.takeLast(collapsedVisibleCount)
    val summary = collapsedSummary.takeIf { style == ChainOfThoughtStyle.TEXT }
    val lineColor = MaterialTheme.colorScheme.outlineVariant

    val stepList: @Composable (List<T>) -> Unit = { items ->
        Column {
            items.forEachIndexed { index, step ->
                val isFirst = index == 0
                val isLast = index == items.lastIndex
                val scope = remember(isFirst, isLast, lineColor, style) {
                    ChainOfThoughtScopeImpl(
                        isFirst = isFirst,
                        isLast = isLast,
                        lineColor = lineColor,
                        style = style,
                    )
                }
                scope.content(step)
            }
        }
    }

    val body: @Composable () -> Unit = {
        if (summary != null) {
            ChainOfThoughtSummaryHeader(
                expanded = expanded,
                onClick = if (canCollapse) ({ expanded = !expanded }) else null,
                summary = summary,
            )
        } else if (canCollapse) {
            ChainOfThoughtCollapseControl(
                expanded = expanded,
                hiddenCount = steps.size - collapsedVisibleCount,
                fillMaxWidth = style == ChainOfThoughtStyle.TEXT || expanded || !collapsedAdaptiveWidth,
                iconColumnWidth = style.iconColumnWidth,
                onClick = { expanded = !expanded },
            )
        }

        when (style) {
            ChainOfThoughtStyle.CARD -> stepList(visibleSteps)
            ChainOfThoughtStyle.TEXT -> {
                val hiddenSteps = if (canCollapse) steps.dropLast(collapsedVisibleCount) else emptyList()
                val pinnedSteps = if (canCollapse) steps.takeLast(collapsedVisibleCount) else steps
                AnimatedVisibility(
                    visible = expanded && hiddenSteps.isNotEmpty(),
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    stepList(hiddenSteps)
                }
                stepList(pinnedSteps)
            }
        }
    }

    when (style) {
        ChainOfThoughtStyle.CARD -> {
            val tokens = LocalNyxTokens.current
            val baseBg = MaterialTheme.colorScheme.surfaceContainerHigh
            Surface(
                modifier = modifier,
                shape = RoundedCornerShape(20.dp),
                color = baseBg.copy(alpha = (baseBg.alpha * bubbleOpacity).coerceIn(0.15f, 1f)),
                border = BorderStroke(1.dp, glassBorderBrush(tokens)),
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .animateContentSize(),
                ) {
                    body()
                }
            }
        }
        ChainOfThoughtStyle.TEXT -> Column(modifier = modifier) {
            body()
        }
    }
}

@Composable
private fun ChainOfThoughtSummaryHeader(
    expanded: Boolean,
    onClick: (() -> Unit)?,
    summary: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp)
            .padding(end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f, fill = false)) {
            summary()
        }
        if (onClick != null) {
            RotatingChevron(expanded = expanded)
        }
    }
}

@Composable
internal fun RotatingChevron(expanded: Boolean) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(180),
        label = "cot_chevron",
    )
    Icon(
        imageVector = NyxIcons.ChevronRight,
        contentDescription = null,
        modifier = Modifier
            .size(14.dp)
            .rotate(rotation),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ChainOfThoughtCollapseControl(
    expanded: Boolean,
    hiddenCount: Int,
    fillMaxWidth: Boolean,
    iconColumnWidth: Dp,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.width(iconColumnWidth),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (expanded) NyxIcons.ChevronUp else NyxIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Text(
            modifier = Modifier.padding(start = 8.dp),
            text = if (expanded) "收起步骤" else "展开更多 $hiddenCount 个步骤",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

private class ChainOfThoughtScopeImpl(
    private val isFirst: Boolean,
    private val isLast: Boolean,
    private val lineColor: Color,
    override val style: ChainOfThoughtStyle,
) : ChainOfThoughtScope {

    @Composable
    override fun ChainOfThoughtStep(
        icon: (@Composable () -> Unit)?,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        content: (@Composable () -> Unit)?,
    ) {
        var expanded by remember { mutableStateOf(false) }
        ChainOfThoughtStepContent(
            icon = icon,
            label = label,
            extra = extra,
            onClick = onClick,
            collapsedAdaptiveWidth = collapsedAdaptiveWidth,
            expanded = expanded,
            onExpandedChange = { expanded = it },
            contentVisible = expanded,
            content = content,
        )
    }

    @Composable
    override fun ControlledChainOfThoughtStep(
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        icon: (@Composable () -> Unit)?,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        contentVisible: Boolean,
        content: (@Composable () -> Unit)?,
    ) {
        ChainOfThoughtStepContent(
            icon = icon,
            label = label,
            extra = extra,
            onClick = onClick,
            collapsedAdaptiveWidth = collapsedAdaptiveWidth,
            expanded = expanded,
            onExpandedChange = onExpandedChange,
            contentVisible = contentVisible,
            content = content,
        )
    }

    @Composable
    private fun ChainOfThoughtStepContent(
        icon: (@Composable () -> Unit)?,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: (@Composable () -> Unit)?,
    ) {
        when (style) {
            ChainOfThoughtStyle.CARD -> CardStepContent(
                icon = icon,
                label = label,
                extra = extra,
                onClick = onClick,
                collapsedAdaptiveWidth = collapsedAdaptiveWidth,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                contentVisible = contentVisible,
                content = content,
            )
            ChainOfThoughtStyle.TEXT -> TextStepContent(
                icon = icon,
                label = label,
                extra = extra,
                onClick = onClick,
                expanded = expanded,
                onExpandedChange = onExpandedChange,
                contentVisible = contentVisible,
                content = content,
            )
        }
    }

    @Composable
    private fun TextStepContent(
        icon: (@Composable () -> Unit)?,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)?,
        onClick: (() -> Unit)?,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: (@Composable () -> Unit)?,
    ) {
        val hasContent = content != null
        val showContent = contentVisible && hasContent
        val iconColumnWidth = style.iconColumnWidth

        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (onClick != null) {
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
                        } else if (hasContent) {
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable { onExpandedChange(!expanded) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(vertical = 4.dp)
                    .padding(end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(iconColumnWidth),
                    contentAlignment = Alignment.Center,
                ) {
                    if (icon != null) {
                        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { icon() }
                    } else {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant),
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    label()
                }
                if (extra != null) {
                    extra()
                }
                if (onClick != null || hasContent) {
                    RotatingChevron(expanded = onClick == null && expanded)
                }
            }

            AnimatedVisibility(
                visible = showContent,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            val x = (iconColumnWidth / 2).toPx()
                            drawLine(
                                color = lineColor,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                        .padding(start = iconColumnWidth + 8.dp, top = 2.dp, bottom = 8.dp),
                ) {
                    content?.invoke()
                }
            }
        }
    }

    @Composable
    private fun CardStepContent(
        icon: (@Composable () -> Unit)?,
        label: @Composable () -> Unit,
        extra: (@Composable () -> Unit)?,
        onClick: (() -> Unit)?,
        collapsedAdaptiveWidth: Boolean,
        expanded: Boolean,
        onExpandedChange: (Boolean) -> Unit,
        contentVisible: Boolean,
        content: (@Composable () -> Unit)?,
    ) {
        val hasContent = content != null
        val shouldFillMaxWidth = !collapsedAdaptiveWidth || contentVisible

        Column(
            modifier = if (shouldFillMaxWidth) Modifier.fillMaxWidth() else Modifier,
        ) {
            Row(
                modifier = Modifier
                    .drawBehind {
                        val x = 12.dp.toPx()
                        val centerY = size.height / 2
                        val gap = 10.dp.toPx()
                        val strokeWidth = 1.dp.toPx()
                        if (!isFirst) {
                            drawLine(lineColor, Offset(x, 0f), Offset(x, centerY - gap), strokeWidth)
                        }
                        if (!isLast || (contentVisible && hasContent)) {
                            drawLine(lineColor, Offset(x, centerY + gap), Offset(x, size.height), strokeWidth)
                        }
                    }
                    .then(if (shouldFillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                    .then(
                        if (onClick != null) {
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
                        } else if (hasContent) {
                            Modifier.clip(RoundedCornerShape(8.dp)).clickable { onExpandedChange(!expanded) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                    Box(modifier = Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                        if (icon != null) {
                            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { icon() }
                        } else {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.onSurfaceVariant),
                            )
                        }
                    }
                }
                Box(modifier = if (shouldFillMaxWidth) Modifier.weight(1f) else Modifier) {
                    label()
                }
                if (extra != null) {
                    extra()
                }
                if (onClick != null) {
                    Icon(
                        imageVector = NyxIcons.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (hasContent) {
                    Icon(
                        imageVector = if (expanded) NyxIcons.ChevronUp else NyxIcons.ChevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AnimatedVisibility(
                visible = contentVisible && hasContent,
                enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                Box(
                    modifier = Modifier
                        .then(if (shouldFillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                        .drawBehind {
                            if (!isLast) {
                                val x = 12.dp.toPx()
                                drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                            }
                        }
                        .padding(start = 32.dp, top = 2.dp, bottom = 8.dp),
                ) {
                    content?.invoke()
                }
            }
        }
    }
}

private val boldTitleRegex = Regex("""^\*\*(.+?)\*\*\s*$""")
private val headingTitleRegex = Regex("""^#{1,6}\s+(.+?)\s*$""")

internal fun String.extractThinkingTitle(): String? {
    for (raw in lineSequence().toList().asReversed()) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) continue
        boldTitleRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 2..48 }?.let { return it }
        headingTitleRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 2..48 }?.let { return it }
    }
    return null
}

internal fun formatDurationSeconds(ms: Long): String =
    String.format(Locale.US, "%.1fs", (ms.coerceAtLeast(0L)) / 1000.0)

internal fun formatChineseThinkingSeconds(ms: Long): String =
    String.format(Locale.US, "思考了 %.1f 秒", (ms.coerceAtLeast(0L)) / 1000.0)

private enum class ReasoningCardState(val expanded: Boolean) {
    Collapsed(false),
    Preview(true),
    Expanded(true),
}

@Composable
internal fun ChainOfThoughtScope.CotReasoningStep(
    thought: String,
    thinking: Boolean,
    durationMs: Long?,
    foldThought: Boolean,
    font: FontFamily?,
    collapsedAdaptiveWidth: Boolean = false,
) {
    val previewWhileLoading = style == ChainOfThoughtStyle.CARD || thinking
    val scrollState = rememberScrollState()
    var cardState by remember(foldThought) {
        mutableStateOf(
            when {
                thinking && previewWhileLoading -> ReasoningCardState.Preview
                !thinking && !foldThought -> ReasoningCardState.Expanded
                else -> ReasoningCardState.Collapsed
            },
        )
    }
    LaunchedEffect(thinking, foldThought) {
        cardState = when {
            thinking && previewWhileLoading -> if (cardState == ReasoningCardState.Expanded) ReasoningCardState.Expanded else ReasoningCardState.Preview
            thinking -> cardState
            !foldThought -> ReasoningCardState.Expanded
            else -> ReasoningCardState.Collapsed
        }
    }
    LaunchedEffect(thought, thinking, cardState) {
        if (thinking && cardState == ReasoningCardState.Preview) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    val startAnchor = remember { System.currentTimeMillis() }
    val liveElapsedMs by produceState(durationMs ?: 0L, thinking, durationMs) {
        if (!thinking) {
            value = durationMs ?: 0L
        } else {
            while (true) {
                value = (System.currentTimeMillis() - startAnchor).coerceAtLeast(0L)
                delay(100)
            }
        }
    }

    val extractedTitle = remember(thought) { thought.extractThinkingTitle() }
    val labelText = when {
        thinking && extractedTitle != null -> "思考中 · $extractedTitle"
        thinking -> "思考中"
        durationMs != null && durationMs >= 100L -> formatChineseThinkingSeconds(durationMs)
        cardState == ReasoningCardState.Expanded -> "思考过程 · 收起"
        else -> "思考过程 · 展开"
    }

    ControlledChainOfThoughtStep(
        expanded = cardState == ReasoningCardState.Expanded,
        onExpandedChange = { next ->
            cardState = if (thinking && previewWhileLoading) {
                if (next) ReasoningCardState.Expanded else ReasoningCardState.Preview
            } else {
                if (next) ReasoningCardState.Expanded else ReasoningCardState.Collapsed
            }
        },
        icon = {
            Icon(
                imageVector = NyxIcons.IdeaBulb,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = stepIconTint(cardTint = MaterialTheme.colorScheme.secondary),
            )
        },
        label = {
            Text(
                text = labelText,
                style = stepLabelTextStyle.copy(fontFamily = font),
                color = stepLabelColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.shimmerLabel(thinking),
            )
        },
        extra = if (thinking && liveElapsedMs >= 100L) {
            {
                Text(
                    text = formatDurationSeconds(liveElapsedMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = stepLabelColor(),
                    modifier = Modifier.shimmerLabel(true),
                )
            }
        } else {
            null
        },
        collapsedAdaptiveWidth = collapsedAdaptiveWidth,
        contentVisible = cardState != ReasoningCardState.Collapsed,
        content = {
            val fadePx = 44f
            val baseMod = Modifier.fillMaxWidth()
            val previewMod = if (cardState == ReasoningCardState.Preview) {
                baseMod
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val topRatio = (fadePx / size.height).coerceIn(0f, 0.35f)
                        val bottomRatio = (1f - fadePx / size.height).coerceIn(0.65f, 1f)
                        val brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            topRatio to Color.Black,
                            bottomRatio to Color.Black,
                            1f to Color.Transparent,
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(brush = brush, size = Size(size.width, size.height), blendMode = BlendMode.DstIn)
                        }
                    }
                    .heightIn(max = 100.dp)
                    .verticalScroll(scrollState)
            } else {
                baseMod
            }
            StepContentBlock {
                Box(previewMod) {
                    val color = MaterialTheme.colorScheme.onSurfaceVariant
                    CompositionLocalProvider(LocalContentColor provides color) {
                        Markdown(
                            text = thought,
                            font = font,
                            streaming = thinking,
                            textColor = color,
                            textStyle = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
    )
}
