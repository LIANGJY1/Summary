# Activity 启动、任务栈与 Intent 匹配

> 学习资料（文章模式沉淀）。主线：从 Launcher 点击到 Activity 可见的完整启动链（Launcher 准备 → ATMS 裁决 → 进程启动 → ActivityThread 初始化 → 事务执行）、startActivityInner 八阶段任务决策、launchMode 与 Intent flag 的叠加语义、Intent Filter 匹配规则与包可见性、taskAffinity 与任务栈场景推演。启动链源码走读按文章 Android 14（android-14.0.0_r9）口径，关键类与方法已在本地 AAOS13 源码（Android 13）核对存在性，版本差异加边界句。生命周期与首帧时序见 [Activity 生命周期与 Lifecycle](../../04-应用框架/01-应用组件/03-Activity生命周期.md)，窗口挂接与显示见 [窗口对象与层级](../../05-窗口与输入/01-WMS/01-Window层级.md)，Zygote 机制见 [Zygote与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)，四大组件总览见 [四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] Launcher 怎样把图标点击收口到统一分发点？**

Launcher 本身是一个 Activity，桌面图标被点击后不是每个图标各自处理启动逻辑，而是统一交给 ItemClickHandler 分发：先通过 View.getTag() 取出绑定在图标上的 ItemInfo 做类型识别，再按类型决定后续动作。

1. **绑定与分发**：应用列表绑定时把 AppInfo（组件名、Intent、UID 等启动信息）写入图标 View 的 tag；点击后按 tag 类型区分应用、快捷方式、文件夹和桌面组件，再交给对应处理器。
2. **后续启动**：普通应用图标进入 `startAppShortcutOrInfoActivity()`；Intent 准备和 `startActivitySafely()` 的职责分别见本册 Q2、Q3。排查点击无响应时，先确认 tag 类型及 Intent 对应的组件仍可用。
3. **版本边界**：这是所述 AOSP Launcher3 的实现；AAOS 13 的 CarLauncher 点击入口不同，不能直接套用类名。

**Q2: [learning] 启动意图怎样准备，把“点图标”转换成“启动请求”？**

startAppShortcutOrInfoActivity() 负责把用户动作翻译成正确的启动意图，而不是执行启动：点击图标并不一定等价于启动目标应用主页。

1. **安装中分支**：ItemInfoWithIcon 的 runtimeStatusFlags 带 FLAG_INSTALL_SESSION_ACTIVE 时，应用还在安装中，Launcher 用 PackageManagerHelper.getMarketIntent() 跳应用市场，不直接启动。
2. **正常分支**：应用已可用时用 item.getIntent() 发起启动。普通应用图标的 Intent 通常是 Launcher 模式主入口：ACTION_MAIN + CATEGORY_LAUNCHER + 显式 ComponentName，flags 为 FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED。
3. **语义**：这组 Intent 表达“从 Launcher 启动应用主入口”，不是任意页面跳转语义。

**Q3: [learning] startActivitySafely 在调用框架前补齐哪些启动条件？**

ActivityContext.startActivitySafely() 是 Launcher 侧的本地策略网关，在真正调用框架前把启动上下文补完整，但不决定能不能启动成功——裁决在系统服务侧。

1. **补齐启动参数**：intent.addFlags(FLAG_ACTIVITY_NEW_TASK)。从 Launcher 拉起应用本质是从外部任务入口启动，目标 Activity 需要进入新的任务上下文，这是桌面启动应用的标准做法。
2. **补齐动画信息**：setSourceBounds(图标 View 的屏幕边界) 与启动 options，供启动动画使用。
3. **本地前置检查**：安全模式、快捷方式类型、多用户分支等。
4. **职责边界**：Launcher 负责“准备请求”，ATMS 负责“裁决请求”，分层清楚。

**Q4: [learning] 启动请求怎样从 Launcher 进入通用启动链路并跨进程交给 ATMS？**

context.startActivity() 之后进入 Activity 的通用启动路径，最终在 Instrumentation.execStartActivity() 完成跨进程交接，Launcher 阶段到此结束。

1. **通用入口**：Activity.startActivity() 转调 startActivityForResult(intent, -1, options)；mParent 为空时经 mInstrumentation.execStartActivity() 发起，传入 ApplicationThread、mToken 等身份。
2. **跨进程准备**：execStartActivity 先对 Intent 做 migrateExtraStreamToClipData 与 prepareToLeaveProcess。
3. **拿代理并调用**：ActivityTaskManager.getService() 经 ServiceManager 取 ACTIVITY_TASK_SERVICE 的 Binder 代理（Singleton 缓存 IActivityTaskManager），调用 startActivity(...) 把请求送入 system_server。
4. **结果检查**：checkStartActivityResult 把失败码翻译成异常抛回调用方。职责交接完成：Launcher 整理出一份完整启动请求，ATMS 接过请求开始系统侧裁决。

**Q5: [learning] startActivityAsUser 在 ATMS 入口做什么？**

ATMS.startActivityAsUser() 做入口安全收口，把原始启动参数整理成内部请求，再把启动裁决委托给 ActivityStarter。

1. **安全校验**：assertPackageMatchesCallingUid 校验调用包名与 UID 一致，enforceNotIsolatedCaller 拒绝隔离进程，checkTargetUser 校验目标用户合法。
2. **参数整理**：SafeActivityOptions.fromBundle 包装启动选项，userId、resultTo、requestCode 等收进请求。
3. **委托裁决**：ActivityStartController.obtainStarter() 从工厂取一个可配置的 ActivityStarter，链式设置 caller、callingPackage、resolvedType、resultTo、startFlags、activityOptions、userId 等后 execute()。
4. **职责切分**：ATMS 管入口合法性与调用身份，ActivityStarter 管 Task 复用/新建、Flag 落地、前台切换，RootWindowContainer 管恢复分发。

**Q6: [learning] executeRequest 怎样创建 ActivityRecord？**

ActivityStarter.execute() 进入 executeRequest()，把一次抽象的启动请求具象化成 system_server 里的服务端模型 ActivityRecord，后续决策都围绕它展开。

