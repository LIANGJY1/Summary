# CarLauncher

> 先看车机桌面的驾驶状态、多屏与嵌入任务，再用 Launcher3 对照 HOME 解析、工作区和图标加载。Launcher3 的线程与数据模型以题中所列分支为准。

**Q1: [learning] 从职责与架构看，AAOS 的 CarLauncher 与手机上的 AOSP Launcher3 有什么异同？**

两者都提供 Home 入口和应用启动入口，并沿用 Android 的应用与 Activity 模型。AAOS 主要为车内使用情境增加专用体验与平台策略。

两者的主要差异有两个方面：

1. **组件职责**：Android 13 参考实现把 `CarLauncher` 注册为 Home Activity，另用独立的 `AppGridActivity` 展示应用列表。Home 页面还可将地图 Activity 嵌入 `TaskView`，并组合 `HomeCard`。
2. **车载体验**：应用网格需考虑当前用户、目标显示屏、媒体源入口和驾驶中的 UX 限制。手机 AOSP `Launcher3` 则侧重工作区、应用抽屉、文件夹、快捷方式和桌面组件等通用桌面能力。

`CarLauncher` 中的地图卡片和 Home cards 属于 AOSP 参考实现的产品设计。OEM 可以替换或定制 Launcher，因此 Launcher3 的具体组件不是 AAOS 的必经路径。

**Q2: [learning] 车机桌面需要随驾驶状态和多显示变化，为什么 Launcher 不只是普通桌面应用？**

车机 Launcher 仍是一个 Activity/应用组件，但通常承担系统 Home 入口职责，并要与车辆用户、目标 Display、驾驶 UX 限制和电源状态协同。不能因为它是 Launcher 就把它等同于 WMS 或 SystemUI。

1. **启动与显示**：Launcher 是系统为 Home 任务选择的入口，AAOS 可在不同用户或 Display 上运行相应的 Home 内容。
2. **驾驶约束**：行驶状态可能改变应用可用交互或前后台行为，应用是否能继续显示由 UX 限制、组件声明及系统策略共同决定。
3. **电源约束**：屏幕电源由车辆电源管理与显示策略协调，Launcher 不应自行假定显示永远开启。
4. **改动边界**：只改 Launcher 页面通常属于应用/系统应用范围。改系统栏、窗口焦点或跨应用策略时才需要进一步追到 SystemUI、WMS 或 CarService。

**Q3: [learning] [tags:系统启动] Launcher 是什么？它的 manifest 与工作区模型怎样组织桌面？**

Launcher 就是桌面应用本身：它响应 ACTION_MAIN + CATEGORY_HOME 的 Intent，启动后向 PackageManagerService 请求已安装应用信息，封装成快捷图标列表显示。每一页桌面是一个工作区，工作区分为 n 行 m 列单元格，每个单元格承载一个快捷图标等条目。

1. **HOME 候选资格**：Launcher3 的 Launcher Activity 在 manifest 声明含 MAIN、HOME、DEFAULT 的 intent-filter，三个 category 各司其职：

    1. MAIN → 标记入口 Activity。
    2. HOME → 标记桌面候选。
    3. DEFAULT → 允许隐式 Intent 解析。

    系统按用户与产品配置在候选中选出实际桌面，声明 HOME 只授予候选资格。
2. **工作区与单元格**：页数等于工作区数，图标、文件夹、widget 按跨度规则占用单元格。Launcher 的布局、拖拽与重排逻辑都以单元格坐标计算，这是手机桌面的组织基础。
3. **与普通应用相同的一面**：Launcher 同样由 Zygote fork、走正常 Activity 生命周期。特殊之处只在 HOME 身份与常驻预期——被杀后系统会经 HOME 路径重新拉起。

边界：工作区/单元格模型按文章所述 AOSP Launcher3。本地 AAOS 13 副本的桌面是 CarLauncher（packages/apps/Car/Launcher），以卡片与 TaskView 组织，单元格模型不能直接套用到车机桌面。

**Q4: [learning] [tags:系统启动] Launcher 怎样加载并绑定应用图标？LoaderTask 在哪个线程执行？**

Launcher.onCreate 取得 LauncherAppState 单例及其 LauncherModel 后，addCallbacksAndLoad 注册 UI 回调并启动 LoaderTask。LoaderTask 在名为 launcher-loader 的专用 HandlerThread 上执行，先加载工作区与全部应用列表，再经回调绑定到 UI。数据源是 LauncherApps 系统服务，最终向 PMS 查询 MAIN + CATEGORY_LAUNCHER 的 Activity。

