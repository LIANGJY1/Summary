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

**Q3: [learning] Binder 为什么用红黑树管理对象和引用？**

驱动既要按 handle 查引用，也要判断某个节点是否已有引用。红黑树支持有序查找、插入和删除，避免每次遍历全部对象。

1. **nodes**：按用户态对象标识查本上下文导出的 binder_node。
2. **refs_by_desc**：按 handle 查 binder_ref，用于发起事务。
3. **refs_by_node**：按目标节点查已有 binder_ref，复用引用。它与 refs_by_desc 索引的是同一批引用。

查找复杂度为 O(log n)。树由驱动在相应锁保护下访问。

依据：Linux 5.15 drivers/android/binder_internal.h、binder.c。

**Q4: [learning] Binder 寻址机制是什么？**

客户端先向当前域的 ServiceManager 查询服务，再用取得的 handle 调用目标。驱动根据调用方的引用表定位服务节点。

1. **找 ServiceManager**：驱动将 handle 0 解析为当前 Binder 上下文的管理节点。
2. **获取服务**：ServiceManager 按名称返回 Binder 引用，驱动为客户端建立或复用 binder_ref，并返回对应 handle。
3. **调用服务**：驱动在调用方的 refs_by_desc 中查 handle，经 binder_ref 找到 binder_node，再定位目标进程。

```text
客户端 handle → binder_ref → binder_node → 服务端 binder_proc
```

后续业务调用无需经过 ServiceManager。handle 只在对应进程的 Binder 上下文中有效。

依据：Linux drivers/android/binder.c 的 binder_transaction、binder_translate_handle。

**Q5: [learning] 为什么服务进程已死，客户端还持有 Binder 句柄？**

句柄代表本地引用，不能保证远端进程仍然存活。强引用能维持对象生命周期，却无法阻止进程崩溃或被终止。

1. **正常释放**。驱动跟踪引用方的强弱计数及节点的本地、内部和临时引用，条件满足后才能回收节点。释放最后一个客户端强引用不等于服务进程死亡。
2. **远端退出**。节点失去所属进程后仍可能被本地引用指向。已登记死亡通知的客户端可收到 BR_DEAD_BINDER，同步事务也可能收到 BR_DEAD_REPLY。
3. **服务恢复**。同名服务重新注册会产生新的对象引用。客户端需要重新获取代理，旧句柄不会自动改指新服务。

依据：drivers/android/binder.c 的 binder_node_release、binder_transaction、binder_thread_read。

**Q6: [learning] binder_flush 与 binder_release 如何清理 Binder 资源？**

flush 负责通知等待线程返回，release 在文件对象最后一个引用释放后安排上下文清理。关闭一个描述符未必触发最终释放。

1. **binder_flush** 安排延迟刷新，标记相关线程需要返回并唤醒等待者。
2. **binder_release** 安排延迟释放，清理线程、待处理工作、节点和引用。仍有外部引用的节点可以暂时保留为失效节点。
3. **业务边界**。进程异常退出也会触发内核资源清理，但业务注销代码未必运行。跨进程会话应能通过死亡通知等机制清理。

依据：drivers/android/binder.c 的 binder_fops、binder_deferred_flush、binder_deferred_release。
