# 第 8 章　合成与HWC

[上一章](../01-图形渲染/07-视频与预览.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-帧呈现与追踪.md)

合成与缓冲区沿用各题注明的平台版本。帧调度见 [VSync](../01-图形渲染/01-VSync.md)。

## 第1节　可见性与遮挡

**Q1: [done] 设置窗口顶部透明时，为什么看到桌面不代表设置窗口的 buffer 包含桌面像素？**

普通硬件加速设置窗口的 buffer 保存该窗口一次绘制的图像。桌面像素通常留在桌面图层的 buffer 中，由 SurfaceFlinger 与设置窗口及系统栏内容合成后显示。

**Q2: [done] WMS 遮挡判断为何不同于逐帧可见区域？**

WMS 判断 Activity 的目标可见性，SurfaceFlinger 判断当前输出中各图层实际可贡献的区域。前者可在转场动画前决定隐藏下层，后者仍会按每帧图层状态处理。

1. **WMS**：全屏上层任务被判为不透明时，Launcher 的目标可见性可能变为 false。该判断依据容器及 Activity 状态，不逐像素读取上层 buffer。
2. **SurfaceFlinger**：逐层检查图层自身可见性，从可见区域中扣除上方不透明区域，并裁剪到输出边界。部分遮挡只移除被覆盖的部分。
3. **动画中的结果**：设置窗口从底部滑入时，若 Launcher 的退出动画仍保持其 Surface 显示，设置窗口尚未覆盖的顶部可能继续显示桌面。这与 Launcher 最终目标不可见并不矛盾。

窗口声明不透明也不等于合成层一定为 opaque。图层的格式、opaque 标志、alpha、圆角和变换都可能影响合成侧判断。依据：Android 13 的 TaskFragment.getVisibility、WindowState.isOnScreen 和 Output.ensureOutputLayerIfVisible。

**Q3: [learning] Android 13 的窗口和缓冲如何交给合成器？**

Surface 是应用的绘制入口，SurfaceControl 用于控制图层，buffer 保存像素。普通硬件加速窗口的 BLAST 路径通过事务传递图层状态、buffer 和同步信息，SurfaceFlinger 接收后再决定何时用于合成。

1. **建立窗口**：ViewRootImpl 发起 relayout。WMS 创建窗口 SurfaceControl，并将控制对象回传应用。ViewRootImpl 根据它建立或更新 BLASTBufferQueue 及绘制用 Surface。
2. **生产内容**：View 树准备绘制内容，RenderThread 从 BufferQueue 获取可用 buffer，绘制并提交。提交表示生产端交出内容，不表示屏幕已显示。
3. **传递与同步**：BLASTBufferQueue acquire 已提交的 buffer，经 Transaction.setBuffer 关联 SurfaceControl，并携带 acquire fence、帧号和释放回调。fence 约束读写时机，避免内容未完成即读取或尚在使用时复写。
4. **合成与复用**：SurfaceFlinger 处理事务并锁存可用内容，再对可见层选择合成方式。buffer 用完后按释放信号归还，应用可在以后复用。BLAST 传递 slot、buffer 句柄、元数据和同步对象；像素留在共享 GraphicBuffer 内存中，不经 Binder 复制。

一个队列可使用多张 buffer，以便绘制和消费交错。实际分配数不是固定三张，SurfaceView 也可有独立队列。依据：Android 13 的 ViewRootImpl.updateBlastSurfaceIfNeeded、WindowManagerService.createSurfaceControl、BLASTBufferQueue.acquireNextBufferLocked 和 SurfaceFlinger。

**Q4: [learning] Android 的图形 buffer 是什么，与窗口和屏幕画面是什么关系？**

图形 buffer 是用于保存图像像素的内存对象。对普通设置主窗口来说，一张窗口内容 buffer 保存该窗口一次绘制产生的像素，不是 Activity 对象，也不是 Home 和 SystemUI 合成后的完整屏幕画面。

1. **尺寸**：buffer 通常按窗口 Surface 尺寸分配。窗口 frame 为 1280 × 720 且没有额外边距或缩放时，常规窗口 buffer 通常也是该尺寸，顶部可包含状态栏所在的像素位置。
2. **像素来源**：设置窗口顶部透明且 Home 图层仍可见时，合成后的屏幕可以看到 Home。Home 像素仍来自 Home 图层，除非应用主动复制并画进设置窗口。
3. **数量与复用**：BufferQueue 可协调多张 buffer，使应用绘制下一帧时图形系统继续使用之前提交的内容。允许上限与实际已分配数量不同，不能假定每个窗口固定两张或三张。
4. **其他内存**：SurfaceView 可有独立队列。GPU 合成还可能生成单独的 client target。buffer 也不是操作系统的一个内存页，物理分配方式由设备决定。

