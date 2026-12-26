# Binder open 全链路

> 以 Android 13 的 `ProcessState::open_driver()` 与 Linux 5.15 ARM64 内核为例，按执行时序拆解 `open("/dev/binder", O_RDWR | O_CLOEXEC)` 从用户态进入 Bionic、跨越 ARM64 异常边界、穿透 VFS 与杂项设备路由、落入 `binder_open` 建档并完成 `fd_install`、再衔接到 `ioctl` 与 `mmap` 的全过程。

**Q1: [learning] Binder 设备 open 的完整执行链路是什么？**

用户态进程经 libbinder 调用 `open("/dev/binder", O_RDWR | O_CLOEXEC)`，通过 Bionic 转发为 `openat` 系统调用并触发 `svc #0` 陷入内核；ARM64 异常入口查系统调用表进入 VFS 路径解析，再经 `misc_open`（或 binderfs）分派到 `binder_open` 创建 `binder_proc`，最后由 VFS 绑定 `fd` 返回用户态。

```text
用户态   ProcessState::open_driver → bionic open → __openat → svc #0
内核入口 el0t_64_sync → el0t_64_sync_handler → el0_svc → do_el0_svc
         → el0_svc_common → invoke_syscall → __arm64_sys_openat
VFS 层   do_sys_open → do_sys_openat2 → do_filp_open → path_openat
         → do_open → vfs_open → do_dentry_open
驱动层   misc_open（传统设备节点）→ binder_open（创建 binder_proc 写入 private_data）
返回与续接 fd_install(fd, file) → 返回 fd → ioctl 配置 → mmap → binder_mmap
```

整条链路有四个最容易混淆的核心结论。

1. **接口转换**：用户态调用 `open`，但内核实际处理的是 `openat`，由 Bionic 用 `__openat(AT_FDCWD, ...)` 统一转发。
2. **二级路由**：传统 `/dev/binder` 节点并非由 VFS 直达 `binder_open`，而是先进入 `misc_open` 替换操作表后再跳转。
3. **职责边界**：返回给用户态的整数 `fd` 由 VFS 预留并安装，`binder_open` 只负责初始化驱动内部进程上下文。
4. **上下文枢纽**：`binder_open` 把新建的 `binder_proc` 存入 `filp->private_data`，后续 `ioctl`、`mmap` 与 `release` 均靠它找回进程状态。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、`bionic/libc/bionic/open.cpp`，Linux 5.15 `arch/arm64/kernel/`、`fs/open.c`、`drivers/char/misc.c`、`drivers/android/binder.c`。

**Q2: [learning] 进程在何时通过什么入口打开 Binder 设备？**

使用 libbinder 的进程在首次初始化 `ProcessState` 单例时，于构造函数中调用 `open_driver` 打开目标 Binder 设备。客户端与服务端进程均共用该入口，初始化后的 `ProcessState` 实例在进程内复用。

1. **常规入口**：业务或框架代码调用 `ProcessState::self()`，默认打开 `/dev/binder`。
2. **指定设备入口**：如 `servicemanager`、`vndservicemanager` 等进程调用 `ProcessState::initWithDriver(driver)`，在单次初始化逻辑内显式传入驱动路径。
3. **打开时机**：由进程首次触发 `ProcessState` 构造决定，打开设备本身不会自动启动 Binder 线程池。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp` 的 `self`、`init`、`initWithDriver` 与 `ProcessState` 构造函数。

**Q3: [learning] ProcessState 传入的设备路径如何决定 Binder 通信域？**

设备路径指向内核中某个具体的 Binder 设备节点，该设备持有的 `binder_context` 决定本次打开归属哪个通信域。不同通信域的 ServiceManager 入口与服务节点表彼此隔离。

1. **Framework 域**：打开 `/dev/binder`，用于应用与系统服务通信。
2. **Vendor 域**：打开 `/dev/vndbinder`，用于厂商进程之间通信。
3. **内核绑定**：驱动在 `binder_open` 阶段取出目标设备对应的 `binder_device`，把 `proc->context` 指向该设备的 `context`。

依据：Android 13 `ProcessState.cpp` 的 `initWithDriver`，Linux 5.15 `drivers/android/binder.c` 的 `binder_open`。

**Q4: [learning] open 打开 Binder 设备时为什么传入 O_RDWR 和 O_CLOEXEC？**

`O_RDWR` 表示以读写方式打开设备以满足双向控制与数据收发，`O_CLOEXEC` 保证进程成功执行 `exec` 替换程序映像时自动关闭该 `fd`，避免旧进程的 Binder 句柄泄露给新程序。

1. **O_RDWR 的必要性**：后续 `ioctl` 既要向驱动写入事务与控制命令，也要从驱动读取回复和状态指令。
2. **O_CLOEXEC 的边界**：`fork` 本身仍会继承父进程的文件描述符，`O_CLOEXEC` 只在后续成功调用 `exec` 族函数时生效。

依据：Android 13 `ProcessState.cpp` 的 `open_driver`，Linux 5.15 `fs/open.c`。

**Q5: [learning] open_driver 拿到 fd 后为什么要连续执行三次 ioctl？**

`open` 只建立当前进程与驱动的连接入口，协议版本核对与运行参数配置必须在拿到 `fd` 后通过三次 `ioctl` 补齐。

1. **协议版本握手**：调用 `ioctl(fd, BINDER_VERSION, &vers)`，要求内核写回协议号并与用户态 `BINDER_CURRENT_PROTOCOL_VERSION` 比对一致。
2. **设置最大线程数**：调用 `ioctl(fd, BINDER_SET_MAX_THREADS, &maxThreads)`，默认设为 `DEFAULT_MAX_BINDER_THREADS`（15），供驱动决定何时下发 `BR_SPAWN_LOOPER`。
3. **启用异步防泛洪**：调用 `ioctl(fd, BINDER_ENABLE_ONEWAY_SPAM_DETECTION, &enable)`，默认开启以检测恶意或失控的高频 oneway 调用。

特殊进程可在初始化后覆盖默认配置，例如 `servicemanager` 会随后调用 `setThreadPoolMaxThreadCount(0)` 将最大派生线程数改为 0。

依据：Android 13 `ProcessState.cpp` 的 `open_driver`，`frameworks/native/cmds/servicemanager/main.cpp`。

**Q6: [learning] open_driver 和 ProcessState 构造中不同阶段失败时如何处理？**

驱动打开或协议版本握手失败属于致命错误，会关闭 `fd` 并导致 `ProcessState` 构造失败退出；线程上限与 oneway 检测两个 `ioctl` 失败仅记错误日志，不中断初始化。

1. **open 失败**：`open_driver` 直接返回 `ErrnoError`，无法建立 Binder 入口。
2. **版本握手失败**：`BINDER_VERSION` 调用失败或版本号不匹配时，先 `close(fd)` 再返回错误，Android 13 的 `ProcessState` 构造在驱动初始化失败时会终止进程。
3. **可选配置失败**：`BINDER_SET_MAX_THREADS` 失败仅打印 `ALOGE` 并沿用驱动默认值，`BINDER_ENABLE_ONEWAY_SPAM_DETECTION` 仅在驱动声明支持该特性却失败时记录日志。
4. **mmap 失败**：若后续 `mmap` 映射接收缓冲区失败，构造函数会关闭已打开的 `fd`、将 `mDriverFD` 置为 `-1` 并报告错误。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp` 的 `open_driver` 与 `ProcessState` 构造函数。

