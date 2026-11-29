# 第 12 章 init 第二阶段：属性、SELinux 与触发链

> **本章回答**：system 挂好之后，init 怎样加载安全策略、初始化属性、读入 rc 文件，把成百上千个启动动作排成一条触发链？
>
> **需要的基础**：读过第 4 章（进程、service/on、fork+exec）、第 11 章（第一阶段切换）。不需要读过 SELinux 或 init 源码。
>
> **怎么读**：12.1–12.6 是主线，不碰源码，建议按顺序读完；12.9 起是“深入”，首读可以跳过。

第 11 章结尾，第一阶段 init 执行了 `/system/bin/init selinux_setup`。PID 还是 1，但程序换成了功能完整的第二阶段二进制。此刻 system 已可读，但系统尚不具备运行服务的条件：

- 安全策略没加载——SELinux 还没生效，谁也不能放心地启动服务。
- 属性没初始化——`getprop` 读到的那些键值对还不存在。
- rc 文件尚未读取——第 4 章讲的 service 和 on 动作还都停留在 rc 文件中，尚未执行。

这一章走完这三件事，以及把它们串起来的触发链。数据分区 `/data` 的挂载与加密是触发链后段的事，留给第 13 章。

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`。

## 12.1 SELinux 阶段：先立规矩

**SELinux**（Security-Enhanced Linux）是内核的强制访问控制机制。应用开发者熟悉的权限模型是“这个应用有没有申请某权限”；SELinux 更底层：**每个进程有一个域（domain），每个文件有一个标签（label），策略规定哪个域能对哪个标签做什么操作**——即使进程是 root，策略不允许也做不了。

Android 从 5.0 起全面启用 enforcing 模式：违规操作直接被内核拒绝。车机上排查“root 了还是访问不了某节点”这类问题，多半就是 SELinux 域与标签不匹配。

SELinux 阶段的工作按顺序是：

1. 补挂第一阶段没挂的系统分区（某些配置下 system_ext、product 等推迟到这里）。
2. 把策略读进内存——包括 APEX 提供的策略片段。若正在进行 Virtual A/B 更新（第 9 章），策略文件在快照上，读取依赖 snapuserd；init 有一套专门的五步流程，在加载窗口内替换 snapuserd，避免旧进程在新策略下触发审计。
3. 把策略二进制加载进内核。
4. 对关键路径（`/dev/selinux`、`/system/bin/init`）恢复标签。这一步必须在 enforcing 之前：标签转换所需的权限不应在策略生效后授予任何进程。
5. 设置 enforcing 模式。
6. 再次 execv：`/system/bin/init second_stage`。

最后一步有个精妙之处：这次 execv 不只是换参数。**已加载的策略规定了域转换规则**——init 进程从临时的 `kernel` 域转换到正式的 `init` 域，就发生在这次执行切换时。先加载策略、再借 execv 完成域转换，顺序不能反。

各步实现、snapuserd 协调五步与域转换细节在 12.9 节深入。

## 12.2 属性：系统的全局键值对

应用开发者都用过 `adb shell getprop`。属性（property）就是系统范围的全局键值对：`ro.build.version.sdk`、`persist.sys.timezone`、`sys.boot_completed`……构建信息、设备配置、运行状态都放在这里。

第二阶段 init 的属性初始化分两步：

1. **加载各分区的属性文件。** 每个分区带自己的 `build.prop` 等文件，按固定顺序加载：第二阶段暂存区、system、system_ext、system_dlkm、vendor、vendor_dlkm、odm_dlkm、odm、product——**分区越贴近具体产品越靠后加载，后加载的覆盖先加载的同名键**。所以 product 可以覆盖 system 的默认值，这是“同一套系统、不同设备差异化”的机制之一。第 5 章构建期见过这些文件怎样进分区。
2. **加载持久属性。** `/data/property/` 下的持久属性（`persist.` 前缀）此时还读不到——`/data` 没挂。它们在第 13 章数据就绪后补加载。

`ro.` 前缀的属性只读：一旦设置就不能再改（重启前）。这个约束由属性服务 enforcing，不是靠自觉。

属性文件的加载顺序与覆盖规则在 12.10 节深入。

## 12.3 属性服务：setprop 为什么经过 init

属性不是普通文件，不能谁想写就写。init 内置一个**属性服务**：

- 所有进程共享一块只读的属性内存区域，读属性直接读内存，快。
- **写属性必须走 init**：`setprop` 命令（以及代码里的 `SystemProperties.set`）通过 socket 把请求发给 init，init 检查权限（SELinux 域 + 属性名的访问规则）后才写入。
- 写入成功后，init 检查有没有匹配的**属性触发器**——rc 文件里的 `on property:某键=某值` 动作会被排入执行队列。

这就是“改一个属性就能启动一个服务”的机制。第 13 章会看到实例：加密状态属性一变，`nonencrypted` 等触发器就把后续启动动作排进队列。

属性服务的 socket 协议与权限检查在 12.10 节深入。

## 12.4 rc 加载与触发链

第 4 章讲过 rc 文件的两种内容：`service` 定义一个受监管进程，`on` 定义一批动作。第二阶段 init 现在加载它们：

- **加载顺序**：先 `/system/etc/init/` 等目录下的 rc，按分区与 import 链展开。APEX 里的 rc 要等 APEX 激活后才读（12.5 节）。
- **动作不立即执行**：读到的 `on` 动作按触发条件登记。init 主循环（epoll，第 4 章）每轮取出已触发的动作执行。

启动的总编排是一条**触发链**。init 早期排入三个基础触发器，依次展开：

| 触发器 | 主要动作 |
| --- | --- |
| `early-init` | 启动 ueventd（第 11 章）、apexd；设置基础环境 |
| `init` | 属性服务就绪后的基础动作 |
| `late-init` | 展开成一串子触发器，见下方清单（充电模式改排 `charger`，不挂文件系统、不起核心服务） |

`late-init` 展开的子触发器，按先后顺序：

```text
early-fs
fs
post-fs
late-fs
post-fs-data
load_bpf_programs
zygote-start
firmware_mounts_complete
early-boot
boot
```

这条链是启动编排的核心：文件系统相关动作（fs）、数据分区就绪（post-fs-data，第 13 章）、zygote 启动（zygote-start，第 14 章）、核心服务启动（boot）按链依次发生。每个子触发器对应一批 rc 动作，顺序由触发链保证，而不是靠文件书写顺序。

触发链的排入与展开源码在 12.12 节深入。

## 12.5 APEX 激活：可更新的系统组件

第 3 章见过 APEX 分区与文件格式。**APEX**（Android Pony EXpress）是系统组件的容器格式：ART 运行时、媒体编解码、网络组件等做成 APEX，可以像应用一样通过 OTA 单独更新，而不必动整个 system 分区。

APEX 文件本质是一个带特殊元数据的 zip，里面装着库、可执行文件，有时还有 APK。但放在分区里不等于生效——**激活**（activate）过程把它挂载成 loop 设备、绑定到 `/apex/<名字>`，里面的库和 rc 才对系统可见。

第二阶段 init 在 early-init 触发器里启动 apexd 做这件事，且必须赶在包扫描（第 14 章）之前：APEX 里的 APK（如媒体组件）也要被 PMS 扫描到。激活流程在 12.13 节深入。

## 12.6 阶段计时：启动慢在哪

init 在每个关键节点记录时间戳，写成 `ro.boottime.*` 属性（如 `ro.boottime.init`、`ro.boottime.zygote`）。第 18 章验证手册会用 `getprop | grep boottime` 看启动各阶段耗时——车机启动慢的排查从这里入手。

计时属性的写入点在 12.14 节深入。

## 12.7 本章小结

- SELinux 阶段：补挂分区、读策略（OTA 期间协调 snapuserd）、加载策略、关键路径恢复标签、设 enforcing、execv 完成 kernel→init 域转换。
- 属性按分区顺序加载，后覆盖先；`ro.` 只读；持久属性等 /data 就绪后补载。
- 写属性必须经 init 的属性服务；写入可触发 `on property:` 动作。
- rc 动作登记后由触发链驱动：early-init → init → late-init 展开成 fs/post-fs-data/boot 等子触发器。
- APEX 激活（挂载 + 绑定到 /apex）赶在包扫描之前。
- `ro.boottime.*` 记录各阶段耗时。

## 12.8 读完应能回答

- SELinux 的域和标签是什么？为什么策略加载要赶在 execv 之前？（12.1 节）
- 属性加载顺序是什么？product 为什么能覆盖 system 的默认值？（12.2 节）
- setprop 为什么不能直接写文件？属性触发器怎样工作？（12.3 节）
- late-init 展开成哪些子触发器？（12.4 节）
- APEX 为什么需要激活？为什么赶在包扫描前？（12.5 节）

## 12.9 深入：SELinux 五步与域转换

> 进入源码，首读可跳过。主线 12.1 节讲五步概览；本节看 SELinux 阶段的完整实现、策略加载与 execv 域转换。

策略来源包括 system 与 vendor 等已挂载分区。PID 1 要先把策略加载到内核，对关键路径调用 restorecon 应用各路径应有的文件标签，再启用 enforcing，让内核执行访问限制。虚拟 A/B 更新期间，策略文件可能仍依赖 snapuserd 提供的快照读路径，因此还要协调 snapuserd 的重新启动。

```cpp
// The SELinux setup process is carefully orchestrated around snapuserd. Policy
// must be loaded off dynamic partitions, and during an OTA, those partitions
// cannot be read without snapuserd. But, with kernel-privileged snapuserd
// running, loading the policy will immediately trigger audits.
//
// We use a five-step process to address this:
//  (1) Read the policy into a string, with snapuserd running.
//  (2) Rewrite the snapshot device-mapper tables, to generate new dm-user
//      devices and to flush I/O.
//  (3) Kill snapuserd, which no longer has any dm-user devices to attach to.
//  (4) Load the sepolicy and issue critical restorecons in /dev, carefully
//      avoiding anything that would read from /system.
//  (5) Re-launch snapuserd and attach it to the dm-user devices from step (2).
//
// After this sequence, it is safe to enable enforcing mode and continue booting.
```

`system/core/init/selinux.cpp`:923-937。

走读。注释直接给出了五步流程与原因：

1. 在 snapuserd 运行时把策略读进字符串。
2. 重写快照 device-mapper 表，生成新的 dm-user 设备并 flush I/O。
3. 杀掉 snapuserd——此时它已没有 dm-user 设备可附着。
4. 加载 sepolicy 并对 `/dev` 做关键 restorecon，小心避开任何会读 `/system` 的操作。
5. 重启 snapuserd 并附着到第 2 步生成的 dm-user 设备。

策略文件如果位于依赖 snapuserd 的快照上，读取时就需要原 snapuserd 继续提供 I/O。内核特权下运行的原进程若直接跨过策略加载，又会触发审计。因此 init 先完整读出策略，在加载窗口替换 snapuserd。

```cpp
int SetupSelinux(char** argv) {
    SetStdioToDevNull(argv);
    InitKernelLogging(argv);

    if (REBOOT_BOOTLOADER_ON_PANIC) {
        InstallRebootSignalHandlers();
    }

    boot_clock::time_point start_time = boot_clock::now();

    MountMissingSystemPartitions();

    SelinuxSetupKernelLogging();

    LOG(INFO) << "Opening SELinux policy";

    PrepareApexSepolicy();

    // Read the policy before potentially killing snapuserd.
    std::string policy;
    ReadPolicy(&policy);
    CleanupApexSepolicy();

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

    // This restorecon is intentionally done before SelinuxSetEnforcement because the permissions
    // needed to transition files from tmpfs to *_contexts_file context should not be granted to
    // any process after selinux is set into enforcing mode.
    if (selinux_android_restorecon("/dev/selinux/", SELINUX_ANDROID_RESTORECON_RECURSE) == -1) {
        PLOG(FATAL) << "restorecon failed of /dev/selinux failed";
    }

    SelinuxSetEnforcement();
```

`system/core/init/selinux.cpp`:938-984。

走读。`SetupSelinux` 按顺序：

1. `SetStdioToDevNull` + `InitKernelLogging`：与第一阶段同样的日志初始化。
2. `MountMissingSystemPartitions()`：补挂第一阶段没挂的系统分区（如 system_ext、product 在某些配置下推迟到这里）。
3. `SelinuxSetupKernelLogging()`：把 SELinux 审计日志接到内核日志。
4. `PrepareApexSepolicy()`：准备 APEX 提供的策略片段。
5. `ReadPolicy(&policy)`：读策略到字符串，然后 `CleanupApexSepolicy()`。
6. `SnapuserdSelinuxHelper::CreateIfNeeded()`：需要时创建 helper，`StartTransition()` 执行第 2、3 步。
7. `LoadSelinuxPolicy(policy)`：加载策略。
8. helper 存在时 `FinishTransition()` 执行第 5 步。
9. `selinux_android_restorecon("/dev/selinux/", RECURSE)`：注释说明这必须在 `SelinuxSetEnforcement` 之前，因为从 tmpfs 转换到 `*_contexts_file` 上下文所需的权限不应在 enforcing 后授予任何进程。
10. `SelinuxSetEnforcement()`：进入 enforcing 模式。

```cpp
static void LoadSelinuxPolicy(std::string& policy) {
    LOG(INFO) << "Loading SELinux policy";

    set_selinuxmnt("/sys/fs/selinux");
    if (security_load_policy(policy.data(), policy.size()) < 0) {
        PLOG(FATAL) << "SELinux:  Could not load policy";
    }
}
```

`system/core/init/selinux.cpp`:914-921。

走读。`LoadSelinuxPolicy` 先 `set_selinuxmnt("/sys/fs/selinux")` 告诉 libselinux 控制接口在哪，再 `security_load_policy(policy.data(), policy.size())` 把策略二进制写进内核。失败 `PLOG(FATAL)`。

```cpp
    // We're in the kernel domain and want to transition to the init domain.  File systems that
    // store SELabels in their xattrs, such as ext4 do not need an explicit restorecon here,
    // but other file systems do.  In particular, this is needed for ramdisks such as the
    // recovery image for A/B devices.
    if (selinux_android_restorecon("/system/bin/init", 0) == -1) {
        PLOG(FATAL) << "restorecon failed of /system/bin/init failed";
    }

    setenv(kEnvSelinuxStartedAt, std::to_string(start_time.time_since_epoch().count()).c_str(), 1);

    const char* path = "/system/bin/init";
    const char* args[] = {path, "second_stage", nullptr};
    execv(path, const_cast<char**>(args));

    // execv() only returns if an error happened, in which case we
    // panic and never return from this function.
    PLOG(FATAL) << "execv(\"" << path << "\") failed";
```

`system/core/init/selinux.cpp`:986-1002。

走读。

1. `selinux_android_restorecon("/system/bin/init", 0)`：注释说明 ext4 这类在 xattr 里存标签的文件系统不需要显式 restorecon，但其他文件系统需要，特别是 A/B 设备 recovery 镜像的 ramdisk。
2. `setenv(kEnvSelinuxStartedAt, ...)`：记录时间。
3. `execv("/system/bin/init", {"init", "second_stage", nullptr})`：进入第二阶段。注释强调此时进程在 `kernel` 域，要转换到 `init` 域，转换通过 exec 发生。
4. `execv` 只在出错时返回，`PLOG(FATAL)` 终止。

## 12.10 深入：属性加载与属性服务

> 进入源码，首读可跳过。主线 12.2、12.3 节讲属性加载与写入；本节看加载顺序实现、属性服务的 socket 处理与权限检查。

```cpp
    // Umount the debug ramdisk so property service doesn't read .prop files from there, when it
    // is not meant to.
    if (!load_debug_prop) {
        UmountDebugRamdisk();
    }

    PropertyInit();

    // Umount second stage resources after property service has read the .prop files.
    UmountSecondStageRes();

    // Umount the debug ramdisk after property service has read the .prop files when it means to.
    if (load_debug_prop) {
        UmountDebugRamdisk();
    }

    // Mount extra filesystems required during second stage init
    MountExtraFilesystems();

    // Now set up SELinux for second stage.
    SelinuxSetupKernelLogging();
    SelabelInitialize();
    SelinuxRestoreContext();
```

`system/core/init/init.cpp`:881-903。

走读。顺序很关键：

1. 不需要调试属性时 `UmountDebugRamdisk()`——防止属性服务读到不该读的文件。
2. `PropertyInit()`：初始化属性区并加载各分区属性（见下方属性加载引文）。
3. `UmountSecondStageRes()`：属性服务读完 `.prop` 文件后卸载 `/second_stage_resources`。
4. 需要调试属性时在此之后才 `UmountDebugRamdisk()`。
5. `MountExtraFilesystems()`：挂载第二阶段需要的额外文件系统。
6. `SelinuxSetupKernelLogging()`、`SelabelInitialize()`、`SelinuxRestoreContext()`：第二阶段的 SELinux 设置。

卸载顺序的设计意图：暂存区只在需要时存在，用完立即卸载，减少攻击面与内存占用。

```cpp
void PropertyLoadBootDefaults() {
    // We read the properties and their values into a map, in order to always allow properties
    // loaded in the later property files to override the properties in loaded in the earlier
    // property files, regardless of if they are "ro." properties or not.
    std::map<std::string, std::string> properties;

    if (IsRecoveryMode()) {
        load_properties_from_file("/prop.default", nullptr, &properties);
    }
```

`system/core/init/property_service.cpp`:1054-1062。

走读。`PropertyLoadBootDefaults` 先把所有属性读进一个 `std::map`，注释说明原因：**后加载的文件覆盖先加载的，无论是否 `ro.` 属性**。用 map 而非直接 set 是为了实现这个覆盖语义。recovery 模式额外读 `/prop.default`。

```cpp
    // /<part>/etc/build.prop is the canonical location of the build-time properties since S.
    // Falling back to /<part>/defalt.prop and /<part>/build.prop only when legacy path has to
    // be supported, which is controlled by the support_legacy_path_until argument.
    const auto load_properties_from_partition = [&properties](const std::string& partition,
                                                              int support_legacy_path_until) {
        auto path = "/" + partition + "/etc/build.prop";
        if (load_properties_from_file(path.c_str(), nullptr, &properties)) {
            return;
        }
```

`system/core/init/property_service.cpp`:1064-1072。

走读。`load_properties_from_partition` lambda：规范路径是 `/<分区>/etc/build.prop`（Android 12 起）。读不到时回退到旧路径 `/<分区>/default.prop` 与 `/<分区>/build.prop`，但是否允许回退由 `support_legacy_path_until` 参数控制。

```cpp
    // Order matters here. The more the partition is specific to a product, the higher its
    // precedence is.
    LoadPropertiesFromSecondStageRes(&properties);
    load_properties_from_file("/system/build.prop", nullptr, &properties);
    load_properties_from_partition("system_ext", /* support_legacy_path_until */ 30);
    load_properties_from_file("/system_dlkm/etc/build.prop", nullptr, &properties);
    // TODO(b/117892318): uncomment the following condition when vendor.imgs for aosp_* targets are
    // all updated.
    // if (SelinuxGetVendorAndroidVersion() <= __ANDROID_API_R__) {
    load_properties_from_file("/vendor/default.prop", nullptr, &properties);
    // }
    load_properties_from_file("/vendor/build.prop", nullptr, &properties);
    load_properties_from_file("/vendor_dlkm/etc/build.prop", nullptr, &properties);
    load_properties_from_file("/odm_dlkm/etc/build.prop", nullptr, &properties);
    load_properties_from_partition("odm", /* support_legacy_path_until */ 28);
    load_properties_from_partition("product", /* support_legacy_path_until */ 30);
```

`system/core/init/property_service.cpp`:1105-1120。

走读。注释明确「顺序很重要，分区越贴近产品，优先级越高」。实际顺序：

1. `LoadPropertiesFromSecondStageRes`：第一阶段传下来的属性。
2. `/system/build.prop`。
3. `system_ext`（回退阈值 30）。
4. `/system_dlkm/etc/build.prop`。
5. `/vendor/default.prop`。
6. `/vendor/build.prop`。
7. `/vendor_dlkm/etc/build.prop`。
8. `/odm_dlkm/etc/build.prop`。
9. `odm`（回退阈值 28）。
10. `product`（回退阈值 30）。

这些文件先合并到同一张表，后读到的同名键会覆盖表里的旧值。这个顺序允许 product 定制覆盖 system 默认值，调试 ramdisk 属性在满足条件时还有后续的独立加载步骤。

规范路径读取失败时，init 从旧路径临时探测 `ro.<分区>.build.version.sdk`。版本键缺失时按老分区处理，版本值可解析且小于等于阈值时也允许回退。探测到高于阈值的版本时，这个新分区应提供规范路径，init 以 `LOG(FATAL)` 终止。无法解析的版本值同样走终止分支。见 `system/core/init/property_service.cpp` 第 1073–1102 行。

```cpp
    Epoll epoll;
    if (auto result = epoll.Open(); !result.ok()) {
        PLOG(FATAL) << result.error();
    }

    InstallSignalFdHandler(&epoll);
    InstallInitNotifier(&epoll);
    StartPropertyService(&property_fd);
```

`system/core/init/init.cpp`:905-912。

走读。建 epoll，安装信号 fd 处理器与 init 通知器，然后 `StartPropertyService(&property_fd)`。

```cpp
void StartPropertyService(int* epoll_socket) {
    InitPropertySet("ro.property_service.version", "2");

    int sockets[2];
    if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, sockets) != 0) {
        PLOG(FATAL) << "Failed to socketpair() between property_service and init";
    }
    *epoll_socket = from_init_socket = sockets[0];
    init_socket = sockets[1];
    StartSendingMessages();

    if (auto result = CreateSocket(PROP_SERVICE_NAME, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK,
                                   /*passcred=*/false, /*should_listen=*/false, 0666, /*uid=*/0,
                                   /*gid=*/0, /*socketcon=*/{});
        result.ok()) {
        property_set_fd = *result;
    } else {
        LOG(FATAL) << "start_property_service socket creation failed: " << result.error();
    }

    listen(property_set_fd, 8);

    auto new_thread = std::thread{PropertyServiceThread};
    property_service_thread.swap(new_thread);
}
```

`system/core/init/property_service.cpp`:1370-1394。

走读。`StartPropertyService`：

1. 设 `ro.property_service.version=2`。
2. `socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, ...)`：init 与属性服务之间的通信对。`SOCK_SEQPACKET` 保留消息边界。
3. `CreateSocket(PROP_SERVICE_NAME, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, ..., 0666, 0, 0, {})`：创建 `/dev/socket/property_service`，权限 0666，所有进程可连。
4. `listen(property_set_fd, 8)`： backlog 8。
5. 起 `PropertyServiceThread` 线程跑 epoll 循环。

属性服务跑在 init 进程内的独立线程，不是独立进程。这解释了为什么 `setprop` 通过 socket 而非 Binder。

## 12.11 深入：rc 加载与命名空间

> 进入源码，首读可跳过。主线 12.4 节讲 rc 加载；本节看 import 链、各分区 rc 目录与 APEX 命名空间的处理。

```cpp
    fs_mgr_vendor_overlay_mount_all();
    export_oem_lock_status();
    MountHandler mount_handler(&epoll);
    SetUsbController();
    SetKernelVersion();

    const BuiltinFunctionMap& function_map = GetBuiltinFunctionMap();
    Action::set_function_map(&function_map);

    if (!SetupMountNamespaces()) {
        PLOG(FATAL) << "SetupMountNamespaces failed";
    }

    InitializeSubcontext();

    ActionManager& am = ActionManager::GetInstance();
    ServiceList& sm = ServiceList::GetInstance();

    LoadBootScripts(am, sm);
