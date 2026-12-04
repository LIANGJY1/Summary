# 第 4 章 进程与 init：从 PID 1 到应用进程的启动与监管

前三章搭好了全书“空间轴”的静态舞台：物理存储被划成块设备与分区（第 1 章），分区内部由文件系统组织出目录和文件（第 2 章），挂载再把多个分区拼成统一目录树（第 3 章）。但这些动作都不会自动发生——把 `super` 映射成 `dm-0`、按 `fstab` 挂载分区、拉起车机 VHAL 与框架服务，都必须由某个正在运行的程序去执行。

在车机调试现场，你一定遇到过两个令人费解的现象：一是用 `adb shell kill -9` 强杀 `audioserver` 或 `zygote`，一眨眼它又换个 PID 复活了；二是某个底层核心服务连续崩溃四次后，整台车机竟然直接重启进了 bootloader 模式。背后操控这一切的“幕后总管”正是 PID 1 —— `init`。作为第一卷“基础篇”的收官之章，本章将贯通从内核交接给 PID 1，到 `.rc` 编排、`fork + exec` 监管，再到 `zygote` 孵化应用进程的完整机制。

---

## 4.1 进程树、身份凭证与 PID 1 的不可替代性

**程序（program）是磁盘上静态的可执行文件，进程（process）是它被加载进内存、正在执行的动态实例。** 每个进程拥有全局唯一的进程号（**PID**）、启动它的父进程号（**PPID**）以及决定权限边界的身份凭证（**UID/GID**）。内核通过伪文件系统 `/proc/<PID>/status` 实时暴露这些属性（`/proc/self` 永远指向读取者自身）：

```bash
ps -eo pid,ppid,comm --sort=pid | head -5
grep -E '^(Name|Pid|PPid|Uid|Gid):' /proc/self/status
```

```text
  PID  PPID COMMAND
    1     0 systemd          # Linux 桌面是 systemd，Android 上是 init
    2     0 kthreadd         # 内核线程总管
    3     2 pool_workqueue_release
...
Name:   grep   | Pid: 1468413 | PPid: 1468383 | Uid: 1000 | Gid: 1000
```

所有用户态进程通过父子关系连成一棵以 **PID 1** 为根的进程树。为什么操作系统必须设立一个永不退出的 PID 1 总管？核心原因在于**进程生命周期回收**：子进程退出后，必须由父进程回收其退出状态（否则沦为僵尸进程）；如果父进程先于子进程死亡，子进程就成为“孤儿”，必须由 PID 1 兜底收养并回收资源。正因如此，**PID 1 绝对不能退出——它一旦异常终止，内核会直接触发 `panic` 停机**。

### 内核如何把接力棒交给用户态 `/init`

在 Linux 5.15.41 内核启动尾声，内核先创建出拿到 PID 1 的内核线程执行 `kernel_init`（`K:init/main.c:695-700`）。在 `kernel_init_freeable` 中，内核会先检查 ramdisk 里是否存在 `/init`（`K:init/main.c:1624-1636`）：

```c
if (init_eaccess(ramdisk_execute_command) != 0) {
    ramdisk_execute_command = NULL;
    prepare_namespace();
}
```

因为 Android 的 ramdisk 中始终自带 `/init`，内核会跳过传统的 `prepare_namespace()` 挂根分支，随后在 `kernel_init` 尾部按优先级依次尝试 `run_init_process`（首选默认值 `ramdisk_execute_command = "/init"`，最后兜底 `/sbin/init`、`/bin/sh`，全部失败则 `panic`，`K:init/main.c:163-164, 1503-1574`）。`run_init_process` 最终调用 `kernel_execve`（`K:init/main.c:1428-1441`），将 PID 1 的内核线程原地替换为用户态的 `init` 程序——控制权从此正式移交用户态。

---

## 4.2 Android `init` 的多阶段入口与 `.rc` 声明式编排

普通 Linux 发行版常用 `systemd` 作为 PID 1，而 Android 自行实现了更轻量、面向嵌入式与移动安全的 `init`（源码位于 `system/core/init/`）。有趣的是，**同一个 `init` 可执行文件在开机过程中会以不同身份被调用多次**。看 `system/core/init/main.cpp:53-83` 的入口分派逻辑：

```cpp
int main(int argc, char** argv) {
    setpriority(PRIO_PROCESS, 0, -20);
    if (!strcmp(basename(argv[0]), "ueventd")) {
        return ueventd_main(argc, argv);          // 负责 /dev 设备节点与 by-name 链接
    }
    if (argc > 1) {
        if (!strcmp(argv[1], "subcontext"))    return SubcontextMain(...);
        if (!strcmp(argv[1], "selinux_setup")) return SetupSelinux(argv);
        if (!strcmp(argv[1], "second_stage"))  return SecondStageMain(argc, argv);
    }
    return FirstStageMain(argc, argv);            // 首次无参启动：第一阶段
}
```

