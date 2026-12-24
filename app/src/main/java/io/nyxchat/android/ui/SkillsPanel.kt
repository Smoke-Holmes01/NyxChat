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

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts

private data class SkillDraft(val initial: SkillPack, val existing: Boolean = false)

@Composable
fun SkillsPanel(vm: Workspace, owner: Assistant) {
    var expanded by remember { mutableStateOf(true) }
    var query by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf<SkillDraft?>(null) }
    var dialog by remember { mutableStateOf("") }
    var input by remember(dialog) { mutableStateOf("") }
    var remove by remember { mutableStateOf<SkillPack?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val loading = job != null
    val list = remember(owner.skillsJson) { owner.skills() }
    val builtinRev by BuiltinSkills.revision.collectAsState()
    val builtins = remember(owner.id, owner.skillsJson, builtinRev) {
        val shadowed = list.mapTo(HashSet()) { it.name.lowercase() } + list.mapTo(HashSet()) { it.id.lowercase() }
        BuiltinSkills.all(vm.app).filter { it.id.lowercase() !in shadowed && it.name.lowercase() !in shadowed }
    }
    var previewBuiltin by remember { mutableStateOf<SkillPack?>(null) }
    val scope = rememberCoroutineScope()
    fun change(expected: SkillPack?, saved: SkillPack?) {
        fun replace(items: List<SkillPack>): List<SkillPack> {
            if (expected == null) return items + requireNotNull(saved)
            if (expected !in items) throw Problem("技能已更新或删除，请重新打开")
            return items.mapNotNull { if (it == expected) saved else it }
        }
        owner.skills(replace(list))
        vm.engine.run {
            vm.app.db.runInTransaction {
                val current = vm.dao.assistant(owner.id) ?: throw Problem("助手已不可用")
                vm.dao.publishExtensions(current.skills(replace(current.skills())))
            }
        }
    }
    fun load(block: suspend () -> SkillPack) {
        if (loading) return
        job = scope.launch {
            try {
                draft = SkillDraft(withContext(Dispatchers.IO) { block() })
                dialog = ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { vm.app.report((e as? Problem)?.detail ?: "导入失败，请检查目录、文件格式和网络") }
            finally { job = null }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load {
            if (uri.scheme != "content") throw Problem("请选择系统文件管理器中的文件")
            vm.app.contentResolver.openInputStream(uri)?.use(::importSkill) ?: throw Problem("无法读取文件")
        }
    }
    if (builtins.isNotEmpty()) {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("内置技能", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                CapabilityTag("官方手册", MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.primary)
            }
            Text("默认启用，读取内置只读手册免弹窗审批；模型不支持工具时自动跳过。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            builtins.forEach { builtin ->
                val on = remember(owner.id, builtin.id, builtinRev) {
                    BuiltinSkills.isEnabled(vm.app, owner.id, builtin.id)
                }
                HorizontalDivider()
                Toggle(builtin.name, on) { enabled ->
                    BuiltinSkills.setEnabled(vm.app, owner.id, builtin.id, enabled)
                }
                Text(builtin.description, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                TextButton({ previewBuiltin = builtin }) {
                    Text("查看手册 · ${builtin.files.size} 个附属文档")
                }
            }
        }
    }
    previewBuiltin?.let { item ->
        BuiltinSkillViewer(item) { previewBuiltin = null }
    }
    Panel {
        TextButton({ expanded = !expanded }) { Text("技能包 · 已启用 ${list.count { it.enabled }}/${list.size}  " + if (expanded) "收起" else "管理") }
        if (expanded) {
            Text("模型可见技能简介和文件名，读取内容需批准。", style = MaterialTheme.typography.bodySmall)
            Field("搜索技能", query) { query = it }
            FlowRow {
                TextButton({ draft = SkillDraft(SkillPack("", "", "")) }, enabled = !loading) { Text("新建") }
                TextButton({ draft = SkillDraft(SkillPack.author()) }, enabled = !loading) { Text("内置编写助手") }
                TextButton({ dialog = "粘贴 SKILL.md" }, enabled = !loading) { Text("粘贴") }
                TextButton({
                    try { picker.launch(arrayOf("*/*")) }
                    catch (_: RuntimeException) { vm.app.report("无法打开文件选择器") }
                }, enabled = !loading) { Text("导入文件或 ZIP") }
                TextButton({ dialog = "GitHub 公开目录" }, enabled = !loading) { Text("GitHub") }
            }
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton({ job?.cancel() }) { Text("取消读取") }
            }
            val term = query.trim()
            val matches = list.filter { item ->
                item.name.contains(term, true) || item.description.contains(term, true) ||
                    item.files.keys.any { it.contains(term, true) }
            }
            if (query.isNotEmpty()) TextButton({ query = "" }) { Text("清除搜索 · ${matches.size}/${list.size}") }
            if (matches.isEmpty() && term.isNotEmpty()) Text("没有匹配的技能")
            matches.forEach { skill ->
                HorizontalDivider()
                Toggle(skill.name, skill.enabled) { enabled ->
                    try { change(skill, skill.copy(enabled = enabled)) }
                    catch (e: Problem) { vm.app.report(e.detail) }
                }
                Text(skill.description, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                FlowRow {
                    TextButton({ draft = SkillDraft(skill, existing = true) }, enabled = !loading) { Text("编辑 · ${skill.files.size} 个附件") }
                    TextButton({ remove = skill }) { Text("删除") }
                }
            }
        }
    }
    if (dialog.isNotEmpty()) Sheet(dialog, { job?.cancel(); dialog = "" }, "读取预览", {
        val raw = input
        val github = dialog.startsWith("GitHub")
        load { if (github) vm.app.api.githubSkill(raw) else SkillPack.parse(raw) }
    }) {
        if (dialog.startsWith("GitHub")) Text("请输入 github.com/作者/仓库/tree/分支/目录 的完整公开链接。会向 GitHub 请求目录和文件。")
        Field("内容", input, true) { if (!loading) input = it }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    remove?.let { item ->
        Sheet("删除技能？", { remove = null }, "删除", {
            try { change(item, null) } catch (e: Problem) { vm.app.report(e.detail) }
            remove = null
        }) { Text("从所有助手删除 ${item.name} 和附属文件，之前的工具记录仍保留。") }
    }
    draft?.let { item ->
        SkillEditor(item.initial, { draft = null }) { saved ->
            change(item.initial.takeIf { item.existing }, saved)
            draft = null
        }
    }
}

@Composable
private fun SkillEditor(initial: SkillPack, close: () -> Unit, save: (SkillPack) -> Unit) {
    var skill by remember(initial) { mutableStateOf(initial) }
    var file by remember { mutableStateOf<String?>(null) }
    var path by remember(file) { mutableStateOf(file.orEmpty()) }
    var content by remember(file) { mutableStateOf(skill.files[file].orEmpty()) }
    var error by remember { mutableStateOf("") }
    if (file != null) {
        Sheet("编辑附属文件", { error = ""; file = null }, accept = {
            if (!validSkillPath(path) || path.equals("SKILL.md", true)) error = "请使用有效的相对路径，不能覆盖 SKILL.md"
            else if (path != file && path in skill.files) error = "请使用未占用的文件名"
            else if (content.length > 80000) error = "单个文件最多 8 万字符"
            else if (file == "" && skill.files.size >= 30) error = "最多添加 30 个附属文件"
            else {
                skill = skill.copy(files = skill.files - file.orEmpty() + (path to content))
                error = ""
                file = null
            }
        }) {
            Field("相对路径", path) { path = it }
            Field("文本内容", content, true) { content = it }
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
        return
    }
    Sheet("编辑技能包", close, accept = {
        try { save(skill.copy(name = skill.name.trim(), description = skill.description.trim())) }
        catch (e: Problem) { error = e.detail }
    }) {
        Field("名称", skill.name) { skill = skill.copy(name = it) }
        Field("简介", skill.description, true) { skill = skill.copy(description = it) }
        Field("SKILL.md 正文", skill.body, true) { skill = skill.copy(body = it) }
        Toggle("为此助手启用", skill.enabled) { skill = skill.copy(enabled = it) }
        skill.files.forEach { (name, _) ->
            Row {
                TextButton({ error = ""; file = name }, Modifier.weight(1f)) { Text(name) }
                TextButton({ skill = skill.copy(files = skill.files - name) }) { Text("移除") }
            }
        }
        OutlinedButton({ error = ""; file = "" }) { Text("添加附属文件") }
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun BuiltinSkillViewer(skill: SkillPack, close: () -> Unit) {
    var selectedPath by remember(skill.id) { mutableStateOf("SKILL.md") }
    val allPaths = remember(skill) { listOf("SKILL.md") + skill.files.keys.sorted() }
    val text = if (selectedPath == "SKILL.md") skill.body else skill.files[selectedPath].orEmpty()
    Sheet("内置技能 · ${skill.name}", close) {
        Text(skill.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            allPaths.forEach { p ->
                FilterChip(selected = selectedPath == p, onClick = { selectedPath = p }, label = { Text(p) })
            }
        }
        HorizontalDivider()
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}
