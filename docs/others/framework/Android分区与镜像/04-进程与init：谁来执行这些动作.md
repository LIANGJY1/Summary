# 第 4 章 进程与 init：谁来执行这些动作

> **本章回答**：前三章讲的挂载、分区、镜像，最终都要靠“某个程序去执行”才能发生。这些程序是什么？它们怎样被启动、被管理？
>
> **需要的基础**：读过第 1–3 章，知道目录树、挂载、分区。会在命令行里用 `ls`、`cat`。不需要任何内核知识。
>
> **怎么读**：4.1–4.5 是主线，不碰源码，建议按顺序读完；4.8 起是“深入”，首读可以跳过。

前三章反复出现一些动作：把 `system.img` 挂到 `/system`、把 super 里的逻辑分区映射成块设备、给文件打上 SELinux 标签。这些动作不会自己发生，总得有一个正在运行的程序去执行它。

你在车机上用 `adb shell` 执行 `ps`，会看到一系列正在运行的进程。这一章就回答三个问题：这些程序（进程）是什么；它们当中谁负责启动和管理别的程序；这件事跟你写的应用有什么关系。

本章的动手部分在一台 Linux 电脑上就能做。下文沿用第 1 章的两个路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

涉及 Android 源码的地方，引用的是 `/home/liang/Project/AAOS13` 这棵树；涉及 Linux 内核的地方，引用的是 `/home/liang/Project/AAOS13_kernel/common`（5.15.41）。设备侧的输出标「示意」，因为手边没有真机。

## 4.1 进程：正在运行的程序

先厘清两个词。**程序**（program）是磁盘上的一个文件，比如 `/system/bin/app_process64`，它静态存储在磁盘上，尚未执行。**进程**（process）是这个程序被加载进内存、正在执行的那个实例。同一个程序可以同时运行多个进程，如同一个 APK 可以安装出多个应用实例。

每个进程有一个编号，称为 **PID**（process ID，进程标识符），是一个整数。在开发机上执行：

```bash
ps -eo pid,ppid,comm --sort=pid | head -12
```

实测输出（这是一台普通 Linux 电脑，不是车机，但进程的道理完全一样）：

```text
    PID    PPID COMMAND
      1       0 systemd
      2       0 kthreadd
      3       2 pool_workqueue_release
      4       2 kworker/R-rcu_g
      5       2 kworker/R-rcu_p
      6       2 kworker/R-slub_
      7       2 kworker/R-netns
      9       2 kworker/0:0H-events_highpri
     12       2 kworker/R-mm_pe
     13       2 rcu_tasks_kthread
     14       2 rcu_tasks_rude_kthread
```

三列分别是：

- **PID**：这个进程自己的编号。
- **PPID**（parent PID）：启动它的那个进程的编号，也就是它的“父进程”。
- **COMMAND**：进程对应的程序名。

看第二行：PID 2 的 `kthreadd`，PPID 是 0。再看 PID 3 到 14 那些 `kworker`，PPID 全是 2——它们都是 2 号进程启动的。进程之间就是这样一层层启动出来的，形成一棵树。

每个进程还有一份独立的身份信息，内核放在 `/proc/<PID>/` 这个目录下。`/proc` 是一种特殊的文件系统，它不占磁盘，内容是内核临时生成的（第 2 章 2.6 节讲过这种“伪文件系统”）。查看当前 shell 自己的进程信息：

```bash
grep -E '^(Name|Pid|PPid|Uid|Gid|State):' /proc/self/status
```

实测输出：

```text
Name:	ugrep
State:	R (running)
Pid:	1468413
PPid:	1468383
Uid:	1000	1000	1000	1000
Gid:	1000	1000	1000	1000
```

`/proc/self` 是个特殊入口，永远指向“正在读它的那个进程”。这里读到的是执行 `grep` 的进程自己。几行的含义：

- `Name`：程序名。
- `State`：当前状态，`R` 表示正在运行。
- `Pid` / `PPid`：自己的编号、父进程的编号。
- `Uid` / `Gid`：这个进程以哪个用户、哪个组的身份在跑。**UID**（user ID）和 **GID**（group ID）是 Linux 用来区分“谁在操作”的整数编号，权限检查就靠它们。Android 给每个应用分配一个独立的 UID，应用之间的隔离正是建立在这上面（第 17 章展开）。

记住两点就够往下读：进程是正在运行的程序，有 PID；进程由父进程启动，有独立的身份（UID/GID）。

## 4.2 PID 1：为什么需要一个总管

回头看 4.1 节输出的第一行：PID 1，PPID 0。

PPID 0 意味着它没有父进程——它是内核直接启动的第一个用户态进程。**用户态**（user space）指普通程序运行的环境，与之相对的是**内核态**（kernel space），即内核自己；两者的内存互相隔离（第 2 章深入部分会再用到这对词）。内核启动完成后，会直接启动一个进程，把 PID 1 交给它，后续用户态启动由该进程负责。

