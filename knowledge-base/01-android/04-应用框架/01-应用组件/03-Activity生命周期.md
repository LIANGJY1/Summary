# 第 3 章　Activity生命周期

[上一章](02-Context.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-Fragment与ViewModel.md)

## 第1节　可见性与页面切换

**Q1: [learning] Activity 从创建到前后台切换时，常见生命周期回调顺序是什么？**

首次显示、启动另一个 Activity、从后台返回和结束页面的回调序列不同。应按场景理解回调含义，不能把某一条序列当作所有设备状态下的固定承诺。

1. **首次显示**：通常依次调用 `onCreate()`、`onStart()`、`onResume()`。
2. **同进程从 A 启动 B**：A 先调用 `onPause()`，随后 B 创建并进入 `onResume()`。A 完全不可见后才调用 `onStop()`。多窗口和转场可能改变可见状态。
3. **从停止状态返回**：通常依次调用 `onRestart()`、`onStart()`、`onResume()`。
4. **结束 Activity**：按返回结束页面时先调用 `onPause()`。若离开可见状态，再调用 `onStop()`，随后调用 `onDestroy()`。配置变化重建也可能触发销毁，但原因与用户结束页面不同。

`onStart()` 表示 Activity 进入可见状态，`onResume()` 表示它进入前台交互状态，`onPause()` 表示失去前台交互，`onStop()` 表示不再可见。多窗口、窗口转场、配置变化和系统版本会影响具体顺序。按回调语义管理资源，不依赖所有场景都走同一条路径。

**Q2: [learning] 一次恢复事务为何能触发多个生命周期回调？**

系统下发的是目标状态。Android 13 的 TransactionExecutor 会根据客户端记录的当前状态，补齐到达目标所需的中间步骤。

executeCallbacks 先执行启动等事务项。executeLifecycleState 随后调用 cycleToPath，保留最后一步给目标生命周期项执行。例如刚创建的实例要进入恢复态，需要先经过启动阶段。已经启动但处于暂停态的实例恢复时，无须再执行创建。

排查重复回调时，先确认是否为同一实例，再对齐事务项、执行前状态和应用回调。不能按回调数量反推跨进程调用次数。

**Q3: [learning] 可见性、恢复状态与窗口焦点分别适合管理什么？**

生命周期与窗口焦点是不同信号。可见页面可能暂停，恢复中的页面也不保证已获得输入焦点。

1. **可见期间** → 用 onStart 和 onStop 管理展示相关订阅与刷新，避免被透明 Activity 部分遮挡就错误冻结。
2. **恢复期间** → 用 onResume 和 onPause 管理仅在活跃交互阶段需要的工作，保持回调轻量。
3. **焦点与独占资源** → 输入就绪还应检查窗口焦点。Android 10 起多个 Activity 可同时恢复，独占资源需结合最高恢复状态与资源自身的可用性回调。

**Q4: [learning] 从 A 启动 B 时，A 的 onPause 为什么可能拖慢 B？**

常规同进程全屏切换中，A 与 B 的生命周期回调共享主线程。A 暂停回调耗时会延迟 B 的启动和首帧。

1. **典型顺序** → A 暂停，B 创建、启动并恢复。A 若完全不可见，再进入停止状态。
2. **适用边界** → 多窗口、已有实例复用和允许并行恢复的启动路径可能改变顺序，不能把全部创建工作都视为必须等 A 暂停结束。
3. **处理原则** → 暂停时只做必要的轻量收尾。耗时工作按资源归属移到后台，简单挪到 onStop 仍可能阻塞同一主线程。

## 第2节　窗口挂接与首帧

**Q5: [learning] setContentView 后应用内容为什么不直接成为窗口根 View？**

PhoneWindow 是应用侧 Window 的实现，负责生成并持有 DecorView、解析窗口主题属性并保存窗口参数（`core/java/com/android/internal/policy/PhoneWindow.java` 本地核对）。DecorView 是窗口根 ViewGroup，内部包含由框架管理的窗口部件，以及承载应用内容的内容容器。

setContentView 把应用布局放进内容容器。需要调整状态栏背景、标题栏等框架部件时，应使用对应主题属性，而不是直接修改 DecorView 内部控件。

