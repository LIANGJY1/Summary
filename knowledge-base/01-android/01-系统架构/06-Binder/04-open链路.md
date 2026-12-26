# Binder 设备的打开与进程初始化

**Q1: [learning] 打开 /dev/binder 到可以收发事务，中间经历了什么？**

Android 13 的 libbinder 先打开设备取得文件描述符，再用 ioctl 核对协议和配置驱动，最后用 mmap 建立接收映射。打开成功只完成第一步。

以下是普通 Android 进程首次使用内核 Binder 的路径。箭头省略错误回退，驱动分支取决于实际设备节点。

```text
ProcessState::self → init → ProcessState 构造 → open_driver
  open → Bionic __openat → 内核 openat → 虚拟文件系统
    ├─ 传统字符设备 → chrdev_open → misc_open ─┐
    └─ binderfs 设备 ─────────────────────────┴→ binder_open
  fd_install → 返回文件描述符
  ioctl → BINDER_VERSION → 设置线程上限 → 尝试开启异步占用检测
  mmap → binder_mmap → binder_alloc_mmap_handler
```

此时进程有了共享的通信入口和接收地址区。它尚未因此获得任何普通服务引用，也没有因为 open 自动启动工作线程。发起调用要取得目标引用，接收普通入站请求还要有线程读取并处理驱动命令。

依据：Android 13 的 ProcessState.cpp、Bionic open.cpp，Linux 5.15 的 fs/open.c、fs/char_dev.c、drivers/char/misc.c 与 drivers/android/binder.c。

**Q2: [learning] 谁决定打开哪个 Binder 设备？初始化后还能切换吗？**

Android 13 的 ProcessState 在首次初始化时选定设备，同一份 libbinder 的后续调用复用已有实例。不能靠再次调用 initWithDriver 把现有代理迁往另一个域。

1. self 使用编译时默认路径。普通框架构建为 `/dev/binder`，该版源码的 `__ANDROID_VNDK__` 分支为 `/dev/vndbinder`。实际取值要看链接的库和构建条件。
2. 需要指定设备的原生进程应在其他代码触发初始化前调用 initWithDriver。首次初始化时若指定路径的可读性检查失败，该版本会尝试回退到 `/dev/binder`。
3. initWithDriver 要求已选驱动与指定路径一致，冲突会触发致命检查。排查时找最早调用 self 的库，核对实际打开路径、回退日志和最终驱动名。

设备决定通信上下文。服务名和句柄只在相应上下文有意义，改变字符串不能转换已有引用。

依据：Android 13 的 ProcessState::self、initWithDriver、init 和 kDefaultDriver。

**Q3: [learning] 为什么设备用 O_RDWR 打开，接收区却只映射为 PROT_READ？**

文件打开模式与用户映射权限约束不同对象。libbinder 以读写模式打开设备，经 ioctl 提交和读取命令，但只给接收映射申请用户态读权限。

- **设备**：open_driver 使用 `O_RDWR | O_CLOEXEC`。不能仅从 ioctl 数据方向推出所有双向 ioctl 都要求文件以读写方式打开。
- **映射**：发送方构造自己的出站 Parcel，驱动写入接收方的映射页。接收方读取这些页，不能借设备的读写模式直接改写入站载荷。
- **继承**：O_CLOEXEC 在成功执行 exec 时关闭该描述符。单独 fork 仍可能继承描述符，但原有接收映射和用户态线程池不能照搬。

依据：Android 13 的 ProcessState 构造和 open_driver，Linux 5.15 的 binder_mmap。

**Q4: [learning] 源码写的是 open，为什么跟踪到 openat？系统调用号怎样进入内核？**

Android 13 的 Bionic 将 open 转给 __openat。对 ARM64 的原生 64 位进程，系统调用号、文件路径和打开标志在进入内核时已经放入约定寄存器。

