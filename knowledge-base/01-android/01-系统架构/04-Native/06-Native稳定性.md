# 第 14 章　Native稳定性

[上一章](05-Rust.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](07-共享内存.md)

> 机制按 AAOS13（Android 13）本地源码核对并逐题标注，不在本地树的组件按源材料（Android 17 锚点）转写并标注版本差异。主线：MTE 与 GWP-ASan 的检测实战边界（请求不等于生效、抽样决定覆盖、可恢复不等于安全），Native Hook 从命中路径出发的选型与实现风险，Native 动态库的可信发布、只读装载与回滚事务，第三方 SDK 的测量归因与退出治理。MTE 标签机制、SYNC/ASYNC 报告差异与 memtagMode 决策链的机制层见 [回收与压缩](../../03-系统服务/06-内存管理/03-回收与压缩.md)。

## 第1节　内存错误检测与报告

**Q1: [learning] ARM MTE 检测内存错误的原理是什么？**

MTE 为每 16 字节的标签粒度保存一个 4 位分配标签，并把指针虚拟地址的 bits[59:56] 作为逻辑标签。CPU 访问标签内存时比较两者，不匹配则按当前线程的检查模式报告。它能发现的空间错误是越过 16 字节粒度边界访问相邻数据，时间错误是内存释放重分配后换了标签、旧指针继续访问。

概率性来自两点：4 位标签只有 16 种取值，错误访问可能猜中标签——偏重释放后使用的独立随机标签策略给出的均匀检出概率约为 15/16（约 93%）。越界访问仍落在同一 16 字节粒度内时，没有标签边界可以触发检查。因此 MTE 是原生内存错误的检测与缓解手段，不能证明程序不存在内存错误。

MTE 只检查使用标签内存的访问：Java/Kotlin 对象由 ART 管理，32 位进程、未启用 `PROT_MTE` 的映射、没有正确设置标签的自定义分配器都不在保护范围内。判断设备能力应直接查询（如 `adb shell grep -w mte /proc/cpuinfo`），不能由 SoC 宣传名称或 Android 版本反推。部分设备还需要开发者选项重启到支持 MTE 的配置。

**Q2: [learning] MTE 三种检查模式如何影响报错时机？**

SYNC 在发生不匹配的那条指令上同步报告：SIGSEGV 加 `SEGV_MTESERR`，si_addr 为故障地址，该次访问不完成。tombstone 可以给出出错 PC 与地址，Android 还会让 Scudo 记录内存分配与释放调用栈补充上下文，适合开发测试和需要准确归因的高价值进程。ASYNC 允许 CPU 继续执行，在之后的时刻报告：`SEGV_MTEAERR` 且 si_addr 通常为 0，故障地址与触发指令一般无法准确恢复，适合开销较低的生产检测——发现问题后应回到 SYNC 复现。ASYMM 对读同步、对写异步，性能接近 ASYNC 且能定位读错误。

应用 manifest 只接受 `off`、`default`、`sync`、`async`，没有 `asymm` 值：Bionic 在请求 ASYNC 时把 `PR_MTE_TCF_ASYNC | PR_MTE_TCF_SYNC` 两个模式位一并交给内核，内核可结合 CPU 首选模式（sysfs 的 `mte_tcf_preferred`）选择实际执行模式。开销没有通用百分比——硬件检查、Scudo 标签管理和 SYNC 调用栈记录的成本随 CPU 与负载变化，评估时对同一发布构建分别跑 OFF、ASYNC 与 SYNC，比较帧长尾、CPU 时间、指令数与 RSS。

**Q3: [learning] memtagMode 的配置一定会生效吗？**

Manifest 表达检查请求，最终行为还受硬件、系统策略和进程配置影响。排查时把请求值和故障现场分开记录。

1. `off` 明确请求关闭检查，`default` 交给平台决定。没有显式配置时，不能据此填写“已关闭”。
2. `sync` 请求同步检查，利于定位出错指令。`async` 请求异步检查，设备可能按 CPU 策略增强检查，不能从配置反推每次访问的模式。
3. 核对最终合并的 Manifest，包括进程级覆盖。确认故障来自哪个进程，再看 tombstone 的 `tagged_addr_ctrl` 和 signal code。只有请求值时，实际模式记为未知。

例如调试包仅给主进程启用同步检查，车载媒体解码在独立进程崩溃，就要单独核对解码进程的配置和现场。

**Q4: [learning] memtagMode 如何传到 Bionic 和 Scudo？**

应用进程由 Zygote 派生，堆标签级别按优先级取值后经 mallopt 交给分配器。按 AAOS13 源码核对（`Zygote.java`、`com_android_internal_os_Zygote.cpp`）：决策顺序为 `<process android:memtagMode>` → `<application android:memtagMode>` → 兼容性变更开关 `NATIVE_MEMTAG_SYNC` → `NATIVE_MEMTAG_ASYNC` → 应用显式关闭 TBI（`allowNativeHeapPointerTagging` 为 false 则 NONE）→ `persist.arm64.memtag.app_default`。进程派生时 `SpecializeCommon()` 调用 `mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, level)`（选项编号 -204，按 `malloc.h` 核对）。`ApplicationInfo` 的内部常量 `MEMTAG_DEFAULT=-1/OFF=0/ASYNC=1/SYNC=2` 属于隐藏实现，应用只应使用 manifest 字符串。

运行时 ASYNC 与 SYNC 可以反复切换，用于复现问题。从 NONE 重新开启不被支持，TBI 与 ASYNC/SYNC 之间也不能互换——按 AAOS13 的 `heap_tagging.cpp` 核对，重新启用会因现有指针与内存块无法安全恢复统一带标签状态而失败。策略应在进程启动时定好。

