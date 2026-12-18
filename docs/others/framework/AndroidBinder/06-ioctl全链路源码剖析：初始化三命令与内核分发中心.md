# 06. `ioctl` 全链路源码剖析：初始化三命令与内核分发中心

> **开篇定位**：如果说 `open()` 是建档、`mmap()` 是铺路，那么 `ioctl()` 就是用户态与 Binder 驱动之间唯一的**控制与数据总线**——无论是初始化阶段的协议握手、线程池上限设置，还是运行期的 `BINDER_WRITE_READ` 事务收发，全都通过 `ioctl()` 汇入驱动的 `binder_ioctl()` 分发中心。本篇以 `ProcessState::open_driver()` 中的三次初始化 `ioctl` 为主线，打通 `bionic`、`SYSCALL_DEFINE3(ioctl)`、VFS 分发、`_IOC` 编码规范与内核三大内联实现，并补齐 `copy_from_user` 的安全搬运底层原理。

![Binder ioctl 全链路与 open_driver 三大初始化命令分发](images/06-ioctl-dispatch.png)

---

## 6.1 全链路总览与四个核心结论

```text
用户态 (EL0)
  ProcessState::open_driver()
    -> ioctl(fd, BINDER_VERSION, &vers)
    -> ioctl(fd, BINDER_SET_MAX_THREADS, &maxThreads)
    -> ioctl(fd, BINDER_ENABLE_ONEWAY_SPAM_DETECTION, &enable)
    -> bionic::ioctl(fd, request, ...)         // bionic/libc/bionic/ioctl.cpp：va_list 提取 arg
    -> __ioctl(fd, request, arg)               // syscalls-arm64.S：mov x8, #29; svc #0

内核态 (EL1)
  el0t_64_sync_handler() -> el0_svc() -> do_el0_svc() -> invoke_syscall()
    -> sys_call_table[29] -> SYSCALL_DEFINE3(ioctl)    // fs/ioctl.c
    -> fdget(fd) + security_file_ioctl()
    -> do_vfs_ioctl()                                  // 不匹配 VFS 通用命令，返回 -ENOIOCTLCMD
    -> vfs_ioctl() -> filp->f_op->unlocked_ioctl()     // 命中 binder_fops.unlocked_ioctl = binder_ioctl
    -> binder_ioctl(filp, cmd, arg)                    // drivers/android/binder.c:5141

binder_ioctl 内联分发（非独立子函数）
  switch (cmd) {
    case BINDER_VERSION:                     -> put_user(BINDER_CURRENT_PROTOCOL_VERSION, ...)
    case BINDER_SET_MAX_THREADS:             -> copy_from_user + proc->max_threads = max_threads
    case BINDER_ENABLE_ONEWAY_SPAM_DETECTION:-> copy_from_user + proc->oneway_spam_detection_enabled = bool
  }
```

**四个核心结论**：
1. **系统调用号 29**：`bionic/libc/bionic/ioctl.cpp` 用 `va_list` 提取第 3 参数后调用隐藏汇编 stub `__ioctl`（`x8 = __NR_ioctl = 29`），陷入内核命中 `SYSCALL_DEFINE3(ioctl)`。
2. **VFS 经 `unlocked_ioctl` 直达驱动**：`do_vfs_ioctl()` 遇到非标准文件控制命令返回 `-ENOIOCTLCMD`，外层立即转调 `vfs_ioctl()` → `filp->f_op->unlocked_ioctl`（已在 `misc_open` 替换为 `binder_ioctl`）。
3. **严格的分层初始化时序**：三个 `ioctl` 严格发生在 `open()` 之后、`mmap()` 之前——先建连接（`open`）→ 再验协议（`VERSION`）→ 再配参数（`MAX_THREADS` / `ONEWAY_SPAM`）→ 最后建数据通道（`mmap`）。
4. **内联处理风格**：这三个初始化命令逻辑简洁，均直接内联在 `binder_ioctl()` 的 `switch-case` 分支中，没有额外拆分子函数。

---

## 6.2 `ProcessState::open_driver()` 的三道初始化 `ioctl`

在 `AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp` 中，拿到 `fd` 后立即执行三次配置：

