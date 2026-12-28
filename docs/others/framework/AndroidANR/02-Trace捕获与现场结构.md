# 02. Trace 捕获与现场结构

> [上一篇：01. ANR 触发判定与超时机制](01-触发判定与超时机制.md) · [目录总纲](README.md) · [下一篇：03. Trace 精读与状态诊断](03-Trace精读与状态诊断.md)
>
> 本章对照 **AAOS 13** 的 `AnrHelper`、`ProcessErrorStateRecord`、`ActivityManagerService.dumpStackTraces()` 与 `debuggerd_client.cpp` 源码，讲透 ANR Trace 是如何生成的、为什么传统“发 `SIGQUIT` 写 `traces.txt`”已不准确、为什么 `Waiting Channels` 必须先于发信号采集且能抓出“隐身”的内核 `D` 状态线程，以及四大现场产物的边界与选型。

---

## 一、ANR 现场的三大系统产物与关联键

一次 ANR 发生后，系统会在不同层次留存 3 类互补产物，分析时必须以 **时间 + PID + 进程名 + ErrorId** 四元组严格关联（切防 PID 复用或同份 bugreport 混杂多次 ANR）：

| 系统产物 | 路径 / 来源 | 回答的问题 | 关键局限与边界 |
| :--- | :--- | :--- | :--- |
| **1. EventLog (`am_anr`)** | `logcat -b events`（AAOS 13 tag `30008`） | **何时、谁、因为什么**（User、PID、进程名、flags、reason） | 环形缓冲区易被冲刷覆盖，需尽早保留 bugreport |
| **2. ANR Trace 文件** | `/data/anr/anr_YYYY-MM-DD-HH-MM-SS-mmm`（旧版为 `traces.txt`） | **采样瞬间各进程全部线程在执行/等待什么**，含堆/GC、调用栈与内核 `wchan` | 仅代表采样时刻截面，不能单独证明整个超时窗口的执行过程 |
| **3. DropBox 归档** | `/data/system/dropbox/`（`data_app_anr`、`system_app_anr`、`system_server_watchdog`） | **持久化完整上下文**：含 PSI 内存压力、`CPU usage`、Load、主日志摘要与 Trace 引用 | 受系统配额与轮转策略限制，普通 App 无权直读 |

> **普通 App 线上读取边界（Android 11 / API 30+）**：`ProcessErrorStateRecord` 在落盘 Trace 后会记录首位受害进程在文件中的字节起止偏移 `offsets[0]..offsets[1]`，并交给 `AppExitInfoTracker.scheduleLogAnrTrace()`（`ProcessErrorStateRecord.java:460`）。因此应用通过 `ApplicationExitInfo.getTraceInputStream()` 读到的**仅含文件前置头部与受害进程自身第一段**，不包含 `system_server` 与 Native/HAL 进程段，且环形缓冲被覆盖时可能返回 `null`。

---

## 二、`AnrHelper` 编排与 `ProcessErrorStateRecord` 五道防线

超时触发后，请求先进入 `AnrHelper.appNotResponding()`（`AnrHelper.java:80-170`），而非直接在调用方线程同步抓栈：

1. **三重入队去重**：跳过 `pid == 0`；跳过正在被 `AnrConsumer` 处理的同 `pid`；跳过已在等待队列中的同 `pid`。
2. **过期缩围保护**：`AnrConsumer` 取出任务时计算排队延迟 `reportLatency = startTime - r.mTimestamp`。在 AAOS 13 中，若超过 **`EXPIRED_REPORT_TIME_MS = 1 min`**，标记 `onlyDumpSelf = true`（仅转储受害进程自身以免继续拖垮系统）；Android 14+/17 将过期门槛收紧至 **10 s**（或开机不足 10 分钟），并引入 **early dump** 先行保存目标进程堆栈。
3. **连续 ANR 自动采样**：若距上次 ANR 不足 **`CONSECUTIVE_ANR_TIME_MS = 2 min`**，自动触发 `scheduleBinderHeavyHitterAutoSampler()` 采集 Binder 高频调用热点。

随后进入 **`ProcessErrorStateRecord.appNotResponding()`**（`ProcessErrorStateRecord.java:272-600`），按严格顺序执行：

