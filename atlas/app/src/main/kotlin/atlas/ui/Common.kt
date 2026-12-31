package atlas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import atlas.core.MarkdownHtml
import atlas.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLDecoder
import kotlin.math.min
import kotlin.math.roundToInt

internal fun fitImagePreviewSize(imageWidth: Int, imageHeight: Int, maxWidth: Int, maxHeight: Int): IntSize {
    require(imageWidth > 0 && imageHeight > 0 && maxWidth > 0 && maxHeight > 0)
    val scale = min(maxWidth.toDouble() / imageWidth, maxHeight.toDouble() / imageHeight)
    return IntSize(
        (imageWidth * scale).roundToInt().coerceAtLeast(1),
        (imageHeight * scale).roundToInt().coerceAtLeast(1),
    )
}

internal enum class ImagePreviewState { Closed, Open }

internal enum class ImagePreviewEvent { ImageClicked, OverlayDismissed, EscapePressed }

internal fun reduceImagePreviewState(
    state: ImagePreviewState,
    event: ImagePreviewEvent,
): ImagePreviewState = when (event) {
    ImagePreviewEvent.ImageClicked -> ImagePreviewState.Open
    ImagePreviewEvent.OverlayDismissed, ImagePreviewEvent.EscapePressed -> ImagePreviewState.Closed
}

/** 应用自定义色板：MaterialTheme 之外业务用到的语义色，随明暗主题切换 */
data class AtlasPalette(
    val isDark: Boolean,
    val accent: Color, val okGreen: Color, val warnOrange: Color,
    val badRed: Color, val muted: Color, val codeBg: Color,
    /** 卡片/浮层底：由主题表面层派生，比页面底略凸以形成层次。 */
    val elevated: Color,
    /** 输入框/凹陷控件底。 */
    val inputBg: Color,
    /** 内容面：比页面底略亮，但不制造厚重卡片感。 */
    val panel: Color,
    /** 顶栏与侧栏外壳底色。 */
    val chrome: Color,
    /** 极细结构分隔线。 */
    val borderHairline: Color,
    /** 卡片与控件常规边界。 */
    val borderDefault: Color,
    /** 深色卡片与主按钮顶部微高光边。 */
    val topHighlight: Color,
    /** 弹窗遮罩。 */
    val scrim: Color,
    /** 交互状态面。 */
    val hover: Color,
    val selected: Color,
    val pressed: Color,
    val focus: Color,
    val info: Color,
    val borderStrong: Color,
    /** 代码块专用表面。 */
    val codeBlock: Color,
    /** 本主题生效后的 Markdown 语义色（已按基色补全）。 */
    val md: MdSpec,
)

/** 页面级视觉规范，避免每个页面自行散落字号和间距常量。 */
data class AtlasSpacing(
    val page: androidx.compose.ui.unit.Dp,
    val section: androidx.compose.ui.unit.Dp,
    val card: androidx.compose.ui.unit.Dp,
    val item: androidx.compose.ui.unit.Dp,
    val control: androidx.compose.ui.unit.Dp,
)

data class AtlasTypography(
    val pageTitle: TextStyle,
    val sectionTitle: TextStyle,
    val itemTitle: TextStyle,
    val body: TextStyle,
    val secondary: TextStyle,
    val caption: TextStyle,
)

data class AtlasUiTokens(
    val spacing: AtlasSpacing,
    val typography: AtlasTypography,
    val contentMaxWidth: androidx.compose.ui.unit.Dp,
    val readingMaxWidth: androidx.compose.ui.unit.Dp,
) {
    companion object {
        fun forTheme(dark: Boolean): AtlasUiTokens = AtlasUiTokens(
            spacing = AtlasSpacing(
                page = 20.dp,
                section = 16.dp,
                card = 16.dp,
                item = 8.dp,
                control = 40.dp,
            ),
            typography = AtlasTypography(
                pageTitle = TextStyle(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
                sectionTitle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
                itemTitle = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.SansSerif),
                body = TextStyle(fontSize = 14.sp, lineHeight = 23.sp, fontFamily = FontFamily.SansSerif),
                secondary = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.SansSerif),
                caption = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
            ),
            contentMaxWidth = 1240.dp,
            readingMaxWidth = 1040.dp,
        )
    }
}

val LocalAtlasUiTokens = staticCompositionLocalOf { AtlasUiTokens.forTheme(dark = true) }

/** Markdown 内容排版风格：题库答案/闪卡/预览正文的基准字号与行距（设置中心「外观与阅读」可调）。 */
data class MarkdownContentStyle(val fontSizeSp: Int = 14, val lineHeightPercent: Int = 140)

/** 题库答案可覆盖阅读灰阶；其他 Markdown 页面继续使用主题原有语义色。 */
data class MarkdownReadingColors(
    val body: Color,
    val bold: Color,
    val boldWeight: FontWeight,
    val inlineCode: Color,
    val inlineCodeBackground: Color,
)

val LocalMarkdownReadingColors = staticCompositionLocalOf<MarkdownReadingColors?> { null }

val LocalMarkdownContentStyle = staticCompositionLocalOf { MarkdownContentStyle() }

@Composable
fun atlasUiTokens(): AtlasUiTokens = LocalAtlasUiTokens.current

internal enum class MarkdownTableAlign { Start, Center, End }

internal data class MarkdownTable(
    val headers: List<String>,
    val rows: List<List<String>>,
    val endExclusive: Int,
    val alignments: List<MarkdownTableAlign> = List(headers.size) { MarkdownTableAlign.Start },
)

private fun markdownTableCells(line: String): List<String> {
    val normalized = line.trim().removePrefix("|").removeSuffix("|")
    return normalized.split('|').map { it.trim() }
}

private fun isMarkdownTableSeparator(line: String): Boolean =
    markdownTableCells(line).size >= 2 && markdownTableCells(line).all { it.matches(Regex(":?-{3,}:?")) }

private fun parseMarkdownTableAlignment(sep: String): MarkdownTableAlign = when {
    sep.startsWith(":") && sep.endsWith(":") -> MarkdownTableAlign.Center
    sep.endsWith(":") -> MarkdownTableAlign.End
    else -> MarkdownTableAlign.Start
}

/** 判断单元格是否为纯单个行内代码片段（如 `` `int` ``、`` `out/soong/...` ``）；若是则返回代码原文，便于表格用无框等宽排印取代嵌套灰盒。 */
internal fun singleBacktickCodeCell(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.length < 3 || !trimmed.startsWith('`') || !trimmed.endsWith('`')) return null
    val inner = trimmed.substring(1, trimmed.length - 1)
    return if ('`' !in inner && inner.isNotBlank()) inner else null
}

private fun markdownCellVisualWidth(raw: String): Float {
    val pureCode = singleBacktickCodeCell(raw)
    if (pureCode != null) {
        var width = 3.5f
        for (c in pureCode) width += if (c.code > 0x2E80) 1.85f else 1.05f
        return width
    }
    val codeSpanCount = Regex("`[^`]+`").findAll(raw).count()
    val plain = raw
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace("**", "")
        .replace("`", "")
        .trim()
    var width = codeSpanCount * 3.5f
    for (c in plain) width += if (c.code > 0x2E80) 1.85f else 1.0f
    return width
}

/**
 * 按列内容自然最大视觉宽度分配比例（贴近浏览器 `table-layout: auto` 的观感）：
 * 既让 `(int, const char*, int, mode_t)` 这类稍长首列标识保持单行不折断，
 * 也通过单列上限（58）与最大/最小比上限（3.4:1）防止超长说明列把短列压扁。
 */
internal fun markdownTableColumnWeights(table: MarkdownTable): List<Float> {
    val count = table.headers.size
    if (count <= 0) return emptyList()
    val raw = List(count) { col ->
        val headerW = markdownCellVisualWidth(table.headers[col])
        val bodyMaxW = table.rows.maxOfOrNull { row ->
            markdownCellVisualWidth(row.getOrNull(col).orEmpty())
        } ?: 0f
        maxOf(headerW, bodyMaxW.coerceAtMost(58f)).coerceIn(9f, 58f)
    }
    val minRaw = raw.minOrNull() ?: 9f
    val maxAllowed = minRaw * 3.4f
    return raw.map { it.coerceAtMost(maxAllowed) }
}

