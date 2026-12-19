# 系统事件分发

> 按“基础概念与主线 → 进阶机制与源码排查”组织。

## 第一章 基础机制

**Q1: [learning] InputDispatcher 在输入链中负责什么？**

InputDispatcher 接收待分发的 Android 输入事件，结合窗口、焦点和策略选择目标，再通过输入通道发送事件并跟踪处理结果。

它处理的对象是系统输入事件和窗口目标，应用内部哪个 View 消费事件由应用侧继续决定。

**Q2: [learning] 车机 VHAL 输入怎样进入系统处理？**

车机输入可由 VHAL 报告车辆输入属性，InputHalService 将属性转换或转交给 CarInputService，再由服务按事件类型和系统策略处理。

部分事件可能继续进入普通 Android 输入分发，部分由车机服务或获授权的接收方处理。是否路由到某个应用，取决于事件类型、权限和厂商配置。

**Q3: [learning] Android 13 系统分发的源码入口在哪里？**

Android 13 可从 `frameworks/native/services/inputflinger/dispatcher/InputDispatcher.cpp` 查看分发、队列和超时。车机专用处理可查看 CarInputService 和 InputHalService。

源码反映特定版本与分支，设备日志和运行时窗口状态仍是判断实际路由所需的证据。

## 第二章 进阶源码与排查

**Q4: [learning] 窗口输入事件为什么走 AF_UNIX SOCK_SEQPACKET 套接字而不是 Binder？Binder 在输入路径里还承担什么？**

窗口输入事件通过输入通道在系统与应用间传输，每条事件并非一次 Binder 调用。高频数据面使用 `socketpair(AF_UNIX, SOCK_SEQPACKET)`：报文保留边界，非阻塞写入在缓冲区满时返回 `WOULD_BLOCK`，对应用消费速度形成反压。按 AAOS13 源码核对（`frameworks/native/libs/input/InputTransport.cpp`），两端设为非阻塞并共享 Binder 令牌。

“输入事件不走 Binder”需要加限定：Binder 仍承担控制面，包括通道创建/移除、把客户端 fd 与令牌经 Parcel 传给目标进程、焦点与窗口策略回调、ANR 通知等。Binder 也支持 oneway 异步调用，不能用“Binder 只有同步模型”解释这个架构选择。

套接字里也不只有按键和动作消息：`FOCUS`、`POINTER_CAPTURE`、`DRAG`、`TOUCH_MODE`、应用返回的 `FINISHED` 等都走同一协议。窗口创建时的主路径是 `WindowState.openInputChannel()` → `InputManagerService.createInputChannel()` → `InputDispatcher::createInputChannel()` → `openInputChannelPair()`，服务端点包装成 `Connection`，客户端点作为可跨进程传递的 `InputChannel` 返回。

**Q5: [learning] InputDispatcher 中一条事件的 iq/oq/wq 三段队列如何迁移？wq=1 是否说明应用即将 ANR？**

一条事件的典型迁移是 `inbound → pending → outbound → publish → wait → FINISHED → remove`：监听链交付的事件先进入全局输入队列（`iq`），选定目标连接后包装成 `DispatchEntry` 进入该连接的输出队列（`oq:<channel>`），经 `InputPublisher` 写入通道成功后转入等待队列（`wq:<channel>`），收到序列号匹配的 `FINISHED` 才移除。三者在 Perfetto 中是 `ATRACE_INT` 计数器轨道，不是执行片段。

`wq=1` 只说明有一个已发布事件尚未完成，短暂非零是正常状态。判断是否指向 ANR 要同时看：最早分发项的 `deliveryTime` 与 `timeoutTime`、连接是否仍标记为可响应、应用是否已消费（`consumeTime`）、主线程处于 Running/Runnable/Sleeping、IME 与套接字回写是否在等待。只有事件年龄接近超时阈值、队列持续增长或连接被标记无响应时，才构成 ANR 证据。

