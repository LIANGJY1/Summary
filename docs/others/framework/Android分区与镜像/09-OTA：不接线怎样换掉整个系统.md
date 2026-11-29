# 第 9 章 OTA：不接线怎样换掉整个系统

> **本章回答**：第 8 章靠 USB 线刷镜像。设备出厂后不接线，怎样更新整个系统？更新失败为什么还能回退？
>
> **需要的基础**：读过第 3 章（动态分区、super）、第 7 章（回滚索引）、第 8 章（A/B 槽位、misc、BCB）。不需要读过 update_engine 源码。
>
> **怎么读**：9.1–9.6 是主线，不碰源码，建议按顺序读完；9.9 起是“深入”，首读可以跳过。

车机交付给用户后，不可能再拆机接 USB 刷系统。远程更新（OTA）要解决两个难题：怎样在设备正常运行时准备下一版系统，以及怎样保证更新失败时设备还能用。

这一章看 Android 的答案：A/B 槽位 + 快照。第 8 章已经介绍了槽位和 misc 分区，这里把槽位的状态机讲透，再看更新引擎怎样写入、Virtual A/B 怎样用快照承接动态分区更新。

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`。

## 9.1 三条更新路径

把新系统送到设备存储，有三条路径：

1. **fastboot**（第 8 章）：主机发送已构建的分区镜像，设备按目标地址写入。需要接线。
2. **A/B OTA**：设备上的 `update_engine` 读取完整或增量更新包（payload）。传统 A/B 在后台准备目标槽；Virtual A/B 用快照承接动态分区更新。这是本章主线。
3. **非 A/B OTA**：由 recovery 应用更新包，写入同一套系统分区。更新时设备进 recovery，不能正常用。老设备或某些车机仍用这种。

A/B 的好处是“更新时设备照常运行，重启即切换，失败可回退”。下面先看支撑它的槽位状态机。

## 9.2 槽位状态机

第 8 章说槽位控制数据在 misc 分区。具体结构名为 `bootloader_control`，32 字节，里面为每个槽（最多 4 个）存一份 2 字节的元数据 `slot_metadata`，用位域压缩了四个关键量：

| 字段 | 宽度 | 含义 |
| --- | --- | --- |
| `priority` | 4 bit | 启动优先级，15 最高，1 最低，0 表示不可启动 |
| `tries_remaining` | 3 bit | 剩余尝试次数（最多 7） |
| `successful_boot` | 1 bit | 是否已成功启动过 |
| `verity_corrupted` | 1 bit | dm-verity 是否检测到损坏 |

bootloader 每次启动选优先级最高的槽。理解三个状态就够读懂 OTA：

1. **准备目标槽**：更新开始时，把目标槽（比如 B）的 `priority` 设为 15、`tries_remaining` 设为 6，其他槽里原本 15 的降为 14。于是下次启动会优先选 B。
2. **尝试启动**：bootloader 每试一次 B，`tries_remaining` 减 1。如果 B 始终无法启动，尝试次数耗尽（归 0），B 变为不可启动，bootloader 回退到 A。这就是“失败可回退”的实现。
3. **确认成功**：系统正常启动完成后，把当前槽的 `successful_boot` 设为 1。此后这个槽被视为可信。

注意“设为活跃槽”不改 `successful_boot`——成功标记只在系统确认启动成功后才写。结构体定义和 `MarkBootSuccessful` 的实现在 9.9 节深入。

第 7 章的回滚索引在这里配合：即使槽位机制允许回退到旧槽，旧槽镜像的回滚索引若低于设备已记录的值，bootloader 仍会拒绝。槽位回退防的是“更新坏了”，回滚索引防的是“刷回有漏洞的旧版”。

## 9.3 update_engine 与 payload 操作

A/B OTA 的更新包称为 **payload**，由一份清单和操作数据构成。清单按分区组织操作，每条操作声明“写入哪些块”，有些还引用源分区里的块。设备上的 `update_engine` 下载字节流，交给 `DeltaPerformer` 按清单解析执行。

操作类型抓住三种就够：

- **REPLACE**：用包里携带的数据直接覆盖目标块。完整包基本全是这种。
- **SOURCE_COPY**：从源分区读块、复制到目标。增量包用它复用没变的块。
- **SOURCE_BSDIFF**（及 BROTLI_BSDIFF、PUFFDIFF 等变体）：用源块加一个补丁算出目标块。增量包用它表达“改了一点”的块。

增量包的核心思想：新旧版本大部分块相同，只下载差异，复用源版本的字节，大幅减少下载量。但最终仍要构创建完整的目标分区视图。`DeltaPerformer` 的构造参数（持久化进度支持断点续传、槽位控制、安装计划、payload 元数据）和分派实现在 9.10 节深入。

如果目标用动态分区，update_engine 还要先准备目标布局和映射——这就引出 Virtual A/B。

## 9.4 Virtual A/B 快照生命周期

传统 A/B 要求每个分区都有物理上的两份（boot_a/boot_b）。但动态分区都在 super 里，super 空间有限，放不下两套完整的 system/vendor。**Virtual A/B** 用快照解决：只保留一份底层数据，更新产生的差异写进 **COW**（Copy-on-Write，写时复制）空间，读取时把“底层旧数据 + COW 新数据”合成目标分区的完整视图。

生命周期五步：

1. **准备并写入**：libsnapshot 准备目标布局和 COW 空间。COW 可占 super 的可用空间，不够的部分用 `/data` 上的后备镜像。快照状态存在 `/metadata/ota`。
2. **安排下次启动**：写完并通过安装后处理后，Boot Control 把目标槽设为下次启动目标（9.2 节的状态机），状态映射成 `SNAPSHOTTED`。
3. **按快照视图启动**：first-stage init 根据 libsnapshot 创建逻辑分区和快照映射（dm-snapshot 或 dm-user 路径），需要时启动 `snapuserd` 守护进程供系统读取动态分区。
4. **确认并合并**：正常启动后，update_engine 等启动完成、当前槽标记成功，再发起**合并**——把 COW 里的新数据并入底层动态分区，同时维持读取视图。
5. **清理快照**：合并完成，清理 COW 数据和映射。目标分区此后直接从底层块设备读。

```text
准备写入 ──> 安排下次启动 ──> 按快照启动 ──> 确认并合并 ──> 清理快照
（COW 接收差异）  （目标槽 priority=15） （snapuserd 供读）  （COW 并入底层）  （恢复直读）
```

关键设计：合并发生在**成功启动之后**。如果新系统无法启动，COW 尚未并入底层，回退到旧槽时底层数据完好无损。快照创建与合并触发的实现在 9.11 节深入。

## 9.5 合并与 snapuserd

`snapuserd` 是用户态快照守护进程，负责在 dm-user 路径下提供快照读写。update_engine 通过 Unix 域套接字跟它通信，两个关键命令：

- `initiate_merge,<设备名>`：触发后台合并，等待 `success` 响应。
- `merge_percent`：查询合并进度百分比。

合并的触发时机有严格前提（9.4 节第 4 步）：update_engine 的清理动作先等 `sys.boot_completed`，再等当前槽被标记成功（`MarkBootSuccessful`），两者都满足才 `InitiateMerge`。这保证了“只有确认新系统能用，才把差异固化进底层”。

还有一个衔接第 12 章的细节：SELinux 策略加载前后，快照 I/O 需要接续。`StartTransition` 在加载策略前调用、`FinishTransition` 在加载后进入 enforcing 前调用——因为策略加载会改变 snapuserd 的访问权限，中间这段时间动态分区暂不可读。实现在 9.11 节深入。

## 9.6 对应用开发者意味着什么

三点。

**第一，系统应用的更新走 OTA 换分区。** 第 7 章说只读分区运行时改不了。系统应用（/system 里的 APK）要更新，要么整机 OTA 更新 system 分区，要么把更新版装到 /data 覆盖（第 16 章）。OTA 是平台级更新的通道。

**第二，更新状态可观测。** `getvar snapshot-update-status`（第 8 章）和系统属性反映快照处于 snapshotted/merging/none 哪个阶段。排查“更新后空间没释放”“更新卡住”，先看合并状态。

**第三，回退保护是双层的。** 槽位机制防更新损坏，回滚索引防降级到有漏洞的旧版。两者都通过才允许启动某个槽。

应用层的 OTA 编排（升级包何时解压、应用服务怎样推进升级）属于另一份资料，见 9.12 节的链接。

## 9.7 本章小结

- 三条路径：fastboot（接线）、A/B OTA（update_engine）、非 A/B OTA（recovery）。
- 槽位状态机：priority 选槽、tries_remaining 限尝试、successful_boot 确认成功；失败回退。
- payload 操作：REPLACE 覆盖、SOURCE_COPY 复用、SOURCE_BSDIFF 打补丁；增量包复用源字节。
- Virtual A/B 用 COW 快照承接动态分区更新，五步生命周期；合并在成功启动后。
- snapuserd 供快照读写，initiate_merge/merge_percent 通信；合并需 boot_completed + 槽成功。
- 系统应用更新走 OTA 或 /data；回退保护双层（槽位 + 回滚索引）。

## 9.8 读完应能回答

- A/B OTA 相比非 A/B 的好处是什么？（9.1 节）
- 槽位的 priority/tries_remaining/successful_boot 各起什么作用？失败怎样回退？（9.2 节）
- REPLACE、SOURCE_COPY、SOURCE_BSDIFF 各做什么？增量包为什么省流量？（9.3 节）
- Virtual A/B 为什么需要快照？COW 是什么？合并为什么放在成功启动后？（9.4 节）
- 触发合并的前提是什么？（9.5 节）

## 9.9 深入：bootloader_control 与 slot_metadata

> 进入源码，首读可跳过。主线 9.2 节讲槽位状态机；本节看 bootloader_message_ab、bootloader_control、slot_metadata 的结构体定义和 MarkBootSuccessful 实现。

`bootloader_message_ab`（覆盖 misc 前 4 KiB）与 `bootloader_control`（32 字节）：

```cpp
struct bootloader_message_ab {
    struct bootloader_message message;
    char slot_suffix[32];
    char update_channel[128];

