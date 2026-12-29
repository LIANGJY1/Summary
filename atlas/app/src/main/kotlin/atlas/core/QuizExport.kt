package atlas.core

import java.io.File
import java.net.URLDecoder

/**
 * 题库导出：把知识库题目按 Atlas 题卡样式渲染为 HTML，交本机 Chrome headless
 * 出 PDF，再逐页垫主题底色（覆盖 @page 白边距）。
 *
 * 纯逻辑层：分组、Markdown→HTML、CSS、Chrome 命令构造均可单测；本文件双端共享，
 * 不引 PDFBox——PDF 垫底依赖桌面库，收敛到 Platform.applyPdfBackground（Android 降级）。
 * 流程编排与运行态在 AppStore.runQuizExport，UI 在 ToolsView 题库导出卡片。
 * 渲染器与版式移植自会话验证版（research/Atlas题库done汇总.pdf 的生成脚本），
 * mermaid 复用 core/Mermaid.kt 的 flowchart 子集，无需外部 graphviz。
 * Chrome 仅加载本地 file:// 资源，不触网（NFR-3）。
 */
object QuizExport {

    /** 导出配色（CSS 色值字符串）。UI 侧把当前 ThemeSpec 映射进来，导出跟随主题。 */
    data class ExportPalette(
        val background: String,
        val surface: String,
        val text: String,
        val title: String,
        val muted: String,
        val ok: String,
        val codeBg: String,
        val codeText: String,
        val preBg: String,
        val preBorder: String,
        val figBg: String,
        val figCaption: String,
        val link: String,
        val tableBorder: String,
        val quoteBorder: String,
        val quoteText: String,
        val strong: String,
        val h2: String = title,
        val h3: String = text,
    ) {
        fun mermaidColors() = MermaidSvgColors(
            nodeFill = figBg,
            nodeStroke = tableBorder,
            nodeText = "#24292F",
            edge = "#57606A",
            edgeText = "#57606A",
        )

        companion object {
            /** 黑曜深色预设（与 ui/Theme.kt BLACK.dark 对齐）。 */
            val OBSIDIAN = ExportPalette(
                background = "#151515", surface = "#1B1B1B", text = "#D2D2D2",
                title = "#F2F2F2", muted = "#919191", ok = "#57AB72",
                codeBg = "#202020", codeText = "#E6E6E6", preBg = "#131313",
                preBorder = "#3A3A3A", figBg = "#F5F6F7", figCaption = "#6B7075",
                link = "#7AB0FF", tableBorder = "#43444A", quoteBorder = "#4A4B50",
                quoteText = "#B9BCC2", strong = "#FFFFFF",
            )

            /** 雪白浅色预设。 */
            val SNOW = ExportPalette(
                background = "#FFFFFF", surface = "#F0F1F3", text = "#24292F",
                title = "#16324F", muted = "#57606A", ok = "#2E7D4F",
                codeBg = "#EAEEF2", codeText = "#24292F", preBg = "#F6F8FA",
                preBorder = "#D4D9DF", figBg = "#FFFFFF", figCaption = "#57606A",
                link = "#1D4E89", tableBorder = "#C9D1D9", quoteBorder = "#C9D1D9",
                quoteText = "#57606A", strong = "#16324F",
            )
        }
    }

    /** 一册 = 一个源文档；册名取文档首个 `# ` 行，Q 编号保留源库原号。 */
    data class Booklet(val sourcePath: String, val title: String, val entries: List<SourceQuestions.Entry>)

    /** 运行态：跨页签保留，阶段流式回显（模式同 Tools.ToolRun）。 */
    data class ExportRun(
        val running: Boolean,
        val stage: String = "",
        val message: String = "",
        val outputPath: String? = null,
        val exitCode: Int = 0,
        val tail: List<String> = emptyList(),
    )

    fun groupBooklets(entries: List<SourceQuestions.Entry>): List<Booklet> =
        entries.groupBy { it.sourcePath }
            .toSortedMap()
            .map { (path, list) ->
                val title = list.first().document.lineSequence()
                    .firstOrNull { it.startsWith("# ") }
                    ?.removePrefix("# ")?.trim()
                    ?: path.substringAfterLast('/').removeSuffix(".md")
                Booklet(path, title, list.sortedBy { it.number })
            }

