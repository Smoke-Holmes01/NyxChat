package io.nyxchat.android

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.io.File

@Serializable
internal data class BackupPage(val messages: List<Message>, val usage: List<Usage>) {
    val size get() = messages.size + usage.size
}

// Keep at most one page plus the DAO's small read window. Bound both the amount
// of text (before escaping) and the number of objects for short exchanges.
internal fun Store.backupPages(): Sequence<BackupPage> = sequence {
    var messages = ArrayList<Message>()
    var usage = ArrayList<Usage>()
    var chars = 0L
    suspend fun SequenceScope<BackupPage>.makeRoom(length: Long) {
        val size = messages.size + usage.size
        if (size > 0 && (size >= 1024 || chars + length > 500_000)) {
            yield(BackupPage(messages, usage))
            messages = ArrayList()
            usage = ArrayList()
            chars = 0
        }
        chars += length
    }
    var cursor = Long.MIN_VALUE
    while (true) {
        val rows = backupMessages(cursor)
        if (rows.isEmpty()) break
        for (m in rows) {
            makeRoom(m.id.length.toLong() + m.chat.length + m.role.length + m.status.length + m.textSize())
            messages.add(m)
        }
        cursor = messageRowId(rows.last().id)
    }
    cursor = Long.MIN_VALUE
    while (true) {
        val rows = backupUsage(cursor)
        if (rows.isEmpty()) break
        for (u in rows) {
            makeRoom(u.request.length.toLong() + u.textSize())
            usage.add(u)
        }
        cursor = usageRowId(rows.last().request)
    }
    if (messages.isNotEmpty() || usage.isNotEmpty()) yield(BackupPage(messages, usage))
}

internal fun Message.textSize() = listOf(body, pictures, media, pasted, source, error, thought, sources, trace, pendingLibrary)
    .sumOf { it?.length?.toLong() ?: 0L }
internal fun Usage.textSize() = listOf(chat, source, purpose, replyId).sumOf { it?.length?.toLong() ?: 0L }

// A separate private database enforces uniqueness across pages before asking
// for confirmation. No live chat is modified until the final restore transaction.
internal class BackupHistory(private val context: Context, private val scratch: File) : Closeable {
    private var file: File? = null
    private var db: NyxDatabase? = null
    var count = 0
        private set
    private var usageCount = 0

    fun stage(data: Snapshot, page: BackupPage) {
        val staging = db ?: run {
            val path = File.createTempFile("history-", ".db", scratch)
            file = path
            openNyxDatabase(context, path.absolutePath).also { temp ->
                db = temp
                temp.runInTransaction {
                    for (chat in data.chats) temp.store().put(Chat(chat.id, chat.assistant))
                }
            }
        }
        try {
            staging.runInTransaction {
                staging.store().stageMessages(page.messages)
                staging.store().stageUsage(page.usage)
            }
        } catch (_: SQLiteConstraintException) {
            throw Problem("备份中有重复的消息、序号或用量记录")
        }
        count += page.messages.size
        usageCount += page.usage.size
    }

    fun replay(write: (BackupPage) -> Unit) {
        val staging = db ?: return
        if (file?.isFile != true) throw Problem("暂存的备份记录丢失，请重新选择备份")
        var messages = 0
        var usage = 0
        for (page in staging.store().backupPages()) {
            write(page)
            messages += page.messages.size
            usage += page.usage.size
        }
        if (messages != count || usage != usageCount) throw Problem("暂存的备份记录不完整，请重新选择备份")
    }

    override fun close() {
        try { db?.close() } finally {
            db = null
            file?.let { SQLiteDatabase.deleteDatabase(it) }
            file = null
        }
    }
}
