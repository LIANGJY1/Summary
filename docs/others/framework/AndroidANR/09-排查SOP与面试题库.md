# 09. 排查 SOP 与面试题库

> [上一篇：08. 工程治理与监控工具链](08-工程治理与监控工具链.md) · [目录总纲](README.md)
>
> 本章为全系列收官速查与复盘手册，包含 **通用 Android ANR 5 步标准排查 SOP、全栈知识图谱（全类型阈值 + Android 11–17 演进矩阵）、以及 20 道高频面试深挖连环问**，适合现场应急排障速查与面试前系统复盘。

---

## 一、通用 Android ANR 5 步标准排查 SOP（一页速查）

| 步骤 | 操作位置与动作 | 核心判别指标 | 分支去向 |
| :---: | :--- | :--- | :--- |
| **1** | 读 `/data/anr/anr_xxx` 首行 **`Subject`** 与 **`CriticalEventLog`** | ① 定性类型（Input / Service / Broadcast / Provider / FGS / Job / Watchdog）<br/>② 计算阻塞起点：`抓拍时刻 - 超时毫秒数`<br/>③ 警惕 `(server)` 仅为 InputChannel 端点名；`CriticalEventLog` 仅作环境背景 | 锁定受害进程与时间窗口 |
| **2** | 受害进程头部 **基础体检** | 查 `timestamp_since_start_ms`、`Heap` 余量、`Total blocking GC count`、`Total mutator paused time`；**忽略 `Libraries:` 历史清单** | 堆满且阻塞 GC 极高 → 转内存泄漏与 GC 分析；否则进第 3 步 |
| **3** | 解剖受害 **`"main"` 线程**（属性 + 倒序栈） | ① `Runnable` + `state=R` + 高 `utm` → **死循环/重计算**<br/>② `Runnable` + `state=R` + 极高 `schedstat` 排队 / `cgrp=background` → **CPU 饥饿**<br/>③ `Blocked` + `waiting to lock` → **Java 锁竞争/死锁**（按 ART `tid` 查持锁者）<br/>④ `Waiting` + `QueuedWork` / `Unsafe.park` → **SP 落盘或同步等待**<br/>⑤ `Native` + `state=S` + `waitForResponse` / `transactNative` → **同步跨进程 IPC**<br/>⑥ `Native` + `nativePollOnce` → **瞬时恢复 / 同步屏障 / `goAsync` / 无焦点 / I/O 抖动** | ①–④ 进程内直接修复<br/>⑤ 进第 4 步跨进程追查<br/>⑥ 查 `CPU usage` / `PSI` / `Looper` 队列头 / Perfetto |
| **4** | 按 **`BpXxx` → `BnXxx`** 跳入 **对端系统 / HAL 进程** | ① 先验常规空闲 Binder 线程数（必须同时满足 `binder:` + `libbinder.so` + `getAndExecuteCommand`）<br/>② Java 服务端查锁环与全局锁（AMS/WMS/PMS/NMS）<br/>③ Native 服务端区间搜 `waitForResponse` 找出口 + 连续 `sysTid` 还原线程组<br/>④ 大面积 `pthread_mutex_lock` 用 **指令字节偏移（`+offset`）比对法** 推导持锁层 | 若对端再调下游服务则循环第 4 步；若锁链在用户态断头则进第 5 步 |
| **5** | 核对 **`Waiting Channels`** + 关联 **`logcat` / `dmesg`** | ① 比对用户态堆栈与 `Waiting Channels` 的 **`sysTid` 差集**，检出隐身内核 **`D` 状态**线程及 `wchan`<br/>② 用第 1 步算出的时间窗与关键 `sysTid` 检索 `events`/`main`/`dmesg` 补齐触发链路 | 按 **L1 已确认 / L2 强推断 / L3 未闭合** 定级输出；区分 **应用防御隔离** 与 **系统/BSP 根因** |

---

## 二、Android ANR 全栈知识图谱

### 2.1 Android 11–17 核心机制演进速查表

