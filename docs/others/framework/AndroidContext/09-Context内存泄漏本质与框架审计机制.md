# 09. Context 内存泄漏原理与框架清理机制

## 1. 内存泄漏本质与 `mOuterContext` 可达引用链

Context 内存泄漏的核心成因是**对象生命周期错配（Lifecycle Mismatch）**：生命周期长于目标 `Context` 的对象（GC Root 或由 GC Root 可达的常驻对象）持续持有短生命周期 `Activity` 上下文的强引用，导致 GC 无法回收该 `Activity` 及其整个**保留集合（Retained Set）**。

```mermaid
flowchart LR
    GCR["GC Root / 长生命周期对象"] -->|"强引用"| Target["Activity / View / Dialog / ContextImpl"]

    subgraph Retained["Retained Set (不可回收对象子图)"]
        direction TB
        Act["Activity"] -->|"mBase"| CI["ContextImpl"]
        CI -->|"mOuterContext"| Act
        Act -->|"mWindow"| PW["PhoneWindow"]
        PW -->|"mDecor"| DV["DecorView"]
        DV -->|"mChildren / mContext"| Views["View Hierarchy + Adapter + Drawable/Bitmap"]
        CI -->|"mServiceCache[]"| Svc["上下文级系统服务缓存实例"]
    end

    Target --> Retained
```

1. **高保留内存开销的根源**：`ContextImpl` 通过 `mOuterContext`（`core/java/android/app/ContextImpl.java`:3730）强引用外层 `Activity`，`Activity` 依次持有 `PhoneWindow`、`DecorView`、整棵视图层级以及关联的 `Bitmap` 与业务引用。任何指向页面内单个 `View`（`View.mContext`）或 `ContextImpl` 的外部强引用，都会沿该可达路径阻止整页对象释放。
2. **内存状态边界区分**：
   - **合法进程级引用**：持有 `ApplicationContext`（`Application` 实例，生命周期与进程一致）不构成泄漏；
   - **有限期延迟回收（Delayed Reclamation）**：如异步消息在短时间窗口内结束后立即解除强引用，属于临时滞留而非永久泄漏，但高频页面重建场景下仍可能推高堆水位峰值；
   - **真实内存泄漏**：`Activity.onDestroy()` 执行完成后，GC Root 仍保有不可自动解除的强引用链。

---

## 2. ART 运行时中的 6 类 GC Root

在 ART（Android Runtime）可达性分析（Reachability Analysis）中，导致 `Context` 无法回收的 GC Root 分为六类：

```mermaid
flowchart TB
    subgraph Roots["ART 6 类核心 GC Root"]
        R1["1. 类静态字段 (Static Fields / 单例 / 静态容器)"]
        R2["2. 活跃线程栈帧与 ThreadLocal (未终止线程 / AnimationHandler)"]
        R3["3. 主线程消息队列 (Looper → MessageQueue → Message.target)"]
        R4["4. JNI Global Reference (WebView Native / C++ 桥接层)"]
        R5["5. 内核 Binder 驱动引用 (对端持 BpBinder → 本地 Java Stub)"]
        R6["6. 系统进程级注册表 (WindowManagerGlobal / LoadedApk / IMM)"]
    end
    Roots -->|"强引用链 (this$0 / mContext / mOuterContext)"| Act["已销毁 Activity"]
```

---

## 3. 框架销毁期强制清理机制及其局限

组件销毁时，Android Framework 执行三项系统侧资源回收与异常审计：

### 3.1 `scheduleFinalCleanup` → `performFinalCleanup`

```java
final void scheduleFinalCleanup(String who, String what) {
    mMainThread.scheduleContextCleanup(this, who, what);
}
```
`core/java/android/app/ContextImpl.java`:3703-3705。

`ActivityThread$H` 处理 `CLEAN_UP_CONTEXT` 消息（`core/java/android/app/ActivityThread.java`:2459-2462），调用 `performFinalCleanup`（`core/java/android/app/ContextImpl.java`:3709-3716）：

```java
final void performFinalCleanup(String who, String what) {
    mPackageInfo.removeContextRegistrations(getOuterContext(), who, what);
    if (mContextType == CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
            && mToken instanceof WindowTokenClient) {
        mMainThread.onSystemUiContextCleanup(this);
    }
}
```

### 3.2 `Activity` 销毁期强制清理顺序

