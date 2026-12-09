# 第 3 章 `VSync` 全链路：从面板晶振到双相位软件时钟

在很多开发者的印象里，`VSync` 似乎是一个每隔 `16.6ms` 从屏幕硬件发出来、直接唤醒 App 线程的电脉冲。但只要打开 Perfetto 抓一次轨迹就会发现三个反直觉的事实：**第一，屏幕上画面静止不动时，硬件 VSync 中断其实是彻底关闭的；第二，App 的 `VSync-app` 往往比 SurfaceFlinger 的 `VSync-sf` 早了好几毫秒；第三，在 120Hz 高刷屏上，App 的帧率还能被动态降到 60Hz 或 30Hz。**

**物理屏幕的晶振脉冲是怎么上传到 Linux 内核和 `SurfaceFlinger` 的？Android 13 又是怎样用 `VSyncReactor` 和 `VSyncPredictor` 拟合出双相位软件时钟、从而在省电与流水线错峰之间做到极致平衡的？** 本章顺着时间源头一追到底。

---

## 3.1 物理起源与内核上传：从晶振脉冲到 `drm_handle_vblank()`

**`VSync` 的真正源头是显示面板/控制器上精准的硬件晶振；屏幕面板被迫在固定周期内扫描完所有行并回扫，每个周期起始的消隐脉冲触发内核 DRM VBlank 中断并上报给 HWC。**

为什么叫“垂直同步（Vertical Synchronization）”？显示器从左上角逐行扫描到右下角后，扫描指针需要跳回左上角（垂直回扫消隐期，Vertical Blanking，简称 VBlank）。由于硬件晶振以绝对稳定的频率（如 60Hz 即 `16.666ms`、120Hz 即 `8.333ms`）驱动扫描周期，一旦上一帧的像素没在周期内准备好，显示控制器宁愿重扫一遍旧画面（掉帧 Jank），也不允许扫描中途撕裂切换。

当硬件 VBlank 中断（IRQ）打到 SoC 的 CPU 上时，Linux 内核 DRM 框架的核心入口 `drm_handle_vblank()`（`K:drivers/gpu/drm/drm_vblank.c:1933-1966`）立刻响应：

```c
bool drm_handle_vblank(struct drm_device *dev, unsigned int pipe)
{
    ...
    spin_lock(&dev->vblank_time_lock);
    if (!vblank->enabled) { ... return false; }

    drm_update_vblank_count(dev, pipe, true);
    spin_unlock(&dev->vblank_time_lock);

    wake_up(&vblank->queue);
    ...
    drm_handle_vblank_events(dev, pipe);
```

内核记录下精确的 `CLOCK_MONOTONIC` 纳秒级物理时间戳，唤醒正在 `epoll_wait` 监听 DRM 设备节点（`/dev/dri/card0`）的 HWC HAL 线程，随后 HWC 通过 HIDL/AIDL 回调 `IComposerCallback::onVsync()` 把硬件时间戳送进 `SurfaceFlinger`。

---

## 3.2 Android 13 软件 PLL 重建：`VSyncReactor` 与 `VSyncPredictor`

**长期开启硬件 VSync 中断极度耗电；Android 13 用 `VSyncReactor` 收集硬件采样与 `PresentFence` 上屏时间戳，交给 `VSyncPredictor` 做线性回归拟合软件时钟，校准稳定后立即关闭硬件中断。**