| 版本 | 核心演进与排查影响 |
| :--- | :--- |
| **Android 11 (API 30)** | 新增 `ApplicationExitInfo`（`REASON_ANR` + `getTraceInputStream()` 读本进程首段）；引入 Cached Apps Freezer |
| **Android 13 / AAOS 13** | 本文源码基准：`dumpJavaTracesTombstoned()` + `tombstoned` 主路径；`AnrHelper` 1 分钟过期缩围与 2 分钟连续 ANR Binder 采样；`Watchdog` 30 s `WAITED_HALF` / 60 s 强杀；`startForegroundService` 内部默认 30 s + 10 s ANR 延迟 |
| **Android 14 (API 34)** | 引入基于 Linux `timerfd` 的原生 **`AnrTimer`**（Freezer 冻结自动暂停计时）；`StackTracesDumpHelper` 独立拆分；`BroadcastQueueModernImpl` 按进程解耦且 CPU 饥饿可弹性放宽至 10–20 s / 60–120 s；新增 **`shortService`** 3 分钟 + 10 s ANR 期限；`JobService` 8 s 回调 ANR 显式上报 |
| **Android 15 (API 35)** | `dataSync` / `mediaProcessing` 后台 FGS 累计 6 小时限时，超时抛 `ForegroundServiceDidNotStopInTimeException`（不计 ANR） |
| **Android 17 (API 37)** | 新增 `ActivityManager.registerAnrWarningListener()` 预警 API 与 `ApplicationExitInfo.getAnrInfo()`；`TimeoutRecord` 统一超时元数据；`AnrHelper` 过期门槛缩至 10 s 并增加 early dump；`Watchdog` 新增 1/4 期限（约 15 s）pre-watchdog 抓栈 |

### 2.2 跨工具线程 ID 与常见指标防踩坑速查

| 项目 | 准确语义 | 切忌混淆 |
| :--- | :--- | :--- |
| **ART `tid` vs Linux `sysTid`** | `tid` 仅用于同进程 Java 锁 `held by thread N`；`sysTid` 对应 `Waiting Channels`、`logcat` 与 Perfetto `TID` | 拿 `tid` 去 Perfetto 或 `Waiting Channels` 里找线程 |
| **`sCount`** | 当前挂起请求计数 | 误读为历史累计被暂停次数 |
| **`(server)`（Input `Subject`）** | `InputChannel` 服务端点视图名 | 误以为责任在 `system_server` |
| **`Libraries:` 清单** | 进程启动以来 `loadLibrary()` 历史清单 | 误以为该 `.so` 此刻正在阻塞主线程 |
| **`CPU usage` / `Load` / `PSI`** | 多核进程占比可超 100%；`TOTAL` 非 idle 含 `iowait`；`Load` 含 `R`+`D`；`PSI` 看窗口 `total` 增量且 `cpu.full` 恒为 0 | 仅凭高 `Load` 或单一 `iowait` 阈值直接归咎系统 |

---

## 三、高频面试深挖 20 问（按模块分组）

### 模块一：触发判定与系统编排（Q1–Q6）

**Q1：为什么不能把 Android ANR 概括为“主线程卡顿 5 秒”？**
- ANR 是不同子系统对不同响应义务设置的独立计时器：Input 5 s（含窗口自定义与无焦点路径）、前台/后台 Broadcast 10 s / 60 s、前台/后台执行档 Service 20 s / 200 s、FGS 提升（AAOS 13 内部 30 s + 10 s）、`shortService` 3 min + 10 s（Android 14+）、JobService 回调 8 s、特权 ContentProvider 调用超时、Watchdog 60 s。并且 `goAsync()` 或指定 `scheduler` 线程的广播 ANR 甚至发生在非主线程；而 `am_process_start_timeout` 与 Provider 10 s 发布超时则属于 `REASON_INITIALIZATION_FAILURE`，根本不是 ANR。

