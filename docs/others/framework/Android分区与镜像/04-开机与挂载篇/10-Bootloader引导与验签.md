# 第 10 章 Bootloader 引导与验签

刚刷完自己编译的 `boot.img` 或 `system.img`，按下电源键，屏幕没有出现熟悉的开机动画，而是定格在一行刺眼的警告上：

> **Your device is corrupt. It can't be trusted and will not boot.**

有时更诡异：屏幕上没有任何报错，车机只是反复重启两三次，最后莫名其妙退回了 OTA 升级前的旧系统版本。

这两类“开机第一步就翻车”的现场，甚至还没轮到 Linux 内核出场——它们全部发生在 **Bootloader（引导加载器）** 阶段。第二卷把源码打包成了带签名的可信镜像，第三卷通过 Fastboot 或 OTA 把镜像写进了闪存分区；从本章起进入第四卷（开机与挂载篇），视角切回设备上电的那一刻：静态躺在闪存里的镜像，如何经由四棒接力变成运行中的 Android 系统？

- **第 10 章（本章）**：Bootloader 选槽、装载启动材料、执行 AVB 验签与四色状态裁决，跳转内核。
- **第 11 章**：`init` 第一阶段解包 ramdisk、映射 `super` 逻辑分区、叠加 `dm-verity`、挂载 `system` 并切根。
- **第 12 章**：`init` 第二阶段加载 SELinux 策略并完成域转换、初始化属性服务、解析 `.rc` 触发链与激活 APEX。
- **第 13 章**：两段 `mount_all`、Metadata 加密与 FBE 双层解密、`post-fs-data` 与 Direct Boot 就绪。

本章拆解第一棒 Bootloader 的完整启动状态机、启动材料内存交接、AVB 信任链契约与四色启动状态，以及高频开机拦截问题的排查方法。文中构建产物与主机工具路径统一用 `$ANDROID_PRODUCT_OUT`、`$ANDROID_HOST_OUT` 表示。

---

## 10.1 设计动机与职责边界：Bootloader 做什么、不做什么

应用处理器上电后，最先运行的是固化在芯片只读存储器里的 BootROM（PBL），由它校验并拉起下一级引导程序（如 Qualcomm 平台的 XBL/ABL 或通用平台的 U-Boot），统称为 **Bootloader**。

这个阶段的环境极度受限：没有 Linux 内核、没有虚拟文件系统挂载表、没有多任务调度器，也没有动辄数 GB 分区的随机按需读取能力。因此，Android 为 Bootloader 划定了极其清晰的职责边界——只做三件必须赶在内核启动前完成的事：

1. **选定启动模式与槽位**：读取 `misc` 分区中的 BCB（Bootloader Control Block）与 A/B 槽位元数据，决定是正常启动、进入 recovery，还是进入用户态 `fastbootd`；若是正常启动，选出优先级最高且可启动的槽位（`_a` 或 `_b`）。
2. **装载启动材料并建立信任根**：从引导分区读出内核镜像、ramdisk、设备树与启动参数；用硬件绑定的公钥验证顶层 `vbmeta` 签名与回滚索引，逐一校验引导分区的完整性，并裁决设备的 Verified Boot 启动状态（Green / Yellow / Orange / Red）。
3. **整理交接契约并跳转内核**：把内核、合并后的设备树、ramdisk 放进指定物理内存地址，将 AVB 验签结果与策略参数拼入内核命令行和 `bootconfig`，最后把 CPU 控制权交给内核入口。

> **为什么 Bootloader 不校验整个 `system` 分区？**
> `system`、`vendor` 等分区动辄数 GB，如果在 Bootloader 单线程 I/O 环境下全盘计算哈希，每次开机都要白白耗掉数秒甚至十几秒。Android 将 AVB 信任链拆成前后两半：**Bootloader 只校验 `vbmeta` 签名本身，提取大分区哈希树的根哈希与策略模式（如 `androidboot.veritymode=enforcing`）传给下一棒**；真正的“按 4 KiB 数据块随读随验”，留给第 11 章的 `init` 第一阶段与内核 `dm-verity` 接力完成。

---

## 10.2 启动状态机：从上电到跳转内核

