# Android init 配置与服务

> init.rc、属性、服务声明、事件触发、服务恢复与 vendor init。 各题的平台版本与证据范围以题内说明为准。


**Q1: [learning] [tags:系统启动] init 的属性服务是怎么工作的？为什么系统里到处都在用属性？**

属性服务是 init 维护的系统级键值服务。启动时各分区的 prop 文件提供初始值，进程读取共享属性区，写入则经属性 socket 提交给 init，由 init 按 SELinux 策略校验并更新属性，再通知监听方。

1. **属性用途**：`ro.*` 表示启动后只读属性。`persist.*` 属性会持久化到 `/data` 并跨重启保留。`init.svc.<name>` 是服务状态投影。`ctl.*` 是发给 init 的控制命令，不是状态值。
2. **启动编排**：init 可把服务状态写入 `init.svc.*` 供进程读取，也可在属性变化时触发 rc 动作，例如 `on property:xxx=yyy`。组件因此能通过“设置属性—匹配动作”协调启动顺序，而不必彼此直接调用。
3. **完成信号**：Android Framework 在全局启动收尾时设置 `sys.boot_completed=1`。监听方可据此判断全局启动阶段到达，但它不代表每个用户的开机广播均已送达。
4. **权限与容量**：SELinux 控制哪些执行域能写哪些属性前缀。属性有长度和数量上限，不适合承载大块数据。
5. **为什么常驻 init**：init 是用户空间生命周期最长的进程，属性服务常驻于此才能为全生命周期提供稳定读写点。rc 的 property 触发器依赖属性变化回调，没有属性服务 init 就无法按属性编排启动。
6. **存取入口**：Java 层 SystemProperties.set/get（系统权限或编译期依赖的隐藏 API），shell 的 setprop/getprop，native 层 android::base::SetProperty/GetProperty。读取走共享内存，写入统一经属性 socket 交 init 校验。


**Q2: [learning] [tags:系统启动] .rc 文件怎么理解？**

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


**Q3: [learning] [tags:系统启动] init 是怎么把一个服务进程拉起来的？Service::Start 里有哪些容易忽略的细节？**

每个服务由 init fork 出子进程，再由子进程 exec 目标二进制。进程创建、cgroup 设置和 exec 之间有明确顺序：

1. fork 前，init 按服务声明创建 socket。
2. fork 后，子进程继承 socket fd 并等待父进程放行。
3. 父进程先把子进程加入 cgroup，再通过管道发送一个字节。
4. 子进程读到放行信号后才 exec 目标程序。

其中容易忽略的细节与设计如下：

1. **fd 继承传递**：环境变量 `ANDROID_SOCKET_<名字>` 传递 fd 编号，描述符本身通过 fork 继承。Zygote 接收应用创建请求的 socket 也是这样传入。无亲缘关系的进程间传 fd 要使用 `SCM_RIGHTS`。
2. **管道握手**：子进程 exec 前必须已进入 cgroup。父进程写一个字节、子进程读到后才继续，比轮询或延时更可靠地表达顺序约束。
3. **退出状态**：服务状态通过 `init.svc.<名字>` 属性汇报。服务退出后，init 将其交给 Reap 流程裁决。

fd 继承适用于有亲缘关系且 fork 顺序明确的进程树，不能替代无亲缘进程间的显式 fd 传递。


**Q4: [learning] [tags:系统启动] init.rc 的 service 块还有哪些关键选项？class_start/class_stop/class_reset 有什么区别？**

service 选项决定单个进程的退出、重启和分组启动行为。`class_start`、`class_stop`、`class_reset` 则管理整组服务。排查时要分别判断服务自身策略和 class 操作的效果。

