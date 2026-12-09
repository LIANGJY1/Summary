# 第 4 章 `Dialog` 与 `AlertDialog` 原理：借壳而生的应用级窗口

在第一卷里我们看到，普通应用窗口（`1–99`）必须持有合法的 `ActivityRecord` Token，否则 `WMS.addWindow()` 会直接抛出 `BadTokenException`。然而平时写 `new AlertDialog.Builder(activity).setTitle(...).show()` 时，我们从来没有传过任何 `IBinder` 令牌。

**`Dialog` 看起来像一个独立漂浮的小页面，它内部到底有没有自己的 `Window`？为什么传入 `Activity` 时无需手动配置 `token` 就能合法上屏，传入 `ApplicationContext` 却会立刻崩溃？它和 `Activity` 之间究竟是父子关系还是兄弟关系？** 本章从源码把 `Dialog` 与 `AlertDialog` 的装配、显示与销毁闭环彻底拆清。

---

## 4.1 构造期装配：自己的 `PhoneWindow`，别人的 `WindowManager`

**`Dialog` 拥有自己独立的 `PhoneWindow` 与 `DecorView`，但它的 `mWindowManager` 直接取自传入的 `Activity`——借此在 `addView()` 时自动继承 `Activity` 的 `mAppToken`。**

直接看 `frameworks/base/core/java/android/app/Dialog.java:192-216` 的核心构造器：

```java
Dialog(@UiContext @NonNull Context context, @StyleRes int themeResId,
        boolean createContextThemeWrapper) {
    if (createContextThemeWrapper) {
        if (themeResId == Resources.ID_NULL) {
            final TypedValue outValue = new TypedValue();
            context.getTheme().resolveAttribute(R.attr.dialogTheme, outValue, true);
            themeResId = outValue.resourceId;
        }
        mContext = new ContextThemeWrapper(context, themeResId);
    } else {
        mContext = context;
    }

    mWindowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);

    final Window w = new PhoneWindow(mContext);
    mWindow = w;
    w.setCallback(this);
    w.setOnWindowDismissedCallback(this);
    ...
    w.setWindowManager(mWindowManager, null, null);
    w.setGravity(Gravity.CENTER);

    mListenersHandler = new ListenersHandler(this);
}
```

短短二十几行，藏着理解 `Dialog` 的全部密码：
1. **`context.getSystemService(Context.WINDOW_SERVICE)` 是分水岭**：如果传入的是 `Activity`（它覆写了 `getSystemService`，返回绑定了 `Activity` 自身 `mAppToken` 的局部 `WindowManagerImpl`），那么 `mWindowManager` 就天然携带了这个 `Activity` 的身份证；如果传入的是 `ApplicationContext`，拿到的 `WindowManagerImpl` 没有 `mParentWindow` 与 `mAppToken`，后续 `show()` 必报 `BadTokenException`。
2. **`new PhoneWindow(mContext)`**：`Dialog` 不是把 View 塞进 `Activity` 的 View 树里，而是正经新建了一套 `PhoneWindow`（以及自己的 `DecorView`）。
3. **居中、独立窗口、无标题**：`w.setWindowManager(mWindowManager, null, null)` 将刚拿到的 `WindowManagerImpl` 包装进 `Dialog` 自己的 `PhoneWindow`；`w.setCallback(this)` 让 `Dialog` 自己接管按键与触摸回调，不再经过 `Activity`。

```mermaid
flowchart LR
    Act["Activity<br/>(持 mAppToken)"] -->|"getSystemService(WINDOW_SERVICE)"| ActWM["Activity 的 WindowManagerImpl<br/>(mParentWindow = Activity.PhoneWindow)"]
    Dlg["Dialog"] -->|"1. 复用 mWindowManager"| ActWM
    Dlg -->|"2. new PhoneWindow(mContext)"| DlgPW["Dialog 的 PhoneWindow<br/>(mDecor / type = TYPE_APPLICATION = 2)"]
    Dlg -->|"3. show() → addView(mDecor, l)"| WMG["WindowManagerGlobal"]
    ActWM -->|"adjustLayoutParamsForSubWindow<br/>自动填充 wp.token = Activity.mAppToken"| WMG
    WMG -->|"IWindowSession.addToDisplayAsUser"| WMS["WMS: 挂入同一个 ActivityRecord 下"]
```

