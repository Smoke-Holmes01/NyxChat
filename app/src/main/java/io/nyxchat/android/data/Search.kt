package io.nyxchat.android

import androidx.room.*
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase

// Keep an integer key independent of the message table's implicit rowid (which VACUUM can change).
@Entity(indices = [Index(value = ["message"], unique = true)],
    foreignKeys = [ForeignKey(entity = Message::class, parentColumns = ["id"],
        childColumns = ["message"], onDelete = ForeignKey.CASCADE)])
data class SearchDocument(
    val message: String,
    val terms: String,
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "rowid") val key: Long = 0,
)

@Fts4(contentEntity = SearchDocument::class)
@Entity
data class MessageFts(val terms: String)

// SQLite's built-in tokenizers do not split a run of Chinese text. Index individual
// UTF-16 units and adjacent pairs, then verify candidates using the literal query.
// Bound the vocabulary and query length. Hash collisions only add candidates.
private const val digits = "0123456789abcdef"
private fun tokens(first: String, second: String?, query: Boolean): String {
    val seen = java.util.BitSet()
    val out = StringBuilder()
    var count = 0
    fun add(code: Int) {
        val bucket = code and 65535
        if (seen[bucket]) return
        seen.set(bucket)
        if (count++ > 0) out.append(' ')
        out.append('g').append(digits[bucket ushr 12]).append(digits[bucket ushr 8 and 15])
            .append(digits[bucket ushr 4 and 15]).append(digits[bucket and 15])
    }
    fun scan(value: String) {
        var previous = -1
        for (char in value) {
            val code = if (char in 'A'..'Z') char.code + 32 else char.code
            if (!query || value.length == 1) add(code)
            if (previous >= 0) add((previous * 40503) xor code)
            if (query && count >= 12) return
            previous = code
        }
    }
    scan(first)
    if (second != null) scan(second)
    return out.toString()
}

fun searchTerms(body: String, pasted: String?) = tokens(body, pasted, false)
fun searchQuery(term: String) = tokens(term, null, true)

class BuildSearchIndex : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        populateIndex(db)
    }
}

private fun populateIndex(db: SupportSQLiteDatabase): Long {
    // Migration can run before Room has installed its external-content triggers.
    var count = 0L
    db.compileStatement("INSERT INTO SearchDocument(message, terms) VALUES(?,?)").use { statement ->
        db.query("SELECT id,body,pasted FROM Message WHERE status!='running'").use { cursor ->
            while (cursor.moveToNext()) {
                statement.bindString(1, cursor.getString(0))
                statement.bindString(2, searchTerms(cursor.getString(1), cursor.getString(2)))
                statement.executeInsert()
                count++
            }
        }
    }
    db.execSQL("INSERT INTO MessageFts(MessageFts) VALUES('rebuild')")
    return count
}

fun NyxDatabase.rebuildSearch(): Long = runInTransaction(java.util.concurrent.Callable {
    val db = openHelper.writableDatabase
    db.execSQL("DELETE FROM SearchDocument")
    populateIndex(db)
})

data class SearchHit(val id: String, val chat: String, val preview: String)

fun Message.hitPreview(term: String): String = hitPreview(body, pasted, term)

internal fun hitPreview(body: String, pasted: String?, term: String): String {
    val source = if (body.contains(term, ignoreCase = true)) body else pasted ?: body
    val position = source.indexOf(term, ignoreCase = true).coerceAtLeast(0)
    val start = source.offsetByCodePoints(position, -source.codePointCount(0, position).coerceAtMost(16))
    val end = source.offsetByCodePoints(start, source.codePointCount(start, source.length).coerceAtMost(120))
    return (if (start > 0) "…" else "") + source.substring(start, end).replace('\n', ' ')
}
