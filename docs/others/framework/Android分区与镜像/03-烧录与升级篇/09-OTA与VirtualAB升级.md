# 第 9 章 OTA 与 Virtual A/B 升级：不接线怎样安全换掉系统

一辆已经交付车主的智能汽车在夜间收到远程 OTA 推送。后台下载安装完成后，车机重启进入新系统——但新版本里的某个车辆 HAL 服务因为配置回归在启动阶段反复崩溃。重启几次后，车机并没有变砖，而是自动秒回退到了升级前的旧系统，车主第二天早上发动车辆几乎毫无察觉。

更耐人寻味的是存储空间账本：这台车机的 `super` 分区总容量只有 4 GB，而一套 `system + vendor + product + system_ext` 就占了 3.2 GB，**物理上根本放不下两套完整的动态分区**。它是如何在不停机、不撑爆 `super` 的前提下写入新系统，又在崩溃时实现无损秒回退的？

本章作为第三卷·烧录与升级篇（T2）的收官章，拆解支撑现代 Android 远程升级的三块核心拼图：**A/B 槽位状态机**、**`update_engine` 与 payload 块级写入**，以及用写时复制（COW）快照化解容量与回退两难的 **Virtual A/B**。

---

## 9.1 设计演进：从非 A/B、传统 A/B 到 Virtual A/B

把新系统送到用户设备存储，Android 历史上演进出三条技术路线：

| 方案 | 写入时机与体验 | 空间开销 | 失败回退能力 |
| --- | --- | --- | --- |
| **非 A/B OTA** | 重启进入 Recovery 原地覆盖，升级期间设备不可用 | 1 套系统分区（最小） | 差：中途断电或新包损坏容易变砖 |
| **传统 A/B OTA** | 后台 `update_engine` 写入非活跃槽，重启即切换 | **2 套完整系统分区**（浪费数 GB 闪存） | 极强：旧槽原封不动，切回即可 |
| **Virtual A/B** | 后台把动态分区差异写入 **COW 快照**，重启后按快照视图启动，确认成功后再后台合并 | 仅 1 套底层分区 + 临时 COW 空间（可用 `super` 空余 + `/data` 借用） | 极强：合并推迟到启动成功后，失败直接丢弃 COW 秒回退 |

传统 A/B 解决了"无感升级 + 安全回退"，但代价是把 `system`、`vendor`、`product` 全部物理翻倍，对存储成本敏感的车机和手机极为奢侈。**Virtual A/B** 保留了引导小分区（`boot`、`vendor_boot`、`vbmeta` 等，仅几十 MB）的物理双槽，而对占大头的 `super` 动态分区改用**写时复制（Copy-on-Write，COW）快照**：升级时不动正在运行的底层数据，只把新旧差异写进 COW；只有等新系统真正跑起来并通过自检，才把 COW 里的增量合并回底层分区。

---

## 9.2 A/B 槽位状态机：失败为什么能自动回退

无论传统 A/B 还是 Virtual A/B，切槽与防变砖回退的核心都是存放在 `misc` 分区（第 8 章）里的 `bootloader_control` 结构（32 字节，魔数 `0x42414342`，末尾带 CRC32 校验；定义于 `hardware/interfaces/boot/1.1/default/boot_control/include/private/boot_control_definition.h`）。它为每个槽（最多 4 槽）维护一份仅 **2 字节**的位域元数据 `slot_metadata`：

| 位域 | 宽度 | 语义 |
| --- | --- | --- |
| `priority` | 4 bit | 启动优先级：`15` 最高，`1` 最低，`0` 表示不可启动 |
| `tries_remaining` | 3 bit | 剩余尝试次数（上限 7），未标记成功前每次上电引导递减 |
| `successful_boot` | 1 bit | `1` 表示该槽已完整启动并通过确认 |
| `verity_corrupted` | 1 bit | `1` 表示 `dm-verity` 检测到该槽损坏 |

槽位状态机的流转非常清晰：

```mermaid
stateDiagram-v2
    [*] --> ActiveOld: 当前运行槽 A (priority=15, successful=1)
    ActiveOld --> TargetReady: OTA 写完 SetActiveBootSlot(B) / B priority=15 tries=6 / A 降为 14
    TargetReady --> BootingNew: 重启, Bootloader 选优先级最高的 B 并递减 tries_remaining
    BootingNew --> Confirmed: 启动完成 MarkBootSuccessful() -> B successful=1 tries=1
    BootingNew --> FallbackOld: 连续失败 tries_remaining 归 0 -> Bootloader 回退选 A
    Confirmed --> [*]: 进入稳定态 (Virtual A/B 触发合并)
    FallbackOld --> [*]: 回到旧系统 A (Virtual A/B 丢弃快照)
```