两个实现细节：Bionic 初始化把 `PR_MTE_TAG_SET_NONZERO`（非零标签掩码，按 `bionic_prctl.h` 核对为 0xfffe）交给 prctl，标签 0 留给 Scudo 分配块头，帮助捕获对分配器元数据的线性越界——这是 Scudo 的约定而非架构规则。版本边界：材料按 Android 17 核对的链首项 `persist.arm64.memtag.app.<package>`（按包名覆盖）在 Android 13 中不存在，A13 链从进程属性开始。

**Q5: [learning] 只设置 memtagMode 覆盖不了哪些内存？**

`android:memtagMode` 只覆盖普通系统分配器管理的原生堆。栈 MTE 需要编译器为栈对象插桩，并在 ELF 中声明 `DT_AARCH64_MEMTAG_STACK`，由链接器与 libc 在启动或 `dlopen()` 时把线程栈重映射为 `PROT_MTE`。全局变量 MTE 需要编译器与 LLD 链接器生成 `DT_AARCH64_MEMTAG_GLOBALS/GLOBALSSZ` 描述符，链接器为可写数据段写入分配标签，文件映射不支持时复制到私有匿名映射（会失去文件页共享）。NDK 侧的编译链接选项是 `-fsanitize=memtag`、`-march=armv8-a+memtag` 与 `-fsanitize-memtag-mode=sync`，官方将这类插桩构建定位为调试用途。

验证顺序：确认设备 `/proc/cpuinfo` 有 mte。确认进程重启后处于预期模式——manifest 为 default 或未指定的应用可用 `adb shell am compat enable NATIVE_MEMTAG_SYNC com.example.app` 临时启用（ASYNC 对应 `NATIVE_MEMTAG_ASYNC`），下次启动生效。用 SYNC 复现 ASYNC 上报的场景。对照 tombstone 中 `SEGV_MTESERR` 的故障地址与分配/释放调用栈。保留 MTE 与 ASan/HWASan 的互补测试。

版本边界：Android 12 起 AOSP 平台与分配器系统性支持 MTE，AAOS13 已含决策链与 mallopt 通路（本地源码核对）。栈标签自 Android 14 QPR3 起面向应用，全局变量链接器支持与 Android 17 的 MTE ifunc 细节按材料核对，不能按本地树确认。

**Q6: [learning] 为什么不能按 MTE 标签位数推算 PSS 增量？**

4 位标签只是架构的标签存储格式，PSS 变化取决于标签存储、分配器元数据、页提交、工作集与故障模式的叠加，方向和幅度都随负载变化，官方与材料都不给出固定百分比。MTE（Memory Tagging Extension）把内存划成 16 字节 granule，每粒 4 位 allocation tag，指针高位携带 logical tag，访问时比较两者。tag mismatch 可同步报告到出错指令、异步延迟到内核入口，或用 asymmetric 模式（读同步、写异步）。

生效是三件独立的事叠加：内核 CONFIG_ARM64_MTE 与硬件支持（HWCAP2_MTE 告知用户态）。映射带 PROT_MTE（匿名映射或 tmpfs/memfd 等 RAM-backed 文件映射）。线程经 PR_SET_TAGGED_ADDR_CTRL 设置 tagged-address ABI 与 fault mode。Android 应用通常由 android:memtagMode、runtime 与 Scudo 分配器完成进程级原生堆配置，不要求业务代码逐个调用 mmap。

评估时至少分别记录：进程 PSS/RSS、匿名页与 swap。分配与释放速率及 Scudo 路径。同步 fault 的定位收益与用户可见延迟。异步 fault 的发现延迟与崩溃归因。同一业务脚本下的 CPU time、帧时间与功耗。同步模式适合需要精确故障地址的验证阶段，生产策略要结合崩溃治理、性能与设备覆盖率，不能为了安全标签无差别开启同步模式。

## 第2节　灰度启用与工具选择

**Q7: [learning] 应用如何分批启用 MTE 并控制回退风险？**

在进程创建阶段生效：manifest 请求经 Zygote 决策链映射为运行时标志，再经 native 侧 `mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, ...)` 交给分配器（决策链与 mallopt 通路按 AAOS13 源码核对）。因此普通应用不能用业务远程配置把一个已经以 `off` 启动的进程切到 `async`，也不能保证正在运行的进程立刻响应新发布的 manifest。远程配置仍有用途：关闭高风险 Native 功能、降低并发、展示原生错误页或阻止问题页面进入——但都不是切换检查模式。

可行的分批启用路径按构建与发布控制：debug 与内部测试包用 SYNC 覆盖 Native 单测、集成测试和长稳。单独制作 canary 包或通过 Play 分阶段发布请求 ASYNC。多进程应用先选 Native 风险高、业务可恢复的独立进程。

观察后再扩大覆盖，出现不可接受回归时停止扩大或发布关闭 MTE 的修正版。发布前要具备：精确 Build ID 与未剥离符号归档、只负责一次 fatal signal 的采集方案、tombstone 保留解析、关键状态的进程外持久化，以及同一负载下 off/SYNC/正式配置的性能对照。

一个容易漏掉的诊断边界：ASYNC 请求在某个 CPU 上被增强为 SYNC 时错误现场可能更精确，但进程并未按 SYNC 配置分配器，所以仍未必有分配/释放调用栈，归因不能套用 SYNC 报告的权重。

**Q8: [learning] GWP-ASan 的两层抽样如何理解？**

不意味着。GWP-ASan 先决定某次进程启动是否启用（进程级抽样），再从该进程的内存分配中抽样（分配级抽样），只有同时通过两层选择的对象才进入由不可访问 guard page 包围的受保护槽位。分配级默认值按 AAOS13 源码核对（`bionic/libc/bionic/gwp_asan_wrappers.cpp`）：`SampleRate = 2500`（选中进程内约 1/2500 的分配进入保护）、`MaxSimultaneousAllocations = 32`（同时可占用的槽位上限）、进程级抽样率默认 128——即“启用”本身还要先过一次约 1/128 的启动命中。`android:gwpAsanMode` 支持 `never`、`default`、`always` 三种请求（已与官方文档核对）：`always` 只取消进程启动这一层抽样（每次启动都启用），仍只保护部分分配。Android 13 及以下 `default` 对普通应用关闭，Android 14+ 的 `default` 是约 1% 启动命中的 Recoverable 模式。因此不能把两种覆盖率相加成“内存安全百分比”，也不能用固定 `1/N` 推导某个缺陷的发现率。