例如 1280 × 720 的 RGBA_8888 图像按每像素 4 字节计算约 3.69 MB，实际占用还受 stride 和分配方式影响。依据：Android 13 的 WindowLayout.computeSurfaceSize、BLASTBufferQueue 和 GraphicBufferAllocator。

**Q5: [learning] 屏幕上仍显示的静止页面一定每帧重新绘制和 GPU 合成吗？**

不一定。屏幕能持续显示上一次呈现的画面，不代表应用每帧都生成新 buffer，也不代表 GPU 每帧重新合成该页面。

1. **应用绘制**：页面内容没有变化时，应用可以不提交新 buffer。之前的图层内容仍可能被显示系统使用。
2. **合成执行**：画面无更新时，系统可能不产生新的合成工作。需要合成时，图层还可能由硬件合成器处理，或在满足条件时复用 client composition 结果。
3. **其他图层变化**：即使桌面本身没有更新，上层窗口动画也可能改变合成请求。桌面是否重新参与 GPU 合成取决于图层可见区域、缓存和设备合成策略。

判断页面是否正在绘制、当前帧是否参与合成及是否使用 GPU，应分别查看应用帧、图层 trace 和合成方式。屏幕截图或图层名称列表不能单独证明上述过程。依据：Android 13 的 Output.beginFrame 与 composeSurfaces。

## 第2节　帧提交与图形负载

**Q6: [learning] 一帧从 UI 线程结束到屏幕显示要经过哪些彼此独立的完成边界？**

至少五个边界彼此独立：UI 线程结束、RenderThread 提交命令（submit）、GPU completion（GPU 完成本批工作）、buffer queue（`queueBuffer()` 入队）与 present（把显示帧提交给显示设备）。任何一个边界迟到都可能让画面错过目标周期，所以“主线程不忙”不能证明 GPU 没有拖慢出帧。看到 GPU busy 升高，第一步是确认这批 workload 属于谁：普通 View/Compose 走 App 进程的 HWUI RenderThread（SkiaOpenGL 或 SkiaVulkan）。SurfaceView 上的视频或游戏由 codec、Camera 或独立引擎提交。SurfaceFlinger 的 CLIENT composition 由 RenderEngine 在 SF 进程内执行。HWC 的 DEVICE composition 不一定经过通用 GPU。页面里有 `TextureView` 时，内容先被外部 Producer 生产一次、再被宿主 HWUI 采样一次，宿主 RenderThread 不能代表全部内容。验证顺序上应先用 Perfetto 的 FrameTimeline 选中目标 SurfaceFrame 与 DisplayFrame，再回追 producer fence 与 GPU submission。GPU 数据缺失时不要用 RenderThread slice 代替 GPU completion。另需注意：GPU counter 的名称、单位与统计范围由设备 producer 在 descriptor 中声明，trace 中出现空的 GPU 轨道也不等于 GPU 空闲，要先核对数据源是否注册。

**Q7: [learning] 首次卡顿就能认定是着色器编译吗？**

不能直接定性，SPIR-V 也不能消除 pipeline compilation jank。从源码到 GPU 可执行状态要经历多个阶段：解析或编译 GLSL、SkSL、AGSL 等着色语言，生成中间表示（Vulkan 用的 SPIR-V 字节码），link program 或组合 pipeline state，驱动针对具体 GPU 生成机器码，创建 pipeline 与 descriptor layout，最后写入进程内或磁盘缓存。Vulkan 的 `vkCreateGraphicsPipelines()` 或首次使用 pipeline 时仍可能完成面向具体硬件的编译。卡顿可能发生在等待编译的 CPU 线程、驱动 worker、RenderThread、游戏引擎的 RHI thread 或 GPU pipeline 切换中，由 backend 和驱动决定，不能简单解释为“GPU 第一次看到 shader 后阻塞”。Android 17 的 HWUI Skia 路径包含 `PersistentGraphicsCache`、`ShaderCache`、`PipelineCache` 与 `CacheManager` 持久缓存，但首次使用新 shader/pipeline 变体、framework/Skia/驱动更新、blend、clip、色彩空间等组合变化、缓存淘汰或损坏都会 miss。确认方法是冷/热两组对比：清理或新安装后首次进入目标效果，再保持同一进程二次进入，比较 compile、link、pipeline creation、cache load/store 与 driver slice。用 AGI 查看受支持帧的 pipeline 与 shader。改变一个 shader/pipeline 维度，看卡顿是否随 cache key 变化复现。首次纹理上传、字形图集、类加载与磁盘 I/O 也会产生“第一次慢、第二次快”的相同形态，不要全部归因 shader。

