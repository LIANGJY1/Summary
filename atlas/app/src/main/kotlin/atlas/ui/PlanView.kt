package atlas.ui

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.DueUrgency
import atlas.core.Log
import atlas.core.PlanStore
import atlas.core.PlanTask
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 计划 Todo 页（PRD FR-H1）：可分组、可勾选的任务清单，截止日期可选；数据落 <库根>/atlas/plan.md。 */
private val PlanContentWidth = 880.dp

/** 任务编辑对话框定位：index null = 新建；group null = 未分组。 */
private data class TaskEdit(val group: Int?, val index: Int?)

/** 分组命名对话框定位：index null = 新建。 */
private data class GroupDialog(val index: Int?, val initial: String)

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
    var taskEdit by remember { mutableStateOf<TaskEdit?>(null) }
    var groupDialog by remember { mutableStateOf<GroupDialog?>(null) }
    var deletingGroup by remember { mutableStateOf<Int?>(null) }

    Box(Modifier.fillMaxSize()) {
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
                    ) { Text("新建分组") }
                    Button(
                        onClick = { taskEdit = TaskEdit(null, null) },
                        colors = ButtonDefaults.buttonColors(containerColor = Theme.Accent.copy(alpha = 0.14f), contentColor = Theme.Accent),
                    ) { Text("新建任务", fontWeight = FontWeight.SemiBold) }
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
                        onToggleCollapse = { collapsed = if (g.name in collapsed) collapsed - g.name else collapsed + g.name },
                        onEditTask = { idx -> taskEdit = TaskEdit(gi, idx) },
                        onGroupRename = { groupDialog = GroupDialog(gi, g.name) },
                        onGroupDelete = { deletingGroup = gi },
                        groupMove = { d -> store.updatePlan { PlanStore.moveGroup(it, gi, d) } },
                        canMoveUp = gi > 0, canMoveDown = gi < board.groups.lastIndex,
                    )
                }
                val anyVisible = looseVisible || board.groups.any { g -> filter == "全部" || g.tasks.any { matchesFilter(it, filter) } }
                if (!anyVisible) Text("当前筛选下没有任务。", style = ui.typography.secondary, color = Theme.Muted)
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
                        onClick = { store.updatePlan { PlanStore.removeGroup(it, gi) }; deletingGroup = null },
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
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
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
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (pos == 0) {
                                        // 右对齐成整齐竖边（日历 agenda 惯例）；行高与正文一致→基线对齐而非仅中心对齐
                                        Text(
                                            due?.let { PlanStore.dueLabel(it) } ?: "无截止",
                                            Modifier.width(88.dp),
                                            style = ui.typography.secondary.copy(lineHeight = 23.sp),
                                            fontWeight = FontWeight.Medium, color = dateColor, textAlign = TextAlign.End,
                                        )
                                    } else {
                                        Spacer(Modifier.width(88.dp))
                                    }
                                    Box(Modifier.weight(1f)) {
                                        TaskRow(
                                            task,
                                            reorderable = !sortByDue,
                                            onToggle = { store.updatePlan { PlanStore.toggleTask(it, groupIndex, index) } },
                                            onEdit = { onEditTask(index) },
                                            onDelete = { store.updatePlan { PlanStore.removeTask(it, groupIndex, index) } },
                                            onMove = { d -> store.updatePlan { PlanStore.moveTask(it, groupIndex, index, d) } },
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

@Composable
private fun TaskRow(
    task: PlanTask,
    reorderable: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth()
            .hoverable(interaction)
            .background(if (hovered) Theme.Hover else Color.Transparent, RoundedCornerShape(8.dp))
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
        Row(Modifier.alpha(if (hovered) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            // 按截止排序时展示序由日期推导，手动调序无意义，隐藏 ↑↓
            if (reorderable) {
                RowAction("↑", "上移任务", canMoveUp) { onMove(-1) }
                RowAction("↓", "下移任务", canMoveDown) { onMove(+1) }
            }
            RowAction("✎", "编辑任务", true) { onEdit() }
            RowAction("✕", "删除任务", true) { onDelete() }
        }
    }
}

/** 可点勾选框：沿用 Markdown 只读勾选框的视觉（OkGreen 浅底 + ✓），改为可交互。 */
@Composable
private fun PlanCheckbox(checked: Boolean, onToggle: () -> Unit) {
    Surface(
        onClick = onToggle,
        modifier = Modifier.size(18.dp),
        shape = RoundedCornerShape(4.dp),
        color = if (checked) Theme.OkGreen.copy(alpha = 0.18f) else Theme.InputBg,
        border = BorderStroke(1.dp, if (checked) Theme.OkGreen else Theme.BorderStrong.copy(alpha = 0.7f)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (checked) {
                // 矢量勾：不依赖字体字形，任何皮肤/字号下都清晰
                val checkColor = Theme.OkGreen
                Canvas(Modifier.fillMaxSize().padding(4.dp)) {
                    val w = size.width
                    val h = size.height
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
        val task = PlanTask(text.trim(), original?.done ?: false, due)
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
