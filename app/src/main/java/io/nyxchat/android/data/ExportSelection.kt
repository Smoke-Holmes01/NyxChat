package io.nyxchat.android

private fun changed(): Nothing = throw Problem("对话已变化，请重新选择要导出的消息")

// The document picker can remain open for minutes. Never retain a frame, message
// bodies or the user's mutable selection while waiting for a destination.
internal class ExportSelection(chat: Chat, frame: HistoryFrame, selected: Set<String>) {
    private val version = frame.version?.takeIf { it.chat == chat.id } ?: changed()
    private val owner = chat.assistant
    private data class Row(val seq: Long, val id: String)
    private val ordered = buildList {
        for (item in frame.items) {
            if (item.id !in selected) continue
            if (item.chat != chat.id || item.status == RUNNING) changed()
            add(Row(item.seq, item.id))
        }
        if (isEmpty() || size != selected.size) changed()
    }
    private val includesTail = frame.items.last().id in selected
    val size get() = ordered.size

    fun checkVersion(dao: Store) {
        val current = dao.historyVersion(version.chat) ?: changed()
        // Only edits to the last row preserve the epoch.
        if (current.epoch != version.epoch || (includesTail && current.edits != version.edits) ||
            dao.chatOwner(version.chat) != owner) changed()
    }

    fun rows(dao: Store, thoughts: Boolean, checkActive: () -> Unit): Iterable<Message> = sequence {
        for (start in ordered.indices step 16) {
            checkActive()
            checkVersion(dao)
            val batch = ordered.subList(start, minOf(start + 16, ordered.size))
            val rows = dao.exportRows(version.chat, batch.map { it.seq }, thoughts)
            if (rows.size != batch.size || rows.indices.any { rows[it].id != batch[it].id || rows[it].status == RUNNING })
                changed()
            yieldAll(rows)
        }
    }.asIterable()
}
