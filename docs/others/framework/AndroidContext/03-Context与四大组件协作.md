# Context 与四大组件协作

## 1.1 组件 Context 继承树与设计边界

```text
Context（abstract，core/java/android/content/Context.java:120）
├── ContextImpl（package-private，core/java/android/app/ContextImpl.java:223）
└── ContextWrapper（core/java/android/content/ContextWrapper.java:71）
    ├── Application（core/java/android/app/Application.java:57）
    ├── Service（core/java/android/app/Service.java:315）
    ├── ContextThemeWrapper（core/java/android/view/ContextThemeWrapper.java:40）
    │   └── Activity（core/java/android/app/Activity.java:752）
    └── ReceiverRestrictedContext（core/java/android/app/ContextImpl.java:125，package-private）
```

- **`Activity` 经 `ContextThemeWrapper` 间接继承**：`Activity` 需要独立的界面主题配置。`ContextThemeWrapper` 覆写了 `getResources()`、`getTheme()`、`setTheme()` 与 `getSystemService()`，实现主题与 `LayoutInflater` 的上下文隔离（见 [06 篇](06-Context与资源系统.md)）。`Application` 与 `Service` 无独立主题需求，直接继承 `ContextWrapper`。
- **`BroadcastReceiver` 与 `ContentProvider` 不继承 `Context`**：`BroadcastReceiver`（`core/java/android/content/BroadcastReceiver.java`:52）是一次性事件回调对象，`ContentProvider`（`core/java/android/content/ContentProvider.java`:123）是由系统托管的数据访问端点。两者以参数传入或 `attachInfo()` 注入方式持有 `Context`，避免暴露不应具备的生命周期与组件绑定能力（如 `ReceiverRestrictedContext` 显式禁止 `bindService` 与 `registerReceiver`）。

## 1.2 四组件 Context 形态对比

| 组件 | 继承关系 | 底层 ContextImpl | 上下文类型 | 窗口令牌 |
| --- | --- | --- | --- | --- |
| `Activity` | 继承 `ContextThemeWrapper` | 专属 `ContextImpl` | `CONTEXT_TYPE_ACTIVITY` | `activityToken` |
| `Service` | 继承 `ContextWrapper` | 专属 `ContextImpl` | `CONTEXT_TYPE_NON_UI` | `null` |
| `BroadcastReceiver` | 非 `Context`（`onReceive` 传参） | `ReceiverRestrictedContext` 包装 `Application` 的 `ContextImpl` | `CONTEXT_TYPE_NON_UI` | `null` |
| `ContentProvider` | 非 `Context`（`getContext()` 获取） | `attachInfo` 注入的 `Context`（通常为 `Application`） | `CONTEXT_TYPE_NON_UI` | `null` |

`Activity` 与 `Service` 各自持有独立 `ContextImpl`；`BroadcastReceiver` 复用 `Application` 的 `ContextImpl` 并由 `ReceiverRestrictedContext` 施加能力限制。仅 `Activity` 上下文持有 `activityToken` 且类型为 `CONTEXT_TYPE_ACTIVITY`，支持不带 `FLAG_ACTIVITY_NEW_TASK` 启动目标 `Activity`（见第 2 节）。

# 2. Activity：带令牌的 UI 上下文

## 2.1 创建链回顾

Activity 的 Context 创建链在 01 篇第 6 节已完整分析：performLaunchActivity → createBaseContextForActivity → ContextImpl.createActivityContext。这里只重述结论：Activity 的 ContextImpl 带 activityToken、类型为 ACTIVITY、资源按令牌与 displayId 创建、mDisplay 非 null。

## 2.2 Activity.attach 实现机制

ContextImpl 造好后，performLaunchActivity 调 activity.attach 完成装配：

