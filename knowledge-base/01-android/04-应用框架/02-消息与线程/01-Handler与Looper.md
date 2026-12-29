# 第 7 章　Handler与Looper

[上一章](../01-应用组件/06-PendingIntent.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-异步任务.md)

## 第1节　消息循环与派发

**Q1: [learning] Handler 怎样把工作交给指定线程？**

Handler 把消息放入其绑定的 Looper 所管理的队列。目标线程运行消息循环，取出消息后再调用对应 Handler 分发。执行位置取决于绑定的 Looper。

1. **Handler**：选择目标队列并提供回调入口。同一个 Looper 可以关联多个 Handler。
2. **Message**：保存消息内容或待执行的 Runnable。普通投递时，target 指向负责分发的 Handler。
3. **MessageQueue**：维护待处理消息，按到期时间和屏障条件选择可执行项。
4. **Looper**：在所属线程循环取消息并交给目标 Handler。

例如工作线程向绑定主 Looper 的 Handler 投递解析任务，解析仍占用主线程。依据为 Android 13 的 Handler.enqueueMessage 和 Looper.loopOnce。

**Q2: [learning] Looper 和 MessageQueue 如何绑定到线程？**

Android 13 的 Looper.prepare 通过线程局部变量保存当前线程的 Looper，每个 Looper 构造时创建自己的 MessageQueue。

1. **主线程** → ActivityThread.main 调用 prepareMainLooper 完成准备，并将主 Looper 登记到 sMainLooper，供其他线程查询。
2. **普通线程** → myLooper 只查调用线程自己的值。未准备时返回 null，同一线程重复 prepare 则抛异常。
3. **执行条件** → 创建队列只完成环境准备，还要在所属线程进入 loop 才能持续处理消息。

**Q3: [learning] Looper.loop 怎样等待和分发消息？**

Android 13 的 Looper.loop 循环调用 loopOnce，有合适消息就分发，否则阻塞等待，空闲时不会持续占用处理器轮询。

1. **取消息** → MessageQueue.next 选择已到期且能通过同步屏障的消息。未来消息确定轮询超时，新消息也能按需唤醒线程。
2. **分发** → 调用 msg.target.dispatchMessage，正常返回后回收消息。同一线程的其他消息须等本次回调结束。
3. **退出** → 允许退出的队列收到退出请求后，next 最终返回 null，循环结束。应用不能主动退出主 Looper。

**Q4: [learning] Handler 的 send 与 post 怎样把任务入队？**

两种方式都向目标 Looper 的队列提交 Message，区别是业务处理逻辑放在哪里。

1. **send** → 调用方准备 Message 的 what、参数或载荷，由 Handler 的回调或 handleMessage 解释。
2. **post** → 将 Runnable 装入 Message.callback，分发时优先执行该任务。
3. **入队** → Handler 设置消息的 target。常规路径通过 sendMessageAtTime 指定计划时间，队首插入另走专用入口。

发送成功只表示队列接受请求，不能证明回调已经执行。

## 第2节　入队、屏障与空闲

**Q5: [learning] 新消息入队时，MessageQueue 何时唤醒线程？**

Android 13 的 MessageQueue.enqueueMessage 先按计划时间插入消息。若队列正阻塞，且新消息成为队首或屏障后的首个异步候选，就调用 nativeWake 让轮询重新计算等待时间。

1. **插到队首**：队列为空、计划时间早于原队首，或调用方要求插到最前面。普通消息的非零计划时间相同时，新消息排在已有同时间消息之后。
2. **插在屏障后**：队首是同步屏障，新消息为异步消息，且插入点之前没有其他异步消息。已有更早的异步候选时，无须为它再唤醒一次。

例如原本还需等待 100 毫秒，新消息只需等 10 毫秒。唤醒让线程缩短等待，不会让新消息提前执行。延迟投递使用 uptimeMillis，深度休眠时间不计入延迟。

**Q6: [learning] Handler.dispatchMessage 怎样选择回调？**

Android 13 的 Handler 默认先执行消息携带的 Runnable。没有 Runnable 时，才依次考虑构造时传入的 Callback 和 Handler 自身的 handleMessage。

1. **post**：Runnable 存在于 Message.callback，执行完就结束本次分发。
2. **普通消息**：若 Handler.Callback 存在，调用它的 handleMessage。返回 true 表示已经消费。
3. **兜底处理**：没有 Callback 或它返回 false 时，调用 Handler.handleMessage。

