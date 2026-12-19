# 刷机与 OTA

> 差分升级包、`update_engine`、A/B 槽位状态机、Virtual A/B COW 快照与合并、OTA 首启验证、recovery/BCB 与排障边界。

**Q1: [done] 线刷是什么？**

线刷是把镜像写进设备分区的一种刷机方式：用一根 USB 数据线连接开发机与设备，由开发机上的 `fastboot` 程序完成写入；"线"指这根数据线——通道是线缆，发起方是主机。

1. **卡刷**：升级包放在设备存储里，重启进 Recovery（升级/恢复用的精简系统），由设备自己安装。
2. **OTA**：设备联网下载升级包，在正常系统后台安装。
3. **线刷时设备不在正常系统**：要写的分区可能正是正常系统正在用的，所以先进 Bootloader 或 fastbootd。
4. **术语**：AOSP 源码没有"线刷"一词，官方动作叫 `flash`；线刷/卡刷是行业习惯称呼。

依据：AOSP system/core/fastboot/README.md（命令与协议）；"线刷/卡刷"为行业习惯称呼。

**Q2: [done] fastboot 是什么？**

fastboot 是 Android 的刷机工具：设备重启进特殊模式后，在电脑上用它把系统镜像写进设备分区。对照 adb 记——adb 是 Android 运行时让电脑指挥设备，fastboot 是 Android 不运行时让电脑给设备刷系统。

1. **为什么需要**：要刷的分区可能正被运行系统使用，因此设备需进入 Bootloader 或 fastbootd；此时 `adb` 不再可用。
2. **一次刷机就三步**：
    - `adb reboot bootloader`：进入 Bootloader 模式。
    - `fastboot flash boot boot.img`：由主机把镜像写入 boot 分区。
    - `fastboot reboot`：刷完重启。
3. **同一个词指三样**：主机上的 `fastboot` 程序、设备端接收命令的实现，以及双方使用的协议。
4. **物理与逻辑分区**：AOSP Bootloader fastboot 主要处理物理分区；`super` 内的逻辑分区及 `update-super` 由用户空间 `fastbootd` 流程处理，依赖解析 `liblp` 元数据并按需调整映射。具体支持以设备实现为准。`fastboot getvar is-userspace` 可判断设备端是否处于 userspace fastboot。

依据：system/core/fastboot/README.md、fastboot.cpp（`should_flash_in_userspace`）、system/core/fs_mgr/liblp。

**Q3: [learning] 为什么刷动态分区必须用 fastbootd？**

因为动态分区不是 GPT 里的固定区间，而是 `super` 内由元数据描述的逻辑分区——写它需要"解析元数据、重划区间、内核映射"三样能力，Bootloader 一样都没有，只有用户态 `fastbootd` 三样都有。

1. **动态分区的形状**：`system`/`vendor` 在 `super` 内占用的区间由 `liblp` 元数据描述，每次构建都可能变，不是出厂固定的一段连续扇区。
2. **写它需要三样**：解析 `liblp` 元数据、resize 重划区间、device-mapper 把区间映射成可写块设备。
3. **Bootloader 一样都没有**：它是裸机固件，没有 Linux 内核与用户态库，只认 GPT 物理分区——所以 `boot`、`vbmeta` 等物理分区仍由它刷。
4. **分工落定**：物理分区留在 Bootloader 模式刷，动态分区与 `update-super` 上移给 `fastbootd`；主机用 `getvar is-userspace` 区分，并在 Bootloader 模式下刷动态分区时直接拒绝。

依据：system/core/fastboot/fastboot.cpp（should_flash_in_userspace）；system/core/fs_mgr/liblp。

**Q4: [done] A/B 槽位是什么？**

A/B 槽位是给同一组分区准备的两份（后缀 `_a`、`_b`）：运行 A 时把新系统写进 B，重启切到 B，B 起不来再回 A。

