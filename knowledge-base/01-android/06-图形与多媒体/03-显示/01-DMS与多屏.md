# 显示服务、折叠屏与 XR

> 合并显示服务与折叠屏、Android XR。

## 第一章 显示服务与折叠屏

**Q1: [learning] DisplayManagerService 在显示系统中管什么、不管什么？外接屏黑屏时 dumpsys display 里存在 LogicalDisplay 能证明什么？**

DMS 负责 Display 的发现、身份与逻辑映射、状态与功耗、对外事件分发，不负责应用逐帧绘制，也不决定某个 layer 走 HWC 的 DEVICE 合成还是 RenderEngine 的 CLIENT 合成。`dumpsys display` 里存在 LogicalDisplay 只能证明管理对象已建立，距离画面出现还隔着 WMS 窗口、SF 合成、HWC 与面板 present 三段。

DMS 的管理对象与显示树的关系可分开看：

1. `LogicalDisplayMapper` 把本地或虚拟 `DisplayDevice` 映射为 `LogicalDisplay`，向 framework 暴露 displayId、mode 与 state。
2. DMS 通过 traversal 把 projection、layer stack 与 size 等配置写入 `SurfaceControl.Transaction` 交给 WMS，并把 viewport 交给 InputManager。
3. 物理 hotplug 不会先删再建 SurfaceFlinger 的全局 layer 树。已有 layer 是否镜像、reparent 或留在原屏，由 WMS/Shell 事务与 projection 决定。

判断“为什么没画面”按三层证据依次确认：

1. **DMS 层**：LogicalDisplay 存在、enabled、state 与 mode 正确。
2. **WMS 层**：对应 DisplayContent 上有可见 Task 或 Window，Insets 与焦点正常。
3. **SF/HWC 层**：Output 有可见 layer，validate/present 成功且 present fence 到达。

以上职责与 traversal 交接按 AAOS13 源码核对：`DisplayManagerService` 经 `scheduleTraversalLocked` 置单个 `mPendingTraversal`，WMS 在自己的 traversal 中回调 `performTraversalInternal` 提交显示事务。单条 `onDisplayRemoved()` 回调不能推断所有资源已释放。

**Q2: [learning] 物理屏 hotplug 之后 DMS 这条链上发生什么？与 VirtualDisplay 的 token 创建有何不同？**

物理屏 hotplug 按以下事件链更新管理对象，adapter 回调先移到 DisplayThread，再在锁内统一更新，控制流与数据流由此分离：

1. HWC/vendor 上报 hotplug，SurfaceFlinger 更新物理 Display。
2. `LocalDisplayAdapter` 的 `DisplayEventReceiver` 收到事件，`tryConnectDisplayLocked()` 或 `tryDisconnectDisplayLocked()` 经 `Handler.post()` 生成 ADDED、CHANGED 或 REMOVED。
3. `DisplayDeviceRepository` 在 `mSyncRoot` 下更新设备集合，`LogicalDisplayMapper` 随后更新 LogicalDisplay。
4. DMS 分发回调并请求 WMS traversal。

三类事件更新不同状态：

1. ADDED：校验设备未重复后加入设备仓库并通知 mapper。
2. CHANGED：比较新旧 `DisplayDeviceInfo` 的 mode、state、rotation、color 等变化，再应用 pending info。
3. REMOVED：从仓库删除设备并通知 mapper。

`LocalDisplayAdapter.registerLocked()` 使用 `DisplayControl.getPhysicalDisplayIds()` 枚举物理屏，再从 SurfaceFlinger 查询 token、静态/动态信息与期望模式规格。物理 display token 由 SurfaceFlinger 持有并返回给 framework，DMS 不会为本地物理屏另建 token。

VirtualDisplay 生命周期由调用方发起：

1. 调用方经 `createVirtualDisplay()` 创建。A13 由 `VirtualDisplayAdapter` 调用 `SurfaceControl.createDisplay()` 建 token。A17 材料标注为 `DisplayControl.createVirtualDisplay()`。
2. 调用方提供的 Surface 是输出目标，SurfaceFlinger 把该 virtual display 的合成结果写入 Surface 背后的 BufferQueue。
3. callback 的 Binder 死亡或调用方主动 release 会停止设备、释放 Surface 引用、销毁 token 并发出 REMOVED。
4. resize 或更换 Surface 的 API 返回只表示配置请求被接收，不表示新输出帧已到达 consumer。

**Q3: [learning] DMS 为什么用 mSyncRoot 一把大锁？哪些慢工作已经被移出锁外？**

