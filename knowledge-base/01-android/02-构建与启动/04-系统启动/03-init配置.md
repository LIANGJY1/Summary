# Android init 配置与服务

> init.rc、属性、服务声明、事件触发、服务恢复与 vendor init。 各题的平台版本与证据范围以题内说明为准。

**Q1: [learning] [tags:系统启动] .rc 文件如何理解？**

`.rc` 文件是用 Android Init Language 写的声明式配置，相当于 init 的“启动脚本 + 服务注册表”：一个 `service` 块声明一个长驻进程（名字、可执行文件、参数与选项），一个 `on <触发器>` 块声明一组要执行的命令。init 第二阶段解析全部 `.rc` 后，按触发器执行动作、按服务定义 fork/exec 进程并监督。

以 Zygote 为例（AOSP `android-17.0.0_r1`，节选）：

```rc
# init.zygote64.rc
service zygote /system/bin/app_process64 -Xzygote /system/bin --zygote --start-system-server --socket-name=zygote
    class main
    socket zygote stream 660 root system
    socket usap_pool_primary stream 660 root system
```

`init.rc` 里再由 `zygote-start` 触发器执行 `start zygote` 把它拉起。示例中各项配置与省略后果如下：

1. **service 命令**：`service zygote` 声明服务名，`/system/bin/app_process64` 是执行文件。若服务块或命令缺失，init 就没有这条 Zygote 启动定义。
2. **运行参数**：`-Xzygote` 为运行时选择 Zygote 模式，`/system/bin` 是传给运行时的系统目录参数，`--zygote` 进入 Zygote 启动路径。目标 AOSP 分支若省略其中必要参数，启动行为会改变或失败。
3. **创建 system_server**：`--start-system-server` 要求主 Zygote 在初始化中 fork `system_server`。省略后不能依赖该启动实例创建 `system_server`。
4. **Zygote socket**：`--socket-name=zygote` 指定与 init 创建的 `zygote` socket 相匹配的名称。`socket zygote stream 660 root system` 由 init 创建 Unix stream socket，权限为 `0660`，所有者 `root`，所属组 `system`。省略 socket 声明会让 init 不为服务预建该 fd。省略 socket-name 则由目标 app_process 版本的默认值决定，配置显式匹配可避免两端名称不一致。
5. **USAP socket**：`socket usap_pool_primary stream 660 root system` 为主 Zygote 的 USAP 池另建同权限的 stream socket。若设备不启用该路径，此 socket 可以不配置。启用后需与 Zygote 的池配置一致。
6. **class 分组**：`class main` 把服务归入 main 类，供 `class_start main` 一类命令批量启动。省略 class 时 init 使用默认服务类，不会自动成为 main 类成员。
7. `onrestart` 与其他选项：`onrestart` 用于声明服务退出并准备重启时要执行的动作，例如重启依赖服务。示例没有该项，因此没有额外声明此类动作。`.rc` 的其他服务选项仍按目标 init 版本的默认值处理。

`.rc` 把启动进程、启动参数、socket 和重启动作声明化，init 按触发器和服务配置执行。分析开机耗时与进程拉起顺序时，`.rc` 是第一手材料。

**Q2: [learning] [tags:系统启动] Android Init Language 的语句模型是什么？**

Android Init Language 有五种语句：Actions、Commands、Services、Options、Imports。文件以 section 组织：action 与 service 各自隐式声明一个 section，其后的命令或选项归属最近声明的 section。init 第二阶段的 LoadBootScripts 把全部 rc 解析成 Service 与 Action 两张表，加载顺序决定同名覆盖与命令排队顺序。