盲区要单独列出：未被抽中的分配不受保护。越界仍落在槽位可访问范围内时可能不触发。槽位复用会缩短旧地址的可诊断窗口。直接 `mmap`、自研 arena、栈、全局变量和 GPU 缓冲不属于这条分配器路径。普通内存泄漏不会因对象长期未释放而自动触发。guard page 跟随系统页大小，16 KB 页设备上的虚拟地址布局和固定内存成本不同，报告应记录实际页大小、ABI、Build ID 与进程配置。另外 AAOS13 的初始化流程是 GWP-ASan 先建立 dispatch 基座、`malloc_debug`/heapprofd 再叠加其上（`bionic/libc/bionic/malloc_common_dynamic.cpp`），泄漏画像与越界诊断通常要分开实验并记录 allocator hook 状态。

**Q9: [learning] Recoverable GWP-ASan 如何处理首次检测到的错误？**

Android 14 / API 34 起，manifest 未填写或使用 `default` 的普通应用采用 Recoverable GWP-ASan：约 1% 的进程启动会启用它（已与官方文档核对）。Android 17 的 Bionic 默认 `Recoverable=true`，命中受保护池错误后 debuggerd 先生成首份完整报告，再让分配器处理故障槽并允许进程继续运行，但同一进程只有第一次错误走完整 tombstone/DropBox 流程，后续只执行 pre/post hook。应用自定义的 `SIGSEGV` 处理函数不会收到这种可恢复错误。

Android 13 上行为完全不同：按 AAOS13 源码核对，`SetDefaultGwpAsanOptions()` 只设置 Enabled、SampleRate、MaxSimultaneousAllocations 等字段，没有 Recoverable 选项——命中即按致命信号终止进程，且 `default` 对普通应用默认关闭，应用要显式声明 `gwpAsanMode` 才启用。无论哪个版本，都要遵守同一条规则：“进程没有立刻退出”不代表状态安全——发生释放后访问或越界后官方把后续行为定义为不确定，Recoverable 事件仍应进入稳定性指标、去重、告警和高优先级修复队列，支付、写入等有副作用的操作不能因为进程继续运行就自动重试。APM 分类还要区分两条可恢复路径：Recoverable GWP-ASan 与 Permissive MTE 最终都以可恢复崩溃处理，但入口条件不同——前者是带 fault address 且地址属于 guarded pool 的 `SIGSEGV`，后者看 `SEGV_MTESERR`/`SEGV_MTEAERR`，不能把所有可恢复 `SIGSEGV` 归为同一类。

**Q10: [learning] MTE 错误报告能否靠吞掉 SIGSEGV 消除？**

不能吞。MTE 标签不匹配通常表示进程确实违反了带标签内存的访问约束，不应简单归为“误报”——看起来像误报的情况往往错在归因过程：把 ASYNC 报告点当成错误访问点、使用了不匹配的符号版本、自定义分配器没有遵循标签语义、旧代码破坏了指针高位。正确做法是修复证据指向的内存使用错误。无法更新且持续触发缺陷的第三方 `.so`，短期只能隔离进程、回到上一版本或发布关闭该进程 MTE 的新构建。

采集器协作按 AAOS13 源码核对：debuggerd 的信号处理器注册了 `SA_SIGINFO | SA_ONSTACK | SA_RESTART | SA_EXPOSE_TAGBITS`（`system/core/debuggerd/handler/debuggerd_handler.cpp`），其中 `SA_EXPOSE_TAGBITS` 请求内核在错误地址中保留标签位，供 MTE 诊断使用。应用侧边界：致命信号只由一个采集器负责，避免多个 SDK 反复覆盖信号处理配置。信号处理函数不分配堆内存、不做完整符号化、不发网络请求。原样保存 `siginfo_t` 与 `ucontext_t` 的可用字段。不尝试从 MTE 错误恢复业务执行，保留系统默认终止与 tombstone 生成路径。ASYNC 报告不能把处理函数看到的当前 PC 写成“内存破坏发生点”。第三方采集器必须用受控故障验证：SYNC 释放后访问、SYNC 越界、ASYNC 错误、栈溢出和多线程同时崩溃，逐项确认报告、tombstone、Build ID 与 `si_code`。

**Q11: [learning] 启用 MTE 后崩溃率上升一定是坏事吗？**

不一定是坏事。MTE 会把静默内存破坏更早转成可识别的 `SIGSEGV`，启用初期崩溃增加很可能说明以前隐藏的缺陷被暴露。目标是发现、定位并修复内存安全缺陷，而不是只追求 MTE 崩溃数下降。正确度量是崩溃率必须同时报告用户、会话或进程启动分母，修复后同一版本和测试负载下 MTE 事件下降才说明缺陷得到处理。“没有报告”不能证明没有缺陷。

性能没有可引用的单一百分比：开销受 CPU 实现、检查模式、分配栈记录、分配行为和负载影响，应使用同一正式版本、相同设备电源状态和相同负载，比较启动/交互/长任务时延分布、CPU time、功耗温升、内存占用，以及 Native 崩溃、ANR、业务失败与进程重启，并按进程和设备档位分组。SYNC 测试不能只跑正常路径，要覆盖不可信输入解析、跨语言对象所有权、异步回调、取消、对象池、JNI 引用、线程退出、热更新资源和第三方 `.so`。发布报告必须同时写清进程启动覆盖与内存分配抽样（GWP-ASan 场景），避免把“没有命中”解释为“没有缺陷”。

**Q12: [learning] 如何选择 Scudo、GWP-ASan、HWASan 和 MTE？**

先区分要定位的是非法内存访问还是对象长期留存，再按设备支持与检测开销选工具。

