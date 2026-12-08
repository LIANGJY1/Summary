# 第 8 章 Fastboot 线刷与槽位：镜像怎样写进分区

你刚编好一份新的 `system.img`，把车机重启进 Bootloader，自信地敲下 `fastboot flash system system.img`，终端却迎头甩回一段报错：

```text
The partition you are trying to flash is dynamic, and should be flashed via fastbootd.
Please run:
    fastboot reboot fastboot
And try again.
```

（节选；完整报错还有一句 `--force` 提示，见 8.1。）

为什么刷 `boot.img`、`vendor_boot.img` 时 Bootloader 爽快地秒刷完成，唯独刷 `system.img`、`vendor.img` 时必须多绕一步重启进 `fastbootd`？`fastboot` 终端里滚动的 `Sending 'system' (1/4)` 与 `Writing 'system'` 背后又在发生什么？

从本章起，时间轴进入**第三卷·烧录与升级篇（T2）**——把第二卷（第 5–7 章）构建好的可信镜像真正写进设备存储。写进设备有两条主路：开发与产线阶段的 **Fastboot 线刷**（本章），以及交付用户后的 **OTA / Virtual A/B 升级**（第 9 章）。理解本章，你不仅能一眼看穿刷机报错是卡在传输、模式还是落盘，还能为第 9 章的 A/B 槽位切换打好基础。

> **读前检查点**：本章默认你已经知道 [读第 8 章之前：刷机与升级全景](07b-读第8章之前-刷机与升级全景.md) 里的五件事——主机 `fastboot` 与设备端 fastboot 服务的区别、物理分区与逻辑分区、四种运行模式、`misc` 与 BCB、A/B 双槽。任何一条含糊，先回那篇补齐，再读本章。

---

## 8.1 设计动机：为什么需要 Bootloader Fastboot 与 `fastbootd` 两种模式

早期的 Android 设备，每个系统分区都在 GPT 分区表里占着一段连续的物理 LBA 区间。Bootloader 只需要极简的存储驱动，按分区名查 GPT 起始扇区，把 USB 收到的字节顺序写进去即可。

但第 1 章介绍的**动态分区（Dynamic Partitions）**打破了这个前提：`system`、`vendor`、`product` 不再是独立物理分区，而是封装在单个 `super` 物理分区里的逻辑分区，它们的存储区间（extents）可能横跨 `super` 内多个不连续的片段，且每次编译尺寸都可能变化。如果把复杂的 `liblp` 元数据解析、分区扩容重排以及 Linux `device-mapper` 逻辑全部塞进每家 SoC 厂商各自维护的 Bootloader 里，既臃肿又极难统一维护。

先把三个词对齐（前置篇 §1 有实测证据）：**`liblp`** 是读写 `super` 逻辑分区表的库；**extents** 是一个逻辑分区占用的区间列表；**device-mapper** 是内核把一段块区间映射成新块设备（`/dev/block/dm-N`）的框架。Bootloader 是裸机固件，没有 Linux 内核，因此没有 device-mapper，看不到逻辑分区；`fastbootd` 跑在 Linux 用户态，三样都有。这就是两种模式的全部根因。

Android 的解法非常干净：**把动态分区的刷写权上移到 Linux 用户态，拆出 `fastbootd`**。

| 维度 | Bootloader Fastboot | 用户态 `fastbootd` |
| --- | --- | --- |
| 运行环境 | 芯片厂 Bootloader（裸机/极简固件） | Recovery 的 Linux 用户态（`/system/bin/fastbootd`，SELinux 域 `u:r:fastbootd:s0`） |
| 存储能力 | 仅懂 GPT 物理分区 | 拥有完整内核、`liblp` 与 `device-mapper`，能解析并 resize `super` 逻辑分区 |
| 模式识别 | `getvar is-userspace` 返回 `no` 或不支持 | `getvar is-userspace` 无条件返回 `yes` |
| 适用分区 | 独立物理分区（`boot`、`vendor_boot`、`vbmeta`、`super` 整刷） | 动态逻辑分区（`system`、`vendor`、`product`、`system_ext`）及 `update-super` |

主机侧在 `system/core/fastboot/fastboot.cpp` 中内置了防呆保护：`should_flash_in_userspace()` 读取本地 `$ANDROID_PRODUCT_OUT/super_empty.img` 里的 `liblp` 元数据，确认目标分区在动态分区清单中。只要同时满足**"目标是动态分区"+"当前 `is-userspace != yes`"+"未加 `--force`"**三个条件，主机就直接拒绝刷写，并提示执行 `fastboot reboot fastboot`。完整报错原文（含 `--force` 一句）：

