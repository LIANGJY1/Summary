# Binder 异常、稳定性与诊断

**Q1: [learning] 同步写请求失败后能直接重试吗？**

一次远程写操作失败后，客户端可能不知道服务是否已经提交。重试前必须区分未发出、明确拒绝、已提交和结果未知，否则可能重复产生业务效果。

以“计数加 2”为例，初值为 5。服务写入 7 后，在返回附带的历史列表时发生传输错误。客户端如果重新发起一个全新的加法请求，最终值可能变成 9。

1. **客户端编组失败**：确认异常发生在 transact 前，且没有其他发送路径，才可以判断这一次未送达。修正输入后再发。
2. **服务明确拒绝**：若鉴权分支在写入前返回，按拒绝原因处理。不能把一切 RemoteException 当成暂时断连。
3. **已进入服务，未见回包**：核对请求编号、写入记录和回复阶段。仅有方法入口日志，不足以证明提交。只查当前值也可能受其他写入干扰。
4. **无法确认**：使用原请求编号查询，或在服务承诺去重时用相同编号重试。若业务不支持查询或去重，应向上层明确报告结果未知。

Android 13 的 Java 原生桥按请求大小推测部分异常。小请求对应大回复时，即便实际问题是回复过大，也可能看到 DeadObjectException。

依据：Android Developers《TransactionTooLargeException》、Android 13 的 android_util_Binder.cpp 中 signalExceptionForError。

**Q2: [learning] 给 Binder 写操作加一个 requestId，就能保证只执行一次吗？**

不能，服务端必须把去重记录与业务效果一致地提交。跨进程重启还要考虑记录是否持久化。

假设调用者提交“增加两次可用次数”，在收到结果前连接断开。

1. 在客户端首次发送前分配标识，恢复后沿用同一标识。服务按已核验的调用主体、操作类型和标识查记录，避免不同用户的相同编号相互命中。
2. 同一编号同一参数已经成功时返回原结果，参数不同则拒绝复用。两个请求并发到达时，用唯一约束或原子预留防止双方都查到空再执行。
3. 如果记录与余额都在同一数据库，放在一个事务提交。若操作要跨到不能共同提交的外设，先持久化意图、向外设核对状态，必要时保留未知结果。仅在内存保存最近一次编号无法跨重启保证去重。

验证时分别在执行前、提交后回包前、客户端收到回包后中断连接，重发原编号。检查业务效果次数和返回值，再用新编号确认合法的新操作不会被误删。

依据：Android Developers《TransactionTooLargeException》关于部分失败的契约。去重流程是示例业务协议，Binder 不提供该保证。

**Q3: [learning] 为什么直接调 AIDL 要处理 RemoteException，调系统管理类却不一定要？**

先看公开方法签名。许多框架管理类已在内部捕获 RemoteException，并按接口约定转换成运行时异常，调用者无法直接捕获未声明的受检异常。

1. **直接调用远端代理**：若接口声明 RemoteException，在连接管理边界统一处理传输失败和代理失效。
2. **服务端返回异常**：同步调用可通过 Parcel 传递部分异常，例如 SecurityException 或 ServiceSpecificException。应按权限或业务错误处理，不能一律当成断线。
3. **客户端解包失败**：BadParcelableException 可能来自接收端类加载或字段编码不匹配。记录方法、版本及出错方向再定位。

Android 13 的 RemoteException.rethrowFromSystemServer 会把 DeadObjectException 转为 DeadSystemRuntimeException，其 cause 是 DeadSystemException。排查时展开 cause，并确认调用的管理类方法实际采用了这条转换路径。

**Q4: [learning] 服务端抛出异常，客户端为什么有时收到原异常，有时只看到日志？**

远程同步调用可通过回复传回 Parcel 支持的异常类型。远程 oneway 缺少业务回复，本地直调则遵循普通 Java 异常传播规则。

1. 同步方法抛出 SecurityException 时，Binder 可将异常编码进回复，客户端 readException 重建异常。收到相同异常类型也不能证明异常对象或完整堆栈原样传回。
2. 自定义异常若没有对应编码，不能假定客户端能按原类型捕获。可预期、需要客户端处理的业务失败应约定明确的结果或错误码。
3. 将同一拒绝条件放在远程 oneway 实现中，发送方可能已经返回，服务侧记录异常。若调用方必须知道是否获准，应使用同步结果或独立确认协议。

依据：Android 13 的 Binder.java 中 execTransactInternal、Parcel.java 中 writeException 和 readException。

**Q5: [learning] DeadObjectException 和 TransactionTooLargeException 为什么不能直接当成根因？**

Android 13 可能把多个底层失败映射成同一种 Java 异常。定位时要从返回命令跟到原生状态，再看 Java 桥接层用哪个 Parcel 的大小选异常。

| 驱动返回 | IPCThreadState 状态 | 允许抛受检异常时的 Java 表现 |
|---|---|---|
| BR_DEAD_REPLY | DEAD_OBJECT | DeadObjectException |
| BR_FAILED_REPLY | FAILED_TRANSACTION | 按请求大小推测 |
| BR_FROZEN_REPLY | FAILED_TRANSACTION | 同样进入大小判断 |