internal fun parseMarkdownTable(lines: List<String>, start: Int): MarkdownTable? {
    if (start + 1 >= lines.size || !lines[start].contains('|') || !isMarkdownTableSeparator(lines[start + 1])) return null
    val headers = markdownTableCells(lines[start])
    if (headers.size < 2) return null
    val sepCells = markdownTableCells(lines[start + 1])
    val alignments = List(headers.size) { col ->
        sepCells.getOrNull(col)?.let(::parseMarkdownTableAlignment) ?: MarkdownTableAlign.Start
    }
    val rows = ArrayList<List<String>>()
    var index = start + 2
    while (index < lines.size && lines[index].contains('|') && lines[index].isNotBlank()) {
        rows += markdownTableCells(lines[index]).let { cells ->
            when {
                cells.size < headers.size -> cells + List(headers.size - cells.size) { "" }
                cells.size > headers.size -> cells.take(headers.size - 1) + cells.drop(headers.size - 1).joinToString(" | ")
                else -> cells
            }
        }
        index++
    }
    return MarkdownTable(headers, rows, index, alignments)
}

private fun ThemeSpec.toPalette(dark: Boolean) = AtlasPalette(
    isDark = dark,
    accent = accent, okGreen = okGreen, warnOrange = warnOrange,
    badRed = badRed, muted = muted, codeBg = codeBg,
    elevated = elevatedSurface(dark),
    inputBg = inputBg(dark),
    panel = panelSurface(),
    chrome = chromeSurface(dark),
    borderHairline = borderHairline(dark),
    borderDefault = borderDefault(dark),
    topHighlight = topHighlight(dark),
    scrim = scrimColor(dark),
    hover = hoverSurface(),
    selected = selectedSurface(),
    pressed = pressedSurface(),
    focus = infoColor(),
    info = infoColor(),
    borderStrong = borderStrong(),
    codeBlock = codeBlockSurface(),
    md = md(),
)

/**
 * 语义色入口：属性读取是 snapshot state 读取，在组合期间发生（含 renderInline 等
 * 组合期调用的普通函数），主题切换后相关作用域自动重组。
 */
object Theme {
    private val palette = mutableStateOf(AtlasThemes.DEFAULT.dark.toPalette(dark = true))

    val IsDark: Boolean get() = palette.value.isDark
    val Accent: Color get() = palette.value.accent
    val OkGreen: Color get() = palette.value.okGreen
    val WarnOrange: Color get() = palette.value.warnOrange
    val BadRed: Color get() = palette.value.badRed
    val Muted: Color get() = palette.value.muted
    val CodeBg: Color get() = palette.value.codeBg
    val Elevated: Color get() = palette.value.elevated
    val InputBg: Color get() = palette.value.inputBg
    val Panel: Color get() = palette.value.panel
    val Chrome: Color get() = palette.value.chrome
    val BorderHairline: Color get() = palette.value.borderHairline
    val BorderDefault: Color get() = palette.value.borderDefault
    val TopHighlight: Color get() = palette.value.topHighlight
    val Scrim: Color get() = palette.value.scrim
    val Hover: Color get() = palette.value.hover
    val Selected: Color get() = palette.value.selected
    val Pressed: Color get() = palette.value.pressed
    val Focus: Color get() = palette.value.focus
    val Info: Color get() = palette.value.info
    val BorderStrong: Color get() = palette.value.borderStrong
    val CodeBlock: Color get() = palette.value.codeBlock

    val MdH1: Color get() = palette.value.md.h1
    val MdH2: Color get() = palette.value.md.h2
    val MdH3: Color get() = palette.value.md.h3
    val MdBold: Color get() = palette.value.md.bold
    val MdLink: Color get() = palette.value.md.link
    /** 题库标签：从当前主题的次要文字向链接色轻微偏移，保留分类感而不抢题面。 */
    val Tag: Color get() = lerp(Muted, MdLink, 0.58f)
    val MdQuote: Color get() = palette.value.md.quote
    val MdInlineCode: Color get() = palette.value.md.inlineCode
    val MdInlineCodeBg: Color get() = palette.value.md.inlineCodeBg

    /** 由 [AtlasTheme] 在组合内容前及测试中调用，确保首帧与主题切换零延迟无闪色。 */
    fun apply(dark: Boolean, spec: ThemeSpec) {
        val next = spec.toPalette(dark)
        if (palette.value != next) palette.value = next
    }
}

/** 输入净化：只保留 `#` 与十六进制字符，统一大写，长度上限 9（`#AARRGGBB`）。 */
fun sanitizeHexInput(raw: String): String {
    val cleaned = raw.filter { it == '#' || it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
        .replace("#", "").uppercase()
    return if (cleaned.isEmpty()) "" else "#" + cleaned.take(8)
}

/**
 * `#RGB` / `#RRGGBB` / `#AARRGGBB` → Color；空串、格式非法或构造出的颜色无法解析色彩空间时返回 null，
 * 由调用方回退默认。这里多一道 `colorSpace` 校验：拼错内部布局的 Color 在绘制时才炸
 * （`getColorSpace` 抛 `ArrayIndexOutOfBoundsException`）并崩掉整个界面，而本函数读的是持久化输入，
 * 必须在返回前就挡掉。
 */
fun parseHexColor(raw: String): Color? {
    val c = raw.colorOrNull() ?: return null
    return if (runCatching { c.colorSpace }.isSuccess) c else null
}

private fun String.colorOrNull(): Color? {
    val hex = trim().removePrefix("#")
    if (!hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
    return when (hex.length) {
        3 -> {
            val r = hex[0].digitToInt(16).toLong() * 17
            val g = hex[1].digitToInt(16).toLong() * 17
            val b = hex[2].digitToInt(16).toLong() * 17
            Color(0xFF000000L or (r shl 16) or (g shl 8) or b)
        }
        6 -> Color(0xFF000000L or (hex.toLongOrNull(16) ?: return null))
        8 -> Color(hex.toLongOrNull(16) ?: return null)
        else -> null
    }
}

private val AtlasMaterialShapes = androidx.compose.material3.Shapes(
    extraSmall = RoundedCornerShape(5.dp),
    small = RoundedCornerShape(7.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

private val AtlasMaterialTypography = androidx.compose.material3.Typography(
    headlineSmall = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleLarge = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun AtlasTheme(
    dark: Boolean,
    fontScale: Float = 1f,
    spec: ThemeSpec = AtlasThemes.specOf(AtlasThemes.DEFAULT.name, dark),
    content: @Composable () -> Unit,
) {
    val baseDensity = LocalDensity.current
    // 11–20sp 全局字号换算的 fontScale（11/14≈0.79）；夹宽放宽到 0.75–1.5 避免低端被夹掉
    val safeFontScale = fontScale.coerceIn(0.75f, 1.5f)
    // 在 content() 组合前同步生效，避免浅色模式首帧或切换皮肤时出现一帧旧色闪烁。
    remember(dark, spec) { Theme.apply(dark, spec); Unit }
    SideEffect { Theme.apply(dark, spec) }
    CompositionLocalProvider(
        LocalDensity provides androidx.compose.ui.unit.Density(baseDensity.density, safeFontScale),
        LocalAtlasUiTokens provides AtlasUiTokens.forTheme(dark),
    ) {
        MaterialTheme(
            colorScheme = spec.toMaterialScheme(dark),
            shapes = AtlasMaterialShapes,
            typography = AtlasMaterialTypography,
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = spec.background,
                contentColor = spec.onSurface,
            ) { content() }
        }
    }
}

@Composable
fun VDivider(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(1.dp).background(Theme.BorderHairline))

@Composable
fun HDivider(modifier: Modifier = Modifier) =
    Box(modifier.width(1.dp).fillMaxHeight().background(Theme.BorderHairline))

@Composable
fun AtlasPanel(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(10.dp),
    content: @Composable () -> Unit,
) {
    val topHighlight = Theme.TopHighlight
    Surface(
        modifier = modifier,
        shape = shape,
        color = color,
        border = BorderStroke(1.dp, Theme.BorderDefault),
        shadowElevation = if (Theme.IsDark) 0.dp else 1.5.dp,
    ) {
        Box(
            Modifier.drawBehind {
                if (topHighlight.alpha > 0f) {
                    val inset = 10.dp.toPx().coerceAtMost(size.width * 0.25f)
                    drawLine(
                        color = topHighlight,
                        start = Offset(inset, 1f),
                        end = Offset(size.width - inset, 1f),
                        strokeWidth = 1f,
                    )
                }
            },
        ) {
            content()
        }
    }
}

@Composable
fun StatusChip(text: String, color: Color = Theme.Accent) {
    AtlasBadge(text = text, color = color)
}

/** 统一输入框配色：中性微凹底色 + 克制边框，聚焦时高亮 Theme.Focus。 */
@Composable
fun atlasOutlinedTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Theme.InputBg,
    unfocusedContainerColor = Theme.InputBg,
    disabledContainerColor = Theme.InputBg.copy(alpha = 0.6f),
    focusedBorderColor = Theme.Focus.copy(alpha = 0.85f),
    unfocusedBorderColor = Theme.BorderDefault,
    cursorColor = Theme.Accent,
)

/** 统一危险操作确认按钮：低饱和红底 + Theme.BadRed 文字，避免红字配强调蓝底。 */
@Composable
fun AtlasDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    AtlasButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        variant = AtlasButtonVariant.Danger,
        enabled = enabled,
    )
}

/** 通用筛选/切换胶囊：统一微圆角、悬停平滑过渡、选中强调与手型光标。 */
@Composable
fun AtlasSelectChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)
    val bg by androidx.compose.animation.animateColorAsState(
        when {
            selected -> Theme.Selected
            hovered -> Theme.Hover
            else -> Color.Transparent
        },
        animationSpec = androidx.compose.animation.core.tween(120),
    )
    val borderColor by androidx.compose.animation.animateColorAsState(
        when {
            selected -> Theme.Accent.copy(alpha = 0.48f)
            hovered -> Theme.BorderDefault
            else -> Theme.BorderHairline
        },
        animationSpec = androidx.compose.animation.core.tween(120),
    )
    val textColor by androidx.compose.animation.animateColorAsState(
        if (selected) Theme.Accent else if (hovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
        animationSpec = androidx.compose.animation.core.tween(120),
    )
    Surface(
        modifier = modifier
            .height(28.dp)
            .clip(shape)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        shape = shape,
        color = bg,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (dotColor != null) {
                Box(
                    Modifier.size(6.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                label,
                style = AtlasOpticalTextStyle.copy(
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = textColor,
                ),
                maxLines = 1,
            )
        }
    }
}

/** 代码块语言标识：作为代码块的顶部栏展示，不与正文争夺胶囊徽标的视觉层级。 */
@Composable
private fun CodeLanguageLabel(text: String) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .background(Theme.MdInlineCodeBg.copy(alpha = 0.20f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(2.dp).height(12.dp)
                    .background(Theme.Accent.copy(alpha = 0.75f), RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.width(9.dp))
            Text(
                text.uppercase(),
                color = Theme.MdQuote,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)),
        )
    }
}

