# 第 1 章　VSync

[本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-图层与绘制.md)

> 机制按 AAOS13（Android 13）本地源码核对并逐题标注，不在本地树的组件按源材料（Android 17 锚点）转写并标注版本差异。主线：以 Android 17（API 37）源码语境串联「VSync 预测调度 → Choreographer → ViewRootImpl/HWUI → RenderThread/GPU → SurfaceFlinger → 显示」主链路，并覆盖帧率与显示模式决策、硬件层、过度绘制、文本渲染四条支线的机制与边界。BLAST 提交与 A13 全链路时序的既有沉淀见 docs/others/framework/Android显示系统/渲染架构解析.md，VSync 硬件来源与软件时钟的既有沉淀见 docs/others/framework/Android显示系统/Vsync流程.md，本文只补两文未覆盖的增量视角。

## 第1节　显示流程与同步信号

**Q1: [done] 屏幕显示一帧的全流程？**

以 Android 13 普通硬件加速窗口为例，一帧经历应用绘制、buffer 提交、SurfaceFlinger 合成和显示系统呈现。各阶段相互衔接，但不在同一线程或同一时刻完成。

1. **准备布局**：应用需要绘制时由 Choreographer 调度遍历。ViewRootImpl 按需与窗口管理服务执行 relayout，计算窗口范围，再测量和布局 View 树。
2. **绘制与提交**：应用更新绘制指令，RenderThread 和图形处理器将窗口内容绘制到 buffer。buffer 提交给窗口的 BufferQueue。
3. **接收与合成**：BLASTBufferQueue 将 buffer 及同步信息放入 Surface 事务。SurfaceFlinger 接收事务，锁存可用内容，根据图层状态计算可见区域，并与硬件合成器协商合成方式。
4. **显示与复用**：显示系统提交合成结果，面板随后扫描显示。图形系统不再使用旧 buffer 时将其归还，供后续复用。

syncAndDrawFrame 返回只表示 UI 线程与 RenderThread 的相应同步阶段结束，GPU 可能仍在执行。queueBuffer 返回、SurfaceFlinger 锁存和屏幕呈现也是不同完成时刻。静止画面、StartingWindow、SurfaceView 和设备合成策略会改变具体路径。依据：Android 13 的 ViewRootImpl、ThreadedRenderer、BLASTBufferQueue 和 SurfaceFlinger。

**Q2: [done] Android 硬件渲染与软件渲染有何区别，如何选择？**

以 Android 13 普通 View 窗口为例，**硬件渲染由 CPU 上的线程组织绘制，再交 GPU 参与生成像素；软件渲染由 CPU 直接计算像素**。两者都会生成窗口 buffer，交给 SurfaceFlinger 合成。

CPU 和 GPU 是硬件，RenderThread 是运行在 CPU 上的软件线程。它们的分工源于处理器对**单个任务的响应速度**和**大量任务的处理吞吐量**的不同取舍：

1. **CPU（Central Processing Unit，中央处理器）**：典型 CPU 核心使用缓存减少内存等待，使用分支预测和指令调度减少执行中断，适合处理步骤之间有依赖、条件经常变化的任务。例如设置页响应一次点击，需要判断点击位置、查找对应 View、检查开关状态，再决定执行哪个操作。后一步依赖前一步的结果，可同时执行的相同工作很少；交给 GPU 还需提交任务和同步结果，难以发挥其大量并行单元的优势。
2. **GPU（Graphics Processing Unit，图形处理器）**：它安排大量执行单元并行处理数据，在一批任务等待数据时执行其他任务，以提高整体吞吐量。例如给设置页背景叠加半透明遮罩时，大量像素都要根据背景色和遮罩色计算结果，像素间通常可以独立处理，适合并行执行。CPU 也能完成，但这类大量重复计算通常更难充分利用 GPU 那样规模的并行资源。
3. **RenderThread**：Android 硬件加速 UI 框架 HWUI（Hardware UI）中的线程。它在 CPU 上同步渲染状态、组织工作并通过图形后端向 GPU 提交任务，也可驱动部分渲染线程动画。它完成提交或同步不代表 GPU 已经完成绘制。

