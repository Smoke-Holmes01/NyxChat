package io.nyxchat.android

import java.io.File
import java.util.concurrent.Callable

enum class FileGroup(val label: String) {
    IMAGE("图片"), AUDIO("音频"), VIDEO("视频"), PORTRAIT("头像"), WALLPAPER("背景"), UNUSED("未引用")
}

data class AttachmentLink(val id: String, val origin: String, val title: String, val files: String)
data class StoredFile(val name: String, val bytes: Long, val modified: Long, val links: List<AttachmentLink>) {
    val group get() = when {
        links.isEmpty() -> FileGroup.UNUSED
        links.all { it.origin == "背景" } -> FileGroup.WALLPAPER
        links.all { it.origin == "助手" || it.origin == "个人头像" } -> FileGroup.PORTRAIT
        name.endsWith(".jpg") -> FileGroup.IMAGE
        name.mediaKind().video -> FileGroup.VIDEO
        else -> FileGroup.AUDIO
    }
}

data class CleanupResult(val bytes: Long, val removed: Int, val failed: Int)

internal class AttachmentStorage(private val db: NyxDatabase, private val pictures: Pictures) {
    private val dao = db.store()

    private fun linkedFiles(): Map<String, List<AttachmentLink>> {
        val byName = mutableMapOf<String, MutableList<AttachmentLink>>()
        for (link in dao.attachmentLinks()) for (name in link.files.images().distinct())
            byName.getOrPut(name) { mutableListOf() }.add(link)
        return byName
    }

    private fun File.entry(links: Map<String, List<AttachmentLink>>) =
        StoredFile(name, length(), lastModified(), links[name].orEmpty())

    fun list(): List<StoredFile> {
        val links = linkedFiles()
        return pictures.localFiles().map { it.entry(links) }
            .sortedWith(compareByDescending<StoredFile> { it.bytes }.thenBy { it.name })
    }

    fun clean(selection: List<StoredFile>): CleanupResult {
        if (selection.isEmpty()) throw Problem("请先选择附件")
        val names = selection.map { it.name }.toSet()
        val files = db.runInTransaction(Callable {
            val links = linkedFiles()
            val current = pictures.localFiles().filter { it.name in names }
            if (selection.size != current.size || current.map { it.entry(links) }.toSet() != selection.toSet())
                throw Problem("文件或引用已变化，请刷新后重新选择")
            val affected = selection.flatMap { it.links }.distinctBy { it.origin to it.id }
            fun String.withoutSelected() = images().filterNot { it in names }.joinToString(",")
            val chats = mutableSetOf<String>()
            // Calculate numbers once per conversation, before removing any of its images.
            val imageChats = affected.asSequence().filter { link ->
                link.files.images().any { it in names && it.endsWith(".jpg") }
            }.mapNotNull { link ->
                when (link.origin) {
                    "草稿" -> link.id
                    "提问", "回答" -> dao.message(link.id)?.chat
                    else -> null
                }
            }.toSet()
            for (id in imageChats) {
                val chat = dao.chat(id) ?: throw Problem("会话已变化")
                val history = dao.history(id)
                val images = history.numberImages()
                val first = images.firstOrNull { it.file in names }?.number
                if (first != null) dao.put(dao.reviewImageReferences(chat, history, first))
                else {
                    val index = chat.pictures.images().indexOfFirst { it in names }
                    if (index >= 0) dao.put(chat.copy(draft = chat.draft.changedImages(images.size + index + 1)))
                }
            }
            for (link in affected) when (link.origin) {
                "个人头像" -> dao.removeMyPortrait()
                "背景" -> {
                    val owner = dao.assistant(link.id) ?: throw Problem("助手已变化")
                    dao.put(owner.copy(wallpaper = null))
                }
                "助手" -> {
                    val owner = dao.assistant(link.id) ?: throw Problem("助手已变化")
                    dao.put(owner.copy(portrait = null))
                }
                "草稿" -> {
                    val draft = dao.chat(link.id) ?: throw Problem("草稿已变化")
                    dao.put(draft.copy(pictures = draft.pictures.withoutSelected(),
                        media = draft.media?.withoutSelected()?.ifEmpty { null }))
                    chats.add(draft.id)
                }
                else -> {
                    val msg = dao.message(link.id) ?: throw Problem("消息已变化")
                    val images = msg.pictures.withoutSelected()
                    val media = msg.media?.withoutSelected()?.ifEmpty { null }
                    val body = if (images.isEmpty() && media == null && msg.pasted == null && msg.body.isBlank())
                        "〔附件已清理〕" else msg.body
                    dao.put(msg.copy(pictures = images, media = media, body = body))
                    chats.add(msg.chat)
                }
            }
            for (id in chats) {
                val chat = dao.chat(id) ?: throw Problem("会话已变化")
                dao.put(chat.copy(revision = chat.revision + 1))
            }
            if (linkedFiles().keys.any { it in names }) throw Problem("有附件仍被使用，已取消清理")
            current
        })
        // Commit the reference changes first. Any file left after interruption is unreferenced.
        var bytes = 0L
        var removed = 0
        for (file in files) {
            val size = file.length()
            if (file.delete()) { bytes += size; removed++ }
        }
        return CleanupResult(bytes, removed, files.size - removed)
    }
}
