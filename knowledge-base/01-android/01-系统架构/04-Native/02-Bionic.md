# Bionic 运行库

> 以 Android 13 的 Bionic 为主，按程序真实生命周期与严格单向依赖组织：「定位与交付 → 进程启动与运行时底座 → 系统调用封装与快速路径 → NDK 规范与避坑 → 内置诊断工具 → 绕过边界与平台开发」。建议先阅读 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 与 [ELF](01-ELF.md)，动态链接器与命名空间见 [动态链接器与命名空间](03-动态链接器与命名空间.md)。

## 第一章 定位、差异与交付

**Q1: [done] Bionic 是什么，由哪些核心模块组成，Android 为什么选择自研它？**

Bionic 是 Android 平台自研的 C 标准运行库、数学库与动态链接器总称，定位等同于桌面 Linux 上的 glibc，是所有用户态原生代码（含 ART、libbinder 与 NDK 应用）接入 Linux 内核的基础层。

以 Android 13 源码为例，Bionic 由五个核心部分组成。

1. **libc（libc.so / libc.a）**：提供 POSIX 与 C 标准接口（如 `open`、`ioctl`、`mmap`、`pthread`、`malloc`），整合了上游 BSD 源码与 Android 定制实现（系统属性、Scudo 堆分配器、fdsan、fdtrack 等）。
2. **libm（libm.so / libm.a）**：提供独立的数学函数实现（如 `sin`、`cos`），沿袭 Unix 将数学库与基础 C 库分离的传统。
3. **libdl（libdl.so）**：提供 `dlopen`、`dlsym` 等动态加载接口桩，运行期由动态链接器接管并指向自身真实实现。
4. **libstdc++（libstdc++.so）**：仅提供极简 C++ ABI 运行时支持（如线程安全静态初始化 `__cxa_guard_acquire` 与纯虚函数兜底），完整 C++ 标准库由 `libc++` 提供。
5. **linker / linker64（/system/bin/linker64）**：ELF 动态链接器（对应 `PT_INTERP`），负责装载共享库、执行命名空间隔离校验与符号重定位，随后将控制权交给程序入口。

Android 选择自研 Bionic 而非直接采用 glibc，主要基于三点工程权衡。

1. **许可证边界**：glibc 使用 LGPL，而 Bionic 主体采用 BSD 协议，避免了基础用户态库向生态引入传染性合规风险。
2. **体积与移动裁剪**：去除大量桌面历史兼容包袱以节省内存与存储，并直接内置轻量 pthread、linker 命名空间隔离等 Android 平台机制。
3. **安全演进可控**：便于按 Android 版本持续集成 Scudo 分配器、FORTIFY 边界检查、MTE 内存标签、`fdsan` 和 `fdtrack` 调试能力。

依据：Android 13 `bionic/README.md`。

**Q2: [learning] Bionic 与 glibc 的核心差异是什么，哪些 POSIX 能力被刻意裁剪或禁用？**

Bionic 面向移动和嵌入式场景，在协议、体积、线程模型和系统服务集成上与桌面 Linux 的 glibc 存在明显取舍，部分桌面 POSIX 特性被刻意省略或受 SELinux 策略限制。

1. **不支持线程强制取消**：Bionic 不实现 `pthread_cancel` 与取消点机制，官方认为安全取消点开销高且极易引发锁泄漏与状态破坏，建议改用原子标志位协作退出。
2. **不支持健壮互斥锁与部分桌面头**：不提供 robust mutex，以及 `<aio.h>`、`<monetary.h>`、`<wordexp.h>` 等重型或低频 POSIX 模块。
3. **受 SELinux 与 Android 架构约束的接口**：不提供 `shm_open`/`shm_unlink`（改用 `ashmem`/`memfd`/DMA-BUF）、`crypt`、`gethostid`、`confstr` 等接口。
4. **平台原生集成能力**：在标准 C 库之外直接内置系统属性共享内存、多网络 DNS 代理、轻量内建线程库以及堆与句柄安全检测能力。

核对某符号在 Bionic 与 glibc 之间的覆盖差异，可在 AOSP 中运行 `bionic/libc/tools/check-symbols-glibc.py` 或查阅 `bionic/libc/libc.map.txt`。

依据：Android 13 `bionic/docs/status.md`。

**Q3: [learning] Bionic 为什么以 Runtime APEX 形态分发，和 /system/lib64/libc.so 是什么关系？**

Android 10 起将 Bionic 核心运行库与动态链接器封装进 Runtime APEX（`/apex/com.android.runtime`），将最底层运行时与系统其余镜像解耦，而 `/system/lib64/libc.so`、`/system/bin/linker64` 等传统路径则保留为指向 APEX 内部实体的符号链接以兼容旧程序。

1. **核心产物清单**：Android 13 的 `com.android.runtime` APEX 包含运行库（`libc`、`libm`、`libdl`、`libdl_android` 及内置堆调试辅助库）与核心可执行文件（`linker`/`linker64`、`linkerconfig`、`crash_dump`）。
2. **命名沿革**：Android 10 时期该 APEX 曾合并打包 Bionic、ART 与 Libcore，后续 ART 独立拆分至 `com.android.art`，但为兼容历史路径仍保留 `/apex/com.android.runtime` 名称。
3. **更新边界**：Android 13 中 `com.android.runtime` 声明为 `updatable: false`，其主要价值是提供清晰的模块边界与 SDK 依赖约束，而非像普通 Mainline 模块那样独立热推。

依据：Android 13 `bionic/apex/Android.bp`。

**Q4: [learning] Android 应用为什么应动态链接 libc.so，而不应静态链接 libc.a？**

Android 平台只对动态链接的 Bionic 公开符号承诺跨版本 ABI 兼容，静态链接 `libc.a` 会把随系统演进的内部通信协议固化进应用二进制中，导致跨版本失效并丧失平台级运行时能力。