这是架构侧重点，不是能力禁区：CPU 也能并行计算，GPU 也能处理分支。GPU 的任务过小、依赖较多或同组任务走不同分支时，并行优势可能下降；实际性能还受设备、数据传输和同步成本影响。

以绘制设置页上的蓝色按钮为例，窗口绘制流程如下：

1. **共同准备**：主线程完成按钮的测量和布局。buffer 是保存窗口图像像素的内存，Surface 是应用提交窗口图像的接口。
2. **硬件渲染**：主线程把画按钮等操作记录到 RenderNode 的绘制指令中。RenderThread 同步指令和状态，渲染后端获取窗口 buffer，GPU 等根据指令生成像素。未失效的指令可复用，但复用指令不代表无需重新生成画面。
3. **软件渲染**：ViewRootImpl.drawSoftware 通过 Surface.lockCanvas 获取软件 Canvas，主线程调用 View 的绘制代码，由 CPU 将按钮图形直接计算成 buffer 中的像素，再通过 unlockCanvasAndPost 提交。
4. **系统合成**：SurfaceFlinger 将窗口 buffer 与其他可见图层组合，交由 GPU 或硬件合成器处理后显示。应用使用硬件绘制与系统选择 GPU 合成是两个独立决定。

按场景选择：

1. **普通页面、列表与动画**：优先使用硬件加速。指令复用和 GPU 并行处理通常适合界面绘制，但主线程、GPU 负载、纹理上传和离屏绘制仍可能造成卡顿。
2. **单个 View 的硬件绘制不兼容**：先核对版本与设备并修正绘制方式。仍无法解决时，可对该 View 使用 `setLayerType(View.LAYER_TYPE_SOFTWARE, null)`，先由 CPU 绘制到位图，再合入硬件窗口。位图重绘和上传有成本，这里的 View 层也不是 SurfaceFlinger 图层。
3. **整个 Activity 窗口不兼容**：局部处理无效时，才考虑在 Manifest 的该 Activity 上设置 `android:hardwareAccelerated="false"`。在本地 Android 13 中，application 未声明该属性时，targetSdkVersion 不低于 14 默认启用，Activity 可覆盖应用级设置。窗口标志可在设置内容视图之前请求启用，但不能用来关闭 Manifest 已启用的加速。
4. **位图生成或 CPU 读取图像**：可在 Bitmap 对应的软件 Canvas 上绘制。即使窗口启用硬件加速，该次绘制仍可能是软件路径，应以 Canvas.isHardwareAccelerated() 判断当前画布。
5. **内容稳定的属性动画**：实测后可临时使用 `LAYER_TYPE_HARDWARE` 缓存 View 内容。内容频繁变化时可能反复重建缓存，增加内存和渲染成本，动画结束后可恢复 `LAYER_TYPE_NONE`。
6. **视频、相机或游戏的独立 Surface**：绘制方式由其生产者决定，普通 View 窗口的硬件加速设置不能替代对解码器、CPU 或图形 API 路径的判断。

依据：Android 13 的 ViewRootImpl.drawSoftware、ThreadedRenderer.draw、View.setLayerType、PackageParser 与 WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED；处理器架构参考 NVIDIA《GPU Performance Background》和 Arm《Cortex-A76》技术资料。

**Q3: [learning] View、TextureView 和 SurfaceView 分别绘制到哪里？**

普通 View 与 Compose 内容统一画在 ViewRootImpl 的宿主 Surface 上，由 RenderThread 一次 DrawFrameTask 提交。TextureView 的外部内容（如解码器输出）写入 SurfaceTexture 的 BufferQueue，再被 HWUI 当作纹理在宿主 Surface 上采样合成。

SurfaceView 则拥有独立 Surface 与独立 Layer，内容完全不经宿主 Surface。前提是 ViewRootImpl 在 attach 时向 WindowManager 申请宿主 Surface 并绑定 ThreadedRenderer。

