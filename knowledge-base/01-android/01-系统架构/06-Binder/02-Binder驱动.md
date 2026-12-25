# Binder 驱动与一次拷贝

**Q1: [done] copy_from_user 与 copy_to_user 解析？**

用户空间与内核空间互相拷数据的一对内核函数：from_user 用户→内核、to_user 内核→用户，返回未拷字节数（0 成功）；因两空间页表隔离、用户指针不可直接解引用而生，坏地址报错不崩内核——传统 IPC 借它进/出内核各一次（Q8），Binder 靠接收方 mmap 省掉出内核一次（Q9）。

以进程 B 传数据给进程 A 为例，传统 IPC（管道、消息队列、Socket）的标准路径：

1. **发送方陷入内核** → 进程 B 把数据放入用户缓冲区，发起系统调用（write/send）。
2. **第 1 次拷贝（用户态 → 内核态）** → 内核开辟中转缓冲区，copy_from_user() 把数据拷进内核缓冲区。
3. **第 2 次拷贝（内核态 → 用户态）** → 进程 A 发起系统调用（read/recv），copy_to_user() 把数据拷到 A 的用户空间。

这就是传统 IPC"两次数据拷贝"的开销来源。

依据：include/linux/uaccess.h；drivers/android/binder.c（binder_ioctl_write_read）。



**Q2: [done] Binder 驱动是什么？**

Binder 驱动是 Linux 内核中的虚拟字符设备驱动（drivers/android/binder.c），不驱动任何硬件，专职跨进程通信：维护进程上下文、实体引用表、事务缓冲区与线程唤醒。

1. **身份** → 以 /dev/binder（及 /dev/vndbinder、/dev/hwbinder）暴露设备节点，经杂项字符设备或 binderfs 注册；无块设备语义。
2. **职责** → 按发送方引用表定位接收方进程，把数据一次拷进接收方 mmap 好的缓冲区，唤醒目标线程；服务逻辑仍在服务进程用户态执行。
3. **入口** → 应用不直接调驱动函数，一律经 open/mmap/ioctl/poll 走 VFS 文件操作表（binder_fops）进入内核。
4. **为什么没有硬件也做成驱动** → 正是为搭条目 3 的便车：不新增系统调用（加 syscall 要动内核全局表、bionic、SELinux，难进主线）；进程退出自动 close 即回收全部上下文，epoll、fork 继承、/dev 权限管控按 fd 语义白拿——驱动形态是便车不是负担。
5. **边界** → Binder Driver 说的是"内核中的身份与职责"，LKM 说的是"代码加载进内核的方式"——两个概念；Android 上 Binder 通常内建进内核镜像。

依据：drivers/android/binder.c（binder_fops :6446、device_initcall(binder_init) :6605）。

用户态通过设备节点取得 fd，再经 ioctl 提交或读取 Binder 命令。接收方通过 mmap 建立的区域访问事务载荷。

**Q3: [learning] Binder 驱动为何不需要对应的硬件设备？**

Binder 是由内核提供的虚拟字符设备。它管理跨进程引用、事务缓冲区和线程唤醒，无需操作物理芯片。

1. **用户态入口**。进程打开 /dev/binder 等设备节点，通过文件描述符发起请求。
2. **内核职责**。驱动根据发送方的引用表定位接收方，校验和转换跨进程对象，向接收窗口写入数据。
3. **隔离边界**。客户端无需知道服务对象的真实地址，服务逻辑仍在服务进程的用户态线程执行。



**Q4: [learning] 为什么 Binder 驱动属于字符设备驱动？**

字符设备描述的是驱动接入 Linux 文件操作的方式，不要求驱动一定用 read 和 write 传输连续字节流。

1. **设备注册**。Binder 可通过杂项字符设备或 binderfs 提供设备节点。它没有磁盘扇区寻址等块设备语义。
2. **文件操作**。打开节点后，虚拟文件系统经文件操作表分派请求。Binder 用 ioctl 传递命令，用 mmap 建立接收窗口。

