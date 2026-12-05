# Perfetto 分析实战

> CPU 频率、应用埋点、帧流水线、线程状态归因与缓冲案例分析。

## 第一章 CPU 频率与应用埋点

**Q1: [learning] Perfetto 里 CPU 频率数据从哪三条采集路径来？频率轨道开头留白说明什么？**

三条路径互补（配置项按材料核对的 Android 17 Perfetto 文档口径）：

1. **事件驱动**：`linux.ftrace` 抓 `power/cpu_frequency`（频率切换时刻）、`power/cpu_frequency_limits`（policy 最小最大频率约束更新）与 `power/cpu_idle`。
2. **轮询快照**：`linux.sys_stats` 用 `cpufreq_period_ms`（正数毫秒周期）轮询 CPU 频率；省略或设为 0 时不会启用该轮询。
3. **一次性系统信息**：`linux.system_info` 在采集开始时读取可用频点。

三条路径都可能因驱动、内核配置、权限或 sysfs 导出差异而缺失，采集后先查数据完整性。轨道开头留白只说明该 CPU 在 trace 开始后没有发生频率切换、事件驱动没有记录，不能解释为 CPU 停止运行。轮询能补快照，却会漏掉采样点之间的瞬时切换，面向启动和掉帧的分析要保留事件驱动采集。

`power/cpu_frequency_limits` 值得与频率事件一起抓：它记录 `min_freq`、`max_freq` 与 policy 代表 CPU（Android 17 内核行为，材料口径。内核源码不在本地树），能区分“governor 没有请求更高频率”和“当前上限不允许再升频”两类线索，限制来源还要结合 thermal、Power HAL、节电模式与厂商代码确认。USB 边界：许多 Android 设备接入 USB 时 USB 驱动栈持有 wakelock，部分 idle state 不会出现，USB 采集的 idle 分布未必代表脱线使用（材料转写的官方文档口径）。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q11 -->

**Q2: [learning] Perfetto 的 CPU 频率轨能当硬件实测时钟读吗？文档和实现有什么出入？**

不能。`power/cpu_frequency` 记录的是 cpufreq 路径报告的一次频率切换：按材料核对的 Android 17 内核，普通切换完成后写入 `freqs->new`，快速切换路径写入驱动返回的 `freq`，这是软件可见的请求或报告值，不保证硬件在整个区间都精确运行于该频率。轮询路径的口径更有出入：Android 17 的 Perfetto 文档把轮询描述为读取 `cpuinfo_cur_freq`，但同版本 `CpuFreqInfo::ReadCpuCurrFreq()` 实现读取的是 `scaling_cur_freq`。内核文档指出 `scaling_cur_freq` 多数情况下表示 scaling driver 最近请求的 P-state，未必等于硬件瞬时频率——核对某一版本时应以该版本实现为准，并保留文档与实现的差异。

要讨论有效执行周期或能耗，需要 PMU、AMU 计数器或硬件功耗计等补充证据。`cpuinfo_cur_freq`、`cpuinfo_avg_freq` 也只有在驱动具备反馈能力且 sysfs 允许读取的设备上可用。policy、governor 与 schedutil 的机制层不在本题展开，这里只强调 trace 口径：频率轨是状态信号，不是指令执行量、瞬时硬件频率或功耗。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q12 -->

**Q3: [learning] 怎样用 SQL 把 CPU 频率还原成时间区间并与目标线程的 Running 区间求交？为什么分区键必须用 ucpu？**

原始事件是 counter 行：`counter` 连接 `cpu_counter_track`，轨道名 `cpufreq` 的值单位是 kHz，`cpuidle` 的原始值 `4294967295` 表示退出 idle。标准库把原始值转成带 `dur` 的区间：`linux.cpu.frequency` 生成 `cpu_frequency_counters`（同时提供 `ucpu` 与逻辑 `cpu`），`linux.cpu.idle` 生成 `cpu_idle_counters`（`idle = -1` 表示 active）。`dur = -1` 表示区间延续到 trace 末尾，聚合与求交时要按查询目标处理开放区间。之后用 `SPAN_JOIN` 求调度区间与频率区间的交集：

```sql
INCLUDE PERFETTO MODULE linux.cpu.frequency;

CREATE PERFETTO VIEW _running_spans AS
SELECT ts, dur, ucpu, utid FROM sched WHERE dur > 0;

CREATE PERFETTO VIEW _freq_spans AS
SELECT ts, dur, ucpu, freq FROM cpu_frequency_counters
WHERE dur > 0 AND freq IS NOT NULL;

CREATE VIRTUAL TABLE _running_freq USING SPAN_JOIN(
  _running_spans PARTITIONED ucpu, _freq_spans PARTITIONED ucpu);
```

分区键必须用 `ucpu`：`cpu` 是设备内的逻辑 CPU 编号，`ucpu` 是 Trace Processor 的可连接 CPU 标识（多机或虚拟化 trace 下仍唯一）。把 `sched.ucpu` 与 `cpu_counter_track.cpu` 直接比较会混用两个标识域。`cluster_id` 与 `capacity` 来自已采集的处理器信息，可与频点集合互相校验。目标主线程先用 `tid = pid` 定位 `utid`，之后全程用 `utid`，避开长 trace 中 tid 复用。统计结果要同时报告频率覆盖率：内连接舍弃了未知频率区间，“已知频率覆盖的 Running 时间中落在某频点的占比”不能解释成指令占比、周期占比或能耗占比。数据存在性以 SQL 为准：按材料转写的官方文档记录过缺少 idle 事件时 UI 不渲染频率轨但数据存在的显示问题。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q20 -->

**Q4: [learning] android.os.Trace/ATrace_\*、Perfetto SDK 的 track_event 与 custom data source 三层埋点怎么选？**

选择看两个维度：数据表达能力与谁控制采集，编程语言只是条件（SDK 细节按材料转写，Perfetto 源码不在本地树）：

1. **atrace 层**（`android.os.Trace`、`androidx.tracing`、NDK `ATrace_*`）：写同步 section、可跨线程的异步 section 与 counter，由系统 trace consumer 控制。适合 Java/Kotlin 页面、启动步骤与跨 Java/Native 的普通区间。官方建议平台接口已能表达所需信息时优先沿用，不需要为了工具统一而迁移现有埋点。
2. **track_event**：写 category、slice、custom track、flow、counter 与 debug annotation，in-process session 或外部 consumer 都可控制。SDK 已处理线程安全、增量状态、string interning 与 flush，Trace Processor 直接生成 `slice`、`counter`、flow 等标准表，是 SDK 的默认选择。
3. **custom data source**：仅当以下条件同时成立才用：

    1. slice、counter 与调试参数无法自然表达数据。
    2. 高频记录对每个 TracePacket 大小敏感，需要稳定的 protobuf schema。
    3. 团队愿意同步维护 Trace Processor importer、内部存储表与查询。
    4. schema 已定义字段编号、单位、枚举演进与兼容策略。

custom data source 写出的私有 protobuf 不会自动变成 PerfettoSQL 表：没有对应 schema 与 importer 的官方 Trace Processor 会跳过未知字段，原始字节还在 trace 里但 SQL 查询不到业务数据。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q21 -->

**Q5: [learning] 应用用 Perfetto SDK 起一个 in-process session，有哪些容易踩错的关键点？**

in-process backend 把 tracing service、consumer 与 producer 都放在当前进程，不连接 `/dev/socket/traced_producer`。产物只含注册到该进程内 backend 的数据源，没有 ftrace、Binder、SurfaceFlinger 或其他进程事件（SDK 细节按材料转写）。关键点按次序：

