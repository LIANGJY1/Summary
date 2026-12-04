# 第 7 章 AVB 校验与镜像签名：镜像怎样获得设备信任

第 2 章测量 `system.img` 时，我们留下了一个悬念：整文件大小是 `1,279,827,968` 字节，但用 `dumpe2fs` 查出的 ext4 文件系统本体只有 `1,259,540,480` 字节——凭空多出的 **2,028 万字节**藏在镜像尾部，到底是什么？另一方面，许多车机开发者在调试阶段都踩过同一个坑：把 `system.img` 解包改了一行配置再重新打包刷回设备，结果开机直接卡在红色警告界面或反复重启。

答案就在第二卷·构建篇（T1）的最后一环——**AVB（Android Verified Boot，Android 验证启动）**。本章拆解构建期如何给大分区生成哈希树与前向纠错（FEC）、如何用 `vbmeta` 搭起逐级链式信任，以及现代 Android 引导分区（`boot`/`init_boot`/`vendor_boot`）在 GKI 架构下的格式演进。至于设备上电后 Bootloader 如何验签、内核 `dm-verity` 如何按块实时校验，留待第四卷（第 10、11 章）沿开机时间轴展开。

---

## 7.1 设计动机：为什么不直接给几 GB 的镜像做数字签名

保证只读分区未被篡改，最朴素的想法是"用私钥对整个 `system.img` 算一次 RSA 签名，开机时 Bootloader 全部读进内存验签"。但在真实设备上，这种方案根本不可行：

- **启动延迟不可接受**：`system` + `vendor` + `product` 动辄数 GB，开机阶段在 Bootloader 里全盘读取并计算哈希会直接把冷启动拖慢数秒甚至十几秒（车机对冷启动和倒车影像响应时间有严苛要求）。
- **单点密钥耦合**：如果 `system`（AOSP/平台侧）与 `vendor`（SoC 厂商侧）由同一把私钥整体签名，Treble 追求的独立升级就会瞬间失效。

AVB 用**分层哈希 + 链式签名**优雅地解决了这两个矛盾：

1. **签名只覆盖极小的 `vbmeta` 结构**（通常仅几 KB），而非数 GB 的分区数据。
2. **小分区用整体哈希（Hash），大分区用哈希树（Hashtree）**：`boot`、`vendor_boot`、`dtbo` 等几 MB 到几十 MB 的引导分区在开机时本就要整体加载，直接算单个哈希写入 `vbmeta`；`system`、`vendor`、`product` 等大分区则把每个 4 KiB 数据块层层向上算出 Merkle 哈希树，**只把几十字节的根哈希（Root Digest）放进 `vbmeta` 签名**，整棵哈希树追加在分区尾部。开机时 Bootloader 只需验签 `vbmeta` 拿到可信根哈希，运行时由内核 `dm-verity` 按需对读到的每个数据块沿树回溯校验。
3. **链式分区（Chain Partition）解耦签名权**：顶层 `vbmeta.img` 不必直接包含 `system` 的根哈希，而是存放一条指向 `system` 的**链式描述符**，声明"校验 `system` 尾部的独立 `vbmeta` 时，请使用这把公钥"。这样平台侧与芯片侧可以用各自独立的密钥签名。

```mermaid
flowchart TD
    HW["硬件信任根 / OEM 公钥\n(烧录于熔丝或只读存储)"] -->|"验签顶层 vbmeta"| Top["vbmeta.img\n(SHA256_RSA4096)"]
    Top -->|"Hash Descriptor\n(整分区一次校验)"| VB["vendor_boot 分区\n(1.94 MB, sha256)"]
    Top -->|"Hashtree Descriptor\n(直接存根哈希)"| Prod["product / vendor / system_ext\n(数据 + Hashtree + FEC)"]
    Top -->|"Chain Partition Descriptor\n(下发 system 公钥指纹)"| SysMeta["system.img 尾部 vbmeta\n(SHA256_RSA2048)"]
    SysMeta -->|"Hashtree Descriptor\n(Root Digest)"| SysTree["system.img 哈希树\n(sha256, 9.92 MB)"]
    SysTree -->|"dm-verity 按块校验\n+ FEC 纠位翻转"| SysData["system.img ext4 数据\n(1.26 GB)"]
```