```text
fastboot: The partition you are trying to flash is dynamic, and should be flashed via fastbootd. Please run:

    fastboot reboot fastboot

And try again. If you are intentionally trying to overwrite a fixed partition, use --force.
```

`--force` 的含义是"我确认要覆盖一个固定（物理）分区"，跳过这道防呆；对逻辑分区加 `--force` 并不能让 Bootloader 获得它没有的能力，只会把失败推迟到设备端。

执行模式切换时，主机调用 `reboot_to_userspace_fastboot()`：发送 `reboot-fastboot`（或由 Bootloader 往 `misc` 分区 BCB 写入 `boot-fastboot` 通知 Recovery 拉起 `fastbootd` 服务，两条路径的完整时序见前置篇 §3.3），释放旧 USB transport，等待设备重新枚举后重连，验证 `is-userspace == yes`，同时把缓存的 `max-download-size` 重置为 `-1`（因为 Bootloader 与 `fastbootd` 的接收缓冲区上限往往不同）。

这里的 **USB transport** 指主机与设备之间那条 USB 连接对象；**重新枚举**指设备断开后以另一个 USB 设备身份重新出现（Vendor/Product ID 不同），主机必须重新打开连接。本模拟器不向主机暴露 fastboot 的 USB 设备，实测 `fastboot devices` 为空、`getvar` 停在 `< waiting for any device >`——这正是 8.5 场景 1 的现象。

---

## 8.2 Fastboot 协议：三步交互与响应语义

先明确 USB 在这里的位置。你敲的每条 `fastboot` 命令，主机程序都会把它变成字节流，通过那根 USB 数据线送到设备里，设备端服务收到才执行——刷机的每一步对话都跑在 USB 上。两层各管一段：**Fastboot 协议**管"说什么"（`download`、`flash`、`OKAY` 这些命令与应答），**USB** 管"怎么把字节送到对面"。为什么通道是 USB：线刷的定义就是接线（本册开头），而且设备进了 Bootloader/fastbootd 模式后没有网络协议栈、`adb` 也不可用；协议本身并不绑定 USB（换 TCP/UDP 也能跑，见前置篇），线刷场景用的就是 USB。

通道上的镜像字节走 USB 的 **Bulk（批量）传输**。USB 共四种传输类型：控制（配置设备）、中断（小包定时，如键盘）、同步（实时音视频，允许丢弃）、批量（大块数据）。刷镜像的流量"量大、一个字节不能错、慢点无所谓"，正是 Bulk 的设计场景：按大块搬运，带校验，出错重发。

协议本身设计极其精简：命令最长 64 字节（`FB_COMMAND_SZ`），响应最长 256 字节（`FB_RESPONSE_SZ`）。无论刷写什么分区，底层都是**"声明长度 → 传输字节 → 执行落盘"**三步交互（封装于主机侧 `FastBootDriver::FlashPartition`）：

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
- **`INFO<进度文本>`**：设备在慢介质（如大块擦写）期间发送的中间日志；主机每收到一条 `INFO` 就会**重置 30 秒超时计时器**，防止被误判为断连。源码原话：

```cpp
        if (android::base::StartsWith(input, "INFO")) {
            std::string tmp = input.substr(strlen("INFO"));
            info_(tmp);
            add_info(std::move(tmp));
            // We may receive one or more INFO packets during long operations,
            // e.g. flash/erase if they are back by slow media like NAND/NOR
            // flash. In that case, reset the timer since it's not a real
            // timeout.
            start = std::chrono::steady_clock::now();
```

`system/core/fastboot/fastboot_driver.cpp`:485-493。

**为什么是两个 OKAY**：`download` 与 `flash` 是两条独立命令。第一条命令的 OKAY 只确认"字节已进设备内存"，此时闪存上一个字节都没写；第二条命令才触发落盘，它的 OKAY 才确认"写完了"。把两者混为一谈，就会把"传输成功但落盘失败"误判成刷机成功。终端行与协议步骤的对应（示意；时间数字为示意，格式取自 `fastboot.cpp` 的 `%-50s ` 与 `OKAY [%7.3fs]`）：

```text
Sending 'system' (1249832 KB)                      OKAY [  3.210s]   ← download 的 OKAY：传完
Writing 'system'                                   OKAY [  4.876s]   ← flash 的 OKAY：落盘完
Finished. Total time: 8.402s
```

