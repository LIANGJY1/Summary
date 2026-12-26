# Bionic：C 运行库、系统调用封装与动态链接器

> 以 Android 13 的 bionic 为主，涵盖基础架构与系统调用转发、动态链接器命名空间隔离、符号解析及内存分配。

**Q1: [learning] Bionic 是什么，它由哪些核心模块组成，如何把用户态函数转成内核系统调用？**

Bionic 是 Android 平台自研的 C 标准运行库、数学库与动态链接器总称，定位等同于桌面 Linux 上的 glibc，是所有用户态原生代码（含 ART、libbinder 与 NDK 应用）接入 Linux 内核的基础层。它通过「C/C++ 参数规整包装 + 构建期生成的架构汇编 stub」把标准函数调用转为内核系统调用，并在返回时把内核负数错误码转换为 POSIX 的 `-1` 与线程局部 `errno`。

以 Android 13 源码为例，Bionic 由五个核心部分组成。

1. **libc（libc.so / libc.a）**：提供 POSIX 与 C 标准接口（如 `open`、`ioctl`、`mmap`、`pthread`、`malloc`），整合了上游 BSD 源码与 Android 定制实现（系统属性、Scudo 堆分配器、fd 追踪等）。
2. **libm（libm.so / libm.a）**：提供独立的数学函数实现（如 `sin`、`cos`），沿袭 Unix 将数学库与基础 C 库分离的传统。
3. **libdl（libdl.so）**：提供 `dlopen`、`dlsym` 等动态加载接口桩，运行期由动态链接器接管并指向自身真实实现。
4. **libstdc++（libstdc++.so）**：仅提供极简 C++ ABI 运行时支持（如线程安全静态初始化 `__cxa_guard_acquire` 与纯虚函数兜底），完整 C++ 标准库由 `libc++` 提供。
5. **linker / linker64（/system/bin/linker64）**：ELF 动态链接器（对应 `PT_INTERP`），负责装载共享库、执行命名空间隔离校验与符号重定位，随后将控制权交给程序入口。

Android 选择自研 Bionic 而非直接采用 glibc，主要基于三点工程权衡。

1. **许可证边界**：glibc 使用 LGPL，而 Bionic 主体采用 BSD 协议，避免了基础用户态库向生态引入传染性合规风险。
2. **体积与移动裁剪**：去除大量桌面历史兼容包袱以节省内存与存储，并直接内置轻量 pthread、linker 命名空间隔离等 Android 平台机制。
3. **安全演进可控**：便于按 Android 版本持续集成 Scudo 分配器、FORTIFY 边界检查、MTE 内存标签和 `fdtrack` 调试能力。

系统调用转发原理（以 Android 13 ARM64 上 `open` 打开 `/dev/binder` 为例）。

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

依据：Android 13 `bionic/README.md`、`bionic/libc/bionic/open.cpp`、`bionic/libc/SYSCALLS.TXT`、`bionic/libc/tools/gensyscalls.py`。

**Q2: [learning] Bionic 链接器如何利用 AT_BASE 完成自举？**

内核根据主程序的 PT_INTERP 映射解释器，并通过辅助向量中的 AT_BASE 提供解释器基址。链接器先运行不依赖常规重定位结果的早期代码。

1. **定位自身**。解析自身文件头和程序头，利用首个可加载段的文件偏移与虚拟地址计算装载偏移。
2. **自重定位**。构造自身的 soinfo，prelink_image 读取动态段，link_image 修正地址。此时不能依赖尚未可用的普通库环境。
3. **接管主程序**。继续解析主程序及其依赖，完成重定位和初始化后交给程序入口。直接运行链接器时，基址来源需按独立执行分支判断。

依据：Android 13 的 linker_main.cpp。

**Q3: [learning] Android 动态链接器为什么需要命名空间？**

命名空间限定一组共享库的搜索范围和符号可见性。Android 用它控制同一进程中来自系统、厂商和应用的原生依赖。