1. **Builder 组装**：ActivityRecord.Builder 设置调用来源（launchedFromPid/Uid/Package）、Intent、resolvedType、ActivityInfo、resultTo、requestCode、activityOptions、sourceRecord 后 build()。
2. **它不是什么**：ActivityRecord 不是客户端的 Activity 实例，只是服务端对这次启动的描述——调用来源、目标组件、返回链路、启动参数、所属任务关系。
3. **下一步**：startActivityUnchecked() 把请求推进到 startActivityInner()，决定挂到哪个 Task、要不要复用、要不要切前台。

**Q7: [learning] startActivityInner 的主框架是什么，八个阶段各决定什么？**

startActivityInner() 不是直接调用客户端 onCreate() 的地方，而是在 system_server 中完成一次 Activity 启动的“任务结构决策”：该把 ActivityRecord 放进哪个 Task、新建还是复用实例、要不要把任务移到最前，最后移交恢复链。

八个阶段依次是：

1. **初始化启动状态**：setInitialState() 建立统一上下文。
2. **统一修正最终 Flag**：computeLaunchingTaskFlags() 重算 mLaunchFlags 并回写 Intent。
3. **记录启动前现场**：Dream 状态检查 + 保存启动前焦点 RootTask 与叶子 Task。
4. **查找可复用任务**：getReusableTask() 找历史 Task。
5. **决定最终目标 Task**：reusedTask 优先，否则 computeTargetTask()；随后 computeLaunchParams + isAllowedToStart 准入校验。
6. **决定复用旧页面还是创建新实例**：有可复用栈顶走 recycleTask()，否则 mAddingToTask = true。
7. **完成入栈与前台切换**：确保 RootTask 存在，setNewTask 或 addOrReparentStartingActivity，moveToFront。
8. **移交 resume 恢复链**：startActivityLocked + resumeFocusedTasksTopActivities。

前提：Launcher 点击图标启动应用绝大多数带 FLAG_ACTIVITY_NEW_TASK，且调用方是 Launcher 进程而非目标应用自己的前台 Activity，这直接影响 Task 选择。用户感知的“回到旧页面还是新开页面、热启动还是冷启动”，底层差异绝大部分集中在这一方法。边界：方法名与分支随版本变化，不是稳定 SDK 契约。

**Q8: [learning] startActivityInner 怎样初始化启动状态并统一修正最终 Flag？**

阶段一 setInitialState() 重置内部状态机并把传入参数存为成员变量，为后续所有判断建立统一上下文；阶段二 computeLaunchingTaskFlags() 综合多个来源重算最终生效的 mLaunchFlags，再回写到真正要分发的 Intent。

1. **初始化上下文**：mStartActivity、mIntent、mSourceRecord、mLaunchMode、mLaunchFlags、mCallingUid、mRealCallingUid 等字段就位，后续 Task 复用、前台切换、Flag 裁决都围绕它们展开。
2. **Flag 修正来源**：目标 Activity 的 launchMode、来源 mSourceRecord、是否指定 mInTask、已有 Intent flag。对 singleTask/singleInstance/singleInstancePerTask，系统可能主动补 FLAG_ACTIVITY_NEW_TASK。
3. **桌面典型结果**：初始 NEW_TASK | RESET_TASK_IF_NEEDED 在大多数情况下被保留。
4. **回写的意义**：mIntent.setFlags(mLaunchFlags) 把修正后的 Flag 写回分发用的 Intent，后续 onNewIntent()、Task.setIntent()、日志、权限授予都基于修正后的 Intent，而不是调用方原始值。

**Q9: [learning] 为什么要记录启动前现场，可复用任务怎样查找？**

阶段三保存启动前的焦点任务快照，供后续判断是否发生真正的任务切换；阶段四 getReusableTask() 回答“系统里是否已有一个足够匹配当前启动语义的旧 Task 可以直接复用”——桌面点图标回到上次页面还是重新打开，关键就在这一层。

1. **Dream 检查**：Dream 是系统屏保/待机展示界面（ACTIVITY_TYPE_DREAM），通常位于普通应用窗口之上；检查 mStoppingActivities 里是否有 Dream 正在停止（dreamStopping），避免后续抢焦点或闪烁。
2. **现场快照**：mPreferredTaskDisplayArea.getFocusedRootTask() 取当前显示区域焦点 RootTask，getTopLeafTask() 取其顶层叶子 Task。Android 14 是 DisplayArea → RootTask → 叶子 Task → ActivityRecord 的分层容器模型，焦点分显示区域管理。快照用于判断任务切换，跨应用切换的动画、焦点、可见性处理与同任务内跳页面不同。
3. **复用前提**：显式指定 launchTaskId 时优先复用该 Task；否则须带 NEW_TASK 且不带 MULTIPLE_TASK（或目标是 singleTask/singleInstance），同时 mInTask 与 resultTo 都为空。
4. **三种查找策略**：singleInstance 与 LAUNCH_ADJACENT 走 findActivity()（按实例找）；普通桌面点击走 RootWindowContainer.findTask()（按历史 Task 找）。
5. **findTask 匹配规则**：先在首选 TaskDisplayArea 找，本区域无理想结果再跨显示区域兜底；先过滤 activityType 不兼容、跨用户、语音会话、正在结束的任务，再优先按目标组件与文档 data 精确匹配，失败才退回 taskAffinity 候选匹配。

**Q10: [learning] 最终目标 Task 怎样决定，启动参数与准入校验检查什么？**

阶段五把候选 Task 收束成最终结果：reusedTask 命中就直接用，否则 computeTargetTask() 推导；targetTask 仍为 null 就意味着后面必须新建。随后两步确认可落地：算“启动到哪里”，再判“允不允许启动”。

