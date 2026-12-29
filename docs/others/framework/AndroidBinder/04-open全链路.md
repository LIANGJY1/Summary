# 04 打开 `/dev/binder` 后，`fd` 指向什么？

内核预留 `fd`，驱动创建 `binder_proc` 并把它保存在打开的文件对象中。打开成功后，内核将 `fd` 指向这个文件对象。后续操作通过 `fd` 找回同一份状态。

![open("/dev/binder") 全链路源码剖析：从用户态 EL0 到 binder_open](images/04-open-syscall-chain.png)

## 4.1 先分清三个叫 open 的入口

| 位置 | 谁调用它 | 成功时返回什么 |
|---|---|---|
| 用户态 `open` | `open_driver` | 进程可用的文件描述符 |
| Linux `openat` 系统调用 | Bionic 生成的汇编入口 | 内核安装好的文件描述符 |
| 驱动 `binder_open` | VFS 选中的文件操作 | 状态码 `0` |

沿途一直追两个问题。**谁决定打开哪个驱动？谁分配最终返回的数字？**

## 4.2 从 ProcessState 到 Bionic

[构造函数](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L499) 调用同一文件中的 [open_driver](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L452)。

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

这里 `driver` 为 `"/dev/binder"`，第二个参数把读写访问与执行新程序时自动关闭 fd 两个标志组合起来。已有设备无需创建权限，所以只传两个参数。

在[已核对的 x86_64 构建](学习笔记/02-从open到binder_open.md)中，[FORTIFY 的两参数包装](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L55) 调用 [__open_2](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L70)。它检查标志是否要求第三个参数，再执行下面的调用。普通可变参数 `open` 在本例也会传入相同的四个值。

```cpp
__openat(AT_FDCWD, pathname, force_O_LARGEFILE(flags), 0)
```

`AT_FDCWD` 表示相对路径从当前工作目录解析，本例用绝对路径，内核会忽略它。64 位构建保留原标志，末尾的 `0` 占据创建权限参数的位置。

## 4.3 为什么搜不到 __openat 的 C++ 函数体？

**构建时生成实现。** [SYSCALLS.TXT](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L147) 将用户态函数名和 Linux 系统调用名配成一对。

```text
int __openat:openat(int, const char*, int, mode_t) all
```

[Android.bp](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1314) 把这张表交给生成器。[ARM64 模板](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L69) 生成名为 `__openat` 的汇编函数，编译链接进 libc。`open.cpp` 中的 `extern "C"` 让调用方按这个名字找实现。

**运行时直接执行生成的指令。** 以下沿 ARM64 说明，运行时不再读取描述表。

```text
x0～x3  已经放好目录、路径、标志、权限
x8      放入 __NR_openat，即 56
svc #0  触发同步异常，CPU 转入内核
```

这里的 [56](/home/liang/Project/AAOS13/bionic/libc/kernel/uapi/asm-generic/unistd.h#L95) 选择 `openat`。设备类型由之后的路径解析决定。x86_64 使用 `syscall` 指令和调用号 `257`，进入通用文件打开流程后即可对照阅读。

## 4.4 系统调用如何找到 binder_open？

1. **选择系统调用**。[ARM64 异常入口](/home/liang/Project/AAOS13_kernel/common/arch/arm64/kernel/entry-common.c#L610) 识别 SVC，经 `el0_svc` 进入 [do_el0_svc](/home/liang/Project/AAOS13_kernel/common/arch/arm64/kernel/syscall.c#L178)，按调用号查表，执行 [openat](/home/liang/Project/AAOS13_kernel/common/fs/open.c#L1262)。
2. **预留编号**。`do_sys_open` 整理参数后进入 [do_sys_openat2](/home/liang/Project/AAOS13_kernel/common/fs/open.c#L1219)。`getname` 取出路径，`get_unused_fd_flags` 在当前文件描述符表中预留一个空位，假设为 `7`。
3. **选择文件操作**。`do_filp_open → path_openat → do_open → vfs_open → do_dentry_open`。路径解析找到 inode，[do_dentry_open](/home/liang/Project/AAOS13_kernel/common/fs/open.c#L769) 取出文件操作表并调用 `.open`。上篇的 binderfs 节点已经绑定了 `binder_fops`，传统设备则多经过 `misc_open`。

## 4.5 binder_open 保存了什么？

[binder_open](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5426) 创建 `binder_proc`，记录当前线程组和凭据，初始化待办队列及分配器，再从设备取得对应的 Binder 上下文。决定后续操作如何找到它的是这一句。

```c
filp->private_data = proc;
```

`filp` 是本次打开的文件对象。同一个设备可被多个进程打开，各自的文件对象保存各自的状态。此时还没有建立接收区映射。

## 4.6 为什么驱动返回 0，应用却拿到 7？

驱动返回 `0` 表示初始化成功。VFS 收到成功结果后执行 `fd_install(fd, f)`，把文件对象放进之前预留的槽位，最终返回 `7`。若打开失败，`put_unused_fd` 释放预留位置，Bionic 向调用方返回 `-1` 并设置 `errno`。

```text
进程的 fd 表[7] → struct file → private_data → binder_proc
```

按[实际执行顺序](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L452)，`open_driver` 先用该 fd 完成[三次 ioctl](06-ioctl全链路.md)，返回后构造函数才调用 [mmap](05-mmap与一次拷贝.md)。下面两篇可按这个顺序阅读。

---

← [03-驱动初始化](03-驱动初始化.md) · [系列目录](README.md) · [05-mmap与一次拷贝](05-mmap与一次拷贝.md) →
