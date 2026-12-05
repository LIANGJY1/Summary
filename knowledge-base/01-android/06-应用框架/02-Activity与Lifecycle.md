# Activity 生命周期与 Lifecycle

> 合并 Activity 生命周期、ComponentActivity/ActivityResult 与 LifecycleRegistry。

## 第一章 Activity 生命周期

**Q1: [learning] Activity 从创建到前后台切换时，常见生命周期回调顺序是什么？**

首次显示、启动另一个 Activity、从后台返回和结束页面的回调序列不同。应按场景理解回调含义，不能把某一条序列当作所有设备状态下的固定承诺。

1. **首次显示**：通常依次调用 `onCreate()`、`onStart()`、`onResume()`。
2. **同进程从 A 启动 B**：A 先调用 `onPause()`，随后 B 创建并进入 `onResume()`。A 完全不可见后才调用 `onStop()`。多窗口和转场可能改变可见状态。
3. **从停止状态返回**：通常依次调用 `onRestart()`、`onStart()`、`onResume()`。
4. **结束 Activity**：按返回结束页面时先调用 `onPause()`。若离开可见状态，再调用 `onStop()`，随后调用 `onDestroy()`。配置变化重建也可能触发销毁，但原因与用户结束页面不同。

`onStart()` 表示 Activity 进入可见状态，`onResume()` 表示它进入前台交互状态，`onPause()` 表示失去前台交互，`onStop()` 表示不再可见。多窗口、窗口转场、配置变化和系统版本会影响具体顺序。按回调语义管理资源，不依赖所有场景都走同一条路径。

**Q2: [learning] Activity 执行到 onResume 后界面还没出现，首帧前后经历了哪些阶段？**

以 Android 13 AOSP 冷启动为例，首帧链路分三步：

1. **创建应用与 Activity**：`ActivityThread.performLaunchActivity()` 创建 Activity 并确保 `Application` 已初始化，随后调用 `Activity.attach()` 和 `onCreate()`。`setContentView()` 把应用布局加载并放入窗口的内容容器，创建或接入 View 对象。此时还不代表 View 树已经完成首次遍历。
2. **推进生命周期并加入窗口**：Activity 进入 `onStart()`、`onResume()` 后，`ActivityThread.handleResumeActivity()` 将可见窗口加入 `WindowManager`。`onResume()` 只表示生命周期进入 resumed 状态。
3. **遍历并呈现首帧**：`ViewRootImpl.performTraversals()` 发起 View 树遍历。

    1. **测量与布局**：为各 View 确定宽高和位置。
    2. **绘制**：根据测量与布局结果生成界面内容。

随后框架通过 relayout 与系统协商窗口 frame 和 Surface，绘制结果进入缓冲区，再交由系统合成并呈现。完成 `setContentView()` 只表示内容视图已接入窗口，不表示测量、布局、绘制和屏幕呈现已经完成。

因此，`onResume()` 不代表首帧已显示。首帧耗时应以首帧实际呈现为终点，例如 TTID（Time to Initial Display，初始显示耗时），而不是量到 `onResume()`。调用链可在 Android 13 的 `ActivityThread.java`、`Activity.java` 和 `ViewRootImpl.java` 中核对。

**Q3: [learning] 启动页该等 onWindowFocusChanged() 还是首帧回调再关闭？**

`onWindowFocusChanged(true)` 只表示窗口获得输入焦点，不承诺窗口内容已经绘制或提交到显示合成链路。需要避免启动遮罩早于内容消失时，应等内容首帧对应的缓冲区提交，再移除遮罩。这仍不等于面板已经完成物理扫描显示。

四个可观测时点的承诺强度不同：

