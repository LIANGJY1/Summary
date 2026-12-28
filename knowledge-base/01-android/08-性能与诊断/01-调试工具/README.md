# 第 1 篇　调试工具

10 章、167 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

先用 ADB 确认目标进程和设备状态，再选择时间线、采样或堆快照。完成单次定位后，用基准测试验证结果。

## 本篇章节

- [第 1 章　ADB](01-ADB.md)（16 题）　进程与系统快照、帧、启动与异常现场、日志、源码与布局
- [第 2 章　Perfetto采集](02-Perfetto采集.md)（26 题）　采集架构与设备条件、配置与丢包检查、轨道、切片与关联、查询与持续集成、工具组合与分析复用
- [第 3 章　Perfetto分析](03-Perfetto分析.md)（36 题）　处理器与拓扑、应用埋点与跟踪触发、帧追踪与卡顿归因、线程状态与等待、调用关系与业务区间、启动与缓冲阻塞
- [第 4 章　ftrace与插桩](04-ftrace与插桩.md)（15 题）　应用追踪接口、字节码与插桩验证、内核事件与探针、动态追踪与工具选择
- [第 5 章　Profiler与Simpleperf](05-Profiler与Simpleperf.md)（14 题）　应用采样与分配、原生热点与硬件计数、系统采样接口
- [第 6 章　Java堆](06-Java堆.md)（12 题）　快照与对象大小、不可达对象与原生引用、进程内存与回落
- [第 7 章　Native内存](07-Native内存.md)（10 题）　采集条件与分配追踪、分配归因与映射、栈回溯与符号
- [第 8 章　编译与包体](08-编译与包体.md)（8 题）　编译配置与产物、交付包与压缩分析
- [第 9 章　功耗测量](09-功耗测量.md)（13 题）　设备与实验设计、电池历史与事件归属、能量读数与推理负载
- [第 10 章　Benchmark](10-Benchmark.md)（17 题）　基准类型与场景、环境与指标、随机化与统计检验、发布判断与可复现性

## 逐题目录

### [第 1 章　ADB](01-ADB.md)

#### 1.1　进程与系统快照

