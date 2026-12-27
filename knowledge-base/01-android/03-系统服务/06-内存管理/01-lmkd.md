# Android 内存管理与压力治理

> 机制按 AAOS13（Android 13）本地源码核对并逐题标注，不在本地树的组件按源材料（Android 17 锚点）转写并标注版本差异。主线：进程内存口径与内核页管理、lmkd（Low Memory Killer Daemon，低内存杀进程守护进程）/缓存进程冻结器/MemoryLimiter 的压力治理分层。ART 的角色与演进总览见 [架构与演进](../../01-系统架构/05-ART/01-ART架构.md)；输入延迟与内存压力的关联见 [应用事件分发](../../05-窗口与输入/03-Input/07-应用事件分发.md)。

**Q1: [learning] Android 进程的“内存”由哪些域组成？**

同一进程的内存至少包括：ART 托管堆（Java/Kotlin 对象）、原生堆（`malloc/new`、JNI）、匿名映射（`mmap`、线程栈、JIT 区域）、文件映射与页缓存（dex/oat/so、资源）、图形与共享缓冲区（Gralloc、DMA-BUF、`AHardwareBuffer`）、内核内存（slab、页表、驱动）以及 zram 压缩交换空间。这些类别部分重叠，图形缓冲和内核对象的归属方式还取决于驱动与统计工具，不能把各项直接相加。

“Java 堆没满”不成立的原因：进程还包括原生内存、线程栈、代码映射、图形内存与共享内存，任何一处失败都会表现为分配失败或被系统回收。ART 自身也可能因连续空间不足、堆增长策略或分配请求无法满足抛出 `OutOfMemoryError`。Java 堆转储（HPROF）看不到原生内存、图形内存、页缓存和内核分配，只抓 HPROF 会漏掉大半现场。

`ActivityManager.getMemoryClass()` 返回的是按 `dalvik.vm.heapgrowthlimit` 给出的托管堆近似容量（MiB），`largeHeap` 对应的也是设备配置的堆等级——它们都不是进程总内存上限，不覆盖原生、图形与共享内存。

**Q2: [learning] VSS/RSS/PSS/USS 各回答什么问题？**

四个口径回答不同问题：

1. **VSS**：进程虚拟地址空间中所有映射的总大小，看地址空间是否异常、是否存在超大预留。大量页面可能从未驻留，不能当作物理占用。
2. **RSS**：当前驻留 RAM 的页面总量，看进程此刻的驻留规模。共享页在每个映射进程中重复计数，多进程相加会重复。
3. **PSS**：驻留共享页按映射者数量分摊后求和，用于多进程间较公平的内存归因。
4. **USS/Private**：只归入该进程的私有页面（约等于 `Private_Clean + Private_Dirty`）。

同一时刻同一进程通常满足 `VSS ≥ RSS ≥ PSS ≥ USS`，但工具是否计入 `SwapPss`、设备与 memtrack 实现会改变展示口径，不能替代字段定义。

PSS 上升不等于泄漏：共享映射者退出会让剩余进程的 PSS 上升而对象没变。预热、JIT、图片缓存、页面回收与交换活动也会改变 PSS。判断泄漏应在可重复的业务阶段采样，同时观察 RSS、PSS、私有脏页、`SwapPss` 的趋势与具体组成（Java 对象、原生分配、DMA-BUF），并结合共享进程的启动退出时间点。“PSS 连续上升”只是继续调查的信号。USS 也不能精确预测进程退出后 `MemAvailable` 的增量——共享页会重新分摊，私有脏页需要回收，fd 关联的内核对象各有生命周期。

**Q3: [learning] MemFree 很小说明系统异常吗？**

`MemFree` 小通常正常：Linux 会利用空闲页做文件页缓存，干净页随时可回收。判断系统余量应看 `MemAvailable`（估算在不发生交换的前提下可供新应用使用的内存）。判断压力是否已经影响任务运行，还要看内存 PSI（pressure stall information）——`/proc/pressure/memory` 中 `some` 表示至少有一个任务因等待内存停顿，`full` 表示所有非空闲任务同时停顿。短时尖峰与持续高压含义不同，应把 PSI 与 `vmstat`、页面回收、业务卡顿和进程退出记录放在同一时间线。

