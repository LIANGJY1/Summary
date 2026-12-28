# 第 14 章　Permission

[上一章](01-应用沙箱.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-SELinux.md)

> 主线：应用权限的声明与授权、Framework 检查、AppOps、Linux UID/GID 和 SELinux 的协作边界。应用沙箱机制见 [应用沙箱](01-应用沙箱.md)，SELinux 策略见 [SELinux](03-SELinux.md)。

## 第1节　权限声明与保护级别

**Q1: [learning] 声明 Android 权限后，系统在哪些环节检查？**

清单中的 uses-permission 表示应用请求某项权限。系统先决定是否授予，受保护的服务在操作发生时再核验调用者。

1. 安装或运行时，系统根据权限保护级别、应用身份和用户选择维护授权状态。
2. 服务入口按调用 UID 检查授权。需要包名或归属信息时，还要核对其与调用者的关系。
3. 某些操作还受 AppOps、前台状态或用户策略限制。因此已有授权的应用仍要处理实际操作失败。

**Q2: [learning] 哪些 Android 权限会改变进程的补充组？**

只有平台配置了权限到组的映射，授予该权限才可能通过这条路径改变进程的补充组。不能从权限名推断具体 GID。

例如，在 platform.xml 将 INTERNET 关联到 inet 组的系统上，权限管理服务计算应用所需的组列表，进程创建时再设置相应凭据。排查时需同时核对目标产品的映射和运行中进程的实际组列表，单看权限授权记录无法证明组已生效。

**Q3: [learning] 如何解读权限的 protectionLevel？**

先看基础级别确定默认授予方式，再看哪些标志增加授权途径或约束。组合值中的各项不一定要同时满足。

Android 13 中常见的基础级别如下。

- normal → 通常在安装时自动授予。
- dangerous → 目标 API 23 及以上的应用通常需要运行时授权。旧应用还涉及兼容处理。
- signature → 按请求方与权限定义方的签名关系判定。
- internal → 依赖特定标志提供的授权途径，不走常规签名匹配。

例如 signature|privileged 允许符合签名要求的应用按签名获权，也允许符合特权条件的应用走特权授权路径。旧的 signatureOrSystem 已废弃，对应这一组合。

其他标志的作用也不同。knownSigner 可引入声明方认可的签名者，role 可关联角色授权，appop 则提示实际使用还要核对对应操作的控制方式。

## 第2节　预装授权与用户状态

**Q4: [learning] 特权权限为何还要核对安装分区？**

Manifest 声明权限只表示应用请求它。由 Android 核心平台或 CarService 定义的权限走特权授权路径时，需按目标版本检查应用所在分区的允许清单。清单只作用于同一分区的应用。Android 还会依据 permission protectionLevel 检查签名等独立授权条件。

排查顺序是：

1. 查权限的保护级别，以及声明方是否为 Android 核心平台或 CarService。
2. 查应用实际安装分区和是否位于 priv-app 路径，再检查同分区 `/etc/permissions/` 中该包的授权或拒绝项。
3. 核对 Manifest 请求、构建打包结果和设备上的实际授权状态。源码树里的 XML 存在，不代表它已进入当前镜像。
4. 查看 PackageManager 启动日志与权限拒绝信息，区分安装期 allowlist 校验、运行时权限拒绝和服务启动异常。
5. 若应用在 vendor 分区，走该分区特权授权路径还需要权限带有 vendorPrivileged 标志。

升级后同包名权限变化时，先用 pm path 核对实际包路径，再查系统预装来源、对应分区允许清单和最终授予结果。更新包路径不能单独证明预装身份。

依据：AOSP Privileged permission allowlist。某车机项目的 SystemUI 增加车载权限后，曾因遗漏镜像侧配置出现开机异常。见 [SystemUI 权限配置复盘](../../../../project/yadi/git提交与缺陷分析/逐commit详析/SystemUI_VIR-190_补充权限名单，否则开机启动异常.md)。

**Q5: [learning] 预装默认应用为何首次使用就有运行时权限？**

系统可通过 DefaultPermissionGrantPolicy 为符合条件的预装处理程序预授完成默认职责所需的权限。预装身份本身不足以获得所有请求的权限。

1. 系统按用户解析默认处理程序，并结合分区中的 default-permissions 配置确定授予对象和权限范围。
2. GRANTED_BY_DEFAULT 表示默认授予。用户能否撤销还取决于 SYSTEM_FIXED、策略固定等标志。
3. 用户后来选择第三方应用承担默认职责时，还要核对角色授权及用户已有选择，不能仅检查预装配置。

