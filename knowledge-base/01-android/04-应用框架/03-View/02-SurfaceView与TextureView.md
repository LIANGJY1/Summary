# 第 12 章　SurfaceView与TextureView

[上一章](01-View绘制.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-界面与无障碍.md)

## 第1节　显示层与生命周期

**Q1: [learning] 视频旋转或叠加控件时如何选择 SurfaceView 和 TextureView？**

`SurfaceView` 把内容交给独立 Surface 与 SurfaceFlinger layer，`TextureView` 把 SurfaceTexture 内容作为纹理绘制进宿主窗口。需要独立合成与大面积视频时通常优先评估 SurfaceView。需要普通 View 变换、裁剪和混合时评估 TextureView。

1. **SurfaceView 的层级控制**：`setZOrderOnTop(true)` 把 Surface 放在应用窗口上方，普通 View 通常不能再盖住它。`setZOrderMediaOverlay(true)` 把 Surface 标为媒体 overlay，以控制多个 SurfaceView 之间的相对顺序。两个布尔值默认都为 `false`，省略时按宿主窗口和 SurfaceView 的常规层级工作。
2. **SurfaceView 的代价**：内容不进入父 View 的 display list，旋转、圆角等效果需要结合系统版本与独立图层的裁剪能力验证。Z-below 与宿主窗口合成时需要透明区域协调，`requestTransparentRegion()` 请求系统考虑该区域透明。
3. **TextureView 的能力与代价**：内容作为纹理进入正常 View 绘制，可使用父容器变换与裁剪。每次宿主绘制需要采样并合成输入纹理，增加 GPU 工作、功耗或延迟的可能性。
4. **选择前核对**：视频或全屏内容优先评估 SurfaceView。需要圆角、旋转或与 UI 动画联动时评估 TextureView。车机多屏还要核对 Surface 的目标显示与显示分配策略。

两种 View 的性能取舍受设备、格式、合成器与具体内容影响，应以目标设备 trace 和功耗数据验证。

独立视频图层更适合评估 HDR、安全输出和电视全分辨率播放。独立 layer 只是 overlay 候选条件，缩放、旋转、alpha、HDR/SDR 混合、protected usage、plane 数量与显示带宽都可能让它回到 CLIENT 合成，SurfaceView 不保证每帧硬件合成。

TextureView 的路径是 decoder → SurfaceTexture BufferQueue → 宿主 HWUI/RenderThread → App Window BufferQueue → SurfaceFlinger：换来 View 级旋转、裁剪、alpha、圆角与复杂层叠的灵活度，代价是宿主帧截止点、GPU 纹理采样、App Window 提交以及独立视频 layer 的消失——即使媒体帧率声明正确，宿主 RenderThread 迟到也会拖慢可见出帧节奏。

**Q2: [learning] SurfaceView 的“独立”具体独立在哪里，带来哪些收益，又有哪些不保证？**

`SurfaceView` 独立的是主体像素生产与合成 layer：Producer 写入自己的 Surface、BufferQueue 与 SurfaceFlinger layer，不经宿主窗口 buffer。Activity 窗口转场期间，Surface layer 也可能与宿主窗口分别参与合成，但这不保证内容在 Activity 切换后继续存活。宿主主线程、RenderThread 和控制条等普通 View 仍按常规窗口链路工作。

1. **节奏独立**：内容层可以采用不同于宿主窗口的帧率或生产节奏。
2. **减少宿主采样**：视频或相机等大面积内容可不经宿主 RenderThread 采样，因设备与格式而可能减少 GPU 工作和带宽。
3. **单独评估合成**：SurfaceFlinger 可把内容 layer 交给 HWC 单独评估，满足设备条件时使用 DEVICE composition。
4. **不保证 overlay**：独立 layer 只意味着获得 HWC 单独评估机会，不保证 overlay plane、DEVICE 合成、低功耗或低延迟。全屏条件复杂时也可能使用 CLIENT composition。
5. **宿主卡顿边界**：主线程卡住时，已有 Surface 视频帧可能继续更新，但布局、裁剪、透明洞与控制条可能停在旧状态。

排查时分别确认内容是否继续生产、宿主几何是否更新、本轮采用何种合成，不能仅凭组件名称推断 overlay 或性能结论。

**Q3: [learning] Z-below 的 SurfaceView 为何需要透明区域？**

