# 04 让一次接听往返两套 Telecom

沿用手机 A 的第一轮查询。蓝牙进程已知道第 1 路正在振铃，车机屏幕还没有对应的卡片。我们给这通电话一个短标识 U7，跟着它进入 Telecom。随后从界面发起接听，一直追到另一台 Android 手机，再等状态回到同一张卡片。

## 4.1 来电怎样进入车机 Telecom

### 同一通电话在四处的表示

![手机来电如何穿过 Telecom 到达车机界面？](images/08.svg)

Telephony 处理本机移动通信能力，Telecom 协调来自不同提供者的通话，ConnectionService 提供可操作的连接，InCallService 接收面向用户的通话对象。车机显示一通手机来电时，移动网络那端的 Telephony 通常运行在手机上。

从 Android 13 源码区分四类同名对象。蓝牙 HfpClientCall 表示远端状态，HfpClientConnection 继承 android.telecom.Connection，Telecom 内部有 com.android.server.telecom.Call，拨号应用拿到 android.telecom.Call。它们通过标识和跨进程消息保持联系，无法跨进程比较 Java 引用。

```mermaid
flowchart LR
    A[手机网络通话] --> B[车机 HfpClientCall]
    B --> C[HfpClientConnection]
    C --> D[Telecom 内部 Call]
    D --> E[拨号应用 Call]
    E -->|answer| D
    D -->|onAnswer| C
    C -->|HFP 动作| A
```

图中正向箭头表示状态传播，反向箭头表示控制意图，中间省略 Binder 代理。假如车机另有本地蜂窝账户，两个来源可能都出现在同一拨号界面。定位时先读 Details 中的 PhoneAccountHandle。

### 把手机 A 注册为电话账户

PhoneAccount 把可提供通话的服务与设备身份关联，Telecom 使用 PhoneAccountHandle 将新通话交给相应提供者。两部手机可以共用同一个 ConnectionService 类，但需要区分账户。

