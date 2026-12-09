# 第 9 章 `Notification` 系统渲染与交互闭环：`RemoteViews`、系统窗与 `PendingIntent`

第 8 章走通了 `NMS` 对通知数据的校验、排序与入账。但此时应用进程已经交差离场，甚至可能早就被系统回收了——屏幕下拉栏里那些精美卡片究竟是在哪个进程、哪个窗口里画出来的？

**为什么应用传入的自定义布局 `RemoteViews` 明明能在系统进程显示，却连个自定义的 `MyCustomTextView` 都不能用？下拉通知栏里同时挂着几十条不同应用的通知，WMS 里到底建了几十个窗口，还是只有一个？** 本章从 `NotificationListener` 到 `RemoteViews` 回放、`TYPE_NOTIFICATION_SHADE` 系统窗口以及 `PendingIntent` 交互回环，走完系统托管渲染的全过程。

---

## 9.1 从 `NMS` 到 `SystemUI`：特权监听者与 `NotifPipeline`

**`SystemUI` 在通知架构里并不是什么“特权后门”，它本质上是 `NMS` 通过 `NotificationListenerService` 协议注册的一个系统级观察者——只不过它同时负责把收到的数据渲染到屏幕上。**

当 `NMS.PostNotificationRunnable` 完成入账与排序后，通过 `NotificationListeners.notifyPostedLocked()` 向所有已注册的监听服务广播 `onNotificationPosted(StatusBarNotification, RankingMap)`。在 `SystemUI` 进程中：
1. **`NotificationListener.onNotificationPosted()`**（`frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/NotificationListener.java:140`）接住跨进程投递来的 `StatusBarNotification`（内含 `Notification` 数据载荷与发布包名/UID）；
2. **Android 13 新版管线（`NotifPipeline`）**：经过 `GroupCoalescer` 聚合后送入 `NotifCollection`，生成 `SystemUI` 内存中的核心模型 `NotificationEntry`，再依次流经 `NotifCoordinators`（分组、过滤、气泡、以及下一章的 `HeadsUpCoordinator` 协调器）与 `ShadeListBuilder` 完成最终列表渲染。

---

## 9.2 `RemoteViews` 跨进程渲染本质：操作指令录制与白名单回放

**`RemoteViews` 跨进程传递的根本不是 `View` 对象或内存树，而是一份可序列化的操作指令清单（`Action` 列表）；由 `SystemUI` 进程用原应用资源加载布局并逐条回放指令，从而实现跨进程绘制与安全隔离。**

`View` 对象绑定了大量应用进程内存上下文、绘制回调与 `Handler`，无法序列化跨 Binder 传递。Android 创造性地用**命令模式（Command Pattern）**绕开了这个限制：
- **应用端录制**：调用 `remoteViews.setTextViewText(id, "你好")`、`setOnClickPendingIntent(id, pi)` 时，并没有操作任何真实控件，而是往内部 `ArrayList<Action> mActions` 里追加一条轻量 `Action`（如 `ReflectionAction`、`SetOnClickResponse`）；
- **`SystemUI` 端回放**：当 `SystemUI` 准备渲染通知卡片时，调用 `RemoteViews.apply()` → `inflateView()` → `performApply()`（`frameworks/base/core/java/android/widget/RemoteViews.java:5567-5597`）：

```java
private View inflateView(Context context, RemoteViews rv, @Nullable ViewGroup parent,
        @StyleRes int applyThemeResId, @Nullable ColorResources colorResources) {
    final Context contextForResources =
            getContextForResourcesEnsuringCorrectCachedApkPaths(context);
    ...
    Context inflationContext = new RemoteViewsContextWrapper(context, contextForResources);
```

注意第 5592–5597 行的精妙设计：`SystemUI` 根据原应用包名构造一个能读取原应用 APK 资源的 `contextForResources`，在 `SystemUI` 进程里 `LayoutInflater.inflate()` 出真实 `View` 树，再逐条反射执行 `mActions` 修改文本、图片或绑定点击事件。

**为什么 `RemoteViews` 禁止使用自定义 `View` 和大部分第三方控件？**
因为这段 `inflate` 代码是跑在拥有高系统权限的 **`SystemUI` 进程**里的！如果允许任意第三方 App 在通知里塞入自己的 `CustomView` 类，就等于允许第三方代码直接注入并运行在 `SystemUI` 进程内，会瞬间击穿进程沙盒与系统安全。因此 `LayoutInflater` 在 `RemoteViews` 膨胀时强制校验 `@RemoteView` 注解白名单（仅允许 `TextView`、`ImageView`、`LinearLayout`、`ProgressBar` 等极少数系统基础控件）。