因此只重写 handleMessage，无法拦截通过 post 提交的任务。

**Q7: [learning] Handler.post 返回 true，为什么任务仍可能不执行？**

返回 true 表示消息成功入队，执行还要等所属 Looper 取出并分发。入队后消息可能被移除，队列也可能在到期前退出。

例如在工作线程投递延迟任务后立即调用 quitSafely。Android 13 的 MessageQueue.quit 会清除尚未到期的消息，已经到期的可处理消息仍有机会执行。调用方需要知道业务结果时，应另外确认完成或取消。

对齐投递时间、目标线程、计划执行时间和退出时间。线程仍存活时，再查当前回调是否长时间未返回。依据为 Handler.enqueueMessage、MessageQueue.quit 和 Looper.loopOnce。

**Q8: [learning] 同步屏障为何能让帧回调先于普通消息执行？**

Android 13 的 MessageQueue.next 遇到队首同步屏障时，向后寻找异步消息。已经到期的异步帧调度消息可以越过屏障，普通同步消息仍需等待。

ViewRootImpl.scheduleTraversals 设置屏障并向 Choreographer 注册遍历回调。doTraversal 在执行遍历前移除屏障。屏障不能抢占主线程正在执行的代码，异步消息也必须等到自己的执行时间。

若帧和普通消息一起延迟，先查主线程当时的调用栈。仅看到队列里有屏障，不能断定屏障泄漏。

从帧信号到视图遍历的后续流程见[View 绘制](../03-View/01-View绘制.md)。

**Q9: [learning] 消息队列里还有消息，为什么 IdleHandler 也能执行？**

Android 13 的 MessageQueue.next 在首次检查空闲处理器时，如果队列为空或队首消息尚未到期，就可以调用 queueIdle。未来的延迟消息不会阻止本次空闲处理。

返回 false 会移除该处理器，返回 true 则留待后续空闲机会。处理器在 Looper 所在线程执行，新消息即使已经到期也不能抢占它。

若队首是已到期的同步屏障，后面又没有可执行的异步消息，线程可能等待，但不满足上述空闲判定。因此看到线程阻塞不能推断 queueIdle 已执行。

## 第3节　工作线程与跨进程消息

**Q10: [learning] 子线程如何正确创建 Handler？**

先确定回调要在哪个线程执行，再向 Handler 构造函数传入该线程的 Looper。子线程可以直接使用主 Looper 创建 Handler，此时回调仍在主线程运行。

若需要新的工作线程处理消息，有两种做法。

1. **HandlerThread**：先调用 start，再调用 getLooper。Android 13 中，线程已启动但尚未发布 Looper 时，getLooper 会等待。拿到 Looper 不代表 onLooperPrepared 已完成。
2. **自建线程**：在线程内调用 Looper.prepare，创建绑定当前 Looper 的 Handler，通过同步机制把 Handler 交给使用方，再进入 Looper.loop。固定时长的休眠无法保证初始化完成。

工作结束后由线程所有者退出工作 Looper，停止接收新任务。

**Q11: [learning] HandlerThread、单线程执行器和线程池怎样选？**

先判断任务是否依赖 Looper，再判断是否需要串行执行。

1. **HandlerThread** → 适合依赖 Looper、消息接口或稳定线程身份的任务。一个长回调会阻塞后续消息。
2. **单线程执行器** → 适合只要求顺序处理的工作，无需自己维护消息循环。工作线程异常退出后可能被替换。
3. **多线程池** → 适合可独立调度的任务，应按负载控制并发量和等待队列。

任务所有者结束时停止专用消息循环或关闭执行器。需要跨进程死亡恢复的工作还要另做持久化调度。

**Q12: [learning] Binder 线程能用当前 Looper 创建 Handler 吗？**

如果服务端方法正在 Binder 线程池线程上执行，且该线程没有显式准备 Looper，那么 `Looper.myLooper()` 返回 null。将它传给要求非空 Looper 的 Handler 构造函数会抛出异常。Binder 线程不是应用主线程，也不保证自带消息队列。

按目标执行线程选择 Looper：

1. 回调需要投递到主线程时，显式绑定 `Looper.getMainLooper()`。
2. 回调需要串行工作线程时，由服务主动创建并管理带 Looper 的线程。
3. 异常若未在远端服务端处理，跨进程调用方通常会观察到远端异常，不能假定服务方法会继续正常返回。