依据：drivers/android/binder.c 的 binder_fops、binder_init。



**Q5: [learning] Binder 是驱动就一定要加载 .ko 模块吗？**

不一定。驱动描述功能，可加载内核模块（Loadable Kernel Module，LKM）描述代码的交付和加载方式。

1. **内建**。Binder 可直接链接进内核，在启动时通过 device_initcall 执行 binder_init，这种设备没有单独的 Binder 模块要加载。
2. **可加载模块**。若某驱动被构建为 .ko，则由内核加载模块并解析所依赖的符号，再执行模块初始化。
3. **核实**。模块列表中没有 Binder 不能证明驱动缺失，应检查实际内核配置和 Binder 设备节点。



**Q6: [learning] Binder 内核驱动初始化全链路详解？**

Binder 驱动初始化负责注册设备入口、准备内存回收与调试设施，让用户态进程能够打开 Binder 设备并进行通信。以下以本地 AAOS 13 的 Linux 5.15 内核实现为例。

```text
内建驱动启动 → device_initcall → binder_init
                               ├→ 注册内存回收器、初始化日志和 debugfs
                               └→ 注册 Binder 设备入口
                                  ├→ 传统路径：misc_register
                                  └→ binderfs：注册文件系统 → 挂载后创建设备

进程接入 → open → binder_open → 创建 binder_proc
         → mmap → binder_mmap → 建立接收缓冲区映射
         → ioctl → binder_ioctl → 配置或收发事务
```

1. **启动入口**：驱动内建时，内核通过 device_initcall 执行 binder_init。它注册 Binder 缓冲区的内存回收器，初始化事务日志和 debugfs 调试节点。
2. **传统设备**：未启用 binderfs 时，驱动按配置的设备名调用 init_binder_device。每个设备建立独立的 binder_context，再通过 misc_register 注册杂项字符设备和 binder_fops。
3. **binderfs 设备**：启用 binderfs 时，init_binderfs 注册文件系统并分配字符设备号。挂载时创建 binder-control 和配置中的默认设备，之后也可通过 binder-control 按需创建设备。
4. **打开设备**：客户端或服务端打开 Binder 设备时，VFS 将操作交给 binder_fops 的 binder_open。驱动为这次打开创建 binder_proc，关联设备所属的 Binder 域。
5. **准备通信**：进程通过 mmap 建立事务接收缓冲区映射，再通过 ioctl 配置或收发事务。ServiceManager 另行注册为域的管理者，服务注册和查询才有入口。

设备名和挂载位置取决于内核配置与系统启动配置。驱动注册完成时，用户态进程尚需完成 open 和 mmap 才能使用对应的通信资源。

依据：Linux 5.15 drivers/android/binder.c 的 binder_init、init_binder_device、binder_open、binder_mmap，以及 binderfs.c 的 init_binderfs、binderfs_fill_super。

**Q7: [done] ProcessState 是什么？**

ProcessState 是 libbinder 在用户态维护的进程级 Binder 状态对象，为进程连接 Binder 驱动、管理代理和线程池提供入口。Android 13 中，它由 ProcessState::self 等入口按需创建并在进程内复用。

ProcessState 可以直接理解成当前进程在用户态管理 Binder 的总入口对象。它做的第一件事，就是替当前进程打开 Binder 驱动，拿到后续 ioctl()、mmap()、close() 都要使用的那个 fd。

1. **连接驱动**：初始化时打开 Binder 设备，保存文件描述符，并通过 ioctl 检查协议版本和配置驱动。
2. **映射接收区**：通过 mmap 建立 Binder 事务接收缓冲区的用户态映射。
3. **管理代理**：按 handle 查找或创建 BpBinder，让进程引用远端 Binder 对象。
4. **管理线程池**：提供启动和配置 Binder 线程池的入口，服务端线程通过它参与处理事务。

```text
用户态 ProcessState → open 设备 → 内核 binder_open → 创建 binder_proc
                   → mmap → 建立事务接收区映射
```

ProcessState 保存用户态的进程级状态。驱动为这次设备打开创建的 binder_proc 保存内核侧状态，线程级事务收发由 IPCThreadState 处理。

