# Bionic：C 运行库、系统调用封装、动态链接器与调试工具

> 以 Android 13 的 Bionic 为主，按「基础定位 → 核心机制 → 动态链接加载 → 命名空间治理 → 应用与 NDK 开发避坑 → 堆分配与调优 → 排障工具与平台开发」七章由浅入深展开。

## 第一章 基础定位与分发形态

**Q1: [learning] Bionic 是什么，由哪些核心模块组成，Android 为什么选择自研它？**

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

Bionic 面向移动和嵌入式场景，在协议、体积、并发语义和系统服务集成上与桌面 Linux 的 glibc 有显著差异，部分桌面 POSIX 特性被刻意省略或因 SELinux 安全策略而禁用。

1. **不支持线程强制取消**：Bionic 不实现 `pthread_cancel` 与取消点机制，官方认为安全取消点代价高且极易引入锁泄漏和状态破坏，建议改用原子标志位或显式退出通知。
2. **不支持健壮互斥锁与部分桌面头**：不提供 robust mutex，以及 `<aio.h>`、`<monetary.h>`、`<wordexp.h>` 等重型或冷门 POSIX 模块。
3. **受 SELinux 与系统模型约束的接口**：不提供 `shm_open`/`shm_unlink`（改用 `ashmem`/`memfd`/DMA-BUF）、`crypt`、`gethostid`、`confstr` 等接口。
4. **Android 专属子系统**：内置共享内存系统属性、`netd` 代理 DNS、`fdsan`、`fdtrack`、Scudo 分配器及动态链接器命名空间，这些能力在标准 glibc 中并不存在。

排查某符号在 Bionic 与 glibc 间的差异，可在 AOSP 源码中运行 `bionic/libc/tools/check-symbols-glibc.py` 或查阅 `bionic/libc/libc.map.txt`。

依据：Android 13 `bionic/docs/status.md`。

**Q3: [learning] Bionic 为什么以 Runtime APEX 形态分发，和 /system/lib64/libc.so 是什么关系？**

Android 10 起将 Bionic 核心运行库与动态链接器封装进 Runtime APEX（`/apex/com.android.runtime`），以便将平台最底层运行时与系统其余镜像解耦，而 `/system/lib64/libc.so`、`/system/bin/linker64` 等传统路径则保留为指向 APEX 内部实体的符号链接以维持旧程序兼容。

1. **包含的核心产物**：Android 13 的 `com.android.runtime` APEX 包含 `libc`、`libm`、`libdl`、`libdl_android`、`libc_malloc_debug`、`libc_malloc_hooks`，以及 `linker`/`linker64`、`linkerconfig` 和 `crash_dump`。
2. **命名历史与边界**：Android 10 时期该 APEX 曾合并打包 Bionic、ART 与 Libcore，后来 ART 独立拆分至 `com.android.art`，但为兼容历史应用的硬编码路径仍沿用 `/apex/com.android.runtime`。
3. **可更新性说明**：在 Android 13 配置中，`com.android.runtime` 声明为 `updatable: false`，它主要提供清晰的模块边界与 SDK 接口约束，并非像普通 Mainline 模块那样经商店热推。

依据：Android 13 `bionic/apex/Android.bp`。

**Q4: [learning] Android 应用为什么应动态链接 libc.so，而不应静态链接 libc.a？**

Android 平台只对动态链接的 Bionic 公开符号提供跨版本 ABI 稳定性保证，静态链接 `libc.a` 会把系统私有协议硬编码进应用二进制中，导致跨系统版本兼容性与运行期机制失效。

1. **私有通信协议易断裂**：系统属性共享内存布局、`netd` 的 DNS 代理协议以及内核特性适配细节可能随 Android 版本演进变化，动态链接可自动使用设备上配套的 `libc.so`。
2. **失去平台级运行期特性**：静态可执行文件无法使用 `dlopen` 及其命名空间隔离，也无法受益于系统升级带来的 Scudo 安全加固、Malloc Debug、fdsan 与时区/区域修复。
3. **适用边界**：`libc.a` 仅用于极少数平台早期引导或恢复模式（如 `init`、recovery）独立二进制，普通 App 与 NDK 动态库一律动态链接 `libc.so`、`libm.so` 和 `libdl.so`。

依据：Android 13 `bionic/libc/bionic/libc_init_static.cpp`、`bionic/README.md`。

## 第二章 核心运行机制

**Q5: [learning] 动态可执行文件启动时，Bionic 的 __libc_preinit 和 __libc_init 按什么顺序初始化运行环境？**

动态链接器装载完 `libc.so` 后，先按最高构造优先级执行 `__libc_preinit` 完成运行库底层设施初始化，再由可执行文件入口 `_start`（`crtbegin.c`）调用 `__libc_init` 登记析构器并转入 `main`。

```text
内核映射主程序与 linker → linker 自举并装载 libc.so
  → __libc_preinit（constructor(1)，早于其他库 C++ 静态构造）
  → 其他依赖库与主程序的 .init_array 构造函数
  → 主程序 _start → __libc_init → main(argc, argv, envp) → exit()
```

1. **__libc_preinit 阶段**：标注为 `__attribute__((constructor(1)))`，保证早于所有业务库和 C++ 静态对象构造运行。它从 TLS 槽拷贝 `__stack_chk_guard`，同步动态 TLS 代次，依次初始化全局状态、`__libc_init_common`（含 `__system_properties_init`）、Scudo 与 malloc 调试钩子、剖析信号处理器、`fork` 处理器和 `netdClientInit`。
2. **__libc_init 阶段**：所有共享库和主程序自身构造函数运行完毕后，`_start` 调用 `__libc_init`。它经 `__cxa_atexit` 注册主程序的 `.fini_array` 析构列表，再调用 `main` 并将返回值交给 `exit`。

依据：Android 13 `bionic/libc/bionic/libc_init_dynamic.cpp`、`bionic/libc/arch-common/bionic/crtbegin.c`。

**Q6: [learning] Bionic 如何把用户态 C 函数转成 Linux 内核系统调用？**

Bionic 通过「C/C++ 参数规整包装 + 构建期生成的架构汇编 stub」把标准函数调用转为内核系统调用，并在返回时把内核负数错误码转换为 POSIX 的 `-1` 与线程局部 `errno`。

