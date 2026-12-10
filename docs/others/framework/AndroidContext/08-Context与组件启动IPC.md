# Context 与组件启动 IPC

# 1. 组件启动 IPC 总览

Context 的组件启动方法都不在本进程执行组件逻辑，而是经 binder 把请求交给 system_server 里的系统服务（ActivityTaskManagerService 管 Activity，ActivityManagerService 管 Service 与广播），由系统服务裁决后回调本进程的 ApplicationThread 执行。Context 在这条链上提供三样东西。

第一，身份。每次跨进程调用都带 getOpPackageName()（操作包名，app ops 归因）、getAttributionTag()（归因标签）、getUserId()（用户视角）。系统服务据此做权限检查与配额统计。

第二，本进程 binder 句柄。mMainThread.getApplicationThread() 交出 IApplicationThread，系统服务靠它回调本进程（如 scheduleCreateService、scheduleReceiver）。

第三，Binder 回调代理。bindService 的 ServiceConnection 与 registerReceiver 的 BroadcastReceiver 是普通 Java 对象，不能跨进程传递。Context 经 LoadedApk 把它们换成 IServiceConnection / IIntentReceiver binder 桩交给系统，系统Binder 回调代理，桩再切回用户线程执行用户回调。

四条链的出口对照：

| 动作 | ContextImpl 出口 | 系统服务接口 | Binder 回调代理 |
| --- | --- | --- | --- |
| startActivity | execStartActivity（经 Instrumentation） | ActivityTaskManager.getService().startActivity | 无（系统直接 scheduleLaunchActivity） |
| startService | startServiceCommon | ActivityManager.getService().startService | 无（系统直接 scheduleCreateService） |
| sendBroadcast | broadcastIntentWithFeature | ActivityManager.getService().broadcastIntentWithFeature | IIntentReceiver（注册时建） |
| bindService | bindServiceCommon | ActivityManager.getService().bindServiceInstance | IServiceConnection（绑定时建） |

startActivity 与 startService 不需要用户Binder 回调代理：系统裁决后直接经 ApplicationThread 调度组件生命周期。bindService 与 registerReceiver 需要桩，因为用户要在连接建立 / 广播到达时收到通知。

# 2. startActivity：NEW_TASK 校验与 execStartActivity

## 2.1 ContextImpl 的 NEW_TASK 校验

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

非 Activity 上下文（Application、Service）启动 Activity 必须带 FLAG_ACTIVITY_NEW_TASK，否则抛 AndroidRuntimeException。例外有二：指定了 launchTaskId（明确要落入哪个任务栈），或 targetSdk 落在 N 到 O-MR1 的兼容窗口（注释直言那段时间有个 bug 允许不带 NEW_TASK，为兼容保留）。注意 token 传 null、target 传 null：非 Activity 上下文没有任务栈令牌，系统只能新建任务。Activity 上下文走的是 Activity.startActivity 重载（见 03 篇），带自己的 token，无需 NEW_TASK。

## 2.2 Instrumentation.execStartActivity

```java
public ActivityResult execStartActivity(
        Context who, IBinder contextThread, IBinder token, Activity target,
        Intent intent, int requestCode, Bundle options) {
    IApplicationThread whoThread = (IApplicationThread) contextThread;
    Uri referrer = target != null ? target.onProvideReferrer() : null;
    if (referrer != null) {
        intent.putExtra(Intent.EXTRA_REFERRER, referrer);
    }
    if (mActivityMonitors != null) {
        synchronized (mSync) {
            final int N = mActivityMonitors.size();
            for (int i=0; i<N; i++) {
                final ActivityMonitor am = mActivityMonitors.get(i);
                ActivityResult result = null;
                if (am.ignoreMatchingSpecificIntents()) {
                    if (options == null) {
                        options = ActivityOptions.makeBasic().toBundle();
                    }
                    result = am.onStartActivity(who, intent, options);
                }
                if (result != null) {
                    am.mHits++;
                    return result;
                } else if (am.match(who, null, intent)) {
                    am.mHits++;
                    if (am.isBlocking()) {
                        return requestCode >= 0 ? am.getResult() : null;
                    }
                    break;
                }
            }
        }
    }
    try {
        intent.migrateExtraStreamToClipData(who);
        intent.prepareToLeaveProcess(who);
        int result = ActivityTaskManager.getService().startActivity(whoThread,
                who.getOpPackageName(), who.getAttributionTag(), intent,
                intent.resolveTypeIfNeeded(who.getContentResolver()), token,
                target != null ? target.mEmbeddedID : null, requestCode, 0, null, options);
        notifyStartActivityResult(result, options);
        checkStartActivityResult(result, intent);
    } catch (RemoteException e) {
        throw new RuntimeException("Failure from system", e);
    }
    return null;
}
```

