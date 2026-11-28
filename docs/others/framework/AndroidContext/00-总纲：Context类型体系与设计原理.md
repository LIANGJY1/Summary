# 0. 总纲：Context 类型体系与设计原理

本系列以 AOSP 13（本仓基线）源码为据，把 Context 从类型体系、创建流程、与四大组件及系统服务的协作、资源与存储、组件启动 IPC，到内存泄漏实战与面试问题全集，逐层展开。本篇是总纲，回答三个问题：Context 解决什么问题，它的类型体系为什么长成这样，后续各篇如何分工。

源码路径约定：本篇及后续各篇引用的源码路径均相对 `frameworks/base/`，例如 `core/java/android/app/ContextImpl.java`:223 指 `frameworks/base/core/java/android/app/ContextImpl.java` 第 223 行。引文只取 AOSP 原始行，本仓批注行不进入引文；节选以 ... 标示。

# 1. Context 解决什么问题

## 1.1 一个组件需要知道什么

一个 Activity 要显示界面，它需要知道：自己的界面资源在哪个 APK 里、当前屏幕密度和语言是什么、主题用哪一套、窗口挂在哪块显示屏上。一个 Service 要读写配置，它需要知道：自己的私有数据目录在哪、SharedPreferences 文件落在哪个路径。任何组件要启动另一个组件，它需要知道：以谁的身份向系统_server_发起请求、请求挂在哪个任务栈上。

这些信息有一个共同点：它们不属于组件自身的业务逻辑，而属于组件所处的运行环境。Android 把这份运行环境抽象成一个对象，就是 Context。Context 的类注释开宗明义：

```java
/**
 * Interface to global information about an application environment.  This is
 * an abstract class whose implementation is provided by
 * the Android system.  It
 * allows access to application-specific resources and classes, as well as
 * up-calls for application-level operations such as launching activities,
 * broadcasting and receiving intents, etc.
 */
public abstract class Context {
```

`core/java/android/content/Context.java`:109-120。

逐句走读。Interface to global information about an application environment：Context 是应用环境全局信息的接口，注意它自称 interface 但实际是 abstract class，这个措辞差异在 1.2 节解释。whose implementation is provided by the Android system：实现由系统提供，应用拿到的永远是系统造好的实例，应用自己 new 不出一个可用的 Context。allows access to application-specific resources and classes：向下访问资源与类加载器。up-calls for application-level operations such as launching activities, broadcasting and receiving intents：向上发起组件级操作，启动 Activity、发送广播、接收 Intent。

一个定义，两个方向：向下读环境（资源、类、包信息、存储路径），向上做操作（启动组件、注册接收器、绑定服务）。Context 的全部 API 都可以归入这两个方向之一。

## 1.2 为什么是抽象类而不是接口

Context 声明为 abstract class 而非 interface，有三个具体原因，每个都能在源码里找到对应物。

第一，它携带常量与注解定义。文件创建模式、绑定标志、广播接收器导出标志都以静态常量形式定义在 Context 上：

```java
public static final int MODE_PRIVATE = 0x0000;
...
public static final int BIND_AUTO_CREATE = 0x0001;
...
public static final int RECEIVER_EXPORTED = 0x2;
...
public static final int RECEIVER_NOT_EXPORTED = 0x4;
```

`core/java/android/content/Context.java`:176、311、601、615。

这些常量是 API 契约的一部分：bindService 的 flags 参数收 BIND_ 前缀常量，registerReceiver 的 flags 参数收 RECEIVER_ 前缀常量。抽象类允许常量与抽象方法共存于同一类型，接口在 Java 8 之前做不到这一点，而 Context 的设计早于 Java 8 进入 Android。

第二，它需要非抽象的公共逻辑。Context 并非全部方法都是抽象的，例如按 Class 获取系统服务的泛型方法有默认实现，直接委托给按名字获取的抽象方法：

