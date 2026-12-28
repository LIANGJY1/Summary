# 00. ANR 全景与主线案例

> [目录总纲](README.md) · [下一篇：01. ANR 触发判定与超时机制](01-触发判定与超时机制.md)
>
> 本章建立 Android 应用程序无响应 (ANR, Application Not Responding) 的全局坐标系：厘清 ANR 的工程本质、完整分类与非 ANR 超时边界，并呈现贯穿全系列的真实车机主线案例（`com.yadea.launcher` Monkey 压测 ANR），确立从应用主线程穿透至 Linux 内核驱动的四层分析视角。

---

## 一、ANR 的工程本质：响应契约而非“主线程卡 5 秒”

Android 采用**单线程 UI 模型**：应用进程的 `"main"` 线程（由 `ActivityThread` 启动）通过 `Looper.loop()` 从 `MessageQueue` 中串行消费输入事件、四大组件生命周期回调、界面绘制（`Choreographer`）及普通 `Handler` 消息。

工程上，**ANR 不能简单概括为“主线程卡顿 5 秒”**，其准确定义是：**系统监控模块在各自约定的响应预算内，未收到目标进程（主线程或指定执行线程）完成任务处理的确认回执**。

需要从一开始守住 3 条认知边界：

1. **ANR ≠ 进程崩溃退出**：Crash 是进程因未捕获异常或致命信号退出；ANR 发生时进程通常仍存活，前台 ANR 弹出对话框后用户点“等待”可继续运行，后台静默 ANR (`isSilentAnr`) 则由 AMS 直接静默终止。
2. **ANR 的起点、预算与执行线程因类型而异**：Input 监测窗口输入回执，Service 监测生命周期回调，Broadcast 监测接收器完成（包含 `goAsync()` 异步线程与自定义 `scheduler` 线程），Watchdog 保护 `system_server` 核心线程与全局锁。
3. **并非所有“超时”都是 ANR**：进程启动未按时附着（`am_process_start_timeout`）与 `ContentProvider` 发布超时（`timeout publishing content providers`）均按 **`REASON_INITIALIZATION_FAILURE`** 杀进程，不进入 ANR 流程。

从根因层级划分，所有 ANR 均可归结为 **4 类本质瓶颈**：

| 根因层级 | 核心表现 | 典型成因 |
| :--- | :--- | :--- |
| **1. 进程内阻塞** | 主线程或组件回调线程执行耗时逻辑或等待进程内资源 | 死循环 / 重计算、磁盘 I/O（`SharedPreferences`、`SQLite`）、Java / Native 锁死锁、频繁 `Blocking GC`、`Looper` 同步屏障泄漏 |
| **2. 跨进程同步 IPC 阻塞** | 主线程发起同步 Binder / HIDL 调用，阻塞等待对端回复 | 调用 `system_server`（AMS / WMS / PMS / NMS）、`mediaserver`、`audioserver`、`SurfaceFlinger`、`CarService` 时对端持锁或线程池耗尽 |
| **3. HAL 与内核驱动阻塞** | 同步调用穿透至 HAL 或 Linux 内核驱动陷入长期不可中断睡眠 | 视频编解码器 VPU 驱动死等（主线 `vb2_wait_for_all_buffers`）、VHAL 总线死等、存储驱动挂起、GPU/Fence 等待超时 |
| **4. 系统级全局资源竞争** | 主线程自身无死等逻辑，但缺乏执行所需的 CPU、内存或存储带宽 | 整机 CPU 满载饥饿（`state=R` 高排队延迟）、车机高温降频、低内存反复回收致缺页抖动、eMMC 写入放大致高 `iowait` |

---

## 二、Android 全类型 ANR 与易混淆超时全景矩阵

排查 ANR 的第一步是识别类型与真实阈值。以下基于本地 **AAOS 13** 源码核验，并标注 Android 14–17 的关键演进（AOSP 默认阈值均乘以 `Build.HW_TIMEOUT_MULTIPLIER`，OEM 亦可按窗口或产品策略覆盖）：

