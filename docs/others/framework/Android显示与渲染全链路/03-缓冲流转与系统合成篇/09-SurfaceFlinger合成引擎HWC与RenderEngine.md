# 第 9 章 `SurfaceFlinger` 合成引擎：`Device (HWC)` vs `Client (RenderEngine)`

当 `VSync-sf` 脉冲唤醒 `SurfaceFlinger` 主线程时，摆在它面前的通常不是一张图，而是 5 到 10 个彼此重叠的可见 `Layer`（壁纸、地图 `SurfaceView`、滑动列表、半透明提示卡片、导航栏、状态栏）。

**`SurfaceFlinger` 是亲自拿 GPU 把这堆图层画成一张大图，还是直接全部甩给显示硬件叠加？为什么在 `dumpsys SurfaceFlinger` 里，有的图层标着 `DEVICE`，有的却突然变成了 `CLIENT`？一旦触发 `CLIENT` 降级合成，系统到底付出了多大代价？** 本章拆解 `SurfaceFlinger::commit()`、`composite()` 与 `CompositionEngine` 的核心裁决流程。

---

## 9.1 `VSync-sf` 主循环：`commit()` 锁存与 `composite()` 编排

**`VSync-sf` 到达 `SurfaceFlinger` 主线程后，渲染合成严格拆成两步：先在 `commit()` 中应用到期的 `Transaction` 并执行 `latchBuffer()` 锁存新帧，再在 `composite()` 中驱动 `CompositionEngine` 完成全屏合成。**

对应 `frameworks/native/services/surfaceflinger/SurfaceFlinger.cpp:1998` 与 `2186` 两大核心入口：
1. **`commit()`（状态更新与锁帧阶段）**：
   - 从各个客户端排队发来的 `Transaction` 队列中，取出已到达生效时间戳的事务并合并到当前状态；
   - 遍历 `mLayersWithQueuedFrames`，对每个带新缓冲的 `BufferStateLayer` 调用 `layer->latchBuffer(visibleRegions, latchTime, expectedPresentTime)`（`SurfaceFlinger.cpp:3618`）——把新 `GraphicBuffer` 正式锁存为当前待显帧，同时更新脏区与可见区域标记 `mVisibleRegionsDirty`；
2. **`composite()`（合成编排阶段）**：
   - 将当前所有可见屏幕（`mDisplays`）及已按 Z-Order 排序的 Layer 列表打包进 `CompositionRefreshArgs`（2189–2220 行），交由 `CompositionEngine::present()` 依次为每块屏幕执行准备与呈递。

---

## 9.2 `CompositionEngine` 裁决：`DEVICE`（硬件）vs `CLIENT`（GPU 降级）

**Android 显示合成的最高性能法则，是尽可能让所有图层走 `DEVICE`（由 HWC 控制的硬件 DPU Overlay 通道直接叠加）；只有当硬件能力兜不住时，才被迫降级为 `CLIENT`（由 SF 动用 GPU `SkiaGLRenderEngine` 先混成一张大图）。**

看 `frameworks/native/services/surfaceflinger/CompositionEngine/src/Output.cpp:995-1012` 的 `Output::prepareFrame()`：

```cpp
void Output::prepareFrame() {
    ...
    std::optional<android::HWComposer::DeviceRequestedChanges> changes;
    bool success = chooseCompositionStrategy(&changes);
    resetCompositionStrategy();
    ...
    if (success) {
        applyCompositionStrategy(changes);
    }
    finishPrepareFrame();
}
```

这里的 `chooseCompositionStrategy()` 会把当前屏幕所有可见图层提交给 **HWC HAL（`validateDisplay`）** 进行“能力预审”。HWC 根据芯片 DPU 硬件真实限制，给每一个 Layer 打上合成标签：

| 合成类型 | 真实执行者 | 典型触发条件 | 功耗与带宽表现 |
| --- | --- | --- | --- |
| **`DEVICE`** | **硬件显示控制器（DPU / Overlay Plane）** | 图层数未超硬件 Plane 上限，且格式/缩放/旋转/混合模式受硬件支持 | **极优**：零 GPU 占用，DPU 扫屏时硬件直读各层 `dma_buf` 现场叠加 |
| **`CLIENT`** | **GPU（`SurfaceFlinger` `SkiaGLRenderEngine`）** | ① 可见 Layer 数量超过硬件 Plane 上限（如只有 4–6 个通道）；② 存在实时高斯模糊（Blur）、复杂圆角/阴影；③ 非硬件支持的矩阵旋转/奇异缩放或 `mDebugDisableHWC` 强制关闭 | **较差**：SF 需占用 GPU 与显存带宽先画出一张全屏 `Framebuffer Target` |
| **`SOLID_COLOR` / `CURSOR`** | 硬件填充 / 光标通道 | 纯色遮罩层（如 Dim 暗背景）或鼠标指针层 | **极优**：不占常规图像缓冲带宽 |

```mermaid
flowchart TD
    SF["VSync-sf → SurfaceFlinger::commit() & composite()"] --> Prep["Output::prepareFrame() → HWC validateDisplay()"]
    Prep --> Split{"各 Layer 是否满足硬件 DPU 约束?"}
    Split -->|"全部满足 (Layer <= Plane上限, 无不支持特效)"| Dev["全走 DEVICE: 零 GPU 合成<br/>直接由 HWC/DPU 硬件叠加"]
    Split -->|"部分或全部超限 (模糊/过多图层/不支持缩放)"| Cli["存在 CLIENT 图层: 触发 GPU 降级"]
    Cli --> RE["SkiaGLRenderEngine::drawLayersInternal()<br/>GPU 将 CLIENT 层混成单张 Target Buffer"]
    RE --> Pres["Output::presentFrame() → HWC presentDisplay()<br/>Target Buffer + 剩余 DEVICE 层一起送内核 DRM"]
    Dev --> Pres
```