反压的触发点是套接字实际不可写：`startDispatchCycleLocked()` 写入返回 `WOULD_BLOCK` 时，若 `waitQueue` 已有未完成事件则保留 `outboundQueue` 队首等待应用消费。若 `waitQueue` 为空却不可写，则视为异常并终止该连接的分发周期。排查堆积时分段看：`iq` 堆积查 dispatcher 线程调度与策略，`oq` 堆积查通道可写性与前序完成反馈，`wq` 堆积查应用主线程、`InputStage` 与 IME。

**Q6: [learning] 输入 ANR 的 5 秒从哪个时刻开始计时？哪些配置会改变它？“无焦点窗口 ANR”又是什么？**

连接型输入 ANR 的计时起点是 `InputDispatcher` 成功发布事件、设置 `deliveryTime` 的时刻，而不是硬件 `eventTime`，也不包含事件进入全局队列之前的延迟。默认基值是 AIDL 常量 `UNMULTIPLIED_DEFAULT_DISPATCHING_TIMEOUT_MILLIS = 5000`，再乘以读取 `ro.hw_timeout_multiplier` 的 `HwTimeoutMultiplier()`（默认 1）。按 AAOS13 源码核对，`InputDispatcher.cpp` 使用该常量与倍率组合。

改变实际超时的因素有三类：

1. 窗口可通过 `WindowInfo.dispatchingTimeout` 提供覆盖值。
2. 焦点应用有自己的分发超时。
3. 输入监视器使用 dispatcher 的监视器超时。

因此“所有按键和触摸都固定等 5 秒”不准确，具体事件的 `timeoutTime` 以发布时读取的配置为准，之后即使超时配置改变也不追溯已发送的分发项。事件发布后应用迟迟不消费、异步 IME 未返回、View 处理阻塞或 `FINISHED` 回传受阻，都会占用这段超时。

无焦点窗口 ANR 是另一类：某显示器上有焦点应用、没有焦点窗口、且来了需要焦点目标的事件时，分发器保留待处理事件并按焦点应用的超时等待窗口出现。触摸其他应用改变焦点会取消等待。它不表示 `onResume` 变慢就必然 ANR。超时到期后分发器先把连接标为 `responsive=false` 并合成取消事件，新的目标选择会跳过该连接。客户端恢复传回 `FINISHED` 且剩余条目未过期时，连接才被标记恢复。

**Q7: [learning] 过期事件（stale event）的判定阈值是什么？它与 ANR 检查、事件丢弃是什么关系？**

过期判定的默认式是 `currentTime - eventTime >= 10s × HwTimeoutMultiplier()`（按 AAOS13 源码核对为 `STALE_EVENT_TIMEOUT = 10s × 倍率`）。它是系统保护阈值而非交互体验目标，厂商可修改。判定只作用于尚未分发的事件：已发布并进入 `waitQueue` 的事件不再回到过期判定，改由 `AnrTracker` 按 `timeoutTime` 检查——所以“只有过期”说明事件在注入或队列中停留过久，“只有 ANR”说明事件已投递但应用没按时确认，两者阶段不同。

丢弃原因有优先级顺序：`POLICY`、`DISABLED` 先判，仍为 `NOT_DROPPED` 才检查过期（`STALE`），按键与非指针动作随后才可能命中 `BLOCKED`。对进行中的指针手势，为维持 `DOWN—MOVE—UP/CANCEL` 状态一致，过期也允许继续分发。丢弃后 `dropInboundEventLocked()` 还会按已分发状态合成取消事件，因此“原事件未投递”与“应用收到 CANCEL”可以同时发生，`CANCEL` 用于清理旧状态。

按键和动作事件使用单调时钟域，`SensorEntry` 使用启动时钟。注入端或驱动用错时钟基准会制造大量虚假过期事件。历史资料中的 `APP_SWITCH` 丢弃原因在 Android 13/17 的枚举中都已不存在，分析旧日志必须对照相应发布标签。

