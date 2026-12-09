# 第 5 章 `DialogFragment` 托管与重建机制：用状态机驯服弹窗生命周期

裸用 `Dialog` 在静态页面里一切正常，可一旦遇到屏幕旋转、系统语言切换、深浅色模式切换，或者车机分屏尺寸改变触发 `Activity` 重建，问题就接踵而至：要么窗口突然消失、要么直接抛出 `WindowLeaked`、要么好不容易自己重新弹出来，用户刚填的输入框内容却全丢了。

**`DialogFragment` 并不是某种新的 WMS 窗口类型——在 WMS 眼里，它弹出的依然是一个普通的 `Dialog`（`TYPE_APPLICATION = 2`）。它真正解决的，是如何用 `FragmentManager` 的生命周期与状态保存机制去“托管”这个 `Dialog`。** 本章基于本地 AndroidX Fragment 源码（`X:`），拆解这套托管与重建引擎。

---

## 5.1 本质定位：组合优于继承，Fragment 托管 Dialog

**`DialogFragment` 继承自 `Fragment` 而非 `Dialog`，它内部持有一个 `mDialog` 实例，由 `Fragment` 的事务调度与生命周期回调驱动 `mDialog` 的创建、显示、隐藏与销毁。**

为什么框架自带的 `android.app.DialogFragment` 在 Android 9.0（API 28）已被废弃，全面转向 `androidx.fragment.app.DialogFragment`？因为 Fragment 生态已全部随 Jetpack 独立迭代，能与 `ViewModel`、`SavedStateRegistry` 和宿主 `FragmentActivity` 保持一致的生命周期语义。

`DialogFragment` 最核心的入口 `show(FragmentManager manager, String tag)`（`X:fragment/fragment/src/main/java/androidx/fragment/app/DialogFragment.java:514-521`）根本没有碰任何窗口 API，它只是提交了一个普通的 `FragmentTransaction`：

```java
public void show(@NonNull FragmentManager manager, @Nullable String tag) {
    mDismissed = false;
    mShownByMe = true;
    FragmentTransaction ft = manager.beginTransaction();
    ft.setReorderingAllowed(true);
    ft.add(this, tag);
    ft.commit();
}
```

把 `DialogFragment` 交给 `FragmentManager` 后，整个弹窗的生命周期就立刻对齐到了 `Fragment` 轨道上：

```mermaid
sequenceDiagram
    participant App as "业务代码"
    participant FM as "FragmentManager"
    participant DF as "DialogFragment"
    participant Dlg as "内部 mDialog"

    App->>DF: "show(fm, tag)"
    DF->>FM: "ft.add(this, tag).commit()"
    FM->>DF: "onCreate() → onGetLayoutInflater()"
    DF->>DF: "prepareDialog() → onCreateDialog()"
    DF->>Dlg: "new Dialog / AlertDialog"
    FM->>DF: "onCreateView() / onViewStateRestored()"
    FM->>DF: "onStart()"
    DF->>Dlg: "mDialog.show() (真正 addView 上屏)"
    Note over App,Dlg: "配置变更 / 旋转屏幕触发宿主重建"
    FM->>DF: "onSaveInstanceState() → 保存 mDialog 状态"
    FM->>DF: "onStop() → mDialog.hide()"
    FM->>DF: "onDestroyView() → 摘除监听 + mDialog.dismiss()"
    Note over FM,Dlg: "新 Activity 启动后 FragmentManager 自动恢复"
    FM->>DF: "重新执行 onCreate → prepareDialog → onStart → mDialog.show()"
```

---

## 5.2 双路径视图装载：`onCreateDialog()` 与 `onCreateView()`

**`DialogFragment` 支持两种定制方式——覆写 `onCreateDialog()` 返回完整 `Dialog/AlertDialog`，或覆写 `onCreateView()` 提供纯自定义内容布局；但两者混用时存在严格的时序耦合陷阱。**

在 Fragment 创建视图的必经之路 `onGetLayoutInflater(savedInstanceState)` 中（紧邻 `prepareDialog` 之前调用），`DialogFragment` 会先执行 `prepareDialog(savedInstanceState)`（`X:fragment/fragment/src/main/java/androidx/fragment/app/DialogFragment.java:933-962`）：

```java
private void prepareDialog(@Nullable Bundle savedInstanceState) {
    if (!mShowsDialog) {
        return;
    }

    if (!mDialogCreated) {
        try {
            mCreatingDialog = true;
            mDialog = onCreateDialog(savedInstanceState);
            if (mShowsDialog) {
                setupDialog(mDialog, mStyle);
                final Context context = getContext();
                if (context instanceof Activity) {
                    mDialog.setOwnerActivity((Activity) context);
                }
                mDialog.setCancelable(mCancelable);
                mDialog.setOnCancelListener(mOnCancelListener);
                mDialog.setOnDismissListener(mOnDismissListener);
                mDialogCreated = true;
            } else {
                mDialog = null;
            }
        } finally {
            mCreatingDialog = false;
        }
    }
}
```

