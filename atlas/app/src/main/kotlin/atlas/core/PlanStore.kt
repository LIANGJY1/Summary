package atlas.core

import java.io.File
import java.time.LocalDate

/**
 * 计划 Todo 页的读写：<库根>/atlas/plan.md（PRD FR-H1）。
 * 原生 Markdown task list：`## 组名` = 分组，`- [ ]/[x]` = 任务，首个 `##` 之前的任务 = 未分组；
 * 截止日期以行尾 HTML 注释 `<!-- due: 2026-12-13 -->` 存放（任何 md 渲染器都不可见，不污染正文）；
 * 人可手改，文件为准（读-改-写全文件原子替换，与 MdStores 同源）。
 * 严格格式：不识别的行（散文、表格等）写回时不保留；行尾其他 HTML 注释（如旧版 hours）读时剥离。
 */
data class PlanTask(val text: String, val done: Boolean = false, val due: LocalDate? = null)

data class PlanGroup(val name: String, val tasks: List<PlanTask> = emptyList())

data class PlanBoard(val groups: List<PlanGroup> = emptyList(), val loose: List<PlanTask> = emptyList()) {
    val allTasks: List<PlanTask> get() = loose + groups.flatMap { it.tasks }
}

/** 截止紧迫度：逾期/今天/7 天内/更晚；已完成任务不参与紧迫度着色。 */
enum class DueUrgency { OVERDUE, TODAY, SOON, LATER }

/** 计划页汇总：任务计数与逾期/临近截止计数，进度条与摘要卡共用。 */
data class PlanProgress(val total: Int, val done: Int, val overdue: Int, val dueSoon: Int) {
    val fraction: Float get() = if (total == 0) 0f else done.toFloat() / total
    val complete: Boolean get() = total > 0 && done == total
}

object PlanStore {

    private val taskPattern = Regex("^[-*]\\s+\\[([ xX])]\\s+(.*)$")
    private val commentPattern = Regex("<!--.*-->\\s*$")
    private val duePattern = Regex("due:\\s*(\\d{4}-\\d{2}-\\d{2})")

    fun parse(md: String): PlanBoard {
        val loose = ArrayList<PlanTask>()
        val groups = ArrayList<Pair<String, ArrayList<PlanTask>>>()
        for (raw in md.lines()) {
            val line = raw.trim()
            if (line.startsWith("## ")) {
                val name = line.removePrefix("## ").trim()
                if (name.isNotEmpty()) groups.add(name to ArrayList())
                continue
            }
            val m = taskPattern.matchEntire(line) ?: continue
            var text = m.groupValues[2].trim()
            var due: LocalDate? = null
            val cm = commentPattern.find(text)
            if (cm != null) {
                due = duePattern.find(cm.value)?.groupValues?.get(1)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                text = text.removeRange(cm.range).trim()
            }
            if (text.isEmpty()) continue
            val task = PlanTask(text, m.groupValues[1].equals("x", ignoreCase = true), due)
            if (groups.isEmpty()) loose.add(task) else groups.last().second.add(task)
        }
        return PlanBoard(groups.map { (name, tasks) -> PlanGroup(name, tasks.toList()) }, loose.toList())
    }

