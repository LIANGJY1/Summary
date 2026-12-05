# WMS 架构与布局

> 窗口容器树、WMS 装配、Insets、配置变化与 relayout 验证。原《窗口系统》拆分册之二。

## 第一章 窗口容器树与 WMS 装配

**Q1: [learning] WMS 语境的窗口是什么，常见窗口有哪些？**

窗口是 Android 显示体系中表示一个独立可显示区域的抽象，承载界面内容并连接应用 UI、系统窗口管理与底层渲染。它不等于 Activity：一个 Activity 可对应主窗口、启动窗口、Dialog 等多个窗口，系统侧还有大量非应用窗口。

1. **应用窗口**：Activity 主窗口、Dialog、PopupWindow 等由应用进程添加、归属应用 token 的窗口。
2. **系统窗口**：状态栏、导航栏、输入法窗口、壁纸窗口等由系统或特权进程添加、承担系统装饰或服务的窗口。
3. **管理对象**：WMS 为每个窗口维护 WindowState，记录几何、层级、可见性与输入通道，窗口内容像素仍由应用或系统进程自己绘制。

依据：Android 13 的 WindowManager.LayoutParams 窗口类型与 WindowManagerService.addWindow。

**Q2: [learning] WindowType 分哪几类，type 数值大小决定层级吗？**

WindowType 定义在 WindowManager.LayoutParams，按取值区间分应用窗口（1–99）、子窗口（1000–1999）、系统窗口（2000–2999）三类。type 数值大小不决定层级：应用只选择正确的 type，WMS 经 Type → Layer 映射自动分配层级，"type 越大层级越高"是错误理解。

1. **应用窗口**：FIRST_APPLICATION_WINDOW 到 LAST_APPLICATION_WINDOW（1–99），如 TYPE_BASE_APPLICATION = 1，归属 Activity 或应用 token。
2. **子窗口**：FIRST_SUB_WINDOW 到 LAST_SUB_WINDOW（1000–1999），如 Panel、PopupWindow，必须依附一个父窗口。
3. **系统窗口**：FIRST_SYSTEM_WINDOW 到 LAST_SYSTEM_WINDOW（2000–2999），如状态栏、输入法、悬浮窗，多数需要特权。
4. **协议作用**：type 是应用与 WMS 之间的规则协议，WMS 据此做准入校验与层级映射，应用不能直接指定 Z-order。

依据：Android 13 的 WindowManager.LayoutParams 类型常量与 WindowManagerPolicy.getWindowLayerFromTypeLw。

**Q3: [learning] WindowType 怎样映射到 WindowLayer 与 Z-order？**

WMS 经 WindowManagerPolicy.getWindowLayerFromTypeLw 把 type 映射到 policy layer 槽位，再基于槽位计算最终 Z-order，链路为 Window Type → Window Layer → Z-order → 显示顺序。应用只能选 type，不能直接控制 Z-order。边界：本地 AAOS 13 的 getMaxWindowLayer() 返回 37，槽位为 0–37 共 38 个；文章按 36（0–36 共 37 槽）描述，与本地源码不符，以本地源码为准。

1. **应用窗口统一层**：应用区间的所有 type 共享 APPLICATION_LAYER = 2，彼此先后由容器树顺序而非 type 数值决定。
2. **固定映射举例**：TYPE_WALLPAPER → 1、TYPE_PHONE → 3、TYPE_TOAST → 7、TYPE_APPLICATION_OVERLAY → 11、TYPE_INPUT_METHOD → 13、TYPE_INPUT_METHOD_DIALOG → 14、TYPE_STATUS_BAR → 15、TYPE_NAVIGATION_BAR → 24、TYPE_ACCESSIBILITY_OVERLAY → 31、TYPE_POINTER → 35。
3. **特权条件层**：TYPE_SYSTEM_ALERT、TYPE_SYSTEM_OVERLAY、TYPE_SYSTEM_ERROR 的层值取决于 canAddInternalSystemWindow，无特权时落到 9/10 等较低层，有特权时才到 12/23/27。
4. **圆角覆盖层**：roundedCornerOverlay 且可加内部系统窗口时直接返回 getMaxWindowLayer()，保证盖住其余窗口。
5. **遮挡来源**：窗口互相遮挡的本质是 Z-order 前后顺序，离用户越近 Z 值越大；该顺序由映射与容器树共同决定，不是 type 的简单排序。

依据：Android 13 的 WindowManagerPolicy.getWindowLayerFromTypeLw、getMaxWindowLayer 与 WindowManagerPolicyConstants.APPLICATION_LAYER。