1. `onResume()`：Activity 进入 resumed 状态，可以处理前台生命周期工作。不承诺像素已绘制。
2. `onPostResume()`：框架在 `onResume()` 之后回调。仍不承诺首帧已经绘制。
3. `onWindowFocusChanged(true)`：窗口取得输入焦点。它不等于首帧已绘制，也不保证用户已经看到新内容。
4. **首帧缓冲区提交**：例如 API 29 起可用的 `registerFrameCommitCallback()` 可观察 ViewRoot 的帧缓冲提交。提交之后 SurfaceFlinger 仍需合成并显示。若要判断实际呈现时刻，应使用帧时间线或 presentation timestamp 等显示侧证据。

因此，焦点变化适合处理输入焦点语义。以新内容替换启动遮罩时，应按所需的可见性保证选择帧提交或实际呈现时点。

**Q4: [learning] setContentView 后应用内容为什么不直接成为窗口根 View？**

PhoneWindow 是应用侧 Window 的实现，负责生成并持有 DecorView、解析窗口主题属性并保存窗口参数（`core/java/android/internal/policy/PhoneWindow.java` 本地核对）。DecorView 是窗口根 ViewGroup，内部包含由框架管理的窗口部件，以及承载应用内容的 ContentFrameLayout。

setContentView 把应用布局放进内容容器。需要调整状态栏背景、标题栏等框架部件时，应使用对应主题属性，而不是直接修改 DecorView 内部控件。

**Q5: [learning] 在 onCreate 里读取根 View 宽高得到 0，应该等到哪个时机？**

onCreate 执行时根 View 通常还没有完成首次 layout，因此 getWidth() / getHeight() 可能仍为 0。透明或无标题主题本身不会让 View 提前得到尺寸。

读取实际布局尺寸时可选：

1. **布局完成后读取**：在根 View 上注册 `OnLayoutChangeListener`，首次布局回调中读取宽高。只需读取一次时，在回调里移除监听器。
2. **绘制前读取**：使用 `doOnPreDraw` 等一次性预绘制回调，在首帧绘制前读取已经确定的布局尺寸。

**Q6: [learning] 旋转屏幕或切换深色模式后，Activity 为什么有时回调、有时重建？**

系统根据 Activity 是否声明自行处理某类配置变化，决定调用 `onConfigurationChanged()` 还是销毁并重建 Activity。未在 `android:configChanges` 中覆盖的变化通常会触发重建。该属性只应列出 Activity 确实能自行适配的配置类型。

1. **声明处理的变化**：例如 `orientation` 表示屏幕方向变化，`screenSize` 表示可用屏幕尺寸变化，`uiMode` 可包含夜间模式变化。当 targetSdk 达到 API 13 时，方向变化通常还需同时处理 `screenSize`。走该路径时 Activity 实例继续存活、不发生重建，因此不触发 `onSaveInstanceState()` 与 `onRestoreInstanceState()`。
2. **未声明的变化**：若清单没有声明相应配置，系统通常通过 Activity relaunch 让新实例加载新资源与配置。AAOS 13 源码路径经过 `ActivityThread.handleRelaunchActivity()` 与 `handleRelaunchActivityInner()`。
3. **进程边界**：系统配置 relaunch 和应用调用 `Activity.recreate()` 都会创建新的 Activity 实例，但它们本身不等于重启应用进程。不要依赖 Activity 实例字段保留状态，也不要以异步任务是否存活来区分两种路径。

配置项名称与变化覆盖关系以应用 targetSdk 和目标 Android 版本的 Activity manifest 文档为准。

**Q7: [learning] 进程被系统回收后页面状态丢失，onSaveInstanceState 哪些内容需要自己保存？**

系统预计 Activity 可能被销毁并恢复时，会调用 onSaveInstanceState 保存轻量的临时界面状态。用户按返回结束页面或应用调用 finish() 时，系统不保证调用它（Android 官方文档口径）。因此它不适合保存必须持久化的业务数据。

状态丢失常见于：

1. **只依赖 View 自动保存**：自定义字段需要显式写入 Bundle。需要 View 层状态时还要调用父类实现。
2. **异步保存**：回调返回前状态快照可能已经完成，恢复时拿不到尚未写入的数据。
3. **只放在静态字段或单例**：进程死亡后内存状态会一并消失。

