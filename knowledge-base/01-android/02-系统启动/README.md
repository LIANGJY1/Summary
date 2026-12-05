# Android 系统启动

> 按启动阶段和问题主题组织，共 6 篇、121 题。引导镜像、动态分区挂载、fstab、AVB/dm-verity 与 A/B 恢复已统一归并至 [Android 分区与镜像](../03-分区与镜像/README.md)。各题的平台版本与证据范围以题内说明为准。

- [01-启动链与引导.md](01-启动链与引导.md)（8 题）：启动总览、静态存储结构的 init 激活、Boot ROM、Bootloader、启动模式与 VINTF 兼容性校验。
- [02-init启动.md](02-init启动.md)（19 题）：内核到 init、分阶段初始化、SELinux 与启动服务。
- [03-init配置.md](03-init配置.md)（21 题）：init.rc、属性、服务声明、事件触发、服务恢复与 vendor init。
- [04-Zygote与进程.md](04-Zygote与进程.md)（22 题）：Zygote 创建、预加载、进程派生、USAP、多进程与特殊进程。
- [05-系统服务与桌面.md](05-系统服务与桌面.md)（29 题）：systemReady、HOME、开机动画、用户广播及车机启动接入。
- [06-启动诊断与度量.md](06-启动诊断与度量.md)（22 题）：启动日志、重启与挂载故障、启动阶段度量及分析工具。
