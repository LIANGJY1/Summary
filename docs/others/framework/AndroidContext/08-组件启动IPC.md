# Context 与组件启动 IPC：Activity、Service、Receiver 调度与注册表

## 1. 是什么：Context 的跨进程调度门面与回调分发架构

`Context` 是应用与 `ActivityTaskManagerService`（ATMS）/ `ActivityManagerService`（AMS）交互的唯一客户端入口。无论是启动组件（`startActivity`、`startService`、`sendBroadcast`）还是建立长连接回调（`bindService`、`registerReceiver`），都通过 `ContextImpl` 委派给 `Instrumentation` 或 `LoadedApk` 完成跨进程调度：

```mermaid
flowchart LR
    C["ContextImpl"] -- "startActivity" --> INS["Instrumentation.execStartActivity<br/>校验非 Activity 需 NEW_TASK"]
    INS -- "Binder IPC" --> ATMS["ActivityTaskManagerService"]
    C -- "bindService" --> SD["LoadedApk.ServiceDispatcher<br/>mServices 注册表 + InnerConnection"]
    C -- "registerReceiver" --> RD["LoadedApk.ReceiverDispatcher<br/>mReceivers 注册表 + InnerReceiver"]
    SD -- "Binder IPC" --> AMS["ActivityManagerService"]
    RD -- "Binder IPC" --> AMS
```

---

## 2. 为什么这样设计

### 2.1 为什么非 `Activity` 的 `Context` 调用 `startActivity()` 必须加 `FLAG_ACTIVITY_NEW_TASK`

`Activity` 启动必须明确它要压入哪一个**任务栈（Task）**：
- 当通过 `Activity` 调用 `startActivity()` 时，系统默认将该 `Activity` 的 `IBinder mToken` 传给 ATMS，ATMS 据此直接将新页面压入调用者所在的当前任务栈。
- 当通过 `Application`、`Service` 或 `BroadcastReceiver` 的 `Context` 调用 `startActivity()` 时，它们**没有关联的 Activity 任务栈令牌（`mToken == null`）**，ATMS 无法判断新页面应当归属到哪一个现有任务栈，因此必须强制携带 `FLAG_ACTIVITY_NEW_TASK` 为其开辟或匹配独立任务栈。

### 2.2 为什么 `bindService` / `registerReceiver` 不能直接把 Java 接口传给 AMS，而要引入 `LoadedApk` 派发器

`ServiceConnection` 与 `BroadcastReceiver` 都是纯 Java 层对象，既不能直接跨 Binder 传输，也不具备线程切换能力。Framework 在 `LoadedApk` 中设计了**双向隔离的 Dispatcher（派发器）层**：
1. **跨进程协议桥接**：`LoadedApk.ServiceDispatcher` 内部创建 `InnerConnection extends IServiceConnection.Stub`；`ReceiverDispatcher` 内部创建 `InnerReceiver extends IIntentReceiver.Stub`。真正跨越 Binder 传给 AMS 的是这些 Binder Stub 对象。
2. **避免 Binder 线程池反向强引用业务对象**：`InnerConnection` 与 `InnerReceiver` 被远端 `system_server` 持有（在 Binder 驱动未回收前生命周期极长）。因此它们内部只持有 `WeakReference<ServiceDispatcher>` / `WeakReference<ReceiverDispatcher>`，不反向强引用宿主 `Context` 或业务回调。
3. **线程切换与生命周期审计**：Binder 回调到达应用进程时运行在 **Binder 线程池**，`Dispatcher` 通过持有的主线程 `Handler`（或自定义 `Executor`）将 `onServiceConnected()` / `onReceive()` 派发回目标线程；同时 `LoadedApk` 借助 `mServices` 和 `mReceivers` 两张按 `Context` 分桶的注册表，在 `Activity` 或 `Service` 销毁时自动排查未注销的绑定与接收器。

---

## 3. 实现原理与核心源码

### 3.1 `startActivity()` 的任务栈校验链

在 `ContextImpl.startActivity(Intent, Bundle)`（`core/java/android/app/ContextImpl.java`:1268-1280）中，直接对非 `Activity` 上下文执行前置校验：

