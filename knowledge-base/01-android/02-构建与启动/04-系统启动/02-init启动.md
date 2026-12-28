# 第 22 章　init 启动

[上一章](01-启动链.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-init配置.md)

## 第1节　内核到首个用户进程

**Q1: [learning] [tags:init] Android init 负责什么？**

init 作为 PID 1，负责建立用户空间环境并管理由它启动的服务。按 Android 13 的实现，可分为四类职责。

1. 早期挂载文件系统、准备设备和加载访问控制策略。
2. 解析 rc 中的服务和动作定义，按事件和属性触发命令。
3. 维护共享系统属性，校验写入请求并通知相关动作。
4. 回收终止的子进程，按服务策略决定清理、重启或报告故障。普通应用进程的启动与恢复另由框架和 Zygote 协作。

**Q2: [done] ramdisk、initramfs 和 rootfs 有何区别？**

在 Android 首阶段启动中，ramdisk 与 initramfs 是同一份早期文件归档的两个名字，rootfs 是归档解包进去的初始根文件系统：

1. **ramdisk**：Android 交付侧叫法，指 bootloader 加载、由启动镜像提供的归档，含首阶段 init 等。与早期 Linux 内存块设备 ramdisk 同名异实。
2. **initramfs**：内核解包侧叫法，指同一份归档，通常 cpio 格式、可压缩，还可含设备节点、配置、工具和共享库。归档本身不是运行中的根文件系统。
3. **rootfs**：内核常驻的内存文件系统（ramfs/tmpfs 实例），解包后的文件落在其中，内核据此执行 `/init`。

首阶段 ramdisk 的启动链路：bootloader 加载内核和 ramdisk → 内核解包到 rootfs → 执行 `/init` 启动 PID 1 → init 加载模块、挂载系统分区 → exec 接力后续 init，PID 保持 1。这样 init 不必依赖尚未挂载的分区。

`/init` 并非必然入口：AAOS 13 内核默认以它为候选，`rdinit=` 可改指其他早期入口（`common/init/main.c`）。

**Q3: [learning] 启动时 PID 0、1、2 各做什么？**

内核在建立用户空间前就创建了 PID 1 和 PID 2。两者都源于启动 CPU 的初始任务，后续职责不同。

1. **PID 0**：初始任务执行内核初始化，随后成为启动 CPU 的空闲任务。
2. **PID 1**：rest_init 先创建执行 kernel_init 的任务，确保它取得编号 1。随后装载用户空间 init，进程编号不变。
3. **PID 2**：kthreadd 负责后续内核线程的创建请求。kernel_init 等待它就绪后继续初始化，避免过早依赖尚不存在的线程管理者。依据为 AAOS 13 内核 common/init/main.c。

**Q4: [done] [tags:init] init 进程的入口是什么，是如何拉起的？**

ramdisk 的 `/init` 是可执行文件，不是进程。内核创建 PID 1 的 `kernel_init` 内核线程后，通过 `kernel_execve("/init")` 装载它。执行切到 ELF 入口 `_start` 时，同一个 PID 1 才开始运行用户态 init。Bionic 初始化后再调用 C++ `main()`。这是转换已有任务，不是 `fork` 新进程。

1. **首阶段如何接力：**独立 ramdisk 布局下，`/init` 是静态链接的 `init_first_stage`。程序从 `_start` 经 Bionic 初始化，进入 `first_stage_main.cpp` 的 `main()`。挂载系统分区后，它通过 `execv` 执行 `/system/bin/init`，并传入 `selinux_setup`。

2. **系统 init 如何构建：**`system/core/init/Android.bp` 将 `main.cpp` 编入 `init_second_stage` 模块，并链接 `libinit`。`stem: "init"` 将产物命名为 `init`。若省略，文件名默认取模块名 `init_second_stage`。产物安装到 `/system/bin/init`。启动时，动态链接器先装载依赖，再进入程序的 `_start`，由 Bionic 调用 `main.cpp` 中的 `main()`。

3. **main() 如何分流阶段：**`main()` 收到 `selinux_setup` 时调用 `SetupSelinux()`。SELinux 初始化完成后，再通过 `execv` 传入 `second_stage`，进入 `SecondStageMain()`。`execv` 替换 PID 1 的程序映像，不创建新进程。System-as-root 布局下，`/init` 可指向 `/system/bin/init`，无阶段参数时直接进入 `FirstStageMain()`。

