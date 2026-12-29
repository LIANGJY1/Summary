# 00 进程为什么需要内核传递数据？

两个进程里的同一个地址可以指向不同的数据。发送方把请求交给内核，接收方从自己的地址空间读取。先分清地址属于谁，再看数据在哪里发生拷贝。

![进程隔离、虚拟地址空间与传统 IPC 两次拷贝原理](images/00-linux-ipc-foundation.png)

## 0.1 从一个不能跨进程使用的指针说起

假设应用把字符串放在地址 `0x1000`，想让系统服务读取它。CPU 访问这个地址时要查当前进程的页表。切换到 `system_server` 后，同一个地址可能指向别的数据，甚至没有映射。

因此，一次跨进程调用要解决两个独立问题。

- **找对象**。客户端如何指明要调用哪个服务？Binder 用当前进程里的句柄标识远端对象。
- **送参数**。服务端如何读到客户端的数据？驱动将内容复制到接收方可以访问的内存页，再把接收方地址交给它。

## 0.2 进程怎样请求内核帮忙？

应用和系统服务通常都在用户态执行。调用普通函数时，CPU 在当前进程内跳转。执行系统调用时，CPU 进入内核，由内核按系统调用号选择处理函数。此时仍然是发起调用的线程在执行，服务端线程要等请求送达后才有机会处理。

以 [ProcessState.cpp](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L452) 为例，三个操作各有一个结果。

| 操作 | 内核做什么 | 后一步怎么用 |
|---|---|---|
| `open` | 打开设备，返回文件描述符 `fd` | 此后用整数找到这次打开的状态 |
| `ioctl` | 按命令读写控制信息 | 先检查协议，运行中再收发事务 |
| `mmap` | 在当前进程建立接收区映射 | 收到请求或回复时读取数据 |

## 0.3 为什么文件接口能操作驱动？

Linux 的虚拟文件系统（VFS）把一次打开表示成 `struct file`。其中 `f_op` 指向操作表，`private_data` 保存驱动自己的状态。普通文件与字符设备可以共用系统调用入口，再分别执行自己的操作。

看 [binder_fops](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L6297)，把操作名对齐即可。

```c
.open           = binder_open,
.mmap           = binder_mmap,
.unlocked_ioctl = binder_ioctl,
.release        = binder_release,
```

Binder 是内核里的软件字符驱动。字符设备描述访问方式，内建或动态加载描述驱动怎样进入内核。具体构建项见 [drivers/android/Makefile](/home/liang/Project/AAOS13_kernel/common/drivers/android/Makefile#L4)。

## 0.4 一次拷贝从哪里省下来？

以先写入内核缓冲、再由对方读出的普通数据传输为参照。

```text
先写再读    发送方 → 内核临时缓冲 → 接收方缓冲
Binder      发送方 → 接收方已映射的物理页 ← 接收方直接读
```

内核用 `copy_from_user` 从用户地址读取数据，用 `copy_to_user` 向用户地址写数据。Binder 在[复制事务内容](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L1210)时选用接收区对应的页作为目的地，省去第二次搬运。通知接收方的命令和地址仍需单独传递。

## 0.5 从 IPC 到 RPC

**IPC 解决进程间传递，RPC 让调用方按方法使用远端能力。** 驱动能把字节送到一个对象，却不知道哪些字节表示方法参数。下一篇看谁约定参数格式、谁选择服务、谁真正执行方法。

---

[系列目录](README.md) · [01-Binder全景架构](01-Binder全景架构.md) →
