# 02. 跨进程桥梁与缓存：`ServiceManager` 客户端门面、句柄去重与 `PropertyInvalidatedCache`

> **核心主线**：上一篇我们拿到了客户端门面 `ActivityManager` 对象，但它只是一个空壳“遥控器”。当业务真正调用 `mAm.getRunningAppProcesses()` 或 `PowerManager` 首次创建时，客户端如何跨越进程边界找到远端的 `AMS`/`PowerManagerService`？频繁获取服务或高频读取系统状态，为什么不会把 Binder 通道打爆？本篇沿着 **`Singleton<T>` → `ServiceManager.java` → `sCache` 预灌 → 句柄去重与同进程短路 → `PropertyInvalidatedCache`** 五级链条，拆透客户端到服务端之间的发现桥梁与高速缓存体系。

![跨进程发现桥梁与三级缓存体系：sCache 预灌、句柄去重与 PropertyInvalidatedCache](images/02-servicemanager-pic-cache.png)

---

## 2.1 `ServiceManager.java` 客户端门面与查询四态

Java 门面层（`SystemServiceRegistry`）和底层 Binder 通道之间的唯一交接点是 `android.os.ServiceManager`（`frameworks/base/core/java/android/os/ServiceManager.java`）。它的接口极其克制——上层传进来一个具名字符串（如 `"activity"`、`"power"`），它还给上层一个原始 `IBinder`。

### 1. Bootstrap 起点：唯一不需要按名查找的 `handle = 0`

所有命名查询都依赖 `servicemanager` 守护进程，那客户端第一次怎么找到 `servicemanager` 自己？看 `ServiceManager.java:147-160`：

```java
// frameworks/base/core/java/android/os/ServiceManager.java:147-160
private static IServiceManager getIServiceManager() {
    if (sServiceManager != null) {
        return sServiceManager;
    }

    // Find the service manager
    sServiceManager = ServiceManagerNative
            .asInterface(Binder.allowBlocking(BinderInternal.getContextObject()));
    return sServiceManager;
}
```

- `BinderInternal.getContextObject()` 经 JNI 调入 Native `ProcessState::self()->getContextObject(nullptr)`，直接构造 **固定句柄 `handle = 0`** 的 `BpBinder(0)` 并包装成 Java `BinderProxy`；
- `Binder.allowBlocking(...)` 为该代理打标，放宽主线程 `StrictMode` 阻塞检测告警（因为 `servicemanager` 查询应答极快且必达）；
- `ServiceManagerNative.asInterface(...)` 将其包成 `ServiceManagerProxy`（实现 `IServiceManager`），缓存在静态字段 `sServiceManager` 中全进程复用。

### 2. 查询四态方法精准选型

`ServiceManager` 对外提供了四个容易混用的查询入口，各自语义边界截然不同：

| 方法 | 源码行号 | 行为语义 | 适用场景 |
|---|---|---|---|
| `getService(String name)` | `ServiceManager.java:173-191` | 先查 `sCache`，未命中走 `rawGetService(name)`（支持触发 lazy service 拉起）；异常吞掉返回 `null` | 通用查询（如 `ActivityManager.IActivityManagerSingleton`） |
| `getServiceOrThrow(String name)` | `ServiceManager.java:201-208` | 调用 `getService(name)`，结果为 `null` 时抛出受检异常 `ServiceNotFoundException` | 强依赖服务（大多数 `SystemServiceRegistry` 注册项，失败由 `CachedServiceFetcher` 走 `onServiceNotFound`） |
| `checkService(String name)` | `ServiceManager.java:288-303` | 非阻塞探测：查 `sCache` 或调 `getIServiceManager().checkService(name)`，**不会拉起未启动的 lazy service** | 诊断/探活（如 `ActivityManager.dumpService`、`dumpsys`、容错探测） |
| `waitForDeclaredService(String name)` | `ServiceManager.java:369-374` | 若服务已在 VINTF 清单声明，则阻塞等待直至服务上线（内部走 native `waitForService` 通知机制，而非盲轮询） | 依赖晚启动 HAL / AIDL 服务时的精确同步等待 |

---

## 2.2 启动期 `sCache` 预灌真相与“未命中不回填”机制

看 `ServiceManager.getService(String name)` 的核心源码（`ServiceManager.java:173-191`）：

```java
// frameworks/base/core/java/android/os/ServiceManager.java:173-191
public static IBinder getService(String name) {
    try {
        IBinder service = sCache.get(name);
        if (service != null) {
            return service;
        } else {
            return Binder.allowBlocking(rawGetService(name));
        }
    } catch (RemoteException e) {
        Log.e(TAG, "error in getService", e);
    }
    return null;
}
```

