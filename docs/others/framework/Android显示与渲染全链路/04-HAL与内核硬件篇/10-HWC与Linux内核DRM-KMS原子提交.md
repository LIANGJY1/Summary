# 第 10 章 `HWC` 与 Linux 内核 `DRM/KMS` 原子提交

第 9 章结束时，`SurfaceFlinger` 已经通过 `validateDisplay()` 与 HWC 商量好了每个图层的合成策略，也把需要降级的 `CLIENT` 图层混成了 `Framebuffer Target`。但直到这一步，屏幕上的物理像素依然没有发生任何变化。

**这些图层句柄（`dma_buf` fd）和同步栅栏（`AcquireFence`）究竟怎样穿过 HWC HAL 进入 Linux 内核？内核 `DRM/KMS` 里的 `Plane`、`CRTC`、`Encoder`、`Connector` 各自扮演什么角色，又怎样做到多个图层在 VBlank 时刻“一把原子生效”而不发生半屏新半屏旧的撕裂？** 本章从 `HWComposer.cpp` 一直穿入 Linux 5.15 内核 `drivers/gpu/drm/` 源码。

---

## 10.1 `HWComposer` 呈递与 Fence 双向交接

**`SurfaceFlinger` 通过 `HWComposer::presentAndGetReleaseFences()` 调用 HWC HAL 的 `presentDisplay`，在交出本帧图层与 `AcquireFence` 的同时，取回本帧的 `PresentFence` 与上一帧的 `ReleaseFence`。**

直接看 `frameworks/native/services/surfaceflinger/DisplayHardware/HWComposer.cpp:508-535`：

```cpp
status_t HWComposer::presentAndGetReleaseFences(
        HalDisplayId displayId, std::chrono::steady_clock::time_point earliestPresentTime,
        const std::shared_ptr<FenceTime>& previousPresentFence) {
    ...
    auto error = hwcDisplay->present(&displayData.lastPresentFence);
    RETURN_IF_HWC_ERROR_FOR("present", error, displayId, UNKNOWN_ERROR);

    std::unordered_map<HWC2::Layer*, sp<Fence>> releaseFences;
    error = hwcDisplay->getReleaseFences(&releaseFences);
    ...
    displayData.releaseFences = std::move(releaseFences);
    return NO_ERROR;
}
```

这里完成全链路最核心的硬件交接：
1. **交出本帧状态**：此前 `Output::presentFrame()` 已经把每个 `DEVICE` 图层（以及若存在的 GPU `Framebuffer Target`）的 `dma_buf` fd、源裁剪区（`SourceCrop`）、目标位置（`DisplayFrame`）、混合模式（`BlendMode`）与 `AcquireFence` 塞进了 HWC 命令缓冲；
2. **换回 `lastPresentFence`**：这个 Fence 绑定在即将到来的硬件 VBlank 周期上，一旦显示硬件真正把这一批图层切换上屏，内核就会触发它，随后 SF 把它喂给 `VSyncReactor`（第 3 章）和 `FrameTimeline`（第 12 章）；
3. **取回 `releaseFences`**：针对上一帧还在屏幕上展示的旧图层缓冲，HWC 返回对应的 `ReleaseFence`，经过 `SurfaceFlinger` 和 `BLASTBufferQueue` 逐级送回 App 端（第 7 章），告诉生产方“旧画布已安全撤下，可以安心复用”。

---

## 10.2 Linux 内核 `DRM/KMS` 四大硬件抽象

**用户态 HWC HAL（如开源的 `drm_hwcomposer` 或芯片厂商实现）最终通过标准 Linux 内核子系统 `DRM/KMS`（Direct Rendering Manager / Kernel Mode Setting）操纵显示控制器硬件。**

