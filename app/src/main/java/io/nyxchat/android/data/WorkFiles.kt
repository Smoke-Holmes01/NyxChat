package io.nyxchat.android

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.net.toUri
import kotlinx.serialization.json.*
import java.io.*
import java.nio.ByteBuffer

private const val EDIT_BYTES = 512 * 1024
private const val COPY_BYTES = 32 * 1024 * 1024
private val control = Regex("[\\p{Cc}\\p{Cf}]")

internal fun validWorkName(name: String): String {
    if (name.isBlank() || name == "." || name == ".." || name.toByteArray().size > 255 ||
        name.any { it in "/\\:" } || control.containsMatchIn(name)) throw Problem("名称无效，请使用普通文件名")
    return name
}

internal fun workPath(path: String): String {
    if (path == "." || path.isEmpty()) return ""
    val parts = path.split('/')
    if (parts.size > 32 || path.length > 2048) throw Problem("目录层级或路径过长")
    return parts.joinToString("/") { validWorkName(it) }
}

internal fun String.child(name: String): String = workPath(if (isEmpty()) validWorkName(name) else "$this/${validWorkName(name)}")
internal fun String.parentPath() = substringBeforeLast('/', "")
internal fun String.baseName() = validWorkName(substringAfterLast('/'))

private fun InputStream.copyLimited(output: OutputStream, limit: Int) {
    val buffer = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        total += count
        if (total > limit) throw Problem(if (limit == EDIT_BYTES) "文本编辑和模型读取限 512 KiB" else "文件传输限 32 MiB")
        output.write(buffer, 0, count)
    }
}

internal fun workBackend(context: Context, space: WorkArea): FileBackend {
    if (space.tree != null) {
        return MountedFiles(context.contentResolver, space.tree.toUri()).also { it.checkAccess() }
    }
    if (java.util.UUID.fromString(space.id).toString() != space.id) throw Problem("工作区 ID 无效")
    return PrivateFiles(File(context.noBackupFilesDir, "areas/" + space.id))
}

internal class WorkFiles(private val backend: FileBackend, private val cache: File, private val base: String = "") {
    private fun resolve(path: String): WorkEntry {
        val target = listOf(workPath(base), workPath(path)).filter { it.isNotEmpty() }.joinToString("/")
        var entry = backend.root
        if (target.isNotEmpty()) for (name in target.split('/')) {
            if (!entry.folder) throw Problem("上级路径不是目录")
            entry = backend.list(entry).singleOrNull { it.name == name } ?: throw Problem("文件不存在或存在同名项，请刷新")
        }
        return entry
    }
    private fun directory(path: String) = resolve(path).also { if (!it.folder) throw Problem("请选择目录") }
    private fun file(path: String, expected: WorkEntry? = null) = resolve(path).also {
        if (it.folder) throw Problem("请选择文件，不能操作整个目录")
        if (expected != null && it != expected) throw Problem("文件已变化，请刷新")
    }
    private fun vacant(path: String): WorkEntry {
        if (workPath(path).isEmpty()) throw Problem("需要文件路径")
        val parent = directory(path.parentPath())
        if (backend.list(parent).any { it.name == path.baseName() }) throw Problem("目标已存在")
        return parent
    }
    fun list(path: String) = backend.list(directory(path))
        .sortedWith(compareByDescending<WorkEntry> { it.folder }.thenBy { it.name })
    fun removePrivateFolder(path: String) {
        if (backend !is PrivateFiles || base.isNotEmpty()) throw Problem("仅支持本机空目录")
        directory(path)
        backend.removeEmpty(path)
    }
    fun mkdir(path: String) = backend.create(vacant(path), path.baseName(), null)

