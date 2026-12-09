# 09b. 高频与现代 Context 泄漏全景解剖（12 大场景）

> 本篇是「Context 内存泄漏深度三部曲」的第二篇，逐一解剖 Android 工程中最常见、也最隐蔽的 **12 类 Context 内存泄漏场景**（涵盖经典单例/Handler、Kotlin 协程、Jetpack Fragment/ViewModel、属性动画、AIDL Binder 内核引用、A11+ Toast 双轨勘误、WebView 复用池、SP WeakHashMap 双向坑以及 AAOS 车机专属场景）。
>
> 源码路径除特别说明外均相对 `frameworks/base/`（`AAOS13_study` 基线）。

---

## 1. 静态单例 / 全局工具类 / 隐蔽 `view.getContext()`

- **反模式**：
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
  **隐蔽变体**：调用方传入的是 `view.getContext()` 或 `dialog.getContext()`，误以为“View/Dialog 的 Context 不是 Activity”。实际上，`View` 内部存的就是建它的 `Activity`（或包着 `Activity` 的 `TintContextWrapper` → `Activity`）。
- **GC Root 链**：`AppHelper.sInstance`（Static）→ `mContext` → `(ContextThemeWrapper →) Activity` → `DecorView` 整页树。
- **正确改法**：单例构造器内**强制剥离**：`mContext = ctx.getApplicationContext();`；需要弹窗或启动主题 UI 的方法将 `Activity` 作为局部参数传入，**绝不缓存为字段**。

---

## 2. 非静态内部类 `Handler` / 匿名 `Runnable` / 未停线程

- **反模式**：在 `Activity` 内写 `private final Handler mHandler = new Handler(Looper.getMainLooper()) { ... };` 并调用 `mHandler.postDelayed(runnable, 60_000)`，用户在 1 秒后关闭页面。
- **GC Root 链**：主线程 `Looper.sThreadLocal` → `Looper` → `MessageQueue` → `Message`（`when` 未到期）→ `Message.target (Handler)` → **`this$0 (Activity)`**（以及匿名 `Runnable` 捕获的 `this$0`）。
- **正确改法**：① 使用 `static class SafeHandler extends Handler` + `WeakReference<Activity>`；② 在 `Activity.onDestroy()` 中无条件调用 `mHandler.removeCallbacksAndMessages(null)`；③ 后台线程必须支持中断退出，禁止使用未绑定生命周期的野线程捕获 `Activity`。

---

## 3. Kotlin 协程（Coroutines）与 `Flow` 隐蔽泄漏

- **反模式**：
  1. 在 `Activity` 点击事件里写 `GlobalScope.launch { val data = api.fetch(); textView.text = data }`（或自定义无取消作用域 `CoroutineScope(Dispatchers.IO)`）；
  2. 在 `lifecycleScope.launch { stateFlow.collect { ... } }` 中直接收集永不完结的热流（`StateFlow` / `SharedFlow`）而页面退到后台甚至被 `View` 复用销毁。
- **GC Root 链**：`GlobalScope`（全局单例）或 IO 线程池活跃任务 → `Continuation`（编译器生成的挂起状态机）→ **Lambda 捕获的 `this@Activity` 或 `textView → mContext(Activity)`**。只要网络请求在等超时（如 30 秒）或热流未结束，整个 `Activity` 被死锁在线程池中！
- **正确改法**：
  - `Activity` 使用 `lifecycleScope`，`Fragment` 务必使用 **`viewLifecycleOwner.lifecycleScope`**（而非 `lifecycleScope`）；
  - 收集 `Flow` 统一配合 **`repeatOnLifecycle(Lifecycle.State.STARTED)`**，退后台自动取消收集、回前台自动重建，绝不空挂热流。

---

## 4. Jetpack `ViewModel` 与 `Fragment` 回退栈 `ViewBinding` 泄漏