```

`system/core/init/init.cpp`:923-941。

走读。

1. `fs_mgr_vendor_overlay_mount_all()`：挂载 vendor overlay（调试用，允许覆盖 vendor 文件）。
2. `export_oem_lock_status()`：导出 OEM 锁状态属性。
3. `MountHandler mount_handler(&epoll)`：监听挂载事件。
4. `SetUsbController()`、`SetKernelVersion()`：设置相关属性。
5. `GetBuiltinFunctionMap()` + `Action::set_function_map`：注册 rc 内建命令表。
6. `SetupMountNamespaces()`：建立 bootstrap 与 default 两个挂载命名空间。APEX 激活前后 linker 配置不同，需要隔离。失败 `PLOG(FATAL)`。
7. `InitializeSubcontext()`：初始化子上下文，用于在特定 SELinux 域下执行命令。
8. `LoadBootScripts(am, sm)`：解析 rc 文件。

```cpp
static void LoadBootScripts(ActionManager& action_manager, ServiceList& service_list) {
    Parser parser = CreateParser(action_manager, service_list);

    std::string bootscript = GetProperty("ro.boot.init_rc", "");
    if (bootscript.empty()) {
        parser.ParseConfig("/system/etc/init/hw/init.rc");
        if (!parser.ParseConfig("/system/etc/init")) {
            late_import_paths.emplace_back("/system/etc/init");
        }
        // late_import is available only in Q and earlier release. As we don't
        // have system_ext in those versions, skip late_import for system_ext.
        parser.ParseConfig("/system_ext/etc/init");
        if (!parser.ParseConfig("/vendor/etc/init")) {
            late_import_paths.emplace_back("/vendor/etc/init");
        }
        if (!parser.ParseConfig("/odm/etc/init")) {
            late_import_paths.emplace_back("/odm/etc/init");
        }
        if (!parser.ParseConfig("/product/etc/init")) {
            late_import_paths.emplace_back("/product/etc/init");
        }
    } else {
        parser.ParseConfig(bootscript);
    }
}
```

`system/core/init/init.cpp`:307-331。

走读。`LoadBootScripts`：

1. 读 `ro.boot.init_rc` 属性，非空则只解析它指定的文件（调试路径）。
2. 否则按顺序解析：
    1. `/system/etc/init/hw/init.rc`：主 rc 文件。
    2. `/system/etc/init`：目录，解析其中所有 rc。失败则加入 `late_import_paths`（分区还没挂好，推迟导入）。
    3. `/system_ext/etc/init`。注释说明 Q 及更早版本没有 system_ext，所以不对它做 late_import。
    4. `/vendor/etc/init`。
    5. `/odm/etc/init`。
    6. `/product/etc/init`。

`late_import_paths` 用于保留初次解析失败的目录，供旧版兼容路径在挂载后补解析。本产品的主要分区在第二阶段解析 rc 时已就绪。

主 rc 文件的 import 链：

```rc
import /init.environ.rc
import /system/etc/init/hw/init.usb.rc
import /init.${ro.hardware}.rc
import /vendor/etc/init/hw/init.${ro.hardware}.rc
import /system/etc/init/hw/init.usb.configfs.rc
import /system/etc/init/hw/init.${ro.zygote}.rc
```

`system/core/rootdir/init.rc`:7-12。

走读。六条 import：

1. `/init.environ.rc`：环境变量。
2. `/system/etc/init/hw/init.usb.rc`：USB 配置。
3. `/init.${ro.hardware}.rc`：根目录下的硬件相关 rc（ramdisk 里）。
4. `/vendor/etc/init/hw/init.${ro.hardware}.rc`：vendor 侧硬件 rc，**`mount_all` 命令在这里**。
5. `/system/etc/init/hw/init.usb.configfs.rc`：USB configfs。
6. `/system/etc/init/hw/init.${ro.zygote}.rc`：zygote 服务定义，按 `ro.zygote` 属性选择 32/64 位版本。

`${...}` 是属性展开，解析时替换成当前属性值。这就是为什么属性加载必须在 rc 解析之前。

## 12.12 深入：触发链的排入与展开

> 进入源码，首读可跳过。主线 12.4 节讲触发链；本节看 early-init/init/late-init 的排入、late-init 展开与 early-init 动作。

```cpp
    am.QueueBuiltinAction(SetupCgroupsAction, "SetupCgroups");
    am.QueueBuiltinAction(SetKptrRestrictAction, "SetKptrRestrict");
    am.QueueBuiltinAction(TestPerfEventSelinuxAction, "TestPerfEventSelinux");
    am.QueueBuiltinAction(ConnectEarlyStageSnapuserdAction, "ConnectEarlyStageSnapuserd");
    am.QueueEventTrigger("early-init");

    // Queue an action that waits for coldboot done so we know ueventd has set up all of /dev...
    am.QueueBuiltinAction(wait_for_coldboot_done_action, "wait_for_coldboot_done");
    // ... so that we can start queuing up actions that require stuff from /dev.
    am.QueueBuiltinAction(SetMmapRndBitsAction, "SetMmapRndBits");
    Keychords keychords;
    am.QueueBuiltinAction(
            [&epoll, &keychords](const BuiltinArguments& args) -> Result<void> {
                for (const auto& svc : ServiceList::GetInstance()) {
                    keychords.Register(svc->keycodes());
                }
                keychords.Start(&epoll, HandleKeychord);
                return {};
            },
            "KeychordInit");

    // Trigger all the boot actions to get us started.
    am.QueueEventTrigger("init");

    // Don't mount filesystems or start core system services in charger mode.
    std::string bootmode = GetProperty("ro.bootmode", "");
    if (bootmode == "charger") {
        am.QueueEventTrigger("charger");
    } else {
        am.QueueEventTrigger("late-init");
    }

    // Run all property triggers based on current state of the properties.
    am.QueueBuiltinAction(queue_property_triggers_action, "queue_property_triggers");