zram 相关指标要分开读：`SwapTotal` 是配置容量、`SwapFree` 是未使用容量、`SwapCached` 是已换回但仍在交换空间保留副本的页面，三者不能相加当 zram 占用。评估 zram 应看 `/sys/block/zram0/mm_stat` 的 `orig_data_size`（未压缩数据）、`compr_data_size`（压缩数据）与 `mem_used_total`（含碎片和元数据的实际 RAM 成本）。zram 使用高只说明匿名页进入了压缩交换，是否陷入抖动要看 PSI、换入换出与压缩 CPU 开销，`SwapTotal - SwapFree` 给不出这些结论。

**Q4: [learning] 内存分配为什么会进入内核慢路径？**

大多数 `malloc`、文件映射访问走快速路径。空闲页不足、目标内存区域（zone）不满足水位、需要高阶连续页或页面已换出时进入慢路径，可能包含缺页处理、页面回收、swap I/O 与内存规整（compaction）。zone 水位的语义是：空闲页低于 low 唤醒 `kswapd` 后台回收，低于 min 时允许阻塞的分配可能进入直接回收（direct reclaim）——但“低于 min 一定直接回收”过于绝对，GFP 标志、order、memcg 限制都会改变分支。

直接回收在发起分配的应用线程上下文中执行，会直接延长该线程。可靠证据不是线程处于 D 状态（不可中断睡眠来源很多），而是：

1. ftrace 跟踪点：`vmscan/mm_vmscan_direct_reclaim_begin/end`、`mm_vmscan_kswapd_wake/sleep`、`compaction/mm_compaction_*`。
2. `/proc/vmstat` 的 `pgscan_*`、`pgsteal_*`、`allocstall_*`、`pswpin/pswpout` 前后做差。
3. 内存 PSI 的持续停顿与内核调用栈。

内存规整（迁移可移动页形成连续空闲块）与数据压缩不同，zram 才涉及压缩。两者可能出现在同一时间窗但不能用同一套“碎片率”衡量。

**Q5: [learning] DMA-BUF 的内存占用如何核算？**

DMA-BUF 是跨设备、跨驱动、跨进程共享缓冲区的框架：导出方驱动创建 `dma_buf`，其他驱动以附件方式导入，用户空间可通过文件描述符引用或映射缓冲区。同一缓冲区可被应用、SurfaceFlinger、GPU 和 HWC 同时引用，把完整大小计入每个持有者会重复计算。只看进程 `smaps` 也会漏掉未映射到该进程但由 fd 或驱动持有的缓冲区。Linux 内核在 `CONFIG_DMABUF_SYSFS_STATS` 开启时提供 `/sys/kernel/dmabuf/buffers/<inode>/size` 等统计。Perfetto `linux.process_stats` 的 `record_process_dmabuf_rss` 读到的仍是“引用规模”，不能当作该进程独占的物理内存。

版本边界：Android 12 的 GKI 2.0 起 DMA-BUF Heaps 替换 ION，`/dev/dma_heap/<heap_name>`（如 `system`、`default_cma_region`）成为新设备的分配接口。升级设备仍可能经 `libdmabufheap` 兼容映射访问旧 ION。“每个 DMA-BUF 都是物理连续内存”不成立——system heap 通常使用可分散的物理页，CMA heap 通常使用物理连续页，有 IOMMU 的设备通常能让硬件访问离散页。

**Q6: [learning] MemoryLimiter 与 PMGD 是什么机制？**

两者都是材料按 Android 17 核对的新机制，AAOS13（Android 13）源码中不存在（`services/core/java/com/android/server/am/` 下无对应文件）：

- **MemoryLimiter**：`system_server` 内按进程状态映射配额、通过 JNI 写入进程 cgroup v2 的 `memory.high` 与 `memory.swap.max`，监听 `memory.events` 的 `high` 计数进入红区轮询，联合指标 `anon + shmem + swap` 越界后解除限制、可选采集 30 秒剖析再终止进程。应用侧识别方式是 `ApplicationExitInfo` 的 `REASON_OTHER` 加 description 含 `MemoryLimiter:AnonSwap`。只在部分设备启用（vendor 配置 `memory-limiter-config.xml` 匹配 `MemTotal` 才生效）。
- **PMGD（Process Memory Guardian Daemon）**：由 `/vendor/etc/pmgd/config.json` 点名目标进程（可以是 `system_server`），设置 `memory.high` 与 `anon_limit_in_mb` 硬边界，用 inotify 监听 `memory.events` 决定终止。

