# 第 2 章　WMS布局

[上一章](01-Window层级.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-多窗口与快照.md)

## 第1节　窗口类型与容器层级

**Q1: [learning] WMS 语境的窗口是什么，常见窗口有哪些？**

窗口管理服务 WMS（WindowManagerService）把窗口作为可独立管理的显示区域，承载界面内容并连接应用 UI、系统窗口管理与底层渲染。它不等于 Activity：一个 Activity 可对应主窗口、启动窗口、Dialog 等多个窗口，系统侧还有大量非应用窗口。

1. **应用窗口**：Activity 主窗口与普通 Dialog 等通常关联 Activity 令牌。PopupWindow 通常以子窗口附着到父窗口。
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

**Q3: [learning] WindowType 怎样影响窗口的最终 Z 序？**

Android 13 的 WindowManagerPolicy.getWindowLayerFromTypeLw 把窗口类型映射为策略层。最终顺序还取决于窗口的容器归属、相对层级和动画状态。

1. **普通应用窗口** → 多种类型共用 APPLICATION_LAYER，同一层内由任务和窗口容器顺序继续区分。
2. **系统窗口** → 壁纸、输入法和状态栏分别映射到不同策略层。部分系统类型还会按内部系统窗口权限选择层级。
3. **附属窗口** → 结合父窗口与子层级确定相对位置，不能把子窗口的类型数值直接与其他窗口比较。

因此层级异常应同时核对类型、父容器和最终图层树。

**Q4: [learning] WindowContainer 是什么，窗口管理树管哪些关系？**

WindowContainer 是 WMS 窗口树节点的统一抽象基类，窗口管理树管的是窗口对象之间的管理关系而非像素：谁是谁的父节点、谁在谁上面、配置与可见性如何向下传播、动画与转场作用在哪一组节点。

1. **父子与兄弟顺序**：mParent/mChildren 维护父子关系。mChildren 本身按 Z-order 排列，源码注释明确列表尾部的子节点在视觉上最靠前，层级调整靠 addChild 与 positionChildAt。
2. **状态传播**：配置、可见性与动画状态沿树向下传播，转场可作用于一整组节点。
3. **Surface 绑定**：容器可关联 SurfaceControl，但动画代理层、覆盖层等会让合成层树与逻辑树不完全相同。
4. **节点类型**：RootWindowContainer、DisplayContent、DisplayArea、TaskDisplayArea、Task、TaskFragment、ActivityRecord、WindowToken、WindowState 都是 WindowContainer 或其子类。

依据：Android 13 的 WindowContainer（mChildren z-order 注释）、ConfigurationContainer 与 SurfaceFreezer。

**Q5: [learning] RootWindowContainer 与 DisplayContent 各管什么？**

RootWindowContainer 在一个 system_server/WMS 中全局唯一，是所有 DisplayContent 的根，管设备级问题。DisplayContent 每块 Display 一个，管整屏的窗口容器树。Display 数量不等同于物理屏幕数量，虚拟屏、外接屏都各有 DisplayContent。

1. **RootWindowContainer**：管理所有 DisplayContent，维护焦点屏幕、睡眠、旋转等全局状态，是 ATMS 与 WMS 协调显示行为的顶层入口。
2. **DisplayContent**：承载单个 Display 的窗口容器树与 Surface 骨架，参与 Insets、输入目标与 z 序管理。数量由 DisplayManagerService 的 Display 决定。
3. **设备与屏幕区分**：一块物理屏可对应多个逻辑 Display（如镜像、虚拟屏），分析多屏问题时按 DisplayId 而非物理屏计数。

依据：Android 13 的 RootWindowContainer、DisplayContent 与 DisplayManagerService。

**Q6: [learning] 单屏窗口容器树的典型结构是什么，DisplayArea 怎样分区？**

单屏典型结构为 RootWindowContainer → DisplayContent → 按 Feature 分区的 DisplayArea 树，内部分应用与非应用两大路径。边界：DisplayContent 本身继承 RootDisplayArea，即它就是 DisplayArea 树根，不是其下再挂一个独立 RootDisplayArea 子节点。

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

**Q7: [learning] 任务与 Activity 如何组织应用窗口？**

Task 自身就是一种 TaskFragment，可以直接承载 ActivityRecord，也可以通过嵌套容器进一步分组。Android 13 的应用窗口路径不要求额外存在一层 TaskFragment。

