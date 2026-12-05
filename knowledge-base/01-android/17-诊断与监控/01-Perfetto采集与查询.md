# Perfetto 采集与查询

> Perfetto 采集链路、配置与 Trace Processor SQL/指标/符号查询。

## 第一章 采集链路与配置

**Q1: [learning] Perfetto 由哪些部分组成，为什么跨线程、跨进程的时间关系问题要优先用它而不是日志和单次堆栈？**

Perfetto 是 Google 开源的 tracing 基础设施，包含采集端（data source 与守护进程）、分析引擎 Trace Processor 和可视化 UI 三个模块。它把所选数据源的事件放进同一时间域，日志和单次堆栈只能记录局部状态，很难回答“主线程等待时对端在做什么”这类跨线程、跨进程的时间关系。

三个模块的分工与边界：

1. **采集层**：按 `TraceConfig` 启动各 data source，收集 ftrace、atrace 标记、进程统计、功耗、堆 profiling 或应用自定义事件。data source 是向 trace 写入某类数据的组件或能力。
2. **分析层**：Trace Processor 解析并按时间排序不同格式的事件，写入列式存储，通过 PerfettoSQL 提供查询接口。
3. **可视化层**：Perfetto UI 在浏览器本地解析与展示，默认不上传文件。超大 trace 可让本机原生 Trace Processor 作为解析后端。

采集配置决定分析上限：启用调度事件才能还原线程何时运行，启用 Binder、FrameTimeline 或应用标记后才能回答对应问题。空白轨道只说明这份 trace 没有该证据，不能推断系统没有发生相应行为。采集端、分析端与 UI 可独立升级，排查解析差异时要同时记录设备 build 与工具版本。历史脉络上，Systrace（Android 4.1 引入，ftrace + atrace 生成 HTML 报告）已被取代：Android 9 起 `traced` / `traced_probes` 进入系统镜像，Android 10 完整可用，Android 11 起大多数设备默认启用（官方文档口径）。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q2 -->

**Q2: [learning] tracepoint 和 tracer 有什么区别？“function / function_graph / tracepoint 三种模式”的说法准确吗？**

tracer 是写入 `current_tracer` 的记录算法，tracepoint 是内核源码预先声明的静态事件点，由 `events/<group>/<name>/enable` 独立开关——启用调度事件时 `current_tracer` 通常仍是 `nop`。“三种模式”是便于入门的说法，不代表 tracepoint 是第三个 `current_tracer` 取值。成本上，未启用的 tracepoint 走静态分支快速路径，开销很小但不是绝对零。启用后要计算字段、复制并写入当前 CPU 的环形缓冲区，实际成本由事件频率与读取速度决定。`function`/`function_graph` 记录函数入口与返回关系，过滤范围过宽时事件量与扰动都会失控，适合缩小到明确函数集合后的内核调试。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q3 -->

**Q3: [learning] traced 与 traced_probes 在采集链路中各负责什么？为什么不能说 traced_probes 以 root 运行？**

`traced` 是 Perfetto 的 tracing service，管理采集会话、central buffer（会话级中央缓冲区）与结果交付。`traced_probes` 是系统 probe Producer，代替 service 读取 ftrace、`/proc`、`/sys`、log 与功耗等受权限保护的数据。二者职责不同，权限差异来自进程所属 group、Linux capability 与 SELinux domain 策略，而不是 root 身份。

采集数据按顺序经过以下路径：

1. **Producer 到 service：**Producer 把序列化的 trace packet 写进与 service 共享的 shared memory。
2. **service 到会话：**service 将 packet 提交进会话的 central buffer。
3. **ftrace 输入：**ftrace 事件还经过内核 per-CPU buffer，由 `traced_probes` 周期读取。

本地 AAOS13 树的 `system/sepolicy/private/` 下存在 `traced.te`、`traced_probes.te`、`traced_perf.te`、`perfetto.te`，其中 `traced_probes` 对 `debugfs_tracing` 目录有读写权限——证明这两个进程是独立 SELinux 域而非 root 兜底。

Android 9/10 的非 Pixel 设备常见需要手动设置 `persist.traced.enable=1` 启用服务（该属性在 AAOS13 的 sepolicy property_contexts 中同样存在），Android 11 起大多数设备默认启用（官方文档口径）。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q4 -->

**Q4: [learning] Android 设备上录制 system trace 时，Perfetto UI、record_android_trace 和直接调用 perfetto 怎么选？**

三种入口适合不同采集场景：Perfetto UI 适合临时交互式录制，`record_android_trace` 适合用 ADB 快速录制并自动拉取、打开 trace，直接调用设备端 `perfetto` 适合已有配置和脚本化流程需要精确控制时。它们最终都围绕设备上的 Perfetto 采集能力。选择入口不会替代对数据源、缓冲区和采集时长的设计。

1. **临时交互式排查**：从 Perfetto UI 的 Record new trace 配置并开始录制，或在设备开发者选项中打开 System Tracing。适合快速查看常见系统事件。保存前仍要确认采集的数据源覆盖目标问题。
2. **快速 ADB 采集**：使用官方 `record_android_trace` 包装脚本。它负责连接设备、调用设备端 `/system/bin/perfetto`、拉取结果并打开 UI，减少手动传输步骤。脚本提供的默认参数不能代替针对具体问题选择数据源。
3. **可重复、精确控制的采集**：通过 `adb shell perfetto` 直接启动设备端 CLI，并按 Android 版本选择 simple mode 或 `TraceConfig`。该方式适合自动化和复现固定配置。非交互 ADB 会话中 Ctrl+C 可能不能可靠停止采集，因此应显式设置时长，或使用可控的停止流程。

帧卡顿排查要确保采到 FrameTimeline、应用相关标记和所需调度事件。设备端 CLI 的 simple mode 只覆盖 ftrace/atrace 子集，完整数据源配置需用 TraceConfig。官方 Perfetto 文档将 `record_android_trace` 定义为设备端 Perfetto 的便捷包装，并说明 UI 和 System Tracing 的交互式录制路径。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q5 -->

**Q5: [learning] 从 Android 9 到 Android 12+，向 perfetto CLI 传入采集配置的方式有什么版本差异？**

