# 05. 标本贯通：以 `ActivityManager` 与 `AMS` 走完 SystemService 完整一生

> **核心主线**：前四篇分别拆解了客户端发现面、IPC 缓存体系、服务端基座与进程内并发治理。本篇把所有拼图严丝合缝地扣在一起——用我们开篇的引子 `mAm = mContext.getSystemService(ActivityManager.class);` 以及紧随其后的业务调用 `mAm.getRunningAppProcesses();` 作为贯穿全场的活标本，**按时间线完整走完一个 SystemService 从开机诞生、双通道发布、客户端门面缓存、底层代理懒加载，到跨进程 RPC 与同进程短路调用的完整一生**。

![标本贯通：从 mAm = mContext.getSystemService(ActivityManager.class) 到 AMS 完整闭环](images/05-am-ams-end-to-end.png)

---

## 5.1 第一幕（开机期）：AMS 在 `system_server` 中的诞生与双重挂牌

一切始于手机或车机开机、`SystemServer.run()` 进入第一波 `startBootstrapServices(t)`。

### Step 1：通过 `Lifecycle` 薄壳启动 `AMS`

在 `frameworks/base/services/java/com/android/server/SystemServer.java:1165-1170` 中，`SystemServer` 先拉起 `ActivityTaskManagerService`（ATMS），紧接着调用：

```java
// frameworks/base/services/java/com/android/server/SystemServer.java:1166
mActivityManagerService = ActivityManagerService.Lifecycle.startService(
        mSystemServiceManager, atm);
```

进入 `ActivityManagerService.Lifecycle`（`ActivityManagerService.java:2352-2373`）：
1. `SystemServiceManager.startService(ActivityManagerService.Lifecycle.class)` 反射调用 `new Lifecycle(mSystemContext)`；
2. 构造器内创建真正的 `mService = new ActivityManagerService(context, sAtm)`，初始化进程列表、LRU、广播队列、`ActiveServices`、`mProcLock` 等核心引擎；
3. `SystemServiceManager` 将 `Lifecycle` 加入 `mServices` 列表，并调用 `Lifecycle.onStart()` → `mService.start()`（`ActivityManagerService.java:2825-2836`）：

```java
// frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:2829-2831
LocalServices.addService(ActivityManagerInternal.class, mInternal);
LocalManagerRegistry.addManager(ActivityManagerLocal.class,
        (ActivityManagerLocal) mInternal);
```

> **通道一（进程内总线）率先就位**：此时 AMS 还没向 `servicemanager` 公开跨进程入口，但同在 `system_server` 内的 ATMS、PMS、PowerManager 已经可以通过 `LocalServices.getService(ActivityManagerInternal.class)` 零 Binder 直调 AMS 了！

### Step 2：`setSystemProcess()` 向全系统公开 `"activity"` 具名服务

待 `PackageManagerService` 在 Bootstrap 阶段稍后拉起后，`SystemServer` 调用 `mActivityManagerService.setSystemProcess()`（`ActivityManagerService.java:2097-2135`）：

```java
// frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:2097-2104
public void setSystemProcess() {
    try {
        ServiceManager.addService(Context.ACTIVITY_SERVICE, this, /* allowIsolated= */ true,
                DUMP_FLAG_PRIORITY_CRITICAL | DUMP_FLAG_PRIORITY_NORMAL | DUMP_FLAG_PROTO);
        ServiceManager.addService(ProcessStats.SERVICE_NAME, mProcessStats);
        ServiceManager.addService("meminfo", new MemBinder(this), /* allowIsolated= */ false,
                DUMP_FLAG_PRIORITY_HIGH);
        // ... cpuinfo / dbinfo / processinfo / permission 等附属诊断 Binder
```

