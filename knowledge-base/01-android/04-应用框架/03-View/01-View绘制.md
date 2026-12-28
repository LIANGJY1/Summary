# 第 11 章　View绘制

[上一章](../02-消息与线程/04-远程调用与状态同步.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-SurfaceView与TextureView.md)

> 本册按 View 树的创建、测量、布局、失效、绘制与动画组织，覆盖自定义控件和 Surface 宿主契约。平台机制以 AAOS 13（Android 13）源码为基准，AndroidX 行为按题内标注的版本理解。帧调度与图形管线见 [渲染管线与 VSync 调度](../../06-图形与多媒体/01-图形渲染/01-VSync.md)，持续绘制与图形效果见 [应用绘制与图形效果](../../06-图形与多媒体/01-图形渲染/04-绘制与特效.md)，布局与绘制的量化验证见 [界面渲染与交互响应](../../08-性能与诊断/02-应用性能/03-界面响应.md)。

## 第1节　视图创建与加载

**Q1: [learning] Android View 与 ViewGroup 分别表示什么？**

View 是界面树中可参与测量、布局、绘制和输入处理的基础节点。ViewGroup 是 View 的容器子类，除自身视图职责外还负责组织子 View 的测量、布局和事件分发。

1. **View**：按钮、文本和自定义绘制控件通常是叶节点，但是否可滚动、聚焦或响应点击，取决于具体实现与状态。
2. **ViewGroup**：线性布局等容器持有子节点，并决定它们的测量约束、位置和输入事件如何向下分发。ViewGroup 也可以绘制自身内容。

因此，不能只凭“它是一个 View”推断控件支持某种交互或容器行为。

**Q2: [learning] View 首次绘制为何要先测量和布局？**

三趟遍历分别解决尺寸、位置和像素内容。layout 依赖 measure 的结果，draw 又依赖已经确定的几何信息，因此正常首次呈现按 measure → layout → draw 进行。

1. **measure（测量）**：父容器把 `MeasureSpec` 约束逐层传给子 View。每个 View 计算并保存自己的测量宽高，ViewGroup 也据子 View 结果确定自身尺寸。
2. **layout（布局）**：父容器根据测量结果确定子 View 的 `left`、`top`、`right`、`bottom`，递归安排整棵树的位置。
3. **draw（绘制）**：框架根据最终尺寸和位置生成 View 内容，并递归绘制子树。

窗口首次遍历时，ViewRootImpl 依次执行 performMeasure、performLayout 和 performDraw。measure 还可能因父子尺寸协商而重复，但布局必须使用最终测量结果。具体实现可在 View.java 与 ViewRootImpl.java 核对。

**Q3: [learning] LayoutInflater 如何从 XML 创建 View 树？**

LayoutInflater 是布局填充器，把 XML 布局实例化为 View 对象，setContentView 内部就经它加载布局。它用 pull 解析逐标签创建 View，反射构造实例并递归挂载子视图（以下按本地 AAOS13 的 LayoutInflater 核对）：

1. **取得实例**：LayoutInflater.from(context) 封装 getSystemService(LAYOUT_INFLATER_SERVICE)，实际类型是 PhoneLayoutInflater，由 SystemServiceRegistry 的 CachedServiceFetcher 按 Context 缓存创建。Activity 经 ContextThemeWrapper 用 cloneInContext 克隆一份绑定自身主题的 inflater，因此同一 Activity 多次 from 拿到同一实例，不同 Context 拿到不同实例。
2. **inflate 参数语义**：inflate(resource, root) 等价于 inflate(resource, root, root != null)。root 是父布局，attachToRoot 决定是否立即把加载结果加入 root。root 为 null 时 attachToRoot 无意义，返回加载出的根 View；root 非 null 且 attachToRoot 为 true 时 addView 到 root 并返回 root；attachToRoot 为 false 时只把 root 生成的 layout 属性设给根 View（供日后 addView 生效），返回该根 View。
3. **创建单个 View**：createViewFromTag 取标签名（名为 view 时改读 class 属性），按需包 ContextThemeWrapper 应用 android:theme，再经 tryCreateView 依次问 Factory2、Factory、mPrivateFactory 钩子——这些钩子允许在 XML 转 View 时插入自定义创建逻辑（如换肤、控件替换），未命中才走 createView 反射。
4. **反射与缓存**：createView 用 Class.forName 加载类、getConstructor(Context, AttributeSet) 取构造器并 newInstance 创建实例；构造器缓存在进程级 sConstructorMap，避免重复反射。不含点号的标签名会补 android.view. 前缀。
5. **递归挂载**：rInflate 按 parser 深度递归遍历子标签，逐个 createViewFromTag 创建并 addView 到父布局，完成后回调 onFinishInflate；merge、include、requestFocus、tag 等特殊标签走各自的解析分支。

**Q4: [learning] ViewStub、merge 和 include 怎么选？**

`ViewStub` 延迟创建低频子树，`<merge>` 消除组合 View 或被 include 布局里的多余根容器，`<include>` 只复用 XML 结构。典型误用是反复对同一个 ViewStub 调 inflate、给 `<merge>` 传 null root 或 `attachToRoot=false`（直接抛 `InflateException`）、指望 `<include>` 减少 inflate 成本。机制与边界（AAOS 13 的 `ViewStub.java` 与 `LayoutInflater.java` 已核对）：

