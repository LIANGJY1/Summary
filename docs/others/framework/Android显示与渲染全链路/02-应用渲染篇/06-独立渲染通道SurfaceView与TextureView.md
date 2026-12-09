# 第 6 章 独立渲染通道：`SurfaceView`、`TextureView` 与 `SurfaceControl`

在开发视频播放器、相机预览、游戏或车机 3D 导航地图时，我们绝不会直接用普通 `View.onDraw()` 一帧帧画视频，而是要在 **`SurfaceView`** 和 **`TextureView`** 之间做出抉择。但工程实践中这两者各有“脾气”：用 `SurfaceView` 放进滑动列表时，边缘经常出现诡异的黑洞或闪烁；而换用 `TextureView` 后动画虽然丝滑了，播放 4K 高清视频时的功耗与发热量却明显升高。

**为什么 `SurfaceView` 能独立于 UI 线程直接在后台子线程渲染，还能直通 HWC 硬件 Overlay？`TextureView` 又是怎么把视频帧变成普通 View 树的一部分、代价是什么？** 本章从 `SurfaceView` 与 `TextureView` 的源码拆清两条通道的本质差异。

---

## 6.1 `SurfaceView` 的“挖洞 + 独立 Layer”真相

**`SurfaceView` 根本不是画在主窗口的画布上——它在 `SurfaceFlinger` 中拥有自己独立的 `SurfaceControl`（子 Layer）与 `BLASTBufferQueue`，只是在主窗口的对应位置“挖了一个透明洞”把它露出来。**

直接看 `frameworks/base/core/java/android/view/SurfaceView.java:1194-1204` 与 `451-474` 的源码设计：
1. **向 SF 申请独立子 Layer**：在 `updateSurface()` 创建表面时，`SurfaceView` 直接通过 `new SurfaceControl.Builder(mSurfaceSession)` 创建了与主窗口独立的 `mSurfaceControl` 与 `mBlastSurfaceControl`，父节点挂在主窗口下方（默认 Z-Order `setLayer(mSubLayer)` 为负数，即位于主窗口之后！）；
2. **在主窗口精准“打洞”**：因为独立 Layer 垫在主窗口后面，如果主窗口不透明不就把它盖住了吗？`SurfaceView` 通过覆写 `gatherTransparentRegion(Region region)`（`SurfaceView.java:451-474`）并在 `draw()` 中调用 `clearSurfaceViewPort(canvas)` 在主窗口的 `DecorView` 上精准抠出一块完全透明的区域：

```java
public boolean gatherTransparentRegion(Region region) {
    if (isAboveParent() || !mDrawFinished) {
        return super.gatherTransparentRegion(region);
    }
    ...
    } else if (region != null) {
        int w = getWidth();
        int h = getHeight();
        if (w>0 && h>0) {
            getLocationInWindow(mLocation);
            int l = mLocation[0];
            int t = mLocation[1];
            region.op(l, t, l+w, t+h, Region.Op.UNION);
        }
    }
    ...
}
```

这套“垫底 + 挖洞”架构带来了三大独门优势：
- **子线程直绘，不卡 UI**：`SurfaceHolder.getSurface()` 对应独立的 `BLASTBufferQueue`，视频解码器（`MediaCodec`）、相机或 OpenGL/Vulkan 游戏引擎可以在子线程疯狂输出 60/120fps 画面，哪怕主线程卡顿，视频照样流畅播放；
- **天然直通 HWC 硬件 Overlay**：因为 `SurfaceView` 在 SurfaceFlinger 眼里是一个独立 Layer，解码器输出的 `YUV` 格式 `GraphicBuffer` 无需经过 GPU 转码采样，可以直接作为单独的 `DEVICE` 图层交给 HWC 硬件 Plane 合成（零 GPU 消耗、支持 DRM 硬件加密视频）；
- **前景控件完美遮盖**：因为 `SurfaceView` 默认位于主窗口之下，你在 XML 里叠在它上面的播放暂停按钮、弹幕或字幕（属于主窗口 View 树）可以正常盖住视频。

