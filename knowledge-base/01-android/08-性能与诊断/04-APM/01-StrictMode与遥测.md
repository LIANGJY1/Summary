# 第 29 章　StrictMode与遥测

[上一章](../03-系统性能/07-系统故障定位.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-AndroidVitals.md)

## 第1节　违规检测

**Q1: [learning] StrictMode 的线程策略和虚拟机策略有何区别？**

`ThreadPolicy` 只作用于调用 `StrictMode.setThreadPolicy()` 的那条 OS 线程——它不是“主线程策略”，常见写法覆盖主线程只是因为 `onCreate()` 恰好运行在主线程。线程池、Binder 线程和手工创建的线程不会自动继承这份 Java 线程策略，需要各自安装。`VmPolicy` 由 `setVmPolicy()` 安装到进程级静态状态，进程内各线程触发对应检查点时都受约束。两条机制细节（AAOS13 `StrictMode.java` 核对）：每次 `setThreadPolicy()`/`setVmPolicy()` 都会整体替换现有策略。

Builder 启用了 detector 却未显式配置 penalty 时，`build()` 自动补上 `penaltyLog()`。`setThreadPolicyMask()` 会同时更新 libcore `BlockGuard` 的 Java policy 与 Binder native 层保存的策略 mask。多进程方面，`android:process` 创建的进程会重新运行 `Application.onCreate()`，策略与违规限流状态各进程独立。

**Q2: [learning] StrictMode 的磁盘与网络检测点在哪里？**

StrictMode 检查框架和 libcore 主动上报的访问。当前线程的 BlockGuard 策略通过 `onReadFromDisk()`、`onWriteToDisk()`、`onNetwork()` 接收通知。

1. AAOS 13 的 `SharedPreferencesImpl.awaitLoadedLocked()` 在数据尚未加载时主动调用 `onReadFromDisk()`。即使 XML 由后台线程读取，主线程 getter 等待时也可能触发磁盘读违规。
2. 主线程单纯用 `Future.get()` 等后台 I/O，等待本身通常没有对应检查点。直接发起 native 系统调用也可能绕过检测。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q36 -->

**Q3: [learning] StrictMode 的 penalty 各是什么语义？**

StrictMode 的处罚选项决定检测到违规后是写日志、回调监听器还是终止进程。启用检测和选择处罚是两个独立步骤。

- `penaltyLog()`：通过 logger 输出违规，相同调用栈指纹会限流。
- `penaltyDeath()`：ThreadPolicy 下在处理末尾抛 `RuntimeException`；VmPolicy 下调用 `killProcess()` 退出。
- `penaltyDeathOnNetwork()`：启用 `detectNetwork()` 后在其他 penalty 之前直接抛 `NetworkOnMainThreadException`，只想记录就不要同时启用。
- `penaltyListener(executor, listener)`：把原始 `Violation` 交给指定 Executor（Executor 参数必填，AAOS13 公开 API 核对）。
- `penaltyDropBox()`：经 ActivityManager 写入系统诊断存储。
- `penaltyDialog()`/`penaltyFlashScreen()`：面向交互式调试。

listener 机制里，回调执行期间 StrictMode 会临时放开回调线程的 ThreadPolicy，避免 listener 内部的日志、入队等操作再次触发自身形成递归，但队列消费与 Executor 生命周期仍由应用负责——回调里不要同步上传网络或做重型符号化，堆栈与明文数据也可能含敏感信息。同一 Looper 循环的记录数量有上限，日志条数不能当成违规发生次数。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q37 -->

**Q4: [learning] 应用为什么会收到 system_server 的 DiskReadViolation？**

同步 Binder 调用会把调用线程的 ThreadPolicy 检测位传到服务端 Binder 线程。

1. 服务端通过 `PENALTY_GATHER` 收集违规，`Parcel.writeNoException()` 将收集结果写入回复。
2. 调用方 `Parcel.readException()` 读取违规，补上本地调用栈并按本地策略处理。因此应用栈能指向触发远端 I/O 的调用点。
3. VmPolicy 不随事务传播。单向调用没有这条回复路径，远端后续异步任务也不在本次同步检查范围内。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q38 -->

**Q5: [learning] StrictMode 能否量化主线程磁盘 I/O 耗时？**

不能。一次告警只能定位检查点。实际读取可能命中页缓存，Looper 记录的 `durationMillis` 还可能包含违规后本轮消息的其他工作。

1. 用 trace section 包住业务调用，在 Perfetto 里区分 CPU 执行、可运行等待和阻塞。
2. 如果主线程在等后台加载，沿唤醒关系查工作线程 I/O，再对照 FrameTimeline 确认是否影响目标帧。

<!-- 来源：05-observability/02-online-diagnostics.md · Q8 -->

## 第2节　进程退出记录