    // ---------- Markdown → HTML ----------

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private val inlineCode = Regex("`([^`]+)`")
    private val inlineBold = Regex("\\*\\*([^*]+)\\*\\*")
    private val inlineLink = Regex("\\[([^\\]]+)\\]\\([^)]+\\)")

    private fun inline(s: String): String {
        var out = escapeHtml(MarkdownHtml.stripInlineInvisibleOutsideCode(s))
        out = inlineCode.replace(out) { "<code>${it.groupValues[1]}</code>" }
        out = inlineBold.replace(out) { "<strong>${it.groupValues[1]}</strong>" }
        out = inlineLink.replace(out) { "<span class=\"lnk\">${it.groupValues[1]}</span>" }
        return out
    }

    private val listMark = Regex("^(\\s*)(\\d+\\.|[-*])\\s+(.*)$")
    private val imageLine = Regex("^!\\[([^\\]]*)\\]\\(([^)]+)\\)\\s*$")
    private val tableSep = Regex("^[-:\\s]*$")

    /** 图片相对路径按源 md 父目录解析（逐段 URLDecode，范式同 ui/Common.kt）；缺失降级为图注。 */
    private fun imageHtml(alt: String, url: String, baseDir: File?, palette: ExportPalette): String {
        val decoded = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        val file = baseDir?.let { runCatching { File(it, decoded).canonicalFile }.getOrNull() }
        return if (file != null && file.isFile) {
            "<div class=\"fig\"><img src=\"file://${file.absolutePath}\" alt=\"${escapeHtml(alt)}\">" +
                "<div class=\"cap\">${inline(alt)}</div></div>"
        } else {
            "<p class=\"cap\">[图：${inline(alt)}]</p>"
        }
    }

