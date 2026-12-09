# 第 3 章 `addWindow` 上屏与输入焦点闭环：从像素渲染到 `WindowLeaked`

通过第 2 章的门禁校验后，`WindowState` 已经在 WMS 的 `WindowContainer` 树里安了家。但这仅仅完成了“户口登记”——屏幕上还没有真正画出任何像素，输入系统也不知道这个新弹窗该不该接管返回键、拦截手指点击，还是让触摸事件穿透给底下的应用。

**为什么弹窗加上去以后，有时会抢走整个屏幕的触摸事件，有时却连弹窗里的 `EditText` 都弹不出软键盘？而当页面关闭忘记调用 `dismiss()` 时，`WindowLeaked` 又是被谁抓出来的？** 本章把 `addWindow` 之后的“上屏链路 → 输入焦点裁决 → 销毁审计”彻底闭环。

---

## 3.1 `addWindow` 到首次绘制：`requestLayout` 抢跑与 `relayoutWindow`

**`ViewRootImpl.setView()` 刻意在跨进程调用 `addToDisplayAsUser()` 之前先执行 `requestLayout()`，随后在首次 `performTraversals()` 中通过 `relayoutWindow()` 从 WMS 拿到 `SurfaceControl`，正式打通渲染通道。**

回头看 `frameworks/base/core/java/android/view/ViewRootImpl.java:1235-1261` 的关键顺序：

```java
// Schedule the first layout -before- adding to the window
// manager, to make sure we do the relayout before receiving
// any other events from the system.
requestLayout();
InputChannel inputChannel = null;
if ((mWindowAttributes.inputFeatures
        & WindowManager.LayoutParams.INPUT_FEATURE_NO_INPUT_CHANNEL) == 0) {
    inputChannel = new InputChannel();
}
...
res = mWindowSession.addToDisplayAsUser(mWindow, mWindowAttributes,
        getHostVisibility(), mDisplay.getDisplayId(), userId,
        mInsetsController.getRequestedVisibilities(), inputChannel, mTempInsets,
        mTempControls, attachedFrame, compatScale);
```

这个时序设计非常精妙，一次跨进程调用同时完成三件事：
1. **抢先预约第一帧排版**：`requestLayout()` 向 `Choreographer` 注册下一帧 Vsync 回调，确保窗口一旦登记成功，紧接着就能进入 `performTraversals()` 完成首次测量、布局与绘制。
2. **打通输入双向管道**：除非窗口显式声明 `INPUT_FEATURE_NO_INPUT_CHANNEL`，否则客户端会新建一个空的 `InputChannel` 传给 WMS；WMS 在 `addWindow()` 中调用 `win.openInputChannel(outInputChannel)`（`WindowManagerService.java:1683-1685`）创建一对 `socketpair` 全双工通道，一端留在 `InputDispatcher`，一端带回应用进程交给 `WindowInputEventReceiver`。
3. **申请显存画布（Surface）**：等到 Vsync 到来触发首次 `performTraversals()`（`ViewRootImpl.java:2785`），`ViewRootImpl` 调用 `relayoutWindow()`（`ViewRootImpl.java:8183`）跨进程请求 WMS 计算窗口最终边界（Frame）并创建/关联底层的 `SurfaceControl`。在 Android 13 全面采用的 **BLAST（BufferQueue as a Layer State）** 架构下，应用侧创建 `BLASTBufferQueue` 直接把渲染好的图形缓冲区提交给 SurfaceFlinger 合成（SurfaceFlinger 内部图层合并与透明混合细节超出本章边界，可参阅 [Android 13 窗口透明与合成全链路解剖](../../Android窗口与合成/Android13窗口透明与合成全链路解剖.md)）。

```mermaid
sequenceDiagram
    participant App as "应用 (ViewRootImpl)"
    participant WMS as "WMS (system_server)"
    participant Input as "InputDispatcher"
    participant SF as "SurfaceFlinger"

    App->>App: "1. requestLayout() 预约 Vsync"
    App->>WMS: "2. addToDisplayAsUser(IWindow, attrs, InputChannel)"
    WMS->>WMS: "权限/Token校验 → 建 WindowState 挂树"
    WMS->>Input: "openInputChannel() 建立双向输入通道"
    WMS-->>App: "返回 ADD_OKAY 与初始 Insets"
    Note over App: "下一帧 Vsync 到来 → performTraversals()"
    App->>WMS: "3. relayoutWindow() 请求窗口大小与画布"
    WMS->>SF: "创建 SurfaceControl 并挂入层树"
    WMS-->>App: "返回最新 Frame 与 SurfaceControl"
    App->>App: "measure / layout / draw (BLAST 提交帧)"
    WMS->>Input: "4. InputMonitor.updateInputWindowsLw() 同步窗口输入属性"
```

