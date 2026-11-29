# 附录 C 命令速查

按场景索引的命令行速查。主机侧工具路径见 README「源码与工具」；C.2 的镜像文件名相对产品输出目录（见 18.1 节的 `P` 定义）。C.4 与 C.5 列出设备 shell 内的命令，经 adb 执行时包上 `adb shell`，示例见第 18 章。C.3 为主机侧 fastboot 命令。C.6 的 Mini_Android 路径相对 `/home/liang/Project/MyProject`。

## C.1 构建产物检查

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `cat out/target/product/<device>/obj/PACKAGING/systemimage_intermediates/system_image_info.txt` | system 镜像的 AVB 配置、大小、文件系统类型 | 3.5.1 |
| `cat out/target/product/<device>/misc_info.txt` | super 大小、动态分区列表、槽数 | 2.4.5 |
| `grep -F '/CarService/CarService.apk' out/target/product/<device>/installed-files.txt` | 模块的安装路径与文件大小 | 11.1.8 |
| `cat out/target/product/<device>/vendor/etc/fstab.*` | 挂载源、挂载点、标志、加密选项 | 2.5 |
| `ls out/target/product/<device>/ramdisk/` | ramdisk 暂存目录内容 | 1.6.3 |

## C.2 镜像内容检查

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `file system.img super_empty.img vbmeta.img` | 第一道格式判别：原始 ext4、稀疏或其他 | 11.1.1 |
| `simg2img system.sparse.img system.raw.img` | 稀疏输入展开为原始；本产品 system.img 已是原始 ext4，无需转换 | 11.1.2 |
| `debugfs -R 'ls -l /' system.img` | 镜像根目录结构与 system/ 层 | 11.1.3 |
| `debugfs -R 'stat /init' system.img` | 根 /init 是指向 /system/bin/init 的符号链接 | 11.1.3 |
| `debugfs -R 'stat /system/bin/init' system.img` | 第二阶段 init ELF 的 inode、大小、权限 | 11.1.3 |
| `dumpe2fs -h system.img` | 超级块：块大小、块数、特性标志 | 11.1.4 |
| `lpdump super_empty.img` | 空 super 的布局定义，无数据区段 | 11.1.5 |
| `lpdump super.img` | super 元数据：分区表、区段、组 | 11.1.5 |
| `avbtool info_image --image vbmeta.img` | 顶层 vbmeta 的描述符、算法、回滚索引 | 11.1.6 |
| `avbtool info_image --image system.img` | 分区 footer 里的 hashtree 与 FEC 参数 | 11.1.6 |
| `unpack_bootimg --boot_img vendor_boot.img --out <tmpdir>` | 拆 vendor boot 头、vendor ramdisk、dtb；本产品无 boot.img | 11.1.7 |

## C.3 烧录

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `fastboot devices` | 目标处于 fastboot 模式且主机可达 | 11.5 |
| `fastboot getvar all` | 设备全部变量：槽数、分区大小、锁状态 | 5.2.6 |
| `fastboot getvar is-userspace` | yes=fastbootd，no=bootloader 侧 | 11.5 |
| `fastboot getvar current-slot` | fastboot 回报的当前槽 | 11.5 |
| `fastboot getvar partition-size:super` | super 容量（十六进制） | 11.5 |
| `fastboot getvar snapshot-update-status` | Virtual A/B 合并状态（none/merging/snapshotted） | 11.5 |
| `fastboot flash vendor_boot vendor_boot.img` | 刷 vendor_boot 到当前槽 | 5.3 |
| `fastboot flash super super_empty.img` | 用空模板初始化 super 元数据 | 5.4.3 |
| `fastboot reboot fastboot` | 进入 fastbootd（刷动态分区前必须） | 5.5.4 |
| `fastboot set_active a` | 设 A 为接下来优先启动的槽 | 5.6.5 |
| `fastboot --slot=all flash vendor_boot vendor_boot.img` | 按槽数展开，两槽都刷 | 5.6.5 |

## C.4 开机验证（设备侧）

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `cat /proc/self/mounts` | 当前挂载表：源、挂载点、文件系统、选项 | 11.2.1 |
| `cat /proc/<pid>/mountinfo` | 目标进程的挂载视图与挂载根（辨认 bind） | 11.2.1 |
| `ls -l /dev/block/by-name/` | 物理分区名→设备节点链接 | 11.2.2 |
| `ls -l /dev/block/mapper/` | 逻辑映射名→dm 节点 | 11.2.2 |
| `dmctl list devices -v` | 所有 device-mapper 设备与目标摘要 | 11.2.3 |
| `dmctl table <name>` | 某 dm 设备的映射表（linear/verity/snapshot） | 11.2.3 |
| `getprop ro.boot.veritymode` | 运行时完整性错误处理模式 | 11.2.5 |
| `getprop ro.crypto.state` | /data 加密状态 | 11.2.5 |
| `dmesg \| grep -iE 'initramfs\|virtio_blk\|ext4\|dm-\|verity\|GPT'` | 早期内核解包与挂载线索 | 11.3.1 |
| `getprop \| grep -F 'ro.boottime.init'` | init 各阶段耗时（纳秒） | 11.3.2 |
| `logcat -b events -d \| grep boot_progress` | 启动里程碑时间线（毫秒） | 11.3.2 |
| `getprop sys.boot_completed` | 框架完成开机标志 | 11.3.2 |
| `getprop ro.zygote` | zygote 变体（zygote64_32 等） | 7.4.1 |

## C.5 运行期验证（设备侧）

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `pm list packages -s -f` | 系统应用列表及路径 | 11.3.4 |
| `pm path <package>` | 当前生效的 APK 代码路径 | 11.3.4 |
| `dumpsys package <package> \| grep -E 'codePath=\|pkgFlags='` | 包的代码路径与系统标志 | 11.3.4 |
| `ls /data/app/` | 安装目录的 ~~随机== 结构 | 11.4.1 |
| `ls /data/data/` | CE 数据目录（/data/user/0 的绑定视图） | 10.1 |
| `ls -ldZ /data/user/0/<package> /data/user_de/0/<package>` | CE 与 DE 数据目录及 SELinux 标签 | 11.4.3 |
| `stat -c '%a %u %g %n' /data/user/0/<package>` | 数据目录权限 0700、属主为应用 UID | 11.4.3 |
| `am get-started-user-state 0` | 用户解锁状态（RUNNING_UNLOCKED） | 11.4.3 |
| `abx2xml /data/system/packages.xml - \| head -n 12` | 包记录文件：默认 ABX 二进制，只读解码 | 11.3.5 |
| `ls /storage/emulated/0/` | /storage 下的模拟存储视图 | 10.2.2 |

## C.6 Mini 对照（宿主机）

| 命令 | 证明什么 | 章节 |
| --- | --- | --- |
| `file Mini_Android/build/initramfs.cpio.gz` | 外层 gzip 压缩（file 不识别内层 cpio） | A.1 |
| `gzip -dc Mini_Android/build/initramfs.cpio.gz \| cpio -t` | 列出 initramfs 条目（newc 归档） | A.1 |
| `debugfs -R 'ls -l /' Mini_Android/build/system.img` | Mini system 镜像根布局（bin/init 在根） | A.6 |
| `grep -E '^CONFIG_DEVTMPFS' /home/liang/Project/AAOS13_kernel/common/.config` | 实验内核 DEVTMPFS=y、DEVTMPFS_MOUNT 未启用 | A.2 |
| `cat Mini_Android/system_root/etc/init.rc` | Mini 的 rc 文件（service + socket + oneshot） | A.4 |