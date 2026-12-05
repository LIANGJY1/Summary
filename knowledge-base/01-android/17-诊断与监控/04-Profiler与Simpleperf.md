# Profiler、Simpleperf 与 ProfilingManager

> 合并 Android Studio Profiler、Simpleperf 采样与 ProfilingManager。

## 第一章 Android Studio Profiler

**Q1: [learning] Android Studio 的三种 CPU 采集任务分别适合什么问题？**

按需要的证据选择，三种任务的时间读数不能互换：

1. **System Trace：**记录带时间戳的系统事件、线程状态、调度、渲染与部分系统进程信息。Android 10 及以上采用 Perfetto 格式。先用它区分执行、等待、调度和渲染并圈定窗口；没有显式 tracepoint 的普通方法不会自动展开。
2. **Callstack Sample：**周期性采样运行中的调用栈，给出 CPU 时间分布。已确认时间主要花在 Running 且缺方法标记时，用它找高占比路径；它不记录线程睡眠期间的墙钟等待。
3. **Record Java/Kotlin Methods：**ART 在方法进入和退出时插桩记录调用层级。只有调用顺序仍不清楚时再缩小场景录制；插桩会改变时序，官方建议控制在约 5 秒内，并用无插桩 trace 或基准测试复核绝对耗时。

Android 7.1 及以下的采集量受 File size limit 约束，Android 8.0（API 26）及以上忽略该上限；这不意味着可以无成本长时间录制。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q3 -->

**Q2: [learning] Callstack Sample 的函数占比为什么不能当成单次耗时？**

某函数命中 30% 的样本，表示它在所选采样窗口和事件口径下约占相应 CPU 权重；不说明单次调用持续时间或调用次数。Android Studio 的 Callstack Sample 要求 Android 8.0（API 26）及以上。

解释结果时分开三类限制：

1. **采样缺失：**短于间隔的调用可能没有样本，同一方法的多次调用已被聚合。
2. **墙钟等待：**主线程等待 Binder、锁或 I/O 时不在 CPU 上运行，样本很少也可能是关键路径。用 System Trace 的 Running、Runnable、Sleeping 等状态还原等待。
3. **栈展示：**JNI、ART、`/apex/`、`/system/` 与内核帧可能出现在栈中；隐藏这些帧只改变展示，不改变原始样本。应用 native 采样可由 Simpleperf 后端支持。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q4 -->

**Q3: [learning] 接近发布的性能问题该选 profileable 还是 debuggable 构建？**

优先用接近发布配置的 profileable 变体定位，再在确需 Java 堆细节时缩小问题并制作 debuggable 变体。两者开放的采集能力不同：

1. **profileable：**Android 10（API 29）起，manifest 的 `<profileable>` 允许受控、相对低扰动的 System Trace、Callstack Sample 和 Native allocations。Studio 的低开销 Profile 入口走这一路径。
2. **debuggable：**开放 Java/Kotlin allocations、heap dump 和 Interaction timeline 等完整数据。debug 构建会改变 Java、JNI 与编译优化行为，测到的绝对时间未必代表发布包。
3. **量产现场：**Android 15（API 35）起 ProfilingManager 提供受系统限流和脱敏约束的生产采集入口，适用于开发机不在场的样本。

材料口径的推荐环境为 API 29+、带 Google Play 的测试设备与 AGP 7.3+；采集能力仍须以目标 Studio、设备和构建版本验证。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q10 -->

**Q4: [learning] Android Studio Memory Profiler 顶部的内存分类是什么口径？看到曲线上升就宣布泄漏为什么不可靠？**

分类统计来自系统报告的 App 私有已提交内存页，不包含与系统或其他 App 共享的页面，因此不等于 RSS 或 PSS。Graphics 包含图形缓冲区队列、GL surface 和 GL texture 等 CPU/GPU 共享内存，不是独立的 GPU 显存。曲线上升只是候选时段：缓存扩容、延迟 GC、原生分配器保留空闲页、Bitmap 或图形缓冲区的生命周期，以及测试路径没有回到同一状态，都能产生相似曲线。进程 RSS 没有立即下降也不等价于 Java 对象仍存活。泄漏结论需要可重复路径、明确的生命周期预期、多轮 GC 后对象数仍单调增长，以及从 GC Root 追到的引用链。