看懂这段代码，两条路径的差异就一清二楚：
1. **路径 A：覆写 `onCreateDialog()`**：适合直接构建 `AlertDialog.Builder(...).create()`。`prepareDialog()` 拿到 `mDialog` 并完成属性装配后，若你没有覆写 `onCreateView()`，Fragment 自身视图为 `null`，到了 `onStart()` 直接调用 `mDialog.show()`，走完 `AlertController` 装配；
2. **路径 B：覆写 `onCreateView()`**：不覆写 `onCreateDialog()` 时，基类默认返回一个空的 `ComponentDialog`（`Dialog` 子类）；接着 `FragmentManager` 调用 `onCreateView()` 拿到你 inflate 的 `View`，在 `DialogFragment.onViewCreated()` / `onActivityCreated()` 阶段自动调用 `mDialog.setContentView(view)` 把它装进默认 `Dialog` 的 `PhoneWindow` 中。

**为什么混用两者容易踩坑？** 如果你在 `onCreateDialog()` 里用 `AlertDialog.Builder` 已经塞了一套布局，又同时覆写了 `onCreateView()` 返回另一个 View，就会发生二次 `setContentView()` 冲突或重复创建报错；反之，如果把视图放在 `onCreateDialog()` 里却在 `onViewCreated()` 里调 `getView()`，得到的则是 `null`。

---

## 5.3 配置变更重建与状态保存机制

**当旋转屏幕或系统配置变更导致 `Activity` 销毁重建时，`DialogFragment` 依靠 `FragmentManager` 的实例保留与 `onSaveInstanceState()` 保存内部 `mDialog` 状态，在新 `Activity` 就绪后自动重新 `show()`。**

观察 `X:fragment/fragment/src/main/java/androidx/fragment/app/DialogFragment.java:1017-1039` 的状态保存逻辑：

```java
public void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    if (mDialog != null) {
        Bundle dialogState = mDialog.onSaveInstanceState();
        dialogState.putBoolean(SAVED_INTERNAL_DIALOG_SHOWING, false);
        outState.putBundle(SAVED_DIALOG_STATE_TAG, dialogState);
    }
    ...
}
```

注意第 1021 行极其巧妙的一行代码：`dialogState.putBoolean(SAVED_INTERNAL_DIALOG_SHOWING, false)`。因为 `Dialog` 自己的 `onSaveInstanceState()` 会记录自己是否处于显示状态，但 `DialogFragment` 不希望新创建的 `mDialog` 在视图还没装配完之前就自己乱恢复显示，而是**统一由 `FragmentManager` 在新宿主 `onStart()` 时按 Fragment 生命周期重新触发 `mDialog.show()`**！随后在 `onViewStateRestored()`（965–972 行）里调用 `mDialog.onRestoreInstanceState(dialogState)` 恢复弹窗内输入控件的文本和焦点。

### 为什么 `onDestroyView()` 不会误删 Fragment？
看 `DialogFragment.java:1053-1073` 的销毁收尾：

```java
public void onDestroyView() {
    super.onDestroyView();
    if (mDialog != null) {
        mViewDestroyed = true;
        mDialog.setOnDismissListener(null);
        mDialog.dismiss();
        if (!mDismissed) {
            onDismiss(mDialog);
        }
        mDialog = null;
        mDialogCreated = false;
    }
}
```

这里有两个关键防护：
1. **彻底根除 `WindowLeaked`**：宿主销毁前一定会走到 `Fragment.onDestroyView()`，此时 `DialogFragment` 主动调用 `mDialog.dismiss()` 拆除 WMS 窗口并把 `mDialog` 置 `null`，绝不留活窗口给 `ActivityThread.closeAll()` 抓包；
2. **摘掉监听器防误杀事务**：在调 `mDialog.dismiss()` 之前先 `setOnDismissListener(null)`，防止 `Dialog` 异步发出 `onDismiss` 回调误触发 `dismissInternal()` 把正在重建的 `DialogFragment` 自己从 `FragmentManager` 里永久移除掉。

---

## 5.4 常见异常：`Can not perform this action after onSaveInstanceState`

**`DialogFragment.show()` 内部调用的是 `ft.commit()`，一旦宿主 `Activity` 已经走完 `onSaveInstanceState()`（例如退到后台或正在销毁），任何延迟异步回调触发 `show()` 都会被 `FragmentManager.checkStateLoss()` 拦截并抛出 `IllegalStateException`。**