- **通道二（跨进程总线）正式挂牌**：`this`（`AMS extends IActivityManager.Stub extends Binder`）以名称 `"activity"`（`Context.ACTIVITY_SERVICE`）注册进 `servicemanager` 守护进程的全局表 `mNameToService["activity"]`；
- **`allowIsolated = true`**：允许沙箱隔离进程（如 WebView 渲染进程）查找 `"activity"`（因为哪怕隔离进程也需要向 AMS 报告生命周期）；
- **`DUMP_FLAG_PRIORITY_CRITICAL`**：发生 ANR 或抓 bugreport 时优先转储 AMS 状态；
- 同时把 `system_server` 自己包装成一条 `ProcessRecord`（`persistent = true`, `maxAdj = SYSTEM_ADJ`）纳入 AMS 账本。

### Step 3：随 `BootPhase` 渐进苏醒

随后 `SystemServer` 依次推进 `startBootPhase`：
- **相位 500（`SYSTEM_SERVICES_READY`）**：`Lifecycle.onBootPhase` 唤醒 `mBatteryStatsService.systemServicesReady()` 与 `mServices.systemServicesReady()`；
- **相位 550（`ACTIVITY_MANAGER_READY`）**：启动广播观察者 `startBroadcastObservers()`；
- **相位 600（`THIRD_PARTY_APPS_CAN_START`）**：启动 `mPackageWatchdog.onPackagesReady()`，外部 App 正式开始运行。

---

## 5.2 第二幕（App 启动期）：AMS 主动把 `"activity"` 预灌进 App 的 `sCache`

现在用户点击桌面图标，你的 App 进程由 `Zygote` fork 出来并进入 `ActivityThread.main()`。

1. 新 App 进程调用 `mgr.attachApplication(mAppThread, startSeq)` 向 AMS 报到；
2. AMS 校验完进程信息后，反向跨进程回调 App 的 `IApplicationThread.bindApplication(..., services, ...)`，其中的 `services` 字典里就提前装好了 `"activity"` 等核心著名服务的 `IBinder` 引用；
3. App 进程在 Binder 线程入口 `ActivityThread.java:1290` 立刻执行：
   ```java
   ServiceManager.initServiceCache(services);
   ```
   把 `"activity" → BinderProxy(handle -> AMS)` 写入进程静态表 `ServiceManager.sCache`！

**伏笔就此埋下**：App 的 `Application.onCreate()` 还没执行呢，指向 AMS 的 `BinderProxy` 其实已经静静躺在进程内存里了。

---

## 5.3 第三幕（业务代码执行引子）：`mAm = mContext.getSystemService(ActivityManager.class);`

终于来到你的 `MainActivity.onCreate()`，执行了那行最熟悉的代码：

```java
ActivityManager mAm = mContext.getSystemService(ActivityManager.class);
```

我们来逐帧慢放这一瞬间在 App 进程里发生的 **6 个精确步骤**：

```mermaid
sequenceDiagram
    participant Act as MainActivity (mContext)
    participant CTW as ContextThemeWrapper
    participant CI as ContextImpl
    participant Reg as SystemServiceRegistry
    participant Fetch as CachedServiceFetcher[idx]

    Act->>Act: 1. Context.getSystemService(ActivityManager.class) [final]
    Act->>CI: 2. getSystemServiceName(ActivityManager.class)
    CI->>Reg: SYSTEM_SERVICE_NAMES.get(ActivityManager.class)
    Reg-->>Act: 返回 "activity"
    Act->>Act: 3. Activity.getSystemService("activity") (非 WINDOW/SEARCH -> super)
    Act->>CTW: 4. ContextThemeWrapper.getSystemService("activity") (非 LAYOUT_INFLATER -> mBase)
    CTW->>CI: 5. ContextImpl.getSystemService("activity") (非 WINDOW -> 跳过 UI 审计)
    CI->>Reg: SystemServiceRegistry.getSystemService(this, "activity")
    Reg->>Fetch: SYSTEM_SERVICE_FETCHERS.get("activity").getService(ctx)
    Fetch->>Fetch: 6. 查 ctx.mServiceCache[idx]，未命中则锁外 new ActivityManager(outerCtx, mainHandler)
    Fetch-->>Act: 回填 cache[idx] 并返回 mAm（全程零 Binder IPC！）
```

