# 窗口对象与层级

> 窗口主题、遮挡转场与窗口对象添加、层级管理。原《窗口系统》拆分册之一。

## 第一章 窗口主题、遮挡与转场

**Q1: [learning] windowIsTranslucent、windowIsFloating 和 windowShowWallpaper 如何影响 Activity 遮挡？**

windowIsTranslucent、windowIsFloating 和 windowShowWallpaper 分别声明半透明窗口、浮动布局与显示壁纸。Android 13 的 ActivityRecord 结合三者初始化遮挡状态，但该状态不是实际窗口像素的检测结果；windowIsFloating 还会影响 PhoneWindow 的初始宽高布局。

1. **半透明与浮动**：ActivityInfo.isTranslucentOrFloating 只要任一属性为 true 就返回 true。前者还影响 DecorView 的部分背景绘制，后者通常令 PhoneWindow 初始使用 WRAP_CONTENT 尺寸，但不等于任务处于自由窗口模式。
2. **壁纸与遮挡**：初始状态按 `!(半透明 || 浮动) || 显示壁纸` 计算。不能忽略 windowShowWallpaper，将半透明直接等同于不遮挡。运行时 occludesParent 还会检查 finishing 与壁纸状态。
3. **应用场景**：三个值均为 false 时，普通 Activity 的初始 mOccludesParent 为 true。即使窗口背景画出透明区域，WMS 也不会据此逐像素修正遮挡声明。实际可见性还受任务、锁屏和转场影响。

依据：Android 13 的 ActivityInfo.isTranslucentOrFloating、ActivityRecord 构造函数与 occludesParent、PhoneWindow.generateLayout。

**Q2: [learning] 以 windowIsTranslucent 为例，应用端与系统服务读取该属性的完整代码链路是什么？**

同一个属性在两个进程由两套独立机制读取：应用进程在首次安装 DecorView 时经 Window.getWindowStyle 的 TypedArray 一次读入 PhoneWindow.mIsTranslucent 并缓存。system_server 在构造 ActivityRecord 时经 AttributeCache 用目标包的 Context 解析主题，读出结果决定 mOccludesParent。两侧各读一次、互不同步，运行时转换走第三条链路而不是重读主题。

1. **属性声明**：attrs.xml 以 `<attr name="windowIsTranslucent" format="boolean" />` 声明布尔属性并归入 Window styleable。所有读取点都用 getBoolean 的第二参数显式给 false 缺省值，主题未声明该属性时按不半透明处理。
2. **应用端读取**：链路为 setContentView 触发 getDecorView → PhoneWindow.installDecor() → generateLayout() → `TypedArray a = getWindowStyle()`。getWindowStyle 在 Window 基类实现：首次调用时以应用 Context 执行 `obtainStyledAttributes(com.android.internal.R.styleable.Window)`，并把 TypedArray 缓存到 mWindowStyle 供复用。generateLayout 中执行 `mIsTranslucent = a.getBoolean(R.styleable.Window_windowIsTranslucent, false)`，这是 mIsTranslucent 在 PhoneWindow 中的唯一赋值点，此后应用侧读的都是这份内存缓存，不再回到资源层。
3. **应用端消费**：DecorView 统一经 `mWindow.isTranslucent()` 读取缓存字段，消费点按用途分三类：

    1. 选择 resizing background：设置窗口背景与按需加载背景时，按 isTranslucent 或 isShowingWallpaper 决定能否选用透明背景。
    2. updateBackgroundBlurRadius：只有半透明窗口才应用背景模糊半径，否则把半径置 0。
    3. drawResizingShadowIfNeeded：分屏分隔条模式下对半透明窗口跳过拖拽阴影绘制。

4. **服务端读取**：链路为 ActivityRecord 构造函数 → `realTheme = info.getThemeResource()`（读 ActivityInfo.theme，缺省为 0 时按 targetSdk 回退 Theme 或 Theme_Holo）→ `AttributeCache.instance().get(packageName, realTheme, Window styleable, mUserId)`。AttributeCache 位于 core 的 com.android.internal.policy 包，按包名、主题、styleable 三级缓存解析结果。未命中时用 createPackageContextAsUser 创建目标包 Context，再 `obtainStyledAttributes(resId, styleable)` 解析一次并写缓存，因此同一主题只解析一次。构造函数随后执行 `mOccludesParent = !ActivityInfo.isTranslucentOrFloating(ent.array) || ent.array.getBoolean(Window_windowShowWallpaper, false)`，其中 isTranslucentOrFloating 返回 windowIsFloating 与 windowIsTranslucent 的或值。解析结果为 null 时按不遮挡处理，mOccludesParent 直接置 true。
5. **运行时转换走第三条链**：Activity.setTranslucent 与 convertFromTranslucent 不重读主题，而是经 ActivityClient 的 Binder 调用进入 ActivityClientController.convertFromTranslucent，服务端执行 `r.setOccludesParent(true)` 并处理进行中的 Transition，应用侧随后用 changeCanvasOpacity 把画布改回不透明。转半透明对称：convertToTranslucent 在服务端执行 setOccludesParent(false) 并等下层画完，应用侧经 onTranslucentConversionComplete 回调后把画布改为透明。这条链不回写 PhoneWindow.mIsTranslucent，它仍是启动时缓存的主题值，DecorView 的背景、模糊、阴影判断继续按主题原值执行。
6. **两侧状态的关系**：应用端缓存回答“窗口绘制侧如何处理背景、模糊与阴影”，服务端缓存回答“该 Activity 是否遮挡下层、下层是否保持可见”。两侧的读取时机、数据来源与消费者都不同：改主题影响下次启动时的读取，运行时变化必须走 setTranslucent 转换链，单独修改任何一侧的内存状态都不会同步另一侧。

