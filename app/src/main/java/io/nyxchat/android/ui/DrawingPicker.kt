package io.nyxchat.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

@Composable
internal fun DrawingPicker(app: NyxApp, images: List<NumberedImage>, draft: String,
    close: () -> Unit, queued: Boolean = false, apply: (String) -> Unit) {
    val original = remember(draft) { draft.drawingDraft() }
    val catalog = remember { images }
    var selected by remember { mutableStateOf(original.second.distinctBy { it.number }) }
    var error by remember { mutableStateOf("") }
    fun move(i: Int, to: Int) {
        selected = selected.toMutableList().apply { add(to, removeAt(i)) }
    }
    Sheet("改图参考", close, if (queued) "写入追问" else "写入草稿", {
        if (selected.isNotEmpty() && (catalog != images || selected.any { use ->
            images.none { it.number == use.number && app.pictures.file(it.file).isFile }
        })) {
            error = "参考图已变更或不可用，请重新选择"
        } else try {
            apply(original.first.withReferences(selected))
        } catch (e: Problem) { error = e.detail }
    }) {
        Text(if (queued) "追问只能引用历史图片，最多 6 张。写入后请保存到队列。"
            else "按选择顺序使用，最多 6 张。写入后可继续编辑草稿，请核对图号再发送。",
            style = MaterialTheme.typography.bodySmall)
        if (draft.needsImageReview()) Text("图片已变化。请逐张核对新图号和用途，移除缺失的图片后再写入。",
            color = MaterialTheme.colorScheme.error)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            items(catalog.asReversed(), key = { it.number }) { image ->
                val order = selected.indexOfFirst { it.number == image.number }
                Surface(
                    onClick = {
                        error = ""
                        selected = when {
                            order >= 0 -> selected.filterNot { it.number == image.number }
                            selected.size < 6 -> selected + ImageUse(image.number)
                            else -> { error = "一次最多选择 6 张图片"; selected }
                        }
                    },
                    color = if (order >= 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(app.pictures.file(image.file), null, Modifier.size(84.dp), contentScale = ContentScale.Fit)
                        Text("图 ${image.number}", style = MaterialTheme.typography.labelLarge)
                        Text(when {
                            order >= 0 -> "已选 · ${order + 1}"
                            image.message.isEmpty() -> "本轮上传"
                            image.generated -> "此前生成"
                            else -> "此前上传"
                        }, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        selected.forEachIndexed { i, item ->
            key(item.number) {
                HorizontalDivider()
                if (draft.needsImageReview()) {
                    val image = catalog.find { it.number == item.number }
                    if (image == null) Text("图 ${item.number} 已不可用", color = MaterialTheme.colorScheme.error)
                    else AsyncImage(app.pictures.file(image.file), "核对图 ${item.number}", Modifier.size(84.dp))
                }
                FlowRow(verticalArrangement = Arrangement.Center) {
                    Text("${i + 1}. 图 ${item.number}", Modifier.padding(vertical = 12.dp))
                    if (i > 0) TextButton({ move(i, i - 1) }) { Text("上移") }
                    if (i < selected.lastIndex) TextButton({ move(i, i + 1) }) { Text("下移") }
                    TextButton({ selected = selected - item; error = "" }) { Text("移除") }
                }
                Field("图 ${item.number} 的用途", item.purpose) { purpose ->
                    selected = selected.map { if (it.number == item.number) it.copy(purpose = purpose.take(300)) else it }
                    error = ""
                }
            }
        }
        if (selected.isEmpty()) Text(if (original.second.isNotEmpty()) "保存后将清除参考图说明。" else "轻点缩略图选择参考图。")
    }
}
