# 第 32 章　APM采集器

[上一章](03-APM选型.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-专项采集与归因.md)

## 第1节　采集、排队与落盘

**Q1: [learning] 大规模 APM SDK 的端侧设计应守住哪些边界？**

“千万级 DAU”不会让单台手机的队列自动变大，它改变的是发布风险：一个只在 0.1% 设备出现的采集器回归也覆盖大量用户。没有随机错峰的重试会在同一时刻形成请求峰值。目标范围过宽的远程指令会迅速消耗系统预算和用户流量。端侧要同时控制单进程开销、跨进程一致性和一次配置或版本发布能影响的设备范围。

全链条共享三条硬约束：

1. **业务线程不等待**：编码、文件、压缩、加密和网络都转到后台；入口延迟仍要测量并配置降级。
2. **资源有界**：内存、文件、重试和重样本都设置上限，避免故障期间无界增长。
3. **故障证据独立保留**：高优先级故障证据有独立容量，不能被普通指标淹没。“业务线程不等待”不等于每次调用都有严格常数耗时——对象分配、CAS 竞争、缺页都可能造成少量高延迟调用，所以要在低端机实测入口 P50/P95/P99.9 并给主线程路径设自动降级。

执行机制随约束走：SDK 按采集、准入缓冲、编码、本地 spool、上传调度、指令控制、自我保护分层，各层限制各自的风险。断路器在某类操作持续超预算或失败时拒绝对应低优先级工作、冷却后半开探测。内存自保不能只靠 low-memory callback——Android 14 起不再向 App 发送 `TRIM_MEMORY_RUNNING_MODERATE/LOW/CRITICAL`（AAOS13 的 `ComponentCallbacks2` 仍有这些常量，属版本差异），要以自己的字节预算、heap headroom 和固定窗口内队列峰值为主。自监控数字要写清分子分母：“SDK CPU 占比 1%”必须说明分母是进程 CPU 还是全部 SDK 线程，否则两个 1% 不可比。

<!-- 来源：05-observability/04-apm-architecture.md · Q1 -->

**Q2: [learning] trySend 代表无锁吗？**

`trySend()` 保证调用方无需挂起等待，API 没有承诺无锁、有限步完成或固定延迟上限。

1. 默认 `SUSPEND` 策略下，有界缓冲区满且没有接收者时发送失败。通道已关闭也会失败，分别统计容量和生命周期问题。
2. 采用 `DROP_OLDEST` 或 `DROP_LATEST` 时，成功返回仍可能丢弃旧元素或本次元素。不能直接用成功次数统计交付量。
3. 发送失败不会触发 `onUndeliveredElement`，失败分支自行回收和计数。内存预算还应限制单个事件大小。

<!-- 来源：05-observability/04-apm-architecture.md · Q2 -->

**Q3: [learning] 本地 spool 为什么要单写者并只上传 sealed 文件？**

多个线程或进程并发写同一活动文件会让文件尾部随时处于半条记录状态，恢复器无法判定边界。单写者方案由一个 spool worker 串行执行编码、分片、游标提交和文件轮转，把一致性简化成状态机：`IN_MEMORY → ACTIVE → SEALED → UPLOADING → ACKED → DELETED`（另有 `EXPIRED`/`CORRUPT` 出口）——active 分片仍在写入，sealed 分片已提交并停止修改，上传 worker 只读 sealed 文件。

进程被杀的处理由此推出：App 被杀后下次启动修复 `ACTIVE`、继续上传 `SEALED`、把中断的 `UPLOADING` 恢复成可重试。crash handler 不能负责“清空整个队列”——Java handler 里锁与堆可能已损坏、native signal handler 只有 async-signal-safe 集合、LMK/force-stop/掉电没有清理回调，所以 crash 前的 breadcrumb 要持续写入预分配区域，handler 只追加最小头或设置 crash marker 后交还默认终止链。

多进程隔离：每个进程启动时生成新的 `process_instance_id`（PID 重启后会复用，不能单独当持久标识），使用自己的 active queue 与 spool 目录（`files/apm/spool/<process-name-hash>/<process-instance-id>/`）。上传协调者固定在主进程或专用诊断进程，扫描其他进程的 sealed 文件，其他进程只负责 seal 并发轻量 IPC 通知（通知丢失由下次扫描补上）。多进程提交 WorkManager 用 `RemoteWorkManager`。上传侧用 unique work 加幂等 `batch_id`（服务端对同一批次即使重复提交也只确认一次），重试按响应区分——429/503 尊重 `Retry-After`、schema 类 4xx 隔离不再重试。错峰用每设备在允许窗口内选择、配置周期内保持稳定的随机偏移，避免“每 15 分钟整点”让大量客户端同时请求。

