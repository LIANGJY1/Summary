package atlas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import atlas.ui.AtlasTheme
import atlas.ui.ColorSettingsPage
import atlas.ui.LocalMarkdownContentStyle
import atlas.ui.MarkdownContentStyle
import atlas.ui.DesktopPage
import atlas.ui.BugView
import atlas.ui.PlanView
import atlas.ui.PreviewDialog
import atlas.ui.QuestionSection
import atlas.ui.SettingsView
import atlas.ui.TypographySettingsPage
import atlas.ui.Theme
import atlas.ui.ToolsDestination
import atlas.ui.ToolsView
import atlas.ui.VDivider
import atlas.ui.WindowControlButtons
import atlas.ui.WindowResizeBorders
import atlas.ui.appTitleBarDrag
import atlas.ui.atlasOutlinedTextFieldColors
import atlas.ui.atlasUiTokens
import kotlinx.coroutines.delay
import atlas.core.Log
import java.awt.AWTEvent
import java.awt.Component
import java.io.File
import java.awt.Toolkit
import java.awt.KeyboardFocusManager
import java.awt.KeyEventDispatcher
import java.awt.Window as AwtWindow
import java.awt.event.AWTEventListener
import java.awt.event.KeyEvent as AwtKeyEvent
import java.awt.event.MouseEvent
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

fun main() {
    installImeCompatFlags()
    Log.init(File(System.getProperty("user.home"), ".local/share/atlas"))
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        Log.e("未捕获异常（thread=${t.name}）——应用可能崩溃或 EDT 挂掉导致界面卡死", e)
    }
    Runtime.getRuntime().addShutdownHook(Thread { Log.i("JVM 退出") })
    Log.i(
        "应用启动 java=${System.getProperty("java.version")} os=${System.getProperty("os.name")}/${System.getProperty("os.arch")} " +
            "heapMax=${Runtime.getRuntime().maxMemory() / 1048576}MB user.home=${System.getProperty("user.home")}"
    )
    logImeRuntimeCapability()
    val store = AppStore()
    application {
        val windowState = rememberWindowState(width = 1280.dp, height = 820.dp)
        Window(
            onCloseRequest = {
                Log.i("窗口关闭请求，应用退出")
                store.stopAaosCommand()
                exitApplication()
            },
            title = "Atlas",
            state = windowState,
            undecorated = true,
        ) {
            // 全局字号以具体 sp 配置（默认 14sp），按 14sp=100% 换算成字体缩放；内容字号/行距经
            // CompositionLocal 进 markdown 渲染器（题库答案/闪卡/预览共用），设置页拖动即时生效。
            CompositionLocalProvider(
                LocalMarkdownContentStyle provides MarkdownContentStyle(store.settings.contentFontSize, store.settings.contentLineHeight),
            ) {
                AtlasTheme(
                    dark = store.settings.darkTheme,
                    fontScale = store.settings.globalFontSize / 14f,
                    spec = resolveTheme(store.settings),
                ) {
                    AppRoot(store, windowState, window) {
                        store.stopAaosCommand()
                        exitApplication()
                    }
                }
            }
        }
    }
}

/**
 * X11 输入法候选框跟随光标：靠 JetBrains Runtime 的新版 XIM 客户端，它在建立输入上下文时
 * 与输入法协商 PreeditPosition 样式并按 XIM 协议设置 XNSpotLocation。stock OpenJDK 的
 * libawt_xawt.so 完全没有 spotLocation 这段逻辑，候选框只能落在屏幕左下角。
 *
 * 必须在 AWT 输入上下文激活前设置；用户/脚本已显式设置时不覆盖。
 */
internal fun installImeCompatFlags() {
    val defaults = mapOf(
        "jb.awt.newXimClient.enabled" to "true",
        "jb.awt.newXimClient.preferBelowTheSpot" to "true",
    )
    defaults.forEach { (key, value) ->
        if (System.getProperty(key) == null) System.setProperty(key, value)
    }
}