**Q7: [learning] Binder open 链路中 Bionic 承担什么职责？**

Bionic 是 Android 的标准 C 运行库（地位等同于桌面 Linux 的 glibc），在 Binder `open` 链路中不感知任何 Binder 业务，只负责将用户态 libc 接口规整为内核系统调用协议并触发 `svc #0`。

```text
ProcessState::open_driver() → bionic::open() → __openat(...) → svc #0
```

用户态原生代码不能直接调用内核函数，所有 `open`、`ioctl`、`mmap`、`close` 调用都必须经 Bionic 过渡到系统调用入口。

依据：Android 13 `bionic/README.md`、`bionic/libc/bionic/open.cpp`。

**Q8: [learning] 用户态调用 open，为什么内核实际进入的是 openat 系统调用？**

Bionic 的 `open` 实现把请求统一转发给了内部符号 `__openat(AT_FDCWD, ...)`，且 ARM64 等现代 Linux 通用系统调用表已不再提供传统 `open` 号，统一由 `openat` 承接。

1. **统一接口**：`openat` 通过额外参数 `dfd` 支持相对目录基准打开，当传入 `AT_FDCWD` 时等价于传统 `open`。
2. **绝对路径效果**：打开 `/dev/binder` 这类绝对路径时，VFS 路径查找直接从根目录起步，实际不依赖 `AT_FDCWD` 指向的当前工作目录。

依据：Android 13 `bionic/libc/bionic/open.cpp`，Linux 5.15 `include/uapi/asm-generic/unistd.h`。

**Q9: [learning] bionic 的 open.cpp 在进入内核前做了哪些参数预处理？**

`open.cpp` 在调用 `__openat` 前依次完成两项规整：根据 `flags` 决定是否从可变参数提取 `mode`，以及按架构规则补齐 `O_LARGEFILE` 标志。

```cpp
// bionic/libc/bionic/open.cpp（摘录）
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

1. **mode 提取**：`needs_mode(flags)` 仅在携带 `O_CREAT` 或 `O_TMPFILE` 时返回真，打开已存在的 `/dev/binder` 时跳过 `va_arg`，`mode` 保持为 0。
2. **标志修正**：`force_O_LARGEFILE(flags)` 补齐内核大文件所需标志，避免 32/64 位路径在标志位上产生差异。

依据：Android 13 `bionic/libc/bionic/open.cpp`。

**Q10: [learning] bionic 的 __openat 符号是如何从 SYSCALLS.TXT 生成并链接进 libc 的？**

`__openat` 不是手写 C 函数，而是通过「描述表声明 → 构建期脚本生成汇编 → 源码 `extern "C"` 前向声明调用」三层机制链接进 `libc` 的。

1. **规则声明**：`bionic/libc/SYSCALLS.TXT` 写明 `int __openat:openat(int, const char*, int, mode_t) all`，定义返回值类型、用户态符号名、内核系统调用名、参数签名与支持架构范围。
2. **构建期代码生成**：Soong 构建系统执行 `gensyscalls.py` 解析该描述表，生成各架构对应的汇编 stub（如 `syscalls-arm64.S`）并编入 `libc_syscalls.a`。
3. **编译与链接匹配**：`open.cpp` 通过 `extern "C" int __openat(int, const char*, int, int)` 禁止 C++ 名称修饰并匹配符号。末参 `int` 与 `mode_t` 在寄存器传参 ABI 下布局兼容，不影响参数传递。

依据：Android 13 `bionic/libc/SYSCALLS.TXT`、`bionic/libc/tools/gensyscalls.py`、`bionic/libc/bionic/open.cpp`。

**Q11: [learning] 为什么 __openat 汇编 stub 要加 .hidden 伪指令？**

加 `.hidden` 是为了将 `__openat` 的可见性限制在 `libc` 内部，阻止它导出到 `libc.so` 的动态符号表，防止外部模块绕过标准 `open` 封装直接调用私有系统调用桩。

1. **自动规则**：`gensyscalls.py` 在生成汇编 stub 时，会对双下划线开头的内部符号自动追加 `.hidden` 伪指令。
2. **静态合并解析**：`open.cpp` 对 `__openat` 的引用在 `libc` 构建期间由静态归档合并（`libc_bootstrap` 与 `libc_syscalls.a`）阶段就地解析，运行期动态链接器不可见该符号。

依据：Android 13 `bionic/libc/tools/gensyscalls.py`。

**Q12: [learning] ARM64 的 __openat 汇编 stub 如何完成陷入内核与错误码转换？**

汇编 stub 将系统调用号写入 `x8` 后执行 `svc #0` 切入内核，返回时检查 `x0` 是否落在负错误码区间，若失败则取反写入线程局部 `errno` 并返回 `-1`，若成功则直接返回非负 `fd`。

```arm64
ENTRY(__openat)
    mov     x8, __NR_openat
    svc     #0
    cmn     x0, #(MAX_ERRNO + 1)
    cneg    x0, x0, hi
    b.hi    __set_errno_internal
    ret
END(__openat)
.hidden __openat
```