**Q8: [learning] 已在 OpenGL ES 上稳定运行的项目，什么条件下才值得迁移到 Vulkan？**

迁移价值取决于负载与团队能力，不存在“Vulkan 比 GLES 快固定倍数”的跨设备结论。性能差异来自控制模型：Vulkan 用 command buffer 显式记录命令、pipeline/descriptor/内存显式管理、semaphore/fence/barrier 显式同步，能降低 CPU driver overhead 并支持多线程录制。

代价是生命周期、同步与兼容判断更复杂，若制造出昂贵 barrier、频繁 allocation、pipeline miss 或过多 in-flight work，结果可能比成熟的 GLES 驱动更差。适合迁移的信号：高 draw count、大型材质系统、复杂资源流式加载，以及需要可预测资源管理与多线程命令录制的引擎。

同时团队要能维护 validation、GPU crash dump、设备兼容名单与降级路径，并能管理多帧并行的资源生命周期。已有稳定的 2D、滤镜或轻量 3D 的 GLES 项目通常保持现状，先测 CPU 提交、GPU 执行与维护成本，再决定是否用 ANGLE 做 A/B。

版本节点（平台支持与首发设备要求含义不同）：Vulkan 1.0 从 Android 7（API 24）、1.1 从 Android 9、1.3 成为 Android 13 首发设备基线、1.4 成为 Android 16 首发设备要求。

升级到新系统的旧设备不会自动获得新 GPU 硬件特性，创建 device 前必须查询 physical device 的 version、extension、feature、format 与 queue family。

**Q9: [learning] Android 17 的 Vulkan 能力要求分哪几层？**

要分三层读：CDD 面向 Android 兼容设备，对包含 Vulkan 实现的设备规定最低 API、WSI 与外部同步等要求（强制项与强烈建议项层级不同，例如 present、swapchain 相关扩展是强制，`VK_EXT_present_timing`、`VK_GOOGLE_display_timing` 属建议项）。AOSP 的 `VP_ANDROID_17_requirements.json` 只约束 Android 17 首发或重新进行 Google Requirements Freeze 的芯片组（Vulkan 1.4.335 及该代芯片组的强制 feature/extension 集合）。Android Vulkan Profile（AVP 2025）用带覆盖率统计的能力描述活跃设备生态，适合制定降级策略。三层都不等于单台设备的运行时能力。loader 侧也有条件：AOSP libvulkan 只有在 SurfaceFlinger present timestamp 属性与平台 flag 开启、且 ICD 支持 calibrated timestamps 时才暴露 `VK_EXT_present_timing`。另外普通不可调试应用不能枚举包外 Vulkan layer，也不能被包外实现跟踪或拦截 Vulkan API，只有应用设置 `com.android.graphics.injectLayers.enable=true` 时才放行，这直接影响抓帧与验证层接入。因此版本号适合筛选大范围设备，feature/extension/format 的运行时枚举负责最终决策。

**Q10: [learning] 怎样查询 GPU 性能余量？**

它返回 `[0, 100]` 的 GPU 容量余量估计（API 36），0 表示系统无法再提供更多 GPU 资源。暂时无数据时返回 `Float.NaN`，设备不支持时抛 `UnsupportedOperationException`。官方文档说明每次有效调用至少包含一次同步 Binder transaction，可能超过 1 ms，首次调用或更换参数还可能因延迟初始化更慢，所以不能在 UI 线程、RenderThread 或关键 render loop 中调用或等待。正确做法是放到后台 executor，并用 `getGpuHeadroomMinIntervalMillis()` 读取设备声明的最小采样间隔，保证相邻查询不短于该值——调用频率高于该间隔时可能返回缓存结果。Headroom 是容量估计，不能区分片元、顶点或带宽瓶颈，也不表示某一帧的 GPU duration，应结合系统 thermal status、帧时间、GPU counter 与业务画质档位使用。