---

## 3.2 窗口标志与输入焦点闭环：`flags` 如何变成 `InputDispatcher` 的裁决依据

**弹窗弹出后能不能收返回键、点窗外会不会穿透、能不能拉起软键盘，全部由 `LayoutParams.flags` 经 `InputMonitor.populateInputWindowHandle()` 同步给 `InputDispatcher` 共同裁决。**

每次窗口添加、属性更新或显隐变化后，WMS 的 `InputMonitor` 都会把每个 `WindowState` 的实时状态打包进 `InputWindowHandleWrapper`，提交给 Native 层的 `InputDispatcher`（`frameworks/base/services/core/java/com/android/server/wm/InputMonitor.java:244-308`）：

```java
int flags = w.mAttrs.flags;
if (w.mAttrs.isModal()) {
    flags = flags | FLAG_NOT_TOUCH_MODAL;
}
inputWindowHandle.setLayoutParamsFlags(flags);
inputWindowHandle.setInputConfigMasked(
        InputConfigAdapter.getInputConfigFromWindowParams(
                w.mAttrs.type, flags, w.mAttrs.inputFeatures),
        InputConfigAdapter.getMask());

final boolean focusable = w.canReceiveKeys()
        && (mService.mPerDisplayFocusEnabled || mDisplayContent.isOnTop());
inputWindowHandle.setFocusable(focusable);
```

看懂这几行代码，弹窗交互的所有“玄学问题”就全透明了：

### 1. 谁能拿到按键焦点与返回键？（`canReceiveKeys`）
在 `WindowState.canReceiveKeys()`（`frameworks/base/services/core/java/com/android/server/wm/WindowState.java:3192-3205`）中，一个窗口要成为焦点窗口必须同时满足五个条件：
- 窗口可见（`mViewVisibility == View.VISIBLE` 且未退出）；
- **没有设置 `FLAG_NOT_FOCUSABLE`**；
- 所属 `ActivityRecord` 允许接收焦点且未忽略输入；
- 所在屏幕处于焦点（或开启了每屏独立焦点 `mPerDisplayFocusEnabled`）。

一旦某个高优先级窗口满足这些条件，它就会成为 `InputDispatcher` 当前的 `FocusedWindow`，拦截全局按键事件（如 `KEYCODE_BACK`）——**这也是为什么 `Dialog` 默认能拦截返回键，而设了 `FLAG_NOT_FOCUSABLE` 的 `Toast` 或非聚焦悬浮窗收不到返回键。**

### 2. 点在弹窗外部，事件给谁？（四组经典标志位组合）

| `LayoutParams.flags` 组合 | 按键焦点 / 返回键 | 弹窗内部点击 | 弹窗外部点击 | 典型组件形态 |
| --- | --- | --- | --- | --- |
| **默认（`0`）** | 抢焦点，拦截返回键 | 自己消费 | **自己拦下（模态阻塞，底层收不到）** | 普通 `Dialog`（模态弹窗） |
| **`FLAG_NOT_TOUCH_MODAL`** | 抢焦点，拦截返回键 | 自己消费 | **穿透给底层窗口** | 非模态提示框、`PopupWindow(focusable=true)` 特殊配置 |
| **`FLAG_NOT_FOCUSABLE`** | **不抢焦点**，返回键留给底层 | 自己消费 | 自动伴随外部穿透（见下文注记） | 浮窗工具条、非聚焦 `PopupWindow` |
| **`FLAG_NOT_FOCUSABLE \| FLAG_WATCH_OUTSIDE_TOUCH`** | 不抢焦点 | 自己消费 | **自己收到 `ACTION_OUTSIDE`，同时底层也能收到** | 点外部自动关闭的 `PopupWindow` |
| **`FLAG_NOT_TOUCHABLE`** | 视 `NOT_FOCUSABLE` 而定 | **完全穿透** | 完全穿透 | `Toast`、纯视觉水印层 |

