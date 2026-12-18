# 04. `open` 全链路源码剖析：从 `ProcessState` 到 `binder_open`

> **开篇定位**：用户态代码里看似平平无奇的一行 `open("/dev/binder", O_RDWR | O_CLOEXEC)`，背后横跨了 `libbinder`、`bionic` 汇编 stub、ARM64 EL0→EL1 硬件异常向量、内核 `sys_call_table` 防侧信道查表、VFS 路径解析、`misc_open` 二级路由劫持以及 `binder_open()` 进程建档七大关口。本篇以 `servicemanager` 与普通进程的共同入口 `ProcessState::open_driver()` 为起点，按真实 CPU 执行顺序逐行打通整条源码链路。

![open("/dev/binder") 全链路源码剖析：从用户态 EL0 到 binder_open](images/04-open-syscall-chain.png)

---

## 4.1 全链路总览与四个核心结论

先看整条执行链路的全景视图：

```text
用户态 (EL0)
  ProcessState::open_driver()
    -> open("/dev/binder", O_RDWR | O_CLOEXEC)
    -> bionic::open()                           // bionic/libc/bionic/open.cpp
    -> __openat(AT_FDCWD, "/dev/binder", flags, 0)
    -> mov x8, __NR_openat (=56); svc #0        // syscalls-arm64.S

内核态 (EL1：ARM64 异常向量与 syscall 路由)
  vectors + 0x400 (kernel_ventry 0, t, 64, sync) // arch/arm64/kernel/entry.S
    -> el0t_64_sync (kernel_entry 压栈 pt_regs)
    -> el0t_64_sync_handler()                   // arch/arm64/kernel/entry-common.c
    -> el0_svc()
    -> do_el0_svc()                             // arch/arm64/kernel/syscall.c
    -> el0_svc_common()
    -> invoke_syscall()                         // array_index_nospec 查 sys_call_table[56]

内核态 (VFS → 杂项设备 → Binder 驱动)
    -> __arm64_sys_openat() -> SYSCALL_DEFINE4(openat) // fs/open.c
    -> do_sys_open() -> do_sys_openat2()        // getname + get_unused_fd_flags
    -> do_filp_open() -> path_openat()          // alloc_empty_file + link_path_walk
    -> do_open() -> vfs_open() -> do_dentry_open()
    -> misc_open()                              // drivers/char/misc.c：replace_fops 劫持
    -> binder_open()                            // drivers/android/binder.c：建 binder_proc

返回路径
  binder_open() 返回 0
    -> VFS fd_install(fd, file)                 // 正式绑定整数 fd 与 struct file
    -> eret 降级回 EL0，x0 携带 fd 返回用户态
    -> 继续 3 次 ioctl() 配置 + mmap() 映射接收缓冲区
```

**四个必须先钉死的结论**：
1. **用户态调 `open()`，内核实际执行 `openat()`**：`bionic` 用 `__openat(AT_FDCWD, ...)` 统一实现 `open()`，在 ARM64 上系统调用号为 `56`。
2. **传统 `/dev/binder` 节点不是 VFS 直达 `binder_open()`**：而是 `VFS → misc_open() → binder_open()` 的二级多态转发（现代 `binderfs` 则经 `nodp->i_private` 直接识别）。
3. **整数 `fd` 不是 `binder_open()` 创建的**：`fd` 早在 VFS 层 `get_unused_fd_flags()` 就已预留，`binder_open()` 只负责初始化内核进程上下文 `binder_proc`。
4. **`binder_open()` 最核心的产物是 `filp->private_data = proc`**：后续 `ioctl()`、`mmap()`、`release()` 全部依靠这句对 VFS `struct file` 的上下文绑定续上进程状态。

---

## 4.2 用户态入口：`ProcessState::open_driver()`

在 `AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp` 中，`ProcessState` 构造时首先调用 `open_driver()` 打开驱动节点：

