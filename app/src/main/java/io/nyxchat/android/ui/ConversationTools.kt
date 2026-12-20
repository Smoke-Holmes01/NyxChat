package io.nyxchat.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.core.graphics.withTranslation
import androidx.core.graphics.createBitmap
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.text.style.TextOverflow
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EffortSlider(value: String?, conversation: Boolean, finished: (() -> Unit)? = null, select: (String?) -> Unit) {
    Column {
        val items = buildList {
            if (conversation) add(null to "跟随助手")
            add((if (conversation) "default" else null) to "模型默认")
            add("low" to "低")
            add("medium" to "中")
            add("high" to "高")
        }
        val index = items.indexOfFirst { it.first == value }.coerceAtLeast(0)
        NyxSlider(index.toFloat(), { select(items[it.roundToInt()].first) },
            0f..items.lastIndex.toFloat(), items.size - 2, onValueChangeFinished = finished)
        Row(Modifier.fillMaxWidth()) {
            items.forEachIndexed { position, (id, label) ->
                val flash = remember { Animatable(0f) }
                LaunchedEffect(index) {
                    flash.snapTo(if (position == index) 1f else 0f)
                    if (position == index) flash.animateTo(0f, tween(440))
                }
                val tint = MaterialTheme.colorScheme.primary
                val light = remember(tint) { Brush.radialGradient(listOf(tint, Color.Transparent)) }
                Text(label, Modifier.weight(1f).selectable(value == id) { select(id); finished?.invoke() }
                    .graphicsLayer { translationY = -3.dp.toPx() * flash.value }
                    .drawBehind {
                        if (flash.value > 0f) drawRect(light, alpha = flash.value * .34f)
                    }.padding(vertical = 8.dp),
                    textAlign = when (position) {
                        0 -> androidx.compose.ui.text.style.TextAlign.Start
                        items.lastIndex -> androidx.compose.ui.text.style.TextAlign.End
                        else -> androidx.compose.ui.text.style.TextAlign.Center
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (value == id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ConversationTools(vm: Workspace, chat: Chat, frame: HistoryFrame, export: Boolean,
                               close: () -> Unit, jump: (String, Boolean) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filtering by remember { mutableStateOf(false) }
    val term = query.trim()
    val epoch = frame.version?.epoch
    val initialEpoch = remember(chat.id) { epoch }
    var selection by remember(chat.id, epoch) {
        val all = export && !filtering && epoch == initialEpoch
        mutableStateOf<Set<String>>(if (all) frame.items.mapTo(linkedSetOf()) { it.id } else emptySet())
    }
    var thought by remember(epoch, filtering, term) { mutableStateOf(false) }
    var png by rememberSaveable { mutableStateOf(false) }
    val save = LocalSaveFile.current
    val saving = vm.saves.pending != null
    val previous = remember { vm.saves.completed }
    LaunchedEffect(vm.saves.completed) {
        if (export && vm.saves.completed != previous) close()
    }

    // A streaming tail must not restart the scan of earlier pages.
    val earlier = if (frame.earlier.isEmpty()) emptyList() else key(epoch, term) {
        produceState<List<MapLine>?>(null) { value = vm.app.db.earlierMap(frame, term) }.value
    }
    val recent = key(term, if (export) frame.version else epoch) {
        produceState<List<MapLine>?>(null, frame.recent) {
            value = withContext(Dispatchers.Default) { frame.recent.mapNotNull { it.mapLine(term) } }
        }.value
    }
    val ids = remember(export, earlier, recent) {
        if (!export || earlier == null || recent == null) emptySet()
        else buildSet {
            earlier.forEach { add(it.id) }
            recent.forEach { add(it.id) }
        }
    }
    val chosen = remember(selection, ids) { selection.intersect(ids) }
    NyxBottomSheet(onDismissRequest = { if (!saving) close() }) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).padding(horizontal = 18.dp).imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (export) "导出对话" else "对话地图", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (export) TextButton({
                    query = ""
                    filtering = !filtering
                    selection = emptySet()
                }, enabled = !saving) { Text(if (filtering) "退出筛选" else "筛选") }
            }
            if (!export) {
                Field("搜索当前对话", query) { query = it }
                Row {
                    TextButton({ jump(frame.items.first().id, false) }) { Text("跳到开头") }
                    TextButton({ jump(frame.items.last().id, true) }) { Text("跳到末尾") }
                }
            } else if (filtering) {
                Field("筛选正文和文字附件", query) {
                    if (!saving) {
                        if (term != it.trim()) selection = emptySet()
                        query = it
                    }
                }
            }
            if (earlier == null || recent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            val list = key(term, filtering) { rememberLazyListState() }
            LazyColumn(Modifier.weight(1f), state = list) {
                if (earlier != null && recent != null && earlier.isEmpty() && recent.isEmpty()) {
                    item { Text("没有匹配的消息") }
                    return@LazyColumn
                }
                if (export) item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val all = chosen.isNotEmpty() && chosen.size == ids.size
                        TextButton({ selection = if (all) emptySet() else ids }, enabled = ids.isNotEmpty() && !saving) {
                            Text(if (all) "全不选" else if (term.isNotEmpty()) "全选匹配" else "全选")
                        }
                        FilterChip(!png, { png = false }, { Text("Markdown") }, enabled = !saving)
                        FilterChip(png, { png = true }, { Text("PNG") }, enabled = !saving)
                    }
                    if (earlier.orEmpty().any { it.hasThought } || recent.orEmpty().any { it.hasThought })
                        Toggle("包含思考内容", thought) { if (!saving) thought = it }
                    Text("含文字、文字附件和图片，音视频仅标记格式。部分导出会隐藏原标题。文件未加密。", style = MaterialTheme.typography.bodySmall)
                }
                if (earlier != null && recent != null) {
                    fun LazyListScope.rows(lines: List<MapLine>) {
                        items(lines, key = { it.id }) { m ->
                            Row(Modifier.fillMaxWidth().clickable(enabled = !saving) {
                                if (!export) jump(m.id, false)
                                else selection = if (m.id in chosen) chosen - m.id else chosen + m.id
                            }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (export) Checkbox(m.id in chosen, null)
                                Column {
                                    Text("#${m.seq} · ${m.speaker}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                    Text(m.preview, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    rows(earlier)
                    rows(recent)
                }
            }
            if (export) Button(onClick = {
                try { save(selectionExport(chat, frame, chosen, thought, png)) }
                catch (e: Problem) { vm.app.report(e.detail) }
            }, enabled = chosen.isNotEmpty() && !saving, modifier = Modifier.fillMaxWidth()) {
                Text(if (saving) "正在导出…" else "导出 ${chosen.size} 条消息")
            }
        }
    }
}

private fun Message.speaker() = if (role == USER) "我" else source.ifBlank { "助手" }
private fun Message.content(thoughts: Boolean) = buildString {
    if (thoughts && !thought.isNullOrBlank()) append("思考\n\n$thought\n\n")
    append(fullText())
    media.orEmpty().images().forEach { append("\n\n[${it.mediaKind().label}]") }
    references().forEachIndexed { i, ref -> append("\n\n[${i + 1}] ${ref.title}  ${ref.url}") }
    if (error.isNotBlank()) append("\n\n[$error]")
}

internal fun writeMarkdown(out: OutputStream, title: String, messages: Iterable<Message>, thoughts: Boolean, pictures: Pictures) {
    fun write(s: String) = out.write(s.toByteArray())
    write("# $title\n")
    messages.forEach { m ->
        write("\n## ${m.speaker()}\n\n${m.content(thoughts)}\n")
        m.pictures.images().forEach { name ->
            write("\n![图片](data:image/jpeg;base64,")
            val sink = object : java.io.FilterOutputStream(out) {
                override fun close() = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            }
            java.util.Base64.getEncoder().wrap(sink).use { encoded ->
                pictures.file(name).inputStream().use { it.copyTo(encoded) }
            }
            write(")\n")
        }
    }
}

internal fun renderPng(out: OutputStream, title: String, messages: Iterable<Message>, thoughts: Boolean, pictures: Pictures) {
    val blocks = mutableListOf<(Canvas) -> Unit>()
    var y = 44
    fun limit() {
        if (y > 12000) throw Problem("长图超过 12000 像素，请减少选择或改用 Markdown")
    }
    fun text(s: String, header: Boolean) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = if (header) 34f else 30f
            color = if (header) 0xff6749a5.toInt() else 0xff262333.toInt()
            isFakeBoldText = header
        }
        val layout = StaticLayout.Builder.obtain(s, 0, s.length, paint, 872).setLineSpacing(6f, 1f)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        val top = y
        blocks.add { c -> c.withTranslation(44f, top.toFloat()) { layout.draw(this) } }
        y += layout.height + 24
        limit()
    }
    text(title, true)
    messages.forEach { m ->
        text(m.speaker(), true)
        text(m.content(thoughts), false)
        for (name in m.pictures.images()) {
            val file = pictures.file(name)
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, info)
            if (info.outWidth <= 0 || info.outHeight <= 0) throw Problem("图片不可用")
            val w = minOf(info.outWidth, 872)
            val h = (info.outHeight.toLong() * w / info.outWidth).coerceIn(1, 12001).toInt()
            val rect = android.graphics.Rect(44, y, 44 + w, y + h)
            blocks.add { canvas ->
                val options = BitmapFactory.Options().apply {
                    // Width is capped above. Decode at the largest power of two that still fills it.
                    inSampleSize = Integer.highestOneBit(info.outWidth / w)
                }
                val photo = BitmapFactory.decodeFile(file.path, options) ?: throw Problem("图片不可用")
                try { canvas.drawBitmap(photo, null, rect, Paint(Paint.FILTER_BITMAP_FLAG)) } finally { photo.recycle() }
            }
            y += h + 24
            limit()
        }
    }
    val image = createBitmap(960, y)
    try {
        val canvas = Canvas(image)
        canvas.drawColor(0xfffaf8ff.toInt())
        blocks.forEach { it(canvas) }
        if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw Problem("无法写入图片")
    } finally { image.recycle() }
}
