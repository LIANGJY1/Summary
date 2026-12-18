# Binder 异常、稳定性与诊断

**Q1: [learning] 一次同步 Binder 调用失败时，为什么不能凭一个 Java 异常断言“服务端没有执行”？排查时应分别记录哪三个结果？**

不能只凭客户端异常断定服务端没有执行。同步调用可能在请求序列化、驱动投递、服务端执行或回复序列化与返回阶段失败。回复过大时服务端可能已经执行完，只是客户端没有收到结果。官方因此要求把 `TransactionTooLargeException` 当作部分失败处理。

排查时记录三个彼此独立的结果：

1. **传输：**请求是否到达服务端，回复是否返回。
2. **执行：**服务端是否开始并完成处理。
3. **提交：**业务副作用是否已经提交。

记录后按操作语义选择恢复方式：

1. **纯读取或可重复查询：**重新获取代理对象后，按既定上限重试。
2. **带稳定 request ID 的幂等写：**先查询服务端状态，确认未提交后再重放。
3. **扣款或消费一次性令牌等非幂等操作：**结果未知时只查询提交状态，不能盲目重放。
4. **权限或参数错误：**修正 `SecurityException` 对应的权限或身份，以及参数错误。退避重试不会解决这类问题。
5. **请求序列化失败：**本地运行时异常通常意味着请求未交给服务端，但仍需确认异常发生位置。
6. `oneway` 调用：本地返回不代表目标已经处理。要保证投递结果，需另行设计确认和序号协议。

**Q2: [learning] 调用 framework 管理类需要到处 catch (RemoteException) 吗？服务端 onTransact() 抛出的异常如何回到客户端？**

不需要，也不一定可行。`RemoteException` 是受检异常，但 `PackageManager`、`ActivityManager` 等 framework 管理类通常会在内部捕获它，再通过 `rethrowFromSystemServer()` 转换成该 API 约定的运行时异常。只有自有 AIDL 代理对象或签名明确声明 `RemoteException` 的接口，才应在调用处处理这类受检异常。

同步 Binder 调用的异常路径取决于异常类型和调用模式：

1. **可编码的同步异常：**若 Parcel 支持编码，服务端异常会写入回复并在客户端重放。AAOS 13 `Parcel.java` 的 `getExceptionCode()` 支持 `SecurityException`、`BadParcelableException`、`IllegalArgumentException`、`NullPointerException`、`IllegalStateException`、`NetworkOnMainThreadException`、`UnsupportedOperationException`、`ServiceSpecificException` 和 BootClassLoader 中的 Parcelable 异常。
2. **权限与业务错误：**这些异常通常说明请求已到达服务端。`SecurityException` 应修复权限或调用身份，不应自动重试。`ServiceSpecificException` 携带服务自定义 `errorCode`，接口契约应说明每个错误码能否重试。
3. `oneway`：没有同步回复通道，服务端异常无法沿调用路径返回。需要业务确认时，应另行设计回调和超时。
4. **客户端解包失败：**`BadParcelableException`、找不到 Parcelable 类加载器或 Stable AIDL 版本不兼容不等同于远端死亡。日志要记录接口版本、transaction code 和错误发生方向。

**Q3: [learning] 驱动返回 FAILED_TRANSACTION 时 Java 层如何选异常？小 Parcel 调用失败却抛 DeadObjectException 合理吗？**

合理。Java Binder JNI 根据 `FAILED_TRANSACTION` 和请求 Parcel 大小启发式选择异常，因此异常名称不是底层失败原因的精确说明。按 AAOS 13 `frameworks/base/core/jni/android_util_Binder.cpp`，请求 Parcel 超过 200 KiB 时抛 `TransactionTooLargeException`，更小的失败优先映射为 `DeadObjectException`。

判断时要补齐缓冲区、回复和设备上限等证据：