1. **内部协议易随版本变化**：系统属性共享内存布局、DNS 守护进程通信协议及内核适配细节并非跨版本稳定契约，动态链接可自动匹配当前设备配套的 `libc.so`。
2. **失去动态运行时能力**：静态可执行文件无法使用动态链接器及其命名空间隔离，也无法自动获得系统升级带来的堆分配器加固、句柄防护与时区数据更新。
3. **适用边界**：`libc.a` 仅用于极少数早期引导或恢复模式（如 `init`、recovery）独立程序，普通应用与 NDK 库一律动态链接 `libc.so`、`libm.so` 和 `libdl.so`。

依据：Android 13 `bionic/libc/bionic/libc_init_static.cpp`、`bionic/README.md`。

## 第二章 进程启动与运行时底座

**Q5: [learning] 动态可执行文件启动时，Bionic 的 __libc_preinit 和 __libc_init 按什么顺序初始化运行环境？**

动态链接器装载完 `libc.so` 后，先按最高构造优先级执行 `__libc_preinit` 搭好线程存储、堆分配器、系统属性与网络客户端底座，再由主程序入口 `_start`（`crtbegin.c`）调用 `__libc_init` 登记析构器并转入 `main`。

```text
内核映射主程序与 linker → linker 自举并装载 libc.so
  → __libc_preinit（constructor(1)，早于所有其他库 C++ 静态构造）
  → 其他依赖库与主程序的 .init_array 构造函数
  → 主程序 _start → __libc_init → main(argc, argv, envp) → exit()
```

1. **__libc_preinit 阶段**：标注为 `__attribute__((constructor(1)))`，确保在任何业务代码与 C++ 全局对象构造前完成初始化。它从主线程 TLS 槽读取 `__stack_chk_guard`，同步动态 TLS 代次，依次初始化全局状态、`__libc_init_common`（含系统属性映射）、堆分配器与调试钩子、剖析信号处理器、`fork` 处理器和 `netdClientInit`。
2. **__libc_init 阶段**：所有共享库和主程序构造函数执行完毕后，`_start` 调用 `__libc_init`。它经 `__cxa_atexit` 注册主程序的 `.fini_array` 析构列表，再调用 `main` 并将返回值传给 `exit`。

依据：Android 13 `bionic/libc/bionic/libc_init_dynamic.cpp`、`bionic/libc/arch-common/bionic/crtbegin.c`。

**Q6: [learning] Bionic 的 pthread 与 ELF TLS 是如何协同支撑多线程与 thread_local 的？**

Bionic 直接基于 Linux `clone` 与 `futex` 在 `libc.so` 内部实现 `pthread`（不存在独立的 `libpthread.so`），并与动态链接器协作借助硬件线程指针（TP）及动态线程向量（DTV）实现线程局部存储（TLS）与 `thread_local` 变量。

1. **线程私有状态与 errno**：每个线程对应独立的内部线程控制块，硬件线程指针（ARM64 为 `tpidr_el0`）指向当前线程 TLS 区域。栈保护金丝雀与线程局部 `errno` 均存于此，确保多线程并发执行系统调用时错误码互不覆盖。
2. **静态 TLS 与动态 TLS**：程序启动时已装载模块的 `thread_local` 变量合入静态 TLS 块，通过相对 TP 的固定偏移快速读写。由 `dlopen` 动态加载模块的 TLS 变量由每线程的 DTV（Dynamic Thread Vector）按需分配，并借助 `generation` 代次号在模块装卸时懒更新。
3. **访问模型权衡**：编译器按模块边界选用 General Dynamic（经 `__tls_get_addr` 或 TLSDESC）或 Local/Initial Exec 等访问序列，在共享库通用性与访问开销之间折中。

依据：Android 13 `bionic/docs/elf-tls.md`、`bionic/libc/bionic/libc_init_dynamic.cpp`。

**Q7: [learning] Bionic 的 malloc 最终走到哪个分配器？**

Bionic 的 `malloc` 是统一分派入口，实际底层分配器取决于产品构建配置（常规配置或 `MALLOC_SVELTE := true` 低内存配置）以及运行期是否启用了调试或钩子分派层。

1. **常规与低内存构建**：Android 11 起多数设备默认使用 Scudo 安全分配器，部分开启 `MALLOC_SVELTE` 的内存受限配置可切换为更省 RSS 的变体或 jemalloc。
2. **运行时分派**：启用调试或抽样工具时，Bionic 通过全局分派表接管 `malloc`/`free` 调用，排查分配问题须核对产品配置与实际调用栈。
3. **统计边界**：对象释放后，分配器可能保留空闲块或延迟归还页面。进程 RSS 未立即下降，不足以证明存在等量的活跃内存泄漏。

依据：AOSP《Scudo》，Android 13 `bionic/docs/native_allocator.md`、`bionic/libc/bionic/malloc_common.cpp`。

**Q8: [learning] Bionic 的 mallopt 扩展和内存遍历接口如何使用？**

Bionic 在标准堆分配之外提供了 Android 专属 `mallopt` 控制项与存活块遍历接口，分别用于控制闲置物理页归还时机和支撑不可达内存检测（`libmemunreachable`）。

1. **延迟归还 M_DECAY_TIME**：`mallopt(M_DECAY_TIME, 0)` 要求分配器在 `free` 路径尽快归还未使用页面以压低 RSS。设为非 `0`（如 `1`，Android 应用默认启用）允许延迟归还以换取更高的释放吞吐。
2. **主动立即回收 M_PURGE**：由于分配器通常不单开后台回收线程，长驻服务在 `M_DECAY_TIME=1` 下空闲等待时可能残留偏高 RSS，可在批处理结束或转入空闲前调用 `mallopt(M_PURGE, 0)` 强制清空缓存并归还页面。
3. **存活分配遍历**：`malloc_disable`、`malloc_iterate` 与 `malloc_enable` 组合用于暂停其他线程的堆分配、枚举当前全部活跃分配块并恢复运行，是 `dumpsys meminfo --unreachable` 的底层基座。