依据：Android 13 的 attrs.xml 的 windowIsTranslucent 声明、Window.getWindowStyle、PhoneWindow.installDecor/generateLayout、DecorView 的背景与模糊及分隔条阴影路径、ActivityRecord 构造函数、AttributeCache.get、ActivityInfo.getThemeResource 与 isTranslucentOrFloating、Activity.setTranslucent/convertFromTranslucentInternal、ActivityClientController.convertFromTranslucent/convertToTranslucent。

**Q3: [learning] legacy AppTransition 是什么，与 Shell Transitions 如何区分？**

legacy AppTransition 是由 system_server 中的 AppTransition/AppTransitionController 管理的旧式转场路径；Shell Transitions 则把参与者同步留在服务端，并把动画执行交给 SystemUI 进程中的 WMShell。Android 11 及之前只有 legacy 路径；Android 13 设备需按实际开关和播放器注册状态判断。

“legacy（遗留）”是源码自己的说法，指转场的实现代际，不是某一种转场类型：

1. 旧体系的类型常量带 OLD 前缀：WindowManager.TRANSIT_OLD_ACTIVITY_OPEN、TRANSIT_OLD_TASK_OPEN 等专供 AppTransition 使用。新体系改用 TRANSIT_OPEN、TRANSIT_CLOSE、TRANSIT_TO_FRONT 等。
2. WindowContainer 与 ActivityRecord 的注释用 legacy 与 shell transition 并列区分两条路径，例如转场截图逻辑处的 For legacy app transition 注释。

legacy 路径的基本链路是登记参与者、等待绘制等就绪条件、选择并播放 Surface 动画，最后提交可见性并清理退出窗口。


详细的窗口转场画面机制见本册 Q12。

Shell Transitions 路径的差异在执行位置与同步方式：

1. **收集与同步**：服务端 com.android.server.wm.Transition 作为 BLASTSyncEngine 同步组的宿主，登记参与者并等待一帧同步完成。
2. **移交**：TransitionController 通过 ITransitionPlayer 的 onTransitionReady 把转场信息与两个 SurfaceControl.Transaction 发给 WMShell。
3. **执行**：WMShell 的 Transitions 类按类型选择 handler 或 RemoteTransition（应用自绘动画）播放，完成后回调 finishTransition，服务端此时才提交可见性。

排查时用一条判据区分路径：TransitionController.isShellTransitionsEnabled() 只判断 mTransitionPlayer 是否非空，也就是 WMShell 是否注册了播放器。WMShell 只在 Transitions.ENABLE_SHELL_TRANSITIONS 为 true 时注册，该值读系统属性 `persist.wm.debug.shell_transit`，本地 Android 13 源码默认 false。因此本机树默认全走 legacy，把属性置 true 才切到 Shell 路径。设备上以实际属性值与 player 注册状态为准。

依据：Android 13 的 AppTransition、AppTransitionController.goodToGo、TransitionController.isShellTransitionsEnabled、WindowManager 的 TRANSIT_OLD_* 与 TRANSIT_* 常量、WMShell Transitions.ENABLE_SHELL_TRANSITIONS。

**Q4: [learning] 如何确定任务窗口模式，为什么非浮动窗口不等于全屏任务？**

windowIsFloating 是主题中的窗口布局属性，WINDOWING_MODE_FULLSCREEN 是任务或容器的窗口模式，两者不等价。判断某次跨任务遮挡时，应读取容器当前窗口模式，而不是仅看主题。

1. **启动解析**：TaskDisplayArea.resolveWindowingMode 先查看 ActivityOptions 的启动模式请求，再依次查看候选任务、ActivityRecord 和显示区域的模式。
2. **校验与继承**：模式经设备及任务规则校验，仍未定义时回退为全屏。容器的 getWindowingMode 读取合并后的当前配置，后续任务调整也可能改变它。
3. **使用边界**：浮动窗口初始化通常使用包裹内容的尺寸，全屏任务则描述任务容器所处的模式。实际设备需同时核对任务模式、边界及主题，不能把非浮动理解为画面必然占满物理屏幕。

依据：Android 13 的 TaskDisplayArea.resolveWindowingMode、ConfigurationContainer.getWindowingMode、PhoneWindow.generateLayout。

**Q5: [learning] 全屏设置任务如何使下方 Launcher 进入不可见流程？**

在设置任务位于 Launcher 上方、全屏且包含符合条件的不透明 Activity 的场景中，WMS 可以先将 Launcher 的目标可见状态设为不可见，不必等设置动画覆盖屏幕。

1. **Activity 声明**：非浮动、非壁纸的普通设置页若声明 windowIsTranslucent=false，初始遮挡状态可为 true。finishing 和运行时状态仍可能改变判断。
2. **容器判断**：TaskFragment.isTranslucent 查找可见或正在启动、未 finishing 且 occludesParent 为 true 的 Activity。找到后，上方任务容器可被视为不透明。
3. **跨任务判断**：Launcher 所在容器的 getVisibility 从上向下检查同级容器。上方有运行 Activity 的全屏容器不透明时，可返回 INVISIBLE。
4. **Activity 请求**：EnsureActivitiesVisibleHelper 再结合用户和锁屏等条件。reallyVisible 为 false 时调用 makeInvisible，后者更新目标可见状态并按生命周期状态安排停止。