<!-- 来源：05-observability/04-apm-architecture.md · Q3 -->

**Q4: [learning] mmap 日志如何处理崩溃、一致性与 SIGBUS？**

mmap 只是一种缓冲与访问方式：它把文件页面映射进进程地址空间，已驻留的热页可减少逐条 `write()` syscall，但首次访问仍可能触发缺页，修改后的脏页仍由内核经 file cache 与 writeback 回写存储。没有显式提交点时，进程 crash 后内核仍存活并不构成 Java API 的持久性契约。需要承诺的记录必须有显式提交点。

`MappedByteBuffer.force()` 请求把映射区已修改内容写回存储。它不是跨记录事务或断电耐久保证。

调用可能执行同步 I/O，只能在 spool worker 上按批调用。`FileChannel.force()` 也不替代 mapped buffer 自己的 `force()`。`ftruncate()` 扩展文件长度时文件系统可能只创建 sparse region，后续写 `MAP_SHARED` 页面若空间耗尽，进程可能收到 `SIGBUS`——Mars 与 Logan 的实现都先写零或填充预分配、映射失败退回普通 buffer。生产实现要在 worker 上检查可用空间、完整预分配小而固定的 active 文件，mapping 存续期间禁止其他线程或进程 truncate、替换底层文件，并对 ENOSPC、只读文件系统、checksum 失败分别计数。

恢复能力来自文件格式而不是 mmap API：A/B 双 superblock（magic、format_version、generation、committed_offset、checksum）加 record（length、sequence、payload、checksum），单写者先写完整 record 与 checksum、再更新下一代 superblock。启动扫描只接受长度合法、checksum 正确的 record，遇到尾部半条记录停在前一个有效 offset。4 字节游标更新不是跨 crash 的事务——文件系统写入粒度与回写顺序都可能影响结果，恢复器要能接受“数据写了但游标没写”“游标较新但尾部校验失败”等组合。纯 Java 还要注意 mapping 生命周期：关闭创建 mapping 的 `FileChannel` 不会让 `MappedByteBuffer` 立即失效，公开 API 也没有可依赖的同步 unmap——可控方案是长期复用一块很小的 active journal，把已提交 block 复制成 sealed 文件后再复用。

<!-- 来源：05-observability/04-apm-architecture.md · Q4 -->

**Q5: [learning] 普通应用远程采集 trace 或 heap dump 有哪些边界？**

远程指令不会提升应用的系统权限。采集范围取决于平台接口、应用身份、用户授权与可承受的性能开销。

1. 应用可写 trace 标记，也可用进程内 Perfetto SDK 采集自定义数据。API 35 起可向 `ProfilingManager` 请求采集，API 36 起可注册系统触发器，实际产物受系统限制。
2. `Debug.dumpHprofData()` 只能转储本进程，可能触发 GC 并暴露敏感数据。优先端侧分析，只上传必要摘要。
3. 执行前核验签名、版本、有效期、用户授权与设备能力。先持久化触发计数和资源预算再启动，防止崩溃重启后反复执行。远端开关不能放宽本地上限。

<!-- 来源：05-observability/04-apm-architecture.md · Q5 -->

## 第2节　网络阶段与样本

**Q6: [learning] 网络 APM 如何建模重试与 HTTP/2 事件？**

“无侵入”只指业务开发者不必在每个接口旁手写计时代码，采集器仍集中在五类位置之一：HTTP 语义层（OkHttp `Interceptor`、Cronet 回调）、客户端事件层（OkHttp `EventListener`、Cronet metrics）、构建期插桩层（AGP Instrumentation API 加 ASM 改字节码）、Native 动态链接层（PLT/GOT Hook）、系统与内核层（TrafficStats、BPF）。各层观测对象不同，能回答的问题也不同——语义层看得到状态码但分不出 DNS 与 TLS 边界，内核层看得到 UID 字节但看不到 TLS 内的 URL。