`core/java/android/app/Instrumentation.java`:2020-2070。

ActivityMonitor 拦截：测试框架注册的监控器可匹配 Intent 并伪造结果或阻断启动（ instrumentation 测试用），命中即返回不跨进程。离进程加固：migrateExtraStreamToClipData 把 EXTRA_STREAM 的 URI 转成 ClipData（防 FileUriExposedException），prepareToLeaveProcess 序列化前净化。跨进程真启动：ActivityTaskManager.getService().startActivity 带 whoThread（本进程句柄）、opPackageName、attributionTag、token、requestCode 到 ATMS。返回码经 checkStartActivityResult 翻译成异常：目标未在 Manifest 声明就炸在这里（ActivityNotFoundException）。

## 2.3 为什么经 Instrumentation

Instrumentation 是应用与系统之间的监控层。所有 Activity 启动都经它，便于测试框架拦截与统计。ContextImpl.startActivityAsUser 是例外：它直连 ATMS 不过 Instrumentation（`core/java/android/app/ContextImpl.java`:1288-1298），供框架内部按用户启动用。

# 3. startService：错误码协议与前台义务

## 3.1 隐式 Intent 校验

```java
private void validateServiceIntent(Intent service) {
    if (service.getComponent() == null && service.getPackage() == null) {
        if (getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.LOLLIPOP) {
            IllegalArgumentException ex = new IllegalArgumentException(
                    "Service Intent must be explicit: " + service);
            throw ex;
        } else {
            Log.w(TAG, "Implicit intents with startService are not safe: " + service
                    + " " + Debug.getCallers(2, 3));
        }
    }
}
```

`core/java/android/app/ContextImpl.java`:2117-2128。

targetSdk >= L 时，Service Intent 必须显式（指定 component 或 package），否则抛 IllegalArgumentException。隐式启动服务不安全：系统无法确定哪个应用的服务会响应，可能被恶意应用劫持。

## 3.2 startServiceCommon

```java
private ComponentName startServiceCommon(Intent service, boolean requireForeground,
        UserHandle user) {
    try {
        validateServiceIntent(service);
        service.prepareToLeaveProcess(this);
        ComponentName cn = ActivityManager.getService().startService(
                mMainThread.getApplicationThread(), service,
                service.resolveTypeIfNeeded(getContentResolver()), requireForeground,
                getOpPackageName(), getAttributionTag(), user.getIdentifier());
        if (cn != null) {
            if (cn.getPackageName().equals("!")) {
                throw new SecurityException(
                        "Not allowed to start service " + service
                                + " without permission " + cn.getClassName());
            } else if (cn.getPackageName().equals("!!")) {
                throw new SecurityException(
                        "Unable to start service " + service
                                + ": " + cn.getClassName());
            } else if (cn.getPackageName().equals("?")) {
                throw ServiceStartNotAllowedException.newInstance(requireForeground,
                        "Not allowed to start service " + service + ": " + cn.getClassName());
            }
        }
        if (cn != null && requireForeground) {
            if (cn.getPackageName().equals(getOpPackageName())) {
                Service.setStartForegroundServiceStackTrace(cn.getClassName(),
                        new StackTrace("Last startServiceCommon() call for this service was "
                                + "made here"));
            }
        }
        return cn;
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ContextImpl.java`:2170-2216。

本方法不做服务逻辑，只做三件事：校验 Intent、跨进程调 AMS、翻译错误码。错误码协议复用 ComponentName 的包名字段携带语义："!" 缺权限、"!!" 目标异常、"?" 后台启动被拒（Android 8+ 后台限制，对应 ServiceStartNotAllowedException）。一个返回值复用四种语义（正常 ComponentName 加三种错误）。requireForeground 即 startForegroundService 的标记，AMS 侧记录限期转前台的义务。前台启动同包时记下调用栈：若服务超时未调 startForeground 崩溃，异常里能指认是谁在哪儿启动的。

## 3.3 startService 与 startForegroundService