| 类别 | 典型 Reason / 日志特征 | 默认超时基准（AAOS 13 / 演进） | 监控主体 | 结果归类 |
| :--- | :--- | :--- | :--- | :--- |
| **1. Input 输入超时** | `Input dispatching timed out (... is not responding)` 或 `does not have a focused window` | **5 s**（窗口可自定义覆盖） | `InputDispatcher`（`system_server` Native） | **ANR** |
| **2. Service 执行超时** | `executing service <pkg>/<cls>` | 前台执行档 **20 s**；后台执行档 **200 s**（按进程调度档，非 FGS 类型） | `ActiveServices`（AMS） | **ANR** |
| **3. 前台服务提升超时** | `Context.startForegroundService() did not then call Service.startForeground()` | AAOS 13 内部默认 **30 s** + **10 s** 延迟报 ANR（可被 DeviceConfig 改写；API 契约仍要求尽快调用） | `ActiveServices`（AMS） | **ANR / Crash**（`ForegroundServiceDidNotStartInTimeException`） |
| **4. 限时 FGS 超时（Android 14+）** | `shortService` 超时 / `dataSync`・`mediaProcessing` 超时 | Android 14 `shortService` 约 **3 min** + `onTimeout()` 后约 **10 s**；Android 15 `dataSync`/`mediaProcessing` 约 **6 h** | `ActiveServices`（AMS） | `shortService` 走 **ANR**；`dataSync`/`mediaProcessing` 抛异常 **不计 ANR** |
| **5. Broadcast 广播超时** | `Broadcast of Intent { act=... }` | 前台队列 **10 s**；后台队列 **60 s**（Android 14+ 进程 CPU 饥饿时可延至 10–20 s / 60–120 s） | `BroadcastQueue`（AMS） | **ANR** |
| **6. ContentProvider 运行时超时** | `ContentProvider not responding` | 由特权调用方通过 `setDetectNotResponding(timeout)` 自定义 | `ContentProviderClient` → `ContentProviderHelper` | **ANR**（归责 Provider 宿主） |
| **7. JobService 超时** | `Timed out waiting for JobService` / `required notification not provided` | `onStartJob`/`onStopJob` 回调 **8 s**（targetSdk 34+ 显式上报）；user-initiated 通知 **10 s** | `JobSchedulerService` | **ANR**（bind 18 s 仅重调度，非 ANR） |
| **8. `system_server` 看门狗** | `WATCHDOG KILLING SYSTEM PROCESS` / `Blocked in monitor/handler` | AAOS 13 **60 s**（30 s `WAITED_HALF` 抓栈，60 s 强杀重启；Android 17 新增 1/4 约 15 s pre-watchdog） | `Watchdog` 线程 | **整机软重启** |
| **易混淆 A：Provider 发布超时** | `timeout publishing content providers` | **10 s**（冷启动发布阶段） | `ContentProviderHelper`（AMS） | **非 ANR**（`REASON_INITIALIZATION_FAILURE` 杀进程） |
| **易混淆 B：进程启动附着超时** | `am_process_start_timeout` / `start timeout` | **10 s**（`PROC_START_TIMEOUT`，早于 `Application.onCreate`） | `ProcessList` / AMS | **非 ANR**（`REASON_INITIALIZATION_FAILURE` 杀进程，可间接诱发无焦点 ANR） |

> 完整源码调用链、触发边界与常量核验见 [01. ANR 触发判定与超时机制](01-触发判定与超时机制.md)。

---

## 三、贯穿全系列的主线案例：`com.yadea.launcher` Monkey ANR

为使后续每一章的源码解析、Trace 解码、锁链推导与工程治理都有可验证的实证落点，本系列以 2026-12-25 车机（UNISOC `uis7870`，Android 13）Monkey 压测停止后发生的 `com.yadea.launcher` ANR 作为主线解剖标本（原始 Trace `anr_2026-12-25-08-03-10-297`，共 42,361 行；原始逐行复盘见 [ANR分析_Launcher_Monkey_20261225.md](../../../../project/yadi/launcher/ANR分析_Launcher_Monkey_20261225.md)）。

### 3.1 案情摘要与两处高频干扰项

- **ANR 类型**：`Input dispatching timed out`，`com.yadea.launcher/.function.main.view.MainActivity` 等待触摸事件 `MotionEvent (ACTION_DOWN, 923.0, 577.0)` 达 **`13000 ms`**。
- **时间锚点**：受害进程 `pid 4772` 抓拍于 `08:03:10.315`，倒推主线程约于 `08:02:57` 进入阻塞态；进程存活时长 `42290 ms`。
- **两处极易导致误判的现场噪音**：
  1. **`Libraries:` 清单误导**：`pid 4772` 头部第 225 行列出 `libkanzi.so`，容易让人主观归咎于 3D 座舱引擎 Kanzi；核查堆栈后确认所有 Kanzi 工作线程均处于 `pthread_cond_wait` 空闲休眠。
  2. **后台崩溃循环噪音**：`CriticalEventLog` 记录了 `com.adayo.fotaapp` 短时间内连续 20 次 `ClassNotFoundException` 崩溃（约 150 ms 一次）；核查主线程 `state=S` 且 CPU 排队正常，证实后台崩溃是并存的系统缺陷，而非本次 ANR 的直接触发链。

