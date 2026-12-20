package io.nyxchat.android

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*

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
        "php", "dart", "lua", "csv", "vue", "r", "mmd", "ps1" -> id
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
private val emphasis = Regex("\\*\\*([^*\\n]+)\\*\\*|\u0060([^\u0060\\n]+)\u0060")

internal fun highlight(code: String) = buildAnnotatedString {
    append(code)
    for (match in tokens.findAll(code)) {
        val color = when (match.value.first()) {
            '"', '\'' -> Color(0xffade8be)
            '#', '/' -> Color(0xffa4a1bc)
            in '0'..'9' -> Color(0xffffc887)
            else -> Color(0xffcdb3ff)
        }
        addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
    }
}

private val citation = Regex("""(?<![\\!\[])\[([1-9][0-9]?)\](?![(\]:])""")

internal fun rich(text: String, sourceCount: Int, linkColor: Color, showSource: (Int) -> Unit) = buildAnnotatedString {
    fun prose(value: String) {
        val start = length
        append(value)
        if (sourceCount == 0) return
        for (token in citation.findAll(value)) {
            val number = token.groupValues[1].toInt()
            if (number > sourceCount) continue
            val styles = TextLinkStyles(style = SpanStyle(color = linkColor, fontWeight = FontWeight.Bold))
            addLink(LinkAnnotation.Clickable("source-$number", styles) { showSource(number) },
                start + token.range.first, start + token.range.last + 1)
        }
    }
    text.lines().forEachIndexed { index, raw ->
        if (index != 0) append('\n')
        val heading = raw.startsWith("#") && raw.dropWhile { it == '#' }.startsWith(' ')
        val line = when {
            heading -> raw.trimStart('#', ' ')
            raw.startsWith("- ") || raw.startsWith("* ") -> "• " + raw.drop(2)
            raw.startsWith("> ") -> "▎ " + raw.drop(2)
            else -> raw
        }
        if (heading) pushStyle(SpanStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold))
        var pos = 0
        for (match in emphasis.findAll(line)) {
            prose(line.substring(pos, match.range.first))
            val bold = match.groupValues[1].isNotEmpty()
            withStyle(if (bold) SpanStyle(fontWeight = FontWeight.Bold) else SpanStyle(fontFamily = FontFamily.Monospace)) {
                if (bold) prose(match.groupValues[1]) else append(match.groupValues[2])
            }
            pos = match.range.last + 1
        }
        prose(line.substring(pos))
        if (heading) pop()
    }
}

@Composable
internal fun ReadingText(text: AnnotatedString, font: FontFamily?, color: Color, cursor: Boolean = false) {
    val slices = remember(text) { text.readingSlices() }
    SelectionContainer {
        Column {
            slices.forEachIndexed { index, slice ->
                val style = MaterialTheme.typography.bodyLarge
                if (cursor && index == slices.lastIndex) {
                    var caret by remember { mutableStateOf<Offset?>(null) }
                    val tint = MaterialTheme.colorScheme.primary
                    val pulse by rememberInfiniteTransition(label = "输出").animateFloat(.28f, 1f,
                        infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "光标")
                    Text(slice, fontFamily = font, style = style, color = color,
                        onTextLayout = { layout -> caret = layout.getCursorRect(slice.length).center },
                        modifier = Modifier.drawBehind {
                            caret?.let { drawCircle(tint, 3.dp.toPx(), it + Offset(5.dp.toPx(), 0f), pulse) }
                        })
                } else Text(slice, fontFamily = font, style = style, color = color)
            }
        }
    }
}

@Composable
fun Markdown(text: String, highlightQuotes: Boolean = false, font: FontFamily? = null,
    sourceCount: Int = 0, streaming: Boolean = false, cursor: Boolean = false, showSource: (Int) -> Unit = {}) {
    val context = LocalContext.current
    val tokens = LocalNyxTokens.current
    val linkColor = MaterialTheme.colorScheme.primary
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val sections = remember(text) { blocks(text) }
        sections.forEachIndexed { index, block ->
            if (!block.code) {
                if (!streaming && remember(block) { hasMath(block.body) }) RichPreview(block.body, ReadMode.PAGE, inline = true)
                else {
                    val styled = remember(block, highlightQuotes, sourceCount, linkColor, showSource) {
                        rich(block.body, sourceCount, linkColor, showSource).markQuotes(highlightQuotes)
                    }
                    ReadingText(styled, font, MaterialTheme.colorScheme.onSurface, cursor && index == sections.lastIndex)
                }
            } else {
                val lang = block.lang()
                if (!streaming && lang == "mermaid") {
                    RichPreview(block.body, ReadMode.GRAPH, inline = true)
                    PreviewButton(block.body, ReadMode.GRAPH)
                }
                if (!streaming && lang in listOf("html", "htm")) PreviewButton(block.body, ReadMode.HTML)
                var numbers by remember(block) { mutableStateOf(false) }
                var wrap by remember(block) { mutableStateOf(false) }
                var collapsed by remember(block, streaming) { mutableStateOf(!streaming && lang == "mermaid") }
                var menu by remember { mutableStateOf(false) }
                val save = LocalSaveFile.current
                var copied by remember(block) { mutableStateOf(false) }
                LaunchedEffect(copied) {
                    if (copied) {
                        delay(1500)
                        copied = false
                    }
                }
                ReadingSurface(
                    tall = !collapsed && remember(block) { block.body.needsSlices() },
                    color = tokens.codeBg,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Color(0xFF343046)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(tokens.codeHeaderBg, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                block.language.ifBlank { "code" },
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = Color(0xFF9A94AD),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (streaming && index == sections.lastIndex) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = Color(0xFFCDB3FF), strokeWidth = 2.dp)
                            }
                            if (!streaming) Box {
                                IconButton({ menu = true }, Modifier.size(32.dp)) {
                                    Icon(NyxIcons.MoreVert, "代码选项", tint = Color.White, modifier = Modifier.size(16.dp))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem({ Text(if (collapsed) "展开代码" else "折叠代码") }, { collapsed = !collapsed; menu = false })
                                    DropdownMenuItem({ Text(if (numbers) "隐藏行号" else "显示行号") }, { numbers = !numbers; menu = false })
                                    DropdownMenuItem({ Text(if (wrap) "横向滚动" else "自动换行") }, { wrap = !wrap; menu = false })
                                    DropdownMenuItem({ Text("保存代码") }, { menu = false; save(SaveFile.Code(block)) })
                                }
                            }
                            if (!streaming) Row(
                                modifier = Modifier
                                    .clickable {
                                        copied = copyText(context, block.body)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (copied) NyxIcons.Check else NyxIcons.Copy,
                                    contentDescription = "复制代码",
                                    tint = Color(0xFFCDB3FF),
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (copied) "已复制" else "复制代码",
                                    color = Color(0xFFCDB3FF),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                        HorizontalDivider(color = Color(0xFF2B2738))
                        if (!collapsed) SelectionContainer {
                            val code = remember(block, numbers) {
                                highlight(block.display(numbers).replace("\r\n", "\n").replace('\r', '\n'))
                            }
                            val slices = remember(code, wrap) { code.readingSlices(wrap) }
                            val scroll = if (wrap) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())
                            Column(scroll.padding(12.dp)) {
                                slices.forEach { slice ->
                                    Text(slice, fontFamily = FontFamily.Monospace, color = Color(0xFFEAE6F5),
                                        fontSize = 13.sp, lineHeight = 19.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
