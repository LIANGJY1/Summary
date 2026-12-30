@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package atlas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atlas.AppStore
import atlas.SourceQuestionGitDiff
import atlas.sourceQuestionGitKey
import atlas.core.KnowledgeTree
import atlas.core.KnowledgeTreeNode
import atlas.core.Log
import atlas.core.QuestionReorder
import atlas.core.QuestionTags
import atlas.core.ReorderSlot
import atlas.core.QuestionStatus
import atlas.core.SourceQuestions
import atlas.core.TextDiff
import atlas.platform.Platform
import atlas.platform.PlatformTooltip

/** 浏览页与移动题库共用同一套标题、目录入口和间距。 */
@Composable
private fun MobileReaderHeader(
    title: String,
    count: String,
    path: String,
    onSearch: () -> Unit,
    onTree: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = atlasUiTokens().typography.sectionTitle, color = Theme.MdH1)
        Spacer(Modifier.width(8.dp))
        Text(count, style = atlasUiTokens().typography.caption, color = Theme.Muted)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onSearch) { Text("⌕", fontSize = 27.sp, color = Theme.Accent) }
        IconButton(onClick = onTree) { Text("☷", fontSize = 24.sp, color = Theme.Accent) }
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onTree).padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("目录", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Theme.Accent)
        Spacer(Modifier.width(10.dp))
        Text(
            path.removePrefix("knowledge-base/"),
            Modifier.weight(1f), fontSize = 12.sp, color = Theme.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
}

