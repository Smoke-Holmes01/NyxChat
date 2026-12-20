package io.nyxchat.android

import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.serialization.SerializationException
import java.time.LocalDate
import java.util.zip.ZipException

internal class BackupActions(private val vm: Workspace) {
    private val app = vm.app
    private val resolver = app.contentResolver
    var busy by mutableStateOf<String?>(null)
        private set
    var result by mutableStateOf<String?>(null)
        private set
    var pending by mutableStateOf<Backup.Pending?>(null)
        private set

    private fun perform(label: String, task: suspend () -> String?) {
        if (busy != null) return
        busy = label
        result = null
        vm.viewModelScope.launch {
            try {
                result = task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                result = when (e) {
                    is Problem -> e.detail
                    is SQLiteFullException -> "本机空间不足，未完成恢复"
                    is ZipException, is SerializationException -> "备份格式错误或文件损坏"
                    else -> "操作失败，请检查文件完整性、读写权限和可用空间"
                }
            } finally {
                busy = null
            }
        }
    }

    fun export(uri: Uri) = perform("正在导出备份") {
        app.storageAction { options ->
            app.backup.export(options) {
                resolver.openOutputStream(uri, "wt") ?: throw Problem("无法创建备份")
            }
        }
        "已导出完整备份，请妥善保管 ZIP 文件。"
    }

    fun inspect(uri: Uri) = perform("正在校验备份和附件") {
        var prepared: Backup.Pending? = null
        try {
            app.storageAction {
                val input = resolver.openInputStream(uri) ?: throw Problem("无法读取备份")
                input.use { prepared = app.backup.prepare(it) }
            }
            pending = prepared
            prepared = null
        } finally {
            prepared?.close()
        }
        null
    }

    fun discard() {
        val item = pending ?: return
        pending = null
        vm.viewModelScope.launch(Dispatchers.IO) { item.close() }
    }

    fun restore() {
        val item = pending ?: return
        pending = null
        perform("正在恢复数据") {
            try {
                app.engine.phone.revoke()
                app.mcpSignIn.cancelLogin()
                app.storageAction {
                    item.restore()
                    vm.imports.invalidate()
                }
                vm.initial = Chat(assistant = "main")
                vm.focus = null
                vm.editingProviderId = null
                vm.editingAssistantId = null
                "备份已恢复。会话联网已关闭，请核对模型、联网地址和自定义规则。"
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { item.close() }
            }
        }
    }

    fun rebuild() = perform("正在重建搜索索引") {
        val count = app.storageAction { app.db.rebuildSearch() }
        "已重建 $count 条消息的全文索引。"
    }

    fun clean() = perform("正在清理附件") {
        val bytes = app.storageAction { app.pictures.sweep(vm.dao.attachments()) }
        if (bytes == 0L) "没有可清理的附件。" else "已释放 ${Formatter.formatFileSize(app, bytes)}。"
    }
}

@Composable
fun BackupScreen(vm: Workspace) {
    val actions = vm.backupActions
    val scheme = MaterialTheme.colorScheme
    val active by vm.engine.active.collectAsState()
    var confirmExport by rememberSaveable { mutableStateOf(false) }
    var confirmClean by rememberSaveable { mutableStateOf(false) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        it?.let(actions::export)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(actions::inspect)
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar("备份与存储", onBack = vm::navigateBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (active.isNotEmpty()) {
                Text("请等待所有会话生成和压缩结束后再操作。", color = scheme.primary)
                return@Column
            }
            SectionTitle("手动迁移")
            SettingRowCard(NyxIcons.Save, scheme.primary, scheme.primaryContainer,
                "导出完整备份", onClick = { confirmExport = true })
            SettingRowCard(NyxIcons.Folder, scheme.primary, scheme.primaryContainer,
                "从备份恢复", onClick = {
                    open.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                })
            Text("备份含明文密钥和聊天记录，仅恢复可信文件。",
                color = scheme.error, style = MaterialTheme.typography.bodySmall)
            Text("附件最多 5000 个，单个 ≤ 12 MiB，总计 ≤ 1 GiB。",
                color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            SectionTitle("本机存储")
            SettingRowCard(NyxIcons.Delete, scheme.onSurfaceVariant, scheme.secondaryContainer,
                "清理无引用附件", onClick = { confirmClean = true })
            SettingRowCard(NyxIcons.Folder, scheme.primary, scheme.primaryContainer,
                "附件管理", onClick = { vm.page = Page.STORAGE })
            SettingRowCard(NyxIcons.Search, scheme.primary, scheme.primaryContainer,
                "重建全文索引", onClick = actions::rebuild)
            actions.result?.let { Panel { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        }
    }
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text("导出完整备份？") },
        text = { Text("ZIP 未加密，包含明文模型与联网 API 密钥、服务商及 MCP 请求头、工具记录、技能、自定义规则、对话、草稿、图片和音视频、助手、模型、记忆、背景、设置和用量记录。本地字体、ChatGPT 授权、MCP OAuth 令牌和 Vertex AI 服务账号私钥不会导出。任何拿到文件的人都能读取这些内容。") },
        confirmButton = { TextButton(onClick = {
            confirmExport = false
            create.launch("NyxChat-${LocalDate.now()}.zip")
        }) { Text("选择保存位置") } },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text("取消") } },
    )
    if (confirmClean) AlertDialog(
        onDismissRequest = { confirmClean = false },
        title = { Text("清理无引用附件？") },
        text = { Text("只删除已无引用的图片和音视频。清理后无法撤销。") },
        confirmButton = { TextButton(onClick = { confirmClean = false; actions.clean() }) { Text("清理") } },
        dismissButton = { TextButton(onClick = { confirmClean = false }) { Text("取消") } },
    )
    actions.pending?.let { item ->
        AlertDialog(
            onDismissRequest = actions::discard,
            title = { Text("覆盖本机数据？") },
            text = { Text("已校验 ${item.summary}。\n\nChatGPT 与 MCP OAuth 需要重新登录，Vertex AI 需要重新导入服务账号。恢复会替换本机所有对话、草稿、图片和音视频、服务商密钥、助手、模型、记忆、设置和用量记录，无法撤销。") },
            confirmButton = { TextButton(onClick = actions::restore) { Text("覆盖并恢复", color = scheme.error) } },
            dismissButton = { TextButton(onClick = actions::discard) { Text("取消") } },
        )
    }
    actions.busy?.let {
        AlertDialog(onDismissRequest = {}, title = { Text(it) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    }
}

