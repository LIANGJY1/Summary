# 第 34 章　CarSystemUI

[上一章](../08-倒车与环视/02-影像切换.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../10-CarLauncher/01-CarLauncher.md)

## 第1节　定制边界与组件装配

**Q1: [learning] 如何判断车机界面改动是否属于 CarSystemUI？**

先确认谁创建界面，再查谁决定它的行为。系统栏、通知和锁屏通常由 CarSystemUI 呈现，业务页面和桌面内容分别由应用与 CarLauncher 维护。

1. **界面内容**：修改状态栏图标、音量面板或空调面板，先查 packages/apps/Car/SystemUI 中对应的模块。
2. **窗口行为**：系统栏遮挡应用时，先查窗口边界与 Insets，再区分应用适配问题和 WMS 布局策略。
3. **车辆状态**：若空调面板显示值错误，先核对 CarService 的属性回调与 VHAL 上报值，再判断是否需要修改界面绑定。

依据为 AAOS 13 的 CarSystemUI 与 packages/services/Car。

**Q2: [learning] AAOS 13 如何在 SystemUI 启动时装配车机组件？**

CarSystemUI 通过清单中的 AppComponentFactory 选择车机初始化器。初始化器构建车机 Dagger 依赖图，后续仍沿用 SystemUI 的服务启动流程。

1. CarSystemUIAppComponentFactory.createSystemUIInitializer() 返回 CarSystemUIInitializer。
2. 初始化器通过 DaggerCarGlobalRootComponent.builder() 创建根组件，并在准备 CarSysUIComponent 时初始化车机窗口管理组件。
3. 只有系统用户进程会得到 RootTaskDisplayAreaOrganizer。其他用户获得空的 Optional，不能假定每个用户都能组织根任务。
4. SystemUIService 通过 startServicesIfNeeded() 启动依赖图中注册的 CoreStartable。

依据为 AAOS 13 CarSystemUIAppComponentFactory.java 与 CarSystemUIInitializer.java。

**Q3: [learning] CarSystemUI 新组件缺少 Dagger 绑定怎么查？**

沿报错中的依赖链找到第一个无法提供的类型，再确认提供它的模块是否安装在请求方可见的组件中。AAOS 13 的 CarSysUIComponent 扩展 SysUIComponent，车机绑定应接入现有依赖图。

1. 核对构造注入或提供方法的类型、限定符和返回值。
2. 检查 Module 的安装位置。父组件不能直接取得只存在于子组件中的绑定。
3. 核对作用域与组件生命周期。作用域不兼容和绑定缺失需要分别处理。

例如组件只在车机分支提供，绑定却安装在未被该构建采用的模块中，即使实现类存在也无法注入。RRO 只能替换允许覆盖的资源，不能补充 Dagger 绑定。

## 第2节　窗口与重启恢复

**Q4: [learning] 如何区分 SystemUI 的状态栏、通知面板和导航栏窗口？**

先从 WMS 确认窗口类型和所属进程，再用对应时间的 SurfaceFlinger 图层确认显示结果。一个窗口可以产生多个图层。

1. TYPE_STATUS_BAR 对应状态栏。
2. TYPE_NOTIFICATION_SHADE 对应通知面板及相关锁屏内容。
3. TYPE_NAVIGATION_BAR 对应导航栏，具体窗口取决于显示和导航模式。

以上是 AOSP SystemUI 的常见分工。AAOS 13 还会通过车载系统栏组件管理多个显示，排查时用 `dumpsys window` 按显示 ID 和窗口类型查找，避免只按手机端窗口标题匹配。

**Q5: [learning] CarSystemUI 重启后 TaskPanel 为何空白？**

在使用 TaskPanel 的产品上，用户可能早已解锁。重启后的 CarSystemUI 若只等待下一次解锁事件，就可能错过面板初始化时机。

1. 对齐用户解锁与 SystemUI 进程启动时间，确认面板所属用户和显示。
2. 创建 TaskPanel 或根任务时主动读取当前解锁状态，同时订阅后续变化。重复回调需避免重复创建任务。
3. 若根任务已经存在，再核对嵌入任务是否恢复、窗口边界和图层是否可见。

AOSP 问题 394411179 是这一恢复路径的排查线索。若画面已恢复但旋钮无效，应转查输入焦点。

让宿主重启而被嵌入任务保持存活，对照旧任务是否重新分派给新监听器、宿主 Surface 是否创建和图层是否重新挂接。不要只验证冷启动。

**Q6: [learning] TaskPanel 已显示却不响应旋钮，怎样定位焦点丢失？**

先区分事件未送达窗口，还是已经到达窗口但控件未恢复焦点。面板可见不能证明嵌入任务或内部列表已取得焦点。

1. 核对 CarInputManager 与旋钮控制器记录的目标显示和事件。
2. 在采用 Scalable UI 的产品上，检查 TaskPanel 自身的任务焦点及 scalable_ui_task_focus 开关。相关 AOSP 问题为 422571603。
3. 对齐锁屏或悬浮通知退出的时间。若目标视图仍处于暂停状态，应先恢复交互，再请求旋钮焦点。相关 AOSP 问题为 263440452。

如果 CarService 同时发生重启，还要核对 Binder 重连和输入监听恢复记录，不能据此直接判定 CarSystemUI 也已重启。
