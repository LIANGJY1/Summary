# ApplicationContext 与 Application 生命周期

## 1.1 `getApplicationContext` 委托调用链

从任意 `Context` 调用 `getApplicationContext()` 经过三层方法委托：

第一层，`ContextWrapper` 转发给 `mBase`：

```java
@Override
public Context getApplicationContext() {
    return mBase.getApplicationContext();
}
```

`core/java/android/content/ContextWrapper.java`:154-158。

Activity、Service、Application 都是 ContextWrapper 子类，这一跳把请求送到链底的 ContextImpl。

第二层，`ContextImpl` 从 `LoadedApk` 读取 `Application`：

```java
@Override
public Context getApplicationContext() {
    return (mPackageInfo != null) ?
            mPackageInfo.getApplication() : mMainThread.getApplication();
}
```

`core/java/android/app/ContextImpl.java`:472-475。

mPackageInfo 非 null 时（应用上下文、Activity 上下文、Service 上下文都满足），取 mPackageInfo.getApplication()。mPackageInfo 为 null 时（理论上只有极早期系统上下文），回落 mMainThread.getApplication()。正常应用流程走前者。

第三层，`LoadedApk` 直接返回缓存字段：

```java
Application getApplication() {
    return mApplication;
}
```

`core/java/android/app/LoadedApk.java`:196-198。

mApplication 在 makeApplicationInner 里赋值（见第 2 节），此后不变。

结论：getApplicationContext() 返回的是 Application 对象本身，不是 Application 的 baseContext（ContextImpl）。Application 继承 ContextWrapper，它自己就是一个 Context，所以返回类型是 Context。这个事实解释了一个常见困惑：为什么 getApplicationContext() 返回的对象和 getBaseContext() 返回的对象不是同一个？因为前者是 Application（包装者），后者是 ContextImpl（实现体），两者经 mBase 关联但身份不同。

## 1.2 Application 与它的 baseContext

Application 的 attach 把两者绑定：

```java
/* package */ final void attach(Context context) {
    attachBaseContext(context);
    mLoadedApk = ContextImpl.getImpl(context).mPackageInfo;
}
```

`core/java/android/app/Application.java`:425-428。

attachBaseContext(context) 把 ContextImpl 设为 Application 的 mBase（ContextWrapper.attachBaseContext，`core/java/android/content/ContextWrapper.java`:103-108）。getImpl(context).mPackageInfo 沿包装链下钻取 LoadedApk 存为 mLoadedApk。

绑定后的对象关系：

```text
Application（ContextWrapper 子类）
  mBase ──→ ContextImpl（应用级）
              mPackageInfo ──→ LoadedApk
                                 mApplication ──→ Application（回指）
              mOuterContext ──→ Application（回指）
```

Application 与 ContextImpl 互相引用：Application 经 mBase 持有 ContextImpl，ContextImpl 经 mOuterContext 和 LoadedApk.mApplication 持有 Application。getApplicationContext 走的是 LoadedApk.mApplication 这条路，getBaseContext 走的是 Application.mBase 这条路，方向相反，对象不同。

## 1.3 为什么单例要持 ApplicationContext 而非 Activity

Application 的类注释给出了官方建议：

```java
/**
 * Base class for maintaining global application state. You can provide your own
 * implementation by creating a subclass and specifying the fully-qualified name
 * of this subclass as the <code>"android:name"</code> attribute in your
 * AndroidManifest.xml's <code>&lt;application&gt;</code> tag. The Application
 * class, or your subclass of the Application class, is instantiated before any
 * other class when the process for your application/package is created.
 *
 * <p class="note"><strong>Note: </strong>There is normally no need to subclass
 * Application.  In most situations, static singletons can provide the same
 * functionality in a more modular way.  If your singleton needs a global
 * context (for example to register broadcast receivers), include
 * {@link android.content.Context#getApplicationContext() Context.getApplicationContext()}
 * as a {@link android.content.Context} argument when invoking your singleton's
 * <code>getInstance()</code> method.
 * </p>
 */
```

