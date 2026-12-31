package atlas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ContextMenuRepresentation
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalContextMenuRepresentation
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.Cursor
import java.awt.MouseInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * undecorated 窗口的自定义 chrome（PRD v0.11：顶栏与系统标题栏融为一体）：
 * 顶栏拖动区、双击最大化、边缘隐形缩放热区、窗口控制按钮。
 */

/** 缩放热区边缘厚度 / 角落尺寸 / 无装饰窗口最小尺寸 */
private val EdgeThickness = 5.dp
private val CornerSize = 16.dp
private val AppWindowMinSize = DpSize(720.dp, 480.dp)

/** 顶栏拖动移动窗口；双击切换最大化。最大化状态忽略拖动。
 *  拖动用「OS 指针屏幕坐标闭环」：每个拖动事件读 MouseInfo 的真实指针屏幕位置，
 *  减去按下时记录的抓取偏移得到窗口目标位置，按帧合并写入 state.position。
 *  Compose Desktop 的 WindowState.position 数值就是屏幕像素（componentMoved 回写
 *  window.x.dp 即此约定），所以全程用原始像素、不做密度换算。
 *  绝不能用 Compose 本地坐标增量做航位推算：窗口被我们自己移动后，指针不动也会收到
 *  合成移动事件，增量方向翻转，窗口会在两个位置间来回振荡（2026-09-24 用户录屏：拖动乱串闪烁）；
 *  高 DPI 缩放屏上增量还会带密度倍率误差。 */
fun Modifier.appTitleBarDrag(state: WindowState): Modifier = composed {
    pointerInput(Unit) {
        coroutineScope {
            // 仅在真正拖动期间按帧合并写回 position，空闲时不空转 withFrameNanos，避免干扰主线程帧节奏。
            var pending: WindowPosition? = null
            var syncJob: Job? = null
            var grabX = 0f
            var grabY = 0f
            var dragging = false
            fun stopSync() {
                dragging = false
                syncJob?.cancel()
                syncJob = null
                pending?.let { state.position = it; pending = null }
            }
            detectDragGestures(
                onDragStart = {
                    val pos = state.position
                    val pointer = MouseInfo.getPointerInfo()?.location
                    if (pos is WindowPosition.Absolute && state.placement == WindowPlacement.Floating && pointer != null) {
                        grabX = pointer.x - pos.x.value
                        grabY = pointer.y - pos.y.value
                        dragging = true
                        syncJob?.cancel()
                        syncJob = launch {
                            while (true) {
                                withFrameNanos { }
                                pending?.let { state.position = it; pending = null }
                            }
                        }
                    } else {
                        dragging = false
                    }
                },
                onDrag = { change, _ ->
                    change.consume()
                    if (!dragging) return@detectDragGestures
                    val pointer = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                    pending = WindowPosition((pointer.x - grabX).dp, (pointer.y - grabY).dp)
                },
                onDragEnd = { stopSync() },
                onDragCancel = { stopSync() },
            )
        }
    }.pointerInput(Unit) {
        detectTapGestures(onDoubleTap = { toggleMaximize(state) })
    }
}

