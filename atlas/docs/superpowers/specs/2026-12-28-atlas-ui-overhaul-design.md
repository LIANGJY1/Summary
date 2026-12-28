# Atlas 桌面端全局 UI 深度视觉重塑设计规格

日期：2026-12-28
方向：**方案 A — Linear × Raycast「精密现代桌面工作台」**
范围：Atlas 桌面端全局视觉体系（设计系统底座、主窗外壳、命令面板、预览/通用弹窗、题库、计划、Bug、工具、设置）。

---

## 1. 现状诊断与设计目标

现有 Atlas 桌面 UI 虽然经过多轮色彩与对比度校准，但整体视觉仍有明显“粗糙工程表单感”，核心根因有四点：
1. **Material 3 移动端默认控件主导桌面**：`MaterialTheme` 未定制 `Shapes` 与 `Typography`，全站充斥 `40dp` 全圆角药丸 `Button/OutlinedButton`、`56dp` 浮标 `OutlinedTextField` 与 `28dp` 笨重 `AlertDialog`。
2. **几何语言与组件实现割裂**：圆角从 `6dp` 到 `28dp` 混用；各页面各自编写按钮/胶囊（`PlanView`、`BugView`、`ToolsView`、`Common.kt`），四大主页面与设置页头部、密度、边框风格各不相同。
3. **表面层级偏平偏闷**：暗色模式缺少细腻的明度梯级与顶部微高光边界，浅色模式缺少通透的纸白浮卡投影；顶栏仅有裸文字 Logo 与纯文本导航，底部状态栏空荡却常驻占位。
4. **高频浮层缺少桌面精致度**：`Ctrl+K` 命令面板与预览浮层缺少无框通透搜索头、键盘键帽引导和平滑状态过渡。

### 不变边界
- **不修改** `core/` 业务数据协议、Markdown 存储格式、20 色 V2 主题序列化格式与既有 `ThemeSpec` 基准色值（`Atlas`、`黑曜`、`雪白` 继续满足全部 WCAG AA 对比度断言）。
- **不引入**网络能力、模型依赖或新增第三方 UI 库。
- **Android 兼容**：`app-android` 直接编译 `app/src/main/kotlin` 除 `Main.kt`/`WindowChrome.kt`/`ToolsView.kt`/`SettingsView.kt`/`platform/**` 外的全部源码，因此新增共享设计系统文件（`AtlasComponents.kt`、`AtlasBrandIcons.kt`）严禁引入 AWT/Swing 依赖。

---

## 2. 设计系统底座（`Theme.kt` + `Common.kt` + `AtlasComponents.kt`）

### 2.1 派生材质与边界语义（`AtlasPalette` / `Theme`）
在不改动 20 个持久化字段的前提下，新增派生语义 token：
- `Theme.IsDark: Boolean`：供组件区分暗色微高光描边与浅色微阴影。
- `Theme.Chrome: Color`：顶栏与侧栏外壳底色（深色略深于内容面形成静谧框架，浅色为干净浅灰纸面）。
- `Theme.BorderHairline: Color`：发丝级结构分隔线（深色 `onSurface` 7–8% 混合，浅色 `onSurface` 7–8% 混合，告别脏灰实线）。
- `Theme.BorderDefault: Color`：常规卡片、输入框与按钮边界。
- `Theme.TopHighlight: Color`：暗色卡片与主按钮顶部 1px 极淡亮边（~7–10% 白色叠加），制造 Linear 标志性的精密立体感；浅色透明。
- `Theme.Scrim: Color`：浮层遮罩色。

### 2.2 统一几何圆角与排版（`AtlasTheme`）
- 向 `MaterialTheme` 注入自定义 `Shapes`：
  - `extraSmall = 5.dp`（键帽、微标签）
  - `small = 7.dp`（按钮、输入框、导航项、菜单项）
  - `medium = 10.dp`（卡片、面板、下拉菜单）
  - `large = 12.dp`（弹窗、命令面板、侧滑抽屉）
  - `extraLarge = 14.dp`（大型预览浮层）
- 注入自定义 `Typography`：收敛桌面字号与行高，统一 CJK 光学垂直居中（`LineHeightStyle(Center, Trim.Both)`）用于按钮、胶囊、标签和单行控件。