1. **为什么两套**：只有一套时，升级等于改"正在运行的系统脚下的分区"，中途断电就无法启动。
2. **不是每个分区都两份**：传统 A/B 只给部分分区备双份；Virtual A/B 对动态分区改用快照。
3. **对刷机**：刷 `system` 实际刷的是 `system_<当前槽>`，刷错槽等于白刷；`set_active` 可改下次启动的槽。

依据：AOSP《Implement A/B updates》；bootable/recovery/bootloader_message（bootloader_control 结构）。

**Q5: [learning] 系统升级语境里的 patch 包（差分升级包）是什么？为什么只装差异也能完成升级？**

Android 系统开发里说的 patch 包，通常指 OTA（Over-the-Air，空中下发）差分升级包（incremental OTA package）：一个只携带“旧版本到新版本之间差异”的升级 zip 包，由构建工具 `ota_from_target_files` 加 `-i` 参数对比新旧两份 target_files（构建产物归档，内含分区文件、镜像与构建元数据）生成，不带 `-i` 生成的就是整包。设备端由 recovery 或 A/B 更新引擎把差异应用到现有分区。它与源码语境的补丁文件（.patch）只是重名，后者是 git 产物，与系统升级无关。

“只装差异就够”依赖三个环节：

1. **差异在构建侧生成：**构建机器同时拥有旧、新两份完整内容，差异不靠设备现算。逐文件对比时，文本与任意二进制用 bsdiff（设备端用 bspatch 以“旧文件+差异描述”还原新文件）。system 这类分区镜像按块生成差异（imgdiff 等算法），输出一串“从旧分区哪些块取数据、按什么算法变换、写到新分区哪些块”的操作序列。A/B 设备把这些操作连同校验信息打包成 payload.bin。包体积因此从几 GB 的整包缩到几十至几百 MB。
2. **应用由设备端完成：**传统 recovery 升级把设备重启进 recovery，按操作序列重建各分区。A/B 设备由 update_engine 在系统运行期把差异写入另一个 slot，校验通过后切换活动 slot 重启进新版本，新 slot 启动失败时 bootloader 依据启动计数回退旧 slot。早期基于 edify 脚本的文件级替换（逐文件打补丁）已成历史，现在都是块级（block-based）差异。
3. **源版本约束：**增量包按指定源构建版本生成，安装时设备内容必须满足包声明的源版本/分区校验条件。厂商可以直接为在网旧版本生成通往目标版本的增量包，不代表用户必须逐个安装中间版本；若设备不符合可用增量包的源条件，可提供完整 OTA。

使用边界与常见混淆：

1. **生成与验证成本高：**每发一个新版本，都要对每个在网历史版本各生成并验证一份差分包。手机与车机厂商通常只对最近若干版本出差分、更早的走整包。差分包升级失败没有中间结果可用，重要推送需要整包保底。
2. **签名与防回滚：**无论整包还是差分，升级包都要用设备信任的 release 密钥签名。Verified Boot 校验签名，并通过回滚保护拒绝把系统降到更旧的版本。
3. **同名异物的源码补丁：**.patch/.diff 文件由 `git format-patch` 生成、`git am` 应用，作用于源码树。车机项目里供应商交付的“patch 包”有时指这类源码补丁集合或修复文件的替换包，按交付说明确认，不要默认当成 OTA 差分包。

**Q6: [learning] A/B 设备的升级包由谁在什么时机应用？update_engine 的调用契约是什么？**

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

**Q7: [learning] payload 是什么？**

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

**Q8: [learning] DeltaPerformer 是什么？**

DeltaPerformer 是 update_engine 里"照单施工"的组件：OTA 期间它接收下载的字节流，按 payload 清单逐条执行块级操作，把新内容写进目标槽分区。