以 Android 13 ARM64 上 `open("/dev/binder", O_RDWR | O_CLOEXEC)` 为例，完整转发路径如下。

```text
用户代码 open(path, flags)
  → bionic/libc/bionic/open.cpp（参数规整：needs_mode / force_O_LARGEFILE）
  → 构建期生成的 __openat 汇编 stub（x0~x3 传参，x8 = 56，执行 svc #0）
  → EL1 内核态（查 sys_call_table[56] → sys_openat）
  → 返回 EL0（负错误码转 errno 并返 -1；成功经 FDTRACK_CREATE 登记后返 fd）
```

1. **参数规整包装**：`open.cpp` 检查 `flags` 是否包含 `O_CREAT` 或 `O_TMPFILE` 以决定是否通过 `va_list` 读取 `mode`（打开已有设备时为 0），补齐 `O_LARGEFILE` 后转发给内部符号 `__openat(AT_FDCWD, ...)`。
2. **构建期生成汇编 stub**：`bionic/libc/SYSCALLS.TXT` 声明系统调用映射（如 `int __openat:openat(int, const char*, int, mode_t) all`），Soong 构建时由 `gensyscalls.py` 依据脚本内模板自动生成各架构汇编文件。双下划线内部符号会追加 `.hidden` 伪指令，仅在构建 `libc` 时内部链接，不导出至动态符号表。
3. **寄存器传参与特权切换**：ARM64 遵循 AAPCS64 约定，用 `x0`–`x3` 依次装载 `AT_FDCWD`、路径指针、`flags` 与 `mode`，把系统调用号 `__NR_openat`（56）装入 `x8`，再执行 `svc #0` 触发同步异常从 EL0 切入 EL1 内核态。
4. **错误码翻译与追踪**：Linux 内核以负值（如 `-ENOENT`）表示失败，汇编 stub 用 `cmn x0, #(MAX_ERRNO + 1)` 识别错误区间，命中时以 `cneg` 取反并跳转 `__set_errno_internal` 写入线程局部 `errno` 后返回 `-1`。调用成功返回非负 `fd` 时，`open.cpp` 再经 `FDTRACK_CREATE` 记录调试信息。

边界：Bionic 不承担业务协议与内核驱动路由逻辑，只提供符合 ABI 的用户态运行库与系统调用桥梁。系统调用号、传参寄存器与陷入指令强依赖 CPU 架构（如 x86_64 使用 `syscall` 指令与 `rax`），不能把 ARM64 的 `x8 = 56` 直接推广到其他架构。

依据：Android 13 `bionic/libc/bionic/open.cpp`、`bionic/libc/SYSCALLS.TXT`、`bionic/libc/tools/gensyscalls.py`。

**Q7: [learning] Bionic 的 pthread 与 ELF TLS 是如何协同支撑多线程与 thread_local 的？**

Bionic 直接基于 Linux `clone` 与 `futex` 在 `libc.so` 内实现 `pthread`（无需单独链接 `libpthread`），并与动态链接器协作通过硬件线程指针（TP）及动态线程向量（DTV）管理 `thread_local` 变量。

1. **内建 pthread 实现**：Android 不存在独立的 `libpthread.so`，全部 `pthread_*` 符号都在 `libc.so` 中提供。每个线程维护包含 TLS 槽、栈保护金丝雀与线程局部 `errno` 的内部线程结构。
2. **静态 TLS 与动态 TLS**：程序启动时已装载模块的 `thread_local` 变量合入静态 TLS 块，通过相对于架构线程指针 TP 的固定偏移快速访问。通过 `dlopen` 动态加载模块的 TLS 变量则由每个线程的 DTV（Dynamic Thread Vector）按需分配，并借助 `generation` 代次号在模块装卸时懒更新。
3. **访问模型权衡**：编译器按模块边界生成 General Dynamic（经 `__tls_get_addr` 或 TLSDESC）与 Local/Initial Exec 等访问序列，在共享库通用性与访存开销之间折中。

依据：Android 13 `bionic/docs/elf-tls.md`、`bionic/libc/bionic/libc_init_dynamic.cpp`。

**Q8: [learning] Bionic 的 DNS 解析为何不读 /etc/resolv.conf，应用如何走 netd 完成域名解析？**

Android 支持多网络并存（Wi-Fi、蜂窝、VPN 与按应用绑定网络）以及全局共享 DNS 缓存，因此 Bionic 不读取传统 Linux 的 `/etc/resolv.conf`，而是把标准域名解析接口统一代理给系统 `netd` 守护进程。

1. **进程启动对接**：`__libc_preinit` 调用 `netdClientInit()` 完成客户端钩子初始化，接管网络标记与按网络 ID（`netId`）路由。
2. **标准接口透明生效**：应用调用标准 POSIX `getaddrinfo` 时，Bionic 内部转发到 `android_getaddrinfofornet` / `android_getaddrinfofornetcontext`，将查询发往 `netd`（`dnsproxyd`）完成解析并命中系统级缓存。
3. **排查边界**：由于解析结果受 `netd` 缓存、进程绑定网络和 Private DNS（DoT）影响，调试 Android 原生域名解析异常时应检查 `dumpsys dnsresolver` 与网络绑定，而不是查找 `/etc/resolv.conf`。

依据：Android 13 `bionic/libc/bionic/libc_init_dynamic.cpp`、`bionic/libc/dns/net/getaddrinfo.c`。

## 第三章 动态链接器与共享库加载

**Q9: [learning] Bionic 链接器如何利用 AT_BASE 完成自举？**

内核根据主程序的 `PT_INTERP` 映射解释器，并通过辅助向量中的 `AT_BASE` 提供解释器基址。链接器先运行不依赖常规重定位结果的早期代码。

1. **定位自身**：解析自身文件头和程序头，利用首个可加载段的文件偏移与虚拟地址计算装载偏移。
2. **自重定位**：构造自身的 `soinfo`，`prelink_image` 读取动态段，`link_image` 修正地址。此时不能依赖尚未可用的普通库环境。
3. **接管主程序**：继续解析主程序及其依赖，完成重定位和初始化后交给程序入口。直接运行链接器时，基址来源需按独立执行分支判断。

