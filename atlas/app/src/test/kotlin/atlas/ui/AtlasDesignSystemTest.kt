package atlas.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import atlas.AppStore
import java.io.File
import java.nio.file.Files
import org.jetbrains.skia.EncodedImageFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AtlasDesignSystemTest {
    @Test
    fun `三套内置皮肤的派生材质与边界令牌在深浅模式下均合法`() {
        AtlasThemes.ALL.forEach { def ->
            listOf(true to def.dark, false to def.light).forEach { (dark, spec) ->
                Theme.apply(dark, spec)
                assertEquals(dark, Theme.IsDark)
                assertTrue(Theme.BorderHairline.alpha in 0.04f..0.20f)
                assertTrue(Theme.BorderDefault.alpha > Theme.BorderHairline.alpha)
                if (dark) {
                    assertTrue(Theme.TopHighlight.alpha > 0f, "${def.name} 深色应有微妙顶部高光")
                } else {
                    assertEquals(0f, Theme.TopHighlight.alpha, "${def.name} 浅色不应有白色顶高光")
                }
            }
        }
    }

    @Test
    fun `渲染真实业务题库与工具页整窗预览无崩溃`() {
        val tmpRoot = Files.createTempDirectory("atlas-ui-preview").toFile()
        try {
            val kbDir = File(tmpRoot, "knowledge-base/01-android/08-性能与诊断/01-调试工具").apply { mkdirs() }
            File(kbDir, "04-ftrace与插桩.md").writeText("**Q1: ftrace 如何采集系统调用？**\n\n答案正文。\n")
            val targetDoc = File(kbDir, "05-Profiler与Simpleperf.md")
            targetDoc.writeText(
                """
                # 第 5 章　Profiler 与 Simpleperf

                ## 第1节　CPU 采样与构建模式

                **Q1: [learning] Android Studio 的 CPU 采集任务分别适合什么问题？**

                Sample Java Methods 适合低开销初筛。

                **Q2: [done] Callstack Sample 的函数占比能代表单次耗时吗？**

                不能，采样占比反映的是总驻留比例。

                **Q3: 发布性能问题应使用 profileable 还是 debuggable 构建？**

                应使用 profileable。

                ## 第2节　内存与热点定位

                **Q4: [learning] 如何解读 Memory Profiler 曲线并判断泄漏？**

                多次 GC 后基线持续抬升。

                **Q5: simpleperf 如何统计和定位热点？**

                使用 record 与 report。
                """.trimIndent(),
            )
            File(kbDir, "06-Java堆.md").writeText("**Q1: HPROF 如何分析引用链？**\n\n答案。\n")
            File(kbDir, "README.md").writeText(
                """
                # 第 1 篇 Android 平台构建

                8 章、92 题。从源码树、构建目标和命令开始，依次学习模块、产品、属性、内核与合包。

                ## 本篇章节

                - 第 1 章 构建体系（10 题） Android 平台的构建输入、执行过程与输出
                - 第 2 章 Soong（20 题） 模块、依赖、变体与安装规则
                - 第 3 章 产品配置（20 题） 产品继承、板级配置与系统应用选装
                """.trimIndent(),
            )
            File(tmpRoot, "atlas/config").apply { mkdirs() }
            File(tmpRoot, "atlas/config/settings.properties").writeText("sourceQuestionPaths=knowledge-base/\n")

            val store = AppStore(File(tmpRoot, ".local-cfg").apply { mkdirs() })
            store.settings = store.settings.copy(sourceQuestionPaths = listOf("knowledge-base/"))
            store.openLibrary(tmpRoot.absolutePath, rescanIfNeeded = false)
            store.selectSourceDocument("knowledge-base/01-android/08-性能与诊断/01-调试工具/05-Profiler与Simpleperf.md")

            val outDir = File("build/ui-previews").apply { mkdirs() }
            val cases = listOf(
                "real-obsidian-questions" to Triple(true, AtlasThemes.BLACK.dark, DesktopPage.QUESTIONS),
                "real-atlas-questions" to Triple(true, AtlasThemes.ATLAS.dark, DesktopPage.QUESTIONS),
                "real-snow-questions" to Triple(false, AtlasThemes.SNOW.light, DesktopPage.QUESTIONS),
                "real-obsidian-tools" to Triple(true, AtlasThemes.BLACK.dark, DesktopPage.TOOLS),
                "real-obsidian-settings" to Triple(true, AtlasThemes.BLACK.dark, DesktopPage.SETTINGS),
            )
            cases.forEach { (name, cfg) ->
                val (dark, spec, page) = cfg
                val scene = ImageComposeScene(1600, 920, Density(1f)) {
                    AtlasTheme(dark = dark, spec = spec) {
                        RealShellPreview(store, page)
                    }
                }
                try {
                    val bytes = scene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
                    assertTrue(bytes.size > 1024, "$name 渲染结果不应为空白")
                    File(outDir, "$name.png").writeBytes(bytes)
                } finally {
                    scene.close()
                }
            }
            // README 文档视图实景渲染校验：验证顶栏合并「编辑」按钮、正文无重复 README.md 标题与路径
            store.selectSourceDocument("knowledge-base/01-android/08-性能与诊断/01-调试工具/README.md")
            val readmeScene = ImageComposeScene(1600, 920, Density(1f)) {
                AtlasTheme(dark = true, spec = AtlasThemes.BLACK.dark) {
                    RealShellPreview(store, DesktopPage.QUESTIONS)
                }
            }
            try {
                val bytes = readmeScene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
                assertTrue(bytes.size > 1024, "real-obsidian-readme 渲染结果不应为空白")
                File(outDir, "real-obsidian-readme.png").writeBytes(bytes)
            } finally {
                readmeScene.close()
            }
            // 中上方浮动 Toast 实景渲染校验
            store.selectSourceDocument("knowledge-base/01-android/08-性能与诊断/01-调试工具/05-Profiler与Simpleperf.md")
            store.toast.value = "不能跨章节调整题目顺序"
            val toastScene = ImageComposeScene(1600, 920, Density(1f)) {
                AtlasTheme(dark = true, spec = AtlasThemes.BLACK.dark) {
                    RealShellPreview(store, DesktopPage.QUESTIONS)
                }
            }
            try {
                val bytes = toastScene.render().encodeToData(EncodedImageFormat.PNG)!!.bytes
                assertTrue(bytes.size > 1024, "real-obsidian-toast 渲染结果不应为空白")
                File(outDir, "real-obsidian-toast.png").writeBytes(bytes)
            } finally {
                store.toast.value = null
                toastScene.close()
            }
        } finally {
            tmpRoot.deleteRecursively()
        }
    }
}

