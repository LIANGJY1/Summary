# 附录 A：Mini_Android 对照

Mini_Android 用一个独立 ramdisk、一块 64 MiB ext4 镜像和两个静态编译的 init ELF，把 Android 启动链里的挂载、三阶段 `execv` 切换、服务监管与 socket 跨进程交付压缩到可单机 QEMU 观测的最小实验。本文先给出 **逐层对照架构表** 与 **启动链映射图**，再按关键环节展示 `M:` 真实源码、QEMU 实测日志与从 Mini 演进到 AAOS 13 的差距路线图。

> 源码前缀 `M:` 与工具口径见 [00-全书导读](../00-全书导读.md)；需要动手逐篇复现实验时，配合伴侣系列 [Mini 启动链原理·总纲与学习路线](../../Mini启动链原理/00-总纲与学习路线.md)。

---

## A.1 启动链映射与逐层对照架构表

```mermaid
flowchart LR
    subgraph Mini["Mini_Android 最小启动链 (QEMU)"]
        direction TB
        M0["QEMU -kernel / -initrd / -drive"]
        M1["init-static (PID 1)<br/>挂 proc/sysfs/devtmpfs<br/>写死 mount /dev/vda → /system"]
        M2["execv /system/bin/init selinux_setup<br/>打印 policy load simulated"]
        M3["execv /system/bin/init second_stage<br/>解析极简 init.rc / wait() 重启<br/>抽象 socket @logdw 跨 execv 交付"]
        M0 --> M1 --> M2 --> M3
    end

    subgraph AAOS["AAOS 13 生产启动链"]
        direction TB
        A0["Bootloader 选槽 + AVB 验签<br/>加载内核 / init_boot / vendor_boot"]
        A1["init 第一阶段 (PID 1)<br/>tmpfs /dev + uevent + fstab<br/>liblp 建 dm-linear / dm-verity + SwitchRoot"]
        A2["execv /system/bin/init selinux_setup<br/>加载真实 SELinux 策略 + 域转换"]
        A3["execv /system/bin/init second_stage<br/>属性服务 / 分区 rc 触发链 / epoll 监管<br/>mount_all /data FBE → Zygote → PMS"]
        A0 --> A1 --> A2 --> A3
    end

    M1 -.->|"省去 fstab/dm/SwitchRoot"| A1
    M2 -.->|"三阶段 execv 结构一致"| A2
    M3 -.->|"服务监管与 fd 交付原理同源"| A3
```

| 层次 | AAOS 13 | Mini_Android | 差异性质 |
| --- | --- | --- | --- |
| 构建系统 | Soong + Make，模块依赖图 | 三条 `g++ -static` 命令 | 省略 |
| 分区布局 | GPT + `super` 动态分区 + A/B 槽位 | 单个 virtio 块设备（`/dev/vda`） | 省略 |
| `system` 镜像 | 可选稀疏，写入权限、SELinux 标签与 AVB 数据 | 原始 ext4（64 MiB），仅含暂存树基础元数据 | 镜像加工 |
| 文件系统制作 | `mke2fs` + `e2fsdroid` 两步 | `mkfs.ext4 -d` 一步 | 简化 |
| 引导镜像 | `boot` / `init_boot` / `vendor_boot` / `dtbo` / `vbmeta` | `bzImage` + `initramfs.cpio.gz` | 简化 |
| 完整性校验 | AVB + `dm-verity` + FEC | 无 | 省略 |
| `/dev` 节点机制 | `tmpfs` + `ueventd` | 用户态显式挂载 `devtmpfs` | 不同路线 |
| 首阶段挂载 | `fstab` + uevent 设备发现 + 动态映射 `dm` | 写死 `/dev/vda` 与 `ext4` | 挂载决策 |
| 根文件系统切换 | `SwitchRoot` + `FreeRamdisk`（system-as-root） | 无，保持 initramfs 为根，镜像挂在 `/system` | 不同布局 |
| 阶段切换 | 两次 `execv`（三阶段，保留 PID 1） | 两次 `execv`（三阶段，保留 PID 1） | **一致** |
| SELinux | 完整策略加载 + 域转换 + `snapuserd` 编排 | 打印 `policy load simulated` | 省略 |
| `init.rc` 语法 | 分区目录、`import`、动作段、属性触发器、丰富选项 | 仅 `service`、`socket`、`oneshot` 子集 | 配置子集 |
| 服务监管 | `ServiceList`、`Reap`、epoll 按 `restart_period` 调度 | 服务表 + `wait()` 阻塞循环，非 `oneshot` 立即重启 | 重启时机 |
| socket 交付 | `/dev/socket/*`、属主权限、`SO_PASSCRED`、环境变量传 fd | 抽象地址 `@logdw`、仅 `dgram`、环境变量传 fd | 地址与选项 |
| 属性与框架层 | `property_service` + Zygote + SystemServer + PMS | 无 | 省略 |
| 烧录载体 | `fastboot` / `fastbootd` + OTA / Virtual A/B | QEMU `-kernel` / `-initrd` / `-drive` | 不同载体 |

