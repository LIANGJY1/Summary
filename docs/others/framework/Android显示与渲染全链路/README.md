# Android 显示与渲染全链路

> 面向希望从应用绘制一直贯通到 Linux 内核 DRM/KMS 与物理面板的 Android / 车载工程师。全书以**「复合画面这一帧的 16.6ms 一生」**（底层 `SurfaceView` + 中层滑动列表 + 顶层半透明圆角卡片/状态栏）为贯穿线索，采用 **问题驱动 + Mermaid 图解 + 原理与关键源码融合 + 实战诊断闭环** 的结构组织为六卷：先打牢像素、共享内存、同步栅栏与 VSync 时钟地基，再沿渲染流水线走完“应用渲染 → BLAST 缓冲与 SurfaceFlinger 合成 → HWC 与内核 DRM/KMS 硬件呈现”，随后专卷系统攻克**掉帧（Jank）、花屏/撕裂/黑屏/绿屏/闪烁与带宽治理**，最后通过第六卷诊断手册完成端到端取证。

## 全书知识地图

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

## 阅读路径

1. **建立全栈坐标**：先读 [00-全书导读.md](00-全书导读.md)，理解复合帧 16.6ms 的五层抽象、统一源码树前缀（无前缀 `AAOS13`、`K:` Linux 5.15 内核、`A14:` 演进注记）。
2. **顺着时间轴通读主链路**：从 **第一卷（第 1–3 章）** 读至 **第四卷（第 10–11 章）**，把像素、Fence、VSync、HWUI、BLAST、Layer 层级、SF 合成和 DRM/KMS 串成一条闭环。
3. **直击线上疑难故障**：带着掉帧、花屏、黑屏或功耗问题，直接深入 **第五卷（第 12–14 章）**。
4. **现场快速定责**：查命令与实证步骤翻阅 [端到端诊断与验证手册](06-实践与附录/01-端到端诊断与验证手册.md) 与 [附录 B：高频命令速查](06-实践与附录/03-附录B-高频渲染与显示排查命令速查.md)；核心术语回查 [附录 A：全书术语表](06-实践与附录/02-附录A-全书术语表.md)。

---

## 全书目录

### 序言与导读

- [00 全书导读：16.6ms 复合画面的一生与全栈坐标系](00-全书导读.md) — 五层抽象全景图、复合帧贯穿场景与本地源码树口径

### 第一卷：地基与时钟篇（像素、共享内存、同步与节拍）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 1 章 | [像素、色彩空间与移动 GPU 管线基础](01-地基与时钟篇/01-像素色彩空间与移动GPU管线基础.md) | 为什么显存大小不等于宽×高×4？YUV 与色域矩阵怎样工作？移动 TBR GPU 与双/三缓冲如何影响帧率与带宽？ |
| 第 2 章 | [共享内存与同步原语：`Gralloc`、`dma_buf` 与 `Sync Fence`](01-地基与时钟篇/02-共享内存与同步原语Gralloc与Fence.md) | App/SF/DPU 如何零拷贝共享同一块显存？`Acquire/Release/Present Fence` 与内核 `dma_fence` 如何防止并发踩踏？ |
| 第 3 章 | [`VSync` 全链路：从面板晶振到双相位软件时钟](01-地基与时钟篇/03-VSync全链路从面板晶振到双相位软件时钟.md) | 硬件 VSync 如何经 DRM VBlank 上报？Android 13 `VSyncReactor` 如何拟合软件 PLL 并错峰调度 `VSync-app`/`VSync-sf`？ |

### 第二卷：应用渲染篇（从 UI 线程到 GPU 命令提交）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 4 章 | [帧调度与 UI 线程：`Choreographer`、`ViewRootImpl` 与同步屏障](02-应用渲染篇/04-帧调度与UI线程Choreographer与同步屏障.md) | 同步屏障如何让绘制消息插队？`doFrame` 五阶段如何流转？View 与 Compose 如何统一录制进 `RenderNode`？ |
| 第 5 章 | [硬件渲染引擎：`HWUI`、`RenderThread` 与 GPU 提交](02-应用渲染篇/05-硬件渲染引擎HWUI与RenderThread.md) | `syncFrameState` 如何实现 UI 与渲染线程并行？`SkiaPipeline` 怎样上传纹理、编译 Shader 并签发 `AcquireFence`？ |
| 第 6 章 | [独立渲染通道：`SurfaceView`、`TextureView` 与 `SurfaceControl`](02-应用渲染篇/06-独立渲染通道SurfaceView与TextureView.md) | `SurfaceView` 挖洞直通 HWC 与 `TextureView` 纹理融合本质差在哪？为什么 `SurfaceView` 滑动容易黑洞闪烁？ |

