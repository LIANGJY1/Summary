package atlas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.DueUrgency
import atlas.core.Log
import atlas.core.PlanNote
import atlas.core.PlanStore
import atlas.core.PlanSubtask
import atlas.core.PlanTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 消除 CJK 字体上留白偏多导致的垂直偏下，确保文字在按钮/胶囊/行背景中视觉居中。 */
private val CenteredLineHeight = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.Both,
)

/** 计划 Todo 页（PRD FR-H1）：可分组、可勾选的任务清单，截止日期可选；数据落 <库根>/atlas/plan.md。 */
private val PlanContentWidth = 880.dp

/** 任务编辑对话框定位：index null = 新建；group null = 未分组。 */
private data class TaskEdit(val group: Int?, val index: Int?)

/** 分组命名对话框定位：index null = 新建。 */
private data class GroupDialog(val index: Int?, val initial: String)

/** 右侧专属备注面板的定位目标：subIndex null = 父任务备注；非 null = 子任务备注。 */
private data class NoteTarget(val group: Int?, val taskIndex: Int, val subIndex: Int? = null)

private fun matchesFilter(task: PlanTask, filter: String): Boolean = when (filter) {
    "未完成" -> !task.done
    "已完成" -> task.done
    else -> true
}

private fun LocalDate.toUtcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toUtcLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@Composable
fun PlanView(store: AppStore) {
    val ui = atlasUiTokens()
    val board = store.plan
    val today = LocalDate.now()
    val progress = PlanStore.progress(board, today)
    var filter by remember { mutableStateOf("全部") }
    var sortByDue by remember { mutableStateOf(true) }
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var expandedTask by remember { mutableStateOf<Pair<Int?, Int>?>(null) }
    var noteTarget by remember { mutableStateOf<NoteTarget?>(null) }
    var lastNoteTarget by remember { mutableStateOf<NoteTarget?>(null) }
    if (noteTarget != null) lastNoteTarget = noteTarget
    val noteDrafts = remember { mutableStateMapOf<NoteTarget, String>() }
    var taskEdit by remember { mutableStateOf<TaskEdit?>(null) }
    var groupDialog by remember { mutableStateOf<GroupDialog?>(null) }
    var deletingGroup by remember { mutableStateOf<Int?>(null) }

    fun handleTaskRowClick(groupIdx: Int?, taskIdx: Int, task: PlanTask) {
        val key = groupIdx to taskIdx
        val parentTarget = NoteTarget(groupIdx, taskIdx, null)
        if (noteTarget != null) {
            // 面板已打开：点击不同计划时无缝切换备注；若该计划有子任务，顺带保持其子任务可见
            if (noteTarget != parentTarget) {
                noteTarget = parentTarget
                if (task.subtasks.isNotEmpty()) expandedTask = key
            } else if (task.subtasks.isNotEmpty() || expandedTask == key) {
                expandedTask = if (expandedTask == key) null else key
            }
            return
        }
        // 面板未打开：有子任务优先展开/收起子任务；无子任务但有备注时直接打开备注面板；其余展开详情区
        if (task.subtasks.isEmpty() && task.notes.isNotEmpty()) {
            noteTarget = parentTarget
        } else {
            expandedTask = if (expandedTask == key) null else key
        }
    }

    fun handleToggleNote(target: NoteTarget) {
        noteTarget = if (noteTarget == target) null else target
    }

    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            Column(
                Modifier.widthIn(max = PlanContentWidth).fillMaxWidth().fillMaxHeight()
                    .align(Alignment.TopCenter).verticalScroll(rememberScrollState()).padding(ui.spacing.page),
                verticalArrangement = Arrangement.spacedBy(ui.spacing.section),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("计划", style = ui.typography.pageTitle)
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            onClick = { groupDialog = GroupDialog(null, "") },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.68f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                        ) { Text("新建分组", style = TextStyle(fontSize = 14.sp, lineHeight = 14.sp, lineHeightStyle = CenteredLineHeight)) }
                        Button(
                            onClick = { taskEdit = TaskEdit(null, null) },
                            colors = ButtonDefaults.buttonColors(containerColor = Theme.Accent.copy(alpha = 0.14f), contentColor = Theme.Accent),
                        ) { Text("新建任务", style = TextStyle(fontSize = 14.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, lineHeightStyle = CenteredLineHeight)) }
                    }
                    Text("按组推进、勾选完成；逾期与今天到期自动标色。", style = ui.typography.secondary, color = Theme.Muted)
                }
                AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Elevated) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("已完成 ${progress.done} / ${progress.total}", style = ui.typography.itemTitle)
                            if (progress.overdue > 0) {
                                Text("逾期 ${progress.overdue}", style = ui.typography.secondary, fontWeight = FontWeight.SemiBold, color = Theme.BadRed)
                            }
                            if (progress.dueSoon > 0) {
                                Text("7 天内到期 ${progress.dueSoon}", style = ui.typography.secondary, color = Theme.WarnOrange)
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                "${(progress.fraction * 100).toInt()}%",
                                fontSize = 22.sp, fontWeight = FontWeight.Bold,
                                color = if (progress.complete) Theme.OkGreen else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress.fraction },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = Theme.OkGreen,
                            trackColor = Theme.Hover,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf("全部", "未完成", "已完成").forEach { f ->
                        SelectChip(f, filter == f) { filter = f }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("排序", fontSize = 11.sp, color = Theme.Muted)
                    SelectChip("按截止", sortByDue) { sortByDue = true }
                    SelectChip("手动", !sortByDue) { sortByDue = false }
                }
                if (board.allTasks.isEmpty()) {
                    AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Elevated) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("还没有任务", style = ui.typography.sectionTitle)
                            Text("点右上「新建任务」记下第一条并设截止日期，或「新建分组」按周/阶段组织排期。", style = ui.typography.secondary, color = Theme.Muted)
                        }
                    }
                } else {
                    val looseVisible = board.loose.any { matchesFilter(it, filter) }
                    if (looseVisible) {
                        GroupCard(
                            store, "未分组", null, board.loose, filter, sortByDue, today,
                            collapsed = "未分组" in collapsed,
                            expandedIndex = expandedTask?.takeIf { it.first == null }?.second,
                            activeNoteTarget = noteTarget,
                            onTaskClick = { idx, task -> handleTaskRowClick(null, idx, task) },
                            onClearExpand = { expandedTask = null; noteTarget = null },
                            onOpenNote = { idx, subIdx -> handleToggleNote(NoteTarget(null, idx, subIdx)) },
                            onSubtaskRemoved = { idx, subIdx ->
                                val cur = noteTarget
                                if (cur != null && cur.group == null && cur.taskIndex == idx && cur.subIndex != null) {
                                    noteTarget = when {
                                        cur.subIndex == subIdx -> null
                                        cur.subIndex > subIdx -> cur.copy(subIndex = cur.subIndex - 1)
                                        else -> cur
                                    }
                                }
                            },
                            onToggleCollapse = { collapsed = if ("未分组" in collapsed) collapsed - "未分组" else collapsed + "未分组" },
                            onEditTask = { idx -> taskEdit = TaskEdit(null, idx) },
                            onGroupRename = null, onGroupDelete = null, groupMove = null,
                        )
                    }
                    board.groups.forEachIndexed { gi, g ->
                        if (filter != "全部" && g.tasks.none { matchesFilter(it, filter) }) return@forEachIndexed
                        GroupCard(
                            store, g.name, gi, g.tasks, filter, sortByDue, today,
                            collapsed = g.name in collapsed,
                            expandedIndex = expandedTask?.takeIf { it.first == gi }?.second,
                            activeNoteTarget = noteTarget,
                            onTaskClick = { idx, task -> handleTaskRowClick(gi, idx, task) },
                            onClearExpand = { expandedTask = null; noteTarget = null },
                            onOpenNote = { idx, subIdx -> handleToggleNote(NoteTarget(gi, idx, subIdx)) },
                            onSubtaskRemoved = { idx, subIdx ->
                                val cur = noteTarget
                                if (cur != null && cur.group == gi && cur.taskIndex == idx && cur.subIndex != null) {
                                    noteTarget = when {
                                        cur.subIndex == subIdx -> null
                                        cur.subIndex > subIdx -> cur.copy(subIndex = cur.subIndex - 1)
                                        else -> cur
                                    }
                                }
                            },
                            onToggleCollapse = { collapsed = if (g.name in collapsed) collapsed - g.name else collapsed + g.name },
                            onEditTask = { idx -> taskEdit = TaskEdit(gi, idx) },
                            onGroupRename = { groupDialog = GroupDialog(gi, g.name) },
                            onGroupDelete = { deletingGroup = gi },
                            groupMove = { d -> expandedTask = null; noteTarget = null; store.updatePlan { PlanStore.moveGroup(it, gi, d) } },
                            canMoveUp = gi > 0, canMoveDown = gi < board.groups.lastIndex,
                        )
                    }
                    val anyVisible = looseVisible || board.groups.any { g -> filter == "全部" || g.tasks.any { matchesFilter(it, filter) } }
                    if (!anyVisible) Text("当前筛选下没有任务。", style = ui.typography.secondary, color = Theme.Muted)
                }
            }
        }
        AnimatedVisibility(
            visible = noteTarget != null,
            enter = expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
            exit = shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut(),
        ) {
            // 退出动画期间使用 lastNoteTarget 保持内容完整，避免滑出瞬间内容闪烁消失
            lastNoteTarget?.let { target ->
                PlanNoteSidePanel(
                    store = store,
                    target = target,
                    today = today,
                    drafts = noteDrafts,
                    onSelectParent = { noteTarget = target.copy(subIndex = null) },
                    onClose = { noteTarget = null },
                )
            }
        }
    }

    taskEdit?.let { edit -> TaskEditDialog(store, edit) { taskEdit = null } }
    groupDialog?.let { dlg -> GroupNameDialog(store, dlg) { groupDialog = null } }
    deletingGroup?.let { gi ->
        val g = board.groups.getOrNull(gi)
        if (g != null) {
            AlertDialog(
                onDismissRequest = { deletingGroup = null },
                confirmButton = {
                    Button(
                        onClick = { expandedTask = null; noteTarget = null; store.updatePlan { PlanStore.removeGroup(it, gi) }; deletingGroup = null },
                        colors = ButtonDefaults.buttonColors(containerColor = Theme.BadRed.copy(alpha = 0.16f), contentColor = Theme.BadRed),
                    ) { Text("删除分组") }
                },
                dismissButton = { OutlinedButton(onClick = { deletingGroup = null }) { Text("取消") } },
                title = { Text("删除分组「${g.name}」？") },
                text = { Text("组内 ${g.tasks.size} 条任务会移入未分组，不会丢失。", style = ui.typography.secondary, color = Theme.Muted) },
            )
        }
    }
}