`mSyncRoot` 保护整个共享模型——设备集合、LogicalDisplay/DisplayGroup、功耗与亮度索引、回调注册、输入 viewport、pending traversal——因为一次 hotplug 需要原子完成“设备 → 逻辑屏 → group → power → 事件”的关系更新，拆锁会出现设备已删但 LogicalDisplay 仍可见、group 与拓扑不一致等问题。锁序约束是 WMS 可能先持 `mGlobalLock` 再进入 DMS，因此 DMS 持 `mSyncRoot` 时不得做可能回调 WMS 的同步调用。

A13 已把这些慢操作移出锁（源码核对）：

1. **显示事件分发**：`deliverDisplayEvent` 在锁内拷贝回调列表，锁外异步 Binder 通知客户端。
2. **电源操作**：`DisplayDevice.requestDisplayStateLocked` 只返回 `Runnable`，耗时的 `SurfaceControl.setDisplayPowerMode`（可能数百毫秒）在锁外执行。
3. **显示模式切换**：`setDesiredDisplayModeSpecsAsync` 经 Handler 在 DisplayThread 上调 SF。
4. **traversal**：`scheduleTraversalLocked` 只置位并 post，对 WMS 的调用稍后执行。

稳定显示期间，应用 buffer latch 与 HWC validate/present 不经过 `mSyncRoot`，DMS 的观察窗口是开机默认屏发现、插拔、DeviceState 切换、mode/亮度/电源变化和 VirtualDisplay 生命周期。稳定动画每帧卡而 Display 配置没变时，先查 App、SF、HWC 与 present，不先归因于这把锁。版本边界：A17 材料指出 topology 的 `setTopology` 仍在锁内写 XML 持久化，且 A13 没有 `DisplayTopologyCoordinator`（Android 16+ 才引入），分析 A13 不存在该热点。

**Q4: [learning] DisplayManager.DisplayListener 与 Choreographer 的 VSync 是什么关系？双屏设备能拿到两路独立硬件 VSync 吗？**

两条通道的对象和用途不同：

1. `DisplayListener` 接收 DMS 的 added、removed、changed 管理事件，用于刷新 Display 列表、能力与 mode。`onDisplayChanged()` 不是逐帧信号，也不代表新模式画面已 present。
2. 逐帧 VSync 由 SurfaceFlinger 的 EventThread 经 `DisplayEventReceiver` 投递到应用进程，最终触发 `Choreographer.doFrame()`。DMS 不在这条投递链上。
3. `LocalDisplayAdapter` 虽也使用 `DisplayEventReceiver`，但订阅的是 hotplug、mode change、frame-rate override 等 Display 事件。

per-display VSYNC 在 A13 的源码结构里就不存在：SurfaceFlinger 只调用一次 `createVsyncSchedule`，"app" 与 "appSf" 两个 EventThread 连接共享这一个调度基准（源码核对）。`DisplayEventReceiver.onVsync` 的参数虽带 physicalDisplayId，也不等于每块屏有独立可调度的硬件 VSync 时钟。AOSP 多屏官方文档同样不支持 per-display VSYNC、Display 由主内置屏 VSync 驱动（材料援引，未在线复核）。

边界：不同 Display 可以有不同 active mode 与独立 present 结果，但不能据此推出两路独立时钟。分析双屏或外接屏时按对象分层取证：每块屏的 mode 与渲染帧率、每个 SF Output 与 HWC Display 的 validate/present、每块屏自己的 present fence。

**Q5: [learning] 刷新率切换时 DMS、SurfaceFlinger 和应用各做什么？mode 变了 BufferQueue 会重建吗？**

刷新率切换由三个相接但不同的阶段完成：

1. `DisplayModeDirector` 汇总应用 frame-rate vote、系统策略与功耗约束，生成 `DesiredDisplayModeSpecs`。
2. DMS traversal 把 specs 交给 DisplayDevice。`LocalDisplayDevice` 经 `setDesiredDisplayModeSpecsAsync()` 在 DisplayThread 异步调用 `SurfaceControl.setDesiredDisplayModeSpecs()` 提交给 SurfaceFlinger，避免持 `mSyncRoot` 调同步 SurfaceFlinger 接口（AAOS13 源码核对）。
3. SurfaceFlinger 与 HWC 执行实际切换，应用随后按新节奏生产帧。

只切换刷新率时，已有 App Window BufferQueue、SurfaceControl 与 layer 继续使用。变化落在 VSync 预测与 work duration、`Display.Mode` 与 deadline、SF/HWC 的 active mode、FrameTimeline 的 expected/actual present。只有 mode 同时改分辨率时，WMS 才会看到 `DisplayInfo` 与 configuration 变化，应用才可能 relayout、重建尺寸相关 buffer 甚至重启 Activity——buffer 重建来自尺寸与应用响应，不能概括成“切刷新率必然重建 BufferQueue”。