**Q6: [learning] 运行时权限状态如何按用户保存？**

Android 13 按用户维护运行时权限状态。同一应用在两个用户下可以有不同的授权结果，查询时要同时指定应用和用户。

1. 内存中按用户和 appId 找到 UidPermissionState。每项权限既有授予结果，也有用户选择、策略固定等标志。
2. 持久化时，PackageManager 的 Settings 通过权限持久化接口按用户读写。读取不到新格式时还可尝试迁移旧版 runtime-permissions.xml，不能把旧路径当成唯一数据源。
3. 用 `adb shell dumpsys package <包名>` 查看目标包，在相应用户的 runtime permissions 中分别核对 granted 和 flags。前者表示当前授权，后者帮助判断授权来源和修改限制。

**Q7: [learning] 撤销运行时权限后为什么可能终止应用进程？**

撤销会改变应用之后可用的能力。终止旧进程可以清理已有会话，并让新进程按最新权限状态建立凭据。

1. Android 13 的默认撤销回调会通知权限变化，安排终止对应用户下该 UID 的进程。部分系统调用路径可明确跳过此次终止。
2. 若补充组发生变化，更新授权记录无法直接改写已有进程的组列表。系统还可因组变化终止进程，授予权限时也可能触发。
3. 应用回到前台时可能已经重建。应恢复必要的业务状态，并在使用受保护能力前重新检查权限。

## 第3节　操作限制与调用方核验

**Q8: [learning] 授予 CAMERA 后为何不能直接打开相机节点？**

CAMERA 授权应用通过相机接口请求拍摄。设备节点由相机服务链路中的可信组件访问，内核检查的是实际打开节点的进程。

1. 应用请求打开相机时，CameraService 等组件核对调用者权限及操作限制。
2. 底层组件打开节点时，文件权限检查它的 UID 和组，SELinux 再按进程域和节点类型检查访问。
3. 应用自行打开节点时，受检身份变成应用自身。获授 CAMERA 不会让普通应用继承相机服务的进程凭据。

**Q9: [learning] 权限已授予，AppOps 为什么仍会限制操作？**

权限记录应用是否获授能力，AppOps 可以按操作和当前 UID 状态进一步裁决。例如位置权限已经授予，操作仍可能仅在满足前台条件时允许。

- MODE_ALLOWED → 通过此次 AppOps 检查，其他权限条件仍需满足。
- MODE_IGNORED → 操作被忽略，服务可能返回空结果。
- MODE_ERRORED → 操作被拒，抛异常的接口可能报 SecurityException，非抛出版本可返回错误模式。
- MODE_DEFAULT → 由具体 API 按默认策略处理，可能回退到权限检查。
- MODE_FOREGROUND → 按 UID 状态和相关能力动态判定。查询原始配置和记录实际操作可能得到不同结果。

服务可用 noteOp 记录一次操作，用 startOp 和 finishOp 标记持续操作。单独检查权限无法替代这些操作检查。

**Q10: [learning] 普通应用如何申请并确认悬浮窗权限？**

面向 API 23 及以上的普通应用应通过系统设置申请显示在其他应用上层的能力，再用 Settings.canDrawOverlays 确认结果。SYSTEM_ALERT_WINDOW 属于特殊访问权限，调用运行时权限请求接口不会弹出对应授权框。

1. 在清单中声明 SYSTEM_ALERT_WINDOW，让系统识别应用对该能力的需求。
2. 需要显示悬浮窗且尚未获准时，用 Settings.ACTION_MANAGE_OVERLAY_PERMISSION 打开授权设置。不同系统版本可能进入应用列表或具体应用页面。
3. 返回应用后重新检查 canDrawOverlays。它会考虑对应的 AppOps 状态及适用的权限条件，单看页面返回或清单声明都无法确认用户已允许。

**Q11: [learning] Binder 服务怎样检查远端调用者的权限？**

在处理入站 Binder 事务时、清除调用身份或切换线程前检查调用者。异步任务执行时再读取 Binder 身份，可能只得到服务自己的 UID。

- checkCallingPermission → 检查远端调用者。没有远端调用上下文时返回拒绝，需要直接抛出异常可用 enforceCallingPermission。
- checkCallingOrSelfPermission → 没有远端调用者时检查自身。只适用于允许服务自身以本地身份调用的入口。
- checkPermission → 检查明确提供的 PID 和 UID，身份应来自可信的事务上下文。

Activity 和广播回调中无法用这些方法还原最初的启动者或发送者。需要限制外部访问时，应在组件入口设置相应权限。