1. **位置与职责**：update_engine 的 payload_consumer 组件；边下载边执行，进度经 PrefsInterface 持久化，支持断点续传。
2. **按清单分派四类操作**：直接覆盖、零块/丢弃、源块复用、差分补丁（各操作语义见上题）。
3. **Virtual A/B 下的重定向**：不直接写底层分区，而是经 libsnapshot 把写入导向 COW 快照设备（见快照相关题）。
4. **闭环**：无论哪种操作，都必须逐块还原出与构建期完全一致的字节，AVB 根哈希校验才可能通过。

依据：system/update_engine/payload_consumer/delta_performer.cc（PrefsInterface 断点续传与操作分派）。

**Q9: [learning] [tags:系统启动] A/B 设备的 slot 状态机有哪些状态？重试计数怎么流转？**

每个 slot 由三个属性描述：bootable（可尝试）、successful（成功过）、retry_count（剩余尝试次数），由 bootctl HAL 持久保存。OTA 后目标槽是 bootable+非 successful+retry_count=N。每次尝试启动时 bootloader 递减计数。直到系统调用 markBootSuccessful 才置 successful 并停止倒数。计数耗尽仍未成功，槽被标 unbootable，bootloader 回退另一个 successful 槽。

1. **流转要点**：只有当前活动槽会被尝试。两个槽都非 successful 时的行为由 bootloader 实现决定（典型为停留在可尝试槽并重试）。
2. **手工干预**：bootctl 调试接口与 fastboot 的 set_active 可重置标记——OTA 反复回退时先查这组属性，再怀疑系统。
3. **口径**：状态定义以 AOSP《Implement A/B updates》为准（2026-10 检索）。重试次数默认值随 bootloader 配置，不写死。

**Q10: [learning] Virtual A/B 与双份静态 A/B 有什么区别？COW 快照写在哪里、何时回滚或合并？**

传统静态 A/B 在物理存储上为只读系统分区预留两份完整空间，升级时写入非活动槽。Virtual A/B 结合动态分区取消了在 `super` 中常驻双份大系统的要求：OTA 升级时在 `/data` 上创建写时复制（COW，Copy-on-Write）快照写入差异数据，重启验证新系统启动成功后再把快照合并回基础分区并释放空间。

1. **存储布局差异：**bootloader 直接读取的关键物理分区（如 `boot`、`vbmeta`）仍保留静态 A/B 双槽，动态系统分区则通过 `/data` 上的 COW 快照提供新版本块，显著节省 `super` 常驻容量。
2. **快照创建与写入：**`update_engine` 调用 `SnapshotManager.CreateUpdateSnapshots` 按 payload manifest 建立快照元数据，经 `MapUpdateSnapshot` 映射可写目标视图写入差异；开启 `ro.virtual_ab.compression.enabled` 时经 `dm-user` 与用户态 `snapuserd` 承接压缩快照读写，升级期间旧系统照常运行。
3. **确认合并与回滚：**重启后系统通过快照 dm 设备读取新版本；确认新槽启动成功并标记成功后，由 `InitiateMerge` 把快照合并回基础动态分区（可跨重启继续，收尾需要清理时返回 `MergeNeedsReboot`）。若新系统启动失败，boot control 会回退到旧槽并丢弃未完成的快照。
4. **版本与空间约束：**Virtual A/B 自 Android 11 起成为 GMS 新发布设备要求，Android 12 引入压缩快照，Android 13 新设备默认启用压缩快照与 `snapuserd` 用户态合并。快照通过 fiemap 在 `/data` 上按需分配，`/data` 剩余空间不足会直接阻止升级。

依据：Android 13 `system/core/fs_mgr/libsnapshot/include/libsnapshot/snapshot.h`、`frameworks/base` `UpdateEngine.java` 与 AOSP Virtual A/B 文档。

**Q11: [done] 写时复制 COW 是什么？**

COW（Copy-on-Write，写时复制）是一种"先共享、改动时才复制"的机制：多个使用者共享同一份原始数据，谁要改，先把要改的部分复制一份再改，原数据保持不动。