`perfetto` CLI 的 normal mode 接收 protobuf 编码的 `TraceConfig`（设备端不接受 JSON 配置）。差异集中在文本配置的可用性上：Android 9 只接受预先序列化的 binary protobuf，不支持 `--txt`。Android 10 起 `--txt` 可以读取人类可读的 PBTX 文本。Android 12+ 的 `perfetto.rc` 创建 `/data/misc/perfetto-configs/` 专用目录，shell 可推送配置后直接引用。

典型输入方式按版本选择：

1. **Android 9**：binary config 经 stdin 传入（`cat config.bin | adb shell perfetto -c -`），或使用 simple mode 短参数。从 `/data/misc/perfetto-traces/` 取结果可能受 `adb pull` 权限限制，可用 `adb shell cat` 重定向导出。
2. **Android 10/11 非 root 设备**：宜经 stdin 传入 PBTX（`cat config.pbtx | adb shell perfetto --txt -c -`），避开 SELinux 对普通临时目录读取的限制。
3. **Android 12+**：`adb push config.pbtx /data/misc/perfetto-configs/` 后 `--txt -c` 直接引用。

simple mode 用短参数（如 `-t 10s sched freq idle am wm gfx view`）在 CLI 内部生成受限配置，只覆盖 ftrace/atrace 子集，仍依赖 `traced` / `traced_probes`，并没有绕过 tracing service。非交互 ADB 会话里 Ctrl+C 不一定能可靠停止采集，可复现场景应设置 `-t` 时长。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q6 -->

**Q6: [learning] TraceConfig 的 fill_policy 与 long trace 写盘字段分别决定什么？**

`fill_policy` 决定 central buffer 满时保留哪一端，先按目标时间窗选择：

1. `RING_BUFFER`：默认用新数据覆盖旧数据，适合保留停止采集前的时间窗。
2. `DISCARD`：写满后拒收新数据，保留会话开始后的早期证据；会话本身不会因写满而停止。

long trace 通过 `write_into_file: true` 让 service 周期性把 central buffer 写入文件，配套字段：`file_write_period_ms` 控制写文件周期（有效最小值 100 ms），`max_file_size_bytes` 达到上限时会停止 tracing（即使 `duration_ms` 未到）。这套字段生成一个持续增长的文件，不提供自动轮转。需要多个独立文件时改用一组有时长上限的连续会话或触发式采集。另外 `flush_period_ms` 管的是 producer 提交 shared memory 数据的节奏，与写文件周期是两件事。

`duration_ms` 默认不计入设备休眠时段，跨休眠的长 trace 实际墙上时间会更长（Android 17 提供 `prefer_suspend_clock_for_duration` 把休眠计入，AAOS13 无需关注此差异时按默认语义即可）。buffer 容量应按峰值事件速率估算，先抓短 trace 查 `stats` 再调整，而不是背固定数值。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q7 -->

**Q7: [learning] 常见 data source 各有哪些版本与权限门槛？user build 上为什么有些能力抓不到？**

门槛分两层：平台版本决定 data source 是否存在，目标进程资格决定 profiling 类数据能否采集。常规系统追踪（ftrace/atrace 的调度、gfx、view、input 等）不要求 App 声明任何属性，profiling 类数据则通常要求目标 App 为 `profileable` 或 `debuggable`。

常见能力的前提（材料按 Android 17 生态核对，AAOS13 树可佐证其中平台侧进程与数据源的存在）：

1. **ftrace + atrace**：Android 9+ 平台具备，常规采集无 App gate。
2. **FrameTimeline**：Android 12+。AAOS13 的 `FrameTimeline.h` 中核对到数据源名 `android.surfaceflinger.frametimeline`。
3. **Native heap sampling（heapprofd）**：Android 10+，目标 App 需 `profileable`/`debuggable`。
4. **ART 对象分配采样**：Android 12+，在 heapprofd 配置中加 `heaps: "com.android.art"`，门槛同上。
5. **Java heap dump（retained graph）**：Android 11+，门槛同上。
6. `linux.perf` 调用栈采样：Android 12+ 平台具备（AAOS13 sepolicy 已有 `traced_perf` 域），门槛同上。
7. **功耗 rail**：Android 10+ 且设备实现了对应 HAL，机型能力决定有无数据。
8. **logcat in trace**：`android.log` 从 logd 读取日志，Perfetto UI 可把它们按时间放到同一 trace 的摘要轨道和消息表中，便于对齐事件与系统日志。Trace Processor 也提供 `android_logs` 表。官方标注该 data source 仅支持 userdebug build，普通 user build 不应默认视为可用，过滤器与采集到的 log buffer 还会限制可见日志范围。

atrace category 不是事件的别名，而是一组采集开关：`view`、`wm`、`am` 等主要控制用户空间的 `ATRACE_TAG_*` 位。`sched`、`freq`、`idle`、`binder_driver` 主要启用内核 tracepoint（AAOS13 的 `frameworks/native/cmds/atrace/atrace.cpp` 核对了这张 category 表）。一个版本差异值得记住：AAOS13 的 category 表里还有 `binder_lock`（Binder 全局锁 trace），材料按 Android 17 核对时该全局锁事件已不在追踪头文件中。AOSP category 存在不保证厂商内核提供其依赖的每个事件，以 `adb shell atrace --list_categories` 与设备的 `available_events` 为准。

userdebug/eng 调试镜像可以把 profiling 扩大到更多系统进程。遇到空结果时先按这张清单核对资格与配置，而不是先怀疑查询写错。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q8 -->

**Q8: [learning] Android 13 的 android.os.Trace 公开 API 有哪些？同步区间、异步区间和 Counter 怎样正确使用？**

公开 API 只有 6 个方法，AAOS13 的 `frameworks/base/core/api/current.txt` 核对了这一公开面：

1. **同步区间：**`beginSection(String)` / `endSection()`，API 18 引入。
2. **异步区间：**`beginAsyncSection(String, int)` / `endAsyncSection(String, int)`，API 29 引入。
3. **数值与状态：**`setCounter(String, long)` 和 `isEnabled()`，API 29 引入。

