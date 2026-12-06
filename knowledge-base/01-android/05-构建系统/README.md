# Android 构建系统

> 当前聚焦 AOSP/AAOS 平台构建体系，按“构建引擎与模块 → 产品配置与裁剪 → 特性开关 → 内核独立构建”组织（后续可扩展应用侧 Gradle/AGP 构建）。分区与系统镜像、OTA 升级归 [分区与镜像](../03-分区与镜像/README.md)；ELF 与动态链接器归 [原生层](../04-原生层/README.md)。

1. [Android Soong 模块构建](01-Soong与模块构建.md)（11 题）：Soong/Kati/Ninja 架构、`Android.bp` 语法、版本推导、C/C++ 与 Java/Android 模块配置、预编译导入、同步验证与 AutoFDO。
2. [Android 产品配置与裁剪](02-产品配置与裁剪.md)（18 题）：Product/Device/Board、`lunch` 链路、`inherit-product`、选包裁剪、分区与 `priv-app` 落点、构建变体、`adb root`、Cuttlefish 验证边界及 Launcher APK 构建全链路。
3. [aconfig 特性开关（构建期与运行期）](03-aconfig特性开关.md)（11 题）：声明字段、Soong 访问器生成与只读优化、release config、端到端链路、`aconfigd` 存储、`aflags` 与跨版本治理。
4. [内核与内核模块构建](04-内核与模块构建.md)（6 题）：内核版本对齐、`.config` 与 LLVM、ACK/Kleaf、`kernel.afdo`、外部 `.ko` 构建与加载排查。

共 4 册、46 题。
