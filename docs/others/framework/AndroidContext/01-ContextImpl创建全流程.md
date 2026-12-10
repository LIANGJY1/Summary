# Context 类型体系与 ContextImpl 创建全流程

## 0.1 三层类型体系与装饰模式

Android 的 `Context` 体系采用**抽象基类 + 包级私有实现 + 装饰器（Decorator）**三层架构：

- **`Context`**（`core/java/android/content/Context.java`:109-120）：抽象契约类，声明 133 个 `public abstract` 方法与跨组件常量（`MODE_PRIVATE`、`BIND_AUTO_CREATE`、`RECEIVER_EXPORTED` 等，`:176`/`:311`/`:601`/`:615`），并提供少量非抽象委托方法（如 `getSystemService(Class)`）。应用无法直接实例化。
- **`ContextImpl`**（`core/java/android/app/ContextImpl.java`:223）：包级私有（package-private）的唯一完整实现类，持有全部运行时状态（`mMainThread`、`mPackageInfo`、`mToken`、`mUser`、`mContentResolver`、`mBasePackageName`、`mOpPackageName`、`mResourcesManager`、`mResources`、`mDisplay`，`:244-274`）。包级私有访问控制阻止 `android.app` 包外的任何类直接继承或篡改核心实现。
- **`ContextWrapper`**（`core/java/android/content/ContextWrapper.java`:65-73）：公开的装饰基类，内部持有 `Context mBase`，默认将全部方法调用委托至 `mBase`。`mBase` 仅允许通过构造器或 `attachBaseContext()` 绑定一次，重复调用抛出 `IllegalStateException("Base context already set")`（`:103-108`）。

```mermaid
flowchart TB
    C["Context (abstract)"]
    CI["ContextImpl (package-private)<br/>mMainThread / mPackageInfo / mToken / mServiceCache"]
    CW["ContextWrapper (mBase)"]
    CTW["ContextThemeWrapper (独立主题)"]
    App["Application"]
    Svc["Service"]
    Act["Activity"]

    C <|-- CI
    C <|-- CW
    CW <|-- App
    CW <|-- Svc
    CW <|-- CTW
    CTW <|-- Act
    CW -.->|"mBase"| CI
    CI -.->|"mOuterContext"| Act
```

## 0.2 包装链解包：`ContextImpl.getImpl`

`ContextWrapper` 允许嵌套（例如 `Dialog` 的上下文链为 `ContextThemeWrapper → Activity → ContextImpl`）。框架内部需要访问底层 `ContextImpl` 字段时，通过 `ContextImpl.getImpl()` 迭代解包（`core/java/android/app/ContextImpl.java`:408-415）：

```java
static ContextImpl getImpl(Context context) {
    Context nextContext;
    while ((context instanceof ContextWrapper) &&
            (nextContext=((ContextWrapper)context).getBaseContext()) != null) {
        context = nextContext;
    }
    return (ContextImpl)context;
}
```

`Application.attach()` 即通过 `ContextImpl.getImpl(context).mPackageInfo` 缓存 `mLoadedApk` 引用（`core/java/android/app/Application.java`:425-428）。

# 1. 进程入口：main 与 attach

## 1.1 ActivityThread.main

应用进程由 Zygote fork 而来，fork 后执行的入口是 ActivityThread.main：

```java
public static void main(String[] args) {
    ...
    Environment.initForCurrentUser();
    ...
    Looper.prepareMainLooper();
    ...
    ActivityThread thread = new ActivityThread();
    thread.attach(false, startSeq);

    if (sMainThreadHandler == null) {
        sMainThreadHandler = thread.getHandler();
    }
    ...
    Looper.loop();

    throw new RuntimeException("Main thread loop unexpectedly exited");
}
```

`core/java/android/app/ActivityThread.java`:8590-8648。

Environment.initForCurrentUser：初始化当前用户的存储环境，此后 getDataDir 等路径才有正确的用户前缀。Looper.prepareMainLooper：为主线程准备消息队列，这是全进程唯一的主线程 Looper，后续所有 Context 的 getMainLooper 都返回它。new ActivityThread()：构造主线程对象，构造器只做一件事：

```java
ActivityThread() {
    mResourcesManager = ResourcesManager.getInstance();
}
```

`core/java/android/app/ActivityThread.java`:3010-3012。

取 ResourcesManager 全局单例。thread.attach(false, startSeq)：向 AMS 注册本进程，false 表示非系统进程。Looper.loop()：进入消息循环，此后主线程靠消息驱动，bindApplication、launchActivity 等事务都以消息形式到达。循环若意外返回，直接抛异常自杀，避免留下没有消息循环的僵尸进程。

## 1.2 attach：向 AMS 交付进程身份

attach 的普通应用分支：

```java
private void attach(boolean system, long startSeq) {
    sCurrentActivityThread = this;
    mConfigurationController = new ConfigurationController(this);
    mSystemThread = system;
    if (!system) {
        android.ddm.DdmHandleAppName.setAppName("<pre-initialized>",
                                                UserHandle.myUserId());
        RuntimeInit.setApplicationObject(mAppThread.asBinder());
        final IActivityManager mgr = ActivityManager.getService();
        try {
            mgr.attachApplication(mAppThread, startSeq);
        } catch (RemoteException ex) {
            throw ex.rethrowFromSystemServer();
        }
        ...
    } else {
        ...
    }
    ...
}
```

`core/java/android/app/ActivityThread.java`:8274-8333。

