# 0. Context 实战与内存泄漏

本篇回答：Context 泄漏的本质是什么，框架在组件销毁时怎么清理 Context 名下的注册与窗口，Toast/Dialog/WebView 等典型泄漏场景的源码机理，ApplicationContext 与 ActivityContext 怎么选。源码路径相对 `frameworks/base/`，引文只取 AOSP 原始行。

# 1. Context 泄漏的本质

Context 泄漏不是 Context 对象本身占多大内存，而是它拖着的引用链。一个 Activity 类型的 Context（ContextThemeWrapper 包着 ContextImpl）持有：mBase 指向 ContextImpl，ContextImpl 的 mOuterContext 指回 Activity，Activity 持有整棵 View 树、Window、Resources、各种监听器。只要有任何长寿命对象（静态字段、单例、未注销的注册、未停止的线程）攥住这个 Context，Activity 及其整棵 View 树就无法回收。

泄漏的判定标准是生命周期错配：引用者的寿命长于被引用的 Context。Application Context 与进程同寿，引用它不算泄漏；Activity Context 随 Activity 销毁而应被回收，被长寿命对象引用就是泄漏。

框架对两类泄漏有兜底审计：注册类泄漏（BroadcastReceiver、ServiceConnection）由 LoadedApk.removeContextRegistrations 在 Context 销毁时补注销并报警（见 08 篇 6.2 节）；窗口类泄漏由 WindowManagerGlobal.closeAll 在 Activity 销毁时补关并报警（见第 3 节）。兜底只防系统侧资源悬挂，不防应用侧内存泄漏：泄漏期间对象仍存活，引用链仍攥着 Activity。

# 2. Context 的清理机制

## 2.1 销毁调度：scheduleFinalCleanup

```java
final void scheduleFinalCleanup(String who, String what) {
    mMainThread.scheduleContextCleanup(this, who, what);
}
```

`core/java/android/app/ContextImpl.java`:3703-3705。

转主线程排清理任务。ActivityThread 把它包成 ContextCleanupInfo 投到 H 队列，CLEAN_UP_CONTEXT 消息触发 performFinalCleanup：

```java
case CLEAN_UP_CONTEXT:
    ContextCleanupInfo cci = (ContextCleanupInfo)msg.obj;
    cci.context.performFinalCleanup(cci.who, cci.what);
    break;
```

`core/java/android/app/ActivityThread.java`:2459-2462。

## 2.2 最终清理：performFinalCleanup

```java
final void performFinalCleanup(String who, String what) {
    mPackageInfo.removeContextRegistrations(getOuterContext(), who, what);
    if (mContextType == CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
            && mToken instanceof WindowTokenClient) {
        mMainThread.onSystemUiContextCleanup(this);
    }
}
```

`core/java/android/app/ContextImpl.java`:3709-3716。

按 LoadedApk 的两本账（mReceivers、mServices）清理本 Context 名下的注册，泄漏的 receiver/connection 在此补解除并报警（removeContextRegistrations 全文见 08 篇 6.2 节）。SystemUI 上下文额外走 onSystemUiContextCleanup。

## 2.3 无生命周期上下文的清理：destroy

```java
public void destroy() {
    // The final clean-up is to release BroadcastReceiver registrations. It is called in
    // ActivityThread for Activity and Service. For the context, such as WindowContext,
    // without lifecycle concept, it should be called once the context is released.
    scheduleFinalCleanup(getClass().getName(), getOuterContext().getClass().getSimpleName());
}
```

`core/java/android/app/ContextImpl.java`:3849-3854。

WindowContext 这类没有组件生命周期的上下文，须由创建者在释放时主动调 destroy，否则名下注册无人清理。Activity 与 Service 的清理则由 ActivityThread 在销毁时自动调度。

## 2.4 Activity 销毁的完整清理序

handleDestroyActivity 先关窗口再清注册：

```java
if (wtoken != null && r.mPendingRemoveWindow == null) {
    WindowManagerGlobal.getInstance().closeAll(wtoken,
            r.activity.getClass().getName(), "Activity");
} else if (r.mPendingRemoveWindow != null) {
    WindowManagerGlobal.getInstance().closeAllExceptView(r.token, v,
            r.activity.getClass().getName(), "Activity");
}
r.activity.mDecor = null;
...
Context c = r.activity.getBaseContext();
if (c instanceof ContextImpl) {
    ((ContextImpl) c).scheduleFinalCleanup(r.activity.getClass().getName(), "Activity");
}
```

`core/java/android/app/ActivityThread.java`:6090-6121。

closeAll 按窗口令牌关本 Activity 名下全部窗口（见第 3 节），scheduleFinalCleanup 清注册。Service 销毁同构：handleStopService 在 onDestroy 后调 scheduleFinalCleanup（`core/java/android/app/ActivityThread.java`:5228）。

# 3. 窗口泄漏审计

## 3.1 closeAllExceptView：按令牌补关

