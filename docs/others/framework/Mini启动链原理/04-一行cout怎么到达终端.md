# 04 一行 cout 怎么到达终端

> 回答：用户态的一行输出经过哪几跳到宿主终端；`console=` 和 `/dev/console` 是什么关系；归档里没有 console 节点时会发生什么。
> 对照：学习记录 01 §1（`/dev/console` 手工节点）、记录 05 的日志链路。
> 止步线：讲到串口驱动收到字节为止。printk 的缓冲与日志等级体系、TTY 行规程不讲。

## 一句话结论

从内核到终端有两条独立的路：printk 走「console 驱动注册表」（`console=` 往这张表里登记）；用户态 `write(1)` 走「fd → `/dev/console` 节点 → 同一个串口驱动」。两条路最后在同一个硬件汇合，但入口完全不同——这就是为什么 `console=` 缺了内核不说话，而 console 节点缺了用户态不说话，两者互不替代。

## 类比

像公司里两条汇报线：内核日志走「公告栏」（printk，谁都能贴，按登记的公告栏分发）；应用 printf 走「直属上级」（fd 1，必须先挂到一个具体文件）。两个上级最后都把信息送到同一个「打印机」（串口硬件）。公告栏没登记 = 内核日志无处可贴；直属上级没挂上 = 用户态输出丢失。

## 机制分步

内核日志那条路：

1. `console=` 参数被 `console_setup` 认领，登记进优先 console 表。
2. 串口驱动初始化完成时调 `register_console`，与登记表匹配后激活。
3. 之后每条 printk 都会送一份给已激活的 console。

用户态输出那条路：

1. 内核收尾时 `console_on_rootfs` 打开 `/dev/console`，把文件 dup 成 PID 1 的 fd 0/1/2。
2. init fork 出的服务继承这三个 fd。
3. `cout` 最终调 `write(1, …)`，落到 `/dev/console` 打开的文件上。
4. 该文件背后是同一个串口驱动，字节进 UART，QEMU 的 `-serial stdio` 把它接到宿主终端。

## 源码作证

`console=` 的认领函数。它不做任何输出，只往表里登记一项；真正的输出端要等驱动来认领：

```c
 */
static int __init console_setup(char *str)
{
	char buf[sizeof(console_cmdline[0].name) + 4]; /* 4 for "ttyS" */
	char *s, *options, *brl_options = NULL;
	int idx;

	/*
	 * console="" or console=null have been suggested as a way to
	 * disable console output. Use ttynull that has been created
	 * for exactly this purpose.
	 */
	if (str[0] == 0 || strcmp(str, "null") == 0) {
		__add_preferred_console("ttynull", 0, NULL, NULL, true);
```

`K:kernel/printk/printk.c`:2395-2408。

PID 1 的 fd 来源。注释明说 this should never fail——一旦失败，fd 0/1/2 就没着落：

```c

/* Open /dev/console, for stdin/stdout/stderr, this should never fail */
void __init console_on_rootfs(void)
{
	struct file *file = filp_open("/dev/console", O_RDWR, 0);

	if (IS_ERR(file)) {
		pr_err("Warning: unable to open an initial console.\n");
		return;
	}
	init_dup(file);
	init_dup(file);
	init_dup(file);
	fput(file);
}

```

`K:init/main.c`:1575-1590。

那这个节点从哪来？归档里没有它也能打开——devtmpfs 线程负责把设备节点建出来。它的初始化：造一个 devtmpfs 实例并拉起 kdevtmpfs 线程：

```c
/*
 * Create devtmpfs instance, driver-core devices will add their device
 * nodes here.
 */
int __init devtmpfs_init(void)
{
	char opts[] = "mode=0755";
	int err;

	mnt = vfs_kern_mount(&internal_fs_type, 0, "devtmpfs", opts);
	if (IS_ERR(mnt)) {
		printk(KERN_ERR "devtmpfs: unable to create devtmpfs %ld\n",
				PTR_ERR(mnt));
		return PTR_ERR(mnt);
	}
	err = register_filesystem(&dev_fs_type);
	if (err) {
		printk(KERN_ERR "devtmpfs: unable to register devtmpfs "
		       "type %i\n", err);
		return err;
	}

	thread = kthread_run(devtmpfsd, &err, "kdevtmpfs");
```

`K:drivers/base/devtmpfs.c`:448-470。

kdevtmpfs 启动时的「乾坤大挪移」：在自己私有命名空间里把 devtmpfs 覆盖挂到自己根上，再借 `/..` 穿回底下的初始根并 chroot 过去——从此这个线程的根就是初始根文件系统：