/** Android 题目阅读使用独立全屏层，避免长答案挤在列表卡片的内缩列里。 */
@Composable
private fun MobileQuestionReaderDialog(
    entry: SourceQuestions.Entry,
    entries: List<SourceQuestions.Entry>,
    onDismiss: () -> Unit,
    onSelect: (SourceQuestions.Entry) -> Unit,
) {
    val index = entries.indexOfFirst { sourceQuestionKey(it) == sourceQuestionKey(entry) }.coerceAtLeast(0)
    val page = buildString {
        append("## Q${entry.number}\n\n")
        append(entry.question)
        append("\n\n---\n\n## 答案\n\n")
        append(entry.answer.ifBlank { "暂无答案。" })
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.fillMaxSize(),
            shape = RoundedCornerShape(0.dp),
            color = Theme.Panel,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                        Text("‹ 返回", fontSize = 15.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Q${entry.number}", fontWeight = FontWeight.SemiBold, color = Theme.MdH1)
                        Text(
                            entry.sourcePath.substringAfterLast('/'),
                            fontSize = 11.sp,
                            color = Theme.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text("${index + 1} / ${entries.size}", fontSize = 12.sp, color = Theme.Muted)
                    TextButton(
                        onClick = { entries.getOrNull(index - 1)?.let(onSelect) },
                        enabled = index > 0,
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 4.dp),
                    ) { Text("‹", fontSize = 25.sp) }
                    TextButton(
                        onClick = { entries.getOrNull(index + 1)?.let(onSelect) },
                        enabled = index < entries.lastIndex,
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 4.dp),
                    ) { Text("›", fontSize = 25.sp) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                LazyMarkdownText(
                    page,
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** Android 阅读入口：知识库中的全部 Markdown 文档均可浏览，不要求配置题目映射。 */
@Composable
fun MobileKnowledgeReader(store: AppStore) {
    val documents = store.knowledgeDocuments.toList()
    val directories = store.knowledgeDirectories.toList()
    val tree = remember(documents, directories) { KnowledgeTree.build(documents, directories) }
    var showTree by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var expandedDirs by remember { mutableStateOf(setOf("knowledge-base")) }
    var contentHits by remember { mutableStateOf<List<AppStore.KnowledgeDocumentSearchHit>>(emptyList()) }
    val nameResults = remember(documents, query) {
        if (query.isBlank()) emptyList() else documents.filter { it.contains(query.trim(), ignoreCase = true) }
    }

    LaunchedEffect(showSearch, query, documents) {
        if (!showSearch || query.trim().length < 2) {
            contentHits = emptyList()
        } else {
            kotlinx.coroutines.delay(220)
            contentHits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                store.searchKnowledgeDocuments(query, documents)
            }
        }
    }

    LaunchedEffect(documents, store.mobileBrowsePath) {
        if (store.mobileBrowsePath.isBlank()) {
            store.mobileBrowsePath = store.selectedSourcePath.takeIf { it in documents } ?: documents.firstOrNull().orEmpty()
        }
        val browsePath = store.mobileBrowsePath
        if (browsePath in documents && store.selectedSourcePath != browsePath) store.selectSourceDocument(browsePath)
        if (browsePath.isNotBlank()) expandedDirs = expandedDirs + KnowledgeTree.ancestorPaths(browsePath)
    }

    Column(Modifier.fillMaxSize().background(Theme.Panel)) {
        MobileReaderHeader(
            title = "知识库",
            count = "${documents.size} 篇",
            path = store.selectedSourcePath,
            onSearch = { query = ""; showSearch = true },
            onTree = { showTree = true },
        )
        if (documents.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("知识库中没有 Markdown 文档", color = Theme.Muted)
            }
        } else if (store.selectedDocumentContent.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("正在载入文档…", color = Theme.Muted)
            }
        } else {
            LazyMarkdownText(
                store.selectedDocumentContent,
                Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 14.dp),
            )
        }
    }

    if (showTree) {
        Dialog(onDismissRequest = { showTree = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.90f),
                shape = MaterialTheme.shapes.large,
                color = Theme.Panel,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("知识库目录", fontWeight = FontWeight.Bold, color = Theme.MdH1)
                            Text("${documents.size} 篇文档 · ${directories.size} 个子目录", fontSize = 12.sp, color = Theme.Muted)
                        }
                        TextButton(onClick = { showTree = false }) { Text("关闭") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        item(key = "reader-${tree.path}") {
                            KnowledgeTreeNodeView(
                                node = tree,
                                depth = 0,
                                expandedDirs = expandedDirs,
                                selectedPath = store.selectedSourcePath,
                                compact = true,
                                onToggleDirectory = { path ->
                                    expandedDirs = if (path in expandedDirs) expandedDirs - path else expandedDirs + path
                                },
                                onSelectFile = { path ->
                                    store.mobileBrowsePath = path
                                    store.selectSourceDocument(path)
                                    showTree = false
                                },
                                onRename = {},
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSearch) {
        Dialog(onDismissRequest = { showSearch = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(
                Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.78f),
                shape = MaterialTheme.shapes.large,
                color = Theme.Panel,
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("搜索文档", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Theme.MdH1)
                        TextButton(onClick = { showSearch = false }) { Text("关闭") }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("输入文件名或路径") },
                    )
                    Spacer(Modifier.height(8.dp))
                    val hitByPath = contentHits.associateBy { it.path }
                    val shown = if (query.isBlank()) documents else (nameResults + contentHits.map { it.path }).distinct()
                    Text(if (query.isBlank()) "共 ${documents.size} 篇文档" else "匹配 ${shown.size} 篇文档", fontSize = 12.sp, color = Theme.Muted)
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(shown, key = { it }) { path ->
                            Column(
                                Modifier.fillMaxWidth().clickable {
                                    store.mobileBrowsePath = path
                                    store.selectSourceDocument(path)
                                    showSearch = false
                                }.padding(horizontal = 8.dp, vertical = 10.dp),
                            ) {
                                Text(path.substringAfterLast('/'), fontWeight = FontWeight.Medium, color = Theme.MdH1, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(path.removePrefix("knowledge-base/"), fontSize = 11.sp, color = Theme.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                hitByPath[path]?.snippet?.takeIf { it.isNotBlank() }?.let {
                                    Text(it, fontSize = 11.sp, color = Theme.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        }
                    }
                }
            }
        }
    }
}

/** 同源题库卡在 1040dp 页面列内保留每侧 24dp 留白。 */
private val SourceQuestionContentWidth = 992.dp

/** 同源题目页：左侧映射 knowledge-base 文档，题目内容直接来自当前源 Markdown。 */
private sealed interface SourceDocumentItem {
    val startOffset: Int

    data class Question(val entry: SourceQuestions.Entry) : SourceDocumentItem {
        override val startOffset: Int get() = entry.startOffset
    }

    data class Section(val heading: SourceQuestions.SectionHeading) : SourceDocumentItem {
        override val startOffset: Int get() = heading.startOffset
    }
}

private enum class QuestionSearchScope(val label: String) {
    CURRENT("当前文件"),
    ALL("整个目录树"),
}

private enum class QuestionStatusFilter(val label: String, val status: QuestionStatus?) {
    ALL("全部", null),
    TODO("待学习", QuestionStatus.TODO),
    LEARNING("学习中", QuestionStatus.LEARNING),
    DONE("已完成", QuestionStatus.DONE),
}

internal enum class QuestionLeadingSlot {
    STATUS,
    BATCH_SELECTION,
    REORDER_POSITION,
}

internal fun questionLeadingSlot(batchTagMode: Boolean, reorderMode: Boolean): QuestionLeadingSlot = when {
    batchTagMode -> QuestionLeadingSlot.BATCH_SELECTION
    reorderMode -> QuestionLeadingSlot.REORDER_POSITION
    else -> QuestionLeadingSlot.STATUS
}

internal fun reorderPositionFontSizeSp(position: Int): Float = when {
    position >= 1_000 -> 8f
    position >= 100 -> 9f
    else -> 11f
}

internal data class QuestionCardHorizontalMetrics(
    val cardStartInsetDp: Float,
    val statusSlotWidthDp: Float,
    val statusGapDp: Float,
    val contentEndDp: Float,
) {
    val contentStartDp: Float get() = cardStartInsetDp + statusSlotWidthDp + statusGapDp

    fun contentWidthDp(cardWidthDp: Float): Float =
        (cardWidthDp - contentStartDp - contentEndDp).coerceAtLeast(0f)
}

private val sourceQuestionCardHorizontalMetrics = QuestionCardHorizontalMetrics(
    cardStartInsetDp = 16f,
    statusSlotWidthDp = 24f,
    statusGapDp = 12f,
    contentEndDp = 24f,
)

internal fun questionCardHorizontalMetrics(): QuestionCardHorizontalMetrics = sourceQuestionCardHorizontalMetrics

/** 列表 key 必须区分同一源文件中重复题号的不同题目。 */
internal fun sourceQuestionKey(entry: SourceQuestions.Entry): String =
    "${entry.sourcePath}#${entry.startOffset}"

/** 搜索面板打开时结果一律默认收起，避免先前展开的题卡霸屏；点选搜索结果后再在目标文档中展开。 */
internal fun isQuestionExpanded(entryKey: String, expanded: Set<String>, searchVisible: Boolean): Boolean =
    !searchVisible && entryKey in expanded

/** 当前可见列表中处于展开态的题目数；搜索态恒为 0。 */
internal fun visibleExpandedCount(visibleKeys: Collection<String>, expanded: Set<String>, searchVisible: Boolean): Int =
    if (searchVisible || expanded.isEmpty()) 0 else visibleKeys.count { it in expanded }

internal fun adjacentQuestionIndex(currentIndex: Int, total: Int, delta: Int): Int? {
    val next = currentIndex + delta
    return next.takeIf { total > 0 && it in 0 until total }
}

internal fun safeQuestionIndex(currentIndex: Int, total: Int): Int? =
    currentIndex.takeIf { total > 0 }?.coerceIn(0, total - 1)

internal fun canNavigateQuestionEditor(isSaving: Boolean, targetIndex: Int, total: Int): Boolean =
    !isSaving && targetIndex in 0 until total

/** 外部改动后优先按题目身份找新快照；题面被改时退回同源文档中的原题号。 */
internal fun latestQuestionEntryAfterConflict(
    entries: List<SourceQuestions.Entry>,
    stale: SourceQuestions.Entry,
): SourceQuestions.Entry? = entries.firstOrNull { it.sourcePath == stale.sourcePath && it.id == stale.id }
    ?: entries.firstOrNull { it.sourcePath == stale.sourcePath && it.number == stale.number }

@Composable
fun QuestionSection(store: AppStore, rootFocus: FocusRequester, isActiveTab: Boolean = true) {
    val ui = atlasUiTokens()
    val cardHorizontal = questionCardHorizontalMetrics()
    val compact = Platform.windowWidthDp() < 600.dp
    var query by remember { mutableStateOf("") }
    var treeQuery by remember { mutableStateOf("") }
    var treeSearchExpansion by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedDirs by remember { mutableStateOf(setOf("knowledge-base")) }
    var renameTarget by remember { mutableStateOf<KnowledgeTreeNode?>(null) }
    var editingEntry by remember { mutableStateOf<SourceQuestions.Entry?>(null) }
    var deletingEntry by remember { mutableStateOf<SourceQuestions.Entry?>(null) }
    var movingEntry by remember { mutableStateOf<SourceQuestions.Entry?>(null) }
    var showCreateSingle by remember { mutableStateOf(false) }
    var showCreateBatch by remember { mutableStateOf(false) }
    var showMoreActions by remember { mutableStateOf(false) }
    var statusMenuTarget by remember { mutableStateOf<String?>(null) }
    var searchScope by remember { mutableStateOf(QuestionSearchScope.ALL) }
    var statusFilter by remember { mutableStateOf(QuestionStatusFilter.ALL) }
    var sidebarExpanded by remember { mutableStateOf(true) }
    var sidebarWidth by remember { mutableStateOf(320.dp) }
    var sidebarDragging by remember { mutableStateOf(false) }
    var showMobileTree by remember { mutableStateOf(false) }
    var mobileReaderEntry by remember { mutableStateOf<SourceQuestions.Entry?>(null) }
    var reorderMode by remember { mutableStateOf(false) }
    var reorderMultiSelect by remember { mutableStateOf(false) }
    var batchTagMode by remember { mutableStateOf(false) }
    var selectedQuestionKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBatchTagDialog by remember { mutableStateOf(false) }
    var batchTagText by remember { mutableStateOf("") }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var draggingGroupIndices by remember { mutableStateOf<List<Int>>(emptyList()) }
    var dragTargetIndex by remember { mutableStateOf<Int?>(null) }
    var dragPointerY by remember { mutableStateOf(0f) }
    var dragGrabOffset by remember { mutableStateOf(0f) }
    // 搜索栏可由页面按钮或键盘快捷键打开，状态在 store 中跨页签保留。
    // 收起即清词与范围——否则会留下看不见的过滤条件继续生效。
    val searchFocusRequester = remember { FocusRequester() }
    // 搜索区与页面根的窗口坐标：供"点击搜索区之外自动收起"判定
    var searchRectInWindow by remember { mutableStateOf<Rect?>(null) }
    var pageOriginInWindow by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(store.questionSearchVisible.value) {
        if (store.questionSearchVisible.value) {
            expanded = emptySet()
            searchFocusRequester.requestFocus()
        } else {
            query = ""
            searchScope = QuestionSearchScope.ALL
            statusFilter = QuestionStatusFilter.ALL
            // 收起可能来自键盘、点击外部等多条路径，但都汇到这一个状态：无论哪条都要把焦点
            // 交还根节点——焦点悬空后后续按键到不了任何处理层，搜索快捷键会"失灵"
            runCatching { rootFocus.requestFocus() }
        }
    }
    // 拖拽几何一律现读 layoutInfo：它只含本帧已组合的项，随滚动自然失效，不会残留陈旧坐标。
    // 绝不要为它再挂一份逐卡缓存——卡片滚出组合范围后缓存会冻结，目标位次就会跟着漂移。
    val listState = rememberLazyListState()
    val rowSpacingPx = with(LocalDensity.current) { 6.dp.toPx() }
    var listViewportHeight by remember { mutableStateOf(0f) }
    // AppStore 在原地 clear/addAll 题目列表；取不可变快照作为缓存与手势 key，确保换文档后失效。
    val sourceQuestionsFromStore = store.sourceQuestions.toList()
    val sourceQuestionsSnapshot = if (compact) {
        remember(store.selectedSourcePath, store.selectedDocumentContent) {
            SourceQuestions.parse(
                store.selectedSourcePath,
                store.selectedDocumentContent,
                listOf(store.selectedSourcePath),
            )
        }
    } else sourceQuestionsFromStore
    val sourceSectionsSnapshot = if (compact) {
        remember(store.selectedSourcePath, store.selectedDocumentContent) {
            SourceQuestions.parseSections(store.selectedSourcePath, store.selectedDocumentContent, listOf(store.selectedSourcePath))
        }
    } else store.sourceSections.toList()
    LaunchedEffect(store.selectedSourcePath) {
        batchTagMode = false
        selectedQuestionKeys = emptySet()
        showBatchTagDialog = false
    }
    LaunchedEffect(sourceQuestionsSnapshot) {
        if (batchTagMode) {
            batchTagMode = false
            selectedQuestionKeys = emptySet()
            showBatchTagDialog = false
        }
    }
    LaunchedEffect(query) {
        if (query.isNotBlank()) {
            expanded = emptySet()
            batchTagMode = false
            selectedQuestionKeys = emptySet()
        }
    }
    // 全目录结果只在搜索栏可见时占用题库主列表；收起搜索后主列表必须回到侧栏选中的文档。
    val directorySearchActive = store.questionSearchVisible.value && searchScope == QuestionSearchScope.ALL
    LaunchedEffect(directorySearchActive) {
        if (directorySearchActive) {
            batchTagMode = false
            selectedQuestionKeys = emptySet()
            showBatchTagDialog = false
            reorderMode = false
            reorderMultiSelect = false
            draggingKey = null
            dragTargetIndex = null
        }
    }
    val searchPool = if (directorySearchActive) {
        if (compact) store.allKnowledgeQuestions else store.allSourceQuestions
    } else sourceQuestionsSnapshot
    val searchResults = if (query.isBlank()) searchPool else searchPool.filter { entry ->
        entry.question.contains(query.trim(), ignoreCase = true) ||
            entry.tags.any { it.contains(query.trim(), ignoreCase = true) }
    }
    val visible = searchResults.filter { entry ->
        statusFilter.status == null || entry.status == statusFilter.status
    }
    // layoutInfo 的下标是 documentItems 的下标，其中夹着章节行，与题目下标并不一致；
    // 一律经 key 换算，避免「非排序模式下多出章节行」导致位次整体错位。
    val questionIndexByKey = remember(sourceQuestionsSnapshot) {
        sourceQuestionsSnapshot.mapIndexed { index, entry -> sourceQuestionKey(entry) to index }.toMap()
    }
    val canReorderList = reorderMode && !directorySearchActive && query.isBlank() &&
        statusFilter == QuestionStatusFilter.ALL && visible.size == sourceQuestionsSnapshot.size
    val selectedEntries = sourceQuestionsSnapshot.filter { sourceQuestionKey(it) in selectedQuestionKeys }
    val reorderSelectionIndices = selectedQuestionKeys.mapNotNull(questionIndexByKey::get).sorted()
    val reorderSelectionIsContiguous = reorderSelectionIndices.isNotEmpty() &&
        reorderSelectionIndices.zipWithNext().all { (left, right) -> right == left + 1 }

    fun toggleBatchSelection(key: String) {
        selectedQuestionKeys = if (key in selectedQuestionKeys) selectedQuestionKeys - key else selectedQuestionKeys + key
    }
    val allVisibleQuestionsSelected = visible.isNotEmpty() &&
        visible.all { sourceQuestionKey(it) in selectedQuestionKeys }
    val dragging = reorderMode && !directorySearchActive && draggingKey != null &&
        query.isBlank() && statusFilter == QuestionStatusFilter.ALL
    val renderedQuestions = if (dragging) {
        val groupKeys = draggingGroupIndices.mapNotNull { sourceQuestionsSnapshot.getOrNull(it)?.let(::sourceQuestionKey) }.toSet()
        val moving = visible.filter { sourceQuestionKey(it) in groupKeys }
        val remaining = visible.filterNot { sourceQuestionKey(it) in groupKeys }
        val to = dragTargetIndex
        if (moving.isNotEmpty() && to != null && to in 0..remaining.size) {
            remaining.toMutableList().apply { addAll(to, moving) }
        } else visible
    } else visible
    val latestRenderedQuestions by rememberUpdatedState(renderedQuestions)
    val documentItems = buildList<SourceDocumentItem> {
        renderedQuestions.forEach { add(SourceDocumentItem.Question(it)) }
        if (query.isBlank() && !directorySearchActive && statusFilter == QuestionStatusFilter.ALL && !dragging) {
            sourceSectionsSnapshot.forEach { add(SourceDocumentItem.Section(it)) }
        }
    }
        // 兜底去重：并发重载的竞态若漏进重复条目，key 冲突会让整个列表崩溃
        .distinctBy {
            when (it) {
                is SourceDocumentItem.Question -> sourceQuestionKey(it.entry)
                is SourceDocumentItem.Section -> "section:${it.heading.startOffset}"
            }
        }
        .let { items ->
            // 拖拽中必须保持实时渲染顺序；按 startOffset 排序会把顺序打回文档序，其他卡片永远不动
            when {
                dragging -> items
                directorySearchActive -> items.sortedWith(
                    compareBy<SourceDocumentItem> {
                        when (it) {
                            is SourceDocumentItem.Question -> it.entry.sourcePath
                            is SourceDocumentItem.Section -> ""
                        }
                    }.thenBy { it.startOffset },
                )
                else -> items.sortedBy { it.startOffset }
            }
        }
    val mappedDocuments = remember(store.knowledgeDocuments.toList(), store.settings.sourceQuestionPaths) {
        SourceQuestions.supportedDocuments(store.knowledgeDocuments, store.settings.sourceQuestionPaths)
    }
    val mappedReadmeDocuments = remember(store.knowledgeDocuments.toList(), store.settings.sourceQuestionPaths) {
        SourceQuestions.supportedReadmeDocuments(store.knowledgeDocuments, store.settings.sourceQuestionPaths)
    }
    val allDocuments = store.knowledgeDocuments.toList()
    val treeDocuments = remember(compact, allDocuments, mappedDocuments, mappedReadmeDocuments) {
        if (compact) allDocuments else (mappedDocuments + mappedReadmeDocuments).distinct().sorted()
    }
    val directorySnapshot = store.knowledgeDirectories.toList()
    val knowledgeTree = remember(treeDocuments, directorySnapshot) {
        KnowledgeTree.build(treeDocuments, directorySnapshot)
    }
    val filteredKnowledgeTree = remember(knowledgeTree, treeQuery) {
        KnowledgeTree.filter(knowledgeTree, treeQuery)
    }
    val treeVisibleExpandedDirs = remember(knowledgeTree, treeQuery, expandedDirs, treeSearchExpansion) {
        if (treeQuery.isBlank()) expandedDirs
        else KnowledgeTree.searchAncestorDirectoryPaths(knowledgeTree, treeQuery) +
            treeSearchExpansion?.takeIf { it.first == treeQuery }?.second.orEmpty()
    }
    val selectedMappedDocument = store.selectedSourcePath.takeIf { it in mappedDocuments }.orEmpty()
    val canBatchTag = selectedMappedDocument.isNotBlank() && !directorySearchActive && !reorderMode && query.isBlank() &&
        statusFilter == QuestionStatusFilter.ALL &&
        SourceQuestions.isSupportedPath(store.selectedSourcePath, store.settings.sourceQuestionPaths)
    val selectedReadmeDocument = store.selectedSourcePath.takeIf { it in mappedReadmeDocuments }
    var readmeEditing by remember(selectedReadmeDocument) { mutableStateOf(false) }
    var readmeSaveStatus by remember(selectedReadmeDocument) { mutableStateOf<Pair<String, Boolean>?>(null) }
    LaunchedEffect(selectedReadmeDocument) {
        if (selectedReadmeDocument != null) store.questionSearchVisible.value = false
    }
    LaunchedEffect(compact, allDocuments, mappedDocuments, store.selectedSourcePath, store.mobileQuestionPath) {
        if (compact && allDocuments.isNotEmpty()) {
            val target = store.mobileQuestionPath.takeIf { it in allDocuments }
                ?: store.selectedSourcePath.takeIf { it in mappedDocuments }
                ?: mappedDocuments.firstOrNull()
                ?: allDocuments.first()
            if (store.mobileQuestionPath != target) store.mobileQuestionPath = target
            if (store.selectedSourcePath != target) store.selectSourceDocument(target)
        }
    }

    fun locateSource(path: String) {
        expandedDirs = expandedDirs + setOf("knowledge-base") + KnowledgeTree.ancestorPaths(path)
        if (compact && path in allDocuments) store.mobileQuestionPath = path
        store.selectSourceDocument(path)
    }

    fun openOrToggleQuestion(entry: SourceQuestions.Entry, key: String, isExpanded: Boolean) {
        locateSource(entry.sourcePath)
        if (compact) {
            mobileReaderEntry = entry
            store.questionSearchVisible.value = false
        } else {
            expanded = if (isExpanded) expanded - key else expanded + key
        }
    }

    fun resolveDragTarget() {
        val key = draggingKey ?: return
        val base = sourceQuestionsSnapshot
        val currentQuestions = latestRenderedQuestions
        val draggedIndex = currentQuestions.indexOfFirst { sourceQuestionKey(it) == key }
        if (draggedIndex < 0 || draggingGroupIndices.isEmpty()) return
        val groupStart = draggingGroupIndices.first()
        val grabbedOffset = (questionIndexByKey[key] ?: groupStart) - groupStart
        val target = QuestionReorder.resolveTargetIndex(
            current = draggedIndex,
            grabY = dragPointerY - dragGrabOffset,
            slots = listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                val itemKey = info.key as? String ?: return@mapNotNull null
                val questionIndex = currentQuestions.indexOfFirst { sourceQuestionKey(it) == itemKey }
                    .takeIf { it >= 0 } ?: return@mapNotNull null
                ReorderSlot(questionIndex, info.offset.toFloat(), info.size)
            },
            total = base.size,
            hysteresis = rowSpacingPx / 2f,
        )
        val nextGroupStart = (target - grabbedOffset).coerceIn(0, base.size - draggingGroupIndices.size)
        if (nextGroupStart != dragTargetIndex) dragTargetIndex = nextGroupStart
    }

    LaunchedEffect(store.selectedSourcePath, mappedDocuments) {
        expandedDirs = expandedDirs + KnowledgeTree.ancestorPaths(store.selectedSourcePath)
    }

    val treeWidth by animateDpAsState(
        targetValue = if (sidebarExpanded) sidebarWidth else 0.dp,
        // 拖拽调宽时 snap 跟手，收起/展开仍走 tween
        animationSpec = if (sidebarDragging) snap() else tween(200),
        label = "tree-sidebar-width",
    )
    val sidebarChevronRotation by animateFloatAsState(
        targetValue = if (sidebarExpanded) 180f else 0f,
        animationSpec = tween(200),
        label = "tree-sidebar-chevron",
    )
    // 目录侧栏通栏到窗沿（无页面留白、无圆角），右缘分隔线即面板边界——与设置/工具页侧栏同构；
    // 页面留白改由内容区自担，避免「圆角浮岛」四周割离的观感（2026-09-29 用户反馈）。
    Row(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onGloballyPositioned { pageOriginInWindow = it.positionInWindow() }
            // 搜索栏可见时，点击搜索区之外（树、题卡、空白处）即收起；不消费事件，点击照常生效
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var dismissSearchOnRelease = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val press = event.changes.firstOrNull()
                        when (event.type) {
                            PointerEventType.Press -> {
                                val rect = searchRectInWindow
                                dismissSearchOnRelease = store.questionSearchVisible.value &&
                                    press != null &&
                                    rect?.contains(pageOriginInWindow + press.position) != true
                            }
                            PointerEventType.Release -> {
                                if (dismissSearchOnRelease && store.questionSearchVisible.value && statusMenuTarget == null) {
                                    Log.d("点击搜索区之外，收起题库搜索栏")
                                    store.questionSearchVisible.value = false
                                }
                                dismissSearchOnRelease = false
                            }
                            else -> Unit
                        }
                    }
                }
            },
    ) {
        if (!compact) {
        Column(
            Modifier.width(treeWidth).clipToBounds().fillMaxHeight()
                .background(Theme.Chrome),
        ) {
            if (sidebarExpanded) {
                // 38dp 侧栏顶条：与右侧文档粘性工具条严格等高，形成贯通整窗的水平建筑网格线
                Row(
                    Modifier.fillMaxWidth()
                        .height(38.dp)
                        .padding(start = 14.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        "知识库",
                        style = AtlasOpticalTextStyle.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                        ),
                    )
                    Text(
                        "${treeDocuments.size}",
                        style = AtlasOpticalTextStyle.copy(
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = Theme.Muted.copy(alpha = 0.72f),
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    AtlasIconButton(
                        icon = AtlasSidebarToggleIcon,
                        contentDescription = "收起目录",
                        onClick = { sidebarExpanded = false },
                        size = 24.dp,
                        iconSize = 14.dp,
                    )
                }
                VDivider()
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                ) {
                if (treeDocuments.isEmpty()) {
                    Text("当前配置没有匹配的 Markdown 文档，请到设置中添加文件或目录。", fontSize = 11.sp, color = Theme.WarnOrange, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                } else {
                    KnowledgeTreeSearchField(treeQuery, { treeQuery = it })
                }
                Spacer(Modifier.height(6.dp))
                if (treeQuery.isNotBlank() && filteredKnowledgeTree.children.isEmpty()) {
                    Text("没有找到匹配的目录或文档", fontSize = 12.sp, color = Theme.Muted, modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp))
                } else {
                    // 扁平化可见树节点进 LazyColumn items：仅组合视口内 ~25 行，彻底消除 500+ 节点全量递归重组造成的点击卡顿。
                    val visibleTreeRows = remember(filteredKnowledgeTree, treeVisibleExpandedDirs) {
                        flattenKnowledgeTree(filteredKnowledgeTree, 0, treeVisibleExpandedDirs)
                    }
                    val treeListState = rememberLazyListState()
                    LaunchedEffect(store.selectedSourcePath, visibleTreeRows.size) {
                        val idx = visibleTreeRows.indexOfFirst { !it.node.isDirectory && it.node.path == store.selectedSourcePath }
                        if (idx >= 0) {
                            val visibleIndices = treeListState.layoutInfo.visibleItemsInfo.map { it.index }
                            if (visibleIndices.isNotEmpty() && idx !in visibleIndices) {
                                treeListState.scrollToItem((idx - 3).coerceAtLeast(0))
                            }
                        }
                    }
                    LazyColumn(
                        state = treeListState,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        items(visibleTreeRows, key = { it.node.path }) { row ->
                            KnowledgeTreeRowView(
                                node = row.node,
                                depth = row.depth,
                                expanded = row.node.path in treeVisibleExpandedDirs,
                                selected = !row.node.isDirectory && row.node.path == store.selectedSourcePath,
                                compact = false,
                                onToggleDirectory = { path ->
                                    if (treeQuery.isBlank()) {
                                        expandedDirs = if (path in expandedDirs) expandedDirs - path else expandedDirs + path
                                    } else {
                                        val current = treeSearchExpansion?.takeIf { it.first == treeQuery }?.second.orEmpty()
                                        treeSearchExpansion = treeQuery to if (path in current) current - path else current + path
                                    }
                                },
                                onSelectFile = { path ->
                                    expanded = emptySet()
                                    query = ""
                                    locateSource(path)
                                },
                                onRename = { node -> if (node.path != "knowledge-base") renameTarget = node },
                            )
                        }
                    }
                }
                }
            }
        }
        // 1px 发丝分隔线 + 拖拽调宽热区：常驻极细建筑竖线，悬停/拖拽时柔和点亮为强调线
        val resizeCursor = remember { Platform.resizePointerIcon() }
        val handleInteraction = remember { MutableInteractionSource() }
        val handleHovered by handleInteraction.collectIsHoveredAsState()
        val sidebarDensity = LocalDensity.current
        if (sidebarExpanded) {
            Box(
                Modifier.width(5.dp).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.background)
                    .hoverable(handleInteraction)
                    .pointerHoverIcon(resizeCursor)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragStart = { sidebarDragging = true },
                            onDragEnd = { sidebarDragging = false },
                            onDragCancel = { sidebarDragging = false },
                        ) { change, dragAmount ->
                            change.consume()
                            sidebarWidth = with(sidebarDensity) { sidebarWidth + dragAmount.toDp() }
                                .coerceIn(220.dp, 520.dp)
                        }
                    },
            ) {
                Box(
                    Modifier
                        .width(if (sidebarDragging || handleHovered) 2.dp else 1.dp)
                        .fillMaxHeight()
                        .align(Alignment.CenterStart)
                        .background(
                            if (sidebarDragging || handleHovered) Theme.Accent.copy(alpha = 0.78f)
                            else Theme.BorderHairline,
                        ),
                )
            }
        }
        }
        val docDisplayTitle = if (directorySearchActive) {
            "目录树搜索结果"
        } else {
            store.selectedSourcePath.substringAfterLast('/').removeSuffix(".md").ifBlank { "同源题库" }
        }
        val docCount = if (!directorySearchActive && query.isBlank() && statusFilter == QuestionStatusFilter.ALL) {
            store.sourceQuestions.size
        } else {
            visible.size
        }
        val prettyDirSegments = remember(directorySearchActive, store.selectedSourcePath) {
            if (directorySearchActive) listOf("整个目录树")
            else store.selectedSourcePath
                .removePrefix("knowledge-base/")
                .substringBeforeLast('/', missingDelimiterValue = "")
                .split('/')
                .filter { it.isNotBlank() }
        }
        val currentFileName = remember(directorySearchActive, store.selectedSourcePath) {
            if (directorySearchActive) "" else store.selectedSourcePath.substringAfterLast('/')
        }
        // 全幅通透主工作区：顶部 38dp 粘性面包屑与操作条 + 下方无灰盒束缚的深邃阅读画布
        Column(
            Modifier.weight(1f).fillMaxHeight()
                .background(MaterialTheme.colorScheme.background),
        ) {
            if (!compact) {
                // 38dp 粘性文档工具条（与左侧栏 38dp 顶条严格齐平）
                Row(
                    Modifier.fillMaxWidth()
                        .height(38.dp)
                        .padding(start = 18.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (!sidebarExpanded) {
                            AtlasIconButton(
                                icon = AtlasSidebarToggleIcon,
                                contentDescription = "展开目录",
                                onClick = { sidebarExpanded = true },
                                size = 24.dp,
                                iconSize = 14.dp,
                            )
                        }
                        SelectionContainer(Modifier.weight(1f, fill = false)) {
                            Text(
                                buildAnnotatedString {
                                    prettyDirSegments.forEachIndexed { i, seg ->
                                        if (i > 0) {
                                            pushStyle(SpanStyle(color = Theme.Muted.copy(alpha = 0.48f)))
                                            append("  ›  ")
                                            pop()
                                        }
                                        pushStyle(SpanStyle(color = Theme.Muted.copy(alpha = 0.85f)))
                                        append(seg)
                                        pop()
                                    }
                                    if (currentFileName.isNotBlank()) {
                                        if (prettyDirSegments.isNotEmpty()) {
                                            pushStyle(SpanStyle(color = Theme.Muted.copy(alpha = 0.48f)))
                                            append("  ›  ")
                                            pop()
                                        }
                                        pushStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f), fontWeight = FontWeight.Medium))
                                        append(currentFileName)
                                        pop()
                                    }
                                },
                                style = AtlasOpticalTextStyle.copy(fontSize = 12.sp, lineHeight = 15.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!directorySearchActive) {
                            PlatformTooltip(
                                tooltip = {
                                    Surface(
                                        color = Theme.Elevated,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(1.dp, Theme.BorderDefault),
                                        shadowElevation = 6.dp,
                                    ) {
                                        Text("复制文档绝对路径", Modifier.padding(horizontal = 8.dp, vertical = 5.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface)
                                    }
                                },
                                delayMillis = 350,
                            ) {
                                AtlasIconButton(
                                    icon = AtlasCopyIcon,
                                    contentDescription = "复制路径",
                                    size = 24.dp,
                                    iconSize = 13.dp,
                                    onClick = {
                                        val absolute = store.sourceQuestionFile().absolutePath
                                        Platform.setClipboardText(absolute)
                                        Log.i("题库源文档绝对路径已复制 $absolute")
                                        store.showToast("已复制绝对路径")
                                    },
                                )
                            }
                        }
                    }

                    if (selectedReadmeDocument == null || directorySearchActive) {
                        val expandedVisibleCount = visibleExpandedCount(
                            visible.map(::sourceQuestionKey),
                            expanded,
                            store.questionSearchVisible.value,
                        )
                        if (expandedVisibleCount > 0 && !reorderMode && !batchTagMode) {
                            PlatformTooltip(
                                tooltip = {
                                    Surface(
                                        color = Theme.Elevated,
                                        shape = RoundedCornerShape(6.dp),
                                        border = BorderStroke(1.dp, Theme.BorderDefault),
                                        shadowElevation = 6.dp,
                                    ) {
                                        Text(
                                            "收起全部（$expandedVisibleCount）",
                                            Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                },
                                delayMillis = 300,
                            ) {
                                AtlasIconButton(
                                    icon = AtlasCollapseAllIcon,
                                    contentDescription = "收起全部展开项",
                                    size = 28.dp,
                                    iconSize = 14.dp,
                                    onClick = { expanded = emptySet() },
                                )
                            }
                        }
                        val filterActive = store.questionSearchVisible.value || query.isNotBlank() || statusFilter != QuestionStatusFilter.ALL
                        val filterInteraction = remember { MutableInteractionSource() }
                        val filterHovered by filterInteraction.collectIsHoveredAsState()
                        val filterShape = RoundedCornerShape(6.dp)
                        Row(
                            Modifier
                                .height(28.dp)
                                .clip(filterShape)
                                .background(
                                    when {
                                        filterActive -> Theme.Selected
                                        filterHovered -> Theme.Hover
                                        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = if (Theme.IsDark) 0.045f else 0.04f)
                                    },
                                )
                                .border(
                                    1.dp,
                                    if (filterActive) Theme.Accent.copy(alpha = 0.45f) else Theme.BorderHairline,
                                    filterShape,
                                )
                                .hoverable(filterInteraction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = filterInteraction, indication = null) {
                                    val next = !store.questionSearchVisible.value
                                    if (next) expanded = emptySet()
                                    store.questionSearchVisible.value = next
                                }
                                .padding(start = 8.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                AtlasSearchIcon,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = if (filterActive) Theme.Accent else Theme.Muted,
                            )
                            Text(
                                if (store.questionSearchVisible.value) "收起" else "筛选",
                                style = AtlasOpticalTextStyle.copy(
                                    fontSize = 11.5.sp,
                                    lineHeight = 14.sp,
                                    fontWeight = if (filterActive) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (filterActive) Theme.Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.80f),
                                ),
                            )
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(3.5.dp))
                                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = if (Theme.IsDark) 0.06f else 0.055f))
                                    .padding(horizontal = 4.dp, vertical = 1.5.dp),
                            ) {
                                Text(
                                    "Ctrl F",
                                    style = AtlasOpticalTextStyle.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        fontSize = 9.5.sp,
                                        lineHeight = 11.sp,
                                        color = Theme.Muted.copy(alpha = 0.78f),
                                    ),
                                )
                            }
                        }

                        if (!directorySearchActive) {
                            Box(Modifier.padding(horizontal = 2.dp).width(1.dp).height(14.dp).background(Theme.BorderHairline))
                        }

                        if (!directorySearchActive && query.isBlank() && statusFilter == QuestionStatusFilter.ALL && !batchTagMode) {
                            AtlasButton(
                                text = if (reorderMode) "完成排序" else "调整顺序",
                                variant = if (reorderMode) AtlasButtonVariant.Primary else AtlasButtonVariant.Ghost,
                                size = AtlasButtonSize.Compact,
                                onClick = {
                                    reorderMode = !reorderMode
                                    reorderMultiSelect = false
                                    if (reorderMode) expanded = emptySet() // 收起展开的答案，拖拽行高一致
                                    selectedQuestionKeys = emptySet()
                                    draggingGroupIndices = emptyList()
                                    draggingKey = null
                                    dragTargetIndex = null
                                    dragPointerY = 0f
                                    dragGrabOffset = 0f
                                },
                            )
                            if (reorderMode) {
                                AtlasButton(
                                    text = if (reorderMultiSelect) "取消多选" else "多选",
                                    variant = if (reorderMultiSelect) AtlasButtonVariant.Primary else AtlasButtonVariant.Ghost,
                                    size = AtlasButtonSize.Compact,
                                    onClick = { reorderMultiSelect = !reorderMultiSelect; selectedQuestionKeys = emptySet() },
                                )
                            }
                            if (reorderMode && reorderMultiSelect) {
                                Text(
                                    when {
                                        selectedQuestionKeys.isEmpty() -> "勾选相邻题目整组拖动"
                                        reorderSelectionIsContiguous -> "已选 ${reorderSelectionIndices.size} 道"
                                        else -> "请选择连续题目"
                                    },
                                    fontSize = 11.sp,
                                    color = if (selectedQuestionKeys.isNotEmpty() && !reorderSelectionIsContiguous) Theme.WarnOrange else Theme.Muted,
                                )
                            }
                        }
                        if (!directorySearchActive && batchTagMode) {
                            Text("已选 ${selectedQuestionKeys.size} 道", fontSize = 11.5.sp, color = Theme.Muted)
                            AtlasButton(
                                text = if (allVisibleQuestionsSelected) "取消全选" else "全选",
                                variant = AtlasButtonVariant.Ghost,
                                size = AtlasButtonSize.Compact,
                                enabled = visible.isNotEmpty(),
                                onClick = {
                                    selectedQuestionKeys = if (allVisibleQuestionsSelected) {
                                        emptySet()
                                    } else {
                                        visible.mapTo(mutableSetOf(), ::sourceQuestionKey)
                                    }
                                },
                            )
                            AtlasButton(
                                text = "添加标签",
                                variant = AtlasButtonVariant.Primary,
                                size = AtlasButtonSize.Compact,
                                enabled = selectedQuestionKeys.isNotEmpty(),
                                onClick = { batchTagText = ""; showBatchTagDialog = true },
                            )
                            AtlasButton(
                                text = "取消",
                                variant = AtlasButtonVariant.Ghost,
                                size = AtlasButtonSize.Compact,
                                onClick = {
                                    batchTagMode = false
                                    selectedQuestionKeys = emptySet()
                                },
                            )
                        } else if (canBatchTag) {
                            AtlasButton(
                                text = "批量标签",
                                variant = AtlasButtonVariant.Ghost,
                                size = AtlasButtonSize.Compact,
                                onClick = {
                                    batchTagMode = true
                                    selectedQuestionKeys = emptySet()
                                    expanded = emptySet()
                                },
                            )
                        }
                        if (!directorySearchActive) PlatformTooltip(
                            tooltip = {
                                Surface(
                                    color = Theme.Elevated,
                                    shape = RoundedCornerShape(7.dp),
                                    border = BorderStroke(1.dp, Theme.BorderDefault),
                                    shadowElevation = 6.dp,
                                ) {
                                    Text(
                                        "仅提交当前选中的文档；已有提交时会并入最近一次提交，其他暂存改动会保留",
                                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            },
                            delayMillis = 450,
                        ) {
                            AtlasButton(
                                text = if (store.libraryUpdateRunning) "更新中…" else "Update",
                                variant = AtlasButtonVariant.Secondary,
                                size = AtlasButtonSize.Compact,
                                enabled = !store.libraryUpdateRunning,
                                loading = store.libraryUpdateRunning,
                                onClick = { store.updateLibraryRepository() },
                            )
                        }
                        if (!directorySearchActive) Box {
                            AtlasButton(
                                text = "更多",
                                variant = AtlasButtonVariant.Ghost,
                                size = AtlasButtonSize.Compact,
                                onClick = { showMoreActions = true },
                            )
                            DropdownMenu(
                                expanded = showMoreActions,
                                onDismissRequest = { showMoreActions = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("新建单个题目", fontSize = 13.sp) },
                                    onClick = { showMoreActions = false; showCreateSingle = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("批量新建题目", fontSize = 13.sp) },
                                    onClick = { showMoreActions = false; showCreateBatch = true },
                                )
                            }
                        }
                    } else {
                        // README 文档操作直接并入 38dp 粘性顶栏，消除正文上方重复的 README.md 标题与重复路径
                        if (readmeEditing) {
                            readmeSaveStatus?.let { (label, isWarn) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Box(
                                        Modifier.size(6.dp)
                                            .clip(CircleShape)
                                            .background(if (isWarn) Theme.WarnOrange else Theme.OkGreen.copy(alpha = 0.85f)),
                                    )
                                    Text(
                                        label,
                                        style = AtlasOpticalTextStyle.copy(
                                            fontSize = 11.5.sp,
                                            color = if (isWarn) Theme.WarnOrange else Theme.Muted,
                                        ),
                                    )
                                }
                            }
                        }
                        AtlasButton(
                            text = if (readmeEditing) "预览" else "编辑",
                            variant = if (readmeEditing) AtlasButtonVariant.Primary else AtlasButtonVariant.Secondary,
                            size = AtlasButtonSize.Compact,
                            onClick = { readmeEditing = !readmeEditing },
                        )
                    }
                }
                VDivider()
            }
        Box(
            Modifier.weight(1f).fillMaxWidth()
                .then(
                    if (compact) {
                        Modifier.padding(start = 12.dp, end = ui.spacing.page, bottom = 4.dp)
                    } else {
                        Modifier.padding(start = 28.dp, end = 28.dp, bottom = 4.dp)
                    },
                ),
        ) {
            Column(
                // 页面列和题卡继续共用原有 1040dp 阅读网格；状态槽放在卡片内，正文整体后移。
                Modifier.widthIn(max = ui.readingMaxWidth).fillMaxWidth().fillMaxHeight().align(Alignment.Center),
            ) {
        if (compact) {
            MobileReaderHeader(
                title = "题库",
                count = if (directorySearchActive || query.isNotBlank() || statusFilter != QuestionStatusFilter.ALL) "${visible.size} 题" else if (sourceQuestionsSnapshot.isEmpty()) "文档" else "${sourceQuestionsSnapshot.size} 题",
                path = if (directorySearchActive) "整个目录树" else store.selectedSourcePath,
                onSearch = { store.questionSearchVisible.value = !store.questionSearchVisible.value },
                onTree = { showMobileTree = true },
            )
        }
        if (store.questionSearchVisible.value) {
            Spacer(Modifier.height(12.dp))
            AtlasPanel(
                Modifier.fillMaxWidth().onGloballyPositioned { searchRectInWindow = it.boundsInWindow() },
                color = Theme.Elevated,
                shape = RoundedCornerShape(10.dp),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    AtlasTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            if (it.isNotBlank()) expanded = emptySet()
                        },
                        placeholder = "搜索题目关键词或标签…",
                        leadingIcon = AtlasSearchIcon,
                        focusRequester = searchFocusRequester,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("搜索范围", style = ui.typography.caption, color = Theme.Muted, modifier = Modifier.width(52.dp))
                        AtlasSegmentedControl(
                            options = QuestionSearchScope.entries.map { it to it.label },
                            selected = searchScope,
                            onSelect = {
                                searchScope = it
                                expanded = emptySet()
                            },
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("题目状态", style = ui.typography.caption, color = Theme.Muted, modifier = Modifier.width(52.dp))
                        QuestionStatusFilter.entries.forEach { filter ->
                            AtlasSelectChip(filter.label, selected = statusFilter == filter) {
                                if (statusFilter != filter) {
                                    statusFilter = filter
                                    expanded = emptySet()
                                    batchTagMode = false
                                    selectedQuestionKeys = emptySet()
                                    showBatchTagDialog = false
                                    if (filter != QuestionStatusFilter.ALL) {
                                        reorderMode = false
                                        draggingKey = null
                                        dragTargetIndex = null
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (compact && query.isBlank() && sourceQuestionsSnapshot.isEmpty() && selectedReadmeDocument == null) {
            if (store.selectedDocumentContent.isBlank()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("正在载入文档…", color = Theme.Muted)
                }
            } else {
                LazyMarkdownText(
                    store.selectedDocumentContent,
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                )
            }
        } else if (selectedReadmeDocument != null && !directorySearchActive && (!compact || query.isBlank())) {
            key(selectedReadmeDocument) {
                ReadmeDocumentView(
                    store = store,
                    path = selectedReadmeDocument,
                    content = store.sourceReadmeContent.orEmpty(),
                    modifier = if (compact) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxSize(),
                    showEmbeddedHeader = compact,
                    externalEditing = if (compact) null else readmeEditing,
                    onExternalEditingChange = if (compact) null else { next -> readmeEditing = next },
                    onStatusChange = if (compact) null else { status -> readmeSaveStatus = status },
                    isActiveTab = isActiveTab,
                )
            }
        } else {
        if (compact) {
            Spacer(Modifier.height(6.dp))
            if (batchTagMode) {
                Text("已选 ${selectedQuestionKeys.size} 道", fontSize = 12.sp, color = Theme.Muted)
            }
        } else {
            // 极简编辑式文档标题区 + 语义掌握度细进度条（为整屏注入有意义的语义色彩与阅读仪式感）
            val totalForProgress = sourceQuestionsSnapshot.size
            val doneCount = remember(sourceQuestionsSnapshot) { sourceQuestionsSnapshot.count { it.status == QuestionStatus.DONE } }
            val learningCount = remember(sourceQuestionsSnapshot) { sourceQuestionsSnapshot.count { it.status == QuestionStatus.LEARNING } }
            val todoCount = (totalForProgress - doneCount - learningCount).coerceAtLeast(0)
            val masteryPct = if (totalForProgress > 0) (doneCount * 100) / totalForProgress else 0
            Column(
                Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Text(
                            docDisplayTitle,
                            Modifier.weight(1f, fill = false),
                            style = ui.typography.pageTitle.copy(
                                fontSize = 22.sp,
                                lineHeight = 28.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = (-0.3).sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        AtlasBadge("$docCount 题", Theme.Accent)
                    }
                    if (!directorySearchActive && totalForProgress > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (doneCount > 0) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(Theme.OkGreen))
                                    Text(
                                        "$doneCount 已掌握",
                                        style = AtlasOpticalTextStyle.copy(fontSize = 11.5.sp, color = Theme.Muted),
                                    )
                                }
                            }
                            if (learningCount > 0) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(Theme.WarnOrange))
                                    Text(
                                        "$learningCount 学习中",
                                        style = AtlasOpticalTextStyle.copy(fontSize = 11.5.sp, color = Theme.Muted),
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(Theme.Muted.copy(alpha = 0.45f)))
                                Text(
                                    "$todoCount 待学",
                                    style = AtlasOpticalTextStyle.copy(fontSize = 11.5.sp, color = Theme.Muted),
                                )
                            }
                            Text(
                                "$masteryPct%",
                                style = AtlasOpticalTextStyle.copy(
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (masteryPct > 0) Theme.OkGreen else Theme.Muted.copy(alpha = 0.72f),
                                ),
                            )
                        }
                    }
                }
                if (!directorySearchActive && totalForProgress > 0) {
                    val doneFrac = doneCount.toFloat() / totalForProgress.toFloat()
                    val learningFrac = learningCount.toFloat() / totalForProgress.toFloat()
                    Box(
                        Modifier.fillMaxWidth()
                            .height(2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(Theme.BorderHairline),
                    ) {
                        Row(Modifier.fillMaxSize()) {
                            if (doneFrac > 0f) {
                                Box(Modifier.fillMaxHeight().weight(doneFrac).background(Theme.OkGreen.copy(alpha = 0.85f)))
                            }
                            if (learningFrac > 0f) {
                                Box(Modifier.fillMaxHeight().weight(learningFrac).background(Theme.WarnOrange.copy(alpha = 0.80f)))
                            }
                            val rem = (1f - doneFrac - learningFrac).coerceAtLeast(0f)
                            if (rem > 0f) {
                                Spacer(Modifier.weight(rem))
                            }
                        }
                    }
                } else {
                    VDivider()
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (!directorySearchActive && !compact && !SourceQuestions.isSupportedPath(store.selectedSourcePath, store.settings.sourceQuestionPaths)) {
            Text("该文档已纳入目录映射，但当前版本暂未接入 Q 题目解析。", fontSize = 11.sp, color = Theme.WarnOrange)
        }
        Spacer(Modifier.height(4.dp))
        // 拖拽手势挂在列表容器上，不能挂在卡片上：LazyColumn 会回收视口外的 item，卡片一旦被回收，
        // 挂在它身上的 pointerInput 节点随之销毁，onDragCancel 触发——用户「抓着卡片滚动」滚到一半，
        // 拖拽就断了。挂在容器上则与单个卡片的存亡无关。
        LazyColumn(
            Modifier.then(if (compact) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxSize())
                .onGloballyPositioned { listViewportHeight = it.size.height.toFloat() }
                .pointerInput(reorderMode, query, sourceQuestionsSnapshot, selectedQuestionKeys) {
                    if (!canReorderList) return@pointerInput
                    detectDragGestures(
                        onDragStart = { pos ->
                            // 指针落在哪个槽位就抓哪张卡；章节行不是题目，不参与重排
                            val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                pos.y >= info.offset && pos.y < info.offset + info.size
                            }
                            val key = hit?.key as? String
                            val from = key?.let { questionIndexByKey[it] }
                            if (hit == null || key == null || from == null) return@detectDragGestures
                            val group = when {
                                selectedQuestionKeys.isNotEmpty() && !reorderSelectionIsContiguous -> return@detectDragGestures
                                selectedQuestionKeys.isNotEmpty() && key in selectedQuestionKeys -> reorderSelectionIndices
                                selectedQuestionKeys.isNotEmpty() -> return@detectDragGestures
                                else -> listOf(from)
                            }
                            draggingKey = key
                            draggingGroupIndices = group
                            dragTargetIndex = group.first()
                            dragGrabOffset = pos.y - hit.offset
                            dragPointerY = hit.offset + dragGrabOffset
                        },
                        onDragEnd = {
                            val target = dragTargetIndex
                            if (draggingGroupIndices.isNotEmpty() && target != null && target != draggingGroupIndices.first()) {
                                if (store.reorderSourceQuestions(sourceQuestionsSnapshot, draggingGroupIndices, target)) {
                                    selectedQuestionKeys = emptySet()
                                }
                            }
                            draggingKey = null
                            draggingGroupIndices = emptyList()
                            dragTargetIndex = null
                            dragPointerY = 0f
                            dragGrabOffset = 0f
                        },
                        onDragCancel = {
                            draggingKey = null
                            draggingGroupIndices = emptyList()
                            dragTargetIndex = null
                            dragPointerY = 0f
                            dragGrabOffset = 0f
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragPointerY += dragAmount.y
                            resolveDragTarget()
                        },
                    )
                },
            state = listState,
            verticalArrangement = Arrangement.spacedBy(7.dp),
            // 底部留白：滚到底时最后一张卡片不贴死视口底边（否则看起来像被截断）
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (visible.isEmpty()) item {
                AtlasPanel(Modifier.fillMaxWidth(), color = Theme.Panel, shape = RoundedCornerShape(12.dp)) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                        Text("没有匹配的题目。", style = ui.typography.secondary, color = Theme.Muted)
                    }
                }
            }
            items(documentItems, key = { item ->
                when (item) {
                    is SourceDocumentItem.Question -> sourceQuestionKey(item.entry)
                    is SourceDocumentItem.Section -> "section:${item.heading.startOffset}"
                }
            }) { item ->
                if (item is SourceDocumentItem.Section) {
                    // 章节分隔：标签式细线（小竖条 + 强调色小标题 + 延伸细线），不再是整宽填充横幅——
                    // 章节是文档结构元数据，安静但可扫读，不与题目卡片争层级（2026-09-29 用户反馈）。
                    Row(
                        Modifier.animateItem()
                            .fillMaxWidth()
                            .padding(top = 12.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(3.dp).height(13.dp).background(Theme.Accent.copy(alpha = 0.8f), RoundedCornerShape(2.dp)))
                        Spacer(Modifier.width(8.dp))
                        Text(item.heading.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Theme.Accent)
                        Spacer(Modifier.width(10.dp))
                        Box(
                            Modifier.weight(1f).height(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.34f)),
                        )
                    }
                    return@items
                }
                val entry = (item as SourceDocumentItem.Question).entry
                val entryKey = sourceQuestionKey(entry)
                val isExpanded = isQuestionExpanded(entryKey, expanded, store.questionSearchVisible.value)
                val displayIndex = renderedQuestions.indexOfFirst { sourceQuestionKey(it) == entryKey }
                val isBatchSelected = entryKey in selectedQuestionKeys
                val isDragging = draggingKey == entryKey
                val cardTopTapHeightPx = with(LocalDensity.current) { 12.dp.toPx() }
                // 内容相对 git HEAD 的字符/行差异独立于学习状态显示；状态图标始终表达显式状态。
                val gitDiff = store.sourceQuestionGitDiffs[sourceQuestionGitKey(entry)]
                val cardElevation by animateDpAsState(
                    targetValue = if (isDragging) 12.dp else 0.dp,
                    animationSpec = tween(180),
                    label = "question-card-elevation",
                )
                val cardScale by animateFloatAsState(
                    targetValue = if (isDragging) 1.015f else 1f,
                    animationSpec = tween(180),
                    label = "question-card-scale",
                )
                val cardInteraction = remember { MutableInteractionSource() }
                val cardHovered by cardInteraction.collectIsHoveredAsState()
                Column(
                    Modifier
                        // 让位卡片：拖拽进行中全部即时吸附换位，与被拖卡片锁步——弹簧在连续换位时追不上
                        // 指针，会产生缝隙和叠影；非拖拽的布局变化（展开收起等）保留弹簧滑动。
                        // 被拖卡片自己始终即时（位置由手势全权控制）。
                        .animateItem(
                            placementSpec = if (dragging || isDragging) null else spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMedium,
                                visibilityThreshold = IntOffset.VisibilityThreshold,
                            ),
                        )
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 2f else 0f)
                        .graphicsLayer {
                            scaleX = cardScale
                            scaleY = cardScale
                            // 槽位取自 layoutInfo 的本帧实测值：绘制期现读，组合期读到的还是上一帧布局，
                            // 换位那一帧会差一行。同时把视觉位置钳制在列表视口内，拖到上下边缘时卡片顶住边界。
                            translationY = if (isDragging) {
                                val slot = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == entryKey }
                                if (slot == null) {
                                    0f
                                } else {
                                    val visualTop = (dragPointerY - dragGrabOffset)
                                        .coerceIn(0f, (listViewportHeight - slot.size).coerceAtLeast(0f))
                                    visualTop - slot.offset
                                }
                            } else {
                                0f
                            }
                        }
                        .hoverable(cardInteraction)
                        .shadow(cardElevation, MaterialTheme.shapes.small)
                        .background(
                            when {
                                isBatchSelected -> lerp(Theme.Panel, Theme.Selected, 0.48f)
                                // 展开态抬升为 Elevated 内容面：与收起卡一眼可辨（2026-09-29 用户反馈），
                                // 悬停仍只作用于收起卡；拖拽中不透明浮起（下层文字不透出重影）。
                                isExpanded -> Theme.Elevated
                                isDragging -> Theme.Pressed
                                cardHovered -> Theme.Hover
                                else -> Theme.Panel
                            },
                            RoundedCornerShape(10.dp),
                        )
                        .border(
                            if (isBatchSelected) 1.5.dp else 1.dp,
                            if (isDragging) Theme.Accent
                            else if (isBatchSelected) Theme.Accent.copy(alpha = 0.78f)
                            else if (reorderMode) Theme.Accent.copy(alpha = 0.42f)
                            else if (gitDiff?.changed == true) Theme.WarnOrange.copy(alpha = 0.72f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isExpanded) 0.42f else 0.24f),
                            RoundedCornerShape(10.dp),
                        )
                        // 内容列从 12dp 顶部内边距之后才开始；让这段卡片留白也能展开题目。
                        .singleClickWithoutConsumingSelection(
                            accept = { !reorderMode && it.y < cardTopTapHeightPx },
                        ) {
                            if (batchTagMode) {
                                toggleBatchSelection(entryKey)
                            } else {
                                openOrToggleQuestion(entry, entryKey, isExpanded)
                            }
                        }
                        .padding(
                            start = cardHorizontal.cardStartInsetDp.dp,
                            end = cardHorizontal.contentEndDp.dp,
                            top = 12.dp,
                            bottom = 12.dp,
                        ),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        if (!compact) {
                        Box(
                            Modifier.width(cardHorizontal.statusSlotWidthDp.dp).height(24.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            when (questionLeadingSlot(batchTagMode, reorderMode)) {
                                QuestionLeadingSlot.STATUS -> QuestionStatusControl(
                                    status = entry.status,
                                    enabled = true,
                                    expanded = statusMenuTarget == entryKey,
                                    onExpandedChange = { expandedMenu ->
                                        statusMenuTarget = if (expandedMenu) entryKey else statusMenuTarget.takeUnless { it == entryKey }
                                    },
                                    onStatusSelected = { status ->
                                        statusMenuTarget = null
                                        locateSource(entry.sourcePath)
                                        if (status != entry.status) {
                                            store.saveSourceQuestion(entry, entry.question, entry.answer, status, entry.tags)
                                        }
                                        if (store.questionSearchVisible.value) store.questionSearchVisible.value = false
                                    },
                                )
                                QuestionLeadingSlot.BATCH_SELECTION -> Checkbox(
                                    checked = isBatchSelected,
                                    onCheckedChange = { toggleBatchSelection(entryKey) },
                                    modifier = Modifier.size(20.dp),
                                )
                                QuestionLeadingSlot.REORDER_POSITION -> if (reorderMultiSelect) {
                                    Checkbox(checked = isBatchSelected, onCheckedChange = { toggleBatchSelection(entryKey) }, modifier = Modifier.size(20.dp))
                                } else {
                                    Surface(modifier = Modifier.size(24.dp), color = if (isDragging) Theme.Pressed else Theme.Selected, shape = MaterialTheme.shapes.small) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            val position = displayIndex + 1
                                            Text("$position", color = Theme.Accent, fontWeight = FontWeight.Bold, fontSize = reorderPositionFontSizeSp(position).sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.width(cardHorizontal.statusGapDp.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Box(
                                Modifier.fillMaxWidth().clickable(
                                    interactionSource = cardInteraction,
                                    indication = null,
                                    enabled = !reorderMode,
                                ) {
                                    if (batchTagMode) {
                                        toggleBatchSelection(entryKey)
                                    } else {
                                        openOrToggleQuestion(entry, entryKey, isExpanded)
                                    }
                                },
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        val displayQuestion = remember(entry.question, gitDiff) {
                                            annotatedQuestionDiff(entry.question, gitDiff)
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                "Q${entry.number}",
                                                fontSize = 11.sp,
                                                color = Theme.Muted,
                                            )
                                            if (entry.tags.isNotEmpty() || !reorderMode) Spacer(Modifier.width(4.dp))
                                            entry.tags.take(3).forEach { tag ->
                                                SourceQuestionTag(tag, !compact && !reorderMode && !batchTagMode, store.settings.questionTagFontSize) { editingEntry = entry }
                                            }
                                            if (entry.tags.size > 3) {
                                                Text("+${entry.tags.size - 3}", fontSize = store.settings.questionTagFontSize.sp, color = Theme.Muted)
                                            }
                                            if (!compact && entry.tags.isEmpty() && !reorderMode && !batchTagMode) {
                                                SourceQuestionTag(
                                                    "＋ 标签",
                                                    true,
                                                    store.settings.questionTagFontSize,
                                                    isPlaceholder = true,
                                                    visible = cardHovered || isExpanded,
                                                ) { if (!batchTagMode) editingEntry = entry }
                                            }
                                            Spacer(Modifier.weight(1f).height(18.dp))
                                        }
                                        Spacer(Modifier.height(4.dp))
                                        val promptTitleStyle = ui.typography.itemTitle.copy(
                                            fontSize = (store.settings.questionFontSize * 15f / 13f).sp,
                                            lineHeight = (store.settings.questionFontSize * 22f / 13f).sp,
                                            fontWeight = FontWeight.Medium,
                                        )
                                        if (reorderMode) {
                                            QuestionPromptContent(
                                                entry.question,
                                                displayQuestion,
                                                store.questionImageBaseDirectory(entry.sourcePath),
                                                promptTitleStyle,
                                                enableImagePreview = true,
                                                onImageCopied = if (Platform.supportsQuestionImageActions) {
                                                    { copied -> store.showToast(if (copied) "图片已复制" else "复制图片失败") }
                                                        } else null,
                                                onImageDeleted = if (Platform.supportsQuestionImageActions) {
                                                    { reference -> store.deleteQuestionImageReference(entry, reference) }
                                                } else null,
                                            )
                                        } else {
                                            key(entryKey, entry.question) {
                                                SelectionContainer {
                                                    QuestionPromptContent(
                                                        entry.question,
                                                        displayQuestion,
                                                        store.questionImageBaseDirectory(entry.sourcePath),
                                                        promptTitleStyle,
                                                        enableImagePreview = true,
                                                        onImageCopied = if (Platform.supportsQuestionImageActions) {
                                                            { copied -> store.showToast(if (copied) "图片已复制" else "复制图片失败") }
                                                        } else null,
                                                        onImageDeleted = if (Platform.supportsQuestionImageActions) {
                                                            { reference -> store.deleteQuestionImageReference(entry, reference) }
                                                        } else null,
                                                    )
                                                }
                                            }
                                        }
                                        if (directorySearchActive) {
                                            Text(entry.sourcePath, fontSize = 10.sp, color = Theme.Accent, maxLines = 1)
                                        }
                                    }
                                }
                            }
                            // 展开/收起必须带高度动画：直接增删答案块会让卡片高度瞬间跳变，下方卡片只能靠弹簧
                            // 滑过来补位，过渡期盖在答案上互相重叠。高度连续变化后，跟随卡片才能同步滑动不脱节。
                            // 弹簧参数与让位卡片一致，卡片底边与下方卡片作为一个系统运动；从顶部展开对齐题干。
                            AnimatedVisibility(
                                visible = isExpanded,
                                enter = expandVertically(
                                    spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                        visibilityThreshold = IntSize.VisibilityThreshold,
                                    ),
                                    expandFrom = Alignment.Top,
                                ) + fadeIn(tween(120)),
                                exit = shrinkVertically(
                                    spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium,
                                        visibilityThreshold = IntSize.VisibilityThreshold,
                                    ),
                                    shrinkTowards = Alignment.Top,
                                ) + fadeOut(tween(90)),
                            ) {
                                Column {
                                    if (entry.answer.isBlank()) {
                                        Spacer(Modifier.height(10.dp))
                                        Text("暂无答案", fontSize = 12.sp, color = Theme.WarnOrange)
                                    } else {
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .singleClickWithoutConsumingSelection {
                                                    if (!compact && store.settings.clickAnswerToEdit) editingEntry = entry
                                            },
                                            shape = MaterialTheme.shapes.small,
                                            color = Color.Transparent,
                                        ) {
                                            Column(Modifier.padding(top = 14.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text("答案", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Theme.Muted)
                                                }
                                                Spacer(Modifier.height(8.dp))
                                                CompositionLocalProvider(
                                                    LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                                                    LocalMarkdownReadingColors provides MarkdownReadingColors(
                                                        body = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                                                        bold = Theme.MdBold,
                                                        boldWeight = FontWeight.SemiBold,
                                                        inlineCode = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.98f),
                                                        inlineCodeBackground = lerp(
                                                            Theme.Elevated,
                                                            MaterialTheme.colorScheme.onSurface,
                                                            0.14f,
                                                        ),
                                                    ),
                                                ) {
                                                    // 同题面：内容变化时重建 Markdown 根选择容器，避免旧选区残留。
                                                    key(entryKey, entry.answer) {
                                                        MarkdownText(
                                                            entry.answer,
                                                            dirtyLines = gitDiff?.answerDirtyLines ?: emptySet(),
                                                            maxWidth = SourceQuestionContentWidth,
                                                            imageBaseDirectory = store.questionImageBaseDirectory(entry.sourcePath),
                                                            enableImagePreview = true,
                                                            onImageCopied = if (Platform.supportsQuestionImageActions) {
                                                                { copied -> store.showToast(if (copied) "图片已复制" else "复制图片失败") }
                                                            } else null,
                                                            onImageDeleted = if (Platform.supportsQuestionImageActions) {
                                                                { reference -> store.deleteQuestionImageReference(entry, reference) }
                                                            } else null,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(7.dp))
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (!compact) {
                                            QuestionCardAction("编辑", color = Theme.Accent) { editingEntry = entry }
                                            QuestionCardAction("移动", color = Theme.Muted) {
                                                Log.d("打开同源题目移动对话框 Q${entry.number}")
                                                movingEntry = entry
                                            }
                                            QuestionCardAction("删除", color = Theme.BadRed, danger = true) {
                                                Log.d("打开同源题目删除确认 Q${entry.number}")
                                                deletingEntry = entry
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        QuestionCardAction("复制", color = Theme.Accent) {
                                            val content = "Q${entry.number}: ${entry.question}\n\nA:\n${entry.answer}"
                                            runCatching {
                                                Platform.setClipboardText(content)
                                            }.onSuccess {
                                                Log.i("题目与答案已复制 Q${entry.number}")
                                                store.showToast("已复制 Q${entry.number} 和答案")
                                            }.onFailure { error ->
                                                Log.w("复制题目与答案失败 Q${entry.number}: ${error.message}")
                                                store.showToast("复制失败，请重试")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
        }
        }
        }
    }
        }
        }
        }
    if (compact && showMobileTree) {
        Dialog(
            onDismissRequest = { showMobileTree = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.90f),
                shape = MaterialTheme.shapes.large,
                color = Theme.Panel,
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("知识库目录", fontWeight = FontWeight.Bold, color = Theme.MdH1)
                            Text(
                                "${treeDocuments.size} 篇文档 · ${directorySnapshot.size} 个子目录",
                                fontSize = 12.sp,
                                color = Theme.Muted,
                            )
                        }
                        TextButton(onClick = { showMobileTree = false }) { Text("关闭") }
                    }
                    Spacer(Modifier.height(8.dp))
                    KnowledgeTreeSearchField(treeQuery, { treeQuery = it })
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    if (treeQuery.isNotBlank() && filteredKnowledgeTree.children.isEmpty()) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("没有找到匹配的目录或文档", fontSize = 13.sp, color = Theme.Muted)
                        }
                    } else {
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            item(key = "mobile-${knowledgeTree.path}") {
                                KnowledgeTreeNodeView(
                                    node = filteredKnowledgeTree,
                                    depth = 0,
                                    expandedDirs = treeVisibleExpandedDirs,
                                    selectedPath = store.selectedSourcePath,
                                    compact = true,
                                    onToggleDirectory = { path ->
                                        if (treeQuery.isBlank()) {
                                            expandedDirs = if (path in expandedDirs) expandedDirs - path else expandedDirs + path
                                        } else {
                                            val current = treeSearchExpansion?.takeIf { it.first == treeQuery }?.second.orEmpty()
                                            treeSearchExpansion = treeQuery to if (path in current) current - path else current + path
                                        }
                                    },
                                    onSelectFile = { path ->
                                        expanded = emptySet()
                                        query = ""
                                        locateSource(path)
                                        showMobileTree = false
                                    },
                                    onRename = { node -> if (node.path != "knowledge-base") renameTarget = node },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    mobileReaderEntry?.let { entry ->
        MobileQuestionReaderDialog(
            entry = entry,
            entries = visible.ifEmpty { listOf(entry) },
            onDismiss = { mobileReaderEntry = null },
            onSelect = { next ->
                locateSource(next.sourcePath)
                mobileReaderEntry = next
            },
        )
    }
    renameTarget?.let { node ->
        RenameKnowledgeNodeDialog(store, node) { renameTarget = null }
    }
    if (showCreateSingle) {
        CreateSourceQuestionDialog(store, selectedMappedDocument) { showCreateSingle = false }
    }
    if (showCreateBatch) {
        BatchCreateSourceQuestionsDialog(store, selectedMappedDocument) { showCreateBatch = false }
    }
    if (showBatchTagDialog) {
        AtlasDialog(
            title = "批量添加标签",
            subtitle = "为已选 ${selectedEntries.size} 道题追加同一个标签，已有标签会保留",
            onDismiss = { showBatchTagDialog = false },
            width = 410.dp,
            actions = {
                AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = { showBatchTagDialog = false })
                AtlasButton(
                    text = "添加到 ${selectedEntries.size} 道题",
                    variant = AtlasButtonVariant.Primary,
                    enabled = batchTagText.isNotBlank() && selectedEntries.isNotEmpty(),
                    onClick = {
                        if (store.addTagToSourceQuestions(selectedEntries, batchTagText)) {
                            showBatchTagDialog = false
                            batchTagMode = false
                            selectedQuestionKeys = emptySet()
                        }
                    },
                )
            },
        ) {
            AtlasTextField(
                value = batchTagText,
                onValueChange = { batchTagText = it.replace('\n', ' ').replace('\r', ' ') },
                label = "标签名",
                placeholder = "例如：init",
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    editingEntry?.let { entry ->
        EditSourceQuestionDialog(
            store = store,
            entries = visible,
            initialIndex = visible.indexOfFirst { sourceQuestionKey(it) == sourceQuestionKey(entry) },
            onDismiss = { editingEntry = null },
        )
    }
    deletingEntry?.let { entry ->
        AtlasDialog(
            title = "删除题目",
            onDismiss = { deletingEntry = null },
            width = 420.dp,
            actions = {
                AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = { deletingEntry = null })
                AtlasDangerButton(
                    text = "确认删除",
                    onClick = {
                        deletingEntry = null
                        store.deleteSourceQuestion(entry)
                    },
                )
            },
        ) {
            Text(
                "确定删除 Q${entry.number}「${entry.question.take(30)}」？题目和答案会从源文档中整块移除，剩余题目自动重新编号。",
                style = ui.typography.secondary,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    movingEntry?.let { entry ->
        MoveSourceQuestionDialog(
            store = store,
            entry = entry,
            targetCandidates = mappedDocuments.filter { it != entry.sourcePath },
            onDismiss = { movingEntry = null },
        )
    }
}

@Composable
private fun ReadmeDocumentView(
    store: AppStore,
    path: String,
    content: String,
    modifier: Modifier = Modifier,
    showEmbeddedHeader: Boolean = true,
    externalEditing: Boolean? = null,
    onExternalEditingChange: ((Boolean) -> Unit)? = null,
    onStatusChange: ((Pair<String, Boolean>?) -> Unit)? = null,
    isActiveTab: Boolean = true,
) {
    val ui = atlasUiTokens()
    var localEditing by remember(path) { mutableStateOf(false) }
    val editing = externalEditing ?: localEditing
    val setEditing: (Boolean) -> Unit = { next ->
        if (onExternalEditingChange != null) onExternalEditingChange(next) else localEditing = next
    }
    var draft by remember(path) { mutableStateOf(content) }
    var baseContent by remember(path) { mutableStateOf(content) }
    var externalConflict by remember(path) { mutableStateOf<String?>(null) }
    var saveFailed by remember(path) { mutableStateOf(false) }
    val savePendingOnLeave = rememberUpdatedState {
        if (externalConflict == null && draft != baseContent) {
            when (store.saveReadme(path, baseContent, draft)) {
                atlas.ReadmeSaveResult.CONFLICT -> store.showToast("README.md 有外部修改；重新打开后选择保留本地编辑或载入外部版本")
                atlas.ReadmeSaveResult.FAILED,
                atlas.ReadmeSaveResult.UNAVAILABLE -> store.showToast("README.md 自动保存失败")
                atlas.ReadmeSaveResult.SAVED -> Unit
            }
        }
    }
    DisposableEffect(path) {
        onDispose { savePendingOnLeave.value() }
    }
    LaunchedEffect(isActiveTab) {
        if (!isActiveTab) savePendingOnLeave.value()
    }

    LaunchedEffect(path, content) {
        if (draft == baseContent) {
            draft = content
            baseContent = content
            externalConflict = null
        } else if (content != baseContent && content != draft) {
            externalConflict = content
        }
    }

    LaunchedEffect(path, draft, baseContent, externalConflict) {
        if (externalConflict != null || draft == baseContent) return@LaunchedEffect
        kotlinx.coroutines.delay(500)
        when (store.saveReadme(path, baseContent, draft)) {
            atlas.ReadmeSaveResult.SAVED -> {
                baseContent = draft
                saveFailed = false
            }
            atlas.ReadmeSaveResult.CONFLICT -> {
                externalConflict = store.sourceReadmeContent ?: content
            }
            atlas.ReadmeSaveResult.UNAVAILABLE -> {
                saveFailed = true
            }
            atlas.ReadmeSaveResult.FAILED -> {
                saveFailed = true
            }
        }
    }

    val statusText = when {
        externalConflict != null -> "发现外部修改"
        saveFailed -> "自动保存失败"
        draft != baseContent -> "正在自动保存…"
        else -> "已保存"
    }
    val statusIsWarn = externalConflict != null || saveFailed
    LaunchedEffect(editing, statusText, statusIsWarn) {
        onStatusChange?.invoke(if (editing) (statusText to statusIsWarn) else null)
    }

    Column(modifier.fillMaxSize()) {
        if (showEmbeddedHeader) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("README.md", style = ui.typography.sectionTitle, color = Theme.MdH1)
                    Text(path, style = ui.typography.caption, color = Theme.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (editing) {
                    Text(
                        statusText,
                        style = ui.typography.caption,
                        color = if (statusIsWarn) Theme.WarnOrange else Theme.Muted,
                    )
                }
                AtlasButton(
                    text = if (editing) "预览" else "编辑",
                    variant = if (editing) AtlasButtonVariant.Primary else AtlasButtonVariant.Secondary,
                    size = AtlasButtonSize.Compact,
                    onClick = { setEditing(!editing) },
                )
            }
        }

        externalConflict?.let { external ->
            Row(
                Modifier.fillMaxWidth()
                    .padding(top = if (showEmbeddedHeader) 0.dp else 12.dp, bottom = 10.dp)
                    .background(Theme.WarnOrange.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                    .border(1.dp, Theme.WarnOrange.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("README.md 已在其他位置修改。自动写回已暂停。", Modifier.weight(1f), color = Theme.WarnOrange, fontSize = 12.sp)
                AtlasButton(
                    text = "保留本地编辑",
                    variant = AtlasButtonVariant.Secondary,
                    size = AtlasButtonSize.Compact,
                    onClick = {
                        baseContent = external
                        externalConflict = null
                        saveFailed = false
                    },
                )
                AtlasButton(
                    text = "载入外部版本",
                    variant = AtlasButtonVariant.Primary,
                    size = AtlasButtonSize.Compact,
                    onClick = {
                        draft = external
                        baseContent = external
                        externalConflict = null
                        saveFailed = false
                    },
                )
            }
        }

        if (editing) {
            val editorShape = RoundedCornerShape(8.dp)
            Box(
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .padding(top = if (showEmbeddedHeader) 0.dp else 16.dp, bottom = 12.dp)
                    .clip(editorShape)
                    .background(Theme.InputBg)
                    .border(1.dp, Theme.BorderDefault, editorShape)
                    .padding(16.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    textStyle = TextStyle(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = 13.5.sp,
                        lineHeight = 22.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(Theme.Accent),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) {
                            Text("README.md 为空", fontSize = 13.5.sp, color = Theme.Muted.copy(alpha = 0.72f))
                        }
                        inner()
                    },
                )
            }
        } else {
            Box(
                Modifier.fillMaxWidth().weight(1f)
                    .padding(
                        horizontal = if (showEmbeddedHeader) 16.dp else 4.dp,
                        vertical = if (showEmbeddedHeader) 12.dp else 20.dp,
                    ),
            ) {
                if (draft.isBlank()) Text("README.md 为空。", color = Theme.Muted)
                else LazyMarkdownText(draft, Modifier.fillMaxSize())
            }
        }
    }
}

/** 题面行内 diff 着色：相对 git HEAD 变化的字符标橙字；纯删除没有 new 侧区间则整段原样。 */
private fun annotatedQuestionDiff(text: String, diff: SourceQuestionGitDiff?): AnnotatedString = buildAnnotatedString {
    append(text)
    TextDiff.coalesceForHighlight(diff?.questionRanges.orEmpty(), text.length).forEach { range ->
        val start = range.first.coerceIn(0, text.length)
        val end = (range.last + 1).coerceIn(start, text.length)
        if (end > start) {
            addStyle(SpanStyle(color = Theme.WarnOrange.copy(alpha = 0.56f)), start, end)
        }
    }
}

/** 单击打开编辑，拖动时把鼠标事件留给 SelectionContainer 做划词。 */
@Composable
private fun Modifier.singleClickWithoutConsumingSelection(
    accept: (Offset) -> Boolean = { true },
    onClick: () -> Unit,
): Modifier {
    // 文档切换后的题目/Git 标记/悬停重组会换入新的 lambda。以 onClick 为 pointerInput key
    // 会在 Press 与 Release 之间取消手势协程，导致新文档第一次点击题目没有反应。
    val currentAccept by rememberUpdatedState(accept)
    val currentOnClick by rememberUpdatedState(onClick)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            var pressed = false
            var moved = false
            var acceptedPress = false
            var downX = 0f
            var downY = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                when (event.type) {
                    PointerEventType.Press -> {
                        pressed = true
                        moved = false
                        acceptedPress = currentAccept(change.position)
                        downX = change.position.x
                        downY = change.position.y
                    }
                    PointerEventType.Move -> if (pressed && ((change.position.x - downX) * (change.position.x - downX) + (change.position.y - downY) * (change.position.y - downY) > 36f)) moved = true
                    PointerEventType.Release -> {
                        if (pressed && acceptedPress && !moved) currentOnClick()
                        pressed = false
                    }
                }
            }
        }
    }
}

/** Markdown 编辑快捷键（Ctrl+B/I/`）：在按键隧道阶段消费，避免字符落入正文。 */
private fun Modifier.markdownFormatKeys(onToggle: (String, String) -> Unit): Modifier =
    onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.isCtrlPressed) {
            markdownShortcutWrap(event.key)?.let { (prefix, suffix) ->
                onToggle(prefix, suffix)
                true
            } ?: false
        } else {
            false
        }
    }

private fun Modifier.questionImagePasteKeys(
    store: AppStore,
    sourcePath: String,
    question: () -> String,
    value: () -> TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onImageSaved: (String) -> Unit,
    inline: Boolean = false,
): Modifier = onPreviewKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed || event.key != Key.V) return@onPreviewKeyEvent false
    val png = Platform.getClipboardImagePng() ?: return@onPreviewKeyEvent false
    val relative = store.saveQuestionImage(sourcePath, question(), png) ?: return@onPreviewKeyEvent true
    onImageSaved(relative)
    val markdown = "![图片]($relative)"
    onValueChange(if (inline) value().insertInlineMarkdownImage(markdown) else value().insertMarkdownImage(markdown))
    true
}

private val questionImageLinkPattern = Regex("!\\[([^]]*)]\\(([^)]+)\\)")

@Composable
private fun QuestionPromptContent(
    raw: String,
    styled: AnnotatedString,
    imageBaseDirectory: java.io.File,
    style: androidx.compose.ui.text.TextStyle,
    enableImagePreview: Boolean = false,
    onImageCopied: ((Boolean) -> Unit)? = null,
    onImageDeleted: ((String) -> Unit)? = null,
) {
    val images = questionImageLinkPattern.findAll(raw).toList()
    if (images.isEmpty()) {
        Text(styled, style = style, color = Theme.MdH1)
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var start = 0
        images.forEach { match ->
            if (match.range.first > start) {
                Text(styled.subSequence(start, match.range.first), style = style, color = Theme.MdH1)
            }
            val imagePath = match.groupValues[2].split('/').joinToString(java.io.File.separator) {
                java.net.URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8)
            }
            MarkdownImageBlock(
                java.io.File(imageBaseDirectory, imagePath).canonicalFile,
                match.groupValues[1].ifBlank { "题目图片" },
                markdownReference = match.value,
                onImageCopied = onImageCopied,
                onImageDeleted = onImageDeleted,
                enablePreview = enableImagePreview,
            )
            start = match.range.last + 1
        }
        if (start < styled.length) Text(styled.subSequence(start, styled.length), style = style, color = Theme.MdH1)
    }
}

private data class VisibleTreeRow(val node: KnowledgeTreeNode, val depth: Int)

private fun flattenKnowledgeTree(
    node: KnowledgeTreeNode,
    depth: Int,
    expandedDirs: Set<String>,
    out: MutableList<VisibleTreeRow> = mutableListOf(),
): List<VisibleTreeRow> {
    out += VisibleTreeRow(node, depth)
    if (node.isDirectory && node.path in expandedDirs) {
        node.children.forEach { child -> flattenKnowledgeTree(child, depth + 1, expandedDirs, out) }
    }
    return out
}

@Composable
private fun KnowledgeTreeSearchField(
    value: String,
    onValueChange: (String) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(6.dp)
    val onSurface = MaterialTheme.colorScheme.onSurface
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        interactionSource = interaction,
        textStyle = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, color = onSurface),
        cursorBrush = SolidColor(Theme.Accent),
        modifier = Modifier
            .fillMaxWidth()
            .height(29.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.background.copy(alpha = if (Theme.IsDark) 0.78f else 0.92f))
            .border(1.dp, if (focused) Theme.Focus.copy(alpha = 0.75f) else Theme.BorderHairline, shape)
            .padding(horizontal = 8.dp),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(AtlasSearchIcon, contentDescription = null, modifier = Modifier.size(12.5.dp), tint = if (focused) Theme.Accent else Theme.Muted)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text("筛选文档…", fontSize = 12.sp, color = Theme.Muted.copy(alpha = 0.72f), maxLines = 1)
                    }
                    inner()
                }
                if (value.isNotEmpty()) {
                    Box(
                        Modifier.size(16.dp).clip(CircleShape).pointerHoverIcon(PointerIcon.Hand).clickable { onValueChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(AtlasCloseIcon, contentDescription = "清除目录搜索", modifier = Modifier.size(10.dp), tint = Theme.Muted)
                    }
                }
            }
        },
    )
}