## 第2节　早期运行环境

**Q5: [learning] [tags:系统启动] 早期 /init 能使用哪些资源？**

以独立 ramdisk 启动为例，此时具备运行首阶段程序的条件，完整 Android 环境尚未建立。

1. **已可用**：内核已有调度、内存管理和初始化完成的内建驱动，初始根文件系统中已有解包出的程序和启动文件。
2. **待挂载**：init 还需建立 /dev、/proc、/sys 等接口，随后才能从对应路径读取内核信息并准备系统分区。
3. **待初始化**：Android 的 SELinux 策略、系统属性服务与 rc 动作调度都尚未完成，不能按正常运行期的属性值和服务状态分析这一时刻。

**Q6: [learning] 启动前后的 /init 是同一个文件吗？**

不一定。AAOS 13 的两个 Soong 模块都能生成名为 init 的文件，切换根目录后，同一路径还可能指向另一个对象。

1. **早期文件**：init_first_stage 生成静态程序，随初始内存盘交付。核对首阶段实现要查看对应启动镜像的 ramdisk。
2. **系统文件**：init_second_stage 安装为 /system/bin/init，完成策略装载并进入常驻阶段。
3. **现场核对**：检查当前根挂载和 /init 的链接目标，在权限允许时查看 /proc/1/exe。当前文件只能说明当前映像，无法直接还原启动前的根目录。

**Q7: [learning] [tags:系统启动] PID 1 为什么要执行两次 execv？**

在独立 ramdisk 的典型路径上，第一次 exec 从首阶段程序进入系统分区的策略装载入口，第二次在装载策略后进入常规 init 域。两次都替换进程映像并保留 PID 1。

链路（Android 13 批注）：

1. **FirstStageMain**：挂载 `/dev`、`/proc`、`/sys` 与设备节点，调用 LoadKernelModules 加载 vendor 内核模块，再由 DoFirstStageMount 按 fstab 挂载 system/vendor 等只读分区。
2. `execv("/system/bin/init", …)` 传入 `selinux_setup` 与 SetupSelinux：读取并装载 sepolicy，完成必要的标签与 enforcing 设置。
3. `execv("/system/bin/init", …)` 传入 `second_stage` 与 SecondStageMain：执行 PropertyInit 与 SelinuxRestoreContext，建立 epoll、signalfd、属性 socket 等事件源，解析 rc 后进入常驻主循环。

三个阶段通过 `execv` 接力，因此全局变量与静态状态不会从前一阶段自动带到后一阶段。跨阶段数据可通过环境变量（如 `INIT_AVB_VERSION`）或文件传递。exec 接力适合需要程序映像或安全域边界的阶段划分。若只是逻辑分层，函数调用更简单，也更容易调试。

**Q8: [learning] [tags:init] 第一阶段 init 做了什么？**

按 AAOS 13 的 first_stage_init.cpp，FirstStageMain 先建立最小运行环境，再准备块设备、挂载系统分区，最后交给 SELinux 初始化。

1. **基础环境**：清理环境变量，设置路径和权限掩码。日志可用前暂存关键系统调用的错误，建立日志后统一报告。
2. **伪文件系统**：挂载 /dev、/proc、/sys 等，创建设备节点，接通内核日志。
3. **驱动**：LoadKernelModules 加载早期挂载所需模块，避免等待尚无驱动的存储设备。
4. **根目录与挂载**：若 ForceNormalBoot 要求从恢复内存盘进入正常系统，先切换到 /first_stage_ramdisk，再执行 DoFirstStageMount 准备映射、校验和挂载。
5. **接力**：执行 /system/bin/init 并传入 selinux_setup。此时尚未进入常驻的 rc 动作调度。

## 第3节　设备节点与事件

**Q9: [learning] /dev、/proc、/sys 各提供什么？**

这三个伪文件系统把内核维护的设备、进程和设备模型状态呈现为文件接口，内容不按普通磁盘文件方式保存。init 第一阶段挂载它们，是为了让后续初始化能够读取启动状态、发现设备节点并访问内核设备模型。