1. **初始化先于事件**：`Tracing::Initialize(args)`、`TrackEvent::Register()` 与 category 静态存储都要在第一个事件写入前完成。
2. **配置生效时点**：`StartBlocking()` 返回后配置才处于活动状态，此前执行的 `TRACE_EVENT` 不属于这次 session。
3. **输出二选一**：`Setup(config, output_fd)` 直接写入应用以私有权限打开的文件（调用方保持 fd 有效并在停止后关闭），或不传 fd 用 `ReadTraceBlocking()` 读取 consumer buffer。同一个 session 只选一种方式。
4. **收尾**：先 `TrackEvent::Flush()` 把 writer 未提交数据推给 service，再 `StopBlocking()` 结束 session。

`buffer_size_kb` 按目标设备上的事件率、最长采集时间与丢包统计确定，没有通用常量：ring buffer 写满后覆盖旧 packet，`DISCARD` 策略写满后舍弃新 packet，两者丢失的时间段不同。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q22 -->

**Q6: [learning] 应用以 system backend 充当 Perfetto producer 时，权限边界在哪里？Android 13 与 Android 17 有什么差别？**

producer 只能向设备上的 `traced` 服务提交数据。采集配置、buffer、输出文件与读取权限都归有 consumer 权限的一方管理，能连接 producer socket 不代表能启动或读取整机 trace。版本差异是关键（本地核对）：Android 13 的 `system/sepolicy/private/app.te` 用 `userdebug_or_eng(\`perfetto_producer({ appdomain })\`)` 门控——`user` 构建上普通应用进程没有 producer 权限。材料核对的 Android 17 已改为无条件 `perfetto_producer(appdomain)`。这直接影响线上方案：Android 13 user 机的 SDK system backend 埋点拿不到数据，应退回 `android.os.Trace`/`ATrace_*` 由具备权限的 consumer 采集。

应用只贡献 TrackEvent 时，初始化可设 `enable_system_consumer = false` 并在代码中不显式调用 `NewTrace(kSystemBackend)`，让 linker 从最终二进制移除未使用的 system consumer IPC 代码——该字段只帮助构建工具裁剪，不负责授权，应用代码仍不得创建 system consumer，也不调用 `ReadTraceBlocking()`。adb 或受控环境采集时，外部 TraceConfig 要显式请求 `track_event` 并在 `TrackEventConfig` 中启用目标 category。抓到 ftrace 却没有应用 slice 时，依次检查 producer 是否连接、track_event descriptor 是否上报、category 是否匹配、事件是否发生在采集窗口内。manifest 的 `profileable`/`debuggable` 影响部分平台 profiler 与 shell profiling 能力，但不会让应用获得 system trace consumer 权限。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q23 -->

**Q7: [learning] custom data source 的生命周期回调各有什么约束？停止协议为什么要异步确认？**

custom data source 继承 `perfetto::DataSource<T>`，每个活动 trace session 创建独立实例（SDK 细节按材料转写）。四个入口的约束：

1. `OnSetup`：解析本实例配置、准备有界状态。`SetupArgs::config` 只在回调期间有效，不能保存指针。
2. `OnStart`：启动子系统采样。回调可能来自 Perfetto 内部线程。
3. `Trace(lambda)`：按活动实例写 packet。没有活动实例时 lambda 不执行（计算成本高的参数应放 lambda 内），并发 session 会让同一 lambda 执行多次。
4. `OnStop`：停止采样并写收尾 packet。不应长时间阻塞 Perfetto 回调线程。

访问实例状态时用 `GetDataSourceLocked()` 取得带锁句柄，避免 session 停止与业务线程写入同时发生时访问已销毁的实例。`OnStop` 中存在异步清理时，调用 `StopArgs::HandleStopAsynchronously()` 取得 acknowledgement closure：清理线程写完末尾 packet 后，要在最后一次 `Trace()` lambda 中显式调用 `TraceContext::Flush()`，再执行该回调。整个过程必须在 consumer 配置的 stop timeout 内完成，超时后服务强制停止，之后写出的末尾数据不会进入 trace。

强类型 packet 需要扩展 TracePacket schema，完整实现至少同步维护以下部分：

1. 定义稳定的 protobuf 字段与编号。
2. 生成 pbzero 写入接口。
3. 在 Trace Processor importer 中解析并写入存储。
4. 为 schema 兼容与损坏 packet 补测试。

团队无法长期维护 Trace Processor fork 时，退回 TrackEvent 的 category、slice、counter、flow 与长度受限的 debug annotation。数据源名称用团队控制的反向域名，减少与其他 producer 的命名冲突。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q24 -->

**Q8: [learning] Perfetto SDK 的 startup tracing 与 trigger 分别解决什么问题？为什么故障后才启动 trace 看不到故障前？**

普通 session 只能记录它启动之后的事件。startup tracing 解决“启动最早期也要采到”：先让 data source 写入临时目标缓冲区，等待后续 system session 用匹配的配置接管这些数据（按材料转写的 Android 17 SDK 口径）。边界：默认超时 10 秒，超时、配置不匹配或 service 不接受 producer 提供的共享内存时 startup session 终止。只支持 system backend，in-process 场景应在目标初始化工作前创建普通 session 并等待 `StartBlocking()` 完成。只调用 `SetupStartupTracingBlocking()` 不会生成可读取的系统 trace 文件，还需要外部 consumer 在超时内提交可匹配配置。`on_setup`、`on_adopted`、`on_aborted` 回调用于记录临时数据是否被接管或等待中止。

trigger 解决“条件满足时给已配置 session 发信号”：`ActivateTriggers(triggers, ttl_ms)` 只向当前已连接或在 TTL 内完成连接的 backend 发送信号，本身不创建 session，也不能让应用读取 consumer buffer。trace 的 ring buffer、停止策略与输出文件仍由 consumer 配置，`ttl_ms` 由调用方按 producer 连接策略确定。故障前数据的正确姿势是提前运行 session 并使用 ring buffer：故障后才启动 trace 只能看到故障后的活动。进程被 LMK 或 native crash 直接终止时，尚未提交的 producer chunk 和应用私有文件都可能丢失，线上方案要单独验证异常退出路径。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q25 -->

**Q9: [learning] 应用集成了 Perfetto SDK 后，它的 TrackEvent 会自动出现在 ProfilingManager 的 system trace 结果里吗？**

不会。按材料核对的 Android 17 `Configs.java`：`ProfilingManager` 的 system trace 固定配置包含 `linux.process_stats`、`android.packages_list`、目标 App 的 atrace、`linux.ftrace` 与 `android.surfaceflinger.frametimeline`，不请求 `track_event`，也不请求应用自定义 data source——SDK system backend 的 TrackEvent 不会自动进入其结果。APM 需要 SDK 专属事件时，只能由应用管理短时 in-process session 并上传自己的文件。需要系统调度证据时走公开 profiling API 或受控 consumer，两类文件的访问权限、脱敏状态与查询 schema 分别记录。

版本边界：`ProfilingManager.requestProfiling()` 从 API 35（Android 15）可用，触发式注册 `ProfilingTrigger` 从 API 36 可用。Android 13（API 33）没有这套 API，线上采集依赖 atrace 加具备权限的 consumer。请求受系统 rate limiter 限制且不保证执行，回调成功后用 `ProfilingResult.getResultFilePath()` 取交付文件。结果经过 redaction（按规则删除或模糊敏感字段），不能把未脱敏 trace 中可见的字段当成公开 API 保证。埋点设计按“这份文件可能被上传用于诊断”评审：category 只描述技术模块，事件名固定，动态值写入有类型、有上限的参数。用户标识、订单号、完整 URL、token、地理位置与原始堆栈不得写入。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q27 -->

## 第二章 帧流水线与卡顿

