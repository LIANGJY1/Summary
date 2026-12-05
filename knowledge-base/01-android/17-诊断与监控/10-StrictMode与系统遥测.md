# StrictMode 与系统遥测

> 合并 StrictMode、进程退出记录、启动历史与 Statsd。

## 第一章 StrictMode

**Q1: [learning] StrictMode 的 ThreadPolicy 与 VmPolicy 各管什么范围？在 Application.onCreate() 里 setThreadPolicy() 之后，线程池里的磁盘操作为什么检测不到？**

`ThreadPolicy` 只作用于调用 `StrictMode.setThreadPolicy()` 的那条 OS 线程——它不是“主线程策略”，常见写法覆盖主线程只是因为 `onCreate()` 恰好运行在主线程。线程池、Binder 线程和手工创建的线程不会自动继承这份 Java 线程策略，需要各自安装。`VmPolicy` 由 `setVmPolicy()` 安装到进程级静态状态，进程内各线程触发对应检查点时都受约束。两条机制细节（AAOS13 `StrictMode.java` 核对）：每次 `setThreadPolicy()`/`setVmPolicy()` 都会整体替换现有策略。

Builder 启用了 detector 却未显式配置 penalty 时，`build()` 自动补上 `penaltyLog()`。`setThreadPolicyMask()` 会同时更新 libcore `BlockGuard` 的 Java policy 与 Binder native 层保存的策略 mask。多进程方面，`android:process` 创建的进程会重新运行 `Application.onCreate()`，策略与违规限流状态各进程独立。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q36 -->

**Q2: [learning] StrictMode 的磁盘与网络检测点在哪里？为什么 SharedPreferences 后台加载 XML 时主线程卡住、却不报 DiskReadViolation？**

检测点不是拦截每个系统调用，而是 framework 与 libcore 预埋的检查点：`detectDiskReads()`/`detectDiskWrites()` 通过当前线程的 `BlockGuard.Policy` 接收 `onReadFromDisk()`/`onWriteToDisk()` 回调，`detectNetwork()` 走 `onNetwork()`，`detectUnbufferedIo()` 走 `onUnbufferedIO()`（AAOS13 libcore 源码核对），资源只有接入 `CloseGuard` 并调用 `open()`/`close()`/`warnIfOpen()` 才参与泄漏检测。

`SharedPreferences` 是典型盲区：`SharedPreferencesImpl` 在后台线程加载 XML，主线程 getter 只是等待加载完成——磁盘 syscall 不在主线程，主线程 StrictMode 不会产生 `DiskReadViolation`，但界面仍因等待而卡住，此时要看 Perfetto 的线程状态与工作线程 I/O。同类边界还有：直接从 native 代码发起、未经过检查点的 syscall 可能绕过检测。主线程用 `Future.get()` 等待后台 I/O 时检查点在工作线程。检测到磁盘访问不代表该访问一定慢。

`detectExplicitGc()`（显式 `System.gc()` 检查）在 Android 13 是 `@hide`/`@TestApi`（AAOS13 源码与 API 表核对），材料按 Android 17 口径为 API 34 起对 SDK 公开——在 Android 13 上不能直接调用。`noteSlowCall(name)` 只标记调用点、没有耗时阈值，要知道耗时用 trace section 加 Perfetto。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q37 -->

**Q3: [learning] StrictMode 的 penalty 各是什么语义？用 penaltyListener 记录违规时为什么要用独立 Executor？**

penalty 决定违规被检出后的处理：

- `penaltyLog()`：通过 logger 输出违规，相同调用栈指纹会限流。
- `penaltyDeath()`：ThreadPolicy 下在处理末尾抛 `RuntimeException`；VmPolicy 下调用 `killProcess()` 退出。
- `penaltyDeathOnNetwork()`：启用 `detectNetwork()` 后在其他 penalty 之前直接抛 `NetworkOnMainThreadException`，只想记录就不要同时启用。
- `penaltyListener(executor, listener)`：把原始 `Violation` 交给指定 Executor（Executor 参数必填，AAOS13 公开 API 核对）。
- `penaltyDropBox()`：经 ActivityManager 写入系统诊断存储。
- `penaltyDialog()`/`penaltyFlashScreen()`：面向交互式调试。