依据：Android 13 `bionic/docs/native_allocator.md`。

**Q9: [learning] 如何在 Native 代码中正确使用 Bionic 的系统属性接口读写和监听属性变化？**

Android 系统属性由 `init` 维护在只读共享内存区（`prop_area`），Bionic 在 `__libc_init_common` 中完成映射并在 `<sys/system_properties.h>` 提供零 IPC 读路径与等待接口。Android 8（API 26）起应使用回调读取替代已废弃的 `__system_property_get`。

1. **查找并缓存句柄**：先调用 `const prop_info* pi = __system_property_find(name)` 获取属性节点指针。按名称查找成本较高，高频读取同一属性时应缓存 `pi`。
2. **一致性回调读取**：调用 `__system_property_read_callback(pi, callback, cookie)`（API 26 引入），在回调内安全取得一致的 `name`、`value`（兼容超过旧版 `PROP_VALUE_MAX = 92` 限制的长只读属性）与序列号 `serial`。
3. **阻塞等待变化**：调用 `__system_property_wait(pi, old_serial, &new_serial, &timeout)`（API 26 引入），基于序列号与 futex 挂起等待属性更新，无需轮询。
4. **写入属性与权限**：`__system_property_set(name, value)` 通过 Unix 域套接字交由 `property_service`（`init`）校验 SELinux 策略后更新，普通三方应用通常无权写入非授权属性。

依据：Android 13 `bionic/libc/include/sys/system_properties.h`。

**Q10: [learning] Bionic 的 DNS 解析为何不读 /etc/resolv.conf，应用如何走 netd 完成域名解析？**

Android 支持多网络并存（Wi-Fi、蜂窝、VPN 与按应用绑定网络）以及全局共享 DNS 缓存，因此 Bionic 不读取传统 Linux 的 `/etc/resolv.conf`，而是把标准域名解析接口统一代理给系统 `netd` 守护进程。

1. **进程启动对接**：`__libc_preinit` 调用 `netdClientInit()` 完成客户端钩子初始化，接管网络标记与按网络 ID（`netId`）路由。
2. **标准接口透明生效**：应用调用标准 POSIX `getaddrinfo` 时，Bionic 内部转发到 `android_getaddrinfofornet` / `android_getaddrinfofornetcontext`，将查询发往 `netd`（`dnsproxyd`）完成解析并命中系统级缓存。
3. **排查边界**：由于解析结果受 `netd` 缓存、进程绑定网络和 Private DNS（DoT）影响，调试 Android 原生域名解析异常时应检查 `dumpsys dnsresolver` 与网络绑定，而不是查找 `/etc/resolv.conf`。

依据：Android 13 `bionic/libc/bionic/libc_init_dynamic.cpp`、`bionic/libc/dns/net/getaddrinfo.c`。

## 第三章 系统调用封装与快速路径

**Q11: [learning] 为什么用户态不能直接调用内核函数，Bionic 在其中起什么作用？**

Linux 借助 CPU 特权级与 MMU 页表权限隔离用户空间与内核空间，EL0 代码无权读写或跳转内核地址。Bionic 同样运行在 EL0、没有任何额外特权，它并非直接调用内核函数，而是按架构 ABI 整理参数并执行受控陷入指令 `svc #0`，由硬件把控制权交给内核固定入口。

1. **硬件拦截原理**：ARM64 Linux 用 `TTBR0_EL1` 管理用户态低地址页表、用 `TTBR1_EL1` 管理内核高地址页表，且内核页表项通过 `AP` 与 `UXN` 位禁止 EL0 读写和执行。EL0 越界访问会触发 Data Abort 或 Instruction Abort，内核随后投递 `SIGSEGV` 终止进程（详见 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 第一章）。
2. **Bionic 同处 EL0 的合法入口**：Bionic 同样不能用 `bl` 跳转至 `sys_openat` 或 `binder_open`，而是执行 EL0 允许使用的 `svc #0`。该指令不接受用户指定跳转地址，而是由 CPU 强制提权至 EL1 并跳入向量表固定槽位 `vbar_el1 + 0x400`，再由内核查 `sys_call_table` 执行对应服务。
3. **Bionic 的实际职责**：以 `ProcessState::open_driver()` 调用 `open("/dev/binder", ...)` 为例，Bionic 不感知 Binder 业务，只负责参数规整、按 ABI 装参、触发 `svc #0` 并在返回 EL0 后转换错误码。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、`bionic/libc/bionic/open.cpp`。

**Q12: [learning] 代码里写的是 open，为什么 Bionic 内部要转调 __openat，extern "C" 起什么作用？**

ARM64 等现代 Linux 通用系统调用表已移除传统 `open` 系统调用，统一由 `openat` 承接。Bionic 在 `open.cpp` 中完成参数规整后转发给 `__openat`，并用 `extern "C"` 禁止 C++ 名称修饰以匹配底层汇编符号（符号修饰原理见 [ELF](01-ELF.md) 第三章）。

`bionic/libc/bionic/open.cpp` 的核心实现摘录如下。

