package atlas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
            Modifier.fillMaxWidth(0.84f).widthIn(max = 1060.dp).fillMaxHeight(0.88f),
            shape = RoundedCornerShape(12.dp),
            color = Theme.Elevated,
            border = BorderStroke(1.dp, Theme.BorderDefault),
            shadowElevation = 20.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(Theme.Chrome.copy(alpha = 0.55f))
                        .padding(start = 18.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(TreeFileIcon, contentDescription = null, modifier = Modifier.size(15.dp), tint = Theme.Accent)
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(
                            relPath,
                            fontWeight = FontWeight.Medium,
                            style = ui.typography.secondary,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (note?.tier == Tier.LOCAL_ONLY) AtlasBadge("仅本地", Theme.WarnOrange, dot = true)
                    if (note?.marker == DocMarker.RETROSPECTIVE || note?.marker == DocMarker.PROJECT_EXPERIENCE) {
                        AtlasBadge(if (note.marker == DocMarker.RETROSPECTIVE) "复盘" else "项目经验", Theme.OkGreen, dot = true)
                    }
                    AtlasButton(
                        text = "编辑器打开",
                        leadingIcon = AtlasExternalIcon,
                        variant = AtlasButtonVariant.Secondary,
                        size = AtlasButtonSize.Compact,
                        onClick = {
                            Log.i("系统编辑器打开 $relPath")
                            try { Platform.openFile(targetFile) }
                            catch (e: Exception) { Log.e("系统编辑器打开失败 $relPath", e); store.showToast("打开失败：${e.message}") }
                        },
                    )
                    AtlasIconButton(
                        icon = AtlasCloseIcon,
                        contentDescription = "关闭预览",
                        onClick = onDismiss,
                        size = 28.dp,
                        iconSize = 14.dp,
                    )
                }
                VDivider()
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 28.dp, vertical = 22.dp),
                ) {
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
