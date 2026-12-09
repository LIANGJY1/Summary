# 09. Context 内存泄漏本质与框架审计机制

> 本篇是「Context 内存泄漏深度三部曲」的第一篇，回答四个核心问题：为什么泄漏一个 `Context` 会导致几十 MB 内存无法回收？ART 下到底有哪些真正的 GC Root？框架在组件销毁时做了哪三道兜底审计，为什么报警兜底依然救不了内存泄漏？以及 `SystemServiceRegistry`、`InputMethodManager` 等框架层自身存在哪些隐蔽泄漏？
>
> 源码路径除特别说明外均相对 `frameworks/base/`（`AAOS13_study` 基线），引文只取 AOSP 原始行。

---

## 1. 泄漏本质与 `mOuterContext` 引用爆炸链

**Context 内存泄漏的本质不是 `ContextImpl` 本身占了多大内存，而是“生命周期错配”导致短寿命的 `Activity` 被长寿命对象攥住，顺着 `mOuterContext` 与视图树锁死整片对象图。**

观察 `ContextImpl`、`Activity`（`ContextThemeWrapper`）、`PhoneWindow` 与 `View` 之间的引用关系，只要其中**任意一个节点**被长寿命对象持有，整棵对象图都会在 GC 时被判定为“强可达”而全部存活：

```mermaid
flowchart LR
    GCR["长寿命对象 / GC Root<br/>(静态变量 / 线程 / Binder Stub)"] -->|"直接强引用"| Target["Activity / View / Dialog / ContextImpl"]

    subgraph Explode["引用爆炸图 (几十 MB 无法回收)"]
        direction TB
        Act["Activity 实例"] -->|"mBase"| CI["ContextImpl"]
        CI -->|"mOuterContext (双向强引用)"| Act
        Act -->|"mWindow"| PW["PhoneWindow"]
        PW -->|"mDecor"| DV["DecorView (根视图)"]
        DV -->|"mChildren / mContext"| Views["整棵 ViewTree + Adapter + Bitmap"]
        CI -->|"mServiceCache[]"| Svc["各缓存系统服务包装器"]
    end

    Target --> Explode
```

1. **为什么泄漏普通对象只亏几 KB，泄漏 `Context` 却可能亏掉几十 MB？**
   一个 `Activity` 的 `ContextImpl` 只有几十个字段，但它通过 `mOuterContext`（`core/java/android/app/ContextImpl.java`:3730）强引用着 `Activity`；`Activity` 持有着 `PhoneWindow`，`PhoneWindow` 持有着 `DecorView`，`DecorView` 挂着整棵 `View` 树、列表适配器、图片 `Drawable` / `Bitmap` 以及业务 Presenter/Controller。**哪怕你只持有了页面里一个小小的 `TextView` 或 `ContextImpl`，都会沿着 `View.mContext → Activity` 或 `ContextImpl.mOuterContext → Activity` 把整页内存全部拖死！**
2. **真泄漏 vs 延迟回收 vs 合法常驻**：
   - **合法常驻**：引用 `ApplicationContext`（`getApplicationContext()` 返回 `Application` 实例，本就与进程同寿，02 篇）不算泄漏；
   - **短期延迟回收（Delayed Release）**：例如文本 `Toast` 在 2–3.5 秒展示期内短暂持有，或一个 `Runnable` 延时 200ms 后自行结束并释放，属于短期滞留而非永久泄漏（但高频页面反复销毁期间若恰好 OOM 仍需警惕）；
   - **真实泄漏**：`Activity.onDestroy()` 之后，GC Root 依然持有对它的永久或超长周期强引用（如静态单例、`INFINITE` 动画、未反注册的跨进程 Binder 监听）。

---

## 2. ART 虚拟机下的 6 类真实 GC Root

很多开发者排查泄漏时只盯着 `static` 静态变量，但在 ART（Android Runtime）可达性分析中，能把 `Activity` 死死钉在堆里的 **GC Root** 主要有以下六类：

```mermaid
flowchart TB
    subgraph Roots["ART 6 类核心 GC Root"]
        R1["1. 方法区静态字段<br/>(static 变量 / 单例 / 静态集合)"]
        R2["2. 活跃线程与 ThreadLocal<br/>(未停止 Thread / AnimationHandler)"]
        R3["3. 主线程消息队列<br/>(Looper → MessageQueue → Message.target)"]
        R4["4. JNI Global Reference<br/>(WebView Native / C++ 桥接对象)"]
        R5["5. 内核 Binder 跨进程强引用<br/>(对端持有 BpBinder → 本地 Java Stub)"]
        R6["6. 系统进程级注册表<br/>(WindowManagerGlobal / LoadedApk / IMM)"]
    end
    Roots -->|"强引用链 (this$0 / mContext / mOuterContext)"| Act["已销毁的 Activity"]
```