**Q6: [learning] 在 onCreate 里读取根 View 宽高得到 0，应该等到哪个时机？**

onCreate 执行时根 View 通常还没有完成首次 layout，因此 getWidth() / getHeight() 可能仍为 0。透明或无标题主题本身不会让 View 提前得到尺寸。

读取实际布局尺寸时可选：

1. **布局完成后读取**：在根 View 上注册 `OnLayoutChangeListener`，首次布局回调中读取宽高。只需读取一次时，在回调里移除监听器。
2. **绘制前读取**：使用 `doOnPreDraw` 等一次性预绘制回调，在首帧绘制前读取已经确定的布局尺寸。

**Q7: [learning] 为什么 onResume 返回时首帧还可能没出现？**

onResume 表示 Activity 已进入恢复阶段，不保证主窗口已加入系统或完成绘制。Android 13 的 ActivityThread 与 ViewRootImpl 还需完成以下工作。

1. **挂接窗口** → handleResumeActivity 判断可见性，首次显示时将窗口根视图加入 WindowManager。
2. **遍历** → performTraversals 中进行初步测量，按需通过 relayout 协商窗口边界与 Surface，再完成必要的重新测量、布局和绘制。
3. **呈现** → 应用提交缓冲区后，系统还需合成并显示。排查启动慢要按所需指标区分首帧提交与实际呈现。

**Q8: [learning] Android 的 StartingWindow 是什么，什么时候显示与移除？**

StartingWindow 是系统在 Activity 启动过程中可能显示的临时窗口，用于在应用真实窗口准备期间提供过渡画面。它不是应用 Activity 主窗口的首帧。

1. **可能的内容**：系统可根据启动类型和条件使用启动画面或任务快照。冷启动、任务切换和复用场景的选择可能不同。
2. **出现条件**：是否创建取决于启动路径、主题和系统策略。主题中的 windowDisablePreview 也不是所有系统来源启动路径都生效，因此不能认为每次启动都有，或配置后一定没有。
3. **移除与首帧**：真实窗口绘制就绪后，系统按启动窗口的移除和转场逻辑切换。StartingWindow 已显示或移除不等同于应用主窗口已真正显示到屏幕。
4. **排查应用**：黑闪或白屏时应对齐 StartingWindow、应用主窗口与下层图层的出现和隐藏时刻，先确认异常帧显示的是哪个窗口。

依据：Android 13 的 StartingSurfaceController、ActivityRecord.validateStartingWindowTheme 和 AppTransitionController.transitionGoodToGo。

**Q9: [learning] 启动遮罩能否在窗口获焦时移除？**

不能只靠 onWindowFocusChanged(true)。它表示窗口取得输入焦点，无法证明新内容已经可见。

1. **内容就绪** → 若只要求数据和布局准备好，可按业务就绪信号控制启动画面的保留，避免等待被遮罩自身阻止的绘制。
2. **帧已提交** → Android 10 起，硬件加速绘制可用 registerFrameCommitCallback 观察缓冲区提交。提交时仍可能尚未完成显示合成。
3. **帧已呈现** → 验证是否黑闪时对齐帧时间线与启动窗口移除时刻，区分遮罩消失和真实内容出现。

**Q10: [learning] 首帧很快但页面仍是骨架，reportFullyDrawn 能说明什么？**

初始显示耗时（TTID，Time to Initial Display）衡量应用首次画面出现，画面可能只有骨架。reportFullyDrawn 由应用报告关键内容已准备完成，能否代表可用取决于调用条件。

例如列表页可等首屏数据绑定且关键控件可操作后再报告。多个模块分别加载时，AndroidX 的 FullyDrawnReporter 可汇总就绪信号，避免只因骨架绘制就过早报告。

## 第3节　切换、重建与实例替换

**Q11: [learning] Activity 切换时短暂看到前后两个页面，窗口动画期间发生了什么？**

某些窗口转场会让旧 Activity 的窗口内容与新 Activity 的首帧在一段时间内都参与显示合成，因此画面可能短暂重叠。它不是两个 Activity 同时处于 resumed 状态的证明。

