# AVB 与 remount

> AVB/`vbmeta`/回滚保护、`dm-verity`、解锁警告屏状态机、`scratch`/`adb remount`/OverlayFS 与升级后 upper 生命周期。

**Q1: [learning] [tags:系统启动] verified boot（AVB）是怎么保证“启动运行的代码没有被篡改”的？**

Android Verified Boot（AVB）用签名元数据和分区摘要建立从 Bootloader 到只读系统分区的验证链。校验失败后是拒绝启动、进入恢复流程还是显示警告，取决于设备锁定状态、验证模式和产品实现。

机制：

1. **签名与摘要分工**：vbmeta 保存经签名的分区描述符，例如预期哈希或 hashtree 根摘要。校验公钥来自设备信任配置，常由 Bootloader/硬件信任链保护。hashtree 本身不等于整张树都存进 vbmeta。
2. **运行期校验**：fstab 里的 avb= 标志让第一阶段挂载时配置 dm-verity。只读分区每读一块就核对树状哈希，盘上内容被篡改会表现为读取错误。
3. **解锁状态**：解锁 Bootloader 会改变设备的验证状态，通常允许启动未通过原厂链验证的镜像并显示警告。这不等于信任根必然被替换。锁定状态下的处理仍取决于验证结果和设备实现。

边界：AVB/dm-verity 保护启动镜像和配置为验证的只读分区，不对可写 `/data` 提供同一种分区完整性校验。FBE 提供文件级静态数据加密，不应描述成 `/data` 的通用完整性保护。

**Q2: [learning] [tags:系统启动] AVB 的 vbmeta 链与 rollback protection 是怎么防篡改和防降级的？**

AVB 用签名描述符逐级覆盖分区：vbmeta 分区持有根公钥与各分区描述符（hash/hashtree/链式描述符），bootloader 校验 vbmeta 签名后按描述符继续校验 boot、system/vendor 等分区。被链式描述符指向的分区（如 vendor 的 vbmeta_vendor）再校验其下级——形成从 ROM 根公钥到每个字节的信任链。

1. **rollback protection**：每个分区描述符带 rollback index，设备端 fuse/RPMB 保存已见过的最大值。镜像 index 低于存储值即拒绝启动，阻止“刷旧版本利用已修补漏洞”。
2. **降级窗口**：回退到旧 slot 也受索引约束——旧 slot 的索引低于 fuse 值同样无法启动，这是 A/B 回退的隐含前提。
3. **口径**：本册讲链路与回滚在启动中的作用。AVB 算法与失败处置状态机以 source.android.com《Verified Boot》为准（2026-10 检索）。

**Q3: [learning] [tags:系统启动] dm-verity 在启动期何时生效？它与 AVB 是什么分工？**

dm-verity 是内核的块设备层校验 target：为只读分区建立 hash tree，每次块读取都经树校验，不一致则返回 I/O 错误（或按策略处置）。分工上，AVB（bootloader 侧）负责“启动前”的整分区签名校验，dm-verity（内核侧）负责“运行中”的持续校验——AVB 校验 hash tree 根摘要后，把 dm-verity 参数（根摘要、salt、表大小）经 cmdline 传给内核构建 dm 设备。

1. **生效时点**：first_stage_init 按 fstab 的 avb 标记挂载分区时由 fs_mgr 激活对应 dm-verity 设备，system/vendor 挂载即运行在校验视图上。
2. **失败表现**：运行期块损坏以 I/O 错误浮出——应用表现为读文件 `EIO`，而不是崩溃在 AVB。“启动成功但随机 IO 错误”要想到 verity 层。
3. **边界**：`adb disable-verity` 会关闭校验并把分区转为可写，属于开发行为。

**Q4: [learning] [tags:系统启动] bootloader 解锁设备开机时会看到“警告屏”，这个状态机有哪些级别？**

AVF 校验与锁定状态的组合决定开机提示级别：锁定且校验通过 → 正常无提示。解锁（orange 状态）→ 每次开机显示解锁警告数秒后才继续。校验失败但设备解锁 → 允许继续但仍警告。锁定且校验失败 → 拒绝启动（red 状态，部分平台还有损坏提示的 yellow/epsilon 变体，按平台实现）。

1. **开发影响**：解锁设备是开发与刷机的常态，警告屏等待是固定开销。验证类测试必须回到锁定状态做，否则校验路径根本没被执行。
2. **排障**：“设备突然多了一个警告屏”通常意味着 bootloader 被解锁或校验链损坏——先确认锁定状态再查 flash 历史。

**Q5: [done] Android 的 verity 是什么，为什么启用后可能清理 OverlayFS？**

Android 中讨论分区校验时，verity 通常指 **dm-verity**。其中 dm 指 device-mapper（设备映射器），是 Linux 提供的虚拟块设备框架；verity 表示完整性验证。dm-verity 是建立在 device-mapper 上的块设备校验机制，在读取受保护分区的数据时检查其是否与可信的校验信息一致，帮助发现系统分区被篡改或数据损坏。

