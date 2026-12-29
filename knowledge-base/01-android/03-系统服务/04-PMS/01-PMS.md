# 第 12 章　PMS

[上一章](../03-ATMS/02-Task复用.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../05-权限与安全/01-应用沙箱.md)

## 第1节　软件包身份与查询

**Q1: [learning] PMS 的包信息、APK manifest 和磁盘缓存是什么关系？**

APK 的 manifest 是包内声明。PMS 通过扫描、解析和安装维护当前包与组件状态，并使用持久化记录和缓存支持恢复与处理。三者是不同观察对象，不能假定某个缓存文件就是完整 manifest 的唯一副本。

例如，dumpsys package 可显示 PMS 当时提供的包信息，pm path 可显示包路径，但都不能单独证明该路径在另一个时间或挂载命名空间里仍解析到相同字节。需要同时记录时间、进程视图、路径文件哈希和相关 split。

**Q2: [learning] PMS Computer 快照如何减少查询锁竞争？**

Package Manager 的 Computer 快照减少只读查询对主状态锁的依赖，但不等于无锁。Android 13 PMS 的锁职责和查询路径如下：

1. `mLock`：保护内存中的包状态，持锁时间应尽量短。
2. `mInstallLock`：保护对 installd 的访问。按该分支约束，不应持有 `mLock` 时再获取它。
3. `mSnapshotLock`：用于构造快照。
4. **查询快照**：`snapshotComputer()` 比较数据版本，版本一致时返回缓存快照，快照落后时才在相应锁保护下重建。写路径持有 `mLock` 时可能返回基于当前可变数据的实时查询视图。
5. **结果构造**：`getPackageInfo()` 还需按调用方可见性、用户状态和查询 flags 过滤并构造结果。

**Q3: [learning] 系统已安装应用，为什么副驾用户查不到目标 Activity？**

设备上存在安装包，不保证目标用户已经安装并启用该组件，也不保证查询方能看见它。先固定用户、调用方和查询标志，再比较查询结果。

1. **用户状态**：核对目标用户下包的安装、隐藏、启用状态及组件覆盖设置。系统用户的查询结果不能代替副驾用户。
2. **调用方可见性**：让实际调用应用查询同一 ComponentName。若只有调试工具能查到，检查包可见性声明和调用身份。
3. **请求匹配**：显式查询能找到组件，隐式解析失败时再核对 Intent 的动作、类别和数据。解析成功后仍须满足启动时的导出和权限检查。

Android 13 从 ComputerEngine.getActivityInfoInternalBody 跟踪用户状态和 shouldFilterApplication 过滤。

**Q4: [learning] 怎样读取 Android 13 二进制 packages.xml？**

PMS 可使用 ABX（Android Binary XML）格式保存包状态，文件以 41 42 58 00 开头。文本编辑器直接打开时会出现控制字符。标签或属性名称仍可能以可读字节串存在。

在有权访问该文件的 AAOS 调试设备上使用系统提供的 abx2xml 转换，再读取文本，例如：

```sh
adb shell abx2xml /data/system/packages.xml /data/local/tmp/packages.xml
adb pull /data/local/tmp/packages.xml
```

第一条命令将原始二进制文件解码到临时路径，第二条将转换结果复制到本机。源文件保持不变，采集完毕应清理临时副本。Android 13 的 Settings.writeLPr 根据 Xml.resolveSerializer 选择序列化方式，是否采用 ABX 取决于系统配置。

## 第2节　安装与签名校验

**Q5: [learning] 应用商店如何把 AAB 转成设备可安装的 APK？**

AAB（Android App Bundle）是发布格式，不是设备直接安装的 APK。商店或 bundletool 按设备 ABI、屏幕密度、语言和功能模块生成适用的 APK 集合，再交给设备端 PackageInstaller。

完整安装会话要满足 APK 集合的一致性条件：

1. 包含一个 base APK，split APK 名称唯一。
2. base 与所有 split 的包名、versionCode 和签名证书一致。
3. 必需 split 不得缺失，也不能混入其他版本或不同签名的 APK。否则会在验证或协调阶段失败。