同一个接口可能通过本地对象在主线程执行，也可能经远程事务在工作线程执行。先记录实际线程与 myLooper 结果，再显式指定接收消息的线程。

**Q13: [learning] 如何判断 Handler 是否泄漏了 Activity？**

检查已销毁的 Activity 是否仍被存活线程的待处理消息强引用，并确认这种持有是否超过任务需要的生命周期。仅凭 Handler 是匿名内部类无法判定泄漏。

1. **找引用链**：在堆快照中从主 Looper 或工作线程的线程局部变量追到 MessageQueue。检查 Message 的 target、callback 和 obj 哪个仍指向旧页面。静态 Handler 也可能通过 Runnable 捕获页面。
2. **按归属取消**：销毁页面时停止继续投递的任务源。专用 Handler 可用 `removeCallbacksAndMessages(null)`，共享 Handler 应按原 Runnable 或任务标记移除。已经开始的回调仍需检查页面是否有效。
3. **复测**：重复进入和退出页面，在原任务应结束后再次查看堆快照。若旧实例持续累积，沿仍存在的引用链检查遗漏的任务或监听器。

**Q14: [learning] Android Messenger 与 AIDL Binder 适合什么通信需求？**

`Messenger` 把 `Message` 封装为 Binder 消息，并交给服务端关联的 Handler/Looper 处理。AIDL 则生成有类型的方法接口。选择取决于是否需要消息队列语义、接口类型约束和并发控制。

1. 选择 `Messenger`：消息种类少、无需复杂返回值，且单个 Looper 串行处理足够时使用。它便于复用 Handler 的队列与线程语义。
2. **选择 AIDL**：需要明确的方法和参数契约、同步返回值，或自行管理服务端并发时使用。
3. **共同边界**：跨进程传输仍由 Binder 承载。两种方式都要处理服务死亡、线程切换和调用失败。`Messenger` 的排队不等于消息必定完成。

## 第4节　队列版本与启用条件

**Q15: [learning] Android 17 的 DeliQueue 优化了哪类卡顿？**

DeliQueue 减少生产者入队与 Looper 取消息时争用同一把队列锁的等待。回调内的布局、绘制和同步服务调用不因队列实现变化而自动加速。

1. **旧实现** → 生产者在锁内按时间查找链表插入点，最坏需要遍历整个队列。低优先级线程持锁时被抢占，可能拖住主线程。
2. **新实现** → 生产者先把消息压入无锁栈，由 Looper 集中整理。高并发提交时可以减少临界区竞争。
3. **验证** → 对照锁等待、排队和 dispatchMessage 内部耗时。插入基准的改善不能直接换算成应用帧率提升。

依据为 Android Developers Blog《Under the hood: Android 17’s lock-free MessageQueue》。

**Q16: [learning] 应用何时启用 DeliQueue，怎样做对照验证？**

Android 17 上面向 API 37 及以上的应用默认启用新队列。对可调试应用可切换兼容性变更，比较相同负载下的行为。

1. **开启** → `adb shell am compat enable USE_NEW_MESSAGEQUEUE <包名>`。
2. **关闭** → `adb shell am compat disable USE_NEW_MESSAGEQUEUE <包名>`。
3. **测量** → 每次切换后重启目标进程，比较锁等待、消息排队时长和帧表现。若仅新实现崩溃，优先排查对旧私有链表的依赖。

兼容开关用于测试，不能当作产品的长期配置。依据为 Android Developers《MessageQueue behavior change guidance》。

## 第5节　并发队列实现

**Q17: [learning] DeliQueue 的无锁入队是否意味着整个 MessageQueue 都没有锁？**

不是。Android 17 的生产者通过比较并交换（CAS，Compare and Set）更新消息栈顶，若期间栈顶发生变化就重新尝试。单个生产者可能多次重试。

1. **进展保证** → 核心提交路径不依赖旧队列的单一监视器锁，不保证每个线程都能在固定步数内完成。
2. **保留的锁** → IdleHandler 集合和文件描述符监听记录仍有独立锁，旧版兼容路径继续使用同步块。
3. **性能边界** → 高竞争时重试、唤醒及消费者整理仍有成本，不能从“无锁”推断零等待。

依据为 Android 17 的 CombinedDeliMessageQueue/MessageQueue.java。

**Q18: [learning] DeliQueue 用什么结构替代“一把锁加一条有序链表”？**

