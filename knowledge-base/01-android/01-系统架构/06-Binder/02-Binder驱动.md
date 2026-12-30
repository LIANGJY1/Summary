# 第 28 章　Binder驱动

[上一章](01-Binder架构.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-Binder对象.md)

对照 Android 13 ProcessState.cpp 与 Android Common Kernel 5.15 的 drivers/android/binder.c、binderfs.c，沿设备创建、打开和关闭追踪进程接入。

## 第1节　驱动入口与设备节点

**Q1: [done] Binder 驱动是什么？**

Binder 驱动是 Linux 内核中的虚拟字符设备驱动（drivers/android/binder.c），不驱动任何硬件，专职跨进程通信：维护进程上下文、实体引用表、事务缓冲区与线程唤醒。

1. **身份** → 以 /dev/binder（及 /dev/vndbinder、/dev/hwbinder）暴露设备节点，经杂项字符设备或 binderfs 注册；无块设备语义。
2. **职责** → 按发送方引用表定位接收方进程，把数据一次拷进接收方 mmap 好的缓冲区，唤醒目标线程；服务逻辑仍在服务进程用户态执行。
3. **入口** → 应用不直接调驱动函数，一律经 open/mmap/ioctl/poll 走 VFS 文件操作表（binder_fops）进入内核。
4. **为什么没有硬件也做成驱动** → 正是为搭条目 3 的便车：不新增系统调用（加 syscall 要动内核全局表、bionic、SELinux，难进主线）；进程退出自动 close 即回收全部上下文，epoll、fork 继承、/dev 权限管控按 fd 语义白拿——驱动形态是便车不是负担。
5. **边界** → Binder Driver 说的是"内核中的身份与职责"，LKM 说的是"代码加载进内核的方式"——两个概念；Android 上 Binder 通常内建进内核镜像。

依据：drivers/android/binder.c（binder_fops :6446、device_initcall(binder_init) :6605）。

用户态通过设备节点取得 fd，再经 ioctl 提交或读取 Binder 命令。接收方通过 mmap 建立的区域访问事务载荷。

**Q2: [learning] lsmod 为什么看不到 Binder？**

lsmod 只列出已加载的模块。Android Common Kernel 5.15 的 ANDROID_BINDER_IPC 是布尔配置，启用后驱动直接编入内核，无须单独加载模块。

1. 查看目标设备对应的内核配置，确认 `CONFIG_ANDROID_BINDER_IPC=y`。某个源码树含 binder.c 只能说明有实现，不能证明设备采用了这个配置。
2. 查看进程可见的设备节点与挂载，区分驱动未编入、节点未创建和访问被拒。若已有成功的 Binder 事务，缺少模块列表项不能解释某个具体服务查找失败。

依据：Linux 5.15 的 drivers/android/Kconfig、Makefile 和 binder.c 的 device_initcall。

**Q3: [learning] 谁创建 /dev/binder？**

Android Common Kernel 5.15 有两条路径。传统方式由内核注册杂项设备，再由设备管理机制提供节点。启用 binderfs 时，内核先注册文件系统，在挂载时创建默认设备节点。

1. **传统路径**：未启用 binderfs 时，按配置名称调用 init_binder_device，为每台设备建立独立的 binder_context，并经 misc_register 注册操作表。
2. **binderfs 路径**：init_binderfs 注册文件系统。挂载时创建 binder-control 和配置的默认设备，后续还可通过控制节点增加设备。用户进程看到的路径可能是挂载点下的节点或它的别名。
3. **服务入口**：能打开设备还不代表该域已有管理者。servicemanager 需要另行启动并向驱动登记，具名服务还要分别发布。

验证时把设备可见、打开成功、能查询管理者、目标服务可响应分成四个结果。只看到设备文件无法证明后面三项。

在这份内核中，CONFIG_ANDROID_BINDER_IPC 决定是否编入驱动，CONFIG_ANDROID_BINDERFS 决定是否启用专用文件系统，CONFIG_ANDROID_BINDER_DEVICES 提供默认设备名称。排查时应以目标内核的配置和实际挂载为准。

依据：Linux 5.15 的 binder_init、init_binder_device、init_binderfs 和 binderfs_fill_super。

**Q4: [done] open、mmap、ioctl、poll 和 close 在 Binder 驱动中各做什么？**

先用 open 建立打开上下文，用 mmap 准备接收地址区，再用 ioctl 配置和收发。poll 提供工作就绪通知，关闭时要区分描述符关闭和文件对象最终释放。

| 操作 | 驱动入口 | 可观察结果 |
|---|---|---|
| open | binder_open | 文件私有数据关联 binder_proc |
| mmap | binder_mmap | 接收窗口可用于分配事务块 |
| ioctl | binder_ioctl | 处理配置或命令流 |
| poll 或 epoll | binder_poll | 当前线程可处理工作时报告可读 |
| close | binder_flush | 安排唤醒相关等待者 |
| 文件最终释放 | binder_release | 安排上下文清理 |

一次设备系统调用由发起线程进入内核执行。servicemanager 调用 ioctl 只跨越用户态和内核态。应用通过驱动调用独立运行的 servicemanager，才形成两个用户进程之间的通信。

