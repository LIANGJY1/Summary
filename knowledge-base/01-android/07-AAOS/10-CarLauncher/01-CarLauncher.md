# 第 35 章　CarLauncher

[上一章](../09-CarSystemUI/01-CarSystemUI.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-通话卡片.md)

## 第1节　用户入口与应用列表

**Q1: [learning] CarLauncher 如何分工处理桌面、应用列表和地图？**

AAOS 13 将 HOME、应用选择和地图显示分开处理。三者可以独立出现故障。

1. CarLauncher 承接 HOME，管理桌面布局和卡片。
2. AppGridActivity 展示当前用户可用的应用及媒体入口。
3. TaskView 在桌面内显示独立的地图任务，地图 Activity 仍由任务管理系统调度。

这是 AOSP 的参考设计。OEM 可以替换 HOME 实现，排查前应先确认当前用户实际运行的桌面组件。

**Q2: [learning] [tags:系统启动] AAOS 13 如何为指定用户和屏幕选择 HOME？**

系统先按用户和显示区域解析 HOME，再按普通 Activity 启动规则创建或复用页面。只有解析结果指向 CarLauncher，系统才会启动它。

1. **构造请求**：常规主屏请求使用 ACTION_MAIN 和 CATEGORY_HOME。次显示区域可能使用 CATEGORY_SECONDARY_HOME，受显示策略和用户条件限制。
2. **解析候选**：未显式指定组件时，系统通过 PMS 解析该用户下已启用的匹配组件。MAIN 是动作，HOME 标识桌面类别，DEFAULT 用于需要默认类别的隐式匹配。声明过滤器只提供候选资格。
3. **启动或复用**：ActivityStartController 将请求交给 ActivityStarter。若需新建应用进程，AMS 经 ProcessList 请求 Zygote 创建进程，进程 attach 后才能接收启动事务。

桌面未出现时，先查目标用户的 HOME 解析结果，再查对应显示上的任务与进程记录。依据为 AAOS 13 的 RootWindowContainer、ActivityTaskManagerService、ActivityStartController 与 CarLauncher 的 AndroidManifest.xml。

**Q3: [learning] 车机桌面如何响应用户、显示屏与驾驶状态变化？**

桌面应按当前用户和目标屏幕更新入口，再按驾驶限制调整交互。各项状态由对应系统服务提供，桌面只维护自己的展示与启动请求。

1. **切换用户**后重新查询该用户可用的组件，避免展示上一用户的应用和数据。
2. **切换屏幕**时核对目标显示、乘员和电源状态。系统栏归 CarSystemUI，跨窗口焦点由 WMS 管理。
3. **驾驶状态变化**时根据当前 UX 限制更新可用操作。平台仍会校验启动请求，按钮可点击不代表目标 Activity 一定能启动。

## 第2节　工作区与应用启动

**Q4: [learning] [tags:系统启动] CarLauncher 和 Launcher3 如何组织桌面？**

AAOS 13 的 CarLauncher 以卡片和嵌入任务组织首页，Launcher3 以工作区内的分页网格摆放条目。两者的布局数据不能直接互换。

1. CarLauncher 通过 HomeCardModule 提供卡片，用 TaskView 承载地图。调整地图区域要同时检查宿主容器与嵌入任务的边界。
2. Launcher3 的 Workspace 包含多个页面。图标、文件夹和小组件按页面、单元格坐标及跨度定位，拖拽时需检查目标位置是否被占用。

检查一个图标缺失时，先核对目标用户下可解析的启动 Activity，再查列表过滤和桌面布局。若只有嵌入地图空白，则应转查任务宿主链路。

依据为 AAOS 13 CarLauncher.java 与 AOSP Launcher3 的 Workspace、CellLayout。

**Q5: [learning] [tags:系统启动] Launcher3 如何将工作区和应用列表绑定到界面？**

Launcher3 将持久化的工作区布局与当前可启动应用分开加载，再将结果绑定到主线程。工作区没有某个快捷方式，不代表应用未安装。

1. **注册回调**：Launcher 通过 LauncherAppState 取得 LauncherModel 并注册界面回调。模型需要重载时才启动 LoaderTask。
2. **加载工作区**：模型线程通过 loadWorkspace 读取数据库中的条目，结合 IconCache 准备图标，再通过 bindWorkspace 绑定页面。
3. **加载应用列表**：loadAllApps 按用户资料调用 LauncherApps.getActivityList。系统服务向 PMS 查询 MAIN 与 LAUNCHER 匹配的入口，再通过 bindAllApps 更新列表。

排查缺图标时，先核对用户、包状态和入口声明，再检查 MODEL_EXECUTOR 上的加载任务与主线程回调。以上是 AOSP Launcher3 的流程，车机 AppGridActivity 有独立的条目构造逻辑。

