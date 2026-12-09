# 第 6 章 `PopupWindow` 子窗口与定位机制：绕开 `PhoneWindow` 的轻量锚定

在界面开发中，点击右上角“更多”图标弹出下拉菜单，或者在输入框下方弹出联想提示时，我们通常不用 `Dialog`，而是用 `PopupWindow`。与 `Dialog` 不同，`PopupWindow` 不仅能精准贴在某个锚点控件（anchor View）的下方或任意偏移位置，而且在焦点与外部点击行为上也常常令人摸不着头脑——有时候按返回键根本关不掉它，有时候点击弹窗外部却穿透到了底层列表。

**`PopupWindow` 为什么既没有继承 `Dialog`，也没有创建 `PhoneWindow`？它向 WMS 申请的到底是什么窗口类型？为什么在 `Activity.onCreate()` 里直接调用 `showAtLocation()` 会直接崩溃？** 本章从源码把 `PopupWindow` 的子窗口本质和 `computeFlags()` 行为矩阵彻底拆透。

---

## 6.1 轻量容器结构：为什么 `PopupWindow` 不走 `PhoneWindow`？

**`PopupWindow` 直接用自己内部的 `PopupDecorView` 包裹内容视图，跳过 `PhoneWindow` 与 `Window.Callback` 体系，直接调用 `mWindowManager.addView()` 向 WMS 建窗。**

在 `PopupWindow` 的构造与准备阶段（`frameworks/base/core/java/android/widget/PopupWindow.java:1571-1582`）：
- 它没有 `PhoneWindow`，也就没有标题栏、ActionBar、默认系统弹窗边距等冗余结构；
- 它通过 `createPopupDecorView(mContentView)` 把内容视图装进私有内部类 `PopupDecorView extends FrameLayout`（`PopupWindow.java:2530`），如果需要背景或阴影，再在中间套一层 `PopupBackgroundView`；
- 最终调用 `invokePopup(p)` 把 `mDecorView` 交给 `mWindowManager.addView(decorView, p)` 直接进入第 1 章讲的 `WindowManagerGlobal` → `ViewRootImpl` 链路。

正因为没有 `PhoneWindow`，`PopupWindow` 的返回键拦截和点击外部关闭不再依赖 `Window.Callback`，而是全部由 `PopupDecorView` 自己重写 `dispatchKeyEvent()` 和 `onTouchEvent()` 来接管（见 6.4 节）。

---

## 6.2 SubWindow 令牌本质：为什么 `onCreate()` 里弹窗必崩？

**`PopupWindow` 默认创建 `TYPE_APPLICATION_PANEL`（`1000`）子窗口，它的 `LayoutParams.token` 必须是所依附父窗口的 `IWindow` Binder（`View.getWindowToken()`），而非 `Activity` 的 `mAppToken`。**

看 `PopupWindow.showAsDropDown()` 调用 `createPopupLayoutParams()` 的关键传参（`PopupWindow.java:1420`、`1615-1624`）：

```java
// showAsDropDown 中取锚点所在窗口的 Token
final WindowManager.LayoutParams p =
        createPopupLayoutParams(anchor.getApplicationWindowToken());
```

```java
protected final WindowManager.LayoutParams createPopupLayoutParams(IBinder token) {
    final WindowManager.LayoutParams p = new WindowManager.LayoutParams();
    p.gravity = computeGravity();
    p.flags = computeFlags(p.flags);
    p.type = mWindowLayoutType; // 默认 TYPE_APPLICATION_PANEL = 1000
    p.token = token;
    ...
    return p;
}
```

这里极易产生一个命名误解：`anchor.getApplicationWindowToken()` 虽然名字里带 `ApplicationWindow`，但实际上它返回的是**锚点 View 所属最顶层窗口的 `ViewRootImpl.mWindow`（即父窗口的 `IWindow` Binder）**！对照第 2 章 `WMS.addWindow()` 的子窗口分支（`WindowManagerService.java:1492-1504`）：

