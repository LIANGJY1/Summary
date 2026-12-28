# 第 19 章　lmkd

[上一章](01-内存与进程.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-回收与压缩.md)

> 机制按 AAOS13（Android 13）本地源码核对并逐题标注，不在本地树的组件按源材料（Android 17 锚点）转写并标注版本差异。主线：进程内存口径与内核页管理、lmkd（Low Memory Killer Daemon，低内存杀进程守护进程）/缓存进程冻结器/MemoryLimiter 的压力治理分层。ART 的角色与演进总览见 [架构与演进](../../01-系统架构/05-ART/01-ART架构.md)；输入延迟与内存压力的关联见 [应用事件分发](../../05-窗口与输入/03-Input/07-应用事件分发.md)。

## 第1节　回收策略与进程选择

**Q1: [learning] lmkd 与内核 OOM Killer 的分工是什么？**

内核 OOM Killer 在内存分配已难以继续时才由内核选择目标。lmkd（low memory killer daemon）是用户空间守护进程，监控 PSI 等压力信号，可以在内核 OOM 之前、结合应用重要性更早地终止对用户影响较小的进程。两者工作在同一压力环境中但没有严格先后顺序。

进程优先级的数据流是：OomAdjuster 根据组件状态与依赖关系计算每个进程的 `oom_score_adj` → `ProcessList` 经本地 `SOCK_SEQPACKET` 控制套接字把 PID、UID、adj 发给 lmkd（`LMK_PROCPRIO` 单发、`LMK_PROCS_PRIO` 每包最多 3 条批量、`LMK_TARGET` 下发最多 6 组 minfree/adj）→ lmkd 把 adj 写入 `/proc/<pid>/oom_score_adj` 并维护自己的候选链表。按 AAOS13 源码核对，6 档 `mOomAdj` 为 `FOREGROUND(0)/VISIBLE(100)/PERCEPTIBLE(200)/PERCEPTIBLE_LOW(250)/CACHED_MIN(900)/LMK_FIRST(950)`，配合低/高档 minfree 基线（12288–49152 KB 与 73728–184320 KB）。

手工写 `/proc/<pid>/oom_score_adj` 只改内核值，未必同步 lmkd 候选链表，AMS 下一轮调整还会覆盖。

**Q2: [learning] MGLRU 开启后 lmkd 杀进程次数可能下降，这条因果链完整吗？**

不完整——lmkd 不读取 MGLRU 的 generation 来挑选进程，MGLRU 只能通过改变内核页面回收的成本与效果，间接影响 lmkd 所见的压力信号。lmkd 按 PSI 停顿、内存水位、thrashing 与进程 oom_score_adj 决策。MGLRU 改变回收的页面选择与开销，可能改变 PSI stall、refault、swap 与可用内存，这些变化才传导到 kill 条件。

MGLRU（Multi-Gen LRU）按访问时间窗口为 memcg 与 NUMA 节点维护多代页面：aging 扫描页表访问位，把近期访问的页放入较新 generation，reclaim 从较老 generation 选候选。generation 表达的是 recency（最近是否访问），不能简化为每秒访问次数。

材料口径的 GKI r6 gki_defconfig 已设 CONFIG_LRU_GEN=y 与 CONFIG_LRU_GEN_ENABLED=y，设备仍可通过产品配置或运行时开关形成差异，运行时可用 /sys/kernel/mm/lru_gen/enabled 位掩码读主开关。

因此“MGLRU 开启后 kill 必然下降”没有源码保证：某些负载减少 refault 与 kswapd CPU，另一些可能因 swap 或 reclaim 参数呈现不同结果。对照实验应同时记录 /proc/pressure/memory 的 some/full stall、mm_vmscan_* 事件与 kswapd/direct reclaim、major/minor fault、refault、swap in/out 与 lmkd kill reason 及被杀进程的 oom_score_adj，而不是只数 kill 次数。

**Q3: [learning] lmkd 的 PSI 新策略默认阈值是什么？**