---

## 9.3 降级 GPU `SkiaGLRenderEngine` 的真实代价

**一旦存在 `CLIENT` 图层，`SurfaceFlinger` 必须调用 `SkiaGLRenderEngine::drawLayersInternal()`（`frameworks/native/libs/renderengine/skia/SkiaGLRenderEngine.cpp:760`），唤醒 GPU 把所有标记为 `CLIENT` 的图层混成一张全屏 `Framebuffer Target`，再把这张 Target 交给 HWC。**

为什么工程师最怕频繁触发 `CLIENT` 降级合成？因为这会带来三重性能雪崩：
1. **DDR 内存带宽翻倍**：`SkiaGLRenderEngine` 需要把好几个层的 `GraphicBuffer` 全部从 DDR 读进 GPU，算完混合后再把一张全屏大小的 `Framebuffer Target` 写回 DDR，紧接着 DPU 还要再从 DDR 读一次这张 Target 上屏——多出整整一轮全屏读写带宽；
2. **与前台 App 抢占 GPU**：`SurfaceFlinger` 的 `RenderEngine` 和前台游戏、导航或列表滑动共用同一颗 GPU 硬件队列！SF 一占 GPU，App 渲染就排队变慢，引发连环掉帧；
3. **额外产生一层延迟风险**：如果 `RenderEngine` 渲染耗时过长，会导致当周期 `VSync-sf` 错过硬件提交窗口，直接引发 **SurfaceFlinger GPU Deadline Missed** 掉帧（第 12 章）。

> **车机差异提示**：AAOS 车机界面天生“图层多”——主屏幕往往同时常驻底部 Dock、顶部状态栏、侧边空调条、中间导航 `SurfaceView`、悬浮语音球再加弹出的通知横幅。而很多车机 SoC 的 DPU 硬件 Plane 只有 4 到 6 个，一旦多叠一层半透明弹窗或模糊蒙层，整屏立刻从 `DEVICE` 坍塌成全屏 `CLIENT` 合成。车机 UI 优化必须把控制常驻图层数与谨慎使用背景模糊放在首位。

---

## 9.4 实战排查与避坑指南

### 场景 1：如何一眼看出当前屏幕哪些图层被迫降级成了 GPU 合成？
- **现象**：画面其实不复杂，但机器明显发热、GPU 占用率偏高，怀疑触发了 `CLIENT` 合成。
- **根因**：存在超数量图层或触发了 HWC 不支持的圆角/模糊/缩放属性。
- **排查命令**：
  ```bash
  adb shell dumpsys SurfaceFlinger | grep -E "Composition|DEVICE|CLIENT|Display .* HWC layers" -A 15
  ```
  查看 `Composition` 列：正常应尽量全是 `DEVICE`；若看到连续多个连续层变为 `CLIENT`，检查这些层是否带有 `blur`、`cornerRadius`、特殊矩阵变换，或可见层总数是否超过了设备硬件 Plane 上限。
- **结论**：优先合并无意义透明装饰层、去掉非必要实时背景模糊，让更多层回归 `DEVICE`。

### 场景 2：开启“开发者选项 → 停用 HW 叠加层”后发现屏幕不闪/不花了，这说明了什么？
- **现象**：某些花屏或闪烁问题，一旦在开发者选项里打开“停用 HW 叠加层”（对应 `SurfaceFlinger.cpp:2220` 的 `mDebugDisableHWC`），画面立刻正常。
- **根因**：关闭 HW 叠加层强迫所有图层全部降级走 GPU `CLIENT` 合成，只向 HWC 提交唯一一张 `Framebuffer Target`；问题消失说明 App 端原始缓冲和 GPU 合成完全正常，**Bug 100% 落在 HWC HAL、DPU 硬件 Overlay Plane 或内核 DRM 驱动配置上**（第 13 章“三层截帧二分法”的核心利器！）。
- **排查命令**：`adb shell service call SurfaceFlinger 1008 i32 1`（临时开启强制 GPU 合成，`i32 0` 恢复）。
- **结论**：此开关仅用于二分定界排障，绝不能作为量产解决方案（会导致全局功耗与发热飙升）。

---

## 9.5 本章核心要点

1. **两步主循环**：`VSync-sf` 触发 `commit()`（事务合入与 `latchBuffer` 锁帧）→ `composite()`（驱动合成编排）。
2. **`DEVICE` 优先法则**：HWC `validateDisplay()` 评估硬件能力，能走 DPU 硬件 Overlay 就绝不动用 GPU。
3. **`CLIENT` 降级代价高昂**：`SkiaGLRenderEngine` 混成全屏 Target 会倍增 DDR 带宽并与 App 抢占 GPU 算力。

至此，第三卷《缓冲流转与系统合成篇》全部结束。`Output::presentFrame()` 已经拿到了最终要送显的图层栈（各 `DEVICE` 图层 + 可选的一张 `Framebuffer Target`）并调用 `HWComposer::presentDisplay()`。这些图层究竟如何穿过 HWC HAL 进入 Linux 内核的 `DRM/KMS` 原子提交，最终点亮面板的发光二极管？第四卷第 10 章正式揭开底层硬件呈现链路。

---

[← 上一章：第 8 章 渲染层级与透明度真相：从 WMS 到 SF 图层树](08-渲染层级与透明度真相从WMS到SF图层树.md) | [返回总目录](../README.md) | [下一章：第 10 章 HWC 与 Linux 内核 DRM/KMS 原子提交 →](../04-HAL与内核硬件篇/10-HWC与Linux内核DRM-KMS原子提交.md)