```mermaid
flowchart LR
    HWC["用户态 HWC HAL<br/>drmModeAtomicCommit()"] -->|"ioctl: DRM_IOCTL_MODE_ATOMIC"| UAPI["K: drm_atomic_uapi.c<br/>drm_mode_atomic_ioctl()"]
    UAPI --> Core["K: drm_atomic.c<br/>drm_atomic_check_only() + commit()"]
    Core --> P1["Plane 0 (Primary)<br/>dma_buf: 底层地图/壁纸"]
    Core --> P2["Plane 1 (Overlay)<br/>dma_buf: 应用列表/Target"]
    Core --> P3["Plane 2 (Cursor/Overlay)<br/>dma_buf: 状态栏/车机Dock"]
    P1 & P2 & P3 --> CRTC["CRTC (显示时序控制器)<br/>硬件混合叠加 + 像素时钟/VBlank"]
    CRTC --> Enc["Encoder (编码器)<br/>转 MIPI DSI / eDP / HDMI"]
    Enc --> Conn["Connector (物理接口)<br/>EDID / 热插拔 / 物理面板"]
```

记住这四个内核抽象，硬件层的所有概念瞬间清晰：
- **`DRM Framebuffer` & `Plane`**：每个要直通硬件的 `dma_buf` 在内核注册为 `drm_framebuffer`，绑定到硬件显示控制器（DPU）的一条 **`Plane`** 通道（通常分 Primary 主层、Overlay 叠加层、Cursor 光标层）。每条 Plane 硬件自带裁剪、缩放与简单 Alpha 混合单元——这就是为什么第 9 章说 HWC 能支持的图层数受限于物理 `Plane` 数量；
- **`CRTC`（显示控制核心）**：把多条 `Plane` 传来的像素流按 Z-Order 现场硬件混合成最终像素流，并按分辨率、刷新率、Porch 时序生成精确的扫描同步信号（VBlank 的产生者）；
- **`Encoder`**：把 `CRTC` 输出的数字图像流编码成特定的总线物理协议（如手机常用的 MIPI DSI、笔记本/车机常用的 eDP、DP 或 LVDS）；
- **`Connector`**：代表物理连接器接口，负责检测屏幕热插拔（Hotplug）、读取面板 EDID 参数（分辨率、支持刷新率列表）。

---

## 10.3 `Atomic Commit` 原子提交源码剖析与 `virtio_gpu` 对照

**早期 Linux KMS 只能逐个属性修改寄存器，极易造成“位置改了但缓冲还没换”的撕裂；现代 Android 全部使用 `DRM Atomic Commit`——先把所有 Plane 和 CRTC 的变更装进同一份 `drm_atomic_state`，校验通过后在 VBlank 消隐期一次性切换硬件寄存器。**

看内核入口 `K:drivers/gpu/drm/drm_atomic_uapi.c:1313`（`drm_mode_atomic_ioctl()`）经检查打包后，进入核心提交函数 `K:drivers/gpu/drm/drm_atomic.c:1405-1414`：

```c
int drm_atomic_commit(struct drm_device *dev, struct drm_atomic_state *state)
{
    ...
    ret = drm_atomic_check_only(state);
    if (ret)
        return ret;

    DRM_DEBUG_ATOMIC("committing %p\n", state);

    return config->funcs->atomic_commit(state->dev, state, false);
}
```

这个两阶段模型至关重要：
1. **`drm_atomic_check_only(state)`**：允许用户态先传 `DRM_MODE_ATOMIC_TEST_ONLY` 标志试探硬件是否接得住（HWC 在 `validateDisplay()` 时甚至可以借此试探校验），一旦带宽超限、Plane 不足或格式不支持，直接返回错误而不破坏当前屏幕；
2. **`atomic_commit` 与 `out_fence`**：正式提交时（通常采用非阻塞 `DRM_MODE_ATOMIC_NONBLOCK`），驱动将所有待切换的 `Plane` 寄存器写入硬件影子寄存器（Shadow Register），等到下一个 VBlank 消隐期到来时硬件自动同步生效，触发 `drm_handle_vblank()`（第 3 章），同时引爆关联在 `out_fence_ptr` 上的内核 `dma_fence`——**这正是用户态收到的 `PresentFence`！**

