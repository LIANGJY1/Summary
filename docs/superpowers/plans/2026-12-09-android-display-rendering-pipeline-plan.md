# 《Android 显示与渲染全链路》系列写作计划

> **状态**：待评审（计划阶段，尚未开始正文写作）  
> **参考样板**：[Android分区与镜像/README.md](../../others/framework/Android分区与镜像/README.md)、[Android窗口弹窗与通知/README.md](../../others/framework/Android窗口弹窗与通知/README.md)  
> **目标目录**：`docs/others/framework/Android显示与渲染全链路/`  
> **创建日期**：2026-12-09

---

## 1. 系列定位与已达成共识

本系列仿照《Android 分区与镜像》的**“问题驱动 + Mermaid 图解 + 原理与关键源码融合 + 实战排查闭环”**教学书体例，从应用绘制一直打通到 Linux 内核 DRM/KMS 与物理面板扫描，将 **渲染层级、GPU/HWC 合成、VSync 调度、BLAST 缓冲流转、掉帧（Jank）归因、花屏/撕裂/黑屏/绿屏/闪烁根因谱系** 串成一条无断层的全栈工程体系。

| 决策项 | 已敲定结论 |
| --- | --- |
| **体量与结构** | 完整全栈教学书：**6 卷 14 章正文 + 2 篇导读/总目录 + 4 篇实践与附录 = 共 20 个文档**，每章精悍高密度不注水 |
| **源码基准与深度** | 用户态无前缀实读 `/home/liang/Project/AAOS13`（View/HWUI/Skia 桥接/BLAST/SF/CompositionEngine/HWC）；内核层 `K:` 实读 `/home/liang/Project/AAOS13_kernel/common`（Linux 5.15 `drivers/gpu/drm/`、`drivers/dma-buf/`）；演进差异注记 `A14:`（`/home/liang/Project/MyProject/Android_14.0.0_r9`）；闭源 GPU 驱动讲通用硬件模型（TBR/TBDR）与标准接口契约，不编造闭源寄存器 |
| **平台视角** | **通用 Android 13 显示渲染为主线 + 车机 AAOS 差异提示与多屏专题**（穿插「车机差异提示」callout，第 11 章专门讲透多屏拓扑、车机异显与倒车直通） |
| **与存量文档分工** | **独立自洽成书 + 复用已考据源码线索 + 跨书清晰分工**：承接《Android 窗口、弹窗与通知》的 WMS 窗口树并聚焦“如何翻译为 SF Layer 树”；对超深专项（AppList 证据审计、透明混合逐句报告）在 README/章末外链 |
| **叙事主线** | **「复合画面这一帧的 16.6ms 一生」贯穿 + 每章真实线上故障开篇**：同一帧含底层 `SurfaceView`（地图/视频）+ 中层滑动 UI + 顶层半透明圆角卡片/状态栏，串起全书六卷 |
| **易膨胀旁支边界** | Compose 仅在卷二半节说明如何经 `RenderNode` 汇入 HWUI；YUV 仅聚焦像素布局/色域/HardwareBuffer 接入与绿屏花屏根因（不展 Camera2/MediaCodec 框架）；Perfetto 聚焦 Android 13 `FrameTimeline` 实战定责 |
| **花屏定位方法论** | 在第 13 章与诊断手册中纳入**“三层截帧二分法”**（应用 Buffer / SF 合成与 `screencap` / 物理实拍屏幕）+ 7 类根因谱系 + 内核 DRM/Fence 调试节点 |
| **末卷配置** | 端到端诊断与验证手册 + 全书术语表 + 高频排障命令速查 + 题库沉淀计划（对接 `09-图形与图像/` 与 `16-性能优化/`） |
| **本轮交付边界** | 先交付本详细写作计划文档，经审阅拍板后再按阶段开写 |

---

## 2. 全书知识地图与核心主线

### 2.1 全书全景架构图

```mermaid
flowchart TB
    subgraph V1["第一卷：地基与时钟篇 (第 1-3 章) · 像素、内存、同步与时间心跳"]
        direction LR
        C1["1. 像素、色域与移动 GPU<br/>ARGB·YUV·Stride / TBR·TBDR"]
        C2["2. 共享内存与同步原语<br/>Gralloc / dma_buf / Sync Fence"]
        C3["3. VSync 全链路<br/>晶振 → DRM VBlank → VSyncReactor 双相位"]
        C1 --> C2 --> C3
    end

    subgraph Pipeline["时间轴：复合画面这一帧的 16.6ms 一生 (第二至四卷)"]
        direction TB
        V2["第二卷：应用渲染篇 (第 4-6 章)<br/>Choreographer/同步屏障 → HWUI/RenderThread/Skia → SurfaceView/TextureView 独立通道"]
        V3["第三卷：缓冲流转与系统合成篇 (第 7-9 章)<br/>BLASTBufferQueue 原子 Transaction → WMS 到 SF 渲染层级与透明混合 → HWC Device vs GPU RenderEngine"]
        V4["第四卷：HAL 与内核硬件呈现篇 (第 10-11 章)<br/>HWC HAL → Linux DRM/KMS Atomic Commit (Plane/CRTC) → 面板扫描、高刷切换与 AAOS 多屏拓扑"]
        V2 -->|"GraphicBuffer + AcquireFence"| V3
        V3 -->|"Layer Stack + Atomic Commit"| V4
    end

    subgraph V5["第五卷：经典显示故障与性能治理篇 (第 12-14 章)"]
        direction LR
        C12["12. 掉帧 (Jank) 全链路归因<br/>6 大掉帧源 × FrameTimeline"]
        C13["13. 花屏·撕裂·黑屏·绿屏·闪烁<br/>7 类根因谱系 × 三层截帧二分法"]
        C14["14. 过度绘制、功耗与架构治理<br/>Overdraw / saveLayer / HWC 命中率"]
        C12 --> C13 --> C14
    end

    subgraph V6["第六卷：实践与附录"]
        direction LR
        P1["端到端诊断与验证手册<br/>SurfaceFlinger / FrameTimeline / DRM"]
        P2["附录 A/B：术语表 × 命令速查"]
        P3["题库沉淀计划<br/>对接 09-图形与图像 & 16-性能优化"]
    end

    V1 ==>|"提供内存、同步与节拍地基"| Pipeline
    Pipeline ==>|"任一环节超时=掉帧，同步/格式错=花屏"| V5
    V5 -.->|"命令、截帧与日志闭环取证"| V6
```

### 2.2 贯穿场景：「复合画面这一帧的 16.6ms 一生」

