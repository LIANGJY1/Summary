# Android ANR 全链路深度剖析

> **面向 Android / 智能座舱 (AAOS, Android Automotive OS) 应用与系统开发者的 ANR 深度教程（10 篇正文 `00`–`09`，平铺目录，由浅入深）**
>
> 本系列以车机 Monkey 压测中真实发生的 **`com.yadea.launcher` ANR**（`anr_2026-12-25-08-03-10-297`，横跨 `com.yadea.launcher` → `/system/bin/mediaserver` → `media.codec` → Linux 内核 V4L2 驱动 `vb2_wait_for_all_buffers`）为贯穿主线，全覆盖 **ANR 触发判定与非 ANR 边界、Trace 捕获源码、精读诊断与 CPU/Load/PSI、进程内与跨进程渲染全场景、Native 锁链偏移推导与内核 `D` 状态、AAOS 整车专项、防御重构与线上工具链（含 Android 17 预警 API），以及排查 SOP 与 20 道高频面试题库**。
>
> 核心源码路径、常量与机制对照本地 **AAOS 13**（`/home/liang/Project/MyProject/AAOS13_study`）逐条核验，并清晰标注 Android 14 / 15 / 17 的关键架构演进。

---

## 全系列知识地图

```mermaid
flowchart TB
    subgraph M1["模块一：全景认知与底层机制 (00–02)"]
        direction LR
        C0["00. ANR全景与主线案例"]
        C1["01. 触发判定与超时机制"]
        C2["02. Trace捕获与现场结构"]
        C0 --> C1 --> C2
    end

    subgraph M2["模块二：精读诊断与上层全场景 (03–05)"]
        direction TB
        C3["03. Trace精读与状态诊断"]
        C4["04. 进程内阻塞与主线程陷阱"]
        C5["05. 跨进程Binder与渲染阻塞"]
        C3 --> C4
        C3 --> C5
    end

    subgraph M3["模块三：底层内核、整车与治理闭环 (06–09)"]
        direction LR
        C6["06. Native锁链与内核D状态"]
        C7["07. AAOS整车ANR场景"]
        C8["08. 工程治理与监控工具链"]
        C9["09. 排查SOP与面试题库"]
        C6 --> C7 --> C8 --> C9
    end

    M1 ==>|"建立判定与取证地基"| M2
    M2 ==>|"穿透底层、整车与工程闭环"| M3
```

---

## 主线案例坐标系

全系列以 42,361 行真实车机 ANR Trace（[ANR分析_Launcher_Monkey_20261225.md](../../../../project/yadi/launcher/ANR分析_Launcher_Monkey_20261225.md)）作为贯穿标本，按层次在各章拆解闭环：

| 层次 | 主线案例实证节点 | 展开章节 |
| :--- | :--- | :--- |
| **现象与触发** | `Input dispatching timed out`（`MainActivity` 等待 `MotionEvent ACTION_DOWN` 达 `13000 ms`） | [00](00-ANR全景与主线案例.md)、[01](01-触发判定与超时机制.md) |
| **捕获与排噪** | `tombstoned` 与 `"Signal Catcher"` 实证、时间戳跨度 7 秒成因、排除 `libkanzi.so` 与 `fotaapp` 噪音 | [02](02-Trace捕获与现场结构.md)、[03](03-Trace精读与状态诊断.md) |
| **应用主线程** | `PetCore.dispatch` → `PetSoundPlayer.play` → `MediaPlayer.create()` → `BpMediaPlayerService::create` | [03](03-Trace精读与状态诊断.md)、[05](05-跨进程Binder与渲染阻塞.md) |
| **多媒体中转** | `/system/bin/mediaserver`（PID 731）16 个常规 Binder 线程耗尽于 `NuPlayerDriver::reset()`，`NPDecoder(31404)` + `CodecLooper(31406)` 卡在 `_hidl_freeNode` | [05](05-跨进程Binder与渲染阻塞.md)、[06](06-Native锁链与内核D状态.md) |
| **HAL 与内核** | `media.codec`（PID 777）三层互斥锁链 + `Waiting Channels` 差集检出内核 `D` 状态隐身线程 `sysTid=31421`（`vb2_wait_for_all_buffers`） | [06](06-Native锁链与内核D状态.md)、[07](07-AAOS整车ANR场景.md) |
| **防御与收官** | `SafeSoundPlayer` 单线程异步重构、离线/线上监控工具链与 5 步标准排查 SOP | [08](08-工程治理与监控工具链.md)、[09](09-排查SOP与面试题库.md) |

---

## 目录（`00`–`09`）

### 模块一：全景认知与底层机制（`00`–`02`）

0. [00. ANR 全景与主线案例](00-ANR全景与主线案例.md)
   - ANR 的响应契约本质与三大认知边界；全类型 ANR 与易混淆非 ANR 超时全景矩阵；主线案例 `com.yadea.launcher` 四层级联总图与双因定责边界。
1. [01. ANR 触发判定与超时机制](01-触发判定与超时机制.md)
   - 对照 AAOS 13 源码拆解全部触发链：Input（窗口无响应 vs 无焦点窗口）、Service 执行档（20 s/200 s）与 FGS 三类期限（启动提升 30 s+10 s、`shortService`、`dataSync`/`mediaProcessing`）、Broadcast（懒重置、兜底公式、`goAsync()` 与自定义 `scheduler`）、ContentProvider 四档预算与特权 ANR、JobService 三条时间线、`am_process_start_timeout` 辨析与 `Watchdog`（30 s/60 s）。
