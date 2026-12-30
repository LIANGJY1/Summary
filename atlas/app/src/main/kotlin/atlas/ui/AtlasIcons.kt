package atlas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 全站共享 16 视口极简线性矢量图标（1.5 圆角描边，纯 Compose 无 AWT 依赖，桌面/Android 共用）。
 */
private fun atlasIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 16.dp,
        defaultHeight = 16.dp,
        viewportWidth = 16f,
        viewportHeight = 16f,
    ).apply(block).build()

private val iconStroke = SolidColor(Color.Black)

/** Atlas 品牌几何徽标：精密圆角微雕方块 + 利落几何 A 字折线（高对比清晰度，深浅/单色主题均显精致）。 */
@Composable
fun AtlasLogoMark(size: Dp = 22.dp, modifier: Modifier = Modifier) {
    val accent = Theme.Accent
    val onSurface = MaterialTheme.colorScheme.onSurface
    val isDark = Theme.IsDark
    val shape = RoundedCornerShape(size * 0.27f)
    val topBg = if (isDark) onSurface.copy(alpha = 0.11f) else onSurface.copy(alpha = 0.07f)
    val bottomBg = if (isDark) onSurface.copy(alpha = 0.04f) else onSurface.copy(alpha = 0.03f)
    val rim = if (isDark) onSurface.copy(alpha = 0.16f) else onSurface.copy(alpha = 0.14f)
    val strokeColor = if (isDark) onSurface else accent
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topBg, bottomBg)))
            .border(1.dp, rim, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size * 0.56f)) {
            val w = this.size.width
            val h = this.size.height
            val sw = (w * 0.155f).coerceAtLeast(1.5f)
            val chevron = Path().apply {
                moveTo(w * 0.16f, h * 0.86f)
                lineTo(w * 0.50f, h * 0.14f)
                lineTo(w * 0.84f, h * 0.86f)
            }
            drawPath(
                path = chevron,
                color = strokeColor,
                style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawLine(
                color = accent,
                start = Offset(w * 0.32f, h * 0.64f),
                end = Offset(w * 0.68f, h * 0.64f),
                strokeWidth = sw * 0.85f,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** 侧栏折叠/展开图标（经典 macOS/Linear 分栏框 [◧]）。 */
val AtlasSidebarToggleIcon: ImageVector by lazy {
    atlasIcon("AtlasSidebarToggle") {
        path(stroke = iconStroke, strokeLineWidth = 1.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.3f, 3.2f)
            lineTo(13.7f, 3.2f)
            lineTo(13.7f, 12.8f)
            lineTo(2.3f, 12.8f)
            close()
            moveTo(6.2f, 3.4f)
            lineTo(6.2f, 12.6f)
        }
    }
}

/** 导航：题库（打开的书本）。 */
val AtlasNavQuestionsIcon: ImageVector by lazy {
    atlasIcon("AtlasNavQuestions") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.2f, 3.4f)
            lineTo(6.2f, 3.4f)
            curveTo(7.2f, 3.4f, 8f, 4.1f, 8f, 5.1f)
            lineTo(8f, 13.0f)
            curveTo(8f, 12.2f, 7.2f, 11.7f, 6.2f, 11.7f)
            lineTo(2.2f, 11.7f)
            close()
            moveTo(13.8f, 3.4f)
            lineTo(9.8f, 3.4f)
            curveTo(8.8f, 3.4f, 8f, 4.1f, 8f, 5.1f)
            lineTo(8f, 13.0f)
            curveTo(8f, 12.2f, 8.8f, 11.7f, 9.8f, 11.7f)
            lineTo(13.8f, 11.7f)
            close()
        }
    }
}

/** 导航：计划（勾选清单）。 */
val AtlasNavPlanIcon: ImageVector by lazy {
    atlasIcon("AtlasNavPlan") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.4f, 4.4f)
            lineTo(3.8f, 5.8f)
            lineTo(6.2f, 3.2f)
            moveTo(8.2f, 4.6f)
            lineTo(13.8f, 4.6f)
            moveTo(2.4f, 9.6f)
            lineTo(3.8f, 11.0f)
            lineTo(6.2f, 8.4f)
            moveTo(8.2f, 9.8f)
            lineTo(13.8f, 9.8f)
            moveTo(8.2f, 13.2f)
            lineTo(12.2f, 13.2f)
            moveTo(3.2f, 13.2f)
            lineTo(5.0f, 13.2f)
        }
    }
}