/** 单行目录树节点（供扁平化 LazyColumn items 直接复用，带 IDE 级极细缩进引导线、内嵌强调指示条与弱化 .md 扩展名排版）。 */
@Composable
private fun KnowledgeTreeRowView(
    node: KnowledgeTreeNode,
    depth: Int,
    expanded: Boolean,
    selected: Boolean,
    compact: Boolean = false,
    onToggleDirectory: (String) -> Unit,
    onSelectFile: (String) -> Unit,
    onRename: (KnowledgeTreeNode) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    var nameTruncated by remember { mutableStateOf(false) }
    val onSurface = MaterialTheme.colorScheme.onSurface
    val accent = Theme.Accent
    val isDark = Theme.IsDark
    val guideColor = onSurface.copy(alpha = if (isDark) 0.055f else 0.065f)
    val stepDp = if (compact) 14.dp else 12.dp
    val shape = RoundedCornerShape(6.dp)
    val rowBg = when {
        selected -> if (isDark) onSurface.copy(alpha = 0.088f) else MaterialTheme.colorScheme.surface
        hovered -> onSurface.copy(alpha = if (isDark) 0.045f else 0.04f)
        else -> Color.Transparent
    }
    val displayLabel = remember(node.name, node.isDirectory, selected, hovered, onSurface) {
        val primaryColor = when {
            selected -> onSurface
            node.isDirectory -> onSurface.copy(alpha = 0.88f)
            hovered -> onSurface.copy(alpha = 0.92f)
            else -> Theme.Muted
        }
        if (!node.isDirectory && node.name.endsWith(".md", ignoreCase = true) && node.name.length > 3) {
            val stem = node.name.dropLast(3)
            val ext = node.name.takeLast(3)
            buildAnnotatedString {
                pushStyle(SpanStyle(color = primaryColor))
                append(stem)
                pop()
                pushStyle(SpanStyle(color = Theme.Muted.copy(alpha = if (selected) 0.56f else 0.40f), fontWeight = FontWeight.Normal))
                append(ext)
                pop()
            }
        } else {
            buildAnnotatedString {
                pushStyle(SpanStyle(color = primaryColor))
                append(node.name)
                pop()
            }
        }
    }
    val row: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth()
                .height(if (compact) 46.dp else 28.dp)
                .clip(shape)
                .background(rowBg)
                .then(if (selected && !compact) Modifier.border(1.dp, if (isDark) Theme.BorderHairline else Theme.BorderDefault, shape) else Modifier)
                .drawBehind {
                    if (!compact && depth > 1) {
                        val base = 14.dp.toPx()
                        val step = stepDp.toPx()
                        for (lvl in 1 until depth) {
                            val gx = base + (lvl - 1) * step
                            drawLine(guideColor, Offset(gx, 0f), Offset(gx, size.height), 1f)
                        }
                    }
                }
                .hoverable(interactionSource)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(interactionSource = interactionSource, indication = null) {
                    if (node.isDirectory) onToggleDirectory(node.path) else onSelectFile(node.path)
                }
                .pointerInput(node.path) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                event.changes.forEach { it.consume() }
                                onRename(node)
                            }
                        }
                    }
                }
                .padding(start = (6 + depth * stepDp.value.toInt()).dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(16.dp), contentAlignment = Alignment.Center) {
                if (node.isDirectory) {
                    Icon(
                        TreeChevronIcon,
                        contentDescription = null,
                        modifier = Modifier.size(11.dp).rotate(if (expanded) 90f else 0f),
                        tint = Theme.Muted.copy(alpha = 0.78f),
                    )
                }
            }
            Icon(
                if (node.isDirectory) TreeFolderIcon else TreeFileIcon,
                contentDescription = null,
                modifier = Modifier.size(13.5.dp),
                tint = when {
                    selected -> accent
                    node.isDirectory -> Theme.Muted.copy(alpha = 0.90f)
                    else -> Theme.Muted.copy(alpha = 0.65f)
                },
            )
            Spacer(Modifier.width(6.dp))
            Text(
                displayLabel,
                onTextLayout = { nameTruncated = it.hasVisualOverflow },
                fontSize = 12.5.sp,
                fontWeight = when {
                    selected -> FontWeight.SemiBold
                    node.isDirectory -> FontWeight.Medium
                    else -> FontWeight.Normal
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (nameTruncated) {
        PlatformTooltip(
            tooltip = { KnowledgeTreeNameTip(node.name) },
            delayMillis = 500,
            cursorOffset = DpOffset(10.dp, 12.dp),
        ) {
            row()
        }
    } else {
        row()
    }
}

@Composable
private fun KnowledgeTreeNodeView(
    node: KnowledgeTreeNode,
    depth: Int,
    expandedDirs: Set<String>,
    selectedPath: String,
    compact: Boolean = false,
    onToggleDirectory: (String) -> Unit,
    onSelectFile: (String) -> Unit,
    onRename: (KnowledgeTreeNode) -> Unit,
) {
    val isExpanded = node.path in expandedDirs
    KnowledgeTreeRowView(
        node = node,
        depth = depth,
        expanded = isExpanded,
        selected = !node.isDirectory && node.path == selectedPath,
        compact = compact,
        onToggleDirectory = onToggleDirectory,
        onSelectFile = onSelectFile,
        onRename = onRename,
    )
    if (node.isDirectory && isExpanded) {
        node.children.forEach { child ->
            KnowledgeTreeNodeView(child, depth + 1, expandedDirs, selectedPath, compact, onToggleDirectory, onSelectFile, onRename)
        }
    }
}

@Composable
private fun KnowledgeTreeNameTip(name: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Theme.CodeBg,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Text(
            name,
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun CreateSourceQuestionDialog(
    store: AppStore,
    targetPath: String,
    onDismiss: () -> Unit,
) {
    var question by remember { mutableStateOf("") }
    val nextNumber = remember(targetPath) { store.nextSourceQuestionNumber(targetPath) }
    var numberText by remember(targetPath) { mutableStateOf(nextNumber.toString()) }
    val number = numberText.toIntOrNull()
    val duplicate = question.trim().isNotBlank() && question.trim() in remember(targetPath) { store.sourceQuestionTexts(targetPath) }
    AtlasDialog(
        title = "新建题目",
        subtitle = targetPath.ifBlank { "请先在左侧选择 Markdown 文档" },
        onDismiss = onDismiss,
        width = 660.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasButton(
                text = "新建题目",
                variant = AtlasButtonVariant.Primary,
                enabled = targetPath.isNotBlank() && question.isNotBlank() && number != null && number > 0 && !duplicate,
                onClick = {
                    if (number != null && store.createSourceQuestionAt(targetPath, SourceQuestions.Draft(question, ""), number)) onDismiss()
                },
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("输入插入位置，默认填入第 $nextNumber 题；已有题目会向后顺延。", fontSize = 11.5.sp, color = Theme.Muted)
            AtlasTextField(
                value = numberText,
                onValueChange = { value -> if (value.all { it.isDigit() } && value.length <= 6) numberText = value },
                label = "题目序号",
                monospace = true,
                showClear = false,
                modifier = Modifier.width(160.dp),
            )
            if (number != null && number <= 0) Text("题目序号必须是正整数。", fontSize = 12.sp, color = Theme.WarnOrange)
            AtlasTextField(
                value = question,
                onValueChange = { question = it },
                label = "题面内容",
                placeholder = "输入问题正文…",
                singleLine = false,
                minLines = 3,
                maxLines = 8,
                showClear = false,
                modifier = Modifier.fillMaxWidth(),
            )
            if (question.isNotBlank()) {
                Surface(
                    color = Theme.Selected,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Theme.BorderDefault),
                ) {
                    Text("预览：${question.trim()}", Modifier.padding(10.dp), fontSize = 12.5.sp, color = Theme.Accent)
                }
            }
            if (duplicate) Text("该文档已有相同题目，请修改题面。", fontSize = 12.sp, color = Theme.WarnOrange)
        }
    }
}

@Composable
private fun BatchCreateSourceQuestionsDialog(
    store: AppStore,
    targetPath: String,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val drafts = remember(input) { SourceQuestions.parseBatch(input) }
    val duplicateCount = drafts.groupingBy { it.question }.eachCount().count { it.value > 1 }
    val existingQuestions = remember(targetPath) { store.sourceQuestionTexts(targetPath) }
    val existingDuplicateCount = drafts.count { it.question.trim() in existingQuestions }
    AtlasDialog(
        title = "批量新建题目",
        subtitle = targetPath.ifBlank { "请先在左侧选择 Markdown 文档" },
        onDismiss = onDismiss,
        width = 720.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasButton(
                text = "写入 ${drafts.size} 道题目",
                variant = AtlasButtonVariant.Primary,
                enabled = targetPath.isNotBlank() && drafts.isNotEmpty() && duplicateCount == 0 && existingDuplicateCount == 0,
                onClick = {
                    if (store.createSourceQuestions(targetPath, drafts)) onDismiss()
                },
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("每行输入一道题目，系统会自动生成题号和空答案。", fontSize = 11.5.sp, color = Theme.Muted)
            AtlasTextField(
                value = input,
                onValueChange = { input = it },
                label = "题目列表（一行一道）",
                placeholder = "每行一道题…",
                singleLine = false,
                minLines = 12,
                maxLines = 22,
                showClear = false,
                modifier = Modifier.fillMaxWidth(),
            )
            when {
                input.isBlank() -> Text("尚未输入题目。", fontSize = 12.sp, color = Theme.Muted)
                drafts.isEmpty() -> Text("请输入至少一道题目，每行一道。", fontSize = 12.sp, color = Theme.WarnOrange)
                duplicateCount > 0 -> Text("发现重复题目，请修改后再写入。", fontSize = 12.sp, color = Theme.WarnOrange)
                existingDuplicateCount > 0 -> Text("目标文档中已有 $existingDuplicateCount 道同名题目，请修改后再写入。", fontSize = 12.sp, color = Theme.WarnOrange)
                else -> Text("已识别 ${drafts.size} 道题目，写入时会从源文档最大题号之后连续编号。", fontSize = 12.sp, color = Theme.OkGreen)
            }
        }
    }
}

@Composable
private fun RenameKnowledgeNodeDialog(
    store: AppStore,
    node: KnowledgeTreeNode,
    onDismiss: () -> Unit,
) {
    var name by remember(node.path) { mutableStateOf(node.name) }
    fun save() {
        if (store.renameKnowledgeNode(node.path, name)) onDismiss()
    }
    AtlasDialog(
        title = if (node.isDirectory) "重命名目录" else "重命名文件",
        onDismiss = onDismiss,
        width = 410.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasButton("保存", variant = AtlasButtonVariant.Primary, onClick = ::save)
        },
    ) {
        AtlasTextField(
            value = name,
            onValueChange = { name = it },
            label = if (node.isDirectory) "目录名" else "文件名",
            modifier = Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                if (event.key == Key.Enter && event.type == KeyEventType.KeyUp) {
                    save()
                    true
                } else {
                    false
                }
            },
        )
        Text(
            if (node.isDirectory) "不能包含 / 或 \\。" else "文件名会保留 .md 后缀。",
            fontSize = 11.5.sp,
            color = Theme.Muted,
        )
    }
}