`ActivityThread.handleDestroyActivity()`（`core/java/android/app/ActivityThread.java`:6090-6121）依次触发：
1. **窗口资源清理**：调用 `WindowManagerGlobal.getInstance().closeAll(...)` / `closeAllExceptView(...)`（`core/java/android/view/WindowManagerGlobal.java`:529-549），按 `token` 匹配未关闭的 `Dialog`/`PopupWindow` 窗口，提取 `ViewRootImpl` 创建时的调用栈输出 `WindowLeaked` 异常日志，并执行 `removeViewLocked()` 移除 WMS 侧窗口；
2. **组件注册项清理**：调用 `ContextImpl.scheduleFinalCleanup()` → `LoadedApk.removeContextRegistrations()`（[08 篇 6.2 节](08-Context与组件启动IPC.md)），移除 `mReceivers`、`mServices` 中未注销条目，向 AMS 发送 `unregisterReceiver`/`unbindService` 并记录 `IntentReceiverLeaked` / `ServiceConnectionLeaked`；
3. **无生命周期上下文清理**：`createWindowContext()` 创建的 `WindowContext` 无组件生命周期回调，必须由调用方显式触发 `ContextImpl.destroy()`（`core/java/android/app/ContextImpl.java`:3849-3854）释放注册项与 `WindowTokenClient`。

```mermaid
sequenceDiagram
    participant AT as "ActivityThread"
    participant WMG as "WindowManagerGlobal"
    participant CI as "ContextImpl"
    participant LA as "LoadedApk"

    AT->>WMG: "1. handleDestroyActivity → closeAllExceptView(token)"
    WMG->>WMG: "匹配残留窗口 → 记录 WindowLeaked + removeViewLocked()"
    AT->>CI: "2. scheduleFinalCleanup() → 发送 CLEAN_UP_CONTEXT"
    CI->>LA: "3. performFinalCleanup() → removeContextRegistrations()"
    LA->>LA: "向 AMS 反注册残留项 → 记录 Leaked 异常"
```

### 3.3 框架强制清理的边界局限

框架销毁期清理**仅释放系统服务侧资源句柄（WMS 窗口状态、AMS 注册表）**，无法断开应用业务代码持有的对象强引用。例如：若静态变量持有未关闭的 `Dialog`，即使 `WindowManagerGlobal.closeAll()` 已移除底层窗口，业务侧强引用链（`Static → Dialog → ContextThemeWrapper → Activity`）仍完整存在，Java 堆中 `Activity` 对象依然无法回收。

---

## 4. Framework 层隐蔽内存泄漏机制

### 4.1 `SystemServiceRegistry`：`StaticServiceFetcher` vs `CachedServiceFetcher`
- `CachedServiceFetcher`（[05 篇第 4 节](05-Context与系统服务SystemServiceRegistry.md)）将服务实例缓存在各自 `ContextImpl.mServiceCache[]` 中，随宿主 `Context` 销毁而释放；
- `StaticServiceFetcher`（`core/java/android/app/SystemServiceRegistry.java`:2318）在进程内全局唯一缓存。若静态单例服务（或早期系统管理器的静态缓存，如部分历史版本的 `AudioManager`、`MediaRouter`）在构造时直接保存传入的 `Activity` 引用而非 `getApplicationContext()`，首个触发初始化的 `Activity` 将终身不可回收。非 UI 系统服务应优先通过 `ApplicationContext` 获取。

### 4.2 `InputMethodManager` 焦点视图强引用泄漏
`InputMethodManager`（IMM）为进程级单例，内部持有 `ViewRootImpl mCurRootView`（`core/java/android/view/inputmethod/InputMethodManager.java`:468、`:853-854`），并通过 `ImeFocusController` 维护 `mServedView` 与 `mNextServedView`（`:935-942`）。
- **成因**：在 Android 4.x–9.x 部分窗口切换与销毁时序下，若未能及时触发焦点视图置空，IMM 单例会持续持有已销毁 `Activity` 的 `DecorView` 引用，直到下一个可输入窗口覆写该字段（表现为最近关闭的含输入框 `Activity` 延迟释放）。
- **Android 13 改进**：AOSP 10–13 通过 `ImeFocusController.onViewDetachedFromWindow()` 与 `onWindowDismissed()`（`core/java/android/view/ImeFocusController.java`:228、`:242`）在窗口移除时强制清理焦点视图引用，已基本收敛该系统缺陷。

### 4.3 `ResourcesManager` 弱引用缓存边界
`ResourcesManager` 作为全局单例，在 `mResourceReferences` 与 `ActivityResources` 中均通过 `WeakReference<Resources>`（`core/java/android/app/ResourcesManager.java`:131、`:245`、`:280`）持有资源引用，避免框架缓存阻止 `Activity` 回收。若应用层以静态集合缓存 `activity.getResources()` 或派生 `ContextThemeWrapper`，其底层强引用仍会导致 `Activity` 泄漏。

---

[← 上一篇：08 Context 与组件启动 IPC](08-Context与组件启动IPC.md) | [返回总目录](README.md) | [下一篇：09b 高频与现代 Context 泄漏场景剖析 →](09b-高频与现代Context泄漏全景解剖.md)