1. **三个变量的语义**：reusedTask 是历史复用命中结果，targetTask 是本次启动最终落点，newTask = (targetTask == null)。二者常相同但语义不同，recycleTask() 会用到这个差异。
2. **computeTargetTask 分支**：命中 NEW_TASK、无 resultTo、无 inTask 时返回 null（走新建路径，桌面点击最常见）；有 sourceRecord 时默认沿用来源任务（应用内跳转）；有 inTask 时用调用方显式指定的任务；其他情况找合适 RootTask 再从顶部非 finishing Activity 反推叶子 Task。
3. **computeLaunchParams**：计算目标 TaskDisplayArea、windowingMode、bounds 等启动位置与窗口参数；普通桌面启动多数落在默认全屏显示区。
4. **isAllowedToStart 总闸门**：权限、安全策略、后台启动限制（BAL）、Lock Task 模式、显示区域策略任一不满足即返回失败，不再挂栈；带 resultTo 时回 RESULT_CANCELED 给调用方。

**Q11: [learning] 复用旧页面还是创建新实例怎样决定？**

阶段六按目标 Task 与栈顶状态分路：有可复用栈顶走 recycleTask() 一次性裁决复用后果，没有则准备向现有任务追加新实例；之后还有一次当前前台栈顶的 singleTop 复查。

1. **保护与预处理**：目标 Task 权重超过上限时直接 removeImmediately 并 START_ABORTED，防止窗口树过重；瞬态隐藏过渡中且不宜抢前台时置 mAvoidMoveToFront。边界：任务权重上限保护（MAX_TASK_WEIGHT_FOR_ADDING_ACTIVITY）是 Android 14 行为，Android 13 源码无此常量。
2. **取栈顶**：newTask 时自然无栈顶；复用任务时取 getTopNonFinishingActivity()——已进入 finishing 的页面不能再执行 onNewIntent() 或作为复用锚点。
3. **recycleTask 六件事**：跨用户兜底（改走 mAddingToTask）→ 补 base intent 与 TASK_ON_HOME → setTargetRootTaskIfNeeded 决定是否拉前台 → START_FLAG_ONLY_IF_NEEDED 提前返回 → complyActivityFlags 落地 CLEAR_TOP/SINGLE_TOP 等语义 → 按结果返回 START_TASK_TO_FRONT、START_DELIVERED_TO_TOP 或 START_SUCCESS。返回非 SUCCESS 时外层立即结束，因为复用已完成。
4. **BROUGHT_TO_FRONT 的来源**：只在复用旧 Task 且真正拉前台时由 setTargetRootTaskIfNeeded 追加，条件是 differentTopTask（焦点任务与被复用任务不同）且 !mAvoidMoveToFront。它是热启动/任务复用分支的标记，不属于冷启动新建 Task 的基础 Flag。
5. **singleTop 复查**：deliverToCurrentTopIfNeeded() 检查当前前台焦点 RootTask 栈顶是否同组件、同用户、进程已附着、满足 SINGLE_TOP flag 或 singleTop 模式（Home 还要求 display area 一致）；成立则直接 deliverNewIntent，返回 START_DELIVERED_TO_TOP。前面围绕目标 Task，这里围绕当前前台栈顶，两者不同。
6. **确保 RootTask 后入栈**：newTask 走 setNewTask（分配 TaskId、挂窗口容器树），mAddingToTask 走 addOrReparentStartingActivity 追加到现有任务顶部。

**Q12: [learning] 入栈与前台切换怎样完成，怎样移交给 resume 恢复链？**

阶段七把目标任务真正提到最前层，阶段八把控制权从 ActivityStarter 移交给 RootWindowContainer 恢复链；mDoResume 是“是否推进前台恢复链”的总开关。

1. **moveToFront**：!mAvoidMoveToFront && mDoResume 时 mTargetRootTask.getRootTask().moveToFront()。Dream 分支：目标不是显示区最顶层根任务、系统正在 Dream 且 Dream 未进入停止尾声时，标成 launchTaskBehind，让 Activity 在 Dream 下面先创建进入可见态，不粗暴打断屏保。
2. **权限善后**：grantUriPermissionUncheckedFromIntent 授予 Intent 携带的 URI 访问能力，grantImplicitAccess 处理 resultTo 回调链的隐式访问授权。
3. **移交前收尾**：新 Task 写 wmCreateTask 事件日志，logStartActivity 记录 WM_CREATE_ACTIVITY，clearLastPausedActivity 清理缓存，startPowerModeLaunchIfNeeded 通知电源管理加速。isTaskSwitch = 启动后任务不同于启动前快照，区分真正的任务切换与应用内跳页。
4. **mDoResume 二次校验**：目标 RootTask 顶部不可聚焦或是 task overlay 时不直接 resume，改做 ensureActivitiesVisible + executeAppTransition 保证先显示和动画；具备前台条件时必要时 moveToFront 修正焦点，再调 resumeFocusedTasksTopActivities。
5. **分工**：startActivityInner 决定“谁进哪个任务、谁在最前”，resumeFocusedTasksTopActivities 决定“真正让谁进入 resumed、需要时拉起进程”。

**Q13: [learning] 顶部 Activity 的恢复链怎样从 RootWindowContainer 走到进程分叉？**

startActivityInner 摆正的只是服务端结构，不等于客户端执行到 onResume()。恢复链由 RootWindowContainer 全局分发，Task 找目标，TaskFragment 做切换决策，最终按进程是否就绪分叉。

1. **全局分发**：RootWindowContainer.resumeFocusedTasksTopActivities() 先看 mTaskSupervisor.readyToResume()（延迟恢复阶段整条链暂停），优先尝试启动阶段选中的 targetRootTask，再按 Display → RootTask 扫描可见可聚焦候选，无合适对象时回退聚焦 RootTask、必要时兜底 Home。它解决的是“当前系统前台应该收敛到哪里”。
2. **向下收敛**：Task.resumeTopActivityUncheckedLocked/InnerLocked 沿任务树找真正承担恢复的叶子容器，mInResumeTopActivity 拦递归重入；Task 负责“选谁”，TaskFragment 负责“怎么切”。
3. **TaskFragment 裁决**：检查 next 有效性与未完成的 pause；目标已在合适状态时只补可见性、转场与状态收敛；旧前台仍在运行时先推进 pause；已知目标进程未就绪时可利用等待 pause 的空档提前 startProcessAsync——冷启动优化不是“更快 fork”，而是并行化 pause 与进程启动。
4. **进程已就绪**：通过 ClientTransaction 投递 ActivityResultItem、NewIntentItem、ResumeActivityItem 等事务，真正执行生命周期的是应用进程的 ActivityThread。
5. **进程未就绪**：ActivityTaskSupervisor.startSpecificActivity() 做最后一次热启动确认，仍无可用进程则 ATMS.startProcessAsync() 异步转交 AMS，不在 ATMS 里 fork。
6. **边界**：Android 14 的恢复已不是单栈模型——多 Display、多 TaskDisplayArea、RootTask/叶子 Task、TaskFragment、嵌入式 Activity 交叉影响，真实含义是按显示区域收敛前台容器再协调 pause/visible/config/transition/process。