其中**第 2 类（`ThreadLocal`）、第 3 类（`MessageQueue`）、第 5 类（Binder `Stub`）与第 6 类（系统进程表）**是最容易在 Code Review 时漏掉的“隐形杀手”（第 `09b` 篇将逐一源码拆解）。

---

## 3. 框架的三道兜底清理机制与盲区真相

当 `Activity` 或 `Service` 销毁时，Framework 并非完全放任不管，而是设计了三道系统级清理与审计防线：

### 3.1 调度与最终清理链：`scheduleFinalCleanup` → `performFinalCleanup`

```java
final void scheduleFinalCleanup(String who, String what) {
    mMainThread.scheduleContextCleanup(this, who, what);
}
```
`core/java/android/app/ContextImpl.java`:3703-3705。

主线程 `ActivityThread$H` 收到 `CLEAN_UP_CONTEXT` 消息后（`core/java/android/app/ActivityThread.java`:2459-2462），转入 `performFinalCleanup`（`core/java/android/app/ContextImpl.java`:3709-3716）：

```java
final void performFinalCleanup(String who, String what) {
    mPackageInfo.removeContextRegistrations(getOuterContext(), who, what);
    if (mContextType == CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
            && mToken instanceof WindowTokenClient) {
        mMainThread.onSystemUiContextCleanup(this);
    }
}
```

### 3.2 `Activity` 销毁时的三道关口全序

在 `ActivityThread.handleDestroyActivity()`（`core/java/android/app/ActivityThread.java`:6090-6121）中，框架按严格顺序执行：
1. **第一道（窗口泄漏审计）**：调用 `WindowManagerGlobal.getInstance().closeAll(...)` / `closeAllExceptView(...)`（`core/java/android/view/WindowManagerGlobal.java`:529-549），按 `token` 找出所有未 `dismiss()` 的 `Dialog`/`PopupWindow` 窗口，搬出当初 `ViewRootImpl` 记录的现场栈打印 **`WindowLeaked`** 报错，并调用 `removeViewLocked()` 强制拆除 WMS 窗口；
2. **第二道（注册泄漏审计）**：调用 `ContextImpl.scheduleFinalCleanup()` → `LoadedApk.removeContextRegistrations()`（详见 `08` 篇 6.2 节），清空 `mReceivers` 与 `mServices` 账本中该 `Context` 名下漏掉注销的 `BroadcastReceiver` 和 `ServiceConnection`，向 `AMS` 补发反注册并打印 **`IntentReceiverLeaked` / `ServiceConnectionLeaked`** 报错；
3. **第三道（无生命周期 Context 自助销毁）**：对于 `createWindowContext()` 造出的没有组件生命周期的 `WindowContext`，框架**无法自动感知何时不用**，必须由调用方主动调用 `ContextImpl.destroy()`（`core/java/android/app/ContextImpl.java`:3849-3854）触发清理。

```mermaid
sequenceDiagram
    participant AT as "ActivityThread"
    participant WMG as "WindowManagerGlobal"
    participant CI as "ContextImpl"
    participant LA as "LoadedApk"

    AT->>WMG: "1. handleDestroyActivity → closeAllExceptView(token)"
    WMG->>WMG: "匹配残余窗口 → 打印 WindowLeaked + removeViewLocked()"
    AT->>CI: "2. scheduleFinalCleanup() → 投递 CLEAN_UP_CONTEXT"
    CI->>LA: "3. performFinalCleanup() → removeContextRegistrations()"
    LA->>LA: "补注销 Receiver/ServiceConnection → 打印 Leaked 异常"
```

### 3.3 核心误区澄清：为什么框架兜底了，内存还是漏？

**框架的兜底只清理“系统服务侧的资源句柄（WMS 窗口、AMS 接收器/服务账本）”，绝对无法切断“应用业务代码里的强引用”！**
- 假如你写了一个静态单例拿着未关闭的 `Dialog`，即使 `WindowManagerGlobal.closeAll` 把 `DecorView` 从 WMS 摘除了，你的静态单例依然攥着 `Dialog` → `ContextThemeWrapper` → `Activity` → 整棵业务对象，Java Heap 里的 `Activity` 一样永远无法被 GC 回收！

---

## 4. Framework 层自身的三大隐蔽泄漏点

除了业务代码写错，Android 框架内部实现机制本身也藏着三个最容易误踩的泄漏点：

