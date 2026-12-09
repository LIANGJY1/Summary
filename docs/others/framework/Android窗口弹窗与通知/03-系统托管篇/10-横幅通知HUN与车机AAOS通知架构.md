# 第 10 章 横幅通知（HUN）与车机 AAOS 通知架构

普通通知只静静躺在下拉栏里，而横幅通知（Heads-Up Notification，下称 HUN）是 Android 通知体系中唯一主动“闯入用户当前视野”的形态：用户不用下拉面板，一张卡片直接压在当前应用顶部，停留几秒后自动收回。

**从视觉上看，横幅通知跟顶部的悬浮窗或 `Dialog` 几乎一模一样。在手机 AOSP 上，它究竟是新建了一个窗口，还是寄生在原有窗口上？而在 AAOS 车机系统上，为什么手机那套 `HeadsUpCoordinator` 源码几乎没有走，车机却另起炉灶用 `TYPE_SYSTEM_ERROR` 建了一张独立窗口？** 本章通过对比手机 SystemUI 与车机 `CarNotificationLibrary` 两套源码，把 HUN 的窗口秘密彻底讲透。

---

## 10.1 手机 AOSP 的横幅触发裁决：`shouldHeadsUp()`

**一条高优先级通知能不能弹成横幅，不是应用自己说了算，而是由 `SystemUI` 的 `NotificationInterruptStateProviderImpl.shouldHeadsUp()` 结合渠道重要度、亮屏状态、勿扰模式与冷却时间共同裁决。**

在 `SystemUI` 的 `NotifPipeline` 中，`HeadsUpCoordinator` 收到新通知或高优更新后，会调用 `NotificationInterruptStateProviderImpl.shouldHeadsUp(entry)`（`frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/notification/interruption/NotificationInterruptStateProviderImpl.java:195-205`）执行严格检查，亮屏唤醒状态下进入 `shouldHeadsUpWhenAwake()`（383 行起）：
1. **渠道重要度门禁**：经 `NMS` 11 路信号提取后的最终 `entry.getImportance()` 必须达到 **`IMPORTANCE_HIGH`（>= 4）**（同时意味着通常需要伴随声音或震动配置，静默通知或仅 `DEFAULT` 级别不会弹横幅）；
2. **当前界面与状态过滤**：锁屏（Keyguard）或熄屏（Dozing）状态下走不同的策略，普通亮屏横幅不会在锁屏上随意弹出；
3. **勿扰与冷却抑制**：未被 DND（勿扰模式）或策略插件抑制，且未命中“刚被用户划走冷却期”或 `ONLY_ALERT_ONCE` 更新抑制。

如果该通知还携带了 `fullScreenIntent`（FSI，如来电、闹钟），`getFullScreenIntentDecision()`（234 行）会判断是否直接拉起全屏界面，否则退化为高优 HUN 横幅挂在顶部。

> **版本演进（A14）**：在 Android 14（`A14:frameworks/base/core/res/AndroidManifest.xml:7288`、`A14:frameworks/base/services/core/java/com/android/server/notification/NotificationManagerService.java:7355`）中，为了治理后台应用滥用 `fullScreenIntent` 强行全屏弹窗，`USE_FULL_SCREEN_INTENT` 被收紧为特殊权限，仅对电话和闹钟等特定类别默认放行，普通应用需用户在设置页手动授权，否则一律降级为普通横幅 HUN。

---

## 10.2 手机 HUN 的精巧窗口术：复用 `Shade` 窗口 + 动态 `TouchableRegion`

**手机端 AOSP 的横幅通知根本没有调用 `WindowManager.addView()` 新建窗口！它依然寄生在开机就创建好的唯一 `TYPE_NOTIFICATION_SHADE`（2040）全屏窗口里，靠动态收缩“可触摸区域（TouchableRegion）”让横幅以外的屏幕区域完全穿透给底层应用。**