因此“Android 17 应用都有固定内存上限”不是通用结论，阈值以目标设备镜像与 `am memory-limiter status` 为准。在 Android 13 设备上排查进程消失时不存在这条路径。

**Q7: [learning] 内存映射在 Android 中有哪些应用场景？**

内存映射（mmap）把文件、设备或匿名内存直接挂进进程虚拟地址空间，省去用户态拷贝、只读映射的物理页还能跨进程共享——Android 从代码加载到 IPC 全栈都在用它，典型场景如下。

1. **代码与产物加载**：dex/vdex、oat、so 库以文件映射进地址空间——访问哪页才读哪页，同一文件多进程共享一份物理页；boot.art 各组件堆快照同为映射（实测 SystemUI 的 maps 含 boot、boot-core-libart、boot-okhttp 等多个 [anon:dalvik-...] 映射区），Zygote fork 后全机共享只读页。
2. **跨进程共享内存**：ashmem/memfd 匿名映射封装为 SharedMemory/MemoryFile，进程间传图像缓冲、模型权重等大块数据，避免整块拷贝。
3. **Binder IPC**：Binder 驱动为每个进程 mmap 一块接收缓冲区（默认 1MB − 2×页，4KB 页设备约 1016KB）；发送方数据经驱动 copy_from_user 直接落进接收方的映射区——跨进程只拷一次（管道/Socket 要拷两次）；事务需要接收端缓冲区有足够空间。并发事务也会消耗这块共享缓冲区，分配失败可能表现为 TransactionTooLargeException。
4. **系统属性区**：/dev/__properties__ 的属性区由 init 写、全进程只读共享映射——getprop 直接读共享内存，零 IPC 开销。
5. **线程栈与 JIT 代码缓存**：线程栈通常由带保护页的映射承载，JIT 代码缓存使用受执行权限约束的映射。线程结束后，栈映射何时释放取决于线程实现及 join/detach 状态。
6. **大文件只读按需加载**：端侧模型权重等大文件只读 mmap 后 RSS 远小于文件大小——只驻留实际访问过的页；未压缩 asset 同样走映射（createFromUncompressedMap），按页缺页、页缓存多进程共享。
7. **图形缓冲区 CPU 访问**：lockCanvas 或像素读回时经 GraphicBufferMapper::lock 把 Gralloc/DMA-BUF 缓冲映射进地址空间——CPU 与 GPU 访问同一物理页，无拷贝。
8. **映射文件写入**：MMKV 等存储组件可用 mmap 更新文件映射，减少显式 read/write 拷贝。映射写入仍需编码数据，进程崩溃后能否恢复取决于写回、同步和存储实现。
9. **边界**：可写文件映射的脏页靠内核回写或 msync 落盘；映射文件被截断后访问触发 SIGBUS；mmap 失败（ENOMEM）未必是内存用完；粒度是页，4KB/16KB 页设备上一次小写入私有化的字节数不同。

跨进程共享内存的机制深挖见 [共享内存](../../01-系统架构/04-Native/07-共享内存.md)；Binder 缓冲区与事务限制的机制见 Binder 驱动册。

依据：本机 Android 13 模拟器 /proc/<pid>/maps 实测；frameworks/base/core/java/android/os/SharedMemory.java、frameworks/native/libs/binder/ProcessState.cpp:47（BINDER_VM_SIZE）、libs/androidfw/Asset.cpp:323、frameworks/native/libs/ui/GraphicBufferMapper.cpp:141、art/runtime/jit/jit_memory_region.cc:71-74、bionic/libc/bionic/pthread_create.cpp:74（AAOS13_study 核对）。

**Q8: [learning] onTrimMemory() 会触发 GC 或内核回收吗？**

`onTrimMemory()` 只是系统发给应用的异步状态信号：它不调用 `VMRuntime`、不触发 ART GC、堆规整、内核直接回收或 `kswapd`。应用断开强引用后对象只是变为可回收，GC 时机仍由 ART 按分配压力与堆目标决定。GC 完成后的 `HeapTrimTask` 归页是另一条异步链。分发路径上，回调经 oneway Binder 到达应用，`ActivityThread.scheduleTrimMemory()` 优先投递到主线程 `Choreographer.CALLBACK_COMMIT` 阶段（按 AAOS13 源码核对，`ActivityThread.java` 中 `choreographer.postCallback(Choreographer.CALLBACK_COMMIT, r, null)`），以降低打断当前帧的概率，但回调仍在主线程执行，应只做快速、可重建的资源缩减。