```cpp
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

1. **条件提取 mode**：仅当 `flags` 包含 `O_CREAT` 或 `O_TMPFILE` 时，`needs_mode` 返回 `true` 并经 `va_arg` 读取第 3 个权限参数。打开已存在的 `/dev/binder` 时跳过提取，`mode` 保持为 `0`。
2. **补齐标志与传入 AT_FDCWD**：`force_O_LARGEFILE` 补齐大文件标志位以保持大文件语义一致。`openat` 首参需传入基准目录 `AT_FDCWD`，但对 `/` 开头的绝对路径 `/dev/binder`，内核路径解析直接从根目录起步。
3. **extern "C" 符号匹配**：`open.cpp` 由 C++ 编译器编译，声明 `extern "C"` 可抑制 Name Mangling，使未定义引用按未修饰符号名 `__openat` 与底层汇编标号精确链接。

依据：Android 13 `bionic/libc/bionic/open.cpp`。

**Q13: [learning] Bionic 里的 __openat 汇编 stub 是手写的吗，为什么还要加 .hidden？**

不是手写的。Bionic 通过文本描述表 `SYSCALLS.TXT` 声明系统调用签名，在构建期由 `gensyscalls.py` 自动生成各架构汇编 stub，并对双下划线内部符号附加 `.hidden` 限制其符号可见性。

1. **stub 的职责**：系统调用 stub 是标准化的短汇编封装，固定执行「装载系统调用号 → 触发陷入指令 → 转换错误码并返回」。
2. **三层构建映射**：`bionic/libc/SYSCALLS.TXT` 声明 `int __openat:openat(int, const char*, int, mode_t) all`（返回类型、用户态符号名、内核系统调用名、参数签名与支持架构）。Soong 构建时运行 `gensyscalls.py` 输出各架构汇编（如 `syscalls-arm64.S`）并编入 `libc_syscalls.a`，最终与 `open.cpp` 目标文件合并生成 `libc.so`。
3. **控制可见性 .hidden**：`gensyscalls.py` 为双下划线开头的内部符号自动追加 `.hidden` 伪指令。`__openat` 仅在 `libc.so` 静态合并阶段内部可见，不进入 `.dynsym` 动态符号表，防止外部模块绕过公开 `open()` 直接调用私有桩函数。

依据：Android 13 `bionic/libc/SYSCALLS.TXT`、`bionic/libc/tools/gensyscalls.py`。

**Q14: [learning] Bionic 的汇编 stub 拿到内核返回值后，怎样把负错误码转成 -1 和 errno？**

Linux 内核以非负整数表示成功（如 `fd = 3`）、以 `[-MAX_ERRNO, -1]` 区间的负数表示失败（如 `-13` 对应 `-EACCES`），而 POSIX C 规范要求失败时返回 `-1` 并将正数错误码写入当前线程 TLS 的 `errno`。汇编 stub 在切回 EL0 后立即完成该转换（指令含义见 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 第二章）。

由 `gensyscalls.py` 生成的 ARM64 `__openat` 汇编如下。

```arm64
ENTRY(__openat)
    mov     x8, __NR_openat         // 装入系统调用号 56
    svc     #0                      // 陷入 EL1，内核返回值写入 x0
    cmn     x0, #(MAX_ERRNO + 1)    // 判定 x0 是否落在 [-MAX_ERRNO, -1]
    cneg    x0, x0, hi              // 若命中错误区间，对 x0 取反得到正错误码
    b.hi    __set_errno_internal    // 写入当前线程 TLS errno 并返回 -1
    ret                             // 成功时直接返回非负 fd
END(__openat)
.hidden __openat
```

1. **失败路径**：内核返回负值（如 `-13`）后，`cmn` 置位无符号高于条件 `hi`，`cneg` 将其取反为 `13`，再尾调用 `__set_errno_internal` 存入第二章初始化好的线程局部 `errno` 并返回 `-1`。
2. **成功路径**：内核返回非负 `fd` 时不命中 `hi` 条件，直接执行 `ret` 将 `fd` 返回给 `open.cpp`。
3. **返回前句柄钩子**：`open.cpp` 返回前经 `FDTRACK_CREATE` 宏包装结果，当进程启用了句柄泄漏追踪（见第五章）时登记有效 `fd` 的创建调用栈，失败 `-1` 则直接透传。

依据：Android 13 `bionic/libc/tools/gensyscalls.py`、`bionic/libc/bionic/open.cpp`。

**Q15: [learning] 以 Binder open 为例，Bionic 的完整执行流程是什么？**

当 `ProcessState::open_driver()` 调用 `open("/dev/binder", O_RDWR | O_CLOEXEC)` 时，Bionic 按「动态符号跳转 → `open.cpp` 参数规整 → `.hidden __openat` 汇编陷入 → 内核返回错误码转换 → 返回收尾」五个阶段完成跨特权级调用并将 `fd` 返回给 libbinder。

```text
1. 动态链接跳转  ProcessState::open_driver() → open@PLT → GOT → libc.so 的 open()
2. C 层预处理    bionic/libc/bionic/open.cpp
                   needs_mode=false → mode=0；force_O_LARGEFILE(flags)
                   经 extern "C" 调用内部隐藏符号 __openat(AT_FDCWD, "/dev/binder", flags, 0)
3. 汇编陷入内核  构建期生成的 ARM64 stub（.hidden __openat）
                   x0..x3 装载四参，mov x8, #56，执行 svc #0 从 EL0 切入 EL1
4. 内核执行      sys_call_table[56] → __arm64_sys_openat → VFS → misc_open/binderfs → binder_open
                   完成 binder_proc 创建与 fd_install，返回值写入 x0 后经 eret 降回 EL0
5. 返回与收尾    汇编 stub 判定 x0：负错误码经 cneg + __set_errno_internal 转 TLS errno 返 -1
                   非负 fd 直接 ret 回 open.cpp，经 FDTRACK_CREATE 包装后返回给 ProcessState