```java
public ComponentName startService(Intent service) {
    warnIfCallingFromSystemProcess();
    return startServiceCommon(service, false, mUser);
}

public ComponentName startForegroundService(Intent service) {
    warnIfCallingFromSystemProcess();
    return startServiceCommon(service, true, mUser);
}
```

`core/java/android/app/ContextImpl.java`:2133-2144。

两者只差 requireForeground 布尔。startForegroundService 启动后服务必须在限定时间内调 startForeground 转前台，否则系统抛 ForegroundServiceDidNotStartInTimeException 崩溃。

# 4. bindService：连接桩与回调对账

## 4.1 bindServiceCommon

```java
private boolean bindServiceCommon(Intent service, ServiceConnection conn, int flags,
        String instanceName, Handler handler, Executor executor, UserHandle user) {
    IServiceConnection sd;
    if (conn == null) {
        throw new IllegalArgumentException("connection is null");
    }
    if (handler != null && executor != null) {
        throw new IllegalArgumentException("Handler and Executor both supplied");
    }
    if (mPackageInfo != null) {
        if (executor != null) {
            sd = mPackageInfo.getServiceDispatcher(conn, getOuterContext(), executor, flags);
        } else {
            sd = mPackageInfo.getServiceDispatcher(conn, getOuterContext(), handler, flags);
        }
    } else {
        throw new RuntimeException("Not supported in system context");
    }
    validateServiceIntent(service);
    try {
        IBinder token = getActivityToken();
        if (token == null && (flags&BIND_AUTO_CREATE) == 0 && mPackageInfo != null
                && mPackageInfo.getApplicationInfo().targetSdkVersion
                < android.os.Build.VERSION_CODES.ICE_CREAM_SANDWICH) {
            flags |= BIND_WAIVE_PRIORITY;
        }
        service.prepareToLeaveProcess(this);
        int res = ActivityManager.getService().bindServiceInstance(
                mMainThread.getApplicationThread(), getActivityToken(), service,
                service.resolveTypeIfNeeded(getContentResolver()),
                sd, flags, instanceName, getOpPackageName(), user.getIdentifier());
        if (res < 0) {
            throw new SecurityException(
                    "Not allowed to bind to service " + service);
        }
        return res != 0;
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ContextImpl.java`:2318-2364。

与 startService 的最大差异在第一段：用户给的 ServiceConnection 是普通对象，不能跨进程传递，必须先经 LoadedApk.getServiceDispatcher 换成 IServiceConnection binder 桩（sd）。系统回调的是桩，桩再回到用户线程执行 onServiceConnected。Handler 与 Executor 互斥（同给即抛）。系统上下文不支持绑定（mPackageInfo 为 null 抛 RuntimeException）。负返回值翻 SecurityException，零值表示绑定失败但非权限问题，正值为成功。

## 4.2 getServiceDispatcherCommon：二级注册映射表

```java
private IServiceConnection getServiceDispatcherCommon(ServiceConnection c,
        Context context, Handler handler, Executor executor, int flags) {
    synchronized (mServices) {
        LoadedApk.ServiceDispatcher sd = null;
        ArrayMap<ServiceConnection, LoadedApk.ServiceDispatcher> map = mServices.get(context);
        if (map != null) {
            if (DEBUG) Slog.d(TAG, "Returning existing dispatcher " + sd + " for conn " + c);
            sd = map.get(c);
        }
        if (sd == null) {
            if (executor != null) {
                sd = new ServiceDispatcher(c, context, executor, flags);
            } else {
                sd = new ServiceDispatcher(c, context, handler, flags);
            }
            if (DEBUG) Slog.d(TAG, "Creating new dispatcher " + sd + " for conn " + c);
            if (map == null) {
                map = new ArrayMap<>();
                mServices.put(context, map);
            }
            map.put(c, sd);
        } else {
            sd.validate(context, handler, executor);
        }
        return sd.getIServiceConnection();
    }
}
```

`core/java/android/app/LoadedApk.java`:2132-2162。

mServices 是二级 Map：Context → ServiceConnection → ServiceDispatcher。同一 Context 下同一个 ServiceConnection 重复 bind 复用同一桩，unbind 时才由 forgetServiceDispatcher 移除。复用时 validate 校验上下文、线程句柄、执行器三项一致，任一变更即抛 RuntimeException（`core/java/android/app/LoadedApk.java`:2326-2345）。这解释了为什么同一 ServiceConnection 不能用不同 Context 或不同 Handler 重复绑定。