---

## A.2 产物构建与镜像制作对照

Mini_Android 在 QEMU 上运行 x86_64 的 AAOS 13 内核，用户态三个 ELF 全部使用 `-static` 静态链接（在尚无 `/system/lib64` 与 APEX 运行时时即可直接启动，对比 AAOS 的动态库与 APEX 机制见 [第 1 章](../01-基础篇/01-块设备与分区.md) 与 [第 12 章](../04-开机与挂载篇/12-init第二阶段与SELinux触发链.md)）：

```bash
g++ -std=c++17 -Wall -Wextra -g -static \
    src/first_stage_main.cpp src/first_stage_init.cpp src/first_stage_mount.cpp \
    -o build/init-static

g++ -std=c++17 -Wall -Wextra -g -static \
    src/main.cpp src/selinux.cpp src/init.cpp src/init_rc.cpp src/service.cpp \
    -o build/init-second-stage

g++ -std=c++17 -Wall -Wextra -g -static \
    src/logserv.cpp -o build/logserv
```

来源：`M:scripts/build.sh:1-28`。镜像与归档制作命令（分别取自 `M:docs/学习记录/02-双ELF与system镜像.md:139` 与 `M:docs/学习记录/01-initramfs启动与内核重编.md:77`）：

```bash
mkfs.ext4 -d system_root -L system build/system.img 64M
(cd rootfs && find . -print0 | cpio --null --quiet -o -H newc | gzip -9 -n > ../build/initramfs.cpio.gz)
```

本机产物实测：`system.img` 为 `67108864` 字节（64 MiB，卷标 `system`，而 AAOS system-as-root 产物卷标为 `/`），`initramfs.cpio.gz` 为 `856462` 字节（`gzip -n` 去除文件名与时间戳）。对比 AAOS 两步制像与稀疏打包见 [第 6 章](../02-构建篇/06-镜像打包与稀疏格式.md)。

---

## A.3 首阶段挂载与三阶段 `execv` 切换

### 首阶段初始化与挂载

```cpp
int FirstStageMain(int argc, char ** argv) {
    std::cout << "Mini Android init, first stage." << std::endl;
    mount("proc", "/proc", "proc", 0, nullptr);
    mount("sysfs", "/sys", "sysfs", 0, nullptr);
    mount("devtmpfs", "/dev", "devtmpfs", 0, nullptr);

    if (!DoFirstStageMount()) return 1;

    char* next_argv[] = {(char*)"/system/bin/init", (char*)"selinux_setup", nullptr};
    execv("/system/bin/init", next_argv);
    return 1;
}
```

```cpp
bool DoFirstStageMount() {
    if (mkdir("/system", 0555) == -1 && errno != EEXIST) return false;
    if (mount("/dev/vda", "/system", "ext4", 0, nullptr) == -1) return false;
    if (access("/system/bin/init", X_OK) == -1) return false;
    std::cout << "Mounted /dev/vda at /system, /system/bin/init ready." << std::endl;
    return true;
}
```

来源：`M:src/first_stage_init.cpp:11-40`、`M:src/first_stage_mount.cpp:9-24`（精简错误打印）。