把选槽、BCB 分流、验签与回滚保护串起来，Bootloader 内部运行着一套确定性的启动状态机：

```mermaid
flowchart TD
    PWR["上电 / BootROM 校验并拉起 Bootloader"] --> BCB{"读取 misc 分区 BCB command"}
    BCB -- "boot-fastboot" --> FBD["加载 recovery/fastbootd 镜像<br/>进入用户态 fastbootd"]
    BCB -- "boot-recovery" --> REC["进入 Recovery 模式"]
    BCB -- "空 (正常启动)" --> SLOT["读取 A/B 槽位元数据<br/>选出 priority 最高的可启动槽"]

    SLOT --> TRIES{"槽位已标记 successful?"}
    TRIES -- "否 (OTA 首次尝试)" --> DEC["tries_remaining 减 1<br/>若耗尽则切换另一槽"]
    TRIES -- "是" --> LOAD["加载该槽 boot / init_boot /<br/>vendor_boot / dtbo / vbmeta"]
    DEC --> LOAD

    LOAD --> AVB["调用 avb_slot_verify()<br/>验签 + 回滚索引检查"]
    AVB --> STATE{"依据锁状态与验签结果<br/>裁决四色启动状态"}

    STATE -- "Green / Yellow / Orange" --> HANDOFF["合并 DTB+dtbo<br/>拼装 cmdline + bootconfig<br/>跳转 Linux 内核入口"]
    STATE -- "Red (拒绝启动)" --> HALT["红屏告警 / 停机或转入 Recovery"]
```

状态机里有三个直接决定 OTA 生死和防降级安全的关口：

### 1. BCB 分流（第 8 章）
`misc` 分区头部存放的 BCB 是用户态系统（Android / Recovery）向 Bootloader 传递一次性指令的信箱：
- `boot-fastboot`：告诉 Bootloader 引导至用户态 `fastbootd`，用于刷写 `super` 里的逻辑分区。
- `boot-recovery`：进入 Recovery 执行清除数据（wipe）或传统升级包。
- 为空：走正常 A/B 槽位选择。Recovery 完成任务后会主动清空 BCB，避免无限循环进 Recovery。

### 2. A/B 槽位选择与自动回退（第 9 章）
在 A/B 设备上，Bootloader 先按优先级（`priority`）挑出目标槽位，再看该槽的 `successful` 标志：
- 若已标记 `successful=1`，直接正常引导。
- 若是 OTA 刚写完的新槽（`successful=0`），Bootloader 每次尝试启动前会把 `tries_remaining` 减 1 并写回元数据。如果新系统在启动阶段崩溃、来不及由 `update_engine` 标记成功，连续重启耗尽尝试次数后，Bootloader 就会自动切回另一槽的旧系统——这正是开头那个“重启两三次后莫名回到旧版本”的根因。

### 3. 回滚保护（Rollback Protection，第 7、9 章）
即使某个槽位优先级最高，只要镜像中的回滚索引（Rollback Index）低于设备持久化安全存储（如 RPMB 或专用防篡改区域）中记录的值，`avb_slot_verify()` 就会直接返回 `ERROR_ROLLBACK_INDEX` 并拒绝引导。这彻底堵死了攻击者用旧版存在已知漏洞的官方签名镜像进行降级攻击的途径。

---

## 10.3 启动材料与内存交接：内核接手了什么

第 7 章从构建视角拆解了引导镜像的打包格式，切回 Bootloader 运行视角，它上电后需要从闪存读入四类分区并组装到物理内存中：

| 引导分区 | 装载内容 | 工程作用 |
| --- | --- | --- |
| `boot` | Linux 内核镜像（旧布局还含通用 ramdisk） | 操作系统的核心二进制 |
| `init_boot` | 通用 ramdisk（Android 13 GKI 标准布局） | 与硬件无关，装载第一阶段 `init`；解耦内核升级与平台 ramdisk 升级 |
| `vendor_boot` | 厂商 ramdisk、基础 DTB、内核命令行、**bootconfig** | 提供存储等早期内核模块（`.ko`）、硬件描述与扩展启动参数 |
| `dtbo` | 设备树覆盖片段（Device Tree Blob Overlay） | 按具体板级/车型硬件差异动态修补基础 DTB |

