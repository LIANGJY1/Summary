# 第 12 章 掉帧（Jank）全链路归因与 `FrameTimeline` 定责

业务反馈“列表滑动掉帧、动画不跟手”，但开发团队看 logcat 既没崩溃也没 ANR，应用自己的 `onBindViewHolder` 也只跑了 3 毫秒。如果只盯着应用代码瞎优化，很可能忙活一周发现问题根本出在系统 `SurfaceFlinger` 降级 GPU 合成，甚至出在驱动 `PresentFence` 延迟上。

**掉帧在时间轴上到底是怎么产生的？如何用 Android 13 原生的 `FrameTimeline` 一秒把责任精准切到 App 还是系统层，再顺着六大掉帧源把瓶颈挖出来？** 本章给出全链路归因与定责体系。

---

## 12.1 掉帧的数学本质与 `FrameTimeline` 精准定责

**掉帧（Jank）的本质是某帧在 16.6ms（60Hz）或 8.3ms（120Hz）预算内未能按时完成接力，导致物理屏幕在预期 VSync 周期错失该帧、被迫重扫旧画面。Android 13 的 `FrameTimeline` 通过比对每帧的 `Expected Timeline` 与 `Actual Timeline` 自动完成第一刀定责。**

回顾第 3 章：`EventThread` 唤醒 `Choreographer` 时会附带一个唯一的 **`vsyncId`（Token）**、预期上屏时间（`expectedPresentationTime`）以及应用渲染截止线（`deadline`）。这一路令牌随着 `RenderThread`、`BLASTBufferQueue` 一直传进 `SurfaceFlinger` 的 `FrameTimeline`（`frameworks/native/services/surfaceflinger/FrameTimeline/FrameTimeline.cpp:493-611`、`886-994`），最终在 Perfetto 轨迹上画出两条对照轨：
- **Expected Timeline**：系统按当前刷新率和相位偏移为该帧划定的起止时间框；
- **Actual Timeline**：该帧在 App 侧（`SurfaceFrame`）和 SF 侧（`DisplayFrame`）真实耗时跨度。如果超框变红，系统直接给出官方 **`JankType`** 归因：

| `JankType` 源码枚举 | 物理含义 | 责任归属 | 首选排查切片 |
| --- | --- | --- | --- |
| **`AppDeadlineMissed`** | App 的 UI 线程或 `RenderThread` 未能在截止时间前把帧送进 SF | **应用自身** | UI `doFrame` / `DrawFrameTask` / `dequeueBuffer` |
| **`BufferStuffing`** | 上游生产过快且连续堆积多帧在队列里，导致新帧虽然早画完却在等旧帧排队上屏 | **应用/缓冲队列** | `BLASTBufferQueue` 在途帧数与延迟 |
| **`SurfaceFlingerCpuDeadlineMissed`** | SF 主线程在 `commit()`/`composite()` CPU 阶段超时 | **系统 SF CPU** | `SurfaceFlinger` 主线程 `mStateLock` 锁竞争/耗时 |
| **`SurfaceFlingerGpuDeadlineMissed`** | 触发大量 `CLIENT` 合成，`SkiaGLRenderEngine` GPU 渲染超时 | **系统 SF GPU** | `Output::prepareFrame`、`drawLayersInternal`（第 9 章） |
| **`DisplayHAL`** | SF 按时交给 HWC 后，`PresentFence` 未能在预期 VBlank 准时触发 | **HWC / 内核驱动** | `HWComposer::present`、DRM `Atomic Commit` |

---

## 12.2 六大掉帧根因全链路定位表

在 Perfetto 中抓到掉帧帧的 `vsyncId` 后，沿全链路六个环节逐一核对：

```mermaid
flowchart TD
    Jank["发现掉帧 (Actual 超出 Expected)"] --> Check{"看 FrameTimeline JankType"}
    Check -->|"AppDeadlineMissed / BufferStuffing"| A1["1. UI 线程超时?<br/>Measure/Layout/Binder/锁等待"]
    A1 -->|"否"| A2["2. RenderThread / GPU 超时?<br/>大图上传 / Shader 编译 / Path"]
    A2 -->|"否"| A3["3. dequeueBuffer 阻塞?<br/>缓冲池耗尽 (等下游 ReleaseFence)"]
    Check -->|"SF Cpu / Gpu DeadlineMissed"| S1["4. SF 合成超时?<br/>大量 CLIENT 降级 GPU / 模糊 / 锁竞争"]
    Check -->|"DisplayHAL"| H1["5. PresentFence 延迟?<br/>HWC / DRM Atomic Commit 阻塞"]
    A1 & A2 & A3 & S1 & H1 -.->|"各阶段指令少但耗时长 (Runnable)"| C1["6. 系统调度 / 温控降频?<br/>跑在小核 / CPU 频率受限"]
```

