# 第 1 章　Window层级

[本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-WMS布局.md)

## 第1节　窗口、视图与显示

**Q1: [learning] Activity、Window 与 View 各负责什么，三者怎样协同？**

Activity 管理页面生命周期与业务状态，Window 定义窗口级行为并承载根 View，View 树负责测量、布局、绘制和输入。Activity 通过 Window 配置界面，但不直接绘制 View。

1. **Activity**：持有该页面的主 PhoneWindow，并把 setContentView 等窗口操作委托给它。Dialog 等可另有窗口。
2. **Window**：管理 DecorView、窗口背景和 LayoutParams，并通过 Window.Callback 与 Activity 协作。
3. **View 树**：DecorView 是窗口根节点，内部内容容器承载业务布局。ViewGroup 组织子 View 的测量、布局与绘制。

**Q2: [learning] 窗口内容、位置或最终画面异常时怎样区分责任层？**

先核对应用提交的内容，再检查系统窗口几何和实际合成图层。

1. **应用** → ViewRootImpl 驱动测量、布局和绘制。内容本身错误时，查 View 树和应用渲染线程。
2. **窗口管理** → 窗口管理服务 WMS（WindowManagerService）通过 WindowState 维护窗口边界、可见性与层级。内容正确但位置异常时，查窗口布局与 Insets。
3. **合成** → SurfaceFlinger 根据缓冲区和图层状态合成。窗口位置正确但画面缺失时，查图层是否隐藏、裁剪或被遮挡。

**Q3: [learning] 显示、窗口令牌与窗口状态如何关联？**

三者分别描述单个显示的容器树、窗口归属分组和具体窗口。

1. **DisplayContent** → 管理该显示下的窗口层级、输入目标和 Insets。
2. **WindowToken** → 组织一组生命周期相关的窗口。ActivityRecord 继承 WindowToken，可作为应用主窗口的容器。
3. **WindowState** → 保存单个窗口的属性、几何、输入通道及可见状态，还可承载附属子窗口。

排查时沿目标显示和任务容器找到对应令牌，再检查具体窗口，不能把三个对象当成必然直接相邻的父子节点。

**Q4: [learning] View 和 SurfaceView 的层级由谁控制？**

窗口层级由 WMS 按窗口类型、容器顺序和层级策略排序。普通 View 的兄弟顺序由父 ViewGroup 绘制，SurfaceView 则有独立 Surface，可由合成层调整相对父窗口的位置。

1. **窗口之间**：LayoutParams.type、同类容器顺序及 subLayer/windowLayer 等层级参数共同影响顺序。AAOS 13 的 WindowSurfacePlacer.performSurfacePlacement 与 RootWindowContainer.performSurfacePlacement 负责遍历和计算。
2. **普通 View 之间**：ViewGroup 的 dispatchDraw 决定子 View 绘制顺序。需要改变时由父容器调整子 View 次序或绘制前景，子 View 的 Z 值也会影响顺序，但不能据此越过宿主窗口层级。
3. **SurfaceView 与宿主窗口之间**：setZOrderOnTop 改变独立 Surface 相对于宿主窗口 Surface 的合成层级，不会改变普通 View 的兄弟顺序。

把两个普通 View 与一个独立 Surface 分别调序。只在 View 树内有效的变化应查子节点绘制顺序，跨 Surface 的遮挡再查实际图层树。

**Q5: [learning] 系统栏与按键异常应查窗口策略还是窗口布局？**

按异常发生的位置选择入口。Android 13 的窗口策略、布局与系统界面绘制分属不同代码路径。

1. **按键准入和系统快捷键** → 查 WindowManagerPolicy 的实现，例如 PhoneWindowManager。手势返回还涉及 SystemUI 与窗口管理 Shell。
2. **系统栏占用区域** → 查 DisplayPolicy、Insets 状态及窗口布局。
3. **系统栏内容与动画** → 查 SystemUI 与对应的窗口动画目标。

