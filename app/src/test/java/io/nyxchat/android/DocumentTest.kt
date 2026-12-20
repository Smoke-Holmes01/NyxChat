package io.nyxchat.android

import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentTest {
    @get:Rule val folder = TemporaryFolder()
    private fun parse(type: String, vararg entries: Pair<String, String>): String {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
        }
        return officeText(file, type)
    }

    @Test fun wordAndSlideOrder() {
        assertEquals("中文 & English", parse("docx", "word/document.xml" to
            """<w:p xmlns:w="urn:w"><w:t>中文</w:t><w:t> &amp; English</w:t></w:p>"""))
        val result = parse("pptx", "ppt/slides/slide10.xml" to "<p><t>ten</t></p>",
            "ppt/slides/slide2.xml" to "<p><t>two</t></p>")
        assertTrue(result.startsWith("two") && result.endsWith("ten"))
    }

    @Test fun epubSpineAndNonVisibleContent() {
        val result = parse("epub",
            "META-INF/container.xml" to """<container><rootfile full-path="Book/main.opf"/></container>""",
            "Book/main.opf" to """<package><item id="a" href="a.xhtml"/><item id="b" href="b.xhtml"/><itemref idref="b"/><itemref idref="a"/></package>""",
            "Book/a.xhtml" to "<html><head>hidden</head><body><p>end</p></body></html>",
            "Book/b.xhtml" to "<!DOCTYPE html><html><body>start<script>hidden</script></body></html>")
        assertTrue(result.startsWith("start") && result.endsWith("end") && "hidden" !in result)
    }

    @Test fun rejectOverlongDocuments() {
        assertThrows(Problem::class.java) {
            parse("docx", "word/document.xml" to "<p><t>${"x".repeat(100001)}</t></p>")
        }
    }

    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private fun deck(ns: String = rel, patch: (String) -> String = { it }): String {
        val refs = """<Relationships>
            <Relationship Id="a" Type="$ns/slide" Target="/ppt/slides/slide1.xml"/>
            <Relationship Id="b" Type="$ns/slide" Target="slides/slide3.xml"/>
            <Relationship Id="notes" Type="$ns/notesSlide" Target="notesSlides/notesSlide1.xml"/>
            </Relationships>"""
        return parse("pptx",
            "ppt/presentation.xml" to """<p:presentation xmlns:p="urn:p" xmlns:link="$ns">
              <p:sldIdLst><p:sldId id="258" link:id="b"/><p:sldId id="256" link:id="a"/></p:sldIdLst>
              <p:extLst><p:sldIdLst><p:sldId id="257"/></p:sldIdLst></p:extLst>
            </p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to patch(refs),
            "ppt/slides/slide1.xml" to "<p><t>末页</t></p>",
            "ppt/slides/slide2.xml" to "<p><t>已移除</t></p>",
            "ppt/slides/slide3.xml" to "<p><t>首页</t></p>")
    }

    @Test fun deckUsesManifestInsteadOfFilenamesAndSectionLists() {
        for (ns in listOf(rel, "http://purl.oclc.org/ooxml/officeDocument/relationships")) {
            assertEquals(listOf("首页", "末页"), deck(ns).lines().filter { it.isNotBlank() })
        }
    }

    @Test fun corruptManifestNeverFallsBackToFilenameOrder() {
        for (target in listOf("https://example.org/ppt/slides/slide3.xml", "//host/ppt/slides/slide3.xml",
            "slides/slide4.xml", "../../ppt/slides/slide3.xml", "slides/slide1.xml")) {
            assertThrows(Problem::class.java) { deck { it.replace("slides/slide3.xml", target) } }
        }
        for (attr in listOf("Id='a'", "Id='other'", "Id='b' TargetMode='External'")) {
            assertThrows(Problem::class.java) { deck { it.replace("Id=\"b\"", attr) } }
        }
        assertThrows(Problem::class.java) { deck { it.replace("/slide\"", "/notesSlide\"") } }
        assertThrows(Problem::class.java) {
            parse("pptx", "ppt/presentation.xml" to "<presentation/>",
                "ppt/slides/slide1.xml" to "<p><t>未引用</t></p>")
        }
    }

    @Test fun epubResolvesLocalPathsAndRejectsExternalReferences() {
        fun chapter(path: String) = parse("epub",
            "META-INF/container.xml" to "<container><rootfile full-path='Book/main.opf'/></container>",
            "Book/main.opf" to "<package><item id='a' href='$path'/><itemref idref='a'/></package>",
            "A B.xhtml" to "<html><body>第一章</body></html>")
        assertEquals("第一章", chapter("../A%20B.xhtml#first"))
        for (path in listOf("https://example.org/A%20B.xhtml", "file:///A%20B.xhtml", "../../A%20B.xhtml",
            "%2e%2e/%2e%2e/A%20B.xhtml", "http:remote", "//host/A%20B.xhtml")) {
            assertThrows(Problem::class.java) { chapter(path) }
        }
    }

    @Test fun wordOmitsDeletedAndMovedContentAndRejectsEntities() {
        val body = """<w:p xmlns:w="urn:w"><w:t>甲</w:t><w:del><w:t>删除</w:t><w:br/></w:del>
            <w:moveFrom><w:t>移动</w:t></w:moveFrom><w:tab/><w:ins><w:t>乙</w:t></w:ins></w:p>"""
        assertEquals("甲\t乙", parse("docx", "word/document.xml" to body))
        assertThrows(Problem::class.java) {
            parse("docx", "word/document.xml" to "<!DOCTYPE x [<!ENTITY bad 'abc'>]>$body")
        }
    }
}