## 4.3 InnerConnection：弱引用桩

```java
private static class InnerConnection extends IServiceConnection.Stub {
    final WeakReference<LoadedApk.ServiceDispatcher> mDispatcher;

    InnerConnection(LoadedApk.ServiceDispatcher sd) {
        mDispatcher = new WeakReference<LoadedApk.ServiceDispatcher>(sd);
    }

    public void connected(ComponentName name, IBinder service, boolean dead)
            throws RemoteException {
        LoadedApk.ServiceDispatcher sd = mDispatcher.get();
        if (sd != null) {
            sd.connected(name, service, dead);
        }
    }
}
```

`core/java/android/app/LoadedApk.java`:2271-2290。

`InnerConnection` 继承自 `IServiceConnection.Stub`，由 AMS 持有远端代理。其内部对 `ServiceDispatcher` 持弱引用（`WeakReference`）：即使 `connected` 回调晚于 `forgetServiceDispatcher` 到达，弱引用可确保远端 Binder 代理不会反向强引用 `ServiceDispatcher` 导致泄漏。Binder 线程收到 `connected` 后仅执行线程转发，不在该线程直接修改连接状态。

## 4.4 线程切换与连接对账

```java
public void connected(ComponentName name, IBinder service, boolean dead) {
    if (mActivityExecutor != null) {
        mActivityExecutor.execute(new RunConnection(name, service, 0, dead));
    } else if (mActivityThread != null) {
        mActivityThread.post(new RunConnection(name, service, 0, dead));
    } else {
        doConnected(name, service, dead);
    }
}
```

`core/java/android/app/LoadedApk.java`:2395-2403。

有 Executor 走 execute，有 Handler 走 post，都没有就原地同步。对账与用户回调都发生在用户指定线程上，binder 线程只做投递。

```java
public void doConnected(ComponentName name, IBinder service, boolean dead) {
    ServiceDispatcher.ConnectionInfo old;
    ServiceDispatcher.ConnectionInfo info;

    synchronized (this) {
        if (mForgotten) {
            // We unbound before receiving the connection; ignore
            // any connection received.
            return;
        }
        old = mActiveConnections.get(name);
        if (old != null && old.binder == service) {
            // Huh, already have this one.  Oh well!
            return;
        }

        if (service != null) {
            info = new ConnectionInfo();
            info.binder = service;
            info.deathMonitor = new DeathMonitor(name, service);
            try {
                service.linkToDeath(info.deathMonitor, 0);
                mActiveConnections.put(name, info);
            } catch (RemoteException e) {
                mActiveConnections.remove(name);
                return;
            }
        } else {
            mActiveConnections.remove(name);
        }

        if (old != null) {
            old.binder.unlinkToDeath(old.deathMonitor, 0);
        }
    }

    if (old != null) {
        mConnection.onServiceDisconnected(name);
    }
    if (dead) {
        mConnection.onBindingDied(name);
    } else {
        if (service != null) {
            mConnection.onServiceConnected(name, service);
        } else {
            mConnection.onNullBinding(name);
        }
    }
}
```

`core/java/android/app/LoadedApk.java`:2419-2475。

锁内四步：mForgotten 已解绑则丢弃迟到连接；同 binder 去重；新连接挂 linkToDeath 死亡监听并入 mActiveConnections 表；旧连接摘死亡监听。锁外才依次回调用户接口：有旧连接先 onServiceDisconnected，dead 则 onBindingDied，新服务非 null 则 onServiceConnected，服务 onBind 返回 null 则 onNullBinding。死亡对账 doDeath 同构：核对确是此连接死亡才摘账撤监听，锁外只回调 onServiceDisconnected（`core/java/android/app/LoadedApk.java`:2480-2493）。

## 4.5 forgetServiceDispatcher：解绑并移除注册项

