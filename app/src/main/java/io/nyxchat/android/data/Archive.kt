@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.nyxchat.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.*
import java.security.MessageDigest
import java.util.zip.*

private const val MIB = 1024L * 1024
private const val MAX_TOTAL = 1024 * MIB
private const val MAX_DATA = 16 * MIB
private const val MAX_PAGE = 4 * MIB
private const val MAX_PAGES = 4096
private const val MAX_IMAGE = 12 * MIB
private const val MAX_FILES = 5000
private val pictureName = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}\\.jpg")
private val json = Json { encodeDefaults = true }

@Serializable
private data class Manifest(
    val format: String, val version: Int, val sha256: Map<String, String>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val pages: Int = 0,
)

@Serializable
internal data class PortableProvider(val config: Provider, val apiKey: String, val headers: String = "")

@Serializable
internal data class Snapshot(
    val options: Options,
    val providers: List<PortableProvider>,
    val models: List<Model>,
    val assistants: List<Assistant>,
    val chats: List<Chat>,
    val messages: List<Message>,
    val usage: List<Usage>,
    val memories: List<Memory> = emptyList(),
) {
    fun validate(history: ((BackupPage) -> Unit) -> Unit = {}): Set<String> {
        fun valid(ok: Boolean) {
            if (!ok) throw Problem("备份中的记录或关联无效")
        }
        fun ids(list: List<String>): Set<String> {
            val unique = list.toSet()
            valid(unique.size == list.size && unique.all { it.isNotBlank() && it.length <= 128 })
            return unique
        }
        // A single oversized row can make an Android CursorWindow unreadable.
        fun row(vararg fields: String?) {
            if (fields.sumOf { it?.length?.toLong() ?: 0L } > 500_000)
                throw Problem("单条记录过大，无法安全恢复")
        }
        row(options.global, options.nickname, options.avatar, options.quickModel, options.ocrModel, options.memoryModel, options.imageModel, options.titlePrompt, options.ocrPrompt)
        valid(options.pasteLimit == null || options.pasteLimit == 0 || options.pasteLimit in 100..TEXT_LIMIT)
        options.checkNetwork()
        options.webConfig().validate()
        valid((options.fontScale ?: 100) in 75..160)
        valid(options.fontFace in listOf(null, "serif", "mono", "sans"))
        valid(options.identity in listOf(null, "model", "assistant"))
        valid(options.navigation in listOf(null, "left", "right", "off"))
        valid((options.bubbleOpacity ?: 100) in 0..100)
        valid(assistants.all { (it.opacity ?: 30) in 0..100 })
        val efforts = listOf(null, "low", "medium", "high", "default")
        valid(assistants.all { it.effort in efforts && (it.temperature ?: 1.0) in 0.0..2.0 &&
            (it.topP ?: 1.0) in 0.0..1.0 && (it.maxTokens ?: 1) > 0 })
        valid(chats.all { it.effort in efforts })
        assistants.forEach {
            row(it.name, it.avatar, it.prompt, it.model, it.tag, it.enabledTools, it.mcp, it.skillsJson, it.memoryEpoch, it.imageModel, it.portrait)
            it.localTools()
            valid(it.servers().none { s -> s.loginId != null })
            it.servers(it.servers())
            it.skills(it.skills())
        }
        models.forEach { row(it.alias, it.remote) }
        chats.forEach { row(it.title, it.model, it.provider, it.summary, it.draft, it.pictures, it.media, it.pasted, it.customTitle, it.prompt, it.queue, it.memoryFailure) }
        chats.forEach { it.queued().encodeQueue() }
        valid(options.slot == 0 && options.theme in 0..2 && options.threshold in 10..100)
        val owners = ids(assistants.map { it.id })
        valid("main" in owners && assistants.all { it.limit >= 0 })
        valid(assistants.all { it.memory in listOf(null, "private", "global") } && GLOBAL_LIBRARY !in owners)
        ids(memories.map { it.id })
        valid(memories.all { (it.owner == GLOBAL_LIBRARY || it.owner in owners) && it.category in memoryCategories && it.title.isNotBlank() })
        memories.forEach { row(it.title, it.summary, it.aliases, it.detail) }
        val services = ids(providers.map { it.config.id })
        providers.forEach {
            val p = it.config
            row(p.name, p.base, p.chatPath, p.modelsPath, it.apiKey, it.headers, p.balanceField, p.balanceUnit, p.balancePath)
            valid(p.encryptedKey.isEmpty() && p.sealedHeaders == null)
            if (p.protocol.localAccount) valid(it.apiKey.isEmpty() && it.headers.isEmpty() && !p.enabled)
            providerHeaders(it.headers)
            p.checkBalance()
            p.validateProtocol()
            endpoint(p, p.chatPath)
            endpoint(p, p.modelsPath)
        }
        ids(models.map { it.id })
        valid(models.all { it.provider in services && it.window >= 0 && it.remote.isNotBlank() })
        valid(models.map { it.provider to it.remote }.toSet().size == models.size)
        // Deleted models can leave explicit selections. Preserve them so sending still
        // fails visibly instead of silently forwarding history to a different model.
        val conversations = ids(chats.map { it.id })
        valid(chats.all { it.assistant in owners && it.revision >= 0 && it.through >= 0 && it.boundary >= 0 })
        val names = linkedSetOf<String>()
        fun checkFiles(value: String) {
            if (value.isEmpty()) return
            for (name in value.split(',')) {
                valid(pictureName.matches(name))
                names.add(name)
                if (names.size > MAX_FILES) throw Problem("备份附件超过 5000 个")
            }
        }
        val chatOwners = chats.associate { it.id to it.assistant }
        fun checkAttachments(pasted: String?, media: String?) {
            if (pasted != null) valid(pasted.length in 1..TEXT_LIMIT)
            if (media == null) return
            val files = media.split(',')
            valid(files.size in 1..6)
            for (name in files) {
                valid(pictureName.matches(name.substringBeforeLast('.') + ".jpg") && '.' in name)
                name.mediaKind()
                names.add(name)
                if (names.size > MAX_FILES) throw Problem("备份附件超过 5000 个")
            }
        }
        chats.forEach { checkAttachments(it.pasted, it.media) }
        fun image(value: String?) = value?.let { valid(pictureName.matches(it)); checkFiles(it) }
        image(options.myPortrait)
        assistants.forEach { a -> image(a.portrait); image(a.wallpaper) }
        chats.forEach { checkFiles(it.pictures) }
        fun validatePage(page: BackupPage) {
            // Accounting survives individual chat deletions. Room's unique indexes
            // cover IDs and positions spanning more than one page.
            ids(page.usage.map { it.request })
            ids(page.messages.map { it.id })
            val positions = hashSetOf<Pair<String, Long>>()
            page.usage.forEach { valid(it.textSize() <= 500_000) }
            page.messages.forEach {
                if (it.textSize() > 500_000) throw Problem("单条记录过大，无法安全恢复")
                valid(it.chat in conversations && it.seq in 1 until Long.MAX_VALUE && positions.add(it.chat to it.seq))
                valid((it.role == USER || it.role == BOT) && it.status in listOf(COMPLETE, STOPPED, FAILED))
                valid(it.pendingLibrary == null || it.role == BOT && it.status == COMPLETE &&
                    (it.pendingLibrary == GLOBAL_LIBRARY || it.pendingLibrary == chatOwners[it.chat]))
                valid(it.role == USER || it.pasted == null && it.media == null)
                val steps = it.steps()
                valid(steps.size <= 12 && steps.all { step -> step.input.length <= 12000 && step.output.length <= TOOL_OUTPUT_LIMIT })
                if (it.sources != null) {
                    val refs = it.references()
                    valid(refs.size <= 30 && refs.all { ref -> ref.valid() })
                }
                checkAttachments(it.pasted, it.media)
                checkFiles(it.pictures)
            }
        }
        validatePage(BackupPage(messages, usage))
        history(::validatePage)
        return names
    }
}