PSI 触发器形式是“某时间窗口内累计停顿多久”。按 AAOS13 源码核对（`system/memory/lmkd/lmkd.cpp`），静态初始化三档为 `some 70 ms / some 100 ms / full 70 ms`。运行时新策略会覆盖：LOW 档设 0 不注册，MEDIUM 取 `ro.lmk.psi_partial_stall_ms`（默认定义 `DEF_PARTIAL_STALL = 70`，低内存设备 200 ms），CRITICAL 取 `ro.lmk.psi_complete_stall_ms`（`DEF_COMPLETE_STALL = 700`），默认窗口 1000 ms。`use_new_strategy` 的默认条件是 `low_ram_device || !use_minfree_levels`（本地源码与材料一致）。因此只摘录静态数组会得到错误的运行时阈值，要追到 `init_psi_monitors()`。

PSI 触发只负责唤醒 lmkd，之后还要读取并比较：`/proc/vmstat` 的工作集 refault、直接回收与 `kswapd` 统计（启动完成后还会尝试注册 BPF 内存事件获得更及时的状态）。`/proc/meminfo` 的空闲页、文件页、swap。按 zoneinfo 计算的水位。文件页 refault 相对页缓存的增长率（缓存抖动 thrashing）。上一个终止动作是否结束、水位是否恢复。终止原因按固定顺序检查（厂商事件、终止后仍低水位、严重 PSI、swap 不足、缓存抖动、直接回收、普通低水位），前序命中后后续条件不会覆盖。

lmkd 通过 `libpsi` 打开全局 `/proc/pressure/memory`，不遍历每个应用的 `memory.pressure`，不能推断“按哪个应用控制组 PSI 最高选目标”。

**Q4: [learning] lmkd 选定候选后如何终止进程？**

`find_and_kill_process()` 从 `oom_score_adj = 1000` 逐档向门槛递减：默认取该档链表尾部（保护程度最低的方向）。`ro.lmk.kill_heaviest_task=true` 时选该档内存占用最多者。门槛降到 `PERCEPTIBLE_APP_ADJ` 或更低时强制选最重目标，尽量减少被终止的高价值进程数量。一次调用只处理一个目标，但一个压力周期可继续多轮。

终止前的保护：再读 `/proc/<pid>/status` 确认进程仍存在、校验 TGID 降低 PID 复用误杀风险、读取 RSS/匿名页/swap 与可用 DMA-BUF 占用、调用厂商释放内存钩子（足够则跳过终止）。lmkd 通过可用的进程终止路径发出终止请求。支持相应内核接口的设备还可使用异步回收机制加快内存释放，具体路径取决于设备内核与 lmkd 配置。

按 AAOS13 源码核对，lmkd 为事件处理设 2 秒看门狗（`WATCHDOG_TIMEOUT_SEC = 2`）：超时后由独立线程从 adj 1000 向 0 搜索候选同步终止一个进程，这条紧急路径不重走完整 PSI/水位判断，日志 `lmkd watchdog timed out!` 应与常规压力终止分开统计。终止后 `ProcessList` 收到通知，把退出记录标为 `ApplicationExitInfo.REASON_LOW_MEMORY`。

## 第2节　进程冻结与恢复

**Q5: [learning] Cached Apps Freezer 如何判断资格并冻结进程？**

AOSP freezer 是 Framework 协调的 cgroup 冻结。缓存进程的 adj 达到阈值只表示可能具备资格，是否冻结还受组件工作状态等条件约束。按 AAOS13 的 CachedAppOptimizer.java，冻结时先调用 `freezeBinder(pid, true)` 处理 Binder 状态，再调用 `setProcessFrozen()` 冻结进程；解冻时也是先解除 Binder 冻结，再解除进程冻结。冻结期间收到同步事务可能导致接收进程被终止，具体以平台版本与实现为准。

冻结会暂停进程线程，包括 ART GC 守护线程。冻结区间看到的 GC 时间段可能跨越冻结和解冻，进程外的页面回收则是另一回事。SIGSTOP 同样暂停线程组，但没有 Android 的 Binder 协调，不适合应用自行实现后台治理。

配置上按 AAOS13 核对：DEFAULT_USE_FREEZER 为 true，debounce 走 DeviceConfig 的 activity_manager_native_boot.freezer_debounce_timeout，源码默认 DEFAULT_FREEZER_DEBOUNCE_TIMEOUT 为 600000 ms（10 分钟）。