因此，`Dialog` 与 `Activity` 在 WMS `WindowContainer` 树里并不是“子窗口挂在父窗口下”的父子关系，而是**挂在同一个 `ActivityRecord` 容器下的兄弟关系**：`Activity` 窗口类型是 `TYPE_BASE_APPLICATION`（1），`Dialog` 窗口类型是默认 `TYPE_APPLICATION`（2），同属一个 `ActivityRecord`、`type=2` 自然排在 `type=1` 之上。

---

## 4.2 `show()` 到 `dismiss()` 的生命周期与交互接管

**`Dialog.show()` 延迟执行 `onCreate()` 并通过 `mWindowManager.addView(mDecor, l)` 向 WMS 注册新窗口；按返回键与点击窗外关闭则由 `Dialog` 实现的 `Window.Callback` 亲自兜底。**

看 `frameworks/base/core/java/android/app/Dialog.java:311-353` 的 `show()` 主干：

```java
public void show() {
    if (mShowing) {
        if (mDecor != null) {
            ...
            mDecor.setVisibility(View.VISIBLE);
        }
        return;
    }
    mCanceled = false;
    if (!mCreated) {
        dispatchOnCreate(null);
    } else {
        final Configuration config = mContext.getResources().getConfiguration();
        mWindow.getDecorView().dispatchConfigurationChanged(config);
    }
    onStart();
    mDecor = mWindow.getDecorView();
    ...
    WindowManager.LayoutParams l = mWindow.getAttributes();
    ...
    mWindowManager.addView(mDecor, l);
    mShowing = true;
    sendShowMessage();
}
```

需要注意两个工程细节：
- **延迟创建**：`new Dialog()` 或 `AlertDialog.Builder.create()` 时，只要还没调用 `show()`，`onCreate()` 不会执行，`mDecor` 也不会上屏；只有在首次 `show()` 时才触发 `dispatchOnCreate()` → `onStart()` → `mWindowManager.addView()`。
- **`hide()` 与 `dismiss()` 的天壤之别**：`hide()` 只是把 `mDecor.setVisibility(View.GONE)`，窗口依然挂在 WMS 和 `WindowManagerGlobal` 里；只有 `dismiss()` 才会切回主线程 Handler 执行 `dismissDialog()`（`Dialog.java:370-401`），调用 `mWindowManager.removeViewImmediate(mDecor)` 彻底拆除 `ViewRootImpl` 与 WMS `WindowState`。

### 返回键与窗外点击如何工作？
因为构造期调用了 `w.setCallback(this)`，`Dialog` 的 `PhoneWindow` 收到事件时会直接转给 `Dialog`：
- **返回键**：`PhoneWindow` 拦截 `KEYCODE_BACK` 后回调 `Dialog.onBackPressed()`，当 `mCancelable` 为真时调用 `cancel()`（触发 `OnCancelListener` 再连带 `dismiss()`）。
- **点击窗外**：`Dialog` 默认没有设置 `FLAG_NOT_TOUCH_MODAL`，因此它是一个**模态窗口**——点击弹窗区域外部的坐标依然落在 `Dialog` 的 `ViewRootImpl` 里，最终触发 `Dialog.onTouchEvent()`（`Dialog.java:775-782`）：

```java
public boolean onTouchEvent(@NonNull MotionEvent event) {
    if (mCancelable && mShowing && mWindow.shouldCloseOnTouch(mContext, event)) {
        cancel();
        return true;
    }
    return false;
}
```

只要 `mCancelable` 和 `setCanceledOnTouchOutside(true)` 都满足，`mWindow.shouldCloseOnTouch()` 判定点击在 `DecorView` 边界外，就会自动取消弹窗；同时，底层 `Activity` 收不到任何窗外触摸事件。

---

## 4.3 `AlertDialog` 与 `AlertController` 装配机制

**`AlertDialog` 本身只是 `Dialog` 的薄壳子类，真正的参数暂存、布局选择与按钮/列表绑定全部委托给内部引擎 `AlertController`。**

日常高频使用的 `AlertDialog.Builder` 采用经典的**建造者延迟装配模式**：
1. 链式调用 `setTitle()`、`setMessage()`、`setPositiveButton()` 时，所有配置仅仅存进 `AlertController.AlertParams P` 的字段里，此时既没有 `Dialog` 也没有任何 `View`；
2. 调用 `Builder.create()`（`frameworks/base/core/java/android/app/AlertDialog.java:1103-1117`）时，才实例化 `AlertDialog`，调用 `P.apply(dialog.mAlert)` 把标题、按钮回调、列表适配器等搬运进 `AlertController`；
3. 调用 `show()` 触发 `AlertDialog.onCreate()` → `mAlert.installContent()`（`frameworks/base/core/java/com/android/internal/app/AlertController.java:265-269`）：