在 AOSP 默认实现 `hardware/interfaces/boot/1.1/default/boot_control/libboot_control.cpp` 中，有两个极关键的工程细节：

1. **设活跃槽绝不改 `successful_boot`**：`SetActiveBootSlot(B)` 只把目标槽设为 `priority = 15`、`tries_remaining = 6`，并把原本 `priority >= 15` 的其他槽降为 `14`。此时新槽仍处于"待试用"状态。
2. **最后一次机会成功也能保活**：`MarkBootSuccessful()` 把当前槽 `successful_boot = 1` 的同时，还会显式写回 `tries_remaining = 1`——源码注释特意提醒：如果新系统恰好是在最后一次尝试（`tries_remaining` 已减到 0）才成功拉起，不补回 `1` 的话下次重启仍会被 Bootloader 判为不可启动。

别忘了它与第 7 章 **AVB 防回滚索引**的配合：槽位回退防的是"新版本启动失败"，回滚索引防的是"降级到有安全漏洞的旧版本"——两者构成双层防线，只有同时满足才允许引导。

---

## 9.3 `update_engine` 与 Payload 块级操作

A/B OTA 升级包的核心文件叫 `payload.bin`，由头部**清单（Manifest）**和紧随其后的**操作数据流**组成。清单按分区把目标镜像拆解成一连串块级操作（`InstallOperation`）。设备端的守护进程 `update_engine` 边下载边把字节流喂给 `DeltaPerformer`（`system/update_engine/payload_consumer/delta_performer.cc`），由它按清单顺序落盘，并通过 `PrefsInterface` 持久化进度以支持断点续传。

`DeltaPerformer` 实际分派的操作可归纳为四大类：

| 操作类型 | 典型代表 | 工作方式 | 适用场景 |
| --- | --- | --- | --- |
| 直接覆盖 | `REPLACE`、`REPLACE_BZ`、`REPLACE_XZ` | 直接将 payload 携带的数据（解压后）写入目标块 | 全量包主力操作，或新增文件块 |
| 零块/丢弃 | `ZERO`、`DISCARD` | 将目标块填零或发 discard | 空闲块，节省包体积 |
| 源块复用 | `SOURCE_COPY` | 直接从当前运行槽（源分区）读取未变数据块复制到目标 | 增量包主力，零下载流量 |
| 差分补丁 | `SOURCE_BSDIFF`、`BROTLI_BSDIFF`、`PUFFDIFF`、`ZUCCHINI`、`LZ4DIFF_*` | 读取源块 + 下载的差分补丁，运算还原出目标块 | 增量包中"小幅改动"的块（如 APK/so/DEX） |

增量 OTA 之所以能把几个 GB 的系统更新压缩到几百 MB，核心就是靠 `SOURCE_COPY` 复用绝大多数未变块，再用 `BROTLI_BSDIFF`/`PUFFDIFF`（针对 zip/APK 内部压缩流优化）表达差异块。无论哪种操作，最终都必须逐块还原出与构建期完全一致的目标分区字节——这样第 7 章的 AVB 根哈希校验才能通过。

---

## 9.4 Virtual A/B 快照生命周期与 `snapuserd` 合并

当设备启用动态分区与 Virtual A/B 时，`DeltaPerformer` 不会直接覆盖底层分区，而是通过 `libsnapshot` 把所有写入导向 COW 快照设备。整套生命周期严格走完五步：

```mermaid
flowchart LR
    S1["1. 准备与写入\nlibsnapshot 分配 COW\n(super 空余 + /data 后备)\n状态存 /metadata/ota"] --> S2["2. 安排下次启动\n设目标槽 priority=15\n状态 -> SNAPSHOTTED"]
    S2 --> S3["3. 按快照视图启动\nfirst-stage init 启动 snapuserd\ndm-user/dm-snapshot 合成读视图"]
    S3 --> S4["4. 确认并触发合并\n等 sys.boot_completed\n+ MarkBootSuccessful()\n-> InitiateMerge()"]
    S4 --> S5["5. 清理快照\nCOW 全部合入底层\n删除 COW 恢复直读\n状态 -> NONE"]
```

