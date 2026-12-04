# 第 12 章 init 第二阶段与 SELinux 触发链

在车机或底层驱动联调中，最容易让人怀疑人生的报错莫过于：

```text
open("/dev/my_can_bus", O_RDWR) failed: EACCES (Permission denied)
```

查了 `ls -l`，文件权限是 `0666`；查了进程 UID，明明是 `root`（UID 0）。直到打开 `dmesg`，一行审计日志才揭开真相：

```text
avc: denied { read write } for pid=612 comm="can_daemon" name="my_can_bus"
scontext=u:r:hal_vehicle_default:s0 tcontext=u:object_r:device:s0 tclass=chr_file permissive=0
```

另一类高频谜题同样发生在 `init` 第二阶段：明明在 `/vendor/etc/init/` 下写了 `.rc` 文件，服务却纹丝不动；或者用 `setprop` 改了一个属性，期待的 `on property:` 触发器却毫无反应。

第 11 章结尾，第一阶段 `init` 挂好 `system` 并切根，通过 `execv("/system/bin/init", {"init", "selinux_setup"})` 交棒给了完整版 `init`。此刻 `system` 已可读，但系统离“能安全跑起成百上千个服务”还缺三块地基：**强制访问控制（SELinux）尚未生效、全局属性系统尚未初始化、各分区的 `.rc` 启动剧本尚未编排成触发链**。

本章沿时间轴走完 **SELinux 阶段** 与 **第二阶段**，拆解安全域转换、属性跨进程同步、`late-init` 触发链编排、APEX 激活与启动阶段计时。

---

## 12.1 SELinux 阶段：先立规矩，再换域

**SELinux（Security-Enhanced Linux）** 是 Linux 内核的强制访问控制（MAC）引擎。传统 Unix 自主访问控制（DAC，即 UID/GID + rwx 权限位）存在一个致命弱点：一旦某个 `root` 进程被攻破，攻击者就拥有了整台机器的最高权限。

SELinux 引入最小权限模型，给系统里的所有主体与客体贴上安全上下文：
- 每个进程运行在一个**域（Domain）**中（如 `u:r:init:s0`、`u:r:hal_vehicle_default:s0`）；
- 每个文件、设备节点、socket 拥有一个**标签（Label / Type）**（如 `u:object_r:init_exec:s0`）；
- 内核策略白名单精确规定“哪个域能对哪个标签执行哪些操作”——**哪怕进程 UID 是 0（root），只要策略没放行，一样会被内核拦截并记录 `avc: denied`**。

```mermaid
sequenceDiagram
    participant PID1 as PID 1 (kernel 域)
    participant Snap as snapuserd (Virtual A/B 时)
    participant Kernel as Linux 内核 (/sys/fs/selinux)
    participant Props as 属性系统 & .rc 解析

    Note over PID1: 入口: /system/bin/init selinux_setup
    PID1->>PID1: MountMissingSystemPartitions() + PrepareApexSepolicy()
    PID1->>Snap: 步骤1: snapuserd 在线时读入完整 sepolicy 到内存
    PID1->>Snap: 步骤2-3: 重写 dm-user 表 flush I/O 并终止旧 snapuserd
    PID1->>Kernel: 步骤4: security_load_policy() 写入策略 + /dev/selinux restorecon
    PID1->>Snap: 步骤5: 重启 snapuserd 附着到新 dm-user 设备
    PID1->>Kernel: SelinuxSetEnforcement() 开启 enforcing
    PID1->>PID1: restorecon("/system/bin/init")
    PID1->>PID1: execv("/system/bin/init", {"init", "second_stage"})
    Note over PID1: 域转换完成: kernel 域 -> init 域
    PID1->>Props: PropertyInit() -> StartPropertyService() -> LoadBootScripts()
```

### `SetupSelinux` 的严格时序与 Virtual A/B 协调

SELinux 阶段入口为 `SetupSelinux()`（`system/core/init/selinux.cpp:938-984`），顺序绝不可颠倒：