机制上，普通 View 的 RenderNode 全部挂在 RootRenderNode 下，随帧统一绘制。TextureView 因此跟随 View 变换（圆角、缩放、动画都生效），但付出一次纹理采样成本。SurfaceView 的 Z 序由 SurfaceControl 打洞控制，视频解码与游戏的 EGL/Vulkan 可直接渲染到该 Surface，省掉宿主合成路径。

结果与做法：全屏视频用 SurfaceView 最省电省合成。需要与 UI 同步做变换动效（位移、圆角遮罩）用 TextureView。普通列表走默认宿主 Surface 即可，不要为局部内容滥用 TextureView。

**Q4: [learning] VBlank、TE 和应用 VSync 有何区别？**

这是四个不同层的概念：VBlank 是扫描消隐期的物理时窗，TE 是面板向 SoC 发出的 tearing effect 信号，HWC VSync 是 HAL 层向 SF 上报的回调事件，App/SF 的 VSync 是 EventThread 基于预测模型派发的软件唤醒时刻。

机制上，物理层的 VBlank 与 TE 提供真实节拍来源，硬件 VSync 回调（HWC onVsync）把真实节拍送给 SF 用于校准预测模型，预测器再为 app 与 sf 两条 EventThread 各自派发相位可配置的软件 VSync。

App 在 frameTimeNanos 里拿到的是预测值而非硬件中断时间。边界：混用这四个词会让延迟分析差出半个周期甚至整周期。判断对齐关系时「硬件回调是真值、App 时间戳是预测值」。做法：分析抖动先把 HWC VSync 回调时间线作为基准，再看 App 帧时间戳相对它的偏差，而不是直接拿 frameTimeNanos 自比。

## 第2节　图形路径与缓冲管理

**Q5: [learning] 如何定位一帧在哪个阶段丢失？**

渲染责任分三个调度域：App 域（Choreographer 唤醒到 RenderThread 出 buffer）、SF 域（收 Transaction、latch、合成、提交 HWC）、显示域（DRM 翻转与扫描输出），每个域有各自的可观测证据，卡在哪一段就看哪一段的证据缺失或超时。机制上，App 域的证据是 Choreographer#doFrame 与 RenderThread 的 DrawFrame 任务，结束标志是 BLAST 提交 Transaction，SF 侧 trace 中的 `BufferTX - <layer>` 表示 SF 已收到 pending buffer transaction。SF 域的证据是 onMessageInvalidate/onMessageRefresh 对应的 flushTransactionQueues、latchBuffers 与合成提交。显示域的证据是 HWC present 与 DRM atomic commit。三段之间由 fence 传递：acquire fence 证明 App 是否写完 buffer，release fence 证明 SF/HWC 是否已用完 buffer，present fence 证明显示是否采纳了这一帧。做法：把「谁在等谁的 fence」对上号，App 域看 FrameTimeline 的 jank 分类与 FrameInfo 五阶段，SF 域看 SurfaceFlinger 轨道与 BufferTX 时序，显示域看 present fence 信号时间，即可把掉帧归因到具体域，而不是笼统结论「卡了」。

固定一次操作，以同一显示的帧时间线关联应用提交、合成端取帧和显示反馈。若应用已提交但本轮未被选中，继续查缓冲就绪时刻和合成截止点。

**Q6: [learning] Android 图形渲染模型在哪些版本节点发生变化？**

最关键的变化是硬件加速绘制、帧调度与渲染线程分离、buffer/事务提交以及可变刷新率。版本先后如下：

1. **Android 3.0（API 11）**：引入 View 硬件加速和绘制指令记录；这不是默认开启的版本节点。
2. **Android 4.0（API 14）**：对 target API 14 及以上的应用默认启用硬件加速。
3. **Android 4.1（API 16）**：Project Butter 将 Choreographer 与 VSync 帧调度带入应用绘制主链。
4. **Android 5.0（API 21）**：加入 RenderThread，使硬件绘制的同步与提交可与 UI 线程分开。
5. **Android 7.0（API 24）**：公开 FrameMetrics，并提供 Vulkan NDK。
6. **Android 11（API 30）**：提供 BLAST 窗口 buffer 提交路径与 Surface.setFrameRate API；具体设备和窗口路径仍应按构建核实。
7. **Android 12（API 31）**：系统提供 FrameTimeline 帧时序观测。
8. **Android 13（API 33）**：公开 Choreographer 帧时间线回调与 AGSL RuntimeShader。
9. **Android 15 及后续版本**：逐步加入 ARR 与 View/Display 帧率偏好能力；API 36–37 的能力查询和速度映射不能回推到 Android 13。