```java
public final IServiceConnection forgetServiceDispatcher(Context context,
        ServiceConnection c) {
    synchronized (mServices) {
        ArrayMap<ServiceConnection, LoadedApk.ServiceDispatcher> map
                = mServices.get(context);
        LoadedApk.ServiceDispatcher sd = null;
        if (map != null) {
            sd = map.get(c);
            if (sd != null) {
                map.remove(c);
                sd.doForget();
                if (map.size() == 0) {
                    mServices.remove(context);
                }
                if ((sd.getFlags()&Context.BIND_DEBUG_UNBIND) != 0) {
                    ...
                    RuntimeException ex = new IllegalArgumentException(
                            "Originally unbound here:");
                    ex.fillInStackTrace();
                    sd.setUnbindLocation(ex);
                    holder.put(c, sd);
                }
                return sd.getIServiceConnection();
            }
        }
        ...
        if (context == null) {
            throw new IllegalStateException("Unbinding Service " + c
                    + " from Context that is no longer in use: " + context);
        } else {
            throw new IllegalArgumentException("Service not registered: " + c);
        }
    }
}
```

`core/java/android/app/LoadedApk.java`:2183-2232。

摘桩并 doForget 清算死亡监听（`core/java/android/app/LoadedApk.java`:2349-2358：逐条 unlinkToDeath、清空活连接表、置 mForgotten）。BIND_DEBUG_UNBIND 标记下不删账改记现场到 mUnboundServices，双重解绑时抛带原始堆栈的 IllegalArgumentException。账目对不上即抛异常，防重复解绑。

# 5. 广播：发送与注册的双向桩

## 5.1 sendBroadcast

```java
public void sendBroadcast(Intent intent) {
    warnIfCallingFromSystemProcess();
    String resolvedType = intent.resolveTypeIfNeeded(getContentResolver());
    try {
        intent.prepareToLeaveProcess(this);
        ActivityManager.getService().broadcastIntentWithFeature(
                mMainThread.getApplicationThread(), getAttributionTag(), intent, resolvedType,
                null, Activity.RESULT_OK, null, null, null, null /*excludedPermissions=*/,
                null, AppOpsManager.OP_NONE, null, false, false, getUserId());
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ContextImpl.java`:1380-1392。

sendBroadcast 重载方法族约 20 个重载全是 broadcastIntentWithFeature 的参数编组变体：单权限版把权限包成数组，多权限版直接透传，有序版带结果桩（resultTo/resultCode），粘性版带 sticky 标志。发送本身不需要Binder 回调代理（除非有序广播要收结果），AMS 负责匹配接收器并逐个派发。

## 5.2 registerReceiverInternal

```java
private Intent registerReceiverInternal(BroadcastReceiver receiver, int userId,
        IntentFilter filter, String broadcastPermission,
        Handler scheduler, Context context, int flags) {
    IIntentReceiver rd = null;
    if (receiver != null) {
        if (mPackageInfo != null && context != null) {
            if (scheduler == null) {
                scheduler = mMainThread.getHandler();
            }
            rd = mPackageInfo.getReceiverDispatcher(
                receiver, context, scheduler,
                mMainThread.getInstrumentation(), true);
        } else {
            if (scheduler == null) {
                scheduler = mMainThread.getHandler();
            }
            rd = new LoadedApk.ReceiverDispatcher(
                    receiver, context, scheduler, null, true).getIIntentReceiver();
        }
    }
    try {
        ActivityThread thread = ActivityThread.currentActivityThread();
        Instrumentation instrumentation = thread.getInstrumentation();
        if (instrumentation.isInstrumenting()
                && ((flags & Context.RECEIVER_NOT_EXPORTED) == 0)) {
            flags = flags | Context.RECEIVER_EXPORTED;
        }
        final Intent intent = ActivityManager.getService().registerReceiverWithFeature(
                mMainThread.getApplicationThread(), mBasePackageName, getAttributionTag(),
                AppOpsManager.toReceiverId(receiver), rd, filter, broadcastPermission, userId,
                flags);
        if (intent != null) {
            intent.setExtrasClassLoader(getClassLoader());
            intent.prepareToEnterProcess(ActivityThread.isProtectedBroadcast(intent),
                    getAttributionSource());
        }
        return intent;
    } catch (RemoteException e) {
        throw e.rethrowFromSystemServer();
    }
}
```

`core/java/android/app/ContextImpl.java`:2052-2096。

接收器封装为复用的 Binder 代理：getReceiverDispatcher 按 (Context, BroadcastReceiver) 查二级注册映射表，命中复用，未命中新建（`core/java/android/app/LoadedApk.java`:1768-1796）。scheduler 缺省落主线程 Handler。插桩运行中未显式声明 RECEIVER_NOT_EXPORTED 的注册一律按 EXPORTED 处理（免得导出语义收紧后测试注册收不到广播）。registerReceiverWithFeature 跨进程到 AMS，返回的粘性 Intent 先补类加载器再 prepareToEnterProcess 净化。receiver 为 null 时 rd 为 null：只取粘性广播不注册接收器。

