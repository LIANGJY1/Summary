# Binder mmap 与一次拷贝

**Q1: [done] copy_from_user 与 copy_to_user 解析？**

用户空间与内核空间互相拷数据的一对内核函数：from_user 用户→内核、to_user 内核→用户，返回未拷字节数（0 成功）；因两空间页表隔离、用户指针不可直接解引用而生，坏地址报错不崩内核——传统 IPC 借它进/出内核各一次，Binder 靠接收方 mmap 省掉出内核一次（Q4）。

以进程 B 传数据给进程 A 为例，传统 IPC（管道、消息队列、Socket）的标准路径：

1. **发送方陷入内核** → 进程 B 把数据放入用户缓冲区，发起系统调用（write/send）。
2. **第 1 次拷贝（用户态 → 内核态）** → 内核开辟中转缓冲区，copy_from_user() 把数据拷进内核缓冲区。
3. **第 2 次拷贝（内核态 → 用户态）** → 进程 A 发起系统调用（read/recv），copy_to_user() 把数据拷到 A 的用户空间。

这就是传统 IPC"两次数据拷贝"的开销来源。

依据：include/linux/uaccess.h；drivers/android/binder.c（binder_ioctl_write_read）。

**Q2: [learning] Binder 的 mmap 会立即分配整块物理内存吗？**

不会。mmap 划出接收进程的虚拟内存区域（Virtual Memory Area，VMA），驱动建立页索引和初始空闲块，事务数据页按需安装。

1. ProcessState 让内核选择起点。页大小为 4 KiB 时，申请长度为 1024 − 2 × 4 = 1016 KiB。要证明有保护页，还需要相邻区间的保留和访问限制证据。
2. binder_alloc_mmap_handler 创建页指针数组，把初始空闲块加入分配器。数组有位置不代表对应物理页已分配。
3. MAP_NORESERVE 涉及内存预留策略。何时装页取决于驱动分配事务缓冲区的路径。

依据：Android 13 的 ProcessState.cpp 和 Linux 5.15 的 binder.c、binder_alloc.c。

**Q3: [learning] 接收区只读，驱动怎样写入？用户读到空洞会怎样？**

只读限制接收进程通过用户地址写入。驱动可以通过内核地址写同一物理页，用户访问空洞不会触发正常的事务分配。

1. libbinder 请求 PROT_READ，binder_mmap 拒绝带 VM_WRITE 的映射并清除 VM_MAYWRITE，阻止接收方通过 mprotect 取得写权限。发送方仍能写自己的出站 Parcel。
2. 分配事务时，分配器按需安装页面。复制路径用 kmap 取得内核地址，按页写入后解除临时映射。
3. 若用户读取空洞并进入 binder_vm_fault，驱动返回 VM_FAULT_SIGBUS，进程可能收到 SIGBUS。已归还的块可能仍有页面映射，读得出字节也不能证明数据仍有效。

依据：Android 13 的 ProcessState.cpp 和 Linux 5.15 的 binder.c、binder_alloc.c。

**Q4: [learning] Binder 的一次拷贝究竟从哪里拷到哪里？**

驱动把普通请求载荷从发送进程的用户地址复制到接收进程已映射或按需装入的物理页。接收线程直接读这些页，省去内核中转区到接收方用户缓冲区的第二次载荷复制。

以 A 调 B 为例，图中两条访问路径指向同一份接收数据。

```text
A 的出站 Parcel ── 驱动分段复制 ──→ B 的接收页
                                    ↑
B 的入站 Parcel ── 引用 B 的映射地址 ─┘
```

1. binder_transaction 在 B 的分配器中为请求选一块空间。binder_alloc_copy_user_to_buffer 逐页复制普通字段，特殊对象还要校验和改写。
2. binder_thread_read 交付 BR_TRANSACTION，描述符里的指针已是 B 可读的用户地址。B 的 IPCThreadState 用 ipcSetDataReference 让入站 Parcel 引用它。
3. 若 B 同步回复 A，驱动另在 A 的窗口分配回复块。两次单方向传输不能合计成一次，读取为 Java 数组等操作还会产生应用侧复制。

依据：Linux 5.15 的 binder_transaction、binder_alloc_copy_user_to_buffer、binder_thread_read，Android 13 的 IPCThreadState::executeCommand。

**Q5: [learning] 一次拷贝为什么还能看到多次 copy_from_user 和 copy_to_user？**