下载与安装会话的职责不同。商店下载器负责网络下载、断点续传与重试。`openWrite(name, offsetBytes, lengthBytes)` 把已经取得的字节写入会话暂存区，不负责网络请求。`name` 是会话内唯一的 APK 名称，`offsetBytes` 为写入起点（0 表示从头写，可用现有长度续传），`lengthBytes` 是文件总长度并用于预分配空间。长度未知时传 `-1`。弱网失败应先查下载器，写完后 `commit()` 失败则进入 PackageInstaller 与 Package Manager 的诊断范围。

**Q6: [learning] PMS 安装事务的四个阶段各负责什么？**

Android 13 的 `InstallPackageHelper.installPackagesTraced()` 将包事务组织为 Prepare、Scan、Reconcile、Commit 四阶段：

1. **Prepare**：准备安装参数和包解析结果，检查替换条件、ABI 及相关约束。
2. **Scan**：解析待安装包并生成扫描结果。
3. **Reconcile**：让多个扫描结果与现有包、共享用户和签名规则保持一致。
4. **Commit**：在锁保护下修改包状态。

调用 PackageInstaller.Session 的 `commit()` 不会同步完成这四阶段。会话先 seal 并持久化封存状态，系统完成流式校验后发送 `MSG_INSTALL` 进入 `handleInstall`，再执行包事务并通过 `IntentSender` 回调最终结果。因此 `commit()` 正常返回只说明请求已提交处理，不代表安装成功或应用首帧可用。

安装事务之后还有代码路径切换、应用数据准备和 dexopt。路径切换必须先于 dexopt，因为 OAT/VDEX 产物关联最终代码路径。

**Q7: [learning] Android 13 的安装 dexopt 由谁执行？**

Package Manager 负责编排安装编译，installd 负责调用 dex2oat 生成编译产物。

Android 13 的主链为 DexOptHelper → PackageDexOptimizer → Installer（Binder）→ installd → dex2oat。编译过滤器受安装原因、系统配置及 Profile 可用性影响。AOT 编译失败通常不会使 APK 安装失败，应用仍可借助解释执行和 JIT 运行。

Android 14 起安装 dexopt 由 ART Service 调度，应改查 ArtManagerLocal 与 artd。

**Q8: [learning] APK v4 签名如何支持 IncFS 增量安装？**

Android 11 引入 APK Signature Scheme v4，将流式校验所需信息保存为独立的 .idsig 文件，并与 APK 的 v2 或 v3 签名配合。

IncFS 在 APK 尚未完整到达时允许读取已提供的块，缺块时等待 DataLoader 提供数据，并利用 Merkle 树校验数据完整性。安装和启动因而可在满足所需数据及验证条件后提前推进。

增量安装卡顿时分别观察缺块等待、加载器供数及签名校验结果。

**Q9: [learning] Staged install 与普通安装都是事务，为何还需跨重启的分阶段会话？**

普通安装的事务保护 Package Manager 状态提交。分阶段安装则为 APEX 与 APK 等更新提供跨重启激活协议，让新状态在一次重启过程中协调生效。Android 13 的流程如下：

1. PackageSessionVerifier 完成重启前验证。
2. `setSessionReady()` 先把 ready 状态持久化。
3. `markStagedSessionReady()` 再通知 apexd。
4. 重启后 apexd 激活 APEX，StagingManager 恢复会话并安装 APK。

先持久化、后通知可避免“APEX 已激活而框架不知情”：若两步之间重启，apexd 尚未收到 ready 通知，不会激活该会话，系统可以把它判为失败。

`setStaged()` 自 Android 10 提供，是要求 `INSTALL_PACKAGES` 的 SystemApi。普通应用声明 `REQUEST_INSTALL_PACKAGES` 仍不能创建 staged session。ready、applied、failed 状态持久化在 `/data/system/install_sessions.xml`，重启后不依赖调用方重新提交。

**Q10: [learning] PMS 重新收集证书能证明签名有误吗？**

不能。该日志表明包扫描进入证书收集路径，而不是直接给出签名验证失败的结论。

Android 13 的扫描逻辑在已有包设置、未强制收集、路径和修改时间匹配等条件满足时可以复用已有签名信息。条件不满足时重新收集。应结合前后包路径、时间戳、完整扫描日志和签名验证结果判断，不能只凭这一行推断具体触发条件、覆盖层来源或崩溃原因。

