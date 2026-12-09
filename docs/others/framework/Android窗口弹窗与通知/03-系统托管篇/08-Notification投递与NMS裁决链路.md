# 第 8 章 `Notification` 投递与 `NMS` 裁决链路：从 `notify()` 到入账

从这一章开始，应用进程将彻底退出屏幕绘制的舞台。调用 `NotificationManager.notify()` 时，应用既不创建 `PhoneWindow`，也不申请 `WindowToken`，甚至不需要活在前台——它只负责把一份描述“我想展示什么”的不可变数据对象交给 `NotificationManagerService`（NMS）。

**为什么有的通知发出去立刻响铃弹横幅，有的却悄无声息躺进下拉栏，甚至有的被系统直接静默吞掉？** 从应用端 `notify()` 出发，到 NMS 完成同步闸门校验与异步信号裁决，中间横跨了一整套严密的权限、渠道（Channel）、配额与排序引擎。

---

## 8.1 应用端准备与体检：`fixNotification()` 干了什么？

**应用进程构造的 `Notification` 只是一个携带文本、图标、`PendingIntent` 和可选 `RemoteViews` 的 `Parcelable` 数据包；发送前必须经过 `fixNotification()` 的本地合法性体检与大图压缩。**

在应用侧，`Notification.Builder` 并不实例化任何 `View`，只是把标题、正文、操作按钮（`Action`）和渠道 ID（`channelId`）打包进 `Notification` 对象。当调用 `NotificationManager.notify()` → `notifyAsUser()`（`frameworks/base/core/java/android/app/NotificationManager.java:671-702`）时，系统先调用 `fixNotification(notification)` 执行四步本地预处理：
1. **补齐包名/来源字段**：通过 `Notification.addFieldsFromContext()` 注入包名上下文；
2. **声音 URI 合规检查**：检查 `StrictMode` 下的 `file://` URI 暴露问题；
3. **小图标硬性校验**：targetSdk > LOLLIPOP_MR1 且缺少 `smallIcon` 时，直接在应用端抛 `IllegalArgumentException("Invalid notification (no valid small icon)")`；
4. **大图自动降采样与剥离克隆**：调用 `notification.reduceImageSizes(mContext)` 压缩超大位图避免跨 Binder 爆掉 1MB 缓冲区（`TransactionTooLargeException`），再用 `Builder.maybeCloneStrippedForDelivery()` 裁剪冗余副本，然后通过 `INotificationManager.enqueueNotificationWithTag()` 跨 Binder 送往 `system_server`。

> **版本演进（A13 / A14）**：从 Android 13（targetSdk >= 33）起，应用发布普通通知必须先向用户动态申请运行时权限 `android.permission.POST_NOTIFICATIONS`；未获授权时，除极少数特权例外（如来电/媒体前景服务场景校验）外，通知会在 NMS 侧被静默拦截。

---

## 8.2 `NMS` 同步入口与八道拒绝闸门

**请求跨过 Binder 进入 `NMS.enqueueNotificationInternal()` 后，系统先在同步调用线程完成身份鉴权、前台服务政策核对、Channel 存在性校验与配额拦截，任一闸门不通过即当场拒收。**

看 `frameworks/base/services/core/java/com/android/server/notification/NotificationManagerService.java:6459-6545` 的同步段关键骨架：

```java
final int userId = ActivityManager.handleIncomingUser(callingPid,
        callingUid, incomingUserId, true, false, "enqueueNotification", pkg);
final int notificationUid = resolveNotificationUid(opPkg, pkg, callingUid, userId);
...
checkRestrictedCategories(notification);
fixNotification(notification, pkg, tag, id, userId);

final ServiceNotificationPolicy policy = mAmi.applyForegroundServiceNotification(
        notification, tag, id, pkg, userId);
if (policy == ServiceNotificationPolicy.UPDATE_ONLY) {
    if (!isNotificationShownInternal(pkg, tag, id, userId)) {
        return;
    }
}
...
final NotificationChannel channel = mPreferencesHelper.getConversationNotificationChannel(
        pkg, notificationUid, channelId, shortcutId, true, false);
if (channel == null) {
    // 无有效 Channel，直接打印错误并丢弃
    return;
}
final NotificationRecord r = new NotificationRecord(getContext(), n, channel);
```

