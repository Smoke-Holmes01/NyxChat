package io.nyxchat.android

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

data class Block(val code: Boolean, val language: String, val body: String)

private val fenceStart = Regex("^ {0,3}(\u0060{3,}|~{3,})(.*)$")

// Keep source offsets so copying and saving preserve CRLF, tabs and trailing newlines.
// Only a fence of the same character and at least the opening width can close a block.
fun blocks(text: String): List<Block> = buildList {
    var cursor = 0
    var start = 0
    var fence = ""
    var language = ""
    fun prose(end: Int) {
        val body = text.substring(start, end).trim('\r', '\n')
        if (body.isNotEmpty()) add(Block(false, "", body))
    }
    while (cursor < text.length) {
        val end = text.indexOfAny(charArrayOf('\r', '\n'), cursor).let { if (it == -1) text.length else it }
        val next = when {
            end == text.length -> end
            text[end] == '\r' && text.getOrNull(end + 1) == '\n' -> end + 2
            else -> end + 1
        }
        val line = text.substring(cursor, end)
        if (fence.isEmpty()) {
            val open = fenceStart.matchEntire(line)
            if (open != null) {
                val (marker, info) = open.destructured
                if (marker.first() != '\u0060' || '\u0060' !in info) {
                    prose(cursor)
                    fence = marker
                    language = info.trim()
                    start = next
                }
            }
        } else {
            val marker = line.trimStart(' ').trimEnd(' ', '\t')
            if (line.indexOfFirst { it != ' ' } in 0..3 && marker.length >= fence.length && marker.all { it == fence[0] }) {
                add(Block(true, language, text.substring(start, cursor)))
                fence = ""
                start = next
            }
        }
        cursor = next
    }
    if (fence.isEmpty()) prose(text.length) else add(Block(true, language, text.substring(start)))
}

internal fun Block.lang() = language.takeWhile { !it.isWhitespace() }.lowercase()

internal fun Block.filename(): String {
    val ext = when (val id = lang()) {
        "kotlin" -> "kt"
        "python", "python3" -> "py"
        "javascript" -> "js"
        "typescript" -> "ts"
        "c++" -> "cpp"
        "csharp", "c#" -> "cs"
        "rust" -> "rs"
        "markdown" -> "md"
        "mermaid" -> "mmd"
        "bash", "shell" -> "sh"
        "ruby" -> "rb"
        "powershell" -> "ps1"
        "java", "kt", "kts", "py", "js", "ts", "tsx", "jsx", "cpp", "c", "h", "cs", "rs", "swift",
        "html", "htm", "css", "xml", "json", "yaml", "yml", "toml", "sql", "go", "sh", "md", "rb",
        "php", "dart", "lua", "csv", "vue", "r", "mmd", "ps1", "svg" -> id
        else -> "txt"
    }
    return "code.$ext"
}

internal fun Block.display(numbers: Boolean): String {
    val source = when {
        body.endsWith("\r\n") -> body.dropLast(2)
        body.endsWith('\r') || body.endsWith('\n') -> body.dropLast(1)
        else -> body
    }
    if (!numbers) return source
    val lines = source.lines()
    val width = lines.size.toString().length
    return lines.mapIndexed { i, line -> (i + 1).toString().padStart(width) + "  " + line }.joinToString("\n")
}

private val tokens = Regex("\"(?:\\\\.|[^\"\\\\]++)*+\"|'[^'\\n]*'|//[^\\n]*|#[^\\n]*|\\b(?:return|fun|val|var|const|if|else|for|while|in|class|def|function|public|private|import|from|let|true|false|null|async|await|\\d+)\\b")

internal fun highlight(code: String, numberedGutterWidth: Int = 0) = buildAnnotatedString {
    append(code)
    if (numberedGutterWidth <= 0) {
        for (match in tokens.findAll(code)) {
            val color = when (match.value.first()) {
                '"', '\'' -> Color(0xffade8be)
                '#', '/' -> Color(0xffa4a1bc)
                in '0'..'9' -> Color(0xffffc887)
                else -> Color(0xffcdb3ff)
            }
            addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
        }
    } else {
        val prefixLen = numberedGutterWidth + 2
        var lineStart = 0
        while (lineStart <= code.length) {
            val nl = code.indexOf('\n', lineStart)
            val lineEnd = if (nl == -1) code.length else nl
            val codeStart = (lineStart + prefixLen).coerceAtMost(lineEnd)
            if (codeStart > lineStart) {
                addStyle(SpanStyle(color = Color(0xFF6F6887)), lineStart, codeStart)
            }
            if (codeStart < lineEnd) {
                val slice = code.substring(codeStart, lineEnd)
                for (match in tokens.findAll(slice)) {
                    val color = when (match.value.first()) {
                        '"', '\'' -> Color(0xffade8be)
                        '#', '/' -> Color(0xffa4a1bc)
                        in '0'..'9' -> Color(0xffffc887)
                        else -> Color(0xffcdb3ff)
                    }
                    addStyle(SpanStyle(color = color), codeStart + match.range.first, codeStart + match.range.last + 1)
                }
            }
            if (nl == -1) break
            lineStart = nl + 1
        }
    }
}