级别有明确版本边界：

1. **Android 13**：仍发送完整档位。按 AAOS13 源码核对，`ComponentCallbacks2` 的 5/10/15/20/40/60/80 七个级别都未弃用，`AppProfiler` 仍按 COMPLETE→MODERATE→BACKGROUND 阶梯向缓存进程发送。
2. **API 34+（材料按 Android 17 核对）**：常规只投递 `TRIM_MEMORY_UI_HIDDEN(20)`（由 `AppProfiler` 按进程状态与 `pendingUiClean` 发送）与 `TRIM_MEMORY_BACKGROUND(40)`（由 `CachedAppOptimizer` 在安排冻结前发送），旧五个级别不再送达并标记 `@Deprecated`。

`UI_HIDDEN` 不等于内存压力，只说明 UI 不可见。`BACKGROUND` 也不预告进程死亡——lmkd 与 MemoryLimiter 都不发整理回调，系统可以直接终止缓存进程，关键状态必须按正常生命周期持久化。比较级别时用 `>=` 以兼容未来插入的中间值。

**Q9: [learning] MGLRU 开启后 lmkd 杀进程次数可能下降，这条因果链完整吗？**

不完整——lmkd 不读取 MGLRU 的 generation 来挑选进程，MGLRU 只能通过改变内核页面回收的成本与效果，间接影响 lmkd 所见的压力信号。lmkd 按 PSI 停顿、内存水位、thrashing 与进程 oom_score_adj 决策。MGLRU 改变回收的页面选择与开销，可能改变 PSI stall、refault、swap 与可用内存，这些变化才传导到 kill 条件。

MGLRU（Multi-Gen LRU）按访问时间窗口为 memcg 与 NUMA 节点维护多代页面：aging 扫描页表访问位，把近期访问的页放入较新 generation，reclaim 从较老 generation 选候选。generation 表达的是 recency（最近是否访问），不能简化为每秒访问次数。

材料口径的 GKI r6 gki_defconfig 已设 CONFIG_LRU_GEN=y 与 CONFIG_LRU_GEN_ENABLED=y，设备仍可通过产品配置或运行时开关形成差异，运行时可用 /sys/kernel/mm/lru_gen/enabled 位掩码读主开关。

因此“MGLRU 开启后 kill 必然下降”没有源码保证：某些负载减少 refault 与 kswapd CPU，另一些可能因 swap 或 reclaim 参数呈现不同结果。对照实验应同时记录 /proc/pressure/memory 的 some/full stall、mm_vmscan_* 事件与 kswapd/direct reclaim、major/minor fault、refault、swap in/out 与 lmkd kill reason 及被杀进程的 oom_score_adj，而不是只数 kill 次数。

**Q10: [learning] lmkd 与内核 OOM Killer 的分工是什么？**

内核 OOM Killer 在内存分配已难以继续时才由内核选择目标。lmkd（low memory killer daemon）是用户空间守护进程，监控 PSI 等压力信号，可以在内核 OOM 之前、结合应用重要性更早地终止对用户影响较小的进程。两者工作在同一压力环境中但没有严格先后顺序。

进程优先级的数据流是：OomAdjuster 根据组件状态与依赖关系计算每个进程的 `oom_score_adj` → `ProcessList` 经本地 `SOCK_SEQPACKET` 控制套接字把 PID、UID、adj 发给 lmkd（`LMK_PROCPRIO` 单发、`LMK_PROCS_PRIO` 每包最多 3 条批量、`LMK_TARGET` 下发最多 6 组 minfree/adj）→ lmkd 把 adj 写入 `/proc/<pid>/oom_score_adj` 并维护自己的候选链表。按 AAOS13 源码核对，6 档 `mOomAdj` 为 `FOREGROUND(0)/VISIBLE(100)/PERCEPTIBLE(200)/PERCEPTIBLE_LOW(250)/CACHED_MIN(900)/LMK_FIRST(950)`，配合低/高档 minfree 基线（12288–49152 KB 与 73728–184320 KB）。

手工写 `/proc/<pid>/oom_score_adj` 只改内核值，未必同步 lmkd 候选链表，AMS 下一轮调整还会覆盖。