它既靠 `argv[0]` 兼任设备节点守护进程 `ueventd`，又靠 `argv[1]` 把开机拆成清晰的三个阶段：

```mermaid
flowchart LR
    K["Linux 内核\nkernel_execve(/init)"] --> S1["FirstStageMain\n挂基础伪文件系统\n映射 super & 挂 system/vendor\n切根 switch root"]
    S1 -- "exec /system/bin/init selinux_setup" --> SE["SetupSelinux\n加载 SELinux 策略\n执行域转换"]
    SE -- "exec /system/bin/init second_stage" --> S2["SecondStageMain\n启动属性服务\n解析加载所有 .rc 文件"]
    S2 --> Trigger["按触发链执行 on 动作\n(early-init -> init -> late-fs -> boot)"]
    S2 --> Svc["fork + exec 拉起并监管\nservice 守护进程\n(servicemanager / zygote / HAL)"]
```

（第 11、12 章将完整深入第一阶段与第二阶段的每一行逻辑，这里先建立全局地图。）

### `.rc` 配置文件的双支柱：`service` 与 `on`

进入第二阶段后，`init` 通过读取 `/system/etc/init/init.rc`（构建源 `system/core/rootdir/init.rc`）及各分区 `etc/init/*.rc` 来编排整机启动。整个 `.rc` 语言的核心只有两种语句：

1. **`service` 语句：声明需要长期驻留的守护进程**。以最核心的 `zygote` 为例（`system/core/rootdir/init.zygote64.rc:1-17`）：
   ```text
   service zygote /system/bin/app_process64 -Xzygote /system/bin --zygote --start-system-server
       class main
       user root
       group root readproc reserved_disk
       socket zygote stream 660 root system
       onrestart restart audioserver
       onrestart restart media
       onrestart restart netd
       critical window=${zygote.critical_window.minute:-off} target=zygote-fatal
   ```
   短短十几行定义了服务名、可执行路径与参数、批量启停分组（`class main`）、运行身份（`user`/`group`）、由 `init` 预建的通信套接字（`socket`）、联动重启策略（`onrestart`）以及致命崩溃阈值（`critical`）。

2. **`on` 语句：声明事件/属性驱动的动作序列**。例如开机完成后的收尾动作（`system/core/rootdir/init.rc:1193-1197`）：
   ```text
   on property:sys.boot_completed=1
       bootchart stop
       exec - system system -- /bin/rm -rf /data/per_boot
       mkdir /data/per_boot 0700 system system encryption=Require key=per_boot_ref
   ```
   **属性（property）**是 Android 全局共享的键值状态总线。`on` 既可以响应阶段事件（`on init`、`on post-fs-data`、`on boot`），也可以监听任意属性变化（`on property:xxx=yyy`），把松散耦合的模块串成确定性的状态机。

---

## 4.3 服务的启动（`fork + exec`）与崩溃监管状态机

为什么 Linux 启动一个新程序要拆成 **`fork`（复制自己）** 与 **`exec`（替换映像）** 两步，而不是提供一个一步到位的 `spawn`？

观察 `init` 启动服务的真实源码（`system/core/init/service.cpp:479-687`），就能体会这一设计的精妙之处——**`fork` 之后、`exec` 之前的这段窗口期，恰好用来在不污染父进程 `init` 自身的前提下，精准重塑子进程的运行环境**：

1. **父进程前置准备（`Service::Start`）**：先 `stat(args_[0])` 确认可执行文件存在（找不到则直接标记 `SVC_DISABLED`），计算目标 SELinux 上下文 `scon`，预先创建 `.rc` 中声明的 `socket` 与文件描述符，再调用 `fork()`（若配置了命名空间隔离则调用 `clone()`）。
2. **子进程环境塑形（`Service::RunService`）**：在 `pid == 0` 的子进程分支中，依次进入指定挂载命名空间（`EnterNamespaces`，例如区分 `NS_BOOTSTRAP` 与 `NS_DEFAULT`）、设置环境变量、发布 socket FD、通过管道等待父进程建好 cgroup 进程组。
3. **身份降权与替换映像（`SetProcessAttributesAndCaps` + `ExpandArgsAndExecv`）**：在 `system/core/init/service.cpp:221-256` 中，子进程设置 UID/GID/优先级、调用 `setexeccon(seclabel_)` 锁定 SELinux 目标安全域、配置或剥离 Linux Capabilities（任一步失败均直接 `LOG(FATAL)`，绝不允许身份不对的服务跑起来），最后执行 `execv` 替换为目标二进制。

将 `Service::Start` 与 `Service::RunService` 的主干骨架摘录如下（`system/core/init/service.cpp:479-687`）：

