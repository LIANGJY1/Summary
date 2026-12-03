package atlas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.BugRecord
import atlas.core.BugStatus
import atlas.core.BugStore
import atlas.core.Log
import atlas.platform.Platform
import kotlinx.coroutines.delay
import java.time.LocalDate

/**
 * Bug 跟踪页（PRD FR-I1）：粘贴 ONES 工单，跟踪外部分析与解决方案，消化即学会；数据落 <库根>/atlas/bugs.md。
 * 版式：分组卡片列表——行首状态胶囊 + 编号（即 ONES 链接）+ 标题 + 添加日期；
 * 展开后详情以「内嵌抽屉」在行下方展开：三段步进器改状态、笔记只读/编辑自动保存。
 */
private val BugContentWidth = 880.dp
private val CardRadius = 16.dp

/** 只读笔记超过这个行数折叠，避免贴一段长日志把列表顶出一屏。 */
private const val NotePreviewLines = 8

/** 笔记自动保存的停顿阈值：最后一次输入后静置这么久才落盘，避免逐键写文件。 */
private const val NoteAutosaveMillis = 450L

private fun statusColor(status: BugStatus): Color = when (status) {
    BugStatus.TRACKING -> Theme.WarnOrange
    BugStatus.RESOLVED -> Theme.Accent
    BugStatus.DIGESTED -> Theme.OkGreen
}

/** 按 id 定位再改：展示序≠文件序，且列表可能并发增删，不能用展示索引直接写回。 */
private fun AppStore.patchBug(id: String, transform: (BugRecord) -> BugRecord) {
    updateBugs { b ->
        val i = BugStore.indexOfId(b, id)
        if (i < 0) b else BugStore.updateBug(b, i, transform(b.bugs[i]))
    }
}

private fun openLink(store: AppStore, link: String) {
    runCatching { Platform.openUrl(link) }
        .onFailure { Log.w("打开 ONES 链接失败 $link", it); store.showToast("打开失败：${it.message}") }
}

