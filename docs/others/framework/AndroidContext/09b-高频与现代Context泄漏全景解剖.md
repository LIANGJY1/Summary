# 09b. 高频与现代 Context 泄漏场景剖析（12 类）

以下按工程发生频率与隐蔽程度，逐一拆解 12 类 Context 内存泄漏场景的 GC Root 引用链、源码机理与修复方案。

---

## 1. 静态单例、工具类及 `View.getContext()` 隐式传递

- **错误写法**：
  ```java
  public class AppHelper {
      private static AppHelper sInstance;
      private final Context mContext;
      public static AppHelper getInstance(Context ctx) {
          if (sInstance == null) sInstance = new AppHelper(ctx);
          return sInstance;
      }
      private AppHelper(Context ctx) { mContext = ctx; }
  }
  ```
  常见隐蔽形态为向单例传入 `view.getContext()` 或 `dialog.getContext()`。两者实际返回创建该控件的 `Activity`（或外层包装 `Activity` 的 `ContextThemeWrapper` / `TintContextWrapper`）。
- **引用链**：`AppHelper.sInstance`（Static）→ `mContext` → `(ContextThemeWrapper →) Activity` → `DecorView` 视图层级。
- **修复方案**：单例构造器内强制调用 `ctx.getApplicationContext()`；依赖 UI 主题或窗口令牌的操作仅以方法局部变量传入 `Activity`，禁止持久化为成员字段。

---

## 2. 非静态内部类 `Handler`、匿名 `Runnable` 与未终止线程

- **成因**：Java 非静态内部类与匿名内部类在编译期生成合成字段 `this$0`，隐式持有外层 `Activity` 强引用。当 `Handler.postDelayed()` 投递的延迟消息尚未到期，或后台工作线程尚未终止时，消息队列或线程栈帧持续阻止 `Activity` 回收。
- **引用链**：`Looper.sThreadLocal` → `Looper` → `MessageQueue` → `Message.target (Handler)` → `this$0 (Activity)`。
- **修复方案**：声明为 `static class` 并以 `WeakReference<Activity>` 引用宿主；在 `Activity.onDestroy()` 中执行 `mHandler.removeCallbacksAndMessages(null)`；后台任务统一纳入可取消的线程池或协程作用域管理。

---

## 3. Kotlin 协程（Coroutines）与 `Flow` 生命周期越界

- **成因**：
  1. 在 `Activity`/`Fragment` 中使用 `GlobalScope.launch` 或未绑定组件生命周期的自定义 `CoroutineScope`，挂起 Lambda 编译生成的 `Continuation` 状态机捕获 `this@Activity` 或控件引用，在网络 I/O 挂起期间持续维持强引用；
  2. 直接在 `lifecycleScope.launch` 中对热流（`StateFlow` / `SharedFlow`）调用 `collect`，组件进入后台或视图销毁后协程仍保持活跃挂起状态。
- **引用链**：调度器活跃线程 / `GlobalScope` → `Continuation` → 闭包捕获的 `Activity` / `View`。
- **修复方案**：`Activity` 绑定 `lifecycleScope`，`Fragment` 绑定 `viewLifecycleOwner.lifecycleScope`；收集热流统一嵌套 `repeatOnLifecycle(Lifecycle.State.STARTED)`，实现退后台自动取消与恢复重建。

---

## 4. `ViewModel` 误持与 `Fragment` 回退栈 `ViewBinding` 泄漏

- **`ViewModel` 生命周期跨度**：`ViewModel` 实例在配置变更（屏幕旋转、分屏尺寸调整）期间保持存活，生命周期长于单个 `Activity`。在 `ViewModel` 中直接引用 `Activity`、`View`、`Dialog` 或持有上下文的 `Adapter`，配置变更即触发旧 `Activity` 泄漏。需访问全局上下文时应使用 `AndroidViewModel` 获取 `Application`。
- **`Fragment` 回退栈视图泄漏**：通过 `FragmentTransaction.replace().addToBackStack()` 将 `Fragment A` 压入回退栈后，`Fragment A` 仅回调 `onDestroyView()` 而不触发 `onDestroy()`，实例继续由 `FragmentManager` 强引用持有。若成员字段 `binding`（`ViewBinding`）、`RecyclerView.Adapter` 或 `TabLayoutMediator` 未在 `onDestroyView()` 置空，整个已分离的视图树将持续滞留内存。
- **引用链**：`FragmentActivity` → `FragmentManager`（BackStack）→ `Fragment` → `binding.root (View)` → `mContext (Activity)`。
- **修复方案**：采用可空持有字段 `_binding`，在 `onDestroyView()` 中显式解绑 Adapter 并置 `_binding = null`。