把异步与 Counter 写成 API 18 能力会让低版本应用在验证或运行时失败。

使用约束：同步区间必须在同一线程按栈结构嵌套，`endSection()` 结束当前线程最近未闭合的 section，异常路径要用 `finally` 保证闭合。异步区间可跨线程、不要求嵌套，但 begin/end 必须用相同名称与相同 `int` cookie 配对，时间重叠的同名任务必须用不同 cookie。`setCounter` 每次写入一个绝对值样本，不要用大量零时长区间模拟计数器。名称上限是 127 个 UTF-16 code unit（AAOS13 `Trace.java` 的 `MAX_SECTION_NAME_LEN = 127`，一个补充平面字符占两个单位），`|`、换行与空字符由底层替换为空格。超长名称抛 `IllegalArgumentException`。名称宜用稳定操作名，动态 ID 放进 cookie 或 Counter，避免产生大量难以聚合的 slice 名称。抓取配置还要把包名放进 `atrace_apps`，否则 App 的 `ATRACE_TAG_APP`（值为 `1 << 12`，AAOS13 `cutils/trace.h` 核对）事件不会进入这次 system trace。`isEnabled()` 只适合控制观测开销（如懒构造格式化字符串），不能参与鉴权或业务分支。

带 `traceTag` 参数的 `traceBegin`、`asyncTraceForTrackBegin/End`、`instant` 等重载是 `@hide`/`@SystemApi`，不属于普通应用 SDK（AAOS13 源码核对）。NDK 侧 `<android/trace.h>` 的同步 API 自 API 23 起可用，异步与 Counter 自 API 29 起（AAOS13 头文件注释核对）。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q9 -->

**Q9: [learning] 在 Android 13 上，Trace.beginSection() 的事件实际走哪条路径？“每个埋点都双写 ATrace 和 Perfetto”的说法对吗？**

AAOS13 上 Java Trace 走单一 libcutils 路径：JNI（`android_os_Trace.cpp`）把各 API 直接转发给 libcutils 的 `atrace_begin/end/async_begin/async_end/instant` 等函数（本地源码核对），经典 `ATRACE_*` 实现在 `trace-dev.cpp` 中打开 `/sys/kernel/tracing/trace_marker`（失败回退 `/sys/kernel/debug/tracing/`），写文本 marker 进 ftrace 的 print 事件，再由 Perfetto 解析成 slice 或 counter。

marker 编码与刷新机制（AAOS13 源码核对）：

1. 同步区间 `B|<pid>|<name>` / `E|<pid>`。异步区间 `S|...|<cookie>` / `F|...|<cookie>`。Counter `C|...|<value>`。即时事件 `I|...`。带 track 的私有 API 用 `G`/`H`/`N` 前缀。
2. 单条消息缓冲上限 1024 字节（`ATRACE_MESSAGE_LENGTH`）。
3. tag 启用状态来自 `debug.atrace.tags.enableflags` 属性，代码通过属性 serial 变化检测并刷新。应用事件由 `debug.atrace.app_number` / `debug.atrace.app_N` 选择。

“双写”属于后续版本行为：Android 15 起 Java Trace 才接入 `tracing_perfetto` 按 category 状态选择 backend，Android 17 再补 `debug.atrace.prefer_sdk` 的并发会话仲裁（材料口径）。AAOS13 的 `frameworks/native/libs/` 下没有 `tracing_perfetto` 库，`Trace.java` 的 `setAppTracingAllowed()` 注释也写明自 Android S 起是 no-op——在 A13 语境下讨论双写会错误估计开销并预期不存在的重复事件。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q10 -->

**Q10: [learning] 调大 TraceConfig.buffers.size_kb 为什么不一定解决丢包？stats 表应该怎么查、哪些项容易漏？**

因为丢包可能发生在三层 buffer 的任何一层，`buffers.size_kb` 只作用于第三层：内核 per-CPU ftrace buffer（由 `ftrace_config.buffer_size_kb` 控制且单位是每 CPU）、Producer 与 service 之间的 shared memory、以及 `traced` 的 central buffer。只调大 central buffer 不解决 ftrace overrun，也不解决 producer 突发写满 shared memory。

诊断入口是 `stats` 表，基础查询列出非零的数据丢失与错误：

```sql
SELECT name, idx, severity, source, value
FROM stats
WHERE severity IN ('data_loss', 'error') AND value != 0
ORDER BY severity, name, idx;
```

`idx` 是 buffer 或 CPU 下标，`source` 区分问题来自 trace 自带统计（`trace`）还是导入分析阶段（`analysis`）。还要检查两个容易漏掉的现象：

1. **统计级别不一致：**`traced_buf_chunks_overwritten`、`traced_buf_chunks_discarded` 与 `ftrace_cpu_overrun_delta` 在 v54 时代标为 `info`，只筛 `data_loss` 会漏掉 central buffer 覆盖与 ftrace overrun，应按名称单查。
2. **解释数据丢失：**环形覆盖可能让 interned string 或进程映射丢失，后续 sequence 因缺少解释条件而无法进入分析表，对应 `traced_buf_incremental_sequences_dropped`。缓解方式是对声明支持的数据源配置 `incremental_state_config.clear_period_ms`，或把低频解释性数据源放进独立 `target_buffer`。

有丢失后能否继续分析取决于损失所在的 CPU、buffer、时段是否在结论路径上。重采成本低时先修配置重采。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q11 -->

## 第二章 查询、指标与符号

**Q11: [learning] 大 trace 怎样可靠解析并保持查询结果可复现？**

先在采集端控制数据量（缩短窗口、减少无关数据源），再用本机原生 Trace Processor 承载解析：Perfetto UI 默认在浏览器内用 WebAssembly 引擎解析，官方文档给出的典型站点内存上限约 2 GB（指运行时内存，不是文件大小）。执行 `./trace_processor server http trace.pftrace`（默认监听 `127.0.0.1:9001`）后 UI 可探测并改用本机后端——它解除浏览器内存限制，但不降低 Trace Processor 自身的完整解析内存需求。

其他手段按需求选择：