在早期 Android 版本中，系统采用 `DispSync` 模型；从 Android 11/13 起，全面重构为更精准、支持动态帧率切换的 **`VSyncReactor` + `VSyncPredictor`** 架构：
- **硬件采样与离线关停**：刚开机或刷新率刚切换时，开启硬件 VSync 采样几个样本；一旦样本数够了（`VSyncPredictor.cpp:124-131`），模型就关闭硬件 VSync 中断，完全依靠 CPU 高精度定时器 `VSyncDispatchTimerQueue` 推算下一次节拍，大幅降低中断功耗！
- **线性回归自动校准**：`VSyncPredictor::addVsyncTimestamp()`（`frameworks/native/services/surfaceflinger/Scheduler/VSyncPredictor.cpp:97-131`）用环形缓冲保存历史时间戳，通过简单线性回归（Simple Linear Regression）计算出当前屏幕真实的物理周期斜率（消除晶振微小温漂误差），并用 `nextAnticipatedVSyncTimeFrom()`（252 行）精确预测未来任意时间点的 VSync 节拍；
- **利用 `PresentFence` 零中断持续纠偏**：最巧妙的设计在 `VSyncReactor::addPresentFence()`（`frameworks/native/services/surfaceflinger/Scheduler/VSyncReactor.cpp:51-88`）——每次合成上屏都会白拿一个硬件 `PresentFence` 的真实物理触发时间戳，正好当作免费的 VSync 样本喂给 `VSyncPredictor`！只有当实际偏差超出阈值（`!timestampAccepted`）时，才会重新短暂开启硬件 VSync 校准（83–86 行）。

---

## 3.3 双相位错峰调度：`VSync-app` 与 `VSync-sf` 的流水线艺术

**`SurfaceFlinger` 并不是在同一微秒同时唤醒 App 和自己，而是通过两个独立的 `EventThread` 注入不同的相位偏移（Phase Offset），让 App 提前开画、SF 稍后合成，把每一帧的流水线严丝合缝地错开。**

```mermaid
sequenceDiagram
    participant HW as "硬件晶振 / DRM VBlank"
    participant VR as "SF: VSyncReactor & Predictor"
    participant ET_App as "EventThread (app)"
    participant ET_SF as "EventThread (sf)"
    participant App as "App Choreographer"
    participant SF as "SurfaceFlinger 合成"

    HW->>VR: "采样校准硬件时间戳 (校准后关闭硬件 IRQ)"
    Note over VR: "软件模型按 appOffset / sfOffset 推算下一拍"
    VR->>ET_App: "提前触发 VSync-app (如 -8ms 或 0ms)"
    ET_App->>App: "BitTube (socketpair) 唤醒 doFrame()"
    App->>App: "UI 绘制 + RenderThread 提交 GPU"
    VR->>ET_SF: "触发 VSync-sf (如 -2ms)"
    ET_SF->>SF: "唤醒 commit() + composite() 锁存合并送显"
    Note over HW,SF: "下一个物理 VSync 到来 → DPU 原子翻页上屏"
```

在 `frameworks/native/services/surfaceflinger/Scheduler/EventThread.cpp:393-400` 中，`EventThread::onVSyncEvent()` 收到对应相位的软件唤醒信号后，组装包含精确 `expectedPresentationTime`（预期上屏时间）与 `deadlineTimestamp`（渲染截止线）的事件，经全双工 `BitTube`（Unix `socketpair`）跨进程送达应用端的 `DisplayEventReceiver`（最终回调 `Choreographer`）。

为什么要拆成两路错峰信号？假设在 60Hz（`16.6ms`）下：
- 若 App 在 `t = 0ms` 收到 `VSync-app` 并能在 `10ms` 内画完提交，而 `VSync-sf` 在 `t = 11ms` 才唤醒 `SurfaceFlinger`，那么 SF 就能在同一周期内的 `11ms–16ms` 完成合成，使这一帧在 `16.6ms` 准时上屏——**端到端延迟压缩到 1 个 VSync 周期（16.6ms）！**
- 反之，如果 App 花了 13ms 才画完、错过了 `11ms` 的 `VSync-sf` 锁存点，那这一帧就只能等下一个周期的 `VSync-sf` 才能合成，白白多等一帧。

