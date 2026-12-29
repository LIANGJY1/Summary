package atlas.core

/**
 * 同源题目文档协议的首期解析器。
 *
 * 一份 Markdown 文档可以包含多道题：合法的 Q 标记是题目起点，直到下一个 Q
 * 标记或文件结尾的全部 Markdown 都是答案。当前只开放一个真实文档，避免在协议
 * 尚未稳定时误读整个知识库。
 */
/**
 * 同源题目的完成状态。状态编码在 Q 行题面的方括号前缀里，例如
 * `**Q1: [done] Android 中的 Sandbox 怎么理解？**`。状态随源文档走 git，
 * agent 也能直接改；缺省即 [TODO]，因此未标注的旧文档无需迁移。
 */
enum class QuestionStatus(val key: String) {
    TODO("todo"),
    LEARNING("learning"),
    DONE("done");

    /** 写回 Q 行时的前缀；默认态不写标记，避免给既有文档制造无谓 diff。 */
    fun markerPrefix(): String = if (this == DEFAULT) "" else "[$key] "

    companion object {
        val DEFAULT = TODO

        /** 只认已知状态键：题面里出现 `[1]`、`[注意]` 这类方括号时必须原样保留。 */
        fun fromKey(raw: String): QuestionStatus? =
            values().firstOrNull { it.key.equals(raw.trim(), ignoreCase = true) }
    }
}

object SourceQuestions {
    const val TARGET_PATH = "knowledge-base/04-language/kotlin/01-语法基础.md"
    val DEFAULT_SUPPORTED_PATHS = listOf(TARGET_PATH)

    data class Entry(
        val sourcePath: String,
        val number: Int,
        val question: String,
        val answer: String,
        val startOffset: Int,
        val endOffset: Int,
        val answerStartOffset: Int,
        val document: String,
        val status: QuestionStatus = QuestionStatus.DEFAULT,
        val tags: List<String> = emptyList(),
    ) {
        /** id 只由题号与题面决定：状态和标签是展示元数据，不改变题目身份。 */
        val id: String get() = "$sourcePath#Q$number:${Md.md5(question)}"
    }

    data class SectionHeading(
        val sourcePath: String,
        val title: String,
        val startOffset: Int,
        val endOffset: Int,
    )

    data class Draft(
        val question: String,
        val answer: String,
        val number: Int? = null,
        val status: QuestionStatus = QuestionStatus.DEFAULT,
        val tags: List<String> = emptyList(),
    )

    private data class Marker(
        val number: Int,
        val question: String,
        val status: QuestionStatus,
        val tags: List<String>,
        val start: Int,
        val lineEnd: Int,
    )
    private data class SectionMarker(val title: String, val start: Int, val lineEnd: Int)

    private val boldPattern = Regex("^\\s*\\*\\*Q(\\d+)\\s*[:：]\\s*(.*?)\\*\\*\\s*$")
    private val headingPattern = Regex("^\\s*#{1,6}\\s*Q(\\d+)\\s*[:：]\\s*(.*?)\\s*$")
    private val plainPattern = Regex("^\\s*Q(\\d+)\\s*[:：]\\s*(.*?)\\s*$")
    // 允许 Markdown 标题前缀（"## 第 2 章 …" / "## 第1节　…"）：知识库文档的节标题常带 ## 与全角空格 \u3000，
    // JVM 正则 \s 不匹配 \u3000，不兼容全角空格会导致节标题既不出分隔行、也不作为答案边界而被上一题答案吞掉；
    // 同时排除一级标题 #（如 "# 第 2 章　Soong" 是文档总标题，已在页头展示，不应作为重复的节分隔行）。
    private val sectionPattern = Regex(
        "^[\\s\\u3000]*(?:#{2,6}[\\s\\u3000]+)?第[\\s\\u3000]*[0-9一二三四五六七八九十百零两]+[\\s\\u3000]*[章节][\\s\\u3000]+(.+?)[\\s\\u3000]*$",
    )
    private val statusPrefixPattern = Regex("^\\[([A-Za-z][A-Za-z0-9_-]*)\\]\\s*")
    private val tagsPrefixPattern = Regex("^\\[tags:([^\\]\\r\\n]*)\\]\\s*", RegexOption.IGNORE_CASE)