/** 筛选/分组选择共用胶囊：NavTab 视觉语言（Selected 底 + Accent 字）。 */
@Composable
private fun SelectChip(label: String, active: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .background(
                when {
                    active -> Theme.Selected
                    hovered -> Theme.Hover
                    else -> Color.Transparent
                },
                RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 12.dp)
            .height(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = TextStyle(
                fontSize = 13.sp,
                lineHeight = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                lineHeightStyle = CenteredLineHeight,
            ),
            color = if (active) Theme.Accent else Theme.Muted,
        )
    }
}

@Composable
private fun GroupCard(
    store: AppStore,
    title: String,
    groupIndex: Int?,
    tasks: List<PlanTask>,
    filter: String,
    sortByDue: Boolean,
    today: LocalDate,
    collapsed: Boolean,
    expandedIndex: Int?,
    activeNoteTarget: NoteTarget?,
    onTaskClick: (Int, PlanTask) -> Unit,
    onClearExpand: () -> Unit,
    onOpenNote: (Int, Int?) -> Unit,
    onSubtaskRemoved: (Int, Int) -> Unit,
    onToggleCollapse: () -> Unit,
    onEditTask: (Int) -> Unit,
    onGroupRename: (() -> Unit)?,
    onGroupDelete: (() -> Unit)?,
    groupMove: ((Int) -> Unit)?,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
) {
    val ui = atlasUiTokens()
    val cardInteraction = remember { MutableInteractionSource() }
    val cardHovered by cardInteraction.collectIsHoveredAsState()
    val visible = PlanStore.displayOrder(tasks, sortByDue)
        .map { IndexedValue(it, tasks[it]) }
        .filter { matchesFilter(it.value, filter) }
    val pending = tasks.filter { !it.done }
    val overdue = pending.count { it.due != null && it.due.isBefore(today) }
    val minDue = pending.mapNotNull { it.due }.minOrNull()
    val maxDue = pending.mapNotNull { it.due }.maxOrNull()
    AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Elevated) {
        Column(Modifier.hoverable(cardInteraction)) {
            Row(
                Modifier.fillMaxWidth().clickable { onToggleCollapse() }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    TreeChevronIcon,
                    contentDescription = if (collapsed) "展开分组" else "收起分组",
                    modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = if (collapsed) 0f else 90f },
                    tint = Theme.Muted,
                )
                Text(title, Modifier.weight(1f), style = ui.typography.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${tasks.count { it.done }}/${tasks.size}", style = ui.typography.secondary, color = Theme.Muted)
                when {
                    overdue > 0 -> StatusChip("逾期 $overdue", Theme.BadRed)
                    tasks.isNotEmpty() && pending.isEmpty() -> StatusChip("完成", Theme.OkGreen)
                    // 单一截止日由左栏日期展示，组头不重复；跨多天才给区间徽标
                    minDue != null && minDue != maxDue -> StatusChip("${PlanStore.dueLabel(minDue)} → ${PlanStore.dueLabel(maxDue!!)}", Theme.Muted)
                }
                // 悬停才显形但始终占位，避免鼠标进出时头部布局跳动
                Row(Modifier.alpha(if (cardHovered) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (groupMove != null) {
                        RowAction("↑", "上移分组", canMoveUp) { groupMove(-1) }
                        RowAction("↓", "下移分组", canMoveDown) { groupMove(+1) }
                    }
                    if (onGroupRename != null) RowAction("✎", "重命名分组", true) { onGroupRename() }
                    if (onGroupDelete != null) RowAction("✕", "删除分组", true) { onGroupDelete() }
                }
            }
            if (!collapsed) {
                VDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    // 日程式布局：日期作为首行左格与任务同一 Row 垂直居中（构造上对齐）；桶间虚线分隔
                    visible.groupBy { it.value.due }.entries.forEachIndexed { bi, (due, items) ->
                        if (bi > 0) DashedDivider(Modifier.padding(vertical = 10.dp))
                        val pendingHere = items.any { !it.value.done }
                        val urgency = due?.let { PlanStore.urgency(it, today) }
                        val dateColor = when {
                            !pendingHere -> Theme.Muted
                            urgency == DueUrgency.OVERDUE -> Theme.BadRed
                            urgency == DueUrgency.TODAY -> Theme.WarnOrange
                            else -> Theme.Muted
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            items.forEachIndexed { pos, (index, task) ->
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (pos == 0) {
                                        // 右对齐成整齐竖边（日历 agenda 惯例）；top padding 与任务行内边距对齐，展开备注时不随之下沉
                                        Text(
                                            due?.let { PlanStore.dueLabel(it) } ?: "无截止",
                                            Modifier.width(88.dp).padding(top = 6.dp),
                                            style = ui.typography.secondary.copy(lineHeight = 23.sp),
                                            fontWeight = FontWeight.Medium, color = dateColor, textAlign = TextAlign.End,
                                        )
                                    } else {
                                        Spacer(Modifier.width(88.dp))
                                    }
                                    Box(Modifier.weight(1f)) {
                                        TaskRow(
                                            task = task,
                                            expanded = expandedIndex == index,
                                            activeNoteSub = activeNoteTarget?.takeIf { it.group == groupIndex && it.taskIndex == index }?.let {
                                                it.subIndex ?: -1
                                            },
                                            reorderable = !sortByDue,
                                            onToggle = { store.updatePlan { PlanStore.toggleTask(it, groupIndex, index) } },
                                            onToggleExpand = { onTaskClick(index, task) },
                                            onOpenNote = { subIdx -> onOpenNote(index, subIdx) },
                                            onEdit = { onEditTask(index) },
                                            onDelete = {
                                                onClearExpand()
                                                store.updatePlan { PlanStore.removeTask(it, groupIndex, index) }
                                            },
                                            onMove = { d ->
                                                onClearExpand()
                                                store.updatePlan { PlanStore.moveTask(it, groupIndex, index, d) }
                                            },
                                            onAddSubtask = { subText ->
                                                store.updatePlan { PlanStore.addSubtask(it, groupIndex, index, PlanSubtask(subText)) }
                                            },
                                            onToggleSubtask = { subIdx ->
                                                store.updatePlan { PlanStore.toggleSubtask(it, groupIndex, index, subIdx) }
                                            },
                                            onUpdateSubtask = { subIdx, subText ->
                                                store.updatePlan { PlanStore.updateSubtask(it, groupIndex, index, subIdx, subText) }
                                            },
                                            onRemoveSubtask = { subIdx ->
                                                onSubtaskRemoved(index, subIdx)
                                                store.updatePlan { PlanStore.removeSubtask(it, groupIndex, index, subIdx) }
                                            },
                                            canMoveUp = index > 0,
                                            canMoveDown = index < tasks.lastIndex,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (filter == "全部") {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Spacer(Modifier.width(88.dp))
                            Box(Modifier.weight(1f)) {
                                QuickAddRow { text, due ->
                                    Log.d("计划快速添加：$text")
                                    store.updatePlan { PlanStore.addTask(it, groupIndex, PlanTask(text, false, due)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 主列表任务行（纯待办语义）：
 * - 点击行展开/收起子任务清单（不混入任何备注内容）；
 * - 点击行尾 `≡ N` 或悬停 `≡` 在右侧专属面板中打开该任务的日记备注。
 * activeNoteSub: null = 未选中备注；-1 = 父任务备注打开中；>= 0 = 对应子任务备注打开中。
 */
@Composable
private fun TaskRow(
    task: PlanTask,
    expanded: Boolean,
    activeNoteSub: Int?,
    reorderable: Boolean,
    onToggle: () -> Unit,
    onToggleExpand: () -> Unit,
    onOpenNote: (Int?) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit,
    onAddSubtask: (String) -> Unit,
    onToggleSubtask: (Int) -> Unit,
    onUpdateSubtask: (Int, String) -> Unit,
    onRemoveSubtask: (Int) -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val noteActive = activeNoteSub == -1
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .hoverable(interaction)
                .background(
                    when {
                        noteActive -> Theme.Selected
                        hovered -> Theme.Hover
                        expanded -> Theme.Hover.copy(alpha = 0.45f)
                        else -> Color.Transparent
                    },
                    RoundedCornerShape(8.dp),
                )
                .clickable(interactionSource = interaction, indication = null) { onToggleExpand() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PlanCheckbox(task.done, onToggle)
            Text(
                task.text,
                Modifier.weight(1f),
                style = ui.typography.body,
                color = if (task.done) Theme.Muted else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (task.done) TextDecoration.LineThrough else null,
            )
            if (task.subtasks.isNotEmpty()) {
                val subDone = task.subtasks.count { it.done }
                val subTotal = task.subtasks.size
                Text(
                    "$subDone/$subTotal",
                    style = TextStyle(fontSize = 12.sp, lineHeight = 12.sp, lineHeightStyle = CenteredLineHeight),
                    color = if (subDone == subTotal) Theme.OkGreen else Theme.Muted,
                )
            }
            if (task.notes.isNotEmpty()) {
                Text(
                    "≡ ${task.notes.size}",
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (noteActive) Theme.Accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable { onOpenNote(null) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    style = TextStyle(fontSize = 12.sp, lineHeight = 12.sp, lineHeightStyle = CenteredLineHeight),
                    color = if (noteActive) Theme.Accent else Theme.Muted,
                )
            }
            Row(Modifier.alpha(if (hovered) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (reorderable) {
                    RowAction("↑", "上移任务", canMoveUp) { onMove(-1) }
                    RowAction("↓", "下移任务", canMoveDown) { onMove(+1) }
                }
                RowAction("≡", if (noteActive) "关闭备注面板" else "打开备注面板", true) { onOpenNote(null) }
                RowAction("✎", "编辑任务", true) { onEdit() }
                RowAction("✕", "删除任务", true) { onDelete() }
            }
        }
        if (expanded) {
            SubtasksSection(
                subtasks = task.subtasks,
                activeSubIndex = activeNoteSub?.takeIf { it >= 0 },
                onAddSubtask = onAddSubtask,
                onToggleSubtask = onToggleSubtask,
                onUpdateSubtask = onUpdateSubtask,
                onRemoveSubtask = onRemoveSubtask,
                onOpenSubNote = { si -> onOpenNote(si) },
            )
        }
    }
}

/** 纯净子任务清单（仅待办推进，不混入备注视图；点击子任务行或 ≡ 即可在右侧面板打开其备注）。 */
@Composable
private fun SubtasksSection(
    subtasks: List<PlanSubtask>,
    activeSubIndex: Int?,
    onAddSubtask: (String) -> Unit,
    onToggleSubtask: (Int) -> Unit,
    onUpdateSubtask: (Int, String) -> Unit,
    onRemoveSubtask: (Int) -> Unit,
    onOpenSubNote: (Int) -> Unit,
) {
    val ui = atlasUiTokens()
    var editingSubIndex by remember { mutableStateOf<Int?>(null) }
    var editingSubText by remember { mutableStateOf("") }
    var addingSub by remember { mutableStateOf(false) }
    var draftSub by remember { mutableStateOf("") }
    val addFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }

    LaunchedEffect(addingSub) { if (addingSub) runCatching { addFocus.requestFocus() } }
    LaunchedEffect(editingSubIndex) { if (editingSubIndex != null) runCatching { editFocus.requestFocus() } }

    Column(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 6.dp, top = 2.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        subtasks.forEachIndexed { si, sub ->
            if (editingSubIndex == si) {
                fun saveSubEdit() {
                    val trimmed = editingSubText.trim()
                    if (trimmed.isNotEmpty()) onUpdateSubtask(si, trimmed)
                    editingSubIndex = null
                }
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = editingSubText,
                        onValueChange = { editingSubText = it },
                        modifier = Modifier.weight(1f).focusRequester(editFocus).onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.Enter -> { saveSubEdit(); true }
                                Key.Escape -> { editingSubIndex = null; true }
                                else -> false
                            }
                        },
                        singleLine = true,
                        textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
                        colors = planFieldColors(),
                    )
                    TextButton(onClick = ::saveSubEdit) { Text("保存", fontSize = 12.sp) }
                }
            } else {
                val subInteraction = remember { MutableInteractionSource() }
                val subHovered by subInteraction.collectIsHoveredAsState()
                val subNoteActive = activeSubIndex == si
                Row(
                    Modifier.fillMaxWidth()
                        .hoverable(subInteraction)
                        .background(
                            when {
                                subNoteActive -> Theme.Selected
                                subHovered -> Theme.Hover.copy(alpha = 0.75f)
                                else -> Color.Transparent
                            },
                            RoundedCornerShape(6.dp),
                        )
                        .clickable(interactionSource = subInteraction, indication = null) { onOpenSubNote(si) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlanCheckbox(sub.done, { onToggleSubtask(si) }, size = 15.dp)
                    Text(
                        sub.text,
                        Modifier.weight(1f),
                        style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, lineHeightStyle = CenteredLineHeight),
                        color = if (sub.done) Theme.Muted else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
                        textDecoration = if (sub.done) TextDecoration.LineThrough else null,
                    )
                    if (sub.notes.isNotEmpty()) {
                        Text(
                            "≡ ${sub.notes.size}",
                            style = TextStyle(fontSize = 11.sp, lineHeight = 11.sp, lineHeightStyle = CenteredLineHeight),
                            color = if (subNoteActive) Theme.Accent else Theme.Muted,
                        )
                    }
                    Row(Modifier.alpha(if (subHovered) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        RowAction("≡", "子任务备注", true) { onOpenSubNote(si) }
                        RowAction("✎", "编辑子任务", true) {
                            editingSubIndex = si
                            editingSubText = sub.text
                        }
                        RowAction("✕", "删除子任务", true) {
                            if (editingSubIndex == si) editingSubIndex = null
                            onRemoveSubtask(si)
                        }
                    }
                }
            }
        }
        if (!addingSub) {
            val addSubInteraction = remember { MutableInteractionSource() }
            val addSubHovered by addSubInteraction.collectIsHoveredAsState()
            Text(
                "+ 添加子任务",
                Modifier
                    .padding(start = 4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .hoverable(addSubInteraction)
                    .background(if (addSubHovered) Theme.Hover.copy(alpha = 0.65f) else Color.Transparent)
                    .clickable(interactionSource = addSubInteraction, indication = null) { addingSub = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                style = TextStyle(fontSize = 12.sp, lineHeight = 12.sp, lineHeightStyle = CenteredLineHeight),
                color = if (addSubHovered) Theme.Accent else Theme.Muted,
            )
        } else {
            fun commitSub() {
                val trimmed = draftSub.trim()
                if (trimmed.isNotEmpty()) {
                    onAddSubtask(trimmed)
                    draftSub = ""
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = draftSub,
                    onValueChange = { draftSub = it },
                    modifier = Modifier.weight(1f).focusRequester(addFocus).onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.Enter -> { commitSub(); true }
                            Key.Escape -> { addingSub = false; draftSub = ""; true }
                            else -> false
                        }
                    },
                    placeholder = { Text("子任务名称… Enter 保存并继续，Esc 收起", fontSize = 12.sp, color = Theme.Muted) },
                    singleLine = true,
                    textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
                    colors = planFieldColors(),
                )
                TextButton(onClick = ::commitSub) { Text("添加", fontSize = 12.sp) }
                RowAction("✕", "取消添加子任务", true) { addingSub = false; draftSub = "" }
            }
        }
    }
}

/** 右侧专属日记备注面板：独立空间展示与记录父任务或子任务的日期备注，支持无缝切换与草稿暂存。 */
@Composable
private fun PlanNoteSidePanel(
    store: AppStore,
    target: NoteTarget,
    today: LocalDate,
    drafts: MutableMap<NoteTarget, String>,
    onSelectParent: () -> Unit,
    onClose: () -> Unit,
) {
    val ui = atlasUiTokens()
    val board = store.plan
    val groupName = target.group?.let { board.groups.getOrNull(it)?.name } ?: "未分组"
    val task = (if (target.group == null) board.loose else board.groups.getOrNull(target.group)?.tasks.orEmpty())
        .getOrNull(target.taskIndex) ?: return
    val sub = target.subIndex?.let { task.subtasks.getOrNull(it) }
    val notes = sub?.notes ?: task.notes
    val titleText = sub?.text ?: task.text

    var draft by remember(target) { mutableStateOf(drafts[target].orEmpty()) }
    var draftDate by remember(target) { mutableStateOf(today) }
    var editingIndex by remember(target) { mutableStateOf<Int?>(null) }
    var editingDate by remember(target) { mutableStateOf<LocalDate?>(null) }
    var editingText by remember(target) { mutableStateOf("") }
    var pickingDateFor by remember(target) { mutableStateOf<Int?>(null) }
    val inputFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }

    LaunchedEffect(editingIndex) { if (editingIndex != null) runCatching { editFocus.requestFocus() } }

    fun updateDraft(value: String) {
        draft = value
        if (value.isEmpty()) drafts.remove(target) else drafts[target] = value
    }

    fun addNote(date: LocalDate, text: String) {
        store.updatePlan { b ->
            if (target.subIndex == null) PlanStore.addNote(b, target.group, target.taskIndex, PlanNote(date, text))
            else PlanStore.addSubtaskNote(b, target.group, target.taskIndex, target.subIndex, PlanNote(date, text))
        }
    }

    fun updateNote(noteIdx: Int, date: LocalDate?, text: String) {
        store.updatePlan { b ->
            if (target.subIndex == null) PlanStore.updateNote(b, target.group, target.taskIndex, noteIdx, date, text)
            else PlanStore.updateSubtaskNote(b, target.group, target.taskIndex, target.subIndex, noteIdx, date, text)
        }
    }

    fun removeNote(noteIdx: Int) {
        store.updatePlan { b ->
            if (target.subIndex == null) PlanStore.removeNote(b, target.group, target.taskIndex, noteIdx)
            else PlanStore.removeSubtaskNote(b, target.group, target.taskIndex, target.subIndex, noteIdx)
        }
    }

    Row(
        Modifier.width(360.dp).fillMaxHeight().background(Theme.Elevated).onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) {
                if (editingIndex != null) { editingIndex = null; true }
                else if (pickingDateFor != null) { pickingDateFor = null; true }
                else { onClose(); true }
            } else false
        },
    ) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)))
        Column(Modifier.weight(1f).fillMaxHeight().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (sub != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("$groupName ·", style = ui.typography.caption, color = Theme.Muted)
                            Text(
                                task.text,
                                Modifier.clip(RoundedCornerShape(4.dp)).clickable { onSelectParent() }.padding(horizontal = 3.dp, vertical = 1.dp),
                                style = ui.typography.caption,
                                color = Theme.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        val parentCtx = buildString {
                            append(groupName)
                            task.due?.let { append(" · ").append(PlanStore.dueLabel(it)) }
                        }
                        Text(
                            parentCtx,
                            style = ui.typography.caption,
                            color = Theme.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        titleText,
                        style = ui.typography.sectionTitle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                RowAction("✕", "关闭备注面板", true) { onClose() }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (notes.isEmpty()) {
                    Text(
                        "还没有备注，可在下方记下延期原因或阶段进展。",
                        style = ui.typography.secondary,
                        color = Theme.Muted,
                    )
                } else {
                    notes.forEachIndexed { ni, note ->
                        if (editingIndex == ni) {
                            fun saveEdit() {
                                val trimmed = editingText.trim()
                                if (trimmed.isNotEmpty()) updateNote(ni, editingDate, trimmed)
                                editingIndex = null
                            }
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(Theme.Panel, RoundedCornerShape(8.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    NoteDateButton(editingDate?.let { PlanStore.noteDateLabel(it, today) } ?: "无日期") {
                                        pickingDateFor = ni
                                    }
                                    Spacer(Modifier.weight(1f))
                                    TextButton(onClick = { editingIndex = null }) { Text("取消", fontSize = 12.sp, color = Theme.Muted) }
                                    TextButton(onClick = ::saveEdit) { Text("保存", fontSize = 12.sp) }
                                }
                                OutlinedTextField(
                                    value = editingText,
                                    onValueChange = { editingText = it },
                                    modifier = Modifier.fillMaxWidth().focusRequester(editFocus).onPreviewKeyEvent { e ->
                                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when (e.key) {
                                            Key.Enter -> { saveEdit(); true }
                                            Key.Escape -> { editingIndex = null; true }
                                            else -> false
                                        }
                                    },
                                    singleLine = false,
                                    maxLines = 4,
                                    textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
                                    colors = planFieldColors(),
                                )
                            }
                        } else {
                            val itemInteraction = remember { MutableInteractionSource() }
                            val itemHovered by itemInteraction.collectIsHoveredAsState()
                            Row(
                                Modifier.fillMaxWidth()
                                    .hoverable(itemInteraction)
                                    .background(if (itemHovered) Theme.Hover else Theme.Panel.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    note.date?.let { PlanStore.noteDateLabel(it, today) } ?: "--",
                                    Modifier.widthIn(min = 44.dp).padding(top = 2.dp),
                                    style = TextStyle(fontSize = 12.sp, lineHeight = 14.sp, lineHeightStyle = CenteredLineHeight),
                                    color = Theme.Muted,
                                )
                                Text(
                                    note.text,
                                    Modifier.weight(1f),
                                    style = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, lineHeightStyle = CenteredLineHeight),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f),
                                )
                                Row(Modifier.alpha(if (itemHovered) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    RowAction("✎", "编辑备注", true) {
                                        editingIndex = ni
                                        editingDate = note.date
                                        editingText = note.text
                                    }
                                    RowAction("✕", "删除备注", true) {
                                        if (editingIndex == ni) editingIndex = null
                                        removeNote(ni)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
            fun commitAdd() {
                val trimmed = draft.trim()
                if (trimmed.isNotEmpty()) {
                    addNote(draftDate, trimmed)
                    updateDraft("")
                    draftDate = today
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NoteDateButton(PlanStore.noteDateLabel(draftDate, today)) { pickingDateFor = -1 }
                    Text("点击日期可补记历史", fontSize = 11.sp, color = Theme.Muted)
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled = draft.isNotBlank(), onClick = ::commitAdd) { Text("添加", fontSize = 12.sp) }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = ::updateDraft,
                    modifier = Modifier.fillMaxWidth().focusRequester(inputFocus).onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { commitAdd(); true }
                        else false
                    },
                    placeholder = { Text("写一条备注… Enter 保存，Esc 关闭", fontSize = 12.sp, color = Theme.Muted) },
                    singleLine = true,
                    textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
                    colors = planFieldColors(),
                )
            }
        }
    }

    pickingDateFor?.let { pickingTarget ->
        val initial = if (pickingTarget < 0) draftDate else editingDate ?: today
        DuePickerDialog(
            initial = initial,
            onPick = { picked ->
                if (picked != null) {
                    if (pickingTarget < 0) draftDate = picked else editingDate = picked
                }
            },
            onDismiss = { pickingDateFor = null },
        )
    }
}

/** 可点击的备注日期胶囊：悬停微亮提示可改日期，用于补记或修改历史备注日期。 */
@Composable
private fun NoteDateButton(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        label,
        Modifier
            .widthIn(min = 46.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (hovered) Theme.Hover else Color.Transparent)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        style = TextStyle(fontSize = 12.sp, lineHeight = 12.sp, lineHeightStyle = CenteredLineHeight),
        color = if (hovered) Theme.Accent else Theme.Muted,
    )
}

/** 可点勾选框：沿用 Markdown 只读勾选框的视觉（OkGreen 浅底 + ✓），改为可交互。 */
@Composable
private fun PlanCheckbox(checked: Boolean, onToggle: () -> Unit, size: Dp = 18.dp) {
    Surface(
        onClick = onToggle,
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(4.dp),
        color = if (checked) Theme.OkGreen.copy(alpha = 0.18f) else Theme.InputBg,
        border = BorderStroke(1.dp, if (checked) Theme.OkGreen else Theme.BorderStrong.copy(alpha = 0.7f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (checked) {
                // 矢量勾：不依赖字体字形，任何皮肤/字号下都清晰
                val checkColor = Theme.OkGreen
                Canvas(Modifier.fillMaxSize().padding(if (size < 17.dp) 3.dp else 4.dp)) {
                    val w = this.size.width
                    val h = this.size.height
                    val stroke = 2.dp.toPx()
                    drawLine(checkColor, Offset(w * 0.1f, h * 0.55f), Offset(w * 0.38f, h * 0.8f), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(checkColor, Offset(w * 0.38f, h * 0.8f), Offset(w * 0.9f, h * 0.2f), strokeWidth = stroke, cap = StrokeCap.Round)
                }
            }
        }
    }
}

/** 日期桶之间的虚线分隔：比实线更轻，暗示「同组内分段」而非卡片边界；暗底上须可见。 */
@Composable
private fun DashedDivider(modifier: Modifier = Modifier) {
    val color = Theme.Muted.copy(alpha = 0.35f)
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        val dash = 5.dp.toPx()
        drawLine(
            color,
            Offset(0f, size.height / 2),
            Offset(size.width, size.height / 2),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash), 0f),
        )
    }
}

@Composable
private fun RowAction(glyph: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val isDanger = glyph == "✕" || description.contains("删除")
    val bg = when {
        !enabled || !hovered -> Color.Transparent
        isDanger -> Theme.BadRed.copy(alpha = 0.14f)
        else -> Theme.Hover
    }
    val fg = when {
        !enabled -> Theme.Muted.copy(alpha = 0.35f)
        hovered && isDanger -> Theme.BadRed
        hovered -> MaterialTheme.colorScheme.onSurface
        else -> Theme.Muted
    }
    Text(
        glyph,
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .hoverable(interaction)
            .clickable(enabled = enabled, interactionSource = interaction, indication = null) { onClick() }
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .semantics { contentDescription = description },
        fontSize = 13.sp,
        color = fg,
    )
}

/** 组内快速添加：Enter 提交并保持输入框连续录入（截止日保留便于同周连录），Esc 收起。 */
@Composable
private fun QuickAddRow(onCommit: (String, LocalDate?) -> Unit) {
    val ui = atlasUiTokens()
    var adding by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var due by remember { mutableStateOf<LocalDate?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    if (!adding) {
        Text(
            "+ 添加任务",
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { adding = true }.padding(horizontal = 10.dp, vertical = 6.dp),
            style = ui.typography.secondary, color = Theme.Muted,
        )
        return
    }
    fun commit() {
        val t = text.trim()
        if (t.isEmpty()) return
        onCommit(t, due)
        text = ""
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f).focusRequester(focus).onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Enter -> { commit(); true }
                    Key.Escape -> { adding = false; text = ""; due = null; true }
                    else -> false
                }
            },
            placeholder = { Text("任务内容，Enter 保存并继续", style = ui.typography.secondary) },
            singleLine = true,
            textStyle = ui.typography.body,
            colors = planFieldColors(),
        )
        TextButton(onClick = { showPicker = true }) {
            Text(
                due?.let { PlanStore.dueLabel(it) } ?: "截止",
                fontSize = 13.sp,
                color = if (due != null) Theme.WarnOrange else Theme.Muted,
            )
        }
        if (due != null) RowAction("✕", "清除截止", true) { due = null }
        TextButton(onClick = { commit() }) { Text("添加") }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    if (showPicker) {
        DuePickerDialog(due, onPick = { due = it }, onDismiss = { showPicker = false })
    }
}

@Composable
private fun planFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Theme.InputBg,
    unfocusedContainerColor = Theme.InputBg,
    focusedBorderColor = Theme.Accent.copy(alpha = 0.82f),
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.68f),
    cursorColor = Theme.Accent,
)

/** Material3 日历选日期； DatePicker 用 UTC 毫秒，往返都按 UTC 换算避免时区偏移一天。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DuePickerDialog(initial: LocalDate?, onPick: (LocalDate?) -> Unit, onDismiss: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial?.toUtcMillis())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = state.selectedDateMillis != null,
                onClick = { onPick(state.selectedDateMillis?.toUtcLocalDate()); onDismiss() },
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    ) {
        DatePicker(state = state)
    }
}

@Composable
private fun TaskEditDialog(store: AppStore, edit: TaskEdit, onDismiss: () -> Unit) {
    val ui = atlasUiTokens()
    val board = store.plan
    val original = edit.index?.let { idx ->
        (if (edit.group == null) board.loose else board.groups.getOrNull(edit.group)?.tasks.orEmpty()).getOrNull(idx)
    }
    var text by remember(edit) { mutableStateOf(original?.text ?: "") }
    var due by remember(edit) { mutableStateOf(original?.due) }
    var targetGroup by remember(edit) { mutableStateOf(edit.group) }
    var showPicker by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(edit) { runCatching { focus.requestFocus() } }
    fun submit() {
        if (text.isBlank()) return
        val task = PlanTask(text.trim(), original?.done ?: false, due, original?.notes.orEmpty(), original?.subtasks.orEmpty())
        val target = targetGroup
        store.updatePlan { b ->
            when {
                edit.index == null -> PlanStore.addTask(b, target, task)
                target != edit.group -> {
                    val moved = PlanStore.moveTaskToGroup(b, edit.group, edit.index, target)
                    val size = if (target == null) moved.loose.size else moved.groups[target].tasks.size
                    PlanStore.updateTask(moved, target, size - 1, task)
                }
                else -> PlanStore.updateTask(b, edit.group, edit.index, task)
            }
        }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(enabled = text.isNotBlank(), onClick = ::submit) { Text(if (edit.index == null) "添加" else "保存") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } },
        title = { Text(if (edit.index == null) "新建任务" else "编辑任务") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(focus)
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { submit(); true } else false
                        },
                    singleLine = true,
                    label = { Text("任务内容") }, colors = planFieldColors(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { showPicker = true }) {
                        Text(due?.let { PlanStore.dueLabel(it) } ?: "选择截止日期")
                    }
                    if (due != null) TextButton(onClick = { due = null }) { Text("清除", color = Theme.Muted) }
                }
                Text("分组", style = ui.typography.secondary, color = Theme.Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SelectChip("未分组", targetGroup == null) { targetGroup = null }
                    board.groups.forEachIndexed { i, g -> SelectChip(g.name, targetGroup == i) { targetGroup = i } }
                }
            }
        },
    )
    if (showPicker) {
        DuePickerDialog(due, onPick = { due = it }, onDismiss = { showPicker = false })
    }
}

@Composable
private fun GroupNameDialog(store: AppStore, dialog: GroupDialog, onDismiss: () -> Unit) {
    var name by remember(dialog) { mutableStateOf(dialog.initial) }
    val duplicate = store.plan.groups.withIndex().any { (i, g) -> i != dialog.index && g.name == name.trim() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(dialog) { runCatching { focus.requestFocus() } }
    fun submit() {
        val n = name.trim()
        if (n.isBlank() || duplicate) return
        store.updatePlan { b -> if (dialog.index == null) PlanStore.addGroup(b, n) else PlanStore.renameGroup(b, dialog.index, n) }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(enabled = name.isNotBlank() && !duplicate, onClick = ::submit) { Text(if (dialog.index == null) "创建" else "保存") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } },
        title = { Text(if (dialog.index == null) "新建分组" else "重命名分组") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth()
                        .focusRequester(focus)
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { submit(); true } else false
                        },
                    singleLine = true,
                    label = { Text("分组名称（如 W1–3）") }, isError = duplicate, colors = planFieldColors(),
                )
                if (duplicate) Text("已有同名分组", fontSize = 11.sp, color = Theme.BadRed)
            }
        },
    )
}
