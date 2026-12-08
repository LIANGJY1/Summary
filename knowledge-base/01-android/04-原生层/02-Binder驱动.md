# Binder 驱动（内核层）

> 学习资料（文章模式沉淀，证据等级：二手）。边界：本文回答"Binder 驱动的内核实现：mmap/一次拷贝、四组核心对象、binder_write_read、buffer 分配归还、引用计数与进程退出回收、servicemanager"；Framework 侧 Binder 契约归 [../01-系统架构/02-Binder.md](../01-系统架构/02-Binder.md)。Q1 与 Q3 已按 Android Common Kernel 源码核对。其他题的证据按各题范围说明。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] Binder 驱动怎样用接收映射实现一次拷贝？**

普通内核 Binder 事务的数据由驱动从发送进程的用户地址写入接收进程映射的页面。接收方通过该映射读取数据，省掉内核缓冲区到接收方用户缓冲区的第二次复制。

以 Android Common Kernel 的 android14-6.1 分支为例：

1. **建立接收窗口：**进程打开 Binder 设备后调用 mmap。驱动为该进程建立 Binder 接收虚拟地址区，底层页面在分配事务缓冲区时按需安装。建立映射本身不预填整个窗口的物理页。
2. **从目标窗口分配：**binder_transaction 通过 binder_alloc_new_buf 在目标进程的 binder_alloc 中选取一段空闲地址。A 调 B 的请求占用 B 的窗口，B 回复 A 时反向分配。
3. **写入并交接：**驱动通过 binder_alloc_copy_user_to_buffer 把发送方用户地址上的数据分段写入目标缓冲区，并分别处理对象偏移、Binder 引用和文件描述符。接收线程得到 BR_TRANSACTION 时，数据指针指向本进程映射中的地址。
4. **适用范围：**“一次”描述普通载荷的复制路径。编组、反编组、对象转换以及事务描述符交接仍有开销，驱动也可能多次调用分段复制函数。目标窗口无法分配时，本次事务失败，分配与失败条件见 Q2 和 Q3。

依据：Android Common Kernel android14-6.1，drivers/android/binder.c 的 binder_mmap、binder_transaction、binder_thread_read，以及 binder_alloc.c 的缓冲区分配与复制实现。

**Q2: [learning] 一笔事务的 Binder buffer 如何分配与归还？空间不足时的行为是什么？**

驱动将 `data_size`、`offsets_size` 和 `extra_buffers_size` 分别按指针大小对齐后求和，再从目标进程的空闲 buffer 中分配。找不到足够空间或异步预算不足时，Android 17 AOSP 实现返回 `-ENOSPC`；这不是等待 buffer 释放的阻塞分配。接收方处理完事务后通过 `BC_FREE_BUFFER` 归还 buffer，同步回复本身不会替代这一步。

- 映射属于接收方：A 调用 B，请求占 B 的 `binder_alloc`，B 的回复占 A 的。同步与异步共用映射地址池；AOSP 实现会为异步事务单独记账，具体预算以目标内核为准。
- oneway 的 buffer 要等服务端处理完才归还，高频 oneway 会拉长占用时间。
- 发送方 Parcel 的内存与接收方 Binder 空间是两个指标。`TransactionTooLargeException` 是 Java 层按失败上下文推测的异常，不是驱动返回的精确字节上限。
- 排查 `-ENOSPC`/`ENOSPC` 扩展错误时，先看接收进程的并发事务、大事务与异步占用，而不是假设“这一笔超过了 1MiB”。

**Q3: [learning] Binder 接收窗口分配失败时，怎样判断是地址区、异步预算还是物理内存问题？**

先区分地址区分配和物理页准备。地址区不足或超出异步预算时返回 ENOSPC，只有已找到所需地址范围后，驱动才会为仍未装入的页面准备物理内存。

1. **地址区不可用：**接收者没有可用映射时，分配无法完成，例如映射已关闭时可返回 ESRCH。设置映射时内核限制单个窗口的大小，libbinder 通常请求更小的映射，见 [Binder 架构](../01-系统架构/02-Binder.md) Q2。
2. **空间或预算用尽：**没有足够的连续空闲块，或者本次 oneway 的大小超过剩余异步预算时返回 ENOSPC。查目标进程的在途事务与异步流量，分辨单笔大事务、并发占用或碎片。
3. **物理页准备失败：**地址范围已经选定，分配页面或安装映射仍可能失败。ENOMEM 等错误应结合内存和映射日志判断。这类失败与地址窗口自身的容量上限分别诊断。

依据：Android Common Kernel android14-6.1，drivers/android/binder_alloc.c 的 binder_alloc_mmap_handler 与 binder_alloc_new_buf。