1. **不需要通用 ftrace 原始表：**用 `--no-ftrace-raw` 降低内存。
2. **需要其他输出格式：**`traceconv` 可转文本或 JSON，但结果通常更大，也不是无损往返。
3. **需要批量查询：**`BatchTraceProcessor` 为每份 trace 启动独立实例；官方粗算内存约 `2 × 平均文件大小 × Trace 数量`，批大小按主机内存实测。版本固定是复现的硬前提：Trace Processor 的表、标准库模块和查询行为随版本演进，`pip install perfetto` 的包会绑定对应二进制版本，生产流水线应在依赖锁文件固定包版本或用 `bin_path` 指向受审核的二进制并记录校验和。`fetch_latest_trace_processor` 会让同一脚本在不同日期下载不同二进制，产生版本漂移。trace 含进程名、线程名与业务标识，`server http` 只应监听回环地址，公开 URL/外发前先脱敏。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q12 -->

**Q12: [learning] 某条轨道没有数据时，按什么顺序排查最快？**

按数据实际经过的路径把问题分成四类，逐层确认：

1. **事件不存在**：在目标设备的 `available_events` 中确认事件已注册（GKI、厂商配置与驱动实现都会改变可用集合）。
2. **配置未启用**：核对配置使用正确的 `group/event`、atrace category 与 `atrace_apps` 包名，再查 trace 的 `unknown_ftrace_events`、`failed_ftrace_events` 与 atrace 错误（事件名未知/启用失败）。
3. **采集途中丢失**：用 `ftrace_event` 原始表确认事件是否进入 trace，再按 `stats` 的三层统计定位丢失层（ftrace per-CPU、shared memory、central buffer）。
4. **解析未派生**：有些事件只有原始表没有领域表，确认是否缺少专用解析器或应改查 `ftrace_event` + `args`。

两个版本相关点：AAOS13 的 Java Trace 经 libcutils 写入 trace_marker，Android 15+ 才有 TrackEvent 路径可选。用户空间埋点不可见时先查包名是否进了 `atrace_apps`、事件是否落在采集窗口内。定位后一次只改一个采集变量，并用同一复现验证。文件成功生成只证明会话结束并拿到输出，不证明数据完整。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q13 -->

**Q13: [learning] slice.dur、thread_dur 与 Self Duration 三种时间分别是什么？为什么 NULL 不能按 0 处理？**

三种时长量的是不同对象：

1. `slice.dur`：slice 起点到终点的墙上时长，线程在这段时间可能运行、等待 CPU、休眠或阻塞。
2. `thread_dur`：slice 消耗的线程时间。只有 Track Event 开启线程时间采集时才填充，Android ATrace 产生的普通 slice 往往没有这个字段。
3. **Self Duration：**`slices.self_dur` 标准库计算父 slice 墙上区间扣除同栈子 slice 覆盖后的自身墙上时长，不等于函数自身的 CPU 时间，也不扣除另一条线程上的异步工作。

需要某个 slice 内的 on-CPU 时间时，把它的半开区间 `[ts, ts + dur)` 与 `thread_state.state = 'Running'` 求交。NULL 与 0 含义不同：缺失值表示没有这份数据，零表示测量结果为零——把 `thread_dur` 的 NULL 当 0 会把“无线程数据”误读成“没有消耗 CPU”。长 slice 只证明命名区间长，判定 CPU 重的依据是状态分解或线程时间，不是 slice 宽度。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q16 -->

**Q14: [learning] state track 是什么？在 Android 13 平台上能用吗，等价替代怎么做？**

state track 是 Perfetto v57.1 引入的单值状态轨道：一条轨道任一时刻至多一个当前值（无值即 idle），适合表达播放器 `Buffering → Playing → Paused` 这类单值状态机。二进制格式上体现为 `TrackEvent.Type` 增加 `TYPE_STATE = 5` 与 `StateDescriptor`，查询侧形成 `state` 表（状态列名为 `value`，持续时长 `dur` 已由分析器维护，`dur = -1` 的开放行要裁到 `trace_bounds.end_ts`，不应再用 `LEAD()` 重算）。

能否使用取决于两端版本：producer 与 Trace Processor 都具备 v57 能力才会产生和识别原生 state track。Android 17 平台内置的 Perfetto 是 v54 时代快照、枚举止于 `TYPE_COUNTER = 4`，AAOS13 平台更不可能提供（工具侧结论按材料口径，本地树无 `external/perfetto`）。等价替代按数据含义选择：

1. **有明确起止的状态：**用 slice。
2. **某时刻的状态值：**用 counter。
3. **状态转换提示：**用 instant，生产端自行保证状态合法。这些替代缺少单值约束与专用展示，SQL 与指标名应标明所用口径。若指标需要 idle 时间，注意 state 表只为有值的区间生成行，idle 要么并入观测窗口分母、要么按相邻状态行构造，报告中说明口径。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q21 -->

**Q15: [learning] Perfetto 的 Flow 能证明什么？读一个同步 Binder 调用要检查哪些环节？**

Flow 是 trace 显式记录的跨 track 关联（UI 中的箭头），只表达“数据声明两者相关”，不能自动证明同步阻塞或单一因果。Binder 分析依赖驱动 tracepoint 与 Trace Processor 解析：同步调用可关联客户端 transaction、服务端 transaction 与 reply。oneway 是单向异步调用，没有同步 reply，客户端不等待服务端完成。

读一个同步 Binder 调用按序检查：

1. 客户端 transaction slice 的墙上时长与线程状态。
2. 服务端 Binder 线程何时开始处理，transaction 到开始执行之间是否有排队时间。
3. 服务端 slice 内部是 Running、锁等待、D 状态还是再次发起 Binder。
4. reply 何时返回，客户端从唤醒到 Running 又等了多久。

嵌套 Binder、回调和线程池排队会让路径分叉，第一条箭头不能代表完整调用树。批量统计应使用 `android.binder` 标准库（工具侧能力，材料口径）而不是按名称通配 slice。FrameTimeline 也用 flow 把应用帧与 SurfaceFlinger display frame 通过 surface frame token 关联，比按时间重叠匹配可靠。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q23 -->

