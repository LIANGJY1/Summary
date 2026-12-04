# 第 11 章 init 第一阶段与逻辑分区挂载

如果开机卡在内核日志的这一行，设备便彻底止步于黑屏：

```text
init: Failed to mount required partitions early ...
Kernel panic - not syncing: Attempted to kill init!
```

或者更隐蔽：系统明明正常跑起来了，某天在车机上打开某个应用，内核日志突然爆出 `device-mapper: verity: data block corrupted`，紧接着整机直接重启——这是运行期触发了 `dm-verity` 完整性校验失败。

这两类故障都指向开机链路的第二棒：**`init` 第一阶段**。第 10 章结尾，Bootloader 把内核与 ramdisk 放进内存并跳转内核；内核完成底层初始化后，会直接拉起用户态的第一个进程 `/init`（PID 1）。但此刻它面对的是一个经典的“先有鸡还是先有蛋”死循环：

- 根目录只是内存中一棵空荡荡的目录树，里面只有 `/init` 和一份 906 字节的属性文件；
- `system` 分区尚未挂载——完整版 `/system/bin/init`、所有 `.rc` 文件和系统服务都还读不到；
- `/dev` 下连块设备节点都没有——`init` 甚至没有打开 `super` 分区的入口。

本章完整拆解第一阶段 `init` 如何从零打破这个死循环：搭建最小运行环境、用 `dm-linear` 映射 `super` 逻辑分区、用 `dm-verity` 续接 AVB 信任链、挂载 `system` 并切根，最终通过 `execv` 把 PID 1 的控制权平滑交接给 `system` 里的完整版 `init`。

---

## 11.1 三阶段接力：为什么同一个 PID 1 要两次 `execv` 换血

Android 13 的 `init` 进程并非一气呵成，而是被拆成**三个阶段、两个独立二进制**，全程沿用同一个 PID 1：

| 阶段 | 执行文件 | 核心职责 | 交棒方式 |
| --- | --- | --- | --- |
| **第一阶段** | ramdisk 中的 `/init`（`init_first_stage`） | 挂伪文件系统、建刚需设备节点、映射 `super` 逻辑分区、建 `dm-verity`、挂 `system` 并切根 | `execv("/system/bin/init", {"init", "selinux_setup"})` |
| **SELinux 阶段** | `system` 中的 `/system/bin/init`（`init_second_stage`） | 补挂分区、加载 SELinux 策略、恢复关键文件标签、启用 enforcing | `execv("/system/bin/init", {"init", "second_stage"})` |
| **第二阶段** | 同一个 `/system/bin/init` | 属性服务、解析 `.rc`、编排触发链、常驻 epoll 主循环监管进程 | 常驻运行，不再切换 |

```mermaid
flowchart LR
    K["Linux 内核<br/>do_populate_rootfs() 解包 cpio"] --> S1["阶段 1: /init (init_first_stage)<br/>挂 /dev /proc /sys -> dm-linear -> dm-verity<br/>-> 挂 system 并 SwitchRoot -> 释放 ramdisk"]
    S1 -- "execv (换程序不换 PID 1)" --> S2["阶段 2: /system/bin/init selinux_setup<br/>加载 SELinux 策略 -> restorecon -> enforcing"]
    S2 -- "execv (完成 kernel->init 域转换)" --> S3["阶段 3: /system/bin/init second_stage<br/>属性服务 -> 解析 .rc -> 触发链 -> epoll 主循环"]
```

为什么如此大费周章地拆成两个二进制、两次 `execv`？背后是两条硬性工程约束：

1. **最小启动环境与完整能力的分离**：第一阶段必须塞进 `init_boot` 的 ramdisk 里，在 `system` 尚未挂载时独立运行，因此必须静态链接或依赖极少、体积最小化；完整版 `init` 功能庞杂，理应放在 `system` 分区里统一维护与升级。
2. **SELinux 域转换必须跨 `exec` 发生**：策略文件本身位于 `system`/`vendor` 分区中，只能等第一阶段切根后加载；而加载完策略后，PID 1 必须通过第二次 `execv` 才能从临时的 `kernel` 域正式切换进 `init` 域（详见第 12 章）。