1. **Actions 与 Commands**：`on <trigger> [&& <trigger>]*` 声明一个 action，随后缩进行是它的命令序列。trigger 满足时 action 入待执行队列尾部，命令按序执行。`on early-init`、`on init`、`on fs`、`on post-fs-data`、`on boot` 是内置关键触发点。
2. **Services 与 Options**：`service <name> <pathname> [ <argument> ]*` 声明一个子进程，随后缩进行是 options，修饰服务运行的时间与方式（class、oneshot、socket 等）。
3. **Imports**：`import <path>` 引用其他配置文件，是独立 section 而不是 action 内的命令。path 为目录时解析其中每个文件，不递归嵌套子目录。
4. **LoadBootScripts 顺序**：ro.boot.init_rc 属性非空时只解析它指向的脚本。否则先解析 `/system/etc/init/hw/init.rc`，再依次解析 `/system/etc/init`、`/system_ext/etc/init`、`/vendor/etc/init`、`/odm/etc/init`、`/product/etc/init` 目录，同一目录内按文件名排序。厂商与 OEM 通过把自己的 rc 放进对应目录插入启动逻辑，而不是改主文件。
5. **late_import 兼容**：目录解析失败（如分区尚未挂载）时记入 late_import_paths 供后续补加载。该机制只服务 Android Q 及更早的兼容场景，system_ext 不走 late_import。
6. **解析产物与覆盖**：Service 实例存入 ServiceList，Action 实例存入 ActionManager。同名服务默认被拒绝，后声明的服务只有显式使用 `override` 且满足 APEX 与 Treble 边界等条件时才能替换已有定义。命令执行顺序由触发器与 action 的解析顺序决定。

语法细节以 AOSP `system/core/init/README.md` 为准。加载路径与 late_import 按 AAOS 13 `system/core/init/init.cpp` 的 LoadBootScripts 核对。

**Q3: [learning] [tags:系统启动] init 如何管理服务和动作的定义？**

rc 的解析产物落在四个类里：Service 与 Action 是"一条配置"的运行载体，ServiceList 与 ActionManager 是它们的登记表与执行调度器。弄清字段分工，才能解释服务重启、action 一次性执行、事件排队这些 init 行为。

1. **Service**：存服务声明与运行态——name_、classnames_、flags_（SVC_* 状态位）、pid_、time_started_、time_crashed_、crash_count_ 等。配置信息与创建后的运行信息在同一对象里，Reap 裁决与重启策略读的就是这些字段。
2. **ServiceList**：单例登记表，services_ 以 unique_ptr 向量持有全部 Service 实例，FindService 按名字或 pid 查找。另有 post_data_ 与 delayed_service_names_ 管理 /data 就绪后的服务更新与延迟启动名单。
3. **Action**：存 property_triggers_（键值 map）、event_trigger_（字符串）、commands_（命令序列）与 oneshot_。oneshot_ 为 true 表示该 action 的命令执行完后从登记表删除，用于一次性内置动作。它不是"子进程死后不重建"的开关——服务重启策略在 Service 的 flags 与 rc 的 oneshot 选项上。
4. **ActionManager**：actions_ 持有全部 Action 实例，event_queue_ 存到达的事件，current_executing_actions_ 存已匹配待执行的 action。ExecuteOneCommand 在这三者之间推进，匹配在锁内、执行在锁外。

定位 init 行为时按"配置条目 → 登记表 → 执行队列"三层找：服务不重启看 Service 的 flags 与 Reap，命令不执行看 ActionManager 的队列与触发器匹配。字段按 AAOS 13 service.h、service_list.h、action.h、action_manager.h 核对。文章（android-14.0.0_r9）把 Action 的 oneshot_ 误注为服务重启开关，已按源码纠正。

**Q4: [learning] [tags:系统启动] Android 13 的 early-init 到 boot 怎样衔接？**

init.cpp 先将 early-init、init 和正常启动的 late-init 入队。后续阶段主要由 system/core/rootdir/init.rc 的 late-init 动作显式触发。

1. **early-init 与 init**。准备基础目录和控制组，按脚本启动早期服务。
2. **early-fs → fs → post-fs → late-fs**。分步处理挂载前置条件、文件系统挂载和挂载后的准备，设备脚本可区分早期与延迟挂载。
3. **post-fs-data**。在数据分区可用后准备目录、装载持久属性，再触发 load_bpf_programs。
4. **zygote-start**。根据加密状态显式启动 Zygote，随后触发 firmware_mounts_complete、early-boot 和 boot。
5. **boot**。脚本中包含按类启动 hal 和 core 的动作。main 和 late_start 的批量启动还要检查 nonencrypted 事件，不能从 boot 名称直接推断。