1. `/dev`：设备节点。字符设备和块设备节点包含主设备号与次设备号。打开节点后，内核据此路由到相应驱动。Android 的 `/dev` 通常由 tmpfs 承载。
    1. ueventd 根据内核事件和规则创建、配置大部分设备节点。
    2. init 与其他系统服务也可创建特定节点或符号链接，因此不是所有节点都只能由 ueventd 创建。
2. `/proc`：进程和内核运行状态。
    1. `/proc/<pid>/` 为每个进程提供状态目录。
    2. `meminfo`、`cpuinfo` 等文件报告资源信息，`/proc/sys` 提供 sysctl 参数接口。
    3. init 会读取 `/proc/cmdline` 中的内核启动参数，例如 `androidboot.mode=charger`，据此选择启动路径。
3. `/sys`：内核设备模型。
    1. `/sys/devices` 展示设备本体，`/sys/class` 按设备类别聚合，`/sys/module` 列出已加载模块。
    2. 设备目录下的 `uevent` 文件可用于重放设备事件。
    3. 向 `/sys/power/state` 写入支持的值可请求系统休眠。

init 在第一阶段挂载这些文件系统。`/dev` 的大部分设备节点随后由 ueventd 补齐。

**Q10: [learning] [tags:init] Android 13 如何建立 /dev 节点？**

Android 13 的 first_stage_init.cpp 显式将 tmpfs 挂到 /dev，分阶段创建节点。仅凭 CONFIG_DEVTMPFS_MOUNT 无法判断实际使用的文件系统。

1. **早期必需节点**：init 主动创建 kmsg、null 等节点，在常驻设备管理服务启动前提供基础输入输出。
2. **挂载所需节点**：首阶段根据设备事件准备所需块设备和符号链接，避免依赖尚未启动的常驻服务。
3. **常规设备**：ueventd 接手冷启动补齐和热插拔，按规则设置路径、属主、权限和标签。排查时应区分驱动未注册与节点未生成。

**Q11: [learning] [tags:系统启动] ueventd 如何创建设备节点？**

ueventd 是 init 同一二进制的另一种运行形态，主要职责是监听内核 uevent，并按规则创建和配置大部分设备节点。Android 的 `/dev` 通常由 tmpfs 承载，但并非每个节点都只能由 ueventd 创建，启动脚本和其他系统服务也可建立特定节点或符号链接。

机制：

1. **事件来源**：内核在设备注册或移除时发出 uevent，携带设备路径、主次设备号和子系统等信息。ueventd 通过 netlink socket 接收事件。
2. **冷插拔补齐**：内核早于 ueventd 启动，部分设备事件可能在 ueventd 监听前已经发出。ueventd 启动后遍历 `/sys` 并重放 uevent（coldboot），补齐这些设备的规则处理。
3. **权限规则**：ueventd.rc 规则声明设备路径、属主、组和权限位。例如 `/dev/binder` 可配置为 root 所有、binder 组、权限 `0660`。

创建设备节点的前提是驱动已注册。遇到节点缺失时，应区分驱动未加载或未匹配，与 ueventd 未按规则创建节点这两类原因。

## 第4节　安全策略与进程域

**Q12: [learning] init 如何装载 SELinux 策略？**

Android 13 的 init 在分离策略设备上优先使用匹配的预编译策略，无法复用时尝试用 secilc 合成。最终向内核装载的是一份二进制策略。