跟读 `hfpclient/connserv/HfpClientConnectionService.java` 的 [createAccount](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#357)。这个标签用服务组件和设备地址构造句柄，声明支持 tel，并设置 CALL_PROVIDER。[HfpClientDeviceBlock](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientDeviceBlock.java#60) 构造时注册、启用账户，还会调用 setUserSelectedOutgoingPhoneAccount。第二台手机连上后若外拨设备发生变化，应检查调用顺序及 Telecom 最终选中的账户。

HfpClientConnectionService.onCreate 中还会清理本包电话账户。重启时要跟踪账户重新注册和已有通话恢复。调试日志用 A、B 代替地址，生产数据不要原样输出句柄。

### 电话账户为什么能在没有来电时出现

回到设备连接完成的时刻。[免提状态机](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#1965) 在连接状态改变时通知通话服务，[设备接入分支](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#125) 为已连接的 A 创建一个设备块。这里还没有任何人拨号。注册账户的意义是让系统先认识一条可提供通话的路径，之后才有地方安放一条具体的来电。

把顺序反过来，再启动一次通话服务。[onCreate](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#179) 会枚举已有连接，[设备块构造过程](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientDeviceBlock.java#74) 主动查询该设备当前的电话。若只注册变化监听，启动之前接起的电话可能再也不产生“新来电”事件。这里的存量查询正是为了恢复那部分事实。设备已经断开时查询也可能返回 null，因此不能把一次接入通知当成跨多次异步调用的存活保证。

设备离开时顺序同样重要。服务从设备表移除 A 的块，再执行清理。以后拿着 U7 返回的请求必须重新查表。旧对象可以仍被其他线程引用，但已经没有资格代表本轮连接。这也是双设备系统不能只保存一个全局 currentCall 的原因。

### 从新来电上报到 onCallAdded

蓝牙广播与向 Telecom 报告通话是两个出口。它们共享上游，广播到达只能证明上游走到了通知点。

1. [HeadsetClientStateMachine.sendCallChangedIntent](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#354) 发 ACTION_CALL_CHANGED，并直接调用 HfpClientConnectionService.onCallChanged。检查服务实例和对应设备的 HfpClientDeviceBlock 是否存在。
2. 设备块对新对象先执行 buildConnection。INCOMING 或 WAITING 分支把 UUID 和带内铃声标记放入附加数据，通过 TelecomManager.addNewIncomingCall 报告。
3. 进入 `packages/services/Telecomm/src/com/android/server/telecom/`。TelecomServiceImpl.addNewIncomingCall 校验账户与调用者，经意图处理进入 [CallsManager.processIncomingCallIntent](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/CallsManager.java#1254)。系统内部 Call 启动 startCreateConnection。
4. Telecom 通过 ConnectionServiceWrapper 请求提供者创建连接。HfpClientConnectionService.onCreateIncomingConnection 取回 UUID，定位设备块中的对象并返回。这里的“创建”可以取回已构建的连接。
5. 继续查 CallsManager.onSuccessfulIncomingCall、来电筛选和 [InCallController.onCallAdded](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/InCallController.java#1137)。服务尚未绑定时会走 bindToServices，已绑定时检查通话是否分发给目标服务。最后才到应用 InCallService.onCallAdded。

已有广播却没有第 2 步，先查设备块和通话类别。第 4 步成功而应用无回调，检查当前用户、拨号角色、车载界面选择、筛选结果和服务绑定。已有应用回调却无窗口，转查通知、界面生命周期及车载显示策略。

沿这五步做一次对象追踪。假定手机 A 的账户为 PA，协议索引是 1，蓝牙对象的 UUID 简记为 U7。[创建并报告来电](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientDeviceBlock.java#194) 把 U7 包装为 ParcelUuid 放入附加参数。[TelecomServiceImpl](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/TelecomServiceImpl.java#1279) 接到的是 PA 和参数包。它无法凭索引 1 区分手机 A 和 B，也不需要解析 AT。

```text
A 的通话表      1 → HfpClientCall(U7)
A 的设备块      U7 → HfpClientConnection
上报给 Telecom  PA + U7
回到提供者      PA 找设备块，U7 找原 Connection
应用看到的对象  由 Telecom 分发的 android.telecom.Call
```

在 [onCreateIncomingConnection](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#241) 返回前暂停。假如此时手机已撤回来电，原来的 U7 可能已经移除。即便同一部手机随后又来一通索引为 1 的电话，也不能用最新那通填补这次创建请求。账户决定由谁提供通话，UUID 决定本次请求要取回哪个对象。

### 进程边界上究竟传了什么

接下来进入界面进程。[sendCallToService](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/InCallController.java#1917) 最终调用目标 IInCallService 的 addCall，交给对方的是按接收服务处理过的 ParcelableCall。跨 Binder 的是可序列化的通话描述，蓝牙服务中的 HfpClientConnection 仍由原进程持有。这个区分解释了为什么界面可以定制显示，却不能直接修改远端状态机的 mCalls。

[应用 Binder 入口](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/InCallService.java#367) 将新增事件转交给消息处理，[处理消息时](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/InCallService.java#290) 调用 Phone.internalAddCall。这里的 Phone 是 Telecom 框架内部的通话集合，不能与手机调制解调器混作一谈。打开 [internalAddCall](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/Phone.java#153)，按实际先后顺序缩写如下。

```text
用 ParcelableCall.id 查本地表
  ├─ 首次到达 → 构造应用 Call，存入 ID 表和通话集合
  │             → internalUpdate 填充当前属性
  │             → fireCallAdded → 应用 onCallAdded
  └─ 已有对象 → 检查通话树，更新已有对象
```

先存表、后通知，有一个直接好处。应用在 onCallAdded 里立刻读当前通话或注册回调时，对象已经属于本地集合，也已经装入首份状态。若界面只等下一次 onStateChanged 才画来电，手机持续振铃且状态一直不变时，就可能直到挂断都没有画出第一帧。

现在可以解释 U7 到了哪里。它用于蓝牙设备块找回提供者端 Connection。应用回传操作用的是 Telecom 分配的通话 ID。两种 ID 分别解决两次对象查找问题，不能把 U7 当成拨号应用一定可以获得的公开字段。

### 带着一通进行中的电话上车

手机在车机连接前已有电话，车机需要把一通进行中的电话加入本地管理。Unknown 表示这条通话对 Telecom 是新获知的，不能由此推断来电号码被隐藏。

HfpClientDeviceBlock 在首次见到 DIALING、ALERTING、ACTIVE 或 HELD 时可走 addNewUnknownCall，再由 [onCreateUnknownConnection](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#282) 取回对应 Connection。测试先在手机接通普通实验通话，再让车机回连。预期界面直接显示进行中的通话，不能重新响铃，也不能重新向手机发送拨号命令。

若连接在 DISCONNECTING 后又回到活动等状态，该版本还有关闭旧 Connection 并重建的特殊分支。比较旧对象的移除和新对象的添加，避免把 UI 对象更新误判成网络重复来电。

## 4.2 界面和方向盘怎样选中同一个对象

### 拨号界面接住第一份状态

在服务层按 Call 注册回调，注册后立即读取当前值，移除时撤销注册。页面只订阅该服务维护的模型，不能把 Activity 是否存在作为电话是否存在的条件。

以下片段针对 Android 13，演示已被系统选中的 InCallService 如何维护最小状态。省略拨号角色申请、服务清单、通知与实际视图。

```kotlin
class CarCalls : android.telecom.InCallService() {
    private val states = mutableMapOf<android.telecom.Call, Int>()
    private val callback = object : android.telecom.Call.Callback() {
        override fun onDetailsChanged(c: android.telecom.Call, d: android.telecom.Call.Details) {
            if (c in states) states[c] = d.state
        }
        override fun onStateChanged(c: android.telecom.Call, state: Int) {
            if (c in states) states[c] = state
        }
    }
    override fun onCallAdded(c: android.telecom.Call) {
        if (c in states) return
        c.registerCallback(callback, android.os.Handler(mainLooper))
        states[c] = c.details.state
    }
    override fun onCallRemoved(c: android.telecom.Call) {
        states.remove(c)
        c.unregisterCallback(callback)
    }
    override fun onDestroy() {
        states.keys.forEach { it.unregisterCallback(callback) }
        states.clear()
        super.onDestroy()
    }
}
```

回调串行放在主线程，迟到回调用成员检查挡住。重新绑定后用系统重新交付的对象恢复列表。若要显示会议，还要订阅父子关系和能力变化。普通应用仅声明服务不能获得任意通话，需满足系统的角色与服务选择条件。

### 按键抵达时，电话可能已经接起

把按键转换为绑定目标通话的一次明确意图，执行前重查目标状态。用执行时的全局状态翻转“接听或挂断”，会把队列中迟到的接听变成挂断。

假设按下时 A1 正在响铃，手机先接起，松开事件稍后到车。输入层先核实车辆按键经车辆硬件抽象层或 Linux 输入设备进入，检查按下、重复、长按和抬起分别由谁消费。再沿系统按键策略、车载输入服务或产品分发器找到真正调用 Call.answer 的一方。不同车型可能只走其中一条路径。

建议在首次识别短按时保存用户、账户、通话标识和操作序号。到达执行线程时，A1 已活动就结束这次接听，A1 已消失也不能把它转交给刚响铃的 B1。回放时分别记录物理事件数、业务意图数和发往手机的命令数。两条输入事件、一个意图、一条命令是合理结果。

## 4.3 一次接听的去程与回程

### 只有一路来电时的 ATA

拨号界面对目标 Call 调用 answer，Telecom 路由到相应 Connection，蓝牙服务根据当前通话类型选择命令。只有后续远端状态确认后，才可认为手机已接通。

```text
android.telecom.Call.answer
 → InCallAdapter → CallsManager.answerCall
 → com.android.server.telecom.Call.answer → ConnectionServiceWrapper.answer
 → HfpClientConnection.onAnswer
 → HeadsetClientService.acceptCall → HeadsetClientStateMachine.acceptCall
 → NativeInterface.handleCallAction → btif handle_call_action
 → BTA 命令处理 → RFCOMM 上的 ATA
```

此图省略中间接口封装。[onAnswer](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnection.java#253) 使用 [CALL_ACCEPT_NONE](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#542)。普通 INCOMING 接受该标志并选择 CALL_ACTION_ATA。若用户按键到达时目标已消失，状态机可能根本找不到可接听项。抓包没有 ATA 时先确认最后一个被执行的方法。看到 ATA 和 OK 后继续查 call、callsetup、CLCC、Connection.setActive 和应用状态，最后独立确认语音。

### 接听为何需要两次反向查表

看 [应用 Call.answer](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/Call.java#1715)。方法很短，把 mTelecomCallId 和 videoState 交给 [InCallAdapter.answerCall](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/InCallAdapter.java#58)。按下去的时候界面没有把整份 ParcelableCall 再发回去。因为点击时的内容可能已经过期，服务端需要按 ID 在自己管理的对象集合里重新确认这通电话。

第一跳到车机 Telecom。沿 [CallsManager.answerCall](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/CallsManager.java#2425) 进入 [系统内部 Call.answer](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/Call.java#2468)。通过当前通话关联的 ConnectionServiceWrapper，Telecom 找到处理这通电话的提供者。再看 [包装层的 answer](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/ConnectionServiceWrapper.java#1718)，它通过自己的映射取得 callId，语音和视频接听分别进入不同的接口方法。

第二跳回到蓝牙进程。[提供者 Binder 入口](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/ConnectionService.java#427) 把 callId 放进 MSG_ANSWER，[Handler](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/ConnectionService.java#1131) 消费它。[answer(String)](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-13.0.0_r1/telecomm/java/android/telecom/ConnectionService.java#2228) 还要区分普通连接与会议。普通分支找到原对象后才会调用 HfpClientConnection.onAnswer。这段查找在方法名相同的两套 Call 之间最容易漏读。

```text
界面 Call       使用 Telecom ID，请求接听
车机 Telecom    找当前系统 Call → 选提供者 → 取该提供者的连接 ID
蓝牙进程         连接 ID → HfpClientConnection → 设备 A
原生接口         A + 动作枚举 + 索引参数 → 具体 AT 字符
```

接着越过 [handleCallActionNative](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/jni/com_android_bluetooth_hfpclient.cpp#727)。这里的函数签名携带地址、动作和索引，不会直接携带字符串 ATA。由 [handle_call_action](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/btif/src/btif_hf_client.cc#523) 检查当前设备和能力，最后到 [ATA 分派点](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#2248) 选择编码函数。这些转换允许不同的上层请求在相同状态下复用同一个协议动作，也让底层可以在不支持某项能力时拒绝提交。

### ATA 抵达手机之后，接通又怎样传回车机

从手机 HeadsetStateMachine 的接听事件继续到 [HeadsetSystemInterface.answerCall](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfp/HeadsetSystemInterface.java#157)，再到 [BluetoothInCallService.answerCall](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#351)。最后一处会找正在振铃或模拟振铃的对象，存在时调用音频接听。

Android 13 该方法在锁内检查修改权限，若找不到目标返回 false。找到后调用 call.answer 并返回 true。这个返回说明手机已执行接听调用，网络是否最终接通仍看后续状态。若手机用户先拒绝，车机稍晚到的 ATA 可能已无目标。

将两次实验只改变按键时刻。第一次在手机仍持续振铃时按车机接听。第二次在模拟网络撤回来电后让延迟命令到达。若两次车机都发出 ATA，第二次手机无可接听对象，就能解释相同发包对应不同结果。无需把问题先归到车机麦克风。

**接通状态通过事件传回。** 命令结果和呼叫状态分开处理。车机根据手机的指标变化查询当前通话，不能把接听函数返回当作通话已经活动。沿用 A 的索引 1，条目从 `1,1,4,0,0` 变为 `1,1,0,0,0`。[状态机保留项更新](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#499) 修改原对象，[sendCallChangedIntent](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#354) 通知蓝牙通话服务。设备块根据原 UUID 找到 Connection，[handleCallChanged](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnection.java#129) 对 ACTIVE 调 setActive。车机 Telecom 才有新的连接状态可以分发。

如果在手机屏幕上完成接听，车机这一侧没有 Call.answer，也没有它发出的 ATA，返回路径仍然能完整执行。把这次对照加到测试里，能发现一种常见界面错误，即通话计时只在本地点击回调里启动。

### 拨号、拒接、挂断与通话内操作

先看用户动作的对象是新通话、现有通话还是通话内信号，再检查当时是否有其他活动或保持通话。下表是协议层常见形式，具体选择取决于状态与对端能力。

| 动作 | 常见线上形式 | 完成证据 |
|---|---|---|
| 指定号码语音外拨 | `ATD<号码>;` | 新索引出现并推进状态 |
| 末号重拨 | `AT+BLDN` | 手机建立新外拨 |
| 单路拒接或结束 | `AT+CHUP` | 目标消失，其他通话符合预期 |
| 双音多频 DTMF（Dual-Tone Multi-Frequency） | `AT+VTS=5` | 授权测试语音菜单识别按键 |
| 启动或关闭手机语音识别 | `AT+BVRA=1` 或 `AT+BVRA=0` | 对端识别状态及音频变化 |

车机主动外拨通常由 TelecomManager.placeCall 提交号码和账户，经过账户选择、权限及策略处理，走 [onCreateOutgoingConnection](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#264)，设备块创建 HfpClientConnection 并进入拨号逻辑。重新观察到手机已有的外拨走本篇的 Unknown 路径。区分两者可以避免一次网络呼叫生成两张卡片。

判别拒接和挂断要看动作前的状态。相同 CHUP 可能对应来电时拒接，也可能对应活动时挂断。DTMF 的键盘音只证明车机播放了反馈，无法证明语音服务器收到数字。测试数据应使用封闭语音菜单，不记录真实输入。

### 反向走一遍外拨，为什么通话对象先于无线命令出现

把同一部 A 当成外拨账户，使用隔离电话模拟器中的虚构分机。[创建外拨连接](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#264) 从请求取得 Uri，[HfpClientConnection 构造器](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnection.java#65) 取出号码部分，将设备与号码交给 dial。这里没有收到过新来电，自然也没有一个现成的 U7 可以取回。

[HeadsetClientService.dial](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java#1061) 接受已连接或连接中的设备状态，构造临时索引 -1 的 HfpClientCall，置为 DIALING，把它作为 DIAL_NUMBER 的消息对象发送，然后返回同一个对象。允许在这里提交，仍然不保证稍后能够发出无线命令。读 [状态机消费分支](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#1354)，就能看清两个时间点之间的差别。

```text
返回给通话提供者                    状态机线程
临时对象 U8，索引 -1                mCalls[-1] = U8
界面可以进入拨号中                  ├─ 原生接受 → 记录动作，查询通话
                                  └─ 原生拒绝 → 通知终止，移除 -1
```

[原生 dial](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/btif/src/btif_hf_client.cc#480) 仍会确认服务级连接。有号码指针时提交 ATD，空指针分支请求末号重拨。[字符串生成函数](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#1978) 将普通非空号码写成 `ATD<号码>;`，末尾另加回车。若后来远端分配索引 4，就回到 [第 03 篇的临时对象关联](03-HFP与通话状态.md#外拨时先给对象一个临时位置)。U8 从临时位置移到 4，界面无需再增加第二张卡片。

现在比较两个失败。若 dial 一开始返回 null，提供者构造阶段即可报告错误。若已经有 U8，随后原生才拒绝，用户可能先看到拨号页再立刻退出。这两种现象分别对应同步检查和异步执行，不能合并成同一个“手机拒绝拨号”。

## 4.4 把一通电话变成两通

### 在同一部手机上切换两路电话

呼叫等待涉及现有活动通话的去留，CHLD 把这个决定连同接听一起交给同一部手机。应先确定活动、等待、保持三类集合，再判断允许的操作。

| 初始集合 | 目标 | 常见动作 | 查询期望 |
|---|---|---|---|
| 1 活动，2 等待 | 保留 1 接 2 | `AT+CHLD=2` | 1 保持，2 活动 |
| 1 活动，2 等待 | 结束 1 接 2 | `AT+CHLD=1` | 只剩 2 活动 |
| 1 活动，2 等待 | 拒绝等待 | `AT+CHLD=0` | 1 活动 |
| 1 活动，2 保持 | 交换 | `AT+CHLD=2` | 1 保持，2 活动 |
| 1 活动，2 保持 | 合并 | `AT+CHLD=3` | 核对多方标记和成员关系 |

在 Android 13 的 acceptCall 中，WAITING 且已有活动通话时，NONE 与 HOLD 都选择 CHLD_2，TERMINATE 选择 CHLD_1。若找到的是 HELD 且另有活动通话，NONE 分支可能选择 CHLD_3。原生 [handle_call_action](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/btif/src/btif_hf_client.cc#523) 还会检查三方或合并能力。按钮应反映实际可用操作，不能把同一个“接听”标签无条件映射为 ATA。

### 一个 CHLD 触发多个本地动作

一个命令可能协调多个对象。Android 13 的 [BluetoothInCallService._processChld](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#781) 依据当前活动、振铃、保持及会议能力分支处理。

CHLD=1 分支可先断开活动通话，若活动对象属于活动会议还可能断开会议父对象。接着有振铃就接听，否则有保持就解除保持。CHLD=2 在支持会议交换时可能调用 swapConference，否则根据振铃或保持状态执行接听或解除保持。CHLD=0 则优先拒绝振铃，也可释放保持通话。

这解释了为什么同一条控制指令可能带来一串状态变化。中间曾出现无活动电话，不足以证明操作最终失败。记录动作前完整集合、处理期间各个回调和最终稳定集合，不能把本地多个回调计为重复按键。

### 车机重新组织会议成员

协议逐路给出多方标志，车机把相关 Connection 加入 Conference，再由 Telecom 向界面分发父子关系。会议卡片数和通话条目数不能直接比较。

HfpClientConnection.inConference 要求对象已经加入、本次通话具有多方标志且未断开。[HfpClientDeviceBlock.updateConferenceableConnections](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientDeviceBlock.java#290) 更新成员，必要时创建 HfpClientConference，移除离开的成员，空会议会断开并销毁。HfpClientConference 的保持、解除保持和分离成员又各有控制路径，需要核对增强呼叫控制 ECC（Enhanced Call Control）能力。

用两条多方记录建立会议，再让其中一项退出多方但继续作为普通通话。检查成员从会议移除、普通卡片可见、旧会议何时销毁，最后验证挂断目标。不能简单把“从会议列表移除”等同于“网络挂断”。

### 把第二路放到另一部手机上

A 与 B 的网关相互独立。B 的 CHLD 无法控制 A。这个 Android 13 版本的 [HeadsetClientService.acceptCall](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java#968) 会先给其他已连接设备的状态机投递 TERMINATE_CALL，再检查目标状态机和连接状态。

考虑 A 正在通话，B 短暂来电，驾驶员接听时 B 恰好断开。即便 acceptCall 最终返回 false，A 的队列中可能已经有终止请求。消息投递、实际选出可终止通话、发出协议命令和 A 真正挂断仍是四件事。验证时按设备分开抓两条控制通道，不能只看 B 的结果。

若产品要求保留 A，必须明确是保留蜂窝会话但声音回手机，还是由 A 自身执行保持，并确认手机能力、隐私提示和失败处理。增加并发连接数本身不能改变这个控制分支。封闭台架应覆盖 B 在按键前断开、按键后断开、两边一起响和 A 已经保持。

## 4.5 声音移走与真正挂断

### 区分结束通话与迁移声音

观察通话索引是否仍在、服务级连接是否可用以及同步音频链路是否释放。三个状态可以分别变化。

同一个 A1 在完整查询中仍为 ACTIVE，只有语音断开，优先检查私密模式、手机音频选择和路由切换。若查询完整且 A1 消失，跟踪 TERMINATED、Connection 的断开原因与销毁、应用 onCallRemoved。若整条蓝牙连接断开，本地只能确认失去管理能力，手机上的网络电话可能继续。用户文案应区分“已结束”和“已断开车机连接”。

### 未接、拒接与断开原因的差异

Android 13 的 [HfpClientConnection.handleCallChanged](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnection.java#129) 根据此前本地状态和断开标记推导原因。它能看到的信息可能比网络端少。

ACTIVE 映射 setActive，HELD 映射 setOnHold，DIALING 与 ALERTING 都映射 setDialing，INCOMING 与 WAITING 都映射 setRinging。进入 TERMINATED 时若此前为来电或等待，这个分支先选 MISSED。其他情况下再看 mLocalDisconnect 区分 LOCAL 和 REMOTE。整条 HFP 断开还可能通过 onHfpDisconnected 走 ERROR。

因此做拒接统计时应另外记录用户操作是否受理、是否发出对应命令及手机实际结果。若只有本地断开原因，报告中保留它的观察范围，避免据此推定驾驶员行为。

---

← [03-HFP与通话状态](03-HFP与通话状态.md) · [系列目录](README.md) · [05-免提语音与蓝牙音乐](05-免提语音与蓝牙音乐.md) →