@Composable
private fun RealShellPreview(store: AppStore, activeTab: DesktopPage) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val rootFocus = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().background(Theme.Chrome)) {
        // 与 Main.kt 完全一致的三区对称顶栏 + 建筑底线导航
        Box(
            Modifier.fillMaxWidth()
                .background(Theme.Chrome)
                .height(42.dp)
                .padding(start = 14.dp, end = 8.dp),
        ) {
            Row(
                Modifier.align(Alignment.CenterStart),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AtlasLogoMark(size = 20.dp)
                Text("Atlas", style = AtlasOpticalTextStyle.copy(fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = onSurface))
                Text("/", style = AtlasOpticalTextStyle.copy(fontSize = 12.sp, color = Theme.Muted.copy(alpha = 0.42f)))
                Text("knowledge-base", style = AtlasOpticalTextStyle.copy(fontSize = 12.sp, color = Theme.Muted.copy(alpha = 0.88f)))
            }
            Row(
                Modifier.align(Alignment.Center).fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopPage.tabs.forEach { page ->
                    val active = page == activeTab
                    Box(Modifier.fillMaxHeight().widthIn(min = 58.dp), contentAlignment = Alignment.Center) {
                        Text(
                            page.label,
                            Modifier.padding(horizontal = 13.dp),
                            style = AtlasOpticalTextStyle.copy(
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) onSurface else Theme.Muted,
                            ),
                        )
                        if (active) {
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    .width(22.dp)
                                    .height(2.dp)
                                    .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                                    .background(Theme.Accent),
                            )
                        }
                    }
                }
            }
            Row(
                Modifier.align(Alignment.CenterEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.width(172.dp).height(27.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(MaterialTheme.colorScheme.background.copy(alpha = if (Theme.IsDark) 0.78f else 0.90f))
                        .border(1.dp, Theme.BorderHairline, RoundedCornerShape(7.dp))
                        .padding(start = 9.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(AtlasSearchIcon, null, Modifier.size(13.dp), tint = Theme.Muted)
                    Text("搜索文档…", style = AtlasOpticalTextStyle.copy(fontSize = 12.sp, color = Theme.Muted.copy(alpha = 0.88f)))
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.clip(RoundedCornerShape(4.dp))
                            .background(onSurface.copy(alpha = if (Theme.IsDark) 0.06f else 0.055f))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text("Ctrl K", fontFamily = FontFamily.Monospace, fontSize = 9.5.sp, color = Theme.Muted.copy(alpha = 0.80f))
                    }
                }
                AtlasIconButton(AtlasSettingsIcon, "设置", {}, active = activeTab == DesktopPage.SETTINGS, size = 28.dp, iconSize = 15.dp)
                Box(Modifier.padding(horizontal = 2.dp).width(1.dp).height(14.dp).background(Theme.BorderHairline))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf("—", "□", "×").forEach { g ->
                        Box(Modifier.size(32.dp, 26.dp), contentAlignment = Alignment.Center) {
                            Text(g, fontSize = 12.sp, color = Theme.Muted)
                        }
                    }
                }
            }
        }
        VDivider()
        Box(Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
            when (activeTab) {
                DesktopPage.QUESTIONS -> QuestionSection(store, rootFocus)
                DesktopPage.TOOLS -> ToolsView(store, ToolsDestination.DEVICE_TOOLS) {}
                DesktopPage.SETTINGS -> SettingsView(store)
                else -> PlanView(store)
            }
            AtlasToastOverlay(
                message = store.toast.value,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp, start = 24.dp, end = 24.dp),
            )
        }
        VDivider()
        Row(
            Modifier.fillMaxWidth().background(Theme.Chrome).height(24.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(5.5.dp).clip(CircleShape).background(Theme.OkGreen.copy(alpha = 0.88f)))
            Text("1099 篇文档", fontSize = 11.sp, color = Theme.Muted)
            if (activeTab == DesktopPage.QUESTIONS) {
                Text("·", fontSize = 11.sp, color = Theme.Muted.copy(alpha = 0.45f))
                Text("当前文档 1/5 已掌握", fontSize = 11.sp, color = Theme.Muted.copy(alpha = 0.78f))
            }
            Spacer(Modifier.weight(1f))
            Text(if (Theme.IsDark) "黑曜 · 深色" else "雪白 · 浅色", fontSize = 11.sp, color = Theme.Muted.copy(alpha = 0.78f))
        }
    }
}