1. **critical**：服务在配置的崩溃窗口内反复退出时可触发 fatal 重启。Android 13 对应实现的默认窗口为 4 分钟，累计达到阈值后触发，具体阈值和开机完成前后的行为应以目标分支为准。支持 `window`、`target` 的新语法也需按目标 init 版本核实。
2. **oneshot**：进程退出后不自动重启。省略时按常驻服务的默认重启策略处理。
3. **disabled**：服务不随所属 class 的批量启动命令启动，仍可由显式 `start <name>` 拉起。bootanim 采用 `disabled` 与 `oneshot`，由 SurfaceFlinger 按需启动，窗口管理器在显示就绪后请求退出。
4. **身份和资源**：`user`、`group`、`seclabel` 设置进程身份与安全上下文，`socket` 声明由 init 创建并传递的 socket，`oom_score_adjust` 等选项控制资源策略。`onrestart` 声明重启时执行的命令。
5. **class 命令**：`class_start` 启动该类中可启动的服务。`class_stop` 停止并禁用该类服务。`class_reset` 停止该类服务但保留后续重新启动资格。
6. **版本演进**：`writepid` 已由 init 文档标记为过时，应按目标版本迁移到 `task_profiles`。Android 14 起相关 task profile 可作用于整个进程。`updatable` 允许 APEX 中的同名服务定义覆盖基础定义，并会延迟该服务直到 APEX 激活。
7. **排查入口**：`getprop | grep init.svc` 可查看服务状态属性。调试时可按目标分支支持情况使用 `init.svc_debug.no_fatal.<name>`，不要把调试属性留在量产配置中。


**Q5: [learning] [tags:系统启动] 服务崩溃后 init 的 Reap 裁决按什么顺序处理？哪些情况会放大成整机重启？**

Reap 负责处理 init 已监督服务的退出，并按顺序决定清理、状态和重启动作：

1. **清理进程资源**：回收服务进程，处理残留进程组和非 persist socket。
2. **检查失败策略**：服务若声明 `reboot_on_failure` 且异常退出，按配置触发重启。
3. **决定服务后继状态**：oneshot 服务正常退出且非手动停止时可能进入 disabled，不能再随 class 自动启动。
4. **评估重启条件**：按服务状态、重启策略和关键服务阈值判断是否重新拉起或进入系统级处理。
5. **准备复活**：执行 rc 声明的 `onrestart` 命令，服务进入 RESTARTING 等待后续主循环重启。

Reap 会触发的系统级后果分三类，不能把“写入故障属性”和“立即重启”混为一谈：

1. **critical 服务**：Android 13 该路径的默认崩溃窗口为 4 分钟，计数超过 4（第 5 次）后可触发 fatal。重启目标由服务或产品配置决定，不一定是 bootloader。
2. **APEX 可更新组件进程**：相应崩溃计数超过门槛后可设置 `sys.init.updatable_crashing`，通知 apexd/update_verifier 处理。这与 critical 服务立即进入 fatal reboot 的路径不同。
3. 显式声明 `reboot_on_failure` 的服务异常退出：按配置直接触发重启。

服务状态由可组合的 SVC_* 位标志表示，而不是互斥枚举，因此 oneshot、disabled、critical 等状态可能并存。oneshot 服务正常退出后会进入 disabled，不会再被 `class_start` 拉起，需要显式 `start`。stop 后立即 start 时的 RESTART 中间态会跳过置 disabled 的步骤，否则服务可能无法重新启动。


**Q6: [learning] [tags:系统启动] Android Init Language 的语句模型是什么？LoadBootScripts 按什么顺序加载 rc？**

Android Init Language 有五种语句：Actions、Commands、Services、Options、Imports。文件以 section 组织：action 与 service 各自隐式声明一个 section，其后的命令或选项归属最近声明的 section。init 第二阶段的 LoadBootScripts 把全部 rc 解析成 Service 与 Action 两张表，加载顺序决定同名覆盖与命令排队顺序。

1. **Actions 与 Commands**：`on <trigger> [&& <trigger>]*` 声明一个 action，随后缩进行是它的命令序列。trigger 满足时 action 入待执行队列尾部，命令按序执行。`on early-init`、`on init`、`on fs`、`on post-fs-data`、`on boot` 是内置关键触发点。
2. **Services 与 Options**：`service <name> <pathname> [ <argument> ]*` 声明一个子进程，随后缩进行是 options，修饰服务运行的时间与方式（class、oneshot、socket 等）。
3. **Imports**：`import <path>` 引用其他配置文件，是独立 section 而不是 action 内的命令。path 为目录时解析其中每个文件，不递归嵌套子目录。
4. **LoadBootScripts 顺序**：ro.boot.init_rc 属性非空时只解析它指向的脚本。否则先解析 `/system/etc/init/hw/init.rc`，再依次解析 `/system/etc/init`、`/system_ext/etc/init`、`/vendor/etc/init`、`/odm/etc/init`、`/product/etc/init` 目录，同一目录内按文件名排序。厂商与 OEM 通过把自己的 rc 放进对应目录插入启动逻辑，而不是改主文件。
5. **late_import 兼容**：目录解析失败（如分区尚未挂载）时记入 late_import_paths 供后续补加载。该机制只服务 Android Q 及更早的兼容场景，system_ext 不走 late_import。
6. **解析产物与覆盖**：Service 实例存入 ServiceList，Action 实例存入 ActionManager。同名服务默认被拒绝，后声明的服务只有显式使用 `override` 且满足 APEX 与 Treble 边界等条件时才能替换已有定义。命令执行顺序由触发器与 action 的解析顺序决定。