## 第3节　栅栏与缓冲队列

**Q11: [learning] acquire、release、present 三类 fence 分别约束什么？**

三类是按接口角色命名的同步边界：acquire fence 由 Producer 随新 buffer 提交，约束 Consumer/SF/HWC 何时可以读取。release fence 由 Consumer 释放旧 buffer 时返回，约束 Producer 何时可以复用。present fence 由 HWC present 按显示、按帧返回给 SF，是本轮显示提交的完成边界（物理屏是出现在屏幕上的完成点，虚拟显示是 output buffer 可安全读取）。名字随观察方变化：`queueBuffer()` 携带的生产完成 fence 在 `QueueBufferInput` 里叫 acquireFence，Producer 侧常称 GPU completion fence。`dequeueBuffer()` 返回的上一位 Owner fence 在 EGL/Vulkan 代码里叫 dequeue fence，站在 Producer 即将写入的视角就是 consumer release fence——描述语义时要注明观察方。边界方面：present fence 很接近显示完成但不是面板光学测量值，不能代替输入到显示延迟测试。fence signal 是单向状态变化，已 signal 不会回到 pending。`sync_file_info.status` 小于 0 表示 error，等待结束不代表 GPU 输出内容有效。`Fence::merge()`（内部 `sync_merge()`）适合表达“等待所有前置工作”，但不应为省一个 fd 而合并无关 fence，那会扩大等待范围并掩盖最慢依赖。`queueBuffer()` 交还的是 slot、buffer 句柄、元数据与同步 fence，不会复制整帧像素。

**Q12: [learning] BufferQueue 的空闲槽能立即写入吗？**

是两个时间点。Android 17 的 `BufferState` 用 dequeue/queue/acquire 计数器加 shared 标志表达状态，普通单 Producer、单 Consumer 路径呈 FREE → dequeue → DEQUEUED → queue → QUEUED → acquire → ACQUIRED → release → FREE 循环。`releaseBuffer()` 把 slot 放回 FREE 集合并保存 release fence，无需先等 fence 完成。下一次 Producer 可能马上 dequeue 到该 slot，同时取得尚未 signal 的 fence，写入前必须等待它或把它导入 GPU 依赖。这样设计把所有权与异步访问解耦：slot 状态描述“所有权归谁”，fence 描述“旧读何时结束”。不等 fence 先归还，可以让 Consumer 不被阻塞、buffer 更快回到可选集合。诊断时要用 `isFree()`、`isDequeued()`、`isQueued()`、`isAcquired()`、`isShared()` 判断当前源码，不能套用旧版互斥 enum。shared buffer mode 下 `mShared` 与各计数可并存且可大于 1，状态不再总是四选一。

**Q13: [learning] “这个 Surface 是三缓冲的”在 Android 17 上为什么不是固定结论？**

buffer 数量由运行时协商决定，“三缓冲”只适合描述常见工作形态。maxBufferCount 约束为 maxAcquiredBufferCount 加 maxDequeuedBufferCount，async 或不可阻塞模式再加 1，最终还受 `mMaxBufferCount` 上限限制。Android 17 的 `BLASTBufferQueue::initialize()` 给 Producer 默认 `setMaxDequeuedBufferCount(2)`，并向 SurfaceComposer 查询最大刷新率下建议的 acquired 数——SurfaceFlinger 按 present latency 与刷新周期计算建议值，其 release 信息还携带当前刷新率对应的 acquired 数。实际可用深度还取决于 DEQUEUED、QUEUED、ACQUIRED 的实时数量、BLAST 暂存的 pending release、buffer 是否需要重分配、release fence 的完成时间。另外 `BufferQueueCore` 默认准备 64 个 slot 索引，分布在 mFreeSlots（未绑定 buffer）、mFreeBuffers（仍绑定旧 buffer）、mUnusedSlots、mActiveBuffers 四类容器——64 是索引容量，不代表已分配 64 块内存。普通 `dequeueBuffer()` 优先复用 mFreeBuffers 里已分配的对象，无可复用对象且允许分配时才在 mFreeSlots 上创建新 `GraphicBuffer`。所以看到三个 buffer 只能说“三缓冲工作形态”，不能反推所有 Surface 都固定三块，也不能把 slot 复用当作 vendor 显存池。

**Q14: [learning] 应用窗口的 dequeueBuffer 在哪里等待可用缓冲区？**