这条判断使用任务模式和容器状态，不检测窗口 buffer 的透明像素，也不直接证明 Launcher 的 Surface 已隐藏。依据：Android 13 的 ActivityRecord、TaskFragment.getVisibility 和 EnsureActivitiesVisibleHelper。

**Q6: [learning] 转场中 Launcher 被请求不可见后，为什么仍可能显示？**

目标可见性、Activity 已提交的可见状态与窗口 Surface 的显示是不同状态。legacy 转场中，Launcher 可以先被请求不可见，但退出动画仍让窗口暂时显示。

1. **请求变化**：makeInvisible 经 setVisibility(false) 更新 mVisibleRequested，并可能将 Launcher 加入 closingApps，延迟提交可见性。
2. **转场开始**：转场就绪时，handleClosingApps 调用 commitVisibility(false)。mVisible 可以在动画开始阶段变为 false，不必等动画结束。
3. **窗口保持显示**：WindowState.isOnScreen 还检查自身或父容器的转场动画。在 Surface 存在且策略允许显示时，正在退出的窗口仍可能被视为在屏上。
4. **结束与停止**：退出动画完成后，满足条件的窗口路径执行 hide 和清理。onStop 还经过待停止队列，不能假定与 hide 同帧。

例如设置窗口从底部滑入时，Launcher 若仍显示，就可能出现在设置窗口尚未覆盖的顶部。没有退出动画或条件不同，隐藏也可能更早。依据：Android 13 的 ActivityRecord.setVisibility、AppTransitionController.handleClosingApps、WindowState.isOnScreen。

**Q7: [learning] 打开设置时 Launcher 的退出动画从哪里选择？**

Launcher 是关闭方时，legacy 转场为其窗口或任务动画目标选择退出动画。动画资源不一定来自 Launcher 的主题，先要确定转场类型、选中的窗口动画参数以及是否存在远程或自定义动画覆盖。

1. **参数归属**：AppTransitionController 选择用于解析动画的窗口参数，并将同一组参数用于进入和退出目标。若选中设置窗口参数，Launcher 的退出资源也可能从设置主题的 windowAnimationStyle 解析。
2. **转场类型**：Activity 打开转场的关闭方使用 activityOpenExitAnimation。任务打开转场对应 taskOpenExitAnimation，不能未经确认只修改 Activity 级资源。
3. **覆盖与验证**：远程动画或 ActivityOptions 自定义动画可能改变路径。任务级自定义动画受系统策略与权限限制。资源存在或主题已声明，不代表实际转场选中了它。

例如 alpha 从 1 到 1 的退出资源没有透明度变化。只有它被选中并作用于退出目标时，才可能在指定时长内维持相关动画状态，窗口隐藏时机仍需检查。依据：Android 13 的 AppTransitionController.findAnimLayoutParamsToken、AppTransition.mapOpenCloseTransitTypes 与 loadAnimation。

**Q8: [learning] 状态栏背景透明时，为什么不能直接推断看到的是桌面？**

设置窗口的状态栏背景色块、窗口自身的 buffer、SystemUI 状态栏窗口和桌面图层分别提供不同内容。最终能否看到桌面，取决于桌面图层在对应区域是否仍可见。

1. **颜色计算**：DecorView.calculateBarColor 按半透明标志、自绘系统栏标志、对比度保护和请求颜色依次选择最终颜色。应用请求透明色不保证最终一定选中透明色。
2. **色块显隐**：最终颜色 alpha 为零时，ColorViewAttributes.isVisible 的颜色条件不成立。色块不显示不代表整个窗口该处一定透明，背景或其他 View 仍可能绘制内容。
3. **图层合成**：桌面图层仍可见且设置窗口该处透明时，屏幕可能显示桌面背景与 SystemUI 图标。桌面已隐藏时，不能从该图层取得桌面像素，需检查其他可见内容及输出路径。

依据：Android 13 的 DecorView.calculateBarColor、updateColorViewInt 和 ColorViewAttributes.isVisible。

**Q9: [learning] 从桌面启动 Activity 时，设置 windowDisablePreview 能排除 StartingWindow 吗？**

不能仅凭设置 windowDisablePreview 后画面不变，就认定 StartingWindow 没有出现。Android 13 的主题校验对系统来源启动有特殊处理，必须直接观察该次启动的窗口。

1. **来源条件**：ActivityRecord.launchedFromSystemSurface 覆盖 SYSTEM、HOME 和 SYSTEMUI 启动来源。对这些来源，校验中的 windowDisableStarting 条件不会因该属性单独拒绝主题。
2. **其他条件**：主题半透明、浮动或壁纸相关条件仍可能使该校验返回失败。属性被忽略不表示 StartingWindow 一定出现。
3. **验证方式**：在原启动路径记录启动来源、冷暖启动状态和窗口或图层 trace，将 TYPE_APPLICATION_STARTING 的出现及移除时刻与异常帧对齐。换成 shell 启动对照时，应记录启动路径也发生了变化。

依据：Android 13 的 ActivityRecord.launchedFromSystemSurface 和 validateStartingWindowTheme。

