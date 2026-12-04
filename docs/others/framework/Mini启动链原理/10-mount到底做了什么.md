# 10 mount 到底做了什么

> 回答：mount 五个参数里 Mini 用了哪几个；挂载点与镜像内路径怎么拼成运行时路径；Mini 与 Android 10+ 的布局差别在哪。
> 对照：学习记录 02 §3-4（system-as-root 修正与挂载验证）。
> 止步线：讲到「挂载成功、目录树接上」为止。mountflags 逐位、挂载传播、命名空间细节放到 11 篇与 16 篇。

## 一句话结论

mount 的本质是「把一棵已存在的目录树接到另一个目录上」：内核按类型找到文件系统驱动，驱动读镜像的超级块建起目录树，VFS 把这棵树挂在目标目录上，从此那个目录里「原来的内容」被盖住。运行时路径 = 挂载点 + 镜像内路径——你踩过的 `/system/system/bin/init` 坑，就是这个公式里两个坐标系混用的结果。

## 类比

挂载点像预定的展位：布展前它在主场馆里（rootfs 的一个空目录）；布展后整面展墙（镜像的目录树）立在那里，墙上的展品按「展位 + 展墙内的位置」寻址。拆展（umount）后原场馆内容物归原位。

## 机制分步

1. Mini 调 `mount("/dev/vda", "/system", "ext4", 0, nullptr)`。
2. 系统调用入口把五个字符串参数抄进内核。
3. `path_mount` 把 flags 翻译成内部挂载标志。
4. `do_new_mount` 按类型名查驱动注册表（`get_fs_type`）。
5. ext4 的挂载函数 `mount_bdev` 打开块设备、读超级块、调 `ext4_fill_super` 建目录树。
6. VFS 把新树挂到 `/system`，原内容被盖住。

## 源码作证

系统调用入口——Mini 那五个实参对应这里的五个形参，顺序一字不差：

```c
SYSCALL_DEFINE5(mount, char __user *, dev_name, char __user *, dir_name,
		char __user *, type, unsigned long, flags, void __user *, data)
{
	int ret;
	char *kernel_type;
	char *kernel_dev;
	void *options;

```

`K:fs/namespace.c`:3516-3523。

flags 翻译与魔数兼容处理：

```c
int path_mount(const char *dev_name, struct path *path,
		const char *type_page, unsigned long flags, void *data_page)
{
	unsigned int mnt_flags = 0, sb_flags;
	int ret;

	/* Discard magic */
	if ((flags & MS_MGC_MSK) == MS_MGC_VAL)
		flags &= ~MS_MGC_MSK;

	/* Basic sanity checks */
	if (data_page)
		((char *)data_page)[PAGE_SIZE - 1] = 0;

```

`K:fs/namespace.c`:3243-3256。

按类型找驱动。`get_fs_type` 查注册表，查不到直接 `-ENODEV`（12 篇会用到 errno 22 与它的关系）：

```c
static int do_new_mount(struct path *path, const char *fstype, int sb_flags,
			int mnt_flags, const char *name, void *data)
{
	struct file_system_type *type;
	struct fs_context *fc;
	const char *subtype = NULL;
	int err = 0;

	if (!fstype)
		return -EINVAL;

	type = get_fs_type(fstype);
	if (!type)
		return -ENODEV;
```

`K:fs/namespace.c`:2947-2960。

ext4 的驱动入口直接转手 `mount_bdev`——「设备文件系统」的公共路径，打开块设备、读超级块：

```c
static struct dentry *ext4_mount(struct file_system_type *fs_type, int flags,
		       const char *dev_name, void *data)
{
	return mount_bdev(fs_type, flags, dev_name, data, ext4_fill_super);
}
```

`K:fs/ext4/super.c`:6538-6542。

## 对照你做过的实验

实验一：挂载盖住原内容（用户命名空间，无需 sudo）：