### 揭秘 ramdisk：里面其实只有两个文件

很多工程师误以为 ramdisk 里装着半个 Android 系统，其实它极度克制。查看真实构建产物 `$ANDROID_PRODUCT_OUT/ramdisk/`，实际文件只有**两个**：

1. `init`：第一阶段 init 可执行文件（构建目标 `init_first_stage`，源码 `first_stage_main.cpp`），实测大小 **3,291,304 字节（约 3.1 MiB）**。
2. `system/etc/ramdisk/build.prop`：极小的 ramdisk 属性文件，实测 **906 字节**，用于向早期启动提供少量属性。

其余条目（`dev`、`proc`、`sys`、`mnt`、`metadata`、`second_stage_resources`、`debug_ramdisk`）全是空目录，仅为第 11 章的早期挂载提供挂载点占位。

这里必须建立一个贯穿第 11、12 章的关键认知——**Android 里存在两个完全独立的 `init` 二进制**（由 `system/core/init/Android.bp` 分别构建）：

| 二进制目标 | 所在位置与实测体积 | 核心职责 |
| --- | --- | --- |
| `init_first_stage`（打包为 `/init`） | `init_boot` 的 ramdisk 中（~3.1 MiB） | 依赖最小化，只干一件事：把 `super`/`system` 挂出来并切根 |
| `init_second_stage`（`/system/bin/init`） | `system` 分区中（~2.26 MiB / 2,372,240 字节） | 完整版 init，负责 SELinux 策略、属性服务、`.rc` 触发链与进程监管 |

### DTB / `dtbo` 合并与 `cmdline` / `bootconfig` 的交接清单

设备树（DTB，Device Tree Blob）向内核描述“这块板子上有哪些外设、寄存器地址与中断号是什么”。在车机与多机型平台上，同一颗 SoC 往往衍生出多块不同配置的主板（屏幕、网卡、存储控制器略有差异）。Bootloader 不会为每块主板维护一整份 DTB，而是从 `vendor_boot` 读出 SoC 级基础 DTB，再根据板级 ID（如硬件 GPIO / EEPROM 读出的 Board ID）从 `dtbo` 分区选出对应的覆盖片段（Overlay），在内存中执行 **FDTO（Flattened Device Tree Overlay）合并**，同时往设备树的 `/chosen` 节点注入内核命令行与内存布局信息。

验签通过后，Bootloader 按以下四步完成最后交接：

1. **装载内核**：将 `boot` 中的内核镜像拷贝到 `vendor_boot` 头部指定的物理加载地址（解压或直接装载 Image）。
2. **拼接 ramdisk 与合并设备树**：将 `init_boot` 中的通用 ramdisk 与 `vendor_boot` 中的厂商 ramdisk（含存储驱动 `.ko`）按顺序拼接到连续物理内存中（内核解包 cpio 时会按序叠加到同一棵 initramfs 目录树），并完成基础 DTB 与板级 `dtbo` 的合并。
3. **组装启动参数（cmdline + bootconfig）**：
   - **内核命令行（cmdline）**：合并 `vendor_boot` 中的基础 cmdline 与 AVB 动态生成的校验参数；
   - **bootconfig**：Android 12 起引入的扩展键值参数区，以 `key = "value"` 格式附加在内存 ramdisk 末尾，用于承载大量 `androidboot.*` 参数，避免触碰内核 cmdline 的历史长度上限（如 ARM64 默认 2048 字节），开机后通过 `/proc/bootconfig` 暴露给第一阶段 `init` 与 `fs_mgr`。
4. **跳转内核入口**：关闭缓存与中断（按体系结构要求），通过寄存器传入合并后的 DTB 物理地址，跳转到内核入口地址。

AVB 验签完成后，通过 `out_data->cmdline` 传递给下一棒的核心参数包括：

