# 第 8 章 Fastboot 线刷与槽位：镜像怎样写进分区

你刚编好一份新的 `system.img`，把车机重启进 Bootloader，自信地敲下 `fastboot flash system system.img`，终端却迎头甩回一段报错：

```text
The partition you are trying to flash is dynamic, and should be flashed via fastbootd.
Please run:
    fastboot reboot fastboot
And try again.
```

为什么刷 `boot.img`、`vendor_boot.img` 时 Bootloader 爽快地秒刷完成，唯独刷 `system.img`、`vendor.img` 时必须多绕一步重启进 `fastbootd`？`fastboot` 终端里滚动的 `Sending 'system' (1/4)` 与 `Writing 'system'` 背后又在发生什么？

从本章起，时间轴进入**第三卷·烧录与升级篇（T2）**——把第二卷（第 5–7 章）构建好的可信镜像真正写进设备存储。写进设备有两条主路：开发与产线阶段的 **Fastboot 线刷**（本章），以及交付用户后的 **OTA / Virtual A/B 升级**（第 9 章）。理解本章，你不仅能一眼看穿刷机报错是卡在传输、模式还是落盘，还能为第 9 章的 A/B 槽位切换打好基础。

---

## 8.1 设计动机：为什么需要 Bootloader Fastboot 与 `fastbootd` 两种模式

早期的 Android 设备，每个系统分区都在 GPT 分区表里占着一段连续的物理 LBA 区间。Bootloader 只需要极简的存储驱动，按分区名查 GPT 起始扇区，把 USB 收到的字节顺序写进去即可。

但第 1 章介绍的**动态分区（Dynamic Partitions）**打破了这个前提：`system`、`vendor`、`product` 不再是独立物理分区，而是封装在单个 `super` 物理分区里的逻辑分区，它们的存储区间（extents）可能横跨 `super` 内多个不连续的片段，且每次编译尺寸都可能变化。如果把复杂的 `liblp` 元数据解析、分区扩容重排以及 Linux `device-mapper` 逻辑全部塞进每家 SoC 厂商各自维护的 Bootloader 里，既臃肿又极难统一维护。

Android 的解法非常干净：**把动态分区的刷写权上移到 Linux 用户态，拆出 `fastbootd`**。

| 维度 | Bootloader Fastboot | 用户态 `fastbootd` |
| --- | --- | --- |
| 运行环境 | 芯片厂 Bootloader（裸机/极简固件） | Recovery 的 Linux 用户态（`/system/bin/fastbootd`，SELinux 域 `u:r:fastbootd:s0`） |
| 存储能力 | 仅懂 GPT 物理分区 | 拥有完整内核、`liblp` 与 `device-mapper`，能解析并 resize `super` 逻辑分区 |
| 模式识别 | `getvar is-userspace` 返回 `no` 或不支持 | `getvar is-userspace` 无条件返回 `yes` |
| 适用分区 | 独立物理分区（`boot`、`vendor_boot`、`vbmeta`、`super` 整刷） | 动态逻辑分区（`system`、`vendor`、`product`、`system_ext`）及 `update-super` |

主机侧在 `system/core/fastboot/fastboot.cpp` 中内置了防呆保护：`should_flash_in_userspace()` 读取本地 `$ANDROID_PRODUCT_OUT/super_empty.img` 里的 `liblp` 元数据，确认目标分区在动态分区清单中。只要同时满足**"目标是动态分区"+"当前 `is-userspace != yes`"+"未加 `--force`"**三个条件，主机就直接拒绝刷写，并提示执行 `fastboot reboot fastboot`。

执行模式切换时，主机调用 `reboot_to_userspace_fastboot()`：发送 `reboot-fastboot`（或由 Bootloader 往 `misc` 分区 BCB 写入 `boot-fastboot` 通知 Recovery 拉起 `fastbootd` 服务），释放旧 USB transport，等待设备重新枚举后重连，验证 `is-userspace == yes`，同时把缓存的 `max-download-size` 重置为 `-1`（因为 Bootloader 与 `fastbootd` 的接收缓冲区上限往往不同）。

---

## 8.2 Fastboot 协议：三步交互与响应语义

Fastboot 协议运行在 USB Bulk 端点之上，设计极其精简：命令最长 64 字节（`FB_COMMAND_SZ`），响应最长 256 字节（`FB_RESPONSE_SZ`）。无论刷写什么分区，底层都是**"声明长度 → 传输字节 → 执行落盘"**三步交互（封装于主机侧 `FastBootDriver::FlashPartition`）：

