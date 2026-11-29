# 第 11 章 init 第一阶段：先让系统分区可读

> **本章回答**：内核启动后，一个只有几个文件的内存目录，怎样变成挂好 system、可以运行完整系统的根目录？
>
> **需要的基础**：读过第 2 章（挂载）、第 3 章（块设备、super 与逻辑分区、device-mapper）、第 4 章（进程与 init）、第 10 章（bootloader 交给内核什么）。不需要读过内核或 init 源码。
>
> **怎么读**：11.1–11.8 是主线，不碰源码，建议按顺序读完；11.11 起是“深入”，首读可以跳过。

第 10 章结尾，bootloader 把内核和 ramdisk 放进内存，跳转内核。第 4 章讲过，内核会直接启动第一个用户态进程 `/init`。但此刻存在以下限制：

- 根目录是内存中一棵很小的目录树，只有 `/init` 和一个属性文件（第 10 章查看过实际内容）。
- system 分区还没挂载——`/system/bin/init`、所有 rc 文件、所有系统服务都还读不到。
- 块设备节点还没有——连“去哪里读 system”的入口都不存在。

第一阶段 init 的任务就是解决这一依赖矛盾：**在最小的环境里，把系统分区变得可读，然后通过 execv 切换到装在 system 里的完整 init。**

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`，内核引文以 `K:` 标记。

## 11.1 三阶段总览

Android 13 的 init 启动分三个阶段，沿用同一个 PID 1：

| 阶段 | 执行文件 | 做什么 | 切换方式 |
| --- | --- | --- | --- |
| 第一阶段 | ramdisk 里的 `/init`（`init_first_stage`） | 基础挂载、设备节点、映射逻辑分区、建 dm-verity、挂 system | 执行 `/system/bin/init selinux_setup` |
| SELinux 阶段 | system 里的 `/system/bin/init`（`init_second_stage`） | 加载 SELinux 策略、准备文件标签 | 执行 `/system/bin/init second_stage` |
| 第二阶段 | 同一个 `/system/bin/init` | 属性、rc、触发链、epoll 主循环 | 不再切换，作为 PID 1 常驻 |

两个要点：

- **执行文件换了，进程没换。** 两次切换都是 `execv`——第 4 章讲过，exec 保留 PID，只替换进程执行的程序。所以从头到尾都是 PID 1。
- **为什么拆成两个二进制？** 第一阶段必须在 ramdisk 里（system 还没挂），只能带最小依赖；完整 init 功能多、体积大，装在 system 里。SELinux 阶段夹在中间，因为加载策略本身需要读 system 里的策略文件，而策略生效又必须赶在大多数服务启动之前。

SELinux 阶段和第二阶段的细节在第 12 章。本章走完第一阶段。

## 11.2 从内核到 init：解包 ramdisk

先补上内核这一侧的最后一环。第 10 章说 bootloader 把 ramdisk 放到内存，内核怎样用它？

ramdisk 是一个 **cpio 归档**——一种把目录树打包成单个字节流的归档格式，作用类似读者熟悉的 zip，但更简单，Linux 内核原生支持解包。内核启动早期把这段内存里的归档解包到一棵内存文件系统（**initramfs**，initial RAM filesystem）里，得到 `/init` 和那些空目录，然后执行它。

于是第 4 章的链条接上了：内核 `kernel_init` 解包 initramfs，执行 `/init`，第一阶段 init 开始运行。此时根目录就是这棵内存树，`/system` 还只是一个空目录占位。

内核侧的解包与执行路径在 11.11 节深入。

## 11.3 基础挂载：建立初始挂载环境

第一阶段 init 做的第一批动作，是挂几个不依赖任何磁盘分区的文件系统（第 2 章讲过这类文件系统由内核直接提供）：

| 挂载点 | 文件系统 | 用途 |
| --- | --- | --- |
| `/dev` | tmpfs（内存文件系统） | 存放设备节点 |
| `/proc` | procfs | 查看内核与进程信息的接口（第 4 章用过 `/proc/self/status`） |
| `/sys` | sysfs | 查看内核设备模型的接口 |
| `/dev/pts` | devpts | 伪终端 |
| `/mnt`、`/metadata` 等 | tmpfs 或占位 | 后续挂载点 |

为什么先挂 `/dev`？因为接下来要访问块设备，而**设备节点**（device node）是用户态访问设备的入口——它是文件系统里的一个特殊文件，读写它等于读写对应的设备。第 3 章在开发机上见过的 `/dev/block/...` 就是设备节点。没有 `/dev`，init 连 super 分区都打不开。

注意一个 Android 的选择：通用 Linux 常用 devtmpfs 让内核自动在 `/dev` 里生成设备节点，Android 不用它，而是自己挂一个空 tmpfs，再手工创建需要的节点、由 ueventd 补齐其余。原因与权限控制有关，11.12 节深入。

## 11.4 设备节点：块设备的入口

`/dev` 挂好了，但里面是空的。init 需要两类节点：

1. **手工创建的关键节点。** 第一阶段 init 直接创建 `/dev/block/by-name/super` 等少量节点——它知道这些设备的主次设备号，不依赖任何外部信息。有了 super 的节点，才能读 super 里的元数据。
2. **ueventd 补齐其余节点。** 内核每发现一个设备，会发出一条 **uevent**（内核设备事件）。**ueventd** 是 init 的一个子进程（第 4 章的 service 机制），专门监听这些事件，按规则文件创建节点、设置属主和权限、建立 `/dev/block/by-name/` 下的符号链接。

`by-name` 链接值得记住：它把分区名映射到实际设备路径。fstab 里写 `system` 分区，fs_mgr 就是通过 `/dev/block/by-name/system`（或 super 映射出的逻辑分区路径）找到设备的。第 18 章的验证手册会在设备上看到这些链接。

ueventd 的规则与处理流程在 11.14 节深入。

## 11.5 映射逻辑分区

第 3 章讲过：Android 13 的 system、vendor、product 等不是独立物理分区，而是 super 分区里的**逻辑分区**，靠 device-mapper 的 **dm-linear** 目标把 super 的一段连续扇区映射成一个虚拟块设备。

第一阶段 init 读 super 的元数据（几何信息 + 分区表），为每个逻辑分区建立 dm-linear 映射。映射完成后，`/dev/block/mapper/system` 这样的设备节点出现，读它等于读 super 里对应的那段扇区。

这一步必须在挂载之前：没有映射，就没有 system 的设备入口。映射的实现与 super 元数据解析在 11.15 节深入。

## 11.6 dm-verity：随读随验

system 的设备入口有了，但第 7、10 章的信任链还差最后一环：**运行时校验**。

bootloader 验过 vbmeta 签名，拿到了 system 哈希树的可信根哈希。但 system 有几个 GB，不可能启动时全读一遍再比对。dm-verity 的方案是：

- 把根哈希和哈希树参数交给内核，建立一个 **dm-verity** 设备——它叠在 system 的逻辑分区之上。
- 之后每次读 system 的某个块，内核顺着哈希树验证这个块；树根用可信根哈希校验。
- 读到坏块时按策略处理：重启、返回 I/O 错误或仅记录。

这样校验成本摊到每次读操作上，启动不必等待全盘扫描。第 3 章的 device-mapper 分层在这里落地：dm-linear 管“扇区在哪”，dm-verity 管“内容对不对”。

建立 dm-verity 前，init 还要做 **Android 侧验签**：bootloader 只验了顶层 vbmeta 和它直接描述的分区；链式分区（chain partition）的 vbmeta 在各自分区的 footer 里，由 init 这边的 fs_mgr/libavb 补验。验签与建表的全流程在 11.16 节深入。

## 11.7 挂载 system 与切换根

dm-verity 设备就绪，第一阶段 init 按 **fstab**（文件系统表，描述“哪个设备挂到哪里、用什么选项”）挂载启动必需的分区。fstab 本身在 ramdisk 或 vendor_boot 里，第一阶段就能读到。

system 的挂载有个特殊之处——**system-as-root**：system 镜像的内容直接作为根目录的内容，而不是挂在 `/system` 子目录下。第 6 章打包时见过这个合并：system 镜像里就带着 `system/` 这一层目录。挂载后，`/system/bin/init` 可读了。

接着是**切换根**（switch root）：把根目录从内存里的 initramfs 换成刚挂好的 system，释放旧根占的内存。切换后，`/` 就是 system 分区的内容，`/init` 这个路径不再存在——但这不影响，第一阶段 init 即将执行新程序。

fstab 各行与切换根实现在 11.17 节深入。

## 11.8 execv 切换：同一个 PID，换一个程序

第一阶段的最后一步：

```text
execv("/system/bin/init", {"init", "selinux_setup", ...})
```

第 4 章讲过 exec 的语义：进程还是那个进程（PID 1 不变），执行的程序换成 system 里的完整 init，参数 `selinux_setup` 告诉它先做 SELinux 准备。

为什么不在第一阶段直接加载 SELinux 策略？因为策略文件在 system 里，第一阶段挂好 system 才有条件读；而策略加载又涉及文件标签、域转换等完整 init 才有的能力。拆成两个二进制、用 execv 切换，是“最小启动环境”与“完整功能”之间的折中。

切换之后进入 SELinux 阶段与第二阶段——第 12 章的主题。

## 11.9 本章小结

- 第一阶段 init 在内存根里工作，目标是让 system 可读。
- 内核解包 cpio 归档成 initramfs，执行 `/init`。
- 先挂 `/dev`、`/proc`、`/sys` 等内存文件系统；Android 不用 devtmpfs，设备节点手工加 ueventd 补齐。
- 读 super 元数据，dm-linear 映射出逻辑分区。
- Android 侧补验链式 vbmeta，用可信根哈希建 dm-verity，随读随验。
- 按 fstab 挂载，system-as-root 直接作根；切换根后 execv 切换到第二阶段二进制。
- 全程 PID 1 不变，换的是执行的程序。

## 11.10 读完应能回答

- 三阶段各用什么执行文件、各做什么？（11.1 节）
- 内核怎样把 ramdisk 变成 `/init`？（11.2 节）
- 为什么先挂 `/dev`？Android 为什么不用 devtmpfs？（11.3、11.4 节）
- 逻辑分区映射和 dm-verity 分别解决什么问题？（11.5、11.6 节）
- system-as-root 是什么意思？切换根改变了什么？（11.7 节）
- 两次 execv 切换为什么 PID 不变？（11.1、11.8 节）

## 11.11 深入：内核解包 initramfs 与启动 init

> 进入源码，首读可跳过。主线 11.2 节讲内核解包 ramdisk；本节看三阶段总览的原始表述、内核侧解包与执行路径。

三阶段沿用同一个 PID，执行文件在第一次交接时切换，SELinux 域在第二次交接时转换。

1. **第一阶段**从内存中的 `/init`（构建模块 `init_first_stage`）启动。它准备基础挂载和块设备，挂好启动所需分区，再执行 `/system/bin/init selinux_setup`。
2. **SELinux 阶段**使用 system 镜像中的 `/system/bin/init`（构建模块 `init_second_stage`）。它加载策略、准备文件标签和 enforcing 模式，再执行 `/system/bin/init second_stage`。这次执行由已加载的策略触发 `kernel` 域到 `init` 域的转换。
3. **第二阶段**初始化属性和 rc，进入 epoll 主循环。它在循环中执行排队的启动动作并处理进程退出等事件，作为 PID 1 持续运行。

两个构建模块的定义见 `system/core/init/Android.bp` 第 252、316 行。两次 `execv` 的源码分别在 11.18 节与第 12 章。

内核把 ramdisk 解包成最初的根文件系统，随后在这棵目录树中找到 Android 的第一个用户态程序。完整的内核路径见下方内核引文。

1. 内核 `kernel_init` 执行 `ramdisk_execute_command`，默认 `"/init"`。
2. 内核把 initramfs 的 cpio 归档解包到内存中的 rootfs，得到 `/init`。
3. 通用 ramdisk 由 bootloader 从 boot 或 init_boot 读取并放到内存，引导镜像布局见第 7 章。

观察目标：内核启动时第一个用户态程序从哪来。

```c
static int __ref kernel_init(void *unused)
{
	int ret;

	/*
	 * Wait until kthreadd is all set-up.
	 */
	wait_for_completion(&kthreadd_done);

	kernel_init_freeable();
	/* need to finish all async __init code before freeing the memory */
	async_synchronize_full();
	kprobe_free_init_mem();
	ftrace_free_init_mem();
	kgdb_free_init_mem();
	exit_boot_config();
	free_initmem();
	mark_readonly();

	/*
	 * Kernel mappings are now finalized - update the userspace page-table
	 * to finalize PTI.
	 */
	pti_finalize();

	system_state = SYSTEM_RUNNING;
	numa_default_policy();

	rcu_end_inkernel_boot();

	do_sysctl_args();

	if (ramdisk_execute_command) {
		ret = run_init_process(ramdisk_execute_command);
		if (!ret)
			return 0;
		pr_err("Failed to execute %s (error %d)\n",
		       ramdisk_execute_command, ret);
	}
```

`K:init/main.c`:1503-1541。

走读。`kernel_init` 是内核线程（PID 1）的主体。完成各项初始化后，`ramdisk_execute_command` 非空就执行它。这个变量的默认值是 `"/init"`：

```c
static char *ramdisk_execute_command = "/init";
```

`K:init/main.c`:164-164。

走读。`ramdisk_execute_command` 初始化为 `"/init"`，可由内核命令行 `rdinit=` 覆盖。Android 不改它，所以内核执行的就是 initramfs 里的 `/init`。

```c
static void __init do_populate_rootfs(void *unused, async_cookie_t cookie)
{
	/* Load the built in initramfs */
	char *err = unpack_to_rootfs(__initramfs_start, __initramfs_size);
	if (err)
		panic_show_mem("%s", err); /* Failed to decompress INTERNAL initramfs */

	if (!initrd_start || IS_ENABLED(CONFIG_INITRAMFS_FORCE))
		goto done;

	if (IS_ENABLED(CONFIG_BLK_DEV_RAM))
		printk(KERN_INFO "Trying to unpack rootfs image as initramfs...\n");
	else
		printk(KERN_INFO "Unpacking initramfs...\n");

	err = unpack_to_rootfs((char *)initrd_start, initrd_end - initrd_start);
	if (err) {
#ifdef CONFIG_BLK_DEV_RAM
		populate_initrd_image(err);
#else
		printk(KERN_EMERG "Initramfs unpacking failed: %s\n", err);
#endif
	}
```

`K:init/initramfs.c`:671-693。

走读。`do_populate_rootfs` 做两次解包：

1. `unpack_to_rootfs(__initramfs_start, __initramfs_size)` 解包**编译进内核镜像**的 initramfs（由 `CONFIG_INITRAMFS_SOURCE` 指定）。
2. 如果 bootloader 另外传了 initrd（`initrd_start` 非空），再解包一次，覆盖或补充前者。

Android 的 ramdisk 走第二条路：bootloader 从 `init_boot`（Android 13 通用 ramdisk 布局）或 `boot`（旧布局）分区读出 ramdisk，放到内存某处，通过设备树或命令行告诉内核地址。内核把它当 cpio 归档解包到 rootfs。

关键结论：**initramfs 不是磁盘上的文件系统，而是被解包到内存 tmpfs（rootfs）里的 cpio 归档**。这就是为什么第一阶段 init 能访问 `/init`、`/system/bin/init` 之前不需要挂载任何磁盘分区。

## 11.12 深入：基础挂载与手工设备节点

> 进入源码，首读可跳过。主线 11.3、11.4 节讲基础挂载与设备节点；本节看第一阶段挂载清单、手工节点创建，以及 Android 不用 devtmpfs 的源码依据。

观察目标：第一阶段挂载了哪些文件系统，为什么是这些。

```cpp
    // Clear the umask.
    umask(0);

    CHECKCALL(clearenv());
    CHECKCALL(setenv("PATH", _PATH_DEFPATH, 1));
    // Get the basic filesystem setup we need put together in the initramdisk
    // on / and then we'll let the rc file figure out the rest.
    CHECKCALL(mount("tmpfs", "/dev", "tmpfs", MS_NOSUID, "mode=0755"));
    CHECKCALL(mkdir("/dev/pts", 0755));
    CHECKCALL(mkdir("/dev/socket", 0755));
    CHECKCALL(mkdir("/dev/dm-user", 0755));
    CHECKCALL(mount("devpts", "/dev/pts", "devpts", 0, NULL));
#define MAKE_STR(x) __STRING(x)
    CHECKCALL(mount("proc", "/proc", "proc", 0, "hidepid=2,gid=" MAKE_STR(AID_READPROC)));
#undef MAKE_STR
    // Don't expose the raw commandline to unprivileged processes.
    CHECKCALL(chmod("/proc/cmdline", 0440));
    std::string cmdline;
    android::base::ReadFileToString("/proc/cmdline", &cmdline);
    // Don't expose the raw bootconfig to unprivileged processes.
    chmod("/proc/bootconfig", 0440);
    std::string bootconfig;
    android::base::ReadFileToString("/proc/bootconfig", &bootconfig);
    gid_t groups[] = {AID_READPROC};
    CHECKCALL(setgroups(arraysize(groups), groups));
    CHECKCALL(mount("sysfs", "/sys", "sysfs", 0, NULL));
    CHECKCALL(mount("selinuxfs", "/sys/fs/selinux", "selinuxfs", 0, NULL));
```

`system/core/init/first_stage_init.cpp`:229-255。

走读。按顺序：

1. `umask(0)`：清除权限掩码，后续 mkdir/mknod 的 mode 参数完全生效。
2. `clearenv()` + `setenv("PATH", _PATH_DEFPATH, 1)`：清空继承的环境变量，只设 PATH。init 是第一个用户态进程，环境必须可控。
3. `mount("tmpfs", "/dev", "tmpfs", MS_NOSUID, "mode=0755")`：挂空 tmpfs 到 `/dev`。**不用 devtmpfs**，原因见下方 devtmpfs 引文。
4. `mkdir("/dev/pts", 0755)`、`mkdir("/dev/socket", 0755)`、`mkdir("/dev/dm-user", 0755)`：手工建子目录。`/dev/socket` 供 init 创建服务 socket，`/dev/dm-user` 供 snapuserd。
5. `mount("devpts", "/dev/pts", "devpts", 0, NULL)`：伪终端。
6. `mount("proc", "/proc", "proc", 0, "hidepid=2,gid=3009")`：proc。`hidepid=2` 让非特权进程看不到其他进程的 `/proc/<pid>`，`gid=3009` 是 `AID_READPROC`，该组成员可以豁免。
7. `chmod("/proc/cmdline", 0440)`：内核命令行含敏感信息，不对普通进程开放。
8. 读 `/proc/cmdline` 与 `/proc/bootconfig` 到字符串，供后续判断启动模式。
9. `setgroups` 把 `AID_READPROC` 设为 init 的补充组，命中 `gid=3009` 提供的豁免。内核同时允许通过 ptrace 权限检查的读者访问进程项，具备相应特权的 init 也有这条路径。见内核 `K:fs/proc/base.c` 第 712–729 行。
10. `mount("sysfs", "/sys", "sysfs", 0, NULL)`：设备模型。
11. `mount("selinuxfs", "/sys/fs/selinux", "selinuxfs", 0, NULL)`：SELinux 控制接口，SELinux 阶段要用它加载策略。

`CHECKCALL` 宏把失败记进 `errors` 向量而非立即终止，最后统一检查（见 11.13 节）。

```cpp
    CHECKCALL(mknod("/dev/kmsg", S_IFCHR | 0600, makedev(1, 11)));

    if constexpr (WORLD_WRITABLE_KMSG) {
        CHECKCALL(mknod("/dev/kmsg_debug", S_IFCHR | 0622, makedev(1, 11)));
    }

    CHECKCALL(mknod("/dev/random", S_IFCHR | 0666, makedev(1, 8)));
    CHECKCALL(mknod("/dev/urandom", S_IFCHR | 0666, makedev(1, 9)));

    // This is needed for log wrapper, which gets called before ueventd runs.
    CHECKCALL(mknod("/dev/ptmx", S_IFCHR | 0666, makedev(5, 2)));
    CHECKCALL(mknod("/dev/null", S_IFCHR | 0666, makedev(1, 3)));
```

`system/core/init/first_stage_init.cpp`:257-268。

走读。ueventd 还没起来，但日志与随机数已经需要设备节点，所以手工 `mknod`：

1. `/dev/kmsg`：字符设备 1:11，权限 0600，内核日志写入点。
2. `/dev/kmsg_debug`：仅 `WORLD_WRITABLE_KMSG` 编译开关打开时创建，权限 0622，供调试。
3. `/dev/random`：1:8，0666。
4. `/dev/urandom`：1:9，0666。
5. `/dev/ptmx`：5:2，0666，伪终端主设备。注释说明这是日志包装器需要的，它在 ueventd 之前就被调用。
6. `/dev/null`：1:3，0666。

`makedev(major, minor)` 把主次设备号编码成 `dev_t`。这些节点是「先手工建几个必需的，其余等 ueventd」的折中。

```c
static int __initdata mount_dev = IS_ENABLED(CONFIG_DEVTMPFS_MOUNT);
```

`K:drivers/base/devtmpfs.c`:34-34。

走读。`devtmpfs` 是内核提供的一个伪文件系统，驱动注册设备时内核自动在 `/dev` 下创建对应节点。它由 `CONFIG_DEVTMPFS` 启用，`CONFIG_DEVTMPFS_MOUNT` 决定是否在内核启动时自动挂载到 `/dev`。

Android 内核配置里 `CONFIG_DEVTMPFS_MOUNT` 未设置，第一阶段 init 自己挂 tmpfs 到 `/dev`，再由 ueventd 按 uevent 创建设备节点。

```cpp
    CHECKCALL(mount("tmpfs", "/dev", "tmpfs", MS_NOSUID, "mode=0755"));
    CHECKCALL(mkdir("/dev/pts", 0755));
    CHECKCALL(mkdir("/dev/socket", 0755));
    CHECKCALL(mkdir("/dev/dm-user", 0755));
    CHECKCALL(mount("devpts", "/dev/pts", "devpts", 0, NULL));
```

`system/core/init/first_stage_init.cpp`:236-240。

走读。`mount("tmpfs", "/dev", "tmpfs", MS_NOSUID, "mode=0755")` 挂一个空 tmpfs，然后手工 `mkdir` 出 `/dev/pts`、`/dev/socket`、`/dev/dm-user`，再挂 devpts。注意这里**没有** devtmpfs。

为什么不用 devtmpfs：Android 需要对每个设备节点精确控制权限、属主与 SELinux 标签，这些规则写在 `ueventd.rc` 里，由用户态的 ueventd 执行。内核 devtmpfs 的自动创建无法满足这种细粒度策略。

ueventd 创建节点与符号链接的机制见 第 6、7 章。

## 11.13 深入：暂存挂载点与内核模块加载

> 进入源码，首读可跳过。本节看第一阶段为后续挂载准备的暂存目录，以及从 vendor_boot ramdisk 加载内核模块的流程。

```cpp
    // These below mounts are done in first stage init so that first stage mount can mount
    // subdirectories of /mnt/{vendor,product}/.  Other mounts, not required by first stage mount,
    // should be done in rc files.
    // Mount staging areas for devices managed by vold
    // See storage config details at http://source.android.com/devices/storage/
    CHECKCALL(mount("tmpfs", "/mnt", "tmpfs", MS_NOEXEC | MS_NOSUID | MS_NODEV,
                    "mode=0755,uid=0,gid=1000"));
    // /mnt/vendor is used to mount vendor-specific partitions that can not be
    // part of the vendor partition, e.g. because they are mounted read-write.
    CHECKCALL(mkdir("/mnt/vendor", 0755));
    // /mnt/product is used to mount product-specific partitions that can not be
    // part of the product partition, e.g. because they are mounted read-write.
    CHECKCALL(mkdir("/mnt/product", 0755));

    // /debug_ramdisk is used to preserve additional files from the debug ramdisk
    CHECKCALL(mount("tmpfs", "/debug_ramdisk", "tmpfs", MS_NOEXEC | MS_NOSUID | MS_NODEV,
                    "mode=0755,uid=0,gid=0"));

    // /second_stage_resources is used to preserve files from first to second
    // stage init
    CHECKCALL(mount("tmpfs", kSecondStageRes, "tmpfs", MS_NOEXEC | MS_NOSUID | MS_NODEV,
                    "mode=0755,uid=0,gid=0"))

    // First stage init stores Mainline sepolicy here.
    CHECKCALL(mkdir("/dev/selinux", 0744));
```

`system/core/init/first_stage_init.cpp`:270-294。

走读。注释说明了为什么这些挂载要在第一阶段做：第一阶段挂载需要能挂 `/mnt/{vendor,product}/` 的子目录，其他不必需的挂载留给 rc 文件。

1. `mount("tmpfs", "/mnt", "tmpfs", MS_NOEXEC | MS_NOSUID | MS_NODEV, "mode=0755,uid=0,gid=1000")`：vold 管理的存储暂存区。三个 NO 标志禁止执行、setuid、设备节点。
2. `mkdir("/mnt/vendor", 0755)` 与 `mkdir("/mnt/product", 0755)`：注释说明用途——挂载那些不能放进 vendor/product 分区的分区，例如需要可读写挂载的。
3. `mount("tmpfs", "/debug_ramdisk", ...)`：保留调试 ramdisk 里的额外文件。
4. `mount("tmpfs", kSecondStageRes, ...)` 创建 `/second_stage_resources`。本版 init 用它跨越切根保存 ramdisk 的 `/system/etc/ramdisk/build.prop`。
5. `mkdir("/dev/selinux", 0744)`：存放 Mainline 模块提供的 SELinux 策略片段。

若 ramdisk 中有这份属性文件，第一阶段会在切根前把它复制到 `/second_stage_resources/system/etc/ramdisk/build.prop`。第二阶段用它加载初始属性，读完后卸载暂存挂载。见 `system/core/init/first_stage_init.cpp` 第 355–367 行和 `system/core/init/second_stage_resources.h` 第 24–28 行。

```cpp
    SetStdioToDevNull(argv);
    // Now that tmpfs is mounted on /dev and we have /dev/kmsg, we can actually
    // talk to the outside world...
    InitKernelLogging(argv);

    if (!errors.empty()) {
        for (const auto& [error_string, error_errno] : errors) {
            LOG(ERROR) << error_string << " " << strerror(error_errno);
        }
        LOG(FATAL) << "Init encountered errors starting first stage, aborting";
    }

    LOG(INFO) << "init first stage started!";
```

`system/core/init/first_stage_init.cpp`:297-309。

走读。`SetStdioToDevNull(argv)` 把标准输入输出重定向到 `/dev/null`，然后 `InitKernelLogging(argv)` 初始化内核日志——注释说明「现在 `/dev` 挂载了 tmpfs 且有了 `/dev/kmsg`，才能真正向外输出日志」。

`errors` 非空时逐条打印错误字符串与 `strerror(errno)`，然后 `LOG(FATAL)` 终止。这就是为什么第一阶段挂载失败会导致设备无法启动且日志里能看到具体哪一步失败。

```cpp
    auto want_console = ALLOW_FIRST_STAGE_CONSOLE ? FirstStageConsole(cmdline, bootconfig) : 0;
    auto want_parallel =
            bootconfig.find("androidboot.load_modules_parallel = \"true\"") != std::string::npos;

    boot_clock::time_point module_start_time = boot_clock::now();
    int module_count = 0;
    if (!LoadKernelModules(IsRecoveryMode() && !ForceNormalBoot(cmdline, bootconfig), want_console,
                           want_parallel, module_count)) {
        if (want_console != FirstStageConsoleParam::DISABLED) {
            LOG(ERROR) << "Failed to load kernel modules, starting console";
        } else {
            LOG(FATAL) << "Failed to load kernel modules";
        }
    }
```

`system/core/init/first_stage_init.cpp`:322-335。

走读。`LoadKernelModules` 加载内核模块：

1. `want_console` 由 `FirstStageConsole(cmdline, bootconfig)` 决定，仅 `ALLOW_FIRST_STAGE_CONSOLE` 编译开关打开时生效。
2. `want_parallel` 由 bootconfig 里的 `androidboot.load_modules_parallel = "true"` 决定。
3. 第一个参数是「是否 recovery 模式且非强制正常启动」，决定加载哪套模块。
4. 失败时：允许 console 则记 ERROR 并起控制台（便于调试），否则 `LOG(FATAL)`。

存储控制器驱动若以模块提供，需要先加载驱动才能访问块设备。此时 init 从 ramdisk 的 `/lib/modules` 查找模块，优先尝试与运行内核主、次版本匹配的子目录，随后尝试基础目录。见 `system/core/init/first_stage_init.cpp` 第 159–211 行。

## 11.14 深入：ueventd 的设备节点与链接

> 进入源码，首读可跳过。主线 11.4 节讲 ueventd 的职责；本节看它的启动方式、规则文件与处理流程。

ueventd 接收内核发出的设备事件，建立用户态访问设备用的节点和链接。冷启动阶段还会重新枚举已经出现的设备。

```cpp
void DeviceHandler::HandleDevice(const std::string& action, const std::string& devpath, bool block,
                                 int major, int minor, const std::vector<std::string>& links) const {
    if (action == "add") {
        MakeDevice(devpath, block, major, minor, links);
    }

    // We don't have full device-mapper information until a change event is fired.
    if (action == "add" || (action == "change" && StartsWith(devpath, "/dev/block/dm-"))) {
        for (const auto& link : links) {
            if (!mkdir_recursive(Dirname(link), 0755)) {
                PLOG(ERROR) << "Failed to create directory " << Dirname(link);
            }

            if (symlink(devpath.c_str(), link.c_str())) {
                if (errno != EEXIST) {
                    PLOG(ERROR) << "Failed to symlink " << devpath << " to " << link;
                } else if (std::string link_path;
                           Readlink(link, &link_path) && link_path != devpath) {
                    PLOG(ERROR) << "Failed to symlink " << devpath << " to " << link
                                << ", which already links to: " << link_path;
                }
            }
        }
    }
```

`system/core/init/devices.cpp`:462-485。

走读。`HandleDevice` 按 action 分派：

1. `add`：`MakeDevice` 创建设备节点（mknod + 权限 + SELinux 标签）。
2. `add` 或（`change` 且路径以 `/dev/block/dm-` 开头）：为每个 link 建目录并 `symlink`。注释说明 device-mapper 的完整信息要等 change 事件才有。
3. `symlink` 返回 `EEXIST` 时核对既有链接的目标，目标不一致时记录 ERROR。其他错误码则直接记录 ERROR。
4. `remove`：dm 设备则 `RemoveDeviceMapperLinks` 清理链接。

by-name 链接的生成：

```cpp
    auto link_path = "/dev/block/" + type + "/" + device;

    bool is_boot_device = boot_devices_.find(device) != boot_devices_.end();
    if (!uevent.partition_name.empty()) {
        std::string partition_name_sanitized(uevent.partition_name);
        SanitizePartitionName(&partition_name_sanitized);
        if (partition_name_sanitized != uevent.partition_name) {
            LOG(VERBOSE) << "Linking partition '" << uevent.partition_name << "' as '"
                         << partition_name_sanitized << "'";
        }
        links.emplace_back(link_path + "/by-name/" + partition_name_sanitized);
        // Adds symlink: /dev/block/by-name/<partition_name>.
        if (is_boot_device) {
            links.emplace_back("/dev/block/by-name/" + partition_name_sanitized);
        }
    } else if (is_boot_device) {
        // If we don't have a partition name but we are a partition on a boot device, create a
        // symlink of /dev/block/by-name/<device_name> for symmetry.
        links.emplace_back("/dev/block/by-name/" + uevent.device_name);
        auto partition_name = GetPartitionNameForDevice(uevent.device_name);
        if (!partition_name.empty()) {
            links.emplace_back("/dev/block/by-name/" + partition_name);
```

`system/core/init/devices.cpp`:404-425。

走读。

1. `link_path = "/dev/block/" + type + "/" + device`，type 是 `platform` / `pci` / `vbd`。
2. `is_boot_device` 通过 `boot_devices_` 集合判断设备是否属于引导设备。ueventd 在创建处理器时调用 `GetBootDevices()` 取得这组标识。
3. uevent 含有 `partition_name` 时，先用 `SanitizePartitionName` 规整分区名，再建立控制器路径下的 `by-name` 链接。归属引导设备时还会建立 `/dev/block/by-name/名字` 链接。
4. 无分区名且归属引导设备时，建 `/dev/block/by-name/<设备名>`。

`GetBootDevices()` 优先读 bootconfig 的 `androidboot.boot_devices` 或 `androidboot.boot_device`。随后的查找顺序是内核命令行的复数键、设备树、内核命令行的旧单数键，最后从 fstab 推导。见 `system/core/init/ueventd.cpp` 第 345 行和 `system/core/fs_mgr/fs_mgr_fstab.cpp` 第 874–918 行。

dm 设备走另一条路：

```cpp
    } else if (FindDmDevice(uevent.path, &partition, &uuid)) {
        std::vector<std::string> symlinks = {"/dev/block/mapper/" + partition};
        if (!uuid.empty()) {
            symlinks.emplace_back("/dev/block/mapper/by-uuid/" + uuid);
        }
        return symlinks;
```

`system/core/init/devices.cpp`:390-395。

走读。`FindDmDevice` 命中时直接返回 `/dev/block/mapper/<分区名>`，有 uuid 时再加 `/dev/block/mapper/by-uuid/<uuid>`。这就是 fstab 里 `system` 这个名字能找到 dm 设备的原因。

## 11.15 深入：逻辑分区映射

> 进入源码，首读可跳过。主线 11.5 节讲 dm-linear 映射；本节看 super 元数据解析、映射建立与 dm-linear 目标的内核侧表述。

```cpp
bool CreateLogicalPartitions(const std::string& block_device) {
    uint32_t slot = SlotNumberForSlotSuffix(fs_mgr_get_slot_suffix());
    auto metadata = ReadMetadata(block_device.c_str(), slot);
    if (!metadata) {
        LOG(ERROR) << "Could not read partition table.";
        return true;
    }
    return CreateLogicalPartitions(*metadata.get(), block_device);
}
```

`system/core/fs_mgr/fs_mgr_dm_linear.cpp`:139-147。

走读。`CreateLogicalPartitions(block_device)` 先按当前槽位后缀算出槽号，`ReadMetadata` 从 super 读出对应槽的元数据，然后转调重载版本。读不到元数据时记 ERROR 但返回 true——允许 super 为空（首次开机或 super_empty 场景）。

```cpp
bool CreateLogicalPartitions(const LpMetadata& metadata, const std::string& super_device) {
    CreateLogicalPartitionParams params = {
            .block_device = super_device,
            .metadata = &metadata,
    };
    for (const auto& partition : metadata.partitions) {
        if (!partition.num_extents) {
            LINFO << "Skipping zero-length logical partition: " << GetPartitionName(partition);
            continue;
        }
        if (partition.attributes & LP_PARTITION_ATTR_DISABLED) {
            LINFO << "Skipping disabled partition: " << GetPartitionName(partition);
```

`system/core/fs_mgr/fs_mgr_dm_linear.cpp`:154-165。

走读。遍历元数据里的每个分区：`num_extents` 为 0 的跳过（零长度分区），带 `LP_PARTITION_ATTR_DISABLED` 的跳过。其余分区按 extent 表构造 dm-linear 表，通过 ioctl 创建 `/dev/block/dm-N`。

创建完成后 ueventd 收到 dm 设备的 uevent，建立 `/dev/block/mapper/system` 等符号链接（见第 3 章与 11.14 节）。fstab 里的 `system` 这个名字就是靠这条链接找到实际块设备的。

```c
static struct target_type linear_target = {
```

`K:drivers/md/dm-linear.c`:234-234。

走读。`linear_target` 注册了名为 `"linear"` 的 dm target。它的映射规则最简单：目标设备的第 N 个扇区对应底层设备的第 M 个扇区，线性偏移。liblp 的每个 extent 就是一条 linear 映射。

用户态 `fs_mgr` 读取 super 的 liblp 元数据，为每个逻辑分区构造 dm 表，通过 ioctl 创建 `/dev/block/dm-N`，再由 ueventd 建立 `/dev/block/mapper/system` 等符号链接。详见第 3 章与 11.14 节。

## 11.16 深入：Android 侧验签与 dm-verity 建立

> 进入源码，首读可跳过。主线 11.6 节讲随读随验；本节看 fs_mgr 的 Android 侧验签、ConstructVerityTable 构造设备表、HashtreeDmVeritySetup 建立设备，以及内核 dm-verity 目标的参数。

Android 启动后，init 第一阶段也需要验证 vbmeta（用于建立 dm-verity）。入口是 `AvbHandle::LoadAndVerifyVbmeta`（`system/core/fs_mgr/libfs_avb/fs_avb.cpp`）：

```cpp
AvbUniquePtr AvbHandle::LoadAndVerifyVbmeta(
        const std::string& partition_name, const std::string& ab_suffix,
        const std::string& ab_other_suffix, const std::string& expected_public_key_path,
        const HashAlgorithm& hash_algorithm, bool allow_verification_error,
        bool load_chained_vbmeta, bool rollback_protection,
        std::function<std::string(const std::string&)> custom_device_path) {
    AvbUniquePtr avb_handle(new AvbHandle());
    if (!avb_handle) {
        LERROR << "Failed to allocate AvbHandle";
        return nullptr;
    }

    std::string expected_key_blob;
    if (!expected_public_key_path.empty()) {
        if (access(expected_public_key_path.c_str(), F_OK) != 0) {
            LERROR << "Expected public key path doesn't exist: " << expected_public_key_path;
            return nullptr;
        } else if (!ReadFileToString(expected_public_key_path, &expected_key_blob)) {
            LERROR << "Failed to load: " << expected_public_key_path;
            return nullptr;
        }
    }

    auto android_by_name_symlink = [](const std::string& partition_name_with_ab) {
        return "/dev/block/by-name/" + partition_name_with_ab;
    };

    auto device_path = custom_device_path ? custom_device_path : android_by_name_symlink;

    auto verify_result = LoadAndVerifyVbmetaByPartition(
        partition_name, ab_suffix, ab_other_suffix, expected_key_blob, allow_verification_error,
        load_chained_vbmeta, rollback_protection, device_path, false,
        /* is_chained_vbmeta */ &avb_handle->vbmeta_images_);
    switch (verify_result) {
        case VBMetaVerifyResult::kSuccess:
            avb_handle->status_ = AvbHandleStatus::kSuccess;
```

`system/core/fs_mgr/libfs_avb/fs_avb.cpp`:185-220。

走读。与 bootloader 侧的 `avb_slot_verify` 不同，Android 侧的验签分两步：

1. 加载期望公钥（`expected_public_key_path`），若路径不存在直接失败。
2. 调 `LoadAndVerifyVbmetaByPartition`：按分区名 + 槽后缀拼出 `/dev/block/by-name/<name><suffix>`，读取 vbmeta 数据，验签，递归加载 Chain Partition。
3. 结果映射为 `AvbHandleStatus`：`kSuccess`（正常）、`kVerificationError`（验签失败但允许继续）、`kHashtreeDisabled`（顶层标志禁用了哈希树）。

`kHashtreeDisabled` 对应 `fastboot --disable-verity` 刷入的 vbmeta：顶层头里的 `AVB_VBMETA_IMAGE_FLAGS_HASHTREE_DISABLED` 标志被置位，init 跳过 dm-verity 直接挂载。

dm-verity 是内核 device-mapper 的一个 target（见第 3 章）。它的位置在「块设备」与「文件系统」之间：

```text
逻辑块设备 /dev/block/mapper/system（dm-linear，数据来自 super）
        ↓
dm-verity 层 /dev/block/dm-N（逐块校验）
        ↓
ext4 文件系统接入目录树
```

ext4 驱动打开的是校验后的设备，读到的每个块都已验过哈希。

fs_mgr 在挂载前读 vbmeta 里的 hashtree descriptor，构造 dm-verity 表：

```cpp
bool ConstructVerityTable(const FsAvbHashtreeDescriptor& hashtree_desc,
                          const std::string& blk_device, android::dm::DmTable* table) {
    // Loads androidboot.veritymode from kernel cmdline.
    std::string verity_mode;
    if (!fs_mgr_get_boot_config("veritymode", &verity_mode)) {
        verity_mode = "enforcing";  // Defaults to enforcing when it's absent.
    }

    // Converts veritymode to the format used in kernel.
    std::string dm_verity_mode;
    if (verity_mode == "panicking") {
        dm_verity_mode = "panic_on_corruption";
    } else if (verity_mode == "enforcing") {
        dm_verity_mode = "restart_on_corruption";
    } else if (verity_mode == "logging") {
        dm_verity_mode = "ignore_corruption";
    } else if (verity_mode != "eio") {  // Default dm_verity_mode is eio.
        LERROR << "Unknown androidboot.veritymode: " << verity_mode;
        return false;
    }

    std::ostringstream hash_algorithm;
    hash_algorithm << hashtree_desc.hash_algorithm;

    android::dm::DmTargetVerity target(
            0, hashtree_desc.image_size / 512, hashtree_desc.dm_verity_version, blk_device,
            blk_device, hashtree_desc.data_block_size, hashtree_desc.hash_block_size,
            hashtree_desc.image_size / hashtree_desc.data_block_size,
            hashtree_desc.tree_offset / hashtree_desc.hash_block_size, hash_algorithm.str(),
            hashtree_desc.root_digest, hashtree_desc.salt);
    if (hashtree_desc.fec_size > 0) {
        target.UseFec(blk_device, hashtree_desc.fec_num_roots,
                      hashtree_desc.fec_offset / hashtree_desc.data_block_size,
                      hashtree_desc.fec_offset / hashtree_desc.data_block_size);
    }
    if (!dm_verity_mode.empty()) {
        target.SetVerityMode(dm_verity_mode);
    }
    // Always use ignore_zero_blocks.
    target.IgnoreZeroBlocks();

    if (hashtree_desc.flags & AVB_HASHTREE_DESCRIPTOR_FLAGS_CHECK_AT_MOST_ONCE) {
        target.CheckAtMostOnce();
    }

    LINFO << "Built verity table: '" << target.GetParameterString() << "'";

    return table->AddTarget(std::make_unique<android::dm::DmTargetVerity>(target));
}
```

`system/core/fs_mgr/libfs_avb/avb_util.cpp`:41-89。

走读。`ConstructVerityTable` 的步骤：

1. 读内核命令行 `androidboot.veritymode`（通过 `fs_mgr_get_boot_config`），缺省为 `"enforcing"`。
2. 映射为内核 dm-verity 参数：
   - `panicking` 映射为 `panic_on_corruption`。
   - `enforcing` 映射为 `restart_on_corruption`。
   - `logging` 映射为 `ignore_corruption`。
   - `eio` 不设模式（内核默认返回 EIO）。
3. 构造 `DmTargetVerity` 对象，参数全部来自 hashtree descriptor：
   - 数据区大小：`image_size / 512`（扇区数）。
   - 数据块大小与哈希块大小：`data_block_size`、`hash_block_size`（通常都是 4096）。
   - 数据块数：`image_size / data_block_size`。
   - 哈希树偏移：`tree_offset / hash_block_size`（以哈希块为单位）。
   - 根哈希与盐：`root_digest`、`salt`。
4. 若 `fec_size > 0`：调 `UseFec` 追加 FEC 参数（纠错码，可修复少量位翻转）。
5. 设置 `IgnoreZeroBlocks`：全零块跳过校验（优化性能）。
6. 若描述符带 `CHECK_AT_MOST_ONCE` 标志：每个块只校验一次（缓存结果）。
7. 把 target 加入 `DmTable`。

```cpp
bool HashtreeDmVeritySetup(FstabEntry* fstab_entry, const FsAvbHashtreeDescriptor& hashtree_desc,
                           bool wait_for_verity_dev) {
    android::dm::DmTable table;
    if (!ConstructVerityTable(hashtree_desc, fstab_entry->blk_device, &table) || !table.valid()) {
        LERROR << "Failed to construct verity table.";
        return false;
    }
    table.set_readonly(true);

    std::chrono::milliseconds timeout = {};
    if (wait_for_verity_dev) timeout = 1s;

    std::string dev_path;
    const std::string mount_point(Basename(fstab_entry->mount_point));
    const std::string device_name(GetVerityDeviceName(*fstab_entry));
    android::dm::DeviceMapper& dm = android::dm::DeviceMapper::Instance();
    if (!dm.CreateDevice(device_name, table, &dev_path, timeout)) {
        LERROR << "Couldn't create verity device!";
        return false;
    }

    // Marks the underlying block device as read-only.
    SetBlockDeviceReadOnly(fstab_entry->blk_device);

    // Updates fstab_rec->blk_device to verity device name.
    fstab_entry->blk_device = dev_path;
    return true;
```

`system/core/fs_mgr/libfs_avb/avb_util.cpp`:91-117。

走读。`HashtreeDmVeritySetup` 把表变成可用的块设备：

1. `ConstructVerityTable` 构造表，失败则返回 false。
2. `table.set_readonly(true)`：dm-verity 设备只读。
3. `DeviceMapper::Instance().CreateDevice(device_name, table, &dev_path, timeout)`：通过 `DM_DEV_CREATE` + `DM_TABLE_LOAD` ioctl 在内核创建设备。
4. `SetBlockDeviceReadOnly`：把底层物理分区也标记为只读（防止绕过 dm-verity 直写）。
5. **更新 fstab_entry->blk_device**：把挂载源从物理分区路径改为 dm-verity 设备路径。后续 `mount()` 系统调用打开的就是校验后的设备。

`system/core/init/first_stage_mount.cpp` 在挂载每个 fstab 条目时决定是否建 dm-verity：

1. 遍历 fstab，任何条目带 `fs_mgr_flags.avb` 则设 `need_dm_verity_ = true`。
2. 若需要 dm-verity，先确保 vbmeta 分区已加载（`InitAvbHandle`）。
3. 检查顶层 vbmeta 是否禁用了 hashtree（`kHashtreeDisabled`）：是则跳过，直接挂载。
4. 否则调 `avb_handle_->SetUpAvbHashtree(fstab_entry, ...)`，内部依次执行：
   1. `GetHashtreeDescriptor`：从 vbmeta 描述符中提取该分区的 hashtree 参数。
   2. `ConstructVerityTable`：构造 dm-verity 表（见上节）。
   3. `HashtreeDmVeritySetup`：创建设备节点并更新 fstab（见上节）。
5. 挂载时 `fstab_entry->blk_device` 已指向 dm-verity 设备。

校验失败的行为由设备传入的 `veritymode` 和内核选项决定。本树的 `ConstructVerityTable` 在缺少该参数时选 `enforcing`，并把它映射为 `restart_on_corruption`。`eio` 对应返回 I/O 错误，`logging` 对应记录损坏并继续读取。实际设备还可能按校验错误后的启动状态切换策略。见 [Android 13 AVB 参考实现](https://android.googlesource.com/platform/external/avb/+/refs/tags/android-cts-13.0_r14)。

dm-verity 是 device-mapper 的完整性校验目标。对映射设备的读取先到下层设备，数据返回后由内核工作队列校验，再结束上层 I/O。校验失败的处理取决于配置，例如返回 I/O 错误或重启。校验所需的哈希树和可信根哈希见[第 7 章](07-校验与签名：镜像怎样获得设备信任.md)。

```c
	bio->bi_end_io = verity_end_io;
	bio->bi_private = io;
	io->iter = bio->bi_iter;
```

`K:drivers/md/dm-verity-target.c`:699-701。

```c
static void verity_work(struct work_struct *w)
{
	struct dm_verity_io *io = container_of(w, struct dm_verity_io, work);

	verity_finish_io(io, errno_to_blk_status(verity_verify_io(io)));
}
```

`K:drivers/md/dm-verity-target.c`:574-579。

走读。`verity_map` 设置下层读操作的完成回调 `verity_end_io`。回调在需要校验时提交 `verity_work`，工作函数用 `verity_verify_io` 的结果决定怎样完成上层请求。

## 11.17 深入：fstab、挂载分区与切换根

> 进入源码，首读可跳过。主线 11.7 节讲挂载与切根；本节看 fstab 总述与 system 行、system-as-root 的打包侧依据、第一阶段挂载与切换根实现。

真实文件 `out/target/product/emulator_car_x86_64/vendor/etc/fstab.ranchu`：

```text
# Android fstab file.
#<dev>  <mnt_point> <type>  <mnt_flags options> <fs_mgr_flags>
system   /system     ext4    ro,barrier=1     wait,logical,avb=vbmeta,first_stage_mount
vendor   /vendor     ext4    ro,barrier=1     wait,logical,first_stage_mount
product  /product    ext4    ro,barrier=1     wait,logical,first_stage_mount
system_ext  /system_ext  ext4   ro,barrier=1   wait,logical,first_stage_mount
/dev/block/vdc   /data     ext4      noatime,nosuid,nodev,nomblk_io_submit,errors=panic   wait,check,quota,fileencryption=aes-256-xts:aes-256-cts,reservedsize=128M,fsverity,keydirectory=/metadata/vold/metadata_encryption,latemount
/dev/block/pci/pci0000:00/0000:00:06.0/by-name/metadata    /metadata    ext4    noatime,nosuid,nodev    wait,formattable,first_stage_mount
/devices/*/block/vdf auto   auto      defaults    voldmanaged=sdcard:auto
dev/block/zram0 none swap  defaults zramsize=75%
```

五列的含义：

1. `<dev>`：块设备标识。可以是名字（`system`，由 fs_mgr 解析成 `/dev/block/mapper/system` 或 by-name 路径）、完整路径（`/dev/block/vdc`）、或通配模式（`/devices/*/block/vdf`，交给 vold 匹配）。
2. `<mnt_point>`：挂载点。`none` 表示不挂载（swap）。
3. `<type>`：文件系统类型。`auto` 表示自动探测。
4. `<mnt_flags options>`：传给 `mount(2)` 第四、五参数的标志与选项。
5. `<fs_mgr_flags>`：fs_mgr 自己的标志，决定挂载时机与附加处理。

1. `system`：逻辑分区名。fs_mgr 看到 `logical` 标志后去 super 的元数据里找它，映射成 dm 设备。
2. `/system`：挂载点。
3. `ext4`：文件系统类型。
4. `ro,barrier=1`：`ro` 变成 `MS_RDONLY`；`barrier=1` 是 ext4 私有选项，启用写屏障保证日志顺序。
5. `wait`：等待块设备出现（uevent 异步，设备可能还没就绪）。
6. `logical`：这是 super 里的逻辑分区，需要先创建 dm 设备。
7. `avb=vbmeta`：该分区的 AVB 校验信息在 vbmeta 分区里，挂载前建立 dm-verity。
8. `first_stage_mount`：由第一阶段 init 挂载，不等第二阶段。

省略任一标志的后果：

1. 省略 `logical`：fs_mgr 会去找名为 system 的物理分区，找不到则挂载失败。
2. 省略 `first_stage_mount`：该分区推迟到第二阶段 `mount_all` 才挂，但 `/system` 必须在第一阶段挂好（否则无法执行 `/system/bin/init`），所以这一项对 system 是必需的。
3. 省略 `avb=vbmeta`：不建立 dm-verity，分区内容不被校验。userdebug 版本可以这样做，user 版本不行。
4. 省略 `wait`：设备未就绪时立即失败，不重试。

```cpp
// If system is in the fstab then we're not a system-as-root device, and in
// this case, we mount system first then pivot to it.  From that point on,
// we are effectively identical to a system-as-root device.
bool FirstStageMount::TrySwitchSystemAsRoot() {
    UseDsuIfPresent();
    // Preloading all AVB keys from the ramdisk before switching root to /system.
    PreloadAvbKeys();

    auto system_partition = std::find_if(fstab_.begin(), fstab_.end(), [](const auto& entry) {
        return entry.mount_point == "/system";
    });

    if (system_partition == fstab_.end()) return true;

    if (use_snapuserd_) {
        SaveRamdiskPathToSnapuserd();
    }

    if (MountPartition(system_partition, false /* erase_same_mounts */)) {
        if (dsu_not_on_userdata_ && fs_mgr_verity_is_check_at_most_once(*system_partition)) {
            LOG(ERROR) << "check_most_at_once forbidden on external media";
            return false;
        }
        SwitchRoot("/system");
    } else {
        PLOG(ERROR) << "Failed to mount /system";
        return false;
    }

    return true;
}
```

`system/core/init/first_stage_mount.cpp`:492-522。

走读。`TrySwitchSystemAsRoot` 的注释直接说明了设计意图：fstab 里有 `/system` 条目就不是 system-as-root 设备，此时先挂 system 再 pivot 过去，之后与 system-as-root 设备等价。

执行顺序：

1. `UseDsuIfPresent()` 检查是否有 DSU（Dynamic System Update，动态系统更新）安装的系统。
2. `PreloadAvbKeys()` 在切换根之前把 AVB 公钥从 ramdisk 预加载进内存——切换后 ramdisk 会被释放。
3. 在 fstab 里找 `mount_point == "/system"` 的条目；找不到直接返回 true（已经是 system-as-root）。
4. `MountPartition` 挂载 system；成功后 `SwitchRoot("/system")` 把根切过去。
5. 挂载失败则记错误并返回 false，第一阶段 init 会 `LOG(FATAL)` 终止。

```cpp
    if (ForceNormalBoot(cmdline, bootconfig)) {
        mkdir("/first_stage_ramdisk", 0755);
        PrepareSwitchRoot();
        // SwitchRoot() must be called with a mount point as the target, so we bind mount the
        // target directory to itself here.
        if (mount("/first_stage_ramdisk", "/first_stage_ramdisk", nullptr, MS_BIND, nullptr) != 0) {
            PLOG(FATAL) << "Could not bind mount /first_stage_ramdisk to itself";
        }
        SwitchRoot("/first_stage_ramdisk");
    }

    if (!DoFirstStageMount(!created_devices)) {
        LOG(FATAL) << "Failed to mount required partitions early ...";
    }

    struct stat new_root_info;
    if (stat("/", &new_root_info) != 0) {
        PLOG(ERROR) << "Could not stat(\"/\"), not freeing ramdisk";
        old_root_dir.reset();
    }

    if (old_root_dir && old_root_info.st_dev != new_root_info.st_dev) {
        FreeRamdisk(old_root_dir.get(), old_root_info.st_dev);
    }
```

`system/core/init/first_stage_init.cpp`:389-412。

走读。三步：

1. `ForceNormalBoot(cmdline, bootconfig)` 为 true 时（recovery 模式下强制正常启动），建 `/first_stage_ramdisk`，`PrepareSwitchRoot()`，把它绑定挂载到自身（`SwitchRoot` 要求目标是挂载点），然后 `SwitchRoot("/first_stage_ramdisk")`。
2. `DoFirstStageMount(!created_devices)` 挂载 fstab 里带 `first_stage_mount` 标志的分区。失败 `LOG(FATAL)`。参数表示是否需要先创建逻辑分区设备。
3. 比较切换前后根的 `st_dev`：不同则 `FreeRamdisk(old_root_dir, old_root_info.st_dev)` 释放旧 ramdisk 占用的内存。

`FreeRamdisk` 的意义：ramdisk 解包后占着内存，切换根后不再需要，释放掉省内存。`st_dev` 比较确保不会误释放仍在使用的根。

`DoFirstStageMount` 内部调用 `FirstStageMount::MountPartitions`，后者先 `TrySwitchSystemAsRoot`（见第 6 章），再遍历其余分区。

## 11.18 深入：execv 切换到 SELinux 阶段

> 进入源码，首读可跳过。主线 11.8 节讲 execv 切换；本节看第一阶段末尾的执行切换与参数传递。

```cpp
    SetInitAvbVersionInRecovery();

    setenv(kEnvFirstStageStartedAt, std::to_string(start_time.time_since_epoch().count()).c_str(),
           1);

    const char* path = "/system/bin/init";
    const char* args[] = {path, "selinux_setup", nullptr};
    auto fd = open("/dev/kmsg", O_WRONLY | O_CLOEXEC);
    dup2(fd, STDOUT_FILENO);
    dup2(fd, STDERR_FILENO);
    close(fd);
    execv(path, const_cast<char**>(args));
```

`system/core/init/first_stage_init.cpp`:414-425。

走读。

1. `SetInitAvbVersionInRecovery()`：recovery 模式下设置 AVB 版本属性。
2. `setenv(kEnvFirstStageStartedAt, ...)`：记录第一阶段起始时间，供第二阶段写入 `ro.boottime.init`。
3. 构造 `args = {"/system/bin/init", "selinux_setup", nullptr}`。
4. 打开 `/dev/kmsg`（`O_WRONLY | O_CLOEXEC`），`dup2` 到标准输出与标准错误，关闭原 fd。这样第二阶段的日志直接进内核日志。
5. `execv(path, args)` 把 PID 1 执行的程序从 ramdisk 的 `/init` 换成 system 镜像的 `/system/bin/init`，参数选择 SELinux 入口。

注意 `/system/bin/init` 此时已经可访问——因为 system 分区已挂载且根已切过去。这是第一阶段必须先挂 system 的原因。

`O_CLOEXEC` 让仍开启的原描述符在执行新程序时自动关闭。这里 init 已显式关闭原描述符，`dup2` 产生的标准输出与标准错误仍能跨这次执行保留。