这是一个极其反直觉、也极其精巧的框架设计。回顾第 9 章，`NotificationShadeWindowControllerImpl` 创建的 `TYPE_NOTIFICATION_SHADE` 窗口宽高是 `MATCH_PARENT × MATCH_PARENT`。如果平时不收起，岂不是把整个屏幕的触摸全挡住了？

奥秘就在 `StatusBarTouchableRegionManager.updateTouchableRegion()`（`frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/phone/StatusBarTouchableRegionManager.java:177-198`）：

```java
boolean shouldObserve = mHeadsUpManager.hasPinnedHeadsUp()
                || mHeadsUpManager.isHeadsUpGoingAway()
                || mForceCollapsedUntilLayout
                || hasCutoutInset
                || mNotificationShadeWindowController.getForcePluginOpen();
if (shouldObserve == mShouldAdjustInsets) {
    return;
}
if (shouldObserve) {
    mNotificationShadeWindowView.getViewTreeObserver()
            .addOnComputeInternalInsetsListener(mOnComputeInternalInsetsListener);
    mNotificationShadeWindowView.requestLayout();
}
```

结合第 3 章的 `InputMonitor`，整个过程行云流水：
1. **无横幅、未下拉时**：`NotificationShade` 容器处于收起状态，不可见且不消费触摸；
2. **横幅弹出（Pinned HUN）时**：`StatusBarHeadsUpChangeListener` 通知窗口控制器将全屏 Shade 窗口切为可见；同时 `StatusBarTouchableRegionManager` 注册 `OnComputeInternalInsetsListener`，向 WMS 上报 `TOUCHABLE_INSETS_REGION`，把 `InputWindowHandle` 的 `TouchableRegion` 精确裁剪成**仅覆盖顶部那张横幅卡片的矩形**；
3. **局部拦截、下方穿透**：用户手指点在横幅卡片上（展开、左滑关闭或点击按钮），事件被 `SystemUI` 消费；手指点在横幅下方的导航地图或视频界面时，因为不在 `TouchableRegion` 内，事件由 `InputDispatcher` 直接穿透投递给底层应用！
4. **超时自动收回**：`AlertingNotificationManager` / `HeadsUpManagerPhone` 内部通过 Handler 定时（通常约 5 秒），到期后解除 Pinned 状态并缩回内部卡片，`TouchableRegion` 恢复，横幅退回下拉通知栏留存。

---

## 10.3 车机 AAOS 第二套实现：`CarNotificationLibrary` 独立窗口

**在 AAOS 车机系统中，通知界面由独立的车机通知应用/组件 `packages/apps/Car/Notification/` 接管。车机 HUN 并没有复用全屏 Shade 窗口，而是另建了一张专门的独立系统窗口，并叠加驾驶分心（UXR）裁决。**

为什么 AAOS 要另起一套实现？因为车机中控屏幕布局（常驻底部/侧边 Dock 栏、空调控制条、顶部状态栏、多屏配置）与手机截然不同，把横幅耦合进手机的 `NotificationShadeWindowView` 很难适配车厂千差万别的 HMI 布局。

看 `packages/apps/Car/Notification/src/com/android/car/notification/headsup/CarHeadsUpNotificationContainer.java:41-55` 与其子类 `CarHeadsUpNotificationAppContainer.java:36-47`：

```java
// CarHeadsUpNotificationContainer 构造期直接建新窗口
mHunWindow = (ViewGroup) LayoutInflater.from(context).inflate(
        mShowHunOnBottom ? R.layout.headsup_container_bottom
                : R.layout.headsup_container, null, false);
mHunContent = mHunWindow.findViewById(R.id.headsup_content);
mHunWindow.setVisibility(View.INVISIBLE);
windowManager.addView(mHunWindow, getWindowManagerLayoutParams());
```

