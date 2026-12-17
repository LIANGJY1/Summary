package atlas.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** 工具页 16 视口线性图标（与 TreeIcons 同风格：1.5 圆角描边，由 Icon(tint) 注入语义色）。 */
private fun toolIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 16.dp,
        defaultHeight = 16.dp,
        viewportWidth = 16f,
        viewportHeight = 16f,
    ).apply(block).build()

private val strokeBrush = SolidColor(Color.Black)

internal fun ToolsDestination.icon(): ImageVector = when (this) {
    ToolsDestination.LOG_DECRYPT -> ToolDecryptIcon
    ToolsDestination.QUIZ_EXPORT -> ToolExportIcon
    ToolsDestination.MD_TO_PDF -> ToolMdToPdfIcon
    ToolsDestination.PROMPTS -> ToolPromptsIcon
    ToolsDestination.DEVICE_TOOLS -> ToolDeviceIcon
    ToolsDestination.AAOS_DEBUG -> ToolTerminalIcon
    ToolsDestination.PET_DEBUG -> ToolPetIcon
    ToolsDestination.WMS_VIEWER -> ToolLayersIcon
    ToolsDestination.PHONE_AUTO -> ToolAutomationIcon
    ToolsDestination.IME_FIX -> ToolKeyboardIcon
    ToolsDestination.CODEX_PROXY -> ToolProxyIcon
}

/** 日志解密：开锁图标。 */
internal val ToolDecryptIcon: ImageVector by lazy {
    toolIcon("ToolDecrypt") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // 锁身
            moveTo(3.5f, 7.5f)
            lineTo(12.5f, 7.5f)
            lineTo(12.5f, 13.5f)
            lineTo(3.5f, 13.5f)
            close()
            // 打开的锁梁
            moveTo(5.5f, 7.5f)
            lineTo(5.5f, 5.2f)
            curveTo(5.5f, 3.4f, 6.8f, 2.4f, 8.3f, 2.4f)
            curveTo(9.5f, 2.4f, 10.4f, 3.0f, 10.7f, 4.1f)
            // 锁孔
            moveTo(8f, 9.8f)
            lineTo(8f, 11.4f)
        }
    }
}

/** 题库导出：文档 + 向右导出箭头。 */
internal val ToolExportIcon: ImageVector by lazy {
    toolIcon("ToolExport") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(9.5f, 13.8f)
            lineTo(3.4f, 13.8f)
            lineTo(3.4f, 2.2f)
            lineTo(9.2f, 2.2f)
            lineTo(11.6f, 4.6f)
            lineTo(11.6f, 6.2f)
            moveTo(8.4f, 9.5f)
            lineTo(13.8f, 9.5f)
            moveTo(11.7f, 7.4f)
            lineTo(13.8f, 9.5f)
            lineTo(11.7f, 11.6f)
        }
    }
}

/** MD 转 PDF：文档折角 + 向下转换箭头。 */
internal val ToolMdToPdfIcon: ImageVector by lazy {
    toolIcon("ToolMdToPdf") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // 文档外框与折角
            moveTo(3.2f, 2.2f)
            lineTo(9.4f, 2.2f)
            lineTo(12.8f, 5.6f)
            lineTo(12.8f, 13.8f)
            lineTo(3.2f, 13.8f)
            close()
            moveTo(9.2f, 2.2f)
            lineTo(9.2f, 5.8f)
            lineTo(12.8f, 5.8f)
            // 文档内向下箭头
            moveTo(8.0f, 7.6f)
            lineTo(8.0f, 11.6f)
            moveTo(6.1f, 9.9f)
            lineTo(8.0f, 11.8f)
            lineTo(9.9f, 9.9f)
        }
    }
}

/** 提示词库：对话卡片与文本行。 */
internal val ToolPromptsIcon: ImageVector by lazy {
    toolIcon("ToolPrompts") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(2.4f, 3.2f)
            lineTo(13.6f, 3.2f)
            lineTo(13.6f, 11.2f)
            lineTo(6.6f, 11.2f)
            lineTo(3.6f, 13.6f)
            lineTo(3.6f, 11.2f)
            lineTo(2.4f, 11.2f)
            close()
            moveTo(5.2f, 6.2f)
            lineTo(10.8f, 6.2f)
            moveTo(5.2f, 8.6f)
            lineTo(8.8f, 8.6f)
        }
    }
}

/** 设备工具箱：移动设备轮廓。 */
internal val ToolDeviceIcon: ImageVector by lazy {
    toolIcon("ToolDevice") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4.6f, 2.2f)
            lineTo(11.4f, 2.2f)
            lineTo(11.4f, 13.8f)
            lineTo(4.6f, 13.8f)
            close()
            moveTo(7.2f, 11.6f)
            lineTo(8.8f, 11.6f)
        }
    }
}