```mermaid
sequenceDiagram
    participant Host as 主机 fastboot 客户端
    participant Dev as 设备 (Bootloader / fastbootd)
    Note over Host: 预检 getvar is-userspace 与 is-logical，逻辑分区先发 resize
    Host->>Dev: download:00100000 (8位十六进制长度)
    Dev-->>Host: DATA00100000 (缓冲区就绪)
    Host->>Dev: 原始/稀疏镜像字节流 (0x100000 字节)
    Dev-->>Host: OKAY (第 1 个 OKAY: 传输完成 -> Sending 结束)
    Host->>Dev: flash:system_a
    Dev-->>Host: INFO... (慢介质写入期间发心跳, 重置 30s 超时)
    Dev-->>Host: OKAY (第 2 个 OKAY: 落盘完成 -> Writing 结束)
```

设备的响应严格以四个 4 字节前缀开头（解析见 `system/core/fastboot/fastboot_driver.cpp` 中的 `HandleResponse`）：

- **`DATA<8位十六进制>`**：设备已分配好接收缓冲区，准备接收指定长度字节流。
- **`OKAY<可选消息>`**：当前命令成功。注意 `Sending` 阶段收到的第一个 `OKAY` 仅代表 USB 传完，`Writing` 阶段收到的第二个 `OKAY` 才代表真正落盘。
- **`FAIL<错误原因>`**：命令失败，终端打印为 `FAILED (remote: '...')`。
- **`INFO<进度文本>`**：设备在慢介质（如大块擦写）期间发送的中间日志；主机每收到一条 `INFO` 就会**重置 30 秒超时计时器**，防止被误判为断连。

---

## 8.3 主机与设备分工：Resize、分片、Footer 搬移与 `DONT_CARE` 拼接

一次看似简单的 `fastboot flash system system.img`，主机与设备之间其实完成了一套严密的协同处理：

### 主机侧的五项准备（`system/core/fastboot/fastboot.cpp`）

1. **槽位展开**：未指定后缀时，通过 `getvar current-slot` 自动解析当前活跃槽（如 `system` → `system_a`）；传 `--slot=all` 则展开为 `_a` 与 `_b` 逐个刷写。
2. **计算真实展开长度**：在 `load_buf_fd()` 中，若检测到镜像是 Android sparse 格式（第 6 章），调用 `sparse_file_len()` 算出展开后的完整逻辑字节数 `image_size`，而不是直接拿压缩后的文件大小去比对分区容量。
3. **逻辑分区预扩容（`resize`）**：`do_flash()` 通过 `getvar is-logical:<name>` 确认目标是逻辑分区后，先向 `fastbootd` 发送 `resize-logical-partition:<name>:<image_size>`，由 `fastbootd` 借助 `liblp` 在 `super` 元数据中重划 extent。独立物理分区大小由 GPT 固定，跳过此步。
4. **AVB Footer 搬移与 Verity 改写**：在 `flash_buf()` 中，对 `boot`/`init_boot` 分区调用 `copy_avb_footer()`——因为镜像文件常小于物理分区，而 Bootloader 只从**物理分区末尾**查找 AVB footer，必须把镜像尾部的 footer 搬移对齐到分区末尾；若用户指定了 `--disable-verity` 或 `--disable-verification`，主机还会直接改写待刷 `vbmeta` 缓冲区里的标志位。
5. **稀疏分片（Resparse）**：设备的接收缓冲区有限（通过 `getvar max-download-size` 查询，或主机用 `-S` 指定）。当镜像体积超过该限额时，主机调用 `libsparse` 把大镜像切成多片可独立定位的稀疏片段，逐片循环执行 `download + flash`——这就是终端里看到 `Sending sparse 'system' 1/4`、`2/4` 的由来。

### 设备侧的落盘细节（`system/core/fastboot/device/flashing.cpp`）

`fastbootd` 收到 `flash` 后按四步落盘：

1. **直写打开**：物理分区打开 `/dev/block/by-name/<name>`，逻辑分区打开映射后的 `/dev/block/dm-N`，统一使用 `O_WRONLY | O_DIRECT` 绕过页缓存直写存储；非 `user` 构建还会自动执行 `WipeOverlayfsForPartition()`，清掉旧的 `adb remount` overlayfs 上层，防止旧叠加层遮蔽新刷入的系统。
2. **容量与 Footer 兜底**：数据超分区容量直接返回 `-EOVERFLOW`；对 `boot`/`init_boot` 同样在设备侧做一次 `CopyAVBFooter`。
3. **按魔数分派与 `DONT_CARE` 拼接**：`FlashBlockDevice()` 先 `lseek64` 回到分区偏移 0，检查前 4 字节是否为 `SPARSE_HEADER_MAGIC`（`0xed26ff3a`）。如果是稀疏格式，调用 `sparse_file_callback()` 逐段写入：

