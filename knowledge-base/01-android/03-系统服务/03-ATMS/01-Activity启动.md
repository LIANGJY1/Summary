# 第 10 章　Activity启动

[上一章](../02-AMS/04-广播投递.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-Task复用.md)

进程不存在时，先由 [AMS 创建进程](../02-AMS/01-进程创建.md)，再继续执行客户端事务。启动链以 Android 14（android-14.0.0_r9）为例。生命周期与首帧时序见 [Activity 生命周期与 Lifecycle](../../04-应用框架/01-应用组件/03-Activity生命周期.md)，窗口挂接与显示见 [窗口对象与层级](../../05-窗口与输入/01-WMS/01-Window层级.md)，Zygote 机制见 [Zygote与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)，四大组件总览见 [四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。

## 第1节　页面、任务与入口

**Q1: [learning] Activity、ActivityRecord 和 Task 分别表示什么？**

Activity 是应用进程中的页面实例，ActivityRecord 是系统服务端管理该页面的记录，Task 组织一组相关的页面记录，决定用户如何在任务中前进和返回。

例如，应用进入后台后进程被回收，原 Activity 实例随之消失。系统若保留了任务和页面记录，用户再从最近任务进入时，可以在新进程中重建页面。排查页面是否复用时，用 `adb shell dumpsys activity activities` 核对任务编号与页面记录，再结合进程号和页面生命周期日志判断实例是否重建。

**Q2: [learning] Launcher 怎样把图标点击收口到统一分发点？**

Launcher 本身是一个 Activity，桌面图标被点击后不是每个图标各自处理启动逻辑，而是统一交给 ItemClickHandler 分发：先通过 View.getTag() 取出绑定在图标上的 ItemInfo 做类型识别，再按类型决定后续动作。

1. **绑定与分发**：应用列表绑定时把 AppInfo（组件名、Intent、UID 等启动信息）写入图标 View 的 tag；点击后按 tag 类型区分应用、快捷方式、文件夹和桌面组件，再交给对应处理器。
2. **后续启动**：普通应用图标进入 `startAppShortcutOrInfoActivity()`，准备 Intent 后交给 `startActivitySafely()` 发起启动。排查点击无响应时，先确认 tag 类型及 Intent 对应的组件仍可用。
3. **版本边界**：这是所述 AOSP Launcher3 的实现；AAOS 13 的 CarLauncher 点击入口不同，不能直接套用类名。

**Q3: [learning] 启动意图怎样准备，把“点图标”转换成“启动请求”？**

startAppShortcutOrInfoActivity() 负责把用户动作翻译成正确的启动意图，而不是执行启动：点击图标并不一定等价于启动目标应用主页。

1. **安装中分支**：ItemInfoWithIcon 的 runtimeStatusFlags 带 FLAG_INSTALL_SESSION_ACTIVE 时，应用还在安装中，Launcher 用 PackageManagerHelper.getMarketIntent() 跳应用市场，不直接启动。
2. **正常分支**：应用已可用时用 item.getIntent() 发起启动。普通应用图标的 Intent 通常是 Launcher 模式主入口：ACTION_MAIN + CATEGORY_LAUNCHER + 显式 ComponentName，flags 为 FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED。
3. **语义**：这组 Intent 表达“从 Launcher 启动应用主入口”，不是任意页面跳转语义。

## 第2节　意图匹配与目标选择

**Q4: [learning] Launcher Activity 的 Intent Filter 应声明什么？**

应用启动器通过 MAIN action 与 LAUNCHER category 识别可显示的应用入口。该 filter 表达入口发现语义，不会单独保证 Activity 一定能启动。

1. **action**：在 Intent Filter 中声明 `android.intent.action.MAIN`，表示应用主入口。
2. **category**：声明 `android.intent.category.LAUNCHER`，让启动器将组件作为应用图标入口展示。
3. **组件可启动条件**：目标 Activity 必须允许启动器从外部访问。对 targetSdk 31 及以上且声明了 Intent Filter 的组件，必须显式设置 `android:exported`。Launcher 入口通常需设为 `true`，否则其他应用无法启动它。还要满足组件权限等限制。

**Q5: [learning] Intent Filter 如何匹配请求？**

Intent Filter 按操作、类别和数据三组条件匹配隐式 Intent。三组约束共同决定候选组件，不能彼此替代。

1. **action**：表达请求执行的操作。Intent 指定 action 时，filter 必须包含相同 action 才能匹配，比较是精确字符串匹配、区分大小写。Intent 未指定 action 时框架跳过 action 维度比对（Android 13 的 `IntentFilter.match` 对 action 为 null 不做 action 测试），能否命中由 category 与 data 维度决定。
2. **category**：表达候选组件需要满足的类别。Intent 实际携带的每个 category 都必须在 filter 中声明。filter 中额外声明的 category 不要求 Intent 全部携带。
3. **data**：按 URI 与 MIME type 条件匹配。检查 scheme、host、path 和 MIME type。filter 如何声明这些条件会决定可匹配范围。

通过 `startActivity()` 解析隐式 Intent 时，候选 filter 通常还必须声明 `CATEGORY_DEFAULT`。显式 Intent 或使用其他查询 flags 的场景有不同规则。

**Q6: [learning] 隐式 Intent 如何找到目标 Activity？**

系统把隐式 Intent 与已安装组件的 Intent Filter 比较，筛出符合条件的候选，再按解析结果选择启动对象。匹配成功不等于启动必然成功，也不保证只有一个候选。

1. **匹配输入**：解析器检查 Intent 的 action、data（URI 与 MIME type）和 category 与候选 filter 的组合是否符合规则。Intent 携带的每个 category 都必须被 filter 接受。
2. **候选结果**：一个 Activity 可以声明多个 filter，每个 filter 独立表示一组条件。系统可能找到多个候选、没有候选，或显示系统选择器。导出状态、权限和目标平台规则还可能阻止启动。
3. **查询全部候选**：`PackageManager.queryIntentActivities(intent, flags)` 返回符合条件的 Activity。`intent` 是待解析对象，`flags` 控制查询范围。`MATCH_DEFAULT_ONLY` 只保留声明 `CATEGORY_DEFAULT` 的候选。Android 13 及以上 SDK 还提供类型化 flags 重载，具体重载按编译 SDK 确认。包可见性限制也会影响应用能查询到的结果。
4. **解析最佳候选**：`resolveActivity()` 返回系统解析出的结果。若有多个可选项，返回值也可能代表系统 Resolver，而不是唯一的业务目标。

启动前查询可用于判断界面是否提供入口，但包可见性及查询与启动之间的状态变化会影响结果。实际调用仍应处理 `ActivityNotFoundException` 和可能的权限拒绝。

调用方只表达操作意图、无需绑定某个实现类时适合隐式 Intent。对查询结果应结合包可见性、导出状态、权限和实际启动结果判断。

## 第3节　调用入口与服务端校验

**Q7: [learning] startActivitySafely 在调用框架前补齐哪些启动条件？**

ActivityContext.startActivitySafely() 是 Launcher 侧的本地策略网关，在真正调用框架前把启动上下文补完整，但不决定能不能启动成功——裁决在系统服务侧。

1. **补齐启动参数**：intent.addFlags(FLAG_ACTIVITY_NEW_TASK)。从 Launcher 拉起应用本质是从外部任务入口启动，目标 Activity 需要进入新的任务上下文，这是桌面启动应用的标准做法。
2. **补齐动画信息**：setSourceBounds(图标 View 的屏幕边界) 与启动 options，供启动动画使用。
3. **本地前置检查**：安全模式、快捷方式类型、多用户分支等。
4. **职责边界**：Launcher 负责“准备请求”，ATMS 负责“裁决请求”，分层清楚。

**Q8: [learning] 启动请求怎样从 Launcher 进入通用启动链路并跨进程交给 ATMS？**

context.startActivity() 之后进入 Activity 的通用启动路径，最终在 Instrumentation.execStartActivity() 完成跨进程交接，Launcher 阶段到此结束。

1. **通用入口**：Activity.startActivity() 转调 startActivityForResult(intent, -1, options)；mParent 为空时经 mInstrumentation.execStartActivity() 发起，传入 ApplicationThread、mToken 等身份。
2. **跨进程准备**：execStartActivity 先对 Intent 做 migrateExtraStreamToClipData 与 prepareToLeaveProcess。
3. **拿代理并调用**：ActivityTaskManager.getService() 经 ServiceManager 取 ACTIVITY_TASK_SERVICE 的 Binder 代理（Singleton 缓存 IActivityTaskManager），调用 startActivity(...) 把请求送入 system_server。
4. **结果检查**：checkStartActivityResult 把失败码翻译成异常抛回调用方。职责交接完成：Launcher 整理出一份完整启动请求，ATMS 接过请求开始系统侧裁决。

**Q9: [learning] startActivityAsUser 在 ATMS 入口做什么？**

ATMS.startActivityAsUser() 做入口安全收口，把原始启动参数整理成内部请求，再把启动裁决委托给 ActivityStarter。

1. **安全校验**：assertPackageMatchesCallingUid 校验调用包名与 UID 一致，enforceNotIsolatedCaller 拒绝隔离进程，checkTargetUser 校验目标用户合法。
2. **参数整理**：SafeActivityOptions.fromBundle 包装启动选项，userId、resultTo、requestCode 等收进请求。
3. **委托裁决**：ActivityStartController.obtainStarter() 从工厂取一个可配置的 ActivityStarter，链式设置 caller、callingPackage、resolvedType、resultTo、startFlags、activityOptions、userId 等后 execute()。
4. **职责切分**：ATMS 管入口合法性与调用身份，ActivityStarter 管 Task 复用/新建、Flag 落地、前台切换，RootWindowContainer 管恢复分发。

**Q10: [learning] executeRequest 怎样创建 ActivityRecord？**

ActivityStarter.execute() 进入 executeRequest()，把一次抽象的启动请求具象化成 system_server 里的服务端模型 ActivityRecord，后续决策都围绕它展开。

1. **Builder 组装**：ActivityRecord.Builder 设置调用来源（launchedFromPid/Uid/Package）、Intent、resolvedType、ActivityInfo、resultTo、requestCode、activityOptions、sourceRecord 后 build()。
2. **它不是什么**：ActivityRecord 不是客户端的 Activity 实例，只是服务端对这次启动的描述——调用来源、目标组件、返回链路、启动参数、所属任务关系。
3. **下一步**：startActivityUnchecked() 把请求推进到 startActivityInner()，决定挂到哪个 Task、要不要复用、要不要切前台。

## 第4节　启动决策准备

**Q11: [learning] startActivityInner 的主框架是什么，八个阶段各决定什么？**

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

**Q12: [learning] startActivityInner 怎样初始化启动状态并统一修正最终 Flag？**

阶段一 setInitialState() 重置内部状态机并把传入参数存为成员变量，为后续所有判断建立统一上下文。阶段二 computeLaunchingTaskFlags() 综合多个来源重算最终生效的 mLaunchFlags，再回写到真正要分发的 Intent。

1. **初始化上下文**：mStartActivity、mIntent、mSourceRecord、mLaunchMode、mLaunchFlags、mCallingUid、mRealCallingUid 等字段就位，后续 Task 复用、前台切换、Flag 裁决都围绕它们展开。
2. **Flag 修正来源**：目标 Activity 的 launchMode、来源 mSourceRecord、是否指定 mInTask、已有 Intent flag。对 singleTask/singleInstance/singleInstancePerTask，系统可能主动补 FLAG_ACTIVITY_NEW_TASK。
3. **桌面典型结果**：初始 NEW_TASK | RESET_TASK_IF_NEEDED 在大多数情况下被保留。
4. **回写的意义**：mIntent.setFlags(mLaunchFlags) 把修正后的 Flag 写回分发用的 Intent，后续 onNewIntent()、Task.setIntent()、日志、权限授予都基于修正后的 Intent，而不是调用方原始值。

**Q13: [learning] 为什么要记录启动前现场，可复用任务怎样查找？**

阶段三保存启动前的焦点任务快照，供后续判断是否发生真正的任务切换。阶段四 getReusableTask() 回答“系统里是否已有一个足够匹配当前启动语义的旧 Task 可以直接复用”——桌面点图标回到上次页面还是重新打开，关键就在这一层。

1. **Dream 检查**：Dream 是系统屏保/待机展示界面（ACTIVITY_TYPE_DREAM），通常位于普通应用窗口之上；检查 mStoppingActivities 里是否有 Dream 正在停止（dreamStopping），避免后续抢焦点或闪烁。
2. **现场快照**：mPreferredTaskDisplayArea.getFocusedRootTask() 取当前显示区域焦点 RootTask，getTopLeafTask() 取其顶层叶子 Task。Android 14 是 DisplayArea → RootTask → 叶子 Task → ActivityRecord 的分层容器模型，焦点分显示区域管理。快照用于判断任务切换，跨应用切换的动画、焦点、可见性处理与同任务内跳页面不同。
3. **复用前提**：显式指定 launchTaskId 时优先复用该 Task；否则须带 NEW_TASK 且不带 MULTIPLE_TASK（或目标是 singleTask/singleInstance），同时 mInTask 与 resultTo 都为空。
4. **三种查找策略**：singleInstance 与 LAUNCH_ADJACENT 走 findActivity()（按实例找）；普通桌面点击走 RootWindowContainer.findTask()（按历史 Task 找）。
5. **findTask 匹配规则**：先在首选 TaskDisplayArea 找，本区域无理想结果再跨显示区域兜底；先过滤 activityType 不兼容、跨用户、语音会话、正在结束的任务，再优先按目标组件与文档 data 精确匹配，失败才退回 taskAffinity 候选匹配。

## 第5节　任务选择与栈顶恢复

**Q14: [learning] 最终目标 Task 怎样决定，启动参数与准入校验检查什么？**

阶段五把候选 Task 收束成最终结果：reusedTask 命中就直接用，否则 computeTargetTask() 推导。targetTask 仍为 null 就意味着后面必须新建。随后两步确认可落地：算“启动到哪里”，再判“允不允许启动”。

1. **三个变量的语义**：reusedTask 是历史复用命中结果，targetTask 是本次启动最终落点，newTask = (targetTask == null)。二者常相同但语义不同，recycleTask() 会用到这个差异。
2. **computeTargetTask 分支**：命中 NEW_TASK、无 resultTo、无 inTask 时返回 null（走新建路径，桌面点击最常见）；有 sourceRecord 时默认沿用来源任务（应用内跳转）；有 inTask 时用调用方显式指定的任务；其他情况找合适 RootTask 再从顶部非 finishing Activity 反推叶子 Task。
3. **computeLaunchParams**：计算目标 TaskDisplayArea、windowingMode、bounds 等启动位置与窗口参数；普通桌面启动多数落在默认全屏显示区。
4. **isAllowedToStart 总闸门**：权限、安全策略、后台启动限制（BAL）、Lock Task 模式、显示区域策略任一不满足即返回失败，不再挂栈；带 resultTo 时回 RESULT_CANCELED 给调用方。

**Q15: [learning] 复用旧页面还是创建新实例怎样决定？**

阶段六按目标 Task 与栈顶状态分路：有可复用栈顶走 recycleTask() 一次性裁决复用后果，没有则准备向现有任务追加新实例。之后还有一次当前前台栈顶的 singleTop 复查。

1. **保护与预处理**：目标 Task 权重超过上限时直接 removeImmediately 并 START_ABORTED，防止窗口树过重；瞬态隐藏过渡中且不宜抢前台时置 mAvoidMoveToFront。边界：任务权重上限保护（MAX_TASK_WEIGHT_FOR_ADDING_ACTIVITY）是 Android 14 行为，Android 13 源码无此常量。
2. **取栈顶**：newTask 时自然无栈顶；复用任务时取 getTopNonFinishingActivity()——已进入 finishing 的页面不能再执行 onNewIntent() 或作为复用锚点。
3. **recycleTask 六件事**：跨用户兜底（改走 mAddingToTask）→ 补 base intent 与 TASK_ON_HOME → setTargetRootTaskIfNeeded 决定是否拉前台 → START_FLAG_ONLY_IF_NEEDED 提前返回 → complyActivityFlags 落地 CLEAR_TOP/SINGLE_TOP 等语义 → 按结果返回 START_TASK_TO_FRONT、START_DELIVERED_TO_TOP 或 START_SUCCESS。返回非 SUCCESS 时外层立即结束，因为复用已完成。
4. **BROUGHT_TO_FRONT 的来源**：只在复用旧 Task 且真正拉前台时由 setTargetRootTaskIfNeeded 追加，条件是 differentTopTask（焦点任务与被复用任务不同）且 !mAvoidMoveToFront。它是热启动/任务复用分支的标记，不属于冷启动新建 Task 的基础 Flag。
5. **singleTop 复查**：deliverToCurrentTopIfNeeded() 检查当前前台焦点 RootTask 栈顶是否同组件、同用户、进程已附着、满足 SINGLE_TOP flag 或 singleTop 模式（Home 还要求 display area 一致）；成立则直接 deliverNewIntent，返回 START_DELIVERED_TO_TOP。前面围绕目标 Task，这里围绕当前前台栈顶，两者不同。
6. **确保 RootTask 后入栈**：newTask 走 setNewTask（分配 TaskId、挂窗口容器树），mAddingToTask 走 addOrReparentStartingActivity 追加到现有任务顶部。

**Q16: [learning] 入栈与前台切换怎样完成，怎样移交给 resume 恢复链？**

阶段七把目标任务真正提到最前层，阶段八把控制权从 ActivityStarter 移交给 RootWindowContainer 恢复链。mDoResume 是“是否推进前台恢复链”的总开关。

1. **moveToFront**：!mAvoidMoveToFront && mDoResume 时 mTargetRootTask.getRootTask().moveToFront()。Dream 分支：目标不是显示区最顶层根任务、系统正在 Dream 且 Dream 未进入停止尾声时，标成 launchTaskBehind，让 Activity 在 Dream 下面先创建进入可见态，不粗暴打断屏保。
2. **权限善后**：grantUriPermissionUncheckedFromIntent 授予 Intent 携带的 URI 访问能力，grantImplicitAccess 处理 resultTo 回调链的隐式访问授权。
3. **移交前收尾**：新 Task 写 wmCreateTask 事件日志，logStartActivity 记录 WM_CREATE_ACTIVITY，clearLastPausedActivity 清理缓存，startPowerModeLaunchIfNeeded 通知电源管理加速。isTaskSwitch = 启动后任务不同于启动前快照，区分真正的任务切换与应用内跳页。
4. **mDoResume 二次校验**：目标 RootTask 顶部不可聚焦或是 task overlay 时不直接 resume，改做 ensureActivitiesVisible + executeAppTransition 保证先显示和动画；具备前台条件时必要时 moveToFront 修正焦点，再调 resumeFocusedTasksTopActivities。
5. **分工**：startActivityInner 决定“谁进哪个任务、谁在最前”，resumeFocusedTasksTopActivities 决定“真正让谁进入 resumed、需要时拉起进程”。

**Q17: [learning] 恢复栈顶 Activity 时何时需要启动进程？**

startActivityInner 摆正的只是服务端结构，不等于客户端执行到 onResume()。恢复链由 RootWindowContainer 全局分发，Task 找目标，TaskFragment 做切换决策，最终按进程是否就绪分叉。

1. **全局分发**：RootWindowContainer.resumeFocusedTasksTopActivities() 先看 mTaskSupervisor.readyToResume()（延迟恢复阶段整条链暂停），优先尝试启动阶段选中的 targetRootTask，再按 Display → RootTask 扫描可见可聚焦候选，无合适对象时回退聚焦 RootTask、必要时兜底 Home。它解决的是“当前系统前台应该收敛到哪里”。
2. **向下收敛**：Task.resumeTopActivityUncheckedLocked/InnerLocked 沿任务树找真正承担恢复的叶子容器，mInResumeTopActivity 拦递归重入；Task 负责“选谁”，TaskFragment 负责“怎么切”。
3. **TaskFragment 裁决**：检查 next 有效性与未完成的 pause；目标已在合适状态时只补可见性、转场与状态收敛；旧前台仍在运行时先推进 pause；已知目标进程未就绪时可利用等待 pause 的空档提前 startProcessAsync——冷启动优化不是“更快 fork”，而是并行化 pause 与进程启动。
4. **进程已就绪**：通过 ClientTransaction 投递 ActivityResultItem、NewIntentItem、ResumeActivityItem 等事务，真正执行生命周期的是应用进程的 ActivityThread。
5. **进程未就绪**：ActivityTaskSupervisor.startSpecificActivity() 做最后一次热启动确认，仍无可用进程则 ATMS.startProcessAsync() 异步转交 AMS，不在 ATMS 里 fork。
6. **边界**：Android 14 的恢复已不是单栈模型——多 Display、多 TaskDisplayArea、RootTask/叶子 Task、TaskFragment、嵌入式 Activity 交叉影响，真实含义是按显示区域收敛前台容器再协调 pause/visible/config/transition/process。

## 第6节　客户端事务与页面创建

**Q18: [learning] ATMS 如何打包启动与恢复事务？**

realStartActivityLocked() 是 system_server 侧把 Activity 启动事务发给客户端的关键方法：首次启动不是一个单独动作，而是一组事务项——创建实例与推进状态分层。

1. **LaunchActivityItem**：携带 token、intent、ActivityInfo、合并后的全局/覆盖 Configuration、savedState、results、newIntents、启动 options 等，负责把 Activity 创建出来。
2. **生命周期项**：andResume 为 true 时 ResumeActivityItem，否则 PauseActivityItem，决定最终进入的生命周期状态。
3. **调度**：mService.getLifecycleManager().scheduleTransactionAndLifecycleItems(proc.getThread(), launchActivityItem, lifecycleItem)。
4. **设计**：system_server 做的是生命周期事务编排，不直接执行客户端代码；拆成两个事务项让生命周期顺序更清楚，也利于事务系统复用。

**Q19: [learning] ClientTransaction 如何到达应用主线程？**

事务经 ClientTransaction.schedule() 跨进程到客户端，ActivityThread 不在 Binder 线程直接执行，而是转主线程消息，由 TransactionExecutor 按“先非生命周期项、后生命周期项”的顺序执行。

1. **组装发送**：ClientLifecycleManager 把 callback 项（launch）addCallback、生命周期项 setLifecycleStateRequest，scheduleTransaction 经 mClient.scheduleTransaction(this) 发出。
2. **转主线程**：ClientTransactionHandler.scheduleTransaction 先 preExecute，再 sendMessage(H.EXECUTE_TRANSACTION, transaction)。
3. **执行顺序**：executeTransactionItems 逐项执行，先 launch 等非生命周期项，再 resume/pause 生命周期项——先有 Activity 实例，再推进状态机。
4. **职责**：system_server 负责编排，客户端负责执行；ActivityThread 是执行器不是决策者，启动哪个 Activity、以什么状态启动都已在服务端决定。

**Q20: [learning] performLaunchActivity 如何走到 onCreate？**

LaunchActivityItem.execute() 构造 ActivityClientRecord 后调 handleLaunchActivity，真正创建实例和调用 onCreate() 的是 performLaunchActivity()——服务端的 ActivityRecord 在这里变成客户端的 Activity 实例。

1. **准备上下文**：getPackageInfo 取加载代码的包信息，createBaseContextForActivity 建 Activity 的 ContextImpl。
2. **实例化**：mInstrumentation.newActivity(cl, className, intent) 用类加载器创建 Activity 对象。
3. **attach**：activity.attach(...) 装入 appContext、ActivityThread、Instrumentation、token、Application、Intent、ActivityInfo、Configuration、Window 等——窗口骨架在此准备。
4. **onCreate**：mInstrumentation.callActivityOnCreate(activity, r.state) 触发首次 onCreate()，随后 r.activity 置位、状态记为 ON_CREATE。

**Q21: [learning] ActivityThread 如何将 Activity 推进到前台？**

事务执行器处理完创建项后继续生命周期项：handleStartActivity 把状态从 ON_CREATE 推到 ON_START，handleResumeActivity 推进 resume 并把窗口加入窗口系统。

1. **handleStartActivity**：activity.performStart 触发 onStart，状态记 ON_START，updateVisibility(r, true)。
2. **handleResumeActivity**：performResumeActivity 推进到 resume 路径；随后取 r.window 与 DecorView，在 mVisibleFromClient 且未添加过时 wm.addView(decor, l)，窗口正式进入挂接显示路径。
3. **收口点**：不是单纯的 onResume() 回调，而是客户端完成创建、启动、恢复且窗口进入可见路径。onResume 不等于首帧已显示，addView 之后还有 setView、relayout 与绘制。