```java
public final @Nullable <T> T getSystemService(@NonNull Class<T> serviceClass) {
    // Because subclasses may override getSystemService(String) we cannot
    // perform a lookup by class alone.  We must first map the class to its
    // service name then invoke the string-based method.
    String serviceName = getSystemServiceName(serviceClass);
    return serviceName != null ? (T)getSystemService(serviceName) : null;
}
```

`core/java/android/content/Context.java`:4279-4285。

注释说明了为什么不能按 Class 直接查表：子类可能覆写 getSystemService(String)，所以必须先映射到名字再走字符串版，保证覆写生效。这段逻辑放在抽象类里，所有子类自动继承。

第三，历史兼容。Context 自 API 1 存在，早期 Android 的 Java 语言 level 不支持接口默认方法，抽象类是唯一能同时提供契约与部分实现的形态。

全类共 133 个 public abstract 方法（按 public abstract 关键字计数），覆盖资源、包信息、存储、组件操作、权限检查、派生上下文六大族。这 133 个抽象方法就是 Context 契约的完整边界：系统承诺提供这些能力，应用只能消费这些能力。

## 1.3 四问：Context 机制的完整回答

按本仓机制讲解的四问标准收拢本节。

规则是什么：应用组件不直接持有运行环境，而是持有一个 Context 引用，一切环境读取与组件操作都经它转发。

谁在什么时机设置：Context 实例由系统在组件创建前造好。Application 的 Context 在进程绑定阶段由 LoadedApk.makeApplication 创建（见 01 篇），Activity 的 Context 在 performLaunchActivity 里由 createBaseContextForActivity 创建（见 03 篇），Service 的 Context 在 handleCreateService 里创建（见 03 篇）。组件代码执行时，Context 已经装配完毕。

代码里怎么执行：组件继承 ContextWrapper，内部持 mBase 指向 ContextImpl，所有调用沿 mBase 委托到 ContextImpl 的具体实现（见第 2 节）。

生效与不生效的后果：生效时，组件无需知道资源路径、binder 句柄、任务栈令牌从何而来，Context 替它备好；不生效时（例如在 attachBaseContext 之前调用任何 Context 方法），mBase 为 null，直接 NullPointerException。这就是为什么 Application 子类不能在构造器里调 getSharedPreferences：构造器执行时 attach 尚未发生。

# 2. 三层类型体系：契约、实现、装饰

## 2.1 体系总览

Context 的类型体系由三层构成，各司一职：

- Context：抽象契约层，定义 133 个抽象方法与全部常量，不存任何状态。
- ContextImpl：唯一实现层，包级私有，持有全部真实状态（LoadedApk、Resources、ActivityThread、令牌、用户、缓存），应用代码无法继承它。
- ContextWrapper：装饰基类，持 mBase 指向另一个 Context，默认全部转发，子类覆写个别方法即可特化行为。

三层的分工用一句话概括：Context 定契约，ContextImpl 出实现，ContextWrapper 供扩展。

## 2.2 ContextImpl：包级私有的唯一实现

ContextImpl 的类声明没有 public 修饰符：

```java
class ContextImpl extends Context {
```

`core/java/android/app/ContextImpl.java`:223。

包级私有意味着 android.app 包之外的任何类（包括所有应用代码）都无法继承 ContextImpl，也无法直接引用它的类型。应用能拿到的 Context 实现只有系统造好的实例，不能自造、不能改写。这是框架对实现层的封闭：契约公开，实现封闭。

ContextImpl 持有的核心状态字段：

```java
@UnsupportedAppUsage
final @NonNull ActivityThread mMainThread;
@UnsupportedAppUsage
final @NonNull LoadedApk mPackageInfo;
@UnsupportedAppUsage
private @Nullable ClassLoader mClassLoader;
...
private final @Nullable IBinder mToken;

private final @NonNull UserHandle mUser;

@UnsupportedAppUsage
private final ApplicationContentResolver mContentResolver;

@UnsupportedAppUsage
private final String mBasePackageName;
@UnsupportedAppUsage(maxTargetSdk = Build.VERSION_CODES.P, trackingBug = 115609023)
private final String mOpPackageName;
...
private final @NonNull ResourcesManager mResourcesManager;
@UnsupportedAppUsage
private @NonNull Resources mResources;
private @Nullable Display mDisplay; // may be null if invalid display or not initialized yet.
```