**Q11: [learning] oom_score_adj 的常见档位有哪些，为什么前台服务的值随状态变化？**

oom_score_adj 的可写范围为 −1000 到 1000，数值越高越优先进入内存压力下的回收候选。Android 根据组件状态和进程依赖计算实际值。

1. **AAOS 13 常见档位。** ProcessList.java 的典型值包括系统 −900、常驻 −800、前台 0、可见 100、可感知 200、Service 500、HOME 600、上一个应用 700、次要服务 800、缓存进程 900–999，其中 950 是 lmkd 的优先边界。
2. **Android 17 前台服务差异。** android-17.0.0_r1 的 psc/Constants.java 还定义近期前台 50、中等可感知 225、低可感知 250 等档位。普通前台服务通常为 200，短前台服务在宽限期内可为 226。刚离开顶层的前台服务还可能适用近期前台保护。
3. **按依赖验证。** 前台或常驻进程绑定后台服务、访问远端 Provider 时，保护可以向被依赖的进程传播，具体取决于绑定标志和组件状态。UNKNOWN_ADJ 的 1001 是框架内部未决值。

排查时查看目标版本的源码和事件时刻的实际 adj。lmkd 结合实际压力调整筛选门槛，严重停顿时前台进程也可能进入候选。

**Q12: [learning] lmkd 的 PSI 新策略默认阈值是什么？**

PSI 触发器形式是“某时间窗口内累计停顿多久”。按 AAOS13 源码核对（`system/memory/lmkd/lmkd.cpp`），静态初始化三档为 `some 70 ms / some 100 ms / full 70 ms`。运行时新策略会覆盖：LOW 档设 0 不注册，MEDIUM 取 `ro.lmk.psi_partial_stall_ms`（默认定义 `DEF_PARTIAL_STALL = 70`，低内存设备 200 ms），CRITICAL 取 `ro.lmk.psi_complete_stall_ms`（`DEF_COMPLETE_STALL = 700`），默认窗口 1000 ms。`use_new_strategy` 的默认条件是 `low_ram_device || !use_minfree_levels`（本地源码与材料一致）。因此只摘录静态数组会得到错误的运行时阈值，要追到 `init_psi_monitors()`。

PSI 触发只负责唤醒 lmkd，之后还要读取并比较：`/proc/vmstat` 的工作集 refault、直接回收与 `kswapd` 统计（启动完成后还会尝试注册 BPF 内存事件获得更及时的状态）。`/proc/meminfo` 的空闲页、文件页、swap。按 zoneinfo 计算的水位。文件页 refault 相对页缓存的增长率（缓存抖动 thrashing）。上一个终止动作是否结束、水位是否恢复。终止原因按固定顺序检查（厂商事件、终止后仍低水位、严重 PSI、swap 不足、缓存抖动、直接回收、普通低水位），前序命中后后续条件不会覆盖。

lmkd 通过 `libpsi` 打开全局 `/proc/pressure/memory`，不遍历每个应用的 `memory.pressure`，不能推断“按哪个应用控制组 PSI 最高选目标”。

**Q13: [learning] lmkd 选定候选后如何终止进程？**

`find_and_kill_process()` 从 `oom_score_adj = 1000` 逐档向门槛递减：默认取该档链表尾部（保护程度最低的方向）。`ro.lmk.kill_heaviest_task=true` 时选该档内存占用最多者。门槛降到 `PERCEPTIBLE_APP_ADJ` 或更低时强制选最重目标，尽量减少被终止的高价值进程数量。一次调用只处理一个目标，但一个压力周期可继续多轮。

终止前的保护：再读 `/proc/<pid>/status` 确认进程仍存在、校验 TGID 降低 PID 复用误杀风险、读取 RSS/匿名页/swap 与可用 DMA-BUF 占用、调用厂商释放内存钩子（足够则跳过终止）。lmkd 通过可用的进程终止路径发出终止请求。支持相应内核接口的设备还可使用异步回收机制加快内存释放，具体路径取决于设备内核与 lmkd 配置。

按 AAOS13 源码核对，lmkd 为事件处理设 2 秒看门狗（`WATCHDOG_TIMEOUT_SEC = 2`）：超时后由独立线程从 adj 1000 向 0 搜索候选同步终止一个进程，这条紧急路径不重走完整 PSI/水位判断，日志 `lmkd watchdog timed out!` 应与常规压力终止分开统计。终止后 `ProcessList` 收到通知，把退出记录标为 `ApplicationExitInfo.REASON_LOW_MEMORY`。

