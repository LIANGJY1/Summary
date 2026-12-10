# Context 与系统服务：SystemServiceRegistry

# 1. 调用链总览

`getSystemService` 的完整调用链如下：

```text
Context.getSystemService(Class) → 映射到服务名
  → Context.getSystemService(String)（抽象契约）
    → ContextImpl.getSystemService(String)（StrictMode 视觉上下文校验 + 转发）
      → SystemServiceRegistry.getSystemService(ContextImpl, String)（查表）
        → ServiceFetcher.getService(ContextImpl)（取实例）
          → CachedServiceFetcher：按 ContextImpl 槽位缓存 + 并发状态机控制
          → StaticServiceFetcher：进程级单例
            → createService(ContextImpl)（延迟初始化）
```

按 `Class` 获取的泛型版本为 `Context` 基类非抽象方法，先经 `getSystemServiceName(Class)` 映射为服务名再委托字符串版本，确保子类覆写 `getSystemService(String)` 生效（`core/java/android/content/Context.java`:4279-4285）：

```java
public final @Nullable <T> T getSystemService(@NonNull Class<T> serviceClass) {
    String serviceName = getSystemServiceName(serviceClass);
    return serviceName != null ? (T)getSystemService(serviceName) : null;
}
```

# 2. 五档 `CONTEXT_TYPE` 与 `WINDOW_SERVICE` 上下文校验

`ContextImpl` 通过 `mContextType` 将上下文划分为五个等级（`core/java/android/app/ContextImpl.java`:314、320、325、330、338）：

| 常量 | 值 | 语义边界 | `isUiContext()` |
| --- | --- | --- | --- |
| `CONTEXT_TYPE_NON_UI` | `0` | 非 UI 上下文（如 `Application`、`Service`），不关联 `Display` | `false` |
| `CONTEXT_TYPE_DISPLAY_CONTEXT` | `1` | 关联指定 `Display`，但不接收动态配置变更 | `false` |
| `CONTEXT_TYPE_ACTIVITY` | `2` | `Activity` 及其派生上下文 | `true` |
| `CONTEXT_TYPE_WINDOW_CONTEXT` | `3` | `WindowContext` 及其派生上下文 | `true` |
| `CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI` | `4` | 系统上下文或 `SystemUI` 上下文 | `true` |

`isUiContext()` 的判定实现（`core/java/android/app/ContextImpl.java`:2458-2471）：

```java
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

`ContextImpl.getSystemService(String)` 在转发前执行视觉上下文校验：

```java
@Override
public Object getSystemService(String name) {
    if (vmIncorrectContextUseEnabled()) {
        // Check incorrect Context usage.
        if (WINDOW_SERVICE.equals(name) && !isUiContext()) {
            final String errorMessage = "Tried to access visual service "
                    + SystemServiceRegistry.getSystemServiceClassName(name)
                    + " from a non-visual Context:" + getOuterContext();
            final String message = "WindowManager should be accessed from Activity or other "
                    + "visual Context. Use an Activity or a Context created with "
                    + "Context#createWindowContext(int, Bundle), which are adjusted to "
                    + "the configuration and visual bounds of an area on screen.";
            final Exception exception = new IllegalAccessException(errorMessage);
            StrictMode.onIncorrectContextUsed(message, exception);
            Log.e(TAG, errorMessage + " " + message, exception);
        }
    }
    return SystemServiceRegistry.getSystemService(this, name);
}
```

`core/java/android/app/ContextImpl.java`:2428-2445。

`vmIncorrectContextUseEnabled()` 是 StrictMode VM 策略开关。启用后，从非 UI 上下文获取 `WINDOW_SERVICE` 会触发 StrictMode 违规回调并输出错误日志，但不会阻断对象返回，属于运行期诊断校验。检查完成后转发至 `SystemServiceRegistry.getSystemService(this, name)`。

# 3. SystemServiceRegistry：三张表

## 3.1 表结构

```java
public final class SystemServiceRegistry {
    ...
    // Service registry information.
    // This information is never changed once static initialization has completed.
    private static final Map<Class<?>, String> SYSTEM_SERVICE_NAMES =
            new ArrayMap<Class<?>, String>();
    private static final Map<String, ServiceFetcher<?>> SYSTEM_SERVICE_FETCHERS =
            new ArrayMap<String, ServiceFetcher<?>>();
    private static final Map<String, String> SYSTEM_SERVICE_CLASS_NAMES = new ArrayMap<>();