它的工作过程可以这样理解：

1. **建立校验信息**：制作受保护的分区镜像时，为数据块生成哈希树，并将可信的根哈希纳入 Android Verified Boot（AVB，Android 验证启动）的验证链。
2. **读取时校验**：设备启动后，系统通过 dm-verity 映射访问受保护的块设备。读取数据块时，内核根据哈希树验证数据；校验失败时如何处理取决于设备配置和错误处理模式。
3. **保护范围**：dm-verity 检查的是受保护的块设备内容，不是检查所有文件，也不等于把 userdata 上的应用私有数据都纳入同一套校验。

例如，车机从 system_ext 读取出厂 Launcher APK 时，如果该分区受 dm-verity 保护，APK 所在数据块会在读取过程中接受校验。若数据块与可信校验信息不符，系统可能报告或处理校验错误，具体表现取决于设备的错误处理模式。verity 校验块内容，并不单独判断 APK 的业务逻辑是否正确。

项目中常见两种使用场景：

1. **正式系统**：通过验证启动链和受保护分区的完整性检查，降低系统镜像被持久篡改或损坏后仍被当作可信内容使用的风险。
2. **开发调试**：受支持的 userdebug 或 eng 设备可以按平台流程调整 verity 状态，再通过 adb remount 准备可写视图并推送测试文件。Android 13 的 AOSP 调试流程可能使用 OverlayFS；具体权限、是否需要重启和是否支持由设备配置决定。

例如，调试时通过 `adb push` 替换 Launcher，测试 APK 可能保存在 OverlayFS 的 upper，并遮蔽 lower 中的原 APK。Android 13 AOSP 的恢复过程如下：

1. **启用校验**：在支持的 AVB 调试设备上，`adb enable-verity` 请求设备端按当前 slot 设置 verity 状态。
2. **清理覆盖**：状态改变后，Android 调试流程主动调用 OverlayFS teardown，清理上层覆盖，并可能按后端和设备状态删除 scratch 后备镜像或逻辑分区。**这不是 dm-verity 校验数据时自动删除 upper。**
3. **重启验证**：按设备提示重启后，检查目标进程的挂载、系统路径 APK 的哈希和包管理器使用的路径。清理后可见的是当前 lower 镜像中的版本，不一定是最初出厂版本；`/data` 中的应用更新也可能影响最终使用的 APK。

清理可能影响其他调试覆盖，应先备份需要保留的内容。不能只凭命令执行就认定清理成功：本地 Android 13 的 AVB 分支在 verity 已启用时会提前返回，清理也可能失败。若此前直接改写了底层分区，清理 OverlayFS 不能还原该文件。具体行为取决于构建、权限和厂商实现。

verity 状态、bootloader 锁定状态、Verified Boot 启动颜色及挂载的只读或可写标志彼此相关，但不是同一概念。排查时应结合启动信息、实际设备映射和命令输出判断，不能只凭一个属性或 `ro` 标志推断分区当前是否经过 dm-verity。

**Q6: [done] Android 的 scratch 是什么，怎样为 OverlayFS 提供可写空间？**

scratch 是 Android 在部分设备上为调试性 OverlayFS 准备的可写工作空间。它解决的问题是：系统分区可能使用只读文件系统，开发时需要临时替换文件，却不能直接向原分区写入。scratch 提供另外一处存储，OverlayFS 再把这处修改与原系统文件合并，让程序仍通过原路径访问。

以开发者替换 `/system_ext/priv-app/Launcher/Launcher.apk` 为例，先理解涉及的几层：

1. **原始系统文件**：只读 system_ext 中的 APK 是 OverlayFS 的 lower（下层）内容。它来自原系统分区，本身不会因上层覆盖而改变。
2. **scratch 后端**：后端是提供存储空间的实际对象和映射链路，例如受设备配置支持的逻辑分区或镜像文件。它提供可读写的块设备；“后端”回答的是数据最终存在哪里、通过什么设备访问。
3. **scratch 文件系统**：系统在后端块设备上准备可写文件系统，并将其挂载到 `/mnt/scratch`。挂载点是访问入口，不是存储设备本身；文件系统负责管理其中的目录和文件。
4. **upper 和 work**：系统为 system_ext 在 scratch 中准备 OverlayFS 目录。upper 保存新增或替换后的文件，work 供 OverlayFS 内部准备对象；可写覆盖层要求二者位于同一文件系统。
5. **合并视图**：OverlayFS 将原 system_ext 作为 lower、scratch 中相应目录作为 upper，合并后仍从 `/system_ext` 提供访问。推送的新 APK 写入 upper 后，同路径的上层文件通常遮蔽 lower 中的原 APK。

