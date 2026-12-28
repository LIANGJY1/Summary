# 第 11 章　InputDispatcher

[上一章](04-InputReader.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](06-窗口与焦点.md)

## 第1节　分发入口与过滤

**Q1: [learning] InputDispatcher 如何选择窗口并跟踪处理结果？**

InputDispatcher 选定窗口后，通过输入通道发送事件，按连接和序列号匹配完成回执。它看不到窗口内部哪个 View 消费了事件。

1. **选择目标** → 普通按键查目标屏焦点窗口，触摸按下按坐标和区域命中，后续动作通常沿用触摸状态。
2. **跟踪结果** → 发送成功后等待 FINISHED，回执中的 handled 区分是否处理。收到回执并不保证业务动作已执行。

**Q2: [learning] Android 13 的 InputDispatcher 如何投递事件？**

以 `frameworks/native/services/inputflinger/dispatcher/InputDispatcher.cpp` 为入口，沿同一事件和目标连接核对三个阶段。

1. **入队** → 从 notifyKey、notifyMotion 或 injectInputEvent 查看策略与过滤结果。
2. **选目标** → 在 dispatchOnceInnerLocked 中区分按键和运动事件，再跟踪焦点或触摸目标查找。
3. **发送** → 在 startDispatchCycleLocked 核对写入结果与等待队列。若写入成功，再按连接序列号追踪完成回执。

**Q3: [learning] 触摸误触抑制和运动分类有何区别？**

Android 13 的 InputManager.cpp 在 InputReader 与 InputDispatcher 之间串联两种处理，前者可改变交付的触点，后者为事件提供解释信息。

1. **UnwantedInteractionBlocker** → 依据设备能力和配置抑制手掌等非预期接触，可能取消已出现的触点。
2. **InputClassifier** → 可借助分类硬件抽象层区分重压和歧义手势，应用通过 MotionEvent.getClassification 读取。重压可加速长按，歧义手势可扩大移动阈值并延迟长按。

缺少分类能力时应保留普通长按路径，不能依赖每次交互都有分类。

**Q4: [learning] 通话黑屏与口袋防误触怎样生效？**

两者都可能让触摸无效，但触发条件和策略入口不同。

1. **通话黑屏** → 通话应用可申请 PROXIMITY_SCREEN_OFF_WAKE_LOCK，系统按接近传感器状态控制屏幕。对照 `dumpsys power` 中的锁与传感器变化。
2. **口袋防误触** → 厂商策略可结合接近、持续时间和姿态限制触摸或唤醒。检查传感器遮挡与策略启停时序。

若只有被其他窗口覆盖的区域失效，还应单独检查遮挡过滤，不能仅凭点击无响应归因于接近传感器。

**Q5: [learning] InputFilter 如何改变事件入队路径？**

Android 13 启用 InputFilter 时，事件可以先交给过滤路径，再由过滤端决定是否回注。因此最初的通知不一定立刻进入分发队列。

1. 未启用过滤时，合格事件可沿普通路径入队。
2. 启用过滤时，事件先被送往过滤器。过滤器可能拦截，或将事件回注系统继续分发。
3. 观察到通知到分发之间的间隔时，应分别核对过滤开关、回注和队列时序，不能直接称为入队等待。

依据：Android 13 InputDispatcher.cpp 的 notifyMotion 与 injectInputEvent。

## 第2节　通道、排队与回执

**Q6: [learning] 窗口输入事件为什么使用本地有序分组套接字？**

Android 13 的 InputTransport.cpp 用 AF_UNIX 与 SOCK_SEQPACKET 建立双向通道。它保留报文边界，非阻塞写入还能让分发器识别接收端积压。

1. **建连** → WindowState 申请通道，InputDispatcher 创建套接字对并保留服务端。客户端文件描述符与令牌通过 Binder 交给窗口进程。
2. **传输** → 按键、运动、焦点等消息和反向 FINISHED 回执走套接字，无需每条事件发起 Binder 事务。
3. **反压** → 写缓冲满时返回 WOULD_BLOCK，分发器可以保留待发项而不阻塞整个分发线程。

**Q7: [learning] 一次输入事件为什么可能分发给多个连接？**

系统为同一输入事件选出多个合法目标时，会为各连接准备独立的分发条目。除普通目标窗口外，符合条件的监视窗口也可能收到事件。

1. 每个连接有自己的输出队列、等待队列和回执。
2. 多个目标的完成时间可能不同，不能用一个窗口的回执推断其他连接已处理。
3. 多指拆分、监视和目标准入均受窗口配置与系统策略约束。

依据：Android 13 InputDispatcher.cpp 的目标选择与分发路径。

**Q8: [learning] 输入事件怎样在 iq、oq 和 wq 之间迁移？**

Android 13 中，前一段是全局入队，后两段按连接跟踪。同一事件有多个目标时会生成多个分发项。

