# Handler 消息机制与 MessageQueue 实现

> 学习资料（文章模式沉淀）。主线：Handler、Looper、MessageQueue 与 Message 四大组件的契约、工作流程（环境初始化 → 消息循环 → 发送 → 入队 → 取消息分发）、子线程创建与 HandlerThread、内存泄漏引用链与解法、Messenger，以及 Android 17 DeliQueue 的实现和迁移。锁等待与线程稳定性实践见 `08-线程与IPC稳定性.md`，Binder 语义见 `../01-architecture/02-Binder.md`。经典机制按 Android 13 源码口径，DeliQueue 属 Android 17 语境，逐题标注。Q 序列即结构，供 Atlas 同源直读。

**Q1: [learning] Handler 机制的四大组件是什么，它们怎样配合把工作交给目标线程？**

Handler 机制用于发送和处理与线程 MessageQueue 关联的 Message 和 Runnable 对象，两大使用场景是执行延迟任务（定时刷新、延时提醒）与线程间通信（子线程把更新 UI 的操作交给主线程）。四大组件各司其职，执行线程由 Handler 绑定的 Looper 决定。

1. **Handler**：消息的发送者和处理者，一个线程可以有多个 Handler 实例，各负责不同类型的消息。
2. **Message**：消息载体，可携带少量信息，内部持有发送它的 Handler 引用（target），线程间共享内存传递。
3. **MessageQueue**：消息队列，按执行时间排列，每个线程只有一个。
4. **Looper**：维护消息循环，从队列循环读取消息并分发给对应 Handler，每个线程只有一个。

工作流程：进程创建后准备环境（建队列、建 Looper）→ Handler 发送消息入队 → Looper 无限循环阻塞式取消息（队列空时基于 Linux epoll 休眠，不浪费 CPU）→ 按 Message 的 target 分发回 Handler 处理。一个线程只设一个 Looper 和一个队列，是为了保持消息有序处理与明确的线程间通信边界；同一 Looper 可供多个 Handler 使用。同线程可以投递延迟执行，其他线程也可以向这个队列投递。

**Q2: [learning] Looper 和 MessageQueue 怎样初始化？**

应用进程创建后进入 ActivityThread.main()，调用 Looper.prepareMainLooper() 准备主线程环境；实际创建走 prepare()：从 sThreadLocal 取当前线程的 Looper，为空则 new 一个并存入，Looper 构造时创建它持有的 MessageQueue。

1. **ThreadLocal 存储**：sThreadLocal 是线程本地存储，每个线程有独立副本，互不影响，避免多线程数据竞争。主线程首次 prepare 时为空，创建后 set 存入。
2. **主 Looper 登记**：主线程的 Looper 同时赋给 Looper 类的静态字段 sMainLooper，供 getMainLooper() 全局取用。
3. **队列随 Looper 创建**：Looper 构造方法私有（单例式，只能经 prepare 创建），构造时 new MessageQueue，Looper 持有队列引用。一个 Looper 对应一个队列。
4. **重复 prepare 拒绝**：同一线程再次 prepare 时 sThreadLocal 已有值，抛异常，保证每线程至多一个 Looper。

**Q3: [learning] Looper.loop() 怎样开启消息循环？**

环境就绪后 Looper.loop() 开启死循环，不断调用 loopOnce()：从 MessageQueue.next() 取消息，取到就分发，取不到就阻塞等待。

1. **死循环**：loop() 内 for(;;) 调 loopOnce()，这是主线程持续运转的骨架。
2. **出队**：loopOnce() 调 me.mQueue.next()。队列有待处理消息时出队并让下一条成为 mMessages；没有可处理消息时进入阻塞，等新消息入队唤醒。
3. **分发与回收**：取出的 msg 经 msg.target.dispatchMessage(msg) 交给目标 Handler，正常分发结束后回收 Message。
4. **退出**：quit/quitSafely 让队列进入退出状态，next() 返回 null，loop() 随之结束。

**Q4: [learning] Handler 怎样发送消息？**

Handler 提供 send 与 post 两族调度方法，最终都收口到 sendMessageAtTime()，把 Message 交给 enqueueMessage() 入队。

