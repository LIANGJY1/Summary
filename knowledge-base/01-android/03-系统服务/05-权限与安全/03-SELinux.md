# 第 15 章　SELinux

[上一章](02-Permission.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-生物识别.md)

## 第1节　策略判定与约束

**Q1: [done] [tags:SELinux] Android SELinux 补足了哪些访问控制缺口？**

SELinux 是 Android 基于 Linux 安全模块（LSM）实现的强制访问控制机制。它按进程域和目标对象的安全标签约束访问，即使调用者是 root 也要接受策略检查。

1. **同一 UID 的进程**可以具有相同的文件属主权限。给它们划分不同的域，就能分别限制各自可访问的文件和设备。
2. **框架权限**通常在服务入口检查。直接打开设备节点不会经过该入口，内核仍可借助 SELinux 拒绝访问。

**Q2: [done] SELinux 如何判定一次访问能否放行？**

SELinux 根据源上下文、目标上下文、对象类和请求的权限查询策略。在强制模式下，缺少授权或不满足安全约束都会导致拒绝。

1. 确认标签。应用进程域和私有数据类型都可由 seapp_contexts 选定，安全上下文还可包含区分应用和用户的类别。
2. 检查类型授权。以读取文件为例，策略需要允许源域对目标文件类型执行 file 类的 read 操作。打开文件、遍历父目录还各有对应权限。
3. 检查约束。即使两个应用的数据文件类型相同，类别隔离仍可阻止跨应用读取。通过 SELinux 后，文件属主和权限位等自主访问控制条件也必须满足。

**Q3: [learning] Android 如何为不同对象选择 SELinux 标签？**

先确定谁创建或管理对象，再查相应的标签映射。映射决定用什么标签检查，访问权限由策略另行决定。

- 文件、设备节点 → file_contexts 按路径匹配，创建或重新标记时应用。
- proc、sysfs 等伪文件系统对象 → genfs_contexts 可按文件系统和路径指定标签。
- 应用进程与私有数据 → seapp_contexts 按应用身份选择域、数据类型和类别生成方式。
- 系统属性 → property_contexts 按属性名匹配。
- Binder 服务 → servicemanager 查 service_contexts，HIDL 服务由 hwservicemanager 查 hwservice_contexts。
- 初始安全标识 → initial_sid_contexts 为内核预定义的初始 SID 指定上下文。

**Q4: [learning] SELinux 判定时会逐次读取策略文件吗？**

运行时使用已装载的策略和缓存。服务名到类型的映射由用户态单独加载，两者的用途不同。

1. 构建期将 .te 规则展开并编译。Android 13 的 init 在启动早期检查预编译策略是否适用，必要时合并编译分区策略，再装入内核。
2. servicemanager 用 service_contexts 的标签查询句柄解析服务名，得到本次检查的目标上下文。
3. 访问向量缓存（AVC）保存权限判定。缓存未命中时再查询已装载的策略，无需重新解析 .te 文件。

**Q5: [learning] 如何判断一次 SELinux 拒绝是否实际拦截了访问？**

看这次检查的 permissive 字段，并结合全局模式和源域配置判断。全局处于强制模式时，调试策略仍可能将单个域设为宽容。

- permissive=0 → 本次策略拒绝已执行。
- permissive=1 → 本次检查记录拒绝但允许继续，其他检查仍可能使操作失败。

用 `adb shell getenforce` 查询设备全局模式。Disabled 表示 SELinux 未启用，无法据此验证策略。发布验证应在强制模式且目标域未放宽的条件下进行。

**Q6: [learning] neverallow 与运行时拒绝有何关系？**

neverallow 是构建期断言。若授权与断言冲突，策略构建失败。运行时按已加载的策略判定访问，日志中的 denied 不能证明存在对应的 neverallow。

例如平台禁止向默认服务类型 default_android_service 授予注册权限。服务名落入该兜底类型时，应为服务定义专用类型并补全名称映射。针对 add 的断言本身不能推出 find 也被禁止。

## 第2节　服务域与标签

**Q7: [done] 应用遇到 SELinux 拒绝时能做什么？**

应用可以核对实际进程域、确认被拒操作并改用受支持的接口。应用无法在清单中自行指定域或授予 SELinux 权限。

1. 用 `adb shell ps -AZ` 列出进程和安全上下文，对照拒绝日志中的源域。普通应用常在 untrusted_app 域族中，预装应用也不能仅凭安装位置认定为 platform_app 或 system_app。
2. 若实际域与预期不同，核对设备 seapp_contexts 的匹配条件，包括 UID、签名关联的 seinfo、包名、特权应用标志和目标 API 级别。
3. 若域正确，跨应用共享文件可通过 ContentProvider 授予指定 URI 的访问权。需要设备能力时，使用已有系统接口，缺少接口再由平台评估受控服务。