## 第2节　窗口创建与内容安装

**Q6: [learning] Activity 窗口从创建到首帧显示经历哪些阶段？**

首次显示要经过客户端准备、系统注册和首帧呈现。Android 13 的常规 Activity 启动路径如下。

1. **窗口对象** → Activity.attach 建立 PhoneWindow 和窗口管理接口。
2. **界面内容** → onCreate 通常调用 setContentView，准备 DecorView 并填充内容容器。
3. **系统注册** → handleResumeActivity 判断可见性，通过 WindowManager.addView 和 ViewRootImpl.setView 向 WMS 添加窗口。
4. **首帧呈现** → 遍历完成测量、布局和绘制，提交缓冲区后由 SurfaceFlinger 合成呈现。

因此 onResume 返回、窗口添加成功和首帧可见是三个不同的观察点。

**Q7: [learning] Activity.attach() 为窗口准备了什么？**

attach 在 onCreate 之前准备窗口骨架：创建 PhoneWindow、把 Window.Callback 绑定到 Activity、给 PhoneWindow 设置 WindowManager。Window 先于 onCreate 存在，这正是 onCreate 里能直接调用 setContentView 的原因。

1. **创建 PhoneWindow**：performLaunchActivity 先调 attach 再进 onCreate，attach 内 `mWindow = new PhoneWindow(this, window, activityConfigCallback)`，普通新窗口此时尚未创建 DecorView。
2. **绑定回调**：setCallback(this) 把 Activity 设为 Window.Callback，输入事件与内容变化回调经此中转。setOnWindowDismissedCallback 处理窗口关闭。
3. **设置 WindowManager**：setWindowManager 传入系统 WindowManager、Activity token 与组件名，后续窗口操作沿 Activity → PhoneWindow → WindowManagerImpl 链下行。
4. **边界**：attach 只准备窗口语义与通道，不填充内容、不挂接 WMS。内容准备与系统挂接分别在 setContentView 与恢复阶段完成。

依据：Android 13 的 Activity.attach 与 performLaunchActivity。

**Q8: [learning] DecorView 与 PhoneWindow 是同时创建的吗？**

新建普通窗口时，PhoneWindow 先在 Activity.attach 阶段建立。首次 setContentView 或 getDecorView 需要根视图时，才通过 installDecor 准备布局。

1. **mDecor 为空** → generateDecor 创建窗口根视图 DecorView。
2. **mContentParent 为空** → generateLayout 按主题和窗口功能选择布局，返回承载业务内容的父容器。

若恢复时复用旧窗口，已有 DecorView 可能被保留，不能把每次 attach 都当成全新创建。依据为 Android 13 的 PhoneWindow 构造函数与 installDecor。

**Q9: [learning] setContentView() 做了什么，为什么它不等于窗口显示？**

setContentView 做的是内容填充而非显示：内容容器未准备好时先 installDecor，再把业务布局 inflate 进 mContentParent。它不负责调用 WindowManager.addView，窗口挂接 WMS 发生在恢复阶段，因此 setContentView 完成不代表窗口出现在屏幕上。

1. **准备容器**：mContentParent 为 null 时调 installDecor 创建 DecorView 与内容容器。已存在且未启用 FEATURE_CONTENT_TRANSITIONS 时先 removeAllViews 清空旧内容。
2. **填充内容**：默认路径 mLayoutInflater.inflate(layoutResID, mContentParent) 把业务布局挂进内容区域。启用内容转场时改走 Scene/transitionTo。
3. **收尾通知**：mContentParent.requestApplyInsets 请求 Insets 分发，Callback.onContentChanged 通知 Activity 内容已变，并置 mContentParentExplicitlySet。
4. **不挂接系统**：整个过程停留在客户端本地对象准备，没有 WindowManager.addView 注册。

