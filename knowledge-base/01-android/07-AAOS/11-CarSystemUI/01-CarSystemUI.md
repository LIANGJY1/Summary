# CarSystemUI

> 从车机系统栏的定制与启动入手，结合通用 SystemUI 的窗口入口，定位依赖注入、窗口重建与输入恢复问题。

**Q1: [learning] 收到“车机页面改不动”的需求后，如何判断应改应用、SystemUI、CarService 还是车辆层？**

按从上到下的可改动性分四层：

1. **应用内容层**：车机应用自己的 Activity 或模板应用，负责呈现具体功能界面。
2. **系统窗口层**：车机 Launcher、SystemUI（系统栏、状态栏、通知、用户切换、音量、车控对话框等），本地实现位于 `packages/apps/Car/SystemUI/src/com/android/systemui/car/`，模块目录包括 systembar、statusbar、notification、userswitcher、volume、systemdialogs、toast、keyguard、cluster、hvac、voicerecognition、window（本地 AAOS13 源码核对）。
3. **系统服务层**：CarService 下的各服务，负责焦点、驾驶状态、UX 限制、投影、电源策略、占用区、输入等，代码在 `packages/services/Car/service/src/com/android/car/`（本地核对）。
4. **车辆与显示层**：VHAL、显示与电源策略。

改动前先分清面向整机的策略和单应用内容，再确认具体拥有者。SystemUI 或 Launcher 的职责不等于所有“车机通用外观”都归 WMS。窗口管理、系统 UI、CarService 与车辆控制是不同改动边界。

**Q2: [learning] AAOS 的 CarSystemUI 怎样通过 AppComponentFactory 接入车机组件？**

CarSystemUI 通过合并构建和 `AppComponentFactory` 替换依赖图来复用原生 SystemUI 启动流程，不需要 fork 原生源码。前提是目标 SystemUI 代码已通过 Dagger 暴露可替换的根组件边界。

1. CarSystemUI 在 manifest 声明 `CarSystemUIAppComponentFactory`。
2. 进程创建时，factory 将 Dagger 根组件替换为车机实现，例如 `CarGlobalRootComponent` 与 `CarWMComponent`。
3. 原生 `SystemUIService` 继续执行 `startServicesIfNeeded`，再由 Dagger 展开 `CoreStartable` 服务。
4. 这种方式把定制集中在依赖图边界。若目标代码尚未 Dagger 化或组件边界不稳定，就不能直接假设可用同一方式替换。
5. `CarSystemUIInitializer` 只为 system user 注入 `RootTaskDisplayAreaOrganizer`。此隔离与驾驶员用户的桌面内容不是一回事。
6. `car_service` 进程死亡不会按此机制直接杀死 CarSystemUI。客户端会经历 Binder 断连并尝试重连，依赖 CarService 的 UI 能力可能暂时不可用。排查时分别观察服务端重启和客户端恢复状态。

**Q3: [learning] CarSystemUI 将依赖注入接到 platform SystemUI 时，CarSysUIComponent 与 OEM Module 的扩展边界是什么？**

AAOS CarSystemUI 在其实现中扩展 platform SystemUI 的依赖图。新增绑定应沿既有子组件和 Module 接入，避免创建互不兼容的并行组件树。

1. **组件关系**：AAOS 13 的 CarSystemUI 使用 `CarSysUIComponent extends SysUIComponent` 将车辆专属绑定接到 platform SystemUI 组件层。
2. **OEM 扩展**：OEM 按项目扩展点添加 Binder 或 Dagger Module，并遵守现有依赖图生命周期。不要假定任何任意自建 component 都能替代宿主依赖图。
3. **排查绑定**：遇到 MissingBinding 或单例作用域错误，沿构造注入关系检查 binding 所属 Module、子组件安装位置和 scope。
4. **图形化工具**：仓库自带 daggervis 脚本可导出组件图，适合检查绑定关系。RRO 只能替换允许覆盖的资源，不能改变 Dagger 绑定。

**Q4: [learning] Android 17 的 SystemUI 有哪三个独立窗口入口，SceneContainer 为什么让“一张固定架构图”失效？**

状态栏（`TYPE_STATUS_BAR`，标题 `StatusBar`）、通知抽屉/锁屏主窗口（`TYPE_NOTIFICATION_SHADE`，标题 `NotificationShade`）与三按钮导航栏（`TYPE_NAVIGATION_BAR`）都通过各自的 `WindowManager.addView()` 路径创建，窗口由谁创建用 `dumpsys window` 确认，合成阶段再到 SurfaceFlinger Layers 按名称与时间找对应图层。一个窗口也可能产生多个 Layer，窗口名与 Layer 数没有一一对应。Android 17 同时保留 legacy shade（`super_notification_shade.xml` 根为 `NotificationShadeWindowView`）与 SceneContainer（Compose 与 View 混合树）两条路径，并有 `status_bar_ui_thread`、`notification_shade_ui_thread` 等专用线程开关——这些 flag 属于 Android 17 语境，AAOS13 的 SystemUI 只有 legacy 路径。AOSP tag 只能证明代码存在，目标产品是否执行由构建配置与运行时 flag 决定，分析前要用 `aflags list`、线程列表与窗口列表记录实际分支。Scene 开启后通知行仍走 View 体系（含 NSSL），所以通知列表观察点在两条路径下都要保留。

**Q5: [learning] CarSystemUI 或 TaskPanel 重启后界面空白、焦点或 rotary 失效，应检查哪些恢复与输入边界？**

这类问题通常来自服务重启后的状态恢复或焦点链路，不是单一的旋钮驱动故障。应分别检查 TaskPanel 创建、用户解锁、Keyguard、HUN 与列表焦点。

1. **面板空白**：SystemUI 崩溃重启后不一定再次收到 user unlock 事件，因此 TaskPanel/rootTask 创建时要检查当前用户是否已解锁，并在满足条件时重置面板。AOSP 修复线索包括 Bug 394411179。同类还包括 day/night 切换崩溃和车辆未连接时 Configuration 变化导致的空指针。
2. **ScalableUI 焦点**：新窗口管理下 TaskPanel 需独立焦点处理。AOSP `scalable_ui_task_focus` flag（Bug 422571603）用于灰度验证。缺失时嵌入任务可能无法接收按键或 rotary 焦点。
3. **Keyguard 与 rotary**：Keyguard 放开 rotary focus 后，若目标 View 仍处于 paused 状态，需先恢复 View 状态再请求焦点。Bug 263440452 是对应修复线索。
4. **排查顺序**：先确认目标窗口/TaskPanel 是否已创建，再确认用户解锁和窗口焦点，随后检查 Keyguard、HUN 与列表的焦点迁移，最后检查 CarInputManager/RotaryController 是否把输入路由到当前焦点。