private fun limited(ok: Boolean) {
    if (!ok) throw Problem("超过备份容量限制（总计 1 GiB，配置和会话等 16 MiB，单个附件 12 MiB）")
}

private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

// Enforce the limit on actual bytes even if ZIP metadata understates the size.
private fun transfer(input: InputStream, output: OutputStream, limit: Long): Long {
    var count = 0L
    val buf = ByteArray(32768)
    while (true) {
        val n = input.read(buf)
        if (n < 0) return count
        count += n
        limited(count <= limit)
        output.write(buf, 0, n)
    }
}

internal object Archive {
    fun write(file: (String) -> File, output: OutputStream,
              read: ((Snapshot, Sequence<BackupPage>) -> Unit) -> Unit) {
        val hashes = linkedMapOf<String, String>()
        var remaining = MAX_TOTAL
        ZipOutputStream(output.buffered()).use { zip ->
            fun entry(name: String, limit: Long, write: (OutputStream) -> Unit) {
                zip.putNextEntry(ZipEntry(name))
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val sink = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        size += len
                        limited(size <= limit && size <= remaining)
                        digest.update(b, off, len)
                        zip.write(b, off, len)
                    }
                }
                write(sink)
                zip.closeEntry()
                remaining -= size
                hashes[name] = digest.hex()
            }
            var pages = 0
            lateinit var names: Set<String>
            // End the Room read transaction before reading or compressing media.
            read { header, history ->
                val rows = history.iterator()
                val first = if (rows.hasNext()) rows.next() else null
                val paged = first != null && rows.hasNext()
                val data = if (first != null && !paged)
                    header.copy(messages = first.messages, usage = first.usage) else header
                entry("data.json", MAX_DATA) { json.encodeToStream(data, it) }
                names = data.validate { check ->
                    fun append(page: BackupPage) {
                        check(page)
                        limited(++pages <= MAX_PAGES)
                        entry("history/$pages.json", MAX_PAGE) { json.encodeToStream(page, it) }
                    }
                    if (paged) {
                        append(checkNotNull(first))
                        while (rows.hasNext()) append(rows.next())
                    }
                }
            }
            for (name in names) {
                val image = file(name)
                if (!image.isFile || image.length() == 0L) throw Problem("附件丢失，无法导出完整备份")
                entry("pictures/$name", MAX_IMAGE) { sink -> image.inputStream().use { it.copyTo(sink) } }
            }
            entry("manifest.json", MIB) {
                json.encodeToStream(Manifest("NyxChat", if (pages == 0) 14 else 15, hashes, pages), it)
            }
        }
    }

    fun read(input: InputStream, scratch: File,
             stagePage: (Snapshot, BackupPage) -> Unit,
             stage: (String) -> File): Snapshot {
        fun valid(ok: Boolean) {
            if (!ok) throw Problem("备份文件损坏、缺失或包含异常路径")
        }
        val temp = File.createTempFile("restore-", ".zip", scratch)
        try {
            val free = scratch.usableSpace - 8 * MIB
            temp.outputStream().use { sink ->
                try { transfer(input, sink, minOf(free, MAX_TOTAL + 4 * MIB)) }
                catch (e: Problem) {
                    if (temp.length() + 32768 >= free) throw Problem("本机可用空间不足")
                    throw e
                }
            }
            ZipFile(temp).use { zip ->
                limited(zip.size() <= MAX_FILES + MAX_PAGES + 2)
                val entries = zip.entries().asSequence().associateBy { it.name }
                valid(entries.size == zip.size())
                var remaining = MAX_TOTAL
                fun extract(name: String, max: Long, out: OutputStream, expected: String? = null) {
                    val entry = entries[name] ?: throw Problem("缺少备份文件或附件")
                    limited(entry.size in 1..minOf(max, remaining))
                    val hash = MessageDigest.getInstance("SHA-256")
                    val crc = CRC32()
                    val size = zip.getInputStream(entry).use {
                        transfer(it, CheckedOutputStream(java.security.DigestOutputStream(out, hash), crc), entry.size)
                    }
                    valid(size == entry.size && crc.value == entry.crc)
                    if (expected != null) valid(hash.hex() == expected)
                    remaining -= size
                }
                val meta = ByteArrayOutputStream()
                extract("manifest.json", MIB, meta)
                val manifest = json.decodeFromStream<Manifest>(meta.toByteArray().inputStream())
                valid(manifest.format == "NyxChat")
                if (manifest.version !in 1..15) throw Problem("暂不支持此备份版本")
                valid(if (manifest.version == 15) manifest.pages in 1..MAX_PAGES else manifest.pages == 0)
                val hashes = manifest.sha256
                valid("manifest.json" !in hashes && entries.keys == hashes.keys + "manifest.json")
                valid("data.json" in hashes)
                fun checked(name: String, limit: Long): InputStream {
                    val length = entries[name]?.size ?: throw Problem("缺少备份记录")
                    limited(length in 1..minOf(limit, remaining))
                    val data = object : ByteArrayOutputStream(length.toInt()) {
                        fun input() = ByteArrayInputStream(buf, 0, count)
                    }
                    extract(name, limit, data, hashes.getValue(name))
                    return data.input()
                }
                val snapshot = json.decodeFromStream<Snapshot>(checked("data.json", MAX_DATA))
                val parts = (1..manifest.pages).map { "history/$it.json" }
                if (parts.isNotEmpty()) valid(snapshot.messages.isEmpty() && snapshot.usage.isEmpty())
                val records = entries.getValue("data.json").size + parts.sumOf { name ->
                    val size = entries[name]?.size ?: throw Problem("缺少备份记录")
                    limited(size in 1..MAX_PAGE)
                    size
                }
                limited(records <= MAX_TOTAL)
                fun ensureSpace(bytes: Long) {
                    if (scratch.usableSpace < bytes + 8 * MIB) throw Problem("本机可用空间不足，无法恢复")
                }
                ensureSpace(3 * records)
                val names = snapshot.validate { check ->
                    for (name in parts) {
                        val page = json.decodeFromStream<BackupPage>(checked(name, MAX_PAGE))
                        valid(page.size in 1..1024)
                        check(page)
                        stagePage(snapshot, page)
                    }
                }
                valid(hashes.keys == names.map { "pictures/$it" }.toSet() + "data.json" + parts)
                val sizes = names.map { entries.getValue("pictures/$it").size }
                limited(sizes.all { it in 1..MAX_IMAGE } && sizes.sum() <= remaining)
                ensureSpace(sizes.sum() + 3L * records)
                for (name in names) {
                    val path = "pictures/$name"
                    stage(name).outputStream().use { extract(path, MAX_IMAGE, it, hashes.getValue(path)) }
                }
                return snapshot
            }
        } finally {
            temp.delete()
        }
    }
}