```java
if (type >= FIRST_SUB_WINDOW && type <= LAST_SUB_WINDOW) {
    parentWindow = windowForClientLocked(null, attrs.token, false);
    if (parentWindow == null) {
        return WindowManagerGlobal.ADD_BAD_SUBWINDOW_TOKEN;
    }
    if (parentWindow.mAttrs.type >= FIRST_SUB_WINDOW
            && parentWindow.mAttrs.type <= LAST_SUB_WINDOW) {
        return WindowManagerGlobal.ADD_BAD_SUBWINDOW_TOKEN;
    }
}
```

这两段源码合在一起，直接解释了两个经典现象：
1. **为什么在 `Activity.onCreate()` / `onResume()` 里直接调 `popupWindow.showAtLocation(decorView, ...)` 会报 `BadTokenException`？**
   在 `onResume()` 之后、`ViewRootImpl.setView()` 完成之前，`Activity` 的 `DecorView` 还没有真正 `attach` 到 `ViewRootImpl` 上，此时 `view.getWindowToken()` 和 `getApplicationWindowToken()` 都是 **`null`**！WMS 找不到对应的父 `WindowState`，立刻返回 `ADD_BAD_SUBWINDOW_TOKEN`。正确做法是通过 `anchor.post { popup.showAsDropDown(anchor) }` 等视图树完成首次附加后再弹。
2. **为什么 `PopupWindow` 不能把另一个 `PopupWindow` 里的控件当成锚点去弹子窗口？**
   第 1499 行明文规定：父窗口本身不能也是子窗口（`FIRST_SUB_WINDOW ~ LAST_SUB_WINDOW`）！`getApplicationWindowToken()` 会向上追溯到顶层非子窗口的 `IWindow`，正是为了规避这个限制。

```mermaid
flowchart TB
    AR["ActivityRecord (Token: mAppToken)"]
    AR --> WS_Act["WindowState: Activity 主窗口<br/>(type = 1, IWindow = W_act)"]
    AR --> WS_Dlg["WindowState: Dialog 窗口<br/>(type = 2, 兄弟节点)"]
    WS_Act -->|"attrs.token = W_act"| WS_Pop["WindowState: PopupWindow<br/>(type = 1000 TYPE_APPLICATION_PANEL, 子节点)"]
```

---

## 6.3 锚定定位与屏幕边界裁切

**`showAtLocation()` 直接按屏幕绝对坐标偏移摆放；`showAsDropDown()` 则以锚点 View 的屏幕坐标为基准，经过垂直防遮挡翻转与水平纠偏后定位，且坐标空间默认受父窗口与屏幕边界裁切。**

在 `showAsDropDown(anchor, xoff, yoff, gravity)` 中，`PopupWindow` 通过 `findDropDownPosition()` 完成四步定位计算：
1. **基准计算**：通过 `anchor.getLocationInWindow()` 与 `getLocationOnScreen()` 换算出锚点左下角（或指定 `gravity` 对齐角）的屏幕坐标；
2. **垂直自适应翻转（`tryFitVertical`）**：如果弹窗向下展开会超出屏幕底部（或输入法遮挡区），在未关闭 `clipToScreen` 的情况下自动尝试**向上翻转**贴在锚点上方；
3. **水平边界纠偏（`tryFitHorizontal`）**：若右侧超出屏幕边缘，则向内推回或调整对齐；
4. **滚动跟随**：`showAsDropDown` 会通过 `attachToAnchor()` 在锚点上注册 `OnAttachStateChangeListener` 与 `ViewTreeObserver.OnScrollChangedListener`，列表滚动时实时调用 `update()` 重算偏移；当锚点从视图树摘除时自动隐藏或更新位置。

---

## 6.4 焦点、背景与返回键行为解密：`computeFlags()` 与 `PopupDecorView`

