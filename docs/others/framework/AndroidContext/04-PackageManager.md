# Context 与 PackageManager

## 1. 是什么：`getPackageManager()` 的定位与双层结构

`Context.getPackageManager()`（`core/java/android/content/Context.java`:644）是应用获取包管理能力的统一入口，返回的运行时对象是包级私有类 `ApplicationPackageManager`（继承自抽象类 `PackageManager`）。

与常规系统服务不同，`PackageManager` 并不由 `SystemServiceRegistry` 创建，而是采用 **"Context 级包装对象 + 进程级 Binder 单例"** 的双层结构：

```mermaid
flowchart LR
    C["ContextImpl<br/>mPackageManager (懒加载缓存)"] --> APM["ApplicationPackageManager<br/>持有 mContext + mPM"]
    APM --> AT["ActivityThread.sPackageManager<br/>进程级 static IPackageManager 单例"]
    APM --> PIC["PackageManager.sPackageInfoCache<br/>PropertyInvalidatedCache (32 条目)"]
    PIC -- "未命中 / 版本号失效时回源" --> AT
    AT -- "Binder IPC" --> PMS["system_server: PackageManagerService"]
```

| 层级 | 核心类 / 字段 | 生命周期 | 核心职责 |
|---|---|---|---|
| **Context 级门面** | `ContextImpl.mPackageManager` -> `ApplicationPackageManager` | 随所属 `ContextImpl` | 绑定调用方上下文（`userId`、`ContentResolver`），负责参数校验、多 ABI 修正与返回值拆包 |
| **进程级缓存** | `PackageManager.sPackageInfoCache` (`PropertyInvalidatedCache`) | 进程级静态共享 | 缓存高频 `PackageInfo` / `ApplicationInfo` 查询，命中时零 Binder IPC |
| **进程级代理** | `ActivityThread.sPackageManager` (`IPackageManager`) | 进程级静态单例 | 通过 `ServiceManager.getService("package")` 获取并缓存底层 Binder 代理 |

---

## 2. 为什么这样设计

### 2.1 为什么不走 `SystemServiceRegistry` 统一管理

1. **冷启动早期依赖**：`ActivityThread` 与 `LoadedApk` 在进程初始化阶段（甚至常规业务调用 `getSystemService()` 之前）就需要访问包信息。将 `sPackageManager` 设为 `ActivityThread` 静态单例，可在进程任意阶段直接获取 `IPackageManager` 代理。
2. **身份上下文绑定**：`PackageManager` 的绝大多数查询并非纯粹的无状态 RPC，而是强依赖当前 `Context` 的身份信息：
   - **多用户隔离**：`getPackageInfo(pkg, flags)` 默认需要附带当前 `Context` 所属的 `userId`。
   - **MIME 类型解析**：`resolveActivity()` / `queryIntentActivities()` 需要调用 `mContext.getContentResolver()` 来解析 `Intent` 携带的 `Uri` 数据类型。
   因此每个 `ContextImpl` 各自持有一份轻量的 `ApplicationPackageManager(this, pm)` 包装实例，同时在底层复用同一条 `IPackageManager` Binder 连接。

### 2.2 为什么引入 `PropertyInvalidatedCache`

**痛点**：在应用运行期、界面渲染（读取应用图标/标签）或权限检查过程中，`getPackageInfo()` 和 `getApplicationInfo()` 会被极高频地调用。如果每次都通过 Binder 跨进程请求 `PackageManagerService`（PMS），不仅每次都要经历线程调度、Parcel 序列化与内核拷贝，还会争抢 `system_server` 有限的 Binder 线程池。

**解决思路**：
- 若仅使用普通 `HashMap` 做进程内缓存，当后台发生应用安装、升级、卸载或组件启停时，缓存无法感知服务端变更，导致数据陈旧。
- Android 引入 `PropertyInvalidatedCache`：客户端将查询结果缓存在本地（进程内 LRU），并将一个全局**共享内存系统属性（nonce 版本号）**作为校验基准。客户端每次查询先比对本地记录的 nonce 与系统属性当前值，**一致则直接内存返回，零 Binder 开销**；一旦 PMS 发生包变更，只需更新系统属性，全系统所有进程的缓存瞬间自动失效。

---

## 3. 实现原理与核心源码

### 3.1 `ContextImpl` 懒加载与 `ActivityThread` 进程单例

`ContextImpl.getPackageManager()` 采用字段级懒加载缓存，底层从 `ActivityThread.getPackageManager()` 获取跨进程代理 `IPackageManager`：