## 5.3 InnerReceiver：弱引用与异常补发机制

```java
final static class InnerReceiver extends IIntentReceiver.Stub {
    final WeakReference<LoadedApk.ReceiverDispatcher> mDispatcher;
    final LoadedApk.ReceiverDispatcher mStrongRef;

    InnerReceiver(LoadedApk.ReceiverDispatcher rd, boolean strong) {
        mDispatcher = new WeakReference<LoadedApk.ReceiverDispatcher>(rd);
        mStrongRef = strong ? rd : null;
    }

    public void performReceive(Intent intent, int resultCode, String data,
            Bundle extras, boolean ordered, boolean sticky, int sendingUser) {
        final LoadedApk.ReceiverDispatcher rd;
        if (intent == null) {
            Log.wtf(TAG, "Null intent received");
            rd = null;
        } else {
            rd = mDispatcher.get();
        }
        ...
        if (rd != null) {
            rd.performReceive(intent, resultCode, data, extras,
                    ordered, sticky, sendingUser);
        } else {
            IActivityManager mgr = ActivityManager.getService();
            try {
                if (extras != null) {
                    extras.setAllowFds(false);
                }
                mgr.finishReceiver(this, resultCode, data, extras, false, intent.getFlags());
            } catch (RemoteException e) {
                throw e.rethrowFromSystemServer();
            }
        }
    }
}
```

`core/java/android/app/LoadedApk.java`:1860-1911。

`InnerReceiver` 对 `ReceiverDispatcher` 持弱引用，仅在构造参数 `strong` 为 `true` 时附加强引用保活。动态注册场景（`registered=true`）传入 `strong=false`，反注册后派发器可被 GC 回收；静态 Manifest 接收器经 `handleReceiver` 临时创建，传入 `strong=true` 维持存活。当弱引用已被回收（接收器已注销但广播延迟到达）时，代理端直接调用 `finishReceiver` 响应 AMS，防止广播队列超时悬挂。

## 5.4 派发编排与 onReceive

```java
public void performReceive(Intent intent, int resultCode, String data,
        Bundle extras, boolean ordered, boolean sticky, int sendingUser) {
    final Args args = new Args(intent, resultCode, data, extras, ordered,
            sticky, sendingUser);
    ...
    if (intent == null || !mActivityThread.post(args.getRunnable())) {
        if (mRegistered && ordered) {
            IActivityManager mgr = ActivityManager.getService();
            args.sendFinished(mgr);
        }
    }
}
```

`core/java/android/app/LoadedApk.java`:2088-2109。

包成 Args（继承 PendingResult）投给注册线程。投递失败且注册且有序时当场补发完成。Args.getRunnable 是派发主体：

```java
public final Runnable getRunnable() {
    return () -> {
        final BroadcastReceiver receiver = mReceiver;
        final boolean ordered = mOrdered;
        ...
        mCurIntent = null;
        mDispatched = true;
        mRunCalled = true;
        if (receiver == null || intent == null || mForgotten) {
            if (mRegistered && ordered) {
                sendFinished(mgr);
            }
            return;
        }
        ...
        try {
            ClassLoader cl = mReceiver.getClass().getClassLoader();
            intent.setExtrasClassLoader(cl);
            intent.prepareToEnterProcess(ActivityThread.isProtectedBroadcast(intent),
                    mContext.getAttributionSource());
            setExtrasClassLoader(cl);
            receiver.setPendingResult(this);
            receiver.onReceive(mContext, intent);
        } catch (Exception e) {
            if (mRegistered && ordered) {
                sendFinished(mgr);
            }
            ...
        }

        if (receiver.getPendingResult() != null) {
            finish();
        }
        ...
    };
}
```

`core/java/android/app/LoadedApk.java`:1950-2017。

mCurIntent 置空防重入。mForgotten 已反注册则补发完成返回。按接收器类加载器解参数，prepareToEnterProcess 净化。回调前 setPendingResult 挂凭证（goAsync 取的就是它），onReceive(mContext, intent) 的 mContext 是注册时的 Context（见 03 篇：动态注册用外部 Context，Manifest 接收器用 ReceiverRestrictedContext）。在异常分支中补发完成通知。onReceive 返回后若 PendingResult 未被 goAsync 取走（getPendingResult 非 null），调 finish 收尾。