sCurrentActivityThread = this：把本实例存入静态字段，currentActivityThread() 此后全局可取。RuntimeInit.setApplicationObject(mAppThread.asBinder())：把 ApplicationThread 的 binder 设为进程级应用对象，崩溃对话框等系统设施据此找到本进程。mgr.attachApplication(mAppThread, startSeq)：跨进程调用 AMS，交付 ApplicationThread binder 与进程序列号。AMS 收到后知道这个进程活了，随后通过 ApplicationThread 回调 bindApplication，把应用信息、配置、provider 列表等下发。startSeq 用于防止迟到的 attach 响应污染已被复用的 ProcessRecord。

注意此时还没有任何 Context 被创建。attach 只是注册身份，Context 的创建要等 AMS 的 bindApplication 回调。

## 1.3 系统进程分支：systemMain

system_server 走另一条入口：

```java
public static ActivityThread systemMain() {
    ThreadedRenderer.initForSystemProcess();
    ActivityThread thread = new ActivityThread();
    thread.attach(true, 0);
    return thread;
}
```

`core/java/android/app/ActivityThread.java`:8360-8365。

attach(true, 0) 进入系统分支：

```java
} else {
    // Don't set application object here -- if the system crashes,
    // we can't display an alert, we just want to die die die.
    android.ddm.DdmHandleAppName.setAppName("system_process",
            UserHandle.myUserId());
    try {
        mInstrumentation = new Instrumentation();
        mInstrumentation.basicInit(this);
        ContextImpl context = ContextImpl.createAppContext(
                this, getSystemContext().mPackageInfo);
        mInitialApplication = context.mPackageInfo.makeApplicationInner(true, null);
        mInitialApplication.onCreate();
    } catch (Exception e) {
        throw new RuntimeException(
                "Unable to instantiate Application():" + e.toString(), e);
    }
}
```

`core/java/android/app/ActivityThread.java`:8317-8333。

系统进程不经过 AMS 回调（它自己就是 AMS 的宿主），所以直接在 attach 里造 Context：先 getSystemContext() 拿系统上下文（见 4.1 节），取它的 mPackageInfo，调 createAppContext 造应用上下文，再 makeApplicationInner(true, null) 强制用默认 Application 类造实例，最后直接调 onCreate。注释说明为什么不设 application object：系统进程崩溃时无法弹对话框，只想直接死掉。

getSystemContext 本身是懒创建：

```java
public ContextImpl getSystemContext() {
    synchronized (this) {
        if (mSystemContext == null) {
            mSystemContext = ContextImpl.createSystemContext(this);
        }
        return mSystemContext;
    }
}
```

`core/java/android/app/ActivityThread.java`:3072-3079。

锁内判空，首次调用才 createSystemContext，此后复用。系统上下文全进程一份。

# 2. AMS 回调：bindApplication 到 handleBindApplication

## 2.1 ApplicationThread.bindApplication

AMS 通过 ApplicationThread（IApplicationThread 的 binder 实现）回调应用进程：

```java
public final void bindApplication(String processName, ApplicationInfo appInfo,
        String sdkSandboxClientAppVolumeUuid, String sdkSandboxClientAppPackage,
        ProviderInfoList providerList, ComponentName instrumentationName,
        ProfilerInfo profilerInfo, Bundle instrumentationArgs,
        ...
        CompatibilityInfo compatInfo, Map services, Bundle coreSettings,
        ...) {
    if (services != null) {
        ...
        // Setup the service cache in the ServiceManager
        ServiceManager.initServiceCache(services);
    }

    setCoreSettings(coreSettings);

    AppBindData data = new AppBindData();
    data.processName = processName;
    data.appInfo = appInfo;
    ...
    data.providers = providerList.getList();
    ...
    data.config = config;
    data.compatInfo = compatInfo;
    ...
}
```

`core/java/android/app/ActivityThread.java`:1254-1313。

这个方法在 binder 线程执行，做两件事：ServiceManager.initServiceCache(services) 把 AMS 下发的系统服务 binder 缓存装入 ServiceManager，此后本进程取系统服务不必每次跨进程查询；把全部参数打包成 AppBindData，发消息到主线程。参数清单就是 Context 创建所需的全部原料：ApplicationInfo（包名、uid、数据目录、targetSdk）、Configuration（屏幕密度、语言、屏幕尺寸）、ProviderInfo 列表（本进程要安装的 ContentProvider）、Instrumentation 信息、兼容性信息。

## 2.2 主线程消息落地

H（ActivityThread 的内部 Handler）收到 BIND_APPLICATION 消息：

```java
case BIND_APPLICATION:
    Trace.traceBegin(Trace.TRACE_TAG_ACTIVITY_MANAGER, "bindApplication");
    AppBindData data = (AppBindData)msg.obj;
    handleBindApplication(data);
    Trace.traceEnd(Trace.TRACE_TAG_ACTIVITY_MANAGER);
    break;
```

`core/java/android/app/ActivityThread.java`:2395-2400。

取出 AppBindData，调 handleBindApplication。从此处开始，一切都在主线程执行。

## 2.3 handleBindApplication 的装配序

handleBindApplication 是应用进程初始化的总编排，全长约 350 行。与 Context 创建直接相关的主干按顺序如下。

第一步，设置进程级配置：

```java
mBoundApplication = data;
mConfigurationController.setConfiguration(data.config);
mConfigurationController.setCompatConfiguration(data.config);
mConfiguration = mConfigurationController.getConfiguration();
```

`core/java/android/app/ActivityThread.java`:7146-7149。

把 AMS 下发的 Configuration 存入配置控制器。这份配置决定后续 Resources 的密度、语言、屏幕尺寸。

