# 刷机与 OTA

> 差分升级包、`update_engine`、A/B 槽位状态机、Virtual A/B COW 快照与合并、OTA 首启验证、recovery/BCB 与排障边界。

**Q1: [learning] 系统升级语境里的 patch 包（差分升级包）是什么？为什么只装差异也能完成升级？**

Android 系统开发里说的 patch 包，通常指 OTA（Over-the-Air，空中下发）差分升级包（incremental OTA package）：一个只携带“旧版本到新版本之间差异”的升级 zip 包，由构建工具 `ota_from_target_files` 加 `-i` 参数对比新旧两份 target_files（构建产物归档，内含分区文件、镜像与构建元数据）生成，不带 `-i` 生成的就是整包。设备端由 recovery 或 A/B 更新引擎把差异应用到现有分区。它与源码语境的补丁文件（.patch）只是重名，后者是 git 产物，与系统升级无关。

“只装差异就够”依赖三个环节：

1. **差异在构建侧生成：**构建机器同时拥有旧、新两份完整内容，差异不靠设备现算。逐文件对比时，文本与任意二进制用 bsdiff（设备端用 bspatch 以“旧文件+差异描述”还原新文件）。system 这类分区镜像按块生成差异（imgdiff 等算法），输出一串“从旧分区哪些块取数据、按什么算法变换、写到新分区哪些块”的操作序列。A/B 设备把这些操作连同校验信息打包成 payload.bin。包体积因此从几 GB 的整包缩到几十至几百 MB。
2. **应用由设备端完成：**传统 recovery 升级把设备重启进 recovery，按操作序列重建各分区。A/B 设备由 update_engine 在系统运行期把差异写入另一个 slot，校验通过后切换活动 slot 重启进新版本，新 slot 启动失败时 bootloader 依据启动计数回退旧 slot。早期基于 edify 脚本的文件级替换（逐文件打补丁）已成历史，现在都是块级（block-based）差异。
3. **正确性靠版本链保证：**差分包从“确定的旧版本”出发——包内元数据记录旧分区哈希与目标版本指纹，设备当前分区哈希必须与之匹配才继续安装。停在更旧版本、分区被改过或试图降级都会被拒绝。所以差分包必须沿升级链逐级下发（如 1.0→1.1→1.2），断链场景用整包兜底——整包携带全量镜像，任何版本都能直接刷，这就是整包（full OTA）存在的意义。

使用边界与常见混淆：

1. **生成与验证成本高：**每发一个新版本，都要对每个在网历史版本各生成并验证一份差分包。手机与车机厂商通常只对最近若干版本出差分、更早的走整包。差分包升级失败没有中间结果可用，重要推送需要整包保底。
2. **签名与防回滚：**无论整包还是差分，升级包都要用设备信任的 release 密钥签名。Verified Boot 校验签名，并通过回滚保护拒绝把系统降到更旧的版本。
3. **同名异物的源码补丁：**.patch/.diff 文件由 `git format-patch` 生成、`git am` 应用，作用于源码树。车机项目里供应商交付的“patch 包”有时指这类源码补丁集合或修复文件的替换包，按交付说明确认，不要默认当成 OTA 差分包。

**Q2: [learning] A/B 设备的升级包由谁在什么时机应用？update_engine 的调用契约是什么？**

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

**Q3: [learning] [tags:系统启动] A/B 设备的 slot 状态机有哪些状态？重试计数怎么流转？**

每个 slot 由三个属性描述：bootable（可尝试）、successful（成功过）、retry_count（剩余尝试次数），由 bootctl HAL 持久保存。OTA 后目标槽是 bootable+非 successful+retry_count=N。每次尝试启动时 bootloader 递减计数。直到系统调用 markBootSuccessful 才置 successful 并停止倒数。计数耗尽仍未成功，槽被标 unbootable，bootloader 回退另一个 successful 槽。

1. **流转要点**：只有当前活动槽会被尝试。两个槽都非 successful 时的行为由 bootloader 实现决定（典型为停留在可尝试槽并重试）。
2. **手工干预**：bootctl 调试接口与 fastboot 的 set_active 可重置标记——OTA 反复回退时先查这组属性，再怀疑系统。
3. **口径**：状态定义以 AOSP《Implement A/B updates》为准（2026-10 检索）。重试次数默认值随 bootloader 配置，不写死。

**Q4: [learning] Virtual A/B 与双份静态 A/B 有什么区别？COW 快照写在哪里、何时回滚或合并？**

传统静态 A/B 在物理存储上为只读系统分区预留两份完整空间，升级时写入非活动槽。Virtual A/B 结合动态分区取消了在 `super` 中常驻双份大系统的要求：OTA 升级时在 `/data` 上创建写时复制（COW，Copy-on-Write）快照写入差异数据，重启验证新系统启动成功后再把快照合并回基础分区并释放空间。