**Q10: [learning] 设置窗口的转场动画为什么会带动窗口内的状态栏背景图像？**

Android 13 的部分窗口转场使用 leash。它是临时的 Surface 代理层，动画对代理层施加变换，挂在其下的窗口内容随之变换。

1. **创建与挂接**：SurfaceAnimator 创建 leash，并将目标 Surface 重新挂到该代理层下。
2. **应用动画**：WindowAnimationSpec 把位置矩阵、alpha 和裁剪写入 Surface 事务。图层继承父层变换，不要求应用为了每个动画位置重绘 buffer。
3. **绘制位置的影响**：背景图像如果画在设置窗口内，会随设置窗口对应的代理层一起移动。若图像由独立系统栏窗口绘制，则不会仅因设置窗口代理层移动而移动，但系统栏自身或其父层仍可能参加其他动画。
4. **结束**：动画结束或取消后，SurfaceAnimator 处理层级恢复和代理层清理。具体目标可能是任务容器而非单一窗口，应根据实际转场检查层树。

依据：Android 13 的 SurfaceAnimator.createAnimationLeash 与 WindowAnimationSpec.apply。

**Q11: [learning] windowIsTranslucent 影响哪些对象，应用端与服务端如何分别处理？**

windowIsTranslucent 由应用端 PhoneWindow/DecorView 和服务端 ActivityRecord 分别读取，用于窗口绘制处理与下层遮挡判断。它允许窗口露出下层内容，但不会自动把背景画成透明；最终像素由背景 Drawable 与实际绘制决定。

1. **应用端**：PhoneWindow.generateLayout 将 windowIsTranslucent 读入 mIsTranslucent。DecorView 在调整窗口大小的背景、窗口背景模糊和拖拽阴影等处理读取它，不直接因该赋值改写窗口格式。
2. **服务端**：ActivityRecord 单独读取主题并结合浮动、壁纸属性初始化遮挡状态。可见性扫描使用该状态与容器层级判断下层 Activity。
3. **窗口格式**：默认格式路径中，DecorView.drawableChanged 根据背景 Drawable 的 opacity 更新默认窗口格式。若应用显式设置了窗口格式，不能简单用背景 opacity 推断最终格式。
4. **可见后果**：不浮动、不显示壁纸的普通窗口通常按遮挡下层处理；即使窗口像素有透明区域，WMS 也不会逐像素重算遮挡。透明区域最终显示什么还要检查其他可见图层。

依据：Android 13 的 PhoneWindow.generateLayout、DecorView.drawableChanged、Window.setDefaultWindowFormat 和 ActivityRecord 构造函数。

**Q12: [learning] 窗口转场动画如何改变画面，同时不要求应用逐帧重绘？**

窗口转场是 Activity 或任务切换时协调参与窗口可见性和画面变化的机制。Android 13 的部分窗口动画使用 leash 代理 Surface，通过图层变换移动或淡化已有窗口内容。

1. **确定参与者**：转场准备期间，系统记录打开、关闭或变化的容器，并根据转场类型、主题或远程动画选择执行方式。
2. **建立动画层级**：SurfaceAnimator 创建 leash，将目标 Surface 挂到代理层下。目标可能是窗口或任务等容器，取决于转场目标选择。
3. **应用变换**：动画执行器逐帧通过 Surface 事务更新矩阵、透明度和裁剪。SurfaceFlinger 按当前状态合成，子层继承代理层变换。
4. **结束收尾**：动画完成或取消时恢复层级并处理相关可见性。内容仍可能因应用自己的状态变化而重绘，窗口动画本身不要求每帧重新布局和重画。

View 动画作用于内容节点；窗口转场可作用于整个窗口或任务。legacy 与 Shell Transitions 的组织和执行位置不同，先确认设备采用哪条路径。依据：Android 13 的 AppTransitionController、SurfaceAnimator 和 WindowAnimationSpec。

**Q13: [learning] Activity、Window 与 View 各负责什么，三者怎样协同？**
Activity 管理页面生命周期与业务状态，Window 定义窗口级行为并承载根 View，View 树负责测量、布局、绘制和输入。Activity 通过 Window 配置界面，但不直接绘制 View。

1. **Activity**：持有该页面的主 PhoneWindow，并把 setContentView 等窗口操作委托给它；Dialog 等可另有窗口。
2. **Window**：管理 DecorView、窗口背景和 LayoutParams，并通过 Window.Callback 与 Activity 协作。
3. **View 树**：DecorView 是窗口根节点，内部内容容器承载业务布局；ViewGroup 组织子 View 的测量、布局与绘制。

首次显示的 attach、setContentView 与 WMS 挂接链见本册 Q21–Q30。

**Q14: [learning] 界面内容、位置或合成结果异常时，应用窗口分别由哪些层维护？**

一个窗口在三处同时存在，任何一处出问题都可能表现为“界面不对”：

1. **应用侧 ViewRootImpl**：拥有 View 树，负责 measure/layout/draw，并通过 IWindowSession 与系统通信（ViewRootImpl.java 核对）。
2. **系统侧 WindowState**：WindowManagerService 为它维护的位置、大小、可见性、层级、输入通道与 insets 快照（WindowManagerService.java 核对）。
3. **合成侧 Surface**：SurfaceFlinger 按层级合成这些 surface，WMS 只管“放在哪、画多大”，不管“画什么”。