配套任务上，Java/Kotlin allocation 默认 Full 记录全部分配、可切 Sampled（结果为估计值），Android 7.1 及以下最多保存 65,535 条分配记录而 Android 8.0 及以上没有这项限制（材料口径）。Native allocation 任务按累计分配字节数触发采样（材料标注当前默认 2,048 字节），其 Native Remaining Size 只描述窗口内分配减释放的净变化，不能直接证明窗口结束后仍有泄漏。

<!-- 来源：03-resource-domains/01-memory-performance.md · Q15 -->

**Q5: [learning] Java/Kotlin 分配和 GC 在开发期与线上怎么观测？能复制 BinderInternal.GcWatcher 吗？**

开发期有两条工具链：

1. **Android Studio Java/Kotlin allocations：**提供 sampled 模式以降低高分配应用的观测影响。分析 churn 按窗口内累计次数与字节排序；分析泄漏按结束时仍存活的数量与引用排序，两者使用不同口径。
2. **Perfetto heapprofd：**Android 12 起可指定 `--heaps com.android.art` 记录 Java 分配调用栈。

ART allocation profile 只记对象创建位置，不提供删除时间或引用图；存活关系仍需 heap dump。Total 包含已回收对象，不能当作存活堆大小。

线上只保留经过开销评估的场景指标。不要复制 BinderInternal.GcWatcher（framework 隐藏 API，AAOS13 中仍靠 WeakReference 与 finalize 感知 GC）：finalization 的执行时间没有确定性，不能当每次 GC 的精确通知，更不能当线上 GC 计数器。System.gc() 只发出 GC 请求，不保证立即执行也不消除分配源，测试工具可用，产品代码靠修正分配速率与生命周期。

## 第二章 Simpleperf 采样与微架构

**Q6: [learning] simpleperf 的 stat、record、report 与 Overhead 分别表示什么？**

simpleperf 的各阶段回答不同问题。Overhead 只是在选定事件上的权重占比，不能一律当墙钟时间：

1. **stat：**汇总事件计数，回答目标累计消耗多少。
2. **record：**按事件触发采样，把程序计数器、线程、映射与可选调用栈写入 `perf.data`，回答消耗发生在哪。
3. **report：**读取 `perf.data`，默认按进程/线程、动态库与符号聚合样本，回答样本归属。

解释 Overhead 前先看采样事件：`task-clock` 表示线程在 CPU 上运行的时间，`cpu-cycles` 还受频率、微架构和迁核影响，`instructions` 是已退休指令数。离散样本占比相近也不证明调用次数接近。采样参数按需求选择：

1. `-f 1000`：表示运行态每秒约 1000 次，线程只运行 200 ms 时约有 200 个样本。
2. `-c 100000`：表示每累积十万个所选事件采样一次。
3. `:u` 事件后缀：仅统计用户态。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q6 -->

**Q7: [learning] 非 root 设备采集 simpleperf 时怎样判断权限路径？**

先看目标进程是否可采样，再看所用二进制与平台版本。“设备支持事件”不能代替采样授权。常见路径：

1. **profileable 应用：**manifest 声明 `<profileable android:shell="true">` 后，shell 可通过预装工具采样。它不等于 debuggable，也不授予任意进程内存读取权限。
2. **debuggable 应用：**可走 run-as 流程，但构建行为可能偏离发布包。材料按 Android 17 核对的 `app_profiler.py` 默认拒绝此类构建，接受偏差时需显式传入 `--unrepresentative_profile_debug_app`。
3. **root 或 userdebug/eng：**可分析普通发布应用、系统 native 进程或全系统目标。

Android 16 起，材料所引 `environment.cpp` 注释说明侧载 simpleperf 不再拥有所需内核采样权限，优先经 `simpleperf_app_runner` 启动设备内置版本。Android 13 等更早版本优先走 run-as。simpleperf 源码不在本地 AAOS13 树，这条版本差异按材料转写。采集前用 `run_simpleperf_on_device.py list --show-features` 和 `list` 探测能力。`permission denied`、`not supported`、`event not found` 分别指向权限、支持情况和事件名称。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q7 -->

