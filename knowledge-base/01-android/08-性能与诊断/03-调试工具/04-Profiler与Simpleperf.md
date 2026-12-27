# Profiler、Simpleperf 与 ProfilingManager

> 合并 Android Studio Profiler、Simpleperf 采样与 ProfilingManager。

## 第一章 Android Studio Profiler

**Q1: [learning] Android Studio 的 CPU 采集任务分别适合什么问题？**

按需要的证据选择，三种任务的时间读数不能互换：

1. **System Trace**：记录带时间戳的系统事件、线程状态、调度、渲染与部分系统进程信息。Android 10 及以上采用 Perfetto 格式。先用它区分执行、等待、调度和渲染并圈定窗口；没有显式 tracepoint 的普通方法不会自动展开。
2. **Callstack Sample**：周期性采样运行中的调用栈，给出 CPU 时间分布。已确认时间主要花在 Running 且缺方法标记时，用它找高占比路径；它不记录线程睡眠期间的墙钟等待。
3. **Record Java/Kotlin Methods**：ART 在方法进入和退出时插桩记录调用层级。调用顺序仍不清楚时再缩小场景录制；插桩会改变时序，官方建议控制在约 5 秒内，并用无插桩 trace 或基准测试复核绝对耗时。

Android 7.1 及以下的采集量受 File size limit 约束，Android 8.0（API 26）及以上忽略该上限。这不意味着可以无成本长时间录制。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q3 -->

**Q2: [learning] Callstack Sample 的函数占比能代表单次耗时吗？**

某函数命中 30% 的样本，表示它在所选采样窗口和事件口径下约占相应 CPU 权重。不说明单次调用持续时间或调用次数。Android Studio 的 Callstack Sample 要求 Android 8.0（API 26）及以上。

解释结果时分开三类限制：

1. **采样缺失**：短于间隔的调用可能没有样本，同一方法的多次调用已被聚合。
2. **墙钟等待**：主线程等待 Binder、锁或 I/O 时不在 CPU 上运行，样本很少也可能是关键路径。用 System Trace 的 Running、Runnable、Sleeping 等状态还原等待。
3. **栈展示**：JNI、ART、`/apex/`、`/system/` 与内核帧可能出现在栈中；隐藏这些帧只改变展示，不改变原始样本。应用 native 采样可由 Simpleperf 后端支持。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q4 -->

**Q3: [learning] 发布性能问题应使用 profileable 还是 debuggable 构建？**

优先用接近发布配置的 profileable 变体定位，再在确需 Java 堆细节时缩小问题并制作 debuggable 变体。两者开放的采集能力不同：

1. **profileable**：Android 10（API 29）起，manifest 的 `<profileable>` 允许受控、相对低扰动的 System Trace、Callstack Sample 和 Native allocations。Studio 的低开销 Profile 入口走这一路径。
2. **debuggable**：开放 Java/Kotlin allocations、heap dump 和 Interaction timeline 等完整数据。debug 构建会改变 Java、JNI 与编译优化行为，测到的绝对时间未必代表发布包。
3. **量产现场**：Android 15（API 35）起 ProfilingManager 提供受系统限流和脱敏约束的生产采集入口，适用于开发机不在场的样本。

材料口径的推荐环境为 API 29+、带 Google Play 的测试设备与 AGP 7.3+。采集能力仍须以目标 Studio、设备和构建版本验证。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q10 -->

**Q4: [learning] 如何解读 Memory Profiler 曲线并判断泄漏？**

分类统计来自系统报告的 App 私有已提交内存页，不包含与系统或其他 App 共享的页面，因此不等于 RSS 或 PSS。Graphics 包含图形缓冲区队列、GL surface 和 GL texture 等 CPU/GPU 共享内存，不是独立的 GPU 显存。