第 4 章讲过，`execv` 只替换进程的代码与地址空间，**不改变 PID**。所以尽管程序换了两次、安全域换了一次，整个过程中它始终是内核认可的 PID 1。

---

## 11.2 从内核到 `/init`：内存里的 initramfs

Bootloader 把 ramdisk 放进内存后，内核通过 `do_populate_rootfs()`（`K:init/initramfs.c:671-693`）完成解包：

```c
char *err = unpack_to_rootfs(__initramfs_start, __initramfs_size);
...
err = unpack_to_rootfs((char *)initrd_start, initrd_end - initrd_start);
```

内核先解包编译进内核镜像的内置 initramfs，再把 Bootloader 传入的外部 ramdisk（`initrd_start` 指向的 **cpio 归档**）解包到内存根文件系统（rootfs/tmpfs）中，还原出 `/init` 与各个空挂载点目录。

紧接着，内核的 PID 1 线程 `kernel_init()`（`K:init/main.c:1503-1541`）在释放 `__init` 内存并完成底层初始化后，执行默认值为 `"/init"` 的 `ramdisk_execute_command`：

```c
if (ramdisk_execute_command) {
    ret = run_init_process(ramdisk_execute_command);
    if (!ret)
        return 0;
    pr_err("Failed to execute %s (error %d)\n", ramdisk_execute_command, ret);
}
```

关键结论：**initramfs 不是磁盘分区，而是解包到内存 tmpfs 里的 cpio 归档**。正因如此，第一阶段 `init` 得以在不挂载任何磁盘分区的前提下直接运行。

---

## 11.3 搭建最小运行环境：为何 Android 刻意不用 `devtmpfs`

第一阶段 `init` 入口（`system/core/init/first_stage_init.cpp:229-294`）做的第一批动作，是清空环境变量、重置 `umask(0)`，并挂载一组不依赖磁盘分区的伪文件系统：

| 挂载点 | 类型 | 关键选项与设计意图 |
| --- | --- | --- |
| `/dev` | `tmpfs` | `MS_NOSUID, mode=0755`；存放设备节点与 `/dev/pts`、`/dev/socket`、`/dev/dm-user` |
| `/proc` | `proc` | `hidepid=2, gid=AID_READPROC`；隐藏其他进程 `/proc/<pid>`，`chmod 0440` 保护 `/proc/cmdline` 与 `/proc/bootconfig` |
| `/sys` | `sysfs` | 暴露内核设备模型，供扫描块设备与监听 uevent |
| `/sys/fs/selinux` | `selinuxfs` | SELinux 控制接口，留给第 12 章写入策略 |
| `/mnt` | `tmpfs` | `MS_NOEXEC\|MS_NOSUID\|MS_NODEV`；为 `/mnt/vendor`、`/mnt/product` 与 `vold` 提供暂存挂载点 |
| `/second_stage_resources` | `tmpfs` | 跨切根暂存区，保存 ramdisk 里的 `/system/etc/ramdisk/build.prop` 供第二阶段读取后卸载 |
| `/dev/selinux` | 目录 | 存放 Mainline APEX 提供的 SELinux 策略片段 |

### 为什么刻意不用 `devtmpfs`？

通用 Linux 发行版通常启用 `CONFIG_DEVTMPFS_MOUNT`（`K:drivers/base/devtmpfs.c:34`），让内核在驱动注册设备时自动往 `/dev` 塞入设备节点。**Android 内核刻意关闭了它**，改由第一阶段挂一个空 `tmpfs`，再按细粒度规则手工或通过 `ueventd` 创建节点。原因在于安全边界：Android 需要为每一个设备节点精确配置属主、权限与 SELinux 上下文标签（规则定义在 `ueventd.rc` 中），内核自动创建的粗粒度节点无法满足这种强制访问控制要求。

但此刻常驻的 `ueventd` 还没启动，日志和随机数又立刻要用到设备节点，因此第一阶段采取“**先手工建刚需，其余交给事件扫描与 `ueventd`**”的两步策略：