一次拷贝按单方向普通载荷从发送地址到接收映射的复制次数计算。系统调用控制结构、对象修正、请求与回复以及 Java 编解码都要另算。

假设计数服务接收一个普通 byte 数组，返回一个整数。沿 Linux 5.15 的驱动路径分别跟踪三类数据。

1. **命令**：binder_ioctl_write_read 从用户地址取得 binder_write_read，binder_thread_write 解析 BC_TRANSACTION 与事务描述。即使载荷为空也需要传递控制信息。
2. **请求**：binder_alloc_copy_user_to_buffer 可以按页分段复制。假设每页 4 KiB，一段 6 KiB 普通数据从页内偏移 3 KiB 开始，会分别经过 1、4、1 KiB 三段。每个字节仍只沿这条路径写入目标页一次。
3. **交付**：binder_thread_read 将返回命令和事务描述写回接收线程的读缓冲区，其中的数据指针指向接收映射。此处可以出现 copy_to_user，无须把整个数组再搬一遍。

服务返回的整数走反方向的另一笔载荷复制。Java 端若要创建 byte 数组，还要从 Parcel 读出字节。用内核函数调用次数或应用堆分配次数验证“一次”都会混淆计量对象。

依据：Linux 5.15 的 binder_ioctl_write_read、binder_thread_write、binder_thread_read 与 binder_alloc_copy_user_to_buffer。

**Q6: [learning] 为什么不能把发送方的 Parcel 直接映射到接收进程，实现零拷贝？**

直接共享发送方的普通堆页，会同时引入页内其他数据暴露、并发改写和释放时机问题。Binder 将普通载荷复制到接收方的受控缓冲区，并转换其中的对象引用。

设一次请求只占堆页中间 200 字节。直接建立页映射会把页内不属于这次请求的数据一起纳入可访问范围。即使接收端只读，发送端原来的可写映射仍可能修改内容，异步发送后立刻复用内存也会影响接收者。

Binder 复制完成后，发送者可以回收自己的出站 Parcel，接收者在独立的缓冲区生命周期内读取。对象偏移表还允许驱动把发送方句柄改成接收方有效的表示。复制本身不保证在发送者并发修改源数据时形成业务一致的快照，发送前仍应稳定数据。

若业务能提供独占区域、只读交付和明确的释放协议，可把主体放在 SharedMemory，Binder 只传元数据与描述符。

依据：Linux 5.15 的 binder_transaction、binder_translate_handle 和 Android 13 的 SharedMemory.setProtect。

**Q7: [learning] 谁负责归还 Binder 缓冲区？同步回复会自动释放请求吗？**

接收者通过 BC_FREE_BUFFER 归还自己收到的缓冲区。请求与回复分别属于两端的接收窗口，提交 BC_REPLY 不能代替归还请求。

1. **分配**：驱动分别对齐请求数据、对象偏移表和附加缓冲区，在目标进程选连续地址。请求 A → B 占用 B，回复 B → A 占用 A。
2. **绑定**：Android 13 的 IPCThreadState 对普通请求和回复使用 ipcSetDataReference，并附上 freeBuffer 回调。用户态 Parcel 引用驱动缓冲区时，驱动不能提前复用它。
3. **归还**：Parcel 释放这份引用时，freeBuffer 把 BC_FREE_BUFFER 和缓冲区地址写入当前线程的 mOut。命令实际送达驱动并通过检查后，空间才能复用。Java 调用 recycle 和驱动收到命令未必同一时刻。
4. **异步例外**：oneway 没有业务回复，接收方仍要归还请求。当前异步块释放还会推动同一节点排队的下一笔工作。

验证时把请求接收、回复发出和缓冲释放事件分别标记。只见调用方已返回，无法断定目标窗口已经恢复。

依据：Android 13 的 IPCThreadState::executeCommand、waitForResponse、freeBuffer，Linux 5.15 的 binder_free_buf。

**Q8: [learning] 为什么常说 Binder 有 1 MiB、512 KiB 和 64 KiB 三种限制？**

它们分别可能指映射规模、异步预算的近似值和接口设计建议。没有一个数字能单独推出某笔请求一定成功。

以 Android 13 的 libbinder、4 KiB 页面和 Linux 5.15 示例实现计算，假定没有额外的设备定制。

