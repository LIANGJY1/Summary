# 第 18 章　CarUxRestrictions

[上一章](02-车机UI.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-Kanzi.md)

> 以 AAOS 13 的 CarDrivingStateService、CarUxRestrictionsManagerService 和 car-lib 为依据。

## 第1节　驾驶状态与分区限制

**Q1: [learning] 车速刚超过零就锁死所有界面，为什么应用不能自行硬编码驾驶限制？**

应用不能按车速自行决定界面限制，因为驾驶分心规则由车型与市场策略配置，应用应消费平台提供的 UX Restrictions。

应用与平台的职责边界如下：

1. **车辆状态**：CarDrivingStateService 根据车辆信号计算 Parked、Idling、Moving 等驾驶状态。
2. **限制策略**：CarUxRestrictionsManagerService 将驾驶状态和当前 restriction mode 映射为 UX 限制。
3. **应用行为**：应用监听 UX 限制并调整交互，不自行复制车速阈值或法规规则。
4. **驾驶状态用途**：只有确实与界面限制无关的功能才直接消费驾驶状态。界面是否要裁剪交互由 UX Restrictions 决定。

**Q2: [learning] AAOS 13 如何从挡位、驻车制动和车速推导驾驶状态？**

CarDrivingStateService 先找驻车证据，无法确认驻车时才看速度。零速本身不足以判定驻车。

1. 已收到 P 挡信号时判为 Parked。若支持的挡位明确不含 P 挡，服务可结合已收到的驻车制动信号判断驻车。
2. 无法确认驻车且未收到车速时判为 Unknown。
3. 已有速度时，零速判为 Idling，非零判为 Moving。因此等红灯和挂入 P 挡可能对应不同限制。

**Q3: [learning] 同一辆车上主驾与副驾的 UX 限制为何不同？**

AAOS 13 的 CarUxRestrictionsManagerService 按物理显示端口查找限制映射。同一驾驶状态下，不同端口可以采用不同规则。

1. 先从实际显示标识追到物理端口，避免用显示编号代替端口号。
2. 核对该端口对应的驾驶状态、速度区间和运行模式，比较两个屏幕的具体限制位。
3. 若只有一份未指定端口的映射，检查默认显示的匹配结果，不能据此推定副驾屏也使用同一规则。

## 第2节　规则解释与配置加载

**Q4: [learning] 配置 no_video 为何仍要求分心优化？**

AAOS 13 的限制配置中，只要 `uxr` 不是 `baseline`，系统就要求 `requiresDistractionOptimization` 为 true。设置成 false 也会自动提升。

1. **字段含义**：`uxr` 表示当前限制集合，`requiresDistractionOptimization` 表示前台 Activity 是否必须声明已按受限驾驶体验设计。
2. **一致性规则**：`baseline` 表示没有具体限制位。任一非 baseline 限制都要求 Activity 满足分心优化声明。
3. **配置结果**：需要 false 的状态必须配置 baseline。否则系统自动要求分心优化，避免配置标记与实际限制冲突。

**Q5: [learning] 车型切换后限制配置未生效，restriction mode 为何需要独立于驾驶状态？**

Restriction mode 选择同一驾驶状态下要使用的规则集合，DrivingState 则表示车辆的 Parked、Idling 或 Moving 状态。两者是独立维度。

1. **运行时模式**：`CarUxRestrictionsManager.setRestrictionMode()` 选择当前配置中具名的 restriction mode，例如 passenger mode，使同一驾驶状态可使用另一套限制。
2. **规则配置更新**：`saveUxRestrictionsConfigurationForNextBoot()` 持久化新的配置，不会立即替换正在使用的规则。更新后的配置要等 Car Service 重启且车辆处于 Parked 后加载。
3. **权限与验收**：保存配置需要 `Car.PERMISSION_CAR_UX_RESTRICTIONS_CONFIGURATION`。分别验证模式切换结果与持久化规则的加载时机，不要把两类 API 当成同一操作。

**Q6: [learning] AAOS 13 读取驾驶限制配置失败时怎样回退？**

CarUxRestrictionsManagerService.loadConfig 优先读取正式持久化配置，再尝试 XML。两者均不可用才采用 createDefaultConfig 的硬编码规则。