```mermaid
flowchart TB
    subgraph SV["SurfaceView: 双 Layer 独立直通"]
        SV_Main["主窗口 Layer (DecorView 挖透明洞, 含控制按钮/弹幕)"]
        SV_Sub["SurfaceView 独立子 Layer (Z = -2, 垫底)"]
        SV_Dec["子线程 / MediaCodec / 游戏引擎直写"] --> SV_Sub
        SV_Sub -->|"直接走 HWC Overlay (零 GPU 拷贝)"| SF1["SurfaceFlinger / HWC"]
        SV_Main --> SF1
    end

    subgraph TV["TextureView: 单 Layer 纹理融合"]
        TV_Dec["MediaCodec / Camera 写入"] --> ST["SurfaceTexture (ImageReader/GL 外部纹理)"]
        ST -->|"GPU 采样拷贝进主窗画布"| TV_Main["主窗口 Layer (HWUI RenderThread)"]
        TV_Main -->|"随主窗口统一合成"| SF2["SurfaceFlinger / HWC"]
    end
```

---

## 6.2 `TextureView` 的“纹理融入”机制与代价

**`TextureView` 不向 `SurfaceFlinger` 申请独立子 Layer，而是内部持有 `SurfaceTexture`，把上游帧转为 GPU 外部纹理（`GL_TEXTURE_EXTERNAL_OES`），交由主窗口 `RenderThread` 作为普通 View 采样绘制。**

在 `frameworks/base/core/java/android/view/TextureView.java` 中，`TextureView` 在硬件加速窗口中才能工作（依赖 `RenderThread` 的 OpenGL/Vulkan 上下文）。当上游生产者（如相机或播放器）往 `SurfaceTexture` 提交一帧后，`SurfaceTexture.updateTexImage()` 将该 `GraphicBuffer` 绑定为一块 GPU 纹理；下一帧主窗口 `HWUI` 遍历到 `TextureView` 时，像画一张普通图片一样把它画进主窗口的 `GraphicBuffer` 中。

这导致了与 `SurfaceView` 截然相反的特性：
- **优势**：因为完全融入了主窗口的 `RenderNode` 树，它天然支持 `setAlpha()`、`setRotation()`、圆角裁剪、放入 `RecyclerView` / `ScrollView` 随列表丝滑滚动，绝不会出现窗口位移不同步导致的黑边；
- **代价**：① **多一次 GPU 纹理采样与内存拷贝**（4K 高清视频下 GPU 负载与功耗显著高于 `SurfaceView`）；② **帧率受主窗口牵连**（必须等主窗口触发 `RenderThread` 重绘才能更新上屏，且不支持 DRM 安全加密视频保护）。

---

## 6.3 `SurfaceView` 为什么容易黑洞/闪烁？同步演进方案

**`SurfaceView` 滑动或缩放时出现黑洞、残影与闪烁，根因在于主窗口 View 树（洞的位置）和独立 `SurfaceView` 子 Layer（画面位置）走的是两条异步通道，到达 SurfaceFlinger 的时间差了 1–2 帧。**

想象一个 `SurfaceView` 放在 `ScrollView` 里快速下滑：主窗口 `RenderThread` 刚把透明洞往下移动了 50 像素并提交；而更新 `SurfaceView` 子 Layer 坐标的 `SurfaceControl.Transaction` 却晚了一拍才到 `SurfaceFlinger`（或反之），那一瞬间的错位就会露出一道刺眼的黑边。

Android 12/13 对此做了重要改进：引入 **`SurfaceSyncer` / `BLAST` 同步事务机制**，允许 `SurfaceView` 在执行几何变换或同步重绘时，将子 Layer 的 `Transaction` 挂载到主窗口 `ViewRootImpl` 的同一次原子提交中（`applyTransactionOnDraw`），大幅缓解了滑动与缩放时的黑洞撕裂；但在极低内存或连续异步解码切换（如切换视频分辨率重配 `Surface`）时，若新帧尚未就绪而旧洞已挖出，依然可能闪烁黑帧。

> **车机差异提示**：在 AAOS 车机中，高德/百度车机导航地图、360 全景环视、电子后视镜和倒车影像几乎清一色采用 **`SurfaceView` 或直接持有 `SurfaceControl`**。一方面为了避免复杂导航语音卡片或列表动画拖垮地图渲染帧率，另一方面让高帧率导航画面直接走 DPU 的 HWC Overlay 通道降低车机芯片发热。车机项目在列表或分屏里嵌 `SurfaceView` 时，务必用 `setZOrderMediaOverlay(true)` 仔细管理多个 `SurfaceView` 的叠放先后。

---

## 6.4 `SurfaceView` vs `TextureView` 核心对照

