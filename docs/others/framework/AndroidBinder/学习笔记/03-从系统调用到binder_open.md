# 03 从系统调用到 binder_open：内核如何打开 Binder 设备？

[上一篇 · 从 open 到系统调用](02-从open到binder_open.md) · [Binder 总目录](../README.md)

[ProcessState.cpp](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L453) 中，servicemanager 第一次打开 Binder 设备时，执行的是这一行。

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

假设 `driver` 指向 `"/dev/binder"`，最终 `fd` 是 7。**内核先按调用号找到 openat，再按路径找到 Binder 设备，最后把打开的文件登记到进程文件描述符表的第 7 项。** 驱动只负责初始化这次打开的状态，成功时返回 0。下文沿着这两个返回值追踪整个过程。

| 此时要解决的问题 | 查找依据 | 找到的对象 |
|---|---|---|
| CPU 从哪里开始执行内核代码？ | 处理器预先配置的入口及异常类型 | 内核入口代码 |
| 用户请求了哪项服务？ | 系统调用号 | openat 处理函数 |
| 这次打开交给哪个驱动？ | 路径解析得到的节点及其操作表 | `binder_open` |
| 下次怎样找回这次打开？ | 当前进程的 fd 7 | `struct file` 及其关联的 `binder_proc` |

本文接续上一篇 AAOS 13 的 x86_64 产物，同时展开 ARM64 车机的异常入口。两条路径在 Linux 5.15 的 `do_sys_open` 汇合。以下按正常打开、使用 binderfs 的情况分析，7 是示例值。

## 一、从 open 到内核入口，四个参数是怎么传过去的？

### 1.1 两个实参怎样变成四个？

上层传入路径和打开标志。上一篇核对的构建走 Bionic 的 [__open_2](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L70)。它检查本次操作是否需要创建权限，随后把参数交给 libc 内部的汇编函数 `__openat`。把本次 64 位调用的值代入，等价于下面这行。

```cpp
__openat(AT_FDCWD, "/dev/binder", O_RDWR | O_CLOEXEC, 0);
```

| 参数 | 为什么传这个值 | x86_64 进入内核前 | ARM64 进入内核前 |
|---|---|---|---|
| `dirfd` | `AT_FDCWD` 指当前工作目录，绝对路径忽略它 | `rdi` | `x0` |
| `pathname` | 用户空间中字符串的地址 | `rsi` | `x1` |
| `flags` | 读写打开，成功执行新程序时关闭该 fd | `rdx` | `x2` |
| `mode` | 本次不创建文件，传 0 | `r10` | `x3` |
| 系统调用号 | 指定 openat，独立于四个参数 | `eax = 257` | `x8 = 56` |

这些位置由各架构的调用约定规定。Bionic 在构建时用 [gensyscalls.py](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L69) 生成汇编，汇编中的 `__NR_openat` 再由目标架构的头文件展开为编号。运行时内核收到的是寄存器里的数字和地址。

### 1.2 x86_64 执行 syscall 后，第一条内核指令在哪里？

本机 [__openat 汇编](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090) 的前三条指令完成交接。

```asm
movq %rcx, %r10          # 普通函数的第 4 个参数原在 rcx
movl $__NR_openat, %eax  # 预处理后为 257
syscall                  # 进入统一系统调用入口
```

**第一步，确定参数放在哪里。** 寄存器是 CPU 临时保存数据的位置。x86_64 的普通 C 函数调用约定，和 Linux x86_64 的系统调用约定，分别规定了参数位置。把本次四个参数代入即可看出区别。

**所有函数都用固定寄存器传参吗？** 不一定。参数位置由平台、调用约定和参数类型共同决定。约定让调用方和被调用方知道去哪里放、去哪里取参数。

以 Linux x86_64 的普通 C 函数为例，整数和指针参数通常依次使用 `rdi`、`rsi`、`rdx`、`rcx`、`r8`、`r9`，更多参数通常放在栈上。浮点参数通常使用 `xmm` 寄存器，结构体还要按类型判断。编译器内联函数时，可能根本没有实际的函数调用，也就不必为该次调用按这些位置传参。

ARM64 的普通 C 函数通常依次用 `x0`～`x7` 传递整数和指针参数，超出的参数通常放在栈上。浮点参数通常使用 `v0`～`v7`，结构体则按类型和大小判断。这里说的是 64 位 ARM，32 位 ARM 的约定不同。