依据：Android 13 的 PhoneWindow.setContentView 与 installDecor。

## 第3节　会话与窗口添加

**Q10: [learning] 窗口何时挂接 WMS，handleResumeActivity 的可见性判断是什么？**

真正挂接 WMS 的入口在 handleResumeActivity：恢复完成且判断窗口需要对用户可见时，才取 DecorView 并 wm.addView。onCreate 结束或 onResume 回调都不等于窗口已加入 WMS，更不等于首帧已显示。

1. **先恢复**：performResumeActivity 失败则直接返回，不进入窗口挂接。
2. **可见性判断**：willBeVisible 初值为 !a.mStartedActivity。若已启动其他 Activity 则向系统查询 willActivityBeVisible(token) 确认本窗口是否仍会可见。
3. **挂接条件**：r.window == null、!a.mFinished 且 willBeVisible 三者同时成立才准备挂接。取 DecorView 并先设 INVISIBLE，LayoutParams.type 置 TYPE_BASE_APPLICATION。
4. **添加窗口**：a.mVisibleFromClient 为真且 !a.mWindowAdded 时置 mWindowAdded 并 wm.addView(decor, l)。已添加过则只走 onWindowAttributesChanged 更新参数。
5. **边界**：addView 只是进入显示链的入口，首帧 measure/layout/draw 在后续 traversal 完成，生命周期恢复与首帧上屏不能画等号。

依据：Android 13 的 ActivityThread.handleResumeActivity（文章按 android-14.0.0_r9 描述，可见性判断与本地 AAOS 13 一致）。

**Q11: [learning] WindowManager.addView 怎样建立本地窗口记录？**

应用通过 WindowManagerImpl 进入 WindowManagerGlobal，后者为根视图建立本地记录，再交给 ViewRootImpl 注册窗口。以 Android 13 的常规路径为例。

1. **补充上下文** → WindowManagerImpl.applyTokens 按需补充令牌，并将显示、父窗口和用户信息传给全局管理对象。
2. **建立对应关系** → 创建 ViewRootImpl，将根 View、ViewRootImpl 和窗口参数分别登记到 mViews、mRoots 与 mParams。
3. **注册与回滚** → 调用 root.setView 发起系统注册。若注册抛出运行时异常，清理对应的本地记录，避免留下无效窗口。

**Q12: [learning] IWindowSession 怎样建立，openSession 做了什么？**

ViewRootImpl 构造时经 WindowManagerGlobal.getWindowSession 取得进程级单例 sWindowSession，该方法跨进程调 WMS.openSession 创建 Session 并返回。此后同一进程常规窗口的 addToDisplay、relayout 等都复用这一个 Session。

1. **构造触发**：ViewRootImpl 构造函数调 WindowManagerGlobal.getWindowSession()。
2. **进程单例**：getWindowSession 在 synchronized 块内检查 sWindowSession，为空才创建，故一个应用进程只有一个 Session。
3. **跨进程创建**：getWindowManagerService 后 windowManager.openSession(callback)，WMS 侧 `return new Session(this, callback)`，Session 是 WMS 为调用进程建立的匿名 Binder 会话。
4. **回调用途**：IWindowSessionCallback.onAnimatorScaleChanged 把系统动画缩放同步给 ValueAnimator.setDurationScale。
5. **后续复用**：setView 的 addToDisplayAsUser 与后续 relayoutWindow 都经 mWindowSession 发起，Session 携带调用方 uid 等身份供 WMS 校验。

依据：Android 13 的 ViewRootImpl 构造、WindowManagerGlobal.getWindowSession 与 WindowManagerService.openSession/Session。

**Q13: [learning] ViewRootImpl 为何先请求布局再注册窗口？**

Android 13 的 ViewRootImpl.setView 先安排异步遍历，再同步注册窗口。requestLayout 只发起调度，不会立即测量和绘制根视图。

