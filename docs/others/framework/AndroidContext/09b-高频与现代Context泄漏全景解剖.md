# 09b. 高频与现代 Context 泄漏场景剖析（12 类）

下表将 12 类高发与隐蔽的 Context 泄漏场景按引用根源归纳为四大象限，随后逐类给出 GC Root 路径、源码机理与标准修复方案。

```mermaid
flowchart LR
    subgraph App["Java/Kotlin 引用层"]
        S1["1. 静态单例 / view.getContext"]
        S2["2. 非静态 Handler / 线程"]
        S3["3. Kotlin 协程 / Flow"]
        S4["4. ViewModel / Fragment Binding"]
    end
    subgraph UI["UI 与动画层"]
        S5["5. 属性动画 ThreadLocal"]
        S7["7. Dialog / Popup / Toast"]
        S8["8. WebView 复用池"]
    end
    subgraph IPC["跨进程与系统层"]
        S6["6. AIDL Binder Stub"]
        S9["9. Application 全局回调"]
        S10["10. SP WeakHashMap / Observer"]
        S11["11. WindowContext 未 destroy"]
        S12["12. 车机 AAOS CarService"]
    end
```

---

## 1. 静态单例、工具类及 `View.getContext()` 隐式传递

- **错误写法与隐蔽变体**：单例字段直接缓存 `ctx`，且调用方传入 `view.getContext()` 或 `dialog.getContext()`（实际返回宿主 `Activity` 或包装 `Activity` 的 `ContextThemeWrapper`）。
- **引用链**：`Static sInstance → mContext → (ContextThemeWrapper →) Activity → DecorView`。
- **修复方案**：单例构造器内强制执行 `mContext = ctx.getApplicationContext()`；依赖 UI 主题或令牌的操作仅以方法局部变量传参，禁止持久化。

---

## 2. 非静态内部类 `Handler`、匿名 `Runnable` 与未终止线程

- **成因**：非静态内部类与匿名类隐式持有外层 `this$0 (Activity)`。当 `postDelayed()` 延迟消息未到期或工作线程未退出时，消息队列或线程栈帧维持强引用。
- **引用链**：`Looper.sThreadLocal → Looper → MessageQueue → Message.target (Handler) → this$0 (Activity)`。
- **修复方案**：改为 `static class` + `WeakReference<Activity>`；在 `Activity.onDestroy()` 中调用 `mHandler.removeCallbacksAndMessages(null)`；后台任务纳入可取消线程池或协程作用域。

---

## 3. Kotlin 协程（Coroutines）与 `Flow` 生命周期越界

- **成因**：
  1. 使用 `GlobalScope.launch` 或未绑定生命周期的 `CoroutineScope`，挂起状态机 `Continuation` 捕获 `this@Activity` 或控件引用并在 I/O 等待期间持续存活；
  2. 在 `Fragment` 中用 `lifecycleScope.launch` 直接收集热流（`StateFlow`/`SharedFlow`），视图销毁或退后台后协程仍保持挂起。
- **引用链**：调度器活跃线程 / `GlobalScope → Continuation → 捕获的 Activity / View`。
- **修复方案**：`Activity` 使用 `lifecycleScope`，`Fragment` 绑定 `viewLifecycleOwner.lifecycleScope`；收集热流统一套用 `repeatOnLifecycle(Lifecycle.State.STARTED)`。

---

## 4. `ViewModel` 误持与 `Fragment` 回退栈 `ViewBinding` 泄漏

- **`ViewModel` 误持**：`ViewModel` 跨越配置变更存活，寿命长于单个 `Activity`。禁止在 `ViewModel` 中持有 `Activity`、`View` 或 `Dialog`（需要全局上下文时继承 `AndroidViewModel`）。
- **`Fragment` 回退栈视图泄漏**：通过 `replace().addToBackStack()` 入栈后，`Fragment` **仅执行 `onDestroyView()` 而不执行 `onDestroy()`**，实例由 `FragmentManager` 继续强引用。若成员变量 `binding`、`Adapter` 或 `TabLayoutMediator` 未在 `onDestroyView()` 置 `null`，整棵已拆下的视图树将持续滞留内存。
- **引用链**：`FragmentActivity → FragmentManager (BackStack) → Fragment → binding.root → mContext (Activity)`。
- **修复方案**：采用可空字段 `_binding`，在 `onDestroyView()` 中解绑 Adapter 并置 `_binding = null`。

---

## 5. 属性动画（`ValueAnimator` / `ObjectAnimator`）`ThreadLocal` 引用链

```java
public final static ThreadLocal<AnimationHandler> sAnimatorHandler = new ThreadLocal<>();

public static AnimationHandler getInstance() {
    if (sAnimatorHandler.get() == null) {
        sAnimatorHandler.set(new AnimationHandler());
    }
    return sAnimatorHandler.get();
}
```
*源码：`core/java/android/animation/AnimationHandler.java`:101-110、`ValueAnimator.java`:1992*

- **引用链**：主线程 `Thread.threadLocals → AnimationHandler.sAnimatorHandler → mAnimationCallbacks → ObjectAnimator → mTarget (View) → Activity`。
- **修复方案**：配置了 `ValueAnimator.INFINITE` 的属性动画或 Lottie 动画，必须在 `onDetachedFromWindow()` 或 `onDestroy()` 中调用 `animator.cancel()` 并移除监听器。

