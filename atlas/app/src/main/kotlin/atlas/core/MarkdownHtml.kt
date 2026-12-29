package atlas.core

/**
 * Markdown 中不可见 HTML 元素（空锚点 `<a id="..."></a>` / `<a name="..."></a>` 与 HTML 注释 `<!-- ... -->`）
 * 的统一识别与过滤规则。
 *
 * 桌面与 Android 端共享，仅依赖 Kotlin 标准库；渲染层与 PDF 导出层共用同一语义，
 * 避免正文或导出的 PDF 中把跨文档跳转锚点、来源注释直接当作普通文本渲染出来。
 */
object MarkdownHtml {
    private val emptyAnchorLinePattern = Regex(
        """^\s*<a\s+(?:(?:id|name)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s"'=<>`]+)\s*)+(?:/>\s*|>\s*</a>\s*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val inlineEmptyAnchorPattern = Regex(
        """<a\s+(?:(?:id|name)\s*=\s*(?:"[^"]*"|'[^']*'|[^\s"'=<>`]+)\s*)+(?:/>|>\s*</a>)""",
        RegexOption.IGNORE_CASE,
    )
    private val singleLineCommentPattern = Regex("""^\s*<!--.*?-->\s*$""")
    private val inlineCommentPattern = Regex("""<!--[\s\S]*?-->""")

    /** 独立一行的空 HTML 锚点，如 `<a id="q7"></a>`、`<a name="sec1"></a>`、`<a id="q7" />`。 */
    fun isEmptyAnchorLine(line: String): Boolean = emptyAnchorLinePattern.matches(line)

    /** 独立一行的单行 HTML 注释，如 `<!-- 来源：... -->`。 */
    fun isSingleLineComment(line: String): Boolean = singleLineCommentPattern.matches(line)

    /** 独立一行的不可见 HTML（空锚点或单行注释）。 */
    fun isInvisibleHtmlLine(line: String): Boolean =
        isEmptyAnchorLine(line) || isSingleLineComment(line)

    /**
     * 计算应被渲染器跳过的行掩码（保持原文行号下标不变，便于 diff 脏行着色对齐）。
     *
     * 规则：
     * 1. 围栏代码块（``` / ~~~）内的任何内容一律保留；
     * 2. 隐藏独立空锚点、单行与多行 HTML 注释（未闭合的 `<!--` 不吞掉后文）；
     * 3. 仅在确实隐藏了 HTML 行时，一并收拢因隐藏它们而产生的首尾多余空行或双空行。
     */
    fun hiddenLineMask(lines: List<String>): BooleanArray {
        val n = lines.size
        if (n == 0) return BooleanArray(0)
        val removedHtml = BooleanArray(n)
        var hasRemoved = false
        var fenceChar: Char? = null
        var fenceLen = 0
        var i = 0
        while (i < n) {
            val trimmed = lines[i].trimStart()
            if (fenceChar != null) {
                val closeLen = trimmed.takeWhile { it == fenceChar }.length
                if (closeLen >= fenceLen && trimmed.drop(closeLen).isBlank()) {
                    fenceChar = null
                    fenceLen = 0
                }
                i++
                continue
            }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fenceChar = trimmed[0]
                fenceLen = trimmed.takeWhile { it == fenceChar }.length
                i++
                continue
            }
            if (isInvisibleHtmlLine(lines[i])) {
                removedHtml[i] = true
                hasRemoved = true
                i++
                continue
            }
            if (trimmed.startsWith("<!--") && !trimmed.contains("-->")) {
                var end = i + 1
                while (end < n && !lines[end].contains("-->")) end++
                if (end < n && lines[end].substringAfter("-->").isBlank()) {
                    for (k in i..end) removedHtml[k] = true
                    hasRemoved = true
                    i = end + 1
                    continue
                }
            }
            i++
        }
        if (!hasRemoved) return removedHtml

        val hidden = removedHtml.copyOf()
        val firstVisible: Int = (0 until n).firstOrNull { !removedHtml[it] && lines[it].isNotBlank() } ?: run {
            hidden.fill(true)
            return hidden
        }
        val lastVisible = (n - 1 downTo 0).first { !removedHtml[it] && lines[it].isNotBlank() }

        // 隐藏行导致的文首/文尾多余空行
        if ((0 until firstVisible).any { removedHtml[it] }) {
            for (k in 0 until firstVisible) if (lines[k].isBlank()) hidden[k] = true
        }
        if (((lastVisible + 1) until n).any { removedHtml[it] }) {
            for (k in (lastVisible + 1) until n) if (lines[k].isBlank()) hidden[k] = true
        }

        // 两段可见内容之间若夹了被隐藏的 HTML 行，最多保留一个空行用于段落分隔
        var cursor = firstVisible
        while (cursor < lastVisible) {
            var nextVisible = cursor + 1
            while (nextVisible <= lastVisible && (removedHtml[nextVisible] || lines[nextVisible].isBlank())) {
                nextVisible++
            }
            if ((cursor + 1 until nextVisible).any { removedHtml[it] }) {
                var keptBlank = false
                for (k in (cursor + 1) until nextVisible) {
                    if (lines[k].isBlank()) {
                        if (keptBlank) hidden[k] = true else keptBlank = true
                    }
                }
            }
            cursor = nextVisible
        }
        return hidden
    }

    /**
     * 若 [text] 在 [start] 处以行内不可见 HTML（空锚点或注释）开头，返回其字符长度，否则返回 0。
     */
    fun inlineInvisibleLength(text: String, start: Int): Int {
        if (start !in text.indices || text[start] != '<') return 0
        if (text.startsWith("<!--", start)) {
            val match = inlineCommentPattern.find(text, start)
            if (match != null && match.range.first == start) return match.value.length
        } else if (text.startsWith("<a", start, ignoreCase = true)) {
            val match = inlineEmptyAnchorPattern.find(text, start)
            if (match != null && match.range.first == start) return match.value.length
        }
        return 0
    }

    /** 移除行内代码（反引号）之外的行内空锚点与 HTML 注释。 */
    fun stripInlineInvisibleOutsideCode(text: String): String {
        if ('<' !in text) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > 0) {
                        sb.append(text, i, end + 1)
                        i = end + 1
                    } else {
                        sb.append('`')
                        i++
                    }
                }
                '<' -> {
                    val skip = inlineInvisibleLength(text, i)
                    if (skip > 0) {
                        i += skip
                    } else {
                        sb.append('<')
                        i++
                    }
                }
                else -> {
                    sb.append(text[i])
                    i++
                }
            }
        }
        return sb.toString()
    }
}