1. **补挂系统分区并读取策略**：调用 `MountMissingSystemPartitions()` 补挂部分配置下推迟的系统分区，通过 `PrepareApexSepolicy()` 与 `ReadPolicy(&policy)` 将各分区与 APEX 的策略片段完整读入内存字符串。
2. **Virtual A/B 下的五步协调 `snapuserd`（`selinux.cpp:923-937`）**：这是一个极易被忽略的工程精妙之处。如果设备正处于 Virtual A/B OTA 后的首次启动（第 9 章），`system` 等动态分区运行在快照设备上，读取策略文件本身离不开 `snapuserd` 提供用户态 I/O；但旧的 `snapuserd` 运行在内核特权域下，一旦加载新策略就会立刻触发大量审计告警。因此 `init` 设计了五步安全替换窗口：
   - ① 在旧 `snapuserd` 运行时将策略完整读入内存；
   - ② 重写快照 dm 表生成新的 `dm-user` 设备并 flush I/O；
   - ③ 杀掉旧 `snapuserd`（此后在恢复前绝不读 `/system`）；
   - ④ 调 `LoadSelinuxPolicy()`（`selinux.cpp:914-921`）经 `/sys/fs/selinux` 将策略写入内核，并对 `/dev` 做关键 `restorecon`；
   - ⑤ 重新拉起受策略约束的新 `snapuserd` 并附着到新 `dm-user` 设备。
3. **关键路径 `restorecon` 必须赶在 `enforcing` 之前**：看 `SetupSelinux()` 的收尾逻辑（`system/core/init/selinux.cpp:964-984`）：
   ```cpp
   LoadSelinuxPolicy(policy);
   if (snapuserd_helper) {
       snapuserd_helper->FinishTransition();
       snapuserd_helper = nullptr;
   }
   if (selinux_android_restorecon("/dev/selinux/", SELINUX_ANDROID_RESTORECON_RECURSE) == -1) {
       PLOG(FATAL) << "restorecon failed of /dev/selinux failed";
   }
   SelinuxSetEnforcement();
   ```
   `selinux_android_restorecon("/dev/selinux/", RECURSE)` 刻意放在 `SelinuxSetEnforcement()` 之前，因为把 tmpfs 文件上下文转换为 `*_contexts_file` 所需的特权，在进入 enforcing 后不应授予任何进程。
4. **第二次 `execv` 完成 `kernel` → `init` 域转换**（`selinux.cpp:986-1002`）：开启 enforcing 并确保 `/system/bin/init` 自身标签就绪后（ext4 在 xattr 存标签，但 recovery ramdisk 等文件系统仍需显式 `restorecon`），执行：
   ```cpp
   if (selinux_android_restorecon("/system/bin/init", 0) == -1) {
       PLOG(FATAL) << "restorecon failed of /system/bin/init failed";
   }
   setenv(kEnvSelinuxStartedAt, std::to_string(start_time.time_since_epoch().count()).c_str(), 1);
   const char* path = "/system/bin/init";
   const char* args[] = {path, "second_stage", nullptr};
   execv(path, const_cast<char**>(args));
   ```
   SELinux 的域转换规则只在 `exec` 系统调用跨越文件标签时生效。正是这次 `execv`，让 PID 1 告别高特权的 `kernel` 域，正式以受策略约束的 `init` 域进入第二阶段。

---

## 12.2 属性系统：按分区覆盖与跨进程同步机制

进入第二阶段（`system/core/init/init.cpp:881-912`）后，`init` 立即清理不需要的暂存挂载点，并初始化系统的全局键值对——**属性系统（System Properties）**。

### 1. 各分区 `build.prop` 的加载顺序与覆盖规则

为什么同一套通用 `system.img` 能适配不同芯片平台和车型？核心靠的就是 `PropertyLoadBootDefaults()`（`system/core/init/property_service.cpp:1054-1120`）的**分级覆盖机制**。

`init` 先把各分区的属性文件按固定顺序读入同一张 `std::map<std::string, std::string>`——**越贴近具体产品的分区越靠后加载，同名键由后者无条件覆盖前者（即便是 `ro.` 只读属性，在合并阶段也允许后覆盖先）**：

1. 第二阶段暂存区（第 11 章跨切根保存的 ramdisk `build.prop`）
2. `/system/build.prop`
3. `/system_ext/etc/build.prop`
4. `/system_dlkm/etc/build.prop`
5. `/vendor/default.prop` → `/vendor/build.prop` → `/vendor_dlkm/etc/build.prop`
6. `/odm_dlkm/etc/build.prop` → `/odm/etc/build.prop`
7. `/product/etc/build.prop`