**Q8: [learning] 分发链上的误触抑制与事件分类组件是干什么的？没有分类硬件会怎样？**

InputReader 之后、InputDispatcher 之前有一段监听链（Android 13 为 `InputReader → UnwantedInteractionBlocker → InputClassifier → InputDispatcher`）。`UnwantedInteractionBlocker` 做无意触碰抑制（典型是手掌边缘误触的模型判断）。`InputClassifier` 做运动事件分类，输出 `MotionEvent.setClassification()` 可读的分类结果——`CLASSIFICATION_DEEP_PRESS`（重压，用于加速长按类交互）、`CLASSIFICATION_AMBIGUOUS_GESTURE`（歧义手势，会放大 slop 并延后长按）。分类能力来自 `android.hardware.input.classifier` HAL。设备没有该 HAL 时分类恒为 `CLASSIFICATION_NONE`，应用读到的永远是默认值（按 AAOS13 源码核对，分类器在无 HAL 设备上直通）。

版本边界：Android 14 起分类组件由 `InputProcessor` 承担，Android 15 链上增加 `PointerChoreographer`（统一指针呈现）。AAOS13 树上不存在这两个组件。做版本兼容的组件（如依赖深压分类的交互）必须处理“分类恒为 NONE”的回退路径，不能把重压交互建立在“一定有分类”的假设上。

排查应用侧线索：`MotionEvent.getClassification()` 返回值异常或恒为 NONE 时，先确认设备是否存在 classifier HAL（`dumpsys input` 可见监听链组件），再看是否是版本差异，最后才是交互代码问题。

**Q9: [learning] CarInputService 收到按键后的分发顺序是什么？哪一步可能“吃掉”按键？**

按 AAOS13 源码核对（`CarInputService.java` 的 `onKeyEvent`），顺序固定为五步：

1. **特殊键特判**：`KEYCODE_VOICE_ASSIST` 与 `KEYCODE_CALL` 走车机专用的长按/短按处理，不再往下走。
2. 强制分配显示：`assignDisplayId` 用 `CarOccupantZoneService.getDisplayIdForDriver()` 把目标显示类型换算成真实 displayId 并覆盖事件已有值——即使 VHAL 带了 displayId 也会被重写。
3. **仪表路由**：目标为仪表屏且已注册 cluster 键监听时，交给监听者消费。
4. **捕获仲裁**：`mCaptureController.onKeyEvent` 返回 true 时事件被捕获者吃掉，分发结束。
5. **默认注入**：调用注入实现（默认 `InputManagerHelper.injectInputEvent`）把事件交给系统 InputDispatcher。

会“吃掉”按键的就是第 1、3、4 步：语音/通话键被 CarService 自己消费（应用永远收不到原始事件）。仪表键给 cluster。其余键被任何持有捕获的客户端截走。排查“应用收不到某硬键”时按这五步从上往下查，每步都有对应的 dump 或日志。

**Q10: [learning] CustomInputEvent 是什么？为什么 OEM 自定义键“没人接收就直接丢弃”？**

`CustomInputEvent` 是车机为“Android 键值体系之外的按键”预留的通道：OEM 的 HMI 硬键（如自定义的模式切换键）不适合硬塞进标准 KEYCODE（占用系统键码有冲突风险），就通过 `HW_CUSTOM_INPUT` 上报自定义码，CarService 转成 `CustomInputEvent` 分发。官方约定的便捷码值是 F1–F10（1001–1010），实际可用任意整数，语义表由 OEM 自行维护。

“无人接收直接丢弃”是刻意的分发策略：按 AAOS13 源码核对（`CarInputService.onCustomInputEvent`），事件只投给注册了 `INPUT_TYPE_CUSTOM_INPUT_EVENT` 捕获的客户端（OEM 系统服务），没有任何捕获者时打警告日志并丢弃——**不注入系统、不给前台应用兜底**。设计理由是自定义键没有通用语义，与其让事件误导前台应用，不如要求消费方显式声明。

