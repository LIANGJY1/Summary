@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)

package atlas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.DeviceTools
import atlas.core.KanziAssets
import atlas.core.FeishuCheckin
import atlas.core.Log
import atlas.core.MdToPdf
import atlas.core.PetDebugTools
import atlas.core.Prompts
import atlas.core.QuestionStatus
import atlas.core.QuizExport
import atlas.core.Tools
import atlas.core.WmsParser
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.dragData
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class ToolCategory(val title: String) {
    DOCUMENTS("资料处理"),
    DEVICES("设备调试"),
    AUTOMATION("自动化与修复"),
}

enum class ToolsDestination(
    val title: String,
    val description: String,
    internal val category: ToolCategory,
) {
    LOG_DECRYPT("日志解密", "解密 27HM 车机日志压缩包或目录", ToolCategory.DOCUMENTS),
    QUIZ_EXPORT("题库导出", "将同源题目与答案按文档导出为 PDF", ToolCategory.DOCUMENTS),
    MD_TO_PDF("MD 转 PDF", "拖入 Markdown 文件，在同目录生成主题样式 PDF", ToolCategory.DOCUMENTS),
    PROMPTS("提示词库", "管理和复制常用提示词", ToolCategory.DOCUMENTS),
    DEVICE_TOOLS("设备工具箱", "推送 APK、截图、查看日志与维护 ADB", ToolCategory.DEVICES),
    AAOS_DEBUG("AAOS 调试", "执行预设或自定义命令，查看实时输出", ToolCategory.DEVICES),
    PET_DEBUG("萌宠调试", "运行调试场景并查看专用日志", ToolCategory.DEVICES),
    WMS_VIEWER("WMS 查看器", "查看和对比窗口容器树", ToolCategory.DEVICES),
    PHONE_AUTO("任务自动化", "通过 USB 或无线 ADB 运行手机任务", ToolCategory.AUTOMATION),
    IME_FIX("输入法修复", "检查并修复搜狗输入法与 fcitx", ToolCategory.AUTOMATION),
    CODEX_PROXY("Codex 登录修复", "检查代理连通性并修复启动配置", ToolCategory.AUTOMATION);

    companion object {
        val default: ToolsDestination = LOG_DECRYPT
    }
}

internal fun resolveToolsDestination(destination: ToolsDestination?): ToolsDestination =
    destination ?: ToolsDestination.default

internal fun filterTools(query: String): List<ToolsDestination> {
    val needle = query.trim()
    if (needle.isEmpty()) return ToolsDestination.entries
    return ToolsDestination.entries.filter { tool ->
        tool.title.contains(needle, ignoreCase = true) ||
            tool.description.contains(needle, ignoreCase = true) ||
            tool.category.title.contains(needle, ignoreCase = true)
    }
}

private fun isToolRunning(store: AppStore, tool: ToolsDestination): Boolean = when (tool) {
    ToolsDestination.LOG_DECRYPT -> store.hcToolRun.value?.running == true
    ToolsDestination.QUIZ_EXPORT -> store.quizExportRun.value?.running == true
    ToolsDestination.MD_TO_PDF -> store.mdToPdfRun.value?.running == true
    ToolsDestination.AAOS_DEBUG -> store.aaosRunner.state.value.running
    ToolsDestination.PET_DEBUG -> store.petDebugRun.value.running
    ToolsDestination.PHONE_AUTO -> store.feishuRun.value?.running == true || store.feishuWirelessBusy.value
    ToolsDestination.IME_FIX -> store.imeRun.value.running
    ToolsDestination.CODEX_PROXY -> store.codexProxyRun.value.running
    ToolsDestination.PROMPTS, ToolsDestination.DEVICE_TOOLS, ToolsDestination.WMS_VIEWER -> false
}

private val ToolSidebarWidth = 232.dp

@Composable
fun ToolsView(store: AppStore, destination: ToolsDestination?, onDestinationChange: (ToolsDestination?) -> Unit) {
    val active = resolveToolsDestination(destination)
    var sidebarExpanded by remember { mutableStateOf(true) }
    var filterQuery by remember { mutableStateOf("") }

    Row(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = sidebarExpanded,
            enter = expandHorizontally(tween(160)) + fadeIn(tween(140)),
            exit = shrinkHorizontally(tween(160)) + fadeOut(tween(120)),
        ) {
            Row(Modifier.fillMaxHeight()) {
                ToolsSidebar(
                    store = store,
                    active = active,
                    query = filterQuery,
                    onQueryChange = { filterQuery = it },
                    onSelect = { onDestinationChange(it) },
                )
                Box(
                    Modifier.width(1.dp).fillMaxHeight()
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)),
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            ToolWorkspace(
                store = store,
                tool = active,
                sidebarExpanded = sidebarExpanded,
                onToggleSidebar = { sidebarExpanded = !sidebarExpanded },
            )
        }
    }
}

@Composable
private fun ToolsSidebar(
    store: AppStore,
    active: ToolsDestination,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (ToolsDestination) -> Unit,
) {
    val ui = atlasUiTokens()
    val matched = remember(query) { filterTools(query) }

    Column(
        Modifier.width(ToolSidebarWidth)
            .fillMaxHeight()
            .background(Theme.Panel)
            .padding(top = 12.dp, bottom = 12.dp),
    ) {
        ToolFilterField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(10.dp))
        if (matched.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                Text(
                    "没有匹配的工具",
                    Modifier.padding(top = 24.dp),
                    style = ui.typography.secondary,
                    color = Theme.Muted,
                )
            }
        } else {
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                var firstGroup = true
                ToolCategory.entries.forEach { category ->
                    val tools = matched.filter { it.category == category }
                    if (tools.isEmpty()) return@forEach
                    Text(
                        category.title,
                        Modifier.padding(
                            start = 10.dp,
                            end = 10.dp,
                            top = if (firstGroup) 4.dp else 14.dp,
                            bottom = 4.dp,
                        ),
                        style = ui.typography.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = Theme.Muted,
                    )
                    firstGroup = false
                    tools.forEach { tool ->
                        ToolNavItem(
                            tool = tool,
                            selected = tool == active,
                            running = isToolRunning(store, tool),
                            onClick = { onSelect(tool) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolFilterField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val borderColor = if (focused) Theme.Focus else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val shape = RoundedCornerShape(8.dp)

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        interactionSource = interaction,
        textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(Theme.Accent),
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(Theme.InputBg)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 10.dp),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(
                    ToolSearchIcon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (focused) Theme.Accent else Theme.Muted,
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text("筛选工具…", style = ui.typography.secondary, color = Theme.Muted, maxLines = 1)
                    }
                    inner()
                }
                if (value.isNotEmpty()) {
                    Box(
                        Modifier.size(18.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { onValueChange("") }
                            .semantics { contentDescription = "清除筛选" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            ToolClearIcon,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = Theme.Muted,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun ToolNavItem(
    tool: ToolsDestination,
    selected: Boolean,
    running: Boolean,
    onClick: () -> Unit,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val bgColor = when {
        selected -> Theme.Selected
        hovered || focused -> Theme.Hover
        else -> Color.Transparent
    }
    val iconTint = when {
        selected -> Theme.Accent
        hovered || focused -> MaterialTheme.colorScheme.onSurface
        else -> Theme.Muted
    }
    val textColor = when {
        selected -> MaterialTheme.colorScheme.onSurface
        hovered || focused -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.86f)
    }
    val accentColor = Theme.Accent

    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .drawBehind {
                if (selected) {
                    val barW = 2.5.dp.toPx()
                    val inset = 8.dp.toPx()
                    drawRoundRect(
                        color = accentColor,
                        topLeft = Offset(0f, inset),
                        size = Size(barW, (size.height - inset * 2f).coerceAtLeast(4f)),
                        cornerRadius = CornerRadius(barW, barW),
                    )
                }
            }
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(start = 11.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Icon(
            tool.icon(),
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = iconTint,
        )
        Text(
            tool.title,
            Modifier.weight(1f),
            style = ui.typography.body,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (running) {
            Box(
                Modifier.size(12.dp)
                    .clip(CircleShape)
                    .background(Theme.Accent.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(Theme.Accent))
            }
        }
    }
}

@Composable
private fun ToolWorkspace(
    store: AppStore,
    tool: ToolsDestination,
    sidebarExpanded: Boolean,
    onToggleSidebar: () -> Unit,
) {
    val ui = atlasUiTokens()
    val fillsHeight = tool == ToolsDestination.PROMPTS || tool == ToolsDestination.PET_DEBUG || tool == ToolsDestination.AAOS_DEBUG || tool == ToolsDestination.WMS_VIEWER
    val contentMaxWidth = if (fillsHeight || tool == ToolsDestination.WMS_VIEWER) 1240.dp else 960.dp

    Column(Modifier.fillMaxSize()) {
        // 精简工具头：侧栏开关 + 图标徽标 + 标题/分类/一行说明 + 工具级全局操作
        Row(
            Modifier.fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val toggleInteraction = remember { MutableInteractionSource() }
            val toggleHovered by toggleInteraction.collectIsHoveredAsState()
            Box(
                Modifier.size(30.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (toggleHovered) Theme.Hover else Color.Transparent)
                    .hoverable(toggleInteraction)
                    .clickable(interactionSource = toggleInteraction, indication = null, role = Role.Button, onClick = onToggleSidebar)
                    .semantics { contentDescription = if (sidebarExpanded) "收起工具栏" else "展开工具栏" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    ToolSidebarIcon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (toggleHovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
                )
            }
            Surface(
                Modifier.size(34.dp),
                shape = RoundedCornerShape(9.dp),
                color = Theme.Elevated,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        tool.icon(),
                        contentDescription = null,
                        modifier = Modifier.size(17.dp),
                        tint = Theme.Accent,
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(tool.title, style = ui.typography.sectionTitle)
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Theme.Elevated,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            tool.category.title,
                            Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            style = ui.typography.caption,
                            color = Theme.Muted,
                        )
                    }
                }
                Text(
                    tool.description,
                    style = ui.typography.secondary,
                    color = Theme.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (tool == ToolsDestination.PET_DEBUG && store.petDebugRun.value.running) {
                Button(
                    onClick = store::stopPetDebug,
                    colors = ButtonDefaults.buttonColors(containerColor = Theme.BadRed),
                ) { Text("停止运行") }
            }
        }
        VDivider()

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val containerModifier = Modifier.widthIn(max = contentMaxWidth)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(horizontal = 24.dp, vertical = 18.dp)
            key(tool) {
                Box(
                    if (fillsHeight) containerModifier
                    else Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(if (fillsHeight) Modifier.fillMaxSize() else Modifier.widthIn(max = contentMaxWidth).fillMaxWidth().padding(horizontal = 24.dp, vertical = 18.dp)) {
                        when (tool) {
                            ToolsDestination.LOG_DECRYPT -> HcLogDecryptCard(store)
                            ToolsDestination.QUIZ_EXPORT -> QuizExportCard(store)
                            ToolsDestination.MD_TO_PDF -> MdToPdfCard(store)
                            ToolsDestination.PROMPTS -> PromptsCard(store, Modifier.fillMaxSize())
                            ToolsDestination.DEVICE_TOOLS -> DeviceToolboxCard(store)
                            ToolsDestination.AAOS_DEBUG -> AaosDebugView(store)
                            ToolsDestination.PET_DEBUG -> PetDebugCard(store, Modifier.fillMaxSize())
                            ToolsDestination.WMS_VIEWER -> WmsViewerCard(store)
                            ToolsDestination.PHONE_AUTO -> FeishuCheckinCard(store)
                            ToolsDestination.IME_FIX -> SogouImeCard(store)
                            ToolsDestination.CODEX_PROXY -> CodexProxyCard(store)
                        }
                    }
                }
            }
        }
    }
}

/** 统一工具输出区：等宽文本 + 可选中 + 一键复制，所有工具子页共用。 */
@Composable
internal fun ToolOutputBox(
    lines: List<String>,
    store: AppStore,
    modifier: Modifier = Modifier,
    color: Color = Theme.Muted,
    title: String = "输出",
    maxLinesPerRow: Int = Int.MAX_VALUE,
    emptyHint: String? = null,
) {
    val ui = atlasUiTokens()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Theme.CodeBlock,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Theme.Elevated.copy(alpha = 0.45f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = ui.typography.caption, color = Theme.Muted, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                if (lines.isNotEmpty()) {
                    QuietTextAction("复制输出", onClick = {
                        atlas.platform.Platform.setClipboardText(lines.joinToString("\n"))
                        store.showToast("已复制输出")
                    })
                }
            }
            VDivider()
            if (lines.isEmpty()) {
                Text(
                    emptyHint ?: "暂无输出",
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    style = ui.typography.caption,
                    color = Theme.Muted,
                )
            } else {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        lines.forEach { line ->
                            Text(
                                line,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                color = color,
                                maxLines = maxLinesPerRow,
                                overflow = if (maxLinesPerRow < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 统一 ADB 目标设备选择条（设备工具箱 / 萌宠调试 / AAOS 调试共用）。 */
@Composable
internal fun DeviceSelectorRow(
    store: AppStore,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val ui = atlasUiTokens()
    var deviceMenu by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("目标", style = ui.typography.secondary, color = Theme.Muted, modifier = Modifier.width(44.dp))
        Box {
            OutlinedButton(onClick = { store.refreshToolboxDevices(); deviceMenu = true }, enabled = enabled) {
                val selected = store.toolboxSerial
                Text(
                    when {
                        selected == null -> "未检测到设备"
                        ':' in selected -> "$selected（无线）"
                        else -> selected
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = ui.typography.secondary,
                    modifier = Modifier.widthIn(max = 260.dp),
                )
            }
            DropdownMenu(expanded = deviceMenu, onDismissRequest = { deviceMenu = false }) {
                if (store.toolboxDevices.isEmpty()) {
                    DropdownMenuItem(
                        text = { Text("未检测到在线设备", style = ui.typography.secondary, color = Theme.Muted) },
                        onClick = { deviceMenu = false },
                    )
                }
                store.toolboxDevices.forEach { serial ->
                    DropdownMenuItem(
                        text = { Text(if (':' in serial) "$serial（无线）" else serial, style = ui.typography.secondary) },
                        onClick = {
                            store.toolboxSerial = serial
                            deviceMenu = false
                        },
                    )
                }
            }
        }
        trailing()
    }
}

@Composable
private fun HcLogDecryptCard(store: AppStore) {
    val ui = atlasUiTokens()
    val dragHover = remember { mutableStateOf(false) }
    val run = store.hcToolRun.value

    // 系统文件拖入接收：走 CMP 官方外部拖放链路——框架的 AwtDragAndDropManager 已在窗口内容
    // 组件上挂了 AWT DropTarget，XDND 事件按组件边界分发到这里的 DragAndDropTarget。
    // 不能自挂 java.awt.dnd.DropTarget：会被框架在内容组件上的 DropTarget 拦下，收不到任何事件。
    val dropReceiver = remember(store) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragHover.value = true }
            override fun onExited(event: DragAndDropEvent) { dragHover.value = false }
            override fun onEnded(event: DragAndDropEvent) { dragHover.value = false }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragHover.value = false
                if (store.hcToolRun.value?.running == true) return false
                val paths = (event.dragData() as? androidx.compose.ui.draganddrop.DragData.FilesList)
                    ?.readFiles().orEmpty()
                val input = paths.firstOrNull()?.let { File(Tools.normalizeDroppedPath(it)) }
                return when {
                    input == null -> false
                    !Tools.isAcceptableInput(input) -> {
                        store.showToast("仅支持压缩包（zip/7z/tar/rar）或文件夹")
                        false
                    }
                    else -> {
                        Log.i("工具页：拖入 ${input.absolutePath}")
                        store.runHcLogTool(input.absolutePath)
                        true
                    }
                }
            }
        }
    }

    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 拖入区：运行中禁用点击并显示进度，否则显示拖放提示 + 悬停高亮 + 文件选择
            val zoneInteraction = remember { MutableInteractionSource() }
            val pointerHovered by zoneInteraction.collectIsHoveredAsState()
            val activeHover = dragHover.value || (pointerHovered && run?.running != true)
            val zoneColor = when {
                dragHover.value -> Theme.Selected
                activeHover -> Theme.Hover
                else -> Color.Transparent
            }
            val borderColor = if (activeHover) Theme.Focus else MaterialTheme.colorScheme.outlineVariant
            Column(
                Modifier.fillMaxWidth()
                    .height(120.dp)
                    .dragAndDropTarget(
                        shouldStartDragAndDrop = { true },
                        target = dropReceiver,
                    )
                    .clip(RoundedCornerShape(14.dp))
                    .background(zoneColor)
                    .hoverable(zoneInteraction)
                    .then(if (run?.running != true) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .drawBehind {
                        val radiusPx = 14.dp.toPx()
                        val path = Path().apply {
                            addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radiusPx)))
                        }
                        drawPath(
                            path,
                            color = borderColor,
                            style = Stroke(
                                width = if (activeHover) 1.8.dp.toPx() else 1.2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 7.dp.toPx())),
                            ),
                        )
                    }
                    .clickable(enabled = run?.running != true, interactionSource = zoneInteraction, indication = null) {
                        val chosen = chooseLogFile()
                        if (chosen != null) {
                            Log.i("工具页：选择 ${chosen.absolutePath}")
                            store.runHcLogTool(chosen.absolutePath)
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (run?.running == true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                        Text("正在处理（解压 → 解密 → 解压）…", style = ui.typography.body, color = Theme.Accent)
                    }
                    Text(shortenHome(run.inputPath), style = ui.typography.caption, color = Theme.Muted)
                } else {
                    Text(
                        if (dragHover.value) "松开即可开始" else "把日志压缩包或文件夹拖到这里",
                        style = ui.typography.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (activeHover) Theme.Accent else MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "支持 zip · 7z · tar · rar，或直接拖已解压的目录；点击此处也可选择",
                        style = ui.typography.caption,
                        color = Theme.Muted,
                    )
                }
            }

            // 运行结果：状态 + 摘要 + 打开输出目录 + 可复制脚本输出
            run?.let { r ->
                if (!r.running) {
                    val ok = r.exitCode == 0
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Theme.OkGreen else Theme.BadRed))
                        Text(
                            r.summary ?: if (ok) "完成" else "未成功",
                            style = ui.typography.secondary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.weight(1f))
                        r.outputDir?.let { dir ->
                            QuietTextAction("打开输出目录", onClick = { openDirectory(store, dir) })
                        }
                    }
                    Text(shortenHome(r.inputPath), style = ui.typography.caption, color = Theme.Muted)
                    if (r.tail.isNotEmpty()) {
                        ToolOutputBox(
                            lines = r.tail,
                            store = store,
                            color = if (ok) Theme.Muted else Theme.BadRed,
                            title = "解密日志",
                        )
                    }
                }
            }
        }
    }
}

