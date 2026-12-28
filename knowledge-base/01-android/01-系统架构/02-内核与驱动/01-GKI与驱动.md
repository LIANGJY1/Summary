# 第 4 章　GKI与驱动

[上一章](../01-Android分层/03-端侧AI.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-驱动接入.md)

## 第1节　内核版本与构建识别

**Q1: [done] Android 内核、ACK 和 GKI 是什么，厂商如何适配设备？**

Android 内核以 Linux 为基础。ACK（Android Common Kernel）是 Google 维护的公共内核源码，GKI（Generic Kernel Image）是基于 ACK 构建的通用内核镜像。

1. **公共功能**。ACK 基于 Linux 长期支持分支加入 Android 特性。架构、内核分支和接口兼容的设备可复用同一 GKI。
2. **硬件差异**。厂商通过模块、设备树和产品配置适配芯片及外设。早期启动所需模块可随 vendor_boot 交付，其他模块可放在 vendor_dlkm。
3. **接口约束**。KMI（Kernel Module Interface）限定厂商模块可依赖的稳定内核接口，减少通用内核更新时重复适配的工作。兼容性仍需在目标设备验证。

依据：AOSP《Android Common Kernels》《Generic Kernel Image》。

**Q2: [learning] 如何确认 GKI 设备实际运行的内核版本与构建配置？**

先识别正在运行的内核，再查匹配的配置。同名公开分支不能替代设备最终配置。

1. **运行版本**：`adb shell uname -r` 读取内核发行字符串，`adb shell cat /proc/version` 补充构建信息。相同版本字符串仍可能对应不同提交。
2. **运行配置**：设备启用 CONFIG_IKCONFIG_PROC 且有读取权限时，可用 `adb shell zcat /proc/config.gz` 解压查看配置。
3. **节点不可用**：结合产品构建标识查对应内核提交、最终配置和模块清单，区分内建、模块化构建和未编入。

**Q3: [learning] Android 17 一定运行 Linux 6.18 内核吗？**

不一定。Android 平台版本和实际运行的 Linux 内核版本并非一一对应。

1. **平台支持范围**：AOSP《Android common kernels》兼容矩阵为 Android 17 列出了 android17-6.18，也包括 android16-6.12、android15-6.6 等较早分支。
2. **细分版本限制**：Android 17 QPR1 起不再支持 android12-5.10 和 android13-5.10。还要区分新出厂设备与既有设备升级的要求。
3. **设备事实**：兼容矩阵只列可选范围。判断设备具体运行哪个构建，还需核对运行版本和产品构建记录。

## 第2节　厂商接口与功能验证

**Q4: [learning] 稳定 KMI 能否保证升级 GKI 后沿用原厂商模块？**

在同一受支持的 KMI 分支和构建条件内，厂商模块仅依赖受保护接口时，通常可以沿用。跨分支或使用未受保护符号时没有这个保证。

1. **升级前**：逐项核对内核分支、KMI 代次、模块依赖的导出符号和构建约束。
2. **加载时**：确认刷入的实际模块和内核组合，检查日志中是否存在未解析符号、符号版本不符等加载错误。
3. **运行时**：模块加载成功仍可能遇到硬件初始化、固件和驱动行为差异，需要验证对应设备功能。

**Q5: [learning] 怎样确认 GKI 内核提供了某个 vendor hook？**

Vendor hook 是 ACK 基于 tracepoint 提供给厂商模块的扩展点。确认某个 hook 时，应查看设备对应的源码分支、构建配置和模块接口，不能只查 tracefs 事件列表。

核查步骤如下：

1. **找声明和调用**：在目标 ACK 分支的 `include/trace/hooks/` 查找 hook 声明，再检查内核中是否有相应调用。普通 hook 通常以 `android_vh_` 开头，受限 hook 以 `android_rvh_` 开头。
2. **查设备构建**：核对实际源码提交、配置、符号导出和 KMI 列表，确认厂商模块是否能使用该 hook。源码存在不等于设备已包含或模块已注册回调。
3. **确认运行行为**：结合目标设备允许使用的跟踪工具及厂商模块实现验证。Vendor hooks 基于 tracepoint，但不是一般 trace event，可能不导出到 tracefs，`available_events` 中找不到不能证明 hook 不存在。

**Q6: [learning] 内核配置已开启，为什么功能可能仍未运行？**

配置项启用只说明构建具备相应支持。要判断功能是否实际接管工作，还要验证运行条件。

1. **硬件和固件**：确认处理器能力、固件接口和设备树满足驱动要求。
2. **加载和开关**：检查模块是否已加载、是否绑定目标设备、启动参数或用户态开关是否关闭功能。
3. **实际行为**：例如构建支持 sched_ext 时，还需要加载并运行相应的调度器。仅看到 CONFIG_SCHED_CLASS_EXT 不能推断任务正在由它调度。

## 第3节　资源压力与处理器保护

**Q7: [learning] Linux PSI 的 some、full 和平均值如何解读？**

压力停顿信息（PSI，Pressure Stall Information）统计任务因 CPU、内存或 I/O 资源不足而停顿的时间，帮助判断资源争用对工作负载的影响。