本例四个参数都是整数或指针。调用 `__openat` 时，x86_64 使用 `rdi`、`rsi`、`rdx`、`rcx`，ARM64 使用 `x0`～`x3`。进入内核时还须遵循各自的系统调用约定。ARM64 此例的参数仍在 `x0`～`x3`，调用号放在 `x8`。

| 参数 | 调用 C 函数 `__openat` 时 | 执行系统调用时 |
|---|---|---|
| `dirfd` | `rdi` | `rdi` |
| `pathname` | `rsi` | `rsi` |
| `flags` | `rdx` | `rdx` |
| `mode` | `rcx` | `r10` |

前三个位置相同，是两套约定的设计选择。第四个位置不同，是因为 x86_64 的 `syscall` 指令本身会使用 `rcx`。因此，进入 `__openat` 时 `rcx` 确实保存着第四个参数 `mode`。

**第二步，先保存 mode，再执行 syscall。** `movq %rcx, %r10` 把 `mode` 的值复制到 `r10`，此时 `rcx` 暂时仍保留原值。随后 `syscall` 覆盖 `rcx`，写入 `syscall` **下一条用户态指令的地址**，供内核处理完后返回继续执行。`mode` 已保存在 `r10`，不会因此丢失。

```text
调用 __openat 时     rcx = mode
复制参数后           rcx = mode        r10 = mode
执行 syscall 后      rcx = 返回地址    r10 = mode
```

