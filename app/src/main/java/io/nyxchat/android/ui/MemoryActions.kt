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
fun MemoryActions(vm: Workspace, owner: Assistant, library: String) = key(owner.id, library) {
    val options by vm.options.collectAsState()
    val pending by remember { vm.dao.pendingTurns(owner.id, library) }.collectAsState(emptyList())
    val active by vm.engine.active.collectAsState()
    val models by vm.models.collectAsState()
    val providers by vm.providers.collectAsState()
    val dedicated = models.find { it.id == options.memoryModel }
    val label = when {
        options.memoryModel == null -> "跟随聊天模型"
        dedicated == null -> "所选模型不可用"
        else -> "${providers.find { it.id == dedicated.provider }?.name.orEmpty()} · ${dedicated.label()}"
    }
    var skip by remember { mutableStateOf<PendingTurns?>(null) }
    var auto by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    Panel {
        Text("记忆整理 · 待处理 ${pending.sumOf { it.count }} 轮", style = MaterialTheme.typography.titleMedium)
        Text("整理模型 · $label", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        Text("只整理开启记忆后在当前范围内完成的文字对话。每批最多 8 轮，向整理模型发送文字节选和已有标题，可能额外计费。可在默认模型设置中单独指定。", style = MaterialTheme.typography.bodySmall)
        Toggle("允许对话中增删改记忆", owner.memoryTools == true) { value ->
            vm.engine.updateMemorySettings(owner.id) { it.copy(memoryTools = value) }
        }
        Text("需支持工具的聊天模型。每次修改由你批准，拒绝的操作不会交给自动整理。", style = MaterialTheme.typography.bodySmall)
        Toggle("暂停 1 分钟后自动整理", owner.autoMemory == true) { value ->
            if (value) auto = true else vm.engine.updateMemorySettings(owner.id) { it.copy(autoMemory = false) }
        }
        Text("自动整理仅新增条目。失败后保留待处理轮次，需手动重试。关闭应用后不会自行启动请求。", style = MaterialTheme.typography.bodySmall)
        for (turn in pending.take(if (full) pending.size else 3)) {
            HorizontalDivider()
            Text("${turn.label.ifBlank { "未命名会话" }} · ${turn.count} 轮", maxLines = 2)
            turn.failure?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val job = active[turn.id]
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (job?.label == MEMORY_WORK) TextButton({ vm.engine.stop(turn.id, job.request) }) { Text("停止整理") }
                else {
                    TextButton({ vm.engine.organize(turn.id, owner, options) }, enabled = job == null) {
                        Text(if (turn.failure != null) "重试整理" else "立即整理")
                    }
                    TextButton({ skip = turn }, enabled = job == null) { Text("跳过") }
                }
                TextButton({ vm.openId(turn.id) }) { Text("查看对话") }
            }
        }
        if (pending.size > 3) TextButton({ full = !full }) { Text(if (full) "收起" else "查看全部会话") }
    }
    if (auto) Sheet("自动整理长期记忆？", { auto = false }, "启用", {
        vm.engine.updateMemorySettings(owner.id) { it.copy(autoMemory = true) }
        auto = false
    }) {
        Text("后续回答结束并空闲 1 分钟后，会将该会话在当前记忆范围内的待处理文字及已有记忆标题发给整理模型。模型可能来自另一家服务商，每批都可能计费。")
        Text("当前设置 · $label")
        if (library == GLOBAL_LIBRARY) Text("新记忆会进入全局库，对其他启用全局记忆的助手可见。")
    }
    skip?.let { item ->
        Sheet("跳过这段对话的待处理轮次？", { skip = null }, "确认跳过", {
            vm.engine.dismissMemory(item.id, owner.id, library)
            skip = null
        }) { Text("保留原消息和已有记忆。当前积压的 ${item.count} 轮将不再整理。") }
    }
}