/**
 * 任务自动化卡片（UI 一律中性文案，不出现具体业务字样）：
 * 一键执行，无线优先、USB 兜底；链路状态自动检测；配置与帮助默认折叠。
 * 逻辑在 core/FeishuCheckin；PIN 存独立 0600 文件，不经 settings.properties。
 */
@Composable
private fun FeishuCheckinCard(store: AppStore) {
    val ui = atlasUiTokens()
    val run = store.feishuRun.value
    val running = run?.running == true
    val link = store.feishuLink.value

    var advanced by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var manualChecking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(store.settings.feishuMode) }
    // ip 以 settings 为 key：USB 转无线在 store 侧落新地址后，输入框跟随刷新（不残留旧值）
    var ip by remember(store.settings.feishuIp) { mutableStateOf(store.settings.feishuIp) }
    var port by remember { mutableStateOf(store.settings.feishuPort.toString()) }
    var pin by remember { mutableStateOf(FeishuCheckin.readPin(store.configDir)) }
    val pinSet = pin.isNotBlank()

    // 卡片可见期间每 10s 刷新链路状态（离开工具页自动停止）
    LaunchedEffect(Unit) {
        while (isActive) {
            store.refreshFeishuLink()
            delay(10_000)
        }
    }

    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 链路状态行：纯状态读数；重新检测归入下方动作行，避免右缘两行散排
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val dotColor = when {
                    running -> Theme.Accent
                    link?.connected == true -> Theme.OkGreen
                    link == null -> Theme.Muted
                    else -> Theme.BadRed
                }
                Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                Text(
                    link?.describe() ?: "正在检测手机连接…",
                    style = ui.typography.secondary,
                    color = if (link?.connected == true) MaterialTheme.colorScheme.onSurface else Theme.Muted,
                )
            }

            // 无线一键配置：免理解无线调试的 IP/端口配对流程，插 USB 点一下即可（§6.4.18）
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietTextAction(
                    if (store.feishuWirelessBusy.value) "转换中…" else "USB 一键转无线",
                    onClick = { store.feishuUsbToWireless() },
                    enabled = !running && !store.feishuWirelessBusy.value,
                )
                Text(
                    "没配过无线？插上 USB 数据线点一下：自动读取手机 Wi-Fi 地址并切到无线，无需手动填写",
                    style = ui.typography.caption,
                    color = Theme.Muted,
                    modifier = Modifier.weight(1f),
                )
            }

            // 首次使用：PIN 未配置时内联提示输入
            if (!pinSet) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PinField(pin) { pin = it }
                    QuietTextAction("保存", onClick = {
                        store.saveFeishuPin(pin)
                        store.showToast("配置已保存")
                    })
                }
            }

            // 一键执行（自适应换行，避免带侧栏时右侧按钮被裁切）
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(onClick = { store.runFeishuCheckin() }, enabled = !running) {
                        Text(if (running) "执行中…" else "开始执行")
                    }
                    if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                    QuietTextAction(
                        "测试通路",
                        onClick = { store.runFeishuLinkTest() },
                        enabled = !running,
                    )
                    QuietTextAction(
                        if (manualChecking) "检测中…" else "重新检测",
                        onClick = {
                            manualChecking = true
                            scope.launch {
                                val link = store.refreshFeishuLinkNow()
                                // 无设备时检测结果与原状态相同，状态行不会变化：用 toast 显式报告结果
                                delay(450)
                                manualChecking = false
                                store.showToast(
                                    when {
                                        link == null -> "检测失败：无法运行 adb"
                                        link.connected -> "检测完成：${link.describe()}"
                                        else -> "检测完成：未检测到手机"
                                    },
                                )
                            }
                        },
                        enabled = !running && !manualChecking,
                    )
                    QuietTextAction(if (help) "收起帮助" else "帮助", onClick = { help = !help })
                    QuietTextAction(if (advanced) "收起设置" else "设置", onClick = { advanced = !advanced })
                }
                Text(
                    "测试通路只验证唤醒与应用启动，不进入目标页面。",
                    style = ui.typography.caption,
                    color = Theme.Muted,
                )
            }

            // 高级设置（默认折叠）：连接方式 / 无线地址 / PIN
            if (advanced) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("连接方式", style = ui.typography.secondary, color = Theme.Muted)
                        listOf(
                            FeishuCheckin.MODE_AUTO to "自动（无线优先）",
                            FeishuCheckin.MODE_WIRELESS to "仅无线",
                            FeishuCheckin.MODE_USB to "仅 USB",
                        ).forEach { (value, label) ->
                            // 底色走主题交互面：未选=可见静默底，选中=抬升底+强调字；去默认描边与近透明底。
                            // 切换即永久保存（默认 auto，2026-09-29 用户要求）：不必再点「保存配置」
                            FilterChip(
                                selected = mode == value,
                                onClick = {
                                    mode = value
                                    store.saveFeishuConfig(mode, ip, port.toIntOrNull() ?: 5555)
                                    store.showToast("连接方式已保存：$label")
                                },
                                label = { Text(label) },
                                border = null,
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Theme.Hover,
                                    labelColor = Theme.Muted,
                                    selectedContainerColor = Theme.Selected,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }
                    if (mode != FeishuCheckin.MODE_USB) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(ip, { ip = it }, Modifier.weight(2f), label = { Text("手机 IP") }, singleLine = true)
                            OutlinedTextField(port, { port = it }, Modifier.weight(1f), label = { Text("端口") }, singleLine = true)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PinField(pin) { pin = it }
                        QuietTextAction("保存配置", onClick = {
                            store.saveFeishuConfig(mode, ip, port.toIntOrNull() ?: 5555)
                            store.saveFeishuPin(pin)
                            store.showToast("配置已保存")
                            store.refreshFeishuLink()
                        })
                    }
                }
            }

            // 执行结果状态行
            run?.let { r ->
                if (!r.running && r.exitCode != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (r.exitCode == 0) Theme.OkGreen else Theme.BadRed))
                        Text(r.summary ?: "", style = ui.typography.secondary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // 进度行（运行中逐行刷新，结束后保留尾部，支持复制）
            val lines = run?.lines.orEmpty()
            if (lines.isNotEmpty()) {
                ToolOutputBox(
                    lines = lines.takeLast(8),
                    store = store,
                    color = if (running || run?.exitCode == 0) Theme.Muted else Theme.BadRed,
                    title = "执行日志",
                )
            }

            // 打开输出目录（结果截图只落盘不内嵌展示——大图占屏，2026-09-29 用户要求去掉）
            run?.screenshotPath?.let { path ->
                File(path).parent?.let { dir ->
                    QuietTextAction("打开输出目录（含结果截图）", onClick = { openDirectory(store, dir) })
                }
            }

            if (help) HelpSection()
        }
    }
}