1. **同名冲突**。框架进程可能加载厂商提供的同进程 HAL。两边各自依赖同名但实现不同的库时，需要隔离解析范围。
2. **运行期依赖**。dlopen 可在构建完成后才决定加载哪个库，单靠构建图无法检查全部依赖。链接器可以在加载时检查路径和共享规则。
3. **与 glibc 对照**。glibc 的 dlmopen 也可为不同依赖组建立独立链接映射。Android 进一步将命名空间配置与平台分区及应用可见接口结合。

依据：AOSP《Linker namespace》。

**Q4: [learning] Android 如何生成链接器命名空间配置？**

Android 11 起，linkerconfig 在系统启动时根据分区、模块和兼容性配置生成运行时规则。

1. **确认文件**。常规入口为 `/linkerconfig/ld.config.txt`，部分模块有专用配置。应根据实际程序路径确认使用哪一份。
2. **确认配置段**。检查可执行文件匹配的目录段及默认命名空间，再结合实际调用库判断加载上下文。
3. **读取规则**。查搜索路径、许可目录和跨空间链接。源码模板描述生成输入，设备上的最终配置还受产品选择影响。

**Q5: [learning] Bionic 命名空间的隔离、共享和匿名标志分别控制什么？**

Android 13 的 create_namespace 用标志位组合行为。是否限制文件路径和是否继承父命名空间是两个独立条件。

1. **REGULAR 与 ISOLATED**。普通空间不额外限制文件位置，隔离空间会核对允许的库名和路径。文件权限仍独立生效。
2. **SHARED**。创建时追加父空间的搜索和许可路径，复用其已有库并复制链接关系。之后新加载的库不会仅因这个标志自动同步。
3. **SHARED_ISOLATED**。继承父空间已有内容，同时启用隔离检查。
4. **EXEMPT_LIST_ENABLED**。允许进入旧应用兼容检查，实际能否豁免还看目标版本和库名。
5. **ALSO_USED_AS_ANONYMOUS**。无法从调用地址识别所属库时使用该空间。重复设置已指定的匿名空间会失败。

依据：linker.cpp 中 create_namespace、set_anonymous_namespace。

**Q6: [learning] soinfo 如何描述已加载的共享库？**

soinfo 是 Bionic 链接器为已加载对象维护的运行时记录。排查问题时可按三个维度读取。

1. **文件身份**。真实路径、设备号、inode 和文件内偏移帮助判断是否为同一文件，SONAME 则用于按依赖名匹配。
2. **映射与链接**。基址、装载偏移、动态段、依赖和符号表描述对象在哪里、需要解析哪些符号。
3. **归属与可见性**。主命名空间决定从该库发起加载时的默认上下文，次要成员关系和全局标志影响其他库能否查到它的符号。

依据：linker_soinfo.h、linker.cpp。

**Q7: [learning] is_accessible 为什么分别检查路径和已加载对象？**

路径检查判断能否加载一个文件，对象检查判断查找符号时能否搜索一个已加载对象。文件已经映射不保证其中符号对当前调用者可见。

1. **路径重载**。隔离空间根据允许的文件名和目录判定加载资格。命中仍需满足系统访问权限。
2. **对象重载**。查当前空间的主成员、次要成员，以及主成员的直接依赖。它不会因为一次跨空间依赖就自动开放后续所有依赖。
3. **例子**。应用库直接依赖公开的 libandroid.so，后者又依赖平台内部库。应用可查找公开库的导出符号，却不能据此推断能查找内部库。

依据：linker_namespaces.cpp 中 is_accessible 的两个重载。

**Q8: [learning] search.paths 与 permitted.paths 为什么不能互换？**

搜索目录决定按库名去哪里找，许可目录决定隔离空间还允许从哪些位置加载。允许访问子目录并不会让链接器递归搜索它。

1. **文件名限制**。Android 13 的隔离空间若设置了非空 allowed_libs，先核对文件基名。它与跨命名空间的 shared_libs 是不同检查。
2. **搜索目录**。动态和默认搜索路径按直接所在目录匹配，不自动覆盖所有下级目录。
3. **许可目录**。permitted_paths 按目录树检查。例如某库位于许可目录的子目录，按明确路径可能可达，单独按库名仍可能找不到。