```

理解整条链路须明确三条边界。

1. **职责隔离**：Bionic 对 `/dev/binder` 与普通文件的打开路径完全一致，设备识别、权限校验与 `binder_proc` 创建均在内核完成。
2. **ABI 转换**：用户态 C 函数名不进入内核，跨特权级边界时仅传递 `x0`–`x3` 实参、系统调用号 `x8 = 56` 与 `svc #0` 陷入事件。
3. **后续调用复用**：`ProcessState` 拿到 `fd` 后继续发起的 `ioctl`、`mmap` 与最终 `close`，均沿用同一套「libc 包装 → 汇编 stub → `svc #0` → 返回转换」机制。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、`bionic/libc/bionic/open.cpp`、`bionic/libc/SYSCALLS.TXT`。

**Q16: [learning] Bionic 如何通过 vDSO 加速 clock_gettime 等调用，何时回退到真实系统调用？**

`libc.so` 在启动初始化阶段通过 `__libc_init_vdso` 解析内核映射的 vDSO ELF 符号表并缓存函数指针，后续调用 `clock_gettime` 等高频只读时间接口时直接跳转用户态 vDSO 函数，仅在目标符号缺失时回退到真实系统调用（vDSO 与 `auxv` 原理见 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 第三、四章）。

```cpp
// bionic/libc/bionic/vdso.cpp（摘录）
int clock_gettime(int clock_id, timespec* tp) {
  auto vdso_clock_gettime = reinterpret_cast<decltype(&clock_gettime)>(
    __libc_globals->vdso[VDSO_CLOCK_GETTIME].fn);
  if (__predict_true(vdso_clock_gettime)) {
    return vdso_return(vdso_clock_gettime(clock_id, tp));
  }
  return __clock_gettime(clock_id, tp);
}
```

1. **启动期符号解析**：`__libc_init_vdso` 调用 `getauxval(AT_SYSINFO_EHDR)` 取得内核映射的 vDSO 首地址，遍历 `SHT_DYNSYM` 与 `PT_DYNAMIC` 解析出 `clock_gettime`、`clock_getres`、`gettimeofday`、`time` 四个符号地址并存入 `__libc_globals->vdso`。
2. **命中快速路径**：若函数指针非空，直接执行用户态 vDSO 代码读取内核只读共享时钟页，全程不执行 `svc #0`。若返回负错误码，经 `vdso_return` 写入 `errno = -result` 并返回 `-1`。
3. **回退条件**：若内核未提供 vDSO（`AT_SYSINFO_EHDR == 0`）或未导出对应符号，则自动回退到 `__clock_gettime` 等真实系统调用（其中 `time()` 因 ARM64 无 `time(2)` 系统调用，回退调用 `gettimeofday()`）。

依据：Android 13 `bionic/libc/bionic/vdso.cpp`。

## 第四章 应用与 NDK 开发规范及避坑

**Q17: [learning] 编写跨平台原生代码时，如何区分使用 __BIONIC__、__ANDROID__、__ANDROID_API__ 和 __ANDROID_NDK__？**

这组宏分别标识 C 运行库、目标操作系统、构建目标 API 级别与是否处于 NDK 应用构建环境，混用容易在宿主机 Bionic 或平台源码复用场景下触发条件编译误判。

1. **__BIONIC__**：判断当前是否使用 Bionic C 库，适合包裹系统属性等 Bionic 专属 API（同维度对照为 `__GLIBC__`、`__APPLE__`、`_WIN32`）。
2. **__ANDROID__**：判断目标是否为 Android 设备环境，仅在平台代码需要区分设备侧与宿主机（含 host Bionic）行为时使用。
3. **__ANDROID_API__**：判断当前编译针对的最低 API 级别（如 `#if __ANDROID_API__ >= 26`），用于按版本启用新 NDK 符号。注意在 AOSP 未定版开发分支中该值常临时设为 `10000`。
4. **__ANDROID_NDK__**：区分同一份代码是作为应用 NDK 代码构建，还是作为 AOSP 平台组件构建（平台侧可使用非 NDK 私有接口，应用侧须坚守公开 API）。
5. **内核与位宽宏**：判断 Linux 内核特性（如 `/proc` 或特定 syscall）应使用 `__linux__`，判断指针位宽使用 `__LP32__`/`__LP64__`，判断架构使用 `__arm__`、`__aarch64__`、`__i386__`、`__x86_64__`。

依据：Android 13 `bionic/docs/defines.md`。

**Q18: [learning] 使用 Bionic 编写系统调用循环时，为什么常用 TEMP_FAILURE_RETRY，却绝不能包裹 close？**

Android 进程（尤其是 Zygote 派生的所有应用）天然注册了多个不可忽略的信号处理器（例如 ART 用 `SIGSEGV` 优化空指针检查），阻塞类系统调用随时可能因信号中断返回 `-1` 且 `errno == EINTR`，需按操作语义分别处理。

1. **常规可重试调用**：对 `read`、`write`、`open` 等无超时阻塞调用，用 `<unistd.h>` 提供的 `TEMP_FAILURE_RETRY(expr)` 在返回 `-1` 且 `errno == EINTR` 时自动重试。
2. **严禁包裹 close**：在 Linux 与 Android 上，即使 `close(fd)` 返回 `EINTR`，该 `fd` 编号通常也已被内核释放并可能立刻被其他线程的新 `open` 复用。盲目重试 `close` 会误关其他线程刚打开的文件描述符，引发数据损坏或触发句柄校验崩溃。
3. **带超时的调用**：对 `poll`、`epoll_wait`、`select` 等含相对超时的调用不能直接套用 `TEMP_FAILURE_RETRY`，否则持续收到信号会导致超时无限延长。应改用显式循环，每次因 `EINTR` 重试前依据单调时钟重算剩余超时时间。

依据：Android 13 `bionic/docs/EINTR.md`。