1. **手工 `mknod` 刚需字符设备**（`system/core/init/first_stage_init.cpp:257-268`）：
   ```cpp
   CHECKCALL(mknod("/dev/kmsg", S_IFCHR | 0600, makedev(1, 11)));
   CHECKCALL(mknod("/dev/random", S_IFCHR | 0666, makedev(1, 8)));
   CHECKCALL(mknod("/dev/urandom", S_IFCHR | 0666, makedev(1, 9)));
   CHECKCALL(mknod("/dev/ptmx", S_IFCHR | 0666, makedev(5, 2)));
   CHECKCALL(mknod("/dev/null", S_IFCHR | 0666, makedev(1, 3)));
   ```
   `CHECKCALL` 宏不会在单次失败时立即退出，而是先收集到 `errors` 向量中；直到 `/dev/kmsg` 就绪、调用 `InitKernelLogging(argv)` 接通内核日志后，再统一检查 `errors`（非空则逐条打印并 `LOG(FATAL)`）并输出 `init first stage started!`——至此 `init` 才真正具备向内核日志喊话的能力。
2. **加载早期内核模块并生成块设备链接**：调用 `LoadKernelModules()` 从 ramdisk 的 `/lib/modules` 加载存储控制器等早期 `.ko` 驱动（`first_stage_init.cpp:322-335`，支持通过 `bootconfig` 的 `androidboot.load_modules_parallel = "true"` 并行加载）；随后扫描 `/sys` 触发设备事件，为引导设备上的物理分区创建 `/dev/block/by-name/<分区名>`，并为后续创建的 device-mapper 设备建立 `/dev/block/mapper/<逻辑分区名>`（`system/core/init/devices.cpp:390-485`，注意 dm 设备需等 `change` uevent 到来才具备完整分区名与 uuid 信息）。进入第二阶段 `early-init` 后，常驻 `ueventd` 接管全部设备的冷启动补齐与热插拔。

---

## 11.4 动态分区与完整性校验：`dm-linear` + `dm-verity` 双层叠栈

设备节点就绪后，第一阶段要解决两个核心问题：**逻辑分区在哪里？**（`dm-linear`）以及**读出来的内容有没有被篡改？**（`dm-verity`）。第 1 章介绍过的 Linux device-mapper 叠层架构在这里完整落地：

```mermaid
flowchart TB
    FS["ext4 文件系统挂载为 /system (只读)"]
    DMV["上层: dm-verity 设备 (/dev/block/dm-N)<br/>按 4 KiB 块随读随验 + 可选 FEC 纠错"]
    DML["下层: dm-linear 设备 (/dev/block/mapper/system)<br/>按 super 的 liblp extent 表做线性扇区映射"]
    SUP["物理块设备: /dev/block/by-name/super"]
    VBM["AVB 信任链: vbmeta + androidboot.veritymode"]

    FS -- "读取数据块" --> DMV
    VBM -. "提供根哈希 / 盐 / 哈希树偏移 / 容错策略" .-> DMV
    DMV -- "通过校验则交付 ext4<br/>失败则 restart / EIO / logging" --> DML
    DML -- "扇区偏移映射" --> SUP
```

### 下层：`dm-linear` 映射 `super` 逻辑分区

`fs_mgr` 通过 `CreateLogicalPartitions()`（`system/core/fs_mgr/fs_mgr_dm_linear.cpp:139-165`）读取当前槽位在 `super` 分区头部的 liblp 元数据，跳过零长度或带 `LP_PARTITION_ATTR_DISABLED` 标志的分区，将其余逻辑分区的 extent 列表构造为 `dm-linear` 映射表（内核注册于 `K:drivers/md/dm-linear.c:234`），通过 ioctl 创建 `/dev/block/dm-N`。uevent 回调随即生成 `/dev/block/mapper/system`、`/dev/block/mapper/vendor` 等符号链接。

### 上层：`dm-verity` 续接 AVB 信任链

逻辑块设备出现后，如果 fstab 条目带有 `avb=vbmeta` 标志，第一阶段进入三步建表流程：

