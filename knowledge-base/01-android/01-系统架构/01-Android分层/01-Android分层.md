# 第 1 章　Android分层

[本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-AVF.md)

## 第1节　分层与车载扩展

**Q1: [done] Android 五层架构各负责什么？**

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

1. **应用层：**业务与交互逻辑，例如应用自定义的 Activity、Compose 页面和随包交付的原生库。
2. **应用框架层：**供应用使用的 API（Application Programming Interface，应用程序接口），以及 ActivityTaskManager、WindowManager、PackageManager 等系统服务。API 客户端类通常运行在调用应用进程，服务端通常运行在 `system_server`。
3. **Android Runtime 与原生库：**ART（Android Runtime）执行和管理应用字节码；原生库提供通用平台能力，如 Bionic、Skia、SQLite 和 libbinder。原生服务也可有不同宿主。例如 SurfaceFlinger 在 surfaceflinger 进程，AudioFlinger 在 audioserver 进程。
4. **HAL（Hardware Abstraction Layer，硬件抽象层）：**定义硬件能力的接口并承接厂商实现，使上层能够通过约定接口访问设备能力。HAL 的进程和语言形态取决于接口与实现。
5. **Linux 内核：**提供进程调度、虚拟内存、文件系统、网络、Binder 驱动和设备驱动等内核机制。

**Q2: [done] AAOS 在 Android 架构中如何接入车辆能力？**

AAOS（Android Automotive OS，Android 车载操作系统）复用 Android 的平台架构，并增加车载服务 CarService 和车辆硬件抽象层 VHAL（Vehicle HAL）。应用通过车载服务访问车辆属性，VHAL 对接厂商的车辆实现。

1. **车载服务：**CarService 通常运行在独立进程中，提供车辆属性、电源、音频及用户管理能力，应用通过 Car API 经 Binder 访问。进程隔离可降低故障相互影响，但不能保证完全隔离。
2. **车辆硬件抽象层：**VHAL 把车速、挡位和空调等车辆能力表示为属性，向下对接厂商车辆系统。Android 13 的实现可使用 AIDL VHAL，也可兼容已有 HIDL VHAL；实际后端取决于设备配置。
3. **用户与显示：**设备可采用无头系统用户模式，让 user 0 承担系统服务，再由其他用户承载交互会话。用户并发和多屏能力取决于设备配置。
4. **整车边界：**座舱系统与车辆控制系统通过约定接口协作。具体的安全职责、隔离和故障处理取决于整车架构与安全设计，不能仅凭使用 AAOS 推断。

依据为 AOSP《Automotive Architecture》及 AAOS 13 的 CarService 与 VHAL 实现。

**Q3: [done] Android 请求一定要逐层穿过五层架构吗？**

不一定。调用路径取决于请求涉及的进程和接口。分析时要分别画出控制命令与数据的路径，并区分进程内调用、JNI（Java Native Interface）、IPC（Inter-Process Communication，进程间通信）、共享内存和系统调用。

1. **应用内文件操作：**应用调用 Java/Kotlin API 后，可能经 libcore、Bionic 和系统调用到达内核；它不必先经过 `system_server` 或 HAL。
2. **系统管理操作：**查询系统服务、启动组件或管理窗口时，应用侧 API 通常经 Binder 调用 `system_server` 中的服务。是否再访问 HAL 取决于具体操作。
3. **图形显示：**应用生成图形缓冲区并交给系统合成链路；SurfaceFlinger 收集可见图层，按设备能力使用 GPU（Graphics Processing Unit，图形处理器）客户端合成或委托 HWC（Hardware Composer，硬件合成器）。缓冲区传递和图层控制并不等同于逐层同步函数调用。
4. **相机与音频：**Binder 等 IPC 常承载配置和控制；图像、音频等大块数据可使用共享缓冲区、DMA（Direct Memory Access，直接内存访问）缓冲区、FMQ（Fast Message Queue，快速消息队列）等通路。控制面和数据面需要分别追踪。