标准做法（官方 `SampleCustomInputService` 示例口径）：OEM 写一个特权系统服务，启动时 `requestInputEventCapture(INPUT_TYPE_CUSTOM_INPUT_EVENT)`，在回调里按码值表执行动作（如发 intent 打开地图）。第三方应用拿不到所需权限（`INJECT_EVENTS` 为签名级/特权级），所以自定义键天然不会泄漏给普通应用——这也是“厂商按键第三方应用收不到”问题的制度性答案。

**Q11: [learning] 应用或系统服务怎么“捕获”车机按键？捕获的仲裁规则是什么？**

通过 `CarInputManager.requestInputEventCapture()`：指定目标显示、输入类型数组（`DPAD_KEYS`、`NAVIGATE_KEYS`、`SYSTEM_NAVIGATE_KEYS`、`ROTARY_NAVIGATION`、`CUSTOM_INPUT_EVENT` 或 `INPUT_TYPE_ALL_INPUTS`）与回调，权限要求 `android.car.permission.CAR_MONITOR_INPUT` 或 `android.permission.MONITOR_INPUT`。回调可接收按键、旋钮、自定义事件与捕获状态变化；旋钮、自定义输入使用专用事件对象，不是触摸 MotionEvent。触屏仍走常规 Android 输入分发（按 AAOS13 源码核对，`car-lib/.../CarInputManager.java`）。

仲裁规则是**排他栈**而不是共享订阅（按 AAOS13 源码核对，`InputCaptureClientController.java`）：每块屏维护“全量捕获栈 + 按类型捕获栈”，只有栈顶的客户端收事件。新申请者压栈即拿走授权，被顶掉者经 `onCaptureStateChanged` 收到收窄后的类型集。全量捕获（`TAKE_ALL_EVENTS_FOR_DISPLAY`）活跃期间其他申请得到 DELAYED 暂缓授权。全量捕获本身只授予系统进程（cluster 屏额外放行 cluster Home 包名）。另一个易踩点：同一进程的同一 `CarInputManager` 实例对同屏后注册的回调会覆盖先注册的。

还有一个精确边界：`ROTARY_VOLUME`（音量旋钮类型）**不在合法捕获类型里**——音量旋钮事件不可捕获，永远走“转成音量键注入”的兜底路径。多音区下音量旋钮路由到哪个音区由音频侧的多音区归属决定，与输入捕获无关。排查“某应用打开后按键/旋钮全失效”，第一 suspect 就是它申请了捕获压栈排挤了默认分发。

**Q12: [learning] dumpsys input 的输出怎么分段阅读？**

输出按组件分段，从上到下对应分发链（按 AAOS13 源码核对，`InputDispatcher.cpp` 的 dump 实现与 EventHub/InputReader 各自的 dump）：

1. **Configuration 段**：显示输入分发配置，例如按键重复参数和显示器策略。用来核对实际生效设置。
2. **EventHub 段**：列出设备身份、能力、加载的 `.kl`/`.kcm`/`.idc` 文件路径及相关设备信息。用于排查设备发现和映射。
3. **InputReader 段**：显示每台设备的 mapper 状态、AssociatedDisplay、Orientation、仿射矩阵等触摸坐标变换参数及最近事件统计。用于排查设备分类与坐标转换。
4. **InputDispatcher 段**：显示焦点、窗口触摸区域、监视者、连接队列、注入状态和延迟统计。用于追踪事件目标与分发等待位置。

阅读纪律：先确认问题归属哪一段再细读，整段通读效率低。多屏设备所有窗口条目都带 displayId，先按屏过滤再分析。改过配置或做过注入后，前后各取一次 dump 做对比比单次快照更有诊断力。

**Q13: [learning] iq/oq/wq 之外，dump 里的 RecentQueue、PendingEvent、AppSwitch 是什么？**

三段队列的迁移语义不在此重复，这里给 dump 视角的字段口径（按 AAOS13 源码核对，`InputDispatcher.cpp`）：