Android 17 材料口径是 config_defaultFreezerDebounceTimeout 为 10000 ms（10 秒）——debounce 默认值是版本敏感项，排查当前设备以 dumpsys 输出为准。确认手段：device_config get activity_manager_native_boot use_freezer（返回 null 不代表关闭，会回退源码默认）、settings get global cached_apps_freezer、dumpsys activity 的 Freezer settings 段（含 Apps frozen 计数）、logcat -b events -s am_freeze am_unfreeze。user build 读不到 PID 级 cgroup 文件只说明权限或路径不匹配，不能判定 freezer 关闭。

边界：冻结只停止执行、不省内存，匿名页是否被压缩换出取决于后续 compaction 与 ZRAM，冻结的进程仍占用页表与内核对象。Android 14 起应用全部进程 frozen 时系统还会终止其活动 TCP socket（材料口径），冻结不能当网络保活手段。

**Q6: [learning] 冻结后 RSS 下降了，是谁做的？**

冻结后 `dumpsys meminfo` 中 RSS 下降可能来自进程外部的动作，而不是 ART 在冻结区间执行了 GC。三个同名概念分属三层：

1. **ART 压缩式 GC**：应用进程内的 ART 移动受管理堆中的 Java 对象。
2. **应用页面回收（app compaction）**：`CachedAppOptimizer` 在冻结成功后按 `CompactProfile`（`SOME` 偏文件页、`ANON` 偏匿名页、`FULL` 两者）对目标进程执行。按 AAOS13 源码核对，JNI 层用 `process_madvise()` 分批提交（文件页常用 `MADV_COLD`、匿名页常用 `MADV_PAGEOUT`）。
3. **Linux 物理页规整**：内核迁移物理页形成连续空闲块，目标是伙伴系统的高阶分配。

Android 17 还引入 MMD 协作：冻结后可安排按进程 ZRAM 写回，Activity 激活解冻时可预取先前写回的页面。这些操作可能改变 RSS 或匿名页位置，页面回收与写回由进程外组件发起，且受开关与设备配置约束。

诊断口径上：冻结器的 ATrace 事件是瞬时事件，`dur` 不能当冻结时长，应按 PID 配对 `Freeze`/`Unfreeze` 并用 `cgroup.events:frozen` 确认。一次 `FULL` 请求不能证明原生层最终执行了 `MADV_PAGEOUT`。`lmkd → CachedAppOptimizer → freeze` 这类串联画法是错的，冻结器与 lmkd 是两条独立路径。

**Q7: [learning] 向冻结进程发起同步与 oneway Binder 调用分别会发生什么？**

同步事务会被驱动拒绝（`BR_FROZEN_REPLY`），平台的冻结策略还会终止被冻结的接收进程（退出原因 `REASON_FREEZER`），调用方收到 `RemoteException`。oneway 事务允许排入待处理队列，发送方收到 `BR_TRANSACTION_PENDING_FROZEN`，目标解冻后才消费，期间持续占用目标 buffer，缓冲区压力过高时目标同样可能被终止。

- 最常见的应用错误是解绑后继续使用旧代理：`unbindService()` 后服务端退到缓存态被冻结，客户端仍持旧 `IBinder` 发同步调用。修复是让 Binder 引用生命周期与绑定关系一致，解绑后立即丢弃代理。
- oneway 不是万能解法：解冻后一次性处理大量过期回调会造成 CPU 突增与业务状态倒退。事件语义应分层——瞬时采样可丢弃、当前状态只保留最新、不可丢业务记录要有上限地排队并设计补偿。API 36 起可用 `IBinder.addFrozenStateChangeCallback()` 观察远端冻结状态（状态可能合并，不能用回调次数统计冻结次数）。`RemoteCallbackList` 提供 `FROZEN_CALLEE_POLICY_DROP`/`ENQUEUE_MOST_RECENT`/`ENQUEUE_ALL`（默认上限 1000 条）三种策略。
- `BINDER_GET_FROZEN_INFO` 返回的 `sync_recv`/`async_recv` 是位标志（“冻结期间是否收到过”），不是事务计数。

## 第3节　退出原因与版本差异

**Q8: [learning] 进程“消失”有哪几类原因？**

四类故障都可能表现为“进程没了”，证据来源不同：