**Q2：Service 执行超时的 20 s / 200 s 里的“前台/后台”和 Foreground Service（FGS）是一回事吗？**
- 不是。Service 执行超时由 `ProcessServiceRecord.shouldExecServicesFg()` 决定，反映的是进程当前的调度优先级档位；而 FGS 是调用 `startForegroundService()` + `startForeground()` 的生命周期晋升契约，两者分属独立计时器（`SERVICE_TIMEOUT_MSG` vs `SERVICE_FOREGROUND_TIMEOUT_MSG`）。

**Q3：为什么 `timeout publishing content providers`（10 s）和 `am_process_start_timeout`（10 s）不能算 ANR？后者为什么不能通过优化 `Application.onCreate()` 解决？**
- AAOS 13 源码核验：两者均直接调用 `removeProcessLocked` / `killLocked` 以 `ApplicationExitInfo.REASON_INITIALIZATION_FAILURE` 强杀进程，不进入 `AnrHelper`。其中 `am_process_start_timeout` 在 Zygote fork 到 `attachApplicationLocked()` 之间触发，早于 `handleBindApplication()` 和 `Application.onCreate()`，排查应聚焦 Zygote 调度、SELinux/seccomp 与 Binder attach。

**Q4：静态注册广播使用 `goAsync()` 把耗时逻辑放进子线程，为什么依然会报广播 ANR？**
- `goAsync()` 只是允许在非主线程调用 `PendingResult.finish()`，**不会取消或延长 AMS 的 10 s / 60 s 广播计时器**。如果后台线程池排队过久、任务阻塞不响应取消、或异常路径漏调 `finish()`，到期照样触发广播 ANR，且此时主线程堆栈往往是空闲的 `nativePollOnce`。

**Q5：为什么说“用户没看到 ANR 弹窗”不代表没有发生 ANR？**
- `ProcessErrorStateRecord.appNotResponding()` 末尾有处置分岔：当进程与当前用户界面无关（`isSilentAnr()`）且未开启“显示所有 ANR”时，系统不弹窗、不抓其他关联进程，直接执行 `killLocked("bg anr", REASON_ANR)` 静默强杀。

**Q6：`InputDispatcher` 的无焦点窗口 ANR（`does not have a focused window`）和窗口无响应 ANR 排查路径有何本质不同？**
- 窗口无响应（路径 A）是事件已入 `waitQueue` 但应用主线程未回 `FINISHED`，直接查目标窗口主线程；无焦点窗口（路径 B）是按键等事件找不到可派发的焦点窗口，需重点查页面冷启动期阻塞、WMS 焦点状态机异常（如透明不可聚焦窗）或新进程 `start timeout` 死亡后焦点未回退。

---

### 模块二：Trace 捕获与精读诊断（Q7–Q11）

**Q7：“系统给进程发 `SIGQUIT`，ART 写 `/data/anr/traces.txt`”在 Android 13+ 上还准确吗？**
- 不准确，它仅在兜底路径成立。AAOS 13 主路径是 `ActivityManagerService.dumpStackTraces()` 调用 `dumpJavaTracesTombstoned()` → `Debug.dumpJavaBacktraceToFileTimeout()`，通过 `tombstoned` intercept FD 管道写入 `/data/anr/anr_<timestamp>`（失败时降级抓 Native 栈）；仅当 `tracesFile == null` 时才 `sendSignal(pid, SIGNAL_QUIT)` 兜底。

**Q8：为什么 `Waiting Channels` 打印在进程区块底部，却能在用户态堆栈缺失的情况下抓出内核 `D` 状态线程？**
- 两重底层原因：① `debuggerd_client.cpp` 在发信号触发栈转储**之前**先读取 `/proc/<pid>/task/<tid>/wchan` 暂存内存，等用户态栈写完后再追加到末尾（防止发信号改变线程等待点）；② 内核 `D` 状态（`TASK_UNINTERRUPTIBLE`）拒绝响应任何信号，导致 `debuggerd` 信号抓栈超时跳过该线程，但直接读 procfs `wchan` 不依赖信号，因此必然留痕。

