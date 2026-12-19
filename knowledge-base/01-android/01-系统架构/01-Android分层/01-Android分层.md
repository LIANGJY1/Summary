# 平台分层与演进

> 聚焦 Android 与 AAOS 整机职责分层、跨层进程边界，以及 Treble、Mainline、16 KB 页与 VNDK 等平台演进机制。Binder 见 [Binder](../06-Binder/README.md)，系统服务宿主见 [SystemServer](../../03-系统服务/01-SystemServer/01-SystemServer.md)，硬件抽象见 [HAL](../03-HAL/01-HAL.md)，AAOS 专题深挖见 [AAOS 集成](../../07-AAOS/README.md)。

## 第一章 平台分层与跨层边界

**Q1: [learning] Linux 内核本身能构成完整的 Android 或桌面 Linux 系统吗？**

不能。Linux 内核提供进程、内存、调度、文件系统和驱动等底层机制；用户可交互的系统还需要 init、运行库、守护进程、服务、命令行工具或图形环境等用户空间组件。

1. **Android：**除内核外，还需要 init、Bionic、系统服务、ART、Framework 和应用等组件。
2. **桌面 Linux：**除内核外，还需要用户空间运行库、init/system manager、shell、命令行工具，以及按需提供的图形环境。
3. **命令边界：**`ls` 通常是用户空间可执行程序；`cd` 通常由 shell 内建。启动内核不会自动提供这些程序或 shell 环境。

因此“Linux”在日常语境中可能指内核，也可能指由内核与用户空间组件组成的完整系统；讨论架构时要说清所指范围。

**Q2: [done] Android 的五层架构分别承担什么职责，每一层都有哪些典型组件？**

Android 的五层是按组件职责组织的架构视图，不是五个进程，也不意味着请求必须逐层经过。典型分层从上到下如下：

```mermaid
flowchart TB
    Apps["应用：业务代码与系统应用"]
    Framework["应用框架：SDK 客户端与 system server"]
    Native["原生库与 ART：运行时、Bionic、Skia、媒体与原生服务"]
    HAL["HAL：Stable AIDL、存量 HIDL 与厂商实现"]
    Kernel["Linux 内核：调度、内存、Binder、网络与驱动"]

    Apps -->|"SDK 调用 / Binder"| Framework
    Framework -->|"JNI / Native Binder"| Native
    Framework -->|"Stable AIDL / HIDL"| HAL
    Native -->|"系统调用 / ioctl / mmap"| Kernel
    HAL -->|"系统调用 / 驱动接口"| Kernel
```

1. **应用层：**应用组件和业务代码，如 Activity、View/Compose、应用线程与应用自带的 Native 库。
2. **应用框架层：**供应用使用的 API（Application Programming Interface，应用程序接口），以及 ActivityTaskManager、WindowManager、PackageManager 等系统服务。API 客户端类通常运行在调用应用进程，服务端通常运行在 `system_server`。
3. **Android Runtime 与原生库：**Android Runtime（ART）执行和管理应用字节码；原生库提供通用平台能力，如 Bionic、Skia、SQLite 和 libbinder。SurfaceFlinger、AudioFlinger 等原生服务通常以独立进程运行。
4. **HAL（Hardware Abstraction Layer，硬件抽象层）：**定义硬件能力的接口并承接厂商实现，使上层能够通过约定接口访问设备能力。HAL 的进程和语言形态取决于接口与实现。
5. **Linux 内核：**提供进程调度、虚拟内存、文件系统、网络、Binder 驱动和设备驱动等内核机制。

**Q3: [learning] AAOS 在标准 Android 五层架构上增加了哪些核心层与边界？**

AAOS（Android Automotive OS，Android 车载操作系统）复用 Android 的平台架构，并增加车载服务 CarService 和车辆硬件抽象层 VHAL（Vehicle HAL）。应用通过车载服务访问车辆属性，VHAL 对接厂商的车辆实现。

1. **车载服务：**CarService 通常运行在独立进程中，提供车辆属性、电源、音频及用户管理等能力。应用通过 Car API 经 Binder 访问相应服务。进程隔离降低故障相互影响，但不能保证故障完全隔离。
2. **车辆硬件抽象层：**VHAL 把车速、挡位和空调等车辆能力表示为属性，向下对接厂商车辆系统。Android 13 的实现可使用 AIDL VHAL，也可兼容已有 HIDL VHAL；实际后端取决于设备配置。
3. **用户与显示：**设备可采用无头系统用户模式，让 user 0 承担系统服务，再由其他用户承载交互会话。用户并发和多屏能力取决于设备配置。
4. **整车边界：**座舱系统与车辆控制系统通过约定接口协作。具体的安全职责、隔离和故障处理取决于整车架构与安全设计，不能仅凭使用 AAOS 推断。