listener 机制里，回调执行期间 StrictMode 会临时放开回调线程的 ThreadPolicy，避免 listener 内部的日志、入队等操作再次触发自身形成递归，但队列消费与 Executor 生命周期仍由应用负责——回调里不要同步上传网络或做重型符号化，堆栈与明文数据也可能含敏感信息。另一个读数边界：带 Looper 的线程上记录的 `durationMillis` 是从违规时刻到 Looper 完成本轮工作之间的时间，可能包含违规操作后的其他同步代码，不是磁盘 syscall 的精确耗时。同一 Looper 循环的记录数量有上限，日志条数不能当成违规发生次数。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q38 -->

**Q4: [learning] 应用堆栈里出现“发生在 system_server 的 DiskReadViolation”是怎么回事？用 allowThreadDiskReads() 临时放行时要注意什么？**

这是 ThreadPolicy mask 随同步 Binder 调用传播的结果：`setThreadPolicyMask()` 同时更新 BlockGuard 的 Java policy 与 Binder native 层的 mask，发起同步 Binder 调用时 mask 随事务到达服务端 Binder 线程。

服务端触发违规后 `PENALTY_GATHER` 把 `ViolationInfo` 放进 `gatheredViolations` 这个 ThreadLocal，`Parcel.writeNoException()` 把收集到的违规写入 reply——AAOS13 源码核对为最多写前 3 条、每条栈约截断到 20 kB——调用方 `Parcel.readException()` 再经 `readAndHandleBinderCallViolations()` 补上本地调用栈并交给调用方当前策略处理。所以 IPC 间接执行的 I/O 会出现在应用堆栈里。

这套传播只覆盖 ThreadPolicy，远端进程的 VmPolicy 不传播，回传信息也不包含 Binder 调用本身的耗时。临时放行方面：`allowThreadDiskReads()` 只清除 disk-read 检测位，`allowThreadDiskWrites()` 同时清除 disk-write 与 disk-read 位（AAOS13 的 `allowThreadDiskWritesMask()` 实现核对，因为写文件通常伴随读取元数据）。返回值是放行前的完整策略，必须在 `finally` 中恢复，异常、提前返回和嵌套调用都不能让线程永久处于宽松状态。

放行不会让操作更快，注释应写明数据量上限、调用阶段和无法异步化的原因。自动化测试安装策略时，`@Before` 运行在测试线程、直接调用只改变测试线程，要用 `runOnMainSync` 切到应用主线程。依赖 GC 与 finalization 时序的 VmPolicy 违规不适合直接做确定性断言，适合先收集证据。

<!-- 来源：05-observability/02-online-diagnostics.md · Q8 -->

**Q5: [learning] StrictMode 能证明“主线程发生了磁盘操作”吗？能测出这次 I/O 花了多久吗？为什么不能反射替换 CloseGuard 的 reporter 做长期监控？**

StrictMode 能证明触发、不能测时长。AAOS13 源码核对：`BlockGuardOs` 在 `open`、`read`、`write`、`fsync`、`stat`、`rename` 等 libcore OS 操作前调用线程策略的 `onReadFromDisk()`/`onWriteToDisk()`，所以 StrictMode 回答的是“这个受监控线程是否触发了磁盘操作”，它不测量存储设备完成一次请求的时间。调用发生时数据可能已在页缓存，耗时也可能短于一次帧预算，主线程告警要关联 FrameTimeline 和用户操作后再定优先级。两个使用边界：`setThreadPolicy()` 只作用于调用它的线程，只在主线程安装不能声称覆盖全部工作线程。`detectUnbufferedIo()` 从 API 26 提供、`detectLeakedSqlLiteObjects()` 从 API 9 提供（AAOS13 均已核对存在），适合 debug、自动化测试与内测包，生产开启要先评估成本。

`CloseGuard.setReporter()` 在 AAOS13 仍标记为 `@hide`（已核对），普通应用没有稳定的公开调用契约。反射替换 reporter 会同时引入 non-SDK 限制和版本兼容风险。长期监控应使用公开的 StrictMode VM policy（`detectLeakedSqlLiteObjects()`、`detectLeakedClosableObjects()` 等）并限制在测试与受控诊断场景。

## 第二章 进程退出、启动历史与 Statsd