/** 黑曜深色下 TextButton 自带状态层在近黑底上几乎不可见；文字操作统一走主题悬停/按压面给显式反馈。 */
@Composable
internal fun QuietTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    Text(
        text,
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .background(
                when {
                    !enabled -> Color.Transparent
                    pressed -> Theme.Pressed
                    hovered -> Theme.Selected
                    else -> Theme.Hover // 静止态也给可见底色：全透明读不出"这是按钮"
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge,
        color = if (enabled) MaterialTheme.colorScheme.primary else Theme.Muted,
    )
}

/** PIN 输入（密码变换 + 数字键盘） */
@Composable
private fun PinField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange,
        Modifier.width(180.dp),
        label = { Text("手机锁屏 PIN") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
    )
}

/** 帮助说明：连接准备与常见问题（launcher_tool/README playbook 的用户向精简版，措辞中性） */
@Composable
private fun HelpSection() {
    val ui = atlasUiTokens()
    val items = listOf(
        "执行前把手机连到电脑：无线（推荐，手机与电脑同一网络）或任意能传数据的线；上方状态行变绿即可执行。",
        "首次使用在「设置」里保存手机锁屏 PIN；执行会自动亮屏、解锁、进入目标页面并截图。",
        "手机重启后无线连不上：无线调试端口会变，到「开发者选项 → 无线调试」查看新的「IP 地址和端口」，在「设置」里更新。",
        "IP 会漂移：连不上时先看手机 WLAN 详情里的当前 IP，更新「设置」里的手机 IP。",
        "线接触不良、设备频繁掉线：重新插稳几秒，等状态行变绿；自动模式优先走无线、USB 兜底。",
        "中断或超时：多为页面加载慢或会话过期，流程会自动重试、必要时重启应用重来；仍失败就再执行一次。",
        "全程由本机 adb 完成，结果截图可在下方预览，或用「打开输出目录」查看历史。",
    )
    Surface(shape = RoundedCornerShape(8.dp), color = Theme.CodeBlock, tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("使用说明", style = ui.typography.secondary, fontWeight = FontWeight.SemiBold)
            items.forEach { item ->
                Text("· $item", style = ui.typography.caption, color = Theme.Muted, lineHeight = 18.sp)
            }
        }
    }
}