例如复制一个 Binder 设备描述符后，两个描述符指向同一打开文件。关闭其中一个不能说明所有引用都释放了。若重新 open 同一路径，则会再次执行 binder_open，不能用路径相同推断两个上下文相同。

依据：Linux 5.15 的 drivers/android/binder.c 中 binder_fops、binder_open、binder_flush 和 binder_release。

**Q5: [learning] servicemanager 如何用 poll 接收请求？**

servicemanager 用 epoll 监听 Binder 设备，驱动的 binder_poll 判断当前线程是否有可处理的工作。就绪事件只是通知，线程随后通过 ioctl 读取驱动命令。

1. 轮询线程通过 setupPolling 进入相应的 Looper 状态。binder_poll 获取当前 binder_thread，将线程等待队列交给 poll_wait 关联，并检查当前是否有工作。
2. 驱动区分指定给线程的工作和进程公共工作。示例内核要求线程没有同步事务栈、私有待办为空且已登记为 Looper，才有资格领取普通进程工作。
3. Looper 收到事件后，handlePolledCommands 发起协议读取并执行返回命令。收到的可能是事务、引用管理或死亡通知。业务载荷本身可以位于接收映射。

因此主循环卡在某个业务处理函数时，即使描述符上还有事件，应用也没有机会再次处理。排查轮询式服务要同时看事件循环线程栈与 Binder 队列。

依据：Linux 5.15 的 binder_poll、binder_has_work_ilocked、binder_available_for_proc_work_ilocked，Android 13 的 IPCThreadState.cpp。

**Q6: [learning] 找不到 /dev/binder 怎么查？**

先确认目标进程实际使用的设备路径，再依次检查驱动、挂载和进程的访问结果。只在 shell 中看不到某个路径，还不能断定内核没有 Binder 驱动。

在可调试设备上，可以先检查 shell 所在环境。

```sh
adb shell ls -l /dev/binder /dev/binderfs
adb shell grep binder /proc/self/mountinfo
```

1. ls 的 `-l` 显示节点类型、权限和符号链接目标。若 `/dev/binder` 是链接，要进一步确认目标节点存在。没有 `/dev/binderfs` 目录的设备也可能使用传统字符设备。
2. grep 从当前命令的挂载信息中筛选含 binder 的行，核对实际挂载点和文件系统类型。目标应用的挂载视图可能不同，有权限时再对照目标进程的 mountinfo。
3. 若目标进程已经打开设备，查看其实际 fd 指向。若打开失败，ENOENT 优先查路径或链接目标，EACCES 优先查访问权限和拒绝日志。两种情况都不能仅凭错误码判定驱动未编入内核。

若设备和挂载都不存在，再核对运行内核的 Binder 配置、启动日志与设备创建流程。能打开设备却查不到服务时，转查服务注册与调用身份。

依据：Linux 5.15 的 binder_init、binderfs_fill_super，Android 13 的 ProcessState::init 和 open_driver。

**Q7: [learning] 如何确认模拟器加载了新驱动？**

要把源码、构建产物和运行内核对上。编译成功只能证明生成了文件，设备版本和本次启动的运行证据才能说明加载了什么。

![作者实验环境中的 Android 版本、内核版本与构建标识](assets/ahao/01-02.png)

*阿豪《学穿 Binder》001 图 2。作者实验环境中的 Android 版本、内核版本与构建标识。*

1. 记录模拟器启动所选内核镜像，再用 `adb shell uname -a` 查看运行内核的版本和构建信息。相同版本号可能来自不同构建，验证修改时最好加入可区分的本地构建标识。
2. 对照配置和实际日志。下图是作者用教学字符驱动验证构建链的过程，菜单选项属于示例驱动。
3. 回到 Binder，核对目标内核的 CONFIG_ANDROID_BINDER_IPC、设备创建日志以及目标进程能否打开设备。普通应用安装包的重新构建不会替换内核。

![内核配置菜单中设备驱动的入口](assets/ahao/01-03.png)

*阿豪《学穿 Binder》001 图 3。内核配置菜单中设备驱动的入口。*

![设备驱动菜单中的字符设备分类](assets/ahao/01-04.png)

*阿豪《学穿 Binder》001 图 4。设备驱动菜单中的字符设备分类。*

![教学驱动配置项被选中](assets/ahao/01-05.png)

*阿豪《学穿 Binder》001 图 5。教学驱动配置项被选中。*

![启动日志中的示例初始化输出，只能证明相应初始化代码执行过](assets/ahao/01-06.png)

*阿豪《学穿 Binder》001 图 6。启动日志中的示例初始化输出，只能证明相应初始化代码执行过。*

先区分内建驱动与可加载模块，再对照运行内核标识、模块版本和改动分支的可观察行为。能运行新框架代码只证明用户空间产物已更新。

## 第2节　设备隔离与调试接口

**Q8: [learning] Binder 为什么用 ioctl 收发数据？**

字符驱动通过文件操作表提供接口，各个设备实现的操作可以不同。Binder 把事务、回复、引用管理和死亡通知组织成命令流，用户态借助 ioctl 一次提交或领取多条命令。