    private static int sServiceCacheSize;

    private static volatile boolean sInitializing;

    // Not instantiable.
    private SystemServiceRegistry() { }
```

`core/java/android/app/SystemServiceRegistry.java`:263-289。

三张表各司一职。SYSTEM_SERVICE_NAMES：Class → 服务名，供 getSystemService(Class) 反查名字。SYSTEM_SERVICE_FETCHERS：服务名 → ServiceFetcher 工厂，供 getSystemService(String) 取实例。SYSTEM_SERVICE_CLASS_NAMES：服务名 → 类简名，供诊断日志用。注释 This information is never changed once static initialization has completed：静态初始化完成后不再变化，运行期只读。

sServiceCacheSize：缓存槽位计数器，每个 CachedServiceFetcher 注册时领一个递增下标。私有构造器封死实例化：纯静态工具类。

## 3.2 注册：static 块一次性登记

```java
static {
    //CHECKSTYLE:OFF IndentationCheck
    registerService(Context.ACCESSIBILITY_SERVICE, AccessibilityManager.class,
            new CachedServiceFetcher<AccessibilityManager>() {
        @Override
        public AccessibilityManager createService(ContextImpl ctx) {
            return AccessibilityManager.getInstance(ctx);
        }});
    ...
}
```

`core/java/android/app/SystemServiceRegistry.java`:294-303。

类加载时 static 块执行，上百个 registerService 调用一次性登记全部服务（其中 CachedServiceFetcher 127 个、StaticServiceFetcher 9 个，另有模块扩展入口经 registerStaticService/registerContextAwareService 间接注册）。注册的是怎么造（fetcher 工厂），而非服务本体。服务实例在首次 getSystemService 时才创建。

registerService 写三张表：

```java
private static <T> void registerService(@NonNull String serviceName,
        @NonNull Class<T> serviceClass, @NonNull ServiceFetcher<T> serviceFetcher) {
    SYSTEM_SERVICE_NAMES.put(serviceClass, serviceName);
    SYSTEM_SERVICE_FETCHERS.put(serviceName, serviceFetcher);
    SYSTEM_SERVICE_CLASS_NAMES.put(serviceName, serviceClass.getSimpleName());
}
```

`core/java/android/app/SystemServiceRegistry.java`:1937-1942。

一次登记三向可查。

## 3.3 查表主入口

```java
public static Object getSystemService(ContextImpl ctx, String name) {
    if (name == null) {
        return null;
    }
    final ServiceFetcher<?> fetcher = SYSTEM_SERVICE_FETCHERS.get(name);
    if (fetcher == null) {
        if (sEnableServiceNotFoundWtf) {
            Slog.wtf(TAG, "Unknown manager requested: " + name);
        }
        return null;
    }

    final Object ret = fetcher.getService(ctx);
    if (sEnableServiceNotFoundWtf && ret == null) {
        // Some services do return null in certain situations, so don't do WTF for them.
        switch (name) {
            case Context.CONTENT_CAPTURE_MANAGER_SERVICE:
            case Context.APP_PREDICTION_SERVICE:
            case Context.INCREMENTAL_SERVICE:
            case Context.ETHERNET_SERVICE:
                return null;
        }
        Slog.wtf(TAG, "Manager wrapper not available: " + name);
        return null;
    }
    return ret;
}
```

`core/java/android/app/SystemServiceRegistry.java`:1885-1911。

name 为 null 返回 null。查 SYSTEM_SERVICE_FETCHERS 取 fetcher，未知名返回 null（开关开启时记 wtf）。fetcher.getService(ctx) 取实例。ret 为 null 时，白名单服务（CONTENT_CAPTURE_MANAGER_SERVICE 等四个）允许空结果不记 wtf，其余记 wtf。白名单存在的原因：这些服务在特定设备或配置下确实不可用，空结果是正常状态而非错误。

# 4. CachedServiceFetcher：按上下文缓存

## 4.1 槽位分配

```java
static abstract class CachedServiceFetcher<T> implements ServiceFetcher<T> {
    private final int mCacheIndex;