```cpp
/* AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp */
static base::Result<int> open_driver(const char* driver) {
    int fd = open(driver, O_RDWR | O_CLOEXEC);
    if (fd < 0) {
        return base::ErrnoError() << "Opening '" << driver << "' failed";
    }

    int vers = 0;
    status_t result = ioctl(fd, BINDER_VERSION, &vers);
    // ... 版本握手校验 ...

    size_t maxThreads = DEFAULT_MAX_BINDER_THREADS;
    result = ioctl(fd, BINDER_SET_MAX_THREADS, &maxThreads);
    // ... 告知驱动线程池上限（默认 15）...

    uint32_t enable = DEFAULT_ENABLE_ONEWAY_SPAM_DETECTION;
    result = ioctl(fd, BINDER_ENABLE_ONEWAY_SPAM_DETECTION, &enable);
    // ... 开启 oneway 垃圾检测 ...

    return fd;
}
```

**`open()` 三个关键入参语义**：
- **`driver = "/dev/binder"`**：指定要连接的 Binder 隔离域（也可为 `/dev/vndbinder` 或 `/dev/hwbinder`）。
- **`O_RDWR`**：读写模式，因为后续既要通过 `ioctl` 向驱动写命令，也要从驱动读回执与事务。
- **`O_CLOEXEC`**：进程执行 `exec()` 替换新映像时自动关闭该 `fd`，严防父进程的 Binder 驱动上下文泄漏进新程序。

> 注意时序：`open()` 只建立驱动入口并拿到 `fd`；协议版本握手与运行参数配置由紧随其后的三个 `ioctl()` 完成（[06 篇](06-ioctl全链路源码剖析：初始化三命令与内核分发中心.md)），接收缓冲区由随后构造函数体内的 `mmap()` 建立（[05 篇](05-mmap与一次拷贝全链路：从VMA建档到双重映射真相.md)）。

---

## 4.3 `bionic` 封装与汇编 Stub 生成机制

用户态 C++ 代码无法直接调用内核函数，必须先进入 Android 的 C 标准库 **`bionic`**。`bionic` 不关心任何 Binder 业务，只做两件事：**规整参数**、**按 ABI 约定触发 `svc #0`**。

### 1. `open.cpp` 预处理

```cpp
/* bionic/libc/bionic/open.cpp */
extern "C" int __openat(int, const char*, int, int);

int open(const char* pathname, int flags, ...) {
    mode_t mode = 0;

    if (needs_mode(flags)) {
        va_list args;
        va_start(args, flags);
        mode = static_cast<mode_t>(va_arg(args, int));
        va_end(args);
    }

    return FDTRACK_CREATE(
        __openat(AT_FDCWD, pathname, force_O_LARGEFILE(flags), mode));
}
```

对于 `open("/dev/binder", O_RDWR | O_CLOEXEC)`：
- 未携带 `O_CREAT` / `O_TMPFILE`，`needs_mode(flags)` 返回 `false`，`mode` 保持为 `0`。
- `force_O_LARGEFILE(flags)` 补充大文件标志。
- 调用底层符号 `__openat(AT_FDCWD, ...)`，返回后再由 `FDTRACK_CREATE` 宏登记文件描述符泄漏追踪。

### 2. `__openat` 的构建期三层映射架构

你在代码里搜不到 `__openat` 的 C 函数实现，因为它是在 **Android 编译期自动生成的汇编 stub**：
1. **`bionic/libc/SYSCALLS.TXT` 声明层**：
   ```text
   int __openat:openat(int, const char*, int, mode_t) all
   ```
   含义：用户态导出符号 `__openat`，映射内核系统调用 `openat`，覆盖全部架构（`all`）。
2. **`gensyscalls.py` 代码生成层**：Soong 构建时解析 `SYSCALLS.TXT`，生成各架构汇编文件（如 `syscalls-arm64.S`）。对于双下划线开头的内部符号，脚本自动追加 `.hidden` 伪指令——这意味着 `__openat` 仅在构建 `libc` 时内部静态链接，不会暴露到 `libc.so` 动态符号表。
3. **`open.cpp` 前向声明与调用层**：`extern "C" int __openat(int, const char*, int, int);`（末尾 `mode_t` 与 `int` 在 ARM64 寄存器 ABI 上完全兼容，均走整型寄存器 `x3`）。

### 3. ARM64 汇编 Stub 与 AAPCS64 寄存器传参

真实生成的 ARM64 汇编 stub 如下：

```arm64
ENTRY(__openat)
    mov     x8, __NR_openat         // 将系统调用号 56 装入 x8
    svc     #0                      // 触发同步异常：EL0 → EL1

    cmn     x0, #(MAX_ERRNO + 1)    // 检查内核返回值是否落入 [-4095, -1] 负错误码区间
    cneg    x0, x0, hi              // 若是错误码，取反为正数 errno
    b.hi    __set_errno_internal    // 写入线程局部 errno 并向调用方返回 -1

    ret                             // 成功时直接返回 x0 中的非负 fd
END(__openat)
.hidden __openat
```