失真的根源是“HTTP 请求、DNS 查询、建连尝试、socket”不是一一对应：一次调用可能复用连接、一次解析可能并行尝试多个地址、HTTP/2 与 HTTP/3（QUIC）允许多个 stream 共享连接。样本要拆成四条相互关联的记录：`call`（业务发起的一次调用）、`dns_span`（一次解析区间，可零或多次）、`route_attempt`（对某 IP、端口、代理的一次连接尝试）、`exchange`（一轮实际发送的 request/response，重定向、鉴权挑战和故障恢复都会产生新 exchange）。关联键取自同一客户端实例的事件，底层 socket 数据还原不了 stream 时只保留连接维度关联并写入可信度。`attempt_count` 这类含糊字段应拆成 `route_attempt_count`、`exchange_count`、`retry_decision_count` 与 `follow_up_count`。

<!-- 来源：05-observability/04-apm-architecture.md · Q6 -->

**Q7: [learning] OkHttp EventListener 有哪些事件序列例外？**

四类例外都会让线性假设失效：连接复用时代理选择、DNS 和 connect 事件可能全部缺席。retry 与 follow-up 会重复产生事件序列，且 `requestFailed`、`responseFailed` 都不必然终止整个 call。`Expect: 100-continue` 与 duplex body 会让 body 事件与其他事件交错。除取消外事件通常顺序发生，但 `canceled` 可与其他回调并发甚至晚于 `callEnd`。

应对方式是 per-call listener：每个 Call 独占一个监听器实例，按事件顺序维护状态，每次 `requestHeadersStart` 新建一个 exchange，使 `requestFailed` 或 `responseFailed` 之后的恢复不会覆盖上一轮的数据。`connectEnd` 与 `connectFailed` 依靠地址、端口和代理找回对应 route，已有 API 无法唯一配对时保留原始时间线并标记配对可信度低。状态修改用 per-call 私有锁且锁内不做 I/O，回调必须快速返回、不抛异常、不修改参数。注册必须用 `eventListenerFactory(...)` 让每个 Call 获得独立实例。`eventListener(listener)` 会在并发调用间复用同一实例，只适合没有 per-call 可变字段的监听器。语义层（Interceptor）与事件层通过 `Request.tag()` 中不含用户信息的 request id 关联。

版本边界：OkHttp 4.3 以前 `responseHeadersStart` 在客户端准备读取 header 时就过早触发，4.3 起才表示服务端响应 header 开始返回——旧版本不能沿用基于它的 post-send wait 算法。

<!-- 来源：05-observability/04-apm-architecture.md · Q7 -->

**Q8: [learning] 网络阶段时延怎样计算？**

按同一次连接尝试或请求交换配对事件，用单调时钟相减。阶段缺失就记缺失，连接复用不能按零耗时新建连接解释。

1. HTTPS 的 `connectStart` 到 `connectEnd` 通常包含 TLS。单独统计 TLS 时不要重复相加，代理隧道还会影响握手前的区间。
2. `requestHeadersStart` 到 `responseHeadersStart` 是 OkHttp 回调之间的区间。回调语义随版本变化，不能直接当作线上首字节到达时间。
3. 仅在发送结束点明确且响应未交错时计算发送后等待。双工、100 Continue、其他 1xx 响应无法可靠配对时保留原始顺序和缺失原因。

<!-- 来源：05-observability/04-apm-architecture.md · Q8 -->

**Q9: [learning] 不同 Android 网络栈的 APM 覆盖有何边界？**

没有一种手段是通用兜底，每条通道的能力上限由它的入口决定，选型按覆盖率和风险推进。

`HttpURLConnection` 与 `java.net.URL` 定义在 libcore 的 boot classpath 里（AAOS13 树中 `libcore/ojluni/src/main/java/java/net/` 已核对存在），应用无法修改，只能在构建期用 AGP Instrumentation API 加 `AsmClassVisitorFactory` 改字节码：`openConnection()`、`openConnection(Proxy)`、`openStream()` 三个 method descriptor 必须分别匹配替换成静态桥接（原 receiver 成为静态方法第一个参数），只 Hook 无参重载会漏掉代理重载和 `openStream()`。桥接层所在包必须排除出插桩范围，否则桥接再次调用 `openConnection()` 会递归。它没有 DNS/TLS 回调——`connect()` 返回不等于纯 TCP 完成，`getInputStream()` 可能同时建连、写请求、读响应头，不能从几个 Java 方法时间点伪造完整协议阶段。