| 数值 | 推导或出处 | 使用边界 |
|---|---|---|
| 1016 KiB | 1024 减两页 | 单个接收映射的申请长度 |
| 508 KiB | 初始映射的一半 | 该接收方共享的异步预算 |
| 64 KiB | IBinder.getSuggestedMaxIpcSizeBytes | 给接口设计的建议值 |

若两个发往同一进程的 oneway 各需要 260 KiB，第一笔缓冲区尚未归还时，第二笔已经超过初始异步预算。即使它们指向不同 Binder 节点也一样。实际分配还会考虑对象、对齐和驱动记账。

同步请求不受这笔异步专项预算控制，但和异步请求竞争接收窗口。小于 64 KiB 的请求也可能在窗口拥塞时失败。异常名称的判断阈值要另外查看 Java 原生桥。

依据：Android 13 的 ProcessState.cpp、IBinder.java，Linux 5.15 的 binder_alloc_mmap_handler 和 binder_alloc_new_buf_locked。

**Q9: [learning] 为什么空闲总量足够仍报 ENOSPC？Binder 怎样挑选和合并空闲块？**

单个事务需要一段连续的接收虚拟地址。分配器按大小寻找能容纳请求的空闲块，回收时可以合并相邻空闲块，不能跨过仍在使用的块。

以下为教学模型，假定有效窗口只有 100 KiB，所有数字已经包含对齐开销，忽略异步预算。

1. 依次占用 A、B、C 各 30 KiB，末尾余 10 KiB。
2. 归还 A 和 C。C 与末尾合并形成 40 KiB，加上 A 共空闲 70 KiB，中间仍有 B。此时申请 50 KiB 失败，最大可用块只有 40 KiB。
3. 归还 B，前后空闲区可以合并，原申请才有机会成功。底层物理页不需要连续。

Linux 5.15 的 free_buffers 按可用大小组织，allocated_buffers 用于定位已分配块，地址顺序链表帮助找到相邻区域。若失败日志显示最大空闲块小于实际对齐需求，可支持碎片判断。只有总空闲字节无法下结论。

依据：drivers/android/binder_alloc.c 的 binder_alloc_new_buf_locked、binder_free_buf_locked、binder_delete_free_buffer。

**Q10: [learning] 提交 BC_FREE_BUFFER 后，为什么进程内存没有马上下降？**

归还事务块、解除页面映射和回收物理内存是不同事件。地址区可以重新分配时，底层页仍可能由相邻事务使用，或暂时保留等待回收。

1. 若两个小事务共用一页，释放第一个不能撤销第二个仍在读的页。此时可复用的空闲块增加，驻留页数未必变化。
2. 完全空闲的页可以进入可回收列表，内存压力下由收缩器回收。新的事务也可能先重新使用这些页。进程建立的整个虚拟窗口仍保留。
3. 排查时分别看已分配块数量、在途事务和页状态。压测后块数恢复但映射长度不变符合预期，若停止流量后仍有大量在用块，再查接收者长期持有的回复 Parcel 和积压请求。

依据：Linux 5.15 的 binder_alloc.c 中 binder_update_page_range、binder_free_buf_locked、binder_alloc_free_page。

**Q11: [learning] Binder 分配失败，如何区分窗口不足、异步预算耗尽和内存不足？**

先按请求或回复方向找到接收进程，再检查映射状态、异步预算、最大空闲块和内存分配错误。单个 Java 异常无法区分这些原因。

1. **映射不可用**：binder_alloc_new_buf_locked 找不到有效映射时可返回 ESRCH。检查进程退出、重新启动和映射关闭时间，不能拿新实例的空闲量解释旧故障。
2. **异步预算不足**：对 oneway，驱动先检查 free_async_space 是否足以覆盖本笔开销，不足可返回 ENOSPC。对照发送者占用与未归还异步块。
3. **连续空间不足**：没有足够大的空闲块也会返回 ENOSPC。最大块小于请求但总量足够时，考虑碎片。同步和异步都可能受影响。
4. **内存分配失败**：物理页、映射或分配器元数据准备失败可出现 ENOMEM。核对分配失败位置和同时段内存压力，不能仅凭错误码断定系统耗尽物理内存。

控制变量时固定接收者，先降低并发，再分别缩小请求和回复。若只改变回复便消除故障，重点看原调用方的接收窗口。

依据：Linux 5.15 的 binder_alloc_new_buf_locked、binder_update_page_range、binder_alloc_new_buf 和 binder_transaction。