**Q8: [learning] simpleperf 的调用栈模式和丢样该怎样判断？**

默认 `-g` 用 DWARF：内核保存样本寄存器与用户栈，simpleperf 再用 `libunwindstack` 离线展开。它依赖 ELF 的 `.eh_frame`、`.debug_frame`、`.ARM.exidx` 或 `.gnu_debugdata`。材料按 Android 17 核对的单样本栈上限为 65,528 字节，深栈仍可能截断。`--call-graph fp` 则沿帧指针取栈，在保留帧指针的 ARM64 native 代码上开销较低，但 ART Java 栈和 32 位 ARM/Thumb 混合代码可能断栈。模式优劣要比较 `[unknown]` 比例、栈深、热点归属和业务扰动。

出现丢样时依次检查：

1. 降低 `-f`，确认损失是否随采样率下降。
2. 仅在内核丢样时逐步增大 `-m`，即每 CPU 的内核缓冲页数，值须为 2 的幂。
3. 用户缓冲不足或栈被截断时增大 `--user-buffer-size`。
4. 再缩短采集时间、减少目标线程或改用帧指针模式。

每轮只改一个变量，记录 `Samples recorded`、`Samples lost` 与 `truncated stacks`。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q8 -->

**Q9: [learning] simpleperf 的 off-CPU 采样能补齐普通 CPU 采样的什么盲区？**

普通 CPU 采样只在线程运行时发生。线程因锁、I/O 或其他原因离开 CPU 后，等待时间不会出现在这些样本中。`--trace-offcpu` 额外记录 `sched:sched_switch` 与上下文切换时间戳，估算离开 CPU 时停在哪条调用路径。报告可用 `report_html.py --trace-offcpu on-off-cpu` 分开展示两种权重。

使用边界分三项：

1. 整次记录只能选择 `cpu-clock` 或 `task-clock` 中一个事件。
2. off-CPU 权重来自调度时间戳，切换记录或样本丢失会降低精度。先用 `list --show-features` 探测内核支持。
3. 需要唤醒者、Binder 对端、频率或可运行队列的完整时间上下文时，用 Perfetto System Trace 补证，不能从 off-CPU 样本独自推断等待原因。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q9 -->

**Q10: [learning] Arm Topdown 与 SPE 各能定位什么 CPU 微架构问题？**

Topdown（自顶向下微架构分析）把处理器的执行机会按 slot 分成四类，用于判断瓶颈方向：

1. **Retiring：**公式认定已退休的 slot。
2. **Bad Speculation：**错误推测与恢复开销。
3. **Frontend Bound：**前端未及时供给后端的损失。
4. **Backend Bound：**后端资源约束导致的损失。

四类比例不是优化处方。函数热点、调用栈和数据地址仍需采样工具定位。

公式属于具体 CPU 而不属于指令集：slot 宽度（如 Neoverse V1 定义中的 8 slots/cycle）、事件和系数都由该 CPU 的 telemetry specification 定义，不能从 Armv8、Armv9 或 Android API 级别推导。把 Intel TMAM 公式换成 Arm 事件名没有物理含义。材料按 Android 17 核对：simpleperf 可以采集 `raw-stall-slot-backend` 这类原始事件（`simpleperf list raw` 查看），但不计算四类指标。

异构 SoC 上大/小核公式不同、计数不要跨簇相加，事件数超过 PMU 计数器时的分时复用会让比例不可信。SPE（Statistical Profiling Extension，Android 17 simpleperf 新增采集与解码）能按采样指令地址、数据地址和事件位（L1、TLB、分支、LLC 等）定位热点指令，但该版本解码器不输出操作类型、`PERF_SAMPLE_DATA_SRC`、延迟权重、物理地址和可用于逐样本对齐的时间戳，`--spe-cache-miss` 不是 Android 17 的有效命令。

<!-- 来源：06-app-optimization/01-cpu-performance.md · Q13 -->

**Q11: [learning] 怎么用 Simpleperf 判断一段代码是不是 memory-bound（主要受内存访问限制）？**

