# 附录 A Mini_Android 对照

Mini_Android 用一个独立 ramdisk、一块 ext4 镜像和两个 init ELF，把 Android 启动链里的挂载、阶段接力和服务交付压缩到可单独观测的实验。先从 A.5 节确定要对照的层，再回看相应代码和历史运行记录。App 的安装与隔离由第 8 至 10 章覆盖。

1. 查「`/system/bin/init` 为什么找不到」时，从 A.2 节的挂载点和 A.6 节的目录布局入手。
2. 查「首阶段如何接力」「服务如何拿到 socket」时，分别查看 A.3 和 A.4 节。
3. 需要沿实验一步一步复现时，使用同目录的 Mini 教学系列。 [Mini 启动链原理·总纲与学习路线](../Mini启动链原理/00-总纲与学习路线.md)

`M:` 源码引文相对只读项目 `/home/liang/Project/MyProject/Mini_Android`。QEMU 日志取自该项目的学习记录，日期随证据标出。

## A.1 Mini 的实际构成

Mini_Android 用 QEMU 运行 x86_64 的 AAOS 13 内核。用户态的三个 ELF 由同一脚本静态编译，随后分别放入根归档和 system 镜像。

```bash
#!/bin/bash
# Build the first-stage init, second-stage init, and logserv.
set -e
cd "$(dirname "$0")/.."

g++ -std=c++17 -Wall -Wextra -g -static \
    src/first_stage_main.cpp \
    src/first_stage_init.cpp \
    src/first_stage_mount.cpp \
    -o build/init-static

echo "build OK: build/init-static"

g++ -std=c++17 -Wall -Wextra -g -static \
    src/main.cpp \
    src/selinux.cpp \
    src/init.cpp \
    src/init_rc.cpp \
    src/service.cpp \
    -o build/init-second-stage

echo "build OK: build/init-second-stage"

g++ -std=c++17 -Wall -Wextra -g -static \
    src/logserv.cpp \
    -o build/logserv

echo "build OK: build/logserv"
```

`M:scripts/build.sh`:1-28。

走读。三个产物：

1. `build/init-static`：首阶段 init，由 `first_stage_main.cpp` + `first_stage_init.cpp` + `first_stage_mount.cpp` 编成。
2. `build/init-second-stage`：第二个 ELF，由 `main.cpp` + `selinux.cpp` + `init.cpp` + `init_rc.cpp` + `service.cpp` 编成。
3. `build/logserv`：日志服务。

这里的 `-static` 将依赖链接进实验程序，使这三个 ELF 能在尚无 `/system/lib64` 的环境中运行。AAOS 的 APEX 挂载和运行时依赖见第 3 章 3.7 节。

实验记录分别保留了 ext4 和 initramfs 的制作命令。

```bash
mkfs.ext4 -d system_root -L system build/system.img 64M
```

`M:docs/学习记录/02-双ELF与system镜像.md`:139-139。

```bash
(cd rootfs && find . -print0 | cpio --null --quiet -o -H newc | gzip -9 -n > ../build/initramfs.cpio.gz)
```

`M:docs/学习记录/01-initramfs启动与内核重编.md`:77-77。

走读。

1. `mkfs.ext4 -d system_root` 创建 ext4 并将暂存树写入镜像。AAOS 构建把创建文件系统和填充拆为两步，并按产品配置应用权限、标签、校验数据和稀疏格式。见第 6 章。
2. `-L system` 把 ext4 卷标设为 `system`。第 18 章 18.1.4 节中的 AAOS 产物卷标为 `/`。
3. `cpio -H newc` 将暂存树制成 newc 归档，gzip 再压缩归档。`-n` 去掉 gzip 头部的原文件名和时间戳。归档本身的条目元数据仍影响结果。
4. 本机产物 `system.img` 为 67108864 字节（64 MiB），`initramfs.cpio.gz` 为 856462 字节。

## A.2 首阶段对照

