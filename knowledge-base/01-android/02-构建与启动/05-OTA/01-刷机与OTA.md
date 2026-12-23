# 刷机与 OTA

> 差分升级包、`update_engine`、A/B 槽位状态机、Virtual A/B COW 快照与合并、OTA 首启验证、recovery/BCB 与排障边界。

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

**Q3: [learning] 为什么单独刷写动态逻辑分区通常使用 fastbootd？**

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

**Q6: [learning] U 盘升级与 OTA 是互斥的升级方式吗？**

不是。U 盘描述升级包的传输和存放介质，OTA 在 Android 工程中也常指系统更新包和更新框架。本地文件同样可能交给 update_engine 处理。实际写入路径由设备升级应用、包格式和平台实现决定。

1. **确认入口**：查升级应用的日志、调用链和包内容，判断是 update_engine、recovery 还是厂商刷写流程。
2. **确认写入对象**：核对 payload、目标分区及 slot，而不是根据“U 盘升级”推断所有存储都会被覆盖。
3. **确认完成状态**：下载或读取包成功、写入完成、切槽和新系统启动成功是不同阶段，应分别检查。

**Q7: [done] A/B 槽位是什么？**

A/B 槽位让设备在当前版本运行时准备另一套启动目标，重启后尝试新版本。若新槽未成功且旧槽仍可用，引导程序可按策略回退。

1. **传统 A/B**。参与更新的分区可保留两份内容，常用 _a 和 _b 区分。
2. **Virtual A/B**。关键启动分区仍可保留双份，动态分区通过快照提供目标版本视图。
3. **诊断**。分别核对当前运行槽、下次启动目标和成功标志，不能用其中一项代替另外两项。

**Q8: [learning] [tags:系统启动] A/B 新槽从待尝试到成功或回退如何流转？**

启动控制信息描述槽位优先级、可启动性、成功状态和剩余尝试次数。下次优先尝试某槽不等于当前已经运行该槽。

1. 安装完成后将目标槽设为可尝试，尚未确认成功，并按实现设置尝试次数。
2. 引导程序选择可启动槽，尝试未成功确认的槽时扣减剩余次数。计数按启动尝试变化，不按时间持续倒数。
3. 系统调用 markBootSuccessful 确认当前槽成功。若未成功且重试耗尽，引导程序可选另一可用槽。依据为 AOSP《Implement A/B updates》。

**Q9: [learning] 系统升级语境里的 patch 包（差分升级包）是什么？**

差分升级包使用指定旧版本的数据重建目标版本。它是设备更新包，与作用于源码的补丁文件用途不同。

1. **构建**。ota_from_target_files 通过 -i 指定源版本的 target_files，结合目标归档生成增量包。省略该选项时生成完整包。
2. **应用**。未变化的内容可复用，变化较小的区域可用补丁表达，其余区域也可直接携带新数据。压缩后的体积取决于实际差异。
3. **源版本约束**。设备必须满足包要求的源版本和内容校验。若直接提供跨版本差分包，不需要逐个安装中间版本。
4. **维护成本**。每条支持的升级路径都要验证。未覆盖的旧版本可按发布策略提供完整包。

**Q10: [learning] A/B 设备的升级包由谁在什么时机应用？**

A/B 设备的升级由 update_engine 在系统正常运行期间后台写入未使用的 slot，不需要重启进 recovery。安装完成并通过校验后，新 slot 默认被置为 active，设备下次重启尝试进入新版本。驱动这条链路的是系统更新应用（Google 设备上为 GmsCore）：它通过 `UpdateEngine` SystemApi 绑定服务、下发 payload，并靠回调接收进度与结果。

1. **调用流程：**`UpdateEngine` 的最小流程是创建实例、`bind` 注册回调、`applyPayload` 下发升级。安装期间回调 `onStatusUpdate(status, percent)` 汇报进度，结束时回调 `onPayloadApplicationComplete(errorCode)`。错误码与 update_engine 的 error_code.h 对齐（`SUCCESS` 为 0）。
2. **applyPayload 参数：**`applyPayload(url, offset, size, headerKeyValuePairs)` 的四个参数按职责逐项说明：

    1. `url`：payload 位置。非流式更新可用 `file://` 指向本地文件。Google OTA 的 url 指向一个 zip，payload 以未压缩形式存放在 zip 内。
    2. `offset`：payload 在 url 文件中的起始偏移。
    3. `size`：payload 长度。offset 与 size 配合用于在 zip 里定位 payload 部分。
    4. `headerKeyValuePairs`：向 update_engine 传递元数据键值对。Google 实现中这些键值对存为 zip 内的 payload_properties.txt，javadoc 示例包含 FILE_HASH、FILE_SIZE、METADATA_HASH、METADATA_SIZE。完整键表由 update_engine 的 constants 定义。