`core/java/android/app/Application.java`:37-53。

instantiated before any other class when the process is created：进程创建时先于其他类实例化（严格说先于其他组件，ContentProvider 的 onCreate 在 Application.onCreate 之前，见 01 篇）。There is normally no need to subclass Application：通常不需要子类化 Application，静态单例更模块化。If your singleton needs a global context ... include Context.getApplicationContext() as a Context argument：单例需要全局 Context 时，把 getApplicationContext() 作为参数传入。

原因在生命周期：Application 与进程同寿，Activity 随时销毁。静态单例若持有 Activity Context，Activity 销毁后单例仍引用它，整棵 View 树与资源无法回收，构成内存泄漏（见 09 篇）。持有 ApplicationContext 则无此问题：它本来就与进程同寿，不存在提前销毁。

# 2. Application 的创建与防重

## 2.1 makeApplicationInner：三级防重

Application 实例的唯一创建点是 LoadedApk.makeApplicationInner：

```java
private Application makeApplicationInner(boolean forceDefaultAppClass,
        Instrumentation instrumentation, boolean allowDuplicateInstances) {
    if (mApplication != null) {
        return mApplication;
    }
    Trace.traceBegin(Trace.TRACE_TAG_ACTIVITY_MANAGER, "makeApplication");

    synchronized (sApplications) {
        final Application cached = sApplications.get(mPackageName);
        if (cached != null) {
            // Looks like this is always happening for the system server, because
            // the LoadedApk created in systemMain() -> attach() isn't cached properly?
            if (!"android".equals(mPackageName)) {
                Slog.wtfStack(TAG, "App instance already created for package=" + mPackageName
                        + " instance=" + cached);
            }
            if (!allowDuplicateInstances) {
                mApplication = cached;
                return cached;
            }
            // Some apps intentionally call makeApplication() to create a new Application
            // instance... Sigh...
        }
    }

    Application app = null;

    final String myProcessName = Process.myProcessName();
    String appClass = mApplicationInfo.getCustomApplicationClassNameForProcess(
            myProcessName);
    if (forceDefaultAppClass || (appClass == null)) {
        appClass = "android.app.Application";
    }

    try {
        final java.lang.ClassLoader cl = getClassLoader();
        if (!mPackageName.equals("android")) {
            Trace.traceBegin(Trace.TRACE_TAG_ACTIVITY_MANAGER,
                    "initializeJavaContextClassLoader");
            initializeJavaContextClassLoader();
            Trace.traceEnd(Trace.TRACE_TAG_ACTIVITY_MANAGER);
        }

        // Rewrite the R 'constants' for all library apks.
        SparseArray<String> packageIdentifiers = getAssets().getAssignedPackageIdentifiers(
                false, false);
        for (int i = 0, n = packageIdentifiers.size(); i < n; i++) {
            final int id = packageIdentifiers.keyAt(i);
            if (id == 0x01 || id == 0x7f) {
                continue;
            }

            rewriteRValues(cl, packageIdentifiers.valueAt(i), id);
        }

        ContextImpl appContext = ContextImpl.createAppContext(mActivityThread, this);
        // The network security config needs to be aware of multiple
        // applications in the same process to handle discrepancies
        NetworkSecurityConfigProvider.handleNewApplication(appContext);
        app = mActivityThread.mInstrumentation.newApplication(
                cl, appClass, appContext);
        appContext.setOuterContext(app);
    } catch (Exception e) {
        if (!mActivityThread.mInstrumentation.onException(app, e)) {
            Trace.traceEnd(Trace.TRACE_TAG_ACTIVITY_MANAGER);
            throw new RuntimeException(
                "Unable to instantiate application " + appClass
                + " package " + mPackageName + ": " + e.toString(), e);
        }
    }
    mActivityThread.mAllApplications.add(app);
    mApplication = app;
    if (!allowDuplicateInstances) {
        synchronized (sApplications) {
            sApplications.put(mPackageName, app);
        }
    }

    if (instrumentation != null) {
        try {
            instrumentation.callApplicationOnCreate(app);
        } catch (Exception e) {
            if (!instrumentation.onException(app, e)) {
                Trace.traceEnd(Trace.TRACE_TAG_ACTIVITY_MANAGER);
                throw new RuntimeException(
                    "Unable to create application " + app.getClass().getName()
                    + ": " + e.toString(), e);
            }
        }
    }

    Trace.traceEnd(Trace.TRACE_TAG_ACTIVITY_MANAGER);

    return app;
}
```

