# 第 4 章 帧调度与 UI 线程：`Choreographer`、`ViewRootImpl` 与同步屏障

在 Android 应用开发里，如果我们在一个点击事件里连续调用十次 `textView.setText(...)` 或 `view.requestLayout()`，屏幕并不会立刻重绘十次；而且哪怕此时主线程的 `Handler` 消息队列里正排队着几十个网络回调或埋点日志任务，下一帧的界面绘制依然能像 VIP 一样“插队”优先跑起来。

**`requestLayout()` 是怎么把绘制任务挂到下一帧的？主线程消息队列里的“同步屏障（SyncBarrier）”到底怎样实现绘制优先？UI 线程的 `onDraw()` 真的在直接往显存里画像素吗？** 本章追入 `ViewRootImpl` 与 `Choreographer` 源码，走通 `VSync-app` 抵达后的应用前端调度全流程。

---

## 4.1 同步屏障与 `scheduleTraversals()`：绘制任务的 VIP 通道

**调用 `invalidate()` 或 `requestLayout()` 不会触发同步重绘，而是向主线程 `MessageQueue` 插入同步屏障并向 `Choreographer` 注册异步回调，合批等待下一次 `VSync-app` 唤醒。**

直接看 `frameworks/base/core/java/android/view/ViewRootImpl.java:2321-2330`：

```java
void scheduleTraversals() {
    if (!mTraversalScheduled) {
        mTraversalScheduled = true;
        mTraversalBarrier = mHandler.getLooper().getQueue().postSyncBarrier();
        mChoreographer.postCallback(
                Choreographer.CALLBACK_TRAVERSAL, mTraversalRunnable, null);
        notifyRendererOfFramePending();
        pokeDrawLockIfNeeded();
    }
}
```

短短 9 行代码包含三个工程核心机制：
1. **一帧合批（`mTraversalScheduled` 去重）**：第一次触发重绘将 `mTraversalScheduled` 置为 `true`，同一帧内后续再调一百次 `requestLayout()` 都会直接跳过，天然合批为一次绘制；
2. **同步屏障（`postSyncBarrier()`）**：向 `MessageQueue` 塞入一个 `target == null` 的特殊屏障消息。一旦屏障处于队头，`Looper` 在 `MessageQueue.next()` 取消息时会**跳过所有普通同步消息**，只放行标记了 `isAsynchronous() == true` 的异步消息（而 `Choreographer` 的 `MSG_DO_FRAME` 正是异步消息！）。等到 `doTraversal()` 开始时，再由 `unscheduleTraversals()` 移除屏障；
3. **注册 `CALLBACK_TRAVERSAL`**：把 `mTraversalRunnable` 挂进 `Choreographer` 的遍历回调队列，并向 `DisplayEventReceiver` 请求接收下一个 `VSync-app` 脉冲。

---

## 4.2 `Choreographer.doFrame()` 五阶段与跳帧检测

**当 `VSync-app` 经 `BitTube` 唤醒主线程后，`Choreographer.doFrame()` 严格按 `INPUT → ANIMATION → INSETS_ANIMATION → TRAVERSAL → COMMIT` 五个阶段依次执行，并在此刻统计主线程是否发生跳帧。**

看 `frameworks/base/core/java/android/view/Choreographer.java:762-823`：

```java
long intendedFrameTimeNanos = frameTimeNanos;
startNanos = System.nanoTime();
final long jitterNanos = startNanos - frameTimeNanos;
if (jitterNanos >= frameIntervalNanos) {
    ...
    final long skippedFrames = jitterNanos / frameIntervalNanos;
    if (skippedFrames >= SKIPPED_FRAME_WARNING_LIMIT) {
        Log.i(TAG, "Skipped " + skippedFrames + " frames!  "
                + "The application may be doing too much work on its main "
                + "thread.");
    }
    ...
}
...
mFrameInfo.markInputHandlingStart();
doCallbacks(Choreographer.CALLBACK_INPUT, frameData, frameIntervalNanos);

mFrameInfo.markAnimationsStart();
doCallbacks(Choreographer.CALLBACK_ANIMATION, frameData, frameIntervalNanos);
doCallbacks(Choreographer.CALLBACK_INSETS_ANIMATION, frameData, frameIntervalNanos);

mFrameInfo.markPerformTraversalsStart();
doCallbacks(Choreographer.CALLBACK_TRAVERSAL, frameData, frameIntervalNanos);
```

