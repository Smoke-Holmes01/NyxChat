package io.nyxchat.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import org.junit.Assert.*
import org.junit.Test

class MarkdownRichTest {
    @Test fun headingsListsQuotesAndDividersParseCleanly() {
        val sample = """
            # 一级标题
            ### 三级标题 ###

            - 第一项
              - 嵌套子项
            - [ ] 待办任务
            - [x] 已完成任务
            1. 编号一

            > 引用第一行
            > 引用第二行

            ---
        """.trimIndent()

        val nodes = parseMarkdownNodes(sample)
        assertEquals(MdNode.Heading(1, "一级标题"), nodes[0])
        assertEquals(MdNode.Heading(3, "三级标题"), nodes[1])

        val list = nodes[2] as MdNode.ListGroup
        assertEquals(5, list.items.size)
        assertEquals(0, list.items[0].indent)
        assertEquals("•", list.items[0].marker)
        assertEquals(1, list.items[1].indent)
        assertEquals(false, list.items[2].checked)
        assertEquals("待办任务", list.items[2].text)
        assertEquals(true, list.items[3].checked)
        assertEquals("已完成任务", list.items[3].text)
        assertEquals("1.", list.items[4].marker)

        val quote = nodes[3] as MdNode.Blockquote
        assertEquals("引用第一行\n引用第二行", quote.text)
        assertSame(MdNode.Divider, nodes[4])
    }

    @Test fun gfmTableParsesAlignmentsEscapedPipesAndExportsCsv() {
        val md = """
            | 模块 | 对齐 | 说明 |
            | :--- | :---: | ---: |
            | `a | b` | 居中,含逗号 | 转义 \| 竖线 |
            | **加粗** | "引号" | [官网](https://awesomekk.top) |
        """.trimIndent()

        val table = parseMarkdownNodes(md).single() as MdNode.Table
        assertEquals(listOf("模块", "对齐", "说明"), table.headers)
        assertEquals(listOf(TextAlign.Start, TextAlign.Center, TextAlign.End), table.alignments)
        assertEquals(2, table.rows.size)
        assertEquals("`a | b`", table.rows[0][0])
        assertEquals("转义 | 竖线", table.rows[0][2])

        val csv = buildTableCsv(table.headers, table.rows)
        val lines = csv.trimEnd().lines()
        assertEquals("模块,对齐,说明", lines[0])
        assertEquals("a | b,\"居中,含逗号\",转义 | 竖线", lines[1])
        assertEquals("加粗,\"\"\"引号\"\"\",官网", lines[2])
    }

    @Test fun detailsColorSwatchesAndCitationsBehaveAccurately() {
        val detailsMd = """
            <details open>
            <summary>查看诊断日志</summary>
            日志第一行
            日志第二行
            </details>
        """.trimIndent()

        val detail = parseMarkdownNodes(detailsMd).single() as MdNode.Details
        assertTrue(detail.open)
        assertEquals("查看诊断日志", detail.summary)
        assertEquals("日志第一行\n日志第二行", detail.content)
        assertEquals(listOf(detailsMd), detailsMd.paragraphs())

        assertEquals(Color(red = 0xFF, green = 0x00, blue = 0xAA, alpha = 0xFF), parseColorCode("#f0a"))
        assertEquals(Color(red = 0x33, green = 0x66, blue = 0x99, alpha = 0x80), parseColorCode("#33669980"))
        assertEquals(Color(red = 12, green = 34, blue = 56, alpha = 255), parseColorCode("rgb(12, 34, 56)"))
        assertEquals(Color(red = 255, green = 0, blue = 128, alpha = 128), parseColorCode("rgba(255, 0, 128, 0.5)"))
        assertNull(parseColorCode("rgb(300, 0, 0)"))
        assertNull(parseColorCode("#12345"))

        val withSwatch = rich("主色 `#7C5CFF` 与 #22AA88。", 0, Color.Blue) {}
        assertTrue("■ #7C5CFF" in withSwatch.text)
        assertTrue("■ #22AA88" in withSwatch.text)

        val cited = rich("参考 [2] 与 [1]，排除 `[1]` 和 [5]", 2, Color.Blue) {}
        val links = cited.getLinkAnnotations(0, cited.length)
        assertEquals(listOf("[2]", "[1]"), links.map { cited.text.substring(it.start, it.end) })
    }

    @Test fun numberedDisplayStylesGutterWithoutAlteringRawCode() {
        val raw = "val count = 10\nreturn count\n"
        val block = Block(code = true, language = "kotlin", body = raw)
        val displayed = block.display(numbers = true)
        assertEquals("1  val count = 10\n2  return count", displayed)
        val highlighted = highlight(displayed, numberedGutterWidth = 1)
        assertEquals(displayed, highlighted.text)
        val gutterSpan = highlighted.spanStyles.first { it.start == 0 && it.end == 3 }
        assertEquals(Color(0xFF6F6887), gutterSpan.item.color)
    }
}