**Q14: [learning] 进程启动请求怎样落到 AMS，ProcessList 组装哪些启动参数？**

ATMS 经 ActivityManagerInternal.startProcess() 本地服务边界把进程启动交给 AMS；AMS 构造 HostingRecord 记录拉起原因，经 startProcessLocked 转发到 ProcessList，在那里确定身份、运行参数与 Java 入口类。

1. **AMS 入口**：startProcess 构造 HostingRecord（hostingType、hostingName、isTop），查 ProcessRecord 后进入 startProcessLocked，问题从“Activity 该不该启动”切换成“承载它的进程怎么创建”。
2. **ProcessList 准备**：UID/GID（computeGidsForProcess）、挂载模式 mountExternal、ABI、运行时标志 runtimeFlags、SELinux 信息 seInfo 等逐项组装。
3. **入口类预定**：entryPoint 直接设为 "android.app.ActivityThread"——应用进程的 Java 接管点在 fork 前就已约定，不是起来后再找入口。
4. **分层意义**：system_server 只描述启动请求（策略），Zygote 才真正 fork（机制），进程管理策略与创建机制干净拆开。

**Q15: [learning] Process.start 怎样桥接 ZygoteProcess 把启动请求发给 Zygote？**

Process.start() 本身不创建进程，只把参数转交给 ZygoteProcess；真正的通信是把参数编码成 Zygote 协议，通过 socket 发送并同步等待结果。

1. **参数编码**：startViaZygote() 把 uid/gid/runtimeFlags 等组织成 "--runtime-args"、"--setuid="、"--setgid=" 等参数列表。
2. **socket 收发**：openZygoteSocketIfNeeded(abi) 按 ABI 选择 Zygote socket，zygoteSendArgsAndGetResult 在锁内发送；attemptZygoteSendArgsAndGetResult 写出参数后从输入流读回 pid 与 usingWrapper。
3. **模型**：system_server 不直接 fork，socket 协议是 system_server 到 Zygote 的桥接层。Zygote 侧的接单与 fork 机制见系统启动专题的 Zygote 册。

**Q16: [learning] Zygote 怎样接单并 fork，父进程与子进程各做什么？**

Zygote 在 runSelectLoop() 里 poll 监听 socket，收到请求后由 ZygoteConnection.processCommand() 调用 forkAndSpecialize()，以 pid 为界切成父子两条路。

1. **接单**：pollIndex 0 是监听 socket，acceptCommandPeer 接受新连接；其余索引是已建立连接的命令，processCommand 解析参数。
2. **fork 分叉**：父进程（Zygote）pid > 0，经 handleParentProc 通过 socket 把 pid 回给 system_server，继续等下一个请求；子进程 pid == 0，setForkChild、closeServerSocket 后进入 handleChildProc，后续切到 ActivityThread.main()。
3. **边界**：本文停在父进程返回 pid 这一刻；子进程如何初始化自己是下一阶段。USAP 池、wrapper 等细节见系统启动专题。

**Q17: [learning] ActivityThread.main() 建立了什么？**

新进程在 Java 世界的入口是 ActivityThread.main()，它把一个刚 fork 出的进程变成拥有主线程消息循环的 Android 应用进程。

1. **主线程 Looper**：Looper.prepareMainLooper() 建立应用主线程消息循环，末尾 Looper.loop() 开始运转。
2. **核心调度者**：new ActivityThread() 创建客户端世界的核心调度者，thread.attach(false, startSeq) 立即注册到系统。
3. **startSeq 对账**：从启动参数里解析 PROC_START_SEQ_IDENT 前缀的序号，与 system_server 的那次进程启动请求对上。
4. **主线程 Handler**：sMainThreadHandler 取自 thread.getHandler()。

**Q18: [learning] attach() 怎样把 ApplicationThread 暴露给 system_server？**

新进程启动后做的第一件系统交互不是启动 Activity，而是经 attach() 把 ApplicationThread 这个 Binder 入口注册给 AMS，system_server 后续才有能力反向回调应用进程。

1. **注册调用**：attach(false, startSeq) 里 ActivityManager.getService().attachApplication(mAppThread, startSeq)，mAppThread 是 ActivityThread.ApplicationThread 的 Binder 实体。
2. **附带初始化**：sCurrentActivityThread 置位、ConfigurationController 创建、RuntimeInit.setApplicationObject 登记应用对象、DDM 设置 "<pre-initialized>" 名。
3. **意义**：没有这一步，后续 bindApplication()、事务调度、生命周期分发都无从谈起。ApplicationThread 是客户端暴露给 AMS 的 Binder 门面。

**Q19: [learning] AMS 怎样确认新进程并回调 bindApplication？**

AMS.attachApplication() 收到注册后先按 pid/uid/startSeq 把新进程与之前的启动记录对上，再经 attachApplicationLocked 把应用绑定数据回送客户端。

1. **身份核对**：取 Binder.getCallingPid/Uid，clearCallingIdentity 后进 attachApplicationLocked，确认这条进程确实是刚启动的那条。
2. **回送绑定数据**：thread.bindApplication(...) 携带 processName、appInfo、providerList、Instrumentation 信息、Configuration、compat、核心设置、字体映射等。
3. **登记激活**：app.makeActive(thread, mProcessStats) 把 thread 记入 ProcessRecord/WindowProcessController。
4. **阶段定位**：这里做的是“进程接入”和“应用绑定”，还不是 Activity launch。