第二步，把配置应用到资源系统：

```java
synchronized (mResourcesManager) {
    ...
    mResourcesManager.applyConfigurationToResources(data.config, data.compatInfo);
    mCurDefaultDisplayDpi = data.config.densityDpi;

    // This calls mResourcesManager so keep it within the synchronized block.
    mConfigurationController.applyCompatConfiguration();
}
```

`core/java/android/app/ActivityThread.java`:7219-7230。

ResourcesManager 是全局单例，applyConfigurationToResources 把新配置刷进所有已存在的 Resources 对象。此时还没有任何应用 Resources，但系统 Resources（Resources.getSystem()）已存在，需要更新。

第三步，取本包的 LoadedApk：

```java
final boolean isSdkSandbox = data.sdkSandboxClientAppPackage != null;
data.info = getPackageInfoNoCheck(data.appInfo, data.compatInfo, isSdkSandbox);
```

`core/java/android/app/ActivityThread.java`:7232-7233。

getPackageInfoNoCheck 跳过安全校验（AMS 已校验过），按包名查缓存或新建 LoadedApk（见第 3 节）。data.info 此后就是本包的 LoadedApk。

第四步，创建应用上下文：

```java
final ContextImpl appContext = ContextImpl.createAppContext(this, data.info);
mConfigurationController.updateLocaleListFromAppContext(appContext);
```

`core/java/android/app/ActivityThread.java`:7327-7328。

这是应用进程里第一个应用级 ContextImpl。注意它此时还没有 Application 包装者，mOuterContext 指向自己。随后用它初始化 HTTP 代理、图形支持、网络安全配置等进程级设施。

第五步，准备 Instrumentation：

```java
// Continue loading instrumentation.
if (ii != null) {
    initInstrumentation(ii, data, appContext);
} else {
    mInstrumentation = new Instrumentation();
    mInstrumentation.basicInit(this);
}
```

`core/java/android/app/ActivityThread.java`:7372-7378。

无插桩时直接 new Instrumentation 并 basicInit。Instrumentation 是组件创建的钩子层，Application 与 Activity 的实例化都经它（见 03 篇）。

第六步，创建 Application：

```java
Application app;
final StrictMode.ThreadPolicy savedPolicy = StrictMode.allowThreadDiskWrites();
final StrictMode.ThreadPolicy writesAllowedPolicy = StrictMode.getThreadPolicy();
try {
    // If the app is being launched for full backup or restore, bring it up in
    // a restricted environment with the base application class.
    app = data.info.makeApplicationInner(data.restrictedBackupMode, null);
    ...
    mInitialApplication = app;
    ...
    // don't bring up providers in restricted mode; they may depend on the
    // app's custom Application class
    if (!data.restrictedBackupMode) {
        if (!ArrayUtils.isEmpty(data.providers)) {
            installContentProviders(app, data.providers);
        }
    }
    ...
    try {
        mInstrumentation.callApplicationOnCreate(app);
    } catch (Exception e) {
        if (!mInstrumentation.onException(app, e)) {
            throw new RuntimeException(
              "Unable to create application " + app.getClass().getName()
              + ": " + e.toString(), e);
        }
    }
} finally {
    ...
}
```

`core/java/android/app/ActivityThread.java`:7391-7454。

上述装配顺序明确了初始化时序：`ContentProvider.onCreate()` 先于 `Application.onCreate()` 执行。makeApplicationInner 造 Application 实例并调 attachBaseContext（见 02 篇），但不调 onCreate（第二参数传 null）。接着 installContentProviders 安装并回调所有 Provider 的 onCreate。最后 callApplicationOnCreate 才调 Application.onCreate。所以时序是：Application.attachBaseContext → ContentProvider.onCreate → Application.onCreate。

StrictMode.allowThreadDiskWrites 临时放开主线程磁盘写限制：Application 与 Provider 初始化可能写磁盘（SharedPreferences、数据库），框架允许这段窗口内的磁盘操作，结束后恢复策略。

# 3. LoadedApk：包级信息的唯一持有者

## 3.1 两个构造器

LoadedApk 有两个构造器，分别服务应用包与系统包。应用包构造器：

```java
public LoadedApk(ActivityThread activityThread, ApplicationInfo aInfo,
        CompatibilityInfo compatInfo, ClassLoader baseLoader,
        boolean securityViolation, boolean includeCode, boolean registerPackage) {

    mActivityThread = activityThread;
    setApplicationInfo(aInfo);
    mPackageName = aInfo.packageName;
    mBaseClassLoader = baseLoader;
    mSecurityViolation = securityViolation;
    mIncludeCode = includeCode;
    mRegisterPackage = registerPackage;
    mDisplayAdjustments.setCompatibilityInfo(compatInfo);
    mAppComponentFactory = createAppFactory(mApplicationInfo, mBaseClassLoader);
}
```

`core/java/android/app/LoadedApk.java`:209-222。

setApplicationInfo(aInfo)：存入 ApplicationInfo 并派生各路径字段（APK 路径、资源目录、数据目录、native 库目录）。mPackageName：包名，final 语义，构造即定。mIncludeCode：是否包含代码，资源-only 的包（如纯资源 overlay）为 false。mAppComponentFactory：应用组件工厂，清单声明了 appComponentFactory 属性时反射创建，否则用默认工厂。四大组件的实例化都经这个工厂分派。

系统包构造器（包级私有，只供 createSystemContext 用）：