1. **ViewStub**：首次 `inflate()` 经 `replaceSelfWithView()` 把自己从父容器移除并插入真实 View，stub 随即不存在，不能二次 inflate。应缓存替换后的 View，后续切换只改 `visibility`，引用放在 Fragment 字段时要在 `onDestroyView()` 清空。首次显示发生在调用点同步执行，不要放进动画关键帧。
2. **merge**：没有可独立返回的根节点，`LayoutInflater` 要求 root 非空且 `attachToRoot=true`，否则抛 `InflateException`（AAOS 13 源码原样报错），因此不适用于先构建、稍后 attach 的预加载方案。
3. **include**：走 `parseInclude()` 仍要解析资源并创建 View，只是工程复用。降层级需要配合 `<merge>`，是否有收益取决于运行时少创建、少测量了什么。

**Q5: [learning] AsyncLayoutInflater 在哪些条件下会回退到主线程？**

`AsyncLayoutInflater` 只把满足后台构造条件的布局工作移出 UI 线程。不满足条件时会回退到 UI 线程，因此 trace 里仍可能出现完整 inflate。

一次 inflate 包括编译后 binary XML 解析、include/merge/theme 标签处理，经 `Factory2 → Factory → private factory` 链构造 View，以及递归建立子树和 LayoutParams。构造器缓存只省类查找，省不掉 `Constructor.newInstance()`、style、字体、Drawable、自定义初始化或冷启动类加载。

1. **后台线程前提**：父容器的 `generateLayoutParams(AttributeSet)` 必须线程安全，被创建 View 的构造函数不能创建 Handler 或调用 `Looper.myLooper()`。
2. **默认不支持的布局**：AndroidX AsyncLayoutInflater 1.1.0 默认不支持 `LayoutInflater.Factory`/`Factory2` 和含 Fragment 的布局。AppCompat 场景可用 `AsyncAppCompatFactory` 等对应工厂。
3. **回调线程**：默认回调在 UI 线程执行，返回的 View 还未加入 parent，须在回调中 `addView()`。1.1.0 起的 callback executor 重载可改变回调线程。若回调不在 UI 线程，操作 View 前必须切回 UI 线程。
4. **验收**：对比冷启动与预热后的 trace，使用后 UI 线程应只剩短的 addView/bind 工作。仍出现完整 inflate 表示回退。同时记录预创建未命中率和取消数，避免用额外 CPU、内存换取很少命中。数据绑定、图片解码和网络请求不属于该 API 自动转移的工作。

## 第2节　测量与布局

**Q6: [learning] MeasureSpec 如何约束自定义 View 尺寸？**

`MeasureSpec` 把模式和尺寸打包在一个整数中，父容器用它约束子 View 的尺寸。自定义 View 要按 mode 计算期望大小，并最终调用 `setMeasuredDimension()`。

1. `EXACTLY`：父容器要求使用给定尺寸，子 View 应按该尺寸测量。
2. `AT_MOST`：给定尺寸是上限，子 View 可按内容需要取更小尺寸，但不能超出上限。
3. `UNSPECIFIED`：父容器不提供该轴上的尺寸上限，子 View 根据内容决定期望尺寸。
4. **收敛结果**：`resolveSizeAndState()` 按模式把期望尺寸收敛到合法结果。`childMeasuredState` 可把 `MEASURED_STATE_TOO_SMALL` 等状态向父容器汇报，让父容器知道子 View 被约束压缩。

如果自定义 View 不调用 `setMeasuredDimension()`，测量结果仍是初始值，常见表现是尺寸为 0 而没有异常。View.java 中可核对 `resolveSizeAndState()` 与测量状态传播。

**Q7: [learning] 可滚动 ViewGroup 内容很长却自身尺寸异常，父尺寸与子尺寸应怎样分别计算？**

ViewGroup 自身尺寸受父容器约束，滚动内容尺寸则由子 View 的测量结果决定，两者不能简单设为同一个值。自定义滚动容器必须分别处理滚动轴和交叉轴的测量规则。

1. **读取父约束**：先根据父容器给 ViewGroup 的 `EXACTLY`、`AT_MOST` 或 `UNSPECIFIED` 约束计算自身可视区域尺寸。
2. **测量滚动内容**：在滚动轴上，容器可按内容高度或宽度测量子 View，再把自身视口尺寸限制在父容器允许的范围内。具体子级 MeasureSpec 取决于容器实现，不能假设所有可滚动 ViewGroup 都使用同一种无界测量。
3. **保持轴间约束**：交叉轴通常仍受父级上限约束，避免内容宽度或高度把视口无限撑大。

在 `onMeasure()` 中应先明确自身视口尺寸和内容尺寸各自的规则，再为子 View 构造 MeasureSpec。多屏之间宽度差异可能让相同内容落入不同约束区间。测量顺序或轴选择错误会使问题只在部分屏幕出现。

**Q8: [learning] 自定义 ViewGroup 的子 View 已创建为何不可见？**

