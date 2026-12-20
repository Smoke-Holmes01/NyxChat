package io.nyxchat.android

import androidx.room.withTransaction

// Older rows in the scrolling list carry only the fields needed outside their bubble.
// Keep this type distinct from Message so that no placeholder can be sent or exported.
interface HistoryItem {
    val id: String
    val chat: String
    val seq: Long
    val role: String
    val pictures: String
    val status: String
    val tokens: Long?
    val sentAt: Long?
    val media: String?
    val imageReview: Boolean?
    fun hasStoppedText(): Boolean
}

internal const val HISTORY_COLUMNS = """id,chat,seq,role,pictures,status,tokens,sentAt,media,imageReview,
    CASE WHEN status='stopped' THEN body!='' ELSE 0 END AS partialBody"""

data class HistoryEntry(
    override val id: String,
    override val chat: String,
    override val seq: Long,
    override val role: String,
    override val pictures: String,
    override val status: String,
    override val tokens: Long?,
    override val sentAt: Long?,
    override val media: String?,
    override val imageReview: Boolean?,
    val partialBody: Boolean,
) : HistoryItem {
    override fun hasStoppedText() = partialBody
}

internal const val RECENT_ROWS = 32
internal data class HistoryFrame(
    val version: HistoryVersion?,
    val earlier: List<HistoryEntry>,
    val recent: List<Message>,
) {
    val items: List<HistoryItem> = if (earlier.isEmpty()) recent else earlier + recent
}

// Full messages in one contiguous range of the older list. Positions need not be
// consecutive sequence numbers after deleting individual replies.
internal data class HistorySlice(val start: Int, val messages: List<Message>) {
    operator fun get(index: Int) = messages.getOrNull(index - start)
    fun covers(range: IntRange) = range.isEmpty() ||
        (range.first >= start && range.last < start + messages.size)
}

internal suspend fun NyxDatabase.loadEarlier(frame: HistoryFrame, visible: IntRange): HistorySlice? {
    val version = frame.version ?: return null
    val rows = frame.earlier
    val low = (visible.first - 12).coerceAtLeast(0)
    val high = (visible.last + 12).coerceAtMost(rows.lastIndex)
    if (low > high || visible.isEmpty()) return null
    return withTransaction {
        val dao = store()
        // Only an in-place update of the final message can leave the epoch unchanged.
        if (dao.historyVersion(version.chat)?.epoch != version.epoch) return@withTransaction null
        val messages = dao.messageRange(version.chat, rows[low].seq, rows[high].seq)
        if (messages.size != high - low + 1 || messages.indices.any { messages[it].id != rows[low + it].id })
            return@withTransaction null
        HistorySlice(low, messages)
    }
}

internal fun Store.contextHistory(chat: Chat, owner: Assistant, question: Message): List<Message> {
    require(question.chat == chat.id && question.role == USER)
    // Apply the limit after filtering. A retry can drop the summary and move the
    // lower bound backwards. The current question is supplied separately.
    return contextRows(chat.id, maxOf(chat.boundary, chat.through), question.seq,
        if (owner.limit > 0) owner.limit else -1).asReversed()
}