把轻量临时状态写入 Bundle，在 onCreate 或 onViewCreated 恢复。用户数据与必须持久化的业务状态应由数据层保存。

**Q8: [learning] Activity 切换时短暂看到前后两个页面，窗口动画期间发生了什么？**

某些窗口转场会让旧 Activity 的窗口内容与新 Activity 的首帧在一段时间内都参与显示合成，因此画面可能短暂重叠。它不是两个 Activity 同时处于 resumed 状态的证明。

1. **内容来源**：旧窗口可能在 Activity 开始退出后仍保留已提交的 Surface 内容，新 Activity 则创建自己的窗口并提交首帧。
2. **画面变化**：窗口转场按动画进度调整位置、透明度或层级，SurfaceFlinger 合成两侧的缓冲区。
3. **透出与闪烁**：新 Activity 使用透明主题或无背景时，动画可能透出旧窗口。如出现闪烁，还要检查窗口背景、Surface 提交时机和过渡动画配置。

对话框若在过渡期间出现，也要结合窗口类型、显示时序和目标显示检查，不能仅从 Activity 回调顺序判断画面归属。

**Q9: [learning] 启动指标显示首帧很快但页面仍是骨架，首帧与 reportFullyDrawn 分别表示什么？**

首帧表示界面已开始绘制。reportFullyDrawn() 表示应用认为关键内容已可用，并向系统报告启动完成（Android 官方文档口径）。两者应按各自语义采集：首帧可能只显示占位骨架，不能代替“主要内容已可用”的指标。

**Q10: [learning] Activity 生命周期回调里哪些时序操作容易造成白屏、旧界面更新或闪烁？**

这类问题通常由重活占用首帧、生命周期外仍执行回调，或额外窗口干扰转场造成。排查时先把操作绑定到正确时点，并让异步结果服从当前 Activity/视图生命周期。

1. 在 `onResume()` 做重活：同步 I/O、图片解码或长计算会占用主线程首帧预算。`doOnPreDraw` 在当前帧绘制前执行，在其中启动重活仍可能推迟首帧。把重活放到后台线程，并在首帧之后按需更新 UI。
2. **延迟任务跨入后台**：`postDelayed` 回调在 Activity 停止后仍可能运行并触碰界面。使用可取消句柄，在 `onStop()` 取消不再需要的任务，或通过生命周期感知的调度收敛回调。
3. **首帧前显示 Toast/Dialog**：额外窗口会改变层级或 Insets 条件，使首帧和窗口过渡更难判断。确认它确实需要在首帧前显示，并核对窗口类型和时机。
4. 在 `onPause()` 提交 UI 变化：Activity 已失去前台交互，此时修改的布局可能很快不可见，也可能与窗口动画竞争。将可见性相关变更放到合适的 resumed 状态。
5. **异步结果写入旧实例**：配置重建或视图销毁后，旧回调仍可能持有旧 Activity/View。让界面观察生命周期感知的数据，并在结果应用前确认当前 owner 有效。

**Q11: [learning] onStart()/onStop() 与 onResume()/onPause() 两对回调分别以什么维度划分 Activity 状态，为什么要拆成两对？**

两对回调对应两个正交维度：`onStart()` 与 `onStop()` 以“是否在屏幕上可见”划界，`onResume()` 与 `onPause()` 以“是否位于前台、持有输入焦点可交互”划界。拆成两对是为了让“可见但不可交互”的状态有独立表达，把资源管理代码挂到正确的粒度上。