`core/java/android/app/LoadedApk.java`:1572-1666。

第一级防重：mApplication != null 直接返回。LoadedApk 实例字段，同包同进程只造一次。

第二级防重：sApplications 静态全局缓存按包名查。命中时，非 android 包打 wtf 日志（说明有异常路径重复创建），allowDuplicateInstances 为 false 则复用缓存。注释直言 Some apps intentionally call makeApplication() to create a new Application instance... Sigh...：有些应用故意调公开版 makeApplication 造新实例，框架为此保留了 allowDuplicateInstances 通道。公开版 makeApplication 传 true，内部版 makeApplicationInner 传 false：

```java
public Application makeApplication(boolean forceDefaultAppClass,
        Instrumentation instrumentation) {
    return makeApplicationInner(forceDefaultAppClass, instrumentation,
            /* allowDuplicateInstances= */ true);
}

public Application makeApplicationInner(boolean forceDefaultAppClass,
        Instrumentation instrumentation) {
    return makeApplicationInner(forceDefaultAppClass, instrumentation,
            /* allowDuplicateInstances= */ false);
}
```

`core/java/android/app/LoadedApk.java`:1551-1567。

类名选择：getCustomApplicationClassNameForProcess(myProcessName) 按进程名取定制 Application 类名（见第 5 节），无定制或 forceDefaultAppClass 时用 android.app.Application。forceDefaultAppClass 在受限备份模式为 true：备份环境不允许应用自定义 Application 类。

创建步骤：getClassLoader 取包类加载器；initializeJavaContextClassLoader 初始化 Java 上下文类加载器；rewriteRValues 重写共享库的 R 常量（库资源的包标识在运行时才确定，需要反射调 R.onResourcesLoaded 更新）；createAppContext 造应用级 ContextImpl；newApplication 反射实例化 Application 并 attach；setOuterContext(app) 把 ContextImpl 的反向引用指向 Application。

入账：mAllApplications.add(app) 加入 ActivityThread 的全应用列表，mApplication = app 存 LoadedApk 字段，sApplications.put 存全局缓存。

onCreate 调用：instrumentation != null 时调 callApplicationOnCreate。handleBindApplication 传 null（`core/java/android/app/ActivityThread.java`:7397），所以这一步不执行；onCreate 由 handleBindApplication 在安装 Provider 之后单独调（`core/java/android/app/ActivityThread.java`:7439）。performLaunchActivity 与 handleCreateService 传 mInstrumentation，但此时 Application 已存在，第一级防重直接返回，不会走到 onCreate 分支。

## 2.2 Instrumentation.newApplication

```java
public Application newApplication(ClassLoader cl, String className, Context context)
        throws InstantiationException, IllegalAccessException,
        ClassNotFoundException {
    Application app = getFactory(context.getPackageName())
            .instantiateApplication(cl, className);
    app.attach(context);
    return app;
}
```

`core/java/android/app/Instrumentation.java`:1390-1397。

getFactory 取 AppComponentFactory（清单可定制），instantiateApplication 反射构造 Application 实例。app.attach(context) 挂 baseContext（1.2 节）。此时 Application 的构造器已执行完毕，但 mBase 刚设好，onCreate 尚未调用。