### 第一章 进程退出记录

**Q6: [learning] API 30 的 ApplicationExitInfo 能回答什么、不能回答什么？读取时有哪些边界？**

`ApplicationExitInfo` 是进程退出后留在系统里的历史记录，能补上异常处理器来不及写完的证据，解释 LMK、信号退出、用户强停等非 Crash 退出。它不是实时崩溃回调，只能在后续进程读取，记录与 trace 都可能缺失。

使用边界：

1. **历史性与容量**：通过 `ActivityManager.getHistoricalProcessExitReasons()` 查询近期记录。AAOS13 的 `AppExitInfoTracker` 以 30 分钟间隔把内存状态落盘，`config_app_exit_info_history_list_size` 默认每包 16 条——两者是系统实现细节而非公开契约，写盘前重启可能丢记录，应用仍要保留自己的启动标记与最小崩溃记录。
2. **trace 可能为空**：`getTraceInputStream()` 的数据在全局环形缓冲中，可能被其他应用的新记录覆盖而返回 `null`。Android 12（API 31）起 `REASON_CRASH_NATIVE` 可能返回 tombstone protobuf。进程 ANR 后恢复、后来因别的原因退出时，该记录仍可能附带早先的 ANR trace，原因码与 trace 内容要分别判断。
3. **采样值**：`getPss()` 是按比例分摊共享内存后的驻留量、`getRss()` 是全部驻留物理内存，都是系统最近一次采样，可能为 0，不是死亡瞬间快照。

版本边界：REASON 常量随版本变化，AAOS13（API 33）定义 15 个 `REASON_*`（0–14），Android 14 起新增 `REASON_PACKAGE_UPDATED` 与 `REASON_PACKAGE_STATE_CHANGE`，材料按 Android 17 核对为 17 个（0–16），持久化协议不要写死常量数值。重启后消费记录要按 `processName`、`timestamp`、`reason`、`status` 去重，避免每次启动重复上报同一条历史记录。

<!-- 来源：05-observability/02-online-diagnostics.md · Q21 -->

**Q7: [learning] ApplicationExitInfo 的 reason 与 status 怎么解释？哪些 reason 容易误判？**

`reason` 是系统分类主字段，`status` 的含义取决于 `reason`：进程自行 `exit()` 时保存退出码，因操作系统信号结束（`REASON_SIGNALED`）时保存信号编号。易误判点：`REASON_USER_REQUESTED` 覆盖“设置中强行停止”与“从最近任务移除”等多种入口，且 Android 14 / API 34 之前包更新也用它（API 34 才加入 `REASON_PACKAGE_UPDATED` 与 `REASON_PACKAGE_STATE_CHANGE`，跨版本报表必须按 API 级别解释）。`REASON_USER_STOPPED` 指多用户设备上的系统用户或工作资料被停止，与 Force stop 无关。低内存终止要先查 `isLowMemoryKillReportSupported()`，不支持的设备上表现为 `REASON_SIGNALED` + SIGKILL，即使支持，`REASON_LOW_MEMORY` 也只说明系统当时有内存压力、不能证明应用泄漏。`REASON_FREEZER` 自 API 33 公开（AAOS13 已具备），指 freezer 相关退出，不能用来命名某个厂商的后台管理功能。`REASON_UNKNOWN` 与一般 `REASON_SIGNALED` 信息不足，不能自动标“被安全中心杀死”。

细分原因 subreason 在平台源码中属隐藏信息，公开 API 没有读取入口。`description` 只是人工阅读文本且格式不保证稳定，服务端不能靠解析字符串恢复内部细分。AAOS13 源码中的公开常量集到 `REASON_FREEZER` 为止，`REASON_MEMORY_LIMITER` 与 `REASON_ANOMALY` 只以 API 10000 预览形式出现在在线参考中，覆盖 API 37 的数据协议不应提前引用。`pss`/`rss`（单位 kB）是系统最近一次采样，进程在采样前死亡时可能为 0——0 要标“不可用”，不插值，也不等于死亡时刻的精确内存。

<!-- 来源：05-observability/02-online-diagnostics.md · Q22 -->

**Q8: [learning] ApplicationExitInfo 的 trace 附件有哪些读取边界？**

