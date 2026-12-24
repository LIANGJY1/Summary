# 06. 安全边界与高可用保障：四重鉴权、`Watchdog` 守护、`dumpsys` 与崩溃恢复

> **核心主线**：`system_server` 以最高应用特权（`UID=1000`）对外暴露上百个系统服务，面临两大生死考验：第一是**安全边界**——如何防止三方恶意 App 越权调用甚至借系统服务提权（Confused Deputy 攻击）？第二是**高可用与可观测性**——当进程内某个服务锁死或线程卡死时，系统如何自动发现、完整取证并自愈，以及开发者如何在线观测与交互调试？本篇对照 `AAOS13_study` 源码，系统拆解 **四重安全安检链、`Watchdog` 双轨巡检与崩溃自愈、以及 `dumpsys`/`cmd` 可观测体系**。

![系统服务安全防线与高可用守护：四重安检链、Watchdog 与崩溃恢复](images/06-security-watchdog-arch.png)

---

## 6.1 四重安全安检链：从内核身份到防提权红线

当一个外部 App 通过 `mAm` 或任意系统服务代理发起跨进程 Binder 调用时，请求必须依次穿过四道安全闸门：

### 第一关：内核级不可伪造身份 + SELinux `servicemanager` 策略

1. **不可伪造的 `CallingUid` / `CallingPid`**：
   调用方的 UID 与 PID **绝不是由 App 放进 Parcel 传上来的**，而是 Linux Binder 驱动在 `binder_transaction()` 中从发起进程内核结构 `current->cred` 自动填充进事务头！服务端调用 `Binder.getCallingUid()` / `Binder.getCallingPid()`（`Binder.java:376, 386`）拿到的是内核级可信身份。
   > **反面警示**：凡是在 AIDL 接口参数里接收 `String packageName` 或 `int uid` 的系统服务，**必须用 `AppOpsManager.checkPackage(Binder.getCallingUid(), packageName)` 核对参数与真实 `CallingUid` 是否匹配**，否则恶意 App 传别人的包名即可轻松绕过鉴权！
2. **SELinux 发现拦截与 `isolatedProcess` 隔离**：
   在 App 拿到服务代理之前，`servicemanager` 守护进程会执行 `Access::canFind(ctx, name)` 校验 SELinux 策略；且若某服务在 `publishBinderService` 时设置了 `allowIsolated = false`，沙箱隔离进程连找都找不到它。

### 第二关：Permission 权限校验（`enforceCallingPermission` vs `enforceCallingOrSelfPermission`）

查看 `frameworks/base/core/java/android/app/ContextImpl.java:2602-2620`：

```java
// frameworks/base/core/java/android/app/ContextImpl.java:2602-2620
public void enforceCallingPermission(String permission, String message) {
    enforce(permission,
            checkCallingPermission(permission),
            false,
            Binder.getCallingUid(),
            message);
}

public void enforceCallingOrSelfPermission(String permission, String message) {
    enforce(permission,
            checkCallingOrSelfPermission(permission),
            true,
            Binder.getCallingUid(),
            message);
}
```

**两者的致命差异（高危安全考点）**：
- `enforceCallingPermission()`：如果当前调用来自**本进程自己**（`callingPid == myPid()`），它会**直接拒绝**（因为不是外部 IPC 调用）！适合严格只对外部 Binder 客户端暴露、且绝不允许因误清空身份而放行的接口；
- `enforceCallingOrSelfPermission()`：当 `callingPid == myPid()` 时自动放行（信任自身 `system_server` 权限），外部调用则严格检查调用方 UID 是否具备权限。
- **现代演进 `@EnforcePermission`**：Android 13 引入了 AIDL 注解 `@EnforcePermission(Manifest.permission.XXX)`，由 AIDL 编译器直接在生成的 `Stub` 代码入口自动插入鉴权逻辑，从根源消灭“开发者忘写鉴权检查”的漏洞。

### 第三关：`AppOpsManager` 动态运行期控制与隐私归因

Permission 解决的是“静态/运行时授权有没有”，而 `AppOpsManager` 解决的是**细粒度运行期管控**（例如“仅前台允许定位”、“用户临时关闭剪贴板读取”、“静默返回空数据而非直接抛 `SecurityException` 崩掉旧 App”以及 Android 12+ 隐私仪表盘调用归因）。

### 第四关：身份切换防提权红线——`clearCallingIdentity` 与 `withCleanCallingIdentity`

设想这样一个典型场景：普通 App（`UID=10123`）调用了你的系统服务 `FooService.doWork()`。你先校验了该 App 拥有 `PERMISSION_FOO`，验证通过后，`FooService` 内部需要以系统身份去写系统配置（`Settings.Secure`）或调用 `AMS`/`PMS` 的高权限接口。
如果此时直接调，底层服务执行 `Binder.getCallingUid()` 读到的依然是 **`10123`（外部 App）**，会因权限不足直接抛 `SecurityException`！

因此必须先调用 `Binder.clearCallingIdentity()`（`Binder.java:448`）把当前线程 TLS 里的调用身份切换为本进程（`UID=1000`），操作完后立刻用 `restoreCallingIdentity(token)`（`Binder.java:461`）复原。

