# 第 23 章　init 配置

[上一章](02-init启动.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-Zygote.md)

## 第1节　动作与服务

**Q1: [learning] [tags:系统启动] init.rc 解决什么问题？**

init.rc 把服务的运行方式和触发条件交给 init 管理。第二阶段 init 解析定义，匹配事件后执行命令，并监督自己启动的服务进程。

例如 Android 13 的 `system/core/rootdir/init.zygote64_32.rc` 声明主、辅 Zygote 的程序、参数、套接字与重启联动。只有产品选择了该脚本，这些定义才适用。

再看同目录 `init.rc` 中匹配 `zygote-start` 和加密状态的动作。动作执行 `start zygote` 后，init 才按声明拉起进程。排查时依次核对脚本是否导入、动作是否命中、进程是否存活。套接字交接见 [Zygote](04-Zygote.md) Q15。

**Q2: [learning] [tags:系统启动] init 的动作和服务有何区别？**

action 定义满足条件后要执行的命令，service 定义要管理的进程。命中动作后执行到 start 才会请求启动对应服务，服务声明本身不指定这次触发时刻。

下面只演示动作和服务名的对应关系，假设产品已安装程序并配置执行域。

```text
service vehicle_statusd /system/bin/vehicle_statusd
    disabled
    user system

on boot
    start vehicle_statusd
```

1. `service` 后依次是服务名和程序路径。`disabled` 排除随类批量启动，本例由动作显式启动。`user system` 指定系统身份，省略会采用默认的 root 身份。
2. `on boot` 定义响应 boot 事件的动作。`start` 按服务名查找声明并发起启动。省略这个动作又没有其他触发来源时，该服务会保持未启动。
3. `import` 单独引入其他配置。脚本是否被加载、声明是否被覆盖见[init 启动](02-init启动.md)。

此例与随 main 类启动的方案分别使用。语法依据为 Android 13 的 `system/core/init/README.md`。

**Q3: [learning] [tags:系统启动] init 如何管理服务与动作？**

init 用 ServiceList 按名称管理服务，用 ActionManager 按事件调度动作。两条路径在动作执行 `start` 等命令时相交。

例如 `start zygote` 先按名称找到已解析的 Service，再依据状态决定是否创建进程。子进程退出后，由服务逻辑处理回收和重启。

Action 则保存触发条件和有序命令。事件到达时，管理器筛选匹配动作，再逐条执行命令。动作执行结束不代表它启动的进程已退出。服务的 `oneshot` 控制退出后的自动重启，见 Q15。

**Q4: [learning] [tags:系统启动] early-init 到 boot 如何衔接？**

正常启动时，第二阶段 init 安排早期事件，随后由 `on late-init` 动作把多个后续事件依次放入队列。事件有先后，事件启动的服务可以并行工作。

Android 13 的 `system/core/init/init.cpp` 安排 `early-init`、`init` 等事件。正常路径进入 `late-init`，充电模式另有分支。`system/core/rootdir/init.rc` 中的 `on late-init` 依次触发以下事件。

- `early-fs` → `fs` → `post-fs` → `late-fs` → `post-fs-data`，组织文件系统准备和数据目录初始化。
- `load_bpf_programs` → `zygote-start` → `firmware_mounts_complete`，安排程序加载、进程启动和固件挂载完成通知。
- `early-boot` → `boot`，继续执行后续启动动作。

若车载服务依赖车辆接口，进入 `boot` 无法保证接口已发布。应检查实际注册或有效查询结果。

## 第2节　属性读写与触发

**Q5: [learning] [tags:系统启动] Android 系统属性怎样读取和写入？**

读端通过共享属性区获取值，普通写请求经 Unix 域套接字提交给 init 的属性服务。读写两条路径的权限与成本不同。

1. **读取**：允许访问的进程映射对应属性区，经 Bionic 或上层接口查询，通常无需每次跨进程请求 init。
2. **写入**：属性服务检查调用者身份、属性上下文、类型和值约束。通过后更新属性区，并按需触发动作。
3. **控制消息**：ctl 前缀请求交给 init 管理服务，不能当作普通存储属性回读。服务状态应查 init.svc 对应条目。

**Q6: [learning] [tags:系统启动] persist.* 属性如何持久化？**

`persist.*` 属性可由属性服务持久保存，Android 13 在 `/data` 准备好后加载已保存的值。加载之前，早期代码可能读到默认值、先前设置的值或空值，不能假定持久值已经恢复。