```

`system/core/init/init.cpp`:953-986。

走读。按顺序排入动作与触发：

1. 四个内建动作：`SetupCgroups`、`SetKptrRestrict`、`TestPerfEventSelinux`、`ConnectEarlyStageSnapuserd`。
2. `early-init` 触发。
3. `wait_for_coldboot_done_action`：等 ueventd 完成冷启动，确保 `/dev` 就绪。注释说明这是为了后续动作能安全使用 `/dev`。
4. `SetMmapRndBits`、`KeychordInit`。
5. `init` 触发。
6. 按 `ro.bootmode`：`charger` 模式排 `charger` 触发（不挂文件系统、不起核心服务），否则排 `late-init`。
7. `queue_property_triggers_action`：按当前属性状态排入所有属性触发。

之后进入 epoll 主循环。

```rc
# Mount filesystems and start core system services.
on late-init
    trigger early-fs

    # Mount fstab in init.{$device}.rc by mount_all command. Optional parameter
    # '--early' can be specified to skip entries with 'latemount'.
    # /system and /vendor must be mounted by the end of the fs stage,
    # while /data is optional.
    trigger fs
    trigger post-fs

    # Mount fstab in init.{$device}.rc by mount_all with '--late' parameter
    # to only mount entries with 'latemount'. This is needed if '--early' is
    # specified in the previous mount_all command on the fs stage.
    # With /system mounted and properties form /system + /factory available,
    # some services can be started.
    trigger late-fs

    # Now we can mount /data. File encryption requires keymaster to decrypt
    # /data, which in turn can only be loaded when system properties are present.
    trigger post-fs-data

    # Should be before netd, but after apex, properties and logging is available.
    trigger load_bpf_programs

    # Now we can start zygote for devices with file based encryption
    trigger zygote-start

    # Remove a file to wake up anything waiting for firmware.
    trigger firmware_mounts_complete

    trigger early-boot
    trigger boot