private val citation = Regex("""(?<![\\!\[])\[([1-9][0-9]?)\](?![(\]:])""")
private val textColorRegex = Regex("""(?<![\w&])#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6})(?!\w)|rgba?\([^()\n]{3,40}\)""")
private val hexColorRegex = Regex("""^#([0-9a-fA-F]{3,4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$""")
private val rgbColorRegex = Regex("""^rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*(?:,\s*(\d*\.?\d+)\s*)?\)$""")

internal fun parseColorCode(code: String): Color? {
    val text = code.trim()
    hexColorRegex.matchEntire(text)?.let { match ->
        var hex = match.groupValues[1]
        if (hex.length <= 4) hex = hex.map { "$it$it" }.joinToString("")
        if (hex.length == 6) hex += "FF"
        val rgba = hex.toLong(16)
        return Color(
            red = ((rgba shr 24) and 0xFF).toInt(),
            green = ((rgba shr 16) and 0xFF).toInt(),
            blue = ((rgba shr 8) and 0xFF).toInt(),
            alpha = (rgba and 0xFF).toInt(),
        )
    }
    rgbColorRegex.matchEntire(text)?.let { match ->
        val (r, g, b) = match.groupValues.drop(1).take(3).map { it.toInt() }
        if (r > 255 || g > 255 || b > 255) return null
        val alpha = match.groupValues[4].takeIf { it.isNotEmpty() }?.toFloatOrNull() ?: 1f
        if (alpha !in 0f..1f) return null
        return Color(red = r, green = g, blue = b, alpha = (alpha * 255).roundToInt())
    }
    return null
}

internal data class InlineStylePalette(
    val linkColor: Color,
    val inlineCodeFg: Color,
    val inlineCodeBg: Color,
    val citationFg: Color,
    val citationBg: Color,
)

private val inlineTokenRegex = Regex(
    """`([^`\n]+)`|\[([^\]\n]+)\]\((https?://[^\s)]+)\)|\*\*\*([^*\n]+)\*\*\*|\*\*([^*\n]+)\*\*|__([^_\n]+)__|~~([^~\n]+)~~|(?<!\w)\*([^*\s][^*\n]*?)\*(?!\*)|(?<!\w)_([^_\s][^_\n]*?)_(?!\w)""",
)

internal fun richInline(
    raw: String,
    sourceCount: Int,
    palette: InlineStylePalette,
    streaming: Boolean = false,
    showSource: (Int) -> Unit = {},
): AnnotatedString {
    val stabilized = if (streaming) stabilizeStreamingInline(raw) else raw
    return buildAnnotatedString {
        fun appendPlainSegment(segment: String) {
            var cursor = 0
            for (colorMatch in textColorRegex.findAll(segment)) {
                val parsed = parseColorCode(colorMatch.value) ?: continue
                if (colorMatch.range.first > cursor) {
                    appendWithCitations(segment.substring(cursor, colorMatch.range.first), sourceCount, palette, showSource)
                }
                withStyle(SpanStyle(color = parsed, fontSize = 0.92.em)) { append("■ ") }
                appendWithCitations(colorMatch.value, sourceCount, palette, showSource)
                cursor = colorMatch.range.last + 1
            }
            if (cursor < segment.length) {
                appendWithCitations(segment.substring(cursor), sourceCount, palette, showSource)
            }
        }

        var pos = 0
        for (match in inlineTokenRegex.findAll(stabilized)) {
            if (match.range.first > pos) {
                appendPlainSegment(stabilized.substring(pos, match.range.first))
            }
            val code = match.groupValues[1]
            val linkText = match.groupValues[2]
            val linkUrl = match.groupValues[3]
            val boldItalic = match.groupValues[4]
            val boldA = match.groupValues[5]
            val boldB = match.groupValues[6]
            val strike = match.groupValues[7]
            val italicA = match.groupValues[8]
            val italicB = match.groupValues[9]

            when {
                code.isNotEmpty() -> {
                    val swatch = parseColorCode(code)
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 0.9.em,
                            color = palette.inlineCodeFg,
                            background = palette.inlineCodeBg,
                            fontFeatureSettings = "'calt' 0, 'liga' 0, 'clig' 0",
                        ),
                    ) {
                        if (swatch != null) {
                            withStyle(SpanStyle(color = swatch)) { append("■ ") }
                        }
                        append(code)
                    }
                }
                linkUrl.isNotEmpty() -> {
                    val styles = TextLinkStyles(
                        style = SpanStyle(color = palette.linkColor, textDecoration = TextDecoration.Underline),
                    )
                    pushLink(LinkAnnotation.Url(linkUrl, styles))
                    append(linkText)
                    pop()
                }
                boldItalic.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                    appendPlainSegment(boldItalic)
                }
                boldA.isNotEmpty() || boldB.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    appendPlainSegment(boldA.ifEmpty { boldB })
                }
                strike.isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    appendPlainSegment(strike)
                }
                italicA.isNotEmpty() || italicB.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    appendPlainSegment(italicA.ifEmpty { italicB })
                }
            }
            pos = match.range.last + 1
        }
        if (pos < stabilized.length) {
            appendPlainSegment(stabilized.substring(pos))
        }
    }
}

