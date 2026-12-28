# 第 32 章　刷机与 OTA

[上一章](../04-系统启动/11-启动优化.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-Fastboot诊断.md)

## 第1节　线刷与恢复入口

**Q1: [done] 线刷是什么？**

线刷通常指开发机通过数据线连接设备并写入镜像。Android 常用 fastboot，部分厂商使用专用工具。

1. **线刷**。主机负责选择并传输镜像，设备端在引导、恢复或厂商下载环境中写入。
2. **本地升级**。升级包可从存储卡或 U 盘读取，实际写入由恢复环境、更新引擎或厂商工具完成。
3. **空中升级**。OTA（Over-the-Air）描述通过网络分发更新，安装位置和时机取决于更新方案。

**Q2: [done] fastboot 是什么？**

fastboot 是刷写与设备管理协议，也指主机命令行工具及设备端实现。连接成功只说明协议通道可用，具体操作受设备能力和锁定状态限制。

1. **主机端**。fastboot 工具发送查询、镜像传输和重启等命令。adb 使用另一套协议，不能替代 fastboot 会话。
2. **设备端**。命令可由引导固件处理，也可由恢复环境中的 fastbootd 处理。
3. **识别环境**。按 AOSP fastboot 文档，支持时可查询 `fastboot getvar is-userspace`，结果为 yes 表示正在使用用户空间实现。

**Q3: [learning] 刷写动态分区为什么常用 fastbootd？**

逻辑分区由 super 元数据描述，单独更新它可能涉及区间调整和块设备映射。AOSP 将这些能力放在用户空间 fastbootd。

1. 通过 liblp 读取目标分区、分组和实际区间，检查目标镜像能否放下。
2. 需要时更新布局并通过 device-mapper 建立映射，再向目标逻辑设备写入。
3. 写入完整 super 容器与单独写某个逻辑分区是不同操作。具体支持范围按产品刷写流程及 fastboot.cpp 的 should_flash_in_userspace 判断。

**Q4: [done] [tags:系统启动] BCB 是什么？**

BCB（Bootloader Control Block，引导控制块）是启动控制记录，存放在物理 `misc` 分区。系统或 Recovery 请求操作时写入命令和参数，重启后 Bootloader 读取并据此选择启动路径。

1. **字段**：`command`（如 `boot-recovery`）、`recovery`（传给 Recovery 的参数）以及 `status`、`stage`、`reserved`。
2. **跨重启协作**：系统写入启动意图，Bootloader 重启后读取，Recovery 执行安装或清数据等操作；完成后清理相应请求，避免重复进入 Recovery。
3. **进入 Recovery**：系统可通过 BCB 请求；Bootloader 也可能按按键、启动原因或产品策略直接进入，未必经过系统写入的 BCB。
4. **排障**：检查 BCB 命令与参数、请求是否清除，以及目标设备启动日志；具体字段布局以目标版本源码为准。

依据：bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h（misc 布局与 BCB 字段）。

**Q5: [done] 进入 fastbootd 有哪两条路径？**

两条路，终点都是 fastbootd，写进 BCB 的内容不同：

1. **`adb reboot fastboot`**（正常系统里敲）：系统往 BCB 写 `command=boot-recovery`、参数 `--fastboot`，重启进 Recovery，由 Recovery 启动 fastbootd。
2. **`fastboot reboot fastboot`**（Bootloader 模式里敲）：主机发协议命令 `reboot-fastboot`，Bootloader 往 BCB 写 `command=boot-fastboot`，重启进 Recovery，Recovery 把它当 `--fastboot` 执行。
3. **边界**：不支持动态分区的设备，第一条改道去 Bootloader；fastbootd 期间 `adb` 不可用。

依据：system/core/init/reboot.cpp:1065-1078、bootable/recovery/recovery_main.cpp:165-166、bootable/recovery/etc/init.rc:93-96 与 132-133。

**Q6: [learning] U 盘能安装 OTA 包吗？**

可以从 U 盘读取 Android 系统更新包。介质决定包从哪里来，实际写入路径取决于更新客户端、包格式和平台实现。

1. **确认入口**：查升级应用的日志、调用链和包内容，判断是 update_engine、recovery 还是厂商刷写流程。
2. **确认写入对象**：核对 payload、目标分区及 slot，而不是根据“U 盘升级”推断所有存储都会被覆盖。
3. **确认完成状态**：下载或读取包成功、写入完成、切槽和新系统启动成功是不同阶段，应分别检查。

## 第2节　双槽与升级包

**Q7: [done] A/B 槽位是什么？**

A/B 槽位让设备在当前版本运行时准备另一套启动目标，重启后尝试新版本。若新槽未成功且旧槽仍可用，引导程序可按策略回退。

