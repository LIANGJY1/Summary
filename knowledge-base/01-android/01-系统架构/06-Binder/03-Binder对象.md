# 第 29 章　Binder对象

[上一章](02-Binder驱动.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-Binder内存.md)

先按进程、线程、节点和引用画出对象关系。锁顺序及临时引用以 Android Common Kernel 5.15 的 binder.c 和 binder_internal.h 为准。

## 第1节　内核对象与寻址

**Q1: [done] Binder 内核中的核心结构有哪些？**

Binder 驱动用四个结构记录进程、对象、引用和线程。

1. **binder_proc**：进程打开 Binder 设备时由驱动创建。一个 binder_proc 管理多个节点、引用和线程记录。
2. **binder_node**：由服务端的 binder_proc 管理，代表一个本地导出的 Binder 对象。一个节点可被多个 binder_ref 引用。
3. **binder_ref**：由客户端的 binder_proc 管理，指向一个节点。驱动给这条引用分配编号，客户端用这个编号（handle）发起调用。
4. **binder_thread**：由 binder_proc 管理，每条记录对应一个参与通信的线程及其待处理事务。

客户端通过 handle 找到 binder_ref，再经 binder_node 定位服务端。

每个 Server 进程拥有一个 `binder_proc`，其上可挂载多个 `binder_node`（对外暴露的多个服务对象）；每个 Client 进程的 `binder_proc` 中持有若干 `binder_ref`，**每个 `binder_ref` 只指向唯一一个 `binder_node`，而一个 `binder_node` 可以被多个进程的多个 `binder_ref` 同时指向**。

依据为 Linux 5.15 的 drivers/android/binder_internal.h 和 drivers/android/binder.c。

**Q2: [done] binder_proc 管理什么？**

binder_proc 是驱动在内核中为一次 Binder 设备打开创建的管理记录。应用和服务端通常都会打开设备；同一进程独立打开多次，也会有多个 binder_proc。

以 Linux 5.15 的结构为例，先看负责查找的四棵红黑树（字段摘录）。

```c
struct binder_proc {
    struct rb_root threads;
    struct rb_root nodes;
    struct rb_root refs_by_desc;
    struct rb_root refs_by_node;
    /* 其余字段省略 */
};
```

1. **threads**：按线程 ID 查 binder_thread，记录参与通信的线程。
2. **nodes**：按本地 Binder 对象标识查 binder_node，管理本次打开导出的对象。
3. **refs_by_desc**：按 handle 查 binder_ref。handle 是引用的编号，驱动据此查找远端对象。
4. **refs_by_node**：按目标节点查 binder_ref。它与 refs_by_desc 索引同一批引用，用于判断能否复用。

其余常用字段如下。

1. **todo**：保存等待本次打开所关联线程处理的工作。
2. **alloc**：管理接收事务的映射缓冲区。
3. **context**：指向设备所属的 Binder 域，同域的 binder_proc 可共享它。
4. **inner_lock / outer_lock**：分别保护线程、节点等内部状态和引用索引。节点自身还有独立的锁。

例如应用调用 AMS，驱动用应用的 handle 在 refs_by_desc 中找到 binder_ref，再经 binder_node 定位 AMS 的 binder_proc。再次向应用传递同一对象时，驱动可用 refs_by_node 查找并复用引用。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_proc、binder.c 的 binder_open 和 binder_get_ref_for_node_olocked。

**Q3: [done] binder_node 表示什么？**

binder_node 是驱动在内核中为本地导出的 Binder 对象维护的节点。所属 binder_proc 的 nodes 树管理它，多个进程的 binder_ref 可以指向同一节点。

1. **创建**：服务把本地 Binder 对象传给其他进程时，驱动按对象标识查找节点，未找到则创建。ServiceManager 也有自己的节点。
2. **定位**：proc 指向对象所属的 binder_proc。ptr 和 cookie 保存服务端用户态传来的对象标识，驱动不直接解引用它们。
3. **引用**：refs 记录指向该节点的 binder_ref。服务进程退出后，节点可能因外部引用暂时保留，此时 proc 可为空。
4. **异步**：has_async_transaction 和 async_todo 用于让同一节点的 oneway 事务按序分发。