**Q16: [learning] Perfetto trace 里怎么找 lmkd 杀进程的证据？有哪些版本差异？**

没有名为 `android_lmk_proc_state` 或 `linux.lowmemorykiller` 的独立 data source。应组合以下证据：

1. trace 中的 lmkd 标记。
2. event log 的 kill 记录与 statsd 统计。
3. PSI 描述的内存压力环境。

AAOS13 的 `system/memory/lmkd/lmkd.cpp` 在杀进程路径上使用 `ATRACE_INT("kill_one_process", pid)` 计数器加 `ATRACE_BEGIN(desc)` / `ATRACE_END()` 区间（本地源码核对）——采集窗口覆盖 kill 且 atrace 配置放行时，trace 里可见该 counter 与 slice。

材料按 Android 17 核对的实现改为 `ATRACE_INSTANT_FOR_TRACK` instant 事件，属版本差异，读旧 trace 时按 A13 形态找 counter/切片，读新 trace 找 instant。配套证据：`LMK_KILL_OCCURRED` 统计包在 A13 源码中同样存在（材料口径：交给 statsd 与 AMS）。event log/logcat 的 kill 描述用于核对 pid、`oom_adj`、RSS 与 kill reason。

`/proc/pressure/memory` 的 `some` / `full`（some 表示至少有任务因内存压力停顿，full 表示所有非 idle 任务同时停顿）还原 kill 前的压力环境。`sched` 与进程生命周期事件确认 lmkd 何时运行、目标进程何时退出。`onTrimMemory()` 回调不能证明 lmkd 随后执行了 kill。分析低内存与卡顿的因果时先确认压力、回收、GC、调度的先后顺序。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q24 -->

**Q17: [learning] SPAN_JOIN 的输入要满足什么条件？违反约束会怎样？各变体怎么选？**

`SPAN_JOIN` 计算两组时间区间的交集，输入要求：两侧都有 `ts` 且至少一侧有 `dur`（做区间分析应两侧都显式提供）。区间为半开形式 `[ts, ts + dur)`。`dur > 0`，`dur = -1` 的开放区间先裁到查询窗口或 `trace_end()`。分区列必须是整数且两侧表达同一实体（`utid` 对 `utid`、`ucpu` 对 `ucpu`），`PARTITIONED` 两侧列名相同，也可以只给一侧分区。

最关键的约束：同一输入表在同一分区内区间互不重叠——算子按分区与 `ts` 推进游标，不做重叠检查，违反时静默产生错误行而不是报错。普通业务 slice 带父子嵌套，直接按 `utid` 送入会重复计算父子层。输入前用“前序最大结束时间”的窗口函数检查重叠，或用 `intervals.overlap` 模块的 `interval_merge_overlapping_partitioned!` 宏把相交区间合并成不重叠覆盖集（合并后丢失原始 `slice.id`，只适合统计覆盖时长）。counter 表是离散采样点不是区间，先按 `track_id` 分区用 `LEAD()` 补出前向区间（标准库 `linux.cpu.frequency` 已把 `cpufreq` 封装成 `cpu_frequency_counters`，优先用它）。

按输入区间与输出要求选算子：

1. **两侧同分区内互不重叠，只需交集：**用 `SPAN_JOIN`。
2. **需保留未匹配时间：**用 `SPAN_LEFT_JOIN` 保留一侧，或用 `SPAN_OUTER_JOIN` 保留两侧；它们用影子时间段补空档。
3. **输入有父子嵌套或必须保留事件身份：**改用普通区间条件或 `intervals.intersect`，不要让互相重叠的原始 slice 直接进入 `SPAN_JOIN`。

空分区表参与 `SPAN_OUTER_JOIN` 或作为 `SPAN_LEFT_JOIN` 右表时，即使另一侧非空也可能不输出行，自动化查询要覆盖空表测试。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q25 -->

**Q18: [learning] 自定义指标应该选标准库、Trace Summarization 还是 v1 指标？**

按依赖与复用成本选择：

1. **已有标准库模块：**先用 `INCLUDE PERFETTO MODULE`，确认模块语义与版本边界。
2. **新的长期指标：**用 Trace Summarization，在规格里声明维度、数值列、单位与极性，输出统一的 `TraceSummary` protobuf；标准库缺口可通过自定义 SQL 包和 `--add-sql-package` 注册。
3. **存量 v1 指标：**只有读取服务仍依赖 `TraceMetrics` 时继续维护；Android 17 标签与 v57.2 帮助已将其标为软弃用，接口继续工作但不新增功能。

v1 指标的约定（维护存量时需要）：同目录同名的一对 `.sql` 与 `.proto` 文件，proto 用 `extend TraceMetrics` 挂自定义消息，字段号使用本地保留的 450–500 区间且团队内登记。输出视图必须命名为 `{扩展字段名}_output`。计数器还原出的区间数据求平均时用 `DURATION_WEIGHTED_MEAN`（按样本覆盖时长加权），普通算术平均会让只持续 1 秒的样本与持续 9 秒的样本同权重。另注意两套“宏”不是一回事：SQL 侧的 `CREATE PERFETTO MACRO` 在查询执行前展开表/表达式片段（调用以 `!` 结尾），UI 侧的命令宏是 `Settings > Macros` 里的 JSON 命令序列。指标规格应同时记录依赖的数据源、适用版本、单位、方向与空值含义。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q26 -->

**Q19: [learning] Perfetto 指标进入 CI 前，怎样区分空值、零值与不可比样本？**

空表不等于性能为零。空结果应先查数据链上的缺口：

1. 采集配置未启用指标依赖的数据源，或目标进程未进入 `atrace_apps`。
2. trace 在目标事件发生前结束，或 `stats` 已记录丢包、截断。
3. 工具版本缺少规格引用的标准库模块。
4. 进程名、包名与查询条件不一致。CI 不能把空结果自动转成数值零：空值表示没有足够证据，零表示证据完整且测得为零——缺失值、零值与查询错误要分开存储，异常时保留原始 trace 与配置。

进 CI 后增加两层约束：