1. **恢复与写入**：Android 13 的 `load_persist_props` 在 `/data` 可用后触发加载。持久属性加载完成后，符合条件的 `persist.*` 更新才会写入持久存储。
2. **读取与触发**：持久值恢复前并不意味着属性一定不存在，`on property` 也不是只有恢复后才能触发。调用方应区分当前值和已恢复的持久值，并按需求等待合适的启动阶段。
3. **排障**：检查 `/data` 和持久属性加载状态、属性默认值，以及 SELinux 读写权限。直启动阶段的配置载体要结合所需时序和存储可用性选择。

依据：AAOS 13 `system/core/rootdir/init.rc` 和 `system/core/init/property_service.cpp`。

**Q7: [learning] [tags:系统启动] 事件与属性组合时何时触发动作？**

事件与属性组合时，init 处理该事件时检查属性。错过事件后，单独改变属性不会补触发这条组合规则。

例如 `on boot && property:vendor.cabin.ready=1` 要求处理 `boot` 时属性已经为 1。如果车辆接口在此后才就绪，这次动作不会执行。

若需求是属性变为 1 就处理，可使用纯属性条件 `on property:vendor.cabin.ready=1`。它可在初始属性检查时匹配，也可在后续属性变化时匹配。若必须同时满足两个条件，可把两个持续状态都表示为属性，并确保动作可重复执行。

匹配逻辑见 Android 13 的 `system/core/init/action.cpp` 中 `Action::CheckEvent`。

**Q8: [learning] [tags:系统启动] setprop 后值没变，怎么查？**

先检查写入结果，再用目标进程的身份核对可见值，避免将写入失败与读取受限混为一谈。

1. **访问权限**：对照属性上下文、调用域和拒绝日志。能读取某项属性并不表示允许写入。
2. **写入约束**：ro 前缀属性一旦设定就不能按普通写入路径覆盖。还要检查属性名称、类型和值是否合法。
3. **时序**：对照属性文件加载、持久值恢复与后续写入时间。当前读取正确但重启后丢失时，检查持久化条件。

## 第3节　启动与资源准备

**Q9: [learning] [tags:系统启动] init 如何批量启停服务？**

init 用 `class` 给服务分组。`class_start` 尝试启动组内未禁用的服务，`class_stop` 停止并禁用，`class_reset` 停止服务并保留按原声明再次随组启动的可能。

例如同组有普通服务和声明了 `disabled` 的按需服务。执行 `class_reset` 后再执行 `class_start`，普通服务可重新启动，原本禁用的服务仍需单独处理。若执行的是 `class_stop`，仅再次启动服务组无法解除这次禁用。

Android 13 的 `system/core/init/builtins.cpp` 负责遍历分组。`service.cpp` 中 `StartIfNotDisabled` 会为被禁用的服务记下启动请求，随后执行 `enable` 时可能立即启动。

**Q10: [learning] [tags:系统启动] init 怎样让子进程等资源就绪？**

按 Android 13 的 Service::Start，父子进程通过管道同步，避免子进程先执行目标程序、父进程随后才建立资源约束。

1. 创建服务声明的套接字和同步管道，再创建子进程。
2. 子进程继承所需描述符，等待父进程发出放行信号。
3. 父进程准备进程组和控制组后通过管道通知子进程。
4. 子进程完成身份与执行环境设置，再执行目标程序。进程启动并不能证明它已经提供业务服务。

**Q11: [learning] [tags:系统启动] 服务如何使用 init 代建的套接字？**

Android 13 的 service 声明可以让 init 在启动服务时创建 `/dev/socket/` 下的 Unix 域 socket，并把描述符传给服务。这样 socket 的名称和权限可由 init 配置，服务无须自行创建同一个入口。

1. **创建与传递**：init 按 service 的 socket 声明创建入口并设置权限，通过继承的文件描述符和 `ANDROID_SOCKET_` 环境变量让服务取得它。native 服务可用 `android_get_control_socket` 获取描述符。
2. **监听条件**：`stream` 或 `seqpacket` 需要监听。声明带 `+listen` 时 init 同步执行监听，否则不能假定 init 已替服务监听，服务仍需按自身协议处理。
3. **排查时序**：socket 在服务启动时创建，并不保证任意更早的连接都会成功。连接失败或排队取决于入口是否创建、是否监听及服务状态，应结合实际 rc 声明与日志判断。