- **`ViewModel` 误持**：`ViewModel` 的生命周期跨越旋转屏幕等配置变更，比单个 `Activity` 实例更长！若把 `Activity`、`View`、`Dialog` 或引用了它们的 `Adapter` 存进 `ViewModel`，旋转一次屏幕就会立刻泄漏旧 `Activity`。需上下文时应继承 `AndroidViewModel` 取 `Application`。
- **现代最高频泄漏：`Fragment` 回退栈中的 `ViewBinding` 泄漏**：
  当 `Fragment A` 通过 `FragmentTransaction.replace().addToBackStack(null)` 进入回退栈时，**`Fragment A` 只会执行 `onDestroyView()`，不会执行 `onDestroy()`，它的实例依然活在 `FragmentManager` 中！**
  如果把 `private lateinit var binding: FragmentABinding`（或 `RecyclerView.Adapter` / `TabLayoutMediator`）作为 `Fragment` 的成员变量且在 `onDestroyView()` 忘记置空：
  - **GC Root 链**：`FragmentActivity` → `FragmentManager`（BackStack）→ `Fragment A` → `binding.root` → **整棵已拆下的 `View` 树 → `mContext (Activity)`**（一旦发生旋转或视图重建，旧视图树全漏）！
  - **正确改法**：`private var _binding: FragmentABinding? = null`，并在 **`onDestroyView()` 中执行 `_binding = null`**（以及解绑 Adapter/Mediator）。

---

## 5. 属性动画（`ValueAnimator` / `ObjectAnimator`）`ThreadLocal` 泄漏

- **源码机理**：调用 `animator.start()` 时，会向全局动画脉冲注册回调（`core/java/android/animation/ValueAnimator.java`:1992、`core/java/android/animation/AnimationHandler.java`:101-110）：
  ```java
  public final static ThreadLocal<AnimationHandler> sAnimatorHandler = new ThreadLocal<>();

  public static AnimationHandler getInstance() {
      if (sAnimatorHandler.get() == null) {
          sAnimatorHandler.set(new AnimationHandler());
      }
      return sAnimatorHandler.get();
  }
  ```
- **GC Root 链**：主线程 `Thread.threadLocals` → `AnimationHandler.sAnimatorHandler`（静态 `ThreadLocal`）→ `mAnimationCallbacks` → `ValueAnimator / ObjectAnimator` → `mTarget (View)` → `View.mContext (Activity)`！
- **高发诱因**：设置了 `ValueAnimator.setRepeatCount(ValueAnimator.INFINITE)` 的加载动画、呼吸灯或 Lottie 动画，页面退出时未主动调用 `animator.cancel()`，动画将在主线程永久空转并锁死整页内存（还会顺带引发渲染功耗空转）。
- **正确改法**：在 `View.onDetachedFromWindow()` 或 `Activity.onDestroy()` 中成对调用 `animator.cancel()` 并将动画监听器置空。

---

## 6. AIDL Binder `Stub` 跨进程内核级强引用泄漏（高阶）

- **极易忽视的真相**：很多工程师以为“我只是把一个匿名 `new IMyCallback.Stub()` 传给了远程 `Service`，等我 `Activity` 销毁且远程没回调了，Java GC 就会回收它”。**错！**
- **GC Root 链**：只要远端进程（例如 `CarService` 或系统服务）还持有着对应的 `BpBinder` 代理句柄，Linux 内核 Binder 驱动的红黑树就会维持对该 `BBinder` 的引用计数，并通过 Native 层的 **`JNI Global Reference`** 死死攥住 Java 层的 `Stub` 对象！随后沿着非静态内部类 `Stub.this$0` 直接锁死整个 `Activity`！
- **正确改法**：
  1. AIDL 回调 `Stub` 必须定义为 **`static class` + `WeakReference<Activity>`**；
  2. 在 `Activity.onDestroy()` 时必须向服务端显式调用 `unregisterCallback(mStub)`，让对端释放 `BpBinder` 代理。

---

## 7. `Dialog`、`PopupWindow` 与 `Toast`（含 Android 11+ `Toast` 勘误）