```cpp
/* AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp */
int vers = 0;
status_t result = ioctl(fd, BINDER_VERSION, &vers);
if (result == -1) {
    close(fd);
    return base::ErrnoError() << "Binder ioctl to obtain version failed";
}
if (result != 0 || vers != BINDER_CURRENT_PROTOCOL_VERSION) {
    close(fd);
    return base::Error() << "Binder driver protocol(" << vers
                         << ") does not match user space protocol("
                         << BINDER_CURRENT_PROTOCOL_VERSION << ")";
}

size_t maxThreads = DEFAULT_MAX_BINDER_THREADS;  // 默认 15
result = ioctl(fd, BINDER_SET_MAX_THREADS, &maxThreads);
if (result == -1) {
    ALOGE("Binder ioctl to set max threads failed: %s", strerror(errno));
}

uint32_t enable = DEFAULT_ENABLE_ONEWAY_SPAM_DETECTION; // 默认 1（启用）
result = ioctl(fd, BINDER_ENABLE_ONEWAY_SPAM_DETECTION, &enable);
if (result == -1) {
    ALOGE_IF(ProcessState::isDriverFeatureEnabled(
                 ProcessState::DriverFeature::ONEWAY_SPAM_DETECTION),
             "Binder ioctl to enable oneway spam detection failed: %s", strerror(errno));
}
```

**三者的职责与错误容忍分级**：

| 命令 | 职责 | 失败处理策略 | 背后的设计原因 |
| --- | --- | --- | --- |
| `BINDER_VERSION` | 协议版本握手 | **致命错误**：关闭 `fd` 并终止初始化 | 协议版本不一致会导致 `BC_`/`BR_` 结构体偏移错位，引发内存越界或安全漏洞 |
| `BINDER_SET_MAX_THREADS` | 通知驱动线程池上限（默认 15） | **非致命错误**：仅打 `ALOGE` 日志 | 驱动可按默认值继续运转，不阻塞进程启动 |
| `BINDER_ENABLE_ONEWAY_SPAM_DETECTION` | 启用异步垃圾检测 | **条件告警**：仅在驱动声明支持该特性却失败时打日志 | 兼容旧版内核（旧内核不认识此 `cmd` 返回 `-EINVAL` 属正常） |

---

## 6.3 `bionic` 封装与 ARM64 汇编 Stub

### 1. `ioctl.cpp` 可变参数规整

```cpp
/* bionic/libc/bionic/ioctl.cpp */
extern "C" int __ioctl(int, int, void *);

int ioctl(int fd, int request, ...) {
    va_list ap;
    va_start(ap, request);
    void* arg = va_arg(ap, void*);
    va_end(ap);
    return __ioctl(fd, request, arg);
}
```

与 `open()` 需要按 `O_CREAT` 决定是否读第 3 参数 `mode` 且带 `FDTRACK_CREATE` 不同，`ioctl()` 操作的是已打开的 `fd`，因此逻辑极其纯粹：提取 `void* arg`，直接透传给隐藏汇编 stub `__ioctl`（由 `SYSCALLS.TXT` 的 `int __ioctl:ioctl(int, int, void*) all` 生成）。

### 2. ARM64 寄存器映射与错误码往返

```arm64
ENTRY(__ioctl)
    mov     x8, __NR_ioctl          // x8 = 29
    svc     #0                      // EL0 → EL1
    cmn     x0, #(MAX_ERRNO + 1)    // 判定内核返回值是否为负数错误码
    cneg    x0, x0, hi              // 取反为正数写入线程局部 errno
    b.hi    __set_errno_internal    // 返回 -1
    ret
END(__ioctl)
.hidden __ioctl
```

ARM64 寄存器布局：`x0 = fd`、`x1 = cmd`、`x2 = arg`（用户态指针如 `&vers`）、`x8 = 29`，返回结果仍由 `x0` 带回。

---

## 6.4 VFS `ioctl` 分发与 `unlocked_ioctl` / `compat_ioctl` 双轨制

经 ARM64 `invoke_syscall` 查 `sys_call_table[29]` 后，进入 `fs/ioctl.c`：