例如 AMS 注册服务后，应用拿到的 binder_ref 指向 AMS 的节点。驱动沿 node->proc 找到服务端。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_node、binder.c 的 binder_new_node、binder_node_release。

**Q4: [done] binder_ref 如何引用远端对象？**

binder_ref 是驱动在内核中为引用方维护的远端对象引用。引用方的 binder_proc 管理它；一个 binder_ref 指向一个 binder_node，多个引用方可指向同一节点。

1. **proc / node**：proc 指向持有引用的 binder_proc，node 指向被引用的 binder_node。
2. **data.desc**：引用编号，用户态称 handle。驱动收到调用时，在调用方的 refs_by_desc 中按编号查引用。
3. **data.strong / weak**：记录该引用的强、弱引用计数。death 保存按需注册的死亡通知信息。
4. **复用**：驱动通过 refs_by_node 按目标节点查已有引用，找到后复用。不同进程的 handle 可以相同，含义各自独立。

例如应用的 handle 8 对应一个 binder_ref，驱动沿它的 node 找到 AMS。直接把数字 8 复制给另一进程无法传递引用。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_ref、binder_ref_data，binder.c 的 binder_get_ref_olocked 和 binder_get_ref_for_node_olocked。

**Q5: [done] binder_thread 管理什么？**

binder_thread 是驱动在内核中维护的线程通信记录。每个 binder_proc 按线程 ID 管理参与通信的 binder_thread；它关联已有线程，驱动不会用它创建线程。

1. **归属**：proc 指向所属 binder_proc，pid 标识线程，task 指向内核的 task_struct。
2. **待办**：todo 保存发给该线程的工作，wait 用于等待工作到来。
3. **同步调用**：transaction_stack 记录未完成的同步事务，帮助匹配回复及嵌套调用。
4. **线程池**：服务端用户态线程进入 Binder 循环后等待事务。驱动可向用户态请求增加线程，用户态负责创建。

例如服务端线程读到事务后，用户态 Stub 执行业务方法；同步回复由驱动按事务栈关联到等待的调用方线程。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_thread、binder.c 的 binder_get_thread_ilocked、binder_transaction 和 binder_thread_read。

**Q6: [done] binder_work 如何表示待办任务？**

binder_work 是驱动使用的工作队列项，标记待处理工作的类型。它通常嵌在事务、节点或死亡通知等结构中，队列通过它找到对应工作。

1. **entry**：把工作项挂入队列。队列可属于 binder_proc、binder_thread 或节点的 async_todo。
2. **type**：区分事务、事务完成、节点引用变化、死亡通知等工作。驱动按类型找到宿主结构并处理。
3. **投递**：驱动把事务的 work 放到目标线程或进程队列，唤醒等待线程。线程通过驱动读取时，驱动返回 BR_TRANSACTION 等命令给用户态。
4. **异步排队**：同一节点已有 oneway 事务时，后续事务可进入 async_todo。前一事务缓冲区释放后，驱动再投递下一项。

例如应用调用 AMS，驱动将事务工作加入目标队列；服务端读到 BR_TRANSACTION 后，由用户态 Stub 执行业务。binder_work 本身不保存业务参数。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_work、binder.c 的 binder_proc_transaction、binder_thread_read 和 binder_free_buf。

**Q7: [learning] binder_ref 为何需要两棵红黑树？**

客户端发起调用时，驱动按句柄找引用。服务对象再次传入同一进程时，驱动按节点找已有引用，避免为同一目标反复分配句柄。

1. **发起调用**：客户端使用句柄 8，binder_get_ref_olocked 在 refs_by_desc 查编号，随后取出目标节点。
2. **交付对象**：驱动已经知道节点，要判断接收进程是否持有它。binder_get_ref_for_node_olocked 查 refs_by_node，命中即可复用同一引用，无须遍历全部句柄。
3. **新增引用**：同一 binder_ref 内嵌两个树节点。Linux 5.15 的编号选择会从有序索引前端寻找空位，若小编号连续占用，最坏需检查 O(n) 个已有编号。

