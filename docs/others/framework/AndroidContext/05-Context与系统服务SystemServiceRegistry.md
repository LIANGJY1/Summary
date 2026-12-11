# Context 与系统服务：`SystemServiceRegistry` 架构与缓存机制

## 1. 是什么：`getSystemService()` 的双层路由与三类 Fetcher

`Context.getSystemService(String name)` 与泛型重载 `getSystemService(Class<T> serviceClass)`（`core/java/android/content/Context.java`:4279-4285）是应用访问 Android 系统服务（如 `WindowManager`、`LayoutInflater`、`ActivityManager`、`NotificationManager` 等）的统一入口。

底层由包级静态注册表 `SystemServiceRegistry`（`core/java/android/app/SystemServiceRegistry.java`:263-289）与每个 `ContextImpl` 内部的缓存数组 `mServiceCache` 协同完成：

```mermaid
flowchart LR
    Call["context.getSystemService(Class / String)"] --> Guard["ContextImpl.getSystemService<br/>校验 WINDOW_SERVICE 与 isUiContext()"]
    Guard --> Reg["SystemServiceRegistry.getSystemService<br/>查 SYSTEM_SERVICE_FETCHERS"]
    Reg --> F1["CachedServiceFetcher<br/>按 mCacheIndex 存入 ctx.mServiceCache"]
    Reg --> F2["StaticServiceFetcher<br/>进程级静态单例 sCachedInstance"]
    Reg --> F3["StaticApplicationContextServiceFetcher<br/>自动解包并传入 ApplicationContext"]
```

| 策略类 | 缓存作用域 | 典型服务 | 传入 `createService()` 的参数 |
|---|---|---|---|
| `CachedServiceFetcher` | **Context 级**（`ctx.mServiceCache[mCacheIndex]`） | `WindowManager`、`LayoutInflater`、`AudioManager` | 当前 `ContextImpl`（含独立主题/Display/Token） |
| `StaticServiceFetcher` | **进程级**（Fetcher 自身字段） | `ActivityManager`、`AlarmManager`、`ConnectivityManager`（部分） | 无 `Context` 参数（纯全局 Binder 封装） |
| `StaticApplicationContextServiceFetcher` | **进程级**（Fetcher 自身字段） | 需 `Context` 但必须进程唯一的服务 | 自动降级为 `ctx.getApplicationContext()` |

---

## 2. 为什么这样设计

### 2.1 为什么用下标数组 `mServiceCache[]` 而不是每个 `ContextImpl` 维护一个 `HashMap`

一个应用进程中会频繁创建大量 `Activity` 与包装 `Context`，而系统注册的服务多达上百个：
- 若每个 `ContextImpl` 都持有一个 `HashMap<String, Object>`，不仅会产生大量 `Entry` 对象与哈希冲突开销，还会增加内存碎片。
- `SystemServiceRegistry` 在类加载（`static {}` 块）时为每个 `CachedServiceFetcher` 分配一个全局递增的整型下标 `mCacheIndex = sServiceCacheSize++`（`core/java/android/app/SystemServiceRegistry.java`:2202-2213）。每个 `ContextImpl` 只需分配定长数组 `Object[] mServiceCache` 与 `int[] mServiceInitializationStateArray`（`core/java/android/app/ContextImpl.java`:378-380），即可实现 **$O(1)$ 随机访问且零哈希开销**的懒加载缓存。

### 2.2 为什么 `CachedServiceFetcher.getService()` 必须在无锁状态下调用 `createService()`

很多系统服务的初始化存在**嵌套依赖**（例如服务 A 的 `createService(ctx)` 内部又调用了 `ctx.getSystemService(B)`）。
- 如果在持有 `synchronized (cache)` 锁期间直接调用 `createService(ctx)`，一旦服务 A 与服务 B 在不同线程交叉初始化，或者服务内部跨线程同步等待主线程，就会直接引发死锁或严重锁竞争。
- 因此 `SystemServiceRegistry` 采用**四态状态机 + 锁外初始化**（`STATE_UNINITIALIZED` → `STATE_INITIALIZING` → `STATE_READY` / `STATE_NOT_FOUND`）：首个线程在锁内抢占初始化权后立即**释放 `cache` 锁**再执行 `createService(ctx)`，其余并发线程通过 `cache.wait()` 挂起等待 `notifyAll()`。

### 2.3 为什么必须区分 `mContextType` 并在非 UI Context 获取 `WINDOW_SERVICE` 时告警