1. **可比性：**固定平台版本、设备与刷新率、场景脚本、采集配置和 Trace Processor 版本，再把 P50/P95/P99 与样本量一起解读；最大值对单次抖动敏感，不宜单独做门禁。
2. **阈值：**用固定设备、固定构建下未改码重复运行的噪声分布定门禁；“变慢 10%”或固定毫秒数没有跨场景通用性。凡是缺少 FrameTimeline、Binder、sched 等关键数据的结论都应降级为“不完整”并给出补采配置，而不是挑一个能算的数替代。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q27 -->

**Q20: [learning] 把 Perfetto 查询放进 CI 门禁时，怎么避免诊断配置污染测量？埋点开销怎么治理？**

把“测量”与“诊断”分成两层：门禁数值以 Macrobenchmark 输出的 Benchmark JSON 为准，Perfetto SQL 或 Trace Summarization 只生成诊断指标并保留异常样本的原始 trace。超阈值后用同一提交、更详细的诊断配置复测，但诊断结果不替换门禁样本。每次采集配置变更都重建基线，避免把工具开销变化记成产品性能变化。诊断配置会增加 ftrace 事件、堆采样与埋点频率，观测本身改变被测系统（probe effect），对小于几毫秒的阶段，插桩与调度抖动可能接近差异量级，需要 A/B 对照（不采集/最小配置/候选配置三组）与足够样本。

埋点治理按记录内容和开销分开：

1. **名称：**用稳定、低基数的操作名，动态标识放 cookie、counter 或受控字段。
2. **敏感数据：**账号、URL、文件路径、token 不进 trace。
3. **事件量：**高频循环先估算事件速率，再决定采样或缩小范围。开销没有跨设备固定值：官方经验值约为每个区间 5 μs（启用态 ATrace 单事件量级 1–10 μs，材料口径），trace 关闭时走快速检查但不是零开销，应目标设备实测。发布包不要用 `-assumenosideeffects class android.os.Trace` 全局清除——该 R8 规则假定方法无副作用，会删除应用与依赖库的所有调用点并让诊断能力随构建配置漂移。更可控的做法是包装自己的可选埋点，用构建期常量（如 `BuildConfig.ENABLE_APP_TRACE`）让 R8 只移除不可达分支。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q34 -->

**Q21: [learning] 为什么启动时间不要用 “bindApplication 到第一个 doFrame” 手工拼 slice？标准库提供了什么？**

手工拼接会漏掉 `system_server` 发起阶段、RenderThread 渲染、可见帧判定与温/热启动分支，而且起止 slice 名称随版本漂移。标准库提供两层可复核结果：

1. **启动实例：**`android.startup.startups` 输出 `android_startups` 与 `android_startup_processes`，保留平台识别的 `cold`/`warm`/`hot` 分类；分类取决于进程与 Activity 状态，不能按耗时长短命名。
2. **显示阶段：**`android.startup.time_to_display` 关联首帧与 `reportFullyDrawn()`，给出 TTID（首次显示耗时）与 TTFD（完全显示耗时）。TTFD 依赖应用调用 `reportFullyDrawn()`，空值不能当零毫秒。

两个使用边界：进程在启动期间死亡重建时，一个 `startup_id` 可能关联多个 `upid`，TTID/TTFD 仍是该启动实例的一组时间。`android.startup.startup_breakdowns` 会把主线程 slice 与 `thread_state` 裁成互斥区间并生成 `reason`，但 reason 是标准库的派生分类、不是设备直接记录的原始事件，适合筛选候选原因，仍要用原始时间线与源码确认。模块源码建议采集 Binder、ART、`am`、`view` 事件，缺少时分类变粗。统计启动区间内的 Binder 事务时，要同时满足 `upid` 匹配与时间相交，且各事务可能互相重叠——`SUM(client_dur)` 是时长之和，不是启动区间中的独占时间。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q1 -->

**Q22: [learning] 用 Perfetto 分析卡顿时，原生 system trace、pprof、Simpleperf protobuf 与 linux.perf 四种输入在 Trace Processor 中各落在哪些表，能各自证明什么？**

四种入口写入不同的表，SQL 不能混用同一套表名。只有同一次联合录制，调用栈采样才能与帧、调度、Binder 共用一条时间轴。按材料核对的 Android 17 Trace Processor 口径（工具链不在本地 AAOS13 树）：

1. **原生 system trace**：写 `slice`、`sched`、`thread_state`、FrameTimeline 与计数器，有事件时间、时长和线程状态。未启用调用栈采样时给不出函数热点。
2. **pprof**：写聚合表（`__intrinsic_aggregate_profile` 等，`__intrinsic_` 前缀是内部表名，不当跨版本稳定接口），只有调用树与每条栈的聚合值，没有逐样本时间轴，不能把一条调用栈放回某个具体帧。
3. **Simpleperf protobuf**：写 `cpu_profile_stack_sample`，样本带时间戳、线程与调用栈。导入器忽略上下文切换记录，文件里没有 Running、Runnable 或休眠证据。
4. **linux.perf**：写 `perf_sample`，可与 ftrace、FrameTimeline 联合录制在同一 trace 时钟下。采样命中数不能换算成单次函数耗时。

诊断分工：FrameTimeline、`slice` 与 `thread_state` 界定异常区间，区间内的 `perf_sample` 回答正在消耗 CPU 的调用路径。聚合 profile 适合快速找热点，但仍需调度数据确认目标线程得到多少 CPU、是否被抢占。全局火焰图不能代替帧级因果链。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q2 -->

**Q23: [learning] 用 Simpleperf 生成 Perfetto 可导入的 protobuf 时，为什么漏掉 --show-callchain 之后火焰图只剩叶节点？**

因为 `report-sample` 在未指定 `--show-callchain` 时会把调用链地址数组裁成一个元素，导入后每个样本只剩一帧栈，火焰图宽度全部堆在叶节点上（按材料核对的 Android 17 `cmd_report_sample.cpp` 口径转写，simpleperf 源码不在本地树）。完整数据流三步：`app_profiler.py` 在设备上录制二进制采样文件 `perf.data`，`report-sample --protobuf` 把它转成 Perfetto 可识别的 protobuf，Trace Processor 导入为 `cpu_profile_stack_sample`。