版本节点的 API 可用性不等于每台设备都实现相同能力：刷新率与 ARR 还取决于 Composer、显示硬件和厂商配置。依据：Android Developers《Hardware acceleration (Views)》、相关 API reference 与各版本 AOSP 图形实现。Skia 后端默认值、ANGLE 可选机制及 BLAST 覆盖范围应按目标版本和设备单独核验，不用单一大版本作推断。

**Q7: [learning] 如何确认 HWUI 实际使用的渲染后端？**

由 HWUI 启动时的 `Properties::peekRenderPipelineType()` 决定：默认 SkiaGL，`debug.hwui.renderer` 设为 skiavulkan（或设备预配置/ANGLE 偏好介入）时走 SkiaVulkan。前提是两条管线共享同一 RenderNode/DisplayList 前端，差异只在后端提交与 fence 处理。机制上，HWUI 读取系统属性与开发者选项选择管线，实例化 SkiaOpenGLPipeline 或 SkiaVulkanPipeline。Android 9 起 skiagl 是默认值，Vulkan 后端长期受驱动兼容性限制未全面默认，Android 15 引入的 ANGLE 是 OpenGL 之上的可选翻译层（prefer_angle 控制），Android 17 语境仍非强制。边界：切换后端不改变上层 Canvas 语义，但会改变 shader 编译时机与 fence 行为，部分 GPU 专属问题只在一个后端出现。做法：复现渲染疑难时可用 `setprop debug.hwui.renderer skiavulkan`（进程重启生效）做两个后端的 A/B 对比，把「框架逻辑问题」与「驱动/后端问题」分开。

**Q8: [learning] BLAST 还使用 BufferQueue 吗？**

存在。BLAST 改变的只是「谁替 App 把 buffer 交给 SF」：App 侧的 BLAST 消费者把渲染完成的 GraphicBuffer 包进 SurfaceControl.Transaction 调 setBuffer() 提交，底层 BufferQueue 的 FREE/DEQUEUED/QUEUED/ACQUIRED 状态机与动态深度管理照旧工作。机制上，传统路径 queueBuffer 会直接触发 SF 侧取用，buffer 与窗口几何属性的提交时序可能错开导致不同步。BLAST 路径把两者合并为原子 Transaction，SF 在 `BufferTX - <layer>` 记录 pending buffer transaction，等下一个合成周期统一 latch。结果是把问题域从「buffer 与属性不同步」转为「Transaction 提交时序与合并策略」。边界：buffer 数量不是固定 3 个，由 `min_undequeued_buffers + 2` 计算得出（典型为 3，随生产者约束可变）。slot 状态迁移仍是分析 buffer 阻塞的基本模型。

## 第3节　刷新率与图层投票

**Q9: [learning] 为什么 60 FPS 仍可能不流畅？**

不等于。FPS 是吞吐量（单位时间提交的帧数），显示刷新率是面板物理扫描频率，present-to-present 间隔是相邻两帧实际上屏的时间差（度量平滑度），input-to-present 是输入事件到其生效帧上屏的延迟（度量跟手度），四者不一致时高 FPS 依然会卡。

机制上，FPS 高但 present 间隔忽长忽短就是抖动，FrameTimeline 用 present 间隔偏离预期帧时长的程度判定 jank。刷新率限制 FPS 上限，但 MRR/ARR 下两者可解耦，60fps 内容在 120Hz 面板上按 2 倍间隔均匀呈现照样平滑。