曲线上升只是候选时段：缓存扩容、延迟 GC、原生分配器保留空闲页、Bitmap 或图形缓冲区的生命周期，以及测试路径没有回到同一状态，都能产生相似曲线。进程 RSS 没有立即下降也不等价于 Java 对象仍存活。泄漏结论需要可重复路径、明确的生命周期预期、GC 后对象仍被超期持有，以及从 GC Root 追到的引用链。

配套任务上，Java/Kotlin allocation 默认 Full 记录全部分配、可切 Sampled（结果为估计值），Android 7.1 及以下最多保存 65,535 条分配记录而 Android 8.0 及以上没有这项限制（材料口径）。Native allocation 任务按累计分配字节数触发采样（材料标注当前默认 2,048 字节），其 Native Remaining Size 只描述窗口内分配减释放的净变化，不能直接证明窗口结束后仍有泄漏。

<!-- 来源：03-resource-domains/01-memory-performance.md · Q15 -->

**Q5: [learning] 如何观测 Java 分配与 GC？**

先看哪些调用路径在分配，再对照 GC 发生的时间和停顿。

1. Android Studio 的 Java/Kotlin allocations 可按调用栈汇总次数和字节。Android 12 起也可用 heapprofd 的 `--heaps com.android.art` 采样 Java 分配栈。
2. 在 Perfetto 中打开 ART 相关事件，区分并发 GC 总时长与暂停应用线程的区间，对照主线程和帧时间判断影响。
3. 分配累计量包含已回收对象，分析存活关系要看堆快照。finalize 回调时间不确定，不适合作为逐次 GC 通知。

## 第二章 Simpleperf 采样与微架构

**Q6: [learning] simpleperf 如何统计和定位热点？**

simpleperf 的各阶段回答不同问题。Overhead 只是在选定事件上的权重占比，不能一律当墙钟时间：

1. **stat**：汇总事件计数，回答目标累计消耗多少。
2. **record**：按事件触发采样，把程序计数器、线程、映射与可选调用栈写入 `perf.data`，回答消耗发生在哪。
3. **report**：读取 `perf.data`，默认按进程/线程、动态库与符号聚合样本，回答样本归属。

解释 Overhead 前先看采样事件：`task-clock` 表示线程在 CPU 上运行的时间，`cpu-cycles` 还受频率、微架构和迁核影响，`instructions` 是已退休指令数。离散样本占比相近也不证明调用次数接近。采样参数按需求选择：

1. `-f 1000`：表示运行态每秒约 1000 次，线程只运行 200 ms 时约有 200 个样本。
2. `-c 100000`：表示每累积十万个所选事件采样一次。
3. `:u` 事件后缀：仅统计用户态。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q6 -->

先用 stat 比较相同工作量的事件总数，再用 record 和 report 找样本集中位置。若采样总体减半，某函数占比上升也可能意味着绝对成本下降。

**Q7: [learning] 非 root 设备如何判断 simpleperf 的采样权限？**

先看目标进程是否可采样，再看所用二进制与平台版本。“设备支持事件”不能代替采样授权。常见路径：

1. **profileable 应用**：manifest 声明 `<profileable android:shell="true">` 后，shell 可通过预装工具采样。它不等于 debuggable，也不授予任意进程内存读取权限。
2. **debuggable 应用**：可走 run-as 流程，但构建行为可能偏离发布包。材料按 Android 17 核对的 `app_profiler.py` 默认拒绝此类构建，接受偏差时需显式传入 `--unrepresentative_profile_debug_app`。
3. **root 或 userdebug/eng**：可分析普通发布应用、系统 native 进程或全系统目标。

Android 16 起，材料所引 `environment.cpp` 注释说明侧载 simpleperf 不再拥有所需内核采样权限，优先经 `simpleperf_app_runner` 启动设备内置版本。Android 13 等更早版本优先走 run-as。simpleperf 源码不在本地 AAOS13 树，这条版本差异按材料转写。采集前用 `run_simpleperf_on_device.py list --show-features` 和 `list` 探测能力。`permission denied`、`not supported`、`event not found` 分别指向权限、支持情况和事件名称。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q7 -->