注意一个**极易踩坑的细节（也是不少网文写错的地方）**：
1. **`rawGetService(name)` 查到结果后，并不会写回 `sCache`！**
   为什么？因为如果某个可重启的动态服务挂了并重新注册了新句柄，盲目缓存在全局 `sCache` 里会导致后续 `getService()` 永远拿到过期的死 `BinderProxy`！所以 `sCache` 只用来存放与 `system_server` 同生共死的**“著名核心常驻服务（well-known services）”**。
2. **那 `sCache` 里的数据是谁、在什么时候放进去的？**
   答案在 **`ActivityThread.ApplicationThread.bindApplication()`**（`frameworks/base/core/java/android/app/ActivityThread.java:1278-1291`）与 `ServiceManager.initServiceCache()`（`ServiceManager.java:432-442`）：

```java
// frameworks/base/core/java/android/app/ActivityThread.java:1289-1291
// Setup the service cache in the ServiceManager
ServiceManager.initServiceCache(services);
```

```java
// frameworks/base/core/java/android/os/ServiceManager.java:432-442
public static void initServiceCache(Map<String, IBinder> cache) {
    if (sCache.size() != 0) {
        throw new IllegalStateException("setServiceCache may only be called once");
    }
    sCache.putAll(cache);
}
```

**整条冷启动优化闭环非常精彩**：
- 每当 AMS 启动一个新 App 进程并通过 `IApplicationThread.bindApplication()` 下发初始化数据时，AMS 在 `system_server` 侧就已经把 `"activity"`、`"window"`、`"package"`、`"graphicsstats"` 等高频著名服务的 `IBinder` 打包进 `Map<String, IBinder> services` 随同一次 IPC 捎带过去；
- App 进程甚至还没切回主线程执行 `handleBindApplication()`，就在 Binder 线程里调用 `ServiceManager.initServiceCache(services)` 一次性灌入 `sCache`（且严格限制只允许调用一次）；
- 结果是：App 冷启动阶段访问这些核心服务时，**直接命中 `sCache`，省掉了多次找 `servicemanager`（`handle=0`）的跨进程握手，显著降低冷启动耗时与 `servicemanager` 并发压力！**

---

## 2.3 三层唯一性保障：`Singleton<T>`、`queryLocalInterface()` 与 `BinderProxy` 句柄去重

就算未命中 `sCache` 走了 `rawGetService()`，客户端的代理对象也依然被三层精巧机制严密保护，避免重复 IPC 和对象膨胀：

```mermaid
flowchart LR
    A["业务调用 ActivityManager.getService()"] --> B["Singleton&lt;IActivityManager&gt;<br/>进程级双重检查懒加载"]
    B --> C["ServiceManager.getService(&quot;activity&quot;)"]
    C --> D["ProcessState::getStrongProxyForHandle(h)<br/>mHandleToObject 按句柄去重"]
    D --> E["JNI javaObjectForIBinder()<br/>全局同一句柄返回唯一 BinderProxy"]
    E --> F["IActivityManager.Stub.asInterface(b)"]
    F -->|"同进程 (queryLocalInterface != null)"| G["直接返回 AMS 本地对象<br/>零 Binder / 零序列化"]
    F -->|"跨进程 (queryLocalInterface == null)"| H["包装为 IActivityManager.Stub.Proxy"]
```

1. **Java 接口级懒加载：`android.util.Singleton<T>`**
   以 `ActivityManager` 为例（`frameworks/base/core/java/android/app/ActivityManager.java:4903-4922`）：
   ```java
   // frameworks/base/core/java/android/app/ActivityManager.java:4903-4922
   public static IActivityManager getService() {
       return IActivityManagerSingleton.get();
   }

   private static final Singleton<IActivityManager> IActivityManagerSingleton =
           new Singleton<IActivityManager>() {
               @Override
               protected IActivityManager create() {
                   final IBinder b = ServiceManager.getService(Context.ACTIVITY_SERVICE);
                   final IActivityManager am = IActivityManager.Stub.asInterface(b);
                   return am;
               }
           };
   ```
   即便进程里创建了 20 个 `Activity`、每个 `Activity` 都在自己的 `mServiceCache[]` 中缓存了各自的 `ActivityManager` 门面，它们底层全部共享同一个静态 `IActivityManagerSingleton`！
