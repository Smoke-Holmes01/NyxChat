package io.nyxchat.android

import kotlinx.serialization.json.*

const val DRAW = "nyx_draw"

data class NumberedImage(val number: Int, val file: String, val message: String, val seq: Long, val generated: Boolean)

fun List<HistoryItem>.numberImages(): List<NumberedImage> = buildList {
    for (item in this@numberImages) for (file in item.pictures.images()) {
        add(NumberedImage(size + 1, file, item.id, item.seq, item.role == BOT))
    }
}

fun List<NumberedImage>.drawingSpec(question: Message) = ToolSpec(DRAW,
    """只在用户明确要求生成或修改图片时使用。每次生成一张。prompt 为完整绘图要求。
       |新图片的 references 和 purposes 都传空数组。改图必须按用户指定顺序列出图号及一一对应的用途，最多 6 张。
       |只用本次列表中的图片。指代或顺序不明确时先用文字询问用户图号和用途，不调用工具。用户拒绝或失败后不要重试。
       |可用图片：${joinToString { "图${it.number}" + when {
            it.message == question.id -> "(本轮上传)"
            it.generated -> "(此前生成)"
            else -> "(此前上传)"
        } }.ifEmpty { "无" }}""".trimMargin(),
    buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("prompt") { put("type", "string") }
            for ((key, kind) in mapOf("references" to "integer", "purposes" to "string")) {
                putJsonObject(key) {
                    put("type", "array")
                    putJsonObject("items") { put("type", kind) }
                }
            }
        }
        putJsonArray("required") { add("prompt"); add("references"); add("purposes") }
    })

data class Drawing(val prompt: String, val refs: List<Pair<NumberedImage, String>>, val destination: String) {
    fun instructions() = buildString {
        append(prompt)
        for ((index, pair) in refs.withIndex()) append("\n输入图片${index+1}（图${pair.first.number}）：${pair.second}")
    }
}

const val CLARIFY_DRAW = "请确认要修改哪张图片。请用图号说明每张参考图的用途和顺序，例如「图 2 作主体，图 1 作背景」。"

private const val drawingHeader = "改图参考（按顺序）\n"
// Keep the marker the same length as the original header, even in a full queue.
private const val reviewHeader = "改图参考（待核对）\n"
private const val oldReviewHeader = "改图参考（图片已变化，请重新核对）\n"
internal fun String.needsImageReview() = startsWith(reviewHeader) || startsWith(oldReviewHeader)

internal fun String.changedImages(firstChangedNumber: Int): String {
    if (!startsWith(drawingHeader) || drawingDraft().second.none { it.number >= firstChangedNumber }) return this
    return reviewHeader + removePrefix(drawingHeader)
}

internal fun Chat.reviewQueuedImages(firstChanged: Int): String? =
    queued().map { it.changedImages(firstChanged) }.encodeQueue()

// Run in the same transaction as the deletion. Preserve the user's original
// question for history/search and mark only references whose numbers changed.
internal fun Store.reviewImageReferences(chat: Chat, history: List<Message>, firstChanged: Int): Chat {
    for (message in history) {
        if (message.role == USER && message.imageReview != true && message.body.changedImages(firstChanged) != message.body)
            saveMessage(message.copy(imageReview = true))
    }
    return chat.copy(draft = chat.draft.changedImages(firstChanged), queue = chat.reviewQueuedImages(firstChanged))
}

internal data class ImageUse(val number: Int, val purpose: String = "")

internal fun String.drawingDraft(): Pair<String, List<ImageUse>> {
    val spec = when {
        startsWith(drawingHeader) -> removePrefix(drawingHeader)
        startsWith(reviewHeader) -> removePrefix(reviewHeader)
        startsWith(oldReviewHeader) -> removePrefix(oldReviewHeader)
        else -> return this to emptyList()
    }
    val row = Regex("""图 ([1-9][0-9]*)：(.{1,300})""")
    val lines = spec.substringBefore("\n\n").lines()
    if (lines.size !in 1..6) return this to emptyList()
    val uses = lines.map {
        val hit = row.matchEntire(it) ?: return this to emptyList()
        ImageUse(hit.groupValues[1].toIntOrNull() ?: return this to emptyList(), hit.groupValues[2])
    }
    return spec.substringAfter("\n\n", "") to uses
}