1. **五道短路防线**：正在关机、已处于 `notResponding`、正在崩溃、已被 AM 终止、进程已死亡 → 任一命中直接返回，不重复报告。
2. **记账与打标**：置 `notResponding = true`，写 `EventLog.AM_ANR`，生成 `ErrorId` 写入 Trace 与 `FrameworkStatsLog.ANR_OCCURRED_PROCESSING_STARTED`（用于触发 Perfetto 关联抓取）。
3. **组织抓取名单并执行 `dumpStackTraces()`**（详述于下文第三节）。
4. **统计与落盘**：采集 `MemoryPressureUtil.currentPsiState()`（PSI）、`ProcessCpuTracker`（Load 与 `CPU usage`），打印主日志摘要（含 `Frozen: true/false`），写入 DropBox。
5. **处置分岔（前台弹窗 vs 后台静默强杀）**：
   - **后台静默 ANR (`isSilentAnr()`)**：与当前用户界面无关且未开启“显示所有 ANR”时，**不弹对话框、不抓其他关联进程**，直接执行 `mApp.killLocked("bg anr", REASON_ANR, true)`。因此**“用户没看到弹窗”绝不等于“没有发生 ANR”**。
   - **前台 ANR**：经 `AnrController` 计算可选弹窗延迟 `anrDialogDelayMs` 后，向 `mUiHandler` 发送 `SHOW_NOT_RESPONDING_UI_MSG` 弹出无响应对话框。

---

## 三、Trace 捕获全链路源码剖析（纠正“仅发 SIGQUIT”误区）

```mermaid
flowchart LR
    A["ProcessErrorStateRecord.appNotResponding()"] --> B["划分三批名单: firstPids / nativePids / extraPids (共享 20 s 总预算)"]
    B --> C1["Java 进程: dumpJavaTracesTombstoned() -> Debug.dumpJavaBacktraceToFileTimeout() -> tombstoned 管道"]
    B --> C2["Native 进程: Debug.dumpNativeBacktraceToFileTimeout() -> tombstoned + debuggerd"]
    C1 --> D["debuggerd_client: ①先读 /proc/pid/task/tid/wchan ②再触发信号抓栈 ③末尾追加 Waiting Channels"]
    C2 --> D
    D --> E["统一落盘 /data/anr/anr_YYYY-MM-DD-... (若整体失败再 sendSignal SIGQUIT 兜底)"]
```

### 3.1 三批抓取名单与总预算（20 s × `HW_TIMEOUT_MULTIPLIER`）

`ActivityManagerService.dumpStackTraces()`（`ActivityManagerService.java:4044-4140`）按固定顺序在 **20 s** 总预算内串行采集三批进程，任一段耗尽预算立即中止（宁缺勿拖）：

1. **`firstPids`（最高优先级）**：
   - 第 1 个必为 **ANR 受害进程自身**（主线 `pid 4772`），同时记录其文件偏移供 `ApplicationExitInfo` 截取。
   - 若非 `isSilentAnr` 且非 `onlyDumpSelf`，依次追加：父进程、`system_server`（主线 `pid 1139`）、所有 `persistent` 常驻进程（如 `SystemUI`、`CarService`），以及可能是当前输入法的进程（`isTreatedLikeActivity()`）。
2. **`nativePids`（关键底层服务）**：
   - 在 AAOS 13 的应用 ANR 路径中，来源为静态数组 **`Watchdog.NATIVE_STACKS_OF_INTEREST`**（`ProcessErrorStateRecord.java:425-435`，涵盖 `audioserver`、`cameraserver`、`mediaserver`、`surfaceflinger`、`media.codec`、`media.swcodec`、`vold`、`netd`、`keystore2`、`statsd` 等；若是 `isSilentAnr` 或 `onlyDumpSelf`，仅在受害进程本身位于该名单时才抓）。
   - **源码纠偏**：动态按 **`Watchdog.HAL_INTERFACES_OF_INTEREST`** 与 **`AIDL_INTERFACE_PREFIXES_OF_INTEREST`** 反查 HIDL/AIDL HAL 进程 PID，在 AAOS 13 中位于 `Watchdog.getInterestingNativePids()`（`Watchdog.java:850-856`），用于 `system_server` Watchdog 抓栈；普通应用 ANR 中 `media.codec` 被抓到，是因为它本身就在静态数组 `NATIVE_STACKS_OF_INTEREST` 里。
