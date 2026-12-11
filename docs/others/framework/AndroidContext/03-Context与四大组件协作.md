# 03. Context 与四大组件协作

Android 四大组件在系统调度、界面承载与生命周期模型上各不相同。为什么 `Activity` 需要 `ContextThemeWrapper` 而 `Service` 直接继承 `ContextWrapper`？为什么 `BroadcastReceiver` 和 `ContentProvider` 干脆不继承 `Context`？各自拿到的上下文在能力上有哪些硬性限制？

---

## 3.1 四大组件继承树与设计取舍

**`Activity` 和 `Service` 各自持有专属 `ContextImpl`；`BroadcastReceiver` 与 `ContentProvider` 不是 `Context` 的子类，而是以参数注入方式受限消费 `Context`。**

```mermaid
classDiagram
    class Context
    class ContextWrapper
    class ContextThemeWrapper
    class Activity
    class Service
    class ReceiverRestrictedContext
    class BroadcastReceiver
    class ContentProvider

    Context <|-- ContextWrapper
    ContextWrapper <|-- Service
    ContextWrapper <|-- ContextThemeWrapper
    ContextThemeWrapper <|-- Activity
    ContextWrapper <|-- ReceiverRestrictedContext
    BroadcastReceiver ..> ReceiverRestrictedContext : onReceive(context)
    ContentProvider ..> Context : getContext()
```

### 为什么不让四个组件全部继承 `Context`？
1. **生命周期模型不同**：`Activity`（页面周期）与 `Service`（服务周期）本身就是应用内的长/短上下文主体；而 `BroadcastReceiver` 是一次性回调对象（`onReceive` 结束即完成），`ContentProvider` 是由系统托管的数据访问端点，它们不应该以自身作为“上下文主体”长期向外暴露全部环境能力。
2. **能力隔离需求**：通过把 `Context` 作为参数传入（如 `onReceive(Context, Intent)`），框架可以随时插入受限包装类（如 `ReceiverRestrictedContext`），在不改变 `Receiver` 类结构的前提下精确禁用 `registerReceiver()` 与 `bindService()`。

| 组件 | 继承基类 | 底层 `ContextImpl` | `mContextType` | 窗口令牌 | 核心能力差异 |
| --- | --- | --- | --- | --- | --- |
| `Activity` | `ContextThemeWrapper` | 专属实例 | `ACTIVITY` | `activityToken` | 独立主题隔离；可不带 `NEW_TASK` 启动 `Activity` |
| `Service` | `ContextWrapper` | 专属实例 | `NON_UI` | `null` | 持有 `ServiceRecord` 令牌；无窗口与主题能力 |
| `BroadcastReceiver` | `Object`（非 `Context`） | 复用 `Application` + `ReceiverRestrictedContext` | `NON_UI` | `null` | **禁止** `registerReceiver` 与 `bindService` |
| `ContentProvider` | `Object`（非 `Context`） | `attachInfo` 注入（同包为 `Application`） | `NON_UI` | `null` | 仅绑定一次；初始化早于 `Application.onCreate()` |

*类声明锚点：`ContextWrapper.java`:71、`ContextThemeWrapper.java`:40、`Activity.java`:752、`Service.java`:315、`BroadcastReceiver.java`:52、`ContentProvider.java`:123*

---

## 3.2 `Activity`：主题隔离与窗口绑定

在 `ActivityThread.performLaunchActivity()` 创建专属 `ContextImpl` 后，调用 `Activity.attach()`（`core/java/android/app/Activity.java`:8139-8176）完成四项关键装配：
1. **绑定基底**：调用 `attachBaseContext(context)` 将 `mBase` 指向 `Activity` 专属 `ContextImpl`；
2. **初始化窗口**：构造 `PhoneWindow` 并调用 `mWindow.setWindowManager(...)`，从 `Activity` 上下文获取关联了 `mToken`（`ActivityRecord`）与 `displayId` 的 `WindowManagerImpl`；
3. **视觉上下文豁免**：由于 `Activity` 的 `mContextType` 为 `CONTEXT_TYPE_ACTIVITY`（`isUiContext() == true`），获取 `WINDOW_SERVICE` 不会触发 `StrictMode` 违规报告；
4. **任务栈启动豁免**：调用 `startActivity()` 时，系统将 `Activity` 自身的 `mToken` 传给 ATMS 用于定位所属任务栈，因此**不需要** `FLAG_ACTIVITY_NEW_TASK`。

---

## 3.3 `Service`：专属 `ContextImpl` 与生命周期对账