1. **准备** → 保存根视图、窗口参数、可选父窗口视图和目标用户信息。
2. **调度** → requestLayout 标记布局请求，scheduleTraversals 把遍历安排到 Choreographer，确保首次布局请求先于后续相关事件进入调度。
3. **注册** → 通过 IWindowSession.addToDisplayAsUser 注册，取得初始 Insets 和可选输入通道。
4. **初始几何** → 根据返回状态计算窗口边界。应用线程结束当前调用后，才有机会执行已安排的遍历。

**Q14: [learning] addWindow 成功路径怎样创建 WindowState 并挂上容器树？**

校验通过后 WMS 为窗口 new WindowState，把 client.asBinder → WindowState 存入 mWindowMap，再经 token.addWindow 挂上窗口容器树，并由 DisplayPolicy 参与策略调整。mWindowMap 供后续按客户端 Binder 找回 WindowState，容器树决定层级与可见性传播。

1. **权限与重复**：mPolicy.checkAddPermission 判权限。mWindowMap 已含 client.asBinder 时返回 ADD_DUPLICATE_ADD。
2. **解析 token**：无父窗口时取 attrs.token。应用窗口（rootType 在应用区间）经 token.asActivityRecord 得到 ActivityRecord，系统窗口 token 为 WindowToken。
3. **创建 WindowState**：new WindowState(this, session, client, token, parentWindow, ...) 保存窗口属性与归属。
4. **策略调整与校验**：displayPolicy.adjustWindowParamsLw 调整参数，sanitizeFlagSlippery/sanitizeSpyWindow 清洗标志，validateAddingWindowLw 再验准入，失败返回对应 ADD_* 码。
5. **登记与挂载**：win.attach 后 mWindowMap.put(client.asBinder, win)，win.mToken.addWindow(win) 挂容器树，displayPolicy.addWindowLw 与 setDropInputModePolicy 完成策略侧登记。

依据：Android 13 的 WindowManagerService.addWindow 与 Session.addToDisplayAsUser。

## 第4节　添加失败与重新布局

**Q15: [learning] addView 抛出 BadTokenException 时怎样检查窗口归属？**

先确认窗口类型和 token 来源。异常可能表示令牌缺失、失效或类型不匹配，也可能对应其他窗口准入错误。

1. **应用窗口** → 令牌需关联有效的 ActivityRecord。普通应用不能自行创建应用窗口令牌。
2. **Activity 弹窗** → 核对宿主上下文和生命周期。异步回调晚于页面销毁时，原令牌可能已无效。
3. **子窗口** → 令牌需找到有效父窗口，不能把另一个子窗口当作父窗口。

结合 Android 13 的 ViewRootImpl.setView 异常消息和 WMS.addWindow 返回码，区分归属错误与权限拒绝。

**Q16: [learning] 怎样从 addWindow 返回码定位添加窗口失败的原因？**

Android 13 的 WMS.addWindow 按准入条件返回不同错误。客户端可能将多种失败转换成相同异常，应结合消息判断。

1. **ADD_PERMISSION_DENIED** → 检查窗口类型所需权限和显示策略。
2. **ADD_INVALID_DISPLAY** → 确认显示存在且调用方有权访问。
3. **ADD_DUPLICATE_ADD** → 同一 IWindow 已登记，检查是否重复添加。
4. **ADD_BAD_SUBWINDOW_TOKEN** → 检查父窗口是否存在及其自身类型。
5. **ADD_BAD_APP_TOKEN 或 ADD_NOT_APP_TOKEN** → 检查应用令牌有效性和类型。
6. **ADD_INVALID_USER** → 检查目标用户与调用方的跨用户权限。

**Q17: [learning] computeFrames 预计算了什么，为什么 setView 里先算 frame？**

computeFrames 以窗口边界 windowBounds 为基础，剔除 Insets、刘海等影响算出 displayFrame、parentFrame 与最终 frame，为后续预 measure 提供参考尺寸。setView 内紧接 setFrame 写入初始几何，使首帧遍历在 relayout 之前就有可用窗口尺寸。

