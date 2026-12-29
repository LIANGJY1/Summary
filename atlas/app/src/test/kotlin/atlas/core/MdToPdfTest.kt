package atlas.core

import atlas.ui.AtlasThemes
import atlas.ui.toExportPalette
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.PDFRenderer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MdToPdfTest {

    private val darkPalette = AtlasThemes.BLACK.dark.toExportPalette(dark = true)
    private val lightPalette = AtlasThemes.SNOW.light.toExportPalette(dark = false)

    @Test
    fun `输出 PDF 位于源文件同目录且仅替换扩展名`() {
        val dir = createTempDirectory("md-to-pdf-path")
        try {
            val md = File(dir, "架构设计.v2.md").apply { writeText("# 标题") }
            val txt = File(dir, "note.txt").apply { writeText("hi") }
            assertTrue(MdToPdf.isMarkdownFile(md))
            assertFalse(MdToPdf.isMarkdownFile(txt))
            assertFalse(MdToPdf.isMarkdownFile(dir))

            val pdf = MdToPdf.outputPdfFor(md)
            assertEquals(dir.canonicalFile, pdf.parentFile.canonicalFile)
            assertEquals("架构设计.v2.pdf", pdf.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `Atlas 内置主题映射为导出色板保留各语义色`() {
        val atlasDark = AtlasThemes.ATLAS.dark.toExportPalette(dark = true)
        assertEquals("#1E2126", atlasDark.background)
        assertEquals("#E9EDF2", atlasDark.title)
        assertEquals("#B7C8E0", atlasDark.h2)
        assertEquals("#DDE2E8", atlasDark.h3)
        assertEquals("#A9C4E8", atlasDark.link)

        val obsidian = AtlasThemes.BLACK.dark.toExportPalette(dark = true)
        assertEquals("#151515", obsidian.background)
        assertEquals("#D2D2D2", obsidian.text)
    }

    @Test
    fun `标题层级分割线与 YAML frontmatter 处理`() {
        val md = """
            ---
            title: 测试文档
            author: atlas
            ---

            # 一级标题

            ## 二级标题

            ### 三级标题

            ---

            正文段落。
        """.trimIndent()
        val html = MdToPdf.renderMarkdownHtml(md, null, darkPalette)
        assertFalse(html.contains("author: atlas"))
        assertTrue(html.contains("<h1>一级标题</h1>"))
        assertTrue(html.contains("<h2>二级标题</h2>"))
        assertTrue(html.contains("<h3>三级标题</h3>"))
        assertTrue(html.contains("<hr>"))
        assertTrue(html.contains("<p>正文段落。</p>"))
    }

    @Test
    fun `行内代码不受粗体斜体链接正则破坏且支持删除线与斜体`() {
        val md = "用 `**not_bold**` 和 `foo_bar` 配合 **粗体**、*斜体*、~~删除~~ 与 [官网](https://example.com)。"
        val html = MdToPdf.renderMarkdownHtml(md, null, lightPalette)
        assertTrue(html.contains("<code>**not_bold**</code>"))
        assertTrue(html.contains("<code>foo_bar</code>"))
        assertTrue(html.contains("<strong>粗体</strong>"))
        assertTrue(html.contains("<em>斜体</em>"))
        assertTrue(html.contains("<del>删除</del>"))
        assertTrue(html.contains("<a class=\"lnk\" href=\"https://example.com\">官网</a>"))
    }

    @Test
    fun `任务列表表格引用与带语言标签的代码块渲染`() {
        val md = """
            - [x] 已完成任务
            - [ ] 待办任务

            > 引用第一行
            > 引用第二行

            ```kotlin
            fun hello() = println("ok")
            ```

            | 列1 | 列2 |
            |---|---|
            | 值1 | 值2 |
        """.trimIndent()
        val html = MdToPdf.renderMarkdownHtml(md, null, darkPalette)
        assertTrue(html.contains("task-list"))
        assertTrue(html.contains("chk done"))
        assertTrue(html.contains("已完成任务"))
        assertTrue(html.contains("待办任务"))
        assertTrue(html.contains("<blockquote>"))
        assertTrue(html.contains("<div class=\"code-lang\">kotlin</div>"))
        assertTrue(html.contains("fun hello()"))
        assertTrue(html.contains("<th>列1</th>"))
        assertTrue(html.contains("<td>值2</td>"))
    }

    @Test
    fun `隐藏空 HTML 锚点与注释但保留行内与围栏代码中的示例`() {
        val md = """
            <a id="q1"></a>

            正文引用 `<a id="q1"></a>` 说明 <!-- 行内注释 --> 结束。

            <!-- 来源：05-observability/03-apm-platforms.md · Q3 -->

            ```html
            <a id="in-fence"></a>
            ```
        """.trimIndent()
        val html = MdToPdf.renderMarkdownHtml(md, null, darkPalette)
        assertFalse(html.contains("来源：05-observability"))
        assertFalse(html.contains("行内注释"))
        assertTrue(html.contains("<code>&lt;a id=&quot;q1&quot;&gt;&lt;/a&gt;</code>"))
        assertTrue(html.contains("&lt;a id=&quot;in-fence&quot;&gt;&lt;/a&gt;"))
        assertEquals(1, Regex("id=&quot;q1&quot;").findAll(html).count(), "仅行内代码中的示例保留")
    }

    @Test
    fun `本地图片按 file URI 嵌入且外网图片降级不触网`() {
        val dir = createTempDirectory("md-to-pdf-img")
        try {
            val img = File(dir, "测试 图.png")
            ImageIO.write(BufferedImage(6, 6, BufferedImage.TYPE_INT_RGB), "png", img)

            val localHtml = MdToPdf.renderMarkdownHtml("![架构图](./测试%20图.png)", dir, darkPalette)
            assertTrue(localHtml.contains("<div class=\"fig\"><img src=\"file:"))
            assertTrue(localHtml.contains("架构图"))

            val remoteHtml = MdToPdf.renderMarkdownHtml("![远端图](https://example.com/a.png)", dir, darkPalette)
            assertFalse(remoteHtml.contains("<img"))
            assertTrue(remoteHtml.contains("[图：远端图]"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `端到端生成同目录主题色 PDF`() {
        val chrome = QuizExport.findChrome() ?: return
        System.setProperty("java.awt.headless", "true")
        val dir = createTempDirectory("md-to-pdf-e2e")
        try {
            val mdFile = File(dir, "sample.md")
            mdFile.writeText(
                """
                # Atlas 示例文档

                ## 特性
                - **复用主题**：与 Atlas 配色一致
                - 支持 `行内代码` 与代码块

                ```kotlin
                val ok = true
                ```
                """.trimIndent(),
                Charsets.UTF_8,
            )
            val htmlFile = File(dir, "sample.html")
            htmlFile.writeText(MdToPdf.buildDocumentHtml(mdFile.readText(), dir, darkPalette, "sample"), Charsets.UTF_8)
            val rawPdf = File(dir, "sample.raw.pdf")
            val outPdf = MdToPdf.outputPdfFor(mdFile)

            val proc = ProcessBuilder(QuizExport.chromeCommand(chrome, htmlFile.absolutePath, rawPdf.absolutePath))
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            assertTrue(proc.waitFor(60, TimeUnit.SECONDS), "Chrome 超时")
            assertEquals(0, proc.exitValue(), "Chrome 失败：$out")
            assertTrue(atlas.platform.Platform.applyPdfBackground(rawPdf, outPdf, darkPalette.background))
            assertTrue(outPdf.isFile && outPdf.length() > 1000)

            PDDocument.load(outPdf).use { doc ->
                assertTrue(doc.numberOfPages >= 1)
                val rendered = PDFRenderer(doc).renderImage(0, 1f)
                val corner = rendered.getRGB(2, 2) and 0xFFFFFF
                assertEquals(0x151515, corner, "页边距应覆盖为黑曜深色背景")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTempDirectory(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}