1. **Parked 和 Idling**：默认使用基线限制，不要求分心优化。
2. **Moving 和 Unknown**：默认规则要求分心优化并设置全限制。规则定义与启动期间是否已经分发状态需分别检查。
3. **升级排查**：对照加载日志、车型资源和实际驾驶状态。全限制也可能来自有效配置，不能单凭结果断定配置读取失败。

**Q7: [learning] 车型覆盖了驾驶限制 XML，为什么运行规则没变？**

资源覆盖只会改变 XML 来源，正在运行的规则可能来自正式持久化配置。按 AAOS 13 的实际加载顺序排查。

1. 用 `cmd overlay list` 确认目标资源覆盖是否启用，再核对替换后的 car_ux_restrictions_map.xml。
2. 检查是否存在优先于资源配置的正式文件，以及暂存配置是否在驻车条件下完成晋升。
3. 用 `dumpsys car_service --services CarUxRestrictionsManagerService` 查看当前规则和限制，逐项对齐目标显示端口、模式、驾驶状态和速度区间。

**Q8: [learning] AAOS 13 的 FULLY_RESTRICTED 组合了哪些限制？**

CarUxRestrictions 将九项限制组合成 FULLY_RESTRICTED。应用按限制位裁剪内容，仍可保留合规界面。

1. **手动输入**：NO_DIALPAD、NO_FILTERING 和 NO_KEYBOARD 分别限制拨号盘、字符过滤和手动文本输入。
2. **动态内容与设置**：NO_VIDEO 限制视频及每秒超过一帧的动画，NO_SETUP 限制设置操作。
3. **消息内容**：NO_TEXT_MESSAGE 禁止显示消息，NO_VOICE_TRANSCRIPTION 禁止显示语音转录。
4. **数量限制**：LIMIT_STRING_LENGTH 限制字符串长度，LIMIT_CONTENT 限制累计内容数与层级。通过 getMaxRestrictedStringLength、getMaxCumulativeContentItems 和 getMaxContentDepth 读取实际上限。

## 第3节　页面响应与活动拦截

**Q9: [learning] 页面只在 onCreate 读取 UX 限制，行驶后仍可操作，应用应监听什么？**

应用只在 `onCreate()` 读取一次限制会漏掉之后的驾驶状态变化。应注册 `OnUxRestrictionsChangedListener` 并在界面相关事件中更新内容。

1. **订阅更新**：使用 `CarUxRestrictionsManager.registerListener()` 监听新限制，并在初始化时调用 `getCurrentCarUxRestrictions()` 获取当前值。
2. **解释结果**：检查 `isRequiresDistractionOptimization()` 判断 Activity 是否需要分心优化，再检查 `getActiveRestrictions()` 判断应裁剪哪些具体功能。
3. **更新时机**：限制变化时立即更新可见界面，不以 Activity 是否刚创建或是否收到窗口可见性回调作为唯一触发条件。

**Q10: [learning] distractionOptimized 能保证行驶中启动吗？**

`distractionOptimized` 元数据让平台知道某个 Activity 声明自己可在受限驾驶状态运行。它不是运行时合规证明，也不代表该 Activity 自动获准启动。

1. **声明位置**：将 `<meta-data android:name="distractionOptimized" android:value="true"/>` 放在对应的 `<activity>` 中。省略时平台按未声明处理，该 Activity 在 UX 限制要求分心优化时可能被阻止。
2. **声明范围**：应用可只将符合要求的 Activity 标为 distraction optimized。其他 Activity 可在驻车等不受限状态提供不同体验。
3. **阻断排查**：先核对目标 Activity 的包名、清单合并结果和元数据位置，再检查当前 UX 限制及系统阻断策略。平台只检查声明，实际界面是否符合要求由应用审查和发行流程负责。

按目标 Activity、当前显示和实际限制状态分别验证。某个页面获准显示不意味着其跳转目标或输入操作也获准。

**Q11: [learning] 行驶中 Activity 被全屏遮罩挡住，系统如何判定和阻断？**