    // Round up the entire struct to 4096-byte.
    char reserved[1888];
};

/**
 * Be cautious about the struct size change, in case we put anything post
 * bootloader_message_ab struct (b/29159185).
 */
#if (__STDC_VERSION__ >= 201112L) || defined(__cplusplus)
static_assert(sizeof(struct bootloader_message_ab) == 4096,
              "struct bootloader_message_ab size changes");
```

`hardware/interfaces/boot/1.1/default/boot_control/include/private/boot_control_definition.h`:38-53。

使用这套可选布局时，`bootloader_message_ab` 共 4096 字节，覆盖 misc 分区的前 4 KiB。

1. `message`（2048 字节）：即上面的 BCB。
2. `slot_suffix[32]` 是可用于存放 A/B 元数据的空间。AOSP 参考实现将它解释为 `bootloader_control`。
3. `update_channel[128]` 是预留的更新通道字段。
4. `reserved[1888]`：凑整 4096。

AOSP 参考实现用 `bootloader_control` 表示这个 32 字节区域。

```cpp
struct bootloader_control {
    // NUL terminated active slot suffix.
    char slot_suffix[4];
    // Bootloader Control AB magic number (see BOOT_CTRL_MAGIC).
    uint32_t magic;
    // Version of struct being used (see BOOT_CTRL_VERSION).
    uint8_t version;
    // Number of slots being managed.
    uint8_t nb_slot : 3;
    // Number of times left attempting to boot recovery.
    uint8_t recovery_tries_remaining : 3;
    // Status of any pending snapshot merge of dynamic partitions.
    uint8_t merge_status : 3;
    // Ensure 4-bytes alignment for slot_info field.
    uint8_t reserved0[1];
    // Per-slot information.  Up to 4 slots.
    struct slot_metadata slot_info[4];
    // Reserved for further use.
    uint8_t reserved1[8];
    // CRC32 of all 28 bytes preceding this field (little endian
    // format).
    uint32_t crc32_le;
} __attribute__((packed));