Cronet 应优先用官方 `RequestFinishedInfo.Metrics`（DNS、connect、SSL、sending、TTFB 等），用 `addRequestAnnotation()` 放入不含敏感信息的 request id 关联。QUIC 字段语义要显式区分：`connectEnd` 在 TCP 与 SSL 完成之后、QUIC 0-RTT 下甚至可能晚于 `sendingStart`。QUIC 的 `sslStart/sslEnd` 与 `connectStart/connectEnd` 对齐、不能相加。socket reuse 为 true 时 DNS、connect、SSL 为空。redirect 字节数是否累计在文档内部口径不一致，应按实际 provider 做契约测试而不是自行决定。

Native 层优先接库的稳定回调。PLT/GOT Hook 只对经过动态符号入口的调用有效（`getaddrinfo`、`connect`、`send`、`recv`、`SSL_write` 等），而 Cronet 常把 BoringSSL 与网络栈静态链接、自研库可能隐藏符号或直接 syscall，覆盖率可能很低——`SSL_write` 的输入长度不等于链路发送字节，`send`/`recv` 也看不到内核 TCP 重传。eBPF 需要加载与 attach BPF 程序的 capability、SELinux 域和文件权限，量产三方应用通常不具备，可行场景限于 ROM、企业专管设备、root 或工程机诊断、CI 实验室。即使拿到 UID 流量与 TCP RTT，也无法从 TLS 密文恢复 URL、header 或 stream。

<!-- 来源：05-observability/04-apm-architecture.md · Q9 -->

**Q10: [learning] 网络 APM 如何在样本创建前脱敏？**

先归一化，再生成样本。原始字段进入事件对象后可能被日志、落盘队列或崩溃附件复制，等到服务端再脱敏无法保护这些副本。

1. 用路由模板替换动态路径，未知路由只保留允许的主机和低基数分类。默认丢弃查询值与 fragment。
2. 请求头按允许清单提取，排除授权、Cookie 和设备标识。正文默认只记录经过校验的类型和大小。
3. 确需采样时限定接口、数据结构和字节上限，完成字段级脱敏并核查授权。普通哈希仍可能关联用户。

<!-- 来源：05-observability/04-apm-architecture.md · Q10 -->

## 第3节　崩溃与内存异常

**Q11: [learning] 崩溃 SDK 如何兼容默认异常处理器？**

Android 的默认终止链由 `RuntimeInit.commonInit()` 安装的两层处理器组成：`LoggingHandler` 作为 VM 内部的前置处理器输出 fatal 日志，`KillApplicationHandler` 作为 `Thread` 的默认处理器向 ActivityManager 报告崩溃并终止进程（AAOS13 源码核对，`frameworks/base/core/java/com/android/internal/os/RuntimeInit.java`）。应用的 `setDefaultUncaughtExceptionHandler()` 只替换第二层，APM 安装前必须保存当前 default handler 并在采集结束后调用它——否则系统拿不到崩溃报告、终止链被截断。

崩溃当下堆与锁可能已经损坏，handler 里只写字段受限、有字节上限的 envelope（magic、schema version、时间、线程、异常类型和预存 breadcrumb 的序号），栈序列化限制深度与总字节数。同步等待设很小的硬超时，绝不打开数据库、压缩或发网络请求，冷启动后再校验 checksum、补齐符号化字段并上传。用 CAS 防止采集器重复进入，`previous` 链成环或重复崩溃时立即终止进程。

多 SDK 各自接管的问题：后安装者覆盖先安装者，即使每家都保存 `previous` 仍可能出现 A 到 B 再回 A 的循环链、多个 handler 依次等待 I/O 超过系统容忍、某个 handler 捕获异常后返回截断终止链，或 SDK 延迟初始化在启动检查之后悄悄覆盖。工程上指定统一负责者：由应用的 stability hub 安装唯一代理并保存系统 default handler，自研 sink 只读内存事件或有界存储，第三方 SDK 优先选“不接管 handler”的回调模式，无法关闭接管时固定初始化顺序并在启动后校验 handler 的对象身份。

<!-- 来源：05-observability/04-apm-architecture.md · Q12 -->

连续安装两个采集器，分别模拟前一个处理成功、抛异常和重复初始化。检查每次崩溃只转交一次，避免处理器互相调用形成递归。

<!-- 来源：05-observability/04-apm-architecture.md · Q11 -->

