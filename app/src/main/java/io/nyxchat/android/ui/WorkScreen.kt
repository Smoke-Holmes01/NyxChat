package io.nyxchat.android

import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map

private const val GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

internal fun directoryPicker(original: String? = null) = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
    addFlags(GRANT_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    if (original != null) {
        val tree = original.toUri()
        val document = DocumentsContract.buildDocumentUri(tree.authority!!, DocumentsContract.getTreeDocumentId(tree))
        putExtra(DocumentsContract.EXTRA_INITIAL_URI, document)
    }
}

@Composable
fun WorkScreen(vm: Workspace) {
    val dao = vm.dao
    val owners by vm.assistants.collectAsState()
    val areas by remember { dao.areas() }.collectAsState(null)
    val grants by remember { dao.grants() }.collectAsState(null)
    val current by remember(vm.initial.id) { dao.observeDirectory(vm.initial.id).map { it?.path.orEmpty() } }.collectAsState(null)
    val workingPath = current ?: return
    val ready = areas ?: return
    val bindings = grants ?: return
    var ownerId by rememberSaveable { mutableStateOf(vm.initial.assistant) }
    val owner = owners.find { it.id == ownerId } ?: owners.firstOrNull() ?: return
    val grant = bindings.find { it.owner == owner.id }
    val bound = ready.find { it.id == grant?.area }
    var browsing by rememberSaveable { mutableStateOf(if (vm.startBrowser) bound?.id else null) }
    val space = ready.find { it.id == browsing }
    val app = vm.app
    val resolver = app.contentResolver
    val scheme = MaterialTheme.colorScheme
    var prompt by remember(owner.id, grant) { mutableStateOf("") }
    var selected by remember { mutableStateOf<WorkArea?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    // A confirmation belongs to one binding and its current permission revision.
    var pending by remember(owner.id, grant, bound) { mutableStateOf<FileTool?>(null) }
    val mount = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            val title = name.trim()
            vm.engine.run { app.report(FileOperations.mount(app, data, title)) }
        }
    }
    if (space != null) {
        key(space.id) {
            val canChoose = bindings.find { it.owner == vm.initial.assistant }?.area == space.id
            WorkBrowser(vm, space, canChoose, if (canChoose) workingPath else "") {
                vm.workForm = null
                if (vm.startBrowser) vm.navigateBack() else browsing = null
            }
        }
        return
    }
    fun ask(action: String, area: WorkArea) { selected = area; prompt = action }
    fun update(tool: FileTool, on: Boolean, auto: Boolean = false) {
        vm.engine.run {
            app.db.runInTransaction {
                val latest = dao.grant(owner.id) ?: throw Problem("助手已解绑")
                if (latest != grant || bound == null || dao.area(latest.area) != bound)
                    throw Problem("授权已变化，请刷新后再试")
                if (auto && (!latest.allows(tool) || (bound.tree != null && bound.confirmWrites && tool.mutates)))
                    throw Problem("请先核对工作区的工具权限")
                dao.saveGrant(latest.change(tool, on, auto))
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("工作区", onBack = vm::navigateBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingRowCard(NyxIcons.Terminal, scheme.primary, scheme.primaryContainer,
                "Linux 终端", "安装 Ubuntu、切换标签、查看后台任务", onClick = vm::openTerminal)
            SectionTitle("选择助手")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (item in owners) FilterChip(owner.id == item.id, { ownerId = item.id }, { Text(item.name) })
            }
            Text("切换工作区会重置文件权限和会话目录。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ name = ""; prompt = "新建工作区" }) { Text("新建工作区") }
                OutlinedButton({ name = ""; prompt = "挂载手机目录" }) { Text("挂载手机目录") }
            }
            Text("本机工作区、目录授权与文件不随聊天备份迁移。手机目录直接操作原件。", style = MaterialTheme.typography.bodySmall)
            for (area in ready) key(area.id) {
                val active = area == bound
                Panel {
                    Text(area.title, style = MaterialTheme.typography.titleMedium)
                    Text((if (area.tree == null) "应用私有目录" else "手机目录 · ${area.tree.toUri().lastPathSegment}") +
                        if (active) " · 已绑定" else "", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton({ browsing = area.id }) { Text("浏览文件") }
                        TextButton({ ask(if (active) "解绑工作区" else "绑定工作区", area) }) {
                            Text(if (active) "解除绑定" else "绑定助手")
                        }
                        if (area.tree != null) TextButton({ ask("卸载目录", area) }) { Text("卸载目录") }
                        else TextButton({ ask("移除空工作区", area) }) { Text("移除空工作区") }
                    }
                    if (area.tree != null) Toggle("所有助手写入此目录都需确认", area.confirmWrites) { on ->
                        if (!on) ask("允许按工具设置写入", area)
                        else vm.engine.run { dao.updateArea(area.copy(confirmWrites = true)) }
                    }
                }
            }
            if (bound != null && grant != null) {
                SectionTitle("工作区工具 · ${owner.name} / ${bound.title}")
                Text("开启后会向模型提供工具说明。文件内容和操作记录可能发送给服务商，并随聊天导出。", style = MaterialTheme.typography.bodySmall)
                for (tool in FileTool.entries) key(tool) {
                    if (tool == FileTool.RUN) {
                        SectionTitle("Linux 命令与任务")
                        Text("每条命令都需确认，可联网。撤销授权后仍需在终端手动停止后台任务。", style = MaterialTheme.typography.bodySmall)
                    }
                    val on = grant.allows(tool)
                    Panel {
                        Toggle(tool.title, on) { update(tool, it) }
                        Text(tool.description, style = MaterialTheme.typography.bodySmall)
                        if (on && tool != FileTool.RUN) {
                            if (bound.tree != null && bound.confirmWrites && tool.mutates) {
                                Text("手机目录要求每次确认", color = scheme.primary)
                            } else Toggle("每次确认", grant.needsApproval(tool, bound)) { confirm ->
                                if (confirm) update(tool, true) else pending = tool
                            }
                        }
                    }
                }
            }
        }
    }
    if (prompt in listOf("新建工作区", "挂载手机目录")) {
        val local = prompt == "新建工作区"
        Sheet(prompt, { prompt = "" }, if (local) "创建" else "选择目录", {
            val title = name.trim()
            if (title.isEmpty() || ready.any { it.title == title }) app.report("请填写不重复的工作区名称")
            else {
                prompt = ""
                if (local) vm.engine.run { dao.addArea(WorkArea(title = title)) }
                else runCatching {
                    mount.launch(directoryPicker())
                }.onFailure { app.report("找不到系统目录选择器") }
            }
        }) {
            Field("工作区名称", name) { name = it.take(48).replace("\n", "") }
            if (!local) Text("仅选择愿意授权的目录。再次选择同一目录可恢复系统授权。")
        }
    } else if (prompt.isNotEmpty()) selected?.let { item ->
        val action = prompt
        Sheet(action, { prompt = "" }, "确认", {
            prompt = ""
            vm.engine.run {
                if (dao.area(item.id) != item) throw Problem("工作区已变更")
                when (action) {
                    "绑定工作区" -> dao.bind(owner.id, item.id)
                    "解绑工作区" -> dao.bind(owner.id, null)
                    "允许按工具设置写入" -> dao.updateArea(item.copy(confirmWrites = false))
                    "移除空工作区" -> FileOperations.run(app, item) {
                        it.removePrivateFolder("")
                        dao.dropArea(item.id)
                    }
                    "卸载目录" -> FileOperations.revoke {
                        val uri = item.tree!!.toUri()
                        val held = resolver.persistedUriPermissions.find { it.uri == uri }
                        if (held != null) resolver.releasePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or if (held.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                        dao.dropArea(item.id)
                    }
                }
            }
        }) {
            Text(when (action) {
                "移除空工作区" -> "将解绑所有相关助手并移除「${item.title}」。仅允许移除空目录。"
                "卸载目录" -> "解除所有助手对「${item.title}」的绑定并释放系统授权。保留手机上的原文件。"
                "允许按工具设置写入" -> "所有绑定「${item.title}」的助手将按各自的工具权限写入。此前允许自动执行的工具会立即生效，可能覆盖或删除原文件。"
                else -> "${owner.name} · ${item.title}\n将重置该助手所有会话的工作目录和文件授权，保留文件。"
            })
        }
    }
    pending?.let { tool ->
        Sheet("允许自动${tool.title}？", { pending = null }, "允许", {
            pending = null
            update(tool, true, true)
        }) {
            Text("「${owner.name}」可在「${bound?.title}」中执行此操作，无需逐次确认。" +
                if (tool.terminal) "命令可能修改终端文件或长时间运行，日志可发送给模型。请只对可信模型和内容开启。"
                else if (tool.mutates) "可能直接修改或删除文件，无法通过聊天回退撤销。" else "文件信息可能直接发送至模型。")
        }
    }
}
