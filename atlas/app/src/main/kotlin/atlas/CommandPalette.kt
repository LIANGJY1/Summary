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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atlas.core.Log
import atlas.ui.Theme
import atlas.ui.atlasOutlinedTextFieldColors
import atlas.ui.atlasUiTokens

/** 顶栏搜索与 Ctrl+K 共用的搜索浮层。 */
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
            Modifier.fillMaxWidth(0.72f).widthIn(min = 480.dp, max = 680.dp).heightIn(min = 132.dp, max = 520.dp)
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
            shape = MaterialTheme.shapes.medium,
            color = Theme.Elevated,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)),
            shadowElevation = 12.dp,
        ) {
            Column(Modifier.padding(ui.spacing.card), verticalArrangement = Arrangement.spacedBy(ui.spacing.item)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it; idx = 0 },
                    modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                    placeholder = { Text("搜索全库") },
                    singleLine = true,
                    colors = atlasOutlinedTextFieldColors(),
                )
                if (query.isNotBlank() && hits.isEmpty()) {
                    Text("库中没有找到相关内容。", color = Theme.Muted, style = ui.typography.secondary)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(hits, key = { i, h -> "$i:${h.path}:${h.section}" }) { i, h ->
                        val interaction = remember { MutableInteractionSource() }
                        val hovered by interaction.collectIsHoveredAsState()
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        i == idx -> Theme.Selected
                                        hovered -> Theme.Hover
                                        else -> Color.Transparent
                                    },
                                )
                                .hoverable(interaction)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(interactionSource = interaction, indication = null) {
                                    Log.i("命令面板点击打开 → ${h.path}##${h.section}")
                                    store.requestPreview(h.path); onDismiss()
                                }
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "${h.path}  ##${h.section}",
                                style = ui.typography.caption,
                                color = Theme.Info,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                h.snippet,
                                style = ui.typography.secondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        val pack = Log.timed("上下文包 q=$query", warnMs = 300) { store.contextPack(query) }
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(pack))
                        Log.i("上下文包已复制到剪贴板 ${pack.length} 字符")
                        store.showToast("已复制问题 + 相关笔记全文，粘贴给 AI 即可")
                        onDismiss()
                    }, enabled = query.isNotBlank()) { Text("复制为上下文包") }
                    Text("↑↓ 选择 · 回车打开 · Esc 关闭", style = ui.typography.caption, color = Theme.Muted)
                }
            }
        }
    }
}