**Q14: [learning] 进程“消失”有哪几类原因？**

四类故障都可能表现为“进程没了”，证据来源不同：

1. **用户空间 lmkd（LMK）**：系统整体压力下按 adj 终止，证据是 `lowmemorykiller` 日志、Perfetto `android.memory.lmk` 事件、`REASON_LOW_MEMORY`。
2. **内核 OOM Killer**：内核无法满足分配时选择目标，证据是内核日志，Framework 侧记录 `REASON_LOW_MEMORY` 加子原因 `OOM_KILL`。
3. **进程内 OOM**：Java `OutOfMemoryError`、原生崩溃 tombstone 或 abort 记录。
4. **MemoryLimiter（仅 Android 17、部分设备）**：单进程超配额，`REASON_OTHER` 加 description 含 `MemoryLimiter:AnonSwap`。

排查顺序：先用 `ApplicationExitInfo`（`getHistoricalProcessExitReasons()`）与日志确定退出时间与类型，再看终止前是否存在 PSI、低水位、swap 不足或缓存抖动，然后核对目标进程当时的 adj 与内存构成，最后确认用户返回后是否产生新进程与启动代价。`REASON_LOW_MEMORY` 需结合子原因区分系统 LMK 与内核 OOM。Java `OutOfMemoryError` 不能归因于 lmkd。注意部分设备不支持精确报告低内存终止，可能显示为 `REASON_SIGNALED` + SIGKILL，可先查 `ActivityManager.isLowMemoryKillReportSupported()`。

**Q15: [learning] OomAdjuster 算出的 adj 怎样交给 lmkd？**

OomAdjuster（Android 17 位于 `com.android.server.am.psc`，入口 `ProcessStateController`）计算并应用 adj/procState/schedGroup/capability 后，`ProcessList.setOomAdj()` 通过 lmkd 控制套接字发送 `LMK_PROCPRIO`（批量路径 `LMK_PROCS_PRIO` 每包最多 3 个进程、每进程 5 个字段：PID、UID、oomadj、进程类型、`for_lmkd_only`）。lmkd 结合内存 PSI、swap、thrashing 与内存水位决定是否终止进程及选择目标。"看到 `am_kill` 就是被 lmkd 杀了"不对——`am_kill` 是 AMS 主动终止进程时写入的 EventLog，判断 lmkd 回收要结合 lmkd 日志、`am_proc_died` 与 `ApplicationExitInfo`。

- 分层：组件与依赖决定重要性 → OomAdjuster 计算并应用 → lmkd 监测压力并选择目标 → 内核落实分数（`/proc/<pid>/oom_score_adj`）与进程控制。
- lmkd 的回收触发直接订阅内核 PSI 事件，通常不会先回调 AMS 要求“加快 cached 进程老化”。API 37 的 OomAdjuster 也没有按 PSI 分支修改 cached adj 的逻辑。
- `am_proc_start` 记录的是发起进程创建的时刻，不是用户点击时刻。`am_proc_bound` 表示 AMS 已接受新进程的 `IApplicationThread` 连接，不代表 `Application.onCreate()` 结束或首帧显示。

**Q16: [learning] memory.low、high、max 如何限制内存？**

`memory.low` 是尽力而为的回收保护（受祖先与过量承诺影响，不能写成“低于它绝不回收”）。`memory.high` 是软上限，超限后该 cgroup 进入强回收与节流，设置过低会增加 direct reclaim 与分配延迟。`memory.max` 是硬上限，回收无法满足时触发 cgroup OOM。`memory.oom.group=1` 时整个 cgroup 作为不可分割工作负载处理，可能扩大一次 OOM 的终止范围。LMKD 与内核 cgroup OOM 是两条并行路径：LMKD 根据内存 PSI、swap、thrashing 与 `oom_score_adj` 选择终止目标。`memory.max` 与 cgroup OOM 由内核执行。

- AOSP 默认 profile 暴露这些能力，但没有给所有应用统一写入 `memory.max`/`memory.high`。是否设置属于产品策略，不能用假设的上限解释未知设备。
- memory controller 在默认 `cgroups.json` 中为 optional（v2、`NeedsActivation`）。设备不支持或厂商改布局时，相应 action 不保证成功。
- 排查“进程因内存消失”要区分：LMKD 日志、内核/cgroup OOM 日志、`memory.events` 的 `high`/`max`/`oom`/`oom_kill` 计数、tombstone 与 `ApplicationExitInfo`。只看 RSS 接近某个数值无法判断触发机制。

