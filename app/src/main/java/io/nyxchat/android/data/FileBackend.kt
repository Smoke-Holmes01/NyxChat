package io.nyxchat.android

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.webkit.MimeTypeMap
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal data class WorkEntry(val name: String, val folder: Boolean, val size: Long?, val modified: Long?, val key: String)

internal interface FileBackend {
    val root: WorkEntry
    fun list(parent: WorkEntry): List<WorkEntry>
    fun open(file: WorkEntry): InputStream
    fun create(parent: WorkEntry, name: String, source: File?)
    fun replace(file: WorkEntry, source: File)
    fun move(file: WorkEntry, from: WorkEntry, to: WorkEntry, name: String)
    fun delete(file: WorkEntry)
}

internal class PrivateFiles(directory: File) : FileBackend {
    private val dir = directory.canonicalFile
    init {
        if (Files.isSymbolicLink(directory.toPath()) || (!dir.isDirectory && !dir.mkdirs())) throw Problem("无法打开工作区")
    }
    private fun File.entry() = WorkEntry(name, isDirectory, if (isFile) length() else null, lastModified(), path)
    override val root = dir.entry()
    fun removeEmpty(path: String) {
        val target = checked(File(dir, workPath(path)))
        if (!target.isDirectory || !target.delete()) throw Problem("只能移除空目录，请先移走其中的文件")
    }
    private fun checked(file: File): File {
        if (file != dir && (!file.path.startsWith(dir.path + File.separator) ||
            Files.isSymbolicLink(file.toPath()) || file.canonicalFile != file)) throw Problem("文件超出工作区或为符号链接")
        return file
    }
    private fun WorkEntry.file() = checked(File(key))
    private fun vacant(parent: WorkEntry, name: String) = checked(File(parent.file(), name)).also {
        if (it.exists()) throw Problem("目标已存在")
    }
    override fun list(parent: WorkEntry): List<WorkEntry> {
        val files = parent.file().listFiles() ?: throw Problem("无法读取目录")
        return files.filter { !Files.isSymbolicLink(it.toPath()) && (it.isDirectory || it.isFile) }
            .map { checked(it).entry() }
    }
    override fun open(file: WorkEntry) = file.file().inputStream()
    override fun create(parent: WorkEntry, name: String, source: File?) {
        val target = vacant(parent, name)
        if (source == null) {
            if (!target.mkdir()) throw Problem("无法创建目录")
        } else if (!source.renameTo(target)) throw Problem("保存失败，请检查可用空间")
    }
    override fun replace(file: WorkEntry, source: File) {
        val target = file.file()
        if (!target.isFile) throw Problem("文件已变化")
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) { throw Problem("无法安全替换文件，原内容已保留") }
    }
    override fun move(file: WorkEntry, from: WorkEntry, to: WorkEntry, name: String) {
        if (!file.file().renameTo(vacant(to, name))) throw Problem("移动失败")
    }
    override fun delete(file: WorkEntry) {
        val target = file.file()
        if (!target.isFile || !target.delete()) throw Problem("删除失败")
    }
}

internal fun mimeFor(name: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: if (name.endsWith(".md")) "text/markdown" else "application/octet-stream"

// IDs come from the picker and direct child queries only. A model cannot supply a content URI.
internal class MountedFiles(private val resolver: ContentResolver, private val tree: Uri) : FileBackend {
    fun checkAccess(write: Boolean = false) {
        // A temporary picker grant can still work after the persistent one was released.
        val permission = resolver.persistedUriPermissions.find { it.uri == tree }
        if (permission?.isReadPermission != true) throw Problem("目录授权已失效，请重新选择原目录")
        if (write && !permission.isWritePermission) throw Problem("目录只有读取权限，请重新授权后再保存")
    }
    override val root = WorkEntry("", true, null, null, Docs.getTreeDocumentId(tree))
    private fun WorkEntry.uri() = Docs.buildDocumentUriUsingTree(tree, key)
    override fun list(parent: WorkEntry): List<WorkEntry> {
        checkAccess()
        val uri = Docs.buildChildDocumentsUriUsingTree(tree, parent.key)
        val projection = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME, Doc.COLUMN_MIME_TYPE, Doc.COLUMN_SIZE, Doc.COLUMN_LAST_MODIFIED)
        val cursor = resolver.query(uri, projection, null, null, null) ?: throw Problem("读取失败，请重新授权目录")
        return cursor.use {
            if (it.extras.getBoolean(Docs.EXTRA_LOADING)) throw Problem("目录正在加载，请稍后刷新")
            if (it.extras.getCharSequence(Docs.EXTRA_ERROR) != null) throw Problem("文件提供方读取目录失败，请稍后刷新")
            buildList {
                while (it.moveToNext()) {
                    val id = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    if (id == root.key || id == parent.key) throw Problem("目录包含循环引用")
                    add(WorkEntry(name, it.getString(2) == Doc.MIME_TYPE_DIR,
                        if (it.isNull(3)) null else it.getLong(3), if (it.isNull(4)) null else it.getLong(4), id))
                }
            }
        }
    }
    override fun open(file: WorkEntry): InputStream {
        checkAccess()
        return resolver.openInputStream(file.uri()) ?: throw Problem("无法读取文件")
    }
    private fun write(uri: Uri, source: File) {
        checkAccess(write = true)
        val out = resolver.openOutputStream(uri, "wt") ?: throw Problem("文件提供方未允许写入")
        out.use { output -> source.inputStream().use { it.copyTo(output) } }
    }
    override fun create(parent: WorkEntry, name: String, source: File?) {
        checkAccess(write = true)
        val uri = Docs.createDocument(resolver, parent.uri(), if (source == null) Doc.MIME_TYPE_DIR else mimeFor(name), name)
            ?: throw Problem("文件提供方未允许新建")
        try {
            val actual = list(parent).singleOrNull { it.key == Docs.getDocumentId(uri) }
            if (actual?.name != name) throw Problem("文件提供方修改了文件名，请换一个名称")
            if (source != null) write(uri, source)
        } catch (e: Exception) {
            runCatching {
                checkAccess(write = true)
                Docs.deleteDocument(resolver, uri)
            }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }
    override fun replace(file: WorkEntry, source: File) = write(file.uri(), source)
    override fun move(file: WorkEntry, from: WorkEntry, to: WorkEntry, name: String) {
        var uri = file.uri()
        val changingFolder = from.key != to.key
        if (changingFolder) {
            if (list(to).any { it.name == file.name }) throw Problem("目标目录已有同名文件，请先重命名")
            checkAccess(write = true)
            uri = Docs.moveDocument(resolver, uri, from.uri(), to.uri()) ?: throw Problem("此目录不支持移动")
        }
        if (name != file.name) {
            val renamed = runCatching {
                checkAccess(write = true)
                Docs.renameDocument(resolver, uri, name)
            }.getOrNull()
            if (renamed == null) throw Problem(if (changingFolder) "已移动，但重命名失败，请刷新目录" else "重命名失败")
            if (list(to).none { it.key == Docs.getDocumentId(renamed) && it.name == name })
                throw Problem("文件提供方调整了文件名，请刷新目录")
        }
    }
    override fun delete(file: WorkEntry) {
        checkAccess(write = true)
        if (!Docs.deleteDocument(resolver, file.uri())) throw Problem("文件提供方未允许删除")
    }
}