@Composable
fun BugView(store: AppStore) {
    val ui = atlasUiTokens()
    val board = store.bugs
    var filter by remember { mutableStateOf<BugStatus?>(null) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var editing by remember { mutableStateOf(setOf<String>()) }
    // 草稿挂在页面级：行滚出屏幕被回收或被收起时不丢未落盘的输入
    val drafts = remember { mutableStateMapOf<String, String>() }
    var pasteOpen by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var focusId by remember { mutableStateOf<String?>(null) }
    var focusEditorId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val counts = BugStore.counts(board.bugs)
    val visible = BugStore.displayOrder(board.bugs)
        .map { board.bugs[it] }
        .filter { filter == null || it.status == filter }

    fun startEdit(bug: BugRecord) {
        if (bug.id !in drafts) drafts[bug.id] = bug.note
        editing = editing + bug.id
        // 只在用户点「编辑」那一刻自动聚焦一次：行滚出屏幕被回收再滚回来时不能抢焦点、拽列表
        focusEditorId = bug.id
    }
    fun closeEdit(id: String) {
        editing = editing - id
        drafts.remove(id)
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.widthIn(max = BugContentWidth).fillMaxWidth().fillMaxHeight()
                .align(Alignment.TopCenter).padding(ui.spacing.page),
            verticalArrangement = Arrangement.spacedBy(ui.spacing.section),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Bug", style = ui.typography.pageTitle)
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { pasteOpen = true },
                        colors = ButtonDefaults.buttonColors(containerColor = Theme.Accent.copy(alpha = 0.14f), contentColor = Theme.Accent),
                    ) { Text("粘贴工单", fontWeight = FontWeight.SemiBold) }
                }
                Text("跟踪 ONES 工单的外部分析与解决方案，消化即学会。", style = ui.typography.secondary, color = Theme.Muted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                SelectChip("全部 ${board.bugs.size}", filter == null) { filter = null }
                BugStatus.values().forEach { s ->
                    SelectChip("${s.label} ${counts[s] ?: 0}", filter == s) { filter = s }
                }
            }
            when {
                board.bugs.isEmpty() -> AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Elevated) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("还没有跟踪的 bug", style = ui.typography.sectionTitle)
                        Text("点右上「粘贴工单」，把 ONES 的标题和链接整段粘进来；编号与链接自动拆出。", style = ui.typography.secondary, color = Theme.Muted)
                    }
                }
                visible.isEmpty() -> AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Elevated) {
                    Text(
                        "当前筛选下没有 bug。",
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
                        style = ui.typography.secondary, color = Theme.Muted,
                    )
                }
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f)) {
                    itemsIndexed(visible, key = { _, b -> b.id }) { position, bug ->
                        BugItem(
                            // animateItem 只能在 LazyItemScope 内调用：增删/排序变化时平滑滑动
                            modifier = Modifier.animateItem(),
                            store = store,
                            bug = bug,
                            first = position == 0,
                            last = position == visible.lastIndex,
                            expanded = bug.id in expanded,
                            editing = bug.id in editing,
                            drafts = drafts,
                            autoFocusEditor = focusEditorId == bug.id,
                            onEditorFocused = { focusEditorId = null },
                            onToggle = { expanded = if (bug.id in expanded) expanded - bug.id else expanded + bug.id },
                            onStartEdit = { startEdit(bug) },
                            onCloseEdit = { closeEdit(bug.id) },
                            onDelete = { deleting = bug.id },
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(focusId) {
        val target = focusId ?: return@LaunchedEffect
        val pos = visible.indexOfFirst { it.id == target }
        if (pos >= 0) listState.animateScrollToItem(pos)
        focusId = null
    }

    if (pasteOpen) {
        PasteDialog(
            store,
            onDismiss = { pasteOpen = false },
            onLocated = { id ->
                expanded = expanded + id
                filter = null
                focusId = id
            },
        )
    }
    deleting?.let { id ->
        val bug = board.bugs.firstOrNull { it.id == id }
        if (bug != null) {
            AlertDialog(
                onDismissRequest = { deleting = null },
                confirmButton = {
                    Button(
                        onClick = {
                            store.updateBugs { b ->
                                val i = BugStore.indexOfId(b, id)
                                if (i < 0) b else BugStore.removeBug(b, i)
                            }
                            expanded = expanded - id
                            closeEdit(id)
                            deleting = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Theme.BadRed.copy(alpha = 0.16f), contentColor = Theme.BadRed),
                    ) { Text("删除") }
                },
                dismissButton = { OutlinedButton(onClick = { deleting = null }) { Text("取消") } },
                title = { Text("删除「${bug.id}」？") },
                text = { Text("笔记会一并删除，不可恢复。不再跟踪但想留档的，把状态改为已消化即可。", style = ui.typography.secondary, color = Theme.Muted) },
            )
        }
    }
}

/**
 * 一条 bug：行头 + 内嵌抽屉。列表整体是一张分组卡片——每项自绘所属那一段的圆角与描边
 * （首项上圆角、末项下圆角），拼起来是完整卡片，卡片高度始终贴合行数。
 */
@Composable
private fun BugItem(
    modifier: Modifier = Modifier,
    store: AppStore,
    bug: BugRecord,
    first: Boolean,
    last: Boolean,
    expanded: Boolean,
    editing: Boolean,
    drafts: SnapshotStateMap<String, String>,
    autoFocusEditor: Boolean,
    onEditorFocused: () -> Unit,
    onToggle: () -> Unit,
    onStartEdit: () -> Unit,
    onCloseEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val chevron by animateFloatAsState(if (expanded) 90f else 0f, label = "chevron")
    val outline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
    val shape = when {
        first && last -> RoundedCornerShape(CardRadius)
        first -> RoundedCornerShape(topStart = CardRadius, topEnd = CardRadius)
        last -> RoundedCornerShape(bottomStart = CardRadius, bottomEnd = CardRadius)
        else -> RectangleShape
    }
    Column(
        modifier.fillMaxWidth()
            .clip(shape)
            .background(Theme.Elevated)
            .groupCardChrome(first = first, last = last, color = outline),
    ) {
        if (!first) VDivider()
        Row(
            Modifier.fillMaxWidth()
                .clickable(interactionSource = interaction, indication = null) { onToggle() }
                // 展开态常驻高亮：行头与下方抽屉读作一体，不靠悬停才知道属于谁
                .background(when { expanded -> Theme.Selected; hovered -> Theme.Hover; else -> Color.Transparent })
                .padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusChip(bug.status.label, statusColor(bug.status))
            IdLink(bug.id, enabled = bug.link.isNotEmpty()) { openLink(store, bug.link) }
            Text(
                bug.title,
                Modifier.weight(1f),
                style = ui.typography.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (bug.status == BugStatus.DIGESTED) Theme.Muted else MaterialTheme.colorScheme.onSurface,
            )
            bug.added?.let { Text(it.toString(), style = ui.typography.caption, color = Theme.Muted) }
            Icon(
                TreeChevronIcon,
                contentDescription = if (expanded) "收起详情" else "展开详情",
                modifier = Modifier.size(14.dp).graphicsLayer { rotationZ = chevron },
                tint = Theme.Muted,
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(200)) + fadeIn(tween(200)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(160)),
        ) {
            Column(Modifier.fillMaxWidth().background(Theme.Panel)) {
                VDivider()
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        StatusStepper(bug.status) { s ->
                            store.patchBug(bug.id) { it.copy(status = s) }
                            store.showToast("${bug.id} 已标记${s.label}")
                        }
                        Spacer(Modifier.weight(1f))
                        val tight = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        TextButton(
                            enabled = bug.link.isNotEmpty(),
                            onClick = { openLink(store, bug.link) },
                            contentPadding = tight,
                        ) { Text("打开 ONES ↗", fontSize = 13.sp) }
                        TextButton(
                            onClick = { if (editing) onCloseEdit() else onStartEdit() },
                            contentPadding = tight,
                        ) {
                            Text(
                                if (editing) "完成" else "编辑笔记",
                                fontSize = 13.sp,
                                fontWeight = if (editing) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                        // 破坏性操作收进抽屉、低强调，不放在列表行里防误触
                        TextButton(
                            onClick = onDelete,
                            contentPadding = tight,
                            colors = ButtonDefaults.textButtonColors(contentColor = Theme.Muted),
                        ) { Text("删除", fontSize = 13.sp) }
                    }
                    when {
                        editing -> NoteEditor(store, bug, drafts, autoFocus = autoFocusEditor, onFocused = onEditorFocused, onClose = onCloseEdit)
                        bug.note.isBlank() -> GhostNote(onClick = onStartEdit)
                        else -> NoteText(bug.note)
                    }
                }
            }
        }
    }
}

/** 分组卡片的分段描边：首项画上圆角、末项画下圆角、每项画左右边，拼起来是一张完整卡片。 */
private fun Modifier.groupCardChrome(first: Boolean, last: Boolean, color: Color): Modifier = drawBehind {
    val w = size.width
    val h = size.height
    val r = CardRadius.toPx()
    val sw = 1.dp.toPx()
    val half = sw / 2
    val stroke = Stroke(sw)
    val top = if (first) r else 0f
    val bottom = if (last) h - r else h
    val arc = r - half
    drawLine(color, Offset(half, top), Offset(half, bottom), strokeWidth = sw)
    drawLine(color, Offset(w - half, top), Offset(w - half, bottom), strokeWidth = sw)
    if (first) {
        drawLine(color, Offset(r, half), Offset(w - r, half), strokeWidth = sw)
        drawArc(color, topLeft = Offset(half, half), size = Size(arc * 2, arc * 2), startAngle = 180f, sweepAngle = 90f, useCenter = false, style = stroke)
        drawArc(color, topLeft = Offset(w - arc * 2 - half, half), size = Size(arc * 2, arc * 2), startAngle = 270f, sweepAngle = 90f, useCenter = false, style = stroke)
    }
    if (last) {
        drawLine(color, Offset(r, h - half), Offset(w - r, h - half), strokeWidth = sw)
        drawArc(color, topLeft = Offset(half, h - arc * 2 - half), size = Size(arc * 2, arc * 2), startAngle = 90f, sweepAngle = 90f, useCenter = false, style = stroke)
        drawArc(color, topLeft = Offset(w - arc * 2 - half, h - arc * 2 - half), size = Size(arc * 2, arc * 2), startAngle = 0f, sweepAngle = 90f, useCenter = false, style = stroke)
    }
}

/** 虚线描边：空笔记的「邀请态」——一眼是可点的占位，而不是输入框。 */
private fun Modifier.dashedBorder(color: Color, radius: Dp): Modifier = drawBehind {
    drawRoundRect(
        color = color,
        cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
        style = Stroke(
            width = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()), 0f),
        ),
    )
}