```java
final void attach(Context context, ActivityThread aThread,
        Instrumentation instr, IBinder token, int ident,
        Application application, Intent intent, ActivityInfo info,
        CharSequence title, Activity parent, String id,
        NonConfigurationInstances lastNonConfigurationInstances,
        Configuration config, String referrer, IVoiceInteractor voiceInteractor,
        Window window, ActivityConfigCallback activityConfigCallback, IBinder assistToken,
        IBinder shareableActivityToken) {
    attachBaseContext(context);

    mFragments.attachHost(null /*parent*/);

    mWindow = new PhoneWindow(this, window, activityConfigCallback);
    mWindow.setWindowControllerCallback(mWindowControllerCallback);
    mWindow.setCallback(this);
    mWindow.setOnWindowDismissedCallback(this);
    mWindow.getLayoutInflater().setPrivateFactory(this);
    if (info.softInputMode != WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED) {
        mWindow.setSoftInputMode(info.softInputMode);
    }
    if (info.uiOptions != 0) {
        mWindow.setUiOptions(info.uiOptions);
    }
    mUiThread = Thread.currentThread();

    mMainThread = aThread;
    mInstrumentation = instr;
    mToken = token;
    mAssistToken = assistToken;
    mShareableActivityToken = shareableActivityToken;
    mIdent = ident;
    mApplication = application;
    mIntent = intent;
    mReferrer = referrer;
    mComponent = intent.getComponent();
    mActivityInfo = info;
    mTitle = title;
    mParent = parent;
    mEmbeddedID = id;
    mLastNonConfigurationInstances = lastNonConfigurationInstances;
    ...
    mWindow.setWindowManager(
            (WindowManager)context.getSystemService(Context.WINDOW_SERVICE),
            mToken, mComponent.flattenToString(),
            (info.flags & ActivityInfo.FLAG_HARDWARE_ACCELERATED) != 0);
    if (mParent != null) {
        mWindow.setContainer(mParent.getWindow());
    }
    mWindowManager = mWindow.getWindowManager();
    mCurrentConfig = config;
    ...
}
```

`core/java/android/app/Activity.java`:8863-8931。

attachBaseContext(context)：把 ContextImpl 挂为 mBase。Activity 继承 ContextThemeWrapper，attachBaseContext 经 ContextThemeWrapper 透传到 ContextWrapper（`core/java/android/view/ContextThemeWrapper.java`:101-103），最终执行 ContextWrapper.attachBaseContext 的一次性绑定。此后 Activity 的一切 Context 方法沿 mBase 委托到 ContextImpl。

mWindow = new PhoneWindow(this, ...)：创建窗口，第一参数 this 把 Activity 自身作为 Context 传给 PhoneWindow。窗口从此持有 Activity 引用，inflate 布局、解析主题都经它。setCallback(this)：Activity 作为窗口回调，接收按键、触摸、菜单等事件。getLayoutInflater().setPrivateFactory(this)：Activity 作为布局填充器的私有工厂，拦截 Fragment 等标签的创建。

mToken = token：存入 ActivityRecord 的 binder 令牌。这个令牌是 Activity 对系统侧的唯一凭据，后续 finish、startActivityForResult、窗口添加都依据该令牌与 AMS 维护状态一致性。mApplication = application：存入 Application 引用，getApplication() 返回它。

`mWindow.setWindowManager(...)` 从 `context.getSystemService(WINDOW_SERVICE)` 获取 `WindowManager` 并绑定 `mToken` 与组件名，后续 `setContentView` 触发的 `addView` 经该 `WindowManager` 进入 WMS。该调用方 `context` 为 `CONTEXT_TYPE_ACTIVITY`，`isUiContext()` 返回 `true`，不触发 StrictMode 违规报告（详见 [05 篇第 2 节](05-Context与系统服务SystemServiceRegistry.md)）。

## 2.3 Activity.startActivity：为什么不需要 NEW_TASK

Activity 覆写了 startActivity，与 ContextImpl 的版本行为不同。Activity 的委托链：

```java
public void startActivity(Intent intent) {
    this.startActivity(intent, null);
}
```

`core/java/android/app/Activity.java`:6379-6381。

```java
public void startActivity(Intent intent, @Nullable Bundle options) {
    getAutofillClientController().onStartActivity(intent, mIntent);
    if (options != null) {
        startActivityForResult(intent, -1, options);
    } else {
        // Note we want to go through this call for compatibility with
        // applications that may have overridden the method.
        startActivityForResult(intent, -1);
    }
}
```

`core/java/android/app/Activity.java`:6408-6417。

最终到 startActivityForResult：

```java
public void startActivityForResult(@RequiresPermission Intent intent, int requestCode,
        @Nullable Bundle options) {
    if (mParent == null) {
        options = transferSpringboardActivityOptions(options);
        Instrumentation.ActivityResult ar =
            mInstrumentation.execStartActivity(
                this, mMainThread.getApplicationThread(), mToken, this,
                intent, requestCode, options);
        ...
    } else {
        ...
    }
}
```