    private fun renderBlocks(lines: List<String>, baseDir: File?, palette: ExportPalette): String {
        val hidden = MarkdownHtml.hiddenLineMask(lines)
        val out = StringBuilder()
        var i = 0
        val n = lines.size
        while (i < n) {
            if (hidden[i]) { i++; continue }
            val line = lines[i]
            val s = line.trim()
            if (s.isEmpty()) { i++; continue }
            if (s.startsWith("```") || s.startsWith("~~~")) {
                val fence = s.substring(0, 3)
                val lang = s.substring(3).trim()
                val buf = ArrayList<String>()
                i++
                while (i < n && !lines[i].trim().startsWith(fence)) { buf += lines[i]; i++ }
                i++
                if (lang == "mermaid") {
                    val graph = parseMermaidFlowchart(buf)
                    val rows = graph?.let { mermaidLayerRows(it) }
                    if (graph != null && rows != null) {
                        out.append("<div class=\"fig\">").append(mermaidSvg(graph, rows, palette.mermaidColors())).append("</div>")
                        continue
                    }
                }
                out.append("<pre><code>").append(escapeHtml(buf.joinToString("\n"))).append("</code></pre>")
                continue
            }
            val img = imageLine.matchEntire(s)
            if (img != null) {
                out.append(imageHtml(img.groupValues[1], img.groupValues[2], baseDir, palette))
                i++
                continue
            }
            if (s.startsWith("|")) {
                val rows = ArrayList<List<String>>()
                while (i < n && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                    if (!cells.all { tableSep.matches(it) }) rows += cells
                    i++
                }
                if (rows.isNotEmpty()) {
                    out.append("<table><thead><tr>")
                    rows[0].forEach { out.append("<th>").append(inline(it)).append("</th>") }
                    out.append("</tr></thead><tbody>")
                    rows.drop(1).forEach { row ->
                        out.append("<tr>")
                        row.forEach { out.append("<td>").append(inline(it)).append("</td>") }
                        out.append("</tr>")
                    }
                    out.append("</tbody></table>")
                }
                continue
            }
            if (s.startsWith("#")) {
                out.append("<div class=\"subh\">").append(inline(s.trimStart('#').trim())).append("</div>")
                i++
                continue
            }
            if (s.startsWith(">")) {
                val buf = ArrayList<String>()
                while (i < n && lines[i].trim().startsWith(">")) {
                    buf += lines[i].trim().removePrefix(">").trim()
                    i++
                }
                out.append("<blockquote>").append(inline(buf.joinToString(" "))).append("</blockquote>")
                continue
            }
            val m = listMark.matchEntire(line)
            if (m != null) {
                val indent = m.groupValues[1].length
                val ordered = m.groupValues[2][0].isDigit()
                val items = ArrayList<List<String>>()
                var cur: ArrayList<String>? = null
                while (i < n) {
                    val t = lines[i]
                    val mm = listMark.matchEntire(t)
                    if (mm != null && mm.groupValues[1].length == indent && mm.groupValues[2][0].isDigit() == ordered) {
                        cur?.let { items += it }
                        cur = arrayListOf(mm.groupValues[3])
                        i++
                    } else if (t.trim().isEmpty()) {
                        var j = i + 1
                        while (j < n && lines[j].trim().isEmpty()) j++
                        val nxt = if (j < n) listMark.matchEntire(lines[j]) else null
                        if (nxt != null && nxt.groupValues[1].length == indent && nxt.groupValues[2][0].isDigit() == ordered) {
                            i = j
                        } else break
                    } else if (t.trim().isNotEmpty() && (t.length - t.trimStart().length) > indent && cur != null) {
                        cur!!.add(t.substring(indent))
                        i++
                    } else break
                }
                cur?.let { items += it }
                val tag = if (ordered) "ol" else "ul"
                out.append("<$tag>")
                items.forEach { out.append("<li>").append(renderBlocks(it, baseDir, palette)).append("</li>") }
                out.append("</$tag>")
                continue
            }
            val buf = ArrayList<String>()
            while (i < n) {
                if (hidden[i]) break
                val t = lines[i].trim()
                if (t.isEmpty() || t.startsWith("```") || t.startsWith("~~~") || t.startsWith("|") ||
                    t.startsWith("#") || t.startsWith(">") || listMark.matches(lines[i]) || imageLine.matches(t)
                ) break
                buf += t
                i++
            }
            out.append("<p>").append(inline(buf.joinToString(" "))).append("</p>")
        }
        return out.toString()
    }

    fun renderAnswerHtml(md: String, baseDir: File?, palette: ExportPalette): String =
        renderBlocks(md.split("\n"), baseDir, palette)

    // ---------- 文档与 CSS ----------