1. **陷入内核**：调用方已按约定装好 `x0`–`x3`，stub 补填 `x8 = __NR_openat`（56）后执行 `svc #0`。
2. **错误区间判定**：Linux 内核以负数（如 `-ENOENT`）表示失败，`cmn x0, #(MAX_ERRNO + 1)` 在无符号视角检测返回值是否处于 `[-MAX_ERRNO, -1]`。
3. **转写 errno**：命中错误区间时，`cneg` 对 `x0` 取反得到正错误码，再跳转 `__set_errno_internal` 存入当前线程 `errno` 并返回 `-1`。

依据：Android 13 `bionic/libc/tools/gensyscalls.py` 生成模板与 `bionic/libc/arch-arm64/`。

**Q13: [learning] open.cpp 返回前的 FDTRACK_CREATE 宏起什么作用？**

`FDTRACK_CREATE` 负责在 `__openat` 成功返回非负文件描述符时向 Android 的 `fdtrack` 机制登记创建事件与调用栈，用于线上或测试阶段排查文件描述符泄漏。

1. **成功登记**：拿到有效 `fd` 后记录分配上下文，再把同一个 `fd` 透明返回给 `ProcessState::open_driver`。
2. **失败透传**：若 `__openat` 返回 `-1`，则不登记有效句柄并直接向上返回失败结果。

依据：Android 13 `bionic/libc/bionic/open.cpp`、`bionic/libc/private/bionic_fdtrack.h`。

**Q14: [learning] ARM64 调用约定 AAPCS64 下，__openat 的参数和返回值放在哪些寄存器？**

寄存器是 CPU 内部单周期级高速存储单元，现代 ABI 优先通过寄存器传参以避开频繁内存栈访存。按 ARM64 过程调用标准（AAPCS64），前 8 个参数依次放入 `x0`–`x7`，返回值复用 `x0`。

针对 `int __openat(int dfd, const char* pathname, int flags, int mode)`，陷入内核前各寄存器布局如下。

- **x0**：存放 `AT_FDCWD` 常量值，返回后被内核写入 `fd` 或负错误码覆盖。
- **x1**：存放指向字符串 `"/dev/binder"` 的用户态虚拟地址指针。
- **x2**：存放经 `force_O_LARGEFILE` 处理后的 `flags` 整型值。
- **x3**：存放预处理得到的 `mode` 值（打开已有设备时为 0）。

依据：ARM64 AAPCS64 规范，Android 13 `bionic/libc/bionic/open.cpp`。

**Q15: [learning] 为什么 ARM64 系统调用号必须放在 x8 寄存器？**

系统调用通过 `svc #0` 触发异常跨入 EL1 内核态，用户态栈与执行上下文被硬件隔离，内核无法从函数名得知请求哪项服务，因此 Linux ARM64 ABI 硬性约定由 `x8` 专门传递系统调用号。

1. **不占业务参数位**：`x0`–`x5` 留给最多 6 个系统调用业务参数，`x8` 独立承担服务编号避免冲突。
2. **查表索引**：在 ARM64 Linux 中 `__NR_openat` 为 56，内核入口读取 `regs->regs[8]` 后直接作为 `sys_call_table` 索引分发。

注意：系统调用号与传参寄存器强依赖架构（如 x86_64 使用 `rax` 与 `syscall` 指令），不能把 `x8 = 56` 直接推广到其他架构。

依据：Linux 5.15 `include/uapi/asm-generic/unistd.h`、`arch/arm64/kernel/syscall.c`。

**Q16: [learning] 执行 svc #0 时 ARM64 CPU 硬件自动完成了哪些动作？**

执行 `svc #0` 会触发同步异常，CPU 硬件自动挂起 EL0 用户态执行流、将特权级提升至 EL1 内核态，并按硬件规范记录异常原因后跳转到内核异常向量表对应槽位。

1. **记录异常类别**：硬件把引发异常的编码写入异常综合寄存器 `esr_el1` 的高 6 位 EC 字段，来自 64 位用户态的 `svc` 对应 `ESR_ELx_EC_SVC64`（`0x15`）。
2. **保存返回现场**：硬件将当前状态与返回地址保存至 `spsr_el1` 与 `elr_el1`，并切换使用内核栈指针 `sp_el1`。
3. **计算入口并跳转**：读取向量基址寄存器 `vbar_el1`，加上 64 位 EL0 同步异常固定偏移 `0x400`，跳转至 `vbar_el1 + 0x400` 执行内核指令。

依据：ARMv8-A 架构参考手册，Linux 5.15 `arch/arm64/kernel/entry.S`。

**Q17: [learning] Linux 内核的异常向量表 vectors 是什么，为何必须 2 KB 对齐？**

`vectors` 是内核在连续内存中按硬件顺序排布的异常处理入口数组，是 CPU 硬件与内核软件之间唯一的异常跳转契约。ARM64 硬件强制要求 `vbar_el1` 低 11 位为 0，因此 `vectors` 首地址必须 2 KB（2048 字节）对齐。

1. **编译期对齐与导出**：`arch/arm64/kernel/entry.S` 在 `SYM_CODE_START(vectors)` 前使用 `.align 11` 保证 2 KB 对齐，并导出全局符号 `vectors`。
2. **启动期写入硬件**：CPU 并不认识 `vectors` 符号名，而是内核启动初始化阶段获取其虚拟地址，经 `msr vbar_el1, x0` 写入寄存器后形成跳转闭环。

依据：Linux 5.15 `arch/arm64/kernel/entry.S` 与启动初始化路径。

**Q18: [learning] 为什么 64 位用户态 svc 异常恰好命中 vectors 表偏移 0x400？**

ARM64 架构规范强制每个异常向量槽位占据 `0x80` 字节（128 字节，最多容纳 32 条指令），且将来自 64 位 EL0 的同步异常固定分配在第 8 个槽位，计算偏移 `8 × 0x80 = 0x400`。

1. **硬件固定分组**：向量表共 16 个槽位，分 4 组（当前 EL 用 SP0、当前 EL 用 SPx、低 EL 为 64 位、低 EL 为 32 位），每组按 `sync`、`irq`、`fiq`、`error` 排列 4 个槽位。
2. **软件严密对齐**：`entry.S` 按此顺序依次排列 `kernel_ventry` 宏并严格控制每个槽位不超过 32 条指令，使 `kernel_ventry 0, t, 64, sync` 精确落在 `0x400`–`0x47F`。

依据：ARMv8-A 架构手册，Linux 5.15 `arch/arm64/kernel/entry.S`。

**Q19: [learning] kernel_ventry 宏为什么不在向量槽位里直接处理系统调用？**