依据：linker_namespaces.cpp 中 is_accessible(const std::string&)。

**Q9: [learning] 命名空间之间怎样共享库，链接关系能否传递？**

命名空间链接是有方向的回退通道。A 链接 B、B 链接 C 时，A 不会自动获得 C 的全部库。

1. **方向**。A 的 links 指向 B，表示 A 可以按配置向 B 查找，反向访问需另行声明。
2. **范围**。shared_libs 限定可通过该链接查找的库名。allow_all_shared_libs 放宽这条链接的名称限制，但目标空间仍需能加载该库。
3. **创建时共享**。Android 13 未指定 SHARED 时，新空间只继承父空间的共享组。默认父空间按 DF_1_GLOBAL 选取，其他父空间按 RTLD_GLOBAL 选取。

依据：linker_namespaces.cpp 中 get_global_group、get_shared_group，linker.cpp 中 create_namespace。

**Q10: [learning] dlopen 按库名和按绝对路径加载有什么区别？**

按库名加载可以先复用可见的同名库，绝对路径则直接指定文件。跳过名称匹配不等于一定加载新副本。

1. **已有库匹配**。按 SONAME 在调用方及允许访问的关联空间查找。包含路径分隔符的请求跳过这一步。
2. **打开文件**。库名按搜索路径解析，绝对路径可直接尝试打开。取得文件身份后，链接器仍可能复用相同文件和偏移对应的 soinfo。
3. **加载与回退**。新文件须通过适用的命名空间检查。当前空间无法满足请求时，才按允许的直接链接尝试其他空间。

依据：linker.cpp 中 find_loaded_library_by_soname、load_library、find_library_in_linked_namespace。

**Q11: [learning] 按库名打开文件时，LD_LIBRARY_PATH 排在什么位置？**

在调用方命名空间内尚未复用已有库、且请求名不含路径时，Android 13 的 open_library 依次尝试以下来源。

1. **命名空间的动态搜索路径**。可能来自 LD_LIBRARY_PATH，是否采纳环境变量取决于启动上下文。
2. **请求方的 DT_RUNPATH**。用于寻找该对象的直接依赖，候选文件还需满足可达性条件。
3. **默认搜索目录**。取自当前命名空间配置，不等于设备上所有分区的库目录。

依据：linker.cpp 中 open_library、linker_main.cpp 中环境变量处理。搜索优先级不能替代访问控制。

**Q12: [learning] android_dlopen_ext 与 dlopen 有什么区别？**

`dlopen` 是不提供扩展参数的加载接口。`android_dlopen_ext` 额外接受 `android_dlextinfo`，可指定 fd、文件偏移、固定映射地址或命名空间等加载条件。传入扩展参数不代表库已经加载，也不保证链接器会直接复用已加载对象。

1. **普通 `dlopen`：**扩展参数为空，链接器按调用方命名空间解析路径并打开库文件。
2. **扩展加载：**只有设置对应 flags 时，链接器才使用 `android_dlextinfo` 中的字段。例如 `ANDROID_DLEXT_USE_LIBRARY_FD` 让链接器从指定 fd 读取，`ANDROID_DLEXT_USE_LIBRARY_FD_OFFSET` 指定文件内偏移。
3. **已加载对象复用：**链接器会依据名称、路径或文件身份等规则检查是否已有可复用的 `soinfo`。复用与否由加载查找逻辑决定，不由 `extinfo != nullptr` 单独决定。
4. **Java 加载边界：**`System.loadLibrary` 可通过 Android 的扩展加载路径携带 ClassLoader 关联的命名空间信息，因此它与某个 native 调用点的 `dlopen` 可能落在不同命名空间。排查“Java 加载成功、native 再加载失败”时，应比较两次调用的命名空间和目标库可达性。