`core/java/android/app/Activity.java`:5929-5968。

关键在 execStartActivity 的参数：this（Activity 自身）、mToken（Activity 令牌）、this（作为 resultTo）。系统侧收到令牌，知道启动者是谁，新 Activity 默认挂入调用者的任务栈。

对比 ContextImpl.startActivity：

```java
public void startActivity(Intent intent, Bundle options) {
    warnIfCallingFromSystemProcess();

    // Calling start activity from outside an activity without FLAG_ACTIVITY_NEW_TASK is
    // generally not allowed, except if the caller specifies the task id the activity should
    // be launched in. A bug was existed between N and O-MR1 which allowed this to work. We
    // maintain this for backwards compatibility.
    final int targetSdkVersion = getApplicationInfo().targetSdkVersion;

    if ((intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) == 0
            && (targetSdkVersion < Build.VERSION_CODES.N
                    || targetSdkVersion >= Build.VERSION_CODES.P)
            && (options == null
                    || ActivityOptions.fromBundle(options).getLaunchTaskId() == -1)) {
        throw new AndroidRuntimeException(
                "Calling startActivity() from outside of an Activity "
                        + " context requires the FLAG_ACTIVITY_NEW_TASK flag."
                        + " Is this really what you want?");
    }
    mMainThread.getInstrumentation().execStartActivity(
            getOuterContext(), mMainThread.getApplicationThread(), null,
            (Activity) null, intent, -1, options);
}
```

`core/java/android/app/ContextImpl.java`:1259-1281。

差异有三。第一，ContextImpl 版强制检查 FLAG_ACTIVITY_NEW_TASK：无此标志且未指定 launchTaskId 时抛 AndroidRuntimeException。Activity 版无此检查。第二，ContextImpl 版 execStartActivity 的 token 参数传 null、resultTo 传 null：系统侧不知道调用者挂在哪个任务栈，必须靠 NEW_TASK 标志新建任务。Activity 版传 mToken 与 this：系统侧有令牌可查任务栈。第三，豁免窗口：targetSdk 在 N 到 O-MR1 之间（含 N 不含 P）曾有一个 bug 允许无 NEW_TASK 启动，框架为兼容保留了这个窗口。

Activity.startActivity 的 javadoc 直接说明了原因：

```java
/**
 * Launch a new activity.  You will not receive any information about when
 * the activity exits.  This implementation overrides the base version,
 * providing information about
 * the activity performing the launch.  Because of this additional
 * information, the {@link Intent#FLAG_ACTIVITY_NEW_TASK} launch flag is not
 * required; if not specified, the new activity will be added to the
 * task of the caller.
 */
```

`core/java/android/app/Activity.java`:6383-6391。

providing information about the activity performing the launch：提供了发起启动的 Activity 信息。Because of this additional information, the FLAG_ACTIVITY_NEW_TASK launch flag is not required：因此不需要 NEW_TASK 标志。if not specified, the new activity will be added to the task of the caller：未指定时新 Activity 加入调用者的任务栈。

这就是为什么从 Service 或 Application 启动 Activity 必须加 FLAG_ACTIVITY_NEW_TASK，而从 Activity 启动不必：前者没有令牌，系统侧无法确定任务栈归属。

# 3. Service：无令牌的独立上下文

## 3.1 handleCreateService

Service 的创建由 AMS 的 scheduleCreateService 触发，主线程落点：

```java
private void handleCreateService(CreateServiceData data) {
    ...
    unscheduleGcIdler();

    LoadedApk packageInfo = getPackageInfoNoCheck(
            data.info.applicationInfo, data.compatInfo);
    Service service = null;
    try {
        ...
        Application app = packageInfo.makeApplicationInner(false, mInstrumentation);

        final java.lang.ClassLoader cl;
        if (data.info.splitName != null) {
            cl = packageInfo.getSplitClassLoader(data.info.splitName);
        } else {
            cl = packageInfo.getClassLoader();
        }
        service = packageInfo.getAppFactory()
                .instantiateService(cl, data.info.name, data.intent);
        ContextImpl context = ContextImpl.getImpl(service
                .createServiceBaseContext(this, packageInfo));
        if (data.info.splitName != null) {
            context = (ContextImpl) context.createContextForSplit(data.info.splitName);
        }
        if (data.info.attributionTags != null && data.info.attributionTags.length > 0) {
            final String attributionTag = data.info.attributionTags[0];
            context = (ContextImpl) context.createAttributionContext(attributionTag);
        }
        // Service resources must be initialized with the same loaders as the application
        // context.
        context.getResources().addLoaders(
                app.getResources().getLoaders().toArray(new ResourcesLoader[0]));

        context.setOuterContext(service);
        service.attach(context, this, data.info.name, data.token, app,
                ActivityManager.getService());
        service.onCreate();
        mServicesData.put(data.token, data);
        mServices.put(data.token, service);
        try {
            ActivityManager.getService().serviceDoneExecuting(
                    data.token, SERVICE_DONE_EXECUTING_ANON, 0, 0);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    } catch (Exception e) {
        ...
    }
}
```

