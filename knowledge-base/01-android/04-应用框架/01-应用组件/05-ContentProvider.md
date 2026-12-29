# 第 5 章　ContentProvider

[上一章](04-Fragment与ViewModel.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](06-PendingIntent.md)

## 第1节　安装与发现

**Q1: [learning] 应用启动时系统如何安装 Provider？**

正常启动时，应用主线程先创建并附加 Application，再安装本进程的清单 Provider，最后才调用 Application.onCreate。因此 Provider 初始化不能依赖 Application.onCreate 写入的字段。

按 Android 13 的 ActivityThread.handleBindApplication 追踪以下步骤。

1. LoadedApk.makeApplicationInner 创建应用实例，Application.attach 触发 attachBaseContext。
2. installContentProviders 逐个安装 Provider。ContentProvider.attachInfo 调用其 onCreate。同一进程内，initOrder 较大的先初始化，同值时不要依赖先后顺序。
3. 安装完成后通过 publishContentProviders 向系统发布接口。远端请求此时就可能与后续 Application.onCreate 并发执行。

排查冷启动时，单独记录每个 Provider 的初始化时间。只测 Application.onCreate 会漏掉此前的数据库迁移等工作。

**Q2: [learning] 包可见性怎样影响跨应用 ContentProvider 查找？**

在 Android 11 及以上，面向 API 30 及以上的调用方可能因包可见性过滤而解析不到目标 authority。结果为空不等于提供方一定不存在。

1. **确认目标** → 检查 authority 拼写、目标用户和组件启用状态。
2. **确认可见** → 若不符合自动可见条件，可在清单的 queries 内按 provider 的 authorities 或目标包名声明查询需求。
3. **确认授权** → 组件可见后仍要满足导出、读写权限或临时 URI 授权，查询声明不授予数据访问权。

依据为 Android 13 的 ContentProviderHelper.getContentProviderImpl 与 ComputerEngine.resolveContentProvider。

**Q3: [learning] 每次查询都要向 AMS 重新获取 Provider 吗？**

不一定。Android 13 的 ActivityThread.acquireProvider 先调用 acquireExistingProvider，用提供者的 authority 和用户标识查询当前进程的 mProviderMap。

1. **命中**：检查缓存接口的 Binder 是否仍存活。若连接受引用计数管理，按本次请求增加稳定或非稳定引用，再返回接口。
2. **未命中或接口失效**：清理失效记录，向 ActivityManagerService（AMS）请求提供者。远端尚未发布时，还要等待发布通知。

命中省去的是重新查找接口。引用变化仍可能需要通知系统，访问远端数据也仍需跨进程调用。同一地址切换用户后不能直接沿用旧用户的记录。

## 第2节　引用与跨进程读取

**Q4: [learning] 怎样选择稳定与非稳定的 ContentProviderClient？**

关键是提供方进程死亡时，调用方能否独立恢复。稳定引用不能保证远端进程永不退出。

1. **稳定客户端** → acquireContentProviderClient 建立稳定依赖，提供方异常死亡时系统可能终止依赖它的进程。
2. **非稳定客户端** → acquireUnstableContentProviderClient 不建立同样的死亡依赖。调用失败时捕获 DeadObjectException，释放失效客户端，再按需重新获取。
3. **重试边界** → 查不到提供方时可能返回空值。写操作中途失联不能证明写入未发生，重试前应核对结果或保证幂等。

两类客户端用完都应主动关闭。依据为 ContentResolver 的客户端获取接口与 Android 13 的 ActivityThread.releaseProvider。

**Q5: [learning] ContentResolver.query 为什么先取非稳定引用，返回游标时再持有稳定引用？**

查询发起阶段允许在特定的远端死亡路径上重新获取接口。返回的游标后续可能还要访问提供者，因此需要维持依赖直到游标关闭。

1. Android 13 的 ContentResolver.query 先调用 acquireUnstableProvider。首次远端查询抛出 DeadObjectException 时，会报告提供者死亡，再尝试取得稳定引用并重新查询。
2. 拿到非空游标后调用 getCount 触发实际查询，再把游标和稳定引用交给 CursorWrapperInner。
3. 方法退出时释放非稳定引用。调用方关闭包装游标时，才释放随游标保留的稳定引用。

这条重试路径针对查询阶段。游标后续移动失败、写入中断或业务异常都不能套用同一结论。

**Q6: [learning] 跨进程 Cursor 移动时为什么仍可能调用 Binder？**

跨进程游标按窗口传输行数据。目标行不在当前 CursorWindow 内时，客户端要向提供者请求新窗口。即使命中窗口，提供者也可能要求接收移动通知。

Android 13 的 BulkCursorToCursorAdaptor.onMove 有两条远程路径。

