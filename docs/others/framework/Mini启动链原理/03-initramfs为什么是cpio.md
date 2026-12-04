# 03 initramfs 为什么是 cpio

> 回答：第一个根为什么用归档不用磁盘镜像；内核怎么把归档变成根目录；newc 格式的头长什么样。
> 对照：学习记录 01 §3（initramfs 制作与检查）、02 §3（system.img 制作）。
> 止步线：讲到逐条目铺进 ramfs 为止。压缩算法识别的细节、硬链接处理不讲。

## 一句话结论

内核在能挂载任何文件系统之前就需要一个根，这个根只能由内核自己「凭空」造出来：先造一个纯内存的 ramfs，再把 cpio 归档逐条目铺进去。cpio 的 newc 格式被选中是因为它的头是纯 ASCII 十六进制、自描述、不依赖字节序，内核只用 110 字节就能解析每个条目。

## 类比

cpio 归档像「自提快递」：内核是收件人，拆包后把每件物品按面单路径摆进自己的房间（ramfs）。ext4 镜像则是「整间带家具的屋子」——必须先有搬运工（块设备驱动 + 文件系统驱动）把屋子接进门（挂载），而搬运工此刻还没上岗。这正是你在 Mini 里「rootfs/ 打 cpio、system_root/ 打 ext4」的原因。

## 机制分步

1. `populate_rootfs` 作为 rootfs 级 initcall 在合适时机被调用。
2. 它把实际工作 `do_populate_rootfs` 扔给异步调度域，随即开用户态助手。
3. 解包器 `unpack_to_rootfs` 先准备一个 110 字节的头缓冲。
4. 每个条目读 110 字节头，校验魔数 `070701`。
5. 按头的字段建目录、建设备节点、写文件内容，再到下一条目。
6. 全部铺完后，初始根 = 归档内容的镜像，`/init` 就在根上。

## 源码作证

入口。`rootfs_initcall(populate_rootfs)` 是注册语句本身——initcall 机制一句话：编译期把函数地址排进一个段，内核启动时按段顺序逐个调用。`initramfs_async` 默认开，所以你日志里它的时间戳很早：

```c
static int __init populate_rootfs(void)
{
	initramfs_cookie = async_schedule_domain(do_populate_rootfs, NULL,
						 &initramfs_domain);
	usermodehelper_enable();
	if (!initramfs_async)
		wait_for_initramfs();
	return 0;
}
rootfs_initcall(populate_rootfs);
```

`K:init/initramfs.c`:727-736。

解包器本体。110 这个数字马上会变成你实验里数出来的头长度：

```c
static char * __init unpack_to_rootfs(char *buf, unsigned long len)
{
	long written;
	decompress_fn decompress;
	const char *compress_name;
	static __initdata char msg_buf[64];

	header_buf = kmalloc(110, GFP_KERNEL);
	symlink_buf = kmalloc(PATH_MAX + N_ALIGN(PATH_MAX) + 1, GFP_KERNEL);
	name_buf = kmalloc(N_ALIGN(PATH_MAX), GFP_KERNEL);

	if (!header_buf || !symlink_buf || !name_buf)
		panic_show_mem("can't allocate buffers");
```

`K:init/initramfs.c`:464-476。

魔数校验。旧式 bin 格式（魔数 `070707`）被显式点名拒绝，其他不认识的魔数一律「no cpio magic」：

```c

static int __init do_header(void)
{
	if (memcmp(collected, "070707", 6)==0) {
		error("incorrect cpio method used: use -H newc option");
		return 1;
	}
	if (memcmp(collected, "070701", 6)) {
		error("no cpio magic");
		return 1;
	}
	parse_header(collected);
```

`K:init/initramfs.c`:257-268。

压缩流开头也不是合法归档时的报错——这就是你 bin 格式实验里看到的另一条路：

```c
			}
		} else
			error("invalid magic at start of compressed archive");
		if (state != Reset)
			error("junk at the end of compressed archive");
		this_header = saved_offset + my_inptr;
```

`K:init/initramfs.c`:510-515。

## 对照你做过的实验

实验一：手工打包并逐字节读头。第一条目是 `.`（根目录本身）：

```bash
cd /tmp/article_exp/exp03/rootfs
find . -print0 | cpio --null --quiet -o -H newc > /tmp/article_exp/exp03/plain.cpio
head -c 110 /tmp/article_exp/exp03/plain.cpio | od -A d -t x1z
```

```text
0000000 30 37 30 37 30 31 30 33 31 34 30 34 33 45 30 30  >0707010314043E00<
0000016 30 30 34 31 46 44 30 30 30 30 30 33 45 38 30 30  >0041FD000003E800<
0000032 30 30 30 33 45 38 30 30 30 30 30 30 30 33 36 42  >0003E8000000036B<
0000048 30 39 41 43 42 42 30 30 30 30 30 30 30 30 30 30  >09ACBB0000000000<
0000064 30 30 30 31 30 33 30 30 30 30 30 30 30 34 30 30  >0001030000000400<
0000080 30 30 30 30 30 30 30 30 30 30 30 30 30 30 30 30  >0000000000000000<
0000096 30 30 30 30 30 32 30 30 30 30 30 30 30 30        >00000200000000<
0000110
```