1. **TaskDisplayArea** → 提供放置任务的显示区域。
2. **Task** → 管理任务内的 Activity 及回退关系，根任务下还可有子任务。
3. **TaskFragment** → 可用于 Activity 嵌入等场景，把同一任务的 Activity 划分到不同区域。
4. **ActivityRecord** → 继承 WindowToken，组织主窗口等 WindowState。附属子窗口还可挂在父 WindowState 下。

## 第2节　服务与显示初始化

**Q8: [learning] WMS 启动时怎样确定显示区域的分区策略？**

Android 13 的 SystemServer 创建窗口管理服务时，先建立窗口树根并选定分区策略提供者，实际分区等各逻辑显示初始化时构建。

1. **服务创建** → WindowManagerService.main 通过 runWithScissors 在 DisplayThread 上同步构造服务，调用方等待构造完成。
2. **根容器** → 构造函数建立 RootWindowContainer，作为后续各显示容器的共同根。
3. **策略选择** → DisplayAreaPolicy.Provider.fromResources 读取 config_deviceSpecificDisplayAreaPolicyProvider。空值选择 DefaultProvider，指定类名时加载产品实现。

车机产品可能通过资源覆盖替换策略，分析区域树前要核对设备实际配置。

**Q9: [learning] AMS、ATMS、WMS 与 RootWindowContainer 怎样建立联系？**

联系经 setWindowManager 链建立：AMS.setWindowManager 保存 WMS 并转调 ATMS.setWindowManager。ATMS 把 wm.mRoot 赋给自己的 mRootWindowContainer，再调 mRootWindowContainer.setWindowManager(wm)，窗口容器树的构建从这一刻开始。

1. **AMS 侧**：mWindowManager = wm，取 WindowManagerInternal，再 mActivityTaskManager.setWindowManager(wm)。
2. **ATMS 侧**：mWindowManager = wm。mRootWindowContainer = wm.mRoot，使 ATMS 与 WMS 共享同一棵容器树根。
3. **触发建树**：mRootWindowContainer.setWindowManager(wm) 启动按 Display 建 DisplayContent 的过程。TransitionController、TaskSupervisor 等也在此拿到 WMS 引用。
4. **持有关系**：AMS 持 ATMS、WMS 持 ATMS、ATMS 持 RootWindowContainer，ATMS 与 WMS 共享窗口全局锁，AMS 另有服务锁。

依据：Android 13 的 ActivityManagerService.setWindowManager、ActivityTaskManagerService.setWindowManager 与 RootWindowContainer.setWindowManager。

**Q10: [learning] WMS 如何为每块显示建立窗口树？**

setWindowManager 注册 DisplayListener 后遍历 DisplayManager.getDisplays，为每个 Display new 一个 DisplayContent 并 addChild 到树底，记录默认屏，再创建 root home task 并把默认屏的 DisplayContent 置顶。DisplayContent 在树中即代表一块屏幕。

1. **注册监听**：mDisplayManager.registerDisplayListener(this, mUiHandler)，后续热插拔经回调增删 DisplayContent。
2. **逐屏建节点**：遍历 displays，new DisplayContent(display, this) 后 addChild(displayContent, POSITION_BOTTOM)。
3. **默认屏**：mDisplayId == DEFAULT_DISPLAY 时记为 mDefaultDisplay。
4. **home 与置顶**：getDefaultTaskDisplayArea().getOrCreateRootHomeTask(ON_TOP) 建桌面根任务。positionChildAt(POSITION_TOP, 默认屏 DisplayContent) 保证默认屏顺序。

热插拔副屏时分别记录逻辑显示出现、DisplayContent 建立和首个窗口加入的时间。显示已枚举不代表窗口已经附着。

依据：Android 13 的 RootWindowContainer.setWindowManager。

**Q11: [learning] DisplayContent 初始化怎样搭 Surface 骨架？**

DisplayContent 构造调 configureSurfaces：先建表示整屏的容器 SurfaceControl，再经 DisplayAreaPolicy Provider.instantiate 建 DisplayArea 树，最后设置 windowing/overlay/inputOverlay/a11yOverlay 各层并 apply 事务。显示根层还可包含覆盖和动画层，不要求与窗口容器树一一对应。