框架调用父 View 的 `layout()` 写入它自己的边界，随后回调 `onLayout()`。自定义 ViewGroup 在 `onLayout()` 中计算并调用每个子 View 的 `layout()`，使子节点取得最终位置。

1. **框架负责父级边界**：`View.layout()` 更新当前 View 的 `mLeft`、`mTop`、`mRight`、`mBottom`，再把布局工作交给 `onLayout()`。
2. **ViewGroup 负责子级位置**：在 `onLayout()` 中依据子 View 的测量尺寸和容器规则，调用子节点的 `layout(left, top, right, bottom)`。
3. **普通 View 的实现**：View 没有子节点，因此基类 `onLayout()` 为空实现。

自定义 ViewGroup 忘记对子 View 调用 `layout()` 时，子 View 虽然已创建并测量，却没有可显示的布局位置。直接改 `left/top` 而不走 `layout()` 也会使内部几何状态与绘制位置不一致。View.java 可核对调用链。

**Q9: [learning] 自定义 View 何时不能复用上次测量结果？**

自定义尺寸缓存必须覆盖宽、高两个 `MeasureSpec` 以及所有会改变期望尺寸的输入。只比宽度会在高度约束、内边距或内容改变后复用错误结果。`onLayout(changed)` 中的 `changed` 只表示当前 View 自身边界变化。它不能代表子 View 的尺寸、可见性、外边距或业务顺序未变。

1. **缓存输入**：除两个 MeasureSpec 外，还要纳入内容版本、内边距、字体、布局方向和子 View 可见性等可能改变几何结果的输入。
2. **框架边界**：AAOS 13 的 `View.measure()` 使用宽、高 spec 和强制布局标记参与缓存判定。spec 未变且满足特定 `EXACTLY` 条件时可提前返回。自定义缓存不能绕过 `setMeasuredDimension()` 或破坏父容器约束。
3. **缓存用途**：只缓存纯计算得到的几何结果。数据、字体或地区设置改变尺寸时递增内容版本并调用 `requestLayout()`。只改颜色则无需使尺寸缓存失效。

下面是示意伪代码，缓存写回和辅助方法实现已省略，不能直接复制编译：

```java
if (widthSpec != mLastWidthSpec || heightSpec != mLastHeightSpec
        || mContentVersion != mLastContentVersion || paddingChanged()) {
    computeGeometry(widthSpec, heightSpec);   // 只做 CPU 计算
    // ... 记录本次参与计算的完整输入
}
setMeasuredDimension(resolveSizeAndState(mDesiredWidth, widthSpec, 0),
        resolveSizeAndState(mDesiredHeight, heightSpec, 0));
```

只比较宽度 spec 会让 padding 改变后仍复用旧高度。`onLayout()` 应读取与完整输入绑定的坐标缓存，不要在摆放阶段再次调用 `requestLayout()`。同一帧发生多轮测量时应查调用栈，常见原因包括 `onLayout()` 触发布局请求、父子约束互相依赖和 `wrap_content` 协商。

**Q10: [learning] 读取 View 尺寸该用 post 还是 doOnPreDraw？**

`post()` 只是把任务安排到 View 关联的消息队列，不承诺 View 已完成 layout。`doOnPreDraw` 在一次绘制前回调，适合读取已经计算好的布局尺寸，但也不代表像素已显示。

1. View 尚未 attach 时调用 `post()`：View 会先把任务保存在 `HandlerActionQueue`，attach 后再交给 Handler，因此通常不会丢失任务。
2. **读取首次布局尺寸**：用 `doOnPreDraw` 或 `OneShotPreDrawListener` 等待 layout 结束后的绘制前时点。回调可移除或只执行一次，避免每帧重复读取。
3. **只是延后任务**：可用 `post()`，但不要把它当作“layout 已完成”或“跨过一帧”的稳定契约。
4. **等待异步数据**：监听数据就绪事件，再更新界面。不要用反复 `post()` 轮询替代数据状态通知。

`View.java` 中 `post()` 与 HandlerActionQueue 的处理可用于核对 attach 前后的排队行为。

## 第3节　布局请求与帧调度

**Q11: [learning] requestLayout 和 invalidate 怎么选？**

布局几何可能变化时请求重新布局，绘制内容变化时标记需要重绘。两种变化同时发生时，应根据自定义 View 的实现分别发出所需请求。

1. **尺寸或位置变化**：增删子 View、间距变化、文本换行、`setPadding()` 等可能改变测量或布局结果的变化调用 `requestLayout()`。
2. **只改绘制内容**：颜色、背景、文字数据或位图替换而不改变几何时调用 `invalidate()`。
3. **只改 Outline**：阴影或裁剪轮廓变化调用 `invalidateOutline()`。Outline 是单独维护的几何状态，普通内容 `invalidate()` 不保证让系统重新计算它。
4. **两类都变**：同时确保重新测量/布局和内容重绘。`requestLayout()` 会排队请求遍历，但不保证每一种自定义实现都因而调用 `onDraw()`。

只 `invalidate()` 而尺寸已变，可能仍按旧几何绘制。只 `requestLayout()` 而绘制数据变了，也可能留下旧内容。View.java 可核对这三个入口的失效路径。

**Q12: [learning] requestLayout 如何合并遍历请求？**