至少区分三种结果：一是历史标志已入队且 dequeued 数达到上限，直接返回 `INVALID_OPERATION`——这是调用状态不合法，不需要等待 Consumer release。二是没有满足条件的 free slot，async/non-blocking 模式下返回 `WOULD_BLOCK`，其余进入等待，配置超时时可能返回 `TIMED_OUT`。三是真正在等 Consumer 释放。把三者都归为“背压”会得出错误结论——背压专指下游消费不及使上游不能继续生产，需要返回码、Surface 模式、slot 数量与 Consumer 进度共同证明。标准 App Window 还要按 BLAST 专属路径分析：Android 17 的 `BBQBufferQueueProducer::waitForBufferRelease()` 释放 core mutex 后，用 epoll 在 `BufferReleaseChannel` 上同时监听 SF 的 buffer release 消息与本地 interrupt，而不是经典 `mDequeueCondition` 条件变量。release callback 携带 `ReleaseCallbackId`、release fence 与当前刷新率的 acquired 数。因此一条较长的 dequeue slice 不能只按 `mCore->mMutex` 被占用来解释，通用 BufferQueue 与 BLAST 的等待方式要分开分析。

**Q15: [learning] Android 17 中 BLAST 如何提交缓冲区？**

`queueBuffer()` 只完成 Producer 侧提交，其后还可能发生：GPU 继续执行写入命令。App 进程内的 BLAST acquire `BufferItem`，再用 `Transaction::setBuffer()` 把 buffer、acquire fence、frame number 打包进 SurfaceControl transaction。merge 后 `apply()` 到 SurfaceFlinger。此时 SF 可能尚未 latch，HWC 也可能尚未 present。所以“App 是 Producer、SF 直接消费 BufferQueue”只适用于历史或独立 Surface 模型——Android 17 标准 App Window 的 Consumer 在 App 进程内的 BLAST，SF 接收的是带 buffer 与 fence 的图层事务。

**Q16: [learning] 如何估算 RGBA_8888 缓冲区占用？**

两者都不能。width × height × 4 只是线性紧密排列的下界：实际 allocation 还受 stride（相邻两行起点之间的字节跨度）、对齐、layer count、格式、压缩 modifier、metadata、保护属性与 allocator 实现影响。16 KB page 设备上内核 dma-heap 会把最终长度按页向上对齐，但这发生在 Gralloc 决定 stride 与布局之后，不能反推所有 GraphicBuffer 的 stride 都是 16 KB 倍数。跨进程时 `GraphicBuffer` 走 flatten/unflatten：Binder 传递尺寸、格式、usage 等基础整数与 fd 引用，像素 payload 不复制。接收端 unflatten 校验后调用 `GraphicBufferMapper::importBuffer()` 得到本进程可用的 imported handle，fd 传递成功不等于 import 一定成功（vendor metadata 不兼容、资源不足都可能失败）。BufferQueue 两端按 slot 缓存 buffer，稳定阶段每帧只传 slot、fence 与帧元数据，不重传 handle。分配请求由 `BufferDescriptorInfo`（宽高、layer count、format、usage）驱动，应用应先用 `AHardwareBuffer_isSupported()` 验证 format 与 usage 组合，不要依赖未公开的物理布局。同一 dma-buf 被多进程导入时按进程相加会重复统计，应按 fdinfo/sysfs 中的 inode 去重。

以 1080 × 2400 为例，紧凑像素为 10,368,000 字节。若实际每行按 1088 像素分配，则需按实际行跨度重算，再核对缓冲数量和额外元数据。

## 第4节　图层事务与合成决策

**Q17: [learning] Android 17 的合成主循环如何分工？**

Android 14 起 `Scheduler::onFrameSignal()` 统一帧入口：先为 pacesetter display 与 follower display 计算 FrameTarget，再依次调用 compositor 的 `commit()` 与 `composite()`。Android 13 起 MessageQueue 直接进入 commit/composite，而 Android 12 的 `onMessageReceived()` 用 INVALIDATE/REFRESH 消息模型，读旧 Trace 必须按版本切换方法名。`commit()` 准备本帧状态：处理 display mode transition 与 HWC backpressure、为 FrameTimeline 记录 SF wake-up、收集筛选并应用 transaction、更新 FrontEnd 状态与 snapshot、latch 新 buffer、判断 `mustComposite`。`composite()` 才把 snapshot 交给 CompositionEngine 的 Output，走可见层重建、`prepareFrame()` 的 CLIENT/DEVICE 策略选择、必要的 RenderEngine client target，最后 `presentFrameAndReleaseLayers()`。commit 返回 false 可能只是本轮没有需要提交到显示的变化，也可能受 mode set 或 backpressure 分支影响，所以没有 composite slice 不能自动归为丢帧。commit 变长时还要区分 transaction 数量、Layer 创建销毁、层级/几何变化、buffer latch 与锁等待。