@Composable
private fun MoveSourceQuestionDialog(
    store: AppStore,
    entry: SourceQuestions.Entry,
    targetCandidates: List<String>,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf("") }
    var targetQuery by remember(entry.id) { mutableStateOf("") }
    val filteredTargetCandidates = targetCandidates.filter { it.contains(targetQuery.trim(), ignoreCase = true) }
    AtlasDialog(
        title = "移动题目到其他文档",
        subtitle = "当前文档：${entry.sourcePath}",
        onDismiss = onDismiss,
        width = 660.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasButton(
                text = "移动",
                variant = AtlasButtonVariant.Primary,
                enabled = selected.isNotBlank(),
                onClick = {
                    store.moveSourceQuestion(entry, selected)
                    onDismiss()
                },
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(entry.question, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("目标文档", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                AtlasTextField(
                    value = targetQuery,
                    onValueChange = { targetQuery = it },
                    modifier = Modifier.width(260.dp),
                    placeholder = "搜索目标文档…",
                    leadingIcon = AtlasSearchIcon,
                )
            }
            if (selected.isNotBlank() && selected !in filteredTargetCandidates) {
                Text("已选目标：$selected", fontSize = 11.sp, color = Theme.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (targetCandidates.isEmpty()) {
                Text("没有其他纳入题库映射的文档可作目标。", fontSize = 12.sp, color = Theme.WarnOrange)
            } else if (filteredTargetCandidates.isEmpty()) {
                Text("没有匹配的目标文档。", fontSize = 12.sp, color = Theme.Muted)
            }
            filteredTargetCandidates.forEach { path ->
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { selected = path }
                        .background(if (selected == path) Theme.Selected else androidx.compose.ui.graphics.Color.Transparent)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        TreeFileIcon,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (selected == path) Theme.Accent else Theme.Muted,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        path,
                        fontSize = 12.sp,
                        color = if (selected == path) Theme.Accent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                "移动后题目会追加到目标文档末尾，题号按目标文档现有最大题号续排；源文档剩余题目自动重新编号。",
                fontSize = 11.sp,
                color = Theme.Muted,
            )
        }
    }
}

@Composable
private fun EditSourceQuestionDialog(
    store: AppStore,
    entries: List<SourceQuestions.Entry>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    // 保存会触发 AppStore 重载；编辑会话必须使用稳定快照，不能跟着外层 visible 短暂清空。
    var stableEntries by remember { mutableStateOf(entries.toList()) }
    var currentIndex by remember { mutableStateOf(initialIndex.coerceIn(0, (stableEntries.size - 1).coerceAtLeast(0))) }
    var isSaving by remember { mutableStateOf(false) }
    var conflictEntry by remember { mutableStateOf<SourceQuestions.Entry?>(null) }
    var conflictEntryMissing by remember { mutableStateOf(false) }
    val safeIndex = safeQuestionIndex(currentIndex, stableEntries.size)
    if (safeIndex == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val entry = stableEntries[safeIndex]
    val pastedImageRefs = remember(entry.sourcePath) { mutableStateListOf<String>() }
    // 用列表位置保持编辑稿：冲突重载可能改变题目 id，但不能因此丢掉尚未保存的输入。
    var questionValue by remember(safeIndex) { mutableStateOf(TextFieldValue(entry.question)) }
    val question = questionValue.text
    var answer by remember(safeIndex) { mutableStateOf(TextFieldValue(entry.answer)) }
    var status by remember(safeIndex) { mutableStateOf(entry.status) }
    var tagsText by remember(safeIndex) { mutableStateOf(entry.tags.joinToString("，")) }
    fun dismissEditor() {
        store.cleanupUnreferencedQuestionImages(pastedImageRefs.toList() + listOf(questionValue.text, answer.text))
        pastedImageRefs.clear()
        onDismiss()
    }
    fun refreshConflictEntry() {
        val latest = latestQuestionEntryAfterConflict(store.sourceQuestions, entry)
        if (latest == null) {
            conflictEntry = null
            conflictEntryMissing = true
            return
        }
        stableEntries = stableEntries.toMutableList().also { it[safeIndex] = latest }
        conflictEntry = latest
        conflictEntryMissing = false
    }
    fun reloadConflictEntry() {
        val latest = conflictEntry ?: return
        store.cleanupUnreferencedQuestionImages(pastedImageRefs.toList() + listOf(question, answer.text))
        pastedImageRefs.clear()
        questionValue = TextFieldValue(latest.question)
        answer = TextFieldValue(latest.answer)
        status = latest.status
        tagsText = latest.tags.joinToString("，")
        conflictEntry = null
        conflictEntryMissing = false
    }
    fun saveCurrentQuestion(): Boolean {
        val saved = store.saveSourceQuestion(entry, question, answer.text, status, SourceQuestions.normalizeTags(listOf(tagsText)))
        if (!saved) refreshConflictEntry() else {
            conflictEntry = null
            conflictEntryMissing = false
        }
        return saved
    }
    fun saveAndMove(target: Int): Boolean {
        if (question.isBlank()) return false
        if (!saveCurrentQuestion()) return false
        val updatedDocument = store.sourceQuestionFile().readText(Charsets.UTF_8)
        val updatedByNumber = SourceQuestions.parse(entry.sourcePath, updatedDocument, listOf(entry.sourcePath))
            .associateBy { it.number }
        stableEntries = stableEntries.map { updatedByNumber[it.number] ?: it }
        store.cleanupUnreferencedQuestionImages(pastedImageRefs.toList() + listOf(entry.question, entry.answer))
        pastedImageRefs.clear()
        currentIndex = target
        return true
    }
    fun saveAndMoveOnce(target: Int) {
        if (!canNavigateQuestionEditor(isSaving, target, stableEntries.size)) return
        isSaving = true
        try {
            saveAndMove(target)
        } finally {
            isSaving = false
        }
    }
    AtlasDialog(
        title = "编辑 Q${entry.number}（${safeIndex + 1}/${stableEntries.size}）",
        subtitle = "保存后直接写回 ${entry.sourcePath}",
        onDismiss = ::dismissEditor,
        width = 820.dp,
        actions = {
            val previous = adjacentQuestionIndex(safeIndex, stableEntries.size, -1)
            val next = adjacentQuestionIndex(safeIndex, stableEntries.size, 1)
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = ::dismissEditor)
            Spacer(Modifier.weight(1f))
            AtlasButton(
                text = if (conflictEntry != null) "确认覆盖并上一个" else "保存并上一个",
                variant = AtlasButtonVariant.Secondary,
                enabled = !isSaving && !conflictEntryMissing && previous != null,
                onClick = { previous?.let { saveAndMoveOnce(it) } },
            )
            AtlasButton(
                text = if (conflictEntry != null) "确认覆盖并下一个" else "保存并下一个",
                variant = AtlasButtonVariant.Secondary,
                enabled = !isSaving && !conflictEntryMissing && next != null,
                onClick = { next?.let { saveAndMoveOnce(it) } },
            )
            AtlasButton(
                text = if (conflictEntry != null) "确认覆盖并保存" else "保存到源文档",
                variant = AtlasButtonVariant.Primary,
                enabled = !isSaving && !conflictEntryMissing,
                onClick = {
                    if (!isSaving && !conflictEntryMissing && question.isNotBlank()) {
                        isSaving = true
                        try {
                            if (saveCurrentQuestion()) dismissEditor()
                        } finally {
                            isSaving = false
                        }
                    }
                },
            )
        },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val pendingConflict = conflictEntry
            if (pendingConflict != null) {
                Row(
                    Modifier.fillMaxWidth().background(Theme.WarnOrange.copy(alpha = 0.10f), MaterialTheme.shapes.small).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "源文档在编辑期间已修改。当前编辑稿尚未保存；确认将覆盖 Q${pendingConflict.number}「${pendingConflict.question}」的当前内容。",
                        Modifier.weight(1f),
                        color = Theme.WarnOrange,
                        fontSize = 12.sp,
                    )
                    AtlasButton("重新载入", variant = AtlasButtonVariant.Secondary, size = AtlasButtonSize.Compact, onClick = ::reloadConflictEntry)
                }
            } else if (conflictEntryMissing) {
                Text(
                    "源文档已修改，且找不到原题号；当前编辑稿尚未保存。请复制需要保留的内容后取消，再重新打开题目。",
                    Modifier.fillMaxWidth().background(Theme.WarnOrange.copy(alpha = 0.10f), MaterialTheme.shapes.small).padding(10.dp),
                    color = Theme.WarnOrange,
                    fontSize = 12.sp,
                )
            }
            OutlinedTextField(
                questionValue,
                { questionValue = it },
                Modifier.fillMaxWidth().questionImagePasteKeys(
                    store, entry.sourcePath, { questionValue.text }, { questionValue }, { questionValue = it },
                    { pastedImageRefs += it }, inline = true,
                ),
                label = { Text("题目") },
                minLines = 2,
                colors = atlasOutlinedTextFieldColors(),
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("完成状态（写进 Q 行的 [key] 前缀，如 [done]；todo 不写标记）", fontSize = 11.sp, color = Theme.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuestionStatus.values().forEach { candidate ->
                        QuestionStatusChoice(candidate, candidate == status) { status = candidate }
                    }
                }
            }
            AtlasTextField(
                value = tagsText,
                onValueChange = { tagsText = it.replace('\n', ' ').replace('\r', ' ') },
                modifier = Modifier.fillMaxWidth(),
                label = "分类标签（用逗号分隔）",
                placeholder = "例如 init，启动流程",
            )
            val previewTags = SourceQuestions.normalizeTags(listOf(tagsText))
            if (previewTags.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    previewTags.take(5).forEach { tag -> SourceQuestionTag(tag, false, store.settings.questionTagFontSize) {} }
                    if (previewTags.size > 5) Text("+${previewTags.size - 5}", fontSize = 11.sp, color = Theme.Muted)
                }
            }
            OutlinedTextField(
                answer,
                { answer = it },
                Modifier.fillMaxWidth()
                    .questionImagePasteKeys(
                        store, entry.sourcePath, { questionValue.text }, { answer }, { answer = it },
                        { pastedImageRefs += it },
                    )
                    .markdownFormatKeys { prefix, suffix ->
                    answer = answer.toggleMarkdownWrap(prefix, suffix)
                },
                label = { Text("答案 Markdown") },
                minLines = 8,
                maxLines = 16,
                colors = atlasOutlinedTextFieldColors(),
            )
            Text(
                "截图 Ctrl+V 插入图片；选中文字按 Ctrl+B 加粗 · Ctrl+I 斜体 · Ctrl+` 行内代码（再按一次取消）",
                fontSize = 11.sp,
                color = Theme.Muted,
            )
        }
    }
}