```cpp
// system/core/fastboot/device/flashing.cpp
int WriteCallback(void* priv, const void* data, size_t len) {
    PartitionHandle* handle = reinterpret_cast<PartitionHandle*>(priv);
    if (!data) {  // 遇到 DONT_CARE 段，只推进偏移不写数据
        return lseek64(handle->fd(), len, SEEK_CUR) >= 0 ? 0 : -errno;
    }
    return FlashRawDataChunk(handle, reinterpret_cast<const char*>(data), len);
}
```

正是这三行代码揭开了第 6 章埋下的伏笔：**每个分片都会从分区偏移 0 开始解析，但它把自己负责区间之外的区域编码成了 `DONT_CARE`**。设备遇到 `DONT_CARE` 只 `lseek64` 跳过、不动原有字节，于是前几个分片写入的数据得以完好保留，多个分片最终无缝拼成完整镜像。最后调用 `sync()` 确保数据落盘。

而在整机刷写（`fastboot flashall` / `fastboot update`）时，主机还会先下载 `super_empty.img` 并发送 `update-super:<super>` 命令：`fastbootd` 解析新的 `liblp` 元数据重写 `super` 逻辑分区表（非 `wipe` 模式下会自动保留另一槽的分区数据，同时排除 COW 组与 `scratch`），随后再逐个刷入各逻辑分区。

---

## 8.4 A/B 槽位与 `misc` 分区

现代 Android / 车机普遍采用 **A/B 双槽位**（`_a` 与 `_b`），将"当前运行的系统"与"下次计划启动的系统"物理或逻辑隔离。支撑 Bootloader、Recovery 与 Android 系统三方跨重启通信的共享信箱，正是小巧但至关重要的 **`misc` 分区**。

AOSP 在 `bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h` 中硬编码了 `misc` 分区前 64 KiB 的布局约定（三方共享，不可随意改动偏移）：

| 偏移 | 大小 | 用途 | 主要读写方 |
| --- | --- | --- | --- |
| `0 KiB` | `2 KiB` | **`bootloader_message`（BCB，引导控制块）** | Bootloader / Recovery / 系统 |
| `2 KiB` | `14 KiB` | Vendor 私有空间（AOSP 默认将 A/B 选槽控制结构放于此偏移处） | Bootloader / BootControl HAL |
| `16 KiB` | `16 KiB` | A/B 设备的 wipe package 数据 | `uncrypt` / Recovery |
| `32 KiB` | `32 KiB` | 系统空间（存放 Virtual A/B 合并状态 `misc_virtual_ab_message`） | 系统 / `update_engine` |

其中位于偏移 0 的 2048 字节 **BCB**（`struct bootloader_message`）包含五个字段：`command[32]`（如 `"boot-recovery"`、`"boot-fastboot"`）、`status[32]`、`recovery[768]`（Recovery 命令行参数）、`stage[32]` 与 `reserved[1184]`。你在开机状态下敲下 `adb reboot fastboot`，本质上就是系统往 BCB 的 `command` 写入 `"boot-fastboot"` 后重启；Bootloader 读到后引导进 Recovery，Recovery 检测到该命令便拉起 `fastbootd`，并在工作结束时清掉 BCB。

槽位机制对线刷有三项直接约束：
- **指定或切换活跃槽**：`fastboot set_active a` 修改 `misc` 中的槽位优先级，下次重启生效；`fastboot flash --slot=other system` 可只刷非活跃槽。
- **快照合并期保护**：设备若处于 Virtual A/B 的 `snapshotted` 或 `merging` 状态（通过 `fastboot getvar snapshot-update-status` 查看），`fastbootd` 会主动拒绝普通 `flash` 写入 `userdata`、`metadata`、`misc` 等受保护分区，防止破坏尚未合并的 COW 快照（第 9 章）。

---

## 8.5 实战排查与避坑指南

### 场景 1：刷 `system`/`vendor` 报错提示进入 `fastbootd`，或 `reboot fastboot` 后设备失联