`core/java/android/app/ActivityThread.java`:4944-5010。

makeApplicationInner 确保 Application 已存在（防重直接返回）。instantiateService 经 AppComponentFactory 反射构造 Service 实例。service.createServiceBaseContext(this, packageInfo) 造 Service 专属 ContextImpl。split 与归因标签派生按需叠加。context.setOuterContext(service) 把反向引用指向 Service。service.attach 装配。service.onCreate 回调。mServices.put 按 token 存入主线程的服务表。serviceDoneExecuting 向 AMS 报告创建完成。

## 3.2 createServiceBaseContext：工厂钩子

```java
public Context createServiceBaseContext(ActivityThread mainThread, LoadedApk packageInfo) {
    return ContextImpl.createAppContext(mainThread, packageInfo);
}
```

`core/java/android/app/Service.java`:1045-1047。

默认实现调 createAppContext：与 Application 用同一个工厂，但各造各的实例。Service 的 ContextImpl 类型为 NON_UI，无令牌，资源取 packageInfo.getResources()。

这个方法是 public 且可覆写的，javadoc 点名 WindowProviderService 作为覆写示例：

```java
/**
 * Creates the base {@link Context} of this {@link Service}.
 * Users may override this API to create customized base context.
 *
 * @see android.window.WindowProviderService WindowProviderService class for example
 * @see ContextWrapper#attachBaseContext(Context)
 */
```

`core/java/android/app/Service.java`:1034-1040。

WindowProviderService 覆写此方法换成带窗口的上下文，使 Service 能向其他应用提供窗口表面。这是框架预留的扩展点。

## 3.3 Service.attach

```java
public final void attach(
        Context context,
        ActivityThread thread, String className, IBinder token,
        Application application, Object activityManager) {
    attachBaseContext(context);
    mThread = thread;           // NOTE:  unused - remove?
    mClassName = className;
    mToken = token;
    mApplication = application;
    mActivityManager = (IActivityManager)activityManager;
    mStartCompatibility = getApplicationInfo().targetSdkVersion
            < Build.VERSION_CODES.ECLAIR;

    setContentCaptureOptions(application.getContentCaptureOptions());
}
```

`core/java/android/app/Service.java`:1018-1032。

attachBaseContext(context)：挂 mBase。mToken = token：ServiceRecord 的 binder 凭据，stopSelf、startForeground 依据该令牌与 AMS 维护状态一致性。注意这个 token 与 ContextImpl 的 mToken 不同：Service 的 ContextImpl 里 mToken 为 null（createAppContext 不传令牌），Service 自身的 mToken 字段存 ServiceRecord 凭据。两者用途不同：前者用于窗口归属，后者用于服务生命周期对账。mApplication = application：存 Application 引用。

## 3.4 每个 Service 一个独立 ContextImpl

handleCreateService 每次调用都 createServiceBaseContext 造新实例，不复用 Application 的 ContextImpl。这意味着：同一进程里两个 Service 的 getBaseContext() 返回不同对象，getApplicationContext() 返回同一个 Application。Service 的 ContextImpl 与 Application 的 ContextImpl 共享同一个 LoadedApk（同包缓存），因此 ClassLoader、包信息一致，但主题、服务缓存、目录缓存各自独立。

# 4. BroadcastReceiver：受限包装类（ReceiverRestrictedContext）与复用上下文

## 4.1 handleReceiver

静态广播的接收落点：