**Q12: [learning] Native crash signal handler 里允许做哪些操作？**

处理 SIGSEGV 等故障或 abort() 引发的 SIGABRT 时，堆、锁或栈可能已经损坏，handler 只允许 async-signal-safe 操作：读取 `siginfo_t`（信号原因与 fault address）、`ucontext_t`（寄存器上下文）和当前 tid，把定长结构写入预先打开的 pipe 或 socket，或通知 Crashpad handler。

`malloc/new`、STL 扩容、普通日志与 JSON、`pthread_mutex`、JNI 回调、数据库操作、在未知栈状态下调通用 libunwind、直接上传网络，都可能在已损坏的运行时里二次崩溃。完整 unwind、maps 读取和 minidump 生成应交给外部进程：Crashpad 的设计把客户端与独立 handler 进程分开，客户端预先注册，崩溃时只通知异常上下文的位置，handler 进程读取目标进程写 dump——进程外设计少依赖已损坏的堆和锁，但 handler 进程的启动、注册、权限与生命周期要在正常运行期准备好。客户端最后应恢复或转交系统 signal 处理语义，让 debuggerd 与 tombstoned 继续生成系统证据。自研 handler 吞掉 signal 会同时损失系统 tombstone、Android Vitals 的原因分类和后续 SDK 的处理机会。

共存与符号化边界：与前一个 handler 共存要处理 `SA_SIGINFO` 回调签名、signal mask、`SA_RESETHAND`、备用栈与重入，同步产生的 `SIGSEGV`/`SIGBUS` 被 `SIG_IGN` 忽略后通常会再次触发。符号化依赖每个 `.so` 的 build id——只按 version name 选择符号，遇到热修复或重打包会匹配到错误版本，而符号化错了调用栈看起来仍然完整。

**Q13: [learning] 普通 App 如何获取系统 ANR 证据？**

Android 11（API 30）起可查本应用的 `ApplicationExitInfo`。先看 `REASON_ANR`，再读取可能存在的线程转储。进程从 ANR 恢复后因其他原因退出，记录也可能附带较早的 ANR trace。

1. 普通应用无法直接读取 `/data/anr`。AAOS 13 中 ART 的 SignalCatcher 通过 `sigwait()` 接收 SIGQUIT，注册普通信号处理器不能可靠替代它。
2. 主线程 watchdog 可在卡顿期间采栈，无法取得系统所有超时上下文。系统超时类型和证据解读见 [ANR 与系统诊断](../03-系统性能/06-ANR诊断.md)。

<!-- 来源：05-observability/04-apm-architecture.md · Q13 -->

**Q14: [learning] GWP-ASan 检测什么？**

GWP-ASan 是 Native 堆内存错误的抽样检测器：随机抽取少量 allocation 放入由 guard page 隔离的区域，只有释放后访问或越界读写命中受保护区域时才会触发 fault，从而以很低的 CPU 开销取得真实错误现场。它不要求重编译第三方 Native 库，只做检测、不提供内存安全防护。

应用可用 manifest 的 `android:gwpAsanMode` 控制 GWP-ASan。默认行为随 Android 版本变化：Android 13 及更早默认关闭。

Android 14 起默认启用 Recoverable GWP-ASan，命中后记录 tombstone 并尝试继续运行，后续仍可能崩溃。显式 `always` 则启用不可恢复模式。检测到错误后进程会终止。Recoverable fault 的 `SIGSEGV` 不调用应用自定义 signal handler。APM 应保留系统 tombstone、错误类型与模块 build id，不要自行接管系统 handler 来尝试恢复进程。

<!-- 来源：05-observability/04-apm-architecture.md · Q15 -->

<!-- 官方核验：https://developer.android.com/ndk/guides/gwp-asan -->

**Q15: [learning] OOM 监控如何区分耗尽资源并预采样证据？**

"OOM"只是结果名的一部分：Java heap（`OutOfMemoryError` 与 GC 频繁回收少）、Native/graphics 内存、FD 表、线程、虚拟地址空间和系统低内存 kill 的失败路径与证据各不相同，先区分失败资源才能选择有效证据，也不能把所有线程创建失败都标成 Java heap OOM。