### 2.3 桌面原语组件库（`atlas/ui/AtlasComponents.kt`）
新建纯 Compose 共享组件文件，替代全站零散的 M3 默认控件与重复实现：
- **`AtlasButton`（`Primary` / `Secondary` / `Ghost` / `Danger`；`Regular = 32dp` / `Compact = 28dp`）**：
  - `7dp` 微圆角、光学居中文字、平滑 `animateColorAsState` 悬停/按压过渡、可选前置 `14dp` 矢量图标、暗色顶部微高光边。
- **`AtlasIconButton`（`28dp` / `30dp`）**：统一图标按钮与选中/悬停胶囊底。
- **`AtlasTextField`**：`34dp` 单行桌面输入框与无浮标多行编辑框，内置前置图标槽、一键清除按钮、细腻聚焦边框光环（`1.25dp Theme.Focus`）。
- **`AtlasSegmentedControl`**：一体化凹槽分段控制器（用于浅/深切换、筛选栏、范围切换），带清晰激活抬升片。
- **`AtlasBadge` & `AtlasKeycap`**：状态胶囊与等宽键帽徽章（如 `Ctrl K`、`Esc`、`↵`）。
- **`AtlasDialog`**：`12dp` 圆角、干净标题区 + 发丝分隔 + 内容区 + 右对齐动作栏，取代 28dp `AlertDialog`。
- **`AtlasCard` / `AtlasPanel`**：`10dp` 圆角、暗色发丝边 + 微妙顶高光 / 浅色纯白面 + 柔和阴影，结束“16dp 大灰板套框”观感。
- **`AtlasPageHeader`**：统一全站页面头部（标题 + 可选状态计数徽标 + 单行副标题 + 右侧操作组）。
- **`AtlasEmptyState`**：统一空状态呈现（弱化图标徽章 + 标题 + 一行引导文案）。

---

## 3. 应用外壳、命令面板与通用浮层

### 3.1 主窗外壳（`Main.kt` + `WindowChrome.kt`）
- **44dp 一体化顶栏**：
  - 左侧：自定义精致几何 **Atlas Logo Mark**（`22dp` 圆角徽标内绘双折光/指南星几何图形）+ `Atlas` 品牌字标，配极细竖分隔。
  - 中左：统一胶囊导航槽，各页签配 `14dp` 极简线性矢量图标（题库 / 计划 / Bug / 工具）+ 文字，选中态平滑过渡。
  - 右侧：精致搜索触发条（放大镜图标 + `"搜索知识库…"` + 真实键帽 `Ctrl` `K`）+ 带图标的设置按钮（激活态清晰反馈）+ 现代精致窗控按钮（最小化 / 最大化 / 关闭）。
- **窗口外边界**：浮动窗口增加 `1dp` 细腻外框线（`BorderDefault`），解决暗色壁纸下无边框窗口融进背景的问题。
- **底部信息条与浮动 Toast**：状态栏收束为极克制的 `24dp` 轻底栏（左侧小圆点 + 条目数/当前库名，右侧静默提示）；Toast 升级为底部居中/右下角**浮动质感胶囊**（带成功/错误图标、阴影与淡入淡出动效），不再挤压状态栏文字。

### 3.2 `Ctrl+K` 命令面板（`CommandPalette.kt`）与预览浮层（`PreviewDialog.kt`）
- **Raycast 风格命令面板**：移除内部厚重 `OutlinedTextField`，改为顶置无框通透搜索头（`16dp` 放大镜 + 大字号干净输入 + 清除键 + `Esc` 键帽）→ 发丝分隔 → 高亮选中条与路径/章节徽标的结果列表 → 底部精致键盘导航提示栏（`↑↓` 选择 · `↵` 打开 · `复制上下文包` 紧凑按钮）。
- **预览浮层**：升级为 `12dp` 圆角统一标题条（文件图标 + 等宽路径 + 状态徽标 + `AtlasButton` 操作 + 图标关闭按钮），增强阅读区呼吸感。
- **首启建库页（`SetupView`）**：居中精装欢迎卡片（几何 Logo Mark + 清晰价值标语 + 紧凑路径选择栏 + 主操作按钮），告别原始横排大表单。