Android 12 起规范路径统一为 `/<分区>/etc/build.prop`，若探测到高版本分区仍缺失规范路径而仅留旧路径，会直接触发 `LOG(FATAL)`。合并完毕写入共享属性区后，**`ro.` 前缀属性即锁定为只读**，`/second_stage_resources` 暂存区随即被 `UmountSecondStageRes()` 卸载以收缩攻击面。至于保存在 `/data/property/` 的持久化属性 `persist.*`，此时 `/data` 尚未挂载，需留待第 13 章就绪后补载。

### 2. 跨进程同步架构：读直连共享内存，写经 init 鉴权

属性系统并非读写磁盘文件，而是一套高性能的**单写多读共享内存架构**：

- **读路径（零 IPC）**：所有进程在启动时将属性区（位于 `/dev/__properties__/` 下的共享内存区域）以**只读**方式 `mmap` 进自身地址空间。因此 `getprop` 或 `SystemProperties.get()` 直接读内存，耗时微秒级且无需跨进程通信。
- **写路径（经 `/dev/socket/property_service` 鉴权）**：`StartPropertyService()`（`system/core/init/property_service.cpp:1370-1394`）在 `init` 进程内创建流式 socket 并拉起独立线程：
  ```cpp
  socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0, sockets);
  property_set_fd = *CreateSocket(PROP_SERVICE_NAME,
                                    SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK,
                                    false, false, 0666, 0, 0, {});
  listen(property_set_fd, 8);
  auto new_thread = std::thread{PropertyServiceThread};
  ```
  注意属性服务并不是一个独立进程，而是运行在 `init` 进程内的独立线程（与主循环通过保留消息边界的 `SOCK_SEQPACKET` `socketpair` 通信）。这也解释了为什么 `setprop` 走的是 Unix 域 socket 而非 Binder——此时 `servicemanager` 与 Binder 服务体系尚未就绪。
- **鉴权与联动**：任何进程调用 `setprop` 时，属性服务线程先通过 `SO_PEERCRED` 获取对端进程凭证并核对 SELinux 域对目标属性前缀的写权限，拒绝非法篡改（如普通进程改 `ro.*` 或跨权限写 `ctl.start`）；合法写入更新共享内存后，立即通知主循环检查是否有匹配的 **`on property:<键>=<值>`** 触发器并排入执行队列。

这套机制正是 Android 启动期“事件驱动”的核心：例如第 13 章 `/data` 挂载后写入 `ro.crypto.state=encrypted`，触发链即可自动驱动后续 `zygote` 分支。

---

## 12.3 `.rc` 解析与 `late-init` 触发链全景

属性就绪后，`init` 依次调用 `SetupMountNamespaces()`（建立 `bootstrap` 与 `default` 两个挂载命名空间，以隔离 APEX 激活前后的动态链接器配置）和 `LoadBootScripts()`（`system/core/init/init.cpp:307-331`）解析启动剧本。

### 为什么必须在属性之后解析 `.rc`？

看主剧本 `/system/etc/init/hw/init.rc`（`system/core/rootdir/init.rc:7-12`）开头的六条 `import`：

```rc
import /init.environ.rc
import /system/etc/init/hw/init.usb.rc
import /init.${ro.hardware}.rc
import /vendor/etc/init/hw/init.${ro.hardware}.rc
import /system/etc/init/hw/init.usb.configfs.rc
import /system/etc/init/hw/init.${ro.zygote}.rc
```

`${ro.hardware}`、`${ro.zygote}` 需要在解析期实时展开为具体属性值；展开后，`/vendor/etc/init/hw/init.${ro.hardware}.rc` 便把硬件专属的 `mount_all`（第 13 章）引入进来。除主文件外，`LoadBootScripts()` 还会依次扫描 `/system/etc/init`、`/system_ext/etc/init`、`/vendor/etc/init`、`/odm/etc/init`、`/product/etc/init` 下的所有 `.rc` 文件。

### 触发链编排：从 `early-init` 到 `boot`

解析 `.rc` 只是把 `service` 和 `on` 动作块登记到 `ServiceList` 与 `ActionManager`，真正决定执行先后顺序的是 `init.cpp:953-986` 排入的主触发链，以及 `init.rc:515-547` 对 `late-init` 的有序展开：