`WindowManager`、`LayoutInflater`、`WallpaperManager` 等可视化服务强依赖屏幕显示区域（`Display`）、窗口边界（`Bounds`）与窗口令牌（`IBinder mToken`）。
- `Application` 与 `Service` 的 `mContextType` 为 `CONTEXT_TYPE_NON_UI`，既没有绑定的屏幕视觉区域，也没有合法的窗口令牌。若使用它们获取 `WindowManager`，在多屏/分屏/折叠屏设备上会拿到错误的屏幕指标，甚至导致弹窗 `BadTokenException`。
- Android 11+ 在 `ContextImpl.getSystemService(String)`（`core/java/android/app/ContextImpl.java`:2428-2445）中加入了严格校验：当开启 `StrictMode` 的 `vmIncorrectContextUseEnabled` 时，从非 UI Context 获取 `WINDOW_SERVICE` 会触发 `StrictMode.onIncorrectContextUsed` 与错误日志。

---

## 3. 实现原理与核心源码

### 3.1 `getSystemService(Class)` 的二次路由与类型安全校验

`Context.getSystemService(Class<T>)` 并非直接查找服务实例，而是先反查服务名，再走字符串入口并做类型强转：

```java
// core/java/android/content/Context.java:4279-4285
public final <T> T getSystemService(@NonNull Class<T> serviceClass) {
    // Throw away the result if we don't have a valid service name.
    String serviceName = getSystemServiceName(serviceClass);
    return serviceName != null ? (T) getSystemService(serviceName) : null;
}
```

### 3.2 `ContextImpl` 的 5 档上下文分类与 `StrictMode` 拦截

`ContextImpl` 定义了 5 种上下文类型（`core/java/android/app/ContextImpl.java`:314, 320, 325, 330, 338），其中只有前 3 类在 `isUiContext()` 中返回 `true`：

```java
// core/java/android/app/ContextImpl.java:2428-2445
@Override
public Object getSystemService(String name) {
    if (vmIncorrectContextUseEnabled()) {
        if (WINDOW_SERVICE.equals(name) && !isUiContext()) {
            final String errorMessage = "Tried to access visual service "
                    + SystemServiceRegistry.getSystemServiceClassName(name)
                    + " from a non-visual Context:" + getOuterContext();
            // ...
            final Exception exception = new IllegalAccessException(errorMessage);
            StrictMode.onIncorrectContextUsed(message, exception);
            Log.e(TAG, errorMessage + " " + message, exception);
        }
    }
    return SystemServiceRegistry.getSystemService(this, name);
}
```

```java
// core/java/android/app/ContextImpl.java:2458-2471
@Override
public boolean isUiContext() {
    switch (mContextType) {
        case CONTEXT_TYPE_ACTIVITY:
        case CONTEXT_TYPE_WINDOW_CONTEXT:
        case CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI:
            return true;
        case CONTEXT_TYPE_DISPLAY_CONTEXT:
        case CONTEXT_TYPE_NON_UI: {
            return false;
        }
        default:
            return false;
    }
}
```

注意：`CONTEXT_TYPE_DISPLAY_CONTEXT`（通过 `createDisplayContext()` 创建）虽然绑定了特定 `Display`，但没有窗口管理能力与 `WindowToken`，因此 `isUiContext()` 依然返回 `false`。若需在 `Service` 中弹窗，必须使用 `createWindowContext()`（`CONTEXT_TYPE_WINDOW_CONTEXT`）。

### 3.3 `SystemServiceRegistry` 的三张静态映射与模块扩展

`SystemServiceRegistry` 内部维护三张只读 `ArrayMap`（类加载完成后不再修改）：

- `SYSTEM_SERVICE_NAMES` (`Map<Class<?>, String>`)：支持 `getSystemService(Class)` 的类名反查。
- `SYSTEM_SERVICE_FETCHERS` (`Map<String, ServiceFetcher<?>>`)：按服务名索引对应的创建工厂。
- `SYSTEM_SERVICE_CLASS_NAMES` (`Map<String, String>`)：用于错误提示与调试输出。

在 `static {}` 静态初始化块（`core/java/android/app/SystemServiceRegistry.java`:294-303）中通过 `registerService()` 完成上百个系统服务的注册，并在末尾通过模块化钩子（`:2068-2086`）注册 APEX/Mainline 独立模块服务（如 `MediaFrameworkPlatformInitializer`、`StatsFrameworkInitializer` 等）。

### 3.4 `CachedServiceFetcher` 无锁并发初始化状态机

`CachedServiceFetcher.getService(ContextImpl ctx)` 是整个服务获取体系并发控制最精密的部分：