设想手机或车机屏幕上正在运行一个常见复合界面：**底层是地图/视频的 `SurfaceView`、中层是正在手指快速滑动的卡片列表（普通应用 View）、顶层叠加了一张带半透明高斯模糊/圆角的悬浮提示卡片与系统状态栏**。
- 在 **第一卷**，看清这三层像素如何在内存中按 Stride 对齐、靠 `dma_buf` 零拷贝流转、靠 `Sync Fence` 协同读写，并由硬件晶振生成的 `VSync` 脉冲统一步调；
- 在 **第二卷**，追踪中层列表如何被 `VSync-app` 唤醒经 `Choreographer → ViewRootImpl → HWUI RenderThread → GPU` 渲染，而底层 `SurfaceView` 为何挖洞走独立通道；
- 在 **第三卷**，追踪各层帧缓冲如何经 `BLASTBufferQueue` 原子送入 `SurfaceFlinger`，按 WMS 映射出的渲染层级树做遮挡剔除与半透明混合，并由 `CompositionEngine` 裁决谁走硬件 HWC 直出、谁被迫降级给 GPU `RenderEngine`；
- 在 **第四卷**，穿过 HWC HAL 与内核 `DRM/KMS` Atomic Commit 落到 `Plane/CRTC`，最终经 MIPI/eDP 扫描线打亮面板发光；
- 在 **第五卷**，反推这条链路上的所有脆弱点：**哪里耗时越界就掉帧（Jank），哪里同步失效或格式错配就花屏/撕裂/黑屏/绿屏**。

---

## 3. 目标目录结构与文件清单（共 20 个文档）

```text
docs/others/framework/Android显示与渲染全链路/
├── README.md                                            # 全书总目录、知识地图、阅读路径与跨书外链
├── 00-全书导读.md                                        # 复合帧 16.6ms 全景、五层抽象、本地源码口径
├── 01-地基与时钟篇/
│   ├── 01-像素色彩空间与移动GPU管线基础.md               # 第 1 章
│   ├── 02-共享内存与同步原语Gralloc与Fence.md            # 第 2 章
│   └── 03-VSync全链路从面板晶振到双相位软件时钟.md        # 第 3 章
├── 02-应用渲染篇/
│   ├── 04-帧调度与UI线程Choreographer与同步屏障.md        # 第 4 章
│   ├── 05-硬件渲染引擎HWUI与RenderThread.md              # 第 5 章
│   └── 06-独立渲染通道SurfaceView与TextureView.md        # 第 6 章
├── 03-缓冲流转与系统合成篇/
│   ├── 07-BLASTBufferQueue与原子Transaction.md           # 第 7 章
│   ├── 08-渲染层级与透明度真相从WMS到SF图层树.md          # 第 8 章
│   └── 09-SurfaceFlinger合成引擎HWC与RenderEngine.md     # 第 9 章
├── 04-HAL与内核硬件篇/
│   ├── 10-HWC与Linux内核DRM-KMS原子提交.md               # 第 10 章
│   └── 11-物理面板扫描高刷切换与AAOS多屏拓扑.md           # 第 11 章
├── 05-经典故障与治理篇/
│   ├── 12-掉帧Jank全链路归因与FrameTimeline定责.md        # 第 12 章
│   ├── 13-花屏撕裂黑屏绿屏与闪烁根因谱系.md               # 第 13 章
│   └── 14-过度绘制功耗与渲染架构治理.md                   # 第 14 章
└── 06-实践与附录/
    ├── 01-端到端诊断与验证手册.md                         # 掉帧/花屏/合成/DRM 场景驱动手册
    ├── 02-附录A-全书术语表.md                             # 分组术语表（直链章节）
    ├── 03-附录B-高频渲染与显示排查命令速查.md             # dumpsys / gfxinfo / drm 命令速查
    └── 04-题库沉淀计划.md                                 # 对接 09-图形与图像 & 16-性能优化
```

---

## 4. 本地源码口径、边界与跨书分工

### 4.1 源码树前缀约定（全书统一声明于 `00-全书导读.md`）

| 引文前缀 | 对应本地源码树（已预扫验证） | 覆盖范围 |
| --- | --- | --- |
| **无前缀** | `/home/liang/Project/AAOS13` | `frameworks/base`（View/Choreographer/SurfaceView/HWUI/WMS）、`frameworks/native`（BLAST/Gralloc/Fence/SF/RenderEngine/HWC） |
| `K:` | `/home/liang/Project/AAOS13_kernel/common`（Linux 5.15.41） | `drivers/gpu/drm/`（Atomic/VBlank/VirtIO-GPU）、`drivers/dma-buf/`（`dma-buf`、`dma-fence`、`sync_file`） |
| `A14:` | `/home/liang/Project/MyProject/Android_14.0.0_r9` | Android 14 渲染/刷新率/合成演进差异注记 |

### 4.2 跨书与存量报告分工边界

| 关联文档 | 边界划分与联动策略 |
| --- | --- |
| [Android窗口弹窗与通知/README.md](../../others/framework/Android窗口弹窗与通知/README.md) | 该书负责 `WindowManager`/WMS 建窗、`BadToken`、`Dialog`/`Notification` 与输入焦点；本书第 8 章直接承接其 `WindowContainer` 树，专攻 **WMS 如何通过 `SurfaceControl` 同步为 SF `Layer` 树、Z-Order 与透明裁剪** |
| [Android13窗口透明与合成全链路解剖.md](../../others/framework/Android窗口与合成/Android13窗口透明与合成全链路解剖.md) | 复用其已考据的透明图层混合与 SF 合成源码路径，以教学书节奏精炼融入第 8–9 章，超长逐句取证外链原报告 |
| [AppList 性能全链路解剖](../../others/framework/Android性能/系列文章/全链路解剖/00-总纲与目录.md) | 复用其第 9–13 篇验证过的 HWUI/BLAST/SF/virtio_gpu 源码脉络，剥离 AppList 单一案例细节重写为通用原理书，外链原系列作为深度 Perfetto 案例 |
| [Android显示系统/](../../others/framework/Android显示系统)（`Vsync流程.md` 等） | 保留旧单篇不动，新书独立自洽、全面升级补齐本地源码精确 `file:line` 与花屏/掉帧/DRM 闭环 |

---

## 5. 逐章详细写作蓝图（源码锚点均已预核验存在）

### 序言与导读
- **`README.md`**：全书定位、Mermaid 六卷知识地图、阅读路径、六卷 14 章总表、相关文档外链。
- **`00-全书导读.md`**：提出全书贯穿问题（**一帧复合画面如何在 16.6ms 内从 App 代码变成屏幕发光？为何会掉帧与花屏？**）、三层融合画面全景图、全书源码前缀表与 `adb` / `dumpsys` 观测口径。

---

