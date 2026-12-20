package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.text.format.Formatter
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import kotlinx.coroutines.*

private fun AttachmentLink.label() = "$origin · ${title.ifBlank { "新会话" }}"

@Composable
fun StorageScreen(vm: Workspace) {
    val app = vm.app
    val storage = remember { AttachmentStorage(app.db, app.pictures) }
    val scheme = MaterialTheme.colorScheme
    var files by remember { mutableStateOf(emptyList<StoredFile>()) }
    var group by remember { mutableStateOf<FileGroup?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val shown = remember(group, files) { files.filter { group == null || it.group == group } }
    val chosen = remember(files, selected) { files.filter { it.name in selected } }
    fun size(bytes: Long) = Formatter.formatFileSize(app, bytes)
    fun refresh(remove: List<StoredFile> = emptyList()) {
        if (busy) return
        busy = true
        selected = emptySet()
        status = ""
        vm.viewModelScope.launch {
            try {
                val (result, latest) = app.storageAction {
                    val result = if (remove.isEmpty()) null else storage.clean(remove)
                    result to storage.list()
                }
                files = latest
                if (result != null) {
                    status = "已清理 ${result.removed} 个文件，释放 ${size(result.bytes)}。" +
                        if (result.failed > 0) "另有 ${result.failed} 个文件未能删除，可在未引用分类中重试。" else ""
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "附件操作失败，请刷新" }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    val totals = remember(files) { files.groupBy { it.group }.mapValues { (_, list) -> list.sumOf { it.bytes } } }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("附件管理", onBack = vm::navigateBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("共 ${files.size} 个文件 · ${size(totals.values.sum())}", Modifier.weight(1f))
                TextButton({ refresh() }, enabled = !busy) { Text("刷新") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (type in listOf(null) + FileGroup.entries) {
                    FilterChip(selected = type == group, onClick = {
                        if (group != type) { group = type; selected = emptySet() }
                    }, label = { Text(if (type == null) "全部" else "${type.label} · ${size(totals[type] ?: 0)}") })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotEmpty()) Text(status, color = scheme.primary, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val all = shown.isNotEmpty() && selected.size == shown.size
                TextButton({ selected = if (all) emptySet() else shown.map { it.name }.toSet() },
                    enabled = !busy && shown.isNotEmpty()) { Text(if (all) "取消全选" else "全选本类") }
                Spacer(Modifier.weight(1f))
                if (chosen.isNotEmpty()) TextButton({ confirming = true }, enabled = !busy) {
                    Text("清理 ${chosen.size} 项 · ${size(chosen.sumOf { it.bytes })}", color = scheme.error)
                }
            }
        }
        if (!busy && shown.isEmpty()) Text("这里还没有附件", Modifier.padding(16.dp), color = scheme.onSurfaceVariant)
        key(group) {
            LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(shown, key = { it.name }) { file ->
                    val checked = file.name in selected
                    Surface(shape = MaterialTheme.shapes.large,
                        color = if (checked) scheme.secondaryContainer else scheme.surfaceContainer) {
                        Row(Modifier.fillMaxWidth().toggleable(checked, !busy, Role.Checkbox) {
                            selected = if (it) selected + file.name else selected - file.name
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (file.name.endsWith(".jpg")) AsyncImage(app.pictures.file(file.name), null, Modifier.size(52.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${file.group.label} · ${size(file.bytes)}", style = MaterialTheme.typography.titleSmall)
                                Text(file.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                                    style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                                if (file.links.isNotEmpty()) Text(file.links.joinToString("\n") { it.label() },
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Checkbox(checked, null)
                        }
                    }
                }
            }
        }
    }
    if (confirming) Sheet("永久清理 ${chosen.size} 个文件？", { confirming = false }, "确认清理", {
        confirming = false
        refresh(chosen)
    }) {
        Text("会移除下列消息、草稿、头像和背景里的文件引用，并删除应用内的副本。原始文件不受影响。此操作无法撤销。")
        val links = chosen.flatMap { it.links }.distinctBy { it.origin to it.id }
        if (links.isEmpty()) Text("所选文件均未被引用。")
        else Text(links.groupingBy { it.label() }.eachCount().entries.joinToString("\n") { "${it.key} × ${it.value}" })
    }
}
