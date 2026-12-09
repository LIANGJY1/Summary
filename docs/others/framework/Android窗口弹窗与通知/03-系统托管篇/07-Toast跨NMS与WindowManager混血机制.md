# 第 7 章 `Toast`：横跨 `NMS` 与 `WindowManager` 的混血机制

在很多开发者的直觉里，`Toast` 和 `PopupWindow` 差不多，只是“一个小号的无焦点浮层”。但只要追过源码就会发现一个反直觉的事实：**调用 `Toast.makeText(...).show()` 时，应用进程根本没有直接调用 `WindowManager.addView()`，而是跨进程把请求送进了 `NotificationManagerService`（NMS）。**

更令老 Android 工程师困惑的是：从 Android 11（API 30）开始，在后台 `Service` 里弹纯文本 `Toast` 依然能正常显示，可一旦给 `Toast` 塞了自定义 `View`，到了后台就悄无声息地被系统吃掉！**`Toast` 为什么要绕道 `NMS`？Android 11 之后纯文本 `Toast` 和自定义 `Toast` 到底发生了什么架构分裂？** 本章把这只“混血儿”的跨进程往返彻底走通。

---

## 7.1 双重身份架构：为什么 `Toast` 要找 `NMS` 排队？

**`Toast` 在框架上被设计成“NMS 负责全局队列调度与发证 + WindowManager 负责上屏”的混血架构，目的是防止所有应用同时弹吐司互相覆盖，并回收恶意常驻窗口。**

如果允许每个应用直接用 `WindowManager.addView(TYPE_TOAST)` 弹窗，屏幕上会瞬间叠满十几个应用塞来的广告提示，而且后台应用可以设无限时长赖在屏幕上不走。因此，系统把权限和调度权收归 `system_server` 中的 `NMS`：
- **应用进程侧**：`Toast` 持有回调桩 `TN extends ITransientNotification.Stub`（`Toast.java:599`），负责向 `NMS` 提交入队请求；
- **系统服务侧（`NMS`）**：维护全局唯一串行队列 `mToastQueue`，执行同包数量上限（`MAX_PACKAGE_TOASTS`）、速率限制、超时计时（`SHORT` 2 秒 / `LONG` 3.5 秒），并通过 `mWindowManagerInternal.addWindowToken(windowToken, TYPE_TOAST, ...)` 向 WMS 申请一个**临时 `TYPE_TOAST` 令牌**（`NotificationManagerService.java:3339-3341`）。

---

## 7.2 Android 11+ 的架构大裂变：`TextToast` vs `CustomToast`

**从 Android 11（`CHANGE_TEXT_TOASTS_IN_THE_SYSTEM`）起，纯文本 `Toast` 与自定义 View `Toast` 彻底分道扬镳：纯文本转由 `SystemUI` 进程代画，自定义 View 仍回弹应用进程自画但被禁止在后台弹出。**

直接看 `frameworks/base/core/java/android/widget/Toast.java:193-220` 的 `show()` 分叉源码：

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

这条分叉在 `NMS` 和 `SystemUI` 中形成了两条截然不同的执行路径：

```mermaid
sequenceDiagram
    participant App as "应用进程 (Toast / TN)"
    participant NMS as "NMS (mToastQueue)"
    participant SysUI as "SystemUI (ToastUI / ToastPresenter)"
    participant WMS as "WMS (TYPE_TOAST = 2005)"

    alt "1. 纯文本 TextToast (mNextView == null, A11+)"
        App->>NMS: "enqueueTextToast(pkg, token, text, duration)"
        NMS->>WMS: "addWindowToken(windowToken, TYPE_TOAST)"
        NMS->>SysUI: "StatusBarManagerInternal.showToast(text, windowToken)"
        SysUI->>WMS: "ToastPresenter → WM.addView(TYPE_TOAST, windowToken)"
        Note over NMS,SysUI: "超时后 NMS 通知 SystemUI.hideToast + removeWindowToken"
    else "2. 自定义 CustomToast (mNextView != null)"
        App->>NMS: "enqueueToast(pkg, token, tn, duration)"
        NMS->>NMS: "checkCanEnqueueToast() 拦截后台自定义 Toast!"
        NMS->>WMS: "addWindowToken(windowToken, TYPE_TOAST)"
        NMS->>App: "回调 TN.show(windowToken)"
        App->>WMS: "ToastPresenter → WM.addView(TYPE_TOAST, windowToken)"
        Note over NMS,App: "超时后 NMS 回调 TN.hide() + removeWindowToken"
    end
```

### 为什么两种路径共享同一套 `ToastPresenter` 窗口参数？
无论是 `SystemUI` 的 `ToastUI`（`ToastUI.java:110-133`）还是应用端的 `TN.handleShow()`，最终上屏都统一调用 `ToastPresenter` 构建 `WindowManager.LayoutParams`（`frameworks/base/core/java/android/widget/ToastPresenter.java:139-153`）：

```java
private WindowManager.LayoutParams createLayoutParams() {
    WindowManager.LayoutParams params = new WindowManager.LayoutParams();
    params.height = WindowManager.LayoutParams.WRAP_CONTENT;
    params.width = WindowManager.LayoutParams.WRAP_CONTENT;
    params.format = PixelFormat.TRANSLUCENT;
    params.windowAnimations = R.style.Animation_Toast;
    params.type = WindowManager.LayoutParams.TYPE_TOAST;
    params.setFitInsetsIgnoringVisibility(true);
    params.setTitle(WINDOW_TITLE);
    params.flags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
    setShowForAllUsersIfApplicable(params, mPackageName);
    return params;
}
```