/**
 * 编号即链接：悬停下划线 + 手型 + 「↗」后缀，点编号直接开 ONES，行内不再放悬停动作。
 * 不加 TooltipArea：它是树内 Layout 而非弹层，在裁剪过的列表项里贴边会被切掉半截。
 */
@Composable
private fun IdLink(id: String, enabled: Boolean, onClick: () -> Unit) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val linked = hovered && enabled
    Row(
        Modifier.width(100.dp)
            .clip(RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, interactionSource = interaction, indication = null) { onClick() }
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .background(if (linked) Theme.Hover else Color.Transparent, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            id,
            Modifier.weight(1f, fill = false),
            style = ui.typography.secondary,
            fontWeight = FontWeight.Medium,
            color = if (linked) MaterialTheme.colorScheme.onSurface else Theme.Muted,
            textDecoration = if (linked) TextDecoration.Underline else null,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (enabled) Text("↗", fontSize = 10.sp, color = Theme.Muted.copy(alpha = 0.8f))
    }
}

/** 三段步进器：与顶部筛选胶囊形态区分，表达「线性推进」而非「筛选」。 */
@Composable
private fun StatusStepper(current: BugStatus, onChange: (BugStatus) -> Unit) {
    val border = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.68f)
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.height(IntrinsicSize.Min).clip(shape).border(1.dp, border, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BugStatus.values().forEachIndexed { i, s ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(border))
            val active = s == current
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Box(
                Modifier
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null) { onChange(s) }
                    .background(
                        when {
                            active -> Theme.Selected
                            hovered -> Theme.Hover
                            else -> Color.Transparent
                        },
                    )
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    s.label,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (active) Theme.Accent else if (hovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
                )
            }
        }
    }
}

