package io.nyxchat.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.*

internal fun nameInitial(name: String): String {
    val trimmed = name.trim().ifEmpty { "?" }
    return trimmed.substring(0, trimmed.offsetByCodePoints(0, 1)).uppercase()
}

@Composable
internal fun UserPortrait(vm: Workspace, options: Options) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(48.dp).clip(CircleShape).background(colors.primaryContainer)
        .border(1.dp, LocalNyxTokens.current.lavender, CircleShape), contentAlignment = Alignment.Center) {
        if (options.myPortrait != null) {
            AsyncImage(vm.app.pictures.file(options.myPortrait), "我的头像",
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(options.avatar?.takeIf { it.isNotBlank() } ?: nameInitial(options.nickname.orEmpty().ifBlank { "Nyx" }),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, color = colors.onPrimaryContainer)
        }
    }
}

@Composable
internal fun ProfileDialog(vm: Workspace, options: Options, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(options.nickname.orEmpty()) }
    var portrait by remember { mutableStateOf(options.myPortrait) }
    var avatar by rememberSaveable { mutableStateOf(options.avatar) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val pending = remember { mutableSetOf<String>() }
    DisposableEffect(Unit) { onDispose { pending.forEach { vm.app.pictures.file(it).delete() } } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") scope.launch {
            loading = true
            error = ""
            try {
                val file = withContext(Dispatchers.IO) { vm.app.pictures.import(uri) }
                pending += file
                portrait = file
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.explain() }
            finally { loading = false }
        }
    }
    Sheet("个人资料", close, accept = {
        if (!loading) {
            val photo = portrait
            photo?.let { pending.remove(it) }
            vm.app.edit { it.copy(nickname = name.trim(), myPortrait = photo, avatar = avatar) }
            close()
        }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            UserPortrait(vm, options.copy(nickname = name, myPortrait = portrait, avatar = avatar))
            TextButton({
                runCatching { picker.launch(arrayOf("image/*")) }.onFailure { error = "无法打开相册" }
            }, enabled = !loading) { Text("选择图片") }
            if (portrait != null || !avatar.isNullOrBlank()) TextButton({
                portrait = null
                avatar = null
            }, enabled = !loading) { Text("移除") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        Field("昵称", name) { name = it.take(64) }
        if (portrait == null) Field("头像文字或表情", avatar.orEmpty()) { avatar = it.take(8) }
        HorizontalDivider()
        NyxAiSettings(vm)
    }
}

@Composable
internal fun HistoryActions(vm: Workspace, chat: Chat, onSelect: () -> Unit, close: () -> Unit) {
    var action by remember(chat.id) { mutableStateOf("") }
    when (action) {
        "rename" -> {
            var name by remember { mutableStateOf(chat.customTitle ?: chat.title) }
            Sheet("重命名对话", close, accept = {
                val title = name.trim().ifEmpty { null }
                vm.engine.updateHistory(chat) { it.copy(customTitle = title) }
                close()
            }) { Field("标题，留空恢复自动标题", name) { name = it.take(100) } }
        }
        "delete" -> Sheet("删除对话？", close, "删除", {
            vm.engine.removeChats(mapOf(chat.id to chat.assistant)) {
                if (chat.id == vm.initial.id) vm.newChat()
            }
            close()
        }) { Text("将停止生成并删除「${chat.label()}」的消息和草稿，无法撤销。") }
        else -> NyxBottomSheet(onDismissRequest = close) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(chat.label(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
                HorizontalDivider()
                DropdownMenuItem({ Text(if (chat.pinned == true) "取消置顶" else "置顶对话") }, {
                    vm.engine.updateHistory(chat) { it.copy(pinned = it.pinned != true) }
                    close()
                })
                DropdownMenuItem({ Text("重命名") }, { action = "rename" })
                DropdownMenuItem({ Text("多选") }, { onSelect(); close() })
                DropdownMenuItem({ Text("删除", color = MaterialTheme.colorScheme.error) }, { action = "delete" })
            }
        }
    }
}
