package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun QueueSheet(vm: Workspace, chat: Chat, options: Options, images: List<NumberedImage>, close: () -> Unit) {
    val playing by vm.engine.playing.collectAsState()
    val active = chat.id in playing
    val lines = remember(chat.queue) { chat.queued() }
    var editing by remember { mutableStateOf<Int?>(null) }
    var input by remember { mutableStateOf("") }
    val edit = editing
    if (edit != null) {
        val original = remember(edit) { chat.queue }
        var choosing by remember { mutableStateOf(false) }
        if (choosing) {
            DrawingPicker(vm.app, images, input, { choosing = false }, queued = true) { updated ->
                if (updated.length > 20000) throw Problem("每条追问最多 2 万字符，请缩短后再添加参考图")
                input = updated
                choosing = false
            }
            return
        }
        Sheet(if (edit < 0) "新增追问" else "编辑追问", { editing = null }, "保存到队列", {
            if (original != chat.queue || active) vm.app.report("队列已变更，请重新打开后核对")
            else if (input.isBlank()) vm.app.report("请填写追问")
            else {
                val value = input.trim()
                val next = if (edit < 0) lines + value else lines.toMutableList().apply { set(edit, value) }
                try { next.encodeQueue() } catch (e: Problem) {
                    vm.app.report(e.detail)
                    return@Sheet
                }
                vm.engine.queue(chat, next)
                editing = null
            }
        }) {
            if (input.needsImageReview() || input.drawingDraft().second.isNotEmpty()) {
                if (input.needsImageReview()) Text("图号已变化，请核对图片和用途后再继续。", color = MaterialTheme.colorScheme.error)
                OutlinedButton({ choosing = true }) { Text("核对改图参考") }
            }
            Field("追问内容", input, true) { input = it.take(20000) }
        }
        return
    }
    NyxBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("追问队列 · ${lines.size}", style = MaterialTheme.typography.titleLarge)
            Text("只发送这里添加的文字，不附带输入框草稿或图片。开始后按顺序逐条计费。停止、失败或重启后需手动继续。",
                style = MaterialTheme.typography.bodySmall)
            chat.webMode?.let { Text("队列将使用「${it.title}」，每轮可能额外计费。", style = MaterialTheme.typography.bodySmall) }
            if (lines.isNotEmpty()) LazyColumn(Modifier.weight(1f, fill = false)) {
                itemsIndexed(lines) { i, text ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. $text", Modifier.weight(1f), maxLines = 3)
                        TextButton(enabled = !active, onClick = { input = text; editing = i }) { Text("编辑") }
                        TextButton(enabled = !active, onClick = {
                            vm.engine.queue(chat, lines.toMutableList().apply { removeAt(i) })
                        }) { Text("撤回") }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !active && lines.size < 20, onClick = { input = ""; editing = -1 }) { Text("新增追问") }
                if (active) Button({ vm.engine.pause(chat.id) }) { Text("暂停后续发送") }
                else Button(enabled = lines.isNotEmpty(), onClick = {
                    vm.engine.resume(chat, options)
                    close()
                }) { Text("开始 / 继续") }
            }
        }
    }
}
