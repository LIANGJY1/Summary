# 04. 进程内协同与并发治理：`LocalServices` 总线、共享线程族与锁纪律

> **核心主线**：百余个系统服务共同挤在 `system_server` 这一间“大房子”里，每天要完成亿级次的互相协作与外部 Binder 并发请求。如果服务间互调都走 Binder，或者每个服务自己乱建线程、乱持全局大锁，`system_server` 几秒钟就会卡死并被 `Watchdog` 处决。本篇对照 `AAOS13_study` 源码，深挖 `system_server` 得以高效稳定运转的三大治理支柱：**进程内服务总线（`LocalServices` / `LocalManagerRegistry`）、共享线程族（`ServiceThread` 家族）与防死锁铁律**。

---

## 4.1 进程内服务总线：`LocalServices` 与 `LocalManagerRegistry`

在 `system_server` 内部，AMS 要通知 WMS 切换焦点、WMS 要问 PowerManager 亮屏状态、AudioService 要问 AMS 前台进程信息。它们同处一个 JVM 进程，**绝不该绕道 Binder 互相调用**，理由有四：
1. **消除序列化与内核拷贝开销**：普通 Java 接口调用是纳秒级，跨 Binder 即使短路也有校验开销，若误走代理更是微秒到毫秒级；
2. **明确区分“内部特权契约”与“外部公开 API”**：`ActivityManagerInternal` 暴露给同进程兄弟服务的底层方法（如直接修改进程状态、同步 OOM Adj）绝对不能暴露给任何外部 App，也不需要经过 `IActivityManager.aidl` 序列化限制；
3. **规避权限伪造风险**：跨进程 Binder 接口必须严格做 `CallingUid` / Permission 检查，而进程内 `*Internal` 接口天然只对 `system_server` 可见；
4. **避免 Binder 线程池重入死锁**：同进程走 Binder 容易在持锁状态下占用 Binder 线程或触发意外重入。

### 1. `LocalServices` 源码：极简而克制的全局静态总线

源码位于 `frameworks/base/core/java/com/android/server/LocalServices.java:34-82`（全文仅 82 行！）：

```java
// frameworks/base/core/java/com/android/server/LocalServices.java:34-69
public final class LocalServices {
    private LocalServices() {}

    private static final ArrayMap<Class<?>, Object> sLocalServiceObjects =
            new ArrayMap<Class<?>, Object>();

    @SuppressWarnings("unchecked")
    public static <T> T getService(Class<T> type) {
        synchronized (sLocalServiceObjects) {
            return (T) sLocalServiceObjects.get(type);
        }
    }

    public static <T> void addService(Class<T> type, T service) {
        synchronized (sLocalServiceObjects) {
            if (sLocalServiceObjects.containsKey(type)) {
                throw new IllegalStateException("Overriding service registration");
            }
            sLocalServiceObjects.put(type, service);
        }
    }
}
```

三个设计亮点：
- **以抽象类/接口 `Class<T>` 为 Key**（如 `ActivityManagerInternal.class`、`PowerManagerInternal.class`、`WindowManagerInternal.class`），实现编译期强类型查找；
- **禁止重复覆盖**：同一个接口类型只允许注册一次，二次注册直接抛出 `IllegalStateException("Overriding service registration")`，防止启动顺序错乱或服务被偷偷劫持；
- **极简锁粒度**：只在 `ArrayMap` 读写期间加锁，调用方拿到接口引用后立即释放，彻底无锁竞争。

### 2. Mainline 模块化演进：`LocalManagerRegistry`

在 AAOS 13 的 `ActivityManagerService.java:2829-2831` 中，你会看到这两行并排出现的登记代码：

```java
// frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:2829-2831
LocalServices.addService(ActivityManagerInternal.class, mInternal);
LocalManagerRegistry.addManager(ActivityManagerLocal.class,
        (ActivityManagerLocal) mInternal);
```

为什么又多了一个 `LocalManagerRegistry`？
- **`LocalServices` 是内部隐藏 API（`@hide`）**，不保证跨 Android 版本二进制兼容，只适合同仓编译的 `frameworks/base/services` 内部互调；
- **`LocalManagerRegistry` 是 `@SystemApi(client = SYSTEM_SERVER)` 稳定契约**，专门供独立打包的 **Mainline APEX 系统服务**（由不同 ClassLoader 加载、可能独立于系统镜像更新）安全调用平台核心能力（命名惯例为 `XxxLocal` 而非 `XxxInternal`）。

---

## 4.2 `system_server` 共享线程族：`ServiceThread` 模板与 6 大公用线程