导出时要让录制、调用链转换和符号还原使用匹配的参数：

1. `-g`：录制时采集调用链；省略后导出阶段没有完整链可供恢复。
2. `--show-callchain`：导出完整调用链；省略时 `report-sample` 会裁成一个元素，火焰图只剩叶节点。
3. `--symdir`：指定递归搜索带符号文件的目录；目录缺少匹配文件时不能完成对应符号化。
4. `--proguard-mapping-file`：R8 混淆应用需提供该 APK 同一次构建生成的映射文件；映射不匹配会导致反混淆结果不可信。

导入检查可以先按进程与线程统计样本覆盖：

```sql
SELECT thread.name AS thread_name, COUNT(*) AS sample_count,
       MIN(sample.ts) AS first_ts, MAX(sample.ts) AS last_ts
FROM cpu_profile_stack_sample AS sample
JOIN thread USING (utid)
GROUP BY thread.utid ORDER BY sample_count DESC;
```

结果能暴露包名选错、目标线程没被采到或录制区间过短。样本数是采样命中计数，不能解释成函数执行毫秒数。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q3 -->

**Q24: [learning] 为什么“trace 文件能否被新版 Perfetto 打开”和“设备能否录到 linux.perf”是两条独立版本线？Android 13 设备怎么录 CPU 采样？**

主机分析端与设备采集端的版本各自演进：Trace Processor 的格式支持（pprof 导入、TrackEvent 附栈等 v53/v54 能力）随新版升级，新 UI 能解析旧 trace。而 `linux.perf` 采集依赖设备侧 traced 与内核 perf 事件支持，按材料口径，Perfetto 官方采集文档把 Android 设备下限标为 Android 15，量产 `user` 构建还要求目标应用声明 `profileable` 或 `debuggable`。Android 13 设备的 traced 没有该数据源，CPU 采样走 Simpleperf protobuf 导入路径（Android 10–17 适用），只在主机端用新版 Trace Processor 打开。