1. **Android 侧补验 `vbmeta`**：调用 `AvbHandle::LoadAndVerifyVbmeta()`（`system/core/fs_mgr/libfs_avb/fs_avb.cpp:185-220`），按分区名与槽后缀读取 `/dev/block/by-name/vbmeta_<slot>` 并递归加载 Chain Partition，提取目标分区的 hashtree 描述符。若刷入了 `fastboot --disable-verity`（顶层置位 `HASHTREE_DISABLED`），此处返回 `kHashtreeDisabled` 并跳过 `dm-verity` 直接挂载。
2. **构造 `dm-verity` 表**：`ConstructVerityTable()`（`system/core/fs_mgr/libfs_avb/avb_util.cpp:41-89`）读取 Bootloader 传入的 `androidboot.veritymode`（缺省为 `enforcing`），将其映射为内核参数，并填入根哈希、盐、哈希树偏移、FEC 纠错参数，同时默认启用 `IgnoreZeroBlocks`（全零块跳过校验以提速）及可选的 `CHECK_AT_MOST_ONCE`：

   | `androidboot.veritymode` | 内核 `dm-verity` 模式 | 读到损坏块时的行为 |
   | --- | --- | --- |
   | `enforcing`（默认） | `restart_on_corruption` | 立即触发系统重启 |
   | `panicking` | `panic_on_corruption` | 直接触发 kernel panic |
   | `logging` | `ignore_corruption` | 仅记录内核告警日志，继续返回数据 |
   | `eio` | 默认（无额外标志） | 向上层返回 `-EIO` 读错误 |

3. **创建校验设备并偷梁换柱**：`HashtreeDmVeritySetup()`（`system/core/fs_mgr/libfs_avb/avb_util.cpp:91-117`）把表变成内核中的校验设备，并悄然替换挂载源：
   ```cpp
   table.set_readonly(true);
   android::dm::DeviceMapper& dm = android::dm::DeviceMapper::Instance();
   if (!dm.CreateDevice(device_name, table, &dev_path, timeout)) {
       LERROR << "Couldn't create verity device!";
       return false;
   }
   // Marks the underlying block device as read-only.
   SetBlockDeviceReadOnly(fstab_entry->blk_device);
   // Updates fstab_rec->blk_device to verity device name.
   fstab_entry->blk_device = dev_path;
   ```
   这里有两重保险：`SetBlockDeviceReadOnly()` 把底层逻辑设备也锁死为只读，防止任何进程绕过 `dm-verity` 直写底层块；随后将 `fstab_entry->blk_device` 改写为新生成的 `dm-verity` 设备路径，使后续 `mount()` 系统调用打开的直接就是校验后的虚拟设备。

此后每当 ext4 读取数据块，内核 `dm-verity` 目标都会在 `verity_map` 中挂上完成回调 `verity_end_io`（`K:drivers/md/dm-verity-target.c:699-701`），数据从下层 `dm-linear` 返回后提交工作队列执行 `verity_work` → `verity_verify_io`（`K:drivers/md/dm-verity-target.c:574-579`）：

```c
static void verity_work(struct work_struct *w)
{
    struct dm_verity_io *io = container_of(w, struct dm_verity_io, work);
    verity_finish_io(io, errno_to_blk_status(verity_verify_io(io)));
}
```

顺着哈希树逐级核对直至可信根哈希，校验通过才把数据交付给文件系统；一旦失败即按 `veritymode` 触发重启、panic 或返回 `-EIO`。

---

## 11.5 解剖 `fstab.ranchu`、切根与 `execv` 交棒

所有底层块设备就绪后，`DoFirstStageMount()` 依据 ramdisk / `vendor_boot` 中的 fstab 挂载带 `first_stage_mount` 标志的分区。以下是真实产物 `$ANDROID_PRODUCT_OUT/vendor/etc/fstab.ranchu` 的完整内容：

