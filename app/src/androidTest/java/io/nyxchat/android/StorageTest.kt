package io.nyxchat.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class StorageTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = openNyxDatabase(app, null)
    private val dao = db.store()
    private val root = File(app.cacheDir, uid())
    private val pictures = Pictures(app, root)
    private val storage = AttachmentStorage(db, pictures)

    @After fun close() { db.close(); root.deleteRecursively() }

    private fun hits(term: String, owner: String? = null) = runBlocking {
        dao.search(term, owner).first().map { it.id }
    }

    @Test fun liveSearchHandlesScopeLiteralEditsInterruptionRebuildAndCascade() {
        dao.put(Chat("a", "one"))
        dao.put(Chat("b", "two"))
        val row = Message("m", "a", 1, USER, "演示ABC %_* OR \"📌", pasted = "文字附件")
        val stream = Message("s", "b", 1, BOT, "文字流", status = RUNNING)
        dao.put(row)
        dao.put(stream)
        assertEquals(listOf("m"), hits("示aBc %_* OR \"📌"))
        assertEquals(listOf("m"), hits("字", "one"))
        assertEquals(listOf("s"), hits("文字", "two"))
        assertTrue(hits("示_").isEmpty())
        dao.interrupt()
        assertEquals(STOPPED, dao.message("s")!!.status)
        assertEquals(listOf("s"), hits("字流"))
        dao.put(row.copy(body = "新内容", pasted = null))
        assertTrue(hits("附件").isEmpty())
        assertEquals(listOf("m"), hits("新内"))
        // A single UTF-16 unit hashing to the same bucket as the pair must not match it.
        val colliding = (('新'.code * 40503) xor '内'.code).toChar().toString()
        assertEquals(searchQuery("新内"), searchQuery(colliding))
        assertTrue(hits(colliding).isEmpty())
        dao.removeSearchEntry("m")
        assertTrue(hits("新内").isEmpty())
        assertEquals(2L, db.rebuildSearch())
        assertEquals(listOf("m"), hits("新内"))
        dao.removeChat("a")
        dao.remove("s")
        assertTrue(hits("新内").isEmpty())
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM SearchDocument").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
    }

    @Test fun drawerReturnsShortRankedPreviewsAcrossThousandsOfMessages() {
        val count = 3000
        val anchor = "检索目标"
        val padded = "甲".repeat(3000)
        val started = android.os.SystemClock.elapsedRealtime()
        db.runInTransaction {
            dao.put(Chat("a", "one", updated = 300))
            dao.put(Chat("b", "two", updated = 400))
            repeat(count) { i ->
                dao.put(Message("msg$i", "a", i.toLong(), USER, "编号 $i",
                    pasted = padded + anchor + (if (i == 0) anchor else "") + padded))
            }
            dao.put(Message("recent", "b", 1, USER, "正文$anchor", pasted = "独立附件"))
            dao.put(Message("both", "a", count.toLong(), USER, "正文$anchor", pasted = anchor.repeat(2)))
        }
        val indexed = android.os.SystemClock.elapsedRealtime()
        val recent = runBlocking { dao.search(anchor, null).first() }
        val elapsed = android.os.SystemClock.elapsedRealtime()
        assertEquals(count + 2, recent.size)
        assertEquals("recent", recent.first().id)
        assertTrue(recent.all { anchor in it.preview && it.preview.length <= 121 })
        assertEquals("…" + "甲".repeat(16) + anchor + "甲".repeat(100), recent.first { it.id == "msg1" }.preview)
        val ranked = runBlocking { dao.search(anchor, "one", rank = true).first() }
        val ordered = android.os.SystemClock.elapsedRealtime()
        assertEquals(count + 1, ranked.size)
        assertEquals(listOf("both", "msg0", "msg2999"), ranked.take(3).map { it.id })
        assertEquals("正文$anchor", ranked.first().preview)
        assertEquals((count + 2).toLong(), db.rebuildSearch())
        val rebuilt = android.os.SystemClock.elapsedRealtime()
        assertEquals(ranked, runBlocking { dao.search(anchor, "one", rank = true).first() })
        android.util.Log.i("NyxSearchTest", "rows=${recent.size} insertMs=${indexed-started} " +
            "dateMs=${elapsed-indexed} rankMs=${ordered-elapsed} rebuildMs=${rebuilt-ordered}")
    }

    @Test fun sharedCopiesAreCleanedTogetherWithoutChangingOtherFilesOrText() {
        val names = listOf("a.jpg", "p.jpg", "b.jpg", "c.wav", "d.mp4", "unused.jpg")
        names.forEach { pictures.file(it).writeBytes(byteArrayOf(1,2,3)) }
        dao.put(Assistant("main", portrait = "a.jpg"))
        dao.put(Assistant("extra", portrait = "p.jpg", wallpaper = "bg.jpg"))
        pictures.file("bg.jpg").writeBytes(byteArrayOf(4))
        dao.put(Chat("c", "main", draft = "草稿", pictures = "a.jpg,b.jpg", media = "c.wav,d.mp4"))
        dao.put(Message("m", "c", 1, USER, pictures = "a.jpg"))
        dao.put(Message("n", "c", 2, BOT, body = "保留", media = "c.wav"))
        val files = storage.list().associateBy { it.name }
        assertEquals(FileGroup.entries.toSet(), files.values.map { it.group }.toSet())
        assertEquals(3, files.getValue("a.jpg").links.size)
        assertEquals(CleanupResult(6, 2, 0), storage.clean(listOf(files.getValue("a.jpg"), files.getValue("c.wav"))))
        assertNull(dao.assistant("main")!!.portrait)
        assertEquals("p.jpg", dao.assistant("extra")!!.portrait)
        assertEquals("b.jpg", dao.chat("c")!!.pictures)
        assertEquals("d.mp4", dao.chat("c")!!.media)
        assertEquals("草稿", dao.chat("c")!!.draft)
        assertEquals(1L, dao.chat("c")!!.revision)
        assertEquals("保留", dao.message("n")!!.body)
        assertNull(dao.message("n")!!.media)
        assertEquals(listOf("m"), hits("已清理"))
        assertEquals(setOf("bg.jpg", "p.jpg", "b.jpg", "d.mp4", "unused.jpg"), root.list()!!.toSet())
    }

    @Test fun cleanupFlagsOnlyAffectedImageNumbersInEachChat() {
        val draft = "合成".withReferences(listOf(ImageUse(2, "背景")))
        val unaffected = "保留".withReferences(listOf(ImageUse(1, "主体")))
        for (name in listOf("a.jpg", "b.jpg", "c.jpg")) pictures.file(name).writeText("photo")
        dao.put(Chat("one", "main", draft = draft, queue = listOf(draft, unaffected).encodeQueue()))
        dao.put(Message("history", "one", 1, BOT, pictures = "a.jpg,b.jpg,c.jpg"))
        dao.put(Message("question", "one", 2, USER, body = draft))
        dao.put(Chat("two", "main", draft = unaffected, pictures = "b.jpg,c.jpg"))
        dao.put(Message("first", "two", 1, USER, pictures = "a.jpg"))
        dao.put(Chat("three", "main", draft = draft, pictures = "b.jpg,c.jpg"))
        dao.put(Message("other", "three", 1, USER, pictures = "a.jpg"))
        storage.clean(storage.list().filter { it.name == "b.jpg" })
        val first = dao.chat("one")!!
        assertTrue(first.draft.needsImageReview())
        assertEquals(draft.drawingDraft(), first.draft.drawingDraft())
        assertTrue(first.queued().first().needsImageReview())
        assertEquals(unaffected, first.queued().last())
        assertEquals("a.jpg,c.jpg", dao.message("history")!!.pictures)
        assertEquals(draft, dao.message("question")!!.body)
        assertEquals(unaffected, dao.chat("two")!!.draft)
        assertTrue(dao.chat("three")!!.draft.needsImageReview())
        assertEquals("c.jpg", dao.chat("three")!!.pictures)
    }

    @Test fun personalAndBackgroundReferencesArePreservedUntilConfirmed() {
        val shared = uid() + ".jpg"
        pictures.file(shared).writeText("photo")
        dao.restoreOptions(Options(myPortrait = shared, nickname = "我"))
        dao.put(Assistant("main", wallpaper = shared, animated = true))
        assertEquals(0L, pictures.sweep(dao.attachments()))
        val rows = storage.list()
        assertEquals(2, rows.single().links.size)
        storage.clean(rows)
        val options = runBlocking { dao.options().first()!! }
        assertEquals("我", options.nickname)
        assertNull(options.myPortrait)
        assertNull(dao.assistant("main")!!.wallpaper)
        assertTrue(dao.assistant("main")!!.animated == true)
    }

    @Test fun staleSelectionCancelsTheWholeBatch() {
        pictures.file("a.jpg").writeText("file")
        pictures.file("b.jpg").writeText("other")
        val old = storage.list()
        dao.put(Chat("c", "main", pictures = "a.jpg"))
        assertTrue(runCatching { storage.clean(old) }.exceptionOrNull() is Problem)
        val updated = storage.list()
        pictures.file("b.jpg").appendText("changed")
        assertTrue(runCatching { storage.clean(updated) }.exceptionOrNull() is Problem)
        assertEquals("a.jpg", dao.chat("c")!!.pictures)
        assertEquals(2, storage.list().size)
    }
}