查找现有引用的树操作最坏为 O(log n)，分配新编号还可能顺序寻找空缺。树的平衡机制见 [树与红黑树](../../../10-数据结构与算法/03-树与红黑树.md)。

依据：Linux 5.15 的 binder_internal.h、binder_get_ref_olocked 和 binder_get_ref_for_node_olocked。

**Q8: [done] Binder 寻址机制是什么？**

Binder 寻址机制解决跨进程调用时，如何找到目标 Binder 对象及其所在进程的问题。驱动通过 handle 找到内核中的目标节点，再将事务送到服务端。

以应用调用 AMS 为例，寻址分为四步。

1. **找到 ServiceManager**：调用方使用 handle 0。驱动从当前 Binder 域的 binder_context 中取出管理者的 binder_node，定位 ServiceManager。
2. **注册服务**：AMS 向 ServiceManager 注册 `activity` 和本地 Binder 对象。驱动为该对象创建或复用 binder_node，并为 ServiceManager 创建或复用指向它的 binder_ref。
3. **获取服务**：应用向 ServiceManager 查询 `activity`。驱动找到 AMS 的节点，为应用创建或复用指向该节点的 binder_ref，并返回应用可用的 handle。
4. **调用服务**：应用携带 handle 发起事务。驱动在应用的引用树中找到 binder_ref，经 binder_node 定位 AMS 所在进程并投递事务。

```text
handle 0 → 当前域的管理节点 → ServiceManager

应用 handle → 应用的 binder_ref → AMS 的 binder_node → 服务端 binder_proc
```

取得服务引用后，业务调用无需经过 ServiceManager。同一个节点在不同进程中的 handle 可以不同，驱动在传递引用时负责转换，直接复制 handle 数字无法传递引用。

依据：Linux 5.15 drivers/android/binder.c 的 binder_ioctl_set_ctx_mgr、binder_transaction、binder_translate_binder、binder_translate_handle。

**Q9: [learning] 驱动如何转换对象和句柄？**

驱动保留对象对应的 binder_node，根据接收方决定交付本地对象标识还是接收方自己的句柄。进程 A 把对象交给 B 后，B 可以继续转交引用，无须把服务实现在各进程间复制。

1. A 写入本地对象时，flattenBinder 编码本地 Binder 类型、标识和 cookie。驱动查找或建立 A 的节点，在 B 建立或复用引用，把对象改成句柄类型。
2. B 把代理交给 C 时，驱动先在 B 中按句柄找到节点，再为 C 查找或建立引用。B 和 C 的整数即使相同也没有跨进程比较意义。
3. B 把代理交还 A 时，驱动发现目标拥有该节点，恢复本地标识和 cookie。直接 writeInt 发送句柄数值不会触发转换，接收方也不能据此取得访问能力。

依据：Linux 5.15 的 binder.c 中 binder_translate_binder、binder_translate_handle 和 Android 13 的 Parcel.cpp。

## 第2节　引用复用与死亡通知

**Q10: [learning] 重复查服务会复用代理吗？**

底层的远端引用和代理可以复用，最外层的 AIDL 业务代理仍可能每次新建。因此不能用两次业务代理的 Java 对象地址判断服务是否换了实例。

1. 驱动在接收方按节点查 refs_by_node，已存在的引用可复用其编号。多个业务变量保存这个引用，不要求每个变量占一个新句柄。
2. Android 13 的 ProcessState::getStrongProxyForHandle 按句柄找缓存项，尝试安全取得原生对象。找不到或原对象已无法取得时才创建 BpBinder，旧对象销毁时还要防止清除替代项。
3. javaObjectForIBinder 把原生对象交给 BinderProxy.getInstance。它按本进程中的原生对象标识查弱引用，仍存活的包装可以复用。
4. 普通 Java 生成接口的 Stub.asInterface 在本地接口不匹配时会构造业务 Proxy。对同一个远端 IBinder 连续包装两次，业务对象可能不相等，但 asBinder 返回相同的引用。