逐帧核对源码锚点：
1. `Context.java:4279-4285`：调用 `final` 泛型重载，先调 `getSystemServiceName(ActivityManager.class)`；
2. `ContextImpl.java:2450` → `SystemServiceRegistry.java:1923`：查 `SYSTEM_SERVICE_NAMES`，命中 `"activity"`；
3. `Activity.java:7643-7655`：检查 `getBaseContext() != null`，因 `"activity"` 不是 `WINDOW_SERVICE` 也不是 `SEARCH_SERVICE`，转发 `super.getSystemService("activity")`；
4. `ContextThemeWrapper.java:221-231`：不是 `LAYOUT_INFLATER_SERVICE`，转发给底层 `mBase`（即 `MainActivity` 专属的 `ContextImpl`）；
5. `ContextImpl.java:2428-2445`：不是 `WINDOW_SERVICE`，不触发视觉上下文告警，转交 `SystemServiceRegistry.getSystemService(this, "activity")`；
6. `SystemServiceRegistry.java:326-333` + `:2220-2306`：
   - 命中 `"activity"` 对应的 **`CachedServiceFetcher<ActivityManager>`**；
   - 进入四态闸门状态机，首个线程在锁内抢占 `STATE_INITIALIZING` 后释放 `cache` 锁；
   - 锁外调用 `new ActivityManager(ctx.getOuterContext(), ctx.mMainThread.getHandler())`（`ActivityManager.java:887-889`，将 `mContext` 设为 `MainActivity`）；
   - 锁内回填 `ctx.mServiceCache[mCacheIndex]`，状态置为 `STATE_READY`，`notifyAll()` 唤醒其他等待线程，返回 `mAm`。

**关键核验**：到这里为止，**一行代码执行完毕，耗时仅微秒级，没有发起任何 Binder IPC**！

---

## 5.4 第四幕（首次业务调用）：两条截然不同的执行路径

现在，代码继续往下走，执行了一次真正的业务方法：

```java
List<ActivityManager.RunningAppProcessInfo> procs = mAm.getRunningAppProcesses();
```

### 路径 A：在普通 App 进程中调用（跨进程 Binder RPC 路径）

1. **`ActivityManager.getRunningAppProcesses()`** 内部调用静态方法 **`ActivityManager.getService()`**（`ActivityManager.java:4903-4922`）：
   ```java
   public static IActivityManager getService() {
       return IActivityManagerSingleton.get();
   }
   ```
2. **首次调用触发 `IActivityManagerSingleton.create()`**：
   - 执行 `ServiceManager.getService(Context.ACTIVITY_SERVICE)`（`ServiceManager.java:173`）；
   - **一步命中 `sCache.get("activity")`**（第二幕已预灌！），直接返回指向 `system_server` 中 AMS 的 Java `BinderProxy`，甚至没麻烦 `servicemanager`（`handle=0`）；
   - 执行 `IActivityManager.Stub.asInterface(b)`：因 `b` 是远端 `BinderProxy`，`queryLocalInterface()` 返回 `null`，于是构造并返回 **`IActivityManager.Stub.Proxy(b)`**，缓存在 `IActivityManagerSingleton.mInstance` 中，此后整个 App 进程永久复用！