```java
private void handleReceiver(ReceiverData data) {
    ...
    unscheduleGcIdler();

    String component = data.intent.getComponent().getClassName();

    LoadedApk packageInfo = getPackageInfoNoCheck(
            data.info.applicationInfo, data.compatInfo);

    IActivityManager mgr = ActivityManager.getService();

    Application app;
    BroadcastReceiver receiver;
    ContextImpl context;
    try {
        app = packageInfo.makeApplicationInner(false, mInstrumentation);
        context = (ContextImpl) app.getBaseContext();
        if (data.info.splitName != null) {
            context = (ContextImpl) context.createContextForSplit(data.info.splitName);
        }
        if (data.info.attributionTags != null && data.info.attributionTags.length > 0) {
            final String attributionTag = data.info.attributionTags[0];
            context = (ContextImpl) context.createAttributionContext(attributionTag);
        }
        java.lang.ClassLoader cl = context.getClassLoader();
        data.intent.setExtrasClassLoader(cl);
        data.intent.prepareToEnterProcess(
                isProtectedComponent(data.info) || isProtectedBroadcast(data.intent),
                context.getAttributionSource());
        data.setExtrasClassLoader(cl);
        receiver = packageInfo.getAppFactory()
                .instantiateReceiver(cl, data.info.name, data.intent);
    } catch (Exception e) {
        ...
    }

    try {
        ...
        sCurrentBroadcastIntent.set(data.intent);
        receiver.setPendingResult(data);
        receiver.onReceive(context.getReceiverRestrictedContext(),
                data.intent);
    } catch (Exception e) {
        ...
    } finally {
        sCurrentBroadcastIntent.set(null);
    }

    if (receiver.getPendingResult() != null) {
        data.finish();
    }
}
```

`core/java/android/app/ActivityThread.java`:4738-4809。

context = (ContextImpl) app.getBaseContext()：直接复用 Application 的 ContextImpl，不造新实例。这与 Activity、Service 各造专属 ContextImpl 形成对比。原因：Receiver 是一次性回调对象，生命周期以毫秒计，不值得为它造独立上下文。split 与归因派生按需叠加，但基底仍是 Application 的 ContextImpl。

receiver.onReceive(context.getReceiverRestrictedContext(), data.intent)：传给 onReceive 的不是裸 ContextImpl，而是 getReceiverRestrictedContext() 返回的受限包装类 `ReceiverRestrictedContext`。

末尾的 finish 逻辑：onReceive 返回后，若 getPendingResult() 非 null（即未调 goAsync），立即 data.finish() 向 AMS 报告广播处理完毕。若调了 goAsync，PendingResult 被取走，getPendingResult() 返回 null，finish 责任交给应用代码。

## 4.2 ReceiverRestrictedContext：能力限制

```java
class ReceiverRestrictedContext extends ContextWrapper {
    @UnsupportedAppUsage
    ReceiverRestrictedContext(Context base) {
        super(base);
    }

    @Override
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        return registerReceiver(receiver, filter, null, null);
    }

    @Override
    public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter,
            String broadcastPermission, Handler scheduler) {
        if (receiver == null) {
            // Allow retrieving current sticky broadcast; this is safe since we
            // aren't actually registering a receiver.
            return super.registerReceiver(null, filter, broadcastPermission, scheduler);
        } else {
            throw new ReceiverCallNotAllowedException(
                    "BroadcastReceiver components are not allowed to register to receive intents");
        }
    }
    ...
    @Override
    public boolean bindService(Intent service, ServiceConnection conn, int flags) {
        throw new ReceiverCallNotAllowedException(
                "BroadcastReceiver components are not allowed to bind to services");
    }

    @Override
    public boolean bindService(
          Intent service, int flags, Executor executor, ServiceConnection conn) {
        throw new ReceiverCallNotAllowedException(
            "BroadcastReceiver components are not allowed to bind to services");
    }

    @Override
    public boolean bindIsolatedService(Intent service, int flags, String instanceName,
            Executor executor, ServiceConnection conn) {
        throw new ReceiverCallNotAllowedException(
            "BroadcastReceiver components are not allowed to bind to services");
    }
}
```

`core/java/android/app/ContextImpl.java`:125-205。

ReceiverRestrictedContext 继承 ContextWrapper，本体零逻辑，全部行为靠覆写拦截。registerReceiver：receiver 非 null 即抛 ReceiverCallNotAllowedException；receiver 为 null 时放行，因为那是查询粘性广播的当前值，不实际注册接收器。bindService 三个重载全部无条件抛异常。