**四个关键底层问答（AAPCS64 调用约定）**：
- **为什么用寄存器传参而不是压栈？** 寄存器位于 CPU 内部、直连 ALU，单周期访问；ARM64 拥有 31 个 64 位通用寄存器（`x0`–`x30`），AAPCS64 规定 `x0`–`x7` 专用于传递前 8 个参数，同时 `x0` 复用为返回值寄存器。
- **`__openat` 的 4 个参数如何映射？**
  - `x0` = `AT_FDCWD`（相对路径以当前工作目录为基准；`/dev/binder` 是绝对路径时忽略此基准）
  - `x1` = `"/dev/binder"` 字符串的用户态虚拟地址
  - `x2` = `O_RDWR | O_CLOEXEC | O_LARGEFILE`
  - `x3` = `0`（`mode`）
- **为什么系统调用号必须装进 `x8`？** `svc #0` 跨特权级切换后，内核无法通过函数名得知用户态请求何种服务。Linux ARM64 ABI 硬性规定 `x8` 存放系统调用号（`__NR_openat = 56`），供内核直接作为 `sys_call_table` 数组下标分发。
- **错误码为何要经 `cmn` / `cneg` 转换？** Linux 内核约定成功返回非负值、失败返回负数错误码（如 `-ENOENT`）；而 POSIX C 库要求失败返回 `-1` 并设置线程局部变量 `errno`，汇编 stub 就在返回用户态的最后一步完成这一转换。

---

## 4.4 跨越特权级边界：从 `svc #0` 到内核 C 语言的硬件跃迁

执行 `svc #0` 是用户态（EL0）与内核态（EL1）的物理分水岭。硬件瞬间完成三件事：
1. 将特权级由 **EL0 提升至 EL1**，挂起用户态指令流。
2. 将异常原因写入异常综合寄存器 **`esr_el1`**，其中高 6 位 EC 字段由硬件置为 `ESR_ELx_EC_SVC64`（`0x15`），表明这是一次 64 位用户态合法系统调用。
3. 读取向量基址寄存器 **`vbar_el1`**，加上 ARM64 规范硬编码的 **EL0 64 位同步异常偏移 `0x400`**，强制跳转到绝对地址 `vbar_el1 + 0x400` 执行内核汇编。

### 1. 全局异常向量表 `vectors` 与 `kernel_ventry` 跳板

```arm64
/* AAOS13_kernel/common/arch/arm64/kernel/entry.S:505 */
SYM_CODE_START(vectors)
    /* 0x000 ~ 0x380：EL1 自身异常等前 8 个槽位（每槽固定 0x80 = 128 字节，最多 32 条指令） */
    ...
    /* 第 8 个槽位（8 * 0x80 = 0x400）：64 位用户态 EL0 触发的同步异常 */
    kernel_ventry   0, t, 64, sync          // ★ 精准命中 0x400 ~ 0x47F
    kernel_ventry   0, t, 64, irq           // 0x480 ~ 0x4FF：EL0 硬件中断
    ...
SYM_CODE_END(vectors)
```

两个极易困惑的汇编宏本质：
- **`SYM_CODE_START(vectors)` 的对齐闭环**：CPU 硬件根本不认识 `vectors` 名字，只认 `vbar_el1` 里存的地址，且硬件要求 `vbar_el1` 低 11 位全 0（**2 KB 对齐**）。`SYM_CODE_START` 展开 `.align 11` 与 `.global vectors`，内核启动 `setup_arch` 时把该全局符号地址经 `msr vbar_el1, x0` 写入硬件寄存器，形成闭环。
- **`kernel_ventry 0, t, 64, sync` 弹射跳板**：参数依次代表 `EL0`、`SP_EL0` 线程模式、`64 位`、`同步异常`。由于每个异常槽位只有 128 字节（32 条指令），不可能塞下完整系统调用逻辑，该宏调整栈指针预留 `PT_REGS_SIZE` 后立即用无条件跳转 **`b el0t_64_sync`** 把执行流弹射到广阔的外部代码段。