依据：Android 13 的 `linker_main.cpp`。

**Q10: [learning] soinfo 如何描述已加载的共享库？**

`soinfo` 是 Bionic 链接器为已加载对象维护的运行时记录。排查问题时可按三个维度读取。

1. **文件身份**：真实路径、设备号、inode 和文件内偏移帮助判断是否为同一文件，SONAME 则用于按依赖名匹配。
2. **映射与链接**：基址、装载偏移、动态段、依赖和符号表描述对象在哪里、需要解析哪些符号。
3. **归属与可见性**：主命名空间决定从该库发起加载时的默认上下文，次要成员关系和全局标志影响其他库能否查到它的符号。

依据：`linker_soinfo.h`、`linker.cpp`。

**Q11: [learning] dlopen 按库名和按绝对路径加载有什么区别？**

按库名加载可以先复用可见的同名库，绝对路径则直接指定文件。跳过名称匹配不等于一定加载新副本。

1. **已有库匹配**：按 SONAME 在调用方及允许访问的关联空间查找。包含路径分隔符的请求跳过这一步。
2. **打开文件**：库名按搜索路径解析，绝对路径可直接尝试打开。取得文件身份后，链接器仍可能复用相同文件和偏移对应的 `soinfo`。
3. **加载与回退**：新文件须通过适用的命名空间检查。当前空间无法满足请求时，才按允许的直接链接尝试其他空间。

依据：`linker.cpp` 中 `find_loaded_library_by_soname`、`load_library`、`find_library_in_linked_namespace`。

**Q12: [learning] 按库名打开文件时，LD_LIBRARY_PATH 排在什么位置？**

在调用方命名空间内尚未复用已有库、且请求名不含路径时，Android 13 的 `open_library` 按固定顺序依次尝试以下来源。

1. **命名空间的动态搜索路径**：可能来自 `LD_LIBRARY_PATH`，是否采纳环境变量取决于启动上下文。
2. **请求方的 DT_RUNPATH**：用于寻找该对象的直接依赖，候选文件还需满足可达性条件。
3. **默认搜索目录**：取自当前命名空间配置，不等于设备上所有分区的库目录。

搜索优先级不能替代访问控制，候选文件仍须通过命名空间与文件系统权限检查。

依据：`linker.cpp` 中 `open_library`、`linker_main.cpp` 中环境变量处理。

**Q13: [learning] 如何直接从 APK 或 ZIP 包中 dlopen 共享库，需满足哪些打包条件？**

Android 6.0（API 23）起，Bionic 动态链接器支持直接通过内存映射从 ZIP/APK 中加载 `.so`，省去安装期解压副本占用的存储空间，但必须同时满足未压缩存储与页对齐两个硬条件。

1. **APK 内应用库用法**：在 `AndroidManifest.xml` 中配置 `android:extractNativeLibs="false"`，打包工具将 `.so` 以 `STORE`（未压缩）方式写入 APK 并用 `zipalign` 按页边界（4096 字节，16 KB 页设备按 16 KB）对齐后，即可直接调用 `System.loadLibrary("foo")` 加载。
2. **任意 ZIP 文件用法**：在 Native 层直接向 `dlopen` 传入 `"路径/archive.zip!/lib/arm64-v8a/libfoo.so"` 格式的复合路径，链接器会解析 `!` 后的 ZIP 条目偏移并直接 `mmap` 映射。
3. **常见失败原因**：若 `.so` 在 ZIP 中被 deflate 压缩，或文件内偏移未按系统页大小对齐，链接器无法直接映射可执行段，会报加载失败。

依据：Android 13 `bionic/android-changes-for-ndk-developers.md`。

**Q14: [learning] android_dlopen_ext 与 dlopen 有什么区别，如何使用扩展参数？**

`dlopen` 不提供扩展加载参数，而 `android_dlopen_ext`（定义于 `<android/dlext.h>`）额外接受 `android_dlextinfo` 结构体，允许按 fd、文件偏移、预留地址区、共享 RELRO 或指定命名空间控制加载行为。

1. **普通 dlopen 路径**：扩展参数为空，链接器按调用方命名空间解析路径并打开库文件。
2. **按标志位启用扩展**：只有设置对应 `flags` 位时，链接器才读取 `android_dlextinfo` 中对应字段。常用组合包括 `ANDROID_DLEXT_USE_LIBRARY_FD` + `ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET`（从已打开 fd 及偏移加载）以及 `ANDROID_DLEXT_USE_NAMESPACE`（在指定命名空间内加载）。
3. **复用判断独立**：传入 `extinfo != nullptr` 不保证绕过已加载对象复用，链接器仍按名称、路径或文件身份规则决定是否复用已有 `soinfo`。
4. **Java 加载边界**：`System.loadLibrary` 会经扩展路径携带 ClassLoader 关联的命名空间，因此它与某个 Native 调用点的 `dlopen` 可能落在不同命名空间。排查「Java 加载成功、Native 再加载失败」时，应对比两次调用的命名空间和目标库可达性。

依据：Android 13 Bionic `linker/dlfcn.cpp`、`linker/linker.cpp` 与 `<android/dlext.h>`。

**Q15: [learning] 传入 RTLD_LAZY 能把 Bionic 的符号绑定推迟到首次调用吗？**

不能。Android 13 的 Bionic 虽接受 `RTLD_LAZY` 标志，但仍在加载阶段立即完成所需重定位，因此缺失必要的强符号通常会在 `dlopen` 阶段直接暴露。

1. **装载**：展开 `DT_NEEDED` 依赖，映射需要的新对象并读取动态段。
2. **链接**：组装查找范围，解析重定位引用并保护只读重定位区域（RELRO）。加载成功不保证后续显式 `dlsym` 查询的任意符号都存在。
3. **初始化**：`dlopen` 返回前运行新加载对象的构造函数。通过 Java 加载时，ART 随后查找并调用可选的 `JNI_OnLoad`，排查耗时应把两者分开计时。

依据：`linker.cpp`、ART 的 `JavaVMExt::LoadNativeLibrary`。