---

## 4. 六大核心页面精修

1. **题库页（`LearningView.kt`）**：
   - 左侧目录树：搜索框替换为 `AtlasTextField`（紧凑 32dp）；树节点选中态左侧增加 `2.5dp` 强调指示竖条 + 柔和选中底；收起/展开按钮改用 `AtlasIconButton`。
   - 右侧文档头部与工具栏：统一操作按钮为 `AtlasButton(Compact)` 与 `AtlasIconButton`，消除大药丸按钮挤压；状态筛选条与搜索范围切换采用 `AtlasSegmentedControl` / 统一 `AtlasSelectChip`；题目卡片圆角收敛至 `10dp`，暗色带细腻边界、浅色带微浮起层次，编辑/新建/移动/批量标签弹窗全部迁移至 `AtlasDialog` 与紧凑输入控件。
2. **计划页（`PlanView.kt`）**：
   - 顶部采用 `AtlasPageHeader` + `AtlasButton`（`Secondary` 新建分组 + `Primary` 新建任务）。
   - 进度总览卡改为更精致的横向指标带（百分比大字 + 细分完成/逾期/7天内指标胶囊 + 细长平滑进度条）。
   - 筛选栏升级为 `AtlasSegmentedControl`；任务分组卡片与右侧 `360dp` 备注抽屉采用统一 `10dp` 圆角、发丝分隔与 `AtlasButton`/`AtlasTextField`，任务编辑/分组弹窗换用 `AtlasDialog`。
3. **Bug 页（`BugView.kt`）**：
   - 顶部采用 `AtlasPageHeader` + `AtlasButton(Primary)`；状态筛选改用统一 `AtlasSelectChip`（带状态色点与计数）。
   - 工单卡片统一 `10dp` 圆角、精致边界与悬停微亮；粘贴工单与删除确认弹窗改用 `AtlasDialog` + `AtlasButton`。
4. **工具页（`ToolsView.kt` + `AaosDebugView.kt` + `CodexProxyView.kt` + `SogouImeView.kt`）**：
   - 左侧导航栏（`236dp`）改用 `Theme.Chrome` 底色、更清晰的分组标题（11sp 大写感微字距）与选中态过渡动画。
   - 右侧工作区头部高度、图标徽章、分类标签与描述统一节奏；内部所有 `Button`/`OutlinedButton`/`OutlinedTextField`/`AlertDialog` 全面升级为 `AtlasButton`/`AtlasTextField`/`AtlasDialog`。
   - `ToolOutputBox` 与 `AaosDebugView` 输出区升级为**现代终端风面板**（极暗/纯洁代码底 + 顶栏状态圆点 + 等宽标题 + `AtlasButton(Ghost, Compact)` 复制/清空动作）。
5. **设置页（`SettingsView.kt` + `SettingsScaffold.kt` + `ColorSettingsView.kt` + `TypographySettingsPage.kt` + `ThemeDialogs.kt`）**：
   - 左侧设置导航改用带极简图标的 `Theme.Chrome` 侧栏，去掉圆点占位；右侧采用统一 `AtlasPageHeader`、`10dp` `SettingsSection` 与 `AtlasButton`/`AtlasSegmentedControl`/`AtlasTextField`；配色页内置主题卡升级为精致迷你窗口预览缩略图（含顶栏、侧栏与内容线条预览）。

---

## 5. 验证与交付标准

1. **自动化测试**：桌面端 `gradle test` 全部通过（含 `ThemeContrastTest`、`ThemeDeriveTest`、`ThemeMdTest`、`ThemeSwitchTest`、`PlanStoreTest`、`BugStoreTest` 等所有既有测试）+ `gradle compileKotlin` 零错误。
2. **Android 共享编译验证**：运行 `app-android` `:app:compileDebugKotlin`（若本机具备 Android SDK）或源码静态检查，确保所有共享 UI 文件零 AWT/Swing 依赖、零编译破坏。
3. **文档同步**：更新 `atlas/PRD.md` 视觉章节摘要与附录 C 变更日志。