    CachedServiceFetcher() {
        // Note this class must be instantiated only by the static initializer of the
        // outer class (SystemServiceRegistry), which already does the synchronization,
        // so bare access to sServiceCacheSize is okay here.
        mCacheIndex = sServiceCacheSize++;
    }
```

`core/java/android/app/SystemServiceRegistry.java`:2202-2213。

构造即领全局递增槽位号 mCacheIndex。登记顺序定缓存下标，全进程一致。注释说明为什么免锁：只在 static 初始化器里实例化，类加载机制已保证同步。

ContextImpl 构造时按槽位总数开缓存数组：

```java
// The system service cache for the system services that are cached per-ContextImpl.
@UnsupportedAppUsage
final Object[] mServiceCache = SystemServiceRegistry.createServiceCache();
```

`core/java/android/app/ContextImpl.java`:378-380。

```java
public static Object[] createServiceCache() {
    return new Object[sServiceCacheSize];
}
```

`core/java/android/app/SystemServiceRegistry.java`:1874-1876。

每个 ContextImpl 各持一份 Object 数组，长度等于 CachedServiceFetcher 的注册总数。按下标存取，O(1) 查缓存。

## 4.2 并发状态机控制：getService

```java
@Override
@SuppressWarnings("unchecked")
public final T getService(ContextImpl ctx) {
    final Object[] cache = ctx.mServiceCache;
    final int[] gates = ctx.mServiceInitializationStateArray;
    boolean interrupted = false;

    T ret = null;

    for (;;) {
        boolean doInitialize = false;
        synchronized (cache) {
            // Return it if we already have a cached instance.
            T service = (T) cache[mCacheIndex];
            if (service != null) {
                ret = service;
                break; // exit the for (;;)
            }

            // If we get here, there's no cached instance.

            // Grr... if gate is STATE_READY, then this means we initialized the service
            // once but someone cleared it.
            // We start over from STATE_UNINITIALIZED.
            // Similarly, if the previous attempt returned null, we'll retry again.
            if (gates[mCacheIndex] == ContextImpl.STATE_READY
                    || gates[mCacheIndex] == ContextImpl.STATE_NOT_FOUND) {
                gates[mCacheIndex] = ContextImpl.STATE_UNINITIALIZED;
            }

            // It's possible for multiple threads to get here at the same time, so
            // use the "gate" to make sure only the first thread will call createService().

            // At this point, the gate must be either UNINITIALIZED or INITIALIZING.
            if (gates[mCacheIndex] == ContextImpl.STATE_UNINITIALIZED) {
                doInitialize = true;
                gates[mCacheIndex] = ContextImpl.STATE_INITIALIZING;
            }
        }

        if (doInitialize) {
            // Only the first thread gets here.

            T service = null;
            @ServiceInitializationState int newState = ContextImpl.STATE_NOT_FOUND;
            try {
                // This thread is the first one to get here. Instantiate the service
                // *without* the cache lock held.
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
            break; // exit the for (;;)
        }
        // The other threads will wait for the first thread to call notifyAll(),
        // and go back to the top and retry.
        synchronized (cache) {
            // Repeat until the state becomes STATE_READY or STATE_NOT_FOUND.
            // We can't respond to interrupts here; just like we can't in the "doInitialize"
            // path, so we remember the interrupt state here and re-interrupt later.
            while (gates[mCacheIndex] < ContextImpl.STATE_READY) {
                try {
                    // Clear the interrupt state.
                    interrupted |= Thread.interrupted();
                    cache.wait();
                } catch (InterruptedException e) {
                    // This shouldn't normally happen, but if someone interrupts the
                    // thread, it will.
                    Slog.w(TAG, "getService() interrupted");
                    interrupted = true;
                }
            }
        }
    }
    ...
    return ret;
}
```

`core/java/android/app/SystemServiceRegistry.java`:2215-2306。

锁内查缓存：cache[mCacheIndex] 非 null 直接返回，热路径一次 synchronized 即完成。

状态重置：gates 为 STATE_READY 或 STATE_NOT_FOUND 但缓存为 null，说明实例曾被清除或上次创建失败，重置为 STATE_UNINITIALIZED 允许重试。

首线程选举：gates 为 STATE_UNINITIALIZED 时，当前线程置 doInitialize = true 并把状态改为 STATE_INITIALIZING。锁保证只有一个线程能走到这里。

锁外创建：doInitialize 为 true 的线程在锁外调 createService(ctx)。注释 Instantiate the service without the cache lock held：创建可能耗时（取 binder、构造对象），持锁会阻塞其他服务获取。创建成功 newState = STATE_READY，ServiceNotFoundException 则 newState = STATE_NOT_FOUND。finally 锁内写缓存、写状态、notifyAll 唤醒等待者。

其他线程等待：doInitialize 为 false 的线程锁内 wait，直到 gates >= STATE_READY，然后回到循环顶部重查缓存。中断状态记住并在最后恢复，不吞中断。

四态定义：

```java
static final int STATE_UNINITIALIZED = 0;
static final int STATE_INITIALIZING = 1;
static final int STATE_READY = 2;
static final int STATE_NOT_FOUND = 3;
```

`core/java/android/app/ContextImpl.java`:382-385。

这个设计比双检锁更精细：双检锁只防重复创建，这里还处理了创建失败重试、实例被清除后重建、等待者中断恢复三种情况。

## 4.3 注册示例：四种构造模式

CachedServiceFetcher 的 createService 有四种典型构造模式。

模式一，取 binder 转型注入（AlarmManager）：

```java
registerService(Context.ALARM_SERVICE, AlarmManager.class,
        new CachedServiceFetcher<AlarmManager>() {
    @Override
    public AlarmManager createService(ContextImpl ctx) throws ServiceNotFoundException {
        IBinder b = ServiceManager.getServiceOrThrow(Context.ALARM_SERVICE);
        IAlarmManager service = IAlarmManager.Stub.asInterface(b);
        return new AlarmManager(service, ctx);
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:354-363。

ServiceManager.getServiceOrThrow 取 binder，缺失即抛 ServiceNotFoundException。Stub.asInterface 转 AIDL 代理，注入 Manager 构造器。

模式二，传外部上下文与主线程 Handler（ActivityManager）：

```java
registerService(Context.ACTIVITY_SERVICE, ActivityManager.class,
        new CachedServiceFetcher<ActivityManager>() {
    @Override
    public ActivityManager createService(ContextImpl ctx) {
        return new ActivityManager(ctx.getOuterContext(), ctx.mMainThread.getHandler());
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:326-333。

getOuterContext() 传组件身份（Activity/Application），主线程 Handler 供应用侧回调派发。

模式三，每上下文一份的 UI 对象（WindowManager、LayoutInflater）：

```java
registerService(Context.WINDOW_SERVICE, WindowManager.class,
        new CachedServiceFetcher<WindowManager>() {
    @Override
    public WindowManager createService(ContextImpl ctx) {
        return new WindowManagerImpl(ctx);
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:936-944。

```java
registerService(Context.LAYOUT_INFLATER_SERVICE, LayoutInflater.class,
        new CachedServiceFetcher<LayoutInflater>() {
    @Override
    public LayoutInflater createService(ContextImpl ctx) {
        return new PhoneLayoutInflater(ctx.getOuterContext());
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:629-637。

WindowManagerImpl 与 PhoneLayoutInflater 必须绑上下文：前者需要 Display 与窗口令牌，后者需要主题。不同 Activity 各拿各的实例。

模式四，主题隔离包装（NotificationManager）：

```java
registerService(Context.NOTIFICATION_SERVICE, NotificationManager.class,
        new CachedServiceFetcher<NotificationManager>() {
    @Override
    public NotificationManager createService(ContextImpl ctx) {
        final Context outerContext = ctx.getOuterContext();
        return new NotificationManager(
            new ContextThemeWrapper(outerContext,
                    Resources.selectSystemTheme(0,
                            outerContext.getApplicationInfo().targetSdkVersion,
                            com.android.internal.R.style.Theme_Dialog,
                            com.android.internal.R.style.Theme_Holo_Dialog,
                            com.android.internal.R.style.Theme_DeviceDefault_Dialog,
                            com.android.internal.R.style.Theme_DeviceDefault_Light_Dialog)),
            ctx.mMainThread.getHandler());
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:659-675。

NotificationManager 用 ContextThemeWrapper 包一层系统主题，防止应用主题污染通知样式。

# 5. StaticServiceFetcher：进程级单例

```java
static abstract class StaticServiceFetcher<T> implements ServiceFetcher<T> {
    private T mCachedInstance;

    @Override
    public final T getService(ContextImpl ctx) {
        synchronized (StaticServiceFetcher.this) {
            if (mCachedInstance == null) {
                try {
                    mCachedInstance = createService();
                } catch (ServiceNotFoundException e) {
                    onServiceNotFound(e);
                }
            }
            return mCachedInstance;
        }
    }

    public abstract T createService() throws ServiceNotFoundException;
}
```

`core/java/android/app/SystemServiceRegistry.java`:2318-2339。

以自身为锁懒建单例，mCachedInstance 全进程一份，与传入上下文完全无关。createService 无 ContextImpl 参数：这些服务不需要上下文。

典型示例（InputManager）：

```java
registerService(Context.INPUT_SERVICE, InputManager.class,
        new StaticServiceFetcher<InputManager>() {
    @Override
    public InputManager createService() {
        return InputManager.getInstance();
    }});
```

`core/java/android/app/SystemServiceRegistry.java`:567-575。

InputManager.getInstance() 本身就是进程级单例，输入管线天然进程级，无需按上下文分身。全类共 9 个 StaticServiceFetcher 注册。

## 5.1 两种缓存层级对比

| 维度 | CachedServiceFetcher | StaticServiceFetcher |
| --- | --- | --- |
| 缓存位置 | ContextImpl.mServiceCache 数组 | fetcher 自身 mCachedInstance 字段 |
| 实例数量 | 每个 ContextImpl 各一份 | 全进程一份 |
| 锁 | 缓存数组对象 | fetcher 自身 |
| createService 参数 | ContextImpl | 无 |
| 典型服务 | WindowManager、LayoutInflater、ActivityManager | InputManager、CountryDetector |
| 注册数量 | 127 | 9 |

选择依据：服务是否需要上下文。需要 Display、主题、userId、Handler 的走 Cached；不需要的走 Static。

## 5.2 模块扩展入口

Mainline 模块（apex）通过 registerStaticService 与 registerContextAwareService 注册自己的服务包装器：

```java
public static <TServiceClass> void registerStaticService(
        @NonNull String serviceName, @NonNull Class<TServiceClass> serviceWrapperClass,
        @NonNull StaticServiceProducerWithBinder<TServiceClass> serviceProducer) {
    ensureInitializing("registerStaticService");
    ...
    registerService(serviceName, serviceWrapperClass,
            new StaticServiceFetcher<TServiceClass>() {
                @Override
                public TServiceClass createService() throws ServiceNotFoundException {
                    return serviceProducer.createService(
                            ServiceManager.getServiceOrThrow(serviceName));
                }});
}
```

`core/java/android/app/SystemServiceRegistry.java`:2068-2086。

ensureInitializing 守卫只许在静态初始化期调用：

```java
private static void ensureInitializing(String methodName) {
    Preconditions.checkState(sInitializing, "Internal error: %s"
            + " can only be called during class initialization.", methodName);
}
```

`core/java/android/app/SystemServiceRegistry.java`:1863-1866。

运行期调用即抛 IllegalStateException。这保证了注册表不可变：运行期只读，无并发写入风险。

# 6. 服务缺失的分级告警

```java
public static void onServiceNotFound(ServiceNotFoundException e) {
    // We're mostly interested in tracking down long-lived core system
    // components that might stumble if they obtain bad references; just
    // emit a tidy log message for normal apps
    if (android.os.Process.myUid() < android.os.Process.FIRST_APPLICATION_UID) {
        Log.wtf(TAG, e.getMessage(), e);
    } else {
        Log.w(TAG, e.getMessage());
    }
}
```

`core/java/android/app/SystemServiceRegistry.java`:2345-2354。

系统进程（uid < FIRST_APPLICATION_UID）记 wtf（可能触发 dropbox 甚至崩溃），普通应用仅记 warn。原因：系统组件长期驻留，拿到坏引用影响面大；应用进程随时可重启，warn 足够。

# 7. 实战问题

## 7.1 getSystemService 返回 null 的三种情况

服务名未注册（拼写错误或自定义名字）：fetcher 为 null，返回 null。服务 binder 缺失（ServiceNotFoundException）：createService 抛异常被捕获，缓存写入 null，返回 null。白名单服务在特定设备不可用：正常返回 null。应用代码应判空，尤其是非核心服务。

## 7.2 从 Application 取 WindowManager 会怎样

能取到，但 StrictMode 开启时报告违规（第 2 节）。取到的 WindowManagerImpl 绑的是 Application 的 ContextImpl，无 Display 无令牌，addView 时无法正确放置窗口。正确做法：从 Activity 取，或用 createWindowContext 创建带 Display 的上下文。

## 7.3 同一服务从不同 Activity 获取是否同一实例

CachedServiceFetcher 注册的服务：不是。每个 Activity 的 ContextImpl 各有缓存数组，各造各的实例。WindowManager、LayoutInflater 因此每 Activity 一份。StaticServiceFetcher 注册的服务：是。全进程一份，与上下文无关。

## 7.4 getSystemService(Class) 与 getSystemService(String) 的性能差异

Class 版多一次 SYSTEM_SERVICE_NAMES 查表（Class → String），然后走 String 版同一路径。差异可忽略，Class 版类型安全无需强转，推荐优先使用。

## 7.5 系统服务缓存与 Context 内存泄漏风险（`StaticServiceFetcher` vs `CachedServiceFetcher`）

```mermaid
flowchart LR
    subgraph Cached["CachedServiceFetcher (127 个)"]
        CI["ContextImpl.mServiceCache[]"] -->|"生命周期与宿主 ContextImpl 一致"| Svc1["WindowManagerImpl / LayoutInflater"]
    end
    subgraph Static["StaticServiceFetcher (进程级单例)"]
        Reg["SystemServiceRegistry 静态缓存"] -->|"GC Root (生命周期与进程一致)"| Svc2["全局 Manager 单例"]
        Svc2 -.->|"若内部持有传入的 Activity 引用"| Leak["首个 Activity 实例无法被 GC 回收"]
    end
```

从内存生命周期视角看，两类 `ServiceFetcher` 的引用作用域截然不同（详见 [09 篇第 4.1 节](09-Context内存泄漏本质与框架审计机制.md)）：
1. **`CachedServiceFetcher`**：实例缓存在各自 `ContextImpl.mServiceCache[]` 数组中，随宿主 `Activity` 销毁而同步释放；
2. **`StaticServiceFetcher`**：实例由 `SystemServiceRegistry` 静态字段长期持有、全进程唯一。对于采用静态单例或内部静态缓存的系统服务，若初始化阶段缓存了调用方传入的 `Activity` 引用而非 `getApplicationContext()`，将导致该 `Activity` 永久保持 GC 可达。因此，获取非 UI 类系统服务应统一通过 `applicationContext.getSystemService(...)` 调用；同时需关注 `InputMethodManager` 单例持有焦点 `ViewRootImpl` 引用的框架级泄漏路径（[09 篇 4.2 节](09-Context内存泄漏本质与框架审计机制.md)）。

# 8. 本篇小结

getSystemService 经 ContextImpl 上下文校验后转发 SystemServiceRegistry。注册表三张表（Class→名、名→fetcher、名→类简名）在 static 块一次性登记 138 个服务，运行期只读。CachedServiceFetcher 按 ContextImpl 缓存数组存取，槽位号注册时分配，并发状态机控制保证并发下只首线程创建、其余等待重查，创建在锁外执行。StaticServiceFetcher 以自身为锁懒建进程级单例，9 个上下文无关服务走它。服务缺失分级告警：系统进程 wtf，应用 warn。UI 服务（WindowManager）从非 UI 上下文获取触发 StrictMode 报告但不阻断。

---

[← 上一篇：04 Context 与 PackageManager](04-Context与PackageManager.md) | [返回总目录](README.md) | [下一篇：06 Context 与资源系统 →](06-Context与资源系统.md)