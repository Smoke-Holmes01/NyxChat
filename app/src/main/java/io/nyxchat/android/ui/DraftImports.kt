package io.nyxchat.android

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.core.content.FileProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

internal enum class DraftSource { CAMERA, GALLERY, MEDIA, DOCUMENT }

@Serializable
private class Selection(
    val source: DraftSource,
    val chat: String,
    val owner: String,
    val revision: Long,
    val blank: Boolean,
    val model: String? = null,
    val capture: String? = null,
)

// Register once per Activity, independent of which chat or settings page is visible.
internal class DraftPicker(private val activity: ComponentActivity, private val imports: () -> DraftImports) {
    private val gallery = activity.registerForActivityResult(ActivityResultContracts.GetMultipleContents()) {
        imports().finish(DraftSource.GALLERY, it)
    }
    private val media = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        imports().finish(DraftSource.MEDIA, listOfNotNull(it))
    }
    private val document = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        imports().finish(DraftSource.DOCUMENT, listOfNotNull(it))
    }
    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = if (ok) runCatching { imports().captureUri() }.getOrNull() else null
        imports().finish(DraftSource.CAMERA, listOfNotNull(uri))
    }
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) takePhoto() else imports().resetSelection("未开启相机权限，可以从相册选择图片")
    }

    private fun takePhoto() {
        try {
            imports().captureUri()?.let { camera.launch(it) }
        } catch (_: RuntimeException) {
            imports().resetSelection("没有可用的相机")
        }
    }

    fun open(source: DraftSource, chat: Chat, messageCount: Int) {
        if (!imports().begin(source, chat, messageCount)) return
        try {
            when (source) {
                DraftSource.CAMERA -> if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
                    takePhoto() else permission.launch(Manifest.permission.CAMERA)
                DraftSource.GALLERY -> gallery.launch("image/*")
                DraftSource.MEDIA -> media.launch(arrayOf("audio/*", "video/*"))
                DraftSource.DOCUMENT -> document.launch(arrayOf("*/*"))
            }
        } catch (_: RuntimeException) {
            imports().resetSelection("无法打开选择器，请检查系统应用")
        }
    }
}

internal class DraftImports(private val vm: Workspace) {
    private val app = vm.app
    private val cameraDir = File(app.cacheDir, "camera")
    private var pending by mutableStateOf<Selection?>(null)
    private var reading = false
    @Volatile private var invalidated = false
    var publishing by mutableStateOf(false)
        private set
    var review by mutableStateOf<Chat?>(null)
        private set

    fun busy(id: String) = pending?.chat == id
    fun reviewed() { review = null }

    fun begin(source: DraftSource, chat: Chat, messageCount: Int): Boolean {
        if (pending != null) {
            app.report("请等待上一个附件导入完成")
            return false
        }
        val capture = if (source == DraftSource.CAMERA) uid() + ".jpg" else null
        // clearEmpty() also removes the hidden row left by a cancelled picker.
        val blank = messageCount == 0 && chat.title.isEmpty() && chat.customTitle == null &&
            chat.queue == null && chat.draft.isEmpty() && !chat.hasAttachments()
        bind(Selection(source, chat.id, chat.assistant, chat.revision, blank, chat.model, capture))
        return true
    }

    private fun bind(selection: Selection) {
        pending = selection
        invalidated = false
        // Reserve an unsaved conversation before opening the picker. A missing row at
        // commit time means it was deleted and must never be recreated by a late result.
        if (selection.blank) vm.engine.run {
            if (pending !== selection || invalidated || vm.dao.chatOwner(selection.chat) != null) return@run
            if (vm.dao.assistant(selection.owner) == null) return@run
            vm.dao.put(Chat(id = selection.chat, assistant = selection.owner,
                revision = selection.revision, model = selection.model))
        }
    }

    fun captureUri(): Uri? {
        val name = pending?.capture ?: return null
        cameraDir.mkdirs()
        return FileProvider.getUriForFile(app, app.packageName + ".capture", File(cameraDir, name))
    }