1. **换窗**：没有窗口或目标行不在覆盖范围内，调用远端 getWindow 获取包含目标行的窗口。
2. **窗内通知**：目标行已在窗口内，但提供者要求接收全部移动事件，客户端仍调用远端 onMove。

窗口限制单次传输的结果量，数据库仍按原查询执行。要减少扫描的行数，还需检查查询条件、分页方式和索引。

**Q7: [learning] 关闭最后一个游标后，Provider 连接为什么还在？**

关闭游标只释放它自己持有的引用。其他游标或客户端可能仍在使用该接口，即使本进程的引用计数归零，框架也可能延迟移除连接。

Android 13 的 ActivityThread.releaseProvider 在最后一个受计数的引用释放后设置 removePending，向主线程发送延迟移除消息。等待期间若再次取得引用，incProviderRefLocked 可以撤销移除。completeRemoveProvider 最终还会核对待移除标记。

排查泄漏时，停止新查询并关闭客户端，等主线程处理完移除消息后复查连接记录。仅凭提供者进程仍在运行，不能推断游标未关闭。

## 第3节　批处理与等待边界

**Q8: [learning] applyBatch 能保证失败时整批回滚吗？**

不能。ContentProvider 默认按顺序执行各项操作，不会自动开启数据库事务。减少跨进程往返和保证写入原子性是两个目标。

1. **同一数据库** → 提供方可在事务内执行全部操作，所有结果均符合成功条件后才标记成功，最后保证关闭事务。
2. **部分失败** → 若操作允许以结果携带异常，必须显式检查失败结果，不能只依赖异常冒出。
3. **批次边界** → 事务不能撤销已发送的外部通知或文件操作。大批次还受 Binder 传输限制，拆批后须重新定义整体失败语义。

**Q9: [learning] Provider 的发布、就绪和回调超时分别从哪里开始计时？**

三个计时器分别约束宿主发布接口、客户端等待接口和特定异步回调。它们都不能充当普通同步 query 的执行时限。

以下为 Android 13 的 ContentResolver 常量及调用位置。数值均需乘以 Build.HW_TIMEOUT_MULTIPLIER。

1. **发布窗口**：宿主进程接入后，若有待发布的 Provider，ActivityManagerService 安排发布超时消息，基准值为 10 秒。
2. **就绪等待**：ActivityThread.acquireProvider 已拿到非本地记录但接口尚未发布时，若发布通知还未到达，客户端最多等待一个基准为 20 秒的窗口。
3. **回调等待**：ContentResolver.getType 已取得接口并发起 getTypeAsync 后，等待结果的基准值为 3 秒。通过系统代查类型时走另一条等待路径。

前两段等待可能重叠。排查时先定位当前线程停在哪个调用点，不能把三个数相加当成一次查询的超时时间。

**Q10: [learning] 取消查询后，为什么仍可能收到结果？**

CancellationSignal 传递取消请求，无法强制已经执行的远端代码立即退出。提供者可能没有检查信号，也可能在取消到达前就已完成查询。

Android 13 的 ContentResolver.query 先取得提供者，再检查本地取消状态，创建远端取消接口并关联到本地信号。退出查询时解除关联。因此取消信号也不能保证打断此前等待提供者发布的过程。

把同步查询放到工作线程。页面退出或切换用户时取消旧请求，结果返回后核对请求标识与当前会话。即使丢弃结果，也要关闭已返回的游标。

## 第4节　变更通知与重新查询

**Q11: [learning] 数据库已更新，为什么 ContentObserver 没收到通知？**

内容观察者订阅的是内容地址的变更通知。数据库写入成功并不保证提供者已经为目标地址发送通知。

1. **写入侧**：确认写入已提交，随后通过 ContentResolver.notifyChange 通知了哪个统一资源标识符（URI）。
2. **订阅侧**：核对用户、提供者和路径。订阅集合地址而通知单行地址时，还要检查是否请求接收子路径变化。
3. **分发侧**：Android 13 的 ContentService.notifyChange 通过观察者树收集匹配对象，并检查是否应把通知发回来源观察者。

用同一用户分别通知集合和单行地址，只改变注册时的子路径选项。若服务端已匹配，再查看回调线程和注销时间。

**Q12: [learning] ContentObserver.onChange 可以直接当成新数据吗？**

回调只提示相关内容可能变化，不携带每次写入对应的完整快照。需要最新值时，应重新查询权威数据源。

Android 13 的 ContentObserver.dispatchChange 在提供 Handler 时向该线程投递任务，否则直接在分发线程回调。若使用主线程 Handler，将耗时查询移到后台，回到界面前再次检查订阅身份。

例如切换驾驶员后，旧用户的查询才完成。即使新旧用户使用同一个 URI，也必须丢弃旧会话的结果。