Z-below 的 SurfaceView 位于宿主窗口下方。宿主窗口若在相同区域继续画不透明像素会遮住内容，因此 framework 让宿主 buffer 对应区域透明以便 SurfaceFlinger 合成下方 layer。`mDrawFinished` 只表示 framework 的 redraw 阶段完成，不证明 Producer 已提交或显示 buffer。

1. **打洞条件**：`gatherTransparentRegion()` 把 SurfaceView 可见矩形并入窗口透明区。绘制阶段在满足条件时通过 `Canvas.punchHole()` 清出矩形、圆角和 alpha 对应区域。AAOS 13 的 SurfaceView.java 可核对相关路径。
2. **打洞结果**：打洞不创建黑色 View，也不复制视频像素，只让 SurfaceFlinger 按 layer 层级合成宿主与内容。
3. **三个 SurfaceControl**：`mSurfaceControl` 是不承载像素的容器层，管理位置、裁剪和层级。`mBlastSurfaceControl` 承载 Producer buffer。`mBackgroundControl` 是下方纯色背景层。
4. **背景显示条件**：AAOS 13 的 `updateBackgroundVisibility()` 只在内容层位于宿主下方、Producer 声明内容不透明的 `OPAQUE` 标志且背景未被禁用时显示背景层。
5. `mDrawFinished` 边界：它表示 framework 认为 redraw 回调阶段结束，不证明 Producer 提交首块 buffer，更不证明 SurfaceFlinger latch 或 display present 已完成。
6. **排查错位**：container 的 position 更新不能证明 content child 已采用新 buffer。把几何事务与内容 buffer 放在同一时间轴检查。Z-above 不需要挖洞，但宿主普通 View 不能盖在内容层上方。

**Q4: [learning] surfaceDestroyed 返回前为何要停止生产帧？**

`surfaceDestroyed()` 返回后，渲染线程不得继续访问对应 Surface。若 Producer 在工作线程或远端服务，回调必须等待旧连接真正停止使用 Surface。只异步发送 stop 消息就返回，会造成回调顺序与生产线程状态不一致，可能引发崩溃、黑屏或新 Surface 首帧异常。

1. **区分生命周期状态**：Activity 可见、View 已 attach、底层 Surface 有效是三种不同状态。Producer 只能在 `surfaceCreated()` 到对应 `surfaceDestroyed()` 之间使用该 Surface。
2. **停止 Producer**：EGL/Vulkan 线程停止对旧 native window 的 swap/present。MediaCodec 或 Camera 撤销旧 output。由调用方负责确认这些 Producer 不再使用旧 Surface。
3. **同步完成再返回**：在 `surfaceDestroyed()` 中使用能等待 detach 完成的协议，确认旧 Surface 不再被使用后再返回。
4. **拆分首帧延迟**：依次测量 ViewRoot 就绪、SurfaceControl/BLAST 创建、callback、Producer connect、首个 buffer queue、layer 可见与 present。不要把整段时间都归给 `surfaceCreated()`。

新 Surface 的创建与旧 Producer 完全停止之间要有明确同步边界。

## 第2节　纹理与图形接口

**Q5: [learning] TextureView 的一帧如何经过两套缓冲队列？**

TextureView 更新要经过输入 SurfaceTexture 的 BufferQueue 和宿主应用窗口的输出缓冲区。Producer 提交输入 buffer 只是第一步。还要等 ViewRoot traversal 与 RenderThread 消费它，再由宿主窗口进入 SurfaceFlinger/HWC 显示链路。

1. **输入队列**：外部 Producer 向 SurfaceTexture 对应的 BufferQueue 提交 buffer。
2. **通知宿主**：新 buffer 触发 `OnFrameAvailableListener`。AAOS 13 中 listener 绑定到 `mAttachInfo` 的 Handler，向 ViewRoot 所在线程投递更新并请求 invalidate。
3. **准备 layer 更新**：宿主 traversal 调用 `TextureView.draw()` 的 `applyUpdate()`，把 native updater 加入 RenderThread 的 pending layer updates。
4. **获取最新输入**：同步阶段 `DeferredLayerUpdater.apply()` 通过 `ASurfaceTexture_dequeueBuffer` 获取最新 AHardwareBuffer。实现可在 AAOS 13 的 DeferredLayerUpdater.cpp 与 TextureView.java 核对。
5. **生成并显示宿主帧**：RenderThread 把输入纹理绘制进新的 App Window buffer，再经 BLAST、SurfaceFlinger 与 HWC 显示。
6. **解释延迟**：消费时会选取最新帧并丢弃尚未消费的旧帧。frame-available 回调若晚于本轮 layer apply，宿主本帧仍可能使用旧输入，直到下一次 draw 才消费新内容。

