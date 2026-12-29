# 05 接收方如何读到一次拷贝的数据？

`mmap` 先为接收方保留一段虚拟地址。事务到来时，驱动按需分配物理页，把发送方的数据复制到这些页。接收方通过映射直接读取。

![Binder 接收区映射与一次拷贝](images/05-mmap-one-copy.png)

## 5.1 先判断映射属于谁

假设应用 A 同步调用服务 B。请求写入 **B 的接收区**，回复写入 **A 的接收区**。两个进程各自建立映射，发送方没有获得对方接收区的写权限。

[ProcessState 构造函数](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L503) 在 `open_driver` 返回后执行以下操作。

```cpp
mVMStart = mmap(nullptr, BINDER_VM_SIZE, PROT_READ,
                MAP_PRIVATE | MAP_NORESERVE, opened.value(), 0);
```

- `nullptr` 让内核选择地址。[BINDER_VM_SIZE](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L47) 为 1 MiB 减两页，4 KiB 页下是 1016 KiB。这是接收区总长度，多笔未释放事务共同使用。
- `PROT_READ` 允许用户态读取。`MAP_PRIVATE` 指定私有映射，`MAP_NORESERVE` 请求不预留交换空间。Binder 何时分配数据页由驱动决定。
- fd 选中上篇创建的文件对象，偏移量为 `0`。

## 5.2 mmap 返回时，哪些东西已经存在？

在 64 位构建中，[系统调用描述表](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L180) 直接为 `mmap` 生成汇编入口。ARM64 用调用号 `222` 进入 [sys_mmap](/home/liang/Project/AAOS13_kernel/common/arch/arm64/kernel/sys.c#L21)，再由 [ksys_mmap_pgoff](/home/liang/Project/AAOS13_kernel/common/mm/mmap.c#L1592) 根据 fd 找到文件，交给通用内存管理代码。32 位源码中出现的 `__mmap2` 属于另一条路径。

内核为该范围创建虚拟内存区域（VMA）。[mmap_region](/home/liang/Project/AAOS13_kernel/common/mm/mmap.c#L1796) 通过 `call_mmap` 调用文件操作表中的 [binder_mmap](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5399)。

1. 驱动从 `filp->private_data` 找到 `proc`，核对调用者所属线程组，拒绝可写映射。清除 `VM_MAYWRITE` 后，接收方也不能用 `mprotect` 再把它改成可写。
2. [binder_alloc_mmap_handler](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L752) 保存起始地址和长度，分配用于记录物理页的数组，把整个地址范围登记成一块空闲区。此时数组已有位置，事务数据页尚未全部分配。
3. `free_async_space` 初始等于总长度的一半。它限制异步事务占用，所有事务仍从同一片空闲区分配。

这解释了为什么映射成功后不能随意读遍整段地址。访问尚未映射的页会进入 [binder_vm_fault](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5388)，返回 `VM_FAULT_SIGBUS`。

## 5.3 事务到来时，数据怎样落到接收区？

沿 [binder_transaction](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L3091) 看第一个参数。

```c
t->buffer = binder_alloc_new_buf(&target_proc->alloc, ...);
```

`target_proc` 指向接收方。后面的三步都围绕它的分配器展开。

| 步骤 | 源码动作 | 结果 |
|---|---|---|
| 选地址 | [分配缓冲区](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L578)计算对齐后的数据、偏移表等所需空间，查找足够且尽量小的空闲块 | 得到接收方地址范围 |
| 配物理页 | 为缺少的页分配内存，用 [vm_insert_page](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L261) 建立接收方地址映射 | 接收方能读取这些页 |
| 写入内容 | [复制函数](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L1210) 通过 `kmap` 取得同一页的内核地址，执行 `copy_from_user` | 发送方数据进入接收方可见的页 |

## 5.4 一次拷贝到底数什么？

```text
A 的 Parcel ──复制──→ 物理页 P
                         ↑          ↑
                    内核写入地址   B 的只读地址
```

驱动把接收方地址放入 `BR_TRANSACTION` 携带的事务描述，B 直接读这段数据。跨页时可能调用多次复制函数，Binder 对象也需要翻译。**一次指有效载荷从发送方到接收页只搬运一遍**。序列化、命令传递和反向回复另算。

## 5.5 空间什么时候能复用？

接收方不再使用这段 Parcel 时，[freeBuffer](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L1446) 将 `BC_FREE_BUFFER` 写入待发命令。驱动[处理释放](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L3572)后，地址块可以复用，完全空闲的页可以进入回收流程。

所以分析空间不足时，要同时看单笔大小、并发笔数和持有时间。大块图像可通过文件描述符共享，Binder 只传描述信息。下一篇看这些控制命令如何穿过同一个 fd。

---

← [04-open全链路](04-open全链路.md) · [系列目录](README.md) · [06-ioctl全链路](06-ioctl全链路.md) →