1. **Scudo**：Android 11 起大多数 native 分配使用的 hardened allocator，提供安全加固与统计，不给业务所有权，不自动定位泄漏。
2. **GWP-ASan**：生产环境低概率抽样，捕获被采中对象的堆 UAF 与越界并写入崩溃报告，不负责普通泄漏。
3. **HWASan**：自动化测试与内部试用，高覆盖 UAF/越界/栈错误，开销高不适合线上。NDK 支持可追溯到 NDK r21/API 29，不是“Android 14 才出现”。
4. **MTE**：依赖 Arm 硬件标签能力的 64 位设备，用于发现或缓解内存破坏，不提供泄漏引用图。
5. **ASan**：官方已标记被其他工具取代，只用于无法用 HWASan 的遗留测试场景。

判定规则：这些工具命中的是内存安全错误，应按崩溃证据修复。只有稳定增长、未释放栈与业务生命周期互相吻合时，才把结论写成泄漏。

**Q13: [learning] Native 崩溃如何从 tombstone 定位到源码？**

先读进程、崩溃线程、信号、错误码和 Abort message，再按栈帧的模块与相对 PC 还原源码。`SIGABRT` 优先追主动终止原因，`SIGSEGV` 还要结合访问地址和寄存器。

取同 ABI、同 Build ID 的未剥离库，将 backtrace 中对应帧的 `pc` 交给 `llvm-addr2line -C -f -i -e libvehicle.so 0x地址`。这里使用已经相对化的帧地址，不能再减一次映射基址。若只有寄存器绝对 PC，则要结合 maps 和 ELF 装载段换算。

栈顶在 `memcpy` 时，回查调用者给出的指针、长度和对象寿命。异步 MTE 报告的位置可能晚于坏访问，优先在同步检查环境复现。还原出行号只证明执行位置。

## 第3节　原生调用观测边界

**Q14: [learning] 三种 Native Hook 分别改动哪里？**

三者改写的对象不同。PLT/GOT Hook 修改某个调用方 ELF 的动态重定位槽（PLT 负责把外部函数调用引向链接结果，GOT 保存运行时地址，实践中通常改 GOT 中与动态重定位对应的槽位），能看到该调用方经动态链接发出的外部调用。Inline Hook 改写目标函数入口或函数内指令，能覆盖所有经过该指令地址的执行流。Trap Hook 用断点指令触发 `SIGTRAP`、在信号处理函数中改写寄存器与 PC，接近用户态软件断点。同样是 `malloc`：修改 `libfoo.so` 中 `malloc` 的导入槽只影响 `libfoo.so` 经该槽发出的调用。修改 `libc.so` 中 `malloc` 的入口会影响进程内更多调用者，同时放大递归和并发风险。

选型从“需要命中哪条调用路径”开始，而不是“PLT 失败就换 Inline”。业务优先级是：自有模块的埋点、耗时或故障注入用显式代理或编译期插桩。观察指定 `.so` 对 libc/NDK 函数的外部调用用 PLT/GOT Hook。要拦截函数内部调用、隐藏符号或经 `dlsym` 保存的直接调用才用 Inline。分配器、线程同步等高频基础函数优先用 heapprofd、GWP-ASan、Perfetto 等平台工具——代理函数极易递归，故障影响整个进程。放入面向全部用户的路径前要逐项回答：目标调用是否被 LTO、内联或直接绑定消掉。ABI 是否稳定。安装时其他线程是否正在执行待覆盖指令。新装载和卸载的 ELF 如何进出 Hook 集合。失败、重复安装、多框架共存、远程关闭时状态是否可判定。代理函数能否在递归、信号、低内存和进程退出阶段安全运行。只要一项没有答案就不上线。

**Q15: [learning] bionic linker 对 Native Hook 有哪些硬约束？**

按 AAOS13 源码核对，四条约束构成边界。

1. `RTLD_LAZY` 不受支持：linker 处理 `DT_PLTGOT` 时直接忽略（源码注释 "Ignored (because RTLD_LAZY is not supported)"），PLT 重定位在装载期间就由 `relocate()` 完成——所以 PLT/GOT Hook 修改的是 linker 已写好的重定位结果，不依赖延迟解析入口，传入 `RTLD_LAZY` 也不会得到桌面 Linux 式的首次调用再解析行为。
2. RELRO：`soinfo::link_image()` 在重定位完成后调用 `protect_relro()` 把指定内存段改为只读，落入 RELRO 的槽位加载后不可写，Hook 需按目标 ELF 和运行时映射确认页权限，`mprotect()` 可能因地址、长度、映射类型或安全策略失败，失败要有可观测的降级分支。
3. 64 位 ELF 声明 `DT_TEXTREL` 或 `DF_TEXTREL` 会被 linker 直接拒绝装载（LP64 分支报 "has text relocations"）。这项检查针对 ELF 自己声明的装载期代码重定位，与 Inline Hook 的运行时 patch 是两条独立路径，互不能为对方背书。
4. `dlopen()` 成功返回后新 ELF 的重定位和构造函数已经执行完，此时安装 Hook 只能覆盖后续调用，无法补采构造函数中的调用，新装载的 ELF 有独立重定位槽、必须另行扫描。

监听 `dlopen()` 只解决“何时重新扫描”，拿不到 linker 内部从重定位结束到 `protect_relro()` 之前的公开插入点。依赖这个内部时机的方案必须 Hook linker 私有实现，版本风险显著增加。还有一个校验细节：IFUNC 场景下 `dlsym()` 返回的是最终实现地址，`R_GENERIC_IRELATIVE` 重定位才经过 resolver——校验旧槽值时应比较最终实现地址，不能把 resolver 地址当普通函数入口。

**Q16: [learning] PLT/GOT Hook 安装成功后，哪些调用仍然不会被拦截？**