1. **内容来源**：旧窗口可能在 Activity 开始退出后仍保留已提交的 Surface 内容，新 Activity 则创建自己的窗口并提交首帧。
2. **画面变化**：窗口转场按动画进度调整位置、透明度或层级，SurfaceFlinger 合成两侧的缓冲区。
3. **透出与闪烁**：新 Activity 使用透明主题或无背景时，动画可能透出旧窗口。如出现闪烁，还要检查窗口背景、Surface 提交时机和过渡动画配置。

对话框若在过渡期间出现，也要结合窗口类型、显示时序和目标显示检查，不能仅从 Activity 回调顺序判断画面归属。

**Q12: [learning] Activity 生命周期回调里哪些时序操作容易造成白屏、旧界面更新或闪烁？**

这类问题通常由重活占用首帧、生命周期外仍执行回调，或额外窗口干扰转场造成。排查时先把操作绑定到正确时点，并让异步结果服从当前 Activity/视图生命周期。

1. 在 `onResume()` 做重活：同步 I/O、图片解码或长计算会占用主线程首帧预算。`doOnPreDraw` 在当前帧绘制前执行，在其中启动重活仍可能推迟首帧。把重活放到后台线程，并在首帧之后按需更新 UI。
2. **延迟任务跨入后台**：`postDelayed` 回调在 Activity 停止后仍可能运行并触碰界面。使用可取消句柄，在 `onStop()` 取消不再需要的任务，或通过生命周期感知的调度收敛回调。
3. **首帧前显示 Toast/Dialog**：额外窗口会改变层级或 Insets 条件，使首帧和窗口过渡更难判断。确认它确实需要在首帧前显示，并核对窗口类型和时机。
4. 在 `onPause()` 提交 UI 变化：Activity 已失去前台交互，此时修改的布局可能很快不可见，也可能与窗口动画竞争。将可见性相关变更放到合适的 resumed 状态。
5. **异步结果写入旧实例**：配置重建或视图销毁后，旧回调仍可能持有旧 Activity/View。让界面观察生命周期感知的数据，并在结果应用前确认当前 owner 有效。

**Q13: [learning] 配置重建时，ActivityThread 如何替换旧 Activity？**

系统决定重建后，ActivityThread 可以在同一进程内销毁旧 Activity，再用原有客户端记录启动新实例。配置变化是否需要重建见[资源与主题](../05-资源与主题/01-资源与主题.md)。

1. **收尾**：Android 13 的 handleRelaunchActivityInner 根据当前状态补做暂停和停止，按需保存状态，再销毁旧实例。
2. **交接**：清除记录里的旧 Activity 和窗口引用，合并待交付结果与新 Intent，更新覆盖配置。
3. **重建**：调用 handleLaunchActivity 创建新实例。进程号可能不变，旧实例字段不会自动复制。

在同一次旋转中记录进程号、Activity 实例标识、isChangingConfigurations 与新实例配置。若页面只收到 onConfigurationChanged，先确认这次是否真的发生了重建。

## 第4节　实例状态与视图恢复

**Q14: [learning] 哪些页面字段需要显式写入实例状态？**

需要在原页面恢复时找回、无法由视图自动保存或由现有数据重新推导的轻量临时字段，需要显式保存。业务记录另由数据层持久化。

例如页面用普通成员字段保存当前编辑步骤，文本框已有稳定标识且启用了状态保存。恢复时先验证文本是否自动恢复，再为步骤编号保存独立字段。不要把整份数据列表重复写入 Bundle。

在 onSaveInstanceState 返回前完成快照并调用父类实现。回调结束后才异步写入的数据不能作为本次恢复的可靠依据。

**Q15: [learning] Activity 的实例状态保存与恢复分别发生在什么时候？**

系统决定保存实例状态时，保存与停止的相对顺序取决于运行平台和目标版本。恢复新实例时可在两个回调中读取。

1. **保存** → 在 Android 9 及以上且应用面向 API 28 及以上时，保存发生在 onStop 之后。旧兼容行为在停止前保存，与暂停的先后不保证。
2. **onCreate** → 新建时参数可能为空，按是否存在状态决定初始化或恢复。
3. **onRestoreInstanceState** → 有保存状态时才进入，通常在 onStart 后、onResume 前，适合恢复已创建的视图。