`core/java/android/app/ContextImpl.java`:244-274。

逐字段走读。mMainThread：本进程的主线程对象 ActivityThread，主线程 Looper、Handler、Instrumentation 都从它取，全进程所有 Context 共用同一个。mPackageInfo：本包的 LoadedApk，包名、ApplicationInfo、ClassLoader、Resources、Application 实例都挂在它上面，是包级信息的唯一持有者。mClassLoader：可覆写的类加载器，为 null 时回落 mPackageInfo 的加载器。mToken：窗口令牌，Activity 上下文里是 ActivityRecord 的 binder 凭据，窗口上下文里是 WindowToken 的凭据，应用上下文里为 null。mUser：本上下文归属的用户，多用户场景下同一应用在不同用户下有不同的 Context。mContentResolver：内容解析器，每个 ContextImpl 各持一份，但底层 provider 句柄缓存共享于 ActivityThread（见 07 篇）。mBasePackageName 与 mOpPackageName：双包名，前者报身份，后者报操作归因，差异在 2.6 节展开。mResourcesManager 与 mResources：资源管理器全局单例与本上下文的资源对象。mDisplay：关联的显示屏，非 UI 上下文为 null。

这些字段全部 final 或构造后定型，ContextImpl 的状态在构造时一次性装配，运行期只有缓存类字段（主题、包管理器、目录、服务缓存）懒初始化。

## 2.3 ContextWrapper：装饰基类

ContextWrapper 的类注释直接说明设计意图：

```java
/**
 * Proxying implementation of Context that simply delegates all of its calls to
 * another Context.  Can be subclassed to modify behavior without changing
 * the original Context.
 */
public class ContextWrapper extends Context {
    @UnsupportedAppUsage
    Context mBase;
```

`core/java/android/content/ContextWrapper.java`:65-73。

Proxying implementation：代理实现，全部调用委托给另一个 Context。Can be subclassed to modify behavior without changing the original Context：子类化即可修改行为，无需改动原 Context。这就是装饰器模式的标准定义：持有被装饰对象的引用，默认转发，选择性覆写。

mBase 的装配有且只有两条路径。第一条是构造器传入：

```java
public ContextWrapper(Context base) {
    mBase = base;
}
```

`core/java/android/content/ContextWrapper.java`:91-93。

第二条是 attachBaseContext 延迟绑定：

```java
protected void attachBaseContext(Context base) {
    if (mBase != null) {
        throw new IllegalStateException("Base context already set");
    }
    mBase = base;
}
```

`core/java/android/content/ContextWrapper.java`:103-108。

走读。mBase != null 即抛 IllegalStateException：base context 只能设置一次。这个一次性约束是框架纪律：组件的 Context 在 attach 时定型，此后不可替换。Application、Activity、Service 都走这条路径，因为它们的实例由反射先构造（此时无 Context 可传），再由框架调 attach 补上。ContextThemeWrapper 的空壳构造器 super(null) 也是为此预留：先造壳，后挂底。

读取 base 的公开入口：

```java
public Context getBaseContext() {
    return mBase;
}
```

`core/java/android/content/ContextWrapper.java`:114-116。

委托的样貌，以四个最常用的方法为例：

```java
@Override
public AssetManager getAssets() {
    return mBase.getAssets();
}

@Override
public Resources getResources() {
    return mBase.getResources();
}

@Override
public PackageManager getPackageManager() {
    return mBase.getPackageManager();
}
...
@Override
public Context getApplicationContext() {
    return mBase.getApplicationContext();
}
```

`core/java/android/content/ContextWrapper.java`:118-122、124-128、130-134、154-158。