镜像超过设备接收上限时，`Sending` 行会变成分片形式（8.3 节解释分片怎么拼回去）：

```text
Sending sparse 'system' 1/4 (32768 KB)             OKAY [  0.412s]
Writing 'system'                                   OKAY [  0.903s]
Sending sparse 'system' 2/4 (32768 KB)             OKAY [  0.408s]
Writing 'system'                                   OKAY [  0.911s]
```

---

## 8.3 主机与设备分工：Resize、分片、Footer 搬移与 `DONT_CARE` 拼接

本节回答一个问题：`fastboot flash system system.img` 这一条命令，主机和设备各自在忙什么。先把第 6 章的两个概念捡回来（本节反复用到）：

- **稀疏（sparse）格式**：镜像里大量区域还没有数据（空的），稀疏文件不为这些区域存内容，只记"这里有 N 块空、那里有 M 块数据"。于是**文件很小、展开后很大**：本机 `vendor_boot.img` 展开后 100,663,296 字节，转成稀疏格式只有 1,949,780 字节（约 2%）。
- **块（block）**：稀疏格式与 flash 写入都以 4096 字节的块为单位计数。

### 主机侧的五项准备（`system/core/fastboot/fastboot.cpp`）

每项按"做什么 → 为什么必须做 → 不做会怎样"展开。

1. **槽位展开**：先问 `getvar has-slot:<分区>`；为 `yes` 才追加后缀——未指定后缀时用 `getvar current-slot` 解析当前活跃槽（如 `system` → `system_a`），传 `--slot=all` 则展开为 `_a` 与 `_b` 逐个刷写。无槽位设备（如本模拟器）`has-slot` 为 `no`，分区名保持原样。
2. **计算真实展开长度**：在 `load_buf_fd()` 中，若检测到镜像是 Android sparse 格式（第 6 章），调用 `sparse_file_len()` 算出展开后的完整逻辑字节数 `image_size`，而不是直接拿文件大小去比对分区容量。
    - **为什么必须**：分区容量只能跟"展开后"的大小比。上面那个 1.9 MB 的稀疏文件展开后是 100 MB——拿 1.9 MB 去比，设备会报告"装得下"，写到一半才发现空间不够，分区里留下半套新镜像。
3. **逻辑分区预扩容（`resize`）**：`do_flash()` 通过 `getvar is-logical:<name>` 确认目标是逻辑分区后，先向 `fastbootd` 发送 `resize-logical-partition:<name>:<image_size>`，由 `fastbootd` 借助 `liblp` 在 `super` 元数据中重划 extent。独立物理分区大小由 GPT 固定，跳过此步。
    - **resize 改的是什么**：只改 `super` 元数据里这张分区的 extents 表，不动数据本身。
    - **为什么必须先做**：旧分区区间装不下更大的新镜像；不先 resize 就写，写入会半路失败，设备端报容量不足（8.5 场景 2）。
4. **AVB Footer 搬移与 Verity 改写**：这是五项里最绕的一项，只对 `boot`/`init_boot` 分区生效，分四小步说清。
    1. **footer 是什么**：一个 64 字节的小结构，`AVBf` 魔数开头，记录"这个镜像的 vbmeta 在哪、镜像本体多大"——Bootloader 靠它定位 vbmeta（第 7 章）。
    2. **为什么 Bootloader 只认分区末尾**：镜像文件通常比分区小（`boot` 分区会预留扩容空间），多出来的区域是填充；Bootloader 无法知道镜像有多大，只能到**分区的最后一个扇区**找 `AVBf` 魔数。
    3. **搬移做什么**：把镜像尾部的 64 字节 footer 复制到"分区大小"的末尾位置——镜像数据在文件开头、一个字节不动，只有 footer 换了位置。主机源码：