排查代理增长时，先区分高频临时包装与不断导出新 Stub。若每次注册都 new 一个回调 Stub，服务端看到的是不同节点，无法靠相同业务参数自动合并。进一步排查见[内存故障](../../03-系统服务/06-内存管理/04-内存故障.md)。

依据：Linux 5.15 的 binder_get_ref_for_node_olocked、Android 13 的 ProcessState.cpp、android_util_Binder.cpp 和 BinderProxy.java。

**Q11: [learning] 空 Binder 为什么能当令牌？**

服务端可以按 Binder 引用识别同一个会话，无须调用令牌上的业务方法。令牌还能被转交，持有令牌与创建令牌是两件不同的事。

1. 客户端创建一个 Binder 并在申请资源时传给服务。服务用收到的 IBinder 作键保存资源记录，再次收到同一令牌时可定位该记录。重新创建的 Binder 即使没有字段，也对应另一对象。
2. 服务可监听客户端提供的远端令牌，在客户端进程死亡时释放资源。若令牌由服务自己创建，监听本地令牌无法获知哪个客户端退出。
3. 引用可以转交。若只允许原申请者释放资源，还应把记录绑定到经验证的调用身份，并核对资源归属。

依据：Android 13 的 IBinder.java、Binder.java 和 Linux 5.15 的 binder_translate_handle。

**Q12: [learning] 如何区分 PID、句柄、节点号和事务号？**

进程号标识进程，句柄标识某张引用表中的目标，节点号标识驱动中的对象，事务号标识一次传输。四者不能通过数值换算，只能结合同一时段的引用表和事件关联。

假设进程 A 的句柄 7 与进程 B 的句柄 3 都引用服务 S 的同一个节点。两个客户端各调用一次相同方法。

- **句柄**：属于各自打开的 Binder 上下文。单独记录 7 不能确定目标，引用释放后整数也可能复用。
- **节点调试编号**：对应驱动维护的实体节点，可辅助确认两个引用是否指向同一实体。服务重启后同名注册可能换节点。
- **事务调试编号**：每笔传输单独标识，用于配对发送和接收。两笔相同方法调用各有自己的编号，一次回复也有新的编号。
- **进程和线程号**：定位执行者。进程死亡后编号可复用，要配合启动时间和追踪区间判断。

若只有一份客户端异常日志且没有对应时刻的驱动记录，不能拿重启后的句柄表反推故障当时的目标。应同时记录接口、方法、连接代次和业务请求编号。

依据：Linux 5.15 的 binder_internal.h、binder_trace.h 和 binder.c 中 print_binder_ref_olocked。

**Q13: [learning] linkToDeath 如何通知客户端？**

客户端向驱动登记对远端节点的死亡通知。驱动发现节点失去所有者后投递 BR_DEAD_BINDER，客户端的 Binder 线程再分发给已注册的 DeathRecipient。

1. BpBinder 首次需要通知时经 IPCThreadState 提交 BC_REQUEST_DEATH_NOTIFICATION，携带句柄与用于回找代理的 cookie。同一代理可以在用户态维护多个接收者。
2. 若关联时节点已死亡，驱动可立即排入死亡工作。若先完成登记，节点释放路径会为已登记的引用排入工作。
3. 客户端读出 cookie 后调用 sendObituary，并提交 BC_DEAD_BINDER_DONE 确认处理。对端线程卡住但进程仍存活时，这套机制无法替代超时检测。

依据：Linux 5.15 的 binder.c 和 Android 13 的 BpBinder.cpp、IPCThreadState.cpp。

**Q14: [learning] 服务死亡后代理为何还在？**

代理是客户端进程里的对象，远端进程退出不会清空客户端的 Java 变量。客户端可以继续持有旧引用，但它无法让已死亡的服务恢复，也不会自动指向重启后的服务。

1. **正常释放**：驱动跟踪引用方的强弱计数及节点的本地、内部和临时引用，条件满足后才能回收节点。释放最后一个客户端强引用不等于服务进程死亡。
2. **远端退出**：节点失去所属进程后仍可能被本地引用指向。已登记死亡通知的客户端可收到 BR_DEAD_BINDER，同步事务也可能收到 BR_DEAD_REPLY。
3. **服务恢复**：同名服务重新注册会产生新的对象引用。客户端需要重新获取代理，旧句柄不会自动改指新服务。