1. **Insets 收敛**：state.calculateInsets 按 fitInsetsTypes 与 sides 取各边 Insets，outDisplayFrame = windowBounds 加减对应边 Insets，得到可显示最大区域。
2. **父容器边界**：未附加到其他窗口时 outParentFrame 取 displayFrame（可选按 IME 再收缩）。附加窗口时按 attachedWindowFrame 或 displayFrame 调整。
3. **刘海与无限制**：按 layoutInDisplayCutoutMode 处理 cutout 安全区。FLAG_LAYOUT_NO_LIMITS 且非多窗口时把 displayFrame 扩到极值。
4. **宽高与位置**：请求宽高为 UNSPECIFIED_LENGTH 时回退 attrs.width/height 或父容器宽高。MATCH_PARENT 取父容器尺寸。多窗口下裁剪到父 frame。Gravity.apply 与 applyDisplay 定出 frame。
5. **预计算目的**：首帧尚未 measure，先给出参考 frame 让预 measure 有依据。应用侧本地布局路径也复用同一套 computeFrames 预算 frame，保证与 WMS 口径一致。

依据：Android 13 的 WindowLayout.computeFrames 与 ViewRootImpl.setView/setFrame。

**Q18: [learning] relayoutWindow 返回后，应用为什么未必立即重绘？**

Android 13 的 ViewRootImpl 可在正在执行的 performTraversals 中发起 relayout。系统返回的是窗口布局和 Surface 状态，实际绘制取决于遍历后续条件。

1. **更新状态** → 根据窗口边界、配置、Insets 和 Surface 变化更新本地信息，必要时重新测量。
2. **继续当前遍历** → 若窗口可绘制且没有取消条件，可在同一轮继续布局和绘制。
3. **推迟绘制** → 若本次绘制被取消或 Surface 尚不可用，需要等条件满足后再遍历。即使已提交缓冲区，也要等合成与呈现。

例如 Android 13 的 ViewRootImpl.updateBlastSurfaceIfNeeded 发现 SurfaceControl 无效时直接返回。若仍指向原有控制对象，则更新缓冲队列的尺寸和格式。控制对象已更换时，才销毁旧队列并通过新队列创建 Surface。因此窗口尺寸变化本身不能证明队列已经重建。后续提交见[合成与显示](../../06-图形与多媒体/02-SurfaceFlinger/01-合成与HWC.md)。

## 第5节　主题属性与窗口模式

**Q19: [learning] 窗口主题属性如何影响底层内容的可见性？**

windowIsTranslucent、windowIsFloating 和 windowShowWallpaper 分别声明半透明窗口、浮动布局与显示壁纸。Android 13 的 ActivityRecord 结合三者初始化遮挡状态，但该状态不是实际窗口像素的检测结果。windowIsFloating 还会影响 PhoneWindow 的初始宽高布局。

1. **半透明与浮动**：ActivityInfo.isTranslucentOrFloating 只要任一属性为 true 就返回 true。前者还影响 DecorView 的部分背景绘制，后者通常令 PhoneWindow 初始使用 WRAP_CONTENT 尺寸，但不等于任务处于自由窗口模式。
2. **壁纸与遮挡**：初始状态按 `!(半透明 || 浮动) || 显示壁纸` 计算。不能忽略 windowShowWallpaper，将半透明直接等同于不遮挡。运行时 occludesParent 还会检查 finishing 与壁纸状态。
3. **应用场景**：三个值均为 false 时，普通 Activity 的初始 mOccludesParent 为 true。即使窗口背景画出透明区域，WMS 也不会据此逐像素修正遮挡声明。实际可见性还受任务、锁屏和转场影响。

依据：Android 13 的 ActivityInfo.isTranslucentOrFloating、ActivityRecord 构造函数与 occludesParent、PhoneWindow.generateLayout。