/**
 * 把输入法能力写进启动日志。候选框能否跟随光标，取决于**运行时**是否含 JetBrains 的 XIM
 * 补丁（`sun.awt.X11.XInputMethod.isJbNewXimClientEnabled` + native 的 `spotLocation`，
 * JBR 独有；stock OpenJDK 两者都没有）。2026-09-26 打包时用了 OpenJDK，候选框恒在屏幕左下角，
 * 排查四轮都聚焦在 Compose/AWT 的 InputMethodRequests 上，没人先看运行时是谁——这行日志就是
 * 为了把那次成本降到零：出问题时先看它，不用反编译。
 */
internal fun logImeRuntimeCapability() {
    val jbrPatch = runCatching {
        // initialize=false：只需列出方法名，不必跑静态初始化——X11InputMethodBase.initIDs()
        // 是 native，而本函数在 main() 早期调用，此时 AWT 尚未启动，跑初始化会抛
        // UnsatisfiedLinkError（曾导致误报「无补丁」）。
        Class.forName("sun.awt.X11.XInputMethod", false, ClassLoader.getSystemClassLoader())
            .declaredMethods
            .any { it.name == "isJbNewXimClientEnabled" }
    }.fold(onSuccess = { if (it) "有" else "无" }, onFailure = { "未知" })
    val verdict = when (jbrPatch) {
        "有" -> "候选框应跟随光标"
        "无" -> "候选框会固定在屏幕左下角（须用 JBR 打包，见 update.sh）"
        else -> "无法判定，检查 java.vendor=${System.getProperty("java.vendor")}"
    }
    Log.i(
        "输入法能力：vendor=${System.getProperty("java.vendor")} java=${System.getProperty("java.version")} " +
            "JBR-XIM补丁=$jbrPatch newXimClient.enabled=${System.getProperty("jb.awt.newXimClient.enabled")} → $verdict"
    )
}