- **`Dialog` / `PopupWindow`**：`Dialog` 构造期将传入 `Activity` 包装为 `ContextThemeWrapper` 存进 `mContext` 并依赖其 `mAppToken`（`09` 篇第 3 节、`Dialog.java`:205-233）；`PopupWindow` 依赖父窗口 `IWindow` 令牌。未在 `onDestroy()` 调用 `dismiss()` 会触发 `WindowLeaked`，且若弹窗被外部单例持有则直接导致 `Activity` 泄漏。推荐改用 `DialogFragment` 管理。
- **`Toast` 机制的 Android 11+ 双轨勘误**：
  看 `AAOS13_study` 中 `core/java/android/widget/Toast.java`:200-225 的真实分叉：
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
  - **纯文本 `TextToast`（A11+）**：由 `SystemUI` 进程 `ToastUI` 代画，应用不再向 `NMS` 传递持 `View` 的 `TN`，但 `CallbackBinder` 与 `Toast.mContext` 在队列存活期（2–3.5 秒）内仍关联传入的 `Context` / `Handler`；
  - **自定义 `CustomToast`（`setView`）**：依然走 `enqueueToast` 把 `TN`（`ITransientNotification.Stub`，内核 Binder 引用！）交给 `NMS`，且 `TN` 持有自定义 `View → Activity`！
  - **统一铁律**：构建 `Toast` 永远传入 `context.getApplicationContext()`，且不要在自定义 `Toast` 里塞入 `Activity` 引用。

---

## 8. `WebView` 重量级泄漏与 `MutableContextWrapper` 预热池双坑

- **重量级开销**：`WebView`（`core/java/android/webkit/WebView.java`:439-467）不仅在 `super(context)` 存了 `Activity`，其 `mProvider` 还绑定了庞大的 Chromium Native 渲染器与 JS 引擎（JNI Global Ref）。
- **标准五步安全销毁**：在 `Activity.onDestroy()` 中，**必须先从父容器摘除再调 `destroy()`**（否则直接调 `destroy()` 会因仍附着在窗口上而报错跳过清理）：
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
- **预热池 `MutableContextWrapper` 的致命陷阱**：大厂为了秒开 H5，常在 `Application` 启动时用 `new MutableContextWrapper(appContext)` 预先 `new WebView(...)` 放入静态缓存池；打开页面时调用 `contextWrapper.setBaseContext(activity)` 赋予主题和弹窗能力。**如果页面关闭将 `WebView` 放回静态池时，忘记调用 `contextWrapper.setBaseContext(appContext)` 重置上下文，静态池就会把刚才的 `Activity` 永久泄漏！**

---

## 9. `Application` 回调与系统服务监听未注销

- `Application.registerActivityLifecycleCallbacks()`、`registerComponentCallbacks()`（02 篇）；
- `DisplayManager.registerDisplayListener()`、`SensorManager.registerListener()`、`LocationManager.requestLocationUpdates()`；
- 早期部分系统服务（如部分版本 `AudioManager`）若在内部构造时缓存了传入的 `Activity` Context。
- **解法**：凡 `register*` 必在对称生命周期 `unregister*`；获取全局系统服务（非 UI 类）尽量优先通过 `applicationContext.getSystemService(...)` 获取（`05` 篇第 6 节）。

---

## 10. 存储与观察者双向陷阱：`SharedPreferences` 与 `ContentObserver`

- **`SharedPreferencesImpl` 的 `WeakHashMap` 反常识坑**：
  看 `core/java/android/app/SharedPreferencesImpl.java`:125-126：
  ```java
  private final WeakHashMap<OnSharedPreferenceChangeListener, Object> mListeners =
          new WeakHashMap<OnSharedPreferenceChangeListener, Object>();
  ```
  - **坑 1（匿名局部监听被提前回收）**：如果你写 `sp.registerOnSharedPreferenceChangeListener((sp, key) -> { ... })` 而不把它存成类成员变量，由于 `WeakHashMap` 只弱引用 Key，下一次 GC 后回调会**神秘失效**！
  - **坑 2（反向泄漏）**：一旦你把 Listener 存成了 `Activity` 字段，若没有在 `onDestroy()` 调 `unregisterOnSharedPreferenceChangeListener()`，虽然 `WeakHashMap` 本身不阻止 `Activity` 回收，但如果 Listener 同时被其他全局观察者缓存，同样会拖拽 `Activity`；规范做法依然是成员变量 + 对称反注册。
