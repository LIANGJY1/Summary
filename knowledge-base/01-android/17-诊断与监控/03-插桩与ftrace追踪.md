# 插桩与 ftrace 动态追踪

> 合并 AGP 插桩、进程内埋点/Profilo 与 ftrace 动态追踪。

## 第一章 AGP 字节码插桩

**Q1: [learning] 字节码插桩能改什么、不能改什么？“无业务手写埋点”为什么仍不等于零侵入？**

字节码插桩在源码编译成 JVM `.class` 之后、生成 DEX 之前自动检查或改写指令，只能处理进入当前 App 构建流程的 class。不能修改 Android framework、ART 或任意第三方库的内部实现——普通 App 的 AGP 插桩改不了设备 boot classpath 上的 `Choreographer`、`ActivityThread`、`Looper`，运行时反射或 ART hook 受隐藏 API、版本差异和完整性策略影响，不应作为常规生产方案。帧与主线程监控应优先 JankStats、`FrameMetrics`、Macrobenchmark 与 Perfetto。

可维护的插桩方案分四层，每层有典型错误：选择规则决定哪些 variant、class、method 需要处理（release 无条件全量插桩、误改生成代码是常见错误）。字节码变换要保证控制流、操作数栈和 frame 合法（只处理正常 `return`、异常路径没有清理）。运行时桥接负责采样、限流、隐私处理并写入 Trace/APM（在热路径分配对象、同步 I/O 或递归调用）。验证发布要校验 class、D8/R8 产物与运行时成本（只看编译成功、不检查优化后产物）。“无手写埋点”仍有侵入：每条注入指令都改变 class、构建时间和运行路径，是否启用、覆盖哪些方法以及容许多少成本，都应由当前工程的测量结果决定。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q2 -->

**Q2: [learning] Transform API 已经怎样了？用 AGP Instrumentation API 注册 AsmClassVisitorFactory 要遵守哪些约束？**

旧的 `Transform` API 在 AGP 7.2 废弃、AGP 8.0 移除，没有覆盖所有旧用法的单一替代。按任务选择入口：

1. **逐 class 变换：**使用 `variant.instrumentation.transformClassesWith()`。
2. **读取或变换整组 class：**使用 `variant.artifacts.forScope()` 与 `ScopedArtifact.CLASSES`。
3. **编译后生成 class 且需要读取已编译 class：**使用 `ScopedArtifact.POST_COMPILATION_CLASSES`；该 API 在 AGP 9.3.1 加入并标 `@Incubating`（构建侧版本按材料核对，本地源码树未包含）。
4. **全程序调用图：**逐 class 信息不足时使用 Scoped Artifacts 独立 task。

ASM 有两种常用 API：Core API 通过 visitor 流式处理，适合入口、出口和调用点替换等局部操作；Tree API 读入 `ClassNode` 便于多次遍历与控制流分析，但内存成本更高。

注册 factory 的硬约束：`isInstrumentable()` 与 `createClassVisitor()` 可能被异步、并发调用，factory 不能用可变全局集合统计结果或读写共享文件。所有配置必须声明为 Gradle `Property` 系输入，回调里临时读取未声明的文件会破坏 up-to-date 判断与 build cache 命中。ASM API 版本应取 `instrumentationContext.apiVersion`，不要把上游最新版（材料口径 2026-08 为 9.10.1）写死进 visitor。范围控制：`InstrumentationScope` 默认 `PROJECT`（自有代码），`ALL` 会处理传递依赖、可能重复插桩已插桩库并扩大兼容面。Android library 只能对本项目 class 注册。给既有方法增加控制流时用 `FramesComputationMode.COMPUTE_FRAMES_FOR_INSTRUMENTED_METHODS` 让 AGP 重算 frame，只加注解可用成本更低的 `COPY_FRAMES`，`COMPUTE_FRAMES_FOR_ALL_CLASSES` 触发非增量全类计算应避免。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q3 -->

**Q3: [learning] 给方法插 Trace.beginSection()/endSection() 时，为什么只检查 RETURN 和 ATHROW 两条退出路径不够？section 名称与协程有什么限制？**