依据：Android 13 ScanPackageUtils.collectCertificatesLI。

## 第3节　组件与版本核对

**Q11: [learning] 应用版本名相同或不同，能否证明两份 APK 内容相同或不同？**

不能。版本名是应用提供的展示性标识，不是文件内容摘要。不同 APK 可使用相同版本名，而同一文件也可被不同路径引用。

先确认日志的进程、时间及版本值来自 PMS、编译常量、资源还是其他配置，再对对应时刻获取的 APK 计算哈希并检查签名、manifest 和 DEX。不同启动或不同进程输出不能未经时序核对就拼成一次包变化。

**Q12: [learning] APK 的组件声明和可执行类为什么要分别检查？**

编译后的 manifest 声明组件及其类名，DEX 保存类定义和字节码。声明一个 Provider 不保证对应类实际存在于运行时可访问的代码中。APK 通常还包含资源、可能的原生库和签名相关数据。

排查时先解析 manifest 中的完整组件名，再检查所有相关 APK 和 split 的各个 DEX 是否定义该类，最后核对实际类加载路径及依赖。文件中能搜索到类名字符串，只能说明字符串出现过，不能证明存在可加载的类定义。

**Q13: [learning] ContentProvider 类找不到为什么可能让应用启动时崩溃？**

应用进程绑定时，框架可能安装该进程需要的 Provider。若实例化时类加载器找不到声明的类，异常会发生在应用启动早期，进程可能因此退出。

Android 13 中，ActivityThread 在绑定应用时调用 installContentProviders，安装时通过 AppComponentFactory 实例化 Provider，默认工厂使用给定类加载器加载组件类。日志中的 ClassNotFoundException 证明当次加载器未找到指定类，不能单独证明 APK 来自某个覆盖层或 ART 使用了旧产物。应检查 PMS 组件信息、完整异常、APK 和 split 的实际类定义及加载上下文。

依据：Android 13 ActivityThread 和 AppComponentFactory 的组件实例化路径。

## 第4节　应用归档与恢复

**Q14: [learning] Android 13 为何拒绝更新 persistent 应用？**

本地 Android 13 Package Manager 对已安装的 persistent 应用有显式更新检查。普通非 staged 安装命中该条件时会返回 INSTALL_FAILED_INVALID_APK，不能只把失败归因于签名。

1. **检查条件**：InstallPackageHelper 检查旧包是否为 persistent，以及安装标志是否缺少 INSTALL_STAGED。两者同时成立时抛出安装失败。
2. **独立检查**：签名兼容性等检查也可能导致安装失败。应先读取实际安装返回码和日志，再判断命中哪项条件。
3. **适用边界**：代码中 staged 标志不满足该项拒绝条件，不代表 staged 安装一定成功，也不代表任意应用可采用该方式。系统分区更新方式依设备构建和部署流程而定。

先保留安装器原始失败码，再核对旧包持久化标志与实际安装路径。签名匹配只能排除部分原因，不能代替更新策略检查。

依据：Android 13 的 InstallPackageHelper 旧包更新检查与 PackageManagerServiceUtils 签名校验。

**Q15: [learning] 应用归档和“卸载但保留数据”差别在哪？**

Android 13 不能调用平台级应用归档 API。Android 15 起，持有 `REQUEST_DELETE_PACKAGES` 权限的应用可通过 `PackageInstaller.requestArchive()` 请求归档：系统移除 APK 和缓存、保留用户数据，并通过 LauncherApps 将归档应用作为可展示条目返回。用户请求恢复时由负责安装器重新安装，可用 `ACTION_PACKAGE_ADDED` 观察安装完成。

Android 13 源码中没有 `DELETE_ARCHIVE`、`requestArchive()` 或 PackageArchiver。该版本的 `DELETE_KEEP_DATA`（例如 `adb uninstall -k`）只表示卸载时保留数据，不提供归档入口、合成桌面条目或标准恢复契约。恢复要重新完整安装应用。归档也不是压缩或 lmkd 内存回收，而是由 Package Manager 发起、保留用户数据的可恢复包删除流程，通常会终止目标进程。