```cpp
    // IMPORTANT: after the following read, we need to reset buf->fd before return (if not die).
    // Because buf->fd will still be used afterwards.
    std::string data;
    if (!android::base::ReadFdToString(buf->fd, &data)) {
        die("Failed reading from %s", partition.c_str());
    }

    uint64_t footer_offset = buf->sz - AVB_FOOTER_SIZE;
    if (0 != data.compare(footer_offset, AVB_FOOTER_MAGIC_LEN, AVB_FOOTER_MAGIC)) {
        lseek(buf->fd.get(), 0, SEEK_SET);  // IMPORTANT: resets buf->fd before return.
        return;
    }

    const std::string tmp_fd_template = partition + " rewriting";
    unique_fd fd(make_temporary_fd(tmp_fd_template.c_str()));
    if (!android::base::WriteStringToFd(data, fd)) {
        die("Failed writing to modified %s", partition.c_str());
    }
    lseek(fd.get(), partition_size - AVB_FOOTER_SIZE, SEEK_SET);
    if (!android::base::WriteStringToFd(data.substr(footer_offset), fd)) {
        die("Failed copying AVB footer in %s", partition.c_str());
    }
    buf->fd = std::move(fd);
    buf->sz = partition_size;
    lseek(buf->fd.get(), 0, SEEK_SET);
```

`system/core/fastboot/fastboot.cpp`:1054-1078。

翻译成步骤：

1. 把镜像整个读进内存。
2. 检查它尾部 64 字节是不是 `AVBf` 开头——不是就原样返回，不做搬移。
3. 新建一个**分区大小**的临时文件，把整个镜像写进去。
4. 把 footer 追加写到临时文件的末尾（第 `partition_size − 64` 字节处）。
5. 之后传输用这个新文件——长度已经是分区大小，无需再搬。用图看，footer 从"文件末尾"搬到了"分区末尾"：

```text
镜像文件（比分区小）：          搬移后写进分区的样子：
┌──────────────┐               ┌──────────────┐
│ boot 数据     │               │ boot 数据     │ ← 不动
│ ...          │               │ ...          │
│ footer(AVBf) │ ← 文件末尾     │ 填充 0        │ ← 多出来的部分
└──────────────┘               │ footer(AVBf) │ ← 在"分区末尾"
   ↑ Bootloader                └──────────────┘
     只认这里的末尾                    ↑ Bootloader 到这里找
```

    4. **实测**：`system.img` 尾部 64 字节（`tail -c 64 "$ANDROID_PRODUCT_OUT/system.img" | xxd`），前 4 字节就是 `AVBf`：

```text
00000000: 4156 4266 0000 0001 0000 0000 0000 0000  AVBf............
00000010: 4b13 1000 0000 0000 4c43 c000 0000 0000  K.......LC......
00000020: 0000 06c0 0000 0000 0000 0000 0000 0000  ................
00000030: 0000 0000 0000 0000 0000 0000 0000 0000  ................
```

其中三个字段与 7.3 节完全对上：`0x4B131000` = 1,259,540,480（文件系统本体大小）、`0x4C43C000` = 1,279,508,480（vbmeta 偏移）、`0x6C0` = 1,728（vbmeta 大小）。

    5. **为什么主机和设备各做一次**：主机 `copy_avb_footer()` 是常态路径，提前做好省事；设备侧 `CopyAVBFooter()` 是兜底——万一这台设备收到的镜像没经过主机处理（例如从其他渠道生成的镜像直接刷），落盘前再补一次。
    6. **Verity 改写**：若指定了 `--disable-verity` 或 `--disable-verification`，主机还会直接改写待刷 `vbmeta` 缓冲区里的标志位——这是调试专用的开关（7.5 场景 2）。
5. **稀疏分片（Resparse）**：设备的接收缓冲区有限（通过 `getvar max-download-size` 查询，或主机用 `-S` 指定）。当镜像体积超过该限额时，主机调用 `libsparse` 的 `sparse_file_resparse()` 把大镜像切成多片稀疏片段，逐片循环执行 `download + flash`——这就是终端里 `Sending sparse 'system' 1/4`、`2/4` 的由来。每片怎么做到"互不干扰"，见下文设备侧第 3 步与章末动手验证。

### 设备侧的四步落盘（`system/core/fastboot/device/flashing.cpp`）

`fastbootd` 收到 `flash` 后按四步落盘：

1. **直写打开**：物理分区打开 `/dev/block/by-name/<name>`，逻辑分区打开映射后的 `/dev/block/dm-N`，统一使用 `O_WRONLY | O_DIRECT` 绕过页缓存直写存储。
    - **页缓存**：内核为文件读写准备的内存缓存，写入先进内存、稍后落盘。
    - **为什么这里要绕开它**：刷分区要求"写完即真落盘"，否则设备断电，内存里没落盘的数据就丢了；`O_DIRECT` 让写入直达块设备。
    - 非 `user` 构建（`ro.system.build.type != "user"`）还会自动执行 `WipeOverlayfsForPartition()`：`adb remount` 曾在设备上叠加过一层可写覆盖（overlayfs），不清掉的话旧覆盖层会遮住新刷入的文件——看起来就是"刷了没生效"（7.5 场景 2 的成因之一）。
