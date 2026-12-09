# 第 7 章 `BLASTBufferQueue` 与原子 `Transaction`：消除 Resize 撕裂的重构

在 Android 10 及更早版本中，用户拖动分屏边界或旋转屏幕时，经常在窗口边缘瞬间闪出黑边、或者画面内容被莫名拉伸错位一帧。而在 Android 13 源码树里，老教材反复讲解的 `BufferQueueLayer` 甚至被彻底移除了。

**Android 13 全面落地的 BLAST（BufferQueue as a Layer State）架构到底改了什么？把 `BufferQueue` 从 `SurfaceFlinger` 搬回应用进程后，`GraphicBuffer` 又是怎样与窗口几何属性一起“原子化”提交上屏的？** 本章追入 `BLASTBufferQueue.cpp` 源码拆清这次显示架构大重构。

---

## 7.1 旧异步架构痛点：两条异步通道的时间错位

**旧版 `BufferQueueLayer` 中，WMS 修改窗口尺寸走 `SurfaceControl.Transaction`，而 App 提交新像素帧走 `IGraphicBufferProducer::queueBuffer()`——两条独立 Binder 通道到达 `SurfaceFlinger` 的时间不同步，窗口放大了但新尺寸的帧还没到，就露出了黑边或拉伸伪影。**

在旧架构下，`BufferQueueConsumer` 住在 `SurfaceFlinger` 进程里：
- 当用户拖拽窗口变大时，WMS 下发一次 `Transaction` 把 Layer 的裁剪尺寸放大；
- 几乎同一时刻，App `RenderThread` 画完一帧调用 `queueBuffer()` 直接塞进 SF 里的 `BufferQueue`。如果新大小的帧晚了半拍才到，SF 在当次 `VSync-sf` 合成时就会拿着旧尺寸的 Buffer 强行贴进新尺寸的窗口框里，画面立刻畸变或闪黑。

---

## 7.2 Android 13 `BLASTBufferQueue`：App 内消费 + 原子 `Transaction` 合流

**BLAST 架构的核心思想，是把 `BufferQueue`（生产端 + 消费端）完整下沉到应用进程内部；应用自己先 `acquireBuffer()` 取出画好的 `GraphicBuffer`，再打包进 `SurfaceControl.Transaction::setBuffer()` 原子提交给 `SurfaceFlinger` 的 `BufferStateLayer`。**

```mermaid
flowchart LR
    subgraph Old["Android 10- 旧异步架构 (已废弃)"]
        direction TB
        O_App["App: RenderThread<br/>queueBuffer()"] -->|"通道 1: IGraphicBufferProducer"| O_SF["SF: BufferQueueLayer"]
        O_WMS["WMS: Resize/位置"] -->|"通道 2: Transaction"| O_SF
        O_SF -->|"双通道异步到达 → 错位/黑边"| O_Out["合成画面"]
    end

    subgraph New["Android 13 BLAST 原子架构"]
        direction TB
        N_RT["App: RenderThread<br/>queueBuffer()"] -->|"同进程回调 onFrameAvailable()"| N_BBQ["App: BLASTBufferQueue<br/>acquireBuffer() + setBuffer()"]
        N_BBQ -->|"打包进同一 Transaction (Buffer + AcquireFence + Crop + Frame)"| N_SF["SF: BufferStateLayer"]
        N_WMS["WMS: 几何/同步事务"] -->|"合并原子 apply()"| N_SF
    end
```

直接看 `frameworks/native/libs/gui/BLASTBufferQueue.cpp:671-727` 与 `505-578` 的源码主干：

```cpp
// 1. RenderThread 完成 swapBuffers 后在同进程触发 onFrameAvailable
void BLASTBufferQueue::onFrameAvailable(const BufferItem& item) {
    ...
    if (syncTransactionSet) {
        acquireNextBufferLocked(mSyncTransaction); // 挂进同步事务（如 Resize 期间）
    } else if (!waitForTransactionCallback) {
        acquireNextBufferLocked(std::nullopt);     // 创建局部 Transaction 立刻提交
    }
}
```

进入 `acquireNextBufferLocked()` 后（505–578 行）：

```cpp
status_t status = mBufferItemConsumer->acquireBuffer(&bufferItem, 0, false);
...
auto releaseBufferCallback =
        std::bind(releaseBufferCallbackThunk, wp<BLASTBufferQueue>(this), ...);
sp<Fence> fence = bufferItem.mFence ? new Fence(bufferItem.mFence->dup()) : Fence::NO_FENCE;
t->setBuffer(mSurfaceControl, buffer, fence, bufferItem.mFrameNumber, releaseBufferCallback);
t->setDataspace(mSurfaceControl, static_cast<ui::Dataspace>(bufferItem.mDataSpace));
...
t->addTransactionCompletedCallback(transactionCallbackThunk, static_cast<void*>(this));
```

看懂这段代码，就彻底看透了 Android 13 渲染缓冲流转的精髓：
1. **在 App 进程内完成 `acquireBuffer()`**：`mBufferItemConsumer` 就建在应用进程内存里，不再跨 Binder 排队，App 自己把刚刚画好的 `GraphicBuffer`、对应的 `AcquireFence`、`DataSpace` 和裁剪区域（`Crop`）全部塞进同一个 `SurfaceComposerClient::Transaction`；
2. **原子合流（Sync Transaction）**：当发生窗口 Resize 或旋转时，`ViewRootImpl` 传入 `mSyncTransaction`，让 `BLASTBufferQueue` 把新尺寸的 `Buffer` 和 WMS 下发的几何宽高放进**同一个 `Transaction`** 里一次性 `apply()` 给 `SurfaceFlinger`（`BufferStateLayer`）——在到达 SF 之前，像素帧与窗口尺寸绝不会拆散！