把 frame-available、宿主 traversal、layer apply 与宿主 draw 对齐，才能判断新输入是否赶上目标宿主帧。

**Q6: [learning] TextureView 的额外成本是什么形态，什么场景不合适，所有权上有哪些易错入口？**

TextureView 的主要额外成本是宿主 RenderThread 采样输入纹理并再次生成 App Window buffer。它通常不是 CPU 逐像素 memcpy，也不固定增加一个刷新周期。回调赶上当前宿主帧时，额外等待可能小于一个周期，错过 layer apply 截止点时才需等后续宿主 draw。

1. **GPU 路径成本**：可能包括 image import、fence 等待、过滤缩放/旋转、颜色转换和宿主 render pass。是否形成瓶颈取决于格式、尺寸、设备与帧时序。
2. **适用场景**：需要普通 View 级旋转、裁剪、滤镜或父子透明混合时，可评估 TextureView。
3. **不适用场景**：要求每个输入帧都被处理或显示时，不应依赖只保留最新帧的路径。可选择 ImageReader 或 MediaCodec buffer 模式等有明确 acquire 语义的接口。
4. **硬件加速与合成边界**：TextureView 只能在硬件加速窗口显示。Producer 继续 queue 不能排除黑屏。SurfaceFlinger 看到最终宿主 layer，不能把 TextureView 矩形独立成 overlay。
5. **SurfaceTexture 所有权**：`onSurfaceTextureDestroyed()` 返回 `true` 时由 TextureView release。返回 `false` 时调用方接管并负责 release。
6. **连接与替换**：同一时刻只能连接一个 Producer。`setSurfaceTexture()` 会释放旧对象且不回调 `onSurfaceTextureDestroyed()`。调用前停止旧 Producer，并从 GL context detach 旧对象。

需要普通 View 混合时评估 TextureView，需要独立节奏、protected 内容或避免宿主采样时评估 SurfaceView。最终以目标设备数据验证。

**Q7: [learning] GLSurfaceView 的两种渲染模式如何触发绘制？**

`RENDERMODE_CONTINUOUSLY` 持续触发绘制，`RENDERMODE_WHEN_DIRTY` 只在收到绘制请求后更新。独立 GLThread 隔离的是渲染执行队列，不会自动解决 Surface 生命周期、业务状态同步或 EGL/GPU 资源同步。

1. `RENDERMODE_CONTINUOUSLY`：Surface 与 EGL context 就绪后，GLThread 持续 draw/swap。帧节奏还受 swap interval、BufferQueue 背压、驱动、Swappy 或业务调度约束，默认不逐帧跟随 Choreographer。
2. `RENDERMODE_WHEN_DIRTY`：只在 `requestRender()` 置位后绘制，适合静态图表和事件驱动内容。漏发请求会停在旧帧，过晚请求会错过目标周期。若未显式设置，模式默认为 CONTINUOUSLY。
3. **Surface 生命周期**：`SurfaceHolder` 创建/销毁及 `onPause()` / `onResume()` 仍会要求 GLThread 停止或重建 EGL 资源。
4. **UI 状态同步**：Renderer 回调读取业务状态时需通过主线程交接或显式同步。`queueEvent()` 只把任务排进 GLThread，不会自动解决状态何时更新。
5. **显示资源恢复**：发生 `EGL_CONTEXT_LOST` 时要重建 context 与 surface，并在 `Renderer.onSurfaceCreated()` 中重建 GL 资源。
6. **共享 context**：多线程共享 context 加载资源时需显式同步 GL 资源可见性。Java 线程的先后不保证 GPU 已完成资源写入。

`WHEN_DIRTY` 要确保每次内容变化都调用 `requestRender()`。持续动画使用 `CONTINUOUSLY` 时仍需管理 pacing。跨线程状态经主线程或明确同步交接。