```cpp
// Service::Start() 关键片段：创建子进程并移交 RunService
pid_t pid = namespaces_.flags ? clone(nullptr, nullptr, namespaces_.flags | SIGCHLD, nullptr)
                              : fork();
if (pid == 0) {
    umask(077);
    RunService(override_mount_namespace, descriptors, std::move(pipefd));
    _exit(127);
}
// 父进程记录 pid_、创建 cgroup 进程组、通过 pipefd 通知子进程放行

// Service::RunService() 关键片段：塑形环境 -> 身份降权 -> exec 替换
EnterNamespaces(namespaces_, name_, override_mount_namespace);
for (const auto& descriptor : descriptors) descriptor.Publish();
read((*pipefd)[0], &byte, 1);          // 等待父进程完成 cgroup 创建
SetProcessAttributesAndCaps();         // 设置 UID/GID、setexeccon()、Capabilities
ExpandArgsAndExecv(args_, sigstop_);   // 真正 exec，成功后永不返回
```

### 崩溃监管：`Service::Reap` 决策逻辑

当由 `init` 启动的守护进程（PPID 均为 1）退出或被 `kill` 时，内核发送 `SIGCHLD`，`init` 在 `Service::Reap`（`system/core/init/service.cpp:258-360`）中执行严格的监管状态机：

```mermaid
flowchart TB
    Exit["守护进程退出 (SIGCHLD)"] --> Reap["Service::Reap()\nKillProcessGroup 清理残留子进程\n删除非持久 socket"]
    Reap --> CheckReboot{"是否带 reboot_on_failure\n且异常退出?"}
    CheckReboot -- "是" --> Shutdown["trigger_shutdown()\n触发关机/重启"]
    CheckReboot -- "否" --> CheckOneshot{"是否标记 oneshot\n或 disabled/reset?"}
    CheckOneshot -- "是" --> Stop["标记 SVC_DISABLED / stopped\n不再自动重启"]
    CheckOneshot -- "否" --> CheckCrit{"是否 critical 或可更新组件\n且在时间窗/开机前崩溃 > 4 次?"}
    CheckCrit -- "critical 达标" --> Fatal["LOG(FATAL)\n重启进入 bootloader / 兜底目标"]
    CheckCrit -- "可更新组件达标" --> ApexFail["置 sys.init.updatable_crashing=1\n通知 apexd / update_verifier 回滚"]
    CheckCrit -- "未达标 / 普通服务" --> Restart["标记 SVC_RESTARTING\n执行 onrestart 联动命令并重新拉起"]
```

这直接解答了本章开头的两个现场困惑：杀不死的系统服务，是因为默认不带 `oneshot`，退出后立即被 `Reap` 置为 `SVC_RESTARTING` 并重新拉起；而连崩 4 次掉进 bootloader，正是 `SVC_CRITICAL` 的防变砖兜底在生效。

---

## 4.4 从 `init` 到你的 App：为什么应用由 `zygote` fork？

理解了 `init` 用 `fork + exec` 启动原生守护进程，就能明白 Android 应用进程架构最核心的权衡：**你的 App 进程并不是由 `init` 直接 `exec` 出来的，而是由 `zygote` 只 `fork` 不 `exec` 孵化出来的。**

```mermaid
flowchart TB
    Init["init (PID 1)"] -- "fork + exec (独立原生映像)" --> Daemons["原生守护进程\nueventd / servicemanager / audioserver / VHAL"]
    Init -- "fork + exec (app_process64)" --> Zygote["zygote64\n预加载 ART 与 Framework 类/资源"]
    Zygote -- "仅 fork (写时复制共享内存)" --> SysSrv["system_server\nAMS / PMS / WMS 大本营"]
    Zygote -- "仅 fork + 切换独立 UID" --> CarSvc["com.android.car\n(CarService.apk 进程)"]
    Zygote -- "仅 fork + 切换独立 UID" --> Apps["第三方与系统应用进程\n各自独立 UID 沙箱"]
```

背后的性能考量非常直接：每个 Android 应用都需要 ART 虚拟机、数千个 Framework 公共类与系统资源。如果每次点开应用都走 `fork + exec` 从零初始化，冷启动耗时与内存占用都将不可接受。因此 `init` 只启动一个 `zygote` 进程，由它提前把公共类与资源加载进内存；每当需要启动新应用时，`zygote` 直接 `fork` 一份自己，借助 Linux 内核的**写时复制（Copy-on-Write）**机制让所有应用进程共享只读的框架内存页，然后只需为子进程切换成该应用专属的 **UID/GID** 与 SELinux 沙箱即可开始运行应用代码。