1. `RecentQueue`：最近分发事件的调试快照，可用于核对历史，不参与队列超时判定。
2. `PendingEvent`：分发器当前尚未完成处理的事件，例如正在等待焦点窗口出现的事件。
3. `AppSwitch: pending, due in Xms`：应用切换键相关的待处理状态和剩余时间。
4. **命令队列与延迟统计**：`CommandQueue: size=` 表示分发器内部待执行命令数。延迟聚合字段的含义应按目标 Android 版本源码解释。

判读组合：wq 堆积且 age 增长 → 查目标应用主线程。iq 堆积 → 查分发器调度与监视链。oq 堆积而 wq 空 → 查通道与完成回报路径。AppSwitch 频繁 pending → 查系统负载与桌面应用启动。

**Q14: [learning] 输入 ANR 的“输入侧”证据链怎么取？**

进程侧的解读（trace、CPU、锁）是 ANR 归因的另一半证据。输入侧要补的是分发器自己的记录，组合四步：

1. **定性**：EventLog 的 `am_anr` 类型确认是输入超时还是无焦点窗口（两者的输入侧含义不同——前者事件已投递未完成，后者事件在等目标出现）。
2. **对账**：`dumpsys input` 里目标连接的 wq 深度与队首 age，对照超时阈值——age 接近阈值说明“事件确实在等应用”，age 远超阈值仍在说明完成回报路径异常（回报丢失类问题，表现为应用栈空闲却 ANR）。
3. **验证消费方状态**：对照应用主线程状态、CPU 和进程调度记录，确认应用是否有机会读取并完成事件。
4. **时钟对齐**：分发器日志的时间戳与 trace 的时钟域要先对齐再下时序结论——跨时钟域直接比时差会得出“慢了几十秒”的假象（社区案例库的常见教训）。

证据齐了再归因：输入侧只能证明“事件在分发器与应用之间停留多久”，“为什么停留”要看进程侧——两层证据拼起来才构成完整因果链。

**Q15: [learning] 防误触（口袋模式、来电黑屏）是怎么实现的？车机的手套模式属于哪一层？**

三层机制各管一段：

1. **来电黑屏**：通话应用可申请 `PROXIMITY_SCREEN_OFF_WAKE_LOCK`，系统依据接近传感器状态关闭屏幕以避免脸部误触。可从 `dumpsys power` 的唤醒锁状态辅助核对。
2. **口袋防误触**：设备厂商可在框架策略或专用服务中依据接近状态、持续时间和姿态拦截触摸或唤醒。传感器孔被遮挡可能造成误判，排查应同时看传感器读数和策略切换日志。
3. **触摸遮挡过滤**：应用可启用 `filterTouchesWhenObscured` 等窗口遮挡防护。它处理覆盖窗口造成的触摸风险，与接近传感器策略不同，但也可能表现为局部点击无效。

车机手套模式不是框架层机制：它是触控 IC 固件的灵敏度档位（厂商驱动的 sysfs/proc 节点切换），框架与应用无感知。定位“防误触类失效”先分清层：来电黑屏失效查唤醒锁与传感器数据。口袋模式误拦查策略条件与传感器误判。手套模式下无反应查 TP 固件档位。三者命令入口完全不同，混查低效。

**Q16: [learning] 输入 ANR 的常见根因，各自有哪些输入侧证据？**

按“事件停在哪个环节”分层排查；以下现象只能作为线索，需与同一时段的队列、线程和进程状态互证：