1. **传统 A/B**。参与更新的分区可保留两份内容，常用 _a 和 _b 区分。
2. **Virtual A/B**。关键启动分区仍可保留双份，动态分区通过快照提供目标版本视图。
3. **诊断**。分别核对当前运行槽、下次启动目标和成功标志，不能用其中一项代替另外两项。

**Q8: [learning] [tags:系统启动] A/B 新槽如何转为成功或回退？**

启动控制信息描述槽位优先级、可启动性、成功状态和剩余尝试次数。下次优先尝试某槽不等于当前已经运行该槽。

1. 安装完成后将目标槽设为可尝试，尚未确认成功，并按实现设置尝试次数。
2. 引导程序选择可启动槽，尝试未成功确认的槽时扣减剩余次数。计数按启动尝试变化，不按时间持续倒数。
3. 系统调用 markBootSuccessful 确认当前槽成功。若未成功且重试耗尽，引导程序可选另一可用槽。依据为 AOSP《Implement A/B updates》。

**Q9: [learning] 全量包和差分包怎样生成目标内容？**

全量包携带重建目标内容所需的数据。差分包依赖指定旧版本的内容，可以复用未变数据、应用补丁或直接提供新数据。

Android 13 的 ota_from_target_files 使用目标归档，另用 `-i` 指定源归档时生成增量包。省略源归档时生成全量包。全量包仍可能限制目标设备和允许的版本范围。

若已有从版本 A 到 C 的直接差分包，设备满足其源版本要求时就不需要先安装 B。差分路线越多，需保存和验证的源版本组合也越多。

## 第3节　载荷写入与执行

**Q10: [learning] 谁在何时写入 A/B 更新？**

在线 A/B 更新由系统客户端通过 UpdateEngine 提交载荷，update_engine 在当前系统运行时写入目标槽或快照。重启后才有机会从新系统运行。

Android 13 的 `frameworks/base/core/java/android/os/UpdateEngine.java` 将执行过程分为三步。

1. **监听**：客户端用 `bind` 注册回调，记录当前任务和引擎状态。
2. **提交**：`applyPayload(url, offset, size, headerKeyValuePairs)` 依次指定载荷来源、起始字节偏移、字节长度与载荷属性。流式读取升级包时，偏移和长度必须定位到载荷本身，计算方法见[发布制包](04-发布制包.md) Q6。
3. **确认**：`onStatusUpdate` 提供阶段与进度，`onPayloadApplicationComplete` 回报应用载荷的结果。若提交时指定 `SWITCH_SLOT_ON_REBOOT=0`，更新可以完成而暂不激活新槽，后续处理见[升级客户端](06-升级客户端.md) Q5–Q7。

验收时再核对实际启动槽、版本和成功标记。由恢复环境执行的更新要查该环境的入口和日志。

**Q11: [learning] OTA payload 包含哪些更新数据？**

`payload.bin` 含有格式头、更新清单和操作所需的数据，另有相应的签名区域。清单按分区描述要读取和写入的块区间，设备据此重建目标内容。

1. **直接替换**：`REPLACE` 携带原始数据，`REPLACE_BZ` 和 `REPLACE_XZ` 携带需解压的数据。
2. **清零或丢弃**：`ZERO` 要求写零，`DISCARD` 请求丢弃区间，不能依赖丢弃后的读取结果必为零。
3. **复用源块**：`SOURCE_COPY` 将指定源区间复制到目标，仍需传输操作描述并校验要求的源内容。
4. **应用差分**：`SOURCE_BSDIFF`、`BROTLI_BSDIFF` 和 `PUFFDIFF` 结合源数据与补丁重建目标。使用更新的操作类型前要检查源设备的更新引擎是否支持。

同一目标版本使用不同源版本时，能复用的区间和补丁体积可能不同。以 `system/update_engine/update_metadata.proto` 中的 InstallOperation 及目标分支 `payload_consumer/payload_constants.h` 为准。

**Q12: [learning] DeltaPerformer 如何执行更新？**

DeltaPerformer 在接收 payload 数据流时解析清单并推动分区操作，进度记录用于中断后恢复。

1. 读取并校验更新元数据，确认目标分区和操作序列。
2. 当当前操作所需的数据已到齐时，按类型读取源块、执行补丁或直接写入，结果送往目标分区写入器。
3. 传统 A/B 写入目标槽，Virtual A/B 可经快照写入器保存变化。
4. 按已完成操作保存进度。恢复时核对更新身份和进度，再继续处理。依据为 update_engine 的 delta_performer.cc。

## 第4节　写时复制与快照

**Q13: [done] 写时复制 COW 是什么？**

写时复制 COW（Copy-on-Write）让多个视图先共享未修改的数据，在发生写入时再分离变化的部分。