**Q10: [learning] FrameTracer 的 trace 里缺少某个帧事件（如 AcquireFenceSignaled 或 RELEASE_FENCE），能说明什么、不能说明什么？**

缺事件有三种彼此独立的原因，都不能直接推断“该动作没有发生”：

1. **发射集合随版本变化**：AOSP 只在少数调用点 emit。材料核对的 Android 17 只有 DEQUEUE、QUEUE、ACQUIRE_FENCE、LATCH、FALLBACK_COMPOSITION、PRESENT_FENCE 六类，`HWC_COMPOSITION_QUEUED` 与 `RELEASE_FENCE` 没有 emit 调用。而按 AAOS13 源码核对，`BufferQueueLayer::onLayerDisplayed` 会发射 `RELEASE_FENCE`，BufferQueueLayer 还发射 `DETACH` 与 `CANCEL`——读旧 trace 不能按 Android 17 的发射集合假设。proto 枚举存在只表示协议允许写入，不代表会发射。
2. **pending fence 延迟补写**（按 AAOS13 源码核对 `FrameTracer.cpp`）：`traceFence` 遇到尚未 signal 的 fence 先存入 `pendingFences`，同一 buffer 以后再次触发 FrameTracer 调用时才补写。补写事件的 timestamp 仍用原 fence signal time，Trace Processor 按时间排序后出现在原位置。trace 结束前没有后续同 buffer 调用时，尾部 pending fence 没有机会补写。signal time 距检查时刻超过 60 秒（`kFenceSignallingDeadline`）的 pending fence 会被丢弃，防止上一次 trace 遗留的 fence 写进新采集。
3. **importer 分支**：acquire fence 在 `QUEUE` packet 被 importer 处理前已 signal 时，v57.2 importer 不创建 `GPU_` phase，避免生成起止顺序相反的区间。某帧缺 `GPU_` slice 不是数据损坏（importer 行为按材料核对的 v57.2 转写）。

另外 `QUEUE` 只表示 buffer transaction 携带的提交时间，不能当成 GPU 已完成，也不表示 SF 已采纳该 buffer。缺某一帧的 `AcquireFenceSignaled` 或 `PresentFenceSignaled` 要结合 trace 尾部、buffer 是否继续复用与采集区间判断，不能写成“fence 从未 signal”。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q28 -->

**Q11: [learning] FrameTracer 数据经 importer 生成的 APP\_、GPU\_、SF\_、Display\_ 四类 phase 各量什么？哪些误读最常见？**

查询入口是 `gpu_track` 与 `frame_slice`，筛选 `gt.scope = 'graphics_frame_event'`。`Buffer: <bufferId> <layer>` 轨道放原始事件，四类 phase 轨道由 importer 配对起止事件计算 `dur`（表关系按材料核对的 v57.2 importer 转写，Perfetto 源码不在本地树）：

```sql
SELECT fs.ts, fs.dur, gt.name AS track_name,
       fs.name, fs.frame_number, fs.layer_name
FROM gpu_track AS gt
JOIN frame_slice AS fs ON fs.track_id = gt.id
WHERE gt.scope = 'graphics_frame_event'
  AND fs.layer_name GLOB '*com.example.app*'
ORDER BY fs.ts;
```

四类 phase 的含义与误读边界：

1. **APP\_（DEQUEUE → QUEUE）**：Producer 持有 buffer 的时间，可能包含 CPU 准备、GPU 提交、主动 pacing、锁等待，不能统一命名“App 绘制耗时”，也不等于完整 `doFrame`（主线程工作可能发生在 dequeue 前）。
2. **GPU\_（QUEUE → ACQUIRE\_FENCE signal）**：对 HWUI 常反映等待 GPU 完成的时间。Camera、Video 与硬件 blitter 要按对应设备的完成信号解释，不能统一归为 GPU。
3. **SF\_（LATCH → PRESENT\_FENCE signal）**：覆盖 SF 调度、CLIENT/DEVICE 合成与显示后段的综合区间，量不出 HWC 或 RenderEngine 单独耗时。
4. **Display\_（相邻 present 间隔）**：反映帧节奏，30 fps 内容在 60 Hz 屏出现约 33.3 ms 间隔可能完全正常，且不等于 buffer 从 present 到可复用的 release latency。

常见误读还有：固定 16.5 ms 阈值在 90/120 Hz、VRR 与非整数帧节奏下误报，应与当前 expected timeline 和目标帧率比较。`dur = -1` 的未闭合 slice（如末尾的 `Display_`）不能参与均值、P95 或总时长统计。汇总查询里的 `NULL` 表示该 phase 没有闭合或未生成，不能用 `COALESCE(..., 0)` 把缺失证据改写成零耗时。同名 layer 在窗口销毁重建后 frame number 可能重新计数，长 trace 自动化要限制时间窗并保留原始 track name。

<!-- 来源：00-methods-and-tools/01-performance-workflow.md · Q39 -->

**Q12: [learning] 从 Perfetto slice 反查源码时，为什么要先确认 track 和进程？native 层的 trace 宏名怎么对应 slice 名？**

同名 slice 可以由多个模块产生：`measure` 出现在应用 UI 线程时通常指向 View traversal，出现在工具进程或厂商线程时含义完全不同。搜索源码前先记录 track 名称、进程/线程与 pid/tid、slice 完整名称、起止时间与相邻 slice、启用的数据源与 atrace 类别，以及 args、cookie、flow 等关联信息。

Java 层的对应关系：Framework 内部用 `Trace.traceBegin(tag, name)`，slice 名来自参数字符串。AAOS13 源码核对到 `Choreographer#doFrame " + vsyncId` 的拼接，trace 中应搜前缀 `Choreographer#doFrame`，不要把动态 VSync ID 写进查询。`ViewRootImpl` 的 performMeasure/performLayout/performDraw 生成 `measure`、`layout` 等子 slice。异步事件要用名称与 cookie 配对，不能按相邻关系配对。

native 层按宏的命名规则反查：`ATRACE_CALL()`/`ATRACE_NAME(x)` 的 slice 名分别取当前函数名和参数。版本差异要注意——AAOS13（Android 13）的 SurfaceFlinger 使用通用 `ATRACE_*` 宏（本地核对不存在 `common/include/common/trace.h`），Android 17 材料口径则是 `SFTRACE_*` 宏族，且 `composite()` 的 slice 名形如 `composite <vsyncId>`、`SFTRACE_NAME` 不会自动加类前缀。旧资料里的 `onMessageRefresh()`、`composeSurfaces()` 等函数名对应旧版本，不能直接套到新 trace。另外 atrace 类别只控制 atrace 事件，ftrace 调度事件、heapprofd 等数据源不受类别开关控制，预期 slice 缺失时先识别数据源类型再查配置。

<!-- 来源：03-resource-domains/05-cpu-scheduling.md · Q1 -->

**Q13: [learning] 分析 Perfetto 的 CPU 轨道前，为什么要先区分微架构、调度器 capacity、cpufreq policy 与能量模型性能域？**

四个概念回答不同问题，且经常重合却不保证一一对应：

1. **微架构：**描述同频下每周期大约完成多少工作，依据 SoC / Arm 资料。
2. **Capacity：**内核认为该 CPU 的最大相对算力与当前可用能力；`arch_scale_cpu_capacity()`、调度拓扑、温控或中断压力都会修正它。
3. **CPUFreq policy：**描述哪些 CPU 共享一套频率控制与可选频点，可从 sysfs 的 `cpufreq/policy*` 查看。
4. **能量模型性能域：**描述哪组 CPU 共享一张活跃态功耗成本表。两个 CPU 可以共享 policy 但 capacity 不同，宣传中的“中核”也不一定对应独立性能域。