> **关键细节**：在 Android 窗口系统中，**只要设置了 `FLAG_NOT_FOCUSABLE`，就会隐式等价于附带了 `FLAG_NOT_TOUCH_MODAL`**（不能既拒绝拿焦点，又霸占全屏所有窗外触摸）。如果想在窗口外点击时既让底层响应、自己又能收到通知关掉弹窗，就必须叠加 `FLAG_WATCH_OUTSIDE_TOUCH`，随后在 `onTouchEvent` 中捕获 `MotionEvent.ACTION_OUTSIDE`。

### 3. 软键盘（IME）联动与 `FLAG_ALT_FOCUSABLE_IM`
软键盘同样也是一个独立窗口，系统在决定“把软键盘放在哪个窗口后面、由哪个窗口接收输入法字符”时，不仅看 `FLAG_NOT_FOCUSABLE`，还要结合 `FLAG_ALT_FOCUSABLE_IM`：如果一个窗口是可聚焦的（未设 `FLAG_NOT_FOCUSABLE`），它默认会和输入法交互；而对于不想弹出输入法的特殊浮窗，或需要让输入法穿透给自己下层窗口的弹窗，就需要通过 `FLAG_ALT_FOCUSABLE_IM` 反转输入法目标匹配规则。

> **车机差异提示**：AAOS 车机通常开启 `mPerDisplayFocusEnabled`（多屏独立焦点，`InputMonitor.java:270`），副驾屏弹出的窗口只会抢占副驾屏的焦点，不会打断主驾屏的语音/硬按键或导航焦点；但使用方控/旋钮导航时，若车机自定义浮窗忘记加 `FLAG_NOT_FOCUSABLE`，极易把原本属于导航界面的旋钮焦点直接吸走。

---

## 3.3 窗口销毁与 `WindowLeaked` 的源码审计闭环

**窗口退出有异步（`die(false)`）与同步（`die(true)` / `removeViewImmediate`）两条路径；而令人头疼的 `WindowLeaked` 并不是发生了真意义上的“内存无法释放”，而是 `Activity` 销毁时 `ActivityThread` 强制扫账时发出的严重告警。**

当开发者正常调用 `dialog.dismiss()` 或 `windowManager.removeView(view)` 时，请求最终进入 `WindowManagerGlobal.removeView()` → `removeViewLocked()`（`WindowManagerGlobal.java:439-505`）：
- `removeView(view)` 默认传入 `immediate = false`，调用 `root.die(false)` 向主线程 Handler 发送 `MSG_DIE` 消息，等到本轮事件或绘制结束后再执行 `doDie()` 清理 `mWindowSession.remove(mWindow)` 并销毁 `SurfaceControl`；
- `removeViewImmediate(view)` 则传入 `immediate = true`，同步立刻执行 `doDie()`，因此**绝对禁止在 `View` 正在执行绘制或触摸分发的回调栈里调用 `removeViewImmediate()`**，否则会破坏正在遍历的状态。

那么，如果开发者在 `Activity` 里弹了一个 `Dialog`（或用 `Activity` 的 `WindowManager` 加了一个悬浮 View），却在 `Activity.finish()` 时忘记 `dismiss()`，会发生什么？

答案在 `ActivityThread.handleDestroyActivity()`（`frameworks/base/core/java/android/app/ActivityThread.java:5482-5504`）：

```java
if (wtoken != null && r.mPendingRemoveWindow == null) {
    WindowManagerGlobal.getInstance().closeAll(wtoken,
            r.activity.getClass().getName(), "Activity");
}
```

`Activity` 销毁时，系统拿着它的 `wtoken` 去进程唯一的 `WindowManagerGlobal` 里执行 `closeAll()` → `closeAllExceptView()`（`frameworks/base/core/java/android/view/WindowManagerGlobal.java:473-490`）：

```java
for (int i = 0; i < count; i++) {
    if ((view == null || mViews.get(i) != view)
            && (token == null || mParams.get(i).token == token)) {
        ViewRootImpl root = mRoots.get(i);

        if (who != null) {
            WindowLeaked leak = new WindowLeaked(
                    what + " " + who + " has leaked window "
                    + root.getView() + " that was originally added here");
            leak.setStackTrace(root.getLocation().getStackTrace());
            Log.e(TAG, "", leak);
        }

        removeViewLocked(i, false);
    }
}
```