> **致命提权漏洞警告**：如果在 `clearCallingIdentity()` 之后、没有包 `try/finally` 复原就直接返回或抛了异常，或者**把校验放在了 `clearCallingIdentity()` 之后**，那么该线程的后续代码甚至下一次逻辑都将以 `UID=1000` 超级权限运行——这就是典型的 **Confused Deputy（代理人混淆）提权漏洞**！

**AAOS 13 推荐的标准写法：`Binder.withCleanCallingIdentity()`**（`frameworks/base/core/java/android/os/Binder.java:477-515`）：

```java
// frameworks/base/core/java/android/os/Binder.java:477-490
public static final void withCleanCallingIdentity(@NonNull ThrowingRunnable action) {
    Throwable throwableToPropagate = null;
    final long callingIdentity = clearCallingIdentity();
    try {
        action.runOrThrow();
    } catch (Throwable throwable) {
        throwableToPropagate = throwable;
    } finally {
        restoreCallingIdentity(callingIdentity);
        if (throwableToPropagate != null) {
            throw ExceptionUtils.propagate(throwableToPropagate);
        }
    }
}
```

**黄金准则**：**先完成全部入参校验与调用方权限检查 → 再用 `Binder.withCleanCallingIdentity(() -> ...)` 包裹最小化的系统内部操作**。

---

## 6.2 `Watchdog` 高可用守护：锁死锁与 Looper 卡死的双轨巡检

正如第 00、04 篇反复强调的，`system_server` 是单点命运共同体。一旦核心服务发生死锁或共享线程永久卡死，用户看到的将是整机彻底黑屏/冻屏无响应。Android 的终极兜底自愈引擎就是 **`Watchdog`**（`frameworks/base/services/core/java/com/android/server/Watchdog.java`）。

### 1. 双类巡检对象：`Monitor`（测锁）与 `HandlerChecker`（测线程）

`Watchdog` 自身运行在一条独立的守护线程中，同时盯防两类致命故障：

1. **`Monitor` 接口（检测核心大锁死锁）**（`Watchdog.java:484-486`）：
   ```java
   public interface Monitor {
       void monitor();
   }
   ```
   AMS、WMS、PMS、PowerManagerService 等核心服务都会实现 `Watchdog.Monitor` 并在 `monitor()` 方法体中写一句极其简单却直击要害的代码：
   ```java
   @Override
   public void monitor() {
       synchronized (mGlobalLock) { } // 能拿到锁并立刻释放，证明这把大锁没死锁！
   }
   ```
   `Watchdog` 把所有 `Monitor` 集中挂在 `mMonitorChecker`（运行在 `FgThread` 上）中，每轮巡检顺序执行每个服务的 `monitor()`。只要任何一把核心大锁被永久占死，`monitor()` 就会卡住不返回！
2. **`HandlerChecker`（检测关键 Looper 消息队列卡死）**（`Watchdog.java:235`）：
   `Watchdog` 对 `FgThread`、`system_server` 主线程、`UiThread`、`IoThread`、`DisplayThread`、`AnimationThread` 以及 `SurfaceAnimationThread` 等分别建一个 `HandlerChecker`，每轮往目标 `Handler` 队尾塞一条探测 `Runnable`。如果线程正阻塞在慢 I/O 或死循环里，这条探测消息就永远得不到执行。

### 2. 四态评估机与 30s / 60s 两阶段处置（`Watchdog.java:126-138, 936-1031`）

```mermaid
stateDiagram-v2
    [*] --> COMPLETED : 全部 Checker 按时完成
    COMPLETED --> WAITING : 新一轮 scheduleCheckLocked() 启动 (默认 30s 检查周期)
    WAITING --> COMPLETED : 30s 内全部返回
    WAITING --> WAITED_HALF : 超过 30s 仍有 Checker 未完 -> 预抓首份堆栈留证 (不杀进程)
    WAITED_HALF --> COMPLETED : 在 60s 前奇迹恢复 -> 警报解除
    WAITED_HALF --> OVERDUE : 超过 60s (DEFAULT_TIMEOUT) 依然卡死 -> 确认系统挂死！
    OVERDUE --> [*] : 抓全量 Java/Native/HAL 栈 + DropBox -> Process.killProcess(myPid)
```

