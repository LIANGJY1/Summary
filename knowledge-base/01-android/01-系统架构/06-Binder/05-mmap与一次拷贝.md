# Binder mmap 与一次拷贝

**Q1: [done] copy_from_user 与 copy_to_user 解析？**

用户空间与内核空间互相拷数据的一对内核函数：from_user 用户→内核、to_user 内核→用户，返回未拷字节数（0 成功）；因两空间页表隔离、用户指针不可直接解引用而生，坏地址报错不崩内核——传统 IPC 借它进/出内核各一次（Q8），Binder 靠接收方 mmap 省掉出内核一次（Q9）。

以进程 B 传数据给进程 A 为例，传统 IPC（管道、消息队列、Socket）的标准路径：

1. **发送方陷入内核** → 进程 B 把数据放入用户缓冲区，发起系统调用（write/send）。
2. **第 1 次拷贝（用户态 → 内核态）** → 内核开辟中转缓冲区，copy_from_user() 把数据拷进内核缓冲区。
3. **第 2 次拷贝（内核态 → 用户态）** → 进程 A 发起系统调用（read/recv），copy_to_user() 把数据拷到 A 的用户空间。

这就是传统 IPC"两次数据拷贝"的开销来源。

依据：include/linux/uaccess.h；drivers/android/binder.c（binder_ioctl_write_read）。

**Q2: [learning] 为什么常规管道读写通常要复制两次载荷？**

以两个进程分别调用 write 和 read 传递普通字节数组为例，管道缓冲区与两个用户缓冲区分别存放数据。

1. **写入**。内核将发送方用户缓冲区的数据复制到管道缓冲区。
2. **读出**。内核再把管道中的数据复制到接收方用户缓冲区。
3. **范围**。这是普通读写的载荷路径。共享映射、特殊零拷贝接口和 Binder 接收映射不能直接套用该结论。

**Q3: [learning] Binder 驱动怎样用接收映射实现一次拷贝？**

普通内核 Binder 事务的数据由驱动从发送进程的用户地址写入接收进程映射的页面。接收方通过该映射读取数据，省掉内核缓冲区到接收方用户缓冲区的第二次复制。

以 Android Common Kernel 的 android14-6.1 分支为例：

1. **建立接收窗口：**进程打开 Binder 设备后调用 mmap。驱动为该进程建立 Binder 接收虚拟地址区，底层页面在分配事务缓冲区时按需安装。建立映射本身不预填整个窗口的物理页。
2. **从目标窗口分配：**binder_transaction 通过 binder_alloc_new_buf 在目标进程的 binder_alloc 中选取一段空闲地址。A 调 B 的请求占用 B 的窗口，B 回复 A 时反向分配。
3. **写入并交接：**驱动通过 binder_alloc_copy_user_to_buffer 把发送方用户地址上的数据分段写入目标缓冲区，并分别处理对象偏移、Binder 引用和文件描述符。接收线程得到 BR_TRANSACTION 时，数据指针指向本进程映射中的地址。
4. **适用范围：**“一次”描述普通载荷的复制路径。编组、反编组、对象转换以及事务描述符交接仍有开销，驱动也可能多次调用分段复制函数。目标窗口无法分配时，本次事务失败。

依据：Android Common Kernel android14-6.1，drivers/android/binder.c 的 binder_mmap、binder_transaction、binder_thread_read，以及 binder_alloc.c 的缓冲区分配与复制实现。

**Q4: [learning] 一笔事务的 Binder buffer 如何分配与归还？**

Binder 事务缓冲区从接收方的映射窗口中分配，由接收方通过 BC_FREE_BUFFER 归还。同步回复不会自动替代请求缓冲区的释放。

1. **计算空间**。驱动将业务数据、对象偏移表和额外缓冲区大小分别对齐后求和。
2. **分配与占用**。A 请求 B 占用 B 的窗口，B 回复 A 占用 A 的窗口。同步和异步事务共用空闲地址空间，异步事务另有预算。
3. **归还**。接收端释放引用驱动缓冲区的 Parcel 后，libbinder 可提交释放命令。oneway 即使发送方已返回，排队中的请求仍会占用接收窗口。

依据：Android Common Kernel android14-6.1 的 binder_alloc.c、binder.c，libbinder 的 IPCThreadState::freeBuffer。

**Q5: [learning] Binder 接收窗口分配失败时，怎样判断是地址区、异步预算还是物理内存问题？**

先区分地址区分配和物理页准备。地址区不足或超出异步预算时返回 ENOSPC，只有已找到所需地址范围后，驱动才会为仍未装入的页面准备物理内存。

1. **地址区不可用：**接收者没有可用映射时，分配无法完成，例如映射已关闭时可返回 ESRCH。设置映射时内核限制单个窗口的大小，libbinder 通常请求更小的映射。
2. **空间或预算用尽：**没有足够的连续空闲块，或者本次 oneway 的大小超过剩余异步预算时返回 ENOSPC。查目标进程的在途事务与异步流量，分辨单笔大事务、并发占用或碎片。
3. **物理页准备失败：**地址范围已经选定，分配页面或安装映射仍可能失败。ENOMEM 等错误应结合内存和映射日志判断。这类失败与地址窗口自身的容量上限分别诊断。

依据：Android Common Kernel android14-6.1，drivers/android/binder_alloc.c 的 binder_alloc_mmap_handler 与 binder_alloc_new_buf。
