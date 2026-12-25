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

**Q7: [learning] Binder 为什么用红黑树管理对象、引用和线程？**

红黑树是自动保持近似平衡的二叉搜索树，通过节点颜色约束和局部旋转将树高限制在 O(log n)，避免有序输入下退化成链表。Binder 需要频繁按线程 ID、对象标识和 handle 编号查找并增删记录，红黑树既保证单次树查找稳定为 O(log n)，又无需预分配哈希桶，并支持按编号有序遍历。红黑树的五条性质、树高证明及插入删除修复细节见[树与红黑树](../../../10-数据结构与算法/03-树与红黑树.md)。

**Binder 用什么键查什么**

每个 binder_proc 维护四棵红黑树，驱动按通信场景选树。

1. **threads**：按线程 ID 查 binder_thread，找到参与通信的线程记录。
2. **nodes**：按本地对象标识 ptr 查 binder_node，找到本地导出的节点。
3. **refs_by_desc**：按 handle（引用编号 desc）查 binder_ref，用于调用远端对象。
4. **refs_by_node**：按目标 binder_node 的内核地址查 binder_ref，判断是否已有引用。它与 refs_by_desc 索引同一批引用。

例如应用持有 AMS 的 handle 8，驱动在引用树中按大小比较定位。

```text
应用的 refs_by_desc
       5 黑
      /    \
    2 红   8 红

查 8：8 > 5 → 向右 → 找到 desc 为 8 的 binder_ref
      → binder_node → AMS 的 binder_proc
```

1. **调用时**：驱动在调用方的 refs_by_desc 中查 handle，再经 binder_ref 找到目标节点。
2. **传递对象时**：驱动在接收方的 refs_by_node 中查目标节点，已有引用就复用，没有才创建引用并加入两棵引用树。

**为什么选择红黑树**

1. **查找有界**：即使 handle 编号递增，红黑树高度仍为 O(log n)；有序链表按键查找最坏为 O(n)。
2. **增删可控与零额外分配**：定位后仅需至多常数次旋转即可恢复平衡，树操作为 O(log n)。Linux 将 `rb_node` 直接嵌入 binder_ref 等宿主结构体，树操作无需另分配包装节点。
3. **与哈希表的取舍**：哈希表平均查找可达 O(1)，但需要管理桶容量、扩容与碰撞退化。红黑树无需预设桶数，也能按键顺序遍历寻找空闲编号。

树操作的复杂度不代表整次 Binder 操作的复杂度。Linux 5.15 为新引用分配编号时会按序遍历 refs_by_desc 寻找可用最小编号，该步骤最坏为 O(n)。

依据：Linux 5.15 Documentation/core-api/rbtree.rst、drivers/android/binder_internal.h、binder.c 的 binder_get_ref_olocked 和 binder_get_ref_for_node_olocked。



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

**Q9: [learning] 为什么服务进程已死，客户端还持有 Binder 句柄？**

句柄代表本地引用，不能保证远端进程仍然存活。强引用能维持对象生命周期，却无法阻止进程崩溃或被终止。

1. **正常释放**。驱动跟踪引用方的强弱计数及节点的本地、内部和临时引用，条件满足后才能回收节点。释放最后一个客户端强引用不等于服务进程死亡。
2. **远端退出**。节点失去所属进程后仍可能被本地引用指向。已登记死亡通知的客户端可收到 BR_DEAD_BINDER，同步事务也可能收到 BR_DEAD_REPLY。
3. **服务恢复**。同名服务重新注册会产生新的对象引用。客户端需要重新获取代理，旧句柄不会自动改指新服务。

依据：drivers/android/binder.c 的 binder_node_release、binder_transaction、binder_thread_read。



**Q10: [learning] binder_flush 与 binder_release 如何清理 Binder 资源？**

flush 负责通知等待线程返回，release 在文件对象最后一个引用释放后安排上下文清理。关闭一个描述符未必触发最终释放。

1. **binder_flush** 安排延迟刷新，标记相关线程需要返回并唤醒等待者。
2. **binder_release** 安排延迟释放，清理线程、待处理工作、节点和引用。仍有外部引用的节点可以暂时保留为失效节点。
3. **业务边界**。进程异常退出也会触发内核资源清理，但业务注销代码未必运行。跨进程会话应能通过死亡通知等机制清理。

依据：drivers/android/binder.c 的 binder_fops、binder_deferred_flush、binder_deferred_release。