排查必须跨进程，因为三者由不同线程和不同进程持有：View 树在应用主线程，WindowState 在 system_server 的 WMS 锁内，合成在 SurfaceFlinger 与 RenderThread。判断归属的顺序是“内容对不对 → 位置大小对不对 → 有没有被合进去”，分别对应 draw、relayout、surface placement 三段（合成阶段负责把各 layer 组合成最终画面）。

**Q15: [learning] WindowManager.addView 抛 BadTokenException，缺失的 token 代表什么？**

窗口 token 是系统验证窗口归属与生命周期的凭据。应用窗口、Activity 弹窗和子窗口分别要关联系统认可的应用 token、宿主 token 和父窗口 token。普通应用不能任意创建应用 token。

1. **应用窗口**：token 必须对应有效的应用窗口容器，否则 addWindow 返回 BAD_APP_TOKEN 一类错误，窗口不会建立。
2. **Activity 弹窗**：应使用宿主 Activity 的窗口上下文或 token，宿主销毁后不能再异步添加依赖该 token 的窗口。
3. **子窗口**：token 必须指向一个有效的父 WindowState，不能指向不存在的窗口或另一个子窗口。
4. **显示类型约束**：私密 Presentation 等窗口还要满足目标 Display 的私密性与访问权限要求。

AAOS 13 的 addWindow 还会拒绝“子窗口 token 不是窗口”“token 所指父窗口本身是子窗口”等组合。无特权应用不能通过 unprivilegedAppCanCreateTokenWith 自行创建应用 token。校验可避免进程先启动、界面却早于合法宿主出现的竞态。

这些检查阻止没有合法宿主的窗口绕过任务与显示生命周期。排查时应先确认 Context/token 来源和宿主生命周期，再看目标 Display 与窗口类型。

**Q16: [learning] 悬浮窗 addView 返回失败码时，怎样沿 addWindow 校验顺序定位？**

AAOS 13 的 addWindow 按权限、Display、重复窗口、token、类型与用户等条件检查，返回码能把失败定位到对应阶段：

- `ADD_PERMISSION_DENIED`：窗口类型权限不足，或目标显示不允许该窗口类型。
- `ADD_INVALID_DISPLAY`：显示不存在，或调用方无权访问该显示。
- `ADD_DUPLICATE_ADD`：同一个 IWindow 已登记。
- `ADD_BAD_SUBWINDOW_TOKEN`：token 找不到父窗口，或指向的仍是子窗口。
- `ADD_BAD_APP_TOKEN` / `ADD_NOT_APP_TOKEN`：应用窗口缺少有效应用 token，或 token 类型不符。
- `ADD_INVALID_TYPE`：窗口类型无法解析为有效 type。
- `ADD_INVALID_USER`：请求 user 与调用 UID 不符，且系统拒绝切换。

先按失败码确认校验阶段，再检查对应的权限、Display、重复添加、token、type 或 user 条件。错误码和分支可能随平台变化，应以目标版本 WindowManagerGlobal 与 WMS.addWindow 为准。

**Q17: [learning] 窗口 relayout 后界面没有立即重绘，relayoutWindow 返回什么、遍历何时执行？**

relayoutWindow 返回窗口几何、Configuration、Insets 和 Surface 状态，不会同步画出应用内容。ViewRootImpl 根据返回结果更新窗口状态，并在需要时将 measure、layout、draw 安排到后续 traversal。

1. **返回信息**：包括窗口 frame、更新的 Configuration/Insets，以及 RELAYOUT_RES_FIRST_TIME、RELAYOUT_RES_SURFACE_CHANGED、RELAYOUT_RES_SURFACE_RESIZED、RELAYOUT_RES_CANCEL_AND_REDRAW、RELAYOUT_RES_CONSUME_ALWAYS_SYSTEM_BARS 等结果标志。
2. **绘制时机**：scheduleTraversals 把遍历投递给 Choreographer，真正的测量、布局和绘制在后续帧回调执行。
3. **帧对齐原因**：Binder 返回时刻不保证与 VSync 对齐。把绘制排进帧调度，系统才能协调应用内容更新与合成节奏。
4. **例外标志**：RELAYOUT_RES_CANCEL_AND_REDRAW 要求应用放弃本次原绘制并按新窗口状态重绘。

**Q18: [learning] 修改状态栏或返回键行为时，为什么要找 WindowManagerPolicy 而非 server/wm？**

WindowManagerPolicy 是设备窗口行为策略接口，负责按键、系统栏和窗口准入等产品策略。WindowManagerService 则维护窗口容器、层级与布局状态。修改返回键或导航栏策略应追踪 policy 实现，修改窗口 frame、层级或 Insets 计算则应追踪 wm 实现。

AAOS 13 中，PhoneWindowManager 是对应形态的策略实现，位于 frameworks/base/services/core/java/com/android/server/policy。WMS 的 addWindow 会调用策略检查窗口类型权限，因此排查权限失败时也要查看策略层。WMS 与 ATMS 共享 WindowManagerGlobalLock，执行路径有关联但职责不同。

**Q19: [learning] WindowToken、WindowState 与 DisplayContent 各管什么？**

三者是 WMS 窗口模型的层级角色：DisplayContent 持有整棵显示树，WindowToken 表达归属分组，WindowState 是单个窗口的节点。排查层级与可见性问题按这条归属链逐层看：