1. **iq** → 事件等待处理。取出后成为 PendingEvent，此时即使仍在等焦点，也不再计入 iq。
2. **oq** → 每个目标连接的 DispatchEntry 等待写入。若写入返回 WOULD_BLOCK 且仍有未完成项，保留队首等待重试。没有未完成项却不可写时按异常中止该连接的分发周期。
3. **wq** → 写入成功后等待确认。正常路径收到序列号匹配的 FINISHED 后才移除，断连清理也可导致队列下降。

**Q9: [learning] 应用回执已经发出，为什么系统的等待队列可能稍后才减少？**

应用发送完成回执与 InputDispatcher 处理该回执是两个时刻。系统分发线程需要获得 CPU、读取通道消息并匹配条目，才能从对应等待队列移除。

因此等待队列的驻留时间可能包含应用处理、回执传输和分发线程处理回执的等待，不能全部归为应用回调耗时。依据：Android 13 InputDispatcher 与 InputTransport。

## 第3节　分发超时与焦点等待

**Q10: [learning] Android 13 怎样判定事件过期？**

InputDispatcher.cpp 在分发前比较当前时间与 eventTime，差值达到默认的 10 秒乘硬件超时倍率时满足过期条件。

1. **时钟** → 按键和运动事件使用单调时钟，传感器事件使用启动时钟。时间基准错误可能造成虚假过期。
2. **丢弃原因** → 已因策略、禁用或应用切换等原因决定丢弃时，不再归为 STALE。Android 13 的 android-13.0.0_r1 实现仍有 APP_SWITCH 分支。
3. **分发边界** → 丢弃时可按已有输入状态合成取消事件。已发布的分发项改按连接的 timeoutTime 检查，和事件过期分开判断。

**Q11: [learning] InputDispatcher 从何时计算已发送事件的超时？**

Android 13 对每个成功发布的分发项按 deliveryTime 加上本次分发超时得到 timeoutTime。设备事件时间和入站排队时间不用于这条应用无响应（ANR，Application Not Responding）计时。

1. **超时配置** → 默认基值 5 秒乘硬件超时倍率。窗口可提供自己的 dispatchingTimeout，监视连接另取监视器超时。
2. **等待范围** → 从发布到系统处理完成回执，包含应用待读取、异步处理和回传等待。配置变化不追溯已发布项。
3. **到期处理** → InputDispatcher 将连接标为无响应并触发取消处理。收到回执后，若剩余分发项均未过期，连接可恢复。

依据为 InputDispatcher.cpp 的 startDispatchCycleLocked 与连接响应性检查。

**Q12: [learning] 没有焦点窗口时，什么条件会触发输入 ANR？**

Android 13 的 InputDispatcher 收到需要焦点的事件，且目标屏已有焦点应用却没有焦点窗口时，才开始等待该应用建立窗口。

1. **两者都没有** → 事件分发失败，不启动这条计时。
2. **窗口及时出现或焦点应用改变** → 重新判断目标。触摸切换到其他应用也可能取消等待。
3. **到期仍满足条件** → 报告无焦点窗口 ANR。此时还没有窗口接收该事件，应检查应用启动、窗口添加和焦点请求时序。

**Q13: [learning] 输入 ANR 一定由队首事件触发吗？**

队首事件是诊断线索，但未必是触发超时的事件。InputDispatcher 按每条已发布事件的期限跟踪超时。窗口超时配置变化时，较新的事件也可能更早到期。应结合 `dumpsys input` 中连接的 `WaitQueue` 明细、超时报告和事件时间线判断，不能只凭队首事件或队列长度归因。

## 第4节　车辆输入捕获

**Q14: [learning] 车机按键被捕获和被系统注入，分发记录有何区别？**

只有进入系统注入的按键才会沿普通窗口链路投递。车辆硬件抽象层 VHAL（Vehicle Hardware Abstraction Layer）上报成功不能证明 InputDispatcher 已收到事件。

1. **服务消费或捕获** → 在 CarInputService 或捕获客户端查处理结果，前台窗口可以没有对应记录。
2. **系统注入** → 核对注入结果、实际显示编号及窗口连接，后续仍受系统按键策略影响。

**Q15: [learning] CarInputService 收到按键后的分发顺序是什么？**

按 AAOS13 源码核对（`CarInputService.java` 的 `onKeyEvent`），顺序固定为五步：

1. **特殊键特判**：`KEYCODE_VOICE_ASSIST` 与 `KEYCODE_CALL` 走车机专用的长按/短按处理，不再往下走。
2. 强制分配显示：`assignDisplayId` 用 `CarOccupantZoneService.getDisplayIdForDriver()` 把目标显示类型换算成真实 displayId 并覆盖事件已有值。
3. **仪表路由**：目标为仪表屏且已注册 cluster 键监听时，交给监听者消费。
4. **捕获仲裁**：`mCaptureController.onKeyEvent` 返回 true 时事件被捕获者吃掉，分发结束。
5. **默认注入**：调用注入实现（默认 `InputManagerHelper.injectInputEvent`）把事件交给系统 InputDispatcher。