- **`ContentObserver` 跨进程强引用泄漏**：
  `context.getContentResolver().registerContentObserver(uri, true, observer)` 会将内部封装的 `Transport`（`IContentObserver.Stub`）跨 Binder 交给系统进程 `ContentService` 永久持有！若忘记在 `onDestroy()` 调用 `unregisterContentObserver(observer)`，即使页面关闭，`ContentService` 依然通过 Binder 驱动强攥着整个 `Activity`（参见第 6 节 Binder Stub 机理）。

---

## 11. 派生 Context 泄漏：`WindowContext` 与 `DisplayContext`

- 通过 `context.createWindowContext(TYPE_APPLICATION_OVERLAY, null)` 创建的 `WindowContext`，内部关联了向 WMS 注册的 `WindowTokenClient` 且没有 `Activity`/`Service` 那样的系统生命周期回调。
- 如果在内部用它注册了广播接收器或监听，释放悬浮窗时**忘记调用 `((ContextImpl) ...)` / `windowContext.release()`（底层调 `ContextImpl.destroy()`，`09` 篇 2.3 节）**，将导致该上下文名下的注册账本与 `WindowTokenClient` 一直滞留到进程结束。

---

## 12. 车机 AAOS 专属 Context 泄漏专题

在 `/home/liang/Project/AAOS13/packages/services/Car/car-lib/` 车机框架中，存在两类车机项目极易高频踩坑的跨进程泄漏：
1. **`Car.createCar(activity)` 未调用 `car.disconnect()`**：
   `Car.createCar(Context, ...)`（`AAOS13:Car.java:1536`）内部会通过 `ServiceConnection` 绑定常驻后台的 `CarService`，并持有传入的 `Context`。如果直接传入 `Activity` 且退出页面时忘记调用 `car.disconnect()`，不仅会触发 `ServiceConnectionLeaked` 报警，还会拖住连接回调关联的页面对象；**建议车机应用在全局或 `Service` 层统一用 `ApplicationContext` 维护 `Car` 连接，或严格在 `onDestroy` 成对 `disconnect()`**。
2. **`CarPropertyManager.registerCallback()` 等车机管理器回调未注销**：
   调用 `carPropertyManager.registerCallback(callback, ...)`（`AAOS13:CarPropertyManager.java:284`）、`CarUxRestrictionsManager.registerListener()`、`CarAudioManager.registerCarVolumeCallback()` 时，底层均将回调封装进跨进程 Binder 监听递交给 `CarService`。**由于车机系统通常 7×24 小时休眠唤醒不杀进程，哪怕页面只泄漏一个绑定了 `Activity` 的 `CarPropertyEventCallback`，跑几天老化测试也会把内存吃爆！** 必须在 `onStop` / `onDestroy` 严格执行 `unregisterCallback()`。

---

## 本篇小结

1. **经典四件套**：静态单例（警惕 `view.getContext()`）、非静态 `Handler` 延时消息、无限属性动画（`sAnimatorHandler` `ThreadLocal`）、`WebView` 销毁序与 `MutableContextWrapper` 复位。
2. **现代高发区**：Kotlin 协程/`Flow` 未用 `repeatOnLifecycle`、`Fragment` 回退栈 `onDestroyView` 未置空 `ViewBinding`。
3. **跨进程隐形杀手**：AIDL Binder `Stub`、`ContentObserver`、`CustomToast.TN` 与车机 `CarPropertyManager` 回调均存在内核级 Binder 引用，必须“静态类 + 弱引用 + 对称反注册”。

看清了 12 类泄漏长什么样之后，当线上真的收到 OOM 报警或测试跑出活动数上涨时，我们手里有哪些检测工具、它们底层原理是什么、又该如何一步步在 HPROF 堆快照里把真凶抓出来？下一篇 `09c` 将建立完整的定位、排查与防御体系。

---

[← 上一篇：09 Context 内存泄漏本质与框架审计机制](09-Context内存泄漏本质与框架审计机制.md) | [返回总目录](README.md) | [下一篇：09c Context 内存泄漏定位、排查与防御体系 →](09c-Context内存泄漏定位、排查与防御体系.md)