此外，闪存介质长期使用可能出现偶发的物理位翻转（bit-flip）。如果不加处理，`dm-verity` 会把物理坏位误判为恶意篡改导致系统崩溃。因此 AVB 在哈希树之后还常追加一段 **FEC（Forward Error Correction，前向纠错）**数据（基于 Reed-Solomon 纠错码）：校验失败时先尝试用 FEC 纠正极少量位错误，既提升了车规级长期存储可靠性，又无法掩盖攻击者的有意篡改。

---

## 7.2 `vbmeta` 结构与五种描述符

无论是独立的 `vbmeta.img`，还是追加在分区尾部的嵌入式 vbmeta，其二进制格式完全统一（定义于 `external/avb/libavb/avb_vbmeta_image.h`），由紧密排列的三块组成：

- **头块（Header Block，固定 256 字节）**：以 4 字节魔数 `"AVB0"` 开头，记录所需 `libavb` 最低版本、认证块与辅助块的长度、签名算法枚举（`algorithm_type`）、各字段偏移以及防回滚版本号 `rollback_index`。
- **认证块（Authentication Block）**：存放对"头块 + 辅助块"计算的哈希值与数字签名。
- **辅助块（Auxiliary Block）**：存放用于验签的公钥（Bootloader 会将其与内置受信公钥比对）以及一组**描述符（Descriptors）**。

描述符是 `vbmeta` 真正承载业务语义的载体，`external/avb/libavb/avb_descriptor.h` 定义了五种标签：

| 描述符类型 | 适用对象与核心字段 |
| --- | --- |
| `Hash` | 小分区整体校验：分区名、哈希算法、盐（salt）、摘要（digest） |
| `Hashtree` | 大分区按块校验：`image_size`、`tree_offset/size`、`data/hash_block_size`、`fec_num_roots/offset/size`、`hash_algorithm`、`root_digest` |
| `Chain Partition` | 信任链委托：目标分区名、`rollback_index_location`、下一级验签公钥 |
| `Property` | 键值元数据：OS 版本、构建指纹、安全补丁日期（如 `com.android.build.system.security_patch`） |
| `Kernel Cmdline` | 验签通过后由 Bootloader 追加到内核命令行的安全参数 |

这里有一个极易混淆但非常关键的机制——**防回滚索引（Rollback Index）**。每个 `vbmeta` 都携带一个单调递增的整数 `rollback_index`（通常编码为安全补丁日期的 Unix 时间戳），并指定存入硬件防篡改存储（RPMB/安全区）的槽位号 `rollback_index_location`。Bootloader 启动新版本后更新硬件记录的最大值；此后若有人试图刷回带有已知漏洞的旧镜像，即便旧镜像签名完全合法，只要其 `rollback_index` 小于硬件记录值，Bootloader 就会直接拒绝启动。

---

## 7.3 真实产物取证：解开 `system.img` 20 MB 尾部之谜

用主机工具 `$ANDROID_HOST_OUT/bin/avbtool info_image` 直接剖析 AAOS 13 样本的 `vbmeta.img` 和 `system.img`，可以把上面的理论精确落到每一个字节。

先看顶层 `$ANDROID_PRODUCT_OUT/vbmeta.img` 的关键输出：

```text
Header Block:             256 bytes
Authentication Block:     576 bytes
Auxiliary Block:          3648 bytes
Algorithm:                SHA256_RSA4096
Rollback Index:           0          (Rollback Index Location: 0)
Descriptors:
    Chain Partition descriptor:
      Partition Name:          system
      Rollback Index Location: 1
      Public key (sha1):       cdbb77177f731920bbe0a0f94f84d9038ae0617d
    Hash descriptor:           (vendor_boot, 1939456 bytes, sha256)
    Hashtree descriptor:       (product, 261509120 bytes, tree 2064384 bytes, FEC 2088960 bytes, sha1)
    Hashtree descriptor:       (vendor / system_ext, sha1)
```