---

## 7.3 `ReleaseFence` 回传与背压流控

**应用端把 `GraphicBuffer` 塞进 `Transaction` 送走后，怎么知道 `SurfaceFlinger` 什么时候用完、何时能拿回画布继续画下一帧？靠的是随 `setBuffer()` 绑定的 `releaseBufferCallback`。**

看 `BLASTBufferQueue.cpp:488-492` 与 `556-564`：
- 每次提交 `setBuffer()` 时，都向 SF 注册了 `releaseBufferCallback`（388 行回调 `BLASTBufferQueue::releaseBufferCallback()`）；
- 当 SF 在下一帧合成完毕（或新帧替换旧帧）后，通过 Binder 回调把旧 Buffer ID 与硬件签发的 **`ReleaseFence`** 送回应用进程，`BLASTBufferQueue` 随即调用 `mBufferItemConsumer->releaseBuffer()` 把画布放回空闲池，唤醒阻塞在 `dequeueBuffer()` 上的 `RenderThread`；
- **背压流控（`maxBuffersAcquired`）**：如果 SF 或 HWC 合成卡住迟迟不回调释放，`mNumAcquired` 达到上限（488–491 行），`BLASTBufferQueue` 主动停止 `acquire` 新帧，迫使 `RenderThread` 在 `dequeueBuffer()` 处降速等待，防止应用无限制堆积画布引发内存暴涨或超高输入延迟。

> **车机差异提示**：AAOS 车机分屏交互（导航与音乐半屏动态调节比例）或虚拟屏投屏缩放时，底层高度依赖 BLAST 的 `mSyncTransaction` 机制保证多窗口边界与像素严丝合缝。如果车机应用在后台 `SurfaceView` 持续吐帧却未正确消费 `TransactionCompletedCallback`，极易触发 `maxBuffersAcquired` 警告导致渲染阻塞。

---

## 7.4 实战排查与避坑指南

### 场景 1：日志出现 `BLASTBufferQueue: Can't process next buffer maxBuffersAcquired=true`
- **现象**：画面帧率骤降或卡顿，logcat 频繁出现 `BLASTBufferQueue` 无法获取下一帧日志。
- **根因**：应用生产帧的速度远超 `SurfaceFlinger` / `HWC` 消费释放的速度，导致 `mMaxAcquiredBuffers` 槽位被全数占满（或 `TransactionCompletedCallback` 未回传）。
- **排查命令**：`adb logcat -s BLASTBufferQueue` 观察 `framenumber` 与 `maxBuffersAcquired` 状态，并配合 `dumpsys SurfaceFlinger` 查看对应 `BufferStateLayer` 是否被正确消费。
- **结论**：检查消费者端（SF/HWC）是否因 `Fence` 超时或垂直同步阻塞导致 Release 回传延迟；若是自定义 `SurfaceControl.Transaction` 同步模式，确认没有漏调 `apply()`。

### 场景 2：使用 `SurfaceControl.Transaction` 修改图层位置或 Buffer 后画面毫无变化
- **现象**：代码里调用了 `transaction.setBuffer(...)` / `setPosition(...)`，但屏幕上纹丝不动。
- **根因**：`Transaction` 只是本地指令收集器，如果忘记调用 `transaction.apply()`（或提交给了同步队列但宿主未触发提交），所有变更都不会跨进程发往 `SurfaceFlinger`。
- **排查命令**：`adb shell dumpsys SurfaceFlinger | grep -A 10 "<LayerName>"` 检查 Layer 的 `activeBuffer` 和 `position` 是否仍是旧值。
- **结论**：确保每条手动构建的 `SurfaceControl.Transaction` 最终执行了 `apply()` 或已正确合入同步事务队列。

---

## 7.5 本章核心要点

1. **BLAST 消除双通道撕裂**：`BufferQueue` 搬回 App 进程内部，将 `GraphicBuffer`、`AcquireFence` 与几何属性合并进同一个 `Transaction` 原子提交。
2. **`BufferStateLayer` 取代 `BufferQueueLayer`**：Android 13 的 SF 不再直接从 `BufferQueue` 取帧，而是等待原子 `Transaction` 送帧上门。
3. **闭环流控靠 `ReleaseFence` 回调**：SF 消费完后通过 `releaseBufferCallback` 归还画布，`maxBuffersAcquired` 防止无限积压。

应用已经把带着像素和几何参数的原子 `Transaction` 送进了 `SurfaceFlinger`。但在屏幕合成之前，`SurfaceFlinger` 面前摆着来自 WMS 的复杂窗口拓扑与各种半透明效果——它是怎么把 WMS 树变成自己的 `Layer` 树，又是怎么判断哪些被盖住的窗口“根本不用画”的？第 8 章揭晓渲染层级与透明度的真相。

---

[← 上一章：第 6 章 独立渲染通道：SurfaceView、TextureView 与 SurfaceControl](../02-应用渲染篇/06-独立渲染通道SurfaceView与TextureView.md) | [返回总目录](../README.md) | [下一章：第 8 章 渲染层级与透明度真相：从 WMS 到 SF 图层树 →](08-渲染层级与透明度真相从WMS到SF图层树.md)
