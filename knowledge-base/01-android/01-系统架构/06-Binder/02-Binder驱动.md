# Binder 驱动与一次拷贝

**Q1: [learning] Binder 驱动是什么？它驱动的是什么硬件？**

Binder 驱动是 Linux 内核里一段为 Android 跨进程通信服务的代码，不驱动任何物理硬件——它是一个“虚拟设备驱动”，职责是维护进程、服务实体、引用关系，调度线程并把数据从发送进程搬到接收进程。

1. **入口形态**：在文件系统里表现为设备节点 /dev/binder（另有 /dev/vndbinder、/dev/hwbinder 两个通信域），用户态通过 open、mmap、ioctl 操作它。
2. **为什么必须在内核**：进程隔离使两个进程的用户空间互不可见，只有内核能同时访问双方；Binder 把“跨进程搬运＋寻址”放进内核，用户态库（libbinder）只负责打包与协议。
3. **注册方式**：它是杂项字符设备（主设备号 10，miscdevice），binder_init 里用 MISC_DYNAMIC_MINOR 动态分配次设备号；启用 CONFIG_ANDROID_BINDERFS 时三设备改由 binderfs 挂载时创建。
4. **初始化时机**：Android 上静态编译进内核，由 device_initcall(binder_init) 在开机后期初始化，不依赖运行时加载模块。

依据：common/drivers/android/binder.c:6446-6455（binder_fops）、:6512（MISC_DYNAMIC_MINOR）、:6564（binderfs 分支）、:6605（device_initcall）。

**Q2: [learning] 字符驱动是什么？Binder 驱动为什么是字符驱动？**

字符驱动是 Linux 三类设备驱动之一：对应的设备按字节流顺序访问、不经过块层的缓存与调度，用户态通过 /dev 下的字符设备节点用 open/read/write/ioctl 与之交互；Binder 驱动借用了这套访问模型。

1. **三类设备**：字符设备（终端、串口、Binder）、块设备（磁盘、eMMC/UFS，按块随机寻址）、网络设备（走协议栈，不用设备节点）。
2. **Binder 的特殊之处**：它不用 read/write 传字节流，而是 ioctl(fd, BINDER_WRITE_READ, &bwr) 配合 mmap 接收区收发带协议头的结构化事务——“字符驱动”只是它的访问接口形态，不是数据语义。
3. **VFS 分发**：用户态的系统调用先到 VFS，VFS 通过 struct file 的 f_op 函数指针表分发给驱动的具体函数。

依据：common/drivers/android/binder.c:6446-6455；Linux 字符设备模型。

**Q3: [learning] 动态内核可加载模块（LKM）是什么？它与 Binder 驱动是什么关系？**

LKM 是 Linux 提供的一种机制：把独立编译的内核代码在运行时装入内核执行，不必重编译或重启整个内核；它描述的是“代码怎么进入内核”，Binder 驱动描述的是“进入内核后承担什么职责”，两者不是同一维度的概念。

1. **LKM 的用途**：驱动、文件系统等可选功能按需加载，节省内核体积；用户态用 insmod/modprobe 装载，内核校验模块格式、依赖符号与许可后执行其初始化函数。
2. **Binder 的两种进入方式**：早期作为 LKM 运行时加载；后来合入 Linux 主线（drivers/android），Android 上通常静态编译进内核、开机初始化。
3. **辨析**：说“Binder 是一个驱动”回答的是职责（跨进程通信的中转），说“Binder 是一个模块”回答的是交付方式（内核模块），当前设备上它多半不是可卸载的 LKM。

依据：common/drivers/android/binder.c:6605（device_initcall，非 module_init）。

**Q4: [learning] Binder 中用户态的系统调用与内核驱动函数如何对应？**

用户态对 /dev/binder 的每个系统调用，经 VFS 按 binder_fops 函数指针表落到驱动的一个固定函数上；这张表就是 Binder 的“内核接口清单”。

| 用户态调用 | 驱动函数 | 职责 | 源码行 |
| --- | --- | --- | --- |
| open("/dev/binder") | binder_open | 创建进程上下文 binder_proc，挂到 filp->private_data | binder.c:5558 |
| mmap(fd, …) | binder_mmap | 校验权限、建立接收区与 binder_alloc 分配器 | :5527 |
| ioctl(fd, cmd, arg) | binder_ioctl | 协议握手、线程配置、收发事务 | :5263 |
| poll / epoll | binder_poll | 报告是否有待处理事务 | :4961 |
| close / 进程退出 | binder_flush → binder_release | 唤醒阻塞线程、释放 binder_proc 资源 | :5669 / binder_release |

1. **ioctl 是主入口**：初始化与通信都走 ioctl，命令在 drivers/android 的 uapi 头里定义——BINDER_WRITE_READ（收发事务）、BINDER_SET_MAX_THREADS、BINDER_SET_CONTEXT_MGR、BINDER_VERSION。
2. **驱动不是独立进程**：ServiceManager 调用 ioctl 时是它自己的线程陷入内核执行 binder_ioctl，返回后继续——不存在“ServiceManager 与驱动进程间通信”。

依据：common/drivers/android/binder.c:4961、5263、5527、5558、5669、6446-6455；common/include/uapi/linux/android/binder.h:287-296。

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

**Q6: [learning] copy_from_user 与 copy_to_user 是什么？传统 IPC 为什么因此要两次拷贝？**