依据：Android 13 Bionic `linker/dlfcn.cpp`、`linker/linker.cpp` 与 `libdl` 的 `android_dlextinfo` 定义。

**Q13: [learning] 传入 RTLD_LAZY 能把 Bionic 的符号绑定推迟到首次调用吗？**

Android 13 的 Bionic 接受 RTLD_LAZY 标志，但仍在加载时执行所需重定位。缺失必要的强符号通常会在加载阶段暴露。

1. **装载**。展开 DT_NEEDED 依赖，映射需要的新对象并读取动态段。
2. **链接**。组装查找范围，解析重定位引用并保护只读重定位区域。加载成功不保证以后显式 dlsym 查询的任意符号都存在。
3. **初始化**。dlopen 返回前可运行新加载对象的构造函数。通过 Java 加载时，ART 随后查找并调用可选的 JNI_OnLoad，计时需分开。

依据：linker.cpp、ART 的 JavaVMExt::LoadNativeLibrary。

**Q14: [learning] dlsym 的普通句柄、RTLD_DEFAULT 与 RTLD_NEXT 从哪里查符号？**

普通库句柄从指定对象出发，两个特殊句柄则先走命名空间内的线性查找。选错起点会漏掉已经加载的符号。

1. **普通库句柄**。通常从目标库及可见依赖中按广度优先查找。主程序句柄是特殊情况，可转入默认线性查找。
2. **RTLD_DEFAULT**。从命名空间列表头开始。Android 13 对目标版本不低于 23 的非全局库跳过全局扫描，未命中时还可查调用者的局部依赖组。
3. **RTLD_NEXT**。先定位调用者，再从它之后查找同名符号。无法识别调用者时可能失败，回退局部组时也要跳过调用者及之前的对象。

依据：linker.cpp 中 dlsym_linear_lookup、dlsym_handle_lookup_impl。

**Q15: [learning] 应用能加载哪些公开原生库？**

应用通常可以使用自身打包且匹配当前架构的库，以及系统按应用命名空间公开的库。系统内部已经加载的库未必对应用开放。

1. **应用自身**。检查包内是否带有目标架构的库，并确认其间接依赖也能解析。
2. **系统公开库**。例如 libc.so 属于公开原生接口，应用可在规定范围内使用。公开清单和命名空间链接共同决定实际范围。
3. **系统私有库**。libart.so 即使出现在进程映射中，也不是应用可依赖的公开接口。开发时应选公开接口，避免绑定平台内部实现。

依据：AOSP《Namespaces for native libraries》。

**Q16: [learning] 链接器 greylist 与 exempt list 是什么关系，能否让应用随意加载私有库？**

不能。早期源码把兼容例外称为 greylist。后续 Bionic 使用 exempt list 等实现承接旧应用兼容，但它不是供新应用任意加载私有库的通用白名单。是否启用取决于命名空间配置、目标 SDK 和所请求的库。

1. **旧称与现行实现：**早期 linker 源码有 `is_greylisted()` 与 greylist 开关。Android 13 及当前 AOSP 源码使用 exempt-list 兼容路径，配置由 `ANDROID_NAMESPACE_TYPE_EXEMPT_LIST_ENABLED` 控制。
2. **适用范围：**AOSP exempt-list 代码仅对目标 SDK 低于 Android N（API 24）的应用保留相应兼容例外，并限制可豁免的库名或依赖场景。目标 SDK 达到 API 24 及以上时，该路径不提供例外。
3. **排查方式：**遇到历史应用加载行为与新应用不同，应核对设备 linker 分支、namespace 配置和应用 target SDK。不能把旧称“greylist”当作当前任意私有库都可加载的规则。

依据：AOSP Android 13 Bionic `linker/linker.cpp`、`linker/linker.h` 的 exempt-list 路径与 namespace flag。

**Q17: [learning] product 分区的原生接口约束如何在构建和运行时生效？**

Android 11 对 product 分区强化接口约束，目的是让产品组件可以独立于系统内部实现演进。构建检查和运行时命名空间处理不同问题。

