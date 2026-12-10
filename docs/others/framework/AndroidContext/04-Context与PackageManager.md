# Context 与 PackageManager

## 1.1 `Context.getPackageManager` 声明

Context 契约声明：

```java
public abstract PackageManager getPackageManager();
```

`core/java/android/content/Context.java`:644。

ContextImpl 的实现：

```java
@Override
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

`core/java/android/app/ContextImpl.java`:434-446。

mPackageManager 非 null 直接返回：每个 ContextImpl 缓存自己的 ApplicationPackageManager 实例。未缓存时取 ActivityThread.getPackageManager() 拿 IPackageManager binder 代理，非 null 则 new ApplicationPackageManager(this, pm) 并缓存。注释 Doesn't matter if we make more than one instance：并发下可能造出多个实例，无妨，因为它们只是薄包装，状态全在 binder 对端。pm 为 null 时返回 null：极早期启动阶段 package 服务尚未注册，getPackageManager 可能返回 null 而非抛异常。

## 1.2 ActivityThread.getPackageManager：进程级 binder 缓存

```java
public static IPackageManager getPackageManager() {
    if (sPackageManager != null) {
        return sPackageManager;
    }
    final IBinder b = ServiceManager.getService("package");
    sPackageManager = IPackageManager.Stub.asInterface(b);
    return sPackageManager;
}
```

`core/java/android/app/ActivityThread.java`:2751-2758。

sPackageManager 静态字段缓存 IPackageManager 代理，全进程一份。ServiceManager.getService("package") 取 package 服务的 binder（即 system_server 里 PackageManagerService 的 binder 实体），Stub.asInterface 转成 AIDL 接口代理。此后所有包查询都经这个代理跨进程到 PMS。

## 1.3 为什么不走 SystemServiceRegistry

getSystemService 能获取大多数系统服务（见 05 篇），但 PackageManager 有独立入口。原因有二。

第一，历史与可用性。ActivityThread.getPackageManager 在 handleBindApplication 之前就可用（系统进程初始化早期就要查包信息），而 SystemServiceRegistry 的 fetcher 依赖 ContextImpl 已装配。PackageManager 的独立静态入口保证了最早阶段的可用性。

第二，缓存层级不同。SystemServiceRegistry 的 CachedServiceFetcher 按 ContextImpl 缓存（见 05 篇），而 PackageManager 的 binder 代理是进程级静态缓存（sPackageManager），ApplicationPackageManager 实例才是按 ContextImpl 缓存。两层缓存各有用途：binder 代理全进程共享避免重复 asInterface，ApplicationPackageManager 按上下文持有以携带 userId 与 ContentResolver。

# 2. ApplicationPackageManager 的结构

## 2.1 类与构造器

```java
public class ApplicationPackageManager extends PackageManager {
```

`core/java/android/app/ApplicationPackageManager.java`:148。

继承 PackageManager 抽象类（与应用侧其他 Manager 如 ActivityManager、WindowManager 的组织方式一致：抽象基类定契约，Application 前缀的实现类绑 Context）。

```java
protected ApplicationPackageManager(ContextImpl context, IPackageManager pm) {
    mContext = context;
    mPM = pm;
}
```

`core/java/android/app/ApplicationPackageManager.java`:2426-2429。

构造器只存两个引用，无额外初始化。字段声明：

```java
private final ContextImpl mContext;
...
private final IPackageManager mPM;
```

`core/java/android/app/ApplicationPackageManager.java`:3917、3919。

mContext：创建它的 ContextImpl，用于取 userId、ContentResolver、opPackageName。mPM：IPackageManager binder 代理，所有查询的实际出口。

## 2.2 为什么持有 ContextImpl

ApplicationPackageManager 不是无状态薄包装，它需要 ContextImpl 提供三样东西。

第一，userId。getPackageInfo 等方法的默认用户视角经 getUserId() 取当前用户：

```java
public PackageInfo getPackageInfo(String packageName, PackageInfoFlags flags)
        throws NameNotFoundException {
    return getPackageInfoAsUser(packageName, flags, getUserId());
}
```

`core/java/android/app/ApplicationPackageManager.java`:226-229。

多用户场景下，同一包在不同用户下有不同的安装状态与数据目录，查询必须带 userId。

第二，ContentResolver。resolveActivity 与 queryIntentActivities 需要解析 Intent 的 MIME 类型：

```java
public ResolveInfo resolveActivityAsUser(Intent intent, ResolveInfoFlags flags, int userId) {
    try {
        return mPM.resolveIntent(
            intent,
            intent.resolveTypeIfNeeded(mContext.getContentResolver()),
            updateFlagsForComponent(flags.getValue(), userId, intent),
            userId);
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ApplicationPackageManager.java`:1619-1629。

intent.resolveTypeIfNeeded(mContext.getContentResolver())：Intent 的 type 为 null 且 data 是 content:// URI 时，需要经 ContentResolver 查询 Provider 获取 MIME 类型。这个查询可能触发跨进程 Provider 访问，所以必须带 ContentResolver。

第三，`opPackageName`。权限检查与 AppOps 操作归因依赖该字段（详见 [01 篇第 5 节](01-ContextImpl创建全流程.md)）。

# 3. 典型调用的跨进程路径

## 3.1 getPackageInfo：缓存与回源

调用链：getPackageInfo → getPackageInfoAsUser → getPackageInfoAsUserCached → PropertyInvalidatedCache → recompute → getPackageInfoAsUserUncached → mPM.getPackageInfo。

入口转发：

```java
public PackageInfo getPackageInfoAsUser(String packageName, PackageInfoFlags flags, int userId)
        throws NameNotFoundException {
    PackageInfo pi =
            getPackageInfoAsUserCached(
                    packageName,
                    updateFlagsForPackage(flags.getValue(), userId),
                    userId);
    if (pi == null) {
        throw new NameNotFoundException(packageName);
    }
    return pi;
}
```

`core/java/android/app/ApplicationPackageManager.java`:267-278。

updateFlagsForPackage 补齐 Direct Boot 匹配标志（见 3.4 节）。getPackageInfoAsUserCached 是 PackageManager 基类的静态方法：

```java
public static PackageInfo getPackageInfoAsUserCached(
        String packageName, @PackageInfoFlagsBits long flags, int userId) {
    return sPackageInfoCache.query(new PackageInfoQuery(packageName, flags, userId));
}
```

`core/java/android/content/pm/PackageManager.java`:11117-11120。

sPackageInfoCache 是 PropertyInvalidatedCache：

```java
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
                // Implementing this debug check for PackageInfo would require a
                // complicated deep comparison, so just bypass it for now.
                return true;
            }
        };
```

`core/java/android/content/pm/PackageManager.java`:11092-11112。

容量 32 条目，缓存键是 (packageName, flags, userId) 三元组。recompute 是未命中时的回源钩子。resultEquals 直通 true：PackageInfo 结构太深，深比较成本失控，调试校验跳过。

回源直连 binder：

```java
private static PackageInfo getPackageInfoAsUserUncached(
        String packageName, @PackageInfoFlagsBits long flags, int userId) {
    try {
        return ActivityThread.getPackageManager().getPackageInfo(packageName, flags, userId);
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/content/pm/PackageManager.java`:11083-11090。

ActivityThread.getPackageManager() 取进程级 binder 代理，getPackageInfo 跨进程到 PMS。PMS 在 system_server 里查自己的包数据库，返回 PackageInfo（Parcelable，经 binder 序列化传回）。

## 3.2 getApplicationInfo：缓存加多 ABI 修正

```java
public ApplicationInfo getApplicationInfoAsUser(String packageName, ApplicationInfoFlags flags,
        int userId) throws NameNotFoundException {
    ApplicationInfo ai = getApplicationInfoAsUserCached(
                    packageName,
                    updateFlagsForApplication(flags.getValue(), userId),
                    userId);
    if (ai == null) {
        throw new NameNotFoundException(packageName);
    }
    return maybeAdjustApplicationInfo(ai);
}
```

`core/java/android/app/ApplicationPackageManager.java`:565-575。

与 getPackageInfo 同款缓存路径，命中后多一步 maybeAdjustApplicationInfo：

```java
private static ApplicationInfo maybeAdjustApplicationInfo(ApplicationInfo info) {
    // If we're dealing with a multi-arch application that has both
    // 32 and 64 bit shared libraries, we might need to choose the secondary
    // depending on what the current runtime's instruction set is.
    if (info.primaryCpuAbi != null && info.secondaryCpuAbi != null) {
        final String runtimeIsa = VMRuntime.getRuntime().vmInstructionSet();
        ...
        if (runtimeIsa.equals(secondaryIsa)) {
            ApplicationInfo modified = new ApplicationInfo(info);
            modified.nativeLibraryDir = info.secondaryNativeLibraryDir;
            return modified;
        }
    }
    return info;
}
```

`core/java/android/app/ApplicationPackageManager.java`:578-601。

多 ABI 应用（同时含 32 位与 64 位 native 库）在当前运行时指令集匹配副 ABI 时，返回副本并把 nativeLibraryDir 换成 secondaryNativeLibraryDir。原件不动，避免污染缓存。这解释了为什么 System.loadLibrary 在 32 位进程里能找到 32 位库：ApplicationInfo 的库目录已按运行时 ISA 校准。

## 3.3 queryIntentActivities：ParceledListSlice 拆包

```java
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
        ...
    }
}
```

`core/java/android/app/ApplicationPackageManager.java`:1653-1665。

mPM.queryIntentActivities 跨进程到 PMS，PMS 按 Intent 的 action、category、data 匹配所有已安装应用的 intent-filter，返回匹配列表。返回值用 ParceledListSlice 包装：binder 单次事务有 1MB 上限，大列表分片传输，客户端拆包还原。这是 Android 跨进程传大列表的标准手段。

## 3.4 Direct Boot 标志补齐

```java
private long updateFlagsForPackage(long flags, int userId) {
    if ((flags & (GET_ACTIVITIES | GET_RECEIVERS | GET_SERVICES | GET_PROVIDERS)) != 0) {
        // Caller is asking for component details, so they'd better be
        // asking for specific Direct Boot matching behavior
        if ((flags & (MATCH_DIRECT_BOOT_UNAWARE
                | MATCH_DIRECT_BOOT_AWARE
                | MATCH_DIRECT_BOOT_AUTO)) == 0) {
            onImplicitDirectBoot(userId);
        }
    }
    return flags;
}
```

`core/java/android/app/ApplicationPackageManager.java`:2436-2447。

查询带组件细节（GET_ACTIVITIES 等）时，必须显式指定 Direct Boot 匹配行为（MATCH_DIRECT_BOOT_AWARE/UNAWARE/AUTO），否则触发 onImplicitDirectBoot 告警。Direct Boot 模式下（用户未解锁），只有 directBootAware 的组件可用，查询必须明确是否包含非 aware 组件。

# 4. 缓存失效机制

PropertyInvalidatedCache 的失效靠系统属性 nonce。PMS 在包安装、更新、卸载时递增一个系统属性（cache_key.package_info 的 nonce），所有进程的 PropertyInvalidatedCache 在 query 时比对 nonce，发现变化即清空本地缓存。

批量安装场景可暂停失效广播：

```java
public static void corkPackageInfoCache() {
    PropertyInvalidatedCache.corkInvalidations(PermissionManager.CACHE_KEY_PACKAGE_INFO);
}

public static void uncorkPackageInfoCache() {
    PropertyInvalidatedCache.uncorkInvalidations(PermissionManager.CACHE_KEY_PACKAGE_INFO);
}
```

`core/java/android/content/pm/PackageManager.java`:11139-11150。

cork 暂停失效，期间数据允许短暂陈旧；uncork 恢复并把积压的失效一次性落地。这避免了批量安装时的缓存失效风暴。

# 5. 实战问题

## 5.1 getPackageInfo、getApplicationInfo、getActivityInfo 的区别

三者查询粒度不同。getPackageInfo 返回整个包的信息（版本、签名、权限、组件列表，按 flags 决定包含哪些）。getApplicationInfo 返回应用级信息（数据目录、native 库目录、targetSdk、uid、进程名）。getActivityInfo 返回单个 Activity 的信息（主题、launchMode、configChanges、intent-filter）。粒度越细，传输与解析成本越低。只需要 targetSdk 时查 getApplicationInfo 而非 getPackageInfo。

## 5.2 NameNotFoundException

包未安装、用户不对、flags 不匹配时抛 NameNotFoundException。这是受检异常，调用方必须处理。典型场景：createPackageContext 跨包访问时目标包未安装。

## 5.3 getPackageManager 返回 null

极早期启动阶段（package 服务尚未注册到 ServiceManager），ActivityThread.getPackageManager 返回 null，ContextImpl.getPackageManager 随之返回 null。应用代码正常不会遇到（bindApplication 时 package 服务已就绪），但系统进程早期代码需要判空。

## 5.4 所有查询都跨进程

ApplicationPackageManager 的每次未缓存查询都经 binder 到 system_server 的 PMS。进程内缓存（PropertyInvalidatedCache）命中时不跨进程。高频查询（如每次 RecyclerView 绑定都查包信息）应自行缓存结果，而非依赖框架缓存的 32 条目容量。

# 6. 本篇小结

```mermaid
flowchart LR
    Ctx["Context.getPackageManager()"] --> APM["ApplicationPackageManager<br/>(持 ContextImpl + IPackageManager)"]
    APM --> Cache["PropertyInvalidatedCache<br/>(进程内 32 条目快照缓存)"]
    Cache -->|"未命中 / nonce 失效"| AT["ActivityThread.getPackageManager()<br/>(进程级 Binder 单例)"]
    AT -->|"Binder IPC"| PMS["system_server: PMS"]
```

Context.getPackageManager 经 ContextImpl 懒创建 ApplicationPackageManager，binder 代理由 ActivityThread.getPackageManager 进程级缓存（ServiceManager.getService("package") + Stub.asInterface）。ApplicationPackageManager 持 ContextImpl（取 userId、ContentResolver、opPackageName）与 IPackageManager 代理。典型查询走 PropertyInvalidatedCache 进程内快照缓存（32 条目，nonce 失效），未命中回源跨进程到 PMS。getApplicationInfo 命中后按运行时 ISA 修正多 ABI 库目录。queryIntentActivities 用 ParceledListSlice 分片传大列表。PackageManager 不走 SystemServiceRegistry 是因为早期可用性与进程级 binder 缓存的需要。

---

[← 上一篇：03 Context 与四大组件协作](03-Context与四大组件协作.md) | [返回总目录](README.md) | [下一篇：05 Context 与系统服务 SystemServiceRegistry →](05-Context与系统服务SystemServiceRegistry.md)