    fun read(path: String, expected: WorkEntry? = null): String {
        val output = ByteArrayOutputStream()
        backend.open(file(path, expected)).use { it.copyLimited(output, EDIT_BYTES) }
        val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString() }
        catch (_: java.nio.charset.CharacterCodingException) { throw Problem("仅支持 UTF-8 文本") }
        if ('\u0000' in text) throw Problem("不能编辑二进制文件")
        return text
    }

    private fun stage(input: InputStream, limit: Int, commit: (File) -> Unit) {
        val temp = File.createTempFile("work-", ".part", cache)
        try {
            temp.outputStream().use { input.copyLimited(it, limit) }
            commit(temp)
        } finally { temp.delete() }
    }
    fun import(path: String, input: InputStream) =
        stage(input, COPY_BYTES) { backend.create(vacant(path), path.baseName(), it) }
    fun export(path: String, output: OutputStream, expected: WorkEntry? = null) =
        backend.open(file(path, expected)).use { it.copyLimited(output, COPY_BYTES) }

    fun save(path: String, value: String, original: String? = null, expected: WorkEntry? = null) {
        if ('\u0000' in value) throw Problem("不支持二进制文件")
        stage(value.byteInputStream(), EDIT_BYTES) { source ->
            if (original == null) backend.create(vacant(path), path.baseName(), source)
            else {
                val prior = file(path, expected)
                if (read(path, prior) != original) throw Problem("文件已被修改，请重新打开")
                backend.replace(prior, source)
            }
        }
    }

    fun move(path: String, destination: String, expected: WorkEntry? = null) {
        val source = file(path, expected)
        backend.move(source, directory(path.parentPath()), vacant(destination), destination.baseName())
    }
    fun delete(path: String, expected: WorkEntry? = null) = backend.delete(file(path, expected))

    fun perform(tool: FileTool, args: JsonObject): String {
        fun field(key: String) = (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw Problem("缺少文本参数 $key")
        fun offset(total: Int): Int {
            val n = args["offset"]?.jsonPrimitive?.intOrNull ?: if ("offset" in args) -1 else 0
            if (n !in 0..total) throw Problem("offset 超出范围")
            return n
        }
        val path = workPath(field("path"))
        if (path.isEmpty() && tool != FileTool.LIST) throw Problem("请指定文件或目录名")
        return when (tool) {
            FileTool.RUN, FileTool.LOG, FileTool.STOP -> throw Problem("终端工具不能访问宿主文件")
            FileTool.LIST -> {
                val entries = list(path)
                val start = offset(entries.size)
                val page = entries.drop(start).take(20)
                buildJsonObject {
                    put("total", entries.size)
                    if (start + page.size < entries.size) put("nextOffset", start + page.size)
                    putJsonArray("items") {
                        for (entry in page) addJsonObject {
                            put("name", entry.name); put("directory", entry.folder); entry.size?.let { put("bytes", it) }
                        }
                    }
                }.toString()
            }
            FileTool.READ -> {
                val body = read(path)
                val start = offset(body.length)
                if (start < body.length && body[start].isLowSurrogate()) throw Problem("请从完整字符处继续读取")
                var end = (start + 7400).coerceAtMost(body.length)
                if (end < body.length && body[end].isLowSurrogate()) end--
                (if (end < body.length) "下一段 offset=$end\n" else "文件末段\n") + body.substring(start, end)
            }
            FileTool.WRITE -> {
                val exists = list(path.parentPath()).any { it.name == path.baseName() }
                save(path, field("content"), if (exists) read(path) else null)
                "已写入 $path"
            }
            FileTool.EDIT -> {
                val text = read(path)
                val before = field("before")
                val index = text.indexOf(before)
                if (before.isEmpty() || index < 0 || text.lastIndexOf(before) != index) throw Problem("原文必须非空并且只出现一次")
                save(path, text.replaceRange(index, index + before.length, field("after")), text)
                "已编辑 $path"
            }
            FileTool.MOVE -> {
                val destination = workPath(field("destination"))
                move(path, destination)
                "已移动到 $destination"
            }
            FileTool.DELETE -> { delete(path); "已删除 $path" }
            FileTool.MKDIR -> { mkdir(path); "已创建 $path" }
        }
    }
}

// Shared by the UI and model callbacks to serialize changes within this process.
internal object FileOperations {
    private val lock = Any()
    fun revoke(action: () -> Unit) = synchronized(lock) { action() }
    fun mount(app: NyxApp, data: Intent, title: String, renew: WorkArea? = null): String = synchronized(lock) {
        val tree = data.data ?: throw Problem("未选择目录")
        if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree)) throw Problem("请选择系统目录")
        val resolver = app.contentResolver
        val dao = app.engine.dao
        val existing = dao.byTree(tree.toString())
        if (renew != null && existing != renew) throw Problem("所选目录与原工作区不符，请重新选择原目录")
        if (data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) throw Problem("未获得读取权限")
        val write = data.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        val flags = if (write) Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            else Intent.FLAG_GRANT_READ_URI_PERMISSION
        val previous = resolver.persistedUriPermissions.find { it.uri == tree }
        try {
            resolver.takePersistableUriPermission(tree, flags)
            val held = resolver.persistedUriPermissions.find { it.uri == tree }
            if (held?.isReadPermission != true) throw Problem("无法保留目录授权")
            if (existing == null) dao.addArea(WorkArea(title = title, tree = tree.toString()))
            when {
                !held.isWritePermission -> "目录已挂载，仅允许读取"
                existing != null -> "目录已重新授权"
                else -> "目录已挂载，尚未授权助手"
            }
        } catch (e: Exception) {
            if (previous?.isReadPermission != true) runCatching {
                resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (write && previous?.isWritePermission != true) runCatching {
                resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            throw Problem("挂载失败，请检查目录权限和名称是否重复")
        }
    }

    fun <T> run(context: Context, area: WorkArea, path: String = "", block: (WorkFiles) -> T): T =
        synchronized(lock) {
            val backend = workBackend(context, area)
            val result = block(WorkFiles(backend, context.cacheDir, path))
            // A slow provider may finish a read after Android has withdrawn the grant.
            if (backend is MountedFiles) backend.checkAccess()
            result
        }
}