`/proc/pressure/cpu`、`/proc/pressure/memory` 和 `/proc/pressure/io` 分别报告对应资源的压力。各字段含义如下：

1. **some**：至少部分任务因该资源停顿的时间比例。
2. **full**：所有非空闲任务同时因该资源停顿的时间比例。系统级 CPU full 无定义，Linux 5.13 起为兼容性报告为 0。
3. **平均值与累计值**：`avg10`、`avg60`、`avg300` 表示近期不同时长的平均压力百分比，`total` 是累计停顿微秒数。

内存 full 非零表示统计期间出现过全体非空闲任务同时受阻，不能仅凭非零判断压力严重。应结合数值大小、持续时间、业务延迟与其他指标分析。Android 中 lmkd 可利用 PSI 识别内存压力。

**Q8: [learning] ARM64 的 KASLR 保护什么，如何判断是否生效？**

内核地址空间布局随机化（KASLR，Kernel Address Space Layout Randomization）在启动时随机化内核等地址，增加攻击者预测内核代码位置的难度。它降低利用地址的可靠性，但不能修复漏洞或阻止所有信息泄露。

判断时结合内核配置 `CONFIG_RANDOMIZE_BASE`、启动链是否提供所需熵以及 `nokaslr` 等启动参数。设备树的 `kaslr-seed` 是提供熵的途径之一，具体方式取决于启动链。量产设备可能通过 `kptr_restrict` 隐藏内核符号地址，因此不能只凭地址显示为 0 判断 KASLR 关闭。

**Q9: [learning] ARM64 的 KPTI 做什么，为什么不能只凭 CPU 型号判断是否启用？**

内核页表隔离（KPTI，Kernel Page Table Isolation）隔离用户态和内核态的页表映射，以缓解适用处理器上的相关信息泄露风险。它可能增加进出内核路径的开销。

Linux 6.18 ARM64 内核参数文档说明，KPTI 默认在需要缓解的核心上启用，`kpti=0` 与 `kpti=1` 分别强制关闭和开启。设备实际状态还取决于所用内核版本、CPU 特性、配置和启动参数。核验时应查看设备对应内核的配置、`/proc/cmdline` 和该版本实现。

分析开销时应测量 Binder、文件 I/O 等实际内核往返负载，纯用户态计算不能代表这些路径。关闭缓解的对照实验只适用于隔离的测试设备，不应把实验配置当作量产状态。

**Q10: [learning] ARM64 的 Spectre 缓解针对什么，如何确认设备状态？**

Spectre 是利用推测执行和侧信道泄露信息的一类攻击。内核对不同变体采用不同缓解措施，具体路径取决于处理器、固件和内核实现。

1. **Spectre v1**：针对边界检查等可能被错误推测的位置，使用访问约束或屏障等局部缓解，不能假定一个措施覆盖所有攻击路径。
2. **Spectre v2 与 BHB**：针对间接分支预测和分支历史相关风险，ARM64 内核可能依据 CPU 特性选择固件调用、处理器专用回调或内核指令序列，不能假定所有设备都使用同一种方式。

检查 `/sys/devices/system/cpu/vulnerabilities/` 下对应状态，并结合设备实际内核配置和启动参数。PAC、BTI 等控制流保护与 Spectre 缓解各有作用，不能互相替代。

**Q11: [learning] ARM64 的控制流和内存防护有何区别？**

这些机制分别保护指针、控制流或内存访问，能否生效取决于硬件、内核配置、编译方式和运行时条件。

1. **PAC（Pointer Authentication Code）**：为指针提供认证，帮助检测特定的指针篡改。
2. **BTI（Branch Target Identification）**：限制间接分支可落到的位置。
3. **SCS（Shadow Call Stack）**：在影子调用栈中保护函数返回地址。
4. **KCFI（Kernel Control Flow Integrity）**：检查内核间接调用的目标类型，阻止不匹配的调用。
5. **MTE（Memory Tagging Extension）**：通过指针和内存标签检查，帮助发现部分非法内存访问。
6. **GCS（Guarded Control Stack）**：使用受保护的控制栈强化返回流程。Linux ARM64 文档规定，用户态按线程通过 `prctl` 设置。新线程继承创建线程的配置，执行 `exec()` 后关闭。CPU 与内核支持不等于应用线程已经启用。

排查时把芯片能力、内核配置、编译产物和进程启用状态分开。指令集支持某特性，不能证明崩溃进程已使用它。

## 第4节　早期启动日志

**Q12: [done] 为什么 Android 启动早期能看到 UART 日志，却无法使用 ADB？**

串口日志和 USB 调试依赖不同的启动条件，前者通常更早就绪。

1. **UART：**板级接口及早期控制台配置完成后，可以输出启动日志。
2. **USB ADB：**设备须配置 USB ADB 功能并启动 `adbd`，主机还须完成设备枚举和连接。
3. **排查选择：**需要观察 ADB 尚不可用时的日志，或设备只提供 UART 调试口时，可使用串口。