1. **构建时**。Soong 根据模块属性生成适用的分区变体。product 模块依赖仅有系统内部变体的库时，可能因缺少兼容变体而构建失败。
2. **运行时**。链接器根据进程命名空间限制可访问的库。动态加载引入的依赖可能在构建时未被发现。
3. **处理**。先确认依赖是否应作为跨分区接口提供，再核对产物安装位置和可见性。Java 接口范围需要按其自身规则检查。

依据：AOSP《Enforce product partition interfaces》。

**Q18: [learning] 跨 Android 版本排查链接器命名空间时，需要核对哪些差异？**

跨版本比较要同时确认系统分支、目标应用版本和设备生成的配置。相同的库路径不保证两台设备拥有相同可见范围。

1. **平台演进**。Android 8.0 的 Treble 配置区分框架与厂商依赖，历史设备可能使用不同的静态配置文件。
2. **配置来源**。Android 11 起需优先核对启动时生成的配置及已安装模块，避免套用旧版本模板。
3. **应用差异**。对同系统版本还要核对目标 SDK、加载器和实际调用库。历史兼容例外可能使两个应用的加载结果不同。

**Q19: [learning] VNDK 弃用后，framework 与 vendor 的原生库隔离靠什么维持？**

Android 15 起弃用 VNDK（Vendor Native Development Kit）后，链接器命名空间和稳定接口仍约束框架与厂商之间的依赖。

1. **新镜像**。原先由 VNDK 提供的相关库改由 vendor 或 product 镜像随需要安装。旧路径缺失时，应核实实际分区归属。
2. **旧镜像**。为兼容已有厂商镜像，仍可能保留版本 14 及以下的 VNDK 模块。不能仅凭系统版本推断旧模块已经消失。
3. **运行时**。核对稳定接口、设备生成的搜索路径与跨空间共享关系。厂商随包提供依赖不意味着取消隔离。

依据：AOSP《Vendor Native Development Kit》。

**Q20: [learning] 如何区分找不到库、命名空间拒绝和符号缺失？**

先记录最早的加载错误、调用进程、目标架构及实际失败的依赖名。顶层库存在时，失败也可能来自它的间接依赖。

1. **未找到**。对照包内文件、真实路径和 DT_NEEDED，确认对应位数的依赖是否存在并能被搜索到。
2. **访问受限**。若提示 namespace 不可达，检查加载方所属空间、许可路径和共享链接。若有权限错误或匹配的拒绝日志，再核对文件权限及 SELinux。
3. **符号缺失**。检查实际加载的库版本、动态符号表、符号版本和查找范围。能打开文件不代表它导出了调用方需要的符号。

**Q21: [learning] 调试环境能加载的库，为什么量产环境仍可能失败？**

调试成功只说明当前进程满足了加载条件。稳定修复需要恢复正确的依赖关系。

1. **按路径加载成功**。说明该文件在当前环境可被打开，不能证明量产包中按名称查找时会选到同一份库。
2. **修改搜索环境后成功**。说明路径或候选顺序发生变化。应检查正式构建的安装规则及依赖声明，避免依赖临时环境。
3. **换同名库后成功**。名称相同不能保证二进制接口一致，还要检查架构、导出符号和依赖版本。应用依赖私有接口时优先迁移到公开接口。

**Q22: [learning] Bionic 的 malloc 最终走到哪个分配器？**

Bionic 的 malloc 是分配入口。实际分配器取决于产品构建及是否启用了调试或跟踪分派。

1. **常规构建**。Android 11 起多数设备使用 Scudo，部分低内存配置仍可使用 jemalloc。
2. **运行时分派**。调试和采样工具可通过分派层接管分配调用。排查时应核对产品配置和实际堆栈。
3. **统计边界**。对象释放后，分配器可能保留空闲块或页面。驻留集未立即下降，不足以证明仍有等量的活跃分配。

依据：AOSP《Scudo》，Android 13 的 bionic/libc/bionic/malloc_common.cpp。
