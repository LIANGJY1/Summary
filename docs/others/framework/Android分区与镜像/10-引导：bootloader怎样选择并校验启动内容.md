# 第 10 章 引导：bootloader 怎样选择并校验启动内容

> **本章回答**：按下电源后，设备怎样找到内核、怎样确认要启动的内容可信、怎样在 A/B 槽位间做选择？
>
> **需要的基础**：读过第 7 章（boot/init_boot/vendor_boot、AVB、vbmeta）、第 8 章（misc、BCB）、第 9 章（槽位状态机）。不需要读过 bootloader 源码。
>
> **怎么读**：10.1–10.5 是主线，不碰源码，建议按顺序读完；10.8 起是“深入”，首读可以跳过。

前面几章都在开发机上看镜像。这一章回到设备，从上电开始：镜像已经刷进分区（第 8 章）或更新就绪（第 9 章），设备怎样把它们变成运行的系统？

第一棒是 **bootloader**（引导加载器）——设备上电后最先运行的软件。它要解决三件事：找到启动材料、确认材料可信、决定从哪个槽启动。然后才把控制权交给内核。

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`，内核引文以 `K:` 标记。

## 10.1 从上电到可信读取

bootloader 的工作可以概括成三步：

1. **找到启动材料。** `boot` 提供内核，ramdisk 提供启动早期要用的文件，例如第一阶段 `init`。哪个分区提供 ramdisk，取决于设备的引导布局。
2. **取得可信的校验信息。** `vbmeta` 是包含签名和分区描述符的验证元数据。引导程序先验证签名及签名密钥，再依据其中的描述符判断要校验哪些分区。
3. **读取时校验大分区。** 系统会频繁读取 `system` 的一部分数据。启用哈希树校验时，内核中的 dm-verity 按块验证读到的数据，并用可信的根哈希校验这棵树。这一层在挂载前准备好，之后随读操作工作。

这三步对应本章三个主题：找材料（10.2）、验可信（10.3）、选槽位（10.4）。注意第三步“读取时校验大分区”不是一次性读完 system，而是建立 dm-verity 后随读随验——那是内核与 init 第一阶段的事（第 11 章），bootloader 只负责把校验所需的根哈希准备好。

## 10.2 找到启动材料

第 7 章讲过引导分区的分工，这里从 bootloader 的视角回顾它要读什么：

- `boot`：内核镜像。bootloader 从这里加载内核。
- `init_boot`（或旧布局的 `boot`）：通用 ramdisk，含第一阶段 init。
- `vendor_boot`：厂商 ramdisk、DTB、内核命令行、bootconfig。**bootconfig** 是附加在 vendor_boot 末尾的键值参数文件，作为内核命令行的扩展，把启动参数传给内核与 init。
- `dtbo`：设备树覆盖片段。

**ramdisk 里到底有什么？** 真实构建产物 `out/target/product/emulator_car_x86_64/ramdisk/` 是 ramdisk 的暂存目录。实际文件只有两个：

1. `init`：第一阶段 init 可执行文件（`init_first_stage`），3291304 字节（约 3.1 MiB）。
2. `system/etc/ramdisk/build.prop`：ramdisk 属性文件（906 字节），供第一阶段读取少量属性。

其余全是空目录（`dev`、`proc`、`sys`、`mnt`、`metadata`、`second_stage_resources`、`debug_ramdisk`），作为第一阶段挂载点的占位。

注意区分：ramdisk 里的 `/init` 是 `init_first_stage`（源码 `first_stage_main.cpp`）；切换根后执行的 `/system/bin/init` 是另一个二进制 `init_second_stage`（源码 `main.cpp`，2372240 字节），装在 system 镜像里，不在 ramdisk 中。两者由 `system/core/init/Android.bp` 分别构建。

ramdisk 被打进 init_boot 镜像（Android 13 通用 ramdisk 方案），详见第 7 章。这个“两个 init”的区分是第 11 章三阶段切换的基础。

bootloader 把内核和 ramdisk 读进内存，通过设备树或内核命令行告诉内核 ramdisk 的地址。内核随后把它解包成最初的根文件系统——这一步在第 11 章展开。

## 10.3 验签：信任链的完整路径

第 7 章看清了 vbmeta 里有什么。现在看 bootloader 怎样用它验证。完整路径：

1. bootloader 内置顶层 vbmeta 的公钥（或其哈希）。
2. 读 vbmeta 分区，验签。
3. 遍历描述符：Hash descriptor 直接算分区哈希比对；Hashtree descriptor 取根哈希，建立 dm-verity；Chain Partition descriptor 取公钥，去对应分区读 footer 里的 vbmeta，递归验证。
4. 全部通过后继续启动；任一失败则按策略拒绝启动或进入 recovery。

fstab 里的 `avb=vbmeta` 标志告诉 fs_mgr：该分区的校验信息在 vbmeta 分区里，挂载前要建 dm-verity（见第 11 章）。

bootloader 侧调用 libavb 库的 `avb_slot_verify` 完成这套流程。它接受要验证的分区列表、当前槽后缀、行为标志等参数，返回验证结果（成功、哈希不匹配、回滚索引过低、公钥不被信任等）。验签通过后，结果里会带上 `androidboot.veritymode` 等内核命令行参数，传给内核供 fs_mgr 构造 dm-verity 表。入口签名与参数在 10.8 节深入。bootloader 验签和 init 建 dm-verity 是同一信任链的两端。

## 10.4 选槽位与 BCB

A/B 设备上，bootloader 还要决定从哪个槽启动。依据是 misc 分区里的槽位控制数据（第 9 章的状态机）：选优先级最高、且可启动的槽。每试一次，剩余尝试次数减 1；耗尽则回退另一槽。

**BCB**（第 8 章）在这里传递特殊引导命令。比如：

- `boot-recovery`：进 recovery（非 A/B OTA 或 wipe 时用）。
- `boot-fastboot`：进 fastbootd（第 8 章线刷动态分区时用）。

bootloader 读 BCB 的 command 字段决定走哪条路；recovery 工作结束会清除它。正常启动则不依赖 BCB 命令，直接按槽位优先级选槽。

回滚保护（第 7、9 章）在这一步生效：候选槽镜像的回滚索引若低于设备已记录的值，即使槽位优先级高也会被拒绝。

## 10.5 交给内核

选定槽、验签通过后，bootloader 做最后几件事：

1. 把内核镜像加载到内存（加载地址来自 vendor_boot 头，第 7 章）。
2. 把通用 ramdisk 和厂商 ramdisk 放到内存，按板级合并 DTB 与 dtbo。
3. 组装内核命令行：拼接 vendor_boot 的 cmdline、AVB 验签产生的 `androidboot.veritymode` 等参数、bootconfig。
4. 跳转到内核入口。

此后 bootloader 退场，内核开始启动。内核做的第一件事之一，就是解包 ramdisk、执行 `/init`——把控制权交给用户态的第一个进程。这正是第 4 章讲的“内核直接启动 PID 1”，下一章完整走一遍。

## 10.6 本章小结

- bootloader 三步：找启动材料、验签、选槽位。
- 启动材料：boot 装内核，init_boot/boot 装通用 ramdisk，vendor_boot 装厂商资源。
- ramdisk 里只有第一阶段 init 和少量属性；第二阶段 init 在 system 镜像里。
- 验签走 libavb 的 avb_slot_verify：顶层 vbmeta → 描述符 → 链式分区递归。
- 选槽按优先级与尝试次数；BCB 传递 boot-recovery/boot-fastboot 等特殊命令。
- 回滚索引在选槽时生效；最后组装命令行、跳转内核。

## 10.7 读完应能回答

- bootloader 的三步工作是什么？（10.1 节）
- ramdisk 里的 /init 和 /system/bin/init 是同一个程序吗？（10.2 节）
- 信任链怎样从顶层 vbmeta 链到各分区？（10.3 节）
- bootloader 怎样选槽？BCB 起什么作用？（10.4 节）
- 回滚保护在哪一步生效？（10.4 节）

## 10.8 深入：libavb 的验签入口

> 进入源码，首读可跳过。主线 10.3 节讲信任链路径；本节看 bootloader 侧 avb_slot_verify 的签名、参数与返回值。

bootloader 侧调用 libavb 的 `avb_slot_verify` 完成上述流程：

```c
AvbSlotVerifyResult avb_slot_verify(AvbOps* ops,
                                    const char* const* requested_partitions,
                                    const char* ab_suffix,
                                    AvbSlotVerifyFlags flags,
                                    AvbHashtreeErrorMode hashtree_error_mode,
                                    AvbSlotVerifyData** out_data);