![虚拟文件系统将文件操作分派给文件系统或设备驱动](assets/ahao/01-18.png)

*阿豪《学穿 Binder》001 图 18。虚拟文件系统将文件操作分派给文件系统或设备驱动。*

![教学字符设备的 open、read、write、ioctl 和 close 回调](assets/ahao/01-08.png)

*阿豪《学穿 Binder》001 图 8。教学字符设备的 open、read、write、ioctl 和 close 回调。*

图中的普通读写示例可以通过先写字符串、再读回字符串验证驱动。对 Binder 做同样测试缺少目标对象、方法编号和命令结构，不能代替一次远程调用。Binder 是虚拟设备，走字符设备接口也不要求背后有硬件。

![作者的字符设备写入和读回结果，用来对照 Binder 的命令协议](assets/ahao/01-09.png)

*阿豪《学穿 Binder》001 图 9。作者的字符设备写入和读回结果，用来对照 Binder 的命令协议。*

以教学字符设备为例，read 可以取得先前写入的内容。Binder 的 binder_fops 提供 mmap、poll 和 unlocked_ioctl 等入口，实际请求与回复由 ioctl 中的命令描述。

**Q9: [learning] Binder 驱动如何编译和初始化？**

Kconfig 定义可选配置及依赖，Makefile 根据配置选择参与构建的对象，初始化入口在运行时注册驱动能力。

查 Android Common Kernel 的 drivers/android/Kconfig、Makefile 和 binder.c。源码树里有 binder.c 不能证明当前配置选中了它，编译进内核也不能保证设备注册成功。

**Q10: [learning] 调试节点缺失影响通信吗？**

调试接口和事务设备承担不同职责。调试文件缺失时仍需验证设备是否存在、进程是否成功打开、实际请求是否完成。

对照 binder_init 中不同注册分支的错误处理，区分可选观测设施与必要设备。若同一进程还能完成远程服务调用，优先检查挂载和读取权限。

**Q11: [learning] binderfs 挂载后怎样创建设备？**

挂载实例提供控制节点。管理进程可在有权限时对 binder-control 发出 BINDER_CTL_ADD，内核在该实例内创建设备并返回设备号。

对照 binderfs.c 的 binder_ctl_ioctl 和 binderfs_binder_device_create。挂载成功只表示文件系统可用，还要分别核实业务设备、访问权限和管理者注册。

## 第3节　进程初始化与设备打开

**Q12: [done] Android 进程打开 Binder 驱动的完整流程是什么？**

进程通过 libbinder 打开 Binder 设备，内核为这次打开创建 binder_proc，并把文件描述符（File Descriptor，fd）返回给进程。libbinder 随后通过 ioctl 配置驱动，通过 mmap 建立接收数据的内存映射。

以 servicemanager 启动为例，下面按执行顺序列出关键步骤。

```text
servicemanager 的 main
  → ProcessState::initWithDriver("/dev/binder")
  → 构造 ProcessState → open_driver
      ① open → Bionic 的 __openat → 内核解析设备路径
        → binder_open 创建 binder_proc → fd_install → 返回 fd
      ② ioctl → 核对协议版本、配置线程上限和单向事务检测
  → ③ ProcessState 构造函数调用 mmap → binder_mmap
```

这里有三个不同的完成点。open 成功说明设备已打开，open_driver 成功说明必要的协议检查已通过，ProcessState 构造成功才说明接收区也已建立。

普通应用打开同一个设备也不会自动成为服务管理器。servicemanager 后续还要调用 becomeContextManager 注册为该通信域的上下文管理者，并让主线程监听和处理请求。

依据：Android 13 `frameworks/native/cmds/servicemanager/main.cpp`、`frameworks/native/libs/binder/ProcessState.cpp`。

**Q13: [learning] ProcessState 如何选择设备？**

Android 13 的 libbinder 允许调用方用 initWithDriver 指定设备，也可以通过 self 选用默认路径。实际打开的是哪个设备，决定了这份 ProcessState 所使用的 Binder 通信域。

- servicemanager 的 main 默认传入 `/dev/binder`。启动时传入一个设备路径参数，就使用该参数。
- 一般框架进程调用 ProcessState::self 时，默认路径是 `/dev/binder`。Android 13 源码中定义了 `__ANDROID_VNDK__` 的构建分支使用 `/dev/vndbinder`。
- 首次初始化时，如果 `access(driver, R_OK)` 可读性检查失败，ProcessState 会尝试改用 `/dev/binder`。这项检查通过后，真正的 open 仍可能失败。

例如指定了 `/dev/vndbinder` 却找不到预期服务，要先核对启动参数、回退日志和进程实际打开的设备。仅凭调用方传入的路径，无法证明它最终接入了哪个域。

依据：servicemanager 的 main、ProcessState.cpp 的 kDefaultDriver、self 和 init。

**Q14: [learning] ProcessState 如何完成首次构造？**

initWithDriver 经 init 获取进程共享的 ProcessState：首次构造打开设备并映射接收区，后续复用对象。

以下摘自 Android 13 的 servicemanager 主函数。

