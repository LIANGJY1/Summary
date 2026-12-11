# 09. Context 内存泄漏原理与框架清理机制

Context 内存泄漏的核心成因是**生命周期错配（Lifecycle Mismatch）**：生命周期长于 `Activity` 的对象持有短生命周期上下文的强引用，导致 GC 无法回收该 `Activity` 及其整个**保留集合（Retained Set）**。

---

## 9.1 `mOuterContext` 双向引用与 Retained Set

**持有页面内任意一个 `View`、`Dialog` 或 `ContextImpl`，都会沿着 `mOuterContext` 与 `mContext` 阻止整棵视图树与关联资源回收。**

```mermaid
flowchart LR
    GCR["GC Root / 长生命周期对象"] -->|"强引用"| Target["View / Dialog / ContextImpl"]
    Target -->|"mContext / mOuterContext"| Act["Activity 实例"]
    Act -->|"mBase"| CI["ContextImpl"]
    Act -->|"mWindow"| PW["PhoneWindow"]
    PW -->|"mDecor"| DV["DecorView (根视图)"]
    DV -->|"mChildren"| Views["整棵 ViewTree + Adapter + Bitmap"]
```

- **内存放大效应**：`ContextImpl` 本身占用极小，但它通过 `mOuterContext` 强引用 `Activity`（`core/java/android/app/ContextImpl.java`:3730），`Activity` 依次持有 `PhoneWindow`、`DecorView`、列表适配器及缓存位图。一旦任意环节被长生命周期对象强引用，整页数十 MB 内存均不可释放。
- **状态界定**：
  1. **合法进程级引用**：持有 `ApplicationContext`（与进程同寿）不构成泄漏；
  2. **有限期延迟回收**：短时异步任务在数百毫秒后结束并解除引用属于临时滞留，但在高频页面重建时仍可能推高堆内存峰值；
  3. **真实内存泄漏**：`Activity.onDestroy()` 完成后，GC Root 仍存在不可自动解除的强引用链。

---

## 9.2 ART 运行时中的 6 类真实 GC Root

在 ART 虚拟机可达性分析中，能导致 `Context` 无法回收的 GC Root 不仅限于 `static` 静态字段：

| GC Root 类别 | 典型载体 | 引发 `Context` 泄漏的常见路径 |
| --- | --- | --- |
| **1. 类静态字段** | `static` 单例、静态集合 | 直接缓存 `Activity`、`View` 或未重置的 `WebView` 池 |
| **2. 活跃线程与 `ThreadLocal`** | 未终止线程、`AnimationHandler.sAnimatorHandler` | 线程栈帧或 `ThreadLocalMap` 持有未 `cancel()` 的动画与控件 |
| **3. 主线程消息队列** | `Looper.sThreadLocal → MessageQueue` | `Handler.postDelayed()` 未到期的 `Message.target → this$0` |
| **4. JNI Global Reference** | `WebView` Chromium 内核、C++ 桥接层 | Native 对象未调用 `destroy()` 释放 Java 层引用 |
| **5. 内核 Binder 驱动引用** | 远端持有 `BpBinder` → 本地 Java `Stub` | 匿名 AIDL `Stub`、`ContentObserver`、`CarPropertyEventCallback` 未反注册 |
| **6. 系统进程级注册表** | `WindowManagerGlobal`、`LoadedApk`、`IMM` | 未关闭窗口、未注销接收器、输入法焦点视图残留 |

---

## 9.3 框架销毁期强制清理机制及其局限

`ActivityThread.handleDestroyActivity()`（`core/java/android/app/ActivityThread.java`:6090-6121）在页面销毁时依次触发三项系统侧清理：

```mermaid
sequenceDiagram
    participant AT as ActivityThread
    participant WMG as WindowManagerGlobal
    participant CI as ContextImpl
    participant LA as LoadedApk

    AT->>WMG: 1. closeAllExceptView(token)
    WMG->>WMG: 匹配残留窗口 → 打印 WindowLeaked + removeViewLocked()
    AT->>CI: 2. scheduleFinalCleanup() → CLEAN_UP_CONTEXT
    CI->>LA: 3. performFinalCleanup() → removeContextRegistrations()
    LA->>LA: 向 AMS 反注册残留项 → 打印 Leaked 异常
```

| 清理机制 | 触发入口 | 核心动作 | 源码锚点 |
| --- | --- | --- | --- |
| **1. 窗口强制移除** | `WindowManagerGlobal.closeAllExceptView()` | 按 `token` 匹配未关闭 `Dialog`/`PopupWindow`，输出 `WindowLeaked` 调用栈并移除 WMS 窗口 | `WindowManagerGlobal.java`:529-549 |
| **2. 注册表强制清理** | `ContextImpl.scheduleFinalCleanup()` → `LoadedApk.removeContextRegistrations()` | 清空 `mReceivers`、`mServices` 残留项，输出 `IntentReceiverLeaked` / `ServiceConnectionLeaked` 并向 AMS 反注册 | `ContextImpl.java`:3703-3716、`ActivityThread.java`:2459-2462 |
| **3. 无生命周期上下文清理** | `ContextImpl.destroy()` | `WindowContext` 无组件生命周期，必须由业务方在释放时显式调用 | `ContextImpl.java`:3849-3854 |

> **关键边界**：框架强制清理**仅释放系统服务侧（WMS/AMS）的资源句柄**，无法切断应用业务代码持有的强引用。例如静态变量持有未关闭的 `Dialog`，即使 WMS 窗口已被强制移除，Java 堆中的 `Activity` 依然无法回收。

---

## 9.4 Framework 层三大隐蔽泄漏机制

1. **`SystemServiceRegistry` 中的 `StaticServiceFetcher` 风险**：`CachedServiceFetcher` 随 `ContextImpl` 生命周期同步销毁，而 `StaticServiceFetcher`（`SystemServiceRegistry.java`:2318）为进程级静态单例。若静态服务在初始化时误存传入的 `Activity` 引用而非 `getApplicationContext()`，首个调用该服务的 `Activity` 将在进程存续期间永久无法回收。非 UI 系统服务应一律通过 `ApplicationContext` 获取（详见 [05 篇](05-Context与系统服务SystemServiceRegistry.md)）。
2. **`InputMethodManager`（IMM）焦点视图强引用**：IMM 单例内部持有 `ViewRootImpl mCurRootView`（`InputMethodManager.java`:468、`853-854`），并通过 `ImeFocusController` 维护 `mServedView` 与 `mNextServedView`（`935-942`）。历史 Android 版本在窗口切换时序异常时会导致 IMM 反持已销毁 `Activity` 的 `DecorView` 直至下次输入覆写；Android 10–13 已通过 `ImeFocusController.onViewDetachedFromWindow()` / `onWindowDismissed()`（`ImeFocusController.java`:228、`242`）在窗口移除时强制置空，显著收敛该问题。
3. **`ResourcesManager` 弱引用边界**：`ResourcesManager` 全局池通过 `WeakReference<Resources>`（`ResourcesManager.java`:131、`245`、`280`）防止资源表常驻泄漏，但应用层若将 `activity.getResources()` 或派生 `ContextThemeWrapper` 存入静态集合，仍会阻止 `Activity` 回收（详见 [06 篇](06-Context与资源系统.md)）。

---

[← 上一篇：08 Context 与组件启动 IPC](08-Context与组件启动IPC.md) | [返回总目录](README.md) | [下一篇：09b 高频与现代 Context 泄漏场景剖析 →](09b-高频与现代Context泄漏全景解剖.md)