| 交接参数 | 示例值 | 下一棒消费方与作用 |
| --- | --- | --- |
| `androidboot.slot_suffix` | `_a` / `_b` | `fs_mgr` 据此计算当前槽号并解析 `super` 与 `vbmeta` 槽位 |
| `androidboot.veritymode` | `enforcing` / `eio` / `logging` | `ConstructVerityTable()` 映射为内核 `dm-verity` 错误策略（第 11 章） |
| `androidboot.vbmeta.device_state` | `locked` / `unlocked` | 向用户态与 Keymaster/Keymint 报告 Bootloader 锁定状态 |
| `androidboot.vbmeta.avb_version` | `1.2` | 声明 Bootloader 侧 libavb 协议版本 |
| `androidboot.vbmeta.digest` | `<SHA-256 摘要>` | 所有已验 `vbmeta` 结构的聚合哈希，供系统属性与远程证明使用 |
| `androidboot.verifiedbootstate` | `green` / `yellow` / `orange` / `red` | 反映 10.5 节的四色启动状态，并同步到 `ro.boot.verifiedbootstate` |

自此 Bootloader 彻底退场，内核接管 CPU，在初始化完成后解包内存中的 ramdisk 并执行 `/init`（第 11 章）。

---

## 10.4 AVB 信任链与 `avb_slot_verify` 契约

第 7 章已经剖析了 `vbmeta` 的二进制结构，这里聚焦 Bootloader 运行时如何把静态结构跑成一条动态信任链，并把信任接力棒传给下一章。

```mermaid
sequenceDiagram
    participant BL as Bootloader
    participant AVB as libavb (avb_slot_verify)
    participant Flash as 闪存分区 (vbmeta/boot/super)
    participant Kernel as Linux 内核 & init 第一阶段

    BL->>AVB: avb_slot_verify(ops, partitions, "_a", flags, mode)
    AVB->>Flash: 读取 vbmeta_a，用内置公钥验签
    AVB->>AVB: 检查 rollback_index >= 安全存储记录值
    loop 遍历 vbmeta 描述符
        AVB->>Flash: Hash 描述符 -> 整分区算哈希比对 (boot/init_boot/vendor_boot)
        AVB->>AVB: Hashtree 描述符 -> 确认描述符可信，暂不扫大分区
        AVB->>Flash: Chain 描述符 -> 用指定公钥递归验子分区 vbmeta
    end
    AVB-->>BL: 返回 AVB_SLOT_VERIFY_RESULT_OK + out_data->cmdline
    BL->>Kernel: 传入 androidboot.veritymode 等参数并跳转内核
    Kernel->>Kernel: init 第一阶段 fs_mgr 读取参数，为 system/vendor 建 dm-verity
```

### `avb_slot_verify` 核心契约

Bootloader 侧统一通过 libavb 的入口函数 `avb_slot_verify` 执行整槽验签（`external/avb/libavb/avb_slot_verify.h:391-396`）：

```c
AvbSlotVerifyResult avb_slot_verify(AvbOps* ops,
                                    const char* const* requested_partitions,
                                    const char* ab_suffix,
                                    AvbSlotVerifyFlags flags,
                                    AvbHashtreeErrorMode hashtree_error_mode,
                                    AvbSlotVerifyData** out_data);
```

六个参数构成 Bootloader 与 libavb 之间的精确契约：

1. `ops`：平台适配接口表，由各芯片厂商的 Bootloader 实现，提供读分区、校验公钥、读写安全存储里的回滚索引、查询设备锁定状态（locked/unlocked）等底层能力。
2. `requested_partitions`：需要校验的分区名数组（如 `{"boot", "init_boot", "vendor_boot", "dtbo", NULL}`）。
3. `ab_suffix`：10.2 节选定的槽位后缀（`"_a"`、`"_b"` 或非 A/B 设备的 `""`）。
4. `flags`：行为开关，例如 `AVB_SLOT_VERIFY_FLAGS_ALLOW_VERIFICATION_ERROR` 用于解锁状态（unlocked）下允许验签失败后继续启动（即进入 Orange 状态）。
5. `hashtree_error_mode`：指定运行期哈希树校验失败时的策略，最终映射为内核参数 `androidboot.veritymode`。
6. `out_data`：输出结构体，包含所有已校验的 `vbmeta` 镜像、已加载到内存的分区数据、待更新的回滚索引数组，以及最关键的 **`out_data->cmdline`**。