这段源码直接解答了两个常见疑问：
1. **“Skipped N frames!”日志怎么算出来的？** `frameTimeNanos` 是 `VSync-app` 原本应该触发的物理时间，`startNanos` 是主线程真正开始跑 `doFrame()` 的时间。两者之差 `jitterNanos` 一旦超过整帧周期 `frameIntervalNanos`（16.6ms 或 8.3ms），除出来的商就是跳过的帧数 `skippedFrames`（默认阈值 `SKIPPED_FRAME_WARNING_LIMIT = 30` 帧即打印 `Log.i`）——说明主线程之前被耗时任务卡住了。
2. **为什么是这五个严格顺序？** 先处理输入事件（`INPUT`，例如手指滑动位移），紧接着更新属性动画位置（`ANIMATION`）与系统栏动画（`INSETS_ANIMATION`），然后再执行布局与绘制（`TRAVERSAL`），确保当帧画出来的界面直接反映最新的手势和动画状态；最后 `COMMIT` 记录本帧收尾统计。

```mermaid
flowchart LR
    V["requestLayout / invalidate"] -->|"postSyncBarrier + postCallback"| Q["等待 VSync-app (BitTube 唤醒)"]
    Q --> DF["Choreographer.doFrame()"]
    DF --> S1["1. CALLBACK_INPUT<br/>消费触控/滑动事件"]
    S1 --> S2["2. CALLBACK_ANIMATION<br/>计算属性动画插值"]
    S2 --> S3["3. CALLBACK_INSETS_ANIMATION"]
    S3 --> S4["4. CALLBACK_TRAVERSAL<br/>ViewRootImpl.performTraversals()"]
    S4 --> S5["5. CALLBACK_COMMIT"]
```

---

## 4.3 `performTraversals()` 与 `RenderNode` 录制（含 Compose 汇入点）

**在硬件加速开启（Android 现代默认）的情况下，UI 线程执行 `onDraw(Canvas)` 根本没有在画任何像素——它只是把画圆、画字、画图指令录制进每个 View 对应的 `RenderNode`（DisplayList）树里。**

在 `CALLBACK_TRAVERSAL` 中，`ViewRootImpl.performTraversals()` 按经典三大步推进：
1. **`performMeasure()` & `performLayout()`**：自顶向下递归测量尺寸并确定每个子 View 的 `(left, top, right, bottom)` 坐标；
2. **`performDraw()` → `ThreadedRenderer.draw()`**：收集所有被标记为脏（`PFLAG_DIRTY`）的 View，从它们的 `RenderNode.beginRecording()` 拿到 `RecordingCanvas`（硬件录制画布），调用 `view.draw(canvas)` 将绘制命令（`drawText`、`drawRoundRect` 等）序列化成原生指令流（`DisplayList`）存入 `frameworks/base/libs/hwui/RenderNode.cpp` 管理的对象中；
3. **局部分块刷新优势**：如果某一帧只是列表中某个图标变色，其他未变脏的兄弟节点直接复用上一帧已经录制好的 `RenderNode`，连 `onDraw()` 都不用重走。