```text
# Android fstab file.
#<dev>  <mnt_point> <type>  <mnt_flags options> <fs_mgr_flags>
system   /system     ext4    ro,barrier=1     wait,logical,avb=vbmeta,first_stage_mount
vendor   /vendor     ext4    ro,barrier=1     wait,logical,first_stage_mount
product  /product    ext4    ro,barrier=1     wait,logical,first_stage_mount
system_ext  /system_ext  ext4   ro,barrier=1   wait,logical,first_stage_mount
/dev/block/vdc   /data     ext4      noatime,nosuid,nodev,nomblk_io_submit,errors=panic   wait,check,quota,fileencryption=aes-256-xts:aes-256-cts,reservedsize=128M,fsverity,keydirectory=/metadata/vold/metadata_encryption,latemount
/dev/block/pci/pci0000:00/0000:00/0000:00:06.0/by-name/metadata    /metadata    ext4    noatime,nosuid,nodev    wait,formattable,first_stage_mount
/devices/*/block/vdf auto   auto      defaults    voldmanaged=sdcard:auto
dev/block/zram0 none swap  defaults zramsize=75%
```

聚焦 `system` 行，四个关键 `<fs_mgr_flags>` 缺一不可：
- `logical`：声明它位于 `super` 内，需经 `dm-linear` 映射；漏写会导致 `fs_mgr` 去找不存在的物理 `system` 分区而直接失败。
- `avb=vbmeta`：指定从 `vbmeta` 提取哈希树参数建立 `dm-verity`；user 构建中漏写会破坏信任链。
- `first_stage_mount`：必须在第一阶段挂好，否则后续找不到 `/system/bin/init`；`/metadata` 同样带此标志，是因为第 13 章解密 `/data` 前必须先读到 `/metadata` 里的加密密钥。
- `wait`：uevent 是异步的，漏写 `wait` 会在设备节点尚未出现时直接报错退出。

（`/data`、`metadata`、`vold` 与 `zram` 行的详细解析留待第 13 章展开。）

### `SwitchRoot` 切根与释放旧 ramdisk

挂载 `system` 时，`FirstStageMount::TrySwitchSystemAsRoot()`（`system/core/init/first_stage_mount.cpp:492-522`）严格按三步收尾：

1. **预加载公钥（`PreloadAvbKeys()`）**：在切根前把 ramdisk 里的 AVB 公钥提前读进内存，因为切根后 ramdisk 很快就会被释放。
2. **挂载 `system` 并切根（`SwitchRoot("/system")`）**：第 6 章打包时已将根目录骨架并入 `system` 镜像（system-as-root）。切根后，`system` 成为新的 `/` 根目录，`/system/bin/init` 正式可见。
3. **释放旧内存根（`FreeRamdisk()`）**：回到 `first_stage_init.cpp:389-412`，`init` 比对新旧根目录的 `st_dev` 设备号；确认已经切换到新根后，调用 `FreeRamdisk()` 递归清理并释放旧 initramfs 占用的内存页。

### 最后一跃：`execv` 切换到 SELinux 阶段

第一阶段末尾代码极其凝练（`system/core/init/first_stage_init.cpp:414-425`）：

```cpp
setenv(kEnvFirstStageStartedAt, std::to_string(start_time.time_since_epoch().count()).c_str(), 1);

const char* path = "/system/bin/init";
const char* args[] = {path, "selinux_setup", nullptr};
auto fd = open("/dev/kmsg", O_WRONLY | O_CLOEXEC);
dup2(fd, STDOUT_FILENO);
dup2(fd, STDERR_FILENO);
close(fd);
execv(path, const_cast<char**>(args));
```

三件小事却很讲究：
- 用环境变量把第一阶段启动时间戳传递下去，供第 12 章统计 `ro.boottime.init`；
- 将标准输出/错误重定向到 `/dev/kmsg`（原 fd 带 `O_CLOEXEC` 并显式关闭，但 `dup2` 后的 1/2 号描述符跨 `execv` 保留），确保第二阶段早期日志全部进入内核日志；
- 执行 `execv("/system/bin/init", {"init", "selinux_setup"})`——PID 1 的程序映像正式换血，进入第 12 章的 SELinux 阶段。

---

## 11.6 实战排查与避坑指南

### 场景 1：开机卡死并报 `Failed to mount required partitions early`