每个方法体只有一行：转发给 mBase。ContextWrapper 自身不存任何环境状态，它的全部价值在于给子类一个可覆写的拦截点。Activity 覆写了 getResources 吗？没有，它继承 ContextThemeWrapper 的覆写（见 2.5 节）。Application 覆写了什么？它覆写 registerComponentCallbacks 把回调收进自己的控制器（见 02 篇）。覆写谁，谁就生效，其余照旧转发，这就是装饰器的扩展方式。

## 2.4 getImpl：沿包装链下钻到实现

框架内部经常需要从任意 Context 拿到 ContextImpl，入口是 getImpl：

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

`core/java/android/app/ContextImpl.java`:408-415。

逐行走读。while 条件两段：当前对象是 ContextWrapper，且它的 baseContext 非 null。满足就下钻一层，把 context 替换为 base。循环终止时，context 要么不是 ContextWrapper（即 ContextImpl 本身），要么是 base 为 null 的空壳（此时强转抛 ClassCastException，但正常流程不会出现）。最后强转 ContextImpl 返回。

这个循环揭示了一个关键事实：包装链可以多层嵌套。一个 Activity 的完整链条是 Activity（ContextThemeWrapper）→ ContextImpl，两层；一个用 ContextThemeWrapper 包过的 Dialog 上下文是 ContextThemeWrapper → Activity → ContextImpl，三层。getImpl 不关心中间有几层装饰，只认链底的 ContextImpl。Application.attach 里就用它掏 LoadedApk：

```java
/* package */ final void attach(Context context) {
    attachBaseContext(context);
    mLoadedApk = ContextImpl.getImpl(context).mPackageInfo;
}
```

`core/java/android/app/Application.java`:425-428。

先挂 base，再沿链下钻取 mPackageInfo 存为 mLoadedApk。Application 从此持有包信息的直接引用，不必每次走 getImpl。

## 2.5 完整继承树

把全部相关类型的继承关系列出，每个节点附声明出处：

```text
Context（抽象契约，content/Context.java:120）
├── ContextImpl（唯一实现，包级私有，app/ContextImpl.java:223）
└── ContextWrapper（装饰基类，content/ContextWrapper.java:71）
    ├── Application（app/Application.java:57）
    ├── Service（app/Service.java:315）
    ├── ContextThemeWrapper（view/ContextThemeWrapper.java:40）
    │   └── Activity（app/Activity.java:752）
    └── ReceiverRestrictedContext（app/ContextImpl.java:125，包级私有）
```

声明原文核对。Application：

```java
public class Application extends ContextWrapper implements ComponentCallbacks2 {
```

`core/java/android/app/Application.java`:57。

Service：

```java
public abstract class Service extends ContextWrapper implements ComponentCallbacks2,
        ContentCaptureManager.ContentCaptureClient {
```

`core/java/android/app/Service.java`:315-316。

Activity：

```java
public class Activity extends ContextThemeWrapper
        implements LayoutInflater.Factory2,
        Window.Callback, KeyEvent.Callback,
        OnCreateContextMenuListener, ComponentCallbacks2,
        Window.OnWindowDismissedCallback,
```

`core/java/android/app/Activity.java`:752-756。

ContextThemeWrapper：

```java
public class ContextThemeWrapper extends ContextWrapper {
```

`core/java/android/view/ContextThemeWrapper.java`:40。

两个重要事实从这棵树读出。

第一，Activity 不是直接继承 ContextWrapper，而是经 ContextThemeWrapper 多了一层。原因：Activity 需要独立主题。ContextThemeWrapper 覆写了 getResources、getTheme、setTheme、getSystemService 四个方法，把主题与布局加载器从 base 上下文里隔离出来（见 06 篇）。Application 和 Service 不需要独立主题，直接继承 ContextWrapper。

第二，BroadcastReceiver 和 ContentProvider 不在这棵树上。BroadcastReceiver 是普通抽象类：

```java
public abstract class BroadcastReceiver {
```

`core/java/android/content/BroadcastReceiver.java`:52。