至少七类调用绕过被改写的槽：同一 ELF 内部已解析为直接分支的调用。编译器内联或 LTO 合并后的调用。hidden/protected visibility、`-Bsymbolic` 造成的本地绑定。经 `dlsym()` 保存到其他变量后再发出的间接调用。直接执行 `svc` 指令的系统调用封装。Hook 安装后通过 `dlopen()` 加载的新调用方。已卸载又复用同一地址区间的 ELF。所以“Hook 成功”只能说明某些 relocation slot 已被改写，测试报告应同时给出命中调用方列表和明确盲区。

正确的安装链路也决定了命中率：`dl_iterate_phdr()` 枚举 ELF（在回调内复制元数据、按路径或 Build ID 过滤）→ 从 `PT_DYNAMIC` 解析符号表、字符串表和重定位表 → 同时校验符号名、relocation type、当前槽值和预期目标 → 读取槽所在映射原权限并按运行时页大小计算 `mprotect()` 区间 → 先保存原函数地址（`orig` 必须先于新槽值发布，否则其他线程可能在窗口内经 proxy 跳到空地址）→ 对齐的原子指针写更新槽 → 明确决定是否恢复原权限并记录。多框架共存时由统一调度入口维护调用链，proxy 内不要随意递归调用 `dlopen()`、`dlsym()` 或日志组件（它们可能再次经过被 Hook 的路径），用线程局部重入标记和无分配记录器，unhook 前确认槽仍指向本框架入口、发现第三方改写时拒绝盲目恢复。

**Q17: [learning] AArch64 Inline Hook 难在哪里？**

难点集中在指令搬迁与并发发布。Inline Hook 覆盖目标位置的一组指令、把它们搬到 trampoline，所有依赖原 PC 的指令都要重新编码：`B/BL`、`B.cond`、`CBZ/CBNZ`、`TBZ/TBNZ`、`ADR/ADRP`、literal load 每类都有独立的长度计算和重写分支。典型错误是 `ADRP`——它按 PC 相对页地址计算，搬到 trampoline 后 PC 变了必须重算目标页，否则寄存器指向错误页，多线程下崩在不可预期位点。最终偏差取决于新旧 PC 差，不能固定按 4 KB 判断。

发布与缓存边界：AArch64 直接 `B` 使用 26 位立即数、范围约当前 PC 前后 128 MiB——能在范围内分配 branch island 时，原入口只需改写一条对齐的 4 字节指令。否则要写多指令绝对跳转序列，多指令 patch 的窗口更大，其他核心可能取到新旧混合的指令序列，一次 `memcpy()` 提供不了并发保证。“数据写入不可撕裂”也不等于“其他核心立即按新指令执行”，发布协议必须包含线程协调和指令缓存同步：Android NDK 中用 `__builtin___clear_cache(begin, end)`。AAOS13 的 bionic 只在 32 位 `__arm__` 下声明 `cacheflush()`（按 `bionic/libc/include/unistd.h` 核对），新代码应使用跨架构 builtin。页大小用运行时 `getpagesize()` 或 `sysconf(_SC_PAGESIZE)` 获取，不写死 4096 或 `PAGE_SIZE`——16 KB 页设备上 `mmap`/`mprotect` 对齐、trampoline 分配和权限恢复都要按实际页大小计算。运行时 patch 还要把映射临时设为可写可执行（W+X），这个窗口本身是攻击面，应缩短窗口、限制可修改目标、记录权限变更失败并在框架允许时恢复最小权限。不能把关闭 SELinux 或依赖 root 当作普通应用方案。最后，PAC/BTI/CFI 三类控制流保护要纳入测试：搬迁函数序言不能遗漏或重复 PAC 签名指令，BTI 保护下间接跳转入口必须有 landing pad，CFI 类型检查可能因签名不兼容直接终止进程。

**Q18: [learning] Native Hook 如何保证 ABI 和生命周期兼容？**

代理函数必须与目标完全兼容调用约定：整数、浮点、向量参数的寄存器分配，大结构体经隐藏结果指针返回，C++ 成员函数的 `this` 与 name mangling 及异常边界，可变参数与栈对齐，PAC/BTI/CFI 编译选项，以及 `errno` 是否属于接口语义。重入保护用 `thread_local` 标记 + 保存/恢复 `errno`，并用 RAII 保证每条返回路径清理线程局部状态。`thread_local` 只约束当前线程的常规递归，不能让记录函数自动满足异步信号安全。

生命周期上，每个 Hook 应有明确状态机（`DECLARED → RESOLVING → INSTALLING → ACTIVE`，失败进入 `FAILED` 并保留错误阶段证据，停用走 `DISABLING → DISABLED`）。关闭时优先逻辑停用：保留稳定入口，用原子开关让 proxy 直接调用原函数——恢复 GOT 指针不等于旧 proxy 已无人执行，恢复函数入口也不等于 trampoline 可以立刻释放，线程可能仍在其间。物理 unhook 需要活动调用计数、宽限期或暂停线程协议，并确认目标 ELF 尚未卸载、槽或指令仍属于本框架。兼容判断上，API level 只能作第一层筛选：对 `libart.so` 等私有函数 Hook 在某台 Android 13/17 设备成功，不能推导到同 API level 的其他设备——ART 等 Mainline 模块可独立升级，厂商构建会改变符号与函数序言。私有符号必须按设备 API、ABI、Build ID、符号名和入口指令摘要建允许列表，任一不匹配就停用，研究用偏移与线上允许列表分开维护。安装记录（目标 ELF 路径、Build ID、load bias、符号、原地址与 proxy 地址、relocation type 或原指令、页大小与权限变更）随崩溃事件上传，否则无法判断崩溃在业务代码、proxy、trampoline 还是多框架冲突。

## 第4节　动态库交付与回退

**Q19: [learning] Android 17 对 System.load() 加了什么约束？**