```c
/* fs/ioctl.c */
SYSCALL_DEFINE3(ioctl, unsigned int, fd, unsigned int, cmd, unsigned long, arg)
{
    struct fd f = fdget(fd);                // 1. 从进程 fdtable 取回 struct file
    int error;

    if (!f.file)
        return -EBADF;

    error = security_file_ioctl(f.file, cmd, arg); // 2. SELinux / LSM 权限检查
    if (error)
        goto out;

    error = do_vfs_ioctl(f.file, fd, cmd, arg);    // 3. 尝试 VFS 通用命令（FIOCLEX/FIONBIO 等）
    if (error == -ENOIOCTLCMD)
        error = vfs_ioctl(f.file, cmd, arg);       // 4. ★ 落空则转交 filp->f_op->unlocked_ioctl

out:
    fdput(f);
    return error;
}
```

- **原生 64 位进程**：走 `filp->f_op->unlocked_ioctl` → `binder_ioctl()`。
- **兼容 32 位进程运行在 64 位内核**：走 `filp->f_op->compat_ioctl` → 内核通用函数 `compat_ptr_ioctl()`（`binder.c:6301`），把 32 位指针转成 64 位后再调 `unlocked_ioctl`，最终殊途同归汇入 `binder_ioctl()`。

---

## 6.5 `binder_ioctl()` 核心分发中心与 `_IOC` 编码规范

### 1. `_IOC` 32 位命令码编码机制

Linux `ioctl` 命令码不是随意拍脑袋的整数，而是严格按 32 位位域拼装：

```text
cmd (32 bits) = direction (2 bits) | size (14 bits) | type (8 bits) | nr (8 bits)
```

| 字段 | 位数 | 含义 | Binder 示例 |
| --- | --- | --- | --- |
| `direction` | 2 bit | 数据流向（`_IOC_NONE` / `_IOC_WRITE` / `_IOC_READ` / `_IOC_READ\|_IOC_WRITE`） | `BINDER_VERSION` 用 `_IOWR`（读写），其余两项用 `_IOW`（仅写） |
| `size` | 14 bit | 用户态传入结构体的字节数（内核用 `_IOC_SIZE(cmd)` 取出校验） | `sizeof(struct binder_version)` |
| `type` | 8 bit | 魔数字符，标识设备家族 | `'b'`（代表 Binder） |
| `nr` | 8 bit | 驱动内部命令序号 | `BINDER_SET_MAX_THREADS=5`，`BINDER_VERSION=9`，`ONEWAY_SPAM=16` |

### 2. `binder_ioctl()` 入口与前置检查

```c
/* AAOS13_kernel/common/drivers/android/binder.c:5141 */
static long binder_ioctl(struct file *filp, unsigned int cmd, unsigned long arg)
{
    int ret;
    struct binder_proc *proc = filp->private_data;  // ★ 取回 binder_open 建档的进程上下文
    struct binder_thread *thread;
    unsigned int size = _IOC_SIZE(cmd);
    void __user *ubuf = (void __user *)arg;

    binder_selftest_alloc(&proc->alloc);
    trace_binder_ioctl(cmd, arg);

    /* 错误熔断：若驱动处于 user_error 暂停调试模式，则阻塞等待 */
    ret = wait_event_interruptible(binder_user_error_wait, binder_stop_on_user_error < 2);
    if (ret)
        goto err_unlocked;

    /* 获取或懒创建当前线程的 binder_thread（挂载进 proc->threads 红黑树） */
    thread = binder_get_thread(proc);
    if (thread == NULL) {
        ret = -ENOMEM;
        goto err;
    }

    switch (cmd) {
    case BINDER_WRITE_READ:
        ret = binder_ioctl_write_read(filp, cmd, arg, thread);
        break;
    case BINDER_SET_MAX_THREADS: ...
    case BINDER_SET_CONTEXT_MGR_EXT: ...
    case BINDER_SET_CONTEXT_MGR: ...
    case BINDER_THREAD_EXIT: ...
    case BINDER_VERSION: ...
    case BINDER_ENABLE_ONEWAY_SPAM_DETECTION: ...
    default:
        ret = -EINVAL;
        goto err;
    }
    ...
}
```