为什么这样限制？Receiver 的 onReceive 在主线程同步执行，执行完毕后 Receiver 对象即可能被回收，进程也可能被杀。若允许在 onReceive 里 bindService，ServiceConnection 的回调会在未来某个时刻到达，届时 Receiver 已不存在，回调无处投递，且绑定关系会阻止进程被回收，违背 Receiver 的短生命周期模型。registerReceiver 同理：注册的接收器需要长期存活，与 Receiver 的一次性语义冲突。

getReceiverRestrictedContext 懒建单例：

```java
final Context getReceiverRestrictedContext() {
    if (mReceiverRestrictedContext != null) {
        return mReceiverRestrictedContext;
    }
    return mReceiverRestrictedContext = new ReceiverRestrictedContext(getOuterContext());
}
```

`core/java/android/app/ContextImpl.java`:3721-3726。

注意包装的是 getOuterContext()（即 Application），不是 this（ContextImpl）。所以受限包装类 `ReceiverRestrictedContext`的链是 ReceiverRestrictedContext → Application → ContextImpl。

## 4.3 goAsync：延长广播处理

```java
public final PendingResult goAsync() {
    PendingResult res = mPendingResult;
    mPendingResult = null;
    ...
    return res;
}
```

`core/java/android/content/BroadcastReceiver.java`:412-424。

取走 mPendingResult 并置 null。handleReceiver 末尾检查 getPendingResult() 为 null，不自动 finish。应用拿到 PendingResult 后可异步处理，处理完必须调 PendingResult.finish()。javadoc 警告：goAsync 期间的工作仍会阻塞后续广播，过度使用会拖慢后续事件接收。

goAsync 不改变 Context 的能力限制：受限包装类 `ReceiverRestrictedContext`仍然禁止 bindService 与 registerReceiver。异步处理需要绑定服务时，应把工作交给 Service 或 WorkManager，而非在 Receiver 里绑定。

## 4.4 peekService：安全的同步查询

```java
/**
 * Provide a binder to an already-bound service.  This method is synchronous
 * and will not start the target service if it is not present, so it is safe
 * to call from {@link #onReceive}.
 *
 * For peekService() to return a non null {@link android.os.IBinder} interface
 * the service must have published it before. In other words some component
 * must have called {@link android.content.Context#bindService(Intent, ServiceConnection, int)} on it.
 */
public IBinder peekService(Context myContext, Intent service) {
    IActivityManager am = ActivityManager.getService();
    IBinder binder = null;
    ...
}
```

`core/java/android/content/BroadcastReceiver.java`:426-444。

peekService 只查询已发布的 binder，不触发服务创建，不建立绑定关系，因此不受受限包装类 `ReceiverRestrictedContext`限制，可在 onReceive 里安全调用。前提是目标服务已被其他组件绑定并发布。

# 5. ContentProvider：attachInfo 装配

## 5.1 installContentProviders 与 installProvider

Application 创建后、onCreate 前，handleBindApplication 调 installContentProviders：

```java
private void installContentProviders(
        Context context, List<ProviderInfo> providers) {
    final ArrayList<ContentProviderHolder> results = new ArrayList<>();

    for (ProviderInfo cpi : providers) {
        ...
        ContentProviderHolder cph = installProvider(context, null, cpi,
                false /*noisy*/, true /*noReleaseNeeded*/, true /*stable*/);
        if (cph != null) {
            cph.noReleaseNeeded = true;
            results.add(cph);
        }
    }

    try {
        ActivityManager.getService().publishContentProviders(
            getApplicationThread(), results);
    } catch (RemoteException ex) {
        throw ex.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ActivityThread.java`:7654-7681。

逐个安装本进程声明的 Provider，收集 holder，最后 publishContentProviders 向 AMS 发布。发布后其他进程才能通过 AMS 获取这些 Provider 的 binder。

installProvider 的 Context 选择与装配：

