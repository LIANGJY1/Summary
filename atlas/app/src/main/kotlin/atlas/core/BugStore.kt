package atlas.core

import java.io.File
import java.time.LocalDate

/**
 * Bug 跟踪页读写：<库根>/atlas/bugs.md（PRD FR-I1）。
 * 每个 bug 一个 `## <编号> <标题>` 小节；元数据行 `- 状态：`/`- ONES：`/`- 添加：` 只在小节开头识别，
 * 其后全部文本 = 自由笔记（Markdown 原文，保存不重排、界面不渲染）。
 * 只有 `## <编号>`（编号=字母串-数字，如 SIR-9768）的小节才算记录，笔记里粘贴的 # 标题不拆散记录。
 * 人可手改，文件为准；读-改-写全文件原子替换（与 MdStores 同源）。首个记录前的散文写回不保留。
 */
enum class BugStatus(val label: String) {
    TRACKING("跟踪中"), RESOLVED("已解决"), DIGESTED("已消化");

    companion object {
        fun ofLabel(label: String): BugStatus = values().firstOrNull { it.label == label } ?: TRACKING
    }
}

data class BugRecord(
    val id: String,
    val title: String,
    val link: String = "",
    val status: BugStatus = BugStatus.TRACKING,
    val added: LocalDate? = null,
    val note: String = "",
)

data class BugBoard(val bugs: List<BugRecord> = emptyList())

object BugStore {

    private val headingPattern = Regex("^##\\s+([A-Za-z][A-Za-z0-9]*-\\d+)\\s*(.*)$")
    private val statusLine = Regex("^-\\s*状态：\\s*(.*)$")
    private val linkLine = Regex("^-\\s*ONES：\\s*(.*)$")
    private val addedLine = Regex("^-\\s*添加：\\s*(.*)$")
    // 只收 RFC3986 合法字符：中文逗号/句号等紧跟链接时不被吞进 URL
    private val urlPattern = Regex("https?://[A-Za-z0-9\\-._~:/?#@!$&'()*+,;=%\\[\\]]+")
    private val issueIdPattern = Regex("/issue/([A-Za-z][A-Za-z0-9]*-\\d+)")
    private val leadingIdPattern = Regex("^([A-Za-z][A-Za-z0-9]*-\\d+)\\b")

    fun parse(md: String): BugBoard {
        val bugs = ArrayList<BugRecord>()
        var id: String? = null
        var title = ""
        var link = ""
        var status = BugStatus.TRACKING
        var added: LocalDate? = null
        val note = ArrayList<String>()
        var metaDone = false
        fun flush() {
            val cur = id ?: return
            bugs.add(BugRecord(cur, title, link, status, added, note.joinToString("\n").trim()))
            id = null; title = ""; link = ""; status = BugStatus.TRACKING; added = null
            note.clear(); metaDone = false
        }
        for (raw in md.lines()) {
            val line = raw.trim()
            val h = headingPattern.matchEntire(line)
            if (h != null) {
                flush()
                id = h.groupValues[1]
                title = h.groupValues[2].trim()
                continue
            }
            if (id == null) continue
            if (!metaDone) {
                val s = statusLine.matchEntire(line)
                val l = linkLine.matchEntire(line)
                val a = addedLine.matchEntire(line)
                when {
                    s != null -> { status = BugStatus.ofLabel(s.groupValues[1].trim()); continue }
                    l != null -> { link = l.groupValues[1].trim(); continue }
                    a != null -> { added = runCatching { LocalDate.parse(a.groupValues[1].trim()) }.getOrNull(); continue }
                    line.isEmpty() -> continue
                    else -> metaDone = true
                }
            }
            note.add(raw)
        }
        flush()
        return BugBoard(bugs.toList())
    }

    fun render(board: BugBoard): String {
        val sb = StringBuilder("# Bug 跟踪\n\n")
        board.bugs.forEach { b ->
            sb.append("## ").append(b.id)
            if (b.title.isNotEmpty()) sb.append(' ').append(b.title)
            sb.append('\n')
            sb.append("- 状态：").append(b.status.label).append('\n')
            if (b.link.isNotEmpty()) sb.append("- ONES：").append(b.link).append('\n')
            b.added?.let { sb.append("- 添加：").append(it).append('\n') }
            if (b.note.isNotEmpty()) sb.append('\n').append(b.note).append('\n')
            sb.append('\n')
        }
        return sb.toString()
    }

    fun load(f: File): BugBoard = if (f.isFile) parse(f.readText(Charsets.UTF_8)) else BugBoard()

    fun save(f: File, board: BugBoard) = MdStores.atomicWrite(f, render(board))

    /** 粘贴解析：链接取 http(s) 串，编号优先取链接 /issue/<ID>，回退文本行首编号；无链接返回 null。 */
    fun parsePaste(text: String): BugRecord? {
        val url = urlPattern.find(text)?.value?.trimEnd('，', '。', ',', ';', '；', ')', '）', ']', '】') ?: return null
        val id = issueIdPattern.find(url)?.groupValues?.get(1)
            ?: leadingIdPattern.find(text.trim())?.groupValues?.get(1)
            ?: return null
        val title = text.lines()
            .joinToString(" ") { it.replace(url, "").trim() }
            .trim()
            .removePrefix(id)
            .trim()
        return BugRecord(id = id, title = title.ifEmpty { id }, link = url)
    }

    fun indexOfId(board: BugBoard, id: String): Int = board.bugs.indexOfFirst { it.id == id }

    /** 展示序：状态序（跟踪中→已解决→已消化），同状态添加日期倒序（无日期最后），再按文件序倒序稳定。 */
    fun displayOrder(bugs: List<BugRecord>): List<Int> =
        bugs.withIndex()
            .sortedWith(
                compareBy<IndexedValue<BugRecord>> { it.value.status.ordinal }
                    .thenByDescending { it.value.added ?: LocalDate.MIN }
                    .thenByDescending { it.index },
            )
            .map { it.index }

    fun counts(bugs: List<BugRecord>): Map<BugStatus, Int> =
        BugStatus.values().associateWith { s -> bugs.count { it.status == s } }

    // ---------- 纯变换：UI 经 AppStore.updateBugs 调用，返回新快照 ----------
    // 越界索引一律原样返回，不抛异常。

    fun addBug(board: BugBoard, record: BugRecord, today: LocalDate): BugBoard =
        board.copy(bugs = board.bugs + record.copy(added = record.added ?: today))

    fun updateBug(board: BugBoard, index: Int, record: BugRecord): BugBoard {
        if (index !in board.bugs.indices) return board
        return board.copy(bugs = board.bugs.toMutableList().also { it[index] = record })
    }

    fun removeBug(board: BugBoard, index: Int): BugBoard {
        if (index !in board.bugs.indices) return board
        return board.copy(bugs = board.bugs.filterIndexed { i, _ -> i != index })
    }

    fun setStatus(board: BugBoard, index: Int, status: BugStatus): BugBoard {
        val b = board.bugs.getOrNull(index) ?: return board
        return updateBug(board, index, b.copy(status = status))
    }

    fun setNote(board: BugBoard, index: Int, note: String): BugBoard {
        val b = board.bugs.getOrNull(index) ?: return board
        return updateBug(board, index, b.copy(note = note))
    }
}
