package atlas.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import atlas.core.Log

/** 内置主题与用户主题管理；内置主题不提供编辑和删除入口。 */
@Composable
fun ColorSettingsPage(store: AppStore, onBack: () -> Unit) {
    val ui = atlasUiTokens()
    var editingTheme by remember { mutableStateOf<String?>(null) }
    var deletingTheme by remember { mutableStateOf<String?>(null) }
    var showCreateTheme by remember { mutableStateOf(false) }
    val custom = store.settings.customThemes.mapNotNull { CustomTheme.decode(it) }
    val dark = store.settings.darkTheme

    fun selectTheme(name: String) {
        store.settings = store.settings.copy(themeName = name)
        store.saveSettings()
        Log.i("切换配色主题 → $name")
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ui.spacing.page),
        verticalArrangement = Arrangement.spacedBy(ui.spacing.section),
    ) {
        Column(
            Modifier.widthIn(max = 980.dp).fillMaxWidth().align(Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(ui.spacing.section),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsBackButton(onBack)
                Text("配色主题", style = ui.typography.pageTitle, color = Theme.MdH1)
            }

            SettingsSection("内置主题", "主题皮肤与浅深模式分别选择；当前模式下的预览会即时生效。") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AtlasThemes.ALL.forEach { definition ->
                        val sameNameCustomExists = custom.any { it.name == definition.name }
                        ThemeSwatch(
                            label = definition.name,
                            sub = when {
                                sameNameCustomExists && store.settings.themeName == definition.name -> "同名自定义主题生效"
                                dark -> "深色"
                                else -> "浅色"
                            },
                            spec = definition.spec(dark),
                            active = store.settings.themeName == definition.name && !sameNameCustomExists,
                            onClick = { selectTheme(definition.name) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            SettingsSection("我的主题", "自定义主题会保存在本机；内置主题始终保留为安全基线。") {
                SettingsActionRow {
                    OutlinedButton(onClick = { showCreateTheme = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) { Text("基于 Atlas 新建", fontSize = 12.sp) }
                }
                if (custom.isEmpty()) {
                    Text("还没有自定义主题。可复制 Atlas 后分别调整浅色与深色。", fontSize = 11.sp, color = Theme.Muted)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        custom.forEach { theme ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ThemeSwatch(label = theme.name, sub = if (dark) "深色" else "浅色", spec = theme.spec(dark), active = store.settings.themeName == theme.name, onClick = { selectTheme(theme.name) }, modifier = Modifier.weight(1f))
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    androidx.compose.material3.TextButton(
                                        onClick = { editingTheme = theme.name },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    ) { Text("编辑", fontSize = 12.sp, color = Theme.Accent) }
                                    androidx.compose.material3.TextButton(
                                        onClick = { deletingTheme = theme.name },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    ) { Text("删除", fontSize = 12.sp, color = Theme.BadRed) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateTheme) CreateThemeDialog(
        store = store,
        onCreated = { editingTheme = it },
        onDismiss = { showCreateTheme = false },
    )
    deletingTheme?.let { name -> DeleteThemeDialog(store, name) { deletingTheme = null } }
    editingTheme?.let { name ->
        ThemeEditDialog(store = store, themeName = name, onDismiss = { editingTheme = null })
    }
}