**Q8: [learning] init 启动的原生服务如何进入独立域？**

为可执行文件设置专属类型，并声明从 init 执行该类型时发生的域转换。只在 rc 中指定 Linux 用户，无法建立这条转换关系。

1. 在服务所属分区声明进程域和可执行文件类型，用 file_contexts 匹配实际安装路径。
2. 对符合约定命名的服务使用 init_daemon_domain 宏建立转换。宏参数是服务域，配套执行类型以该域名加 _exec 命名。
3. 核对文件标签和启动后的进程域，再按服务职责授权。若服务仍运行在错误的域，先排查路径、标签和转换条件。

**Q9: [learning] SELinux 规则应放在哪个分区？**

按组件归属和跨分区依赖选择策略目录。平台向厂商公开的类型和属性承担兼容性约束，平台内部实现应留在私有策略中。

1. 平台自用的域和授权写入 system/sepolicy/private。需要向 vendor 暴露的策略接口才放入 public。
2. 设备特有的 HAL、守护进程和节点规则放在设备侧策略目录，由 BOARD_VENDOR_SEPOLICY_DIRS 纳入 vendor 构建。引用平台符号时使用公开接口。
3. system_ext 和 product 中的组件使用各自分区的策略目录，并区分对外接口和内部实现。

**Q10: [learning] 设备节点标签与 file_contexts 不一致时查什么？**

先核对目标节点的实际标签，再查设备生成的路径映射和创建时机。修改路径规则不会自动重写已存在对象的标签。

1. 用 `adb shell ls -lZ /dev/ttyS0` 查看节点权限、属主和上下文，确认检查的是实际节点而非符号链接。
2. 核对完整路径、正则表达式、文件种类和最终匹配的条目。没有命中专用规则时，节点可能沿用通用类型或创建时的默认标签，未必是 unlabeled。
3. 确认创建节点的组件使用了新映射，在节点重新创建或按正确映射重新标记后复查。避免向通用 device 类型扩大授权。

## 第3节　属性、服务与硬件访问

**Q11: [learning] 新增系统属性需要哪些 SELinux 配置？**

属性类型决定授权范围，property_contexts 将属性名关联到类型，读写域规则决定谁能访问。

1. 根据归属和可见性声明类型。例如 vendor 内部属性可用 vendor_internal_prop，参数是新属性的类型名。
2. 将符合分区命名空间的属性名映射到该类型。单个属性用 exact 匹配，共用同一策略的一组属性才用 prefix，并按实际数据声明值类型。
3. 只读域用 get_prop，写入域用 set_prop，参数依次为调用域和属性类型。Android 13 的 set_prop 已包含读取权限。

**Q12: [learning] AIDL 与 HIDL 服务如何匹配 SELinux 类型？**

先确认注册使用的服务管理器，再按其查找键检查映射。可执行文件的标签不能替代服务名的标签。

1. servicemanager 使用 service_contexts。普通 Binder 服务按注册名匹配，AIDL HAL 通常用完整接口名加实例名，例如 android.hardware.foo.IFoo/default。
2. hwservicemanager 使用 hwservice_contexts。HIDL 服务按包名和接口名匹配，例如 android.hardware.foo::IFoo，通常不带版本号和实例名。
3. 确认类型后分别检查服务端的 add 与客户端的 find。两种管理器对应的对象类分别为 service_manager 和 hwservice_manager。

**Q13: [learning] 普通应用不能直读驱动节点时如何提供设备能力？**

把设备访问放在专用 HAL 或守护进程中，只向应用暴露受控操作。这样可把设备权限和调用者权限分开管理。

1. 为节点设置专属类型，只给负责驱动交互的域授予必要操作。
2. 系统服务对调用者身份、权限和参数进行检查，再委托底层组件执行。
3. 例如应用需要读取车速时，返回获准访问的车速值。直接交出设备文件描述符会使后续操作脱离服务逐次检查。

**Q14: [learning] HAL 执行外部程序为何触发 execute_no_trans 断言？**

execute_no_trans 允许新程序继续使用原 HAL 域的权限。若平台禁止该域以原身份执行目标文件，增加这项授权就会与 neverallow 冲突。

优先用受限接口完成操作。确需独立程序时，给专用可执行文件设置明确类型，设计到受限目标域的转换，并核对新域必需的资源。让通用 shell 继承 HAL 权限会扩大可执行操作的范围。

## 第4节　拒绝记录与设备操作

