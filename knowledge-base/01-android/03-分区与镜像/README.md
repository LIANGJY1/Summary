# Android 分区与镜像

> 统一收录 Android 分区、动态分区、系统镜像、引导镜像、AVB 校验、OverlayFS 调试覆盖层及刷写与 OTA / Virtual A/B 升级题目，共 5 册、83 题。按由底层到上层、由构建到升级的顺序组织，对齐《Android 分区与镜像》系列结构。通用 Linux 块设备、文件系统与 mkfs 归 [02-os](../../02-os/README.md)。

1. [分区布局](01-分区布局.md)（14 题）：Android 分区概念与分类、GPT/MBR、常见分区、`super` 动态分区、lpdump、设备节点与块设备映射链路、Treble 与分区配置、APEX。
2. [系统镜像](02-系统镜像.md)（15 题）：`ext4 system.img`、`debugfs` 离线解析、AVB 校验区、空挂载点、`target_files`、暂存目录、属性字典、构建排查与镜像刷入。
3. [引导与挂载](03-引导与挂载.md)（12 题）：`boot`/`vendor_boot`/`init_boot`/ramdisk、`bootconfig`、`system-as-root`、`fstab`、启动期动态分区映射与 APEX 激活回滚。
4. [AVB 与 remount](04-AVB与remount.md)（23 题）：信任根与信任链、AVB/`vbmeta`/回滚保护、`dm-verity`、Verified Boot 状态屏、`scratch`/`adb remount`/OverlayFS 与升级后 upper 生命周期。
5. [刷机与 OTA](05-刷机与OTA.md)（19 题）：线刷与 fastboot、差分升级包、payload 与 DeltaPerformer、`update_engine`、A/B 槽位状态机、Virtual A/B/COW/snapuserd 快照与合并、OTA 首启验证、recovery/BCB 与排障边界。

共 5 册、83 题。
