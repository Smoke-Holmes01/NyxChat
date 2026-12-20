package io.nyxchat.android

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*

class WorkFilesTest {
    @Test fun terminalOutputMarksTheTailAndKeepsUnicodeIntact() {
        val end = "x".repeat(6995) + "完成🌙"
        assertEquals(end, ("\u001b[32m" + end + "\u001b[0m").terminalToolLog())
        val log = ("older🌙" + end).terminalToolLog()
        assertTrue(log.startsWith("【仅显示最近的终端日志】\n"))
        assertEquals(end, log.substringAfter('\n'))
        assertEquals(log, log.toolOutput())
        assertEquals("一\n二", "\ude00一\r\n二\ud83d".transcript())
        assertTrue(("\u0000".repeat(32000) + "ok").terminalToolLog().endsWith("\nok"))
    }

    @get:Rule val tmp = TemporaryFolder()
    private fun fs(path: String = "") = WorkFiles(PrivateFiles(File(tmp.root, "books")), tmp.root, path)
    private fun reject(block: () -> Unit) {
        try { block(); fail("operation must fail") } catch (_: Problem) { }
    }
    private fun args(vararg fields: Pair<String, String>) = buildJsonObject { fields.forEach { put(it.first, it.second) } }

    @Test fun noTraversalNoRootDeleteNoSiblingFolderOrOverwrite() {
        val all = fs()
        all.mkdir("research")
        all.save("private.txt", "private")
        val limited = fs("research")
        limited.save("notes.md", "draft")
        for (path in listOf("..", "../private.txt", "/private.txt", "a//b", "a/../b", "./b", "a\\b", "a/", "content://p", "a\u0000b")) {
            reject { limited.save(path, "new") }
            reject { limited.read(path) }
            reject { limited.move("notes.md", path) }
        }
        reject { limited.delete(".") }
        reject { all.delete("research") }
        reject { limited.read("private.txt") }
        reject { limited.save("notes.md", "overwrite") }
        assertEquals("private", all.read("private.txt"))
        assertEquals("draft", all.read("research/notes.md"))
    }

    @Test fun binaryRoundTripAndStaleTextProtection() {
        val files = fs()
        val binary = byteArrayOf(0, 1, 2, 3, -1)
        files.import("test.bin", binary.inputStream())
        val bytes = ByteArrayOutputStream()
        files.export("test.bin", bytes)
        assertArrayEquals(binary, bytes.toByteArray())
        reject { files.read("test.bin") }
        reject { files.save("too-large", "字".repeat(180000)) }
        files.save("doc", "v1")
        files.save("doc", "v2", "v1")
        reject { files.save("doc", "v3", "v1") }
        assertEquals("v2", files.read("doc"))
        assertEquals(2, files.list("").size)
        assertFalse(tmp.root.listFiles()!!.any { it.name.endsWith(".part") })
    }

    @Test fun everyToolAndUniqueEditAndPagination() {
        val files = fs()
        fun invoke(tool: FileTool, vararg fields: Pair<String,String>) = files.perform(tool, args(*fields))
        invoke(FileTool.MKDIR, "path" to "文稿")
        val source = "path" to "文稿/a.md"
        val doc = "开头" + "段".repeat(8000)
        invoke(FileTool.WRITE, source, "content" to doc)
        reject { invoke(FileTool.EDIT, source, "before" to "段", "after" to "字") }
        invoke(FileTool.EDIT, source, "before" to "开头", "after" to "第一章")
        assertTrue("第一章" in invoke(FileTool.READ, source))
        assertTrue("offset=7400" in invoke(FileTool.READ, source))
        val end = files.perform(FileTool.READ, buildJsonObject { put("path", source.second); put("offset", 7400) })
        assertTrue(end.endsWith("段".repeat(603)))
        invoke(FileTool.MOVE, source, "destination" to "新稿")
        assertTrue("新稿" in invoke(FileTool.LIST, "path" to "."))
        invoke(FileTool.DELETE, "path" to "新稿")
        assertEquals(listOf("文稿"), files.list("").map { it.name })
    }

    @Test fun onlyEmptyPrivateDirectoriesCanBeRemoved() {
        val all = fs()
        all.mkdir("folder")
        reject { all.removePrivateFolder("") }
        all.save("folder/test", "保留")
        reject { all.removePrivateFolder("folder") }
        reject { fs("folder").removePrivateFolder("") }
        all.delete("folder/test")
        all.removePrivateFolder("folder")
        all.removePrivateFolder("")
        assertFalse(File(tmp.root, "books").exists())
    }

    @Test fun terminalCommandsAlwaysRequireApproval() {
        val area = WorkArea(title = "测试", tree = "content://tree")
        val grant = FileTool.entries.fold(AreaGrant("a",area.id)) { g,t -> g.change(t, true, true) }
        for (tool in FileTool.entries) {
            assertTrue(grant.allows(tool))
            assertEquals(tool.mutates || tool == FileTool.RUN, grant.needsApproval(tool, area))
            assertEquals(tool == FileTool.RUN, grant.needsApproval(tool, area.copy(confirmWrites = false)))
            if (tool == FileTool.RUN) assertTrue(grant.copy(automatic = tool.bit).needsApproval(tool, area))
            assertTrue(grant.change(tool, false).change(tool, true).needsApproval(tool, area))
        }
    }
}