1. **send 族**：除 sendMessageAtFrontOfQueue() 外，sendMessage、sendEmptyMessage、sendMessageDelayed 等最终都调 sendMessageAtTime()；未用 Delayed 变体时延迟为 0。
2. **post 族**：post(Runnable) 等先经 getPostMessage() 把 Runnable 装入 Message 的 callback 字段，再走 send 族路径——post 的本质也是发 Message。
3. **消息来源**：Message.obtain() 从全局池复用对象，设置 what/arg/obj/data 等载荷。
4. **target 绑定**：入队前 msg.target = this，记录消息由哪个 Handler 发出，分发时据此找回处理者。

**Q5: [learning] 消息怎样添加到 MessageQueue，延迟消息和唤醒怎样安排？**

Handler.enqueueMessage() 设置 target 后调 MessageQueue.enqueueMessage()，按消息的计划执行时间 when 插入有序链表；没有到期消息时 Looper 经原生轮询休眠，直到消息到期或收到唤醒。回调占用同一线程时，到期消息仍要等线程空出来。

1. **计算计划时间**：普通 post/sendMessage 使用当前 SystemClock.uptimeMillis()，延迟投递加上延迟量。该时钟不计深度休眠，postDelayed() 不具备唤醒设备的定时能力。
2. **插入有序链表**：新消息按 when 找到插入位置，用 msg.next 串链；插到队首时把 mMessages 赋为新消息、新消息 next 指向原队首。同一非零时间按入队顺序处理。sendMessageAtFrontOfQueue() 专走队首插入路径，频繁使用可能让普通消息长期得不到处理。
3. **等待并选择**：队列没有可处理消息时无限期轮询；有未来消息时按到期时间设置超时。同步屏障位于队首时，选择逻辑越过同步消息寻找异步消息。另一个线程加入更早可执行的消息时，队列按需唤醒原生 Looper 重新判断。

例如主线程正在执行一个需要 100 ms 的回调，排在后面的消息即使只延迟 10 ms，也要等当前回调结束。计划时间给出最早可取时机，实际运行还受队列和线程调度影响。

**Q6: [learning] Looper 怎样取消息并分发到回调，多个回调同时存在时走哪个？**

Looper 在所属线程经 next() 取出消息后调 dispatchMessage()；回调选择先看 Message 自身有没有 Runnable，再看 Handler 构造时的 Callback，最后才是 handleMessage()。

1. **Message 带有 Runnable**：post() 送进的 Runnable 优先执行，分发在此结束。
2. **Handler 提供了 Callback**：调用 Callback.handleMessage()。返回 true 表示已处理，分发结束；返回 false 继续向下。
3. **前两步均未消费**：调用 Handler 自身的 handleMessage()，继承 Handler 时重写此方法处理业务消息。

**Q7: [learning] 为什么直接在子线程中创建 Handler 会抛异常，怎样在子线程正确创建 Handler？**

普通子线程默认没有 Looper。已弃用的无参 Handler 构造方法隐式查找当前线程的 Looper，查不到便抛异常。需要在已有主线程或工作线程执行时，可以从任意线程创建 Handler，并显式传入目标 Looper。

需要新建带消息循环的工作线程时，有两种准备方式。

1. **手动管理**：工作线程调用 `Looper.prepare()`，显式绑定当前 Looper 创建 Handler，再调用 `Looper.loop()`。Looper 的 ThreadLocal 让 `myLooper()` 只读取当前线程的值，也能拒绝同一线程重复 prepare。若其他线程要访问这个 Looper，需用线程间同步发布，单独的 `start()` 和固定时长的 `sleep()` 都无法保证取值时已经完成初始化——sleep 等待既降低性能也不是并发问题的正确解法。
2. **使用 HandlerThread**：先调用 `start()`，再通过 `getLooper()` 取得 Looper。按 Android 13 的 HandlerThread 实现，线程在锁内发布 Looper 并通知等待者。`getLooper()` 在已启动但尚未发布时等待，线程尚未启动或已经结束时返回 null。取得 Looper 说明队列已经建立，子类若提供 `onLooperPrepared()`，它仍会在第一个消息被处理前执行。