private fun AnnotatedString.Builder.appendWithCitations(
    value: String,
    sourceCount: Int,
    palette: InlineStylePalette,
    showSource: (Int) -> Unit,
) {
    if (sourceCount <= 0) {
        append(value)
        return
    }
    var last = 0
    for (token in citation.findAll(value)) {
        val number = token.groupValues[1].toIntOrNull() ?: continue
        if (number !in 1..sourceCount) continue
        if (token.range.first > last) append(value.substring(last, token.range.first))
        val styles = TextLinkStyles(
            style = SpanStyle(
                color = palette.citationFg,
                background = palette.citationBg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 0.85.em,
            ),
        )
        pushLink(LinkAnnotation.Clickable("source-$number", styles) { showSource(number) })
        append("[$number]")
        pop()
        last = token.range.last + 1
    }
    if (last < value.length) append(value.substring(last))
}

private fun stabilizeStreamingInline(raw: String): String {
    var result = raw
    val backticks = result.count { it == '`' }
    if (backticks % 2 == 1) {
        val idx = result.lastIndexOf('`')
        if (idx >= 0 && '\n' !in result.substring(idx)) result += "`"
    }
    val doubleStars = Regex("""\*\*""").findAll(result).count()
    if (doubleStars % 2 == 1) {
        val idx = result.lastIndexOf("**")
        if (idx >= 0 && '\n' !in result.substring(idx) && idx + 2 < result.length) result += "**"
    }
    return result
}

// Legacy helper kept for compatibility with existing callers/tests.
internal fun rich(text: String, sourceCount: Int, linkColor: Color, showSource: (Int) -> Unit): AnnotatedString {
    val palette = InlineStylePalette(
        linkColor = linkColor,
        inlineCodeFg = linkColor,
        inlineCodeBg = Color.Transparent,
        citationFg = linkColor,
        citationBg = Color.Transparent,
    )
    return richInline(text, sourceCount, palette, showSource = showSource)
}

internal sealed interface MdNode {
    data class Heading(val level: Int, val text: String) : MdNode
    data class Paragraph(val text: String) : MdNode
    data class Blockquote(val text: String) : MdNode
    data class ListGroup(val items: List<MdListItem>) : MdNode
    data class Table(
        val headers: List<String>,
        val alignments: List<TextAlign>,
        val rows: List<List<String>>,
        val source: String,
    ) : MdNode
    data class Details(val open: Boolean, val summary: String, val content: String) : MdNode
    data class Image(val alt: String, val url: String) : MdNode
    data object Divider : MdNode
}

internal data class MdListItem(
    val indent: Int,
    val marker: String,
    val checked: Boolean?,
    val text: String,
)