`RETURN` 和 `ATHROW` 只覆盖显式出现在当前方法字节码中的退出指令：`repository.load()` 抛出的异常会沿调用栈传播，当前方法没有自己的 `ATHROW`，却在 `INVOKEVIRTUAL` 调用指令处退出——只看退出 opcode 时 `beginSection()` 无法配对，后续同线程的嵌套 section 全部错位。稳妥做法是给原方法体加 catch-all handler，语义等价 `try/finally`：正常返回前调用 `endSection()`，异常路径由 handler 调用后原样重抛。ASM 的 `AdviceAdapter` 已处理“构造方法必须等父类构造完成”的限制。注册了新增控制流后必须选择能重算 frame 的 `FramesComputationMode`，并用包含多 return、显式 throw、被调用方法抛异常、try/catch/finally 的 fixture 验证正常与异常路径 begin/end 数量相等。

平台契约（AAOS13 已核对）：`android.os.Trace` 的同步 section 必须在同一线程成对并正确嵌套，名称上限 127 个 UTF-16 code unit（`MAX_SECTION_NAME_LEN = 127`。AAOS13 的 Java Trace 走 libcutils trace_marker 单路径，Android 15+ 才有 TrackEvent 路径可选）。tag 应在构建期生成固定值、替换竖线/换行/空字符并处理截断时的 UTF-16 代理对，且不包含业务参数、URL 或账号。`Trace.isEnabled()` 从 API 29 提供：固定字符串的 `beginSection()` 可以直接调用（平台内部会检查 tracing 状态），只有运行时构造临时对象或格式化字符串时才值得先检查。Kotlin 协程是结构性例外：suspend 函数的主要执行逻辑位于生成的 `ContinuationImpl.invokeSuspend()` 状态机，一次源码调用可能跨线程恢复多次，同步 section 无法表达跨线程生命周期——需要异步 trace 或支持关联信息传播的 API。Compose 则用官方 `runtime-tracing` 而不是基于生成方法名的 ASM 规则。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q4 -->

**Q4: [learning] 插桩产物进入 R8 之后，为什么必须在 minified release 上验证 trace？“注入直接调用”和“反射桥接”对 keep 规则的要求差在哪？**

AGP Instrumentation 产生的 class 会继续进入 D8/R8，R8 的内联、合并、删除和 outlining（把重复指令抽成共享方法的优化）都会改变发布产物中的执行形态，只检查未优化 class 不能证明线上 trace 正确。keep 要求分三类：注入的是直接方法调用时，R8 能从调用图找到桥接类，通常无需为整包加 `-keep`。桥接类通过反射或 JNI 按名称查找时，R8 无法从调用图推导目标，需要精确 keep 规则。监控要求与源码方法一一对应时，必须接受发布产物形态变化并直接在 minified release 上验证。不要为保留 trace 结构对整包禁用优化，正确顺序是缩小插桩范围、确认关键方法在 release 中的形态、再为少量边界设规则。

完整验证链有四步：class 级 fixture 测试（`CheckClassAdapter` 不报 verifier 问题、隔离 ClassLoader 可加载执行、原返回值与异常 cause/suppressed 不变、重复经过插件不二次注入——`ClassWriter.COMPUTE_FRAMES` 能修 frame 但证明不了业务语义）。Gradle 集成测试（clean/incremental、configuration cache、build cache、多 variant 多模块）。minified release 产物检查（APK/DEX 大小、R8 `mapping.txt`/seeds/usage 归档、目标调用存在、排除类未被修改）。代表设备上采集 Perfetto 检查 section 嵌套与 R8 后名称。若 trace tag 保存插桩前类名会暴露内部命名，可改用稳定 method ID 加受控映射，与崩溃栈还原用的 `mapping.txt` 分开保存授权。成本门禁用本工程启用/禁用插桩的 A/B 实测建立，不用文章固定百分比。

## 第二章 进程内埋点与 Profilo

### 第一章 AndroidX 进程内埋点