```cpp
sp<ProcessState> ps = ProcessState::initWithDriver(driver);
ps->setThreadPoolMaxThreadCount(0);
```

1. **创建**：`::` 指定类作用域，调用静态成员无需已有对象。init 通过 `std::call_once` 和 gProcessOnce 只执行一次构造，把 `sp<ProcessState>::make(driver)` 创建的对象保存在 gProcess。
2. **取得资源**：成员初始化列表先将 mDriverFD 设为 -1、mVMStart 设为 MAP_FAILED。open_driver 用 `base::Result<int>` 表示描述符或错误。成功后才用 `opened.value()` 调用 mmap。
3. **保存结果**：映射成功后 mVMStart 保存地址，mDriverFD 保存 fd。若 mmap 失败，构造函数关闭 fd。Android 端初始化失败会触发致命检查。
4. **使用对象**：ps 与 gProcess 都持有强引用。`->` 调用该对象的方法。servicemanager 把线程池上限设为 0，主线程自行监听设备。

后续 self 复用原对象。若再次用 initWithDriver 显式指定不同设备，libbinder 会触发致命检查。直接调用两次系统 open 不受这个单例机制约束。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、`frameworks/native/cmds/servicemanager/main.cpp` 和 `system/core/libutils/include/utils/StrongPointer.h`。

**Q15: [learning] 打开设备为何用 O_RDWR 和 O_CLOEXEC？**

O_RDWR 指定以读写方式打开设备，O_CLOEXEC 则防止程序成功执行 exec 后，新程序继续持有这个 Binder 文件描述符。

- `O_RDWR` 对应 libbinder 既要向驱动提交命令，又要从驱动取回结果的使用方式。实际命令通过 ioctl 交换，应用不会靠普通的 read 和 write 调用远端服务。
- `O_CLOEXEC` 在创建 fd 时就设置执行时关闭标志，省去多线程程序先 open、再另行设置标志之间的时间窗口。

单独执行 fork 仍可能让子进程继承 fd。即使继承了这个整数，子进程也不能照搬父进程的 ProcessState 和工作线程，详见 [libbinder 核心](06-libbinder.md)。

依据：ProcessState.cpp 的 open_driver、Linux open(2) 和 execve(2)。

**Q16: [learning] openat 如何选中 Binder 驱动？**

openat 执行通用打开流程；路径解析到 Binder 设备后，虚拟文件系统根据节点操作表进入驱动。

以 Android 13 的 binderfs 配置为例。

```text
系统启动  init 挂载 binderfs → /dev/binder 链接到 /dev/binderfs/binder
节点创建  binderfs_binder_device_create → inode->i_fop = &binder_fops
进程打开  openat → do_sys_open → do_sys_openat2 → do_filp_open
设备分派  do_dentry_open → binder_fops.open → binder_open
```

相同的 openat 可因目标是普通文件或 Binder 节点而进入不同回调。排查时先确认进程可见的节点和挂载，再检查操作表。