这个顺序解释了一个实战纪律：Application 子类的构造器里不能调任何 Context 方法（getSharedPreferences、getSystemService 等），因为构造器执行时 attach 尚未发生，mBase 为 null。要做的初始化放 attachBaseContext 或 onCreate。

## 2.3 callApplicationOnCreate

```java
public void callApplicationOnCreate(Application app) {
    app.onCreate();
}
```

`core/java/android/app/Instrumentation.java`:1432-1434。

一行转发。Instrumentation 子类可覆写此方法拦截 Application.onCreate，这是测试框架的注入点。

# 3. Application 的生命周期回调

## 3.1 onCreate

```java
@CallSuper
public void onCreate() {
}
```

`core/java/android/app/Application.java`:308-313。

空实现，@CallSuper 要求子类覆写时调 super。执行时机：主线程，先于本进程全部 Activity、Service、Receiver 的创建（ContentProvider 除外，Provider.onCreate 在它之前，见 01 篇 2.3 节）。它挡在首组件落地的路上，耗时操作会拖慢冷启动。

## 3.2 onTerminate

```java
/**
 * This method is for use in emulated process environments.  It will
 * never be called on a production Android device, where processes are
 * removed by simply killing them; no user code (including this callback)
 * is executed when doing so.
 */
@CallSuper
public void onTerminate() {
}
```

`core/java/android/app/Application.java`:315-326。

注释直言：仅模拟进程环境使用，真机永不回调。真机杀进程直接 kill，不执行任何用户代码。把退出清理逻辑放 onTerminate 是无效的。

## 3.3 配置变化与内存回调

```java
@CallSuper
public void onConfigurationChanged(@NonNull Configuration newConfig) {
    mCallbacksController.dispatchConfigurationChanged(newConfig);
}

@CallSuper
public void onLowMemory() {
    mCallbacksController.dispatchLowMemory();
}

@CallSuper
public void onTrimMemory(int level) {
    mCallbacksController.dispatchTrimMemory(level);
}
```

`core/java/android/app/Application.java`:328-349。

三个回调都转发给 ComponentCallbacksController，由它分发给所有注册的 ComponentCallbacks。Application 自身不持配置状态，只做分发。onLowMemory 无分级，onTrimMemory 带 level 标明紧急程度（TRIM_MEMORY_RUNNING_MODERATE 到 TRIM_MEMORY_COMPLETE 等）。

## 3.4 registerComponentCallbacks 的三层行为

ComponentCallbacks 的注册在三个层级有不同行为，这是 A13 的一个行为变化点。

Context 基类默认转到 ApplicationContext：

```java
public void registerComponentCallbacks(ComponentCallbacks callback) {
    getApplicationContext().registerComponentCallbacks(callback);
}
```

`core/java/android/content/Context.java`:750-752。

Application 覆写收进自己的控制器：

```java
public void registerComponentCallbacks(ComponentCallbacks callback) {
    mCallbacksController.registerCallbacks(callback);
}
```

`core/java/android/app/Application.java`:353-355。

ContextWrapper 覆写带 T 行为变化：

```java
@Override
public void registerComponentCallbacks(ComponentCallbacks callback) {
    if (mBase != null) {
        mBase.registerComponentCallbacks(callback);
    } else if (!CompatChanges.isChangeEnabled(OVERRIDABLE_COMPONENT_CALLBACKS)) {
        super.registerComponentCallbacks(callback);
        synchronized (mLock) {
            // Also register ComponentCallbacks to ContextWrapper, so we can find the correct
            // Context to unregister it for compatibility.
            if (mCallbacksRegisteredToSuper == null) {
                mCallbacksRegisteredToSuper = new ArrayList<>();
            }
            mCallbacksRegisteredToSuper.add(callback);
        }
    } else {
        // Throw exception for Application targeting T+
        throw new IllegalStateException("ComponentCallbacks must be registered after "
                + "this ContextWrapper is attached to a base Context.");
    }
}
```

`core/java/android/content/ContextWrapper.java`:1535-1555。