在该版本的 signalExceptionForError 中，FAILED_TRANSACTION 且请求大小严格大于 200 × 1024 字节时选择 TransactionTooLargeException。等于或小于这个值时可选择 DeadObjectException。这里的大小来自发起 transact 的 data，未测量对端回复的实际大小。

- 发送 201 KiB 请求成功并不矛盾。只有先发生对应失败，才进入上述判断。
- 发送 2 KiB 请求，服务回一个很大的列表，同样可能触发传输失败。此时不能仅按 DeadObjectException 宣布服务进程已经退出。
- 同步方法正常返回一个编码后的业务异常，走的是 reply.readException，需要和驱动投递失败分开。

对齐失败时间，优先找进程退出或冻结记录、服务入口和提交日志、请求与回复大小、驱动失败方向。若只有客户端异常，明确保留多种解释。

依据：Android 13 的 IPCThreadState::waitForResponse、android_os_BinderProxy_transact 和 signalExceptionForError。

**Q6: [learning] 没写 AIDL，为什么按 Home 后会抛 TransactionTooLargeException？**

框架会通过 Binder 上报 Activity 停止状态。页面保存的 Bundle、视图层级和嵌套组件状态可以在同一次上报中累积，触发点可能远晚于把数据写进页面的时候。

以 Android 13 的停止路径为例，先确认堆栈出现 PendingTransactionActions.StopInfo.run 和 ActivityClient.activityStopped。若异常发生在 startActivity 的调用处，优先量启动 Intent，两者是不同事务。

1. **从异常向上找**：StopInfo 会收集状态 Bundle 的体积信息。遇到指定异常时可把统计附在异常消息中。该路径还对目标接口级别低于 24 的应用保留兼容处理，不能仅凭设备版本推断是否崩溃。
2. **拆开来源**：检查自己写进 onSaveInstanceState 的列表、Fragment 参数和返回栈、视图自动保存的编辑内容、SavedStateHandle 的可恢复数据。只量业务新建的一个 Bundle 会漏掉框架汇总的其他项。
3. **复现增长**：分别在首次打开、连续进入多层详情、反复切换后记录完整状态和大键的估计大小，再按 Home 触发停止。若大小随层数增加，检查是否重复保存了整份模型。
4. **验证修复**：保留资源标识、筛选条件和滚动位置，正文从持久层恢复。既要复测停止上报，也要验证系统回收进程后重建页面，单纯删掉所有状态不算解决恢复问题。

依据：Android 13 的 ActivityThread.callActivityOnSaveInstanceState、PendingTransactionActions.StopInfo.run、Bundle.dumpStats 和 ActivityClient.activityStopped。

**Q7: [learning] 接口升级后出现接口描述符错误或 Parcel 解析失败，先比对什么？**

先确认实际拿到的服务和接口描述符，再比较两端同一事务码对应的方法与字段布局。描述符相同也可能存在版本错配。

1. 若失败发生在 enforceInterface，核对写入的接口标识、绑定目标和两端包名。若已经进入业务方法才抛出权限异常，转查方法鉴权。
2. 取出实际安装版本生成的 Proxy 和 Stub，按数字事务码对齐。旧版第二个方法前插入新方法可能改变自动编号，相同的整数就会选到另一个解析分支。
3. 若方法一致，逐项核对空值标记、长度、类型和读写顺序。用空对象、单项和多项分别复现，记录首次出现读写位置偏差的字段。只验证同进程调用可能绕过编解码。

依据：Android 13 的 Parcel.java、Binder.java 和 AIDL 生成的 Stub.onTransact。

**Q8: [learning] isBinderAlive、pingBinder 和 linkToDeath 能替代实际调用的异常处理吗？**

isBinderAlive 查询本地已知状态，pingBinder 对远端发起一次探测，linkToDeath 注册后续死亡通知。三者都无法保证下一笔业务调用成功。

1. **本地状态**：Android 13 的 BpBinder::isBinderAlive 读取 mAlive。尚未观察到死亡，结果仍可能为真。对本地 Binder，这类存活检查无法检测业务线程卡死。
2. **主动探测**：远程 pingBinder 会发送 PING_TRANSACTION，线程池饥饿时探测本身也可能阻塞。返回成功到调用业务方法之间仍可发生进程退出。
3. **死亡通知**：服务挂住但没有死亡时不会自动回调。收到通知和某个在途方法抛异常的先后也不固定。

若每次查询前先 ping，正常路径增加一次同步往返，仍要捕获真实调用失败。更实用的方式是按连接管理死亡通知，按操作处理失败，在需要确认业务就绪时使用有明确含义的只读接口。

依据：Android 13 的 IBinder.java、Binder.java 和 BpBinder.cpp 中 isBinderAlive、pingBinder、transact。

