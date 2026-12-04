# 09 /dev/vda 从哪来

> 回答：一块虚拟盘怎么变成可以 mount 的路径；「设备」和「设备节点」是不是一回事；名字 `vda` 是谁起的。
> 对照：学习记录 01 §3（`/dev/console` 节点）、02 §4（virtio 接入）。
> 止步线：讲到节点出现在 /dev 为止。virtio 半虚拟化协议的队列细节不讲。

## 一句话结论

`-drive` 让 QEMU 向内核注册一块 virtio 块设备；驱动 `virtio_blk` 探测到它，给它起名 `vda` 并挂到设备模型上；devtmpfs 随即为它生成设备节点 `/dev/vda`。「设备」是内核登记表里的一条记录（带主次设备号），「节点」是 /dev 下指向上面的目录项——mount 需要的是后者，但真正干活的是前者。

## 类比

设备 ≈ 公司花名册里的员工（内核登记，有工号=设备号）；设备节点 ≈ 工牌（/dev 下的一张卡片，写着对应哪个工号）。mount 只认工牌；没有工牌，员工在岗也刷不开门——12 篇实验一（无盘）报 errno 2 就是「刷不开门」，而不是「没有员工」……不对，那次是真没员工。分辨两者正是本篇的目标之一。

## 机制分步

1. QEMU 启动时向虚拟机声明一块 virtio-blk 磁盘。
2. 内核的 virtio 总线枚举到它，调用 `virtblk_probe`。
3. 驱动给磁盘起名：前缀 `vd` + 编号 → `vda`（第二块就是 `vdb`）。
4. 设置主设备号、次设备号，`device_add_disk` 正式登记。
5. devtmpfs 收到登记事件，在 /dev 下建节点。
6. Mini 的 `mount("/dev/vda", …)` 通过节点找到设备。

## 源码作证

起名与登记。`virtblk_name_format("vd", index, …)` 一行就是「vd + 编号」的出处：

```c
	}
	q = vblk->disk->queue;

	virtblk_name_format("vd", index, vblk->disk->disk_name, DISK_NAME_LEN);

	vblk->disk->major = major;
	vblk->disk->first_minor = index_to_minor(index);
	vblk->disk->minors = 1 << PART_BITS;
...

	/* configure queue flush support */
	virtblk_update_cache_mode(vdev);

	/* If disk is read-only in the host, the guest should obey */
```

`K:drivers/block/virtio_blk.c`:783-790,795-799。

## 对照你做过的实验

实验：给 QEMU 挂两块同样的盘。第一块照常挂载，第二块只注册不使用：

```bash
cd /home/liang/Project/MyProject/Mini_Android
cp build/system.img /tmp/article_exp/exp09_second.img
timeout 45 qemu-system-x86_64 -m 1024 \
  -kernel /home/liang/Project/AAOS13_kernel/common/arch/x86/boot/bzImage \
  -initrd build/initramfs.cpio.gz \
  -append "console=ttyS0,115200n8 8250.nr_uarts=1 rdinit=/init loglevel=8" \
  -drive file=build/system.img,format=raw,if=virtio \
  -drive file=/tmp/article_exp/exp09_second.img,format=raw,if=virtio \
  -display none -serial stdio -monitor none -no-reboot
```

```text
[    1.328900] virtio_blk virtio0: [vda] 131072 512-byte logical blocks (67.1 MB/64.0 MiB)
[    1.339821] virtio_blk virtio1: [vdb] 131072 512-byte logical blocks (67.1 MB/64.0 MiB)
[    1.559204] EXT4-fs (vda): recovery complete
[    1.562397] EXT4-fs (vda): mounted filesystem with ordered data mode.
Mounted /dev/vda at /system, /system/bin/init ready.
```

两块盘、两个名字、两个编号，谁排第一由探测顺序决定。`131072 × 512 B = 64 MiB`，与镜像大小一致。注意 EXT4 那两行只提 `vda`——`vdb` 注册了但没人挂它，ext4 不理会它。

「设备与节点」两层的分辨：日志里的 `[vda]` 是设备层（驱动起的盘名）；Mini 的 `mount("/dev/vda")` 用的是节点层。把 12 篇实验一（去掉 `-drive`）与本篇对照：设备层没登记 → devtmpfs 不会建节点 → mount 找不到节点报 errno 2。两层各自的缺失，报错不同、修法也不同。

## 反过来会怎样

- `-drive` 的 `format=raw` 写错（比如镜像实际是稀疏格式）：QEMU 报错退出，内核根本看不到盘。
- 驱动没编进内核（`CONFIG_VIRTIO_BLK=n`，见 06 篇）：设备层缺席，效果与无盘相同，且日志里不会有任何 virtio_blk 行——排查入口就是这行有没有出现。
- 换 `if=scsi`：设备名变成 `sda`——名字随总线驱动变，节点路径随之变；Mini 把 `/dev/vda` 写死在代码里，正是 15 篇会讲的「写死设备名」的简化。

## 自测

1. `vda` 这个名字的哪一半来自驱动、哪一半来自编号？
2. 「设备」和「设备节点」差在哪？mount 参数里用的是哪一层？
3. 两块盘时第二块叫什么？由什么决定顺序？
4. 无盘时 errno 2 的直接原因是哪一层缺失？

## 延伸

真机用 GPT 分区名和 `by-name` 符号链接定位分区。见《Android 分区与镜像》的[第 3 章 块设备与分区名](../Android分区与镜像/01-基础篇/01-块设备与分区.md)和[第 11 章 11.14 节 ueventd](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)。