依据：AOSP《Automotive Architecture》；AAOS 13 `CarService` 与 VHAL 架构惯例。

**Q4: [learning] Android 架构层与 Linux 进程是什么关系，一个应用进程里通常有哪些组件？**

架构层描述职责，进程描述隔离和资源所有权，因此两者是多对多关系。普通应用进程通常同时包含应用代码、Framework 客户端类、ART 和应用所需的原生库。

1. **应用代码：**应用的 DEX（Dalvik Executable）字节码、业务线程，以及 APK（Android application package，Android 应用程序包）携带并加载的 `.so`。
2. **Framework 客户端类：**Activity、View 和系统服务客户端等类由系统运行时环境提供，并在应用进程中执行。构建时的 `android.jar` 是编译期 API stub，不是设备运行时实现。
3. **ART：**为应用提供运行时环境、垃圾回收和线程管理，并可使用解释、JIT（Just-In-Time，即时编译）或 AOT（Ahead-Of-Time，提前编译）等方式执行字节码。
4. **原生依赖：**Bionic、图形或数据库等系统库，以及应用自身的 Native 库，按进程需要映射到该地址空间。

反过来，不同组件的进程形态并不统一：`system_server` 可同时运行大量 Java 服务和 JNI 代码。SurfaceFlinger 通常是独立 Native 进程。HAL 可运行在独立服务进程，也可能采用同进程实现。判断崩溃、权限和性能归属时，要分别问组件属于什么职责层、运行在哪个进程、调用经过什么边界。

**Q5: [learning] 一次 Android 请求会按五层顺序传递吗，不同请求实际经过哪些边界？**

不会。五层不是固定调用管线；请求只穿过实际参与的进程和接口。分析时要分别画出控制命令与数据的路径，并区分进程内调用、JNI、IPC（Inter-Process Communication，进程间通信）、共享内存和系统调用。

1. **应用内文件操作：**应用调用 Java/Kotlin API 后，可能经 libcore、Bionic 和系统调用到达内核；它不必先经过 `system_server` 或 HAL。
2. **系统管理操作：**查询系统服务、启动组件或管理窗口时，应用侧 API 通常经 Binder 调用 `system_server` 中的服务。是否再访问 HAL 取决于具体操作。
3. **图形显示：**应用生成图形缓冲区并交给系统合成链路；SurfaceFlinger 收集可见图层，按设备能力使用 GPU（Graphics Processing Unit，图形处理器）客户端合成或委托 HWC（Hardware Composer，硬件合成器）。缓冲区传递和图层控制并不等同于逐层同步函数调用。
4. **相机与音频：**Binder 等 IPC 常承载配置和控制；图像、音频等大块数据可使用共享缓冲区、DMA（Direct Memory Access，直接内存访问）缓冲区、FMQ（Fast Message Queue，快速消息队列）等通路。控制面和数据面需要分别追踪。

JNI 只适合同一进程内的 Java/native 互调，不能跨越进程边界。跨进程则需要 Binder 等 IPC；共享内存减少大块数据复制，但仍须处理缓冲区所有权、同步和生命周期。

依据：AOSP《Graphics architecture》《AIDL for HALs》。

## 第二章 Treble 与平台演进

**Q6: [done] Android Treble 是什么？**

Treble（Project Treble）是 Android 8.0 引入的架构改造：把 Android 框架与芯片厂商的硬件实现拆开，中间用稳定接口隔离，让框架能独立于厂商硬件代码升级。

1. **要解决的问题：**Treble 之前，框架代码、芯片 HAL、厂商预装应用都打包在同一个 `system` 分区，彼此耦合。每逢 Android 大版本升级，都要等芯片厂商（SoC，System on Chip，片上系统）重新适配整套硬件代码，周期数月甚至一年，大量设备因此升不了级。
2. **解法——按接口边界切分区：**把“谁维护、跟谁升级”不同的部分拆到不同分区：

    - `system` → 通用 Android 框架，与芯片无关，可随 Android 版本独立升级
    - `vendor` → HAL 实现（音频/相机/车机 VHAL，Vehicle HAL）与芯片相关服务，芯片厂商提供
    - `product` → 机型/产品定制与预装应用，OEM（Original Equipment Manufacturer，整机厂）提供
    - `odm` → 方案商板级硬件定制（Android 10 起从 vendor 独立）
    - `system_ext` → 紧耦合 system 私有接口的厂商扩展，随 system 升级