观察目标控制组的 memory.current 和 memory.events 增量。high 事件增加时先看回收和任务延迟，不能直接推断已经发生进程终止。

**Q17: [learning] Cached Apps Freezer 如何判断资格并冻结进程？**

AOSP freezer 是 Framework 协调的 cgroup 冻结。缓存进程的 adj 达到阈值只表示可能具备资格，是否冻结还受组件工作状态等条件约束。按 AAOS13 的 CachedAppOptimizer.java，冻结时先调用 `freezeBinder(pid, true)` 处理 Binder 状态，再调用 `setProcessFrozen()` 冻结进程；解冻时也是先解除 Binder 冻结，再解除进程冻结。冻结期间收到同步事务可能导致接收进程被终止，具体以平台版本与实现为准。

冻结会暂停进程线程，包括 ART GC 守护线程。冻结区间看到的 GC 时间段可能跨越冻结和解冻，进程外的页面回收则是另一回事。SIGSTOP 同样暂停线程组，但没有 Android 的 Binder 协调，不适合应用自行实现后台治理。

配置上按 AAOS13 核对：DEFAULT_USE_FREEZER 为 true，debounce 走 DeviceConfig 的 activity_manager_native_boot.freezer_debounce_timeout，源码默认 DEFAULT_FREEZER_DEBOUNCE_TIMEOUT 为 600000 ms（10 分钟）。

Android 17 材料口径是 config_defaultFreezerDebounceTimeout 为 10000 ms（10 秒）——debounce 默认值是版本敏感项，排查当前设备以 dumpsys 输出为准。确认手段：device_config get activity_manager_native_boot use_freezer（返回 null 不代表关闭，会回退源码默认）、settings get global cached_apps_freezer、dumpsys activity 的 Freezer settings 段（含 Apps frozen 计数）、logcat -b events -s am_freeze am_unfreeze。user build 读不到 PID 级 cgroup 文件只说明权限或路径不匹配，不能判定 freezer 关闭。

边界：冻结只停止执行、不省内存，匿名页是否被压缩换出取决于后续 compaction 与 ZRAM，冻结的进程仍占用页表与内核对象。Android 14 起应用全部进程 frozen 时系统还会终止其活动 TCP socket（材料口径），冻结不能当网络保活手段。

**Q18: [learning] 冻结后 RSS 下降了，是谁做的？**

冻结后 `dumpsys meminfo` 中 RSS 下降可能来自进程外部的动作，而不是 ART 在冻结区间执行了 GC。三个同名概念分属三层：

1. **ART 压缩式 GC**：应用进程内的 ART 移动受管理堆中的 Java 对象。
2. **应用页面回收（app compaction）**：`CachedAppOptimizer` 在冻结成功后按 `CompactProfile`（`SOME` 偏文件页、`ANON` 偏匿名页、`FULL` 两者）对目标进程执行。按 AAOS13 源码核对，JNI 层用 `process_madvise()` 分批提交（文件页常用 `MADV_COLD`、匿名页常用 `MADV_PAGEOUT`）。
3. **Linux 物理页规整**：内核迁移物理页形成连续空闲块，目标是伙伴系统的高阶分配。

Android 17 还引入 MMD 协作：冻结后可安排按进程 ZRAM 写回，Activity 激活解冻时可预取先前写回的页面。这些操作可能改变 RSS 或匿名页位置，页面回收与写回由进程外组件发起，且受开关与设备配置约束。

诊断口径上：冻结器的 ATrace 事件是瞬时事件，`dur` 不能当冻结时长，应按 PID 配对 `Freeze`/`Unfreeze` 并用 `cgroup.events:frozen` 确认。一次 `FULL` 请求不能证明原生层最终执行了 `MADV_PAGEOUT`。`lmkd → CachedAppOptimizer → freeze` 这类串联画法是错的，冻结器与 lmkd 是两条独立路径。

**Q19: [learning] 向冻结进程发起同步与 oneway Binder 调用分别会发生什么？**