    /** 标签只存 Q 行元信息，过滤会破坏方括号标记的字符。 */
    fun normalizeTags(tags: List<String>): List<String> = QuestionTags.normalize(tags)
        .map { it.replace(Regex("[\\[\\]\\r\\n]"), "").trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    fun isSupportedPath(path: String, supportedPaths: List<String> = DEFAULT_SUPPORTED_PATHS): Boolean {
        val normalized = path.replace('\\', '/').trimStart('/')
        return supportedPaths.any { configuredPath ->
            val configured = configuredPath.replace('\\', '/').trim('/')
            if (configured.isBlank()) return@any false
            val shortPath = configured.removePrefix("knowledge-base/")
            val directoryRule = configuredPath.replace('\\', '/').trim().endsWith('/')
            if (directoryRule) {
                normalized == configured || normalized.startsWith("$configured/") && normalized.endsWith(".md")
            } else {
                normalized == configured || normalized == shortPath ||
                    normalized.endsWith("/$configured") || normalized.endsWith("/$shortPath")
            }
        }
    }

    /** 只保留配置的单个 Markdown 文档或目录规则命中的文档。 */
    fun supportedDocuments(documents: Iterable<String>, supportedPaths: List<String> = DEFAULT_SUPPORTED_PATHS): List<String> =
        documents.filter { isSupportedPath(it, supportedPaths) }.distinct().sorted()

    /**
     * 题库树额外展示题目源目录中的 README：目录规则递归覆盖其下文档；精确文件规则只关联同目录 README。
     */
    fun supportedReadmeDocuments(
        documents: Iterable<String>,
        supportedPaths: List<String> = DEFAULT_SUPPORTED_PATHS,
    ): List<String> {
        val readmes = documents.filter { it.substringAfterLast('/').equals("README.md", ignoreCase = true) }
        return readmes.filter { readme ->
            isSupportedPath(readme, supportedPaths) || supportedPaths.any { configuredPath ->
                val configured = configuredPath.replace('\\', '/').trim('/')
                val isDirectoryRule = configuredPath.replace('\\', '/').trim().endsWith('/')
                if (configured.isBlank() || isDirectoryRule) return@any false
                val configParent = configured.removePrefix("knowledge-base/").substringBeforeLast('/', "")
                val readmeParent = readme.replace('\\', '/').trim('/').removePrefix("knowledge-base/")
                    .substringBeforeLast('/', "")
                configParent == readmeParent
            }
        }.distinct().sorted()
    }

    fun parse(sourcePath: String, document: String, supportedPaths: List<String> = DEFAULT_SUPPORTED_PATHS): List<Entry> {
        if (!isSupportedPath(sourcePath, supportedPaths)) return emptyList()
        val markers = ArrayList<Marker>()
        val sections = sectionMarkers(document)
        var offset = 0
        var fenced = false
        document.split("\n").forEach { line ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fenced = !fenced
            } else if (!fenced) {
                marker(line, offset)?.let { markers += it }
            }
            offset += line.length + 1
        }

        return markers.mapIndexed { index, marker ->
            val nextQuestion = markers.getOrNull(index + 1)?.start ?: document.length
            val nextSection = sections.firstOrNull { it.start > marker.start }?.start ?: document.length
            val rawEnd = minOf(nextQuestion, nextSection)
            // 下一题或下一节紧邻上方的 `<a id="q7"></a>` 锚点属于后方目标，不得被上一题答案吞入。
            val end = leadingAnchorStart(document, rawEnd, marker.lineEnd)
            Entry(
                sourcePath = sourcePath,
                number = marker.number,
                question = marker.question.trim(),
                answer = document.substring(marker.lineEnd, end).trim(),
                startOffset = marker.start,
                endOffset = end,
                answerStartOffset = marker.lineEnd,
                document = document,
                status = marker.status,
                tags = marker.tags,
            )
        }
    }

    /** 扫描整棵知识库目录树中的 Markdown 文档，收集其中的 Q 题目。 */
    fun parseAll(documents: Iterable<Pair<String, String>>): List<Entry> = buildList {
        documents.forEach { (path, document) ->
            addAll(parse(path, document, listOf(path)))
        }
    }

    /** 解析批量新建输入：每个非空行就是一道题目，答案统一留空。 */
    fun parseBatch(text: String): List<Draft> {
        return text.replace("\r\n", "\n")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { line ->
                val question = line
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .removePrefix("• ")
                    .replace(Regex("^\\d+[.、)]\\s*"), "")
                    .trim()
                Draft(question, "")
            }
            .filter { it.question.isNotBlank() }
            .toList()
    }