> **一个常见细节**：哪怕只是查一次 `BINDER_VERSION`，`binder_ioctl()` 也会先调用 `binder_get_thread(proc)` 为当前主线程创建并登记一个 `binder_thread`。这也说明 `binder_thread` 的真正出生点在首次 `ioctl`，而不是 `binder_open()`。

---

## 6.6 三大初始化命令的内联源码逐行剖析

### 1. `BINDER_VERSION`（`_IOWR('b', 9, struct binder_version)`）

```c
/* AAOS13_kernel/common/drivers/android/binder.c */
case BINDER_VERSION: {
    struct binder_version __user *ver = ubuf;

    if (size != sizeof(struct binder_version)) { // 核对用户态头文件结构体尺寸
        ret = -EINVAL;
        goto err;
    }
    if (put_user(BINDER_CURRENT_PROTOCOL_VERSION,
                 &ver->protocol_version)) {
        ret = -EINVAL;
        goto err;
    }
    break;
}
```

- **为何用 `put_user()` 而非 `copy_to_user()`？** `put_user()` 专为单个基本标量（如 `__u32`）设计，直接走内联汇编单条写指令（仍含地址校验与异常表保护），无需先在内核栈构造临时结构体，比 `copy_to_user()` 更简洁高效。

### 2. `BINDER_SET_MAX_THREADS`（`_IOW('b', 5, __u32)`）

```c
case BINDER_SET_MAX_THREADS: {
    int max_threads;

    if (copy_from_user(&max_threads, ubuf, sizeof(max_threads))) {
        ret = -EINVAL;
        goto err;
    }
    binder_inner_proc_lock(proc);
    proc->max_threads = max_threads;
    binder_inner_proc_unlock(proc);
    break;
}
```

- **源码实证纠偏**：内核此处**并没有**对 `max_threads` 做上下限范围检查（既不检 `< 0` 也不检上限），驱动信任用户态传入值并仅做 `copy_from_user` 成功性校验。
- **默认值与特例**：`open_driver()` 默认传入 `DEFAULT_MAX_BINDER_THREADS = 15`；而 `servicemanager` 在 `main.cpp` 中紧接着调用 `ps->setThreadPoolMaxThreadCount(0)` 再次下发该命令，把 `proc->max_threads` 覆写为 **`0`**（单线程 Looper 模式，禁止驱动下发 `BR_SPAWN_LOOPER`）。`system_server` 则在启动期把它调大为 `31`。

### 3. `BINDER_ENABLE_ONEWAY_SPAM_DETECTION`（`_IOW('b', 16, __u32)`）

```c
case BINDER_ENABLE_ONEWAY_SPAM_DETECTION: {
    uint32_t enable;

    if (copy_from_user(&enable, ubuf, sizeof(enable))) {
        ret = -EFAULT;
        goto err;
    }
    binder_inner_proc_lock(proc);
    proc->oneway_spam_detection_enabled = (bool)enable;
    binder_inner_proc_unlock(proc);
    break;
}
```

- **源码实证纠偏**：在 Linux 5.15 内核源码中，此处**没有**旧资料提到的 `binder_feature_enabled()` 开关拦截，直接加 `inner_lock` 写入 `proc->oneway_spam_detection_enabled`。
- **运行时联动**：开启后，当该进程作为接收方且异步配额跌破 10%（同时单发送方 pid 占超 50 笔异步事务或超总缓冲的 1/4）时，驱动在回复给发送方的指令中夹带 **`BR_ONEWAY_SPAM_SUSPECT`**，通知 `libbinder` 打印发送方堆栈以抓捕狂刷 oneway 的肇事者（它属于诊断告警机制，不做硬限流，当前事务只要还有空间仍会成功）。

---

## 6.7 常用 Binder `ioctl` 命令全景速查

除上述三个初始化命令外，完整生命周期里还会用到以下高频 `ioctl` 命令：