**Q8: [learning] 如何判断 simpleperf 调用栈质量与丢样？**

默认 `-g` 用 DWARF：内核保存样本寄存器与用户栈，simpleperf 再用 `libunwindstack` 离线展开。它依赖 ELF 的 `.eh_frame`、`.debug_frame`、`.ARM.exidx` 或 `.gnu_debugdata`。材料按 Android 17 核对的单样本栈上限为 65,528 字节，深栈仍可能截断。`--call-graph fp` 则沿帧指针取栈，在保留帧指针的 ARM64 native 代码上开销较低，但 ART Java 栈和 32 位 ARM/Thumb 混合代码可能断栈。模式优劣要比较 `[unknown]` 比例、栈深、热点归属和业务扰动。

出现丢样时依次检查：

1. 降低 `-f`，确认损失是否随采样率下降。
2. 仅在内核丢样时逐步增大 `-m`，即每 CPU 的内核缓冲页数，值须为 2 的幂。
3. 用户缓冲不足或栈被截断时增大 `--user-buffer-size`。
4. 再缩短采集时间、减少目标线程或改用帧指针模式。

每轮只改一个变量，记录 `Samples recorded`、`Samples lost` 与 `truncated stacks`。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q8 -->

**Q9: [learning] simpleperf 的 off-CPU 采样能说明什么？**

普通 CPU 采样只在线程运行时发生。线程因锁、I/O 或其他原因离开 CPU 后，等待时间不会出现在这些样本中。`--trace-offcpu` 额外记录 `sched:sched_switch` 与上下文切换时间戳，估算离开 CPU 时停在哪条调用路径。报告可用 `report_html.py --trace-offcpu on-off-cpu` 分开展示两种权重。

使用边界分三项：

1. 整次记录只能选择 `cpu-clock` 或 `task-clock` 中一个事件。
2. off-CPU 权重来自调度时间戳，切换记录或样本丢失会降低精度。先用 `list --show-features` 探测内核支持。
3. 需要唤醒者、Binder 对端、频率或可运行队列的完整时间上下文时，用 Perfetto System Trace 补证，不能从 off-CPU 样本独自推断等待原因。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q9 -->

**Q10: [learning] Arm Topdown 与 SPE 能定位哪些微架构问题？**

Topdown（自顶向下微架构分析）把处理器的执行机会按 slot 分成四类，用于判断瓶颈方向：

1. **Retiring**：公式认定已退休的 slot。
2. **Bad Speculation**：错误推测与恢复开销。
3. **Frontend Bound**：前端未及时供给后端的损失。
4. **Backend Bound**：后端资源约束导致的损失。

四类比例不是优化处方。函数热点、调用栈和数据地址仍需采样工具定位。

公式属于具体 CPU 而不属于指令集：slot 宽度（如 Neoverse V1 定义中的 8 slots/cycle）、事件和系数都由该 CPU 的 telemetry specification 定义，不能从 Armv8、Armv9 或 Android API 级别推导。把 Intel TMAM 公式换成 Arm 事件名没有物理含义。材料按 Android 17 核对：simpleperf 可以采集 `raw-stall-slot-backend` 这类原始事件（`simpleperf list raw` 查看），但不计算四类指标。

异构 SoC 上大/小核公式不同、计数不要跨簇相加，事件数超过 PMU 计数器时的分时复用会让比例不可信。SPE（Statistical Profiling Extension，Android 17 simpleperf 新增采集与解码）能按采样指令地址、数据地址和事件位（L1、TLB、分支、LLC 等）定位热点指令，但该版本解码器不输出操作类型、`PERF_SAMPLE_DATA_SRC`、延迟权重、物理地址和可用于逐样本对齐的时间戳，`--spe-cache-miss` 不是 Android 17 的有效命令。

<!-- 来源：06-app-optimization/01-cpu-performance.md · Q13 -->

**Q11: [learning] 如何用 Simpleperf 检验 memory-bound 假设？**