这个 PID 1 的进程，在普通 Linux 上通常称为 `systemd`（上面实测就是），在 Android 上称为 **init**。名字不同，职责一样：它是所有用户态进程的祖先。

为什么非要有一个总管？因为进程会死。一个进程退出后，它启动的子进程就成了“孤儿”。内核规定：孤儿进程必须被某个进程收养，否则没人回收它们退出时留下的资源。这个兜底的收养者，就是 PID 1。所以 PID 1 不能死——它一旦退出，内核会直接 panic（内核遇到无法恢复的错误时主动停机）。

init 作为总管，干两类活：

- **启动**：按配置逐个启动系统服务。
- **监管**：服务崩溃了，按规则决定要不要重启它。

Android 的 init 还有一个与通用 Linux 的 systemd 不同的特点：它把“启动什么、什么时候启动”写成一种称为 **rc 文件**的脚本，开机时读取并按其执行。下一节看这个脚本的结构。

## 4.3 rc 文件：init 的两种工作

init 的配置写在若干 `.rc` 文件里，最重要的是 `/system/etc/init/init.rc`（构建源在 `system/core/rootdir/init.rc`）。rc 文件里只有两种语句：**服务**（service）和**动作**（action）。

**服务**声明“有一个程序要长期跑着”。看真实的 zygote 服务定义（zygote 是什么，4.5 节讲）：

```text
service zygote /system/bin/app_process64 -Xzygote /system/bin --zygote --start-system-server
    class main
    priority -20
    user root
    group root readproc reserved_disk
    socket zygote stream 660 root system
    socket usap_pool_primary stream 660 root system
    onrestart exec_background - system system -- /system/bin/vdc volume abort_fuse
    onrestart write /sys/power/state on
    onrestart restart audioserver
    onrestart restart cameraserver
    onrestart restart media
    onrestart restart media.tuner
    onrestart restart netd
    onrestart restart wificond
    task_profiles ProcessCapacityHigh
    critical window=${zygote.critical_window.minute:-off} target=zygote-fatal
```

`system/core/rootdir/init.zygote64.rc`:1-17。

逐行看关键部分：

- 第一行 `service zygote /system/bin/app_process64 ...`：服务名为 `zygote`，要执行的程序是 `/system/bin/app_process64`，后面是传给它的参数。
- `class main`：把它归到 `main` 这一组。init 可以按组批量启动服务。
- `user root` / `group root ...`：以什么身份跑（就是 4.1 节的 UID/GID）。
- `socket zygote stream 660 root system`：替它预先创建一个通信用的套接字。**套接字**（socket）是进程之间通信的一种通道，这里先不展开。
- `onrestart restart audioserver`：如果 zygote 重启，顺带把 audioserver 等服务也重启。
- `critical ...`：标记它是关键服务，短时间内反复崩溃会触发更严重的处理。

**动作**声明“当某件事发生时，执行这几条命令”。看真实的一段：

```text
on property:sys.boot_completed=1
    bootchart stop
    # Setup per_boot directory so other .rc could start to use it on boot_completed
    exec - system system -- /bin/rm -rf /data/per_boot
    mkdir /data/per_boot 0700 system system encryption=Require key=per_boot_ref
```

`system/core/rootdir/init.rc`:1193-1197。

- `on property:sys.boot_completed=1`：触发条件是“属性 `sys.boot_completed` 变成 1”。**属性**（property）是 Android 里一种全局的键值对，任何进程都能读、有权限的进程能写，常用来传递状态。`sys.boot_completed=1` 表示“开机完成了”。
- 下面几行是条件满足时要执行的命令：停掉 bootchart、清理并重建 `/data/per_boot` 目录。

所以 init 的工作模型很清晰：

```text
rc 文件
├── service 语句：声明要长期跑的程序（zygote、servicemanager、audioserver…）
└── on 语句：声明触发条件 + 一串命令
      条件可以是：某个阶段到了（on init / on boot）
                  某个属性变了（on property:xxx=yyy）
```

init 开机时加载这些 rc 文件，然后按触发条件一步步执行：该挂载的挂载、该启动的服务启动。第 11、12 章会完整走一遍这条触发链；这里只要知道“init 靠 rc 文件决定执行哪些动作”就够了。

## 4.4 服务怎样被启动、怎样被监管

声明了一个服务，init 具体怎么把它跑起来？概念上分两步：

1. **复制一份自己**：init 调用 `fork`，产生一个子进程。这个子进程起初是 init 的一份拷贝。
2. **换成目标程序**：子进程调用 `exec`，把自己的内容替换成要运行的那个程序（比如 `app_process64`）。

