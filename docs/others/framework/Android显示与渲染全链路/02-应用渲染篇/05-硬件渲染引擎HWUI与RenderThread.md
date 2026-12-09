# 第 5 章 硬件渲染引擎：`HWUI`、`RenderThread` 与 GPU 提交

第 4 章结束时，UI 线程已经把需要重绘的控件指令录进了 `RenderNode` 树。但在 Android 5.0 之前，UI 线程自己还要亲自把这些指令翻译成 OpenGL 命令发给 GPU，导致动画一卡整个主线程都被拖死。

**现代 Android 引入独立渲染线程 `RenderThread` 后，UI 线程究竟在哪一步与 `RenderThread` 交接？为什么交接时 UI 线程还要被短暂阻塞一下，而交接完之后又可以不等 GPU 画完就直接返回？为什么新页面首次弹出时经常比后面多卡一两帧？** 本章追入 `HWUI`（`frameworks/base/libs/hwui/`）的 `RenderProxy`、`DrawFrameTask` 与 `SkiaOpenGLPipeline` 源码。

---

## 5.1 跨线程锁帧交接：`syncFrameState()` 与并行流水线

**`ThreadedRenderer` 通过 `RenderProxy::syncAndDrawFrame()` 向 `RenderThread` 投递任务；UI 线程会阻塞等待 `syncFrameState()` 完成属性与 DisplayList 同步，随后立刻被唤醒解锁，实现与 GPU 渲染的并行。**

看 `frameworks/base/libs/hwui/renderthread/DrawFrameTask.cpp:125-168` 的核心交接代码：

```cpp
int DrawFrameTask::drawFrame() {
    ...
    postAndWait(); // 向 RenderThread 投递任务并阻塞等待 mSignal
    return mSyncResult;
}

void DrawFrameTask::run() {
    ...
    bool canUnblockUiThread;
    {
        TreeInfo info(TreeInfo::MODE_FULL, *mContext);
        ...
        canUnblockUiThread = syncFrameState(info);
        ...
    }
    ...
    if (canUnblockUiThread) {
        unblockUiThread(); // 唤醒 UI 线程！下面才真正开始调用 GPU 绘制
    }
```

这个设计极其精妙，直接决定了 Perfetto 上这两条线程的协作形态：
1. **为什么要短暂锁住 UI 线程（`postAndWait`）？** 因为 UI 线程接下来马上要去处理下一帧的输入和布局，可能会修改 `RenderNode` 树。所以 `RenderThread` 必须在 `syncFrameState()` 里把 UI 线程刚录好的脏 `RenderNode` 属性、位图引用（Bitmap Texture）和 DisplayList 快速拷贝/同步到自己的渲染侧树中；
2. **为什么同步完立刻 `unblockUiThread()`？** 只要状态同步完成，UI 线程就可以**立刻恢复自由**去响应下一帧（或执行 Ripple 动画以外的业务），而真正耗时的 `CanvasContext::draw()` → GPU 命令构建与提交全部留在 `RenderThread` 独立异步完成！
3. **例外情况（Texture Upload 卡住主线程）**：如果业务代码在这一帧塞了一张未经解码或超大尺寸的 `Bitmap`，`syncFrameState()` 阶段可能需要同步把位图纹理上传到 GPU 显存，从而拉长锁帧时间，导致在 Perfetto 里看到 UI 线程被 `DrawFrameTask` 拖住。

```mermaid
sequenceDiagram
    participant UI as "UI Thread (主线程)"
    participant RT as "RenderThread (HWUI)"
    participant GPU as "GPU 硬件队列"

    UI->>UI: "performTraversals() 录制 RenderNode"
    UI->>RT: "RenderProxy::syncAndDrawFrame() → mSignal.wait()"
    activate RT
    RT->>RT: "syncFrameState() 同步脏节点与纹理"
    RT-->>UI: "unblockUiThread() 唤醒释放主线程!"
    Note over UI: "UI 线程可提前自由处理消息"
    RT->>RT: "CanvasContext::draw() → dequeueBuffer 拿画布"
    RT->>GPU: "SkiaPipeline::draw() + flushAndSubmit()"
    RT->>GPU: "swapBuffers() 打包提交 (生成 AcquireFence, 异步返回)"
    deactivate RT
```