private fun chooseLogFile(): File? {
    val chooser = JFileChooser(File(System.getProperty("user.home")))
    chooser.fileSelectionMode = JFileChooser.FILES_AND_DIRECTORIES
    chooser.dialogTitle = "选择日志压缩包或目录"
    chooser.isAcceptAllFileFilterUsed = false
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

private fun openDirectory(store: AppStore, path: String) {
    runCatching {
        java.awt.Desktop.getDesktop().open(File(path))
        Log.i("工具页：打开输出目录 $path")
    }.onFailure { e ->
        Log.e("工具页：打开输出目录失败 $path", e)
        store.showToast("无法打开目录：${path}")
    }
}

private fun shortenHome(path: String): String =
    path.replaceFirst(Regex("^" + Regex.escape(System.getProperty("user.home"))), "~")

/**
 * 设备工具箱卡片：launcher_tool 一次性工具 + logcat 流式捕获的原生集成。
 * 单并发执行（与原 ScriptRunner 约束一致）；APK 路径/截图目录/AVD 名在设置区配置。
 */
@Composable
private fun DeviceToolboxCard(store: AppStore) {
    val ui = atlasUiTokens()
    val run = store.toolRun.value
    val running = run.running
    val logcatOn = store.logcatRunning.value

    var advanced by remember { mutableStateOf(false) }
    var apkPath by remember { mutableStateOf(store.settings.pushApkPath) }
    var systemuiApk by remember { mutableStateOf(store.settings.systemuiApkPath) }
    var settingApk by remember { mutableStateOf(store.settings.settingApkPath) }
    var shotDir by remember { mutableStateOf(store.settings.screenshotSaveDir) }
    var avd by remember { mutableStateOf(store.settings.emulatorAvd) }
    var logcatFilter by remember { mutableStateOf("") }
    var deviceMenu by remember { mutableStateOf(false) }
    var pendingUsbRepair by remember { mutableStateOf(false) }
    var usbRepairControllers by remember { mutableStateOf(emptyList<String>()) }
    var selectedUsbRepairController by remember { mutableStateOf<String?>(null) }
    var usbControllerMenu by remember { mutableStateOf(false) }
    var awaitingAdbRestartCheck by remember { mutableStateOf(false) }
    var adbRestartCheckStarted by remember { mutableStateOf(false) }
    var usbResetPrompt by remember { mutableStateOf(false) }

    // 进卡片即刷新在线设备列表并按默认规则选中（优先非无线）；下拉打开时再刷一次
    LaunchedEffect(Unit) { store.refreshToolboxDevices() }

    LaunchedEffect(run.toolId, run.running, run.exitCode, run.lines) {
        if (awaitingAdbRestartCheck && run.toolId == DeviceTools.Tool.REPAIR_LOCAL_ADB_USB.id) {
            if (run.running) adbRestartCheckStarted = true
            if (adbRestartCheckStarted && !run.running && run.exitCode != null) {
                awaitingAdbRestartCheck = false
                adbRestartCheckStarted = false
                if (run.lines.any { it.startsWith("尚未发现在线 ADB 设备") }) {
                    usbRepairControllers = DeviceTools.xhciControllerAddresses()
                    selectedUsbRepairController = usbRepairControllers.singleOrNull()
                    usbResetPrompt = true
                    pendingUsbRepair = true
                }
            }
        }
    }

    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 目标设备行（复用统一 DeviceSelectorRow）
            DeviceSelectorRow(store = store, enabled = !running) {
                Spacer(Modifier.weight(1f))
                QuietTextAction(if (advanced) "收起工具设置" else "工具设置", onClick = { advanced = !advanced })
            }

            // 工具按钮按组分块
            DeviceTools.Tool.entries.groupBy { it.group }.forEach { (group, tools) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(group, style = ui.typography.secondary, color = Theme.Muted, modifier = Modifier.width(44.dp))
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        tools.forEach { tool ->
                            OutlinedButton(
                                onClick = {
                                    if (tool == DeviceTools.Tool.REPAIR_LOCAL_ADB_USB) {
                                        if (!DeviceTools.isLinuxHost()) {
                                            store.showToast("本机 USB 控制器修复仅支持 Linux")
                                        } else {
                                            usbRepairControllers = DeviceTools.xhciControllerAddresses()
                                            selectedUsbRepairController = usbRepairControllers.singleOrNull()
                                            usbResetPrompt = false
                                            pendingUsbRepair = true
                                        }
                                    } else {
                                        store.runTool(tool)
                                    }
                                },
                                enabled = !running && (tool != DeviceTools.Tool.REPAIR_LOCAL_ADB_USB || !logcatOn),
                            ) {
                                Text(tool.label)
                            }
                        }
                    }
                }
            }

            // logcat 流式捕获行
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (logcatOn) store.stopLogcat() else store.startLogcat(logcatFilter) },
                    enabled = !running,
                    colors = if (logcatOn) ButtonDefaults.buttonColors(containerColor = Theme.BadRed) else ButtonDefaults.buttonColors(),
                ) { Text(if (logcatOn) "停止日志" else "日志捕获") }
                OutlinedTextField(
                    logcatFilter, { logcatFilter = it },
                    Modifier.weight(1f),
                    label = { Text("日志过滤（可选，子串匹配）") },
                    singleLine = true,
                    enabled = !logcatOn,
                )
            }

            // 高级设置
            if (advanced) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(apkPath, { apkPath = it }, Modifier.weight(1f), label = { Text("Launcher APK 路径") }, singleLine = true)
                        TextButton(onClick = { choosePath(directory = false, "选择 APK 文件")?.let { apkPath = it } }) { Text("浏览") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(systemuiApk, { systemuiApk = it }, Modifier.weight(1f), label = { Text("SystemUI APK 路径") }, singleLine = true)
                        TextButton(onClick = { choosePath(directory = false, "选择 SystemUI APK")?.let { systemuiApk = it } }) { Text("浏览") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(settingApk, { settingApk = it }, Modifier.weight(1f), label = { Text("Setting APK 路径") }, singleLine = true)
                        TextButton(onClick = { choosePath(directory = false, "选择 Setting APK")?.let { settingApk = it } }) { Text("浏览") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(shotDir, { shotDir = it }, Modifier.weight(1f), label = { Text("截图保存目录") }, singleLine = true)
                        TextButton(onClick = { choosePath(directory = true, "选择截图目录")?.let { shotDir = it } }) { Text("浏览") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(avd, { avd = it }, Modifier.width(180.dp), label = { Text("AVD 名称") }, singleLine = true)
                        TextButton(onClick = {
                            store.settings = store.settings.copy(
                                pushApkPath = apkPath.trim(),
                                systemuiApkPath = systemuiApk.trim(),
                                settingApkPath = settingApk.trim(),
                                screenshotSaveDir = shotDir.trim(),
                                emulatorAvd = avd.trim().ifBlank { DeviceTools.DEFAULT_AVD },
                            )
                            store.saveSettings()
                            store.showToast("配置已保存")
                        }) { Text("保存配置") }
                    }
                }
            }

            // 运行状态
            if (running) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                    val label = DeviceTools.Tool.entries.firstOrNull { it.id == run.toolId }?.label ?: run.toolId
                    Text("${label ?: "工具"} 执行中…", style = ui.typography.secondary, color = Theme.Accent)
                }
            }

            // 工具输出尾部
            if (run.lines.isNotEmpty()) {
                MonoOutputBlock(run.lines.takeLast(8), color = if (run.exitCode == null || run.exitCode == 0) Theme.Muted else Theme.BadRed)
            }

            // logcat 输出尾部（保留最近 12 行，全量在内存缓冲 500 行）
            if (store.logcatLines.isNotEmpty()) {
                MonoOutputBlock(store.logcatLines.takeLast(12), color = Theme.Muted)
            }
        }
    }

    if (pendingUsbRepair) {
        AlertDialog(
            onDismissRequest = {
                pendingUsbRepair = false
                usbResetPrompt = false
            },
            title = { Text("修复本机 ADB/USB") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        if (usbResetPrompt) {
                            "ADB 服务重启后仍未发现在线设备。可以选择控制器并授权重置；该控制器上的 USB 设备（包括键盘、鼠标和手机）会短暂断开。"
                        } else {
                            "先重启本机 ADB 服务（会短暂中断所有 ADB 连接）并检查设备。如果仍未恢复，我会再提示你是否重置 USB 控制器。"
                        },
                    )
                    if (usbResetPrompt && usbRepairControllers.size > 1) {
                        Box {
                            OutlinedButton(onClick = { usbControllerMenu = true }) {
                                Text(selectedUsbRepairController ?: "选择 USB 控制器")
                            }
                            DropdownMenu(
                                expanded = usbControllerMenu,
                                onDismissRequest = { usbControllerMenu = false },
                            ) {
                                usbRepairControllers.forEach { controller ->
                                    DropdownMenuItem(
                                        text = { Text(controller) },
                                        onClick = {
                                            selectedUsbRepairController = controller
                                            usbControllerMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    } else if (usbResetPrompt && usbRepairControllers.size == 1) {
                        Text("控制器：${selectedUsbRepairController.orEmpty()}", color = Theme.Muted)
                    } else if (usbResetPrompt) {
                        Text("未发现由 xhci_hcd 管理的控制器，无法执行 USB 重置；请检查线材、接口或硬件。", color = Theme.Muted)
                    }
                    if (usbResetPrompt && usbRepairControllers.isNotEmpty()) {
                        Text("重置控制器时系统会请求管理员授权。", color = Theme.Muted)
                    }
                }
            },
            confirmButton = {
                if (usbResetPrompt) {
                    Button(
                        onClick = {
                            selectedUsbRepairController?.let { controller ->
                                store.runTool(DeviceTools.Tool.REPAIR_LOCAL_ADB_USB, controller, resetUsbController = true)
                                pendingUsbRepair = false
                                usbResetPrompt = false
                            }
                        },
                        enabled = selectedUsbRepairController != null && !running && !logcatOn,
                    ) { Text("授权并重置 USB") }
                } else {
                    Button(
                        onClick = {
                            awaitingAdbRestartCheck = true
                            adbRestartCheckStarted = false
                            store.runTool(DeviceTools.Tool.REPAIR_LOCAL_ADB_USB, resetUsbController = false)
                            pendingUsbRepair = false
                        },
                        enabled = !running && !logcatOn,
                    ) { Text("重启 ADB 并检查") }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingUsbRepair = false
                    usbResetPrompt = false
                }) { Text("取消") }
            },
        )
    }
}

/** 萌宠调试：单事件、正式 IPC、环境命令与 100 行场景在同一设备上下文中执行。 */
@Composable
private fun PetDebugCard(store: AppStore, modifier: Modifier = Modifier) {
    val ui = atlasUiTokens()
    val run = store.petDebugRun.value
    val running = run.running
    val logcatOn = store.logcatRunning.value
    var deviceMenu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selectedStage by remember { mutableStateOf("全部") }
    var expandedCase by remember { mutableStateOf<Int?>(null) }
    var technicalCase by remember { mutableStateOf<Int?>(null) }
    var pendingAction by remember { mutableStateOf<PetDebugTools.QuickAction?>(null) }
    var pendingScenario by remember { mutableStateOf<PetDebugTools.Scenario?>(null) }
    var pendingWeatherCase by remember { mutableStateOf<PetDebugTools.WeatherCase?>(null) }
    var weatherTemplatePath by remember {
        mutableStateOf(File(System.getProperty("user.home"), "Downloads/tianQ_pull/weather_new1.json").absolutePath)
    }
    var commandPreview by remember { mutableStateOf<Pair<PetDebugTools.QuickAction, List<String>>?>(null) }

    LaunchedEffect(Unit) { store.refreshToolboxDevices() }

    val scenarios by produceState<List<PetDebugTools.Scenario>?>(initialValue = null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PetDebugTools.scenarios }
    }
    val loadedScenarios = scenarios.orEmpty()
    val stages = remember(scenarios) { listOf("全部") + loadedScenarios.map { it.stage }.distinct() }
    // 过滤结果记忆化：搜索输入时不重复全表过滤
    val filtered = remember(scenarios, selectedStage, query) {
        loadedScenarios.filter { scenario ->
            (selectedStage == "全部" || scenario.stage == selectedStage) &&
                (query.isBlank() || query.trim().let { q ->
                    q in scenario.titleZh || q in scenario.name || q in scenario.expected ||
                        q in scenario.sequence || q in (scenario.limitation ?: "") || q == scenario.number.toString()
                })
        }
    }

    fun requestAction(action: PetDebugTools.QuickAction) {
        if (action.confirmation != null) pendingAction = action else store.runPetQuickAction(action)
    }

    AtlasPanel(modifier.fillMaxWidth()) {
        // 单一 LazyColumn 承载整页，让顶部操作区和底部日志都可滚动，同时虚拟化场景卡。
        LazyColumn(
            Modifier.fillMaxSize().padding(ui.spacing.card),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DeviceSelectorRow(store = store, enabled = !running) {
                        OutlinedButton(
                            onClick = { if (logcatOn) store.stopLogcat() else store.startPetLogcat() },
                            enabled = !running,
                        ) { Text(if (logcatOn) "停止日志" else "萌宠日志") }
                        Spacer(Modifier.weight(1f))
                        StatusChip("要求 DEBUG_INJECTION_ENABLED=true", Theme.Accent)
                    }
                }
            }

            item { KanziAssetsControls(store, enabled = !running) }
            item { PetSectionTitle("环境与构建", "安装、重启与日志操作会作用于上方选中的设备") }
            item { PetActionGroups(
                actions = PetDebugTools.quickActions.filter { it.group in setOf("环境", "构建安装") },
                enabled = !running,
                onAction = ::requestAction,
                onShowCommand = { action ->
                    commandPreview = action to store.petQuickActionTechnicalCommands(action)
                },
            ) }

            item { PetSectionTitle("单事件控制台", "点击即发；生日和节日使用 PetIpcTest 正式 IPC") }
            item { PetActionGroups(
                actions = PetDebugTools.quickActions.filterNot { it.group in setOf("环境", "构建安装", "天气服务") },
                enabled = !running,
                onAction = ::requestAction,
                onShowCommand = { action ->
                    commandPreview = action to store.petQuickActionTechnicalCommands(action)
                },
            ) }

            item { PetSectionTitle("天气服务联调", "走天气 App 后门 JSON → 天气 SDK → Launcher；与上方状态机直注分开") }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = weatherTemplatePath,
                            onValueChange = { weatherTemplatePath = it },
                            modifier = Modifier.weight(1f),
                            label = { Text("天气 JSON 模板") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = {
                            choosePath(directory = false, title = "选择天气 JSON 模板")?.let { weatherTemplatePath = it }
                        }, enabled = !running) { Text("选择文件") }
                    }
                    Text(
                        "运行前可开启「萌宠日志」观察结果。只改 data.live.weather_code / weather_CN；雨码 3–12、19、21–25、301，雪码 13–17、26–28、302，其余不触发。",
                        fontSize = 11.sp, lineHeight = 15.sp, color = Theme.Muted,
                    )
                    Text(
                        "执行方法：停止天气 App → adb push → run-as 写入私有 JSON → 校验 → -S 启动后门 Activity → 清理临时文件。",
                        fontSize = 11.sp, lineHeight = 15.sp, color = Theme.Muted,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PetDebugTools.weatherServiceCases.forEach { weatherCase ->
                            OutlinedButton(
                                onClick = { pendingWeatherCase = weatherCase },
                                enabled = !running,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text(weatherCase.label, fontSize = 11.sp) }
                        }
                    }
                    PetActionGroups(
                        actions = PetDebugTools.quickActions.filter { it.group == "天气服务" },
                        enabled = !running,
                        onAction = ::requestAction,
                        onShowCommand = { action -> commandPreview = action to store.petQuickActionTechnicalCommands(action) },
                    )
                }
            }

            if (run.target != null) item {
                Surface(shape = RoundedCornerShape(10.dp), color = Theme.CodeBlock) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                            Text(run.target, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (run.exitCode != null && run.exitCode != 0) Theme.BadRed else Theme.Accent)
                            Spacer(Modifier.weight(1f))
                            Text("${run.step}/${run.totalSteps}", fontSize = 11.sp, color = Theme.Muted)
                        }
                        if (run.lines.isNotEmpty()) {
                            run.lines.takeLast(10).forEach { line ->
                                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp, color = Theme.Muted, maxLines = 3)
                            }
                        }
                    }
                }
            }

            item { PetSectionTitle("场景库", "显示用户可读名称与验证目标；运行前会说明重启和事件步骤") }
            item { OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("搜索中文名称、编号、事件、英文原名或预期") },
                singleLine = true,
            ) }
            item { Text(if (scenarios == null) "正在加载场景…" else "${filtered.size} / 100 条场景", fontSize = 11.sp, color = Theme.Muted) }
            item { FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                stages.forEach { stage ->
                    FilterChip(
                        selected = selectedStage == stage,
                        onClick = { selectedStage = stage },
                        label = { Text(stage, fontSize = 11.sp) },
                    )
                }
            } }
            itemsIndexed(filtered, key = { _, scenario -> scenario.number }) { _, scenario ->
                    val expanded = expandedCase == scenario.number
                    Surface(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable {
                            expandedCase = if (expanded) null else scenario.number
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (expanded) Theme.Selected.copy(alpha = 0.55f) else Theme.CodeBlock.copy(alpha = 0.72f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)),
                    ) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Text("#${scenario.number}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Theme.Accent, fontWeight = FontWeight.Bold)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(scenario.titleZh, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = if (expanded) 2 else 1, overflow = TextOverflow.Ellipsis)
                                    Text(scenario.name, fontSize = 10.sp, color = Theme.Muted, maxLines = if (expanded) 2 else 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(scenario.stage, fontSize = 10.sp, color = Theme.Muted)
                            }
                            if (expanded) {
                                Text("这个场景验证", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Theme.MdH2)
                                Text(scenario.expected, fontSize = 12.sp, lineHeight = 17.sp, color = Theme.Muted)
                                Text("执行步骤", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Theme.MdH2)
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    PetDebugTools.scenarioDescriptions(scenario).forEachIndexed { index, description ->
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                                            Text("${index + 1}.", fontSize = 11.sp, color = Theme.Accent)
                                            Text(description, Modifier.weight(1f), fontSize = 11.sp, lineHeight = 15.sp, color = Theme.Muted)
                                        }
                                    }
                                }
                                scenario.limitation?.let {
                                    Surface(shape = RoundedCornerShape(6.dp), color = Theme.WarnOrange.copy(alpha = 0.12f)) {
                                        Text("设备复现说明：$it", Modifier.fillMaxWidth().padding(8.dp), fontSize = 11.sp, color = Theme.WarnOrange)
                                    }
                                }
                                TextButton(onClick = { technicalCase = if (technicalCase == scenario.number) null else scenario.number }) {
                                    Text(if (technicalCase == scenario.number) "收起技术细节" else "查看底层命令", fontSize = 11.sp)
                                }
                                if (technicalCase == scenario.number) {
                                    Surface(shape = RoundedCornerShape(7.dp), color = Theme.CodeBlock) {
                                        Column(Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("场景脚本", fontSize = 10.sp, color = Theme.Muted)
                                            Text(scenario.sequence, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 14.sp, color = Theme.MdInlineCode)
                                            Text("当前目标设备的实际 adb argv", fontSize = 10.sp, color = Theme.Muted)
                                            store.petScenarioTechnicalCommands(scenario).forEach { command ->
                                                Text(command, fontFamily = FontFamily.Monospace, fontSize = 9.sp, lineHeight = 13.sp, color = Theme.Muted)
                                            }
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    Button(onClick = { pendingScenario = scenario }, enabled = !running) { Text("运行此 case") }
                                }
                            }
                        }
                    }
                }

            if (store.logcatLines.isNotEmpty()) item {
                PetSectionTitle("实时日志", "保留最近 500 行，界面展示尾部 20 行")
                MonoOutputBlock(store.logcatLines.takeLast(20), color = Theme.Muted)
            }
        }
    }

    val confirmAction = pendingAction
    val confirmScenario = pendingScenario
    val confirmWeatherCase = pendingWeatherCase
    if (confirmAction != null || confirmScenario != null || confirmWeatherCase != null) {
        AlertDialog(
            onDismissRequest = { pendingAction = null; pendingScenario = null; pendingWeatherCase = null },
            title = {
                Text(when {
                    confirmScenario != null -> "运行：${confirmScenario.titleZh}"
                    confirmWeatherCase != null -> "天气服务联调：${confirmWeatherCase.label}"
                    else -> "确认执行"
                })
            },
            text = {
                Text(
                    confirmScenario?.let {
                        "将对 ${store.toolboxSerial ?: "当前设备"} 执行此场景：先重启 Launcher 清理进程状态，再依次发送事件。预期结果：${it.expected}" +
                            (it.limitation?.let { note -> "\n\n设备限制：$note" } ?: "")
                    } ?: confirmWeatherCase?.let {
                        "将使用 ${store.toolboxSerial ?: "当前设备"} 注入模板文件中的 live.weather_code=${it.weatherCode}（${it.weatherName}）。预期：${it.expected}\n\n此流程会停止天气 App、覆盖其私有测试 JSON 并启动后门 Activity；不会清除 App 数据。"
                    } ?: confirmAction?.confirmation.orEmpty(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmScenario?.let(store::runPetScenario)
                    confirmWeatherCase?.let { store.runPetWeatherServiceCase(it, weatherTemplatePath) }
                    confirmAction?.let(store::runPetQuickAction)
                    pendingAction = null
                    pendingScenario = null
                    pendingWeatherCase = null
                }) { Text("执行") }
            },
            dismissButton = { TextButton(onClick = { pendingAction = null; pendingScenario = null; pendingWeatherCase = null }) { Text("取消") } },
        )
    }

    commandPreview?.let { (action, commands) ->
        val canCopy = commands.isNotEmpty() && commands.none {
            it == "未找到 adb" || it == "尚未选择目标设备"
        }
        AlertDialog(
            onDismissRequest = { commandPreview = null },
            title = { Text("命令：${action.label}") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("目标设备：${store.toolboxSerial ?: "未选择"}", fontSize = 11.sp, color = Theme.Muted)
                    if (commands.isEmpty()) {
                        Text("此操作没有可显示的命令。", fontSize = 12.sp, color = Theme.Muted)
                    } else {
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                commands.forEachIndexed { index, command ->
                                    Surface(shape = RoundedCornerShape(7.dp), color = Theme.CodeBlock) {
                                        Column(Modifier.fillMaxWidth().padding(9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            if (commands.size > 1) {
                                                Text("命令 ${index + 1}", fontSize = 10.sp, color = Theme.Muted)
                                            }
                                            Text(command, fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 15.sp, color = Theme.MdInlineCode)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canCopy,
                    onClick = {
                        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(
                            java.awt.datatransfer.StringSelection(commands.joinToString("\n")),
                            null,
                        )
                        store.showToast("命令已复制")
                        commandPreview = null
                    },
                ) { Text("复制命令") }
            },
            dismissButton = {
                TextButton(onClick = { commandPreview = null }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun KanziAssetsControls(store: AppStore, enabled: Boolean) {
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    val dragHover = remember { mutableStateOf(false) }
    var confirmRestore by remember { mutableStateOf(false) }
    val run = store.aaosRunner.state.value
    val available = enabled && !run.running
    val currentAvailable by rememberUpdatedState(available)
    val onSelectFiles: (List<File>) -> Boolean = { inputs ->
        val selected = KanziAssets.selectFiles(inputs)
        when {
            selected.isEmpty() -> { store.showToast("请拖入 .kzb、.xml、.cfg 文件或包含资源的目录"); false }
            selected.map { it.name }.distinct().size != selected.size -> { store.showToast("资源文件存在同名项，请重新选择"); false }
            else -> { files = selected; true }
        }
    }
    val selectLatest by rememberUpdatedState(onSelectFiles)
    val dropReceiver = remember(store) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragHover.value = true }
            override fun onExited(event: DragAndDropEvent) { dragHover.value = false }
            override fun onEnded(event: DragAndDropEvent) { dragHover.value = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragHover.value = false
                if (!currentAvailable) return false
                val paths = (event.dragData() as? androidx.compose.ui.draganddrop.DragData.FilesList)?.readFiles().orEmpty()
                return selectLatest(paths.map { File(Tools.normalizeDroppedPath(it)) })
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PetSectionTitle("Kanzi 资源替换（测试）", "拖入资源文件或目录；缺失资源从所选设备已安装的 Launcher 补齐")
        Column(
            Modifier.fillMaxWidth()
                .dragAndDropTarget(shouldStartDragAndDrop = { currentAvailable }, target = dropReceiver)
                .clip(RoundedCornerShape(8.dp))
                .background(if (dragHover.value) Theme.Selected else Theme.InputBg)
                .border(1.dp, if (dragHover.value) Theme.Focus else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                .clickable(enabled = available) {
                    val chooser = JFileChooser(File(System.getProperty("user.home"))).apply {
                        dialogTitle = "选择 Kanzi 资源文件或目录"
                        fileSelectionMode = JFileChooser.FILES_AND_DIRECTORIES
                        isMultiSelectionEnabled = true
                    }
                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                        onSelectFiles(chooser.selectedFiles.toList())
                    }
                }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(if (files.isEmpty()) "拖入 .kzb 文件或资源目录，也可点击选择" else "已选择 ${files.size} 个文件，拖入或点击可重新选择", style = MaterialTheme.typography.bodySmall)
            if (files.isNotEmpty()) Text(files.joinToString("、") { it.name }, style = MaterialTheme.typography.bodySmall, color = Theme.Muted)
            Text("支持 .kzb、.xml、.cfg；仅推送选择的文件及所选目录内的资源。", style = MaterialTheme.typography.bodySmall, color = Theme.Muted)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { store.runAaosCommand(KanziAssets.push(files)) }, enabled = available && files.isNotEmpty()) { Text("替换并重启 Launcher") }
            OutlinedButton(onClick = { confirmRestore = true }, enabled = available) { Text("恢复环境") }
        }
        Text("将先检查并补齐资源，再替换所选文件并重启 Launcher；恢复环境会清空 Launcher 缓存。", style = MaterialTheme.typography.bodySmall, color = Theme.Muted)
        if (run.lines.isNotEmpty() || run.running) {
            ToolOutputBox(lines = run.lines, store = store, title = if (run.running) "执行中" else "执行结果（退出码 ${run.exitCode}）")
        }
    }
    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("清空 Launcher 缓存？") },
            text = { Text("将停止 Launcher 并删除所选设备 ${KanziAssets.CACHE} 目录内的全部文件和子目录，完成后重新启动 Launcher。") },
            confirmButton = { TextButton(onClick = { confirmRestore = false; store.runAaosCommand(KanziAssets.restore) }) { Text("恢复环境") } },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun PetSectionTitle(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Theme.MdH2)
        Text(subtitle, fontSize = 11.sp, color = Theme.Muted)
    }
}

@Composable
private fun PetActionGroups(
    actions: List<PetDebugTools.QuickAction>,
    enabled: Boolean,
    onAction: (PetDebugTools.QuickAction) -> Unit,
    onShowCommand: (PetDebugTools.QuickAction) -> Unit,
) {
    actions.groupBy { it.group }.forEach { (group, groupActions) ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(group, Modifier.width(62.dp).padding(top = 9.dp), fontSize = 11.sp, color = Theme.Muted)
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                groupActions.forEach { action ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { onAction(action) },
                            enabled = enabled,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) { Text(action.label, fontSize = 11.sp) }
                        TextButton(
                            onClick = { onShowCommand(action) },
                            contentPadding = PaddingValues(horizontal = 5.dp, vertical = 4.dp),
                        ) { Text("命令", fontSize = 10.sp, color = Theme.Accent) }
                    }
                }
            }
        }
    }
}

