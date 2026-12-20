package io.nyxchat.android

import android.graphics.BitmapFactory
import java.io.*

internal class Backup(
    private val context: android.content.Context,
    private val db: NyxDatabase,
    private val pictures: Pictures,
    private val scratch: File,
) {
    private val dao = db.store()

    fun export(options: Options, output: OutputStream) = export(options) { output }

    fun export(options: Options, destination: () -> OutputStream) {
        val temp = File.createTempFile("export-", ".zip", scratch)
        try {
            Archive.write({ name -> pictures.file(name).also(::validateAttachment) }, temp.outputStream()) { write ->
                db.runInTransaction {
                    val settings = options.copy(fontFace = options.fontFace?.takeUnless { it == "local" }).webKeys(export = true)
                    val services = dao.allProviders().map {
                        PortableProvider(it.copy(encryptedKey = "", sealedHeaders = null,
                            enabled = it.enabled && !it.protocol.localAccount), Vault.open(it), it.headersText())
                    }
                    val owners = dao.allAssistants().map { a -> a.servers(a.servers().map { it.credentials(true) }) }
                    val header = Snapshot(settings, services, dao.allModels(), owners, dao.allChats(),
                        emptyList(), emptyList(), dao.allMemories())
                    write(header, dao.backupPages())
                }
            }
            temp.inputStream().use { input -> destination().use { input.copyTo(it) } }
        } finally {
            temp.delete()
        }
    }

    private fun validateAttachment(file: File) {
        if (file.extension != "jpg") return file.checkMedia()
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, info)
        if (info.outMimeType != "image/jpeg" || info.outWidth !in 1..1600 || info.outHeight !in 1..1600)
            throw Problem("图片缺失、格式或尺寸无效")
        val preview = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 4 })
            ?: throw Problem("无法读取图片内容")
        preview.recycle()
    }

    fun prepare(input: InputStream): Pending {
        val staged = linkedMapOf<String, File>()
        val history = BackupHistory(context, scratch)
        try {
            val data = Archive.read(input, scratch, history::stage) { old ->
                File(scratch, uid() + "." + old.substringAfterLast('.')).also { staged[old] = it }
            }
            staged.values.forEach(::validateAttachment)
            val providers = data.providers.map {
                it.config.copy(encryptedKey = Vault.seal(it.apiKey, it.config.id)).withHeaders(it.headers)
            }
            val owners = data.assistants.map { a ->
                a.servers(a.servers().map { server ->
                    server.credentials(false).copy(tools = server.tools.map { it.copy(approve = true) })
                })
            }
            return Pending(data.copy(providers = emptyList(), assistants = owners, options = data.options.webKeys(export = false)), providers, staged, history)
        } catch (e: Exception) {
            staged.values.forEach { it.delete() }
            history.close()
            throw e
        }
    }

    inner class Pending(
        private val data: Snapshot,
        private val providers: List<Provider>,
        private val staged: Map<String, File>,
        private val history: BackupHistory,
    ) : Closeable {
        val summary = "${data.assistants.size} 个助手、${data.chats.size} 段对话、${data.messages.size + history.count} 条消息、" +
            "${staged.size} 个图片或音视频附件、${providers.size} 个服务商和 ${data.models.size} 个模型、${data.memories.size} 条记忆"
        private fun remap(value: String) = value.images().joinToString(",") { staged.getValue(it).name }
        private var closed = false

        // Fresh names make the Room commit the only switch. A process killed before
        // or after it leaves only unreferenced files for the startup sweep.
        @Synchronized fun restore() {
            check(!closed)
            val moved = mutableListOf<File>()
            try {
                for (file in staged.values) {
                    val target = pictures.file(file.name)
                    if (target.exists() || !file.renameTo(target)) throw Problem("附件写入失败，请检查可用空间")
                    moved.add(target)
                }
                db.runInTransaction {
                    dao.clearChats()
                    dao.clearModels()
                    dao.clearProviders()
                    dao.clearAssistants()
                    dao.clearUsage()
                    dao.clearMemories()
                    data.memories.forEach(dao::put)
                    providers.forEach(dao::put)
                    data.models.forEach(dao::put)
                    data.assistants.forEach { owner ->
                        dao.put(owner.copy(wallpaper = owner.wallpaper?.let(::remap), portrait = owner.portrait?.let(::remap),
                            memoryEpoch = if (owner.autoMemory == true) uid() else owner.memoryEpoch))
                    }
                    data.chats.forEach { dao.put(it.copy(pictures = remap(it.pictures), media = it.media?.let(::remap), webMode = null)) }
                    fun restorePage(page: BackupPage) {
                        page.messages.forEach { dao.put(it.copy(pictures = remap(it.pictures), media = it.media?.let(::remap))) }
                        page.usage.forEach(dao::record)
                    }
                    restorePage(BackupPage(data.messages, data.usage))
                    history.replay(::restorePage)
                    dao.restoreOptions(data.options.copy(myPortrait = data.options.myPortrait?.let(::remap)))
                }
            } catch (e: Exception) {
                moved.forEach { it.delete() }
                throw e
            } finally {
                close()
            }
            // Failure to reclaim old files must not turn a committed restore into an error.
            try { pictures.sweep(dao.attachments()) } catch (_: Exception) { /* retry on startup */ }
        }

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            staged.values.forEach { it.delete() }
            history.close()
        }
    }
}