常见返回码 `AvbSlotVerifyResult` 直接指明失败环节：

| 返回码 | 触发原因 | 常见工程场景 |
| --- | --- | --- |
| `OK` | 全部校验通过 | 正常启动 |
| `ERROR_VERIFICATION` | 哈希或签名不匹配 | 刷了未重新签名的 `boot.img` 或镜像损坏 |
| `ERROR_ROLLBACK_INDEX` | 镜像回滚索引低于持久记录 | 尝试降级刷入旧版本镜像 |
| `ERROR_PUBLIC_KEY_REJECTED` | 签名公钥不被硬件信任根认可 | 使用了未预置的自定义密钥签名 |
| `ERROR_INVALID_METADATA` | `vbmeta` 头或 footer 结构损坏 | 刷写中断或分区偏移错误 |
| `ERROR_IO` / `ERROR_OOM` | 读闪存失败或引导期内存不足 | 存储坏块、分区名缺失或镜像超出预留内存 |

验签通过后，`out_data->cmdline` 会自动生成类似 `androidboot.veritymode=enforcing`、`androidboot.vbmeta.digest=...`、`androidboot.vbmeta.avb_version=...` 的命令行参数。下一章 `init` 第一阶段的 `fs_mgr` 正是读取这些参数，结合 fstab 中的 `avb=vbmeta` 标志，把 AVB 信任链无缝续接到内核 `dm-verity`。

---

## 10.5 Verified Boot 四色启动状态

AVB 验签结果与设备锁定状态（Locked / Unlocked）的组合，共同决定了 Android Verified Boot 的**四色启动状态**——这也是开机界面红、黄、橙警告屏的直接来源：

| 启动状态 | 设备锁状态 | 验签与密钥情况 | 用户界面表现与引导策略 |
| --- | --- | --- | --- |
| **Green（绿）** | Locked（已锁） | 使用 OEM 内置公钥验签完全通过 | 正常无告警启动，处于最高安全信任等级 |
| **Yellow（黄）** | Locked（已锁） | 使用用户自行刷入的自定义根密钥（如 `avb_custom_key`）验签通过 | 短暂显示黄色警告（"loaded a different operating system"）并展示密钥指纹，允许继续启动 |
| **Orange（橙）** | Unlocked（已解锁） | Bootloader 已解锁，跳过强制拒启（传入 `ALLOW_VERIFICATION_ERROR`） | 显示橙色警告（"device software can't be checked for corruption"），允许继续启动；开发/调试机常见状态 |
| **Red（红）** | Locked（已锁） | 验签失败（签名不匹配、哈希损坏、回滚索引过低或公钥被拒） | 显示红色警告（"device is corrupt"）：若 `veritymode=eio` 且仅运行期损坏可提示后限权启动，否则直接拒绝启动或转入 Recovery |

在车机与消费电子研发中，理解这四种颜色能省去大量无效排查：量产车机必须处于 **Green** 状态；开发板解锁后默认走 **Orange** 状态；如果在已锁定的测试机上单刷了自编 `boot.img` 却没重签 `vbmeta`，就会直接撞上 **Red** 屏拒启。

---

## 10.6 实战排查与避坑指南

### 场景 1：单刷自编镜像后触发 Red 屏拒启，或开机直接卡死

- **现象**：仅使用 `fastboot flash boot boot.img` 或修改了 `system` 后重启，设备红屏报错无法启动，或日志提示 `ERROR_VERIFICATION`。
- **根因**：`vbmeta` 中记录的 `boot` 哈希（Hash descriptor）或 `system` 根哈希（Hashtree descriptor）与新刷镜像不一致。
- **排查与解法**：
  1. 在主机侧用 `avbtool` 核对 `vbmeta` 与目标镜像的哈希与标志：
     ```bash
     $ANDROID_HOST_OUT/bin/avbtool info_image --image $ANDROID_PRODUCT_OUT/vbmeta.img
     $ANDROID_HOST_OUT/bin/avbtool info_image --image $ANDROID_PRODUCT_OUT/boot.img
     ```
  2. **开发调试期（已解锁设备）**：刷入禁用校验标志的 `vbmeta`，置位顶层 `AVB_VBMETA_IMAGE_FLAGS_VERIFICATION_DISABLED` / `HASHTREE_DISABLED`：
     ```bash
     fastboot flash --disable-verity --disable-verification vbmeta $ANDROID_PRODUCT_OUT/vbmeta.img
     ```
  3. **量产/锁定设备**：必须将修改后的镜像与重新签名的 `vbmeta.img` 成套打包刷入，严禁单独替换某个受验签保护的分区。