当目标显示要求分心优化时，CarPackageManagerService 会检查前台 Activity 是否符合要求。未通过时，系统可启动产品配置的阻断界面。

1. 核对遮罩所在显示及其当前限制，确认是否要求分心优化。
2. 检查实际前台任务和 Activity 的包名、组件名与系统判定结果。应用内不同 Activity 可以有不同资格。
3. 核对阻断组件和任务栈。被遮罩的页面可能仍保留在栈中，不能把失去可见性当作进程退出。

**Q12: [learning] 收到新的驾驶限制后，怎样更新已经显示的页面？**

从当前业务状态和最新限制共同生成页面，同时更新可见控件和操作入口。

1. 限制收紧时取消不再允许的交互，检查弹窗、快捷入口和正在执行的操作，避免只隐藏主按钮。
2. 保留与限制无关的选择和浏览位置。解除限制时按最新业务状态恢复，避免直接回放旧界面。
3. 后台期间若暂停监听，再次可见时先同步当前限制，防止短暂展示旧操作。

## 第4节　内容限制与交互设计

**Q13: [learning] 视频、长文本和多层列表分别怎样降级？**

按当前限制位和参数缩短注视与操作时间，避免在应用中固定一套通用页数或字数。

1. **视频**：禁止视频时停止视频显示，保留允许的静态信息。音频能否继续需另查播放策略。
2. **长文本**：按字符串上限提炼关键信息，禁止展示的消息不能只做截断。
3. **多层列表**：按累计项目数和深度精简任务，无法在限额内完成的设置推迟到允许操作时。

**Q14: [learning] 驾驶员需要操作高频功能却不应盯屏，语音和物理控件各解决什么风险？**

语音可以减少手动输入，物理控件能降低视觉定位成本。两者仍可能分散驾驶员注意力。

1. **语音**：适合目的地搜索等文字输入，识别不确定时用简短确认，避免连续多轮纠错。
2. **按键与旋钮**：音量等高频调整可通过固定位置、触觉反馈和明确档位降低注视需求。
3. **限制边界**：更换输入方式后仍要检查操作是否允许，例如不能通过语音入口重新展示受限的长文本。

**Q15: [learning] 倒车影像、车速显示和音量限制同时影响页面时，如何纳入 UI 安全设计？**

页面应分别处理显示抢占、交互限制与声音策略，恢复时重新检查三者。

1. 倒车影像按产品策略抢占显示时，暂停被覆盖页面的交互。
2. 覆盖结束后，按最新驾驶限制决定还能展示哪些控件，避免恢复旧的可操作状态。
3. 提示音按音频焦点、静音和音量策略处理，不能用页面是否可见推断声音是否可播。

## 第5节　异常复现与验收

**Q16: [learning] 调试车机上的驾驶限制异常放宽，如何核对测试环境？**

AAOS 13 的 CarUxRestrictionsManagerService 包含受构建类型和签名限制的调试分发逻辑。先比较真实驾驶状态与下发结果。

1. 查看 CarDrivingStateService 的实际驾驶状态，对照 CarUxRestrictionsManagerService 的显示端口、模式和当前限制。
2. 检查调试构建是否停用了限制变化分发。该分支会先分发模拟驻车结果，再暂停后续变化通知。
3. 恢复正常分发后，服务按当前驾驶状态重算限制。用相同配置复测状态转移，排除测试环境干扰。

**Q17: [learning] UX 限制功能通过了驻车测试却在路测失效，怎样按配置到交互构造验证？**

按“配置 → 系统 → 应用 → 交互”四层构造用例并留证据：

1. **配置层**：列出所有驾驶状态与每个限制模式下的预期行为，检查映射表是否覆盖了全部状态与显示（含附加显示的端口映射）。
2. **系统层**：实车或模拟环境制造状态转移（驻车、怠速、起步、停车），抓服务状态确认限制回调值与配置一致，并单独验证配置读取失败时的全限制兜底。
3. **应用层**：确认声明完整、监听持续有效、进入受限形态与退出受限形态都做了断言（截图或状态日志）。
4. **交互层**：受限形态下走一遍全部可交互元素，确认没有残留的视频播放、可滚动长列表或多级入口。