/** 等宽输出块（工具输出 / logcat 共用，支持选中与一键复制） */
@Composable
private fun MonoOutputBlock(lines: List<String>, color: Color) {
    val ui = atlasUiTokens()
    var copied by remember(lines) { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Theme.CodeBlock,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Theme.Elevated.copy(alpha = 0.45f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("输出 (${lines.size} 行)", style = ui.typography.caption, color = Theme.Muted)
                Spacer(Modifier.weight(1f))
                QuietTextAction(if (copied) "已复制" else "复制输出", onClick = {
                    atlas.platform.Platform.setClipboardText(lines.joinToString("\n"))
                    copied = true
                })
            }
            VDivider()
            SelectionContainer {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    lines.forEach { line ->
                        Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** WMS 查看器卡片：窗口容器树查看与双栏对比（wms_viewer_module 原生移植） */
@Composable
private fun WmsViewerCard(store: AppStore) {
    val ui = atlasUiTokens()
    val loading = store.wmsLoading.value

    var cmdMenu by remember { mutableStateOf(false) }
    var cmd by remember { mutableStateOf(WmsParser.DEFAULT_COMMANDS.first()) }
    var dual by remember { mutableStateOf(false) }
    val collapsed = remember { mutableStateSetOf<Int>() }

    AtlasPanel(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 工具栏：命令下拉 + 载入/对比 + 展开级别
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box {
                    OutlinedButton(onClick = { cmdMenu = true }, enabled = !loading) {
                        Text(cmd, maxLines = 1, fontSize = 11.sp, modifier = Modifier.widthIn(max = 300.dp))
                    }
                    DropdownMenu(expanded = cmdMenu, onDismissRequest = { cmdMenu = false }) {
                        WmsParser.DEFAULT_COMMANDS.forEach { c ->
                            DropdownMenuItem(text = { Text(c, fontSize = 12.sp) }, onClick = { cmd = c; cmdMenu = false })
                        }
                    }
                }
                OutlinedButton(onClick = { store.loadWmsDump(cmd, 0); collapsed.clear() }, enabled = !loading) {
                    if (dual) Text("载入左") else Text("载入")
                }
                if (dual) {
                    OutlinedButton(onClick = { store.loadWmsDump(cmd, 1) }, enabled = !loading) { Text("载入右") }
                    OutlinedButton(onClick = {
                        val hasDiff = store.compareWmsTrees()
                        when (hasDiff) {
                            null -> store.showToast("请先载入左右两栏")
                            false -> store.showToast("无差异")
                            true -> store.showToast("对比完成，差异已高亮")
                        }
                    }, enabled = !loading) { Text("对比") }
                }
                TextButton(onClick = { dual = !dual }) { Text(if (dual) "单栏" else "双栏") }
                listOf("展开" to -1, "收起" to 1, "L2" to 2, "L3" to 3).forEach { (label, level) ->
                    TextButton(onClick = {
                        collapsed.clear()
                        if (level >= 0) {
                            (store.wmsLeftRoot?.let { WmsParser.flatten(it) }.orEmpty() +
                                store.wmsRightRoot?.let { WmsParser.flatten(it) }.orEmpty())
                                .filter { it.depth >= level }
                                .forEach { collapsed.add(System.identityHashCode(it)) }
                        }
                    }) { Text(label) }
                }
            }

            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                    Text("正在执行 dumpsys…", style = ui.typography.secondary, color = Theme.Accent)
                }
            }
            store.wmsError.value?.let { err ->
                Text(err, style = ui.typography.secondary, color = Theme.BadRed)
            }

            // 树区
            val left = store.wmsLeftRoot
            val right = store.wmsRightRoot
            if (left != null) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    WmsTreePane(
                        title = "窗口树",
                        root = left,
                        diffByNode = store.wmsLeftDiff,
                        collapsed = collapsed,
                        onRowClick = { store.wmsDetail = it.rawText },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    if (dual) {
                        if (right != null) {
                            WmsTreePane(
                                title = "对比（右）",
                                root = right,
                                diffByNode = store.wmsRightDiff,
                                collapsed = collapsed,
                                onRowClick = { store.wmsDetail = it.rawText },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        } else {
                            Surface(
                                Modifier.weight(1f).fillMaxHeight(),
                                shape = RoundedCornerShape(8.dp),
                                color = Theme.CodeBlock,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)),
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("点击「载入右」拉取对比窗口树", style = ui.typography.secondary, color = Theme.Muted)
                                }
                            }
                        }
                    }
                }
            } else if (!loading) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("点「载入」从当前设备拉取窗口树；载入过的输出也可对比。", style = ui.typography.secondary, color = Theme.Muted)
                }
            }

            store.wmsDetail?.let { d ->
                ToolOutputBox(
                    lines = d.lines(),
                    store = store,
                    title = "节点详情",
                )
            }
        }
    }
}