```bash
unshare -Ur -m sh -c '
mkdir -p /tmp/ux_probe
touch /tmp/ux_probe/UNDERLYING
mount -t tmpfs none /tmp/ux_probe
echo "--- 挂载后（UNDERLYING 被盖住）"; ls -A /tmp/ux_probe
grep ux_probe /proc/self/mounts
touch /tmp/ux_probe/ON_TMPFS
umount /tmp/ux_probe
echo "--- 卸载后（UNDERLYING 重现）"; ls /tmp/ux_probe
rm /tmp/ux_probe/UNDERLYING; rmdir /tmp/ux_probe
'
```

```text
--- 挂载后（UNDERLYING 被盖住）
--- 本命名空间的挂载表新增条目
none /tmp/ux_probe tmpfs rw,relatime,uid=1000,gid=1000,inode64 0 0
--- 卸载后（UNDERLYING 重现）
UNDERLYING
```

挂上之后目录「变空」、挂载表多一行；卸载后原文件重现、tmpfs 上的东西消失。Mini 的 `/system` 与此同理：rootfs 里那个 `mkdir("/system")` 建的空目录被 ext4 的树盖住。

实验二：两个镜像的根目录对比——两种布局约定的实物证据：

```bash
debugfs -R 'ls -l /' /home/liang/Project/MyProject/Mini_Android/build/system.img 2>/dev/null
debugfs -R 'ls -l /' /home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64/system.img 2>/dev/null
```

```text
Mini:   lost+found bin etc
AAOS13: lost+found acct apex bin bugreports cache config d data data_mirror debug_ramdisk dev etc init …
```

Mini 的镜像根直接放 `bin/`、`etc/`（内容平铺），AAOS13 的镜像根放的是完整根目录布局（含 `init`、`system/` 等目录与链接）。两种约定都能自洽，但混用就会翻倍路径——Mini 首版把内容放进 `system/` 子目录、又按平铺约定挂到 `/system`，于是 `/system` + 镜像内 `system/bin/init` = `/system/system/bin/init`，errno 2。

## 对照 Mini

Mini 的挂载代码五行，对照上面六步机制：

```cpp
bool DoFirstStageMount() {
    if (mkdir("/system", 0555) == -1 && errno != EEXIST) {
        std::cerr << "Failed to create /system." << std::endl;
        return false;
    }
    if (mount("/dev/vda", "/system", "ext4", 0, nullptr) == -1) {
        std::cerr << "Failed to mount /dev/vda at /system, errno = " << errno << std::endl;
        return false;
    }
    if (access("/system/bin/init", X_OK) == -1) {
        std::cerr << "/system/bin/init not accessible, errno = " << errno << std::endl;
        return false;
    }
    std::cout << "Mounted /dev/vda at /system, /system/bin/init ready." << std::endl;
    return true;
}
```

`M:src/first_stage_mount.cpp`:9-24。

`mount` 第五参数传 `nullptr`（无数据项），第四参数 0（无 flags）；`access(X_OK)` 是挂载后的第一道验收——它读的是「挂载点 + 镜像内路径」拼出来的运行时路径。

## 反过来会怎样

- 目标目录不存在：mount 报 ENOENT——Mini 先 `mkdir("/system")` 且容忍 EEXIST，就是在避开它。
- 类型名写错（`"ext9"`）：`get_fs_type` 查无此驱动，报 ENODEV（19）——注意与「超级块不对」的 EINVAL（22）区分：前者是「没有这个驱动」，后者是「驱动认了但货不对板」。
- AAOS 的做法：镜像根当根用（`mount_point` 为 `/`），不再有「挂载点 + 前缀」的叠加——《Android分区与镜像》[第 6 章 6.2 节](../Android分区与镜像/02-构建篇/06-镜像打包与稀疏格式.md)从暂存目录到镜像。

## 自测

1. mount 之后，挂载点里「原来的内容」去哪了？umount 之后呢？
2. `/system/system/bin/init` 这个错误路径是怎么拼出来的？两种自洽的布局约定分别是什么？
3. ENODEV 和 EINVAL 在挂载流程里分别在哪一步产生？
4. Mini 的五个实参与内核五个形参怎么对上？

## 延伸

《Android 分区与镜像》的[第 2 章 2.12–2.13 节](../Android分区与镜像/01-基础篇/03-挂载与目录树.md)从系统调用入口走读到 `get_fs_type`，[第 11 章 11.12 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)解释第一阶段 `init` 的挂载清单。