**Q20: [learning] handleBindApplication 初始化哪些对象，它与 Activity 启动的边界在哪？**

客户端 ApplicationThread 收到 bindApplication() 不在 Binder 线程做重活，而是打包 AppBindData 发 H.BIND_APPLICATION 消息，真正初始化在主线程的 handleBindApplication()。

1. **基础对象**：ContextImpl.createAppContext 建应用上下文，initInstrumentation（或默认 Instrumentation.basicInit），data.info.makeApplication 创建 Application。
2. **Provider 安装**：非 restrictedBackupMode 时 installContentProviders 先于 Application.onCreate 安装 ContentProvider。
3. **回调顺序**：mInstrumentation.onCreate 后 callApplicationOnCreate(app)——Application.onCreate 在这里发生。
4. **边界**：handleBindApplication 是应用级初始化网关，把应用“跑起来”（Application、Instrumentation、Provider、配置环境），不负责把具体 Activity“拉起来”。到这里进程已准备好运行应用代码，但目标 Activity 尚未启动。

**Q21: [learning] 进程 attach 完成后，系统怎样接回等待中的 Activity 启动请求？**

应用进程完成 bindApplication 后，AMS 经 finishAttachApplicationInner 调 mAtmInternal.attachApplication，ATMS 回头处理之前因“进程没起来”而挂起的启动请求。

1. **交回 ATMS**：normalMode 下 mAtmInternal.attachApplication(app.getWindowProcessController())。
2. **找等待者**：RootWindowContainer.attachApplication() 经 AttachApplicationHelper 遍历 ActivityRecord，过滤 finishing、不可见、已有进程、uid/进程名不匹配的记录。
3. **真实启动**：命中的记录调 mTaskSupervisor.realStartActivityLocked(r, mApp, andResume, checkConfig)，andResume 取决于它是否是栈顶且任务可恢复。
4. **起点重定位**：这一阶段的真正起点不是 Launcher 也不是 startActivityAsUser，而是 system_server 确认进程 attach 完成后把等待中的 ActivityRecord 发往客户端。

**Q22: [learning] realStartActivityLocked 怎样把 launch 和 resume 打包成事务？**

realStartActivityLocked() 是 system_server 侧把 Activity 启动事务发给客户端的关键方法：首次启动不是一个单独动作，而是一组事务项——创建实例与推进状态分层。

1. **LaunchActivityItem**：携带 token、intent、ActivityInfo、合并后的全局/覆盖 Configuration、savedState、results、newIntents、启动 options 等，负责把 Activity 创建出来。
2. **生命周期项**：andResume 为 true 时 ResumeActivityItem，否则 PauseActivityItem，决定最终进入的生命周期状态。
3. **调度**：mService.getLifecycleManager().scheduleTransactionAndLifecycleItems(proc.getThread(), launchActivityItem, lifecycleItem)。
4. **设计**：system_server 做的是生命周期事务编排，不直接执行客户端代码；拆成两个事务项让生命周期顺序更清楚，也利于事务系统复用。

**Q23: [learning] ClientTransaction 怎样把 system_server 的决策送到主线程执行？**

事务经 ClientTransaction.schedule() 跨进程到客户端，ActivityThread 不在 Binder 线程直接执行，而是转主线程消息，由 TransactionExecutor 按“先非生命周期项、后生命周期项”的顺序执行。

1. **组装发送**：ClientLifecycleManager 把 callback 项（launch）addCallback、生命周期项 setLifecycleStateRequest，scheduleTransaction 经 mClient.scheduleTransaction(this) 发出。
2. **转主线程**：ClientTransactionHandler.scheduleTransaction 先 preExecute，再 sendMessage(H.EXECUTE_TRANSACTION, transaction)。
3. **执行顺序**：executeTransactionItems 逐项执行，先 launch 等非生命周期项，再 resume/pause 生命周期项——先有 Activity 实例，再推进状态机。
4. **职责**：system_server 负责编排，客户端负责执行；ActivityThread 是执行器不是决策者，启动哪个 Activity、以什么状态启动都已在服务端决定。

**Q24: [learning] performLaunchActivity 怎样创建 Activity 实例并走到 onCreate？**

LaunchActivityItem.execute() 构造 ActivityClientRecord 后调 handleLaunchActivity，真正创建实例和调用 onCreate() 的是 performLaunchActivity()——服务端的 ActivityRecord 在这里变成客户端的 Activity 实例。

1. **准备上下文**：getPackageInfo 取加载代码的包信息，createBaseContextForActivity 建 Activity 的 ContextImpl。
2. **实例化**：mInstrumentation.newActivity(cl, className, intent) 用类加载器创建 Activity 对象。
3. **attach**：activity.attach(...) 装入 appContext、ActivityThread、Instrumentation、token、Application、Intent、ActivityInfo、Configuration、Window 等——窗口骨架在此准备。
4. **onCreate**：mInstrumentation.callActivityOnCreate(activity, r.state) 触发首次 onCreate()，随后 r.activity 置位、状态记为 ON_CREATE。

**Q25: [learning] handleStartActivity 与 handleResumeActivity 怎样把 Activity 推到前台？**

事务执行器处理完创建项后继续生命周期项：handleStartActivity 把状态从 ON_CREATE 推到 ON_START，handleResumeActivity 推进 resume 并把窗口加入窗口系统。

1. **handleStartActivity**：activity.performStart 触发 onStart，状态记 ON_START，updateVisibility(r, true)。
2. **handleResumeActivity**：performResumeActivity 推进到 resume 路径；随后取 r.window 与 DecorView，在 mVisibleFromClient 且未添加过时 wm.addView(decor, l)，窗口正式进入挂接显示路径。
3. **收口点**：不是单纯的 onResume() 回调，而是客户端完成创建、启动、恢复且窗口进入可见路径。onResume 不等于首帧已显示，addView 之后还有 setView、relayout 与绘制。

**Q26: [learning] FLAG_ACTIVITY_NEW_TASK、SINGLE_TOP 与 CLEAR_TOP 如何改变 Activity 启动？**