1. **主线程同步 Binder 链**：wq 堆积，主线程停在 Native Binder 事务且本进程 CPU 不高。沿 Binder 对端线程逐层查找等待链。
2. **主线程等锁**：wq 堆积，主线程处于阻塞状态，锁由后台线程持有。通过 trace 中的锁等待栈与 Binder 等待区分。
3. **主线程 I/O**：主线程等待文件或设备 I/O，可能呈现 Running 与不可中断等待状态交替。多次短延迟也可能累积成超时。
4. **进程冻结**：应用线程无法读取输入通道时，wq 可能持续堆积而 CPU 和线程栈看起来空闲。对齐目标 PID 的 freeze/unfreeze 记录、输入队列与超时记录；`cgroup.events` 可作旁证，D 状态或 `__refrigerator` 单独不足以证明冻结。受控关闭和重新开启冻结策略复测可增强因果证据。
5. **完成回报异常或焦点缺失**：应用空闲但完成回执未返回时，检查输入通道与回执链路。出现 `No focused window` 时，检查窗口创建和焦点建立是否过慢。

快速识别口诀：先看 am_anr 类型分“有事件”与“无焦点”两族。有事件族再看 wq age 与应用栈/CPU 的组合——“忙”是前三类（用 trace 分辨 Binder/锁/IO），“闲”是后两类（查冻结与回报）。归因结论要与输入侧证据互证，单凭进程栈或单凭队列都不闭环。

**Q17: [learning] Input connection ANR 报告里的“队首事件”能当作触发超时的那条事件吗？**

队首事件是诊断线索，但未必是触发超时的事件。InputDispatcher 按每条已发布事件的期限跟踪超时；窗口超时配置变化时，较新的事件也可能更早到期。应结合 `dumpsys input` 中连接的 `WaitQueue` 明细、超时报告和事件时间线判断，不能只凭队首事件或队列长度归因。

**Q18: [learning] "Application does not have a focused window" 指向什么问题？为什么不能按“点击事件处理超过 5 秒”来排查？**

这条 reason 来自 InputDispatcher 的另一条路径：系统已知道 focused application（应获得焦点的应用），却等不到可接收输入的 focused window，独立计时器到期后生成 `<应用> does not have a focused window`（AAOS13 源码原样）。它与“事件处理慢”的 connection 超时是两条路径，表示系统还没有合适窗口接收输入。

常见检查方向是启动链而非事件处理：Activity 启动是否卡在 bindApplication 或 Application.onCreate、首个窗口是否迟迟未加入 WMS、窗口切换期间焦点 token 是否对应错误、显示切换或多窗口状态是否异常。责任归属由 WMS 的 AnrController 按输入 token、窗口、Activity 与 PID 判定，被记录的进程不一定是用户当时看到的界面进程。Android 17 为这条路径增加了 deadline 前的 pre-ANR 预警，AAOS13 没有该机制。

**Q19: [learning] InputDispatcher 的 iq、oq、wq 队列计数器在 trace 里长什么样？怎么把采样点变成区间？**

AAOS13 的 `InputDispatcher.cpp` 用 ATrace 计数器记录三类队列（本地源码逐字核对）：

1. `iq`：尚未处理的全局入站队列。
2. `oq:<窗口名>`：该连接上等待写入应用输入通道的出站队列。
3. `wq:<窗口名>`：已写给应用、仍等待 `FINISHED` 确认的等待队列。
名称用固定 40 字节栈缓冲拼接（`char counterName[40]`），过长的通道名会被截断。旧文档中 "InputDispatcher inbound queue" 之类的名称不是源码写法，查询用 `GLOB 'oq:*'`、`GLOB 'wq:*'` 前缀匹配并 JOIN `process_counter_track` 限定 `system_server`。

counter 只在值变化时记录采样点、没有 `dur`，一个值持续到同轨道的下一次采样。要按“非零持续区间”分析时用窗口函数补时长：

```sql
SELECT track_id, ts, value,
  COALESCE(LEAD(ts) OVER (PARTITION BY track_id ORDER BY ts), trace_end()) - ts AS dur_ns
FROM counter ...;
```

`LEAD()` 按同一 `track_id` 取下一采样时刻，末条用 `trace_end()` 兜底。解读：瞬间非零是正常流转。持续的 `iq` 表示入站未消费完，持续 `oq` 表示连接上有待写入事件，持续 `wq` 表示还有事件在等确认——队列堆积能缩小范围，但不能单独证明是主线程、socket 写入还是 `system_server` 调度的根因。