private val headingRegex = Regex("""^ {0,3}(#{1,6})\s+(.+?)\s*#*\s*$""")
private val hrRegex = Regex("""^ {0,3}(?:-\s*-\s*-[-\s]*|\*\s*\*\s*\*[\*\s]*|_\s*_\s*_[_\s]*)$""")
private val ulRegex = Regex("""^( *)([-*+])\s+(.*)$""")
private val olRegex = Regex("""^( *)(\d{1,4})[.)]\s+(.*)$""")
private val taskPrefixRegex = Regex("""^\[([ xX])\]\s+(.*)$""")
private val tableSepCellRegex = Regex("""^:?-{1,}:?$""")
private val standaloneImgRegex = Regex("""^!\[([^\]]*)\]\(([^\s)]+)\)$""")
private val detailsOpenRegex = Regex("""^<details(\s+open)?\s*>\s*$""", RegexOption.IGNORE_CASE)
private val summaryInlineRegex = Regex("""<summary>(.*?)</summary>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun isTableDelimiterLine(line: String): List<TextAlign>? {
    val trimmed = line.trim()
    if ('|' !in trimmed || '-' !in trimmed) return null
    val cells = splitTableRow(trimmed)
    if (cells.isEmpty() || !cells.all { tableSepCellRegex.matches(it.trim()) }) return null
    return cells.map { cell ->
        val c = cell.trim()
        when {
            c.startsWith(':') && c.endsWith(':') -> TextAlign.Center
            c.endsWith(':') -> TextAlign.End
            else -> TextAlign.Start
        }
    }
}

internal fun splitTableRow(line: String): List<String> {
    var inner = line.trim()
    if (inner.startsWith('|')) inner = inner.drop(1)
    if (inner.endsWith('|') && !inner.endsWith("\\|")) inner = inner.dropLast(1)
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var escaped = false
    var inCode = false
    for (ch in inner) {
        when {
            escaped -> {
                cur.append(ch)
                escaped = false
            }
            ch == '\\' -> escaped = true
            ch == '`' -> {
                inCode = !inCode
                cur.append(ch)
            }
            ch == '|' && !inCode -> {
                out.add(cur.toString().trim())
                cur.setLength(0)
            }
            else -> cur.append(ch)
        }
    }
    out.add(cur.toString().trim())
    return out
}

internal fun buildTableCsv(headers: List<String>, rows: List<List<String>>): String {
    fun stripMd(raw: String): String = raw
        .replace(Regex("""`([^`]*)`"""), "$1")
        .replace(Regex("""\*\*([^*]*)\*\*"""), "$1")
        .replace(Regex("""\*([^*]*)\*"""), "$1")
        .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
        .trim()

    fun escapeCsv(field: String): String {
        val clean = stripMd(field)
        return if (clean.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"${clean.replace("\"", "\"\"")}\""
        } else {
            clean
        }
    }
    return buildString {
        appendLine(headers.joinToString(",") { escapeCsv(it) })
        rows.forEach { row ->
            appendLine(row.joinToString(",") { escapeCsv(it) })
        }
    }
}

internal fun parseMarkdownNodes(text: String): List<MdNode> {
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').lines()
    val nodes = mutableListOf<MdNode>()
    var i = 0

    while (i < lines.size) {
        val raw = lines[i]
        val trimmed = raw.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        // 1. HTML <details> block
        if (trimmed.startsWith("<details", ignoreCase = true)) {
            val openAttr = trimmed.contains("open", ignoreCase = true)
            val detailLines = mutableListOf<String>()
            var j = i
            var depth = 0
            while (j < lines.size) {
                val l = lines[j]
                if (l.trim().startsWith("<details", ignoreCase = true)) depth++
                detailLines.add(l)
                if (l.contains("</details>", ignoreCase = true)) {
                    depth--
                    if (depth <= 0) {
                        j++
                        break
                    }
                }
                j++
            }
            val joined = detailLines.joinToString("\n")
            val withoutOuter = joined
                .replaceFirst(Regex("""^<details[^>]*>""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""</details>\s*$""", RegexOption.IGNORE_CASE), "")
                .trim()
            val summaryMatch = summaryInlineRegex.find(withoutOuter)
            val summaryText = summaryMatch?.groupValues?.getOrNull(1)?.trim().orEmpty().ifBlank { "详情" }
            val bodyText = if (summaryMatch != null) {
                withoutOuter.removeRange(summaryMatch.range).trim()
            } else {
                withoutOuter
            }
            nodes.add(MdNode.Details(open = openAttr, summary = summaryText, content = bodyText))
            i = j
            continue
        }

        // 2. Heading
        val hMatch = headingRegex.matchEntire(raw)
        if (hMatch != null) {
            nodes.add(MdNode.Heading(hMatch.groupValues[1].length, hMatch.groupValues[2]))
            i++
            continue
        }

        // 3. Horizontal rule
        if (hrRegex.matches(raw)) {
            nodes.add(MdNode.Divider)
            i++
            continue
        }

        // 4. Table (header line + delimiter line)
        val nextAligns = if (i + 1 < lines.size && '|' in raw) isTableDelimiterLine(lines[i + 1]) else null
        if (nextAligns != null) {
            val headers = splitTableRow(raw)
            val colCount = max(headers.size, nextAligns.size)
            val normalizedHeaders = List(colCount) { headers.getOrElse(it) { "" } }
            val normalizedAligns = List(colCount) { nextAligns.getOrElse(it) { TextAlign.Start } }
            val tableRows = mutableListOf<List<String>>()
            val sourceLines = mutableListOf(raw, lines[i + 1])
            var j = i + 2
            while (j < lines.size) {
                val rowLine = lines[j]
                if (rowLine.isBlank() || '|' !in rowLine || headingRegex.matches(rowLine) || hrRegex.matches(rowLine)) break
                sourceLines.add(rowLine)
                val cells = splitTableRow(rowLine)
                tableRows.add(List(colCount) { cells.getOrElse(it) { "" } })
                j++
            }
            nodes.add(MdNode.Table(normalizedHeaders, normalizedAligns, tableRows, sourceLines.joinToString("\n")))
            i = j
            continue
        }

        // 5. Blockquote
        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            var j = i
            while (j < lines.size && lines[j].trimStart().startsWith(">")) {
                quoteLines.add(lines[j].trimStart().removePrefix(">").removePrefix(" "))
                j++
            }
            nodes.add(MdNode.Blockquote(quoteLines.joinToString("\n")))
            i = j
            continue
        }

        // 6. Lists (unordered, ordered, task, nested)
        val ul = ulRegex.matchEntire(raw)
        val ol = if (ul == null) olRegex.matchEntire(raw) else null
        if (ul != null || ol != null) {
            val items = mutableListOf<MdListItem>()
            var j = i
            while (j < lines.size) {
                val l = lines[j]
                if (l.isBlank()) break
                val mUl = ulRegex.matchEntire(l)
                val mOl = if (mUl == null) olRegex.matchEntire(l) else null
                if (mUl != null) {
                    val indent = (mUl.groupValues[1].length / 2).coerceIn(0, 6)
                    val content = mUl.groupValues[3]
                    val task = taskPrefixRegex.matchEntire(content)
                    if (task != null) {
                        val done = task.groupValues[1].equals("x", ignoreCase = true)
                        items.add(MdListItem(indent, "•", done, task.groupValues[2]))
                    } else {
                        items.add(MdListItem(indent, "•", null, content))
                    }
                    j++
                } else if (mOl != null) {
                    val indent = (mOl.groupValues[1].length / 2).coerceIn(0, 6)
                    items.add(MdListItem(indent, "${mOl.groupValues[2]}.", null, mOl.groupValues[3]))
                    j++
                } else if (l.startsWith("  ") && items.isNotEmpty()) {
                    val prev = items.removeAt(items.lastIndex)
                    items.add(prev.copy(text = prev.text + "\n" + l.trim()))
                    j++
                } else {
                    break
                }
            }
            nodes.add(MdNode.ListGroup(items))
            i = j
            continue
        }

        // 7. Standalone image
        val imgMatch = standaloneImgRegex.matchEntire(trimmed)
        if (imgMatch != null) {
            nodes.add(MdNode.Image(imgMatch.groupValues[1], imgMatch.groupValues[2]))
            i++
            continue
        }

        // 8. Paragraph (collect until next structural block)
        val paraLines = mutableListOf(raw)
        var j = i + 1
        while (j < lines.size) {
            val next = lines[j]
            val nextTrim = next.trim()
            if (nextTrim.isEmpty() ||
                nextTrim.startsWith("<details", ignoreCase = true) ||
                headingRegex.matches(next) ||
                hrRegex.matches(next) ||
                nextTrim.startsWith(">") ||
                ulRegex.matches(next) ||
                olRegex.matches(next) ||
                standaloneImgRegex.matches(nextTrim) ||
                ('|' in next && j + 1 < lines.size && isTableDelimiterLine(lines[j + 1]) != null)
            ) {
                break
            }
            paraLines.add(next)
            j++
        }
        nodes.add(MdNode.Paragraph(paraLines.joinToString("\n")))
        i = j
    }

    return nodes
}

private val headingScales = floatArrayOf(1.48f, 1.35f, 1.22f, 1.12f, 1.02f, 0.92f)

@Composable
internal fun ReadingText(
    text: AnnotatedString,
    font: FontFamily?,
    color: Color,
    cursor: Boolean = false,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val slices = remember(text) { text.readingSlices() }
    Column {
        slices.forEachIndexed { index, slice ->
            if (cursor && index == slices.lastIndex) {
                var caret by remember { mutableStateOf<Offset?>(null) }
                val tint = MaterialTheme.colorScheme.primary
                val pulse by rememberInfiniteTransition(label = "输出").animateFloat(
                    0.28f,
                    1f,
                    infiniteRepeatable(tween(520), RepeatMode.Reverse),
                    label = "光标",
                )
                Text(
                    text = slice,
                    fontFamily = font,
                    style = style,
                    color = color,
                    textAlign = textAlign,
                    onTextLayout = { layout ->
                        caret = runCatching { layout.getCursorRect(slice.length).center }.getOrNull()
                    },
                    modifier = Modifier.drawBehind {
                        caret?.let { drawCircle(tint, 3.dp.toPx(), it + Offset(5.dp.toPx(), 0f), pulse) }
                    },
                )
            } else {
                Text(slice, fontFamily = font, style = style, color = color, textAlign = textAlign)
            }
        }
    }
}

private const val CODE_AUTO_COLLAPSE_LINES = 28

@Composable
fun Markdown(
    text: String,
    highlightQuotes: Boolean = false,
    font: FontFamily? = null,
    sourceCount: Int = 0,
    streaming: Boolean = false,
    cursor: Boolean = false,
    textColor: Color = Color.Unspecified,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    showSource: (Int) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val resolvedColor = textColor.takeOrElse { LocalContentColor.current.takeOrElse { scheme.onSurface } }
    val quoteColor = scheme.tertiary
    val palette = remember(scheme) {
        InlineStylePalette(
            linkColor = scheme.primary,
            inlineCodeFg = scheme.primary,
            inlineCodeBg = scheme.surfaceContainerHighest.copy(alpha = 0.72f),
            citationFg = scheme.onTertiaryContainer,
            citationBg = scheme.tertiaryContainer,
        )
    }

    val sections = remember(text) { blocks(text) }
    SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            sections.forEachIndexed { sectionIndex, block ->
                val isLastSection = sectionIndex == sections.lastIndex
                if (!block.code) {
                    if (!streaming && remember(block) { hasMath(block.body) }) {
                        DisableSelection {
                            RichPreview(block.body, ReadMode.PAGE, inline = true)
                        }
                    } else {
                        val nodes = remember(block.body) { parseMarkdownNodes(block.body) }
                        nodes.forEachIndexed { nodeIndex, node ->
                            val nodeCursor = cursor && isLastSection && nodeIndex == nodes.lastIndex
                            MarkdownNodeView(
                                node = node,
                                font = font,
                                baseStyle = textStyle,
                                textColor = resolvedColor,
                                quoteColor = quoteColor,
                                highlightQuotes = highlightQuotes,
                                sourceCount = sourceCount,
                                palette = palette,
                                streaming = streaming && isLastSection && nodeIndex == nodes.lastIndex,
                                cursor = nodeCursor,
                                showSource = showSource,
                            )
                        }
                    }
                } else {
                    CodeBlockCard(
                        block = block,
                        streaming = streaming && isLastSection,
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownNodeView(
    node: MdNode,
    font: FontFamily?,
    baseStyle: TextStyle,
    textColor: Color,
    quoteColor: Color,
    highlightQuotes: Boolean,
    sourceCount: Int,
    palette: InlineStylePalette,
    streaming: Boolean,
    cursor: Boolean,
    showSource: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    when (node) {
        is MdNode.Heading -> {
            val scale = headingScales.getOrElse(node.level - 1) { 1f }
            val hStyle = if (baseStyle.fontSize.isSp) {
                baseStyle.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = baseStyle.fontSize * scale,
                    lineHeight = baseStyle.fontSize * (scale * 1.3f),
                )
            } else {
                baseStyle.copy(fontWeight = FontWeight.Bold)
            }
            val styled = remember(node.text, highlightQuotes, sourceCount, palette, streaming, quoteColor) {
                richInline(node.text, sourceCount, palette, streaming, showSource).markQuotes(highlightQuotes, quoteColor)
            }
            ReadingText(styled, font, textColor, cursor = cursor, style = hStyle)
        }

        is MdNode.Paragraph -> {
            val styled = remember(node.text, highlightQuotes, sourceCount, palette, streaming, quoteColor) {
                richInline(node.text, sourceCount, palette, streaming, showSource).markQuotes(highlightQuotes, quoteColor)
            }
            ReadingText(styled, font, textColor, cursor = cursor, style = baseStyle)
        }

        is MdNode.Blockquote -> {
            val barColor = scheme.primary.copy(alpha = 0.55f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val barWidth = 3.dp.toPx()
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset.Zero,
                            size = Size(barWidth, size.height),
                            cornerRadius = CornerRadius(barWidth / 2, barWidth / 2),
                        )
                    }
                    .padding(start = 12.dp, top = 2.dp, bottom = 2.dp),
            ) {
                val styled = remember(node.text, highlightQuotes, sourceCount, palette, streaming, quoteColor) {
                    richInline(node.text, sourceCount, palette, streaming, showSource).markQuotes(highlightQuotes, quoteColor)
                }
                ReadingText(styled, font, scheme.onSurfaceVariant, cursor = cursor, style = baseStyle)
            }
        }

        is MdNode.ListGroup -> {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                node.items.forEachIndexed { idx, item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = (item.indent * 16).dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        DisableSelection {
                            if (item.checked != null) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 3.dp, end = 8.dp)
                                        .size(16.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (item.checked) scheme.primary else Color.Transparent)
                                        .border(
                                            1.5.dp,
                                            if (item.checked) scheme.primary else scheme.outlineVariant,
                                            RoundedCornerShape(4.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (item.checked) {
                                        Icon(NyxIcons.Check, null, tint = scheme.onPrimary, modifier = Modifier.size(11.dp))
                                    }
                                }
                            } else {
                                Text(
                                    text = item.marker,
                                    fontFamily = font,
                                    style = baseStyle.copy(fontWeight = FontWeight.SemiBold),
                                    color = scheme.primary,
                                    modifier = Modifier.padding(end = 8.dp).widthIn(min = 14.dp),
                                )
                            }
                        }
                        val itemStyle = if (item.checked == true) {
                            baseStyle.copy(textDecoration = TextDecoration.LineThrough)
                        } else {
                            baseStyle
                        }
                        val itemColor = if (item.checked == true) scheme.onSurfaceVariant else textColor
                        val styled = remember(item.text, highlightQuotes, sourceCount, palette, streaming, quoteColor) {
                            richInline(
                                item.text,
                                sourceCount,
                                palette,
                                streaming && idx == node.items.lastIndex,
                                showSource,
                            ).markQuotes(highlightQuotes, quoteColor)
                        }
                        Box(Modifier.weight(1f)) {
                            ReadingText(
                                text = styled,
                                font = font,
                                color = itemColor,
                                cursor = cursor && idx == node.items.lastIndex,
                                style = itemStyle,
                            )
                        }
                    }
                }
            }
        }

        is MdNode.Table -> {
            TableCard(
                table = node,
                font = font,
                baseStyle = baseStyle,
                textColor = textColor,
                palette = palette,
                sourceCount = sourceCount,
                showSource = showSource,
            )
        }

        is MdNode.Details -> {
            var expanded by rememberSaveable(node.open) { mutableStateOf(node.open) }
            val rotation by animateFloatAsState(if (expanded) 90f else 0f, tween(180), label = "details_chevron")
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(scheme.surfaceContainer.copy(alpha = 0.65f))
                    .border(1.dp, scheme.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                DisableSelection {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { expanded = !expanded }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = NyxIcons.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp).rotate(rotation),
                            tint = scheme.primary,
                        )
                        Text(
                            text = node.summary,
                            style = baseStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = textColor,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    Column(Modifier.padding(start = 22.dp, top = 6.dp, bottom = 4.dp)) {
                        if (node.content.isNotBlank()) {
                            val styled = remember(node.content, sourceCount, palette) {
                                richInline(node.content, sourceCount, palette, false, showSource)
                            }
                            ReadingText(styled, font, textColor, style = baseStyle)
                        }
                    }
                }
            }
        }

        is MdNode.Image -> {
            DisableSelection {
                AsyncImage(
                    model = node.url,
                    contentDescription = node.alt.ifBlank { "图片" },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .widthIn(min = 120.dp, max = 360.dp)
                        .heightIn(min = 80.dp, max = 280.dp),
                )
            }
        }

        MdNode.Divider -> {
            DisableSelection {
                HorizontalDivider(
                    color = scheme.outlineVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun TableCard(
    table: MdNode.Table,
    font: FontFamily?,
    baseStyle: TextStyle,
    textColor: Color,
    palette: InlineStylePalette,
    sourceCount: Int,
    showSource: (Int) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val save = LocalSaveFile.current
    var copied by remember(table.source) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    val csv = remember(table) { buildTableCsv(table.headers, table.rows) }
    val colCount = table.headers.size
    val colWidths = remember(table) {
        List(colCount) { col ->
            val maxChars = max(
                table.headers.getOrElse(col) { "" }.length,
                table.rows.maxOfOrNull { it.getOrElse(col) { "" }.length } ?: 0,
            )
            (maxChars * 10 + 28).coerceIn(88, 230).dp
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(14.dp))
            .background(scheme.surfaceContainer),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(scheme.surfaceContainerHighest)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(NyxIcons.Table, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "表格",
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (copied) NyxIcons.Check else NyxIcons.Copy,
                        contentDescription = "复制表格",
                        tint = if (copied) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { copied = copyText(context, table.source) }
                            .padding(4.dp)
                            .size(16.dp),
                    )
                    Icon(
                        imageVector = NyxIcons.Download,
                        contentDescription = "导出 CSV",
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { save(SaveFile.TableCsv(csv)) }
                            .padding(4.dp)
                            .size(16.dp),
                    )
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.7f))

        Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            // Header Row
            Row(
                modifier = Modifier.background(scheme.surfaceContainerHigh.copy(alpha = 0.6f)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                table.headers.forEachIndexed { colIdx, header ->
                    val align = table.alignments.getOrElse(colIdx) { TextAlign.Start }
                    val styled = remember(header, sourceCount, palette) {
                        richInline(header, sourceCount, palette, false, showSource)
                    }
                    Box(
                        modifier = Modifier
                            .width(colWidths[colIdx])
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        ReadingText(
                            text = styled,
                            font = font,
                            color = textColor,
                            style = baseStyle.copy(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
                            textAlign = align,
                        )
                    }
                }
            }
            table.rows.forEachIndexed { rowIdx, row ->
                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.45f))
                Row(
                    modifier = Modifier.background(
                        if (rowIdx % 2 == 1) scheme.surfaceContainerHigh.copy(alpha = 0.22f) else Color.Transparent,
                    ),
                    verticalAlignment = Alignment.Top,
                ) {
                    row.forEachIndexed { colIdx, cell ->
                        val align = table.alignments.getOrElse(colIdx) { TextAlign.Start }
                        val styled = remember(cell, sourceCount, palette) {
                            richInline(cell, sourceCount, palette, false, showSource)
                        }
                        Box(
                            modifier = Modifier
                                .width(colWidths[colIdx])
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        ) {
                            ReadingText(
                                text = styled,
                                font = font,
                                color = textColor,
                                style = baseStyle.copy(fontSize = 13.sp, lineHeight = 18.5.sp),
                                textAlign = align,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    block: Block,
    streaming: Boolean,
) {
    val context = LocalContext.current
    val tokens = LocalNyxTokens.current
    val lang = block.lang()
    val canPreviewHtml = !streaming && lang in setOf("html", "htm", "svg")

    if (!streaming && lang == "mermaid") {
        DisableSelection {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RichPreview(block.body, ReadMode.GRAPH, inline = true)
                PreviewButton(block.body, ReadMode.GRAPH)
            }
        }
    }
    if (!streaming && lang in listOf("html", "htm")) {
        DisableSelection {
            PreviewButton(block.body, ReadMode.HTML)
        }
    }

    var numbers by remember(block) { mutableStateOf(false) }
    var wrap by remember(block) { mutableStateOf(false) }
    var collapsed by remember(block, streaming) { mutableStateOf(!streaming && lang == "mermaid") }
    var inlinePreview by remember(block, canPreviewHtml) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val save = LocalSaveFile.current
    var copied by remember(block) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val cleanCode = remember(block.body) {
        block.display(false).replace("\r\n", "\n").replace('\r', '\n')
    }
    val codeLines = remember(cleanCode) { cleanCode.lines() }
    val lineCount = codeLines.size

    ReadingSurface(
        tall = !collapsed && remember(block) { block.body.needsSlices() },
        color = tokens.codeBg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFF343046)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.codeHeaderBg, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = block.language.ifBlank { "plaintext" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = Color(0xFFA29BB8),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (streaming) {
                        DotLoading(size = 8.dp, color = Color(0xFFCDB3FF), modifier = Modifier.padding(end = 6.dp))
                    } else {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (canPreviewHtml) {
                                IconButton(onClick = { inlinePreview = !inlinePreview }, modifier = Modifier.size(30.dp)) {
                                    Icon(
                                        imageVector = if (inlinePreview) NyxIcons.Code else NyxIcons.Eye,
                                        contentDescription = if (inlinePreview) "查看源码" else "内联预览",
                                        tint = Color(0xFFB7AFCC),
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                            IconButton(onClick = { save(SaveFile.Code(block)) }, modifier = Modifier.size(30.dp)) {
                                Icon(
                                    imageVector = NyxIcons.Download,
                                    contentDescription = "下载代码",
                                    tint = Color(0xFFB7AFCC),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            IconButton(onClick = { copied = copyText(context, block.body) }, modifier = Modifier.size(30.dp)) {
                                Icon(
                                    imageVector = if (copied) NyxIcons.Check else NyxIcons.Copy,
                                    contentDescription = "复制代码",
                                    tint = if (copied) Color(0xFF6BE09E) else Color(0xFFCDB3FF),
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                            Box {
                                IconButton({ menu = true }, Modifier.size(30.dp)) {
                                    Icon(NyxIcons.MoreVert, "代码选项", tint = Color(0xFFB7AFCC), modifier = Modifier.size(15.dp))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem({ Text(if (collapsed) "展开代码" else "折叠代码") }, { collapsed = !collapsed; menu = false })
                                    DropdownMenuItem({ Text(if (numbers) "隐藏行号" else "显示行号") }, { numbers = !numbers; menu = false })
                                    DropdownMenuItem({ Text(if (wrap) "横向滚动" else "自动换行") }, { wrap = !wrap; menu = false })
                                    DropdownMenuItem({ Text("保存代码") }, { menu = false; save(SaveFile.Code(block)) })
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = Color(0xFF2B2738))

            if (!collapsed) {
                if (canPreviewHtml && inlinePreview) {
                    DisableSelection {
                        val htmlPayload = remember(cleanCode, lang) {
                            if (lang == "svg") {
                                """<!DOCTYPE html><html><body style="margin:0;display:flex;justify-content:center;align-items:center;min-height:100vh;">$cleanCode</body></html>"""
                            } else {
                                cleanCode
                            }
                        }
                        Box(Modifier.padding(8.dp)) {
                            RichPreview(htmlPayload, ReadMode.HTML, inline = true)
                        }
                    }
                } else {
                    val displayCode = remember(block.body, numbers) {
                        block.display(numbers).replace("\r\n", "\n").replace('\r', '\n')
                    }
                    val gutterWidth = if (numbers) lineCount.toString().length else 0
                    val highlighted = remember(displayCode, gutterWidth) { highlight(displayCode, gutterWidth) }
                    val slices = remember(highlighted, wrap) { highlighted.readingSlices(wrap) }
                    val scrollMod = if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())

                    Column(scrollMod.padding(12.dp)) {
                        slices.forEach { slice ->
                            Text(
                                text = slice,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFEAE6F5),
                                fontSize = 12.5.sp,
                                lineHeight = 18.5.sp,
                            )
                        }
                    }
                }
            }

            if (!streaming && (collapsed || lineCount > CODE_AUTO_COLLAPSE_LINES)) {
                DisableSelection {
                    HorizontalDivider(color = Color(0xFF252132))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { collapsed = !collapsed }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (collapsed) NyxIcons.ChevronDown else NyxIcons.ChevronUp,
                            contentDescription = null,
                            tint = Color(0xFFA29BB8),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (collapsed) "展开代码（共 $lineCount 行）" else "收起代码",
                            color = Color(0xFFA29BB8),
                            fontSize = 11.5.sp,
                        )
                    }
                }
            }
        }
    }
}