| 对比维度 | `SurfaceView` | `TextureView` |
| --- | --- | --- |
| **SF 独立 Layer** | **有**（独立 `SurfaceControl` + `BLASTBufferQueue`） | **无**（寄居主窗口 `ViewRootImpl` 画布） |
| **渲染线程与帧率** | 支持独立子线程直绘，不随主窗口卡顿 | 需通过主窗口 `HWUI RenderThread` 重绘上屏 |
| **HWC 硬件 Overlay** | **支持**（零 GPU 拷贝，省电，支持 YUV/DRM 直出） | **不支持**（必须经 GPU 采样画入主窗口） |
| **动画 / 列表滚动 / 圆角** | 弱（异步易黑洞残影，不支持普通 `View` Alpha/旋转变形） | **强**（与普通 `View` 完全一致） |
| **内存与功耗** | 多一套独立 Buffer 池，但合成功耗低 | 少一套窗口管理，但 GPU 拷贝功耗高 |

---

## 6.5 实战排查与避坑指南

### 场景 1：两个 `SurfaceView` 叠在一起时，后添加的却被先添加的盖住了（或完全看不见）
- **现象**：画面里同时放了视频 `SurfaceView` 和画中画/弹幕绘制 `SurfaceView`，遮挡关系完全失控。
- **根因**：`SurfaceView` 默认子层 Z-Order 为 `-2`（`APPLICATION_MEDIA_SUBLAYER`）；多个同层级的 `SurfaceView` 谁盖谁是不确定的，或者被主窗口不透明背景直接挡住。
- **排查命令**：`adb shell dumpsys SurfaceFlinger | grep -E "SurfaceView|z="` 核对两个 `SurfaceView` 图层的 Z-Order 数值与父子关系。
- **结论**：底层视频保留默认，上方叠加的 `SurfaceView` 调用 `setZOrderMediaOverlay(true)`（Z = `-1`，夹在底层 `SurfaceView` 与主窗口之间）；仅当需要完全盖过主窗口所有 UI 时才使用 `setZOrderOnTop(true)`（Z = `+1`）。

### 场景 2：页面刚打开或切后台回来，`SurfaceView` 闪一下纯黑块
- **现象**：视频或相机还没吐出第一帧时，屏幕上先露出一块黑洞，一两百毫秒后才出画面。
- **根因**：`SurfaceView` 在主窗口挖好了透明洞，但独立子 Layer 的 `BLASTBufferQueue` 里还没有任何已提交的 `GraphicBuffer`，SF 合成时透明洞透出背后全黑的壁纸/底色。
- **排查命令**：核对 `SurfaceHolder.Callback.surfaceCreated()` 到首帧 `unlockCanvasAndPost()` / 解码首帧输出之间的时间差。
- **结论**：在首帧真正渲染完成回调（`OnFrameAvailable` / `onRenderingStart`）之前，在主窗口上方盖一层同位置的占位封面图，收到首帧回调后再隐藏封面图。

---

## 6.6 本章核心要点

1. **`SurfaceView` = 独立 Layer + 主窗挖洞**：解耦主线程、直通 HWC 省电且支持加密视频，代价是双通道异步易在滚动/缩放时产生黑边。
2. **`TextureView` = `SurfaceTexture` + 主窗 GPU 采样**：融入 `View` 树、动画与圆角丝滑，代价是额外 GPU 拷贝功耗与受主线程牵连。
3. **Z-Order 三档控制**：默认 `-2`（底）、`setZOrderMediaOverlay` `-1`（中层）、`setZOrderOnTop` `+1`（盖过主窗）。

至此，第二卷《应用渲染篇》全部完成！无论是主窗口的 `HWUI RenderThread`，还是 `SurfaceView` 的独立子线程，它们画好的 `GraphicBuffer` 和 `AcquireFence` 最终都要打包送往 `SurfaceFlinger`。Android 13 怎么保证“画面像素”和“WMS 窗口尺寸变化”不再错位？第三卷第 7 章将正式揭开 `BLASTBufferQueue` 与原子 `Transaction` 的神秘面纱。

---

[← 上一章：第 5 章 硬件渲染引擎：HWUI、RenderThread 与 GPU 提交](05-硬件渲染引擎HWUI与RenderThread.md) | [返回总目录](../README.md) | [下一章：第 7 章 BLASTBufferQueue 与原子 Transaction →](../03-缓冲流转与系统合成篇/07-BLASTBufferQueue与原子Transaction.md)