- [Q1　如何用 ADB 查找应用进程？](01-ADB.md#第1节　进程与系统快照)
- [Q2　dumpsys 提供什么证据？](01-ADB.md#第1节　进程与系统快照)
- [Q3　am dumpheap 的调用链与 user build 权限边界是什么？](01-ADB.md#第1节　进程与系统快照)
- [Q4　oatdump 和 dexlist 是干什么的？](01-ADB.md#第1节　进程与系统快照)
- [Q5　如何解读 dumpsys activity oom 的 adj 字段？](01-ADB.md#第1节　进程与系统快照)

#### 1.2　帧、启动与异常现场

- [Q6　gfxinfo 的统计与 framestats 分别适合什么分析？](01-ADB.md#第2节　帧、启动与异常现场)
- [Q7　如何用 SurfaceFlinger 检查图层时序？](01-ADB.md#第2节　帧、启动与异常现场)
- [Q8　ANR 排查如何组合四类诊断证据？](01-ADB.md#第2节　帧、启动与异常现场)
- [Q9　am start -W 的输出说明什么？](01-ADB.md#第2节　帧、启动与异常现场)
- [Q10　性能回归测试怎样固定环境？](01-ADB.md#第2节　帧、启动与异常现场)
- [Q11　如何确认 system_ext 的 OverlayFS 后端并恢复调试覆盖？](01-ADB.md#第2节　帧、启动与异常现场)

#### 1.3　日志、源码与布局

- [Q12　Android Code Search 如何定位代码并验证执行路径？](01-ADB.md#第3节　日志、源码与布局)
- [Q13　阅读 Android 源码前如何固定版本、项目与设备坐标？](01-ADB.md#第3节　日志、源码与布局)
- [Q14　如何从 Logcat 日志追到源码与引入版本？](01-ADB.md#第3节　日志、源码与布局)
- [Q15　Layout Inspector 能证明什么？](01-ADB.md#第3节　日志、源码与布局)
- [Q16　GAPS 的静态路径与动态触达分别证明什么？](01-ADB.md#第3节　日志、源码与布局)

### [第 2 章　Perfetto采集](02-Perfetto采集.md)

#### 2.1　采集架构与设备条件

- [Q1　Perfetto 的组件如何分工，何时适合分析跨线程、跨进程时序？](02-Perfetto采集.md#第1节　采集架构与设备条件)
- [Q2　tracepoint 和 tracer 有何区别？](02-Perfetto采集.md#第1节　采集架构与设备条件)
- [Q3　traced 与 traced_probes 如何分工？](02-Perfetto采集.md#第1节　采集架构与设备条件)
- [Q4　Android 设备录制 system trace 应选哪种入口？](02-Perfetto采集.md#第1节　采集架构与设备条件)
- [Q5　不同 Android 版本如何向 perfetto CLI 传入配置？](02-Perfetto采集.md#第1节　采集架构与设备条件)

#### 2.2　配置与丢包检查

- [Q6　TraceConfig 的缓冲区策略与 long trace 写盘字段如何配合？](02-Perfetto采集.md#第2节　配置与丢包检查)
- [Q7　常见 data source 有哪些版本与权限门槛？](02-Perfetto采集.md#第2节　配置与丢包检查)
- [Q8　Android 13 的 android.os.Trace 公开 API 如何使用？](02-Perfetto采集.md#第2节　配置与丢包检查)
- [Q9　Android 13 的 Trace.beginSection() 经过什么采集路径？](02-Perfetto采集.md#第2节　配置与丢包检查)
- [Q10　trace 丢包应如何用 stats 表定位？](02-Perfetto采集.md#第2节　配置与丢包检查)

#### 2.3　轨道、切片与关联

- [Q11　如何解析大 trace 并复现查询结果？](02-Perfetto采集.md#第3节　轨道、切片与关联)
- [Q12　Perfetto 轨道没有数据时如何排查？](02-Perfetto采集.md#第3节　轨道、切片与关联)
- [Q13　slice.dur、thread_dur 与 Self Duration 各表示什么？](02-Perfetto采集.md#第3节　轨道、切片与关联)
- [Q14　Perfetto state track 如何表示状态？](02-Perfetto采集.md#第3节　轨道、切片与关联)
- [Q15　Perfetto Flow 能证明什么？](02-Perfetto采集.md#第3节　轨道、切片与关联)

#### 2.4　查询与持续集成

- [Q16　如何在 Perfetto trace 中确认 lmkd 杀进程？](02-Perfetto采集.md#第4节　查询与持续集成)
- [Q17　SPAN_JOIN 的输入约束与变体如何选择？](02-Perfetto采集.md#第4节　查询与持续集成)
- [Q18　Perfetto 自定义指标如何选实现方式？](02-Perfetto采集.md#第4节　查询与持续集成)
- [Q19　Perfetto CI 指标如何区分缺失值、零值与不可比样本？](02-Perfetto采集.md#第4节　查询与持续集成)
- [Q20　Perfetto CI 门禁如何隔离诊断开销？](02-Perfetto采集.md#第4节　查询与持续集成)
- [Q21　Perfetto 标准库如何测量启动时间？](02-Perfetto采集.md#第4节　查询与持续集成)

#### 2.5　工具组合与分析复用

- [Q22　如何选择 Perfetto 系统跟踪与 CPU 采样工具？](02-Perfetto采集.md#第5节　工具组合与分析复用)
- [Q23　Simpleperf 导入 Perfetto 后火焰图只剩叶节点，如何排查？](02-Perfetto采集.md#第5节　工具组合与分析复用)
- [Q24　为什么 trace 分析与 linux.perf 设备采集是两条版本线？](02-Perfetto采集.md#第5节　工具组合与分析复用)
- [Q25　如何为 trace 补充 native 符号与 R8 映射？](02-Perfetto采集.md#第5节　工具组合与分析复用)
- [Q26　编写 Perfetto SQL 前应固定哪些环境与查询口径？](02-Perfetto采集.md#第5节　工具组合与分析复用)

### [第 3 章　Perfetto分析](03-Perfetto分析.md)

#### 3.1　处理器与拓扑

- [Q1　Perfetto CPU 频率数据来自哪些采集路径？](03-Perfetto分析.md#第1节　处理器与拓扑)
- [Q2　Perfetto CPU 频率轨代表什么？](03-Perfetto分析.md#第1节　处理器与拓扑)
- [Q3　如何按 ucpu 计算 CPU 频率与线程 Running 时间的交集？](03-Perfetto分析.md#第1节　处理器与拓扑)
- [Q4　CPU 拓扑、调度容量和调频策略有何区别？](03-Perfetto分析.md#第1节　处理器与拓扑)

#### 3.2　应用埋点与跟踪触发

- [Q5　应用埋点如何选择 Perfetto 数据源？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)
- [Q6　应用内 Perfetto SDK session 有哪些关键配置？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)
- [Q7　应用作为 system backend producer 有哪些权限边界？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)
- [Q8　custom data source 生命周期回调有哪些约束？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)
- [Q9　启动跟踪和触发式跟踪怎么选？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)
- [Q10　ProfilingManager 会自动采集应用 TrackEvent 吗？](03-Perfetto分析.md#第2节　应用埋点与跟踪触发)

#### 3.3　帧追踪与卡顿归因

- [Q11　FrameTracer 缺少帧事件能说明什么？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)
- [Q12　FrameTracer 的四类 phase 分别测量什么？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)
- [Q13　从 Perfetto slice 反查源码前应确认什么？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)
- [Q14　android_jank_cuj 为什么看不到第三方 App 的 CUJ？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)
- [Q15　FrameTimeline 统计 jank 为何应使用 jank_tag？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)
- [Q16　如何按证据顺序归因单帧异常？](03-Perfetto分析.md#第3节　帧追踪与卡顿归因)

#### 3.4　线程状态与等待

- [Q17　Perfetto 线程状态从哪里来？](03-Perfetto分析.md#第4节　线程状态与等待)
- [Q18　Perfetto 里 ART 的 GC/JIT 线程轨道怎么读？](03-Perfetto分析.md#第4节　线程状态与等待)
- [Q19　D 状态能证明磁盘 I/O 慢吗？](03-Perfetto分析.md#第4节　线程状态与等待)
- [Q20　长时间 Running 能说明什么？](03-Perfetto分析.md#第4节　线程状态与等待)
- [Q21　Runnable 变长能证明调度器选错了吗？](03-Perfetto分析.md#第4节　线程状态与等待)
- [Q22　主线程长时间 Sleeping 时如何追查唤醒源？](03-Perfetto分析.md#第4节　线程状态与等待)

#### 3.5　调用关系与业务区间

- [Q23　如何结合业务窗口解释线程状态与 ANR？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q24　Binder 调用耗时长时如何区分服务端执行与客户端调度等待？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q25　如何拼合 doFrame、FrameTimeline、锁与调度证据？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q26　火焰图的 cumulative、self 与宽度分别表示什么？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q27　分析 trace 时如何区分已验证事实与假设？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q28　如何用 thread_state 诊断长 slice？](03-Perfetto分析.md#第5节　调用关系与业务区间)
- [Q29　开放式 trace 调查如何组织并确定停止条件？](03-Perfetto分析.md#第5节　调用关系与业务区间)

#### 3.6　启动与缓冲阻塞

- [Q30　冷启动 Running 在低频 CPU 上能证明 governor 响应慢吗？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q31　连续渲染与后台批处理的频率分析关注点有何不同？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q32　如何筛选 Buffer Stuffing 候选帧？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q33　QueuedBuffer、BufferTX 与队列长度各指什么？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q34　如何组合证据定位 BufferQueue 背压？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q35　多 Surface 阻塞分析为何要先还原队列拓扑？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)
- [Q36　Android 13 如何通过 FrameData 观测候选帧时间线？](03-Perfetto分析.md#第6节　启动与缓冲阻塞)

### [第 4 章　ftrace与插桩](04-ftrace与插桩.md)

#### 4.1　应用追踪接口

- [Q1　AndroidX Tracing 2.0 和系统 Trace 有何区别？](04-ftrace与插桩.md#第1节　应用追踪接口)
- [Q2　非 debuggable 进程何时可以写入 Trace？](04-ftrace与插桩.md#第1节　应用追踪接口)
- [Q3　新项目应如何选择应用内与系统级追踪方案？](04-ftrace与插桩.md#第1节　应用追踪接口)
- [Q4　Profilo 的 ATrace provider 实际采集哪些事件？](04-ftrace与插桩.md#第1节　应用追踪接口)

#### 4.2　字节码与插桩验证

- [Q5　字节码插桩的边界与主要侵入点是什么？](04-ftrace与插桩.md#第2节　字节码与插桩验证)
- [Q6　AGP 迁移插桩时如何选择扩展点？](04-ftrace与插桩.md#第2节　字节码与插桩验证)
- [Q7　如何保证 Trace 区间在方法异常退出时闭合？](04-ftrace与插桩.md#第2节　字节码与插桩验证)
- [Q8　R8 优化后如何验证插桩结果与 keep 规则？](04-ftrace与插桩.md#第2节　字节码与插桩验证)

#### 4.3　内核事件与探针

- [Q9　ftrace 的 tracefs 核心节点分别控制什么？](04-ftrace与插桩.md#第3节　内核事件与探针)
- [Q10　kprobe 与 retprobe 如何观测内核函数？](04-ftrace与插桩.md#第3节　内核事件与探针)
- [Q11　uprobe 与 trace_marker 的观测层次有何不同？](04-ftrace与插桩.md#第3节　内核事件与探针)
- [Q12　如何确认目标设备支持 ftrace 与 kprobe？](04-ftrace与插桩.md#第3节　内核事件与探针)

#### 4.4　动态追踪与工具选择

- [Q13　XTrace 的动态方法追踪机制及其“非侵入”边界是什么？](04-ftrace与插桩.md#第4节　动态追踪与工具选择)
- [Q14　APA、Perfetto CLI 与 AGI 如何分工？](04-ftrace与插桩.md#第4节　动态追踪与工具选择)
- [Q15　使用 APA 录制 trace 时如何控制配置与工具扰动？](04-ftrace与插桩.md#第4节　动态追踪与工具选择)

### [第 5 章　Profiler与Simpleperf](05-Profiler与Simpleperf.md)

#### 5.1　应用采样与分配

- [Q1　Android Studio 的 CPU 采集任务分别适合什么问题？](05-Profiler与Simpleperf.md#第1节　应用采样与分配)
- [Q2　Callstack Sample 的函数占比能代表单次耗时吗？](05-Profiler与Simpleperf.md#第1节　应用采样与分配)
- [Q3　发布性能问题应使用 profileable 还是 debuggable 构建？](05-Profiler与Simpleperf.md#第1节　应用采样与分配)
- [Q4　如何解读 Memory Profiler 曲线并判断泄漏？](05-Profiler与Simpleperf.md#第1节　应用采样与分配)
- [Q5　如何观测 Java 分配与 GC？](05-Profiler与Simpleperf.md#第1节　应用采样与分配)

#### 5.2　原生热点与硬件计数

- [Q6　simpleperf 如何统计和定位热点？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)
- [Q7　非 root 设备如何判断 simpleperf 的采样权限？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)
- [Q8　如何判断 simpleperf 调用栈质量与丢样？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)
- [Q9　simpleperf 的 off-CPU 采样能说明什么？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)
- [Q10　Arm Topdown 与 SPE 能定位哪些微架构问题？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)
- [Q11　如何用 Simpleperf 检验 memory-bound 假设？](05-Profiler与Simpleperf.md#第2节　原生热点与硬件计数)

#### 5.3　系统采样接口

- [Q12　ProfilingManager 解决什么问题？](05-Profiler与Simpleperf.md#第3节　系统采样接口)
- [Q13　ProfilingManager 显式请求何时算成功？](05-Profiler与Simpleperf.md#第3节　系统采样接口)
- [Q14　ProfilingTrigger 如何采集事件前后的 trace？](05-Profiler与Simpleperf.md#第3节　系统采样接口)

### [第 6 章　Java堆](06-Java堆.md)

#### 6.1　快照与对象大小

- [Q1　ART 生成 HPROF 时为何暂停托管线程？](06-Java堆.md#第1节　快照与对象大小)
- [Q2　Perfetto 堆快照与 ART HPROF 有何区别？](06-Java堆.md#第1节　快照与对象大小)
- [Q3　如何读对象大小、保留大小与根引用路径？](06-Java堆.md#第1节　快照与对象大小)
- [Q4　allocation tracking 与 heap dump 分别回答什么问题？](06-Java堆.md#第1节　快照与对象大小)

#### 6.2　不可达对象与原生引用

- [Q5　对象不可达后为何仍占堆？](06-Java堆.md#第2节　不可达对象与原生引用)
- [Q6　手写 HPROF 解析时怎样定位持有者并校准失步？](06-Java堆.md#第2节　不可达对象与原生引用)
- [Q7　引用链止于 native root 时如何判断匿名数组内容？](06-Java堆.md#第2节　不可达对象与原生引用)
- [Q8　如何用 Native Size 核对 Bitmap 解码尺寸？](06-Java堆.md#第2节　不可达对象与原生引用)

#### 6.3　进程内存与回落

- [Q9　Debug.MemoryInfo 的 App Summary 口径是什么？](06-Java堆.md#第3节　进程内存与回落)
- [Q10　dumpsys meminfo 的几种内存指标如何区分？](06-Java堆.md#第3节　进程内存与回落)
- [Q11　如何从 dumpsys meminfo 可靠提取总 PSS？](06-Java堆.md#第3节　进程内存与回落)
- [Q12　后台进程 PSS 回落能证明内存已释放吗？](06-Java堆.md#第3节　进程内存与回落)

### [第 7 章　Native内存](07-Native内存.md)

#### 7.1　采集条件与分配追踪

- [Q1　量产 user build 上谁可以采集 Native 堆？](07-Native内存.md#第1节　采集条件与分配追踪)
- [Q2　如何用 heapprofd 连续采样判断原生内存增长？](07-Native内存.md#第1节　采集条件与分配追踪)
- [Q3　Native Heap RSS 减未释放分配就是碎片吗？](07-Native内存.md#第1节　采集条件与分配追踪)
- [Q4　正式包无法采集 Native 堆调用栈时，怎样缩小内存增长范围？](07-Native内存.md#第1节　采集条件与分配追踪)

#### 7.2　分配归因与映射

- [Q5　malloc debug、HWASan 与 MTE 应如何选择？](07-Native内存.md#第2节　分配归因与映射)
- [Q6　Native 分配归因何时使用 Hook？](07-Native内存.md#第2节　分配归因与映射)
- [Q7　RWX 策略能否判定普通应用的 Inline Hook 一定失败？](07-Native内存.md#第2节　分配归因与映射)

#### 7.3　栈回溯与符号

- [Q8　Native 栈回溯与符号化有何区别？](07-Native内存.md#第3节　栈回溯与符号)
- [Q9　ART 的崩溃在 tombstone 里长什么样？](07-Native内存.md#第3节　栈回溯与符号)
- [Q10　Native 与 R8 符号产物怎样按构建归档并验证？](07-Native内存.md#第3节　栈回溯与符号)

### [第 8 章　编译与包体](08-编译与包体.md)

#### 8.1　编译配置与产物

- [Q1　如何分别验证两种 Profile 的启动收益？](08-编译与包体.md#第1节　编译配置与产物)
- [Q2　请求 speed-profile 后如何确认设备实际采用的编译状态？](08-编译与包体.md#第1节　编译配置与产物)
- [Q3　怎么在设备上验证/触发 AOT 编译？](08-编译与包体.md#第1节　编译配置与产物)
- [Q4　ART 何时接受 .dm 中的外部 Profile？](08-编译与包体.md#第1节　编译配置与产物)
- [Q5　Startup Profile 的 DEX layout 收益如何验证？](08-编译与包体.md#第1节　编译配置与产物)

#### 8.2　交付包与压缩分析

- [Q6　AAB 与设备交付包是什么关系？](08-编译与包体.md#第2节　交付包与压缩分析)
- [Q7　APK 和 R8 两种分析工具各查什么？](08-编译与包体.md#第2节　交付包与压缩分析)
- [Q8　如何生成和解读 R8 Configuration Analyzer 报告？](08-编译与包体.md#第2节　交付包与压缩分析)

### [第 9 章　功耗测量](09-功耗测量.md)

#### 9.1　设备与实验设计

- [Q1　PerfDog 功耗测试如何排除 USB 充电与热降频干扰？](09-功耗测量.md#第1节　设备与实验设计)
- [Q2　PerfDog 能观测什么？](09-功耗测量.md#第1节　设备与实验设计)
- [Q3　PerfDog 的固定 FPS 卡顿阈值为何不适用于高刷新率设备？](09-功耗测量.md#第1节　设备与实验设计)
- [Q4　用户设置类功耗实验怎样控制变量与失败样本？](09-功耗测量.md#第1节　设备与实验设计)
- [Q5　如何验证后台同步优化的能耗收益？](09-功耗测量.md#第1节　设备与实验设计)

#### 9.2　电池历史与事件归属

- [Q6　Battery Historian 时间线能说明什么？](09-功耗测量.md#第2节　电池历史与事件归属)
- [Q7　如何采集并解读 Battery Historian 所需的 bugreport？](09-功耗测量.md#第2节　电池历史与事件归属)
- [Q8　功耗分析中的时间线、计数、归因与能量数据如何区分？](09-功耗测量.md#第2节　电池历史与事件归属)
- [Q9　如何复现 BatteryStats 功耗实验并选择分析工具？](09-功耗测量.md#第2节　电池历史与事件归属)
- [Q10　蓝牙扫描的 BatteryStats 归因能证明 controller 工作时长吗？](09-功耗测量.md#第2节　电池历史与事件归属)

#### 9.3　能量读数与推理负载

- [Q11　API 35 PowerMonitor 的读数如何使用？](09-功耗测量.md#第3节　能量读数与推理负载)
- [Q12　PowerStats HAL 的数据类型、设备能力与权限分别说明什么？](09-功耗测量.md#第3节　能量读数与推理负载)
- [Q13　LLM 推理时整机电池读数与 power rail 各能说明什么？](09-功耗测量.md#第3节　能量读数与推理负载)

### [第 10 章　Benchmark](10-Benchmark.md)

#### 10.1　基准类型与场景

- [Q1　Macrobenchmark 如何控制启动和编译状态？](10-Benchmark.md#第1节　基准类型与场景)
- [Q2　Macrobenchmark 与 Microbenchmark 的测量边界有何不同？](10-Benchmark.md#第1节　基准类型与场景)
- [Q3　如何避免 Microbenchmark 的循环、准备步骤与编译状态污染？](10-Benchmark.md#第1节　基准类型与场景)
- [Q4　Macrobenchmark 模块和每轮测量流程怎样配置？](10-Benchmark.md#第1节　基准类型与场景)
- [Q5　性能测试如何选择界面驱动工具？](10-Benchmark.md#第1节　基准类型与场景)

#### 10.2　环境与指标

- [Q6　性能 CI 怎样固定环境、采集证据并判定回归？](10-Benchmark.md#第2节　环境与指标)
- [Q7　帧耗时和跟踪区间指标如何解读？](10-Benchmark.md#第2节　环境与指标)
- [Q8　StartupTimingMetric 的 TTID 与 TTFD 分别测量什么？](10-Benchmark.md#第2节　环境与指标)
- [Q9　Macrobenchmark CI 的指标与基线有哪些边界？](10-Benchmark.md#第2节　环境与指标)

#### 10.3　随机化与统计检验

- [Q10　性能 A/B 实验的随机化单元与暴露口径怎样确定？](10-Benchmark.md#第3节　随机化与统计检验)
- [Q11　分群 P90 或 P99 能否加权得到总体分位数？](10-Benchmark.md#第3节　随机化与统计检验)
- [Q12　SRM 为什么要先于性能指标检查？](10-Benchmark.md#第3节　随机化与统计检验)

#### 10.4　发布判断与可复现性

- [Q13　发版门禁检查哪些指标？](10-Benchmark.md#第4节　发布判断与可复现性)
- [Q14　如何用对照实验确认系统升级造成性能回退？](10-Benchmark.md#第4节　发布判断与可复现性)
- [Q15　性能回归的排除规则、噪声阈值与效应量如何定义？](10-Benchmark.md#第4节　发布判断与可复现性)
- [Q16　如何设计可复现的竞品性能对比？](10-Benchmark.md#第4节　发布判断与可复现性)
- [Q17　不同 Benchmark 分数何时可比？](10-Benchmark.md#第4节　发布判断与可复现性)