- **现象**：串口日志在 `init first stage started!` 之后不久即触发 `LOG(FATAL)` 与 kernel panic。
- **常见根因**：
  1. 存储驱动 `.ko` 未打进 `vendor_boot` ramdisk 的 `/lib/modules`，导致 `/dev/block/by-name/super` 根本没出现；
  2. `fstab` 中某分区漏写 `logical` 或 `wait`，或者 `bootconfig` 里的 `androidboot.boot_devices` 与实际设备总线名不匹配，导致 `by-name` 链接未生成；
  3. `super` 元数据损坏或槽位不匹配，未能映射出 `system_<slot>`。
- **排查命令**：
  - 串口日志重点搜索 `LoadKernelModules`、`CreateLogicalPartitions`、`Failed to mount`；
  - 主机侧用 `lpdump` 核对 `super.img` 内的逻辑分区名与槽位：
    ```bash
    $ANDROID_HOST_OUT/bin/lpdump $ANDROID_PRODUCT_OUT/super.img
    ```

### 场景 2：运行期读取系统文件突然报 `EIO` 或整机重启

- **现象**：系统正常运行中访问 `/system` 或 `/vendor` 下某个文件，突然应用崩溃报 I/O 错误，或者整机直接重启；内核日志出现 `device-mapper: verity: ...: data block ... is corrupted`。
- **根因**：闪存位翻转超出了 FEC 纠错能力，或分区数据在离线状态下被异常篡改，被内核 `dm-verity` 实时拦截并按 `veritymode` 执行了 `restart_on_corruption` 或返回 `-EIO`。
- **排查命令**：
  ```bash
  adb shell dmesg | grep -i verity
  adb shell getprop ro.boot.veritymode
  adb shell su 0 dmctl list devices
  adb shell su 0 dmctl table system-verity
  ```
  `dmctl table` 输出中可直接看到 `verity` 目标的根哈希、数据块数、哈希树偏移以及生效的错误策略（如 `restart_on_corruption`）。

### 场景 3：开发调试时 `adb remount` 失败或提示分区只读

- **现象**：在 userdebug 设备上想 `adb push` 替换 `/system` 里的某个 `.so` 或 `.apk`，执行 `adb remount` 报错 `dm_verity is enabled` 或 `Read-only file system`。
- **根因**：`dm-verity` 不仅自身只读，还在 `HashtreeDmVeritySetup()` 中调用 `SetBlockDeviceReadOnly()` 把底层逻辑设备也锁成只读。
- **解法**：
  ```bash
  adb root
  adb disable-verity    # 置位 vbmeta 的 HASHTREE_DISABLED 标志
  adb reboot
  adb root && adb remount   # 挂载 overlayfs，允许在只读分区之上覆写调试文件
  ```

---

## 本章核心要点

- **三阶段接力**：`init` 拆为第一阶段（ramdisk `/init`）、SELinux 阶段与第二阶段（`/system/bin/init`），通过两次 `execv` 换程序不换 PID 1。
- **最小环境**：内核将 ramdisk cpio 解包到内存 initramfs；第一阶段挂 `/dev`、`/proc`、`/sys`、`/sys/fs/selinux` 等伪文件系统，Android 刻意不用 `devtmpfs` 以保证设备节点权限与 SELinux 标签可控。
- **双层 device-mapper 栈**：先通过 `dm-linear` 解析 `super` 的 liblp 元数据暴露逻辑分区，再通过 `AvbHandle` 与 `ConstructVerityTable` 在其上叠加 `dm-verity` 实现按块随读随验。
- **切根与交棒**：按 fstab 挂载 `first_stage_mount` 分区，预加载 AVB 公钥后执行 `SwitchRoot("/system")` 并释放旧 ramdisk，最后 `execv("/system/bin/init", {"init", "selinux_setup"})` 交棒给第 12 章。

---

[← 上一章：第 10 章 Bootloader 引导与验签](10-Bootloader引导与验签.md) | [返回总目录](../README.md) | [下一章：第 12 章 init 第二阶段与 SELinux 触发链 →](12-init第二阶段与SELinux触发链.md)