硬件给每个异常槽位预留的空间仅有 `0x80` 字节（32 条指令），无法容纳寄存器保存、上下文审计与系统调用分发逻辑，因此 `kernel_ventry` 只承担「占位 + 跳板」职责。

1. **参数语义**：`kernel_ventry 0, t, 64, sync` 中，`0` 表示异常源自 EL0，`t` 表示异常前处于使用 `SP_EL0` 的 `EL0t` 模式，`64` 表示 AArch64 状态，`sync` 表示同步异常。
2. **跳板弹射**：宏展开后仅做栈指针预留等极少指令，随即执行无条件分支 `b el0t_64_sync`，将执行流移出受限槽位进入外部完整处理代码段。

依据：Linux 5.15 `arch/arm64/kernel/entry.S`。

**Q20: [learning] entry.S 中的 el0t_64_sync 标号是如何通过 entry_handler 宏生成的？**

`el0t_64_sync` 并非手写标号，而是由 `entry_handler` 宏在汇编预处理期利用参数拼接动态生成的局部入口函数，用于承接 `kernel_ventry` 跳板。

```arm64
.macro entry_handler el:req, ht:req, regsize:req, label:req
SYM_CODE_START_LOCAL(el\el\ht\()_\regsize\()_\label)
    kernel_entry \el, \regsize
    mov     x0, sp
    bl      el\el\ht\()_\regsize\()_\label\()_handler
    .if \el == 0
    b       ret_to_user
    .else
    b       ret_to_kernel
    .endif
SYM_CODE_END(el\el\ht\()_\regsize\()_\label)
.endm
```

1. **动态拼接**：调用 `entry_handler 0, t, 64, sync` 时，`\()` 拼接出标号 `el0t_64_sync` 与下游 C 函数名 `el0t_64_sync_handler`。
2. **局部可见性**：使用 `SYM_CODE_START_LOCAL` 限定符号仅在当前编译单元可见，避免污染全局符号空间。
3. **条件返回分支**：因 `\el == 0`，宏在 C 函数返回后自动生成 `b ret_to_user` 以恢复用户态现场。

依据：Linux 5.15 `arch/arm64/kernel/entry.S`。

**Q21: [learning] kernel_entry 宏如何把用户态寄存器打包成 struct pt_regs 并传给 C 函数？**

`kernel_entry` 通过连续 `stp` 指令将用户态全部通用寄存器及状态压入当前线程内核栈，使栈上内存布局与 `struct pt_regs` 逐字段对齐，再通过 `mov x0, sp` 将该结构体首地址作为第一参数传给 C 函数。

1. **现场压栈**：依次保存 `x0`–`x30`、用户态栈指针 `sp_el0`、异常返回地址 `elr_el1`（`pc`）与处理器状态 `spsr_el1`（`pstate`）。
2. **跨语言传参**：按 AAPCS64 规则，执行 `mov x0, sp` 后调用 `bl el0t_64_sync_handler`，C 函数收到的 `struct pt_regs *regs` 正指向刚构建好的栈帧。
3. **返回恢复**：C 逻辑结束后进入 `ret_to_user`，经 `ldp` 出栈恢复用户态寄存器并执行 `eret` 降级回到 EL0。

依据：Linux 5.15 `arch/arm64/kernel/entry.S`、`arch/arm64/include/asm/ptrace.h`。

**Q22: [learning] 调试内核时如何验证 svc 汇编入口到 C 函数的栈帧与调用号是否正确？**

验证重点是确认内核栈上的 `pt_regs` 镜像与用户态陷入前寄存器一致，且异常路由按预期提取到正确的系统调用号。

1. **栈帧布局核对**：在 `el0t_64_sync_handler(struct pt_regs *regs)` 入口检查 `regs->regs[0]` 至 `regs->regs[8]`，确认与用户态执行 `svc #0` 前装载的 `AT_FDCWD`、路径指针、`flags`、`mode` 和 `56` 完全一致。
2. **分发编号核对**：在 `invoke_syscall` 中检查提取的 `scno` 是否为 `56`，若偏离则说明用户态 stub 装载有误或 `esr_el1` 分类未命中 `ESR_ELx_EC_SVC64`（`0x15`）。

依据：Linux 5.15 `arch/arm64/kernel/entry-common.c`、`arch/arm64/kernel/syscall.c`。

**Q23: [learning] 为什么内核不从汇编直接跳 sys_openat，而要经过多层 C 路由函数？**

这层架构相关 C 路由（`el0t_64_sync_handler → el0_svc → do_el0_svc → el0_svc_common → invoke_syscall`）承担软硬件解耦与安全防御两项职责，不能被汇编直跳替代。

1. **架构解耦**：VFS 与 Binder 是跨架构通用代码，只接收标准 C 参数，必须由 `arch/arm64` 翻译层把寄存器镜像 `pt_regs` 转换为 C 函数调用。
2. **安全防御**：用户态传入的系统调用号不可信，需要统一做越界校验与侧信道防护（`array_index_nospec`），并隔离不可信输入。
3. **上下文治理**：需要完成 RCU 与 Lockdep 进出内核状态切换、备份 `orig_x0` 支持调试与重启、并在进入可能阻塞的 VFS 前恢复本地中断。

依据：Linux 5.15 `arch/arm64/kernel/entry-common.c`、`arch/arm64/kernel/syscall.c`。

**Q24: [learning] el0t_64_sync_handler 和 el0_svc 分别完成什么工作？**

`el0t_64_sync_handler` 负责鉴别同步异常的具体类别，`el0_svc` 负责建立内核态上下文审计边界并包裹真正的系统调用分发。

1. **异常鉴别**：`el0t_64_sync_handler` 读取 `esr_el1`，经 `ESR_ELx_EC(esr)` 匹配到 `ESR_ELx_EC_SVC64`（`0x15`）后才进入 `el0_svc`，把系统调用与缺页、非法指令等其他同步异常分开。
2. **上下文边界**：`el0_svc` 先执行 `enter_from_user_mode` 通知 RCU 与 Lockdep 当前线程已进入内核态，处理特定硬件勘误（如 Cortex-A76 erratum），再调 `do_el0_svc`，返回前经 `exit_to_user_mode` 切回用户态语义。

依据：Linux 5.15 `arch/arm64/kernel/entry-common.c`。