下面的最小配置以 `com.example.app` 为目标，采集 10 秒的 CPU 调用栈样本，并同时记录调度事件和进程名。字段口径依据 Perfetto 官方 [TraceConfig proto 文档](https://perfetto.dev/docs/reference/trace-config-proto) 与 [Linux tracing cookbook](https://perfetto.dev/docs/getting-started/linux-cookbook)。它需要支持 `linux.perf` 的设备和相应采集权限，不应假定普通 user build 可原样运行：

1. `kernel_frames: true`：需要 `traced_perf` 以 root 运行，或手动放开 `kptr_restrict`；Android debug build 通常由平台处理这一权限。
2. Android 的 `linux.process_stats` 全进程扫描读取 `/proc` 进程文件：采集进程需具备相应读取权限并通过 `PTRACE_MODE_READ` 检查；procfs 的 `hidepid` 也可能限制访问。官方建议相关采集进程以 root 运行，具体可用方式依设备而定。

```text
duration_ms: 10000
buffers { size_kb: 40960 fill_policy: DISCARD }
data_sources {
  config {
    name: "linux.perf"
    perf_event_config {
      timebase {
        counter: SW_CPU_CLOCK
        frequency: 100
        timestamp_clock: PERF_CLOCK_MONOTONIC
      }
      callstack_sampling {
        scope { target_cmdline: "com.example.app" }
        kernel_frames: true
      }
    }
  }
}
data_sources {
  config {
    name: "linux.ftrace"
    ftrace_config {
      ftrace_events: "sched/sched_switch"
      ftrace_events: "sched/sched_waking"
    }
  }
}
data_sources {
  config {
    name: "linux.process_stats"
    process_stats_config { scan_all_processes_on_start: true }
  }
}
```

三个数据源各自提供不同证据：

1. `linux.perf` 提供函数调用栈。
2. `linux.ftrace` 提供调度状态变化。
3. `linux.process_stats` 在 trace 开始时扫描进程并提供进程/线程名称上下文。

三者数据互补，不能从采样栈单独推导 Running、Runnable 或休眠时间。

配置值及省略后果如下：

1. `duration_ms: 10000`：将采集限制为 10 秒，便于复现并控制开销；省略时 TraceConfig 不设定时长，由采集入口/调用方决定何时停止。
2. `size_kb: 40960`：分配 40 MiB trace buffer。官方 proto 未给 `size_kb` 的省略值作固定容量承诺，配置时应显式设定；不要把缺省容量当成本例大小。
3. `fill_policy: DISCARD`：缓冲区写满并遇到未读数据时停止接收新 packet，保留已有数据。省略该字段时默认使用 `RING_BUFFER`；writer 快于 reader（或停止采集后才读取）时，新 packet 会覆盖旧 packet。显式选 `DISCARD` 是为了本例保留采集窗口开头的样本。
4. `name: "linux.perf"`：选择 Linux perf 数据源；未配置此数据源就不会有 perf 样本。
5. `counter: SW_CPU_CLOCK`：以软件 CPU 时钟为 timebase，Perfetto 文档用它作为周期性采样计时事件。显式选择可让配置意图明确。不设置 counter 的结果未由该文档承诺，需按目标版本 schema/producer 核对。
6. `frequency: 100`：请求每 CPU 每秒约 100 次采样，符合官方 cookbook 示例。内核可动态调整频率，也可能限频，因此它不是实际采样率。省略 frequency 后是否由其他 timebase 字段决定，取决于配置内容；单独省略时没有文档承诺的固定采样率。
7. `timestamp_clock: PERF_CLOCK_MONOTONIC`：显式选用单调时钟，便于与 trace 的调度时间域关联。省略时官方 proto 指定由实现选择；合并/比较数据源前应核验 trace clock metadata 与转换快照。
8. `callstack_sampling`：开启用户态调用栈展开；省略整个消息时只记录事件计数，不产生调用栈样本。若消息存在而 `user_frames` 未设置，官方 proto 说明默认包含用户态展开（DWARF）。
9. `scope.target_cmdline`：仅保留 `/proc/<pid>/cmdline` 匹配 `com.example.app` 的进程样本。省略 scope 会保留全部进程，unwinder 负担可能升高并丢样。
10. `kernel_frames: true`：将内核栈帧加入样本，以调查 CPU 热点是否进入内核。省略时 proto bool 默认 false，不采内核帧。需要 `traced_perf` 以 root 运行，或手动放开 `kptr_restrict`。Android debug build 通常由平台处理这一权限，实际行为仍需按设备核对。
11. `sched_switch`、`sched_waking`：记录线程切换与唤醒事件，用于区分线程何时运行、何时被唤醒；省略 `linux.ftrace` 数据源不会有这些调度事件。
12. `scan_all_processes_on_start: true`：在采集开始时扫描所有进程，补充名称和分组上下文。省略/false 时不做启动全量扫描，但 ftrace 看到线程时仍可触发进程信息补采。访问 `/proc` 仍受采集进程权限、`PTRACE_MODE_READ` 和 procfs `hidepid` 限制。没有权限时应关闭启动全量扫描，并接受进程上下文可能不完整。全量扫描会增加开始时的采集工作。

`target_cmdline` 是进程筛选条件，不是 Linux perf 的安全访问授权。采样频率、CPU 数、Java/JIT 展开与内核帧都会影响开销，必须随结果记录。

按配置验证采集结果：

1. 检查 trace metadata 中的采集时长和时钟信息，确认窗口覆盖目标操作，且时间戳可与同 trace 的其他轨道对齐。
2. 查询 `perf_sample`，按线程统计样本数并查看首末时间；目标应用完全没有样本时，检查包名匹配、应用是否运行、设备是否支持该数据源及权限。
3. 查看 `unwind_error` 与 `stats` 中名称匹配 `perf_*` 的非零错误项，区分未展开栈、采集失败与真实的零样本线程。
4. 将样本数理解为采样命中，不换算成函数执行毫秒；需要调度状态时与同 trace 的调度事件交叉验证。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q5 -->

**Q25: [learning] 录好的 trace 里函数名是地址或混淆名，怎么补 native 符号与 R8 映射？**

可读函数名依赖采集产物与构建产物匹配：native 栈需要正确的 ELF、Build ID 和展开信息。Java/Kotlin 混淆栈需要与被测 APK 同一次构建生成的 `mapping.txt`。路径里有同名 `.so` 但 Build ID 不匹配时，不能用它证明线上地址对应某个函数。内联函数会让一个机器码地址对应多层源码调用关系，v53 起 UI 能标出 inline frame，分析应保留这些层级。缺少 DWARF 内联记录时，“火焰图里没有某函数名”推不出“该函数未执行”。

对已录好的原生 trace，按材料核对的 Android 17 流程有两条：`PERFETTO_BINARY_PATH` 指向系统或应用的 ELF 符号目录；未设置或目录不含匹配 Build ID 时不能完成对应符号化。

```bash
PERFETTO_BINARY_PATH="$ANDROID_PRODUCT_OUT/symbols" \
traceconv symbolize raw-trace.perfetto-trace > symbols.pb
PERFETTO_PROGUARD_MAP="com.android.settings=$R8_MAPPING_FILE" \
traceconv deobfuscate raw-trace.perfetto-trace > deobfuscation.pb
cat raw-trace.perfetto-trace symbols.pb deobfuscation.pb > enriched-trace.perfetto-trace
```

`symbols.pb` 与 `deobfuscation.pb` 是额外的 TracePacket 流，拼接后才得到可直接打开的 trace。`PERFETTO_PROGUARD_MAP` 格式固定为 `包名=映射文件`，多个包用冒号分隔，`R8_MAPPING_FILE` 必须来自被测 APK 的同一次构建。另一种交付方式 `traceconv bundle` 输出 TAR 归档（内含 `trace.perfetto`）：Android 17 固定源码中的 bundle 选项没有 `--proguard-map`，映射仍走环境变量。当前 v57.2 已支持可重复传入的 `--proguard-map` 并成为官方推荐，手工拼接方式主要用于兼容旧流水线（版本口径按材料转写）。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q7 -->

**Q26: [learning] Agent 写 Perfetto SQL 之前必须固定什么？哪些口径错误会让语法正确的查询给出误导结果？**

先固定执行环境再写查询：保存 `trace_processor --version` 输出与二进制来源，对实际二进制检查表和列，不凭记忆编造字段。三类入口要分清：`slice`、`thread_state`、`thread`、`process` 等基础表由 Trace Processor 预置。`android.startup.startups`、`android.frames.timeline`、`android.binder`、`slices.time_in_state` 等标准库模块要用 `INCLUDE PERFETTO MODULE` 加载。同名 metric 表不能因为加载了标准库就假定存在（模块清单按材料核对的 Android 17 标签与 v57.2 转写，Perfetto 源码不在本地树）。

常见口径错误与对策：

1. **身份错配**：join 一律用 trace 内唯一的 `utid/upid`，不用会复用的 `tid/pid`。
2. **未闭合区间**：`dur = -1` 统计时用 `trace_end() - ts` 替代，否则总时长与 overlap 计算出错。
3. **窗口边界**：时间窗查询用区间相交条件，只比较起点会漏掉跨边界长 slice。
4. **名称匹配**：已知全名用 `=`。通配用 `GLOB` 并注意 `*` 与 `?` 语义，不要把 `LIKE` 的 `_` 当普通字符。
5. **区间连接**：优先用公开模块。直接 `SPAN_JOIN` 时输入区间在每个分区内不能互相重叠，分区键要匹配 CPU、线程或进程语义。
6. **私有对象**：不调用下划线开头的表、视图或宏（如标准库内部的 `_interval_intersect!`），上游内部实现变化会让模板失效。
7. **静默排除**：Android 17 的 `thread_slice_time_in_state` 只纳入 `dur > 0` 的记录，分析未闭合区间要显式处理并标注边界。

兼容性分三层评估：基础表结构层（表存在不代表 trace 有数据）、Android 标准库层（受采集字段与版本限制，FrameTimeline 从 Android 12 起可用）、厂商扩展层（显示、thermal、功耗自定义轨道按设备建词典）。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q10 -->