/**
 * 行内标记：**粗体**、`代码`、[文本](url) 渲染为带样式文本（链接仅展示）。
 *
 * 代码保留为普通文字，以便排版器正常换行；圆角底色在排版完成后逐行绘制。
 */
fun renderInline(
    text: String,
    codeFontSize: TextUnit = TextUnit.Unspecified,
    readingColors: MarkdownReadingColors? = null,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val s = text
    while (i < s.length) {
        when {
            s.startsWith("**", i) -> {
                val end = s.indexOf("**", i + 2)
                if (end > 0) {
                    append(s.substring(i + 2, end)); addStyle(
                        SpanStyle(
                            fontWeight = readingColors?.boldWeight ?: FontWeight.ExtraBold,
                            color = readingColors?.bold ?: Theme.MdBold,
                        ),
                        length - (end - i - 2),
                        length,
                    )
                    i = end + 2
                } else { append(s[i]); i++ }
            }
            s[i] == '`' -> {
                val end = s.indexOf('`', i + 1)
                if (end > 0) {
                    val code = s.substring(i + 1, end)
                    if (code.isNotEmpty()) {
                        append(MD_INLINE_CODE_GAP)
                        val start = length
                        append(code)
                        addStyle(
                            SpanStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = codeFontSize,
                                color = readingColors?.inlineCode ?: Theme.MdInlineCode,
                            ),
                            start,
                            length,
                        )
                        addStringAnnotation(MD_INLINE_CODE_TAG, code, start, length)
                        append(MD_INLINE_CODE_GAP)
                    }
                    i = end + 1
                } else { append(s[i]); i++ }
            }
            s[i] == '[' -> {
                val close = s.indexOf(']', i + 1)
                if (close > 0 && close + 1 < s.length && s[close + 1] == '(') {
                    val urlEnd = s.indexOf(')', close + 2)
                    if (urlEnd > 0) {
                        append(s.substring(i + 1, close))
                        addStyle(SpanStyle(color = Theme.MdLink), length - (close - i - 1), length)
                        i = urlEnd + 1
                    } else { append(s[i]); i++ }
                } else { append(s[i]); i++ }
            }
            s[i] == '<' -> {
                val skip = MarkdownHtml.inlineInvisibleLength(s, i)
                if (skip > 0) i += skip else { append(s[i]); i++ }
            }
            else -> { append(s[i]); i++ }
        }
    }
}

private const val MD_INLINE_CODE_TAG = "md-inline-code"
private const val MD_INLINE_CODE_GAP = "\u202F\u202F\u202F"

private val markdownBulletPattern = Regex("^\\s*[-*] ")
private val markdownNumberedPattern = Regex("^\\s*([0-9]+)(?:[.]\\s+|[、)]\\s*)(.+)$")
private val markdownTaskPattern = Regex("^\\s*[-*] \\[([ xX])\\] (.+)$")
private val markdownImageLine = Regex("^!\\[([^]]*)]\\(([^)]+)\\)$")

private fun isMarkdownListItem(line: String): Boolean =
    markdownNumberedPattern.containsMatchIn(line) ||
        markdownTaskPattern.containsMatchIn(line) ||
        markdownBulletPattern.containsMatchIn(line)