**Q25: [learning] do_el0_svc 如何提取系统调用号并清理矢量寄存器状态？**

`do_el0_svc` 先清理用户态 SVE（可缩放矢量扩展）寄存器状态，再从 `regs->regs[8]` 读取系统调用号并连同表长与全局系统调用表下发给 `el0_svc_common`。

1. **清理矢量状态**：调用 `sve_user_discard()` 丢弃无须跨系统调用保留的 SVE 寄存器上下文，避免内核态误用或污染。
2. **提取并下发**：把 `regs->regs[8]`（打开 `/dev/binder` 时为 56）、`__NR_syscalls` 和 `sys_call_table` 一并传入 `el0_svc_common`。

依据：Linux 5.15 `arch/arm64/kernel/syscall.c`。

**Q26: [learning] el0_svc_common 为什么要备份 regs->orig_x0 并恢复本地中断 DAIF？**

备份 `orig_x0` 是为了防止系统调用返回值覆盖首参导致调试与重启失效，恢复 DAIF 中断则是为了避免后续漫长且可能阻塞的 VFS 路径操作把 CPU 核心长时间锁死在关中断状态。

1. **防覆盖首参**：ARM64 约定 `x0` 进入时放首参（`AT_FDCWD`）、返回时放返回值。提前存入 `regs->orig_x0` 后，`ptrace`/`strace` 追踪以及信号打断后的系统调用重启都能找回原始首参。
2. **恢复本地中断**：硬件刚切入 EL1 时默认屏蔽中断以保护现场保存。待 `pt_regs` 固定后，必须用 `local_daif_restore(DAIF_PROCCTX)` 重新开中断，才能安全执行可能触发阻塞或磁盘 I/O 的 VFS 流程。

依据：Linux 5.15 `arch/arm64/kernel/syscall.c`。

**Q27: [learning] invoke_syscall 查 sys_call_table 时为什么必须使用 array_index_nospec？**

常规 `if (scno < sc_nr)` 只能阻止顺序执行越界，无法抵御现代 CPU 借助分支预测与推测执行发起的 Spectre 侧信道攻击，`array_index_nospec` 专门用来掐断推测路径上的越界读表。

1. **攻击原理**：当用户态传入恶意超大 `scno` 时，CPU 可能在条件结果就绪前推测分支成立，提前读取 `sys_call_table[scno]` 并在高速缓存中留下痕迹，即便后续回退仍可能被计时探测泄露内核数据。
2. **防护机制**：`array_index_nospec(scno, sc_nr)` 通过位运算掩码或架构屏障指令，在推测执行路径中一旦发现越界就将索引强制钳制为 0，确保越界地址不会被加载进缓存。

安全校验通过后，查表取出 `sys_call_table[56]` 即 `__arm64_sys_openat` 并经 `__invoke_syscall` 调用，最后经 `syscall_set_return_value` 把返回值写回 `regs->regs[0]`。

依据：Linux 5.15 `arch/arm64/kernel/syscall.c`、`include/linux/nospec.h`。

**Q28: [learning] __arm64_sys_openat 是何时存入 sys_call_table[56] 的？**

它不是内核启动后动态注册进去的，而是在编译期通过 C 预处理器宏重定义与 C99 数组指定初始化器直接固化到镜像中的，运行期只需 `O(1)` 下标寻址。

1. **号段声明**：`include/uapi/asm-generic/unistd.h` 统一定义 `#define __NR_openat 56` 与 `__SYSCALL(__NR_openat, sys_openat)`。
2. **宏重定义展开**：`arch/arm64/kernel/sys.c` 先重定义 `#define __SYSCALL(nr, sym) [nr] = __arm64_##sym,`，再在 `sys_call_table` 数组初始化体中 `#include <asm/unistd.h>`。
3. **编译期固化**：预处理器把该条宏展开为 `[56] = __arm64_sys_openat,`，未覆盖槽位默认填充 `__arm64_sys_ni_syscall`。

依据：Linux 5.15 `include/uapi/asm-generic/unistd.h`、`arch/arm64/kernel/sys.c`。

**Q29: [learning] SYSCALL_DEFINE4(openat, ...) 宏为什么会展开成三层嵌套函数？**

Linux 通过 `__SYSCALL_DEFINEx` 宏把跨架构的 `SYSCALL_DEFINE4` 展开为「架构解包层 → 符号扩展强转层 → 通用业务层」三层函数，既实现跨架构代码复用，又封堵寄存器高位污染漏洞。

1. **架构解包层**：`__arm64_sys_openat(const struct pt_regs *regs)` 挂在 `sys_call_table[56]` 上，利用 `SC_ARM64_REGS_TO_ARGS` 把 `regs->regs[0..3]` 解包成参数列表。
2. **符号扩展强转层**：`__se_sys_openat(long, long, long, long)` 强制先按 64 位 `long` 接收全部参数，再经 `__SC_CAST` 显式强转为声明类型（`int`、`const char __user *`、`umode_t`），防御 CVE-2009-0029 类高位截断漏洞。
3. **通用业务层**：`__do_sys_openat(...)` 在宏末尾不带分号与大括号，直接与 `fs/open.c` 中手写的函数体拼接，正式执行跨架构的 `do_sys_open`。

依据：Linux 5.15 `arch/arm64/include/asm/syscall_wrapper.h`、`fs/open.c`。

**Q30: [learning] 打开 /dev/binder 为什么不直调 binder_open，而要经过 VFS？**

Linux 将 Binder 抽象为文件系统中的字符设备节点，经由虚拟文件系统（Virtual File System，VFS）统一接管路径安全解析、权限校验和句柄生命周期管理，让驱动本身只需关注通信状态初始化。

1. **统一抽象与安全**：若绕过 VFS 直调驱动，每个驱动都需重复实现路径隔离、DAC/MAC 权限审计与并发锁，易引入漏洞且代码冗余。
2. **句柄载体解耦**：整数 `fd` 分配与进程打开文件表维护由 VFS 承担，驱动无需操作进程 `fdtable`，只需在 VFS 准备好的 `struct file` 上挂载私有上下文。

依据：Linux 5.15 `fs/open.c`、`drivers/android/binder.c`。

**Q31: [learning] VFS 打开链路中的 fd、struct file 与 inode/dentry 分别代表什么？**

三者分别对应用户态进程索引、内核态单次打开会话、以及文件系统底层拓扑节点，层次不能混淆。