/** 空笔记邀请态：虚线框 + 一行引导，点击进入编辑。 */
@Composable
private fun GhostNote(onClick: () -> Unit) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = interaction, indication = null) { onClick() }
            .background(if (hovered) Theme.Hover else Color.Transparent)
            .dashedBorder(Theme.Muted.copy(alpha = if (hovered) 0.7f else 0.38f), radius = 10.dp)
            .padding(horizontal = 14.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("＋", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Theme.Accent)
        Text("写下外部分析、解决方案与自己的理解", style = ui.typography.secondary, color = Theme.Muted)
    }
}

/** 只读笔记：可选中复制；超过预览行数折叠，展开/收起。 */
@Composable
private fun NoteText(note: String) {
    val ui = atlasUiTokens()
    var showAll by remember(note) { mutableStateOf(false) }
    var overflowed by remember(note) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SelectionContainer {
            Text(
                note,
                style = ui.typography.body,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (showAll) Int.MAX_VALUE else NotePreviewLines,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!showAll) overflowed = it.hasVisualOverflow },
            )
        }
        if (overflowed) {
            TextButton(
                onClick = { showAll = !showAll },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) { Text(if (showAll) "收起" else "展开全文", fontSize = 13.sp, color = Theme.Accent) }
        }
    }
}

/**
 * 笔记编辑态：自动保存，没有保存/取消按钮——停顿 [NoteAutosaveMillis] 后落盘，离开时兜底 flush。
 * 不监听焦点变化：避免「刚打开就被失焦回调关掉」一类抖动。
 */