3. **关键机制：**vendor 通过稳定的版本化接口向框架承诺兼容，框架只按接口调用、不管 vendor 内部实现。于是升级 system（框架）不必动 vendor（硬件），芯片厂商无需每次重新适配。
4. **车机实例：**AAOS（Android Automotive OS）13 中 `CarService.apk` 在 `system/priv-app/`（框架侧），与 CAN（Controller Area Network，控制器局域网）总线交互的 VHAL 在 `vendor`，两者跨分区走稳定接口通信。

依据：《Android 分区与镜像》第 1 章 1.3 节；AOSP《Treble》《Vendor interface object》。

**Q7: [learning] Treble 怎样降低 Framework 与 vendor 的升级耦合，GSI 能证明什么？**

Treble 通过 system/vendor 分区边界和版本化接口约束双方依赖。VINTF（Vendor Interface，厂商接口）汇总设备提供的接口与 Framework 所需接口，兼容性矩阵和 manifest 用于检查双方声明是否匹配。

1. **接口声明：**device manifest 描述设备侧提供的 HAL；framework compatibility matrix 描述 Framework 所需能力。声明匹配是 OTA 兼容判断的一部分。
2. **接口形式：**新 HAL 优先使用 Stable AIDL（Android Interface Definition Language，Android 接口定义语言）；存量 HIDL（HAL Interface Definition Language，HAL 接口定义语言）仍可能存在。接口稳定性和可用后端受所在分区规则约束。
3. **GSI 验证：**GSI（Generic System Image，通用系统映像）提供通用 AOSP system 镜像，可在 Treble 设备上检验通用 Framework 与设备 vendor 接口的协作。它能发现一部分集成问题，但单独刷入 GSI 不证明产品满足全部 CTS（Compatibility Test Suite，兼容性测试套件）/VTS（Vendor Test Suite，厂商测试套件）、认证、厂商扩展或性能要求。

完整兼容性结论还需结合 VINTF 检查、CTS/VTS 和产品自身测试。

依据：AOSP《Vendor interface object》《Generic system images》《AIDL for HALs》。

**Q8: [learning] 16 KB 页大小、Mainline 模块化和 VNDK 弃用分别改变了什么？**

这三项变化作用于不同的兼容边界，三者不能互相替代：

1. **16 KB 页大小：**Android 15 起，AOSP 支持使用 16 KB 页的设备。应用只要直接或通过 SDK（Software Development Kit，软件开发工具包）间接依赖 NDK（Native Development Kit，原生开发套件）库，就应检查并按要求重建、测试 Native 库及 APK 对齐。Google Play 要求面向 Android 15（API 35）及以上的应用支持 64 位设备上的 16 KB 页；自 2027 年 2 月 1 日起，不支持 16 KB 页的应用更新不能发布。该分发要求不表示所有 Android 设备都使用 16 KB 页。
2. **Mainline：**部分系统组件以可更新模块分发，可独立于整机系统镜像更新。同一平台版本的设备可能因此运行不同模块版本；诊断模块行为时应记录设备构建信息和相关模块版本。
3. **VNDK（Vendor Native Development Kit，厂商原生开发套件）弃用：**从 Android 15 起弃用该套件。为 Android 15 构建的 vendor/product 分区不再使用 VNDK 版本属性；原 VNDK 库改为按 vendor-available 库安装到 vendor 或 product 镜像。既有较旧 vendor 镜像仍可能依赖旧 VNDK。弃用 VNDK 不等于取消 linker namespace 或所有 system/vendor 隔离规则。

版本依据：Android Developers《Support 16 KB page sizes》；AOSP《VNDK overview》《Mainline》。

**Q9: [learning] 为什么不能只看 Android 版本号判断设备上的运行时行为？**

Android 版本号只描述平台基线，应用兼容行为、可更新模块、vendor/HAL 实现和内核都可能独立变化。复现和归因时，应记录与问题相关的实际版本，而不是只写“Android 17”。

1. **平台构建：**记录 build fingerprint、SDK/API level 和构建类型，以确定 Framework 基线。
2. **应用兼容设置：**记录应用 `targetSdkVersion` 和适用的兼容性变更状态，因为部分新行为按目标版本启用。
3. **Mainline 模块：**对依赖模块的行为，记录相关模块版本；平台版本号不能替代模块版本。
4. **vendor 与 HAL：**检查设备实际 VINTF manifest、HAL 接口版本和厂商实现；相同 Framework 版本不保证底层实现一致。
5. **内核：**记录内核 release、GKI（Generic Kernel Image，通用内核映像）/KMI（Kernel Module Interface，内核模块接口）信息及厂商扩展，确认实际调度和驱动实现。

只采集与故障假设相关的维度。完整记录用于复现和缩小差异来源，不能单凭版本字段证明某一项就是根因。

