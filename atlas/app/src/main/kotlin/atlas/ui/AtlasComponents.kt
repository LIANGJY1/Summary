package atlas.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Atlas 桌面端统一设计系统原语（Linear × Raycast 精密桌面语言，纯 Compose 无 AWT 依赖，桌面/Android 共享）。
 */

internal val AtlasOpticalLineHeight = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.Both,
)

internal val AtlasOpticalTextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    lineHeightStyle = AtlasOpticalLineHeight,
)

enum class AtlasButtonVariant {
    /** 强调主操作：柔亮强调底 + 清晰高对比前景 + 深色顶部高光边。 */
    Primary,
    /** 次级常规操作：抬升面底 + 克制细边框。 */
    Secondary,
    /** 静默透明操作：常态无底，悬停浮现柔和交互面。 */
    Ghost,
    /** 危险/删除操作：低饱和红底 + 明确警示前景。 */
    Danger,
}

enum class AtlasButtonSize(
    val height: Dp,
    val horizontalPadding: Dp,
    val fontSizeSp: Float,
    val iconSize: Dp,
) {
    Regular(height = 32.dp, horizontalPadding = 12.dp, fontSizeSp = 13f, iconSize = 14.dp),
    Compact(height = 28.dp, horizontalPadding = 10.dp, fontSizeSp = 12f, iconSize = 13.dp),
}