ContentProvider 实现 ContentInterface 与 ComponentCallbacks2，不继承 Context：

```java
public abstract class ContentProvider implements ContentInterface, ComponentCallbacks2 {
```

`core/java/android/content/ContentProvider.java`:123。

它们不是 Context，但需要 Context 来工作。BroadcastReceiver 的 onReceive 第一个参数就是系统传入的 Context（一个 ReceiverRestrictedContext，见 03 篇）；ContentProvider 通过 getContext() 拿到 attachInfo 时绑定的 Context。为什么这样设计？因为 Receiver 和 Provider 的生命周期模型与 Activity/Service 不同：Receiver 是一次性回调对象，Provider 是常驻组件但由系统管理生命周期，它们不需要也不应该拥有 Context 的全部能力（例如 Receiver 不允许 bindService）。把 Context 作为参数传入而非继承，恰好实现了能力限制（见 03 篇 ReceiverRestrictedContext）。

## 2.6 双包名与操作归因

ContextImpl 有两个包名字段，初看冗余，实则各有用途：

```java
@UnsupportedAppUsage
private final String mBasePackageName;
@UnsupportedAppUsage(maxTargetSdk = Build.VERSION_CODES.P, trackingBug = 115609023)
private final String mOpPackageName;
```

`core/java/android/app/ContextImpl.java`:264-267。

mBasePackageName 是身份包名：这个 Context 属于哪个包，getPackageName 返回它。mOpPackageName 是操作归因包名：app ops（应用操作记账系统）按哪个包名记录敏感操作。正常情况下两者相同，差异出现在系统组件被加载进其他进程时。构造器里的判定：

```java
mBasePackageName = packageInfo.mPackageName;
ApplicationInfo ainfo = packageInfo.getApplicationInfo();
if (ainfo.uid == Process.SYSTEM_UID && ainfo.uid != Process.myUid()) {
    // Special case: system components allow themselves to be loaded in to other
    // processes.  For purposes of app ops, we must then consider the context as
    // belonging to the package of this process, not the system itself, otherwise
    // the package+uid verifications in app ops will fail.
    opPackageName = ActivityThread.currentPackageName();
} else {
    opPackageName = mBasePackageName;
}
```

`core/java/android/app/ContextImpl.java`:3652-3663。

走读。条件 ainfo.uid == SYSTEM_UID 且 ainfo.uid != myUid()：包属于系统（uid 1000），但当前进程不是系统进程。典型场景：系统 shared library 被应用进程加载。此时若 opPackageName 仍报 android 包名，app ops 校验包名+uid 配对时会失败（android 包名配不上应用 uid），所以改报宿主进程的包名。注释直言 otherwise the package+uid verifications in app ops will fail。

getOpPackageName 是隐藏 API，应用代码用 getPackageName 即可；理解双包名的意义在于读懂权限检查与 app ops 相关源码时不被两个包名绕晕。

## 2.7 五档上下文类型与能力边界

ContextImpl 用 mContextType 字段把上下文分为五档：

```java
private static final int CONTEXT_TYPE_NON_UI = 0;
...
private static final int CONTEXT_TYPE_DISPLAY_CONTEXT = 1;
...
private static final int CONTEXT_TYPE_ACTIVITY = 2;
...
private static final int CONTEXT_TYPE_WINDOW_CONTEXT = 3;
...
private static final int CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI = 4;
```

`core/java/android/app/ContextImpl.java`:314、320、325、330、338。

各档含义按源码注释：NON_UI 不关联 Display，不能正确处理 UI 组件；DISPLAY_CONTEXT 关联 Display 但不接收配置变化；ACTIVITY 是 Activity 或其派生；WINDOW_CONTEXT 是 WindowContext 或其派生；SYSTEM_OR_SYSTEM_UI 是系统上下文或 SystemUI 用的上下文。

分档的实际作用在 isUiContext：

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

`core/java/android/app/ContextImpl.java`:2458-2471。