**Q5: [learning] androidx.tracing 2.0 的进程内 Tracer 与经典 trace {} 为什么是两条路径而不是替代关系？**

经典 `Trace.beginSection()` / `trace {}` 把同步 slice、异步 slice 和 counter 写入系统 trace 缓冲区，随系统 trace 会话进入 Perfetto。2.0 新增的进程内路径把带字段的事件写入应用进程控制的缓冲区，由 `TraceDriver` 持有 `Tracer` 管理一次 tracing 生命周期、`TraceSink` 决定事件如何序列化输出，`tracing-wire:2.0.0` 提供 Perfetto 格式的 `TraceSink` 实现。两者用途不同，官方也没有弃用经典 API——低频、希望始终进入系统 trace 缓冲区的事件仍推荐它。

进程内路径的采集边界：Android Studio 的 System Trace 目前不会自动采集这部分数据。Benchmark 1.5.0-rc01（预发布线）才能在测试结束后采集并合并目标包的进程内 trace。`tracing-perfetto:1.0.1` 又是另一条独立接入路径（自带 native binary 与启用握手），与经典 API、`tracing-wire` 互不相同。新 API 还支持 category 筛选、metadata、Perfetto flow、counter 与 `traceCoroutine()`，但接入时要自己设计采集启动方式、文件生命周期、丢事件策略和体积控制。

版本坐标：稳定线 `androidx.tracing:tracing:2.0.0` 的 Android 变体 minSdk 23。仍需覆盖 API 21–22 的应用用 1.3.0 兼容线（自 1.3.0 起 `tracing-ktx` 已并入主 artifact）。平台侧的 `android.os.Trace` 机制（同步/异步/counter 语义、127 字符限制、AAOS13 的 libcutils 单路径）已在 01-Perfetto 文档核对，此处不重复。

<!-- 来源：05-observability/03-apm-platforms.md · Q8 -->

**Q6: [learning] 非 debuggable 进程里 Trace.isEnabled() 返回 true 需要什么条件？各 API 段允许应用写 trace 的前提有什么差别？**

`isEnabled()` 为 true 需要同时满足两件事：当前存在能接收应用事件的 trace 会话，且该进程被允许写 app trace。Android 12 以后“默认允许应用 tracing”不表示系统一直在后台记录——没有采集会话时返回 false，昂贵的名称构造应借此跳过或改用 lazy label。

非 debuggable 进程的允许条件按 API 段递进（AndroidX Tracing 源码口径，属第三方库实现，未本地核对。平台行为按版本转写）：

1. **API 21–28**：需在应用启动早期调用 `Trace.forceEnableAppTracing()`——这是 AndroidX 提供的兼容入口（AAOS13 平台源码没有同名公开 API），内部反射平台隐藏方法。
2. **API 29–30**：Manifest 设置 `<profileable android:shell="true"/>`，或仍用 `forceEnableAppTracing()`。
3. **API 31+**：默认允许。显式设置 `<profileable android:enabled="false"/>` 或 `shell="false"` 会限制该能力，`forceEnableAppTracing()` 在这一段是无操作。

采集侧还要包含目标应用：Macrobenchmark 会自动采集目标应用的自定义 trace point。自定义 Perfetto 配置要把目标包放进 atrace 的应用配置。正式性能结论应来自 non-debuggable、profileable 且接近发布配置的构建——debuggable 包的调试设施与运行时行为会改变时间分布。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q12 -->

**Q7: [learning] 新项目要做线上应用内 trace 或系统级追踪，公共选项有哪些？Profilo 的架构还有什么参考价值？**

公共追踪入口按目标选择：

1. **添加业务标记：**Java / Kotlin 使用 `android.os.Trace` 或 AndroidX Tracing（材料口径中的稳定版 1.3.0）；Native 使用 NDK ATrace。它们只发标记，采集端启用对应类别后才出现在 Perfetto system trace 中。
2. **线上应用内采集：**评估 AndroidX Tracing `2.0.0-beta01`（预发布，可插拔 backend / sink，可写 Perfetto trace packet）或 Perfetto Tracing SDK 的 in-process backend（C++17，不连接系统 `traced`，只含应用注册的数据源）。
3. **系统级因果分析：**使用 Android 10+ Perfetto system trace，同轴组合应用标记、sched、Binder、频率、内存与 I/O。
4. **平台托管 profile：**Android 15+ 可用 `ProfilingManager` 请求；它受限流，不保证执行，结果会脱敏。

