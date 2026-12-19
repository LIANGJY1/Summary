# CarSettings

> 车机设置沿用设置页、设置项和控制器这些概念。许多页面由 SettingsFragment 组织，PreferenceController 负责具体设置项的状态与交互。对照手机 Settings 时，重点检查车端的驾驶限制、用户和目标屏幕。依据为 Android Open Source Project 的 Car Settings 概览。

**Q1: [learning] 行驶中需要开放语音设置入口，哪些界面可以通过配置豁免 UX 限制？**

行驶时要开放设置入口，应按 Car Settings 的 UX 豁免配置逐级放行所需 preference，而不是关闭全局驾驶限制。

1. **配置对象**：`config_ignore_ux_restrictions` 中列出允许行驶时操作的 preference key。每个 key 必须对应实际设置项。
2. **省略行为**：未列入 `config_ignore_ux_restrictions` 的 preference 仍按 Car Settings 默认 UX 限制处理。仅放行深层 preference 本身不一定能到达该页面，进入路径上的父 preference 也要按需要列入配置。
3. **变更审查**：名单应保持最小且可审计，每项都要有产品和合规依据，并在发布配置中验证实际导航路径。

**Q2: [learning] 副驾触屏被锁或后排屏输入异常，显示触控设置与输入类型声明如何配合？**

触控锁定配置按显示标识作用于目标屏幕。从 Android 14 起，occupant zone 与显示类型的输入映射还必须显式声明其输入类型。

1. **显示锁定**：CarSettings 保存显示唯一标识，匹配后限制该显示的触摸输入。必须验证标识指向目标屏幕，不能只按座位名称推断。
2. **Android 14 输入映射**：`config_occupant_display_mapping` 中每个关联的 occupant zone/display type 都必须指定至少一种输入类型。无输入设备时使用 `INPUT_TYPE_NONE`。
3. **无输入含义**：`INPUT_TYPE_NONE` 表示该映射不关联输入设备，不等于系统自动锁定显示。产品应为该显示明确设计并验证可用的其他交互通道。