判断切换何时对用户生效：`DISPLAY_DEVICE_EVENT_CHANGED` 只表示 framework 观察到动态显示信息变化。还要对齐 SF active mode、HWC 与驱动的 config applied、新 VSync 周期、目标 Display 的 present fence，以及应用是否已按新节奏出帧。只记录 `onDisplayChanged()` 会把管理通知时间误当成显示时间。

**Q6: [learning] 折叠展开瞬间为什么会黑一下？500 ms 超时是什么？**

黑场来自显示框架主动的 display blanking：切换需要改变内屏 enabled 状态或 logical ID 时，`LogicalDisplayMapper` 先把受影响 Display 标记为 in-transition 并让其进入 OFF，用黑屏遮住 resize 过程中可能出现的错误尺寸。所有切换中的 Display 确认 OFF 后才应用目标 layout。500 ms 是这套状态机的兜底超时（A13 `LogicalDisplayMapper` 的 `TIMEOUT_STATE_TRANSITION_MILLIS = 500`，经 `MSG_TRANSITION_TO_PENDING_DEVICE_STATE` 强制推进，源码核对），不是黑场固定时长，也不是折叠动画时长。

状态转换先记录 pending device state、标记受影响显示并关闭它们；待 transitioning display 全部 OFF 且唤醒/休眠依赖满足后，再应用目标 layout。超时消息用于避免缺失 power 或 interactivity 回调导致状态机永久等待。A13 中 wake/sleep 通过条件判断后异步调用 PowerManager，是否执行取决于新旧状态、当前交互状态、override 与 boot 状态；因此“合盖必休眠、展开必亮屏”不是平台保证。

完整链路分五层，故障先定位在哪层：

1. vendor 条件产生离散 DeviceState。
2. DMS 选择 layout 并做两阶段切换（标记 → 关屏 → 应用）。
3. WMS 与 Shell 更新 DisplayContent、Task bounds 与 transition leash。
4. 应用处理新 window bounds 与 configuration、提交新尺寸 buffer。
5. SF 与 HWC 为目标 Display 合成并 present。

DMS 几毫秒完成而首帧晚数百毫秒，应继续查 WMS geometry、应用新尺寸 buffer 与目标 Display present，不要在 `mSyncRoot` 上调参。“固定丢 1-3 帧”“第一帧慢 30%-50%”没有 AOSP 保证：面板时序、power sequence、Shell transition、应用重绘与 HWC 能力都会改变观测结果。

**Q7: [learning] DeviceState 从哪里来？display layout 配置在哪些文件、能配什么？**

DeviceState 由 `DeviceStateProviderImpl` 从 `device_state_configuration.xml` 读取（data 分区优先、vendor 分区回退，A13 源码核对），条件可组合 lid switch 与指定 sensor 的数值范围。系统把全部状态按 ID 升序排序后逐个检查，取第一个条件满足者（`Arrays.sort` + 首个匹配，源码核对）。因此 DeviceState ID 是设备配置值，跨设备脚本不能写死 `STATE_OPEN` 之类的数值，也没有"折叠设备只看 `TYPE_HINGE_ANGLE`"的规定。`SENSOR_DELAY_FASTEST` 只是请求尽快交付，不突破 sensor 实际最小上报间隔与 HAL 行为。

layout 配置（`DeviceStateToLayoutMap`）按 device state 描述每个内屏的物理 `DisplayAddress`、logical display ID、enabled、display group、前后位置、lead display 与亮度/刷新率/热和功耗限流策略 ID。版本差异：A13 只从 `/vendor/etc/displayconfig/display_layout_configuration.xml` 读取（源码核对）。材料标注 A17 另支持 `/data/system/displayconfig/` 路径覆盖。logical display ID 是运行时身份，外接屏拔插后不要按上次 logical ID 关联历史数据。

并发内屏：`config_supportsConcurrentInternalDisplays`（A13 默认 `true`）声明设备能否同时点亮多个内建屏，layout 还要把相应屏配为 enabled 才会真正并发。即便并发，overlay、内存带宽、GPU 与功耗预算仍可能被 SoC 与 vendor 约束，两块屏的性能要分别取证。刷新率策略可随 layout 改变，但没有“展开固定 120 Hz、折叠固定低刷新率”的通用规则，实际 mode 还要经过 `DisplayModeDirector`、内容帧率投票与用户设置。