/** 导航：Bug（极简虫体与触须）。 */
val AtlasNavBugIcon: ImageVector by lazy {
    atlasIcon("AtlasNavBug") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            // 虫身胶囊
            moveTo(5.2f, 6.2f)
            curveTo(5.2f, 4.7f, 6.4f, 3.8f, 8f, 3.8f)
            curveTo(9.6f, 3.8f, 10.8f, 4.7f, 10.8f, 6.2f)
            lineTo(10.8f, 10.2f)
            curveTo(10.8f, 12.0f, 9.6f, 13.4f, 8f, 13.4f)
            curveTo(6.4f, 13.4f, 5.2f, 12.0f, 5.2f, 10.2f)
            close()
            // 头部横线 + 触须 + 六足
            moveTo(5.4f, 6.8f)
            lineTo(10.6f, 6.8f)
            moveTo(6.4f, 3.9f)
            lineTo(5.2f, 2.3f)
            moveTo(9.6f, 3.9f)
            lineTo(10.8f, 2.3f)
            moveTo(5.1f, 8.2f)
            lineTo(2.4f, 7.6f)
            moveTo(5.1f, 10.8f)
            lineTo(2.6f, 11.8f)
            moveTo(10.9f, 8.2f)
            lineTo(13.6f, 7.6f)
            moveTo(10.9f, 10.8f)
            lineTo(13.4f, 11.8f)
        }
    }
}

/** 导航：工具（滑块控制面板）。 */
val AtlasNavToolsIcon: ImageVector by lazy {
    atlasIcon("AtlasNavTools") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.4f, 4.4f); lineTo(5.4f, 4.4f)
            moveTo(8.8f, 4.4f); lineTo(13.6f, 4.4f)
            moveTo(7.1f, 2.9f); lineTo(7.1f, 5.9f)
            moveTo(2.4f, 8.0f); lineTo(9.2f, 8.0f)
            moveTo(12.6f, 8.0f); lineTo(13.6f, 8.0f)
            moveTo(10.9f, 6.5f); lineTo(10.9f, 9.5f)
            moveTo(2.4f, 11.6f); lineTo(4.2f, 11.6f)
            moveTo(7.6f, 11.6f); lineTo(13.6f, 11.6f)
            moveTo(5.9f, 10.1f); lineTo(5.9f, 13.1f)
        }
    }
}

/** 导航：设置（极简八齿齿轮）。 */
val AtlasSettingsIcon: ImageVector by lazy {
    atlasIcon("AtlasSettings") {
        path(stroke = iconStroke, strokeLineWidth = 1.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            // 中心圆
            moveTo(10.0f, 8.0f)
            curveTo(10.0f, 9.1f, 9.1f, 10.0f, 8.0f, 10.0f)
            curveTo(6.9f, 10.0f, 6.0f, 9.1f, 6.0f, 8.0f)
            curveTo(6.0f, 6.9f, 6.9f, 6.0f, 8.0f, 6.0f)
            curveTo(9.1f, 6.0f, 10.0f, 6.9f, 10.0f, 8.0f)
            // 外圈简化六瓣
            moveTo(8.0f, 2.2f); lineTo(8.0f, 3.6f)
            moveTo(8.0f, 12.4f); lineTo(8.0f, 13.8f)
            moveTo(2.2f, 8.0f); lineTo(3.6f, 8.0f)
            moveTo(12.4f, 8.0f); lineTo(13.8f, 8.0f)
            moveTo(3.9f, 3.9f); lineTo(4.9f, 4.9f)
            moveTo(11.1f, 11.1f); lineTo(12.1f, 12.1f)
            moveTo(12.1f, 3.9f); lineTo(11.1f, 4.9f)
            moveTo(4.9f, 11.1f); lineTo(3.9f, 12.1f)
            // 环身
            moveTo(12.4f, 8.0f)
            curveTo(12.4f, 10.43f, 10.43f, 12.4f, 8.0f, 12.4f)
            curveTo(5.57f, 12.4f, 3.6f, 10.43f, 3.6f, 8.0f)
            curveTo(3.6f, 5.57f, 5.57f, 3.6f, 8.0f, 3.6f)
            curveTo(10.43f, 3.6f, 12.4f, 5.57f, 12.4f, 8.0f)
        }
    }
}