JNI 仅适用于同一进程内的 Java/Native 互调，跨进程须经 Binder 等 IPC。共享内存可减少大块数据复制，但仍须处理缓冲区所有权、同步与生命周期。

依据：AOSP《Graphics architecture》《AIDL for HALs》。

## 第2节　接口边界与独立升级

**Q4: [done] AIDL、HIDL 与 Android 组件实现语言有何区别？**

Android 平台使用 Java、Kotlin、C、C++ 和 Rust 等语言实现不同组件。AIDL 与 HIDL 是接口描述语言，用于声明跨进程接口契约并生成绑定代码，不是与这些实现语言并列的组件语言。

1. **Java 与 Kotlin：**广泛用于 Framework、`system_server` 和应用。Kotlin 与 Java 可在 Android 工具链中互操作；Kotlin 不会替换 ART，也不意味着 Framework 已整体迁移。
2. **C 与 C++：**常用于 Native 库、系统服务、HAL 和工具。Linux 内核以 C 为主，也在受控范围引入 Rust；模块构建约束需按具体 `Android.bp` 配置核对。
3. **Rust：**用于部分平台组件，借用检查可在编译期阻止一类内存错误；`unsafe` 和 FFI（Foreign Function Interface，外部函数接口）边界仍需审查。引入 Rust 不代表既有 C/C++ 代码会整体重写。
4. **AIDL（Android Interface Definition Language，Android 接口定义语言）：**描述 IPC 接口，支持 Java、C++、NDK 和 Rust 等后端。具体后端是否适用，取决于模块和分区规则。
5. **HIDL（HAL Interface Definition Language，HAL 接口定义语言）：**用于较早建立的 HAL 接口体系，存量设备仍可能使用；新 HAL 按 AOSP 指引优先使用 Stable AIDL。

依据：AOSP《AIDL backends》《AIDL for HALs》《HAL overview》及 Android Kernel 文档。

**Q5: [done] Android 五层架构如何分工？**

指令集决定 CPU 能执行哪些机器指令，ABI 还规定参数传递、寄存器使用和数据布局。Android 根据进程支持的 ABI 加载原生库，同一份 DEX 通常可以跨架构运行。

1. **指令集**。ARM 常用加载和存储指令访问内存，x86 的部分运算指令可直接使用内存操作数。芯片性能和功耗还取决于微架构、工艺与负载。
2. **二进制兼容**。ARM 常见的 64 位与 32 位 ABI 为 arm64-v8a 和 armeabi-v7a，x86 对应 x86_64 和 x86。APK 按 lib/&lt;abi&gt;/ 存放原生库，进程不能直接混装 32 位和 64 位库。
3. **并发验证**。ARM 与 x86 的内存排序规则不同。在 x86 模拟器上未复现的并发错误仍可能出现在 ARM 真机。应使用语言规定的同步原语或原子操作保证可见性。

例如 arm64-v8a 进程加载原生库失败时，除主库外还要检查每个依赖库是否有兼容版本。即便设备支持 32 位应用，64 位进程也不能直接加载 32 位依赖。

依据为 Android NDK《Android ABIs》。

**Q6: [done] Android Treble 是什么？**

Project Treble 是 Android 8.0 引入的平台架构改造，通过分离 Android 框架与厂商硬件实现并约束双方接口，降低系统升级对厂商代码重新适配的依赖。目标框架仍兼容设备提供的接口时，可以在升级框架时复用已有厂商实现。

1. **分离交付**。system 承载通用框架，vendor 提供芯片相关服务和 HAL。产品还可用 product、odm、system_ext 分别组织产品配置、板级定制和紧耦合框架的扩展。
2. **约束依赖**。框架通过版本化接口访问厂商能力。厂商组件若依赖未经稳定化的框架内部接口，单独升级 system 仍可能破坏这些组件。
3. **验证兼容**。例如 AAOS 的 CarService 通过 VHAL 访问车辆属性。若目标框架需要现有 VHAL 无法提供的接口，仍要调整厂商实现或升级方案。

依据为 AOSP《Treble》《Vendor interface object》《Partitions overview》。