工作线程退出时，`quit()` 丢弃待处理消息，`quitSafely()` 保留请求退出时已到期的待处理消息并丢弃未来消息。队列进入退出状态后，新投递可能返回 `false`，调用方要按失败处理。

**Q8: [learning] Looper 对象为什么要存放到 sThreadLocal 中？**

Looper 必须每线程唯一且只被所属线程的消息循环使用，ThreadLocal 提供线程私有存储：sThreadLocal 虽是静态字段，但每个线程访问时拿到的是自己的副本，天然实现“每线程一个 Looper”而无需加锁。

1. **线程隔离**：每个线程有独立变量副本，互不影响，避免多线程环境下的数据竞争与同步开销。
2. **prepare 的判重**：prepare() 先 get，非空说明本线程已准备过，直接抛异常；为空才 new Looper 并 set。
3. **myLooper 的语义**：myLooper() 读当前线程的副本，因此任何线程调用都只拿到自己的 Looper，子线程未 prepare 时返回 null。
4. **与 sMainLooper 的分工**：sMainLooper 是普通静态字段，全局指向主 Looper，供跨线程显式绑定主线程；sThreadLocal 管“当前线程的是谁”，两者不冲突。

**Q9: [learning] HandlerThread 是什么，与普通线程池分别适合什么消息处理需求？**

HandlerThread 是 Android 提供的带消息循环的线程类，继承 Thread 并封装 Looper 准备，用 wait/notify 解决“取 Looper 时线程还没准备好”的并发同步问题。它和普通线程池适合不同的执行模型。

1. **HandlerThread 的同步**：run() 与 getLooper() 都用 synchronized(this) 互斥。getLooper() 先拿锁而 Looper 尚未 prepare 时 wait() 阻塞并释放锁；run() 里 Looper.prepare() 后赋值 mLooper 并 notifyAll() 唤醒。notifyAll() 在同步块中的位置不影响正确性，唤醒后要等同步块执行完才真正交接。
2. **未 start 的边界**：不 start 直接 getLooper() 时 isAlive() 为 false，直接返回 null（调用方会空指针），不会进 wait 挂起。
3. **适用对比**：HandlerThread 提供持续存活、串行处理消息并带 Looper 的线程，适合依赖线程身份、Looper API 或队列顺序的工作；普通线程池适合相互独立、可并发调度的任务，不自动提供 Looper；多个任务必须严格串行但不需要 Looper 时可用单线程执行器。

所有者结束时应停止 Looper 或关闭执行器，并取消失效任务。不要把 HandlerThread 当作无限期后台任务容器，也不要仅因为它有消息队列就把耗时任务塞入其中而不评估队列阻塞。

**Q10: [learning] Handler 内存泄漏的原因是什么，怎样解决？**

匿名内部类不是泄漏的本质原因，引用链才是：非静态内部类 Handler 持有外部 Activity，待处理 Message 又把 Handler 留在从 GC Root 可达的强引用链上，已销毁的 Activity 因此继续存活。即使 Activity 与 Handler 互相引用，只要根无法到达这组对象，垃圾回收仍可回收它们。

排查堆快照时从两个 GC Root 入口找引用链：

1. **主 Looper 的静态引用**：Looper 类的 sMainLooper 指向主 Looper，经队列、待处理 Message 和 target Handler 到达 Activity；也可能经 Message 的 Runnable 回调或载荷直接到达 Activity。主线程消息循环长期存活，这条链上的对象一直可达。
2. **存活线程的局部数据**：准备过 Looper 的线程通过自身 ThreadLocalMap 条目强引用 Looper（弱引用键指向 ThreadLocal 对象，强引用值存放 Looper）。子线程 Handler 没有 sMainLooper 静态路径，也可能经这一入口保活 Activity。哪个线程调用 post() 对引用链没有决定作用，先看 Handler 实际绑定的 Looper。

解决方案按工作归属缩短引用链：