1. **状态持有者**：LauncherAppState 构造时创建 IconCache、LauncherModel 等。LauncherModel 持有内存中的桌面状态（BgDataModel、AllAppsList）与 ModelDbController 数据库控制器。onCreate 只取实例与注册回调，不在主线程做重活。
2. **专用线程**：MODEL_EXECUTOR 是 LooperExecutor，底层 createAndStartNewLooper 创建并启动名为 launcher-loader 的 HandlerThread。LoaderTask 实现 Runnable，经 MODEL_EXECUTOR.post 投递到该线程的 Handler。图标加载与数据库更新都不在主线程。
3. **加载与绑定两阶段**：LoaderTask.run 先 loadWorkspace 从数据库加载工作区条目并 bindWorkspace 绑定，再 loadAllApps 经 LauncherApps.getActivityList 查询各用户 profile 的可启动 Activity 列表并 bindAllApps 刷新全部应用视图。后台线程加载、回调回主线程绑定，是 Launcher 的基本线程契约。
4. **查询链**：LauncherApps 是 launcherapps 系统服务的客户端代理，getActivityList 经 IPC 到 LauncherAppsService（SystemServer 的 startOtherServices 中启动），后者以 ACTION_MAIN + CATEGORY_LAUNCHER 向 PMS 查询——对应每个应用 manifest 中 launcher 入口 Activity 的声明。

排查"桌面图标缺失或出现慢"时分三段：LoaderTask 没加载完、bind 回调没到主线程、PMS 查询结果本身缺失。前两者看 launcher-loader 线程栈与主线程消息队列，后者看包状态与 intent-filter。边界：以上按文章所述 AOSP Launcher3 模型（文章标称 android-14.0.0_r9，部分摘录代码新于该版本）。本地 AAOS 13 副本不含 Launcher3，类名与线程名以目标分支为准。加载-绑定两阶段与 LauncherApps 查询链是 Launcher3 的稳定架构。

**Q5: [learning] [tags:系统启动] AAOS 13 启动 HOME 时，PackageManager 怎样决定是否运行 CarLauncher，进程又怎样进入 Activity？**

AMS/ATMS 发出的是带用户和显示上下文的 HOME 请求，不是对 CarLauncher 类名的硬编码启动。ATMS 解析出目标组件后，才走通用 Activity 启动链。若目标进程不存在，AMS 才请求 Zygote 创建进程，之后通过 ActivityThread 创建 Activity。

1. RootWindowContainer 为目标 user/display 组装 `ACTION_MAIN + CATEGORY_HOME`。次显示区在满足策略时可使用 `CATEGORY_SECONDARY_HOME`。
2. **HOME Intent 组装**：getHomeIntent 以 mTopAction（默认 ACTION_MAIN）与 mTopData 构造 Intent，非低级工厂测试模式时追加 CATEGORY_HOME。resolveHomeActivity 在未指定 component 时经 PMS 查询候选，工厂测试指定 component 时直接 getActivityInfo。
3. PackageManager 按目标用户解析当前启用且匹配的组件。CarLauncher Manifest 声明 HOME 候选，但只有默认 HOME、包安装/启用状态与产品配置匹配时才会被选中。
4. ActivityStartController/ActivityStarter 准备启动任务和 ActivityRecord，并经 AMS 的进程管理路径确保应用进程存在。
5. 目标进程不存在时，ProcessList 计算 UID/GID、存储策略和 SELinux `seInfo` 等参数，经 ZygoteProcess 请求 Zygote fork。若进程已存在则复用，HOME 请求不必然创建新进程。
6. 子进程进入 ActivityThread 并 attach 到 system_server 后，客户端事务才创建目标 Activity。只有解析结果为 CarLauncher，控制流才会进入它的 `onCreate()`。

定位“Launcher 没起来”时，先用目标用户查询实际 HOME 解析结果，再查 ActivityTaskManager 启动记录和进程状态。Manifest 声明只能证明组件有资格成为候选，不能证明 PackageManager 最终选中了它。源码锚点包括 `RootWindowContainer.java`、`ActivityTaskManagerService.java`、`ActivityStartController.java`、`ProcessList.java`、`ActivityThread.java` 和 CarLauncher 的 `AndroidManifest.xml`，均按 Android 13 checkout `abec84ef9` 核对。

**Q6: [learning] AAOS CarLauncher 如何构造应用网格条目？**

Android 13 参考实现根据当前用户可启动的组件和车载策略构造应用网格。因此网格既不等于设备上全部已安装的包，也不只包含普通 `CATEGORY_LAUNCHER` Activity。

构造过程有三个关键分支：

1. **普通 Activity**：`LauncherApps.getActivityList(null, Process.myUserHandle())` 的第一个参数为 null，表示不把查询限定到某一个包。第二个参数取当前进程所属用户。返回该用户可由 Launcher 启动的 Activity，再依据隐藏包、应用类型等配置筛选。不同 Android user 因安装状态或配置不同，可能看到不同条目。
2. **媒体源服务**：单独查询实现 `MediaBrowserService` 的服务。AAOS 媒体应用通常通过媒体服务接入，不要求同时提供普通的 `CATEGORY_LAUNCHER` Activity。Launcher 可生成带有 `CAR_INTENT_ACTION_MEDIA_TEMPLATE` action 的 Intent，或调用媒体源切换逻辑。因此点击媒体条目表达的是打开媒体体验或选择媒体源，不一定是启动该包里的 Activity。
3. **驾驶态限制**：参考实现通过 `CarPackageManager` 检查目标 Activity 是否声明为 distraction-optimized，并根据当前 UX restriction 禁用不符合驾驶态要求的条目。置灰和提示是界面反馈，平台启动校验仍是最终约束。应用不能只靠按钮置灰保证驾驶安全。