**Q20: [learning] 应用与系统服务怎样分别读取 windowIsTranslucent？**

Android 13 中两端各自解析主题。应用保存窗口绘制所需的属性，系统记录 Activity 的遮挡状态，二者没有共享同一个布尔字段。

1. **应用端** → PhoneWindow.installDecor 调用 generateLayout。Window.getWindowStyle 提供主题属性，windowIsTranslucent 未指定时按 false 读入 mIsTranslucent。
2. **服务端** → ActivityRecord 通过 AttributeCache 获取目标包的窗口主题，结合浮动和壁纸属性计算 mOccludesParent。获取不到属性时保守地将初始遮挡状态设为 true。
3. **运行时转换** → ActivityClientController 可通过 setOccludesParent 改变服务端遮挡状态，同时协调应用画布透明度，无需重新读取主题。

排查运行时透明度变化时，不能只查 PhoneWindow 初始化时缓存的主题值。

**Q21: [learning] 声明 windowIsTranslucent 后为什么仍看不到下层画面？**

主题半透明只影响下层保留条件和部分绘制策略，不会自动把窗口内容变透明。按 Android 13 的 ActivityRecord、DecorView 和 Window 分三步检查。

1. **下层是否可见** → 结合浮动、壁纸、运行时遮挡和任务可见性判断下层是否仍参与合成。
2. **格式能否表达透明度** → DecorView.drawableChanged 可根据背景透明度更新默认窗口格式，应用显式指定格式时还要核对覆盖值。
3. **实际像素** → 即使格式允许透明，窗口背景或铺满屏幕的子 View 仍可能绘制不透明内容。

**Q22: [learning] 如何确定任务窗口模式，为什么非浮动窗口不等于全屏任务？**

windowIsFloating 是主题中的窗口布局属性，WINDOWING_MODE_FULLSCREEN 是任务或容器的窗口模式，两者不等价。判断某次跨任务遮挡时，应读取容器当前窗口模式，而不是仅看主题。

1. **启动解析**：TaskDisplayArea.resolveWindowingMode 先查看 ActivityOptions 的启动模式请求，再依次查看候选任务、ActivityRecord 和显示区域的模式。
2. **校验与继承**：模式经设备及任务规则校验，仍未定义时回退为全屏。容器的 getWindowingMode 读取合并后的当前配置，后续任务调整也可能改变它。
3. **使用边界**：浮动窗口初始化通常使用包裹内容的尺寸，全屏任务则描述任务容器所处的模式。实际设备需同时核对任务模式、边界及主题，不能把非浮动理解为画面必然占满物理屏幕。

依据：Android 13 的 TaskDisplayArea.resolveWindowingMode、ConfigurationContainer.getWindowingMode、PhoneWindow.generateLayout。

**Q23: [learning] 全屏设置任务如何使下方 Launcher 进入不可见流程？**

在设置任务位于 Launcher 上方、全屏且包含符合条件的不透明 Activity 的场景中，WMS 可以先将 Launcher 的目标可见状态设为不可见，不必等设置动画覆盖屏幕。

1. **Activity 声明**：非浮动、非壁纸的普通设置页若声明 windowIsTranslucent=false，初始遮挡状态可为 true。finishing 和运行时状态仍可能改变判断。
2. **容器判断**：TaskFragment.isTranslucent 查找可见或正在启动、未 finishing 且 occludesParent 为 true 的 Activity。找到后，上方任务容器可被视为不透明。
3. **跨任务判断**：Launcher 所在容器的 getVisibility 从上向下检查同级容器。上方有运行 Activity 的全屏容器不透明时，可返回 INVISIBLE。
4. **Activity 请求**：EnsureActivitiesVisibleHelper 再结合用户和锁屏等条件。reallyVisible 为 false 时调用 makeInvisible，后者更新目标可见状态并按生命周期状态安排停止。

