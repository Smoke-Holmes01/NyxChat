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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
fun MemoryScreen(vm: Workspace) {
    val owners by vm.assistants.collectAsState()
    val owner = owners.find { it.id == vm.memoryOwner } ?: return
    val library = owner.libraryId()
    key(owner.id, library) { MemoryLibrary(vm, owner, library) }
}

@Composable
private fun MemoryLibrary(vm: Workspace, owner: Assistant, library: String?) {
    var confirm by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Memory?>(null) }
    var creating by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf<Memory?>(null) }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var search by rememberSaveable { mutableStateOf("") }
    val entries = if (library == null) emptyList() else key(library) {
        remember(library) { vm.dao.memories(library) }.collectAsState(emptyList()).value
    }
    fun setScope(scope: String?) = vm.engine.updateMemorySettings(owner.id) {
        if (it.memory == scope) it else it.copy(memory = scope, autoMemory = false, memoryTools = false)
    }
    Column {
        TopBackBar("长期记忆 · ${owner.name}", onBack = vm::navigateBack)
        LazyColumn(Modifier.testTag("memory-list"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Panel {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(null to "关闭", "private" to "私有", "global" to "全局").forEach { (id, label) ->
                            FilterChip(owner.memory == id, { if (id == "global") confirm = true else setScope(id) }, { Text(label) })
                        }
                    }
                    Text(when (owner.memory) {
                        "private" -> "只有当前助手使用这些记忆。"
                        "global" -> "所有选择全局的助手都可读取和修改这些记忆。"
                        else -> "已关闭。原有记忆保留，不会加入新请求。"
                    })
                    if (library != null) Text("每次最多发送 20 条记忆，共 4000 字符。",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (library != null) {
                item { MemoryActions(vm, owner, library) }
                item {
                    Button({ creating = true; selected = Memory(owner = library, category = filter.takeIf { it in memoryCategories } ?: memoryCategories.first()) }, Modifier.fillMaxWidth()) { Text("添加记忆") }
                    Field("搜索记忆", search) { search = it }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf("全部") + memoryCategories).forEach { c -> FilterChip(filter == c, { filter = c }, { Text(c) }) }
                    }
                }
                val shown = entries.filter { m ->
                    (filter == "全部" || m.category == filter) &&
                        listOf(m.title, m.aliases, m.summary, m.detail).any { it.contains(search.trim(), true) }
                }
                if (shown.isEmpty()) item {
                    if (entries.isEmpty()) Text("还没有记忆")
                    else {
                        Text("暂无匹配的记忆")
                        TextButton({ filter = "全部"; search = "" }) { Text("清除筛选") }
                    }
                }
                items(shown, key = { it.id }) { m ->
                    Panel {
                        Text(m.category, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(m.title, style = MaterialTheme.typography.titleMedium)
                        if (m.summary.isNotBlank()) Text(m.summary)
                        Row {
                            TextButton({ creating = false; selected = m }) { Text("查看与编辑") }
                            TextButton({ delete = m }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    if (confirm) Sheet("使用全局记忆？", { confirm = false }, "使用全局", {
        setScope("global")
        confirm = false
    }) { Text("其他使用全局记忆的助手也能读取和修改这个库。私有记忆不会复制到全局库，原始对话不会共享。") }
    delete?.let { m ->
        Sheet("删除记忆？", { delete = null }, "删除", {
            vm.engine.changeMemory(owner, m, null)
            delete = null
        }) { Text(m.title) }
    }
    selected?.let { original ->
        var m by remember(original.id) { mutableStateOf(original) }
        Sheet("编辑记忆", { selected = null }, accept = {
            if (m.title.isBlank()) vm.app.report("请填写标题") else {
                val value = m.copy(title = m.title.trim(), updated = System.currentTimeMillis())
                vm.engine.changeMemory(owner, original.takeUnless { creating }, value)
                search = ""
                if (filter != "全部") filter = value.category
                selected = null
            }
        }) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                memoryCategories.forEach { c -> FilterChip(m.category == c, { m = m.copy(category = c) }, { Text(c) }) }
            }
            Field("标题", m.title) { m = m.copy(title = it.take(120)) }
            Field("摘要", m.summary, true) { m = m.copy(summary = it.take(600)) }
            Field("别名，用逗号分隔", m.aliases) { m = m.copy(aliases = it.take(300)) }
            Field("详情", m.detail, true) { m = m.copy(detail = it.take(4000)) }
        }
    }
}