1. **根容器层**：makeSurfaceBuilder 设 opaque、containerLayer，build 出 mSurfaceControl 作为整屏根层。
2. **建 DisplayArea 树**：mDisplayAreaPolicy 为 null 时调 provider.instantiate(wmService, this, this, imeContainer)，在根 Surface 之后建层级以便正确 reparent。
3. **windowing 层**：取窗口化放大区 Surface 作 mWindowingLayer 并 reparent 到根。否则另建 RootWrapper 承载屏幕级动画。
4. **覆盖层**：mOverlayLayer、mInputOverlayLayer、mA11yOverlayLayer 依次建为根的子层，setLayer 分别为 Integer.MAX_VALUE、MAX_VALUE-1、MAX_VALUE-2，保证盖住普通窗口。
5. **提交事务**：setLayerStack(mSurfaceControl, mDisplayId)、show 各层后 pendingTransaction.apply，把骨架一次性交给 SurfaceFlinger。

依据：Android 13 的 DisplayContent 构造与 configureSurfaces。

## 第3节　显示区域与线程

**Q12: [learning] DefaultProvider 如何用 Feature 配置显示区域？**

Android 13 的 DisplayAreaPolicy.DefaultProvider 先指定必须存在的容器，再用 Feature 描述一组策略层要共同接受的变换。定义顺序影响嵌套层次。

1. **基础容器** → 以 DisplayContent 为根设置默认任务显示区域与输入法容器。
2. **可信显示** → 可增加窗口放大、全屏放大和输入法占位等 Feature。隐藏开孔和单手模式等定义还受是否为默认屏限制。
3. **覆盖范围** → 每个 Feature 通过包含与排除的策略层确定范围。例如排除系统栏可避免它随内容区域一起变换。
4. **构建** → 交给 DisplayAreaPolicyBuilder 生成层级。同一 Feature 的适用范围被其他区域分隔时可产生多个区域。

**Q13: [learning] PendingArea 树怎样构建，叶子类型如何区分？**

HierarchyBuilder.build 用两遍循环在 areaForLayer 数组上插入 PendingArea：第一遍按 Feature 建中间节点，第二遍按 typeOfLayer 建叶子。PendingArea 是构建期逻辑节点，记录每层当前应挂的最近父节点。Feature 遍历不断打断初始指向根的连线形成树状。

1. **初始化**：maxWindowLayerCount = getMaxWindowLayer()+1。areaForLayer 全填 root，displayAreaForLayer 存每层最终 Tokens，featureAreas 存每 Feature 的区列表。
2. **Feature 循环**：逐层检查 feature.mWindowLayers[layer]，适用且（featureArea 为空或父节点已变）时新建 PendingArea 挂到 areaForLayer[layer] 下并更新指向。不适用则重置 featureArea 为 null。
3. **叶子循环**：typeOfLayer 区分 LEAF_TYPE_TASK_CONTAINERS（layer == APPLICATION_LAYER = 2）、LEAF_TYPE_IME_CONTAINERS（13/14）、LEAF_TYPE_TOKENS（其余）。leafArea 为空、父节点不同或类型变化时新建叶子。
4. **应用层特殊**：layer 2 调 addTaskDisplayAreasToApplicationLayer 为每个 TDA 建子 PendingArea 并设 mExisting = 该 TDA，原叶子 mSkipTokens = true。因分屏可多 TDA，故一对多。
5. **IME 层特殊**：13/14 直接 leafArea.mExisting = mImeContainer 且 mSkipTokens = true。一屏只有一个 IME 容器，故一对一复用。
6. **范围回填**：root.computeMaxLayer 递归取子节点最大层，补全非叶子节点的 mMaxLayer，供后续定 DisplayArea.Type。

依据：Android 13 的 DisplayAreaPolicyBuilder.HierarchyBuilder.build、typeOfLayer、addTaskDisplayAreasToApplicationLayer 与 PendingArea.computeMaxLayer。

**Q14: [learning] PendingArea 怎样实例化成 DisplayArea 树？**

instantiateChildren 按 mMinLayer 升序递归遍历 PendingArea，调 createArea 生成真实 DisplayArea 并 addChild(POSITION_TOP) 挂到父区，最终把逻辑树转成运行时窗口容器树。两阶段构建解耦了层级计算与对象创建，使 Feature 插入与叶子复用算法更易实现。