可以把 `enqueueNotificationInternal()` 的同步校验浓缩为自上而下的**八道闸门**：
1. **跨用户调用校验**：`ActivityManager.handleIncomingUser` 校验是否有权向目标 `userId` 发通知；
2. **UID 与包名伪造校验**：`resolveNotificationUid` 核对调用者身份；
3. **受限类别校验**：`checkRestrictedCategories` 拦截非系统/非授权应用冒用受限类别（如系统告警类）；
4. **服务端二次体检**：`fixNotification` 再次校验图标、资源与字段合法性（前台服务通知不合规则直接抛 `SecurityException`）；
5. **前台服务（FGS）绑定策略**：`mAmi.applyForegroundServiceNotification()` 核对 `FLAG_FOREGROUND_SERVICE` 通知是否对应真实存活的 `startForeground()` 服务，防止普通通知伪造常驻；
6. **单包通知数量与频率配额**：防止恶意应用高频 `notify()` 刷爆系统内存；
7. **NotificationChannel 存在性硬门禁**：Android 8.0+ 若找不到对应 `channelId`（或未提前 `createNotificationChannel()`），直接丢弃并发出开发者警告吐司；
8. **构造 `NotificationRecord`**：把 `StatusBarNotification` 与 `NotificationChannel` 封装为服务端唯一记录实体 `NotificationRecord`，其初始重要性（`importance`）直接取自该 `channel`。

---

## 8.3 异步管道：`Enqueue` → `Post` → 11 路信号提取与声光裁决

**通过同步闸门后，通知并没有立刻上屏，而是被抛入 `NMS` 工作线程依次经过 `EnqueueNotificationRunnable` 与 `PostNotificationRunnable`，经 11 路信号提取器重算重要性、排序并裁决是否响铃/震动（`buzzBeepBlinkLocked`）。**

```mermaid
flowchart TD
    A["App: NotificationManager.notify()"] -->|"fixNotification + Binder"| B["NMS 同步段: enqueueNotificationInternal()"]
    B --> B1["八道闸门校验<br/>UID / FGS / 配额 / Channel 存在性"]
    B1 -->|"通过: 构造 NotificationRecord"| C["mHandler.post → EnqueueNotificationRunnable"]
    C -->|"存入 mEnqueuedNotifications"| D["PostNotificationRunnable (7442行)"]
    D --> D1{"应用总开关关闭 / 被挂起 / 被拦截?"}
    D1 -->|"是 (且非例外通话/媒体)"| Stop["Suppressing notification 静默丢弃"]
    D1 -->|"否"| D2["加入/更新 mNotificationList"]
    D2 --> D3["RankingHelper.extractSignals()<br/>11 路提取器重算 importance & DND"]
    D3 --> D4["sort() 排序 + buzzBeepBlinkLocked() 声光/脉冲裁决"]
    D4 --> E["NotificationListeners.notifyPostedLocked() 广播给 SystemUI"]
```

这一段异步管道（`NotificationManagerService.java:7331-7525` 附近及后续 `buzzBeepBlinkLocked`）解释了三个核心问题：
1. **为什么代码里设了 `IMPORTANCE_HIGH` 却不响也不弹横幅？**
   `NotificationChannel` 一旦通过 `createNotificationChannel()` 创建，其用户级偏好（重要度、静音、勿扰绕过）就被 `PreferencesHelper` 持久化落盘；后续应用代码再改同 ID 的 Channel 重要性是**无效的**。此外，`PostNotificationRunnable` 会执行 `RankingHelper.extractSignals()`（包含勿扰模式 `ZenModeExtractor`、重要性、优先级、分组等 **11 路提取器**），即便渠道是 `HIGH`，处于勿扰模式或静默更新（`isVisuallyInterruptive` 为假）时依然会被降级为静默。
2. **为什么高频刷新进度条不会把系统拖死？**
   相同 `(pkg, tag, id, user)` 生成相同的 `key`（`StatusBarNotification.getKey()`）。`PostNotificationRunnable` 发现 `mNotificationList` 中已存在同 `key` 记录时，执行**原地替换更新**（`mNotificationList.set(index, r)`），并结合 `NotificationUsageStats` / 速率限制抑制过密刷新。
3. **谁在通知响铃和震动？**
   声音和震动不是应用自己放的，也不是 `SystemUI` 随便播的，而是由 `NMS` 在 `buzzBeepBlinkLocked()` 里根据最终 `importance`、是否 `ONLY_ALERT_ONCE` 以及当前音频/勿扰状态统一触发（注：车机 `CarNotification` 体系会接管或改由 `Beeper` 协调，详见第 10 章）。

---

## 8.4 特殊契约：通知组与前台服务通知