先确认设备支持哪些 PMU 事件，再做组计数，最后才做热点采样：`simpleperf list`/`list raw`/`stat --print-hw-counter` 列出内核封装事件、raw 事件与硬件 counter 数量。`stat` 时把 `cpu-cycles,instructions` 与 `cache-references,cache-misses` 分组（同组事件尽量同时调度，可计算 IPC 与 miss ratio，发生 multiplexing 时输出中的 enabled/running 时间和警告必须保留）。确认 cache 事件与慢样本相关后，再用 `record -e cache-misses:u` 配合 `report --sort dso,symbol` 定位符号。

低 IPC 不能单独证明 memory-bound：branch miss、指令 cache/TLB 压力、长依赖链、锁等待附近的短运行片段、前端/后端 stall、不同核心宽度与频率、PMU multiplexing 都会拉低 IPC。判断 memory-bound 至少要观察 cache/TLB refill、backend stall、内存带宽或访问延迟采样中的一部分，并通过改变数据布局或工作集做可控实验，确认延迟或吞吐随之改善。边界：不存在“cache miss 超过 10% 就该优化”的通用阈值。不同 cluster 可能使用不同 PMU，线程迁移会影响结果解释。普通 cache-miss 采样只能提示热点指令附近，不能单独证实 false sharing。

## 第三章 ProfilingManager 受管剖析

**Q12: [learning] ProfilingManager 解决什么问题？它是什么时候引入的，Android 13 上能用吗？**

ProfilingManager 补足量产设备上“问题发生时没有开启分析工具”的取证空档：应用可以在运行中请求 system trace、Java heap dump、heap profile 和 stack sampling，采集完成后通过回调拿到结果文件路径，不需要连接开发机。

版本边界必须点明：平台类 `android.os.ProfilingManager` 自 Android 15（API 35）引入，AndroidX Core 1.15.0 起提供 `androidx.core.os.Profiling` 与各 request builder 封装，系统触发（trigger）能力再分 API 36、36.1、API 37 三档（材料口径）。

Android 13 上不存在该 API——本地 AAOS13 树的 frameworks/base 与 packages/modules 下均无 ProfilingManager 对应类（本地源码核对），Android 13 及更早的替代是连接开发机对 debuggable/profileable 构建采集，或降级使用 Android vitals、FrameMetrics/JankStats、`ApplicationExitInfo` 等指标与记录。它属于 Mainline 模块、可经 Google Play 系统更新独立更新，因此设备实际行为可能与固定 AOSP tag 的源码有差异。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q29 -->

**Q13: [learning] 发起一次 ProfilingManager 显式请求要注意什么？“提交成功”等于“采集成功”吗？**

不等于。请求经 Binder 进入系统服务后还要依次通过并发状态、限流与参数检查，任一阶段失败都映射到错误码，只有 `errorCode` 为 `ERROR_NONE` 且 `getResultFilePath()` 非 null 才有文件。限流按 profiling 类型的资源成本在小时/天/周窗口以及应用 UID 与整机预算上分别检查，不是固定“每小时几次”，返回 `ERROR_FAILED_RATE_LIMIT_*` 时应退避而不是循环重试。

显式请求的要素：按问题选 builder——SystemTraceRequestBuilder 看线程时间线与调度交叠、JavaHeapDumpRequestBuilder 看对象存活与 GC Root 引用链、HeapProfileRequestBuilder 看持续分配调用栈、StackSamplingRequestBuilder 要低开销热点线索。`executor` 与 request-specific listener 必须成对传入，两者都为 null 仅在已注册全局 listener 时有意义，没有任何 listener 的请求会被丢弃。

`tag` 只取前 20 个字母、数字和连字符并转小写进入文件名，不能承载用户数据。heap dump 是某一时刻的快照、没有时长参数。`BufferFillPolicy` 只属于 system trace 请求，`RING_BUFFER` 保留停止点前的时间窗、`DISCARD` 保留采集开头的早期证据（材料口径）。结果文件只能通过返回的 `resultFilePath` 访问，成功结果用它去重。`ProfilingResult` 没有唯一结果 ID，失败时路径为 null。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q30 -->