**Q6: [learning] API 30 的 ApplicationExitInfo 能回答什么、不能回答什么？**

API 30 起可查系统保留的进程退出记录，补充应用异常处理器来不及保存的证据，如低内存终止、信号退出和用户操作。

1. 记录描述已经结束的进程。历史有限，可能缺失，也无法覆盖所有已恢复的 ANR。
2. PSS、RSS 是系统最近采样的内存值，单位为 kB。取不到时可能为 0，不能据此还原死亡瞬间内存。
3. 系统分类用于选择排查方向。要判断哪段代码出错，还需结合日志、附件或业务现场。

**Q7: [learning] ApplicationExitInfo 的 reason 与 status 怎么解释？**

先读 `reason`，再解释 `status`。自行退出时 status 是退出码，`REASON_SIGNALED` 时是信号编号。

1. 未支持低内存退出归因的设备可能只报 SIGKILL。先查 `isLowMemoryKillReportSupported()`，仅凭 SIGKILL 不能认定是低内存终止。
2. `REASON_USER_REQUESTED` 包括强停等操作，API 34 前还可能包括包更新。`REASON_USER_STOPPED` 指系统用户或工作资料停止。
3. 未知原因保留原值并记录 API 级别。不要依赖非稳定格式的 `description` 解析隐藏子原因。

<!-- 来源：05-observability/02-online-diagnostics.md · Q21 -->

**Q8: [learning] ApplicationExitInfo 的 trace 格式、读取与归属有哪些边界？**

`getTraceInputStream()` 返回的附件可能为空，且存放在系统级环形缓冲中，后续记录可能覆盖它。常见 ANR 附件是线程转储文本；Android 12（API 31）起 native crash 附件可能是 protobuf tombstone。应结合退出原因与附件格式识别，不能把所有非空附件都当作 ANR。进程从 ANR 恢复后又因其他原因退出时，记录原因与附带的 ANR trace 也可能不同。

在后台读取附件，按字节上限复制到应用私有文件并校验格式。将缺失、超限、解析失败分别记录。同一历史记录后续补到 trace 时允许更新已有事件。附件可能包含线程名、路径或内存片段，不能可靠脱敏时不要上传。

<!-- 来源：05-observability/02-online-diagnostics.md · Q22 -->

**Q9: [learning] 用 ApplicationExitInfo 补偿崩溃采集时，怎么去重？**

分两步处理。反复读取同一系统历史要幂等，SDK 和系统对同一事件的记录则要合并证据。

1. 本地按进程名、PID、退出时间、原因和状态建立组合键，重复读取只补充缺失附件。PID 会复用，不能单独作键。
2. 关联 SDK 事件时核对构建、进程、时间窗与致命信号或栈帧。证据不足时保留候选关联，避免误合并。
3. 上传重试复用事件 ID，服务端确认后再清理。保留一段已消费记录的索引，避免下一次查询重新创建事件。

<!-- 来源：05-observability/04-apm-architecture.md · Q19 -->

## 第3节　退出原因与证据限制

**Q10: [learning] 如何查询历史进程退出原因？**

`ActivityManager.getHistoricalProcessExitReasons(packageName, pid, maxNum)` 的三个参数分别限定包、进程和返回数量：

1. `packageName`：传 `null` 时匹配调用者 UID 下各包的记录；查询其他 UID 需要系统级 `DUMP` 权限。传具体包名时，通过 `BIND_EXTERNAL_SERVICE` 绑定的外部服务进程记录也可能被纳入。因此，主进程读到推送进程的 `REASON_LOW_MEMORY`，不代表主进程启动失败。
2. `pid`：传非 0 值时按进程 PID 过滤。PID 会被系统复用，不能单独作为事件 ID。
3. `maxNum`：限制返回记录数；传 0 表示返回系统当前仍保留的全部匹配记录。

返回结果按时间从新到旧排列。历史记录使用有界环形缓冲：AAOS 13 的 AOSP 资源 `config_app_exit_info_history_list_size` 默认每包保留 16 条，设备厂商可以覆盖；这是平台实现默认值，不是 SDK 对所有设备的保证。同一 PID 可能对应多条退出记录。查不到记录可能是缓冲淘汰、系统尚未记录、数据已清除或厂商实现差异，不能据此断定进程没有异常退出。

该查询通过 Binder 批量返回。应在应用可交互后交给后台 `Executor` 执行，避免把历史读取放到首帧关键路径。

<!-- 来源：05-observability/02-online-diagnostics.md · Q20 -->

**Q11: [learning] 进程消失了，怎么判断是应用崩溃还是被外部杀死？**

先对齐退出记录的进程、PID 和时间，再用日志查触发原因。单条 SIGKILL 记录只说明进程收到了终止信号。