input-to-present 必须把输入时间戳与目标帧的 vsyncId 对齐才能算准，只看 FPS 完全测不出跟手性。边界与做法：以 present 间隔方差和 FrameTimeline 的 jank 分类作为流畅度主指标，FPS 只做吞吐概览。Perfetto 的 FrameTimeline 轨道可同时观察这四个量。

**Q10: [learning] MRR、ARR、VRR、LTPO 四个词分别指什么，最容易混淆的点在哪？**

MRR 是 Android 11 引入的离散显示模式切换（在多个固定 DisplayMode 之间按约束切换）。ARR 是 Android 15 起引入的自适应刷新率（同一配置内按面板 TE/VSync 的整数分频连续步进）。VRR 是可变刷新率的统称（ARR 实现细节在 AOSP 中也以 vrr 命名）。

LTPO 是面板硬件技术，是前两者能低功耗运行长刷新的物理基础。机制上，MRR 在 Composer 的 mode 集合间切换，跨模式切换可能非无缝，需要 seamlessness 约束保护。ARR 通过 vsyncPeriod 与 minFrameIntervalNs 表达「在 minFrameIntervalNs 之后按 VSync 整数倍呈现」，把帧放在更细的 VSync 网格上，避免频繁跨 mode 切换的功耗与可见闪烁，由 Composer3（v3）提供标准接口。

混淆点常在把 LTPO 当成系统 API、把 ARR 当成厂商私有 VRR，以及以为高刷屏都有 ARR。边界：ARR 要求面板支持 TE 信号与分频步进，不支持时回落 MRR。Android 16 起可用 Display.hasArrSupport() 查询。做法：兼容代码按 hasArrSupport 分支，不要假设所有高刷设备具备 ARR。

**Q11: [learning] 视频播放器如何声明内容帧率，系统如何决定显示模式？**

播放开始或内容切换时，可在承载视频的 Surface 上声明源帧率，让系统把内容节奏纳入显示模式选择。Surface.setFrameRate 是偏好声明，不会限制应用提交帧率，也不保证面板切到请求值。

1. **兼容性参数**：固定帧率视频可用 `FIXED_SOURCE`；一般 UI 用 `DEFAULT`。系统可选择匹配模式，也可按内容与设备能力采用倍频显示。
2. **切换策略**：`CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS` 只接受无缝切换；`CHANGE_FRAME_RATE_ALWAYS` 允许可能可见的切换，适合持续播放且匹配收益明确的内容。
3. **清理声明**：内容停止或 Surface 不再承载该内容时，用 0 清除偏好；不要让失效的 vote 继续影响模式选择。

API 从 Android 11（API 30）提供，调用成功仅表示请求被接受。最终模式仍由系统策略、其他 layer 的 vote、硬件能力和用户设置共同决定。

视频源帧率应按真实值传入，例如 23.976，而不是粗略取整。应用生产帧率、Choreographer 节奏、SurfaceFlinger 合成节奏和面板刷新率是不同量。应分别记录请求值、VSync 间隔与实际显示模式。依据：Android `Surface.setFrameRate` API 文档。非无缝切换策略以目标系统版本 API 定义为准。

**Q12: [learning] Android 15 至 17 如何按运动速度调帧？**

系统对刷新率的投票分显式与启发式两类：显式来自 setFrameRate/setRequestedFrameRate 类 API，启发式来自 SurfaceFlinger 的 LayerHistory 对每层内容更新频率的采样。Android 15 起新增按「内容速度」投票的 API，让快速滚动拉高刷新率、静止降回低刷新率由框架自动完成。

机制上，View.setRequestedFrameRate 支持类别语义（如触摸加速、省电等类别常量），Window 层提供 touch boost 与 power savings 类请求。Android 17 语境补充 setFrameContentVelocity 与 getFrameRateVelocityMapping，把「内容移动速度 → 刷新率档位」的映射交给系统，App 不再手写帧率切换逻辑。

setProducerThrottlingEnabled（API 37）可约束生产者提交节奏。边界：这批 API 是 Android 15（setRequestedFrameRate、Transaction.setFrameTimeline）到 17 逐步加入的版本敏感面，低版本设备上调用需降级。做法：滚动与动画场景优先用类别投票表达意图，只有视频这类固定源内容才用精确帧率。