3. **`extraPids`（高 CPU 补充进程）**：
   - 若前两批完成后尚有剩余预算，由 `ProcessCpuTracker` 从 `lastPids` 中筛选案发窗口内 CPU 占用率最高的若干 Java 进程补抓，用于辅助研判 CPU 抢占。

> **重要推理边界**：某进程出现在 Trace 文件里，**只说明它命中了本轮候选规则，不自动证明它是受害进程的 Binder 对端**；反之，若文件中缺少某个进程，可能是报告过期缩围、后台 silent ANR 或 20 s 总预算耗尽截断，不能据此反推“该进程无责任”。判断单进程段完整性的依据是起始/结束标记成对出现且无 `Failed` / 超时错误标记。

### 3.2 Java 与 Native 两条抓栈通路（主路径 vs 兜底路径）

很多人仍沿用早期版本的认知：“AMS 给进程发 `SIGQUIT`，ART 写 `/data/anr/traces.txt`”。在 AAOS 13（及 Android 9+）源码中，**这一说法仅在兜底路径成立**：

- **Java 进程主路径**（`ActivityManagerService.java:4006-4027`）：调用 `dumpJavaTracesTombstoned()` → `Debug.dumpJavaBacktraceToFileTimeout()`，通过 `tombstoned` 建立受控的 intercept FD 管道直接写入目标文件。底层仍由 `debuggerd_client` 触发 ART **`"Signal Catcher"`** 线程执行 `SignalCatcher::HandleSigQuit()` → `Runtime::DumpForSigQuit()` → `ThreadList::RunCheckpoint()` 遍历输出 Java/Native 栈、Java 锁与堆 GC 统计。若 Java 转储失败或落盘字节小于 `JAVA_DUMP_MINIMUM_SIZE`，**自动降级尝试 `dumpNativeBacktraceToFileTimeout()`**。
- **Java 进程兜底路径**（`ProcessErrorStateRecord.java:456-458`）：仅当整个 `dumpStackTraces()` 返回 `tracesFile == null` 时，AMS 才直接调用 `Process.sendSignal(pid, Process.SIGNAL_QUIT)` 把受害进程堆栈兜底打到日志中。
- **Native / HAL 进程路径**：无 ART 虚拟机，调用 `Debug.dumpNativeBacktraceToFileTimeout()`，由 `tombstoned` 拉起 `debuggerd`，向目标线程发调试信号（`BIONIC_SIGNAL_DEBUGGER`）暂停后，借助 `ptrace` 与 `libunwindstack` 回溯寄存器和 ELF 符号表生成 `#00` 起头的 C/C++ 调用栈（不输出 `pthread_mutex` 锁地址与持锁线程 ID）。

> **主线案例现场实证**：在 `anr_2026-12-25-08-03-10-297` 的 `L358–L374` 中，可直接观察到正在执行本次转储的 `"Signal Catcher"` 线程完整调用栈（`SignalCatcher::Run` → `HandleSigQuit` → `Runtime::DumpForSigQuit` → `ThreadList::Dump` → `DumpCheckpoint::Run` → `DumpNativeStack`）。

### 3.3 `Waiting Channels` 采集顺序的源码真相

对照 AAOS 13 `system/core/debuggerd/client/debuggerd_client.cpp:314-324`：

```cpp
// debuggerd_trigger_dump results in every thread in the process being interrupted
// by a signal, so we need to fetch the wchan data before calling that.
std::string wchan_data = get_wchan_data(fd, tid);
int ret = debuggerd_trigger_dump(tid, dump_type, timeout_ms, std::move(copy)) ? 0 : -1;
WriteStringToFd(wchan_data, fd);
```

这是一处极关键的底层细节：**虽然 `Waiting Channels: pid <PID>` 打印在每个进程区块的末尾，但它的实际采集动作发生在发信号抓用户态栈之前！** 原因在于发信号会打断各线程当前的内核等待态；先读出 `/proc/<pid>/task/<tid>/wchan` 暂存内存，等用户态栈输出完毕后再追加写入，才能保真记录信号到来前一瞬间的真实内核阻塞函数。

---

## 四、用捕获原理秒懂 3 个反直觉实战现象

