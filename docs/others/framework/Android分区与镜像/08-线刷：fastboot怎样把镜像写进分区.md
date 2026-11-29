# 第 8 章 线刷：fastboot 怎样把镜像写进分区

> **本章回答**：第 6、7 章造好并签好了 `system.img`。用 USB 线把它刷进设备，具体发生了什么？为什么刷动态分区要先进 fastbootd？
>
> **需要的基础**：读过第 3 章（分区、super、动态分区）、第 6 章（镜像、稀疏）、第 7 章（AVB footer）。用过或见过 `fastboot` 命令。不需要读过 fastboot 源码。
>
> **怎么读**：8.1–8.6 是主线，不碰源码，建议按顺序读完；8.9 起是“深入”，首读可以跳过。

你在开发机上执行 `fastboot flash system system.img`，几十秒后设备里的 system 分区就更新为新内容。这中间，主机和设备之间传了什么？设备又怎样把收到的字节写进正确的分区？

这一章追踪这条路径。核心是一个名为 **fastboot** 的协议：主机发镜像、设备找分区并写入。理解了它，刷机报错时你就知道该查传输还是查写入。

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`。设备侧命令输出标「示意」。

## 8.1 两种写入模式

烧录期把构建产物写到设备存储。以 USB 连接为例，电脑上跑 `fastboot` 客户端，但**设备当前所在的模式决定由谁执行写入**：

- **bootloader fastboot**：运行在引导加载器里，通过引导加载器自己的存储驱动访问物理分区。
- **fastbootd**：运行在 recovery 的 Linux 用户态，同样接收 fastboot 命令。它能读 super 元数据、建立逻辑分区映射，再访问对应块设备。

为什么有两种？因为第 3 章讲过，启用动态分区后，`system`、`vendor` 不再是独立的物理分区，而是 super 里的逻辑分区，可能横跨不连续区间。bootloader 的简单存储驱动看不懂 super 元数据，刷不了逻辑分区；fastbootd 跑在完整的 Linux 里，能用 liblp 和 device-mapper 处理它们。

主机用 `getvar is-userspace` 确认当前模式（返回 `yes` 就是 fastbootd）。经验法则：

- 刷独立物理分区（如 `vendor_boot`、`boot`）：bootloader fastboot 即可。
- 刷逻辑分区（如 `system`、`vendor`）：需要 fastbootd。

写入成功只表示“字节进了分区”。分区能否通过校验并挂载、里面的 APK 能否被扫描，要分别到第 10、11、14 章查对应环节。

## 8.2 fastboot 协议：三步交互

fastboot 通过 USB 的 bulk 端点传文本命令和二进制数据。一次写入由两个命令夹着数据传输组成：

1. 主机发 `download:<十六进制长度>`，设备准备好接收缓冲区后回 `DATA<长度>`。
2. 主机发送声明长度的镜像字节，设备收完回这次 download 的 `OKAY`。
3. 主机发 `flash:<分区名>`，设备把缓冲区内容解释成原始或稀疏镜像，写入指定分区，回这次 flash 的 `OKAY`。

```text
主机                          设备
 │  download:00100000          │
 │ ──────────────────────────> │
 │  DATA00100000               │
 │ <────────────────────────── │
 │  （镜像字节）                │
 │ ──────────────────────────> │
 │  OKAY（download 完成）       │
 │ <────────────────────────── │
 │  flash:system               │
 │ ──────────────────────────> │
 │  OKAY（flash 完成）          │
 │ <────────────────────────── │
