# Binder 内核对象与生命周期

**Q1: [done] Binder 内核中的核心结构有哪些？**

Binder 驱动用四个结构记录进程、对象、引用和线程。

1. **binder_proc**：进程打开 Binder 设备时由驱动创建。一个 binder_proc 管理多个节点、引用和线程记录。
2. **binder_node**：由服务端的 binder_proc 管理，代表一个本地导出的 Binder 对象。一个节点可被多个 binder_ref 引用。
3. **binder_ref**：由客户端的 binder_proc 管理，指向一个节点。驱动给这条引用分配编号，客户端用这个编号（handle）发起调用。
4. **binder_thread**：由 binder_proc 管理，每条记录对应一个参与通信的线程及其待处理事务。

客户端通过 handle 找到 binder_ref，再经 binder_node 定位服务端。

每个 Server 进程拥有一个 `binder_proc`，其上可挂载多个 `binder_node`（对外暴露的多个服务对象）；每个 Client 进程的 `binder_proc` 中持有若干 `binder_ref`，**每个 `binder_ref` 只指向唯一一个 `binder_node`，而一个 `binder_node` 可以被多个进程的多个 `binder_ref` 同时指向**。

依据为 Linux 5.15 的 drivers/android/binder_internal.h 和 drivers/android/binder.c。

**Q2: [done] binder_proc 详解？**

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

**Q3: [done] binder_node 详解？**

binder_node 是驱动在内核中为本地导出的 Binder 对象维护的节点。所属 binder_proc 的 nodes 树管理它，多个进程的 binder_ref 可以指向同一节点。

1. **创建**：服务把本地 Binder 对象传给其他进程时，驱动按对象标识查找节点，未找到则创建。ServiceManager 也有自己的节点。
2. **定位**：proc 指向对象所属的 binder_proc。ptr 和 cookie 保存服务端用户态传来的对象标识，驱动不直接解引用它们。
3. **引用**：refs 记录指向该节点的 binder_ref。服务进程退出后，节点可能因外部引用暂时保留，此时 proc 可为空。
4. **异步**：has_async_transaction 和 async_todo 用于让同一节点的 oneway 事务按序分发。

例如 AMS 注册服务后，应用拿到的 binder_ref 指向 AMS 的节点。驱动沿 node->proc 找到服务端。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_node、binder.c 的 binder_new_node、binder_node_release。

**Q4: [done] binder_ref 详解？**

binder_ref 是驱动在内核中为引用方维护的远端对象引用。引用方的 binder_proc 管理它；一个 binder_ref 指向一个 binder_node，多个引用方可指向同一节点。

1. **proc / node**：proc 指向持有引用的 binder_proc，node 指向被引用的 binder_node。
2. **data.desc**：引用编号，用户态称 handle。驱动收到调用时，在调用方的 refs_by_desc 中按编号查引用。
3. **data.strong / weak**：记录该引用的强、弱引用计数。death 保存按需注册的死亡通知信息。
4. **复用**：驱动通过 refs_by_node 按目标节点查已有引用，找到后复用。不同进程的 handle 可以相同，含义各自独立。

例如应用的 handle 8 对应一个 binder_ref，驱动沿它的 node 找到 AMS。直接把数字 8 复制给另一进程无法传递引用。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_ref、binder_ref_data，binder.c 的 binder_get_ref_olocked 和 binder_get_ref_for_node_olocked。

**Q5: [done] binder_thread 详解？**

binder_thread 是驱动在内核中维护的线程通信记录。每个 binder_proc 按线程 ID 管理参与通信的 binder_thread；它关联已有线程，驱动不会用它创建线程。

1. **归属**：proc 指向所属 binder_proc，pid 标识线程，task 指向内核的 task_struct。
2. **待办**：todo 保存发给该线程的工作，wait 用于等待工作到来。
3. **同步调用**：transaction_stack 记录未完成的同步事务，帮助匹配回复及嵌套调用。
4. **线程池**：服务端用户态线程进入 Binder 循环后等待事务。驱动可向用户态请求增加线程，用户态负责创建。

例如服务端线程读到事务后，用户态 Stub 执行业务方法；同步回复由驱动按事务栈关联到等待的调用方线程。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_thread、binder.c 的 binder_get_thread_ilocked、binder_transaction 和 binder_thread_read。

**Q6: [done] binder_work 详解？**

binder_work 是驱动使用的工作队列项，标记待处理工作的类型。它通常嵌在事务、节点或死亡通知等结构中，队列通过它找到对应工作。

1. **entry**：把工作项挂入队列。队列可属于 binder_proc、binder_thread 或节点的 async_todo。
2. **type**：区分事务、事务完成、节点引用变化、死亡通知等工作。驱动按类型找到宿主结构并处理。
3. **投递**：驱动把事务的 work 放到目标线程或进程队列，唤醒等待线程。线程通过驱动读取时，驱动返回 BR_TRANSACTION 等命令给用户态。
4. **异步排队**：同一节点已有 oneway 事务时，后续事务可进入 async_todo。前一事务缓冲区释放后，驱动再投递下一项。

