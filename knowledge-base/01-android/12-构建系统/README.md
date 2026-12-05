# Android 构建系统

> 收录 6 册、71 道 Android/AAOS 构建题，覆盖产品配置、Soong 模块、可执行文件、内核构建、内核模块与 aconfig 特性开关。系统镜像、分区打包与 OTA 升级包已统一归并至 [Android 分区与镜像](../17-分区与镜像/README.md)；通用 Linux 内核构建归 `knowledge-base/02-os/05-Linux构建与启动/`，aconfig 运行期存储归 `10-平台服务/05-aconfig运行时.md`。

1. [01-产品配置.md](01-产品配置.md)：Android 产品配置与裁剪：lunch 目标、Product/Device 继承、PRODUCT_* 变量、分区安装归属、选包/落位/暂存三步机制、app 与 priv-app 落点、构建变体与调试能力、新增 AAOS 产品与裁剪（19 题）。
2. [02-Soong模块.md](02-Soong模块.md)：Soong 构建体系与 Android.bp：源码与预编译的 C/C++、Java 模块声明，依赖与分区安装，Make/Soong 语法对照，framework 改动验证，AutoFDO 优化接入（20 题）。
3. [03-可执行文件.md](03-可执行文件.md)：Android 可执行文件：静态/动态链接与 ELF 格式、动态链接器、产物形态辨析与无法运行排查（13 题）。链接与 ELF 的通用机制作为前置保留在本册，均落到 Android 语境。
4. [04-内核构建.md](04-内核构建.md)：内核构建与验证：内核版本、.config 与工具链匹配，模拟器与 Cuttlefish 验证，平台构建与内核构建的边界（7 题）。
5. [05-内核模块.md](05-内核模块.md)：内核模块：Android 外部模块构建与兼容、.ko 在设备上的加载条件与驱动修改验证（3 题）。
6. [06-aconfig.md](06-aconfig.md)：aconfig 特性开关：声明字段、Soong 接入、构建期代码生成模板、release config 与版本核对（9 题）。

**目录边界：**镜像辨析、打包刷写与 OTA 升级统一归 [Android 分区与镜像](../17-分区与镜像/README.md)；AutoFDO 的构建接入在 `02-Soong模块.md`（用户空间模块）与 `04-内核构建.md`（内核采样），内核与 GKI 的平台契约归 `11-原生层/`。各册示例以 Android 13/AAOS 源码为核对依据，模块名、路径和版本号按实际产品调整。
