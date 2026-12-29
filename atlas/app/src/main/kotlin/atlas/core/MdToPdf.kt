package atlas.core

import java.io.File
import java.net.URLDecoder

/**
 * 通用 Markdown 转 PDF 引擎（纯逻辑层，双端共享，不引入 PDFBox / AWT）。
 *
 * 复用了 [QuizExport.ExportPalette] 与 [QuizExport.findChrome] / [QuizExport.chromeCommand]，
 * 主题色板直接由 Atlas 既有主题映射而来；渲染出的 HTML 交本机 Chrome headless 打印为 PDF，
 * 再经 Platform.applyPdfBackground 逐页垫满主题底色（覆盖 @page 白边距）。
 * 图片仅嵌入本机存在的 file:// 资源，不触网（遵守 NFR-3 零网络约束）。
 */
object MdToPdf {

    private val ACCEPTED_EXTENSIONS = setOf("md", "markdown")

    /** 单文件转换结果项。 */
    data class OutputItem(
        val inputPath: String,
        val outputPath: String,
        val success: Boolean,
        val error: String? = null,
    )

    /** 运行态（跨页签保留，模式同 QuizExport.ExportRun）。 */
    data class ConvertRun(
        val running: Boolean,
        val stage: String = "",
        val currentFile: String = "",
        val message: String = "",
        val outputs: List<OutputItem> = emptyList(),
        val exitCode: Int = 0,
        val tail: List<String> = emptyList(),
    )

    fun isMarkdownFile(file: File): Boolean =
        file.isFile && file.extension.lowercase() in ACCEPTED_EXTENSIONS

    /** 输出 PDF 位于源 .md 同目录、同名（扩展名替换为 .pdf）。 */
    fun outputPdfFor(mdFile: File): File {
        val abs = mdFile.absoluteFile
        return File(abs.parentFile, "${abs.nameWithoutExtension}.pdf")
    }

