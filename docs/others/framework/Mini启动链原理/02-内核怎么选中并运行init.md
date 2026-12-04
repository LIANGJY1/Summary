# 02 内核怎么选中并运行 /init

> 回答：第一个用户态程序是怎么被选中的；`rdinit=` 谁在读；选错了、跑不起来分别是什么下场。
> 对照：学习记录 01 §4 的 `rdinit=/init`。
> 止步线：讲到 exec 成功为止。exec 内部做了什么换血，见 13 篇。

## 一句话结论

内核初始化的最后一步是让一个内核线程「变身」成第一个用户态进程（PID 1）：先按 `ramdisk_execute_command`（默认 `/init`，`rdinit=` 可改）在初始根目录里找，找到就执行；找不到就放弃「内存根」路线，改走磁盘根；执行失败则按固定次序兜底；全部失败就 panic。

## 类比

像 app 的启动页路由：先按配置项里指定的入口找 Activity（`rdinit=`），找不到就按默认路由表逐个尝试（`/sbin/init`→`/etc/init`→`/bin/init`→`/bin/sh`），一个都拉不起来就崩溃退出——只是这里「崩溃退出」的报错方式是 kernel panic，没有崩溃对话框。

## 机制分步

1. 变量 `ramdisk_execute_command` 默认 `"/init"`。
2. `rdinit=` 参数经 `__setup` 回调改写这个变量。
3. 内核初始化收尾：`kernel_init_freeable` 检查这个路径在初始根里是否可访问。
4. 不可访问 → 变量置空，转入 `prepare_namespace()` 走磁盘根路线。
5. 可访问 → `kernel_init` 调 `run_init_process` 执行它。
6. 执行失败 → 按次序尝试四个兜底路径。
7. 全部失败 → `panic("No working init found…")`。

## 源码作证

变量定义。`execute_command` 与 `ramdisk_execute_command` 是两条线：前者给 `init=`（磁盘根场景），后者给 `rdinit=`（内存根场景）：

```c

static char *execute_command;
static char *ramdisk_execute_command = "/init";

```

`K:init/main.c`:162-165。

`rdinit=` 的回调把值写进变量：

```c
/*
 * Used to generate warnings if static_key manipulation functions are used
 * before jump_label_init is called.
 */
bool static_key_initialized __read_mostly;
EXPORT_SYMBOL_GPL(static_key_initialized);

/*
 * If set, this is an indication to the drivers that reset the underlying
```

`K:init/main.c`:166-174。

收尾检查。`init_eaccess` 只查存在与权限，不执行；失败即放弃内存根：

```c

	/*
	 * check if there is an early userspace init.  If yes, let it do all
	 * the work
	 */
	if (init_eaccess(ramdisk_execute_command) != 0) {
		ramdisk_execute_command = NULL;
		prepare_namespace();
	}

```

`K:init/main.c`:1627-1636。

真正执行。`pr_info("Run %s as init process")` 就是你日志里那行；最后一跳 `kernel_execve` 是内核在内核态完成的一次完整 exec：

```c
static int run_init_process(const char *init_filename)
{
	const char *const *p;

	argv_init[0] = init_filename;
	pr_info("Run %s as init process\n", init_filename);
	pr_debug("  with arguments:\n");
	for (p = argv_init; *p; p++)
		pr_debug("    %s\n", *p);
	pr_debug("  with environment:\n");
	for (p = envp_init; *p; p++)
		pr_debug("    %s\n", *p);
	return kernel_execve(init_filename, argv_init, envp_init);
}
```

`K:init/main.c`:1428-1441。

兜底链。注意条件：返回且不是 ENOENT 才打「exists but couldn't execute」——ENOENT（文件不存在）安静地跳下一个，其他错误（如格式不对）会喊出来：

```c
static int try_to_run_init_process(const char *init_filename)
{
	int ret;

	ret = run_init_process(init_filename);

	if (ret && ret != -ENOENT) {
		pr_err("Starting init: %s exists but couldn't execute it (error %d)\n",
		       init_filename, ret);
	}

...
	    !try_to_run_init_process("/bin/init") ||
	    !try_to_run_init_process("/bin/sh"))
		return 0;

	panic("No working init found.  Try passing init= option to kernel. "
	      "See Linux Documentation/admin-guide/init.rst for guidance.");
}
```

`K:init/main.c`:1443-1453,1568-1574。

## 对照你做过的实验

实验：`rdinit=/nope` 启动。路径不存在 → `init_eaccess` 失败 → 转磁盘根 → 没有 `root=` 参数 → 挂不上根 → panic：

```bash
cd /home/liang/Project/MyProject/Mini_Android
timeout 45 qemu-system-x86_64 -m 1024 \
  -kernel /home/liang/Project/AAOS13_kernel/common/arch/x86/boot/bzImage \
  -initrd build/initramfs.cpio.gz \
  -append "console=ttyS0,115200n8 8250.nr_uarts=1 rdinit=/nope loglevel=7" \
  -display none -serial stdio -monitor none -no-reboot
```

```text
[    0.611379] Trying to unpack rootfs image as initramfs...
[    0.797288] Kernel panic - not syncing: VFS: Unable to mount root fs on unknown-block(0,0)
```

注意这个 panic 不是「init 找不到」，而是「磁盘根也挂不上」——因为内存根路线提前退场了。`CONFIG_PANIC_TIMEOUT=-1` 让 panic 后立即重启，QEMU 配合 `-no-reboot` 直接退出。

`prepare_namespace` 的结尾也值得看：磁盘根路线挂上根后同样要 `devtmpfs_mount`、换根、chroot——两条路线殊途同归，最终都是「把某个目录变成 /」：

```c
void __init prepare_namespace(void)
{
	if (root_delay) {
		printk(KERN_INFO "Waiting %d sec before mounting root device...\n",
		       root_delay);
		ssleep(root_delay);
	}

	/*
	 * wait for the known devices to complete their probing
	 *
	 * Note: this is a potential source of long boot delays.
	 * For example, it is not atypical to wait 5 seconds here
	 * for the touchpad of a laptop to initialize.
	 */
	wait_for_device_probe();

	md_run_setup();

	if (saved_root_name[0]) {
```

`K:init/do_mounts.c`:601-620。

## 反过来会怎样

- 如果 `rdinit=` 指向一个存在但跑不起来的文件，走的是另一条失败路：`init_eaccess` 通过、`run_init_process` 失败、打印「Failed to execute /init (error -N)」再走兜底链。05 篇用动态链接的 `/init` 演示这一条。
- 如果日志里出现 `Run /sbin/init as init process`，说明 `/init` 没拉起来，兜底链已经开工——真机上这是内核已经进入「抢救模式」的标志。

## 自测

1. `rdinit=` 和 `init=` 分别影响哪个变量？什么场景下你会用到 `init=`？
2. `init_eaccess` 失败后内核做了什么？为什么这是「放弃内存根」而不是「报错退出」？
3. 兜底链的四个路径是什么？其中哪个失败会安静地跳过？
4. 你日志里的 `Run /init as init process` 对应源码哪一跳？

## 延伸

AAOS 的第一个用户态程序也是同一个机制选出来的——《Android分区与镜像》[第 11 章 11.1 节与第 12 章](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)讲它的三阶段 execv 接力。