**Q4: [learning] WindowContainer 是什么，窗口管理树管哪些关系？**

WindowContainer 是 WMS 窗口树节点的统一抽象基类，窗口管理树管的是窗口对象之间的管理关系而非像素：谁是谁的父节点、谁在谁上面、配置与可见性如何向下传播、动画与转场作用在哪一组节点。

1. **父子与兄弟顺序**：mParent/mChildren 维护父子关系；mChildren 本身按 Z-order 排列，源码注释明确列表尾部的子节点在视觉上最靠前，层级调整靠 addChild 与 positionChildAt。
2. **状态传播**：配置、可见性与动画状态沿树向下传播，转场可作用于一整组节点。
3. **Surface 绑定**：作为逻辑容器绑定 SurfaceControl，使容器树与 SurfaceFlinger 的层树同构。
4. **节点类型**：RootWindowContainer、DisplayContent、DisplayArea、TaskDisplayArea、Task、TaskFragment、ActivityRecord、WindowToken、WindowState 都是 WindowContainer 或其子类。

依据：Android 13 的 WindowContainer（mChildren z-order 注释）、ConfigurationContainer 与 SurfaceFreezer。

**Q5: [learning] 单屏窗口容器树的典型结构是什么，DisplayArea 怎样分区？**

单屏典型结构为 RootWindowContainer → DisplayContent → 按 Feature 分区的 DisplayArea 树，内部分应用与非应用两大路径。边界：DisplayContent 本身继承 RootDisplayArea，即它就是 DisplayArea 树根，不是其下再挂一个独立 RootDisplayArea 子节点；文章简化总图把两者画成父子两层，与源码继承关系不符。

1. **应用窗口路径**：TaskDisplayArea → Task（RootTask）→ Task/TaskFragment → ActivityRecord → WindowState（主窗口、启动窗口、Dialog/Panel/attached 窗口）。
2. **非应用窗口路径**：DisplayArea.Tokens → WindowToken → WindowState，壁纸等底层窗口与状态栏等顶层窗口分属不同 Tokens 区。
3. **IME 专属区**：ImeContainer 单独承载输入法窗口，位于应用层之上、系统栏之下的区间。
4. **分区类型**：DisplayArea.Type 按层级范围相对 APPLICATION_LAYER = 2 划分，ABOVE_TASKS（minLayer > 2）、BELOW_TASKS（maxLayer < 2）、ANY（跨越 2，Feature 节点多属此类）。
5. **简化边界**：下图省略 Feature 中间节点（WindowedMagnification、HideDisplayCutout 等），实际默认树在 DisplayContent 与叶子之间还有多层 Feature 区。

```text
RootWindowContainer
`-- DisplayContent（本身即 RootDisplayArea）
    |-- DisplayArea（BELOW_TASKS）
    |   `-- DisplayArea.Tokens → WindowToken → WindowState（壁纸等）
    |-- TaskDisplayArea
    |   `-- Task → TaskFragment → ActivityRecord → WindowState
    `-- DisplayArea（ABOVE_TASKS）
        |-- DisplayArea.Tokens → WindowToken → WindowState（状态栏等）
        `-- ImeContainer → WindowToken → WindowState（输入法）