这条判断使用任务模式和容器状态，不检测窗口 buffer 的透明像素，也不直接证明 Launcher 的 Surface 已隐藏。依据：Android 13 的 ActivityRecord、TaskFragment.getVisibility 和 EnsureActivitiesVisibleHelper。

**Q24: [learning] windowDisablePreview 能否阻止启动窗口出现？**

不能仅凭设置 windowDisablePreview 后画面不变，就认定 StartingWindow 没有出现。Android 13 的主题校验对系统来源启动有特殊处理，必须直接观察该次启动的窗口。

1. **来源条件**：ActivityRecord.launchedFromSystemSurface 覆盖 SYSTEM、HOME 和 SYSTEMUI 启动来源。对这些来源，校验中的 windowDisableStarting 条件不会因该属性单独拒绝主题。
2. **其他条件**：主题半透明、浮动或壁纸相关条件仍可能使该校验返回失败。属性被忽略不表示 StartingWindow 一定出现。
3. **验证方式**：在原启动路径记录启动来源、冷暖启动状态和窗口或图层 trace，将 TYPE_APPLICATION_STARTING 的出现及移除时刻与异常帧对齐。换成 shell 启动对照时，应记录启动路径也发生了变化。

依据：Android 13 的 ActivityRecord.launchedFromSystemSurface 和 validateStartingWindowTheme。

## 第6节　转场与系统栏

**Q25: [learning] 如何区分传统窗口转场与 Shell 转场？**

Android 13 两套实现的主要区别是转场由谁组织并执行动画。先确认服务端是否已注册转场播放器。

1. **legacy AppTransition** → system_server 中的 AppTransitionController 协调参与者、检查绘制就绪条件并选择动画。
2. **Shell Transitions** → 服务端 Transition 收集并同步参与者，通过 ITransitionPlayer.onTransitionReady 交付转场信息与事务。窗口管理 Shell 选择处理器执行动画，完成后回调服务端收尾。
3. **现场判断** → TransitionController.isShellTransitionsEnabled 检查播放器是否存在。仅看系统版本、配置属性或某个动画资源，不能确认实际路径。

**Q26: [learning] 窗口转场动画如何改变画面，同时不要求应用逐帧重绘？**

窗口转场是 Activity 或任务切换时协调参与窗口可见性和画面变化的机制。Android 13 的部分窗口动画使用 leash 代理 Surface，通过图层变换移动或淡化已有窗口内容。

1. **确定参与者**：转场准备期间，系统记录打开、关闭或变化的容器，并根据转场类型、主题或远程动画选择执行方式。
2. **建立动画层级**：SurfaceAnimator 创建 leash，将目标 Surface 挂到代理层下。目标可能是窗口或任务等容器，取决于转场目标选择。
3. **应用变换**：动画执行器逐帧通过 Surface 事务更新矩阵、透明度和裁剪。SurfaceFlinger 按当前状态合成，子层继承代理层变换。
4. **结束收尾**：动画完成或取消时恢复层级并处理相关可见性。内容仍可能因应用自己的状态变化而重绘，窗口动画本身不要求每帧重新布局和重画。

View 动画作用于内容节点。窗口转场可作用于整个窗口或任务。legacy 与 Shell Transitions 的组织和执行位置不同，先确认设备采用哪条路径。依据：Android 13 的 AppTransitionController、SurfaceAnimator 和 WindowAnimationSpec。

**Q27: [learning] 转场中 Launcher 被请求不可见后，为什么仍可能显示？**

目标可见性、Activity 已提交的可见状态与窗口 Surface 的显示是不同状态。legacy 转场中，Launcher 可以先被请求不可见，但退出动画仍让窗口暂时显示。

