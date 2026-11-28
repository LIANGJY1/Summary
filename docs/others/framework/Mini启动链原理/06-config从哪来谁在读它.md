# 06 .config 从哪来、谁在读它

> 回答：`.config` 是什么、由谁写；`scripts/config` 改的和 `olddefconfig` 补的分别是什么；驱动为什么必须 `=y` 不能 `=m`。
> 对照：学习记录 01 §5（内核配置与重编）、`docs/内核编译.md`。
> 止步线：讲到配置变成代码为止。Kconfig 语法、menuconfig 交互、构建并行化不讲。

## 一句话结论

`.config` 是对 Kconfig 选项体系的一次快照：每个选项一行，`y`（编进内核）、`m`（编成模块）、不设。`scripts/config` 是个纯文本编辑器，改完文件就完事；`olddefconfig` 是解析器，读快照、补齐所有没写的选项、展开依赖，再生成构建系统真正消费的文件。bzImage 里跑的是 `=y` 的部分——启动早期需要的驱动一旦编成 `m`，就永远等不到被加载的那一天。

## 类比

`Kconfig` 像 manifest + 依赖声明；`.config` 像你在 gradle 里勾选的 build variant 快照。`scripts/config` 是 sed 级别的文本改写（改完不校验）；`olddefconfig` 才是真正的「sync & resolve」——把你没显式写的新选项按默认值补上，把依赖不满足的选项降级。你 01 记录里「编辑 .cpp 文本 ≠ 编译生效」的类比在这里一字不差地成立：改 `.config` 文本 ≠ 配置生效。

## 机制分步

1. 源码树每个目录放 `Kconfig` 文件，声明选项名、类型、依赖、帮助文本。
2. `make xxxconfig` 系列调用 `scripts/kconfig/conf.c` 解析整套 Kconfig。
3. `olddefconfig` 模式：读入 `.config`，对每个「新出现的选项」取默认值，写回 `.config`。
4. 构建系统据此生成 `auto.conf`（给 Make）与 `autoconf.h`（给 C 预处理器，变成 `CONFIG_XXX` 宏）。
5. `=y` 的代码编进 vmlinux；`=m` 的编成 `.ko` 等待加载。

## 源码作证

conf.c 的输入模式枚举与命令行表——`olddefconfig` 是其中一种模式，帮助文本里写明语义「Same as oldconfig but sets new symbols to their default value」：

```c
	allmodconfig,
	alldefconfig,
	randconfig,
	defconfig,
	savedefconfig,
	listnewconfig,
	helpnewconfig,
	olddefconfig,
	yes2modconfig,
	mod2yesconfig,
};
static enum input_mode input_mode = oldaskconfig;
static int input_mode_opt;
...
	{"listnewconfig", no_argument,       &input_mode_opt, listnewconfig},
	{"helpnewconfig", no_argument,       &input_mode_opt, helpnewconfig},
	{"olddefconfig",  no_argument,       &input_mode_opt, olddefconfig},
	{"yes2modconfig", no_argument,       &input_mode_opt, yes2modconfig},
	{"mod2yesconfig", no_argument,       &input_mode_opt, mod2yesconfig},
	{NULL, 0, NULL, 0}
};
```

`K:scripts/kconfig/conf.c`:28-40,694-700。

选项声明。`DEVTMPFS` 的帮助文本末段一句话点透了它的定位：「In very limited environments, it may provide a sufficient functional /dev without any further help」——04 篇的实验正是这句话的实证：

```c
config DEVTMPFS
	bool "Maintain a devtmpfs filesystem to mount at /dev"
	help
	  This creates a tmpfs/ramfs filesystem instance early at bootup.
	  In this filesystem, the kernel driver core maintains device
	  nodes with their default names and permissions for all
	  registered devices with an assigned major/minor number.
	  Userspace can modify the filesystem content as needed, add
	  symlinks, and apply needed permissions.
	  It provides a fully functional /dev directory, where usually
	  udev runs on top, managing permissions and adding meaningful
	  symlinks.
	  In very limited environments, it may provide a sufficient
	  functional /dev without any further help. It also allows simple
	  rescue systems, and reliably handles dynamic major/minor numbers.
...
config DEVTMPFS_MOUNT
	bool "Automount devtmpfs at /dev, after the kernel mounted the rootfs"
	depends on DEVTMPFS
	help
	  This will instruct the kernel to automatically mount the
	  devtmpfs filesystem at /dev, directly after the kernel has
	  mounted the root filesystem. The behavior can be overridden
	  with the commandline parameter: devtmpfs.mount=0|1.
	  This option does not affect initramfs based booting, here
```