@Composable
internal fun MarkdownImageBlock(
    file: File,
    description: String,
    modifier: Modifier = Modifier,
    markdownReference: String? = null,
    onImageCopied: ((Boolean) -> Unit)? = null,
    onImageDeleted: ((String) -> Unit)? = null,
    enablePreview: Boolean = false,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, file.absolutePath) {
        value = withContext(Dispatchers.IO) { if (file.isFile) Platform.loadImage(file) else null }
    }
    val renderedBitmap = bitmap
    var contextMenuExpanded by remember(file.absolutePath) { mutableStateOf(false) }
    var confirmDelete by remember(file.absolutePath) { mutableStateOf(false) }
    var pendingImageDeletion by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var imageWindowPosition by remember(file.absolutePath) { mutableStateOf(Offset.Zero) }
    var contextMenuPosition by remember(file.absolutePath) { mutableStateOf(IntOffset.Zero) }
    var previewState by remember(file.absolutePath) { mutableStateOf(ImagePreviewState.Closed) }
    val cursorGapPx = with(LocalDensity.current) { 4.dp.roundToPx() }
    LaunchedEffect(pendingImageDeletion) {
        val reference = pendingImageDeletion ?: return@LaunchedEffect
        // Let the Popup detach from its separate window before deleting the image node from
        // the document. Updating both hierarchies during the menu click can throw on desktop.
        withFrameNanos { }
        onImageDeleted?.invoke(reference)
        pendingImageDeletion = null
    }
    if (renderedBitmap == null) {
        Text(
            "图片无法显示：$description",
            modifier = modifier.padding(vertical = 6.dp),
            color = Theme.Muted,
            fontSize = 12.sp,
        )
    } else {
        Box(modifier) {
            Image(
                bitmap = renderedBitmap,
                contentDescription = description,
                modifier = Modifier.fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (enablePreview) {
                            Modifier.pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() },
                                ) { previewState = reduceImagePreviewState(previewState, ImagePreviewEvent.ImageClicked) }
                        } else Modifier
                    )
                    .onGloballyPositioned { imageWindowPosition = it.positionInWindow() }
                    .pointerInput(file.absolutePath, onImageDeleted) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                    event.changes.firstOrNull()?.position?.let { localPosition ->
                                        contextMenuPosition = IntOffset(
                                            (imageWindowPosition.x + localPosition.x).roundToInt(),
                                            (imageWindowPosition.y + localPosition.y).roundToInt(),
                                        )
                                    }
                                    confirmDelete = false
                                    contextMenuExpanded = true
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    },
                contentScale = ContentScale.Fit,
            )
            DisableSelection {
                if ((onImageCopied != null || onImageDeleted != null) && contextMenuExpanded) {
                    Popup(
                        popupPositionProvider = CursorPopupPositionProvider(contextMenuPosition, cursorGapPx),
                        onDismissRequest = {
                            contextMenuExpanded = false
                            confirmDelete = false
                        },
                        properties = PopupProperties(focusable = true),
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = Theme.Elevated,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)),
                            shadowElevation = 8.dp,
                        ) {
                            // DropdownMenuItem uses fillMaxWidth; cap the Popup content so it cannot
                            // inherit the full window width from Popup's loose constraints.
                            Column(Modifier.width(176.dp).padding(vertical = 4.dp)) {
                                if (confirmDelete && onImageDeleted != null && markdownReference != null) {
                                    Text(
                                        "确认删除这张图片？",
                                        Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                        color = Theme.Muted,
                                        fontSize = 12.sp,
                                    )
                                    ImageContextMenuRow("确认删除", color = Theme.BadRed) {
                                        contextMenuExpanded = false
                                        confirmDelete = false
                                        pendingImageDeletion = markdownReference
                                    }
                                    ImageContextMenuRow("取消") { confirmDelete = false }
                                } else {
                                    ImageContextMenuRow("复制图片") {
                                        contextMenuExpanded = false
                                        onImageCopied?.invoke(Platform.setClipboardImage(file))
                                    }
                                    if (onImageDeleted != null && markdownReference != null) {
                                        ImageContextMenuRow("删除图片", color = Theme.BadRed) { confirmDelete = true }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (enablePreview && previewState == ImagePreviewState.Open) {
                Dialog(
                    onDismissRequest = {
                        previewState = reduceImagePreviewState(previewState, ImagePreviewEvent.EscapePressed)
                    },
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        dismissOnBackPress = true,
                        dismissOnClickOutside = true,
                    ),
                ) {
                    val noIndication = remember { MutableInteractionSource() }
                    BoxWithConstraints(
                        Modifier.fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
                            .clickable(indication = null, interactionSource = noIndication) {
                                previewState = reduceImagePreviewState(previewState, ImagePreviewEvent.OverlayDismissed)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        val previewSize = with(LocalDensity.current) {
                            fitImagePreviewSize(
                                renderedBitmap.width,
                                renderedBitmap.height,
                                (maxWidth * 0.94f).roundToPx(),
                                (maxHeight * 0.94f).roundToPx(),
                            )
                        }
                        val previewWidthDp = with(LocalDensity.current) { previewSize.width / density }
                        val previewHeightDp = with(LocalDensity.current) { previewSize.height / density }
                        Image(
                            bitmap = renderedBitmap,
                            contentDescription = description,
                            modifier = Modifier.size(previewWidthDp.dp, previewHeightDp.dp)
                                .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) {},
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
            }
        }
    }
}

private class CursorPopupPositionProvider(
    private val cursor: IntOffset,
    private val gap: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val right = cursor.x + gap
        val bottom = cursor.y + gap
        val left = if (right + popupContentSize.width <= windowSize.width) right else cursor.x - gap - popupContentSize.width
        val top = if (bottom + popupContentSize.height <= windowSize.height) bottom else cursor.y - gap - popupContentSize.height
        return IntOffset(
            left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            top.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

/** 列表项之间的单个源码空行不额外占一整行视觉间距，层级距离由列表项自身控制。 */
private fun isListSeparatorBlank(lines: List<String>, index: Int, followingLine: String? = null): Boolean =
    lines[index].isBlank() &&
        lines.getOrNull(index - 1)?.let(::isMarkdownListItem) == true &&
        (lines.getOrNull(index + 1) ?: followingLine)?.let(::isMarkdownListItem) == true

/** 列表层级栈条目：indent 为源码缩进列；counter 给子级有序列表提供 a/b/c 计数。 */
private class MdListLevel(val indent: Int, var counter: Int)

/** 记录同一缩进层的列表组是否包含更深缩进的子列表。 */
private class MdListGroup(val indent: Int, var hasNestedList: Boolean = false)

private fun markdownListGroups(lines: List<String>): Map<Int, MdListGroup> {
    val groupsByLine = mutableMapOf<Int, MdListGroup>()
    val stack = mutableListOf<MdListGroup>()
    lines.forEachIndexed { index, line ->
        val indent = line.takeWhile { it == ' ' }.length
        if (isMarkdownListItem(line)) {
            while (stack.isNotEmpty() && stack.last().indent > indent) stack.removeAt(stack.lastIndex)
            val parent = stack.lastOrNull()
            val group = if (parent?.indent == indent) {
                parent
            } else {
                if (parent != null && parent.indent < indent) parent.hasNestedList = true
                MdListGroup(indent).also { stack.add(it) }
            }
            groupsByLine[index] = group
        } else if (line.isNotBlank()) {
            while (stack.isNotEmpty() && stack.last().indent >= indent) stack.removeAt(stack.lastIndex)
        }
    }
    return groupsByLine
}

/** 嵌套有序列表的字母标记：1→a.、2→b.，26 之后进位为 aa.、ab.。 */
private fun mdOrderedLetterMarker(n: Int): String {
    var x = n.coerceAtLeast(1)
    var letters = ""
    while (x > 0) {
        x -= 1
        letters = ('a' + (x % 26)) + letters
        x /= 26
    }
    return "$letters."
}

/** 三级及更深有序列表的小写罗马数字标记：1→i.、2→ii.、9→ix.、10→x.。 */
private fun mdOrderedRomanMarker(n: Int): String {
    var x = n.coerceAtLeast(1)
    val sb = StringBuilder()
    for ((value, symbol) in listOf(
        1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc",
        50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i",
    )) {
        while (x >= value) {
            sb.append(symbol)
            x -= value
        }
    }
    return "$sb."
}

// 保留旧宽度估算器供历史宽度约束检查；实际渲染不再使用原子占位符。
private const val MD_CHIP_ASCII_EM = 0.62f
private const val MD_CHIP_CJK_EM = 1.1f

internal fun mdChipWidthSp(code: String, chipFontSize: TextUnit): TextUnit =
    (code.sumOf { c -> (if (c.code > 0x2E80) MD_CHIP_CJK_EM else MD_CHIP_ASCII_EM).toDouble() }.toFloat()
        * chipFontSize.value + 14f).sp

/** 所有行内文字共用的渲染入口；代码以文字参与换行，圆角底色按实际行片段绘制。 */
@Composable
private fun MdInlineText(
    raw: String,
    lineIndex: Int,
    dirtyLines: Set<Int>,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    color: Color = Color.Unspecified,
) {
    val markdownStyle = style.copy(letterSpacing = 0.2.sp)
    val readingColors = LocalMarkdownReadingColors.current
    val fontSize = style.fontSize.takeIf { it != TextUnit.Unspecified } ?: LocalMarkdownContentStyle.current.fontSizeSp.sp
    val chipFont = fontSize * 0.92f
    val annotated = remember(raw, chipFont, readingColors, Theme.MdBold, Theme.MdLink, Theme.MdInlineCode) {
        renderInline(raw, chipFont, readingColors)
    }
    val displayed = colorIfDirty(annotated, lineIndex, dirtyLines)
    val codeRanges = displayed.getStringAnnotations(MD_INLINE_CODE_TAG, 0, displayed.length)
    if (codeRanges.isEmpty()) {
        Text(displayed, modifier = modifier, style = markdownStyle, color = color)
        return
    }
    val density = LocalDensity.current
    val layoutState = remember(displayed) { mutableStateOf<TextLayoutResult?>(null) }
    val codeBackground = readingColors?.inlineCodeBackground ?: Theme.MdInlineCodeBg
    Text(
        displayed,
        modifier = modifier.drawBehind {
            val layout = layoutState.value ?: return@drawBehind
            val horizontalInset = with(density) { 6.dp.toPx() }
            val chipFontPx = with(density) { chipFont.toPx() }
            val chipVerticalPadding = with(density) { 3.dp.toPx() }
            val lineEdgeInset = with(density) { 1.dp.toPx() }
            val radius = with(density) { 4.dp.toPx() }
            codeRanges.forEach { range ->
                val firstLine = layout.getLineForOffset(range.start)
                val lastLine = layout.getLineForOffset(range.end - 1)
                for (line in firstLine..lastLine) {
                    val start = maxOf(range.start, layout.getLineStart(line))
                    val end = minOf(range.end, layout.getLineEnd(line, visibleEnd = true))
                    if (start >= end) continue
                    val firstGlyph = layout.getBoundingBox(start)
                    val lastGlyph = layout.getBoundingBox(end - 1)
                    val left = firstGlyph.left - horizontalInset
                    val right = lastGlyph.right + horizontalInset
                    // 字符框的高度会随换行后的字体 run / 行距分配变化，只用它求水平边界。
                    // 背景围绕代码字号的 em 盒绘制：基线以上 0.7em、以下 0.3em，
                    // 再加上下相同的 padding，避免背景上沿显得比下沿更空。
                    val lineTop = layout.getLineTop(line).toFloat()
                    val lineBottom = layout.getLineBottom(line).toFloat()
                    val availableHeight = (lineBottom - lineTop - 2 * lineEdgeInset).coerceAtLeast(1f)
                    val baseline = layout.getLineBaseline(line)
                    val pillHeight = minOf(chipFontPx + 2 * chipVerticalPadding, availableHeight)
                    val emCenter = baseline - chipFontPx * 0.2f
                    val top = (emCenter - pillHeight / 2f).coerceIn(
                        lineTop + lineEdgeInset,
                        lineBottom - lineEdgeInset - pillHeight,
                    )
                    val bottom = top + pillHeight
                    if (right > left && bottom > top) {
                        drawRoundRect(
                            color = codeBackground,
                            topLeft = Offset(left, top),
                            size = Size(right - left, bottom - top),
                            cornerRadius = CornerRadius(radius, radius),
                        )
                    }
                }
            }
        },
        // 明确让首行与续行采用同一种行高余量分配；否则即使背景等高，
        // 默认首行裁切仍会让代码字形到药丸顶部的距离不同。
        style = markdownStyle.copy(lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None,
        )),
        color = color,
        onTextLayout = { layoutState.value = it },
    )
}

/** 答案 diff 行着色：相对 git HEAD 变化的行整行文字标橙（追加在内联样式之上） */
private fun colorIfDirty(annotated: AnnotatedString, lineIndex: Int, dirtyLines: Set<Int>): AnnotatedString =
    if (lineIndex in dirtyLines) {
        buildAnnotatedString {
            append(annotated)
            addStyle(SpanStyle(color = Theme.WarnOrange.copy(alpha = 0.72f)), 0, length)
        }
    } else annotated

/**
 * 轻量 markdown 渲染（v1 内置实现，ADR：替代 mikepenz 库以零依赖——支持标题/列表/引用/
 * 代码块/分隔线/行内标记；复杂 GFM 交给「用系统编辑器打开」）。
 * [dirtyLines]：需要高亮的行下标（md.lines() 坐标），题库 git 改动行内着色用。
 * 超过 [MD_STREAM_LINE_THRESHOLD] 行的长文走分块渐进渲染：首帧只组合开头几块，其余逐帧续挂。
 * 题库答案内联在 LazyColumn item 里（高度无界）无法做 Lazy 虚拟化，一次性整篇合成会阻塞 UI 数秒。
 */
@Composable
fun MarkdownText(
    md: String,
    modifier: Modifier = Modifier,
    dirtyLines: Set<Int> = emptySet(),
    maxWidth: Dp = Dp.Unspecified,
    imageBaseDirectory: File? = null,
    onImageCopied: ((Boolean) -> Unit)? = null,
    onImageDeleted: ((String) -> Unit)? = null,
    enableImagePreview: Boolean = false,
) =
    SelectionContainer {
        if (remember(md) { md.count { it == '\n' } + 1 } > MD_STREAM_LINE_THRESHOLD) {
            StreamedMarkdownText(
                remember(md) { markdownBlocks(md) }, modifier, dirtyLines, maxWidth, imageBaseDirectory,
                onImageCopied, onImageDeleted, enableImagePreview,
            )
        } else {
            ReaderMarkdownText(
                md, modifier, dirtyLines, maxWidth = maxWidth, imageBaseDirectory = imageBaseDirectory,
                onImageCopied = onImageCopied, onImageDeleted = onImageDeleted,
                enableImagePreview = enableImagePreview,
            )
        }
    }

/** 长文渐进渲染阈值：超过该行数的 markdown 分块续挂 */
private const val MD_STREAM_LINE_THRESHOLD = 60

/** 首帧至少立即呈现的行数，其余每帧续挂一块 */
private const val MD_STREAM_FIRST_LINES = 20

/** markdown 分块：块文本 + 块首行在原文中的行号（脏行高亮的坐标换算用） */
private class MdBlock(val text: String, val startLine: Int, val followingLine: String?)

/** 首帧立即组合的块数：按块累加行数，凑满 [MD_STREAM_FIRST_LINES] 行即止（至少一块） */
private fun mdStreamFirstBlocks(blocks: List<MdBlock>): Int {
    var lines = 0
    for ((count, block) in blocks.withIndex()) {
        lines += block.text.count { it == '\n' } + 1
        if (lines >= MD_STREAM_FIRST_LINES) return count + 1
    }
    return blocks.size
}

/** 长答案渐进渲染：点击展开瞬间只合成开头几块，后续块逐帧续挂，组合成本摊开、UI 保持可交互。 */
@Composable
private fun StreamedMarkdownText(
    blocks: List<MdBlock>,
    modifier: Modifier = Modifier,
    dirtyLines: Set<Int> = emptySet(),
    maxWidth: Dp = Dp.Unspecified,
    imageBaseDirectory: File? = null,
    onImageCopied: ((Boolean) -> Unit)? = null,
    onImageDeleted: ((String) -> Unit)? = null,
    enableImagePreview: Boolean = false,
) {
    val visibleBlocks = remember(blocks) { mutableIntStateOf(mdStreamFirstBlocks(blocks)) }
    LaunchedEffect(blocks) {
        while (visibleBlocks.intValue < blocks.size) {
            withFrameNanos { }
            visibleBlocks.intValue++
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        for (block in blocks.subList(0, visibleBlocks.intValue)) {
            Box(Modifier.fillMaxWidth()) {
                ReaderMarkdownText(
                    block.text,
                    Modifier.fillMaxWidth().align(Alignment.CenterStart),
                    dirtyLines,
                    maxWidth,
                    lineOffset = block.startLine,
                    followingLine = block.followingLine,
                    imageBaseDirectory = imageBaseDirectory,
                    onImageCopied = onImageCopied,
                    onImageDeleted = onImageDeleted,
                    enableImagePreview = enableImagePreview,
                )
            }
        }
    }
}

@Composable
private fun ReaderMarkdownText(
    md: String,
    modifier: Modifier = Modifier,
    dirtyLines: Set<Int> = emptySet(),
    maxWidth: Dp = Dp.Unspecified,
    lineOffset: Int = 0,
    followingLine: String? = null,
    imageBaseDirectory: File? = null,
    onImageCopied: ((Boolean) -> Unit)? = null,
    onImageDeleted: ((String) -> Unit)? = null,
    enableImagePreview: Boolean = false,
) {
    val ui = atlasUiTokens()
    val compactReading = Platform.windowWidthDp() < 600.dp
    val readingColors = LocalMarkdownReadingColors.current
    // 渐进渲染按块调用时传 [lineOffset]：把原文坐标的脏行集合平移成块内局部坐标
    val answerDirty = remember(dirtyLines, lineOffset) {
        if (lineOffset == 0) dirtyLines else dirtyLines.mapTo(mutableSetOf()) { it - lineOffset }
    }
    // 题库答案可传更窄的行宽（长行是阅读疲劳的主因之一）；不指定时沿用阅读宽
    val effectiveMax = if (maxWidth != Dp.Unspecified && maxWidth < ui.readingMaxWidth) maxWidth else ui.readingMaxWidth
    // 列表靠标记和缩进表达层级：子级字母/罗马数字也需有足够明度与字重，
    // 否则在长答案里会与普通续段落混在一起；正文仍由 Markdown 自身的 **强调** 决定字重。
    val markerBase = MaterialTheme.colorScheme.onSurface
    fun markerColor(depth: Int) = markerBase.copy(alpha = when (depth) {
        0 -> 0.78f
        1 -> 0.72f
        else -> 0.66f
    })
    val guideColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    // 内容字号与行距（设置中心可调）：标题/正文/代码的 sp 值按基准等比缩放，140% 行距 = 内置默认
    val mdStyle = LocalMarkdownContentStyle.current
    val fontK = mdStyle.fontSizeSp / 14f
    val lineK = fontK * mdStyle.lineHeightPercent / 140f
    fun mdSp(v: Int) = (v * fontK).sp
    fun mdLh(v: Int) = (v * lineK).sp
    // 默认阅读正文略低于全局 onSurface；题库答案可单独覆盖，保留其它页面原色阶。
    val contentColor = readingColors?.body ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.93f)
    val codeTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f)
    val bodyStyle = ui.typography.body.copy(
        fontSize = mdSp(14),
        lineHeight = mdLh(23),
        letterSpacing = 0.2.sp,
        color = contentColor,
    )
    val lines = md.lines()
    val hiddenLines = remember(lines) { MarkdownHtml.hiddenLineMask(lines) }
    val listGroups = remember(lines) { markdownListGroups(lines) }
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().align(Alignment.CenterStart),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            var i = 0
            val listStack = mutableListOf<MdListLevel>()
            while (i < lines.size) {
                if (hiddenLines[i]) {
                    i++
                    continue
                }
                val line = lines[i]
                if (isListSeparatorBlank(lines, i, followingLine)) {
                    i++
                    continue
                }
                val sourceIndent = line.takeWhile { it == ' ' }.length
                val numbered = markdownNumberedPattern.find(line)
                val task = markdownTaskPattern.find(line)
                val bullet = markdownBulletPattern.containsMatchIn(line)
                val isListItem = numbered != null || task != null || bullet
                var sameLevelSibling = false
                if (isListItem) {
                    while (listStack.isNotEmpty() && listStack.last().indent > sourceIndent) listStack.removeAt(listStack.lastIndex)
                    val top = listStack.lastOrNull()
                    if (top != null && top.indent == sourceIndent) {
                        sameLevelSibling = true
                        if (numbered != null) top.counter++
                    } else {
                        listStack += MdListLevel(sourceIndent, if (numbered != null) 1 else 0)
                    }
                } else if (line.isNotBlank()) {
                    while (listStack.isNotEmpty() && listStack.last().indent >= sourceIndent) listStack.removeAt(listStack.lastIndex)
                }
                val continuation = !isListItem && listStack.isNotEmpty() && sourceIndent > listStack.last().indent
                val visualDepth = when {
                    isListItem -> listStack.size - 1
                    continuation -> listStack.size
                    else -> 0
                }
                val renderedLine = if (continuation) line.drop(minOf(sourceIndent, listStack.last().indent + 4)) else line
                val isImageLine = imageBaseDirectory != null && markdownImageLine.matches(renderedLine.trim())
                // 每级缩进 20dp = 标记列 14dp + 标记与正文间距 6dp：续行/代码块用 (depth+1)*20，
                // 恰与列表项正文起点对齐；标记在列内左对齐——序号字母列笔直（右对齐会让字母随
                // 字形宽度左右浮动），与正文间距 = 20dp − 字形宽，随标记类型略有差异。
                // 嵌套层级画缩进参考线：落在该级标记列左侧 4dp（级数×20−4dp，避开左对齐字形，
                // 也避开上一级最宽标记），向下延伸 7dp 桥接块间距实现跨行连续；段落打断处自然断开。
                // 顶层列表保留组间留白；无子列表的有序同级项收紧，含子列表时
                // 保留原来的层级节奏。二级条目稍松，三级及更深沿用基础块距。
                val guideLevels = when {
                    isListItem -> visualDepth
                    continuation -> visualDepth - 1
                    else -> 0
                }
                val listTopSpacing = when {
                    !isListItem -> 0.dp
                    numbered != null && sameLevelSibling && listGroups[i]?.hasNestedList == false -> when {
                        visualDepth == 0 -> 4.dp
                        visualDepth == 1 && lines.getOrNull(i - 1)?.isBlank() != true -> 2.dp
                        else -> 0.dp
                    }
                    visualDepth == 0 -> 8.dp
                    !sameLevelSibling -> 0.dp
                    lines.getOrNull(i - 1)?.isBlank() == true -> 0.dp
                    visualDepth == 1 -> 4.dp
                    else -> 0.dp
                }
                Box(
                    (if (isImageLine) Modifier.fillMaxWidth() else Modifier.widthIn(max = effectiveMax).fillMaxWidth())
                        .drawBehind {
                            for (level in 1..guideLevels) {
                                val x = (level * 20 - 4).dp.toPx()
                                drawLine(
                                    color = guideColor,
                                    start = Offset(x, 0f),
                                    end = Offset(x, size.height + 7.dp.toPx()),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            }
                        }
                        .padding(top = listTopSpacing, bottom = if (isListItem && visualDepth == 0) 2.dp else 0.dp),
                ) {
                Box(Modifier.fillMaxWidth().padding(start = (visualDepth * 20).dp)) {
                when {
                parseMarkdownTable(lines, i)?.let { table ->
                    ReaderMarkdownTableView(table)
                    i = table.endExclusive - 1
                    true
                } == true -> Unit
                imageBaseDirectory != null && isImageLine -> {
                    val imageLink = markdownImageLine.matchEntire(renderedLine.trim())!!
                    val decodedPath = imageLink.groupValues[2].split('/').joinToString(File.separator) {
                        URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8)
                    }
                    MarkdownImageBlock(
                        file = File(imageBaseDirectory, decodedPath).canonicalFile,
                        description = imageLink.groupValues[1].ifBlank { "题目图片" },
                        modifier = Modifier.fillMaxWidth(),
                        markdownReference = renderedLine.trim(),
                        onImageCopied = onImageCopied,
                        onImageDeleted = onImageDeleted,
                        enablePreview = enableImagePreview,
                    )
                }
                line.trimStart().startsWith("```") -> {
                    val lang = line.trimStart().removePrefix("```").trim()
                    val buf = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                        val codeLine = lines[i]
                        buf.add(codeLine.drop(minOf(sourceIndent, codeLine.takeWhile { it == ' ' }.length)))
                        i++
                    }
                    if (lang.equals("mermaid", true) || (lang.isBlank() && buf.firstOrNull()?.trimStart()?.startsWith("flowchart") == true)) {
                        MermaidFlowchartView(buf)
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            color = Theme.CodeBlock,
                            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                            tonalElevation = 0.dp,
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                if (lang.isNotBlank()) CodeLanguageLabel(lang)
                                Column(
                                    Modifier.fillMaxWidth()
                                        .then(if (compactReading) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                                        .padding(horizontal = 16.dp, vertical = 15.dp),
                                ) {
                                    // 注释弱化：识别不了的语言不着色，行为与无高亮时一致
                                    val commentColor = codeTextColor.copy(alpha = codeTextColor.alpha * CODE_COMMENT_DIM_ALPHA)
                                    highlightCodeComments(buf, lang, commentColor).forEach { code ->
                                        Text(
                                            code,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = mdSp(if (compactReading) 12 else 13),
                                            lineHeight = mdLh(20),
                                            letterSpacing = 0.5.sp,
                                            softWrap = compactReading,
                                            color = codeTextColor,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                renderedLine.startsWith("### ") -> MdInlineText(
                    renderedLine.removePrefix("### "), i, answerDirty,
                    modifier = Modifier.padding(top = 7.dp),
                    style = ui.typography.itemTitle.copy(fontSize = mdSp(16), lineHeight = mdLh(24)), color = Theme.MdH3,
                )
                renderedLine.startsWith("## ") -> MdInlineText(
                    renderedLine.removePrefix("## "), i, answerDirty,
                    modifier = Modifier.padding(top = 10.dp),
                    style = ui.typography.sectionTitle.copy(fontSize = mdSp(19), lineHeight = mdLh(28)), color = Theme.MdH2,
                )
                renderedLine.startsWith("# ") -> MdInlineText(
                    renderedLine.removePrefix("# "), i, answerDirty,
                    modifier = Modifier.padding(top = 12.dp),
                    style = ui.typography.pageTitle.copy(fontSize = mdSp(25), lineHeight = mdLh(34)), color = Theme.MdH1,
                )
                renderedLine.startsWith("> ") -> Row(
                    Modifier.fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .background(Theme.MdQuote.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    Box(Modifier.width(2.dp).fillMaxHeight().background(Theme.MdQuote.copy(alpha = 0.75f), RoundedCornerShape(2.dp)))
                    MdInlineText(
                        renderedLine.removePrefix("> "), i, answerDirty,
                        modifier = Modifier.padding(start = 12.dp).fillMaxWidth(),
                        style = TextStyle(fontSize = mdSp(15), lineHeight = mdLh(25)),
                        color = Theme.MdQuote,
                    )
                }
                renderedLine.trim() == "---" -> VDivider()
                task != null -> {
                    val checked = task.groupValues[1].equals("x", ignoreCase = true)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.Top) {
                        Surface(
                            Modifier.padding(top = 2.dp).size(17.dp),
                            shape = RoundedCornerShape(4.dp),
                            color = if (checked) Theme.OkGreen.copy(alpha = 0.18f) else Theme.InputBg,
                            border = androidx.compose.foundation.BorderStroke(1.dp, if (checked) Theme.OkGreen else Theme.BorderStrong.copy(alpha = 0.7f)),
                        ) {
                            Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Text(if (checked) "✓" else "", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Theme.OkGreen)
                            }
                        }
                        MdInlineText(
                            task.groupValues[2], i, answerDirty,
                            modifier = Modifier.padding(start = 6.dp).fillMaxWidth(),
                            style = bodyStyle.copy(color = if (checked) Theme.Muted else contentColor),
                        )
                    }
                }
                bullet -> Row(Modifier.fillMaxWidth()) {
                    // 标记按层级递减明度；菱形与字母/罗马数字共用子级色阶。
                    Text(
                        if (visualDepth > 0) "◆" else "•",
                        modifier = Modifier.widthIn(min = 14.dp).alignByBaseline(),
                        color = markerColor(visualDepth),
                        fontSize = if (visualDepth > 0) 10.sp else 15.sp,
                    )
                    MdInlineText(
                        renderedLine.trimStart().removePrefix("- ").removePrefix("* "), i, answerDirty,
                        modifier = Modifier.padding(start = 6.dp).alignByBaseline(),
                        style = bodyStyle,
                        color = contentColor,
                    )
                }
                numbered != null -> {
                    // 标记随层级区分：一级沿用源文件编号，二级 a. b. c.，三级及更深 i. ii. iii.；无序侧一级 •、更深一律 ◆
                    val counter = listStack.lastOrNull()?.counter ?: 1
                    val marker = when {
                        visualDepth <= 0 -> "${numbered.groupValues[1]}."
                        visualDepth == 1 -> mdOrderedLetterMarker(counter)
                        else -> mdOrderedRomanMarker(counter)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            marker,
                            // 固定标记列宽；widthIn(min) 会被 iii./iv. 的自然宽度撑开，
                            // 导致同一子列表的正文起点逐项右移。超出列宽的字形可占用后方 6dp 空档。
                            Modifier.width(14.dp).alignByBaseline(),
                            // 一级与二级编号均可扫读；三级罗马数字略轻，避免深层内容喧宾夺主。
                            color = markerColor(visualDepth),
                            fontWeight = if (visualDepth < 2) FontWeight.SemiBold else FontWeight.Medium,
                            style = bodyStyle,
                            softWrap = false,
                            maxLines = 1,
                            overflow = TextOverflow.Visible,
                        )
                        MdInlineText(
                            numbered.groupValues[2], i, answerDirty,
                            modifier = Modifier.padding(start = 6.dp).fillMaxWidth().alignByBaseline(),
                            style = bodyStyle,
                            color = contentColor,
                        )
                    }
                }
                renderedLine.trimStart().startsWith("flowchart") || renderedLine.trimStart().startsWith("graph ") -> {
                    // 无围栏的 Mermaid 段：声明行 + 后续缩进/空行，直到首个顶格非空行
                    val block = ArrayList<String>()
                    var j = i
                    while (j < lines.size && (j == i || lines[j].isBlank() || lines[j].startsWith(" ") || lines[j].startsWith("\t"))) {
                        block.add(lines[j]); j++
                    }
                    while (block.isNotEmpty() && block.last().isBlank()) block.removeAt(block.lastIndex)
                    MermaidFlowchartView(block)
                    i = j - 1
                }
                renderedLine.isBlank() -> Spacer(Modifier.height(3.dp))
                else -> MdInlineText(
                    renderedLine, i, answerDirty,
                    style = bodyStyle,
                )
            }
                }
                }
                i++
            }
        }
    }
}

@Composable
private fun ImageContextMenuRow(
    label: String,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 36.dp)
            .padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (hovered) Theme.Hover else Color.Transparent)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = atlasUiTokens().typography.secondary, color = color)
    }
}