**Q19: [learning] 32 位 Bionic 的 off_t、sigset_t、time_t 和 pthread_mutex_t 有哪些 ABI 陷阱，开发时如何规避？**

64 位 Bionic（LP64）中这四个类型均与标准对齐，但 32 位 Bionic（LP32）受历史 ABI 布局锁定存在字长过窄问题，处理大文件、实时信号、2038 年时间戳或大 PID 场景时需针对性规避。

1. **32 位 off_t 限制在 2 GiB**：Bionic 默认在 `open` 时自动补加 `O_LARGEFILE`，但 32 位 `off_t` 仍为有符号 32 位。在 NDK r15 及以上且目标 API 达到 24 时开启 `_FILE_OFFSET_BITS=64` 可完整切换为 64 位偏移接口，而目标 API 低于 21 时因缺少 64 位符号会导致编译失败。
2. **32 位 sigset_t 放不下实时信号**：LP32 的 `sigset_t` 与 `struct sigaction` 过小无法表示实时信号，Android 9（API 28）起需改用 `sigset64_t`、`struct sigaction64` 及 `sigprocmask64`/`sigaction64` 等 64 后缀接口。
3. **32 位 time_t 的 2038 年溢出**：LP32 的 `time_t` 为 32 位，内核接口仍沿用 32 位 `timespec`，Bionic 仅提供 `<time64.h>` 的 `time64_t` 有限绕过，根本解法是迁移至 64 位 ABI。
4. **32 位 pthread_mutex_t 的 16 位 TID 上限**：LP32 的互斥锁仅留 16 位存持有者 TID，若宿主机 `/proc/sys/kernel/pid_max` 超过 65536 会触发死锁或中止，宿主机跑 32 位 Bionic 测试时须先将 `pid_max` 限制在 65536。

依据：Android 13 `bionic/docs/32-bit-abi.md`、`bionic/README.md`。

**Q20: [learning] 如何通过 Bionic 的 FORTIFY 机制在编译期和运行期拦截缓冲区与接口误用？**

Bionic FORTIFY 通过在公开头文件中结合 Clang 编译器内建对象大小推导（`__builtin_object_size`）与运行期检查包装函数，在性能开销极低的前提下提前阻断缓冲区溢出与非法 API 传参。

1. **启用方式**：在构建参数中定义 `-D_FORTIFY_SOURCE=2`（需配合 `-O1` 及以上优化，Android 平台与 NDK 构建系统通常默认开启）。
2. **编译期拦截**：当编译器能静态确定目标缓冲区大小且拷贝长度必然越界（如 `memcpy`、`strcpy`、`sprintf`）时，直接报编译错误阻断缺陷流入产物。
3. **运行期检查**：长度仅在运行期可知时，头文件重载将调用导向 `__*_chk` 包装函数校验越界。Bionic 还在运行期把多种接口误用纳入 FORTIFY 报错中止，包括使用无效 `pthread_t`（API 26）、使用已销毁的 `pthread_mutex_t` 或传入空 `FILE*`/`DIR*`（API 28），以及在 `printf` 族中使用 `%n`（API 29）。

依据：Android 13 `bionic/docs/status.md`、`bionic/libc/bionic/fortify.cpp`。

## 第五章 内置安全与诊断工具

**Q21: [learning] Bionic 的 Malloc Debug 如何启用，怎样排查原生内存越界与泄漏？**

Malloc Debug 是 Bionic 内置的堆分配垫片层（`libc_malloc_debug`），通过拦截 `malloc`/`free`/`realloc` 等调用插入前后哨兵字节或记录分配栈，无需重编应用即可定位堆越界、释放后使用与内存泄漏。

1. **常用选项组合**：`guard`（含 `front_guard` `0xaa` 与 `rear_guard` `0xbb`，默认各 32 字节，释放时检查是否被踩踏）、`backtrace[=N]`（记录每次分配调用栈，默认 16 帧）、`leak_track`（退出时报告未释放块）与 `fill`（填充特征字节暴露 UAF）。
2. **平台原生进程启用**：在 `adb shell` 中导出 `export LIBC_DEBUG_MALLOC_OPTIONS="backtrace guard"` 后启动目标命令，或用 `setprop libc.debug.malloc.program <程序名>` 与 `setprop libc.debug.malloc.options backtrace` 配置后重启进程。
3. **应用进程启用**：非 root 调试包在 APK 中打包 `wrap.sh` 导出 `LIBC_DEBUG_MALLOC_OPTIONS`。root 设备可设置 `setprop wrap.<包名> '"LIBC_DEBUG_MALLOC_OPTIONS=backtrace logwrapper"'` 并重启应用（Android 12 上需配合 `setprop dalvik.vm.force-java-zygote-fork-loop true` 并重启框架），在 logcat 见到 `malloc debug enabled` 即生效。
4. **导出与分析泄漏**：启用 `backtrace` 后执行 `adb shell am dumpheap -n <PID> /data/local/tmp/heap.txt`，或执行 `adb shell dumpsys meminfo --unreachable <PID>` 获取不可达内存分配堆栈（原生库保留符号或事后用 `ndk-stack` 解析）。

依据：Android 13 `bionic/libc/malloc_debug/README.md`。

**Q22: [learning] Bionic 的 fdsan 如何检测 double-close 和 use-after-close，开发时如何接入？**

POSIX 强制每次打开返回最小可用整数 `fd`，多线程下误关句柄常导致另一线程刚复用的句柄报错或数据串写。Android 10（API 29）引入的 `fdsan`（File Descriptor Sanitizer）通过为每个 `fd` 绑定 64 位所有者标签，在关闭时校验归属以精准捕获 `double-close` 与 `use-after-close`。