**fork** 和 **exec** 是 Linux 启动新程序的标准两步：fork 负责“创建一个新进程”，exec 负责“让这个进程去跑指定的程序”。合起来，init 就把一个服务启动了，并记下它的 PID。

监管发生在服务退出时。init 会收到通知，然后按 rc 文件里的规则处理：

- 普通服务崩溃：默认重启它。这就是为什么很多系统服务难以终止——即使被终止，init 也会立即重新启动它。
- 标了 `oneshot` 的服务：跑完就退出，init 不重启它。
- 标了 `critical` 的服务：短时间内反复崩溃，init 会认为系统出了大问题，触发重启进 bootloader 之类的兜底动作。

在车机上 `adb shell` 看这些服务（示意，非实测）：

```text
$ ps -A | grep -E 'zygote|servicemanager|audioserver'
root          1234     1   ... S    zygote64
system        1235     1   ... S    servicemanager
audioserver   1236     1   ... S    android.hardware.audio.service
```

注意它们的 PPID 都是 1——全是 init 直接启动的。这类由 init 启动、长期运行的系统程序，统称**守护进程**（daemon）：在后台运行、不直接与用户交互的进程。

## 4.5 对应用开发者意味着什么

讲到这里，可以回答“这跟我写的应用有什么关系”了。三点。

**第一，你的应用进程不是 init 直接拉的。** 4.4 节说 init 用 fork+exec 启动服务。但应用进程不走 exec——它们由 zygote fork 出来。zygote 本身是 init 启动的一个服务（4.3 节那段 rc），它预先加载好 Android 框架的公共类和资源，然后一直待命。每当你启动一个应用，zygote 就 fork 一份自己给这个应用用。这样应用进程一出生就带着框架的“底子”，不必每次从零加载，启动快得多。所以进程树大致是：

```text
init (PID 1)
└── zygote
    ├── system_server（系统服务的大本营，PMS 就在里面）
    ├── 应用进程 A
    ├── 应用进程 B
    └── …
```

**第二，应用之间的隔离靠 UID。** 4.1 节说每个进程有 UID。Android 给每个应用分一个独立 UID，应用进程就以这个 UID 运行。内核的权限机制保证：一个 UID 的进程默认读不了另一个 UID 的私有文件。这就是“应用沙箱”的基础，第 17 章讲应用数据目录时会回到这里。

**第三，很多“系统行为”实际上是属性触发的 rc 动作。** 4.3 节那个 `on property:sys.boot_completed=1` 就是例子。你有时看到“开机完成后某目录才被创建”“某服务到某个时机才启动”，背后往往就是一条属性触发的 rc 动作。第 12 章会专门讲属性与触发链。

这三点把前几章的“静态结构”和后面的“动态流程”接上了：镜像和分区是舞台（第 1–3 章），init 和进程是演员（本章），开机就是演员按脚本登场的过程（第 10–13 章），应用运行是登台之后的戏（第 14–17 章）。

## 4.6 本章小结

- 程序是磁盘上的文件，进程是它正在运行的实例，有 PID 和父进程 PPID。
- 每个进程有独立身份（UID/GID），内核把这些信息放在 `/proc/<PID>/`。
- PID 1 是内核启动的第一个用户态进程，Android 上称为 init；它收养孤儿进程，不能退出。
- init 靠 rc 文件工作，rc 里只有两种语句：service（声明长期运行的程序）和 on（触发条件 + 命令）。
- 启动服务用 fork+exec 两步；服务退出时 init 按规则监管（重启 / 不重启 / 兜底）。
- 应用进程由 zygote fork，不是 init 直接 exec；应用隔离靠独立 UID。

## 4.7 读完应能回答

- 程序和进程的区别是什么？PID 和 PPID 各表示什么？（4.1 节）
- 为什么 PID 1 不能退出？它在 Android 上的名称是什么？（4.2 节）
- rc 文件里的 service 语句和 on 语句分别声明什么？（4.3 节）
- init 启动一个服务用哪两步？服务崩溃后 init 怎么处理？（4.4 节）
- 你的应用进程由谁启动？应用之间的隔离靠什么？（4.5 节）

## 4.8 深入：内核怎样启动 init

> 进入源码，首读可跳过。主线 4.2 节说“内核直接启动 PID 1”；本节看这件事在内核里具体怎么发生。

内核启动的最后阶段，会创建一个内核线程去执行 `kernel_init`。注意创建时的注释，明确说了为什么要让它拿到 PID 1：

```c
	/*
	 * We need to spawn init first so that it obtains pid 1, however
	 * the init task will end up wanting to create kthreads, which, if
	 * we schedule it before we create kthreadd, will OOPS.
	 */
	pid = kernel_thread(kernel_init, NULL, CLONE_FS);
```

`K:init/main.c`:695-700。