3. **跨越进程边界进入 AMS**：
   - `Proxy.getRunningAppProcesses()` 将方法编码和参数写入 `Parcel _data`，调用 `mRemote.transact(...)`；
   - 经 JNI → `BpBinder::transact` → `IPCThreadState` → `ioctl(BINDER_WRITE_READ)` 进入 Linux Binder 驱动；
   - 驱动按客户端 `handle` 查 `binder_ref` → 找到 `system_server` 的 AMS `binder_node`，将 `Parcel` **一次拷贝**进 `system_server` 映射页，**并由内核填好不可伪造的调用方 `CallingUid` / `CallingPid`**，唤醒 `system_server` 的一个空闲 Binder 线程；
   - `system_server` 侧进入 `IActivityManager.Stub.onTransact()` → 分发到 **`ActivityManagerService.getRunningAppProcesses()`**（`ActivityManagerService.java:10139`）；
   - AMS 校验调用方 UID（普通 App 在 Android 5.0+ 只允许看到自己 UID 的进程列表，除非具备 `REAL_GET_TASKS` 等系统特权），加 `mProcLock` 拷贝进程信息，通过 `BC_REPLY` 写回结果，App 侧反序列化拿到 `List<RunningAppProcessInfo>`！

### 路径 B：在 `system_server` 进程内部调用（同进程短路路径）

如果调用方本身就是 `system_server` 里的另一个系统服务（例如 `UsageStatsService` 或 `WMS`），它有两条同进程捷径：
1. **最佳实践（首选）**：直接调 `LocalServices.getService(ActivityManagerInternal.class)`（第 04 篇），连 `ActivityManager` 门面和 `ServiceManager` 都不经过，纯 Java 接口直连；
2. **即便走了 `ActivityManager.getService()`**：`ServiceManager.getService("activity")` 返回的是本地 `AMS` 对象本身（`IBinder` 的本地实现）；`IActivityManager.Stub.asInterface(b)` 调用 `b.queryLocalInterface(DESCRIPTOR)` 直接返回 `AMS` 本体，不建 `Proxy`，调用 `getRunningAppProcesses()` 依然是**零 Binder、零序列化、当前线程直接栈帧进入 AMS**！

> **特别警惕（同进程调用的坑）**：当在 `system_server` 内部直接调用 `IActivityManager` 的本地方法时，当前线程可能是某次外部 Binder 调用的工作线程，`Binder.getCallingUid()` 依然保留着**外部 App 的 UID**！如果业务意图是以系统身份执行操作，就必须涉及下一篇要深讲的 **`Binder.clearCallingIdentity()` / `restoreCallingIdentity()`** 安全红线！

---

## 5.5 标本全周期总账表

| 阶段 | 发生进程 | 核心动作 | 是否发生 Binder IPC | 缓存位置与生命周期 |
|---|---|---|---|---|
| 1. 开机启动 | `system_server` | `AMS.Lifecycle` 启动 → `LocalServices.addService` + `ServiceManager.addService("activity")` | 是（向 `handle=0` 注册一次） | `servicemanager.mNameToService` + `LocalServices`（伴随系统运行期） |
| 2. App 绑定 | `system_server` → App | `bindApplication` 捎带著名服务 → `ServiceManager.initServiceCache()` | 随 `bindApplication` 捎带（零额外 IPC） | `ServiceManager.sCache`（App 进程级） |
| 3. `getSystemService(ActivityManager.class)` | App | `Context` 路由 → `SystemServiceRegistry` → `CachedServiceFetcher` 构造 `ActivityManager` | **否（纯内存）** | `ContextImpl.mServiceCache[idx]`（**Context 级**，随 Activity 销毁释放） |
| 4. 首次调用 `mAm.xxx()` 获取接口 | App | `IActivityManagerSingleton.get()` → `ServiceManager.getService("activity")` 命中 `sCache` → `Stub.asInterface()` | **否（命中 `sCache`）** | `ActivityManager.IActivityManagerSingleton`（**App 进程级单例**） |
| 5. 业务方法远程执行 | App ↔ `system_server` | `Proxy.xxx()` → Binder 驱动 → `AMS.xxx()` → `BC_REPLY` | 是（单次同步 RPC；若方法加了 `PropertyInvalidatedCache` 则命中时零 IPC） | 视具体 API 是否启用 `PropertyInvalidatedCache` |