2. **容量与 Footer 兜底**：数据超分区容量直接返回 `-EOVERFLOW`；对 `boot`/`init_boot` 在设备侧再做一次 `CopyAVBFooter`（与主机侧同一件事的兜底，实现还更直白——把数据扩到分区大小后，把末尾 64 字节逐一复制过去）：

```cpp
    // copy AVB footer from end of data to end of block device
    uint64_t original_data_size = data->size();
    data->resize(block_device_size, 0);
    for (int idx = 0; idx < AVB_FOOTER_SIZE; idx++) {
        data->at(block_device_size - 1 - idx) = data->at(original_data_size - 1 - idx);
    }
```

`system/core/fastboot/device/flashing.cpp`:162-167。

3. **按魔数分派与 `DONT_CARE` 拼接**：`FlashBlockDevice()` 先 `lseek64` 回到分区偏移 0，检查前 4 字节是否为 `SPARSE_HEADER_MAGIC`（`0xed26ff3a`）。
    - **魔数（magic）**：文件开头几个字节的固定标识，用来一眼识别文件类型；`0xed26ff3a` 就是 Android sparse 格式的身份证。
    - **`lseek64`**：移动文件的读写位置；`lseek64(fd, len, SEEK_CUR)` 表示"从当前位置向前跳过 len 字节"，即跳过不写。
    - 是稀疏格式就调用 `sparse_file_callback()` 逐段写入：

```cpp
int WriteCallback(void* priv, const void* data, size_t len) {
    PartitionHandle* handle = reinterpret_cast<PartitionHandle*>(priv);
    if (!data) {
        return lseek64(handle->fd(), len, SEEK_CUR) >= 0 ? 0 : -errno;
    }
    return FlashRawDataChunk(handle, reinterpret_cast<const char*>(data), len);
}
```

`system/core/fastboot/device/flashing.cpp`:121-127。

`data` 为空指针的那一支就是 `DONT_CARE` 段：只把文件偏移向前推进 `len`，一个字节都不写。**为什么是"跳过"而不是"填零"**：每个分片都覆盖整个分区的长度，如果 Don't care 段填零，会把前几个分片刚写好的数据清掉；跳过则原样保留。于是多个分片各写各的区间，最后无缝拼成完整镜像——这正是"为什么分片不会互相覆盖"的答案。最后调用 `sync()` 确保数据落盘。

分片长什么样（本机实测：把 `vendor_boot.img` 转稀疏后按 512 KiB 上限切成 4 片，`simg_dump.py -v` 段表摘要；输出块总数 24576 = 100,663,296 字节 ÷ 4096）：

```text
piece.0:  Raw 0–126        Don't care 127–24575
piece.1:  Don't care 0–126 Raw 127–253   Don't care 254–24575
piece.3:  Don't care 0–380 Raw 381–474   Fill 0x00000000 475–24574  Raw 24575
```

每片都声明**完整**的输出长度（24576 块），但只有自己那段有数据，其余全是 Don't care。按设备侧语义顺序写这四片，拼回的文件与原始 `vendor_boot.img` 逐字节一致（`cmp` 通过）——完整复现见章末"动手验证"。

4. **整机刷写的换表步骤（`update-super`）**：`fastboot flashall` / `fastboot update` 时，主机还会先下载 `super_empty.img` 并发送 `update-super:<super>`：`fastbootd` 用新构建的 `liblp` 元数据重写 `super` 逻辑分区表，然后逐个刷入各逻辑分区。
    - **为什么需要**：各逻辑分区尺寸每次构建都可能变，旧的 `super` 表装不下新组合，必须先换表再写数据。
    - **两种模式**：`wipe` 模式整表重刷（`super` 内逻辑分区全部清掉重来）；默认的非 `wipe` 模式保留能保留的——另一槽的分区数据（Virtual A/B 的另一槽还在用）、COW 组与 `scratch`（前者是第 9 章的快照数据，后者是 remount 的临时层）都排除在重写之外。
    - **为什么排除它们**：换表的目的只是给新镜像腾位置；另一槽和快照是别的用途的数据，动了就破坏回退能力。

---

## 8.4 A/B 槽位与 `misc` 分区