### 4.1 `SystemServiceRegistry` 中的 `StaticServiceFetcher` vs `CachedServiceFetcher`
详见 [05 篇](05-Context与系统服务SystemServiceRegistry.md) 第 3–4 节：`SystemServiceRegistry` 有两类服务工厂：
- **`CachedServiceFetcher`（127 个）**：缓存在每个 `ContextImpl.mServiceCache[]` 里，随 `Activity` 一起销毁，一般不跨生命期泄漏；
- **`StaticServiceFetcher`（静态单例，全进程唯一）**：只创建一次、永不释放！如果某个系统服务或自定义扩展服务在 `StaticServiceFetcher.createService(ContextImpl ctx)` 中直接保存了传入的 `Activity` `ContextImpl` 而不取 `ctx.getApplicationContext()`，或者将 `Activity` 传给静态持有的系统管理器（如早期版本的 `AudioManager`、`ClipboardManager`、`MediaRouter`），**第一个调用该服务的 `Activity` 就会被进程级静态单例永久钉死！**

### 4.2 经典系统级 Bug：`InputMethodManager`（IMM）反持 `DecorView`
`InputMethodManager` 是全进程单例，负责协调输入法软键盘与当前焦点输入框。在 `frameworks/base/core/java/android/view/inputmethod/InputMethodManager.java`:468、853-854 中，`IMM` 内部持有 `mCurRootView`（`ViewRootImpl`），并通过 `ImeFocusController` 记录 `mServedView` 与 `mNextServedView`（`InputMethodManager.java`:935-942）。
- **泄漏机理**：当带输入框的 `Activity` 关闭时，如果输入法切换或窗口销毁时序在部分 Android 历史版本（尤其是 Android 4.x–9.x）未能及时触发 `ImeFocusController.onWindowDismissed()` / `onViewDetachedFromWindow()`（`core/java/android/view/ImeFocusController.java`:228-242）清空引用，`IMM` 单例就会一直攥着 `mNextServedView` / `mCurRootView` → `DecorView` → `Activity`！直到用户打开下一个界面输入时覆盖它，前一个已销毁的 `Activity` 才被意外释放（俗称“最后一个输入页面的延迟/幽灵泄漏”）。
- **Android 13 现状**：AOSP 10–13 已通过 `ImeFocusController` 在窗口关闭/Detach 时严格清理状态显著改善了该问题，但在老设备兼容测试（LeakCanary 默认把部分旧系统 IMM 路径标为 Known Android Library Leak）时仍会看到类似引用链。

### 4.3 `ResourcesManager` 与派生主题包装链
`ResourcesManager` 是进程全局单例，但为防止泄漏，它在 `mResourceReferences` 与 `ActivityResources` 中刻意使用 **`WeakReference<Resources>`**（`core/java/android/app/ResourcesManager.java`:131、245、280）来缓存资源对象，确保 `Activity` 销毁后资源引用可被 GC 回收。但请注意：**如果业务层自己把 `activity.getResources()` 或派生出的 `ContextThemeWrapper` 塞进静态缓存，`ContextThemeWrapper.mBase` 依然强指着 `Activity`，`ResourcesManager` 的弱引用救不了你。**

---

## 5. 本篇小结

1. **引用爆炸是核心危害**：`ContextImpl.mOuterContext` 与 `Activity`/`PhoneWindow`/`DecorView` 形成强联通图，漏一个等于锁死整页内存。
2. **认清 6 类 GC Root**：静态字段之外，`ThreadLocal`、主线程 `MessageQueue`、JNI Global Ref、Binder 内核 `Stub` 强引用与系统注册表同样能钉死 `Activity`。
3. **框架三道兜底不防业务强引用**：`closeAllExceptView`（`WindowLeaked`）与 `removeContextRegistrations`（`IntentReceiverLeaked`/`ServiceConnectionLeaked`）只清系统侧资源，业务强引用依然导致 OOM。
4. **警惕框架自身耦合点**：`StaticServiceFetcher` 静态系统服务、输入法 `IMM` 焦点缓存及未手动 `destroy()` 的 `WindowContext`。

摸清了原理与框架审计机制后，下一篇 `09b` 将直接把镜头对准一线开发中最常踩、也最隐蔽的 **12 大高频与现代 Context 泄漏场景**，逐一给出反模式、GC Root 路径、源码机理与标准解法。

---

[← 上一篇：08 Context 与组件启动 IPC](08-Context与组件启动IPC.md) | [返回总目录](README.md) | [下一篇：09b 高频与现代 Context 泄漏全景解剖 →](09b-高频与现代Context泄漏全景解剖.md)