### 动态刷新率与 `RefreshRateConfigs`
在支持 60Hz/90Hz/120Hz 的高刷设备上，`Scheduler` 中的 `RefreshRateConfigs` 会综合各层投票（如视频播放投 24/30/60fps、列表滑动投 120Hz、静态界面投低频）选定全局物理模式，并支持通过 `EventThread::onFrameRateOverridesChanged()`（411 行）对特定应用下发逻辑降频倍率（例如物理屏 120Hz，但给某游戏单独下发每 2 个脉冲发一次 `VSync-app` 的 60Hz 节奏）。

> **车机差异提示**：AAOS 车机多屏（如 60Hz 仪表 + 60Hz 中控）一般以主屏（Pacesetter Display）驱动主调度节奏；若存在不同刷新率的副屏，Android 13 的 `Scheduler` 需要跟踪主屏拓扑变化以防止副屏帧率拖垮主驾屏。

---

## 3.4 实战排查与避坑指南

### 场景 1：为什么静态界面时 `dumpsys SurfaceFlinger` 显示硬件 VSync 关闭？
- **现象**：排查功耗或显示状态时，看到 `hw vsync` 处于 `disabled` 状态，误以为显示驱动 VSync 中断坏了。
- **根因**：这正是 `VSyncReactor` 正常节能工作的表现。当 `VSyncPredictor` 线性回归模型收敛后，SF 主动关闭内核硬件 VSync 中断，改由软件高精度定时器配合 `PresentFence` 维持校准。
- **排查命令**：`adb shell dumpsys SurfaceFlinger --vsync` 查看 `VSyncReactor` 状态、`mKnownTimestamp` 与当前 `app`/`sf` 相位偏移配置。
- **结论**：硬件 VSync 仅在模型刚初始化、刷新率切换或 `PresentFence` 漂移超限重校准时开启，平时关闭属正常设计。

### 场景 2：高刷屏滑动普通页面正常，切到某个视频或地图页突然掉回 60Hz
- **现象**：120Hz 手机/车机打开特定页面后，全局帧率锁定在 60Hz。
- **根因**：底层 `SurfaceView` 或视频播放通过 `Surface.setFrameRate()` 向 `RefreshRateConfigs` 投了 `30Hz`/`60Hz` 票，或者命中了系统的帧率策略白名单/功耗温控降档。
- **排查命令**：`adb shell dumpsys SurfaceFlinger | grep -A 20 "RefreshRateConfigs"` 或 `dumpsys display` 查看当前活跃 `DisplayMode` 及各层投票原因。
- **结论**：核对业务层是否显式调用了 `setFrameRate()`，或确认系统温控与视频场景切换策略。

---

## 3.5 本章核心要点

1. **硬件 VBlank 是时间锚点**：面板晶振触发内核 `drm_handle_vblank()`，生成绝对单调时钟时间戳上报 HWC 与 SF。
2. **软件 PLL 省电拟合**：`VSyncReactor` + `VSyncPredictor` 靠线性回归和 `PresentFence` 持续纠偏，稳态下关闭硬件中断。
3. **双相位错峰形成流水线**：`EventThread` 分别按 `VSync-app` 与 `VSync-sf` 唤醒应用录制和 SF 合成，附带 `expectedPresentationTime` 与 `deadline` 供 `FrameTimeline` 追踪。

第一卷的地基（像素、共享内存、`Sync Fence`、`VSync` 时钟）已经全部打通。接下来第二卷，我们正式站到应用进程第一线，追踪 `VSync-app` 敲响 `Choreographer` 之后，UI 线程、硬件渲染线程 `RenderThread` 与 `SurfaceView`/`TextureView` 究竟如何把代码变成图形帧。

---

[← 上一章：第 2 章 共享内存与同步原语：Gralloc、dma_buf 与 Sync Fence](02-共享内存与同步原语Gralloc与Fence.md) | [返回总目录](../README.md) | [下一章：第 4 章 帧调度与 UI 线程：Choreographer、ViewRootImpl 与同步屏障 →](../02-应用渲染篇/04-帧调度与UI线程Choreographer与同步屏障.md)
