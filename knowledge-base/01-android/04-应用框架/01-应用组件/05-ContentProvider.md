# 第 5 章　ContentProvider

[上一章](04-Fragment与ViewModel.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](06-PendingIntent.md)

## 第1节　组件发现与访问

**Q1: [learning] 应用启动时系统如何安装 Provider？**

应用进程绑定时，Android 会先创建并附加 `Application`，再安装、发布清单中的 ContentProvider，最后调用 `Application.onCreate()`。因此 Provider 的 `onCreate()` 会阻塞同进程后续 Provider 安装和 `Application.onCreate()`。若它做磁盘扫描、数据库迁移或同步网络等待，远程调用方也可能同时等待该进程发布 Provider。

AOSP `ActivityThread.handleBindApplication()` 的关键顺序如下：

1. `makeApplicationInner()` 创建应用对象，并通过 `Application.attach()` 执行 `attachBaseContext()`。
2. `installContentProviders()` 逐个调用 `installProvider()`，进而调用 `ContentProvider.attachInfo()` 和 Provider 的 `onCreate()`。
3. `publishContentProviders()` 将已创建的 Provider 发布给 `system_server`。
4. `Instrumentation.callApplicationOnCreate()` 调用 `Application.onCreate()`。

`initOrder` 只为同一进程中数值不同的 Provider 提供降序安装顺序。AOSP 比较器对相同值返回相等，因此同值 Provider 的相对顺序没有保证。

Provider 发布和应用初始化也不是一个原子阶段：

1. Provider 的 `onCreate()` 在应用主线程执行。
2. Provider 发布后，远程 Binder 请求可能与提供方主线程执行 `Application.onCreate()` 并发。
3. 两条路径若争用同一数据库锁或 I/O，首次 `query()` 仍可能被间接拖慢。
4. 有初始化依赖时应显式声明依赖或由应用统一组织，不能依赖多个库碰巧设置了不同的 `initOrder`。

启动排查时把 Provider 按进程归组。若慢初始化在应用入口之前完成，仅从 Application.onCreate 开始计时会低估冷启动成本。

**Q2: [learning] 包可见性怎样影响跨应用 ContentProvider 查找？**

在 Android 11 及以上，面向 API 30 及以上的调用方可能因包可见性过滤而解析不到目标 authority。结果为空不等于提供方一定不存在。

1. **确认目标** → 检查 authority 拼写、目标用户和组件启用状态。
2. **确认可见** → 若不符合自动可见条件，可在清单的 queries 内按 provider 的 authorities 或目标包名声明查询需求。
3. **确认授权** → 组件可见后仍要满足导出、读写权限或临时 URI 授权，查询声明不授予数据访问权。

依据为 Android 13 的 ContentProviderHelper.getContentProviderImpl 与 ComputerEngine.resolveContentProvider。

## 第2节　跨进程读取与批处理

**Q3: [learning] 怎样选择稳定与非稳定的 ContentProviderClient？**

关键是提供方进程死亡时，调用方能否独立恢复。稳定引用不能保证远端进程永不退出。

1. **稳定客户端** → acquireContentProviderClient 建立稳定依赖，提供方异常死亡时系统可能终止依赖它的进程。
2. **非稳定客户端** → acquireUnstableContentProviderClient 不建立同样的死亡依赖。调用失败时捕获 DeadObjectException，释放失效客户端，再按需重新获取。
3. **重试边界** → 查不到提供方时可能返回空值。写操作中途失联不能证明写入未发生，重试前应核对结果或保证幂等。

两类客户端用完都应主动关闭。依据为 ContentResolver 的客户端获取接口与 Android 13 的 ActivityThread.releaseProvider。

**Q4: [learning] 跨进程 Cursor 移动时为什么仍可能调用 Binder？**

跨进程 Cursor 通过 `CursorWindow` 分批提供行数据。Binder 传递窗口文件描述符和控制元数据，而不是一次性传输整个结果集。客户端访问当前有效窗口中的列值通常不需要远程取数，但换窗或需要 Provider 响应移动事件时仍会发生 Binder 往返。

理解数据路径时要区分窗口、游标和数据库分页：