三分支逻辑：mBase 已设：直接委托 base，正常路径。mBase 未设且 OVERRIDABLE_COMPONENT_CALLBACKS 未启用（targetSdk < T）：走 super（Context 基类，转到 ApplicationContext），同时记入 mCallbacksRegisteredToSuper 列表供注销时找回。这是旧兼容行为：attach 前注册也能工作，回调挂到 Application 上。mBase 未设且变更已启用（targetSdk >= T）：直接抛 IllegalStateException。A13 起，attach 前注册 ComponentCallbacks 不再允许。

OVERRIDABLE_COMPONENT_CALLBACKS 的定义：

```java
@ChangeId
@EnabledSince(targetSdkVersion = Build.VERSION_CODES.TIRAMISU)
@VisibleForTesting
public static final long OVERRIDABLE_COMPONENT_CALLBACKS = 193247900L;
```

`core/java/android/content/Context.java`:129-132。

@EnabledSince(targetSdkVersion = TIRAMISU)：targetSdk 33 起自动启用。这个变更的实际影响：在 Application 构造器里调 registerComponentCallbacks 的代码，targetSdk 升到 33 后会崩溃，必须移到 attachBaseContext 之后。

# 4. ActivityLifecycleCallbacks

## 4.1 注册与分发

Application 提供全进程 Activity 生命周期观测：

```java
public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
    synchronized (mActivityLifecycleCallbacks) {
        mActivityLifecycleCallbacks.add(callback);
    }
}

public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {
    synchronized (mActivityLifecycleCallbacks) {
        mActivityLifecycleCallbacks.remove(callback);
    }
}
```

`core/java/android/app/Application.java`:366-379。

持列表锁增删，防并发撕裂。分发以 onActivityCreated 为例：

```java
/* package */ void dispatchActivityCreated(@NonNull Activity activity,
        @Nullable Bundle savedInstanceState) {
    Object[] callbacks = collectActivityLifecycleCallbacks();
    if (callbacks != null) {
        for (int i=0; i<callbacks.length; i++) {
            ((ActivityLifecycleCallbacks)callbacks[i]).onActivityCreated(activity,
                    savedInstanceState);
        }
    }
}
```

`core/java/android/app/Application.java`:449-458。

先快照回调数组再逐个调用，避免分发过程中注册/注销导致并发修改。

## 4.2 Pre/Post 对

ActivityLifecycleCallbacks 的每个生命周期环节有三个回调：Pre、正、Post。以 Created 为例：

```java
default void onActivityPreCreated(@NonNull Activity activity,
        @Nullable Bundle savedInstanceState) {
}

void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState);

default void onActivityPostCreated(@NonNull Activity activity,
        @Nullable Bundle savedInstanceState) {
}
```

`core/java/android/app/Application.java`:83-101。

onActivityPreCreated 在 Activity.onCreate 之前触发，onActivityCreated 在 Activity 调 super.onCreate 时触发，onActivityPostCreated 在 onCreate 完整返回后触发。Pre 与 Post 是 default 空实现，旧监听者不必全量重写。这个三方观测窗口让框架级监控（如性能埋点、页面追踪）能精确夹住组件自身的创建逻辑。

# 5. 多进程下的 Application

## 5.1 每进程各一份

Application 实例与进程绑定，不与包绑定。同一应用声明 android:process 开启多进程时，每个进程各走一遍 handleBindApplication，各造各的 Application。sApplications 缓存是进程内静态字段，跨进程不共享。

这意味着：多进程应用的静态单例在每个进程各有一份，互不可见。进程间共享状态必须走 IPC（ContentProvider、AIDL、SharedPreferences 的跨进程模式已废弃，见 07 篇）。

## 5.2 按进程定制 Application 类名

A13 支持按进程名指定不同的 Application 子类：

```java
public String getCustomApplicationClassNameForProcess(String processName) {
    if (mAppClassNamesByProcess != null) {
        String byProcess = mAppClassNamesByProcess.get(processName);
        if (byProcess != null) {
            return byProcess;
        }
    }
    return className;
}
```