依据：drivers/android/binder.c 的 binder_node_release、binder_transaction、binder_thread_read。

**Q15: [learning] binder_flush 和 binder_release 有何区别？**

binder_flush 通知相关等待线程返回，binder_release 在打开文件的最后一个引用释放后安排清理。只关闭一个 fd 不一定触发 binder_release。

1. **binder_flush** 安排延迟刷新，标记相关线程需要返回并唤醒等待者。
2. **binder_release** 安排延迟释放，清理线程、待处理工作、节点和引用。仍有外部引用的节点可以暂时保留为失效节点。
3. **业务边界**：进程异常退出也会触发内核资源清理，但业务注销代码未必运行。跨进程会话应能通过死亡通知等机制清理。

用 dup 后分两次关闭的场景理解区别。关闭一个描述符时，其他引用仍可能保留底层文件，不能把首次关闭当成全部驱动资源回收的时刻。

依据：drivers/android/binder.c 的 binder_fops、binder_deferred_flush、binder_deferred_release。

**Q16: [learning] 线程退出等于服务死亡吗？**

单个线程退出可能中断它正在处理的同步请求，但其他线程仍能为存活的服务节点工作。服务进程退出或对应的 binder_proc 被释放，节点才失去所有者。

1. Android 13 的 IPCThreadState.threadDestructor 在正常线程退出清理中可发送 BINDER_THREAD_EXIT。驱动清理该线程的等待状态、待处理工作和事务栈。
2. 如果线程退出时仍背负待回复的同步请求，binder_thread_release 可以沿调用链发送 BR_DEAD_REPLY。此时不能只凭这次调用失败断定所有服务节点都已死亡。
3. 进程退出触发更大范围的清理。观察同一进程其他服务是否同时失效、是否发生死亡通知以及进程启动时间是否变化，再决定是恢复一次操作还是重建全部依赖。

普通 Java 服务方法抛异常不等价于线程退出。框架可能已经捕获异常并写入回复，原生致命崩溃则常导致整个进程退出。

依据：Android 13 的 IPCThreadState::threadDestructor 与 Linux 5.15 的 binder_thread_release、binder_send_failed_reply、binder_deferred_release。

## 第3节　注册身份与退出清理

**Q17: [learning] 同一对象注册两个名称会创建几个节点？**

在同一打开实例内重复传递同一个仍存活的本地对象，驱动通常复用其节点。服务名由管理者维护，不参与节点查找。

核验时比较服务管理器中的两个名称与接收端的目标身份。若每次注册都构造新 Stub，即使它们共用一份业务状态，也会形成不同对象。

**Q18: [learning] 为何不能用 PID 代替节点？**

一个进程可以发布多个对象，还能在运行期间增删对象。PID 只能定位进程，不能决定这次请求交给其中哪一个实现。

system_server 同时承载多个系统服务。两个方法码相同的请求到达同一进程，接收端仍需利用节点提供的本地标识分别分派。

**Q19: [learning] 客户端能直接用 ptr 和 cookie 吗？**

它们由对象所属进程提供，驱动在向拥有者分派时带回相应信息。其他进程一般收到自己的句柄。

本地对象扁平化时，libbinder 可以分别保存弱引用控制结构和本地实现的地址。驱动把这些值当作标识，业务端不能把日志里的值当成跨进程指针。

**Q20: [learning] 进程退出后为何还保留死节点？**

其他进程可能仍持有指向该节点的引用，驱动需要表示目标已经消失并完成后续清理。

判断泄漏要在持有方释放引用后再次采样。单次看到 dead nodes 只能说明对象的拥有进程已经离开，无法证明某个客户端一直忘记释放。

**Q21: [learning] 线程、节点和缓冲区何时创建？**

binder_open 只建立进程侧的管理结构。线程首次进入相应驱动路径时才需要线程记录，本地对象导出时才需要节点，接收具体事务时才为它分配缓冲区。