1. **存储布局差异：**bootloader 直接读取的关键物理分区（如 `boot`、`vbmeta`）仍保留静态 A/B 双槽，动态系统分区则通过 `/data` 上的 COW 快照提供新版本块，显著节省 `super` 常驻容量。
2. **快照创建与写入：**`update_engine` 调用 `SnapshotManager.CreateUpdateSnapshots` 按 payload manifest 建立快照元数据，经 `MapUpdateSnapshot` 映射可写目标视图写入差异；开启 `ro.virtual_ab.compression.enabled` 时经 `dm-user` 与用户态 `snapuserd` 承接压缩快照读写，升级期间旧系统照常运行。
3. **确认合并与回滚：**重启后系统通过快照 dm 设备读取新版本；确认新槽启动成功并标记成功后，由 `InitiateMerge` 把快照合并回基础动态分区（可跨重启继续，收尾需要清理时返回 `MergeNeedsReboot`）。若新系统启动失败，boot control 会回退到旧槽并丢弃未完成的快照。
4. **版本与空间约束：**Virtual A/B 自 Android 11 起成为 GMS 新发布设备要求，Android 12 引入压缩快照，Android 13 新设备默认启用压缩快照与 `snapuserd` 用户态合并。快照通过 fiemap 在 `/data` 上按需分配，`/data` 剩余空间不足会直接阻止升级。

依据：Android 13 `system/core/fs_mgr/libsnapshot/include/libsnapshot/snapshot.h`、`frameworks/base` `UpdateEngine.java` 与 AOSP Virtual A/B 文档。

**Q5: [learning] [tags:系统启动] OTA 后的首次开机要经过哪些验证？失败怎么回退？**

A/B 设备 OTA 写入后台槽，重启切到新槽后有一段“待验证”期：update_verifier 服务在启动早期对新槽的关键分区做 dm-verity 校验，同时系统跑完 `sys.boot_completed`（及产品定义的成功标记）之前，bootloader 侧的重试计数一直在倒数。验证通过后调用 bootctl HAL 的 markBootSuccessful，清除计数并把槽标记为 successful。验证失败或计数耗尽，bootloader 将该槽标记 unbootable 并回退旧槽。

1. **关键时点**：markBootSuccessful 之前“能启动”不等于“启动成功”——此刻断电或崩溃会消耗一次重试，而不是留在新槽。
2. **排障**：OTA 后反复回到旧槽，按“update_verifier 是否运行 → verity 校验是否通过 → boot_completed 是否达成 → bootctl 标记是否写入”四步取证据（AOSP《Implement A/B updates》与 update_verifier.cpp，2026-10 检索）。

**Q6: [learning] [tags:系统启动] recovery 是怎么进入的？BCB（misc 分区）在其中扮演什么角色？**

进入 recovery 有两条路：其一，bootloader 直接挂载 recovery 分区（独立内核+ramdisk）启动。其二，Android 运行中把 BCB（bootloader control message，写在 misc 分区，含 command 字段）写入后重启，bootloader 读 BCB 决定进 recovery 而非正常系统——OTA 安装、恢复出厂、fastbootd 都走这条消息通道。

1. **BCB 的字段**：command（boot-recovery、boot-fastboot 等）+ recovery 正文（如 `--update_package=...` 参数），recovery 的 init 解析后执行对应动作。
2. **fastbootd 与 bootloader fastboot**：同名不同层——bootloader fastboot 是引导级。fastbootd 是跑在 recovery ramdisk 里的用户态实现，支持动态分区操作。
3. **排障**：recovery 循环或指令不生效，先 dump misc 内容，确认 BCB 是否被正确写入与清除。

**Q7: [learning] U 盘升级与 OTA 是互斥的升级方式吗？**

不是。U 盘描述升级包的传输和存放介质，OTA 在 Android 工程中也常指系统更新包和更新框架；本地文件同样可能交给 update_engine 处理。实际写入路径由设备升级应用、包格式和平台实现决定。

1. **确认入口**：查升级应用的日志、调用链和包内容，判断是 update_engine、recovery 还是厂商刷写流程。
2. **确认写入对象**：核对 payload、目标分区及 slot，而不是根据“U 盘升级”推断所有存储都会被覆盖。
3. **确认完成状态**：下载或读取包成功、写入完成、切槽和新系统启动成功是不同阶段，应分别检查。

**Q8: [learning] A/B 升级切换 slot 后，为什么不能断言所有分区都换了一份？**

slot 是引导和更新使用的逻辑选择，不意味着设备上的每个分区都有两份独立物理副本。分区是否参与更新、如何映射和是否共享，取决于设备布局和更新类型。

传统 A/B 可为部分分区准备两个槽位；动态分区由 super 元数据和 device-mapper 映射，Virtual A/B 对动态分区可使用快照。用户数据及厂商分区的处理也取决于实际方案。排查时应结合当前 slot、payload 清单、逻辑分区元数据和块设备映射，而非只看一个槽位后缀。

**Q9: [learning] 系统升级成功、切槽成功和启动成功各证明什么？**

它们分别描述更新写入、下次启动目标选择和新系统运行状态，不能互相替代。成功写入目标不保证新系统已经启动，也不保证应用业务正常。

1. **更新完成**：更新组件报告目标写入和相关校验结果，具体范围由日志与 payload 决定。
2. **切换目标**：启动控制设置下一次启动的 slot；仍需重启并确认实际启动的 slot。
3. **启动成功**：系统将新槽标记成功有助于后续回退或快照合并决策，但业务界面和应用仍需要各自验证。

**Q10: [learning] 恢复出厂后升级异常消失，为什么不能直接断定哪项数据导致问题？**

恢复出厂会改变多个设备状态，故恢复正常只能证明这次组合操作后现象消失，不能单独证明 scratch、应用数据或包缓存中的某一项是根因。

应在可重置设备上保存操作前后的分区映射、挂载、upper 文件清单及哈希、包状态和日志，再分别控制清理条件。若缺少故障前数据，后续干净状态不能证明故障时上层目录为空；厂商恢复流程是否清理或使 scratch 失效，也需通过实现与实验确认。
