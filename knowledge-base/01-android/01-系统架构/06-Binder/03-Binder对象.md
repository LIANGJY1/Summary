# Binder 内核对象与生命周期

**Q1: [learning] Binder 驱动的 binder_proc、binder_thread、binder_node、binder_ref 分别代表什么，谁引用谁？**

`binder_proc` 是一个进程在 Binder 侧的全局上下文，`binder_thread` 是该进程内的一个线程，`binder_node` 是服务端 Binder 对象的内核化身，`binder_ref` 是客户端进程对该 `binder_node` 的引用。引用方向是 `binder_proc` 持有本进程 `binder_thread` 的红黑树，客户端 `binder_proc` 经 `binder_ref` 指向服务端 `binder_node`。

这四者的分工可帮助理解 Binder 对象与引用关系：

- **进程与线程是两层**。`binder_thread` 有线程自己的 `todo` 队列和等待队列；进程另有进程级 `todo` 队列。驱动可将工作排入指定线程、进程队列或节点的异步队列，再唤醒合适的等待者。
- **node 与 ref 分离**。`binder_node` 由其所属 Binder context 与服务端对象管理（同一对象在对应 context 中关联其 node），`binder_ref` 进程私有（每个客户端进程各有一个 ref，但 `ref->node` 指向同一个 node）。客户端发事务时给的 `handle` 就是 `binder_ref` 在该进程 `ref_by_id` 表中的下标，驱动据 handle 反查 node 与目标 proc。
- **node 的存活与客户端引用相关**。内核保留 node，直到本地引用、客户端 `binder_ref`、临时引用等均释放。服务端进程退出时，内核将 node 标为失效，并为注册过死亡通知的客户端引用排入 `BR_DEAD_BINDER`。

```c
// drivers/android/binder.c，binder_transaction() 的 handle 反查段
if (tr->target.handle) {
    ref = binder_get_ref_olocked(proc, tr->target.handle, true);
    target_node = ref->node;
    target_proc = target_node->proc;
} else {
    target_node = binder_context_mgr_node;   // handle == 0 才是 ServiceManager
    target_proc = target_node->proc;
}
```

边界：每个 Binder context 最多有一个 `binder_context_mgr_node`；`handle == 0` 在该 context 中指向它。设备可同时有不同 Binder context，例如 framework Binder 与硬件服务 Binder，不能将它们的 context manager 当成一个全局 node。排查“Binder 通了但拿到的对象不对”时，先确认所用 Binder context 与 handle。

**Q2: [learning] Binder 的引用计数与生命周期是怎样的，为什么会出现“对象已死但句柄还在”？**

`binder_node` 上有引用计数（`node->refs`）与强引用数（`node->strong_refs`）：驱动侧每建立一个 `binder_ref` 记一次 `refs`，业务侧每 acquire 一次记一次 `strong_refs`。`strong_refs` 归零会驱动 `releaseBinder` 类流程。`refs` 归零且无强引用时 node 销毁，向所有曾收到它的进程回发 `BR_DEAD_OBJ`。

服务端进程退出后，客户端的旧句柄不会自动变成可用对象；后续事务可能得到 `BR_DEAD_REPLY`。死亡通知表示远端 Binder 所属进程死亡，不等同于“服务暂时未注册”，也不能仅凭一次 `RemoteException` 判断根因。应结合死亡回调、事务错误和服务注册状态诊断，并按服务发现机制重新获取对象。

**Q3: [learning] 进程退出时 Binder 的资源如何回收，binder_flush 与 binder_release 各负责什么？**

在 Android 17 AOSP Binder 文件操作中，`binder_flush` 标记该进程的等待线程需要返回并唤醒等待者；最后关闭 Binder 文件时，`binder_release` 延迟执行进程级资源清理。进程退出关闭文件时由内核调用这些文件操作，无须应用先主动注销 Binder 服务。

```c
// drivers/android/binder.c，文件操作表
static const struct file_operations binder_fops = {
    .owner          = THIS_MODULE,
    .poll           = binder_poll,
    .unlocked_ioctl = binder_ioctl,
    .compat_ioctl   = binder_ioctl,
    .mmap           = binder_mmap,
    .open           = binder_open,
    .flush          = binder_flush,
    .release        = binder_release,
};
```

`binder_open` 在此处创建并挂上 `binder_proc`：

```c
// drivers/android/binder.c
static int binder_open(struct inode *inode, struct file *filp)
{
    struct binder_proc *proc;
    proc = kzalloc(sizeof(*proc), GFP_KERNEL);
    filp->private_data = proc;
    /* 进程所有 binder_thread 以红黑树挂在 proc->threads 下 */
}
```

边界：线程退出不销毁 `binder_thread` 上的待处理事务语义——内核线程池与工作线程要区分，线程池线程退出时其 work 会被重新派发或取消，直接 `clone` 出的线程退出则其 `todo` 队列随线程一起清理。判断规则：客户端进程被 kill 后服务端仍持有服务端对象引用，依赖的是“进程死亡通知 + 引用计数归零”这条路径，不依赖服务端的主动解注册。因此服务端必须对 `DeadObjectException` 幂等，不能假设客户端会正常调用 `unbind`。