`K:drivers/base/Kconfig`:31-45,50-58。

initramfs 的开关。没有这一项，`-initrd` 传什么都会被无视：

```c
config BLK_DEV_INITRD
	bool "Initial RAM filesystem and RAM disk (initramfs/initrd) support"
	help
	  The initial RAM filesystem is a ramfs which is loaded by the
	  boot loader (loadlin or lilo) and that is mounted as root
	  before the normal boot procedure. It is typically used to
	  load modules needed to mount the "real" root file system,
	  etc. See <file:Documentation/admin-guide/initrd.rst> for details.

```

`K:init/Kconfig`:1333-1341。

## 对照你做过的实验

实验一：`scripts/config` 只动文本。用 `--file` 指向副本，真实 `.config` 不受影响：

```bash
cd /tmp/article_exp
cp /home/liang/Project/AAOS13_kernel/common/.config config_demo
/home/liang/Project/AAOS13_kernel/common/scripts/config --file config_demo -e TEST_FOO -d WERROR
diff <(grep -E "WERROR|TEST_FOO" config_demo) <(grep -E "WERROR|TEST_FOO" /home/liang/Project/AAOS13_kernel/common/.config)
```

```text
< CONFIG_TEST_FOO=y
# CONFIG_WERROR is not set
CONFIG_TEST_FOO=y
```

副本里多了 `CONFIG_TEST_FOO=y`，`WERROR` 从 `=y` 变成「not set」。注意 `TEST_FOO` 是个根本不存在的选项——`scripts/config` 不查 Kconfig，写进去就完事，这正是它与 `olddefconfig` 的本质区别。下一步跑 `olddefconfig` 时这个孤儿行会被清掉。

实验二：这台内核的关键配置项。你 Mini 启动链的每一环都对应一行 `=y`：

```bash
cd /home/liang/Project/AAOS13_kernel/common
grep -E "^CONFIG_(VIRTIO_PCI|VIRTIO_BLK|EXT4_FS|DEVTMPFS|BLK_DEV_INITRD|BLK_DEV_RAM|UNIX)=" .config
```

```text
CONFIG_BLK_DEV_INITRD=y
CONFIG_UNIX=y
CONFIG_DEVTMPFS=y
CONFIG_BLK_DEV_RAM=y
CONFIG_VIRTIO_BLK=y
CONFIG_VIRTIO_PCI=y
CONFIG_EXT4_FS=y
```

`VIRTIO_PCI/BLK` 让 `-drive` 的虚拟盘变成 `/dev/vda`（09 篇），`EXT4_FS` 让 mount 能认它（10 篇），`DEVTMPFS` 补设备节点（04 篇），`BLK_DEV_INITRD` 让 `-initrd` 生效（03 篇），`UNIX` 让 Unix 域套接字存在（23 篇起）。

## 对照 Mini

你 01 记录里的四连坑全部发生在「配置→构建」的交界：陈旧依赖、新 GCC 警告 × `CONFIG_WERROR`、pahole BTF 校验、缺 lz4。它们与本文的关系：`WERROR` 是个普通 Kconfig 选项（实验一里刚把它关掉过），关掉后警告不再拦构建——你当时就是用 `-d WERROR` 绕的。

## 反过来会怎样

- 把 `VIRTIO_BLK` 编成 `=m`：bzImage 阶段没有模块加载机制（init 还没跑，没人 insmod），`/dev/vda` 永远不出现，Mini 的 `mount("/dev/vda")` 报 errno 2——12 篇会把这个错误现场完整重现。
- 只跑 `scripts/config -e` 不跑 `olddefconfig`：新增选项能进 `.config`，但依赖它的其他选项不会自动更新，且孤儿行会一直留在文件里；构建系统读到的 `auto.conf` 是上次生成的旧值。
- `CONFIG_CMDLINE`（01 篇实验三里那行兜底参数）也是这样一条普通配置：`=y` 才有内置命令行。

## 自测

1. `scripts/config -e FOO` 之后不跑 olddefconfig，构建产物里 FOO 生效吗？为什么？
2. `=y` 和 `=m` 的代码分别去了哪里？对 Mini 的启动链来说，哪些选项不允许是 `=m`？
3. `olddefconfig` 的「old」指什么、「def」指什么？（对着 conf.c 帮助文本答）
4. 你启动链上七个 `=y` 选项各自支撑哪一环？

## 延伸

AAOS 构建期的分区归属与镜像元数据是同一套「配置快照→展开依赖→生成产物」思路的放大版——《Android分区与镜像》第 4 章。