1. **排序与递归**：mChildren 按 mMinLayer 升序排序，逐孩子 createArea 后 parent.addChild(area, POSITION_TOP)，再 child.instantiateChildren 递归下层。
2. **复用已有对象**：mExisting 非 null 直接返回（TDA、ImeContainer），若 asTokens 非 null 还 fillAreaForLayers 登记层索引。mSkipTokens 为 true 返回 null 不建对象。
3. **定分区类型**：mMinLayer > APPLICATION_LAYER 为 ABOVE_TASKS，mMaxLayer < APPLICATION_LAYER 为 BELOW_TASKS，否则 ANY。
4. **建叶子或 Feature 区**：mFeature 为 null 建 DisplayArea.Tokens 叶子（命名 Leaf:min:max）并 fillAreaForLayers。非 null 用 mFeature.mNewDisplayAreaSupplier 建带 Feature 名与层范围的区。
5. **缓存快查**：构建完成 mRoot.onHierarchyBuilt 缓存 featureAreas 与 displayAreaForLayer，运行时按层或按 Feature 直接取区，避免重复遍历树。

依据：Android 13 的 DisplayAreaPolicyBuilder.PendingArea.instantiateChildren/createArea 与 RootDisplayArea.onHierarchyBuilt。

**Q15: [learning] WMS 的显示、动画与 Surface 动画线程如何分工？**

AAOS 13 中三条线程分担显示消息、窗口布局/Surface placement 和 Surface 动画计算，但它们仍访问共享窗口状态，因此线程分开不代表没有锁竞争。

1. **android.display**：DisplayThread 处理 WMS 的 H 消息和一般异步状态任务。
2. **android.anim**：AnimationThread 执行 layout、surface placement 等影响窗口动画时序的任务。
3. **android.anim.lf**：SurfaceAnimationThread 执行 SurfaceAnimationRunner 的逐帧计算，设计目标是不持有 WMS 全局锁。AAOS 13 中三条线程均以 THREAD_PRIORITY_DISPLAY 档位创建。
4. **共享瓶颈**：WMS/ATMS 的窗口树修改仍受 WindowManagerGlobalLock 保护。addWindow、relayoutWindow、容器 reparent、焦点变化等会修改锁内状态，surface placement 也需要访问该窗口树，长时间持锁会令其他线程等待。
5. **排查方向**：用 Perfetto 区分等锁、持锁过久、动画排队、应用绘制和 SurfaceFlinger 合成，单说“WMS 很忙”不能确定根因。

## 第4节　窗口布局与可用区域

**Q16: [learning] WMS.addWindow 返回成功后窗口就可见了吗？**

addWindow 成功只说明逻辑窗口通过准入并加入 WMS，不表示窗口已经完成布局或首帧合成。显示还依赖后续 relayout、Surface 建立、应用绘制与合成提交。

1. **addWindow 阶段**：校验权限、Display、token 与类型，创建系统侧窗口状态和输入通道。
2. **relayout 阶段**：确定 frame、Insets 和 Surface 状态。窗口尚未提交首帧时仍可能不可见。
3. **显示阶段**：应用向 Surface 提交缓冲区，SurfaceFlinger 合成后才出现内容。
4. **WMS 边界**：WMS 维护窗口/任务层级、焦点与可见性，并通过 SurfaceControl.Transaction 更新合成及输入系统状态。它不绘制应用 View，也不逐个消费触摸事件。

**Q17: [learning] ViewRootImpl 每次遍历都会请求 WMS 重新布局吗？**

不是。scheduleTraversals() 在应用进程内向 Choreographer 投递遍历。performTraversals() 只在窗口状态需要同步到 WMS 时调用 relayoutWindow。

1. **首次遍历 mFirst**：首帧需要初始 SurfaceControl、frame 与 Insets。
2. **窗口尺寸 windowShouldResize**：requestLayout 后测量结果改变窗口尺寸时需要 relayout。
3. **可见性 viewVisibilityChanged**：可见性翻转或需要新 Surface 时同步窗口状态。
4. **窗口参数 params != null**：setLayoutParams、system UI visibility 等窗口参数变化可能触发 relayout。
5. **系统强制 mForceNextWindowRelayout**：WMS 经 resized() 等回调要求下一轮 relayout。
6. **纯重绘边界**：invalidate() 仅重绘内容，不必然调用 WMS。requestLayout() 只有导致窗口尺寸或相关窗口状态需更新时才会 relayout。Insets 分发本身不是这段判断的独立布尔条件，但可能间接触发 relayout。
7. **结果同步**：异步 relayout 用于调用方无需立即读取结果的场景。同步路径返回 frame 与 sync id，供 BLAST 同步按帧号对齐，细节依平台版本而异。