**Q13: [learning] 多个图层投票冲突时，SurfaceFlinger 如何裁决最终刷新率？**

由 RefreshRateSelector 汇总所有图层的 LayerVoteType 投票（NoVote、Heuristic、ExplicitDefault、ExplicitExactOrMultiple、ExplicitExact、ImplicitExactOrMultiple、Min、Max、Kernel 等 9 类）与各层帧率，先按距离打分筛掉不满足约束的模式，再在剩余模式中结合 seamlessness 选出 desired mode。

机制上，显式投票（ExplicitExact 等）来自 setFrameRate 类 API，Heuristic 来自 LayerHistory 采样，触屏 boost 表现为短时的 Max 投票。打分公式对 min/max 边界投票按 (min/max)² 计分，平方级惩罚意味着精确帧率匹配（Exact）的约束力远强于「不低于」语义，冲突时通常向满足强约束的模式收敛。

边界：投票只产生 desired mode，真正生效还要经过 desired→pending→active 状态机与无缝约束检查，被 EX_SEAMLESS_NOT_ALLOWED/EX_NOT_POSSIBLE 拒绝时停留在 desired。

做法：调试时在 SF trace 中看 RefreshRateSelection 过程与各层 vote 值，先确认投票分布再查约束。

**Q14: [learning] 如何确认目标刷新率已经生效？**

状态机是 desired mode（DisplayModeDirector 依据投票与约束选出）→ pending mode（SF 确认可切换并排程）→ active mode（Composer/HWC 完成实际切换）。验证用 HasDesiredMode、PendingModeFps、ActiveModeFps、RenderRateFps 四个 trace 计数器。机制上，生效路径有两条：走 `setActiveModeWithConstraints()` 时返回 VsyncPeriodChangeTimeline，按时间线异步生效。Composer3 的 DisplayCommand setDisplayMode 则随提交立即 finalize。切换请求被 EX_SEAMLESS_NOT_ALLOWED 或 EX_NOT_POSSIBLE 拒绝时会停在 desired 不前进。结果判读：HasDesiredMode 长期为 1 说明卡在约束或拒绝。ActiveModeFps 已变但 RenderRateFps 没跟上，说明刷新率切了而 App 提交节拍没跟上。PendingModeFps 有值说明切换在排程中。做法：用 Perfetto 观察四个计数器随时间的变化，与投票 API 调用时刻对齐，区分「没投票」「投了没生效」「生效了没用上」三类问题。

**Q15: [learning] Android 17 的 VSync 预测由哪些组件组成，各组件的边界条件是什么？**

VsyncSchedule 由三个组件构成：VSyncPredictor（滑动窗口线性回归，20 条历史样本、最少 6 个样本参与、按 20% 阈值剔除离群）、VSyncReactor（仲裁硬件时钟与软件模型切换）、VSyncDispatchTimerQueue（把回调安排到定时器上精确派发）。

机制上，预测器输入历史 VSync 时间戳，输出下一周期的相位与周期。间隔超过 200ms（kPredictorThreshold）的样本不再参与外推。Reactor 在预测偏差小于约 10% 时不切换时钟源，避免硬件 VSync 频繁开关造成抖动。

定时器派发带 500µs slack 与最小 3ms 间隔约束，防止过于密集的唤醒。无更新需求时 SF 可关闭硬件 VSync 仅靠模型预测，有新回调或模式变化时再开启校准（省电机制）。边界：以上常量是 android-17 源码语境值，跨版本可能调整。

低温/变频场景预测误差增大，靠周期性硬件回调纠偏。做法：排查唤醒时刻异常时，先看硬件 VSync 使能状态与预测偏差 trace，再怀疑业务代码。

## 第4节　帧回调与任务调度

**Q16: [learning] 应用与 SurfaceFlinger 的 VSync 唤醒点为何错开？**

两者从同一节拍派发，但按各自负载用 workDuration/readyDuration 反推提前量：earliest 取 max(lastVsync, now + workDuration + readyDuration)，向预测器询问下一 VSync，再倒推 nextWakeup = nextVsync − workDuration − readyDuration。

