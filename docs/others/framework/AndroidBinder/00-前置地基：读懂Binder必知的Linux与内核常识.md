# 00. 前置地基：读懂 Binder 必知的 Linux 与内核常识

> **开篇定位**：Android Binder 不是凭空诞生的黑魔法，它的全部架构决策——为什么需要驱动、为什么借 `mmap` 做到一次拷贝、为什么 `open`/`ioctl` 能驱动跨进程调用——都深深扎根于 Linux 操作系统的进程隔离、虚拟内存、特权级切换与 VFS 字符设备模型。本篇把读懂 Binder 必须打通的 8 个前置地基一次讲透。

![进程隔离、虚拟地址空间与传统 IPC 两次拷贝原理](images/00-linux-ipc-foundation.png)

---

## 0.1 进程隔离（Process Isolation）

在操作系统中，每个应用程序运行起来后都会成为一个或多个进程。为了保证系统的稳定性与安全性，**进程与进程之间的内存与数据默认完全不共享**——一个进程崩溃或越界写内存，不能波及另一个进程，这种机制称为**进程隔离**。

如果进程 A 需要访问进程 B 中的数据或调用其能力，不能直接解引用对方内存指针，而必须借助操作系统提供的特殊通道——**进程间通信（IPC，Inter-Process Communication）**。

Linux 原生提供了多种 IPC 机制：管道（Pipe）、消息队列（Message Queue）、共享内存（Shared Memory）、信号量（Semaphore）、套接字（Socket）等；而在 Android 系统中，承担系统服务与四大组件跨进程通信的主力机制就是 **Binder**。

---

## 0.2 操作系统内核、虚拟地址空间、用户空间与内核空间

操作系统的核心是**内核（Kernel）**，它独立于普通应用程序运行，拥有最高特权，可以访问受保护的内存空间以及底层硬件设备。

进程隔离的底层实现依赖**虚拟地址空间（Virtual Address Space）**：

| 概念 | 本质含义 | 进程视角 |
| --- | --- | --- |
| **物理内存（RAM）** | 真实的内存条，CPU 最终寻址的硬件存储 | 被操作系统屏蔽，普通进程无法直接看到 |
| **虚拟内存** | 操作系统为每个进程抽象出的独立逻辑地址空间 | 进程在用户态与内核态看到的地址引用都是虚拟地址 |
| **用户空间（User Space）** | 普通应用程序运行的地址区域，权限受限 | 各进程独立，映射到互不重叠的物理页（共享库/显式共享除外） |
| **内核空间（Kernel Space）** | 操作系统内核代码与数据结构运行的区域，权限最高 | 所有进程的高地址内核空间共享同一份内核物理映射 |

以经典的 32 位 Linux 系统为例，总计 4 GB 虚拟地址空间通常划分为两段：
- **较低的 3 GB（`0x00000000` ~ `0xBFFFFFFF`）**：用户空间，各进程私有、彼此隔离。
- **最高的 1 GB（`0xC0000000` ~ `0xFFFFFFFF`）**：内核空间，由内核统一管理并对所有进程共享同一套内核代码与内核数据结构。（在 64 位 ARM64 系统中，用户空间与内核空间同样通过独立页表基址寄存器 `TTBR0_EL1` / `TTBR1_EL1` 严格分离。）

当程序运行起来变成进程后，代码里的对象指针全是**虚拟内存地址**。每次读写内存时，CPU 的 **MMU（内存管理单元）** 都会通过页表把虚拟地址翻译为真实物理地址。

> **关键推论**：不同进程的**用户空间**映射到不同物理页，无法互访；但不同进程的**内核空间**映射到相同的内核物理地址，是共享的。因此，**借助内核空间作为中转站**，就是 Linux 跨进程传输数据的根本前提。

---

## 0.3 CPU 特权级与系统调用：用户空间进入内核的唯一合法入口

CPU 指令分为**特权指令**（如修改页表、关中断、操作硬件端口，误用会导致系统崩溃）与**非特权指令**。为了防止普通应用越权破坏系统，处理器硬件划分了严格的特权级：

- **x86 架构**：定义 Ring0 ~ Ring3 四个保护级，Linux 仅使用 **Ring0（内核态）** 与 **Ring3（用户态）**。
- **ARM64 架构**（Android 手机与车机主流）：定义异常级别 EL0 ~ EL3，应用程序运行在 **EL0（用户态）**，Linux 内核运行在 **EL1（内核态）**。

当进程执行自身业务代码时处于**用户运行态（用户态）**；当它需要内核提供服务（打开文件、分配内存、跨进程发消息）时，**系统调用（System Call）是用户空间访问内核空间的唯一合法入口**。

在 ARM64 平台上，用户态通过执行 `svc #0` 汇编指令触发同步异常，硬件自动将特权级从 EL0 提升至 EL1，陷入内核执行内核代码，完成后再通过 `eret` 降级返回用户态。

