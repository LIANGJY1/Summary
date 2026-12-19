# Linux 构建与启动

按「配置内核 → 识别构建产物 → 启动和排查」阅读。

1. [内核配置](01-内核配置.md)（7 题）。Kconfig、配置文件、olddefconfig、virtio 磁盘启动配置、构建依赖、Kbuild 外部模块与 SYSGEN 系统生成。
2. [镜像与产物](02-镜像与产物.md)（10 题）。通用镜像与归档、ISO 与 mkfs.ext4、core dump 与内核构建产物（Android 分区与镜像题已归入 `01-android/02-构建与启动/03-分区与镜像/`）。
3. [Linux 启动](03-Linux启动.md)（14 题）。initramfs 制作与检查、早期控制台、分区挂载和 QEMU 启动排查。

构建与启动专题回答如何准备镜像并启动系统。驱动匹配、设备访问和中断处理见 [Linux 内核与驱动](../06-Linux内核/README.md)。