Android 17 上、以 API 37 及更高版本为目标的应用调用 `System.load()` 时，如果目标文件仍然可写，会在进入 native linker 前抛出带 "Attempt to load writable file" 的 `UnsatisfiedLinkError`。按材料对 `android-17.0.0_r1` 源码的核对，检查只挂在 `Runtime.load0()` 这条路径上：`System.load("/abs/libx.so")` 走它。`System.loadLibrary("x")` 经 `loadLibrary0()` 由 `ClassLoader.findLibrary()` 解析文件后直接调 `nativeLoad()`，当前源码未经同一段检查。自定义 `ClassLoader.findLibrary()` 配合 `loadLibrary()` 同样不经过。原生代码直接 `dlopen()` 更不会回到 Java 层。但改用 `dlopen()` 只会绕开这段 Java 检查，不会让下载的代码变可信——原生库仍受 linker namespace、ELF 格式、`DT_NEEDED` 依赖、符号解析、进程位数和 16 KB 页约束，远程 DCL 还可能违反 Google Play 政策。确需保留 DCL 时，所有入口都应执行同一套只读发布与来源验证。

版本边界按 AAOS13 源码核对：Android 13 的 `Runtime.load0()` 只做绝对路径检查（本地 `libcore/ojluni/src/main/java/java/lang/Runtime.java`，无可写检查逻辑），这条强制从 Android 14 的更安全 DCL 行为演进而来、在 Android 17 对 targetSdkVersion 37 生效。版本敏感的调用边界（`loadLibrary` 是否被纳入检查）标注为当前版本实现，不能假设未来版本相同。

**Q20: [learning] 动态库只读就可信吗？**

不代表。Android 17 的只读检查只处理“加载时文件仍可修改”造成的竞态，不能证明文件来自可信发布方，也不能代替签名、哈希、ABI、ELF、依赖与回滚检查。四类校验缺一不可：来源——发布系统用私钥为清单签名，应用用内置或受控公钥链验证。若 SHA-256 与文件由同一个未认证响应一起下发，它只能帮助发现传输损坏，攻击者仍可同时替换二者。内容——经签名的清单覆盖模块名、版本、ABI、长度、SHA-256、ELF Build ID、最低应用版本、最低/最高 API 以及允许回滚到哪些版本。位置——文件只进入应用私有目录，不从共享外部存储或其他进程可写路径加载。生命周期——每个版本独立路径、发布后不覆盖，版本选择记录只指向已验证文件，失败版本持久标记为 `BAD`。

发布包之外的制度边界也要记住：官方安全指南指出许多 DCL 形式（尤其从远端获取代码）可能违反 Google Play 政策并导致应用被暂停——“系统允许加载”推不出“商店允许发布”，是否合规按实际下载内容和分发方式单独审查。

**Q21: [learning] 如何避免加载未写完的动态库？**

用状态机把下载、验证、发布、启用分开：`STAGED`（临时文件已创建，加载线程不可选择）→ `VERIFIED`（签名清单、摘要、长度、ABI、ELF 元数据均通过）→ `PUBLISHED`（临时文件在同一文件系统内经原子 `rename` 切到唯一版本路径）→ `SELECTED`（小型选择清单经 `AtomicFile` 或等价文件事务更新）→ `LOADED`（当前进程已加载）。签名、哈希、ELF 或加载任一环节失败都把该版本标记 `BAD`。回滚只更新版本选择记录，不改写已发布文件。启动扫描只接受签名完整且状态为 `PUBLISHED` 的版本，未被引用的临时文件延迟清理。

`rename` 的边界容易高估：原子 `rename` 只保证运行中的观察者不会看到半次目录项切换，不自动保证掉电后目录更新已持久化（要求掉电恢复需同步父目录），也不包含选择清单更新。`File.renameTo()` 只返回布尔、无法说明失败原因，也没有“目标存在时失败”的规则。`Os.rename()` 提供 `ErrnoException` 但同样没有“不覆盖”保证——先 `require(!finalFile.exists())` 再 `rename` 是两步操作，若威胁模型包含不遵守锁的同 UID 写入者，需要用支持原子“不覆盖”语义的接口或等价协议。发布进程应持有跨进程锁、临时文件与目标文件在同一私有文件系统。恢复逻辑分别处理“文件未发布”“已发布但尚未选择”“选择记录已提交”三种状态，不能根据“现在能取得锁”推测上一次操作成功。

**Q22: [learning] 为什么“先 fchmod 设只读、再用已打开的 fd 写入”是可行的？**

利用了 Linux 文件权限的检查时机：`fchmod` 影响的是后续打开文件时的权限检查，不会撤销已经成功取得的写入权限。所以正确顺序是：用 `O_CREAT | O_EXCL | O_CLOEXEC` 创建唯一临时文件并拒绝跟随符号链接 → 保持写入 fd 打开、立即 `fchmod` 为仅所有者可读 → 经该 fd 流式写入并同步计算 SHA-256 → 校验通过后 `fsync`、原子 `rename` 到唯一版本路径。这样路径先变为只读，其他进程几乎拿不到可写窗口。摘要覆盖的就是写入 fd 的同一串字节，不必把整个库读入内存。诊断时可同时记录 mode bit 与 `File.canWrite()`——`0400` 代表“仅所有者可读”，但看到它不能断定平台检查一定通过，两者含义不同。

文件权限与目录权限要分开看：文件改成只读后，拥有可写父目录的进程仍可执行 `unlink` 或 `rename`——只读文件能阻止原地改写，却不能保证某个路径始终指向同一组字节。所以只读只是发布事务的一环，版本化路径、禁止覆盖、签名校验和版本选择记录必须配合使用。

**Q23: [learning] 只读检查通过后，独立 .so 还可能因为什么加载失败？**