```java
private ContentProviderHolder installProvider(Context context,
        ContentProviderHolder holder, ProviderInfo info,
        boolean noisy, boolean noReleaseNeeded, boolean stable) {
    ContentProvider localProvider = null;
    IContentProvider provider;
    if (holder == null || holder.provider == null) {
        ...
        Context c = null;
        ApplicationInfo ai = info.applicationInfo;
        if (context.getPackageName().equals(ai.packageName)) {
            c = context;
        } else if (mInitialApplication != null &&
                mInitialApplication.getPackageName().equals(ai.packageName)) {
            c = mInitialApplication;
        } else {
            try {
                c = context.createPackageContext(ai.packageName,
                        Context.CONTEXT_INCLUDE_CODE);
            } catch (PackageManager.NameNotFoundException e) {
                // Ignore
            }
        }
        ...
        if (info.splitName != null) {
            try {
                c = c.createContextForSplit(info.splitName);
            } catch (NameNotFoundException e) {
                throw new RuntimeException(e);
            }
        }
        if (info.attributionTags != null && info.attributionTags.length > 0) {
            final String attributionTag = info.attributionTags[0];
            c = c.createAttributionContext(attributionTag);
        }

        try {
            final java.lang.ClassLoader cl = c.getClassLoader();
            LoadedApk packageInfo = peekPackageInfo(ai.packageName, true);
            if (packageInfo == null) {
                // System startup case.
                packageInfo = getSystemContext().mPackageInfo;
            }
            localProvider = packageInfo.getAppFactory()
                    .instantiateProvider(cl, info.name);
            provider = localProvider.getIContentProvider();
            ...
            // XXX Need to create the correct context for this provider.
            localProvider.attachInfo(c, info);
        } catch (java.lang.Exception e) {
            ...
        }
    } else {
        provider = holder.provider;
        ...
    }
    ...
}
```

`core/java/android/app/ActivityThread.java`:8117-8194。

Context 选择包含三个分支：同包（context.getPackageName() 等于 Provider 的包名）：直接用传入的 context，即 Application。mInitialApplication 同包：用它。否则：createPackageContext 跨包创建上下文（典型场景：系统进程安装其他包的 Provider）。注释 XXX Need to create the correct context for this provider 说明框架作者也认为这里的 Context 选择有待完善。

instantiateProvider 经工厂反射构造 Provider 实例，attachInfo(c, info) 装配。

## 5.2 attachInfo：一次性装配

```java
public void attachInfo(Context context, ProviderInfo info) {
    attachInfo(context, info, false);
}

private void attachInfo(Context context, ProviderInfo info, boolean testing) {
    mNoPerms = testing;
    mCallingAttributionSource = new ThreadLocal<>();

    /*
     * Only allow it to be set once, so after the content service gives
     * this to us clients can't change it.
     */
    if (mContext == null) {
        mContext = context;
        if (context != null && mTransport != null) {
            mTransport.mAppOpsManager = (AppOpsManager) context.getSystemService(
                    Context.APP_OPS_SERVICE);
        }
        mMyUid = Process.myUid();
        if (info != null) {
            setReadPermission(info.readPermission);
            setWritePermission(info.writePermission);
            setPathPermissions(info.pathPermissions);
            mExported = info.exported;
            mSingleUser = (info.flags & ProviderInfo.FLAG_SINGLE_USER) != 0;
            setAuthorities(info.authority);
        }
        if (Build.IS_DEBUGGABLE) {
            setTransportLoggingEnabled(Log.isLoggable(getClass().getSimpleName(),
                    Log.VERBOSE));
        }
        ContentProvider.this.onCreate();
    }
}
```

`core/java/android/content/ContentProvider.java`:2667-2706。

mContext == null 判空保证只装配一次，注释直言 clients can't change it：装配后客户端改不了元数据。mContext = context：存入 Context，getContext() 此后返回它。从 ProviderInfo 读出读写权限、路径权限、导出标志、单用户标志、authority 并落字段。末尾 ContentProvider.this.onCreate()：回调 Provider 的 onCreate。

这个 onCreate 在 installContentProviders 循环里执行，早于 handleBindApplication 后续的 callApplicationOnCreate（见 01 篇 2.3 节）。所以 Provider.onCreate 里可以安全使用 getContext()，但不能假设 Application.onCreate 已执行。

## 5.3 ContentProvider 为什么不是 Context

ContentProvider 的类声明：

```java
public abstract class ContentProvider implements ContentInterface, ComponentCallbacks2 {
```

`core/java/android/content/ContentProvider.java`:123。

不继承 Context 或 ContextWrapper。原因：Provider 的访问模型与 Activity/Service 不同。Provider 的方法（query、insert、update、delete）由 binder 线程并发调用，每个调用携带调用方身份（CallingAttributionSource），Provider 自身不需要以某个 Context 的身份发起组件操作。它需要 Context 只是为了读资源、访问存储、获取系统服务，这些经 getContext() 按需取用即可。把 Context 作为可替换的外部依赖而非继承基类，使 Provider 的测试（attachInfoForTesting）与跨包安装更灵活。