- **`/dev` 路线**：实验内核为 `CONFIG_DEVTMPFS=y` 且未启用 `CONFIG_DEVTMPFS_MOUNT`，因此 Mini 在用户态显式挂载 `devtmpfs` 获取 `/dev/vda`。AAOS 第一阶段挂载 `tmpfs` 并按 uevent 生成节点，第二阶段交由 `ueventd` 维护权限与 SELinux 标签（详见 [第 11 章](../04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)）。
- **挂载失败排查**：若 QEMU 漏传 `-drive` 参数，内核未注册 `vda`，`mount` 直接以 `ENOENT` 失败（详见伴侣篇 [挂载失败的三种样子](../../Mini启动链原理/12-挂载失败的三种样子.md)）。

### 两次 `execv` 串起三阶段

第二个 ELF 根据 `argv[1]` 分流到 `SetupSelinux` 与 `SecondStageMain`（`M:src/main.cpp:10-29`、`M:src/selinux.cpp:7-15`）：

```cpp
int main(int argc, char* argv[]) {
    if (argc > 1) {
        if (strcmp(argv[1], "selinux_setup") == 0) return SetupSelinux(argv);
        if (strcmp(argv[1], "second_stage") == 0)  return SecondStageMain(argc, argv);
    }
    std::cerr << "Unknown stage argument" << std::endl;
    return 1;
}

int SetupSelinux(char **argv) {
    std::cout << "Mini-Android init (selinux setup): policy load simulated." << std::endl;
    char* next_argv[] = {argv[0], (char*)"second_stage", nullptr};
    execv(argv[0], next_argv);
    return 1;
}
```

Mini 与 AAOS 都通过两次 `execv` 替换进程映像同时保持 PID 1 不变（见 [第 4 章](../01-基础篇/04-进程与init.md)、[第 12 章](../04-开机与挂载篇/12-init第二阶段与SELinux触发链.md) 及 [跨过 execv 什么会留下来](../../Mini启动链原理/16-跨过execv什么会留下来.md)）。

---

## A.4 `init.rc` 监管循环与 socket 跨 `execv` 交付

Mini 的精简 `init.rc` 用同一个二进制声明了两个行为不同的服务（`M:system_root/etc/init.rc:1-7`）：

```rc
service logserv /system/bin/logserv 5
    socket logdw dgram 0666
    oneshot

service quickdie /system/bin/logserv 2
```

### 服务退出与重启策略

Mini 在 `wait()` 返回后按 PID 查表，非 `oneshot` 服务立即拉起（`M:src/init.cpp:32-46,60-67`）：

```cpp
while (true) {
    int status = 0;
    pid_t pid = wait(&status);
    if (pid == -1) { pause(); continue; }
    // 按 pid 在 services 中定位 svc ...
    if (svc.oneshot) {
        std::cout << "Service " << svc.name << " is oneshot, not restarted" << std::endl;
        svc.pid = -1;
    } else {
        std::cout << "Restarting service " << svc.name << std::endl;
        svc.pid = StartService(svc);
    }
}
```

2026-10-10 QEMU 实测显示：`quickdie` 即使以退出码 0 正常结束也会触发 `Restarting`；`logserv` 打印至 `tick 5/5` 后停止不再重启（详见 [监管循环为什么这样写](../../Mini启动链原理/20-监管循环为什么这样写.md)）。对比 AAOS 13 的 `ServiceList` 监管逻辑（`system/core/init/init.cpp:366-376`），它基于 `boot_clock` 与 `restart_period` 在 epoll 事件循环中节流调度：

```cpp
if (!(s->flags() & SVC_RESTARTING)) continue;
auto restart_time = s->time_started() + s->restart_period();
if (boot_clock::now() > restart_time) {
    if (auto result = s->Start(); !result.ok()) {
        LOG(ERROR) << "Could not restart process '" << s->name() << "': " << result.error();
    }
} else if (!next_process_action_time || restart_time < *next_process_action_time) {
    next_process_action_time = restart_time;
}
```

### socket 跨 `execv` 交付实证

Mini 在 `fork` 前创建 `SOCK_DGRAM | SOCK_CLOEXEC` 抽象域 socket（`\0logdw`），子进程在 `execv` 前清除 `FD_CLOEXEC` 并通过环境变量 `ANDROID_SOCKET_logdw` 公布 fd 编号，父进程关闭自身副本（`M:src/service.cpp:65-83`）：