按失败来源分七类处理，不能把所有 `UnsatisfiedLinkError` 归因到 Android 17 只读规则。ABI/ELF 类：不要直接取 `Build.SUPPORTED_ABIS[0]`——应用进程可能以 32 位或 64 位运行，设备支持列表第一项不一定对应当前进程。应核对 `Process.is64Bit()` 与 ELF `EI_CLASS`、ELF `e_machine` 与清单声明的 ABI、版本与 Build ID 一致。多 ABI 复用同一版本目录会让错误文件覆盖正确文件，目录应含固定格式的模块名、ABI 和不可变版本号（如 `files/native/arm64-v8a/feature/42/libfeature.so`）。依赖与命名空间类：`DT_NEEDED` 声明的每个依赖都要能在调用方 `ClassLoader` 对应的命名空间中解析，不能依赖未向应用公开的私有平台库，也不按猜测顺序手工逐个 `dlopen()`。发布前用 `readelf -d` 列出依赖并与随包库及公共库核对。16 KB 页类：独立 `.so` 检查 ELF `PT_LOAD` 段的 `p_align`。APK ZIP 对齐只影响从 APK 直接 `mmap` 未压缩库的路径，解压到私有目录后不再是条件——两者分别检查。

分类直接决定动作：消息含 `Attempt to load writable file` 且 `canWrite()` 为真，是发布流程故障，禁止重试同一路径。`wrong ELF class`/`bad ELF magic` 禁用该文件并选匹配当前进程 ABI 的版本。`cannot locate symbol` 回滚库与调用方的版本组合。依赖不可访问修正 `DT_NEEDED` 或随包依赖。签名/摘要失败发生在调用加载 API 之前，删除临时文件并告警。可选功能捕获 `UnsatisfiedLinkError` 后关闭该功能入口且不再调用对应 JNI 方法。启动必需库优先使用随 APK/AAB 发布的版本。诊断记录保留应用版本、targetSdk、进程位数、加载入口、`DT_NEEDED` 与 16 KB 检查结果、Build ID 和回退版本。上报时保留受控目录类型和清理后的相对路径，不发送原始外部路径。

**Q24: [learning] 新版本原生库加载失败后如何回滚？**

回滚是“版本选择记录”层面的操作，不是卸载：版本 B 失败后写入 `BAD` 记录，把选择切回最近一次确认可用的版本 A，同一进程不无限重试 B。重启后启动扫描只接受 `PUBLISHED` 且被选择的版本。多进程场景的核心约束是：只有一个发布者持有跨进程锁。读取者只加载 `PUBLISHED` 的不可变路径、不打开临时文件。缺少可靠跨进程引用计数时，至少保留 active（当前选择）与 last-known-good（最近确认可用）两个版本并延迟清理更早版本——否则会出现“主进程发布 B、远程服务仍加载 A、清理线程删了 A”的时序故障。文件锁只表示当前有没有进程占用它，不代表上一次发布已完成。进程被杀后内核释放锁，磁盘可能留下临时文件或“已发布、选择未更新”的中间状态，恢复要读签名清单与持久状态。

热切换做不到的原因是 Android 没有面向应用的可靠原生库卸载协议：库被某个 `ClassLoader` 加载后，JNI 注册、静态对象、线程、TLS 和函数指针都可能仍被引用。稳妥的启用时机是下次进程启动。需要即时切换时，把插件放入能够单独重启的隔离进程。不要在已执行过新版 JNI 代码的进程中强行换库。

## 第5节　第三方组件接入与归因

**Q25: [learning] 接入第三方 SDK 前如何核对实际引入的依赖和行为？**

SDK 接入的审查对象是“某项能力在某个发布变体中的完整执行路径”，不能只数 AAR。依赖图、合并 Manifest、APK/AAB 内容可分别揭示传递依赖、组件与权限、字节码和原生库。运行时责任还要检查初始化、线程、网络与数据处理。维护能力/供应商视图以明确责任和替换路径，维护发布制品视图以核对实际打包内容。

“平均接入多少 SDK”或“SDK 占代码多少”必须先说明统计口径与样本来源。按供应商、能力、Maven artifact、DEX 包名或安装体积统计会得到不同结果，单凭依赖声明数或包名前缀不能推断实际体积和运行时责任。Google Play 明确由应用开发者对第三方 SDK 是否导致政策违规负责，因此应按准备发布的构建变体建立依赖与制品清单。

**Q26: [learning] SDK 的 Provider 会早于 Application.onCreate 吗？**

会。Android 13 的 ActivityThread.handleBindApplication 在正常绑定应用时，先在主线程安装分配给该进程的 Provider，再调用 Application.onCreate。只从后者开始计时会漏掉 SDK 提前执行的工作。

App Startup 用一个 `InitializationProvider` 发现多个 initializer，并以 `dependencies()` 声明依赖顺序；它减少 Provider 数量、整理初始化依赖，但不会自动把 `Initializer.create()` 移出启动线程。可从 Manifest 移除非启动必需 initializer 的元数据，再通过 `AppInitializer.initializeComponent()` 延迟到实际需要时执行。手动初始化前应检查完整依赖图，避免其他自动 initializer 又间接触发该依赖。

用进程名和时间戳对齐 attachBaseContext、Provider.onCreate 与 Application.onCreate。独立进程的 Provider 要与它所在进程的 Application 比较。

**Q27: [learning] 如何测出第三方 SDK 的性能开销？**

归因先做受控对照：固定启动模式、设备和数据，只改变一个 SDK、版本或初始化策略。重复采样并保留分布、Trace、产物和编译条件。单 SDK A/B 用来估计边际成本，完整集成测试用于观察多个 SDK 之间的竞争与叠加。

栈中出现 SDK 类只能说明调用路径相关。更强的证据是 SDK 变更与回归可重复相关，Trace 显示耗时落在对应初始化或调用路径。Macrobenchmark 可重复驱动启动并采集 Trace；要比较 A/B，需固定目标应用、启动模式、设备和编译模式。显式使用 `CompilationMode.Partial(BaselineProfileMode.Require)` 可要求基线配置文件参与编译，但需满足 Macrobenchmark 文档列出的 ProfileInstaller 与构建条件。基线配置文件不会消除同步 I/O 或锁等待。

**Q28: [learning] 为什么同进程内没有可靠的“每 SDK PSS”？**