不能据保存时序推断 Fragment 事务一定安全，提交前还应检查 FragmentManager.isStateSaved。

**Q16: [learning] 系统如何保存和恢复 View 层次状态？**

Activity 的默认实现把窗口内 View 的状态沿“Activity → Window → 内容容器 → 逐级子 View”的委托链收集，每个设置了 `android:id` 的 View 以 id 为键存入一个 SparseArray，没有 id 的 View 不会被自动保存。

1. **保存链**：`onSaveInstanceState()` 默认实现调用 `mWindow.saveHierarchyState()` 并把结果存入 Bundle（Android 13 `Activity.java` 本地核对）。`PhoneWindow.saveHierarchyState()` 让内容容器执行 `saveHierarchyState()`，另外记录当前焦点 View 的 id 用于恢复焦点。
2. **逐级分发**：`ViewGroup.dispatchSaveInstanceState()` 先保存自身状态，再递归通知每个子 View。`View.dispatchSaveInstanceState()` 只在设置了有效 id 且未通过 `android:saveEnabled` 关闭保存时回调 `onSaveInstanceState()`，以 id 为键写入 SparseArray，子类覆写时不调用父类实现会抛 `IllegalStateException`。
3. **恢复链**：`onRestoreInstanceState()` 的默认实现调用 `mWindow.restoreHierarchyState()`，按同样顺序逐级分发，各 View 用自身 id 从 SparseArray 取回状态。这也决定了恢复必须发生在 View 树构建完成之后，也就是 `onStart()` 之后。

## 第5节　AndroidX 宿主与状态恢复

**Q17: [learning] ComponentActivity 怎样向子组件提供生命周期和状态管理能力？**

ComponentActivity 实现多种宿主接口，使 Fragment、View 和 Compose 能按需取得生命周期、ViewModel、保存状态和返回分发能力。

1. **创建** → 恢复已登记的轻量状态，并建立当前实例的生命周期与结果分发机制。
2. **视图树** → 设置内容时把相关宿主挂到 DecorView，子视图可沿视图树查找对应能力。
3. **配置重建** → 新实例可接管前一实例保留的 ViewModelStore，但有自己的生命周期。永久销毁时清理不再使用的模型。
4. **进程恢复** → 原内存对象不再存在，只能用已保存状态及持久数据重建。

依据为 AndroidX Activity 的 ComponentActivity.kt。

**Q18: [learning] 重建后 SavedStateRegistry 如何把状态交还给组件？**

AndroidX 的 SavedStateRegistry 用键关联保存与恢复。提供者在宿主保存状态时贡献数据，新实例使用相同的键取回已经保存的内容。

consumeRestoredStateForKey 会消费该键的恢复数据。同一个键再次读取可能为空。若两个组件共用同一宿主，各自注册时要避免键冲突。恢复后仍需为下一次保存注册提供者。

验证时只恢复轻量的页面标识，再由数据层读取正文。手动重新打开一个全新任务不能验证原任务的状态恢复。依据为 AndroidX SavedStateRegistry 与 SavedStateRegistryController。

## 第6节　系统栏与返回

**Q19: [learning] enableEdgeToEdge 怎样兼容不同 Android 版本的系统栏？**

`enableEdgeToEdge()` 让应用内容延伸到系统栏区域，再按 Android 版本配置系统栏外观和 inset 行为。AndroidX Activity 将版本差异拆到不同实现中，减少调用方直接维护窗口标志的分支。

1. **版本分支**：实现按 API 级别选择窗口配置。低版本需自行处理系统栏透明度和图标明暗，较新版本可使用平台提供的 edge-to-edge 能力。
2. **强制对比度**：API 29 及以上的导航栏强制对比度由系统策略处理，应用不应假设自绘背景会完全覆盖系统调整。
3. **内容避让**：内容绘制到系统栏下方后，交互控件仍须按 WindowInsets 留出安全区域。启用 edge-to-edge 不会自动解决所有布局遮挡。

依据：AndroidLibs/androidx/activity 的 EdgeToEdge.kt。

**Q20: [learning] OnBackPressedDispatcher 怎样决定谁处理返回？**