```cpp
int FirstStageMain(int argc, char ** argv) {
    std::cout << "Mini Android init, first stage." << std::endl;

    if (mount("proc", "/proc", "proc", 0, nullptr) == -1) {
        std::cerr << "Failed to mount /proc" << std::endl;
    }

    if (mount("sysfs", "/sys", "sysfs", 0, nullptr) == -1) {
        std::cerr << "Failed to mount /sys" << std::endl;
    }

    if (mount("devtmpfs", "/dev", "devtmpfs", 0, nullptr) == -1) {
        std::cerr << "Failed to mount /dev" << std::endl;
    }

    if (!DoFirstStageMount()) {
        std::cerr << "DoFirstStageMount failed" << std::endl;
        return 1;
    }

    // while(true) {
    //     pause();
    // }

    char* next_argv[] = {(char*)"/system/bin/init", (char*)"selinux_setup", nullptr};
    execv("/system/bin/init", next_argv);

    std::cerr << "execv failed, errno = " << errno << std::endl;
    return 1;
}
```

`M:src/first_stage_init.cpp`:11-40。

走读。Mini 的首阶段做四件事：

1. `mount("proc", "/proc", "proc", 0, nullptr)`。
2. `mount("sysfs", "/sys", "sysfs", 0, nullptr)`。
3. `mount("devtmpfs", "/dev", "devtmpfs", 0, nullptr)`。
4. `DoFirstStageMount()` 挂 system，然后 `execv("/system/bin/init", {"selinux_setup"})`。

Mini 在用户态显式挂载 devtmpfs，从内核取得 `/dev/vda` 等节点。实验内核配置为 `CONFIG_DEVTMPFS=y`，且 `CONFIG_DEVTMPFS_MOUNT` 未启用。AAOS 第一阶段把 tmpfs 挂到 `/dev`，按启动需要生成节点。第二阶段的 ueventd 接手通用节点维护、权限与标签。两条路径的机制见第 11 章 11.12 与 11.14 节。

```cpp
bool DoFirstStageMount() {
    if (mkdir("/system", 0555) == -1 && errno != EEXIST) {
        std::cerr << "Failed to create /system." << std::endl;
        return false;
    }
    if (mount("/dev/vda", "/system", "ext4", 0, nullptr) == -1) {
        std::cerr << "Failed to mount /dev/vda at /system, errno = " << errno << std::endl;
        return false;
    }
    if (access("/system/bin/init", X_OK) == -1) {
        std::cerr << "/system/bin/init not accessible, errno = " << errno << std::endl;
        return false;
    }
    std::cout << "Mounted /dev/vda at /system, /system/bin/init ready." << std::endl;
    return true;
}
```

`M:src/first_stage_mount.cpp`:9-24。

走读。Mini 的 system 挂载：

1. `mkdir("/system", 0555)`，EEXIST 容忍。
2. `mount("/dev/vda", "/system", "ext4", 0, nullptr)`——**直接写死设备名与文件系统类型**。
3. `access("/system/bin/init", X_OK)` 检查第二阶段 init 可执行。

挂载源由实验约定为 `/dev/vda`。如果 QEMU 未接入 virtio 块设备，内核无法注册 vda，`mount` 便会以 `ENOENT` 失败。第四阶段学习记录曾复现此问题，缺失的是 QEMU 的 `-drive` 参数。 [Mini 的挂载排查路线](../Mini启动链原理/12-挂载失败的三种样子.md)

1. AAOS 第一阶段从 fstab 和所需设备的 uevent 出发，解析物理节点、创建逻辑分区和 AVB 所需映射，再按条目挂载。见第 11 章。
2. Mini 以 initramfs 为根，system 镜像挂在 `/system`，其 `bin/init` 就对应运行中的 `/system/bin/init`。AAOS 在本书讨论的 system-as-root 布局中，首阶段挂好 system 后切换根，运行时路径由镜像内的 `system/` 层提供。见第 6 章。
3. AAOS 自第二阶段开始的 `mount_all --early` 与 `--late` 处理其余 fstab 条目和挂载结果，`/data` 的元数据加密属于这条后续路径。见第 13 章。

## A.3 阶段接力对照

