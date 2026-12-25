# Binder open 全链路

**Q1: [learning] Binder 设备的 open 全链路是什么？**

进程通过 libbinder 打开 Binder 设备，系统调用进入内核后由 VFS 找到设备，最终执行 binder_open 并返回文件描述符。

```text
ProcessState → open_driver → bionic open → openat 系统调用
             → ARM64 系统调用入口 → VFS 路径查找
             → 设备 open → binder_open → 创建 binder_proc
             → fd_install → 返回 fd → ioctl 配置 → mmap
```

传统杂项设备经 misc_open 转发。binderfs 设备使用自身设备节点的操作表。ioctl 配置和 mmap 发生在 open 返回后。

依据：frameworks/native/libs/binder/ProcessState.cpp、bionic/libc/bionic/open.cpp、drivers/android/binder.c。

**Q2: [learning] 谁在什么时候打开 Binder 设备？**

使用 libbinder 的进程初始化 ProcessState 时，构造函数调用 open_driver 打开选定设备。客户端和服务端都可能使用这个入口，初始化后的 ProcessState 在进程内复用。

调用 ProcessState::self 是常见入口，initWithDriver 可选择设备。实际打开时机由进程何时首次初始化 ProcessState 决定。

依据：Android 13 frameworks/native/libs/binder/ProcessState.cpp 的 self、init、ProcessState。

**Q3: [learning] ProcessState 打开的设备路径如何决定 Binder 域？**

设备路径指向具体 Binder 设备，该设备的 binder_context 决定本次打开所属的域。不同设备的上下文和管理者入口相互独立。

例如 `/dev/binder` 是常见 Framework 设备路径，具体节点及可用性取决于系统配置。驱动打开时将设备的 context 关联到新建的 binder_proc。

依据：Android 13 ProcessState.cpp 的 initWithDriver，Linux 5.15 binder.c 的 binder_open。

**Q4: [learning] open Binder 设备的 O_RDWR 和 O_CLOEXEC 分别有什么作用？**

O_RDWR 以读写模式打开设备，供后续 Binder 通信使用。O_CLOEXEC 使成功执行 exec 后自动关闭这个文件描述符，避免它留在替换后的程序中。

fork 本身会继承文件描述符，O_CLOEXEC 在成功 exec 时生效。

依据：Android 13 ProcessState.cpp 的 open_driver，Linux fs/open.c。

**Q5: [learning] ProcessState 打开 Binder 后还要做什么？**

Android 13 的 open_driver 在取得 fd 后通过 ioctl 校验 Binder 协议版本、设置线程上限并尝试配置 oneway 检测。构造函数随后调用 mmap 建立接收映射。

启动线程池另有入口，打开设备本身不会启动线程池。具体失败处理以对应 ioctl 和构造函数实现为准。

依据：Android 13 ProcessState.cpp 的 open_driver、ProcessState 和 startThreadPool。

**Q6: [learning] open Binder 设备失败时 ProcessState 怎么处理？**

open_driver 在打开失败或协议版本校验失败时返回错误。Android 13 的 ProcessState 构造函数在设备端遇到初始化失败时终止进程。

若后续 mmap 失败，构造函数先关闭已打开的 fd，再报告初始化失败。部分可选 ioctl 的失败处理与版本校验不同。

依据：Android 13 frameworks/native/libs/binder/ProcessState.cpp 的 open_driver、ProcessState。

**Q7: [learning] bionic 的 open 如何进入 openat 系统调用？**

Android 13 的 bionic open 整理 flags 和必要的 mode，再调用 __openat。打开已有 Binder 设备时不使用 O_CREAT 或 O_TMPFILE，mode 为 0。

调用使用 AT_FDCWD 和设备路径。对于 `/dev/binder` 这样的绝对路径，路径查找不依赖 AT_FDCWD 所表示的当前目录。

依据：Android 13 bionic/libc/bionic/open.cpp。

**Q8: [learning] ARM64 上 openat 的参数和系统调用号如何传给内核？**

ARM64 的系统调用约定用 x0 至 x3 传递 openat 的四个参数，用 x8 传递系统调用号，然后执行 svc 指令进入内核。

```text
x0 = AT_FDCWD    x1 = 设备路径地址
x2 = flags       x3 = mode
x8 = 56          svc #0 → 内核系统调用入口
```

56 是该 ARM64 Linux 实现的 openat 系统调用号，不能推广为所有架构的编号。

依据：bionic/libc/SYSCALLS.TXT、Linux 5.15 include/uapi/asm-generic/unistd.h、arch/arm64/kernel/syscall.c。

**Q9: [learning] svc 执行后内核如何找到 openat 处理函数？**