`kernel_thread(kernel_init, ...)` 创建出来的这个任务，就是后来的 PID 1。它跑的是 `kernel_init` 函数。这个函数做完一系列收尾（释放启动期占用的内存、把内核映射设为只读等）之后，进入“尝试执行用户态 init”的环节：

```c
static int __ref kernel_init(void *unused)
{
	int ret;

	/*
	 * Wait until kthreadd is all set-up.
	 */
	wait_for_completion(&kthreadd_done);

	kernel_init_freeable();
	/* need to finish all async __init code before freeing the memory */
	async_synchronize_full();
	kprobe_free_init_mem();
	ftrace_free_init_mem();
	kgdb_free_init_mem();
	exit_boot_config();
	free_initmem();
	mark_readonly();

	/*
	 * Kernel mappings are now finalized - update the userspace page-table
	 * to finalize PTI.
	 */
	pti_finalize();

	system_state = SYSTEM_RUNNING;
	numa_default_policy();

	rcu_end_inkernel_boot();

	do_sysctl_args();

	if (ramdisk_execute_command) {
		ret = run_init_process(ramdisk_execute_command);
		if (!ret)
			return 0;
		pr_err("Failed to execute %s (error %d)\n",
		       ramdisk_execute_command, ret);
	}

	/*
	 * We try each of these until one succeeds.
	 *
	 * The Bourne shell can be used instead of init if we are
	 * trying to recover a really broken machine.
	 */
	if (execute_command) {
		ret = run_init_process(execute_command);
		if (!ret)
			return 0;
		panic("Requested init %s failed (error %d).",
		      execute_command, ret);
	}

	if (CONFIG_DEFAULT_INIT[0] != '\0') {
		ret = run_init_process(CONFIG_DEFAULT_INIT);
		if (ret)
			pr_err("Default init %s failed (error %d)\n",
			       CONFIG_DEFAULT_INIT, ret);
		else
			return 0;
	}

	if (!try_to_run_init_process("/sbin/init") ||
	    !try_to_run_init_process("/etc/init") ||
	    !try_to_run_init_process("/bin/init") ||
	    !try_to_run_init_process("/bin/sh"))
		return 0;

	panic("No working init found.  Try passing init= option to kernel. "
	      "See Linux Documentation/admin-guide/init.rst for guidance.");
}
```

`K:init/main.c`:1503-1574。

读这段的末尾就够了，它是一条“依次尝试”的链：

1. 先试 `ramdisk_execute_command`。这个变量的默认值就是 `/init`：

```c
static char *execute_command;
static char *ramdisk_execute_command = "/init";
```

`K:init/main.c`:163-164。

   Android 的 ramdisk 里正好有 `/init`（第 1 章 1.5 节见过那个指向 `/system/bin/init` 的符号链接），所以第一步就成功，后面的分支都不会走到。

2. 如果 `/init` 执行失败，再试命令行 `init=` 指定的程序、编译期默认值，最后依次试 `/sbin/init`、`/etc/init`、`/bin/init`、`/bin/sh`。
3. 全都失败，`panic`——这就是 4.2 节说的“找不到 init 内核就停机”。

真正执行 init 的是 `run_init_process`：

```c
static int run_init_process(const char *init_filename)
{
	const char *const *p;

	argv_init[0] = init_filename;
	pr_info("Run %s as init process\n", init_filename);
	pr_debug("  with arguments:\n");
	for (p = argv_init; *p; p++)
		pr_debug("    %s\n", *p);
	pr_debug("  with environment:\n");
	for (p = envp_init; *p; p++)
		pr_debug("    %s\n", *p);
	return kernel_execve(init_filename, argv_init, envp_init);
}
```

`K:init/main.c`:1428-1441。

它填好参数和环境变量，最后调 `kernel_execve`。`kernel_execve` 是内核版的 exec：把当前这个任务的内容替换成指定程序。一旦成功，这个 PID 1 的任务就不再是内核线程，而变成了用户态的 init 进程——控制权从此交给用户态。

还有一个细节连接第 11 章：在 `kernel_init_freeable` 里，内核会先检查 `/init` 是否可访问，不可访问才走传统的挂根分区流程：

```c

	wait_for_initramfs();
	console_on_rootfs();

	/*
	 * check if there is an early userspace init.  If yes, let it do all
	 * the work
	 */
	if (init_eaccess(ramdisk_execute_command) != 0) {
		ramdisk_execute_command = NULL;
		prepare_namespace();
	}

```

`K:init/main.c`:1624-1636。

Android 的 `/init` 来自 ramdisk（内核自带的一个临时根文件系统），始终可访问，所以 `prepare_namespace()` 那条传统分支被跳过。ramdisk 怎样变成根目录、init 第一阶段又怎样切到真正的 system，是第 10、11 章的内容。

## 4.9 深入：init 的入口与阶段分派