**Q16: [learning] 为什么单用户归档可能只回收缓存？**

归档状态（`installed=false` 与归档元数据）按用户保存，APK 和原生库则放在多个用户共用的包级代码目录。空间回收取决于该包是否仍被其他用户安装：

1. 如果其他用户仍安装该包，PMS 必须保留共享 APK 和原生库，归档一个用户通常只能回收其缓存和 code cache。
2. 如果该用户是唯一仍安装该包的用户，并且 PMS 的缓存策略未保留代码目录，删除流程才可能回收共享 APK 与原生库。
3. 因此不能按 APK 文件大小估算单用户归档的确定收益。稳定收益通常来自该用户的 cache 与 code cache。

**Q17: [learning] Launcher 点击归档应用后如何触发恢复？**

点击已归档应用图标仍会进入 `startActivity()` 流程。Android 17 的恢复链按以下步骤运行：

1. ActivityStarter 在 `START_CLASS_NOT_FOUND` 分支确认目标包处于归档状态、Intent 含显式 component，且 component 与 ArchiveState 保存的原始入口匹配。满足条件后转入恢复请求，本次启动以 `START_ABORTED` 结束。
2. Framework 根据 InstallSource 选择负责恢复的安装器：优先使用 update owner。没有 update owner 时使用 installer package。
3. 系统为恢复安装器创建草稿安装会话，并向其显式发送 `ACTION_UNARCHIVE_PACKAGE` 广播。
4. 安装器确认账号、网络和空间条件后，经标准 PackageInstaller 会话重新获取并安装 APK。
5. 安装成功后系统清除 ArchiveState 并发送 `ACTION_PACKAGE_ADDED`。`UNARCHIVAL_OK` 只表示安装器接受请求、恢复可以开始，不表示 APK 已装好。应检查安装会话状态或后续广播确认完成。

系统在归档时保存原入口与图标，使 Launcher 能展示恢复入口。

## 第5节　系统应用更新故障

**Q18: [learning] 排查系统应用升级异常时，为什么要记录包路径所在的挂载命名空间和时间？**

路径是进程在特定挂载命名空间和时刻解析文件的名称。同一个路径字符串在不同启动、进程或挂载状态下可能指向不同对象。已经打开的文件描述符还可能继续引用原对象。

因此应同时记录进程和启动标识、相关进程的 mountinfo、PMS 报告的 codePath、实际文件哈希及采集时间。普通 adb pull 读取的是 adb 进程所见视图，不能直接当作被覆盖的底层镜像。读取失败也可能由权限或 SELinux 限制造成，不能直接等同文件不存在。

**Q19: [learning] 覆盖层出现后如何确认 APK 类加载异常的根因？**

要证明覆盖层引发异常，必须确认实际加载的 APK 与此前扫描的组件声明不一致，或证明覆盖后的 APK 本身缺少所需类。

1. 保全故障当时的 PMS 组件声明及安装路径，并核对相关进程的挂载视图。
2. 对合并路径中的 APK 和所有 split 检查 manifest、DEX 类定义及文件哈希。
3. 对齐包扫描、挂载变化与进程启动的时间，确认声明和实际加载是否对应同一版本。
4. 若两者一致，继续检查包内缺类、split 依赖以及 ClassLoader 的选择。

**Q20: [learning] 恢复出厂后应用正常，怎样判断是否与包状态有关？**

先核对故障用户在恢复前后实际使用的包。恢复出厂可能同时改变应用数据、更新包和用户级启用状态，单凭现象消失无法认定包管理服务（PMS）有误。

1. **包版本**：对照系统预置包与更新包的生效路径、版本号、签名和文件哈希，确认运行的代码是否改变。
2. **用户状态**：在同一用户下核对安装状态、应用及组件的启用设置。其他用户能启动，不代表故障用户也能解析该组件。
3. **验证**：在可复现的测试环境中保持包文件和应用数据不变，只恢复可疑的组件设置，观察解析结果和启动行为能否一起复现。

缺少恢复前的记录时，不能从当前包状态倒推故障原因。涉及分区覆盖的证据见[升级故障](../../02-构建与启动/05-OTA/07-升级故障.md)。