1. **WindowToken**：窗口分组容器，表达窗口归属和生命周期分组，负责一组相关窗口的归属、层级与生命周期，token 下可有多个窗口。token 移除会触发关联窗口清理。应用窗口路径中 ActivityRecord 继承 WindowToken，因此 Activity 的窗口直接挂在 ActivityRecord 下。
2. **WindowState**：WMS 中实际代表单个窗口的对象，记录位置、大小、层级、输入通道、Insets、可见性和退出状态，保存窗口属性与对应的 SurfaceControl。它通常是窗口树的末端节点，也是连接 WMS、SurfaceFlinger 与输入系统的核心对象。
3. **DisplayContent**：承载单个 Display 的窗口容器树，并参与 Insets、输入目标与 z 序管理。

所以 token 回答“这个窗口有没有合法主人”，WindowState 回答“这个窗口现在什么状态”，DisplayContent 回答“这个窗口排在第几、被挡在哪”。同一个 Activity 的窗口换到另一块显示，是 WindowState 换 DisplayContent，token 不变。

**Q20: [learning] 普通 View 调整 z 序无效但 SurfaceView 可以置顶，窗口与 View 的层级由谁决定？**

窗口层级由 WMS 按窗口类型、容器顺序和层级策略排序。普通 View 的兄弟顺序由父 ViewGroup 绘制，SurfaceView 则有独立 Surface，可由合成层调整相对父窗口的位置。

1. **窗口之间**：LayoutParams.type、同类容器顺序及 subLayer/windowLayer 等层级参数共同影响顺序。AAOS 13 的 WindowSurfacePlacer.performSurfacePlacement 与 RootWindowContainer.performSurfacePlacement 负责遍历和计算。
2. **普通 View 之间**：ViewGroup 的 dispatchDraw 决定子 View 绘制顺序。需要改变时由父容器调整子 View 次序或绘制前景，普通 View 自己不能越过父容器排序盖住兄弟。
3. **SurfaceView 与宿主窗口之间**：setZOrderOnTop 改变独立 Surface 相对于宿主窗口 Surface 的合成层级，不会改变普通 View 的兄弟顺序。

**Q21: [learning] Activity 窗口显示分哪几个阶段，主链路是什么？**

Activity 首次窗口显示是窗口骨架、内容填充、系统挂接三段接力：attach 先建 PhoneWindow 与 WindowManager，onCreate 的 setContentView 准备 DecorView 与内容容器，handleResumeActivity 确认可见后才经 addView/setView 挂接 WMS。窗口对象创建、DecorView 准备完成、setView 进入挂接链，都不等于首帧已经画到屏幕。

1. **窗口骨架**：Activity.attach 创建 PhoneWindow、绑定 Window.Callback、设置 WindowManager，此时还没有内容 View。
2. **内容填充**：onCreate 中 setContentView 触发 installDecor 准备 DecorView 与 mContentParent，再把业务布局 inflate 进内容容器。
3. **系统挂接**：handleResumeActivity 判断窗口需要对用户可见时，WindowManagerImpl.addView → WindowManagerGlobal.addView → ViewRootImpl.setView → addToDisplayAsUser 把窗口注册进 WMS。
4. **首帧另算**：setView 只完成挂接入口并发起后续 traversal，measure、layout、draw 与合成提交在之后执行，生命周期恢复不等于首帧上屏。

主链路为 Activity.attach → PhoneWindow/WindowManagerImpl → onCreate → setContentView → installDecor/DecorView → handleResumeActivity → WindowManagerImpl.addView → WindowManagerGlobal.addView → ViewRootImpl.setView → addToDisplayAsUser。依据：Android 13 的 Activity.attach、PhoneWindow.setContentView/installDecor、ActivityThread.handleResumeActivity、WindowManagerGlobal.addView 与 ViewRootImpl.setView（文章按 android-14.0.0_r9 描述，主链与本地 AAOS 13 一致）。

**Q22: [learning] Activity.attach() 为窗口准备了什么？**

attach 在 onCreate 之前准备窗口骨架：创建 PhoneWindow、把 Window.Callback 绑定到 Activity、给 PhoneWindow 设置 WindowManager。Window 先于 onCreate 存在，这正是 onCreate 里能直接调用 setContentView 的原因。

1. **创建 PhoneWindow**：performLaunchActivity 先调 attach 再进 onCreate，attach 内 `mWindow = new PhoneWindow(this, window, activityConfigCallback)`，此时不创建 DecorView。
2. **绑定回调**：setCallback(this) 把 Activity 设为 Window.Callback，输入事件与内容变化回调经此中转；setOnWindowDismissedCallback 处理窗口关闭。
3. **设置 WindowManager**：setWindowManager 传入系统 WindowManager、Activity token 与组件名，后续窗口操作沿 Activity → PhoneWindow → WindowManagerImpl 链下行。
4. **边界**：attach 只准备窗口语义与通道，不填充内容、不挂接 WMS；内容准备与系统挂接分别在 setContentView 与恢复阶段完成。

依据：Android 13 的 Activity.attach 与 performLaunchActivity。

**Q23: [learning] setContentView() 做了什么，为什么它不等于窗口显示？**

setContentView 做的是内容填充而非显示：内容容器未准备好时先 installDecor，再把业务布局 inflate 进 mContentParent。它不调用 addView，窗口挂接 WMS 发生在恢复阶段，因此 setContentView 完成不代表窗口出现在屏幕上。

