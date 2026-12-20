package io.nyxchat.android

import android.content.Context
import androidx.room.*
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*

internal fun openNyxDatabase(context: Context, name: String?): NyxDatabase {
    val builder = if (name == null) Room.inMemoryDatabaseBuilder(context, NyxDatabase::class.java)
        else Room.databaseBuilder(context, NyxDatabase::class.java, name)
    return builder.addCallback(HistoryUpdates).build()
}

// This is a local invalidation marker, never part of the conversation or ZIP.
// A fresh epoch also distinguishes a restored chat with identical IDs and revisions.
@Entity(foreignKeys = [ForeignKey(entity = Chat::class, parentColumns = ["id"],
    childColumns = ["chat"], onDelete = ForeignKey.CASCADE)])
data class HistoryVersion(@PrimaryKey val chat: String, val epoch: String, val edits: Long)

class SeedHistoryVersions : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        db.execSQL("""INSERT INTO HistoryVersion(chat,epoch,edits)
            SELECT chat,hex(randomblob(16)),0 FROM Message GROUP BY chat""")
    }
}

// Account for bulk updates, cascades and restore as well as Store.put. The (chat,seq)
// index lets the update trigger recognize the tail without scanning older bodies.
private object HistoryUpdates : RoomDatabase.Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nyx_history_insert AFTER INSERT ON Message BEGIN
            UPDATE HistoryVersion SET epoch=hex(randomblob(16)), edits=0 WHERE chat=NEW.chat;
            INSERT INTO HistoryVersion(chat,epoch,edits)
                SELECT NEW.chat,hex(randomblob(16)),0
                WHERE NOT EXISTS (SELECT 1 FROM HistoryVersion WHERE chat=NEW.chat);
        END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nyx_history_delete AFTER DELETE ON Message BEGIN
            UPDATE HistoryVersion SET epoch=hex(randomblob(16)), edits=0 WHERE chat=OLD.chat;
        END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nyx_history_update AFTER UPDATE ON Message BEGIN
            UPDATE HistoryVersion SET edits=edits+1,
                epoch=CASE WHEN OLD.chat=NEW.chat AND OLD.seq=NEW.seq AND OLD.id=NEW.id
                    AND NOT EXISTS (SELECT 1 FROM Message WHERE chat=NEW.chat AND seq>NEW.seq)
                    THEN epoch ELSE hex(randomblob(16)) END
                WHERE chat=OLD.chat OR chat=NEW.chat;
            INSERT INTO HistoryVersion(chat,epoch,edits)
                SELECT NEW.chat,hex(randomblob(16)),0
                WHERE OLD.chat<>NEW.chat AND NOT EXISTS (SELECT 1 FROM HistoryVersion WHERE chat=NEW.chat);
        END""")
    }
}

internal fun NyxDatabase.watchFrame(chat: String): Flow<HistoryFrame> = flow {
    val dao = store()
    var current: HistoryFrame? = null
    invalidationTracker.createFlow("Message").collect {
        // Read both the marker and the data in the same snapshot. Room may combine
        // many writes into one signal, including a rewind followed by a new reply.
        val next = withTransaction {
            val version = dao.historyVersion(chat)
            val old = current
            if (version != null && version == old?.version) return@withTransaction null
            if (version != null && old != null && version.epoch == old.version?.epoch && old.recent.isNotEmpty()) {
                val tail = dao.lastMessage(chat)
                if (tail != null && tail.id == old.recent.last().id && tail.seq == old.recent.last().seq)
                    return@withTransaction old.copy(version = version, recent = ArrayList(old.recent).apply { set(lastIndex, tail) })
            }
            val recent = dao.recentMessages(chat, RECENT_ROWS).asReversed()
            val earlier = if (recent.size == RECENT_ROWS) dao.earlierRows(chat, recent.first().seq) else emptyList()
            HistoryFrame(version, earlier, recent)
        }
        if (next != null) {
            current = next
            emit(next)
        }
    }
}.flowOn(Dispatchers.IO).conflate()