3. **slot 切换控制：**javadoc 描述的默认行为是升级成功结束后新 slot 即被置为 active，下次重启尝试进入新 slot。传 `SWITCH_SLOT_ON_REBOOT=0` 可推迟切换。之后以同一 payload 传 `SWITCH_SLOT_ON_REBOOT=1` 重新调用 `applyPayload`，update_engine 校验完整性后做最小工作切换 slot。
4. **中断与撤销：**三个方法分别覆盖不同的中断场景：

    1. `cancel()` 永久取消进行中的升级。
    2. `suspend()` 与 `resume()` 暂停、续跑安装。
    3. `resetStatus()` 撤销已完成但尚未重启进入的升级。

5. **与 recovery 路径的分界：**传统 recovery 安装由 `RecoverySystem` 写入 /misc 的 bootloader 控制块（setupBcb/clearBcb）并重启执行。A/B 路径由 update_engine 在线完成写入，重启只承担切换 slot。

依据：Android 13 的 frameworks/base/core/java/android/os/UpdateEngine.java 与 UpdateEngineCallback.java（类注释与 applyPayload javadoc）、RecoverySystem.java 的 setupBcb/clearBcb。

**Q11: [learning] OTA payload 包含哪些更新数据？**

payload 是 A/B OTA 升级包里真正携带"怎么把分区改成新版本"的核心文件（payload.bin）：头部是清单（Manifest），后面跟着操作数据流——清单按分区列出一系列块级操作，设备端照着执行。

1. **两大组成**：Manifest（每个目标块"变成什么样"的操作清单＋校验信息）＋ 数据流（各操作所需数据：新块内容或差分补丁）。
2. **四大类操作**：
    - 直接覆盖：REPLACE、REPLACE_BZ、REPLACE_XZ——数据解压后直接写入目标块，全量包主力。
    - 零块/丢弃：ZERO、DISCARD——空闲块填零或丢弃，省包体积。
    - 源块复用：SOURCE_COPY——从当前槽复制未变的块，增量包主力，零下载流量。
    - 差分补丁：SOURCE_BSDIFF、BROTLI_BSDIFF、PUFFDIFF——源块＋补丁运算还原新块，用于改动小的块（APK/so/DEX）；更新的 ZUCCHINI、LZ4DIFF 由更高 payload 版本号启用。
3. **为什么必须块级**：AVB 根哈希按块计算，操作必须逐块还原出与构建期完全一致的字节，验签才能通过。
4. **大小差距的来源**：增量包靠 SOURCE_COPY 复用绝大多数未变块，再用差分补丁表达少量改动——几 GB 的更新压到几百 MB。

依据：system/update_engine/update_metadata.proto（InstallOperation 枚举）、payload_consumer/payload_constants.h（各操作的 minor version 门控）。

**Q12: [learning] DeltaPerformer 如何执行 OTA 更新操作？**

DeltaPerformer 在接收 payload 数据流时解析清单并推动分区操作，进度记录用于中断后恢复。

1. 读取并校验更新元数据，确认目标分区和操作序列。
2. 当当前操作所需的数据已到齐时，按类型读取源块、执行补丁或直接写入，结果送往目标分区写入器。
3. 传统 A/B 写入目标槽，Virtual A/B 可经快照写入器保存变化。
4. 按已完成操作保存进度。恢复时核对更新身份和进度，再继续处理。依据为 update_engine 的 delta_performer.cc。

**Q13: [done] 写时复制 COW 是什么？**

写时复制 COW（Copy-on-Write）让多个视图先共享未修改的数据，在发生写入时再分离变化的部分。

1. **进程内存**。Zygote 派生子进程后，私有可写映射的页面可暂时共享。发生写入时，内核按需建立私有副本。
2. **块设备快照**。Virtual A/B 在合并前通过基础数据与变化记录提供新系统视图，未变化的内容无需提前复制。
3. **边界**。前者以内存页管理私有写入，后者还需跟踪持久化、切槽和合并状态。开始合并后的回退条件与合并前不同。

**Q14: [learning] Virtual A/B 与双份静态 A/B 有什么区别？**

传统 A/B 为参与更新的分区保留两份内容，Virtual A/B 通过快照减少动态分区长期占用的空间。