语法细节以 AOSP `system/core/init/README.md` 为准。加载路径与 late_import 按 AAOS 13 `system/core/init/init.cpp` 的 LoadBootScripts 核对。


**Q7: [learning] [tags:系统启动] Action 的触发器怎样组合？命中同一事件的多个 Action 按什么顺序执行？**

一个 Action 可以有多个 property 触发器，但最多一个 event 触发器，多个触发器用 && 连接、须同时满足才入队。事件到来时，命中的 Action 按解析顺序追加到待执行队列尾部，命令随队列依次执行——因此同一触发器的多个 Action 的命令按文件顺序交错推进，而不是按触发器复杂度排序。

1. **组合语法**：`on boot && property:true=true` 表示 event 触发器 boot 与 property 触发器 true=true 同时成立。Android 13 使用 `property:名称=值`，值可使用 `*` 通配；不能把 `!=` 当作受支持的比较语法。event 触发器是命名事件字符串，如 boot、late-init。
2. **入队时机**：event 触发器经 QueueEventTrigger 入事件队列，property 触发器经属性变化回调 QueuePropertyChange 入队。匹配到的 action 追加到待执行队列尾部，不立即执行，已在队列中的 action 不重复入队。
3. **顺序示例**：rc 中依次写 `on boot`（setprop a 1、setprop b 2）、`on boot && property:true=true`（setprop c 1、setprop d 2）、`on boot`（setprop e 1、setprop f 2）。boot 发生且 true=true 时执行顺序为 a、b、c、d、e、f。true 不为 true 时为 a、b、e、f。示例中 a–f 是为观察顺序而设的占位属性名，值仅作标记，无实际语义。
4. **执行粒度**：队列中每个 action 的命令逐条执行，init 在相邻命令之间处理设备事件、属性设置与服务重启。长命令会推迟同队列后续 action 的命令。

排查"某条 rc 命令没执行"时，先核对触发器组合是否全部满足，再看它是否排在同事件其他 action 的长命令之后。组合规则与示例按 AOSP `system/core/init/README.md` 的 Actions 一节核对。


**Q8: [learning] [tags:系统启动] init 的 Service、ServiceList、Action、ActionManager 四个核心类各存什么？**

rc 的解析产物落在四个类里：Service 与 Action 是"一条配置"的运行载体，ServiceList 与 ActionManager 是它们的登记表与执行调度器。弄清字段分工，才能解释服务重启、action 一次性执行、事件排队这些 init 行为。

1. **Service**：存服务声明与运行态——name_、classnames_、flags_（SVC_* 状态位）、pid_、time_started_、time_crashed_、crash_count_ 等。配置信息与创建后的运行信息在同一对象里，Reap 裁决与重启策略读的就是这些字段。
2. **ServiceList**：单例登记表，services_ 以 unique_ptr 向量持有全部 Service 实例，FindService 按名字或 pid 查找。另有 post_data_ 与 delayed_service_names_ 管理 /data 就绪后的服务更新与延迟启动名单。
3. **Action**：存 property_triggers_（键值 map）、event_trigger_（字符串）、commands_（命令序列）与 oneshot_。oneshot_ 为 true 表示该 action 的命令执行完后从登记表删除，用于一次性内置动作。它不是"子进程死后不重建"的开关——服务重启策略在 Service 的 flags 与 rc 的 oneshot 选项上。
4. **ActionManager**：actions_ 持有全部 Action 实例，event_queue_ 存到达的事件，current_executing_actions_ 存已匹配待执行的 action。ExecuteOneCommand 在这三者之间推进，匹配在锁内、执行在锁外。

定位 init 行为时按"配置条目 → 登记表 → 执行队列"三层找：服务不重启看 Service 的 flags 与 Reap，命令不执行看 ActionManager 的队列与触发器匹配。字段按 AAOS 13 service.h、service_list.h、action.h、action_manager.h 核对。文章（android-14.0.0_r9）把 Action 的 oneshot_ 误注为服务重启开关，已按源码纠正。