**Q9: [learning] linkToDeath 与 unlinkToDeath 如何处理注册、死亡和重连竞态？**

死亡通知和调用失败可能先后到达，也可能与主动注销并发。清理应绑定具体代理和连接代次，只允许当前连接失效一次。

1. **注册时已死**：即使 isBinderAlive 刚刚返回真，linkToDeath 仍可能抛出 RemoteException。先准备失效处理再注册，注册失败时不能把该代理发布为可用。
2. **已注册后死亡**：binderDied 可能与在途请求失败同时发生。回调里只做短时状态切换，把重新获取接口和恢复订阅交给统一执行器。不要持业务锁远程调用。
3. **主动关闭**：对存活的远端代理，使用同一个 DeathRecipient 注销。unlinkToDeath 返回 true 表示成功移除，返回 false 时对象可能已死、通知已发出或即将到达。对仍活着的代理重复注销未登记的接收者还可能抛 NoSuchElementException。
4. **重连已完成**：模拟旧连接 A 的死亡回调在新连接 B 发布后才执行。只有当前连接仍匹配 A 才能清空引用，验证 B 仍可调用且没有重复注册。

依据：Android 13 的 IBinder.linkToDeath、unlinkToDeath、BinderProxy 和 BpBinder::sendObituary。

**Q10: [learning] 已经有 onServiceDisconnected，还要不要自己 linkToDeath？**

只管理通过 bindService 建立的主连接时，框架已有死亡监控。若远程服务又返回独立进程的子接口，或接口从其他渠道取得，才需要单独评估由谁监控该引用。

1. Android 13 的 LoadedApk.ServiceDispatcher.doConnected 为收到的服务 Binder 建立 DeathMonitor。连接死亡后经分派器回到指定回调线程。正常 unbind 不会把它当成一次意外断开。
2. 假设连接服务 A 返回由进程 B 提供的会话。B 退出时 A 仍在，A 的连接回调不一定发生。此时应监听会话或让 A 明确转发会话失效。
3. 若同时有框架断开、binderDied 和方法异常，统一按“当前代理和连接代次是否匹配”失效一次。不要在三个入口各自启动重连，否则可能叠加绑定或旧通知清空新连接。

