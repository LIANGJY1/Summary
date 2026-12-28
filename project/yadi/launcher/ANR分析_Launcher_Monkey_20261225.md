# `com.yadea.launcher` Monkey 压测 ANR 根因分析与全链路排查实战

> 本文以 2026-12-25 车机 Monkey 压测停止后 `com.yadea.launcher` 发生的应用程序无响应 (ANR, Application Not Responding) 为真实案例，完整展开从「日志选型」「文件结构解剖」「逐行逐字段判读」到「跨进程与内核态锁链追踪」的每一个动作与推导逻辑。既作为本案的根因复盘，也可作为后续独立分析 Android ANR 的标准实战手册。

---

## 一、结论速览与跨进程阻塞全链路

1. **排除误判**：截图红框标注的 `libkanzi.so` 并非本次 ANR 的根因。该行仅为 `Libraries:` 进程已加载动态库清单；Trace 中所有 Kanzi 资源加载与序列帧线程均处于正常空闲休眠状态。
2. **双因叠加**：本次 ANR 是**底层硬件解码驱动死等引发的跨进程级联阻塞**与**应用主线程同步调用 `MediaPlayer.create()`** 叠加导致：
   - **系统 / 板级支持包 (BSP, Board Support Package) 侧根因**：Monkey 高频随机压测触发 UNISOC 硬件视频解码驱动异常，`media.codec` 进程工作线程 `sysTid=31421` 在内核态陷入不可中断睡眠（`vb2_wait_for_all_buffers`），锁死整个 `media.codec` 进程，进而耗尽 `/system/bin/mediaserver` 全部常规 Binder 线程池。
   - **Launcher 应用侧直接诱因**：`com.yadea.launcher` 在 UI 主线程通过 [PetCore.kt](file:///home/liang/Project/Reachauto/YaDi/yadea_master/application/Launcher/src/main/java/com/yadea/launcher/pet/PetCore.kt#L139-L155) 与 [PetSoundPlayer.kt](file:///home/liang/Project/Reachauto/YaDi/yadea_master/application/Launcher/src/main/java/com/yadea/launcher/pet/platform/PetSoundPlayer.kt#L49) 同步调用 `MediaPlayer.create()`，向已瘫痪的 `mediaserver` 发起同步进程间通信 (IPC, Inter-Process Communication) 请求并永久阻塞，导致主线程 13 秒无法响应触摸输入，触发 `Input dispatching timed out`。

```mermaid
flowchart TD
    A["com.yadea.launcher (PID 4772)<br/>main 线程 (sysTid=4772)<br/>PetSoundPlayer.play -> MediaPlayer.create()"] -->|"同步 Binder IPC<br/>BpMediaPlayerService::create"| B["/system/bin/mediaserver (PID 731)<br/>全部常规 binder:731_* 线程耗尽<br/>全卡在 NuPlayerDriver::reset()"]
    B -->|"NPDecoder (31404) -> CodecLooper (31406)<br/>同步 HIDL IPC: BpHwOmxNode::_hidl_freeNode"| C["media.codec (PID 777)<br/>HwBinder:777_4 (sysTid=21480)<br/>持 OMXStore 锁 -> vda_component_Destructor 等组件锁"]
    B -->|"大量 CodecLooper<br/>同步 HIDL IPC: BpHwOmx::_hidl_allocateNode"| D["media.codec (PID 777)<br/>主线程 777 持 Omx 锁等 OMXStore 锁<br/>其余 17 个 HwBinder 线程等 Omx 锁"]
    D -.->|"等待 OMXStore 锁"| C
    C -.->|"等待 vda_component 组件锁"| E["Linux 内核驱动 (PID 777, sysTid=31421)<br/>D 状态不可中断睡眠<br/>wchan: vb2_wait_for_all_buffers"]
```

---

## 二、拿到一堆日志，先打开哪个文件？什么是 ANR Trace？

现场收集到的日志通常分为两类：

1. **ANR Trace 文件**：[anr_2026-12-25-08-03-10-297](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297)（来自车机 `/data/anr/` 目录）。
2. **全量运行日志压缩包**：`vstgloballogcontrol.zip`（含 `.z01` ~ `.z03` 分卷，解压后通常为 `logcat_*.txt`、`kernel/dmesg` 等）。

### 2.1 什么是 ANR Trace？如何捕获？底层原理是什么？

#### **1. 什么是 ANR Trace**

**ANR Trace**（堆栈追踪快照文件）是 Android 系统在判定某个应用无响应的瞬间，由系统框架层自动触发、面向**受害进程及上下游关联系统/底层进程**采集并落盘的一份**多进程线程状态快照**。

- **落盘位置与命名**：Android 8.0 及以上版本默认独立生成于 `/data/anr/anr_YYYY-MM-DD-HH-MM-SS-mmm`（早期版本合并写入 `/data/anr/traces.txt`）。
- **核心构成**：一份完整的 ANR Trace 并非只有业务代码堆栈，而是由 3 类现场证据拼装而成：
  1. **案发元信息**：`Subject`（触发类型、目标组件、超时时长）与 `CriticalEventLog`（近期全系统 Crash / ANR 摘要）。
  2. **用户态现场**：各进程运行时指标（堆内存、垃圾回收 (GC, Garbage Collection)、加载库）以及全部线程的 Java / Native 调用栈与锁状态。
  3. **内核态现场**：紧跟在每个进程堆栈末尾的 `Waiting Channels`，记录每条线程此刻阻塞在 Linux 内核的哪个等待函数。

#### **2. 它是如何捕获的（触发 → 选进程 → 抓栈 → 落盘全链路）**

```mermaid
flowchart LR
    A["1. 超时触发<br/>InputDispatcher / AMS 超时检测"] --> B["2. 确定抓取名单<br/>First PIDs -> Native PIDs -> Extra PIDs"]
    B --> C1["3A. Java 进程<br/>AMS 发送 SIGQUIT (3)<br/>ART Signal Catcher 线程响应"]
    B --> C2["3B. Native / HAL 进程<br/>tombstoned 拉起 debuggerd<br/>发调试信号 + 栈回溯"]
    C1 --> D["4. 追加内核等待点<br/>读取 /proc/pid/task/tid/wchan"]
    C2 --> D
    D --> E["5. 统一落盘<br/>/data/anr/anr_YYYY-MM-DD-..."]
```

1. **第一步：超时监测与触发机制**
   - **输入事件型（`Input dispatching timed out`，本案类型）**：输入分发器 (`InputDispatcher`) 通过 `InputChannel` 将触摸或按键事件发给应用窗口后，若超过阈值（常规 5 s，部分场景会动态延长）仍未收到应用消费完回传的 `finish` 回执，即回调窗口管理服务 (WMS, Window Manager Service) 通知活动管理服务 (AMS, Activity Manager Service) 触发 ANR。
   - **四大组件型（Service / Broadcast / ContentProvider）**：AMS 在向应用派发启动服务、前台广播等消息前，先在自身 `Handler` 中投递一条延时超时消息（例如前台服务 20 s、前台广播 10 s）；若应用按时完成回调，则移除该延时消息，若超时未移除则触发 ANR。

2. **第二步：AMS 按优先级分批确定抓取名单**
   - 触发后，AMS 执行 `ProcessErrorStateRecord.appNotResponding()` → `StackTracesDumpHelper.dumpStackTraces()`，按优先级把进程分为 3 批依次抓栈：
     - **First PIDs（最高优）**：ANR 受害进程（本案进程标识 (PID, Process Identifier) `4772`）、`system_server`（`pid 1139`）以及持久进程和最近活跃进程。
     - **Native PIDs（关键底层服务）**：系统预置关注的底层进程列表（`Watchdog.NATIVE_STACKS_OF_INTEREST`）加上 Binder 调用关系关联出的硬件抽象层 (HAL, Hardware Abstraction Layer) 进程，如 `surfaceflinger`、`audioserver`、`mediaserver`、`media.codec`。
     - **Extra PIDs（按需补充）**：若前面抓完后尚未耗尽总时间预算，再按 CPU 采样补抓高负载进程。

3. **第三步：向目标进程抓栈（Java 与 Native 走两条完全不同的底层通路）**

| 进程类型 | 代表进程（本案） | 触发方式与执行主体 | 底层抓栈原理 |
| :--- | :--- | :--- | :--- |
| **Java 进程** | `com.yadea.launcher`（4772）、`system_server`（1139） | AMS 调用 `Process.sendSignal(pid, SIGNAL_QUIT)` 发送 `SIGQUIT`（信号 3） | Android 运行时 (ART, Android Runtime) 虚拟机启动时常驻 **`"Signal Catcher"`** 守护线程专门拦截 `SIGQUIT`。收到信号后依次调用 `SignalCatcher::HandleSigQuit()` → `Runtime::DumpForSigQuit()` → `ThreadList::Dump()` → `ThreadList::RunCheckpoint()`，借助检查点 (`DumpCheckpoint`) 采集所有线程的 Java / Native 栈、锁持有关系与 GC 统计，经套接字交由 `tombstoned` 写入 ANR 文件 |
| **Native / HAL 进程** | `mediaserver`（731）、`media.codec`（777） | AMS 调用 `Debug.dumpNativeBacktraceToFileTimeout()` 请求守护进程 `tombstoned` 拉起 **`debuggerd`** | Native 进程没有 ART 虚拟机和 `Signal Catcher`。`debuggerd` 向目标进程发送调试信号（`BIONIC_SIGNAL_DEBUGGER` / `tkill`）触发信号处理或拦截，结合 `libunwindstack` 逐线程回溯寄存器与调用栈，写回同一份 ANR 文件 |

> **现场眼见为实**：直接翻开本案 Trace 的 [L358-L374](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L358-L374)，就能亲眼看到正在干活抓栈的 `"Signal Catcher"` 线程本人，它的调用栈完整印证了上述 ART 抓栈链路：
>
> ```text
> "Signal Catcher" daemon prio=10 tid=6 Runnable
>   | sysTid=4809 nice=-20 cgrp=foreground ... state=R
>   | held mutexes= "mutator lock"(shared held)
>   native: #00 ... libart.so (art::DumpNativeStack(...)+148)
>   native: #01 ... libart.so (art::Thread::DumpStack(...)+340)
>   native: #02 ... libart.so (art::DumpCheckpoint::Run(art::Thread*)+1036)
>   native: #03 ... libart.so (art::ThreadList::RunCheckpoint(...)+504)
>   native: #04 ... libart.so (art::ThreadList::Dump(...)+1820)
>   native: #05 ... libart.so (art::ThreadList::DumpForSigQuit(...)+1400)
>   native: #06 ... libart.so (art::Runtime::DumpForSigQuit(...)+208)
>   native: #07 ... libart.so (art::SignalCatcher::HandleSigQuit()+1372)
>   native: #08 ... libart.so (art::SignalCatcher::Run(void*)+340)
> ```

4. **第四步：追加内核态 `Waiting Channels`**
   - 无论 Java 还是 Native 进程，用户态抓栈结束后，系统都会直接遍历内核虚拟文件系统 `/proc/<pid>/task/<tid>/wchan`，将每条线程此刻在 Linux 内核中的睡眠等待函数名追加到该进程区块底部。

#### **3. 为什么要这样设计？理解原理后能看懂哪 3 个关键实战现象？**

1. **为什么不能只抓受害进程，必须连带抓 `system_server` 和一堆 Native / HAL 进程？**
   - Android 是重度依赖 Binder IPC 的跨进程协作架构，App 主线程卡死常常只是“受害末端”。本案中如果只抓 `com.yadea.launcher`，只能看到主线程停在 `BpMediaPlayerService::create`，根本无法追到 `mediaserver` 线程池耗尽，更无法定位到 `media.codec` 里的内核驱动死等。
2. **为什么本案 `media.codec` 的 `sysTid=31421` 在堆栈区“隐身”，却在 `Waiting Channels` 中现身？**
   - `debuggerd` 抓用户态栈依赖向目标线程投递信号；而 Linux **D 状态（`TASK_UNINTERRUPTIBLE`，不可中断睡眠）** 线程在内核驱动返回前拒绝处理任何信号，`debuggerd` 超时只能放弃打印其用户态栈。相反，读取 `/proc/<pid>/task/<tid>/wchan` 无需发信号，由内核直接暴露其卡死函数 `vb2_wait_for_all_buffers`，这就是系统额外附带 `Waiting Channels` 的根本原因。
3. **为什么同一份 ANR 文件中，不同进程的抓拍时间戳会相差数秒？**
   - 对比本案 Trace 时间戳：`pid 4772`（Launcher）抓拍于 `08:03:10.315`，`pid 731`（`mediaserver`）抓拍于 `08:03:17.091`，`pid 777`（`media.codec`）抓拍于 `08:03:17.407`，前后相差近 **7 秒**。
   - 因为 `dumpStackTraces()` 是**按优先级串行抓取**且受单进程与全局超时预算约束的；一旦排在前面的某个进程卡顿或存在 D 状态线程拖慢响应，后面进程的抓拍时间就会顺延。同样地，如果某个“短暂卡顿型 ANR”在系统发 `SIGQUIT` 时刚好结束，抓到的主线程堆栈就会显示为空闲的 `MessageQueue.nativePollOnce`，此时就需要转向 `logcat` 回溯案发前几秒的现场。

---

### 2.2 铁律：分析 ANR，永远先打开 `anr_xxx`，不要一上来就大海捞针翻 `logcat`

**为什么要这样做？**

- **`anr_xxx` 是案发瞬间的“高清定格照片”**：如上所述，它直接冻结并记录了受害进程及所有关联系统、底层服务线程此刻精确停在代码哪一行与内核哪个等待点，能第一时间告诉你「卡在哪里」。
- **`logcat` 是“案发前后的监控录像”**：体积动辄数百 MB，信息极杂。只有在以下两种情况下才需要带着明确线索去翻它：
  1. `anr_xxx` 里主线程已经是空闲状态（栈顶停在 `MessageQueue.nativePollOnce`），说明抓拍时卡顿刚好结束，必须去 `logcat` 查 `am_anr`、CPU 占用与业务耗时日志来还原几秒前的现场。
  2. 已经通过 `anr_xxx` 锁定了根因进程（例如本案已锁定 `media.codec` 卡死），想往前追溯**案发前几分钟是哪个 App 播了哪个视频触发的**，才带着具体关键词去 `logcat` 精准检索。

---

## 三、先看懂这张“地图”：42,361 行的 ANR 文件里都装了什么？

几万行的 ANR 文件看似庞大，实则结构高度规整，从上到下固定分为 5 大区块（可在 Notepad++ 中按行号对照浏览）：

| 区块 | 本文件行号 | 里面装的是什么 | 为什么系统要把它塞进来 |
| :--- | :--- | :--- | :--- |
| **1. 案情摘要** | [L1](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1) | `Subject: ...` | 一句话定性：**哪种 ANR、哪个页面、等了多久** |
| **2. 近期事故记录** | [L3-L205](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L3-L205) | `--- CriticalEventLog ---` | 记录案发前 5 分钟（`window_ms: 300000`）内全系统最近 20 次 Crash / ANR，判断是否整机雪崩 |
| **3. 受害进程现场** | [L208-L1730](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L208-L1730) | 进程标识 (PID, Process Identifier) `4772`（`com.yadea.launcher`） | **第一分析目标**：含进程体检指标、全部线程堆栈与 `Waiting Channels` |
| **4. 系统核心 Java 进程** | [L1733](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1733) 起 | `pid 1139`（`system_server`）等 | 若受害者卡在调用系统服务（AMS / WMS / PMS 等），在此追查对端 |
| **5. 底层 Native / HAL 进程** | [L28001](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L28001) 起 | `audioserver`(569)、`surfaceflinger`(655)、`mediaserver`(731)、`media.codec`(777) 等 | 若受害者卡在渲染、音频、视频、相机等硬件抽象层 (HAL, Hardware Abstraction Layer) 服务，顺藤摸瓜追到这里 |

> **关键认知**：文件内**每一个进程**（无论是 Java 进程还是 Native 进程）后面都紧跟着两段内容：
>
> - **上段（线程堆栈）**：用户态调用栈，告诉你代码跑到了哪个函数。
> - **下段（`Waiting Channels`）**：内核态等待函数，直接读取 Linux `/proc/<pid>/task/<tid>/wchan`，告诉你线程在 Linux 内核里卡在哪个等待点。**本案最后揪出驱动元凶全靠这一段。**

---

## 四、手把手精读全链路（看什么 + 为什么看 + 如何推导下一步）

### 4.1 第 1 步：读 `Subject` 和 `CriticalEventLog`（[L1-L205](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1-L205)）

#### **1. 看什么**

打开 [anr_2026-12-25-08-03-10-297](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1)，先看第 1 行：

```text
Subject: Input dispatching timed out (5319163 com.yadea.launcher/com.yadea.launcher.function.main.view.MainActivity (server) is not responding. Waited 13000ms for MotionEvent(..., source=TOUCHSCREEN, ..., action=DOWN, ..., pointers=[0: (923.0, 577.0)]))
```

#### **2. 为什么看这个**

Android 有 4 种常见 ANR 类型，不同类型排查方向完全不同：

- `Input dispatching timed out`：触摸或按键事件发给当前窗口，但**主线程 `Looper` 一直被前一个任务占着**，超过阈值（标准 5 s，此处已等待 `13000ms`）仍未取出该输入事件。→ **结论：100% 盯着 `MainActivity` 所在进程的主线程查。**
- 其他 3 种：`Executing service`（Service 生命周期超时）、`Broadcast of Intent`（广播接收超时）、`ContentProvider not responding`（Provider 响应超时）。

再扫一眼 [L3-L205](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L3-L205) 的 `CriticalEventLog`：

- 里面连续记录了 20 次 `com.adayo.fotaapp` 的 `java.lang.ClassNotFoundException` 崩溃（时间戳从 `...985376` 到 `...989xxx`，约 150 ms 崩一次）。
- **为什么要看它，但又不能立刻下结论？** 它只是告诉你「车机后台有个叫 `fotaapp` 的进程在疯狂重启崩溃」，可能是背景噪音，也可能抢占了 CPU 或 AMS 锁；到底是不是它害死了 Launcher，必须看下一节 Launcher 主线程到底卡在什么地方。

---

### 4.2 第 2 步：给受害进程做“基础体检” + 破除截图误区（[L208-L354](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L208-L354)）

#### **1. 重点核对 3 组核心指标**

在 `----- pid 4772`（`com.yadea.launcher`）下面，不需要逐行细读全部垃圾回收 (GC, Garbage Collection) 直方图，只抓 **3 组核心信息**：

1. **进程存活时间**（[L323](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L323)）：
   - `timestamp_since_start_ms: 42290`。
   - **为什么看这个？** 说明 Launcher 进程 42 秒前刚启动（可能是 Monkey 期间被杀后重新拉起），有助于还原业务上下文（如刚启动不久触发了萌宠开场或首次点击音效逻辑）。

2. **堆内存与 GC 阻塞**（[L226](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L226)、[L288-L296](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L288-L296)）：

```text
Heap: 53% free, 12MB/27MB; 211463 objects
Max memory 192MB
Total mutator paused time: 251us
Total GC count: 1
Total blocking GC count: 0
```

   - **为什么看这个？** 当内存泄漏接近内存溢出 (OOM, Out of Memory) 时，Android 运行时 (ART, Android Runtime) 会频繁触发 `Blocking GC`，把主线程整个冻住（Stop-The-World）导致 ANR。这里总堆上限 192 MB，仅使用 12 MB，阻塞 GC 为 **0 次**，暂停时间仅 251 微秒 → **一秒排除内存与 GC 原因**。

3. **避坑重点 —— 截图红框里的 [L225](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L225) `Libraries:` 行**：

```text
Libraries: /system_ext/priv-app/NsrLauncher/NsrLauncher.apk!/lib/arm64-v8a/libkanzi.so libandroid.so ... (14)
```

   - **为什么它不是原因？** 该行是 ART 输出的进程元信息，仅记录该进程自启动以来通过 `System.loadLibrary()` 加载过的所有 Native 动态库清单，并不代表该库此刻正在占用主线程或引发阻塞。
   - **如何科学排除 Kanzi？** 真正要看的是 Kanzi 线程此刻在干什么：翻到 [L1405-L1638](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1405-L1638)，可以看到 Kanzi 的资源加载线程（`Thread-7`、`Thread-9`、`RLT 2`，位于 `kanzi::ResourceManager::loaderThreadFunction`）和全部序列帧线程（`SequenceFramePlugin::decompressTexture`）全部停在 `pthread_cond_wait`（`condition_variable::wait`），属于“无任务、正常休眠”。

---

### 4.3 第 3 步：逐字段解剖 Launcher 的 `"main"` 线程（[L377-L407](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L377-L407)）

在 Notepad++ 中按 `Ctrl+F` 搜索 `"main"`，直接跳到第 377 行。**这是整份文件最核心的 30 行，每个字段都值得读透。**

```text
"main" prio=5 tid=1 Native
  | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72b44728 self=0xb400006ecec917b0
  | sysTid=4772 nice=0 cgrp=foreground sched=0/0 handle=0x701b0994f8
  | state=S schedstat=( 3046824631 4463828482 5297 ) utm=175 stm=128 core=5 HZ=100
  | stack=0x7fc9164000-0x7fc9166000 stackSize=8188KB
  | held mutexes=
  native: #00 pc 00000000000ab9e8  /apex/com.android.runtime/lib64/bionic/libc.so (__ioctl+8)
  native: #01 pc 000000000005d99c  /apex/com.android.runtime/lib64/bionic/libc.so (ioctl+156)
  native: #02 pc 000000000005d3c8  /system/lib64/libbinder.so (android::IPCThreadState::talkWithDriver(bool)+280)
  native: #03 pc 000000000005e5f8  /system/lib64/libbinder.so (android::IPCThreadState::waitForResponse(android::Parcel*, int*)+72)
  native: #04 pc 000000000005e328  /system/lib64/libbinder.so (android::IPCThreadState::transact(...)+216)
  native: #05 pc 0000000000055cdc  /system/lib64/libbinder.so (android::BpBinder::transact(...)+188)
  native: #06 pc 0000000000048df4  /system/lib64/libmedia.so (android::BpMediaPlayerService::create(...)+596)
  native: #07 pc 000000000003d61c  /system/lib64/libmedia.so (android::MediaPlayer::setDataSource(int, long, long)+252)
  native: #08 pc 000000000006f998  /system/lib64/libmedia_jni.so (android_media_MediaPlayer_setDataSourceFD(...)+200)
  at android.media.MediaPlayer._setDataSource(Native method)
  at android.media.MediaPlayer.setDataSource(MediaPlayer.java:1272)
  at android.media.MediaPlayer.create(MediaPlayer.java:997)
  at com.yadea.launcher.pet.platform.PetSoundPlayer.play(PetSoundPlayer.kt:49)
  at com.yadea.launcher.pet.PetCore.dispatch(PetCore.kt:155)
  at com.yadea.launcher.pet.PetCore.onEvent$lambda$2(PetCore.kt:140)
  ...
  at android.os.Looper.loop(Looper.java:288)
```

#### **1. 先看头部 6 行属性（为什么要看每一个字段？）**

| 字段 | 本案的值 | 它代表什么 & 为什么要看它 |
| :--- | :--- | :--- |
| **`Native`**（第 1 行末尾） | `Native` | ART 虚拟机视角的状态，表示正在执行 Java 原生接口 (JNI, Java Native Interface) / C++ 代码。若是 `Blocked` 说明在等 Java `synchronized` 锁；若是 `Runnable` 说明在跑 Java 代码 |
| **`sysTid=4772`** | `4772` | **Linux 内核线程标识 (TID, Thread Identifier)**（主线程 `sysTid == pid`）。记住这个数字，后面查 `Waiting Channels` 靠它对号入座 |
| **`cgrp=foreground`** | `foreground` | 调度分组是前台（正常）。如果主线程变成 `background`，可能是进程被误切到后台组导致 CPU 被严重限流 |
| **`state=S`** | `S` | **Linux 内核态状态**：`R` = 正在运行或排队等 CPU，`S` = Sleeping（主动睡眠等事件），`D` = 不可中断睡眠（硬等驱动或 I/O）。此处为 `S`，说明主线程**不是在死循环跑 CPU，也不是抢不到 CPU 饿死**，而是在主动睡觉等某个结果 |
| **`schedstat=(A B C)`** | `(3046824631 4463828482 5297)` | `A` = 累计占用 CPU 纳秒数（3.04 s），`B` = 在 CPU 就绪队列排队等待的纳秒数（4.46 s），`C` = 被调度次数（5297 次）。**为什么要看 `B`？** 若 `B` 极大且 `state=R`，说明整机 CPU 100% 满载主线程抢不到核；此处 `state=S` 且运行/等待比正常，排除“CPU 饿死”（同时排除前面 `fotaapp` 崩溃吃满 CPU 害死 Launcher 的猜想） |
| **`utm=175 stm=128`（`HZ=100`）** | 1.75 s / 1.28 s | `utm` = 用户态 CPU 时间，`stm` = 内核态 CPU 时间，单位 `1 / HZ = 10 ms`。进程活了 42 秒主线程一共才用 3 秒 CPU，再次铁证**主线程不是在疯狂计算，而是在死等** |
| **`held mutexes=`** | 空 | 未持有 ART 内部锁 |

> **主线程 4 种典型卡死形态速查**：
>
> 1. `Runnable` + `utm` 极高 → 死循环或主线程重计算（直接优化栈顶业务代码）。
> 2. `Blocked` + `waiting to lock <0x...>` → 进程内死锁或锁竞争（同进程搜锁地址找持锁线程）。
> 3. `Native` + `state=S` + `IPCThreadState::waitForResponse` + `BpXxx` → **跨进程同步 Binder 阻塞（本案属于此类，必须追对端进程）**。
> 4. `Native` + `MessageQueue.nativePollOnce` → 抓拍时主线程已恢复空闲（需转查 `logcat` 历史耗时与系统负载）。

#### **2. 再看调用栈（完整逐行读懂 Java 栈 + Native 栈）**

看调用栈有一个最重要的前提：**调用栈是“倒着长的”（越往下越早执行，越往上越接近此刻真正卡住的那一行）**。

- **第一段：Java 层（从下往上读，找到“是谁触发的”）**：
  1. `Looper.loop()` → `Handler.dispatchMessage()`：主线程从消息队列取出一条 `Runnable` 执行。
  2. `PetCore.kt:140` → `PetCore.kt:155`：对照工程源码 [PetCore.kt](file:///home/liang/Project/Reachauto/YaDi/yadea_master/application/Launcher/src/main/java/com/yadea/launcher/pet/PetCore.kt#L139-L155)，`onEvent()` 把状态机指令 `mainHandler.post` 到主线程，`dispatch()` 遇到 `PetCommand.PlaySound` 就调用了 `soundPlayer.play(...)`。
  3. `PetSoundPlayer.kt:49`：对照源码 [PetSoundPlayer.kt](file:///home/liang/Project/Reachauto/YaDi/yadea_master/application/Launcher/src/main/java/com/yadea/launcher/pet/platform/PetSoundPlayer.kt#L49)，直接调用 `MediaPlayer.create(...)`。
  4. `MediaPlayer.create()` → `setDataSource()` → `at android.media.MediaPlayer._setDataSource(Native method)`：Java 层代码走到头，通过 JNI 跳进 C++ Native 层。

- **第二段：Native 层（先学会拆解“单行语法”，再逐行看懂 `#08` → `#00`）**：

  很多人第一次看 `native: #00 ...` 这 9 行会觉得像天书，其实每一行的格式都是固定的 6 段，**真正需要看的只有 3 段，另外 3 段直接忽略即可**：

  以 `#03` 这一行为例拆开看：

```text
native: #03 pc 000000000005e5f8 /system/lib64/libbinder.so (android::IPCThreadState::waitForResponse(...)+72) (BuildId: 5342...)
```

| 片段位置 | 原文示例 | 是否必看 | 含义与作用 |
| :--- | :--- | :---: | :--- |
| **1. 层级标记** | `native:` | 看一眼 | 表示这是 C / C++ 原生代码帧（与下方 Java 的 `at ...` 区分） |
| **2. 栈帧序号** | `#03` | **必看** | `#00` 是此刻 CPU 停住的最顶层；数字越大越早调用（执行顺序为 `#08` → `#07` → ... → `#00`） |
| **3. 指令地址** | `pc 000000000005e5f8` | 忽略 | 程序计数器 (PC, Program Counter) 指令地址偏移，仅做符号还原时才用 |
| **4. 动态库路径** | `/system/lib64/libbinder.so` | **必看** | 所属 `.so` 动态库，一眼判断当前处于哪一层（业务库 / Binder / C 标准库） |
| **5. 函数与偏移** | `(android::IPCThreadState::waitForResponse(...)+72)` | **必看** | `C++ 命名空间::类名::函数名` + 函数内字节偏移量，直接说明卡在哪个函数 |
| **6. 构建标识** | `(BuildId: 5342...)` | 忽略 | 编译指纹哈希，日常 ANR 分析直接无视 |

  掌握语法后，按**真实的执行时间顺序**（从底部的 `at _setDataSource` 逐层调用至顶部的 `#00 __ioctl`），逐帧拆解这 10 行调用链的职责与边界：

| 执行顺序（栈帧） | 所属 `.so` 动态库 | 函数名 | 技术职责与执行状态说明 |
| :--- | :--- | :--- | :--- |
| **第 1 步**<br/>`at ..._setDataSource` | Java 层 | `MediaPlayer._setDataSource(Native method)` | Java 层 `MediaPlayer` 为客户端封装层，实际媒体播放实例由系统进程 `mediaserver` 管理；此处通过 JNI 进入 Native 层 |
| **第 2 步**<br/>`#08` | `libmedia_jni.so` | `android_media_MediaPlayer_setDataSourceFD` | **JNI 桥接层**：将 Java 传入的文件描述符 (FD, File Descriptor)、偏移量及长度转换为 C++ 参数，调用 Native `MediaPlayer` 对象 |
| **第 3 步**<br/>`#07` | `libmedia.so` | `android::MediaPlayer::setDataSource` | **Native 客户端 `MediaPlayer`**：在设置数据源前，需要先向 `MediaPlayerService` 请求创建一个远程服务端播放器实例，因此调用 `create()` |
| **第 4 步**<br/>`#06`（★ 业务目标帧） | `libmedia.so` | `android::BpMediaPlayerService::create` | **Binder 客户端代理入口**：`Bp` 表示 Binder Proxy（客户端代理），对应运行在 `/system/bin/mediaserver` 中的服务端 `MediaPlayerService`。此处将 `create()` 参数序列化进 `Parcel` 缓冲区，准备发起跨进程调用 |
| **第 5 步**<br/>`#05` | `libbinder.so` | `android::BpBinder::transact` | **通用 Binder 代理层**：持有对端服务的 Binder 句柄 (`mHandle`)，通过 `transact()` 发起一次跨进程事务，转交给当前线程的 `IPCThreadState` |
| **第 6 步**<br/>`#04` | `libbinder.so` | `android::IPCThreadState::transact` | **线程 Binder 事务分发**：将 `BC_TRANSACTION` 命令与 `Parcel` 数据写入内核发件缓冲；由于本次调用未设置异步标志 `FLAG_ONEWAY`，随后进入同步等待逻辑 |
| **第 7 步**<br/>`#03`（★ 阻塞定性帧） | `libbinder.so` | `android::IPCThreadState::waitForResponse` | **同步等待对端回执**：内部执行循环，持续等待 Binder 驱动返回 `BR_REPLY` 响应包。在对端 `mediaserver` 返回结果前，该函数不会退出，调用线程将持续阻塞 |
| **第 8 步**<br/>`#02` | `libbinder.so` | `android::IPCThreadState::talkWithDriver` | **Binder 驱动读写交互**：封装 `binder_write_read` 结构体，通过 `/dev/binder` 设备节点将待发送事务提交给内核，并请求读取返回数据 |
| **第 9 步**<br/>`#01` | `libc.so` | `ioctl` | **C 标准库系统调用封装**：用户态进程向 Linux 内核设备驱动发送 I/O 控制请求的标准接口 |
| **第 10 步**<br/>`#00`（★ 最终阻塞点） | `libc.so` | `__ioctl+8` | **陷入内核态睡眠**：通过底层系统调用指令进入 Linux 内核 Binder 驱动；因对端无响应，内核将该线程置于可中断睡眠状态（对应上方 `state=S` 与下方 `Waiting Channels` 中的 `binder_thread_read`） |

> **以后实战“3 秒速看”口诀（不用每次逐行背）**：
>
> 看到 `native: #00 ~ #05` 这一整块 `libc.so` + `libbinder.so`，把它们**打包看成一个固定模板**——只要里面出现了 **`IPCThreadState::waitForResponse`**，就代表“发了跨进程同步请求，正在死等对端回信”；然后眼睛直接往下挪，**盯住离开 `libbinder.so` 后的第 1 行业务库帧**（本案就是 `#06 libmedia.so` 的 `BpMediaPlayerService::create`），瞬间就能读出完整结论：**`com.yadea.launcher`（PID 4772）的 UI 主线程，正在死等系统进程 `/system/bin/mediaserver`（PID 731）里的 `MediaPlayerService` 执行 `create()` 返回！**

#### **3. 进程间关系一图讲清：谁的主线程？等谁的 `MediaPlayerService`？**

为了避免把“应用进程”和“系统多媒体进程”混在一起，先彻底明确本案涉及的 **3 个独立进程及其分工关系**：

| 进程名与 PID | 角色定位 | 归属与生命周期 | 它在本案中的状态 |
| :--- | :--- | :--- | :--- |
| **`com.yadea.launcher`**（PID 4772） | **客户端 App 进程（受害者）** | 桌面应用自身进程，拥有负责界面绘制与响应触摸的 **UI 主线程（`"main"`, `sysTid=4772`）** | 在 UI 主线程调用 `MediaPlayer.create()`，只拿着远程代理 `BpMediaPlayerService`，同步等待回信被卡死，13 s 无法响应触摸而报 ANR |
| **`/system/bin/mediaserver`**（PID 731） | **全系统共享的多媒体服务端进程（中转枢纽）** | Android 开机由 `init` 启动的常驻系统进程，托管着全机唯一的 **`MediaPlayerService`** 与播放引擎 `NuPlayer` | 全车机所有 App（桌面、视频、音乐等）的 `MediaPlayer` 请求都汇聚到这里；此时它的 16 个常规 Binder 接待线程已全部被旧请求拖死，根本腾不出手接待 Launcher 的 `create()` |
| **`media.codec`**（PID 777） | **全系统共享的底层硬件编解码 HAL 进程（根因现场）** | 开机启动的底层编解码服务进程，负责调用 UNISOC 视频硬件驱动（VPU） | 内部工作线程 `sysTid=31421` 在内核驱动里死等（`vb2_wait_for_all_buffers`），锁死整个进程，连带把上游的 `mediaserver` 全部堵死 |

```mermaid
sequenceDiagram
    participant L as com.yadea.launcher (PID 4772)<br/>UI 主线程 (sysTid=4772)
    participant K as Linux 内核 Binder 驱动<br/>(/dev/binder)
    participant M as /system/bin/mediaserver (PID 731)<br/>全局共享 MediaPlayerService
    participant C as media.codec (PID 777)<br/>全局共享硬件编解码服务

    Note over M,C: 此前其他视频播放触发 media.codec 驱动卡死<br/>已将 mediaserver 全部 16 个常规 Binder 线程占满卡死
    L->>K: 1. 调 MediaPlayer.create()<br/>经 BpMediaPlayerService::create 发起同步 Binder 请求
    K-->>M: 2. 投递请求到 mediaserver 待处理队列<br/>(但无空闲 binder:731_* 线程接单)
    Note over L: 3. Launcher 主线程卡在 waitForResponse()<br/>陷入内核睡眠死等回信，无法响应触摸 -> 13s 后 ANR
```

- **一句话总结因果关系**：
  - **谁等谁**：是 **Launcher 应用进程（PID 4772）的 UI 主线程**，在等 **Android 系统全局公共进程 `mediaserver`（PID 731）里的 `MediaPlayerService`**。
  - **为什么别人出事会牵连 Launcher**：因为 Android 出于权限与硬件资源管控，不允许 App 在自己进程里直接操作音视频硬件，全车机所有 App 的 `MediaPlayer` 都必须通过 Binder 跨进程找**同一个 `mediaserver`** 干活。只要整机里任何一个 App 把底层共享的 `media.codec` / `mediaserver` 拖死，任何在 **UI 主线程**同步调用 `MediaPlayer` 的 App 都会立刻被连坐卡死报 ANR！

#### **4. 专项拆解：`IPCThreadState::waitForResponse` 与 `BpXxx` 是什么？在堆栈里怎么看？**

在 Android ANR 分析中，**`IPCThreadState::waitForResponse` + `BpXxx`** 是跨进程卡死最核心的识别指纹，看懂这一对组合就能直接解决绝大多数跨进程 ANR。

**（1）`IPCThreadState::waitForResponse` 是什么？**

- **`IPCThreadState`** 是 Android Binder 通信框架（位于 `libbinder.so` 或 `libhidlbase.so`）为每条线程维护的线程本地存储 (TLS, Thread-Local Storage) 通信管家，专门负责与 Linux 内核的 Binder 驱动（`/dev/binder`、`/dev/hwbinder` 等）收发数据。
- 当线程发起一次**同步跨进程调用**（未带 `FLAG_ONEWAY` 异步标记）时，底层会固定走完以下调用链：

```mermaid
flowchart TD
    S1["BpXxx::某方法()"] --> S2["BpBinder::transact()<br/>客户端代理把参数打包进 Parcel"]
    S2 --> S3["IPCThreadState::transact()<br/>写入驱动发送缓冲 (BC_TRANSACTION)"]
    S3 --> S4["IPCThreadState::waitForResponse()<br/>★ 死循环等待对端回信 (BR_REPLY)"]
    S4 --> S5["IPCThreadState::talkWithDriver()"]
    S5 --> S6["ioctl()<br/>陷入内核睡眠 (state=S, wchan=binder_thread_read)"]
```

- **`waitForResponse()` 的含义**：它内部是一个循环，把请求送入内核后就阻塞在 `ioctl()` 上原地睡觉，**对端进程一天不返回 `BR_REPLY`，当前线程就一天醒不过来**。
- **注意与空闲服务端线程区分**：
  - `IPCThreadState::waitForResponse()` → **客户端发起同步请求后阻塞等待对端返回 `BR_REPLY`（调用方阻塞点）**。
  - `IPCThreadState::getAndExecuteCommand()` → **服务端 Binder 线程处于空闲待命状态，等待内核分发新事务（正常空闲态）**。

**（2）`BpXxx` 是什么？**

- Android Binder 框架采用经典的**代理-桩（Proxy-Stub）**跨进程通信模式，C++ 类名有严格的前缀规范：
  - **`BpXxx`**：**B**inder **P**roxy（客户端代理），运行在**调用方进程**里，负责把函数调用打包成 Binder 事务发出去。
  - **`BnXxx`**：**B**inder **N**ative（服务端实现），运行在**被调用方进程**里，负责解包并真正执行业务逻辑。
- 这里的 `Xxx` 就是**目标系统服务的接口名**。实战中，同步跨进程阻塞在堆栈里共有 3 种常见写法，本质完全一样：

| 通信层级 | 堆栈中看到的关键帧 | 对应动态库 / 通道 | 怎么提取对端服务名与方法 |
| :--- | :--- | :--- | :--- |
| **C++ 原生 Binder**（本案 Launcher → `mediaserver`） | `IPCThreadState::waitForResponse` 下方出现 **`Bp<服务名>::<方法名>`**（如 `BpMediaPlayerService::create`） | `libbinder.so`（`/dev/binder`） | 去掉 `Bp` 即得服务名 `MediaPlayerService`，卡在 `create` 方法 |
| **HIDL / HwBinder**（本案 `mediaserver` → `media.codec`） | `IPCThreadState::waitForResponse` 下方出现 **`BpHw<接口名>::_hidl_<方法名>`**（如 `BpHwOmxNode::_hidl_freeNode`） | `libhidlbase.so`（`/dev/hwbinder`） | 把 `Bp` 换成 `Bn`（搜 `BnHwOmxNode`）直达 HAL 服务端 |
| **Java 层 Android 接口定义语言 (AIDL, Android Interface Definition Language) Binder**（常见于 App → `system_server`） | `BinderProxy.transactNative` 下方出现 **`I<服务名>$Stub$Proxy.<方法名>`**（如 `IActivityManager$Stub$Proxy.getContentProvider`） | `libbinder.so`（`/dev/binder`） | 去掉 `$Stub$Proxy` 即得系统服务接口名，通常追进 `system_server` |

**（3）实战中拿到堆栈，怎么 4 步顺着它看？**

对照本案 Launcher 主线程 `#00` ~ `#06`（[L383-L389](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L383-L389)）：

1. **第 1 步（先定性）**：从栈顶 `#00` 往下扫 3 ~ 5 帧，只要看到 `IPCThreadState::waitForResponse`（或 Java 栈的 `BinderProxy.transactNative`），即可定性为**同步 Binder 阻塞**——当前线程正在等待对端进程返回 IPC 响应，排查重心应立即转向对端进程。
2. **第 2 步（看通道）**：瞄一眼 `waitForResponse` 左边的 `.so` 路径。如果是 `libbinder.so`，对端一般是 `system_server`、`mediaserver`、`surfaceflinger` 等框架服务；如果是 `libhidlbase.so`，对端则是底层 HAL 服务（如 `media.codec`、`audioserver`）。
3. **第 3 步（找目标）**：跳过 `talkWithDriver`、`waitForResponse`、`transact` 这些通信框架帧，**盯住 `BpBinder::transact` 紧下方第 1 帧**——本案 `#06` 正是 `BpMediaPlayerService::create`，明确告诉我们“卡在调 `MediaPlayerService` 的 `create` 方法”。
4. **第 4 步（跨进程跳）**：把 `BpXxx` 替换成 `BnXxx`（或去掉 `Bp` 直接搜索服务名/进程名），在 ANR 文件里 `Ctrl+F` 向下跳到对端进程，进入下一步排查。

#### **5. 顺便核对 `Waiting Channels: pid 4772` 与 Launcher 其他线程**

- [Waiting Channels: pid 4772](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L1645)：`sysTid=4772 binder_thread_read`，完美印证主线程正睡在内核 Binder 驱动的读等待函数里。
- 核对 Launcher 自身 Binder 线程（[L564-L639](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L564-L639)）：`binder:4772_1`（`sysTid=4842`）、`binder:4772_2`（`sysTid=4845`）、`binder:4772_3`（`sysTid=4874`）均停在 `talkWithDriver` ← `getAndExecuteCommand`，说明 Launcher 自身 Binder 线程池完全空闲，无内部回调堵塞。

---

### 4.4 第 4 步：跨进程第一跳 —— 追进 `/system/bin/mediaserver`（PID 731）

#### **1. 怎么找对端进程**

在 Notepad++ 里按 `Ctrl+F`，把 `BpMediaPlayerService` 去掉 `Bp`，搜索 **`MediaPlayerService`**（或直接搜 `mediaserver`），立刻跳到 [L28990](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L28990)：

```text
----- pid 731 at 2026-12-25 08:03:17.091403773+0800 -----
Cmd line: /system/bin/mediaserver
```

> Android 的 `MediaPlayerService` 即运行在 `/system/bin/mediaserver` 这个系统常驻 Native 进程中。

#### **2. 进了对端进程，第一件事看什么？为什么？**

**第一件事：核查 `mediaserver` 的常规 Binder 线程池是否已经耗尽。**

**原因与机制**：

- Android Binder 驱动将客户端发来的同步事务投递到目标进程的待处理队列，必须由目标进程中处于空闲状态（停在 `IPCThreadState::getAndExecuteCommand()`）的常规 Binder 线程取出并执行。
- 一个 Native 系统服务进程的常规 Binder 线程池默认上限为 **16 个线程**（1 个加入线程池的主线程 `"mediaserver"` + 15 个派生工作线程 `"binder:731_1"` ~ `"binder:731_F"`）。
- 如果 Trace 显示这 16 个常规 Binder 线程**全部处于阻塞或忙碌状态，空闲数为 0**，即构成 **Binder 线程池耗尽**——此时 Launcher 发来的 `BpMediaPlayerService::create()` 事务甚至尚未被调度执行，只能滞留在内核 Binder 事务队列中无限等待。

#### **3. 进程内部架构与逐层追踪：`mediaserver`（PID 731）为何全线阻塞？**

在阅读 `pid 731` 的线程堆栈前，先明确 Android 多媒体服务 `mediaserver` 的内部线程架构：

1. **对外接入层（常规 Binder 线程池）**：`"mediaserver"` 与 `"binder:731_1"` ~ `"binder:731_F"`，负责接收上层应用的 `MediaPlayer` Binder 请求（如 `create()`、`disconnect()`）。每个客户端播放器在服务端对应一个 `MediaPlayerService::Client` 实例，其底层播放引擎为 `NuPlayer`（封装为 `NuPlayerDriver`）。
2. **播放实例内部工作线程组（`ALooper` 线程模型）**：每创建一个 `NuPlayer` 播放实例，系统会连续派生一组归属该实例的消息循环 (`ALooper`) 线程，包括 `MediaClock`、`NuPlayerDriver`、`generic`（数据源）、`NuPlayerRendere`（渲染）、**`NPDecoder`**（`NuPlayer::Decoder`，负责驱动 `MediaCodec`）、`NPDecoder-CL`（回调）以及 **`CodecLooper`**（运行 `ACodec`，通过 HIDL 与底层 OMX 服务通信）。

基于上述架构，按以下 **4 步严谨推导**即可将 `pid 731` 的阻塞链完全还原：

**步骤 A：确认常规 Binder 线程池已全部耗尽（[L28995-L29199](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L28995-L29199)、[L30502](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30502)）**

检查 `"mediaserver" sysTid=731`、`"binder:731_C"`(657)、`"_1"`(862)、`"_2"`(1303)、`"_3"`(1304)、`"_D"`(2163)、`"_4"`(3710)、`"_5"`(3868)、`"_A"`(31168) 等全部常规 Binder 线程，发现它们无一例外阻塞在同一调用栈：

```text
#02 libc.so (pthread_cond_wait+72)
#03 libmediaplayerservice.so (android::NuPlayerDriver::reset()+612)
#04 libmediaplayerservice.so (android::MediaPlayerService::Client::disconnect()+476)
#05 libmedia.so (android::BnMediaPlayer::onTransact(...)+172)
```

- **AOSP 代码逻辑**：当应用调用 `MediaPlayer.release()` 或客户端进程退出触发 Binder 死亡通知时，服务端进入 `MediaPlayerService::Client::disconnect()` → `NuPlayerDriver::reset()`。在 `reset()` 实现中，当前 Binder 线程向内部 `NuPlayer` 投递异步重置消息 `kWhatReset`，随后调用 `mCondition.wait(mLock)`（即 `pthread_cond_wait`）**同步阻塞等待 `NuPlayer` 完成所有解码器的关闭与资源释放并回调 `notifyResetComplete()`**。
- **排障辨析（如何严格确认空闲常规 Binder 线程为 0）**：查看 [Waiting Channels: pid 731](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30843-L30990) 时，虽可见十余条线程的内核等待点为 `binder_thread_read`，但 `binder_thread_read` 仅代表线程阻塞在 Binder 驱动读操作上，必须回用户态堆栈按以下三类角色严格区分：

| 线程类别（本案示例） | 动态库与内核通道 | 用户态关键函数 | 实际状态与是否可接收 App 请求 |
| :--- | :--- | :--- | :--- |
| **常规 Binder 服务端线程**<br/>如 Launcher `"binder:4772_1"` [L564](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L564) | `libbinder.so`<br/>`/dev/binder` | `IPCThreadState::getAndExecuteCommand()` | **空闲待命**，可接收上层 App 的 Binder 请求（本案 `pid 731` 中数量为 **0**） |
| **HIDL 服务端线程**<br/>如 `"HwBinder:731_1"` [L29064](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L29064) | `libhidlbase.so`<br/>`/dev/hwbinder` | `hardware::IPCThreadState::getAndExecuteCommand()` | 属于硬件接口定义语言 (HIDL, HAL Interface Definition Language) 通道，仅处理 HAL 回调，**不接收**上层 App 的 `/dev/binder` 请求 |
| **对外发起 IPC 的客户端线程**<br/>如 `"CodecLooper"` [L30572](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30572) | `libhidlbase.so`<br/>`/dev/hwbinder` | `hardware::IPCThreadState::waitForResponse()` | **同步调用阻塞态**，正在等待下游 HAL 服务返回响应 |

**步骤 B：在 `pid 731` 区间搜索 `waitForResponse`，定位外部阻塞出口**

既然所有常规 Binder 线程均卡在等待 `NuPlayer` 完成关闭，下一步需在 `pid 731` 的百余条线程中定位真正阻塞于最末端的执行线程。

在 [L28990-L30990](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L28990-L30990) 区间内执行 `Ctrl+F` 搜索 **`waitForResponse`**（因为绝大多数空闲 `ALooper` 线程均处于 `ALooper::loop()` 的 `pthread_cond_wait`，搜索 `waitForResponse` 可直接滤出所有阻塞在跨进程调用上的线程）。搜索结果全部命中 **`"CodecLooper"`** 线程，且按其调用的开放多媒体加速 (OMX, OpenMAX) HIDL 接口可分为截然不同的两类：

1. **批量阻塞在“新建解码器”的线程（十几路）**：如 `sysTid=31059`、`31655`、`31772`、`32710` 等（[L30460-L30840](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30460-L30840)），全部阻塞在 **`BpHwOmx::_hidl_allocateNode`**。
2. **唯一阻塞在“销毁解码器”的线程（仅 1 路）**：**`sysTid=31406`**（[L30572-L30588](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30572-L30588)），其调用栈如下：

```text
#02 libhidlbase.so (android::hardware::IPCThreadState::talkWithDriver(bool)+204)
#03 libhidlbase.so (android::hardware::IPCThreadState::waitForResponse(...)+124)
#05 libhidlbase.so (android::hardware::BpHwBinder::transact(...)+76)
#06 android.hardware.media.omx@1.0.so (BpHwOmxNode::_hidl_freeNode(...)+232)
#07 libmedia_omx.so (LWOmxNode::freeNode()+104)
#08 libstagefright.so (ACodec::BaseState::onMessageReceived(...)+920)
```

**步骤 C：依据连续 `sysTid` 归属关系，还原 `31404` 与 `31406` 的内部调用链**

因为每个 `NuPlayer` 实例初始化时会顺序派生其所属线程组，且 Linux 内核分配 `sysTid` 呈单调递增，核查 `31406` 上方连续编号的线程（[L30510-L30588](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30510-L30588)），可完整还原该播放实例的内部状态：

| 线程名与 `sysTid` | Trace 行号 | 当前调用栈位置 | 所属角色与阻塞因果 |
| :--- | :--- | :--- | :--- |
| `"MediaClock"` (`31399`) | [L30510](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30510) | `ALooper::loop()` | 播放时钟循环，空闲 |
| `"NuPlayerDriver"` (`31400`) | [L30519](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30519) | `ALooper::loop()` | 播放状态机循环，等待 `NPDecoder` 异步通知关闭完成 |
| `"generic"` (`31401`) | [L30528](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30528) | `ALooper::loop()` | 媒体数据源解析循环，空闲 |
| `"NuPlayerRendere"` (`31403`) | [L30537](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30537) | `ALooper::loop()` | 音视频渲染循环，空闲 |
| **`"NPDecoder"` (`31404`)** | [L30546](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30546) | `NuPlayer::Decoder::onShutdown()` → `MediaCodec::release()` → `AMessage::postAndAwaitResponse()` | **同步阻塞**：向 `CodecLooper`（`31406`）投递释放底层编解码器消息并等待应答 |
| `"NPDecoder-CL"` (`31405`) | [L30563](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30563) | `ALooper::loop()` | 解码器异步回调循环，空闲 |
| **`"CodecLooper"` (`31406`)** | [L30572](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30572) | `LWOmxNode::freeNode()` → `BpHwOmxNode::_hidl_freeNode()` → `waitForResponse()` | **跨进程同步阻塞**：向 `media.codec` 发起 `freeNode` 释放请求并等待 HIDL 响应 |

> **对照验证**：紧邻其后的 `31616` ~ `31655` 线程组（[L30601-L30660](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L30601-L30660)）属于另一个后续启动的 `NuPlayer` 实例：`NPDecoder` (`31652`) 卡在 `MediaCodec::CreateByType()`，`CodecLooper` (`31655`) 卡在 `BpHwOmx::_hidl_allocateNode()`。

**步骤 D：明确为何聚焦 `31404` + `31406` 并进入下一进程**

1. **逻辑一致性**：上游 Binder 线程阻塞在 `NuPlayerDriver::reset()`（销毁流程），而 `31404`（`onShutdown` → `MediaCodec::release()`）与 `31406`（`BpHwOmxNode::_hidl_freeNode`）是全进程唯一处于销毁流程的解码链路。
2. **因果定位**：在多线程并发阻塞场景下，批量阻塞于同类操作（十余路 `allocateNode`）的线程通常为锁竞争的下游等待者，而操作类型唯一、处于资源释放临界区的 `freeNode` 链路（`31406`）极可能是持有对端共享锁的源头。

```mermaid
flowchart LR
    B1["mediaserver 常规 Binder 线程 (×16)<br/>Client::disconnect -> NuPlayerDriver::reset()<br/>pthread_cond_wait"] -->|"等待播放引擎完成关闭"| B2["NPDecoder (sysTid=31404)<br/>Decoder::onShutdown -> MediaCodec::release()<br/>AMessage::postAndAwaitResponse"]
    B2 -->|"等待 ACodec 释放 OMX 节点"| B3["CodecLooper (sysTid=31406)<br/>LWOmxNode::freeNode -> BpHwOmxNode::_hidl_freeNode<br/>IPCThreadState::waitForResponse"]
    B3 -->|"同步 HwBinder IPC (/dev/hwbinder)"| B4["media.codec (PID 777)<br/>BnHwOmxNode::_hidl_freeNode"]
```

---

### 4.5 第 5 步：跨进程第二跳 —— 追进 `media.codec`（PID 777），直接看清 3 层锁链

#### **1. 怎么跳进这个进程**

上一步在 `mediaserver` 看到 `31406` 卡在 `BpHwOmxNode::_hidl_freeNode`，其余十几路卡在 `BpHwOmx::_hidl_allocateNode`。直接把 **`Bp` 换成 `Bn`**，在 Trace 文件里搜 **`BnHwOmx`**，跳到 [L31577](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31577)：

```text
----- pid 777 at 2026-12-25 08-03-17.407666618+0800 -----
Cmd line: media.codec hw/android.hardware.media.omx@1.0-service
```

#### **2. 进到 `pid 777` 后看什么：所有卡住的线程按堆栈只分 3 组**

从 [L31577](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31577) 往下扫，发现干活的线程几乎全停在 **`pthread_mutex_lock`（在等互斥锁）**。把它们的调用栈归类，一共只有 **3 组**：

| 分组 | 线程与 Trace 行号 | 堆栈停驻点（从下往上读执行路径） | 推出的持锁与等锁结论 |
| :--- | :--- | :--- | :--- |
| **第 1 组**<br/>（17 条） | `HwBinder:777_1` ~ `_13`<br/>[L31605-L32050](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31605-L32050) | `BnHwOmx::_hidl_allocateNode`<br/>→ `Omx::allocateNode` **`+38`**<br/>→ `pthread_mutex_lock` | 刚进 `allocateNode` 就被**锁 1（`Omx::mLock`）**挡住 |
| **第 2 组**<br/>（1 条） | 主线程 `sysTid=777`<br/>[L31582-L31597](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31582-L31597) | `BnHwOmx::_hidl_allocateNode`<br/>→ `Omx::allocateNode` **`+324`**<br/>→ `OMXStore::makeComponentInstance` **`+50`**<br/>→ `pthread_mutex_lock` | **持有锁 1**（已越过 `+38` 走到 `+324`），进 `makeComponentInstance` 后被**锁 2（`OMXStore::mLock`）**挡住 |
| **第 3 组**<br/>（1 条） | `HwBinder:777_4` (`sysTid=21480`)<br/>[L31691-L31715](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31691-L31715) | `BnHwOmxNode::_hidl_freeNode`<br/>→ `Omx::freeNode` **`+420`**<br/>→ `OMXStore::destroyComponentInstance` **`+78`**<br/>→ `libomxvcodec.so (vda_component_Destructor` **`+118`**`)`<br/>→ `pthread_mutex_lock` | **持有锁 2**（正在处理上一步 `31406` 的 `freeNode` 销毁请求），进厂商库析构时被**锁 3（解码器组件锁）**挡住 |

#### **3. 三句话看懂推导逻辑**

1. **为什么锁 1 在 `777` 手里？** 第 1 组 17 个线程卡在 `Omx::allocateNode +38` 等锁；主线程 `777` 也在 `Omx::allocateNode`，但已经走到 `+324`（说明它早就拿到了 `+38` 的锁）。
2. **为什么锁 2 在 `21480` 手里？** 主线程 `777` 卡在 `OMXStore::makeComponentInstance +50` 等锁；`21480` 已经进了 `OMXStore::destroyComponentInstance +78`（新建和销毁共用同一把 `OMXStore::mLock`），所以锁 2 在 `21480` 手里。
3. **下一步找谁？** `21480` 卡在厂商解码库 `vda_component_Destructor +118` 等**锁 3**，所以下一步直接找：**谁拿着锁 3？**

```mermaid
flowchart LR
    G1["17 个 HwBinder 线程<br/>卡在 allocateNode +38"] -->|"等锁 1 (Omx::mLock)"| G2["主线程 777<br/>持锁 1 (+324)<br/>卡在 makeComponentInstance +50"]
    G2 -->|"等锁 2 (OMXStore::mLock)"| G3["HwBinder:777_4 (21480)<br/>持锁 2 (destroy +78)<br/>卡在 vda_component_Destructor +118"]
    G3 -->|"等锁 3 (组件锁)"| G4["堆栈里找不到持锁者<br/>-> 转查 Waiting Channels"]
```

---

### 4.6 第 6 步：终极破案 —— 用 `Waiting Channels` 揪出元凶 `sysTid=31421`

#### **1. 怎么找到 `sysTid=31421`（两张清单直接对照）**

翻完 `pid 777` 整个堆栈区（[L31577-L32050](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31577-L32050)），**没有任何线程在跑 `libomxvcodec.so`**。此时立刻往下拉，看紧挨在后面的 [Waiting Channels: pid 777](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L32054-L32089)，按 `sysTid` 顺序和上面的堆栈区一对，立刻发现少了一个线程：

- **堆栈区**（[L31691](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31691) → [L31716](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L31716)）：`sysTid=21480` 后面直接跳到 `sysTid=31422`。
- **`Waiting Channels`**（[L32068-L32070](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L32068-L32070)）：中间多出一条 **`sysTid=31421`**：

```text
sysTid=21480     futex_wait_queue_me          // 正在等锁 3 的析构线程
sysTid=31421     vb2_wait_for_all_buffers     // ★ 堆栈区“隐身”的内核卡死线程
sysTid=31422     futex_wait_queue_me          // 该组件对应的 OMXCallbackDisp 线程
```

#### **2. 三个事实直接定案**

1. **为什么堆栈区没有 `31421`？** 它卡死在 Linux 内核驱动里（`D` 状态，不可中断），抓栈工具发信号叫不醒它只能跳过；只有 `Waiting Channels` 直接从内核读出它卡在 `vb2_wait_for_all_buffers`。
2. **`vb2_wait_for_all_buffers` 是什么？** Linux 硬件视频解码驱动（V4L2/vb2）在停流/清理队列时死等硬件归还全部视频缓冲区的函数。UNISOC 解码驱动漏还了缓冲区，该函数就永远卡死不返回。
3. **怎么确认 `31421` 就是 `21480` 要销毁的那个解码器？** 看 `sysTid` 创建编号（全局递增）：
   - `mediaserver` 创建该播放器时连续生成：`31399` ~ **`31404`（NPDecoder）**、**`31406`（CodecLooper）**；
   - 紧接着 `media.codec` 为这同一路解码器生成：**`31421`（V4L2 驱动工作线程）**、`31422`（OMXCallbackDisp）。
   - 线程号紧挨在一起，确认属于同一路解码实例。

#### **3. 整起 ANR 完整 6 步因果链（从根因倒推回 Launcher）**

1. **`media.codec`（`31421`）**：持组件锁（锁 3）进内核驱动停流，永久卡死在 `vb2_wait_for_all_buffers`。
2. **`media.codec`（`21480`）**：执行 `vda_component_Destructor` 拿不到锁 3，导致自己手里的 `OMXStore::mLock`（锁 2）不释放。
3. **`media.codec`（`777` + 17 个 `HwBinder`）**：主线程 `777` 等不到锁 2，不释放 `Omx::mLock`（锁 1），把 17 个新建解码器请求全堵死 → **`media.codec` 瘫痪**。
4. **`mediaserver`（`31404`/`31406` + 十余路 `CodecLooper`）**：等不到 `media.codec` 回复，卡死在 `freeNode` / `allocateNode`。
5. **`mediaserver`（全部 16 个常规 Binder 线程）**：全卡在 `NuPlayerDriver::reset()` 等解码器关闭 → **`mediaserver` 线程池彻底耗尽（0 空闲）**。
6. **`com.yadea.launcher`（主线程 `4772`）**：在 UI 主线程同步调用 `MediaPlayer.create()`，向已瘫痪的 `mediaserver` 发请求后永久死等，13 秒无响应触摸事件 → **触发 `Input dispatching timed out` ANR**。

---

## 五、配合 `vstgloballogcontrol.zip`（`logcat` / `dmesg`）的 3 步溯源

根因在 ANR Trace 中已完全闭环；若需进一步追查案发前是哪个视频触发了驱动卡死，按以下 3 步定向检索压缩包日志：

1. **锁定时间窗口**：Trace 抓拍时间 `08:03:10.315`（[L208](file:///home/liang/Downloads/anr_2026-12-25-08-03-10-297#L208)）减去 `Subject` 等待 `13000ms`，倒推 Launcher 主线程在 **`08:02:57`** 卡住。
2. **核对 Launcher 日志**：在 `08:02:50 ~ 08:03:15` 的 `logcat` 搜 `Pet_SoundPlayer`（[PetSoundPlayer.kt](file:///home/liang/Project/Reachauto/YaDi/yadea_master/application/Launcher/src/main/java/com/yadea/launcher/pet/platform/PetSoundPlayer.kt#L82)），确认进入 `MediaPlayer.create()` 后无后续日志。
3. **查视频触发源**：在更早时间的 `logcat` 和 `dmesg` 搜 `31404`、`31421`、`omxvcodec`、`vb2`，确认创建 `31421` 时由哪个应用、播放什么视频触发了驱动异常。

---

## 六、通用 Android ANR 排查 5 步速查表

| 步骤 | 看哪里 | 做什么 | 下一步 |
| :---: | :--- | :--- | :--- |
| **1** | 首行 `Subject` | 看 ANR 类型、目标页面、超时毫秒数；算出开始卡顿的时间点 | 锁定受害进程与时间窗 |
| **2** | 受害进程头部 | 看 `Heap` 和 `Total blocking GC count`；跳过 `Libraries:` 清单 | 排除内存 / GC 问题 |
| **3** | 受害进程 `"main"` 线程 | 看 `state`、`utm/stm` 和堆栈顶部：死循环（`R`+高 `utm`）/ 等 Java 锁（`Blocked`）/ 等跨进程（`S`+`waitForResponse`+`BpXxx`） | 跨进程阻塞则把 `Bp` 换 `Bn` 搜对端进程 |
| **4** | 对端进程 | ① 查常规 `binder:PID_*` 是否还有空闲线程；② 搜 `waitForResponse` 找下游出口；③ 大面积 `pthread_mutex_lock` 时，按同类函数 `+偏移` 判断谁持锁 | 顺着锁链或下一跳继续追 |
| **5** | 进程末尾 `Waiting Channels` | 堆栈里找不到持锁者时，对照堆栈和 `Waiting Channels` 的 `sysTid` 差集 | 揪出内核 `D` 状态卡死线程与驱动函数 |