```java
// CarHeadsUpNotificationAppContainer 指定独立窗口参数
@Override
protected WindowManager.LayoutParams getWindowManagerLayoutParams() {
    WindowManager.LayoutParams wrapperParams = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            // This type allows covering status bar and receiving touch input
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT);
    wrapperParams.gravity = getShowHunOnBottom() ? Gravity.BOTTOM : Gravity.TOP;
    return wrapperParams;
}
```

这段源码与第 2–3 章的底座原理严丝合缝：
- **为什么车机不用 `TouchableRegion` 也能做到“下方穿透”？** 因为车机 HUN 窗口的宽高本身就是 **`MATCH_PARENT × WRAP_CONTENT`**（只占顶部或底部横幅条的那一小块高度，第 38–39 行），再加上 **`FLAG_NOT_FOCUSABLE`**（隐式放开窗外触摸，第 43 行），卡片以外的屏幕区域天然不在这个窗口的 `Frame` 内，自然直接穿透给底下的导航或多媒体应用！
- **为什么类型选了 `TYPE_SYSTEM_ERROR`？** 正如第 40 行源码注释所言，为了压在系统状态栏之上并接收触控（且支持通过 `config_showHeadsUpNotificationOnBottom` 资源配置在屏幕顶部或底部弹出）。
- **完整车机链路**：`CarNotificationListener` 监听通知 → `PreprocessingManager` 执行车机分组、静音与驾驶态过滤 → `CarHeadsUpNotificationManager` 判定是否展示并控制 `Beeper` 触发提示音、维护超时回收定时器（紧急类别 `EMERGENCY` 如来电可按策略常驻不自动消失）。

```mermaid
flowchart LR
    subgraph Phone["手机 AOSP SystemUI HUN"]
        P1["HeadsUpCoordinator<br/>+ NotificationInterruptStateProviderImpl"] --> P2["复用唯一 Shade 窗口<br/>(TYPE_NOTIFICATION_SHADE = 2040)"]
        P2 --> P3["StatusBarTouchableRegionManager<br/>动态裁剪 TouchableRegion 实现下方穿透"]
    end

    subgraph Car["车机 AAOS CarNotification HUN"]
        C1["CarNotificationListener<br/>+ PreprocessingManager (含 UXR 过滤)"] --> C2["CarHeadsUpNotificationManager<br/>+ Beeper 提示音"]
        C2 --> C3["CarHeadsUpNotificationContainer<br/>独立建窗: TYPE_SYSTEM_ERROR + WRAP_CONTENT + FLAG_NOT_FOCUSABLE"]
    end
```

---

## 10.4 手机 SystemUI HUN vs 车机 CarNotification HUN 逐项对照

| 对比维度 | 手机 AOSP (`SystemUI`) | 车机 AAOS (`CarNotificationLibrary`) |
| --- | --- | --- |
| **承载窗口形态** | **复用**开机创建的唯一 `TYPE_NOTIFICATION_SHADE`（2040）全屏窗口 | **新建**独立 `CarHeadsUpNotificationContainer` 窗口（默认 `TYPE_SYSTEM_ERROR`） |
| **如何不挡底层触摸** | 窗口本身全屏，靠 `TouchableRegion` 动态裁剪可触摸区域 | 窗口高度 `WRAP_CONTENT` + `FLAG_NOT_FOCUSABLE`，天然只占卡片区域 |
| **弹出位置** | 固定屏幕顶部状态栏下方 | 支持顶部或底部弹出（`config_showHeadsUpNotificationOnBottom`） |
| **提示音控制** | 主要由 `NMS.buzzBeepBlinkLocked()` 统一触发 | 车机侧由 `CarNotification` 配合 `Beeper` 统一调度适配车机音频焦点 |
| **核心过滤与策略** | `NotificationInterruptStateProviderImpl`（Channel、DND、锁屏、冷却） | `PreprocessingManager` + `CarHeadsUpNotificationManager`（叠加车机 UXR 驾驶安全与来电/紧急分级） |

