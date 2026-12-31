package atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.datatransfer.DataFlavor
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ContextMenuAndClipboardTest {

    @Test
    fun `右键菜单标签本地化与多余分隔线清理`() {
        assertEquals("复制" to "Ctrl+C", localizeContextMenuAction("Copy"))
        assertEquals("剪切" to "Ctrl+X", localizeContextMenuAction("Cut"))
        assertEquals("粘贴" to "Ctrl+V", localizeContextMenuAction("Paste"))
        assertEquals("全选" to "Ctrl+A", localizeContextMenuAction("Select All"))
        assertEquals("复制" to "Ctrl+C", localizeContextMenuAction("复制"))
        assertEquals("自定义" to null, localizeContextMenuAction("自定义"))

        val raw = listOf(
            AtlasContextMenuEntry.Divider,
            AtlasContextMenuEntry.Action("复制", "Ctrl+C", isCopy = true) {},
            AtlasContextMenuEntry.Divider,
            AtlasContextMenuEntry.Divider,
            AtlasContextMenuEntry.Action("全选", "Ctrl+A") {},
            AtlasContextMenuEntry.Divider,
        )
        val normalized = normalizeContextMenuEntries(raw)
        assertEquals(3, normalized.size)
        assertTrue(normalized[0] is AtlasContextMenuEntry.Action)
        assertTrue(normalized[1] is AtlasContextMenuEntry.Divider)
        assertTrue(normalized[2] is AtlasContextMenuEntry.Action)
    }

    @Test
    fun `NotifyingClipboard 写入非空内容时触发复制提示且保留 nativeClipboard`() = runBlocking {
        val fakeNative = java.awt.datatransfer.Clipboard("test")
        var stored: ClipEntry? = null
        val delegate = object : Clipboard {
            override val nativeClipboard: NativeClipboard get() = fakeNative
            override suspend fun getClipEntry(): ClipEntry? = stored
            override suspend fun setClipEntry(clipEntry: ClipEntry?) { stored = clipEntry }
        }
        val toasts = mutableListOf<String>()
        val wrapped = NotifyingClipboard(delegate) { toasts += it }

        assertEquals(fakeNative, wrapped.nativeClipboard)
        wrapped.setClipEntry(null)
        assertTrue(toasts.isEmpty(), "清空剪贴板不应弹复制成功提示")

        wrapped.setClipEntry(ClipEntry(java.awt.datatransfer.StringSelection("cc_library")))
        assertEquals(listOf("已复制"), toasts)
        assertEquals("cc_library", stored?.asAwtTransferable?.getTransferData(DataFlavor.stringFlavor))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `SelectionContainer 划词选中后按 Ctrl+C 可成功复制并触发 Toast`() {
        val fakeNative = java.awt.datatransfer.Clipboard("ctrl-c-test")
        var copiedText: String? = null
        val toasts = mutableListOf<String>()
        val fakeClipboard = object : Clipboard {
            override val nativeClipboard: NativeClipboard get() = fakeNative
            override suspend fun getClipEntry(): ClipEntry? = null
            override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                val transferable = clipEntry?.asAwtTransferable
                if (transferable != null && transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                    copiedText = transferable.getTransferData(DataFlavor.stringFlavor) as? String
                }
            }
        }

        val scene = ImageComposeScene(width = 600, height = 160, density = Density(1f)) {
            AtlasTheme(dark = true, spec = AtlasThemes.BLACK.dark) {
                CompositionLocalProvider(LocalClipboard provides fakeClipboard) {
                    ProvideAtlasDesktopChromeProviders(onCopied = { toasts += it }) {
                        Box(Modifier.fillMaxSize().padding(24.dp)) {
                            SelectionContainer {
                                Text("hello cc_library world", fontSize = 18.sp)
                            }
                        }
                    }
                }
            }
        }
        try {
            scene.render()
            // 从文字左端拖选到右端
            scene.sendPointerEvent(PointerEventType.Press, Offset(24f, 34f), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Move, Offset(240f, 34f), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, Offset(240f, 34f), button = PointerButton.Primary)
            scene.render()

            // 发送 Ctrl+C
            scene.sendKeyEvent(KeyEvent(Key.C, KeyEventType.KeyDown, isCtrlPressed = true))
            scene.sendKeyEvent(KeyEvent(Key.C, KeyEventType.KeyUp, isCtrlPressed = true))
            scene.render()

            assertTrue(
                !copiedText.isNullOrBlank() && copiedText!!.contains("cc_library"),
                "划词后按 Ctrl+C 应写入选中文本，实际=$copiedText",
            )
            assertTrue(toasts.contains("已复制"), "Ctrl+C 复制后应弹出「已复制」Toast，实际=$toasts")
        } finally {
            scene.close()
        }
    }

    @Test
    fun `渲染黑曜深色右键复制菜单预览图用于视觉复核`() {
        val outDir = File("build/ui-previews").apply { mkdirs() }
        val scene = ImageComposeScene(width = 420, height = 220, density = Density(1f)) {
            AtlasTheme(dark = true, spec = AtlasThemes.BLACK.dark) {
                Box(
                    Modifier.fillMaxSize().background(Theme.Chrome).padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AtlasContextMenuPopupCard(
                        entries = listOf(
                            AtlasContextMenuEntry.Action("复制", "Ctrl+C", isCopy = true) {},
                            AtlasContextMenuEntry.Divider,
                            AtlasContextMenuEntry.Action("全选", "Ctrl+A") {},
                        ),
                    )
                }
            }
        }
        try {
            val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
            assertTrue(bytes.size > 512)
            File(outDir, "real-obsidian-context-menu.png").writeBytes(bytes)
        } finally {
            scene.close()
        }
    }
}
