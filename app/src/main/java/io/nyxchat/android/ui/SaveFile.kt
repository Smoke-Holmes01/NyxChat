package io.nyxchat.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.*

internal sealed class SaveFile(val name: String, val mime: String, val success: String) {
    abstract suspend fun write(out: OutputStream, app: NyxApp)

    class Code(private val block: Block) : SaveFile(block.filename(), "text/plain", "代码已保存") {
        override suspend fun write(out: OutputStream, app: NyxApp) = out.write(block.body.toByteArray())
    }

    class TableCsv(private val csv: String) : SaveFile("NyxChat-table.csv", "text/csv", "表格已导出") {
        override suspend fun write(out: OutputStream, app: NyxApp) = out.write(csv.toByteArray(Charsets.UTF_8))
    }

    class Photo(private val photo: File) : SaveFile("NyxChat-${photo.name}", "image/jpeg", "图片已保存") {
        override suspend fun write(out: OutputStream, app: NyxApp) {
            if (!photo.isFile || photo.length() == 0L) throw Problem("图片已不可用")
            photo.inputStream().use { it.copyTo(out) }
        }
    }

    class Conversation(
        private val title: String, private val selection: ExportSelection,
        private val thoughts: Boolean, private val png: Boolean,
    ) : SaveFile(if (png) "NyxChat.png" else "NyxChat.md", if (png) "image/png" else "text/markdown",
        "已导出 ${selection.size} 条消息") {
        override suspend fun write(out: OutputStream, app: NyxApp) {
            val context = currentCoroutineContext()
            val dao = app.db.store()
            val messages = selection.rows(dao, thoughts) { context.ensureActive() }
            if (png) renderPng(out, title, messages, thoughts, app.pictures)
            else writeMarkdown(out, title, messages, thoughts, app.pictures)
            selection.checkVersion(dao)
        }
    }
}

internal fun selectionExport(chat: Chat, frame: HistoryFrame, selected: Set<String>, thoughts: Boolean, png: Boolean): SaveFile {
    val selection = ExportSelection(chat, frame, selected)
    // Auto-generated titles may quote a message the user left out.
    val title = if (selection.size == frame.items.size) chat.label() else "NyxChat 对话节选"
    return SaveFile.Conversation(title, selection, thoughts, png)
}

// The picker can outlive the bubble or sheet. Keep its immutable payload outside the
// composition and outside saved-instance-state (a large conversation won't fit in a Bundle).
internal class SaveSession {
    var pending by mutableStateOf<SaveFile?>(null)
        private set
    var completed by mutableLongStateOf(0L)
        private set
    private var writing = false

    fun launch(app: NyxApp, file: SaveFile, open: (Intent) -> Unit) {
        if (pending != null) return app.report("请等待上一个文件保存完成")
        pending = file
        try {
            open(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(file.mime).putExtra(Intent.EXTRA_TITLE, file.name))
        } catch (_: RuntimeException) {
            pending = null
            app.report("无法打开系统文件选择器")
        }
    }

    fun finish(vm: Workspace, uri: Uri?) {
        val file = pending ?: return
        if (writing) return
        if (uri == null) {
            pending = null
            return
        }
        writing = true
        vm.viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (uri.scheme != "content") throw Problem("请选择可写入的文档位置")
                    // Render completely before truncating the destination. Failed image reads
                    // or oversized PNGs must not leave a partial transcript in a shared folder.
                    val temp = File.createTempFile("export-", ".tmp", vm.app.cacheDir)
                    try {
                        temp.outputStream().buffered().use { file.write(it, vm.app) }
                        ensureActive()
                        val out = vm.app.contentResolver.openOutputStream(uri, "wt") ?: throw Problem("无法写入文件")
                        out.use { sink -> temp.inputStream().use { it.copyTo(sink) } }
                    } finally { temp.delete() }
                }
                if (file is SaveFile.Conversation) completed++
                vm.app.report(file.success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.app.report((e as? Problem)?.detail ?: "保存失败，请检查存储空间和文件权限")
            } finally {
                writing = false
                pending = null
            }
        }
    }
}

internal val LocalSaveFile = staticCompositionLocalOf<(SaveFile) -> Unit> { error("Missing document picker") }

@Composable
internal fun DocumentPicker(vm: Workspace, content: @Composable () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vm.saves.finish(vm, result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    val save: (SaveFile) -> Unit = remember(vm, picker) {
        { file -> vm.saves.launch(vm.app, file) { picker.launch(it) } }
    }
    CompositionLocalProvider(LocalSaveFile provides save, content = content)
}
