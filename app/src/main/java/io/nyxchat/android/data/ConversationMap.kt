package io.nyxchat.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class MapText(val id: String, val source: String, val error: String, val body: String, val pasted: String?, val hasThought: Boolean)
internal data class MapLine(val id: String, val seq: Long, val speaker: String, val preview: String, val hasThought: Boolean)

private fun String.previewStart(): String {
    if (length <= 120) return this
    val end = offsetByCodePoints(0, codePointCount(0, minOf(length, 240)).coerceAtMost(120))
    return substring(0, end)
}

internal fun Message.mapLine(term: String) = MapText(id, source, error, body, pasted, !thought.isNullOrBlank()).line(this, term)

private fun MapText.line(row: HistoryItem, term: String): MapLine? {
    val preview = when {
        term.isEmpty() -> listOfNotNull(body.previewStart().ifEmpty { null },
            pasted?.let { "【文字附件】\n${it.previewStart()}" }).joinToString("\n\n").previewStart()
        body.contains(term, ignoreCase = true) || pasted?.contains(term, ignoreCase = true) == true ->
            hitPreview(body, pasted, term)
        else -> return null
    }
    val speaker = if (row.role == USER) "我" else source.ifBlank { "助手" }
    return MapLine(id, row.seq, speaker, preview.ifBlank {
        when {
            row.media != null -> "[音视频]"
            row.pictures.isNotBlank() -> "[图片]"
            else -> error.previewStart().ifBlank { "…" }
        }
    }, hasThought)
}

// Keep the original Unicode case-insensitive matching on body and attachment.
// Scan one batch at a time and retain only short previews, never thoughts or tool traces.
internal suspend fun NyxDatabase.earlierMap(frame: HistoryFrame, term: String): List<MapLine>? =
    withContext(Dispatchers.IO) {
        val version = frame.version ?: return@withContext emptyList()
        val rows = frame.earlier
        val result = ArrayList<MapLine>()
        val dao = store()
        for (start in rows.indices step RECENT_ROWS) {
            ensureActive()
            val end = minOf(rows.lastIndex, start + RECENT_ROWS - 1)
            val page = dao.mapText(version.chat, rows[start].seq, rows[end].seq, term.isEmpty())
            if (page.size != end - start + 1) return@withContext null
            for ((index, text) in page.withIndex()) {
                val row = rows[start + index]
                if (row.id != text.id) return@withContext null
                text.line(row, term)?.let(result::add)
            }
        }
        if (dao.historyVersion(version.chat)?.epoch == version.epoch) result else null
    }