1. **静态内部类 + 弱引用**：静态嵌套 Handler 不持有外部 Activity，配合 WeakReference 取页面，回调时处理页面已回收的情况；同时检查 Runnable 或 Message 数据是否仍直接捕获页面。
2. **清空消息队列**：页面销毁时 removeCallbacksAndMessages(null) 移除该 Handler 的待处理工作。Android 13 的队列按目标 Handler 过滤，先摘队首连续匹配项再摘后续匹配项，其他 Handler 的消息保留。共享 Handler 时用同一 token 标记和取消归属页面的任务。移除无法中断已开始运行的回调，也要停止销毁后仍会投递的生产者。
3. **解耦长任务**：可独立存活的工作与页面实例解耦，不让长生命周期任务持有页面。

**Q11: [learning] Binder 工作线程里用 Looper.myLooper() 创建 Handler 会发生什么？**

如果服务端方法正在 Binder 线程池线程上执行，且该线程没有显式准备 Looper，那么 `Looper.myLooper()` 返回 null。将它传给要求非空 Looper 的 Handler 构造函数会抛出异常。Binder 线程不是应用主线程，也不保证自带消息队列。

按目标执行线程选择 Looper：

1. 回调需要投递到主线程时，显式绑定 `Looper.getMainLooper()`。
2. 回调需要串行工作线程时，由服务主动创建并管理带 Looper 的线程。
3. 异常若未在远端服务端处理，跨进程调用方通常会观察到远端异常，不能假定服务方法会继续正常返回。

**Q12: [learning] Android 17 的 DeliQueue 优化了消息处理链条的哪一段，为什么它不能让界面绘制或业务回调自动变快？**

DeliQueue 优化的是消息入队和出队时的队列管理。生产者不再与 Looper 争用旧实现中的同一把 Java 监视器锁，而是把消息压入无锁栈，再由 Looper 整理进自己独占的最小堆。它不改变 Handler、Looper 和同步屏障的对外语义，也不会加速 `dispatchMessage()` 之后的布局、绘制、数据库或 Binder 调用。

一轮消息处理分为三个阶段：

1. **入队：**Handler 将消息或 Runnable 投递到队列。
2. **出队：**`MessageQueue.next()` 选择下一条到期消息。
3. **分发：**`dispatchMessage()` 执行回调。DeliQueue 直接优化前两个阶段。第三阶段耗时仍需沿业务调用栈排查。

旧实现用一把 `synchronized` 保护按 `when` 排序的单链表，插入最坏 O(N)，生产者与消费者互斥。锁竞争与调度叠加可能形成优先级反转：低优先级线程持锁后被中优先级任务抢占 CPU，高优先级 UI 线程反而被拖住。多线程高频向主线程 `post()`、大量延时消息积压或大范围调用 `removeCallbacksAndMessages()` 时，更容易暴露旧结构的上限。

官方博客报告的性能数字有明确范围：

1. `5,000×` 是多线程向繁忙队列插入消息的合成高竞争基准最高值。
2. 主线程锁竞争耗时降低 15%、掉帧降低 4%、System UI 和 Launcher 交互掉帧降低 7.7%、启动到首帧 P95 缩短 9.1%，都来自 Google 内部测试样本。
3. 这些数据不能当作每台设备的性能承诺。

**Q13: [learning] 应用要满足什么条件才会启用 DeliQueue？怎样在同一台设备上做出可信的 A/B 对照？**

普通应用在 Android 17 上是否默认启用 DeliQueue，取决于 target SDK 和平台兼容性变更。对 target SDK 37 及以上的应用，默认启用。实现选择发生在进程启动、主 Looper 创建之前，因此切换开关后必须强制停止并冷启动进程，才能做有效 A/B。

启用路径和版本边界如下：