1. **准备容器**：mContentParent 为 null 时调 installDecor 创建 DecorView 与内容容器；已存在且未启用 FEATURE_CONTENT_TRANSITIONS 时先 removeAllViews 清空旧内容。
2. **填充内容**：默认路径 mLayoutInflater.inflate(layoutResID, mContentParent) 把业务布局挂进内容区域；启用内容转场时改走 Scene/transitionTo。
3. **收尾通知**：mContentParent.requestApplyInsets 请求 Insets 分发，Callback.onContentChanged 通知 Activity 内容已变，并置 mContentParentExplicitlySet。
4. **不挂接系统**：整个过程停留在客户端本地对象准备，没有 WindowManager.addView，也没有 WMS 交互。

依据：Android 13 的 PhoneWindow.setContentView 与 installDecor。

**Q24: [learning] DecorView 何时创建，与 PhoneWindow 构造是什么关系？**

DecorView 不在 PhoneWindow 构造时创建，而在首次 setContentView 或 getDecorView 触发 installDecor 时才生成。窗口内部因此分两层：mDecor 是整个窗口的根 View，mContentParent 是 DecorView 内真正承载业务布局的容器。

1. **生成根 View**：installDecor 中 mDecor 为 null 时 generateDecor(-1) 创建 DecorView，并设置 descendantFocusability 与 isRootNamespace。
2. **生成内容容器**：mContentParent 为 null 时 generateLayout(mDecor) 按主题与 feature 选择窗口布局并返回内容父容器。
3. **三层职责**：attach 准备 Window，installDecor 准备 Decor 与内容容器，setContentView 把业务布局填进内容容器；把三者分开看，窗口显示链才不混乱。
4. **常见误解**：PhoneWindow 初始化与 DecorView 创建并非同一时刻，attach 后只有窗口骨架，没有根 View。

依据：Android 13 的 PhoneWindow.installDecor、generateDecor 与 generateLayout。

**Q25: [learning] 窗口何时挂接 WMS，handleResumeActivity 的可见性判断是什么？**

真正挂接 WMS 的入口在 handleResumeActivity：恢复完成且判断窗口需要对用户可见时，才取 DecorView 并 wm.addView。onCreate 结束或 onResume 回调都不等于窗口已加入 WMS，更不等于首帧已显示。

1. **先恢复**：performResumeActivity 失败则直接返回，不进入窗口挂接。
2. **可见性判断**：willBeVisible 初值为 !a.mStartedActivity；若已启动其他 Activity 则向系统查询 willActivityBeVisible(token) 确认本窗口是否仍会可见。
3. **挂接条件**：r.window == null、!a.mFinished 且 willBeVisible 三者同时成立才准备挂接；取 DecorView 并先设 INVISIBLE，LayoutParams.type 置 TYPE_BASE_APPLICATION。
4. **添加窗口**：a.mVisibleFromClient 为真且 !a.mWindowAdded 时置 mWindowAdded 并 wm.addView(decor, l)；已添加过则只走 onWindowAttributesChanged 更新参数。
5. **边界**：addView 只是进入显示链的入口，首帧 measure/layout/draw 在后续 traversal 完成，生命周期恢复与首帧上屏不能画等号。

依据：Android 13 的 ActivityThread.handleResumeActivity（文章按 android-14.0.0_r9 描述，可见性判断与本地 AAOS 13 一致）。

**Q26: [learning] addView() 到 setView() 怎样把客户端窗口挂接进 WMS？**

wm.addView 先经 WindowManagerImpl 补 token，再进 WindowManagerGlobal.addView 创建 ViewRootImpl 并登记本地列表，最后 ViewRootImpl.setView 经 addToDisplayAsUser 把窗口注册进 WMS。PhoneWindow 是客户端本地窗口门面，ViewRootImpl 才是连接 WMS、输入系统与 traversal 的桥接点；setView 完成不等于首帧已显示。

1. **WindowManagerImpl**：addView 调 applyTokens(params) 补齐窗口 token，再委托 mGlobal.addView 并带上 Display、父窗口与 userId。
2. **WindowManagerGlobal**：为当前窗口 new ViewRootImpl，view.setLayoutParams 后把 DecorView、ViewRootImpl、LayoutParams 分别登记进 mViews、mRoots、mParams，再调 root.setView。
3. **ViewRootImpl.setView**：保存 mView 与窗口属性，先 requestLayout 发起异步 traversal，再 mWindowSession.addToDisplayAsUser 跨进程注册窗口并带回 Insets、InputChannel 等出参。
4. **门面与桥接分工**：PhoneWindow 组织窗口与内容层级、偏窗口语义；ViewRootImpl 把 View 树桥接到 WMS、输入与后续遍历、偏系统挂接。
5. **边界**：到 setView 为止窗口已进入系统显示链，但首帧绘制依赖后续 traversal/draw，"addView 完成即显示到屏幕"的说法过宽。

依据：Android 13 的 WindowManagerImpl.addView、WindowManagerGlobal.addView 与 ViewRootImpl.setView。

**Q27: [learning] ViewRootImpl.setView() 的参数与三个核心步骤是什么？**

setView 接收根 View、窗口属性、子窗口父 View 与 userId 四个参数，内部三个核心步骤是 addToDisplayAsUser 注册 WMS、computeFrames 预算窗口 frame、requestLayout 发起异步 traversal。requestLayout 代码写在前面，实际绘制因同步屏障与 VSYNC 调度而在窗口添加完成后执行。