```cpp
int main(int argc, char* argv[]) {
    std::cout << "Mini-Android init (second stage ELF), " << argc << " argument(s):" << std::endl;
    for (int i = 0; i < argc; i++) {
        std::cout << "  argv[" << i << "] = " << argv[i] << std::endl;
    }

    if (argc > 1) {
        if (strcmp(argv[1], "selinux_setup") == 0) {
            return SetupSelinux(argv);
        }
        if (strcmp(argv[1], "second_stage") == 0) {
            return SecondStageMain(argc, argv);
        }
    }

    // AAOS 在 system-as-root 布局下会回落到 FirstStageMain;
    // Mini 恒为独立 ramdisk,首阶段是另一个 ELF,未知参数视为错误。
    std::cerr << "Unknown stage argument" << std::endl;
    return 1;
}
```

`M:src/main.cpp`:10-29。

首阶段 ELF 单独启动。Mini 的第二个 ELF 以 `argv[1]` 选择 SELinux 模拟阶段或服务监管阶段，其他入口参数会报错并退出。AAOS 13 的入口还能按参数分流到 ueventd、子上下文或第一阶段等路径。见第 11 章 11.1 与 11.2 节。

```cpp
int SetupSelinux(char **argv) {
    std::cout << "Mini-Android init (selinux setup): policy load simulated." << std::endl;
    
    char* next_argv[] = {argv[0], (char*)"second_stage", nullptr};
    execv(argv[0], next_argv);

    std::cerr << "execv failed, errno = " << errno << std::endl;
    return 1;
}
```

`M:src/selinux.cpp`:7-15。

Mini 在此阶段打印 `policy load simulated`，再以 `second_stage` 参数执行同一个 ELF。AAOS 的对应阶段加载策略、完成域转换，并按需编排 snapuserd。见第 12 章。

两套实现各用两次 `execv` 串起三个阶段。成功的 `execv` 替换进程映像，并保留 PID。Mini 第二阶段进入 `wait()` 监管循环，AAOS 第二阶段进入 epoll 事件循环。 [Mini 的进程映像与保留状态](../Mini启动链原理/16-跨过execv什么会留下来.md)

## A.4 init.rc 对照

Mini 的第二阶段解析实验 rc 里的服务，依配置启动并持续监管。当前配置包括两个使用同一程序的服务。

```rc
# Mini Android boot config (init.rc subset)

service logserv /system/bin/logserv 5
    socket logdw dgram 0666
    oneshot

service quickdie /system/bin/logserv 2
```

`M:system_root/etc/init.rc`:1-7。

1. `service logserv /system/bin/logserv 5` 给程序传入次数 `5`，每秒打印一次，计数完成后正常退出。
2. `socket logdw dgram 0666` 让 init 为该服务预先创建名为 `logdw` 的 Unix 域数据报套接字。三个字段均为必填。当前实现只接受 `dgram`，`0666` 八进制模式会被解析和保存。抽象地址没有文件节点可设置该模式。
3. `oneshot` 把该服务标记为退出后停止。解析器默认为 `false`，因此 `quickdie` 每运行约两秒退出一次，每次退出都进入重启分支。本配置没有给 `quickdie` 声明 socket。

### A.4.1 服务退出与重启

Mini 在 `wait()` 返回后按 PID 找回服务，更新服务记录并执行重启策略。

```cpp
    while (true) {
        int status = 0;
        pid_t pid = wait(&status);
        if (pid == -1) {
            pause();
            continue;
        }

        size_t hit = services.size();
        for (size_t i = 0; i < services.size(); i++) {
            if (services[i].pid == pid) {
                hit = i;
                break;
            }
        }
...
        if (svc.oneshot) {
            std::cout << "Service " << svc.name << " is oneshot, not restarted" << std::endl;
            svc.pid = -1;
        } else {
            std::cout << "Restarting service " << svc.name << std::endl;
            svc.pid = StartService(svc);
        }
    }
```

`M:src/init.cpp`:32-46,60-67。

Mini 的 2026-10-10 QEMU 运行记录显示，两个服务均被启动。`quickdie` 反复以退出码 0 结束并触发 `Restarting`。`logserv` 打印至 `tick 5/5` 后维持停止。一次正常退出也能触发非 oneshot 服务的监管分支。 [Mini 学习记录第 04 篇](../Mini启动链原理/20-监管循环为什么这样写.md)

