package atlas

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atlas.core.Log
import atlas.ui.AtlasButton
import atlas.ui.AtlasButtonSize
import atlas.ui.AtlasButtonVariant
import atlas.ui.AtlasCloseIcon
import atlas.ui.AtlasCopyIcon
import atlas.ui.AtlasIconButton
import atlas.ui.AtlasKeycap
import atlas.ui.AtlasSearchIcon
import atlas.ui.Theme
import atlas.ui.VDivider
import atlas.ui.atlasUiTokens

/** 顶栏搜索与 Ctrl+K 共用的 Raycast 风格命令面板。 */
@Composable
fun CommandPalette(store: AppStore, onDismiss: () -> Unit) {
    val ui = atlasUiTokens()
    var query by remember { mutableStateOf("") }
    var idx by remember { mutableStateOf(0) }
    val searchFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val hits = remember(query) {
        if (query.isBlank()) emptyList()
        else Log.timed("Ctrl+K 即时搜索 q=$query", warnMs = 300, logAlways = false) { store.search(query) }.take(20)
    }
    LaunchedEffect(idx, hits.size) {
        if (hits.isNotEmpty() && idx in hits.indices) {
            listState.animateScrollToItem(idx)
        }
    }
    Dialog(
        onDismissRequest = { Log.d("命令面板关闭（点击外部）"); onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LaunchedEffect(searchFocus) { searchFocus.requestFocus() }
        Surface(
            Modifier.fillMaxWidth(0.74f).widthIn(min = 500.dp, max = 700.dp).heightIn(min = 120.dp, max = 540.dp)
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown) {
                        when (e.key) {
                            Key.DirectionDown -> { if (hits.isNotEmpty()) idx = (idx + 1) % hits.size; true }
                            Key.DirectionUp -> { if (hits.isNotEmpty()) idx = (idx - 1 + hits.size) % hits.size; true }
                            Key.Enter -> {
                                hits.getOrNull(idx)?.let {
                                    Log.i("命令面板回车打开 → ${it.path}##${it.section}")
                                    store.requestPreview(it.path)
                                }
                                onDismiss(); true
                            }
                            else -> false
                        }
                    } else false
                },
            shape = RoundedCornerShape(12.dp),
            color = Theme.Elevated,
            border = BorderStroke(1.dp, Theme.BorderDefault),
            shadowElevation = 20.dp,
        ) {
            Column(Modifier.fillMaxWidth()) {
                // 无框通透搜索头
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(AtlasSearchIcon, contentDescription = null, modifier = Modifier.size(17.dp), tint = Theme.Accent)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                "搜索全库 Markdown 标题与正文…",
                                fontSize = 15.sp,
                                color = Theme.Muted.copy(alpha = 0.78f),
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it; idx = 0 },
                            modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(Theme.Accent),
                        )
                    }
                    if (query.isNotEmpty()) {
                        AtlasIconButton(
                            icon = AtlasCloseIcon,
                            contentDescription = "清除搜索词",
                            onClick = { query = ""; idx = 0 },
                            size = 24.dp,
                            iconSize = 12.dp,
                        )
                    }
                    AtlasKeycap("Esc")
                }
                VDivider()

                // 命中列表 / 空状态
                if (query.isBlank()) {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "输入关键词即时检索本地知识库，或将命中区块复制为 AI 上下文包",
                            style = ui.typography.secondary,
                            color = Theme.Muted,
                        )
                    }
                } else if (hits.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 26.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("库中没有找到与「$query」相关的内容", color = Theme.Muted, style = ui.typography.secondary)
                    }
                } else {
                    val accent = Theme.Accent
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f, fill = false).padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        itemsIndexed(hits, key = { i, h -> "$i:${h.path}:${h.section}" }) { i, h ->
                            val interaction = remember { MutableInteractionSource() }
                            val hovered by interaction.collectIsHoveredAsState()
                            val selected = i == idx
                            Column(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            selected -> Theme.Selected
                                            hovered -> Theme.Hover
                                            else -> Color.Transparent
                                        },
                                    )
                                    .drawBehind {
                                        if (selected) {
                                            val barW = 2.5.dp.toPx()
                                            val inset = 7.dp.toPx()
                                            drawRoundRect(
                                                color = accent,
                                                topLeft = Offset(0f, inset),
                                                size = Size(barW, (size.height - inset * 2f).coerceAtLeast(4f)),
                                                cornerRadius = CornerRadius(barW, barW),
                                            )
                                        }
                                    }
                                    .hoverable(interaction)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(interactionSource = interaction, indication = null) {
                                        Log.i("命令面板点击打开 → ${h.path}##${h.section}")
                                        store.requestPreview(h.path); onDismiss()
                                    }
                                    .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        h.path,
                                        style = ui.typography.caption,
                                        color = Theme.Info,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (h.section.isNotBlank()) {
                                        Text(
                                            "##${h.section}",
                                            style = ui.typography.caption,
                                            color = if (selected) Theme.Accent else Theme.Muted,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    h.snippet,
                                    style = ui.typography.secondary,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                // 底部操作与快捷键提示条
                VDivider()
                Row(
                    Modifier.fillMaxWidth()
                        .background(Theme.Chrome.copy(alpha = 0.55f))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AtlasButton(
                        text = "复制为上下文包",
                        leadingIcon = AtlasCopyIcon,
                        variant = AtlasButtonVariant.Secondary,
                        size = AtlasButtonSize.Compact,
                        enabled = query.isNotBlank(),
                        onClick = {
                            val pack = Log.timed("上下文包 q=$query", warnMs = 300) { store.contextPack(query) }
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(pack))
                            Log.i("上下文包已复制到剪贴板 ${pack.length} 字符")
                            store.showToast("已复制问题 + 相关笔记全文，粘贴给 AI 即可")
                            onDismiss()
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        AtlasKeycap("↑↓")
                        Text("选择", style = ui.typography.caption, color = Theme.Muted)
                        Spacer(Modifier.width(4.dp))
                        AtlasKeycap("↵")
                        Text("打开", style = ui.typography.caption, color = Theme.Muted)
                    }
                }
            }
        }
    }
}
