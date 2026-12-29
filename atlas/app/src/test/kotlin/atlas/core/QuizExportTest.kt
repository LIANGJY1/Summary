package atlas.core

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.rendering.PDFRenderer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuizExportTest {

    private val palette = QuizExport.ExportPalette.OBSIDIAN

    private fun entry(
        path: String,
        number: Int,
        question: String,
        answer: String,
        document: String = "# 测试册\n\n正文",
        status: QuestionStatus = QuestionStatus.DONE,
    ) = SourceQuestions.Entry(
        sourcePath = path, number = number, question = question, answer = answer,
        startOffset = 0, endOffset = 0, answerStartOffset = 0, document = document, status = status,
    )

    @Test
    fun `分组按路径排序且册名取文档首个一级标题`() {
        val entries = listOf(
            entry("knowledge-base/02-os/b.md", 2, "乙题", "答案乙", "# 乙册\n"),
            entry("knowledge-base/02-os/a.md", 1, "甲题", "答案甲", "# 甲册\n"),
            entry("knowledge-base/02-os/a.md", 3, "丙题", "答案丙", "# 甲册\n"),
        )
        val booklets = QuizExport.groupBooklets(entries)
        assertEquals(listOf("knowledge-base/02-os/a.md", "knowledge-base/02-os/b.md"), booklets.map { it.sourcePath })
        assertEquals("甲册", booklets[0].title)
        assertEquals(listOf(1, 3), booklets[0].entries.map { it.number })
    }

    @Test
    fun `段落与行内粗体代码链接渲染`() {
        val html = QuizExport.renderAnswerHtml("这是**结论**，用 `socket()` 创建，见 [手册](https://example.com)。", null, palette)
        assertTrue(html.contains("<strong>结论</strong>"))
        assertTrue(html.contains("<code>socket()</code>"))
        assertTrue(html.contains("<span class=\"lnk\">手册</span>"))
        assertFalse(html.contains("**"))
        assertFalse(html.contains("`"))
    }

    @Test
    fun `有序列表保留编号且嵌套列表分层`() {
        val md = """
            1. **第一层：**说明一。
               1. 子项一。
               2. 子项二。
            2. **第二层：**说明二。
        """.trimIndent()
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<ol>"))
        assertTrue(html.contains("<strong>第一层：</strong>"))
        // 嵌套 ol 出现在外层 ol 内部
        assertTrue(html.indexOf("<ol>", html.indexOf("<ol>") + 1) > 0)
        assertTrue(html.contains("子项二。"))
    }

    @Test
    fun `代码块内注释行不被当作标题或题目边界`() {
        val md = "配置如下：\n\n```text\n# /etc/fstab 注释\nUUID=abc / ext4 defaults 0 1\n```\n\n后续段落。"
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<pre><code>"))
        assertTrue(html.contains("# /etc/fstab 注释"))
        assertTrue(html.contains("UUID=abc"))
        assertFalse(html.contains("subh"))
        assertTrue(html.contains("<p>后续段落。</p>"))
    }

    @Test
    fun `导出答案隐藏空 HTML 锚点与来源注释但保留代码示例`() {
        val md = """
            第一段用 `<a id="q7"></a>` 示例。

            <!-- 来源：05-observability/03-apm-platforms.md · Q3 -->

            <a id="q8"></a>
        """.trimIndent()
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<code>&lt;a id=\"q7\"&gt;&lt;/a&gt;</code>"))
        assertFalse(html.contains("来源：05-observability"))
        assertFalse(html.contains("q8"))
    }

    @Test
    fun `表格渲染为 table 且不残留分隔行`() {
        val md = "| 处置 | 行为 |\n|---|---|\n| 安装 handler | 返回 -1 |\n| 被忽略 | 继续阻塞 |"
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("<th>处置</th>"))
        assertTrue(html.contains("<td>返回 -1</td>"))
        assertFalse(html.contains("|---|"))
    }

    @Test
    fun `mermaid 围栏渲染为 SVG 含节点与边标签`() {
        val md = """
            ```mermaid
            flowchart TB
                A["应用：业务代码"]
                B["内核：调度与驱动"]
                A -->|"系统调用"| B
            ```
        """.trimIndent()
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<svg"))
        assertTrue(html.contains("应用：业务代码"))
        assertTrue(html.contains("系统调用"))
        assertFalse(html.contains("flowchart TB"))
    }

    @Test
    fun `mermaid 超集回退为代码块`() {
        val md = "```mermaid\nsequenceDiagram\n    A->>B: hi\n```"
        val html = QuizExport.renderAnswerHtml(md, null, palette)
        assertTrue(html.contains("<pre><code>"))
        assertFalse(html.contains("<svg"))
    }

    @Test
    fun `mermaidSvg 转义标签中的 XML 特殊字符`() {
        val graph = MermaidGraph(listOf("A" to "a<b>&c", "B" to "底"), listOf(Triple("A", "B", "x&y")))
        val rows = mermaidLayerRows(graph)!!
        val svg = mermaidSvg(graph, rows, palette.mermaidColors())
        assertTrue(svg.contains("a&lt;b&gt;&amp;c"))
        assertTrue(svg.contains("x&amp;y"))
        assertFalse(Regex("&(?!(amp|lt|gt|quot|apos|#))").containsMatchIn(svg))
    }

    @Test
    fun `图片缺失降级为图注命中则嵌入绝对路径`() {
        val missing = QuizExport.renderAnswerHtml("![示意图](./assets/不存在.png)", File("/tmp"), palette)
        assertTrue(missing.contains("[图：示意图]"))
        assertFalse(missing.contains("<img"))

        val dir = createTempDirectory("quiz-export-img")
        val img = File(dir, "pic.png")
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", img)
        val hit = QuizExport.renderAnswerHtml("![示意图](./pic.png)", dir, palette)
        assertTrue(hit.contains("<img src=\"file://${img.absolutePath}\""))
        assertTrue(hit.contains("<div class=\"fig\">"))
        dir.deleteRecursively()
    }

    @Test
    fun `题头置于答案容器内与首段同级防孤悬`() {
        val booklets = QuizExport.groupBooklets(listOf(entry("knowledge-base/a.md", 1, "题面？", "首段结论。")))
        val html = QuizExport.buildDocumentHtml(booklets, palette) { null }
        assertTrue(html.contains("<div class=\"qbody\"><div class=\"qhead\">"))
        val head = html.indexOf("qhead")
        val firstP = html.indexOf("<p>首段结论。</p>")
        assertTrue(head in 0 until firstP)
        assertTrue(html.contains("page-break-after: avoid"))
        assertTrue(html.contains("✓</span>Q1"))
    }

    @Test
    fun `chromeCommand 带无头与本地文件访问标志`() {
        val cmd = QuizExport.chromeCommand("/usr/bin/google-chrome", "/tmp/a.html", "/tmp/a.pdf")
        assertEquals("/usr/bin/google-chrome", cmd[0])
        assertTrue(cmd.contains("--headless"))
        assertTrue(cmd.contains("--no-pdf-header-footer"))
        assertTrue(cmd.contains("--allow-file-access-from-files"))
        assertTrue(cmd.contains("--print-to-pdf=/tmp/a.pdf"))
        assertEquals("/tmp/a.html", cmd.last())
    }

    @Test
    fun `findChrome 探测本机浏览器或返回 null`() {
        // 本机装有 Chrome 时应命中可执行文件；无浏览器环境返回 null 不抛异常
        val chrome = QuizExport.findChrome()
        if (chrome != null) assertTrue(File(chrome).canExecute())
    }

    @Test
    fun `深色垫层覆盖整页含边距`() {
        System.setProperty("java.awt.headless", "true")
        val dir = createTempDirectory("quiz-export-pdf")
        val src = File(dir, "white.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.save(src)
        }
        val dst = File(dir, "dark.pdf")
        assertTrue(atlas.platform.Platform.applyPdfBackground(src, dst, palette.background))
        PDDocument.load(dst).use { doc ->
            val image = PDFRenderer(doc).renderImage(0, 1f)
            val corner = image.getRGB(0, 0) and 0xFFFFFF
            val center = image.getRGB(image.width / 2, image.height / 2) and 0xFFFFFF
            assertEquals(0x151515, corner, "页角（边距区）应垫成主题底色")
            assertEquals(0x151515, center)
        }
        dir.deleteRecursively()
    }

    private fun createTempDirectory(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}