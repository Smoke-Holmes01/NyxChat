package io.nyxchat.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AssistantExtensions(vm: Workspace, owner: Assistant) {
    val tools = remember(owner.enabledTools) { owner.localTools() }
    val skills = remember(owner.skillsJson) { owner.skills() }
    val servers = remember(owner.mcp) { owner.servers() }
    val builtinRev by BuiltinSkills.revision.collectAsState()
    val builtins = remember(owner.id, owner.skillsJson, builtinRev) {
        val shadowed = skills.mapTo(HashSet()) { it.name.lowercase() } + skills.mapTo(HashSet()) { it.id.lowercase() }
        BuiltinSkills.all(vm.app).filter { it.id.lowercase() !in shadowed && it.name.lowercase() !in shadowed }
    }
    fun change(update: (Assistant) -> Assistant) {
        vm.engine.run {
            vm.app.db.runInTransaction {
                val current = vm.dao.assistant(owner.id) ?: throw Problem("助手已删除")
                vm.dao.put(update(current))
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("扩展功能", onBack = { vm.navigateBack() })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (builtins.isNotEmpty()) {
                val enabledBuiltins = builtins.count { BuiltinSkills.isEnabled(vm.app, owner.id, it.id) }
                item { SectionTitle("内置 Skill · $enabledBuiltins/${builtins.size}") }
                items(builtins, key = { "builtin-skill-${it.id}" }) { item ->
                    val checked = BuiltinSkills.isEnabled(vm.app, owner.id, item.id)
                    ExtensionChoice(item.name, item.description, checked) { next ->
                        BuiltinSkills.setEnabled(vm.app, owner.id, item.id, next)
                    }
                }
            }
            item { SectionTitle("Skill · ${skills.count { it.enabled }}/${skills.size}") }
            if (skills.isEmpty()) item { NoExtensions("Skill") }
            items(skills, key = { "skill-${it.id}" }) { item ->
                ExtensionChoice(item.name, item.description, item.enabled) { checked ->
                    change { a -> a.skills(a.skills().map { if (it.id == item.id) it.copy(enabled = checked) else it }) }
                }
            }
            item { SectionTitle("MCP · ${servers.count { it.enabled }}/${servers.size}") }
            if (servers.isEmpty()) item { NoExtensions("MCP") }
            items(servers, key = { "mcp-${it.id}" }) { item ->
                ExtensionChoice(item.name, "${item.address().host} · ${item.tools.count { it.enabled }} 个工具", item.enabled) { checked ->
                    change { a -> a.servers(a.servers().map { if (it.id == item.id) it.copy(enabled = checked) else it }) }
                }
            }
            item { SectionTitle("本地工具 · ${tools.size}/${LocalTool.entries.size}") }
            items(LocalTool.entries, key = { "local-${it.id}" }) { item ->
                ExtensionChoice(item.title, null, item in tools) { checked ->
                    change { a -> a.withTools(if (checked) a.localTools() + item else a.localTools() - item) }
                }
            }
        }
    }
}

@Composable
private fun NoExtensions(name: String) {
    Text("在设置的「扩展与工具」中添加 $name", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ExtensionChoice(name: String, detail: String?, checked: Boolean, change: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = if (checked) colors.primaryContainer else LocalNyxTokens.current.glassSurfaceStrong) {
        Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = change)
            .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Checkbox(checked, onCheckedChange = null)
        }
    }
}
