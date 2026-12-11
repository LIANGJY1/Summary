# 02. ApplicationContext 与 Application 生命周期

`getApplicationContext()` 几乎是 Android 开发中解决内存泄漏时被提及最多的方法，但面试中常被追问：它返回的到底是不是 `ContextImpl`？它和 `getBaseContext()` 有什么本质差异？`Application` 单例在进程启动与异常恢复时是如何保证不重复创建的？

---

## 2.1 `getApplicationContext()` 的本质与三层委托链

**`getApplicationContext()` 返回的不是 `ContextImpl`，而是进程内唯一的 `Application` 实例本身（`Application` 继承自 `ContextWrapper`）。**

```mermaid
flowchart LR
    Call["任意组件.getApplicationContext()"] -->|"1. ContextWrapper.mBase"| CI["ContextImpl.getApplicationContext()"]
    CI -->|"2. mPackageInfo.getApplication()"| LA["LoadedApk.getApplication()"]
    LA -->|"3. 返回缓存引用"| App["Application 实例"]
```

| 委托层级 | 执行逻辑 | 源码锚点 |
| --- | --- | --- |
| **1. `ContextWrapper`** | 直接委托给 `mBase.getApplicationContext()` | `core/java/android/content/ContextWrapper.java`:154-158 |
| **2. `ContextImpl`** | 若 `mPackageInfo != null` 则返回 `mPackageInfo.getApplication()`，否则回退 `mMainThread.getApplication()` | `core/java/android/app/ContextImpl.java`:2447-2450 |
| **3. `LoadedApk`** | 直接返回内部缓存的 `mApplication` 字段 | `core/java/android/app/LoadedApk.java`:202-204 |

### 为什么 `Application` 和它的 `baseContext` 是两个对象？
`Application` 本身是一个 `ContextWrapper`，它的 `mBase` 指向通过 `ContextImpl.createAppContext()` 创建的独立 `ContextImpl`，而该 `ContextImpl` 的 `mOuterContext` 指回 `Application` 本体。
- **`getApplicationContext()` vs `getBaseContext()`**：在 `Activity` 中调用 `getBaseContext()` 拿到的是这个 `Activity` 专属的 `ContextImpl`（带窗口令牌和主题，生命周期随 `Activity`）；而调用 `getApplicationContext()` 拿到的是进程级 `Application` 对象（无窗口令牌与页面主题，生命周期与进程一致）。
- **为什么单例必须持 `ApplicationContext`**：`Application` 与进程同寿，长寿命单例持有它属于合法进程级引用；而持有 `Activity` 上下文会阻止短生命周期页面及整棵视图树回收。

---

## 2.2 `Application` 创建与三级防重：`makeApplicationInner()`

**应用进程内同包 `Application` 实例由 `LoadedApk.makeApplicationInner()` 负责构建，通过三级防重机制确保进程级单例唯一性。**

```java
if (mApplication != null) {
    return mApplication;
}
...
ContextImpl appContext = ContextImpl.createAppContext(mActivityThread, this);
app = mActivityThread.mInstrumentation.newApplication(cl, appClass, appContext);
appContext.setOuterContext(app);
mApplication = app;
```
*源码：`core/java/android/app/LoadedApk.java`:1600-1635*

| 防重层级 | 检查目标 | 设计意图 |
| --- | --- | --- |
| **1. 实例级** | `LoadedApk.mApplication != null` | 同一 `LoadedApk` 已初始化过直接返回，这是最常用的命中分支 |
| **2. 进程级** | `ActivityThread.mAllApplications` 集合校验 | 防止同进程内因特殊加载路径重复登记相同 `Application` |
| **3. 开关控制** | `allowDuplicateInstances` 标志 | 仅在特定测试或隔离多实例加载场景下显式放行 |

实例反射创建由 `Instrumentation.newApplication()` 执行（`core/java/android/app/Instrumentation.java`:1184-1193），构造后立即调用 `app.attach(appContext)`，内部完成两件事：调用 `attachBaseContext(appContext)` 绑定 `mBase`，并通过 `ContextImpl.getImpl(context).mPackageInfo` 缓存 `mLoadedApk`。