**Q9：ANR Trace 里出现了 `mediaserver` 或 `system_server`，能直接证明受害进程正在等它吗？缺少某个进程能证明它无责任吗？**
- 都不能。进程出现只说明它命中了 `firstPids`/`nativePids`/`extraPids` 候选规则（例如 `mediaserver` 在静态数组 `Watchdog.NATIVE_STACKS_OF_INTEREST` 里），因果必须靠 `Bp`/`Bn` 栈或 Perfetto Binder flow 证实；进程缺失可能是后台 `isSilentAnr`、`AnrHelper` 排队超 1 分钟 `onlyDumpSelf` 缩围，或 20 s 总抓栈预算耗尽截断。

**Q10：主线程堆栈停在 `MessageQueue.nativePollOnce` 能说明主线程没问题吗？如何系统排查？**
- 不能，静态栈只代表采样瞬间。必须按 5 个方向逐一核查：① 瞬时耗时在抓栈延迟窗口内刚结束（结合 Perfetto 与 `Looper` 慢消息回看超时窗）；② CPU 饥饿或 `cgrp=background` 限流（查 `CPU usage`、`PSI`、`schedstat`）；③ 低内存引发代码页缺页 I/O 抖动；④ `Looper` 同步屏障（`target=null`）泄漏或无焦点窗口 ANR；⑤ `goAsync()`/`scheduler` 子线程或 `QueuedWork` 阻塞了静态广播回执。

**Q11：`SharedPreferences.apply()` 为什么还会造成 ANR？如何从堆栈区分 SP 的 3 种阻塞现场？**
- `apply()` 虽异步写盘，但向 `QueuedWork.sFinishers` 注册了等待任务；在 `Activity.onStop()` / `Service.onStop()` / `BroadcastReceiver` 收尾时，主线程会被 `QueuedWork.waitToFinish()` 强制同步卡死直至全部未落盘写入完成。3 种现场区分：`waitToFinish()` 是组件收尾等写盘，`awaitLoadedLocked()` 是首次加载大 XML 未完成，`sendFinished` 排队则是静态广播回执等 `QueuedWork`（主线程可能看似空闲）。

---

### 模块三：跨进程 Binder、渲染与 Native 内核（Q12–Q16）

**Q12：同步 Binder 为什么没有通用超时？在工作线程加 `Future.get(timeout)` 或协程 `withTimeout` 能彻底解决吗？**
- Binder 驱动不提供应用可配置的同步事务超时，调用线程在 `waitForResponse()` 中一直等到对端回复或对端死亡。`Future.get(timeout)` / `withTimeout` 只能让调用方提前返回，**无法取消内核中的 Binder 事务**——发起调用的工作线程与远端 `onTransact()` 仍被持续占用，需配合有界线程池与断路降级隔离。

**Q13：“进程 A 同步调进程 B，进程 B 又同步回调进程 A”一定会死锁吗？什么条件下才会死锁？**
- 不一定。Binder 支持嵌套同步事务和重入，回调可由对方空闲 Binder 线程执行。只有形成循环等待才会死锁：① **锁环**（A 持 `LockA` 调 B，B 回调 A 再抢 `LockA` 或同步切回已被 B 阻塞的 A 主线程）；② **线程池槽位耗尽环**（两端有限 Binder 线程互相被嵌套事务占满）。

**Q14：`Waiting Channels` 里看到十几个 `binder_thread_read`，为什么不能断定对端进程还有空闲 Binder 线程？**
- `binder_thread_read` 对应三种完全不同角色：① 常规 `/dev/binder` 空闲服务端线程（`binder:PID_*` + `libbinder.so` + `getAndExecuteCommand`）；② `/dev/hwbinder` 空闲线程（不接上层 App 请求）；③ 阻塞等下游回复的客户端线程（`waitForResponse`）。必须回用户态栈核对满足 ① 的线程数。