**Q16: [learning] 车机输入捕获怎样申请和仲裁？**

Android Automotive OS 13 的 CarInputManager.requestInputEventCapture 按目标显示和输入类型申请捕获，调用方需要 CAR_MONITOR_INPUT 或 MONITOR_INPUT 权限。

1. **按类型捕获** → 同屏同类请求按栈仲裁，栈顶客户端接收事件。原客户端通过 onCaptureStateChanged 获取剩余授权。
2. **全量捕获** → 有额外身份限制，优先于按类型捕获。全量捕获期间，普通新请求需允许延迟授权才可能得到 DELAYED，否则可能失败。
3. **范围** → 方向键、导航旋钮和自定义输入等按支持类型申请。音量旋钮不在可申请类型中，普通触屏事件也不走这套捕获。

依据为 CarInputManager.java 和 InputCaptureClientController.java。

**Q17: [learning] 车机自定义输入无人捕获时为何不交给前台窗口？**

HW_CUSTOM_INPUT 携带厂商约定的操作码，缺少可供通用窗口解释的 Android 按键语义。Android Automotive OS 13 的 CarInputService.onCustomInputEvent 只走捕获分发。

1. 有匹配的 INPUT_TYPE_CUSTOM_INPUT_EVENT 捕获客户端 → 回调收到 CustomInputEvent，按约定码值执行操作。
2. 没有匹配客户端 → 记录警告并丢弃，不会自动构造 KeyEvent 注入前台窗口。

排查时核对申请权限、目标显示和实际授予类型，单独持有事件注入权限不能代替捕获授权。

## 第5节　分发现场与队列

**Q18: [learning] dumpsys input 的输出怎么分段阅读？**

输出按组件分段，从上到下对应分发链（按 AAOS13 源码核对，`InputDispatcher.cpp` 的 dump 实现与 EventHub/InputReader 各自的 dump）：

1. **Configuration 段**：显示输入分发配置，例如按键重复参数和显示器策略。用来核对实际生效设置。
2. **EventHub 段**：列出设备身份、能力、加载的 `.kl`/`.kcm`/`.idc` 文件路径及相关设备信息。用于排查设备发现和映射。
3. **InputReader 段**：显示每台设备的 mapper 状态、AssociatedDisplay、Orientation、仿射矩阵等触摸坐标变换参数及最近事件统计。用于排查设备分类与坐标转换。
4. **InputDispatcher 段**：显示焦点、窗口触摸区域、监视者、连接队列、注入状态和延迟统计。用于追踪事件目标与分发等待位置。

阅读纪律：先确认问题归属哪一段再细读，整段通读效率低。多屏设备所有窗口条目都带 displayId，先按屏过滤再分析。改过配置或做过注入后，前后各取一次 dump 做对比比单次快照更有诊断力。

**Q19: [learning] 怎样从 dumpsys input 区分事件年龄与回执等待时间？**

Android 13 的 InputDispatcher.dumpQueue 对已投递项分别给出 age 和 wait。判断连接超时应看 wait 与本次分发期限。

1. **age** → 当前时间减 eventTime，包含进入分发器以前的延迟。
2. **wait** → 当前时间减 deliveryTime，只反映发布后的等待。
3. **例子** → 同一项 age 为 4 秒、wait 为 100 毫秒，说明约 3.9 秒发生在发布之前，不能归给应用消费。

PendingEvent 可能还在等目标，RecentQueue 只保留历史，均不能充当等待回执的证据。

**Q20: [learning] 如何读输入分发的三组队列计数？**

AAOS13 的 `InputDispatcher.cpp` 用 ATrace 计数器记录三类队列（本地源码逐字核对）：

1. `iq`：尚未处理的全局入站队列。
2. `oq:<窗口名>`：该连接上等待写入应用输入通道的出站队列。
3. `wq:<窗口名>`：已写给应用、仍等待 `FINISHED` 确认的等待队列。

名称用固定 40 字节栈缓冲拼接（`char counterName[40]`），过长的通道名会被截断。旧文档中 "InputDispatcher inbound queue" 之类的名称不是源码写法，查询用 `GLOB 'oq:*'`、`GLOB 'wq:*'` 前缀匹配并 JOIN `process_counter_track` 限定 `system_server`。

counter 记录采样点、没有 `dur`，一个值持续到同轨道的下一次采样。要按“非零持续区间”分析时用窗口函数补时长：