CPU 编号更没有跨设备语义：CPU 7 可能是最高 capacity 的核心，也可能只是某个同构簇的成员。最高频率高也不代表 capacity 高，因为每赫兹工作量可能不同。可靠的识别路径是先读设备拓扑（各 CPU 的 `cpu_capacity`、`cpuinfo_max_freq`、policy 的 `related_cpus`），再与 Perfetto 的频率与调度轨道对照。量产设备可能隐藏这些节点，读不到时应转向设备内核配置或厂商源码，不能用最高频率替代 capacity。

内核调度机制（capacity 感知调度、EAS、EEVDF、schedutil）不在本地 AAOS13 树中（树内无 kernel 源码），本篇相关结论以材料按 Android 17 内核 android17-6.18 核对的官方调度文档为准。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q28 -->

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q29 -->

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q30 -->

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q31 -->

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q32 -->

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q35 -->

**Q14: [learning] android_jank_cuj 为什么看不到第三方 App 的 CUJ？系统 CUJ 指标的输入和第三方路径分别是什么？**

因为标准库对输入有明确过滤：CUJ 必须是 `process_track` 上持续时间大于零、名称匹配 `J<*>` 的 slice，且进程名匹配 `com.android.*` 或 `com.google.android*`（工具侧 `android.cujs.base` 的源码行为）——第三方 App 写出同名标记也不会进表。本地 AAOS13 源码可佐证系统侧的产生机制：`InteractionJankMonitor` 用 `J<%s>` 格式写 CUJ 标记，`FrameTracker` 结束时经 `Trace.traceCounter` 写出 `J<CUJ>#totalFrames`、`#missedFrames` 等计数器。

系统 CUJ 指标汇合三组独立数据：

1. **CUJ 标记：**`J<CUJ>`、`FT#begin/endVsync` 等定义名称与 vsync 边界。
2. **聚合计数器：**Java `FrameTracker` 的 `totalFrames`、`missedAppFrames`、`missedSfFrames`、`weightedAppJank`、`weightedSfJank` 等提供事后汇总。
3. **逐帧时间线：**FrameTimeline 的 expected/actual 给逐帧时序与 App/SF 分类。

使用时注意：`weighted_missed_app_frames` 等是速率（jank/s），乘 `anim_duration_ms / 1000` 才是窗口内加权总量。expected timeline 缺失时指标用 16.6 ms 回退值，不能反推设备运行在 60 Hz。HWUI 的 C++ `JankTracker`（`kMissedDeadline`、`kSlowUI` 等，经 FrameMetrics 上报）是另一套实现，数据来源不能与 Java FrameTracker 混写。

第三方 App 的可执行路径是组合：AndroidX JankStats 收集应用内帧指标、用应用命名空间（如 `myapp.cuj.feed_scroll`）的异步 section 标记交互、再在 Perfetto 中用 FrameTimeline 与 `thread_state` 做逐帧分析——采集配置需加入 `atrace_apps` 与 FrameTimeline 数据源。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q30 -->

**Q15: [learning] 统计 FrameTimeline 的 jank 时，为什么应该用 jank_tag 而不是自己解析 jank_type 字符串？Android 13 与 17 的分类有什么差别？**

`jank_type` 是 bitmask 转换出的字符串，一帧可以同时带多个原因，用字符串包含关系自行分组容易把多原因帧漏算或重算。v57.2 提供 `jank_tag` 预计算分类（`Self Jank`、`Other Jank`、`Buffer Stuffing`、`SurfaceFlinger Stuffing`、`Dropped Frame`、`Non-perceivable Jank` 等），统计优先用它，并保存原始类型与工具版本，避免把不同 Perfetto 版本生成的字段混进同一基线（表与字段按材料核对的 v57.2 转写）。分类要与 `present_type`、`on_time_finish` 联合判读：`on_time_finish = 0` 只表示工作超出 ready deadline，不能当全部 jank 的过滤条件。Buffer Stuffing 常见 `on_time_finish = 1` 与 `Late Present` 并存。Android 17 的非卡顿集合（材料口径）：Buffer Stuffing、SurfaceFlinger Stuffing、Non Animating 与三个 display 状态位都位于 non-jank bitmask，不增加 severity score，却描述高延迟或显示状态变化，报告应单独统计，不能全部并入 `No Jank`，也不能全部算进应用 jank rate。

版本差异（本地核对 Android 13 的 `JankInfo.h`）：A13 的 `JankType` 枚举到 `SurfaceFlingerStuffing`（0x100）为止，没有 Android 17 新增的 `JANK_NON_ANIMATING`、`JANK_APP_RESYNCED_JITTER`、`JANK_DISPLAY_NOT_ON`、`JANK_DISPLAY_MODE_CHANGE_IN_PROGRESS`、`JANK_DISPLAY_POWER_MODE_CHANGE_IN_PROGRESS`（2048 到 32768 五个位）。A13 还把 `PredictionState::Expired` 直接分类为 `AppDeadlineMissed`（`FrameTimeline.cpp` 本地核对），读旧 trace 的分类统计要按版本分别解释。

身份对齐规则如下：

1. `expected_frame_timeline_slice` 与 `actual_frame_timeline_slice` 是内置表，无需 INCLUDE 标准库。
2. DisplayFrame 行的 `surface_frame_token` 为 `NULL`，不要按数值 0 判断。
3. 连接同一应用的 Expected 与 Actual 时，使用同一 `upid` 下的 `surface_frame_token`。
4. 连接应用帧与 SF 显示帧时，使用 `display_frame_token`。一个 DisplayFrame 组合多条 SurfaceFrame，因此重复的 display token 是正常的多对一关系，不能去重隐藏。

<!-- 来源：01-user-experience/01-rendering-and-responsiveness.md · Q8 -->

**Q16: [learning] FrameTimeline 单帧归因应按什么顺序取证？**

从用户可见帧向上游追溯，避免把恰好重叠的 Binder、GC 或长 slice 写成根因：

1. 复现单一场景，固定刷新率与显示模式，并辨认 Producer、Surface、layer 和合成方式。
2. 在应用 Actual Timeline 选异常 SurfaceFrame，读取 surface/display token、finish、present 和 jank 字段。
3. 沿 flow 找到对应 DisplayFrame，核对 SurfaceFlinger 侧是否也超期。
4. 按 JankType 展开责任线程与子系统，在目标帧窗口内检查 Binder、调度、锁、I/O、GC、GPU queue 和 fence。
5. 检查相邻帧，判断背压或合成方式变化是否跨帧传播，再在同设备状态和脚本下复测异常类型与帧间隔分布。

时间重叠只说明相关。要归因 Binder 或 GC，还须证明它位于责任线程或依赖路径，且时长足以解释 finish/present 偏差。直接依赖证据可定责，组合证据可写高可信假设，背景负载与温度变化只应列为待验证项。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q14 -->

## 第三章 线程状态与归因

**Q17: [learning] Perfetto 的线程状态（Running/R/R+/S/D 等）从哪里来？各状态能确认什么？**

Linux 的 `TASK_RUNNING` 定义为 0，同时覆盖“正在 CPU 上执行”与“具备运行条件”两种情况，只看内核状态值区分不了 Running 与 Runnable。Perfetto 用调度事件重建时间线：`sched_switch` 把下一个线程记为 `Running`、按 `prev_state` 为被切出的线程打开后续状态区间，`sched_waking` 关闭原阻塞区间、打开 `R` 并尽量记录 `waker_utid` 与 `irq_context`。`R+` 表示这次切出带有抢占标志（内核 tracepoint 在抢占时置位并在文本输出追加 `+`），但不含抢占者身份。