1. **为什么内核 `D` 状态线程在用户态堆栈里彻底“隐身”？**
   - `debuggerd` 与 ART `DumpCheckpoint` 均依赖线程响应信号或抵达安全点。当线程在内核驱动中陷入 **`TASK_UNINTERRUPTIBLE`（`D` 状态）** 时，Linux 内核拒绝投递任何信号（甚至 `SIGKILL`），导致 `debuggerd` 等待超时跳过该线程。
   - 而提前执行的 `/proc/<pid>/task/<tid>/wchan` 读取由内核直接查询 `task_struct` 栈顶等待函数，**完全不依赖信号投递**，因而主线案例中 `media.codec` 的 `sysTid=31421` 在堆栈区消失，却赫然现身于 `Waiting Channels`（`vb2_wait_for_all_buffers`）。
2. **为什么同一份 Trace 里不同进程的时间戳相差数秒？**
   - 主线案例中 `pid 4772`（`08:03:10.315`）、`pid 731`（`08:03:17.091`）、`pid 777`（`08:03:17.407`）相差近 7 秒。因为 `dumpStackTraces()` 按批**串行采集**，前方 `system_server` 线程数庞大或个别进程存在死锁/`D` 状态触发单进程超时，都会推迟后续进程的抓拍时刻。
   - **推论**：若一次 ANR 源于瞬时卡顿（如卡 5.2 s 后恢复），抓栈延迟几百毫秒就会导致主线程已回到空闲态 `MessageQueue.nativePollOnce`；切勿因此草率判定“主线程空闲无问题”。
3. **为什么有的 Trace 根本找不到目标进程或缺少关联 Native 进程？**
   - 目标进程在抓栈前已被 `lmkd` 杀掉或发生 Native Crash；或属于后台 silent ANR / 排队过期（`onlyDumpSelf`）；或 `firstPids` 吃光了 20 s 总预算触发中途截断。

---

## 五、ANR Trace 文件五大区块地图与日志选型

一份完整 ANR Trace（以主线 42,361 行为例）结构高度固定，自顶向下严格分为 **5 大区块**：

| 区块 | 主线行号 | 包含内容 | 阅读策略 |
| :--- | :--- | :--- | :--- |
| **1. 案情摘要** | `L1` | `Subject: ...` | **必读第 1 行**：定性类型、组件与超时等待值 |
| **2. 近期事故日志** | `L3–L205` | `--- CriticalEventLog ---` | 近 5 分钟全系统最多 20 条 Crash/ANR 摘要；仅作环境背景，**不直接定责** |
| **3. 受害进程现场** | `L208–L1730` | `----- pid 4772`（`com.yadea.launcher`） | **第一核心**：进程头部指标 + 全线程栈 + `Waiting Channels` |
| **4. 系统核心 Java 进程** | `L1733` 起 | `pid 1139`（`system_server`）及常驻 Java 进程 | 当主线程同步调用 AMS/WMS/PMS/NMS/CarService 时跳此追查 |
| **5. 底层 Native / HAL 进程** | `L28001` 起 | `audioserver`、`surfaceflinger`、`mediaserver`、`media.codec` 等 | 当主线程或下游阻塞于媒体、渲染或 HAL 时，按 `Bp` → `Bn` 跳此追查 |

### 日志选型铁律：先 Trace、再 `events`/`main`、最后 `dmesg`

| 日志源 | 核心优势 | 介入时机 |
| :--- | :--- | :--- |
| **ANR Trace（`anr_xxx`）** | 案发瞬间多进程精确快照，信噪比最高 | **第一步必看**：定性主线程状态、锁链、Binder 对端与内核 `wchan` |
| **`logcat -b events` / `main`** | 连续时间轴，`am_anr`、`CPU usage`、Load、PSI、业务日志 | ① 主线程为 `nativePollOnce` 需还原前几秒现场；② 已锁定底层异常线程（如 `31404`/`31421`）需向前溯源触发者 |
| **内核 `dmesg` / `kmsg`** | 驱动报错、`hung_task`、`oom`/`lmkd`、存储与热控原始日志 | `Waiting Channels` 检出内核 `D` 状态驱动死等、高 `iowait` 或高温降频时提取 BSP 定责证据 |