### 3.2 四层跨进程级联阻塞全景图

本案属于典型的 **“底层硬件驱动死等引发跨进程雪崩” + “上层主线程同步 IPC 防御缺失”** 双因叠加型 ANR，贯穿 Android 完整四层架构：

```mermaid
flowchart TD
    L1["第 1 层：应用进程 com.yadea.launcher (PID 4772) / UI 主线程 (sysTid=4772, state=S) / PetCore.dispatch -> PetSoundPlayer.play -> MediaPlayer.create()"]
    L2["第 2 层：多媒体服务 /system/bin/mediaserver (PID 731) / 16 个常规 binder:731_* 线程全部耗尽于 NuPlayerDriver::reset()"]
    L3A["第 3 层：编解码 HAL media.codec (PID 777) / HwBinder:777_4 (sysTid=21480) 持 OMXStore::mLock，卡在 vda_component_Destructor (+118)"]
    L3B["media.codec (PID 777) / 主线程 777 持 Omx::mLock 等 OMXStore::mLock (+50) / 其余 17 个 HwBinder 卡在 Omx::allocateNode (+38)"]
    L4["第 4 层：Linux 内核 V4L2 驱动 (PID 777, sysTid=31421) / D 状态用户态栈隐身 / Waiting Channels: vb2_wait_for_all_buffers"]

    L1 -->|"同步 Binder (/dev/binder) BpMediaPlayerService::create"| L2
    L2 -->|"NPDecoder(31404) -> CodecLooper(31406) 同步 HIDL _hidl_freeNode"| L3A
    L2 -->|"十余路新建 CodecLooper 同步 HIDL _hidl_allocateNode"| L3B
    L3B -.->|"等 OMXStore::mLock"| L3A
    L3A -.->|"等组件实例锁"| L4
```

### 3.3 双因叠加的工程定责边界

1. **BSP / 系统侧根因**：UNISOC 硬件视频处理单元 (VPU, Video Processing Unit) 驱动在停流释放阶段漏还缓冲区，导致 `media.codec` 工作线程 `sysTid=31421` 永久陷入 `vb2_wait_for_all_buffers`，经三层互斥锁拖垮 `media.codec` 与全机共享的 `mediaserver`。
2. **应用上层直接诱因**：`mediaserver` 是全机共享进程，任何其他应用的媒体故障都会令其不可用。`com.yadea.launcher` 作为核心常驻桌面，在 UI 主线程直接同步调用 `MediaPlayer.create()`，相当于将桌面主线程的可用性绑定在外部共享服务上。只要将 `MediaPlayer` 全生命周期隔离至独立工作线程，即使底层媒体服务瘫痪，也只会表现为无音效，而绝不会引发桌面 ANR。

---

## 四、全系列演进脉络

带着主线案例引出的 6 个核心问题，本系列按由浅入深、由表及里的顺序逐篇展开：

1. **各类 ANR 何时埋雷、何时拆雷、何时引爆？为什么主线显示 `13000 ms`？** → [01. ANR 触发判定与超时机制](01-触发判定与超时机制.md)
2. **42,361 行 Trace 如何经 `tombstoned` 采集？为什么 `sysTid=31421` 堆栈隐身却出现在 `Waiting Channels`？** → [02. Trace 捕获与现场结构](02-Trace捕获与现场结构.md)
3. **如何 3 分钟完成进程体检、读懂 `schedstat` / `CPU usage` / `PSI` 与 Native 栈帧并排除噪音？** → [03. Trace 精读与状态诊断](03-Trace精读与状态诊断.md)
4. **单进程内与跨进程渲染还有哪些常见 ANR 陷阱？** → [04. 进程内阻塞与主线程陷阱](04-进程内阻塞与主线程陷阱.md) · [05. 跨进程 Binder 与渲染阻塞](05-跨进程Binder与渲染阻塞.md)
5. **如何穿透 Native 互斥锁链直抵 Linux 内核驱动，并解决 AAOS 整车特色 ANR？** → [06. Native 锁链与内核 D 状态](06-Native锁链与内核D状态.md) · [07. AAOS 整车 ANR 场景](07-AAOS整车ANR场景.md)
6. **如何重构代码、搭建离线/线上监控工具链，并沉淀可复用 SOP 与面试知识体系？** → [08. 工程治理与监控工具链](08-工程治理与监控工具链.md) · [09. 排查 SOP 与面试题库](09-排查SOP与面试题库.md)