例如，假设设备使用 `super` 中的 scratch 逻辑分区作为后端：系统将分配的空间映射为块设备，在其上使用文件系统并挂载到 `/mnt/scratch`；upper 中的替换 APK 最终保存在这套后端空间中。

判断实际设备时需要区分：

1. **后端位置**：Android 13 也可能在符合条件时使用 `/data` 上的后备镜像文件。应查看目标设备的映射和配置，不能仅凭 `/dev/block/dm-0` 推断最终物理位置。
2. **“scratch 文件”**：可能指工作空间中的 APK、目录或覆盖层标记，也可能指后端镜像文件，需结合具体路径判断。
3. **重启后的状态**：持久化后端未被清理时，内容可能保留；只有覆盖层重新挂载并使用该 upper 时，它才可能再次遮蔽 lower。

实际后端、启用和清理条件取决于设备配置；有些设备使用其他覆盖层存储位置，或直接重新挂载而不使用 scratch。上述 APK 路径只是示例，不能证明目标设备存在该文件。

**Q7: [done] adb remount 的原理是什么？**

adb remount 请求设备端为可调试系统分区准备可写访问，具体可能是直接重新挂载，也可能在只读文件系统上建立 OverlayFS。它不把 EROFS 本身变为可写格式。

Android 13 的 fs_mgr 会检查可重挂载分区和 verity，条件允许时准备覆盖层；某些状态更改需要重启后生效。是否支持取决于构建、权限、内核和设备配置，必须检查命令结果与实际挂载。

**Q8: [done] /dev/block/dm-0 /mnt/scratch f2fs rw 如何解析？**

这行表示当时把设备映射节点 dm-0 提供的 F2FS 文件系统以读写方式挂载到 /mnt/scratch。dm-0 是运行时 device-mapper 编号，不是稳定的物理设备身份；仅凭这一行不能判断其最终后端是否在 super 或数据分区。

**Q9: [done] adb remount 的 OverlayFS upper 重启后会保留吗，如何恢复原文件？**

可能保留。upper 的后端若持续存在且修改已持久化，重启后文件仍可能存在。只有相应覆盖层重新挂载，upper 文件才会再次遮蔽 lower 中的同名文件。

以支持调试的 Android 13 设备为例，恢复前后应检查：

1. **确认覆盖来源：**检查目标进程的挂载视图，确认目标路径确由 OverlayFS 提供，并核对 lower、upper 及 upper 后端。若此前直接修改了底层分区，清理 upper 不能还原底层文件。
2. **确认恢复条件：**确保 lower 中存在期望版本，且设备支持对应的 verity 调试恢复流程。该流程可能清理其他调试覆盖，需先保留所需内容。
3. **恢复并验证：**按设备支持的流程启用 verity、按提示重启，再检查挂载视图和目标文件。应用也可能使用数据分区中的更新版本，需要核对包管理器实际使用的路径。
4. **删除边界：**不要把在合并视图中删除文件当成恢复 lower。删除可能产生 whiteout，继续隐藏下层同名文件。

依据：Android 13 AOSP 的 fs_mgr OverlayFS 与 verity 调试流程，具体结果取决于设备配置。

**Q10: [done] U 盘系统升级后为什么可能再次看到旧文件？**

升级可能更新系统镜像中的 lower，而独立的持久化 upper 未清理；如果之后再次挂载覆盖层，upper 的同路径旧文件可能遮蔽新 lower。U 盘只是升级包的载体，实际写入和擦除范围由升级方案决定。

这只是有条件的机制：必须证明 upper 中确有旧文件、它与当前目标路径对应且覆盖层生效，才能把旧文件来源归因于该路径。升级成功与合并路径显示旧内容可以同时成立。

**Q11: [done] 如何确认升级前后的 upper 是否是同一持久化对象？**

需要建立跨时间的设备和文件证据链，不能只比较 /mnt/scratch 路径或 dm 编号。记录每次启动的 boot ID、slot、mountinfo、设备映射和动态分区信息，再比较 upper 文件清单与哈希；任一后端重建、路径变化或采集权限不足都可能改变判断。

**Q12: [learning] 为什么 A/B 切槽或系统镜像更新成功不能证明 OverlayFS upper 已清除，二者要分别验证？**

A/B 切槽与系统镜像升级更新的是底层只读分区（lower），而 OverlayFS 的可写上层（upper）存放在 `scratch` 等独立后端中，二者生命周期相互独立。升级或切槽本身不自动保证旧 upper 已被清理，若重启后旧 upper 仍被挂载，其中的同名文件会继续遮蔽新镜像中的文件。

1. **独立验证项：**升级前后应分别记录当前 slot、底层目标分区内容、`scratch` 后端设备、upper 中同名文件的哈希，以及目标进程的挂载视图。
2. **判断边界：**若 upper 中不存在同路径条目，仅看到 overlay 挂载不能证明旧文件遮蔽；若后端已重建或上层已清理，也不能默认旧文件仍存在。