requestLayout 经 ViewRootImpl.scheduleTraversals 把遍历投递给 Choreographer：先插同步屏障阻塞同步消息，再 post CALLBACK_TRAVERSAL 回调绑定 VSYNC，因此绘制是异步的、在下一个 VSYNC 帧执行。尚未执行的 traversal 只保留一次，重复请求被合并。布局中再次请求可能补跑一轮，同帧补轮再请求则延后。

1. **请求传播**：`View.requestLayout()` 清空本节点 `mMeasureCache`，设置 `PFLAG_FORCE_LAYOUT` 与 `PFLAG_INVALIDATED`。只有父节点尚未请求布局时，才继续沿父链传播。
2. **调度入口**：ViewRootImpl.requestLayout 置 `mLayoutRequested` 后调 `scheduleTraversals()`；后者在 `mTraversalScheduled` 为假时置位、`postSyncBarrier()` 插同步屏障、`mChoreographer.postCallback(CALLBACK_TRAVERSAL, mTraversalRunnable, null)` 注册帧回调，并 `notifyRendererOfFramePending()` 通知渲染线程、`pokeDrawLockIfNeeded()` 申请绘制锁。
3. **异步与优先**：同步屏障让异步的帧回调消息优先于普通同步消息；但屏障不中断正在执行的同步任务，故 doFrame 仍可能晚于 VSYNC 时刻。setView 中 requestLayout 写在 addToDisplayAsUser 之前，实际遍历却因 VSYNC 调度在窗口添加完成后执行。
4. **合并调度**：已排程但未执行的 traversal 只保留一次，因此此前的重复请求会合并，一次调用不等于一帧一轮完整测量布局。
5. **布局中再次请求**：布局阶段的请求由 `requestLayoutDuringLayout()` 记录，并在本轮收尾统一补跑一轮 measure/layout。补轮处理期间再次请求会 post 到下一帧，避免无限递归。同帧最多两轮。
6. **遍历与收尾**：VSYNC 到来后 TraversalRunnable 经 doTraversal 移除同步屏障并调 `performTraversals()`，按窗口与 View 树状态决定是否执行 measure、layout 和 draw，三阶段不是每帧固定全部运行。
7. **性能判定**：看 trace 中 `measure`/`layout` 切片次数与时长，不能用 `requestLayout()` 调用次数代替遍历次数。AAOS 13 的 `FrameMetrics.LAYOUT_MEASURE_DURATION` 汇总本帧标记需要更新的布局工作。`onLayout()` 再次请求布局是多轮遍历的常见来源，应先检查调用栈。

**Q13: [learning] Choreographer 怎样按线程创建，回调类型有哪些？**

Choreographer 是线程单例的帧调度器，经 ThreadLocal 按 Looper 创建，ViewRootImpl 构造时 getInstance 取本线程实例。它把一帧的工作分成五类回调队列，按 INPUT、ANIMATION、INSETS_ANIMATION、TRAVERSAL、COMMIT 的固定顺序执行，View 的 measure/layout/draw 落在 TRAVERSAL 类。

1. **线程单例**：sThreadInstance 是 ThreadLocal，initialValue 取 Looper.myLooper()，为 null 抛 IllegalStateException，故无 Looper 的线程不能用 Choreographer。
2. **构造参数**：new Choreographer(looper, VSYNC_SOURCE_APP)，应用侧以 app VSYNC 为节拍；若 looper 是主 Looper 还记入 mMainInstance。
3. **五类回调**：CALLBACK_INPUT = 0 输入、CALLBACK_ANIMATION = 1 动画、CALLBACK_INSETS_ANIMATION = 2 Insets 动画、CALLBACK_TRAVERSAL = 3 遍历、CALLBACK_COMMIT = 4 提交；编号即执行顺序，输入最先、遍历在动画之后。
4. **每线程独立节拍**：同一进程多个 UI 线程各有自己的 Choreographer 与 VSYNC 申请，互不共享队列；判断调度单位是 Looper/线程而非进程。

依据：Android 13 的 Choreographer.sThreadInstance/构造与回调类型常量、ViewRootImpl 构造。

**Q14: [learning] VSYNC 回调怎样注册？**

postCallback 把回调按类型存入 CallbackQueue，无延迟时经 scheduleFrameLocked → scheduleVsyncLocked → DisplayEventReceiver.scheduleVsync → nativeScheduleVsync 向系统申请一次 VSYNC。mFrameScheduled 标志保证一帧内多次 post 只申请一次 VSYNC，信号到来后经 onVsync 回收。

1. **入队**：postCallbackDelayedInternal 以 dueTime = now + delay 把 dueTime、action、token 封装成 CallbackRecord 挂到 mCallbackQueues[callbackType] 链表。
2. **立即与延迟**：dueTime <= now 直接 scheduleFrameLocked；否则发异步 MSG_DO_SCHEDULE_CALLBACK 消息到 dueTime 再调度，异步消息可穿过同步屏障。
3. **单帧单申请**：scheduleFrameLocked 检查 mFrameScheduled，已排程则返回；USE_VSYNC 开启时在本线程直接 scheduleVsyncLocked，跨线程则发异步 MSG_DO_SCHEDULE_VSYNC 回归属线程。
4. **native 申请**：scheduleVsyncLocked 调 mDisplayEventReceiver.scheduleVsync → nativeScheduleVsync(mReceiverPtr)；receiver 构造时 nativeInit 已建立 IDisplayEventConnection 监听连接。
5. **一次性语义**：每次 scheduleVsync 只申请下一个 VSYNC 脉冲，不是持续订阅；帧执行完清 mFrameScheduled，下次有回调再重新申请。