1. Android 17 `android-17.0.0_r1` 将兼容性变更定义为 `USE_NEW_MESSAGEQUEUE = 421623328L`，并以 `@EnabledAfter(targetSdkVersion = Build.VERSION_CODES.BAKLAVA)` 标记。BAKLAVA 对应 API 36，因此默认启用边界是 API 37。
2. PlatformCompat 先判定变更状态。ProcessList 启动应用进程时将 `--use-deliqueue=<boolean>` 传给 Zygote。`ActivityThread.main()` 在 `Looper.prepareMainLooper()` 前解析该参数并设置状态。
3. 该选择保存在进程级静态状态，同一进程内的 MessageQueue 使用同一种实现。`CombinedDeliMessageQueue/MessageQueue.java` 保留 DeliQueue 与 legacy 两条路径，由 `next()` 按该状态分支。
4. 因此，Android 17 源码并非只有 DeliQueue，Android 17 上也并非每个应用都必然使用 DeliQueue。系统进程、测试环境和 feature flag 另有平台内部入口，普通应用不应把它们视为稳定 API。
5. 按 AAOS 13 源码核对，本地 `frameworks/base/core/java/android/os/` 只有旧版 `MessageQueue.java`，没有 `CombinedMessageQueue` 目录或 `USE_NEW_MESSAGEQUEUE`。DeliQueue 属于 Android 17 行为。

A/B 验证使用兼容性命令切换变更，并在每次切换后重启应用进程：

1. 启用：`adb shell am compat enable USE_NEW_MESSAGEQUEUE <包名>`。
2. 禁用：`adb shell am compat disable USE_NEW_MESSAGEQUEUE <包名>`。
3. 强制停止并重新启动目标应用，确保新进程在 Looper 创建前读取到变更状态。
4. 若关闭后崩溃消失，优先排查反射和测试工具对内部结构的假设。若开启后 monitor contention 消失，旧队列锁可能是原链路的一环。若两种模式下 `dispatchMessage()` 都很长，则继续修复业务回调。

兼容性 A/B 应在 debuggable 构建上执行，并同时观察 monitor contention、消息排队时间、帧表现和启动端到端指标。若锁等待下降而消息排队时间上升，瓶颈可能已转移到 producer 数量或 Looper 端 drain 压力。lock-free 降低的是入队争用，不保证队列不会积压。

兼容性开关适合开发验证与故障隔离，不应成为应用长期依赖的产品配置。

**Q14: [learning] DeliQueue 用什么结构替代“一把锁加一条有序链表”？排序成本转移到了哪里？**

生产者通过 VarHandle CAS 把消息压入共享的 `MessageStack`（Treiber 栈）。Looper 用 `heapSweep()` 将新消息整理到自己独占的两个最小堆：`mSyncHeap` 保存同步消息与屏障，`mAsyncHeap` 保存异步消息。删除消息时，代码先对 `Message.flags` 做 CAS 并设置 `FLAG_REMOVED`，将消息逻辑删除。墓碑节点进入无锁 freelist，再由 Looper 在 `drainFreelist()` 中物理移除。

新结构把工作从多生产者路径转移到 Looper 消费路径：

1. **生产者提交：**压栈路径为 O(1)，不随队列长度线性增长。
2. **Looper 排序：**堆调整每次为 O(log N)。排序成本没有消失，而是从生产者在线性查找插入位置，转移到单个消费者集中整理。
3. **消息顺序：**最小堆按 `when` 排序，同一时间用插入序号 `insertSeq` 保持 FIFO。`sendMessageAtFrontOfQueue()` 使用递减负序号使队首消息优先。
4. **删除成本：**`removeMessages()` 要匹配所有符合项，仍可能遍历既有消息，不能整体宣称为 O(1)。读取线程短暂遇到墓碑节点时会按删除标记忽略。
5. **屏障语义：**屏障生效时同步消息暂缓，到期异步消息可以越过。DeliQueue 不引入业务优先级或新的线程优先级策略。应用可观察的排序仍由 `when`、同时间插入顺序、同步屏障和异步标记决定。

只有 Looper 线程调整堆结构，因此堆操作本身不需要额外 Java 锁。

**Q15: [learning] DeliQueue 为什么禁止在并发路径上复用全局 Message 池？**

Treiber 栈的单指针 CAS 无法自行消除 ABA 问题，而节点被回收后再以新消息身份出现正是经典 ABA 的来源。进入并发队列的 Message 可能仍被删除遍历引用，因此 DeliQueue 路径不把它放回共享池。该路径的 `obtain()` 直接 `new Message()`，`recycleUnchecked()` 只清引用字段。