Profilo 仍有架构参考价值：provider 按需启停的组织方式、trigger 决定是否采集的控制流、固定容量 mmap 环形缓冲区（写满循环复用旧槽位，读线程落后时会覆盖未读数据）与待处理文件管理，都是线上短窗口 trace 的成熟设计。但直接依赖其上游 AAR 快速上线没有维护方保证：仓库已归档、trace schema 无版本承诺、实现依赖私有符号与 PLT relocation，Java unwinder 依赖旧 ART 布局。两种 in-process 方案都只含应用自己的数据源，不会自动加入调度器或系统进程事件。选择应用内采集后，抽样、大小与频率限制、脱敏、加密、上传与保留策略仍要自己实现——Perfetto 格式只解决数据模型与工具兼容，不替应用决定合规边界。

### 第二章 Profilo 追踪

**Q8: [learning] Profilo 的 ATrace provider 到底捕到了什么？“它采集的 trace 与 Perfetto system trace 一样”错在哪？**

Profilo（Meta 开源，上游 2023-02 归档、README 声明 API 不稳定）在 API 27+ 的实现是：`dlsym()` 查找 libcutils 私有变量 `atrace_enabled_tags` 与 `atrace_marker_fd` 的地址，对 `libcutils.so` 的 `__write_chk` 安装 PLT hook，启用时把 tag mask 原子交换为全 1。之后命中 hook 的 ATrace 写入只解析 `B`/`E`（同线程同步 slice 开始/结束）转写进 Profilo 缓冲区并直接返回成功——异步事件 `S`/`F`/`G`/`H`、instant `I`/`N` 和 counter `C` 被静默丢弃，调用方无法从返回值发现丢失。AAOS13 源码核对：`trace-dev.cpp` 先打开 `/sys/kernel/tracing/trace_marker`（失败回退 debug 路径），`atrace_enabled_tags` 是普通 `uint64_t`——Profilo 把 `dlsym` 地址当 `std::atomic<uint64_t>*` 操作属于私有 ABI 假设。

“与 system trace 一样”错在两点：可见范围上它只改本进程的重定向槽，能看到的是当前进程内 framework/ART/HWUI 执行到的 ATrace 点，触不到 `system_server`、SurfaceFlinger，也没有 sched、Binder、块 I/O 等内核事件——它只是一份“当前进程同步 slice 的应用内副本”。完整性上，启用期间命中 hook 的写入不再进内核 trace_marker，与 Perfetto system trace 并发采集会缺本进程的 ATrace 事件，必须禁止重叠或把缺失写进采集协议。继续维护 fork 时应做能力协商（安装失败上报并跳过该 provider）、事件语义测试（嵌套、多线程、缓冲区回绕、启停后 tag mask 恢复）与目标构建的开销实测。其 Java 栈采样依赖的 ART 内部布局版本表只列到 Android 9，不能宣称 Android 17 支持。

## 第三章 ftrace 与动态追踪

### 第一章 ftrace 动态追踪

**Q9: [learning] 原生 ftrace 的 tracefs 使用模型是什么？最常用的几个节点各控制什么？**

ftrace 是内核内置的追踪框架，用户态通过 tracefs（常见挂载在 /sys/kernel/tracing）的文件节点控制它：往哪些节点写、读哪个节点取结果。不依赖任何外部工具，是量产机最少依赖的取证入口。

核心节点的职责：