### 第一卷：地基与时钟篇（第 1–3 章）

#### 第 1 章：像素、色彩空间与移动 GPU 管线基础
- **开篇工程问题**：同样是一张 `1080×2400` 的画面，为什么在显存里占用的字节数常常大于 `1080×2400×4`？为什么视频播放器切到 HDR 或 YUV 输出时偶发整屏发绿、偏色？移动 GPU 为什么不直接把整帧写回主存，而要按块（Tile）渲染？
- **小节拆解**：
  - `1.1` 像素格式与内存排布：`RGBA_8888` / `RGB_565` / `RGBA_1010102`、`YUV420 (NV12/NV21/YV12)` 平面排布，以及 **Stride（行跨距）硬件对齐** 的必然性（埋下第 13 章花屏条纹伏笔）
  - `1.2` 色彩空间与 Gamma / HDR 最小闭环：sRGB vs Display-P3 广色域、线性空间与 Gamma 校正、DataSpace（Transfer/Range/Standard）不匹配如何导致发灰/过曝
  - `1.3` 移动 GPU 架构（TBR / TBDR）与缓冲机制：片上 Tile Memory 省带宽原理、双缓冲撕裂（Tearing）与三缓冲（Triple Buffering）换流畅度的延迟权衡
- **本地源码锚点**：`frameworks/native/libs/ui/GraphicBuffer.cpp`、`frameworks/native/libs/ui/include/ui/PixelFormat.h`、`frameworks/base/core/java/android/graphics/HardwareBuffer.java`
- **Mermaid 图**：TBR/TBDR 分块渲染数据流 vs 传统 IMR 对比图 + 双/三缓冲与撕裂时序图
- **车机差异提示**：车机中控屏/仪表屏广色域校准与夜间低亮度 Gamma 曲线、视频输入（倒车/环视 YUV）的硬件色彩空间转换（CSC）。
- **实战排查**：① 图片/视频按宽度拷贝忽略 Stride 导致斜纹花屏；② `HardwareBuffer` 使用 `RGBA_8888` 却按 `RGBX` 解读导致透明边缘黑边。

#### 第 2 章：共享内存与同步原语：`Gralloc`、`dma_buf` 与 `Sync Fence`
- **开篇工程问题**：一帧 4K 画面动辄 32MB，每秒 60 帧就是近 2GB/s。App 画完交给 SurfaceFlinger，再交给 HWC 和显示控制器，Android 怎么做到全程不 `memcpy` 一次？CPU、GPU、DPU 异步并发访问同一块内存，怎么保证“画面没画完不被扫上屏、正在显示的图不被提前画脏”？
- **小节拆解**：
  - `2.1` `GraphicBuffer` 与 `Gralloc` HAL：`GraphicBufferAllocator::allocate()` 根据 `format` 与 `usage` flags（`HW_RENDER` / `HW_COMPOSER` / `CPU_READ`）分配内存，返回 `native_handle_t` 封装 `dma_buf` 文件描述符（fd）跨 Binder 零拷贝共享
  - `2.2` 内核 `dma_buf` 零拷贝与 Cache 一致性：`K:drivers/dma-buf/dma-buf.c` 的导出/导入模型，以及 CPU 写与 GPU/DPU 读之间为何需要 `DMA_BUF_IOCTL_SYNC` 刷 Cache（埋下第 13 章马赛克脏块花屏伏笔）
  - `2.3` 同步栅栏 `Sync Fence` 与内核 `dma_fence`：拆清三种核心 Fence 生命周期——**`AcquireFence`**（GPU 通知 SF/HWC“我画完了你才能读”）、**`ReleaseFence`**（SF/HWC 通知 App“我用完了你才能覆写”）、**`PresentFence`**（显示硬件通知系统“新帧已真正上屏”），对应内核 `K:drivers/dma-buf/dma-fence.c` 与 `sync_file.c`
- **本地源码锚点**：`frameworks/native/libs/ui/GraphicBuffer.cpp`、`GraphicBufferAllocator.cpp`、`Fence.cpp`；`K:drivers/dma-buf/dma-buf.c`、`dma-fence.c`、`sync_file.c`
- **Mermaid 图**：一块 `GraphicBuffer` 在 CPU → GPU → SF → DPU 间的流转与三类 Fence 信号接力时序图
- **车机差异提示**：车机虚拟化（Hypervisor）或高带宽环视摄像头场景下，共享内存池（DMA-HEAP / CMA）耗尽与 Fence 超时（`sync_fence_wait timeout`）导致的整屏卡死。
- **实战排查**：① `Fence::wait` 超时日志定位 GPU 挂起（GPU Hang）或下游消费者死锁；② `dumpsys meminfo` / `/sys/kernel/debug/dma_buf/bufinfo` 排查图形内存泄漏。

#### 第 3 章：`VSync` 全链路：从面板晶振到双相位软件时钟
- **开篇工程问题**：为什么整个 Android 渲染系统要被一个 16.6ms（60Hz）或 8.3ms（120Hz）的节拍器倒逼着跑？硬件每隔 16.6ms 才发一次 VSync 中断，Android 13 怎么同时精确调度 `VSync-app` 和 `VSync-sf` 两个错峰时钟，还不用一直开着耗电的硬件中断？
- **小节拆解**：
  - `3.1` 物理起源与内核上传：面板晶振 → 显示控制器 IRQ → 内核 `K:drivers/gpu/drm/drm_vblank.c` 记录单调时钟时间戳 → HWC HAL `onVsync` 回调进入 SurfaceFlinger
  - `3.2` Android 13 软件 PLL 重建：`VSyncReactor` + `VSyncPredictor` 利用线性回归拟合周期与相位，校准稳定后主动关闭硬件 VSync 中断省电，仅在漂移或切换刷新率时重新开启采样
  - `3.3` 双相位错峰与分发：`EventThread` 维护两路相位偏移（`appPhase` 与 `sfPhase`）——`VSync-app` 经 `BitTube`（socketpair）唤醒 App `Choreographer`，`VSync-sf` 唤醒 SF 合成，形成流水线错峰；以及 `RefreshRateConfigs` 动态刷新率切换机制
- **本地源码锚点**：`K:drivers/gpu/drm/drm_vblank.c`；`frameworks/native/services/surfaceflinger/Scheduler/VSyncReactor.cpp`、`VSyncPredictor.cpp`、`EventThread.cpp`、`RefreshRateConfigs.cpp`
- **Mermaid 图**：晶振 → DRM VBlank → VSyncReactor 拟合 → `VSync-app`/`VSync-sf` 错峰流水线时序图
- **车机差异提示**：车机双屏（如 60Hz 仪表 + 60Hz/90Hz 中控）在多物理屏模式下独立 VSync 源与主屏（Pacesetter Display）节拍协调。
- **实战排查**：① 为什么关屏或静态画面时 `dumpsys SurfaceFlinger` 显示硬件 VSync 关闭；② 120Hz 高刷手机切页突然掉回 60Hz 的 `RefreshRateConfigs` 投票排查。

