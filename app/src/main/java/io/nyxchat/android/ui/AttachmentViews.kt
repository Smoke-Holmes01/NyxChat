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

import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import android.widget.VideoView
import java.io.File

@Composable
fun PastePreference(vm: Workspace, limit: Int) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }) {
        Text("长文本转附件 · " + if (limit == 0) "已关闭" else "${limit} 字符")
    }
    if (open) {
        var value by remember { mutableStateOf(limit.toString()) }
        Sheet("长文本转附件", { open = false }, accept = {
            val n = value.toIntOrNull()
            if (n == null || n != 0 && n !in 100..TEXT_LIMIT) vm.app.report("请输入 0 或 100 至 150000")
            else {
                vm.app.edit { it.copy(pasteLimit = n) }
                open = false
            }
        }) {
            Field("触发字符数", value) { value = it.filter(Char::isDigit).take(6) }
            Text("单次插入的文字达到此长度时转为文字附件。设为 0 关闭。多次粘贴会合并，每条消息最多 15 万字符。发送时全文会计入模型上下文。")
            TextButton({ value = DEFAULT_PASTE_LIMIT.toString() }) { Text("恢复默认") }
        }
    }
}

@Composable
fun Attachments(pasted: String?, media: String?, pictures: Pictures,
                saveText: ((String) -> Unit)? = null, remove: ((String) -> Unit)? = null) {
    if (pasted == null && media == null) return
    var showText by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<File?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (pasted != null) {
            OutlinedButton({ showText = true }) { Text("文字附件 · ${pasted.length} 字符") }
            if (saveText != null) IconButton({ saveText("") }) { Icon(NyxIcons.Close, "移除文字附件") }
        }
        media.orEmpty().images().forEachIndexed { i, name ->
            val file = pictures.file(name)
            OutlinedButton({ preview = file }) { Text("${i + 1}. ${name.mediaKind().label}") }
            if (remove != null) IconButton({ remove(name) }) { Icon(NyxIcons.Close, "移除音视频 ${i + 1}") }
        }
    }
    if (showText && pasted != null) {
        var value by remember(pasted) { mutableStateOf(pasted) }
        val context = LocalContext.current
        Sheet("文字附件 · ${value.length} 字符", { showText = false },
            if (saveText == null) "完成" else "保存", { saveText?.invoke(value); showText = false }) {
            OutlinedTextField(value, { if (it.length <= TEXT_LIMIT) value = it },
                Modifier.fillMaxWidth(), readOnly = saveText == null, minLines = 3, maxLines = 10)
            TextButton({ copyText(context, value) }) { Text("复制全文") }
            if (saveText != null) Text("发送时将把全文附在提问后，可能增加用量。", style = MaterialTheme.typography.bodySmall)
        }
    }
    preview?.let { file ->
        var error by remember(file) { mutableStateOf(false) }
        val context = LocalContext.current
        val player = remember(file) { VideoView(context) }
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(player, lifecycleOwner) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) player.pause()
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                player.stopPlayback()
            }
        }
        Sheet(file.name.mediaKind().label, { preview = null }, "关闭", { preview = null }) {
            Text(android.text.format.Formatter.formatFileSize(context, file.length()))
            if (error) Text("本机无法预览此格式，请检查文件和设备解码支持。")
            else {
                AndroidView(factory = {
                    player.apply {
                        setOnErrorListener { _, _, _ -> error = true; true }
                        setOnPreparedListener { it.isLooping = false }
                        setVideoPath(file.absolutePath)
                    }
                }, modifier = Modifier.fillMaxWidth().height(if (file.name.mediaKind().video) 190.dp else 1.dp))
                Row {
                    TextButton({ player.start() }) { Text("播放") }
                    TextButton({ player.pause() }) { Text("暂停") }
                    TextButton({ player.seekTo(0) }) { Text("回到开头") }
                }
            }
        }
    }
}