如果 100 多个系统服务各自 `new HandlerThread()`，线程数瞬间膨胀，调度开销和内存栈占用剧增。因此 `system_server` 定义了统一模板 **`ServiceThread`**，并按**实时性、是否允许 I/O、是否属于关键路径**划分出 6 条全进程共享单例线程。

### 1. 标准模板 `ServiceThread` 的两道硬核防线

源码位于 `frameworks/base/services/core/java/com/android/server/ServiceThread.java:30-57`：

```java
// frameworks/base/services/core/java/com/android/server/ServiceThread.java:30-57
public class ServiceThread extends HandlerThread {
    private final boolean mAllowIo;

    public ServiceThread(String name, int priority, boolean allowIo) {
        super(name, priority);
        mAllowIo = allowIo;
    }

    @Override
    public void run() {
        Process.setCanSelfBackground(false);

        if (!mAllowIo) {
            StrictMode.initThreadDefaults(null);
        }

        super.run();
    }
}
```

- **防线一：`Process.setCanSelfBackground(false)`**：禁止代码误把系统服务线程降级到后台低优先级（`THREAD_PRIORITY_BACKGROUND`），避免关键系统消息被后台 CPU cgroup 饿死进而拖垮全机响应；
- **防线二：`allowIo == false` 时强制开启 `StrictMode`**：只要有代码敢在禁止 I/O 的实时线程（如 `UiThread`、`DisplayThread`、`AnimationThread`）里读写磁盘或访问网络，立刻触发 `StrictMode` 违例告警，强迫开发者把耗时 I/O 挪到 `IoThread` 或 `BackgroundThread`！

### 2. 六大共享线程全景对照（AAOS 13 实测源码参数）

| 线程类 | 线程名 | 优先级（Nice 值语义） | `allowIo` | 源码锚点 | 职责边界与严禁事项 |
|---|---|---|---|---|---|
| **`AnimationThread`** | `android.anim` | `THREAD_PRIORITY_DISPLAY` (`-4`，最高) | **`false`** | `AnimationThread.java:37` | 窗口动画与 Surface 事务帧推进；**绝不可阻塞超过几毫秒** |
| **`DisplayThread`** | `android.display` | `THREAD_PRIORITY_DISPLAY + 1` (`-3`) | **`false`** | `DisplayThread.java:40` | 显示拓扑、屏幕旋转、输入/窗口显示关键响应（故意比动画低 1 级，防抢占动画帧） |
| **`UiThread`** | `android.ui` | `THREAD_PRIORITY_FOREGROUND` (`-2`) + `THREAD_GROUP_TOP_APP` | **`false`** | `UiThread.java:40-48` | 系统级弹窗（ANR/崩溃/权限框）与系统 UI 交互；`run()` 主动将自己塞入 `TOP_APP` boost 组，慢阈值 100ms/200ms |
| **`FgThread`** | `android.fg` | `THREAD_PRIORITY_DEFAULT` (`0`) | **`true`** | `FgThread.java` | 前台常规系统逻辑（广播分发辅助、非极端实时任务），**被 `Watchdog` 重点监控！** 严禁长期阻塞 |
| **`IoThread`** | `android.io` | `THREAD_PRIORITY_DEFAULT` (`0`) | **`true`** | `IoThread.java` | 专门承接非实时但需要较快完成的磁盘 I/O（如写 `packages.xml`、用户配置落盘），**被 `Watchdog` 监控** |
| **`BackgroundThread`** | `android.bg` | `THREAD_PRIORITY_BACKGROUND` (`+10`，最低) | 允许（继 `HandlerThread`） | `BackgroundThread.java:46` | 纯后台低优先级耗时任务（统计上报、日志归档、延迟清理），慢阈值放宽至 `10s / 30s` |

```mermaid
flowchart TB
    subgraph RT["实时红区（allowIo = false，绝禁磁盘/同步跨进程慢调用）"]
        T1["AnimationThread (android.anim, prio=-4)"]
        T2["DisplayThread (android.display, prio=-3)"]
        T3["UiThread (android.ui, prio=-2, TOP_APP)"]
    end
    subgraph MID["常规监控区（Watchdog 巡检，超时 60s 直接杀 system_server）"]
        T4["FgThread (android.fg, prio=0)"]
        T5["IoThread (android.io, prio=0, 磁盘落盘)"]
        T6["system_server main Looper"]
    end
    subgraph BG["后台缓冲区（低优先级，隔离抖动）"]
        T7["BackgroundThread (android.bg, prio=+10)"]
    end
```

### 3. 真实工程事故：共享线程被滥用的多米诺骨牌效应