1. **UI 线程超时（第 4 章）**：`Choreographer.doFrame` 执行晚（同步消息阻塞）或内部 `performMeasure/Layout/Draw` 过重（嵌套权重、主线程同步 Binder 读 VHAL/SP）。
2. **`RenderThread` & GPU 超时（第 5 章）**：`syncFrameState` 上传超大 Bitmap 纹理、首次渲染触发 Shader 编译毛刺、或者绘制大量复杂阴影/高斯模糊导致 GPU 队列满载。
3. **`BufferQueue` 阻塞与 `BufferStuffing`（第 7 章）**：`dequeueBuffer` 长时间阻塞等待 `ReleaseFence`，通常是因为之前连发多帧塞满队列或下游 SF/GPU 拥堵。
4. **`SurfaceFlinger` 合成超时（第 8–9 章）**：顶层全屏半透明/模糊破坏遮挡剔除，叠加多图层突破硬件 Plane 上限，触发 `SkiaGLRenderEngine` 全屏 `CLIENT` 降级与 GPU 抢占。
5. **`DisplayHAL` / `PresentFence` 延迟（第 10 章）**：内核 DRM 驱动 `Atomic Commit` 卡顿、或者 `Command Mode` 面板等待 TE 信号错失周期。
6. **系统调度与温控降频**：打开 Perfetto 的 CPU 调度轨（Scheduling），若 UI 线程或 `RenderThread` 处于蓝色的 **`Runnable`**（等 CPU 核）状态很长，或者被调度到低频小核上，说明根因不是代码画得慢，而是系统 CPU 算力不足、后台进程抢核或温控限频。

*(注：关于结合 Perfetto 轨迹做逐毫秒调度与内核归因的完整大型案例，可参阅 [AppList 性能全链路解剖](../../Android性能/系列文章/全链路解剖/00-总纲与目录.md)。)*

---

## 12.3 实战排查与避坑指南

### 场景 1：无 Perfetto 时如何快速量化评估某个页面的掉帧分布？
- **现象**：测试反馈列表滑动偶尔卡顿，想快速确认是 App 自身渲染慢还是系统问题，以及卡在哪个阶段。
- **根因**：需要收集每一帧的 `IntendVsync`、`SyncStart`、`IssueDrawCommandsStart`、`SwapBuffers`、`FrameCompleted` 时间戳。
- **排查命令**：
  ```bash
  adb shell dumpsys gfxinfo <package_name> reset
  # 滑动列表 5-10 秒后执行：
  adb shell dumpsys gfxinfo <package_name> framestats
  ```
- **结论**：重点看 `Janky frames` 百分比、`90th/95th/99th percentile` 耗时，以及汇总表里的 `Slow UI thread`、`Slow bitmap uploads`、`Slow issue draw commands` 与 `Frame deadline missed` 计数。

### 场景 2：App 自身 `gfxinfo` 每帧只有 4ms，但用户肉眼看依然掉帧
- **现象**：应用侧渲染极快，但滑动就是一顿一顿的。
- **根因**：掉帧发生在应用下游——例如 `SurfaceFlinger` 因其它悬浮窗/半透明遮罩频繁降级 GPU `CLIENT` 合成（`SurfaceFlingerGpuDeadlineMissed`），或者后台进程抢占导致 `RenderThread` 被内核调度挂起。
- **排查命令**：`adb shell dumpsys SurfaceFlinger --frametimeline` 或抓取包含 `gfx` + `sched` + `SurfaceFlinger` 的 Perfetto trace 核对 `DisplayFrame` 颜色。
- **结论**：切勿在 App 只画 4ms 时盲目重构业务布局，先看 `FrameTimeline` 定责再动手。

---

## 12.4 本章核心要点

1. **`FrameTimeline` 是第一定责官**：对照 `Expected` 与 `Actual`，通过 `AppDeadlineMissed` / `BufferStuffing` / `SurfaceFlinger*` / `DisplayHAL` 瞬间划分 App 与系统边界。
2. **六大掉帧源逐层排除**：UI 线程 → `RenderThread`/GPU → `dequeueBuffer` → SF `CLIENT` 降级 → `PresentFence` → CPU 调度/温控。
3. **工具双剑合璧**：日常量化用 `dumpsys gfxinfo framestats`，精确根因与调度抢核必看 Perfetto `FrameTimeline` + `sched`。

掉帧是“慢”，用户尚能看到完整画面；但如果链路上的内存对齐、Cache 同步、Fence 等待或像素格式出了差错，屏幕就会直接崩坏成**花屏、撕裂、绿屏、黑屏或闪烁**。第 13 章给出系统级根因谱系与现场定责二分法。

---

[← 上一章：第 11 章 物理面板扫描、高刷切换与 AAOS 多屏拓扑](../04-HAL与内核硬件篇/11-物理面板扫描高刷切换与AAOS多屏拓扑.md) | [返回总目录](../README.md) | [下一章：第 13 章 花屏、撕裂、黑屏、绿屏与闪烁根因谱系 →](13-花屏撕裂黑屏绿屏与闪烁根因谱系.md)