**Q18: [learning] SurfaceFlinger FrontEnd 的五个对象分别管什么？**

五个对象分工：`TransactionHandler` 按 applyToken 排队，并用 timeline、buffer、barrier 过滤器决定本轮可应用的事务。`LayerLifecycleManager` 维护 `RequestedLayerState`（客户端请求合并后的服务端状态）与 layer 生命周期。`LayerHierarchyBuilder` 用图表达 parent、relative Z、mirror 关系。`LayerSnapshotBuilder` 把请求状态按 traversal path 计算成 z-order 排列的 `LayerSnapshot`。CompositionEngine 按 snapshot 为每个 Display 合成。三句话对应三个边界：进入 RequestedLayerState 只是请求状态更新。latch 是把就绪 buffer 接入图层状态，内容仍受 acquire fence 保护。present 还要经过 CompositionEngine、HWC 与显示设备。Android 17 的 FrontEnd 与 legacy Layer 共存：buffer latch、release callback 与部分历史行为仍由对应 Layer 执行 `latchBufferImpl()`，不要假设 legacy 路径已删除。snapshot 更新有 fast path——只有 Content 或 Buffer 变化时增量合并对应 snapshot。但 position、crop、alpha、parent 等字段可能影响子节点或可见区域，“只更新 buffer 更便宜”不能扩写成所有属性更新都只改一个对象。

**Q19: [learning] Android 17 的 LocklessQueue 覆盖哪些操作？**

只覆盖事务入口的 MPSC 交接：Binder 线程把 `QueuedTransactionState` 用 CAS 头插推入 `TransactionHandler` 的 LocklessQueue，SF 主线程用 `exchange` 一次接管整批节点并反转链表恢复入队次序。该入口 Android 14 进入这条路径，Android 16 起元素为 QueuedTransactionState。它不满足 wait-free：CAS 在竞争下会重试，节点每次 push/pop 都有 `new/delete`，高竞争时消耗 CPU 与 cache coherence 带宽。SurfaceFlinger 主流程的 created layers、stalled 信息、display state 与 snapshot 共享状态仍在 `mCreatedLayersLock`、`mStalledMutex`、`mStateLock` 等锁下。它解决的是多 Binder 线程与 SF 主线程争夺入口 queue mutex 的锁竞争，让主线程一次接管一批事务。没有解决 desiredPresentTime 未到、队首等 acquire fence、barrier 未满足、下游合成变慢等任何就绪问题。收益取决于 Binder producer 数量、事务频率、CPU 拓扑与原有锁冲突程度，没有同设备同场景的对照数据不能写“节省若干毫秒”。

**Q20: [learning] 同一 applyToken 的事务为何会排队？**

Android 17 依次注册三组 readiness filter：timeline 过滤器检查 desiredPresentTime 与本轮 expectedPresentTime 的关系、origin UID 的 VSync cadence 及 `FrameTimelineInfo.vsyncId`，超过一秒的过远未来时间会被忽略以免卡住队列。buffer 过滤器处理 buffer frame barrier、backpressure 与 acquire fence。barrier 过滤器处理 KIND_WAIT/KIND_SIGNAL token。同一 applyToken 内是 FIFO，队首返回 NotReady、NotReadyBarrier 或 NotReadyUnsignaled 后整桶停住（队首阻塞），其他 token 的桶继续扫描。跨 token 的顺序依赖要用显式 barrier 表达。超时方面：buffer frame barrier 从提交时间起 4 秒后忽略，显式 transaction barrier 默认 TTL 5 秒——这是 `android-17.0.0_r1` 的内部实现值，不是 App 可依赖的 API 契约，且两种超时属不同机制。NotReadyUnsignaled 不是忽略 fence：它把满足 AutoSingleLayer 条件的事务记为候选，只有本轮没有其他 ready 事务时才单独取出，后续 RenderEngine 或 HWC 读取像素前仍必须遵守 acquire fence。官方文档对 AutoSingleLayer 的描述一致：Android 13 起默认模式，仅当单 layer 更新且不含 sync transaction 或 geometry change 时允许 latch 尚未 signal 的 buffer。`flushTransactions()` 还会反复扫描直到等待 barrier 的事务数不再变化，以解析跨 token 的依赖链。