ARM64 内核先通过异常入口保存用户态现场，再识别 SVC 系统调用，从寄存器中取出调用号并查系统调用表，进入对应的 openat 处理函数。

返回用户态前内核恢复现场。用户态调用者不直接跳转到 binder_open，设备分派发生在后续 VFS 路径中。

依据：Linux 5.15 arch/arm64/kernel/entry.S、entry-common.c、syscall.c。

**Q10: [learning] open 返回的 fd 在哪里分配，何时与 Binder 文件绑定？**

Linux 5.15 的 do_sys_openat2 先预留空闲 fd，再执行路径打开。成功后 fd_install 将 fd 与打开得到的内核 file 绑定，失败则释放预留编号。

binder_open 创建并关联驱动状态，整数 fd 的预留与安装由 VFS 完成。

依据：Linux 5.15 fs/open.c 的 do_sys_openat2。

**Q11: [learning] VFS 如何从 Binder 设备路径找到驱动？**

VFS 将用户态路径复制到内核，逐级解析目录并检查访问权限，找到设备节点后调用其文件操作入口。

路径查找得到节点和打开文件对象。节点对应的设备与文件操作表共同决定后续进入哪个驱动。

依据：Linux 5.15 fs/open.c 的 do_sys_openat2、do_dentry_open，fs/namei.c 的 do_filp_open。

**Q12: [learning] 传统 Binder 设备为何先经过 misc_open？**

传统 Binder 设备注册为杂项字符设备。VFS 进入 misc_open 后，misc 框架按次设备号查找已注册设备，将文件操作表切换为 binder_fops，再调用 binder_open。

后续 ioctl、mmap 等操作通过该文件的 binder_fops 分派。此路径适用于传统 misc 设备。

依据：Linux 5.15 drivers/char/misc.c 的 misc_open、drivers/android/binder.c 的 init_binder_device。

**Q13: [learning] binderfs 设备打开与传统 misc 设备有什么区别？**

两者到达 binder_open 的设备接入路径不同。binderfs 创建设备节点时关联 binder_fops，传统设备由 misc_open 查表并切换到 binder_fops。

binder_open 通过设备类型取得对应 binder_device，再将它的 context 关联到 binder_proc。

依据：Linux 5.15 drivers/android/binderfs.c、binder.c 的 binder_open，drivers/char/misc.c。

**Q14: [learning] binder_open 创建了什么？**

binder_open 为本次设备打开分配 binder_proc，初始化锁、队列、进程身份及缓冲区分配器，并关联设备的 Binder 域。

驱动把 binder_proc 保存到打开文件的 private_data，随后将其加入驱动的进程记录链表。同一进程独立打开多次可产生多个 binder_proc。

依据：Linux 5.15 drivers/android/binder.c 的 binder_open。

**Q15: [learning] binder_open 如何确定 Binder 域？**

binder_open 先找到这次打开对应的 binder_device，再令新建 binder_proc 的 context 指向该设备的 binder_context。

binderfs 路径从 inode 的 i_private 取得设备，传统 misc 路径从传入的 miscdevice 找回设备。后续事务由该 context 确定所属域。

依据：Linux 5.15 drivers/android/binder.c 的 binder_open。

**Q16: [learning] binder_open 保存的 file->private_data 有什么作用？**

file->private_data 把本次打开的内核文件对象关联到 binder_proc，让后续驱动操作找到对应的进程通信状态。

进程持有 fd，内核通过 fd 找到 file，再由 private_data 找到 binder_proc。ioctl 和 mmap 均使用这条关联。

依据：Linux 5.15 drivers/android/binder.c 的 binder_open、binder_ioctl、binder_mmap。

**Q17: [learning] binder_open 是否创建线程池和事务接收映射？**

binder_open 初始化 binder_proc 和缓冲区分配器的管理状态。用户态之后调用 mmap 才建立接收地址区，事务缓冲区的页面按需准备。

binder_thread 随线程进入驱动按需建立。用户态线程池由 libbinder 的线程池启动流程管理。

依据：Linux 5.15 drivers/android/binder.c 的 binder_open、binder_get_thread、binder_mmap，Android 13 ProcessState.cpp。

**Q18: [learning] Binder 设备打开成功后，fd、file 和 binder_proc 如何关联？**

fd 是进程文件描述符表中的编号，指向内核打开文件对象 file。该 file 的 private_data 指向本次打开的 binder_proc。

```text
进程 fd → 内核 file → private_data → binder_proc → binder_context
```

后续 ioctl 使用同一个 fd 找到这次打开对应的驱动状态。复制或继承 fd 可引用同一个打开文件对象。

依据：Linux 5.15 fs/open.c 的 fd_install，drivers/android/binder.c 的 binder_open、binder_ioctl。