依据：AAOS 13 `system/core/init/README.md` 中的 service socket 选项。

**Q12: [learning] start 会等待服务就绪吗？**

`start` 发起启动后，后续命令可以在服务初始化完成前执行。对于必须先完成的一次性任务，`exec_start` 可让 init 暂停推进普通命令，直到指定服务退出。

例如导入车型配置的短任务退出后，还需验证导入结果。若让常驻车况服务走 `exec_start`，后续动作可能一直得不到执行。若任务又等待后面的动作提供资源，还会形成循环等待。

从 `system/core/init/builtins.cpp` 的 `do_start` 和 `do_exec_start` 追到 `service.cpp`，再对照 init 主循环的 `Service::is_exec_service_running`。等待退出和等待业务就绪应分别设计。

**Q13: [learning] [tags:系统启动] init 能用属性表示服务就绪吗？**

可以把属性作为粗粒度的启动条件，但要约定谁设置、何时清除、失败后如何重试。`init.svc.<服务名>=running` 只说明进程已拉起，不能证明它已注册 Binder 服务或能返回有效数据。

例如依赖车况的进程被拉起后，先等待服务连接，再异步等待首个有效值。服务死亡时废弃旧连接和旧状态，重连后重新订阅。若仅用一个跨重启保存的 `persist.*` 表示就绪，下次上电可能在服务尚未启动时就命中。

用 init 状态变化、服务注册结果、客户端首个成功请求对齐时间。高频车况通过 Binder 或专用数据通道传递，避免用属性变化传递每次事件。

## 第4节　退出与重启

**Q14: [learning] [tags:系统启动] init 如何决定服务退出后是否重启？**

Android 13 的 Service::Reap 在进程退出后清理资源，再结合服务标志、退出原因和崩溃记录决定后续动作。

1. 清理残留进程组和相关套接字。若设置 reboot_on_failure 且异常退出，可请求系统重启。
2. 按 oneshot、显式重启和重置状态更新禁用标志。已禁用或处于重置状态的服务停止，不进入普通重启分支。
3. 检查关键服务和可更新组件的重复退出计数。前者可能触发致命重启，后者可通过 sys.init.updatable_crashing 通知恢复组件。
4. 仍需重启时执行 onrestart 动作并进入等待重启状态，实际重新拉起由主循环调度。

**Q15: [learning] [tags:系统启动] oneshot 服务退出后会重启吗？**

Android 13 中，普通退出的 `oneshot` 服务会被 init 禁用，随后不会随所属类再次自动启动。显式重新启动和重置走不同分支。

1. **普通退出**：`system/core/init/service.cpp` 的 Service::Reap 检查 `SVC_ONESHOT`。没有 `SVC_RESTART` 和 `SVC_RESET` 时设置 `SVC_DISABLED`，发布 `stopped` 状态。以后仍可显式请求启动。
2. **显式重启**：若已记录 `SVC_RESTART`，退出时跳过上述禁用步骤，继续处理重启意图。
3. **重置**：处于 `SVC_RESET` 时走停止分支。不能因为同样跳过了禁用步骤就推断会立即重启。

例如开机动画用 `disabled` 避免随类启动，用 `oneshot` 避免播放结束后自动重启。排查时还要查 `ctl.oneshot_on` 和 `ctl.oneshot_off` 是否改变了运行时标志。

**Q16: [learning] [tags:系统启动] critical 服务退出几次会触发重启？**

Android 13 的 `Service::Reap` 用 `++crash_count_ > 4` 判断，满足计数条件时第 5 次进入处理分支。源码中的日志文字却写着 `exited 4 times`，应按实际计数逻辑复盘。

开机完成前，计数不会因超过时间窗而重置。开机完成后若超出窗口，以本次退出重新起算。带 `SVC_RESTART` 的主动重启不进这条计数分支。还要先确认退出确实走到了该分支。

核对 rc 中 `critical` 的窗口和目标、`sys.boot_completed`、`init.svc_debug.no_fatal.<服务名>`。涉及可更新组件的非 critical 进程还可能只设置 `sys.init.updatable_crashing` 等属性。按每次退出时间和原因还原，不能只数 PID。

依据为 `system/core/init/service.cpp`。

## 第5节　厂商服务接入