```java
// core/java/android/app/SystemServiceRegistry.java:2220-2281
public final T getService(ContextImpl ctx) {
    final Object[] cache = ctx.mServiceCache;
    final int[] gates = ctx.mServiceInitializationStateArray;
    boolean interrupted = false;

    T ret = null;
    for (;;) {
        boolean doInitialize = false;
        synchronized (cache) {
            T service = (T) cache[mCacheIndex];
            if (service != null) {
                ret = service;
                break;
            }
            if (gates[mCacheIndex] == ContextImpl.STATE_READY
                    || gates[mCacheIndex] == ContextImpl.STATE_NOT_FOUND) {
                gates[mCacheIndex] = ContextImpl.STATE_UNINITIALIZED;
            }
            if (gates[mCacheIndex] == ContextImpl.STATE_UNINITIALIZED) {
                doInitialize = true;
                gates[mCacheIndex] = ContextImpl.STATE_INITIALIZING;
            }
        }

        if (doInitialize) {
            T service = null;
            @ServiceInitializationState int newState = ContextImpl.STATE_NOT_FOUND;
            try {
                // 关键：在不持有 cache 锁的状态下执行 createService(ctx)
                service = createService(ctx);
                newState = ContextImpl.STATE_READY;
            } catch (ServiceNotFoundException e) {
                onServiceNotFound(e);
            } finally {
                synchronized (cache) {
                    cache[mCacheIndex] = service;
                    gates[mCacheIndex] = newState;
                    cache.notifyAll();
                }
            }
            ret = service;
            break;
        }
        // 其他并发线程进入 synchronized (cache) 等待 cache.wait()，并暂存中断标志
        // ...
    }
    return ret;
}
```

**细节要点**：
1. 为什么等待线程要 `interrupted |= Thread.interrupted();`？因为服务初始化过程不允许响应线程中断而半途返回 `null`，因此先屏蔽并记录中断状态，待拿到服务实例后在 `finally` 中再通过 `Thread.currentThread().interrupt()` 恢复中断标志。
2. `StaticServiceFetcher`（`core/java/android/app/SystemServiceRegistry.java`:2318-2354）的 `createService()` 则直接无参构造并缓存在 Fetcher 自己的 `mCachedInstance` 中（使用 `synchronized (this)` 双重检查）。**绝不能让 `StaticServiceFetcher` 持有任何传入的 `ContextImpl`（尤其是 `Activity`）引用**，否则会造成进程级永久内存泄漏；需要进程级缓存且又必须传入 `Context` 的服务，统一使用 `StaticApplicationContextServiceFetcher`（内部强制传入 `ctx.getApplicationContext()`）。

---

## 4. 有什么用、常见陷阱与面试追问

### 4.1 常见工程陷阱

1. **用 `Application` 获取 `LayoutInflater` 导致主题失效**：`LayoutInflater` 对应 `CachedServiceFetcher`，绑定到具体 `Context`。使用 `ApplicationContext` 获取的 `LayoutInflater` 加载布局时，丢失了 `Activity` 的 `Theme`（如 Material 组件样式、暗黑模式覆写属性），会退化为系统默认主题甚至崩溃（如 `Theme.AppCompat` 校验失败）。
2. **用 `Application` 获取 `WindowManager` 弹窗或读屏幕宽高**：在 Android 11+ 的折叠屏、自由窗口（Freeform）与车载多屏场景下，`ApplicationContext` 并不感知 `Activity` 所在的局部窗口边界，在开启 `StrictMode` 时会直接上报违规；正确的做法是 UI 相关逻辑统一使用 `Activity` 或 `createWindowContext()`。

### 4.2 面试高频追问

1. **Q：为什么 `Activity.getSystemService(WINDOW_SERVICE)` 和 `Application.getSystemService(WINDOW_SERVICE)` 拿到的 `WindowManager` 不一样？**
   - **答**：`WINDOW_SERVICE` 注册在 `CachedServiceFetcher` 中，每个 `ContextImpl` 都有独立的 `mServiceCache` 槽位。通过 `Activity` 获取时，内部创建的 `WindowManagerImpl` 绑定了该 `Activity` 的 `Display` 与 `mToken`（用于识别所属应用窗口）；通过 `Application` 获取时没有合法的 `Activity` `mToken`，不仅无法直接弹出应用级 `Dialog`，在 Android 11+ 还会因 `isUiContext()` 为 `false` 触发 `StrictMode` 异常。
2. **Q：`SystemServiceRegistry` 怎么解决多个线程同时第一次调用 `getSystemService()` 的线程安全与死锁问题？**
   - **答**：它结合了“槽位状态数组 `mServiceInitializationStateArray` + 锁外初始化”。第一个线程在 `synchronized (cache)` 内将状态设为 `STATE_INITIALIZING` 后立即释放锁，在**无锁状态**下调用 `createService(ctx)`（防止服务初始化期间嵌套获取其他服务引发死锁），完成后再加锁写入 `cache[mCacheIndex]`、将状态更新为 `STATE_READY` 并 `notifyAll()` 唤醒等待线程。
3. **Q：如果在 `StaticServiceFetcher` 里直接缓存了第一个传入的 `Activity`，会发生什么？**
   - **答**：`StaticServiceFetcher` 是静态单例，生命周期与整个应用进程绑定。一旦缓存了 `Activity` 引用，该 `Activity` 及其整棵 `View` 树将永远无法被 GC 回收。因此 Framework 明确规定 `StaticServiceFetcher.createService()` 不接收 `Context` 参数；确实需要进程级 `Context` 的服务必须使用 `StaticApplicationContextServiceFetcher`，框架会在内部强制传入 `ctx.getApplicationContext()`。