2. **Native 句柄级去重：`ProcessState::mHandleToObject` 与 JNI `BinderProxy` 映射**
   在 Native 层（详细驱动与 JNI 机制参见 [AndroidBinder 系列第 08、09 篇](../AndroidBinder/README.md)），内核 Binder 驱动保证同一个远端 `binder_node` 在同一个 Client 进程里只对应唯一一个 `binder_ref`（唯一 `desc/handle`）；`ProcessState` 通过 `mHandleToObject` 保证同一 `handle` 只建一个 `BpBinder`；JNI 层的 `BinderProxyMap` 保证同一 `BpBinder` 只对应一个 Java `BinderProxy`。因此全进程无论查多少次 `"activity"`，底层指向的都是同一个 `BinderProxy`。
3. **同进程零 IPC 短路：`Stub.asInterface()` → `queryLocalInterface()`**
   当调用方本身就在 `system_server` 进程内时，`ServiceManager.getService("activity")` 拿到的是本地 `Binder` 实例（`AMS` 自己）而非 `BinderProxy`。此时 `IActivityManager.Stub.asInterface(b)` 调用 `b.queryLocalInterface(DESCRIPTOR)` 直接命中本地 `AMS` 返回，后续方法调用完全是**普通 Java 虚方法直调**，不经过驱动、不做 Parcel 序列化！

### Native 客户端补充：`ServiceManagerShim` 与慢调用观测

对于 C++ 系统守护进程（如 `SurfaceFlinger`、`AudioFlinger`），发现链路是 `defaultServiceManager()` → `ServiceManagerShim`（`frameworks/native/libs/binder/IServiceManager.cpp`）：
- `getService()` / `checkService()` 包装 AIDL `AidlServiceManager` 代理；
- `waitForService()` 通过注册 `IServiceCallback` 回调挂起条件变量等待服务注册回执，彻底取代了早期 Android `usleep()` 死循环轮询的低效设计；
- Java 侧 `ServiceManager.rawGetService()` 还内置了 **慢调用统计**（`SLOW_LOG_INTERVAL_MS = 5000`，`ServiceManager.java:73`），每当一次服务查询耗时异常或在同进程触发频繁查询时自动记录统计，方便线上诊断 `servicemanager` 拥堵。

---

## 2.4 现代性能杀手锏：`PropertyInvalidatedCache`（零 IPC 跨进程数据缓存）

前面三层缓存解决的是**“找服务”**的开销（省掉了重复查 `ServiceManager`），但找到服务后，App 还会对 `PackageManager`、`UserManager`、`ActivityManager`、`DisplayManager` 发起海量**只读高频查询**（例如每帧渲染或每次权限判断都查 `getPackageInfo` / `getApplicationInfo` / `isUserUnlocked` / `getCurrentUser`）。如果每次都走 Binder，主线程帧率与 `system_server` Binder 线程池都会被迅速打满。

Android 11 引入、Android 13 全面铺开的 **`PropertyInvalidatedCache`**（`frameworks/base/core/java/android/app/PropertyInvalidatedCache.java`）用极其巧妙的 OS 机制彻底终结了这个瓶颈：**利用只读共享内存页中的系统属性（`SystemProperties`）作为跨进程版本号（Nonce）！**

### 1. 核心思想：一次内存读替代一次跨进程 Binder

Android 的 `SystemProperties`（`/dev/__properties__`）通过 `mmap` 映射为所有进程可见的**只读共享内存区域**。读取一个系统属性（如 `cache_key.system_server.package_info`）完全在用户态内存完成，**无需系统调用、无需 Binder IPC，耗时仅百纳秒级**！

```mermaid
sequenceDiagram
    participant App as App 进程 (PropertyInvalidatedCache)
    participant Prop as 共享内存系统属性 (cache_key.*)
    participant Server as system_server (PMS / UMS / AMS)

    Note over App,Server: 场景一：缓存命中（99% 路径，零 Binder）
    App->>Prop: getCurrentNonce() 读 64 位版本号（纯内存）
    Prop-->>App: nonce = 0x5A3F...
    App->>App: currentNonce == mLastSeenNonce -> 命中本地 LRU 直接返回

    Note over App,Server: 场景二：服务端变更触发全系统失效
    Server->>Server: 安装/卸载 App 或切换用户
    Server->>Prop: invalidateCache() 写入新随机 64 位 nonce = 0x8B12...
    App->>Prop: 下次 query() 读到 0x8B12... != mLastSeenNonce
    App->>App: clear() 清空本地 LRU 并更新 mLastSeenNonce
    App->>Server: recompute(query) 走一次 Binder 拉取最新数据并回填 LRU
```

### 2. 核心源码走读：`query()` 与 `invalidateCache()`

查看 `frameworks/base/core/java/android/app/PropertyInvalidatedCache.java:948-1005`：