四个边界决定消费方式。其一，trace 在独立的系统级环形缓冲区里，可能被包括其他应用在内的新记录覆盖，`getTraceInputStream()` 返回 `null` 属于允许结果。其二，常见内容是 ANR 线程转储文本，而 API 31 起 `REASON_CRASH_NATIVE` 可返回 protobuf 编码的 tombstone 流——两者格式不同，必须结合 `reason` 判断类型，不能把所有非空流当文本或都标成 ANR。其三，进程从 ANR 恢复后因其他原因退出时，先前的 ANR trace 会附在后一条记录上，实际 `reason` 与附件类型分别保存。其四，读取是 I/O 操作，应在后台按字节上限复制到私有临时文件、校验成功后再发布为待上传附件。超配额、解析失败与缺失都作为明确状态上报。

系统还可能稍后为已有记录补上 ANR trace：本地按来源指纹 upsert（存在则更新、不存在则插入），而不是“看过时间戳就永久跳过”，否则会漏掉后来出现的附件。隐私优先于字段完整度：ANR trace、tombstone 可能包含线程名、文件路径与内存片段，上传前限制字节数、验证格式、删除不需要的数据，无法可靠脱敏的附件不上传。

<!-- 来源：05-observability/04-apm-architecture.md · Q14 -->

**Q9: [learning] 用 ApplicationExitInfo 补采集崩溃与 ANR 证据时有哪些字段语义陷阱？Android 13 与 Android 17 的能力差在哪里？**

API 30 起可以通过 `ActivityManager.getHistoricalProcessExitReasons()` 读取当前 UID/包的历史退出记录（AAOS13 已核对存在），它是下次启动后的补充证据，不能替代进程内 crash handler。读取时的语义陷阱：

- `REASON_ANR` 的 trace 通常是系统 ANR 文本流，且流可能为空。
- API 31 起 `REASON_CRASH_NATIVE` 返回按 `tombstone.proto` 编码的 protobuf（AAOS13 源码已核对），不能按 UTF-8 文本解析。
- trace 位于全局环形存储，容量用完后覆盖较旧记录，其他应用的新记录也会占用这份容量。
- 进程发生 ANR 后恢复、再因其他原因退出时，退出记录仍可能带 ANR trace——trace 存在不等于 `reason == REASON_ANR`。
- PSS/RSS 是系统最近采样值，0 也可能表示来不及采样。
- `description` 是面向人阅读的说明，格式不保证跨设备版本稳定，不能当协议切片解析。
- 不支持 LMK report 的设备把低内存 kill 记为 `REASON_SIGNALED` 加 `SIGKILL`，这个组合只能标“可能 LMK”——`SIGKILL` 也可能来自 force-stop、shell 或其他系统策略。

版本差异：API 37 新增 `getAnrInfo()`（ANR 类型、超时时长等结构化信息），AAOS13 源码中不存在该方法，Android 13 只能用 reason 字段加 trace 文本。更早的 Android 8–10（API 26–29）连 `ApplicationExitInfo` 都没有，系统 ANR 与 LMK 对普通应用没有本地查询 API，只能用 watchdog 标疑似事件、用 heartbeat 与正常退出标记识别“非正常消失”并保留 unknown，系统级证据依赖 Vitals、bugreport 或厂商渠道。

<!-- 来源：05-observability/04-apm-architecture.md · Q19 -->

**Q10: [learning] 用 ApplicationExitInfo 补偿崩溃采集时，为什么同一事件可能被 SDK 和系统历史各记一次？怎么去重？**

getHistoricalProcessExitReasons()（API 30 起，AAOS13 已具备）返回有界历史，记录会被更近的退出淘汰。`getTraceInputStream()` 来自独立的系统级环形缓冲区，可能被包括其他应用在内的后续记录覆盖而返回 `null`。API 31 起 `REASON_CRASH_NATIVE` 可返回 protobuf 编码的 tombstone 流。同一退出因此可能同时被 Crash SDK 与系统历史发现。

