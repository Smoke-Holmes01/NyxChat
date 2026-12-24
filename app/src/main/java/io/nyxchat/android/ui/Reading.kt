package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.abs

private val separator = Regex("""\r?\n(?:[ \t]*\r?\n)+""")
private val quotes = Regex("""“[^”\n]{1,2048}”|「[^」\n]{1,2048}」|『[^』\n]{1,2048}』|"[^"\n]{1,2048}"|‘[^’\n]{1,2048}’""")

internal fun String.paragraphs(): List<String> {
    if (contains("```") || contains("~~~") || hasMath(this)) return listOf(this)
    val lines = lines()
    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    var inDetails = 0
    fun flush() {
        val text = current.toString().trim()
        if (text.isNotEmpty()) chunks.add(text)
        current.setLength(0)
    }
    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.startsWith("<details", ignoreCase = true)) inDetails++
        if (inDetails > 0) {
            if (current.isNotEmpty()) current.append('\n')
            current.append(line)
            if (trimmed.contains("</details>", ignoreCase = true)) inDetails = (inDetails - 1).coerceAtLeast(0)
            continue
        }
        if (trimmed.isEmpty()) {
            flush()
        } else {
            if (current.isNotEmpty()) current.append('\n')
            current.append(line)
        }
        if (chunks.size >= 79) {
            val idx = indexOf(line)
            // Cap max split count to 80 bubbles like before
        }
    }
    flush()
    if (chunks.size > 80) {
        return split(separator, limit = 80).filter { it.isNotBlank() }.ifEmpty { listOf(this) }
    }
    return chunks.ifEmpty { listOf(this) }
}

// Older renderers can stop painting far from the origin of a tall Surface.
// Bound each text layout without modifying the underlying message.
internal fun AnnotatedString.readingSlices(wrap: Boolean = true): List<AnnotatedString> {
    if (length < 96) return listOf(this)
    val source = this
    val characters by lazy { java.text.BreakIterator.getCharacterInstance().apply { setText(source.text) } }
    return buildList {
        var start = 0
        while (start < source.length) {
            val limit = if (wrap) start + minOf(source.length - start, 4096) else source.length
            var end = start
            var newline = -1
            var lines = 0
            while (end < limit) {
                if (source[end++] == '\n') {
                    newline = end
                    if (++lines == 96) break
                }
            }
            if (end == source.length) {
                add(if (start == 0) source else source.subSequence(start, end))
                break
            }
            if (newline > start) {
                // The next Text supplies the line break between the two layouts.
                var cut = newline - 1
                if (cut > start && source[cut - 1] == '\r') cut--
                add(source.subSequence(start, cut))
                start = newline
            } else {
                if (!characters.isBoundary(end)) {
                    val before = characters.preceding(end)
                    end = if (before > start) before else characters.following(start)
                }
                add(source.subSequence(start, end))
                start = end
            }
        }
    }
}

internal fun String.needsSlices() = length > 4096 || count { it == '\n' || it == '\r' } >= 96

// A single clipped layer spanning a very tall Markdown block loses its lower
// content on older Android versions. Keep the background in the parent canvas.
@Composable
internal fun ReadingSurface(
    tall: Boolean,
    modifier: Modifier,
    color: Color,
    shape: RoundedCornerShape,
    border: BorderStroke?,
    shadowElevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    if (tall) {
        Box(modifier.drawBehind {
            val outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(outline, color)
            if (border != null) drawOutline(outline, border.brush, style = Stroke(border.width.toPx()))
        }, propagateMinConstraints = true) { content() }
    } else {
        Surface(modifier, shape, color, border = border, shadowElevation = shadowElevation, content = content)
    }
}

/**
 * Clips drawing operations without assigning an outline layer path.
 * Prevents Android float-precision hit-test truncation below 8192px on tall messages.
 */
internal fun Modifier.clipDrawing(
    shape: Shape,
    backgroundColor: Color = Color.Transparent,
    border: BorderStroke? = null,
): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    onDrawWithContent {
        if (backgroundColor.alpha > 0f) {
            drawOutline(outline, backgroundColor)
        }
        clipPath(path) {
            this@onDrawWithContent.drawContent()
        }
        if (border != null) {
            drawOutline(outline, border.brush, style = Stroke(border.width.toPx()))
        }
    }
}

internal fun AnnotatedString.markQuotes(enabled: Boolean, quoteColor: Color? = null): AnnotatedString {
    if (!enabled) return this
    val style = if (quoteColor != null) {
        SpanStyle(color = quoteColor, fontWeight = FontWeight.Medium)
    } else {
        SpanStyle(fontWeight = FontWeight.Bold)
    }
    return buildAnnotatedString {
        append(this@markQuotes)
        for (hit in quotes.findAll(this@markQuotes.text))
            addStyle(style, hit.range.first, hit.range.last + 1)
    }
}

@Composable
internal fun StepContainer(cards: Boolean, content: @Composable () -> Unit) {
    val tokens = LocalNyxTokens.current
    if (!cards) content()
    else Surface(
        shape = RoundedCornerShape(16.dp),
        color = tokens.glassTint,
        border = BorderStroke(1.dp, tokens.cardBorder),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
}

internal fun Modifier.mapSwipe(enabled: Boolean, open: () -> Unit): Modifier {
    if (!enabled) return this
    return pointerInput(Unit) {
        val distance = 80.dp.toPx()
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false)
            var enough = false
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.singleOrNull() ?: break
                if (change.isConsumed || first.id != change.id) break
                val offset = change.position - first.position
                if (abs(offset.y) > distance / 2 || offset.x > viewConfiguration.touchSlop) break
                if (offset.x < -distance) enough = true
                if (enough || (offset.x < -viewConfiguration.touchSlop && -offset.x > abs(offset.y))) change.consume()
                if (!change.pressed) {
                    if (enough) open()
                    break
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.ReadingNavigation(
    side: String?, state: LazyListState, messages: List<HistoryItem>, follow: Boolean, jump: (String?) -> Unit,
) {
    if (side == "off" || messages.isEmpty()) return
    val manual = side != null
    val scheme = MaterialTheme.colorScheme
    val tokens = LocalNyxTokens.current
    Column(Modifier.align(if (side == "left") Alignment.BottomStart else Alignment.BottomEnd).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        @Composable fun button(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, index: Int, end: Boolean = false) {
            SmallFloatingActionButton(
                onClick = { jump(if (end) null else messages[index].id) },
                containerColor = tokens.glassSurfaceStrong,
                contentColor = scheme.primary,
                shape = CircleShape,
                modifier = Modifier.border(1.dp, glassBorderBrush(tokens), CircleShape),
            ) { Icon(icon, label, Modifier.size(18.dp)) }
        }
        if (manual) {
            val targets by remember(state, messages) {
                derivedStateOf {
                    val position = state.firstVisibleItemIndex
                    val before = (position - 1 downTo 0).firstOrNull { messages.getOrNull(it)?.role == USER }
                    val after = (position + 1..messages.lastIndex).firstOrNull { messages[it].role == USER }
                    before to after
                }
            }
            val (previous, next) = targets
            if (previous != null) button("上一条提问", NyxIcons.ArrowUp, previous)
            if (next != null && state.canScrollForward) button("下一条提问", NyxIcons.ArrowDown, next)
        }
        if ((!follow || manual) && state.canScrollForward) button("回到底部", NyxIcons.ChevronDown, messages.lastIndex, true)
    }
}