```java
LoadedApk(ActivityThread activityThread) {
    mActivityThread = activityThread;
    mApplicationInfo = new ApplicationInfo();
    mApplicationInfo.packageName = "android";
    mPackageName = "android";
    mAppDir = null;
    mResDir = null;
    ...
    mDataDir = null;
    mDataDirFile = null;
    ...
    mResources = Resources.getSystem();
    mDefaultClassLoader = ClassLoader.getSystemClassLoader();
    mAppComponentFactory = createAppFactory(mApplicationInfo, mDefaultClassLoader);
    mClassLoader = mAppComponentFactory.instantiateClassLoader(mDefaultClassLoader,
            new ApplicationInfo(mApplicationInfo));
}
```

`core/java/android/app/LoadedApk.java`:261-287。

包名占位 android，各路径全 null：系统包没有真实 APK 路径，资源用 Resources.getSystem()（系统共享资源，每个进程都加载），类加载器用系统类加载器。这是一个轻量占位对象，待 `system_server` 启动后调 installSystemApplicationInfo 换上真实信息：

```java
void installSystemApplicationInfo(ApplicationInfo info, ClassLoader classLoader) {
    assert info.packageName.equals("android");
    mApplicationInfo = info;
    mDefaultClassLoader = classLoader;
    mAppComponentFactory = createAppFactory(info, mDefaultClassLoader);
    mClassLoader = mAppComponentFactory.instantiateClassLoader(mDefaultClassLoader,
            new ApplicationInfo(mApplicationInfo));
}
```

`core/java/android/app/LoadedApk.java`:295-302。

## 3.2 进程级缓存：getPackageInfo

LoadedApk 不是每次需要都新建，ActivityThread 按包名缓存：

```java
private LoadedApk getPackageInfo(ApplicationInfo aInfo, CompatibilityInfo compatInfo,
        ClassLoader baseLoader, boolean securityViolation, boolean includeCode,
        boolean registerPackage, boolean isSdkSandbox) {
    final boolean differentUser = (UserHandle.myUserId() != UserHandle.getUserId(aInfo.uid));
    synchronized (mResourcesManager) {
        WeakReference<LoadedApk> ref;
        if (differentUser || isSdkSandbox) {
            // Caching not supported across users and for sdk sandboxes
            ref = null;
        } else if (includeCode) {
            ref = mPackages.get(aInfo.packageName);
        } else {
            ref = mResourcePackages.get(aInfo.packageName);
        }

        LoadedApk packageInfo = ref != null ? ref.get() : null;

        if (packageInfo != null) {
            if (!isLoadedApkResourceDirsUpToDate(packageInfo, aInfo)) {
                ...
                packageInfo.updateApplicationInfo(aInfo, oldPaths);
            }
            return packageInfo;
        }
        ...
        packageInfo =
                new LoadedApk(this, aInfo, compatInfo, baseLoader,
                        securityViolation, includeCode
                        && (aInfo.flags & ApplicationInfo.FLAG_HAS_CODE) != 0, registerPackage);

        if (mSystemThread && "android".equals(aInfo.packageName)) {
            packageInfo.installSystemApplicationInfo(aInfo,
                    getSystemContext().mPackageInfo.getClassLoader());
        }

        if (differentUser || isSdkSandbox) {
            // Caching not supported across users and for sdk sandboxes
        } else if (includeCode) {
            mPackages.put(aInfo.packageName,
                    new WeakReference<LoadedApk>(packageInfo));
        } else {
            mResourcePackages.put(aInfo.packageName,
                    new WeakReference<LoadedApk>(packageInfo));
        }

        return packageInfo;
    }
}
```

`core/java/android/app/ActivityThread.java`:2924-2989。

双缓存映射分流：includeCode 为 true 查 mPackages（含代码的包），false 查 mResourcePackages（纯资源包）。弱引用缓存：LoadedApk 无强引用时可被 GC，避免长期持有不再使用的包信息。跨用户与 SDK 沙箱不缓存：不同用户的同一包有不同的数据目录与 uid，必须各建各的。命中后校验资源目录时效：overlay 目录或 overlay 路径变化时调 updateApplicationInfo 更新，保证资源不陈旧。未命中则 new LoadedApk 并入账。

这个缓存机制解释了一个事实：同一进程内，同一包的所有组件共享同一个 LoadedApk 实例。Application、Activity、Service 的 ContextImpl 里的 mPackageInfo 指向同一个对象。包级信息（ClassLoader、Resources、Application）因此全进程一致。

## 3.3 LoadedApk.getResources

LoadedApk 的资源懒创建：

```java
public Resources getResources() {
    if (mResources == null) {
        final String[] splitPaths;
        try {
            splitPaths = getSplitPaths(null);
        } catch (NameNotFoundException e) {
            // This should never fail.
            throw new AssertionError("null split not found");
        }

        if (Process.myUid() == mApplicationInfo.uid) {
            ResourcesManager.getInstance().initializeApplicationPaths(mResDir, splitPaths);
        }

        mResources = ResourcesManager.getInstance().getResources(null, mResDir,
                splitPaths, mLegacyOverlayDirs, mOverlayPaths,
                mApplicationInfo.sharedLibraryFiles, null, null, getCompatibilityInfo(),
                getClassLoader(), null);
    }
    return mResources;
}
```

`core/java/android/app/LoadedApk.java`:1522-1542。

首次调用才向 ResourcesManager 请求 Resources，参数包括主 APK 资源目录、split 路径、overlay 目录、共享库文件、兼容性信息、类加载器。第一个参数 null 是 activityToken：应用级资源不绑任何窗口令牌。ResourcesManager 内部按这些参数做缓存键，相同参数组合返回同一 ResourcesImpl（见 06 篇）。initializeApplicationPaths 把资源路径注册到 ResourcesManager，供后续按路径查找。

