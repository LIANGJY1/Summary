package atlas.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.Log

/** 主题色板与主题增删改对话框：桌面设置页与 Android 配色页共用。
 *  2026-10-04 自 SettingsView.kt 拆出（SettingsView.kt 含 AWT 依赖、Android 构建整体排除）。 */

/** 主题色板：精致迷你窗口缩略图 + 语义色条 + 选中角标。 */
@Composable
internal fun ThemeSwatch(
    label: String,
    sub: String,
    spec: ThemeSpec,
    active: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)
    val bg by animateColorAsState(
        when {
            active -> Theme.Selected
            hovered && onClick != null -> Theme.Hover
            else -> Theme.InputBg.copy(alpha = 0.45f)
        },
        tween(120),
    )
    val borderColor by animateColorAsState(
        when {
            active -> Theme.Accent
            hovered && onClick != null -> Theme.BorderStrong.copy(alpha = 0.5f)
            else -> Theme.BorderDefault
        },
        tween(120),
    )
    Column(
        modifier
            .widthIn(min = 128.dp, max = 280.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(if (active) 1.5.dp else 1.dp, borderColor, shape)
            .hoverable(interaction, enabled = onClick != null)
            .then(if (onClick != null) Modifier.pointerHoverIcon(PointerIcon.Hand).clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 迷你应用窗口预览（顶栏 + 左侧栏 + 主卡片内容线条）
        Column(
            Modifier.fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(spec.background)
                .border(1.dp, spec.outlineVariant.copy(alpha = 0.55f), RoundedCornerShape(7.dp)),
        ) {
            Row(
                Modifier.fillMaxWidth().height(13.dp).background(spec.surfaceVariant.copy(alpha = 0.72f)).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Box(Modifier.size(4.dp).clip(CircleShape).background(spec.accent))
                Box(Modifier.width(16.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.onSurface.copy(alpha = 0.55f)))
                Spacer(Modifier.weight(1f))
                Box(Modifier.width(10.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.muted.copy(alpha = 0.5f)))
            }
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.width(34.dp).fillMaxHeight().background(spec.surface.copy(alpha = 0.75f)).padding(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(spec.accent.copy(alpha = 0.75f)))
                    Box(Modifier.fillMaxWidth(0.78f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.muted.copy(alpha = 0.45f)))
                    Box(Modifier.fillMaxWidth(0.62f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.muted.copy(alpha = 0.35f)))
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(spec.outlineVariant.copy(alpha = 0.45f)))
                Column(
                    Modifier.weight(1f).fillMaxHeight().padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(
                        Modifier.fillMaxSize()
                            .clip(RoundedCornerShape(4.dp))
                            .background(spec.surface)
                            .border(0.75.dp, spec.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                            .padding(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Box(Modifier.fillMaxWidth(0.55f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(spec.mdH2))
                        Box(Modifier.fillMaxWidth(0.88f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.onSurface.copy(alpha = 0.55f)))
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.width(18.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.mdLink))
                            Box(Modifier.width(14.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(spec.okGreen))
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    label,
                    fontSize = 12.5.sp,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
                if (sub.isNotEmpty()) Text(sub, fontSize = 10.5.sp, color = Theme.Muted, maxLines = 1)
            }
            if (active) {
                Box(
                    Modifier.size(18.dp).clip(CircleShape).background(Theme.Accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AtlasCheckIcon, contentDescription = null, modifier = Modifier.size(11.dp), tint = Theme.Accent)
                }
            }
        }
    }
}

/** 自定义主题编辑器：浅色、深色分别编辑，完整 V2 记录始终原子写回。 */
@Composable
internal fun ThemeEditDialog(store: AppStore, themeName: String, onDismiss: () -> Unit) {
    val custom = store.settings.customThemes.mapNotNull { CustomTheme.decode(it) }
    val target = custom.firstOrNull { it.name == themeName }
    if (target == null) {
        onDismiss()
        return
    }
    var draft by remember(target.name) { mutableStateOf(target) }
    var editingDark by remember(target.name) { mutableStateOf(store.settings.darkTheme) }
    var confirmDelete by remember(target.name) { mutableStateOf(false) }
    var editing by remember(target.name, editingDark) { mutableStateOf<List<String>?>(null) }
    var problem by remember(target.name, editingDark) { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<Int?>(null) }
    val spec = draft.spec(editingDark)
    val hexes = editing ?: spec.hexList()

    fun put(index: Int, raw: String) {
        val next = hexes.toMutableList()
        next[index] = sanitizeHexInput(raw)
        editing = next
        val bad = next.withIndex().firstOrNull { (i, h) -> h.isNotEmpty() && parseHexColor(h) == null }
        if (bad != null) {
            problem = "${ThemeSpec.LABELS[bad.index]}：色值格式不对（需 #RRGGBB 或 #AARRGGBB）"
            return
        }
        val blank = next.indexOfFirst { it.isBlank() }
        if (blank >= 0) {
            problem = "${ThemeSpec.LABELS[blank]} 是必填项，不能留空"
            return
        }
        val parsed = ThemeSpec.fromHexList(next)
        if (parsed == null) {
            problem = "配色不完整，暂未保存"
            return
        }
        problem = null
        draft = if (editingDark) draft.copy(dark = parsed) else draft.copy(light = parsed)
        store.settings = store.settings.copy(
            customThemes = store.settings.customThemes.map { raw2 ->
                if (CustomTheme.nameOf(raw2) == target.name) draft.encode() else raw2
            },
        )
        store.saveSettings()
    }

    var group by remember { mutableStateOf(0) }
    AtlasDialog(
        title = "编辑主题 · ${target.name}",
        subtitle = "浅色与深色独立保存，改动立即生效",
        onDismiss = onDismiss,
        width = 520.dp,
        actions = {
            AtlasButton("删除该主题", variant = AtlasButtonVariant.Danger, onClick = { confirmDelete = true })
            Spacer(Modifier.weight(1f))
            AtlasButton("完成", variant = AtlasButtonVariant.Primary, onClick = onDismiss)
        },
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AtlasSegmentedControl(
                options = listOf(false to "浅色", true to "深色"),
                selected = editingDark,
                onSelect = { dark ->
                    editingDark = dark
                    editing = null
                    problem = null
                },
            )
            AtlasSegmentedControl(
                options = listOf(0 to "界面配色", 1 to "Markdown 配色"),
                selected = group,
                onSelect = { group = it },
            )
        }
        Text(
            if (group == 0) "三级表面与状态色按用途命名。"
            else "标题、链接、引用与代码分别使用独立语义色。",
            fontSize = 11.5.sp,
            color = Theme.Muted,
        )
        if (problem != null) {
            Text(
                problem!!,
                fontSize = 12.sp,
                color = Theme.BadRed,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Theme.BadRed.copy(alpha = 0.10f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        val from = if (group == 0) 0 else ThemeSpec.BASE
        val to = if (group == 0) ThemeSpec.BASE else ThemeSpec.SIZE
        Column(Modifier.height(300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (from until to).forEach { i ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(ThemeSpec.LABELS[i], Modifier.width(86.dp), fontSize = 12.5.sp)
                    val parsed = remember(hexes[i]) { parseHexColor(hexes[i]) }
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(parsed ?: Color.Transparent)
                            .border(1.dp, Theme.BorderDefault, RoundedCornerShape(6.dp))
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable { picking = i },
                    )
                    AtlasTextField(
                        value = hexes[i],
                        onValueChange = { put(i, it) },
                        modifier = Modifier.width(146.dp),
                        monospace = true,
                        showClear = false,
                    )
                }
            }
        }
    }
    if (confirmDelete) {
        DeleteThemeDialog(
            store = store,
            name = target.name,
            onDismiss = {
                confirmDelete = false
                if (store.settings.customThemes.none { CustomTheme.nameOf(it) == target.name }) onDismiss()
            },
        )
    }
    picking?.let { idx ->
        val here = parseHexColor(hexes[idx]) ?: spec.hexList().getOrNull(idx)?.let(::parseHexColor) ?: Color.White
        ColorPickerDialog(
            title = "${ThemeSpec.LABELS[idx]} · ${target.name}",
            initial = here,
            themeColors = spec.hexList().mapNotNull(::parseHexColor).distinct(),
            onPick = { picked ->
                put(idx, hexOf(picked).removePrefix("#"))
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

internal fun createCustomTheme(name: String): CustomTheme =
    CustomTheme(name.trim(), AtlasThemes.ATLAS.light, AtlasThemes.ATLAS.dark)

/** 新建自定义主题：固定复制 Atlas 的完整浅深双模式。 */
@Composable
internal fun CreateThemeDialog(store: AppStore, onCreated: (String) -> Unit, onDismiss: () -> Unit) {
    val existing = store.settings.customThemes.mapNotNull { CustomTheme.decode(it) }.map { it.name }.toSet()
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val reserved = trimmed in AtlasThemes.ALL.map { it.name }
    val dup = trimmed.isNotEmpty() && (trimmed in existing || reserved)
    val valid = trimmed.isNotEmpty() && !dup

    AtlasDialog(
        title = "新建自定义主题",
        subtitle = "基于 Atlas 复制独立浅色与深色色板，创建后可分别精调",
        onDismiss = onDismiss,
        width = 460.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasButton(
                text = "创建主题",
                variant = AtlasButtonVariant.Primary,
                enabled = valid,
                onClick = {
                    val theme = createCustomTheme(trimmed)
                    store.settings = store.settings.copy(
                        customThemes = store.settings.customThemes + theme.encode(),
                        themeName = trimmed,
                    )
                    store.saveSettings()
                    Log.i("基于 Atlas 新建自定义主题 → $trimmed")
                    onCreated(trimmed)
                    onDismiss()
                },
            )
        },
    ) {
        AtlasTextField(
            value = name,
            onValueChange = { name = it },
            label = "主题名称",
            placeholder = "输入自定义主题名…",
            modifier = Modifier.fillMaxWidth(),
        )
        if (dup) Text("主题名称已被占用或属于内置主题，请换一个名字", fontSize = 11.5.sp, color = Theme.BadRed)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ThemeSwatch("Atlas", "浅色基线", AtlasThemes.ATLAS.light, false, null, Modifier.weight(1f))
            ThemeSwatch("Atlas", "深色基线", AtlasThemes.ATLAS.dark, false, null, Modifier.weight(1f))
        }
    }
}

/** 删除自定义主题的二次确认。 */
@Composable
internal fun DeleteThemeDialog(store: AppStore, name: String, onDismiss: () -> Unit) {
    AtlasDialog(
        title = "删除主题",
        onDismiss = onDismiss,
        width = 390.dp,
        actions = {
            AtlasButton("取消", variant = AtlasButtonVariant.Ghost, onClick = onDismiss)
            AtlasDangerButton(
                text = "确认删除",
                onClick = {
                    store.settings = store.settings.copy(
                        customThemes = store.settings.customThemes.filterNot {
                            CustomTheme.nameOf(it) == name
                        },
                        themeName = if (store.settings.themeName == name) AtlasThemes.NAME else store.settings.themeName,
                    )
                    store.saveSettings()
                    Log.i("删除自定义主题 → $name")
                    onDismiss()
                },
            )
        },
    ) {
        Text("确定删除自定义主题「$name」？该操作不可撤销。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}
