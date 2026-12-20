package io.nyxchat.android

import android.content.Context
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.PdfRenderer
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresExtension
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.*
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

private const val MAX_CHARS = 100_000
private fun checkLength(n: Int) {
    if (n > MAX_CHARS) throw Problem("文档文字超过 10 万字符，请拆分后导入")
}

private fun InputStream.copyLimited(out: OutputStream, limit: Long): Long {
    val buffer = ByteArray(16384)
    var count = 0L
    while (true) {
        val n = read(buffer)
        if (n < 0) return count
        count += n
        if (count > limit) throw Problem("文件过大，请拆分后导入")
        out.write(buffer, 0, n)
    }
}

internal fun readDocument(context: Context, uri: Uri): String {
    if (uri.scheme != "content") throw Problem("请从系统文件选择器选择文档")
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: throw Problem("无法获取文件名")
    val ext = name.substringAfterLast('.').lowercase()
    val file = File.createTempFile("document-", ".tmp", context.cacheDir)
    try {
        val input = resolver.openInputStream(uri) ?: throw Problem("文件无法读取")
        input.use { file.outputStream().use { out -> it.copyLimited(out, 32L * 1024 * 1024) } }
        val text = when (ext) {
            "pdf" -> when {
                Build.VERSION.SDK_INT >= 35 -> pdfText(file)
                Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 ->
                    extensionPdfText(file)
                else -> throw Problem("此设备不支持 PDF 文字提取，需要 Android 15 或 Android 12–14 的 S 扩展 13 以上")
            }
            "epub", "docx", "pptx" -> officeText(file, ext)
            "txt", "md", "csv", "json", "log", "xml", "kt", "py", "js" -> {
                if (file.length() > 400000) throw Problem("文本过长，请拆分后导入")
                file.readBytes().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
            }
            else -> throw Problem("支持 UTF-8 文本、DOCX、PPTX、EPUB 和文字 PDF")
        }.trim()
        checkLength(text.length)
        if (text.isBlank()) throw Problem("没有提取到文字，扫描件需要先识别文字")
        return "【文件：$name】\n$text\n【文件结束】"
    } finally { file.delete() }
}

private inline fun extractPages(count: Int, readPage: (Int) -> List<String>): String = buildString {
    if (count > 300) throw Problem("PDF 超过 300 页，请拆分后导入")
    repeat(count) { index ->
        for (text in readPage(index)) {
            checkLength(length + text.length + 1)
            appendLine(text)
        }
    }
}

@RequiresApi(35)
private fun pdfText(file: File): String =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { pdf ->
            extractPages(pdf.pageCount) { index ->
                pdf.openPage(index).use { page -> page.textContents.map { it.text } }
            }
        }
    }

@RequiresExtension(extension = Build.VERSION_CODES.S, version = 13)
internal fun extensionPdfText(file: File): String =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRendererPreV(fd).use { pdf ->
            extractPages(pdf.pageCount) { index ->
                pdf.openPage(index).use { page -> page.textContents.map { it.text } }
            }
        }
    }

internal fun officeText(file: File, type: String): String = ZipFile(file).use { zip ->
    var budget = 24L * 1024 * 1024
    if (zip.size() > MAX_PARTS) throw Problem("文档条目过多")
    val names = zip.entries().asSequence().map { it.name }.toList()
    fun parse(path: String, handler: DefaultHandler) {
        val entry = zip.getEntry(path) ?: throw Problem("文档缺少必要内容")
        val bytes = ByteArrayOutputStream()
        budget -= zip.getInputStream(entry).use { it.copyLimited(bytes, minOf(budget, 8L * 1024 * 1024)) }
        val xml = bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            .removePrefix("\uFEFF").replace(Regex("<!DOCTYPE\\s+html\\s*>", RegexOption.IGNORE_CASE), "")
        if (xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) throw Problem("文档包含不支持的外部定义")
        val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
        try {
            parser.parse(InputSource(StringReader(xml)), handler)
        } catch (e: org.xml.sax.SAXException) {
            throw (e.cause as? Problem ?: e)
        }
    }
    val files = when (type) {
        "docx" -> listOf("word/document.xml")
        "pptx" -> slideOrder(names, ::parse)
        "epub" -> chapterOrder(::parse)
        else -> throw Problem("不支持的文档类型")
    }
    val text = StringBuilder()
    for (path in files) {
        parse(path, object : DefaultHandler() {
            var reading = false
            var skip = 0
            fun hidden(local: String) = local == "script" || local == "style" ||
                (type == "docx" && (local == "del" || local == "moveFrom"))
            override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
                if (hidden(local)) skip++
                if (skip > 0) return
                if (local == (if (type == "epub") "body" else "t")) reading = true
                if (local == "br") text.appendLine()
                if (local == "tab") text.append('\t')
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (reading && skip == 0) {
                    text.append(ch, start, length)
                    checkLength(text.length)
                }
            }
            override fun endElement(uri: String, local: String, q: String) {
                if (skip > 0) {
                    if (hidden(local)) skip--
                    return
                }
                if (local == (if (type == "epub") "body" else "t")) reading = false
                if (local in listOf("p", "tr", "li", "h1", "h2", "h3", "div")) text.appendLine()
            }
        })
        text.appendLine()
        checkLength(text.length)
    }
    text.toString().trim()
}
