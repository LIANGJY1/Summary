# 第 16 章　View互操作

[上一章](02-布局与动画.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../05-资源与主题/01-资源与主题.md)

## 第1节　视图嵌入与复用

**Q1: [learning] AndroidView 如何将 View 接入 Compose 布局？**

`AndroidView` 创建 `ViewFactoryHolder`（父类是 `AndroidViewHolder`），将传统 View 与 Compose 的 LayoutNode 测量、放置和失效流程桥接起来。View 本身仍使用原有的测量、布局、绘制和事件模型。

1. **测量与放置**：Compose 将 `Constraints` 和 View 的 `LayoutParams` 合成为 MeasureSpec 并调用 `View.measure()`，再用 `measuredWidth/Height` 确定 LayoutNode 尺寸。放置阶段调用 `View.layout()`。
2. **模型变化**：`update` 中读取的 Snapshot 状态变化会通过承载器观察器再次执行 `update`。只读取 `model.title` 时，`model.image` 变化不会自动触发该更新。
3. **尺寸失效**：View 调用 `requestLayout()` 后，承载器找到对应 LayoutNode 请求重新测量，尺寸变化后再放置受影响节点。
4. **绘制失效**：View 调用 `invalidate()` 后最终使 LayoutNode 图层失效。View 报告的局部脏区不会原样传给 Compose 图层。绘制过程中产生的失效会通过 `postOnAnimation` 延到下一帧。
5. **性能分析**：分别统计 `update`、View `requestLayout()`、View `invalidate()` 和帧数，不能用重组计数替代这些桥接指标。
6. **滚动边界**：`AndroidViewHolder` 实现 `NestedScrollingParent3`，可传递普通嵌套滚动增量。相同方向的无限嵌套，以及 `requestDisallowInterceptTouchEvent` 切换手势控制方时，需要专项验证。

混合容器的可用边界应由父容器统一提供，分别核对 View 的 MeasureSpec 与 Compose 的 Constraints。出现卡顿时按桥接两端的测量、绘制和后续帧提交分别定位。

**Q2: [learning] AndroidView 如何管理 View 的创建、更新与释放？**

`factory` 创建 View，`update` 把当前模型同步到 View，`onReset` 清理将复用的瞬时状态，`onRelease` 释放永久离开的实例。避免反馈循环的关键是明确唯一状态所有者，并让两个方向的同步具备来源区分和等值保护。

1. **factory**：每个 View 实例调用一次，在 UI 线程创建控件、设置一次性属性并注册长期监听器。
2. **update**：factory 后至少调用一次，读取的 State 变化时再次运行。它应幂等地把当前模型写入 View，不执行重操作。
3. **用户事件**：Compose 参数作为唯一状态源，View 监听器只上报用户操作，可用 `fromUser` 区分来源。更新 View 属性前比较现值，避免重复赋值。不要在 `update` 中无条件回写 Compose 状态。
4. **清理与释放**：复用时由 `onReset` 清理瞬时状态，实例永久离开时由 `onRelease` 终止并释放资源。
5. **可变模型**：模型原地变化时，引用比较无法识别内容变化。改用不可变 UI 模型或版本号。把 View 预先放入 `remember` 不能绕过 factory 成本，还会破坏宿主、附着和复用语义。
6. **AndroidViewBinding**：沿用相同桥接与复用语义，只减少 `findViewById` 与类型转换，不会省掉 XML 加载和 View 测量、布局、绘制。

**Q3: [learning] Lazy 列表中的 AndroidView 如何启用复用？**

Lazy 列表中的 `AndroidView` 只有在使用带非空 `onReset` 的重载时才参与 View 实例复用。`onReset` 后 View 可能进入 deactivated 状态，不保证马上执行 `update`，所以重置后必须隐藏旧内容。

1. **兼容分组**：两个 AndroidView 能否互换取决于它们在 Compose 中的分组结构，不只取决于业务 key。
2. **回调顺序**：`onReset` 后可能直接执行 `update`，也可能先停用再释放。清理逻辑应允许重复调用。复用与释放是不同阶段。
3. **列表项状态**：清理旧监听器、标签、选择/按压/激活态和无障碍文案。
4. **进行中任务**：取消动画、延迟任务、图片请求、协程和播放器任务。
5. **内嵌组件**：按组件 API 清理 RecyclerView、WebView、地图或视频控件自身的滚动与资源状态。
6. **外部订阅**：解除与旧 `LifecycleOwner`、`SavedStateRegistryOwner` 或业务宿主绑定的回调。
7. **资源型 View**：若组件明确支持，可在 `onReset` 停掉条目会话、在 `onRelease` 销毁可复用引擎。若 `onReset + update` 比新建更贵，应调整复用边界，并以 factory 调用数下降、绑定耗时稳定证明复用有效。

## 第2节　组合生命周期与迁移

**Q4: [learning] 如何为列表和 Fragment 中的 ComposeView 选择释放策略？**

RecyclerView 中的 `ComposeView` 应依赖池化容器感知的默认策略，Fragment 中则应让 Composition 跟随 Fragment 的 View 树生命周期销毁。