**Q5: [learning] [tags:系统启动] init 的事件和属性触发器如何组合，命令按什么顺序执行？**

一个动作最多包含一个事件触发器，可附加多个属性条件。条件按逻辑与组合，命中后按解析顺序执行动作。

1. **事件加属性**。例如 `on boot && property:demo.ready=1` 只在处理 boot 事件时检查示例属性是否为 1。之后才改为 1 不会补发 boot。
2. **纯属性条件**。省去 boot 后，属性触发器启用时的初始检查以及后续相关属性变化都可触发匹配。
3. **顺序**。同一事件命中两个动作时，先完成前一个动作的全部命令，再执行后一个。init 可在命令之间处理其他事件，不会轮流执行这两个动作的命令。

**Q6: [learning] [tags:系统启动] Android 系统属性怎样读取和写入？**

读端通过共享属性区获取值，普通写请求经 Unix 域套接字提交给 init 的属性服务。读写两条路径的权限与成本不同。

1. **读取**。允许访问的进程映射对应属性区，经 Bionic 或上层接口查询，通常无需每次跨进程请求 init。
2. **写入**。属性服务检查调用者身份、属性上下文、类型和值约束。通过后更新属性区，并按需触发动作。
3. **控制消息**。ctl 前缀请求交给 init 管理服务，不能当作普通存储属性回读。服务状态应查 init.svc 对应条目。

**Q7: [learning] [tags:系统启动] setprop 后读不到预期值，怎样区分权限、只读和时序问题？**

先检查写入结果，再用目标进程的身份核对可见值，避免将写入失败与读取受限混为一谈。

1. **访问权限**。对照属性上下文、调用域和拒绝日志。能读取某项属性并不表示允许写入。
2. **写入约束**。ro 前缀属性一旦设定就不能按普通写入路径覆盖。还要检查属性名称、类型和值是否合法。
3. **时序**。对照属性文件加载、持久值恢复与后续写入时间。当前读取正确但重启后丢失时，检查持久化条件。

**Q8: [learning] [tags:系统启动] persist.* 属性是如何持久化的？**

`persist.*` 属性可由属性服务持久保存，Android 13 在 `/data` 准备好后加载已保存的值。加载之前，早期代码可能读到默认值、先前设置的值或空值，不能假定持久值已经恢复。

1. **恢复与写入**：Android 13 的 `load_persist_props` 在 `/data` 可用后触发加载。持久属性加载完成后，符合条件的 `persist.*` 更新才会写入持久存储。
2. **读取与触发**：持久值恢复前并不意味着属性一定不存在，`on property` 也不是只有恢复后才能触发。调用方应区分当前值和已恢复的持久值，并按需求等待合适的启动阶段。
3. **排障**：检查 `/data` 和持久属性加载状态、属性默认值，以及 SELinux 读写权限。直启动阶段的配置载体要结合所需时序和存储可用性选择。

依据：AAOS 13 `system/core/rootdir/init.rc` 和 `system/core/init/property_service.cpp`。

**Q9: [learning] [tags:系统启动] on property 触发器如何编排启动时序？**

init 在属性变化时匹配 `on property:<name>=<value>` 声明，满足条件的 action 进入队列。属性可作为启动条件，但不能代替服务自身的就绪与失败处理。`late_start` 的触发与 class 组成因 Android 版本和产品配置而异，FBE 设备不必等待用户解锁 CE 存储才启动完整框架。

1. **编排价值**：服务声明成 class，用属性触发批量启动，比在 rc 里硬编码先后关系更可组合。
2. **排障**：某类服务未启动时，先查所属 class 是否被 `class_start`、服务是否 disabled，以及相关触发条件是否满足。
3. **边界**：属性触发是启动编排手段，不是通用 IPC——高频通知应走 Binder 或 socket，而非刷属性。