/** 统一紧凑桌面按钮：取代笨重 M3 40dp 药丸 Button/OutlinedButton。 */
@Composable
fun AtlasButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: AtlasButtonVariant = AtlasButtonVariant.Secondary,
    size: AtlasButtonSize = AtlasButtonSize.Regular,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    loading: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(7.dp)
    val effectiveEnabled = enabled && !loading
    val onAccent = if (Theme.Accent.luminance() > 0.36f) Color(0xFF14161A) else Color(0xFFFCFCFD)

    val targetBg = when (variant) {
        AtlasButtonVariant.Primary -> when {
            !effectiveEnabled -> Theme.Accent.copy(alpha = 0.28f)
            pressed -> Theme.Accent.copy(alpha = 0.84f)
            hovered -> Theme.Accent.copy(alpha = 0.92f)
            else -> Theme.Accent
        }
        AtlasButtonVariant.Secondary -> when {
            !effectiveEnabled -> Color.Transparent
            pressed -> Theme.Pressed
            hovered -> Theme.Hover
            else -> if (Theme.IsDark) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.055f) else MaterialTheme.colorScheme.surface
        }
        AtlasButtonVariant.Ghost -> when {
            !effectiveEnabled -> Color.Transparent
            pressed -> Theme.Pressed
            hovered || focused -> Theme.Hover
            else -> Color.Transparent
        }
        AtlasButtonVariant.Danger -> when {
            !effectiveEnabled -> Theme.BadRed.copy(alpha = 0.08f)
            pressed -> Theme.BadRed.copy(alpha = 0.24f)
            hovered -> Theme.BadRed.copy(alpha = 0.18f)
            else -> Theme.BadRed.copy(alpha = 0.12f)
        }
    }

    val targetFg = when (variant) {
        AtlasButtonVariant.Primary -> if (effectiveEnabled) onAccent else onAccent.copy(alpha = 0.55f)
        AtlasButtonVariant.Secondary -> if (effectiveEnabled) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f) else Theme.Muted.copy(alpha = 0.55f)
        AtlasButtonVariant.Ghost -> if (effectiveEnabled) {
            if (hovered) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.74f)
        } else Theme.Muted.copy(alpha = 0.45f)
        AtlasButtonVariant.Danger -> if (effectiveEnabled) Theme.BadRed else Theme.BadRed.copy(alpha = 0.45f)
    }

    val targetBorder = when {
        focused && effectiveEnabled -> Theme.Focus.copy(alpha = 0.78f)
        variant == AtlasButtonVariant.Primary -> Color.Transparent
        variant == AtlasButtonVariant.Secondary -> if (hovered && effectiveEnabled) Theme.BorderStrong.copy(alpha = 0.35f) else Theme.BorderDefault
        variant == AtlasButtonVariant.Danger -> Theme.BadRed.copy(alpha = if (hovered && effectiveEnabled) 0.35f else 0.18f)
        else -> Color.Transparent
    }

    val bg by animateColorAsState(targetBg, tween(100))
    val fg by animateColorAsState(targetFg, tween(100))
    val borderColor by animateColorAsState(targetBorder, tween(100))
    val topSpecular = if (Theme.IsDark && effectiveEnabled && variant == AtlasButtonVariant.Primary) {
        Color.White.copy(alpha = 0.16f)
    } else Color.Transparent

    Box(
        modifier = modifier
            .height(size.height)
            .clip(shape)
            .background(bg)
            .then(if (borderColor.alpha > 0f) Modifier.border(1.dp, borderColor, shape) else Modifier)
            .drawBehind {
                if (topSpecular.alpha > 0f) {
                    val inset = 6.dp.toPx().coerceAtMost(this.size.width * 0.25f)
                    drawLine(topSpecular, Offset(inset, 1f), Offset(this.size.width - inset, 1f), 1f)
                }
            }
            .hoverable(interaction, enabled = effectiveEnabled)
            .then(if (effectiveEnabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = effectiveEnabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = size.horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(size.iconSize),
                    strokeWidth = 1.6.dp,
                    color = fg,
                )
            } else if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    modifier = Modifier.size(size.iconSize),
                    tint = fg,
                )
            }
            Text(
                text = text,
                style = AtlasOpticalTextStyle.copy(
                    fontSize = size.fontSizeSp.sp,
                    lineHeight = (size.fontSizeSp + 2f).sp,
                    fontWeight = if (variant == AtlasButtonVariant.Primary || variant == AtlasButtonVariant.Danger) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 统一微圆角方形图标按钮（顶栏、工具栏、弹窗关闭共用）。 */
@Composable
fun AtlasIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    iconSize: Dp = 15.dp,
    active: Boolean = false,
    enabled: Boolean = true,
    tint: Color? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(7.dp)
    val bg by animateColorAsState(
        when {
            !enabled -> Color.Transparent
            pressed -> Theme.Pressed
            active -> Theme.Selected
            hovered -> Theme.Hover
            else -> Color.Transparent
        },
        tween(110),
    )
    val fg by animateColorAsState(
        when {
            !enabled -> Theme.Muted.copy(alpha = 0.45f)
            tint != null -> tint
            active -> Theme.Accent
            hovered -> MaterialTheme.colorScheme.onSurface
            else -> Theme.Muted
        },
        tween(110),
    )
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(bg)
            .hoverable(interaction, enabled = enabled)
            .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(iconSize), tint = fg)
    }
}