**Q8: [learning] SystemUI 折叠展开动画如何把传感器角度转成窗口变化，为什么不代表 App 每帧都出帧？**

展开动画由传感器采样、进度映射和图层变换组成，这条系统动画链与应用自身的帧生产链并行运行：

1. `HingeSensorAngleProvider` 使用 `TYPE_HINGE_ANGLE` 与 `SENSOR_DELAY_FASTEST` 收取角度事件。该采样请求不突破传感器硬件与 HAL 的实际上报间隔。
2. `PhysicsBasedUnfoldTransitionProgressProvider` 将角度变化映射为 0 到 1 的 unfold progress。
3. Shell 的 `UnfoldTransitionHandler` 与 `FullscreenUnfoldTaskAnimator` 在进度回调中更新 task leash 的 crop、matrix、圆角与可见性，改变既有 layer 的几何。
4. A13 中 `config_unfoldTransitionEnabled` 默认是 `false`，`config_unfoldTransitionHingeAngle` 提供动画角度配置。配置是否启用取决于设备 overlay。
5. `DeviceStateChanged` trace 表示系统状态提交，不是传感器采样时刻。动画 leash 每帧变化也不证明 App 每帧提交了新 buffer。应用内容仍由自己的 Choreographer 与 BufferQueue 路径生产。

## 第二章 Android XR

**Q9: [learning] Android XR 兼容型应用、Jetpack XR、Unity/OpenXR 和投影眼镜应用分别怎样出图？**

出图路径取决于应用形态。兼容型 2D 面板仍从 Android 窗口系统提交内容。空间应用和原生 XR 引擎还要把场景或 swapchain 交给 XR runtime。投影眼镜应用则运行在手机 host，由系统将其投影到眼镜。

1. **兼容型 2D 面板：**应用沿普通 Android 路径生产窗口帧，包括 Choreographer 调度、HWUI 绘制、Surface buffer 以及适用时的 FrameTimeline。普通 Android trace 能解释应用窗口帧如何产生和提交，但无法单独还原 XR runtime 的合成与最终显示过程。
2. **Jetpack XR 空间应用：**应用可以用 Subspace、SpatialPanel 和 SceneCore entity 组织空间内容。嵌入的 Android 面板仍有自己的 Surface 内容，但面板 buffer 交给 XR scene/runtime 后，普通手机窗口分析就到达边界。XR 场景如何合成、重投影和最终 present 应按 XR runtime 的观测能力分析。
3. **Unity/OpenXR 应用：**帧遵循 OpenXR 帧与 swapchain 生命周期，典型次序是 `xrWaitFrame`、`xrBeginFrame`、获取并等待 swapchain image、渲染、释放 image、`xrEndFrame`。swapchain image 由 OpenXR runtime 管理，不能因为 trace 中出现 acquire、wait 或 release 就把它当成 Android BufferQueue buffer。必须结合 API 对象和调用栈判断两者。
4. **投影眼镜应用：**投影 Activity 在手机等 host 设备运行，系统再把其体验投射到眼镜。手机侧出帧只说明 host 端完成了相应渲染工作，不代表眼镜端已经及时接收并显示该帧。眼镜功耗与发热受眼镜自身硬件和投影链路影响，不能仅凭 host GPU 时间作结论。应用从 projected context 访问眼镜硬件时，也要把眼镜设备与 host 手机的硬件上下文区分开。

Android 的公开图形栈资料可以支持普通 2D 面板路径分析。XR compositor 内部的 latch、reprojection 和最终 present 是否可见，取决于设备和 trace instrumentation。公开 trace 中搜不到 XR 关键字，不能据此证明 runtime 没有处理该帧。XR SDK 和库按 Jetpack artifact 独立发布，不能仅凭 AAOS13 等 Android 平台源码树中没有这些库，就推断当前 XR SDK 不存在。

**Q10: [learning] Android XR 空间环境的 80 MB、每块 10,000 vertices、200 m 和 1.5 m 分别表示什么？环境资产成本怎样估算？**

这些数字来自 Android XR 环境资产制作指南，属于内容制作与质量建议，并非单帧耗时或内存硬上限。80 MB 建议限制环境 geometry GLB/GLTF 文件大小，10,000 vertices 是单个几何 patch 的建议上限，200 m 是环境视距，约 1.5 m 是几何地面相对用户高度的建议位置。违反建议可能增加资源成本或破坏观感，但不能只凭其中一个数字断定应用必然卡顿。

环境资源的成本应按加载和显示过程拆开估算：