**`PopupWindow` 的焦点、触摸穿透和返回键关闭能力，完全由 `computeFlags()` 算出的 WMS 标志位与 `PopupDecorView` 的本地事件拦截两层协同决定。**

直接读 `frameworks/base/core/java/android/widget/PopupWindow.java:1656-1701` 的 `computeFlags()`：

```java
if (!mFocusable) {
    curFlags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
    if (mInputMethodMode == INPUT_METHOD_NEEDED) {
        curFlags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
    }
} else if (mInputMethodMode == INPUT_METHOD_NOT_NEEDED) {
    curFlags |= WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
}
if (!mTouchable) {
    curFlags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
}
if (mOutsideTouchable) {
    curFlags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
}
...
if (mNotTouchModal) {
    curFlags |= WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
}
```

再对照 `PopupDecorView` 对返回键与触摸的接管逻辑（`PopupWindow.java:2537-2585`）：

```java
@Override
public boolean dispatchKeyEvent(KeyEvent event) {
    if (event.getKeyCode() == KeyEvent.KEYCODE_BACK
              || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
        ...
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            final KeyEvent.DispatcherState state = getKeyDispatcherState();
            if (state != null && state.isTracking(event) && !event.isCanceled()) {
                dismiss();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    } else { ... }
}

@Override
public boolean onTouchEvent(MotionEvent event) {
    final int x = (int) event.getX();
    final int y = (int) event.getY();

    if ((event.getAction() == MotionEvent.ACTION_DOWN)
            && ((x < 0) || (x >= getWidth()) || (y < 0) || (y >= getHeight()))) {
        dismiss();
        return true;
    } else if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
        dismiss();
        return true;
    } else {
        return super.onTouchEvent(event);
    }
}
```

把这两段代码和第 3 章 `InputMonitor` 的结论串起来，工程里关于 `PopupWindow` 的所有迷思迎刃而解：

| 配置组合 | WMS 拿到的 `flags` | 点击弹窗外部会发生什么 | 按返回键会发生什么 |
| --- | --- | --- | --- |
| `focusable=false, outsideTouchable=false`（默认） | `FLAG_NOT_FOCUSABLE` | 底层页面直接收到触摸，弹窗**不关闭** | 底层 Activity 收到返回键（直接退出页面！） |
| `focusable=false, outsideTouchable=true` | `FLAG_NOT_FOCUSABLE \| FLAG_WATCH_OUTSIDE_TOUCH` | `PopupDecorView` 收到 `ACTION_OUTSIDE` 并 **`dismiss()`**，同时底层也收到点击 | 底层 Activity 收到返回键 |
| `focusable=true`（常见下拉菜单推荐） | 无 `NOT_FOCUSABLE`、无 `NOT_TOUCH_MODAL`（默认模态） | `PopupDecorView` 收到界外 `ACTION_DOWN` 并 **`dismiss()`**，底层被阻塞 | `PopupDecorView.dispatchKeyEvent` 拦截并 **`dismiss()`** |
| `focusable=true, touchModal=false`（API 29+ `setTouchModal(false)`） | 仅 `FLAG_NOT_TOUCH_MODAL` | 底层页面收到点击，弹窗不关（若再加 `outsideTouchable=true` 则两边同时响应且关闭） | `PopupDecorView` 拦截并 **`dismiss()`** |

> **历史冷知识解密**：为什么老教材总说“Android 6.0 之前 `PopupWindow` 必须 `setBackgroundDrawable()` 才能响应返回键和点击外部关闭”？因为在早期版本中，只有设置了 `mBackground != null` 才会套一层 `PopupBackgroundView` 并在容器层触发 `dispatchKeyEvent` / `onTouchEvent`；从 Android 6.0（API 23）起，`PopupWindow` 统一把 `PopupDecorView` 独立出来兜底，即便 `background` 为 `null`，只要设了 `focusable=true` 或 `outsideTouchable=true`，返回键和外部点击就能正常关闭了。