    /** 追加新题目并从现有最大题号之后连续编号。 */
    fun append(document: String, drafts: List<Draft>): String {
        require(drafts.isNotEmpty()) { "至少需要一道题目" }
        require(drafts.all { it.question.isNotBlank() }) { "题目不能为空" }
        val existingNumbers = Regex("(?:^|\\n)\\s*(?:\\*\\*)?Q(\\d+)\\s*[:：]").findAll(document)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toSet()
        val explicitNumbers = drafts.mapNotNull { it.number }
        require(explicitNumbers.all { it > 0 }) { "题目序号必须是正整数" }
        require(explicitNumbers.size == explicitNumbers.toSet().size) { "题目序号不能重复" }
        require(explicitNumbers.none { it in existingNumbers }) { "题目序号已存在" }
        val usedNumbers = existingNumbers.toMutableSet()
        usedNumbers.addAll(explicitNumbers)
        var nextNumber = (existingNumbers.maxOrNull() ?: 0) + 1
        val blocks = drafts.map { draft ->
            val number = draft.number ?: run {
                while (nextNumber in usedNumbers) nextNumber++
                nextNumber++
                nextNumber - 1
            }
            usedNumbers += number
            val tagList = normalizeTags(draft.tags)
            val tagPrefix = if (tagList.isEmpty()) "" else "[tags:${tagList.joinToString(",")}] "
            val block = "**Q$number: ${draft.status.markerPrefix()}$tagPrefix${draft.question.trim()}**\n\n${draft.answer.trim()}"
            block
        }
        val prefix = if (document.isBlank()) "" else "\n\n"
        return document.trimEnd() + prefix + blocks.joinToString("\n\n") + "\n"
    }

    /** 在指定题号的位置插入一道题，原题及后续题目向后顺延并重新编号。 */
    fun insertAtNumber(document: String, draft: Draft, number: Int): String {
        require(draft.question.isNotBlank()) { "题目不能为空" }
        require(number > 0) { "题目序号必须是正整数" }
        val markerPath = "__insert-question__"
        val entries = parse(markerPath, document, listOf(markerPath)).sortedBy { it.startOffset }
        if (entries.isEmpty()) {
            return "**Q1: ${draft.question.trim()}**\n\n${draft.answer.trim()}\n"
        }
        val gaps = entries.zipWithNext().map { (left, right) -> document.substring(left.endOffset, right.startOffset) }
        require(gaps.all { it.isBlank() }) { "题目之间存在章节内容，无法在此位置插入" }

        val insertionIndex = (number - 1).coerceIn(0, entries.size)
        val blocks = entries.mapIndexed { index, entry ->
            val shiftedNumber = index + 1 + if (index >= insertionIndex) 1 else 0
            numberedBlock(document, entry, shiftedNumber)
        }.toMutableList()
        blocks.add(insertionIndex, "**Q${insertionIndex + 1}: ${draft.question.trim()}**\n\n${draft.answer.trim()}")
        val start = entries.first().startOffset
        val end = entries.last().endOffset
        val separator = gaps.firstOrNull()?.takeIf { it.isNotBlank() } ?: "\n\n"
        return document.substring(0, start) + blocks.joinToString(separator) + document.substring(end)
    }

    /**
     * 在同一份源文档中移动完整题目块。跨过的题目间隙若包含章节标题或说明文字则拒绝移动，
     * 避免把章节归属或注释拆乱；同一章节内且间隙仅含空白或空 HTML 锚点（`<a id="qN"></a>`）
     * 时允许重排，并原样保留原位锚点与文档其余章节。
     */
    fun reorderEntries(document: String, entries: List<Entry>, fromIndex: Int, toIndex: Int): String? {
        if (entries.isEmpty() || fromIndex !in entries.indices || toIndex !in entries.indices) return null
        if (fromIndex == toIndex) return document
        return reorderEntries(document, entries, listOf(fromIndex), toIndex)
    }