    fun render(board: PlanBoard): String {
        val sb = StringBuilder("# 计划\n\n")
        board.loose.forEach { sb.append(renderTask(it)).append('\n') }
        if (board.loose.isNotEmpty()) sb.append('\n')
        board.groups.forEach { g ->
            sb.append("## ").append(g.name).append('\n')
            g.tasks.forEach { sb.append(renderTask(it)).append('\n') }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun renderTask(t: PlanTask): String {
        val mark = if (t.done) "x" else " "
        val due = t.due?.let { " <!-- due: $it -->" }.orEmpty()
        return "- [$mark] ${t.text}$due"
    }

    fun load(f: File): PlanBoard = if (f.isFile) parse(f.readText(Charsets.UTF_8)) else PlanBoard()

    fun save(f: File, board: PlanBoard) = MdStores.atomicWrite(f, render(board))

    fun urgency(due: LocalDate, today: LocalDate): DueUrgency = when {
        due.isBefore(today) -> DueUrgency.OVERDUE
        due.isEqual(today) -> DueUrgency.TODAY
        !due.isAfter(today.plusDays(7)) -> DueUrgency.SOON
        else -> DueUrgency.LATER
    }

    /** 截止展示统一 ISO yyyy-MM-dd（agenda 左栏、组头区间、对话框共用；用户红框定稿格式）。 */
    fun dueLabel(due: LocalDate): String = due.toString()

    /** 展示序：byDue 按截止日升序（无截止排最后）、同日保持手动序（稳定）；否则手动序。返回原索引列表。 */
    fun displayOrder(tasks: List<PlanTask>, byDue: Boolean): List<Int> =
        if (!byDue) tasks.indices.toList()
        else tasks.withIndex()
            .sortedWith(compareBy<IndexedValue<PlanTask>> { it.value.due ?: LocalDate.MAX }.thenBy { it.index })
            .map { it.index }

    fun progress(board: PlanBoard, today: LocalDate): PlanProgress {
        val pending = board.allTasks.filter { !it.done }
        return PlanProgress(
            total = board.allTasks.size,
            done = board.allTasks.count { it.done },
            overdue = pending.count { it.due != null && it.due.isBefore(today) },
            dueSoon = pending.count { it.due != null && !it.due.isBefore(today) && !it.due.isAfter(today.plusDays(7)) },
        )
    }

    // ---------- 纯变换：UI 经 AppStore.updatePlan 调用，返回新快照 ----------
    // group 参数 null = 未分组区；越界索引一律原样返回，不抛异常。

    fun addTask(board: PlanBoard, group: Int?, task: PlanTask): PlanBoard =
        withTasks(board, group, tasksOf(board, group) + task)

    fun updateTask(board: PlanBoard, group: Int?, index: Int, task: PlanTask): PlanBoard {
        val tasks = tasksOf(board, group)
        if (index !in tasks.indices) return board
        return withTasks(board, group, tasks.toMutableList().also { it[index] = task })
    }

    fun removeTask(board: PlanBoard, group: Int?, index: Int): PlanBoard {
        val tasks = tasksOf(board, group)
        if (index !in tasks.indices) return board
        return withTasks(board, group, tasks.filterIndexed { i, _ -> i != index })
    }

    fun toggleTask(board: PlanBoard, group: Int?, index: Int): PlanBoard {
        val tasks = tasksOf(board, group)
        if (index !in tasks.indices) return board
        return updateTask(board, group, index, tasks[index].copy(done = !tasks[index].done))
    }

    /** 组内相邻交换；delta 方向越界时不动。 */
    fun moveTask(board: PlanBoard, group: Int?, index: Int, delta: Int): PlanBoard {
        val tasks = tasksOf(board, group)
        val target = index + delta
        if (index !in tasks.indices || target !in tasks.indices) return board
        val moved = tasks.toMutableList()
        moved[index] = moved[target].also { moved[target] = moved[index] }
        return withTasks(board, group, moved)
    }

    /** 编辑对话框换组：从原组摘除并追加到目标组尾部。 */
    fun moveTaskToGroup(board: PlanBoard, from: Int?, index: Int, to: Int?): PlanBoard {
        if (from == to) return board
        val tasks = tasksOf(board, from)
        if (index !in tasks.indices) return board
        val task = tasks[index]
        return addTask(removeTask(board, from, index), to, task)
    }

    fun addGroup(board: PlanBoard, name: String): PlanBoard =
        board.copy(groups = board.groups + PlanGroup(name))

    fun renameGroup(board: PlanBoard, index: Int, name: String): PlanBoard {
        if (index !in board.groups.indices) return board
        return board.copy(groups = board.groups.mapIndexed { i, g -> if (i == index) g.copy(name = name) else g })
    }

    /** 删组不删任务：组内任务追加到未分组区，避免误删整组工作量的勾选记录。 */
    fun removeGroup(board: PlanBoard, index: Int): PlanBoard {
        if (index !in board.groups.indices) return board
        val gone = board.groups[index]
        return board.copy(
            groups = board.groups.filterIndexed { i, _ -> i != index },
            loose = board.loose + gone.tasks,
        )
    }

    fun moveGroup(board: PlanBoard, index: Int, delta: Int): PlanBoard {
        val target = index + delta
        if (index !in board.groups.indices || target !in board.groups.indices) return board
        val moved = board.groups.toMutableList()
        moved[index] = moved[target].also { moved[target] = moved[index] }
        return board.copy(groups = moved)
    }

    private fun tasksOf(board: PlanBoard, group: Int?): List<PlanTask> =
        if (group == null) board.loose else board.groups.getOrNull(group)?.tasks.orEmpty()

    private fun withTasks(board: PlanBoard, group: Int?, tasks: List<PlanTask>): PlanBoard =
        if (group == null) board.copy(loose = tasks)
        else board.copy(groups = board.groups.mapIndexed { i, g -> if (i == group) g.copy(tasks = tasks) else g })
}