状态与能直接确认的事实（材料按内核 6.18 与 Trace Processor 解码口径转写。本地学习树不含内核源码，具体状态位以设备内核为准）：

1. **Running**：该区间线程在某颗 CPU 上获得执行。
2. **R / R+**：具备运行条件未获得 CPU。`R+` 额外说明上一次切出是抢占式。
3. **S**：可中断睡眠，等待显式唤醒。
4. **D**：不可中断睡眠。
5. **T/t/X/Z 及 I/P/W/K/N 等**：停止、被跟踪、退出与特殊调度状态，遇到复合状态保留原始 `end_state` 再对照内核定义。

数据落点是两张表：`sched_slice` 从 CPU 视角记录"哪个 `utid` 在哪个 CPU 上运行多久"，`thread_state` 从线程视角记录连续状态并附带 CPU、`io_wait`、`blocked_function`、waker 等可选字段。`dur = -1` 表示区间未闭合（trace 结束或数据丢失），聚合时应排除。`utid`/`upid` 是 Trace Processor 在一份 trace 内分配的线程/进程唯一标识，用于区分被操作系统复用后的 PID/TID。UI 颜色会随主题与版本变化，结论应写状态名或 SQL 值。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q15 -->

**Q18: [learning] 线程处于 D 状态能直接判为磁盘 I/O 慢吗？io_wait 和 blocked_function 什么时候才有值？**

不能。`TASK_UNINTERRUPTIBLE` 只说明等待条件不会被普通信号打断，来源覆盖块 I/O、swap、内存回收、页迁移、驱动等待和内核同步路径。磁盘 I/O 只是常见来源之一。没有进一步证据时应写“Uninterruptible Sleep，原因未由本次 trace 识别”。

两个字段都依赖采集 `sched/sched_blocked_reason` tracepoint，解释时仍要分开：

1. `io_wait`：来自任务 `in_iowait` 记账标志。值为 1 只提高 I/O 等待的可能性，不含文件名、设备或调用方。
2. `blocked_function`：来自 `__get_wchan()` 观察到的内核睡眠位置，需内核符号解析成功，例如配置 `symbolize_ksyms: true` 且权限允许；符号受限时可能为空。归因按证据走：`io_wait = 1` 且与块设备/文件系统事件重叠，查设备与调用栈。与回收、压缩事件重叠，查 PSI 与内存压力。`blocked_function` 指向驱动或同步路径，查对应子系统源码。非 Running 状态没有“正在执行的 CPU”，`blocked_function` 为空也不能反推“没有内核阻塞”。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q17 -->

**Q19: [learning] 线程 Running 区间很长说明什么？中断处理的时间会算到谁的头上？**

Running 只表示线程占据了某个 CPU 的任务时间线，可能在用户态执行，也可能在系统调用或异常处理的内核态执行。HardIRQ 会暂停当前任务但不一定发生 `sched_switch`，中断返回路径上执行的 SoftIRQ 同样不切换任务——这些时间都计入外层线程的 Running 区间。把整段 Running 都算成应用函数时间会系统性高估应用开销。

分层验证 Running 区间：

1. 先看应用或框架 slice 能否解释这段工作。
2. 再看 `linux.perf` 或 simpleperf 样本的 `cpu_mode` 与调用栈指向用户态还是内核态。
3. 核对同一 CPU 的 IRQ/SoftIRQ 轨道（`cpu_irq`、`cpu_softirq` 类型 track）覆盖了多少。

`ksoftirqd/<cpu>` 是独立可调度线程，统计时与中断路径执行分开以免重复计算。CPU 编号、`capacity`（调度器眼中的相对计算能力，不是实时利用率）与频率解释执行环境。帧分析不要套固定阈值：60 Hz 的 16.67 ms、120 Hz 的 8.33 ms 是名义周期，单个 `doFrame` 的 Running 与它们不可直接比——帧还包含 Runnable、RenderThread、GPU 与 SurfaceFlinger 阶段，调度偏移与刷新率切换会改变 deadline。Android 12+ 应先用 FrameTimeline 的 overrun 选中错过 deadline 的帧，再回看线程状态。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q18 -->

**Q20: [learning] Runnable 区间变长就是调度器选错了吗？怎么量化“被唤醒到开始运行”的延迟？**

不是。Runnable（`R`/`R+`）只证明线程具备运行条件却未上 CPU，候选原因要按约束来源排查：

1. **竞争：**全机负载与高优先级或实时任务占用。
2. **任务属性：**调度类、nice、affinity、cpuset、uclamp 与厂商策略。
3. **可用容量：**CPU 离线、热限制或 cgroup CPU 带宽配额。
4. **唤醒放置：**调度器可能为缓存亲和暂缓迁移；普通 Linux 调度不保证严格 work-conserving。看到空闲 CPU 也不能判错——目标线程未必允许迁移到那颗核。

量化入口：由 `sched_waking` 打开的 `R` 区间时长近似“被唤醒到被调度”的延迟，`R+` 从抢占切出持续到下一次运行。工具侧 `sched.latency` 标准库的 `sched_latency_for_running_interval` 把每次 Running 关联到它之前的 Runnable 区间并给出 `waker_utid`、CPU 与优先级（材料口径，本地树无标准库源码）。`waker_process` 为空可能来自 `R+`、trace 开头、数据丢失或缺少 `sched_waking`。`irq_context = 1` 表示唤醒发生在中断环境，被中断线程不是业务唤醒源。`R+` 占比高不等于优先级设置错误——要看切出后同 CPU 上运行了什么、其调度类与优先级，以及这段等待是否越过业务 deadline。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q19 -->

**Q21: [learning] 主线程关键区间内长时间 Sleeping 怎么追？"Woken by" 是业务源头吗？**

`S` 是可中断睡眠，常见于 Looper 的 `epoll_wait()`、futex/条件变量、同步 Binder 等回复和定时器。空闲线程长期 Sleeping 是健康的；需要分析的是业务 slice 或帧窗口内的长 `S`。按因果路径追查：

1. **等待入口：**用 slice 名或采样栈确认线程在哪个 API 进入睡眠。
2. **唤醒动作：**查 `waker_utid`/`waker_id` 和唤醒时间，再以 Binder 事务、monitor 竞争、Flow 或定时器事件解释关联。
3. **唤醒后排队：**继续统计 `R → Running`，避免只把 `S` 算成等待成本。

“Woken by”只标执行唤醒动作的线程，不一定是业务源头：

1. **锁路径：**可能是释放锁的线程。
2. **Binder 回复：**可能落在驱动或服务端执行路径。
3. **中断路径：**`irq_context` 标记中断环境时，不应把被中断线程当作设备事件源头。

Trace Processor 对已在 Running/Runnable 的线程收到重复唤醒时记为 `spurious_sched_wakeup`，不改写当前状态（材料口径）。Critical path lite 可沿唤醒关系列出相关线程，但调度或唤醒事件缺失会截断链路，结论仍要回到原始状态与 slice。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q20 -->

**Q22: [learning] 为什么要把线程状态裁进业务区间统计？ANR 判定和 D 状态是什么关系？**

整条线程生命周期的状态占比会被 Looper 的正常睡眠主导，对一次掉帧或一次启动没有解释力。可靠的统计是把状态裁进边界明确的业务区间——由应用写入的自定义 trace 标记（如 `cold_start`）或 FrameTimeline 帧窗口。

做法是求半开区间交集：对每条 `thread_state` 行计算 `MIN(state_end, window_end) - MAX(state_ts, window_start)`，只累计真正重叠的片段，`dur = -1` 的未闭合区间先裁到 `trace_end()`。工具侧 `sched.time_in_state` 标准库提供 `sched_time_in_state_for_thread_in_interval(开始时间, 时长, utid)` 区间函数可直接使用（材料口径）。