**Q10: [learning] [tags:系统启动] init.rc 的 service 块还有哪些关键选项？**

service 选项决定单个进程的退出、重启和分组启动行为。`class_start`、`class_stop`、`class_reset` 则管理整组服务。排查时要分别判断服务自身策略和 class 操作的效果。

1. **critical**：服务在配置的崩溃窗口内反复退出时可触发 fatal 重启。Android 13 对应实现的默认窗口为 4 分钟，累计达到阈值后触发，具体阈值和开机完成前后的行为应以目标分支为准。支持 `window`、`target` 的新语法也需按目标 init 版本核实。
2. **oneshot**：进程退出后不自动重启。省略时按常驻服务的默认重启策略处理。
3. **disabled**：服务不随所属 class 的批量启动命令启动，仍可由显式 `start <name>` 拉起。bootanim 采用 `disabled` 与 `oneshot`，由 SurfaceFlinger 按需启动，窗口管理器在显示就绪后请求退出。
4. **身份和资源**：`user`、`group`、`seclabel` 设置进程身份与安全上下文，`socket` 声明由 init 创建并传递的 socket，`oom_score_adjust` 等选项控制资源策略。`onrestart` 声明重启时执行的命令。
5. **class 命令**：`class_start` 启动该类中可启动的服务。`class_stop` 停止并禁用该类服务。`class_reset` 停止该类服务但保留后续重新启动资格。
6. **版本演进**：`writepid` 已由 init 文档标记为过时，应按目标版本迁移到 `task_profiles`。Android 14 起相关 task profile 可作用于整个进程。`updatable` 允许 APEX 中的同名服务定义覆盖基础定义，并会延迟该服务直到 APEX 激活。
7. **排查入口**：`getprop | grep init.svc` 可查看服务状态属性。调试时可按目标分支支持情况使用 `init.svc_debug.no_fatal.<name>`，不要把调试属性留在量产配置中。

**Q11: [learning] [tags:系统启动] init 如何保证服务进程在资源配置完成后才执行？**

按 Android 13 的 Service::Start，父子进程通过管道同步，避免子进程先执行目标程序、父进程随后才建立资源约束。

1. 创建服务声明的套接字和同步管道，再创建子进程。
2. 子进程继承所需描述符，等待父进程发出放行信号。
3. 父进程准备进程组和控制组后通过管道通知子进程。
4. 子进程完成身份与执行环境设置，再执行目标程序。进程启动并不能证明它已经提供业务服务。

**Q12: [learning] [tags:系统启动] init 代建的 socket 是如何用的？**

Android 13 的 service 声明可以让 init 在启动服务时创建 `/dev/socket/` 下的 Unix 域 socket，并把描述符传给服务。这样 socket 的名称和权限可由 init 配置，服务无须自行创建同一个入口。

1. **创建与传递**：init 按 service 的 socket 声明创建入口并设置权限，通过继承的文件描述符和 `ANDROID_SOCKET_` 环境变量让服务取得它。native 服务可用 `android_get_control_socket` 获取描述符。
2. **监听条件**：`stream` 或 `seqpacket` 需要监听。声明带 `+listen` 时 init 同步执行监听，否则不能假定 init 已替服务监听，服务仍需按自身协议处理。
3. **排查时序**：socket 在服务启动时创建，并不保证任意更早的连接都会成功。连接失败或排队取决于入口是否创建、是否监听及服务状态，应结合实际 rc 声明与日志判断。

依据：AAOS 13 `system/core/init/README.md` 中的 service socket 选项。

**Q13: [learning] [tags:系统启动] init.rc 中 oneshot 服务退出后会发生什么？**

oneshot 的含义只有一句话：退出后不重启。AAOS13 `system/core/init/README.md` 对它的定义是 "Do not restart the service when it exits"。省略 oneshot 的服务退出后由 init 自动重启，两者的差别全在退出这一刻。

