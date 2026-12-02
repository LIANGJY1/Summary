package atlas.core

import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * 卡片文件以 `##` 小节保存每张卡，元数据与 `- log:` 复习记录置于小节尾部。
 */
object MdStores {

    /** 原子写：临时文件 + rename */
    fun atomicWrite(file: File, content: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(content, Charsets.UTF_8)
        val ok = tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))
        if (ok) Log.d("原子写 ${file.name} ${content.length} 字")
        else Log.e("原子写失败（临时文件残留）：${file.absolutePath}")
    }

    /** 把一个小节文本切成 (正文行, 元数据 map, 日志行)。元数据区只认小节**尾部**的连续 `- key:` 行，
     *  防止正文中恰好出现同样格式的列表行被误吞（深度验证修复 #2）。 */
    data class Section(val title: String, val bodyLines: List<String>, val meta: Map<String, String>, val logs: List<String>) {
        fun meta(key: String) = meta[key] ?: ""
    }

    fun splitSections(file: File): List<String> {
        if (!file.isFile) return emptyList()
        val text = file.readText(Charsets.UTF_8)
        val out = ArrayList<String>()
        var buf = ArrayList<String>()
        var inFence = false
        for (line in text.lines()) {
            if (line.trimStart().startsWith("```")) inFence = !inFence
            if (!inFence && line.startsWith("## ")) {
                if (buf.isNotEmpty()) out.add(buf.joinToString("\n"))
                buf = ArrayList(listOf(line))
            } else buf.add(line)
        }
        if (buf.isNotEmpty()) out.add(buf.joinToString("\n"))
        return out.filter { it.startsWith("## ") }
    }

    private val META_KEYS = setOf("deck", "source", "fsrs", "id", "status", "ref", "tags", "suspended")

    private fun isMetaLine(l: String): Boolean {
        val t = l.trim()
        if (!t.startsWith("- ")) return false
        val body = t.removePrefix("- ")
        if (body.startsWith("log:") || body.startsWith("log：")) return true
        val k = body.substringBefore(':').trim().lowercase()
        return k in META_KEYS && body.contains(':')
    }

    fun parseSection(section: String): Section {
        val lines = section.lines()
        val title = lines.firstOrNull()?.removePrefix("## ")?.trim() ?: ""
        val content = lines.drop(1)
        // 从尾部向前收敛连续元数据区（可跨越空行），正文其余部分保持原样
        var end = content.size
        while (end > 0) {
            val t = content[end - 1].trim()
            if (t.isEmpty()) { end--; continue }
            if (isMetaLine(content[end - 1])) { end--; continue }
            break
        }
        val body = ArrayList(content.subList(0, end))
        val meta = LinkedHashMap<String, String>()
        val logs = ArrayList<String>()
        for (i in end until content.size) {
            val t = content[i].trim()
            if (t.isEmpty()) continue
            if (t.startsWith("- log:") || t.startsWith("- log：")) { logs.add(t.substringAfter(':').trim()); continue }
            if (t.startsWith("- ") && t.contains(':')) {
                meta[t.removePrefix("- ").substringBefore(':').trim().lowercase()] = t.substringAfter(':').trim()
            }
        }
        while (body.isNotEmpty() && body.last().isBlank()) body.removeAt(body.size - 1)
        return Section(title, body, meta, logs)
    }

    fun renderSection(title: String, bodyLines: List<String>, meta: LinkedHashMap<String, String>, logs: List<String>): String {
        val sb = StringBuilder()
        sb.append("## ").append(title).append("\n\n")
        bodyLines.forEach { sb.append(it).append("\n") }
        if (bodyLines.isNotEmpty()) sb.append("\n")
        meta.forEach { (k, v) -> sb.append("- ").append(k).append(": ").append(v).append("\n") }
        logs.forEach { sb.append("- log: ").append(it).append("\n") }
        return sb.toString().trimEnd('\n')
    }

    fun renderFile(header: String, sections: List<String>): String {
        val sb = StringBuilder("# ").append(header).append("\n\n")
        sb.append("> 本文件由 Atlas 维护，人可直接编辑；以文件内容为准。请保留 `- key: value` 元数据行格式。\n\n")
        sections.forEach { sb.append(it).append("\n\n") }
        return sb.toString()
    }

    // ---------- Card ----------
    data class CardEntry(
        val id: String, val front: String, val back: String, val deck: String,
        val source: String, val fsrsJson: String, val logs: List<String>,
        val suspended: Boolean = false,
    )

    fun loadCards(f: File): List<CardEntry> = splitSections(f).mapNotNull { s ->
        val sec = parseSection(s)
        val id = sec.meta("id").ifBlank { Md.md5(sec.title) }
        if (sec.title.isBlank()) return@mapNotNull null
        CardEntry(
            id = id,
            front = sec.title,
            back = sec.bodyLines.joinToString("\n").trim(),
            deck = sec.meta("deck").ifBlank { "默认" },
            source = sec.meta("source").ifBlank { "手动" },
            fsrsJson = sec.meta("fsrs"),
            logs = sec.logs,
            suspended = sec.meta("suspended").equals("true", ignoreCase = true),
        )
    }

    fun saveCards(f: File, cards: List<CardEntry>) {
        val secs = cards.map { c ->
            val meta = linkedMapOf(
                "deck" to c.deck, "source" to c.source, "id" to c.id, "fsrs" to c.fsrsJson,
                "suspended" to if (c.suspended) "true" else "",
            ).filterValues { it.isNotEmpty() }
            renderSection(c.front, c.back.lines(), meta as LinkedHashMap<String, String>, c.logs)
        }
        atomicWrite(f, renderFile("Atlas 卡库（cards）", secs))
    }

    fun now(): String = DateTimeFormatter.ISO_INSTANT.format(Instant.now()).substring(0, 16).replace("T", " ")
}