---

## 5. 属性动画（`ValueAnimator` / `ObjectAnimator`）`ThreadLocal` 引用链

- **源码机理**：`ValueAnimator.start()` 将自身注册至线程级单例 `AnimationHandler`（`core/java/android/animation/ValueAnimator.java`:1992、`core/java/android/animation/AnimationHandler.java`:101-110）：
  ```java
  public final static ThreadLocal<AnimationHandler> sAnimatorHandler = new ThreadLocal<>();

  public static AnimationHandler getInstance() {
      if (sAnimatorHandler.get() == null) {
          sAnimatorHandler.set(new AnimationHandler());
      }
      return sAnimatorHandler.get();
  }
  ```
- **引用链**：主线程 `Thread.threadLocals` → `AnimationHandler.sAnimatorHandler` → `mAnimationCallbacks` → `ObjectAnimator` → `mTarget (View)` → `View.mContext (Activity)`。
- **高发条件**：配置了 `ValueAnimator.INFINITE` 无限循环的属性动画或帧动画，在页面销毁前未调用 `cancel()`，将导致动画永久驻留主线程 `AnimationHandler` 并持续消耗渲染资源。
- **修复方案**：在 `View.onDetachedFromWindow()` 或 `Activity.onDestroy()` 中调用 `animator.cancel()` 并移除监听器。

---

## 6. AIDL Binder `Stub` 跨进程内核级强引用

- **底层机理**：匿名内部类或非静态内部类 `new IMyCallback.Stub()` 隐式持有外层 `Activity`（`this$0`）。一旦该 `Stub` 经 Binder 传递给远端进程（如 `CarService` 或系统服务），只要对端进程仍持有对应的 `BpBinder` 代理，Linux 内核 Binder 驱动的引用计数机制就会通过 Native 层 **JNI Global Reference** 强引用本地 Java `Stub` 对象。即使本地主动置空 Java 引用，在远端释放代理前，`Stub` 与外层 `Activity` 均不可回收。
- **引用链**：内核 `binder_node` → JNI Global Ref → Java `Stub` → `this$0 (Activity)`。
- **修复方案**：将 `Stub` 实现为 `static class` + `WeakReference<Activity>`；宿主销毁时必须显式调用远端 `unregisterCallback()` 释放对端 `BpBinder`。

---

## 7. `Dialog`、`PopupWindow` 与 Android 11+ `Toast` 双轨机制

- **`Dialog` 与 `PopupWindow`**：`Dialog` 构造期将 `Activity` 包装为 `ContextThemeWrapper` 存入 `mContext`（`core/java/android/app/Dialog.java`:205-233）；`PopupWindow` 绑定父窗口 `IWindow` 令牌。宿主页销毁前未 `dismiss()` 将触发 `WindowLeaked`，被长生命周期对象持有则直接导致 `Activity` 泄漏。推荐改用 `DialogFragment` 托管。
- **`Toast` 在 Android 11+ 的双轨分叉**（`core/java/android/widget/Toast.java`:200-225）：
  ```java
  if (Compatibility.isChangeEnabled(CHANGE_TEXT_TOASTS_IN_THE_SYSTEM)) {
      if (mNextView != null) {
          // It's a custom toast
          service.enqueueToast(pkg, mToken, tn, mDuration, displayId);
      } else {
          // It's a text toast
          ITransientNotificationCallback callback =
                  new CallbackBinder(mCallbacks, mHandler);
          service.enqueueTextToast(pkg, mToken, mText, mDuration, displayId, callback);
      }
  }
  ```
  - **纯文本 `TextToast`**：交由 `SystemUI` 进程 `ToastUI` 渲染，不再传递持有应用 `View` 的 `TN`，但 `CallbackBinder` 与 `Toast.mContext` 在队列存活期（2–3.5s）仍引用传入的上下文；
  - **自定义 `CustomToast`**：仍通过 `enqueueToast` 将 `TN`（`ITransientNotification.Stub`）交给 `NMS`，且持有自定义 `View → Activity` 引用链。
  - **规范做法**：构造 `Toast` 一律传入 `context.getApplicationContext()`。

---

## 8. `WebView` 销毁时序与 `MutableContextWrapper` 复用池复位

- **底层开销**：`WebView`（`core/java/android/webkit/WebView.java`:439-467）在 Java 层持有 `Activity` 上下文，在 Native 层绑定 Chromium 渲染内核与 JS 引擎（JNI Global Reference）。
- **标准销毁顺序**：必须先将 `WebView` 从父容器移除，再调用 `destroy()`（若未移除即调用 `destroy()`，内部将跳过核心销毁逻辑）：
  ```java
  if (webView != null) {
      ViewParent parent = webView.getParent();
      if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(webView);
      webView.stopLoading();
      webView.getSettings().setJavaScriptEnabled(false);
      webView.clearHistory();
      webView.removeAllViews();
      webView.destroy();
  }
  ```