    fun save(out: Bundle) {
        if (!reading && !invalidated) pending?.let { out.putString("nyx.pick", Json.encodeToString(it)) }
    }

    fun restore(state: Bundle) {
        val saved = state.getString("nyx.pick") ?: return
        runCatching { Json.decodeFromString<Selection>(saved) }.getOrNull()?.let(::bind)
    }

    fun invalidate() {
        invalidated = true
        reviewed()
    }

    fun resetSelection(message: String? = null) {
        pending?.capture?.let { File(cameraDir, it).delete() }
        pending = null
        reading = false
        publishing = false
        if (message != null) app.report(message)
    }

    fun finish(source: DraftSource, uris: List<Uri>) {
        val selection = pending ?: return
        if (selection.source != source || reading) return
        if (uris.isEmpty()) return resetSelection()
        if (invalidated) return resetSelection("会话已变化，请重新选择附件")
        if (uris.any { it.scheme != "content" }) return resetSelection("请从系统选择器选择文件")
        reading = true
        vm.viewModelScope.launch {
            val files = mutableListOf<String>()
            try {
                val excerpt = withContext(Dispatchers.IO) {
                    when (source) {
                        DraftSource.DOCUMENT -> readDocument(app, uris.single())
                        DraftSource.MEDIA -> {
                            files += app.draftFiles.importMedia(uris.single())
                            null
                        }
                        else -> {
                            for (uri in uris) {
                                ensureActive()
                                files += app.draftFiles.import(uri)
                            }
                            selection.capture?.let { File(cameraDir, it).delete() }
                            null
                        }
                    }
                }
                publishing = excerpt != null
                val saved = withContext(vm.engine.serial) { commit(selection, files, excerpt) }
                files.clear()
                if (vm.initial.id != saved.id || vm.page != Page.CHAT) app.report("已导入原会话的草稿")
                else if (excerpt != null) review = saved
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.report((e as? Problem)?.detail ?: "导入失败，请检查文件格式、读取权限和存储空间")
            } finally {
                if (files.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) {
                    files.forEach { app.draftFiles.file(it).delete() }
                }
                resetSelection()
            }
        }
    }

    // On the engine's serial dispatcher, like sends, draft writes, cleanup and restore.
    private fun commit(selection: Selection, files: List<String>, excerpt: String?): Chat {
        val chat = vm.dao.chat(selection.chat)
        if (invalidated || chat == null || chat.assistant != selection.owner || chat.revision != selection.revision)
            throw Problem("草稿已变化，请重新选择附件")
        val updated = when (selection.source) {
            DraftSource.DOCUMENT -> {
                val text = listOf(chat.draft, checkNotNull(excerpt)).filter { it.isNotBlank() }.joinToString("\n\n") + "\n"
                if (text.length > TEXT_LIMIT) throw Problem("草稿过长，请先精简")
                chat.copy(draft = text)
            }
            DraftSource.MEDIA -> {
                val previous = chat.media.orEmpty().images()
                val size = previous.sumOf { app.pictures.file(it).length() } + app.draftFiles.file(files.single()).length()
                if (previous.size >= 6 || size > MEDIA_LIMIT) throw Problem("每条消息最多 6 个音视频，合计不超过 12 MiB")
                chat.copy(media = (previous + files).joinToString(","))
            }
            else -> chat.copy(pictures = (chat.pictures.images() + files).joinToString(","))
        }
        val moved = mutableListOf<File>()
        try {
            for (name in files) {
                val target = app.pictures.file(name)
                if (target.exists() || !app.draftFiles.file(name).renameTo(target)) throw Problem("无法保存附件，请检查存储空间")
                moved += target
            }
            vm.dao.put(updated)
            return updated
        } catch (e: Exception) {
            moved.forEach { it.delete() }
            throw e
        }
    }
}