1. **共享缓冲区：**约 1 MiB 的接收映射（精确为 1 MiB 减去两倍页大小）由本进程所有在途事务共享。多笔中等大小的并发请求和回复可能共同耗尽它，因此单笔小 Parcel 失败不一定代表该笔过大。
2. **请求与回复：**回复过大时，客户端日志中的请求大小可能很小，服务端也可能已经执行完。
3. **接口预算：**公开建议值为 `IBinder.MAX_IPC_SIZE` 的 64 KiB。AAOS 13 中它是公开常量，`getSuggestedMaxIpcSizeBytes()` 在本地树中仍是隐藏方法，并从 API 34 起公开。该值是建议上界，不是驱动硬限制。自有接口可设置更低预算。
4. **测试解释：**回归测试可检查 `Parcel.dataSize()`，但它不包括并发压力、回复和驱动元数据开销，不能证明线上调用一定成功。

格式错误的 transaction、已关闭的 FD、远端在传输途中死亡和缓冲区空间不足都可能导致 `FAILED_TRANSACTION`。排查时还要结合请求与回复两端日志、并发量和进程状态。

**Q4: [learning] linkToDeath() 的注册与回调之间存在哪些竞态？死亡回调里应该做什么、不该做什么？**

`linkToDeath()` 可能在目标已经死亡时直接抛 `RemoteException`。`isBinderAlive()` 只反映检查那一刻的状态，返回后目标仍可能立即退出。收到死亡回调后，旧代理对象不可继续使用，重连后必须取得新代理并重新协商状态。

死亡回调应快速标记失效并把恢复工作交给 owner：

1. 递增连接代次（epoch，每次重连变化），并把当前代理标记为不可用。
2. 清理依附于旧进程的会话、回调注册和缓存句柄。
3. 将重新绑定或获取服务的工作提交给应用统一管理的 executor。
4. 不在回调线程做磁盘或网络操作，也不等待新服务。
5. 按操作语义恢复：幂等写先查状态再重放，非幂等且结果未知时只查询提交状态。对 `TransactionTooLargeException` 原样重试无效。

连接代次也用于避免重复计数。一次远端死亡可能让多条并发调用同时抛 `DeadObjectException`，死亡率应按代次或一次死亡通知去重。

**Q5: [learning] 给自有 AIDL 客户端包装层计时，耗时包含哪些阶段？为什么普通应用不能指望全局 Binder 拦截点？**

客户端包装层测得的是端到端等待时间，通常包含参数序列化、驱动发送、服务端排队、服务端执行、回复传输和客户端解包。它适合衡量调用方体验，不能直接称为 Binder 传输时间，因为服务端排队和执行可能占主要部分。

记录时应拆开口径并保护业务路径：

1. `oneway` 的外层计时只覆盖序列化和本地提交，不表示远端已执行。
2. 同进程 Binder 可能直接调用 Stub，应与跨进程样本分开统计。
3. 在自有 AIDL 客户端和服务端包装层记录逻辑接口、线程、耗时、是否主线程和失败分类。
4. 标签使用编译期确定的枚举，不包含 URI、用户 ID 或异常消息。
5. recorder 使用固定容量缓冲。缓冲写满时丢弃并计数，监控故障不得遮蔽业务结果。
6. 分位数使用低比例均匀采样。若只上传慢样本，得到的只是慢调用内部的分布。
7. 服务端另记 `server_enter` 和 `server_exit`。两端关联使用业务协议中的 request ID，不依赖可能有时钟偏差的日志时间戳。

普通应用没有可依赖的全局 Binder 拦截点。`Binder.ProxyTransactListener` 和 `BinderInternal.Observer` 属于隐藏或平台内部接口，Native 和 Rust Binder 也不一定经过同一个 Java 入口。反射或 Native Hook 还会改变被测路径的时序。

**Q6: [learning] ANR trace 显示主线程停在 BinderProxy.transactNative，接下来怎样补全证据链？**

这条客户端堆栈只能证明主线程正在等待一次 IPC，不能说明服务端正在做什么。应使用 Perfetto 对齐时间线，采集 `binder_driver`、`sched` 和相关 atrace 类别，沿 flow 找到服务端线程，确认它在排队、等待锁、执行 I/O 还是发起下游 Binder，再检查回复返回后客户端何时恢复。