**Q16: [learning] dlsym 的普通句柄、RTLD_DEFAULT 与 RTLD_NEXT 从哪里查符号？**

普通库句柄从指定对象出发，两个特殊句柄则先走命名空间内的线性查找。选错起点会漏掉已经加载的符号。

1. **普通库句柄**：通常从目标库及可见依赖中按广度优先查找。主程序句柄是特殊情况，可转入默认线性查找。
2. **RTLD_DEFAULT**：从命名空间列表头开始。Android 13 对目标版本不低于 23 的非全局库跳过全局扫描，未命中时还可查调用者的局部依赖组。
3. **RTLD_NEXT**：先定位调用者，再从它之后查找同名符号。无法识别调用者时可能失败，回退局部组时也要跳过调用者及之前的对象。

依据：`linker.cpp` 中 `dlsym_linear_lookup`、`dlsym_handle_lookup_impl`。

## 第四章 命名空间隔离与分区治理

**Q17: [learning] Android 动态链接器为什么需要命名空间？**

命名空间限定一组共享库的搜索范围和符号可见性。Android 用它控制同一进程中来自系统、厂商和应用的原生依赖。

1. **同名冲突**：框架进程可能加载厂商提供的同进程 HAL。两边各自依赖同名但实现不同的库时，需要隔离解析范围。
2. **运行期依赖**：`dlopen` 可在构建完成后才决定加载哪个库，单靠构建图无法检查全部依赖。链接器可以在加载时检查路径和共享规则。
3. **与 glibc 对照**：glibc 的 `dlmopen` 也可为不同依赖组建立独立链接映射。Android 进一步将命名空间配置与平台分区及应用可见接口结合。

依据：AOSP《Linker namespace》。

**Q18: [learning] Android 如何生成链接器命名空间配置？**

Android 11 起，`linkerconfig` 在系统启动时根据分区、模块和兼容性配置生成运行时规则。

1. **确认文件**：常规入口为 `/linkerconfig/ld.config.txt`，部分模块有专用配置。应根据实际程序路径确认使用哪一份。
2. **确认配置段**：检查可执行文件匹配的目录段及默认命名空间，再结合实际调用库判断加载上下文。
3. **读取规则**：查搜索路径、许可目录和跨空间链接。源码模板描述生成输入，设备上的最终配置还受产品选择影响。

依据：Android 13 `bionic/apex/Android.bp` 与 `linkerconfig`。

**Q19: [learning] Bionic 命名空间的隔离、共享和匿名标志分别控制什么？**

Android 13 的 `create_namespace` 用标志位组合行为。是否限制文件路径和是否继承父命名空间是两个独立条件。

1. **REGULAR 与 ISOLATED**：普通空间不额外限制文件位置，隔离空间会核对允许的库名和路径。文件权限仍独立生效。
2. **SHARED**：创建时追加父空间的搜索和许可路径，复用其已有库并复制链接关系。之后新加载的库不会仅因这个标志自动同步。
3. **SHARED_ISOLATED**：继承父空间已有内容，同时启用隔离检查。
4. **EXEMPT_LIST_ENABLED**：允许进入旧应用兼容检查，实际能否豁免还看目标版本和库名。
5. **ALSO_USED_AS_ANONYMOUS**：无法从调用地址识别所属库时使用该空间。重复设置已指定的匿名空间会失败。

依据：`linker.cpp` 中 `create_namespace`、`set_anonymous_namespace`。

**Q20: [learning] is_accessible 为什么分别检查路径和已加载对象？**

路径检查判断能否加载一个文件，对象检查判断查找符号时能否搜索一个已加载对象。文件已经映射不保证其中符号对当前调用者可见。

1. **路径重载**：隔离空间根据允许的文件名和目录判定加载资格。命中仍需满足系统访问权限。
2. **对象重载**：查当前空间的主成员、次要成员，以及主成员的直接依赖。它不会因为一次跨空间依赖就自动开放后续所有依赖。
3. **典型场景**：应用库直接依赖公开的 `libandroid.so`，后者又依赖平台内部库。应用可查找公开库的导出符号，却不能据此推断能查找内部库。

依据：`linker_namespaces.cpp` 中 `is_accessible` 的两个重载。

**Q21: [learning] search.paths 与 permitted.paths 为什么不能互换？**

搜索目录决定按库名去哪里找，许可目录决定隔离空间还允许从哪些位置加载。允许访问子目录并不会让链接器递归搜索它。

1. **文件名限制**：Android 13 的隔离空间若设置了非空 `allowed_libs`，先核对文件基名。它与跨命名空间的 `shared_libs` 是不同检查。
2. **搜索目录**：动态和默认搜索路径按直接所在目录匹配，不自动覆盖所有下级目录。
3. **许可目录**：`permitted_paths` 按目录树检查。例如某库位于许可目录的子目录，按明确路径可能可达，单独按库名仍可能找不到。

依据：`linker_namespaces.cpp` 中 `is_accessible(const std::string&)`。

**Q22: [learning] 命名空间之间怎样共享库，链接关系能否传递？**

命名空间链接是有方向的回退通道。A 链接 B、B 链接 C 时，A 不会自动获得 C 的全部库。

1. **方向**：A 的 `links` 指向 B，表示 A 可以按配置向 B 查找，反向访问需另行声明。
2. **范围**：`shared_libs` 限定可通过该链接查找的库名。`allow_all_shared_libs` 放宽这条链接的名称限制，但目标空间仍需能加载该库。
3. **创建时共享**：Android 13 未指定 `SHARED` 时，新空间只继承父空间的共享组。默认父空间按 `DF_1_GLOBAL` 选取，其他父空间按 `RTLD_GLOBAL` 选取。

依据：`linker_namespaces.cpp` 中 `get_global_group`、`get_shared_group`，`linker.cpp` 中 `create_namespace`。

**Q23: [learning] 应用能加载哪些公开原生库？**

应用通常可以使用自身打包且匹配当前架构的库，以及系统按应用命名空间公开的 NDK 库。系统内部已经加载的私有库即使出现在进程内存映射中，也未必对应用开放。