| 对象 | 典型创建时机 | 容易混淆的地方 |
|---|---|---|
| binder_thread | 线程首次进入需要线程记录的 ioctl 或 poll | 记录一个已有线程，不会新建用户态线程 |
| binder_node | 本地 Binder 对象首次导出，或注册上下文管理者 | 打开设备本身不会发布服务 |
| 接收映射 | ProcessState 调用 mmap | 先建立接收地址范围 |
| binder_buffer | 驱动为目标进程分配一笔事务的接收空间 | 每笔事务按需占用接收区 |

servicemanager 首次查询协议版本时，Linux 5.15 的 binder_ioctl 在区分具体命令之前先调用 binder_get_thread，因此 BINDER_VERSION 就可能创建线程记录。看到 binder_thread 不能证明线程池已启动，更不能证明已经处理过业务请求。

依据：Linux 5.15 `drivers/android/binder.c` 的 binder_ioctl、binder_poll、binder_new_node、binder_transaction 和 binder_mmap。

## 第4节　引用计数与节点生命周期

**Q22: [learning] 驱动如何同步强弱引用？**

驱动汇总各进程对节点的引用需求，在节点需要取得或释放相应引用时通知所有者。一个进程内复制多个指向同一代理的智能指针，无须逐次通知远端。

1. 代理侧通过 BC_INCREFS 和 BC_ACQUIRE 管理弱引用和强引用。前者维持引用关系，后者使本地实体在远程强持有期间保持可用。
2. 所有者侧收到 BR_INCREFS、BR_ACQUIRE 后操作本地引用，并用 BC_INCREFS_DONE、BC_ACQUIRE_DONE 确认接管。驱动在交接期间保留相应状态。
3. 代理侧通过 BC_RELEASE、BC_DECREFS 交还引用。其他客户端仍持有时，节点可能继续存活。即便所有者收到 BR_RELEASE，本地业务强引用也可能阻止析构。

依据：Android 13 的 IPCThreadState.cpp、BpBinder.cpp 和 Linux 5.15 的 binder.c。

**Q23: [learning] 驱动为什么要给节点加临时引用？**

查到节点后可能需要释放查找用的锁，再执行后续操作。临时引用让节点在这段时间内仍有有效的内核存储。

比较 binder_get_node 和 binder_put_node 的配对路径。对象仍有临时引用，并不保证拥有进程仍然存活，投递时还要检查目标状态。

**Q24: [learning] binder_ref 与代理是一一对应吗？**

不同层统计的对象不能直接等同。驱动引用描述持有进程与目标节点的关系，原生代理和 Java 包装还有各自的缓存与生命周期。

同一服务被两个业务 Manager 使用，可能共用一条底层引用。排查时把订阅条目、Java 包装、BpBinder 与驱动引用分开计数，再比较注销前后的变化。

**Q25: [learning] 驱动如何为新引用分配句柄？**

驱动在目标进程的描述符索引中寻找可用编号，为新引用建立索引。上下文管理者有特殊的编号规则。

观察 binder_inc_ref_for_node 和 binder_get_ref_for_node_olocked。引用释放后编号可能重新使用，因此相隔很久的两条日志即便 PID 和句柄都相同，也应核对节点编号和进程代次。

## 第5节　等待队列与锁

**Q26: [learning] 驱动如何管理等待线程？**

binder_thread 将链表节点嵌入自己的结构体。驱动从进程的等待链表选到节点后，可根据成员在结构体中的位置还原 binder_thread。

![空双向循环链表的头节点指向自己](assets/ahao/01-10.png)

*阿豪《学穿 Binder》001 图 10。空双向循环链表的头节点指向自己。*

![加入第一个元素后头节点与元素互相连接](assets/ahao/01-11.png)

*阿豪《学穿 Binder》001 图 11。加入第一个元素后头节点与元素互相连接。*

![再从头部插入第二个元素后链表顺序发生变化](assets/ahao/01-12.png)

*阿豪《学穿 Binder》001 图 12。再从头部插入第二个元素后链表顺序发生变化。*