在 Android 模拟器（`emulator_car_x86_64`）上，底层使用 **`virtio_gpu`**（`K:drivers/gpu/drm/virtio/virtgpu_kms.c`）实现了这套标准 DRM/KMS 接口，把来自 guest Android 的 `dma_buf` 与 Atomic Commit 转发给宿主 QEMU 窗口渲染呈现。

> **车机差异提示**：车机中控和副驾屏往往距离 SoC 主板较远，中间隔了一对 **SerDes 串行/解串芯片（如 GMSL / FPD-Link）**。如果车辆启动瞬间电源抖动或线束接触不良导致解串器失锁（Lock Loss），内核 `Connector` 状态异常或驱动报错，屏幕就会出现全黑、雪花噪点或周期性闪烁——这类问题在 `screencap` 里截图是完全正常的（因为 DRM 之前的内存全对！）。

---

## 10.4 实战排查与避坑指南

### 场景 1：如何确认 Android 上层的图层到底有没有真正绑定到内核硬件 `Plane`？
- **现象**：想核实某路视频或 `SurfaceView` 在驱动层到底占了哪条硬件 `Plane`、格式和裁剪坐标对不对。
- **根因**：上层 `dumpsys SurfaceFlinger` 看到的是 SF 的判断，最终硬件生效状态以内核 DRM 状态树为准。
- **排查命令**：
  ```bash
  adb shell cat /sys/kernel/debug/dri/0/state
  adb shell ls /sys/class/drm/
  ```
- **结论**：在 `dri/0/state` 输出中可直接看到每个活跃 `plane[N]` 绑定的 `fb` ID、像素格式（如 `AR24`/`NV12`）、`crtc-pos` 与 `src-pos`，是校验驱动层是否对齐的终极凭证。

### 场景 2：日志出现 `drmModeAtomicCommit failed: -EINVAL` 或 `-EBUSY` 后画面卡死/黑屏
- **现象**：切分辨率、旋转或动态增删图层时，HWC 报错退出或屏幕卡住。
- **根因**：`-EINVAL` 说明传给 `drm_atomic_check_only` 的某项参数违反了芯片硬件约束（例如 Plane 缩放到极限倍数之外、Stride 未对齐或不支持某像素格式）；`-EBUSY` 通常是上一笔非阻塞 Atomic Commit 还没等 VBlank 完成，下一笔又急着强行提交撞车。
- **排查命令**：`adb logcat -s hwcomposer` 及 `adb shell dmesg | grep -i drm` 查看内核态拒绝原因。
- **结论**：先查 `dmesg` 里的 DRM Atomic Check 拒绝日志（开启 `drm.debug` 可精确到具体哪个 Plane 校验失败）。

---

## 10.5 本章核心要点

1. **`HWComposer::presentAndGetReleaseFences()`**：承上启下交出图层与 `AcquireFence`，取回 `PresentFence` 和 `ReleaseFence`。
2. **`DRM/KMS` 四大部件**：`Plane`（图层通道）→ `CRTC`（时序与硬件混合）→ `Encoder`（协议编码）→ `Connector`（物理输出）。
3. **`Atomic Commit` 原子翻页**：先 `drm_atomic_check_only` 校验硬件约束，再通过影子寄存器在 VBlank 时刻同步生效并签发 `PresentFence`。

内核 `DRM/KMS` 已经把像素流送上了物理总线。物理面板到底怎么扫描发光？120Hz 和 LTPO 动态降频是怎么切换的？AAOS 车机一芯多屏又是怎么把仪表、中控和倒车影像隔离开来的？第 11 章走完硬件呈现的最后一公里。

---

[← 上一章：第 9 章 SurfaceFlinger 合成引擎：HWC 与 RenderEngine](../03-缓冲流转与系统合成篇/09-SurfaceFlinger合成引擎HWC与RenderEngine.md) | [返回总目录](../README.md) | [下一章：第 11 章 物理面板扫描、高刷切换与 AAOS 多屏拓扑 →](11-物理面板扫描高刷切换与AAOS多屏拓扑.md)