```java
public void installContent() {
    int contentView = selectContentView();
    mWindow.setContentView(contentView);
    setupView();
}
```

`AlertController` 会根据系统/主题样式选中标准弹窗布局 XML，通过 `mWindow.setContentView()` 装入 `AlertDialog` 的 `PhoneWindow`，再在 `setupView()` 里把面板划分为 `topPanel`（标题图标）、`contentPanel`（文本或列表）、`customPanel`（自定义 View）与 `buttonPanel`（三个标准按钮）四大区域，并按需隐藏空区域。

> **车机差异提示**：AAOS 车机平台通常在系统主题层覆盖 `alertDialogTheme`（增大按钮点击热区、加粗字体、配合夜间深色背景），并在驾驶行车态下受限于驾驶安全策略。若车机应用直接硬编码手机小字号自定义布局而不走 `AlertDialog` 主题属性，极易出现文字过小或对比度不达标的问题。

---

## 4.4 实战排查与避坑指南

### 场景 1：`Dialog` 宽度设了 `MATCH_PARENT` 却死活撑不满屏幕
- **现象**：在自定义 `Dialog` 的 XML 根布局写了 `android:layout_width="match_parent"`，弹窗左右依然留着一大圈边距。
- **根因**：`Dialog` 默认主题带有带透明边距的 `windowBackground`（9-patch 背景图内置 padding），且 `PhoneWindow` 默认宽高受主题约束，`DecorView` 的背景内边距把内容区压缩了。
- **排查命令**：使用布局检查器或 `adb shell dumpsys window windows` 查看该 `Dialog` 窗口的 `Frames`（`frame` vs `contentInsets`）。
- **结论**：在 `setContentView()` 之后调用 `window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT))` 清除默认背景内边距，并显式设置 `window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)`。

### 场景 2：多线程或 `Activity` 销毁后调用 `dialog.dismiss()` 崩溃
- **现象**：异步任务结束时调用 `dialog.dismiss()` 抛出 `IllegalArgumentException: View=DecorView@... not attached to window manager` 或 `BadTokenException`。
- **根因**：`Activity` 已经销毁，`WindowManagerGlobal.closeAll()` 在前文已经强行把该 `DecorView` 从 `mViews` 中摘除；或者 `Activity` 正在退出，此时再调 `show()` / `dismiss()` 就会命中窗口未附着或 Token 失效。
- **排查命令**：核对崩溃点前后是否缺失 `activity.isFinishing() || activity.isDestroyed()` 及 `dialog.isShowing()` 校验。
- **结论**：跨异步回调操作 `Dialog` 前必须先判宿主 `Activity` 未销毁；更彻底的做法是改用下一章的 `DialogFragment`。

---

## 4.5 本章核心要点

1. **借壳生蛋**：`Dialog` 新建自己的 `PhoneWindow`（`type = TYPE_APPLICATION = 2`），但复用传入 `Activity` 的 `WindowManagerImpl`，自动继承 `Activity` 的 `mAppToken`。
2. **兄弟关系**：在 WMS `WindowContainer` 树里，`Dialog` 与 `Activity` 挂在同一个 `ActivityRecord` 下，同生共死。
3. **自管回调**：`Dialog` 通过 `w.setCallback(this)` 亲自处理返回键与窗外触摸（模态拦截），`dismiss()` 会切回主线程执行 `removeViewImmediate()`。
4. **`AlertController` 引擎**：`AlertDialog.Builder` 延迟缓存参数到 `AlertParams`，直到 `create()/show()` 才由 `AlertController.installContent()` 装入四大标准面板。

`Dialog` 虽然简单好用，但它有一个致命软肋：只要屏幕旋转或车机分屏尺寸变化触发 `Activity` 重建，裸 `Dialog` 不仅会直接消失，还极易触发第 3 章讲的 `WindowLeaked`。第 5 章将剖析 Google 官方推荐方案 `DialogFragment` 是如何用 Fragment 状态机把这只“野马”收编的。

---

[← 上一章：第 3 章 addWindow 上屏与输入焦点闭环](../01-窗口底座篇/03-addWindow上屏与输入焦点闭环.md) | [返回总目录](../README.md) | [下一章：第 5 章 DialogFragment 托管与重建机制 →](05-DialogFragment托管与重建机制.md)