1. **窗口大小**：AOSP Android 17 的 `config_cursorWindowSize` 默认值为 2048 KiB，产品可覆盖。公开构造函数 `CursorWindow(String, long)` 也允许指定容量。
2. **窗口内读取**：当前窗口覆盖目标行时，读取列值通常在本地完成。
3. **窗口外移动**：窗口失效或访问越界位置时，`BulkCursorToCursorAdaptor` 可调用远端 `getWindow(newPosition)` 获取新窗口。若 Provider 要求接收每次移动事件，还会调用远端 `onMove()`。
4. **分页责任**：框架不会自动把 SQL 改写成 keyset 分页。直接访问很深的结果位置仍可能遍历大量前序结果。需要分页的 Provider 应自行提供分页条件，例如 `WHERE _id > ? ORDER BY _id LIMIT ?`，并为查询条件和排序设计索引。

窗口减少的是大结果集的单次复制，不意味着结果零成本或整个结果零拷贝：

1. 列值填充、窗口构建和共享区域初始化仍有成本。
2. CursorWindow 的行数据不直接占用 Binder 事务缓冲区，但 URI、projection、selection、`ContentValues` 和 `applyBatch()` 的操作数组等参数仍通过 Parcel 传输，受进程级共享缓冲区约束。
3. 调大窗口不能替代 SQL 分页和索引。分页优化数据库查询计划，窗口优化结果传输批次。

**Q5: [learning] applyBatch 能保证失败时整批回滚吗？**

不能。ContentProvider 默认按顺序执行各项操作，不会自动开启数据库事务。减少跨进程往返和保证写入原子性是两个目标。

1. **同一数据库** → 提供方可在事务内执行全部操作，所有结果均符合成功条件后才标记成功，最后保证关闭事务。
2. **部分失败** → 若操作允许以结果携带异常，必须显式检查失败结果，不能只依赖异常冒出。
3. **批次边界** → 事务不能撤销已发送的外部通知或文件操作。大批次还受 Binder 传输限制，拆批后须重新定义整体失败语义。

**Q6: [learning] ContentProvider 的 10 秒、20 秒和 3 秒分别计什么？**

没有统一的“所有操作 10 秒超时”。AOSP Android 17 的这三个名义值分别对应 Provider 发布等待、调用方等待新进程就绪和少数异步回调等待，并会乘以 `HW_TIMEOUT_MULTIPLIER`。普通同步 CRUD Binder 调用不受同一个 Provider 计时器覆盖。

三个框架等待点分别是：

1. **10 秒发布窗口**：已 attach 的进程发布 Provider 的等待窗口，对应 `CONTENT_PROVIDER_PUBLISH_TIMEOUT_MILLIS`。超时后 `system_server` 会把提供方进程作为初始化失败移除。
2. **20 秒就绪窗口**：调用方等待新进程发布 Provider 的窗口，对应 `CONTENT_PROVIDER_READY_TIMEOUT_MILLIS`。等待结束仍未就绪时，调用失败。
3. **3 秒异步回调**：取得 Provider 后，`getTypeAsync()` 等少数异步回调的等待窗口，对应私有常量 `CONTENT_PROVIDER_TIMEOUT_MILLIS`。

普通 `query()`、`insert()`、`update()` 和 `delete()` 是同步 Binder 调用，没有统一的 Provider 超时计时器。相关系统机制也不等于普通应用会自动收到 `TimeoutException`：

1. `setDetectNotResponding()` 是 `@SystemApi`/`@hide` 接口，并要求 `REMOVE_TASKS` 权限。
2. Android 17 还提供受功能开关保护的取消无响应监测，包括 `setDetectNotRespondingOnCancel()` 和 `setCallNotCancelledTimeout()`。
3. 应用应把同步 ContentResolver 调用放在工作线程，为业务请求设置自己的截止时间，并在支持的 `query()` 中传递 `CancellationSignal`。截止时间到达后调用 `cancel()` 并丢弃迟到结果。
4. 取消是协作式的。Provider 和数据库执行路径主动检查取消信号时，工作才会及时停止。
5. Provider 通常在应用主线程初始化。因此，即使最终报告为输入、广播或 Service ANR，启动阶段 Provider 执行迁移或同步 I/O 仍可能是根因。
