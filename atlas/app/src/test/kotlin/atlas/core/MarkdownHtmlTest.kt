package atlas.core

import atlas.ui.renderInline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownHtmlTest {

    @Test
    fun `识别空 HTML 锚点行且不误伤可见链接`() {
        assertTrue(MarkdownHtml.isEmptyAnchorLine("""<a id="q7"></a>"""))
        assertTrue(MarkdownHtml.isEmptyAnchorLine("""  <a name="sec-1"></a>  """))
        assertTrue(MarkdownHtml.isEmptyAnchorLine("""<a id='q7' name='q7'>   </a>"""))
        assertTrue(MarkdownHtml.isEmptyAnchorLine("""<a id="q7" />"""))
        assertTrue(MarkdownHtml.isEmptyAnchorLine("""<A ID="Q7"></A>"""))

        assertFalse(MarkdownHtml.isEmptyAnchorLine("""<a href="https://example.com">官网</a>"""))
        assertFalse(MarkdownHtml.isEmptyAnchorLine("""<a id="q7">可见文字</a>"""))
        assertFalse(MarkdownHtml.isEmptyAnchorLine("""`<a id="q7"></a>`"""))
    }

    @Test
    fun `hiddenLineMask 隐藏锚点与单多行注释并收拢多余空行且保护代码块`() {
        val lines = listOf(
            """<a id="q1"></a>""",
            "",
            "第一段。",
            "",
            """<a id="q2"></a>""",
            "",
            "第二段。",
            "```html",
            """<a id="in-code"></a>""",
            "<!-- 代码块里的注释 -->",
            "```",
            "",
            "<!--",
            "多行注释",
            "-->",
            "",
            "<!-- 来源：test.md · Q1 -->",
        )
        val hidden = MarkdownHtml.hiddenLineMask(lines)
        val visibleIndices = lines.indices.filterNot { hidden[it] }
        val visibleLines = visibleIndices.map { lines[it] }

        assertEquals(
            listOf(
                "第一段。",
                "",
                "第二段。",
                "```html",
                """<a id="in-code"></a>""",
                "<!-- 代码块里的注释 -->",
                "```",
            ),
            visibleLines,
        )
        // 原始行号与原文对齐：第二段仍在 index 6
        assertEquals(6, visibleIndices[2])
    }

    @Test
    fun `未闭合 HTML 注释不吞掉后续正文`() {
        val lines = listOf(
            "第一段。",
            "<!-- 未闭合注释",
            "后续正文不能消失。",
        )
        val hidden = MarkdownHtml.hiddenLineMask(lines)
        assertTrue(hidden.none { it })
    }

    @Test
    fun `行内过滤跳过反引号代码并保留尖括号泛型`() {
        val raw = """说明 <a id="x"></a> 用 `<a id="q7"></a>` 和 `List<String>` <!-- 注释 --> 结尾"""
        assertEquals(
            """说明  用 `<a id="q7"></a>` 和 `List<String>`  结尾""",
            MarkdownHtml.stripInlineInvisibleOutsideCode(raw),
        )

        val rendered = renderInline(raw).text
        assertTrue(rendered.contains("""<a id="q7"></a>"""), "反引号中的锚点示例必须原样渲染")
        assertTrue(rendered.contains("List<String>"))
        assertFalse(rendered.contains("""<a id="x">"""))
        assertFalse(rendered.contains("注释"))
    }
}