# 6. Binder 回调代理的弱引用与泄漏审计

## 6.1 泄漏现场抓栈

ServiceDispatcher 与 ReceiverDispatcher 构造时都 new 一个 Leaked 异常并 fillInStackTrace：

```java
ServiceDispatcher(ServiceConnection conn,
        Context context, Handler activityThread, int flags) {
    mIServiceConnection = new InnerConnection(this);
    mConnection = conn;
    mContext = context;
    mActivityThread = activityThread;
    mActivityExecutor = null;
    mLocation = new ServiceConnectionLeaked(null);
    mLocation.fillInStackTrace();
    mFlags = flags;
}
```

`core/java/android/app/LoadedApk.java`:2298-2308。

mLocation 记录创建现场。泄漏审计时把这份栈搬进异常，指认是谁在哪儿注册的。ReceiverDispatcher 同构（`core/java/android/app/LoadedApk.java`:2023-2038，mLocation 为 IntentReceiverLeaked）。

## 6.2 removeContextRegistrations：按 Context 清理未注销注册项

Context 释放时（Activity destroy、Service destroy）调 LoadedApk.removeContextRegistrations 清算该 Context 名下所有未注销的注册：

```java
public void removeContextRegistrations(Context context,
        String who, String what) {
    final boolean reportRegistrationLeaks = StrictMode.vmRegistrationLeaksEnabled();
    synchronized (mReceivers) {
        ArrayMap<BroadcastReceiver, LoadedApk.ReceiverDispatcher> rmap =
                mReceivers.remove(context);
        if (rmap != null) {
            for (int i = 0; i < rmap.size(); i++) {
                LoadedApk.ReceiverDispatcher rd = rmap.valueAt(i);
                IntentReceiverLeaked leak = new IntentReceiverLeaked(
                        what + " " + who + " has leaked IntentReceiver "
                        + rd.getIntentReceiver() + " that was "
                        + "originally registered here. Are you missing a "
                        + "call to unregisterReceiver()?");
                leak.setStackTrace(rd.getLocation().getStackTrace());
                Slog.e(ActivityThread.TAG, leak.getMessage(), leak);
                if (reportRegistrationLeaks) {
                    StrictMode.onIntentReceiverLeaked(leak);
                }
                try {
                    ActivityManager.getService().unregisterReceiver(
                            rd.getIIntentReceiver());
                } catch (RemoteException e) {
                    throw e.rethrowFromSystemServer();
                }
            }
        }
        mUnregisteredReceivers.remove(context);
    }

    synchronized (mServices) {
        ArrayMap<ServiceConnection, LoadedApk.ServiceDispatcher> smap =
                mServices.remove(context);
        if (smap != null) {
            for (int i = 0; i < smap.size(); i++) {
                LoadedApk.ServiceDispatcher sd = smap.valueAt(i);
                ServiceConnectionLeaked leak = new ServiceConnectionLeaked(
                        what + " " + who + " has leaked ServiceConnection "
                        + sd.getServiceConnection() + " that was originally bound here");
                leak.setStackTrace(sd.getLocation().getStackTrace());
                Slog.e(ActivityThread.TAG, leak.getMessage(), leak);
                if (reportRegistrationLeaks) {
                    StrictMode.onServiceConnectionLeaked(leak);
                }
                try {
                    ActivityManager.getService().unbindService(
                            sd.getIServiceConnection());
                } catch (RemoteException e) {
                    throw e.rethrowFromSystemServer();
                }
                sd.doForget();
            }
        }
        mUnboundServices.remove(context);
    }
}
```

`core/java/android/app/LoadedApk.java`:1706-1763。

按 `Context` 移除注册映射：`mReceivers.remove(context)` 与 `mServices.remove(context)` 取出该 `Context` 名下未注销的派发器，逐一构造 `IntentReceiverLeaked` / `ServiceConnectionLeaked` 异常（注入注册时记录的 `mLocation` 调用栈）、输出错误日志并触发 StrictMode 上报，最后向 AMS 强制发起反注册/解绑。该强制清理仅释放系统侧注册句柄；在强制清理执行前及应用侧仍保有业务强引用时，对象仍无法被 GC 回收。

# 7. 实战问题

## 7.1 非 Activity 上下文启动 Activity 崩溃