再看 `$ANDROID_PRODUCT_OUT/system.img` 尾部的 AVB footer 与嵌入式 vbmeta：

```text
Footer version:           1.0
Image size:               1279827968 bytes
Original image size:      1259540480 bytes
VBMeta offset:            1279508480
VBMeta size:              1728 bytes
--
Algorithm:                SHA256_RSA2048
Rollback Index:           1677974400  (对应 2023-03-05 安全补丁时间戳)
Public key (sha1):        cdbb77177f731920bbe0a0f94f84d9038ae0617d
Descriptors:
    Hashtree descriptor:
      Version of dm-verity:  1
      Image Size:            1259540480 bytes
      Tree Offset:           1259540480   (Tree Size: 9924608 bytes)
      Data/Hash Block Size:  4096 bytes
      FEC num roots:         2
      FEC offset:            1269465088   (FEC size: 10043392 bytes)
      Hash Algorithm:        sha256
      Partition Name:        system
```

对照这两份输出，第 2 章留下的 2,028 万字节尾部布局瞬间完全透明：

```text
0                  1,259,540,480      1,269,465,088      1,279,508,480    1,279,827,968
├────────────────────────┼──────────────────┼──────────────────┼───────────┼────────────┤
│    ext4 文件系统本体    │  Hashtree (sha256)│   FEC (2 roots)  │  vbmeta   │ 填充+Footer│
│      1,259,540,480 B   │    9,924,608 B   │   10,043,392 B   │  1,728 B  │  ~317 KB   │
```

同时还能核对出三个重要事实：
1. **信任链严格闭合**：`system.img` 内嵌 vbmeta 的公钥 SHA-1 指纹 `cdbb7717...` 与顶层 `vbmeta.img` 中 Chain Partition 描述符里声明的公钥指纹逐字一致。
2. **两种算法各自独立**：顶层 vbmeta 签名用 `SHA256_RSA4096`，`system` 链式 vbmeta 签名用 `SHA256_RSA2048`；而运行时逐块校验的树内哈希算法，样本中 `system` 用 `sha256`，`product`/`vendor`/`system_ext` 则用 `sha1`。
3. **测试密钥标识开发构建**：查看 `$ANDROID_PRODUCT_OUT/obj/PACKAGING/systemimage_intermediates/system_image_info.txt`，可以看到构建期写入 AVB 的完整参数：
   ```text
   avb_system_hashtree_enable=true
   avb_system_add_hashtree_footer_args=--hash_algorithm sha256 ... --rollback_index 1677974400
   avb_system_key_path=external/avb/test/data/testkey_rsa2048.pem
   avb_system_algorithm=SHA256_RSA2048
   avb_system_rollback_index_location=1
   ```
   `build_image.py` 在打包收尾阶段调用 `avbtool add_hashtree_footer`（小分区调 `add_hash_footer`，顶层调 `make_vbmeta_image`）写入上述数据。看到 `testkey_rsa2048.pem` 即可一眼识别这是开发构建；**`user` 量产版本必须在 `target_files` 签名阶段替换为厂商私有密钥**。

---

## 7.4 引导分区分工与 GKI 镜像头演进

除了文件系统大分区，启动链最前端的引导分区同样受 AVB 保护。在 Android 13 的 **GKI（Generic Kernel Image，通用内核镜像）** 架构下，为了将 Google 维护的通用内核与芯片厂商的板级代码彻底剥离，引导分区被清晰地拆分为四个：