**Q18: [learning] Insets 从哪些来源产生，怎样传到应用？**

Insets 描述窗口边缘需要考虑的系统区域。Android 13 的 WMS 汇总来源后针对目标窗口调整，再由应用计算和读取 WindowInsets。

1. **来源** → 系统栏、显示开孔、输入法和手势区域都能提供边界信息。同一边可同时存在多种来源，不能把高度简单相加。
2. **筛选** → InsetsStateController 管理来源，窗口类型、标志与显示策略影响目标窗口得到的 InsetsState。
3. **传递** → 系统通过 relayout 返回值或后续状态更新通知 ViewRootImpl。应用按类型读取边界与可见性，输入法动画还可提供中间进度。

**Q19: [learning] 怎样用 WindowInsetsController 实现沉浸式界面？**

Android 11 起可通过 WindowInsetsController 按类型请求隐藏和恢复系统栏。请求能否生效仍受窗口控制权和系统策略约束。

1. **进入沉浸模式** → 对 WindowInsets.Type.systemBars() 调用 hide，按交互需求配置边缘滑动时的暂时显示行为。
2. **退出沉浸模式** → 对相同类型调用 show，恢复系统栏。
3. **确认结果** → 在收到的 WindowInsets 上调用 isVisible。需要区分状态栏与导航栏时分别查询，不能从一次请求推断两者都已隐藏。

较低版本可用 AndroidX 兼容接口。内容是否延伸到系统栏后方还取决于窗口布局配置。

**Q20: [learning] 调用 hide 后内容为什么没有立即扩展？**

hide 提交隐藏请求，系统栏的可见性变化、Insets 分发与应用重新布局分别发生。窗口本身可能早已覆盖全屏，只是内容仍保留边距。

1. **确认请求结果** → 检查目标栏是否实际隐藏，应用是否有控制权。
2. **确认内容约束** → 检查父布局、系统栏适配和自定义 padding 是否重复留空。按初始边距和最新 Insets 计算，避免多次回调累加。
3. **确认动画阶段** → 若需要最终几何，等相关动画结束和布局更新后再读取。单次 post 不保证动画已完成。

## 第5节　键盘动画与尺寸变化

**Q21: [learning] 软键盘弹出时如何选择窗口调整模式？**

windowSoftInputMode 的 adjustResize、adjustPan 与 adjustNothing 分别控制 IME 出现时窗口可用区域、窗口平移与应用布局责任。省略 adjust 部分时使用 adjustUnspecified，由系统根据窗口内容和主题等条件选择调整方式。

1. **adjustResize**：让应用可用区域反映 IME 遮挡，旧式窗口行为通常表现为内容区缩小。现代系统也通过 IME Insets 通知边界，应用应根据 Insets 更新布局。
2. **adjustPan**：窗口整体尺寸不按 IME 缩小，系统尝试平移窗口内容以保持焦点控件可见。
3. **adjustNothing**：系统不为 IME 调整窗口或自动平移，应用须自行处理遮挡。
4. **性能边界**：IME 动画和内容变化可能造成多次布局。应在目标 API、窗口模式和主题下实测，不能仅凭 adjustResize 就断定每次必然重测整棵 View 树。

**Q22: [learning] 怎样让页面跟随软键盘动画移动？**

Android 11 起可用 WindowInsetsAnimation.Callback 协调输入法动画与布局。先确定最终布局，再用临时变换补偿初始位置与目标位置的差值。

1. **onPrepare** → 记录动画前控件位置。
2. **布局与 onStart** → 应用目标 Insets，取得布局后的位置，计算需要补偿的位移。
3. **onProgress** → 按当前输入法边界或插值进度逐步减小补偿，避免每帧重复叠加边距。
4. **onEnd** → 清除临时变换，按最新 Insets 校正位置。没有动画或动画被取消时仍应保证最终布局正确。

**Q23: [learning] 分屏或折叠改变窗口大小但没触发 Configuration，应用为何仍会重新布局？**

窗口 frame 与 Configuration 是不同输入。窗口大小变化会通过 relayout 返回给 ViewRootImpl，进而触发测量和布局。是否同时改变 Configuration 取决于系统及窗口模式。