```

`system/core/rootdir/init.rc`:515-547。

走读。`late-init` 是一串 `trigger`，注释解释了每一步的理由：

1. `early-fs`：启动 vold（metadata 已挂载，vold 处理 userdata checkpointing）。
2. `fs` 执行设备 rc 的早挂载，`--early` 跳过带 `latemount` 的条目。平台要求在这个阶段结束前 system 与 vendor 可用。
3. `post-fs`。
4. `late-fs` 执行设备 rc 的晚挂载，`--late` 处理带 `latemount` 的条目。此时 system 文件和系统属性已经可用。
5. `post-fs-data` 在 `late-fs` 之后准备已挂载的 `/data`，包括执行 `installkey /data` 和创建启动期要用的数据目录。
6. `load_bpf_programs`：注释说明应在 netd 之前、APEX/属性/日志可用之后。
7. `zygote-start`：注释说明现在可以为文件加密设备启动 zygote。
8. `firmware_mounts_complete`：删除文件唤醒等待固件的进程。
9. `early-boot`、`boot`。

这条链把块设备挂载与挂载后的数据初始化分开。对本产品，`late-fs` 执行设备 rc 中的晚挂载。它依赖先前准备好的系统环境，并在启用元数据加密时由 vold 准备解密设备。随后 `post-fs-data` 准备文件级加密的设备密钥和目录。Zygote 可以在设备级数据就绪后启动，用户解锁再使该用户的凭据加密数据可用。

```rc
    # Mount bootstrap linker configuration as current
    mount none /linkerconfig/bootstrap /linkerconfig bind rec

    start ueventd

    # Run apexd-bootstrap so that APEXes that provide critical libraries
    # become available. Note that this is executed as exec_start to ensure that
    # the libraries are available to the processes started after this statement.
    exec_start apexd-bootstrap

    # Generate linker config based on apex mounted in bootstrap namespace
    update_linker_config