> **常见疑问提前答疑**：内核不是一个独立“进程”，也不是普通的 `.so` 库，而是 CPU 陷入内核态后执行的一套操作系统代码。因此，“ServiceManager 与 Binder 驱动交互”不是两个进程间通信，而是 ServiceManager 进程通过系统调用陷入内核态执行 Binder 驱动代码，再返回用户态。

---

## 0.4 `copy_from_user` 与 `copy_to_user`：传统 IPC 为什么需要两次拷贝？

在内核代码中，用户空间指针（标记为 `__user`）不能直接解引用，跨空间搬运数据必须调用两个核心辅助函数：

```c
unsigned long copy_from_user(void *to, const void __user *from, unsigned long n); // 用户空间 → 内核空间
unsigned long copy_to_user(void __user *to, const void *from, unsigned long n);   // 内核空间 → 用户空间
```

假设进程 B 用户态有一个变量 `int a` 要传给进程 A，传统 IPC（如管道、消息队列、Socket）的标准路径如下：

1. **发送方陷入内核**：进程 B 把数据放入用户空间缓冲区，发起系统调用（如 `write`/`send`）陷入内核。
2. **第 1 次数据拷贝（用户态 → 内核态）**：内核开辟内核中转缓冲区，调用 `copy_from_user()` 把进程 B 用户空间的数据拷贝进内核缓冲区。
3. **第 2 次数据拷贝（内核态 → 用户态）**：进程 A 发起系统调用（如 `read`/`recv`），内核调用 `copy_to_user()` 把内核缓冲区的数据拷贝到进程 A 用户空间。

这就是传统 IPC **“两次数据拷贝”**的开销来源。

**能否优化成一次拷贝？**
可以——如果接收进程 A 事先通过 **`mmap()`** 系统调用，把自己用户空间的一段虚拟地址与内核中的接收缓冲区映射到**同一块物理页**上，那么发送进程 B 只需通过 `copy_from_user()` 把数据拷贝进内核分配的这块物理页，进程 A 用户态无需再执行 `copy_to_user()` 就能直接读到数据。这正是 Binder “一次拷贝”的思想原点（完整双重映射源码将在 [05 篇](05-mmap与一次拷贝全链路：从VMA建档到双重映射真相.md) 彻底拆解）。

---

## 0.5 VFS 与 Linux 文件操作接口

Linux 遵循 **“一切皆文件”** 的设计哲学——无论是磁盘普通文件、管道、Socket，还是设备节点（如 `/dev/binder`），都通过同一套文件描述符（`fd`）和系统调用接口访问：

```c
int open(const char *pathname, int flags, mode_t mode); // 打开文件或设备，返回 fd
ssize_t read(int fd, void *buf, size_t count);          // 从文件读取数据
ssize_t write(int fd, const void *buf, size_t count);   // 向文件写入数据
int ioctl(int fd, unsigned long request, ...);          // 专用于设备控制与输入/输出命令
void *mmap(void *addr, size_t length, int prot, int flags, int fd, off_t offset); // 内存映射
int close(int fd);                                      // 关闭 fd，回收内核资源
```

这套统一接口由内核中的 **VFS（Virtual File System，虚拟文件系统）** 承接：
- **对上（应用层）**：提供统一、稳定的 POSIX 系统调用接口，屏蔽底层差异。
- **对下（具体文件系统与设备驱动）**：通过每个 `struct file` 绑定的 `struct file_operations` 函数指针表（`f_op`），把 `open`、`ioctl`、`mmap`、`release` 等调用多态分发给真正的实现者。

对于 Binder，用户态调用与内核驱动函数的对应关系非常干净：

| 用户态系统调用 | 内核 `binder_fops` 入口 | 核心职责 |
| --- | --- | --- |
| `open("/dev/binder", ...)` | `binder_open()`（经 `misc_open` 转发） | 创建进程上下文 `binder_proc` 并挂入 `filp->private_data` |
| `mmap(...)` | `binder_mmap()` | 校验只读权限、建立接收 VMA 与 `binder_alloc` 分配器 |
| `ioctl(fd, cmd, arg)` | `binder_ioctl()` | 协议握手、线程配置、收发事务（`BINDER_WRITE_READ`） |
| `poll` / `epoll` | `binder_poll()` | 监听待处理事务（供 ServiceManager `Looper` 事件循环使用） |
| `close(fd)` / 进程退出 | `binder_flush()` + `binder_release()` | 唤醒阻塞线程并延迟释放 `binder_proc` 全部资源 |

---

## 0.6 字符驱动（Character Driver）

Linux 设备驱动模型历史上主要分为**字符设备**与**块设备**两大类：

- **块设备（Block Device）**：如磁盘、eMMC/UFS，以固定大小的块为单位传输数据，支持随机寻址与页缓存。
- **字符设备（Character Device）**：名称源自 `character`（按字节/字符流顺序访问），以设备文件形式出现在 `/dev/` 目录下，用户程序通过 `open`、`read`、`write`、`ioctl`、`mmap` 交互。