**Q4: [learning] Binder 驱动的 binder_proc、binder_thread、binder_node、binder_ref 分别代表什么，谁引用谁？**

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

**Q5: [learning] Framework 的一次 ioctl 到底传了什么，为什么用户态要把“待写数据”和“待读数据”塞进同一个结构体？**

塞进同一个结构体 `binder_write_read` 是为了在**一次系统调用**里同时完成“投递事务”和“收割回复”两件事，避免两次陷入内核。驱动按 `write_size` 与 `read_size` 分别决定是否执行写侧与读侧处理，再把实际消耗量回写给用户态。

```c
// bionic/libbinder/IPCThreadState.cpp
binder_write_read bwr;
const size_t outAvail = (!doReceive || needRead) ? mOut.dataSize() : 0;
bwr.write_size = outAvail;
bwr.write_buffer = (uintptr_t)mOut.data();
if (doReceive && needRead) {
    bwr.read_size = mIn.dataCapacity();
    bwr.read_buffer = (uintptr_t)mIn.data();
}
bwr.write_consumed = 0;
bwr.read_consumed = 0;
do {
    if (ioctl(mProcess->mDriverFD, BINDER_WRITE_READ, &bwr) >= 0)
        err = NO_ERROR;
    else
        err = -errno;
} while (err == -EINTR);
```

对应的驱动侧按两侧尺寸分派：

```c
// drivers/android/binder.c
static int binder_ioctl_write_read(struct file *filp,
        unsigned int cmd, unsigned long arg, struct binder_thread *thread)
{
    if (copy_from_user(&bwr, ubuf, sizeof(bwr))) { ret = -EFAULT; goto out; }
    if (bwr.write_size > 0)
        ret = binder_thread_write(proc, thread, bwr.write_buffer,
                bwr.write_size, &bwr.write_consumed);
    if (bwr.read_size > 0)
        ret = binder_thread_read(proc, thread, bwr.read_buffer,
                bwr.read_size, &bwr.read_consumed,
                filp->f_flags & O_NONBLOCK);
    if (copy_to_user(ubuf, &bwr, sizeof(bwr))) { ret = -EFAULT; }
    return ret;
}
```

`write_buffer` 里的字节不是裸数据，而是一串命令字：写入侧命令以 `BC_`（binder command）开头，如 `BC_TRANSACTION`、`BC_REPLY`。读出侧以 `BR_`（binder reply）开头，如 `BR_TRANSACTION`、`BR_REPLY`。`binder_thread_write()` 循环读取命令并按类型分派，因此缓冲区是“命令 + 参数”组成的流，不是结构体数组。`write_size`/`read_size` 是提供给驱动的容量，`write_consumed`/`read_consumed` 是本次实际消费的字节数；未消费完可能是正常的缓冲区或等待行为，不能单凭数值不相等推断驱动版本不匹配。

**Q6: [learning] Binder 的引用计数与生命周期是怎样的，为什么会出现“对象已死但句柄还在”？**

`binder_node` 上有引用计数（`node->refs`）与强引用数（`node->strong_refs`）：驱动侧每建立一个 `binder_ref` 记一次 `refs`，业务侧每 acquire 一次记一次 `strong_refs`。`strong_refs` 归零会驱动 `releaseBinder` 类流程。`refs` 归零且无强引用时 node 销毁，向所有曾收到它的进程回发 `BR_DEAD_OBJ`。

服务端进程退出后，客户端的旧句柄不会自动变成可用对象；后续事务可能得到 `BR_DEAD_REPLY`。死亡通知表示远端 Binder 所属进程死亡，不等同于“服务暂时未注册”，也不能仅凭一次 `RemoteException` 判断根因。应结合死亡回调、事务错误和服务注册状态诊断，并按服务发现机制重新获取对象。

**Q7: [learning] 进程退出时 Binder 的资源如何回收，binder_flush 与 binder_release 各负责什么？**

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

**Q8: [learning] servicemanager（ServiceManager）本身是怎么启动和承载的，它和普通服务有什么不同？**

AOSP `servicemanager` 是由 init 启动的原生进程，作为 framework Binder context 的 manager。普通服务通过 `addService` 把名字与 Binder 对象注册到它；客户端查询时经该 context 的 manager node 发起事务。

它的特殊之处在于**它是对应 Binder context 的服务寻址入口**：没有该 context manager，客户端无法按名称查询其中注册的远端服务。启动方式和所用 Binder context 由系统配置决定；AOSP 的 `servicemanager` 通过 `BINDER_SET_CONTEXT_MGR` 注册为 framework Binder 的 context manager：

```c
// drivers/android/binder.c，binder_ioctl_set_ctx_mgr 要点
/* 校验调用方；创建 binder_node 并保存到 context->binder_context_mgr_node */
```