1. **进程内存**。Zygote 派生子进程后，私有可写映射的页面可暂时共享。发生写入时，内核按需建立私有副本。
2. **块设备快照**。Virtual A/B 在合并前通过基础数据与变化记录提供新系统视图，未变化的内容无需提前复制。
3. **边界**。前者以内存页管理私有写入，后者还需跟踪持久化、切槽和合并状态。开始合并后的回退条件与合并前不同。

**Q14: [learning] Virtual A/B 如何节省分区空间？**

传统 A/B 为参与更新的分区保留两份内容，Virtual A/B 通过快照减少动态分区长期占用的空间。

1. **存储**：启动关键物理分区仍可保留双槽。动态分区的写时复制数据可使用 super 中的可用空间，也可按设备方案使用数据分区上的后备文件。
2. **更新**：SnapshotManager 创建目标快照，旧系统继续运行，新内容写到目标视图。启用用户空间快照时由 snapuserd 协助提供读取视图。
3. **验证**：新系统通过快照启动，确认成功并满足合并条件后才将变化写回基础分区。合并已经开始后不能再假定可以丢弃快照恢复旧版本。
4. **代价**：需要检查快照空间、启动时映射和跨重启合并状态。依据为 Android 13 libsnapshot/snapshot.h 与 AOSP Virtual A/B 文档。

**Q15: [learning] snapuserd 如何提供快照数据？**

使用用户空间快照时，snapuserd 通过 dm-user 接收块请求，根据写时复制记录选择数据来源。传统内核快照路径可以不经过它。

1. **读取**：未改变的块可来自基础设备。替换、复制、清零等操作按记录生成目标数据，压缩内容需先解压。即使桌面已显示新版本，底层数据也可能尚未合并。
2. **启动**：第一阶段挂载可能已依赖快照，加载 SELinux 策略时还要维持快照服务。对照 `system/core/init/selinux.cpp` 的 `StartTransition` 和 `FinishTransition` 定位交接故障。
3. **合并**：Android 13 正常启动路径中，`CleanupPreviousUpdateAction` 先等 `sys.boot_completed` 并检查当前槽成功标记，再按快照状态推进合并。合并把目标内容写入基础设备，完成后才能回收相关临时资源。

依据为 `system/core/fs_mgr/libsnapshot/snapuserd` 与 `system/update_engine/aosp/cleanup_previous_update_action.cc`。

## 第5节　启动确认与结果核对

**Q16: [learning] A/B 切槽后哪些分区仍可能共用？**

slot 是引导和更新使用的逻辑选择，不意味着设备上的每个分区都有两份独立物理副本。分区是否参与更新、如何映射和是否共享，取决于设备布局和更新类型。

传统 A/B 可为部分分区准备两个槽位。动态分区由 super 元数据和 device-mapper 映射，Virtual A/B 对动态分区可使用快照。用户数据及厂商分区的处理也取决于实际方案。排查时应结合当前 slot、payload 清单、逻辑分区元数据和块设备映射，而非只看一个槽位后缀。

**Q17: [learning] [tags:系统启动] 新槽启动成功由谁确认？**

引导程序允许启动、系统验证通过和槽位成功标记是不同检查点。sys.boot_completed 无法替代槽位成功标记。

1. 引导程序检查候选槽和受保护的启动内容，在允许尝试时进入新系统。
2. 按产品实现，update_verifier 可读取要求验证的数据块，利用 dm-verity 检查目标系统。
3. 验证成功后通过启动控制接口标记当前槽成功。实际标记时机以目标分支为准，不能假定总在全局启动完成属性置位之后。
4. 反复回退时对照每次启动的槽位、验证日志、成功标记和重试次数。依据为 AOSP《Implement A/B updates》和 update_verifier.cpp。

把当前正在运行的槽位、启动成功标记和后续重启选槽分别记录。仅看到新版本桌面，无法证明下次重启仍会保留新槽。

**Q18: [learning] 如何验证写入、切槽和启动结果？**

安装回调说明本次更新操作的结果，启动控制信息说明下一次尝试目标，重启后的当前槽和成功标记说明实际启动结果。用同一更新任务和每次启动标识关联这些证据。

1. **重启前**：保存更新包标识、完成回调、当前槽和下次启动目标。若客户端推迟激活，写入完成后下次目标可能仍是旧槽。
2. **重启后**：在提供 bootctl 且允许查询的设备上运行 `adb shell bootctl get-current-slot`。若返回 1，再用 `adb shell bootctl is-slot-marked-successful 1` 检查槽 1 的成功标记，保留命令退出状态。权限错误或接口不支持时结论未知。
3. **再次启动**：若上次已经运行新槽，这次却进入旧槽，核对引导重试和回退记录。若只采到旧槽，不能确定新槽是否曾被尝试。

最后单独核对快照清理和关键业务。依据为 Android 13 `frameworks/base/core/java/android/os/UpdateEngine.java` 和启动控制接口。