---

## 6. AIDL Binder `Stub` 跨进程内核级强引用

- **成因**：匿名内部类 `new IMyCallback.Stub()` 隐式持有 `this$0 (Activity)`。传给远端服务后，只要对端持有 `BpBinder` 代理，内核 Binder 驱动即通过 **JNI Global Reference** 强引用本地 Java `Stub`，本地置空引用也无法触发回收。
- **引用链**：内核 `binder_node → JNI Global Ref → Java Stub → this$0 (Activity)`。
- **修复方案**：`Stub` 定义为 `static class` + `WeakReference<Activity>`；销毁时显式调用远端 `unregisterCallback()` 释放对端代理。

---

## 7. `Dialog`、`PopupWindow` 与 Android 11+ `Toast` 双轨机制

- **`Dialog` / `PopupWindow`**：`Dialog` 将 `Activity` 包装存入 `mContext`（`Dialog.java`:205-233），`PopupWindow` 绑定父窗口 `IWindow`；未在 `onDestroy()` 前 `dismiss()` 触发 `WindowLeaked`，被长生命周期对象持有则泄漏 `Activity`。推荐改用 `DialogFragment`。
- **Android 11+ `Toast` 双轨分叉**（`core/java/android/widget/Toast.java`:200-225）：
  ```java
  if (Compatibility.isChangeEnabled(CHANGE_TEXT_TOASTS_IN_THE_SYSTEM)) {
      if (mNextView != null) {
          service.enqueueToast(pkg, mToken, tn, mDuration, displayId); // CustomToast
      } else {
          service.enqueueTextToast(pkg, mToken, mText, mDuration, displayId, callback); // TextToast
      }
  }
  ```
  纯文本 `TextToast` 交由 `SystemUI` `ToastUI` 渲染，不再将 `TN` 与 `View` 交给 `NMS`；自定义 `CustomToast` 仍通过 `TN`（Binder Stub）持有自定义 `View → Activity`。统一规范：**构建 `Toast` 一律传入 `ApplicationContext`**。

---

## 8. `WebView` 销毁时序与 `MutableContextWrapper` 复用池规范

- **标准五步安全销毁**（`core/java/android/webkit/WebView.java`:439-467）：先从父容器摘除再调用 `destroy()`，否则 `destroy()` 会跳过核心清理：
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
- **`MutableContextWrapper` 预热池陷阱**：预热时用 `new MutableContextWrapper(appContext)`，绑定页面时 `setBaseContext(activity)`，**归还缓存池前必须调用 `setBaseContext(appContext)` 复位**，否则静态池将永久持有该 `Activity`。

---

## 9. `Application` 全局回调与系统服务监听器未反注册

`Application.registerActivityLifecycleCallbacks()`、`registerComponentCallbacks()`、`DisplayManager.registerDisplayListener()`、`SensorManager` 与 `LocationManager` 均属于进程级或跨进程管理器持有，必须在对称生命周期（`onDestroy` / `onStop`）调用对应的 `unregister*` 或配合 `DefaultLifecycleObserver` 解绑。

---

## 10. 存储与数据观察：`SharedPreferences` `WeakHashMap` 与 `ContentObserver`

- **`SharedPreferencesImpl` 的 `WeakHashMap` 陷阱**（`SharedPreferencesImpl.java`:125-126）：`mListeners` 对监听器仅持弱引用。传入局部匿名 Lambda 会被 GC 提前回收导致监听失效；应以组件成员字段持有并在 `onDestroy()` 中反注册。
- **`ContentObserver` 跨进程强引用**：`registerContentObserver()` 将 `IContentObserver.Stub` 注册至系统进程 `ContentService` 长期持有，忘记 `unregisterContentObserver()` 等同于第 6 节的 Binder `Stub` 泄漏。

---

## 11. 派生上下文泄漏：`WindowContext`

`createWindowContext()` 关联向 WMS 注册的 `WindowTokenClient` 且不具备组件生命周期，释放悬浮窗时若未显式调用 `release()` / `ContextImpl.destroy()`（[09 篇 9.3 节](09-Context内存泄漏本质与框架审计机制.md)），其注册表项与窗口令牌将滞留至进程结束。

---

## 12. 车机 AAOS 专属泄漏场景

1. **`Car.createCar(activity)` 未调用 `car.disconnect()`**（`AAOS13:Car.java:1536`）：内部通过 `ServiceConnection` 绑定 `CarService`，页面销毁未断开会触发 `ServiceConnectionLeaked` 并滞留上下文；建议全局统一使用 `ApplicationContext` 维护 `Car` 连接。
2. **`CarPropertyManager` / `CarUxRestrictionsManager` / `CarAudioManager` 回调未反注册**（`AAOS13:CarPropertyManager.java:284`）：回调经 Binder 代理交由 `CarService` 强引用持有；在 7×24 小时不重启的车机系统中，未在 `onStop`/`onDestroy` 执行 `unregisterCallback()` 将直接导致渐进式 OOM。

---

[← 上一篇：09 Context 内存泄漏原理与框架清理机制](09-Context内存泄漏本质与框架审计机制.md) | [返回总目录](README.md) | [下一篇：09c Context 选型规范、检测原理与排查体系 →](09c-Context内存泄漏定位、排查与防御体系.md)