依据：Android 13 frameworks/native/libs/binder/ProcessState.cpp、IPCThreadState.cpp，Linux drivers/android/binder.c 的 binder_open。

**Q8: [learning] Binder 中用户态的系统调用与内核驱动函数如何对应？**

用户态对 /dev/binder 的每个系统调用，经 VFS 按 binder_fops 函数指针表落到驱动的一个固定函数上。这张表就是 Binder 的“内核接口清单”。

| 用户态调用 | 驱动函数 | 职责 | 源码行 |
| --- | --- | --- | --- |
| open("/dev/binder") | binder_open | 创建进程上下文 binder_proc，挂到 filp->private_data | binder.c:5558 |
| mmap(fd, …) | binder_mmap | 校验权限、建立接收区与 binder_alloc 分配器 | :5527 |
| ioctl(fd, cmd, arg) | binder_ioctl | 协议握手、线程配置、收发事务 | :5263 |
| poll / epoll | binder_poll | 报告是否有待处理事务 | :4961 |
| close / 进程退出 | binder_flush → binder_release | 唤醒阻塞线程、释放 binder_proc 资源 | :5669 / binder_release |

1. **ioctl 是主入口**：初始化与通信都走 ioctl，命令在 drivers/android 的 uapi 头里定义——BINDER_WRITE_READ（收发事务）、BINDER_SET_MAX_THREADS、BINDER_SET_CONTEXT_MGR、BINDER_VERSION。
2. **驱动不是独立进程**：ServiceManager 调用 ioctl 时是它自己的线程陷入内核执行 binder_ioctl，返回后继续——不存在“ServiceManager 与驱动进程间通信”。

依据：common/drivers/android/binder.c:4961、5263、5527、5558、5669、6446-6455。common/include/uapi/linux/android/binder.h:287-296。



**Q9: [learning] BINDER_WRITE_READ 为什么同时提供读写缓冲区？**

一次 ioctl 可以提交命令并读取驱动返回的工作，减少用户态和内核态切换。一次调用不保证收到所提交事务的最终回复。

1. **写侧**。write_buffer 指向命令和参数流，例如 BC_TRANSACTION 或 BC_REPLY。write_size 指明待提交字节数，write_consumed 记录实际消费量。
2. **读侧**。read_buffer 接收 BR_TRANSACTION、BR_REPLY 等命令及参数。read_size 是容量，read_consumed 表示实际返回量。业务数据还可通过接收映射访问。
3. **等待**。任一侧长度可为零。同步请求可能先收到提交完成通知，随后还需继续读取，甚至先处理嵌套回调。

依据：Android 13 的 frameworks/native/libs/binder/IPCThreadState.cpp 中 talkWithDriver、waitForResponse，驱动 binder_ioctl_write_read。



**Q10: [learning] 为什么常规管道读写通常要复制两次载荷？**

以两个进程分别调用 write 和 read 传递普通字节数组为例，管道缓冲区与两个用户缓冲区分别存放数据。

1. **写入**。内核将发送方用户缓冲区的数据复制到管道缓冲区。
2. **读出**。内核再把管道中的数据复制到接收方用户缓冲区。
3. **范围**。这是普通读写的载荷路径。共享映射、特殊零拷贝接口和 Binder 接收映射不能直接套用该结论。



**Q11: [learning] Binder 驱动怎样用接收映射实现一次拷贝？**

普通内核 Binder 事务的数据由驱动从发送进程的用户地址写入接收进程映射的页面。接收方通过该映射读取数据，省掉内核缓冲区到接收方用户缓冲区的第二次复制。

以 Android Common Kernel 的 android14-6.1 分支为例：