/** 放大镜搜索图标。 */
val AtlasSearchIcon: ImageVector by lazy {
    atlasIcon("AtlasSearch") {
        path(stroke = iconStroke, strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(11.1f, 7.1f)
            curveTo(11.1f, 9.31f, 9.31f, 11.1f, 7.1f, 11.1f)
            curveTo(4.89f, 11.1f, 3.1f, 9.31f, 3.1f, 7.1f)
            curveTo(3.1f, 4.89f, 4.89f, 3.1f, 7.1f, 3.1f)
            curveTo(9.31f, 3.1f, 11.1f, 4.89f, 11.1f, 7.1f)
            moveTo(10.1f, 10.1f)
            lineTo(13.4f, 13.4f)
        }
    }
}

/** 简洁关闭 × 图标。 */
val AtlasCloseIcon: ImageVector by lazy {
    atlasIcon("AtlasClose") {
        path(stroke = iconStroke, strokeLineWidth = 1.55f, strokeLineCap = StrokeCap.Round) {
            moveTo(4.2f, 4.2f); lineTo(11.8f, 11.8f)
            moveTo(11.8f, 4.2f); lineTo(4.2f, 11.8f)
        }
    }
}

/** 简洁加号 + 图标。 */
val AtlasPlusIcon: ImageVector by lazy {
    atlasIcon("AtlasPlus") {
        path(stroke = iconStroke, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round) {
            moveTo(8f, 3.2f); lineTo(8f, 12.8f)
            moveTo(3.2f, 8f); lineTo(12.8f, 8f)
        }
    }
}

/** 勾选对号图标。 */
val AtlasCheckIcon: ImageVector by lazy {
    atlasIcon("AtlasCheck") {
        path(stroke = iconStroke, strokeLineWidth = 1.65f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(3.2f, 8.2f); lineTo(6.4f, 11.4f); lineTo(12.8f, 4.8f)
        }
    }
}

/** 复制图标。 */
val AtlasCopyIcon: ImageVector by lazy {
    atlasIcon("AtlasCopy") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(6.0f, 5.6f); lineTo(13.0f, 5.6f); lineTo(13.0f, 13.4f); lineTo(6.0f, 13.4f); close()
            moveTo(3.2f, 10.4f); lineTo(3.2f, 2.8f); lineTo(10.2f, 2.8f)
        }
    }
}

/** 外部打开图标。 */
val AtlasExternalIcon: ImageVector by lazy {
    atlasIcon("AtlasExternal") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(7.4f, 3.2f); lineTo(3.2f, 3.2f); lineTo(3.2f, 12.8f); lineTo(12.8f, 12.8f); lineTo(12.8f, 8.6f)
            moveTo(9.4f, 2.8f); lineTo(13.2f, 2.8f); lineTo(13.2f, 6.6f)
            moveTo(13.0f, 3.0f); lineTo(7.8f, 8.2f)
        }
    }
}

/** 设置侧栏图标：概览、外观、知识库、隐私、复习、录屏、关于。 */
val AtlasSettingsOverviewIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsOverview") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.6f, 2.6f); lineTo(6.8f, 2.6f); lineTo(6.8f, 6.8f); lineTo(2.6f, 6.8f); close()
            moveTo(9.2f, 2.6f); lineTo(13.4f, 2.6f); lineTo(13.4f, 6.8f); lineTo(9.2f, 6.8f); close()
            moveTo(2.6f, 9.2f); lineTo(6.8f, 9.2f); lineTo(6.8f, 13.4f); lineTo(2.6f, 13.4f); close()
            moveTo(9.2f, 9.2f); lineTo(13.4f, 9.2f); lineTo(13.4f, 13.4f); lineTo(9.2f, 13.4f); close()
        }
    }
}

val AtlasSettingsPaletteIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsPalette") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(8.0f, 2.4f)
            curveTo(11.1f, 2.4f, 13.6f, 4.7f, 13.6f, 7.6f)
            curveTo(13.6f, 9.2f, 12.5f, 10.2f, 11.1f, 10.2f)
            lineTo(9.8f, 10.2f)
            curveTo(9.1f, 10.2f, 8.7f, 10.7f, 8.9f, 11.4f)
            curveTo(9.1f, 12.1f, 8.8f, 13.6f, 7.7f, 13.6f)
            curveTo(4.7f, 13.6f, 2.4f, 11.1f, 2.4f, 8.0f)
            curveTo(2.4f, 4.9f, 4.9f, 2.4f, 8.0f, 2.4f)
            close()
            moveTo(5.6f, 6.8f); lineTo(5.7f, 6.8f)
            moveTo(8.2f, 5.2f); lineTo(8.3f, 5.2f)
            moveTo(10.6f, 6.8f); lineTo(10.7f, 6.8f)
        }
    }
}

val AtlasSettingsShieldIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsShield") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(8.0f, 2.2f)
            lineTo(13.0f, 4.2f)
            lineTo(13.0f, 8.0f)
            curveTo(13.0f, 11.0f, 10.8f, 13.0f, 8.0f, 13.9f)
            curveTo(5.2f, 13.0f, 3.0f, 11.0f, 3.0f, 8.0f)
            lineTo(3.0f, 4.2f)
            close()
        }
    }
}

val AtlasSettingsClockIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsClock") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(13.5f, 8.0f)
            curveTo(13.5f, 11.04f, 11.04f, 13.5f, 8.0f, 13.5f)
            curveTo(4.96f, 13.5f, 2.5f, 11.04f, 2.5f, 8.0f)
            curveTo(2.5f, 4.96f, 4.96f, 2.5f, 8.0f, 2.5f)
            curveTo(11.04f, 2.5f, 13.5f, 4.96f, 13.5f, 8.0f)
            moveTo(8.0f, 5.0f); lineTo(8.0f, 8.2f); lineTo(10.4f, 9.6f)
        }
    }
}

val AtlasSettingsRecordIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsRecord") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(2.4f, 4.4f); lineTo(10.2f, 4.4f); lineTo(10.2f, 11.6f); lineTo(2.4f, 11.6f); close()
            moveTo(10.2f, 6.8f); lineTo(13.6f, 5.0f); lineTo(13.6f, 11.0f); lineTo(10.2f, 9.2f)
        }
    }
}

val AtlasSettingsInfoIcon: ImageVector by lazy {
    atlasIcon("AtlasSettingsInfo") {
        path(stroke = iconStroke, strokeLineWidth = 1.45f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(13.5f, 8.0f)
            curveTo(13.5f, 11.04f, 11.04f, 13.5f, 8.0f, 13.5f)
            curveTo(4.96f, 13.5f, 2.5f, 11.04f, 2.5f, 8.0f)
            curveTo(2.5f, 4.96f, 4.96f, 2.5f, 8.0f, 2.5f)
            curveTo(11.04f, 2.5f, 13.5f, 4.96f, 13.5f, 8.0f)
            moveTo(8.0f, 7.2f); lineTo(8.0f, 10.8f)
            moveTo(8.0f, 5.1f); lineTo(8.0f, 5.2f)
        }
    }
}

/** 全部收起图标（上下对向双折线 ChevronsDownUp）。 */
val AtlasCollapseAllIcon: ImageVector by lazy {
    atlasIcon("AtlasCollapseAll") {
        path(stroke = iconStroke, strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4.4f, 3.6f); lineTo(8.0f, 6.7f); lineTo(11.6f, 3.6f)
            moveTo(4.4f, 12.4f); lineTo(8.0f, 9.3f); lineTo(11.6f, 12.4f)
        }
    }
}