1. **可见维度**：`onStart()` 之后 Activity 已经出现在屏幕上，`onStop()` 之后完全不可见。需要“看得见就工作”的资源挂在这一对里，例如界面刷新、地图渲染、动画播放。
2. **前台可交互维度**：`onResume()` 之后 Activity 位于前台并持有输入焦点，`onPause()` 表示失去前台交互。需要独占用户注意力的资源挂在这一对里，例如相机取景、高精度传感器监听。
3. **正交组合的实证**：被对话框样式或透明 Activity 覆盖时，以及 Android 7.0 起的多窗口中，非焦点 Activity 处于 paused 但仍可见，只回调 `onPause()` 而不回调 `onStop()`。若把“暂停视频”“停止刷新”写进 `onPause()`，多窗口里仍然可见的页面会被错误冻结。
4. **多显示补充**：多显示与桌面形态下系统还可能让多个 Activity 同时处于 resumed 状态，“位于前台”与“可见”因此更不能互相替代。

实践中按资源归属落位：需要持续展示的内容与可见性回调绑定，需要独占用户注意力的资源与前台回调绑定。

**Q12: [learning] 从 Activity A 启动 B 时，A 的 onPause() 与 B 的 onResume() 谁先执行，这对 onPause() 中的代码有什么约束？**

A 的 `onPause()` 先执行，并且系统要等它执行完才推进 B 的创建与恢复，因此 `onPause()` 里的耗时操作会直接推迟 B 的 `onResume()` 与首帧呈现。

1. **顺序的来源**：切换时系统先向 A 发送暂停事务，等应用上报暂停完成后才恢复下一个 Activity。Android 13 的 `TaskFragment.startPausing()` 注释明确返回时系统正等待客户端上报暂停完成，`completePause()` 收尾后才触发恢复逻辑。B 的 `onCreate()`、`onStart()`、`onResume()` 都排在这个完成点之后。
2. **耗时后果**：`onPause()` 中的同步 I/O、大对象释放或复杂计算占用的是两页切换的关键路径，B 的首帧随之延后，用户感知为切换卡顿。
3. **正确做法**：`onPause()` 只做轻量工作，例如停止动画、保存轻量临时状态。较重的资源释放推迟到 `onStop()`，此时 A 已完全不可见，不再阻塞 B 的显示。

**Q13: [learning] 配置变更或低内存导致 Activity 重建时，onSaveInstanceState() 的调用时机随 targetSdk 如何变化，状态应在 onCreate() 还是 onRestoreInstanceState() 中恢复？**

保存时机以 targetSdk 的 API 28（Android 9.0）为分界：达到 28 时固定在 `onStop()` 之后调用，低于 28 时在 `onStop()` 之前、与 `onPause()` 的先后没有保证。恢复推荐 `onRestoreInstanceState()`，它只在确有状态可恢复时回调，参数 Bundle 必有值。

1. **保存时机的版本分界**：targetSdk 达到 API 28 后，`onSaveInstanceState()` 固定在 `onStop()` 之后，应用可以安全地在 `onStop()` 里提交 Fragment 事务。低于 28 时发生在 `onStop()` 之前，无法保证与 `onPause()` 的先后（`Activity.onSaveInstanceState()` 注释口径，已按 Android 13 本地源码核对）。
2. `onCreate()` 恢复：正常启动时传入的 Bundle 为 null，必须判空后才能使用。适合恢复不依赖 View 树的业务数据。
3. `onRestoreInstanceState()` 恢复：系统只在携带了保存状态时才回调（`ActivityThread.handleStartActivity()` 中 `r.state` 非空才调用），位于 `onStart()` 之后、`onResume()` 之前。无需判空，适合恢复界面相关状态。

需要区分“从未保存”与“有保存状态”时走 `onCreate()` 判空路径。界面状态统一放 `onRestoreInstanceState()` 可以省掉判空样板。

**Q14: [learning] View 层次结构的状态为什么会随 onSaveInstanceState() 自动保存，从 Activity 到单个 View 的保存与恢复链路是怎样的？**

Activity 的默认实现把窗口内 View 的状态沿“Activity → Window → 内容容器 → 逐级子 View”的委托链收集，每个设置了 `android:id` 的 View 以 id 为键存入一个 SparseArray，没有 id 的 View 不会被自动保存。