在 `ActivityThread.handleCreateService()`（`core/java/android/app/ActivityThread.java`:4985-5002）中：
- 框架调用 `ContextImpl.createAppContext()` 为每个 `Service` 实例创建专属的 `ContextImpl`（支持通过 `LoadedApk.createServiceBaseContext()` 工厂钩子定制）；
- 调用 `context.setOuterContext(service)` 与 `service.attach(...)`，存入 `mToken`（即 `ServiceRecord` Binder 凭证），供后续 `stopSelf()`、`startForeground()` 与 AMS 对账状态；
- **销毁期清理**：`handleStopService()` 在回调 `Service.onDestroy()` 之后调用 `scheduleFinalCleanup()`（`ActivityThread.java`:5228），强制清理该 `Service` 上下文名下遗留的广播注册与服务绑定。

---

## 3.4 `BroadcastReceiver`：`ReceiverRestrictedContext` 能力受限原理

`ActivityThread.handleReceiver()`（`core/java/android/app/ActivityThread.java`:4470-4505）直接复用 `Application` 的 `ContextImpl`（不新建实例），但传递给 `onReceive(context, intent)` 的并不是裸 `ContextImpl`，而是经过 `context.getReceiverRestrictedContext()` 包装的 `ReceiverRestrictedContext`（`core/java/android/app/ContextImpl.java`:125-178）：

```java
@Override
public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
    if (receiver == null) {
        return super.registerReceiver(null, filter); // 仅允许读取 sticky 广播
    } else {
        throw new ReceiverCallNotAllowedException(
                "BroadcastReceiver components are not allowed to register to receive intents");
    }
}
```
*源码：`core/java/android/app/ContextImpl.java`:138-156*

- **为什么禁用 `registerReceiver` 与 `bindService`？**
  静态 Manifest `BroadcastReceiver` 在 `onReceive()` 返回后即宣告生命周期结束，系统随时可能回收其包装上下文；若允许在内部异步绑定服务或注册接收器，反注册时机将彻底失控，必然造成系统侧句柄与对象泄漏。因此除 `receiver == null` 读取粘性广播或调用 `peekService()` 查询已绑定服务外，一律抛出 `ReceiverCallNotAllowedException`。
- **关键区分**：`goAsync()` 仅取走 `PendingResult` 延长后台处理窗口，**并不解除 `ReceiverRestrictedContext` 的能力限制**；此外 `ReceiverRestrictedContext` 未覆写 `startActivity()`，透传至 `ContextImpl` 后仍必须携带 `FLAG_ACTIVITY_NEW_TASK`。

---

## 3.5 `ContentProvider`：一次性 `attachInfo()` 装配

在 `ActivityThread.installProvider()`（`core/java/android/app/ActivityThread.java`:7523-7552）中，框架按三个分支选择上下文（同包直接注入 `Application`），随后调用 `provider.attachInfo()`（`core/java/android/content/ContentProvider.java`:2447-2469）：
- 仅在 `mContext == null` 时一次性装配 `mContext` 与读写权限元数据，防止客户端运行期篡改权限边界；
- 随即回调 `ContentProvider.onCreate()`，确保进程对外数据服务在 `Application.onCreate()` 执行前已全部就绪。

---

## 3.6 四大组件内存泄漏风险画像

| 组件 | 生命周期特征 | 内存泄漏常见角色 | 高发根因 |
| --- | --- | --- | --- |
| `Activity` | 短（随页面关闭销毁） | **主要被泄漏对象** | 被单例、非静态 `Handler`、协程、未关闭 `Dialog`/动画强引用持有（见 [09b 篇](09b-高频与现代Context泄漏全景解剖.md)） |
| `Service` | 中/长（后台运行） | **常见引用持有方** | 绑定或回调持有外部 `Activity` 未释放，或未按期 `stopSelf()` |
| `BroadcastReceiver` | 极短（`onReceive`） | **注册表引用持有方** | 动态 `registerReceiver` 未在 `onDestroy` 反注册，触发 `IntentReceiverLeaked`（见 [08 篇](08-Context与组件启动IPC.md)） |
| `ContentProvider` | 进程级常驻 | **持久 GC Root 源头** | 内部静态缓存或未反注册的 `ContentObserver` 持有调用方组件引用 |

---

[← 上一篇：02 ApplicationContext 与 Application 生命周期](02-ApplicationContext与Application生命周期.md) | [返回总目录](README.md) | [下一篇：04 Context 与 PackageManager →](04-Context与PackageManager.md)