全局复用会带来以下风险和代价：

1. **ABA 风险：**线程读到栈顶对象 A 后暂停。期间 A 被移除、回收到全局池、再被复用为新消息并重新成为栈顶。只比较对象引用的 CAS 会看到栈顶“仍是 A”，误判栈未变化。
2. **墓碑生命周期：**删除标记节点必须保留到 Looper 物理清理，以免已删除节点又被当作新消息复用。
3. **分配代价：**不复用全局池会比旧路径产生更多小对象。评估 DeliQueue 时应同时观察锁竞争、对象分配速率和 GC，不能只看队列操作时长。

**Q16: [learning] 官方把 Android 17 的新队列称为“无锁 MessageQueue”，这意味着 MessageQueue 里没有任何锁、CAS 一定比锁快吗？**

都不是。“无锁”指核心消息的并发提交、检查与移除不再依赖旧的单一全局监视器锁。它描述的是进展保证，即某个参与线程暂停时，其他线程仍可继续推进。Android 17 的组合实现仍保留多把锁，CAS 与锁的快慢也取决于竞争形态。

实现中仍有锁和协调状态：

1. `mIdleHandlersLock` 保护 IdleHandler 集合。
2. `mFileDescriptorRecordsLock` 保护文件描述符监听记录。
3. legacy 路径仍使用 `synchronized (this)`。
4. 原生轮询、唤醒和退出阶段使用其他原子状态协调。

CAS 也不保证总是更快。低竞争且临界区很短时，锁可能已经足够。高竞争下 CAS 会反复重试，还要处理消息计数、插入序号与唤醒协调。DeliQueue 的收益来自针对队列结构的整体重构，不能简单归结为把每个 `synchronized` 替换为原子变量。

**Q17: [learning] 把依赖 MessageQueue 内部结构的代码迁移到 Android 17 时要注意什么？**

DeliQueue 路径不使用遗留私有字段 `mMessages`。官方迁移说明明确该字段在新路径中会保持 `null`，因此反射遍历它的监控、测试或调试工具不再可靠。迁移重点是移除对私有结构的假设，并把测试改为验证公开行为。

需要检查的依赖包括：

1. 反射读取 `mMessages` 或遍历旧链表的监控和调试工具。
2. 根据 `mMessages` 自制的队列空闲检测。
3. 经 JNI 或 hidden API 直接操作队列内部状态的代码。
4. 依赖反射写入 `static final` 字段的测试工具。
5. 试图改为反射 `MessageStack` 或 `MessageHeap` 的替代实现。这些类型同样是私有结构，后续版本仍可变化。

官方测试工具的迁移基线如下：

1. **Espresso：**升级到 3.7.0 或更高版本。
2. **Robolectric：**升级到 4.17 或更高版本，并从 `@LooperMode(LEGACY)` 迁移到 `@LooperMode(PAUSED)`。
3. **设备端插桩测试：**使用 `TestLooperManager`。API 36 起可用 `peekWhen()` 和 `poll()`。
4. **替代断言：**需要判断队列中是否还有待处理工作时，基于 Handler 语义、IdleHandler 或性能轨迹证据重建，而不是寻找新的内部字段。

**Q18: [learning] Android Messenger 与 AIDL Binder 适合什么通信需求？**

`Messenger` 把 `Message` 封装为 Binder 消息，并交给服务端关联的 Handler/Looper 处理。AIDL 则生成有类型的方法接口。选择取决于是否需要消息队列语义、接口类型约束和并发控制。

1. 选择 `Messenger`：消息种类少、无需复杂返回值，且单个 Looper 串行处理足够时使用。它便于复用 Handler 的队列与线程语义。
2. **选择 AIDL**：需要明确的方法和参数契约、同步返回值，或自行管理服务端并发时使用。
3. **共同边界**：跨进程传输仍由 Binder 承载。两种方式都要处理服务死亡、线程切换和调用失败。`Messenger` 的排队不等于消息必定完成。