1. **标签与校验原理**：64 位标签由 8 位所有者类型（`enum android_fdsan_owner_type`）和 56 位唯一标识（Native 对象地址或 Java 对象 `identityHashCode`）构成。若关闭带标签的 `fd` 时未提供匹配标签（如直接裸调 `close(fd)`），`fdsan` 立即触发告警或中止并输出调用栈。
2. **默认严格度演进**：Android 10 默认为 `WARN_ONCE`（记 logcat 并生成 tombstone 后降级继续），Android 11（API 30）起默认升级为 `FATAL`（直接中止进程）。代码可在运行期通过 `<android/fdsan.h>` 的 `android_fdsan_set_error_level` 调整级别。
3. **推荐接入方式**：平台与 NDK C++ 代码优先使用 RAII 封装（如 `android::base::unique_fd` 或自定义封装），创建时调用 `android_fdsan_exchange_owner_tag(fd, 0, tag)` 认领所有权，析构时调用 `android_fdsan_close_with_tag(fd, tag)` 释放。
4. **稀疏覆盖排查陷阱**：若进程中只有部分句柄接入 `fdsan`，报错栈可能落在使用了 `unique_fd` 的无辜旁观线程（因肇事线程提前关掉了它的 `fd` 导致编号复用）。扩大同进程内 `unique_fd` 覆盖率即可锁定真正的重复关闭点。

依据：Android 13 `bionic/docs/fdsan.md`、`bionic/libc/include/android/fdsan.h`。

**Q23: [learning] Bionic 的 fdtrack 与 libfdtrack.so 如何使用，排查 fd 泄漏有哪些代价与策略？**

`fdtrack` 是 Android 11（API 30）引入的文件描述符泄漏追踪机制，由 Bionic 内部句柄创建/销毁钩子（如第三章 `open.cpp` 中的 `FDTRACK_CREATE`）与实现栈回溯的 `libfdtrack.so` 两部分组成。

1. **启用与导出**：在目标进程中调用 `dlopen("libfdtrack.so", RTLD_GLOBAL)` 即可自动注册追踪钩子开始记录每个 `fd` 的创建调用栈。需要输出时调用 `fdtrack_dump` 或向进程发送保留信号 `BIONIC_SIGNAL_FDTRACK`（定义于 `<bionic/reserved_signals.h>`），结果输出至 logcat。
2. **自定义回调接口**：平台组件可引入 `<bionic/fdtrack.h>`，通过 `android_fdtrack_compare_exchange_hook` 注册自定义异步信号安全回调（Bionic 会自动跳过 `vfork` 期间的线程）。
3. **性能代价与分级策略**：`libfdtrack` 选用 `libunwindstack` 以便穿透 ART Java/Native 混合栈，但单次创建回溯开销较大，不适合在 `system_server` 等延迟敏感进程常开。生产推荐阈值触发策略：定期检查 `fd` 数量，跨过低阈值时动态开启采样，跨过高阈值时导出日志再中止。

依据：Android 13 `bionic/docs/fdtrack.md`。

## 第六章 系统调用绕过边界与平台开发

**Q24: [learning] Go runtime、musl 等非 Bionic 运行时为什么能不经 Bionic 发起系统调用？**

Linux 内核对外暴露的是硬件级系统调用 ABI（寄存器约定 + 系统调用号 + 陷入指令），并不绑定特定 C 运行库。只要语言运行时或静态库自带符合该架构 ABI 的 `svc #0` 汇编封装，即可独立与 Linux 内核通信。

1. **Go runtime 与 musl 的做法**：禁用 cgo 的 Go 程序在 `runtime` 包内自带各架构 `Syscall` 汇编直接发 `svc #0`。使用 `musl` 静态编译的命令行工具则把 musl 自身的系统调用 stub 直接编进可执行文件。
2. **在 Android 上的功能缺口**：绕过 Bionic 后，这类程序只能使用纯 Linux 内核接口，无法走 `netd` 完成 Android 多网络 DNS 解析，也无法使用前面章节所述的系统属性共享内存、Scudo、`fdsan` 与 `fdtrack`。

依据：Linux `syscall(2)` 手册，Android 13 `bionic/README.md`。

**Q25: [learning] 为什么内联汇编直接执行 svc #0 能绕过对 libc.so 的 PLT/GOT 或 Inline Hook？**

用户态 Native Hook 依赖在「调用方进入 `libc.so` 函数」的路径上插桩，而内联汇编把 `svc #0` 指令直接生成在业务函数自身代码段里，执行流根本不经过 GOT 表与 `libc.so` 入口，因此不会被针对 `libc.so` 的用户态 Hook 捕获（PLT/GOT 与内联汇编基础见 [ELF](01-ELF.md) 第三章与 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 第三章）。

```text
常规路径（可被 Hook）  业务代码 → PLT/GOT 表（PLT Hook 点）→ libc.so 入口（Inline Hook 点）→ svc #0 → 内核
内联路径（绕过用户态） 业务代码内直接装 x0..x3、x8 → svc #0 ────────────────────────→ 内核（仍受 seccomp 拦截）
```

1. **绕过 PLT/GOT Hook**：PLT/GOT Hook 改写的是外部符号 GOT 槽位，内联汇编不引用任何外部符号，不经过 GOT 跳转。
2. **绕过 Inline Hook**：Inline Hook 改写的是 `libc.so` 函数开头指令，内联汇编不跳转进 `libc.so` 代码段，该改写不会触发。
3. **仍受内核层约束**：内联 `svc #0` 只能绕过用户态 Hook，陷入 EL1 后仍受内核 `seccomp-bpf` 白名单、DAC 与 SELinux 校验，无法越权。

依据：Android 13 `bionic/libc/bionic/open.cpp`，[Native 稳定性](06-Native稳定性.md)。

**Q26: [learning] Android 中所有用户态到内核态的系统调用都必须经过 Bionic 吗？**