- **现象**：在 Bootloader 下执行 `fastboot flash system` 被拒；执行 `fastboot reboot fastboot` 后主机一直卡在 `< waiting for any device >`。
- **根因**：① 动态分区必须由用户态 `fastbootd` 刷写；② 卡在等待设备通常是 Recovery 镜像损坏/缺失导致 `fastbootd` 没起来，或主机 udev 规则未识别 Recovery/fastbootd 阶段的 USB PID。
- **排查命令**：
  ```bash
  # 确认当前所处模式与动态分区属性
  fastboot getvar is-userspace
  fastboot getvar is-logical:system_a
  lsusb | grep -i google   # 检查 USB 设备是否已重新枚举
  ```
- **解法**：先在 Bootloader 模式下重刷正常的 `boot`/`vendor_boot`/`recovery`（视板级布局而定）确保能进 `fastbootd`；Linux 主机检查 `/etc/udev/rules.d/` 权限规则。切勿对逻辑分区盲目加 `--force` 试图在 Bootloader 硬刷。

### 场景 2：刷写大镜像报 `Not enough space to resize partition`

- **现象**：`fastbootd` 执行 `resize-logical-partition` 时返回 `FAILED (remote: 'Not enough space to resize partition')`。
- **根因**：① 新编出的 `system.img` 加上同组其他逻辑分区（`vendor`、`product`、`system_ext`）总大小超过了 `super` 分区组（group）上限；② 设备曾执行过 `adb remount` 创建了占空间的 `scratch` 分区，或残留了另一槽/未合并的 Virtual A/B COW 快照。
- **排查命令**：
  ```bash
  fastboot getvar snapshot-update-status
  fastboot getvar all 2>&1 | grep -E "partition-size|super|slot"
  ```
- **解法**：若存在未完成快照先执行 `fastboot snapshot-update cancel`；若存在残留 `scratch` 分区执行 `fastboot delete-logical-partition scratch`（或 `fastboot update` / `flashall` 重新走 `update-super`）；若确实超 `super` 容量，则需精简镜像或调整板级 `BOARD_SUPER_PARTITION_GROUPS` 限额。

### 场景 3：刷完 `system.img` 却发现设备里跑的还是旧文件

- **现象**：`fastboot flash system` 两次 `OKAY` 都成功了，重启后旧配置或旧 APK 依然生效。
- **根因**：① 刷错了槽位（例如当前运行在 `_b`，但手动指定刷了 `system_a` 且未切槽）；② 仅修改并刷入了 `system.img`，但忘记旧版应用更新已被安装到 `/data/app/`（第 16 章会讲到 `/data` 下的更新版会覆盖 `/system` 预置版）。
- **排查命令**：
  ```bash
  fastboot getvar current-slot
  adb shell pm path com.android.car   # 检查 APK 实际加载路径是在 /system 还是 /data
  ```
- **解法**：核对 `current-slot` 确保刷进当前活跃槽（或 `fastboot set_active` 切槽）；若 `pm path` 指向 `/data/app/`，卸载该应用的更新或双清 `/data`。

---

## 本章核心要点

- **两种模式各司其职**：Bootloader Fastboot 刷独立物理分区；运行在 Recovery 用户态的 `fastbootd`（`is-userspace=yes`）借助 `liblp` 与 `device-mapper` 负责动态逻辑分区刷写与 `update-super`。
- **三步交互定界故障**：`download` → 传输字节（第 1 个 `OKAY`）→ `flash`（第 2 个 `OKAY`）；慢介质靠 `INFO` 报文重置 30 秒超时。
- **主机与设备协同**：主机负责槽位展开、计算稀疏展开长度、先发 `resize`、搬移 `boot` AVB footer 以及按 `max-download-size` 稀疏分片；设备侧用 `O_DIRECT` 直写，并在稀疏回调中用 `lseek64` 跳过 `DONT_CARE` 段实现多分片无损拼接。
- **`misc` 分区是共享信箱**：前 64 KiB 依次承载 BCB（0 KiB）、Vendor/A/B 选槽控制（2 KiB）、wipe package（16 KiB）与 Virtual A/B 状态（32 KiB）。
- **衔接下一章**：线刷解决了开发期接 USB 写分区的问题；设备交付车主后不接线怎样在后台无感升级、失败又怎样自动回退？第 9 章沿着本章的 A/B 槽位与 `misc` 分区，继续展开 OTA 与 Virtual A/B。

---

[← 上一章：第 7 章 AVB 校验与镜像签名](../02-构建篇/07-AVB校验与镜像签名.md) | [返回总目录](../README.md) | [下一章：第 9 章 OTA 与 Virtual A/B 升级 →](09-OTA与VirtualAB升级.md)