1. **应用崩溃。** 查看 ApplicationExitInfo 的 Java 或 Native 崩溃原因，再对照 crash 日志、tombstone 或异常栈。
2. **内存压力。** 核对低内存退出记录与 lmkd 日志。Android 11 起可以查询 ApplicationExitInfo，部分设备只用 REASON_SIGNALED 与 SIGKILL 报告内存压力触发的退出。
3. **外部操作。** 将退出时间与 IDE 停止、强制停止或测试脚本的记录对照。

依据为 Android Developers 的 ApplicationExitInfo API 文档和 Android 13 车机样本。

**Q12: [learning] ApplicationStartInfo 提供什么启动信息？**

Android 15（API 35）起，系统记录启动原因、进程身份、启动状态、冷热类型及启动阶段时间戳。API 36 起 `getStartComponent()` 还能区分 Activity、Service、广播和 Provider。

1. 查 `getHistoricalProcessStartReasons()` 时按进程名、PID 和启动时间匹配本次启动，列表首项可能属于其他进程。
2. 系统记录适合做启动归因和阶段拆分。定位慢代码还要看 trace，首页业务可用时间要由应用定义并埋点。

**Q13: [learning] ApplicationStartInfo 为何先看启动状态？**

启动记录可能还在更新。只有到 `STARTUP_STATE_FIRST_FRAME_DRAWN` 才有可靠的启动类型，未设置值不能算热启动。

1. 以同一记录内的单调纳秒时间计算 `FIRST_FRAME − LAUNCH`，缺键或时间倒置时不计入统计。Android 15、16 的 Service 启动时间起点可能不准。
2. `addApplicationStartInfoCompletionListener()` 在首帧完成时回调一次。需要 TTFD 时，在 `reportFullyDrawn()` 后重新查询并检查 `FULLY_DRAWN` 时间戳。
3. 阶段差值包含框架工作。例如 `APPLICATION_ONCREATE − BIND_APPLICATION` 无法测出 `onCreate()` 函数本身的耗时。

未完成或已失败的记录可能没有完整时间戳。按启动类型汇总前，分别报告完整样本和缺失样本，避免只保留成功快启动造成偏差。

<!-- 来源：05-observability/02-online-diagnostics.md · Q24、Q25 -->

## 第4节　系统统计与验证

**Q14: [learning] statsd 在系统观测里处在什么位置？**

statsd 是平台指标守护进程，按 `StatsdConfig` 把结构化数据 atom 聚合成指标报告。

1. 系统服务在事件发生时主动写入 pushed atom，如 ANR 和唤醒锁状态变化。
2. statsd 按配置向数据源拉取 pulled atom，如各 UID 的 CPU 时间。
3. 要看分桶计数和分布就读指标报告，要还原一次卡顿中的线程调度顺序就看 Perfetto。写入丢失或拉取失败都可能造成报告缺项。

**Q15: [learning] statsd 如何匹配事件、筛选条件和统计指标？**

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

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q32 -->

**Q16: [learning] 本地用 cmd stats 验证 statsd 配置的流程是什么？**

最小流程按配置生命周期执行（材料按 Android 17 源码口径转写，本地树无 statsd 模块源码）：

1. **编码**：用与目标版本匹配的 `statsd_config.proto` 将 textproto 编成 wire-encoded protobuf；`protoc --encode=android.os.statsd.StatsdConfig` 选择消息类型，省略 `--encode` 不会输出供 statsd 使用的二进制配置。
2. **下发**：`adb shell cmd stats config update 123456 < config.pb` 从 stdin 读取二进制配置并以 int64 ID `123456` 登记；省略 UID 时使用调用方 UID，跨 UID 操作只对 eng/userdebug 开放。此处 ID 是本次调试选择的示例值，应与后续命令一致。
3. **验证**：触发场景后用 `adb shell cmd stats dump-report 123456 --keep_data --include_current_bucket --proto` 拉取报告。`--keep_data` 避免默认导出即清除，`--include_current_bucket` 包含未结束 bucket，`--proto` 保留 protobuf 格式；省略这些选项会分别改变保存状态、可见时间窗与输出格式。
4. **清理**：`cmd stats config remove 123456` 移除本次配置；这里不能省略 ID，否则可能操作比预期更广的配置集合。

辅助命令：`print-uid-map` 查 UID 到包名映射，`pull-source <id>` 验证某个 puller 是否工作（它不创建 metric、不证明周期采集成功），`print-stats` 打印 statsd 自身统计，`print-logs` 需要 root。不能进量产的原因在权限模型：`cmd stats` 的 shell 入口只允许 root/shell UID。

`StatsManager` 是 `@SystemApi`，`addConfig()`/`getReports()` 要求 `DUMP` + `PACKAGE_USAGE_STATS` 特权，量产环境的配置与上报由系统镜像、GMS 或厂商机制控制，普通 App 无法下发平台级配置。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q33 -->