诊断需关联客户端、服务端和业务提交三个层面：

1. **客户端：**记录调用接口、线程、request ID、开始等待与返回时间，以及失败类别。
2. **服务端：**检查 request ID 是否到达、副作用是否完成、`onTransact()` 与业务函数耗时、Binder 线程状态、锁持有情况和进程崩溃、冻结或重启时间。
3. **嵌套调用：**检查服务端是否等待锁、磁盘、硬件或下游 Binder。A 调 B、B 又同步回调 A 可能形成跨进程循环等待。
4. `oneway` 调用：还要检查队列策略、丢弃或合并数量和消费序号缺口。
5. **工具限制：**`dumpsys binder <pid>` 并非所有量产设备都提供。`/sys/kernel/debug/binder` 或 binderfs 统计节点受构建类型和 SELinux 限制。`FAILED BINDER TRANSACTION`、`oneway spamming` 等日志标签随构建变化，只能作为辅助证据。

修复方向取决于根因。服务端 `onTransact()` 应快速校验并复制参数，再把耗时工作交给有容量上限的业务 executor，以便尽快释放 Binder 线程。不要持有应用锁发起外部同步 Binder 调用。确实无法避免时，应约定统一的跨进程加锁顺序并设计超时。

**Q7: [learning] 冻结状态、扩展错误、AIDL trace 和 Perfetto Binder 事件分别能证明什么？**

这些观察源回答不同问题。驱动能力声明、线程状态快照、一次性错误详情和时间轨迹不能互相替代。

1. binderfs `features`：列出驱动编译或启用的能力，例如 `oneway_spam_detection`、`extended_error`、`freeze_notification`。它说明功能可用，不表示该功能当前发生。
2. **冻结状态**：`BINDER_GET_FROZEN_INFO` 返回 `sync_recv` 和 `async_recv` 位标志，不提供累计次数或耗时。`sync_recv == 3` 表示两个状态位都为 1，不是发生三次同步事务。`async_recv` 也不是单调计数。
3. **扩展错误**：`BINDER_GET_EXTENDED_ERROR` 返回线程级一次性信息（`id`、`command`、`param`），读取后立即重置。libbinder 只对 `ENOSPC` 提供专门解释。
4. **AIDL trace**：`ATRACE_TAG_AIDL` 可提供 `AIDL::cpp::<接口>::<方法>::server` 形式的方法时间片，不含参数内容。方法名依赖轨迹映射。只采集内核 Binder 事件时 `interface` 或 `method_name` 可能为空，映射缺失时切片名可退化为 `UNKNOWN_CODE_<n>`。
5. **Perfetto Binder 表**：`android_binder_txns` 可关联事务两端和同步类型，但没有 `dispatch_dur` 列。服务端开始延迟需结合 `server_ts − client_ts` 自行计算，并解释所选时间戳口径。
6. **内核 tracepoint**：可见事件包括 `binder_transaction`、`binder_transaction_received`、`binder_transaction_alloc_buf` 和 `binder_txn_latency_free`。不存在名为 `binder_reply` 或 `binder_freeze` 的 tracepoint，不要用虚构事件名标注区间。
7. **调试节点快照**：debugfs/binderfs 状态文件只反映读取时刻。两次读取之间完成的事务可能完全不在快照中。

**Q8: [learning] RecordedTransaction 能做什么？为什么不能当线上常驻监控？**

`RecordedTransaction` 是 libbinder 的事务录制能力，可保存接口名、事务码、flags、返回状态与请求/回复 Parcel 内容，适合受控环境下复现协议问题与离线检查。它同时受三个条件限制：libbinder 编译期定义 `BINDER_ENABLE_RECORDING`、使用内核 Binder、发起录制的调用方 UID 为 root。源码明确标记文件格式仍在开发、不稳定，录制内容可能包含令牌等敏感数据，序列化与写文件还会改变被测路径的时延。