```mermaid
flowchart TD
    B1["内建动作: SetupCgroups / ConnectEarlyStageSnapuserd"] --> EI["early-init<br/>绑定 bootstrap linker -> start ueventd<br/>-> exec_start apexd-bootstrap (同步)"]
    EI --> CB["wait_for_coldboot_done<br/>等待 ueventd 完成 /dev 冷启动"]
    CB --> IN["init<br/>通用系统初始化"]
    IN --> MODE{"ro.bootmode == charger?"}
    MODE -- "是" --> CHG["charger 分支<br/>仅充电界面，不挂 /data 不起核心服务"]
    MODE -- "否 (正常启动)" --> LI["late-init 展开"]

    subgraph LATE ["late-init 子触发链 (init.rc:515-547)"]
        direction TB
        T1["1. early-fs: 启动 vold (第 13 章)"] --> T2["2. fs: mount_all --early (第 13 章)"]
        T2 --> T3["3. post-fs: 只读分区就绪后初始化"]
        T3 --> T4["4. late-fs: mount_all --late 挂 /data (第 13 章)"]
        T4 --> T5["5. post-fs-data: checkpoint / installkey / 建目录 (第 13 章)"]
        T5 --> T6["6. load_bpf_programs: 加载 eBPF (赶在 netd 前)"]
        T6 --> T7["7. zygote-start: 拉起 Zygote 与 system_server (第 14 章)"]
        T7 --> T8["8. firmware_mounts_complete -> early-boot -> boot"]
    end

    LI --> T1
```

有两个细节在阅读 `.rc` 时必须留意：
- **顺序由触发链保证，与 `.rc` 文件排列无关**：不同分区多个 `.rc` 里都可以写 `on post-fs-data`，`init` 会按登记顺序归并到同一个触发节点下执行。
- **`exec_start` 是同步，`start` 是异步**：在 `early-init`（`init.rc:64-75`）中，`ueventd` 用 `start ueventd` 异步拉起，而关键 APEX 引导采用 `exec_start apexd-bootstrap` 同步阻塞等待，紧接着调用 `update_linker_config` 刷新链接器配置，确保后续所有进程启动时都能链接到基础 APEX 里的共享库。

---

## 12.4 APEX 激活与阶段耗时观测

### APEX 如何从静态文件变成可执行目录树

第 1 章介绍过，**APEX（Android Pony EXpress）** 是 ART、媒体编解码、网络协议栈等可独立升级的系统组件容器。静态的 `.apex` 文件本身只是一份普通文件，内核无法直接对普通文件执行文件系统挂载；因此 `apexd` 在激活阶段（`system/apex/apexd/apexd.cpp:1405-1437`）完成三步转换：

1. **loop 设备包装**：将 `.apex` 内部的 ext4 镜像（`apex_payload.img`）绑定到一个内核 `/dev/block/loopN` 块设备；
2. **按需叠加 `dm-verity` 并挂载**：校验签名与哈希树后，挂载到带版本号的目录 `/apex/<包名>@<版本>`；
3. **绑定挂载暴露稳定路径**：除非该 APEX 声明了 `providesharedapexlibs`（仅向其他 APEX 提供共享库），否则 `apexd` 调用 `BindMount` 将最新版本绑定挂载到无版本号的稳定路径 `/apex/<包名>`。

激活完成后，APEX 内部的共享库、二进制、内置 APK 与 `.rc` 文件才正式对系统可见——因此基础 APEX 必须在 `early-init` 同步激活，其余 APEX 必须在第 14 章 PMS 包扫描之前全部就绪。

### 启动阶段计时：`ro.boottime.init*`

第二阶段启动后会调用 `RecordStageBoottimes()`（`system/core/init/init.cpp:727`），把跨阶段通过环境变量传递下来的时间戳统一写入只读属性：

| 属性名 | 含义 | 单位（注意换算！） |
| --- | --- | --- |
| `ro.boottime.init` | 第一阶段起始时刻（`boot_clock`） | 纳秒（ns） |
| `ro.boottime.init.first_stage` | 第一阶段总耗时 | 纳秒（ns） |
| `ro.boottime.init.selinux` | SELinux 阶段总耗时 | 纳秒（ns） |
| `ro.boottime.init.modules` | 第一阶段内核模块加载耗时 | **毫秒（ms）** |
| `ro.boottime.init.cold_boot_wait` | 等待 `ueventd` 冷启动完成耗时 | 纳秒（ns） |

> **避坑提示**：`ro.boottime.init.modules` 的单位是**毫秒**，而其余四项均为**纳秒**。做车机冷启动耗时横向对比前务必先统一单位，切勿把纳秒与毫秒直接相加。