1. **建立接收窗口：**进程打开 Binder 设备后调用 mmap。驱动为该进程建立 Binder 接收虚拟地址区，底层页面在分配事务缓冲区时按需安装。建立映射本身不预填整个窗口的物理页。
2. **从目标窗口分配：**binder_transaction 通过 binder_alloc_new_buf 在目标进程的 binder_alloc 中选取一段空闲地址。A 调 B 的请求占用 B 的窗口，B 回复 A 时反向分配。
3. **写入并交接：**驱动通过 binder_alloc_copy_user_to_buffer 把发送方用户地址上的数据分段写入目标缓冲区，并分别处理对象偏移、Binder 引用和文件描述符。接收线程得到 BR_TRANSACTION 时，数据指针指向本进程映射中的地址。
4. **适用范围：**“一次”描述普通载荷的复制路径。编组、反编组、对象转换以及事务描述符交接仍有开销，驱动也可能多次调用分段复制函数。目标窗口无法分配时，本次事务失败。

依据：Android Common Kernel android14-6.1，drivers/android/binder.c 的 binder_mmap、binder_transaction、binder_thread_read，以及 binder_alloc.c 的缓冲区分配与复制实现。



**Q12: [learning] 一笔事务的 Binder buffer 如何分配与归还？**

Binder 事务缓冲区从接收方的映射窗口中分配，由接收方通过 BC_FREE_BUFFER 归还。同步回复不会自动替代请求缓冲区的释放。

1. **计算空间**。驱动将业务数据、对象偏移表和额外缓冲区大小分别对齐后求和。
2. **分配与占用**。A 请求 B 占用 B 的窗口，B 回复 A 占用 A 的窗口。同步和异步事务共用空闲地址空间，异步事务另有预算。
3. **归还**。接收端释放引用驱动缓冲区的 Parcel 后，libbinder 可提交释放命令。oneway 即使发送方已返回，排队中的请求仍会占用接收窗口。

依据：Android Common Kernel android14-6.1 的 binder_alloc.c、binder.c，libbinder 的 IPCThreadState::freeBuffer。



**Q13: [learning] Binder 接收窗口分配失败时，怎样判断是地址区、异步预算还是物理内存问题？**

先区分地址区分配和物理页准备。地址区不足或超出异步预算时返回 ENOSPC，只有已找到所需地址范围后，驱动才会为仍未装入的页面准备物理内存。

1. **地址区不可用：**接收者没有可用映射时，分配无法完成，例如映射已关闭时可返回 ESRCH。设置映射时内核限制单个窗口的大小，libbinder 通常请求更小的映射。
2. **空间或预算用尽：**没有足够的连续空闲块，或者本次 oneway 的大小超过剩余异步预算时返回 ENOSPC。查目标进程的在途事务与异步流量，分辨单笔大事务、并发占用或碎片。
3. **物理页准备失败：**地址范围已经选定，分配页面或安装映射仍可能失败。ENOMEM 等错误应结合内存和映射日志判断。这类失败与地址窗口自身的容量上限分别诊断。

依据：Android Common Kernel android14-6.1，drivers/android/binder_alloc.c 的 binder_alloc_mmap_handler 与 binder_alloc_new_buf。

**Q14: [learning] Binder 用户空间与内核空间的三层通信数据协议是什么？**

以 ioctl 的 BINDER_WRITE_READ 为例，用户态提交命令并读取驱动返回的命令。数据分为收发容器、事务描述和业务载荷三层。

1. **binder_write_read**：ioctl 参数包含读写缓冲区地址、大小和已消费长度。读写任一侧可为空。
2. **命令与事务描述**：命令流包含 BC_TRANSACTION、BC_REPLY 等命令，事务命令携带 binder_transaction_data。它描述目标、code、flags 和数据地址等。
3. **Parcel 载荷**：业务参数或返回值编码在数据缓冲区中。对象偏移表标出 Binder 引用等特殊对象的位置，供驱动转换。

```text
ioctl → binder_write_read → 命令 + binder_transaction_data
                              → 数据缓冲区与对象偏移表
```

驱动向用户态返回 BR_TRANSACTION、BR_REPLY 等命令。事务结构通过地址引用载荷，具体字段见 Binder UAPI。

依据：Linux include/uapi/linux/android/binder.h、AOSP libbinder 的 IPCThreadState。