1. **保存链**：`onSaveInstanceState()` 默认实现调用 `mWindow.saveHierarchyState()` 并把结果存入 Bundle（Android 13 `Activity.java` 本地核对）。`PhoneWindow.saveHierarchyState()` 让内容容器执行 `saveHierarchyState()`，另外记录当前焦点 View 的 id 用于恢复焦点。
2. **逐级分发**：`ViewGroup.dispatchSaveInstanceState()` 先保存自身状态，再递归通知每个子 View。`View.dispatchSaveInstanceState()` 只在设置了有效 id 且未通过 `android:saveEnabled` 关闭保存时回调 `onSaveInstanceState()`，以 id 为键写入 SparseArray，子类覆写时不调用父类实现会抛 `IllegalStateException`。
3. **恢复链**：`onRestoreInstanceState()` 的默认实现调用 `mWindow.restoreHierarchyState()`，按同样顺序逐级分发，各 View 用自身 id 从 SparseArray 取回状态。这也决定了恢复必须发生在 View 树构建完成之后，也就是 `onStart()` 之后。

**Q15: [learning] Android 的 StartingWindow 是什么，什么时候显示与移除？**

StartingWindow 是系统在 Activity 启动过程中可能显示的临时窗口，用于在应用真实窗口准备期间提供过渡画面。它不是应用 Activity 主窗口的首帧。

1. **可能的内容**：系统可根据启动类型和条件使用启动画面或任务快照。冷启动、任务切换和复用场景的选择可能不同。
2. **出现条件**：是否创建取决于启动路径、主题和系统策略。主题中的 windowDisablePreview 也不是所有系统来源启动路径都生效，因此不能认为每次启动都有，或配置后一定没有。
3. **移除与首帧**：真实窗口绘制就绪后，系统按启动窗口的移除和转场逻辑切换。StartingWindow 已显示或移除不等同于应用主窗口已真正显示到屏幕。
4. **排查应用**：黑闪或白屏时应对齐 StartingWindow、应用主窗口与下层图层的出现和隐藏时刻，先确认异常帧显示的是哪个窗口。

依据：Android 13 的 StartingSurfaceController、ActivityRecord.validateStartingWindowTheme 和 AppTransitionController.transitionGoodToGo。

## 第二章 ComponentActivity 与 ActivityResult

**Q16: [learning] ComponentActivity 自己几乎不实现能力，各项能力是怎么装配进来的？ViewModel 跨旋转存活靠哪个机制点？**

ComponentActivity 的答案是最小内核加能力接口化：把 Lifecycle、ViewModelStore、SavedState、返回键、Result、菜单各自拆成 Owner 接口，由本类在构造与生命周期回调里装配实现，消费者（Fragment、Compose、各 Jetpack 库）只依赖接口不依赖 Activity 类型——各库由此脱离单根继承树独立演进。

装配链与两个保存通道：

1. **构造**：init 块试图从上次 NonConfigurationInstances 取回 ViewModelStore 与 lifecycle registry，并注册三个生命周期观察者——ON_STOP 撤销输入、ON_DESTROY 按 isChangingConfigurations 决定是否清 ViewModelStore、ON_CREATE 懒恢复自移除。
2. **onCreate**：恢复状态、派发 context 给 contextaware 监听者、注入 ReportFragment 作为生命周期驱动源、按 @ContentView 膨胀布局。
3. **ViewTree 挂载**：setContentView 经 initializeViewTreeOwners 把各 Owner 挂上 decorView 的 tag——此后膨胀出的子视图都能经 ViewTree 静态方法检索到宿主能力，Compose 的 BackHandler 就是这样找到 dispatcher 的。
4. **ViewModel 存活机制点**：onRetainNonConfigurationInstance 把 ViewModelStore 交系统在配置重建时保留，新实例 ensureViewModelStore 取回——它只跨配置重建存活；onSaveInstanceState 走序列化、可能被进程死亡清掉。两套通道保留期不同，大对象走前者、小而可序列化的状态走后者，选错通道就是“旋转后数据丢了”或“进程恢复后大对象泄漏”两类事故。