/** 单栏树：展平渲染 + 折叠集 + diff 底色（节点身份用 identityHashCode） */
@Composable
private fun WmsTreePane(
    title: String,
    root: WmsParser.Node,
    diffByNode: Map<Int, WmsParser.Diff>,
    collapsed: androidx.compose.runtime.snapshots.SnapshotStateSet<Int>,
    onRowClick: (WmsParser.Node) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ui = atlasUiTokens()
    // 可见性随 collapsed 变化即时重算（节点量百级，无需 remember）
    val rows = buildList {
        fun walk(parent: WmsParser.Node, parentVisible: Boolean) {
            for (c in parent.children) {
                val key = System.identityHashCode(c)
                val visible = parentVisible && key !in collapsed
                if (visible) add(c)
                walk(c, visible)
            }
        }
        walk(root, true)
    }
    Column(modifier) {
        Text(title, style = ui.typography.secondary, color = Theme.Muted)
        Surface(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            shape = RoundedCornerShape(8.dp), color = Theme.CodeBlock, tonalElevation = 1.dp,
        ) {
            LazyColumn(Modifier.fillMaxWidth()) {
                itemsIndexed(rows, key = { _, n -> System.identityHashCode(n) }) { _, node ->
                    val key = System.identityHashCode(node)
                    val diff = diffByNode[key] ?: WmsParser.Diff.NONE
                    val bg = when (diff) {
                        WmsParser.Diff.ADD -> Theme.OkGreen.copy(alpha = 0.26f)
                        WmsParser.Diff.REMOVE -> Theme.BadRed.copy(alpha = 0.26f)
                        WmsParser.Diff.MODIFY -> Theme.WarnOrange.copy(alpha = 0.26f)
                        WmsParser.Diff.NONE -> Color.Transparent
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .clickable { onRowClick(node) }
                            .padding(start = (8 + node.depth * 14).dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (node.children.isNotEmpty()) {
                            Text(
                                if (key in collapsed) "▸" else "▾",
                                fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Theme.Muted,
                                modifier = Modifier.clickable {
                                    if (key in collapsed) collapsed.remove(key) else collapsed.add(key)
                                },
                            )
                        }
                        Text(
                            node.shortName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            color = when (node.category) {
                                WmsParser.Category.WINDOW -> Theme.Accent
                                WmsParser.Category.ACTIVITY -> Theme.OkGreen
                                WmsParser.Category.TASK -> Theme.WarnOrange
                                WmsParser.Category.DISPLAY -> Theme.Focus
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 提示词库：现代双栏编辑工作台——左侧可筛选提示词列表（含首行预览与快捷复制），右侧无硬边框标题+正文直编。 */
@Composable
private fun PromptsCard(store: AppStore, modifier: Modifier = Modifier) {
    val ui = atlasUiTokens()
    LaunchedEffect(Unit) { store.loadPrompts() }

    var selected by remember { mutableStateOf(-1) } // -1 = 新建草稿
    var draftMode by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var filterQuery by remember { mutableStateOf("") }
    var saveState by remember { mutableStateOf(PromptSaveState.DRAFT) }
    var saveGeneration by remember { mutableIntStateOf(0) }
    val titleFocus = remember { androidx.compose.ui.focus.FocusRequester() }

    // 首次加载时自动选中第一条，避免有数据时仍对着空白草稿页
    LaunchedEffect(store.prompts.size) {
        if (!draftMode && selected !in store.prompts.indices && store.prompts.isNotEmpty()) {
            val first = store.prompts.first()
            selected = 0
            name = first.title
            content = first.body
            saveState = PromptSaveState.SAVED
        }
    }

    fun persistSelectedPrompt() {
        saveGeneration++
        val current = store.prompts.getOrNull(selected)
        val candidate = Prompts.autoSaveCandidate(current, name, content)
        if (candidate == null) {
            saveState = if (selected in store.prompts.indices && name.isBlank()) PromptSaveState.NEEDS_NAME else PromptSaveState.SAVED
            return
        }
        store.updatePrompt(selected, candidate.title, candidate.body)
        saveState = PromptSaveState.SAVED
    }

    fun loadEntry(index: Int) {
        if (index == selected && !draftMode) return
        persistSelectedPrompt()
        draftMode = false
        selected = index
        store.prompts.getOrNull(index)?.let {
            name = it.title
            content = it.body
            saveState = PromptSaveState.SAVED
        }
    }

    fun startNewDraft() {
        persistSelectedPrompt()
        draftMode = true
        selected = -1
        name = ""
        content = ""
        saveState = PromptSaveState.DRAFT
        runCatching { titleFocus.requestFocus() }
    }

    fun saveCurrent() {
        if (name.isBlank()) {
            saveGeneration++
            saveState = PromptSaveState.NEEDS_NAME
            store.showToast("名称不能为空")
            runCatching { titleFocus.requestFocus() }
            return
        }
        if (selected in store.prompts.indices) {
            store.updatePrompt(selected, name, content)
            saveGeneration++
            saveState = PromptSaveState.SAVED
            store.showToast("已保存「${name.trim()}」")
        } else {
            store.addPrompt(name, content)
            draftMode = false
            selected = store.prompts.lastIndex
            saveGeneration++
            saveState = PromptSaveState.SAVED
            store.showToast("已新建「${name.trim()}」")
        }
    }

    fun deleteCurrent() {
        if (selected !in store.prompts.indices) {
            store.showToast("先在左侧选择一条提示词")
            return
        }
        saveGeneration++
        val title = store.prompts[selected].title
        val prevIndex = selected
        store.deletePrompt(selected)
        if (store.prompts.isEmpty()) {
            draftMode = true
            selected = -1
            name = ""
            content = ""
            saveState = PromptSaveState.DRAFT
        } else {
            val nextIndex = prevIndex.coerceAtMost(store.prompts.lastIndex)
            draftMode = false
            selected = nextIndex
            val next = store.prompts[nextIndex]
            name = next.title
            content = next.body
            saveState = PromptSaveState.SAVED
        }
        store.showToast("已删除「$title」")
    }

    fun copyText(titleText: String, bodyText: String) {
        if (titleText.isBlank() && bodyText.isBlank()) {
            store.showToast("没有可复制的内容")
            return
        }
        val payload = if (titleText.isBlank()) bodyText.trim() else titleText.trim() + "\n\n" + bodyText.trim()
        atlas.platform.Platform.setClipboardText(payload)
        store.showToast("已复制「${titleText.trim().ifBlank { "未命名提示词" }}」")
    }

    LaunchedEffect(selected, name, content, saveGeneration) {
        val current = store.prompts.getOrNull(selected)
        if (current == null) {
            if (selected == -1) saveState = if (name.isBlank() && content.isBlank()) PromptSaveState.DRAFT else PromptSaveState.DRAFT_UNSAVED
            return@LaunchedEffect
        }
        val candidate = Prompts.autoSaveCandidate(current, name, content)
        if (candidate == null) {
            saveState = if (name.isBlank()) PromptSaveState.NEEDS_NAME else PromptSaveState.SAVED
            return@LaunchedEffect
        }

        saveState = PromptSaveState.WAITING
        delay(500)
        saveState = PromptSaveState.SAVING
        runCatching { store.updatePrompt(selected, candidate.title, candidate.body) }
            .onSuccess {
                saveGeneration++
                saveState = PromptSaveState.SAVED
            }
            .onFailure { saveState = PromptSaveState.FAILED }
    }

    val flushOnDispose by rememberUpdatedState(newValue = {
        val candidate = Prompts.autoSaveCandidate(store.prompts.getOrNull(selected), name, content)
        if (candidate != null) {
            runCatching { store.updatePrompt(selected, candidate.title, candidate.body) }
        }
    })
    DisposableEffect(Unit) {
        onDispose { flushOnDispose() }
    }

    var confirmDeletePrompt by remember { mutableStateOf(false) }
    val filteredPrompts = remember(store.prompts.toList(), filterQuery) {
        val q = filterQuery.trim()
        store.prompts.withIndex().filter { (_, entry) ->
            q.isEmpty() || entry.title.contains(q, ignoreCase = true) || entry.body.contains(q, ignoreCase = true)
        }
    }

    AtlasPanel(
        modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.S && event.isCtrlPressed) {
                saveCurrent()
                true
            } else {
                false
            }
        },
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(Modifier.fillMaxSize()) {
            // 左侧：提示词列表栏（微凹底色 + 筛选 + 新建 + 首行预览 + 快捷复制）
            Column(
                Modifier.width(264.dp)
                    .fillMaxHeight()
                    .background(Theme.InputBg.copy(alpha = 0.55f))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("提示词", style = ui.typography.itemTitle)
                    Text(
                        "${store.prompts.size}",
                        style = ui.typography.caption,
                        color = Theme.Muted,
                    )
                    Spacer(Modifier.weight(1f))
                    val newInteraction = remember { MutableInteractionSource() }
                    val newHovered by newInteraction.collectIsHoveredAsState()
                    Box(
                        Modifier.clip(RoundedCornerShape(7.dp))
                            .background(if (newHovered) Theme.Accent.copy(alpha = 0.22f) else Theme.Accent.copy(alpha = 0.14f))
                            .hoverable(newInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = newInteraction, indication = null, role = Role.Button) { startNewDraft() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+ 新建", style = ui.typography.caption, fontWeight = FontWeight.SemiBold, color = Theme.Accent)
                    }
                }

                // 列表内即时筛选
                val searchInteraction = remember { MutableInteractionSource() }
                val searchFocused by searchInteraction.collectIsFocusedAsState()
                val searchShape = RoundedCornerShape(8.dp)
                BasicTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    singleLine = true,
                    interactionSource = searchInteraction,
                    textStyle = ui.typography.secondary.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(Theme.Accent),
                    modifier = Modifier.fillMaxWidth()
                        .height(32.dp)
                        .clip(searchShape)
                        .background(Theme.Panel)
                        .border(
                            1.dp,
                            if (searchFocused) Theme.Focus else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            searchShape,
                        )
                        .padding(horizontal = 9.dp),
                    decorationBox = { inner ->
                        Row(
                            Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(ToolSearchIcon, contentDescription = null, modifier = Modifier.size(13.dp), tint = if (searchFocused) Theme.Accent else Theme.Muted)
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (filterQuery.isEmpty()) Text("筛选提示词…", style = ui.typography.caption, color = Theme.Muted)
                                inner()
                            }
                            if (filterQuery.isNotEmpty()) {
                                Box(
                                    Modifier.size(16.dp).clip(CircleShape)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { filterQuery = "" },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(ToolClearIcon, contentDescription = "清除筛选", modifier = Modifier.size(11.dp), tint = Theme.Muted)
                                }
                            }
                        }
                    },
                )

                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    if (draftMode) {
                        val accentColor = Theme.Accent
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Theme.Selected)
                                .drawBehind {
                                    val barW = 2.5.dp.toPx()
                                    val inset = 7.dp.toPx()
                                    drawRoundRect(
                                        color = accentColor,
                                        topLeft = Offset(0f, inset),
                                        size = Size(barW, (size.height - inset * 2f).coerceAtLeast(4f)),
                                        cornerRadius = CornerRadius(barW, barW),
                                    )
                                }
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    name.trim().ifBlank { "未命名新提示词" },
                                    style = ui.typography.secondary,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Theme.Accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text("草稿 · 尚未保存", style = ui.typography.caption, color = Theme.Muted, maxLines = 1)
                            }
                        }
                    }
                    filteredPrompts.forEach { (index, entry) ->
                        val isSelected = !draftMode && index == selected
                        val itemInteraction = remember { MutableInteractionSource() }
                        val itemHovered by itemInteraction.collectIsHoveredAsState()
                        val accentColor = Theme.Accent
                        val preview = remember(entry.body) {
                            entry.body.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "暂无内容"
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        isSelected -> Theme.Selected
                                        itemHovered -> Theme.Hover
                                        else -> Color.Transparent
                                    },
                                )
                                .drawBehind {
                                    if (isSelected) {
                                        val barW = 2.5.dp.toPx()
                                        val inset = 7.dp.toPx()
                                        drawRoundRect(
                                            color = accentColor,
                                            topLeft = Offset(0f, inset),
                                            size = Size(barW, (size.height - inset * 2f).coerceAtLeast(4f)),
                                            cornerRadius = CornerRadius(barW, barW),
                                        )
                                    }
                                }
                                .hoverable(itemInteraction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = itemInteraction, indication = null) { loadEntry(index) }
                                .padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    entry.title,
                                    style = ui.typography.secondary,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    preview,
                                    style = ui.typography.caption,
                                    color = Theme.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (itemHovered || isSelected) {
                                val quickCopyInteraction = remember { MutableInteractionSource() }
                                val quickCopyHovered by quickCopyInteraction.collectIsHoveredAsState()
                                Box(
                                    Modifier.clip(RoundedCornerShape(5.dp))
                                        .background(if (quickCopyHovered) Theme.Elevated else Color.Transparent)
                                        .hoverable(quickCopyInteraction)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable(interactionSource = quickCopyInteraction, indication = null) {
                                            copyText(entry.title, entry.body)
                                        }
                                        .padding(horizontal = 6.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        "复制",
                                        style = ui.typography.caption,
                                        color = if (quickCopyHovered) Theme.Accent else Theme.Muted,
                                    )
                                }
                            }
                        }
                    }
                    if (filteredPrompts.isEmpty() && !draftMode) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                if (store.prompts.isEmpty()) "还没有提示词，点「+ 新建」添加" else "没有匹配的提示词",
                                style = ui.typography.caption,
                                color = Theme.Muted,
                            )
                        }
                    }
                }
            }

            // 垂直分隔线
            Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)))

            // 右侧：无硬边框现代编辑画布
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // 文档标题行 + 紧凑主操作（复制 / 保存 / 删除）
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.weight(1f).focusRequester(titleFocus),
                        textStyle = ui.typography.pageTitle.copy(
                            fontSize = 19.sp,
                            lineHeight = 26.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(Theme.Accent),
                        maxLines = 2,
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                if (name.isEmpty()) {
                                    Text(
                                        "输入提示词标题…",
                                        style = ui.typography.pageTitle.copy(fontSize = 19.sp, lineHeight = 26.sp),
                                        color = Theme.Muted.copy(alpha = 0.6f),
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    // 主操作：一键复制（柔和强调底）
                    val copyInteraction = remember { MutableInteractionSource() }
                    val copyHovered by copyInteraction.collectIsHoveredAsState()
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(if (copyHovered) Theme.OkGreen.copy(alpha = 0.24f) else Theme.OkGreen.copy(alpha = 0.14f))
                            .hoverable(copyInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = copyInteraction, indication = null, role = Role.Button) {
                                copyText(name, content)
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("复制全文", style = ui.typography.secondary, fontWeight = FontWeight.SemiBold, color = Theme.OkGreen)
                    }
                    if (draftMode || saveState == PromptSaveState.WAITING || saveState == PromptSaveState.FAILED || saveState == PromptSaveState.DRAFT_UNSAVED) {
                        QuietTextAction("保存", onClick = { saveCurrent() })
                    }
                    if (!draftMode && selected in store.prompts.indices) {
                        val delInteraction = remember { MutableInteractionSource() }
                        val delHovered by delInteraction.collectIsHoveredAsState()
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .background(if (delHovered) Theme.BadRed.copy(alpha = 0.14f) else Color.Transparent)
                                .hoverable(delInteraction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = delInteraction, indication = null, role = Role.Button) {
                                    confirmDeletePrompt = true
                                }
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                        ) {
                            Text("删除", style = ui.typography.secondary, color = if (delHovered) Theme.BadRed else Theme.Muted)
                        }
                    }
                }
                VDivider()

                // 正文编辑画布：去掉生硬方框，留出舒适的阅读与写作呼吸感
                Box(
                    Modifier.weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 22.dp, vertical = 16.dp),
                ) {
                    BasicTextField(
                        value = content,
                        onValueChange = { content = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 360.dp),
                        textStyle = ui.typography.body.copy(
                            lineHeight = 24.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(Theme.Accent),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth()) {
                                if (content.isEmpty()) {
                                    Text(
                                        "在这里编写提示词正文（支持 Markdown，编辑后自动保存）…",
                                        style = ui.typography.body.copy(lineHeight = 24.sp),
                                        color = Theme.Muted.copy(alpha = 0.55f),
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }

                // 底部安静状态栏
                VDivider()
                Row(
                    Modifier.fillMaxWidth()
                        .background(Theme.InputBg.copy(alpha = 0.35f))
                        .padding(horizontal = 22.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val statusDot = when (saveState) {
                        PromptSaveState.SAVED -> Theme.OkGreen
                        PromptSaveState.FAILED, PromptSaveState.NEEDS_NAME -> Theme.BadRed
                        PromptSaveState.WAITING, PromptSaveState.SAVING, PromptSaveState.DRAFT_UNSAVED -> Theme.WarnOrange
                        PromptSaveState.DRAFT -> Theme.Muted
                    }
                    Box(Modifier.size(6.dp).clip(CircleShape).background(statusDot))
                    Text(
                        saveState.label,
                        Modifier.weight(1f),
                        style = ui.typography.caption,
                        color = if (saveState == PromptSaveState.FAILED || saveState == PromptSaveState.NEEDS_NAME) Theme.BadRed else Theme.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val lineCount = if (content.isEmpty()) 0 else content.lines().size
                    Text("${content.length} 字 · $lineCount 行", style = ui.typography.caption, color = Theme.Muted)
                    Text("·", style = ui.typography.caption, color = Theme.Muted.copy(alpha = 0.5f))
                    Text("Ctrl+S 保存", style = ui.typography.caption, color = Theme.Muted)
                }
            }
        }
    }
    if (confirmDeletePrompt && selected in store.prompts.indices) {
        val targetTitle = store.prompts[selected].title
        AlertDialog(
            onDismissRequest = { confirmDeletePrompt = false },
            title = { Text("删除提示词") },
            text = { Text("确定删除提示词「$targetTitle」？此操作不可撤销。") },
            confirmButton = {
                AtlasDangerButton(
                    text = "删除",
                    onClick = {
                        confirmDeletePrompt = false
                        deleteCurrent()
                    },
                )
            },
            dismissButton = { OutlinedButton(onClick = { confirmDeletePrompt = false }) { Text("取消") } },
        )
    }
}

private enum class PromptSaveState(val label: String) {
    SAVED("已自动保存"),
    WAITING("正在等待保存…"),
    SAVING("保存中…"),
    FAILED("保存失败，按 Ctrl+S 重试"),
    DRAFT("新草稿 · 填写标题后按 Ctrl+S 保存"),
    DRAFT_UNSAVED("新草稿未保存 · 点击「保存」或按 Ctrl+S"),
    NEEDS_NAME("标题不能为空"),
}

/** 提示词库顶部的紧凑操作块（Add/Save/Delete/Copy）：Delete 红字、Copy 绿字、失效置灰。 */
@Composable
private fun CompactActionButton(
    label: String,
    contentColor: Color = MaterialTheme.colorScheme.primary,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = contentColor,
            disabledContentColor = Theme.Muted,
        ),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

/** 文件/目录选择：文件走 AWT FileDialog（GTK 原生观感），目录走 JFileChooser */
private fun choosePath(directory: Boolean, title: String): String? {
    if (!directory) {
        val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
        dialog.isVisible = true
        val file = dialog.file ?: return null
        val dir = dialog.directory ?: return file
        return dir + file
    }
    val chooser = JFileChooser(File(System.getProperty("user.home")))
    chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    chooser.dialogTitle = title
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile.absolutePath else null
}

/** ThemeSpec → 导出 palette：复用 Atlas 任意内置或自定义主题的浅/深色板。 */
internal fun ThemeSpec.toExportPalette(dark: Boolean): QuizExport.ExportPalette {
    fun hex(c: Color): String = "#%06X".format(0xFFFFFF and c.toArgb())
    return QuizExport.ExportPalette(
        background = hex(background),
        surface = hex(surface),
        text = hex(onSurface),
        title = hex(mdH1),
        h2 = hex(mdH2),
        h3 = hex(mdH3),
        muted = hex(muted),
        ok = hex(okGreen),
        codeBg = hex(mdInlineCodeBg),
        codeText = hex(mdInlineCode),
        preBg = hex(codeBlockSurface()),
        preBorder = hex(outlineVariant),
        figBg = if (dark) "#F5F6F7" else "#FFFFFF",
        figCaption = if (dark) "#6B7075" else "#57606A",
        link = hex(mdLink),
        tableBorder = hex(outline),
        quoteBorder = hex(outline),
        quoteText = hex(mdQuote),
        strong = hex(mdBold),
    )
}

/** 当前主题 → 导出 palette：直接取 Theme/MaterialTheme 已暴露的色值，导出跟随当前深浅色。 */
@Composable
private fun exportPalette(): QuizExport.ExportPalette {
    fun hex(c: Color): String = "#%06X".format(0xFFFFFF and c.toArgb())
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    return QuizExport.ExportPalette(
        background = hex(scheme.background),
        surface = hex(scheme.surface),
        text = hex(scheme.onSurface),
        title = hex(Theme.MdH1),
        h2 = hex(Theme.MdH2),
        h3 = hex(Theme.MdH3),
        muted = hex(Theme.Muted),
        ok = hex(Theme.OkGreen),
        codeBg = hex(Theme.MdInlineCodeBg),
        codeText = hex(Theme.MdInlineCode),
        preBg = hex(Theme.CodeBlock),
        preBorder = hex(scheme.outlineVariant),
        figBg = if (dark) "#F5F6F7" else "#FFFFFF",
        figCaption = if (dark) "#6B7075" else "#57606A",
        link = hex(Theme.MdLink),
        tableBorder = hex(scheme.outline),
        quoteBorder = hex(scheme.outline),
        quoteText = hex(Theme.MdQuote),
        strong = hex(Theme.MdBold),
    )
}

/** 题库导出卡片：状态筛选 + 计数预览 + 保存导出 + 运行态回显（模式同日志解密）。 */
@Composable
private fun QuizExportCard(store: AppStore) {
    val ui = atlasUiTokens()
    val run = store.quizExportRun.value
    var status by remember { mutableStateOf<QuestionStatus?>(QuestionStatus.DONE) }
    var saveDir by remember { mutableStateOf(System.getProperty("user.home") + "/Documents/book/atlas") }
    val palette = exportPalette()
    val entries = store.allKnowledgeQuestions.let { all ->
        if (status == null) all else all.filter { it.status == status }
    }
    val bookletCount = entries.groupBy { it.sourcePath }.size

    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(QuestionStatus.DONE to "已完成", QuestionStatus.LEARNING to "学习中", null to "全部").forEach { (s, label) ->
                    AtlasSelectChip(label = label, selected = status == s) { status = s }
                }
            }
            Text(
                "当前筛选：${entries.size} 道题目 · $bookletCount 册（Q 编号保留源库原号）",
                style = ui.typography.caption, color = Theme.Muted,
            )

            // 保存位置单独显示，导出直接落盘到此目录，不再每次弹窗；「更改」可换目录
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("保存位置", style = ui.typography.caption, color = Theme.Muted)
                Text(
                    saveDir, style = ui.typography.caption, color = Theme.MdLink,
                    fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onClick = { choosePath(directory = true, title = "选择保存目录")?.let { saveDir = it } }) {
                    Text("更改")
                }
            }

            Button(
                onClick = {
                    val statusKey = when (status) {
                        QuestionStatus.DONE -> "done"
                        QuestionStatus.LEARNING -> "learning"
                        else -> "全部"
                    }
                    // 文件名带导出时间与题目状态，直接保存到上方显示的目录
                    val stamp = java.time.LocalDateTime.now()
                        .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                    val dir = saveDir.trimEnd('/')
                    runCatching { File(dir).mkdirs() }
                    val path = "$dir/Atlas题库_${statusKey}_$stamp.pdf"
                    Log.i("工具页：题库导出保存位置 $path")
                    store.runQuizExport(status, path, palette)
                },
                enabled = run?.running != true && entries.isNotEmpty(),
            ) {
                Text(if (run?.running == true) "正在导出…" else "导出 PDF")
            }

            run?.let { r ->
                if (r.running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                        Text("正在处理（${r.stage}）…", style = ui.typography.body, color = Theme.Accent)
                    }
                } else {
                    val ok = r.exitCode == 0 && r.outputPath != null
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Theme.OkGreen else Theme.BadRed))
                        Text(r.message.ifEmpty { if (ok) "完成" else "未成功" }, style = ui.typography.secondary, fontWeight = FontWeight.SemiBold)
                        if (ok) {
                            val outFile = File(r.outputPath!!)
                            QuietTextAction("打开文件", onClick = {
                                runCatching { atlas.platform.Platform.openFile(outFile) }
                                    .onFailure { store.showToast("无法打开文件") }
                            })
                            QuietTextAction("打开目录", onClick = { openDirectory(store, outFile.parent) })
                            QuietTextAction("复制文件", onClick = {
                                if (atlas.platform.Platform.setClipboardFile(outFile)) store.showToast("文件已复制")
                                else store.showToast("复制文件失败")
                            })
                        }
                    }
                }
                if (r.tail.isNotEmpty()) {
                    ToolOutputBox(
                        lines = r.tail,
                        store = store,
                        title = "导出日志",
                    )
                }
            }
        }
    }
}

