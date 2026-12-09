# 第 11 章 物理面板扫描、高刷切换与 AAOS 多屏拓扑

像素流经过内核 `DRM/KMS` 的 `Encoder` 编码后，终于顺着排线抵达物理显示面板。但在屏幕亮起之前，还有三个与日常体验息息相关的底层问题：**为什么静态看小说时，高端 LTPO 屏幕能降到 1Hz 极度省电，而普通屏幕却必须每秒白白刷新 60 次？高刷屏切换刷新率的瞬间为什么有时会微微闪一下？在 AAOS 车机一芯多屏上，仪表屏、中控屏和副驾娱乐屏是怎么做到互不干扰、甚至倒车影像比 Android 系统还早出图的？**

---

## 11.1 物理面板传输与扫描：Video Mode vs Command Mode

**显示面板的本质决定了主控芯片的刷新节奏：无内置显存的 Video Mode 面板必须依赖 DPU 每帧持续送流，而内置 GRAM 显存的 Command Mode 面板可以在画面静止时让 DPU 彻底休眠。**

目前手机与车机主流面板接口为 **MIPI DSI**（移动端主流）与 **eDP / LVDS / GMSL**（平板、笔记本与车机中远距离屏主流），按面板自身是否带缓存分为两种工作模式：

| 对比维度 | **Video Mode（视频模式）** | **Command Mode（命令模式）** |
| --- | --- | --- |
| **面板内置显存（GRAM）** | **无**（面板只是一块实时发光阵列） | **有**（面板内部自带一帧局部帧缓存） |
| **主机 DPU 功耗与带宽** | 就算画面一动不动，主机 DPU 与总线也必须以 60Hz/120Hz **每帧持续重传完整像素流** | 画面静止时，DPU 与 DSI 总线可**彻底休眠停传**，面板自己反复扫描内部 GRAM 维持显示 |
| **同步信号机制** | 严格依赖行/场同步与 Porch（前肩/后肩消隐期）时序流 | 面板内部刷新结束时向主机发出一根 **TE（Tearing Effect）** 脉冲，主机仅在有新帧时趁 TE 窗口发数更新 GRAM |
| **典型应用** | 车机中控/仪表屏、高带宽低成本屏 | 中高端手机 OLED 屏、支持极低功耗息屏显示（AOD）与 LTPO |

在 Video Mode 时序中，每一帧除了有效像素区域（Active Area），上下左右都留有 **VFP/VBP（垂直前后肩）** 与 **HFP/HBP（水平前后肩）** 消隐时间——正是这段空白期给了驱动 `Atomic Commit` 切换硬件寄存器与面板电路回扫的窗口；一旦 Porch 参数配置过小或时钟抖动，面板就会出现**顶部几行错位、边缘撕裂或间歇性黑闪**。

---

## 11.2 高刷切换与 LTPO 动态帧率原理

**Android 13 的 `RefreshRateConfigs` 会收集各个可见图层的 `FrameRate` 投票与触控提频信号，动态选择最匹配的 `DisplayMode` 刷新率下发给 HWC/面板，从而在流畅度与功耗间自动平衡。**

在 `frameworks/native/services/surfaceflinger/Scheduler/RefreshRateConfigs.cpp:260-275` 中，`getBestRefreshRate()` 根据所有活跃层上报的 `LayerRequirement`（例如视频播放层通过 `Surface.setFrameRate(24f, ...)` 投票 24/60Hz，用户手指触摸屏幕触发 Touch Boost 投票 120Hz）与系统允许的功耗策略，综合计算得分最高的物理刷新率档位，随后通过 `HWC::setActiveConfigWithConstraints()` 切换面板时钟或 Porch 时序。

**为什么高刷屏切换 120Hz ↔ 60Hz 时偶尔会看到亮度或灰阶微微闪动？**
一方面是因为面板在 60Hz 和 120Hz 下的物理充电时间与发光占空比不同，需要面板 IC（DDIC）内置多套精细校准的 Gamma / 电压表，若低亮度灰阶下两档刷新率的驱动电压曲线没有完全对齐，切换瞬间人眼就会捕捉到轻微闪烁；另一方面，Android 13 支持无缝切换（Seamless Mode Switch，不重启整条显示管线），仅调整 VFP 消隐长度或 LTPO 自刷新间隔即可完成降频。

---

## 11.3 AAOS 一芯多屏显示拓扑与硬件直通

**在现代智能座舱（AAOS 13）中，一颗高算力 SoC 往往同时点亮仪表、中控、副驾与后排多块物理屏；`SurfaceFlinger` 为每块屏维护独立的 `DisplayDevice` 与 `CompositionEngine::Output`，再通过硬件层隔离保障行车安全画面。**