1. **请求变化**：makeInvisible 经 setVisibility(false) 更新 mVisibleRequested，并可能将 Launcher 加入 closingApps，延迟提交可见性。
2. **转场开始**：转场就绪时，handleClosingApps 调用 commitVisibility(false)。mVisible 可以在动画开始阶段变为 false，不必等动画结束。
3. **窗口保持显示**：WindowState.isOnScreen 还检查自身或父容器的转场动画。在 Surface 存在且策略允许显示时，正在退出的窗口仍可能被视为在屏上。
4. **结束与停止**：退出动画完成后，满足条件的窗口路径执行 hide 和清理。onStop 还经过待停止队列，不能假定与 hide 同帧。

例如设置窗口从底部滑入时，Launcher 若仍显示，就可能出现在设置窗口尚未覆盖的顶部。没有退出动画或条件不同，隐藏也可能更早。依据：Android 13 的 ActivityRecord.setVisibility、AppTransitionController.handleClosingApps、WindowState.isOnScreen。

**Q28: [learning] 打开设置时 Launcher 的退出动画从哪里选择？**

Launcher 是关闭方时，legacy 转场为其窗口或任务动画目标选择退出动画。动画资源不一定来自 Launcher 的主题，先要确定转场类型、选中的窗口动画参数以及是否存在远程或自定义动画覆盖。

1. **参数归属**：AppTransitionController 选择用于解析动画的窗口参数，并将同一组参数用于进入和退出目标。若选中设置窗口参数，Launcher 的退出资源也可能从设置主题的 windowAnimationStyle 解析。
2. **转场类型**：Activity 打开转场的关闭方使用 activityOpenExitAnimation。任务打开转场对应 taskOpenExitAnimation，不能未经确认只修改 Activity 级资源。
3. **覆盖与验证**：远程动画或 ActivityOptions 自定义动画可能改变路径。任务级自定义动画受系统策略与权限限制。资源存在或主题已声明，不代表实际转场选中了它。

例如 alpha 从 1 到 1 的退出资源没有透明度变化。只有它被选中并作用于退出目标时，才可能在指定时长内维持相关动画状态，窗口隐藏时机仍需检查。依据：Android 13 的 AppTransitionController.findAnimLayoutParamsToken、AppTransition.mapOpenCloseTransitTypes 与 loadAnimation。

**Q29: [learning] 状态栏背景透明时，为何不能直接推断看到的是桌面？**

设置窗口的状态栏背景色块、窗口自身的 buffer、SystemUI 状态栏窗口和桌面图层分别提供不同内容。最终能否看到桌面，取决于桌面图层在对应区域是否仍可见。

1. **颜色计算**：DecorView.calculateBarColor 按半透明标志、自绘系统栏标志、对比度保护和请求颜色依次选择最终颜色。应用请求透明色不保证最终一定选中透明色。
2. **色块显隐**：最终颜色 alpha 为零时，ColorViewAttributes.isVisible 的颜色条件不成立。色块不显示不代表整个窗口该处一定透明，背景或其他 View 仍可能绘制内容。
3. **图层合成**：桌面图层仍可见且设置窗口该处透明时，屏幕可能显示桌面背景与 SystemUI 图标。桌面已隐藏时，不能从该图层取得桌面像素，需检查其他可见内容及输出路径。

依据：Android 13 的 DecorView.calculateBarColor、updateColorViewInt 和 ColorViewAttributes.isVisible。

**Q30: [learning] 设置窗口转场时，状态栏背景图为什么也会移动？**

决定因素是背景图实际挂在哪个图层下。Android 13 的窗口动画可以作用于窗口或任务的父图层，子层继承它的变换。

1. **背景画在设置窗口内** → 图像是该窗口内容的一部分，随设置窗口一起移动。
2. **背景由独立系统栏窗口绘制** → 设置窗口的变换不会单独带动它，但两者仍可能受共同父层或独立动画影响。

核对图层树中的父子关系与动画目标，不能仅按图像在屏幕顶部的位置认定它属于系统栏。