context manager 是驱动为该 Binder context 维护的节点，并对应注册它的服务进程。Android 还可用独立 Binder context 承载其他服务域，例如 HIDL 使用的 `hwservicemanager`；查询接口和注册服务的 context 必须匹配。设备“服务查不到”时，应先确认服务注册到哪个 manager/context，再核对客户端使用的接口。

**Q9: [learning] 从“一次拷贝”的角度看，Parcel 里传大对象时的拷贝次数会怎么变？**

取决于应用如何表示数据。普通 `byte[]` 等对象会被序列化进 Parcel 并占用 Binder 事务缓冲区；Binder 不会自动把超大对象转换成共享内存 fd。应用需要大块数据时，应显式选择共享内存或文件描述符等方案。

普通 Parcel 数据：调用方对象序列化进 `Parcel` → 用户态缓冲区 → 一次 `copy_from_user` 到接收者映射区 → 接收方从本进程地址空间读取。驱动载荷路径通常称为一次拷贝；序列化和反序列化本身仍可能复制数据。

共享内存方案：发送方显式创建共享内存并通过 `ParcelFileDescriptor` 或对应 API 传递 fd；Binder 传递的是 fd 引用，数据页不作为 Parcel 载荷复制。两端映射同一对象可避免在 Binder 缓冲区中复制大块内容，但仍有序列化、映射和同步等成本。`SharedMemory` 等 API 使用此类路径；其他图形对象的传输要按各自接口实现确认，不能一概归为 fd。

选择原则：只有当协议和 API 明确使用共享内存或 fd 时，才可按共享数据路径分析；直接把大字节数组写进 Parcel 仍可能超过事务缓冲区限制并失败。

**Q10: [learning] 诊断 Binder 问题时，官方工具与内核侧观测点各能回答什么问题？**

内核侧观测点回答“事务在哪个阶段停住”，用户态工具回答“调用方是谁”。两者要配合用——只看其中一个会得出错误归因。

若内核启用了并开放 Binder debugfs，可查看其进程状态、事务队列和统计；可用文件与访问权限取决于设备内核配置。Perfetto 的 Binder 事务轨迹可用于关联发起线程、目标线程及事务时序。两类信息分别说明驱动观测到的事务状态和应用/服务端的执行区间，不能单凭一次队列快照断定根因；排查时应将同一事务的发送、接收、服务端处理和回复按时间关联。

**Q11: [learning] Binder 驱动收到事务后，怎样把工作交给服务端线程？**

驱动负责把事务工作排入目标线程或目标进程的队列并唤醒等待者。用户态 libbinder 读出事务后，再调用 Stub 分派服务方法。驱动不直接执行服务代码。

1. **定位目标**：驱动根据 Binder 引用找到目标 node、进程及可处理事务的线程，并为目标进程分配接收缓冲区。
2. **安排工作**：事务进入目标线程队列，或在没有合适线程时进入进程级队列。驱动唤醒等待中的服务线程。线程数未达配置上限且需要扩容时，驱动可向用户态请求创建 Binder 线程。
3. **用户态分派**：线程通过读侧 `BINDER_WRITE_READ` 取出 `BR_TRANSACTION`。libbinder 解码事务，再由 AIDL Stub 按事务码调用服务实现。

同步与 `oneway` 事务在排队、等待回复和缓冲区释放上的行为不同。具体线程选择和唤醒细节随目标内核实现变化。

**Q12: [learning] 从系统调用层重建 Binder 调用语义为什么这么难？BINDER_WRITE_READ 的 ioctl 耗时能当 Binder RPC 耗时吗？**

Binder 驱动只处理 transaction code、flags、目标 handle、数据缓冲区和对象 offsets，方法名与 Java/Kotlin 参数类型不在 Binder 内核 ABI 中——要还原“哪个方法被调用”需要四层证据逐级拼接：syscall 层（ioctl 参数与返回值）、Binder UAPI 层（`BINDER_WRITE_READ` 命令字、transaction code、flags、数据长度）、Parcel 层（interface token、字节序列、对象 offsets）、签名表层（descriptor + code 到方法与参数类型的映射）。签名表必须与 `Build.FINGERPRINT`、AIDL 接口版本和采集器版本绑定，同一个 transaction code 跨系统版本不保证对应同一方法。复杂 Parcelable、vendor 接口和动态注册接口都没有系统性覆盖。

ioctl 耗时不能直接当作单次 RPC 耗时：一次 ioctl 可以同时提交写命令并读取回复，也可能在读侧等待；oneway 调用不等待回复。Android 17 AOSP Binder tracepoint 提供事务标识和进程、线程等关联信息，但不包含完整 Parcel 内容。应结合客户端与服务端的 Perfetto 执行区间，按事务标识重建端到端时间；采集权限与可用轨迹由设备构建和配置决定。