@Composable
fun AppRoot(store: AppStore, windowState: WindowState, window: AwtWindow, onClose: () -> Unit) {
    val ui = atlasUiTokens()
    LaunchedEffect(Unit) {
        Log.timed("应用 boot()", warnMs = 1000) { runCatching { store.boot() }.onFailure { Log.e("boot() 异常", it) } }
        // 必须在 boot() 读取持久化设置之后迁移主题；启动前迁移会把已有设置覆盖成默认值。
        migrateThemeSettings(store.settings).takeIf { it != store.settings }?.let { migrated ->
            store.settings = migrated
            store.saveSettings()
            Log.i("主题设置已迁移到双模式 V2")
        }
    }
    var tab by remember { mutableStateOf(DesktopPage.start) }
    var settingsSection by remember { mutableStateOf("root") }
    var toolsDestination by remember { mutableStateOf(ToolsDestination.default) }
    var showPalette by remember { mutableStateOf(false) }
    // 鼠标侧键记录页签、题库文档以及设置和工具的二级页面。
    // 恢复经 navRestoreTarget 标记过滤——同帧写两个 state 只重启一次 effect，命中标记即视为恢复而非新导航。
    data class NavEntry(
        val tab: DesktopPage,
        val settingsSection: String?,
        val sourcePath: String?,
        val tool: ToolsDestination?,
    )
    fun currentNavEntry() = NavEntry(
        tab = tab,
        settingsSection = settingsSection.takeIf { tab == DesktopPage.SETTINGS },
        sourcePath = store.selectedSourcePath.takeIf { tab == DesktopPage.QUESTIONS },
        tool = toolsDestination.takeIf { tab == DesktopPage.TOOLS },
    )
    val navHistory = remember { mutableStateListOf<NavEntry>() }
    var navIndex by remember { mutableStateOf(-1) }
    var navRestoreTarget by remember { mutableStateOf<NavEntry?>(null) }
    val entry = if (store.libraryReady) currentNavEntry() else null
    LaunchedEffect(entry) {
        if (entry == null) return@LaunchedEffect
        if (entry == navRestoreTarget) { navRestoreTarget = null; return@LaunchedEffect }
        navRestoreTarget = null
        if (navHistory.lastOrNull() == entry) { navIndex = navHistory.size - 1; return@LaunchedEffect }
        while (navHistory.size > navIndex + 1) navHistory.removeAt(navHistory.lastIndex)
        navHistory += entry
        navIndex = navHistory.lastIndex
    }
    fun navGo(delta: Int) {
        val target = navIndex + delta
        if (target !in navHistory.indices) return
        val entry = navHistory[target]
        navIndex = target
        navRestoreTarget = entry
        tab = entry.tab
        entry.settingsSection?.let { settingsSection = it }
        if (entry.tab == DesktopPage.TOOLS) entry.tool?.let { toolsDestination = it }
        if (entry.sourcePath != null && entry.sourcePath != store.selectedSourcePath) {
            store.selectSourceDocument(entry.sourcePath)
        }
        Log.d("鼠标${if (delta < 0) "后退" else "前进"} → ${entry.tab.label} (${target + 1}/${navHistory.size})")
    }
    val rootFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(store.libraryReady) {
        if (store.libraryReady) {
            // 等焦点节点挂载稳定再请求，避免 SetupView→主界面切换帧的竞态警告
            delay(100)
            runCatching { rootFocus.requestFocus() }
        }
    }
    if (!store.libraryReady) {
        // 建库页同样使用自定义标题栏与窗口缩放热区（窗口已无系统装饰）
        WindowResizeBorders(windowState) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth()
                        .appTitleBarDrag(windowState)
                        .background(Theme.Panel)
                        .height(50.dp)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Atlas", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Theme.Accent)
                    Spacer(Modifier.weight(1f))
                    WindowControlButtons(windowState, onClose)
                }
                VDivider()
                SetupView(store)
            }
        }
        return
    }
    // Linux/X11 maps the physical back/forward buttons (X buttons 8/9) to AWT buttons 6/7;
    // Compose Desktop only exposes AWT buttons 4/5 as PointerButtons.Back/Forward.
    // Keep the Compose path below for platforms that report the standard buttons, and bridge
    // X11's extra-button numbering here.
    val currentTab by rememberUpdatedState(tab)
    DisposableEffect(window) {
        val keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        val searchShortcut = KeyEventDispatcher { event ->
            if (keyboard.activeWindow === window && event.id == AwtKeyEvent.KEY_PRESSED &&
                event.keyCode == AwtKeyEvent.VK_F && event.isControlDown && event.isShiftDown &&
                !event.isAltDown && !event.isMetaDown && currentTab == DesktopPage.QUESTIONS &&
                store.selectedSourcePath !in store.sourceReadmeDocuments
            ) {
                store.questionSearchVisible.value = !store.questionSearchVisible.value
                Log.d("Ctrl+Shift+F 题库搜索栏 → ${store.questionSearchVisible.value}")
                true
            } else false
        }
        keyboard.addKeyEventDispatcher(searchShortcut)
        if (System.getProperty("os.name").startsWith("Linux", ignoreCase = true)) {
            val toolkit = Toolkit.getDefaultToolkit()
            val listener = AWTEventListener { event ->
                val mouseEvent = event as? MouseEvent ?: return@AWTEventListener
                if (mouseEvent.id != MouseEvent.MOUSE_PRESSED) return@AWTEventListener
                val source = mouseEvent.source as? Component ?: return@AWTEventListener
                val sourceWindow = if (source is AwtWindow) source else SwingUtilities.getWindowAncestor(source)
                if (sourceWindow !== window) return@AWTEventListener
                when (mouseEvent.button) {
                    6 -> { mouseEvent.consume(); navGo(-1) }
                    7 -> { mouseEvent.consume(); navGo(+1) }
                }
            }
            toolkit.addAWTEventListener(listener, AWTEvent.MOUSE_EVENT_MASK)
            onDispose {
                keyboard.removeKeyEventDispatcher(searchShortcut)
                toolkit.removeAWTEventListener(listener)
            }
        } else {
            onDispose { keyboard.removeKeyEventDispatcher(searchShortcut) }
        }
    }
    WindowResizeBorders(windowState) {
    Column(
        Modifier.fillMaxSize()
            .focusRequester(rootFocus)
            .focusable()
            // 鼠标前进/后退侧键 = 页面导航回溯；不消费主键事件，普通点击不受影响
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press) {
                            when {
                                event.buttons.isBackPressed -> { navGo(-1); event.changes.forEach { it.consume() } }
                                event.buttons.isForwardPressed -> { navGo(+1); event.changes.forEach { it.consume() } }
                            }
                        }
                    }
                }
            }
            .onPreviewKeyEvent { e ->
                when {
                    e.type == KeyEventType.KeyDown && e.key == Key.K && e.isCtrlPressed -> {
                        Log.d("Ctrl+K 打开命令面板"); showPalette = true; true
                    }
                    // Ctrl+Shift+F 可能与本机输入法/桌面快捷键冲突；Ctrl+F 提供标准搜索备用键，重复按不收起。
                    e.type == KeyEventType.KeyDown && e.key == Key.F && e.isCtrlPressed && !e.isShiftPressed &&
                        tab == DesktopPage.QUESTIONS && store.selectedSourcePath !in store.sourceReadmeDocuments -> {
                        store.questionSearchVisible.value = true
                        Log.d("Ctrl+F 打开题库搜索栏")
                        true
                    }
                    else -> false
                }
            },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .appTitleBarDrag(windowState)
                .background(Theme.Panel)
                .height(50.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Atlas", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Theme.Accent, maxLines = 1)
            Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(19.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.34f)))
            Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                DesktopPage.tabs.forEach { page ->
                    NavTab(page.label, active = tab == page) {
                        tab = page
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            SearchControl { showPalette = true }
            NavTab(DesktopPage.SETTINGS.label, active = tab == DesktopPage.SETTINGS, role = Role.Button) {
                tab = DesktopPage.SETTINGS
            }
            WindowControlButtons(windowState, onClose)
        }
        VDivider()
        // 内容
        Box(Modifier.weight(1f)) {
            when (tab) {
                DesktopPage.QUESTIONS -> QuestionSection(store, rootFocus)
                DesktopPage.PLAN -> PlanView(store)
                DesktopPage.BUGS -> BugView(store)
                DesktopPage.TOOLS -> ToolsView(store, toolsDestination) { if (it != null) toolsDestination = it }
                DesktopPage.SETTINGS -> when (settingsSection) {
                    "配色" -> ColorSettingsPage(store) { settingsSection = "root" }
                    "字号与行距" -> TypographySettingsPage(store) { settingsSection = "root" }
                    else -> SettingsView(store, onOpenColors = { settingsSection = "配色" }, onOpenTypography = { settingsSection = "字号与行距" })
                }
            }
        }
        // 状态栏
        VDivider()
        Row(
            Modifier.fillMaxWidth()
                .background(Theme.Panel)
                .padding(horizontal = ui.spacing.page, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 行高显式收紧：裸 fontSize 会继承默认字体的行盒（~20sp），把整条状态栏撑高（2026-09-29 反馈）
            Text("条目 ${store.notes.size}", fontSize = 11.sp, lineHeight = 13.sp, color = Theme.Muted, maxLines = 1)
            Spacer(Modifier.weight(1f))
            store.toast.value?.let { msg ->
                val isError = msg.contains("失败") || msg.contains("错误") || msg.contains("不存在") || msg.contains("异常")
                Text(
                    msg,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    color = if (isError) Theme.BadRed else Theme.OkGreen,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    }

    // 预览浮层：复习卡「跳回原文」、Ctrl+K 打开命中（原知识库页预览，现按需弹出）
    var previewRel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store.pendingPreview) {
        store.pendingPreview?.let { rel ->
            Log.i("打开预览浮层 → $rel")
            previewRel = rel
            store.pendingPreview = null
        }
    }
    previewRel?.let { rel -> PreviewDialog(store, rel) { previewRel = null } }

    if (showPalette) {
        CommandPalette(store) { showPalette = false }
    }
}

@Composable
private fun NavTab(label: String, active: Boolean, role: Role = Role.Tab, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .height(34.dp)
            .widthIn(min = 50.dp)
            .clip(shape)
            .then(if (focused) Modifier.border(1.dp, Theme.Focus.copy(alpha = 0.72f), shape) else Modifier)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .selectable(active, interaction, indication = null, role = role, onClick = onClick)
            .background(
                when {
                    active -> Theme.Selected
                    hovered || focused -> Theme.Hover
                    else -> Color.Transparent
                },
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = if (active) Theme.Accent else Theme.Muted,
            maxLines = 1,
        )
    }
}

@Composable
private fun SearchControl(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    val color = MaterialTheme.colorScheme.onSurface
    val borderColor = if (focused) Theme.Focus.copy(alpha = 0.75f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)
    Row(
        Modifier.height(34.dp).clip(shape)
            .background(if (hovered || focused) Theme.Hover else Theme.InputBg)
            .border(1.dp, borderColor, shape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(14.dp)) {
            drawCircle(color, radius = size.minDimension * 0.29f, center = center * 0.80f, style = Stroke(1.4.dp.toPx()))
            drawLine(color, center * 1.22f, Offset(size.width * 0.90f, size.height * 0.90f), 1.4.dp.toPx(), StrokeCap.Round)
        }
        Text("搜索", color = color, fontSize = 12.sp, maxLines = 1)
        Text("Ctrl+K", color = Theme.Muted, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
fun SetupView(store: AppStore) {
    val ui = atlasUiTokens()
    var path by remember { mutableStateOf(store.settings.libraryPath) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 40.dp, vertical = 48.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Atlas", style = ui.typography.pageTitle.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold))
            Text(
                "把一个 markdown 目录变成：可检索的知识库 + 闪卡复习 + 学习任务队列。\n" +
                    "零模型、零网络：检索与复习全部本地；出题、批改等 AI 能力由你的编码代理（ZCode/Codex）完成。",
                style = ui.typography.body, color = Theme.Muted,
            )
            store.bootError?.let {
                Text(it, color = Theme.BadRed, style = ui.typography.secondary)
            }
            store.toast.value?.let {
                Text(it, color = Theme.BadRed, style = ui.typography.secondary)
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("知识库目录（选一个 md 文件夹）") },
                    singleLine = true,
                    colors = atlasOutlinedTextFieldColors(),
                )
                Button(onClick = {
                    val chooser = JFileChooser(File(path.ifBlank { System.getProperty("user.home") }))
                    chooser.fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    chooser.dialogTitle = "选择知识库目录"
                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) path = chooser.selectedFile.absolutePath
                }) { Text("选择目录") }
                Button(onClick = {
                    try {
                        Log.i("SetupView 请求打开库 path=$path")
                        if (File(path).isDirectory) store.openLibrary(path, rescanIfNeeded = true)
                        else { Log.w("SetupView 打开失败：目录不存在 $path"); store.showToast("目录不存在") }
                    } catch (e: Exception) {
                        Log.e("SetupView 打开库异常 path=$path", e)
                        store.showToast("打开失败：${e.message}")
                    }
                }) { Text("打开这个库") }
            }
            Text(
                "题库直接读取知识库里的 Markdown。计划、Bug 跟踪和共享配置保存在库内的 atlas/ 目录。",
                style = ui.typography.secondary, color = Theme.Muted,
            )
        }
    }
}