1. **读取与交付：**文件可来自 APK、应用 asset、URI 或 Play Asset Delivery 等来源。下载、解包和读取会影响资源可用时间，不能把文件已随包交付等同于模型已加载。
2. **解析与对象创建：**GLB/GLTF 解析会创建场景对象与几何数据，模型越大或对象越多，CPU 时间和临时内存压力通常越大。
3. **纹理处理与上传：**纹理转码、mipmap 链及 GPU 上传影响加载时间和显存。官方环境建议使用 KTX2 纹理并包含 mipmap。GLB 压缩文件大小不等于 GPU 常驻大小，实际占用还受解码格式和 mipmap 影响。
4. **每眼渲染目标：**每眼目标分辨率、渲染路径及设备策略影响 GPU 像素工作量。文件大小不能替代对目标分辨率与实际着色量的测量。
5. **场景挂接与首帧：**模型加入场景后还涉及 entity attach、渲染准备和首帧提交。加载完成不代表它已经显示，也不代表呈现时延已经结束。

可见 skybox 与 image-based lighting（IBL）应分开看。GLB/GLTF 环境几何资产可包含用户看到的环境纹理。IBL ZIP 是供物体光照和反射采样的环境数据，可由 HDR EXR 使用 `cmgen` 生成。几何、可见 skybox 与 IBL 的职责不同，拆分后可独立选择内容和分辨率。若只提供几何而没有所需环境光照数据，空间物体可能显得过亮、过暗或反射不符合预期。

格式和资源生命周期也有版本边界。Android XR 当前指南支持 glTF 2.0，通常使用 `.glb`，模型加载 API 和支持扩展要以所用 Jetpack XR artifact 版本为准。SceneCore beta01 阶段的 `GltfModel.create()` 文档限定 binary glTF（`.glb`），不能不加版本条件地推广到所有 API。模型和 IBL 资源若实现 `AutoCloseable`，退出场景时既要解除 entity 与 parent 的关系，也要关闭持有的资源对象。仅从 scene 移除 entity 不等于已释放资源。

**Q11: [learning] Android XR 质量指南中的 11.1 ms、13.8 ms 和每眼分辨率怎样解读？启用 SpaceWarp 后是否还要每个显示帧都渲染？**

Android XR differentiated app 质量指南要求应用每帧渲染时间低于 11.1 ms（90 Hz）或 13.8 ms（72 Hz），并将至少 1856 × 2160 每眼列为分辨率指标。这些是 XR 应用的渲染质量目标，不是 Android 主线程的独占预算，也不能用来推算任意设备、任意应用的固定帧率。

1. **帧时间口径：**11.1 ms 和 13.8 ms 分别对应 90 Hz 与 72 Hz 的显示周期。应用的帧生成涉及 CPU simulation、render thread、GPU 和 runtime 提交等环节，任何一个阶段超时都可能影响及时提交。应按引擎、OpenXR runtime 和 Android trace 分段观察，而不是把全部预算当成主线程可用时间。
2. **分辨率口径：**1856 × 2160 是每眼的质量指南指标。它不意味着应用必然执行两个完整、独立的 render pass。multiview、foveation、Vulkan subsampling、实际 swapchain 配置与 compositor 策略会改变实际着色工作量，因此应检查运行时配置和 GPU 指标。
3. **Application SpaceWarp：**Android XR 的 Unity URP Application SpaceWarp 是 OpenXR 优化方案，可合成交替帧。它使用运动向量和深度信息预测像素移动，降低应用每个显示周期都生成全新图像的需求。显示仍可按设备刷新节奏更新，但合成帧不等于应用新渲染帧，必须分开记录 app FPS、runtime 合成 cadence 和 display refresh rate。
4. **适用条件：**SpaceWarp 需要支持运动向量的 shader，并受 Unity、Android XR Extensions、OpenXR runtime 和设备能力约束。启用后应用仍须及时提供合成所需的真实帧及运动/深度数据，因此不能把它理解为应用可以停止逐帧工作。
5. **与其他优化的关系：**Unity Android XR Extensions 中的 Application SpaceWarp 负责合成交替帧，Vulkan subsampling 调整不同区域的采样密度，late latching 尽可能晚地更新姿态以缩短运动到光子的延迟。三者解决的问题不同，但会共同影响帧管线。它们的收益依赖内容、设备和配置，不能简单相加成固定帧时间或延迟数字。

质量目标和优化能力要以 Android XR 质量指南、Jetpack XR/OpenXR 文档及当前 Unity Android XR Extensions 文档的版本为准。兼容型 Android 面板不因运行在 XR 设备上就自动具备 Unity/OpenXR 的 SpaceWarp、subsampling 或 late latching 开关。