```java
// frameworks/base/core/java/android/app/PropertyInvalidatedCache.java:948-990
public @Nullable Result query(@NonNull Query query) {
    // 1. 读共享内存中的当前版本号（禁用时返回保留态 NONCE_DISABLED）
    long currentNonce = (!isDisabled()) ? getCurrentNonce() : NONCE_DISABLED;
    if (bypass(query)) {
        currentNonce = NONCE_BYPASS;
    }
    for (;;) {
        // 2. 若处于保留态（UNSET / DISABLED / CORKED / BYPASS），直接穿透走真实 Binder
        if (isReservedNonce(currentNonce)) {
            if (!mDisabled) {
                synchronized (mLock) {
                    mSkips[(int) currentNonce]++;
                }
            }
            return recompute(query);
        }
        final Result cachedResult;
        synchronized (mLock) {
            if (currentNonce == mLastSeenNonce) {
                cachedResult = mCache.get(query);
                if (cachedResult != null) mHits++;
            } else {
                // 3. 发现版本号变了：一次性清空本地 LRU 缓存并同步新版本号
                clear();
                mLastSeenNonce = currentNonce;
                cachedResult = null;
            }
        }
        // 4. 命中则按需 refresh 后返回；未命中则锁外 recompute() 走 Binder 并做双重 nonce 校验回填
```

再看服务端失效广播与 **Cork（软木塞批量防抖）** 机制（`PropertyInvalidatedCache.java:1106-1140`）：

```java
// frameworks/base/core/java/android/app/PropertyInvalidatedCache.java:1121-1140
public static void invalidateCache(@NonNull String name) {
    if (!sEnabled) {
        return;
    }
    synchronized (sCorkLock) {
        Integer numberCorks = sCorks.get(name);
        if (numberCorks != null && numberCorks > 0) {
            // ★ 处于批量变更窗口（corked）期间，系统属性已被置为 NONCE_CORKED，
            // 抑制重复写系统属性，等 uncork 时再统一写一个新版本号！
            return;
        }
        invalidateCacheLocked(name);
    }
}
```

### 3. 四个精妙的工程边界细节

1. **为什么保留 4 个特殊 Nonce（`NONCE_UNSET=0`、`NONCE_DISABLED=1`、`NONCE_CORKED=2`、`NONCE_BYPASS=3`）？**
   - 当系统刚启动还没写入有效版本号（`UNSET`），或服务端正在执行大批量变更（如开机扫描 200 个 APK 时开启 `corkInvalidations` 写入 `CORKED`），客户端见到保留态就直接跳过缓存走 `recompute()`，**绝不缓存中间态脏数据**，同时避免了 `property_service` 被高频写爆！
2. **回填时的竞态防护（Double-Check Nonce）**：
   `recompute(query)` 走 Binder 期间不持有本地 `mLock`。拿到远端结果准备写入 `mCache` 前，必须**再次读取共享内存 nonce** 对比调用前的 `currentNonce`——如果在 Binder 往返中途服务端刚好发生变更、版本号变了，就绝不能把旧数据污染进新版本号对应的缓存槽里，而是重新循环！
3. **写权限天然受 SELinux 保护**：
   `cache_key.system_server.*` 属性只允许 `system_server` 进程写，所有普通 App 只有只读权限，杜绝恶意 App 伪造版本号造成缓存投毒或失效风暴。
4. **观测手段**：执行 `adb shell dumpsys cacheinfo` 可以实时查看当前系统里每个 `PropertyInvalidatedCache` 的命中率（hits/misses/skips）与失效次数！

---

## 2.5 本篇小结

| 层次 | 关键机制与源码锚点 | 解决的核心工程问题 |
|---|---|---|
| Bootstrap 入口 | `ServiceManager.java:147-160` | 通过固定 `handle=0` 打破“找 ServiceManager 先要找 ServiceManager”的鸡生蛋悖论 |
| 启动预灌 | `ActivityThread.java:1290` + `ServiceManager.java:432` | `bindApplication` 捎带著名服务写入 `sCache`，消除 App 冷启动 Binder 风暴；运行期未命中不回填防止脏句柄 |
| 三重唯一性 | `ActivityManager.java:4913` + `ProcessState` + `asInterface` | `Singleton<T>` 门面共享 + 句柄级唯一 `BinderProxy` + 同进程 `queryLocalInterface` 零 IPC 短路 |
| 业务数据级缓存 | `PropertyInvalidatedCache.java:948, 1121` | 借只读共享内存 `SystemProperties` 版本号 + `cork` 防抖，把海量高频只读系统查询降至零 IPC 纳秒级 |