**Q14: [learning] system-triggered profiling 为什么“注册了 ANR trigger 却常常拿不到文件”？APP_FULLY_DRAWN 与 COLD_START 两个 trigger 的窗口差在哪？**

注册 trigger 只是允许系统在条件满足时采样，不保证每次事件都有产物：系统会周期性、带随机性地启动后台 trace 并用 ring buffer 保存最近数据，事件发生时只有后台 trace 正在运行且配额充足，才会生成当前 trace 的快照——后台 trace 未运行、限流命中都会导致“事件发生了但没有文件”。两个启动 trigger 的窗口完全不同（材料按 API 36/37 口径）：`APP_FULLY_DRAWN` 保存触发点之前 ring buffer 里已在运行的后台 trace，适合看启动尾段与触发前的系统活动。

`COLD_START` 为这次冷启动新开一份 system trace 并同时做 stack sampling，使用 DISCARD 保留采集开头，在应用调用 `reportFullyDrawn()` 时停止、未调用时默认约 5 秒停止。两者的起点、停止点和产物都不同，样本必须按 trigger type 分组统计，不能混进同一个分位数。trigger 结果只送到全局 listener，进程重启后可再次投递。

版本上 API 36 提供 APP_FULLY_DRAWN 与 ANR，36.1 增加用户强停、最近任务移除等 kill 类 trigger 与 `requestRunningSystemTrace()`（判断用 `SDK_INT_FULL`），API 37 增加 OOM、COLD_START 等——其中 `TRIGGER_TYPE_OOM` 只覆盖 Java OOM，不含 lmkd 或 native OOM，应用自定义 `UncaughtExceptionHandler` 时必须续调默认 handler。

实验设备可用 `profiling_testing` 的 DeviceConfig 开关关闭限流或指定测试包，测试后必须恢复。

<!-- 来源：05-observability/02-online-diagnostics.md · Q23 -->

**Q15: [learning] ProfilingManager 与 ProfilingTrigger 的能力从哪个版本开始？AAOS13 上能用吗？结果为什么可能没有？**

`ProfilingManager` 自 Android 15 / API 35 提供四类请求（system trace、Java heap dump、heap profile、stack sampling），AAOS13（API 33）上不存在，低版本继续用自有指标、Perfetto、bugreport 等实验室路径。请求受系统级与进程级限流，且可能因已有 profiling 进行中、磁盘不足、参数无效或执行失败而没有结果——“请求已发出”与“结果已生成”是两个状态。必须成对提供 executor 与 listener（或提前注册全局监听器），两处都没有时请求被丢弃且无回调。只有 `error_code == ERROR_NONE` 才读 `getResultFilePath()`，路径来自回调、不能拼接固定目录。结果脱敏且只含请求进程的信息，其他进程 CPU 活动合并显示在 `OtherProcesses`。App 在结果投递前退出时，系统会在下次启动并注册全局监听器后尝试补投。

触发器按版本递增：Android 16 / API 36 加 `APP_FULLY_DRAWN`、`ANR`（结果只投递给 `registerForAllProfilingResults()` 的全局监听器，且依赖系统当时正在后台 trace）。SDK extension 36.1 加 `requestRunningSystemTrace()` 与用户终止类触发器（要用 `SDK_INT_FULL` 对比 `BAKLAVA_1` 判断，`SDK_INT == 36` 区分不了 36.0 和 36.1）。Android 17 / API 37 加 `OOM`（要求自定义 UncaughtExceptionHandler 继续调用默认处理器，否则系统无法使用）、`COLD_START`（新启动 trace + stack sampling，未调 `reportFullyDrawn()` 时默认 5 秒停止、用 discard buffer 保住启动早期内容）、`ANOMALY` 与过量 CPU 终止等。Android 17 部分设备的 MemoryLimiter 终止表现为 `REASON_OTHER` 且 `description` 含精确字符串 `"MemoryLimiter:AnonSwap"`——只有这个文档保证的完整标记可机器判断，不能匹配宽泛的 `"MemoryLimiter"` 或把所有 `REASON_OTHER` 归入内存限制。所有触发式采集都是尽力而为，“触发已登记”“系统产生结果”“结果已上传”要分开统计。