> 进入源码，首读可跳过。主线 4.3 节说 init 读 rc 文件干活；本节看 init 程序的入口，以及它怎样区分自己的几个阶段。

Android 的 init 源码在 `system/core/init/`。入口 `main.cpp` 的 `main` 函数：

```cpp
int main(int argc, char** argv) {
#if __has_feature(address_sanitizer)
    __asan_set_error_report_callback(AsanReportCallback);
#elif __has_feature(hwaddress_sanitizer)
    __hwasan_set_error_report_callback(AsanReportCallback);
#endif
    // Boost prio which will be restored later
    setpriority(PRIO_PROCESS, 0, -20);
    if (!strcmp(basename(argv[0]), "ueventd")) {
        return ueventd_main(argc, argv);
    }

    if (argc > 1) {
        if (!strcmp(argv[1], "subcontext")) {
            android::base::InitLogging(argv, &android::base::KernelLogger);
            const BuiltinFunctionMap& function_map = GetBuiltinFunctionMap();

            return SubcontextMain(argc, argv, &function_map);
        }

        if (!strcmp(argv[1], "selinux_setup")) {
            return SetupSelinux(argv);
        }

        if (!strcmp(argv[1], "second_stage")) {
            return SecondStageMain(argc, argv);
        }
    }

    return FirstStageMain(argc, argv);
}
```

`system/core/init/main.cpp`:53-83。

它按调用方式分派到不同入口：

- 如果程序名（`argv[0]` 的 basename）是 `ueventd`，走 `ueventd_main`。ueventd 是负责设备节点的守护进程，第 11 章讲。这说明 ueventd 和 init 实际上是同一个可执行文件，靠名字区分身份。
- 如果第一个参数是 `subcontext`，走子上下文入口（在受限环境里执行命令用）。
- 如果是 `selinux_setup`，走 SELinux 设置阶段。
- 如果是 `second_stage`，走第二阶段。
- 否则（不带这些参数的正常启动），走 `FirstStageMain`，即第一阶段。

所以同一个 init 二进制，在开机过程里会以不同身份被调用多次：第一阶段 → SELinux 阶段 → 第二阶段。这条阶段切换链是第 11、12 章的主线。这里只要看清“入口靠参数分派”这一件事。

## 4.10 深入：一个服务怎样被 fork 出来

> 进入源码，首读可跳过。主线 4.4 节说启动服务用 fork+exec 两步；本节看 `Service::Start` 怎样实现这两步。

`Service::Start` 是启动一个服务的总入口：