1. **准备参数**：打开已有设备不带创建标志，mode 为 0。x0 至 x3 分别传 AT_FDCWD、路径地址、处理后的标志和 mode，绝对路径不依赖当前工作目录。
2. **进入内核**：Bionic 按 SYSCALLS.TXT 生成的入口把 openat 的编号 56 放入 x8，执行 `svc #0`。异常入口保存现场，内核从 pt_regs 取调用号，检查后分派到 __arm64_sys_openat。
3. **返回结果**：成功时 x0 携带文件描述符。内核返回负错误码时，Bionic 转成调用者看到的 -1 和 errno。检查失败点时要区分内核返回值与库函数返回值。

同一条系统调用也可以打开普通文件。判断是否进入 Binder，要继续看路径解析出的设备与文件操作表。异常向量、汇编入口和参数展开见[打开设备的源码追踪](../../../../docs/others/framework/AndroidBinder/04-open全链路.md)。

依据：Bionic libc/bionic/open.cpp、libc/SYSCALLS.TXT，Linux 5.15 的 arch/arm64/kernel/entry-common.c、syscall.c、sys.c 与 fs/open.c。

**Q5: [learning] binder_open 返回 0，应用拿到的文件描述符是谁分配的？**

虚拟文件系统（Virtual File System，VFS）预留整数槽位，驱动返回的是初始化状态。设备打开成功后，fd_install 才把预留编号与这次打开的文件对象关联起来。

1. do_sys_openat2 校验标志并把路径取到内核。build_open_flags 返回状态码，即便局部变量叫 fd，此时也没分配编号。get_unused_fd_flags 才预留槽位。
2. do_filp_open 进入路径查找。目录项 dentry 对应路径中的名字，inode 标识目标节点，struct file 表示这次打开。通过权限检查后，内核经文件操作表调用打开函数。
3. 若设备初始化失败，路径返回错误并通过 put_unused_fd 归还槽位。成功时安装文件，用户态可用这个编号再次定位它。

例如预留的编号是 6，binder_open 返回 0 表示该步成功，open 最终返回 6。若标准输入已关闭，编号 0 也可能是有效描述符，失败判断应使用负值。

依据：Linux 5.15 的 fs/open.c、fs/namei.c、fs/file.c 与 binder_open。

**Q6: [learning] 传统 Binder 设备和 binderfs 怎样分别进入 binder_open？**

普通字符设备节点先按设备号选择字符设备操作，再由杂项设备框架按次设备号选择 Binder。binderfs 创建设备节点时直接装入 Binder 操作表。

1. **传统路径**：普通字符设备 inode 的初始操作表为 def_chr_fops。chrdev_open 按设备号找到已注册的字符设备并切换操作表。进入 misc_open 后，它按次设备号找到 miscdevice，把指针暂存到 file 的 private_data，替换为 binder_fops 并调用 binder_open。
2. **binderfs 路径**：binderfs_binder_device_create 设置 inode 的 i_fop 为 binder_fops，并在 i_private 保存设备。打开时直接从该 inode 取得设备，无须经过 misc_open。
3. **汇合**：binder_open 取出设备的 context，为本次打开建立 binder_proc。后续 ioctl 和 mmap 已能直接使用 binder_fops，不再按路径或次设备号重新查找。

若跟踪只看到 binder_open 而没有 misc_open，先核对挂载和目标 inode。仅凭路径显示为 `/dev/binder` 不能判定是哪条分支。

依据：Linux 5.15 的 init_special_inode、chrdev_open、misc_open、binderfs_binder_device_create、binder_open。

**Q7: [learning] binder_open 创建哪些状态？线程、节点和缓冲区何时建立？**

binder_open 为本次打开创建 binder_proc，关联所属进程、设备上下文和接收分配器。线程记录、对象节点和事务缓冲区分别由后续操作建立。