> **车机差异提示**：在 AAOS 车机带物理旋钮/方向盘按键导航的界面上，若 `PopupWindow` 设了 `focusable=false`，用户将无法用旋钮高亮选中弹窗里的菜单项；而一旦设了 `focusable=true`，又要注意在驾驶态切换或弹窗锚点随车机列表动态销毁前主动 `dismiss()`，防止残留模态窗口锁死整屏旋钮焦点。

---

## 6.5 实战排查与避坑指南

### 场景 1：在 `onCreate()` 中调用 `showAtLocation()` 报 `BadTokenException`
- **现象**：页面刚打开时想自动弹引导气泡，直接调用 `popup.showAtLocation(rootView, ...)` 崩溃：`Unable to add window -- token null is not valid`。
- **根因**：`onCreate()` 阶段 `Activity` 的 `DecorView` 尚未执行 `ViewRootImpl.setView()`，此时 `rootView.getWindowToken()` 为 `null`，WMS 子窗口分支校验失败返回 `ADD_BAD_SUBWINDOW_TOKEN`。
- **排查命令**：核对调用栈是否处于 `Activity.onCreate()` / `onStart()` / `onResume()` 同步路径。
- **结论**：使用 `anchor.post(() -> popup.showAsDropDown(anchor))` 或监听 `ViewTreeObserver.OnGlobalLayoutListener` 确保父窗口已附着上屏后再弹出。

### 场景 2：`PopupWindow` 弹出后点返回键，弹窗没关，背后的 `Activity` 却直接关闭了
- **现象**：用户想按返回键关掉浮层菜单，结果整个页面直接退出了。
- **根因**：`PopupWindow` 默认 `mFocusable = false`，`computeFlags()` 添加了 `FLAG_NOT_FOCUSABLE`。根据第 3 章 `WindowState.canReceiveKeys()`，带此标志的窗口不会成为 `FocusedWindow`，系统把 `KEYCODE_BACK` 直接派发给了底层的 `Activity`。
- **排查命令**：`adb shell dumpsys window windows | grep mCurrentFocus`，确认焦点窗口是否仍停留在 `Activity` 而非 `PopupWindow:...`。
- **结论**：需要拦截返回键关闭的弹窗务必调用 `popup.setFocusable(true)`。

---

## 6.6 本章核心要点

1. **无 `PhoneWindow` 的轻骑兵**：`PopupWindow` 用 `PopupDecorView` 直接调 `WindowManager.addView()`，省去了标题栏与主题包裹开销，自己接管按键与触摸。
2. **寄生于父窗口**：默认 `TYPE_APPLICATION_PANEL`（1000）子窗口，`token` 必须是父窗口的 `IWindow`（因此必须等父窗口附着完成后才能弹出，且子窗口下不可再挂子窗口）。
3. **动态锚定**：`showAsDropDown()` 支持垂直翻转、水平防溢出与锚点滚动跟随。
4. **标志位与 `PopupDecorView` 协同**：`mFocusable` 决定是否接管返回键与焦点，`mOutsideTouchable` + `mNotTouchModal` 决定窗外点击是关闭、拦截还是穿透给底层。

至此，第二卷《应用内弹窗篇》全部结束。无论是 `Dialog`、`DialogFragment` 还是 `PopupWindow`，它们有一个共同前提：**窗口都在应用自己的进程里建、由应用自己画**。如果应用退到后台甚至被系统杀死了，或者系统需要统一节流与跨应用展示提示，这三条路全都会失效。从第 7 章开始，我们跨出应用进程边界，进入第三卷《跨进程系统托管篇》。

---

[← 上一章：第 5 章 DialogFragment 托管与重建机制](05-DialogFragment托管与重建机制.md) | [返回总目录](../README.md) | [下一章：第 7 章 Toast：跨 NMS 与 WindowManager 的混血机制 →](../03-系统托管篇/07-Toast跨NMS与WindowManager混血机制.md)