1. **存储**。启动关键物理分区仍可保留双槽。动态分区的写时复制数据可使用 super 中的可用空间，也可按设备方案使用数据分区上的后备文件。
2. **更新**。SnapshotManager 创建目标快照，旧系统继续运行，新内容写到目标视图。启用用户空间快照时由 snapuserd 协助提供读取视图。
3. **验证**。新系统通过快照启动，确认成功并满足合并条件后才将变化写回基础分区。合并已经开始后不能再假定可以丢弃快照恢复旧版本。
4. **代价**。需要检查快照空间、启动时映射和跨重启合并状态。依据为 Android 13 libsnapshot/snapshot.h 与 AOSP Virtual A/B 文档。

**Q15: [learning] snapuserd 在快照合并中负责什么？**

snapuserd 是 Virtual A/B 升级期的用户态守护进程：新系统的分区数据还在 COW 里时，由它把"底层旧块＋COW 新块"拼成完整的分区视图，供系统读取、也供合并使用。

1. **为什么需要**：升级后动态分区的新内容在 COW（`super` 放不下时部分 COW 文件在 `/data`），读请求必须由它拼合才能看到新版本。
2. **干什么**：配合 dm-user 块设备承接读写——读＝合成视图；合并＝把 COW 内容写回底层分区，经套接字命令触发（`initiate_merge`）与查询进度（`merge_percent`）。
3. **时机敏感**：第一阶段 init 先拉起旧安全上下文的 snapuserd；SELinux 策略加载后再无缝换到新上下文的 snapuserd 接续 I/O（init 的 `StartTransition`/`FinishTransition`）。
4. **合并闸门**：合并要等 `sys.boot_completed` 且槽被标记成功后才发起（update_engine 的 CleanupPreviousUpdateAction）——没确认健康前，底层旧数据一字节未动，这正是"失败秒回退"的原因。

依据：system/core/fs_mgr/libsnapshot/snapuserd/snapuserd_client.cpp:243-253、system/core/init/selinux.cpp:966-973、system/update_engine/aosp/cleanup_previous_update_action.cc。

**Q16: [learning] [tags:系统启动] A/B 设备首次进入新槽时怎样验证启动成功？**

引导程序允许启动、系统验证通过和槽位成功标记是不同检查点。sys.boot_completed 无法替代槽位成功标记。

1. 引导程序检查候选槽和受保护的启动内容，在允许尝试时进入新系统。
2. 按产品实现，update_verifier 可读取要求验证的数据块，利用 dm-verity 检查目标系统。
3. 验证成功后通过启动控制接口标记当前槽成功。实际标记时机以目标分支为准，不能假定总在全局启动完成属性置位之后。
4. 反复回退时对照每次启动的槽位、验证日志、成功标记和重试次数。依据为 AOSP《Implement A/B updates》和 update_verifier.cpp。

**Q17: [learning] A/B 升级切换 slot 后，为什么不能断言所有分区都换了一份？**

slot 是引导和更新使用的逻辑选择，不意味着设备上的每个分区都有两份独立物理副本。分区是否参与更新、如何映射和是否共享，取决于设备布局和更新类型。

传统 A/B 可为部分分区准备两个槽位。动态分区由 super 元数据和 device-mapper 映射，Virtual A/B 对动态分区可使用快照。用户数据及厂商分区的处理也取决于实际方案。排查时应结合当前 slot、payload 清单、逻辑分区元数据和块设备映射，而非只看一个槽位后缀。

**Q18: [learning] 系统升级成功、切槽成功和启动成功各证明什么？**

它们分别描述更新写入、下次启动目标选择和新系统运行状态，不能互相替代。成功写入目标不保证新系统已经启动，也不保证应用业务正常。

1. **更新完成**：更新组件报告目标写入和相关校验结果，具体范围由日志与 payload 决定。
2. **切换目标**：启动控制设置下一次启动的 slot；仍需重启并确认实际启动的 slot。
3. **启动成功**：系统将新槽标记成功有助于后续回退或快照合并决策，但业务界面和应用仍需要各自验证。

**Q19: [learning] 恢复出厂后升级异常消失，为什么不能直接断定哪项数据导致问题？**

恢复出厂会改变多个设备状态，故恢复正常只能证明这次组合操作后现象消失，不能单独证明 scratch、应用数据或包缓存中的某一项是根因。

应在可重置设备上保存操作前后的分区映射、挂载、upper 文件清单及哈希、包状态和日志，再分别控制清理条件。若缺少故障前数据，后续干净状态不能证明故障时上层目录为空。厂商恢复流程是否清理或使 scratch 失效，也需通过实现与实验确认。