```java
public void closeAllExceptView(IBinder token, View view, String who, String what) {
    synchronized (mLock) {
        int count = mViews.size();
        for (int i = 0; i < count; i++) {
            if ((view == null || mViews.get(i) != view)
                    && (token == null || mParams.get(i).token == token)) {
                ViewRootImpl root = mRoots.get(i);

                if (who != null) {
                    WindowLeaked leak = new WindowLeaked(
                            what + " " + who + " has leaked window "
                            + root.getView() + " that was originally added here");
                    leak.setStackTrace(root.getLocation().getStackTrace());
                    Log.e(TAG, "", leak);
                }

                removeViewLocked(i, false);
            }
        }
    }
}
```

`core/java/android/view/WindowManagerGlobal.java`:529-549。

走读。按 token 匹配本 Activity 名下全部窗口（豁免保留的那一个），逐个构造 WindowLeaked 异常（搬入 ViewRootImpl 创建时抓的现场栈）、记错误日志、removeViewLocked 补关。这就是 logcat 里 has leaked window 的来源：Dialog 或 PopupWindow 在 Activity 销毁时还没 dismiss，系统帮你关并打印添加现场栈。

## 3.2 窗口为什么需要 Activity 令牌

WindowManager.LayoutParams.token 是窗口归属的凭证。Activity 的窗口用 Activity 令牌（Activity.attach 时由系统下发，见 03 篇），系统据此把窗口挂到对应任务栈。Application Context 没有 Activity 令牌（getActivityToken 返回 null，见 `core/java/android/app/ContextImpl.java`:3744-3746），用它建 Dialog 添加窗口时系统侧拒绝（token null is not valid）。这是 Dialog 必须用 Activity Context 的根本原因，不是风格偏好。

# 4. 典型泄漏场景与源码机理

## 4.1 Toast 持 Context

```java
public Toast(@NonNull Context context, @Nullable Looper looper) {
    mContext = context;
    mToken = new Binder();
    looper = getLooper(looper);
    mHandler = new Handler(looper);
    mCallbacks = new ArrayList<>();
    mTN = new TN(context, context.getPackageName(), mToken,
            mCallbacks, looper);
    ...
}
```

`core/java/android/widget/Toast.java`:172-184。

Toast 的 mContext 与 TN 都持有传入的 Context。show 时经 INotificationManager.enqueueToast 把 TN（ITransientNotification.Stub）交给系统，系统按队列调度显示。Toast 的显示时长（LENGTH_SHORT 约 2 秒、LENGTH_LONG 约 3.5 秒）内 TN 存活，若传入 Activity Context，这段时间 Activity 被攥住。通常 Toast 短暂不构成严重泄漏，但自定义 Toast 持 View 而 View 持 Activity 时，链更长。建议用 Application Context 建 Toast（文本 Toast 不需要 Activity 令牌）。

## 4.2 Dialog 持 Activity Context

```java
Dialog(@UiContext @NonNull Context context, @StyleRes int themeResId,
        boolean createContextThemeWrapper) {
    if (createContextThemeWrapper) {
        if (themeResId == Resources.ID_NULL) {
            final TypedValue outValue = new TypedValue();
            context.getTheme().resolveAttribute(R.attr.dialogTheme, outValue, true);
            themeResId = outValue.resourceId;
        }
        mContext = new ContextThemeWrapper(context, themeResId);
    } else {
        mContext = context;
    }

    mWindowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);

    final Window w = new PhoneWindow(mContext);
    mWindow = w;
    w.setCallback(this);
    ...
}
```

`core/java/android/app/Dialog.java`:205-233。

Dialog 构造即把传入 Context 包成 ContextThemeWrapper 存 mContext，并新建 PhoneWindow(mContext)。Dialog 必须用 Activity Context（参数标注 @UiContext）：窗口需要 Activity 令牌（3.2 节）。泄漏场景：Dialog 未 dismiss 而 Activity 先销毁，WindowLeaked 审计补关（3.1 节）；或 Dialog 被长寿命对象持有（如静态字段），Activity 无法回收。解法：Activity onDestroy 前 dismiss 所有 Dialog，不要用静态字段持 Dialog。

## 4.3 WebView 持 Activity Context

```java
protected WebView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr,
        int defStyleRes, @Nullable Map<String, Object> javaScriptInterfaces,
        boolean privateBrowsing) {
    super(context, attrs, defStyleAttr, defStyleRes);
    ...
    if (context == null) {
        throw new IllegalArgumentException("Invalid context argument");
    }
    if (mWebViewThread == null) {
        throw new RuntimeException(
            "WebView cannot be initialized on a thread that has no Looper.");
    }
    sEnforceThreadChecking = context.getApplicationInfo().targetSdkVersion >=
            Build.VERSION_CODES.JELLY_BEAN_MR2;
    checkThread();

    ensureProviderCreated();
    mProvider.init(javaScriptInterfaces, privateBrowsing);
    ...
}
```

`core/java/android/webkit/WebView.java`:439-467。