| 分区 | 存放内容 | AVB 校验方式 |
| --- | --- | --- |
| `boot` | GKI 通用内核镜像（v4 起可附加 GKI 认证签名段）；老布局或非 `init_boot` 设备也含通用 ramdisk | `Hash` |
| `init_boot` | 通用 ramdisk（含第一阶段 `init`）。Android 13 首发设备由 `BUILDING_INIT_BOOT_IMAGE` 启用，将 ramdisk 从 `boot` 剥离 | `Hash` |
| `vendor_boot` | 厂商 ramdisk（含板级内核模块 DLKM / recovery 资源）、DTB、厂商 cmdline 与 `bootconfig` | `Hash` |
| `dtbo` | 设备树覆盖片段，用于同一 SoC 下不同车型/板级的硬件差异 | `Hash` |

这一架构演进直接反映在 `system/tools/mkbootimg/include/bootimg/bootimg.h` 的镜像头版本变化中：

- **v3 头的解耦**：`boot_img_hdr_v3`（魔数 `"ANDROID!"`）将页大小写死为 4096 字节，并把与硬件强绑定的物理加载地址（`kernel_addr`、`ramdisk_addr`）与 `page_size` 全部迁出到 `vendor_boot_img_hdr_v3`（魔数 `"VNDRBOOT"`），让 `boot.img` 真正做到板级无关。
- **v4 头的增强**：`boot_img_hdr_v4` 追加 `signature_size` 支持 GKI 认证签名；`vendor_boot_img_hdr_v4` 则引入**多厂商 ramdisk 表**（区分 `PLATFORM`、`RECOVERY`、`DLKM` 类型，按启动模式按需加载）以及末尾的 **`bootconfig` 段**——Bootloader 会把它紧接在通用 ramdisk 之后传给内核，供内核通过 `/proc/bootconfig` 暴露构建期启动参数（第 11 章）。

构建期在 `build/make/core/board_config.mk` 与 `Makefile` 中通过 `BUILDING_INIT_BOOT_IMAGE`、`BOARD_USES_RECOVERY_AS_BOOT` 和 `BOARD_BUILD_SYSTEM_ROOT_IMAGE` 决定通用 ramdisk 最终打进 `boot` 还是 `init_boot`——一旦板级配置冲突（例如同时开启 `PRODUCT_BUILD_INIT_BOOT_IMAGE` 与 `BOARD_USES_RECOVERY_AS_BOOT`），构建会直接报错拦截，避免产出无法引导的镜像。

---

## 7.5 实战排查与避坑指南

### 场景 1：改了 `system.img` 或跨版本线刷后，开机卡在 Verity / 验签失败

- **现象**：修改只读分区文件重新打包，或只单刷了 `system.img` 没刷 `vbmeta.img`，开机后 Bootloader 报 `dm-verity corruption` / `vbmeta verification failed`，或者挂载 `/system` 时因 `fstab` 的 `avb=vbmeta` 标志失败。
- **根因**：① 分区内容变了，但 `system.img` 尾部哈希树未重算，或顶层 `vbmeta.img` 里记录的根哈希/链式公钥指纹与新镜像不匹配；② 刷入了 `rollback_index` 低于设备硬件记录的旧镜像，触发防回滚拦截。
- **排查命令**：
  ```bash
  # 对比顶层 vbmeta.img 与目标分区的公钥指纹、Root Digest 与 Rollback Index
  "$ANDROID_HOST_OUT/bin/avbtool" info_image --image "$ANDROID_PRODUCT_OUT/vbmeta.img"
  "$ANDROID_HOST_OUT/bin/avbtool" info_image --image "$ANDROID_PRODUCT_OUT/system.img"
  ```
- **解法**：若修改了非链式分区（如 `product`/`vendor`），必须同步重刷 `vbmeta.img`；若在解锁的 `userdebug` 开发机上临时调试，可通过 `fastboot flash --disable-verity --disable-verification vbmeta vbmeta.img`（第 8 章）关闭校验位；若触发防回滚，则只能刷入 `rollback_index` 不低于当前记录的新版镜像（除非解锁设备跳过强制回滚检查）。