### 2. `entry_handler` 宏动态拼接与 `kernel_entry` 现场压栈

`el0t_64_sync` 在源码里直接搜不到，它是由 `entry_handler` 宏在编译期拼接生成的（`entry.S:558`）：

```arm64
/* AAOS13_kernel/common/arch/arm64/kernel/entry.S:558 */
.macro entry_handler el:req, ht:req, regsize:req, label:req
SYM_CODE_START_LOCAL(el\el\ht\()_\regsize\()_\label)
        kernel_entry \el, \regsize          // stp 指令将 x0~x30、pc、pstate 压入内核栈形成 pt_regs
        mov     x0, sp                      // 按 AAPCS64 把 pt_regs 指针作为第 1 参数放入 x0
        bl      el\el\ht\()_\regsize\()_\label\()_handler  // 跳转 C 函数 el0t_64_sync_handler
        .if \el == 0
        b       ret_to_user                 // ldp 出栈恢复现场 + eret 返回 EL0
        .else
        b       ret_to_kernel
        .endif
SYM_CODE_END(el\el\ht\()_\regsize\()_\label)
.endm

entry_handler   0, t, 64, sync              // 展开生成 el0t_64_sync
```

> **调试验证技巧**：在 `el0t_64_sync_handler(struct pt_regs *regs)` 入口，可打印 `regs->regs[0]`–`regs->regs[8]` 核对是否与进入 `svc #0` 前用户态寄存器完全一致；在 `invoke_syscall()` 中验证 `scno == 56`，即可确认汇编到 C 语言的跨界交接无误。

---

## 4.5 内核 Syscall 路由解析（ARM64 架构翻译层）

为什么不直接从汇编跳到 `sys_openat`，而要经过 5 个 C 函数层层转发？原因有二：**软硬件解耦**（VFS 与 Binder 驱动是跨架构代码，不认 ARM64 `x8` 寄存器）与**安全防御审计**（越界防 Spectre、备份 `orig_x0`、RCU/Lockdep 上下文切换）。

核心链路位于 `arch/arm64/kernel/entry-common.c` 与 `arch/arm64/kernel/syscall.c`：

### 1. 异常鉴别与上下文审计：`el0t_64_sync_handler` → `el0_svc`

```c
/* arch/arm64/kernel/entry-common.c */
asmlinkage void noinstr el0t_64_sync_handler(struct pt_regs *regs)
{
    unsigned long esr = read_sysreg(esr_el1);
    switch (ESR_ELx_EC(esr)) {
    case ESR_ELx_EC_SVC64:          // 确认是合法的 64 位系统调用（0x15）
        el0_svc(regs);
        break;
    ...
    }
}

static void noinstr el0_svc(struct pt_regs *regs)
{
    enter_from_user_mode(regs);     // 切换 RCU / Lockdep 内核态上下文
    cortex_a76_erratum_1463225_svc_handler();
    do_el0_svc(regs);
    exit_to_user_mode(regs);
}
```

### 2. 提取调用号与现场保全：`do_el0_svc` → `el0_svc_common`

```c
/* AAOS13_kernel/common/arch/arm64/kernel/syscall.c:178 */
void do_el0_svc(struct pt_regs *regs)
{
    sve_user_discard();             // 清理 SVE 矢量寄存器状态
    el0_svc_common(regs, regs->regs[8], __NR_syscalls, sys_call_table);
}

/* AAOS13_kernel/common/arch/arm64/kernel/syscall.c:81 */
static void el0_svc_common(struct pt_regs *regs, int scno, int sc_nr,
                           const syscall_fn_t syscall_table[])
{
    regs->orig_x0 = regs->regs[0];  // ★ 备份原始第 1 参数，防止被返回值覆盖（支撑重启与 ptrace/strace）
    regs->syscallno = scno;
    local_daif_restore(DAIF_PROCCTX); // 重新开启本地中断（后续 VFS 可能阻塞/IO，绝不能关中断跑）
    invoke_syscall(regs, scno, sc_nr, syscall_table);
}
```

### 3. 防 Spectre 查表与编译期固化：`invoke_syscall`