观察到 onBindingDied 时要按绑定契约清理旧绑定并重新绑定。具体组件行为见[四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。

依据：Android 13 的 LoadedApk.ServiceDispatcher、ServiceConnection 与 IBinder.DeathRecipient。

**Q11: [learning] 退出页面时注销回调抛 RemoteException，直接删除注销代码会留下什么问题？**

远端可能在清理时已经退出，注销操作允许失败。本地停止消费与远端释放订阅是两项独立责任，删掉注销可能让仍存活的服务继续持有和调用旧监听器。

1. 先在本地把订阅标为关闭，撤销待投递的界面更新，并保存需要注销的旧代理与旧回调。不要在后台任务执行时才读取可能已被替换的全局代理。
2. 锁外向旧实例尽力注销。若已确认旧进程死亡，其内存注册表一同消失。若仅有通信异常而服务仍活着，保留有界清理策略，避免无期限重试拖住页面。
3. 若跨连接复用同一个回调对象，旧注销可能恰好删除新注册。使用独立回调或让协议携带订阅编号，远端只注销匹配的记录。

某车机项目曾在外设服务清理时调整反注册逻辑。迁移这个经验时，要额外验证页面反复进入退出后监听器数量是否回落，以及断连重连后是否只收到一份通知。进程级死亡清理不能替代页面级注销。

案例来源：[某车机项目的外设反注册复盘](../../../../project/yadi/git提交与缺陷分析/逐commit详析/Setting_无单号_优化去掉DVR服务的反注册防止DVR无法cras.md)。机制依据为 Android 13 的 RemoteCallbackList.unregister 和 IBinder.unlinkToDeath。

**Q12: [learning] 服务重启后查询恢复了，为什么订阅仍没有数据？**

查询只依赖新接口，订阅还依赖服务端保存的回调和业务条件。重启后旧进程的注册表已经消失，应核对新实例是否收到并接受了重新注册。

1. 关联客户端连接代次、服务启动标识和订阅主题。若只有旧实例上的注册记录，应从当前仍有效的订阅集合重建注册，不能重放已经注销的条目。
2. 新实例已注册时，分别检查服务是否产生事件、回调是否发出和客户端是否过滤。只推变化的接口在状态不变时可能一直静默。
3. 让服务在订阅期间重启，先保持状态不变，再触发一次变化。要求初始值时可设计带版本的快照与增量，缓存注册后抢先到达的增量，按同一实例的版本合并。

依据：Android 13 的 RemoteCallbackList.java、IBinder.java 和 IPCThreadState.cpp。

**Q13: [learning] 高频状态回调越来越旧，如何区分 Binder 积压与客户端消费慢？**

给每次更新附上递增序号，分别记录发送前、回调入口和业务消费时刻。使用同一设备的单调时钟比较两段延迟随负载的变化。

1. 入口前延迟增加，先查同一节点前序 oneway 的处理时长，再对照驱动投递、接收事件和线程调度。只有发送时刻与入口时刻还无法区分编组、排队和调度。
2. 入口及时但消费落后，查看执行器队列和界面线程。把回调转发到无界队列可能把积压移到应用内，驱动统计恢复也无法证明显示已追上。
3. 固定发送频率，分别放慢回调体和下游消费者。可覆盖的状态只保留最新值，逐条结算的事件则要确认和限流。复测延迟时同时核对序号缺口是否符合协议。

依据：Android 13 的 RemoteCallbackList.java、IBinder.java 和 IPCThreadState.cpp。

**Q14: [learning] 给自有 AIDL 客户端包装层计时，耗时包含哪些阶段？**

同步远程调用的外层计时覆盖请求编组、驱动投递、服务端排队与执行、回复传输及客户端解包。它衡量调用方体验，无法单独表示驱动耗时。

1. **分开统计**：远程 oneway 只量到本地提交，同进程直接调用可能完全不经驱动，两者都应与同步远程样本分开。
2. **关联两端**：记录接口、线程、耗时、结果分类和请求标识，在服务端另记进入与退出时刻。跨端比较前确认时钟口径。
3. **控制偏差**：分位数使用均匀抽样，单独记录慢样本不能还原总体分布。采集采用有界缓冲，避免记录敏感参数或阻塞业务。

**Q15: [learning] 看到 FLAG_ONEWAY 阻塞告警，调用已经被拒绝了吗？**

Android 13 的 Java BinderProxy 打印阻塞告警后仍可进入 transactNative。告警提示同步调用风险，无法证明驱动已拒绝请求。

日志原文为 `Outgoing transactions from this process must be FLAG_ONEWAY`。

1. 检查堆栈中的调用进程、方法、代理和 flags。BinderProxy.transact 同时检查代理上的 mWarnOnBlocking、线程开关和 FLAG_ONEWAY，警告后还会改变代理上的标志。因此只看到一次日志不代表只调用了一次。
2. 如果 system_server 同步回调应用监听器，应用卡住时系统线程也会被拖住。优先检查是否持锁、是否需要同步结果，以及能否使用异步回调并设置积压策略。
3. Binder.allowBlocking 会改变告警行为，不会缩短执行时间。原生 servicemanager 设置的 FATAL_IF_NOT_ONEWAY 属于另一条调用限制路径，不能据此推断所有 Java 警告都会终止进程。

依据：Android 13 的 BinderProxy.transact、Binder.allowBlocking 和 IPCThreadState::transact。

**Q16: [learning] ANR 主线程停在 BinderProxy.transactNative，怎样定位阻塞点？**

先确定这笔同步调用覆盖了应用无响应（Application Not Responding，ANR）的关键等待区间，再从客户端线程找到这笔请求的实际接收线程。一个采样栈只能说明采样瞬间的位置。

1. **锁定请求**：从 ANR 原因、输入或广播开始时间和主线程上层 Java 栈找到接口。把同进程同时发生的其他事务排除，确认该调用是否同步，是否真的跨过超时区间。
2. **寻找对端**：沿 Perfetto 的 Binder 关联线进入目标进程，记录实际接收线程和时间。发送事件里的目标线程可能还没选定，不能按线程号 0 或任意一个 Binder 线程猜测。
3. **对端迟迟未接收**：同时检查目标是否被冻结、可接单线程是否耗尽、已唤醒线程是否一直处于可运行状态。若追踪丢事件或采集截断，不能把缺少配对直接认作排队。
4. **已接收未回复**：若在等锁，继续追持锁者。若在下游 transact，沿下一笔同步事务继续。若在等本进程主线程执行任务，检查主线程是否反过来等当前请求。
5. **已回复仍超时**：检查客户端何时被唤醒、何时获得处理器、解包和后续主线程任务。服务端已退出方法并不等于输入已经处理完成。

反例是主线程在超时前已耗时数秒解析本地数据，抓栈时恰好进入一个 2 毫秒查询。若没有覆盖前一段的轨迹，应保留“抓到的是后续调用”的可能。

依据：Android Developers《Diagnose and fix ANRs》、Linux 5.15 的 binder_trace.h、Perfetto 的 android.binder 模块。

**Q17: [learning] 如何抓到一次能区分 Binder 排队和线程调度的 Perfetto 轨迹？**

同一段轨迹需要同时包含 Binder 事务和线程调度事件。要把系统事件归到具体业务方法，还应在调用端和服务端记录能相互关联的起止标记。

以支持 Perfetto 的 Android 13 调试设备为例，先用 `adb shell atrace --list_categories` 确认有 binder_driver 和 sched。分别用于采集驱动事务与调度切换、唤醒信息。

1. 在可控测试应用里，给调用前后和 Stub 实现加同一请求编号的跟踪区间。下面假设应用包名为 lab.app，按实际包名替换。异步回调单独标记，不能跨线程配对普通同步区间。
2. 在主机执行下面第一条命令，录制过程中复现一次操作。录制结束后执行第二条取回文件。

```bash
adb shell perfetto -t 10s -b 32mb -a lab.app -o /data/misc/perfetto-traces/counter.pftrace sched binder_driver
adb pull /data/misc/perfetto-traces/counter.pftrace .
```

`-t` 指定 10 秒采集窗口，`-b` 指定 32 MB 轨迹缓冲区，`-a` 选择应用跟踪标记，`-o` 指定设备端输出。第二条命令把同一文件复制到当前目录。采集时间与缓冲区大小是示例值，繁忙系统要检查开头是否被覆盖。

打开轨迹后先核对请求与接收事件、两端线程运行状态、调用区间是否完整。只看到用户态切片时无法区分驱动投递与调度，只看到内核事件时不能精确量出方法编解码。采集受限时应注明缺失证据。

依据：Perfetto《Recording a trace》、Android 13 的 frameworks/native/cmds/atrace/atrace.cpp 和 Linux 5.15 的 binder_trace.h。

**Q18: [learning] 客户端一次 Binder 调用耗时 120 毫秒，服务方法只用了 8 毫秒，剩余时间去哪了？**

按同一时钟对齐客户端方法、请求发送、服务接收、业务方法、回复发送和客户端恢复。只有拿到这些边界，才能判断优化服务方法能省下多少时间。

假设下面是一笔无嵌套的同步请求，数字是教学样例，单位为毫秒。客户端和服务端方法有独立埋点，驱动事件完整。

| 区间 | 观测边界 | 耗时 | 还需检查 |
|---|---|---:|---|
| 0–4 | 客户端入口到请求发出 | 4 | 参数准备和编组 |
| 4–84 | 发出到接收线程取得事务 | 80 | 驱动处理、等线程、调度 |
| 84–87 | 接收到业务入口 | 3 | 解包和分派 |
| 87–95 | 业务入口到退出 | 8 | 运行、锁和下游调用 |
| 95–100 | 退出到发出回复 | 5 | 回复编组 |
| 100–116 | 发回复到原线程收到 | 16 | 回复投递和客户端调度 |
| 116–120 | 客户端收到到方法返回 | 4 | 解包与包装层逻辑 |

七段合计 120 毫秒。先展开最大的 80 毫秒，查看接收线程在何时被唤醒。如果 10 毫秒时已经可运行，到 83 毫秒才上处理器，应优先查调度竞争。若线程一直在处理其他请求，则要查并发与队列。

内核发送和接收事件之间包含的不止排队。快照中没有业务埋点时，不能凭服务端大切片倒推出其中 8 毫秒的业务执行时间。嵌套事务位于父区间内部，也不能重复累加。

依据：Linux 5.15 的 trace_binder_transaction、trace_binder_transaction_received 与 Perfetto《Android Binder》标准库。

**Q19: [learning] 如何用 Perfetto SQL 找出主线程最慢的同步 Binder 调用？**

在包含 Binder 事件的轨迹中加载 android.binder 模块，按进程实例和主线程过滤同步请求。先查单笔，再回到时间线核对服务端与调用发生时的业务阶段。

下例假定目标进程名为 lab.app，且所用 Trace Processor 的 android_binder_txns 表含下列列名。将进程名替换成轨迹中的实际名称。若进程重启，查到 client_upid 后应进一步限定该次进程实例。

```sql
INCLUDE PERFETTO MODULE android.binder;

SELECT client_upid, binder_txn_id, client_ts, server_process,
       server_tid, aidl_name,
       ROUND(client_dur / 1e6, 2) AS client_ms,
       ROUND(server_dur / 1e6, 2) AS server_ms
FROM android_binder_txns
WHERE client_process = 'lab.app'
  AND is_main_thread AND is_sync
  AND client_dur >= 0
ORDER BY client_dur DESC
LIMIT 20;
```

1. client_ts 用于定位起点，binder_txn_id 是 Trace Processor 的切片标识，不能直接拿去匹配内核日志的 debug_id。server_tid 指向这次的服务线程。
2. 时长由纳秒除以一百万换算为毫秒。client_ms 与 server_ms 的差还含投递、返回与调度，不能直接命名为排队时长。前 20 笔适合找极慢请求，不能反映高频短调用的总成本。
3. aidl_name 可能为空。若无结果，先检查模块版本、进程名、采集事件和配对完整性，再分别放宽过滤。被截断或没有正常配对的请求不能靠该表排除。

依据：Perfetto 的 src/trace_processor/perfetto_sql/stdlib/android/binder.sql 中 android_binder_txns。

**Q20: [learning] 只有内核 Binder 事件，怎样配对请求、接收和回复？**

同一方向的 binder_transaction 和 binder_transaction_received 可以按事务调试编号关联。回复是另一笔传输，有自己的编号，必须结合回复标志、线程关系和嵌套顺序还原。

假设采到以下简化事件。首列表示记录事件的线程，省略与配对无关的字段。

```text
A:111  binder_transaction           transaction=41 dest_proc=200 dest_thread=0 reply=0
B:227  binder_transaction_received  transaction=41
B:227  binder_transaction           transaction=58 dest_proc=100 dest_thread=111 reply=1
A:111  binder_transaction_received  transaction=58
```

A 和 B 的进程号分别为 100、200。41 可确认请求由 B 的 227 号线程取走。发送时 dest_thread 为 0 只说明当时没有指定具体线程。58 可确认回复投向 A 的 111 号线程。

在这个无嵌套例子中两段构成一次往返。若 227 号线程中途又发同步请求，先按调用栈匹配内层。若只有时间相近而缺少线程或接收事件，应标为候选关系。oneway 没有对应业务回复，不能套用四事件模型。

依据：Linux 5.15 的 drivers/android/binder_trace.h 与 binder_transaction、binder_thread_read。

**Q21: [learning] 小请求偶发失败，怎样验证问题出在大回复还是并发占用？**

分别改变回复大小和同时在途的事务数，并查清失败分配发生在哪个进程。请求占服务端窗口，回复占客户端窗口，两者可能分别成为瓶颈。

1. 固定一个客户端和小请求，单线程逐步增大返回列表。若服务已完成业务、回复方向分配失败，缩小返回页后恢复，应先核查回复大小。
2. 固定请求和回复大小，增加并发并延长接收端占用时间。对照失败时目标进程的在途缓冲区、最大空闲块和驱动错误。串行成功只能提示并发相关，还需排除线程阻塞等因素。
3. 两端记录 Parcel.dataSize 作为载荷估计，另记特殊对象数量。若失败发生在文件描述符安装或参数解包阶段，继续减小普通字节数未必有效。

依据：Android 13 的 Binder.java、Parcel.java 和 Linux 5.15 的 binder_alloc.c。

**Q22: [learning] 如何区分 Binder 线程池饥饿、锁竞争和跨进程死锁？**

线程池饥饿表现为新请求等不到可用线程，锁竞争要找到等待者和锁持有者，死锁还需证明等待关系形成无法自行解除的环。三种现象可能同时出现。

1. 在慢请求排队期间连续采集两端线程栈和调度轨迹。若多个无关接口都迟迟未进入，且可接单线程持续被占用，支持线程池饥饿判断。
2. 若多个线程等待同一把锁，追到持锁线程。它仍在推进耗时操作且最终释放锁，说明发生竞争。若它在等远端，继续跟到远端的具体工作线程。
3. 若远端又等待本进程必须持有该锁才能完成的回调，核实是否还有超时或其他唤醒路径。消除持锁调用后重放同一并发负载，比较排队时间和完成率。

依据：Android 13 的 Binder.java、Parcel.java 和 Linux 5.15 的 binder_alloc.c。

**Q23: [learning] 日志显示 binder thread pool starved for 350 ms，能认定某个请求排队 350 毫秒吗？**

不能，Android 13 的这条日志统计 libbinder 执行顶层命令的线程计数持续达到配置阈值的时间。它既没有标识某笔请求，也不直接测量驱动队列长度。

1. getAndExecuteCommand 在执行命令前增加 mExecutingThreadsCount。计数达到或超过 mMaxThreads 时，如果尚未开始计时，就用 uptimeMillis 记下起点。
2. executeCommand 返回后减少计数。计数回到阈值以下且这一段严格超过 100 毫秒时，才打印饥饿日志。因此日志时间靠近压力缓解点，持续不退出时反而可能暂时看不到这条日志。
3. 若时刻 1350 毫秒看到持续 350 毫秒的日志，优先检查约 1000 至 1350 毫秒的工作线程。某笔请求在 1320 毫秒才发出，不能把之前的 320 毫秒算到它头上。

定位时拿到每条线程的执行内容和对应事务，检查是否集中等待同一锁、下游调用或主线程。日志里的 threads 数值来自配置字段，不能当作对实际线程总数的枚举。

依据：Android 13 的 frameworks/native/libs/binder/IPCThreadState.cpp 中 getAndExecuteCommand。

**Q24: [learning] system_server 的 Watchdog 卡在 BinderThreadMonitor，说明 Binder 驱动死锁了吗？**

它说明监控线程在等待 libbinder 的可用线程条件。驱动死锁只是需要另行证明的一种可能，服务业务锁、下游进程阻塞或长任务都能让执行计数迟迟降不下来。

1. Android 13 的 Watchdog 注册 BinderThreadMonitor，监控方法调用 Binder.blockUntilThreadAvailable。原生实现检查 mExecutingThreadsCount 是否仍大于等于 mMaxThreads，满足时在条件变量上等待。
2. 取同一时间的 system_server 线程栈，把正在处理事务的线程按等待目标归组。若多数线程都等某个管理服务的锁，找实际持锁线程。若它正在调用外部服务，再追到外部进程。
3. 对比相邻两次采样。若阻塞点不断变化且请求仍完成，可能是持续过载。若出现“系统线程持锁等应用，应用回调又等系统同一把锁”的闭环，才有相应的死锁证据。

应用主线程等待 system_server 引起的 ANR 和 system_server 自身 Watchdog 是不同观测点。同一条等待链可能同时影响两者，需要按时间对齐，不能把一份 ANR 当成 Watchdog 已触发的证明。

依据：Android 13 的 Watchdog.BinderThreadMonitor、Binder.blockUntilThreadAvailable 和 IPCThreadState::blockUntilThreadAvailable。

**Q25: [learning] 某车机上电后状态栏发灰，为什么把建连放到后台仍可能卡住主线程？**

连接完成后的管理类获取和功能初始化也可能同步访问远端。应沿首次可交互之前的整条依赖链找等待点，并防止旧连接的后台结果覆盖新连接。

某车机项目的复盘记录了两段风险。初始化时在主线程创建车服务连接，就绪回调又连续取得多个管理类。仅迁移第一段，第二段仍可能阻塞输入与绘制。

1. **检查时序**：分别标记建连开始与返回、就绪回调、各管理类获取、界面提交。若就绪时仍持内部锁，立即在回调中再次调用相关接口还可能产生新的锁等待。
2. **分开执行**：项目把建连和管理类获取移到后台，等创建返回后再派发生命周期事件。界面线程只接收需要显示的初始化结果。
3. **阻止过期提交**：假设第 1 次连接的管理类获取未完成就断线，第 2 次已经就绪。投递到主线程后再次比较连接代次和释放状态，丢弃第 1 次结果。仅在后台发消息前比较仍有竞态。
4. **回归验证**：分别制造服务迟到、获取期间断连、页面已释放三种时序。观察首次可交互时间、旧结果是否提交、监听器是否重复。单次不卡顿不能证明竞态已经消失。

案例来源：[某车机上电状态栏无响应复盘](../../../../project/yadi/git提交与缺陷分析/逐commit详析/SystemUI_SIR-5994_实车偶发上电后dock栏变灰且点击无响应.md)。上述回归场景为验证设计。

**Q26: [learning] 某车机切换蓝牙设备时广播频繁超时，为什么只把同步调用放进线程池还不够？**

异步化改变了读取状态的时间。处理旧设备的任务可能在设备切换后才执行，必须在入队前固定操作对象，并明确旧数据清理和新数据加载的顺序。

以设备 A 切换到 B，随后快速切到 C 为例。

1. 第一条广播准备清理 A，第二条广播已经把当前设备改成 C。后台代码若临时读取全局当前设备，可能清掉 C 的数据。应把旧设备标识作为不可变任务参数传入。
2. 即使清理任务使用单线程执行器，另一条加载路径仍可能抢先运行。核对清理完成与加载开始是否有真实依赖，或让不同设备的数据按标识隔离。volatile 标志只能解决可见性，不能把多步操作合成原子事务。
3. 广播已经携带可信的目标设备信息时，避免为了得到同一信息再同步查询远端。若广播只表示状态发生变化，仍要在合适的线程查询并校验连接代次。
4. 复测时记录广播停留时间、远程调用次数、实际清理目标和最终展示设备。把跨进程等待、数据库清理和队列等待分开量，不能将整段耗时归给 Binder。

项目实际改动覆盖清理后台化、固定旧设备和首连路径减少查询。完整的快速切换回归属于进一步验证。

案例来源：[某车机蓝牙切换与广播超时复盘](../../../../project/yadi/git提交与缺陷分析/逐commit详析/BTPhone_SIR-6008_蓝牙电话monkey测试，日志有多处anr.md)。

**Q27: [learning] 一次操作调用了上百次很快的 Binder 方法，怎样判断批量化是否值得做？**

把一次用户操作作为统计单位，比较串行往返占用的关键路径和批量请求额外的载荷、锁时间及失败范围。单次平均值很小也可能累积成明显卡顿。

假设列表逐行同步查 80 个状态，每次完整往返 0.6 毫秒，全部串行且不重叠，仅往返就占 48 毫秒。若每 20 项一批，每批实测为 3 毫秒，则四批为 12 毫秒。这里用假设值说明算法，不代表设备性能。

1. 用同一份输入分别测逐条、去重后逐条和分批三种实现。记录请求数、请求与回复字节、端到端高分位耗时以及服务持锁时长。
2. 如果同一标识反复查询，先去重。如果状态变化比读取慢，可在初始快照后订阅变化，明确缓存有效期和断连后的失效规则。
3. 批量接口要明确结果如何对应输入、部分失败如何表达，以及各项是否来自同一快照。单条失败不应迫使调用者盲目重放整批有副作用的操作。
4. 在大列表和并发客户端下复测。若单批过大造成长时间独占锁或回复分配失败，减小批量并控制在途数量。并行任务不能直接把各自时长相加当作界面阻塞。

依据：Android Developers《TransactionTooLargeException》与 Perfetto 的 android_binder_txns。数值为教学示例。

**Q28: [learning] 怎样从 binderfs 的进程快照看出请求在等线程、等回复还是排在 oneway 队列？**

先按故障时刻定位进程，再区分进程公共待办、线程事务栈和节点异步队列。单份快照只能描述当时的归属，不能直接给出等待时长。

以开放相应调试节点的设备为例。商用构建可能限制访问，目录缺失或无权读取时改用系统提供的故障报告和追踪。

1. 用 `adb shell pidof system_server` 确认目标进程号。若输出为 1234，先用 `adb shell ls /dev/binderfs/binder_logs` 确认是否有 proc 和 failed_transaction_log。旧布局可能位于 `/sys/kernel/debug/binder`。
2. 在该布局下执行 `adb shell cat /dev/binderfs/binder_logs/proc/1234`，替换为实际编号。关注 pending transaction、线程下的 incoming 或 outgoing transaction，以及节点上的 pending async transaction。详细字段随分支和输出类型变化。
3. 公共待办持续增长时，核对线程是否有资格接单。线程栈里有 outgoing 时沿目标进程继续找下游。若异步积压集中在一个节点，先找该节点当前请求的处理和缓冲区释放。
4. 间隔采样并对照同一调试编号是否仍在。若请求持续完成而总量仍增长，偏向生产速度过高。若同一组请求长期不动，再结合用户态线程栈看锁或远端等待。

依据：Linux 5.15 的 binderfs.c、binder.c 中 print_binder_proc、print_binder_thread_ilocked、print_binder_node_nilocked 和 print_binder_transaction_ilocked。

**Q29: [learning] 怎样读 failed_transaction_log，判断失败发生在请求还是回复？**

先看 call、async 或 reply 判断方向，再把 from、to 对齐到当时的进程与线程。size 是数据与对象偏移表的大小，ret 是返回命令和附加错误，二者都不能单独证明根因。

在开放 binderfs 调试节点的设备上，故障发生后尽快执行 `adb shell cat /dev/binderfs/binder_logs/failed_transaction_log`。下面只列出一行的部分字段，用于说明读法。

```text
reply from 200:227 to 100:111 context binder ... size 409600:0 ...
```

1. 若 100 是客户端、200 是服务端，这一行描述服务线程 227 发往原调用线程 111 的回复。先看客户端接收窗口，不能因为服务端生成了 400 KiB 的结果就只查服务端窗口。
2. 409600 是数据字节数，0 是偏移表字节数。额外缓冲、对齐以及其他事务占用不在这两个数字中。若 ret 的参数对应 ENOSPC，再对照接收进程的可用块和事务类型。
3. l 字段来自打印该记录的内核构建对应的失败位置。用同一构建的源码映射，不能套用另一分支的行号。若失败发生在尚未解析完目标之前，部分字段可能未填全。
4. 日志为有限环形记录，可能被覆盖。另用 `adb shell dumpsys binder_calls_stats` 查统计范围内的高频接口和处理器开销。采样统计不能替代这一次失败的方向证据。

依据：Linux 5.15 的 print_binder_transaction_log_entry 和 binder_transaction，Android 13 的 BinderCallsStatsService。

**Q30: [learning] BINDER_GET_FROZEN_INFO 返回 sync_recv 为 3，表示三次同步调用吗？**

示例 Linux 5.15 返回的是按位组合的状态，3 表示低两位同时置位。它不能给出请求次数、具体接口或每次调用的持续时间。

1. 最低位记录冻结期间观察到的同步来访，第二位表示查询时检测到待处理事务。async_recv 另外记录异步来访。
2. 查询会按进程号遍历匹配的 Binder 上下文并按位汇总。两位同时出现，甚至未必来自同一上下文。应结合冻结、解冻和失败事务的时间定位。
3. 不同内核的调试接口可能不同。示例内核头提供 BINDER_GET_FROZEN_INFO，未定义 BINDER_GET_EXTENDED_ERROR。不能把其他分支的扩展错误读法当作本机排障的前提。

依据：Linux 5.15 的 binder_proc_transaction、binder_ioctl_freeze、binder_ioctl_get_freezer_info 和 include/uapi/linux/android/binder.h。

**Q31: [learning] 拿到事务码和耗时，能还原调用的 Java 方法及参数吗？**

不能仅靠事务码还原。识别方法还要有接口和匹配的生成代码，恢复参数还需要实际载荷及类型契约。

1. **系统调用**：确认文件描述符对应的 Binder 域，并区分 BINDER_WRITE_READ 的读写两侧。
2. **驱动协议**：从事务命令识别目标句柄、事务码、标志和数据长度。这些字段本身不包含 Java 方法签名。
3. **接口契约**：把接口描述符与事务码对照目标构建的 AIDL 定义或生成代码。不同接口可重复使用同一事务码。
4. **数据解释**：复杂 Parcelable 还需要匹配版本的类型定义。普通内核轨迹不包含完整参数。某些 libbinder 分支另有 RecordedTransaction 录制能力，需核对实现、构建开关及权限。不能将普通 Binder 事件当成已录制的 Parcel。