```mermaid
flowchart TB
    SF["SurfaceFlinger"]
    SF --> D0["DisplayDevice 0 (主驾中控屏)<br/>Output 0 → DRM CRTC 0 → GMSL 0"]
    SF --> D1["DisplayDevice 1 (副驾娱乐屏)<br/>Output 1 → DRM CRTC 1 → GMSL 1"]
    SF --> D2["DisplayDevice 2 (虚拟投屏/后排)<br/>Output 2 (VirtualDisplay)"]

    subgraph Safety["车机安全与倒车直通通道"]
        Cam["360 环视 / 倒车摄像头 (YUV)"] -->|"早期冷启直通内核 Plane / Hypervisor 抢占层"| CRTC0["CRTC 0 高优先级硬件 Plane<br/>(可独立于 Android SF 先出图)"]
    end
    D0 -.-> CRTC0
```

在 `frameworks/native/services/surfaceflinger/DisplayDevice.cpp:61` 中，每一块接入系统的物理屏幕或虚拟屏幕都会实例化为一个独立的 `DisplayDevice`：
1. **多屏异显调度**：每块屏拥有自己独立的 `CompositionEngine::Output` 和 `Layer` 过滤规则（对应 WMS 中不同的 `DisplayContent`）。副驾屏全屏播放视频降到 60Hz 或发生局部掉帧时，不会影响主驾屏的渲染内容，但需注意所有屏幕共用有限的全局 DDR 带宽与芯片物理 `Plane` 总池（例如芯片一共 8 个 Plane，主驾占 4 个、副驾就只剩 4 个，超限即降级 GPU 合成）；
2. **倒车影像 / RVC 车规级直通**：车规要求挂倒挡后必须极快（通常 < 1–2 秒甚至冷启阶段）出图，而 Android `system_server` 与 `SurfaceFlinger` 启动往往需要十秒以上。因此车机底层常由 RVC/MCU 或 Hypervisor 在内核 `DRM` 层保留一条**最高 Z-Order 的硬件专用 `Plane`**，直接把摄像头 YUV 帧打上屏幕，绕开或压制 Android 正常合成层——直到 Android 完全就绪后再平滑移交控制权。

---

## 11.4 实战排查与避坑指南

### 场景 1：车机外接副驾屏或投屏画面黑屏，但主驾屏正常
- **现象**：副驾屏通电背光亮起但全黑无画面，主屏操作正常。
- **根因**：① HWC 未收到副驾屏的热插拔（Hotplug）连接事件，或 `Connector` 读取面板 EDID 失败导致 SF 根本没创建对应的 `DisplayDevice`；② 多用户/权限未配置 `DisplayContent` 对应关系。
- **排查命令**：
  ```bash
  adb shell dumpsys display | grep -E "DisplayDevice|DisplayState|mCurrentDisplayRect"
  adb shell dumpsys SurfaceFlinger | grep -E "Display [0-9]+|HWC layers"
  ```
- **结论**：先核对 `dumpsys display` 是否识别出第二块物理 `DisplayDevice`；若无，下钻 `/sys/class/drm/` 检查对应 `Connector` 的 `status`（`connected` vs `disconnected`）及 `modes`。

### 场景 2：高刷屏在低亮度暗黑模式下滑动，肉眼可见轻微闪屏
- **现象**：夜间关灯刷深色列表时，停止滑动的瞬间屏幕灰阶闪一下。
- **根因**：停止滑动后 `RefreshRateConfigs` 从 120Hz 回落到 60Hz（或 LTPO 低频），面板 DDIC 在两个频率档位下的低灰阶 Gamma 校准电压存在细微偏差。
- **排查命令**：打开开发者选项“显示刷新率”或 `adb shell dumpsys SurfaceFlinger | grep -i "active mode"` 观察停滑瞬间是否恰好发生帧率切换。
- **结论**：应用层无法消除硬件 DDIC 偏差，系统侧通常需调优高刷降频防抖延时或限制极低亮度下的降频策略。

---

## 11.5 本章核心要点

1. **Video Mode vs Command Mode**：前者无显存必须每帧刷，后者带 GRAM 可静态休眠省电并靠 TE 同步。
2. **动态刷新率投票**：`RefreshRateConfigs` 综合图层帧率需求与触摸提频选择 `DisplayMode`。
3. **AAOS 多屏与安全直通**：每屏独立 `DisplayDevice` 共享全局 DPU Plane 与带宽池；倒车影像等关键画面可通过专用内核硬件 Plane 实现跨系统优先直出。

至此，从 App UI 线程到物理面板发光的完整正向前进链路（第一至四卷，第 1–11 章）已经全部贯通！接下来第五卷（第 12–14 章）将把这套全栈原理转化为实战排障的利刃，系统剖析**掉帧（Jank）归因、花屏/黑屏/绿屏/撕裂根因谱系**以及**架构级功耗优化**。

---

[← 上一章：第 10 章 HWC 与 Linux 内核 DRM/KMS 原子提交](10-HWC与Linux内核DRM-KMS原子提交.md) | [返回总目录](../README.md) | [下一章：第 12 章 掉帧（Jank）全链路归因与 FrameTimeline 定责 →](../05-经典故障与治理篇/12-掉帧Jank全链路归因与FrameTimeline定责.md)