@Composable
private fun SourceQuestionTag(
    label: String,
    editable: Boolean,
    fontSizeSp: Int,
    isPlaceholder: Boolean = false,
    visible: Boolean = true,
    onClick: () -> Unit,
) {
    val displayText = if (isPlaceholder) AnnotatedString("+ 标签") else buildAnnotatedString {
        append("#$label")
        addStyle(SpanStyle(color = Theme.Muted.copy(alpha = 0.82f)), 0, 1)
    }
    val canClick = editable && visible
    Text(
        text = displayText,
        modifier = Modifier
            .widthIn(max = 216.dp)
            .graphicsLayer { alpha = if (visible) 1f else 0f }
            .then(if (canClick) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(
                enabled = canClick,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 2.dp, vertical = 2.dp),
        fontSize = fontSizeSp.sp,
        color = if (isPlaceholder) Theme.Muted.copy(alpha = 0.62f) else Theme.Tag,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun QuestionCardAction(
    label: String,
    color: Color,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        !hovered -> Color.Transparent
        danger -> Theme.BadRed.copy(alpha = 0.14f)
        else -> Theme.Hover
    }
    Box(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (hovered && !danger && color == Theme.Muted) MaterialTheme.colorScheme.onSurface else color,
        )
    }
}

private fun questionStatusLabel(status: QuestionStatus): String = when (status) {
    QuestionStatus.TODO -> "待学习"
    QuestionStatus.LEARNING -> "学习中"
    QuestionStatus.DONE -> "已完成"
}

@Composable
private fun questionStatusAccent(status: QuestionStatus): Color = when (status) {
    QuestionStatus.DONE -> Theme.OkGreen
    QuestionStatus.LEARNING -> Theme.WarnOrange
    QuestionStatus.TODO -> Theme.Muted
}

@Composable
private fun QuestionStatusControl(
    status: QuestionStatus,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onStatusSelected: (QuestionStatus) -> Unit,
) {
    val description = questionStatusLabel(status)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(modifier.size(24.dp)) {
        Box(
            Modifier.align(Alignment.Center)
                .size(24.dp)
                .clip(CircleShape)
                .background(if (enabled && hovered) Theme.Hover else Color.Transparent)
                .hoverable(interaction)
                .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                .semantics { contentDescription = "状态：$description" }
                .clickable(enabled = enabled, interactionSource = interaction, indication = null) { onExpandedChange(true) },
            contentAlignment = Alignment.Center,
        ) {
            QuestionStatusGlyph(status, Modifier.size(18.dp))
        }
        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            QuestionStatus.values().forEach { candidate ->
                DropdownMenuItem(
                    text = { Text(questionStatusLabel(candidate)) },
                    leadingIcon = { QuestionStatusGlyph(candidate, Modifier.size(18.dp)) },
                    onClick = { onStatusSelected(candidate) },
                )
            }
        }
    }
}