---

## 9.3 承载通知的系统窗口：单一的 `TYPE_NOTIFICATION_SHADE`

**下拉通知栏里的几十条通知，在 WMS 里并不是几十个独立窗口——整个通知面板共用 `SystemUI` 在开机时创建的唯一一张 `TYPE_NOTIFICATION_SHADE`（2040）系统窗口。**

直接看 `frameworks/base/packages/SystemUI/src/com/android/systemui/shade/NotificationShadeWindowControllerImpl.java:234-259`：

```java
public void attach() {
    mLp = new LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            LayoutParams.TYPE_NOTIFICATION_SHADE,
            LayoutParams.FLAG_NOT_FOCUSABLE
                    | LayoutParams.FLAG_TOUCHABLE_WHEN_WAKING
                    | LayoutParams.FLAG_SPLIT_TOUCH
                    | LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    | LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
            PixelFormat.TRANSLUCENT);
    mLp.token = new Binder();
    mLp.gravity = Gravity.TOP;
    ...
    mWindowManager.addView(mNotificationShadeView, mLp);
}
```

对照第一卷的窗口知识，这 20 行代码信息量极大：
1. **一个全屏常驻容器**：`MATCH_PARENT × MATCH_PARENT`，窗口类型 `TYPE_NOTIFICATION_SHADE`（2040），在 `WindowContainer` 树中的层级高于普通应用、Dialog 与 `TYPE_APPLICATION_OVERLAY`（2038）悬浮窗；
2. **一条通知就是一个子 View**：每条通知卡片（`ExpandableNotificationRow`）只是被插进 `mNotificationShadeView` 内部滚动列表里的一个普通子 `View`，**并不产生新的 `ViewRootImpl` 与 WMS `WindowState`**——这也彻底解释了为什么通知在应用进程被杀后依然能完整展示在下拉栏里；
3. **默认 `FLAG_NOT_FOCUSABLE`**：未展开输入（如快捷回复）时，它不抢应用焦点；当用户下拉展开面板或点击内嵌快捷回复框时，`SystemUI` 动态更新 `mLp.flags` 去掉 `FLAG_NOT_FOCUSABLE`，让用户能正常输入与按返回键收起面板。

```mermaid
sequenceDiagram
    participant App as "应用进程"
    participant NMS as "NMS (system_server)"
    participant SysUI as "SystemUI (NotificationShade)"
    participant WMS as "WMS (TYPE_NOTIFICATION_SHADE)"

    App->>NMS: "notify() (含 RemoteViews / PendingIntent)"
    NMS-->>SysUI: "NotificationListener.onNotificationPosted()"
    SysUI->>SysUI: "NotifPipeline → RemoteViews.apply() 生成子 View"
    SysUI->>WMS: "开机已建唯一窗口 (2040), 此处仅 View 树重绘上屏"
    Note over SysUI: "用户点击通知卡片或 Action 按钮"
    SysUI->>App: "NotificationClicker → PendingIntent.send() 以原应用身份拉起组件"
```

---

## 9.4 交互回环：`PendingIntent` 如何跨越进程与权限边界？

**应用进程死掉后，用户点击通知依然能精准打开应用页面或触发广播，靠的是 `PendingIntent`——一种存放在 `system_server`（AMS/ATMS）中的“延迟授权令牌”。**

普通 `Intent` 只是一段数据，而 `PendingIntent` 内部持有由 AMS 签发的 `IIntentSender` Binder 引用：
- 当用户点击通知卡片时，触发 `NotificationClicker.onClick()`（`NotificationClicker.java:67`）→ `StatusBarNotificationActivityStarter`；
- `SystemUI` 调用 `pendingIntent.send()`，请求进入 `system_server` 中的 `ActivityTaskManagerService` / `ActivityManagerService`；
- 系统核对后，**以当初创建该 `PendingIntent` 的原应用 UID 与身份**去启动目标 `Activity`、`Service` 或发送 `Broadcast`，同时豁免普通后台启动限制；
- 若通知标记了 `FLAG_AUTO_CANCEL`（`setAutoCancel(true)`），`SystemUI` 还会同步通知 `NMS` 将该通知从列表清除；若是快捷回复（`RemoteInput`），则由 `NotificationRemoteInputManager` 把用户输入文本塞进回传 `Intent` 触发原应用的 `PendingIntent`。