依据：Android 13 的 Choreographer.postCallback/postCallbackDelayedInternal/scheduleFrameLocked/scheduleVsyncLocked 与 DisplayEventReceiver.scheduleVsync/nativeInit。

**Q15: [learning] VSYNC 信号到来后怎样执行到 performTraversals？**

onVsync 不直接绘制，而是把时间戳记下来并发一条异步消息到 Choreographer 的 Looper。消息执行 run 调 doFrame，doFrame 做抖动与掉帧回归后按类型 doCallbacks，TRAVERSAL 队列里的 TraversalRunnable 经 doTraversal 移除同步屏障并调 performTraversals，完成一次测量布局绘制。

1. **onVsync 转消息**：FrameDisplayEventReceiver.onVsync 记录 timestampNanos、frame 与 VsyncEventData，Message.obtain(mHandler, this) 设异步后 sendMessageAtTime；若已有 pending vsync 只告警不重复。
2. **run 调 doFrame**：消息出队执行 run 清 mHavePendingVsync 并 doFrame；MessageQueue 前面若有耗时同步任务，doFrame 仍会晚于 VSYNC 时刻。
3. **抖动回归**：doFrame 算 jitterNanos = startNanos - frameTimeNanos，超过一帧间隔时按间隔取模重对齐 frameTime 并计 skippedFrames，达到阈值打印 Skipped N frames；时间回退则重新 scheduleVsync 等下一帧。
4. **按类型执行**：doCallbacks 依次处理 INPUT、ANIMATION、INSETS_ANIMATION、TRAVERSAL、COMMIT，extractDueCallbacksLocked 取出到期 CallbackRecord 链表逐个 run 后回收。
5. **回调分发**：CallbackRecord.run 按 token 区分 FrameCallback.doFrame、VsyncCallback.onVsync 与普通 Runnable.run；TraversalRunnable 属普通 Runnable。
6. **进入遍历**：TraversalRunnable.run → doTraversal 清 mTraversalScheduled、removeSyncBarrier(mTraversalBarrier) 移除同步屏障，再 performTraversals 执行窗口同步与 measure/layout/draw。

依据：Android 13 的 Choreographer.FrameDisplayEventReceiver.onVsync/run、doFrame、doCallbacks、CallbackRecord.run 与 ViewRootImpl.TraversalRunnable/doTraversal。

## 第4节　重绘、裁剪与图层

**Q16: [learning] 硬件加速后修改绘制数据却仍显示旧内容，为什么必须显式 invalidate()？**

硬件加速下，系统把 View 的绘制命令记录为 display list。未被标记为脏的 View 可重用旧 display list，因此修改外部数据本身不会通知框架重新录制。

1. **软件绘制**：系统会重画与脏区相交的 View。即使某些 View 没显式标脏，也可能因为区域重叠而被重新绘制，掩盖遗漏失效通知的问题。
2. **硬件加速**：未失效 View 可重放之前记录的 display list。自定义 View 的绘制数据变化时，若没有 `invalidate()`，屏幕内容可能保持旧状态。
3. **属性 setter 与外部数据**：View 自带属性 setter 通常会主动请求失效。若 View 绘制一个外部可观察对象而该变化没有触发 View 失效，调用方必须通知 View 重绘。

这解释了为什么对象数据已更新、界面却仍显示旧内容。该模型与软件/硬件绘制差异可对照 Android 官方硬件加速文档。

**Q17: [learning] 只 invalidate() 一个小 View 却感觉整块区域重绘，脏区实际如何传播？**

脏区先沿 View 父链转换到祖先坐标系，最后由 ViewRootImpl 汇总到窗口。实际重绘范围取决于软件绘制或硬件加速路径，不应把“局部 invalidate”理解为只重画脏矩形内的几条像素。

1. **脏区传播**：`invalidate()` 把失效区域向父容器传播，并逐层转换坐标，最终进入 `ViewRootImpl.invalidateChild()` 的窗口遍历。
2. **软件绘制**：系统会重画与脏区相交的 View，因此视觉上可能像一整块区域都重绘。
3. **硬件加速**：系统可以只重录被标记 View 的 display list，并重放其他已记录内容。被标记 View 的绘制命令仍按整个 View 录制，不是只生成脏矩形内的命令。
4. **性能含义**：局部失效可避免不相交兄弟 View 的重录或重放，但不消除被标记 View 自身的录制成本。频繁变化的大 View 可考虑拆分独立子 View，或在适合时用合成变换代替重复重绘。

“局部 invalidate 省不了多少”是经验判断而非普遍结论，需通过 trace 确认具体路径与瓶颈。

**Q18: [learning] 动画为何改变兄弟 View 的绘制顺序？**

子 View 的绘制顺序由 ViewGroup 的子节点顺序、Z 值和自定义绘制规则共同决定，动画本身不会普遍自动改变 `dispatchDraw()` 的遍历顺序。遇到遮挡变化时应先查层级和 Z，而不是只归因于动画。