---

### 第二卷：应用渲染篇（第 4–6 章）

#### 第 4 章：帧调度与 UI 线程：`Choreographer`、`ViewRootImpl` 与同步屏障
- **开篇工程问题**：我们在 UI 线程连续调 10 次 `textView.setText()`，为什么屏幕不会立刻重绘 10 次？当主线程消息队列里塞满了几十条普通 `Runnable` 时，下一帧绘制为什么依然能“插队”优先执行？
- **小节拆解**：
  - `4.1` `requestLayout()` → `scheduleTraversals()`：插入**消息队列同步屏障（SyncBarrier）**与向 `Choreographer` 注册 `CALLBACK_TRAVERSAL` 异步回调，确保一帧内多次失效自动合批且 VSync 到达时优先出队
  - `4.2` `Choreographer.doFrame()` 五阶段严格顺序：`INPUT` → `ANIMATION` → `INSETS_ANIMATION` → `TRAVERSAL` → `COMMIT`，以及跳帧检测（`Skipped N frames!` 日志源码来源）
  - `4.3` `performTraversals()` 与 `RenderNode` 录制：`performMeasure` / `performLayout` / `performDraw` 如何将 View 树录制为 `RecordingCanvas` + 树形 `RenderNode`（DisplayList），而非在 UI 线程直接画像素；并简述 **Jetpack Compose 如何经 `AndroidComposeView` 汇入同一条 `RenderNode` 管道**
- **本地源码锚点**：`frameworks/base/core/java/android/view/Choreographer.java`、`ViewRootImpl.java`、`frameworks/base/libs/hwui/RenderNode.cpp`
- **Mermaid 图**：`invalidate/requestLayout` → SyncBarrier → VSync-app → `Choreographer.doFrame` 五阶段流程图
- **车机差异提示**：车机主线程频繁执行同步 Binder 查询 VHAL 车辆属性阻塞 `doFrame` 导致的整屏滑动顿挫。
- **实战排查**：① `Skipped 45 frames! The application may be doing too much work on its main thread` 根因定界；② 误用反射插同步屏障未移除导致主线程假死（同步消息全被饿死）。

#### 第 5 章：硬件渲染引擎：`HWUI`、`RenderThread` 与 GPU 提交
- **开篇工程问题**：既然 UI 线程只负责把绘制指令录进 `RenderNode`，那真正的像素是什么时候、在哪个线程里算出来的？为什么 App 首次滑动或新页面首次弹出时常常比后续多卡一两帧？
- **小节拆解**：
  - `5.1` 跨线程锁帧交接：`RenderProxy::syncAndDrawFrame()` → `DrawFrameTask::drawFrame()`，UI 线程在此**短暂阻塞等待 `syncFrameState()`** 将脏 `RenderNode` 属性与 DisplayList 同步给 `RenderThread`，同步完立刻释放 UI 线程去响应下一帧输入，实现 CPU/GPU 流水线并行
  - `5.2` `CanvasContext::draw()` 与 `SkiaPipeline`：从 `dequeueBuffer` 获取空画布，到 `SkiaOpenGLPipeline` / `SkiaVulkanPipeline` 遍历 `RenderNode` 生成 GPU 绘制命令、触发着色器（Shader）编译与纹理上传
  - `5.3` `swapBuffers` 与 `AcquireFence` 签发：GPU 命令提交到内核驱动后立刻异步返回（不死等 GPU 画完！），连带生成的 `AcquireFence` 一并交给下游 `BLASTBufferQueue`
- **本地源码锚点**：`frameworks/base/libs/hwui/renderthread/RenderProxy.cpp`、`DrawFrameTask.cpp`、`CanvasContext.cpp`、`frameworks/base/libs/hwui/pipeline/skia/SkiaOpenGLPipeline.cpp`、`SkiaVulkanPipeline.cpp`
- **Mermaid 图**：UI Thread 与 RenderThread 在 `syncFrameState` 同步点前后的并行流水线时序图
- **车机差异提示**：车机冷启动后首次触发模糊/圆角/地图矢量图层时的 Shader 编译毛刺，以及持久化 Shader 缓存（`RenderPipeline` disk cache）的意义。
- **实战排查**：① Perfetto 里看到 `syncFrameState` 异常拉长（通常是大图在 `RenderThread` 上传纹理阻塞了 UI 线程）；② `dequeueBuffer` 长时间阻塞（Buffer 池耗尽，下游 SF 未归还）。

#### 第 6 章：独立渲染通道：`SurfaceView`、`TextureView` 与 `SurfaceControl`
- **开篇工程问题**：播放 4K 视频、渲染 3D 导航地图或 OpenGL 游戏时，为什么不能直接用普通 `View`，而必须在 `SurfaceView` 和 `TextureView` 之间二选一？为什么 `SurfaceView` 滑动列表或切换页面时经常出现“黑洞/闪烁”，而 `TextureView` 在播放高清视频时功耗又明显更高？
- **小节拆解**：
  - `6.1` `SurfaceView` 的“挖洞 + 独立 Layer”真相：在自己进程通过 `SurfaceControl` 向 SF 申请一块独立子 Layer（默认 Z-Order 置于主窗口之下），在主窗口 `DecorView` 对应区域打一个透明洞（`gatherTransparentRegion`）露出来；支持子线程直绘、**天然可走 HWC 硬件 Overlay 直通（零 GPU 额外拷贝、支持 YUV 硬件直出与 DRM 加密视频）**
  - `6.2` `TextureView` 的“纹理融入”机制：不新建独立 SF Layer，而是内部持有 `SurfaceTexture` 把视频/相机帧转成 GPU 外部纹理（`GL_TEXTURE_EXTERNAL_OES`），在主窗口 `RenderThread` 里作为普通 View 参与绘制——支持任意旋转、圆角、Alpha 动画，但多了一次 GPU 采样拷贝且受主线程帧率牵连
  - `6.3` `SurfaceView` 黑屏/闪烁与同步演进：独立 Layer 与主窗口 View 树分属不同 `BufferQueue`，滚动或缩放时步调不一致就会露出黑洞；Android 12/13 引入 `SurfaceSyncer` / `BLAST` 同步事务机制缓解不同步撕裂