1. **view**：要设为根视图的 View，Activity 窗口即 DecorView。
2. **attrs**：WindowManager.LayoutParams，含尺寸、类型、行为标志，用于窗口布局与显示。
3. **panelParentView**：子窗口（如 PopupWindow）的父窗口 View；顶级窗口为 null。
4. **userId**：多用户系统的用户 ID。
5. **addToDisplayAsUser**：跨进程到 WMS 创建 WindowState 并挂容器树。
6. **computeFrames**：以显示边界与 Insets 预计算窗口 frame，为后续预 measure 提供参考尺寸。
7. **requestLayout**：置 mLayoutRequested 并 scheduleTraversals，经 Choreographer 绑定 VSYNC 异步执行，故代码顺序在前、执行顺序在后。

依据：Android 13 的 ViewRootImpl.setView（computeFrames 与 setFrame 在本地树 setView 内可核对）。

**Q28: [learning] IWindowSession 怎样建立，openSession 做了什么？**

ViewRootImpl 构造时经 WindowManagerGlobal.getWindowSession 取得进程级单例 sWindowSession，该方法跨进程调 WMS.openSession 创建 Session 并返回。此后同一进程所有窗口的 addToDisplay、relayout 等都复用这一个 Session。

1. **构造触发**：ViewRootImpl 构造函数调 WindowManagerGlobal.getWindowSession()。
2. **进程单例**：getWindowSession 在 synchronized 块内检查 sWindowSession，为空才创建，故一个应用进程只有一个 Session。
3. **跨进程创建**：getWindowManagerService 后 windowManager.openSession(callback)，WMS 侧 `return new Session(this, callback)`，Session 是 WMS 为调用进程建立的匿名 Binder 会话。
4. **回调用途**：IWindowSessionCallback.onAnimatorScaleChanged 把系统动画缩放同步给 ValueAnimator.setDurationScale。
5. **后续复用**：setView 的 addToDisplayAsUser 与后续 relayoutWindow 都经 mWindowSession 发起，Session 携带调用方 uid 等身份供 WMS 校验。

依据：Android 13 的 ViewRootImpl 构造、WindowManagerGlobal.getWindowSession 与 WindowManagerService.openSession/Session。

**Q29: [learning] addWindow 成功路径怎样创建 WindowState 并挂上容器树？**

校验通过后 WMS 为窗口 new WindowState，把 client.asBinder → WindowState 存入 mWindowMap，再经 token.addWindow 挂上窗口容器树，并由 DisplayPolicy 参与策略调整。mWindowMap 供后续按客户端 Binder 找回 WindowState，容器树决定层级与可见性传播。

1. **权限与重复**：mPolicy.checkAddPermission 判权限；mWindowMap 已含 client.asBinder 时返回 ADD_DUPLICATE_ADD。
2. **解析 token**：无父窗口时取 attrs.token；应用窗口（rootType 在应用区间）经 token.asActivityRecord 得到 ActivityRecord，系统窗口 token 为 WindowToken。
3. **创建 WindowState**：new WindowState(this, session, client, token, parentWindow, ...) 保存窗口属性与归属。
4. **策略调整与校验**：displayPolicy.adjustWindowParamsLw 调整参数，sanitizeFlagSlippery/sanitizeSpyWindow 清洗标志，validateAddingWindowLw 再验准入，失败返回对应 ADD_* 码。
5. **登记与挂载**：win.attach 后 mWindowMap.put(client.asBinder, win)，win.mToken.addWindow(win) 挂容器树，displayPolicy.addWindowLw 与 setDropInputModePolicy 完成策略侧登记。

依据：Android 13 的 WindowManagerService.addWindow 与 Session.addToDisplayAsUser。

**Q30: [learning] computeFrames 预计算了什么，为什么 setView 里先算 frame？**

computeFrames 以窗口边界 windowBounds 为基础，剔除 Insets、刘海等影响算出 displayFrame、parentFrame 与最终 frame，为后续预 measure 提供参考尺寸。setView 内紧接 setFrame 写入初始几何，使首帧遍历在 relayout 之前就有可用窗口尺寸。

1. **Insets 收敛**：state.calculateInsets 按 fitInsetsTypes 与 sides 取各边 Insets，outDisplayFrame = windowBounds 加减对应边 Insets，得到可显示最大区域。
2. **父容器边界**：未附加到其他窗口时 outParentFrame 取 displayFrame（可选按 IME 再收缩）；附加窗口时按 attachedWindowFrame 或 displayFrame 调整。
3. **刘海与无限制**：按 layoutInDisplayCutoutMode 处理 cutout 安全区；FLAG_LAYOUT_NO_LIMITS 且非多窗口时把 displayFrame 扩到极值。
4. **宽高与位置**：请求宽高为 UNSPECIFIED_LENGTH 时回退 attrs.width/height 或父容器宽高；MATCH_PARENT 取父容器尺寸；多窗口下裁剪到父 frame；Gravity.apply 与 applyDisplay 定出 frame。
5. **预计算目的**：首帧尚未 measure，先给出参考 frame 让预 measure 有依据；应用侧本地布局路径也复用同一套 computeFrames 预算 frame，保证与 WMS 口径一致。

依据：Android 13 的 WindowLayout.computeFrames 与 ViewRootImpl.setView/setFrame。