1. `available_tracers`：当前内核编译支持的 tracer 类型，如 function、function_graph、irqsoff 等。它决定 `current_tracer` 能写什么，是判断该内核 ftrace 能力的第一入口。
2. `current_tracer`：选择当前 tracer。设为 function 抓函数调用，function_graph 抓调用图并带耗时。写错会被拒绝，先查 available_tracers。
3. `set_event` / `events/`：按事件启用追踪。`echo 1 > events/sched/sched_switch/enable` 只开调度切换事件，粒度远小于全局 tracer，是最常用的低开销方式。
4. `tracing_on`：追踪缓冲开关。采集脚本的标准节奏是“配置好事件后置 1，复现后置 0”，避免无关数据灌满环形缓冲。
5. `trace` 与 `trace_pipe`：读结果。`trace` 是静态快照，读走不清空；`trace_pipe` 是流式接口，读走即消费，适合边跑边收集。
6. `buffer_size_kb`：每 CPU 环形缓冲大小，默认较小，抓长现场前先扩容；过大会增加内存占用。
7. `tracing_cpumask`：限制追踪哪些 CPU。车机核多时先缩小范围，可显著降低数据量与开销。

依据：本地内核树 kernel/trace/trace.c 的 tracefs 节点注册与 include/linux/ftrace.h。

**Q10: [learning] kprobe 动态探针怎么往内核函数上插入观测点？返回探针差在哪？**

kprobe 允许在不重编内核的情况下，往几乎任意内核函数的入口、偏移或返回处插入探针：向 `kprobe_events` 写一行声明，内核创建一个新 trace event，之后按普通事件读取。实现位于本地内核树 kernel/trace/trace_kprobe.c，事件控制文件即其中的 kprobe_events_ops。

使用与语法要点：

1. **插入入口探针**：`echo 'p:myprobe do_sys_openat2 dfd=%x0 filename=%x1' > kprobe_events`。`p:` 表示入口探针，`myprobe` 是自定义事件名，随后是函数名与可选参数。寄存器参数按目标架构调用约定写（arm64 的 `%x0`、`%x1`），字符串可用 `+offset(%reg):string` 解引用读取。
2. **插入返回探针**：`r:` 前缀声明 retprobe，如 `echo 'r:myret do_sys_openat2 $retval' > kprobe_events`。它在函数返回时触发，`$retval` 取返回值，适合测量“谁失败了”而不是“谁被调用了”。
3. **启用与读取**：写入 kprobe_events 后事件处于未启用状态，需 `echo 1 > events/kprobes/myprobe/enable`；结果出现在 `trace`（或 trace_pipe），字段与声明中的参数对应。
4. **清理**：`echo '-:myprobe' > kprobe_events` 删除探针。调试会话结束应删除，残留探针会持续产生开销。
5. **能力边界**：函数可以被优化或内联，符号名以 `available_filter_functions` 与 `/proc/kallsyms` 实际内容为准。探针参数格式错误会在写入 kprobe_events 时报错，不会静默失败。中缀语法随内核版本演进，复杂取值（数组、位域）以目标版本 Documentation/trace/kprobetrace.rst 为准。

典型用途：定位“某个内核函数被谁以什么参数调用、返回了什么”，例如排查 VHAL 相关驱动接口的调用频率与错误码，不需要重编内核或重启设备。

依据：本地内核树 kernel/trace/trace_kprobe.c（kprobe_events 控制与 enable_boot_kprobe_events）、Documentation/trace/kprobetrace 语义。

**Q11: [learning] uprobe 与 trace_marker 分别把观测点放在哪一层？**

uprobe 把探针放在用户态二进制的指定偏移上，trace_marker 则由应用或脚本主动向 trace 缓冲写一行文本。两者都进入同一个 trace 缓冲，与内核事件在时间线上可对齐。

1. **uprobe**：向 `uprobe_events` 写入声明（如 `p:mylib /system/lib64/libfoo.so:0x1234 arg1=%x0`），内核在该文件的虚拟地址处放置断点，进程执行到时触发事件。实现位于本地内核树 kernel/trace/trace_uprobe.c（uprobe_events 控制文件）。适合观测无源码符号或未插桩的闭源库；偏移要对应目标设备的实际二进制，ASLR 不影响（基于文件偏移）。符号解析失败、偏移越界都会在写入时报错。
2. **trace_marker**：`echo "begin:xxx" > /sys/kernel/tracing/trace_marker` 会在 trace 中生成一行打印事件。它不需要任何探针，是最轻量的打标手段；atrace 在应用层的 beginSection/endSection 底层走的也是向 tracefs 写入的路径。适合标记自定义业务阶段，把系统事件与业务时间点对齐。
3. **选择**：观测“某个函数被执行到了什么参数、返回了什么”用 uprobe；把“我这段业务逻辑开始/结束了”写进时间线用 trace_marker。两者常配合：uprobe 抓系统库行为，trace_marker 标业务输入，在 trace 里对齐因果。