internal fun String.withReferences(uses: List<ImageUse>): String {
    if (uses.size > 6 || uses.distinctBy { it.number }.size != uses.size ||
        uses.any { it.number <= 0 || it.purpose.isBlank() || it.purpose.length > 300 || '\n' in it.purpose || '\r' in it.purpose })
        throw Problem("请为每张参考图填写用途")
    if (uses.isEmpty()) return this
    val next = drawingHeader + uses.joinToString("\n") { "图 ${it.number}：${it.purpose.trim()}" } + "\n\n" + this
    if (next.length > TEXT_LIMIT) throw Problem("草稿过长，请缩短后再添加参考图")
    return next
}

private val imageMention = Regex("""(?:第\s*([0-9]+)\s*张(?:图|照片)?|(?:图片?\s*+(?:#\s*+)?|#)([0-9]+)(?![0-9a-zA-Z])(?:\s*、\s*[0-9]+)*+)""")
private val digits = Regex("[0-9]+")

private fun String.requestedIds(): List<Int> {
    val normalized = if (none { it in '０'..'９' }) this else buildString {
        for (c in this@requestedIds) append(if (c in '０'..'９') '0' + (c - '０') else c)
    }
    return imageMention.findAll(normalized).flatMap { digits.findAll(it.value) }
        .map { it.value.toIntOrNull() ?: throw Problem(CLARIFY_DRAW) }.distinct().toList()
}

fun JsonObject.drawing(catalog: List<NumberedImage>, question: Message, destination: String): Drawing {
    val prompt = (get("prompt") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    if (prompt.isNullOrBlank() || prompt.length > 12000) throw Problem("绘图提示词为空或过长")
    val numbers = array("references") ?: throw Problem(CLARIFY_DRAW)
    val purposes = array("purposes") ?: throw Problem(CLARIFY_DRAW)
    if (numbers.size != purposes.size || numbers.size > 6) throw Problem(CLARIFY_DRAW)
    val refs = numbers.mapIndexed { i, n ->
        val id = (n as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        val image = catalog.firstOrNull { it.number == id } ?: throw Problem(CLARIFY_DRAW)
        val use = (purposes[i] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (use.isNullOrBlank() || use.length > 300) throw Problem(CLARIFY_DRAW)
        image to use
    }
    val ids = refs.map { it.first.number }
    if (question.body.needsImageReview()) throw Problem(CLARIFY_DRAW)
    val (body, specified) = question.body.drawingDraft()
    val explicit = body.requestedIds()
    if (specified.isNotEmpty() && ids != specified.map { it.number }) throw Problem(CLARIFY_DRAW)
    if (ids.distinct().size != ids.size || explicit.isNotEmpty() && ids != explicit) throw Problem(CLARIFY_DRAW)
    if (ids.isEmpty() && Regex("""改图|改一下|修改.{0,6}图|这张|那张|参考图|重绘|edit (this|the) image""", RegexOption.IGNORE_CASE).containsMatchIn(question.body))
        throw Problem(CLARIFY_DRAW)
    if (explicit.isEmpty() && specified.isEmpty() && catalog.size > 1 && refs.isNotEmpty()) {
        val current = catalog.filter { it.message == question.id }
        if (current.size != 1 || current.single().number != ids.singleOrNull()) throw Problem(CLARIFY_DRAW)
    }
    // For selections made in the composer, retain the user's exact purposes.
    val approved = if (specified.isEmpty()) refs else refs.mapIndexed { i, pair ->
        pair.first to specified[i].purpose.trim().ifBlank { throw Problem(CLARIFY_DRAW) }
    }
    return Drawing(prompt, approved, destination)
}