/** README 长文按 Markdown 块虚拟化，避免打开时一次组合整篇文档。 */
@Composable
fun LazyMarkdownText(md: String, modifier: Modifier = Modifier) {
    val ui = atlasUiTokens()
    val blocks = remember(md) { markdownBlocks(md) }
    SelectionContainer {
        LazyColumn(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            itemsIndexed(blocks, key = { index, block -> "$index:${block.text.hashCode()}" }) { _, block ->
                Box(Modifier.fillMaxWidth()) {
                    ReaderMarkdownText(
                        block.text,
                        Modifier.widthIn(max = ui.readingMaxWidth).fillMaxWidth().align(Alignment.CenterStart),
                        followingLine = block.followingLine,
                    )
                }
            }
        }
    }
}

/** 保持围栏代码、表格和无围栏 Mermaid 完整；普通行单独成为可虚拟化的块。 */
private fun markdownBlocks(md: String): List<MdBlock> {
    val lines = md.lines()
    val hiddenLines = MarkdownHtml.hiddenLineMask(lines)
    val blocks = ArrayList<MdBlock>(lines.size)
    var index = 0
    while (index < lines.size) {
        if (hiddenLines[index]) {
            index++
            continue
        }
        val start = index
        val table = parseMarkdownTable(lines, index)
        when {
            markdownNumberedPattern.containsMatchIn(lines[index]) ||
                markdownTaskPattern.containsMatchIn(lines[index]) ||
                markdownBulletPattern.containsMatchIn(lines[index]) -> {
                val listIndent = lines[index].takeWhile { it == ' ' }.length
                index++
                while (index < lines.size) {
                    val next = lines[index]
                    if (next.isBlank()) { index++; continue }
                    val nextIndent = next.takeWhile { it == ' ' }.length
                    if (nextIndent <= listIndent) break
                    if (next.trimStart().startsWith("```")) {
                        index++
                        while (index < lines.size && !lines[index].trimStart().startsWith("```")) index++
                        if (index < lines.size) index++
                    } else {
                        index++
                    }
                }
            }
            lines[index].trimStart().startsWith("```") -> {
                index++
                while (index < lines.size && !lines[index].trimStart().startsWith("```")) index++
                if (index < lines.size) index++
            }
            table != null -> index = table.endExclusive
            lines[index].trimStart().startsWith("flowchart") || lines[index].trimStart().startsWith("graph ") -> {
                index++
                while (index < lines.size && (lines[index].isBlank() || lines[index].startsWith(" ") || lines[index].startsWith("\t"))) index++
            }
            else -> index++
        }
        var end = index
        while (end > start + 1 && hiddenLines[end - 1]) end--
        var nextVisible = index
        while (nextVisible < lines.size && hiddenLines[nextVisible]) nextVisible++
        blocks += MdBlock(lines.subList(start, end).joinToString("\n"), start, lines.getOrNull(nextVisible))
    }
    return blocks
}