AAOS 同样保留服务表和 PID 关联。其第二阶段在事件循环里处理子进程退出，`ServiceList` 按 PID 找到 `Service` 并调用 `Reap`。可自动重启的服务进入 `SVC_RESTARTING`，主循环根据 `time_started + restart_period` 安排下一次启动。

```cpp
        if (!(s->flags() & SVC_RESTARTING)) continue;

        auto restart_time = s->time_started() + s->restart_period();
        if (boot_clock::now() > restart_time) {
            if (auto result = s->Start(); !result.ok()) {
                LOG(ERROR) << "Could not restart process '" << s->name() << "': " << result.error();
            }
        } else {
            if (!next_process_action_time || restart_time < *next_process_action_time) {
                next_process_action_time = restart_time;
            }
```

`system/core/init/init.cpp`:366-376。

AAOS 的 rc 还包含分区目录加载、`import`、动作段和属性触发器。入口和触发顺序见第 12 章 12.11 与 12.12 节。

### A.4.2 socket 跨 execv 交付

Mini 在 fork 前绑定 socket，子进程把已打开的文件描述符传进服务的下一份进程映像。

1. `SOCK_DGRAM | SOCK_CLOEXEC` 创建 Unix 域数据报 socket。地址的第一个字节保持为 NUL，后面写入 `logdw`，构成抽象地址 `\0logdw`。日志用 `@logdw` 显示它。
2. 子进程在 `execv` 前清除该描述符的 `FD_CLOEXEC` 位，并把描述符编号放进 `ANDROID_SOCKET_logdw`。父进程关闭自己的副本。服务通过环境变量找到继承的描述符，再用 `getsockname()` 核对地址。
3. AAOS 的日志守护进程 `logd` 为 `/dev/socket/logdw` 声明文件系统 socket，并指定 `dgram+passcred`、权限 `0222` 和属主、属组 `logd`。`passcred` 启用 `SO_PASSCRED`，使接收者能够取得发送者的凭证。Mini 当前实现到描述符交付这一环，日志接收和发送者凭证仍在实验范围之外。

```cpp
    if (fcntl(fd, F_SETFD, flags & ~FD_CLOEXEC) == -1) {
        std::cerr << "F_SETFD failed for socket "
                  << socket_desc.name
                  << ", errno = " << errno << std::endl;
        return false;
    }

    std::string env_name = "ANDROID_SOCKET_" + socket_desc.name;
    std::string env_value = std::to_string(fd);

    if (setenv(env_name.c_str(), env_value.c_str(), 1) == -1) {
        std::cerr << "setenv failed for socket "
                  << socket_desc.name
                  << ", errno = " << errno << std::endl;
        return false;
    }

    std::cout << "Published " << env_name
              << "=" << env_value << std::endl;
```

`M:src/service.cpp`:65-83。

2026-11-16 的 Mini QEMU 原始记录显示编号 3 已跨过 `execv`，只有带 socket 声明的服务继承了对应描述符。两个子进程并发运行，行间先后以本次记录为准。

```text
2 service(s) parsed:
Created socket logdw for service logserv, fd = 3
Started service logserv (pid 102)
Started service quickdie (pid 103)
Published ANDROID_SOCKET_logdw=3
pid 103: no ANDROID_SOCKET_logdw
pid 102: inherited socket fd = 3, abstract address = @logdw
```

`M:docs/学习记录/05-日志系统与socket交付.md`:83-89。

想查看绑定前后的描述符状态，可沿 Mini 的教学章节复跑。 [Mini 启动链原理第 26 篇](../Mini启动链原理/26-fd怎么交到服务手里.md)

## A.5 逐层对照表