private fun chooseMarkdownFiles(): List<File> {
    val chooser = JFileChooser(File(System.getProperty("user.home")))
    chooser.fileSelectionMode = JFileChooser.FILES_ONLY
    chooser.isMultiSelectionEnabled = true
    chooser.dialogTitle = "选择 Markdown 文件"
    chooser.fileFilter = FileNameExtensionFilter("Markdown 文件 (*.md, *.markdown)", "md", "markdown")
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
        chooser.selectedFiles.toList().ifEmpty { listOfNotNull(chooser.selectedFile) }
    } else {
        emptyList()
    }
}

/** MD 转 PDF 卡片：复用 Atlas 现有主题（默认跟随当前主题，可一键切换）+ 拖入即在同目录生成 PDF。 */
@Composable
private fun MdToPdfCard(store: AppStore) {
    val ui = atlasUiTokens()
    val dragHover = remember { mutableStateOf(false) }
    val run = store.mdToPdfRun.value
    val running = run?.running == true

    // 枚举 Atlas 全部现成主题（内置 + 自定义，同名自定义优先，与 resolveTheme 一致）
    val customThemes = remember(store.settings.customThemes) {
        store.settings.customThemes.mapNotNull { CustomTheme.decode(it) }
    }
    val allThemes = remember(customThemes) {
        val customByName = customThemes.associateBy { it.name }
        val builtIns = AtlasThemes.ALL.map { def ->
            val override = customByName[def.name]
            if (override != null) ThemeDefinition(override.name, override.light, override.dark) else def
        }
        val builtInNames = AtlasThemes.ALL.map { it.name }.toSet()
        val extras = customThemes.filter { it.name !in builtInNames }
            .map { ThemeDefinition(it.name, it.light, it.dark) }
        builtIns + extras
    }

    val activeGlobalName = store.settings.themeName.ifBlank { AtlasThemes.DEFAULT.name }
    val activeGlobalDark = store.settings.darkTheme
    var selectedThemeName by remember(activeGlobalName) {
        mutableStateOf(allThemes.firstOrNull { it.name == activeGlobalName }?.name ?: AtlasThemes.DEFAULT.name)
    }
    var selectedDark by remember(activeGlobalDark) { mutableStateOf(activeGlobalDark) }

    val selectedDef = allThemes.firstOrNull { it.name == selectedThemeName } ?: AtlasThemes.DEFAULT
    val selectedSpec = selectedDef.spec(selectedDark)
    val palette = remember(selectedSpec, selectedDark) { selectedSpec.toExportPalette(selectedDark) }
    val themeLabel = "${selectedDef.name} · ${if (selectedDark) "深色" else "浅色"}"

    val currentPalette by rememberUpdatedState(palette)
    val currentThemeLabel by rememberUpdatedState(themeLabel)

    val dropReceiver = remember(store) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragHover.value = true }
            override fun onExited(event: DragAndDropEvent) { dragHover.value = false }
            override fun onEnded(event: DragAndDropEvent) { dragHover.value = false }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragHover.value = false
                if (store.mdToPdfRun.value?.running == true) return false
                val paths = (event.dragData() as? androidx.compose.ui.draganddrop.DragData.FilesList)
                    ?.readFiles().orEmpty()
                val files = paths.map { File(Tools.normalizeDroppedPath(it)) }
                val mdFiles = files.filter { MdToPdf.isMarkdownFile(it) }
                return when {
                    files.isEmpty() -> false
                    mdFiles.isEmpty() -> {
                        store.showToast("仅支持 Markdown 文件（.md / .markdown）")
                        false
                    }
                    else -> {
                        Log.i("工具页：MD 转 PDF 拖入 ${mdFiles.size} 个文件")
                        store.runMdToPdf(mdFiles, currentPalette, currentThemeLabel)
                        true
                    }
                }
            }
        }
    }

    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // PDF 主题选择（复用 Atlas 内置与自定义主题，默认跟随当前主题）
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text("PDF 主题", style = ui.typography.caption, color = Theme.Muted)
                allThemes.forEach { def ->
                    AtlasSelectChip(
                        label = def.name,
                        selected = def.name == selectedDef.name,
                        onClick = { selectedThemeName = def.name },
                    )
                }
                Box(
                    Modifier.width(1.dp).height(16.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                )
                AtlasSelectChip(label = "浅色", selected = !selectedDark, onClick = { selectedDark = false })
                AtlasSelectChip(label = "深色", selected = selectedDark, onClick = { selectedDark = true })
                // 迷你主题色卡预览
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = selectedSpec.background,
                    border = BorderStroke(1.dp, selectedSpec.outline.copy(alpha = 0.65f)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(selectedSpec.mdH1))
                        Box(Modifier.size(8.dp).clip(CircleShape).background(selectedSpec.mdH2))
                        Box(Modifier.size(8.dp).clip(CircleShape).background(selectedSpec.mdLink))
                    }
                }
            }

            // 拖入区：拖入一个或多个 .md 文件即刻在同目录生成同名 .pdf
            val zoneInteraction = remember { MutableInteractionSource() }
            val pointerHovered by zoneInteraction.collectIsHoveredAsState()
            val activeHover = dragHover.value || (pointerHovered && !running)
            val zoneColor = when {
                dragHover.value -> Theme.Selected
                activeHover -> Theme.Hover
                else -> Color.Transparent
            }
            val borderColor = if (activeHover) Theme.Focus else MaterialTheme.colorScheme.outlineVariant
            Column(
                Modifier.fillMaxWidth()
                    .height(132.dp)
                    .dragAndDropTarget(
                        shouldStartDragAndDrop = { true },
                        target = dropReceiver,
                    )
                    .clip(RoundedCornerShape(14.dp))
                    .background(zoneColor)
                    .hoverable(zoneInteraction)
                    .then(if (!running) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .drawBehind {
                        val radiusPx = 14.dp.toPx()
                        val path = Path().apply {
                            addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radiusPx)))
                        }
                        drawPath(
                            path,
                            color = borderColor,
                            style = Stroke(
                                width = if (activeHover) 1.8.dp.toPx() else 1.2.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 7.dp.toPx())),
                            ),
                        )
                    }
                    .clickable(enabled = !running, interactionSource = zoneInteraction, indication = null) {
                        val chosen = chooseMarkdownFiles()
                        if (chosen.isNotEmpty()) {
                            Log.i("工具页：MD 转 PDF 选择 ${chosen.size} 个文件")
                            store.runMdToPdf(chosen, palette, themeLabel)
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (running) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Theme.Accent)
                        Text("正在转换（${run.stage}）…", style = ui.typography.body, color = Theme.Accent)
                    }
                    if (run.currentFile.isNotBlank()) {
                        Text(run.currentFile, style = ui.typography.caption, color = Theme.Muted)
                    }
                } else {
                    Text(
                        if (dragHover.value) "松开即可在同目录生成 PDF" else "把 Markdown 文件拖到这里",
                        style = ui.typography.body,
                        fontWeight = FontWeight.SemiBold,
                        color = if (activeHover) Theme.Accent else MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "支持单个或多个 .md / .markdown 文件，直接输出到源文件同目录；点击此处也可选择",
                        style = ui.typography.caption,
                        color = Theme.Muted,
                    )
                }
            }

            // 转换结果：逐文件快捷打开文件 / 打开目录 / 复制文件
            run?.let { r ->
                if (!r.running) {
                    val ok = r.exitCode == 0 && r.outputs.any { it.success }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(if (ok) Theme.OkGreen else Theme.BadRed))
                        Text(
                            r.message.ifEmpty { if (ok) "完成" else "未成功" },
                            style = ui.typography.secondary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (r.outputs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            r.outputs.forEach { item ->
                                val outFile = File(item.outputPath)
                                Surface(
                                    Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(8.dp),
                                    color = Theme.Elevated.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            Modifier.size(7.dp).clip(CircleShape)
                                                .background(if (item.success) Theme.OkGreen else Theme.BadRed),
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                outFile.name,
                                                style = ui.typography.secondary,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (item.success) shortenHome(outFile.parent.orEmpty())
                                                else item.error ?: "转换失败",
                                                style = ui.typography.caption,
                                                color = if (item.success) Theme.Muted else Theme.BadRed,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (item.success) {
                                            QuietTextAction("打开文件", onClick = {
                                                runCatching { atlas.platform.Platform.openFile(outFile) }
                                                    .onFailure { store.showToast("无法打开文件") }
                                            })
                                            QuietTextAction("打开目录", onClick = {
                                                outFile.parent?.let { openDirectory(store, it) }
                                            })
                                            QuietTextAction("复制文件", onClick = {
                                                if (atlas.platform.Platform.setClipboardFile(outFile)) store.showToast("文件已复制")
                                                else store.showToast("复制文件失败")
                                            })
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (r.tail.isNotEmpty()) {
                    ToolOutputBox(
                        lines = r.tail,
                        store = store,
                        color = if (!r.running && r.exitCode != 0) Theme.BadRed else Theme.Muted,
                        title = "转换日志",
                    )
                }
            }
        }
    }
}