```

依据：Android 13 的 DisplayContent（extends RootDisplayArea）、DisplayArea.Type、TaskDisplayArea 与 ImeContainer。

**Q6: [learning] RootWindowContainer 与 DisplayContent 各管什么？**

RootWindowContainer 在一个 system_server/WMS 中全局唯一，是所有 DisplayContent 的根，管设备级问题；DisplayContent 每块 Display 一个，管整屏的窗口容器树。Display 数量不等同于物理屏幕数量，虚拟屏、外接屏都各有 DisplayContent。

1. **RootWindowContainer**：管理所有 DisplayContent，维护焦点屏幕、睡眠、旋转等全局状态，是 ATMS 与 WMS 协调显示行为的顶层入口。
2. **DisplayContent**：承载单个 Display 的窗口容器树与 Surface 骨架，参与 Insets、输入目标与 z 序管理；数量由 DisplayManagerService 的 Display 决定。
3. **设备与屏幕区分**：一块物理屏可对应多个逻辑 Display（如镜像、虚拟屏），分析多屏问题时按 DisplayId 而非物理屏计数。

依据：Android 13 的 RootWindowContainer、DisplayContent 与 DisplayManagerService。

**Q7: [learning] 应用窗口路径 TaskDisplayArea、Task、TaskFragment、ActivityRecord 各负责什么？**

应用窗口路径自上而下为 TaskDisplayArea → Task → TaskFragment → ActivityRecord → WindowState：TDA 划出存放应用任务的区域，Task 是任务栈，TaskFragment 细分 Activity 组织，ActivityRecord 描述单个 Activity 并作为其窗口的容器。

1. **TaskDisplayArea**：屏幕上专门存放应用窗口的区域，子容器通常是 Task；默认策略下名为 DefaultTaskDisplayArea。
2. **Task**：任务栈的具体实现，继承 TaskFragment，管理一组相关 Activity 及其回退关系。
3. **TaskFragment**：Task 内部子容器，用于分屏、Activity 嵌入等场景进一步组织 Activity；Task 本身也是 TaskFragment。
4. **ActivityRecord**：描述应用端一个 Activity，继承 WindowToken，是 WindowState 的容器；主窗口、启动窗口、Dialog、Panel、attached 窗口都挂在其下。

依据：Android 13 的 TaskDisplayArea、Task（extends TaskFragment）、TaskFragment 与 ActivityRecord（extends WindowToken）。

**Q8: [learning] WMS 怎样启动，RootWindowContainer 与 DisplayAreaPolicy.Provider 何时创建？**

SystemServer 在 startBootstrapServices 建 ATMS 与 AMS，在 startOtherServices 经 WMS.main 创建 WMS；main 用 DisplayThread.getHandler().runWithScissors 把构造强制切到 DisplayThread 同步执行。WMS 构造内创建 RootWindowContainer 并经 DisplayAreaPolicy.Provider.fromResources 取分区策略 Provider，默认配置下为 DefaultProvider。

1. **启动顺序**：bootstrap 阶段 ATMS 先于 AMS，AMS 构造持有 ATMS；otherServices 阶段 WMS.main 在 AMS 之后，注册 ServiceManager 并 AMS.setWindowManager(wm)。
2. **工厂与线程**：main 是静态工厂，隐藏 provider/transaction/surface 工厂等依赖；runWithScissors 阻塞 SystemServer 主线程等 DisplayThread 构造完成，保证线程归属与启动时序强依赖。
3. **数组捕获**：Lambda 只能捕获 effectively final 变量，故用 final 数组 wms[0] 把 DisplayThread 内创建的实例传回。
4. **不用反射的原因**：SystemServiceManager.startService 的反射只支持单 Context 构造，而 WMS 需要多参数且必须在 DisplayThread 初始化。
5. **构造产物**：mRoot = new RootWindowContainer(this)；mDisplayAreaPolicyProvider = Provider.fromResources(resources)。
6. **Provider 选择**：fromResources 读 config_deviceSpecificDisplayAreaPolicyProvider，为空返回 DefaultProvider，非空反射实例化厂商 Provider。边界：AOSP 默认该字符串为空，但 AAOS 的 car_ui_portrait RRO 将其设为 com.android.server.wm.CarDisplayAreaPolicyProvider，车机 portrait 形态不走 DefaultProvider；文章"源码中未搜到该资源设置"的说法在车机形态不成立。

依据：Android 13 的 SystemServer.startBootstrapServices/startOtherServices、WindowManagerService.main/构造、DisplayAreaPolicy.Provider.fromResources 与 AAOS car_ui_portrait RRO config.xml。

**Q9: [learning] AMS、ATMS、WMS 与 RootWindowContainer 怎样建立联系？**

联系经 setWindowManager 链建立：AMS.setWindowManager 保存 WMS 并转调 ATMS.setWindowManager；ATMS 把 wm.mRoot 赋给自己的 mRootWindowContainer，再调 mRootWindowContainer.setWindowManager(wm)，窗口容器树的构建从这一刻开始。

1. **AMS 侧**：mWindowManager = wm，取 WindowManagerInternal，再 mActivityTaskManager.setWindowManager(wm)。
2. **ATMS 侧**：mWindowManager = wm；mRootWindowContainer = wm.mRoot，使 ATMS 与 WMS 共享同一棵容器树根。
3. **触发建树**：mRootWindowContainer.setWindowManager(wm) 启动按 Display 建 DisplayContent 的过程；TransitionController、TaskSupervisor 等也在此拿到 WMS 引用。
4. **持有关系**：AMS 持 ATMS、WMS 持 ATMS、ATMS 持 RootWindowContainer，三方经同一 mGlobalLock 协调窗口与任务状态。

依据：Android 13 的 ActivityManagerService.setWindowManager、ActivityTaskManagerService.setWindowManager 与 RootWindowContainer.setWindowManager。

**Q10: [learning] RootWindowContainer.setWindowManager 怎样为每块 Display 建树？**

setWindowManager 注册 DisplayListener 后遍历 DisplayManager.getDisplays，为每个 Display new 一个 DisplayContent 并 addChild 到树底，记录默认屏，再创建 root home task 并把默认屏的 DisplayContent 置顶。DisplayContent 在树中即代表一块屏幕。

1. **注册监听**：mDisplayManager.registerDisplayListener(this, mUiHandler)，后续热插拔经回调增删 DisplayContent。
2. **逐屏建节点**：遍历 displays，new DisplayContent(display, this) 后 addChild(displayContent, POSITION_BOTTOM)。
3. **默认屏**：mDisplayId == DEFAULT_DISPLAY 时记为 mDefaultDisplay。
4. **home 与置顶**：getDefaultTaskDisplayArea().getOrCreateRootHomeTask(ON_TOP) 建桌面根任务；positionChildAt(POSITION_TOP, 默认屏 DisplayContent) 保证默认屏顺序。

依据：Android 13 的 RootWindowContainer.setWindowManager。

**Q11: [learning] DisplayContent 初始化怎样搭 Surface 骨架？**

DisplayContent 构造调 configureSurfaces：先建表示整屏的容器 SurfaceControl，再经 DisplayAreaPolicy Provider.instantiate 建 DisplayArea 树，最后设置 windowing/overlay/inputOverlay/a11yOverlay 各层并 apply 事务。Surface 树与 WindowContainer 树同构，容器节点对应 SurfaceFlinger 的容器层。

1. **根容器层**：makeSurfaceBuilder 设 opaque、containerLayer，build 出 mSurfaceControl 作为整屏根层。
2. **建 DisplayArea 树**：mDisplayAreaPolicy 为 null 时调 provider.instantiate(wmService, this, this, imeContainer)，在根 Surface 之后建层级以便正确 reparent。
3. **windowing 层**：取窗口化放大区 Surface 作 mWindowingLayer 并 reparent 到根；否则另建 RootWrapper 承载屏幕级动画。
4. **覆盖层**：mOverlayLayer、mInputOverlayLayer、mA11yOverlayLayer 依次建为根的子层，setLayer 分别为 Integer.MAX_VALUE、MAX_VALUE-1、MAX_VALUE-2，保证盖住普通窗口。
5. **提交事务**：setLayerStack(mSurfaceControl, mDisplayId)、show 各层后 pendingTransaction.apply，把骨架一次性交给 SurfaceFlinger。

依据：Android 13 的 DisplayContent 构造与 configureSurfaces。

**Q12: [learning] DefaultProvider 怎样配置 HierarchyBuilder 与 Feature？**

DefaultProvider.instantiate 先建 DefaultTaskDisplayArea 作为应用窗口默认容器，再以 DisplayContent 为根建 HierarchyBuilder 蓝图，设置 IME 容器与 TDA 列表；trusted 屏追加五个 Feature 定义分区作用域。Feature 用层级区间表达管辖范围，定义顺序决定嵌套深浅，越早定义越靠近根。

1. **默认应用容器**：new TaskDisplayArea(content, wmService, "DefaultTaskDisplayArea", FEATURE_DEFAULT_TASK_CONTAINER)，用列表承载以支持多 TDA（分屏等）。
2. **蓝图与必备容器**：new HierarchyBuilder(root)，setImeContainer(imeContainer).setTaskDisplayAreas(tdaList)，即使屏不支持 IME 也设占位。
3. **trusted 才加装饰**：content.isTrusted() 时调 configureTrustedHierarchyBuilder；非信任屏（虚拟屏等）只有任务容器与 IME 占位，拿不到系统装饰层级。
4. **五个 Feature**：WindowedMagnification（upTo 放大覆盖层再 except 自身，约 0–31，Dimmable 供应商）、HideDisplayCutout 与 OneHanded（仅默认屏，all 再 except 系统栏等）、FullscreenMagnification（all 再 except IME/放大/系统栏等）、ImePlaceholder（and TYPE_INPUT_METHOD/INPUT_METHOD_DIALOG，13–14）。
5. **交给构建器**：new DisplayAreaPolicyBuilder().setRootHierarchy(rootHierarchy).build(wmService)，把蓝图转成实际 DisplayArea 树。

依据：Android 13 的 DisplayAreaPolicy.DefaultProvider.instantiate 与 configureTrustedHierarchyBuilder。

**Q13: [learning] PendingArea 树怎样构建，叶子类型如何区分？**

HierarchyBuilder.build 用两遍循环在 areaForLayer 数组上插入 PendingArea：第一遍按 Feature 建中间节点，第二遍按 typeOfLayer 建叶子。PendingArea 是构建期逻辑节点，记录每层当前应挂的最近父节点；Feature 遍历不断打断初始指向根的连线形成树状。

1. **初始化**：maxWindowLayerCount = getMaxWindowLayer()+1；areaForLayer 全填 root，displayAreaForLayer 存每层最终 Tokens，featureAreas 存每 Feature 的区列表。
2. **Feature 循环**：逐层检查 feature.mWindowLayers[layer]，适用且（featureArea 为空或父节点已变）时新建 PendingArea 挂到 areaForLayer[layer] 下并更新指向；不适用则重置 featureArea 为 null。
3. **叶子循环**：typeOfLayer 区分 LEAF_TYPE_TASK_CONTAINERS（layer == APPLICATION_LAYER = 2）、LEAF_TYPE_IME_CONTAINERS（13/14）、LEAF_TYPE_TOKENS（其余）；leafArea 为空、父节点不同或类型变化时新建叶子。
4. **应用层特殊**：layer 2 调 addTaskDisplayAreasToApplicationLayer 为每个 TDA 建子 PendingArea 并设 mExisting = 该 TDA，原叶子 mSkipTokens = true；因分屏可多 TDA，故一对多。
5. **IME 层特殊**：13/14 直接 leafArea.mExisting = mImeContainer 且 mSkipTokens = true；一屏只有一个 IME 容器，故一对一复用。
6. **范围回填**：root.computeMaxLayer 递归取子节点最大层，补全非叶子节点的 mMaxLayer，供后续定 DisplayArea.Type。

依据：Android 13 的 DisplayAreaPolicyBuilder.HierarchyBuilder.build、typeOfLayer、addTaskDisplayAreasToApplicationLayer 与 PendingArea.computeMaxLayer。

**Q14: [learning] PendingArea 怎样实例化成 DisplayArea 树？**

instantiateChildren 按 mMinLayer 升序递归遍历 PendingArea，调 createArea 生成真实 DisplayArea 并 addChild(POSITION_TOP) 挂到父区，最终把逻辑树转成运行时窗口容器树。两阶段构建解耦了层级计算与对象创建，使 Feature 插入与叶子复用算法更易实现。

1. **排序与递归**：mChildren 按 mMinLayer 升序排序，逐孩子 createArea 后 parent.addChild(area, POSITION_TOP)，再 child.instantiateChildren 递归下层。
2. **复用已有对象**：mExisting 非 null 直接返回（TDA、ImeContainer），若 asTokens 非 null 还 fillAreaForLayers 登记层索引；mSkipTokens 为 true 返回 null 不建对象。
3. **定分区类型**：mMinLayer > APPLICATION_LAYER 为 ABOVE_TASKS，mMaxLayer < APPLICATION_LAYER 为 BELOW_TASKS，否则 ANY。
4. **建叶子或 Feature 区**：mFeature 为 null 建 DisplayArea.Tokens 叶子（命名 Leaf:min:max）并 fillAreaForLayers；非 null 用 mFeature.mNewDisplayAreaSupplier 建带 Feature 名与层范围的区。
5. **缓存快查**：构建完成 mRoot.onHierarchyBuilt 缓存 featureAreas 与 displayAreaForLayer，运行时按层或按 Feature 直接取区，避免重复遍历树。

依据：Android 13 的 DisplayAreaPolicyBuilder.PendingArea.instantiateChildren/createArea 与 RootDisplayArea.onHierarchyBuilt。

## 第二章 Insets、配置变化与窗口故障

**Q15: [learning] 系统栏或输入法遮挡内容时，Insets 从哪些来源计算并传给应用？**

Insets 由系统窗口和显示几何等来源产生，WMS 汇总各来源后按目标窗口的策略筛选，并把结果交给应用。来源分类比边缘位置更重要，因为相同边缘可能同时有状态栏、手势区或输入法等不同 Insets 类型。

1. **系统栏与显示开孔**：状态栏、导航栏和 displayCutout 等类型来自系统窗口或显示几何。
2. **输入法与手势**：ime、强制手势区、可点击手势区等各有独立类型和可见性语义。
3. **计算与传递**：InsetsStateController 汇总后，WMS 按目标窗口类型和 flags 过滤 InsetsState，在 relayout 或 Insets 更新通道中交给应用，应用侧通过 WindowInsets 读取。悬浮窗 flags 和焦点策略会影响系统栏穿透与 IME Insets。
4. **输入法动画**：Android 13 的 InsetsStateController 通过 WindowContainerInsetsSourceProvider 按类型管理来源，IME 使用 ImeInsetsSourceProvider。动画过程中几何会逐帧变化，若应用只按最终 Insets 突然改布局就可能跳动。
5. **窗口过滤**：窗口类型与 flags 会改变可见来源和传递结果，例如非焦点窗口的 IME Insets 处理不同于可聚焦窗口。应同时检查目标窗口策略与 InsetsState。

**Q16: [learning] 沉浸式页面用 setSystemUiVisibility 后行为不稳定，WindowInsetsController 多了什么能力？**

旧的 systemUiVisibility 用 View 可见性位间接表达系统栏意图，状态和实际可见性容易分离。WindowInsetsController 把操作改为按 Insets 类型显式请求，并允许读取可见性和控制系统栏外观与动画。

1. **类型化显示控制**：通过 show(types) 与 hide(types) 指定要操作的 Insets 类型。
2. **状态读取**：通过 isVisible(types) 查询系统实际报告的可见性，区分请求状态与当前状态。
3. **外观与动画**：控制系统栏外观并协调 Insets 动画。平台 API 30 起提供该接口，旧系统可使用 AndroidX compat，但具体行为受系统策略约束。旧接口不能区分“请求显示系统栏”和“修改带系统栏背景的 View 可见性”，新接口表达的是请求，系统仍可按策略拒绝或调整。show(types, duration) 一类动画重载同样只是发起请求。
4. **实现边界**：框架按 API level 连接 WindowInsetsController 与平台/compat 实现，读回的可见状态才代表系统当前结果。

**Q17: [learning] 调用 hide 后内容没有马上扩展，系统栏 Insets 为什么要等后续帧变化？**

隐藏系统栏是一个状态与动画过程，不保证调用 hide() 后窗口边界立即同步扩大。应用应按收到的 Insets 更新布局，并在动画期间使用 WindowInsetsAnimation 逐帧协调内容移动。

1. **请求与结果**：hide() 表达隐藏请求，实际 Insets 可见性由系统策略和动画决定。
2. **布局更新**：监听器收到新 Insets 后更新受影响的 padding 或边界，不要把一次回调误当成动画最终态。
3. **动画同步**：需要跟随系统栏动画时使用 WindowInsetsAnimation 回调。若只需最终状态，应等待动画结束或下一次稳定 Insets 分发后再执行依赖最终几何的操作。
4. **副作用边界**：不要把可能逐帧变化的 Insets 用于不可逆业务操作，例如重复发请求或重复埋点。只在状态稳定或动画结束时执行一次。
5. **监听入口**：View 系统可通过 ViewCompat.setOnApplyWindowInsetsListener 读取 Insets。需要延后到布局稳定时，可 post 一次性工作或等动画结束回调，不要假设 listener 只回调一次。

**Q18: [learning] 切换配置后页面有时回调、有时重建，Activity 的分界条件是什么？**

是否重建取决于该 Activity 实际发生了哪些 Configuration 变化，以及 android:configChanges 是否覆盖这些变化位。已声明的变化由 Activity 接收 onConfigurationChanged。未声明的变化通常触发 Activity 实例销毁与重建。

1. **变化位匹配**：声明只覆盖明确列出的配置项，横竖屏等一次操作可能同时改变多项配置。
2. **热派发责任**：接管后应用必须刷新依赖配置的资源缓存、自定义 View 和窗口相关状态。
3. **重建含义**：Activity 实例会重新创建，但通常不代表应用进程冷启动。应用仍需正确保存和恢复用户状态。
4. **判断证据**：检查清单声明、系统日志或 Perfetto 中的 Activity 生命周期与配置回调，不要仅凭窗口尺寸变化判断是否发生 Configuration 变更。
5. **AAOS 13 路径**：未接管变化的 Activity 在应用侧进入 ActivityThread.handleRelaunchActivity/handleRelaunchActivityInner 一类 relaunch 路径，内部销毁并重建实例，但通常复用进程。

**Q19: [learning] 分屏或折叠改变窗口大小但没触发 Configuration，应用为何仍会重新布局？**

窗口 frame 与 Configuration 是不同输入。窗口大小变化会通过 relayout 返回给 ViewRootImpl，进而触发测量和布局。是否同时改变 Configuration 取决于系统及窗口模式。

1. **窗口几何**：分屏拖动、自由窗口缩放和折叠变化会改变窗口 frame，应用必须依据新边界重新布局。
2. **Configuration**：只有系统判定相关配置项改变时才派发配置更新，不能把 onConfigurationChanged 当作所有窗口尺寸变化的通知。
3. **适配依据**：离散资源档位可用资源限定符，连续窗口尺寸适配应使用当前窗口边界或窗口尺寸类。

**Q20: [learning] 输入法弹出后页面缩放卡顿或被平移，adjustResize、adjustPan、adjustNothing 如何影响窗口？**

windowSoftInputMode 的 adjustResize、adjustPan 与 adjustNothing 分别控制 IME 出现时窗口可用区域、窗口平移与应用布局责任。省略 adjust 部分时使用 adjustUnspecified，由系统根据窗口内容和主题等条件选择调整方式。

1. **adjustResize**：让应用可用区域反映 IME 遮挡，旧式窗口行为通常表现为内容区缩小。现代系统也通过 IME Insets 通知边界，应用应根据 Insets 更新布局。
2. **adjustPan**：窗口整体尺寸不按 IME 缩小，系统尝试平移窗口内容以保持焦点控件可见。
3. **adjustNothing**：系统不为 IME 调整窗口或自动平移，应用须自行处理遮挡。
4. **性能边界**：IME 动画和内容变化可能造成多次布局。应在目标 API、窗口模式和主题下实测，不能仅凭 adjustResize 就断定每次必然重测整棵 View 树。

**Q21: [learning] 多窗口中的 Activity 看起来小于任务区域，ActivityRecord 边界与 letterbox 分别表示什么？**

任务、Activity 和实际窗口有不同边界，不能把 ActivityRecord 的任务组织范围直接当成应用绘制 frame。多窗口会令任务区域、Activity 布局边界和显示区域出现差异。letterbox 则是系统为满足兼容性或窗口策略而在应用绘制区域周围留出的区域。

1. **窗口边界**：应用实际绘制区域由 WMS 按 Display、窗口模式、应用尺寸约束和系统策略计算。
2. **多窗口边界**：自由窗口和分屏改变任务及 Activity 可用区域，应用应检查实际 WindowMetrics 和 Insets。
3. **Letterbox**：系统可为不适配当前屏幕比例或尺寸约束的应用留边。应用的 minAspectRatio、maxAspectRatio 等声明和系统大屏兼容策略可能影响窗口形态。是否出现取决于目标版本，不能仅凭黑边断定布局代码出错或窗口低于某个固定最小值。

**Q22: [learning] 窗口不显示或黑屏时，怎样依次检查窗口记录、frame 与 SurfaceFlinger layer？**

按“系统认不认这个窗口 → 窗口有多大 → 有没有被合进去”三段推进：

1. `dumpsys window windows`：看目标窗口是否在列表里、mViewVisibility、isOnScreen、frame、是否有 mHasSurface。列表里没有 → addWindow 就没成功，去看应用侧 BadTokenException 或 relayout 返回码。列表里有但 isOnScreen 为假 → 可见性或焦点/输入问题。
2. `dumpsys window displays`：看这块显示上 insets、默认显示策略、以及被遮挡的窗口关系，确认不是被别的系统窗口盖住。
3. `dumpsys SurfaceFlinger --list` 与 `dumpsys SurfaceFlinger`：确认对应 layer 是否存在、大小是否为 0、是否被裁剪。View 侧存在但 layer 缺失或尺寸为 0，指向首帧前就被移除或窗口尺寸为 0（透明主题下也可能出现窗口已存在但首帧内容尚未提交的情况）。

**Q23: [learning] 窗口添加失败与 Surface 丢失都表现为空白，应用侧症状和恢复责任有什么不同？**

添加失败表示窗口没有建立。Surface 重建则表示窗口或宿主仍在，但原有绘制目标失效并需要在新 Surface 上恢复内容。两者的修复点不同。

1. **添加失败**：检查运行时异常或返回码、token 和宿主生命周期。宿主销毁后异步 addView 是典型原因，操作必须与宿主生命周期绑定，并在不再需要时移除。
2. **Surface 重建**：进程恢复、显示热插拔或窗口 Surface 回收后，响应 SurfaceHolder/窗口 Surface 生命周期回调，重新配置渲染器并提交新首帧。
3. **状态恢复**：不要把业务渲染状态只留在已销毁的 View 或旧 Surface。小型 UI 状态可由实例状态保存机制恢复，持续业务状态放在 ViewModel 或持久数据层中。

**Q24: [learning] 键盘动画结束后页面才跳动，如何用 WindowInsetsAnimation 同步布局？**

WindowInsetsAnimation 在 API 30 起提供 Insets 动画的逐帧进度回调，应用可据此让内容与系统栏或 IME 同步移动。低版本可通过 AndroidX compat 获取兼容行为。

1. **监听最终 Insets**：WindowInsets 回调提供当前边界和可见状态，负责更新布局基准。
2. **跟随动画进度**：实现 WindowInsetsAnimation.Callback，在 prepare、progress 和结束阶段协调内容位移或尺寸。
3. **主动控制动画**：需要手势驱动等控制权时使用 WindowInsetsAnimationController，并处理控制权未授予或动画取消的情况。
4. **兼容无动画路径**：动画回调只在系统分发动画时出现。仍需让最终 Insets 更新正确工作。WindowInsetsAnimationControlListener/Controller 只有在系统授予动画控制权后才能驱动进度，例如手势交互式关闭 IME。

## 第三章 WMS 线程与 relayout 验证

**Q25: [learning] WMS.addWindow 返回成功后窗口就可见了吗？应用收到 BadTokenException 应该先查什么？**

addWindow 成功只说明逻辑窗口通过准入并加入 WMS，不表示窗口已经完成布局或首帧合成。显示还依赖后续 relayout、Surface 建立、应用绘制与合成提交。

1. **addWindow 阶段**：校验权限、Display、token 与类型，创建系统侧窗口状态和输入通道。
2. **relayout 阶段**：确定 frame、Insets 和 Surface 状态。窗口尚未提交首帧时仍可能不可见。
3. **显示阶段**：应用向 Surface 提交缓冲区，SurfaceFlinger 合成后才出现内容。
4. **异常定位**：BadTokenException 指向 addWindow 准入问题，先查窗口类型、Context/token、Activity 生命周期与目标 Display。不要先查 SurfaceFlinger。
5. **WMS 边界**：WMS 维护窗口/任务层级、焦点与可见性，并通过 SurfaceControl.Transaction 更新合成及输入系统状态。它不绘制应用 View，也不逐个消费触摸事件。

**Q26: [learning] WMS 的 android.display、android.anim、android.anim.lf 三条线程怎么分工？“线程分开了”为什么仍可能互相拖慢？**

AAOS 13 中三条线程分担显示消息、窗口布局/Surface placement 和 Surface 动画计算，但它们仍访问共享窗口状态，因此线程分开不代表没有锁竞争。

1. **android.display**：DisplayThread 处理 WMS 的 H 消息和一般异步状态任务。
2. **android.anim**：AnimationThread 执行 layout、surface placement 等影响窗口动画时序的任务。
3. **android.anim.lf**：SurfaceAnimationThread 执行 SurfaceAnimationRunner 的逐帧计算，设计目标是不持有 WMS 全局锁。AAOS 13 中三条线程均以 THREAD_PRIORITY_DISPLAY 档位创建。
4. **共享瓶颈**：WMS/ATMS 的窗口树修改仍受 WindowManagerGlobalLock 保护。addWindow、relayoutWindow、容器 reparent、焦点变化等会修改锁内状态，surface placement 也需要访问该窗口树，长时间持锁会令其他线程等待。
5. **排查方向**：用 Perfetto 区分等锁、持锁过久、动画排队、应用绘制和 SurfaceFlinger 合成，单说“WMS 很忙”不能确定根因。

**Q27: [learning] ViewRootImpl.performTraversals 是每帧都跨进程调用 WMS 的 relayout 吗？命中哪些条件才会 relayout？**

不是。scheduleTraversals() 在应用进程内向 Choreographer 投递遍历。performTraversals() 只在窗口状态需要同步到 WMS 时调用 relayoutWindow。

1. **首次遍历 mFirst**：首帧需要初始 SurfaceControl、frame 与 Insets。
2. **窗口尺寸 windowShouldResize**：requestLayout 后测量结果改变窗口尺寸时需要 relayout。
3. **可见性 viewVisibilityChanged**：可见性翻转或需要新 Surface 时同步窗口状态。
4. **窗口参数 params != null**：setLayoutParams、system UI visibility 等窗口参数变化可能触发 relayout。
5. **系统强制 mForceNextWindowRelayout**：WMS 经 resized() 等回调要求下一轮 relayout。
6. **纯重绘边界**：invalidate() 仅重绘内容，不必然调用 WMS。requestLayout() 只有导致窗口尺寸或相关窗口状态需更新时才会 relayout。Insets 分发本身不是这段判断的独立布尔条件，但可能间接触发 relayout。
7. **结果同步**：异步 relayout 用于调用方无需立即读取结果的场景。同步路径返回 frame 与 sync id，供 BLAST 同步按帧号对齐，细节依平台版本而异。