/** 紧凑桌面输入框：34dp 单行 / 无浮标多行，带聚焦边框动画、可选前置图标和清除键。 */
@Composable
fun AtlasTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: ImageVector? = null,
    showClear: Boolean = singleLine,
    enabled: Boolean = true,
    monospace: Boolean = false,
    focusRequester: FocusRequester? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val ui = atlasUiTokens()
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(7.dp)
    val borderColor by animateColorAsState(
        when {
            focused -> Theme.Focus.copy(alpha = 0.85f)
            hovered && enabled -> Theme.BorderStrong.copy(alpha = 0.45f)
            else -> Theme.BorderDefault
        },
        tween(110),
    )
    val textStyle = (if (monospace) {
        TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)
    } else {
        TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 19.sp)
    }).copy(color = if (enabled) MaterialTheme.colorScheme.onSurface else Theme.Muted)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (!label.isNullOrBlank()) {
            Text(
                label,
                style = ui.typography.caption.copy(fontWeight = FontWeight.Medium),
                color = if (focused) Theme.Accent else Theme.Muted,
            )
        }
        val fieldMod = Modifier
            .fillMaxWidth()
            .then(if (singleLine) Modifier.height(34.dp) else Modifier.heightIn(min = (minLines * 20 + 18).dp))
            .clip(shape)
            .background(if (enabled) Theme.InputBg else Theme.InputBg.copy(alpha = 0.55f))
            .border(if (focused) 1.25.dp else 1.dp, borderColor, shape)
            .hoverable(interaction, enabled = enabled)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .padding(horizontal = 10.dp, vertical = if (singleLine) 0.dp else 8.dp)

        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = fieldMod,
            enabled = enabled,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            interactionSource = interaction,
            textStyle = textStyle,
            cursorBrush = SolidColor(Theme.Accent),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            decorationBox = { inner ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (leadingIcon != null) {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            modifier = Modifier.padding(top = if (singleLine) 0.dp else 2.dp).size(14.dp),
                            tint = if (focused) Theme.Accent else Theme.Muted,
                        )
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(
                                placeholder,
                                style = textStyle.copy(color = Theme.Muted.copy(alpha = 0.78f)),
                                maxLines = if (singleLine) 1 else 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                    if (showClear && enabled && value.isNotEmpty()) {
                        Box(
                            Modifier.size(18.dp)
                                .clip(CircleShape)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(role = Role.Button) { onValueChange("") }
                                .semantics { contentDescription = "清除输入" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(AtlasCloseIcon, contentDescription = null, modifier = Modifier.size(11.dp), tint = Theme.Muted)
                        }
                    }
                    if (trailing != null) trailing()
                }
            },
        )
    }
}

/** 一体化凹槽分段控制器（用于浅深切换、全部/未完成/已完成筛选、搜索范围等）。 */
@Composable
fun <T> AtlasSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackShape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .clip(trackShape)
            .background(Theme.InputBg)
            .border(1.dp, Theme.BorderHairline, trackShape)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val itemShape = RoundedCornerShape(6.dp)
            val bg by animateColorAsState(
                when {
                    active -> if (Theme.IsDark) Theme.Selected else MaterialTheme.colorScheme.surface
                    hovered -> Theme.Hover
                    else -> Color.Transparent
                },
                tween(120),
            )
            val fg by animateColorAsState(
                if (active) MaterialTheme.colorScheme.onSurface else if (hovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
                tween(120),
            )
            Surface(
                modifier = Modifier
                    .height(26.dp)
                    .clip(itemShape)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Tab) {
                        if (!active) onSelect(value)
                    },
                shape = itemShape,
                color = bg,
                border = if (active) BorderStroke(1.dp, Theme.BorderDefault) else null,
                shadowElevation = if (active && !Theme.IsDark) 1.dp else 0.dp,
            ) {
                Box(Modifier.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        style = AtlasOpticalTextStyle.copy(
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = fg,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 精致语义微标签：柔和低饱和填充、无厚重边框，可选前置状态圆点。 */
@Composable
fun AtlasBadge(
    text: String,
    color: Color = Theme.Accent,
    modifier: Modifier = Modifier,
    dot: Boolean = false,
) {
    val shape = RoundedCornerShape(5.dp)
    Surface(
        modifier = modifier,
        shape = shape,
        color = color.copy(alpha = if (Theme.IsDark) 0.12f else 0.10f),
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (dot) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(color))
            }
            Text(
                text,
                style = AtlasOpticalTextStyle.copy(
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = color,
                ),
                maxLines = 1,
            )
        }
    }
}

/** 键盘快捷键键帽（如 Ctrl+K、Esc、↵）：极轻量化，不抢视觉焦点。 */
@Composable
fun AtlasKeycap(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Surface(
        modifier = modifier,
        shape = shape,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (Theme.IsDark) 0.06f else 0.05f),
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
                color = Theme.Muted.copy(alpha = 0.85f),
                lineHeightStyle = AtlasOpticalLineHeight,
            ),
            maxLines = 1,
        )
    }
}