# 4. ContextImpl 的四个静态工厂

ContextImpl 的构造器是 private，外部只能通过四个静态工厂创建。四个工厂对应四种上下文身份。

## 4.1 createSystemContext：系统上下文

```java
static ContextImpl createSystemContext(ActivityThread mainThread) {
    LoadedApk packageInfo = new LoadedApk(mainThread);
    ContextImpl context = new ContextImpl(null, mainThread, packageInfo,
            ContextParams.EMPTY, null, null, null, null, null, 0, null, null);
    context.setResources(packageInfo.getResources());
    context.mResources.updateConfiguration(context.mResourcesManager.getConfiguration(),
            context.mResourcesManager.getDisplayMetrics());
    context.mContextType = CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI;
    return context;
}
```

`core/java/android/app/ContextImpl.java`:3490-3499。

new LoadedApk(mainThread)：调用系统包无路径构造器（3.1 节），包名 android，资源取 Resources.getSystem()。构造器第一参数 null：无容器上下文。token 为 null：系统上下文不关联窗口。user 为 null：构造器内回落 Process.myUserHandle()。flags 为 0。setResources 挂上系统资源，再 updateConfiguration 刷成当前全局配置。mContextType 定为 SYSTEM_OR_SYSTEM_UI：算 UI 上下文，可以获取 WindowManager。

系统上下文全进程一份（getSystemContext 懒创建缓存），供系统设施使用，应用代码接触不到。

## 4.2 createAppContext：应用上下文

```java
static ContextImpl createAppContext(ActivityThread mainThread, LoadedApk packageInfo) {
    return createAppContext(mainThread, packageInfo, null);
}

static ContextImpl createAppContext(ActivityThread mainThread, LoadedApk packageInfo,
        String opPackageName) {
    if (packageInfo == null) throw new IllegalArgumentException("packageInfo");
    ContextImpl context = new ContextImpl(null, mainThread, packageInfo,
        ContextParams.EMPTY, null, null, null, null, null, 0, null, opPackageName);
    context.setResources(packageInfo.getResources());
    context.mContextType = isSystemOrSystemUI(context) ? CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
            : CONTEXT_TYPE_NON_UI;
    return context;
}
```

`core/java/android/app/ContextImpl.java`:3524-3539。

与 `createSystemContext` 的关键差异在于：`LoadedApk` 由调用方传入真实应用包，资源取自 `packageInfo.getResources()`。`mContextType` 通过 `isSystemOrSystemUI` 判定：系统进程或持有 `STATUS_BAR_SERVICE` 权限时为 `CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI`，否则为 `CONTEXT_TYPE_NON_UI`。普通应用的 `Application` 上下文属于 `NON_UI`，不关联 `Display`，从中获取 `WindowManager` 会触发 StrictMode 违规报告（详见 [05 篇第 2 节](05-Context与系统服务SystemServiceRegistry.md)）。

`opPackageName` 参数允许覆写操作归因包名，用于宿主进程加载系统组件场景（详见第 5 节）。

createAppContext 的调用点：handleBindApplication（`core/java/android/app/ActivityThread.java`:7327）、LoadedApk.makeApplicationInner（`core/java/android/app/LoadedApk.java`:1627）、Service.createServiceBaseContext（`core/java/android/app/Service.java`:1045-1047）。Application 与 Service 共用这个工厂，但各造各的实例：每个 Service 有独立的 ContextImpl（见 03 篇）。

## 4.3 createActivityContext：Activity 上下文

```java
static ContextImpl createActivityContext(ActivityThread mainThread,
        LoadedApk packageInfo, ActivityInfo activityInfo, IBinder activityToken, int displayId,
        Configuration overrideConfiguration) {
    if (packageInfo == null) throw new IllegalArgumentException("packageInfo");

    String[] splitDirs = packageInfo.getSplitResDirs();
    ClassLoader classLoader = packageInfo.getClassLoader();

    if (packageInfo.getApplicationInfo().requestsIsolatedSplitLoading()) {
        Trace.traceBegin(Trace.TRACE_TAG_RESOURCES, "SplitDependencies");
        try {
            classLoader = packageInfo.getSplitClassLoader(activityInfo.splitName);
            splitDirs = packageInfo.getSplitPaths(activityInfo.splitName);
        } catch (NameNotFoundException e) {
            // Nothing above us can handle a NameNotFoundException, better crash.
            throw new RuntimeException(e);
        } finally {
            Trace.traceEnd(Trace.TRACE_TAG_RESOURCES);
        }
    }

    final String attributionTag;
    if (activityInfo.attributionTags != null && activityInfo.attributionTags.length > 0) {
        attributionTag = activityInfo.attributionTags[0];
    } else {
        attributionTag = null;
    }

    ContextImpl context = new ContextImpl(null, mainThread, packageInfo, ContextParams.EMPTY,
            attributionTag, null, activityInfo.splitName, activityToken, null, 0, classLoader,
            null);
    context.mContextType = CONTEXT_TYPE_ACTIVITY;
    context.mIsConfigurationBasedContext = true;

    // Clamp display ID to DEFAULT_DISPLAY if it is INVALID_DISPLAY.
    displayId = (displayId != Display.INVALID_DISPLAY) ? displayId : Display.DEFAULT_DISPLAY;

    final CompatibilityInfo compatInfo = (displayId == Display.DEFAULT_DISPLAY)
            ? packageInfo.getCompatibilityInfo()
            : CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO;

    final ResourcesManager resourcesManager = ResourcesManager.getInstance();

    // Create the base resources for which all configuration contexts for this Activity
    // will be rebased upon.
    context.setResources(resourcesManager.createBaseTokenResources(activityToken,
            packageInfo.getResDir(),
            splitDirs,
            packageInfo.getOverlayDirs(),
            packageInfo.getOverlayPaths(),
            packageInfo.getApplicationInfo().sharedLibraryFiles,
            displayId,
            overrideConfiguration,
            compatInfo,
            classLoader,
            packageInfo.getApplication() == null ? null
                    : packageInfo.getApplication().getResources().getLoaders()));
    context.mDisplay = resourcesManager.getAdjustedDisplay(displayId,
            context.getResources());
    return context;
}
```