这段源码还原了 `WindowLeaked` 的全部真相：
1. **谁在抓泄漏？** `WindowManagerGlobal` 对比 `mParams.get(i).token == token`，把所有还挂在已销毁 `Activity` 令牌下的残留窗口（如未关闭的 `Dialog` 的 `DecorView`）全部揪出来。
2. **为什么堆栈总是指向 `dialog.show()` 那一行？** 每个 `ViewRootImpl` 在创建时记录了当时的调用栈 `root.getLocation()`，打印 `Log.e` 时特意把堆栈替换成当初 `addView()` 的现场，方便开发者一眼定位是谁开的窗没关。
3. **系统已经替你兜底移除了窗口，为什么还必须修复？** 虽然 `closeAllExceptView` 最后调用了 `removeViewLocked(i, false)` 把窗口从 WMS 强行摘除，但它**并不会帮你清理业务代码里 `Dialog` 对 `Activity` 的强引用**，而且如果异步回调还在操作已强制摘除的窗口，极易引发后续空指针或状态错乱。

---

## 3.4 实战排查与避坑指南

### 场景 1：弹窗弹出后，页面上的 `EditText` 死活弹不出软键盘
- **现象**：点击自定义浮窗或弹窗里的输入框，光标不闪烁，软键盘也不弹出。
- **根因**：为了防止弹窗拦截返回键或背景点击，开发者顺手给 `LayoutParams.flags` 加了 `FLAG_NOT_FOCUSABLE`。根据 `WindowState.canReceiveKeys()`，带了该标志的窗口无法成为 `FocusedWindow`，输入法服务（IMMS）也就不会为其拉起软键盘。
- **排查命令**：
  ```bash
  adb shell dumpsys window windows | grep -E "mCurrentFocus|Window #"
  adb shell dumpsys input | grep -E "FocusedWindow|InputWindow"
  ```
- **结论**：需要接收键盘输入的窗口绝不能设置 `FLAG_NOT_FOCUSABLE`；若希望弹窗可输入的同时允许窗外点击穿透给底层，应去掉 `FLAG_NOT_FOCUSABLE`，改用 `FLAG_NOT_TOUCH_MODAL`。

### 场景 2：日志出现 `Activity ... has leaked window DecorView@...`
- **现象**：退出页面或旋转屏幕时，logcat 报错 `android.view.WindowLeaked`，堆栈指向某处 `dialog.show()`。
- **根因**：`Dialog` 绑定了即将销毁的 `Activity` Token，但在 `Activity.onDestroy()` 前没有调用 `dialog.dismiss()`，被 `ActivityThread.handleDestroyActivity()` 触发 `closeAll()` 扫描捕获。
- **排查命令**：直接看 logcat 中 `WindowLeaked` 打印的原始堆栈，定位对应 `Dialog` / 窗口创建点。
- **结论**：在 `Activity.onDestroy()` 中确保 `if (dialog != null && dialog.isShowing()) dialog.dismiss();`，或者直接迁移到由 `FragmentManager` 自动托管销毁的 `DialogFragment`（第 5 章）。

---

## 3.5 本章核心要点

1. **`setView()` 先预约排版再建窗**：`requestLayout()` 抢在 `addToDisplayAsUser()` 之前调度首次绘制，随后在 `performTraversals()` → `relayoutWindow()` 中向 WMS 换取 `SurfaceControl` 上屏。
2. **`InputMonitor` 同步输入属性**：`LayoutParams.flags` 经 WMS 映射为 `InputWindowHandle`，精确控制 `FocusedWindow`（返回键/输入法）与 `TouchableRegion`（模态阻塞 vs 窗外穿透）。
3. **焦点与触摸模态联动**：设 `FLAG_NOT_FOCUSABLE` 会隐式放开窗外触摸；若需“不抢焦点 + 感知外部点击”，需组合 `FLAG_NOT_TOUCH_MODAL` 与 `FLAG_WATCH_OUTSIDE_TOUCH`。
4. **`WindowLeaked` 是 `ActivityThread` 的兜底清理告警**：窗口虽被 `closeAll()` 强行移除，但根因是宿主生命周期结束前未主动 `dismiss()`。

至此，第一卷《窗口底座篇》已将 `WindowManager` 与 WMS 的底层地基完全搭牢。从第 4 章开始进入第二卷《应用内弹窗篇》，看看 `Dialog`、`DialogFragment` 和 `PopupWindow` 是如何在这块底座上构建出截然不同的应用内弹窗体验的。

---

[← 上一章：第 2 章 窗口类型、层级树与权限门禁](02-窗口类型层级树与权限门禁.md) | [返回总目录](../README.md) | [下一章：第 4 章 Dialog 与 AlertDialog 原理 →](../02-应用内弹窗篇/04-Dialog与AlertDialog原理.md)