**Q7: [learning] 在 AAOS 13 中，点击普通应用图标后，启动请求怎样到达目标 Activity？**

点击图标后，`CarLauncher` 构造带目标组件和当前显示屏选项的启动请求，经 `Instrumentation` 和 Binder 交给 system_server。随后由 `ActivityTaskManager` 决定 Activity 与任务如何启动或复用，目标应用进程再执行 Activity 生命周期。

具体链路按以下阶段展开：

1. **点击分发**：`AppItemViewHolder` 调用 `AppMetaData` 中的 launch callback，进入 `AppLauncherUtils.launchApp()`。
2. **构造请求**：`ACTION_MAIN` 表示主入口动作，`CATEGORY_LAUNCHER` 表示 Launcher 可展示的入口类别，显式 `ComponentName` 把请求指向用户点击的 Activity。代码添加 `FLAG_ACTIVITY_NEW_TASK`，允许系统按任务匹配规则创建或复用目标任务。`ActivityOptions.setLaunchDisplayId(context.getDisplayId())` 指定 Launcher 当前所在的显示屏，避免只依赖系统默认显示屏选择。最后调用 `Context.startActivity()` 提交请求。
3. **跨进程交接**：`Activity.startActivity()` 进入 `Instrumentation.execStartActivity()`，随后通过 Binder 调用 `IActivityTaskManager.startActivity()` 到达 system_server 中的 `ActivityTaskManagerService`。Binder 交接的是启动请求，不代表目标 Activity 已经开始运行。
4. **系统启动裁决**：`ActivityStarter` 解析目标 Activity，并依据调用权限、目标用户、任务栈、启动模式、Intent 标志和显示屏等条件检查请求，决定创建还是复用 `ActivityRecord` 与任务。显式组件只确定请求目标，不绕过这些系统检查。
5. **目标进程执行**：`ActivityTaskSupervisor` 复用仍存活的目标进程，或请求异步启动进程。目标进程中的 `ActivityThread` 收到启动事务后创建并绑定 Activity，继续执行生命周期回调。

掘金对照文章展示的是 Android 14 `Launcher3` 的 `ItemClickHandler`、`startActivitySafely()` 等调用。“Launcher 准备请求、system_server 负责启动裁决”的边界也适用于 AAOS。但 AAOS 13 的点击入口是 `AppItemViewHolder` 与 `AppLauncherUtils`，并设置当前显示屏，不能把 Launcher3 的类名或启动参数直接套到车机代码上。

**Q8: [learning] CarLauncher 已显示时，怎样判断地图卡片是否也已启动？**

HOME 与嵌入地图是两次任务启动。ATMS 先在目标用户和显示上解析并启动 HOME，CarLauncher 就绪后才可能创建独立的地图 TaskView 任务。

1. 先确认该用户和显示上的 HOME 解析结果以及实际运行的 Activity。HOME 声明只表明应用是候选。
2. HOME 已运行但地图区域空白时，继续检查嵌入任务是否已创建，以及宿主、用户解锁和依赖包状态。

**Q9: [learning] TaskView 地图返回后空白、启动失败或触摸异常时，怎样区分故障环节？**

在 AAOS 参考实现中，CarLauncher 用 TaskView 嵌入地图 Activity，并通过 HomeCardModule 装配上下卡片。地图仍在自己的任务和进程中运行，焦点、崩溃与恢复由 TaskView、任务组织器和宿主策略共同决定。排查时先确认嵌入任务是否存在，再分辨任务生命周期、用户状态、输入路由和宿主窗口问题。白屏并不能单独证明地图渲染失败。排查以目标分支的 CarLauncher 和 WindowManager Shell 实现为准。

1. **任务不存在：**检查受控 TaskView 的初始化、启动结果和重试边界，再用目标版本支持的 `dumpsys activity` 核对 task。任务启动失败时先查宿主入口和依赖包。autoRestartOnCrash 为 false 时，该选项不会触发立即重启。宿主仍可根据可见性、解锁、显示和依赖包状态安排恢复。
2. **任务曾存在后消失：**对齐 Home 返回、Recents 修剪和 TaskView 释放事件。`MOVE_TASK_WITH_HOME` 控制 Home 与任务的排列，不保证嵌入任务一直存活。
3. **用户尚未解锁：**多用户设备需确认目标用户、任务信息和解锁状态。task info 暂不可用时等待回调。headless system user 的限制应与前台驾驶员用户分开确认。
4. **任务存在但无法触摸：**用 `dumpsys input` 检查输入窗口、捕获区域与宿主焦点。局部遮罩变化后，还要检查窗口是否收到更新通知。
5. **界面销毁后异常：**核对 TaskView 初始化期间注册的 transition、监听器与其他资源是否在对应释放路径注销。