> **车机差异提示**：AAOS 车机通知中心在 `packages/apps/Car/Notification/` 下实现了独立的 `CarNotificationViewAdapter` 与模板化卡片体系，出于驾驶防分心考虑，车机端往往对第三方自定义 `RemoteViews` 采取更保守的降级或模板渲染策略，同时在行车态（UXR 限制）自动折叠复杂操作按钮或限制直接跳转到设置/列表深层页面。

---

## 9.5 实战排查与避坑指南

### 场景 1：通知包含自定义 `RemoteViews` 时直接发不出来，logcat 报 `Bad notification posted`
- **现象**：通知使用自定义布局后调用 `notify()` 无效，或引发 `RemoteServiceException: Bad notification posted from package ...: Couldn't expand RemoteViews`。
- **根因**：① 自定义布局 XML 中混入了不被 `@RemoteView` 白名单支持的控件（如 `ConstraintLayout`、`RecyclerView` 或自定义 `View`）；② 给 `RemoteViews` 传了未经缩放的超大 `Bitmap`，导致跨 Binder 传输超过 1MB 限制或 `SystemUI` 膨胀崩溃。
- **排查命令**：`adb logcat -s NotificationService StatusBar | grep -E "Couldn't expand|Bad notification|TransactionTooLarge"`。
- **结论**：自定义通知布局严格限制使用系统基础 View（`LinearLayout`、`RelativeLayout`、`FrameLayout`、`TextView`、`ImageView`、`ProgressBar` 等），大图标必须先压缩尺寸。

### 场景 2：列表有多条同类型通知，点击任意一条打开的 Extras 数据全是最后一条的
- **现象**：同时弹出 3 条不同订单通知，点第 1 条跳进去却显示第 3 条订单详情。
- **根因**：构造 `PendingIntent.getActivity(context, requestCode, intent, flags)` 时，`requestCode` 全部传了 `0`，且 `Intent` 的 `action/data` 相同（`Intent.filterEquals()` 返回真，Extras 不参与比较！），同时传了 `FLAG_UPDATE_CURRENT`，导致后一条直接覆盖前一条的 `PendingIntent` Extras。
- **排查命令**：检查构造 `PendingIntent` 时的 `requestCode` 唯一性及 `flags`（Android 12+ 还必须显式指定 `FLAG_IMMUTABLE` 或 `FLAG_MUTABLE`，否则直接崩溃）。
- **结论**：多条独立通知务必传入不同的 `requestCode`（如使用通知 `id`）或设置唯一的 `Intent.setData()`，并按交互需求明确声明 `FLAG_IMMUTABLE` / `FLAG_MUTABLE`。

---

## 9.6 本章核心要点

1. **`SystemUI` 是特权监听与渲染端**：通过 `NotificationListener` 接收 `NMS` 广播，经 `NotifPipeline` 管线处理后统一展示。
2. **`RemoteViews` 传指令不传 View**：应用端录制 `Action` 列表，由 `SystemUI` 进程借助原包资源膨胀并受 `@RemoteView` 白名单严格限制。
3. **单一系统常驻窗口**：所有下拉栏通知均寄生在 `NotificationShadeWindowControllerImpl` 创建的唯一 `TYPE_NOTIFICATION_SHADE`（2040）窗口内部，不是每条通知一个 WMS 窗口。
4. **`PendingIntent` 跨进程保活交互**：由 `system_server` 托管授权令牌，支持应用死亡后以原 UID 身份拉起界面或完成快捷回复。

普通通知已经能安稳躺在下拉栏里等待用户查看。但遇到紧急来电、导航变道或高优先级消息时，用户不可能主动下拉通知栏——系统必须像弹窗一样把卡片直接压到当前界面顶部，几秒后自动收回，这就是**横幅通知（HUN）**。第 10 章将揭开手机与车机 AAOS 在 HUN 上的两套截然不同的窗口实现。

---

[← 上一章：第 8 章 Notification 投递与 NMS 裁决链路](08-Notification投递与NMS裁决链路.md) | [返回总目录](../README.md) | [下一章：第 10 章 横幅通知（HUN）与车机 AAOS 通知架构 →](10-横幅通知HUN与车机AAOS通知架构.md)