例如应用调用 AMS，驱动将事务工作加入目标队列；服务端读到 BR_TRANSACTION 后，由用户态 Stub 执行业务。binder_work 本身不保存业务参数。

依据：Linux 5.15 drivers/android/binder_internal.h 的 binder_work、binder.c 的 binder_proc_transaction、binder_thread_read 和 binder_free_buf。

**Q7: [learning] 为什么同一个 binder_ref 要挂两棵红黑树？查找和分配都只要 O(log n) 吗？**

按句柄发起调用与按节点复用引用需要两个查找方向。单次按键查树的最坏复杂度为 O(log n)，分配新编号还可能扫描已有引用。

1. **发起调用**：客户端使用句柄 8，binder_get_ref_olocked 在 refs_by_desc 查编号，随后取出目标节点。
2. **交付对象**：驱动已经知道节点，要判断接收进程是否持有它。binder_get_ref_for_node_olocked 查 refs_by_node，命中即可复用同一引用，无须遍历全部句柄。
3. **新增引用**：同一 binder_ref 内嵌两个树节点。Linux 5.15 的编号选择会从有序索引前端寻找空位，若小编号连续占用，最坏需检查 O(n) 个已有编号。

有序索引既能查键也能按序遍历。不要把一次查树的复杂度外推到包含编号分配、缓冲区分配、复制和调度的整笔事务。树本身的平衡机制见[树与红黑树](../../../10-数据结构与算法/03-树与红黑树.md)。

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

**Q9: [learning] 同一个 Binder 从 A 传给 B，再转给 C 或传回 A，接收方各拿到什么？**

驱动保留节点身份，按接收进程重写对象表示。第三方 C 得到自己的句柄，节点所有者 A 收回本地对象表示。

1. A 写入本地对象时，flattenBinder 编码本地 Binder 类型、标识和 cookie。驱动查找或建立 A 的节点，在 B 建立或复用引用，把对象改成句柄类型。
2. B 把代理交给 C 时，驱动先在 B 中按句柄找到节点，再为 C 查找或建立引用。B 和 C 的整数即使相同也没有跨进程比较意义。
3. B 把代理交还 A 时，驱动发现目标拥有该节点，恢复本地标识和 cookie。直接 writeInt 发送句柄数值不会触发转换，接收方也不能据此取得访问能力。

依据：Linux 5.15 的 binder.c 中 binder_translate_binder、binder_translate_handle 和 Android 13 的 Parcel.cpp。

**Q10: [learning] 同一个远程 Binder 反复传给客户端，会创建多少个代理？**

要分开看驱动引用、原生 BpBinder、Java BinderProxy 和 AIDL 业务 Proxy。已有对象仍有效时，底层多处可以复用，最外层业务包装仍可能反复创建。

1. 驱动在接收方按节点查 refs_by_node，已存在的引用可复用其编号。多个业务变量保存这个引用，不要求每个变量占一个新句柄。
2. Android 13 的 ProcessState::getStrongProxyForHandle 按句柄找缓存项，尝试安全取得原生对象。找不到或原对象已无法取得时才创建 BpBinder，旧对象销毁时还要防止清除替代项。
3. javaObjectForIBinder 把原生对象交给 BinderProxy.getInstance。它按本进程中的原生对象标识查弱引用，仍存活的包装可以复用。
4. 普通 Java 生成接口的 Stub.asInterface 在本地接口不匹配时会构造业务 Proxy。对同一个远端 IBinder 连续包装两次，业务对象可能不相等，但 asBinder 返回相同的引用。

排查代理增长时，先区分高频临时包装与不断导出新 Stub。若每次注册都 new 一个回调 Stub，服务端看到的是不同节点，无法靠相同业务参数自动合并。进一步排查见[内存故障](../../03-系统服务/06-内存管理/03-内存故障.md)。

依据：Linux 5.15 的 binder_get_ref_for_node_olocked、Android 13 的 ProcessState.cpp、android_util_Binder.cpp 和 BinderProxy.java。

**Q11: [learning] 一个没有业务方法的 Binder 为什么也能当会话令牌？**

Binder 引用跨进程传递后仍指向同一节点，服务可用它关联会话。令牌标识的是这份引用所代表的会话，持有者可能变化。

1. 客户端创建一个 Binder 并在申请资源时传给服务。服务用收到的 IBinder 作键保存资源记录，再次收到同一令牌时可定位该记录。重新创建的 Binder 即使没有字段，也对应另一对象。
2. 服务可监听客户端提供的远端令牌，在客户端进程死亡时释放资源。若令牌由服务自己创建，监听本地令牌无法获知哪个客户端退出。
3. 引用可以转交。若只允许原申请者释放资源，还应把记录绑定到经验证的调用身份，并核对资源归属。

依据：Android 13 的 IBinder.java、Binder.java 和 Linux 5.15 的 binder_translate_handle。