```

设备的响应有四种前缀：

| 前缀 | 含义 |
| --- | --- |
| `OKAY` | 命令成功 |
| `FAIL` | 命令失败，载荷是错误描述 |
| `DATA` | 准备好接收数据，载荷是 8 位十六进制长度 |
| `INFO` | 进度/调试信息，可连续多条 |

两个 `OKAY` 对应不同阶段。排查日志里的 `Sending` 与 `Writing` 时，据此判断故障落在传输还是设备写入。命令最长 64 字节、响应最长 256 字节；慢介质（NAND/NOR）写入时设备会连发 `INFO` 表示仍在工作，主机收到 INFO 就重置超时计时器。报文常量与驱动实现在 8.9 节深入。

## 8.3 主机侧准备

发出 `flash` 之前，主机要准备三件事：

**第一，确定目标分区和槽位。** `fastboot flash boot` 没给文件名时，按约定自动找 `boot.img`。A/B 设备上，`boot` 可能按槽位展开成 `boot_a` 和 `boot_b`（槽位见 8.6 节）。

**第二，确定镜像展开后的逻辑长度。** 第 6 章讲过稀疏镜像：文件本身字节数小，展开后才是要占用的分区大小。主机用 `sparse_file_len` 算出展开长度，记作 `image_size`，用它判断分区容量。

**第三，逻辑分区先 resize。** 如果目标是逻辑分区，主机先发 `resize` 命令，让 fastbootd 把 super 里这个分区的大小调整为镜像的 `image_size`。独立物理分区的大小由分区表固定，不需要这步。

发送前还有两道处理：

- **AVB footer 搬移**：boot/init_boot 分区，将镜像末尾的 AVB footer 移至**分区**末尾。镜像可能比分区小，footer 必须对齐到分区尾部才能被 bootloader 找到（第 7 章）。
- **分片**：设备接收缓存有限（`max-download-size`）。镜像超过限额时，切成多个可独立定位的稀疏片段，每片重复一组 download+flash。`--disable-verity` 等选项还会改写 vbmeta 标志位。

主机流程的实现在 8.10 节深入。

## 8.4 设备侧写入

fastbootd 收到 `flash` 后：

1. **打开目标分区**。逻辑分区打开的是 dm 设备（`/dev/block/dm-N`），物理分区打开 `/dev/block/by-name/<名字>`。用 `O_DIRECT` 绕过页缓存直写存储。
2. **大小校验**。数据超过分区容量就报溢出。
3. **按格式分派**。检查数据头 4 字节是不是稀疏魔数 `0xed26ff3a`（第 6 章）：是稀疏就逐段解析写入，不是就顺序写全部字节。
4. **刷盘**。`sync()` 确保落盘。

稀疏写入有个关键细节呼应第 6 章：遇到 `DONT_CARE` 段，写入回调只用 `lseek64` 推进位置，不写数据——之前片段写过的范围可以保留。这就是分片刷写能拼出完整镜像的原因：每片从分区开头重新解释，靠 DONT_CARE 跳过不属于自己的范围。

整机刷写还有一条单独的 `update-super` 命令：主机找到 `super_empty.img`（第 3 章那个只有名字没有 extent 的初始布局），下载它并发 `update-super`，设备据此更新逻辑分区表，之后各分区 flash 再写入各自镜像。设备端会保留另一槽的分区数据、排除 COW 组和 scratch。写入实现在 8.11 节深入。

## 8.5 动态分区为什么要 fastbootd

把 8.1 节的经验法则展开。主机判断“该不该在用户态刷”的依据是本地的 `super_empty.img`：读出其中的 liblp 元数据，看目标分区名在不在动态分区列表里。在，就认为该走 fastbootd。

三个条件同时满足时，主机拒绝在 bootloader 模式刷逻辑分区：

1. 目标是动态分区；
2. 当前不在用户态 fastboot（`getvar is-userspace` 不是 `yes`）；
3. 用户没加 `--force`。

拒绝时提示 `fastboot reboot fastboot` 切换模式。这条命令让设备重启进 fastbootd：主机发 `reboot-fastboot`，释放旧 USB 连接，等设备重新枚举后重连，再确认 `is-userspace=yes`。bootloader 也可以通过 BCB 里的 `boot-fastboot` 命令告知 recovery 进入该模式（8.6 节）。

fastbootd 本身是 recovery 里一个 `disabled` 的服务，由 `sys.usb.config=fastboot` 属性触发启动，跑在 `u:r:fastbootd:s0` 这个 SELinux 域里。判定与进入的实现在 8.12 节深入。

## 8.6 A/B 槽位与 misc 分区

A/B 设备用**槽位**（slot）区分“当前运行的系统”和“下次计划启动的系统”，通常称为 `_a` 和 `_b`。从槽 A 更新到槽 B 时，设备在 A 运行时准备 B，完成后把 B 设为下次启动目标；重启后系统确认启动成功，才给 B 写成功标记。这套机制让更新失败时能回退到旧槽。第 9 章 OTA 大量依赖它。

槽位控制数据放在 **misc 分区**——一个给 bootloader、recovery、系统共享的小分区。前 64 KiB 的用途约定：

| 偏移 | 大小 | 用途 |
| --- | --- | --- |
| 0 | 2 KiB | bootloader_message（BCB） |
| 2 KiB | 14 KiB | vendor 私有空间 |
| 16 KiB | 16 KiB | wipe package 数据 |
| 32 KiB | 32 KiB | 系统空间（Virtual A/B 状态等） |

**BCB**（Bootloader Control Block，引导控制块）是 misc 开头那 2 KiB，bootloader、recovery、系统都读写它来传递引导命令。比如 `boot-recovery`、`boot-fastboot` 就写在 BCB 的 command 字段里。recovery 工作结束时会清除它。BCB 的字段布局在 8.13 节深入；A/B 槽位的控制结构（优先级、尝试次数、成功标记）在第 9 章。

槽位对烧录的直接影响：

- 刷有槽的 `boot`，`fastboot flash boot boot.img` 默认按设备返回的 `current-slot` 解析后缀；`--slot=all` 展开全部槽。
- `fastboot set_active a` 请求把 A 设为下次优先启动的槽，重启后才生效。
- `getvar snapshot-update-status` 显示快照合并状态；fastbootd 在 `snapshotted`/`merging` 状态下会阻止对 userdata、metadata、misc 等受保护分区的普通 flash（第 9 章）。

## 8.7 本章小结

- 两种写入模式：bootloader fastboot 刷物理分区，fastbootd 刷逻辑分区。
- fastboot 三步交互：download → 传字节 → flash；响应四前缀 OKAY/FAIL/DATA/INFO。
- 主机准备：定分区与槽位、算展开长度、逻辑分区先 resize、搬 AVB footer、按需分片。
- 设备写入：打开分区、按稀疏/原始分派、DONT_CARE 跳过、sync 刷盘；update-super 重划 super。
- 刷逻辑分区需 fastbootd；主机靠 super_empty.img 判断，拒绝时提示 reboot fastboot。
- A/B 槽位控制数据在 misc 分区；BCB 传递引导命令。

## 8.8 读完应能回答

- bootloader fastboot 和 fastbootd 各能刷什么分区？为什么？（8.1、8.5 节）
- 一次 flash 的三步交互是什么？两个 OKAY 各代表什么？（8.2 节）
- 主机发送前要做哪几件事？逻辑分区为什么要先 resize？（8.3 节）
- 设备怎样区分稀疏和原始数据？DONT_CARE 段起什么作用？（8.4 节）
- misc 分区和 BCB 各是什么？槽位怎样影响 fastboot flash？（8.6 节）

## 8.9 深入：协议报文与驱动

> 进入源码，首读可跳过。主线 8.2 节讲三步交互与四种响应；本节看报文常量、命令发送与响应解析、Download 与分区查询、设备侧变量。

报文尺寸常量：

```cpp
#define FB_COMMAND_SZ 64
#define FB_RESPONSE_SZ 256
```

`system/core/fastboot/constants.h`:45-46。

走读。两个常量定义了协议的报文尺寸上限。命令超过 64 字节时主机侧直接拒绝（见下节 `RawCommand`）；响应超过 256 字节时设备侧实现有误。

`RawCommand` 发送命令，`HandleResponse` 解析响应（INFO 重置超时）：

```cpp
                                   std::vector<std::string>* info, int* dsize) {
    error_ = "";  // Clear any pending error
    if (cmd.size() > FB_COMMAND_SZ && !disable_checks_) {
        error_ = "Command length to RawCommand() is too long";
        return BAD_ARG;
    }

    if (transport_->Write(cmd.c_str(), cmd.size()) != static_cast<int>(cmd.size())) {
        error_ = ErrnoStr("Write to device failed");
        return IO_ERROR;
    }

    // Read the response
    return HandleResponse(response, info, dsize);
```

`system/core/fastboot/fastboot_driver.cpp`:436-449。

走读。`RawCommand` 是所有命令的底层发送函数：

1. 检查命令长度：超过 `FB_COMMAND_SZ`（64）且未禁用检查时返回 `BAD_ARG`。
2. `transport_->Write`：把命令字符串原样写入 USB bulk endpoint。
3. `HandleResponse`：读设备响应并分派。

```cpp

RetCode FastBootDriver::HandleResponse(std::string* response, std::vector<std::string>* info,
                                       int* dsize) {
    char status[FB_RESPONSE_SZ + 1];
    auto start = std::chrono::steady_clock::now();

    auto set_response = [response](std::string s) {
        if (response) *response = std::move(s);
    };
    auto add_info = [info](std::string s) {
        if (info) info->push_back(std::move(s));
    };

    // erase response
    set_response("");
    while ((std::chrono::steady_clock::now() - start) < std::chrono::seconds(RESP_TIMEOUT)) {
        int r = transport_->Read(status, FB_RESPONSE_SZ);
        if (r < 0) {
            error_ = ErrnoStr("Status read failed");
            return IO_ERROR;
        }

        status[r] = '\0';  // Need the null terminator
        std::string input(status);
        if (android::base::StartsWith(input, "INFO")) {
            std::string tmp = input.substr(strlen("INFO"));
            info_(tmp);
            add_info(std::move(tmp));
            // We may receive one or more INFO packets during long operations,
            // e.g. flash/erase if they are back by slow media like NAND/NOR
            // flash. In that case, reset the timer since it's not a real
            // timeout.
            start = std::chrono::steady_clock::now();
        } else if (android::base::StartsWith(input, "OKAY")) {
            set_response(input.substr(strlen("OKAY")));
            return SUCCESS;
        } else if (android::base::StartsWith(input, "FAIL")) {
            error_ = android::base::StringPrintf("remote: '%s'", status + strlen("FAIL"));
            set_response(input.substr(strlen("FAIL")));
            return DEVICE_FAIL;
        } else if (android::base::StartsWith(input, "DATA")) {
            std::string tmp = input.substr(strlen("DATA"));
            uint32_t num = strtol(tmp.c_str(), 0, 16);
            if (num > MAX_DOWNLOAD_SIZE) {
                error_ = android::base::StringPrintf("Data size too large (%d)", num);
                return BAD_DEV_RESP;
            }
            if (dsize) *dsize = num;
            set_response(std::move(tmp));
            return SUCCESS;
        } else {
            error_ = android::base::StringPrintf("Device sent unknown status code: %s", status);
            return BAD_DEV_RESP;
        }

    }  // End of while loop

    return TIMEOUT;
}
```

`system/core/fastboot/fastboot_driver.cpp`:461-519。

走读。`HandleResponse` 的循环逻辑：

1. 读 4 字节状态前缀（`FB_RESPONSE_SZ` 为上限，实际只读 4 字节判断类型）。
2. `INFO`：追加到 info 列表，**重置超时计时器**——慢介质（NAND/NOR）的 flash/erase 可能持续很久，INFO 表示设备仍在工作。
3. `OKAY`：取载荷作为 response，返回 `SUCCESS`。
4. `FAIL`：取载荷作为错误信息，返回 `DEVICE_FAIL`。
5. `DATA`：解析十六进制长度，检查不超过 `MAX_DOWNLOAD_SIZE`（uint32 上限），返回 `SUCCESS` 并通过 `dsize` 输出长度。
6. 其他前缀：返回 `BAD_DEV_RESP`。
7. 整个循环受 `RESP_TIMEOUT`（30 秒）约束，超时返回 `TIMEOUT`。

`FlashPartition` 三个重载都是先 Download 再 Flash：

一次写入由两个协议命令组成，中间传输镜像字节。

1. 主机发送 `download:<十六进制长度>`，设备准备好接收缓冲区后返回 `DATA<长度>`。
2. 主机发送声明长度的镜像字节，设备收完后返回此次 download 的 `OKAY`。
3. 主机发送 `flash:<分区名>`，设备把缓冲区内容解释成原始或稀疏镜像，写入指定分区后返回此次 flash 的 `OKAY`。

两个 `OKAY` 对应的阶段不同。排查日志中的 `Sending` 与 `Writing` 时，可以据此判断故障落在传输还是设备写入。

```cpp
RetCode FastBootDriver::FlashPartition(const std::string& partition,
                                       const std::vector<char>& data) {
    RetCode ret;
    if ((ret = Download(partition, data))) {
        return ret;
    }
    return Flash(partition);
}

RetCode FastBootDriver::FlashPartition(const std::string& partition, android::base::borrowed_fd fd,
                                       uint32_t size) {
    RetCode ret;
    if ((ret = Download(partition, fd, size))) {
        return ret;
    }
    return Flash(partition);
}

RetCode FastBootDriver::FlashPartition(const std::string& partition, sparse_file* s, uint32_t size,
                                       size_t current, size_t total) {
    RetCode ret;
    if ((ret = Download(partition, s, size, current, total, false))) {
        return ret;
    }
    return Flash(partition);
}
```

`system/core/fastboot/fastboot_driver.cpp`:138-163。

走读。`FlashPartition` 有三个重载，对应三种数据来源，但结构完全一致：先 `Download` 再 `Flash`。

1. `const std::vector<char>& data`：内存缓冲区。
2. `borrowed_fd fd, uint32_t size`：文件描述符 + 长度，流式发送，不必全部读进内存。
3. `sparse_file* s, uint32_t size, size_t current, size_t total`：稀疏文件，带进度序号。

设备缓冲区有限。大镜像可能拆成多个可独立定位的稀疏片段，每片重复这一组 download 和 flash，见 8.10 节。

`Download` 与 `DownloadCommand` 的报文构造：

```cpp
RetCode FastBootDriver::Download(android::base::borrowed_fd fd, size_t size, std::string* response,
                                 std::vector<std::string>* info) {
    RetCode ret;

    if ((size <= 0 || size > MAX_DOWNLOAD_SIZE) && !disable_checks_) {
        error_ = "File is too large to download";
        return BAD_ARG;
    }

    uint32_t u32size = static_cast<uint32_t>(size);
    if ((ret = DownloadCommand(u32size, response, info))) {
        return ret;
    }

    // Write the buffer
    if ((ret = SendBuffer(fd, size))) {
        return ret;
    }

    // Wait for response
    return HandleResponse(response, info);
```

`system/core/fastboot/fastboot_driver.cpp`:195-215。

走读。`Download(fd, size, ...)` 的步骤：

1. 检查大小：`size <= 0` 或超过 `MAX_DOWNLOAD_SIZE` 且未禁用检查时返回 `BAD_ARG`，报「文件太大」。
2. `DownloadCommand(u32size, ...)` 发送 `download:` 命令并等待设备响应。
3. `SendBuffer(fd, size)` 发送实际字节。
4. `HandleResponse(...)` 等待最终 `OKAY` / `FAIL`。

`DownloadCommand` 的报文构造：

```cpp

RetCode FastBootDriver::DownloadCommand(uint32_t size, std::string* response,
                                        std::vector<std::string>* info) {
    std::string cmd(android::base::StringPrintf("%s:%08" PRIx32, FB_CMD_DOWNLOAD, size));
    RetCode ret;
    if ((ret = RawCommand(cmd, response, info))) {
        return ret;
    }
    return SUCCESS;
```

`system/core/fastboot/fastboot_driver.cpp`:451-459。

走读。`StringPrintf("%s:%08" PRIx32, FB_CMD_DOWNLOAD, size)` 生成形如 `download:00100000` 的字符串——8 位十六进制，零填充。这就是协议里「告诉设备发多少字节」的报文。

`Partitions` 从 getvar 响应解析分区容量：

```cpp
RetCode FastBootDriver::Partitions(std::vector<std::tuple<std::string, uint64_t>>* partitions) {
    std::vector<std::string> all;
    RetCode ret;
    if ((ret = GetVarAll(&all))) {
        return ret;
    }

    std::regex reg("partition-size[[:s:]]*:[[:s:]]*([[:w:]]+)[[:s:]]*:[[:s:]]*0x([[:xdigit:]]+)");
    std::smatch sm;

    for (auto& s : all) {
        if (std::regex_match(s, sm, reg)) {
            std::string m1(sm[1]);
            std::string m2(sm[2]);
            uint64_t tmp = strtoll(m2.c_str(), 0, 16);
            partitions->push_back(std::make_tuple(m1, tmp));
        }
    }
    return SUCCESS;
}
```

`system/core/fastboot/fastboot_driver.cpp`:165-184。

`Partitions` 用 `GetVarAll` 获取设备变量，从形如 `partition-size:<名字>:0x<十六进制>` 的响应中解析分区容量。单次 download 的传输上限由独立变量 `max-download-size` 提供，见 8.10 节。

设备侧（fastbootd）的 getvar 变量实现：

设备侧（fastbootd）的 `getvar` 由 `system/core/fastboot/device/variables.cpp` 实现。关键变量：

| 变量 | 实现要点 | 源码位置 |
| --- | --- | --- |
| `version` | 返回常量 `"0.4"` | variables.cpp:52 |
| `is-userspace` | 无条件返回 `"yes"` | variables.cpp:389-393 |
| `is-logical:<name>` | 先查 super 元数据，再查 GPT；super 优先 | variables.cpp:367-387 |
| `partition-size:<name>` | 打开分区取 `get_block_device_size`；零长度逻辑分区特判返回 `0x0` | variables.cpp:296-318 |
| `max-download-size` | 返回 `kMaxDownloadSizeDefault` 的十六进制 | variables.cpp:264-268 |
| `current-slot` | 取 `device->GetCurrentSlot()`，去掉前导 `_` | variables.cpp:198-203 |
| `slot-count` | 取 BootControl HAL 的 `getNumberSlots()`；无 HAL 返回 `"0"` | variables.cpp:205-213 |
| `has-slot:<name>` | 拼上当前槽后缀，查物理分区或逻辑分区是否存在 | variables.cpp:276-294 |
| `unlocked` | `GetDeviceLockStatus()` 取反 | variables.cpp:270-274 |
| `dynamic-partition` | 读属性 `ro.boot.dynamic_partitions` | variables.cpp:488-491 |
| `snapshot-update-status` | 取 BootControl 1.1 HAL 的 `getSnapshotMergeStatus()`，映射为 `snapshotted`/`merging`/`none` | variables.cpp:449-470 |

```cpp
bool GetPartitionIsLogical(FastbootDevice* device, const std::vector<std::string>& args,
                           std::string* message) {
    if (args.size() < 1) {
        *message = "Missing argument";
        return false;
    }
    // Note: if a partition name is in both the GPT and the super partition, we
    // return "true", to be consistent with prefering to flash logical partitions
    // over physical ones.
    std::string partition_name = args[0];
    if (LogicalPartitionExists(device, partition_name)) {
        *message = "yes";
        return true;
    }
    if (FindPhysicalPartition(partition_name)) {
        *message = "no";
        return true;
    }
    *message = "Partition not found";
    return false;
}

bool GetIsUserspace(FastbootDevice* /* device */, const std::vector<std::string>& /* args */,
                    std::string* message) {
    *message = "yes";
    return true;
}
```

`system/core/fastboot/device/variables.cpp`:367-393。

走读。`GetPartitionIsLogical` 的判定顺序：先查 `LogicalPartitionExists`（super 元数据），再查 `FindPhysicalPartition`（GPT）。注释说明：若同名分区同时存在于 GPT 和 super，返回 `"yes"`——与主机侧「优先刷逻辑分区」的策略一致。`GetIsUserspace` 无条件返回 `"yes"`，因为这份代码只跑在 fastbootd 里；bootloader 侧的实现不返回这个变量（或返回 `"no"`），主机侧据此区分两种模式。

## 8.10 深入：主机侧 flash 流程

> 进入源码，首读可跳过。主线 8.3 节讲主机准备；本节看命令分派、do_flash 的 resize、flash_buf 的 footer 搬移与分片、稀疏限额协商。

命令分派（含动态分区拒绝提示）：

```cpp
        } else if (command == FB_CMD_FLASH) {
            std::string pname = next_arg(&args);

            std::string fname;
            if (!args.empty()) {
                fname = next_arg(&args);
            } else {
                fname = find_item(pname);
            }
            if (fname.empty()) die("cannot determine image filename for '%s'", pname.c_str());

            auto flash = [&](const std::string &partition) {
                if (should_flash_in_userspace(partition) && !is_userspace_fastboot() &&
                    !force_flash) {
                    die("The partition you are trying to flash is dynamic, and "
                        "should be flashed via fastbootd. Please run:\n"
                        "\n"
                        "    fastboot reboot fastboot\n"
                        "\n"
                        "And try again. If you are intentionally trying to "
                        "overwrite a fixed partition, use --force.");
                }
                do_flash(partition.c_str(), fname.c_str());
            };
            do_for_partitions(pname, slot_override, flash, true);
```

`system/core/fastboot/fastboot.cpp`:2143-2167。

走读。`FB_CMD_FLASH` 分支：

1. 取分区名 `pname`。
2. 取镜像文件名：给了就用，没给则 `find_item(pname)` 按约定查找（如 `fastboot flash boot` 自动找 `boot.img`）。找不到直接 `die`。
3. 定义 lambda `flash`：先检查是否该在用户态刷（见 8.12 节），再 `do_flash`。
4. `do_for_partitions(pname, slot_override, flash, true)`：按槽位展开，A/B 设备上 `boot` 可能展开成 `boot_a` 与 `boot_b`。

`flash:raw` 分支不同：它先用 `LoadBootableImage(kernel, ramdisk, second_stage)` 在主机侧组装一个 boot 镜像，再整体下载刷入。这是「不经过构建系统直接拼内核与 ramdisk」的调试路径。

`flashall` 与 `update` 都使用 `FlashAllTool`。它先读取 `android-info.txt` 检查产品要求，再按主机维护的镜像类型分别处理引导关键镜像和系统镜像，中间按需更新 super 元数据，详见 8.11 节。

`do_flash`：逻辑分区先 resize，`load_buf_fd` 算展开长度：

```cpp
static void do_flash(const char* pname, const char* fname) {
    verbose("Do flash %s %s", pname, fname);
    struct fastboot_buffer buf;

    if (!load_buf(fname, &buf)) {
        die("cannot load '%s': %s", fname, strerror(errno));
    }
    if (is_logical(pname)) {
        fb->ResizePartition(pname, std::to_string(buf.image_size));
    }
    std::string flash_pname = repack_ramdisk(pname, &buf);
    flash_buf(flash_pname, &buf);
}

```

`system/core/fastboot/fastboot.cpp`:1342-1355。

走读。`do_flash` 在加载镜像后、发送前做一件事：若目标是逻辑分区（`is_logical` 通过 `getvar is-logical:<name>` 判断），先调 `fb->ResizePartition` 把分区大小调整为镜像的 `image_size`。

`load_buf_fd` 将 sparse 镜像展开后的长度记作 `image_size`，见第 6 章 6.6 节。fastbootd 的 resize 命令通过 liblp 调整 super 元数据中的 extent，是否成功取决于可用空间和分组限制。独立物理分区的大小由分区表规定，普通 flash 沿用该容量。

```cpp
static bool load_buf_fd(unique_fd fd, struct fastboot_buffer* buf) {
    int64_t sz = get_file_size(fd);
    if (sz == -1) {
        return false;
    }

    if (sparse_file* s = sparse_file_import(fd.get(), false, false)) {
        buf->image_size = sparse_file_len(s, false, false);
        sparse_file_destroy(s);
    } else {
        buf->image_size = sz;
    }

    lseek(fd.get(), 0, SEEK_SET);
    int64_t limit = get_sparse_limit(sz);
    buf->fd = std::move(fd);
```

`system/core/fastboot/fastboot.cpp`:889-904。

`flash_buf`：AVB footer 搬移、vbmeta 改写、分片发送：

```cpp
static void flash_buf(const std::string& partition, struct fastboot_buffer *buf)
{
    sparse_file** s;

    if (partition == "boot" || partition == "boot_a" || partition == "boot_b" ||
        partition == "init_boot" || partition == "init_boot_a" || partition == "init_boot_b") {
        copy_avb_footer(partition, buf);
    }

    // Rewrite vbmeta if that's what we're flashing and modification has been requested.
    if (g_disable_verity || g_disable_verification) {
        // The vbmeta partition might have additional prefix if running in virtual machine
        // e.g., guest_vbmeta_a.
        if (android::base::EndsWith(partition, "vbmeta") ||
            android::base::EndsWith(partition, "vbmeta_a") ||
            android::base::EndsWith(partition, "vbmeta_b")) {
            rewrite_vbmeta_buffer(buf, false /* vbmeta_in_boot */);
        } else if (!has_vbmeta_partition() &&
                   (partition == "boot" || partition == "boot_a" || partition == "boot_b")) {
            rewrite_vbmeta_buffer(buf, true /* vbmeta_in_boot */ );
        }
    }

    switch (buf->type) {
        case FB_BUFFER_SPARSE: {
            std::vector<std::pair<sparse_file*, int64_t>> sparse_files;
            s = reinterpret_cast<sparse_file**>(buf->data);
            while (*s) {
                int64_t sz = sparse_file_len(*s, true, false);
                sparse_files.emplace_back(*s, sz);
                ++s;
            }

            for (size_t i = 0; i < sparse_files.size(); ++i) {
                const auto& pair = sparse_files[i];
                fb->FlashPartition(partition, pair.first, pair.second, i + 1, sparse_files.size());
            }
            break;
        }
        case FB_BUFFER_FD:
            fb->FlashPartition(partition, buf->fd, buf->sz);
            break;
        default:
            die("unknown buffer type: %d", buf->type);
    }
```

`system/core/fastboot/fastboot.cpp`:1081-1125。

走读。`flash_buf` 是主机侧发送前的最后一道处理：

1. **AVB footer 搬移**：boot / init_boot 分区调用 `copy_avb_footer`，将镜像末尾的 AVB footer 移至分区末尾（镜像可能比分区小，footer 必须对齐到分区尾部才能被 bootloader 找到）。
2. **vbmeta 改写**：若用户指定了 `--disable-verity` 或 `--disable-verification`，对 vbmeta 分区调用 `rewrite_vbmeta_buffer` 设置标志位。
3. **分片发送**：
   - `FB_BUFFER_SPARSE`：遍历稀疏文件数组，逐个调 `FlashPartition(partition, sparse_file*, size, current, total)`，带进度序号。
   - `FB_BUFFER_FD`：整块调 `FlashPartition(partition, fd, size)`。

`get_sparse_limit`：稀疏限额协商：

```cpp
static int64_t get_sparse_limit(int64_t size) {
    int64_t limit = sparse_limit;
    if (limit == 0) {
        // Unlimited, so see what the target device's limit is.
        // TODO: shouldn't we apply this limit even if you've used -S?
        if (target_sparse_limit == -1) {
            target_sparse_limit = static_cast<int64_t>(get_uint_var("max-download-size"));
        }
        if (target_sparse_limit > 0) {
            limit = target_sparse_limit;
        } else {
            return 0;
        }
    }

    if (size > limit) {
        return std::min(limit, RESPARSE_LIMIT);
    }

    return 0;
}
```

`system/core/fastboot/fastboot.cpp`:867-887。

走读。`get_sparse_limit` 决定是否需要把镜像切成稀疏分片：

1. 用户通过 `-S SIZE` 指定了 `sparse_limit` 时直接用。
2. 否则查设备的 `max-download-size`（只查一次，缓存到 `target_sparse_limit`）。
3. 文件大小超过限额时返回 `min(limit, RESPARSE_LIMIT)`，作为重新切分稀疏片段的上限。
4. 文件大小不超过限额时返回 0，表示按文件整体发送，文件本身仍可能是 sparse 格式。

进入 fastbootd 后 `target_sparse_limit` 被重置为 -1（见 8.12 节），因为 bootloader 与 fastbootd 的 `max-download-size` 可能不同。

## 8.11 深入：设备侧写入与 update-super

> 进入源码，首读可跳过。主线 8.4 节讲设备写入；本节看 Flash 打开分区、稀疏/原始分派、UpdateSuper 重划 super。

`Flash`：打开分区、大小校验、footer 搬移、写入：

```cpp
int Flash(FastbootDevice* device, const std::string& partition_name) {
    PartitionHandle handle;
    if (!OpenPartition(device, partition_name, &handle, O_WRONLY | O_DIRECT)) {
        return -ENOENT;
    }

    std::vector<char> data = std::move(device->download_data());
    if (data.size() == 0) {
        return -EINVAL;
    }
    uint64_t block_device_size = get_block_device_size(handle.fd());
    if (data.size() > block_device_size) {
        return -EOVERFLOW;
    } else if (data.size() < block_device_size &&
               (partition_name == "boot" || partition_name == "boot_a" ||
                partition_name == "boot_b" || partition_name == "init_boot" ||
                partition_name == "init_boot_a" || partition_name == "init_boot_b")) {
        CopyAVBFooter(&data, block_device_size);
    }
    if (android::base::GetProperty("ro.system.build.type", "") != "user") {
        WipeOverlayfsForPartition(device, partition_name);
    }
    int result = FlashBlockDevice(&handle, data);
    sync();
    return result;
}

static void RemoveScratchPartition() {
    AutoMountMetadata mount_metadata;
    android::fs_mgr::TeardownAllOverlayForMountPoint();
}
```

`system/core/fastboot/device/flashing.cpp`:170-200。

走读。设备侧 `Flash` 函数的步骤：

1. `OpenPartition(device, partition_name, &handle, O_WRONLY | O_DIRECT)`：打开分区设备节点。逻辑分区打开的是 dm 设备（`/dev/block/dm-N`），物理分区打开的是 `/dev/block/by-name/<name>`。`O_DIRECT` 绕过页缓存直写存储。
2. 取走 `device->download_data()`——即 download 阶段收到的字节。空数据返回 `-EINVAL`。
3. 大小校验：数据超过分区容量返回 `-EOVERFLOW`。
4. **AVB footer 搬移**（设备侧）：boot / init_boot 分区且数据小于分区时，`CopyAVBFooter` 把数据末尾的 footer 复制到分区末尾。与主机侧 `copy_avb_footer` 是同一逻辑的两端实现。
5. 非 user 构建时 `WipeOverlayfsForPartition`：清除该分区的 overlayfs 上层，避免旧 overlay 遮蔽新写入。
6. `FlashBlockDevice`：实际写入（见下节）。
7. `sync()`：刷盘。

`FlashBlockDevice` 按魔数分派，`WriteCallback` 用 lseek 处理 DONT_CARE：

```cpp
int FlashBlockDevice(PartitionHandle* handle, std::vector<char>& downloaded_data) {
    lseek64(handle->fd(), 0, SEEK_SET);
    if (downloaded_data.size() >= sizeof(SPARSE_HEADER_MAGIC) &&
        *reinterpret_cast<uint32_t*>(downloaded_data.data()) == SPARSE_HEADER_MAGIC) {
        return FlashSparseData(handle, downloaded_data);
    } else {
        return FlashRawData(handle, downloaded_data);
    }
}

```

`system/core/fastboot/device/flashing.cpp`:139-148。

走读。`FlashBlockDevice` 先 `lseek64` 回到分区起始，然后检查数据头 4 字节是否等于 `SPARSE_HEADER_MAGIC`（`0xed26ff3a`）：

- 是稀疏格式：调 `FlashSparseData`，用 `sparse_file_import_buf` 解析后逐 chunk 回调写入。
- 不是：调 `FlashRawData`，顺序写入全部字节。

每个 download 和 flash 周期都从分区开头重新解释该片段。libsparse 以 `DONT_CARE` 段表达片段内要跳过的范围。fastbootd 的写入回调此时调用 `lseek64` 推进位置，其他片段已经写过的范围可以保留下来。

```cpp
int WriteCallback(void* priv, const void* data, size_t len) {
    PartitionHandle* handle = reinterpret_cast<PartitionHandle*>(priv);
    if (!data) {
        return lseek64(handle->fd(), len, SEEK_CUR) >= 0 ? 0 : -errno;
    }
    return FlashRawDataChunk(handle, reinterpret_cast<const char*>(data), len);
}

int FlashSparseData(PartitionHandle* handle, std::vector<char>& downloaded_data) {
    struct sparse_file* file = sparse_file_import_buf(downloaded_data.data(),
                                                      downloaded_data.size(), true, false);
    if (!file) {
        // Invalid sparse format
        return -EINVAL;
    }
    return sparse_file_callback(file, false, false, WriteCallback, reinterpret_cast<void*>(handle));
}
```

`system/core/fastboot/device/flashing.cpp`:121-137。

`UpdateSuperPartition`（主机）与 `UpdateSuper`（设备）：

Android 13 主机的整机刷写流程找到 `super_empty.img` 时，在 fastbootd 下载它并发送 `update-super:<super 分区名>`。设备用它更新逻辑分区表，后续的分区 flash 再写入各自的镜像。直接发出的 `flash:super` 则由普通 flash 处理，完整的 `super.img` 内可以包含分区数据。

```cpp
void FlashAllTool::UpdateSuperPartition() {
    unique_fd fd = source_.OpenFile("super_empty.img");
    if (fd < 0) {
        return;
    }
    if (!is_userspace_fastboot()) {
        reboot_to_userspace_fastboot();
    }

    std::string super_name;
    if (fb->GetVar("super-partition-name", &super_name) != fastboot::RetCode::SUCCESS) {
        super_name = "super";
    }
    fb->Download(super_name, fd, get_file_size(fd));

    std::string command = "update-super:" + super_name;
    if (wipe_) {
        command += ":wipe";
    }
    fb->RawCommand(command, "Updating super partition");
```

`system/core/fastboot/fastboot.cpp`:1557-1576。

```cpp
bool UpdateSuper(FastbootDevice* device, const std::string& super_name, bool wipe) {
    std::vector<char> data = std::move(device->download_data());
    if (data.empty()) {
        return device->WriteFail("No data available");
    }

    std::unique_ptr<LpMetadata> new_metadata = ReadFromImageBlob(data.data(), data.size());
    if (!new_metadata) {
        return device->WriteFail("Data is not a valid logical partition metadata image");
    }

    if (!FindPhysicalPartition(super_name)) {
        return device->WriteFail("Cannot find " + super_name +
                                 ", build may be missing broken or missing boot_devices");
    }

    std::string slot_suffix = device->GetCurrentSlot();
    uint32_t slot_number = SlotNumberForSlotSuffix(slot_suffix);

    std::string other_slot_suffix;
    if (!slot_suffix.empty()) {
        other_slot_suffix = (slot_suffix == "_a") ? "_b" : "_a";
    }

    // If we are unable to read the existing metadata, then the super partition
    // is corrupt. In this case we reflash the whole thing using the provided
    // image.
    std::unique_ptr<LpMetadata> old_metadata = ReadMetadata(super_name, slot_number);
    if (wipe || !old_metadata) {
        if (!FlashPartitionTable(super_name, *new_metadata.get())) {
            return device->WriteFail("Unable to flash new partition table");
        }
        RemoveScratchPartition();
        sync();
        return device->WriteOkay("Successfully flashed partition table");
    }

    std::set<std::string> partitions_to_keep;
    bool virtual_ab = android::base::GetBoolProperty("ro.virtual_ab.enabled", false);
    for (const auto& partition : old_metadata->partitions) {
        // Preserve partitions in the other slot, but not the current slot.
        std::string partition_name = GetPartitionName(partition);
        if (!slot_suffix.empty()) {
            auto part_suffix = GetPartitionSlotSuffix(partition_name);
            if (part_suffix == slot_suffix || (part_suffix == other_slot_suffix && virtual_ab)) {
                continue;
            }
        }
        std::string group_name = GetPartitionGroupName(old_metadata->groups[partition.group_index]);
        // Skip partitions in the COW group
        if (group_name == android::snapshot::kCowGroupName) {
            continue;
        }
        partitions_to_keep.emplace(partition_name);
    }

    // Do not preserve the scratch partition.
    partitions_to_keep.erase("scratch");

```

`system/core/fastboot/device/flashing.cpp`:202-260。

设备端处理 `update-super` 时按以下顺序检查和写入。

1. 取 download 数据，`ReadFromImageBlob` 解析为 liblp 元数据。解析失败报「Data is not a valid logical partition metadata image」。
2. 确认 super 物理分区存在（`FindPhysicalPartition`）。
3. 取当前槽号，计算另一槽后缀。
4. 读旧元数据（`ReadMetadata`）。若 wipe 或旧元数据损坏：直接 `FlashPartitionTable` 写入新分区表，清除 scratch 分区，返回。
5. 否则从旧元数据筛选要保留的分区。普通 A/B 跳过当前槽分区，Virtual A/B 也跳过带另一槽后缀的分区，两者都排除 COW 组和 `scratch`。
6. 后续调用 `UpdateAllPartitionMetadata` 把新元数据写入 super 的所有副本（主 + 备份），同时保留 `partitions_to_keep` 中分区的数据不动。

保留项需要与新布局兼容。若无法将它们导入新元数据，设备会报需要 wipe。写入布局成功后，各逻辑分区的数据仍由后续 flash 提供。

## 8.12 深入：fastbootd 判定与进入

> 进入源码，首读可跳过。主线 8.5 节讲为什么要 fastbootd；本节看主机判定、拒绝条件、进入流程和服务定义。

为什么 bootloader 刷不了动态分区：

独立物理分区可以从设备分区表定位。启用动态分区时，`system`、`vendor` 等逻辑分区由 super 元数据描述，可能横跨多个不连续区间。

在 Android 13 的标准单分区刷写流程中，fastbootd 用 liblp 查找和调整这些区间，再用 device-mapper 建立对应的块设备。完整 super 镜像的整分区写入又有自己的路径，见 8.11 节。

`should_flash_in_userspace` 用本地 super_empty.img 判断：

```cpp
static bool should_flash_in_userspace(const std::string& partition_name) {
    if (!get_android_product_out()) {
        return false;
    }
    auto path = find_item_given_name("super_empty.img");
    if (path.empty() || access(path.c_str(), R_OK)) {
        return false;
    }
    auto metadata = android::fs_mgr::ReadFromImageFile(path);
    if (!metadata) {
        return false;
    }
    for (const auto& partition : metadata->partitions) {
        auto candidate = android::fs_mgr::GetPartitionName(partition);
        if (partition.attributes & LP_PARTITION_ATTR_SLOT_SUFFIXED) {
            // On retrofit devices, we don't know if, or whether, the A or B
            // slot has been flashed for dynamic partitions. Instead we add
            // both names to the list as a conservative guess.
            if (candidate + "_a" == partition_name || candidate + "_b" == partition_name) {
                return true;
            }
        } else if (candidate == partition_name) {
            return true;
        }
```

`system/core/fastboot/fastboot.cpp`:1777-1800。

走读。`should_flash_in_userspace(partition_name)` 的判定步骤：

1. 没有 `ANDROID_PRODUCT_OUT` 环境变量时返回 false——不知道构建产物在哪，无法判断。
2. 查找 `super_empty.img`，找不到或不可读则返回 false。
3. `ReadFromImageFile` 读出其中的 liblp 元数据。
4. 遍历元数据里的分区名：带 `LP_PARTITION_ATTR_SLOT_SUFFIXED` 的（retrofit 设备）同时匹配 `_a` 与 `_b` 两个名字；否则精确匹配。命中则返回 true。

`super_empty.img` 描述产品的初始动态分区布局。用本地 `lpdump` 读取车机样本的 4592 字节文件，可看到 `system`、`system_ext`、`product` 与 `vendor` 的记录及空的 extent 列表。主机侧模式提示使用这份构建期布局，设备当前的实际布局由设备侧查询判断。

拒绝条件与 `is_userspace_fastboot`：

三个条件同时满足才拒绝（见 8.10 节代码）：

1. `should_flash_in_userspace(partition)`：目标是动态分区。
2. `!is_userspace_fastboot()`：当前不在用户态 fastboot。
3. `!force_flash`：用户没加 `--force`。

拒绝时主机会提示用 `fastboot reboot fastboot` 切换模式。错误里给出的 `--force` 是有意覆盖特定物理分区时绕过主机提示的选项，逻辑分区写入仍需要 fastbootd 的映射能力。

`is_userspace_fastboot` 的实现：

```cpp
static bool is_userspace_fastboot() {
    std::string value;
    return fb->GetVar("is-userspace", &value) == fastboot::SUCCESS && value == "yes";
}
```

`system/core/fastboot/fastboot.cpp`:1371-1374。

这个函数将 `getvar is-userspace` 查询成功且值为 `yes` 视为 fastbootd 模式。

`reboot_to_userspace_fastboot` 与 recovery 的 boot-fastboot 处理：

```cpp
static void reboot_to_userspace_fastboot() {
    fb->RebootTo("fastboot");

    auto* old_transport = fb->set_transport(nullptr);
    delete old_transport;
```

`system/core/fastboot/fastboot.cpp`:1376-1380。

走读。`reboot_to_userspace_fastboot` 的完整流程：

1. `fb->RebootTo("fastboot")`：发送 `reboot-fastboot` 命令。
2. 释放旧 transport 对象——设备重启后 USB 会重新枚举，旧连接失效。
3. 等待 1 秒让连接关闭。
4. `open_device()` 重新建立 USB 连接。
5. 再次检查 `is_userspace_fastboot()`，失败则 `die`（「one or more components might be unbootable」）。
6. 重置 `target_sparse_limit = -1`，下次 flash 时重新查询 fastbootd 的 `max-download-size`。

bootloader 可以通过 Bootloader Control Block（BCB）中的 `boot-fastboot` 告知 recovery 进入该模式。Android 13 的 recovery 读取这个命令，在没有其他参数时补入 `--fastboot`，随后走 fastbootd 的启动路径。

```cpp
  // Finally, if no arguments were specified, check whether we should boot
  // into fastboot or rescue mode.
  if (args.size() == 1 && boot_command == "boot-fastboot") {
    args.emplace_back("--fastboot");
  } else if (args.size() == 1 && boot_command == "boot-rescue") {
    args.emplace_back("--rescue");
  }
```

`bootable/recovery/recovery_main.cpp`:163-169。

fastbootd 的服务定义：

```rc
service fastbootd /system/bin/fastbootd
    disabled
    group system
    seclabel u:r:fastbootd:s0
```

`bootable/recovery/etc/init.rc`:93-96。

fastbootd 在 recovery 的 init.rc 中标为 `disabled`，启动由 `sys.usb.config=fastboot` 的属性触发器负责。它以 `u:r:fastbootd:s0` 运行，recovery 进程使用自己的 SELinux 域。

## 8.13 深入：misc 分区与 BCB 布局

> 进入源码，首读可跳过。主线 8.6 节给了 misc 用途表；本节看偏移常量定义和 BCB 结构体字段。

misc 分区前 64 KiB 的偏移约定：

`misc` 分区为 bootloader、recovery 和系统提供共享存储。AOSP Android 13 定义了前 64 KiB 的用途。

| 偏移 | 大小 | 用途 | 写入者 |
| --- | --- | --- | --- |
| 0 | 2 KiB | bootloader_message（BCB） | bootloader / recovery / 系统 |
| 2 KiB | 14 KiB | vendor 私有空间 | 厂商 bootloader |
| 16 KiB | 16 KiB | A/B 设备的 wipe package 数据 | uncrypt / recovery |
| 32 KiB | 32 KiB | 系统空间（Virtual A/B 状态等） | 系统 / update_engine |

```cpp
// Note that these offsets are admitted by bootloader,recovery and uncrypt, so they
// are not configurable without changing all of them.
constexpr size_t BOOTLOADER_MESSAGE_OFFSET_IN_MISC = 0;
constexpr size_t VENDOR_SPACE_OFFSET_IN_MISC = 2 * 1024;
constexpr size_t WIPE_PACKAGE_OFFSET_IN_MISC = 16 * 1024;
constexpr size_t SYSTEM_SPACE_OFFSET_IN_MISC = 32 * 1024;
constexpr size_t SYSTEM_SPACE_SIZE_IN_MISC = 32 * 1024;
```

`bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h`:30-36。

这些偏移是 bootloader、recovery 和 uncrypt 的共享约定。AOSP 参考实现使用 2 KiB 之后的空间存放选槽控制数据，通过 32 KiB 开始的系统空间存放 Virtual A/B 合并状态。

`bootloader_message`（BCB）结构体，共 2048 字节：

```cpp
struct bootloader_message {
    char command[32];
    char status[32];
    char recovery[768];

    // The 'recovery' field used to be 1024 bytes.  It has only ever
    // been used to store the recovery command line, so 768 bytes
    // should be plenty.  We carve off the last 256 bytes to store the
    // stage string (for multistage packages) and possible future
    // expansion.
    char stage[32];

    // The 'reserved' field used to be 224 bytes when it was initially
    // carved off from the 1024-byte recovery field. Bump it up to
    // 1184-byte so that the entire bootloader_message struct rounds up
    // to 2048-byte.
    char reserved[1184];
};
```

`bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h`:67-84。

BCB 共 2048 字节，有五个字段。

1. `command[32]` 用于传递引导命令，例如 `boot-recovery` 和 `boot-fastboot`。recovery 会在工作结束时清除保留的 BCB 消息。
2. `status[32]`：bootloader 写给系统的完成状态（已废弃，Froyo 后不再使用）。
3. `recovery[768]`：recovery 命令行参数，如 `"--update_package=/cache/update.zip"`。
4. `stage[32]`：多阶段包的进度标记，格式 `"1/3"`。
5. `reserved[1184]`：保留，凑整 2048。

注释说明 `slot_suffix` 曾在此结构中，但会被 recovery/uncrypt 意外清除，所以移到了 `bootloader_message_ab`。