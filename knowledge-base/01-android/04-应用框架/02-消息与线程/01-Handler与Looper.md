# 第 7 章　Handler与Looper

[上一章](../01-应用组件/06-PendingIntent.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-异步任务.md)

## 第1节　消息循环与派发

**Q1: [learning] Handler 机制的四大组件是什么，它们怎样配合把工作交给目标线程？**

Handler 机制用于发送和处理与线程 MessageQueue 关联的 Message 和 Runnable 对象，两大使用场景是执行延迟任务（定时刷新、延时提醒）与线程间通信（子线程把更新 UI 的操作交给主线程）。四大组件各司其职，执行线程由 Handler 绑定的 Looper 决定。

1. **Handler**：消息的发送者和处理者，一个线程可以有多个 Handler 实例，各负责不同类型的消息。
2. **Message**：消息载体，可携带少量信息，内部持有发送它的 Handler 引用（target），线程间共享内存传递。
3. **MessageQueue**：保存待处理消息。每个已准备 Looper 的线程有一个队列。
4. **Looper**：维护消息循环，从队列取消息并分发给对应 Handler。一个线程至多有一个 Looper，普通线程可以没有。

工作流程：线程准备 Looper 和队列 → Handler 发送消息 → Looper 等待并取出可处理消息 → 按 Message 的 target 分发。空闲时消息循环可阻塞等待，退出时循环结束。同一 Looper 可供多个 Handler 使用，消息可由本线程或其他线程投递。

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

## 第2节　入队与唤醒

**Q5: [learning] 消息怎样添加到 MessageQueue，延迟消息和唤醒怎样安排？**

Handler.enqueueMessage() 设置 target 后调 MessageQueue.enqueueMessage()，在 Android 13 的经典实现中按计划执行时间 when 插入有序链表。没有到期消息时 Looper 经原生轮询休眠，直到消息到期或收到唤醒。回调占用同一线程时，到期消息仍要等线程空出来。

1. **计算计划时间**：普通 post/sendMessage 使用当前 SystemClock.uptimeMillis()，延迟投递加上延迟量。该时钟不计深度休眠，postDelayed() 不具备唤醒设备的定时能力。
2. **插入有序链表**：新消息按 when 找到插入位置，用 msg.next 串链。插到队首时把 mMessages 赋为新消息、新消息 next 指向原队首。同一非零时间按入队顺序处理。sendMessageAtFrontOfQueue() 专走队首插入路径，频繁使用可能让普通消息长期得不到处理。
3. **等待并选择**：队列没有可处理消息时无限期轮询。有未来消息时按到期时间设置超时。同步屏障位于队首时，选择逻辑越过同步消息寻找异步消息。另一个线程加入更早可执行的消息时，队列按需唤醒原生 Looper 重新判断。

例如主线程正在执行一个需要 100 ms 的回调，排在后面的消息即使只延迟 10 ms，也要等当前回调结束。计划时间给出最早可取时机，实际运行还受队列和线程调度影响。

**Q6: [learning] Looper 怎样取消息并分发到回调，多个回调同时存在时走哪个？**

Looper 在所属线程经 next() 取出消息后调 dispatchMessage()。回调选择先看 Message 自身有没有 Runnable，再看 Handler 构造时的 Callback，最后才是 handleMessage()。

1. **Message 带有 Runnable**：post() 送进的 Runnable 优先执行，分发在此结束。
2. **Handler 提供了 Callback**：调用 Callback.handleMessage()。返回 true 表示已处理，分发结束。返回 false 继续向下。
3. **前两步均未消费**：调用 Handler 自身的 handleMessage()，继承 Handler 时重写此方法处理业务消息。

## 第3节　工作线程与引用释放

**Q7: [learning] 子线程如何正确创建 Handler？**

普通子线程默认没有 Looper。已弃用的无参 Handler 构造方法隐式查找当前线程的 Looper，查不到便抛异常。需要在已有主线程或工作线程执行时，可以从任意线程创建 Handler，并显式传入目标 Looper。

需要新建带消息循环的工作线程时，有两种准备方式。

1. **手动管理**：工作线程调用 `Looper.prepare()`，显式绑定当前 Looper 创建 Handler，再调用 `Looper.loop()`。Looper 的 ThreadLocal 让 `myLooper()` 只读取当前线程的值，也能拒绝同一线程重复 prepare。若其他线程要访问这个 Looper，需用线程间同步发布，单独的 `start()` 和固定时长的 `sleep()` 都无法保证取值时已经完成初始化——sleep 等待既降低性能也不是并发问题的正确解法。
2. **使用 HandlerThread**：先调用 `start()`，再通过 `getLooper()` 取得 Looper。按 Android 13 的 HandlerThread 实现，线程在锁内发布 Looper 并通知等待者。`getLooper()` 在已启动但尚未发布时等待，线程尚未启动或已经结束时返回 null。取得 Looper 说明队列已经建立，子类若提供 `onLooperPrepared()`，它仍会在第一个消息被处理前执行。