**Q21: [learning] HWC 的 validate 与 presentOrValidate 是什么关系？**

`getDeviceCompositionChanges()` 在没有现存 client composition 且 Composer 支持 expected-present（或已到 earliest-present）时走 presentOrValidate 快路径：返回 PresentSucceeded 表示 present 已在该次调用中完成并直接取得 present fence 与 release fences（validateWasSkipped 为 true）。否则本次调用完成 validate，读取 composition type changes 后由 `acceptChanges()` 接受，存在 CLIENT layer 时先由 RenderEngine 生成 client target 并 `setClientTarget()`，最后走 `presentAndGetReleaseFences()`——分析 trace 时先确认 validateWasSkipped 与 PresentSucceeded 的含义，不能把所有帧画成“validate 后再 present”。同一 Display 的合成结果通常是混合：DEVICE 层由显示硬件 plane 处理，CLIENT 层由 RenderEngine 合成进 client target，还可能包含 SOLID_COLOR、CURSOR、DISPLAY_DECORATION 等类型（Android 17 AIDL Composition 枚举中没有通用 CLIENT_BYPASS）。DEVICE 只表示该层不进入 GPU client target：其他 CLIENT 层、App 渲染与 SF 特效仍占用 GPU，HWC/DPU 自身也有 validate、state programming、fence 与带宽成本。CLIENT 成本取决于 client 层的像素覆盖、格式、色彩转换、blur、shadow 等，不能按 layer 数量换算。某层能否保持 DEVICE 由整屏 layer 集合与设备能力共同决定，没有跨设备固定阈值，要以该帧 HWC validate 结果为准。

AAOS13 的 `CompositionEngine/src/Output.cpp` 经 `HWComposer::getDeviceCompositionChanges()` 协商最终类型。`presentOrValidate()` 的行为分两种情况：

1. 条件满足：可在本次调用完成 present 并取得 fences。
2. 条件不满足：本次只完成 validate、接受 changed types，需要 CLIENT 时由 RenderEngine 生成 client target，再调用 `presentAndGetReleaseFences()`。

快路径省的是单独 validate 与 present 的往返，不是省去逐帧协商。要证明某帧由 DEVICE 转 CLIENT，应对齐该帧 HWC 最终类型的 Layer trace（含 `TRACE_FLAG_COMPOSITION`）或 HWC 日志。`dumpsys` 是状态快照。

## 第5节　图层格式与色彩

**Q22: [learning] 一个 RGBA_1010102 的 buffer 被误标成 sRGB 会怎样？**

像素格式与色彩空间是两个独立属性，误标会产生色偏或策略回退。`Dataspace` 由 Standard、Transfer、Range 三个字段组合（例如 BT2020_PQ 是 BT.2020 原色加 ST 2084 传递函数），描述消费者应如何解释像素。`PixelFormat`/gralloc format 只描述通道布局、位宽与数值类型。一个 RGBA_1010102 buffer 可以被错误标成 sRGB，一个标为 Display P3 的 buffer 也未必是 FP16——格式与 dataspace 必须同时正确，消费者才有机会还原颜色。未标记与误标的后果不同：未标记时系统按兼容规则解释，结果取决于入口与版本。误标为 sRGB 时 P3 数值按较小色域解释，误标为 P3 时 sRGB 数值按较大色域解释。只改 metadata 不转换像素通常直接产生色偏。缺少或错误 dataspace 还可能让 HDR 传递函数按 SDR 处理压坏高光、HWC 匹配不到能力而改变合成策略、截图与外接屏结果不同。排查色偏时，第一项证据应是 buffer 与 layer 的实际 dataspace，而不是图片文件名或应用声明的 colorMode。

**Q23: [learning] “这个 layer 是 HDR”和“显示器当前运行在 HDR 输出模式”是一回事吗？**