这五步背后有三个决定系统生死的精巧设计：

### 1. 开机第一阶段只读挂载：`FirstStageMount` 拉起 `snapuserd`

重启进入新槽时，动态分区的新数据还在 COW 里（如果 `super` 空间不够，部分 COW 镜像文件存放在 `/data` 分区）。因此 `system/core/init/first_stage_mount.cpp` 的 `CreateSnapshotPartitions()` 会先初始化 `userdata` 块设备，再根据快照驱动类型（用户态 `DM_USER` 或内核 `DM_SNAPSHOT`）提前启动 **`snapuserd`** 守护进程，由 `libsnapshot` 拼出"底层旧块 + COW 新块"的合成块设备视图。此时新系统就可以像读普通分区一样挂载 `/system`、启动 `zygote` 和 `CarService`——而底层旧数据**一字节都还没被改动**。

### 2. SELinux 策略加载前后的 I/O 接续

这里藏着一个衔接第 12 章的微妙时序：第一阶段 `init` 启动的早期 `snapuserd` 运行在旧的/初始安全上下文下。进入第二阶段加载完整 SELinux 策略并切换到 enforcing 模式时，如果继续用旧 `snapuserd`，会触发大量权限拒绝甚至卡死动态分区读取。因此 `system/core/init/selinux.cpp` 专门插入了无缝交接逻辑：

```cpp
// system/core/init/selinux.cpp
if (snapuserd_helper) {
    snapuserd_helper->StartTransition();   // 加载策略前停旧进程（期间暂不可读动态分区）
}
LoadSelinuxPolicy(policy);
if (snapuserd_helper) {
    snapuserd_helper->FinishTransition();  // 策略加载后、enforcing 前拉起新域 snapuserd 接续 I/O
}
```

### 3. 合并的严苛前提：`boot_completed` + `MarkBootSuccessful`

为什么新系统崩溃能秒回退？因为**合并被严格推迟到了系统确认健康之后**。在 `system/update_engine/aosp/cleanup_previous_update_action.cc` 中，后台清理任务必须同时闯过两道闸门才会发起合并：

```cpp
// system/update_engine/aosp/cleanup_previous_update_action.cc (精简核心逻辑)
// 第一道闸门：等待 Android 框架完成启动
if (!kIsRecovery && !android::base::GetBoolProperty("sys.boot_completed", false)) {
    ScheduleWaitBootCompleted();
    return;
}
// 第二道闸门：等待当前槽已被标记为启动成功
if (!kIsRecovery && !boot_control_->IsSlotMarkedSuccessful(boot_control_->GetCurrentSlot())) {
    ScheduleWaitMarkBootSuccessful();
    return;
}
// 两道闸门全部通过，才真正发起 COW -> 底层分区的不可逆合并
if (snapshot_->InitiateMerge()) {
    WaitForMergeOrSchedule();
}
```

进入合并后，`libsnapshot` 通过 Unix 域套接字（`SnapuserdClient`）向 `snapuserd` 发送 `"initiate_merge,<dm设备名>"` 触发后台合并，并用 `"merge_percent"` 轮询进度（非用户态路径则改写 `dm-snapshot` 表为 `snapshot-merge`）。合并期间系统照常运行、读视图无缝维持；全部合完后清理 COW 文件和快照映射，释放 `/data` 借用的空间，状态回到 `NONE`。

> **资料边界提示**：本章聚焦分区写入、槽位状态机与快照合并；如果你正在排查应用层 OTA 编排（例如升级包何时下载解压、车机升级服务如何驱动 `UpdateEngine` API 回调），请参阅 [OTA 生命周期](../../Android系统更新/OTA_LIFECYCLE.md)。

---

## 9.5 实战排查与避坑指南

### 场景 1：OTA 升级重启后，`/data` 空间迟迟不释放，或再次推送 OTA 报 `MERGE_IN_PROGRESS` / 失败

- **现象**：设备升级后能正常用，但几天后存储空间依然少了一大块，或者再发新 OTA 直接被 `update_engine` 拒绝。
- **根因**：Virtual A/B 合并没有触发或卡在 `SNAPSHOTTED`/`MERGING`。常见原因是车机定制的启动校验服务迟迟未调用 `markBootSuccessful()`，或 `sys.boot_completed` 未置为 `1`，导致 `CleanupPreviousUpdateAction` 一直卡在等待闸门，COW 文件一直占着 `/data` 没合并。
- **排查命令**：
  ```bash
  adb shell snapshotctl dump                    # 查看各分区快照与合并状态
  adb shell getprop sys.boot_completed          # 确认是否已置 1
  adb shell bootctl is-slot-marked-successful $(adb shell bootctl get-current-slot)
  adb logcat -b all | grep -E "update_engine|snapuserd|libsnapshot"
  ```
