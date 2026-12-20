package io.nyxchat.android

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.ext.SdkExtensions
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DocumentImportTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private fun pdf(count: Int, empty: Boolean = false, check: (File) -> Unit) {
        val dir = File(app.cacheDir, "work-share").apply { mkdirs() }
        val file = File.createTempFile("book-", ".pdf", dir)
        try {
            val doc = PdfDocument()
            try {
                val pen = Paint().apply { textSize = 22f }
                for (i in 1..count) {
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(420, 600, i).create())
                    if (!empty) page.canvas.drawText("Chapter $i", 20f, 60f, pen)
                    doc.finishPage(page)
                }
                file.outputStream().use { doc.writeTo(it) }
            } finally { doc.close() }
            check(file)
        } finally { file.delete() }
    }
    private fun read(file: File) = readDocument(app, FileProvider.getUriForFile(app, app.packageName + ".capture", file))
    private fun available() = Build.VERSION.SDK_INT >= 35 ||
        (Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

    @Test fun unsupportedRendererReportsRequirementAndDiscardsTemporaryFile() {
        assumeTrue(!available())
        fun copies() = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("document-") }.toSet()
        val before = copies()
        pdf(1) { file ->
            val error = assertThrows(Problem::class.java) { read(file) }
            assertTrue(error.detail, "不支持 PDF 文字提取" in error.detail && "S 扩展 13" in error.detail)
        }
        assertEquals(before, copies())
    }

    @Test fun readsTextPdfInPageOrderWithBothRenderers() {
        assumeTrue(available())
        pdf(2) { file ->
            val result = read(file)
            assertTrue(result.startsWith("【文件：${file.name}】\n"))
            assertTrue(result.endsWith("\n【文件结束】"))
            assertEquals("Chapter 1\nChapter 2", result.substringAfter('\n').substringBeforeLast('\n').replace("\r", ""))
            if (Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13) {
                assertEquals("Chapter 1\nChapter 2", extensionPdfText(file).trim().replace("\r", ""))
            }
        }
    }

    @Test fun blankAndOversizePdfsLeaveNoTemporaryCopy() {
        assumeTrue(available())
        fun copies() = app.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("document-") }.toSet()
        val before = copies()
        pdf(1, empty = true) { file ->
            assertTrue("没有提取到文字" in assertThrows(Problem::class.java) { read(file) }.detail)
        }
        pdf(301) { file ->
            assertTrue("300 页" in assertThrows(Problem::class.java) { read(file) }.detail)
        }
        assertEquals(before, copies())
    }
}