> **两处创建调用点的分工**：正常冷启动时，`Application` 在 `ActivityThread.handleBindApplication()` 中创建（`ActivityThread.java`:7397）；而 `performLaunchActivity()` 内部也会调用 `r.packageInfo.makeApplicationInner()`（`core/java/android/app/ActivityThread.java`:3976），作为异常场景下 `Application` 尚未初始化时的存在性检查与补建入口（正常情况下命中 `mApplication != null` 直接返回）。

---

## 2.3 生命周期时序与真机行为边界

1. **严格回调顺序**：`Application.attachBaseContext()` → `ContentProvider.onCreate()` → `Application.onCreate()`。由于 `Application.onCreate()` 在主线程同步执行并直接阻塞首个组件的启动，因此重型 SDK 初始化应采用延迟按需初始化或异步预热，避免拖慢冷启动首帧（`core/java/android/app/Application.java`:256-260）。
2. **为什么 `onTerminate()` 在真机上不回调？**
   `Application.onTerminate()` 仅在模拟环境进程退出时作为通知钩子回调；真机环境下，Android 系统在内存回收或强杀时直接向内核发送信号终止进程，不会等待 Java 层执行 `onTerminate()`（`Application.java`:272-279）。因此**绝不能将重要数据落盘或资源清理逻辑放在 `onTerminate()` 中**。
3. **配置与内存修剪回调**：`onConfigurationChanged`、`onLowMemory`、`onTrimMemory` 通过 `ComponentCallbacksController` 分发。从 **Android 13（targetSdk >= T）** 起，在 `attachBaseContext()` 之前调用 `registerComponentCallbacks()` 将直接抛出异常（`Application.java`:361-376）。

---

## 2.4 全局回调注册与内存泄漏风险

**向 `Application` 注册全局回调时，若传入隐式持有 `Activity` 的非静态内部类或 Lambda 且未对称反注册，进程级 `Application` 将反向阻止该 `Activity` 被 GC 回收。**

```mermaid
flowchart LR
    App["Application (进程级 GC Root)"] -->|"mActivityLifecycleCallbacks / mComponentCallbacks"| CB["未反注册的非静态内部类/Lambda 回调"]
    CB -->|"this$0 / 闭包引用"| Act["已销毁 Activity (阻止 GC 回收)"]
```

- `registerActivityLifecycleCallbacks()` 支持 Pre / 正常 / Post 三阶段拦截全进程页面生命周期（`Application.java`:395-408），是 LeakCanary 与性能监控 SDK 的核心接入点；
- 若业务页面临时注册了 `ActivityLifecycleCallbacks` 或 `ComponentCallbacks`，必须在对应销毁生命周期对称调用 `unregister*`（详见 [09b 篇第 9 节](09b-高频与现代Context泄漏全景解剖.md)）。

---

## 2.5 多进程隔离与定制 `Application`

当清单中使用 `android:process=":remote"` 等声明多进程组件时，系统会为每个进程独立 fork 并完整执行一次 `ActivityThread.main()` → `handleBindApplication()`：
- 每个进程拥有独立的虚拟机堆、`LoadedApk` 与 `Application` 实例，**静态变量与内存单例无法跨进程共享**，跨进程状态同步必须通过 Binder / `ContentProvider` / 进程间通信机制实现；
- 从 **Android 13** 起，`LoadedApk` 支持通过 `mAppClassNamesByProcess` 为不同进程映射不同的 `Application` 子类（`core/java/android/app/LoadedApk.java`:1615-1623），避免辅助进程（如推送、WebView 进程）重复执行主进程的庞大初始化逻辑。

---

[← 上一篇：01 ContextImpl 创建全流程](01-ContextImpl创建全流程.md) | [返回总目录](README.md) | [下一篇：03 Context 与四大组件协作 →](03-Context与四大组件协作.md)