- **本地源码锚点**：`frameworks/base/core/java/android/view/SurfaceView.java`、`TextureView.java`、`SurfaceControl.java`
- **Mermaid 图**：`SurfaceView`（独立 SF Layer + 主窗挖洞）vs `TextureView`（`SurfaceTexture` 混入主窗 `RenderNode`）双架构对照图
- **车机差异提示**：车机导航地图（高德/百度车机版）与 360 环视/倒车影像几乎全部基于 `SurfaceView` 或独立 `SurfaceControl` 直通 HWC Overlay，以避免主屏 Launcher UI 卡顿拖垮导航或行车影像。
- **实战排查**：① `RecyclerView` 嵌套 `SurfaceView` 快速滚动出现黑色残影；② 两个 `SurfaceView` 叠放时遮挡关系错乱（`setZOrderMediaOverlay` vs `setZOrderOnTop`）。

---

### 第三卷：缓冲流转与系统合成篇（第 7–9 章）

#### 第 7 章：`BLASTBufferQueue` 与原子 `Transaction`
- **开篇工程问题**：在 Android 10 及以前，应用拖动分屏或旋转屏幕时经常在边缘瞬间闪出黑边或内容拉伸错位；Android 13 彻底重构的 **BLAST** 架构到底改了什么，为什么连 `BufferQueueLayer` 都被彻底删掉了？
- **小节拆解**：
  - `7.1` 旧异步 `BufferQueueLayer` 的历史痛点：WMS 发几何属性（窗口宽高/位置）走 `Transaction`，App 发像素帧走 `IGraphicBufferProducer::queueBuffer()`，两条异步通道到达 SF 时间错位导致 Resize 撕裂与黑边
  - `7.2` Android 13 `BLASTBufferQueue` 架构重构：把 `BufferQueue`（`BufferQueueProducer` + `BufferQueueConsumer`）全部搬进 **App 进程内部**！当 `RenderThread` 执行 `queueBuffer()` 后，`BLASTBufferQueue::onFrameAvailable()` 在 App 侧立刻 `acquireBuffer()` 取出刚画好的 `GraphicBuffer` 与 `AcquireFence`，打包进 `SurfaceControl::Transaction::setBuffer()`，与几何变更**原子提交**给 SF 的 `BufferStateLayer`
  - `7.3` `ReleaseFence` 回传与背压流控：`BLASTBufferQueue` 依靠 SF 回传的 `TransactionCompletedListener`（携带 `ReleaseFence`）归还旧 Buffer 到池中，控制最大在途帧数（`mMaxAcquiredBuffers`）防止无限堆积增加延迟
- **本地源码锚点**：`frameworks/native/libs/gui/BLASTBufferQueue.cpp`、`frameworks/native/services/surfaceflinger/BufferStateLayer.cpp`、`frameworks/base/core/java/android/view/SurfaceControl.java`
- **Mermaid 图**：旧异步 `BufferQueueLayer`（双通道错位）vs Android 13 `BLASTBufferQueue`（App 内缓冲 + Transaction 原子合流）对照架构图
- **车机差异提示**：车机分屏/画中画动态缩放导航窗口时，依赖 BLAST + `SurfaceSyncer` 保证导航 `SurfaceView` 与外框容器严丝合缝同步缩放。
- **实战排查**：① `BLASTBufferQueue` 报 `acquireNextBufferLocked` 池耗尽或 `Max acquired buffers reached`；② 自建 `SurfaceControl.Transaction` 忘记调用 `apply()` 导致画面冻结。

#### 第 8 章：渲染层级与透明度真相：从 WMS `WindowContainer` 到 SF `Layer` 树
- **开篇工程问题**：我们在《Android 窗口、弹窗与通知》中讲清了 WMS 的 `WindowContainer` 树；但 SurfaceFlinger 根本不懂 `Activity`、`Dialog` 或 `Task`。WMS 的窗口树是怎么变成 SF 眼里的一棵棵 `Layer` 树？为什么一个全屏半透明窗口或圆角阴影会让整个系统的渲染开销暴涨？
- **小节拆解**：
  - `8.1` 跨进程镜像映射：WMS 每个 `WindowContainer` 节点（`DisplayArea` / `Task` / `ActivityRecord` / `WindowState`）在创建时都会向 SF 申请一个对应的 `SurfaceControl`（Container Layer 或 BufferStateLayer），并通过 `WindowStateAnimator` / `SurfaceAnimator` 用 `Transaction` 同步父子挂接、`setLayer`（Z-Order）与 `setRelativeLayer`（相对层级）
  - `8.2` 几何属性、裁剪与特效传播：`Layer::computeBounds()`、`Crop` 裁剪框、圆角（`CornerRadius`）、阴影（`ShadowRadius`）与变换矩阵如何沿 Layer 树向下继承
  - `8.3` 透明度、可见区域（`VisibleRegion`）与遮挡剔除：`SurfaceFlinger` 从顶层向下遍历计算每个 Layer 的**不透明区域（OpaqueRegion）**与遮挡剔除——完全被上方不透明窗口盖住的底层窗口**根本不会被合成**；而一旦顶层窗口是半透明（`TRANSLUCENT` / `alpha < 1`），它无法遮挡下方，迫使 SF 把底层整个屏幕窗口一并拉进来做 **Alpha Blending（Porter-Duff SrcOver 混合）**
- **本地源码锚点**：`frameworks/base/services/core/java/com/android/server/wm/WindowStateAnimator.java`、`SurfaceAnimator.java`；`frameworks/native/services/surfaceflinger/Layer.cpp`、`SurfaceFlinger.cpp`
- **Mermaid 图**：WMS `WindowContainer` 树 ⇄ SF `Layer` 树镜像映射与 `VisibleRegion` 遮挡剔除示意图
- **车机差异提示**：车机悬浮导航条、半透明语音球、空调浮层大面积使用透明背景与实时高斯模糊（Background Blur），极易破坏遮挡剔除导致全屏多图层强制参与混合。
- **实战排查**：① 顶层加了一个看似透明的悬浮窗导致底层页面帧率骤降（遮挡剔除失效 + GPU 混合）；② 窗口动画过程中层级穿帮（`SurfaceAnimator` Leash 临时图层相对 Z-Order 错位）。