**Q9: [learning] [tags:系统启动] init.rc 中 oneshot 服务退出后会发生什么？**

oneshot 的含义只有一句话：退出后不重启。AAOS13 `system/core/init/README.md` 对它的定义是 "Do not restart the service when it exits"。省略 oneshot 的服务退出后由 init 自动重启，两者的差别全在退出这一刻。

退出时的动作在 Reap 里完成（`service.cpp`）：代码先判断服务带 SVC_ONESHOT 且不处于 SVC_RESTART、SVC_RESET，满足则置 SVC_DISABLED，通知状态变为 stopped，然后直接返回，不进入重启分支。所以 oneshot 服务退出后进入 disabled 状态，后果有两个：

1. **不会被 class_start 拉起：**disabled 服务不随所属 class 的批量启动命令启动，之后只能显式 start 或 enable。
2. **例外是手动重启：**SVC_RESTART 和 SVC_RESET 被排除在置 disabled 的条件外，手动 restart 或 reset 过的服务退出时不置 disabled，因为重启意图是显式发出的。

典型用法是只该跑一次的任务。开机动画 bootanim 用 disabled 加 oneshot：SurfaceFlinger 按需拉起，放完退出即止，不该再被拉起。需要反复运行的服务不要用 oneshot，应配 restart_period 指定重启间隔（默认 5 秒），去掉 oneshot 并不能让它按需重启。

oneshot 标志还能在运行时切换：ctl.oneshot_on 和 ctl.oneshot_off 属性可打开或关闭指定服务的 oneshot，lazy HAL 按需实例化服务用的就是这个机制。


**Q10: [learning] [tags:系统启动] init 对 critical 服务的“4 分钟 4 次”判定是怎么实现的？进入重启前后发生什么？**

Android 13 为 critical 服务维护退出计数与时间窗。开机完成后，窗口内退出超过 4 次（第 5 次）可触发 fatal；开机完成前也需超过 4 次，但不按窗口重置。实际重启目标和是否跳过 fatal 还受服务声明及调试配置影响。

1. **与 boot loop 的关系**：若每次开机都触发 critical 服务 fatal，设备可能形成反复重启，应结合实际退出次数与 init 日志判断。
2. **排障**：init 日志中 "critical process ... exiting" 与 "rebooting because critical process" 是直接证据。崩溃服务自身的 tombstone 说明根因。
3. **边界**：窗口和重启目标可由 `critical` 选项配置。非 critical 服务也可能因显式 `reboot_on_failure` 等策略触发设备重启。


**Q11: [learning] [tags:系统启动] 属性服务（property service）是怎么实现的？谁能写哪些属性由什么决定？**

属性是 init 维护的一块共享内存区域（属性域）加一个 Unix 域 socket 服务：读取方直接 mmap 共享内存零拷贝读取。写入方（任何进程）把写请求发到 init 的属性 socket，由 init 校验后统一写内存并持久化。权限模型由 SELinux 决定——每个属性前缀对应可写的域（`ctl.*` 控制命令、`ro.` 不可改、`persist.*` 落盘、vendor 前缀归 vendor 域），策略不允许时写入被静默拒绝。

1. **实现意义**：属性是“启动期的进程间消息总线”，on property 触发器全部依赖 init 作为唯一写入点。
2. **排障**：“setProperty 不生效”先区分三种失败：SELinux 拒绝（avc 日志）、前缀权限不符、属性根本不存在（`ro.` 误当可写）。
3. **边界**：persist 属性的落盘与开机恢复是独立机制，见本册 persist 题。


**Q12: [learning] [tags:系统启动] on property 触发器如何编排启动时序？late_start 为什么是经典案例？**

init 在属性变化时匹配 `on property:<name>=<value>` 声明，满足条件的 action 进入队列。属性可作为启动条件，但不能代替服务自身的就绪与失败处理。`late_start` 的触发与 class 组成因 Android 版本和产品配置而异，FBE 设备不必等待用户解锁 CE 存储才启动完整框架。

1. **编排价值**：服务声明成 class，用属性触发批量启动，比在 rc 里硬编码先后关系更可组合。
2. **排障**：某类服务未启动时，先查所属 class 是否被 `class_start`、服务是否 disabled，以及相关触发条件是否满足。
3. **边界**：属性触发是启动编排手段，不是通用 IPC——高频通知应走 Binder 或 socket，而非刷属性。