1. **常规顺序**：父 View 先绘制自身背景，再按 ViewGroup 的子节点绘制顺序绘制子节点。
2. **自定义顺序**：调用 `setChildrenDrawingOrderEnabled(true)` 启用自定义顺序，并实现 `getChildDrawingOrder()` 返回每次绘制应使用的子节点索引。未启用时使用 ViewGroup 的常规子节点顺序。
3. **Z 顺序**：`elevation`、`translationZ` 等影响子 View 的前后层级。动画改变这些属性时，视觉遮挡也会变化。
4. **定位动态变化**：检查动画是否修改 Z/translationZ、父容器是否启用自定义顺序，以及运行期间是否新增或移除了子 View。`dispatchDraw()` 的行为需按具体父容器和 API 实现核对。

**Q19: [learning] clipChildren 和 clipToPadding 如何影响越界绘制？**

`clipChildren` 控制子 View 是否可绘制到父容器边界之外，`clipToPadding` 控制绘制是否被父容器 padding 区域裁剪。两者解决的是不同边界。

1. **越过父容器边界**：将相关父容器的 `clipChildren` 设为 `false`。若祖先 ViewGroup 仍裁剪子区域，需逐层检查祖先设置。
2. **绘制进 padding 区域**：将对应父容器的 `clipToPadding` 设为 `false`。
3. **默认与代价**：两者通常默认为 `true`。关闭裁剪会扩大需要绘制的区域，也可能影响滚动边缘效果和绘制开销。

只按实际需要关闭对应边界，不能把 `clipChildren` 与 `clipToPadding` 当成同一个开关。

先让子元素分别越过内容区与父容器外框，再逐层检查祖先裁剪。父容器允许绘制到外部，也不会自动扩大子元素的触摸命中区域。

**Q20: [learning] 自定义 View 滚动时持续掉帧，onDraw() 中分配对象会造成什么开销？**

`onDraw()` 是高频路径，反复创建绘制对象和临时数据会增加分配成本与堆水位。堆压力上升可能触发 GC。ART 并发 GC 的主要工作可与应用并行。启动和收尾仍可能出现停顿，足以挤占当帧预算。60 Hz 显示下单帧总预算约 16.7 ms，实际留给应用绘制的时间更少。

1. **确认相关性**：用 Memory Profiler allocation tracking 或 Perfetto 内存轨检查分配热点，再和掉帧时间对齐。同时确认主线程绘制耗时与 GC 停顿是否重合。
2. **预分配复用**：在构造或尺寸变化回调中创建 `Paint`、`Path`、`Rect` 等对象，在绘制中更新对象属性而非每帧替换。
3. **移出无关计算**：把与帧率无关的换算和字符串拼接移到数据变化时，只让绘制路径消费准备好的结果。
4. **缓存静态内容**：不常变化的复杂图形可按实测考虑 Bitmap 缓存或硬件图层，核算显存、上传和失效重建成本。

ART 可能优化某些未逃逸小对象，但不能假设热绘制路径的分配一定被消除。Android 性能指南也建议减少绘制回调中的分配。

**Q21: [learning] 旋转、透明度或阴影动画卡顿，View 的三种 Layer 类型如何取舍？**

Layer 类型决定 View 绘制结果是否进入离屏缓存，选择依据是动画是否能复用该内容以及额外纹理成本是否低于重复录制成本。默认值是 `LAYER_TYPE_NONE`。

1. `LAYER_TYPE_NONE`：默认值。不为该 View 单独建立离屏 layer，绘制命令进入窗口绘制流程，适合内容变化频繁或没有合成复用收益的 View。
2. `LAYER_TYPE_HARDWARE`：在硬件加速下把 View 内容缓存为 GPU layer，适合内容基本不变而 alpha、rotation、圆角与阴影等效果频繁变化的场景。View 内容失效或尺寸变化时仍需重建，且会占用 GPU 内存与上传带宽。
3. `LAYER_TYPE_SOFTWARE`：以软件方式绘制到离屏内容，适用于硬件路径无法正确表达的效果或兼容场景，例如某些路径裁剪需按目标 API 验证。CPU 绘制可能变慢，且硬件加速窗口仍要把结果合成到最终帧。

先从 trace 确认瓶颈在 display list 录制、RenderThread、GPU 还是合成，再决定是否建 layer。凭感觉加硬件层可能把 CPU 开销转成显存和上传开销。

**Q22: [learning] View 的图层类型如何影响绘制与缓存？**

三者作用于不同对象：View layer 控制 View 子树缓存方式，`Canvas.saveLayer()` 则要求当前 Canvas 创建离屏绘制目标。软件 View layer 生成的像素会合入宿主窗口缓冲区，因此 SurfaceFlinger 不会把它视为独立 layer。

