# 14 萌宠 bug 分析流程（经验辅助版）

> 唯一职责：把以往萌宠 bug 分析中反复生效的做法和踩过的坑，沉淀成一份**排查提醒单**。
>
> **定位＝辅助，不替代**：它只回答"先查什么、别漏什么、哪里容易误判"，不替任何 bug 下结论。每条经验都有时效——代码被整体回退过多次、竞合表修订过三轮、车上常刷的是旧包——引用前必须用**当前**的日志、代码、设备版本和 02 竞合表重新核实。

## 1. 开工前三问（历次返工的最大来源）

| 问 | 怎么核 | 不核的后果（实例） |
|---|---|---|
| 设备跑的是哪版代码？ | `adb shell dumpsys package com.yadea.launcher \| grep versionName`，对照 `git log -5 -- application/Launcher/src/main/java/com/yadea/launcher/pet` 与各分支 | 2026-11-23"关开关不隐藏"实为车上旧包，现行代码不可能出现该日志路径 |
| 预期行为是什么？ | 先读 02 竞合格＋对应 `entries/SRS_xxx`，再判断是不是 bug | 常驻在播时不播动作 11、Kanzi 队列 last-wins、同值 put 不触发，都是设计行为 |
| 现场时间对齐了吗？ | 测试视频文件名＝**录制结束**时刻；日志 zip 名与内层 txt 错一轮，先看首行时间戳；引用系统事件逐条对时间 | 2026-10-14 蓝牙音乐首析把 13:32:50 的空列表当抖动源，复审才纠正 |

另：编译错误与已知代码矛盾、或"代码不见了"，先查 git（`git reflog`／`git stash list`／文件 mtime）再怀疑代码——共用工作树被 stash/reset/并发提交卷走过多次。

## 2. 主流程（五步）

1. **归类症状** → 对照 §3 症状族，取"先查"项作起点，仅是起点。
2. **沿链找断点** → 按 §4 链路与锚点逐跳确认日志在不在，找到**第一处缺失或异常的跳**，只深挖那一层。
3. **设对照** → 用已知正常的路径分流：设置页点击 vs 语音指令、主页 vs 充电态、真机 vs 注入、本 App vs 其他 App。
4. **定根因并判归属** → 本仓／上游 App／语音云／Kanzi SDK／Kanzi 内容／ROM。同时查修复史：以前"修过"可能从未碰到真根因（音效压停音乐三轮只动 gain，真根因是 usage）；旧诊断前提也可能已失效（音源监测换过实现）。
5. **复现 → 修复 → 锁定** → 能注入的按 08 复现；修复后加场景表锁定行，竞合类同步 02 修订记录，结论落盘。

## 3. 症状族速查（历史案例索引）

| 症状族 | 历史根因（日期） | 先查 |
|---|---|---|
| 动作没播完／刚播就停 | 假完成沿（`PlayStatus="0"` 分不清真完成与清零/重放）、假后台沿（`setRenderStop`→`onRender(false)`）、20s 看门狗（2026-09-30） | `sendAction` 之后**紧跟哪条**：`opening terminated by render stop`／`watchdog fired on` |
| 不显示／关再开不显示 | 镜像与真实状态失同步：开关关期间丢沿，后续沿被去重吞掉（2026-11-04） | `already rendering, skip` 与 `show + resident directly` 配对出现；先核设备版本 |
| 该舞不舞／舞不停 | 音源抖动＋零防抖＋空包名吞沿（2026-10-14）；镜像过期被幂等早退吞沿（2026-09-28） | `music source state: playing=` 是否**缺失**；`mirror corrected by fallback query`；`Launcher_AudioSourceMonitor` 与 `MediaFocusControl` 互证 |
| 音效／语音压停他人、误恢复 | 焦点与轨道 usage 用错（`USAGE_MEDIA`，式样为 SONIFICATION）（2026-09-30） | 对照音频式样表的焦点参数，别只在状态机打补丁 |
| 皮肤／形象不生效 | App 写入成功但 Kanzi 充电态压住（2026-11-06）；同值 put 被吞；队列 last-wins；语音云端把指令路由进闲聊（2026-11-28） | 触发真发生了吗（`DemoObserver`）→ 到 Kanzi 了吗（`setDataObjectValue VPA.*`）→ 都在＝转 Kanzi 内容侧／云端 |
| 崩溃 | SDK 防护查错引用致 NPE（2026-09-28）；libkanzi `unregisterView` 无锁竞态（2026-10-10）；monkey 进工程模式触发 reboot（2026-10-19） | dropbox tombstone 为权威（logcat 可能已轮转）；多次 backtrace 逐字节相同＝同一路径；重启先查 `PowerManagerService: reboot the device` |
| 周期／定时类不触发 | 测试口径开关；RTC 回拨致负 gap；同值 put（2026-10-15） | `Pet_PowerOffClock` 的口径行与 `power up judge`；`festival skin deadline` |
| 按表实现却不对 | 只对了格值没对格义：到达行为对、结束归宿错（2026-11-03 低电量 6 格） | 两段式断言——到达时怎么处理＋动作结束后去哪 |