依据：本地内核树 kernel/trace/trace_uprobe.c 与 fs/tracefs 的 marker 节点。

**Q12: [learning] 量产设备上 ftrace 与 kprobe 可用性怎么确认？有哪些常见限制？**

tracefs 与动态探针都受内核配置和构建裁剪影响，上车前按“节点存在性 → 权限 → 配置开关”三步确认，不能假设所有设备一致。

确认顺序：

1. **节点存在性**：`ls /sys/kernel/tracing/`。目录不存在说明内核未编入 ftrace 或未挂载 tracefs；缺 `kprobe_events` 说明 CONFIG_KPROBE_EVENTS 未开或 kprobe 未注册事件接口。本地 GKI 配置片段中显式可见的相关项只有 CONFIG_KPROBES=y，其余 ftrace/事件配置以目标设备实际内核为准，动手前逐一核对。
2. **权限**：tracefs 多数节点要求 root 或特定 SELinux 域。量产 user build 通常限制 shell 域写入；untrusted_app 域不可直接访问。车机排查一般走 adb root（userdebug）或厂商调试入口。
3. **开销与安全**：kprobe 在被探函数入口做代码改写，对热路径函数加探针会带来可测量的开销；uprobe 用断点指令，命中成本高于 kprobe。追踪期间不要对安全敏感路径（如认证、密钥处理函数）插入带参数打印的探针，参数内容可能含凭据。

常见坑：

1. 缓冲被无关事件灌满：先 `events/enable` 全关，只开目标事件，再置 `tracing_on`。
2. 多 CPU 数据错序：各 CPU 独立缓冲，`trace` 快照按缓冲序拼接，严格时序分析应使用带时间戳合并的工具（如 trace_processor）。
3. 只看 `trace` 不置 `tracing_on 0`：持续写入会覆盖早期现场，复现完成立即停采并导出。

依据：本地内核树 kernel/trace/ 目录结构与 arch/arm64/configs/gki_defconfig（CONFIG_KPROBES=y 显式可见）；设备实际配置与 SELinux 策略需按目标镜像核对，本文不假设量产设备默认可用。

### 第二章 Xtrace 动态跟踪

**Q13: [learning] XTrace 这类“线上动态方法追踪”方案的核心机制是什么？"Non-Invasive"应该怎么理解？**

核心机制是“只改少量目标方法的入口 + 尽量保留原编译执行路径”：把配置指定的方法组成 target set，只更新这些方法的入口（其余方法沿原入口执行，避免全局遍历与改写）。目标方法已有 JIT/AOT 编译代码时选择 ART 的 instrumentation stub、回调后继续执行原机器码，解释态方法走解释器入口（自适应入口）。事件代理注册到方法进入事件，经 JNI 调用 Java 层 interceptor 执行采集动作。论文实验把启动增量压到约 6.5 ms（Frida 对照约 130 ms）、CPU 增量低于 1%，消融显示目标注入主要改善启动与全局 CPU、自适应入口主要改善高频调用的事件成本。1.08 亿 DAU 的 A/B 按 Crash +0.5%、ANR +0.8% 非劣界通过。