**Q13: [learning] [tags:系统启动] vendor 分区的 init 脚本与属性是怎么注入启动的？vendor_init 是什么？**

init 会加载 `/vendor/etc/init` 等目录中的厂商脚本，按相同的 rc 模型处理服务与触发器。**vendor_init 是受限的 init 子进程及其 SELinux 域**，用于限制厂商脚本对系统内部资源的访问，并非早期厂商属性加载机制的名称。

1. **命令执行**：来自 `/vendor` 的脚本中，大多数访问文件的内建命令会交给 `vendor_init` 子进程执行。启动或停止服务等影响 init 内部状态的命令仍由主 init 执行，并检查调用来源。
2. **属性与权限**：厂商属性由属性服务管理，读写权限受属性上下文和 SELinux 策略约束。脚本来源和命令类型共同决定权限边界。
3. **排障**：检查 rc 是否加载、命令执行上下文和 SELinux 拒绝。服务启动后还需检查它是否成功注册及 VINTF 声明是否匹配。

服务由哪个触发器启动取决于设备配置，不能假定所有厂商 HAL 都在 Zygote 之前启动。依据：Android Vendor init 文档及 AAOS 13 `system/core/init/subcontext.cpp`。


**Q14: [learning] [tags:系统启动] init 的关键触发阶段（early-init → boot）各对应什么动作？**

init 的内置触发器构成启动的“主干时间轴”，rc 里所有 action 都挂在这些阶段上：

1. **early-init**：最早的准备，如设置 cgroup、初始化第一部分目录。
2. **init**：基础环境与 core 早期动作。
3. **fs**：按 fstab 挂载分区相关动作（配合 first stage 的早期挂载语义）。
4. **post-fs**：分区就绪后的目录与链接整理。
5. **late-fs**：挂载 /data 的前置阶段（加密设备在此等待密钥准备）。
6. **post-fs-data**：/data 可用后，创建数据目录、装载 persist 属性、启动依赖数据的服务。
7. **zygote-start**：Android 13 的对应动作按加密状态条件显式执行 `start zygote` 等命令；具体配置依设备版本而变。
8. **boot**：启动收尾的非关键服务与剩余 class（late_start 语义在该阶段补齐）。

把卡点定位到“某个阶段”是开机排障的第一步：读 init 日志的 "processing action (early-init)" 等行即可画出时间轴。


**Q15: [learning] [tags:系统启动] persist.* 属性是怎么持久化的？开机后什么时候恢复可用？**

`persist.*` 属性可由属性服务持久保存，Android 13 在 `/data` 准备好后加载已保存的值。加载之前，早期代码可能读到默认值、先前设置的值或空值，不能假定持久值已经恢复。

1. **恢复与写入**：Android 13 的 `load_persist_props` 在 `/data` 可用后触发加载。持久属性加载完成后，符合条件的 `persist.*` 更新才会写入持久存储。
2. **读取与触发**：持久值恢复前并不意味着属性一定不存在，`on property` 也不是只有恢复后才能触发。调用方应区分当前值和已恢复的持久值，并按需求等待合适的启动阶段。
3. **排障**：检查 `/data` 和持久属性加载状态、属性默认值，以及 SELinux 读写权限。直启动阶段的配置载体要结合所需时序和存储可用性选择。

依据：AAOS 13 `system/core/rootdir/init.rc` 和 `system/core/init/property_service.cpp`。


**Q16: [learning] [tags:系统启动] init 代建的 socket 是怎么用的？为什么很多守护进程的通信入口由 init 创建？**

Android 13 的 service 声明可以让 init 在启动服务时创建 `/dev/socket/` 下的 Unix 域 socket，并把描述符传给服务。这样 socket 的名称和权限可由 init 配置，服务无须自行创建同一个入口。

1. **创建与传递**：init 按 service 的 socket 声明创建入口并设置权限，通过继承的文件描述符和 `ANDROID_SOCKET_` 环境变量让服务取得它。native 服务可用 `android_get_control_socket` 获取描述符。
2. **监听条件**：`stream` 或 `seqpacket` 需要监听。声明带 `+listen` 时 init 同步执行监听，否则不能假定 init 已替服务监听，服务仍需按自身协议处理。
3. **排查时序**：socket 在服务启动时创建，并不保证任意更早的连接都会成功。连接失败或排队取决于入口是否创建、是否监听及服务状态，应结合实际 rc 声明与日志判断。

依据：AAOS 13 `system/core/init/README.md` 中的 service socket 选项。