1. **通用原理**：原始副本保持只读＋被改部分写前另存；没写的部分永远共享——省空间也省时间。
2. **Android 里的两个同名场景**：
    - 进程内存：zygote fork 出的进程与父进程共享内存页，某页被写时才复制该页（读旧进程完全不受影响）。
    - 块设备快照（Virtual A/B）：OTA 不改底层分区原数据，把新版本差异写进单独的 COW 设备；读取时"底层旧块＋COW 新块"合成新版本视图。
3. **共同本质**：原始数据保持不动、改动另存——这就是 Virtual A/B 升级期间旧系统照常运行、失败可整体丢弃 COW 秒回退的根基。
4. **同名不同物**：两处实现完全不同（内存页复制 vs 块设备快照设备），排查时先分清说的是哪一个。

依据：system/core/fs_mgr/libsnapshot（块设备 COW）；zygote fork 的内存页 COW 见内核 copy-on-write 页管理。

**Q12: [learning] snapuserd 是什么？**

snapuserd 是 Virtual A/B 升级期的用户态守护进程：新系统的分区数据还在 COW 里时，由它把"底层旧块＋COW 新块"拼成完整的分区视图，供系统读取、也供合并使用。

1. **为什么需要**：升级后动态分区的新内容在 COW（`super` 放不下时部分 COW 文件在 `/data`），读请求必须由它拼合才能看到新版本。
2. **干什么**：配合 dm-user 块设备承接读写——读＝合成视图；合并＝把 COW 内容写回底层分区，经套接字命令触发（`initiate_merge`）与查询进度（`merge_percent`）。
3. **时机敏感**：第一阶段 init 先拉起旧安全上下文的 snapuserd；SELinux 策略加载后再无缝换到新上下文的 snapuserd 接续 I/O（init 的 `StartTransition`/`FinishTransition`）。
4. **合并闸门**：合并要等 `sys.boot_completed` 且槽被标记成功后才发起（update_engine 的 CleanupPreviousUpdateAction）——没确认健康前，底层旧数据一字节未动，这正是"失败秒回退"的原因。

依据：system/core/fs_mgr/libsnapshot/snapuserd/snapuserd_client.cpp:243-253、system/core/init/selinux.cpp:966-973、system/update_engine/aosp/cleanup_previous_update_action.cc。

**Q13: [learning] [tags:系统启动] OTA 后的首次开机要经过哪些验证？失败怎么回退？**

A/B 设备 OTA 写入后台槽，重启切到新槽后有一段“待验证”期：update_verifier 服务在启动早期对新槽的关键分区做 dm-verity 校验，同时系统跑完 `sys.boot_completed`（及产品定义的成功标记）之前，bootloader 侧的重试计数一直在倒数。验证通过后调用 bootctl HAL 的 markBootSuccessful，清除计数并把槽标记为 successful。验证失败或计数耗尽，bootloader 将该槽标记 unbootable 并回退旧槽。

1. **关键时点**：markBootSuccessful 之前“能启动”不等于“启动成功”——此刻断电或崩溃会消耗一次重试，而不是留在新槽。
2. **排障**：OTA 后反复回到旧槽，按“update_verifier 是否运行 → verity 校验是否通过 → boot_completed 是否达成 → bootctl 标记是否写入”四步取证据（AOSP《Implement A/B updates》与 update_verifier.cpp，2026-10 检索）。

**Q14: [done] [tags:系统启动] BCB 是什么？**

BCB（Bootloader Control Block，引导控制块）是启动控制记录，存放在物理 `misc` 分区。系统或 Recovery 请求操作时写入命令和参数，重启后 Bootloader 读取并据此选择启动路径；`misc` 的分区性质和布局见《分区布局》Q11。