现代 Android / 车机普遍采用 **A/B 双槽位**（`_a` 与 `_b`），将"当前运行的系统"与"下次计划启动的系统"物理或逻辑隔离。支撑 Bootloader、Recovery 与 Android 系统三方跨重启通信的共享存储，正是小巧但至关重要的 **`misc` 分区**（为什么需要它、BCB 字段含义见前置篇 §3）。

`misc` 必须是**独立物理分区**这一点也是刻意设计：Bootloader 要裸读它，而 Bootloader 读不了 `super` 里的逻辑分区（8.1 的根因同样适用）——所以它不能是逻辑分区，也不挂文件系统。

AOSP 在 `bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h` 中硬编码了 `misc` 分区前 64 KiB 的布局约定（三方共享，不可随意改动偏移）：

| 偏移 | 大小 | 用途 | 主要读写方 |
| --- | --- | --- | --- |
| `0 KiB` | `2 KiB` | **`bootloader_message`（BCB，引导控制块）** | Bootloader / Recovery / 系统 |
| `2 KiB` | `14 KiB` | Vendor 私有空间（AOSP 默认将 A/B 选槽控制结构放于此偏移处） | Bootloader / BootControl HAL |
| `16 KiB` | `16 KiB` | A/B 设备的 wipe package 数据 | `uncrypt` / Recovery |
| `32 KiB` | `32 KiB` | 系统空间（存放 Virtual A/B 合并状态 `misc_virtual_ab_message`） | 系统 / `update_engine` |

其中位于偏移 0 的 2048 字节 **BCB**（`struct bootloader_message`）包含五个字段：`command[32]`（如 `"boot-recovery"`、`"boot-fastboot"`）、`status[32]`、`recovery[768]`（Recovery 命令行参数）、`stage[32]` 与 `reserved[1184]`。

进入 `fastbootd` 有两条路径，写入 BCB 的内容不同（前置篇 §3.3 有逐字引文）：

1. **正常系统里 `adb reboot fastboot`**：init 写 `command="boot-recovery"`、`recovery="recovery\n--fastboot\n"`，然后重启进 Recovery；Recovery 解析 `--fastboot` 后把 USB 配置置为 `fastboot`，`init.rc` 据此启动 `fastbootd`。注意这里写的**不是** `boot-fastboot`。
2. **Bootloader 模式里 `fastboot reboot fastboot`**：主机发协议命令 `reboot-fastboot`，由 Bootloader 往 BCB 写 `command="boot-fastboot"` 并重启进 Recovery；Recovery 读到 `boot-fastboot` 就翻译成 `--fastboot`（`recovery_main.cpp`），其余同上。

工作结束时 BCB 被清除，下次正常启动。

槽位机制对线刷有三项直接约束：

- **指定或切换活跃槽**：`fastboot set_active a` 修改 `misc` 中的槽位优先级（改的是 2 KiB 偏移处的选槽控制结构，字段细节第 9 章展开），下次重启生效；`fastboot flash --slot=other system` 可只刷非活跃槽。锁定设备上 `set_active` 会被拒绝（`commands.cpp`："set_active command is not allowed on locked devices"）。
- **锁定设备禁止刷写与改表**：`flash`、`resize-logical-partition`、`create/delete-logical-partition`、`update-super` 在锁定设备上一律返回失败（"Flashing is not allowed on locked devices" / "Command not available on locked devices"）。
- **快照合并期保护**：设备若处于 Virtual A/B 的 `snapshotted` 或 `merging` 状态（通过 `fastboot getvar snapshot-update-status` 查看），`fastbootd` 会主动拒绝普通 `flash` 写入 `userdata`、`metadata`、`misc` 这三个受保护分区（报错 "Cannot flash <分区> while a snapshot update is in progress"），防止破坏尚未合并的 COW 快照（第 9 章）。

本机实测边界：本模拟器无槽位也无 `misc` 物理分区，`bootctl get-current-slot` 返回 `Error getting bootctrl v1.0 module.`（退出码 70）。槽位与 BCB 字节相关的输出在本章标"示意"。

---

## 8.5 实战排查与避坑指南

排查三板斧：先确认设备在哪种模式（`getvar is-userspace`）、再确认分区属性（`getvar is-logical:<分区>`）、最后确认数据与槽位（`getvar current-slot`）。三个场景分别对应这三步。

### 场景 1：刷 `system`/`vendor` 报错提示进入 `fastbootd`，或 `reboot fastboot` 后设备失联