---

## 12.5 实战排查与避坑指南

### 场景 1：进程已是 `root` 权限，读写设备或写属性仍报 `EACCES`

- **现象**：服务以 `user root` 运行，操作设备节点、socket 或 `setprop` 时失败，返回 `Permission denied`。
- **根因**：触发了 SELinux enforcing 拦截，进程的当前域缺少对应客体标签的操作权限，或目标文件/设备节点标签未正确恢复（仍停留在默认的 `device` / `unlabeled`）。
- **排查与解法**：
  ```bash
  adb shell dmesg | grep "avc: denied"
  adb shell ps -AZ | grep <进程名>        # 查看进程实际运行的 SELinux 域
  adb shell ls -Z /dev/<设备名>           # 查看设备节点标签是否匹配 file_contexts
  ```
  核对 `scontext`（源域）、`tcontext`（目标标签）、`tclass`（客体类别）和 `{ 缺失权限 }`，在对应分区的 `sepolicy`（`.te` / `file_contexts` / `property_contexts`）中补齐最小权限规则或修正节点标签。切勿在量产版本中直接 `setenforce 0` 掩盖问题。

### 场景 2：在 `.rc` 中新增的 `service` 未启动，或 `on property:` 未触发

- **现象**：推送或编译了新的 `.rc` 文件，重启后服务没起来，也没有崩溃日志。
- **常见根因**：
  1. `.rc` 语法错误（缩进、未知命令、参数个数不对），被 `init` 解析器直接丢弃；
  2. 服务缺少 `seclabel` 且二进制路径没有对应的域转换规则（`init_daemon_domain`），在 enforcing 模式下 `init` 拒绝拉起；
  3. 触发条件依赖的属性被其他更靠后的分区 `build.prop` 覆盖，或写属性时被属性服务鉴权拒绝。
- **排查命令**：
  ```bash
  adb shell dmesg | grep -E "init:|property_service"
  adb shell getprop | grep <关键属性>
  adb shell getprop init.svc.<服务名>     # 查看服务当前状态 (running / stopped / restarting)
  ```

### 场景 3：车机冷启动变慢，如何定位卡在 `init` 的哪一棒

- **现象**：同样硬件下冷启动时间比基线多出 2–3 秒。
- **排查命令**：
  ```bash
  adb shell getprop | grep ro.boottime
  ```
  - 若 `ro.boottime.init.modules` 暴增：检查 `vendor_boot` 中是否加载了耗时长的驱动模块，或在 `bootconfig` 开启 `androidboot.load_modules_parallel = "true"` 并行加载；
  - 若 `ro.boottime.init.cold_boot_wait` 偏高：排查 `ueventd` 冷启动扫描中是否有慢速外设卡住 uevent 处理；
  - 若 `ro.boottime.init.mount_all.late` 偏高：问题落在第 13 章的 `/data` `fsck` 或加密设备建立阶段。

---

## 本章核心要点

- **SELinux 阶段**：先读策略（Virtual A/B 期间通过五步安全替换 `snapuserd`）、写入 `/sys/fs/selinux`、完成 `/dev/selinux` 的 `restorecon` 并开启 enforcing，最后通过第二次 `execv` 完成 PID 1 从 `kernel` 域到 `init` 域的转换。
- **属性系统**：按“越贴近产品越靠后”的分区顺序合并 `build.prop`（合并期连 `ro.` 也可覆盖）；运行时所有进程直读共享内存，写属性必须经 `/dev/socket/property_service` 由 `init` 鉴权并联动 `on property:` 触发器。
- **`.rc` 与触发链**：属性就绪后展开 `${ro.hardware}` 等 `import` 链；`early-init → wait_for_coldboot_done → init → late-init` 严格编排了 `ueventd`、APEX 激活、`mount_all`、`post-fs-data` 与 `zygote-start` 的先后次序。
- **APEX 与计时**：`apexd` 通过 loop 设备 + 按需 `dm-verity` 挂载 `.apex` 并绑定到 `/apex/<包名>`；`ro.boottime.init*` 提供各阶段启动耗时（注意 `modules` 为毫秒、其余为纳秒）。

---

[← 上一章：第 11 章 init 第一阶段与逻辑分区挂载](11-init第一阶段与逻辑分区挂载.md) | [返回总目录](../README.md) | [下一章：第 13 章 数据分区挂载与加密 →](13-数据分区挂载与加密.md)