    // ---------- Markdown → HTML ----------

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private val inlineCodeRe = Regex("`([^`]+)`")
    private val inlineImageRe = Regex("!\\[([^\\]]*)\\]\\(([^)]+)\\)")
    private val inlineLinkRe = Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)")
    private val inlineBoldItalicRe = Regex("\\*\\*\\*([^*]+)\\*\\*\\*")
    private val inlineBoldRe = Regex("\\*\\*([^*]+)\\*\\*")
    private val inlineStrikeRe = Regex("~~([^~]+)~~")
    private val inlineItalicRe = Regex("(?<!\\*)\\*([^*\\s](?:[^*]*[^*\\s])?)\\*(?!\\*)")

    private val headingRe = Regex("^(#{1,6})\\s+(.*)$")
    private val hrRe = Regex("^([-*_])(?:\\s*\\1){2,}\\s*$")
    private val listMarkRe = Regex("^(\\s*)(\\d+\\.|[-*+])\\s+(.*)$")
    private val taskMarkRe = Regex("^\\[([ xX])]\\s+(.*)$")
    private val blockImageRe = Regex("^!\\[([^\\]]*)\\]\\(([^)]+)\\)\\s*$")
    private val tableSepRe = Regex("^[-:\\s]*$")

    private fun resolveLocalImage(url: String, baseDir: File?): File? {
        val raw = url.trim().removeSurrounding("<", ">").substringBefore(" \"").trim()
        if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.startsWith("data:", ignoreCase = true)
        ) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val candidate = File(decoded)
        val resolved = when {
            candidate.isAbsolute -> runCatching { candidate.canonicalFile }.getOrNull()
            baseDir != null -> runCatching { File(baseDir, decoded).canonicalFile }.getOrNull()
            else -> null
        }
        return resolved?.takeIf { it.isFile }
    }

    private fun blockImageHtml(alt: String, url: String, baseDir: File?): String {
        val file = resolveLocalImage(url, baseDir)
        return if (file != null) {
            val caption = if (alt.isNotBlank()) "<div class=\"cap\">${inline(alt, baseDir)}</div>" else ""
            "<div class=\"fig\"><img src=\"${file.toURI().toASCIIString()}\" alt=\"${escapeHtml(alt)}\">$caption</div>"
        } else {
            "<p class=\"cap\">[图：${inline(alt.ifBlank { url }, baseDir)}]</p>"
        }
    }

    private fun inlineImageHtml(alt: String, url: String, baseDir: File?): String {
        val file = resolveLocalImage(url, baseDir)
        return if (file != null) {
            "<img class=\"inline-img\" src=\"${file.toURI().toASCIIString()}\" alt=\"${escapeHtml(alt)}\">"
        } else {
            "<span class=\"cap\">[图：${escapeHtml(alt.ifBlank { url })}]</span>"
        }
    }

    private fun inline(s: String, baseDir: File?): String {
        val slots = ArrayList<String>()
        fun stash(html: String): String {
            val idx = slots.size
            slots += html
            return "\u0000SLOT${idx}\u0000"
        }

        // 先保护行内代码与行内图片，避免其中的 * / _ / [ ] 被后续正则误伤
        var out = inlineCodeRe.replace(s) { m ->
            stash("<code>${escapeHtml(m.groupValues[1])}</code>")
        }
        out = inlineImageRe.replace(out) { m ->
            stash(inlineImageHtml(m.groupValues[1], m.groupValues[2], baseDir))
        }
        out = inlineLinkRe.replace(out) { m ->
            val label = escapeHtml(m.groupValues[1])
            val href = m.groupValues[2].trim()
            val html = if (href.startsWith("http://", ignoreCase = true) || href.startsWith("https://", ignoreCase = true)) {
                "<a class=\"lnk\" href=\"${escapeHtml(href)}\">$label</a>"
            } else {
                "<span class=\"lnk\">$label</span>"
            }
            stash(html)
        }

        out = MarkdownHtml.stripInlineInvisibleOutsideCode(out)
        out = escapeHtml(out)
        out = inlineBoldItalicRe.replace(out) { "<strong><em>${it.groupValues[1]}</em></strong>" }
        out = inlineBoldRe.replace(out) { "<strong>${it.groupValues[1]}</strong>" }
        out = inlineStrikeRe.replace(out) { "<del>${it.groupValues[1]}</del>" }
        out = inlineItalicRe.replace(out) { "<em>${it.groupValues[1]}</em>" }

        for (idx in slots.indices) {
            out = out.replace("\u0000SLOT${idx}\u0000", slots[idx])
        }
        return out
    }

    private fun stripFrontmatter(lines: List<String>): List<String> {
        if (lines.size < 3 || lines[0].trim() != "---") return lines
        val limit = minOf(lines.size, 60)
        for (i in 1 until limit) {
            val t = lines[i].trim()
            if (t == "---" || t == "...") {
                val inner = lines.subList(1, i)
                if (inner.any { ':' in it }) return lines.subList(i + 1, lines.size)
                return lines
            }
        }
        return lines
    }

    private fun isBlockBoundary(line: String): Boolean {
        val t = line.trim()
        return t.isEmpty() ||
            t.startsWith("```") || t.startsWith("~~~") ||
            t.startsWith("|") ||
            headingRe.matches(t) ||
            hrRe.matches(t) ||
            t.startsWith(">") ||
            listMarkRe.matches(line) ||
            blockImageRe.matches(t)
    }

    private fun renderBlocks(lines: List<String>, baseDir: File?, palette: QuizExport.ExportPalette): String {
        val hidden = MarkdownHtml.hiddenLineMask(lines)
        val out = StringBuilder()
        var i = 0
        val n = lines.size
        while (i < n) {
            if (hidden[i]) { i++; continue }
            val line = lines[i]
            val s = line.trim()
            if (s.isEmpty()) { i++; continue }

            // 围栏代码块 / Mermaid
            if (s.startsWith("```") || s.startsWith("~~~")) {
                val fence = s.substring(0, 3)
                val lang = s.substring(3).trim()
                val buf = ArrayList<String>()
                i++
                while (i < n && !lines[i].trim().startsWith(fence)) {
                    buf += lines[i]
                    i++
                }
                if (i < n) i++
                if (lang.equals("mermaid", ignoreCase = true)) {
                    val graph = parseMermaidFlowchart(buf)
                    val rows = graph?.let { mermaidLayerRows(it) }
                    if (graph != null && rows != null) {
                        out.append("<div class=\"fig\">")
                            .append(mermaidSvg(graph, rows, palette.mermaidColors()))
                            .append("</div>")
                        continue
                    }
                }
                val keepCls = if (buf.size <= 30) " keep" else ""
                out.append("<div class=\"code-wrap$keepCls\">")
                if (lang.isNotEmpty()) {
                    out.append("<div class=\"code-lang\">").append(escapeHtml(lang)).append("</div>")
                }
                out.append("<pre><code>").append(escapeHtml(buf.joinToString("\n"))).append("</code></pre></div>")
                continue
            }

            // 水平分割线
            if (hrRe.matches(s)) {
                out.append("<hr>")
                i++
                continue
            }

            // 独立图片块
            val img = blockImageRe.matchEntire(s)
            if (img != null) {
                out.append(blockImageHtml(img.groupValues[1], img.groupValues[2], baseDir))
                i++
                continue
            }

            // GFM 表格
            if (s.startsWith("|")) {
                val rows = ArrayList<List<String>>()
                while (i < n && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                    if (!cells.all { tableSepRe.matches(it) }) rows += cells
                    i++
                }
                if (rows.isNotEmpty()) {
                    out.append("<table><thead><tr>")
                    rows[0].forEach { out.append("<th>").append(inline(it, baseDir)).append("</th>") }
                    out.append("</tr></thead><tbody>")
                    rows.drop(1).forEach { row ->
                        out.append("<tr>")
                        row.forEach { out.append("<td>").append(inline(it, baseDir)).append("</td>") }
                        out.append("</tr>")
                    }
                    out.append("</tbody></table>")
                }
                continue
            }

            // ATX 标题 H1..H6
            val h = headingRe.matchEntire(s)
            if (h != null) {
                val level = h.groupValues[1].length.coerceIn(1, 6)
                out.append("<h$level>").append(inline(h.groupValues[2].trim(), baseDir)).append("</h$level>")
                i++
                continue
            }

            // 引用块（递归支持块内段落/列表/代码）
            if (s.startsWith(">")) {
                val buf = ArrayList<String>()
                while (i < n && lines[i].trim().startsWith(">")) {
                    buf += lines[i].trim().removePrefix(">").removePrefix(" ")
                    i++
                }
                out.append("<blockquote>").append(renderBlocks(buf, baseDir, palette)).append("</blockquote>")
                continue
            }

            // 有序/无序/任务列表
            val m = listMarkRe.matchEntire(line)
            if (m != null) {
                val indent = m.groupValues[1].length
                val ordered = m.groupValues[2][0].isDigit()
                val items = ArrayList<ArrayList<String>>()
                var cur: ArrayList<String>? = null
                while (i < n) {
                    val t = lines[i]
                    val mm = listMarkRe.matchEntire(t)
                    if (mm != null && mm.groupValues[1].length == indent && mm.groupValues[2][0].isDigit() == ordered) {
                        cur?.let { items += it }
                        cur = arrayListOf(mm.groupValues[3])
                        i++
                    } else if (t.trim().isEmpty()) {
                        var j = i + 1
                        while (j < n && lines[j].trim().isEmpty()) j++
                        val nxt = if (j < n) listMarkRe.matchEntire(lines[j]) else null
                        if (nxt != null && nxt.groupValues[1].length == indent && nxt.groupValues[2][0].isDigit() == ordered) {
                            i = j
                        } else break
                    } else if (t.trim().isNotEmpty() && (t.length - t.trimStart().length) > indent && cur != null) {
                        val strip = minOf(indent + 2, t.length - t.trimStart().length)
                        cur.add(t.substring(strip))
                        i++
                    } else break
                }
                cur?.let { items += it }
                val tag = if (ordered) "ol" else "ul"
                val allTasks = !ordered && items.all { taskMarkRe.matches(it.firstOrNull().orEmpty().trim()) }
                val cls = if (allTasks) " class=\"task-list\"" else ""
                out.append("<$tag$cls>")
                items.forEach { itemLines ->
                    val first = itemLines.firstOrNull().orEmpty().trim()
                    val tm = if (!ordered) taskMarkRe.matchEntire(first) else null
                    if (tm != null) {
                        val checked = tm.groupValues[1].equals("x", ignoreCase = true)
                        val glyph = if (checked) "<span class=\"chk done\">☑</span>" else "<span class=\"chk\">☐</span>"
                        val rest = ArrayList<String>(itemLines.size).apply {
                            add(tm.groupValues[2])
                            addAll(itemLines.drop(1))
                        }
                        out.append("<li class=\"task\">$glyph<div class=\"task-body\">")
                            .append(renderBlocks(rest, baseDir, palette))
                            .append("</div></li>")
                    } else {
                        out.append("<li>").append(renderBlocks(itemLines, baseDir, palette)).append("</li>")
                    }
                }
                out.append("</$tag>")
                continue
            }

            // 普通段落
            val buf = ArrayList<String>()
            while (i < n && !hidden[i] && !isBlockBoundary(lines[i])) {
                buf += lines[i].trim()
                i++
            }
            if (buf.isNotEmpty()) {
                out.append("<p>").append(inline(buf.joinToString(" "), baseDir)).append("</p>")
            } else {
                // 兜底防止死循环
                out.append("<p>").append(inline(s, baseDir)).append("</p>")
                i++
            }
        }
        return out.toString()
    }

    fun renderMarkdownHtml(md: String, baseDir: File?, palette: QuizExport.ExportPalette): String {
        val normalized = md.replace("\r\n", "\n").replace("\r", "\n")
        val lines = stripFrontmatter(normalized.split("\n"))
        return renderBlocks(lines, baseDir, palette)
    }

    private fun css(p: QuizExport.ExportPalette) = """
@page { size: A4; margin: 14mm 15mm; }
* { -webkit-print-color-adjust: exact; print-color-adjust: exact; box-sizing: border-box; }
html { background: ${p.background}; }
body { font-family: "Noto Sans CJK SC", "Noto Sans SC", "PingFang SC", sans-serif; font-size: 10.5pt; line-height: 1.75; color: ${p.text}; margin: 0; }
.doc { max-width: 100%; }
h1 { color: ${p.title}; font-size: 18pt; font-weight: 700; line-height: 1.35; margin: 0 0 12pt; padding-bottom: 6pt; border-bottom: 1px solid ${p.preBorder}; page-break-after: avoid; break-after: avoid; }
h2 { color: ${p.h2}; font-size: 13.8pt; font-weight: 700; line-height: 1.4; margin: 18pt 0 8pt; padding-bottom: 4pt; border-bottom: 1px solid ${p.preBorder}; page-break-after: avoid; break-after: avoid; }
h3 { color: ${p.h3}; font-size: 11.8pt; font-weight: 700; line-height: 1.45; margin: 14pt 0 6pt; page-break-after: avoid; break-after: avoid; }
h4, h5, h6 { color: ${p.h3}; font-size: 10.8pt; font-weight: 700; line-height: 1.45; margin: 11pt 0 5pt; page-break-after: avoid; break-after: avoid; }
p { margin: 0 0 8pt; }
ol, ul { margin: 0 0 8pt; padding-left: 18pt; }
li { margin: 0 0 4.5pt; }
li::marker { color: ${p.muted}; }
li p { margin: 0 0 4pt; }
li p:last-child { margin-bottom: 0; }
li ol, li ul { margin: 4pt 0 2pt; }
ul.task-list { list-style: none; padding-left: 4pt; }
li.task { display: flex; align-items: flex-start; gap: 6pt; }
.chk { color: ${p.muted}; font-size: 10.5pt; line-height: 1.65; flex-shrink: 0; }
.chk.done { color: ${p.ok}; }
.task-body { flex: 1; min-width: 0; }
strong { color: ${p.strong}; font-weight: 700; }
em { font-style: italic; }
del { color: ${p.muted}; text-decoration: line-through; }
a.lnk, .lnk { color: ${p.link}; text-decoration: none; }
code { font-family: "Noto Sans Mono CJK SC", "DejaVu Sans Mono", monospace; font-size: 9.2pt; background: ${p.codeBg}; color: ${p.codeText}; border-radius: 3px; padding: 0.8pt 4pt; }
.code-wrap { background: ${p.preBg}; border: 1px solid ${p.preBorder}; border-radius: 6px; margin: 0 0 9pt; overflow: hidden; }
.code-wrap.keep { page-break-inside: avoid; break-inside: avoid; }
.code-lang { background: ${p.surface}; color: ${p.muted}; font-family: "Noto Sans Mono CJK SC", "DejaVu Sans Mono", monospace; font-size: 8.2pt; padding: 3pt 10pt; border-bottom: 1px solid ${p.preBorder}; }
pre { margin: 0; padding: 8pt 10pt; background: transparent; }
pre code { background: none; padding: 0; font-size: 8.8pt; line-height: 1.55; white-space: pre-wrap; word-break: break-word; display: block; color: ${p.codeText}; }
hr { border: none; border-top: 1px solid ${p.preBorder}; margin: 14pt 0; }
table { border-collapse: collapse; width: 100%; margin: 0 0 10pt; font-size: 9.6pt; }
thead { display: table-header-group; }
tr { page-break-inside: avoid; break-inside: avoid; }
th, td { border: 1px solid ${p.tableBorder}; padding: 5pt 8pt; text-align: left; vertical-align: top; word-break: break-word; }
th { background: ${p.surface}; color: ${p.title}; font-weight: 700; }
blockquote { border-left: 3px solid ${p.quoteBorder}; background: ${p.surface}; margin: 0 0 9pt; padding: 6pt 11pt; border-radius: 0 5px 5px 0; color: ${p.quoteText}; }
blockquote p:last-child { margin-bottom: 0; }
.fig { background: ${p.figBg}; border: 1px solid ${p.preBorder}; border-radius: 6px; padding: 6pt; margin: 0 0 9pt; page-break-inside: avoid; break-inside: avoid; text-align: center; }
.fig img { max-width: 100%; height: auto; }
.inline-img { max-width: 100%; height: auto; vertical-align: middle; border-radius: 4px; }
.cap { color: ${p.figCaption}; font-size: 9pt; margin-top: 4pt; line-height: 1.5; }
p.cap { color: ${p.muted}; }
""".trimIndent()

    fun buildDocumentHtml(md: String, baseDir: File?, palette: QuizExport.ExportPalette, title: String = ""): String {
        val body = renderMarkdownHtml(md, baseDir, palette)
        val titleTag = if (title.isNotBlank()) "<title>${escapeHtml(title)}</title>" else ""
        return "<!DOCTYPE html>\n<html lang=\"zh-CN\"><head><meta charset=\"utf-8\">$titleTag<style>${css(palette)}</style></head>\n" +
            "<body><div class=\"doc\">$body</div></body></html>"
    }
}