/** 统一全站页面头部：标题 + 可选徽标 + 右侧操作组 + 一行静默副标题。 */
@Composable
fun AtlasPageHeader(
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val ui = atlasUiTokens()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                title,
                style = ui.typography.pageTitle.copy(fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = (-0.2).sp),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!badge.isNullOrBlank()) {
                AtlasBadge(badge, Theme.Accent)
            }
            Spacer(Modifier.weight(1f))
            actions()
        }
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, style = ui.typography.secondary, color = Theme.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 统一现代桌面弹窗（12dp 圆角、清晰标题栏与底栏、取代 28dp 笨重 AlertDialog）。 */
@Composable
fun AtlasDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    width: Dp = 460.dp,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ui = atlasUiTokens()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier.widthIn(min = 320.dp, max = width).fillMaxWidth(0.92f),
            shape = RoundedCornerShape(12.dp),
            color = Theme.Elevated,
            border = BorderStroke(1.dp, Theme.BorderDefault),
            shadowElevation = if (Theme.IsDark) 18.dp else 14.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, style = ui.typography.sectionTitle, color = MaterialTheme.colorScheme.onSurface)
                        if (!subtitle.isNullOrBlank()) {
                            Text(subtitle, style = ui.typography.caption, color = Theme.Muted)
                        }
                    }
                    AtlasIconButton(
                        icon = AtlasCloseIcon,
                        contentDescription = "关闭",
                        onClick = onDismiss,
                        size = 26.dp,
                        iconSize = 13.dp,
                    )
                }
                VDivider()
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
                if (actions != null) {
                    VDivider()
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Theme.Chrome.copy(alpha = 0.5f))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

/** 统一空状态组件。 */
@Composable
fun AtlasEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val ui = atlasUiTokens()
    AtlasPanel(modifier.fillMaxWidth(), color = Theme.Elevated) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                Modifier.size(38.dp),
                shape = RoundedCornerShape(10.dp),
                color = Theme.Selected,
                border = BorderStroke(1.dp, Theme.BorderDefault),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = Theme.Accent)
                }
            }
            Text(title, style = ui.typography.sectionTitle, color = MaterialTheme.colorScheme.onSurface)
            Text(description, style = ui.typography.secondary, color = Theme.Muted)
            if (action != null) {
                Spacer(Modifier.height(4.dp))
                action()
            }
        }
    }
}

/** 统一浮动 Toast 胶囊：固定于窗口中上方居中展示，视觉聚焦且不遮挡顶栏。 */
@Composable
fun AtlasToastOverlay(message: String?, modifier: Modifier = Modifier) {
    val isError = message != null && (
        message.contains("失败") || message.contains("错误") || message.contains("不存在") ||
            message.contains("异常") || message.contains("无法") || message.contains("未找到") ||
            message.contains("未成功") || message.contains("冲突")
    )
    val isWarning = !isError && message != null && (
        message.contains("不能") || message.contains("只能") || message.contains("请先") ||
            message.contains("请选择") || message.contains("请输入") || message.contains("仅支持") ||
            message.contains("未检测到") || message.contains("已有") || message.contains("已被外部修改") ||
            message.contains("为空") || message.contains("没有")
    )
    AnimatedVisibility(
        visible = message != null,
        modifier = modifier,
        enter = fadeIn(tween(150)) + slideInVertically(tween(180)) { -it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(160)) { -it / 2 },
    ) {
        val text = message.orEmpty()
        val accent = when {
            isError -> Theme.BadRed
            isWarning -> Theme.WarnOrange
            else -> Theme.OkGreen
        }
        Surface(
            modifier = Modifier.widthIn(max = 520.dp),
            shape = RoundedCornerShape(9.dp),
            color = Theme.Elevated,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
            shadowElevation = 10.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                Text(
                    text,
                    style = AtlasOpticalTextStyle.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