#### 第 9 章：`SurfaceFlinger` 合成引擎：`Device (HWC)` vs `Client (RenderEngine)`
- **开篇工程问题**：`VSync-sf` 响起时，SurfaceFlinger 面前摆着来自壁纸、地图 `SurfaceView`、滑动列表、半透明弹窗、状态栏等 7–8 个 Layer。它怎么决定哪些直接交给硬件显示控制器（HWC）零开销叠加，哪些必须退回给 GPU（`RenderEngine`）先画成一张大图？
- **小节拆解**：
  - `9.1` SF 主循环与帧锁存（`commit` & `composite`）：`SurfaceFlinger::commit()` 应用本周期到达的 `Transaction` 队列、执行 `latchBuffer()` 锁存新帧并触发属性重算；随后进入 `composite()` 交由 `CompositionEngine::present()` 编排全屏输出
  - `9.2` `CompositionEngine` 的合成策略裁决：`Output::prepareFrame()` 将所有可见 Layer 列表通过 `validateDisplay()` 交给 HWC 评估——每个 Layer 被打上标记：
    - **`DEVICE`（硬件合成）**：由 DPU 硬件 Overlay 通道直接叠加，**零 GPU 消耗、极低功耗**；
    - **`CLIENT`（GPU 降级合成）**：当 Layer 数量超过硬件 Plane 上限，或包含 HWC 不支持的旋转、高斯模糊、复杂圆角/色域变换时，HWC 要求 SF 降级为 `CLIENT`
  - `9.3` `SkiaGLRenderEngine` 降级合成的真实代价：SF 调用 `RenderEngine::drawLayers()` 动用 GPU 把所有 `CLIENT` 图层混合渲染到一张全屏 `Framebuffer Target` 中，再把这张 Target 与剩余 `DEVICE` 图层一起交回 HWC。一旦高频触发 GPU 降级，不仅与 App 抢占 GPU 算力，还额外翻倍了 DDR 显存读写带宽
- **本地源码锚点**：`frameworks/native/services/surfaceflinger/SurfaceFlinger.cpp`、`CompositionEngine/src/Output.cpp`、`frameworks/native/libs/renderengine/skia/SkiaGLRenderEngine.cpp`
- **Mermaid 图**：`VSync-sf` → `commit(latchBuffer)` → `validateDisplay`（DEVICE vs CLIENT 分流）→ `RenderEngine` → `presentDisplay` 全流程状态图
- **车机差异提示**：车机中控常驻底部 Dock、顶部状态栏、左侧空调、中间地图、弹窗等，轻松突破 SoC DPU 硬件 Plane 数量上限（通常 4–8 个），极易触发全屏 `CLIENT` 降级导致发热掉帧。
- **实战排查**：通过 `adb shell dumpsys SurfaceFlinger` 的 `Composition` 列逐行核对每个 Layer 是 `DEVICE` 还是 `CLIENT`，揪出引发降级 GPU 的罪魁祸首图层（常见元凶：阴影、背景模糊、非对齐缩放）。

---

### 第四卷：HAL 与内核硬件呈现篇（第 10–11 章）

#### 第 10 章：`HWC HAL` 与 Linux 内核 `DRM/KMS` 原子提交
- **开篇工程问题**：SurfaceFlinger 调用完 `presentDisplay()` 之后，图层数据究竟怎样穿过 HAL 边界进入 Linux 内核，又怎样被芯片里的显示控制器（DPU）一把同步刷上屏幕而不会出现“上半屏是旧帧、下半屏是新帧”？
- **小节拆解**：
  - `10.1` `HWComposer` 与 HWC2/HWC3 HAL 契约：`HWComposer.cpp` 通过 HIDL/AIDL 将每个 Layer 的 `dma_buf` fd、`AcquireFence`、源裁剪框、目标显示框和混合模式传给 `composer` HAL 服务，并调用 `presentDisplay()` 取回 `PresentFence` 与各层的 `ReleaseFence`
  - `10.2` Linux 内核 `DRM/KMS` 四大硬件抽象：
    - **`Plane`**（硬件图层通道，如 Primary / Overlay / Cursor Plane，直接读取 `dma_buf` 显存）
    - **`CRTC`**（显示时序控制器，负责把多个 Plane 硬件混合并按像素时钟输出扫描流）
    - **`Encoder`**（将数字像素流编码为 MIPI DSI / eDP / HDMI 物理信号）
    - **`Connector`**（物理接口与 EDID 面板能力描述）
  - `10.3` `Atomic Commit` 原子提交源码剖析：HWC 用户态通过 `drmModeAtomicCommit()` 进入内核 `K:drivers/gpu/drm/drm_atomic_uapi.c` → `drm_atomic.c`（`drm_atomic_check_only` 校验硬件约束 → `drm_atomic_commit` 原子切换所有 Plane/CRTC 寄存器，并在 VBlank 时刻一次性生效、签发 `out_fence` 作为 `PresentFence` 回传用户态）；并以模拟器 `K:drivers/gpu/drm/virtio/virtgpu_kms.c` 对照验证最小闭环
- **本地源码锚点**：`frameworks/native/services/surfaceflinger/DisplayHardware/HWComposer.cpp`；`K:drivers/gpu/drm/drm_atomic_uapi.c`、`drm_atomic.c`、`virtio/virtgpu_kms.c`
- **Mermaid 图**：SF `HWComposer` → HWC HAL → `drmModeAtomicCommit` → Kernel `Plane / CRTC / Encoder / Connector` → Physical Panel 全栈穿透图
- **车机差异提示**：车机中控常通过 GMSL / FPD-Link 串行解串器（SerDes）连接远端中控屏、仪表屏和副驾屏，DRM Connector 状态监测与 SerDes 链路断开/重连是车机黑屏、闪屏的重要硬件根因。
- **实战排查**：读取 `/sys/class/drm/` 与 `/sys/kernel/debug/dri/0/state` 检查内核当前生效的 CRTC/Plane 绑定与像素格式。

#### 第 11 章：物理面板扫描、高刷切换与 AAOS 多屏显示拓扑
- **开篇工程问题**：显示控制器把像素流发出去后，物理屏幕到底怎么发光？同样是 120Hz 屏，为什么有的手机能在 1Hz–120Hz 无缝切换省电（LTPO），有的切换瞬间会闪烁？在 AAOS 车机一芯多屏（仪表+中控+副驾）上，显示系统如何隔离管理多块屏幕？
- **小节拆解**：
  - `11.1` 物理面板传输与扫描：MIPI DSI / eDP 接口、**Video Mode**（无内置显存 RAM，主机 DPU 必须每帧持续按 Porch 消隐时序刷新）vs **Command Mode**（面板内置 GRAM，静态画面 DPU 可休眠，靠 TE 撕裂效应信号同步刷新）
  - `11.2` 高刷切换与 LTPO 原理：Android 13 `DisplayMode` 与 `RefreshRateConfigs` 结合应用 `FrameRate` 投票动态切帧率，以及切换时序不齐引发微闪的根因
  - `11.3` 多屏显示拓扑与 AAOS 车机架构：`SurfaceFlinger` 为每块物理/虚拟屏维护独立 `DisplayDevice`（`DisplayDevice.cpp`）和 `CompositionEngine::Output`，结合车机多屏异显（主驾导航 + 副驾视频 + 仪表）与倒车影像/ADAS 硬件直通层（绕过或抢占 Android 合成层以达成 <100ms 车规冷启出图）