```java
// core/java/android/app/ContextImpl.java:434-446
public PackageManager getPackageManager() {
    if (mPackageManager != null) {
        return mPackageManager;
    }

    final IPackageManager pm = ActivityThread.getPackageManager();
    if (pm != null) {
        // Doesn't matter if we make more than one instance.
        return (mPackageManager = new ApplicationPackageManager(this, pm));
    }

    return null;
}
```

```java
// core/java/android/app/ActivityThread.java:2751-2758
public static IPackageManager getPackageManager() {
    if (sPackageManager != null) {
        return sPackageManager;
    }
    final IBinder b = ServiceManager.getService("package");
    sPackageManager = IPackageManager.Stub.asInterface(b);
    return sPackageManager;
}
```

```java
// core/java/android/app/ApplicationPackageManager.java:2426-2429
protected ApplicationPackageManager(ContextImpl context, IPackageManager pm) {
    mContext = context;
    mPM = pm;
}
```

源码第 441 行注释明确说明：`mPackageManager` 未加同步锁，即便多线程并发首次调用创建了多个 `ApplicationPackageManager` 实例也无副作用，因为真正的 Binder 代理 `sPackageManager` 已在 `ActivityThread` 层共享，且 `ApplicationPackageManager` 本身仅保存 `mContext` 与 `mPM` 两个只读引用。

### 3.2 `PropertyInvalidatedCache` 缓存与批量防风暴机制

`ApplicationPackageManager.getPackageInfo()`（`core/java/android/app/ApplicationPackageManager.java`:226-229）先补全 `userId`，再委托 `getPackageInfoAsUser()`（`:267-278`），后者调用 `PackageManager.getPackageInfoAsUserCached()` 命中进程内静态缓存：

```java
// core/java/android/content/pm/PackageManager.java:11092-11120
private static final PropertyInvalidatedCache<PackageInfoQuery, PackageInfo>
        sPackageInfoCache =
        new PropertyInvalidatedCache<PackageInfoQuery, PackageInfo>(
                32, PermissionManager.CACHE_KEY_PACKAGE_INFO,
                "getPackageInfo") {
            @Override
            public PackageInfo recompute(PackageInfoQuery query) {
                return getPackageInfoAsUserUncached(
                        query.packageName, query.flags, query.userId);
            }
            @Override
            public boolean resultEquals(PackageInfo cached, PackageInfo fetched) {
                // 结构过深，绕过调试态深比较
                return true;
            }
        };

public static PackageInfo getPackageInfoAsUserCached(
        String packageName, @PackageInfoFlagsBits long flags, int userId) {
    return sPackageInfoCache.query(new PackageInfoQuery(packageName, flags, userId));
}
```

**关键设计细节**：
1. **容量权衡**：`sPackageInfoCache` 容量固定为 **32 条目**（以 `(packageName, flags, userId)` 为键），既能覆盖当前进程与常驻依赖包的查询，又避免缓存过多大体积 `PackageInfo` 对象占用堆内存。
2. **批量变更防风暴（`cork / uncork`）**：`PackageManager` 提供了 `corkPackageInfoCache()` 与 `uncorkPackageInfoCache()`（`core/java/android/content/pm/PackageManager.java`:11139-11150）。在批量安装/更新期间暂停广播失效，避免缓存反复穿透引发 Binder 风暴，待批量操作结束后通过 `uncork` 一次性触发失效。

### 3.3 多 ABI 路径修正与 Direct Boot 规范检查

`ApplicationPackageManager` 并非透明转发层，它在客户端承担了多项关键修补与校验逻辑：

1. **多 ABI 动态路径修正**：当应用同时打包了 32 位与 64 位原生库（`primaryCpuAbi != null && secondaryCpuAbi != null`）时，不同架构的进程读取到的 `nativeLibraryDir` 必须与当前 ART 虚拟机指令集一致。`getApplicationInfoAsUser()`（`core/java/android/app/ApplicationPackageManager.java`:565-601）在拿到缓存结果后，调用 `maybeAdjustApplicationInfo()` 检查 `VMRuntime.getRuntime().vmInstructionSet()`：若当前运行在次 ABI 上，会复制一份 `ApplicationInfo` 并将其 `nativeLibraryDir` 替换为 `secondaryNativeLibraryDir`。
2. **Direct Boot 显式标志检查**：当调用方请求组件详情（`GET_ACTIVITIES | GET_RECEIVERS | GET_SERVICES | GET_PROVIDERS`）时，`updateFlagsForPackage()`（`core/java/android/app/ApplicationPackageManager.java`:2436-2447）检查是否显式传入了 `MATCH_DIRECT_BOOT_UNAWARE`、`MATCH_DIRECT_BOOT_AWARE` 或 `MATCH_DIRECT_BOOT_AUTO`；若全部缺失，会触发 `onImplicitDirectBoot(userId)` 告警，防止在系统未解锁（Credential Encrypted 存储不可用）阶段返回错误组件集合。