1. `LAYER_TYPE_SOFTWARE`：将该 View 子树先栅格化为应用侧软件 Bitmap。AAOS 13 的 `View.buildLayer()` software 分支会调用 `buildDrawingCache(true)`。
2. `LAYER_TYPE_HARDWARE`：在硬件加速下为 View 子树建立 GPU 中间层。硬件加速关闭时会退化为 software layer 行为。
3. `Canvas.saveLayer()`：按当前 Canvas 创建离屏绘制区域。软件 Canvas 使用 CPU 像素存储，硬件 Canvas 使用 GPU render target，因此不能只凭 API 名推断实现路径。
4. **硬件加速查询**：Canvas 的 `isHardwareAccelerated()` 回答当前 Canvas 是否硬件加速。View 的同名方法回答所在窗口是否启用硬件加速。窗口启用硬件加速不保证任意 Canvas 都是硬件 Canvas。
5. **SurfaceFlinger 可见边界**：software layer Bitmap 与其他 View 内容合入宿主窗口 buffer，宿主 HWUI 帧再采样它。SurfaceFlinger 看到的是 App Window，不会看到一个独立 software View layer。
6. **成本与用途**：software layer 涉及 CPU 栅格化以及上传/采样成本。缓存可复用，频繁 invalidate 或尺寸变化则可能重复生成。把它当兼容或滤镜手段，不要当通用性能开关。trace 中应识别 CPU Bitmap 栅格化与宿主 HWUI 帧的组合，不依赖固定 slice 名。

## 第5节　属性动画与布局变化

**Q23: [learning] Android View 动画、帧动画和属性动画分别改变什么？**

三类动画的区别在于被驱动的对象不同：帧动画切换图像资源，View 动画改变绘制变换，属性动画按时间更新对象属性。属性动画框架从 API 11 起提供。

1. **View 动画**：对 View 的绘制结果做平移、缩放、旋转或透明度变换。它不一定改变布局位置或触摸命中区域。
2. **帧动画**：按顺序播放一组 Drawable，适合表现预先制作好的图像序列。
3. **属性动画**：逐帧计算属性值并写回目标对象，适用于需要真实属性变化或非 View 对象的场景。它更通用，但每帧属性更新仍有渲染成本。

只改外观可用 View 动画，需要图像序列用帧动画，需要属性值随时间变化用属性动画。

**Q24: [learning] 移动 View 时如何选择属性动画接口？**

两者都属于属性动画。`ViewPropertyAnimator` 面向单个 View 的常见属性，调用更简洁。`ObjectAnimator` 可对任意对象的属性执行动画，控制能力更通用。

1. `ViewPropertyAnimator`：通过 `View.animate()` 对 View 的 alpha、translation、rotation 等属性开动画，适合简洁调用和同时驱动多个 View 属性。它从 API 12 起提供。多个属性一起动画时可合并失效请求，减少重复 invalidation。
2. `ObjectAnimator`：指定目标对象和属性，通过属性读取/写入驱动值变化，适合非 View 对象或需要对通用属性建动画的场景。属性动画框架从 API 11 起提供。复杂动画还要配置时长、插值器及必要的 evaluator。
3. **帧调度**：AnimationHandler 根据帧回调推进当前值，Android 实现将其接入 Choreographer 帧节奏。若应用错过帧截止时间，动画会跳过显示帧，不会自动延长该帧的显示时间。帧调度细节见 [渲染管线与 VSync 调度](../../06-图形与多媒体/01-图形渲染/01-VSync.md)。
4. **动画时长缩放**：`Settings.Global.ANIMATOR_DURATION_SCALE` 是 API 17 起提供的 Animator 动画时长倍率，会同时影响 start delay 与 duration。默认值为 `1.0`，`0.0` 会让动画立即结束。它是系统全局设置，不是逐 Activity 默认值。调试时确认目标系统当前设置，不能把动画被立即结束误判为绘制性能问题。

**Q25: [learning] 布局变化时如何为子 View 选择过渡动画？**

要动画化布局边界变化，使用 `TransitionManager.beginDelayedTransition()` 配合 `ChangeBounds` 等 Transition。`android:layoutAnimation` 用于对子 View 的进场施加动画，不负责插值已有 View 的尺寸变化。

1. `LayoutAnimation`：对子 View 按容器配置的动画和延迟播放进场效果，适合列表或容器中子项出现时的视觉过渡。
2. `TransitionManager`：先记录起始状态，代码修改布局属性并触发布局后，再捕获结束状态，由 Transition 对差异做动画。
3. `ChangeBounds`：根据 View 的起止 bounds 过渡位置与尺寸。测量和布局会先计算新状态，动画阶段展示其间的过渡，不是每帧重新测量整棵树。

列表新增项目需要平滑改变容器高度时，使用包含 `ChangeBounds` 的 delayed transition。不要用 `layoutAnimation` 代替布局边界过渡。

**Q26: [learning] 自定义 View 为何没有收到状态保存回调？**

View 层级状态按 View ID 保存。没有稳定 ID 的 View 通常不会进入层级状态保存/恢复映射，因此自定义状态保存回调可能不被调用。

1. **启用层级保存**：为需要恢复状态的 View 设置稳定且唯一的资源 ID，并确保没有关闭自动保存。
2. **保存自定义字段**：定义 `View.BaseSavedState` 子类，在 `onSaveInstanceState()` 中先调用父类实现，再把自定义字段写入保存对象。
3. **恢复自定义字段**：在 `onRestoreInstanceState(Parcelable)` 中识别自定义状态并恢复字段。普通父状态交还父类处理。
4. **关闭行为**：`setSaveEnabled(false)` 会关闭该 View 的自动状态保存。父容器需透传保存/恢复调用，ViewGroup 默认会递归处理子节点。