WebView 经 super(context,...) 把 Context 存入 View 的 mContext，ensureProviderCreated 建的 provider 也持 Context。WebView 需要 Activity Context：文件选择器、全屏视频等弹窗需要窗口令牌。WebView 是重量级对象（native 渲染器、JS 引擎），泄漏代价大。解法：Activity onDestroy 时先把 WebView 从父布局移除、调 destroy 释放 native 资源，再置空引用；不要把 WebView 放静态字段或跨 Activity 复用同一实例。

## 4.4 静态单例持 Activity Context

典型反模式：

```java
public class Manager {
    private static Manager sInstance;
    private Context mContext;
    public static Manager getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new Manager(context);
        }
        return sInstance;
    }
    private Manager(Context context) { mContext = context; }
}
```

sInstance 与进程同寿，mContext 若是 Activity Context，第一个调用 getInstance 的 Activity 永远无法回收。这是最常见的 Context 泄漏。解法：单例只持 Application Context（context.getApplicationContext()），需要 Activity 上下文的方法按参数传入而非缓存。

## 4.5 Handler 与 Runnable 隐式持 Activity

非静态内部类 Handler 隐式持外部 Activity 引用。若 Handler 发了延迟消息（postDelayed）而 Activity 在消息执行前销毁，消息队列攥着 Handler、Handler 攥着 Activity，直到消息执行才释放。匿名 Runnable 同理（捕获外部 this）。解法：用静态内部类 Handler 加 WeakReference 持 Activity，Activity onDestroy 时 removeCallbacksAndMessages(null) 清空消息。

## 4.6 注册未注销

registerReceiver 与 bindService 后未对称注销，Context 销毁时 removeContextRegistrations 补注销并打印 has leaked IntentReceiver / has leaked ServiceConnection（08 篇 6.2 节）。泄漏期间接收器仍收广播、连接仍持服务 binder，可能攥着已销毁 Activity。解法：onDestroy 对称调 unregisterReceiver / unbindService。

# 5. ApplicationContext 与 ActivityContext 的选择

选择依据是是否需要 UI 令牌与主题。

| 场景 | 推荐 Context | 原因 |
| --- | --- | --- |
| 单例、长寿命对象 | Application | 与进程同寿，不泄漏 Activity |
| Toast（文本） | Application | 不需要窗口令牌 |
| Dialog、PopupWindow | Activity | 需要 Activity 令牌挂窗口 |
| WebView | Activity | 弹窗需要窗口令牌 |
| LayoutInflater inflate UI | Activity | 需要 Activity 主题与令牌 |
| 资源访问（无 UI） | Application | 资源与进程绑定即可 |
| startActivity（非 Activity 处） | Application + NEW_TASK | 无令牌须新建任务（08 篇 2.1 节） |
| 数据库、SP、文件 | Application | 存储与进程绑定，不依赖 UI |

getApplicationContext 返回 Application 对象本身（见 02 篇），它经 ContextWrapper 委托到自己的 ContextImpl，资源、存储、PackageManager 能力与 Activity Context 一致，差别只在 UI 令牌与主题。所以纯数据操作用 Application Context 既安全又够用。

# 6. 实战问题

## 6.1 怎么定位 Context 泄漏

LeakCanary 监控 Activity onDestroy 后是否被回收，未回收则 dump 引用链指认攥住 Activity 的 GC Root。系统侧日志也有线索：has leaked window（窗口未关）、has leaked IntentReceiver / ServiceConnection（注册未注销）都带创建现场栈。

## 6.2 Application Context 能 inflate 布局吗

能 inflate 但缺 Activity 主题， inflate 出的 View 用默认主题而非 Activity 主题，且后续若把这个 View 加到 Activity 窗口可能因令牌问题出错。inflate UI 应使用 Activity Context（或 LayoutInflater.from(activity)）。

## 6.3 getApplicationContext 与 getBaseContext 的区别

getApplicationContext 返回 Application 对象（进程级），getBaseContext 返回 ContextWrapper 包装的 ContextImpl（当前组件级）。Activity 的 getBaseContext 是它的 ContextImpl，getApplicationContext 是 Application。两者资源能力相近但生命周期与令牌不同。

## 6.4 为什么 Dialog 用 Application Context 崩溃

Application Context 无 Activity 令牌，添加窗口时系统侧拒绝（token null is not valid，3.2 节）。Dialog 构造参数标注 @UiContext 正是此意。

# 7. 本篇小结

Context 泄漏的本质是生命周期错配：长寿命对象攥住短寿命的 Activity Context，拖着整棵 View 树无法回收。框架在组件销毁时双重兜底：WindowManagerGlobal.closeAll 按令牌补关泄漏窗口（WindowLeaked 审计），ContextImpl.scheduleFinalCleanup → performFinalCleanup → removeContextRegistrations 补注销泄漏注册。WindowContext 无生命周期须主动 destroy。典型泄漏：Toast/Dialog/WebView 持 Activity Context 未释放、静态单例缓存 Activity Context、非静态 Handler 延迟消息、注册未注销。选择原则：单例与纯数据操作用 Application Context，需要 UI 令牌与主题的（Dialog、WebView、inflate）用 Activity Context。