`core/java/android/app/ContextImpl.java`:3543-3603。

与 `createAppContext` 的核心差异如下：

第一，activityToken 非 null：传入 Activity 的 binder 令牌，资源按令牌关联。ResourcesManager.createBaseTokenResources 以令牌为键创建基础资源，此后该 Activity 的所有配置派生上下文都基于这份资源重建（见 06 篇）。

第二，mContextType 定为 ACTIVITY：算 UI 上下文，getActivityToken 返回令牌（`core/java/android/app/ContextImpl.java`:3744-3746），系统侧据此把窗口挂到正确的任务栈。

第三，displayId 与 overrideConfiguration：Activity 可以出现在非默认屏（车机多屏场景），displayId 非法时收敛到 DEFAULT_DISPLAY。overrideConfiguration 是 ATMS 下发的覆写配置（如分屏时的窗口尺寸），资源按它校准。

第四，隔离 split 加载：requestsIsolatedSplitLoading 为 true 时，按 activityInfo.splitName 取独立的 ClassLoader 与资源路径，不同 split 的 Activity 用各自的类加载器。

第五，attributionTag：清单为 Activity 声明的归因标签，取第一个，供权限归因链使用。

第六，mDisplay：从 ResourcesManager 取按资源校准后的 Display 对象，getDisplay 返回它。

## 4.4 createSystemUiContext：系统 UI 上下文

```java
static ContextImpl createSystemUiContext(ContextImpl systemContext, int displayId) {
    final WindowTokenClient token = new WindowTokenClient();
    final ContextImpl context = systemContext.createWindowContextBase(token, displayId);
    token.attachContext(context);
    token.attachToDisplayContent(displayId);
    context.mContextType = CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI;
    context.mOwnsToken = true;

    return context;
}
```

`core/java/android/app/ContextImpl.java`:3510-3519。

SystemUI 用的上下文：自建 WindowTokenClient 令牌，经 createWindowContextBase 挂到指定 Display，令牌与上下文互相绑定，mOwnsToken 为 true 表示上下文负责在释放时解挂令牌。按 displayId 各造一份，多屏 SystemUI 各持各的。

## 4.5 四工厂对比

| 工厂 | LoadedApk | token | mContextType | 资源来源 | 调用者 |
| --- | --- | --- | --- | --- | --- |
| createSystemContext | 系统壳（android） | null | SYSTEM_OR_SYSTEM_UI | Resources.getSystem() | getSystemContext |
| createAppContext | 调用方传入 | null | NON_UI 或 SYSTEM | packageInfo.getResources() | handleBindApplication、makeApplicationInner、Service |
| createActivityContext | 调用方传入 | activityToken | ACTIVITY | createBaseTokenResources | createBaseContextForActivity |
| createSystemUiContext | 继承系统上下文 | WindowTokenClient | SYSTEM_OR_SYSTEM_UI | createWindowContextBase | getSystemUiContext |

# 5. 构造器逐字段装配

四个工厂最终都调同一个 private 构造器：

```java
private ContextImpl(@Nullable ContextImpl container, @NonNull ActivityThread mainThread,
        @NonNull LoadedApk packageInfo, @NonNull ContextParams params,
        @Nullable String attributionTag, @Nullable AttributionSource nextAttributionSource,
        @Nullable String splitName, @Nullable IBinder token, @Nullable UserHandle user,
        int flags, @Nullable ClassLoader classLoader, @Nullable String overrideOpPackageName) {
    mOuterContext = this;

    // If creator didn't specify which storage to use, use the default
    // location for application.
    if ((flags & (Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE
            | Context.CONTEXT_DEVICE_PROTECTED_STORAGE)) == 0) {
        final File dataDir = packageInfo.getDataDirFile();
        if (Objects.equals(dataDir, packageInfo.getCredentialProtectedDataDirFile())) {
            flags |= Context.CONTEXT_CREDENTIAL_PROTECTED_STORAGE;
        } else if (Objects.equals(dataDir, packageInfo.getDeviceProtectedDataDirFile())) {
            flags |= Context.CONTEXT_DEVICE_PROTECTED_STORAGE;
        }
    }

    mMainThread = mainThread;
    mToken = token;
    mFlags = flags;

    if (user == null) {
        user = Process.myUserHandle();
    }
    mUser = user;

    mPackageInfo = packageInfo;
    mSplitName = splitName;
    mClassLoader = classLoader;
    mResourcesManager = ResourcesManager.getInstance();

    String opPackageName;

    if (container != null) {
        mBasePackageName = container.mBasePackageName;
        opPackageName = container.mOpPackageName;
        setResources(container.mResources);
        mDisplay = container.mDisplay;
        mForceDisplayOverrideInResources = container.mForceDisplayOverrideInResources;
        mIsConfigurationBasedContext = container.mIsConfigurationBasedContext;
        mContextType = container.mContextType;
        mContentCaptureOptions = container.mContentCaptureOptions;
        mAutofillOptions = container.mAutofillOptions;
    } else {
        mBasePackageName = packageInfo.mPackageName;
        ApplicationInfo ainfo = packageInfo.getApplicationInfo();
        if (ainfo.uid == Process.SYSTEM_UID && ainfo.uid != Process.myUid()) {
            ...
            opPackageName = ActivityThread.currentPackageName();
        } else {
            opPackageName = mBasePackageName;
        }
    }

    mOpPackageName = overrideOpPackageName != null ? overrideOpPackageName : opPackageName;
    mParams = Objects.requireNonNull(params);
    mAttributionSource = createAttributionSource(attributionTag, nextAttributionSource,
            params.getRenouncedPermissions());
    mContentResolver = new ApplicationContentResolver(this, mainThread);
}
```