Binder 驱动就是一个标准的 Linux **字符驱动**（具体通过杂项字符设备 `miscdevice` 主设备号 10 或 `binderfs` 暴露）：
- 它在文件系统中表现为 `/dev/binder`（以及 `/dev/vndbinder`、`/dev/hwbinder`）。
- 应用程序不是靠 `read`/`write` 传裸字节流，而是通过 `ioctl(fd, BINDER_WRITE_READ, &bwr)` 结合 `mmap` 接收区完成带协议头的结构化事务通信。

---

## 0.7 动态内核可加载模块（LKM）vs Binder 驱动（Binder Driver）

这是一个极容易被混为一谈的概念，必须从**身份**与**加载方式**两个维度清晰拆开：

1. **什么是驱动（Driver）？**
   如果希望内核提供某种能力（操作 USB、网卡、显示硬件，或提供全新的 IPC 通道），就必须编写一段运行在**内核空间**的专门代码，这类代码在 Linux 中统称为驱动。
   **Binder Driver 并不驱动任何物理硬件**，它是一段运行在 Linux 内核中的“虚拟软件驱动”，专门负责维护进程、实体、引用关系、线程池唤醒与跨进程数据搬运。
2. **什么是 LKM（Loadable Kernel Module，动态内核可加载模块）？**
   传统的 Socket、管道都是 Linux 原生内置能力，而 Binder 最初并不是 Linux 主线内核的一部分。Linux 的 **LKM 机制** 允许把一段独立编译的内核代码在运行时动态链接进内核空间执行，而无需重新编译整个内核（后来 Binder 已被合入 Linux 主线内核 `drivers/android/binder.c`，Android 上通常静态编译进内核并通过 `device_initcall(binder_init)` 在开机后期初始化）。

```text
需要新的跨进程通信能力（Binder）
        │
        ▼
必须运行在内核空间以穿透进程隔离
        │
        ▼
实现为一段内核字符设备驱动代码 ──→ 身份称为：Binder Driver（/dev/binder）
        │
        ▼
早期进入内核的方式 ──────────────→ 机制称为：LKM（动态内核可加载模块）
```

> **一句话辨析**：**Binder Driver** 描述的是“它在内核中的身份与职责”，**LKM** 描述的是“内核模块动态加载到内核的机制”，二者不是同一概念。

---

## 0.8 IPC 与 RPC：Binder 为什么既是 IPC 又是 RPC？

Binder 同时站在 IPC 与 RPC 两个层面上，切忌把二者混为一谈：

| 维度 | IPC（Inter-Process Communication） | RPC（Remote Procedure Call） |
| --- | --- | --- |
| **定义** | 不同进程之间交换数据的底层通道 | 远程过程调用，跨地址空间调用目标函数 |
| **关注点** | 把字节/对象安全、高效地从进程 A 送到进程 B | 让调用方像调本地方法一样调远端服务 |
| **核心要素** | 源、目的、数据缓冲区（驱动、`mmap`、`copy_from_user`） | 目标标识 `handle` + 方法编号 `code` + 序列化参数 + `reply` 返回值 |
| **本质** | **数据传输机制** | **面向对象调用语义** |

在 Binder 的 RPC 语义下，进程 A 调用进程 B 的函数只需四步抽象：
1. 进程 A 按固定规则打包数据：目标服务编号 `handle` + 目标函数编号 `code` + 序列化后的参数 + Binder 协议命令（如 `BC_TRANSACTION`）。
2. 借助底层 Binder IPC（`ioctl` + 驱动 + `mmap`）将数据送达进程 B。
3. 进程 B 解包并按 `code` 路由到对应本地函数执行。
4. 进程 B 按相同格式把返回值打包（`BC_REPLY`）回传给进程 A。

因此，**Binder 不是一条“只搬运原始字节流”的哑管道，而是建立在高效内核 IPC 之上的一套面向对象的跨进程 RPC 框架。**

---

## 0.9 本章小结与衔接

至此，读懂 Binder 所需的全部操作系统地基已经铺平：用户态隔离决定了必须借内核中转；系统调用与 VFS 字符驱动提供了 `/dev/binder` 的访问入口；`mmap` 为一次拷贝指明了方向；IPC + RPC 双视角解释了 Binder 既管传输又管方法调用的本质。

下一篇（[01. Binder 全景架构：四层身份、角色模型与直觉建立](01-Binder全景架构：四层身份、角色模型与直觉建立.md)）将正式进入 Binder 世界：拆解它的四层身份、四类角色、三套通信域，以及 `handle`、`Proxy`、`Stub` 背后的设计直觉。

---

[返回总目录](README.md) | [下一篇：01-Binder全景架构：四层身份、角色模型与直觉建立 →](01-Binder全景架构：四层身份、角色模型与直觉建立.md)