依据：Android 13 `system/core/rootdir/init.rc`、Linux 5.15 `fs/open.c` 和 `drivers/android/binderfs.c`。用户态入口见 [Bionic 系统调用](../04-Native/02-Bionic/03-系统调用.md#第2节　openat 封装与传参)。

**Q17: [learning] inode 和 struct file 如何关联？**

inode 描述路径最终指向的文件系统对象，struct file 表示一次打开。VFS 为这次打开建立文件对象，并从 inode 取得初始操作表。

对已存在的设备，do_filp_open 经 path_openat、do_open 解析路径并检查权限，随后进入 vfs_open 和 do_dentry_open。下面摘录后者的关键语句，省略条件检查。

```c
f->f_op = fops_get(inode->i_fop);
open = f->f_op->open;
error = open(inode, f);
```

1. `f->f_op` 保存此次打开使用的操作表。打开同一个节点两次，两个文件对象可以共用一张表。
2. 局部变量 open 是函数指针。对 binderfs 节点，它取得 binder_open 的地址。
3. 驱动通过 inode 识别设备，通过 f 保存本次打开的私有状态。回调返回错误时，打开流程会撤销这次尝试。

依据：Linux 5.15 `fs/namei.c`、`fs/open.c` 和 `drivers/android/binder.c`。

**Q18: [learning] 两类 Binder 设备如何进入 binder_open？**

传统杂项设备通过 chrdev_open 和 misc_open 逐层选择设备操作表，binderfs 创建的设备节点已经绑定 binder_fops。两条路径最终都执行 binder_open。

```text
传统字符设备 → chrdev_open → misc_open → binder_open
binderfs 设备 → inode 已指定 binder_fops → binder_open
```

- 传统路径中，chrdev_open 根据设备号找到杂项设备框架。misc_open 按次设备号选中注册的 Binder 设备，把设备信息暂存到 `file->private_data`，用 replace_fops 换成 binder_fops，再调用其中的 open。
- binderfs 路径中，binderfs_binder_device_create 在创建节点时就把 `inode->i_fop` 设为 binder_fops，并把设备指针放进 `inode->i_private`。binder_open 可以直接从 inode 取设备。

所以跟踪到 binder_open 却看不到 misc_open 时，先检查进程挂载命名空间中的实际设备节点及其所属文件系统。路径显示为 `/dev/binder` 并不能区分这两条路径。

依据：Linux 5.15 `fs/char_dev.c`、`drivers/char/misc.c`、`drivers/android/binderfs.c` 和 `drivers/android/binder.c`。

**Q19: [learning] binder_open 如何创建进程上下文？**

binder_open 为这次设备打开创建一个 binder_proc，记录打开者、所属 Binder 通信域和后续收发事务所需的状态。成功后，它把 binder_proc 关联到本次打开的文件对象。

1. **记录打开者**：保存线程组组长、进程号和打开文件时的凭据。这份凭据用于部分安全检查，每次事务的发送者有效用户 ID 另从发送任务获取。
2. **设置默认优先级**：驱动参考当前线程的调度策略和优先级设置默认值，不支持的策略回退到普通调度。
3. **绑定通信域**：从设备节点或杂项设备取得 binder_device，让 `proc->context` 指向该设备的 binder_context。打开设备只接入这个域，不会自动获得某个普通服务的引用。
4. **准备收发状态**：初始化进程锁、待办队列、等待线程和死亡通知链表。binder_alloc_init 初始化接收区分配器，此时用户进程还没有映射这块区域。
5. **保存并登记**：把 proc 写入 `filp->private_data`，再加入驱动的全局链表 binder_procs。全局链表便于遍历进程状态，后续 ioctl 不需要每次都遍历它。

对照用户态看，ProcessState 保存进程使用的设备 fd，binder_proc 保存驱动为这次打开建立的状态。两者通过打开的文件关联，生命周期并不完全相同。

依据：Linux 5.15 `drivers/android/binder.c` 的 binder_open 和 `drivers/android/binder_alloc.c` 的 binder_alloc_init。

## 第4节　文件描述符与进程对象

**Q20: [learning] 驱动返回 0，进程为何拿到 fd？**

binder_open 返回驱动初始化状态；用户态收到的 fd 由通用文件打开流程分配。以 Linux 5.15 假设 fd 为 7：

1. **预留编号**：get_unused_fd_flags 预留 7，尚未安装文件对象。此前 `fd = build_open_flags(...)` 只是暂存标志检查结果。
2. **打开设备**：binder_open 将 binder_proc 存入文件对象并返回 0；do_filp_open 成功时返回该对象。
3. **安装并返回**：fd_install 将对象关联到描述符表第 7 项，do_sys_openat2 返回 7，Bionic 将其交给 open_driver。

打开失败时 put_unused_fd 归还编号。0 也可能是有效 fd，因此调用方以 `fd < 0` 判断失败。

依据：Linux 5.15 `fs/open.c`、`fs/file.c`、`drivers/android/binder.c`。

**Q21: [learning] 后续调用如何复用打开时的状态？**

内核用 fd 查到 struct file，再从同一对象取出操作表和私有数据。前者选择处理函数，后者告诉函数应该操作哪个 binder_proc。

```text
进程的 fd 表[7] → struct file
                   ├─ f_op → binder_fops
                   │          ├─ unlocked_ioctl → binder_ioctl
                   │          ├─ mmap           → binder_mmap
                   │          └─ poll           → binder_poll
                   └─ private_data → binder_proc
                                     ├─ context  所属通信域
                                     └─ alloc    接收区分配器
```

例如 binder_ioctl 查询版本，binder_mmap 通过同一 binder_proc 找到映射分配器；两者都无需重新解析路径或按进程号遍历 binder_procs。

传统设备在 misc_open 阶段曾用 private_data 暂存杂项设备信息。binder_open 取得设备后才将这里改为 binder_proc。

依据：Linux 5.15 `drivers/char/misc.c`、`drivers/android/binder.c` 的 binder_fops 和 binder_open。

**Q22: [learning] 重复 open 与 dup 有何区别？**

两次独立 open 会创建两个 struct file 和两个 binder_proc。用 dup 复制已有 fd 时，两个编号指向同一个 struct file，因此共用同一个 binder_proc。

假设第一次 open 返回 7，`dup(7)` 返回 8，第二次独立 open 返回 9，且期间设备节点未改变。

```text
fd 7 ─┬─ file A → binder_proc A ─┐
fd 8 ─┘                          ├─ 同一个 binder_context
fd 9 ─── file B → binder_proc B ─┘
```

- 通过 7 和 8 可以访问同一张 Binder 引用表。关闭 7 后，8 仍持有文件 A。
- 9 也接入相同的通信域，但它有独立的引用表。假设 A 中的句柄 3 指向某个服务，B 中的 3 可能无效，也可能指向另一个对象。

因此不能按进程号推断 binder_proc 的数量，也不能把设备 fd 当作远端服务的 Binder 句柄。

依据：Linux 5.15 `fs/file.c` 的 dup、`drivers/android/binder.c` 的 binder_open 和 binder_release。

**Q23: [learning] 驱动如何区分多次打开？**

设备节点决定使用哪套文件操作，struct file 保存这次打开的状态。Binder 在打开回调中把自己的 binder_proc 放进文件私有数据，后续操作从这里取回。

![struct file 的文件操作、打开标志、文件位置等字段](assets/ahao/01-07.png)

*阿豪《学穿 Binder》001 图 7。struct file 的文件操作、打开标志、文件位置等字段。*

图中 f_pos 适合解释普通文件偏移。Binder 的读取进度由命令缓冲区的长度和已消费字节数等字段表达，不能把 f_pos 当作下一条事务的位置。

![旧版 ServiceManager 打开设备时用户对象、文件和驱动分配器的关联](assets/ahao/07-02.png)

*阿豪《学穿 Binder》007 图 2。旧版 ServiceManager 打开设备时用户对象、文件和驱动分配器的关联。*

沿图从文件操作表找到处理函数，再沿私有数据找到进程状态。若要比较两次独立打开和 dup，见 [02 册 Q20–Q22](02-Binder驱动.md)。

**Q24: [learning] 不同版本中的 binder_open 分别做什么？**

旧版 C 示例把打开、版本查询和接收区映射封装在用户态 binder_open 中。Linux 内核的同名函数只负责初始化一次设备打开。辨认它们时先看源文件和参数。

| 入口 | 输入 | 成功结果 |
|---|---|---|
| 旧版 C 示例 binder_open | 设备路径和映射大小 | 保存 fd 和映射信息的 binder_state |
| Android 13 libbinder 的 open_driver | 设备路径 | 通过必要协议检查的 fd，映射由构造函数完成 |
| 内核 binder_open | inode 与 struct file | 返回 0，把 binder_proc 关联到文件 |

因此即使驱动打开成功，用户态仍可能在版本检查或 mmap 时失败。排查时要确认失败的是哪一层。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、Linux 5.15 `drivers/android/binder.c` 和旧版 servicemanager 的 binder.c。

**Q25: [learning] Binder 接入后要保存哪些资源？**

用户态要保存设备 fd、接收区起始地址和映射长度。旧版 C 示例把这些信息集中在 binder_state 中，Android 13 的 ProcessState 使用 mDriverFD、mVMStart 和 BINDER_VM_SIZE。

- **提交命令**：用 fd 调用 ioctl，驱动借此找到当前打开实例。
- **接收数据**：驱动通知中的缓冲区地址指向进程的接收映射。起始地址和长度界定了这段用户空间范围。
- **释放资源**：关闭 fd 只释放描述符引用，已有映射仍可持有文件引用。正常销毁时要用起始地址和长度解除映射，再关闭 fd。若建立映射时已失败，只需关闭已取得的 fd。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp` 的构造函数与析构函数。

## 第5节　协议配置与接收映射

**Q26: [learning] 打开设备后的三条配置命令有何用？**

Android 13 的 open_driver 依次确认通信协议、配置驱动请求新增线程的上限，并尝试开启单向事务占用检测。三项配置中，协议核验失败会阻止初始化继续进行。

| 命令 | 目的 | 失败时的处理 |
|---|---|---|
| BINDER_VERSION | 核对驱动与 libbinder 使用的协议版本 | 查询失败或版本不符就关闭 fd 并返回错误 |
| BINDER_SET_MAX_THREADS | 初始上限设为 15，供驱动按需请求扩充线程池 | 记录错误，继续初始化 |
| BINDER_ENABLE_ONEWAY_SPAM_DETECTION | 请求检测单向事务对接收空间的过量占用 | 驱动声明支持时记录错误，继续初始化 |

15 是初始配置值，不代表 open_driver 创建了 15 个线程。servicemanager 随后调用 `setThreadPoolMaxThreadCount(0)`，再通过主线程的事件循环处理请求。普通进程的线程池策略不能直接套用到它身上。

依据：Android 13 ProcessState.cpp 的 open_driver、setThreadPoolMaxThreadCount 和 servicemanager 的 main。

**Q27: [learning] 打开设备后为什么还要 mmap？**

fd 让进程能够向驱动提交命令，mmap 则给进程建立读取入站事务数据的地址范围。只打开设备还不能让用户态直接读取驱动为它接收的请求和回复。

1. open_driver 返回 fd 后，ProcessState 构造函数用这个 fd 申请只读映射。驱动通过 binder_mmap 找到对应的 binder_proc，检查调用者所属线程组和映射权限。
2. binder_alloc_mmap_handler 设置接收区的地址范围和分配状态。真正接收事务时，驱动才按需分配缓冲区并写入载荷。
3. 接收线程通过 ioctl 读到事务通知，根据其中的地址读取映射区里的数据。发送方构造出站数据使用的是自己的缓冲区。

设备使用 O_RDWR 打开与映射只给 PROT_READ 并不冲突。前者描述文件打开方式，后者限制用户代码对接收区的访问。驱动会拒绝请求写权限的映射，并清除后续增加写权限的标志。

依据：Android 13 ProcessState 构造函数、Linux 5.15 的 binder_mmap 和 binder_alloc_mmap_handler。页面分配与拷贝过程见 [mmap 与一次拷贝](04-Binder内存.md)。

**Q28: [learning] 如何定位 Binder 初始化失败？**

先看 ProcessState 致命日志末尾的具体原因，再核对同一进程、同一设备 fd 上的 openat、ioctl 和 mmap 结果。日志中的 `Binder driver ... could not be opened` 也可能由协议检查或内存映射失败触发。

| 观察结果 | 失败阶段 | 下一步核对 |
|---|---|---|
| openat 返回 ENOENT | 设备路径解析 | 实际选择的路径、回退记录及进程可见的设备节点 |
| openat 返回 EACCES | 访问检查 | 进程身份、节点权限及同一时刻的 SELinux 拒绝记录 |
| openat 返回 EMFILE | 预留 fd | 进程已打开的文件数与文件描述符软上限 |
| BINDER_VERSION 失败或版本不符 | 协议核验 | ioctl 的错误码、驱动返回的版本与用户态期望值 |
| 日志出现 unable to mmap transaction memory | 接收区映射 | 关闭 fd 之前的 mmap 参数、错误码和驱动日志 |

例如 openat 已返回 7，版本检查也成功，日志随后先报单向事务检测失败，再报 mmap 失败。这个版本会容忍前者，真正导致 ProcessState 构造失败的是后者。此时再排查设备路径是否存在，无法解释已经成功取得的 fd。

依据：Android 13 ProcessState.cpp 的 open_driver 和构造函数。分层源码见 [open 全链路源码剖析](../../../../docs/others/framework/AndroidBinder/04-open全链路.md)。

## 第6节　命令分派与线程退出

**Q29: [learning] 驱动如何通过 ioctl 收发命令？**

libbinder 把设备 fd、BINDER_WRITE_READ 命令号和读写结构传给 ioctl。内核根据 fd 找到 Binder 文件操作表，驱动先处理用户提交的命令，再按需把返回命令写入用户提供的读缓冲区。

以下是 Android 13 原生 64 位进程的一次正常收发，省略错误分支。

```text
IPCThreadState::talkWithDriver
  → ioctl(fd, BINDER_WRITE_READ, &bwr)
  → 文件操作表的 unlocked_ioctl → binder_ioctl
  → binder_ioctl_write_read
      ├─ write_size 非零 → binder_thread_write
      └─ read_size 非零  → binder_thread_read
  → 写回本次实际处理的字节数
```

1. 打开设备后，文件对象已经关联 binder_fops。Bionic 只负责发起通用系统调用，不需要重新解析 `/dev/binder`。
2. binder_ioctl 从文件对象取得 binder_proc，为当前线程取得 binder_thread，再根据命令号分派。查询版本走 BINDER_VERSION 分支，不会进入事务读写。
3. binder_ioctl_write_read 从用户空间取出 binder_write_read。写命令中可以携带事务数据的地址，读命令中也可以携带接收映射内的地址。大块业务数据不需要先完整塞进命令缓冲区。

因此 ioctl 返回成功只表示这次驱动交互成功。客户端仍须解析读回的命令，才能知道收到的是提交确认、业务回复还是失败通知。

依据：Android 13 的 IPCThreadState.cpp，Linux 5.15 的 `fs/ioctl.c`、`drivers/android/binder.c` 和 `include/uapi/linux/android/binder.h`。

**Q30: [learning] 驱动如何解析 BINDER_VERSION？**

ioctl 命令号编码了方向、类型、序号和直接参数大小。BINDER_VERSION 声明允许双向交换，实际驱动只需要把协议号写回用户提供的结构。

1. 在 `_IOWR('b', 9, struct binder_version)` 中，方向、类型、序号和结构大小共同决定命令号。大小只描述直接参数。
2. binder_ioctl 校验大小后用 put_user 写单个值。地址不可写可返回 EFAULT，写回成功后由 libbinder 比较版本。访问失败和版本不匹配应分开定位。
3. BINDER_SET_MAX_THREADS 和 BINDER_ENABLE_ONEWAY_SPAM_DETECTION 用 _IOW 编码，由用户态向驱动提供配置值。编码中的读写以用户态为参照。

例如，驱动成功写回版本号后，libbinder 仍可能因为协议不兼容终止初始化。Android Common Kernel 5.15 的头文件在定义 BINDER_IPC_32BIT 时选用版本 7，否则选用版本 8。应核对实际协议配置，不能只看处理器是几位。

依据：Linux 5.15 的 fs/ioctl.c、drivers/android/binder.c 和 include/uapi/linux/android/binder.h。

**Q31: [learning] Binder 设备为何能被 poll 监听？**

驱动把当前线程关联到等待队列，并检查是否存在可领取的工作。满足条件时返回可读事件。

沿 binder_poll 看线程是否能接进程任务，再看 binder_has_work。收到可读通知后仍需读取并解释命令，引用维护也可能触发可读，不能把事件次数当成业务调用次数。

**Q32: [learning] 驱动何时处理线程退出？**

用户空间线程结束使用 Binder 时可发送 BINDER_THREAD_EXIT，驱动清理对应线程状态。文件实例最终释放时还会清理遗留线程。

对照 IPCThreadState 的线程本地存储清理路径与 binder_thread_release。若线程退出时仍承担同步请求，应继续检查等待端收到的失败，不能仅凭服务进程存活断定调用正常。

**Q33: [learning] 为什么 Binder 要延后释放进程资源？**

最后一个文件引用释放后，清理节点、引用、线程和待办工作可能牵涉其他进程。驱动把这些工作交给延后处理路径。

从 binder_release 跟到 binder_defer_work 和 binder_deferred_release。关闭一个重复描述符未必触发最终释放，映射也可能延长文件寿命。观察清理要区分关闭描述符与最终文件释放。

## 第7节　接入链路验证

**Q34: [learning] ioctl 如何通过 fd 调用驱动？**

open 已把文件对象放进进程的 fd 表。ioctl 可以沿 fd 找到操作表和驱动状态，再由命令号选择具体操作，无需重新查找路径。

系统调用号与 ioctl 命令号分两次使用。前者让内核进入通用 ioctl，后者让驱动选择操作。Android 13 的 open_driver 先查询协议版本。

```cpp
int vers = 0;
status_t result = ioctl(fd, BINDER_VERSION, &vers);
```

1. **用户态传参**：fd 假设为 7，BINDER_VERSION 指定命令，`&vers` 是接收结果的用户态地址。Bionic 的 ioctl 从可变参数取出这个地址，调用 `__ioctl` 桩。
2. **内核选择设备**：ioctl 系统调用用 fdget 取得文件对象。经过通用检查，设备命令经 `file->f_op->unlocked_ioctl` 进入 binder_ioctl。驱动从 `file->private_data` 取回之前的 binder_proc。
3. **驱动写回**：BINDER_VERSION 分支检查大小，用 put_user 把协议号写到 vers。成功时 result 为 0，libbinder 再比较 vers 与 BINDER_CURRENT_PROTOCOL_VERSION。

协议不符会关闭 fd。协议通过后，open_driver 还设置线程上限并尝试开启单向事务占用检测。这两项失败在该版本中允许继续，成功返回的 fd 随后交给 mmap。

依据：Android 13 `bionic/libc/bionic/ioctl.cpp`、`frameworks/native/libs/binder/ProcessState.cpp`，Linux 5.15 `fs/ioctl.c` 与 `drivers/android/binder.c`。

**Q35: [learning] mmap 如何建立 Binder 接收区？**

mmap 使用已打开的 fd 找到 Binder 驱动，在进程地址空间建立只读接收区。Android 13 的 ProcessState 调用如下：

```cpp
mVMStart = mmap(nullptr, BINDER_VM_SIZE, PROT_READ,
                MAP_PRIVATE | MAP_NORESERVE, opened.value(), 0);
```

1. **传入参数**：`nullptr` 让内核选地址；长度为 1 MiB 减两页，4 KiB 页大小时为 1016 KiB。`PROT_READ` 指定用户态只读，`MAP_PRIVATE | MAP_NORESERVE` 指定私有映射、不预留交换空间；fd 为 7，偏移为 0。映射权限与设备的 `O_RDWR` 分别控制不同操作。
2. **建立映射**：64 位进程通过 Bionic 的 mmap 桩进入内核，经 ksys_mmap_pgoff → vm_mmap_pgoff → do_mmap → mmap_region → call_mmap 调用 binder_mmap。驱动检查线程组和权限，由 binder_alloc_mmap_handler 记录范围，事务缓冲按需分配。
3. **保存结果**：成功后 mVMStart 保存地址、mDriverFD 保存 fd；MAP_FAILED 时构造函数关闭 fd，Android 进程触发致命检查。后续 ioctl 返回通知和数据地址，线程从映射区读取事务。

依据：Android 13 `bionic/libc/SYSCALLS.TXT`、`frameworks/native/libs/binder/ProcessState.cpp`，Linux 5.15 `mm/mmap.c`、`drivers/android/binder.c`、`binder_alloc.c`。

**Q36: [learning] 如何验证完整的驱动接入顺序？**

在同一进程内跟踪同一次打开返回的 fd，依次核对 openat、ioctl 和 mmap。只看函数名容易混入启动时加载其他共享库的记录。

下面是按 Android 13 源码整理的成功路径示意，假设页大小为 4 KiB，省略部分参数。数字和地址用于说明关联方法。

```text
openat(AT_FDCWD, "/dev/binder", O_RDWR|O_CLOEXEC) = 7
ioctl(7, BINDER_VERSION, …)                      = 0
ioctl(7, BINDER_SET_MAX_THREADS, …)              = 0
ioctl(7, BINDER_ENABLE_ONEWAY_SPAM_DETECTION, …) = 0
mmap(NULL, 1040384, PROT_READ, …, 7, 0)          = 0x7f100000
```

1. 先按路径找到 openat，记录进程、时间和返回值。跟踪必须覆盖首次打开，且中间不能把关闭后复用的同号 fd 当成原对象。
2. 对照 ioctl 的命令和返回值。版本查询成功只说明写回完成，是否匹配还要核对用户态检查。
3. mmap 的第五个参数才是 fd。结果为有效地址说明接收映射建立。要验证服务已经能应答，还需观察管理者登记和一次实际查询。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp` 的 open_driver、构造函数和 becomeContextManager。