**Q10: [learning] Android 平台主要使用哪些实现语言，AIDL 和 HIDL 又是什么？**

Android 平台使用 Java、Kotlin、C、C++ 和 Rust 等语言实现不同组件。AIDL 与 HIDL 是接口描述语言，用于声明跨进程接口契约并生成绑定代码，不是与这些实现语言并列的组件语言。

1. **Java 与 Kotlin：**广泛用于 Framework、`system_server` 和应用。Kotlin 与 Java 可在 Android 工具链中互操作；Kotlin 不会替换 ART，也不意味着 Framework 已整体迁移。
2. **C 与 C++：**常用于 Native 库、系统服务、HAL 和工具。Linux 内核以 C 为主，也在受控范围引入 Rust；模块构建约束需按具体 `Android.bp` 配置核对。
3. **Rust：**用于部分平台组件，借用检查可在编译期阻止一类内存错误；`unsafe` 和 FFI（Foreign Function Interface，外部函数接口）边界仍需审查。引入 Rust 不代表既有 C/C++ 代码会整体重写。
4. **AIDL：**描述 IPC 接口，支持 Java、C++、NDK 和 Rust 等后端。具体后端是否适用，取决于模块和分区规则。
5. **HIDL：**用于较早建立的 HAL 接口体系，存量设备仍可能使用；新 HAL 按 AOSP 指引优先使用 Stable AIDL。

不要从语言名称推断层级、隔离方式或安全性。应同时说明实现语言、进程位置和接口契约。

依据：AOSP《AIDL backends》《AIDL for HALs》《HAL overview》及 Android Kernel 文档。

**Q11: [learning] Android 处理器架构与 ABI 是什么？ARM 与 x86 有何本质区别？**

Android 用 **ABI（Application Binary Interface，应用二进制接口）** 描述目标设备的 CPU 指令集架构与二进制调用约定，决定 APK 中哪个目录的 `.so` 原生库与 AOT（Ahead-of-Time，提前编译）机器码能在该设备运行。记住核心分界：**ARM 是手机/车机等移动真机主流，x86 是桌面 PC 与模拟器主流**。

两类架构名称来源与本质差异：

1. **ARM（Advanced RISC Machine，进阶精简指令集机器）**：基于 **RISC（Reduced Instruction Set Computer，精简指令集计算机）**，指令短小定长、Load/Store 架构、低功耗高能效，几乎覆盖所有 Android 手机与车机真机（如高通骁龙 8155/8295）。
2. **x86（源自 Intel 8086 处理器系列，因 80286/80386/80486 均以 86 结尾得名）**：基于 **CISC（Complex Instruction Set Computer，复杂指令集计算机）**，指令变长、单条指令可直接操作内存，高性能高功耗，主要用于 Intel/AMD 电脑与 Android 桌面模拟器。

| 对比维度 | ARM（arm64-v8a / armeabi-v7a） | x86（x86_64 / x86） |
| --- | --- | --- |
| 指令集流派 | RISC（精简、定长指令、功耗低） | CISC（复杂、变长指令、单核强） |
| 内存序模型 | 弱内存序（重排多，并发须显式加内存屏障） | 强内存序 TSO（Total Store Order，重排少） |
| 64 位 ABI | `arm64-v8a`（对应 AArch64 / ARMv8-A 64 位，量产主流） | `x86_64`（又称 AMD64，主流 PC 模拟器） |
| 32 位 ABI | `armeabi-v7a`（ARM Embedded ABI + ARMv7-A，淘汰中） | `x86`（旧 32 位模拟器） |

Android 开发中与架构/ABI 强相关的 3 条工程事实：

1. **Java/Kotlin 跨架构而 .so 强绑定 ABI**：Java/Kotlin 编译为平台无关的 DEX（Dalvik Executable）字节码，由设备端 ART（Android Runtime）翻译执行 → 一套 DEX 跨 ARM 与 x86 通用。C/C++ 编译的 `.so` 是面向特定 CPU 的原生机器码 → 必须按 ABI 放进 `lib/<abi>/`（x86 模拟器跑 ARM `.so` 只能靠二进制转译层，性能与稳定性均打折）。
2. **模拟器正常、真机崩溃的内存序陷阱**：x86 的 TSO 强内存序容易掩盖并发或 Native 代码中缺失原子屏障的缺陷 → 同一代码移到弱内存序的 ARM64 真机后才暴露数据竞争与崩溃。
3. **64 位演进与混跑约束**：现代 Android 与应用商店全面要求 64 位支持，部分 ARMv9 新芯片已移除 32 位硬件核心。同一进程只能加载同一种 ABI 的 `.so`（32 位与 64 位不可混装），否则加载即抛 UnsatisfiedLinkError。