1. **预编译策略校验**：AOSP 通过 plat、system_ext、product、apex 等来源的哈希对，确认预编译产物与当前分区一致。哈希应同时存在或同时缺失。只有一侧存在也视为不一致，转入回退流程。
2. **现场编译**：`secilc` 按目标分支要求组合输入文件。vendor 侧必需文件缺失会导致编译失败。product、system_ext、odm、apex 等可选输入缺失时可按分支规则跳过。临时产物放在 `/dev` tmpfs，用完后 unlink，因此现场编译问题主要靠启动日志排查。
3. **非 Treble 设备**：较旧的非 Treble 配置可直接使用 monolithic `/sepolicy`，不走 Treble CIL 汇编路径。
4. **版本兼容**：平台策略 mapping 版本依据 vendor 声明的 `plat_sepolicy_vers.txt`。新平台据此维持旧 vendor 策略所依赖的语义，vendor 无须随每次平台升级都重编策略。
5. **切换 enforcing 前的顺序**：`restorecon /dev/selinux` 必须在切换 enforcing 之前完成。进入 enforcing 后，执行域不一定还拥有修改这些文件标签的权限。
6. **OTA 与 snapuserd**：OTA 场景要按目标分支的五步启动编排读取策略，并在杀死 snapuserd 之前完成读取。否则策略装载后 snapuserd 每次读取 `/system` 都可能触发 AVC 审计，杀死 snapuserd 后又会失去读取 `/system` 的路径。
7. **APEX 与调试覆盖**：APEX 可更新策略用于增量强化。验签或解包失败时回退到 system 自带版本。userdebug 调试策略还要求 `INIT_FORCE_DEBUGGABLE` 环境变量与设备解锁两个条件同时满足，量产锁定设备没有该策略替换路径。

具体哈希文件集合、可选 CIL 输入和 OTA 阶段顺序受 Android 分支影响，排查时应对照设备对应的 init 源码与启动日志。

**Q13: [learning] [tags:系统启动] 装载策略后为何要重新执行 init？**

按 Android 13 的 selinux.cpp，装载策略后还要让常驻 init 以正确的文件标签和执行域启动。

1. 首阶段已经准备 SELinux 文件系统接口，SetupSelinux 读取并装载策略，设置相应的执行模式。
2. 对 /system/bin/init 恢复正确的文件安全标签，为后续执行时的域转换提供条件。
3. 带 second_stage 参数重新执行系统 init。若有策略加载完成日志却未进入第二阶段，继续查文件标签、域转换和执行失败记录。

**Q14: [learning] [tags:系统启动] 启动期间 SELinux 域如何切换？**

Android 13 常规启动时，初始进程在安全策略生效后重新执行系统 init，进入 init 域。后续服务的进程域取决于可执行文件标签、域转换规则和服务声明。

以一个能启动但无法访问设备节点的服务为例。先用 `ps -AZ` 核对服务进程的安全上下文，再用 `ls -Z` 查看实际可执行文件及目标节点的标签。前者显示当前进程域，后者显示文件对象的安全上下文。

若进程没有进入预期域，追查启动脚本、执行路径和转换规则。若域正确，继续对照拒绝记录中的源域、目标类型和具体操作。启动后的快照无法单独还原早期域切换顺序。

## 第5节　第二阶段与事件循环

**Q15: [learning] [tags:系统启动] 第二阶段 init 按什么顺序执行？**

按 AAOS 13 的 init.cpp，SecondStageMain 先初始化运行环境，再加载脚本并将启动事件入队。启动动作由常驻循环推进。

1. PropertyInit 建立属性环境，按策略修复早期对象标签。
2. 建立 epoll，注册信号处理和属性服务等事件来源。
3. LoadBootScripts 解析各分区脚本，建立服务和动作登记表。
4. 将 early-init、init 和正常启动的 late-init 等事件按顺序入队。充电模式可改走 charger。
5. 进入循环执行命令，处理服务退出和重启。最后一条动作日志只指示排查范围，仍需核对具体命令是否返回。

区分解析 rc、触发动作和服务进程就绪。看到服务定义只能证明配置已被读取，依赖方仍需等待实际注册或就绪信号。

**Q16: [learning] init 如何找到各分区的 rc 文件？**

Android 13 默认由 `LoadBootScripts` 先解析 `/system/etc/init/hw/init.rc` 及其导入项，再解析 system、system_ext、vendor、odm、product 下的 `etc/init`。指定自定义启动脚本时要另查入口。

新增车载守护进程时，沿 `Android.bp` 的 `init_rc`、目标分区暂存文件、镜像和设备实际文件逐层核对。可执行文件存在并不能证明 rc 已安装。文件已在设备上时，再查 init 的解析失败、重复服务名和覆盖声明。

解析成功只把定义加入管理器，执行还取决于事件、属性和 class。依据为 `system/core/init/init.cpp` 和 `parser.cpp`。

**Q17: [learning] init 第二阶段如何交替处理命令和事件？**

Android 13 的 init 主循环使用 epoll 等待事件，每轮至多推进一条普通命令，使子进程退出、关机请求和服务重启有机会得到处理。