```

`system/core/rootdir/init.rc`:64-75。

走读。

1. `mount none /linkerconfig/bootstrap /linkerconfig bind rec`：把 bootstrap linker 配置绑定挂载为当前配置。
2. `start ueventd`：启动设备节点守护进程。
3. `exec_start apexd-bootstrap`：注释说明用 `exec_start` 而非 `start` 是为了确保后续进程启动时关键库已可用。`exec_start` 是同步执行，`start` 是异步。
4. `update_linker_config`：按 bootstrap 命名空间里已挂载的 APEX 生成 linker 配置。

ueventd 如何生成设备节点见第 11 章 11.14 节。

## 12.13 深入：APEX 激活

> 进入源码，首读可跳过。主线 12.5 节讲激活的意义；本节看 apexd 的激活流程与挂载实现。

```cpp
  const std::string& mount_point =
      apexd_private::GetPackageMountPoint(manifest);

  if (!version_found_mounted) {
    auto mount_status = MountPackage(apex_file, mount_point, device_name,
                                     reuse_device, /*temp_mount=*/false);
    if (!mount_status.ok()) {
      return mount_status;
    }
  }

  // For packages providing shared libraries, avoid creating a bindmount since
  // there is no use for the /apex/<package_name> directory. However, mark the
  // highest version as latest so that the latest version of the package can be
  // properly reported to PackageManager.
  if (manifest.providesharedapexlibs()) {
    if (is_newest_version) {
      gMountedApexes.SetLatest(manifest.name(), apex_file.GetPath());
    }
  } else {
    bool mounted_latest = false;
    // Bind mount the latest version to /apex/<package_name>, unless the
    // package provides shared libraries to other APEXs.
    if (is_newest_version) {
      const Result<void>& update_st = apexd_private::BindMount(
          apexd_private::GetActiveMountPoint(manifest), mount_point);
      mounted_latest = update_st.has_value();
      if (!update_st.ok()) {
        return Error() << "Failed to update package " << manifest.name()
                       << " to version " << manifest.version() << " : "
                       << update_st.error();
      }
    }
```

`system/apex/apexd/apexd.cpp`:1405-1437。

走读。激活一个 APEX 的步骤：

1. 取带版本的挂载点。
2. 若尚未挂载，`MountPackage` 执行挂载。内部先创建 loop 设备（把 `.apex` 文件当块设备），再对内部 ext4 镜像挂载，需要时叠 dm-verity。
3. 若该 APEX 提供共享库给其他 APEX（`providesharedapexlibs`），不建别名，只标记最新版本。
4. 否则，若是最新版本，`BindMount` 把 `/apex/<包名>` 绑到 `/apex/<包名>@<版本>`。

loop 设备的作用：APEX 是普通文件，不是块设备；loop 驱动把文件包装成块设备，这样内核的文件系统驱动与 dm-verity 才能作用于它。

## 12.14 深入：阶段计时属性

> 进入源码，首读可跳过。主线 12.6 节讲 boottime 属性；本节看计时点的写入实现。

第二阶段 init 启动后调用 `RecordStageBoottimes`（`system/core/init/init.cpp:727`），把各阶段耗时写入系统属性：

| 属性 | 含义 | 计算方式 |
| --- | --- | --- |
| `ro.boottime.init` | 第一阶段起始时刻（ns，boot_clock） | 第一阶段 setenv 传入 |
| `ro.boottime.init.first_stage` | 第一阶段耗时（ns） | selinux 起始 − first_stage 起始 |
| `ro.boottime.init.selinux` | SELinux 阶段耗时（ns） | second_stage 起始 − selinux 起始 |
| `ro.boottime.init.modules` | 内核模块加载耗时（ms） | 第一阶段 setenv 传入 |
| `ro.boottime.init.cold_boot_wait` | 第二阶段等待 ueventd 冷启动完成的耗时（ns） | 收到冷启动完成属性时记录，未进入等待则为 0 |

用 `adb shell getprop | grep ro.boottime.init` 查看本次启动。比较数值前先统一单位，阶段耗时用纳秒，模块加载耗时用毫秒。若第一阶段耗时异常，优先与同产品、同启动场景的样本比较，再结合模块加载和挂载日志定位。冷启动等待属性的记录位置见 `system/core/init/init.cpp` 第 173–183 行。