时序细节：onSaveInstanceState 里先把 lifecycle 压到 CREATED 再调 super——保证观察者在保存期看到的状态不高于 CREATED，否则“已保存”会被误当“活跃”继续发 UI 事件。

依据：AndroidLibs/androidx（activity 1.x，HEAD f38a5e5）ComponentActivity.kt 与沉淀文档 §1。

**Q17: [learning] OnBackPressedDispatcher 怎么替代 onBackPressed 单点覆写？预测式返回手势带来哪些新约束？**

Dispatcher 把返回键裁决从“全应用一个覆写点”变成“回调栈加链式询问”：后注册的回调优先被问，hasEnabledCallbacks 自下而上逐层上报——预测式手势动画开始前系统先问“有没有人要拦”，据此决定播手势动画还是直接关闭 Activity。

两条执行路径：

1. **一按式**：onBackPressed 从栈顶找第一个 enabled 的回调，命中即 handleOnBackPressed 消费并结束；全栈未命中才走默认关闭。回调经 addCallback(lifecycleOwner, callback) 注册，ON_START 压栈、ON_STOP 摘除、ON_DESTROY 解除。临时禁用用 isEnabled 谓词优于 remove，保住栈位。
2. **预测式（API 33+）**：注册 OnBackInvokedCallback 桥接，BackEventCompat 承载手势进度三段回调。桥接要求主线程注册；手势一旦开始进入会话锁定，此时要先取消会话再出栈回调，顺序颠倒会崩溃。

两个高频坑：OnBackPressedCallback 绑 viewLifecycleOwner 时视图销毁即自动摘除，绑 Activity 则常驻——选错 owner 表现为“页面关了返回键还在被拦”；Fragment 与 Compose 的接入全部经 ViewTree 检索宿主能力而非直接引用 Activity，跨窗口 Dialog 有断连父级兜底上溯。

依据：AndroidLibs/androidx 的 OnBackPressedDispatcher.kt 与沉淀文档 §2。

**Q18: [learning] registerForActivityResult 的回调为什么进程重建后也不丢？注册顺序为什么不能放在条件分支里？**

ActivityResultRegistry 把“请求-响应”封装成类型化契约（ActivityResultContract\<I, O\>）并做存档-恢复闭环：pendingResults 在 onSaveInstanceState 存档、重建后 onCreate 之前恢复、按注册顺序对号入座——回调按“重建后同序重注册”对上号，结果不丢。

闭环的完整链路：

1. **注册**：生成随机 key（自 65536 起跳、撞码重摇，高位 16 位归注册表）并挂生命周期三钩子——ON_START 挂回调加补发信箱、ON_STOP 摘回调、ON_DESTROY 自动反注册。
2. **launch 与分发**：createIntent 产出 Intent 发起请求；结果回来时回调在场即分发并摘 launchedKeys 防重复消费，不在场（页面还没回 STARTED）落 pendingResults 信箱，ON_START 时补发。
3. **重建恢复**：存档 key 按 activity_rq#N 递增，与随机注册 key 是两套编号。恢复发生在 onCreate 之前，重注册对号依赖注册顺序稳定——条件注册（放在 if 里）会让重建后对不上号，这是“旋转后回调失联”的常见根因。
4. **时序边界**：register 必须在 STARTED 之前（onCreate/onStart），注册晚于结果分发会错过补发窗口。

契约设计的适用边界：createIntent 与 parseResult 把协议两端钉死在一个类型里，适合可枚举的交互（权限、拍照、选文件）；一次性过程式交互不必强行抽契约。降级路径也要留意——PickVisualMedia 的多选上限在系统照片选择器生效，降级到 OPEN_DOCUMENT 后限不了量，安全假设不能建立在降级路径上。