- **现象**：在 Bootloader 下执行 `fastboot flash system` 被拒；执行 `fastboot reboot fastboot` 后主机一直卡在 `< waiting for any device >`。
- **根因（因果链）**：主机拒绝是因为动态分区必须由用户态 `fastbootd` 刷写；而"卡在等待设备"的因果是——主机在等设备以新 USB 身份重新枚举 → 设备没出现 → 要么 Recovery 镜像损坏/缺失、`fastbootd` 根本没起来，要么它起来了但主机 udev 规则不认识 Recovery/fastbootd 阶段的 USB PID（设备的 USB 身份随模式变化）。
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
- **根因（因果链）**：resize 的本质是在 `super` 分区组的空间上限内给新镜像找连续/可用的 extents → 找不到的原因只有两类——空间真被占满了（①新 `system.img` 加同组其他逻辑分区超上限），或空间被"占着但不是你的"（②`adb remount` 创建的 `scratch` 分区、③另一槽/未合并的 Virtual A/B COW 快照）。
- **排查命令**：
  ```bash
  fastboot getvar snapshot-update-status
  fastboot getvar all 2>&1 | grep -E "partition-size|super|slot"
  ```
- **解法**：若存在未完成快照先执行 `fastboot snapshot-update cancel`；若存在残留 `scratch` 分区执行 `fastboot delete-logical-partition scratch`（或 `fastboot update` / `flashall` 重新走 `update-super`）；若确实超 `super` 容量，则需精简镜像或调整板级 `BOARD_SUPER_PARTITION_GROUPS` 限额。

### 场景 3：刷完 `system.img` 却发现设备里跑的还是旧文件

- **现象**：`fastboot flash system` 两次 `OKAY` 都成功了，重启后旧配置或旧 APK 依然生效。
- **根因（因果链）**：两次 `OKAY` 只证明"字节写进了名为 `system_a` 的那个分区"——它不检查写的是不是你下次会启动的槽，也不检查应用实际从哪加载。于是两种可能：①槽位错位（运行在 `_b`，你刷的是 `system_a` 且没切槽，下次仍从 `_b` 启动）；②应用更新在 `/data/app/`（第 16 章：`/data` 下的更新版优先于 `/system` 预置版，刷 `system` 动不了 `/data`）。
- **排查命令**：
  ```bash
  fastboot getvar current-slot
  adb shell pm path com.android.car   # 检查 APK 实际加载路径是在 /system 还是 /data
  ```
- **解法**：核对 `current-slot` 确保刷进当前活跃槽（或 `fastboot set_active` 切槽）；若 `pm path` 指向 `/data/app/`，卸载该应用的更新或双清 `/data`。

---

## 动手验证：分片为什么能拼回完整镜像

以下全部在主机侧完成，不需要设备。用 AOSP 自带的 `img2simg` 与 `libsparse`（fastboot 分片调用的同一个库）：

```bash
cd /tmp && mkdir -p fb_demo && cd fb_demo
cp "$ANDROID_PRODUCT_OUT/vendor_boot.img" vb.img
"$ANDROID_HOST_OUT/bin/img2simg" vb.img vb.simg        # 100,663,296 → 1,949,780 字节
python3 - "$ANDROID_HOST_OUT/lib64/libsparse-host.so" <<'EOF'
import ctypes, os, sys
lib = ctypes.CDLL(sys.argv[1])
lib.sparse_file_import.argtypes = [ctypes.c_int, ctypes.c_bool, ctypes.c_bool]
lib.sparse_file_import.restype = ctypes.c_void_p
lib.sparse_file_resparse.argtypes = [ctypes.c_void_p, ctypes.c_uint,
                                     ctypes.POINTER(ctypes.c_void_p), ctypes.c_int]
lib.sparse_file_write.argtypes = [ctypes.c_void_p, ctypes.c_int,
                                  ctypes.c_bool, ctypes.c_bool, ctypes.c_bool]
MAX = 512 * 1024
s = lib.sparse_file_import(os.open('vb.simg', os.O_RDONLY), False, False)
n = lib.sparse_file_resparse(s, MAX, None, 0)
arr = (ctypes.c_void_p * n)()
lib.sparse_file_resparse(s, MAX, arr, n)
for i in range(n):
    fd = os.open('piece.%d' % i, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o644)
    lib.sparse_file_write(arr[i], fd, False, True, False)
    os.close(fd)
print('pieces:', n)
EOF
python3 /home/liang/Project/AAOS13/system/core/libsparse/simg_dump.py -v piece.0   # 看段表
```