- **fd**：进程打开文件表（`fdtable`）中的整数下标，仅在当前进程上下文有意义。
- **struct file**：内核为每次成功打开分配的会话对象，保存打开模式 `f_mode`、凭证 `f_cred`、操作函数表 `f_op` 及驱动私有指针 `private_data`。
- **dentry 与 inode**：`dentry` 表示目录树中的路径项，`inode` 表示底层具体文件或设备节点元数据（如设备号与初始操作表 `i_fop`）。

依据：Linux 5.15 `include/linux/fs.h`、`fs/open.c`。

**Q32: [learning] do_sys_open 与 do_sys_openat2 在打开前做了哪些准备工作？**

`do_sys_open` 将分散的 `flags` 与 `mode` 打包成 `struct open_how` 交给 `do_sys_openat2`，后者完成标志转换、路径拷贝与空闲 `fd` 预留，然后才触发真正的路径查找与设备打开。

1. **打包与校验标志**：`build_open_how` 汇总参数，`build_open_flags` 转为内核态 `struct open_flags` 并校验非法组合。
2. **隔离路径字符串**：`getname(filename)` 把用户态路径复制到内核 `struct filename` 对象。
3. **预留 fd 槽位**：`get_unused_fd_flags(how->flags)` 在当前进程文件表中预先占好空闲整数 `fd`（同时按 `O_CLOEXEC` 设标志位）。
4. **打开与收尾**：调用 `do_filp_open` 获取 `struct file`，成功则通知 `fsnotify_open` 并 `fd_install`，失败则 `put_unused_fd` 归还槽位，最后 `putname` 释放路径副本。

依据：Linux 5.15 `fs/open.c` 的 `do_sys_open`、`do_sys_openat2`。

**Q33: [learning] do_sys_openat2 中的 int fd = build_open_flags(...) 为什么容易被误读？**

这行代码并没有分配文件描述符，`build_open_flags` 仅将用户态 `open_how` 转换为内核 `open_flags` 并返回 `0` 或负错误码，作者只是为了复用局部 `int` 变量而将其暂存在 `fd` 中。

1. **前半段语义**：紧随其后的 `if (fd) return fd` 实际表示「参数转换出错则提前返回错误码」。
2. **真正分配点**：只有后续调用 `get_unused_fd_flags(how->flags)` 才真正在当前进程 `fdtable` 中预留整数文件描述符。

依据：Linux 5.15 `fs/open.c` 的 `do_sys_openat2`。

**Q34: [learning] do_sys_openat2 为什么要先调用 getname 把路径拷到内核空间？**

`getname` 把带 `__user` 标记的用户态字符串指针 `"/dev/binder"` 完整复制到内核内存的 `struct filename` 对象，彻底隔离用户态并发修改风险。

1. **防范 TOCTOU 漏洞**：若内核直接在路径查找和权限检查阶段反复解引用用户态地址，另一用户线程可能在检查通过后篡改字符串内容，造成越权打开其他文件。
2. **受控生命周期**：后续整个目录遍历只访问内核副本，打开结束后在 `do_sys_openat2` 末尾由 `putname(tmp)` 统一释放。

依据：Linux 5.15 `fs/open.c`、`fs/namei.c` 的 `getname`。

**Q35: [learning] do_filp_open 与 path_openat 如何把 "/dev/binder" 解析为目标节点？**

`do_filp_open` 初始化路径查找上下文 `struct nameidata` 并先尝试无锁 `LOOKUP_RCU` 快速路径，`path_openat` 则分配空白 `struct file`、沿目录树逐级解析分量直至锁定叶子节点 `binder`。

1. **分配空白载体**：`alloc_empty_file` 创建纯净 `struct file` 并记录当前凭证 `current_cred()`，此时尚未绑定任何设备。
2. **确定查找起点**：`path_init` 识别 `/dev/binder` 为绝对路径，直接从根目录 `/` 起步。
3. **逐级目录遍历**：`link_path_walk` 拆解并进入 `dev` 目录，再由 `open_last_lookups` 定位到叶子节点 `binder` 对应的 `dentry` 与 `inode`。
4. **触发打开与清理**：节点锁定后调用 `do_open` 绑定 `file`，最后由 `terminate_walk` 结束路径漫游。

依据：Linux 5.15 `fs/namei.c` 的 `do_filp_open`、`path_openat`。

**Q36: [learning] do_open 与 vfs_open 如何完成权限拦截并进入设备操作集？**

`do_open` 负责在真正触发驱动前完成统一访问鉴权，鉴权通过后经 `vfs_open` 和 `do_dentry_open` 绑定路径与操作表，并调用设备节点的 `open` 函数指针。

1. **统一鉴权**：`do_open` 调用 `may_open` 校验当前进程权限与目标节点访问模式（含 DAC 与 LSM/SELinux 钩子）。
2. **装配 file 对象**：`vfs_open` 设置 `file->f_path`，进入 `do_dentry_open` 后绑定 `f->f_inode`、`f->f_mapping`，并执行 `f->f_op = fops_get(inode->i_fop)`。
3. **驱动分派点**：取出 `open = f->f_op->open` 并调用 `open(inode, f)`，成功后打上 `FMODE_OPENED` 标记。

依据：Linux 5.15 `fs/namei.c` 的 `do_open`，`fs/open.c` 的 `vfs_open`、`do_dentry_open`。

**Q37: [learning] 为什么传统 /dev/binder 在 do_dentry_open 中拿到的 f_op 是 misc_fops 而不是 binder_fops？**

传统 `/dev/binder` 通过杂项设备框架（`misc_register`）注册，共享主设备号 10（`MISC_MAJOR`）；杂项框架启动时已把主设备号 10 的默认字符设备操作集固定为 `misc_fops`，因此 VFS 初始拿到的是 `misc_open`。

1. **主设备号复用**：Linux 主设备号资源稀缺，杂项设备框架让 Binder、Ashmem、RTC 等轻量字符设备共享主设备号 10，仅靠动态次设备号区分彼此。
2. **注册期保存真实 fops**：`init_binder_device` 构造 `binder_device` 时把 `miscdev.fops` 设为 `&binder_fops`，`misc_register` 将该 `miscdev` 挂入全局链表 `misc_list` 等待打开时按次设备号检索。

依据：Linux 5.15 `drivers/char/misc.c`、`drivers/android/binder.c` 的 `init_binder_device`。