    /** 将一段连续题目作为整体移动；[toIndex] 是移除该段后，新段在剩余列表中的插入位置。 */
    fun reorderEntries(document: String, entries: List<Entry>, fromIndices: List<Int>, toIndex: Int): String? {
        if (entries.isEmpty() || fromIndices.isEmpty() || fromIndices.any { it !in entries.indices }) return null
        val orderedIndices = fromIndices.distinct().sorted()
        if (orderedIndices.size != fromIndices.size || orderedIndices.zipWithNext().any { (a, b) -> b != a + 1 }) return null
        if (entries.any { it.document != document }) return null

        val ordered = entries.sortedBy { it.startOffset }
        if (ordered != entries) return null
        if (ordered.zipWithNext().any { (left, right) -> left.endOffset > right.startOffset }) return null

        val moved = entries.toMutableList()
        val block = orderedIndices.map { moved[it] }
        orderedIndices.asReversed().forEach(moved::removeAt)
        if (toIndex !in 0..moved.size) return null
        moved.addAll(toIndex, block)
        if (moved == entries) return document

        val firstChanged = ordered.indices.first { moved[it] != entries[it] }
        val lastChanged = ordered.indices.last { moved[it] != entries[it] }
        val crossedGaps = (firstChanged until lastChanged).map { idx ->
            document.substring(ordered[idx].endOffset, ordered[idx + 1].startOffset)
        }
        if (crossedGaps.any { !isReorderableGap(it) }) return null

        val rawLast = document.substring(ordered[lastChanged].startOffset, ordered[lastChanged].endOffset)
        val tailWhitespace = rawLast.substring(rawLast.trimEnd().length)
        val rebuilt = buildString {
            for (index in firstChanged..lastChanged) {
                if (index > firstChanged) {
                    val gapText = crossedGaps[index - firstChanged - 1].trim()
                    if (gapText.isEmpty()) append("\n\n") else append("\n\n").append(gapText).append("\n\n")
                }
                append(numberedBlock(document, moved[index], index + 1).trimEnd())
            }
            append(tailWhitespace)
        }
        val start = ordered[firstChanged].startOffset
        val end = ordered[lastChanged].endOffset
        return document.substring(0, start) + rebuilt + document.substring(end)
    }

    private fun isReorderableGap(gap: String): Boolean =
        gap.lineSequence().all { it.isBlank() || MarkdownHtml.isEmptyAnchorLine(it) }

    /**
     * 从源文档删除一道题目：整块移除该 Q 区间（题面+答案），剩余题目按文档顺序
     * 连续重新编号，题目之外的章节内容原样保留。题目在当前文档中匹配不到（源文件
     * 已被外部修改）时返回 null，由调用方决定如何提示。
     */
    fun remove(document: String, entry: Entry): String? {
        val target = parse(entry.sourcePath, document, listOf(entry.sourcePath))
            .firstOrNull { it.id == entry.id } ?: return null
        val removeStart = leadingAnchorStart(document, target.startOffset)
        val prefix = document.substring(0, removeStart).trimEnd()
        val suffix = document.substring(target.endOffset)
        val removed = when {
            prefix.isEmpty() && suffix.isBlank() -> ""
            prefix.isEmpty() -> suffix
            suffix.isBlank() -> "$prefix\n"
            else -> "$prefix\n\n$suffix"
        }
        val remaining = parse(entry.sourcePath, removed, listOf(entry.sourcePath)).sortedBy { it.startOffset }
        if (remaining.isEmpty()) return removed
        val builder = StringBuilder()
        var cursor = 0
        remaining.forEachIndexed { index, item ->
            builder.append(removed, cursor, item.startOffset)
            builder.append(numberedBlock(removed, item, index + 1))
            cursor = item.endOffset
        }
        builder.append(removed, cursor, removed.length)
        return builder.toString()
    }

    /**
     * 从 [boundaryOffset] 向前跨越空行与紧邻其上的独立空 HTML 锚点（如 `<a id="q7"></a>`），
     * 返回首个连续锚点行的起始偏移；若边界上方没有锚点则原样返回 [boundaryOffset]。
     */
    private fun leadingAnchorStart(document: String, boundaryOffset: Int, minOffset: Int = 0): Int {
        val start = minOffset.coerceIn(0, document.length)
        var cursor = boundaryOffset.coerceIn(start, document.length)
        var anchorStart: Int? = null
        while (cursor > start) {
            var lineEnd = cursor
            if (lineEnd > start && document[lineEnd - 1] == '\n') lineEnd--
            if (lineEnd > start && document[lineEnd - 1] == '\r') lineEnd--
            var lineStart = lineEnd
            while (lineStart > start && document[lineStart - 1] != '\n') lineStart--
            val line = document.substring(lineStart, lineEnd)
            when {
                line.isBlank() -> cursor = lineStart
                MarkdownHtml.isEmptyAnchorLine(line) -> {
                    anchorStart = lineStart
                    cursor = lineStart
                }
                else -> break
            }
        }
        return anchorStart ?: boundaryOffset
    }

    private fun numberedBlock(document: String, entry: Entry, number: Int): String {
        val header = document.substring(entry.startOffset, entry.answerStartOffset)
        val renumberedHeader = header.replaceFirst("Q${entry.number}", "Q$number")
        return renumberedHeader + document.substring(entry.answerStartOffset, entry.endOffset)
    }