工作线程退出时，`quit()` 丢弃待处理消息，`quitSafely()` 保留请求退出时已到期的待处理消息并丢弃未来消息。队列进入退出状态后，新投递可能返回 `false`，调用方要按失败处理。

**Q8: [learning] HandlerThread、单线程执行器和线程池怎样选？**

先判断任务是否依赖 Looper，再判断是否需要串行执行。

1. **HandlerThread** → 适合依赖 Looper、消息接口或稳定线程身份的任务。一个长回调会阻塞后续消息。
2. **单线程执行器** → 适合只要求顺序处理的工作，无需自己维护消息循环。工作线程异常退出后可能被替换。
3. **多线程池** → 适合可独立调度的任务，应按负载控制并发量和等待队列。

任务所有者结束时停止专用消息循环或关闭执行器。需要跨进程死亡恢复的工作还要另做持久化调度。

**Q9: [learning] Binder 线程能用当前 Looper 创建 Handler 吗？**

如果服务端方法正在 Binder 线程池线程上执行，且该线程没有显式准备 Looper，那么 `Looper.myLooper()` 返回 null。将它传给要求非空 Looper 的 Handler 构造函数会抛出异常。Binder 线程不是应用主线程，也不保证自带消息队列。

按目标执行线程选择 Looper：

1. 回调需要投递到主线程时，显式绑定 `Looper.getMainLooper()`。
2. 回调需要串行工作线程时，由服务主动创建并管理带 Looper 的线程。
3. 异常若未在远端服务端处理，跨进程调用方通常会观察到远端异常，不能假定服务方法会继续正常返回。

同一个接口可能通过本地对象在主线程执行，也可能经远程事务在工作线程执行。先记录实际线程与 myLooper 结果，再显式指定接收消息的线程。

**Q10: [learning] Handler 内存泄漏的原因是什么，怎样解决？**

匿名内部类不是泄漏的本质原因，引用链才是：非静态内部类 Handler 持有外部 Activity，待处理 Message 又把 Handler 留在从 GC Root 可达的强引用链上，已销毁的 Activity 因此继续存活。即使 Activity 与 Handler 互相引用，只要根无法到达这组对象，垃圾回收仍可回收它们。

排查堆快照时从两个 GC Root 入口找引用链：

1. **主 Looper 的静态引用**：Looper 类的 sMainLooper 指向主 Looper，经队列、待处理 Message 和 target Handler 到达 Activity。也可能经 Message 的 Runnable 回调或载荷直接到达 Activity。主线程消息循环长期存活，这条链上的对象一直可达。
2. **存活线程的局部数据**：准备过 Looper 的线程通过自身 ThreadLocalMap 条目强引用 Looper（弱引用键指向 ThreadLocal 对象，强引用值存放 Looper）。子线程 Handler 没有 sMainLooper 静态路径，也可能经这一入口保活 Activity。哪个线程调用 post() 对引用链没有决定作用，先看 Handler 实际绑定的 Looper。

解决方案按工作归属缩短引用链：

1. **静态内部类 + 弱引用**：静态嵌套 Handler 不持有外部 Activity，配合 WeakReference 取页面，回调时处理页面已回收的情况。同时检查 Runnable 或 Message 数据是否仍直接捕获页面。
2. **清空消息队列**：页面销毁时 removeCallbacksAndMessages(null) 移除该 Handler 的待处理工作。Android 13 的队列按目标 Handler 过滤，先摘队首连续匹配项再摘后续匹配项，其他 Handler 的消息保留。共享 Handler 时用同一 token 标记和取消归属页面的任务。移除无法中断已开始运行的回调，也要停止销毁后仍会投递的生产者。
3. **解耦长任务**：可独立存活的工作与页面实例解耦，不让长生命周期任务持有页面。

## 第4节　队列版本与启用条件

**Q11: [learning] Android Messenger 与 AIDL Binder 适合什么通信需求？**

`Messenger` 把 `Message` 封装为 Binder 消息，并交给服务端关联的 Handler/Looper 处理。AIDL 则生成有类型的方法接口。选择取决于是否需要消息队列语义、接口类型约束和并发控制。

1. 选择 `Messenger`：消息种类少、无需复杂返回值，且单个 Looper 串行处理足够时使用。它便于复用 Handler 的队列与线程语义。
2. **选择 AIDL**：需要明确的方法和参数契约、同步返回值，或自行管理服务端并发时使用。
3. **共同边界**：跨进程传输仍由 Binder 承载。两种方式都要处理服务死亡、线程切换和调用失败。`Messenger` 的排队不等于消息必定完成。

**Q12: [learning] Android 17 的 DeliQueue 优化了哪类卡顿？**

DeliQueue 减少生产者入队与 Looper 取消息时争用同一把队列锁的等待。回调内的布局、绘制和同步服务调用不因队列实现变化而自动加速。