**Q12: [learning] 调用者进程号、Binder 句柄、节点编号和事务编号能相互换算吗？**

这些编号的分配范围与生命周期不同，没有固定换算关系。要通过同一时段的进程引用表和事务事件把它们关联起来。

假设进程 A 的句柄 7 与进程 B 的句柄 3 都引用服务 S 的同一个节点。两个客户端各调用一次相同方法。

- **句柄**：属于各自打开的 Binder 上下文。单独记录 7 不能确定目标，引用释放后整数也可能复用。
- **节点调试编号**：对应驱动维护的实体节点，可辅助确认两个引用是否指向同一实体。服务重启后同名注册可能换节点。
- **事务调试编号**：每笔传输单独标识，用于配对发送和接收。两笔相同方法调用各有自己的编号，一次回复也有新的编号。
- **进程和线程号**：定位执行者。进程死亡后编号可复用，要配合启动时间和追踪区间判断。

若只有一份客户端异常日志且没有对应时刻的驱动记录，不能拿重启后的句柄表反推故障当时的目标。应同时记录接口、方法、连接代次和业务请求编号。

依据：Linux 5.15 的 binder_internal.h、binder_trace.h 和 binder.c 中 print_binder_ref_olocked。

**Q13: [learning] linkToDeath 注册后，驱动怎样把死亡事件送回客户端？**

客户端 libbinder 为远端引用申请死亡通知，驱动在节点失去所属进程后返回 BR_DEAD_BINDER。客户端线程再把通知交给已登记的接收者。

1. BpBinder 首次需要通知时经 IPCThreadState 提交 BC_REQUEST_DEATH_NOTIFICATION，携带句柄与用于回找代理的 cookie。同一代理可以在用户态维护多个接收者。
2. 若关联时节点已死亡，驱动可立即排入死亡工作。若先完成登记，节点释放路径会为已登记的引用排入工作。
3. 客户端读出 cookie 后调用 sendObituary，并提交 BC_DEAD_BINDER_DONE 确认处理。对端线程卡住但进程仍存活时，这套机制无法替代超时检测。

依据：Linux 5.15 的 binder.c 和 Android 13 的 BpBinder.cpp、IPCThreadState.cpp。

**Q14: [learning] 为什么服务进程已死，客户端还持有 Binder 句柄？**

句柄代表本地引用，不能保证远端进程仍然存活。强引用能维持对象生命周期，却无法阻止进程崩溃或被终止。

1. **正常释放**：驱动跟踪引用方的强弱计数及节点的本地、内部和临时引用，条件满足后才能回收节点。释放最后一个客户端强引用不等于服务进程死亡。
2. **远端退出**：节点失去所属进程后仍可能被本地引用指向。已登记死亡通知的客户端可收到 BR_DEAD_BINDER，同步事务也可能收到 BR_DEAD_REPLY。
3. **服务恢复**：同名服务重新注册会产生新的对象引用。客户端需要重新获取代理，旧句柄不会自动改指新服务。

依据：drivers/android/binder.c 的 binder_node_release、binder_transaction、binder_thread_read。

**Q15: [learning] binder_flush 与 binder_release 如何清理 Binder 资源？**

flush 负责通知等待线程返回，release 在文件对象最后一个引用释放后安排上下文清理。关闭一个描述符未必触发最终释放。

1. **binder_flush** 安排延迟刷新，标记相关线程需要返回并唤醒等待者。
2. **binder_release** 安排延迟释放，清理线程、待处理工作、节点和引用。仍有外部引用的节点可以暂时保留为失效节点。
3. **业务边界**：进程异常退出也会触发内核资源清理，但业务注销代码未必运行。跨进程会话应能通过死亡通知等机制清理。

依据：drivers/android/binder.c 的 binder_fops、binder_deferred_flush、binder_deferred_release。

**Q16: [learning] 一个 Binder 工作线程退出和整个服务进程死亡，对客户端有何区别？**

线程退出可能中断它正在处理的同步请求，而服务节点仍属于存活的进程。整个进程或对应 Binder 上下文释放时，相关节点才失去所有者。

1. Android 13 的 IPCThreadState.threadDestructor 在正常线程退出清理中可发送 BINDER_THREAD_EXIT。驱动清理该线程的等待状态、待处理工作和事务栈。
2. 如果线程退出时仍背负待回复的同步请求，binder_thread_release 可以沿调用链发送 BR_DEAD_REPLY。此时不能只凭这次调用失败断定所有服务节点都已死亡。
3. 进程退出触发更大范围的清理。观察同一进程其他服务是否同时失效、是否发生死亡通知以及进程启动时间是否变化，再决定是恢复一次操作还是重建全部依赖。

普通 Java 服务方法抛异常不等价于线程退出。框架可能已经捕获异常并写入回复，原生致命崩溃则常导致整个进程退出。

依据：Android 13 的 IPCThreadState::threadDestructor 与 Linux 5.15 的 binder_thread_release、binder_send_failed_reply、binder_deferred_release。