- **通知组（Group）**：当同包发出多条带相同 `groupKey` 的通知时，应用应指定一条 `setGroupSummary(true)` 的摘要通知。`NMS` 与后续 `SystemUI` 的 `GroupCoalescer` 会按 `groupKey` 将子通知折叠到摘要卡片下，避免通知栏被同一应用刷屏。
- **前台服务通知（FGS）**：通过 `Service.startForeground(id, notification)` 绑定。`NMS` 会为其强行打上 `FLAG_FOREGROUND_SERVICE`（并在第 7514 行防止后续普通 `notify()` 更新把它抹掉）。值得注意的是，在 Android 13 中，用户已经可以在通知栏滑动关闭部分非豁免的前台服务通知（服务本身仍在运行，但通知视图被收起）。

> **车机差异提示**：AAOS 车机普遍采用 **Headless System User** 模式（user 0 后台常驻 `CarService` 等系统服务，前排驾驶人员运行在 user 10+）。如果系统服务在 user 0 下直接调用 `notify()` 而不是显式指定 `notifyAsUser(..., UserHandle.ALL)` 或目标前台用户，通知将因为用户空间隔离而无法出现在当前驾驶者的车机界面上。

---

## 8.5 实战排查与避坑指南

### 场景 1：调用 `notify()` 没有任何报错，通知栏却完全看不到通知
- **现象**：代码执行了 `notificationManager.notify(id, builder.build())`，既没崩溃也没出现通知。
- **根因**：常见原因有三类：① Android 8+ 未创建或传入了错误的 `channelId`，被 `NMS` 在第 6520 行直接丢弃；② Android 13 targetSdk >= 33 未获 `POST_NOTIFICATIONS` 运行时权限或用户在系统设置关闭了该应用/该 Channel 开关；③ 在 AAOS 多用户下发到了后台 user 0。
- **排查命令**：
  ```bash
  adb shell dumpsys notification --noredact | grep -E "NotificationRecord|importance=|mChannel=|pkg=<your_pkg>"
  adb logcat -s NotificationService | grep -E "No Channel found|Suppressing notification"
  ```
- **结论**：先查 logcat 是否有 `No Channel found` 或 `Suppressing notification`，再通过 `dumpsys notification` 核对对应 `NotificationChannel` 的 `importance` 是否被用户设为 `0`（NONE）。

### 场景 2：代码里明明把 Channel 改成了 `IMPORTANCE_HIGH`，升级 App 后依然不弹不响
- **现象**：v1 版本建了一个 `IMPORTANCE_DEFAULT` 的渠道，v2 版本代码改成了 `IMPORTANCE_HIGH`，覆盖安装后通知依然不弹窗。
- **根因**：`PreferencesHelper` 在渠道首次创建时就持久化了配置，之后应用再次调用 `createNotificationChannel()` 只能更新名称和描述，无法单方面把重要性调高（只能降级或由用户在系统设置手动调高）。
- **排查命令**：`adb shell dumpsys notification --noredact | grep -A 10 "id=<channel_id>"` 查看系统实际生效的 `importance`。
- **结论**：变更渠道默认重要性必须更换新的 `channelId`（并按需删除旧渠道）。

---

## 8.6 本章核心要点

1. **`Notification` 是数据不是窗口**：应用端经 `fixNotification()` 压缩大图、校验 `smallIcon` 后，跨 Binder 只送出数据包。
2. **八道同步闸门**：`NMS` 同步检验跨用户身份、FGS 合法性、配额与 `Channel` 存在性，通过后才建 `NotificationRecord`。
3. **异步 11 路裁决**：`EnqueueNotificationRunnable` → `PostNotificationRunnable` 经 `RankingHelper` 11 路信号提取重算 `importance` 与打扰标志，最终由 `buzzBeepBlinkLocked()` 决定声光反馈。
4. **通知权限与多用户边界**：Android 13 强依赖 `POST_NOTIFICATIONS` 权限；AAOS 车机需注意 Headless System User 下的 `notifyAsUser` 路由。

`NMS` 已经把最终裁决好的 `NotificationRecord` 放进了 `mNotificationList`，并向外发出了广播。但直到这一步，屏幕上仍然没有画出任何像素——接下来谁来接棒把数据变成卡片、放进哪一个系统窗口、用户点击后又怎么回到原应用？第 9 章将走通 `SystemUI` 渲染与交互闭环。

---

[← 上一章：第 7 章 Toast：跨 NMS 与 WindowManager 的混血机制](07-Toast跨NMS与WindowManager混血机制.md) | [返回总目录](../README.md) | [下一章：第 9 章 Notification 系统渲染与交互闭环 →](09-Notification系统渲染与交互闭环.md)