### Jetpack Compose 如何汇入同一条渲染管道？
尽管 Jetpack Compose 彻底抛弃了传统的 XML 与 `View.onMeasure`/`onLayout` 体系，但在接入 Android 系统显示栈时，它依然站在 `ViewRootImpl` 与 `HWUI` 的肩膀上：宿主 `AndroidComposeView` 本质上是一个挂在 `DecorView` 里的特殊 `ViewGroup`，Compose 在组合（Composition）→ 布局（Layout）阶段算完自己的 `LayoutNode` 树后，在绘制（Drawing）阶段同样将绘制指令录制进原生 **`RenderNode`**（内部 `RenderNodeApi29Impl`）中，最终在 `ViewRootImpl.performDraw()` 时汇入完全相同的 `ThreadedRenderer` 与 `RenderThread` 流水线！

> **车机差异提示**：在 AAOS 车机应用中，开发者常直接在 `onBindViewHolder()` 或 `onDraw()` 所在的主线程执行同步 Binder 调用去 `CarPropertyManager` / `CarSensorManager` 读取车辆属性（如车速、电量、空调温度）。一旦服务端 VHAL 响应稍慢几毫秒，就会直接拖垮 `Choreographer.doFrame()` 引发整屏掉帧。车机 UI 应严格遵循“异步监听属性变化 → 内存缓存 → 仅在变化时 `invalidate`”原则。

---

## 4.4 实战排查与避坑指南

### 场景 1：logcat 频繁出现 `Skipped 45 frames! The application may be doing too much work on its main thread.`
- **现象**：滑动列表卡顿，控制台打印跳帧警告。
- **根因**：`startNanos - frameTimeNanos` 超过 30 个帧周期，主线程在上一帧或两次 VSync 之间执行了主线程磁盘 I/O、复杂 JSON 解析、同步锁等待或深层 `ConstraintLayout`/`RelativeLayout` 重复测量（Double Taxation）。
- **排查命令**：抓取 Perfetto 跟踪主线程切片，或使用 `adb shell dumpsys gfxinfo <package_name> framestats` 查看 `SyncStart - IntendedVsync`（排队与主线程耗时）。
- **结论**：主线程只做轻量数据绑定与视图状态更新，重计算与 I/O 一律移入后台线程。

### 场景 2：反射调用 `postSyncBarrier()` 后主线程彻底卡死（点击无响应，也不崩溃）
- **现象**：部分老旧性能优化插件通过反射插入同步屏障提升消息优先级，结果页面假死触发 ANR。
- **根因**：`MessageQueue` 遇到未配对移除的同步屏障会永远阻塞所有普通同步 `Handler` 消息，导致点击事件兜底回调或生命周期消息全被饿死。
- **排查命令**：使用 `Looper.getMainLooper().dump(...)` 查看主线程 `MessageQueue` 队头是否残留 `target == null` 的 `Barrier` 消息。
- **结论**：禁止业务层反射操作 `postSyncBarrier`，仅由 `ViewRootImpl` 内部成对维护。

---

## 4.5 本章核心要点

1. **同步屏障保优先级**：`scheduleTraversals()` 用同步屏障跳过普通同步消息，确保 `VSync-app` 到达后立即执行绘制。
2. **`doFrame` 五阶段**：`INPUT → ANIMATION → INSETS_ANIMATION → TRAVERSAL → COMMIT` 保证动画和输入在绘制前就绪。
3. **UI 线程只录不画**：`performDraw()` 通过 `RecordingCanvas` 把指令写进 `RenderNode` 树（View 与 Compose 均汇入此层），真正的像素光栅化交给下一章的 `RenderThread`。

UI 线程录好 `RenderNode` 后，这一帧的工作还只完成了一半——谁来把指令变成真正的 OpenGL ES / Vulkan 命令喂给 GPU？UI 线程怎么做到不等 GPU 画完就能立刻腾出手来准备下一帧？第 5 章深入 `HWUI` 与 `RenderThread`。

---

[← 上一章：第 3 章 VSync 全链路：从面板晶振到双相位软件时钟](../01-地基与时钟篇/03-VSync全链路从面板晶振到双相位软件时钟.md) | [返回总目录](../README.md) | [下一章：第 5 章 硬件渲染引擎：HWUI、RenderThread 与 GPU 提交 →](05-硬件渲染引擎HWUI与RenderThread.md)