@Composable
private fun QuestionStatusGlyph(status: QuestionStatus, modifier: Modifier = Modifier) {
    val accent = questionStatusAccent(status)
    Canvas(
        modifier.size(18.dp),
    ) {
        val stroke = 1.5.dp.toPx()
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f - stroke
        drawCircle(accent.copy(alpha = 0.88f), radius, center, style = Stroke(width = stroke))
        when (status) {
            QuestionStatus.TODO -> drawLine(
                accent,
                Offset(center.x - radius * 0.45f, center.y),
                Offset(center.x + radius * 0.45f, center.y),
                stroke,
                cap = StrokeCap.Round,
            )
            QuestionStatus.DONE -> {
                val check = Path().apply {
                    moveTo(center.x - 3.4.dp.toPx(), center.y + 0.1.dp.toPx())
                    lineTo(center.x - 1.0.dp.toPx(), center.y + 2.5.dp.toPx())
                    lineTo(center.x + 3.8.dp.toPx(), center.y - 2.7.dp.toPx())
                }
                drawPath(check, accent, style = Stroke(width = stroke, cap = StrokeCap.Round))
            }
            QuestionStatus.LEARNING -> {
                drawLine(
                    accent,
                    Offset(center.x, center.y),
                    Offset(center.x, center.y - radius * 0.52f),
                    stroke,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    accent,
                    center,
                    Offset(center.x + radius * 0.42f, center.y + radius * 0.25f),
                    stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun QuestionStatusChoice(status: QuestionStatus, selected: Boolean, onClick: () -> Unit) {
    val accent = questionStatusAccent(status)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(8.dp)
    Surface(
        color = when {
            selected -> accent.copy(alpha = 0.14f)
            hovered -> Theme.Hover
            else -> Color.Transparent
        },
        shape = shape,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) accent else Theme.Muted.copy(alpha = 0.3f)),
        modifier = Modifier.clip(shape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
            Text(
                questionStatusLabel(status),
                fontSize = 13.sp,
                color = if (selected) accent else Theme.Muted,
            )
        }
    }
}