@Composable
private fun NoteEditor(
    store: AppStore,
    bug: BugRecord,
    drafts: SnapshotStateMap<String, String>,
    autoFocus: Boolean,
    onFocused: () -> Unit,
    onClose: () -> Unit,
) {
    val ui = atlasUiTokens()
    var draft by remember(bug.id) { mutableStateOf(drafts[bug.id] ?: bug.note) }
    val latestDraft by rememberUpdatedState(draft)
    val latestNote by rememberUpdatedState(bug.note)
    val focus = remember { FocusRequester() }

    fun save(text: String) {
        val normalized = text.trim()
        if (normalized != latestNote) store.patchBug(bug.id) { it.copy(note = normalized) }
    }

    LaunchedEffect(draft, bug.note) {
        if (draft.trim() != bug.note) {
            delay(NoteAutosaveMillis)
            save(draft)
        }
    }
    // 停顿阈值内就收起/滚出屏幕：退出组合时把最后的输入补写进去
    DisposableEffect(Unit) {
        onDispose { save(latestDraft) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                drafts[bug.id] = it
            },
            modifier = Modifier.fillMaxWidth()
                .focusRequester(focus)
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onClose(); true } else false
                },
            minLines = 4,
            maxLines = 16,
            textStyle = ui.typography.body,
            placeholder = { Text("外部分析、解决方案、自己的理解", style = ui.typography.secondary) },
            shape = RoundedCornerShape(10.dp),
            colors = bugFieldColors(),
        )
        Text("自动保存 · Esc 关闭", style = ui.typography.caption, color = Theme.Muted)
    }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            runCatching { focus.requestFocus() }
            onFocused()
        }
    }
}

@Composable
private fun PasteDialog(store: AppStore, onDismiss: () -> Unit, onLocated: (String) -> Unit) {
    val ui = atlasUiTokens()
    var text by remember { mutableStateOf("") }
    val parsed = BugStore.parsePaste(text)
    val duplicate = parsed != null && BugStore.indexOfId(store.bugs, parsed.id) >= 0
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                enabled = parsed != null,
                onClick = {
                    val p = parsed ?: return@Button
                    if (!duplicate) {
                        store.updateBugs { BugStore.addBug(it, p, LocalDate.now()) }
                        store.showToast("已添加 ${p.id}")
                    } else {
                        store.showToast("已存在，已定位")
                    }
                    onLocated(p.id)
                    onDismiss()
                },
            ) { Text(if (duplicate) "定位已有" else "添加") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } },
        title = { Text("粘贴 ONES 工单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    textStyle = ui.typography.body,
                    placeholder = { Text("把工单标题和链接整段粘进来，例如：\nSIR-0000 [模块] 描述\nhttps://…/issue/SIR-0000", style = ui.typography.secondary) },
                    shape = RoundedCornerShape(10.dp),
                    colors = bugFieldColors(),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = {
                            val clip = Platform.getClipboardText()
                            if (clip.isNullOrBlank()) store.showToast("剪贴板为空") else text = clip
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("粘贴剪贴板", fontSize = 13.sp, color = Theme.Muted) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        when {
                            text.isNotBlank() && parsed == null -> Text("没识别到 ONES 链接（需含 /issue/编号）", fontSize = 11.sp, color = Theme.BadRed, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            duplicate -> Text("该编号已存在，将定位到已有条目", fontSize = 11.sp, color = Theme.WarnOrange, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            parsed != null -> Text("编号 ${parsed.id} · ${parsed.title}", style = ui.typography.caption, color = Theme.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
    )
}

/** 筛选/状态共用胶囊：NavTab 视觉语言（Selected 底 + Accent 字）。 */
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
private fun bugFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Theme.InputBg,
    unfocusedContainerColor = Theme.InputBg,
    focusedBorderColor = Theme.Accent.copy(alpha = 0.6f),
    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.68f),
    cursorColor = Theme.Accent,
)
