package io.nyxchat.android

import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.*

class ArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val snapshot = Snapshot(
        Options(global = "deleted"), emptyList(), emptyList(), listOf(Assistant("main")),
        listOf(Chat("c", "main", draft = "草稿")), listOf(Message(chat = "c", seq = 1, role = USER, body = "原文")),
        listOf(Usage("u", "deleted", "test", "chat", null))
    )

    private fun pack(): ByteArray = ByteArrayOutputStream().also { out ->
        Archive.write({ error("unexpected image") }, out) { it(snapshot, emptySequence()) }
    }.toByteArray()

    private fun change(bytes: ByteArray = pack(), rewrite: (String, String) -> Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipInputStream(bytes.inputStream()).use { input ->
            ZipOutputStream(out).use { zip ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val (name, text) = rewrite(entry.name, input.readBytes().decodeToString())
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray, dir: File = folder.root): Snapshot =
        Archive.read(bytes.inputStream(), dir, { _, _ -> error("unexpected page") }) { error("unexpected image") }

    private fun rejected(block: () -> Unit): String {
        try { block() } catch (e: Problem) {
            assertTrue(folder.root.list()!!.isEmpty())
            return e.detail
        }
        error("expected failure")
    }

    @Test fun roundTripIncludesMissingSelectionAndHistoricalAccounting() {
        assertEquals(snapshot, read(pack()))
        assertTrue(folder.root.list()!!.isEmpty())
    }

    @Test fun nativeProtocolsRoundTripWithCacheAndLegacyDefaults() {
        val p = Provider(name = "Claude").switchTo(Protocol.CLAUDE).copy(cacheTtl = "5m")
        val portable = snapshot.copy(providers = listOf(PortableProvider(p, "dummy")))
        val out = ByteArrayOutputStream()
        Archive.write({ error("unexpected image") }, out) { it(portable, emptySequence()) }
        assertEquals(portable, read(out.toByteArray()))
        assertEquals(Protocol.CHAT, kotlinx.serialization.json.Json.decodeFromString<Provider>("{}").protocol)
        for (version in listOf(2, 10, 11, 12, 13)) assertEquals(snapshot,
            read(change { name, text -> name to text.replace("\"version\":14", "\"version\":$version") }))
    }

    @Test fun digestDetectsChangedBodyEvenWithNewZipCrc() {
        rejected { read(change { name, text -> name to text.replace("原文", "篡改") }) }
    }

    @Test fun smallArchivesRemainReadableByLegacyClients() {
        val header = snapshot.copy(messages = emptyList(), usage = emptyList())
        val out = ByteArrayOutputStream()
        Archive.write({ error("unexpected attachment") }, out) {
            it(header, sequenceOf(BackupPage(snapshot.messages, snapshot.usage)))
        }
        val bytes = out.toByteArray()
        assertEquals(snapshot, read(bytes))
        change(bytes) { name, text ->
            if (name == "manifest.json") {
                assertTrue("\"version\":14" in text)
                assertFalse("\"pages\"" in text)
            }
            assertFalse(name.startsWith("history/"))
            name to text
        }
    }

    @Test fun pagedArchiveChecksPageCountSequenceDigestAndVersion() {
        val header = snapshot.copy(messages = emptyList(), usage = emptyList())
        val pages = listOf(BackupPage(snapshot.messages, emptyList()), BackupPage(emptyList(), snapshot.usage))
        val out = ByteArrayOutputStream()
        Archive.write({ error("unexpected attachment") }, out) { it(header, pages.asSequence()) }
        val bytes = out.toByteArray()
        fun unpack(source: ByteArray, sink: MutableList<BackupPage>) =
            Archive.read(source.inputStream(), folder.root, { base, page ->
                assertEquals(header, base)
                sink.add(page)
            }) { error("unexpected attachment") }
        val restored = mutableListOf<BackupPage>()
        assertEquals(header, unpack(bytes, restored))
        assertEquals(pages, restored)
        val broken = listOf(
            change(bytes) { name, text -> name to text.replace("原文", "篡改") },
            change(bytes) { name, text -> name to text.replace("\"pages\":2", "\"pages\":3") },
            change(bytes) { name, text -> name to text.replace("\"pages\":2", "\"pages\":1") },
            change(bytes) { name, text -> name to text.replace("\"version\":15", "\"version\":14") },
            change(bytes) { name, text -> name.replace("history/2", "history/3") to text.replace("history/2", "history/3") },
        )
        for (bad in broken) rejected { unpack(bad, mutableListOf()) }
    }

    @Test fun invalidVersionAndPathAreRejected() {
        val error = rejected { read(change { name, text -> name to text.replace("\"version\":14", "\"version\":100") }) }
        assertTrue(error.contains("版本"))
        rejected { read(change { name, text -> "../$name" to text }) }
    }

    @Test fun insufficientSpaceDuringCopyAndBeforeExtraction() {
        for (available in listOf(0L, 8L * 1024 * 1024 + 2048)) {
            val dir = object : File(folder.root.path) {
                override fun getUsableSpace() = available
            }
            assertTrue(rejected { read(pack(), dir) }.contains("空间"))
        }
    }

    @Test fun rejectDuplicateOrOrphanRecordsAndInvalidPictures() {
        val row = snapshot.messages.single()
        rejected { snapshot.copy(messages = listOf(row, row.copy(id = "other"))).validate() }
        rejected { snapshot.copy(messages = listOf(row.copy(chat = "unknown"))).validate() }
        rejected { snapshot.copy(messages = listOf(row.copy(pictures = "../x.jpg"))).validate() }
        rejected { snapshot.copy(messages = listOf(row.copy(status = RUNNING))).validate() }
        rejected { snapshot.copy(models = listOf(Model(provider = "unknown", remote = "m"))).validate() }
    }
}