private fun toggleMaximize(state: WindowState) {
    state.placement = if (state.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized
}

private enum class WindowResizeArea { N, S, E, W, NE, NW, SE, SW }

/** 边缘/角落隐形缩放热区（放在窗口根 Box 的最外层，最大化时不生效）。 */
private fun Modifier.windowResizeArea(state: WindowState, area: WindowResizeArea): Modifier = composed {
    val cursor = remember(area) {
        PointerIcon(
            Cursor.getPredefinedCursor(
                when (area) {
                    WindowResizeArea.N -> Cursor.N_RESIZE_CURSOR
                    WindowResizeArea.S -> Cursor.S_RESIZE_CURSOR
                    WindowResizeArea.E -> Cursor.E_RESIZE_CURSOR
                    WindowResizeArea.W -> Cursor.W_RESIZE_CURSOR
                    WindowResizeArea.NE -> Cursor.NE_RESIZE_CURSOR
                    WindowResizeArea.NW -> Cursor.NW_RESIZE_CURSOR
                    WindowResizeArea.SE -> Cursor.SE_RESIZE_CURSOR
                    WindowResizeArea.SW -> Cursor.SW_RESIZE_CURSOR
                }
            )
        )
    }
    pointerInput(area) {
        coroutineScope {
            // 与拖动同理：仅在缩放拖动期间按帧合并写回，空闲零空转协程。
            var pending: Pair<DpSize, WindowPosition>? = null
            var syncJob: Job? = null
            var originW = 0.dp; var originH = 0.dp; var originX = 0.dp; var originY = 0.dp
            var hasOrigin = false
            var accX = 0f; var accY = 0f
            fun stopSync() {
                syncJob?.cancel()
                syncJob = null
                pending?.let { (size, pos) ->
                    state.size = size
                    state.position = pos
                    pending = null
                }
            }
            detectDragGestures(
                onDragStart = {
                    originW = state.size.width; originH = state.size.height
                    val pos = state.position
                    if (pos is WindowPosition.Absolute) {
                        originX = pos.x; originY = pos.y; hasOrigin = true
                        syncJob?.cancel()
                        syncJob = launch {
                            while (true) {
                                withFrameNanos { }
                                pending?.let { (size, pos) ->
                                    state.size = size
                                    state.position = pos
                                    pending = null
                                }
                            }
                        }
                    } else {
                        hasOrigin = false
                    }
                    accX = 0f; accY = 0f
                },
                onDragEnd = { stopSync() },
                onDragCancel = { stopSync() },
                onDrag = { change, amount ->
                    change.consume()
                    if (!hasOrigin || state.placement != WindowPlacement.Floating) return@detectDragGestures
                    accX += amount.x; accY += amount.y
                    val dx = accX.toDp(); val dy = accY.toDp()
                    var w = originW; var h = originH; var x = originX; var y = originY
                    when (area) {
                        WindowResizeArea.E, WindowResizeArea.NE, WindowResizeArea.SE ->
                            w = (w + dx).coerceAtLeast(AppWindowMinSize.width)
                        WindowResizeArea.W, WindowResizeArea.NW, WindowResizeArea.SW -> {
                            w = (w - dx).coerceAtLeast(AppWindowMinSize.width); x = originX + (originW - w)
                        }
                        else -> {}
                    }
                    when (area) {
                        WindowResizeArea.S, WindowResizeArea.SE, WindowResizeArea.SW ->
                            h = (h + dy).coerceAtLeast(AppWindowMinSize.height)
                        WindowResizeArea.N, WindowResizeArea.NE, WindowResizeArea.NW -> {
                            h = (h - dy).coerceAtLeast(AppWindowMinSize.height); y = originY + (originH - h)
                        }
                        else -> {}
                    }
                    pending = DpSize(w, h) to WindowPosition(x, y)
                },
            )
        }
    }.pointerHoverIcon(cursor)
}

/** 窗口根包装：内容之上叠加边缘缩放热区（最大化时不绘制，避免挡住内容边缘的交互）。 */
@Composable
fun WindowResizeBorders(state: WindowState, content: @Composable BoxScope.() -> Unit) {
    val floating = state.placement == WindowPlacement.Floating
    Box(
        Modifier.fillMaxSize()
            .then(if (floating) Modifier.border(1.dp, Theme.BorderDefault, RectangleShape) else Modifier),
    ) {
        content()
        if (floating) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(EdgeThickness).windowResizeArea(state, WindowResizeArea.N))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(EdgeThickness).windowResizeArea(state, WindowResizeArea.S))
            Box(Modifier.align(Alignment.CenterStart).width(EdgeThickness).fillMaxHeight().windowResizeArea(state, WindowResizeArea.W))
            Box(Modifier.align(Alignment.CenterEnd).width(EdgeThickness).fillMaxHeight().windowResizeArea(state, WindowResizeArea.E))
            Box(Modifier.align(Alignment.TopStart).size(CornerSize).windowResizeArea(state, WindowResizeArea.NW))
            Box(Modifier.align(Alignment.TopEnd).size(CornerSize).windowResizeArea(state, WindowResizeArea.NE))
            Box(Modifier.align(Alignment.BottomStart).size(CornerSize).windowResizeArea(state, WindowResizeArea.SW))
            Box(Modifier.align(Alignment.BottomEnd).size(CornerSize).windowResizeArea(state, WindowResizeArea.SE))
        }
    }
}