```cpp
if (fcntl(fd, F_SETFD, flags & ~FD_CLOEXEC) == -1) return false;
std::string env_name = "ANDROID_SOCKET_" + socket_desc.name;
std::string env_value = std::to_string(fd);
if (setenv(env_name.c_str(), env_value.c_str(), 1) == -1) return false;
std::cout << "Published " << env_name << "=" << env_value << std::endl;
```

2026-11-16 QEMU 原始运行记录（`M:docs/学习记录/05-日志系统与socket交付.md:83-89`）证实 fd=3 成功跨过 `execv`，且仅声明了 `socket` 的 `logserv` 继承该描述符（详见 [fd 怎么交到服务手里](../../Mini启动链原理/26-fd怎么交到服务手里.md)）：

```text
2 service(s) parsed:
Created socket logdw for service logserv, fd = 3
Started service logserv (pid 102)
Started service quickdie (pid 103)
Published ANDROID_SOCKET_logdw=3
pid 103: no ANDROID_SOCKET_logdw
pid 102: inherited socket fd = 3, abstract address = @logdw
```

---

## A.5 Mini 已经验证的 5 条核心结论

1. **根归档可展开为内存根目录**：newc cpio 归档将首阶段 ELF 装入 initramfs，内核解包后按 `rdinit=/init` 启动 PID 1（[第 11 章](../04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)）。
2. **挂载点与镜像内部布局共同决定路径**：Mini 将 ext4 挂在 `/system`，因此镜像根内必须是 `/bin/init`；若多套一层 `system/`，运行期路径会变成 `/system/system/bin/init`——在主机用 `debugfs -R 'ls -l /'` 即可秒定位（[端到端验证手册](01-端到端验证手册.md)）。
3. **进程映像可保持 PID 1 分阶段替换**：两次 `execv` 依次完成首阶段 → SELinux 阶段 → 第二阶段监管切换。
4. **服务监管按服务表与 PID 跟踪退出**：同一 ELF 可依 `oneshot` 策略分别走停止与自动重启分支。
5. **已打开的描述符可跨 `execv` 精确交付**：通过清除 `FD_CLOEXEC` 与 `ANDROID_SOCKET_*` 环境变量，服务进程可直接继承并用 `getsockname()` 核验 socket。

---

## A.6 从 Mini 到 AAOS 13 的差距演进路线图

如果想沿着 Mini 的地基逐步补齐到完整 AAOS 13 能力，按依赖关系分四阶推进：

| 演进阶段 | 核心缺口 | 必读章节 |
| --- | --- | --- |
| **阶段 1：设备发现与挂载声明** | 从写死 `/dev/vda` 升级为 uevent 监听、GPT `by-name` 与 `fstab` 声明式挂载 | [第 1 章](../01-基础篇/01-块设备与分区.md)、[第 3 章](../01-基础篇/03-挂载与目录树.md)、[第 11 章](../04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md) |
| **阶段 2：动态分区、验签与根切换** | 引入 `super` + `liblp` 建 `dm-linear`，叠加 AVB / `dm-verity` 与 `SwitchRoot` | [第 6 章](../02-构建篇/06-镜像打包与稀疏格式.md)、[第 7 章](../02-构建篇/07-AVB校验与镜像签名.md)、[第 11 章](../04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md) |
| **阶段 3：安全域、属性与数据加密** | 补齐真实 SELinux 策略与域转换、属性服务、分区 `rc` 触发链与 `/data` 两段 `mount_all` + FBE | [第 12 章](../04-开机与挂载篇/12-init第二阶段与SELinux触发链.md)、[第 13 章](../04-开机与挂载篇/13-数据分区挂载与加密.md) |
| **阶段 4：应用生态与数据隔离** | 打通构建模块暂存、Zygote/SystemServer、PMS 扫描、四阶段安装与 CE/DE 挂载命名空间 | [第 5 章](../02-构建篇/05-模块归属与分区暂存.md)、[第 14 章](../05-应用与数据篇/14-预置应用包扫描.md)、[第 15 章](../05-应用与数据篇/15-APK安装与四阶段提交.md)、[第 17 章](../05-应用与数据篇/17-应用数据目录与存储视图.md) |

---

[← 上一章：端到端验证手册](01-端到端验证手册.md) | [返回总目录](../README.md) | [下一章：附录 B：全书术语表 →](03-附录B-全书术语表.md)