App 侧经 EventThread 注册回调，SF 侧走 MessageQueue 的 "sf" 连接。机制上，workDuration 是该域完成工作所需的时长（App 端对应 UI 线程渲染预算，SF 端对应合成预算），readyDuration 是提交后到 VSync 死线的富余，唤醒点因此早于 VSync 两者之和的距离。

两端预算不同，唤醒点自然错开，这正是流水线并行的来源。边界：计数器上 VSync-app/VSync-sf 的出现频率不等于 doFrame 执行次数，EventThread 回调可能丢失或合并，两者解耦。相位偏移属于版本敏感实现细节。做法：把 app/sf 两条轨道的 wakeup 与各自工作段长对齐观察，判断是哪一端的预算溢出导致掉帧。

**Q17: [learning] Choreographer 如何安排一帧内的回调？**

五类回调按固定顺序执行：INPUT → ANIMATION → INSETS_ANIMATION → TRAVERSAL → COMMIT。同一帧内多次 postCallback 会合并进各类型队列，mFrameScheduled 标志保证只请求一次 VSync，回调执行后才清标志。

机制上，doCallbacks 按上述优先级逐队列执行：输入最先保证本帧响应用户。动画更新属性值先于遍历。INSETS 处理系统栏动画。TRAVERSAL 里 ViewRootImpl 执行 performTraversals 完成测量布局绘制。

COMMIT 记录提交完成时机。同步屏障由 ViewRootImpl 在 scheduleTraversals 时插入 MessageQueue，保证 TRAVERSAL 类消息优先于普通消息——加屏障的是 ViewRootImpl 而非 Choreographer。

边界：某类队列执行过久时，doCallbacks 会把后续类型顺延到下一 VSync（reschedule 逻辑），这是掉帧的一种内部形态，表现为某帧缺失后半段回调。做法：自定义动画统一走 Choreographer 回调或 ValueAnimator，与帧调度合并，不要自建 Handler 循环另起节拍。

**Q18: [learning] Choreographer 如何检测和恢复缓冲积压？**

doFrame 先做帧诊断再执行回调：接收 FrameData 并记录 preferredFrameTimeline、计算 jitterNanos = 当前时间 − frameTimeNanos 做抖动回归检查、填充 FrameInfo 各阶段时间，然后依次执行五类回调。buffer stuffing（提交节奏快于消费、缓冲池被塞满）时走 waitForBufferRelease 等待，若等待超过半个帧间隔判定为 stuffed，按 DELAY_FRAME/OFFSET/NONE 策略恢复，并有约 100ms 阈值与多次恢复标志（buffer_stuffing_multi_recovery 等）防止恢复循环。机制上，抖动检查面向「预期 VSync 时间与真实唤醒时间」的偏差，`debug.choreographer.skipwarning=30` 可调「Skipped N frames」日志告警阈值。stuffing 的本质是生产快于消费，恢复策略选择取决于当前是否还有 pending buffer。边界： stuffing 恢复是较新版本的防御逻辑，旧版本只会阻塞在 dequeue。诊断结论依赖 trace 而非日志猜测。做法：trace 中看到 waitForBufferRelease 等待超半帧，按 stuffing 分析提交节奏（是否重复提交、是否消费端变慢），而不是直接怀疑 GPU 绘制慢。

**Q19: [learning] 怎样解读 Choreographer 的帧时间线？**

frameTimeNanos 是本帧的预测 VSync 时间（同时是动画时间基准），deadline 是本帧必须提交的最后期限，expectedPresentationTime 是预计上屏时间，vsyncId 唯一标识该 VSync 周期、用于与 FrameTimeline 对账。

机制上，这四个量由 FrameData（API 33 引入 postVsyncCallback 时公开）承载，包含多个候选 frame timeline 及其 deadline 与预计上屏时间。进程内聚合采集用 FrameMetrics（API 24 引入，31、36 有字段扩展），它把一帧分解为 unknownDelay → input → animation → measure/layout → draw → sync → swap 等时长分量。