### 第三卷：缓冲流转与系统合成篇（BLAST、层级树与 SF 引擎）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 7 章 | [`BLASTBufferQueue` 与原子 `Transaction`](03-缓冲流转与系统合成篇/07-BLASTBufferQueue与原子Transaction.md) | 为何 Android 13 彻底废除 `BufferQueueLayer`？`BLASTBufferQueue` 如何把帧缓冲与窗口几何打包进原子 `Transaction`？ |
| 第 8 章 | [渲染层级与透明度真相：从 WMS `WindowContainer` 到 SF `Layer` 树](03-缓冲流转与系统合成篇/08-渲染层级与透明度真相从WMS到SF图层树.md) | WMS 窗口树如何镜像为 SF `Layer` 树？为什么一个半透明圆角悬浮层就会破坏遮挡剔除、拖垮全屏帧率？ |
| 第 9 章 | [`SurfaceFlinger` 合成引擎：`Device (HWC)` vs `Client (RenderEngine)`](03-缓冲流转与系统合成篇/09-SurfaceFlinger合成引擎HWC与RenderEngine.md) | `CompositionEngine` 如何裁决图层走硬件 Overlay 还是降级给 GPU `SkiaGLRenderEngine`？降级合成的代价有多大？ |

### 第四卷：HAL 与内核硬件呈现篇（HWC、DRM/KMS 与物理面板）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 10 章 | [`HWC` 与 Linux 内核 `DRM/KMS` 原子提交](04-HAL与内核硬件篇/10-HWC与Linux内核DRM-KMS原子提交.md) | `HWComposer::presentDisplay` 如何穿过 `drmModeAtomicCommit` 操控内核 `Plane`/`CRTC`/`Encoder`/`Connector` 原子翻页？ |
| 第 11 章 | [物理面板扫描、高刷切换与 AAOS 多屏拓扑](04-HAL与内核硬件篇/11-物理面板扫描高刷切换与AAOS多屏拓扑.md) | Video Mode 与 Command Mode 面板如何扫描？LTPO 高刷怎样切换？AAOS 一芯多屏与倒车直通如何隔离管理？ |

### 第五卷：经典显示故障与性能治理篇（掉帧、花屏与架构优化）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 12 章 | [掉帧（Jank）全链路归因与 `FrameTimeline` 定责](05-经典故障与治理篇/12-掉帧Jank全链路归因与FrameTimeline定责.md) | 如何用 Android 13 `FrameTimeline` 区分 App Jank 与 SF Jank？六大掉帧源如何从 Perfetto 精准定位到代码？ |
| 第 13 章 | [花屏、撕裂、黑屏、绿屏与闪烁根因谱系](05-经典故障与治理篇/13-花屏撕裂黑屏绿屏与闪烁根因谱系.md) | 如何用“三层截帧二分法”秒判故障层？七类典型花屏与显示异常分别对应哪段内存、Fence 或驱动错误？ |
| 第 14 章 | [过度绘制、功耗与渲染架构治理](05-经典故障与治理篇/14-过度绘制功耗与渲染架构治理.md) | `saveLayer` 为何会触发高昂的 Tile Flush 带宽？如何系统性提升 HWC Overlay 命中率与控制高刷显存功耗？ |

### 第六卷：实践与附录

| 文档 | 内容 |
| --- | --- |
| [端到端诊断与验证手册](06-实践与附录/01-端到端诊断与验证手册.md) | 按五大故障场景编排 `dumpsys SurfaceFlinger` / `gfxinfo` / `FrameTimeline` / 内核 DRM 节点验证链路与误判纠偏 |
| [附录 A：全书术语表](06-实践与附录/02-附录A-全书术语表.md) | 按逻辑主题分组的全书核心术语定义，直链对应章节 |
| [附录 B：高频渲染与显示排查命令速查](06-实践与附录/03-附录B-高频渲染与显示排查命令速查.md) | 按排查场景编排的 `dumpsys`、调试开关与 DRM/dma-buf 命令速查表 |
| [题库沉淀计划](06-实践与附录/04-题库沉淀计划.md) | 将全书知识点覆盖式沉淀至 `knowledge-base/`（`09-图形与图像` & `16-性能优化`）的落点与规范 |

---

## 相关文档

- [Android 窗口、弹窗与通知](../Android窗口弹窗与通知/README.md)：上游窗口体系（`WindowManager` / WMS `WindowContainer` / 弹窗与通知），与本书第 8 章无缝衔接。
- [Android 13 窗口透明与合成全链路解剖](../Android窗口与合成/Android13窗口透明与合成全链路解剖.md)：透明混合与 SF 合成逐句级专项审计报告。
- [AppList 性能全链路解剖](../Android性能/系列文章/全链路解剖/00-总纲与目录.md)：结合真实列表滑动场景的输入→渲染→调度→内核 Perfetto 深度案例。
- [Android 13 渲染架构全链路硬核解析](../Android显示系统/Android13渲染架构全链路硬核解析.md) & [Vsync 流程](../Android显示系统/Vsync流程.md)：早期单篇硬核速览。