1. **窗口几何**：分屏拖动、自由窗口缩放和折叠变化会改变窗口 frame，应用必须依据新边界重新布局。
2. **Configuration**：只有系统判定相关配置项改变时才派发配置更新，不能把 onConfigurationChanged 当作所有窗口尺寸变化的通知。
3. **适配依据**：离散资源档位可用资源限定符，连续窗口尺寸适配应使用当前窗口边界或窗口尺寸类。

**Q24: [learning] 切换配置后页面有时回调、有时重建，Activity 的分界条件是什么？**

是否重建取决于该 Activity 实际发生了哪些 Configuration 变化，以及 android:configChanges 是否覆盖这些变化位。已声明的变化由 Activity 接收 onConfigurationChanged。未声明的变化通常触发 Activity 实例销毁与重建。

1. **变化位匹配**：声明只覆盖明确列出的配置项，横竖屏等一次操作可能同时改变多项配置。
2. **热派发责任**：接管后应用必须刷新依赖配置的资源缓存、自定义 View 和窗口相关状态。
3. **重建含义**：Activity 实例会重新创建，但通常不代表应用进程冷启动。应用仍需正确保存和恢复用户状态。
4. **判断证据**：检查清单声明、系统日志或 Perfetto 中的 Activity 生命周期与配置回调，不要仅凭窗口尺寸变化判断是否发生 Configuration 变更。
5. **AAOS 13 路径**：未接管变化的 Activity 在应用侧进入 ActivityThread.handleRelaunchActivity/handleRelaunchActivityInner 一类 relaunch 路径，内部销毁并重建实例，但通常复用进程。

**Q25: [learning] 多窗口下 Activity 为什么没有填满任务区域？**

任务、Activity 和实际窗口有不同边界，不能把 ActivityRecord 的任务组织范围直接当成应用绘制 frame。多窗口会令任务区域、Activity 布局边界和显示区域出现差异。letterbox 则是系统为满足兼容性或窗口策略而在应用绘制区域周围留出的区域。

1. **窗口边界**：应用实际绘制区域由 WMS 按 Display、窗口模式、应用尺寸约束和系统策略计算。
2. **多窗口边界**：自由窗口和分屏改变任务及 Activity 可用区域，应用应检查实际 WindowMetrics 和 Insets。
3. **Letterbox**：系统可为不适配当前屏幕比例或尺寸约束的应用留边。应用的 minAspectRatio、maxAspectRatio 等声明和系统大屏兼容策略可能影响窗口形态。是否出现取决于目标版本，不能仅凭黑边断定布局代码出错或窗口低于某个固定最小值。

## 第6节　添加与合成故障

**Q26: [learning] 怎样从 WMS 到 SurfaceFlinger 排查窗口黑屏？**

依次检查窗口是否存在、几何是否有效和可见图层是否有内容，区分窗口未建立、被遮挡和缓冲区未提交。

1. **窗口登记** → 用 `dumpsys window windows` 核对窗口、frame、可见性和 Surface。窗口缺失既可能添加失败，也可能已移除，应对照生命周期和添加日志。
2. **显示与遮挡** → 用 `dumpsys window displays` 检查目标显示、系统栏、父容器和覆盖窗口。窗口不可见本身不能证明焦点异常。
3. **实际合成** → 用 `dumpsys SurfaceFlinger --list` 找图层，再查图层状态、裁剪、透明度与缓冲区提交。图层存在也可能只提交了黑色内容。

**Q27: [learning] 窗口添加失败与 Surface 丢失都表现为空白，应用侧症状和恢复责任有何不同？**

添加失败表示窗口没有建立。Surface 重建则表示窗口或宿主仍在，但原有绘制目标失效并需要在新 Surface 上恢复内容。两者的修复点不同。

1. **添加失败**：检查运行时异常或返回码、token 和宿主生命周期。宿主销毁后异步 addView 是典型原因，操作必须与宿主生命周期绑定，并在不再需要时移除。
2. **Surface 重建**：进程恢复、显示热插拔或窗口 Surface 回收后，响应 SurfaceHolder/窗口 Surface 生命周期回调，重新配置渲染器并提交新首帧。
3. **状态恢复**：不要把业务渲染状态只留在已销毁的 View 或旧 Surface。小型 UI 状态可由实例状态保存机制恢复，持续业务状态放在 ViewModel 或持久数据层中。