1. **RecyclerView 默认策略**：`DisposeOnDetachedFromWindowOrReleasedFromPool` 在普通 View 树分离时销毁 Composition。在 RecyclerView 等池化容器短暂分离时保留，直到 item 被池永久释放或容器随窗口分离。
2. **Fragment 策略**：Fragment 实例可能继续存在而 View 树已销毁，应设 `DisposeOnViewTreeLifecycleDestroyed`，并在下一次 attach 时沿 View 树 `LifecycleOwner` 的 `ON_DESTROY` 销毁。
3. **绑定方式**：ViewHolder 初始化时调用一次 `setContent`。数据绑定更新 ViewHolder 持有的 `mutableStateOf`，不要每次绑定重建 Composition。
4. **避免主动销毁**：在 `onViewRecycled()` 调 `disposeComposition()` 会丢掉对象池保留 Composition 的收益，下次复用时整棵 Composition 重建。
5. **状态恢复**：列表项含 `remember` 状态时提供稳定 key、将状态提升到列表模型或明确设计保存恢复。多个静态 ComposeView 需要唯一 View ID 才能恢复 `savedInstanceState`。
6. **宿主条件**：自定义宿主或手工窗口需确认 `ViewTreeLifecycleOwner` 与 `SavedStateRegistryOwner` 已设置。

**Q5: [learning] 同一窗口中的 ComposeView 如何共享 Recomposer？**

同一窗口的多个 `ComposeView` 通常解析到同一个 Recomposer，但每个实例仍有自己的 Composition、槽位表、AndroidComposeView、LayoutNode 树、语义管理、状态注册和测量边界，因此不能视为“多个 View 都很轻”。

1. **解析顺序**：通常依次查找显式父级 `CompositionContext`、View 树中可用的 CompositionContext、有效缓存和窗口 Recomposer。
2. **共享上下文**：Compose UI 1.12.0 的 `ComposeViewContext` 可在兼容宿主边界内共享配置缓存、字体加载器、无障碍等宿主对象。共享范围受 Context 与 `LifecycleOwner` 约束，不会合并业务状态。
3. **预组合**：可从已附着 View 构造上下文，并为未附着 ComposeView 调 `createComposition(context)` 做预组合。预热后始终未附着的实例要由调用方 `disposeComposition()`。
4. **成本评估**：记录 Compose 根数量、堆内存和销毁时机。十个小根与一个十节点根没有跨项目通用的字节数结论，应在目标版本实测。

**Q6: [learning] Recomposer 为何需要帧时钟？**

自定义宿主必须让 Recomposer 的帧等待与平台帧时钟相连，并为 Composition 设定明确的销毁生命周期。否则状态变化可能无法按帧调度，或 Composition 在宿主销毁后仍存活。

1. **帧时钟**：提供 MonotonicFrameClock，使 withFrameNanos 等等待者由宿主的帧回调恢复，重组能与帧更新节奏协调。
2. **重组职责**：Recomposer 处理 invalidation、recomposition 与 applyChanges。它不替代 ViewRootImpl 的窗口测量、布局、绘制和 HWUI 提交。
3. **生命周期**：Composition 离开窗口或宿主生命周期结束时应 dispose。选择 detach 或 ViewTreeLifecycleOwner 销毁取决于宿主是否会复用。

**Q7: [learning] 普通 Compose 页面有自己的渲染引擎吗？**

Compose 有独立 UI runtime 与节点系统，但常规 Android 硬件加速窗口仍由 HWUI 完成图形渲染和提交。AndroidUiFrameClock 的 Choreographer 回调负责恢复帧等待者，ViewRootImpl 的 traversal 才驱动窗口布局、绘制和 HWUI 提交。

1. **AndroidUiFrameClock**：为 withFrameNanos 等待者注册帧回调，恢复 Recomposer 执行 recomposition 与 applyChanges。
2. **ViewRootImpl traversal**：运行窗口 measure、layout、draw。AndroidComposeView 在对应 View 回调中完成 Compose 布局绘制。
3. **图形提交**：ThreadedRenderer/RenderThread、BLAST BufferQueue、SurfaceFlinger 与 HWC 负责后续绘制提交和合成，Compose runtime 不独立替代这条 Android 图形链路。
4. **空闲调度**：Compose 1.11.4 的 AndroidUiFrameClock 回调不会在 doFrame 内永久自我重挂。是否继续申请帧取决于新的 withFrameNanos 等待者。因此不能把它当作持续空转的帧循环估算功耗。

**Q8: [learning] View 迁移到 Compose 要检查哪些边界？**

1. **主题映射**：View 主题属性与 Material 主题并非一一对应。逐屏核对颜色、字号和组件默认值。
2. **状态寿命**：remember 只跨重组。需要跨 Activity 重建恢复的少量 UI 状态用 rememberSaveable，业务状态由合适的状态持有层恢复。
3. **回调生命周期**：View 绘制/可见性回调与 composable 生命周期不一一对应。依赖 OnDrawListener 等代码需要按 Compose 的状态和 Effect 模型重设计。
4. **返回与焦点**：在 Compose 中明确处理返回行为（如 BackHandler）和键盘焦点顺序，不能假设旧 View 的 onBackPressed 或焦点遍历规则会自动迁移。
5. **互操作边界**：AndroidView 内的 View 应接收 Compose 状态并通过事件回调上报用户动作，避免两边各自持有真值形成更新环。