- **解法**：若 `is-slot-marked-successful` 返回未成功，排查负责调用 `BootControl::markBootSuccessful` 的上层健康检查/OTA 客户端为何未触发；确认健康后等待合并进度走到 100% 且状态回到 `none`。

### 场景 2：OTA 升级重启后自动回退到了旧版本

- **现象**：OTA 提示安装成功并重启，几轮黑屏/重启后设备又回到了升级前的旧版本号。
- **根因**：新槽在启动过程中发生致命错误（如 `init` 挂载动态分区失败、`dm-verity` 校验不过、SELinux 策略拒绝导致核心服务崩溃、`system_server` 反复重启），未能走到 `MarkBootSuccessful()`，导致 `tries_remaining` 从 6 递减至 0，Bootloader 触发自动回退，Virtual A/B 随之取消快照。
- **排查命令**：
  ```bash
  # 检查当前槽与各槽可启动状态
  adb shell bootctl get-current-slot
  adb shell bootctl is-slot-bootable 0
  adb shell bootctl is-slot-bootable 1
  # 查看上次崩溃保留的内核/pstore 日志与 update_engine 记录
  adb shell ls -l /sys/fs/pstore/
  adb shell cat /data/misc/update_engine_log/update_engine.log | tail -n 80
  ```
- **解法**：优先从 `/sys/fs/pstore/`（`console-ramoops`）或串口日志定位新槽首次崩溃的准确阶段（内核挂载、SELinux 还是框架层），修复后再重新生成 OTA 包验证。

### 场景 3：Virtual A/B 升级后未合并完成，执行 `fastboot flash userdata` 被拒绝

- **现象**：测试机刚做完一次 OTA 尚未等合并结束就切进 `fastbootd` 刷写 `userdata` 或 `misc`，报错拒绝写入。
- **根因**：`fastboot getvar snapshot-update-status` 为 `snapshotted` 或 `merging` 时，COW 镜像正存放在 `userdata`，快照状态存放在 `metadata`/`misc`，`fastbootd` 主动禁止擦写这些分区以防损坏正在进行的合并。
- **排查命令**：
  ```bash
  fastboot getvar snapshot-update-status
  ```
- **解法**：如果确认放弃本次未完成的快照更新，先执行 `fastboot snapshot-update cancel`（若在 `merging` 阶段且需保留数据，则应先正常开机等合并完成后再线刷）。

---

## 本章核心要点

- **A/B 槽位状态机**：`misc` 分区中的 `slot_metadata` 用 `priority`（4 bit）、`tries_remaining`（3 bit）与 `successful_boot`（1 bit）控制切槽与失败回退；设活跃槽不置成功位，确认健康后才写 `successful_boot = 1`。
- **`update_engine` 与 payload**：`DeltaPerformer` 按清单执行 `REPLACE`、`SOURCE_COPY`、`SOURCE_BSDIFF`/`BROTLI_BSDIFF`/`PUFFDIFF` 等块级操作，增量包靠源块复用与差分大幅压缩流量。
- **Virtual A/B 化解空间与回退两难**：动态分区只保留 1 份底层数据，更新差异写入 COW 快照；走"准备写入 → 安排启动 → `snapuserd` 快照只读启动 → 等 `boot_completed` 且 `MarkBootSuccessful` 后触发合并 → 清理快照"五步。
- **第三卷收官与衔接**：至此，第三卷·烧录与升级篇（T2）全部闭环——无论经由 Fastboot 线刷（第 8 章）还是 OTA/Virtual A/B（第 9 章），可信镜像都已经落盘到目标分区并设好了下次启动槽位。下一卷**第四卷·开机与挂载篇（T3）**将按下电源键，从第 10 章 Bootloader 上电验签与选槽开始，追踪设备如何把这些分区一步步挂载起来。

---

[← 上一章：第 8 章 Fastboot 线刷与槽位](08-Fastboot线刷与槽位.md) | [返回总目录](../README.md) | [下一章：第 10 章 Bootloader 引导与验签 →](../04-开机与挂载篇/10-Bootloader引导与验签.md)