**Q6: [learning] AAOS CarLauncher 如何构造应用网格条目？**

Android 13 参考实现根据当前用户可启动的组件和车载策略构造应用网格。因此网格既不等于设备上全部已安装的包，也不只包含普通 `CATEGORY_LAUNCHER` Activity。

构造过程有三个关键分支：

1. **普通 Activity**：`LauncherApps.getActivityList(null, Process.myUserHandle())` 的第一个参数为 null，表示不把查询限定到某一个包。第二个参数取当前进程所属用户。返回该用户可由 Launcher 启动的 Activity，再依据隐藏包、应用类型等配置筛选。不同 Android user 因安装状态或配置不同，可能看到不同条目。
2. **媒体源服务**：单独查询实现 `MediaBrowserService` 的服务。AAOS 媒体应用通常通过媒体服务接入，不要求同时提供普通的 `CATEGORY_LAUNCHER` Activity。Launcher 可生成带有 `CAR_INTENT_ACTION_MEDIA_TEMPLATE` action 的 Intent，或调用媒体源切换逻辑。因此点击媒体条目表达的是打开媒体体验或选择媒体源，不一定是启动该包里的 Activity。
3. **驾驶态限制**：参考实现通过 `CarPackageManager` 检查目标 Activity 是否声明为 distraction-optimized，并根据当前 UX restriction 禁用不符合驾驶态要求的条目。置灰和提示是界面反馈，平台启动校验仍是最终约束。应用不能只靠按钮置灰保证驾驶安全。

**Q7: [learning] AAOS 13 点击普通应用图标后如何指定启动目标？**

应用网格用显式组件指定目标 Activity，并在启动选项中传入当前显示 ID。ATMS 仍要检查权限、任务复用和显示策略。

1. AppItemViewHolder 触发 AppMetaData 的启动回调，进入 AppLauncherUtils.launchApp()。
2. ACTION_MAIN 和 CATEGORY_LAUNCHER 表达普通应用入口，ComponentName 指定具体组件。FLAG_ACTIVITY_NEW_TASK 允许按任务规则查找或创建任务，并不保证每次新建。
3. ActivityOptions.setLaunchDisplayId() 指定网格所在显示。省略时由系统按启动上下文和显示策略选择，不能据此保证落在当前屏。
4. startActivity() 经 Instrumentation 和 Binder 把请求交给 ATMS。系统可能复用已有实例，因此不能仅凭没有再次调用 onCreate() 判断启动失败。

目标确定后，沿 [ATMS 启动流程](../../03-系统服务/03-ATMS/01-Activity启动.md) 区分复用与新建。若已进入 onResume 仍然白屏，继续对照[首帧记录](../../08-性能与诊断/02-应用性能/02-启动与首帧.md)。

## 第3节　地图嵌入与黑屏

**Q8: [learning] AAOS 13 的 CarLauncher 何时创建地图 TaskView？**

桌面可见只说明 HOME 已启动。CarLauncher 在符合布局和用户条件时才调用 setUpTaskView()，容器就绪也不代表地图首帧已显示。

1. 多窗口或画中画模式使用精简布局，跳过地图面板。
2. 常规布局下，无界面系统用户跳过地图初始化。其他用户还需在布局中找到 maps_card 容器。
3. 宿主构造地图 Intent，由 TaskViewManager 创建受控 TaskView。onTaskViewCreated 将它加入容器，onTaskViewReady 通知宿主就绪。

是否真正出图还需核对地图任务、图层与首帧。依据为 AAOS 13 CarLauncher.onCreate() 和 setUpTaskView()。

**Q9: [learning] 地图 TaskView 空白时怎样按任务状态排查？**

先确认当前布局应当显示地图，再区分任务未创建、任务已退出和任务仍在运行。三种情况需要不同证据。

1. **任务未创建**：用 `dumpsys activity activities` 查目标用户和显示上的地图任务。核对用户解锁、地图 Intent 解析、依赖包可用性和容器初始化回调。
2. **任务已退出**：对齐应用崩溃、返回 HOME 和宿主释放 TaskView 的时间。AAOS 13 的 CarLauncher.setUpTaskView() 将 autoRestartOnCrash 设为 false，不能期待该选项自动重启地图。
3. **任务存在但无画面**：核对宿主与嵌入任务边界，再查 SurfaceFlinger 图层是否收到缓冲区、是否可见或被遮挡。任务记录本身无法证明画面已经呈现。
4. **有画面但不能操作**：用 `dumpsys input` 核对目标显示上的输入窗口、触摸区域和遮罩，按键问题另查窗口焦点。