同步事务会被驱动拒绝（`BR_FROZEN_REPLY`），平台的冻结策略还会终止被冻结的接收进程（退出原因 `REASON_FREEZER`），调用方收到 `RemoteException`。oneway 事务允许排入待处理队列，发送方收到 `BR_TRANSACTION_PENDING_FROZEN`，目标解冻后才消费，期间持续占用目标 buffer，缓冲区压力过高时目标同样可能被终止。

- 最常见的应用错误是解绑后继续使用旧代理：`unbindService()` 后服务端退到缓存态被冻结，客户端仍持旧 `IBinder` 发同步调用。修复是让 Binder 引用生命周期与绑定关系一致，解绑后立即丢弃代理。
- oneway 不是万能解法：解冻后一次性处理大量过期回调会造成 CPU 突增与业务状态倒退。事件语义应分层——瞬时采样可丢弃、当前状态只保留最新、不可丢业务记录要有上限地排队并设计补偿。API 36 起可用 `IBinder.addFrozenStateChangeCallback()` 观察远端冻结状态（状态可能合并，不能用回调次数统计冻结次数）。`RemoteCallbackList` 提供 `FROZEN_CALLEE_POLICY_DROP`/`ENQUEUE_MOST_RECENT`/`ENQUEUE_ALL`（默认上限 1000 条）三种策略。
- `BINDER_GET_FROZEN_INFO` 返回的 `sync_recv`/`async_recv` 是位标志（“冻结期间是否收到过”），不是事务计数。

**Q20: [learning] Android 17 依据什么决定一个缓存进程能否被冻结？**

Android 17 用 CPU 执行资格（capability）模型决策：OomAdjuster 计算进程是否持有 `PROCESS_CAPABILITY_CPU_TIME`（顶部、可见工作、FGS、正在执行服务回调或接收广播等明确工作）或 `PROCESS_CAPABILITY_IMPLICIT_CPU_TIME`（adj 低于阈值时的兼容行为）。`getFreezePolicy()` 对两者都缺失的进程允许冻结。执行顺序是 Binder freeze 先于 cgroup freeze——先阻止新同步事务并等待在途事务排空，再暂停线程。顺序颠倒会让调用端等待一个永远不会执行的服务端。

- 隐式资格阈值 `DEFAULT_FREEZER_CUTOFF_ADJ` 在激进冻结实验开启时取 `HOME_APP_ADJ`（600），常规配置取 `CACHED_APP_MIN_ADJ`（900）。`maxAdj` 更低的约束也可能让进程保留隐式资格，所以"`curAdj >= 900` 就冻结"不成立。
- 进入缓存态后默认还有 10 秒防抖（`config_defaultFreezerDebounceTimeout = 10000`），避免打断状态收尾与反复冻结解冻。
- cgroup v2 中写 `cgroup.freeze=1` 只是请求冻结：`CGRP_FREEZE` 表示已请求，`CGRP_FROZEN`（`cgroup.events` 的 `frozen=1`）才表示任务真正停住。早期实现中的 `shouldNotFreeze()`/`isFreezeExempt()` 已不是 Android 17 主路径。
- 冻结不是内存回收：地址空间、Java 堆、fd 与 Binder 引用仍在，RSS/PSS 不会因冻结归零。GC、内存压缩、ZRAM 回写是冻结前后另外的动作。

**Q21: [learning] 应用开发者应如何理解进程重要性等级？**

系统按进程中最重要的活动组件评估重要性，内存压力下从低重要性端开始回收。应用可观察的大致次序从高到低为：

1. **前台进程**：承载用户当前交互的 Activity 或重要前台工作，系统尽量保留。
2. **可见进程**：Activity 可见但未获得焦点（如被对话框或部分遮挡），重要性低于交互进程。
3. **服务进程**：承载用户仍依赖的服务，通常高于纯后台进程。具体等级取决于组件组合。
4. **缓存进程**：没有可见或活动组件，内存压力下最先被回收。

精确的回收次序由系统进程优先级机制决定（OomAdjuster 计算 adj、lmkd 执行回收），且 LMK 与缓存回收顺序随 OEM 实现变化，不能据此承诺保活时长。

对开发有两条纪律：

1. 缓存进程可能被直接结束而不回调 onDestroy，轻量界面状态必须依赖 onSaveInstanceState 等实例状态机制保存，业务数据走持久化存储。
2. 持续后台工作交给系统认可的调度机制（前台服务、WorkManager），不要依赖进程长期存活。