依据：AndroidLibs/androidx 的 ActivityResultRegistry.kt、ActivityResultContracts.kt 与沉淀文档 §3。

**Q19: [learning] enableEdgeToEdge、FullyDrawnReporter 这些边缘机制各自解决什么？**

activity 库的边缘机制是一组小型但完整的能力件，各有一处值得记住的设计选择：

1. **EdgeToEdge**：enableEdgeToEdge 按 API 版本阶梯选实现（Base/21/23/26/28/29/30），各版本只覆写自己变化的窗口 flag 维度——兼容代码按版本分层而不是 flag 堆叠。29+ 把强制对比度裁决交还系统。
2. **FullyDrawnReporter**：多模块首帧加载各自调用 drawn() 计数，全部归零且未上报过才真正调 reportFullyDrawn()；一次性闸门的状态机防止重复上报，二次查数保证“此刻全部就绪”语义——启动指标以此为终点比首帧更贴近可用。
3. **ImmLeaksCleaner**：API 23- 的输入法泄漏链（IMM→View→Activity）在 ON_DESTROY 反射置空 mCurRootView，OEM 上反射失败静默降级——典型的伤疤修复代码，不要按常规风格重构它。
4. **contextaware**：解决“对象先于 Context 诞生”（Fragment 构造期想要 ApplicationContext）：监听者先注册，context 就绪时先补发后登记，CopyOnWriteArraySet 保证广播期间增删安全。

其中 callbackFlow 冷流三段式加 awaitClose 清理（PipHintTracker 等使用）是 Flow 桥接回调 API 的标准形状，可在自研组件里复用同一形状。

依据：AndroidLibs/androidx 的 EdgeToEdge.kt、FullyDrawnReporter、ImmLeaksCleaner 与沉淀文档 §4。

## 第三章 LifecycleRegistry

**Q20: [learning] Lifecycle 事件从哪里来？ReportFragment 为什么按 API 29 分两条通道？**

生命周期事件的最终来源是 Activity 生命周期回调：ComponentActivity 注入 ReportFragment，由它监听宿主 Activity 的 onCreate/onStart/onResume 等并转成 Lifecycle.Event 派发给 registry。API 29 是分界——系统在这一版提供了直接监听 Activity 生命周期的官方通道，两套机制并存按版本选择。

双通道结构：

1. **ReportFragment 注入**：ComponentActivity.onCreate 调 ReportFragment.injectIfNeededIn，向宿主 Activity 挂一个无界面 Fragment——它的生命周期回调与宿主严格同步，是“借 Fragment 生命周期转发 Activity 生命周期”的实现方式。
2. **API 29+ 通道**：经 ActivityInitializationListener 回调（reportFullyDrawn 等系统接口同路），与事件派发互不干扰。
3. **API 29- 通道**：ReportFragment 自身的 onCreate/onStart/onResume 直接 dispatch(ON_CREATE/ON_START/ON_RESUME) 对应事件。
4. **两通道并存**：injectIfNeededIn 同时布置两条，运行时按系统版本各自生效；ProcessLifecycleOwner 也借同一注入机制感知应用前后台。

排查“某个 observe 没收到 onStart”时先确认事件源这一层：Fragment 注入是否发生（自定义 Activity 未继承 ComponentActivity 且未手动注入就没有事件源）、事件是否被后续状态对齐吞掉（见状态机收敛）。

依据：AndroidLibs/androidx lifecycle-runtime 的 ReportFragment.android.kt（API 29 双通道注释）与沉淀文档。

**Q21: [learning] 多个观察者状态不同时，LifecycleRegistry 怎么把它们收敛到一致？**

核心是 sync() 收敛总闸加双向扫描：全局 state 先于表写入，之后 while(!isSynced) 反复扫描——全局状态低于最老观察者走 backwardPass（从最新观察者往回逐级 downFrom 撤回），高于最新观察者走 forwardPass（按登记序逐级 upFrom 补上），分发途中被再入改了状态（newEventOccurred 标志）则整轮重扫。