"Non-Invasive"是论文中的相对概念：它不改写 DEX 方法体、不做 inline hook，但仍 hook ART 私有函数、定位 `ArtMethod` 并改变方法执行入口——公共 API、Play Integrity 结果、SELinux 策略和厂商 ROM 兼容性都没有随之获得保证。论文把 `UpdateMethodsCode`、`EnableMethodTracing` 称为 "public subset"，这只表示作者选用的 ART 符号子集。按 Android API 定义，这些 C++ 接口仍是平台内部实现（AAOS13 已核对 `InstrumentationListener` 位于 `art/runtime/instrumentation.h`，事件分发前有无监听器的快速检查）。证据边界也要分清：论文报告按 arXiv v1（无源码、无 SDK），兼容范围自报 Android 5.0–15+，性能数字来自单台 Android 15 设备。Android 17 的入口与 tracing 路径已变化，适配远多于替换符号名。普通线上应用没有等价公共 API：目标在 Framework、事件短到采样难以命中且必须记录每次调用时，这类方案才有独特价值，且属于运行时平台工程。其余场景用 `ProfilingManager` 栈采样、编译期插桩或短录制的 `Debug.startMethodTracing()`。

### 第三章 APA 系统追踪

**Q14: [learning] Android Performance Analyzer（APA）在工具链里处于什么位置？它和 Perfetto CLI、AGI 的分工边界是什么？**

APA 是 Google 提供的独立桌面性能分析应用（材料口径：2026 年 5 月以 open beta 发布 System Profiler，8 月起下载页不再标注 Beta），以 Perfetto 为系统追踪基础，覆盖 CPU、GPU、内存与功耗，支持 Project 管理、交互录制、Trace View 与 PerfettoSQL 查询。它要求受支持的 Android 12+ 设备，发布周期独立于 Android 平台，不是“某版本 Android 新增的 framework API”。

分工按证据需求选：需要脚本化、固定配置、批量采集与 SQL 回归时用 Perfetto CLI 与 Trace Processor。需要 Vulkan 单帧的命令、pipeline、shader、纹理级证据时用 AGI Frame Profiler。需要人机交互的录制管理、轨道整理、GPU counter 浏览和 A/B 对照时用 APA——AGI 文档也把 APA 列为 system profiling 的推荐工具。三者都受设备 GPU producer 与驱动数据限制，空轨道先查设备支持与录制配置。APA 不提供线上采集 API，真实用户设备的脱敏 profile 采集走 `ProfilingManager` 一类系统接口。 APA 展示的 `sched_switch`、FrameTimeline 等数据语义由设备侧决定，时间上相邻的两个事件只是相关线索，写成因果还要线程状态、fence、调用栈或可重复实验支撑。

**Q15: [learning] 用 APA 录一份可信的系统 trace，录制配置和构建类型要注意什么？它注入的 Vulkan layer 会不会扰动结果？**

录制前固定设备、build fingerprint、GPU driver、刷新率、温度与 App 构建配置。launch mode 与 trigger 按问题选（启动问题用 On Startup 覆盖进程创建和首帧，稳态场景用 Manual 进目标窗口）。构建类型上，Java/Kotlin 性能测量建议 release-like 且 `debuggable=false`，Vulkan 应用要采 Vulkan 专属数据时才建议 `debuggable=true`——一个混合 App 很难单次录制兼顾两种目标，应保留两份实验，且两次 trace 的绝对时间不能互换结论。

APA 可在录制时注入三类 Vulkan layer（材料口径）：CPU Timing 把 Vulkan API 调用耗时显示为线程上的 slice，`vkCmdDraw` 一类高频函数被有意排除以免开销扭曲结果，它代表 CPU 提交侧耗时、不代表 GPU 执行时间。Render Pass Debug Names 把代码设置的调试标注带进 Trace View。Screenshots 依赖标准 `VK_KHR_swapchain`，用其他 present 机制时拿不到截图，且截图不能证明画面已交给显示端。启用 layer 本身改变运行环境，对外报告的性能数字必须另录一份未启用 layer 的基线。两个容易踩的采集坑：USB 连接会让 Battery 轨道持续充电，能量结论要转功耗测试或仪器。自定义 `TraceConfig` 增删数据源前先确认其在目标设备上注册、buffer 策略能覆盖录制时长，不要为画面丰富而全开数据源。APA 的 PerfettoSQL 与人工视觉对齐适合复盘，定量 A/B 比较仍用相同 SQL 或 benchmark 指标。