```c

static noinline int __init devtmpfs_setup(void *p)
{
	int err;

	err = ksys_unshare(CLONE_NEWNS);
	if (err)
		goto out;
	err = init_mount("devtmpfs", "/", "devtmpfs", MS_SILENT, NULL);
	if (err)
		goto out;
	init_chdir("/.."); /* will traverse into overmounted root */
	init_chroot(".");
out:
	*(int *)p = err;
	return err;
```

`K:drivers/base/devtmpfs.c`:414-429。

设备注册事件到来时，建节点的实现在这里——`kern_path_create` + `vfs_mknod`，工作目录就是初始根：

```c

static int handle_create(const char *nodename, umode_t mode, kuid_t uid,
			 kgid_t gid, struct device *dev)
{
	struct dentry *dentry;
	struct path path;
	int err;

	dentry = kern_path_create(AT_FDCWD, nodename, &path, 0);
	if (dentry == ERR_PTR(-ENOENT)) {
		create_path(nodename);
		dentry = kern_path_create(AT_FDCWD, nodename, &path, 0);
	}
	if (IS_ERR(dentry))
		return PTR_ERR(dentry);

	err = vfs_mknod(&init_user_ns, d_inode(path.dentry), dentry, mode,
			dev->devt);
```

`K:drivers/base/devtmpfs.c`:206-223。

## 对照你做过的实验

实验：把归档里的 console 节点删掉（探针版 init 会自己尝试 open 并试探 fd 1）。归档条目只剩三项：

```bash
cd /tmp/article_exp/exp04/rootfs
find . -print0 | cpio --null --quiet -o -H newc | gzip -9 -n > /tmp/article_exp/exp04/initramfs_probe.gz
gzip -cd /tmp/article_exp/exp04/initramfs_probe.gz | cpio -it
```

```text
.
init
dev
```

启动后，探针程序（它的第一件事就是 open `/dev/console` 并直写 fd 1）报告：

```text
[    0.909717] Run /init as init process
open(/dev/console) = 3, errno = 11
DIRECT-WRITE-TO-FD1
write(1) = 20, errno = 0
```

归档里明明没有这个节点，`open` 却成功了，fd 1 也可写。而且日志里没有出现 1582 行那句 `Warning: unable to open an initial console`——说明 `console_on_rootfs` 一路成功。节点是 kdevtmpfs 建的：串口/控制台设备注册时，`handle_create` 在初始根里补出了 `/dev/console`。这台内核开着 `CONFIG_DEVTMPFS=y`（且 `CONFIG_DEVTMPFS_MOUNT` 未开——注意后者只影响「自动挂载」，不影响「建节点」）。

宿主机上直视用户态那半条路：

```bash
cd /tmp/article_exp
strace -e trace=write ./exp03/rootfs/init 2>&1 | head -5
```

```text
write(1, "hello from tiny init, pid = 8192\n", 33) = 33
```

`cout` 在宿主机上就是一次 `write(1, …)`。Mini init 在 QEMU 里同样如此，只是 fd 1 的背后从「宿主终端」换成了「串口节点」。

## 对照 Mini

你的 `rootfs/dev/console` 是手工 mknod 出来的字符设备节点（主 5 次 1），cpio 打包时按设备节点类型原样入档，解包时由 `mknod` 原样复原。有了 devtmpfs 这层保底，这个手工节点在「归档里漏了」的情况下也能被补上——但它仍然是好习惯：内核没编 `CONFIG_DEVTMPFS` 时它就是唯一保底（01 记录里 `cpio -itv` 能看到它）。

## 反过来会怎样

- `console=` 漏了：内核日志静默，但用户态输出照常（节点与 fd 链路不经过 printk 表）。实验见 01 篇。
- console 节点拿不到（内核无 devtmpfs 且归档无节点）：用户态静默，内核日志照常——1582 行的警告会成为日志里唯一的提示。
- 两条路同时断（`console=` 漏 + 节点拿不到）：整台机器黑盒，只有 `-serial file:xx.log` 或 gdb 能救你。

## 自测

1. `console=ttyS0` 之后，printk 的字节经过哪几跳到宿主终端？用户态 `cout` 又经过哪几跳？
2. `console_on_rootfs` 失败会打印什么？fd 0/1/2 会怎样？
3. kdevtmpfs 建节点的两个内核函数是什么？它建在哪个文件系统里？
4. `CONFIG_DEVTMPFS` 和 `CONFIG_DEVTMPFS_MOUNT` 各管什么？

## 延伸

真机 Android 弃用 devtmpfs、改用 tmpfs + ueventd 的原因（细粒度权限与 SELinux 标签）——《Android分区与镜像》[第 11 章 11.12 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)和[第 11 章 11.14 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)。
