package atlas.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 设置页通用小件：桌面设置页与 Android 设置页共用。 */

/** 主设置页通往子页的一行入口：左侧色块 + 标题 + 当前值 + 右箭头。 */
@Composable
internal fun SettingsEntryRow(
    title: String,
    subtitle: String,
    swatch: Color,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(if (hovered) Theme.Hover else Color.Transparent, tween(110))
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.size(26.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(swatch.copy(alpha = 0.22f))
                .border(1.dp, swatch.copy(alpha = 0.55f), RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(swatch))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 12.sp, color = Theme.Muted)
        }
        Icon(
            TreeChevronIcon,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = if (hovered) MaterialTheme.colorScheme.onSurface else Theme.Muted,
        )
    }
}

/** 二级设置页顶部返回按钮：统一矢量箭头 + 悬停态 + 手型光标。 */
@Composable
internal fun SettingsBackButton(onBack: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg by animateColorAsState(if (hovered) Theme.Hover else Color.Transparent, tween(110))
    Row(
        Modifier.clip(RoundedCornerShape(7.dp))
            .background(bg)
            .hoverable(interaction)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(interactionSource = interaction, indication = null, onClick = onBack)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            TreeChevronIcon,
            contentDescription = null,
            modifier = Modifier.size(13.dp).rotate(180f),
            tint = Theme.Accent,
        )
        Text(
            "返回",
            style = AtlasOpticalTextStyle.copy(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium, color = Theme.Accent),
        )
    }
}

/** 设置分区：统一 10dp 卡片容器承载一组相关控件，暗色微高光 / 浅色轻阴影。 */
@Composable
internal fun SettingsSection(title: String, description: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val ui = atlasUiTokens()
    AtlasPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = ui.typography.sectionTitle.copy(fontSize = 14.5.sp), color = MaterialTheme.colorScheme.onSurface)
                if (!description.isNullOrBlank()) Text(description, fontSize = 12.sp, color = Theme.Muted)
            }
            content()
        }
    }
}

/** 二级页内的小节组：仅标题 + 描述，无底色容器。 */
@Composable
internal fun SettingsGroup(title: String, description: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        if (!description.isNullOrBlank()) Text(description, fontSize = 11.5.sp, color = Theme.Muted)
        content()
    }
}

@Composable
internal fun SettingsActionRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