再按设备侧语义顺序写四片（Raw 写数据、Fill 填 4 字节图案、Don't care 只推进偏移），与 `vb.img` 做 `cmp`：

```bash
python3 - <<'EOF'
import struct, glob
out = open('reassembled.img', 'wb')
for p in sorted(glob.glob('piece.*'), key=lambda x: int(x.split('.')[-1])):
    d = open(p, 'rb').read()
    magic, maj, mino, fhs, chs, blk, nblk, nchunk, crc = struct.unpack_from('<IHHHHIIII', d, 0)
    assert magic == 0xed26ff3a
    off, pos = fhs, 0
    for _ in range(nchunk):
        ctype, r1, csz, tsz = struct.unpack_from('<HHII', d, off)
        body = d[off + chs: off + tsz]
        if ctype == 0xCAC1:                      # RAW
            out.seek(pos); out.write(body); pos += csz * blk
        elif ctype == 0xCAC2:                    # FILL
            out.seek(pos); out.write(body[:4] * csz); pos += csz * blk
        elif ctype == 0xCAC3:                    # DONT_CARE：只推进偏移
            pos += csz * blk
        off += tsz
out.close()
EOF
cmp vb.img reassembled.img && echo "逐字节一致"
```

本机实测输出 `逐字节一致`。这一步证明"分片不是把镜像切成四段顺序写，而是四张各自覆盖全长的稀疏图，靠 Don't care 互不干扰"。

---

## 本章核心要点

- **两种模式各司其职**：Bootloader Fastboot 刷独立物理分区；运行在 Recovery 用户态的 `fastbootd`（`is-userspace=yes`）借助 `liblp` 与 `device-mapper` 负责动态逻辑分区刷写与 `update-super`。
- **三步交互定界故障**：`download` → 传输字节（第 1 个 `OKAY`）→ `flash`（第 2 个 `OKAY`）；慢介质靠 `INFO` 报文重置 30 秒超时。
- **主机与设备协同**：主机负责槽位展开（先问 `has-slot`）、计算稀疏展开长度、先发 `resize`、搬移 `boot` AVB footer 以及按 `max-download-size` 稀疏分片；设备侧用 `O_DIRECT` 直写、清旧 overlayfs，并在稀疏回调中用 `lseek64` 跳过 `DONT_CARE` 段实现多分片无损拼接。
- **footer 与 DONT_CARE 的两个"为什么"**：footer 搬到分区末尾，是因为 Bootloader 只认分区最后 64 字节的 `AVBf`；Don't care 是跳过不写，是因为填零会毁掉其他分片已写的数据。
- **`misc` 分区是共享存储**：前 64 KiB 依次承载 BCB（0 KiB）、Vendor/A/B 选槽控制（2 KiB）、wipe package（16 KiB）与 Virtual A/B 状态（32 KiB）；进 `fastbootd` 的两条路径写 BCB 的内容不同。
- **衔接下一章**：线刷解决了开发期接 USB 写分区的问题；设备交付车主后不接线怎样在后台无感升级、失败又怎样自动回退？第 9 章沿着本章的 A/B 槽位与 `misc` 分区，继续展开 OTA 与 Virtual A/B。

## 读完应能回答

1. 为什么 `boot` 能在 Bootloader 刷而 `system` 不能？（物理分区 vs 逻辑分区；有无 device-mapper）
2. 两个 `OKAY` 各确认了什么？只看到第一个就重启会怎样？
3. 主机为什么要先算稀疏展开长度、先发 `resize`？不做会报什么错？
4. 四个分片各自覆盖全长，为什么顺序写不会互相覆盖？（`DONT_CARE` 只跳偏移，填零会毁数据）
5. `adb reboot fastboot` 与 `fastboot reboot fastboot` 写 BCB 的内容差在哪？
6. 锁定设备、快照合并期分别禁止哪些操作？报错文案是什么？
7. 镜像明明带 footer，为什么刷 `boot` 前主机还要把 footer 搬一次？搬到哪？
8. 刷完两次 `OKAY` 仍跑旧系统，有哪两种可能？各用什么命令区分？

---

[← 上一章：第 7 章 AVB 校验与镜像签名](../02-构建篇/07-AVB校验与镜像签名.md) | [返回总目录](../README.md) | [下一章：第 9 章 OTA 与 Virtual A/B 升级 →](09-OTA与VirtualAB升级.md)