```sql
SELECT track_id, ts, value,
  COALESCE(LEAD(ts) OVER (PARTITION BY track_id ORDER BY ts), trace_end()) - ts AS dur_ns
FROM counter
WHERE track_id IN (
  SELECT t.id FROM process_counter_track t JOIN process p USING (upid)
  WHERE p.name = 'system_server'
    AND (t.name = 'iq' OR t.name GLOB 'oq:*' OR t.name GLOB 'wq:*')
);
```

`LEAD()` 按同一 `track_id` 取下一采样时刻，末条用 `trace_end()` 兜底。解读：瞬间非零是正常流转。持续的 `iq` 表示入站未消费完，持续 `oq` 表示连接上有待写入事件，持续 `wq` 表示还有事件在等确认——队列堆积能缩小范围，但不能单独证明是主线程、socket 写入还是 `system_server` 调度的根因。

**Q21: [learning] 如何判断 InputDispatcher 的队列变化是否能解释输入延迟？**

先明确要解释的时间区间，再检查该区间内各队列及线程状态。

1. iq 描述待分发的全局输入队列，oq 和 wq 分别描述连接的待发送与待确认条目。
2. 某队列在目标区间内没有对应事件积压，不能把该区间直接归因为它排队。
3. 计数非零表示有条目，不足以单独证明事件年龄、根因或 ANR。还需结合事件身份、队列变化时刻与线程状态。

依据：Android 13 InputDispatcher 和《全链路解剖》06、07 篇。

## 第6节　超时归因

**Q22: [learning] 输入 ANR 需要哪些分发侧证据？**

先从 ANR 原因区分等待目标窗口与等待连接回执，再按同一时间窗核对分发记录。

1. **无焦点窗口** → 查目标显示、焦点应用及窗口加入和可获焦时刻。
2. **连接未响应** → 查目标连接、分发项序列号、wait 与超时配置，确认等待发生在哪个窗口。
3. **时间对齐** → 将分发器日志与应用线程、调度和回执记录换到同一时钟域，避免用故障后的空闲栈反推超时期间的状态。

**Q23: [learning] 输入 ANR 的常见根因，各自有哪些输入侧证据？**

按“事件停在哪个环节”分层排查。以下现象只能作为线索，需与同一时段的队列、线程和进程状态互证：

1. **主线程同步 Binder 链**：wq 堆积，主线程停在 Native Binder 事务且本进程 CPU 不高。沿 Binder 对端线程逐层查找等待链。
2. **主线程等锁**：wq 堆积，主线程处于阻塞状态，锁由后台线程持有。通过 trace 中的锁等待栈与 Binder 等待区分。
3. **主线程 I/O**：主线程等待文件或设备 I/O，可能呈现 Running 与不可中断等待状态交替。多次短延迟也可能累积成超时。
4. **进程冻结**：应用线程无法读取输入通道时，wq 可能持续堆积而 CPU 和线程栈看起来空闲。对齐目标 PID 的 freeze/unfreeze 记录、输入队列与超时记录。`cgroup.events` 可作旁证，D 状态或 `__refrigerator` 单独不足以证明冻结。受控关闭和重新开启冻结策略复测可增强因果证据。
5. **完成回报异常或焦点缺失**：应用空闲但完成回执未返回时，检查输入通道与回执链路。出现 `No focused window` 时，检查窗口创建和焦点建立是否过慢。

**Q24: [learning] 输入 ANR 为何在轨迹中找不到卡住的事件？**

`android_input_events` 的一行要求四个消息节点（发出、接收、FINISHED、确认）都匹配成功。触发 ANR 的事件往往停在等待队列里没有 `finish_ack`，因此不会出现在结果里——“表里没有”不等于“输入没发生”。

正确的证据组合有三份：

1. **ANR 时间锚点**：查 `android.anrs` 标准库的 `android_anrs` 表，读取 `system_server` 的 ErrorId、subject、计时器与 `anr_type`（工具侧材料口径），不要在 slice 表里按名称搜 "ANR"。`anr_dur_ms` 优先来自平台计时器。`default_anr_dur_ms` 只是 AOSP/Pixel 的参考默认值，OEM 可以改写，超时窗内用 `COALESCE(anr_dur_ms, default_anr_dur_ms)`。
2. **输入队列**：查同一窗口内 `wq:`/`oq:`/`iq` 的非零持续区间，确认堆积发生在哪类队列、是否持续到 ANR 附近。
3. **目标线程**：查目标主线程在超时窗内的运行、可运行、睡眠状态与长 slice。

已完成的往返延迟只用于观察超时前是否已经退化，不能替代未完成投递的现场（ANR 检测与其他超时契约见 [ANR 与系统故障诊断](../../08-性能与诊断/03-系统性能/06-ANR诊断.md)）。

检查跟踪数据源、记录窗口以及该事件是否已经完成。再用分发器等待队列和目标窗口回执核对，避免把采集缺口当成没有输入。