1. **先查关机**：主循环优先检查关机标志，再判断当前是否需要暂停普通命令。
2. **匹配动作**：当前动作队列为空时，ActionManager 从事件队列取事件，按注册顺序收集匹配动作。
3. **推进命令**：ExecuteOneCommand 在锁外执行队首动作的一条命令。该动作完成后才轮到下一动作，单条阻塞命令仍会拖慢循环。
4. **等待或继续**：还有命令时可立即进入下一轮，否则依据事件和服务重启期限等待。wait_for_prop 或同步 exec 暂停普通命令，但不会停止全部事件处理。

**Q18: [learning] [tags:系统启动] init 怎样回收子进程？**

Android 13 的 init 用 signalfd 将 SIGCHLD 接入 epoll，收到通知后循环检查已退出的子进程。一次通知可能对应多个子进程退出。

1. **接收**：InstallSignalFdHandler 屏蔽相应信号并注册 signalfd，主循环在普通执行上下文处理退出事件。
2. **查看**：ReapOneProcess 用 waitid 的非阻塞和暂不回收选项取得退出信息，避免在进程组清理期间过早释放进程编号。
3. **处理**：按进程编号查找登记的 Service，存在时调用 Service::Reap 清理资源并判断后续动作，未登记进程不进入服务重启逻辑。
4. **回收**：最后由 waitpid 回收，再继续检查其他已退出子进程，避免遗留僵尸。依据为 init.cpp 和 sigchld_handler.cpp。

## 第6节　基础服务与脚本冲突

**Q19: [learning] [tags:系统启动] init 何时启动 servicemanager？**

Android 13 的 `system/core/rootdir/init.rc` 在 `on init` 中显式执行 `start servicemanager`。`servicemanager.rc` 定义程序路径、身份和 `class core`，仅凭所属 class 无法推断实际启动时刻。

`frameworks/native/cmds/servicemanager/main.cpp` 打开 Binder 驱动、设置上下文对象、申请成为上下文管理者，再进入事件循环。客户端按名字查询时得到 Binder 引用，后续业务请求通常直接发给目标对象。

排查时依次看 init 是否成功拉起进程、是否取得上下文管理者身份、服务注册是否成功、调用方是否有 find 权限。已持有的 Binder 引用和匿名回调无需每次按名查询。

**Q20: [learning] [tags:系统启动] vold 在启动时负责什么？**

卷管理守护进程 vold 负责存储卷管理，并参与数据分区的检查点和加密密钥准备。Android 13 的 `system/core/rootdir/init.rc` 在 `early-fs` 阶段显式启动它。

采用文件级加密（File-Based Encryption，FBE）的设备要区分三件事。`/data` 已挂载说明文件系统可以访问，设备加密存储可用说明启动早期数据已有读取条件，用户凭据加密存储还要等对应用户解锁。

若所有用户都异常，先查挂载和密钥准备记录。若只有切换用户后失败，核对实际访问目录、用户身份和解锁状态。进程已经运行不能证明任意用户目录都可读。

**Q21: [learning] 同名 init 服务为何没被覆盖？**

Android 13 中，同名声明能否替换原服务取决于解析顺序和后来声明的 `override` 选项。新脚本出现在镜像中，不能证明它的定义被采用。

假设同一 system 分区的两份脚本都声明 `service vehicle_statusd`，但可执行路径不同。固定其他配置，比较后解析的声明是否带 `override`。

1. **没有覆盖选项**：ServiceParser::EndSection 已找到同名服务时，拒绝重复定义。查解析错误中的名称和脚本位置。
2. **显式覆盖**：若该分支允许覆盖，先移除旧定义，再登记新服务。两项服务的解析子上下文不同时会拒绝跨界覆盖。来自 APEX 的声明还要求原服务允许更新。后续按新声明核对路径、服务类和启动条件。覆盖声明本身不会把已运行的进程替换掉。

从本次启动的导入和解析顺序查起，再对照实际进程的 `/proc/<pid>/exe`。若两份脚本的服务名不同，只是发布了同一个 Binder 实例，继续查服务注册冲突。依据为 `system/core/init/service_parser.cpp` 和 `system/core/init/README.md`。