源码锚点走读（`Watchdog.java:126-135, 936-965, 1018-1031`）：
- **`DEFAULT_TIMEOUT = 60 * 1000`**（60 秒，调试版可缩至 10 秒），每半程（30 秒）唤醒评估一次 `evaluateCheckerCompletionLocked()`；
- **`WAITED_HALF`（30 秒半程预取证）**：先在锁外抓取第一份堆栈（`doWaitedHalfDump = true`），保留“刚刚卡住时的现场”，避免等到 60 秒时现场已面目全非；
- **`OVERDUE`（60 秒终审判决）**：
  1. 抓取 `system_server` 与关键 Java 进程（`mInterestingJavaPids`）以及关键 Native/HAL 进程（`SurfaceFlinger`、`AudioFlinger`、VHAL 等，防止其实是对端 HAL 卡死导致 `system_server` 同步 Binder 挂起！）的全量堆栈，写入 `/data/anr/` 和 DropBox；
  2. 打印标志性绝命日志：`*** WATCHDOG KILLING SYSTEM PROCESS: ...` 和 `*** GOODBYE!`；
  3. **防重启死循环保险丝**（`Watchdog.java:140-145, 1023-1026`）：每次自杀把时间戳记入 `/data/system/watchdog-timeout-history.txt`，如果在时间窗口内连续发生多次 `Watchdog` 崩溃循环，非 user 版本会触发 `breakCrashLoop()`（向 `/proc/sysrq-trigger` 写崩溃引发内核 panic/重启）；
  4. 执行 **`Process.killProcess(Process.myPid())`**（外加 `System.exit(10)` 兜底）。

### 3. `system_server` 死后的整机自愈链与客户端重建

`system_server` 被 `SIGKILL` 杀掉后，Android 并不会直接黑屏报废，而是自动触发**上层软重启（Soft Reboot）**：
1. 父进程 **`Zygote`** 在 `SIGCHLD` 信号处理器中发现死掉的子进程恰好是 `system_server`；
2. `Zygote` 主动自杀退出（因为所有已启动 App 都和旧 `system_server` 强耦合，状态已不可恢复）；
3. `init` 进程依据 `init.zygote64.rc` 的 `onrestart` 钩子自动重启 `Zygote`、清理并重启 `SurfaceFlinger`/`media` 等关联服务；
4. 新 `Zygote` 重新 fork 出全新的 `system_server`，屏幕上闪过开机动画后整机满血复活！
5. 对于长期存活的独立进程（如 Native 守护进程、车机 `CarService` 或客户端 SDK），必须通过 **`IBinder.linkToDeath(DeathRecipient)`** 监听对端死亡，在 `binderDied()` 回调中清空旧代理引用并重新查询重连。

---

## 6.3 可观测性与在线调试：`dumpsys` 与 `cmd` (`ShellCommand`)

一个合格的 SystemService 不仅要能稳定干活，更要具备“开窗透视”能力。`android.os.Binder` 为所有系统服务内置了两个核心可观测入口（`Binder.java:1159-1205`）：

### 1. `dumpsys` 与 `Binder.dump()` 协议

当你执行 `adb shell dumpsys activity processes` 时：
- `/system/bin/dumpsys` 进程先找 `servicemanager` 拿到 `"activity"` 的 `IBinder`，然后发起特殊的内置事务码 **`DUMP_TRANSACTION`**，把标准输出的文件描述符 `fd` 与参数数组 `["processes"]` 经 Binder 传给 `AMS`；
- `AMS` 重写 `protected void dump(FileDescriptor fd, PrintWriter fout, String[] args)`（`Binder.java:1159`），第一行通常调用 `DumpUtils.checkDumpPermission(mContext, TAG, fout)` 鉴权，然后通过 `IndentingPrintWriter` 输出结构化状态；
- `publishBinderService` 时传入的 `DUMP_FLAG_PRIORITY_CRITICAL / HIGH / NORMAL / PROTO` 决定了抓 bugreport 时谁优先输出（避免某个慢服务把整个 bugreport 拖超时），且支持 `--proto` 输出二进制 Protobuf 供自动化分析工具解析。

### 2. `cmd <service>` 与 `ShellCommand` 交互框架

相比只读的 `dumpsys`，`adb shell cmd <service> <subcmd>`（如 `adb shell cmd activity ...`、`adb shell cmd package ...`、`adb shell cmd car_service ...`）允许运维/测试人员直接向运行中的系统服务下发**动态控制指令**（改配置、模拟事件、触发 GC/切换状态）：
- 底层走 `SHELL_COMMAND_TRANSACTION` → `Binder.onShellCommand(in, out, err, args, callback, resultReceiver)`（`Binder.java:1198`）；
- 服务端只需继承 `BasicShellCommandHandler` / `ShellCommand` 实现 `onCommand(String cmd)` 和 `onHelp()`，框架自动处理三路标准流（`stdin`/`stdout`/`stderr`）重定向与 `root`/`shell` UID 鉴权！

---

## 6.4 本篇小结

| 保障维度 | 核心机制与源码锚点 | 工程红线 |
|---|---|---|
| 鉴权防线 | `Binder.getCallingUid/Pid`、`ContextImpl.java:2602-2620`、`Binder.java:477` | 永不信任入参包名/UID；严格区分 `Calling` 与 `CallingOrSelf`；先鉴权再用 `withCleanCallingIdentity` |
| `Watchdog` 守护 | `Watchdog.java:126-145, 484, 936-1031` | 核心大锁接入 `Monitor`；30s 半程留证、60s 抓全栈（含关键 HAL）后自杀触发 `Zygote` 软重启 |
| 在线观测调试 | `Binder.java:1159-1205` (`dump` / `onShellCommand`) | 所有自定义 SystemService 必须实现 `dump()`（带权限校验）与 `onShellCommand()`，大幅降低线上排障成本 |