- **`MutableContextWrapper` 预热复用池规范**：使用静态缓存池预热 `WebView` 时，初始化传入 `new MutableContextWrapper(appContext)`；绑定页面时调用 `setBaseContext(activity)`；**回收归还缓存池前必须执行 `setBaseContext(appContext)` 解除对 `Activity` 的引用**，否则静态池将永久持有该 `Activity`。

---

## 9. `Application` 全局回调与系统服务监听器未反注册

- **高发接口**：`Application.registerActivityLifecycleCallbacks()`、`registerComponentCallbacks()`、`DisplayManager.registerDisplayListener()`、`SensorManager.registerListener()`、`LocationManager.requestLocationUpdates()`。
- **成因**：上述管理器均为进程级常驻对象或跨进程服务代理，未在组件销毁时对称调用 `unregister*` / `removeUpdates` 会直接维持对回调外部类的强引用。
- **修复方案**：严格遵循“注册与反注册在对称生命周期（`onCreate`/`onDestroy` 或 `onStart`/`onStop`）成对出现”，或结合 `DefaultLifecycleObserver` 自动解绑。

---

## 10. 存储与数据观察：`SharedPreferences` `WeakHashMap` 与 `ContentObserver`

- **`SharedPreferencesImpl` 的 `WeakHashMap` 引用模型**（`core/java/android/app/SharedPreferencesImpl.java`:125-126）：
  ```java
  private final WeakHashMap<OnSharedPreferenceChangeListener, Object> mListeners =
          new WeakHashMap<OnSharedPreferenceChangeListener, Object>();
  ```
  - **局部匿名监听器过早回收**：若以局部匿名对象或未保存引用的 Lambda 注册，由于 `WeakHashMap` 仅弱引用 Key，GC 触发后监听器即被回收导致回调失效；
  - **成员字段规范管理**：应以组件成员字段保持强引用，并在 `onDestroy()` 中调用 `unregisterOnSharedPreferenceChangeListener()` 对称清理。
- **`ContentObserver` 跨进程强引用**：`ContentResolver.registerContentObserver()` 将 `IContentObserver.Stub`（`Transport`）注册至系统进程 `ContentService` 持久化持有，忘记调用 `unregisterContentObserver()` 等效于第 6 节的 Binder `Stub` 泄漏。

---

## 11. 派生上下文泄漏：`WindowContext` 与 `DisplayContext`

- 通过 `createWindowContext()` 创建的上下文关联了向 WMS 注册的 `WindowTokenClient`，且不存在 `Activity`/`Service` 的自动销毁回调链路。
- 业务在悬浮窗或自定义窗口释放时，若未显式调用 `WindowContext.release()` / `ContextImpl.destroy()`（[09 篇 3.2 节](09-Context内存泄漏本质与框架审计机制.md)），其名下的广播注册项与窗口令牌将滞留至进程退出。

---

## 12. 车机 AAOS 专属泄漏场景

在 AAOS 车机框架（`/home/liang/Project/AAOS13/packages/services/Car/car-lib/`）中，以下两类跨进程引用在 7×24 小时车机休眠唤醒周期内极易引发渐进式 OOM：
1. **`Car.createCar(activity)` 未调用 `car.disconnect()`**（`AAOS13:Car.java:1536`）：内部通过 `ServiceConnection` 绑定常驻的 `CarService` 并持有传入的 `Context`。页面销毁未断开将触发 `ServiceConnectionLeaked` 并滞留回调上下文；推荐在全局管理层使用 `ApplicationContext` 维护单例连接，或在页面销毁时严格配对 `disconnect()`。
2. **`CarPropertyManager` / `CarUxRestrictionsManager` / `CarAudioManager` 回调未反注册**（`AAOS13:CarPropertyManager.java:284`）：注册的 `CarPropertyEventCallback` 等监听经 Binder 代理交由 `CarService` 强引用持有。若回调捕获 `Activity`/`Fragment` 引用且未在 `onStop`/`onDestroy` 执行 `unregisterCallback()`，将导致每次进出车控页面均永久泄漏一个页面实例。

---

[← 上一篇：09 Context 内存泄漏原理与框架清理机制](09-Context内存泄漏本质与框架审计机制.md) | [返回总目录](README.md) | [下一篇：09c Context 选型规范、检测原理与排查体系 →](09c-Context内存泄漏定位、排查与防御体系.md)
