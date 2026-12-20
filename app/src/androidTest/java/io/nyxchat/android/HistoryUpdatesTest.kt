package io.nyxchat.android

import android.os.SystemClock.elapsedRealtime
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class HistoryUpdatesTest {
    private fun fixture(test: suspend CoroutineScope.(NyxDatabase, Store) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "history-" + uid()
        val db = openNyxDatabase(context, name)
        try {
            val dao = db.store()
            dao.put(Chat("a", "owner"))
            dao.put(Chat("b", "other"))
            runBlocking { withTimeout(60000) { test(db, dao) } }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun openAndSendWithLargeAttachments() = fixture { db, dao ->
        val chat = dao.chat("a")!!
        val owner = Assistant("owner", limit = 6)
        val large = "长文附件与思考".repeat(900)
        db.runInTransaction {
            for (i in 1L..1200L) {
                val user = i % 2L == 1L
                dao.put(Message("row$i", chat.id, i * 3, if (user) USER else BOT, "第${i}条",
                    pasted = if (user) large else null, thought = if (user) null else large))
            }
        }
        val start = elapsedRealtime()
        val frame = db.watchFrame(chat.id).first()
        val opened = frame.recent
        val shown = elapsedRealtime()
        val question = Message("next", chat.id, 3601, USER, "继续")
        val history = dao.contextHistory(chat, owner, question)
        val lines = chat.context(owner, history, question)
        val sent = elapsedRealtime()
        val chars = opened.sumOf { it.pasted.orEmpty().length + it.thought.orEmpty().length }
        Log.i("NyxOpen", "openRows=${opened.size} openChars=$chars openMs=${shown-start} sendRows=${history.size} contextMs=${sent-shown}")
        assertEquals("row1200", opened.last().id)
        assertEquals(1200, frame.items.size)
        assertEquals(1168, frame.earlier.size)
        assertEquals(201600, chars)
        assertEquals("row600", db.loadEarlier(frame, 599..603)!![599]!!.id)
        assertEquals(7, lines.size)
        assertTrue(lines.first().text.contains("第1195条"))
        assertEquals("继续", lines.last().text)
        assertTrue(opened.size <= 32)
        assertEquals(6, history.size)
    }

    @Test fun exportReadsOnlySelectedRowsInBoundedBatchesAndStopsOnChanges() = fixture { db, dao ->
        val chat = dao.chat("a")!!
        val tail = Message("tail", chat.id, 4000, BOT, status = RUNNING)
        val large = "长文附件与思考".repeat(900)
        db.runInTransaction {
            for (i in 1..1200) dao.put(Message("r$i", chat.id, i * 3L, BOT, "正文$i",
                pasted = large, thought = "私密思考", trace = "调用记录", pendingLibrary = "owner"))
            dao.put(tail)
        }
        val frame = db.watchFrame(chat.id).first()
        val ids = (1..1200 step 35).map { "r$it" }
        val selected = ids.reversed().toMutableSet()
        val plan = ExportSelection(chat, frame, selected)
        selected.clear()
        dao.put(tail.copy(body = "继续生成"))
        var pages = 0
        val result = plan.rows(dao, false) { pages++ }.map {
            assertNull(it.thought)
            assertNull(it.trace)
            assertNull(it.pendingLibrary)
            assertEquals(large, it.pasted)
            it.id
        }
        plan.checkVersion(dao)
        assertEquals(ids, result)
        assertEquals(3, pages)
        val iterator = plan.rows(dao, true) {}.iterator()
        repeat(16) { assertEquals("私密思考", iterator.next().thought) }
        dao.put(dao.message("r561")!!.copy(body = "已改动"))
        assertThrows(Problem::class.java) { assertNotNull(iterator.next()) }
        assertThrows(Problem::class.java) { plan.checkVersion(dao) }
    }

    @Test fun pagedHistoryKeepsImageNumbersAndRejectsPagesAfterReplacement() = fixture { db, dao ->
        val chat = dao.chat("a")!!
        val owner = Assistant("owner")
        val rows = (1L..100L).map { i ->
            Message("id$i", chat.id, 2 * i, if (i % 2 == 0L) BOT else USER, "问题$i",
                pictures = when (i) { 1L -> "a.jpg,b.jpg"; 30L -> "c.jpg"; 100L -> "d.jpg"; else -> "" },
                tokens = if (i == 4L) 400 else null, imageReview = i == 3L,
                media = if (i == 5L) "recording.mp3" else null)
        }
        db.runInTransaction { rows.forEach { dao.put(it) } }
        val view = db.watchFrame(chat.id).first()
        assertEquals(rows.map { it.id }, view.items.map { it.id })
        assertEquals(rows.numberImages(), view.items.numberImages())
        assertEquals(rows.numberImages(), dao.imageIndex(chat.id).numberImages())
        assertEquals("recording.mp3", view.items[4].media)
        assertTrue(view.items[2].imageReview == true)
        assertEquals(400L, view.items[3].tokens)
        assertTrue(dao.hasUserPictures(chat.id))
        val slice = checkNotNull(db.loadEarlier(view, 24..31))
        assertEquals(rows.subList(12, 44), slice.messages)
        assertNull(slice[11])
        assertNull(slice[44])
        assertEquals(rows[67], db.loadEarlier(view, 67..69)!![67])
        dao.put(rows.last().copy(body = "新回答"))
        assertEquals(rows[29], db.loadEarlier(view, 29..29)!![29])
        dao.saveMessage(rows[29].copy(body = "历史已改"))
        assertNull(db.loadEarlier(view, 29..29))
        val changed = db.watchFrame(chat.id).first()
        assertEquals("历史已改", db.loadEarlier(changed, 29..29)!![29]!!.body)
        db.runInTransaction {
            dao.removeChat(chat.id)
            dao.put(chat)
            rows.forEach { dao.put(it.copy(body = "恢复后")) }
        }
        assertNull(db.loadEarlier(changed, 0..2))
        val restored = db.watchFrame(chat.id).first()
        assertEquals("恢复后", db.loadEarlier(restored, 0..2)!![0]!!.body)
        assertEquals(rows.size, chat.sentHistory(owner, restored.items).size)
    }

    @Test fun mapUsesShortPreviewsButMatchesDeepUnicodeTextAcrossPages() = fixture { db, dao ->
        val marker = "Ärger📎"
        val large = "📌".repeat(1000) + marker + "尾"
        val source = (1L..130L).map { i ->
            Message("id$i", "a", i * 3, USER, if (i == 66L) large else "正文$i",
                pasted = if (i == 32L || i == 130L) large else null, thought = marker, trace = marker)
        }
        db.runInTransaction {
            source.forEach { dao.put(it) }
            dao.put(Message("other", "b", 30, USER, marker))
        }
        val frame = db.watchFrame("a").first()
        val preview = db.earlierMap(frame, "")!!
        assertEquals(98, preview.size)
        assertEquals("📌".repeat(120), preview[65].preview)
        assertTrue(preview.none { marker in it.preview })
        val term = "ärGER📎"
        val hits = db.earlierMap(frame, term)!! + frame.recent.mapNotNull { it.mapLine(term) }
        assertEquals(listOf("id32", "id66", "id130"), hits.map { it.id })
        assertTrue(hits.all { it.preview == "…" + "📌".repeat(16) + marker + "尾" })
        dao.put(source.first().copy(body = marker))
        assertNull(db.earlierMap(frame, term))
        assertEquals("id1", db.earlierMap(db.watchFrame("a").first(), term)!!.first().id)
    }

    @Test fun limitedContextMatchesFullHistoryWithGapsInterruptionsAndBoundaries() = fixture { db, dao ->
        val rows = (1L..90L).map { i ->
            val status = when (i % 6) {
                1L -> FAILED
                2L -> RUNNING
                3L, 4L -> STOPPED
                else -> COMPLETE
            }
            Message("q$i", "a", i * 3, if (i % 2 == 0L) USER else BOT,
                if (i % 6 == 3L) "" else "正文$i", status = status,
                thought = "思考$i", pasted = "附件$i", sentAt = i * 5)
        }
        db.runInTransaction {
            rows.forEach { dao.put(it) }
            dao.put(Message("other", "b", 210, USER, "隔离内容"))
        }
        val entries = db.watchFrame("a").first().items
        for (boundary in listOf(0L, 150L, 267L)) for (through in listOf(0L, 180L)) {
            val chat = Chat("a", "owner", boundary = boundary, through = through, summary = "摘要")
            val question = Message("next", "a", 268, USER, "继续")
            assertEquals(chat.summaryCandidates(rows).map { it.id }, chat.summaryCandidates(entries).map { it.id })
            for (limit in listOf(0, 1, 8, 120)) {
                val owner = Assistant("owner", limit = limit)
                val previous = dao.contextHistory(chat, owner, question)
                assertEquals(chat.sentHistory(owner, rows, question), previous)
                assertEquals(chat.context(owner, rows, question, replay = true),
                    chat.context(owner, previous, question, replay = true))
            }
        }
    }

    @Test fun previousEditsRewindAndSameIdRestoreNeverReuseStaleRows() = fixture { db, dao ->
        val question = Message("q", "a", 1, USER, "第一问", pictures = "first.jpg")
        val answer = Message("r", "a", 2, BOT, "回答", pendingLibrary = "owner")
        val next = Message("n", "a", 3, BOT, "生成", status = RUNNING)
        val events = Channel<List<Message>>(Channel.UNLIMITED)
        val collector = launch { db.watchFrame("a").collect { events.send(it.recent) } }
        suspend fun checkRows(vararg expected: Message) {
            val visible = events.receive()
            assertEquals(expected.toList(), visible)
            assertEquals(dao.history("a"), visible)
        }
        try {
            checkRows()
            db.runInTransaction {
                dao.put(question)
                dao.put(answer)
                dao.put(next)
            }
            checkRows(question, answer, next)
            val reviewed = question.copy(imageReview = true, pictures = "")
            val done = next.copy(status = COMPLETE, body = "完成", thought = "思考", tokens = 40)
            db.runInTransaction {
                dao.saveMessage(reviewed)
                dao.dismissPending("a", "owner")
                dao.put(done)
            }
            checkRows(reviewed, answer.copy(pendingLibrary = null), done)
            db.runInTransaction {
                dao.truncate("a", 2)
                dao.put(answer)
                dao.put(next)
            }
            checkRows(reviewed, answer, next)
            dao.remove(answer.id)
            checkRows(reviewed, next)
            val epoch = dao.historyVersion("a")!!.epoch
            val restored = question.copy(body = "恢复的旧记录")
            db.runInTransaction {
                dao.removeChat("a")
                assertNull(dao.historyVersion("a"))
                dao.put(Chat("a", "owner"))
                dao.put(restored)
                dao.put(next)
            }
            assertNotEquals(epoch, dao.historyVersion("a")!!.epoch)
            checkRows(restored, next)
            dao.saveMessage(next.copy(chat = "b"))
            checkRows(restored)
            assertEquals(next.copy(chat = "b"), dao.lastMessage("b"))
            dao.removeChat("a")
            checkRows()
        } finally { collector.cancelAndJoin() }
    }

    @Test fun streamingLongHistoryReusesEarlierMessages() = fixture { db, dao ->
        val count = 1200
        val large = "正文与附件".repeat(180)
        val reply = Message("tail", "a", count + 1L, BOT, status = RUNNING)
        db.runInTransaction {
            repeat(count) { i ->
                dao.put(Message("row$i", "a", i + 1L, if (i % 2 == 0) USER else BOT, "第 ${i+1} 条",
                    pasted = if (i % 2 == 0) large else null, thought = if (i % 2 == 0) null else large))
            }
            dao.put(reply)
        }
        val events = Channel<List<HistoryItem>>(Channel.UNLIMITED)
        val start = elapsedRealtime()
        val collector = launch { db.watchFrame("a").collect { events.send(it.items) } }
        try {
            val first = events.receive()
            assertEquals(count + 1, first.size)
            val opened = elapsedRealtime()
            var recreated = 0
            var unrelated = 0
            val ticks = 12
            repeat(ticks) { i ->
                dao.put(Message("other", "b", 1, BOT, "后台$i", status = RUNNING))
                val body = "回复$i"
                dao.put(reply.copy(body = body))
                while (true) {
                    val rows = events.receive()
                    assertEquals(count + 1, rows.size)
                    assertTrue(rows.all { it.chat == "a" })
                    recreated += (0 until count).count { rows[it] !== first[it] }
                    if ((rows.last() as Message).body == body) break
                    unrelated++
                }
            }
            Log.i("NyxHistory", "rows=$count ticks=$ticks openMs=${opened-start} updatesMs=${elapsedRealtime()-opened} recreated=$recreated extra=$unrelated")
            assertEquals("", (first.last() as Message).body)
            assertEquals(0, recreated)
            assertEquals(0, unrelated)
        } finally { collector.cancelAndJoin() }
    }
}