先确认设备支持哪些 PMU 事件，再做组计数，最后才做热点采样：`simpleperf list`/`list raw`/`stat --print-hw-counter` 列出内核封装事件、raw 事件与硬件 counter 数量。`stat` 时把 `cpu-cycles,instructions` 与 `cache-references,cache-misses` 分组（同组事件尽量同时调度，可计算 IPC 与 miss ratio，发生 multiplexing 时输出中的 enabled/running 时间和警告必须保留）。确认 cache 事件与慢样本相关后，再用 `record -e cache-misses:u` 配合 `report --sort dso,symbol` 定位符号。

低 IPC 不能单独证明 memory-bound：branch miss、指令 cache/TLB 压力、长依赖链、锁等待附近的短运行片段、前端/后端 stall、不同核心宽度与频率、PMU multiplexing 都会拉低 IPC。

判断 memory-bound 至少要观察 cache/TLB refill、backend stall、内存带宽或访问延迟采样中的一部分，并通过改变数据布局或工作集做可控实验，确认延迟或吞吐随之改善。边界：不存在“cache miss 超过 10% 就该优化”的通用阈值。

不同 cluster 可能使用不同 PMU，线程迁移会影响结果解释。普通 cache-miss 采样只能提示热点指令附近，不能单独证实 false sharing。

## 第三章 ProfilingManager 受管剖析

**Q12: [learning] ProfilingManager 解决什么问题？**

ProfilingManager 补足量产设备上“问题发生时没有开启分析工具”的取证空档：应用可以在运行中请求 system trace、Java heap dump、heap profile 和 stack sampling，采集完成后通过回调拿到结果文件路径，不需要连接开发机。

版本边界必须点明：平台类 `android.os.ProfilingManager` 自 Android 15（API 35）引入，AndroidX Core 1.15.0 起提供 `androidx.core.os.Profiling` 与各 request builder 封装，系统触发（trigger）能力再分 API 36、36.1、API 37 三档（材料口径）。

Android 13 上不存在该 API——本地 AAOS13 树的 frameworks/base 与 packages/modules 下均无 ProfilingManager 对应类（本地源码核对），Android 14 及更早的替代是连接开发机对 debuggable/profileable 构建采集，或降级使用 Android vitals、FrameMetrics/JankStats、`ApplicationExitInfo` 等指标与记录。它属于 Mainline 模块、可经 Google Play 系统更新独立更新，因此设备实际行为可能与固定 AOSP tag 的源码有差异。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q29 -->

**Q13: [learning] ProfilingManager 显式请求何时算成功？**

以结果回调为准。只有错误码为 `ERROR_NONE` 且 `getResultFilePath()` 返回有效路径，才有可用的采集文件。

1. 请求级 listener 和 executor 成对提供，或预先注册全局 listener。调用返回时系统仍可能因参数、并发状态或限额拒绝请求。
2. 分别记录进程与整机限流错误，遇到限流应退避。不同采集类型成本不同，不能按固定每小时次数估计配额。
3. 按成功结果路径去重，失败时保留错误码。tag 会被规范化和截短，不适合充当唯一 ID，也不能携带用户信息。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q30 -->

**Q14: [learning] ProfilingTrigger 如何采集事件前后的 trace？**

按触发类型区分已有轨迹的快照与新开的采集。注册只表示允许系统尝试，实际结果受采样、限额和设备能力影响。

1. API 36 的 `APP_FULLY_DRAWN` 与 `ANR` 依赖系统后台 trace。触发时若正在录制，可以从环形缓冲区保留事件前的现场。
2. API 37 的 `COLD_START` 针对当次冷启动新开系统追踪和栈采样，保留开头，直到应用报告完全绘制或超时。
3. 结果通过全局 listener 交付，可能在进程重启后送达。按触发器类型区分样本，不能把两种启动窗口混算。

<!-- 来源：05-observability/02-online-diagnostics.md · Q23 -->