去重要综合应用构建、进程名、相近发生时间、退出原因、SDK 事件 ID，以及可用的致命信号、Build ID 或栈顶帧，不能只拼“PID + 时间戳”——PID 会被系统复用。读取时机是下次获得运行机会时尽早读、限量入库，收到服务端确认前保留记录。发现可读 trace 时立即在字节上限内复制到私有目录并关闭流，不把系统侧流当长期归档。非空 trace 不覆盖实际 `reason`：进程可能从 ANR 恢复后又因其他原因退出，旧的 ANR trace 附在后一条记录上，实际原因与附件类型分别保存。

<!-- 来源：05-observability/02-online-diagnostics.md · Q20 -->

**Q11: [learning] getHistoricalProcessExitReasons() 的三个参数怎么用？历史容量有多大？**

`ActivityManager.getHistoricalProcessExitReasons(packageName, pid, maxNum)` 的三个参数分别限定包、进程和返回数量：

1. `packageName`：传 `null` 时匹配调用者 UID 下各包的记录；查询其他 UID 需要系统级 `DUMP` 权限。传具体包名时，通过 `BIND_EXTERNAL_SERVICE` 绑定的外部服务进程记录也可能被纳入。因此，主进程读到推送进程的 `REASON_LOW_MEMORY`，不代表主进程启动失败。
2. `pid`：传非 0 值时按进程 PID 过滤。PID 会被系统复用，不能单独作为事件 ID。
3. `maxNum`：限制返回记录数；传 0 表示返回系统当前仍保留的全部匹配记录。

返回结果按时间从新到旧排列。历史记录使用有界环形缓冲：AAOS 13 的 AOSP 资源 `config_app_exit_info_history_list_size` 默认每包保留 16 条，设备厂商可以覆盖；这是平台实现默认值，不是 SDK 对所有设备的保证。同一 PID 可能对应多条退出记录。查不到记录可能是缓冲淘汰、系统尚未记录、数据已清除或厂商实现差异，不能据此断定进程没有异常退出。

该查询通过 Binder 批量返回。应在应用可交互后交给后台 `Executor` 执行，避免把历史读取放到首帧关键路径。

**Q12: [learning] 进程消失了，怎么判断是应用崩溃还是被外部杀死？**

先对齐退出记录的进程、PID 和时间，再用日志查触发原因。单条 SIGKILL 记录只说明进程收到了终止信号。

1. **应用崩溃。** 查看 ApplicationExitInfo 的 Java 或 Native 崩溃原因，再对照 crash 日志、tombstone 或异常栈。
2. **内存压力。** 核对低内存退出记录与 lmkd 日志。Android 11 起可以查询 ApplicationExitInfo，部分设备只用 REASON_SIGNALED 与 SIGKILL 报告内存压力触发的退出。
3. **外部操作。** 将退出时间与 IDE 停止、强制停止或测试脚本的记录对照。

依据为 Android Developers 的 ApplicationExitInfo API 文档和 Android 13 车机样本。

### 第二章 启动历史

**Q13: [learning] ApplicationStartInfo 提供哪些系统侧启动信息，Android 13 设备上能用吗，读取时间戳有哪些陷阱？**

`ApplicationStartInfo` 是 Android 15（API 35）引入的系统启动记录，AAOS13（Android 13）上不存在该 API（本地核对 frameworks/base 无此类、system_server 无 `AppStartInfoTracker`），Android 10–14 仍需自建埋点。

它提供以下结构化字段：

- 启动原因 `getReason()`、启动类型 `getStartType()`（cold/warm/hot）与启动状态 `getStartupState()`；
- 进程名、PID 与 UID；
- launch、fork、bindApplication、`Application.onCreate`、first frame、fully drawn 等单调时间戳。

Android 16（API 36）增加 `getStartComponent()` 区分组件类型，API 35 上调用它必须先查版本。

读取陷阱按 Android 17 行为核对转写：历史列表 `getHistoricalProcessStartReasons()` 混有同应用其他进程与未完成记录，先按 PID 与进程名过滤再按 `LAUNCH` 取最新，不能无条件取第 0 项。时间戳 Map 的 key 可能缺失，不能把“未写入”当 0，也不能按常量编号排序——只有起止节点都存在且终点不早于起点，区间才有效。