```java
// core/java/android/app/ContextImpl.java:1268-1280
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
```

注意其中的版本兼容细节：Android 7.0（N）与 8.0（O）曾短暂放开该限制，但从 **Android 9.0（P）** 起重新强制要求 `FLAG_ACTIVITY_NEW_TASK`，否则直接抛出 `AndroidRuntimeException`。

### 3.2 `startService()` 与 `startForegroundService()` 的契约差异

`ContextImpl.startService()` 与 `startForegroundService()` 最终都会汇聚到 `startServiceCommon(service, requireForeground, mUser)`（`core/java/android/app/ContextImpl.java`:2133-2144）：

```java
// core/java/android/app/ContextImpl.java:2133-2144
public ComponentName startService(Intent service) {
    warnIfCallingFromSystemProcess();
    return startServiceCommon(service, false, mUser);
}

@Override
public ComponentName startForegroundService(Intent service) {
    warnIfCallingFromSystemProcess();
    return startServiceCommon(service, true, mUser);
}
```

- **前台服务限期契约**：当 `requireForeground == true` 时，AMS 允许应用在后台状态启动服务，但要求目标服务必须在超时窗口内调用 `startForeground(id, notification)` 挂载通知；否则 AMS 会向应用进程抛出 `ForegroundServiceDidNotStartInTimeException` 并触发崩溃。
- **返回值错误码协议**：AMS 返回的 `ComponentName` 承载了特殊错误编码，由 `startServiceCommon()` 统一解码：包名为 `"!"` 抛出 `SecurityException`（无权限），`"!!"` 抛出 `SecurityException`（无法启动指定组件），`"?"` 抛出 `IllegalStateException`（处于后台限制期，禁止启动后台服务）。

### 3.3 `bindService()` 与 `LoadedApk.ServiceDispatcher` 状态管理

`ContextImpl.bindServiceCommon()`（`core/java/android/app/ContextImpl.java`:2318-2364）首先校验传入的 `ServiceConnection` 与 `Context`（如 `ReceiverRestrictedContext` 直接禁止绑定），随后调用 `mPackageInfo.getServiceDispatcher()` 获取或创建 `IServiceConnection`：