## 4. 链路与日志锚点（2026-12-01 对 main 核实）

```
外部源（推荐方 IPC／Setting／车辆信号／音源／语音／天气／电源）
  → PetSources / PetCore.onEvent
  → PetStateMachine（onEvent → arbitrate → commands）
  → PetKanziBridge（send: …）
  → KanziDataSourceManager / SDK（setDataObjectValue VPA.*）
  → Kanzi 场景渲染 → 回调（VPA_Out_Action_PlayStatus / StartPlayIndex → PetSources → 状态机）
```

```bash
adb logcat -v time -s Pet_StateMachine Pet_Arbiter Pet_Sources Pet_KanziBridge Pet_Core \
  Pet_DebugInject Pet_PowerOffClock Launcher_KanziDataSource Launcher_AudioSourceMonitor
```

- 萌宠日志走 `android.util.Log` 直出，tag 无 `Launcher_` 前缀；**2026-10-15 之前的旧包 tag 是 `Launcher_PetStateMachine`**，grep `Pet_` 会整段漏掉。
- 状态机主序 `onEvent` → `arbitrate` → `commands`，拒绝类看 `request rejected`。

| 要确认 | grep |
|---|---|
| 事件到达状态机 | `onEvent: …` |
| 竞合裁决 | `arbitrate: A x B -> RULING` |
| 指令下发 | `commands: […]`、`send: …`、`sendAction: actionCode=` |
| 前后台 | `render start -> reevaluate`／`render stop -> suspend`；上游 `setRenderStart`／`setRenderStop` |
| 开关 | `switch on -> show + resident directly`／`switch off -> hide + clear state` |
| Kanzi 就绪 | `kanzi ready (first) -> flush`／`kanzi ready repeat -> restore scene state` |
| 音源 | `music source state: playing=`、`audio play changed:` |
| 到达 Kanzi | Kanzi 原生日志 `setDataObjectValue: … VPA.VPA_xxx` |
| 形象 | `style changed ->`、`setStyle: code=` |

## 5. 复现工具的边界

- **注入**（08 §3，`pet '<type>'`）直达事件泵，**绕过 PetSources 过滤**：只能复现状态机／竞合侧；源侧缺陷（包名过滤、焦点竞态）必须真机。
- `fresh_on` 重建进程周期；每个 case 从干净进程起，否则出场、天气、抑制标记会串 case。
- 生日／节日走正式 IPC：PetIpcTest `ipc 14`／`ipc 1~5`；新装或强停后广播不生效时加 `-f 0x20`。
- 同值 `settings put` 不触发通知：先 put 其他值，再 put 目标值。
- 确定性逻辑用 JVM 场景表做对照：`bash ./gradlew :application:Launcher:testDebugUnitTest --offline`；Kanzi 渲染、音效、跨进程绑定仍须真机。
- 多设备在线时 adb 须指定设备（`-s` 或 `ANDROID_SERIAL`），离线 WiFi 设备先 disconnect。

## 6. 易误判清单（见到先别报 bug）

- `KanziLoadingComplete` 多次到达＝主场景首载＋宠物预制体二段加载／换形象重载，属正常；现行语义见 10。
- 加载期 `for property driven animation player …` 同毫秒多条＝预制体加载例行警告；**紧跟 `sendAction`、路径停在本体、无 property driven** 的 `timeline not found` 才是缺资源。
- `FestivalApplied(succeeded=true)` 只是写入未抛异常的同步合成，**不是渲染回执**，"写入成功但没显示"本侧感知不到。
- 出场完成拍恰逢切后台 → 延迟槽保留 → 回前台补播，是设计路径。
- monkey 台架的 DeadSystemException 多为整机重启的连锁，先查重启原因再定性。
- 日志里出现 3min／30s 阈值＝测试口径开关生效，不是 bug。

## 7. 输出口径

结论先行：第一段一句话定性（根因是 X，不是 Y）＋归属＋去向；证据、行号、命令紧凑放后。修复后三层留痕：场景表锁定行（行为）／02 修订记录（竞合）／文档或记忆（结论）。

## 8. 待真机确认：生日切换时的无码完成沿

生日动作已下发但尚未开始时，若 Kanzi 为被打断的旧动作发出无码 `PlayStatus=0`，当前状态机将该完成沿归给生日并回报 `COMPLETED`。2026-12-30 状态机定向测试已确认该输入会误报；真机是否产生此顺序仍待确认。联调时记录旧动作完成沿、生日 `StartPlayIndex=14` 和推荐回调的先后顺序。

皮肤自然到期时先调用 Kanzi 脱皮，再不检查写入结果直接回报 `COMPLETED`；写入失败仍可能回报成功，需补充失败处理验证。2026-12-30 真机成功路径观察到到期后 `OK`，随后才处理脱皮的 `FestivalApplied(succeeded=true)` 事件。

2026-12-30 定向测试确认，即使之后注入脱皮写入失败，状态机此前仍已输出 `COMPLETED`；真实 Kanzi 写入失败尚未复现。同日真机模拟切后台后连续发送两次生日，回前台只播放一次并仅回一组 `STARTED → COMPLETED`，与每次请求均播放并闭环的口径不符。