平台没有 `FULLY_DRAWN` 状态，fully drawn 只是依赖应用调用 `reportFullyDrawn()` 的可选时间戳，首帧完成监听在 `FIRST_FRAME` 时回调、回调快照通常没有 `FULLY_DRAWN`，需要 TTFD 时应在上报后重新查询新副本。API 36 及以下 Service 启动的 `LAUNCH` 时间戳可能不准确（官方标注）。可用 21–30 的保留 key 经 `addStartInfoTimestamp()` 写业务时间点，兼容不同版本实现的做法是每个 key 首帧前只写一次、回读缺失就按缺失处理。

<!-- 来源：05-observability/02-online-diagnostics.md · Q24 -->

**Q14: [learning] ApplicationStartInfo 给启动样本补了什么？它和 TTID/TTFD、业务埋点是什么关系？**

它是 Android 15 / API 35 的系统侧启动记录（AAOS13 上不存在），提供进程身份（PID 与 package/real/defining 三类 UID）、启动 reason、冷/温/热类型、启动状态与单调时钟时间戳。价值是为每条启动样本补系统归因：冷启动从创建进程开始，温启动复用部分已保存状态，热启动把仍在运行的应用带回前台——同样首帧耗时，桌面图标冷启动、最近任务恢复与广播拉起的优化方向完全不同。

它不能定位慢代码，也不能替代平台 TTID/TTFD 或业务埋点：TTID 是系统收到启动 Intent 到首帧显示，TTFD 到应用调用 `reportFullyDrawn()`。业务首页可用、路由与异步数据完成仍要自己记录。公开 start reason 覆盖 launcher、broadcast、push、job 等。API 36 加 `getStartComponent()` 区分 Activity/Service/Broadcast/Provider，API 35 只能按 reason 粗分并接受较低分类精度。`getIntent()` 已移除 extras 且不应直接上传，上报只走白名单映射的 route 与 entry scene。

<!-- 来源：05-observability/02-online-diagnostics.md · Q25 -->

**Q15: [learning] 读 ApplicationStartInfo 时为什么先看 startupState 再看 startType？时间戳相减要满足什么条件？**

历史查询可能包含尚未完成的启动记录：`STARTUP_STATE_STARTED` 只保证身份/原因字段与 `START_TIMESTAMP_LAUNCH`。`STARTUP_STATE_FIRST_FRAME_DRAWN` 才额外保证 `BIND_APPLICATION`、`APPLICATION_ONCREATE` 与 `FIRST_FRAME`。`getStartType()` 只在首帧完成状态有保证，未完成记录可能返回 `START_TYPE_UNSET`，线上协议用 nullable 或 `unavailable` 表示，不能把未设置值当成热启动。`addApplicationStartInfoCompletionListener()` 在当前启动首帧完成时投递一次后自动移除，不等待 `reportFullyDrawn()`。需要 `FULLY_DRAWN` 时间戳要在调用 `reportFullyDrawn()` 后重新查询或重新注册监听器。

时间戳是纳秒单调时钟（同一次开机周期内可比较），只在同一条记录、两个 key 均存在时相减：`FIRST_FRAME − LAUNCH` 在 launch 可信时可保存为系统首帧区间。`APPLICATION_ONCREATE − BIND_APPLICATION` 包含框架在两点之间执行的工作，不能当 `onCreate()` 自身耗时。不能与 `System.currentTimeMillis()` 直接相减，要同刻保存两种时钟快照再在同一 boot session 内近似换算。开发者自定义 key 限定在 21–30 区间、重复写覆盖旧值、`reportFullyDrawn()` 之后写入被丢弃。版本注意：Service 启动的 `START_TIMESTAMP_LAUNCH` 在 Android 15/16 可能不正确，不要给 Service 启动设耗时门禁。

### 第三章 Statsd 系统遥测

**Q16: [learning] statsd 在系统观测里处在什么位置？pushed atom 与 pulled atom 有什么区别？**

statsd 是平台侧的指标守护进程：接收 atom（用 protobuf schema 描述的结构化事件或状态记录），按 `StatsdConfig` 配置聚合成 metric 报告。它不录制逐线程、逐调度事件的时序——“某类事件是否发生、发生多少次、按 UID 或包名切分后的分布”归 statsd，“这段时间内事件按什么顺序发生”归 Perfetto。Statsd 模块自 Android 11 起以 `com.android.os.statsd` APEX 分发，Android 12 起源码迁移到 `packages/modules/StatsD`（材料口径。