**Q15：Native 进程满屏 `pthread_mutex_lock` 却没有 Java 层的 `held by thread N` 提示，如何推导持锁链？**
- 采用 **指令字节偏移量（`+offset`）比对法**：在同一 `.so` 中，若线程 A 阻塞于 `Func + 38` → `pthread_mutex_lock`，而线程 B 调用栈中出现 `Func + 324` 并深入子函数，说明线程 B 已越过 `+38` 处的 RAII 加锁点且尚未返回，从而严格推导线程 B 必然持有该锁；若追到最内层在用户态断头，立即对用户态堆栈与 `Waiting Channels` 做 `sysTid` 差集检出 `D` 状态线程。

**Q16：`NotificationManager.notify()` 是异步的吗？`RenderThread` 如何拖死主线程？**
- `notify()` 不是异步，其底层 `enqueueNotificationWithTag()` 未标 `oneway`，主线程需同步等待 NMS 完成校验与入队，构造大图通知或 NMS 繁忙可引发发布方 Input ANR。硬件加速下主线程每帧经 `nSyncAndDrawFrame()` → `DrawFrameTask::postAndWait()` 同步等待 `RenderThread`；当 `RenderThread` 卡在 `BLASTBufferQueue.dequeueBuffer()`、GPU Fence 或 `SurfaceFlinger` 时，直接拖死 UI 主线程。

---

### 模块四：AAOS 整车、监控工具与工程治理（Q17–Q20）

**Q17：在 AAOS 车机中，`com.yadea.launcher` 只是播本地短提示音，为什么会被其他应用的视频解码故障拖死？如何根治？**
- `/system/bin/mediaserver` 与 `media.codec` 是全机共享服务。其他视频触发 V4L2 驱动 `vb2_wait_for_all_buffers` 死等，经 `media.codec` 三层互斥锁耗尽 `mediaserver` 全部 16 个常规 Binder 线程；Launcher 在主线程同步调 `MediaPlayer.create()` 被直接连坐阻塞 13 s 报 ANR。双线根治：BSP 修复 VPU 驱动缓冲区泄漏；应用侧将 `MediaPlayer` 与 `AudioFocus` 全生命周期收敛到独立 `HandlerThread`，显式把焦点回调绑定到工作 `Handler`，用 `prepareAsync()` + 代际序列号合并高频连点。

**Q18：如何设计一个不误报的应用侧 ANR Watchdog？它有哪些天然盲区？**
- 生产级设计必须**全局只保留 1 个待确认 token**：本轮 `Runnable` 只确认自身 token，未确认前不投递新探针（避免旧探针晚到误确认新周期及队列堆积）。盲区：只能感知主 `Looper` 停顿，无法感知 `goAsync()`/`scheduler` 子线程广播 ANR 和无焦点窗口 ANR，且不保证必早于系统 ANR 触发；其告警应标为“主线程停顿”，与系统 ANR 分开存储。

**Q19：Android 17 新增的 `registerAnrWarningListener()` 能完全替代传统 ANR 监控吗？**
- 不能。它有 4 条硬边界：① 仅作 best-effort 轻量预警，载荷无堆栈和 PID，且不暂停/延长超时；② 覆盖范围小于全部 `AnrTypes`（普通窗口无响应输入 ANR 暂无 producer）；③ 按 UID 广播给同 UID 所有注册进程，多进程需用 `(anrType, anrId, boot/session)` 去重并关联 `ApplicationExitInfo.getAnrInfo()`；④ 仅 API 37+ 可用，无法向下兼容 AAOS 13 等存量车机。

**Q20：线上大量低端设备或高负载场景出现 ANR，能直接按 `iowait` 或内存阈值把它们过滤出 ANR 率统计吗？**
- 绝不能直接从分母剔除，否则只是美化看板而掩盖体验问题。必须多信号交叉（窗口内 CPU、I/O、PSI、温控降频、同机他进程变慢），给记录附加 `system_load_suspected` 标签并保留原始事件与分母；复盘结论严格按 **L1 已确认 / L2 强推断 / L3 未闭合** 分级，仅在多版本对照证实属特定系统构建公共路径问题时联合平台团队治理。