1. **用户空间 lmkd（LMK）**：系统整体压力下按 adj 终止，证据是 `lowmemorykiller` 日志、Perfetto `android.memory.lmk` 事件、`REASON_LOW_MEMORY`。
2. **内核 OOM Killer**：内核无法满足分配时选择目标，证据是内核日志，Framework 侧记录 `REASON_LOW_MEMORY` 加子原因 `OOM_KILL`。
3. **进程内 OOM**：Java `OutOfMemoryError`、原生崩溃 tombstone 或 abort 记录。
4. **MemoryLimiter（仅 Android 17、部分设备）**：单进程超配额，`REASON_OTHER` 加 description 含 `MemoryLimiter:AnonSwap`。

排查顺序：先用 `ApplicationExitInfo`（`getHistoricalProcessExitReasons()`）与日志确定退出时间与类型，再看终止前是否存在 PSI、低水位、swap 不足或缓存抖动，然后核对目标进程当时的 adj 与内存构成，最后确认用户返回后是否产生新进程与启动代价。`REASON_LOW_MEMORY` 需结合子原因区分系统 LMK 与内核 OOM。Java `OutOfMemoryError` 不能归因于 lmkd。注意部分设备不支持精确报告低内存终止，可能显示为 `REASON_SIGNALED` + SIGKILL，可先查 `ActivityManager.isLowMemoryKillReportSupported()`。

**Q9: [learning] Android 17 依据什么决定一个缓存进程能否被冻结？**

Android 17 用 CPU 执行资格（capability）模型决策：OomAdjuster 计算进程是否持有 `PROCESS_CAPABILITY_CPU_TIME`（顶部、可见工作、FGS、正在执行服务回调或接收广播等明确工作）或 `PROCESS_CAPABILITY_IMPLICIT_CPU_TIME`（adj 低于阈值时的兼容行为）。`getFreezePolicy()` 对两者都缺失的进程允许冻结。执行顺序是 Binder freeze 先于 cgroup freeze——先阻止新同步事务并等待在途事务排空，再暂停线程。顺序颠倒会让调用端等待一个永远不会执行的服务端。

- 隐式资格阈值 `DEFAULT_FREEZER_CUTOFF_ADJ` 在激进冻结实验开启时取 `HOME_APP_ADJ`（600），常规配置取 `CACHED_APP_MIN_ADJ`（900）。`maxAdj` 更低的约束也可能让进程保留隐式资格，所以"`curAdj >= 900` 就冻结"不成立。
- 进入缓存态后默认还有 10 秒防抖（`config_defaultFreezerDebounceTimeout = 10000`），避免打断状态收尾与反复冻结解冻。
- cgroup v2 中写 `cgroup.freeze=1` 只是请求冻结：`CGRP_FREEZE` 表示已请求，`CGRP_FROZEN`（`cgroup.events` 的 `frozen=1`）才表示任务真正停住。早期实现中的 `shouldNotFreeze()`/`isFreezeExempt()` 已不是 Android 17 主路径。
- 冻结不是内存回收：地址空间、Java 堆、fd 与 Binder 引用仍在，RSS/PSS 不会因冻结归零。GC、内存压缩、ZRAM 回写是冻结前后另外的动作。

**Q10: [learning] 应用开发者应如何理解进程重要性等级？**

系统按进程中最重要的活动组件评估重要性，内存压力下从低重要性端开始回收。应用可观察的大致次序从高到低为：

1. **前台进程**：承载用户当前交互的 Activity 或重要前台工作，系统尽量保留。
2. **可见进程**：Activity 可见但未获得焦点（如被对话框或部分遮挡），重要性低于交互进程。
3. **服务进程**：承载用户仍依赖的服务，通常高于纯后台进程。具体等级取决于组件组合。
4. **缓存进程**：没有可见或活动组件，内存压力下最先被回收。

精确的回收次序由系统进程优先级机制决定（OomAdjuster 计算 adj、lmkd 执行回收），且 LMK 与缓存回收顺序随 OEM 实现变化，不能据此承诺保活时长。

对开发有两条纪律：

1. 缓存进程可能被直接结束而不回调 onDestroy，轻量界面状态必须依赖 onSaveInstanceState 等实例状态机制保存，业务数据走持久化存储。
2. 持续后台工作交给系统认可的调度机制（前台服务、WorkManager），不要依赖进程长期存活。