对应用开发者来说，本卷四章的底层知识在此汇合：
- **独立 UID 沙箱**：每个应用拥有独立 UID，内核凭此阻止不同应用互读 `/data/data/<pkg>` 私有目录（第 17 章）。
- **属性驱动的系统时机**：很多“开机后某目录才出现”“某车机服务稍晚才就绪”的现象，背后都是 `.rc` 里的 `on property:...` 触发链（第 12 章）。

---

## 4.5 实战排查与避坑指南

### 场景 1：新增的 native 服务在 `.rc` 里配好了，却怎么也起不来且 logcat 无日志
- **现象**：刷机后 `ps -A` 找不到自己新增的服务进程，logcat 里也没有该程序的任何打印。
- **根因**：`Service::Start` 在真正 `exec` 目标程序之前有多道静默拦截——可执行文件路径写错（`stat` 失败置 `SVC_DISABLED`）、缺少对应 SELinux `seclabel` 域转换规则、或 `SetProcessAttributesAndCaps` 失败直接中止。此时服务还没连上 `logd`，日志只打在内核环形缓冲区（kmsg）里。
- **排查命令**：
  ```bash
  adb shell getprop init.svc.<服务名>          # 看状态是 stopped / restarting 还是空
  adb shell dmesg | grep -E "init:.*<服务名>|avc: denied"
  ```
- **结论**：排查 `init` 启动服务失败永远先看 `dmesg`（内核日志）和 `init.svc.*` 属性，而不是只盯 `logcat`。

### 场景 2：车机反复重启，几次后直接掉进 bootloader / fastboot 界面
- **现象**：修改框架或 HAL 后开机卡动画，连续重启几轮后停在 fastboot 模式。
- **根因**：标记了 `critical` 的关键服务（如 `zygote`、`servicemanager`、`vold`）在 `sys.boot_completed=1` 之前崩溃超过 4 次，触发了 `Service::Reap` 中的 `LOG(FATAL)` 兜底重启。
- **排查命令**：
  ```bash
  # 抓取串口日志或上次关机前的 pstore 日志
  adb shell cat /sys/fs/pstore/console-ramoops-0 | grep -E "exited 4 times|critical process|Fatal"
  ```
- **结论**：定位 `exited 4 times` 前面对应的服务名，再针对该服务的崩溃堆栈（tombstone）修复根因。

### 场景 3：`on property:xxx=1` 里的命令没有按预期执行
- **现象**：在 `.rc` 里写了属性触发器，但手动 `setprop` 后目录未创建或服务未启动。
- **根因**：常见原因有三类——属性名不符合 SELinux `property_contexts` 权限导致写入被拒；`.rc` 文件权限/路径不对未被 `init` 加载；或者依赖的目录位于尚未挂载的 `/data` 分区。
- **排查命令**：
  ```bash
  adb shell getprop xxx                        # 确认属性确实写入成功
  adb shell dmesg | grep -E "init:.*xxx|Command .* failed"
  ```
- **结论**：通过 `dmesg` 确认 `init` 是否解析了该 `.rc` 文件以及触发该 `on` 动作时具体哪条命令返回了错误码。

---

## 4.6 本章核心要点

1. **PID 1 是用户态总管**：内核经 `kernel_init` 与 `kernel_execve("/init")` 将控制权交给 `init`；它负责拉起系统服务、监管崩溃并收养孤儿进程，绝不能退出。
2. **多阶段入口与 `.rc` 双支柱**：同一个 `init` 二进制通过参数分派 `ueventd`、`FirstStageMain`、`SetupSelinux`、`SecondStageMain`；第二阶段靠 `.rc` 的 `service`（常驻服务）与 `on`（阶段/属性触发）编排全系统。
3. **`fork + exec` 塑形与 `Reap` 监管**：`fork` 与 `exec` 之间的窗口期用于切换命名空间、发布 socket 与身份降权；服务退出后 `Service::Reap` 按 `oneshot`、`critical`（4 次崩溃兜底）与 `onrestart` 规则决定停用、重启或切回 bootloader。
4. **`zygote` 与 UID 沙箱**：原生守护进程由 `init` 经 `fork + exec` 启动，而应用进程由 `zygote` 直接 `fork` 以共享框架内存，并靠独立 UID 构建沙箱隔离。

至此，**第一卷：基础篇**全部完成。块设备、分区、文件系统与挂载搭好了空间轴的静态舞台（第 1–3 章），进程与 `init` 则是舞台上真正执行动作的演员（本章）。从下一章起，我们进入**第二卷：构建篇**（第 5–7 章），沿时间轴从源码出发，看 AOSP 构建系统如何决定 `CarService.apk` 的分区归属并打包成可信镜像。

---

[← 上一章：第 3 章 挂载与目录树](03-挂载与目录树.md) | [返回总目录](../README.md) | [下一章：第 5 章 模块归属与分区暂存 →](../02-构建篇/05-模块归属与分区暂存.md)