*(注：关于手机与车机横幅通知的逐行级超深取证与实际车机项目审计对照，可参阅专题报告 [Android 13 横幅通知全链路解剖](../../Android通知/Android13横幅通知全链路解剖.md)。)*

---

## 10.5 实战排查与避坑指南

### 场景 1：Channel 配了 `IMPORTANCE_HIGH`，通知进了下拉栏却死活不弹横幅
- **现象**：通知出现在了下拉列表里，但没有在屏幕顶部弹出 HUN 横幅。
- **根因**：① Channel 之前曾以低于 `HIGH` 的重要度创建过，被 `PreferencesHelper` 锁定；② 当前处于勿扰模式（DND）、锁屏态或处于 `ONLY_ALERT_ONCE` 静默更新；③ 在 AAOS 车机上被 `PreprocessingManager` 或当前驾驶安全策略过滤，或通知缺少有效声音/震动触发条件。
- **排查命令**：
  ```bash
  adb shell dumpsys notification --noredact | grep -E "importance=|suppressedVisualEffects=|shouldHeadsUp"
  adb logcat -s InterruptionStateProvider CarHeadsUpNotificationManager
  ```
- **结论**：对照排查 `importance >= 4`、`ZenMode` 抑制与各端 HUN 裁决日志，切勿只看应用代码里的 `Builder.setPriority()`（Android 8+ 优先级已由 Channel 接管）。

### 场景 2：车机定制 HUN 横幅弹出后，底层地图无法点击或拖动
- **现象**：横幅显示正常，但横向范围或全屏触摸被横幅窗口吞掉。
- **根因**：车机端自定义 HUN 容器窗口错误地将高度设为了 `MATCH_PARENT`，或遗漏了 `FLAG_NOT_FOCUSABLE` / 错误保留了模态拦截，导致 `InputDispatcher` 将卡片外的触摸也派给了 HUN 窗口。
- **排查命令**：
  ```bash
  adb shell dumpsys window windows | grep -A 15 "CarHeadsUp"
  adb shell dumpsys input | grep -A 10 "CarHeadsUp"
  ```
- **结论**：核对车机 HUN 窗口的 `frame` 边界与 `flags`（确保 `WRAP_CONTENT` + `FLAG_NOT_FOCUSABLE`），手机端则核对 `TouchableRegion` 是否正确收敛为卡片矩形。

---

## 10.6 本章核心要点

1. **HUN 准入是系统级多方裁决**：必须同时满足渠道 `IMPORTANCE_HIGH`、非 DND/冷却抑制与当前状态允许，A14 起 `USE_FULL_SCREEN_INTENT` 进一步收紧。
2. **手机 HUN 是“寄生复用”**：不新建 WMS 窗口，借 `TYPE_NOTIFICATION_SHADE` + `StatusBarTouchableRegionManager` 实现顶部截获、下方穿透。
3. **车机 HUN 是“独立系统窗”**：`CarHeadsUpNotificationContainer` 单独 `addView()` 挂载 `TYPE_SYSTEM_ERROR`（`WRAP_CONTENT` + `FLAG_NOT_FOCUSABLE`），适配车机上下布局与驾驶安全策略。

至此，第三卷《跨进程系统托管篇》全部走完。我们已经看清了从裸 `WindowManager`、`Dialog`、`DialogFragment`、`PopupWindow` 到 `Toast`、`Notification` 与 `HUN` 的每一段真实源码。第四卷（第 11–12 章）将把这八大形态推到同一张审判台上，完成七维本质对比与工程选型收敛。

---

[← 上一章：第 9 章 Notification 系统渲染与交互闭环](09-Notification系统渲染与交互闭环.md) | [返回总目录](../README.md) | [下一章：第 11 章 八大形态本质全景对比 →](../04-辨析与选型篇/11-八大形态本质全景对比.md)