1. **身份与策略**：保存打开线程所在的线程组组长、文件凭证引用和默认调度参数。文件凭证参与部分安全检查，事务中的 sender_euid 另由发送任务取得。
2. **并发与工作**：初始化锁、等待线程链表、待办队列和死亡通知相关结构。binder_alloc_init 初始化分配器，接收地址区要等 mmap。
3. **关联与观测**：把 binder_proc 存入 file 的 private_data，再加入 binder_procs。全局链表可用于状态遍历，普通事务按引用定向查找目标。
4. **按需创建**：调用 ioctl 或 poll 时就可能创建 binder_thread，早于第一次业务调用。导出本地对象时可创建 binder_node，事务到来时才从目标接收窗口分配缓冲区。

依据：Linux 5.15 的 binder_open、binder_get_thread、binder_translate_binder 和 binder_alloc_init。

**Q8: [learning] dup 和再次 open 同一设备，得到的 Binder 上下文有何不同？**

dup 得到另一个文件描述符，指向同一个打开文件，因而共享 binder_proc。再次 open 同一设备会创建新的文件对象和 binder_proc，即使两次打开来自同一进程。

假设先打开得到 6，复制出 7，又独立打开得到 8。以下只画出三者的关联，未画线程和节点。

```text
6 ─┬─ file A → private_data → binder_proc A ─┐
7 ─┘                                         ├─ 同一个 binder_context
8 ─── file B → private_data → binder_proc B ─┘
```

对 6 或 7 执行 ioctl 可找到同一张引用表。关闭 6 仍有 7 持有文件。8 虽然能找到同一个上下文管理者，却不能直接使用 A 的普通引用编号。设备描述符定位打开文件，Binder 句柄定位该文件上下文内的对象引用。

依据：Linux 5.15 的 fs/file.c、binder_open、binder_ioctl 和 binder_release。

**Q9: [learning] Binder 驱动怎样保护引用表、节点和事务队列？**

Linux 5.15 的驱动分别用进程外锁、节点锁和进程内锁保护不同状态。当一条路径需要同时持有多级锁时，按 outer_lock、node.lock、inner_lock 的顺序获取。

- **outer_lock**：保护引用及其两套索引。按句柄查 binder_ref 和按节点复用引用都涉及这组状态。
- **node.lock**：保护节点自身的多数状态。节点可能被多个进程引用，不能把它与任意一个引用方的引用表混为一谈。
- **inner_lock**：保护进程的线程树、节点树、等待线程、待办队列和线程事务栈。节点挂在哪棵树与节点自身字段由不同锁保护。

例如果应用调用系统服务，驱动要在调用方查引用，再把工作送入目标队列。跨进程还有锁嵌套限制，不能由加锁顺序推断全程同时持有三把锁。驱动也不会替业务层释放跨进程调用前持有的 Java 锁。

依据：Linux 5.15 的 drivers/android/binder.c 文件头 Locking overview 和 binder_internal.h。

**Q10: [learning] open_driver 为什么还要发三次 ioctl？哪一步失败会终止初始化？**

Android 13 的 libbinder 要求设备打开、协议版本核验和接收映射均成功。设置线程上限与单向事务占用检测失败时，该实现仍可继续初始化。

| 阶段 | 成功后的结果 | 失败路径 |
|---|---|---|
| open | 持有设备描述符 | 返回打开错误 |
| BINDER_VERSION | 用户态核对驱动写回的协议号 | 调用失败或版本不符时关闭描述符 |
| BINDER_SET_MAX_THREADS | 按需扩容上限设为 15 | 记录错误，配置未生效 |
| BINDER_ENABLE_ONEWAY_SPAM_DETECTION | 请求开启异步占用提示 | 驱动声明支持时记录失败 |
| mmap | 有了接收映射 | 关闭描述符并记录映射错误 |

Android 构建的 ProcessState 构造函数最终检查打开结果，必要步骤失败会触发致命错误。看到设置检测失败的日志时，应继续找是否还有映射失败等独立原因。线程上限设置成功也不等于已创建 15 个线程。

依据：Android 13 的 frameworks/native/libs/binder/ProcessState.cpp 中 open_driver、ProcessState 构造函数及驱动特性检查。