**Q17: [learning] [tags:系统启动] vendor 脚本与属性如何参与启动？**

init 会加载 `/vendor/etc/init` 等目录中的厂商脚本，按相同的 rc 模型处理服务与触发器。**vendor_init 是受限的 init 子进程及其 SELinux 域**，用于限制厂商脚本对系统内部资源的访问，并非早期厂商属性加载机制的名称。

1. **命令执行**：来自 `/vendor` 的脚本中，大多数访问文件的内建命令会交给 `vendor_init` 子进程执行。启动或停止服务等影响 init 内部状态的命令仍由主 init 执行，并检查调用来源。
2. **属性与权限**：厂商属性由属性服务管理，读写权限受属性上下文和 SELinux 策略约束。脚本来源和命令类型共同决定权限边界。
3. **排障**：检查 rc 是否加载、命令执行上下文和 SELinux 拒绝。服务启动后还需检查它是否成功注册及 VINTF 声明是否匹配。

服务由哪个触发器启动取决于设备配置，不能假定所有厂商 HAL 都在 Zygote 之前启动。依据：Android Vendor init 文档及 AAOS 13 `system/core/init/subcontext.cpp`。

**Q18: [learning] 车载服务如何应对车辆接口晚到？**

让 init 负责拉起进程，让服务按接口可用性管理连接。客户端需要区分服务已发布、车辆接口已连接和首份有效数据已到达。

以下是与 [Soong 示例](../01-系统编译/01-Soong.md)配套的 `vehicle_statusd.rc`。假设产品已为该程序配置可执行文件标签、独立执行域及最小访问权限。此处只展示进程配置，程序还需自行实现接口发布和连接恢复。

```text
service vehicle_statusd /system/bin/vehicle_statusd
    class main
    user system
```

1. `service` 指定 init 服务名和可执行路径。前者用于查询 `init.svc.vehicle_statusd`，程序发布的 Binder 名称由程序另行指定。
2. `class main` 让该服务参与 main 类启动。省略类声明会归入 default 类。要核对产品是否实际执行 `class_start main`。
3. `user system` 选择本例已授权的系统身份。Android 13 的 init 服务省略用户时以 root 启动。实际产品应按最小权限选身份，系统身份不会自动获得 Binder 注册或车辆访问权限。

常驻服务未使用 `disabled` 或 `oneshot`。若车辆接口晚到，程序可先提供明确的未就绪结果，连接后再建立订阅。断线时使旧样本失效，恢复后验证只有一份有效订阅。启动线程持续阻塞可能拖住依赖方。

固定同一镜像，在测试替身中仅延迟车辆接口。分别记录进程创建、[Binder 发布](../../01-系统架构/06-Binder/10-ServiceManager.md)、首次连接和首个有效样本。若进程始终正常而最后一项推迟，继续核对订阅和数据源。依据为 Android 13 `system/core/init/README.md` 与 `system/core/rootdir/init.rc`。

**Q19: [learning] [tags:系统启动] 镜像已刷入，为什么服务没启动？**

磁盘上的文件要经过设备映射、挂载和服务启动才可使用。以厂商车辆服务为例，可以逐层核对。

1. 第一阶段 init 根据 super 元数据创建目标逻辑块设备，映射失败时先查槽位和元数据。
2. fs_mgr 按 fstab 挂载 vendor，挂载失败时目录可能存在但没有预期文件。
3. 第二阶段 init 解析服务配置并按触发条件启动进程。进程已存在时，再核对是否完成服务注册。

**Q20: [learning] [tags:系统启动] VINTF 通过就能调用 HAL 吗？**

不能保证。厂商接口（Vendor Interface，VINTF）的清单和兼容性矩阵描述接口供需，运行时还需要正确实例被启动、注册、允许访问并能处理实际请求。

以车载 Vehicle HAL 为例，先确认产品采用 AIDL 还是 HIDL。对照设备 manifest 提供的接口、版本、实例及框架兼容性矩阵的要求，再找对应 rc 和服务管理器中的注册记录。声明存在但查不到实例时，要考虑按需启动、进程退出和查询权限。

实例可查仍无车况时，核对属性配置、区域和事件状态。OTA 前要验证新 framework 与实际保留的 vendor 的组合，不能仅用新整包启动成功代替。依据为 AOSP 的 VINTF Match rules 和 `system/libvintf`。