/** 顶栏右侧的窗口控制按钮：最小化 / 最大化-还原 / 关闭（全部用几何图形绘制，避免字体缩放失真）。 */
@Composable
fun WindowControlButtons(state: WindowState, onClose: () -> Unit) {
    val restingGlyph = Theme.Muted
    val hoverGlyph = MaterialTheme.colorScheme.onSurface
    val closeHoverGlyph = Color.White
    val restoreFill = Theme.Chrome
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        ChromeButton("最小化", onClick = { state.isMinimized = true }) { hovered ->
            Box(Modifier.width(10.dp).height(1.25.dp).background(if (hovered) hoverGlyph else restingGlyph))
        }
        ChromeButton(if (state.placement == WindowPlacement.Maximized) "还原" else "最大化", onClick = { toggleMaximize(state) }) { hovered ->
            val strokeColor = if (hovered) hoverGlyph else restingGlyph
            if (state.placement == WindowPlacement.Maximized) {
                Box(Modifier.size(10.dp)) {
                    Box(Modifier.align(Alignment.TopEnd).size(7.5.dp).border(1.1.dp, strokeColor, RectangleShape))
                    Box(
                        Modifier.align(Alignment.BottomStart).size(7.5.dp)
                            .background(if (hovered) Theme.Hover else restoreFill, RectangleShape)
                            .border(1.1.dp, strokeColor, RectangleShape),
                    )
                }
            } else {
                Box(Modifier.size(8.5.dp).border(1.1.dp, strokeColor, RectangleShape))
            }
        }
        ChromeButton("关闭", hoverColor = Theme.BadRed.copy(alpha = 0.90f), onClick = onClose) { hovered ->
            val crossColor = if (hovered) closeHoverGlyph else restingGlyph
            Canvas(Modifier.size(9.dp)) {
                val stroke = 1.3.dp.toPx()
                drawLine(crossColor, Offset(0.5f, 0.5f), Offset(size.width - 0.5f, size.height - 0.5f), stroke, StrokeCap.Round)
                drawLine(crossColor, Offset(size.width - 0.5f, 0.5f), Offset(0.5f, size.height - 0.5f), stroke, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun ChromeButton(
    desc: String,
    hoverColor: Color = Theme.Hover,
    onClick: () -> Unit,
    glyph: @Composable (hovered: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hover by interaction.collectIsHoveredAsState()
    val bg by androidx.compose.animation.animateColorAsState(
        if (hover) hoverColor else Color.Transparent,
        androidx.compose.animation.core.tween(100),
    )
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
    Box(
        Modifier
            .size(width = 32.dp, height = 26.dp)
            .clip(shape)
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) { glyph(hover) }
}

// ---------- 桌面端统一右键上下文菜单与全局剪贴板通知 ----------

internal sealed interface AtlasContextMenuEntry {
    data class Action(
        val label: String,
        val shortcut: String? = null,
        val isCopy: Boolean = false,
        val enabled: Boolean = true,
        val onClick: () -> Unit,
    ) : AtlasContextMenuEntry

    data object Divider : AtlasContextMenuEntry
}

/** 将 Compose 默认英文右键项本地化为简洁中文并附带快捷键提示。 */
internal fun localizeContextMenuAction(rawLabel: String): Pair<String, String?> = when (rawLabel.trim().lowercase()) {
    "copy", "复制" -> "复制" to "Ctrl+C"
    "cut", "剪切" -> "剪切" to "Ctrl+X"
    "paste", "粘贴" -> "粘贴" to "Ctrl+V"
    "select all", "全选" -> "全选" to "Ctrl+A"
    else -> rawLabel to null
}

/** 清理首尾与连续重复的分隔线，避免右键菜单底部出现孤立横线。 */
internal fun normalizeContextMenuEntries(entries: List<AtlasContextMenuEntry>): List<AtlasContextMenuEntry> {
    val out = ArrayList<AtlasContextMenuEntry>(entries.size)
    for (entry in entries) {
        if (entry is AtlasContextMenuEntry.Divider) {
            if (out.isNotEmpty() && out.last() !is AtlasContextMenuEntry.Divider) out += entry
        } else {
            out += entry
        }
    }
    while (out.isNotEmpty() && out.last() is AtlasContextMenuEntry.Divider) out.removeAt(out.lastIndex)
    return out
}

/** 跟随当前深浅主题的右键菜单卡片（取代 Compose 默认刺眼白底 Copy 弹窗）。 */
@Composable
internal fun AtlasContextMenuPopupCard(
    entries: List<AtlasContextMenuEntry>,
    onAfterClick: () -> Unit = {},
) {
    val normalized = remember(entries) { normalizeContextMenuEntries(entries) }
    if (normalized.isEmpty()) return
    val showLeadingIconColumn = remember(normalized) {
        normalized.any { it is AtlasContextMenuEntry.Action && it.isCopy }
    }
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = Theme.Elevated,
        border = BorderStroke(1.dp, Theme.BorderDefault),
        shadowElevation = if (Theme.IsDark) 14.dp else 10.dp,
    ) {
        Column(
            Modifier
                .widthIn(min = 148.dp, max = 228.dp)
                .width(IntrinsicSize.Max)
                .padding(4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            normalized.forEach { entry ->
                when (entry) {
                    AtlasContextMenuEntry.Divider -> Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp, horizontal = 6.dp)
                            .height(1.dp)
                            .background(Theme.BorderHairline),
                    )
                    is AtlasContextMenuEntry.Action -> {
                        val interaction = remember { MutableInteractionSource() }
                        val hovered by interaction.collectIsHoveredAsState()
                        val rowShape = RoundedCornerShape(6.dp)
                        val textColor = when {
                            !entry.enabled -> Theme.Muted.copy(alpha = 0.45f)
                            hovered -> MaterialTheme.colorScheme.onSurface
                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(30.dp)
                                .clip(rowShape)
                                .background(if (hovered && entry.enabled) Theme.Hover else Color.Transparent)
                                .hoverable(interaction, enabled = entry.enabled)
                                .pointerHoverIcon(if (entry.enabled) PointerIcon.Hand else PointerIcon.Default)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                    enabled = entry.enabled,
                                ) {
                                    entry.onClick()
                                    onAfterClick()
                                }
                                .padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (showLeadingIconColumn) {
                                Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                                    if (entry.isCopy) {
                                        Icon(
                                            AtlasCopyIcon,
                                            contentDescription = null,
                                            modifier = Modifier.size(13.dp),
                                            tint = if (hovered && entry.enabled) Theme.Accent else Theme.Muted,
                                        )
                                    }
                                }
                            }
                            Text(
                                entry.label,
                                style = AtlasOpticalTextStyle.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textColor,
                                ),
                                maxLines = 1,
                            )
                            Spacer(Modifier.weight(1f))
                            if (!entry.shortcut.isNullOrBlank()) {
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    entry.shortcut,
                                    style = AtlasOpticalTextStyle.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.5.sp,
                                        lineHeight = 13.sp,
                                        color = Theme.Muted.copy(alpha = if (entry.enabled) 0.72f else 0.35f),
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal class NotifyingClipboard(
    private val delegate: Clipboard,
    private val onCopied: (String) -> Unit,
) : Clipboard {
    override val nativeClipboard: NativeClipboard get() = delegate.nativeClipboard
    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()
    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        delegate.setClipEntry(clipEntry)
        if (clipEntry != null) onCopied("已复制")
    }
}

@Suppress("DEPRECATION")
internal class NotifyingClipboardManager(
    private val delegate: ClipboardManager,
    private val onCopied: (String) -> Unit,
) : ClipboardManager {
    override val nativeClipboard: NativeClipboard get() = delegate.nativeClipboard
    override fun setText(annotatedString: AnnotatedString) {
        delegate.setText(annotatedString)
        onCopied("已复制")
    }
    override fun getText(): AnnotatedString? = delegate.getText()
    override fun hasText(): Boolean = delegate.hasText()
    override fun getClip(): ClipEntry? = delegate.getClip()
    override fun setClip(clipEntry: ClipEntry?) {
        delegate.setClip(clipEntry)
        if (clipEntry != null) onCopied("已复制")
    }
}

private class ContextMenuAnchorPositionProvider(
    private val anchorOffset: IntOffset,
    private val marginPx: Int = 6,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val rawX = anchorBounds.left + anchorOffset.x
        val rawY = anchorBounds.top + anchorOffset.y + 4
        val x = if (rawX + popupContentSize.width <= windowSize.width - marginPx) {
            rawX
        } else {
            rawX - popupContentSize.width
        }
        val y = if (rawY + popupContentSize.height <= windowSize.height - marginPx) {
            rawY
        } else {
            anchorBounds.top + anchorOffset.y - popupContentSize.height - 4
        }
        return IntOffset(
            x.coerceIn(marginPx, (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)),
            y.coerceIn(marginPx, (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx)),
        )
    }
}

private object AtlasContextMenuRepresentation : ContextMenuRepresentation {
    @Composable
    override fun Representation(state: ContextMenuState, items: () -> List<ContextMenuItem>) {
        val status = state.status
        if (status !is ContextMenuState.Status.Open) return
        val entries = remember(items) {
            items().map { item ->
                val (label, shortcut) = localizeContextMenuAction(item.label)
                AtlasContextMenuEntry.Action(
                    label = label,
                    shortcut = shortcut,
                    isCopy = label == "复制",
                    enabled = true,
                    onClick = item.onClick,
                )
            }
        }
        if (entries.isEmpty()) return
        val positionProvider = remember(status.rect) {
            ContextMenuAnchorPositionProvider(status.rect.topLeft.round())
        }
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = { state.status = ContextMenuState.Status.Closed },
            properties = PopupProperties(focusable = true),
        ) {
            AtlasContextMenuPopupCard(
                entries = entries,
                onAfterClick = { state.status = ContextMenuState.Status.Closed },
            )
        }
    }
}

/**
 * 桌面端全局能力包装：
 * 1. 替换 Compose Desktop 默认白底右键上下文菜单（SelectionContainer / TextField 均生效），跟随当前深浅主题；
 * 2. 包装 LocalClipboard / LocalClipboardManager，使 Ctrl+C 与右键复制全部统一弹出顶部居中 Toast。
 */
@Suppress("DEPRECATION")
@Composable
fun ProvideAtlasDesktopChromeProviders(
    onCopied: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    val baseClipboard = LocalClipboard.current
    val baseClipboardManager = LocalClipboardManager.current
    val clipboard = remember(baseClipboard, onCopied) { NotifyingClipboard(baseClipboard, onCopied) }
    val clipboardManager = remember(baseClipboardManager, onCopied) { NotifyingClipboardManager(baseClipboardManager, onCopied) }
    CompositionLocalProvider(
        LocalClipboard provides clipboard,
        LocalClipboardManager provides clipboardManager,
        LocalContextMenuRepresentation provides AtlasContextMenuRepresentation,
        content = content,
    )
}