**Q38: [learning] misc_open 如何把执行流路由到 binder_open 并消除后续转发开销？**

`misc_open` 根据次设备号反查出真正的 `binder_device->miscdev`，把该指针暂存进 `file->private_data` 供下游识别设备域，同时把 `file->f_op` 永久替换为 `binder_fops`，再调用 `binder_open`。

1. **按次设备号查表**：提取 `minor = iminor(inode)`，加锁遍历全局 `misc_list` 匹配到对应的 `miscdevice` 并取出 `c->fops`（即 `binder_fops`）。
2. **后门传递上下文**：执行 `file->private_data = c`，把 `binder_device->miscdev` 指针带给 `binder_open`，以便后者用 `container_of` 还原出 `binder_device`。
3. **永久替换操作集**：执行 `replace_fops(file, new_fops)` 将 `file->f_op` 改写为 `binder_fops`，再调用 `file->f_op->open(inode, file)` 进入 `binder_open`。

操作集替换完成后，后续对该 `fd` 发起的 `ioctl`、`mmap`、`poll` 与 `release` 都直接命中 `binder_fops`，不再经过杂项框架转发。

依据：Linux 5.15 `drivers/char/misc.c` 的 `misc_open`。

**Q39: [learning] binderfs 设备节点打开与传统 misc 设备路径有什么区别？**

两者的核心差异在于进入 `binder_open` 之前是否经过 `misc_open` 二级路由，以及 `binder_open` 如何反查 `binder_device`。

1. **传统 misc 路径**：`inode->i_fop` 初始为 `misc_fops`，经 `misc_open` 按次设备号查表替换成 `binder_fops` 并通过 `file->private_data` 传入 `miscdev`，`binder_open` 再用 `container_of` 还原 `binder_device`。
2. **binderfs 路径**：创建设备节点时直接把 `inode->i_fop` 设为 `binder_fops` 并把 `binder_device` 挂在 `inode->i_private`，打开时跳过 `misc_open` 直达 `binder_open`，直接读取 `nodp->i_private` 拿到 `binder_device`。

依据：Linux 5.15 `drivers/android/binderfs.c`、`drivers/android/binder.c` 的 `binder_open`、`drivers/char/misc.c`。

**Q40: [learning] binder_open 的核心目标是什么，它创建并初始化了哪些对象？**

`binder_open` 不做数据收发，核心目标是为本次设备打开创建并初始化进程级控制容器 `struct binder_proc`，将其绑定到当前进程与所属 Binder 域，再挂载到 `filp->private_data`。

1. **分配与基础结构**：用 `kzalloc(..., GFP_KERNEL)` 分配清零的 `binder_proc`，初始化 `inner_lock`、`outer_lock`、`todo`、`freeze_wait`、`delivered_death` 与 `waiting_threads`。
2. **绑定身份与策略**：记录 `current->group_leader`、`pid`、`filp->f_cred` 以及进程默认调度策略 `default_priority`。
3. **关联域与内存管理器**：绑定目标设备的 `binder_context`，并调用 `binder_alloc_init(&proc->alloc)` 初始化缓冲区管理结构。
4. **挂载与登记**：写入 `filp->private_data = proc`，并在 `binder_procs_lock` 保护下将 `proc->proc_node` 加入全局链表 `binder_procs`。

同一进程若独立执行多次 `open`，每次都会创建一个独立的 `binder_proc` 实例。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`、`drivers/android/binder_internal.h`。

**Q41: [learning] binder_proc 为什么要同时初始化 inner_lock 和 outer_lock 两把自旋锁？**

现代 Linux Binder 废弃了早期的单一全局大锁，在每个 `binder_proc` 内拆出 `inner_lock` 与 `outer_lock` 两把细粒度自旋锁，以降低多核并发事务处理时的锁争用。

1. **inner_lock**：保护仅限本进程内部访问的状态，如 `todo` 队列、线程状态、`max_threads` 等字段。
2. **outer_lock**：保护需要与其他进程或节点交互的结构，如 `binder_node`、`binder_ref` 红黑树的增删查改，并按固定加锁顺序避免死锁。

依据：Linux 5.15 `drivers/android/binder_internal.h`、`drivers/android/binder.c`。

**Q42: [learning] binder_open 为什么要绑定 current->group_leader 和 filp->f_cred？**

绑定 `group_leader` 是为了以线程组（进程）而非单个子线程作为 Binder 身份归属，固化 `filp->f_cred` 则是为了确立不可篡改的跨进程权限校验基准。

1. **进程身份稳定**：通过 `get_task_struct(current->group_leader)` 持有主线程任务结构引用计数，既防止子线程冒充独立进程，也确保进程退出清理前 `task_struct` 不会被释放。
2. **凭证快照防提权**：通过 `get_cred(filp->f_cred)` 固化 `open` 时刻的 UID/GID 与安全上下文，后续 DAC 与 SELinux 权限检查一律以该快照为准，防范运行期切换凭证引发的提权风险。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`。

**Q43: [learning] binder_open 为什么要保存当前进程的 default_priority？**

Binder 同步调用支持线程优先级继承以防止高优先级调用方被低优先级服务端阻塞（优先级反转），`default_priority` 保存的正是服务端线程事后恢复用的优先级基线。

1. **记录基线**：若当前进程调度策略受 Binder 支持（`binder_supported_policy`），则保存 `current->policy` 与 `current->normal_prio` 到 `proc->default_priority`。
2. **事后还原**：当某线程处理高优先级事务被临时提权后，事务结束时驱动依据该基线将其恢复为默认调度策略与优先级。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`。

**Q44: [learning] binder_open 如何确定本次打开所属的 Binder 域上下文？**

`binder_open` 先按节点类型找出对应的 `struct binder_device`，增加其引用计数后将 `proc->context` 指向 `&binder_dev->context`，由此锁定所属通信域。

1. **binderfs 节点**：`is_binderfs_device(nodp)` 为真时，直接取 `nodp->i_private`。
2. **传统 misc 节点**：经 `container_of(filp->private_data, struct binder_device, miscdev)` 从 `misc_open` 留下的指针反推外层 `binder_device`。
3. **域隔离效果**：`/dev/binder` 与 `/dev/vndbinder` 各自持有独立 `binder_context`（含各自的 `binder_context_mgr_node`），使两域的 ServiceManager 与服务查找彻底隔离。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`。