只有 Activity、WindowContext、系统/系统UI 三档算 UI 上下文。DisplayContext 不算，因为它虽然关联了 Display，但配置被覆写后不再随屏幕变化更新（见 06 篇 createDisplayContext）。

isUiContext 的消费点在 getSystemService：

```java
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

走读。vmIncorrectContextUseEnabled 是 StrictMode 的 VM 策略开关，应用可开启。开启后，从非 UI 上下文获取 WINDOW_SERVICE 会触发 StrictMode 违规报告并打错误日志。注意它不抛异常、不阻断返回，只是报告：这是诊断机制而非强制门禁。错误消息给出了正确做法：用 Activity 或 createWindowContext 创建的上下文。

为什么 WindowManager 必须绑 UI 上下文？因为 WindowManagerImpl 构造时接收 ContextImpl，从中取 Display 与窗口令牌，决定窗口挂在哪块屏、哪个窗口容器下。Application 上下文没有 Display 也没有令牌，拿到的 WindowManager 无法正确放置窗口。这条规则在 05 篇展开。

## 2.8 mOuterContext：实现体与包装者的双向引用

ContextImpl 有一个看似奇怪的字段：

```java
@UnsupportedAppUsage
private Context mOuterContext;
```

`core/java/android/app/ContextImpl.java`:291-292。

构造器里初始化为 this：

```java
mOuterContext = this;
```

`core/java/android/app/ContextImpl.java`:3611。

组件装配完成后，框架调 setOuterContext 把它指向真正的包装者：

```java
final void setOuterContext(@NonNull Context context) {
    mOuterContext = context;
}
...
final Context getOuterContext() {
    return mOuterContext;
}
```

`core/java/android/app/ContextImpl.java`:3730-3732、3736-3738。

为什么需要这个反向引用？因为系统侧需要知道调用者是谁，而调用者的身份是 Activity（或 Application、Service），不是 ContextImpl。以 startActivity 为例：

```java
mMainThread.getInstrumentation().execStartActivity(
        getOuterContext(), mMainThread.getApplicationThread(), null,
        (Activity) null, intent, -1, options);