1. **应用自身库**：检查 APK 内是否带有目标架构的 `.so`，并确认其全部 `DT_NEEDED` 间接依赖也能解析。
2. **系统公开库**：如 `libc.so`、`libm.so`、`libdl.so`、`liblog.so`、`libz.so`、`libandroid.so` 等 NDK 公开库（清单位于 NDK `platforms/android-API/usr/lib`），由公开清单和命名空间链接共同开放。
3. **系统私有库**：`libart.so`、`libandroid_runtime.so`、`libcutils.so` 等非 NDK 平台库自 API 24 起被链接器拒绝加载，开发时须改用公开接口或自打包所需开源库。

依据：Android 13 `bionic/android-changes-for-ndk-developers.md`、AOSP《Namespaces for native libraries》。

**Q24: [learning] 链接器 greylist 与 exempt list 是什么关系，能否让应用随意加载私有库？**

不能。早期源码把兼容例外称为 greylist，后续 Bionic 改用 exempt list 实现承接历史旧应用兼容，它不是供新应用加载私有库的通用白名单。

1. **旧称与现行实现**：早期 linker 源码使用 `is_greylisted()` 与 greylist 开关（Android 8 至 11 曾支持 `debug.ld.greylist_disabled` 属性，Android 12 起已忽略）。Android 13 源码使用 exempt-list 兼容路径，由 `ANDROID_NAMESPACE_TYPE_EXEMPT_LIST_ENABLED` 控制。
2. **适用范围**：AOSP exempt-list 仅对目标 SDK 低于 Android 7.0（API 24）的应用保留有限库名豁免，目标 SDK 达到 API 24 及以上时不提供例外。
3. **排查方式**：遇到历史应用与新应用加载结果不同，应核对设备 linker 分支、namespace 配置与应用 target SDK，不能把旧称 greylist 当作当前放行规则。

依据：Android 13 Bionic `linker/linker.cpp`、`linker/linker.h`、`android-changes-for-ndk-developers.md`。

**Q25: [learning] product 分区的原生接口约束如何在构建和运行时生效？**

Android 11 对 product 分区强化接口约束，目的是让产品组件可以独立于系统内部实现演进。构建检查和运行时命名空间分别把关不同阶段。

1. **构建时**：Soong 根据模块属性生成适用的分区变体。product 模块依赖仅有系统内部变体的库时，可能因缺少兼容变体而构建失败。
2. **运行时**：链接器根据进程命名空间限制可访问的库。动态加载引入的依赖可能在构建时未被发现。
3. **处理方式**：先确认依赖是否应作为跨分区接口提供，再核对产物安装位置和可见性。Java 接口范围需要按其自身规则检查。

依据：AOSP《Enforce product partition interfaces》。

**Q26: [learning] 跨 Android 版本排查链接器命名空间时，需要核对哪些差异？**

跨版本比较要同时确认系统分支、目标应用版本和设备生成的配置。相同的库路径不保证两台设备拥有相同可见范围。

1. **平台演进**：Android 8.0 的 Treble 配置区分框架与厂商依赖，历史设备可能使用不同的静态配置文件。
2. **配置来源**：Android 11 起需优先核对启动时由 `linkerconfig` 生成的 `/linkerconfig/ld.config.txt` 及已安装模块，避免套用旧版本模板。
3. **应用差异**：对同系统版本还要核对目标 SDK、加载器和实际调用库。历史兼容例外可能使两个应用的加载结果不同。

依据：Android 13 `bionic/android-changes-for-ndk-developers.md`。

**Q27: [learning] VNDK 弃用后，framework 与 vendor 的原生库隔离靠什么维持？**

Android 15 起弃用 VNDK（Vendor Native Development Kit）后，链接器命名空间和稳定接口仍继续约束框架与厂商之间的依赖隔离。

1. **新镜像**：原先由 VNDK 提供的相关库改由 vendor 或 product 镜像随需要安装。旧路径缺失时，应核实实际分区归属。
2. **旧镜像**：为兼容已有厂商镜像，仍可能保留版本 14 及以下的 VNDK 模块。不能仅凭系统版本推断旧模块已经消失。
3. **运行时**：核对稳定接口、设备生成的搜索路径与跨空间共享关系。厂商随包提供依赖不意味着取消隔离。

依据：AOSP《Vendor Native Development Kit》。

## 第五章 应用与 NDK 开发规范及避坑

**Q28: [learning] 编写跨平台原生代码时，如何区分使用 __BIONIC__、__ANDROID__、__ANDROID_API__ 和 __ANDROID_NDK__？**

这组宏分别标识 C 运行库、目标操作系统、构建目标 API 级别与是否处于 NDK 应用构建环境，混用容易在 host Bionic 或平台源码复用场景下触发条件编译错判。

1. **__BIONIC__**：判断当前是否使用 Bionic C 库，适合包裹系统属性等 Bionic 专属 API（同维度对照为 `__GLIBC__`、`__APPLE__`、`_WIN32`）。
2. **__ANDROID__**：判断目标是否为 Android 设备环境，仅在平台代码需要区分设备侧与宿主机（含 host Bionic）行为时使用。
3. **__ANDROID_API__**：判断当前编译针对的最低 API 级别（如 `#if __ANDROID_API__ >= 26`），用于按版本启用新 NDK 符号。注意在 AOSP 平台未定版开发分支中该值常临时设为 `10000`。
4. **__ANDROID_NDK__**：区分同一份代码是作为应用 NDK 代码构建，还是作为 AOSP 平台组件构建（平台侧可使用非 NDK 私有接口，应用侧须坚守 NDK 公开 API）。
5. **内核与位宽宏**：判断 Linux 内核特性（如 `/proc` 或特定 syscall）应使用 `__linux__`，判断指针位宽使用 `__LP32__`/`__LP64__`，判断架构使用 `__arm__`、`__aarch64__`、`__i386__`、`__x86_64__`。

依据：Android 13 `bionic/docs/defines.md`。

**Q29: [learning] 使用 Bionic 编写系统调用循环时，为什么常用 TEMP_FAILURE_RETRY，却绝不能包裹 close？**

Android 进程（尤其是 Zygote 派生的所有应用）天然注册了多个不可忽略的信号处理器（例如 ART 用 `SIGSEGV` 优化空指针检查），阻塞类系统调用随时可能因信号中断返回 `-1` 且 `errno == EINTR`，需按操作语义分别处理。