### 场景 2：为什么我在开发机上能 `adb remount` 改 `/system`，同事的机器却不行

- **现象**：同一份调试步骤，一台车机可以 `adb root && adb remount` 后往 `/system` 推 APK，另一台报错 `Read-only file system` 或 `verity is enabled`。
- **根因**：① 量产 `user` 版本使用厂商正式密钥、强制开启 AVB 与 `dm-verity`，且不允许 `adb disable-verity`；② 即使都是 `userdebug`，未执行 `adb disable-verity` 并重启的机器，`/system` 仍受只读与 `dm-verity` 保护（且 `remount` 依赖 scratch/overlayfs，见第 8、11 章）。
- **排查命令**：
  ```bash
  adb shell getprop ro.build.type           # user 还是 userdebug
  adb shell getprop ro.boot.verifiedbootstate  # green / orange
  adb shell getprop ro.boot.veritymode      # enforcing / disabled
  ```
- **解法**：明确区分开发机与量产机的信任边界——运行时永远不要假设应用或服务能写入 `/system`。系统应用的正式更新只能走 OTA 整分区替换（第 9 章）或作为更新包安装到 `/data` 覆盖（第 16 章）。

### 场景 3：`unpack_bootimg` 拆包发现 `boot.img` 里没有 ramdisk

- **现象**：排查第一阶段 `init` 或 `fstab` 时解开 `boot.img`，发现 `ramdisk_size` 为 0。
- **根因**：Android 13 GKI 架构将通用 ramdisk 移到了 `init_boot.img`，把板级 `fstab`/驱动模块移到了 `vendor_boot.img`。
- **排查命令**：
  ```bash
  "$ANDROID_HOST_OUT/bin/unpack_bootimg" --boot_img "$ANDROID_PRODUCT_OUT/boot.img" --out /tmp/boot_out
  "$ANDROID_HOST_OUT/bin/unpack_bootimg" --boot_img "$ANDROID_PRODUCT_OUT/vendor_boot.img" --out /tmp/vboot_out
  ```
- **解法**：通用 `init` 与通用 ramdisk 去查 `init_boot.img`（若有），板级 `fstab`、DTB 与 `bootconfig` 去查 `vendor_boot.img`。

---

## 本章核心要点

- **AVB 核心设计**：分层哈希 + 签名——只对极小的 `vbmeta` 签名，小分区用 `Hash` 整体校验，大分区用 `Hashtree` + `dm-verity` 按块按需校验，辅以 `FEC` 抵御闪存位翻转。
- **链式信任与防回滚**：`vbmeta` 由 256 字节头块（`"AVB0"`）、认证块与辅助块（公钥 + 五种描述符）组成；`Chain Partition` 解耦不同分区的签名密钥，`rollback_index` 阻止刷回存在漏洞的旧版本。
- **镜像尾部真相**：`system.img` 尾部依次排列着哈希树、FEC、内嵌 vbmeta 与 footer；开发构建默认使用 `testkey`，量产 `user` 版本必须替换为厂商私钥。
- **GKI 引导分区拆分**：`boot`（通用内核）、`init_boot`（通用 ramdisk）、`vendor_boot`（厂商 ramdisk/DTB/bootconfig）与 `dtbo` 各司其职。
- **第二卷收官与衔接**：至此，第二卷·构建篇（T1）全部走完——模块经过选包暂存（第 5 章）、镜像打包（第 6 章）、AVB 签名（第 7 章），已经成为躺在开发机上的可信镜像。下一卷**第三卷·烧录与升级篇（T2）**将把这些镜像写入设备存储：第 8 章先看开发与产线最常用的 Fastboot USB 线刷。

---

[← 上一章：第 6 章 镜像打包与稀疏格式](06-镜像打包与稀疏格式.md) | [返回总目录](../README.md) | [下一章：第 8 章 Fastboot 线刷与槽位 →](../03-烧录与升级篇/08-Fastboot线刷与槽位.md)