/** AAOS 调试：终端窗口 >_。 */
internal val ToolTerminalIcon: ImageVector by lazy {
    toolIcon("ToolTerminal") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(2.2f, 3.0f)
            lineTo(13.8f, 3.0f)
            lineTo(13.8f, 13.0f)
            lineTo(2.2f, 13.0f)
            close()
            moveTo(4.8f, 6.2f)
            lineTo(7.0f, 8.0f)
            lineTo(4.8f, 9.8f)
            moveTo(8.4f, 9.8f)
            lineTo(11.2f, 9.8f)
        }
    }
}

/** 萌宠调试：四角星 / 伴生精灵轮廓。 */
internal val ToolPetIcon: ImageVector by lazy {
    toolIcon("ToolPet") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(8.0f, 2.2f)
            lineTo(9.5f, 6.5f)
            lineTo(13.8f, 8.0f)
            lineTo(9.5f, 9.5f)
            lineTo(8.0f, 13.8f)
            lineTo(6.5f, 9.5f)
            lineTo(2.2f, 8.0f)
            lineTo(6.5f, 6.5f)
            close()
        }
    }
}

/** WMS 查看器：多层窗口堆叠。 */
internal val ToolLayersIcon: ImageVector by lazy {
    toolIcon("ToolLayers") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(8.0f, 2.6f)
            lineTo(13.8f, 5.8f)
            lineTo(8.0f, 9.0f)
            lineTo(2.2f, 5.8f)
            close()
            moveTo(2.2f, 9.2f)
            lineTo(8.0f, 12.4f)
            lineTo(13.8f, 9.2f)
        }
    }
}

/** 任务自动化：闪电触发。 */
internal val ToolAutomationIcon: ImageVector by lazy {
    toolIcon("ToolAutomation") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(9.0f, 2.2f)
            lineTo(3.8f, 9.0f)
            lineTo(8.0f, 9.0f)
            lineTo(7.0f, 13.8f)
            lineTo(12.2f, 7.0f)
            lineTo(8.0f, 7.0f)
            close()
        }
    }
}

/** 输入法修复：键盘轮廓。 */
internal val ToolKeyboardIcon: ImageVector by lazy {
    toolIcon("ToolKeyboard") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(2.2f, 4.0f)
            lineTo(13.8f, 4.0f)
            lineTo(13.8f, 12.0f)
            lineTo(2.2f, 12.0f)
            close()
            moveTo(4.8f, 6.8f)
            lineTo(5.6f, 6.8f)
            moveTo(7.6f, 6.8f)
            lineTo(8.4f, 6.8f)
            moveTo(10.4f, 6.8f)
            lineTo(11.2f, 6.8f)
            moveTo(5.2f, 9.6f)
            lineTo(10.8f, 9.6f)
        }
    }
}

/** Codex 登录修复：网络节点/代理桥接。 */
internal val ToolProxyIcon: ImageVector by lazy {
    toolIcon("ToolProxy") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            // 左节点
            moveTo(2.4f, 6.4f)
            lineTo(5.4f, 6.4f)
            lineTo(5.4f, 9.6f)
            lineTo(2.4f, 9.6f)
            close()
            // 右节点
            moveTo(10.6f, 6.4f)
            lineTo(13.6f, 6.4f)
            lineTo(13.6f, 9.6f)
            lineTo(10.6f, 9.6f)
            close()
            // 桥接连线与状态勾
            moveTo(5.4f, 8.0f)
            lineTo(10.6f, 8.0f)
            moveTo(8.0f, 3.0f)
            lineTo(8.0f, 5.2f)
            moveTo(8.0f, 10.8f)
            lineTo(8.0f, 13.0f)
        }
    }
}

/** 侧栏折叠/展开面板图标。 */
internal val ToolSidebarIcon: ImageVector by lazy {
    toolIcon("ToolSidebar") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(2.4f, 3.0f)
            lineTo(13.6f, 3.0f)
            lineTo(13.6f, 13.0f)
            lineTo(2.4f, 13.0f)
            close()
            moveTo(6.2f, 3.0f)
            lineTo(6.2f, 13.0f)
        }
    }
}

/** 轻量搜索图标。 */
internal val ToolSearchIcon: ImageVector by lazy {
    toolIcon("ToolSearch") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.45f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(7.2f, 2.8f)
            curveTo(9.6f, 2.8f, 11.6f, 4.8f, 11.6f, 7.2f)
            curveTo(11.6f, 9.6f, 9.6f, 11.6f, 7.2f, 11.6f)
            curveTo(4.8f, 11.6f, 2.8f, 9.6f, 2.8f, 7.2f)
            curveTo(2.8f, 4.8f, 4.8f, 2.8f, 7.2f, 2.8f)
            moveTo(10.5f, 10.5f)
            lineTo(13.6f, 13.6f)
        }
    }
}

/** 搜索清除小叉。 */
internal val ToolClearIcon: ImageVector by lazy {
    toolIcon("ToolClear") {
        path(
            stroke = strokeBrush,
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4.5f, 4.5f)
            lineTo(11.5f, 11.5f)
            moveTo(11.5f, 4.5f)
            lineTo(4.5f, 11.5f)
        }
    }
}