```

`external/avb/libavb/avb_slot_verify.h`:391-396。

走读。六个参数：

1. `AvbOps* ops`：平台适配层，提供读写分区、读写持久值、判断设备锁状态等操作。bootloader 实现这套接口。
2. `requested_partitions`：要验证的分区名数组（如 `{"system", "vendor", "product", NULL}`）。
3. `ab_suffix`：当前槽后缀（`"_a"` / `"_b"` / `""`）。
4. `flags`：控制行为，如 `AVB_SLOT_VERIFY_FLAGS_ALLOW_VERIFICATION_ERROR`（允许失败继续，用于 userdebug）。
5. `hashtree_error_mode`：运行时哈希树校验失败的处理策略（处理模式最终映射为内核参数，见第 11 章）。
6. `out_data`：输出验证结果，含所有 vbmeta 镜像、已加载分区、回滚索引、内核命令行。

返回值 `AvbSlotVerifyResult` 枚举：

| 值 | 含义 |
| --- | --- |
| `OK` | 全部通过 |
| `ERROR_VERIFICATION` | 哈希或签名不匹配 |
| `ERROR_ROLLBACK_INDEX` | 回滚索引低于已存储值 |
| `ERROR_PUBLIC_KEY_REJECTED` | 公钥不被信任 |
| `ERROR_INVALID_METADATA` | vbmeta 结构损坏 |
| `ERROR_IO` | 读分区失败 |
| `ERROR_OOM` | 内存不足 |

验签通过后，`out_data->cmdline` 里会包含 `androidboot.veritymode=enforcing`（或 `eio`/`logging`），这个值最终传到内核命令行，被 fs_mgr 读取用于构造 dm-verity 表。

## 10.9 深入：Android 的 ramdisk 内容

> 进入源码，首读可跳过。主线 10.2 节给了 ramdisk 的两个文件；本节看完整说明与两个 init 二进制的区分。

真实构建产物 `out/target/product/emulator_car_x86_64/ramdisk/` 是 ramdisk 的暂存目录。实际文件只有两个：

1. `init`：第一阶段 init 可执行文件（`init_first_stage`），3291304 字节（约 3.1 MiB）。
2. `system/etc/ramdisk/build.prop`：ramdisk 属性文件（906 字节），供第一阶段读取少量属性。

其余全是空目录（`dev`、`proc`、`sys`、`mnt`、`metadata`、`second_stage_resources`、`debug_ramdisk`），作为第一阶段挂载点的占位。

注意区分：ramdisk 里的 `/init` 是 `init_first_stage`（源码 `first_stage_main.cpp`）；切换根后执行的 `/system/bin/init` 是另一个二进制 `init_second_stage`（源码 `main.cpp`，2372240 字节），装在 system 镜像里，不在 ramdisk 中。两者由 `system/core/init/Android.bp` 分别构建。

ramdisk 被打进 init_boot 镜像（Android 13 通用 ramdisk 方案），详见第 7 章。