**第三步，CPU 找到内核入口。** `MSR_LSTAR` 是 x86_64 CPU 的一个专用寄存器，用来保存 64 位 `syscall` 的内核入口地址。Linux 在 [syscall_init](/home/liang/Project/AAOS13_kernel/common/arch/x86/kernel/cpu/common.c#L1788) 中，将 `entry_SYSCALL_64` 的地址写入它。

`entry_SYSCALL_64` 是 Linux 的系统调用入口汇编代码，定义在 [arch/x86/entry/entry_64.S](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/entry_64.S#L87)。CPU 执行 `syscall` 时，从 `MSR_LSTAR` 取得该地址并开始执行入口代码。此时 `eax` 里的 257 仍表示本次请求的 openat，后续由内核按编号分发。

**第四步，入口代码保存现场。** `syscall` 不会自动切换栈或把寄存器压栈。入口代码先暂存用户栈指针 `rsp`，切换到当前线程的内核栈，再将用户返回地址、原栈指针、参数等保存到栈上。这份记录按 [struct pt_regs](/home/liang/Project/AAOS13_kernel/common/arch/x86/include/asm/ptrace.h#L59) 的布局组织。

| 保存的内容 | 从哪里来 | 后续用途 |
|---|---|---|
| 用户返回地址 `ip` | `syscall` 写入的 `rcx` | 处理结束后回到用户态继续执行 |
| 用户栈指针 `sp` | 切换前的 `rsp` | 返回时恢复用户栈 |
| 参数 `di`、`si`、`dx`、`r10` | 系统调用前的对应寄存器 | 内核读取打开请求的四个参数 |
| 原调用号 `orig_ax` | `rax`，此处为 257 | 记录本次系统调用号 |

保存完成后，入口把这份 `pt_regs` 的地址和调用号传给 `do_syscall_64`。**寄存器随后可以用于调用内核函数，原来的参数仍可从保存的现场读取。**

这里仍是原来的线程在执行。它从用户态进入内核态，尚未与另一个 Binder 进程通信。只跟踪 x86_64 时，可直接读第三节的调用号分发。

## 二、ARM64 从 svc 到 C 函数，中间发生了什么？

### 2.1 CPU 为什么跳到向量表偏移 0x400？

ARM64 的普通函数和系统调用都用 `x0～x3` 传递本例的四个参数。桩保留它们，只需设置调用号并触发异常。

```asm
mov x8, __NR_openat    // x8 = 56
svc #0                 // 触发同步异常，#0 是指令立即数
```

以 64 位程序运行在 EL0、内核运行在 EL1 为例。同步异常表示处理器因当前指令转入异常处理。这里是程序主动执行 SVC 请求内核服务。

1. **启动时配置入口。** [head.S](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/head.S#L429) 取 `vectors` 的虚拟地址，写入向量基址寄存器 `VBAR_EL1`。向量表按异常来源和种类排列，每个入口占 128 字节，里面放的是可执行指令。
2. **执行 SVC 时记录现场。** CPU 将返回地址和原处理器状态分别记入 `ELR_EL1`、`SPSR_EL1`，并在 `ESR_EL1` 中记录异常原因。稍后内核会读它来区分 SVC、缺页等情况。
3. **按来源选择入口。** 来自低异常级、以 AArch64 执行的同步异常使用第 9 个入口，前面有 8 个槽位，所以偏移为 `8 × 0x80 = 0x400`。CPU 从当前 `VBAR_EL1 + 0x400` 取指。启用内核页表隔离时，可能先经跳板切换映射，再进入常规向量表。

**这里有三个不同的数。** `0x400` 决定从哪里执行异常入口，异常类别 `0x15` 表示 AArch64 的 SVC，`x8` 中的 56 才指定 openat。换成另一个系统调用，前两项仍相同。

### 2.2 为什么源码里搜不到完整的 el0t_64_sync 标签？

[entry.S 的向量表](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry.S#L505) 和[处理入口模板](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry.S#L558) 用同一组参数生成跳转指令和目标标签。阅读时先找到下面两处宏调用。

```asm
kernel_ventry  0, t, 64, sync    // 向量表内，准备栈空间并跳转
entry_handler  0, t, 64, sync    // 向量表外，生成对应的处理入口
```

汇编器把来源级别、栈选择、执行位数和异常类型拼成 `el0t_64_sync`。把第二个宏的参数代入，保留主路径后等价于下面几行。

```asm
el0t_64_sync:
    kernel_entry 0, 64          // 保存用户寄存器和异常返回信息
    mov x0, sp                  // 以现场地址作为 C 函数的第一个参数
    bl  el0t_64_sync_handler    // 调用 C 函数
    b   ret_to_user             // 处理完毕后走返回路径
```

**把栈指针写进 x0，原来的目录参数去哪了？** [kernel_entry](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry.S#L199) 已经把原来的值保存到内核栈。此时 `sp` 指向这份 `pt_regs`，C 函数收到的 `regs` 就是它的地址。于是 `regs->regs[0]` 仍是原目录参数，`regs->regs[1]` 仍是路径地址，`regs->regs[8]` 仍是 56。

### 2.3 C 代码怎样确认这是系统调用？

[el0t_64_sync_handler](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry-common.c#L610) 读取 `ESR_EL1` 的异常类别字段。下面摘录 SVC 分支。

```c
unsigned long esr = read_sysreg(esr_el1);
switch (ESR_ELx_EC(esr)) {
case ESR_ELx_EC_SVC64:
    el0_svc(regs);
    break;
// 其他同步异常分支略
}
```

[el0_svc](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry-common.c#L594) 调用 `enter_from_user_mode` 完成进入内核所需的状态记录，再调用 `do_el0_svc`。此时内核已经认出系统调用，下一步才区分 openat 和其他服务。

## 三、查系统调用表，编号怎样变成函数调用？

### 3.1 先看表是怎么建好的

系统调用表是内核内存中的函数指针数组。下标是调用号，元素是对应架构的处理函数地址。表在构建内核时就已定义。

| 架构 | 编号从哪里来 | 构建后的表项 |
|---|---|---|
| x86_64 | [syscall_64.tbl](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/syscalls/syscall_64.tbl#L268) 的 `257 common openat sys_openat`，由 [syscall_64.c](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/syscall_64.c#L14) 拼接前缀 | `[257] = __x64_sys_openat` |
| ARM64 | [unistd.h](/home/liang/Project/MyProject/AAOS13_study/common/include/uapi/asm-generic/unistd.h#L183) 定义 `__NR_openat 56` 并列出 `__SYSCALL(__NR_openat, sys_openat)` | `[56] = __arm64_sys_openat` |

以 ARM64 为例，[sys.c](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/sys.c#L55) 建表时把 `__SYSCALL` 定义成下面的形式。这里的 `##` 在预处理时拼接符号名。

```c
#define __SYSCALL(nr, sym) [nr] = __arm64_##sym,
// 将 nr 换成 56，sym 换成 sys_openat，得到数组初始化项
[56] = __arm64_sys_openat,
```

因此用户态和内核只需对编号、参数位置及含义达成一致。Bionic 的 `SYSCALLS.TXT` 负责生成用户态的桩，运行中的内核直接索引自己的数组。

### 3.2 两种架构运行时分别查哪里？

**x86_64** 的 [do_syscall_x64](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/common.c#L40) 检查编号范围后执行下面这一行。

```c
regs->ax = sys_call_table[unr](regs);
```

从右往左读。下标 `unr` 是 257，取出的函数地址指向 `__x64_sys_openat`。后面的 `(regs)` 调用该函数并传入保存的现场。等整个打开流程结束，返回值才写进 `regs->ax`。

**ARM64** 的 [do_el0_svc](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/syscall.c#L178) 把同样的动作拆成几层。以下摘录按调用顺序排列。

```c
// do_el0_svc 从保存的 x8 取出 56
el0_svc_common(regs, regs->regs[8], __NR_syscalls, sys_call_table);

// el0_svc_common 保存原始参数和调用号
regs->orig_x0 = regs->regs[0];
regs->syscallno = scno;
// … 处理需要的跟踪、过滤等入口工作
invoke_syscall(regs, scno, sc_nr, syscall_table);

// invoke_syscall 在编号有效的分支中取出函数地址
syscall_fn = syscall_table[array_index_nospec(scno, sc_nr)];
ret = __invoke_syscall(regs, syscall_fn);
```

1. [el0_svc_common](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/syscall.c#L81) 单独保存原始 `x0`，因为返回值也要占用这个位置。系统调用需要重启时，内核可以恢复第一个参数。
2. [invoke_syscall](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/syscall.c#L41) 先判断编号是否小于表的长度。有效时按编号取函数指针，越界时走未实现调用的处理路径。
3. `__invoke_syscall` 执行 `syscall_fn(regs)`。本次等价于 `__arm64_sys_openat(regs)`，传入的是整份寄存器现场。

### 3.3 为什么 fs/open.c 里写的是 SYSCALL_DEFINE4？

查表得到的入口只收一个 `regs` 指针，但打开文件需要四个参数。负责把二者接起来的是架构包装函数。先看 [fs/open.c](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L1262) 的定义。

```c
SYSCALL_DEFINE4(openat, int, dfd, const char __user *, filename, int, flags,
                umode_t, mode)
{
    if (force_o_largefile())
        flags |= O_LARGEFILE;
    return do_sys_open(dfd, filename, flags, mode);
}
```

宏名中的 4 表示四组“类型和参数名”。对照 [ARM64 的宏定义](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/include/asm/syscall_wrapper.h#L54)，展开后的逻辑分为三层，编译器可能将其中的函数内联。

1. `__arm64_sys_openat(regs)` 从保存的 `x0～x3` 取出四个值。
2. `__se_sys_openat` 按声明将它们转换为目录描述符、用户指针、标志和权限等类型。
3. `__do_sys_openat` 执行上面的大括号内容，调用 `do_sys_open`。

两种架构到此汇合。后面的文件系统代码拿到的是同一组 C 参数，无需知道调用号来自 `eax` 还是 `x8`。

## 四、VFS 怎样把路径解析成一次打开？

### 4.1 为什么 openat 又调用了 do_sys_openat2？

[do_sys_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L1248) 用 `build_open_how` 把标志和权限整理成 `struct open_how`。传统 open、openat 和较新的 openat2 可以共用内部函数 `do_sys_openat2`。这里是内核内部的普通调用，线程只进入了一次内核。

下面摘录 [do_sys_openat2](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L1219) 中从检查参数到安装 fd 的部分。先看中间的 `do_filp_open`，它必须等驱动完成打开后才会返回。

```c
int fd = build_open_flags(how, &op);
struct filename *tmp;

if (fd)
    return fd;

tmp = getname(filename);
if (IS_ERR(tmp))
    return PTR_ERR(tmp);

fd = get_unused_fd_flags(how->flags);
if (fd >= 0) {
    struct file *f = do_filp_open(dfd, tmp, &op);
    if (IS_ERR(f)) {
        put_unused_fd(fd);
        fd = PTR_ERR(f);
    } else {
        fsnotify_open(f);
        fd_install(fd, f);
    }
}
putname(tmp);
return fd;
```

1. **检查标志。** `build_open_flags` 生成内部打开参数 `op`。此处局部变量 `fd` 暂存检查结果，0 表示检查通过。
2. **复制路径。** 用户传来的只是地址。[getname_flags](/home/liang/Project/MyProject/AAOS13_study/common/fs/namei.c#L128) 通过 `strncpy_from_user` 将字符串复制到内核，供后续查找使用。地址无效时可能返回 `-EFAULT`。
3. **预留编号。** `get_unused_fd_flags` 在进程文件描述符表中占用一个空闲编号，并按 `O_CLOEXEC` 设置相应标记。假设返回 7，这时其他线程不能再分配这个编号，但第 7 项尚未指向文件对象。

### 4.2 do_filp_open 怎样找到设备节点？

Linux 虚拟文件系统（VFS）统一处理目录查找、访问检查和文件打开。沿 [do_filp_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/namei.c#L3580) 进入 [path_openat](/home/liang/Project/MyProject/AAOS13_study/common/fs/namei.c#L3547)，本次没有创建新文件，正常路径如下。

| 源码位置 | 本次做什么 | 得到什么 |
|---|---|---|
| `alloc_empty_file` | 为这次打开分配对象，保存打开标志和凭证 | `struct file *file` |
| `path_init`、`link_path_walk` | 从进程看到的根目录出发，查找 `dev` 等中间路径 | 当前查找位置 |
| `open_last_lookups` | 查找末尾的 `binder`，遇到需跟随的符号链接时继续解析目标 | 最终挂载点和目录项 |
| [do_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/namei.c#L3426) | 通过 `may_open` 检查访问条件，成功后调用 `vfs_open` | 准备执行节点的打开操作 |

**同一个设备节点可以被多次打开。** `inode` 描述路径最终指向的节点。每次独立调用 open 都会创建新的 `struct file`，记录这一次打开的状态。接下来，VFS 要从前者取得操作表，交给后者使用。

## 五、为什么打开 /dev/binder 会执行 binder_open？

### 5.1 打开之前，谁把节点和驱动关联起来？

先看 AAOS 13 [init.rc](/home/liang/Project/AAOS13/system/core/rootdir/init.rc#L268) 中的两条配置，省略了中间的权限设置等命令。

```text
mount binder binder /dev/binderfs stats=global
symlink /dev/binderfs/binder /dev/binder
```

第一条挂载 binderfs，第二条让 `/dev/binder` 指向其中的 `binder` 节点。挂载期间，[binderfs 遍历配置的设备名](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binderfs.c#L723)，调用 `binderfs_binder_device_create` 创建对应设备。这个函数给每个节点写入两项关键信息。

```c
inode->i_fop = &binder_fops;    // 该节点支持哪些操作
// …
inode->i_private = device;      // 该节点对应哪个 binder_device
```

[第一项](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binderfs.c#L158) 让多个设备共用同一组驱动函数。[第二项](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binderfs.c#L204) 让同一个函数能区分 binder、hwbinder 等设备。**路径选中节点，节点同时提供处理函数和设备身份。**

### 5.2 函数指针在哪一行被调用？

[vfs_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L956) 从路径得到 inode，把它和本次的 file 交给 [do_dentry_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L804)。下面摘录与调用驱动有关的语句。

```c
f->f_op = fops_get(inode->i_fop);
// …
error = security_file_open(f);
// … 安全检查失败时提前退出
if (!open)
    open = f->f_op->open;
if (open) {
    error = open(inode, f);
    // …
}
```

这里的 `open` 是局部函数指针。沿 [binder_fops](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L6446) 查到 `.open = binder_open` 后，就能把最后一行读成 `error = binder_open(inode, f)`。这是本次请求第一次执行 Binder 驱动的打开回调。若安全检查拒绝访问，执行流到不了这一行。

### 5.3 为什么有的源码分析还经过 misc_open？

[这份内核的 binder_init](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L6563) 在未启用 `CONFIG_ANDROID_BINDERFS` 且设备名配置非空时，才按传统方式注册 misc 设备。两种方式的差别在于谁提供 `binder_fops`。

| 打开阶段 | binderfs 节点 | 传统 misc 字符设备节点 |
|---|---|---|
| 注册 | binderfs 直接设置 `inode->i_fop` | [misc_register](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L6511) 注册带有 `binder_fops` 的 misc 设备 |
| VFS 调用的首个打开回调 | `binder_open` | [chrdev_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/char_dev.c#L373) 根据设备号找到字符设备，再调用 `misc_open` |
| 进入 Binder 前 | 操作表已经是 `binder_fops` | [misc_open](/home/liang/Project/MyProject/AAOS13_study/common/drivers/char/misc.c#L100) 按次设备号找到 misc 设备，暂存到 `file->private_data`，用 `replace_fops` 换成 `binder_fops`，再调用 `binder_open` |

这也解释了驱动里为什么要写 `is_binderfs_device(nodp)` 分支。两种入口传给它的设备信息存放在不同位置。

## 六、binder_open 为这次打开建立了什么？

[binder_open](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5558) 的两个参数 `nodp`、`filp` 就是上一步的 `inode`、`f`。驱动从节点找到设备，再为本次打开分配 `binder_proc`，把它保存到文件对象中。

### 6.1 记录谁打开了设备

以下按执行顺序摘录关键赋值，省略锁、队列等初始化语句。

```c
proc = kzalloc(sizeof(*proc), GFP_KERNEL);
if (proc == NULL)
    return -ENOMEM;
// …
get_task_struct(current->group_leader);
proc->tsk = current->group_leader;
proc->cred = get_cred(filp->f_cred);
```

1. `current` 指向正在执行 open 的线程。驱动持有线程组组长的引用，并在后面把组长的 PID 记入 `proc->pid`，因此可以识别所属进程。
2. `filp->f_cred` 保存打开文件时的凭证。驱动持有这份凭证的引用，供后续需要打开者身份的操作使用。
3. 驱动初始化内部锁、待处理工作队列和等待队列，并记录默认调度策略与优先级。当前策略不受支持时，回退到普通调度策略和 nice 0。

### 6.2 同一个 binder_open 怎样区分不同设备？

[设备选择分支](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5588) 先找出 `binder_device`，再取得它的通信上下文。下面省略 binderfs 日志目录处理。

```c
if (is_binderfs_device(nodp)) {
    binder_dev = nodp->i_private;
    // …
} else {
    binder_dev = container_of(filp->private_data,
                              struct binder_device, miscdev);
}
refcount_inc(&binder_dev->ref);
proc->context = &binder_dev->context;
binder_alloc_init(&proc->alloc);
```

- **binderfs** 直接读取创建节点时写入的 `inode->i_private`。
- **misc** 先取得 `misc_open` 暂存的 `miscdevice` 指针。这个结构嵌在 `binder_device` 里面，`container_of` 根据成员位置找回外层设备对象。

两条路径都增加设备引用计数，并让 `proc->context` 指向这个设备的上下文。后续涉及上下文管理者的操作会使用它。打开设备本身还没有把 servicemanager 注册为上下文管理者。

### 6.3 为什么最关键的是 private_data？

[binder_alloc_init](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder_alloc.c#L1094) 只记录 PID、初始化互斥锁和缓冲区链表。接下来驱动[保存本次打开的状态](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5611)，并把它登记到全局列表。

```c
filp->private_data = proc;
mutex_lock(&binder_procs_lock);
// … 检查是否已有相同 PID 的记录
hlist_add_head(&proc->proc_node, &binder_procs);
mutex_unlock(&binder_procs_lock);
```

此后，`filp->f_op` 决定**执行哪个函数**，`filp->private_data` 决定**这个函数使用哪份状态**。驱动收到文件对象就能直接取回 `proc`，无需按 PID 搜索全局列表。

同一进程独立打开两次设备，会得到两份 file 和两份 proc。若用 `dup` 复制已有 fd，两个编号引用同一个 file，因而共享同一份 proc。这个区别说明了驱动为什么把状态挂在文件对象上。

## 七、驱动返回 0，用户为什么得到 7？

### 7.1 谁把编号和文件对象绑定起来？

回到第四节暂时停下的 `do_filp_open`。成功时各层返回的对象不同。

| 返回位置 | 返回内容 | 接收方接着做什么 |
|---|---|---|
| `binder_open → do_dentry_open` | 状态码 0 | VFS 确认设备初始化成功 |
| `path_openat → do_filp_open → do_sys_openat2` | 文件指针 `f` | 对预留的编号执行 `fd_install(7, f)` |
| `do_sys_openat2 → do_sys_open → 架构入口` | 整数 7 | 写入保存的返回值寄存器 |

[fd_install](/home/liang/Project/MyProject/AAOS13_study/common/fs/file.c#L602) 在当前进程的文件描述符表中执行 `rcu_assign_pointer(fdt->fd[fd], file)`。至此第 7 项才真正指向文件对象。下面每行都从同一个 fd 出发。

```text
fd 7 → file → f_op         → binder_fops  → binder_ioctl / binder_mmap
fd 7 → file → private_data → binder_proc  → context / alloc
```

### 7.2 返回值如何回到最初那行 C++？

- **x86_64** 的分发函数把 7 写入 `regs->ax`。内核完成退出检查、恢复寄存器后，根据返回条件走 `sysretq` 或 `iretq`。线程在 `syscall` 后继续执行，`rax` 中是 7。
- **ARM64** 的 [syscall_set_return_value](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/include/asm/syscall.h#L51) 把 7 写入 `regs->regs[0]`。[ret_to_user](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry.S#L598) 走恢复路径，通过 `eret` 返回 EL0。此时 `x0` 从进入时的目录参数变成了结果 7。

返回用户态后，还要执行 Bionic 桩的剩余指令。以 [ARM64 模板](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L73) 为例，下面是 `svc #0` 后的部分。

```asm
cmn  x0, #(MAX_ERRNO + 1)   // 用 x0 + 4096 设置条件标志，保留 x0
cneg x0, x0, hi             // 若为 -4095 到 -1，取反得到正错误码
b.hi __set_errno_internal   // 错误时设置 errno 并返回 -1
ret                         // 成功时保留 x0 中的 fd
```

假设设备不存在，路径查找返回 `-ENOENT`。此时 `do_filp_open` 返回编码了错误的指针，`do_sys_openat2` 用 `put_unused_fd(7)` 释放预留编号，再用 `PTR_ERR` 取出 `-2`。Bionic 的 [__set_errno_internal](/home/liang/Project/AAOS13/bionic/libc/bionic/__set_errno.cpp#L45) 设置当前线程的 `errno = 2`，最初的 open 返回 `-1`。若打开成功，桩直接返回 7。

## 八、拿到 fd 后，ioctl 和 mmap 为什么能接着用？

[open_driver](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L458) 先配置驱动，返回成功后 [ProcessState 构造函数](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L503) 再建立接收区。它们都是新的系统调用，共用刚才打开的 file。

1. **核对协议。** `ioctl(fd, BINDER_VERSION, &vers)` 经文件操作表进入 [binder_ioctl](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5263)。它从 `filp->private_data` 取回 proc。版本查询失败或不匹配时，libbinder 关闭 fd 并返回错误。
2. **配置驱动。** `BINDER_SET_MAX_THREADS` 设置驱动可请求增加的 Binder 线程上限。随后代码还尝试配置单向调用的滥发检测。设置上限本身不会启动线程池。
3. **建立接收区。** `mmap` 经同一张操作表进入 [binder_mmap](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5527)。它检查进程归属，使用同一份 `proc->alloc`，由 [binder_alloc_mmap_handler](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder_alloc.c#L760) 登记虚拟地址范围并建立缓冲区管理信息。事务数据页在后续需要时[按需分配](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder_alloc.c#L252)。

继续阅读 [ioctl 全链路](../06-ioctl全链路.md) 和 [mmap 与一次拷贝](../05-mmap与一次拷贝.md)。

## 九、在设备上怎样核对这条路径？

在具备相应读取权限的 Android 调试设备上，可以先核对设备节点和进程持有的文件。

```bash
adb shell uname -m
adb shell readlink -f /dev/binder
adb shell 'grep binder /proc/self/mountinfo'
adb shell 'ls -l /proc/$(pidof servicemanager)/fd'
```

1. `uname -m` 显示内核架构。还需结合进程的 ELF 位数判断调用约定，尤其要注意 64 位内核上的兼容进程。
2. 将解析后的路径与挂载记录对照。如果路径指向 `/dev/binderfs/binder`，且对应挂载点使用 binder 文件系统，就可以沿 binderfs 节点的操作表继续查。
3. 在 fd 列表中找到指向该设备的链接，左侧编号就是当前持有的 fd。这里能看到打开后的状态，无法还原启动时经过的每个函数。要核对内核调用顺序，可在支持函数跟踪的调试内核上观察另一次打开，已完成的 open 不会因事后附加跟踪而重放。

> 源码范围采用 AAOS 13 的用户态代码、`AAOS13_kernel/common` 的 x86_64 入口和 `AAOS13_study/common` 的 ARM64、VFS 与 Binder 实现。文中按 Linux 5.15 源码分析，未在运行中的车机上采集调用轨迹。