@Composable
internal fun ReaderMarkdownTableView(table: MarkdownTable) {
    val mdStyle = LocalMarkdownContentStyle.current
    val readingColors = LocalMarkdownReadingColors.current
    val fontK = mdStyle.fontSizeSp / 14f
    val lineK = fontK * mdStyle.lineHeightPercent / 140f
    val onSurface = MaterialTheme.colorScheme.onSurface
    val density = LocalDensity.current

    // 克制现代文档表格（对标用户参考图）：
    // 8dp 圆角细外框 + 透明同面底色（不下沉黑洞、无斑马条纹、无竖线）+
    // 柔和次要色表头（同底色无厚灰条）+ 清晰均匀的 1px 水平行线 + 无边框左缘齐平代码药丸。
    val borderColor = onSurface.copy(alpha = if (Theme.IsDark) 0.12f else 0.13f)
    val rowDividerColor = onSurface.copy(alpha = if (Theme.IsDark) 0.095f else 0.105f)
    val rowHoverBg = onSurface.copy(alpha = if (Theme.IsDark) 0.03f else 0.025f)

    val headerTextColor = onSurface.copy(alpha = if (Theme.IsDark) 0.54f else 0.56f)
    val bodyTextColor = readingColors?.body ?: onSurface.copy(alpha = 0.90f)
    val pillBg = onSurface.copy(alpha = if (Theme.IsDark) 0.09f else 0.068f)
    val codeTextColor = readingColors?.inlineCode ?: onSurface.copy(alpha = 0.92f)

    val tableReadingColors = remember(readingColors, bodyTextColor, codeTextColor, pillBg, Theme.MdBold) {
        val base = readingColors
        MarkdownReadingColors(
            body = bodyTextColor,
            bold = base?.bold ?: Theme.MdBold,
            boldWeight = base?.boldWeight ?: FontWeight.SemiBold,
            inlineCode = codeTextColor,
            inlineCodeBackground = pillBg,
        )
    }

    val uniformLineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    )
    val headerStyle = TextStyle(
        fontSize = (12.5f * fontK).sp,
        lineHeight = (18f * lineK).sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
        lineHeightStyle = uniformLineHeightStyle,
    )
    val bodyStyle = TextStyle(
        fontSize = (12.8f * fontK).sp,
        lineHeight = (20f * lineK).sp,
        fontWeight = FontWeight.Normal,
        lineHeightStyle = uniformLineHeightStyle,
    )
    val pureCodeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = (11.8f * fontK).sp,
        lineHeight = (17.5f * lineK).sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.15.sp,
        lineHeightStyle = uniformLineHeightStyle,
    )

    val weights = remember(table) { markdownTableColumnWeights(table) }
    val minRequiredWidthDp = remember(weights) {
        weights.sumOf { w -> (w * 6.8f).coerceIn(82f, 180f).toDouble() }.dp
    }
    val shape = RoundedCornerShape(8.dp)

    CompositionLocalProvider(LocalMarkdownReadingColors provides tableReadingColors) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp)) {
            val tableWidth = maxOf(maxWidth, minRequiredWidthDp)
            val tableWidthPx = with(density) { tableWidth.roundToPx() }.coerceAtLeast(weights.size)
            val colWidthsPx = remember(weights, tableWidthPx) {
                val totalWeight = weights.sum().coerceAtLeast(1f)
                val widths = ArrayList<Int>(weights.size)
                var used = 0
                weights.forEachIndexed { i, w ->
                    val px = if (i == weights.lastIndex) {
                        (tableWidthPx - used).coerceAtLeast(1)
                    } else {
                        (tableWidthPx * (w / totalWeight)).roundToInt().coerceAtLeast(1)
                    }
                    widths += px
                    used += px
                }
                widths
            }

            Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                Column(
                    Modifier.width(tableWidth)
                        .clip(shape)
                        .border(1.dp, borderColor, shape),
                ) {
                    ExactTableRow(
                        cells = table.headers,
                        colWidthsPx = colWidthsPx,
                        alignments = table.alignments,
                        textStyle = headerStyle,
                        pureCodeStyle = headerStyle,
                        textColor = headerTextColor,
                        codeTextColor = headerTextColor,
                        pillBg = pillBg,
                        hoverBg = Color.Transparent,
                        verticalPadding = 11.dp,
                        isHeader = true,
                    )
                    table.rows.forEach { row ->
                        Box(Modifier.fillMaxWidth().height(1.dp).background(rowDividerColor))
                        ExactTableRow(
                            cells = row,
                            colWidthsPx = colWidthsPx,
                            alignments = table.alignments,
                            textStyle = bodyStyle,
                            pureCodeStyle = pureCodeStyle,
                            textColor = bodyTextColor,
                            codeTextColor = codeTextColor,
                            pillBg = pillBg,
                            hoverBg = rowHoverBg,
                            verticalPadding = 10.dp,
                            isHeader = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 精确固定像素列宽的表格行布局：
 * 彻底绕开 Row(IntrinsicSize.Min) + weight 高估行高导致的空洞，
 * 无竖线干扰，行内各列垂直居中，纯代码格以无边框圆角药丸与表头左缘齐平。
 */
@Composable
private fun ExactTableRow(
    cells: List<String>,
    colWidthsPx: List<Int>,
    alignments: List<MarkdownTableAlign>,
    textStyle: TextStyle,
    pureCodeStyle: TextStyle,
    textColor: Color,
    codeTextColor: Color,
    pillBg: Color,
    hoverBg: Color,
    verticalPadding: Dp,
    isHeader: Boolean,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val effectiveBg = if (!isHeader && hovered) hoverBg else Color.Transparent
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .background(effectiveBg)
            .then(if (isHeader) Modifier else Modifier.hoverable(interaction)),
        content = {
            colWidthsPx.indices.forEach { index ->
                val raw = cells.getOrNull(index).orEmpty()
                val alignment = alignments.getOrNull(index) ?: MarkdownTableAlign.Start
                val textAlign = when (alignment) {
                    MarkdownTableAlign.Start -> TextAlign.Start
                    MarkdownTableAlign.Center -> TextAlign.Center
                    MarkdownTableAlign.End -> TextAlign.End
                }
                val boxAlign = when (alignment) {
                    MarkdownTableAlign.Start -> Alignment.CenterStart
                    MarkdownTableAlign.Center -> Alignment.Center
                    MarkdownTableAlign.End -> Alignment.CenterEnd
                }
                val pureCode = if (!isHeader) singleBacktickCodeCell(raw) else null
                Box(
                    Modifier.padding(
                        start = if (index == 0) 14.dp else 10.dp,
                        end = if (index == colWidthsPx.lastIndex) 14.dp else 12.dp,
                        top = verticalPadding,
                        bottom = verticalPadding,
                    ),
                    contentAlignment = boxAlign,
                ) {
                    if (pureCode != null) {
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(pillBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                pureCode,
                                style = pureCodeStyle.copy(textAlign = textAlign),
                                color = codeTextColor,
                            )
                        }
                    } else {
                        MdInlineText(
                            raw, 0, emptySet(),
                            style = textStyle.copy(textAlign = textAlign),
                            color = textColor,
                        )
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val placeables = measurables.mapIndexed { index, measurable ->
            val w = colWidthsPx.getOrElse(index) { 0 }.coerceAtLeast(1)
            measurable.measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = constraints.maxHeight))
        }
        val totalWidth = colWidthsPx.sum().coerceIn(constraints.minWidth, constraints.maxWidth)
        val totalHeight = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(totalWidth, totalHeight) {
            var x = 0
            placeables.forEachIndexed { index, placeable ->
                val y = ((totalHeight - placeable.height) / 2).coerceAtLeast(0)
                placeable.placeRelative(x, y)
                x += colWidthsPx.getOrElse(index) { placeable.width }
            }
        }
    }
}