生产者通过 VarHandle CAS 把消息压入共享的 `MessageStack`（Treiber 栈）。Looper 用 `heapSweep()` 将新消息整理到自己独占的两个最小堆：`mSyncHeap` 保存同步消息与屏障，`mAsyncHeap` 保存异步消息。删除消息时，代码先对 `Message.flags` 做 CAS 并设置 `FLAG_REMOVED`，将消息逻辑删除。墓碑节点进入无锁 freelist，再由 Looper 在 `drainFreelist()` 中物理移除。

新结构把工作从多生产者路径转移到 Looper 消费路径：

1. **生产者提交**：压栈路径为 O(1)，不随队列长度线性增长。
2. **Looper 排序**：堆调整每次为 O(log N)。排序成本没有消失，而是从生产者在线性查找插入位置，转移到单个消费者集中整理。
3. **消息顺序**：最小堆按 `when` 排序，同一时间用插入序号 `insertSeq` 保持 FIFO。`sendMessageAtFrontOfQueue()` 使用递减负序号使队首消息优先。
4. **删除成本**：`removeMessages()` 要匹配所有符合项，仍可能遍历既有消息，不能整体宣称为 O(1)。读取线程短暂遇到墓碑节点时会按删除标记忽略。
5. **屏障语义**：屏障生效时同步消息暂缓，到期异步消息可以越过。DeliQueue 不引入业务优先级或新的线程优先级策略。应用可观察的排序仍由 `when`、同时间插入顺序、同步屏障和异步标记决定。

只有 Looper 线程调整堆结构，因此堆操作本身不需要额外 Java 锁。

依据：Android Developers《MessageQueue behavior change guidance》与 AOSP Android 17 `CombinedDeliMessageQueue/MessageQueue.java`。

**Q19: [learning] DeliQueue 为什么禁止在并发路径上复用全局 Message 池？**

Treiber 栈的单指针 CAS 无法自行消除 ABA 问题，而节点被回收后再以新消息身份出现正是经典 ABA 的来源。进入并发队列的 Message 可能仍被删除遍历引用，因此 DeliQueue 路径不把它放回共享池。该路径的 `obtain()` 直接 `new Message()`，`recycleUnchecked()` 只清引用字段。

全局复用会带来以下风险和代价：

1. **ABA 风险**：线程读到栈顶对象 A 后暂停。期间 A 被移除、回收到全局池、再被复用为新消息并重新成为栈顶。只比较对象引用的 CAS 会看到栈顶“仍是 A”，误判栈未变化。
2. **墓碑生命周期**：删除标记节点必须保留到 Looper 物理清理，以免已删除节点又被当作新消息复用。
3. **分配代价**：不复用全局池会比旧路径产生更多小对象。评估 DeliQueue 时应同时观察锁竞争、对象分配速率和 GC，不能只看队列操作时长。

依据：AOSP Android 17 `Message.java` 的 obtain/recycle 分支及 `CombinedDeliMessageQueue/README.md`。

**Q20: [learning] Android 17 的消息队列改动影响哪些代码？**

DeliQueue 路径不使用遗留私有字段 `mMessages`。官方迁移说明明确该字段在新路径中会保持 `null`，因此反射遍历它的监控、测试或调试工具不再可靠。迁移重点是移除对私有结构的假设，并把测试改为验证公开行为。

需要检查的依赖包括：

1. 反射读取 `mMessages` 或遍历旧链表的监控和调试工具。
2. 根据 `mMessages` 自制的队列空闲检测。
3. 经 JNI 或 hidden API 直接操作队列内部状态的代码。
4. 依赖反射写入 `static final` 字段的测试工具。
5. 试图改为反射 `MessageStack` 或 `MessageHeap` 的替代实现。这些类型同样是私有结构，后续版本仍可变化。

官方测试工具的迁移基线如下：

1. **Espresso**：升级到 3.7.0 或更高版本。
2. **Robolectric**：升级到 4.17 或更高版本，并从 `@LooperMode(LEGACY)` 迁移到 `@LooperMode(PAUSED)`。
3. **设备端插桩测试**：使用 `TestLooperManager`。API 36 起可用 `peekWhen()` 和 `poll()`。
4. **替代断言**：需要判断队列中是否还有待处理工作时，基于 Handler 语义、IdleHandler 或性能轨迹证据重建，而不是寻找新的内部字段。

依据：Android Developers《MessageQueue behavior change guidance》与 Android 17 `TestLooperManager` API reference。