```

`core/java/android/app/ContextImpl.java`:1278-1280。

execStartActivity 的第一个参数是 getOuterContext()：把 Activity 本身传给 Instrumentation，后者再传给 ATMS，系统侧据此知道是哪个 Activity 发起的启动，用于任务栈归属与转场动画。若传 this（ContextImpl），系统侧拿到的就不是组件身份。

setOuterContext 的调用点遍布组件创建流程：LoadedApk.makeApplicationInner 里 appContext.setOuterContext(app)（`core/java/android/app/LoadedApk.java`:1633），performLaunchActivity 里 appContext.setOuterContext(activity)（`core/java/android/app/ActivityThread.java`:4014），handleCreateService 里 context.setOuterContext(service)（`core/java/android/app/ActivityThread.java`:4991）。每处都在 attach 之前调用，保证组件代码执行时 getOuterContext 已指向正确对象。

# 3. Context 的四大能力域

133 个抽象方法按职责归入四大能力域，每个域对应后续一篇或数篇展开。

## 3.1 资源与类加载域

getResources、getAssets、getTheme、setTheme、getClassLoader、getPackageName、getApplicationInfo、getPackageResourcePath、getPackageCodePath。这一域回答：我的资源在哪、长什么样、用什么类加载器。ContextImpl 把资源委托给 ResourcesManager 与 LoadedApk，主题自持懒初始化。详见 06 篇。

## 3.2 系统服务域

getSystemService(String)、getSystemService(Class)、getSystemServiceName。这一域回答：我怎么拿到 WindowManager、ActivityManager、PowerManager 等系统服务的客户端代理。ContextImpl 转发给 SystemServiceRegistry，后者按名字查 fetcher 工厂，按上下文缓存实例。详见 05 篇。PackageManager 虽然也经 getSystemService 可获取，但 ContextImpl 为它单设了 getPackageManager 入口与 mPackageManager 缓存，详见 04 篇。

## 3.3 存储域

getFilesDir、getCacheDir、getSharedPreferences、openFileInput、openFileOutput、getDatabasePath、getDataDir、getExternalFilesDir、getNoBackupFilesDir、getCodeCacheDir，以及设备保护存储与凭证保护存储的派生上下文。这一域回答：我的私有文件落在哪、配置怎么读写、数据库怎么打开。ContextImpl 在 mSync 锁内懒建目录，SharedPreferences 走进程级双层缓存。详见 07 篇。

## 3.4 组件操作域

startActivity、startService、bindService、sendBroadcast、registerReceiver、unregisterReceiver、startIntentSender、getContentResolver。这一域回答：我怎么启动别的组件、怎么发广播、怎么访问 ContentProvider。ContextImpl 把 Activity 启动交给 Instrumentation，把 Service 与广播交给 AMS binder，把 Provider 访问交给 ApplicationContentResolver。详见 08 篇。

# 4. 系列导航

本系列共 11 篇，按依赖顺序排列：

- 00 总纲（本篇）：类型体系、设计原理、能力域划分。
- 01 ContextImpl 创建全流程：handleBindApplication、LoadedApk、createAppContext/createActivityContext、构造器逐字段装配。
- 02 ApplicationContext 与 Application 生命周期：getApplicationContext 的返回链、Application 的创建防重、attachBaseContext 与 onCreate 时序、多进程下的 Application。
- 03 Context 与四大组件协作：Activity.attach、Service.attach、ReceiverRestrictedContext、ContentProvider.attachInfo，每个组件拿到什么样的 Context、为什么。
- 04 Context 与 PackageManager：ApplicationPackageManager 的创建与缓存、IPackageManager binder 通道、getPackageInfo 等典型调用的跨进程路径。
- 05 Context 与系统服务：SystemServiceRegistry 三张表、CachedServiceFetcher 四态闸门仲裁、StaticServiceFetcher 进程单例、UI 上下文门禁。
- 06 Context 与资源系统：ResourcesManager、ResourcesImpl、AssetManager 的关系，主题装配，createConfigurationContext/createDisplayContext/createWindowContext 派生族。
- 07 Context 与存储：目录懒建、SharedPreferences 双跳缓存与加载写回、数据库路径、ApplicationContentResolver 与 provider 句柄缓存。
- 08 Context 与组件启动 IPC：startActivity 经 Instrumentation 到 ATMS、bindService 的 ServiceConnection 换桩、sendBroadcast 的参数编组、NEW_TASK 强制规则。
- 09 Context 实战与内存泄漏：泄漏的生命周期错配本质、Context 销毁清理链（scheduleFinalCleanup/removeContextRegistrations）、窗口泄漏审计、Dialog/Toast/WebView 的 Context 选择与泄漏机理、Application 与 Activity Context 选择表。
- 10 面试题与实战场景全集：按主题组织的全部问题与源码级答案，每题指向本系列对应章节。

阅读建议：先读本篇建立类型体系全景，再按 01→02→03 顺序读创建与装配链（这三篇回答 Context 从哪来），然后按兴趣读 04~08 的能力域展开，最后读 09~10 的实战与面试收拢。

# 5. 本篇小结

Context 是应用运行环境的抽象，契约为抽象类（133 个抽象方法加常量），实现为包级私有的 ContextImpl（封闭不可继承），扩展走 ContextWrapper 装饰链（mBase 一次性绑定，默认全转发，覆写即特化）。Activity 经 ContextThemeWrapper 多一层主题隔离，Application 与 Service 直接继承 ContextWrapper，BroadcastReceiver 与 ContentProvider 不是 Context 而是 Context 的消费者。mOuterContext 让实现体反向持有组件身份，供系统侧识别调用者。五档上下文类型划定能力边界，UI 服务只能从 UI 上下文获取。双包名分离身份与操作归因，解决系统组件跨进程加载的 app ops 校验。四大能力域（资源、服务、存储、组件操作）构成后续各篇的展开骨架。