输出按 state、`io_wait`、`blocked_function` 分组，再依主要状态选择证据：

1. **Running：**查调用栈与 IRQ。
2. **R：**查唤醒与调度约束。
3. **S：**查 Binder、锁与 waker。
4. **D：**查 I/O 与内核路径。结论至少包含业务区间、`utid`/`upid`、状态时长与至少一种独立旁证。另注意：D 状态本身不触发 ANR——ANR 由输入分发、广播、Service 等框架监控条件判定，D 只有在阻止受监控工作按时完成时才进入因果链，不存在“D 状态超过 N 秒就 ANR”的通用规则。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q33 -->

**Q23: [learning] Binder 客户端调用耗时长，怎么区分是服务端执行慢还是客户端在等调度？**

用 `android.binder` 标准库的两张表拆解（工具侧材料口径）。`android_binder_txns` 配对客户端事务与服务端 reply。同步与 oneway 必须按 `is_sync` 分组——异步事务没有同步等待关系，`client_dur` 语义不同，两组数不能合成一个延迟分布。`android_sync_binder_thread_state_by_txn` 已对同步事务两端区间分别做 `SPAN_JOIN`，按 `thread_state_type` 区分：`binder_txn` 是客户端区间，`binder_reply` 是服务端区间。

按事务两端的状态解读：

1. **客户端 S：**符合等待同步回复的预期。
2. **服务端 R/R+：**较长区间直接支持“服务端线程排队等 CPU”。
3. **服务端 Running：**回到该事务的 slice 子树确认具体工作。`interface`、`method_name` 依赖 AIDL/HIDL 追踪 slice，为空时事务配对仍有效——报表应保留 `<unresolved>` 行而不是过滤掉，否则最难解释的调用会从结果里消失。所谓“Binder 线程池利用率”必须同时给出容量（最大线程数）与统计窗口：只累加 Binder 线程 CPU 时间得到的是运行时间，线程池可能睡眠等待工作，也可能在处理非 Binder slice。判断是否饱和要结合服务端并发事务数、可用线程数与事务排队。

<!-- 来源：02-tracing/01-perfetto-fundamentals.md · Q36 -->

**Q24: [learning] 分析一帧“慢”，怎么把 doFrame、FrameTimeline、锁与调度证据拼起来？哪些时间不能相加？**

先定位对象再用区间求交。用 `android.frames.timeline` 的 `android_frames` 取得帧窗口、`doFrame` slice 与 UI/RenderThread 的 `utid`，`android_frames_overrun` 给出 deadline 超额（正值为超期，负值为余量）。`actual_frame_timeline_count`、`draw_frame_count` 等完整性列异常说明时间线关联失败，自动化统计要保留这些列。

然后把 `doFrame` 与该帧 UI 线程（`ui_thread_utid`）的 `thread_state` 求交集，得到 Running、Runnable、睡眠与 I/O 等待的分解。再把 `doFrame` 与 `android_monitor_contention` 求交集得到锁等待覆盖——条件是 `blocked_utid` 等于 UI 线程且两区间相交（只统计“完全包含”会漏掉两端跨界的锁等待）。只对 Running 片段关联 `sched` 与 CPU 频率，解释线程获得 CPU 后的运行环境。

三个“不能相加”的边界要分别检查：

1. **锁等待与 Running：**同一 `utid` 上两者按定义互斥，`SPAN_JOIN` 得到空集是正确结果。
2. **Binder、锁与 GC：**三类活动可能彼此重叠，覆盖时间相加不是“总阻塞时间”。
3. **锁等待与睡眠：**锁时间可能已包含在睡眠状态里，再相加会重复计时。`android_monitor_contention` 的 `waiter_count` 从 0 起编号（0 表示自己是第一个等待者），不能当作等待线程总数。结论写成“FrameTimeline 将某帧标为 App Deadline Missed，UI 线程 6.2 ms 处于 R 状态，同窗口未发现 monitor 锁竞争”这样的具体命题——数字来自具体 trace，时间相关性不写成因果关系。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q4 -->

**Q25: [learning] 火焰图里一个调度函数 cumulative 很宽而 self 很窄，说明什么？火焰图宽度能当执行时长读吗？**

不能当执行时长。火焰图横向宽度是当前所选指标的聚合值：周期性 `linux.perf` 样本常见是样本数，pprof 可能是 CPU 纳秒或分配字节，Collapsed Stack 是行尾计数。单次持续时间需要 `slice.dur`、方法跟踪或其他区间证据。两个值的含义：

1. **self**：该函数位于采样调用栈叶节点的数量或指标值，表示采样经常中断在它内部。
2. **cumulative**：该函数出现在调用路径任意层级时的累计值。

调度函数 cumulative 宽而 self 窄，说明大量热点经过它进入不同子路径。只有叶函数 self 宽才表示执行集中在该函数本身。排名受采样频率、采样时刻是否与周期性工作对齐、线程运行份额和展开质量影响，是统计证据而非精确计时。

v53 起 TrackEvent 的 slice 或 instant event 可以附带调用栈：点选单个事件时详情面板展示该事件的栈，区域选择把区间内事件栈聚合成火焰图。默认每个栈计 1，事件带 `callstack_weight` 时按权重聚合，且只统计实际带值的事件。TrackEvent 栈表达“事件记录时附带的调用关系”，`perf_sample` 表达“采样中断时 CPU 上的调用关系”，可以交叉验证但不是同一种采样来源。选区分析要同时限定时间（异常帧、启动阶段、Binder 往返）、线程（主线程、RenderThread、Binder 线程）、场景（冷热启动、首帧与滚动不混聚）与指标（样本数、CPU 时间、分配字节要写明）。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q6 -->

**Q26: [learning] Agent 辅助分析 trace 时，为什么 scratchpad 必须把“已验证事实”和“假设”分开存放？**

因为可复查性要求每条结论都能由保存的命令重新执行，而口头判断（“主线程卡在 Binder”“GPU 阻塞”）无法重放。scratchpad 是调查过程中的工作记录，文件名为 trace 文件名追加 `_analysis.md`。trace 目录只读或由外部系统管理时放入获准的工作目录，并记录 trace 散列值与权限受控存储中的文件标识。三张表各有硬约束：

1. **输入表**：trace 散列值、平台构建、目标包、问题、复现条件、采集配置、Trace Processor 与 skill、SQL 包版本。任何字段未知都显式写“未提供”，不能自行补全。
2. **已验证事实表**：证据编号、时间窗、`upid/utid`、slice/计数器/帧 token、完整 SQL、结果文件或摘要。每条记录都能由保存的命令重新执行，不写“可能是”“看起来像”。
3. **排除项表**：假设、执行过的查询、结果与排除范围。空结果只能排除“当前 trace 当前表结构下可见的证据”，不能写成机制绝对不存在。

假设放在调查计划而不放进事实表：查询证实后转成已验证事实，证伪后转成排除项，证据不足保留为待验证项并注明缺少的数据源。共享报告时保存散列值与受控文件标识即可，不把本机绝对路径、原始日志或未脱敏 SQL 结果复制到公开问题单——trace 可能含进程名、URL、日志与业务标记。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q8 -->

**Q27: [learning] 长 slice 的 dur 等于 CPU 执行时间吗？怎样用 thread_state 把可疑长 slice 的调查方向定下来？**

不等。`dur` 是 wall time（经过时间），可能覆盖 CPU 执行，也可能覆盖调度等待、Binder、锁、futex 或 I/O。判断顺序五步：