1. **字段**：`command`（如 `boot-recovery`）、`recovery`（传给 Recovery 的参数）以及 `status`、`stage`、`reserved`。
2. **跨重启协作**：系统写入启动意图，Bootloader 重启后读取，Recovery 执行安装或清数据等操作；完成后清理相应请求，避免重复进入 Recovery。
3. **进入 Recovery**：系统可通过 BCB 请求；Bootloader 也可能按按键、启动原因或产品策略直接进入，未必经过系统写入的 BCB。
4. **排障**：检查 BCB 命令与参数、请求是否清除，以及目标设备启动日志；具体字段布局以目标版本源码为准。

依据：bootable/recovery/bootloader_message/include/bootloader_message/bootloader_message.h（misc 布局与 BCB 字段）。

**Q15: [done] 进入 fastbootd 有哪两条路径？**

两条路，终点都是 fastbootd，写进 BCB 的内容不同：

1. **`adb reboot fastboot`**（正常系统里敲）：系统往 BCB 写 `command=boot-recovery`、参数 `--fastboot`，重启进 Recovery，由 Recovery 启动 fastbootd。
2. **`fastboot reboot fastboot`**（Bootloader 模式里敲）：主机发协议命令 `reboot-fastboot`，Bootloader 往 BCB 写 `command=boot-fastboot`，重启进 Recovery，Recovery 把它当 `--fastboot` 执行。
3. **边界**：不支持动态分区的设备，第一条改道去 Bootloader；fastbootd 期间 `adb` 不可用。

依据：system/core/init/reboot.cpp:1065-1078、bootable/recovery/recovery_main.cpp:165-166、bootable/recovery/etc/init.rc:93-96 与 132-133。

**Q16: [learning] U 盘升级与 OTA 是互斥的升级方式吗？**

不是。U 盘描述升级包的传输和存放介质，OTA 在 Android 工程中也常指系统更新包和更新框架；本地文件同样可能交给 update_engine 处理。实际写入路径由设备升级应用、包格式和平台实现决定。

1. **确认入口**：查升级应用的日志、调用链和包内容，判断是 update_engine、recovery 还是厂商刷写流程。
2. **确认写入对象**：核对 payload、目标分区及 slot，而不是根据“U 盘升级”推断所有存储都会被覆盖。
3. **确认完成状态**：下载或读取包成功、写入完成、切槽和新系统启动成功是不同阶段，应分别检查。

**Q17: [learning] A/B 升级切换 slot 后，为什么不能断言所有分区都换了一份？**

slot 是引导和更新使用的逻辑选择，不意味着设备上的每个分区都有两份独立物理副本。分区是否参与更新、如何映射和是否共享，取决于设备布局和更新类型。

传统 A/B 可为部分分区准备两个槽位；动态分区由 super 元数据和 device-mapper 映射，Virtual A/B 对动态分区可使用快照。用户数据及厂商分区的处理也取决于实际方案。排查时应结合当前 slot、payload 清单、逻辑分区元数据和块设备映射，而非只看一个槽位后缀。

**Q18: [learning] 系统升级成功、切槽成功和启动成功各证明什么？**

它们分别描述更新写入、下次启动目标选择和新系统运行状态，不能互相替代。成功写入目标不保证新系统已经启动，也不保证应用业务正常。

1. **更新完成**：更新组件报告目标写入和相关校验结果，具体范围由日志与 payload 决定。
2. **切换目标**：启动控制设置下一次启动的 slot；仍需重启并确认实际启动的 slot。
3. **启动成功**：系统将新槽标记成功有助于后续回退或快照合并决策，但业务界面和应用仍需要各自验证。

**Q19: [learning] 恢复出厂后升级异常消失，为什么不能直接断定哪项数据导致问题？**

恢复出厂会改变多个设备状态，故恢复正常只能证明这次组合操作后现象消失，不能单独证明 scratch、应用数据或包缓存中的某一项是根因。

应在可重置设备上保存操作前后的分区映射、挂载、upper 文件清单及哈希、包状态和日志，再分别控制清理条件。若缺少故障前数据，后续干净状态不能证明故障时上层目录为空；厂商恢复流程是否清理或使 scratch 失效，也需通过实现与实验确认。