1. **常规可重试调用**：对 `read`、`write`、`open` 等无超时阻塞调用，用 `<unistd.h>` 提供的 `TEMP_FAILURE_RETRY(expr)` 在返回 `-1` 且 `errno == EINTR` 时自动重试。
2. **严禁包裹 close**：在 Linux 与 Android 上，即使 `close(fd)` 返回 `EINTR`，该 `fd` 编号通常也已被内核释放并可能立刻被其他线程的新 `open` 复用。盲目重试 `close` 会误关其他线程刚打开的文件描述符，引发数据损坏或触发 `fdsan` 崩溃。
3. **带超时的调用**：对 `poll`、`epoll_wait`、`select` 等含相对超时的调用不能直接套用 `TEMP_FAILURE_RETRY`，否则持续收到信号会导致超时无限延长。应改用显式循环，每次因 `EINTR` 重试前依据单调时钟重算剩余超时时间。

依据：Android 13 `bionic/docs/EINTR.md`。

**Q30: [learning] 32 位 Bionic 的 off_t、sigset_t、time_t 和 pthread_mutex_t 有哪些 ABI 陷阱，开发时如何规避？**

64 位 Bionic（LP64）中这四个类型均与标准对齐，但 32 位 Bionic（LP32）受历史 ABI 布局锁定存在字长过窄问题，处理大文件、实时信号、2038 年时间戳或大 PID 场景时需针对性规避。

1. **32 位 off_t 限制在 2 GiB**：Bionic 默认在 `open` 时自动补加 `O_LARGEFILE`，但 32 位 `off_t` 仍为有符号 32 位。在 NDK r15 及以上且目标 API 达到 24 时开启 `_FILE_OFFSET_BITS=64` 可完整切换为 64 位偏移接口，而目标 API 低于 21 时因缺少 64 位符号会导致编译失败。
2. **32 位 sigset_t 放不下实时信号**：LP32 的 `sigset_t` 与 `struct sigaction` 过小无法表示实时信号，Android 9（API 28）起需改用 `sigset64_t`、`struct sigaction64` 及 `sigprocmask64`/`sigaction64` 等 64 后缀接口。
3. **32 位 time_t 的 2038 年溢出**：LP32 的 `time_t` 为 32 位，内核接口仍沿用 32 位 `timespec`，Bionic 仅提供 `<time64.h>` 的 `time64_t` 有限绕过，根本解法是迁移至 64 位 ABI。
4. **32 位 pthread_mutex_t 的 16 位 TID 上限**：LP32 的互斥锁仅留 16 位存持有者 TID，若宿主机 `/proc/sys/kernel/pid_max` 超过 65536 会触发死锁或中止，宿主机跑 32 位 Bionic 测试时须先将 `pid_max` 限制在 65536。

依据：Android 13 `bionic/docs/32-bit-abi.md`、`bionic/README.md`。

**Q31: [learning] 如何在 Native 代码中正确使用 Bionic 的系统属性接口读写和监听属性变化？**

Android 系统属性由 `init` 维护在只读共享内存区（`prop_area`），Bionic 在 `<sys/system_properties.h>` 提供零 IPC 读路径与等待接口；Android 8（API 26）起应使用回调读取替代已废弃的 `__system_property_get`。

1. **查找并缓存句柄**：先调用 `const prop_info* pi = __system_property_find(name)` 获取属性节点指针。按名称查找成本较高，高频读取同一属性时应缓存 `pi`。
2. **一致性回调读取**：调用 `__system_property_read_callback(pi, callback, cookie)`（API 26 引入），在回调内安全取得一致的 `name`、`value`（长度不再受旧版 `PROP_VALUE_MAX = 92` 限制的长只读属性也兼容）与序列号 `serial`。
3. **阻塞等待变化**：调用 `__system_property_wait(pi, old_serial, &new_serial, &timeout)`（API 26 引入），基于序列号与 futex 挂起等待属性更新，无需轮询。
4. **写入属性与权限**：`__system_property_set(name, value)` 通过 Unix 域套接字交由 `property_service`（`init`）校验 SELinux 策略后落盘或更新，普通三方应用通常无权写入非授权属性。

依据：Android 13 `bionic/libc/include/sys/system_properties.h`。

**Q32: [learning] 如何通过 Bionic 的 FORTIFY 机制在编译期和运行期拦截缓冲区与接口误用？**

Bionic FORTIFY 通过在公开头文件中结合 Clang 编译器内建对象大小推导（`__builtin_object_size`）与运行期检查包装函数，在性能开销极低的前提下提前阻断缓冲区溢出与非法 API 传参。

1. **启用方式**：在构建参数中定义 `-D_FORTIFY_SOURCE=2`（需配合 `-O1` 及以上优化，Android 平台与 NDK 构建系统通常默认开启）。
2. **编译期拦截**：当编译器能静态确定目标缓冲区大小且拷贝长度必然越界（如 `memcpy`、`strcpy`、`sprintf`）时，直接报编译错误阻断缺陷流入产物。
3. **运行期检查**：长度仅在运行期可知时，头文件重载将调用导向 `__*_chk` 包装函数校验越界。Bionic 还在运行期把多种接口误用纳入 FORTIFY 报错中止，包括使用无效 `pthread_t`（API 26）、使用已销毁的 `pthread_mutex_t` 或传入空 `FILE*`/`DIR*`（API 28），以及在 `printf` 族中使用 `%n`（API 29）。

依据：Android 13 `bionic/docs/status.md`、`bionic/libc/bionic/fortify.cpp`。

## 第六章 堆内存分配与调优

**Q33: [learning] Bionic 的 malloc 最终走到哪个分配器？**

Bionic 的 `malloc` 是统一分派入口，实际底层分配器取决于产品构建配置（普通配置或 `MALLOC_SVELTE := true` 低内存配置）以及运行期是否启用了调试或钩子分派层。