1. 定位目标 slice 的 `ts`、`dur`、线程与进程。
2. 求同一时间窗内该线程与 `thread_state` 的区间相交。
3. 按状态语义解释 `Running`、`R/R+`、`S`、`D` 并计算各状态占比。
4. 按占比最大的状态选下一组证据：CPU 查子 slice、采样栈、cpufreq 与拓扑。Runnable 查同 CPU 竞争、IRQ、实时线程与 idle。Sleeping 查事件、锁、Binder 回复与 futex。D 状态查 `io_wait`、`blocked_function`、内核线程与块设备事件。
5. 找到阻塞方后回到全局视角，检查同一用户可感知窗口中的竞争事件。

边界：函数名出现在 slice 上只说明线程处于该标记范围，不能单独证明 CPU 正在执行该函数。报告要分别给出经过时间与状态分布，状态时长之和还要与 slice 的有效经过时间核对，缺少 `sched` 数据时状态分布可能覆盖不全、应记录证据缺口。`io_wait` 与 `blocked_function` 依赖内核 `sched/sched_blocked_reason` 事件（材料按 Android 17 内核口径核对，内核不在本地树），`blocked_function` 还受 userdebug 构建与符号可用性限制。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q9 -->

**Q28: [learning] Agent 的开放性 trace 调查按哪六类方向组织？什么时候应该停止归因？**

六类方向按触发条件选入，避免无边界的全量扫描（每类都是“先查什么、再查什么、常见误判是什么”）：

1. **CPU**：主线程或 RenderThread 长耗时、Running/Runnable 占比高——先查 `thread_state`、`sched`、cpufreq，再查调度延迟、同 CPU 竞争与 IRQ。勿把 Runnable 当成 App 正在计算。
2. **Graphics**：掉帧、首帧慢——先查 FrameTimeline 与帧 token，匹配 App 与 SF 后再查 BufferQueue、fence、HWC。勿只看 App 帧不查 SF 与显示提交。
3. **I/O**：D 状态、缺页密集——先查 `blocked_function` 与缺页事件，再查页缓存、块设备与内核线程。勿仅凭 D 状态断定存储慢。
4. **IPC**：客户端等待、Binder 密集——先查 `android.binder` 与 flow，再追服务端线程状态。勿停在“客户端等 Binder”。
5. **Memory**：LMK、swap 上升、kswapd 活跃——先查内存计数器、PSI、dmabuf，再查 RSS 与持有路径。勿只看 Java heap。
6. **Power**：屏灭耗电、无法 suspend——先查电源轨、suspend 与唤醒源，再查 UID 流量与厂商轨道。勿把缺失电源轨解释成零功耗。

某轨道未被采集时，结论降级为“该证据不可见”，不能写成“该异常不存在”。全局复核按以下顺序完成：

1. 按时长排序长 slice，保留 `depth` 与 `parent_id`；嵌套父子覆盖同一段时间，不能相加成总耗时。
2. 统计窗口内最长 D 状态。
3. 确认异常帧与慢 Binder 是否与用户可感知窗口重合。
4. 核对 cpufreq、内存、电源轨等计数器在同一窗口的变化与单位。

满足以下条件时停止归因：

1. 问题已改写为可验证命题，并由带时间关系的证据回答。
2. 候选阻塞已追到服务端、锁持有者、I/O、调度或 GPU/显示提交；若追踪中断，已明确记录 trace 缺数据的位置。
3. 竞争假设已查询；无法验证的假设留在待验证项。
4. 全局复核未发现更能解释同一窗口的可见证据。

缺关键数据源、trace 截断或时间戳来源无法对齐时，输出补采方案，不继续生成看似完整的根因。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q13 -->

## 第四章 调频与图形缓冲案例

**Q29: [learning] 冷启动时关键线程长时间低频 Running，能直接得出“governor 调频响应慢”吗？**

不能，低频 Running 只支持“调频响应晚于该段工作”这一假设，归因前要逐项排除替代解释：

1. 当前 CPU 属于低容量 policy，线程随后发生迁核。
2. policy 的 `scaling_max_freq` 已被 thermal、节电模式或系统策略限制。
3. `power/cpu_frequency` 记录的是请求值，硬件有效频率另有偏差。
4. 代码受缓存或内存停顿限制，提高频率对 wall time 的收益有限。
5. UI 线程 Running 之外还有较长的 Runnable、Binder 或 I/O 等待。

结论顺序是先减工作量再谈调频：删减首帧前任务、合并可延后的工作、降低同步 I/O 与跨进程往返，这些改动直接缩短关键路径且没有副作用。系统侧调优（PerformanceHint/ADPF、uclamp、Power HL 与能效曲线验证）属于对照组实验，不能从一条低频轨直接推出“锁最高频”。因果结论需要对照实验：固定 workload、控制温度与系统状态、只改变一个调频相关变量，并确认帧时序随之稳定变化。“目标线程在已知频率覆盖的 Running 时间中有多少比例落在某频点”是可复核观测，“governor 导致掉帧”是需要实验支持的因果判断。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q14 -->

**Q30: [learning] 连续渲染负载与后台批处理，频率分析的关注点有什么不同？**

渲染负载按帧切窗、盯相位关系：滑动、动画和游戏的帧循环有重复节奏，应分别观察 UI 线程、RenderThread、GPU 提交线程与 SurfaceFlinger。频率升降总是落后于负载相位可能带来周期性波动，但线程迁往不同 capacity CPU、Runnable 排队或 GPU fence 等待也会产生相似现象。频率高不保证帧按期完成，频率低也不必然异常——帧内工作量少时低频正是能效目标。判断依据是相同设备、相同温度、相同 workload 下的帧时序与频率变化对照。

后台批处理对单帧时序不敏感，评估的是完成时间与能耗的权衡：低频可能延长 CPU active 时间，高频可能缩短完成时间并提高瞬时功耗，哪个能耗更低取决于电压频率曲线、内存行为、policy 能效、idle state、唤醒次数和 thermal 状态。评估要同时比较完成时间、active/idle 分布、唤醒次数、温度与硬件功耗数据。

两条共同边界：频率轨不含电压，不等价于整机功耗。“高频等同高吞吐”是常见误判——缓存未命中、内存带宽、分支预测和共享资源会让高频 Running 仍然很慢，频率分析适合定位相关性，根因判断还要调用栈、硬件计数器与对照实验。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q16 -->

**Q31: [learning] 怎样从 FrameTimeline 选出 Buffer Stuffing 候选帧？为什么 on_time_finish=1 也可能出现 Buffer Stuffing？**

`actual_frame_timeline_slice` 是 Trace Processor 的内置表（无需 INCLUDE 标准库，按材料核对的 v57.2 口径），按 `jank_type` 筛选并保留身份字段：

```sql
SELECT afts.ts, afts.dur, afts.upid,
       afts.surface_frame_token, afts.display_frame_token,
       afts.jank_type, afts.on_time_finish, afts.layer_name,
       process.name AS process_name
FROM actual_frame_timeline_slice AS afts
LEFT JOIN process USING (upid)
WHERE afts.surface_frame_token != 0
  AND LOWER(afts.jank_type) GLOB '*buffer*stuff*'
ORDER BY afts.ts;
```

`on_time_finish = 1` 仍可出现 Buffer Stuffing：App 的生产工作按时结束，但前一帧尚未 present 时它继续提交新帧，积压使后续帧带着额外延迟 present、输入延迟增加。Stuffing 描述排队状态，不是绘制超时。四组身份字段各有用途：

1. `surface_frame_token`：关联 App 的 `doFrame` 与 RenderThread slice。
2. `display_frame_token`：关联 SF 帧与 flow。
3. `layer_name`：区分主窗口、视频、Camera 与 SurfaceView。
4. `upid`：trace 内唯一进程 ID。