结合第一卷第 3 章的输入焦点知识，第 148–150 行的三枚标志位直接定义了 `Toast` 的交互性格：
- **`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`**：不抢焦点、不拦截返回键、**触摸事件 100% 穿透给底层应用**（`ToastUI` 还会额外调用 `setTrustedOverlay()` 防止被 Android 12+ 非信任触控机制误伤）；
- **`TYPE_TOAST`（2005）+ `NMS` 临时 `windowToken`**：回顾第 2 章 `WMS.addWindow()` 第 1631–1639 行，targetSdk > N_MR1 的应用自己直接传 `TYPE_TOAST` 会被 WMS 拒绝（`ADD_BAD_APP_TOKEN`），必须先由 `NMS` 预先注册 `TYPE_TOAST` 令牌再传回应用端，确保每一只吐司都在 `NMS` 的超时监管之下。

---

## 7.3 后台拦截与关闭通知权限的连坐效应

**在 `NMS.checkCanEnqueueToast()` 中，应用在后台弹出自定义 `Toast`、或者通知权限被用户关闭且不在前台，都会被直接静默丢弃。**

观察 `NotificationManagerService.java:3360-3395` 的入队拦截逻辑：
1. **后台自定义 Toast 拦截**：对于 `isAppRenderedToast`（`callback != null`，即自定义 View），如果应用当前不处于前台重要度（`appIsForeground == false`）且非系统白名单，NMS 直接打印 `Blocking custom toast from package ...` 并丢弃请求；而纯文本 `TextToast` 因为交由安全的 `SystemUI` 渲染标准样式，无法伪造钓鱼界面，因此仍允许在后台排队弹出。
2. **通知总开关连坐**：注意第 3373 行条件 `(notificationsDisabledForPackage && !appIsForeground)`——当用户在系统设置里关闭了某个 App 的“允许通知”开关时，如果该 App 处于后台（例如后台服务弹提示），连同它的普通文本 `Toast` 也会被 `NMS` 一并拦截！

> **车机差异提示**：AAOS `CarSystemUI` 往往通过覆盖 `ToastFactory` 与系统资源配置调整车机 `Toast` 的底部安全边距、圆角与字号，并在多屏环境下通过 `ToastUI.showToast(..., displayId)` 将 `displayContext` 精准锚定到发起调用的屏幕（`ToastUI.java:116-118`）。

---

## 7.4 实战排查与避坑指南

### 场景 1：子线程直接调用 `Toast.makeText(...).show()` 为什么会崩溃（或版本表现不同）？
- **现象**：在后台工作线程直接 `Toast.makeText(context, "hi", Toast.LENGTH_SHORT).show()` 抛出 `RuntimeException: Can't toast on a thread that has not called Looper.prepare()`。
- **根因**：`Toast` 构造时会创建一个关联当前线程 `Looper` 的 `TN` / `Handler`（用于接收 `NMS` 异步回调 `TN.show()` 或 `CallbackBinder` 通知）。若当前线程没有准备 `Looper`，实例化阶段即崩溃。
- **排查命令**：查看崩溃栈中 `new Toast()` → `new TN()` 的线程调用源。
- **结论**：务必切回主线程（`Handler(Looper.getMainLooper())`）调用 `Toast.show()`，不要在临时子线程强行 `Looper.prepare()`（会导致线程泄漏或回调失效）。

### 场景 2：后台 Service 弹自定义 `Toast` 无任何报错却不显示
- **现象**：Android 11+ 设备上，应用退后台后调用 `toast.setView(customView); toast.show();`，既不崩溃也看不到弹窗。
- **根因**：命中 `NMS.checkCanEnqueueToast()` 后台自定义 Toast 拦截策略，请求在 `system_server` 被直接丢弃。
- **排查命令**：
  ```bash
  adb logcat -s NotificationService | grep -i "Blocking custom toast"
  adb shell dumpsys notification --noredact | grep -A 20 "mToastQueue"
  ```
- **结论**：后台提示若只需文本，切回标准 `Toast.makeText()`（不调用 `setView()`）；若需富文本或交互按钮，改用下一章的 `Notification` + 横幅通知（HUN）。

---

## 7.5 本章核心要点

1. **`NMS` 是吐司总管**：所有 `Toast` 都先跨进程入队 `NMS.mToastQueue` 统一排队、限流与计时（2s / 3.5s），并由 `NMS` 向 WMS 申请临时 `TYPE_TOAST` 令牌。
2. **A11+ 文本与自定义双轨分裂**：纯文本 `TextToast` 彻底交由 `SystemUI` 进程 `ToastUI` 代画；自定义 `CustomToast` 仍回弹应用进程 `TN.handleShow()`，且禁止后台弹出。
3. **绝对无焦点无触摸**：`ToastPresenter` 固定注入 `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`，不拦截返回键也不截断底层触摸。
4. **受通知开关管控**：应用通知权限关闭且处于后台时，连同纯文本 `Toast` 也会被 `NMS` 拒绝。

`Toast` 虽然走了一趟 `NMS`，但本质上还是“即显即走、不可点击交互、无历史留痕”的临时浮窗。如果我们希望提示在应用被杀后依然存在、支持点击跳转甚至直接回复，就需要把窗口权彻底让渡给系统——第 8 章正式进入 `Notification` 全链路。

---

[← 上一章：第 6 章 PopupWindow 子窗口与定位机制](../02-应用内弹窗篇/06-PopupWindow子窗口与定位机制.md) | [返回总目录](../README.md) | [下一章：第 8 章 Notification 投递与 NMS 裁决链路 →](08-Notification投递与NMS裁决链路.md)