分发器通常按注册逆序查找当前可用且启用的回调，只交给第一个匹配者。没有匹配者时走宿主的默认处理。

1. **作用范围** → 绑定 LifecycleOwner 后，回调通常在至少 STARTED 时参与分发，宿主销毁后自动移除。仅服务于 Fragment 视图的逻辑应绑定 viewLifecycleOwner。
2. **临时让出** → 用 isEnabled 控制是否参与，避免频繁移除再注册改变优先级。
3. **预测性返回** → 支持的 AndroidX 版本可对接平台提交与进度回调，手势取消时恢复预览状态。

依据为 AndroidX 的 OnBackPressedDispatcher.kt。

## 第7节　AndroidX 结果回调与生命周期

**Q21: [learning] Activity Result 在页面重建后怎样找到对应回调？**

重建时重新注册回调，ActivityResultRegistry 利用保存的请求映射与待处理结果完成关联。旧回调对象本身不会跨进程保留。

1. **注册** → 在生命周期进入 STARTED 前无条件、同序注册各个契约。ComponentActivity 自动生成的注册键依赖顺序，系统请求码是另一套标识。
2. **启动与返回** → 契约负责构造请求并解析结果。结果到达而回调暂不可用时，注册表可先保存结果，等重新活跃后交付。
3. **恢复** → 注册表在创建流程中恢复已保存的映射。业务所需的其他状态要另行保存，不能保证未持久化的任意中间对象都能恢复。

依据为 AndroidX 的 ComponentActivity 与 ActivityResultRegistry。

**Q22: [learning] Activity 的生命周期怎样转换成 Lifecycle 事件？**

AndroidX 的 ReportFragment.injectIfNeededIn 建立事件来源，不同平台使用不同的转发回调。

1. **Android 10 之前** → 通过无界面的 ReportFragment 将宿主创建、启动、恢复等阶段转换为 Lifecycle 事件。
2. **Android 10 及以上** → 使用 ActivityLifecycleCallbacks 的前置和后置回调，向上转换在宿主对应回调后分发，向下转换在宿主对应回调前分发。
3. **状态通知** → LifecycleRegistry 接收事件，推进观察者状态。自定义 LifecycleOwner 需要自行驱动相应状态转换。

依据为 AndroidX 生命周期库的 ReportFragment.android.kt。

**Q23: [learning] LifecycleRegistry 怎样让多个观察者的状态一致？**

LifecycleRegistry 先更新目标状态，再按方向逐级分发。回调发生重入时会重新检查目标，避免沿已失效的状态继续派发。

1. **向上** → forwardPass 按注册顺序推进落后的观察者。
2. **向下** → backwardPass 按注册逆序让超前的观察者退回目标状态。
3. **重入** → 派发过程中再次改变状态会标记 newEventOccurred，外层同步循环重新比较观察者与目标状态。
4. **销毁** → 同步到 DESTROYED 后清理观察者集合。

依据为 AndroidX LifecycleRegistry 的 moveToState 和 sync。

**Q24: [learning] 中途添加的生命周期观察者为什么能立即收到事件？**

LifecycleRegistry.addObserver 会将新观察者逐级推进到允许的目标状态，当前已经 RESUMED 时，通常依次收到 ON_CREATE、ON_START 和 ON_RESUME。

1. **目标上限** → 综合宿主状态、前一个观察者状态与嵌套派发中的父状态，防止新观察者在重入时超前。
2. **逐次检查** → 每派发一个事件后重新计算目标。观察者自行移除时终止推进。

这里同步的是生命周期状态，LiveData 是否重发数据还取决于其活跃条件与数据版本。

**Q25: [learning] removeObserver 为什么不派发 ON_DESTROY？**

移除观察者只解除订阅，宿主并没有因此销毁。LifecycleRegistry 不会伪造停止或销毁事件。

1. **主动移除** → 同时释放该观察者持有的资源，不能再等待它收到宿主销毁通知。
2. **跟随宿主** → 若资源应持续到宿主销毁，让观察者保持注册，在对应生命周期回调中清理。

例如因网络中断临时解除会话观察，不应因此执行原本只在页面停止时触发的会话结束操作。