**Q15: [learning] 怎样区分内核与用户态的 AVC 拒绝？**

优先看对象类和操作，它们表明哪一层在检查。日志出现在哪个缓冲区只能作为辅助线索。

- chr_file 的 open、file 的 read、binder 的 call → 内核安全钩子执行检查。
- service_manager 的 find 或 add → servicemanager 通过 libselinux 检查服务名的访问权限。
- property_service 的 set → init 的属性服务检查属性写入权限。

同一次业务调用可能依次触发多层检查，查到服务后仍可能在 Binder 调用阶段被拒。

**Q16: [done] servicemanager 的 AVC 日志各字段由谁生成？**

servicemanager 的审计回调提供调用者和服务名，libselinux 生成权限、上下文和判定结果。定位调用者应看消息体中的 pid，日志行首的进程信息可能属于写日志的一方。

以一条简化的服务查询记录为例。

```text
avc: denied { find } for pid=7283 uid=10093 name=audio scontext=u:r:demo_app:s0 tcontext=u:object_r:audio_service:s0 tclass=service_manager permissive=0
```

1. servicemanager 从 Binder 调用取得进程号 7283 和用户标识 10093，查询的服务名是 audio。
2. libselinux 的 avc_audit 输出被拒的 find 权限。scontext 中的 demo_app 是调用方域，tcontext 中的 audio_service 是服务名映射的类型，tclass 表明检查的是服务注册表。
3. permissive=0 表示此次拒绝实际生效。若为 1，该次检查记录了策略拒绝，但未拦截操作。

这些字段说明哪次访问被拒，是否应该授权还取决于调用方职责。

**Q17: [learning] 怎样采集一次访问失败对应的 AVC 记录？**

记录复现时间、调用进程和目标对象，再从同一时间窗内筛选拒绝。仅按进程名搜索容易漏掉其他进程代为记录的日志。

1. `adb logcat -b all | grep -i avc` 从可读的全部日志缓冲区筛选 AVC，忽略大小写。
2. `adb shell dmesg | grep -i avc` 在有权读取内核日志的设备上核对内核审计记录。
3. 对照源域、目标类型、对象类和权限，确认记录对应失败操作。宽容模式下的记录不能单独证明该操作被拦截。

**Q18: [learning] 为什么 SELinux 拒绝可能没有 AVC 日志？**

dontaudit 可以抑制指定拒绝的审计记录，访问仍会被拒。日志缺失也可能来自采集范围、限流或缓冲区覆盖。

1. 先确认操作确实到达相应的检查点。若文件权限已提前拒绝访问，可能根本没有对应的 SELinux 判定。
2. 核对复现时间、日志读取权限和可见缓冲区，再查已加载策略中匹配源域、目标类型、对象类和权限的 dontaudit 规则。
3. 命中规则时，对应拒绝权限的审计位会被清除。若仍有其他需要审计的拒绝权限，同次操作仍可能留下记录。

**Q19: [learning] 打开 /dev/ttyS0 返回 EACCES，怎样定位原因？**

EACCES 只能说明访问被拒。先核对进程实际凭据和文件权限，再核对本次打开操作对应的 SELinux 判定。

1. 检查父目录的搜索权限、节点属主和组、进程附加组以及打开模式。只读权限无法满足读写方式打开的要求。
2. 若同一进程对该节点类型出现 chr_file 的 open 拒绝，且 permissive=0，可确认这一步受到 SELinux 拦截。
3. 若日志只有 ioctl 拒绝，说明对应操作已经拿到文件描述符。应核对失败的系统调用，避免把后续控制命令失败归到打开阶段。

**Q20: [learning] 已有 ioctl 权限为何仍会拒绝特定命令？**

当源域、目标类型和对象类组合受 ioctl 扩展权限约束时，普通 ioctl 权限只满足基本检查，命令号还必须落在 allowxperm 许可范围内。

先从拒绝记录的 ioctlcmd 取得命令号，再对照驱动接口和生效策略检查许可范围。若该组合没有启用扩展限制，应检查普通权限和实际对象类型，不能把所有 ioctl 拒绝都归因于缺少命令白名单。

## 第5节　音频服务访问实例

**Q21: [learning] AVC 中的 audio_service 指向哪个对象？**

当对象类为 service_manager 时，audio_service 是服务名 audio 对应的 SELinux 类型。它标识服务注册表中的访问目标，无法据此推断服务端进程域。

- audio → Android 13 的 AudioService 运行在 system_server 中，服务名映射到 audio_service。
- media.audio_flinger → AudioFlinger 运行在 audioserver 中，服务名映射到 audioserver_service。