```cpp
Result<void> Service::Start() {
    auto reboot_on_failure = make_scope_guard([this] {
        if (on_failure_reboot_target_) {
            trigger_shutdown(*on_failure_reboot_target_);
        }
    });

    if (is_updatable() && !ServiceList::GetInstance().IsServicesUpdated()) {
        ServiceList::GetInstance().DelayService(*this);
        return Error() << "Cannot start an updatable service '" << name_
                       << "' before configs from APEXes are all loaded. "
                       << "Queued for execution.";
    }

    bool disabled = (flags_ & (SVC_DISABLED | SVC_RESET));
    ResetFlagsForStart();

    // Running processes require no additional work --- if they're in the
    // process of exiting, we've ensured that they will immediately restart
    // on exit, unless they are ONESHOT. For ONESHOT service, if it's in
    // stopping status, we just set SVC_RESTART flag so it will get restarted
    // in Reap().
    if (flags_ & SVC_RUNNING) {
        if ((flags_ & SVC_ONESHOT) && disabled) {
            flags_ |= SVC_RESTART;
        }

        LOG(INFO) << "service '" << name_
                  << "' requested start, but it is already running (flags: " << flags_ << ")";

        // It is not an error to try to start a service that is already running.
        reboot_on_failure.Disable();
        return {};
    }

    std::unique_ptr<std::array<int, 2>, decltype(&ClosePipe)> pipefd(new std::array<int, 2>{-1, -1},
                                                                     ClosePipe);
    if (pipe(pipefd->data()) < 0) {
        return ErrnoError() << "pipe()";
    }

    if (Result<void> result = CheckConsole(); !result.ok()) {
        return result;
    }

    struct stat sb;
    if (stat(args_[0].c_str(), &sb) == -1) {
        flags_ |= SVC_DISABLED;
        return ErrnoError() << "Cannot find '" << args_[0] << "'";
    }

    std::string scon;
    if (!seclabel_.empty()) {
        scon = seclabel_;
    } else {
        auto result = ComputeContextFromExecutable(args_[0]);
        if (!result.ok()) {
            return result.error();
        }
        scon = *result;
    }

    // APEXd is always started in the "current" namespace because it is the process to set up
    // the current namespace.
    const bool is_apexd = args_[0] == "/system/bin/apexd";

    if (!IsDefaultMountNamespaceReady() && !is_apexd) {
        // If this service is started before APEXes and corresponding linker configuration
        // get available, mark it as pre-apexd one. Note that this marking is
        // permanent. So for example, if the service is re-launched (e.g., due
        // to crash), it is still recognized as pre-apexd... for consistency.
        use_bootstrap_ns_ = true;
    }

    // For pre-apexd services, override mount namespace as "bootstrap" one before starting.
    // Note: "ueventd" is supposed to be run in "default" mount namespace even if it's pre-apexd
    // to support loading firmwares from APEXes.
    std::optional<MountNamespace> override_mount_namespace;
    if (name_ == "ueventd") {
        override_mount_namespace = NS_DEFAULT;
    } else if (use_bootstrap_ns_) {
        override_mount_namespace = NS_BOOTSTRAP;
    }

    post_data_ = ServiceList::GetInstance().IsPostData();

    LOG(INFO) << "starting service '" << name_ << "'...";

    std::vector<Descriptor> descriptors;
    for (const auto& socket : sockets_) {
        if (auto result = socket.Create(scon); result.ok()) {
            descriptors.emplace_back(std::move(*result));
        } else {
            LOG(INFO) << "Could not create socket '" << socket.name << "': " << result.error();
        }
    }

    for (const auto& file : files_) {
        if (auto result = file.Create(); result.ok()) {
            descriptors.emplace_back(std::move(*result));
        } else {
            LOG(INFO) << "Could not open file '" << file.name << "': " << result.error();
        }
    }

    pid_t pid = -1;
    if (namespaces_.flags) {
        pid = clone(nullptr, nullptr, namespaces_.flags | SIGCHLD, nullptr);
    } else {
        pid = fork();
    }

    if (pid == 0) {
        umask(077);
        RunService(override_mount_namespace, descriptors, std::move(pipefd));
        _exit(127);
    }

    if (pid < 0) {
        pid_ = 0;
        return ErrnoError() << "Failed to fork";
    }

    if (oom_score_adjust_ != DEFAULT_OOM_SCORE_ADJUST) {
        std::string oom_str = std::to_string(oom_score_adjust_);
        std::string oom_file = StringPrintf("/proc/%d/oom_score_adj", pid);
        if (!WriteStringToFile(oom_str, oom_file)) {
            PLOG(ERROR) << "couldn't write oom_score_adj";
        }
    }

    time_started_ = boot_clock::now();
    pid_ = pid;
    flags_ |= SVC_RUNNING;
    start_order_ = next_start_order_++;
    process_cgroup_empty_ = false;

    bool use_memcg = swappiness_ != -1 || soft_limit_in_bytes_ != -1 || limit_in_bytes_ != -1 ||
                      limit_percent_ != -1 || !limit_property_.empty();
    errno = -createProcessGroup(proc_attr_.uid, pid_, use_memcg);
    if (errno != 0) {
        if (char byte = 0; write((*pipefd)[1], &byte, 1) < 0) {
            return ErrnoError() << "sending notification failed";
        }
        return Error() << "createProcessGroup(" << proc_attr_.uid << ", " << pid_
                       << ") failed for service '" << name_ << "'";
    }

    if (use_memcg) {
        ConfigureMemcg();
    }

    if (oom_score_adjust_ != DEFAULT_OOM_SCORE_ADJUST) {
        LmkdRegister(name_, proc_attr_.uid, pid_, oom_score_adjust_);
    }

    if (char byte = 1; write((*pipefd)[1], &byte, 1) < 0) {
        return ErrnoError() << "sending notification failed";
    }

    NotifyStateChange("running");
    reboot_on_failure.Disable();
    return {};
}
```

`system/core/init/service.cpp`:524-687。

这段较长，抓住主干即可：

- 开头处理“已经在跑就不重复启动”“可更新服务要等 APEX 配置加载完”等前置判断。
- `stat(args_[0]...)`：先确认要执行的程序文件存在，不存在就把服务标记为 disabled。
- 计算 SELinux 上下文（`scon`），决定这个服务以什么安全身份运行。
- 创建 rc 里声明的 socket 和文件描述符。
- 关键的两步在这里：

```cpp
pid_t pid = -1;
if (namespaces_.flags) {
    pid = clone(nullptr, nullptr, namespaces_.flags | SIGCHLD, nullptr);
} else {
    pid = fork();
}

if (pid == 0) {
    umask(077);
    RunService(override_mount_namespace, descriptors, std::move(pipefd));
    _exit(127);
}
```

`fork()`（或带命名空间标志的 `clone()`）产生子进程。`pid == 0` 的分支就是子进程自己——它调用 `RunService`，把自己换成目标程序。父进程（init）则拿到子进程的 PID，往下记录状态、创建进程组、注册到内存管理。