- **本地源码锚点**：`frameworks/native/services/surfaceflinger/DisplayDevice.cpp`、`Scheduler/RefreshRateConfigs.cpp`
- **Mermaid 图**：Video Mode vs Command Mode(GRAM+TE) 对比图 + AAOS 一芯多屏 `DisplayDevice` 拓扑图
- **实战排查**：① 车机副驾屏或投屏虚拟屏帧率异常卡顿（检查是否共享了错误的主屏 VSync）；② `dumpsys display` 核对每块屏的 `DisplayMode` 与支持刷新率列表。

---

### 第五卷：经典显示故障与性能治理篇（第 12–14 章）

#### 第 12 章：掉帧（Jank）全链路归因与 `FrameTimeline` 定责
- **开篇工程问题**：用户反馈“滑动列表掉帧”，打开日志却既没有 ANR 也没有报错。掉帧究竟发生在应用主线程、RenderThread、GPU 队列、SurfaceFlinger 合成，还是底层显示硬件？怎么用证据 100% 精准定责而不是靠猜？
- **小节拆解**：
  - `12.1` 掉帧的数学本质与 Android 13 **`FrameTimeline`**（`FrameTimeline.cpp`）：拆解 **Expected Timeline（预期起止）** vs **Actual Timeline（实际起止）**，读懂系统原生打标的所有 **`JankType`**（`AppDeadlineMissed`、`SurfaceFlingerCpuDeadlineMissed`、`SurfaceFlingerGpuDeadlineMissed`、`BufferStuffing`、`DisplayHal`）
  - `12.2` **六大掉帧根因全链路定位表**：
    1. UI 线程超时（Measure/Layout 嵌套、主线程 IO/同步 Binder、锁竞争）
    2. `RenderThread` & GPU 超时（大图纹理上传、首次 Shader 编译、复杂 Path/模糊）
    3. `BufferQueue` 缓冲耗尽（`dequeueBuffer` 阻塞与 `BufferStuffing` 堆积反噬延迟）
    4. `SurfaceFlinger` 合成超时（大量图层降级 `CLIENT` 导致 GPU 拥堵、主线程锁竞争）
    5. `PresentFence` / HWC 阻塞（驱动 Atomic Commit 卡顿或低频刷新）
    6. 系统调度与温控降频（UI/RenderThread 跑在小核、频率受限、`Runnable` 长时间等 CPU）
  - `12.3` 从 Perfetto 轨迹到代码的 4 步定责实战路径
- **本地源码锚点**：`frameworks/native/services/surfaceflinger/FrameTimeline/FrameTimeline.cpp`、`frameworks/base/core/java/android/view/Choreographer.java`
- **Mermaid 图**：一帧 16.6ms 预算在 6 个环节的超支掉帧诊断决策树
- **实战排查**：用 `adb shell dumpsys gfxinfo <pkg> framestats` 快速拆解各阶段耗时百分位（P50/P90/P95/P99），并用 Perfetto `Expected/Actual Timeline` 区分 App Jank 与 SF Jank。

#### 第 13 章：花屏、撕裂、黑屏、绿屏与闪烁根因谱系
- **开篇工程问题**：屏幕上突然出现斜纹条带、局部彩色雪花马赛克、整屏发绿、画面上下错位撕裂、或者页面切换瞬间闪黑——这些问题靠看业务代码几乎无从下手。怎样把肉眼看到的视觉症状直接映射到显示全链路的精确源码层？
- **小节拆解**：
  - `13.1` **三层截帧二分定责法**（现场第一步必做）：
    - **第 1 刀**：拿手机拍物理屏幕（实拍） vs `adb shell screencap`（取 SF 合成输出）→ 实拍花但 `screencap` 正常？故障在 **HWC Overlay / DPU / SerDes / Panel 硬件层**！
    - **第 2 刀**：`screencap` 也花？进一步 dump 应用侧输入 Buffer 或用 `dumpsys SurfaceFlinger` 隔离单层（强制关闭 HWC Overlay 走 GPU 合成：`adb shell service call SurfaceFlinger 1008 i32 1`）→ 关 HWC 恢复正常则锁定 **HWC/DPU 硬件通道 Bug**；仍花则锁定 **App/GPU 渲染或 `dma_buf`/Fence 同步错误**！
  - `13.2` **七大显示异常全链路根因谱系表**（症状 → 出错层 → 底层机理 → 实证特征）：
    1. **斜纹/错位花屏**：Stride 行跨距对齐不一致或像素格式（`RGBA` vs `RGB565`）解析错配
    2. **彩色雪花/局部块状脏数据（马赛克）**：`dma_buf` 读写未刷 CPU Cache（Cache Coherency 脏页）或显存未清零（Uninitialized Buffer）
    3. **半屏新帧半屏旧帧 / 画面撕裂与错帧**：`AcquireFence` 未等待直接采样、或 `ReleaseFence` 未等待即提前覆写（Producer/Consumer 读写踩踏）
    4. **整屏绿屏 / 紫屏 / 偏色**：YUV 缓冲区全 0（Y=0, U=0, V=0 转 RGB 恰为纯绿！）、NV12/NV21 UV 分量颠倒、或 DataSpace/色域矩阵错配
    5. **黑屏 / 黑洞 / 闪白**：`SurfaceView` 挖洞成功但子 Layer 尚未提交首帧、透明主题过渡无兜底背景、BLAST 同步未就绪或 SerDes 链路掉锁
    6. **缩放黑边 / 残影闪烁**：窗口 Resize 与 Buffer 尺寸未原子同步、或 `SurfaceControl` 裁剪框滞后
    7. **周期性闪屏 / 局部条纹抖动**：Panel 供电/Porch 时序异常、LTPO 刷新率切换不稳定或时钟 EMI 干扰
- **Mermaid 图**：“三层截帧二分法 + 强制关 HWC 开关”花屏快速定责决策树
- **车机差异提示**：车机冷启动倒车切屏黑闪、环视摄像头 YUV 全 0 绿屏、高温环境下 SerDes 解串丢帧花屏的工程排查要点。