```c
/* AAOS13_kernel/common/arch/arm64/kernel/syscall.c:41 */
static void invoke_syscall(struct pt_regs *regs, unsigned int scno,
                           unsigned int sc_nr,
                           const syscall_fn_t syscall_table[])
{
    long ret;
    add_random_kstack_offset();

    if (scno < sc_nr) {
        syscall_fn_t syscall_fn;
        /* array_index_nospec：通过位掩码/屏障堵死 CPU 分支预测导致的 Spectre v1 侧信道越界读 */
        syscall_fn = syscall_table[array_index_nospec(scno, sc_nr)];
        ret = __invoke_syscall(regs, syscall_fn);
    } else {
        ret = do_ni_syscall(regs, scno);
    }

    syscall_set_return_value(current, regs, 0, ret);
    choose_random_kstack_offset(get_random_int() & 0x1FF);
}
```

> **深度释疑：`__arm64_sys_openat` 是何时放进 `sys_call_table[56]` 的？**
> 不是开机动态注册的，而是**内核编译期通过 C99 数组指定初始化器固化进 `vmlinux` 的**。`include/uapi/asm-generic/unistd.h` 声明 `#define __NR_openat 56` 与 `__SYSCALL(__NR_openat, sys_openat)`；而 `arch/arm64/kernel/sys.c` 重定义 `#define __SYSCALL(nr, sym) [nr] = __arm64_##sym,` 后再 `#include <asm/unistd.h>`，预处理器直接展开为 `[56] = __arm64_sys_openat,`，运行期 $O(1)$ 查表零开销。

---

## 4.6 VFS 虚拟文件系统打开流程

至此执行流彻底摆脱 ARM64 硬件束缚，进入跨架构通用 VFS 层（`fs/open.c`、`fs/namei.c`）。本阶段严格区分三个对象：**整数 `fd`**（进程句柄表索引）、**`struct file`**（内核已打开文件实例）、**`inode`/`dentry`**（文件系统节点与目录项）。

### 1. `SYSCALL_DEFINE4(openat)` 三层宏防污染机制

```c
/* fs/open.c */
SYSCALL_DEFINE4(openat, int, dfd, const char __user *, filename, int, flags,
                umode_t, mode)
{
    if (force_o_largefile())
        flags |= O_LARGEFILE;
    return do_sys_open(dfd, filename, flags, mode);
}
```

`arch/arm64/include/asm/syscall_wrapper.h` 中的 `__SYSCALL_DEFINEx` 宏将其展开为**三层嵌套包裹**：
1. `__arm64_sys_openat(const struct pt_regs *regs)`（查表真正命中的外层“皮”）：把 `regs->regs[0..3]` 解包为参数。
2. `__se_sys_openat(long dfd, long filename, long flags, long mode)`：先全部用 64 位 `long` 接收再强制向下转型为目标类型，彻底掐断 CVE-2009-0029 类寄存器高位垃圾污染漏洞。
3. `__do_sys_openat(...)`（断头拼接法拼上大括号里的业务代码）：执行 `do_sys_open()`。

### 2. 预留 `fd` 与防 TOCTOU 路径拷贝：`do_sys_open` → `do_sys_openat2`

```c
/* fs/open.c */
long do_sys_open(int dfd, const char __user *filename, int flags, umode_t mode)
{
    struct open_how how = build_open_how(flags, mode);
    return do_sys_openat2(dfd, filename, &how);
}

static long do_sys_openat2(int dfd, const char __user *filename,
                           struct open_how *how)
{
    struct open_flags op;
    int fd = build_open_flags(how, &op);   // ⚠ 复用陷阱：此处仅校验标志，返回 0 或负错误码，尚未分配 fd！
    struct filename *tmp;

    if (fd)
        return fd;

    tmp = getname(filename);               // ① 将 "/dev/binder" 拷贝至内核空间，防用户态并发篡改（TOCTOU）
    if (IS_ERR(tmp))
        return PTR_ERR(tmp);

    fd = get_unused_fd_flags(how->flags);  // ② ★ 真正从进程 fdtable 预留空闲整数 fd（如 fd=3）
    if (fd >= 0) {
        struct file *f = do_filp_open(dfd, tmp, &op);  // ③ 解析路径并触发底层驱动 open
        if (IS_ERR(f)) {
            put_unused_fd(fd);
            fd = PTR_ERR(f);
        } else {
            fsnotify_open(f);
            fd_install(fd, f);             // ④ ★ 绑定 fd 与已注入 binder_proc 的 struct file
        }
    }
    putname(tmp);
    return fd;
}
```