子进程里跑的 `RunService`：

```cpp
void Service::RunService(const std::optional<MountNamespace>& override_mount_namespace,
                         const std::vector<Descriptor>& descriptors,
                         std::unique_ptr<std::array<int, 2>, decltype(&ClosePipe)> pipefd) {
    if (auto result = EnterNamespaces(namespaces_, name_, override_mount_namespace); !result.ok()) {
        LOG(FATAL) << "Service '" << name_ << "' failed to set up namespaces: " << result.error();
    }

    for (const auto& [key, value] : environment_vars_) {
        setenv(key.c_str(), value.c_str(), 1);
    }

    for (const auto& descriptor : descriptors) {
        descriptor.Publish();
    }

    if (auto result = WritePidToFiles(&writepid_files_); !result.ok()) {
        LOG(ERROR) << "failed to write pid to files: " << result.error();
    }

    // Wait until the cgroups have been created and until the cgroup controllers have been
    // activated.
    char byte = 0;
    if (read((*pipefd)[0], &byte, 1) < 0) {
        PLOG(ERROR) << "failed to read from notification channel";
    }
    pipefd.reset();
    if (!byte) {
        LOG(FATAL) << "Service '" << name_  << "' failed to start due to a fatal error";
        _exit(EXIT_FAILURE);
    }

    if (task_profiles_.size() > 0 && !SetTaskProfiles(getpid(), task_profiles_)) {
        LOG(ERROR) << "failed to set task profiles";
    }

    // As requested, set our gid, supplemental gids, uid, context, and
    // priority. Aborts on failure.
    SetProcessAttributesAndCaps();

    if (!ExpandArgsAndExecv(args_, sigstop_)) {
        PLOG(ERROR) << "cannot execv('" << args_[0]
                    << "'). See the 'Debugging init' section of init's README.md for tips";
    }
}
```

`system/core/init/service.cpp`:479-522。

它做进入目标程序前的最后准备：进入指定命名空间、设置环境变量、发布描述符、写 PID 文件、设置任务剖面，然后调 `SetProcessAttributesAndCaps` 设置身份（下一节），最后 `ExpandArgsAndExecv`——这就是 exec，把子进程替换成 rc 里声明的那个程序。exec 一旦成功，`RunService` 就不会返回了，因为进程已经是另一个程序。

## 4.11 深入：进程身份与崩溃回收

> 进入源码，首读可跳过。主线 4.1 节说进程有 UID/GID 身份，4.4 节说 init 监管崩溃的服务；本节看这两件事的实现。

exec 之前，`SetProcessAttributesAndCaps` 负责把子进程的身份设置成 rc 里声明的样子：

```cpp
void Service::SetProcessAttributesAndCaps() {
    // Keep capabilites on uid change.
    if (capabilities_ && proc_attr_.uid) {
        // If Android is running in a container, some securebits might already
        // be locked, so don't change those.
        unsigned long securebits = prctl(PR_GET_SECUREBITS);
        if (securebits == -1UL) {
            PLOG(FATAL) << "prctl(PR_GET_SECUREBITS) failed for " << name_;
        }
        securebits |= SECBIT_KEEP_CAPS | SECBIT_KEEP_CAPS_LOCKED;
        if (prctl(PR_SET_SECUREBITS, securebits) != 0) {
            PLOG(FATAL) << "prctl(PR_SET_SECUREBITS) failed for " << name_;
        }
    }

    if (auto result = SetProcessAttributes(proc_attr_); !result.ok()) {
        LOG(FATAL) << "cannot set attribute for " << name_ << ": " << result.error();
    }

    if (!seclabel_.empty()) {
        if (setexeccon(seclabel_.c_str()) < 0) {
            PLOG(FATAL) << "cannot setexeccon('" << seclabel_ << "') for " << name_;
        }
    }

    if (capabilities_) {
        if (!SetCapsForExec(*capabilities_)) {
            LOG(FATAL) << "cannot set capabilities for " << name_;
        }
    } else if (proc_attr_.uid) {
        // Inheritable caps can be non-zero when running in a container.
        if (!DropInheritableCaps()) {
            LOG(FATAL) << "cannot drop inheritable caps for " << name_;
        }
    }
}
```

`system/core/init/service.cpp`:221-256。

- 如果声明了 capabilities 且要换 UID，先设置 securebits，保证更换 UID 后能力不丢失。**capabilities** 是把 root 的特权拆成的一组细粒度权限，这里不展开。
- `SetProcessAttributes`：设置 UID、GID、补充组、优先级等。
- `setexeccon(seclabel_)`：设置 SELinux 上下文，让 exec 后的程序落在正确的安全域里。
- 设置或丢弃 capabilities。

任何一步失败都是 `FATAL`——init 不允许一个身份不对的服务跑起来。

