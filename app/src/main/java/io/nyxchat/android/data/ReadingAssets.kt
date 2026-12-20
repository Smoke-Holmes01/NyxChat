package io.nyxchat.android

import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.InputStream

internal class LocalFont(private val directory: File) {
    val file get() = File(directory, "reading-font")
    fun read(): Typeface? = if (file.isFile) Typeface.Builder(file).build() else null

    fun import(stream: InputStream) {
        val temporary = File.createTempFile("typeface-", ".tmp", directory)
        try {
            temporary.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var size = 0
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    size += count
                    if (size > 32 * 1024 * 1024) throw Problem("字体不能超过 32 MiB")
                    output.write(buffer, 0, count)
                }
            }
            val magic = temporary.inputStream().use { java.io.DataInputStream(it).readInt() }
            if (magic !in setOf(0x00010000, 0x4f54544f, 0x74746366) || Typeface.Builder(temporary).build() == null)
                throw Problem("无法读取该字体，请使用有效的 TTF、OTF 或 TTC")
            if (!temporary.renameTo(file)) throw Problem("无法保存字体")
        } finally { temporary.delete() }
    }
}

internal suspend fun NyxApp.importDecoration(uri: Uri, assistant: String?) = storageAction { options ->
    val dao = db.store()
    val owner = assistant?.let { dao.assistant(it) ?: throw Problem("助手已删除") }
    val name = pictures.import(uri)
    try {
        if (owner == null) dao.restoreOptions(options.copy(myPortrait = name, showUser = true))
        else dao.put(owner.copy(wallpaper = name, animated = false, wallpaperZoom = null, wallpaperX = null, wallpaperY = null, wallpaperFit = null))
    } catch (e: Exception) {
        pictures.file(name).delete()
        throw e
    }
}