1. **旧实现** → 生产者在锁内按时间查找链表插入点，最坏需要遍历整个队列。低优先级线程持锁时被抢占，可能拖住主线程。
2. **新实现** → 生产者先把消息压入无锁栈，由 Looper 集中整理。高并发提交时可以减少临界区竞争。
3. **验证** → 对照锁等待、排队和 dispatchMessage 内部耗时。插入基准的改善不能直接换算成应用帧率提升。

依据为 Android Developers Blog《Under the hood: Android 17’s lock-free MessageQueue》。

**Q13: [learning] 应用何时启用 DeliQueue，怎样做对照验证？**

Android 17 上面向 API 37 及以上的应用默认启用新队列。对可调试应用可切换兼容性变更，比较相同负载下的行为。

1. **开启** → `adb shell am compat enable USE_NEW_MESSAGEQUEUE <包名>`。
2. **关闭** → `adb shell am compat disable USE_NEW_MESSAGEQUEUE <包名>`。
3. **测量** → 每次切换后重启目标进程，比较锁等待、消息排队时长和帧表现。若仅新实现崩溃，优先排查对旧私有链表的依赖。

兼容开关用于测试，不能当作产品的长期配置。依据为 Android Developers《MessageQueue behavior change guidance》。

## 第5节　并发队列实现

**Q14: [learning] DeliQueue 的无锁入队是否意味着整个 MessageQueue 都没有锁？**

不是。Android 17 的生产者通过比较并交换（CAS，Compare and Set）更新消息栈顶，若期间栈顶发生变化就重新尝试。单个生产者可能多次重试。

1. **进展保证** → 核心提交路径不依赖旧队列的单一监视器锁，不保证每个线程都能在固定步数内完成。
2. **保留的锁** → IdleHandler 集合和文件描述符监听记录仍有独立锁，旧版兼容路径继续使用同步块。
3. **性能边界** → 高竞争时重试、唤醒及消费者整理仍有成本，不能从“无锁”推断零等待。

依据为 Android 17 的 CombinedDeliMessageQueue/MessageQueue.java。

**Q15: [learning] DeliQueue 用什么结构替代“一把锁加一条有序链表”？**

生产者通过 VarHandle CAS 把消息压入共享的 `MessageStack`（Treiber 栈）。Looper 用 `heapSweep()` 将新消息整理到自己独占的两个最小堆：`mSyncHeap` 保存同步消息与屏障，`mAsyncHeap` 保存异步消息。删除消息时，代码先对 `Message.flags` 做 CAS 并设置 `FLAG_REMOVED`，将消息逻辑删除。墓碑节点进入无锁 freelist，再由 Looper 在 `drainFreelist()` 中物理移除。

新结构把工作从多生产者路径转移到 Looper 消费路径：

1. **生产者提交**：压栈路径为 O(1)，不随队列长度线性增长。
2. **Looper 排序**：堆调整每次为 O(log N)。排序成本没有消失，而是从生产者在线性查找插入位置，转移到单个消费者集中整理。
3. **消息顺序**：最小堆按 `when` 排序，同一时间用插入序号 `insertSeq` 保持 FIFO。`sendMessageAtFrontOfQueue()` 使用递减负序号使队首消息优先。
4. **删除成本**：`removeMessages()` 要匹配所有符合项，仍可能遍历既有消息，不能整体宣称为 O(1)。读取线程短暂遇到墓碑节点时会按删除标记忽略。
5. **屏障语义**：屏障生效时同步消息暂缓，到期异步消息可以越过。DeliQueue 不引入业务优先级或新的线程优先级策略。应用可观察的排序仍由 `when`、同时间插入顺序、同步屏障和异步标记决定。

只有 Looper 线程调整堆结构，因此堆操作本身不需要额外 Java 锁。

依据：Android Developers《MessageQueue behavior change guidance》与 AOSP Android 17 `CombinedDeliMessageQueue/MessageQueue.java`。

**Q16: [learning] DeliQueue 为什么禁止在并发路径上复用全局 Message 池？**

Treiber 栈的单指针 CAS 无法自行消除 ABA 问题，而节点被回收后再以新消息身份出现正是经典 ABA 的来源。进入并发队列的 Message 可能仍被删除遍历引用，因此 DeliQueue 路径不把它放回共享池。该路径的 `obtain()` 直接 `new Message()`，`recycleUnchecked()` 只清引用字段。

全局复用会带来以下风险和代价：

1. **ABA 风险**：线程读到栈顶对象 A 后暂停。期间 A 被移除、回收到全局池、再被复用为新消息并重新成为栈顶。只比较对象引用的 CAS 会看到栈顶“仍是 A”，误判栈未变化。
2. **墓碑生命周期**：删除标记节点必须保留到 Looper 物理清理，以免已删除节点又被当作新消息复用。
3. **分配代价**：不复用全局池会比旧路径产生更多小对象。评估 DeliQueue 时应同时观察锁竞争、对象分配速率和 GC，不能只看队列操作时长。

依据：AOSP Android 17 `Message.java` 的 obtain/recycle 分支及 `CombinedDeliMessageQueue/README.md`。

**Q17: [learning] Android 17 的消息队列改动影响哪些代码？**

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