两者是内核提供的跨空间拷贝函数：copy_from_user 把数据从用户空间拷到内核空间，copy_to_user 反向；内核代码不能直接解引用用户态指针，必须经它们搬运——所以传统 IPC 要“先进内核、再出内核”拷两次。

1. **为什么不能直接访问**：用户空间指针属于特定进程的地址空间，内核态直接解引用既不安全（地址可能无效）也不正确（映射随进程切换）；这两个函数内部处理缺页与访问校验。
2. **传统 IPC 的两次拷贝**（以进程 B 经管道发数据给进程 A 为例）：B 调 write 陷入内核，内核 copy_from_user 把数据拷进内核缓冲区（第 1 次）；A 调 read，内核 copy_to_user 把数据拷到 A 的用户缓冲区（第 2 次）。
3. **Binder 省掉第二次**：接收进程事先 mmap，把一段用户虚拟地址映射到内核接收缓冲区的同一批物理页；发送方数据 copy_from_user 进内核后，接收方在自己用户空间直接可见，不再需要 copy_to_user。

```text
传统 IPC：B 用户缓冲 ─copy_from_user→ 内核缓冲 ─copy_to_user→ A 用户缓冲   拷 2 次
Binder  ：B 用户缓冲 ─copy_from_user→ 内核缓冲 ══ 同一物理页 ══ A 用户映射   拷 1 次
```

依据：本册 Q1（接收映射实现一次拷贝）；Linux 内核 uaccess 接口。

**Q7: [learning] Binder 驱动怎样用接收映射实现一次拷贝？**

普通内核 Binder 事务的数据由驱动从发送进程的用户地址写入接收进程映射的页面。接收方通过该映射读取数据，省掉内核缓冲区到接收方用户缓冲区的第二次复制。

以 Android Common Kernel 的 android14-6.1 分支为例：

1. **建立接收窗口：**进程打开 Binder 设备后调用 mmap。驱动为该进程建立 Binder 接收虚拟地址区，底层页面在分配事务缓冲区时按需安装。建立映射本身不预填整个窗口的物理页。
2. **从目标窗口分配：**binder_transaction 通过 binder_alloc_new_buf 在目标进程的 binder_alloc 中选取一段空闲地址。A 调 B 的请求占用 B 的窗口，B 回复 A 时反向分配。
3. **写入并交接：**驱动通过 binder_alloc_copy_user_to_buffer 把发送方用户地址上的数据分段写入目标缓冲区，并分别处理对象偏移、Binder 引用和文件描述符。接收线程得到 BR_TRANSACTION 时，数据指针指向本进程映射中的地址。
4. **适用范围：**“一次”描述普通载荷的复制路径。编组、反编组、对象转换以及事务描述符交接仍有开销，驱动也可能多次调用分段复制函数。目标窗口无法分配时，本次事务失败，分配与失败条件见 Q2 和 Q3。

依据：Android Common Kernel android14-6.1，drivers/android/binder.c 的 binder_mmap、binder_transaction、binder_thread_read，以及 binder_alloc.c 的缓冲区分配与复制实现。

**Q8: [learning] 一笔事务的 Binder buffer 如何分配与归还？空间不足时的行为是什么？**

驱动将 `data_size`、`offsets_size` 和 `extra_buffers_size` 分别按指针大小对齐后求和，再从目标进程的空闲 buffer 中分配。找不到足够空间或异步预算不足时，Android 17 AOSP 实现返回 `-ENOSPC`；这不是等待 buffer 释放的阻塞分配。接收方处理完事务后通过 `BC_FREE_BUFFER` 归还 buffer，同步回复本身不会替代这一步。

- 映射属于接收方：A 调用 B，请求占 B 的 `binder_alloc`，B 的回复占 A 的。同步与异步共用映射地址池；AOSP 实现会为异步事务单独记账，具体预算以目标内核为准。
- oneway 的 buffer 要等服务端处理完才归还，高频 oneway 会拉长占用时间。
- 发送方 Parcel 的内存与接收方 Binder 空间是两个指标。`TransactionTooLargeException` 是 Java 层按失败上下文推测的异常，不是驱动返回的精确字节上限。
- 排查 `-ENOSPC`/`ENOSPC` 扩展错误时，先看接收进程的并发事务、大事务与异步占用，而不是假设“这一笔超过了 1MiB”。

**Q9: [learning] Binder 接收窗口分配失败时，怎样判断是地址区、异步预算还是物理内存问题？**

先区分地址区分配和物理页准备。地址区不足或超出异步预算时返回 ENOSPC，只有已找到所需地址范围后，驱动才会为仍未装入的页面准备物理内存。

1. **地址区不可用：**接收者没有可用映射时，分配无法完成，例如映射已关闭时可返回 ESRCH。设置映射时内核限制单个窗口的大小，libbinder 通常请求更小的映射，见 [Binder 架构](01-Binder与IPC.md) Q2。
2. **空间或预算用尽：**没有足够的连续空闲块，或者本次 oneway 的大小超过剩余异步预算时返回 ENOSPC。查目标进程的在途事务与异步流量，分辨单笔大事务、并发占用或碎片。
3. **物理页准备失败：**地址范围已经选定，分配页面或安装映射仍可能失败。ENOMEM 等错误应结合内存和映射日志判断。这类失败与地址窗口自身的容量上限分别诊断。

依据：Android Common Kernel android14-6.1，drivers/android/binder_alloc.c 的 binder_alloc_mmap_handler 与 binder_alloc_new_buf。