### 3.4 大列表分页拆包：`queryIntentActivities`

隐式 `Intent` 匹配可能返回大量 `ResolveInfo`，直接通过单次 Binder 事务返回容易触发 **1MB Binder 事务缓冲区上限（`TransactionTooLargeException`）**。因此 `queryIntentActivitiesAsUser()`（`core/java/android/app/ApplicationPackageManager.java`:1653-1665）采用 `ParceledListSlice`：

```java
// core/java/android/app/ApplicationPackageManager.java:1655-1666
public List<ResolveInfo> queryIntentActivitiesAsUser(Intent intent, ResolveInfoFlags flags,
        int userId) {
    try {
        ParceledListSlice<ResolveInfo> parceledList = mPM.queryIntentActivities(
                intent,
                intent.resolveTypeIfNeeded(mContext.getContentResolver()),
                updateFlagsForComponent(flags.getValue(), userId, intent),
                userId);
        if (parceledList == null) {
            return Collections.emptyList();
        }
        return parceledList.getList();
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`ParceledListSlice` 会在底层将超过单次传输阈值的元素分批通过回调 Binder 分页拉取，并在客户端重新组装为完整 `List<ResolveInfo>`。

---

## 4. 有什么用、常见陷阱与面试追问

### 4.1 常见工程陷阱

1. **通过 `PackageManager` 间接泄漏 `Activity`**：`ApplicationPackageManager` 的 `mContext` 强引用了创建它的 `ContextImpl`。若在工具类或全局单例中保存 `activity.getPackageManager()`，虽然 `PackageManager` 看起来像无状态的系统服务，但实际上 `ApplicationPackageManager -> ContextImpl -> mOuterContext (Activity)` 会导致整棵 `Activity` 视图树无法被 GC 回收。**正确做法**：需要长期持有时应使用 `context.getApplicationContext().getPackageManager()`。
2. **Android 11+ 包可见性过滤**：从 Android 11（API 30）开始，PMS 默认对非系统应用隐藏其他已安装应用的信息。若未在 `AndroidManifest.xml` 中声明 `<queries>` 或 `QUERY_ALL_PACKAGES` 权限，`queryIntentActivities()` / `getPackageInfo()` 会直接按“包不存在”处理（返回空列表或抛出 `NameNotFoundException`）。

### 4.2 面试高频追问

1. **Q：`getPackageManager()` 每次调用都会创建一个新对象还是走 IPC？**
   - **答**：都不是。每个 `ContextImpl` 内部通过 `mPackageManager` 懒加载并缓存一个 `ApplicationPackageManager` 实例（首次调用创建，后续复用）；底层的 `IPackageManager` Binder 代理在 `ActivityThread.sPackageManager` 中进程级共享；高频查询如 `getPackageInfo()` 还经过 `PropertyInvalidatedCache`（32 条目 LRU），缓存命中时不触发任何 Binder IPC。
2. **Q：既然 `ActivityThread.sPackageManager` 是进程单例，为什么不让 `PackageManager` 也做成进程单例，而要每个 `ContextImpl` 各持有一份 `ApplicationPackageManager`？**
   - **答**：因为 `ApplicationPackageManager` 必须绑定调用方的上下文环境（`mContext`），例如多用户场景下的 `getUserId()`、以及解析 `Intent` MIME 类型时所需的 `mContext.getContentResolver()`。双层分离设计既保证了不同 `Context`（如跨用户创建的 `PackageContext`）互不干扰，又避免了重复查找 `IPackageManager` Binder 代理的开销。
3. **Q：`PropertyInvalidatedCache` 如何在不发广播的前提下让所有进程知道包信息过期了？**
   - **答**：依靠基于共享内存的系统属性版本号（nonce）。PMS 在应用安装、卸载或组件状态变更时递增对应 key（如 `CACHE_KEY_PACKAGE_INFO`）的系统属性值；客户端进程在查询缓存前仅需读取该系统属性（直接读映射页，无需 Binder 通信），若版本号变化则自动判定本地缓存失效并回源拉取。
