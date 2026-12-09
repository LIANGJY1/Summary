# 附录 B：高频 `dumpsys` 与排障命令速查

> 按实际排障场景归类，全部为只读观测命令，可直接配合第 1–12 章及 [端到端排查与验证手册](01-端到端排查与验证手册.md) 使用。

---

## 1. 查窗口树、Z-Order 与 Token

```bash
# 查看当前所有活窗口的编号、类型、包名、可见性与 Surface 状态
adb shell dumpsys window windows | grep -E "Window #|mAttrs=|mViewVisibility=|mHasSurface=|isOnScreen="

# 查看 Android 13 WindowContainer 完整父子层级树
adb shell dumpsys window containers

# 查看当前所有 WindowToken 与 ActivityRecord 映射
adb shell dumpsys window tokens

# 查看多屏环境各 Display 的尺寸与窗口分配
adb shell dumpsys window displays
```

## 2. 查焦点、输入穿透与软键盘（IME）

```bash
# 查看当前 WMS 认定的焦点窗口与焦点应用
adb shell dumpsys window windows | grep -E "mCurrentFocus|mFocusedApp"

# 查看 InputDispatcher 侧的焦点窗口与各窗口 InputWindowHandle 属性
adb shell dumpsys input | grep -E "FocusedWindow|FocusedApplication"
adb shell dumpsys input | grep -A 15 "<窗口标题或包名>"

# 查看当前软键盘窗口归属与显隐状态
adb shell dumpsys input_method | grep -E "mCurFocusedWindow|mInputShown"
```

## 3. 查 Toast 与悬浮窗权限

```bash
# 查看 NMS 中当前的 Toast 排队队列
adb shell dumpsys notification --noredact | grep -A 25 "Toast"

# 抓取后台自定义 Toast 被系统拦截的日志
adb logcat -s NotificationService | grep -E "Blocking custom toast|Suppressing toast"

# 检查应用悬浮窗权限（allow / ignore / default / errored）
adb shell appops get <package_name> SYSTEM_ALERT_WINDOW

# 检查 Android 13 通知运行时权限授予状态
adb shell dumpsys package <package_name> | grep POST_NOTIFICATIONS
```

## 4. 查 Notification、Channel 与横幅（HUN）

```bash
# 查看指定应用的全部活跃 NotificationRecord 与 Channel 真实 importance
adb shell dumpsys notification --noredact | grep -A 35 "pkg=<package_name>"

# 查看指定 Channel 详细配置（含用户是否手动修改过静音/重要度）
adb shell dumpsys notification --noredact | grep -A 12 "id=<channel_id>"

# 抓取手机端 SystemUI 横幅（HUN）与中断裁决日志
adb logcat -s InterruptionStateProvider HeadsUpManager

# 抓取车机 AAOS CarNotification 横幅裁决与窗口信息
adb logcat -s CarHeadsUpNotificationManager CarNotificationListener
adb shell dumpsys window windows | grep -A 15 "CarHeadsUp"
```

## 5. 查 `WindowLeaked` 与常见窗口崩溃

```bash
# 捕获 WindowManager 打印的 WindowLeaked 完整创建堆栈
adb logcat -s WindowManager | grep -A 12 "has leaked window"

# 捕获 BadTokenException 与 RemoteViews 膨胀失败堆栈
adb logcat | grep -E "BadTokenException|Couldn't expand RemoteViews|TransactionTooLargeException"
```

---

[← 上一篇：附录 A 全书术语表](02-附录A-全书术语表.md) | [返回总目录](../README.md) | [下一篇：附录 C 题库沉淀计划 →](04-题库沉淀计划.md)