#if (__STDC_VERSION__ >= 201112L) || defined(__cplusplus)
static_assert(sizeof(struct bootloader_control) ==
```

`hardware/interfaces/boot/1.1/default/boot_control/include/private/boot_control_definition.h`:82-107。

走读。`bootloader_control` 共 32 字节，恰好填满 `slot_suffix[32]`：

1. `slot_suffix[4]` 是结构注释所定义的槽位后缀，例如 `_a`。参考实现另外用每槽的优先级来选择 Active Boot Slot。
2. `magic` 的值为 `0x42414342`，用于验证结构有效性。
3. `version`：结构版本号，当前为 1。
4. `nb_slot:3`：管理的槽数（通常 2）。
5. `recovery_tries_remaining:3`：recovery 剩余重试次数。
6. `merge_status:3` 是该结构定义的合并状态位。Android 13 默认 Boot Control 实现的 Virtual A/B 状态读写另走系统区的 `misc_virtual_ab_message`。
7. `slot_info[4]`：每槽的元数据（见下节），最多 4 槽。
8. `crc32_le`：前 28 字节的 CRC32 校验（小端）。

`slot_metadata` 位域与 `MarkBootSuccessful`、设活跃槽的优先级处理：

```cpp
    // Slot priority with 15 meaning highest priority, 1 lowest
    // priority and 0 the slot is unbootable.
    uint8_t priority : 4;
    // Number of times left attempting to boot this slot.
    uint8_t tries_remaining : 3;
    // 1 if this slot has booted successfully, 0 otherwise.
    uint8_t successful_boot : 1;
    // 1 if this slot is corrupted from a dm-verity corruption, 0
    // otherwise.
    uint8_t verity_corrupted : 1;
    // Reserved for further use.
    uint8_t reserved : 7;
} __attribute__((packed));