    private fun css(p: ExportPalette) = """
@page { size: A4; margin: 13mm 14mm; }
* { -webkit-print-color-adjust: exact; print-color-adjust: exact; box-sizing: border-box; }
html { background: ${p.background}; }
body { font-family: "Noto Sans CJK SC", "Noto Sans SC", sans-serif; font-size: 10.8pt; line-height: 1.75; color: ${p.text}; margin: 0; }
.book { background: ${p.surface}; color: ${p.title}; font-weight: 700; font-size: 12.5pt; padding: 7pt 12pt; border-radius: 5px; margin: 18pt 0 12pt; page-break-after: avoid; }
.book.first { margin-top: 0; }
.q { margin: 0 0 20pt; }
.qhead { page-break-after: avoid; page-break-inside: avoid; }
.qnum { color: ${p.muted}; font-size: 9.5pt; }
.qnum .ok { color: ${p.ok}; margin-right: 5pt; }
.qtitle { color: ${p.title}; font-weight: 700; font-size: 12.5pt; margin: 2pt 0 6pt; line-height: 1.5; }
.alabel { color: ${p.muted}; font-size: 9.5pt; margin: 0 0 5pt; }
.qbody p { margin: 0 0 7pt; }
.qbody ol, .qbody ul { margin: 0 0 7pt; padding-left: 17pt; }
.qbody li { margin: 0 0 6pt; }
.qbody li::marker { color: ${p.muted}; }
.qbody li p { margin: 0 0 4pt; }
.qbody li ol, .qbody li ul { margin: 4pt 0 2pt; }
strong { color: ${p.strong}; }
code { font-family: "Noto Sans Mono CJK SC", "DejaVu Sans Mono", monospace; font-size: 9.3pt; background: ${p.codeBg}; color: ${p.codeText}; border-radius: 3px; padding: 0.5pt 4pt; }
pre { background: ${p.preBg}; border: 1px solid ${p.preBorder}; border-radius: 5px; padding: 7pt 10pt; margin: 0 0 8pt; page-break-inside: avoid; }
pre code { background: none; padding: 0; font-size: 8.8pt; line-height: 1.55; white-space: pre-wrap; word-break: break-all; display: block; color: ${p.codeText}; }
.subh { color: ${p.title}; font-weight: 700; font-size: 11pt; margin: 8pt 0 5pt; page-break-after: avoid; }
table { border-collapse: collapse; margin: 0 0 8pt; font-size: 9.8pt; page-break-inside: avoid; }
th, td { border: 1px solid ${p.tableBorder}; padding: 4pt 8pt; text-align: left; vertical-align: top; }
th { background: ${p.surface}; color: ${p.title}; }
blockquote { border-left: 3px solid ${p.quoteBorder}; margin: 0 0 7pt; padding-left: 10pt; color: ${p.quoteText}; }
.lnk { color: ${p.link}; }
.fig { background: ${p.figBg}; border: 1px solid ${p.preBorder}; border-radius: 6px; padding: 6pt; margin: 0 0 8pt; page-break-inside: avoid; text-align: center; }
.fig img { max-width: 100%; }
.cap { color: ${p.figCaption}; font-size: 9pt; margin-top: 4pt; line-height: 1.5; }
.qbody .cap { color: ${p.muted}; }
""".trimIndent()

    fun buildDocumentHtml(booklets: List<Booklet>, palette: ExportPalette, baseDirOf: (String) -> File?): String {
        val body = StringBuilder()
        var first = true
        for (b in booklets) {
            val cls = if (first) "book first" else "book"
            first = false
            body.append("<div class=\"$cls\">").append(inline(b.title)).append("</div>")
            val baseDir = baseDirOf(b.sourcePath)
            for (q in b.entries) {
                // 题头置于答案容器内，与首段同级，break-after:avoid 才能防孤悬页尾
                body.append("<div class=\"q\"><div class=\"qbody\">")
                    .append("<div class=\"qhead\">")
                    .append("<div class=\"qnum\"><span class=\"ok\">✓</span>Q").append(q.number).append("</div>")
                    .append("<div class=\"qtitle\">").append(inline(q.question)).append("</div>")
                    .append("<div class=\"alabel\">答案</div></div>")
                    .append(renderAnswerHtml(q.answer, baseDir, palette))
                    .append("</div></div>")
            }
        }
        return "<!DOCTYPE html>\n<html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><style>${css(palette)}</style></head>\n" +
            "<body>$body</body></html>"
    }

    // ---------- Chrome ----------

    private val chromeCandidates = listOf("google-chrome", "google-chrome-stable", "chromium-browser", "chromium")

    /** 在 PATH 与常见安装位置探测 Chrome/Chromium；缺失返回 null，由调用方提示。 */
    fun findChrome(): String? {
        val pathDirs = (System.getenv("PATH") ?: "").split(File.pathSeparator).filter { it.isNotBlank() }
        val fixed = listOf("/usr/bin", "/usr/local/bin", "/opt/google/chrome", "/snap/bin")
        for (name in chromeCandidates) {
            for (dir in pathDirs + fixed) {
                val f = File(dir, name)
                if (f.isFile && f.canExecute()) return f.absolutePath
            }
        }
        return null
    }

    fun chromeCommand(chrome: String, htmlPath: String, pdfPath: String): List<String> = listOf(
        chrome, "--headless", "--disable-gpu", "--no-pdf-header-footer",
        "--allow-file-access-from-files", "--print-to-pdf=$pdfPath", htmlPath,
    )

}