1. **常规与低内存构建**：Android 11 起多数设备默认使用 Scudo 安全分配器，部分开启 `MALLOC_SVELTE` 的内存受限配置可切换为更省 RSS 的变体或 jemalloc。
2. **运行时分派**：启用 Malloc Debug、Malloc Hooks 或 GWP-ASan 时，Bionic 通过分派表接管 `malloc`/`free` 调用，排查问题须核对产品配置和实际调用栈。
3. **统计边界**：对象释放后，分配器可能保留空闲块或延迟归还页面。进程 RSS 未立即下降，不足以证明仍有等量的活跃分配。

依据：AOSP《Scudo》，Android 13 `bionic/docs/native_allocator.md`、`bionic/libc/bionic/malloc_common.cpp`。

**Q34: [learning] Bionic 的 mallopt 扩展和内存遍历接口如何使用？**

Bionic 在标准堆分配之外提供了 Android 专属 `mallopt` 控制项与分配遍历接口，分别用于控制闲置物理页归还节奏和支撑不可达内存泄漏检测（`libmemunreachable`）。

1. **延迟归还 M_DECAY_TIME**：`mallopt(M_DECAY_TIME, 0)` 要求分配器在 `free` 路径尽快归还未使用页面以压低 RSS。设为非 `0`（如 `1`，Android 应用默认启用）允许延迟归还以换取更快的释放吞吐。
2. **主动立即回收 M_PURGE**：由于分配器通常不单开后台回收线程，长驻服务在 `M_DECAY_TIME=1` 下空闲等待时可能残留偏高 RSS，可在批处理结束或转入空闲前调用 `mallopt(M_PURGE, 0)` 强制清空缓存并归还页面。
3. **存活分配遍历**：`malloc_disable`、`malloc_iterate` 与 `malloc_enable` 组合用于暂停其他线程的堆分配、枚举当前全部活跃分配块并恢复运行，是 `libmemunreachable` 与 `dumpsys meminfo --unreachable` 的底层基座。

依据：Android 13 `bionic/docs/native_allocator.md`。

## 第七章 排障、内置诊断工具与平台开发

**Q35: [learning] 如何区分找不到库、命名空间拒绝和符号缺失？**

先记录最早的加载错误、调用进程、目标架构及实际失败的依赖名。顶层库存在时，失败也可能来自它的间接依赖。

1. **未找到**：对照包内文件、真实路径和 `readelf -d` 输出的 `DT_NEEDED`，确认对应位数的依赖是否存在并能被搜索到。
2. **访问受限**：若提示 namespace 不可达，检查加载方所属空间、许可路径和共享链接。若有权限错误或匹配的拒绝日志，再核对文件权限及 SELinux。
3. **符号缺失**：检查实际加载的库版本、动态符号表、符号版本和查找范围。能打开文件不代表它导出了调用方需要的符号。

依据：Android 13 `bionic/android-changes-for-ndk-developers.md`、`linker/linker.cpp`。

**Q36: [learning] 调试环境能加载的库，为什么量产环境仍可能失败？**

调试成功只说明当前进程满足了加载条件，并不保证量产包在正式命名空间和构建规则下同样成立。

1. **按路径加载成功**：说明该文件在当前环境可被打开，不能证明量产包中按名称查找时会选到同一份库。
2. **修改搜索环境后成功**：说明路径或候选顺序发生变化。应检查正式构建的安装规则及依赖声明，避免依赖临时环境。
3. **换同名库后成功**：名称相同不能保证二进制接口一致，还要检查架构、导出符号和依赖版本。应用依赖私有接口时优先迁移到公开接口。

依据：Android 13 `bionic/android-changes-for-ndk-developers.md`。

**Q37: [learning] Bionic 的 Malloc Debug 如何启用，怎样排查原生内存越界与泄漏？**

Malloc Debug 是 Bionic 内置的堆分配垫片层（`libc_malloc_debug`），通过拦截 `malloc`/`free`/`realloc` 等调用插入前后哨兵字节或记录分配栈，无需重编应用即可定位堆越界、释放后使用与内存泄漏。

1. **常用选项组合**：`guard`（含 `front_guard` `0xaa` 与 `rear_guard` `0xbb`，默认各 32 字节，释放时检查是否被踩踏）、`backtrace[=N]`（记录每次分配调用栈，默认 16 帧）、`leak_track`（退出时报告未释放块）与 `fill`（填充特征字节暴露 UAF）。
2. **平台原生进程启用**：在 `adb shell` 中直接导出环境变量 `export LIBC_DEBUG_MALLOC_OPTIONS="backtrace guard"` 后启动目标命令，或用 `setprop libc.debug.malloc.program <程序名>` 与 `setprop libc.debug.malloc.options backtrace` 配置后重启对应进程。
3. **应用进程启用**：非 root 调试包在 APK 中打包 `wrap.sh` 导出 `LIBC_DEBUG_MALLOC_OPTIONS`。root 设备可设置 `setprop wrap.<包名> '"LIBC_DEBUG_MALLOC_OPTIONS=backtrace logwrapper"'` 并重启应用（Android 12 上需配合 `setprop dalvik.vm.force-java-zygote-fork-loop true` 并重启框架），在 logcat 见到 `malloc debug enabled` 即生效。
4. **导出与分析泄漏**：启用 `backtrace` 后执行 `adb shell am dumpheap -n <PID> /data/local/tmp/heap.txt`，或执行 `adb shell dumpsys meminfo --unreachable <PID>` 获取不可达内存的分配堆栈（原生库保留符号或事后用 `ndk-stack` 解析）。

依据：Android 13 `bionic/libc/malloc_debug/README.md`。

**Q38: [learning] Bionic 的 fdsan 如何检测 double-close 和 use-after-close，开发时如何接入？**

POSIX 强制每次打开返回最小可用整数 `fd`，多线程下误关句柄常导致另一线程刚复用的句柄莫名报错或数据串写。Android 10（API 29）引入的 `fdsan`（File Descriptor Sanitizer）通过为每个 `fd` 绑定 64 位所有者标签，在关闭时校验归属以精准捕获 `double-close` 与 `use-after-close`。