    fun parseSections(sourcePath: String, document: String, supportedPaths: List<String> = DEFAULT_SUPPORTED_PATHS): List<SectionHeading> {
        if (!isSupportedPath(sourcePath, supportedPaths)) return emptyList()
        return sectionMarkers(document).map {
            SectionHeading(sourcePath, it.title, it.start, it.lineEnd)
        }
    }

    private fun sectionMarkers(document: String): List<SectionMarker> {
        val sections = ArrayList<SectionMarker>()
        var offset = 0
        var fenced = false
        document.split("\n").forEach { line ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                fenced = !fenced
            } else if (!fenced) {
                sectionPattern.matchEntire(line)?.let { match ->
                    sections += SectionMarker(
                        title = match.groupValues[1].trim { it.isWhitespace() },
                        start = offset,
                        lineEnd = offset + line.length,
                    )
                }
            }
            offset += line.length + 1
        }
        return sections
    }

    private fun marker(line: String, offset: Int): Marker? {
        val match = listOf(boldPattern, headingPattern, plainPattern)
            .firstNotNullOfOrNull { it.matchEntire(line) }
            ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        var question = match.groupValues[2]
        var status = QuestionStatus.DEFAULT
        var hasStatus = false
        var tags = emptyList<String>()
        var hasTags = false
        repeat(2) {
            val statusPrefix = if (!hasStatus) statusPrefixPattern.find(question) else null
            val parsedStatus = statusPrefix?.let { QuestionStatus.fromKey(it.groupValues[1]) }
            if (parsedStatus != null) {
                status = parsedStatus
                hasStatus = true
                question = question.removeRange(statusPrefix.range)
            } else {
                val tagsPrefix = if (!hasTags) tagsPrefixPattern.find(question) else null
                if (tagsPrefix != null) {
                    tags = normalizeTags(listOf(tagsPrefix.groupValues[1]))
                    hasTags = true
                    question = question.removeRange(tagsPrefix.range)
                }
            }
        }
        return Marker(
            number = number,
            question = question,
            status = status,
            tags = tags,
            start = offset,
            lineEnd = offset + line.length,
        )
    }

    /** 只替换当前 Q 块，文档其余内容保持原样。 */
    fun replace(
        entry: Entry,
        question: String,
        answer: String,
        status: QuestionStatus = entry.status,
        tags: List<String> = entry.tags,
    ): String {
        require(question.isNotBlank()) { "题目不能为空" }
        val tagList = normalizeTags(tags)
        val tagPrefix = if (tagList.isEmpty()) "" else "[tags:${tagList.joinToString(",")}] "
        val rendered = "**Q${entry.number}: ${status.markerPrefix()}$tagPrefix${question.trim()}**\n\n${answer.trim()}"
        val suffix = if (entry.endOffset < entry.document.length) "\n\n" else ""
        return entry.document.substring(0, entry.startOffset) + rendered + suffix +
            entry.document.substring(entry.endOffset)
    }

    /** 只更新 Q 行上的状态元数据，保留答案正文、空行及 Q 行原有 Markdown 包装格式。 */
    fun updateStatus(entry: Entry, status: QuestionStatus): String {
        val header = entry.document.substring(entry.startOffset, entry.answerStartOffset)
        val match = listOf(boldPattern, headingPattern, plainPattern)
            .firstNotNullOfOrNull { it.matchEntire(header) }
            ?: return entry.document
        val contentRange = match.groups[2]?.range ?: return entry.document

        var content = match.groupValues[2]
        var hasStatus = false
        var hasTags = false
        var tagsPrefix: String? = null
        repeat(2) {
            val statusMatch = if (!hasStatus) statusPrefixPattern.find(content) else null
            val parsedStatus = statusMatch?.let { QuestionStatus.fromKey(it.groupValues[1]) }
            if (parsedStatus != null) {
                hasStatus = true
                content = content.removeRange(statusMatch.range)
            } else {
                val tagsMatch = if (!hasTags) tagsPrefixPattern.find(content) else null
                if (tagsMatch != null) {
                    hasTags = true
                    tagsPrefix = tagsMatch.value.trim()
                    content = content.removeRange(tagsMatch.range)
                }
            }
        }

        val updatedContent = buildString {
            append(status.markerPrefix())
            if (tagsPrefix != null) append(tagsPrefix).append(' ')
            append(content)
        }
        val updatedHeader = header.replaceRange(contentRange, updatedContent)
        return entry.document.substring(0, entry.startOffset) + updatedHeader +
            entry.document.substring(entry.answerStartOffset)
    }
}