![链表成员地址与外层结构体起始地址的差值](assets/ahao/01-13.png)

*阿豪《学穿 Binder》001 图 13。链表成员地址与外层结构体起始地址的差值。*

1. 空链表的 next 和 prev 都指向表头。判断是否有人等待时，要区分空链表和只含一个元素的链表。
2. 图中是通用头插示例。实际选择哪条线程要看驱动的插入和取出位置、线程是否有资格接收进程工作，不能凭示意图推断严格的公平顺序。
3. list_entry 根据成员名和结构体类型还原外层对象。同一线程可以有多个不同用途的成员，传错成员名就无法还原正确地址。

依据：Linux 5.15 的 binder_select_thread_ilocked、binder_thread_read 和 `include/linux/list.h`。

例如 binder_thread 的等待链表成员表示线程可接进程工作，线程自己的 todo 则保存定向任务。一个链表成员不能同时挂进两条独立链表，读代码要看具体使用了哪个成员。

**Q27: [learning] 有了进程表为何还要引用树？**

binder_procs 便于遍历已经打开设备的进程状态，事务寻址则从发送方的句柄索引开始。知道有哪些进程，并不能说明调用者持有哪些远端对象。

![hlist 的通用哈希桶示例，节点保存 next 和指向前一链接位置的 pprev](assets/ahao/01-14.png)

*阿豪《学穿 Binder》001 图 14。hlist 的通用哈希桶示例，节点保存 next 和指向前一链接位置的 pprev。*

hlist 可以用作哈希桶中的链，也可以单独作为链表。Linux 5.15 中 binder_procs 是一个 hlist 头，图中多个桶的数组不能直接当成 Binder 的进程表。

普通调用携带句柄 8 时，驱动查当前 binder_proc 的 refs_by_desc，再沿 binder_ref 找到节点和目标进程。另一个进程的句柄 8 可以代表完全不同的服务。

**Q28: [learning] 线程、节点和待办任务如何索引？**

前两种操作按键定位，待办任务主要按队列关系取出。选择容器要看查找时已经知道什么。

在一个 binder_proc 内，线程树按线程号定位，节点树按本地对象标识定位。todo 链表组织工作顺序。全局进程集合即使用哈希链表节点串联，也不能据此推断每一次查找都按哈希完成。

**Q29: [learning] 进程锁和节点锁各保护什么？**

一个进程可以持有多个远端对象的引用，一个 Binder 节点也可以被多个进程引用。引用表、节点自身和工作队列的共享范围不同，驱动分别用三类锁保护它们。

| 锁 | 保护的主要状态 | 典型操作 |
|---|---|---|
| binder_proc 的 outer_lock | 引用表及按句柄、节点建立的两套索引 | 根据句柄查找 binder_ref |
| binder_node 的 lock | 节点自身的共享状态 | 修改节点的引用状态 |
| binder_proc 的 inner_lock | 线程树、节点树、待办队列和线程事务栈 | 给目标线程投递工作 |

binder_open 初始化两把进程锁。节点锁在创建节点时初始化。把节点插入进程的节点树和改变节点自身的引用状态，是两种不同的受保护操作。

同一路径需要嵌套持锁时，基本顺序为 outer_lock → 节点锁 → inner_lock。跨进程还要遵守额外的嵌套限制。一次远程调用不会因此从发出到返回一直持有这三把锁，业务代码自己的锁也不会由驱动释放。

依据：Linux 5.15 `drivers/android/binder.c` 文件头的 Locking overview 和 `drivers/android/binder_internal.h`。

**Q30: [learning] Binder 三类自旋锁按什么顺序获取？**

内核 5.15 的主要顺序是进程外锁 outer_lock、节点锁 node->lock、进程内锁 inner_lock。外锁保护引用，节点锁保护节点字段，内锁保护线程、工作队列和事务栈等。

读 binder.c 文件头的锁约定时还要检查跨进程嵌套。同级锁不能在两个进程之间任意嵌套。分析一次引用转换时，给每次加锁标明所属进程和受保护的数据。