### 3. 路径解析与操作集绑定：`path_openat` → `do_dentry_open`

- `do_filp_open()` 初始化路径查找上下文 `struct nameidata nd`，调用 `path_openat()`。
- `path_openat()` 先用 `alloc_empty_file()` 分配空白 `struct file`，再用 `path_init()` + `link_path_walk()` + `open_last_lookups()` 沿目录树逐级找到 `/dev/binder` 的 `dentry` 和 `inode`，随后进入 `do_open()`。
- `do_open()` 先用 `may_open()` 做 DAC/MAC 权限鉴权，通过后调用 `vfs_open()` → `do_dentry_open()`：

```c
/* fs/open.c */
static int do_dentry_open(struct file *f, struct inode *inode,
                          int (*open)(struct inode *, struct file *))
{
    f->f_inode = inode;
    f->f_mapping = inode->i_mapping;
    f->f_op = fops_get(inode->i_fop);      // 提取设备默认操作集（传统节点为 misc_fops）
    if (!open)
        open = f->f_op->open;
    if (open) {
        error = open(inode, f);            // 传统路径命中 misc_open()
        if (error)
            goto cleanup_all;
    }
    f->f_mode |= FMODE_OPENED;
    ...
}
```

---

## 4.7 `misc_open()`：杂项设备二级路由劫持

传统 `/dev/binder` 的 `inode` 主设备号是 `10`（`MISC_MAJOR`），因此 `do_dentry_open()` 调进的是 `drivers/char/misc.c:100` 的 `misc_open()`：

```c
/* AAOS13_kernel/common/drivers/char/misc.c:100 */
static int misc_open(struct inode *inode, struct file *file)
{
    int minor = iminor(inode);             // 1. 提取次设备号
    struct miscdevice *c;
    const struct file_operations *new_fops = NULL;

    mutex_lock(&misc_mtx);
    list_for_each_entry(c, &misc_list, list) {
        if (c->minor == minor) {           // 2. 在全局 misc_list 中反查到 binder_device->miscdev
            new_fops = fops_get(c->fops);  //    取出 &binder_fops
            break;
        }
    }
    ...
    file->private_data = c;                // 3. ★ 后门传参：把 miscdevice* 暂存进 private_data
    replace_fops(file, new_fops);          // 4. ★ 偷天换日：永久将 file->f_op 替换为 binder_fops
    if (file->f_op->open)
        err = file->f_op->open(inode, file); // 5. ★ 跃迁至真正的 binder_open()
    mutex_unlock(&misc_mtx);
    return err;
}
```

这段代码的两个精妙之处：
1. **一次性操作集替换（`replace_fops`）**：自这一刻起，`file->f_op` 永久变为 `binder_fops`。后续所有 `ioctl`、`mmap`、`poll`、`release` 都直达 Binder 驱动，零代理损耗。
2. **私货传递（`file->private_data = c`）**：把 `miscdevice*` 塞进 `private_data`，让下游 `binder_open()` 能通过 `container_of` 精准反推出是 `/dev/binder`、`/dev/vndbinder` 还是 `/dev/hwbinder`。

---

## 4.8 Binder 驱动建档：`binder_open()` 七步全拆解

执行流终于进入 `AAOS13_kernel/common/drivers/android/binder.c:5426`：