退出时的动作在 Reap 里完成（`service.cpp`）：代码先判断服务带 SVC_ONESHOT 且不处于 SVC_RESTART、SVC_RESET，满足则置 SVC_DISABLED，通知状态变为 stopped，然后直接返回，不进入重启分支。所以 oneshot 服务退出后进入 disabled 状态，后果有两个：

1. **不会被 class_start 拉起：**disabled 服务不随所属 class 的批量启动命令启动，之后只能显式 start 或 enable。
2. **例外是手动重启：**SVC_RESTART 和 SVC_RESET 被排除在置 disabled 的条件外，手动 restart 或 reset 过的服务退出时不置 disabled，因为重启意图是显式发出的。

典型用法是只该跑一次的任务。开机动画 bootanim 用 disabled 加 oneshot：SurfaceFlinger 按需拉起，放完退出即止，不该再被拉起。需要反复运行的服务不要用 oneshot，应配 restart_period 指定重启间隔（默认 5 秒），去掉 oneshot 并不能让它按需重启。

oneshot 标志还能在运行时切换：ctl.oneshot_on 和 ctl.oneshot_off 属性可打开或关闭指定服务的 oneshot，lazy HAL 按需实例化服务用的就是这个机制。

**Q14: [learning] [tags:系统启动] Service::Reap 如何决定服务停止、重启或触发系统恢复？**

Android 13 的 Service::Reap 在进程退出后清理资源，再结合服务标志、退出原因和崩溃记录决定后续动作。

1. 清理残留进程组和相关套接字。若设置 reboot_on_failure 且异常退出，可请求系统重启。
2. 按 oneshot、显式重启和重置状态更新禁用标志。已禁用或处于重置状态的服务停止，不进入普通重启分支。
3. 检查关键服务和可更新组件的重复退出计数。前者可能触发致命重启，后者可通过 sys.init.updatable_crashing 通知恢复组件。
4. 仍需重启时执行 onrestart 动作并进入等待重启状态，实际重新拉起由主循环调度。

**Q15: [learning] [tags:系统启动] init 对 critical 服务的“4 分钟 4 次”判定是如何实现的？**

Android 13 为 critical 服务维护退出计数与时间窗。开机完成后，窗口内退出超过 4 次（第 5 次）可触发 fatal。开机完成前也需超过 4 次，但不按窗口重置。实际重启目标和是否跳过 fatal 还受服务声明及调试配置影响。

1. **与 boot loop 的关系**：若每次开机都触发 critical 服务 fatal，设备可能形成反复重启，应结合实际退出次数与 init 日志判断。
2. **排障**：init 日志中 "critical process ... exiting" 与 "rebooting because critical process" 是直接证据。崩溃服务自身的 tombstone 说明根因。
3. **边界**：窗口和重启目标可由 `critical` 选项配置。非 critical 服务也可能因显式 `reboot_on_failure` 等策略触发设备重启。

**Q16: [learning] [tags:系统启动] vendor 分区的 init 脚本与属性是如何注入启动的？**

init 会加载 `/vendor/etc/init` 等目录中的厂商脚本，按相同的 rc 模型处理服务与触发器。**vendor_init 是受限的 init 子进程及其 SELinux 域**，用于限制厂商脚本对系统内部资源的访问，并非早期厂商属性加载机制的名称。

1. **命令执行**：来自 `/vendor` 的脚本中，大多数访问文件的内建命令会交给 `vendor_init` 子进程执行。启动或停止服务等影响 init 内部状态的命令仍由主 init 执行，并检查调用来源。
2. **属性与权限**：厂商属性由属性服务管理，读写权限受属性上下文和 SELinux 策略约束。脚本来源和命令类型共同决定权限边界。
3. **排障**：检查 rc 是否加载、命令执行上下文和 SELinux 拒绝。服务启动后还需检查它是否成功注册及 VINTF 声明是否匹配。

服务由哪个触发器启动取决于设备配置，不能假定所有厂商 HAL 都在 Zygote 之前启动。依据：Android Vendor init 文档及 AAOS 13 `system/core/init/subcontext.cpp`。