边界：frameTimeNanos 晚于真实唤醒即为 jitter。动画以它为时间基准意味着丢帧时动画会跳值而不是整体变慢。FrameMetrics 是聚合视图，单帧归因要用 FrameTimeline 按 vsyncId 对齐。做法：线上用 FrameMetrics 监控总时长与分量占比，线下用 Perfetto FrameTimeline 把单帧各分量与 vsyncId 串联定位异常帧。

## 第5节　渲染线程与动画

**Q20: [learning] UI 线程与 RenderThread 如何分工，何时 UI 线程会被「晚解锁」拖住？**

UI 线程构建并更新 RenderNode 树（updateDisplayListIfDirty），RenderThread 执行 syncFrameState 与 CanvasContext::draw 完成 GPU 绘制和 buffer 提交，两者经 DrawFrameTask::postAndWait 用条件变量握手。

正常情况同步阶段结束后 UI 线程立即解锁（early unlock）继续下一帧，当 syncFrameState 返回 info.prepareTextures=false 时解锁推迟到绘制完成（late unlock）。机制上，prepareTextures=false 意味着纹理缓存耗尽或位图上传阻塞，RenderThread 拿不到本帧纹理资源，只能原地等待，UI 线程与 RenderThread 的并行性被破坏，整帧时长接近两者串行之和。

边界：常见诱因是大位图首次绘制、超出 maxTextureSize 的纹理走软件路径、纹理缓存被频繁淘汰。Bitmap.prepareToDraw（Android N 起支持异步上传）与 Bitmap.Config.HARDWARE（API 26）可把上传成本提前消化。

做法：trace 中 UI 线程在 syncAndDrawFrame 内长时间等待时，先查纹理上传与缓存状态，而不是优化绘制指令本身。

**Q21: [learning] RenderThread 的 waitOnFences 在等什么？**

waitOnFences 等待的是先前已排队帧的 present/release fence 信号，实现上通过 CommonPool 的 std::future 异步轮询 fence 状态，并不是在 RenderThread 上直接阻塞等单个 sync_file。

缓冲池大小不是固定 3，由 BufferQueue 的 min_undequeued_buffers + 2 计算得出（典型三缓冲，随生产者约束可变）。机制上，App 出 buffer 时 acquire fence 告诉消费者何时可读，SF/HWC 用完后给出 release fence 告诉 App 何时可写。

当上一帧的 fence 尚未信号化而下一帧又需要 buffer 时，同步阶段就要等待，表现为 RenderThread 上的 fence 等待耗时。fence 在 trace 中按 acquire/release/present 三类命名区分。

边界：fence 等待集中出现通常指向下游（SF 合成或显示翻转）消费变慢，或上游提交快于消费，属于流水线背压而非绘制本身的问题。做法：先确认 buffer 数量与 release fence 信号时间，再决定是降低提交频率还是排查下游耗时。

**Q22: [learning] 什么样的属性动画能完全不经过 UI 线程运行，边界条件是什么？**

RenderNode 属性类动画（RenderNodeAnimator，如 RenderNode 上的 translationX/Y、alpha 等属性动画）启动后挂在 RenderThread 上按 VSync 自驱，UI 线程零参与。

前提是动画目标属于 RenderNode 支持的属性集，且没有耦合需要 UI 线程参与的机制。机制上，这类动画启动时把初值、终值与插值器同步给 RenderThread，之后 RenderThread 每帧直接更新 RenderNode 属性并触发重绘，因为不触碰 View 属性、不触发 measure/layout，UI 线程可以完全休眠，这正是「动画不掉帧但主线程空闲」的来源。

边界：ObjectAnimator 直接改 View 属性的动画仍走 UI 线程。带 UpdateListener/AnimatorListener 每帧回调的动画会拉回 UI 线程。节点内含 functors（如 TextureView）时不能走完整的 RT 动画路径。

做法：大图位移、淡入淡出优先使用 ViewPropertyAnimator 的 RenderNode 属性或 Compose graphicsLayer 动画，避免逐帧回调 UI 线程。