保证一致性的三个关键设计：

1. **登记序不变量**：先加者状态 ≥ 后加者。calculateTargetState 取三者的最小值作为新观察者的目标态——全局 state、前一个兄弟观察者的 state、补课栈 parentStates 栈顶。新观察者永远不超前于它前面的观察者。
2. **重入处理**：moveToState 在分发途中（handlingEvent）或补课中（addingObserverCounter≠0）被再次调用时，只挂 newEventOccurred 标志返回，由栈顶的 sync 统一收敛——避免递归派发。
3. **终态特判**：state 到 DESTROYED 时整表直接替换为空 Map，不再逐个摘观察者——ON_DESTROY 事件已随 sync 派发完毕，整表丢弃最快。

由此可推的排查纪律：观察者回调里再次改生命周期状态（如在 onDestroy 里 setCurrentState）不会立即派发，而是等顶层收敛——行为“迟到”不是丢失。owner 已被 GC 还在改状态时 registry 直接抛错，这是防静默错乱的使用方泄漏信号。

依据：AndroidLibs/androidx lifecycle-runtime 的 LifecycleRegistry.jvm.kt（moveToState/sync/forwardPass/backwardPass）。

**Q22: [learning] 中途 observe 的观察者为什么能立即收到“补课”事件？**

addObserver 对新观察者执行补课循环：计算目标态（三取最小）后，只要观察者当前状态落后于目标态，就沿 upFrom 逐级派发事件直到对齐——这就是“观察者一注册就收到当前状态”的粘性语义来源，LiveData 的粘性也是建立在这套机制上。

补课循环的细节：

1. **逐级而非直达**：从 INITIALIZED 到 RESUMED 之间按状态阶梯逐级 upFrom（CREATE→START→RESUME），观察者收到的是完整事件序列，不是一步跳到终态。
2. **循环内重算目标态**：每派发一个事件后重算 calculateTargetState——派发回调里可能又改了全局状态或有新观察者插入，目标态随之更新。
3. **防御检查**：循环条件带 observerMap.contains——派发过程中回调自己把自己移除了，循环立即终止。
4. **登记序的代价**：因为“先加者状态 ≥ 后加者”的不变量，后注册的观察者补课时最多追到先注册者的状态，不会越过——这保证了同一次状态推进中所有观察者看到的事件序与注册序一致。

依据：AndroidLibs/androidx lifecycle-runtime 的 LifecycleRegistry.jvm.kt（addObserver 补课循环与 calculateTargetState 注释）。

**Q23: [learning] removeObserver 为什么不发销毁事件？**

removeObserver 只把观察者从表中移除，不派发 ON_DESTROY。源码注释给出两条理由：这些事件根本没发生过，与 addObserver 的补课相反，补课派发的是“发生过但提前”的事件；部分移除源于致命事件，若强行发销毁事件，清理逻辑会变复杂。注释中的实例是，观察者在 onStop 向服务器报告会话结束并关闭连接——若断网导致移除时也派发销毁事件，onStop 就得额外区分“正常结束”与“被移除”两种语义。

使用边界：

1. **资源清理不依赖 ON_DESTROY**：removeObserver 后不会再有任何回调，清理要在移除前自行完成，或绑定生命周期让 ON_DESTROY 路径接管。
2. **对照记忆**：addObserver 补课是“把没赶上过去补上”，removeObserver 是“没发生就不补发”——两个方向的不对称是有意设计，不是遗漏。
3. **主线程约束**：add/removeObserver 与 setCurrentState 都 enforceMainThreadIfNeeded——registry 的状态机与派发不做线程同步，跨线程调用直接抛错。

依据：AndroidLibs/androidx lifecycle-runtime 的 LifecycleRegistry.jvm.kt（removeObserver 的设计注释）与沉淀文档。