不是一回事：前者描述单个 buffer 的语义，后者是整屏决策的结果。`DisplayColorProfile` 从 HWC 能力构造 WCG 与 HLG、HDR10、HDR10+、Dolby Vision 支持，并把期望的 dataspace 与 render intent 匹配到 HWC 支持的 ColorMode 组合，找不到匹配时退到 NATIVE/UNKNOWN。`Output::getBestDataspace()` 遍历当前可见 layer——SDR 默认以 sRGB 起步，Display P3 内容可以把输出提升到 P3，scRGB、BT.2020 内容可选择 Display BT.2020，PQ 或 HLG layer 记录 HDR 候选 dataspace，同时存在 PQ 与 HLG 时 Android 17 实现通常选 PQ。随后 `pickColorProfile()` 结合 HDR 支持、是否强制 client composition、用户与系统色彩设置得到最终 ColorMode 与 RenderIntent。可见 layer 集合、强制 SDR 设置、镜像目标与 HWC 模式都会改变结果。色彩差异还会影响成本：源 dataspace 与输出 dataspace 不同时，Android 17 的 `composeSurfaces()` 会标记“预计渲染开销较高”并提示提高 GPU 频率，但这不反向成立——dataspace 不同不代表 HWC 一定拒绝 DEVICE，dataspace 相同也不代表没有 GPU 合成。

**Q24: [learning] 如何判断 HDR 色调映射由 HWC 还是 GPU 执行？**

先查合成类型，再核对实际色调映射路径。Android 17 源码中的分支：HWC/DPU 硬件路径——HWC 接受 DEVICE 时按 dataspace、brightness、metadata 与 LUT 处理，不占 RenderEngine shader 时间，但消耗 DPU plane、色彩单元与显示带宽。`libtonemap`——Android 13 引入的 vendor 可配置默认策略，RenderEngine 的 `LinearEffect` 经 EOTF → XYZ → OOTF（含 tone mapping）→ XYZ → OETF 五步生成 SkSL，注入显示峰值、当前亮度、内容峰值与 render intent。Display LUT——Android 16 引入，按 layer 状态或 HWC 请求应用，减少不同合成路径的 HDR 输出差异。AGTM——buffer 带可解析的 ST 2094-50 metadata 且无更高优先级 LUT 时的动态全局 tone mapping。local tone map——`TonemapStrategy::Local`，主要用于截图等非高频输出，`DisplaySettings` 明确提示会有较大的中间分配。互斥关系：已经应用 LUT、AGTM 或 local tone map 后会跳过标准 libtonemap 的重复映射。因此看到 `AGTM` 只能证明该 RenderEngine 分支执行过。看不到它也不能证明没有硬件 tone mapping，因为 HWC 与 DPU 路径不走这段 shader。另外“在线性域处理”只是 shader 的颜色计算方式，不等于系统为每帧额外分配 FP16 中间 buffer，client target 的实际格式由 SurfaceFlinger 与 HWC 配置决定。

**Q25: [learning] 应用想让一段 Ultra HDR 图片获得更多高光余量，正确做法是什么？**

先确认内容确有 gain map（`Bitmap.hasGainmap()`），再把 Window 动态切到 `COLOR_MODE_HDR`，离开该内容后恢复默认模式——不要因少量缩略图让整个页面长期处于 HDR，那会改变 SDR UI 与高光的亮度关系、可能选择更高精度 buffer 并增加功耗。API 35 起用 `Window.setDesiredHdrHeadroom()` 表达期望：0 表示交给系统自动选择，其他有效值表达期望的 targetHdrPeakBrightness 与 targetSdrWhitePoint 之比。官方文档明确它只在窗口使用 `COLOR_MODE_HDR` 时生效，且不影响 SurfaceView 与 SurfaceControl——它们有各自独立的 headroom 与 HDR 能力，API 35 起需单独调用 `SurfaceView.setDesiredHdrHeadroom()`。实际提供的 headroom 受环境光、热状态、面板能力影响，应用应查询 `Display.getHdrSdrRatio()`（API 34）并监听显示变化，不要写死尼特值。`getHighestHdrSdrRatio()`（API 36）返回设备可报告的最高比值。HDR 视频优先用 SurfaceView：它提供独立 Surface，MediaCodec 输出有机会进入 video plane 并直接携带 dataspace 与 HDR metadata。TextureView 会把视频采样进宿主窗口且官方文档说明 HDR 支持受限。但“优先 SurfaceView”不是 overlay 承诺——plane 能力、缩放旋转、HDR/SDR 混合、protected 约束都会让 HWC 逐帧改判。SDR UI 忽明忽暗要查 HDR/SDR ratio 变化、`LayerBrightness` 与 dimming stage，不能只看 sRGB 颜色值。