本地 AAOS13 树不含该模块源码，仅 `system/core/libstats` 有日志 socket 接入层，属部分核对）。atom 分两类：pushed atom 由系统服务在事件发生时经 `libstatssocket` 写入（如 `ANROccurred`、`LmkKillOccurred`、`AppStartOccurred`、`WakelockStateChanged`、`ScheduledJobStateChanged`）。

pulled atom 由 statsd 按配置或命令向系统数据源拉取当前状态（如 `KernelWakelock`、`CpuTimePerUid`、`ProcessMemoryState`），pulled 区间的 field number（同时是 atom ID）从 10000 开始（材料口径，本地无 `atoms.proto` 无法直接核对）。statsd 过载时发送端可能收到 `EAGAIN`、写入丢失但不阻塞并维护 drop 计数——所以报告缺条目也不能单独证明事件未发生。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q32 -->

**Q17: [learning] statsd 配置里的 AtomMatcher、Predicate 与各类 metric 各管什么？报告里缺条目按什么顺序排查？**

配置层不关心事件怎么产生，只关心“哪些 atom 算命中、怎么聚合”：

- `AtomMatcher`：按 atom ID 和字段条件匹配事件。
- `Predicate`：用 start/stop atom 表示条件区间（如只统计前台期间）。
- `EventMetric`：保留命中事件明细。
- `CountMetric`：按时间 bucket 计数。
- `DurationMetric`：统计状态持续时长；`SUM` 累加区间，`MAX_SPARSE` 保留已结束区间的最大值。
- `GaugeMetric`：对 pulled atom 或触发事件做周期采样。
- `ValueMetric`/`KllMetric`：聚合数值字段，KLL 用分位数摘要估计分布。

报告缺条目时按数据流顺序排查：

1. `allowed_log_source` 是否放行了写入来源。
2. matcher/predicate 是否真的命中。
3. metric activation 是否已启用。
4. 当前未结束的 bucket 是否被包含。
5. 报告是否已被导出并清除。
6. pull 是否超时。
7. socket 或队列是否发生丢失。

atom 与 metric 要分开看：报告里有条目只证明对应 atom 到达 statsd、命中配置并进入报告，它不能替代 ANR trace、tombstone、Perfetto trace 或 dumpsys 现场。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q33 -->

**Q18: [learning] 本地用 cmd stats 验证一份 statsd 配置的流程是什么？为什么这套命令不能进量产自动化？**

最小流程按配置生命周期执行（材料按 Android 17 源码口径转写，本地树无 statsd 模块源码）：

1. **编码：**用与目标版本匹配的 `statsd_config.proto` 将 textproto 编成 wire-encoded protobuf；`protoc --encode=android.os.statsd.StatsdConfig` 选择消息类型，省略 `--encode` 不会输出供 statsd 使用的二进制配置。
2. **下发：**`adb shell cmd stats config update 123456 < config.pb` 从 stdin 读取二进制配置并以 int64 ID `123456` 登记；省略 UID 时使用调用方 UID，跨 UID 操作只对 eng/userdebug 开放。此处 ID 是本次调试选择的示例值，应与后续命令一致。
3. **验证：**触发场景后用 `adb shell cmd stats dump-report 123456 --keep_data --include_current_bucket --proto` 拉取报告。`--keep_data` 避免默认导出即清除，`--include_current_bucket` 包含未结束 bucket，`--proto` 保留 protobuf 格式；省略这些选项会分别改变保存状态、可见时间窗与输出格式。
4. **清理：**`cmd stats config remove 123456` 移除本次配置；这里不能省略 ID，否则可能操作比预期更广的配置集合。

辅助命令：`print-uid-map` 查 UID 到包名映射，`pull-source <id>` 验证某个 puller 是否工作（它不创建 metric、不证明周期采集成功），`print-stats` 打印 statsd 自身统计，`print-logs` 需要 root。不能进量产的原因在权限模型：`cmd stats` 的 shell 入口只允许 root/shell UID。

`StatsManager` 是 `@SystemApi`，`addConfig()`/`getReports()` 要求 `DUMP` + `PACKAGE_USAGE_STATS` 特权，量产环境的配置与上报由系统镜像、GMS 或厂商机制控制，普通 App 无法下发平台级配置。