2. [02. Trace 捕获与现场结构](02-Trace捕获与现场结构.md)
   - `am_anr` / Trace / DropBox 三产物边界与 `ApplicationExitInfo` 偏移截取；`AnrHelper` 去重、过期缩围与连续采样；`ProcessErrorStateRecord` 五道防线与静默后台 ANR 分岔；`dumpStackTraces()` 20 s 预算、`tombstoned` 主路径 vs `SIGQUIT` 兜底、`debuggerd_client` 发信号前先采 `wchan` 的源码真相，以及 5 大区块与日志选型。

### 模块二：精读诊断与上层全场景（`03`–`05`）

3. [03. Trace 精读与状态诊断](03-Trace精读与状态诊断.md)
   - `Subject`（含 `(server)` 排误）与 `CriticalEventLog`；进程头部体检与 `Libraries:` 排噪；ART 状态、Linux `state` / `TASK_FROZEN`、`tid` vs `sysTid`、`sCount`、`schedstat` 与 Native 栈帧 6 段语法；`CPU usage` / `Load` / `PSI` 科学解读；主线程 5 形态决策树。
4. [04. 进程内阻塞与主线程陷阱](04-进程内阻塞与主线程陷阱.md)
   - 主线程 CPU 死循环；`SharedPreferences` 三种等待点（`waitToFinish` / `awaitLoadedLocked` / `sendFinished`）；SQLite 锁库与同步 I/O；Java 锁环、JUC 与 Kotlin `runBlocking` 自死锁；`Blocking GC` 停顿与缺页抖动；消息洪峰、`Looper` 同步屏障泄漏、`IdleHandler`、App Startup 同步假象与 `NotificationListenerService`；`nativePollOnce` 空闲态 5 类归因。
5. [05. 跨进程 Binder 与渲染阻塞](05-跨进程Binder与渲染阻塞.md)
   - `waitForResponse` 与同步 Binder 无通用超时真相；四类 Binder 通道 `Bp`→`Bn` 映射；`DEFAULT_MAX_BINDER_THREADS = 15` 语义与 `binder_thread_read` 严格三分类；`system_server` 全局锁、`NotificationManager.notify()` 同步陷阱、双向回调非必死锁边界、`oneway` 背压与 Freezer；多媒体共享服务级联；`RenderThread`、`SurfaceView` 与 `SurfaceFlinger` 渲染阻塞。

### 模块三：底层内核、整车与治理闭环（`06`–`09`）

6. [06. Native 锁链与内核 D 状态](06-Native锁链与内核D状态.md)
   - `waitForResponse` 出口筛查与连续 `sysTid` 归属还原；无 `held by` 提示时的 **Native 互斥锁指令字节偏移（`+offset`）推导法**；`Waiting Channels` 差集检出内核 `D` 状态隐身线程（主线 `sysTid=31421` 终极闭环）；Linux 高频 `wchan` 字典；结合 `logcat` / `events` / `dmesg` 补齐触发时间线。
7. [07. AAOS 整车 ANR 场景](07-AAOS整车ANR场景.md)
   - `CarService` 与 VHAL 同步读写阻塞；多音区 `CarAudioService`、VPU 与倒车/AVM 硬件抢占；3D 座舱引擎（Kanzi/Unity/Unreal）一芯多屏合成与排噪；STR / Deep Sleep / Garage Mode 唤醒风暴、Freezer 与时钟跳变；eMMC 写入放大、高温降频、崩溃循环风暴、`Watchdog` 重启，以及整车“应用 vs 平台”定责规范。
8. [08. 工程治理与监控工具链](08-工程治理与监控工具链.md)
   - 主线案例 `SafeSoundPlayer` 单线程异步重构模板；六大防 ANR 代码红线与分场景主线程预算体系；`adb` 取证箱与 Perfetto 轨道分析；线上监控体系（`ApplicationExitInfo`、单 token 应用侧 ANR Watchdog、`SIGQUIT` + `SignalChain` 安全边界、Android 17 预警 API `registerAnrWarningListener`）；防“甩锅”系统负载标注与 L1/L2/L3 证据分级。
9. [09. 排查 SOP 与面试题库](09-排查SOP与面试题库.md)
   - 通用 Android ANR 5 步标准排查 SOP 一页速查表；Android 11–17 演进图谱与跨工具防踩坑速查；20 道按模块分组的高频面试深挖连环问。

---

## 源码基准与关联系列

- **主线实战原始复盘**：[ANR分析_Launcher_Monkey_20261225.md](../../../../project/yadi/launcher/ANR分析_Launcher_Monkey_20261225.md)
- **源码基准**：本地 **AAOS 13**（`/home/liang/Project/MyProject/AAOS13_study/`：`frameworks/base/services/core/java/com/android/server/am/`、`Watchdog.java`、`frameworks/native/services/inputflinger/dispatcher/`、`system/core/debuggerd/client/debuggerd_client.cpp`、`art/runtime/`）
- **关联系列**：
  - [Android Binder 全链路深度剖析](../AndroidBinder/README.md)
  - [Android 显示与渲染全链路](../Android显示与渲染全链路/README.md)
  - [Android ART 虚拟机深度剖析](../AndroidART虚拟机/README.md)
  - 知识库专题沉淀：[ANR 诊断](../../../../knowledge-base/01-android/08-性能与诊断/03-系统性能/06-ANR诊断.md) · [应用稳定性](../../../../knowledge-base/01-android/08-性能与诊断/02-应用性能/09-稳定性.md)