服务退出时，init 调 `Reap` 回收：

```cpp
void Service::Reap(const siginfo_t& siginfo) {
    if (!(flags_ & SVC_ONESHOT) || (flags_ & SVC_RESTART)) {
        KillProcessGroup(SIGKILL, false);
    } else {
        // Legacy behavior from ~2007 until Android R: this else branch did not exist and we did not
        // kill the process group in this case.
        if (SelinuxGetVendorAndroidVersion() >= __ANDROID_API_R__) {
            // The new behavior in Android R is to kill these process groups in all cases.  The
            // 'true' parameter instructions KillProcessGroup() to report a warning message where it
            // detects a difference in behavior has occurred.
            KillProcessGroup(SIGKILL, true);
        }
    }

    // Remove any socket resources we may have created.
    for (const auto& socket : sockets_) {
        if (socket.persist) {
            continue;
        }
        auto path = ANDROID_SOCKET_DIR "/" + socket.name;
        unlink(path.c_str());
    }

    for (const auto& f : reap_callbacks_) {
        f(siginfo);
    }

    if ((siginfo.si_code != CLD_EXITED || siginfo.si_status != 0) && on_failure_reboot_target_) {
        LOG(ERROR) << "Service with 'reboot_on_failure' option failed, shutting down system.";
        trigger_shutdown(*on_failure_reboot_target_);
    }

    if (flags_ & SVC_EXEC) UnSetExec();

    if (name_ == "zygote" || name_ == "zygote64") {
        removeAllEmptyProcessGroups();
    }

    if (flags_ & SVC_TEMPORARY) return;

    pid_ = 0;
    flags_ &= (~SVC_RUNNING);
    start_order_ = 0;

    // Oneshot processes go into the disabled state on exit,
    // except when manually restarted.
    if ((flags_ & SVC_ONESHOT) && !(flags_ & SVC_RESTART) && !(flags_ & SVC_RESET)) {
        flags_ |= SVC_DISABLED;
    }

    // Disabled and reset processes do not get restarted automatically.
    if (flags_ & (SVC_DISABLED | SVC_RESET))  {
        NotifyStateChange("stopped");
        return;
    }

#if INIT_FULL_SOURCES
    static bool is_apex_updatable = android::sysprop::ApexProperties::updatable().value_or(false);
#else
    static bool is_apex_updatable = false;
#endif
    const bool is_process_updatable = !use_bootstrap_ns_ && is_apex_updatable;

    // If we crash > 4 times in 'fatal_crash_window_' minutes or before boot_completed,
    // reboot into bootloader or set crashing property
    boot_clock::time_point now = boot_clock::now();
    if (((flags_ & SVC_CRITICAL) || is_process_updatable) && !(flags_ & SVC_RESTART)) {
        bool boot_completed = GetBoolProperty("sys.boot_completed", false);
        if (now < time_crashed_ + fatal_crash_window_ || !boot_completed) {
            if (++crash_count_ > 4) {
                auto exit_reason = boot_completed ?
                    "in " + std::to_string(fatal_crash_window_.count()) + " minutes" :
                    "before boot completed";
                if (flags_ & SVC_CRITICAL) {
                    if (!GetBoolProperty("init.svc_debug.no_fatal." + name_, false)) {
                        // Aborts into `fatal_reboot_target_'.
                        SetFatalRebootTarget(fatal_reboot_target_);
                        LOG(FATAL) << "critical process '" << name_ << "' exited 4 times "
                                   << exit_reason;
                    }
                } else {
                    LOG(ERROR) << "process with updatable components '" << name_
                               << "' exited 4 times " << exit_reason;
                    // Notifies update_verifier and apexd
                    SetProperty("sys.init.updatable_crashing_process_name", name_);
                    SetProperty("sys.init.updatable_crashing", "1");
                }
            }
        } else {
            time_crashed_ = now;
            crash_count_ = 1;
        }
    }

    flags_ &= (~SVC_RESTART);
    flags_ |= SVC_RESTARTING;

    // Execute all onrestart commands for this service.
    onrestart_.ExecuteAllCommands();

    NotifyStateChange("restarting");
    return;
}
```

`system/core/init/service.cpp`:258-360。

开头的分支就是 4.4 节讲的监管规则：不是 oneshot、或者带重启标志的，先 `KillProcessGroup` 清掉它残留的子进程；oneshot 的则按 Android 版本决定是否清理。中段把 oneshot 服务置为 disabled，disabled/reset 的服务停在 stopped 不再自动重启。末段是 critical 服务的兜底：在致命窗口内崩溃超过 4 次（或开机完成前反复崩溃），就 `LOG(FATAL)` 重启进 bootloader。最后清掉重启标志、置为 restarting、执行 rc 里的 onrestart 命令——这就是 4.4 节说的“崩溃后自动重启”。