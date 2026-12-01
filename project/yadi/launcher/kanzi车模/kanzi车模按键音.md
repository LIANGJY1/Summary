# Kanzi 车模按键音

## 需求与提交

在 Kanzi 车模界面点击按钮时，Kanzi 通过数据源回调通知 Launcher，Launcher 播放 Android 系统原生按钮点击音。

- 问题单：[VIR-2507](https://ones.galaxymoto.com.cn/project/#/team/PRMuE3cJ/issue/VIR-2507)
- 提交：`34870798a735197bf913299af23a6c7a0af7fea6`
- 提交时间：2026-11-30 10:44:46 +0800
- 提交说明：车模座椅调节界面点击按键无按键音，增加 Kanzi 回调并由 Launcher 触发按键音。

## 回调协议与处理流程

Kanzi 初始化时，`KanziDataSourceManager` 向 `KanziManager` 注册监听器。收到 `notifyDataChanged(String dataSourceName, int type, String value)` 后，按以下流程处理按键音：

1. 匹配数据源名称 `Button.TouchTones`，该名称定义在 `KanziType.Button.TOUCH_TONES`。
2. 将 `value` 交给 `playTouchTone`。当值严格等于字符串 `"1"` 时表示点击按钮，`"0"` 为默认值，其他值也直接跳过。`type` 不参与按键音判断。
3. 从应用上下文获取 `AudioManager`，调用 `playSoundEffect(AudioManager.FX_KEY_CLICK)`。每次符合条件的回调都会发起一次播放请求。
4. 按键音回调在 Launcher 内处理后返回，不继续交给车辆信号映射处理。

系统使用音效设置决定是否出声。设置应用的「系统提示音」状态会同步到 `Settings.System.SOUND_EFFECTS_ENABLED`，因此该按键音遵循系统音效设置，音量由系统管理。

## 异常与日志

- 回调入口记录数据源名称、`type` 和 `value`。
- `AudioManager` 不可用时记录警告并跳过播放。
- 播放调用抛出异常时捕获并记录错误，避免异常中断回调处理。成功调用后记录调试日志；该日志表示播放请求已发出，实际出声仍受系统设置和设备音频状态影响。

## 代码位置

- `application/Launcher/src/main/java/com/yadea/launcher/manager/KanziType.java`：定义 `Button.TouchTones` 和协议值说明。
- `application/Launcher/src/main/java/com/yadea/launcher/control/KanziDataSourceManager.java`：注册监听、分发回调并请求播放系统音效。
- `application/Setting/src/main/java/com/yadea/setting/ui/fragment/SoundEffectFragment.kt`：将「系统提示音」状态同步到系统设置。

## 验证记录

2026-11-30 的开发验证中，Launcher 的 `testDebugUnitTest` 通过，共 173 项，零失败。临时回调测试覆盖连续点击、非 `1` 值及其他数据源；该临时测试针对当时的实现，并未作为仓库测试提交。当前提交在车机上的实际出声效果尚未在本次核查中验证。