---

## 5.2 `CanvasContext` 与 `SkiaPipeline`：从 `RenderNode` 到 GPU 指令

**唤醒 UI 线程后，`CanvasContext::draw()` 通过 `SkiaOpenGLPipeline`（或 `SkiaVulkanPipeline`）拿到可写 `Frame` 画布，将树形 `RenderNode` 转换为 Skia GPU 绘制指令并刷新提交。**

在 Android 13 的 `HWUI` 中，底层统一采用 **Skia** 作为图形引擎（通过 `GrContext` 桥接 OpenGL ES 或 Vulkan 驱动）。看 `frameworks/base/libs/hwui/pipeline/skia/SkiaOpenGLPipeline.cpp:75-119` 的绘制核心：

```cpp
SkColorType colorType = getSurfaceColorType();
GrGLFramebufferInfo fboInfo;
fboInfo.fFBOID = 0; // 绑定当前窗口的默认帧缓冲
...
GrBackendRenderTarget backendRT(frame.width(), frame.height(), 0, STENCIL_BUFFER_SIZE, fboInfo);
sk_sp<SkSurface> surface(SkSurface::MakeFromBackendRenderTarget(
        mRenderThread.getGrContext(), backendRT, this->getSurfaceOrigin(), colorType,
        mSurfaceColorSpace, &props));

LightingInfo::updateLighting(lightGeometry, lightInfo);
renderFrame(*layerUpdateQueue, dirty, renderNodes, opaque, contentDrawBounds, surface,
            SkMatrix::I());
...
{
    ATRACE_NAME("flush commands");
    surface->flushAndSubmit();
}
```

这里有三个关键工程点：
1. **脏区域增量绘制（`damageFrame` / `dirty`）**：`HWUI` 只对屏幕发生变化的局部脏矩形区域重新光栅化，而不是傻傻重画整个屏幕，极大节约 GPU 填充率；
2. **着色器（Shader）编译毛刺**：首次绘制带圆角裁剪、阴影或渐变特效的界面时，Skia 需要向 GPU 驱动动态生成并编译 GLSL/SPIR-V 着色器程序，这个过程在 `flushAndSubmit` 阶段耗时可达十几毫秒——**这就是为什么冷启动或新页面首次滑动经常多掉 1–2 帧**；
3. **`RenderThread` 驱动异步动画**：诸如波纹点击效果（`RippleDrawable`）与 `RenderNodeAnimator`，在 `syncFrameState()` 阶段会直接把动画控制权交给 `RenderThread`，即使主线程此时正在卡顿加载数据，按钮波纹依然能以满帧丝滑运行！

---

## 5.3 `swapBuffers()` 与 `AcquireFence` 签发

**`SkiaPipeline::draw()` 执行完 `flushAndSubmit()` 后，`CanvasContext::draw()` 调用 `swapBuffers()`（`CanvasContext.cpp:547`）——注意此时 GPU 往往还没画完，驱动只是把命令塞进硬件队列、签发一枚 `AcquireFence` 便立刻交还控制权。**

随后，`eglSwapBuffers` / Vulkan `vkQueuePresentKHR` 将画布连同这枚未触发的 `AcquireFence` 一起调用 `queueBuffer()` 推进 `BLASTBufferQueue`（第 7 章）。正是因为 CPU 不阻塞死等 GPU 光栅化完成，整个渲染管线才能跑出高帧率流水线；而一旦在 `CanvasContext::draw()` 内部因为缓冲池耗尽卡在了 `dequeueBuffer` 等待消费者归还画布，Perfetto 上就会出现经典的 `dequeueBuffer` 长条阻塞。

