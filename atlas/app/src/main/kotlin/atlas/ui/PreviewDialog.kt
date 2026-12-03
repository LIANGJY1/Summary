package atlas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import atlas.AppStore
import atlas.core.DocMarker
import atlas.core.Log
import atlas.core.Tier
import atlas.platform.Platform
import java.io.File

/** 检索命中（Ctrl+K 浮层与上下文包共用） */
data class IndexerHit(val path: String, val section: String, val snippet: String)

/**
 * 预览浮层（原知识库页的预览能力，现按需弹出）：
 * 复习卡「跳回原文」、Ctrl+K 打开命中时出现。
 */
@Composable
fun PreviewDialog(store: AppStore, relPath: String, onDismiss: () -> Unit) {
    val ui = atlasUiTokens()
    val note = store.notes.firstOrNull { it.relPath == relPath }
    val targetFile = remember(store.settings.libraryPath, relPath) { File(store.settings.libraryPath, relPath) }
    var text by remember(relPath) { mutableStateOf("") }
    LaunchedEffect(relPath) {
        // UI 线程同步读整个文件；二进制/大文件是卡死高发点，日志记录大小与耗时
        text = Log.uiOp("预览浮层读取 $relPath", warnMs = 100) {
            store.indexer?.readFile(relPath, File(store.settings.libraryPath)) ?: ""
        }
        Log.i("预览待渲染 $relPath 共 ${text.length} 字符")
    }
    Dialog(
        onDismissRequest = { Log.d("预览浮层关闭 $relPath"); onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.fillMaxWidth(0.85f).widthIn(max = 1080.dp).fillMaxHeight(0.88f),
            shape = MaterialTheme.shapes.medium,
            color = Theme.Elevated,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)),
            shadowElevation = 12.dp,
        ) {
            Column(Modifier.padding(ui.spacing.page), verticalArrangement = Arrangement.spacedBy(ui.spacing.section)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(
                            relPath,
                            fontWeight = FontWeight.SemiBold,
                            style = ui.typography.secondary,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (note?.tier == Tier.LOCAL_ONLY) StatusChip("仅本地", Theme.WarnOrange)
                    OutlinedButton(onClick = {
                        Log.i("系统编辑器打开 $relPath")
                        try { Platform.openFile(targetFile) }
                        catch (e: Exception) { Log.e("系统编辑器打开失败 $relPath", e); store.showToast("打开失败：${e.message}") }
                    }) { Text("编辑器打开") }
                    val closeInteraction = remember { MutableInteractionSource() }
                    val closeHovered by closeInteraction.collectIsHoveredAsState()
                    Box(
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(if (closeHovered) Theme.Hover else Color.Transparent)
                            .hoverable(closeInteraction)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable(interactionSource = closeInteraction, indication = null, role = Role.Button, onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "关闭",
                            style = ui.typography.secondary,
                            color = if (closeHovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
                        )
                    }
                }
                if (note?.marker == DocMarker.RETROSPECTIVE || note?.marker == DocMarker.PROJECT_EXPERIENCE) {
                    StatusChip(if (note.marker == DocMarker.RETROSPECTIVE) "复盘" else "项目经验", Theme.OkGreen)
                }
                VDivider()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    MarkdownText(
                        text,
                        imageBaseDirectory = targetFile.parentFile,
                        enableImagePreview = true,
                    )
                }
            }
        }
    }
}