| 层次 | AAOS13 | Mini_Android | 差异性质 |
| --- | --- | --- | --- |
| 构建系统 | Soong + Make，模块依赖图 | 三条 g++ 命令 | 省略 |
| 分区布局 | GPT + super 动态分区 + A/B | 单个 virtio 块设备 | 省略 |
| system 镜像 | 可选稀疏，构建写入权限、标签、AVB 数据 | 原始 ext4，使用暂存树的基础文件元数据 | 镜像加工 |
| 文件系统制作 | mke2fs + e2fsdroid 两步 | mkfs.ext4 -d 一步 | 简化 |
| 引导镜像 | boot/init_boot/vendor_boot/dtbo/vbmeta | bzImage + initramfs.cpio.gz | 简化 |
| 校验 | AVB + dm-verity | 无 | 省略 |
| /dev | tmpfs + ueventd | devtmpfs | 不同路线 |
| 首阶段挂载 | fstab、设备发现、按需建 dm 映射 | 固定 `/dev/vda` 与 ext4 | 挂载决策 |
| 根切换 | SwitchRoot + FreeRamdisk | 无，保持 initramfs 为根 | 不同布局 |
| 阶段接力 | 两次 execv（三阶段） | 两次 execv（三阶段） | 一致 |
| SELinux | 完整策略加载 + 域转换 | 打印模拟 | 省略 |
| init.rc | 分区目录、`import`、动作段、属性触发器、服务选项 | `service`、`socket`、`oneshot` | 配置子集 |
| 服务监管 | `ServiceList`、`Reap`、按 `restart_period` 调度 | 解析后的服务表、`wait()`、退出后直接重启非 oneshot 服务 | 重启时机 |
| socket 交付 | `/dev/socket`、支持属主与权限和 `passcred`、环境变量告知描述符 | 抽象地址、仅 `dgram`、环境变量告知描述符 | 地址与选项 |
| 属性系统 | 完整 property_service | 无 | 省略 |
| 包管理 | PMS 扫描 + 安装 | 无 | 省略 |
| 应用框架 | Zygote + SystemServer + ART | 无 | 省略 |
| 烧录 | fastboot/fastbootd + OTA | QEMU -kernel/-initrd/-drive | 不同载体 |

## A.6 Mini 已经验证了哪些结论

1. **根归档可展开为内存根目录。** Mini 用 newc 归档把首阶段 ELF 装入 initramfs，内核解包后按 `rdinit=/init` 启动 PID 1。见第 11 章 11.11 节。
2. **挂载点和镜像内部布局共同决定路径。** Mini 将 ext4 挂在 `/system`，因此第二阶段 ELF 应位于镜像内的 `/bin/init`。若镜像内容额外嵌套一层 `system/`，进程看到的路径就成了 `/system/system/bin/init`。在主机用 `debugfs -R 'ls -l /'` 查镜像根即可定位。见第 18 章 18.1.3 节。
3. **进程映像可以分阶段替换。** 两次 `execv` 依次交接到 SELinux 模拟入口和第二阶段入口，第二阶段开始解析 rc 并启动服务。见 A.3 节。
4. **服务监管按服务项跟踪退出。** `logserv` 与 `quickdie` 运行同一个 ELF，服务配置和记录中的 PID 分别决定退出后停止和重启。见 A.4.1 节。
5. **已打开的描述符可跨 `execv` 交付。** `logserv` 在自己的进程中解析到描述符，并以 `getsockname()` 核对抽象地址。见 A.4.2 节。

## A.7 从 Mini 走到 AAOS 的差距清单

根据要扩展的能力选择依赖路径。

1. **适配更多设备。** 先学习 uevent、GPT 和 `by-name`，再学习用 fstab 选择分区和挂载标志。Mini 的设备发现适配停留在固定的 `/dev/vda`。见第 3 章和第 11 章 11.14 节。
2. **接入真正的分区布局。** 按分区表核对物理设备，沿 liblp 的区段建立 dm-linear 映射，再看 AVB 和根切换的工作。见第 3、6 章与第 11 章 11.16 节。
3. **加入安全策略和服务编排。** Mini 已有 rc 解析后的服务表、动态监管与 socket 交付。AAOS 还涉及真实 SELinux 策略、属性服务、动作队列、分区 rc 目录与更丰富的退出和重启规则。见第 12 章。
4. **运行 Android 应用。** 从构建模块归属、镜像中的 APK 和元数据开始，再查 PMS 扫描、安装和应用数据目录。见第 5 章、第 14 章和第 15 章。