这三个 Intent flag 分别影响目标任务选择与目标实例所在栈的处理，效果还要和目标 Activity 的 launchMode、启动方及现有任务一起判断。

1. `FLAG_ACTIVITY_NEW_TASK`：要求系统在任务上下文中启动 Activity。系统会尝试选择合适的已有任务。没有可复用任务时才创建新任务。
2. `FLAG_ACTIVITY_SINGLE_TOP`：目标实例已位于所选任务栈顶时复用它，并向 `onNewIntent()` 交付新 Intent。目标实例不在栈顶时通常创建新实例。
3. `FLAG_ACTIVITY_CLEAR_TOP`：在目标实例所在任务中清除它上方的 Activity。目标实例是否复用、收到 `onNewIntent()` 还是重新创建，还取决于 launchMode 及是否同时使用 `SINGLE_TOP`。对 `standard` 目标且未加 `SINGLE_TOP` 时，目标实例自身也随上方页面一起出栈销毁并重建新实例。加上 `SINGLE_TOP` 才改为通过 `onNewIntent()` 复用现有实例。

判断结果时分别确认所选任务、目标实例在栈中的位置和最终回调。不能只依据单个 flag 名称推断完整返回栈。

**Q27: [learning] Launcher Activity 的 Intent Filter 应声明什么？**

应用启动器通过 MAIN action 与 LAUNCHER category 识别可显示的应用入口。该 filter 表达入口发现语义，不会单独保证 Activity 一定能启动。

1. **action**：在 Intent Filter 中声明 `android.intent.action.MAIN`，表示应用主入口。
2. **category**：声明 `android.intent.category.LAUNCHER`，让启动器将组件作为应用图标入口展示。
3. **组件可启动条件**：目标 Activity 必须允许启动器从外部访问。对 targetSdk 31 及以上且声明了 Intent Filter 的组件，必须显式设置 `android:exported`。Launcher 入口通常需设为 `true`，否则其他应用无法启动它。还要满足组件权限等限制。

**Q28: [learning] Intent Filter 中的 action、category 与 data 分别匹配什么？**

Intent Filter 按操作、类别和数据三组条件匹配隐式 Intent。三组约束共同决定候选组件，不能彼此替代。

1. **action**：表达请求执行的操作。Intent 指定 action 时，filter 必须包含相同 action 才能匹配，比较是精确字符串匹配、区分大小写。Intent 未指定 action 时框架跳过 action 维度比对（Android 13 的 `IntentFilter.match` 对 action 为 null 不做 action 测试），能否命中由 category 与 data 维度决定。
2. **category**：表达候选组件需要满足的类别。Intent 实际携带的每个 category 都必须在 filter 中声明。filter 中额外声明的 category 不要求 Intent 全部携带。
3. **data**：按 URI 与 MIME type 条件匹配。检查 scheme、host、path 和 MIME type。filter 如何声明这些条件会决定可匹配范围。

通过 `startActivity()` 解析隐式 Intent 时，候选 filter 通常还必须声明 `CATEGORY_DEFAULT`。显式 Intent 或使用其他查询 flags 的场景有不同规则。

**Q29: [learning] 隐式 Intent 如何通过 Intent Filter 找到可启动的 Activity？**

系统把隐式 Intent 与已安装组件的 Intent Filter 比较，筛出符合条件的候选，再按解析结果选择启动对象。匹配成功不等于启动必然成功，也不保证只有一个候选。

1. **匹配输入**：解析器检查 Intent 的 action、data（URI 与 MIME type）和 category 与候选 filter 的组合是否符合规则。Intent 携带的每个 category 都必须被 filter 接受。
2. **候选结果**：一个 Activity 可以声明多个 filter，每个 filter 独立表示一组条件。系统可能找到多个候选、没有候选，或显示系统选择器。导出状态、权限和目标平台规则还可能阻止启动。
3. **查询全部候选**：`PackageManager.queryIntentActivities(intent, flags)` 返回符合条件的 Activity。`intent` 是待解析对象，`flags` 控制查询范围。`MATCH_DEFAULT_ONLY` 只保留声明 `CATEGORY_DEFAULT` 的候选。Android 13 及以上 SDK 还提供类型化 flags 重载，具体重载按编译 SDK 确认。包可见性限制也会影响应用能查询到的结果。
4. **解析最佳候选**：`resolveActivity()` 返回系统解析出的结果。若有多个可选项，返回值也可能代表系统 Resolver，而不是唯一的业务目标。

防崩溃预检查：隐式启动前用 `resolveActivity()` 或 `queryIntentActivities(intent, MATCH_DEFAULT_ONLY)` 确认存在可启动目标，返回 null 或空列表时不发起启动，避免 `ActivityNotFoundException`。

调用方只表达操作意图、无需绑定某个实现类时适合隐式 Intent。对查询结果应结合包可见性、导出状态、权限和实际启动结果判断。

**Q30: [learning] 详情页返回后直接退出应用，是否由 singleTask 清理了返回栈？**

`singleTask` 会让目标 Activity 在匹配的任务中以根 Activity 形式复用。系统清除其上方页面后，按返回可能直接离开该任务。先检查目标 launchMode 和任务栈，再判断是否是该行为导致。

常见 launchMode 的差异如下：

1. `standard`：默认模式，每次启动通常创建新实例。
2. `singleTop`：目标实例已在栈顶时复用，否则创建新实例。
3. `singleTask`：在匹配任务中复用根 Activity，并清除其上方页面。
4. `singleInstance`：Activity 独占自己的任务，任务栈中不放入其他 Activity，整个系统只有一个实例，典型场景如来电界面、闹钟响铃。
5. `singleInstancePerTask`：API 31 起提供。实例作为任务根页面，一个任务至多一个该模式实例，但可在满足 `NEW_DOCUMENT` 或 `MULTIPLE_TASK` 等条件时存在于不同任务。

Intent flags 也会影响启动结果。若页面需要普通的页面内返回栈，不要只为复用实例而随意设置 `singleTask`。