#### 第 14 章：过度绘制、功耗与渲染架构治理
- **开篇工程问题**：App 每一帧都勉强压在 16ms 没掉帧，为什么手机/车机用半小时依然烫手掉电、或者稍微叠加一个弹窗就开始卡？
- **小节拆解**：
  - `14.1` 过度绘制（Overdraw）与离屏渲染（`saveLayer` / 阴影 / 高斯模糊）的真实 GPU 带宽代价（结合第 1 章 TBR Tile 刷新机制解释为何 `saveLayer` 会强制 Flush Tile Memory 写回主存）
  - `14.2` 提升 HWC Overlay 命中率与减少 `CLIENT` GPU 合成（减少无意义半透明背景、合并冗余 `SurfaceView`/浮层、善用不透明标记触发遮挡剔除）
  - `14.3` 120Hz 高刷治理与车机多屏显存/带宽预算管理（静态页面降频投票、避免无效每帧 `invalidate()`、大图纹理尺寸按屏幕密度裁剪）
- **Mermaid 图**：从“无约束渲染”到“高 HWC 命中 + 低带宽”的架构治理检查矩阵

---

### 第六卷：实践与附录（4 篇）

#### `01-端到端诊断与验证手册.md`
按五大现场故障场景编排只读观测命令与实证思路：
- **场景一：掉帧定责**（`dumpsys gfxinfo framestats` + Perfetto `FrameTimeline` 区分 App vs SF vs HWC）
- **场景二：花屏/绿屏/撕裂二分定位**（三层截帧二分法 + `service call SurfaceFlinger 1008` 临时开关 HWC Overlay 验证 + `dumpsys SurfaceFlinger` 查 Format/DataSpace/Stride）
- **场景三：合成模式与渲染层级取证**（`dumpsys SurfaceFlinger` 读懂 `Layer` 树、Z-Order、`VisibleRegion`、`DEVICE/CLIENT` 列）
- **场景四：VSync、刷新率与多屏状态取证**（`dumpsys SurfaceFlinger --vsync`、`dumpsys display`）
- **场景五：内核 DRM/KMS 与 `dma_buf` / Fence 取证**（`/sys/kernel/debug/dri/0/state`、`/sys/kernel/debug/dma_buf/bufinfo`、Fence 超时 logcat）

#### `02-附录A-全书术语表.md`
按主题分组（像素与内存同步、应用渲染与 HWUI、BLAST 与 SurfaceFlinger、HWC 与 DRM/KMS 硬件、掉帧与花屏诊断），一句话定义并直链章节。

#### `03-附录B-高频渲染与显示排查命令速查.md`
一页覆盖 `dumpsys SurfaceFlinger`、`dumpsys gfxinfo`、`dumpsys display`、`service call SurfaceFlinger` 调试开关与内核 DRM 节点速查。

#### `04-题库沉淀计划.md`
沿用成熟范式，映射本系列各章至 `knowledge-base/01-android/` 现有册：
- 第 1–3 章（像素/GPU/Gralloc/Fence/VSync）→ `09-图形与图像/01-渲染管线与VSync.md`、`04-图形API与驱动.md`
- 第 4–6 章（Choreographer/HWUI/SurfaceView/TextureView）→ `08-界面与窗口/01-View绘制.md`、`09-图形与图像/12-页面渲染实践.md`
- 第 7–9 章（BLAST/渲染层级/SF 合成）→ `09-图形与图像/02-GPU合成与显示.md`、`16-性能优化/10-系统合成与输入.md`
- 第 10–11 章（HWC/DRM·KMS/多屏）→ `09-图形与图像/03-显示服务与多形态.md`、`04-图形API与驱动.md`
- 第 12、14 章（掉帧与渲染治理）→ `16-性能优化/03-界面渲染与响应.md`、`10-系统合成与输入.md`
- 第 13 章与诊断手册（花屏与排查）→ `09-图形与图像/16-花屏与显示异常.md`、`14-GPU诊断工具.md`

---

## 6. 单章统一写作规范

完全对齐《Android 分区与镜像》与《Android 窗口、弹窗与通知》：
1. **开篇工程钩子**：1–2 段真实线上故障或直觉冲突引出加粗核心问题；
2. **原理小节融合本地源码**：每节首句粗体直答，代码片段精炼（8–25 行，`...` 省略），精确标注 `file:line`（无前缀 `AAOS13`、`K:` Linux 5.15 内核、`A14:` 演进注记）；
3. **图表与车机提示**：每章 1–2 张 Mermaid 图（节点带引号），统一使用 `> **车机差异提示**：...` 与 `> **版本演进（A14）**：...`；
4. **章末闭环**：2–3 个「现象 → 根因 → 排查命令 → 结论」实战排查场景 + 核心要点 + 上下章导航链接。

---

## 7. 分阶段执行计划与验收门禁

本计划确认后，按 7 个阶段逐卷推进，每阶段完成即过门禁校验：

| 阶段 | 产出内容 | 关键源码核验与验收动作 |
| --- | --- | --- |
| **Phase 0：骨架搭建** | 创建目录与初版 `README.md`、`00-全书导读.md` | 核对 6 卷目录导航链接与源码树前缀表 |
| **Phase 1：第一卷《地基与时钟篇》** | 第 1、2、3 章 | 实读 `GraphicBuffer` / `GraphicBufferAllocator` / `Fence` / `K:dma-buf.c` / `K:dma-fence.c` / `K:drm_vblank.c` / `VSyncReactor` / `VSyncPredictor` / `EventThread` 拿精确行号 |
| **Phase 2：第二卷《应用渲染篇》** | 第 4、5、6 章 | 实读 `Choreographer` / `ViewRootImpl` / `RenderNode` / `RenderProxy` / `DrawFrameTask` / `CanvasContext` / `SkiaOpenGLPipeline` / `SurfaceView` / `TextureView` 拿精确行号 |
| **Phase 3：第三卷《缓冲流转与系统合成篇》** | 第 7、8、9 章 | 实读 `BLASTBufferQueue` / `BufferStateLayer` / `WindowStateAnimator` / `Layer` / `SurfaceFlinger` / `Output` / `SkiaGLRenderEngine` 拿精确行号 |
| **Phase 4：第四卷《HAL 与内核硬件篇》** | 第 10、11 章 | 实读 `HWComposer` / `DisplayDevice` / `RefreshRateConfigs` / `K:drm_atomic_uapi.c` / `K:drm_atomic.c` / `K:virtgpu_kms.c` 拿精确行号 |
| **Phase 5：第五卷《经典故障与治理篇》** | 第 12、13、14 章 | 实读 `FrameTimeline.cpp` 核验 JankType；确保 6 大掉帧源、7 类花屏谱系与三层截帧二分法全部回扣前四卷源码 |
| **Phase 6：第六卷《实践与附录》及全书核验** | 诊断手册、术语表、命令速查、题库沉淀计划；更新 `docs/本地源码与资料索引.md` | Python 脚本校验全书 20 个文件完整性与 0 断链；核对所有 `file:line` 真实存在、Mermaid 语法无错 |