在车机和手机量产项目中，最常见的一类 `Watchdog` 重启事故就是**“共享线程劫持”**：
- 某厂商新增的系统服务图省事，直接把一个“同步调用慢速 HAL / 等待网络超时 70 秒”的逻辑 post 到了 `FgThread.getHandler()` 或 `IoThread.getHandler()`；
- 该任务把 `FgThread` 的 `Looper` 彻底堵死超过 60 秒；
- `Watchdog` 向 `FgThread` 投递的探测消息 60 秒无响应，直接判定系统死锁并执行 `Process.killProcess(myPid())`——**一个无关痛痒的小业务，瞬间拉爆整台车机的 `system_server`！**
- **铁律**：凡是可能出现不可控阻塞（等待外部 HAL、网络、长锁、慢同步 IPC）的任务，**绝不许占用共享线程**，必须自建独立 `ServiceThread` 或有界线程池，并设严格超时！

---

## 4.3 `system_server` 锁层次演进与防死锁四大铁律

除了共享线程，**锁死锁**是 `system_server` 的头号杀手。

### 1. 核心全局锁的拆分演进：为什么把 AMS 大锁拆出 `ActivityManagerGlobalLock`？

早期 Android 中，AMS 几乎所有方法都 `synchronized (this)`（锁住整个 AMS 对象），WMS 则 `synchronized (mWindowMap)`。只要线程 1 持有 AMS 锁去调 WMS（要拿 WMS 锁），线程 2 持有 WMS 锁去调 AMS（要拿 AMS 锁），**AB-BA 死锁瞬间锁死全机**！

在 Android 10–13 的现代架构中，Google 做了两项关键重构：
1. **将 Activity/Task 调度剥离至 `ActivityTaskManagerService`（ATMS）**，并让 **ATMS 与 WMS 共享同一把全局锁 `WindowManagerGlobalLock mGlobalLock`**——窗口层级和 Activity 栈本来就高度耦合，统一成一把锁后，两者互调属于可重入锁，**根除了 ATMS ↔ WMS 之间的 AB-BA 死锁**！
2. **AMS 内部拆出细粒度子锁**：将 `mProcLock`（`ActivityManagerProcLock`，管进程状态/OOM Adj/Lru）与 `AMS.this` 全局锁拆分，并明确全系统锁顺序层次（**Hierarchy**：先拿 `mGlobalLock` / `AMS` 锁，再拿 `mProcLock`，绝不允许反向获取）。

### 2. 编写 SystemService 必须恪守的防死锁四大铁律

| 铁律 | 反面教材（必死写法） | 正确工程范式 |
|---|---|---|
| **铁律一：绝不持锁发起同步跨进程 Binder 调用** | `synchronized (mLock) { clientCallback.onChanged(); }` —— 对端 App 卡死或回调重入本服务，立刻全服锁死 | 在锁内拷贝快照列表，**释放锁之后**再遍历通知远端（且回调优先用 `oneway` + `RemoteCallbackList`） |
| **铁律二：绝不持锁调用其他系统服务的外部方法** | 持有本服务 `mLock` 去调 `AMS`/`PMS`/`WMS` 接口，极易与对方回调形成 AB-BA 死锁 | 先收集参数、放锁、再跨服务调用；或将通知异步 post 到专属 `Handler` |
| **铁律三：严格固定多锁获取顺序并用 `@GuardedBy` 静态约束** | 路径 A 先锁 `mLockA` 再锁 `mLockB`，路径 B 反过来 | 在类头注释明确定义 Lock Order，并借助 ErrorProne / `@GuardedBy` 做编译期审计 |
| **铁律四：核心锁必须接入 `Watchdog.Monitor`** | 某新服务持有一把全局大锁但未接入 `Watchdog`，死锁后全机假死却永不自愈 | 对关键服务的锁实现 `Watchdog.Monitor` 并在 `monitor()` 中尝试加解锁，让 60s 兜底机制生效 |

---

## 4.4 本篇小结

| 治理支柱 | 核心类与源码锚点 | 解决的核心痛点 |
|---|---|---|
| 进程内服务总线 | `LocalServices.java:39-69`、`ActivityManagerService.java:2829-2831` | 同进程兄弟服务零 Binder 高速直调；`LocalManagerRegistry` 面向 APEX 提供稳定系统 API |
| 共享线程族 | `ServiceThread.java:48-56`、`Animation`/`Display`/`Ui`/`Fg`/`Io`/`Background` | 控线程总量、`setCanSelfBackground(false)` 防降级、`StrictMode` 阻断实时线程 I/O |
| 锁层次与纪律 | ATMS/WMS 共用 `WindowManagerGlobalLock` + AMS `mProcLock` | 消除 AB-BA 死锁；严守“绝不持锁跨进程/跨服务调用”与 `RemoteCallbackList` 回调规范 |