各资源的可观测信号与误判点：FD 耗尽表现为 `open`/`socket`/`dup` 返回 `EMFILE`，预警阈值应按当前用量与 `RLIMIT_NOFILE` 的比例计算并保留 FD 类型分布，固定写“超过 1024”不适配不同设备。线程耗尽表现为 `pthread_create` 返回 `EAGAIN` 或 Java 建线程失败，要看线程创建速率、池大小与排队深度而不是瞬时总数。VMA 风险在 32 位进程更早暴露（有限地址空间要同时容纳 `.so`、JIT 代码、线程栈与图形映射），64 位进程很大的 `VmSize` 可能只是预留地址范围、不代表物理内存驻留。系统低内存 kill 由用户态 lmkd 结合 PSI 与 `oom_score_adj` 选择目标（AAOS13 树含 `system/memory/lmkd`），且无回调地消失还可能来自 force-stop 或掉电。

预采样是唯一可靠路径：正常运行期按前后台与业务阶段低频、错峰读取 `/proc/self/status` 的 `VmRSS`、`VmSize`、`Threads`，结合 `Debug.MemoryInfo`。统计 `/proc/self/fd` 数量并在诊断抽样中解析类型。记录线程创建速率与队列等待。资源接近限制后要降低采样频率、停止高成本分类——继续频繁扫描 `/proc` 或抓 heap dump 可能成为压垮进程的额外负担。RSS/FD/线程数在崩溃现场应使用崩溃前最近一次采样，而不是在 signal handler 里临时扫描。

<!-- 来源：05-observability/04-apm-architecture.md · Q16 -->

**Q16: [learning] Crash SDK 怎样拆分捕获、存储与上报？**

崩溃发生时当前线程、堆、锁与文件描述符都不可信，现场只做最小记录：Java 路径在自定义 UncaughtExceptionHandler 里写摘要并保存、在 finally 中调用前一个处理器维持平台退出链。Native 路径只允许异步信号安全操作与预分配内存，寄存器与线程现场交给成熟 SDK 生成 minidump。网络请求、数据库事务和复杂序列化都不属于崩溃现场，进程退出后由下次启动或健康辅助进程补充设备与版本信息再上传。

四个阶段按顺序协作：

1. **捕获**：崩溃现场只做最小记录。Java handler 保存摘要并在 finally 中调用前一个处理器；Native signal handler 只做异步信号安全操作，寄存器与线程现场交给成熟 SDK 生成 minidump。
2. **序列化**：把摘要（`crash_id`、schema 版本、异常或信号、进程线程、构建标识、栈顶帧、采样策略版本）与附件（完整堆栈、minidump、受限日志片段）分开演进；附件记录类型、字节数与内容摘要。
3. **持久化**：健康窗口使用“临时文件 → fsync → 原子重命名”，每进程独立目录，损坏文件进隔离区。SQLite 只用于恢复后的状态索引，不能作为崩溃现场唯一写入路径。
4. **上报**：由下次启动执行，先传摘要，再按服务端策略传附件，确认后回收本地文件。服务端用 `crash_id` 与附件摘要幂等去重；fatal 与 non-fatal 分开统计。

<!-- 来源：05-observability/04-apm-architecture.md · Q17 -->

**Q17: [learning] 多进程 Crash 如何归集？**

普通 `android:process` 子进程各自安装幂等的捕获模块、写以稳定进程角色命名的独立文件，但只让主进程或专用上传进程拉取配置并执行网络上传。配置由主进程写版本化只读快照供其他进程读取。进程 ID 只在一次生命周期内有效，事件 ID 用预生成 ID，或用“无法还原原始安装标识的派生值 + 单调时间 + 构建标识”组合并在服务端检测冲突。

isolated 进程（`android:isolatedProcess="true"`）没有应用权限、不能直接访问应用私有状态或发起网络上传，即使它来自同一个 APK：可行设计是由宿主经受控 IPC 平时收集有限诊断数据，进程退出后用 `ApplicationExitInfo` 按进程名、UID、时间与退出原因补齐记录。隔离进程崩溃后无法保证 Binder 继续执行，不能把收尾保存寄托在崩溃后的跨进程调用上。WebView 渲染进程由系统管理，不能安装普通采集器，宿主只能经 `onRenderProcessGone` 一类回调观察退出并决定是否销毁重建 WebView（API 边界见 APM 邻居文档）。动态特性模块跟随应用 `versionCode` 管理，崩溃记录记已安装 split 与实验配置，不虚构独立的模块版本。

<!-- 来源：05-observability/04-apm-architecture.md · Q18 -->