`core/java/android/app/ContextImpl.java`:3606-3670。

- **`mOuterContext` 双向引用**（`core/java/android/app/ContextImpl.java`:291-292、`:3611`、`:3730-3738`）：构造期默认初始化为 `this`；在组件装配阶段由框架调用 `setOuterContext()` 指向外层包装组件（`LoadedApk.makeApplicationInner` `:1633`、`ActivityThread.performLaunchActivity` `:4014`、`ActivityThread.handleCreateService` `:4991`）。`ContextImpl` 向上发起跨进程调用时（如 `execStartActivity` 传参 `getOuterContext()`，`:1278-1280`），依赖该反向引用传递真实的组件身份。同时，该双向强引用也是 `ContextImpl` 泄漏导致外层 `Activity` 及其视图层级无法回收的直接路径（详见 [09 篇](09-Context内存泄漏本质与框架审计机制.md)）。
- **双包名归因（`mBasePackageName` 与 `mOpPackageName`）**（`core/java/android/app/ContextImpl.java`:264-267、`:3652-3663`）：`mBasePackageName` 表示 `Context` 所属包名（`getPackageName()` 返回值）；`mOpPackageName` 用于 AppOps 权限操作归因。当系统组件（`ainfo.uid == Process.SYSTEM_UID`）被加载进非系统应用进程（`ainfo.uid != Process.myUid()`，如系统共享库）时，若 `opPackageName` 仍上报 `android`，AppOps 的 `(package, uid)` 一致性校验将失败，因此构造器将其修正为宿主进程包名 `ActivityThread.currentPackageName()`。
- **存储标志推断**：`flags` 未显式指定存储类型时，对比 `packageInfo` 的数据目录与凭证保护目录、设备保护目录，匹配后自动补齐对应标志（详见 [07 篇](07-Context与存储.md)）。
- **`user` 回退与 `container` 继承**：`user` 为 `null` 时回退至 `Process.myUserHandle()`。派生上下文（`createConfigurationContext`、`createDisplayContext` 等）传入非空 `container`，继承包名、资源、`Display` 与上下文类型后再覆写目标字段。
- **懒初始化边界**：构造器创建独立的 `ApplicationContentResolver`（底层 Provider 句柄共享于 `ActivityThread`）；主题、`PackageManager`、私有目录及 `mServiceCache` 均延迟至首次访问时初始化。

# 6. Activity 上下文的创建链

把第 4、5 节的工厂放回 Activity 启动流程，看完整调用链。

## 6.1 performLaunchActivity

```java
private Activity performLaunchActivity(ActivityClientRecord r, Intent customIntent) {
    ActivityInfo aInfo = r.activityInfo;
    if (r.packageInfo == null) {
        r.packageInfo = getPackageInfo(aInfo.applicationInfo, r.compatInfo,
                Context.CONTEXT_INCLUDE_CODE);
    }
    ...
    ContextImpl appContext = createBaseContextForActivity(r);
    Activity activity = null;
    try {
        java.lang.ClassLoader cl = appContext.getClassLoader();
        activity = mInstrumentation.newActivity(
                cl, component.getClassName(), r.intent);
        ...
    } catch (Exception e) {
        ...
    }

    try {
        Application app = r.packageInfo.makeApplicationInner(false, mInstrumentation);
        ...
        if (activity != null) {
            ...
            appContext.setOuterContext(activity);
            activity.attach(appContext, this, getInstrumentation(), r.token,
                    r.ident, app, r.intent, r.activityInfo, title, r.parent,
                    r.embeddedID, r.lastNonConfigurationInstances, config,
                    r.referrer, r.voiceInteractor, window, r.activityConfigCallback,
                    r.assistToken, r.shareableActivityToken);
            ...
            int theme = r.activityInfo.getThemeResource();
            if (theme != 0) {
                activity.setTheme(theme);
            }
            ...
            mInstrumentation.callActivityOnCreate(activity, r.state);
            ...
        }
        ...
    }
    ...
    return activity;
}
```

`core/java/android/app/ActivityThread.java`:3933-4072。

先取 LoadedApk（缓存命中或新建）。createBaseContextForActivity 造 Activity 专属 ContextImpl。mInstrumentation.newActivity 反射构造 Activity 实例（此时 Activity 的 mBase 还是 null）。makeApplicationInner 确保 Application 已创建（首个 Activity 启动时连带创建 Application，已存在则复用，这是 Application.onCreate 先于任何 Activity.onCreate 的保证点）。appContext.setOuterContext(activity)：把 ContextImpl 的反向引用指向 Activity。activity.attach：把 ContextImpl 挂为 Activity 的 mBase，同时装配 Window、令牌、Application 引用等（见 03 篇）。setTheme：按清单声明的主题资源设置主题。callActivityOnCreate：回调 Activity.onCreate。

