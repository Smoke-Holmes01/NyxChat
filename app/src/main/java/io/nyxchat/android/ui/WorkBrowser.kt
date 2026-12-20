package io.nyxchat.android

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import java.io.File

private fun Throwable.fileMessage() = when (this) {
    is Problem -> detail
    is SecurityException -> "目录权限不可用，请重新授权"
    else -> "文件操作失败，请检查权限、空间和文件状态"
}

private fun android.content.ContentResolver.filename(uri: Uri): String =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "import.txt"

// Keep the draft and its conflict check together across rotation and the system picker.
// Two 512 KiB strings do not belong in an Activity's saved-state Bundle.
internal class WorkForm(val areaId: String, initialPath: String) {
    val path = mutableStateOf(initialPath)
    val selected = mutableStateOf<WorkEntry?>(null)
    val busy = mutableStateOf(false)
    val refresh = mutableIntStateOf(0)
    val action = mutableStateOf("")
    val name = mutableStateOf("")
    val content = mutableStateOf("")
    val original = mutableStateOf<String?>(null)
    val incoming = mutableStateOf<Uri?>(null)
    val error = mutableStateOf("")
}

@Composable
internal fun WorkBrowser(vm: Workspace, area: WorkArea, canChoose: Boolean, current: String, close: () -> Unit) {
    val app = vm.app
    val resolver = app.contentResolver
    val form = remember(area.id) {
        vm.workForm?.takeIf { it.areaId == area.id }
            ?: WorkForm(area.id, if (vm.startBrowser) current else "").also { vm.workForm = it }
    }
    var path by form.path
    var files by remember { mutableStateOf(emptyList<WorkEntry>()) }
    var selected by form.selected
    var loading by remember { mutableStateOf(true) }
    var busy by form.busy
    var refresh by form.refresh
    var failure by remember { mutableStateOf("") }
    var action by form.action
    var name by form.name
    var content by form.content
    var original by form.original
    var incoming by form.incoming
    var error by form.error
    var readOnly by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    fun back() {
        if (busy) return
        if (path.isEmpty()) close() else path = path.parentPath()
    }
    BackHandler { back() }
    fun <T> submit(task: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        error = ""
        vm.viewModelScope.launch {
            try {
                val value = withContext(Dispatchers.IO) { task() }
                if (vm.workForm === form && vm.page == Page.WORK) done(value)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                denied = e is SecurityException
                error = e.fileMessage()
                if (area.tree != null) refresh++
            }
            finally { busy = false }
        }
    }
    fun <T> operate(task: (WorkFiles) -> T, done: (T) -> Unit) = submit({
        FileOperations.run(app, area) {
            if (vm.dao.area(area.id) != area) throw Problem("工作区已变化")
            task(it)
        }
    }, done)
    fun modify(task: (WorkFiles) -> Unit) = operate(task) {
        action = ""
        selected = null
        incoming = null
        content = ""
        original = null
        refresh++
    }
    val renew = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == android.app.Activity.RESULT_OK && data != null) {
            submit({ FileOperations.mount(app, data, area.title, renew = area) }) {
                denied = false
                app.report(it)
                refresh++
            }
        }
    }
    LifecycleResumeEffect(area.tree) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    val canLoad = area.tree == null || resumed
    LaunchedEffect(path, refresh, canLoad) {
        if (!canLoad) return@LaunchedEffect
        loading = true
        failure = ""
        files = emptyList()
        val directory = path
        try {
            files = withContext(Dispatchers.IO) { FileOperations.run(app, area) { it.list(directory) } }
            readOnly = area.tree != null && withContext(Dispatchers.IO) {
                resolver.persistedUriPermissions.none { it.uri.toString() == area.tree && it.isWritePermission }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.fileMessage() }
        finally { loading = false }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && uri.scheme != "content") app.report("请通过系统文件选择器导入")
        else if (uri != null) operate({ resolver.filename(uri) }) {
            incoming = uri
            name = it
            action = "导入文件"
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val item = selected
        if (uri != null && uri.scheme != "content") app.report("请通过系统文件选择器导出")
        else if (uri != null && item != null) {
            val target = path.child(item.name)
            operate({ fs ->
                // Stage first in case the destination aliases the source.
                val temp = File.createTempFile("export-", ".part", app.cacheDir)
                try {
                    temp.outputStream().use { fs.export(target, it, item) }
                    val stream = resolver.openOutputStream(uri, "wt") ?: throw Problem("导出位置无法写入")
                    stream.use { output -> temp.inputStream().use { it.copyTo(output) } }
                } finally { temp.delete() }
            }) { action = ""; selected = null; app.report("文件已导出") }
        }
    }
    val scheme = MaterialTheme.colorScheme
    @Composable fun notice(message: String) {
        if (message.isNotBlank()) Text(message, color = scheme.error)
        else if (readOnly) Text("目录仅允许读取", color = scheme.onSurfaceVariant)
        if (area.tree != null && (readOnly || denied || failure.isNotBlank())) {
            TextButton({
                runCatching { renew.launch(directoryPicker(area.tree)) }
                    .onFailure { error = "找不到系统目录选择器" }
            }, enabled = !busy) { Text("重新授权") }
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBackBar(area.title, onBack = ::back)
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("/workspace/$path", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (path.isNotEmpty()) TextButton({ path = path.parentPath() }, enabled = !busy) { Text("上一级") }
                if (area.tree == null && path.isNotEmpty() && files.isEmpty() && !loading && failure.isBlank())
                    TextButton({ action = "删除空目录" }, enabled = !busy) { Text("删除空目录") }
                TextButton({ error = ""; denied = false; refresh++ }, enabled = !busy) { Text("刷新") }
                TextButton({ name = ""; action = "新建目录" }, enabled = !busy) { Text("新建目录") }
                TextButton({ name = ""; content = ""; original = null; action = "新建文件" }, enabled = !busy) { Text("新建文件") }
                TextButton({ runCatching { pick.launch(arrayOf("*/*")) }.onFailure { app.report("找不到文件选择器") } },
                    enabled = !busy) { Text("导入文件") }
            }
            if (canChoose) {
                FilledTonalButton(onClick = {
                    val folder = path
                    val initial = vm.initial
                    vm.engine.run {
                        if (vm.engine.active.value.containsKey(initial.id)) throw Problem("请等当前会话生成结束再切换目录")
                        vm.dao.chooseDirectory(initial, area.id, folder)
                        app.report("已设置会话工作目录")
                    }
                }, enabled = !busy && !loading && failure.isEmpty() && current != path) {
                    Text(if (current == path) "当前会话工作目录" else "设为本会话工作目录")
                }
            } else Text("绑定当前助手后可指定会话目录", style = MaterialTheme.typography.bodySmall)
            if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (action.isEmpty()) notice(error.ifBlank { failure })
            if (!loading && failure.isBlank() && files.isEmpty()) Text("空目录", Modifier.padding(vertical = 20.dp), color = scheme.onSurfaceVariant)
        }
        key(path) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(files) { item ->
                    SettingRowCard(if (item.folder) NyxIcons.Folder else NyxIcons.UploadFile, scheme.primary,
                        scheme.primaryContainer, item.name, if (item.folder) "目录" else
                            item.size?.let { Formatter.formatFileSize(app, it) } ?: "文件", onClick = {
                            if (!busy) {
                                try {
                                    val next = path.child(item.name)
                                    if (item.folder) path = next else { selected = item; action = "文件操作" }
                                } catch (e: Problem) { app.report(e.detail) }
                            }
                        })
                }
            }
        }
    }
    val item = selected
    val target = item?.let { path.child(it.name) }
    fun dismiss() { if (!busy) { action = ""; error = ""; selected = null; original = null; content = ""; incoming = null } }
    if (action == "文件操作" && item != null && target != null) Sheet("文件操作", ::dismiss) {
        Text(item.name)
        notice(error.ifBlank { failure })
        TextButton({ operate({ it.read(target, item) }) {
            original = it; content = it; action = "编辑文本"
        } }, enabled = !busy) { Text("查看或编辑文本") }
        TextButton({ name = target; action = "移动或重命名" }, enabled = !busy) { Text("移动或重命名") }
        TextButton({ runCatching { export.launch(item.name) }.onFailure { app.report("找不到文件选择器") } },
            enabled = !busy) { Text("导出文件") }
        TextButton({
            operate({ fs ->
                val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
                val copy = File(dir, uid() + "-" + item.name.takeLast(80))
                try {
                    copy.outputStream().use { fs.export(target, it, item) }
                    FileProvider.getUriForFile(app, app.packageName + ".capture", copy, item.name)
                } catch (e: Exception) { copy.delete(); throw e }
            }) { uri ->
                val send = Intent(Intent.ACTION_SEND).setType(mimeFor(item.name)).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                app.startActivity(Intent.createChooser(send, "分享工作区文件").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                selected = null
                action = ""
            }
        }, enabled = !busy) { Text("分享副本") }
        TextButton({ action = "确认删除文件" }, enabled = !busy) { Text("删除文件", color = scheme.error) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (action.isNotEmpty()) Sheet(action, ::dismiss,
        if (action == "确认删除文件" || action == "删除空目录") "永久删除" else "保存", {
            val folder = path
            val value = content
            val old = original
            val filename = name
            val uri = incoming
            when (action) {
                "删除空目录" -> operate({ it.removePrivateFolder(folder) }) {
                    action = ""
                    path = folder.parentPath()
                }
                "确认删除文件" -> modify { it.delete(target!!, item) }
                "移动或重命名" -> modify { it.move(target!!, filename, item) }
                "新建目录" -> modify { it.mkdir(folder.child(filename)) }
                "新建文件" -> modify { it.save(folder.child(filename), value) }
                "编辑文本" -> modify { it.save(target!!, value, old, item) }
                "导入文件" -> modify { fs ->
                    val stream = resolver.openInputStream(uri!!) ?: throw Problem("无法读取所选文件")
                    stream.use { fs.import(folder.child(filename), it) }
                }
            }
        }) {
        notice(error.ifBlank { failure })
        if (action == "确认删除文件") Text("将永久删除「$target」。手机目录内会删除原件，无法撤销。")
        else if (action == "删除空目录") Text("删除「$path」后，使用此目录的会话需重新选择目录。")
        else if (action != "编辑文本") Field(when (action) {
            "移动或重命名" -> "相对工作区根目录的目标路径"
            "新建目录" -> "目录名"
            else -> "文件名"
        }, name) { if (!busy) name = it }
        if (action == "新建文件" || action == "编辑文本") {
            if (action == "编辑文本") Text(target.orEmpty())
            Field("UTF-8 文本", content, multiline = true) { if (!busy) content = it }
            Text("文本最多 512 KiB。保存会直接写入当前工作区。", style = MaterialTheme.typography.bodySmall)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