> **车机差异提示**：车机中控冷启动后第一次打开导航、3D 车模卡片或毛玻璃空调弹窗时，很容易遭遇 Shader 编译掉帧。AAOS 系统通常会预编译并持久化共享着色器缓存（`RenderPipeline` disk shader cache），工程上也应避免首屏瞬间堆砌过多不同参数的阴影与高斯模糊。

---

## 5.4 实战排查与避坑指南

### 场景 1：Perfetto 上看到 `UI Thread` 被 `DrawFrameTask` 卡住几十毫秒
- **现象**：主线程 `onMeasure`/`onDraw` 自身耗时很短，但卡在了 `syncAndDrawFrame` 等待 `RenderThread` 返回。
- **根因**：① 在 `RenderNode` 同步阶段发生了超大纹理上传（Bitmap 宽高远超控件尺寸）；② `RenderThread` 上一帧卡死或正阻塞在 `dequeueBuffer`，导致 `RenderThread` 的消息队列还没轮到执行本次 `DrawFrameTask::run()`（表现为 `syncDelayDuration` 极高）。
- **排查命令**：在 Perfetto 中同时展开 `UI Thread` 的 `DrawFrameTask` 与 `RenderThread` 的 `DrawFrames` / `dequeueBuffer` / `upload` 切片。
- **结论**：大图片解码务必按目标 View 尺寸降采样（`inSampleSize`）；若是 `dequeueBuffer` 排队，则顺着第 7、9、12 章排查下游 SF/HWC 是否阻塞。

### 场景 2：列表首次滑动某张新卡片时突然掉 2 帧，再滑回来完全不掉帧
- **现象**：同一套列表只在首次曝光某个带复杂圆角、渐变或阴影的卡片时掉帧，复滑丝滑如初。
- **根因**：首次绘制触发 Skia 动态编译新的 GPU Shader（Perfetto 中可见 `flush commands` 下有大量 `compile` / `link` 耗时），编译完进入内存/磁盘缓存后，后续帧直接命中缓存。
- **排查命令**：`adb shell dumpsys gfxinfo <pkg>` 查看 `Command Issue` 与 `Flush` 阶段耗时峰值。
- **结论**：尽量复用统一的圆角/阴影样式，避免动态生成大量不同参数的 Shader 变体，或在启动空闲期做轻量预热。

---

## 5.5 本章核心要点

1. **锁帧同步即释放**：`DrawFrameTask` 通过 `syncFrameState()` 完成跨线程树同步后立刻 `unblockUiThread()`，让 UI 线程与 GPU 渲染并行。
2. **`SkiaPipeline` 翻译指令**：`SkiaOpenGLPipeline` / `SkiaVulkanPipeline` 把 `RenderNode` 转换为 GPU 命令并 `flushAndSubmit()`，注意首次 Shader 编译毛刺。
3. **异步 `AcquireFence` 签发**：`swapBuffers()` 不等 GPU 画完，带走未亮灯的 `AcquireFence` 交给 `BLASTBufferQueue` 进入下一阶段。

至此，普通 `View` 和 `Compose` 界面已经画完并送出了帧缓冲。但如果是 4K 视频播放、相机预览或者车机 3D 地图导航，每一帧都要经过主窗口 UI 线程录制、再由 `HWUI` 统一合成，显然太重且无法走视频硬件直通。第 6 章将剖析 `SurfaceView` 与 `TextureView` 这两条独立渲染通道。

---

[← 上一章：第 4 章 帧调度与 UI 线程：Choreographer、ViewRootImpl 与同步屏障](04-帧调度与UI线程Choreographer与同步屏障.md) | [返回总目录](../README.md) | [下一章：第 6 章 独立渲染通道：SurfaceView、TextureView 与 SurfaceControl →](06-独立渲染通道SurfaceView与TextureView.md)