**Q45: [learning] binder_open 里的 filp->private_data = proc 为什么是整条链路的核心枢纽？**

Linux 系统调用之间本身无状态，用户态进程在 `open` 返回后只持有整数 `fd`，将 `binder_proc` 覆写进 `filp->private_data` 是后续所有驱动操作能够找回该进程上下文的唯一桥梁。

1. **交接覆盖**：进入 `binder_open` 时 `filp->private_data` 曾被 `misc_open` 暂存为 `miscdevice*`，完成域识别后驱动将其覆写为新建的 `binder_proc*`。
2. **全程复用**：此后该进程经同一个 `fd` 发起的 `binder_ioctl`、`binder_mmap`、`binder_poll`、`binder_flush` 与 `binder_release`，均直接读取 `filp->private_data` 获取同一个 `proc`。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`、`binder_ioctl`、`binder_mmap`。

**Q46: [learning] binder_open 将 binder_proc 加入全局 binder_procs 链表的用途是什么？**

全局哈希链表 `binder_procs` 用于维护内核中所有存活的 Binder 进程索引，主要服务于全局遍历与调试观测，而不是跨进程事务路由。

1. **非路由路径**：真实 IPC 寻址走的是 `binder_proc` 内部的 `refs_by_desc`、`binder_ref` 与 `binder_node`，无需扫描全局链表。
2. **观测用途**：执行 `cat /sys/kernel/debug/binder/state` 或读取 Binder 统计接口时，内核加锁遍历 `binder_procs` 输出各进程事务、节点与线程状态。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open` 与调试输出逻辑。

**Q47: [learning] binder_open 刻意没有做哪三件事，它们分别在何时完成？**

`binder_open` 只完成驱动内进程建档，刻意不承担整数句柄分配、线程创建与接收内存映射这三项职责，避免不同层次职责耦合。

1. **未分配 fd**：整数 `fd` 早在 VFS 的 `get_unused_fd_flags` 中预留，并在 `binder_open` 返回后由 `fd_install` 安装。
2. **未建立线程池**：内核态 `binder_thread` 在线程进入 `ioctl`（如 `BINDER_WRITE_READ` / `BC_ENTER_LOOPER`）时按需创建，用户态线程池则由 `ProcessState::startThreadPool` 另行启动。
3. **未建立共享接收映射**：`binder_alloc_init` 只初始化分配器红黑树与链表，并未映射 VMA 或分配物理页。虚拟地址区在后续 `mmap`（`binder_mmap`）建立，物理页在事务分配缓冲区时按需映射。

依据：Linux 5.15 `drivers/android/binder.c` 的 `binder_open`、`binder_get_thread`、`binder_mmap`，Android 13 `ProcessState.cpp`。

**Q48: [learning] binder_open 返回 0 后，VFS 的 fd_install 如何让 fd 对用户态生效？**

`binder_open` 返回 `0` 后，执行流逐层回退至 `do_sys_openat2`，由 `fd_install(fd, f)` 将预留的整数槽位与已装载 `binder_proc` 的 `struct file` 正式挂钩，随后经异常返回路径把 `fd` 交还用户态。

1. **成功绑定**：`fd_install` 把 `current->files->fdt` 文件表中下标为 `fd` 的指针指向 `f`，自此用户态整数 `fd` 可定位到本次打开的内核对象。
2. **失败回滚**：若 `do_filp_open` 返回错误指针，则调用 `put_unused_fd(fd)` 回收预留编号并返回错误码，不会留下悬空槽位。
3. **特权级返回**：整数 `fd` 写入 `regs->regs[0]`，经 `ret_to_user` 出栈恢复现场并执行 `eret` 降级回 EL0，经 Bionic 回到 `ProcessState::open_driver`。

依据：Linux 5.15 `fs/open.c` 的 `do_sys_openat2`、`fs/file.c` 的 `fd_install`，`arch/arm64/kernel/entry.S`。

**Q49: [learning] Binder 设备打开成功后，用户态 fd、内核 struct file 与 binder_proc 是如何串联的？**

进程通过文件描述符表把整数 `fd` 映射到内核 `struct file`，该文件对象一面通过 `f_op` 指向 `binder_fops`，一面通过 `private_data` 指向本次打开创建的 `binder_proc` 及其所属 `binder_context`。

```text
进程 fd → current->files->fdt[fd] → struct file
                                       ├── f_op         → binder_fops
                                       └── private_data → binder_proc → binder_context
```

1. **同句柄共享**：通过 `dup` 复制或 `fork` 继承得到的 `fd` 指向同一个 `struct file`，因而共享同一个 `binder_proc`。
2. **独立打开隔离**：同一进程再次调用 `open("/dev/binder", ...)` 会生成新的 `struct file` 与新的 `binder_proc`。

依据：Linux 5.15 `fs/file.c` 的 `fd_install`，`drivers/android/binder.c` 的 `binder_open`。

**Q50: [learning] open 返回 fd 后，后续的 ioctl 和 mmap 如何续上 binder_open 建立的上下文？**

用户态携带该 `fd` 再次发起 `ioctl` 与 `mmap` 系统调用时，VFS 通过 `fdget(fd)` 定位 `struct file` 并经 `binder_fops` 直达 `binder_ioctl` 或 `binder_mmap`，驱动函数直接从 `filp->private_data` 取出 `binder_proc` 续接状态。

1. **ioctl 续接配置**：`ProcessState::open_driver` 连续发起 `BINDER_VERSION`、`BINDER_SET_MAX_THREADS` 与 `BINDER_ENABLE_ONEWAY_SPAM_DETECTION`，`binder_ioctl` 取出 `proc` 校验协议并写入线程上限与检测开关。
2. **mmap 闭环映射**：构造函数随后调用 `mmap(nullptr, BINDER_VM_SIZE, PROT_READ, MAP_PRIVATE | MAP_NORESERVE, fd, 0)` 进入 `binder_mmap`。驱动从 `filp->private_data` 取出 `proc`，校验 `proc->tsk == current->group_leader` 后交由 `binder_alloc_mmap_handler(&proc->alloc, vma)` 建立接收 VMA、页追踪数组与初始缓冲区描述符，为后续「一次拷贝」事务接收做好准备。

依据：Android 13 `ProcessState.cpp`，Linux 5.15 `drivers/android/binder.c` 的 `binder_ioctl`、`binder_mmap`，`drivers/android/binder_alloc.c`。
