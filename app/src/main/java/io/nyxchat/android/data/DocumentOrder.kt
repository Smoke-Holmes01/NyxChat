package io.nyxchat.android

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.net.URI
import java.net.URISyntaxException

internal const val MAX_PARTS = 8000
private const val PRESENTATION = "ppt/presentation.xml"
private const val RELS = "ppt/_rels/presentation.xml.rels"
private val slideName = Regex("ppt/slides/slide[0-9]+\\.xml")
private val relNamespaces = setOf(
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships",
    "http://purl.oclc.org/ooxml/officeDocument/relationships"
)

private fun invalidOrder(): Nothing = throw Problem("文档目录不完整或引用无效，无法按原顺序读取")

// Resolve only within the same ZIP. A remote URI must never alias a local part.
private fun localPart(base: String, target: String): String {
    val uri = try { URI(target) } catch (_: URISyntaxException) { invalidOrder() }
    val path = uri.path ?: invalidOrder()
    if (uri.isAbsolute || uri.rawAuthority != null || uri.query != null ||
        path.isBlank() || path.startsWith("//") || '\\' in path || '\u0000' in path) invalidOrder()
    val parts = mutableListOf<String>()
    if (!path.startsWith('/')) parts += base.split('/').dropLast(1)
    for (part in path.split('/')) when (part) {
        "", "." -> Unit
        ".." -> if (parts.isEmpty()) invalidOrder() else parts.removeAt(parts.lastIndex)
        else -> parts += part
    }
    return parts.joinToString("/").ifBlank { invalidOrder() }
}

internal fun slideOrder(names: List<String>, parse: (String, DefaultHandler) -> Unit): List<String> {
    if (PRESENTATION !in names && RELS !in names) {
        // Minimal slide-only archives without either manifest.
        return names.filter(slideName::matches)
            .sortedBy { it.substringAfterLast("slide").substringBefore('.').toIntOrNull() ?: invalidOrder() }
    }
    val ids = linkedSetOf<String>()
    parse(PRESENTATION, object : DefaultHandler() {
        var depth = 0
        var inList = false
        override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
            depth++
            if (depth == 2) inList = local == "sldIdLst"
            if (depth != 3 || !inList || local != "sldId") return
            val id = relNamespaces.firstNotNullOfOrNull { attrs.getValue(it, "id") }
            if (id.isNullOrBlank() || !ids.add(id) || ids.size > MAX_PARTS) invalidOrder()
        }
        override fun endElement(uri: String, local: String, q: String) { depth-- }
    })
    if (ids.isEmpty()) invalidOrder()
    val targets = mutableMapOf<String, String>()
    parse(RELS, object : DefaultHandler() {
        override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
            if (local != "Relationship") return
            val id = attrs.getValue("Id") ?: return
            if (id !in ids) return
            if (id in targets || (attrs.getValue("TargetMode") ?: "Internal") != "Internal" ||
                relNamespaces.none { attrs.getValue("Type") == "$it/slide" }) invalidOrder()
            val path = localPart(PRESENTATION, attrs.getValue("Target") ?: invalidOrder())
            if (!path.startsWith("ppt/slides/") || !path.endsWith(".xml")) invalidOrder()
            targets[id] = path
        }
    })
    return ids.map { targets[it] ?: invalidOrder() }.also {
        if (it.distinct().size != it.size) invalidOrder()
    }
}

internal fun chapterOrder(parse: (String, DefaultHandler) -> Unit): List<String> {
    var book = ""
    parse("META-INF/container.xml", object : DefaultHandler() {
        override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
            if (local == "rootfile" && book.isEmpty()) book = localPart("", attrs.getValue("full-path") ?: invalidOrder())
        }
    })
    if (book.isBlank()) invalidOrder()
    val paths = mutableMapOf<String, String>()
    val order = mutableListOf<String>()
    parse(book, object : DefaultHandler() {
        override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
            when (local) {
                "item" -> {
                    val id = attrs.getValue("id") ?: invalidOrder()
                    if (id.isBlank() || id in paths || paths.size >= MAX_PARTS) invalidOrder()
                    paths[id] = attrs.getValue("href") ?: invalidOrder()
                }
                "itemref" -> {
                    if (order.size >= MAX_PARTS) invalidOrder()
                    order.add(attrs.getValue("idref") ?: invalidOrder())
                }
            }
        }
    })
    if (order.isEmpty()) invalidOrder()
    val resolved = mutableMapOf<String, String>()
    return order.map { id -> resolved.getOrPut(id) { localPart(book, paths[id] ?: invalidOrder()) } }
}