### 场景 2：OTA 或线刷后反复重启，最终自动回退到旧槽位

- **现象**：刷完新槽并切换后，开机黑屏重启数次，最后进入系统却发现还是旧版本。
- **根因**：常见有两个原因——一是新槽在内核或第一阶段崩溃，`tries_remaining` 递减归零后被 Bootloader 自动回退；二是新镜像的回滚索引低于设备安全存储值，被 `ERROR_ROLLBACK_INDEX` 拦截。
- **排查与解法**：
  1. 进入 bootloader 模式查看槽位元数据与当前激活槽：
     ```bash
     fastboot getvar current-slot
     fastboot getvar slot-retry-count:a
     fastboot getvar slot-successful:a
     fastboot getvar slot-unbootable:a
     ```
  2. 抓取串口日志（UART），搜索 `avb_slot_verify` 返回码与 `rollback index` 关键字；核对构建产物的 `Rollback Index`（由 `avbtool info_image` 输出）是否小于设备已记录值。

### 场景 3：新增的内核参数或 `androidboot.*` 属性在开机后不生效

- **现象**：修改了 `BOARD_KERNEL_CMDLINE` 或 `BOARD_BOOTCONFIG`，进系统后 `getprop` 读不到对应的 `ro.boot.*` 属性。
- **根因**：Android 12+ 将大部分 `androidboot.*` 参数从 cmdline 迁移到了 `vendor_boot` 的 `bootconfig` 段；如果只重刷了 `boot.img` 而没刷 `vendor_boot.img`，或产物解包后确认参数根本没打进去，就会失效。
- **排查与解法**：
  1. 主机侧解包 `vendor_boot.img` 核对打包进去的 cmdline 与 bootconfig：
     ```bash
     $ANDROID_HOST_OUT/bin/unpack_bootimg --boot_img $ANDROID_PRODUCT_OUT/vendor_boot.img --out /tmp/vb_out
     cat /tmp/vb_out/bootconfig
     ```
  2. 设备侧核对内核实际收到的参数（需要 root 权限，因为第 11 章会把这两个文件权限收紧为 `0440`）：
     ```bash
     adb shell su 0 cat /proc/cmdline
     adb shell su 0 cat /proc/bootconfig
     ```

---

## 本章核心要点

- **职责边界**：Bootloader 负责选模式/选槽、装载引导材料、验证 `vbmeta` 与引导分区签名、裁决启动状态并跳转内核；`system`/`vendor` 等大分区的按块校验交由下一章的 `dm-verity` 接力。
- **启动状态机**：`misc` 分区的 BCB 决定 normal / recovery / fastbootd 分流；A/B 槽位按优先级与 `tries_remaining` 选槽并在失败耗尽时回退；回滚索引在验签关口阻断降级。
- **材料与双 `init`**：`boot` 装内核，`init_boot` 装通用 ramdisk（仅含 `init_first_stage` 与 `build.prop` 两个文件），`vendor_boot` 装厂商 ramdisk、DTB、cmdline 与 `bootconfig`，`dtbo` 负责板级设备树覆盖。
- **信任链与四色状态**：`avb_slot_verify()` 串联起 Hash / Hashtree / Chain Partition 描述符，结合设备锁状态裁决 Green / Yellow / Orange / Red，并通过 `androidboot.veritymode` 等参数把信任链传递给内核与 `init`。

---

[← 上一章：第 9 章 OTA 与 Virtual A/B 升级](../03-烧录与升级篇/09-OTA与VirtualAB升级.md) | [返回总目录](../README.md) | [下一章：第 11 章 init 第一阶段与逻辑分区挂载 →](11-init第一阶段与逻辑分区挂载.md)