`FragmentManager.checkStateLoss()`（`X:fragment/fragment/src/main/java/androidx/fragment/app/FragmentManager.java:1861`）的设计初衷是防止“状态丢失”：宿主状态已经序列化保存完毕，此时再往里塞一个新 `Fragment`，如果进程被杀重启，这个弹窗记录就会永远丢掉。

工程上的应对原则：
- **标准业务弹窗**：在 UI 层用 `Lifecycle` / `LiveData` / `StateFlow` 观察数据，确保只在 `STARTED` 之后触发 `show()`；
- **非关键状态弹窗（允许丢失）**：若确需在异步回调后容错弹出，可手动开启事务调用 `ft.add(this, tag); ft.commitAllowingStateLoss();`（或自定义扩展 `showAllowingStateLoss`）；同理，退出弹窗时可使用 `dismissAllowingStateLoss()`。

> **车机差异提示**：AAOS 车机在夜间模式自动切换（`uiMode` 变更）、多屏分辨率适配或分屏比例拖拽时，宿主 `Activity` 极易触发重建。如果在 `DialogFragment` 中直接保存了匿名回调接口 `OnConfirmListener`（而非通过 `FragmentResultListener` 或共享 `ViewModel` 通信），重建后的新 `DialogFragment` 实例上该成员字段会变成 `null`，导致用户点击确认按钮毫无反应。

---

## 5.5 实战排查与避坑指南

### 场景 1：网络请求返回时调用 `dialogFragment.show()` 崩溃
- **现象**：用户发起操作后立刻按 Home 键退后台，网络回调回来执行 `dialogFragment.show(supportFragmentManager, "tag")` 时抛出 `IllegalStateException: Can not perform this action after onSaveInstanceState`。
- **根因**：宿主已执行 `onSaveInstanceState()`，`mStateSaved == true`，`ft.commit()` 触发 `FragmentManager.checkStateLoss()` 强行阻断。
- **排查命令**：核对异常栈中 `DialogFragment.show` → `BackStackRecord.commit` → `FragmentManager.checkStateLoss`。
- **结论**：将弹窗状态收归 `ViewModel` 驱动（回到前台 `RESUMED/STARTED` 自动响应），或在明确可容忍状态丢失的提示类场景改用 `commitAllowingStateLoss()`。

### 场景 2：旋转屏幕后 `DialogFragment` 样式或按钮点击失效
- **现象**：屏幕旋转后弹窗还在，但里面的列表数据源空了或点击按钮没反应。
- **根因**：业务方把数据对象或匿名回调 `setListener(...)` 直接存在 `DialogFragment` 的普通成员变量里；重建时 `FragmentManager` 只会调用无参构造函数重新反射创建 `DialogFragment`，内存成员变量全部归零。
- **排查命令**：检查自定义 `DialogFragment` 是否保留了无参构造器、入参是否全部塞入 `arguments` `Bundle`、事件回调是否走 `setFragmentResult` / `ViewModel`。
- **结论**：遵循 Fragment 状态原则——入参进 `Arguments`，复杂状态与回调放 `ViewModel` 或 `FragmentResultListener`。

---

## 5.6 本章核心要点

1. **托管而非新窗口**：`DialogFragment` 依然通过内部 `mDialog` 创建标准 `TYPE_APPLICATION`（2）窗口，本质是用 `Fragment` 状态机管住 `Dialog` 的生与死。
2. **两套视图入口**：`onCreateDialog()` 适合装配 `AlertDialog`，`onCreateView()` 适合纯自定义布局装入默认 `Dialog`，避免两者混用。
3. **自动重建与防泄漏**：`onSaveInstanceState()` 保存 `mDialog` 控件状态并屏蔽其自启动，在 `onDestroyView()` 摘掉监听并主动 `dismiss()` 杜绝 `WindowLeaked`，新宿主 `onStart()` 时再统一重新上屏。
4. **状态丢失门禁**：`show()` 走 `ft.commit()` 会受 `checkStateLoss()` 约束，异步场景需用 `ViewModel` 驱动或 `commitAllowingStateLoss()`。

`Dialog` 与 `DialogFragment` 虽然功能完善，但它们都依赖一整套沉重的 `PhoneWindow`（带背景、主题包裹、居中弹出）。如果我们只想在某个按钮正下方贴一个小气泡菜单，难道也要建一个 `PhoneWindow` 再手动算屏幕坐标吗？第 6 章的 `PopupWindow` 给出了完全不同的轻量级解法。

---

[← 上一章：第 4 章 Dialog 与 AlertDialog 原理](04-Dialog与AlertDialog原理.md) | [返回总目录](../README.md) | [下一章：第 6 章 PopupWindow 子窗口与定位机制 →](06-PopupWindow子窗口与定位机制.md)