查询服务检查的是服务类型上的 find 权限。拿到句柄再发起 Binder 调用时，内核还会检查调用方与实际服务端进程之间的通信权限。

**Q22: [learning] servicemanager 何时检查 audio 的 find 权限？**

Android 13 的查询到达 servicemanager 后，tryGetService 先查注册表，再调用 canFind 检查调用者对服务名的查找权限。找到 Binder 也可能因检查失败而返回空值。

1. 已注册服务若禁止隔离进程访问，隔离调用者可能在 canFind 之前就被拒绝。
2. 即使未找到服务，也要通过 canFind 才可能进入按需启动分支。因此 find 拒绝不能证明服务已注册。
3. 客户端直接复用已缓存的句柄时，不会为这次复用再次发起服务查询。

对照先查服务再调用与直接收到已有句柄两条路径。后者可能没有本次名称查找，仍需检查 Binder 调用和服务方法内鉴权。

**Q23: [learning] Android 13 普通应用为什么能查找 audio 服务？**

AOSP 通过源域和目标类型的属性集合批量授予 find 权限。判断某个应用是否被覆盖，要同时核对两端的集合成员关系。

1. 普通应用域通过 untrusted_app_domain 宏加入 untrusted_app_all。
2. public/service.te 将 audio_service 标为 app_api_service。
3. private/untrusted_app_all.te 允许前一集合对后一集合执行 service_manager 的 find。

厂商自定义域可能不属于该源集合。应按域的实际职责检查授权，直接加入整个集合会同时改变其他服务的可见性。

**Q24: [learning] 查询 audio 被拒为何可能导致 AudioManager 空指针异常？**

Android 13 中，若查询返回空 Binder，IAudioService.Stub.asInterface 也返回 null。调用方未判空就调用接口方法，才会触发空指针异常。

AudioManager.getService 只在 sService 非空时直接复用。空结果不会阻止下次查询，但只要同一域的 find 仍被拒，重试仍可能失败。服务尚未注册也可能返回空值，归因需要对应的 AVC 记录。

**Q25: [learning] 如何确认多个车机应用崩溃源于同一处服务查询拒绝？**

把每次崩溃的调用栈、进程身份和服务查询拒绝按时间对齐，再用其他域的调用结果作对照。仅有相邻时间的拒绝日志不足以证明因果。

1. 某车机上，多个应用重启后点击即崩溃。先从异常栈确认它们都在使用空的音频服务接口。
2. 同期其他域的应用能查询 audio，说明该服务可用。仅看到 audioserver 存活无法证明这一点。
3. 现场 10 次崩溃前均有对应进程的 audio 查找拒绝，源域相同。核对该域的策略后，确认缺少预期的 find 授权。
4. 修正策略后在强制模式下重放相同操作，查询成功，拒绝和崩溃同时消失。

**Q26: [learning] 如何验证 service_manager 的 find 授权范围？**

同时验证预期调用者能查到目标服务、无关调用者仍受限。只看原有拒绝日志消失，无法排除查找路径未执行或授权过宽。

1. 核对服务名实际映射的类型，确认是否还有其他服务共用此类型。同一条类型授权可能覆盖多个名称。
2. 在编译策略中检查直接授权和属性集合引入的授权，确认源域范围，并区分查找权限 find 和注册权限 add。
3. 在强制模式下让新进程实际发起查询，用授权域和未授权域分别验证。另行验证服务方法对调用者的权限检查。

## 第6节　编译与生效验证

**Q27: [learning] 如何编译并验证 Android SELinux 策略变更？**

先为目标产品构建策略，检查合并结果，再用匹配的设备镜像验证原场景。构建通过只说明满足静态约束。

1. 在已选择产品的 AOSP 构建环境执行 `m selinux_policy`，构建该分支的策略目标并检查断言错误。
2. 核对生成的分区策略、标签映射和最终授权范围。audit2allow 根据日志生成的候选规则无法判断业务需求，也无法识别对象被误标的情况。
3. 部署包含相关变更的配套镜像并重启。确认进程域和对象标签符合预期，再分别验证允许与拒绝场景。

**Q28: [learning] vendor 策略已修改，为什么设备仍按旧规则运行？**

沿构建输入、分区产物和运行时策略逐层比对，找出新规则在哪一层丢失。

1. 核对当前产品是否实际引入对应策略目录，条件宏是否排除了当前构建变体。
2. 检查 vendor 生成的 CIL 和合并后的策略。若前者已有规则，检查分区接口映射和合并结果。
3. 核对设备启动槽位与镜像版本，并在有权限时比对内核已加载的策略。规则已存在时，重新核对运行时标签、对象类和具体权限。