`core/java/android/content/pm/ApplicationInfo.java`:2898-2906。

mAppClassNamesByProcess 按进程名映射定制类名，命中则返回，否则回落 className（清单 application 标签的 android:name）。makeApplicationInner 用 Process.myProcessName() 查这个映射（`core/java/android/app/LoadedApk.java`:1599-1601），所以不同进程可以跑不同的 Application 子类。典型场景：推送进程用轻量 Application，主进程用完整 Application。

## 5.3 进程名

```java
public static String getProcessName() {
    return ActivityThread.currentProcessName();
}
```

`core/java/android/app/Application.java`:411-413（方法体委托 ActivityThread 的进程名缓存）。

默认进程名即包名，非默认进程形如 com.example.app:remote。判断当前进程是否主进程，比较 getProcessName() 与 getPackageName() 即可。

# 6. 实战纪律

从本篇源码事实推出四条纪律。

第一，Application 构造器里不调 Context 方法。构造器执行时 mBase 为 null（2.2 节），任何 getSharedPreferences、getSystemService 都会 NullPointerException。初始化放 attachBaseContext（mBase 已设）或 onCreate（全部装配完毕）。

第二，Application.onCreate 不做耗时操作。它挡在首组件落地的路上（3.1 节），主线程同步执行，耗时直接拖慢冷启动。懒初始化、异步预热是正确做法。

第三，静态单例持 ApplicationContext 不持 Activity。Application 与进程同寿（1.3 节），Activity 随时销毁，持后者构成泄漏。

第四，多进程不共享 Application 状态。每进程各一份（5.1 节），静态变量跨进程不可见，共享状态走 IPC。

## 6.5 全局回调注册（`ActivityLifecycleCallbacks` / `ComponentCallbacks`）的内存泄漏风险

`Application` 实例生命周期与进程一致，直接持有 `Application` 引用不构成泄漏；反之，若短生命周期组件调用 `application.registerActivityLifecycleCallbacks(...)` 或 `registerComponentCallbacks(...)` 时注册了隐式持有外层 `Activity` 引用的非静态内部类或 Lambda，且在页面销毁时未调用对应的 `unregister*`，进程级回调集合将持续强引用该 `Activity` 直到进程终止（详见 [09b 篇第 9 节](09b-高频与现代Context泄漏全景解剖.md)）。

```mermaid
flowchart LR
    App["Application (进程级 GC Root)"] -->|"mActivityLifecycleCallbacks / mComponentCallbacks"| CB["未反注册的非静态内部类/Lambda 回调"]
    CB -->|"this$0 / 闭包捕获引用"| Act["已销毁 Activity (阻止 GC 回收)"]
```

# 7. 本篇小结

getApplicationContext() 经 ContextWrapper 转发、ContextImpl 取 LoadedApk.getApplication()、`LoadedApk` 读取 `mApplication` 三层委托，最终返回 Application 对象本身。Application 与它的 baseContext（ContextImpl）是两个对象，经 mBase 与 mOuterContext 双向关联。Application 实例由 makeApplicationInner 创建，三级防重（mApplication 字段、sApplications 全局缓存、allowDuplicateInstances 开关），经 Instrumentation.newApplication 反射构造并 attach。生命周期时序：attachBaseContext → ContentProvider.onCreate → Application.onCreate；onTerminate 真机不回调；配置与内存回调经 ComponentCallbacksController 分发；A13 起 attach 前注册 ComponentCallbacks 抛异常。ActivityLifecycleCallbacks 提供 Pre/正/Post 三方观测。多进程各造各的 Application，A13 支持按进程名定制 Application 子类。

---

[← 上一篇：01 ContextImpl 创建全流程](01-ContextImpl创建全流程.md) | [返回总目录](README.md) | [下一篇：03 Context 与四大组件协作 →](03-Context与四大组件协作.md)