**Q20: [learning] 分析输入 ANR 时，为什么 android_input_events 里可能没有卡住的那个事件？正确的证据组合是什么？**

`android_input_events` 的一行要求四个消息节点（发出、接收、FINISHED、确认）都匹配成功。触发 ANR 的事件往往停在等待队列里没有 `finish_ack`，因此不会出现在结果里——“表里没有”不等于“输入没发生”。

正确的证据组合有三份：

1. **ANR 时间锚点：**查 `android.anrs` 标准库的 `android_anrs` 表，读取 `system_server` 的 ErrorId、subject、计时器与 `anr_type`（工具侧材料口径），不要在 slice 表里按名称搜 "ANR"。`anr_dur_ms` 优先来自平台计时器；`default_anr_dur_ms` 只是 AOSP/Pixel 的参考默认值，OEM 可以改写，超时窗内用 `COALESCE(anr_dur_ms, default_anr_dur_ms)`。
2. **输入队列：**查同一窗口内 `wq:`/`oq:`/`iq` 的非零持续区间，确认堆积发生在哪类队列、是否持续到 ANR 附近。
3. **目标线程：**查目标主线程在超时窗内的运行、可运行、睡眠状态与长 slice。
已完成的往返延迟只用于观察超时前是否已经退化，不能替代未完成投递的现场（ANR 检测与其他超时契约见 [ANR 与系统故障诊断](../../08-性能与诊断/02-系统性能/04-ANR诊断.md)）。

**Q21: [learning] InputFilter 会怎样改变事件进入 InputDispatcher 队列的路径？**

Android 13 启用 InputFilter 时，事件可以先交给过滤路径，再由过滤端决定是否回注；因此最初的通知不一定立刻进入分发队列。

1. 未启用过滤时，合格事件可沿普通路径入队。
2. 启用过滤时，事件先被送往过滤器；过滤器可能拦截，或将事件回注系统继续分发。
3. 观察到通知到分发之间的间隔时，应分别核对过滤开关、回注和队列时序，不能直接称为入队等待。

依据：Android 13 InputDispatcher.cpp 的 notifyMotion 与 injectInputEvent。

**Q22: [learning] 一次输入事件为什么可能分发给多个连接？**

系统为同一输入事件选出多个合法目标时，会为各连接准备独立的分发条目。除普通目标窗口外，符合条件的监视窗口也可能收到事件。

1. 每个连接有自己的输出队列、等待队列和回执。
2. 多个目标的完成时间可能不同，不能用一个窗口的回执推断其他连接已处理。
3. 多指拆分、监视和目标准入均受窗口配置与系统策略约束。

依据：Android 13 InputDispatcher.cpp 的目标选择与分发路径。

**Q23: [learning] 应用回执已经发出，为什么系统的等待队列可能稍后才减少？**

应用发送完成回执与 InputDispatcher 处理该回执是两个时刻。系统分发线程需要获得 CPU、读取通道消息并匹配条目，才能从对应等待队列移除。

因此等待队列的驻留时间可能包含应用处理、回执传输和分发线程处理回执的等待，不能全部归为应用回调耗时。依据：Android 13 InputDispatcher 与 InputTransport。

**Q24: [learning] 怎样判断 InputDispatcher 的队列变化是否能解释输入延迟？**

先明确要解释的时间区间，再检查该区间内各队列及线程状态。

1. iq 描述待分发的全局输入队列，oq 和 wq 分别描述连接的待发送与待确认条目。
2. 某队列在目标区间内没有对应事件积压，不能把该区间直接归因为它排队。
3. 计数非零表示有条目，不足以单独证明事件年龄、根因或 ANR；还需结合事件身份、队列变化时刻与线程状态。

依据：Android 13 InputDispatcher 和《全链路解剖》06、07 篇。