## 6.2 createBaseContextForActivity

```java
private ContextImpl createBaseContextForActivity(ActivityClientRecord r) {
    final int displayId = ActivityClient.getInstance().getDisplayId(r.token);
    ContextImpl appContext = ContextImpl.createActivityContext(
            this, r.packageInfo, r.activityInfo, r.token, displayId, r.overrideConfig);

    final DisplayManagerGlobal dm = DisplayManagerGlobal.getInstance();
    // For debugging purposes, if the activity's package name contains the value of
    // the "debug.use-second-display" system property as a substring, then show
    // its content on a secondary display if there is one.
    String pkgName = SystemProperties.get("debug.second-display.pkg");
    if (pkgName != null && !pkgName.isEmpty()
            && r.packageInfo.mPackageName.contains(pkgName)) {
        for (int id : dm.getDisplayIds()) {
            if (id != DEFAULT_DISPLAY) {
                Display display =
                        dm.getCompatibleDisplay(id, appContext.getResources());
                appContext = (ContextImpl) appContext.createDisplayContext(display);
                break;
            }
        }
    }
    return appContext;
}
```

`core/java/android/app/ActivityThread.java`:4154-4176。

ActivityClient.getInstance().getDisplayId(r.token)：向 ATMS 查询该 Activity 令牌关联的 displayId。createActivityContext：按令牌、displayId、覆写配置造 ContextImpl（4.3 节）。调试分支：系统属性 debug.second-display.pkg 匹配包名时，把 Activity 放到副屏，用 createDisplayContext 派生。正常流程不走这个分支。

# 7. 创建时序总览

把全篇收拢为一张时序表，从进程 fork 到 Activity.onCreate：

| 步骤 | 执行者 | 产物 | 源码位置 |
| --- | --- | --- | --- |
| 1 | Zygote fork 后执行 main | 主线程 Looper | ActivityThread.java:8616 |
| 2 | attach(false) | 向 AMS 注册 ApplicationThread | ActivityThread.java:8285 |
| 3 | AMS 回调 bindApplication | AppBindData 打包发消息 | ActivityThread.java:1254 |
| 4 | H.BIND_APPLICATION | handleBindApplication 主线程执行 | ActivityThread.java:2395-2398 |
| 5 | handleBindApplication | 配置刷入 ResourcesManager | ActivityThread.java:7225 |
| 6 | getPackageInfoNoCheck | 本包 LoadedApk（缓存或新建） | ActivityThread.java:7233 |
| 7 | createAppContext | 第一个应用级 ContextImpl | ActivityThread.java:7327 |
| 8 | makeApplicationInner | Application 实例 + attachBaseContext | LoadedApk.java:1627-1633 |
| 9 | installContentProviders | 全部 Provider.onCreate | ActivityThread.java:7421 |
| 10 | callApplicationOnCreate | Application.onCreate | ActivityThread.java:7439 |
| 11 | performLaunchActivity | createBaseContextForActivity 造 Activity ContextImpl | ActivityThread.java:3952 |
| 12 | setOuterContext + attach | Activity.mBase 指向 ContextImpl | ActivityThread.java:4014-4019 |
| 13 | callActivityOnCreate | Activity.onCreate | ActivityThread.java:4046 |

两个关键保证从时序读出。第一，Application.attachBaseContext（步骤 8）先于 ContentProvider.onCreate（步骤 9）先于 Application.onCreate（步骤 10）。第二，Application.onCreate（步骤 10）先于任何 Activity.onCreate（步骤 13），因为步骤 10 在 handleBindApplication 里完成，而步骤 11~13 是后续独立的 launchActivity 消息。

```mermaid
sequenceDiagram
    participant AT as "ActivityThread"
    participant LA as "LoadedApk"
    participant CI as "ContextImpl"
    participant App as "Application / Activity"

    AT->>LA: "handleBindApplication → getPackageInfoNoCheck"
    AT->>CI: "createAppContext() 造应用 ContextImpl"
    AT->>LA: "makeApplicationInner()"
    LA->>CI: "createAppContext() + newApplication() + attachBaseContext()"
    AT->>AT: "installContentProviders() (先于 Application.onCreate)"
    AT->>App: "callApplicationOnCreate()"
    Note over AT,App: "后续启动页面: performLaunchActivity"
    AT->>CI: "createBaseContextForActivity() + setOuterContext()"
    AT->>App: "activity.attach() → callActivityOnCreate()"
```

# 8. 本篇小结

Context 的创建是一条从进程入口到组件装配的流水线：main 建 Looper 并 attach 注册身份，AMS 回调 bindApplication 下发原料，handleBindApplication 按序装配配置、LoadedApk、应用上下文、Instrumentation、Application、Provider，最后回调 Application.onCreate。LoadedApk 是包级信息唯一持有者，按包名弱引用缓存，同进程同包共享。ContextImpl 四个静态工厂对应四种身份：系统、应用、Activity、系统 UI，差异在 LoadedApk 来源、令牌有无、上下文类型、资源创建方式。构造器一次性装配全部 final 字段，缓存类字段懒初始化。Activity 上下文经 createBaseContextForActivity 按令牌与 displayId 创建，setOuterContext 与 attach 完成双向绑定后，组件代码才开始执行。

---

[返回总目录](README.md) | [下一篇：02 ApplicationContext 与 Application 生命周期 →](02-ApplicationContext与Application生命周期.md)