不是。进入 Linux 内核的硬件本质是执行处理器陷入指令（如 ARM64 的 `svc #0`）并满足内核寄存器 ABI，内核只校验权限、SELinux 与 seccomp 策略，不强制调用必须来自 Bionic。但实际工程中绝大多数 Android 进程都经 Bionic 发起系统调用。

结合前面各章与 [动态链接器与命名空间](03-动态链接器与命名空间.md)，不经过动态 `libc.so` 发起系统调用（或无需陷入内核）的四类典型场景如下。

1. **动态链接器自举阶段**：`linker64` 在装载 `libc.so` 之前无法调用动态 `libc`，通过静态链接 `libc_nomalloc` 中的汇编 stub 直接执行 `svc #0`。
2. **非 Bionic 运行时与静态二进制**：Go runtime、静态链接 musl 的工具或纯汇编程序自带系统调用封装，按架构 ABI 直接发起 `svc #0`。
3. **安全与反 Hook 场景**：安全检测、加固或隔离崩溃收集代码通过内联汇编直接执行 `svc #0`，绕过针对 `libc.so` 的 PLT/GOT 或 Inline Hook。
4. **vDSO 快速路径**：对 `clock_gettime`、`gettimeofday` 等高频只读调用，Bionic 优先跳转内核映射的 vDSO 共享页直接读内存返回，全程不执行 `svc #0`。

普通应用与系统服务仍应通过 Bionic 发起系统调用，原因有三点。

1. **绕不过内核安全边界**：Zygote 派生的应用进程默认挂载 seccomp-bpf 白名单（原理与分工见 [ARM64 与系统调用基础](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md) 与 [应用沙箱](../../03-系统服务/05-权限与安全/01-应用沙箱.md)），手写 `svc #0` 触发白名单外调用号仍会被内核以 `SIGSYS` 终止。
2. **保留平台封装与诊断能力**：绕过 Bionic 会跳过线程局部 `errno` 维护、`fdsan` 所有权校验、`fdtrack` 泄漏追踪与 FORTIFY 检查，且无法透明接入 `netd` DNS 与系统属性共享内存。
3. **屏蔽跨架构 ABI 差异**：ARM、ARM64、x86 与 x86_64 的系统调用号、寄存器与 32/64 位结构体布局各不相同，手写汇编需自行维护全部架构兼容。

依据：Android 13 `bionic/linker/Android.bp`、`bionic/libc/bionic/vdso.cpp`、AOSP `bionic/libc/seccomp/`。

**Q27: [learning] 在 AOSP 平台开发中，何时应给 Bionic 新增系统调用封装，标准流程是什么？**

给 Bionic 增加系统调用封装的默认原则是「非必要不新增」：仅当该系统调用属于 POSIX 标准、已被 glibc/musl 等主流 C 库封装，或平台内存在多处跨项目通用需求时才纳入 Bionic，否则应直接在业务代码中使用通用 `syscall(3)`。

确需新增时，Android 13 Bionic 规定了六个标准步骤。

1. **登记系统调用表**：在 `bionic/libc/SYSCALLS.TXT` 按签名格式新增条目，由构建期 `gensyscalls.py` 自动生成各架构汇编 stub。
2. **补齐常量与头文件声明**：确认内核 UAPI 头文件是否已含常量（必要时先同步 UAPI 头文件），再在 `bionic/libc/include/` 对应头文件中声明函数并标注 `__INTRODUCED_IN(api)`。
3. **补充简洁注释**：在头文件写明单句功能、返回值与错误语义、引入的 Android 版本及 Android 特有差异。
4. **导出符号版本**：将新符号加入 `bionic/libc/libc.map.txt` 对应 API 版本区段。
5. **处理 32/64 位大整数参数**：若含 `off_t`/`off64_t` 等 64 位参数，需分别评估 `foo` 与 `foo64` 变体并在 32 位和 64 位架构实测。
6. **补充单元测试**：在 `bionic/tests/` 编写测试验证参数编组、符号导出与错误返回（内核行为本身由 LTP 覆盖），并用 `strace` 核对实际发出的系统调用号。

依据：Android 13 `bionic/README.md`。

**Q28: [learning] 如何编译并运行 Bionic 单元测试与基准测试验证原生库改动？**

修改 Bionic 头文件或实现后，应先做全树编译影响验证，再结合设备侧 gtest、宿主机对照测试与微基准测试核验正确性和性能。

1. **全树编译核对**：修改 `libc` 头文件等高影响变更后，执行 `make checkbuild` 覆盖测试与开发者工具模块，避免普通 `make` 漏掉破坏。
2. **设备侧单元测试**：在 `$ANDROID_ROOT/bionic` 执行 `mma` 并同步至设备，随后运行 `/data/nativetest64/bionic-unit-tests/bionic-unit-tests`（以及 `-static` 静态版本，可用 `--gtest_filter="malloc*"` 过滤子集）。用 GDB 挂载调试时附加 `--no-isolate` 禁止每用例独立 fork。
3. **CTS 与宿主机对照**：运行非 root 兼容性校验可执行 `cts-tradefed run singleCommand cts --skip-preconditions -m CtsBionicTestCases`。在 x86/x86_64 lunch 环境下可通过 `./tests/run-on-host.sh 64` 或 `./tests/run-on-host.sh glibc` 与宿主机 glibc 行为横向核对。
4. **分配器与微基准测试**：构建 `mmma -j bionic/benchmarks` 后，运行 `/data/benchmarktest64/bionic-benchmarks/bionic-benchmarks`，建议附加 `--benchmark_repetitions=10 --benchmark_report_aggregates_only=true --bionic_cpu=3` 绑核以减少大小核迁移抖动。

依据：Android 13 `bionic/README.md`、`bionic/docs/native_allocator.md`。