**Q31: [learning] Activity 复用后收到新 Intent，为什么 getIntent() 仍是旧值？**

当启动规则复用已有 Activity 实例时，系统通过 `onNewIntent()` 交付新 Intent，但不会自动替应用更新 Activity 保存的 Intent 字段，因此 `getIntent()` 仍可能返回最初启动时的 Intent。

1. **复用条件**：例如 `singleTop` 命中栈顶实例、`singleTask` 复用任务中的目标实例，或 flags 使目标实例被复用。具体是否复用还取决于任务与栈状态。
2. **回调差异**：复用实例时调用 `onNewIntent()`，不会重新调用该实例的 `onCreate()`。若系统创建新实例，则走新的创建生命周期。
3. **同步业务输入**：把回调参数作为新的业务输入处理。需要后续 `getIntent()` 返回新值时，在回调里显式调用 `setIntent(intent)`。否则 Activity 自身仍保存旧 Intent。

**Q32: [learning] 跨应用启动后 Activity 跑进了意外的任务栈，taskAffinity 与 allowTaskReparenting 起什么作用？**

`taskAffinity` 表达 Activity 倾向加入哪个任务，`allowTaskReparenting` 允许系统在相应任务再次到前台时，把 Activity 从启动它的任务迁到 affinity 匹配的任务。两项都不能单独决定完整启动结果。

1. **默认 affinity**：Activity 未设置 `taskAffinity` 时继承 `<application>` 的值。应用也未设置时，默认使用应用 namespace。设为空字符串表示不偏好任何任务。
2. **默认 reparenting**：`allowTaskReparenting` 的默认值为 `false`，此时 Activity 留在启动它的任务。只有属性设置为 `true` 且出现适用任务切换时，才可能迁移。
3. **适用模式**：官方清单语义将重新归属限制在 `standard` 与 `singleTop` 模式。`singleTask` 和 `singleInstance` Activity 作为任务根，不按该方式 reparent。
4. **运行时核对**：检查启动方、`NEW_TASK` 等 flags、目标 launchMode、两侧 affinity 和当前任务栈。记录实际 task 归属，不依赖固定 `taskId` 或唯一返回路径。

**Q33: [learning] AAOS Launcher 设置 FLAG_ACTIVITY_NEW_TASK 后，系统是否一定新建任务？**

不一定。该 flag 要求 Activity 在任务上下文中启动，但系统仍会匹配可复用的任务。只有没有合适的已有任务时，才会创建新任务。

判断时按启动过程区分三个层次：

1. **启动语义**：Launcher 从自身任务启动目标 Activity 时设置 `FLAG_ACTIVITY_NEW_TASK`，让系统按任务栈规则处理目标 Activity。
2. **任务匹配**：system_server 结合目标组件、`taskAffinity`、`launchMode`、已有任务和其他 Intent flag 查找可复用任务。找到匹配任务时，系统可能将其带到前台并复用其中的 Activity。
3. **实际结果**：任务复用不代表目标 Activity 实例一定复用。是否创建新实例或通过 `onNewIntent()` 接收请求，还要看任务栈状态、启动模式和具体 flag。

所以 `NEW_TASK` 不能解释为“每次都创建一个全新任务”，也不能单凭它推断应用进程会重启。

**Q34: [learning] 从 Launcher 点击图标时，为什么目标进程已存活仍可能创建新的 Activity？**

冷启动与热启动描述的是目标应用进程是否需要创建。Activity 是否复用则是另一个由任务栈和启动规则决定的问题。进程热启动不保证复用某个 Activity 实例。

分析时分别检查两个状态：

1. **进程状态**：目标进程不存在时，系统需要启动进程并初始化 `Application`。目标进程仍存活时，可以复用该进程。
2. **Activity 状态**：系统依据目标任务、Activity 实例、`launchMode` 和 Intent flag 决定复用现有实例、调用 `onNewIntent()`，或创建新的 Activity 实例。

AAOS 13 的 `ActivityTaskSupervisor.startSpecificActivity()` 体现了进程分支：目标进程可用时调用 `realStartActivityLocked()`。否则走异步进程启动路径。排查启动后“回到旧页面”“新建了 Activity”或“没有看到新进程”时，应把任务复用、Activity 实例复用和进程启动分开判断。

**Q35: [learning] 在 Application 或 Service 等 Context 里调用 startActivity() 为什么抛 AndroidRuntimeException，应该怎么改？**

非 Activity 上下文不属于任何任务，框架无法决定新 Activity 的落点，因此要求 Intent 显式携带 `FLAG_ACTIVITY_NEW_TASK`，让系统按 taskAffinity 选择目标任务，找不到再新建。

1. **报错条件**：Android 13 的 `ContextImpl.startActivity()` 在 Intent 未带 `FLAG_ACTIVITY_NEW_TASK`、`ActivityOptions` 也未指定目标任务 id 时抛出 `AndroidRuntimeException`，文案即 "Calling startActivity() from outside of an Activity context requires the FLAG_ACTIVITY_NEW_TASK flag"。
2. **版本豁免**：targetSdk 介于 Android N 与 O MR1 之间时不抛出，源码注释说明这是为兼容该区间已存在的历史 bug 而保留。其余 targetSdk 均受此检查约束。
3. **加上 flag 后的行为**：系统按目标 Activity 的 taskAffinity 查找可复用任务，复用规则与从 Activity 发起时相同。但新页面不在调用方的返回栈里，评估按返回的行为时要按任务归属单独判断。
4. **Activity 为何不受限**：Activity 重写了 `startActivity()`，经 `Instrumentation` 发起启动并携带自身所属任务信息，不需要额外 flag。

**Q36: [learning] 为 Activity 指定启动行为时，清单里的 android:launchMode 与 Intent flag 各能表达什么，两者同时设置时如何生效？**

两种方式可以并用，系统解析启动请求时把清单的静态声明与本次 Intent 携带的 flag 一起判断：launchMode 描述该 Activity 的固定归属规则，flag 描述这一次启动的动态行为。

