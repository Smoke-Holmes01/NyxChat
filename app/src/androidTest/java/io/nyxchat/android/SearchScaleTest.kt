package io.nyxchat.android

import android.os.SystemClock.elapsedRealtime
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt in with -e searchScale disk. All rows live in a new, disposable database. */
class SearchScaleTest {
    @Test fun diskRebuildAndReopenPreserveRankOwnerAndRunningRows() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("searchScale") == "disk")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "index-test-" + uid()
        fun open() = openNyxDatabase(app, name)
        val marker = "跨页检索📌"
        val count = 30000
        fun Store.results(owner: String?) = runBlocking { search(marker, owner, rank = true).first() }
        try {
            val db = open()
            val expected = try {
                val dao = db.store()
                val start = elapsedRealtime()
                db.runInTransaction {
                    repeat(100) { dao.put(Chat("c$it", if (it % 2 == 0) "a" else "b", updated = it.toLong())) }
                    repeat(count) { i ->
                        val note = if (i % 101 == 0) marker.repeat(if (i == 0) 3 else 1) else "未标记"
                        dao.put(Message("m$i", "c${i % 100}", i + 1L, if (i % 2 == 0) USER else BOT,
                            "第 $i 行 · 对话记录 " + "中英混合 text #$i  ".repeat(5),
                            pasted = "文字附件第 $i 页 · $note"))
                    }
                    dao.put(Message("pending", "c0", count + 1L, BOT, marker.repeat(2), status = RUNNING))
                }
                val inserted = elapsedRealtime()
                val ranked = dao.results(null)
                val searched = elapsedRealtime()
                val matches = (0 until count step 101).map { "m$it" }.toSet()
                assertEquals(matches + "pending", ranked.map { it.id }.toSet())
                assertEquals(matches.size + 1, ranked.size)
                assertEquals(listOf("m0", "pending"), ranked.take(2).map { it.id })
                assertTrue(ranked.all { marker in it.preview })
                val scoped = dao.results("b")
                assertEquals((0 until count step 101).filter { it % 2 != 0 }.map { "m$it" }.toSet(),
                    scoped.map { it.id }.toSet())
                dao.removeSearchEntry("m0")
                assertFalse(dao.results(null).any { it.id == "m0" })
                val rebuildStart = elapsedRealtime()
                assertEquals(count.toLong(), db.rebuildSearch())
                val rebuilt = elapsedRealtime()
                assertEquals(ranked, dao.results(null))
                assertEquals(scoped, dao.results("b"))
                Log.i("NyxDiskIndex", "rows=$count hits=${ranked.size} insertMs=${inserted-start} " +
                    "rankMs=${searched-inserted} rebuildMs=${rebuilt-rebuildStart}")
                ranked
            } finally { db.close() }
            val reopened = open()
            try {
                val dao = reopened.store()
                assertEquals(expected, dao.results(null))
                dao.interrupt()
                assertEquals(STOPPED, dao.message("pending")!!.status)
                assertEquals(expected, dao.results(null))
                dao.removeChat("c0")
                assertEquals(expected.filterNot { it.chat == "c0" }, dao.results(null))
            } finally { reopened.close() }
        } finally { app.deleteDatabase(name) }
    }
}