同名 layer 可能来自不同实例或生命周期；能取得 layer id、track id、BufferQueue 名或 frame number 时一并记录。`jank_type` 原样保存以便核对分析器版本，UI 颜色随版本与主题变化。SurfaceView 边界：官方文档声明其尚未完整支持，缺 App Actual Timeline slice 不等于该 Surface 没有更新（已与官方文档核对）。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q17 -->

**Q32: [learning] QueuedBuffer、BufferTX 与 BufferQueueCore::mQueue.size() 三种“积压”信号有什么区别？**

三者分属三层，不能当同一个队列长度读：

1. `QueuedBuffer - <name>BLAST#<id>`：App 进程内 BLAST 的计数器（按 AAOS13 源码核对，`BLASTBufferQueue.cpp`），写入值为 `mNumFrameAvailable + mNumAcquired - mPendingRelease.size()`，是 BLAST 内部可用帧、已取得 buffer 与暂存 release 回调的组合变化，不等同于任何 BufferQueue 的 queued slot 数。
2. `BufferTX - <layerName>`：SurfaceFlinger 侧计数器（Android 13 定义在 `BufferStateLayer.h`），buffer transaction 到达服务端时增加、latch 或 drop 时减少，描述尚未被消费或丢弃的服务端提交。
3. `BufferQueueCore::mQueue.size()`：某条 BufferQueue 真正的 queued `BufferItem` 数，但常规 Perfetto trace 不直接给出这个成员。

结合源码公式判读 `QueuedBuffer`：计数器上升说明可用帧或 acquired buffer 增加、释放进度没有同步抵消。长期高位说明 BLAST 处理、SF 消费或 release 回调可能落后（等待一组更新同时提交的同步 transaction 也会暂时阻止消费）。上升后 `dequeueBuffer` 变长说明积压已向 Producer 传导。计数器已回落而渲染仍停顿，要查 release fence、GPU/driver 等待、线程调度或应用锁。多个 Surface 同时更新时，把计数器名、`layer_name`、layer id、BufferQueue 名与 frame token 配对，主窗口的 Stuffing 不能自动归因给同进程的视频 layer。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q18 -->

**Q33: [learning] 判断 BufferQueue 背压为什么必须成组取证？哪四类等待容易被混为一谈？**

背压是“下游消费不及使 Producer 拿不到 slot”的因果结论，单一信号只证明积压存在、不证明因果方向。需要同一 layer 上的成组证据在同一时间线吻合——FrameTimeline 的 Buffer Stuffing 分类、BLAST 计数器高位、Producer 等待 slice，以及可解释的 acquire、latch、present、release 时序。四类容易混淆的等待：

1. **App 执行超时**：`doFrame`、`performTraversals` 或 bind 超预算，dequeue 窗口没有明显等待。
2. **GPU 或 fence 等待**：GPU 写入、SF/HWC 读取或 release fence 未完成，证据落在 fence、GPU timeline 与 driver wait。
3. **SF/HWC 合成慢**：SF Actual Timeline 变长，jank_type 指向 SF CPU/GPU deadline 或 DisplayHAL，Producer 等待可能是下游变慢的反馈。
4. **应用同步或 Binder 等待**：渲染线程卡在应用锁、Binder 或资源加载，时间窗与 buffer release 对不上。

两类问题可以同时出现：下游合成变慢把压力传回 Producer，Producer 等待又扩大 App 帧时长。CPU 采样主要覆盖线程正在运行的时段，通常无法给睡眠区间提供完整用户态调用栈，适合观察进入等待前的执行路径。等待点本身要用明确的 slice、`thread_state` 或内核阻塞原因证明。缺少队列身份时只能写“同进程等待与该帧重叠”，不能写成目标 Surface 已确认阻塞。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q19 -->

**Q34: [learning] 多 Surface 页面分析 BufferQueue 阻塞时，为什么必须先理清队列拓扑？thread_state 怎样裁切才可信？**

因为不同出图路径的 Producer、Consumer 与队列互不相同，跨队列拼接事件会把“同时发生”写成“因果”。按路径区分：

1. **标准 HWUI 窗口：**RenderThread 把宿主 App Window buffer 交给窗口 BLAST 队列。
2. **SurfaceView：**有独立 Surface、独立 BufferQueue 与 SF child layer，宿主交互与视频内容分开归因。
3. **TextureView：**外部 Producer 先写 SurfaceTexture，再由宿主 HWUI 采样；至少区分输入队列与宿主窗口队列。
4. **Camera、视频与游戏：**Producer 可能跨进程，排队策略也不同。
5. **多窗口或 Dialog：**每个 ViewRoot 有自己的 BLAST；同进程、同 RenderThread 不代表共用 BufferQueue。

SQL 侧的核对方法：把 Producer 等待 slice（`dequeueBuffer`、`waitForBufferRelease`、`waiting for free buffer` 等名称模式。Android 13 实际只有 `dequeueBuffer` 一层）限制在同一 `upid`，并要求与 Stuffing 窗口精确重叠——`producer_wait.ts < stuffing.ts + stuffing.dur` 且 `stuffing.ts < producer_wait.ts + producer_wait.dur`。只比较起点会漏掉从窗口前开始、持续到窗口内的等待。不约束 `upid` 会误关联其他进程的同名 slice。`thread_state` 用区间相交裁切，不用固定线程名或人为时间窗：`Running` 表示正在 CPU 上执行，`R` 与 `R+` 表示可运行（后者被抢占），`S` 表示可中断睡眠（条件变量与 `epoll_wait` 常见），`D` 表示不可中断睡眠（多指向 I/O 或驱动）。`blocked_function` 来自内核 `sched_blocked_reason` 事件，对 `D` 状态更有帮助。字段为 `NULL` 可能是线程处于可中断睡眠、事件未采集或内核符号不可见，不能反向证明没有等待。

<!-- 来源：02-tracing/02-perfetto-advanced.md · Q29 -->

**Q35: [learning] API 33 的 Choreographer.postVsyncCallback 与 FrameData 怎么用？Android 13 上要注意什么？**

API 33 即 Android 13（按 AAOS13 源码核对），提供 `postVsyncCallback(VsyncCallback)` 一次性回调：下一帧执行后即移除，连续观测要再次注册并控制日志与分配成本。回调在 `Choreographer` 绑定的 Looper 线程执行。公开方法：`FrameData.getFrameTimeNanos()`、`getFrameTimelines()`（按时间排序的候选数组）与 `getPreferredFrameTimeline()`（平台选中项）。`FrameTimeline.getVsyncId()`（与 HWUI、SF trace 关联的 VSYNC id）、`getExpectedPresentationTimeNanos()` 与 `getDeadlineNanos()`，后两者使用 `System.nanoTime()` 时基（本地核对 javadoc 与实现）。

使用边界：

1. **回调外访问无效**：Android 17 源码在回调外访问 `FrameData` 会抛 `IllegalStateException`（材料口径）。Android 13 没有这个异常机制，但 `FrameData` 对象会被复用，`updateFrameData` 会把过期候选的 `vsyncId` 重置为 INVALID（本地核对）——无论哪版，回调外持有都是错的，需要异步记录时只复制 `long` 等标量值。
2. **候选数组长度以事件为准**：Android 17 内部为候选数组预留 7 个槽位但按事件携带的长度重建（材料口径）。Android 13 同样按 `vsyncEventData.frameTimelines.length` 逐项构造，公共 API 不承诺固定数量，业务代码应读实际长度并使用平台标出的 preferred 项。
3. **不能替代 trace**：这组 API 提供本次回调可选的调度计划，应用进程拿不到最终 present、SF 分类、其他 layer 或 Display HAL 结果。