1. 清单 `android:launchMode`：取值覆盖 `standard`、`singleTop`、`singleTask`、`singleInstance`，API 31 起增加 `singleInstancePerTask`，作用于该 Activity 的每一次启动。它表达不了 `FLAG_ACTIVITY_CLEAR_TOP` 这类清栈动作，没有对应的取值。
2. **Intent flag**：如 `FLAG_ACTIVITY_NEW_TASK`、`FLAG_ACTIVITY_SINGLE_TOP`、`FLAG_ACTIVITY_CLEAR_TOP`，只在本次启动生效，可以组合。它表达不了 `singleInstance` 这类模式，没有对应的 flag。
3. **同时设置的生效方式**：两者叠加解析而非二选一，清单为 `standard` 的 Activity 加上 `FLAG_ACTIVITY_SINGLE_TOP` 同样获得栈顶复用。“flag 优先级更高”的常见说法应理解为动态行为叠加在静态模式之上，但 flag 改变不了 `singleInstance` 的独占任务语义。
4. **选择**：要求所有入口都遵循同一模式时写清单。只想对特定路径（如通知跳转）改变行为时用 flag。

**Q37: [learning] 前台任务栈为 A、B，后台任务栈为 C、D（C、D 均为 singleTask 且声明了与包名不同的同一 taskAffinity），从 B 启动已存在的 D 后连续按返回，回退顺序是什么？**

D 所需的任务已经存在，系统把整个后台任务连同 C 一起带到前台，而不是把 D 压入当前任务。合并后的回退顺序是 D → C → B → A，最后回到桌面。

任务栈按交互状态分前台与后台：前台任务栈是用户当前正在交互的栈，后台任务栈中的 Activity 均处于 Paused/Stopped 状态。

1. **任务整体切换**：D 为 `singleTask`，其 `taskAffinity` 对应的后台任务已存在，启动时系统按 affinity 在全区查找可复用任务（AAOS 13 的 `ActivityStarter` 即此逻辑），把它整体移到前台，C 仍留在 D 下方。
2. **跨任务返回**：按返回先在当前任务内逐级出栈，当前任务清空后才回落到上一个任务，所以 D、C 依次出栈后才回到 B、A。
3. **边界**：若 D 尚不存在，系统按该 affinity 新建任务并以 D 为根，任务里只有 D，返回一次就直接回到 B。

判断规则：`singleTask` 启动的复用粒度是任务——先按 affinity 定位并前置整个任务，再谈实例复用与新 Intent 交付。

**Q38: [learning] 同一应用内 A 为 standard，B、C 均为 singleTask 且未修改 taskAffinity，依次执行 A 启动 B、B 启动 C、C 启动 A、A 再次启动 B，返回栈如何变化，连按两次返回停在哪个界面？**

默认 `taskAffinity` 就是应用包名，B、C 所需的任务与 A 所在任务相同，因此全部进入同一个任务而不新建任务。A 再次启动 B 时复用栈内实例并清除其上方页面，连按两次返回先回到 A，再回到桌面。

1. **A 启动 B**：B 所需任务已存在，B 直接进入当前任务，栈变为 A、B。
2. **B 启动 C**：同理 C 入当前任务，栈变为 A、B、C。
3. **C 启动 A**：A 是 `standard`，进入启动者所在的任务，栈变为 A、B、C、A。
4. **A 再次启动 B**：B 已在栈内，`singleTask` 复用该实例并销毁其上方页面，C 与第二个 A 出栈，B 通过 `onNewIntent()` 收到新 Intent，栈回到 A、B。
5. **两次返回**：第一次出栈 B 回到 A，第二次出栈 A 后任务清空，回到桌面。

该场景的判断规则：`singleTask` 是否新建任务取决于 affinity 对应任务是否已存在，复用栈内实例时默认顺带清除其上方页面。

**Q39: [learning] 同一入口被快速重复触发时，怎样避免重复页面或弹窗？**

先明确“只能有一个”的对象范围：是一个 Activity 任务、一个流程会话，还是跨多个宿主共享的同一弹窗。不同范围需要不同的 owner，单个 View 的点击防抖不一定覆盖其他入口。

实现时分别处理：

1. **请求入口：**使用业务会话状态或一次性导航事件，在发起请求时原子地标记进行中。请求被拒、成功、取消或宿主退出时都要释放该状态。
2. **任务语义：**按目标 Activity 的任务与 back stack 要求选择 Intent flags 和 launchMode。它们决定任务复用行为，但不自动阻止同一个业务流程被多个入口重复发起。
3. **多个宿主：**若设置页和控制中心都能打开同一弹窗，防重状态应放在共同 owner。只检查各自 FragmentManager 看不到另一宿主。
4. **恢复：**进程重建时恢复流程状态或从权威数据源重建，不能让“进行中”标志永远锁住入口。

固定时间锁可能吞掉合法的再次点击。“跳转锁 + launchMode”也不是所有页面都必须同时采用的规则，选择由业务唯一性与任务栈契约决定。

**Q40: [learning] 怎样保证入口 Activity 每次启动都位于任务栈底？**

入口 Activity 从通知、第三方应用等路径进入时，可能被叠在别的页面之上而不是栈底。标准做法是在入口 `onCreate()` 里用 `isTaskRoot()` 自检：不是任务根就带 `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK` 重新启动自己并 `finish()`，让新实例成为清空后任务的根。

1. **自检分支**：`isTaskRoot()` 为 false 时构造指向自身的新 Intent，加 `NEW_TASK | CLEAR_TASK` 后 `startActivity()`，随即 `finish()` 并 return，不再执行后续初始化；为 true 时正常走 `setContentView()` 等流程。
2. **CLEAR_TASK 语义**：启动前清空与该 Activity 关联的现有任务，新实例成为空任务的根，旧页面全部结束。它必须与 `NEW_TASK` 联用。
3. **不会死循环**：重启后的实例位于清空后任务的根部，`isTaskRoot()` 为 true，自检分支不再触发。
4. **边界**：该模式只处理“入口必须是栈底”的诉求；若产品要求保留用户已有页面，应改用 `singleTask` 复用或 `CLEAR_TOP` 等更温和的规则，而不是无条件清栈。