PSS 是进程级内存指标，会按共享页比例计入进程；它不提供同一进程内按 SDK 切分的所有权账本。Java heap dump 提供对象关系快照，heapprofd 可按 native 分配调用栈归集，`smaps` 展示进程的映射与页统计，但这些数据都不能仅凭包名或 `.so` 映射直接得出 SDK 的真实保留内存。宿主也可能持有 SDK 对象，SDK 分配也可能经过公共库或宿主封装。

可审计的做法是 A/B 内存实验：生成只相差一个 SDK 或一个版本的两个 release 产物，在相同设备档位、冷进程、账号数据和固定脚本下运行相同场景，在稳定点与峰值点重复采集 RSS/PSS、Java heap、native heap 和映射。Java 堆看 dominator 与 retained path 而不只按类名计数，native 堆用带 Build ID 的符号解析 heapprofd 分配栈，把加载映射、活跃分配、线程栈和图形缓冲分开解释，保存每轮原始数据与分布。SDK 独立进程时分别观测宿主和子进程，但仍要报告合计用户成本。平台边界：Android 17 引入的 App Memory Limits 只在部分设备启用、限制值由设备配置决定，不存在全设备统一阈值（已与官方文档核对）。嵌入宿主的 SDK 内存计入宿主进程，命中限制时 Android 17 的退出记录可能以 `REASON_OTHER` 出现并在描述中含 `MemoryLimiter:AnonSwap`——不要把更高版本新增的退出 reason 常量提前写进代码。

**Q29: [learning] Java 栈顶出现 SDK 类就能判定 Crash 属于 SDK 吗？**

不能。栈顶出现 SDK 类只是候选相关：可能是宿主传入非法参数、调用顺序错误、线程模型不符或回调状态被破坏。归因分三档递进：候选相关（堆栈或线程状态涉及 SDK）。实验相关（关闭 SDK、改变版本或调用路径后可稳定复现或消失）。供应商确认（供应商确认根因并提供可验证修复或规避方案）。ANR 同理不能只看是否出现 SDK 帧，要找到主线程正在等什么、锁或 Binder 的另一端是谁、后台线程是否持有资源。没有 Java/Native 崩溃栈的异常退出要结合 `ApplicationExitInfo`、系统日志、内存样本和前台状态分析，低内存杀进程、用户停止、系统更新不与 SDK crash 混成同一指标。

符号材料决定能否把混淆或剥离后的栈还原到源码。每个 release 应归档与产物匹配的 R8 `mapping.txt`，并保存对应 Build ID 的 native 符号；Android 官方文档明确 mapping 文件会在后续构建中被覆盖，Retrace 需要使用同次构建的 mapping。栈顶出现 SDK 类仍不能区分 SDK 缺陷与宿主传入的非法状态，应结合可复现的版本/开关对照和完整调用路径归因。供应商不能提供匹配符号时，记录为诊断能力缺口。

**Q30: [learning] SDK 的退出能力为什么要在接入时设计？**

因为禁用和替换的成本由接入方式决定：业务代码到处暴露供应商类型，替换和禁用就会变成大规模改造。应用应定义自己的领域接口（只表达业务能力的抽象），供应商 API 留在适配层，由适配层处理同意、初始化、状态和异常。可禁用的能力用开关阻止后续调用，并只在供应商支持时执行停止。开关的能力边界要写进协议：它不能从进程中卸载已加载的 DEX/`.so`，不能撤销静态初始化、未知监听器或已排队的任务——SDK 必须提供成对的注册/反注册和可重复调用的停止契约。边界本身还要被构建与源码两条线约束（Gradle 依赖图 + Kotlin 源模型检查）：只有适配层可依赖供应商 artifact，公共接口只暴露应用自有类型。规则从少量高信号开始，避免笼统禁包名误伤合法库。

远程开关适合阻止后续初始化、停止新请求或隐藏功能，但要满足：读取开关不依赖待禁用 SDK。冷启动早期即可得到安全默认值。禁用路径不触发无限重试或 crash loop。本地保留上次可信状态并设过期策略。隐私同意撤回能停止采集并处理待上传数据。最关键的时间边界：若 SDK 在进程创建时由 Provider 自动运行，远程开关的读取往往已经太晚——高风险 SDK 应改为显式初始化，或至少让 Provider 只做轻量登记、不执行耗时网络或磁盘操作。

**Q31: [learning] Android 17 新应用还能用 SDK Runtime 吗？**

不建议为新应用采用。Android 17（API 37）的 `SdkSandboxManager` API 已标记废弃，官方说明 SDK sandbox 不再受支持；AndroidX `privacysandbox-sdkruntime` 也已废弃且不再更新。API 仍可见不等于能力仍受支持，应按公开 API 契约选择其他 SDK 集成方式。

维护 Android 14–16 的既有接入时，先在目标系统和 SDK 版本上验证实际运行路径、加载失败处理与进程死亡恢复，再决定是否继续维护。SDK Runtime 的系统 API 描述其独立 UID 进程模型。AndroidX 兼容库文档也描述了 sandbox 或本地加载路径。版本组合和兼容行为应以对应设备及库版本实测，不能从 API 存在推断部署可用性。

## 第7节　描述符所有权

**Q32: [learning] unique_fd 的 get、release 和 reset 有何区别？**

`get()` 借出编号，`release()` 转交关闭责任，`reset()` 关闭旧描述符并接管新值。`unique_fd` 析构时只关闭自己仍持有的 fd。

服务把 `fd.get()` 放进异步队列后立刻返回，原对象析构就可能关掉它。工作线程稍后拿到相同的整数，可能读到完全不同的文件。独占交接用移动语义，双方都要独立关闭时先检查 `dup` 的结果，再分别托管。

复制描述符仍共享打开文件描述中的偏移和状态标志。需要独立读取位置时考虑 `pread`。实现见 `system/libbase/include/android-base/unique_fd.h`。