View.java 的 `mID != NO_ID` 判断说明无 ID View 不进入相应状态保存流程。

## 第6节　状态、标签与测量开销

**Q27: [learning] View 的两种 setTag 怎样工作，keyed tag 为什么必须用资源 ID？**

Tag 是依附在 View 树节点上的“便签”，允许不继承、不修改原生 View 就把业务数据绑定到实例上。无键 setTag(Object) 只是一个 Object 引用，追求极致轻量。带键 setTag(int, Object) 用懒加载的 SparseArray 支持多方各挂各的数据，键被强制要求是资源 ID。

1. **单对象绑定**：源码里 `mTag = tag` 一句赋值，不引入 HashMap/List 包装。大多数 View 不需要 Tag 或只挂一个，成百上千节点的 View 树里这种极简设计省掉大量集合初始化开销与内存。
2. **多键值绑定**：埋点 SDK、换肤框架、业务层都要往同一 View 挂数据，共用无键 Tag 会互相覆盖，所以提供带键机制，存入 `mKeyedTags`。
3. **合法性校验**：`if ((key >>> 24) < 2) throw IllegalArgumentException`——右移 24 位只留最高 8 位（Package ID），强制开发者用 R.id 资源 ID 作键。资源 ID 是 32 位整数：高 8 位 Package ID（0x7f 应用资源、0x01 框架资源）、中 8 位 Type ID、低 16 位 Entry ID。硬编码 1、2 作键在 Android 4.0+ 直接崩溃。
4. **懒加载**：mKeyedTags 默认 null，首次带键 setTag 才 new SparseArray<Object>(2)，初始容量极克制（按 AAOS13 View.java 核对）。
5. **为什么用 SparseArray 不用 HashMap**：键是 int 免装箱、连续数组内存紧凑且缓存友好；单 View 挂载的 Tag 通常不超过 5 个，O(log n) 二分查找在小数据量下快于 HashMap 算 hash 加遍历链表/红黑树——是按实际场景做的时空权衡。

**Q28: [learning] View Tag 机制解决什么问题，使用时有哪些所有权与泄漏陷阱？**

Tag 是表现层与数据层的解耦桥梁：View 只负责展示，业务数据经 setTag 单向挂载，事件触发时经 getTag 反向追溯，数据生命周期与 View 天然一致。没有它就得在外部维护 Map<View, Model> 映射表（Map 强引用 View 易泄漏、界面多了难管理），或为存一点数据大面积继承 Button/TextView 造成类爆炸。

1. **列表渲染复用**：ListView 时代极致优化的核心就是 setTag 存 ViewHolder，convertView 复用时 getTag 取回，避免重复 findViewById；RecyclerView 的回收池思想与此一脉相承。
2. **全链路埋点与曝光**：SDK 在渲染时把业务标识挂到卡片 View，曝光/点击时 getTag 取出上报，采集 SDK 与业务逻辑彻底解耦。
3. **Data Binding 锚点**：生成的 Data Binding 实现可将 binding 实例存入根 View 的 keyed tag，供后续从 View 取回。View Binding 通常返回一个独立的 binding 包装对象，不会自动把它放进 View tag；调用方应保存该对象并按界面生命周期释放。
4. **动态换肤**：换肤框架在 LayoutInflater 解析 XML 时拦截，把 background/textColor 等属性封装成 SkinItem 经 setTag(R.id.skin_tag, …) 存入；切肤时深度遍历 View 树取元数据、加载新资源重新赋值。
5. **键规范**：带键 Tag 永远用 res/values/ids.xml 定义的专属 ID，不用硬编码整数。
6. **泄漏陷阱**：Tag 建立 View → Object 强引用链。若存入含 Activity 隐式引用的大对象（匿名回调、持 Context 的 Presenter），而 View 因动画未取消、静态缓存、单例持有而长存，整条业务数据流连带 Activity 一起泄漏。对策：存数据唯一标识（ID 字符串）而非完整对象，或用 WeakReference 包装后再挂。

**Q29: [learning] 复杂页面测量耗时高，深层 View 嵌套为什么会放大遍历成本？**

View 树越深、节点越多，递归测量和布局访问的节点越多。父子尺寸协商不稳定时，同一遍历还可能重复 measure/layout。复杂度来自整棵树的结构与重复工作，不只来自某一个深层节点。

1. **树深与节点数**：每层容器都要访问或测量子节点，深度和节点数都会增加遍历成本。
2. **重复测量**：权重、尺寸依赖或自定义布局策略可能让容器先测量再修正，造成额外遍历。
3. **优化方向**：保持层级浅，复杂布局可由自定义 ViewGroup 直接计算子节点位置，避免只为包装而增加容器层。
4. **多列页面边界**：车机大屏可能根据宽度生成更多列与节点，因此不能仅凭单一小屏的结果判断大屏性能。应对比实际节点数量和 measure/layout trace。

Android 布局性能文档建议减少不必要嵌套。是否值得自定义容器，应由测量数据证明。