1. 录制时间戳在服务端 `onTransact()` 返回后采集，不能当作事务开始时间。发送路径没有对称的客户端录制入口，不能把“两端各录一次”拼成端到端耗时。
2. 端到端时间应由 Perfetto Binder flow 分析。录制文件可能含敏感数据，应按敏感数据管理并在分析完成后清理。
3. `binder_calls_stats` 是 framework 按 UID、接口和方法聚合的统计，带抽样。它不是驱动队列监视器，也不是“更细统计模式”开关。

**Q9: [learning] 排查 Binder 问题有哪些实用工具？驱动调试节点在新内核上从哪里读？**

用户态统计、驱动态状态和服务注册状态要分别观察：

1. `dumpsys binder_calls`：按 UID 汇总调用 CPU 耗时。列格式为 cpu_time（微秒）、占比、recorded_call_count、call_count、包名/UID。单 UID 占比异常高可能表示 Binder 热点。`call_count` 远大于 `recorded_call_count` 表示统计受采样影响。末尾 Exceptions 段计数大于 0 表示远端调用抛过异常，可按异常类名追查。
2. **驱动调试节点（双路径）**：新内核通常经 binderfs 提供 `/dev/binderfs/binder_logs/`，旧内核常见 `/sys/kernel/debug/binder/`。节点包括 `state`、`stats`、`transactions`、`transaction_log` 和 `failed_transaction_log`。`proc/<pid>` 按进程列出各线程正在等待或处理的事务，可用于调查线程池是否耗尽。
3. **判读要点**：`failed_transaction_log` 中 `BR_DEAD_REPLY` 或 `BR_FAILED_RETURN` 密集出现，说明对端死亡或句柄失效。它是环形日志，只保留最近若干条。
4. **权限**：userdebug + root 才能读驱动节点（`su 0 cat`）。

**Q10: [learning] 诊断 Binder 问题时，官方工具与内核侧观测点各能回答什么问题？**

内核侧观测点回答“事务在哪个阶段停住”，用户态工具回答“调用方是谁”。两者要配合用——只看其中一个会得出错误归因。

若内核启用了并开放 Binder debugfs，可查看其进程状态、事务队列和统计；可用文件与访问权限取决于设备内核配置。Perfetto 的 Binder 事务轨迹可用于关联发起线程、目标线程及事务时序。两类信息分别说明驱动观测到的事务状态和应用/服务端的执行区间，不能单凭一次队列快照断定根因；排查时应将同一事务的发送、接收、服务端处理和回复按时间关联。

**Q11: [learning] 从系统调用层重建 Binder 调用语义为什么这么难？BINDER_WRITE_READ 的 ioctl 耗时能当 Binder RPC 耗时吗？**

Binder 驱动只处理 transaction code、flags、目标 handle、数据缓冲区和对象 offsets，方法名与 Java/Kotlin 参数类型不在 Binder 内核 ABI 中——要还原“哪个方法被调用”需要四层证据逐级拼接：syscall 层（ioctl 参数与返回值）、Binder UAPI 层（`BINDER_WRITE_READ` 命令字、transaction code、flags、数据长度）、Parcel 层（interface token、字节序列、对象 offsets）、签名表层（descriptor + code 到方法与参数类型的映射）。签名表必须与 `Build.FINGERPRINT`、AIDL 接口版本和采集器版本绑定，同一个 transaction code 跨系统版本不保证对应同一方法。复杂 Parcelable、vendor 接口和动态注册接口都没有系统性覆盖。

ioctl 耗时不能直接当作单次 RPC 耗时：一次 ioctl 可以同时提交写命令并读取回复，也可能在读侧等待；oneway 调用不等待回复。Android 17 AOSP Binder tracepoint 提供事务标识和进程、线程等关联信息，但不包含完整 Parcel 内容。应结合客户端与服务端的 Perfetto 执行区间，按事务标识重建端到端时间；采集权限与可用轨迹由设备构建和配置决定。