```c
/* AAOS13_kernel/common/drivers/android/binder.c:5426 */
static int binder_open(struct inode *nodp, struct file *filp)
{
    struct binder_proc *proc;
    struct binder_device *binder_dev;

    /* 1. 分配并清零进程级总控容器 binder_proc，初始化双层细粒度自旋锁与队列 */
    proc = kzalloc(sizeof(*proc), GFP_KERNEL);
    if (proc == NULL)
        return -ENOMEM;
    spin_lock_init(&proc->inner_lock);
    spin_lock_init(&proc->outer_lock);
    get_task_struct(current->group_leader);

    /* 2. 固化进程真实身份与 open 时刻安全凭证（防子线程冒名与运行期提权） */
    proc->tsk = current->group_leader;
    proc->cred = get_cred(filp->f_cred);
    INIT_LIST_HEAD(&proc->todo);
    init_waitqueue_head(&proc->freeze_wait);

    /* 3. 记录默认调度策略与优先级基线（供后续事务优先级继承后精准恢复） */
    if (binder_supported_policy(current->policy)) {
        proc->default_priority.sched_policy = current->policy;
        proc->default_priority.prio = current->normal_prio;
    } else {
        proc->default_priority.sched_policy = SCHED_NORMAL;
        proc->default_priority.prio = NICE_TO_PRIO(0);
    }

    /* 4. 确定所属 Binder 隔离域（兼容 binderfs 与传统 misc 两条路径） */
    if (is_binderfs_device(nodp)) {
        binder_dev = nodp->i_private;
    } else {
        binder_dev = container_of(filp->private_data,
                                  struct binder_device, miscdev);
    }
    refcount_inc(&binder_dev->ref);
    proc->context = &binder_dev->context;

    /* 5. 初始化缓冲区分配器元数据（注意：此刻尚未分配任何物理页！） */
    binder_alloc_init(&proc->alloc);

    binder_stats_created(BINDER_STAT_PROC);
    proc->pid = current->group_leader->pid;
    INIT_LIST_HEAD(&proc->delivered_death);
    INIT_LIST_HEAD(&proc->waiting_threads);

    /* 6. ★ 核心劫持：将 binder_proc 绑定到 struct file 私有数据 */
    filp->private_data = proc;

    /* 7. 挂入全局 binder_procs 哈希链表（供调试节点遍历监控） */
    mutex_lock(&binder_procs_lock);
    hlist_add_head(&proc->proc_node, &binder_procs);
    mutex_unlock(&binder_procs_lock);

    return 0;
}
```

**三个必须厘清的逻辑边界（`binder_open` 刻意没做什么？）**：
1. **没有创建整数 `fd`**：`fd` 早已由 VFS 层的 `get_unused_fd_flags()` 预留。
2. **没有创建 `binder_thread` 与线程池**：线程对象延后到首次 `ioctl` 时由 `binder_get_thread()` 按需懒创建。
3. **没有分配共享内存与物理页**：`binder_alloc_init()` 只初始化了链表和锁，接收缓冲区的映射必须等待紧随其后的 `mmap()` 系统调用。

---

## 4.9 返回路径与后续链路跃迁

`binder_open()` 返回 `0` 后，执行流沿调用栈回退至 `do_sys_openat2()`：
1. **`fd_install(fd, f)`**：将当前进程打开文件表 `current->files->fdt` 中索引为 `fd` 的槽位指向 `struct file *f`。自此，用户态的整数 `fd` 与内核的 `binder_proc` 完成强绑定。
2. **返回 EL0**：汇编执行 `ret_to_user` 恢复 `pt_regs`、`eret` 降级回 EL0，把 `fd` 经 `x0` 交还给 `ProcessState::open_driver()`。
3. **因果闭环**：
   - 紧随其后的 3 次 `ioctl(fd, ...)` 经 `fdget(fd)` 找回同一个 `struct file` 和 `filp->private_data`（`proc`），完成协议握手与参数配置；
   - 紧随其后的 `mmap(nullptr, BINDER_VM_SIZE, ..., fd, 0)` 同样依靠 `filp->private_data` 找回 `proc`，进而调用 `binder_alloc_mmap_handler(&proc->alloc, vma)` 打通一次拷贝的数据通道！

---

## 4.10 本章小结与衔接

`open("/dev/binder")` 的全部使命就是：**把一个无状态的文件描述符，变成直通本进程内核容器 `binder_proc` 的唯一凭据**。

拿到凭据并配好参数后，进程立刻发起了整个 Binder 性能神话的基石——`mmap()`。下一篇（[05. mmap 与一次拷贝全链路：从 VMA 建档到双重映射真相](05-mmap与一次拷贝全链路：从VMA建档到双重映射真相.md)）将彻底拆解 1 MB 虚拟窗口、Guard Page、只读防 TOCTOU、`binder_vm_fault` 禁缺页、best-fit 切割、LRU 复用以及 `kmap` + `vm_insert_page` 双重映射的终极真相！

---

[← 上一篇：03-Binder驱动初始化：从device_initcall到misc_register](03-Binder驱动初始化：从device_initcall到misc_register.md) | [返回总目录](README.md) | [下一篇：05-mmap与一次拷贝全链路：从VMA建档到双重映射真相 →](05-mmap与一次拷贝全链路：从VMA建档到双重映射真相.md)