Application 或 Service 里调 startActivity 不带 FLAG_ACTIVITY_NEW_TASK 抛 AndroidRuntimeException（2.1 节）。原因：非 Activity 上下文没有任务栈令牌，系统不知道把新 Activity 放哪个任务，只能新建。解法：加 FLAG_ACTIVITY_NEW_TASK，或改用 Activity 上下文启动。

## 7.2 Service Intent must be explicit

targetSdk >= L 时隐式 Intent 启动服务抛 IllegalArgumentException（3.1 节）。解法：intent.setComponent(new ComponentName(pkg, cls)) 或 intent.setPackage(pkg) 显式指定。

## 7.3 同一 ServiceConnection 重复绑定崩溃

同一 ServiceConnection 用不同 Context 或不同 Handler 绑定，validate 抛 RuntimeException（4.2 节）。解法：每个绑定用独立的 ServiceConnection 实例，或保证 Context 与 Handler 一致。

## 7.4 has leaked ServiceConnection / IntentReceiver

Context 销毁时仍有未注销的注册，removeContextRegistrations 打印泄漏日志并代注销（6.2 节）。解法：在 onDestroy 对称调 unbindService / unregisterReceiver。StrictMode.vmRegistrationLeaksEnabled 开启时还会触发 StrictMode 违规。

## 7.5 后台启动服务被拒

Android 8+ 后台应用调 startService 抛 ServiceStartNotAllowedException（3.2 节 "?" 错误码）。解法：改用 startForegroundService 并限期转前台，或用 JobScheduler / WorkManager 安排后台工作。

## 7.6 广播 onReceive 里做耗时操作

onReceive 在主线程执行（5.4 节），前台广播超时 10 秒、后台 60 秒。耗时操作应 goAsync 取 PendingResult 后转子线程，完成时调 finish。Manifest 接收器的 finish 还会把 sendFinished 排到 QueuedWork 队尾等 SP 写盘（见 07 篇 3.4 节），写盘拖太久照样触发广播超时 ANR。

```mermaid
sequenceDiagram
    participant Act as "Activity 销毁 (handleDestroyActivity)"
    participant CI as "ContextImpl (scheduleFinalCleanup)"
    participant LA as "LoadedApk (removeContextRegistrations)"
    participant AMS as "AMS (system_server)"

    Act->>CI: "performFinalCleanup()"
    CI->>LA: "移除 mReceivers 与 mServices 中对应 Context 注册项"
    LA->>LA: "提取构造期 mLocation 调用栈并输出 Leaked 异常日志"
    LA->>AMS: "强制调用 unregisterReceiver / unbindService 释放系统侧句柄"
```

框架销毁期强制清理仅断开系统服务侧注册表与句柄引用，无法切断应用侧业务代码持有的强引用（详见 [09 篇第 3 节](09-Context内存泄漏本质与框架审计机制.md)）。

# 8. 本篇小结

Context 的四大组件启动动作都经 binder 到 system_server，Context 提供身份（opPackageName/attributionTag/userId）、本进程句柄（ApplicationThread）与Binder 回调代理。startActivity 经 Instrumentation.execStartActivity 到 ATMS，非 Activity 上下文须带 NEW_TASK，返回码经 checkStartActivityResult 翻异常。startService 经 startServiceCommon 到 AMS，错误码复用 ComponentName 包名字段（!/!!/?），前台启动记调用栈备查。bindService 经 getServiceDispatcher 把 ServiceConnection 封装为 IServiceConnection 弱引用代理，二级注册映射表按 (Context, Connection) 缓存，doConnected 锁内对账（去重、挂死亡监听）锁外回调用户接口，forgetServiceDispatcher 解绑并移除注册项。广播发送走 broadcastIntentWithFeature 参数编组重载方法族，注册经 getReceiverDispatcher 封装为 IIntentReceiver 弱引用代理，InnerReceiver 弱引用取不到派发器时代理执行 finishReceiver 防序号悬挂，Args.getRunnable 切用户线程执行 onReceive。泄漏审计靠构造时抓栈的 mLocation 与 Context 销毁时的 removeContextRegistrations 按 Context 清理未注销注册项。

---

[← 上一篇：07 Context 与存储](07-Context与存储.md) | [返回总目录](README.md) | [下一篇：09 Context 内存泄漏本质与框架审计机制 →](09-Context内存泄漏本质与框架审计机制.md)