/* Bootloader Control AB
```

`hardware/interfaces/boot/1.1/default/boot_control/include/private/boot_control_definition.h`:60-74。

走读。每个槽的元数据只有 2 字节，用位域压缩：

| 位域 | 宽度 | 含义 |
| --- | --- | --- |
| `priority` | 4 bit | 启动优先级，15 最高，1 最低，0 表示不可启动 |
| `tries_remaining` | 3 bit | 剩余尝试次数（最多 7） |
| `successful_boot` | 1 bit | 是否已成功启动过 |
| `verity_corrupted` | 1 bit | dm-verity 是否检测到损坏 |
| `reserved` | 7 bit | 保留 |

AOSP 默认 Boot Control 实现将新目标槽的 `priority` 设为 15，将剩余尝试次数设为 6。其他槽里已有优先级 15 的会降为 14。系统确认当前槽成功启动后，将该槽的 `successful_boot` 设为 1。具体的引导尝试和回退由设备 bootloader 执行。

```cpp
bool BootControl::MarkBootSuccessful() {
  bootloader_control bootctrl;
  if (!LoadBootloaderControl(misc_device_, &bootctrl)) return false;

  bootctrl.slot_info[current_slot_].successful_boot = 1;
  // tries_remaining == 0 means that the slot is not bootable anymore, make
  // sure we mark the current slot as bootable if it succeeds in the last
  // attempt.
  bootctrl.slot_info[current_slot_].tries_remaining = 1;
  return UpdateAndSaveBootloaderControl(misc_device_, &bootctrl);
...
  // Set every other slot with a lower priority than the new "active" slot.
  const unsigned int kActivePriority = 15;
  const unsigned int kActiveTries = 6;
  for (unsigned int i = 0; i < num_slots_; ++i) {
    if (i != slot) {
      if (bootctrl.slot_info[i].priority >= kActivePriority)
        bootctrl.slot_info[i].priority = kActivePriority - 1;
    }
  }

  // Note that setting a slot as active doesn't change the successful bit.
  // The successful bit will only be changed by setSlotAsUnbootable().
  bootctrl.slot_info[slot].priority = kActivePriority;
  bootctrl.slot_info[slot].tries_remaining = kActiveTries;
```

`hardware/interfaces/boot/1.1/default/boot_control/libboot_control.cpp`:252-261,291-304。

## 9.10 深入：DeltaPerformer

> 进入源码，首读可跳过。主线 9.3 节讲 payload 操作；本节看 DeltaPerformer 的构造参数与操作分派。

A/B OTA 中的 payload 由描述更新的清单和操作数据构成。清单按分区组织操作。每条操作声明写入哪些块，有些操作还会引用源分区中的块。Android 13 的 `DeltaPerformer` 接收下载的字节流，按清单解析操作并交给相应的分区写入器。

```cpp
class DeltaPerformer : public FileWriter {
 public:
  // Defines the granularity of progress logging in terms of how many "completed
  // chunks" we want to report at the most.
  static const unsigned kProgressLogMaxChunks;
  // Defines a timeout since the last progress was logged after which we want to
  // force another log message (even if the current chunk was not completed).
  static const unsigned kProgressLogTimeoutSeconds;
  // These define the relative weights (0-100) we give to the different work
  // components associated with an update when computing an overall progress.
  // Currently they include the download progress and the number of completed
  // operations. They must add up to one hundred (100).
  static const unsigned kProgressDownloadWeight;
  static const unsigned kProgressOperationsWeight;
  static const uint64_t kCheckpointFrequencySeconds;

  DeltaPerformer(
      PrefsInterface* prefs,
      BootControlInterface* boot_control,
      HardwareInterface* hardware,
      DownloadActionDelegate* download_delegate,
      InstallPlan* install_plan,
      InstallPlan::Payload* payload,
      bool interactive,
      std::string update_certificates_path = constants::kUpdateCertificatesPath)
      : prefs_(prefs),
        boot_control_(boot_control),
        hardware_(hardware),
        download_delegate_(download_delegate),
        install_plan_(install_plan),
        payload_(payload),
        update_certificates_path_(std::move(update_certificates_path)),
        interactive_(interactive) {
    CHECK(install_plan_);
  }

  // FileWriter's Write implementation where caller doesn't care about
```

`system/update_engine/payload_consumer/delta_performer.h`:52-88。

构造参数给出了四个关键输入。

1. `PrefsInterface* prefs`：持久化进度，支持断点续传。
2. `BootControlInterface* boot_control` 提供槽位控制和动态分区准备接口。
3. `InstallPlan* install_plan` 保存源槽、目标槽及设备侧分区路径。按分区组织的操作序列来自 payload 清单。
4. `InstallPlan::Payload* payload`：payload 元数据（版本、大小、哈希）。

`Write` 等当前操作的数据齐备后执行对应类型。例如，`REPLACE` 使用包携带的数据覆盖目标块，`SOURCE_COPY` 从源分区读取并复制到目标。`SOURCE_BSDIFF` 用源块和补丁构成目标块。增量包可以复用源版本上的字节以减少下载量，最终仍需构造完整的目标分区视图。

```cpp
    const InstallOperation& op =
        partitions_[current_partition_].operations(GetPartitionOperationNum());

    CopyDataToBuffer(&c_bytes, &count, op.data_length());

    // Check whether we received all of the next operation's data payload.
    if (!CanPerformInstallOperation(op))
      return true;
...
    switch (op.type()) {
      case InstallOperation::REPLACE:
      case InstallOperation::REPLACE_BZ:
      case InstallOperation::REPLACE_XZ:
        op_result = PerformReplaceOperation(op);
        OP_DURATION_HISTOGRAM("REPLACE", op_start_time);
        break;
      case InstallOperation::ZERO:
      case InstallOperation::DISCARD:
        op_result = PerformZeroOrDiscardOperation(op);
        OP_DURATION_HISTOGRAM("ZERO_OR_DISCARD", op_start_time);
        break;
      case InstallOperation::SOURCE_COPY:
        op_result = PerformSourceCopyOperation(op, error);
        OP_DURATION_HISTOGRAM("SOURCE_COPY", op_start_time);
        break;
      case InstallOperation::SOURCE_BSDIFF:
      case InstallOperation::BROTLI_BSDIFF:
      case InstallOperation::PUFFDIFF:
      case InstallOperation::ZUCCHINI:
      case InstallOperation::LZ4DIFF_PUFFDIFF:
      case InstallOperation::LZ4DIFF_BSDIFF:
        op_result = PerformDiffOperation(op, error);
        OP_DURATION_HISTOGRAM(op_name, op_start_time);
        break;
```

`system/update_engine/payload_consumer/delta_performer.cc`:517-524,554-578。

如果目标 payload 使用动态分区，`update_engine` 会先准备目标布局和所需映射。Android 13 的动态分区控制代码会按产品能力选择 Virtual A/B 快照准备路径，或者直接创建用于更新的目标槽元数据。super 中的布局和属性见第 3 章 3.5 节。

## 9.11 深入：快照创建与合并触发

> 进入源码，首读可跳过。主线 9.4、9.5 节讲快照生命周期与合并；本节看 first-stage 创建快照、合并的前提等待、snapuserd 通信接口与 SELinux 接续。

Virtual A/B 快照生命周期概述与 first-stage 创建快照：

Virtual A/B 为动态分区构造一套快照视图。新版本启动时，旧分区数据与 COW（Copy-on-Write，写时复制）中的内容共同提供目标分区的完整视图。引导所需的独立 A/B 物理分区仍可直接写入目标槽。

1. **准备并写入**。libsnapshot 准备目标布局和 COW 空间。COW 可占用 super 中的可用空间，剩余部分可由 `/data` 上的后备镜像提供。快照状态单独保存在 `/metadata/ota`。
2. **安排下一次启动**。写完并通过相应的安装后处理后，更新引擎通知快照管理器写入结束，并由 Boot Control 将目标槽设为下次启动目标。AOSP 的 HAL 路径把待验证状态映射成 `SNAPSHOTTED`。
3. **按快照视图启动**。first-stage init 根据 libsnapshot 的启动判断创建逻辑分区和快照映射，按配置采用 dm-snapshot 或 dm-user 路径。需要 `snapuserd` 时在该阶段启动它，供系统读取动态分区。随后 SELinux 设置阶段接续守护进程和访问路径。
4. **确认并合并**。正常启动路径里，`update_engine` 的清理动作等待启动完成和当前槽标记成功，再发起合并。合并把快照中的数据并入底层动态分区，同时维持目标分区的读取视图。
5. **清理快照**。合并完成后，快照管理器清理相应的 COW 数据和映射，更新合并状态。目标分区此时可直接从底层块设备提供数据。

first-stage init 提前启动 `snapuserd` 的目的是让快照可读，以便完成挂载和后续初始化。实时合并属于成功启动后由更新引擎发起的阶段。第 12 章说明进程在 SELinux 策略加载前后的接续。

```cpp
bool FirstStageMount::CreateSnapshotPartitions(SnapshotManager* sm) {
    // When COW images are present for snapshots, they are stored on
    // the data partition.
    if (!InitRequiredDevices({"userdata"})) {
        return false;
    }

    use_snapuserd_ = sm->IsSnapuserdRequired();
    if (use_snapuserd_) {
        if (sm->UpdateUsesUserSnapshots()) {
            LaunchFirstStageSnapuserd(SnapshotDriver::DM_USER);
        } else {
            LaunchFirstStageSnapuserd(SnapshotDriver::DM_SNAPSHOT);
        }
...
    if (!sm->CreateLogicalAndSnapshotPartitions(super_path_)) {
        return false;
    }
```

`system/core/init/first_stage_mount.cpp`:368-381,393-395。

```cpp
void CleanupPreviousUpdateAction::WaitBootCompletedOrSchedule() {
  AcknowledgeTaskExecuted();
  TEST_AND_RETURN(running_);
  if (!kIsRecovery &&
      !android::base::GetBoolProperty(kBootCompletedProp, false)) {
    // repeat
    ScheduleWaitBootCompleted();
    return;
  }

  auto boot_time = std::chrono::duration_cast<std::chrono::milliseconds>(
      android::base::boot_clock::now().time_since_epoch());
  merge_stats_->set_boot_complete_time_ms(boot_time.count());

  LOG(INFO) << "Boot completed, waiting on markBootSuccessful()";
  CheckSlotMarkedSuccessfulOrSchedule();
...
void CleanupPreviousUpdateAction::CheckSlotMarkedSuccessfulOrSchedule() {
  AcknowledgeTaskExecuted();
  TEST_AND_RETURN(running_);
  if (!kIsRecovery &&
      !boot_control_->IsSlotMarkedSuccessful(boot_control_->GetCurrentSlot())) {
    ScheduleWaitMarkBootSuccessful();
    return;
  }
...
  if (snapshot_->InitiateMerge()) {
    WaitForMergeOrSchedule();
    return;
  }
```

`system/update_engine/aosp/cleanup_previous_update_action.cc`:175-190,204-211,430-433。

snapuserd 合并接口、SELinux 接续、合并触发：

```cpp
bool SnapuserdClient::InitiateMerge(const std::string& misc_name) {
    std::string msg = "initiate_merge," + misc_name;
    if (!Sendmsg(msg)) {
        LOG(ERROR) << "Failed to send message " << msg << " to snapuserd";
        return false;
    }
    std::string response = Receivemsg();
    return response == "success";
}

double SnapuserdClient::GetMergePercent() {
    std::string msg = "merge_percent";
    if (!Sendmsg(msg)) {
        LOG(ERROR) << "Failed to send message " << msg << " to snapuserd";
        return false;
    }
    std::string response = Receivemsg();

    return std::stod(response);
}
```

`system/core/fs_mgr/libsnapshot/snapuserd/snapuserd_client.cpp`:242-261。

走读。`SnapuserdClient` 通过 Unix 域 socket 与 snapuserd 守护进程通信：

1. `InitiateMerge(misc_name)`：发送 `"initiate_merge,<dm设备名>"`，等待 `"success"` 响应。触发后台合并。
2. `GetMergePercent()`：发送 `"merge_percent"`，返回 double 型进度百分比。
3. `QuerySnapshotStatus(misc_name)`：发送 `"getstatus,<name>"`，返回状态字符串。

两个调用点承担不同阶段的工作。

1. SELinux 设置中，`StartTransition` 在 `LoadSelinuxPolicy` 之前调用，`FinishTransition` 在策略加载之后、进入 enforcing 之前调用。这里接续的是动态分区的快照 I/O。
2. 合并阶段，libsnapshot 的 `SwitchSnapshotToMerge` 在用户态快照路径通过客户端通知 snapuserd，在其他路径则改写 device-mapper 的映射表。

```cpp
    auto snapuserd_helper = SnapuserdSelinuxHelper::CreateIfNeeded();
    if (snapuserd_helper) {
        // Kill the old snapused to avoid audit messages. After this we cannot
        // read from /system (or other dynamic partitions) until we call
        // FinishTransition().
        snapuserd_helper->StartTransition();
    }

    LoadSelinuxPolicy(policy);

    if (snapuserd_helper) {
        // Before enforcing, finish the pending snapuserd transition.
        snapuserd_helper->FinishTransition();
        snapuserd_helper = nullptr;
    }
```

`system/core/init/selinux.cpp`:961-975。

```cpp
    if (UpdateUsesUserSnapshots(lock)) {
        if (EnsureSnapuserdConnected()) {
            // This is the point where we inform the daemon to initiate/resume
            // the merge
            if (!snapuserd_client_->InitiateMerge(name)) {
                return MergeFailureCode::UnknownTable;
            }
        } else {
            LOG(ERROR) << "Failed to connect to snapuserd daemon to initiate merge";
            return MergeFailureCode::UnknownTable;
        }
    } else {
        // After this, we return true because we technically did switch to a merge
        // target. Everything else we do here is just informational.
        if (auto code = RewriteSnapshotDeviceTable(name); code != MergeFailureCode::Ok) {
            return code;
        }
    }
```

`system/core/fs_mgr/libsnapshot/snapshot.cpp`:881-898。

## 9.12 深入：与已有资料的边界

> 进入源码，首读可跳过。本节给出应用层 OTA 编排资料的入口。

如果正在排查升级包何时解压、应用服务如何推进升级或如何续跑，可查阅应用层的升级流程。[OTA 生命周期](../Android系统更新/OTA_LIFECYCLE.md)