110 字节，全部是 ASCII 字符——每 8 个字符是一个十六进制字段：

| 字节位 | 字段 | 本条目值 | 含义 |
| --- | --- | --- | --- |
| 0-5 | magic | 070701 | newc 格式标识 |
| 6-13 | ino | 0314043E | 打包时源文件的 inode 号 |
| 14-21 | mode | 000041FD | 八进制 40755，目录 rwxr-xr-x |
| 22-29 | uid | 000003E8 | 十六进制 3E8 = 1000（你的 uid） |
| 30-37 | gid | 000003E8 | 1000 |
| 38-45 | nlink | 00000003 | 目录链接数 |
| 46-53 | mtime | 6B09ACBB | 打包时刻的时间戳 |
| 54-61 | filesize | 00000000 | 目录内容不在头里，为 0 |
| 94-101 | namesize | 00000002 | 名字 "." 加结尾 NUL 共 2 字节 |
| 102-109 | check | 00000000 | 恒 0 |

头后面紧跟名字 `.` 与 NUL，再按 4 字节对齐排文件数据。`mode`、`uid` 这些字段直接就是内核建条目时用的实参——解包器不需要任何额外配置。

实验二：故意用错格式。默认打包是旧式 bin 格式（魔数 `c7 71`，二进制）：

```bash
cd /tmp/article_exp/exp03/rootfs
find . -print0 | cpio --null --quiet -o | gzip -9 -n > /tmp/article_exp/exp03/initramfs_bin.gz
gzip -cd /tmp/article_exp/exp03/initramfs_bin.gz | head -c 8 | od -A n -t x1
```

```text
 c7 71 04 03 3e 04 fd 41
```

拿它启动，内核先说「不是 initramfs，看起来像 initrd」，回退到磁盘根路线，然后 panic：

```text
[    0.612669] rootfs image is not initramfs (no cpio magic); looks like an initrd
[    0.822209] Kernel panic - not syncing: VFS: Unable to mount root fs on unknown-block(0,0)
```

`c7 71` 既不是 `070701` 也不是内核认识的压缩算法签名，`unpack_to_rootfs` 探测失败——正是 510-515 行那条报错路径。

实验三：正确格式的对照启动，同一份 rootfs 换 `-H newc` 打包：

```text
[    0.673166] Trying to unpack rootfs image as initramfs...
[    0.907555] Run /init as init process
hello from tiny init, pid = 1
```

同一个内核、同一份内容，只有归档格式不同，命运完全不同。

## 对照 Mini

Mini 的两条打包命令正好对应两种容器：rootfs/ 走 cpio（一次性拆包），system_root/ 走 mkfs.ext4（可挂载、可反复读写）：

```bash
(cd rootfs && find . -print0 | cpio --null --quiet -o -H newc | gzip -9 -n > ../build/initramfs.cpio.gz)
```

`M:docs/学习记录/01-initramfs启动与内核重编.md`:77-77。

```bash
mkfs.ext4 -d system_root -L system build/system.img 64M
```

`M:docs/学习记录/02-双ELF与system镜像.md`:139-139。

## 反过来会怎样

- 用 `-H newc` 之外的所有 cpio 变体都不行——内核解包器只认 `070701`/`070702` 两种魔数，`070707` 还有专门的报错文案。
- 字段用 ASCII 十六进制是有代价的：110 字节里信息密度很低。换来的是跨字节序、跨工具的自描述性，以及对一个「一次性解包器」来说足够低廉的解析成本。
- 如果内核没编 `CONFIG_BLK_DEV_INITRD`，`-initrd` 传什么都不会被展开——这个开关见 06 篇。

## 自测

1. 为什么第一个根不能直接用 ext4 镜像？（提示：挂载依赖什么，挂载依赖链的第一环是什么）
2. newc 头的 `mode` 字段 `000041FD` 换成八进制是多少？它对应 `ls -l` 里的什么？
3. `070707` 和 `c7 71` 两种错法报的错一样吗？分别停在内核哪一行？
4. `-H newc` 里的 new 和 c 分别指什么？

## 延伸

AAOS 的 ramdisk 也是 newc 格式，内容由构建系统按模块依赖生成。见《Android 分区与镜像》的[第 7 章 引导镜像](../Android分区与镜像/02-构建篇/07-AVB校验与镜像签名.md)与[第 5 章 构建产物](../Android分区与镜像/02-构建篇/05-模块归属与分区暂存.md)。