| 命令码 | 方向与载体 | 核心职责 |
| --- | --- | --- |
| **`BINDER_WRITE_READ`** | `_IOWR('b', 1, struct binder_write_read)` | 通信主干：一次调用同时完成写命令（`BC_*`）与读回执/请求（`BR_*`） |
| **`BINDER_SET_MAX_THREADS`** | `_IOW('b', 5, __u32)` | 配置驱动可按需请求派生的最大 Binder 线程数 |
| **`BINDER_SET_CONTEXT_MGR`** | `_IOW('b', 7, __s32)` | 传统方式将当前进程注册为域内唯一的 Context Manager（handle=0） |
| **`BINDER_SET_CONTEXT_MGR_EXT`** | `_IOW('b', 13, struct flat_binder_object)` | 扩展方式注册 Context Manager，支持附带 `FLAT_BINDER_FLAG_TXN_SECURITY_CTX` 传递调用方 SELinux 安全上下文 |
| **`BINDER_THREAD_EXIT`** | `_IOW('b', 8, __s32)` | 线程销毁时由 `IPCThreadState` 析构发送，通知驱动释放对应 `binder_thread` |
| **`BINDER_VERSION`** | `_IOWR('b', 9, struct binder_version)` | 协议版本握手 |
| **`BINDER_FREEZE`** | `_IOW('b', 14, struct binder_freeze_info)` | 冻结/解冻目标进程 Binder 通信（Android Cached App Freezer 核心支撑） |
| **`BINDER_GET_NODE_INFO_FOR_REF`** | `_IOWR('b', 12, struct binder_node_info_for_ref)` | 查询指定句柄对应节点的强/弱引用计数（ServiceManager 5 秒监控 lazy service 的底层依赖） |
| **`BINDER_ENABLE_ONEWAY_SPAM_DETECTION`** | `_IOW('b', 16, __u32)` | 启用异步调用垃圾检测 |

---

## 6.8 延伸补完：为什么内核不能直接解引用 `__user` 指针？`copy_from_user` 的安全三重门

无论是 `binder_ioctl()` 拷贝 `bwr`/配置参数，还是 `binder_alloc_copy_user_to_buffer()` 拷贝业务载荷，内核都绝不直接写 `*ubuf`，而是必须调用 `copy_from_user()` / `put_user()`。背后有三层硬件与软件联防机制：

1. **地址空间边界校验（`access_ok()`）**：拦截恶意用户态传入的内核空间高地址指针，防止攻击者诱导内核把内核机密数据拷贝出来或篡改内核内存。
2. **ARM64 PAN（Privileged Access Never）硬件隔离**：现代 ARM64 CPU 默认开启 PAN——处于 EL1 的内核态代码**硬件禁止直接访问 EL0 用户页**。只有 `copy_from_user()` / `put_user()` 内部专门的 `ldtr` / `sttr`（非特权访存指令）或临时切换 PAN 位才能合法读写用户页，彻底杜绝内核逻辑 bug 误解引用用户指针。
3. **异常修复表（Exception Fixup Table，`__ex_table`）**：即使用户态传了一个合法范围内的空指针、已 `munmap` 野指针或在拷贝中途缺页失败，CPU 触发数据中止异常后，内核异常处理程序查 `__ex_table` 命中该条拷贝指令的修复入口——不会导致 Kernel Panic 死机，而是优雅跳转到错误分支返回未拷贝字节数（进而返回 `-EFAULT` / `-EINVAL`）。

---

## 6.9 本章小结与衔接

至此，**模块二（驱动初始化与 `open`/`mmap`/`ioctl` 全链路）**全部闭环！你已经彻底掌握了任意一个 Android 进程接入 Binder 驱动的底层四步曲：`binder_init` 修路 → `open` 建 `binder_proc` → 三次 `ioctl` 验协议配参数 → `mmap` 建 1 MB 只读接收窗口。

接下来进入**模块三（服务大管家与 Native/JNI/Java 跨层架构）**。第一站就是整个 Android 系统最早走完上述四步曲、并抢下 `handle = 0` 王座的核心守护进程——[07. ServiceManager 全链路源码剖析：handle=0 守护进程的诞生与运转](07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转.md)。

---

[← 上一篇：05-mmap与一次拷贝全链路：从VMA建档到双重映射真相](05-mmap与一次拷贝全链路：从VMA建档到双重映射真相.md) | [返回总目录](README.md) | [下一篇：07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转 →](07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转.md)