1. **标签与校验原理**：64 位标签由 8 位所有者类型（`enum android_fdsan_owner_type`）和 56 位唯一标识（Native 对象地址或 Java 对象 `identityHashCode`）构成。若关闭带标签的 `fd` 时未提供匹配标签（如直接裸调 `close(fd)`），`fdsan` 立即触发告警或中止并输出调用栈。
2. **默认严格度演进**：Android 10 默认为 `WARN_ONCE`（记 logcat 并生成 tombstone 后降级继续），Android 11（API 30）起默认升级为 `FATAL`（直接中止进程）。代码可在运行期通过 `<android/fdsan.h>` 的 `android_fdsan_set_error_level` 调整级别。
3. **推荐接入方式**：平台与 NDK C++ 代码优先使用 RAII 封装（如 `android::base::unique_fd` 或 NDK 自定义封装），创建时调用 `android_fdsan_exchange_owner_tag(fd, 0, tag)` 认领所有权，析构时调用 `android_fdsan_close_with_tag(fd, tag)` 释放。
4. **稀疏覆盖排查陷阱**：若进程中只有部分句柄接入 `fdsan`，报错栈可能落在使用了 `unique_fd` 的无辜旁观线程（因为真正的肇事线程提前关掉了它的 `fd` 导致编号复用）。扩大同进程内 `unique_fd` 覆盖率即可把崩溃精准锁定到真正的重复关闭点。

依据：Android 13 `bionic/docs/fdsan.md`、`bionic/libc/include/android/fdsan.h`。

**Q39: [learning] Bionic 的 fdtrack 与 libfdtrack.so 如何使用，排查 fd 泄漏有哪些代价与策略？**

`fdtrack` 是 Android 11（API 30）引入的文件描述符泄漏追踪机制，由 Bionic 内部句柄创建/销毁钩子（如 `open.cpp` 中的 `FDTRACK_CREATE`）与实现栈回溯的 `libfdtrack.so` 两部分组成。

1. **启用与导出**：在目标进程中调用 `dlopen("libfdtrack.so", RTLD_GLOBAL)` 即可自动注册追踪钩子开始记录每个 `fd` 的创建调用栈。需要输出时调用 `fdtrack_dump` 或向进程发送保留信号 `BIONIC_SIGNAL_FDTRACK`（定义于 `<bionic/reserved_signals.h>`），结果将输出至 logcat。
2. **自定义回调接口**：平台组件可引入 `<bionic/fdtrack.h>`，通过 `android_fdtrack_compare_exchange_hook` 注册自定义异步信号安全回调（Bionic 会自动跳过 `vfork` 期间的线程）。
3. **性能代价与分级策略**：`libfdtrack` 选用 `libunwindstack` 以便穿透 ART Java/Native 混合栈，但单次创建回溯开销较大，不适合在 `system_server` 等延迟敏感进程常开。生产推荐采用阈值触发策略：定期检查进程 `fd` 数量，跨过低阈值时动态开启追踪采集一段泄漏样本，跨过高阈值时导出日志再中止。

依据：Android 13 `bionic/docs/fdtrack.md`。

**Q40: [learning] 在 AOSP 平台开发中，何时应给 Bionic 新增系统调用封装，标准流程是什么？**

给 Bionic 增加系统调用封装的默认原则是「非必要不新增」：仅当该系统调用属于 POSIX 标准、已被 glibc/musl 等主流 C 库封装，或平台内存在多处跨项目通用需求时才纳入 Bionic，否则应直接在业务代码中使用通用 `syscall(3)`。

确需新增时，Android 13 Bionic 规定了六个标准步骤。

1. **登记系统调用表**：在 `bionic/libc/SYSCALLS.TXT` 按签名格式新增条目，由构建期 `gensyscalls.py` 自动生成各架构汇编 stub。
2. **补齐常量与头文件声明**：确认内核 UAPI 头文件是否已含常量（必要时先同步 UAPI 头文件），再在 `bionic/libc/include/` 对应头文件中声明函数并标注 `__INTRODUCED_IN(api)`。
3. **补充简洁注释**：在头文件写明单句功能、返回值与错误语义、引入的 Android 版本及 Android 特有差异。
4. **导出符号版本**：将新符号加入 `bionic/libc/libc.map.txt` 对应 API 版本区段。
5. **处理 32/64 位大整数参数**：若含 `off_t`/`off64_t` 等 64 位参数，需分别评估 `foo` 与 `foo64` 变体并在 32 位和 64 位架构实测。
6. **补充单元测试**：在 `bionic/tests/` 编写测试验证参数编组、符号导出与错误返回（内核行为本身由 LTP 覆盖），并用 `strace` 核对实际发出的系统调用号。

依据：Android 13 `bionic/README.md`。

**Q41: [learning] 如何编译并运行 Bionic 单元测试与基准测试验证原生库改动？**

修改 Bionic 头文件或实现后，应先做全树编译影响验证，再结合设备侧 gtest、宿主机对照测试与微基准测试核验正确性和性能。

1. **全树编译核对**：修改 `libc` 头文件等高影响变更后，执行 `make checkbuild` 覆盖测试与开发者工具模块，避免普通 `make` 漏掉破坏。
2. **设备侧单元测试**：在 `$ANDROID_ROOT/bionic` 执行 `mma` 并同步至设备，随后运行 `/data/nativetest64/bionic-unit-tests/bionic-unit-tests`（以及 `-static` 静态版本，可用 `--gtest_filter="malloc*"` 过滤子集）。用 GDB 挂载调试时附加 `--no-isolate` 禁止每用例独立 fork。
3. **CTS 与宿主机对照**：运行非 root 兼容性校验可执行 `cts-tradefed run singleCommand cts --skip-preconditions -m CtsBionicTestCases`。在 x86/x86_64 lunch 环境下可通过 `./tests/run-on-host.sh 64` 或 `./tests/run-on-host.sh glibc` 与宿主机 glibc 行为横向核对。
4. **分配器与微基准测试**：构建 `mmma -j bionic/benchmarks` 后，运行 `/data/benchmarktest64/bionic-benchmarks/bionic-benchmarks`，建议附加 `--benchmark_repetitions=10 --benchmark_report_aggregates_only=true --bionic_cpu=3` 绑核以减少大小核迁移抖动。

依据：Android 13 `bionic/README.md`、`bionic/docs/native_allocator.md`。
