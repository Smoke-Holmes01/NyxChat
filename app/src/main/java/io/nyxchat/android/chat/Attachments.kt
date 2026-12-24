package io.nyxchat.android

import java.io.File

const val DEFAULT_PASTE_LIMIT = 2000
const val TEXT_LIMIT = 150000
const val MEDIA_LIMIT = 12L * 1024 * 1024

data class PastedDraft(val text: String, val attachment: String)

// A bulk insert from paste or the IME is delivered as one change. Preserve the
// surrounding text even if the user replaced a selection in the middle.
fun splitPaste(old: String, value: String, limit: Int, existing: String?, selection: IntRange? = null): PastedDraft? {
    if (limit <= 0 || value.length < limit) return null
    val exact = selection?.takeIf {
        it.first >= 0 && it.last < old.length && value.length >= old.length - (it.last + 1 - it.first) &&
            value.startsWith(old.take(it.first)) && value.endsWith(old.substring(it.last + 1))
    }
    val start = exact?.first ?: old.commonPrefixWith(value).length
    val end = if (exact != null) old.length - exact.last - 1
        else old.substring(start).commonSuffixWith(value.substring(start)).length
    if (value.length - start - end < limit) return null
    val added = value.substring(start, value.length - end)
    val attachment = if (existing.isNullOrEmpty()) added else existing + "\n\n" + added
    if (attachment.length > TEXT_LIMIT) throw Problem("文字附件最多 15 万字符，请分批粘贴")
    return PastedDraft(value.removeRange(start, value.length - end), attachment)
}

fun Chat.hasAttachments() = pasted != null || media != null || pictures.isNotEmpty()
fun Message.shortTitle() = body.trim().take(42).ifBlank {
    when {
        pasted != null -> "文字附件"
        media != null -> "音视频提问"
        else -> "图片提问"
    }
}
fun Message.fullText() = if (pasted == null) body else listOf(body, "【文字附件】\n$pasted")
    .filter { it.isNotEmpty() }.joinToString("\n\n")

enum class MediaKind(val ext: String, val mime: String) {
    MP3("mp3", "audio/mp3"),
    WAV("wav", "audio/wav"),
    M4A("m4a", "audio/m4a"),
    AAC("aac", "audio/aac"),
    OGG("ogg", "audio/ogg"),
    FLAC("flac", "audio/flac"),
    MP4("mp4", "video/mp4"),
    WEBM("webm", "video/webm"),
    MOV("mov", "video/quicktime");

    val video get() = mime.startsWith("video/")
    val label get() = (if (video) "视频" else "音频") + " · " + name

    fun matches(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        fun has(offset: Int, text: String) = String(bytes, offset, text.length, Charsets.ISO_8859_1) == text
        return when (this) {
            WAV -> has(0, "RIFF") && has(8, "WAVE")
            MP3 -> has(0, "ID3") || bytes[0].toInt() == -1 && bytes[1].toInt() and 0xe6 == 0xe2
            MP4, MOV, M4A -> has(4, "ftyp")
            WEBM -> has(0, "\u001a\u0045\u00df\u00a3")
            FLAC -> has(0, "fLaC")
            OGG -> has(0, "OggS")
            AAC -> bytes[0].toInt() == -1 && bytes[1].toInt() and 0xf6 == 0xf0
        }
    }

    companion object {
        fun parse(mime: String?, name: String): MediaKind {
            val type = when (mime?.lowercase()) {
                "audio/mpeg" -> MP3
                "audio/x-wav" -> WAV
                "audio/mp4", "audio/x-m4a" -> M4A
                "audio/x-flac" -> FLAC
                null, "", "application/octet-stream" -> entries.find { it.ext == name.substringAfterLast('.').lowercase() }
                else -> entries.find { it.mime == mime.lowercase() }
            }
            return type ?: throw Problem("请选择 MP3、WAV、M4A、AAC、OGG、FLAC、MP4、WebM 或 MOV")
        }
    }
}

fun String.mediaKind() = MediaKind.entries.find { it.ext == substringAfterLast('.') }
    ?: throw Problem("无法识别音视频格式")

fun File.checkMedia() {
    if (!isFile || length() !in 12..MEDIA_LIMIT) throw Problem("音视频缺失或超过 12 MiB")
    val header = ByteArray(12)
    java.io.DataInputStream(inputStream()).use { it.readFully(header) }
    if (!name.mediaKind().matches(header)) throw Problem("文件内容与音视频格式不符")
}

fun Protocol.accepts(kind: MediaKind) = geminiFormat ||
    this == Protocol.CHAT && (kind == MediaKind.MP3 || kind == MediaKind.WAV)

internal fun String.inferredAudio(): Boolean = lowercase().substringAfterLast('/').let {
    it.startsWith("gemini-") || it.startsWith("gpt-audio") || it.startsWith("gpt-4o-audio")
}
internal fun String.inferredVideo(): Boolean = substringAfterLast('/').startsWith("gemini-", ignoreCase = true)

fun Model.canHear() = audio ?: autoAudioValue()
fun Model.canWatch() = video ?: autoVideoValue()

private fun Target.mediaProblem(kind: MediaKind): String? = when {
    !provider.protocol.accepts(kind) -> "此协议不支持 ${kind.name} 输入，请更换模型或移除附件"
    kind.video && !model.canWatch() -> "请在模型设置中确认视频输入能力，或切换模型"
    !kind.video && !model.canHear() -> "请在模型设置中确认音频输入能力，或切换模型"
    else -> null
}

// Image eligibility applies to the entire conversation. Audio and video depend
// on which attachments will actually accompany the next question.
internal class ChatInputs(private val chat: Chat, owner: Assistant, history: List<HistoryItem>, private val inherit: Boolean) {
    private val hasImages = chat.pictures.isNotEmpty() || history.any { it.pictures.isNotEmpty() }
    private val draft = chat.media.orEmpty().images()
    private val previous = chat.sentHistory(owner, history).filter { it.role == USER }.flatMap { it.media.orEmpty().images() }

    fun problem(target: Target): String? {
        if (!target.provider.enabled) return "服务商已停用"
        if (target.model.isDrawing()) return "绘图模型无法用于对话"
        if (hasImages) target.model.imageInputProblem()?.let { return it }
        val media = if (chat.startsNewContext(target, inherit)) draft else draft + previous
        for (name in media) {
            val kind = try { name.mediaKind() } catch (e: Problem) { return e.detail }
            target.mediaProblem(kind)?.let { return it }
        }
        return null
    }
}

fun Target.checkMedia(lines: List<Line>, file: (String) -> File) {
    var size = 0L
    for (name in lines.flatMap { it.media }) {
        val kind = name.mediaKind()
        mediaProblem(kind)?.let { throw Problem(it) }
        val local = file(name)
        local.checkMedia()
        size += local.length()
        if (size > MEDIA_LIMIT) throw Problem("上下文中的音视频合计超过 12 MiB，请减少历史条数或新建对话")
    }
}