# 6. 四组件 Context 能力对比

| 能力 | Activity | Service | BroadcastReceiver（onReceive 内） | ContentProvider |
| --- | --- | --- | --- | --- |
| startActivity 无 NEW_TASK | 可以（有令牌） | 不可以（抛异常） | 不可以（抛异常） | 不可以（抛异常） |
| bindService | 可以 | 可以 | 禁止（ReceiverCallNotAllowedException） | 可以（经 getContext()） |
| registerReceiver 非 null | 可以 | 可以 | 禁止（ReceiverCallNotAllowedException） | 可以（经 getContext()） |
| getApplicationContext | Application | Application | Application | Application（经 getContext()） |
| getSystemService(WINDOW_SERVICE) | 正常 | StrictMode 报告 | StrictMode 报告 | StrictMode 报告 |
| 专属 ContextImpl | 是 | 是 | 否（复用 Application 的） | 否（用 attachInfo 传入的） |

BroadcastReceiver 的 startActivity 限制需要说明：受限包装类 `ReceiverRestrictedContext`没有覆写 startActivity，所以调用会透传到 Application 的 ContextImpl，走 ContextImpl.startActivity 的 NEW_TASK 检查。无 NEW_TASK 时抛 AndroidRuntimeException，与 Service 行为一致。

## 6.5 四大组件生命周期与内存泄漏风险特征

```mermaid
flowchart LR
    Act["Activity: 短生命周期 + 窗口令牌<br/>(主要被泄漏对象，Retained Set 包含整棵视图树)"]
    Svc["Service: 独立 ContextImpl<br/>(后台长生命周期易持有外部 Activity 引用)"]
    Rec["BroadcastReceiver: 复用 Application Context<br/>(动态注册未反注册导致宿主强引用滞留)"]
    Prv["ContentProvider: 进程级常驻<br/>(严禁以静态或实例字段缓存外部 Activity)"]
```

| 组件 | 生命周期特征 | 内存泄漏角色 | 高发根因 |
| --- | --- | --- | --- |
| `Activity` | 短（随页面关闭销毁） | 主要被泄漏对象 | 被静态单例、非静态 `Handler`、协程、未关闭 `Dialog`/动画强引用持有（见 [09b 篇](09b-高频与现代Context泄漏全景解剖.md)） |
| `Service` | 中/长（后台存活） | 常见引用持有方 | 绑定或启动回调持有外部 `Activity` 引用未释放，或未按期 `stopSelf()` |
| `BroadcastReceiver` | 瞬态（单次 `onReceive`） | 注册表引用持有方 | 动态调用 `registerReceiver()` 后未在宿主销毁前反注册，触发 `IntentReceiverLeaked`（见 [08 篇](08-Context与组件启动IPC.md)） |
| `ContentProvider` | 进程级常驻（早于 `Application.onCreate`） | 持久 GC Root 源头 | 内部缓存或未注销的 `ContentObserver` 持有调用方组件引用 |

# 7. 本篇小结

Activity 经 ContextThemeWrapper 持有专属 ContextImpl（ACTIVITY 类型、带令牌），attach 装配 PhoneWindow 与 WindowManager，startActivity 因有令牌而不需要 NEW_TASK。Service 经 createServiceBaseContext 造专属 ContextImpl（NON_UI、无令牌），每个 Service 各一份，工厂钩子可覆写。BroadcastReceiver 不是 Context，onReceive 收到 ReceiverRestrictedContext 包 Application 的 ContextImpl，registerReceiver 与 bindService 被禁止，goAsync 延长处理但不解除限制，peekService 可安全查询已绑定服务。ContentProvider 不是 Context，attachInfo 一次性装配 mContext 与权限元数据并回调 onCreate，时序早于 Application.onCreate。四组件的 Context 形态差异源于生命周期模型与访问模型的不同：Activity 需要窗口与任务栈归属，Service 需要独立生命周期对账，Receiver 是一次性回调，Provider 是并发访问的数据端点。

---

[← 上一篇：02 ApplicationContext 与 Application 生命周期](02-ApplicationContext与Application生命周期.md) | [返回总目录](README.md) | [下一篇：04 Context 与 PackageManager →](04-Context与PackageManager.md)