```java
// core/java/android/app/LoadedApk.java:2271-2308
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

**关键线程与并发细节**：
1. **构造即抓取调用栈**：`ServiceDispatcher`（以及 `ReceiverDispatcher`）在创建时会立即构造一个 `ServiceConnectionLeaked` / `IntentReceiverLeaked` 异常对象并调用 `fillInStackTrace()` 保存在 `mLocation` 中。一旦日后触发泄漏审计，日志即可精准打印当初是哪一行代码调用了 `bindService` 或 `registerReceiver`。
2. **锁外执行用户回调**：在 `ServiceDispatcher.doConnected()`（`core/java/android/app/LoadedApk.java`:2419-2493）中，更新完 `mActiveConnections` 后会释放同步锁，再调用 `mConnection.onServiceConnected()`，防止业务回调内部再次操作绑定服务时引发死锁。

### 3.4 `registerReceiver()` 弱引用绑定与 `finishReceiver()`

`ContextImpl.registerReceiverInternal()`（`core/java/android/app/ContextImpl.java`:2052-2096）通过 `mPackageInfo.getReceiverDispatcher()` 获取 `IIntentReceiver` 代理：
- 当与特定 `Context` 绑定（`context != null`）时，创建 `InnerReceiver(this, strong = false)`，仅持有 `WeakReference<ReceiverDispatcher>`，防止远端 Binder 长期拖拽上下文对象。
- 当 `Dispatcher` 将广播事件投递给主线程（`Args.getRunnable()`，`core/java/android/app/LoadedApk.java`:1950-2017）执行完 `receiver.onReceive()` 后，若属于有序广播或非 `goAsync()` 异步挂起状态，框架会自动调用 `finishReceiver()` 通知 AMS 释放广播队列阻塞。

### 3.5 `LoadedApk.removeContextRegistrations()` 自动清理与审计机制

当 `Activity` 或 `Service` 销毁时，`ContextImpl.performFinalCleanup()` 会调用 `mPackageInfo.removeContextRegistrations(context, who, what)`（`core/java/android/app/LoadedApk.java`:1706-1763）：

```java
// core/java/android/app/LoadedApk.java:1736-1762 (ServiceConnection 清理片段)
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
```

框架会在此时：
1. 打印带有 `mLocation` 原始调用栈的 `IntentReceiverLeaked` / `ServiceConnectionLeaked` 错误日志（并通知 `StrictMode`）；
2. 自动向 AMS 补发 `unregisterReceiver()` / `unbindService()` 并移除注册表记录。

**重要边界**：Framework 仅能清理绑定在 **`Activity` / `Service` 自身 Context** 上的遗漏注册。如果你错误地使用 **`applicationContext.registerReceiver(innerReceiver, filter)`**，而 `innerReceiver` 又隐式持有了外部 `Activity` 引用，由于 `Application` 直到进程退出才清理，Framework 永远不会在 `Activity` 销毁时触发 `removeContextRegistrations()`，从而造成真实的 `Activity` 内存泄漏。

---

## 4. 有什么用、常见陷阱与面试追问

### 4.1 常见工程陷阱

1. **在 `Application` 中调用 `bindService()` 后长期不解绑**：不仅会占用服务端进程保活权重，还会导致 `ServiceConnection` 及其捕获的业务对象随 `LoadedApk.mServices` 永久驻留内存。
2. **用 `applicationContext.registerReceiver()` 注册 `Activity` 非静态内部类接收器**：`Activity` 销毁时不会触发 `ApplicationContext` 的 `removeContextRegistrations()`，导致 `Activity` 无法释放。必须遵循**“谁的生命周期注册，就用谁的 Context，并在对称生命周期中成对注销”**。

### 4.2 面试高频追问

1. **Q：为什么用 `Application` 启动 `Activity` 会崩溃？不加 `FLAG_ACTIVITY_NEW_TASK` 在源码哪一步拦截？**
   - **答**：在 `ContextImpl.startActivity()`（`core/java/android/app/ContextImpl.java`:1268-1277）拦截，直接抛出 `AndroidRuntimeException`。根本原因是 `Application` 没有 `Activity` 的 `IBinder mToken`，ATMS 无法将其压入任何已有任务栈，因此必须通过 `FLAG_ACTIVITY_NEW_TASK` 声明新建或复用的任务栈策略。
2. **Q：`Activity` 里动态注册了 `BroadcastReceiver` 忘记调用 `unregisterReceiver()`，为什么日志报错了却不一定导致整个进程崩溃，是否还会内存泄漏？**
   - **答**：在 `ActivityThread.handleDestroyActivity()` 收尾阶段，框架会调用 `LoadedApk.removeContextRegistrations()` 强制从 `mReceivers` 移除注册记录、向 AMS 补发 `unregisterReceiver()` 并打印 `IntentReceiverLeaked` 异常栈（仅记录日志与上报 `StrictMode`，默认不崩溃）。因此，**绑定在 `Activity` 自身 Context 上的遗漏注册通常会被框架自动解除，不会长期泄漏 `Activity`**；但如果是用 `ApplicationContext` 注册且接收器持有 `Activity` 引用，框架不会自动清理，必然导致 `Activity` 泄漏。
3. **Q：为什么 `LoadedApk.InnerConnection` 内部要对 `ServiceDispatcher` 使用 `WeakReference`？**
   - **答**：`InnerConnection` 是 `IServiceConnection.Stub` 的 Binder 本地服务端实体，其引用会跨进程交给 AMS 持有。如果 `InnerConnection` 强引用 `ServiceDispatcher`（而后者又强引用 `mContext` 与 `mConnection`），在应用端已经调用 `unbindService()` 后，只要远端 AMS 或 Binder 驱动尚未完成代理对象的垃圾回收，应用进程内的 `Activity` 与 `ServiceConnection` 就会被跨进程 Binder 引用链短暂甚至长期拖住无法回收。改为 `WeakReference` 后，一旦应用端从 `mServices` 摘除 `ServiceDispatcher`，即可立即释放内存。
