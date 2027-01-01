# 03 从第一条 AT 命令到手机与车机的两张通话表

车机已经找到 A 的免提网关服务。此时若直接交给车机一行 `+CIEV: 3,1`，它还不能确定这个 1 是来电还是正在通话。双方先要约定编号的含义，随后再用逐路查询把几项汇总指标还原成可操作的对象。本篇先从车机向手机走，再沿同一个查询返回。

## 3.1 打开控制通道，协商字段含义

### 先选对免提端和网关端

先确定谁拥有这通电话。手机 A 连接移动网络，为外部设备提供通话音频和呼叫控制接口，在免提规范 HFP 中承担音频网关（AG）角色。车机提供远端收音、放音和按键，承担免提端（HF）角色。Android 13 中，网关侧的实现入口是 `HeadsetService`，车机在这条连接上要找的是 [HeadsetClientService](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java#85)。类名里的 Client 说明本地正在使用对端的免提网关服务。

从 Config 的 ProfileConfig 查 HeadsetClientService，再进入 isEnabled。该版本读取 BluetoothProperties.isProfileHfpHfEnabled，值缺失时回退 false。核对目标构建的属性定义及实际值，再看服务是否注册运行。服务启动还会启动 HfpClientConnectionService，并创建名为 HeadsetClient.SM 的 HandlerThread，多台设备的状态机共享这个处理线程。若某台设备的回调长期阻塞，另一台也可能排队。

现在沿着一次经典蓝牙免提连接往下走。日志中可能连续出现几次“已连接”，每次主语都不同。

| 主语 | 刚刚具备的能力 | 还缺什么 |
|---|---|---|
| 经典蓝牙异步逻辑传输（ACL） | 车机和 A 可以交换底层数据 | 要找到承载免提控制的逻辑通道 |
| RFCOMM 串口仿真通道 | 双方有了可以传送 AT 命令的有序字节流 | 还要确认支持的功能、状态指标及上报方式 |
| 服务级连接（Service Level Connection，SLC） | 完成 HFP 规定的初始化，可以交换呼叫控制信令 | 此刻可以没有来电，也可以没有语音 |
| 音频连接（Audio Connection） | 双方建立 SCO 或 eSCO 同步传输，可以承载通话音频 | 车内麦克风、扬声器和实际音频路由仍要单独验证 |

最后一行按需要建立。挂断后手机可以释放音频而保留 SLC，下一通来电就能沿原来的控制通道送来。

### 顺着第一轮 AT 对话往下读

按能力、指标定义、指标当前值、变化通知四步读主干，再按双方声明补入编解码、三方通话和免提端指标。AT 是以 Attention 前缀为基础的命令体系，车机发命令，手机还可主动发送事件。

下面是简化时序。方括号内为占位，省略每个命令对应的最终结果和行结束符，不能按原样发给设备。

```text
HF → AG   AT+BRSF=[HF 功能位]
AG → HF   +BRSF: [AG 功能位]
HF → AG   AT+BAC=1,2                 双方支持编解码协商时
HF → AG   AT+CIND=?
AG → HF   +CIND: ("service",(0,1)),("call",(0,1)),("callsetup",(0-3)),...
HF → AG   AT+CIND?
AG → HF   +CIND: 1,0,0,...
HF → AG   AT+CMER=3,0,0,1
HF → AG   AT+CHLD=?                  双方支持三方通话时
AG → HF   +CHLD: (0,1,2,3)
```

BRSF 两侧位表含义不同，要分别按角色解码。BAC 列的是本端可用编码，并未选定本次声音编码。CIND 的测试形式取得字段名称和取值范围，读取形式按同一顺序给出现值。CMER 打开指标事件报告。CHLD 查询进一步细化呼叫保持能力。若协商了 HF Indicators，还要看 BIND 的声明、查询与启用状态。

在 `system/bta/hf_client/bta_hf_client_at.cc` 检索 [bta_hf_client_send_at_cind](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#1775)、bta_hf_client_send_at_cmer。区分协商阶段和之后的来电号码显示 CLIP、呼叫等待通知 CCWA 等初始化动作。某条可选命令返回 ERROR 的影响取决于当前步骤，不能看到 ERROR 就判整条 SLC 失败。

### 为什么只需要记住上一条命令

双方刚刚接通的是一个有序字节流。`OK` 里没有请求序号。允许多个没有区分标识的命令任意并发，接收者就无法确定这个 OK 完成了哪一步。[bta_hf_client_slc_seq](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_main.cc#793) 将上一条命令记在当前设备控制块的 at_cb.current_cmd 里。收到成功结果时，[handle_ok](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#242) 停止响应计时器，在服务尚未建立的阶段把控制权还给协商状态机。

```text
current_cmd = NONE      发 BRSF
收到 BRSF 的 OK         两端均声明 codec 功能 → 发 BAC
                         否则直接查询 CIND 定义
收到 BAC 的 OK          回到同一个 CIND 定义查询
收到 CIND 定义          读当前值，再启用变化报告
```

把手机 B 换成不支持编码协商的对照设备，少一条 BAC 是正常分支。再让同一台模拟网关在协商阶段对必经命令返回 ERROR。[错误处理入口](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#280) 此时会把错误交给 SLC 序列，后者发出关闭事件。如果错误发生在服务已经建立之后，则进入按当前命令分类的逻辑。把同一个 ERROR 放在时间轴的不同位置，会得到断链和单次操作失败两种完全不同的后果。

### 把指标编号还原成手机状态

读 `+CIEV: 3,1` 时，先把逗号两边分别念成“第几个指标”和“这个指标的新值”。按上面的 `+CIND` 定义，第 3 项是 `callsetup`，值 1 表示有呼入正在建立。若看到的是 `+CIEV: 2,1`，第 2 项 `call` 的值 1 表示至少有一路活动或保持的电话。两条消息里都没有“第 3 路电话”这个意思。

再看 `+CLCC: 1,1,4,0,0`。这里第一个 1 才是手机为一路电话分配的索引，第二个 1 表示呼入，4 表示来电。`+CIEV` 是汇总指标的变化通知，`+CLCC` 是一次列表查询中的一行。想知道刚才哪一路电话变了，必须把查询结果和旧表对照。

假设手机 A 的前三项依次为 service、call、callsetup，手机 B 的前三项为 service、callsetup、call。`+CIEV: 3,1` 在 A 表示有呼入建立过程，在 B 表示存在通话。原生解析代码用 [indicator_lookup](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#357) 将位置映射到已知指标，再检查取值范围。抓包从半途开始且没有初始表时，应补采建链过程。

| 指标 | 关键取值 | 无法单独推出 |
|---|---|---|
| call | 0 无，1 有活动或保持通话 | 哪一路在说话 |
| callsetup | 0 无建立过程，1 呼入，2 正拨号，3 对端振铃 | 现有通话是否结束 |
| callheld | 0 无保持，1 保持与活动并存，2 仅保持 | 被保持者的号码 |
| service、signal、roam、battchg | 手机网络可用性、信号、漫游、电量等级 | 蓝牙接收信号或车机电量 |

最容易误判的是 callsetup 从 1 回到 0。它既可能是对方放弃，也可能是本端接听成功。要同时查看 call 及后续逐路查询。只观察 callsetup 的页面会在接通瞬间关闭。

### 服务级连接后的能力检查

Android 13 这个实现还检查对端是否支持增强呼叫状态 ECS（Enhanced Call Status）。连接中的状态机若发现缺少 PEER_FEAT_ECS，会调用原生 disconnect。

从 HeadsetClientStateMachine 的 [CONNECTION_STATE_SLC_CONNECTED](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#1158) 分支看 mPeerFeatures 与 mChldFeatures，再查 `system/btif/src/btif_hf_client.cc` 的 query_current_calls。后者会检查控制块、服务级连接和 ECS，满足条件才发查询。两处合起来解释了为何上层依赖这一能力。

做对照时保存手机的 BRSF 原值、解析后的位、断开调用发起侧和 HCI 断开事件。若手机声明支持而 Java 收到的位缺失，检查角色位表与中间转换。若 Java 已进入正常 Connected，改查稍后发生的超时或策略。这个判断仅适用于对应实现。

## 3.2 手机发出变化，车机请求明细

### 连接由手机先发起时，谁创建状态机

第 02 篇中的主动连接从车机 connect 开始。但如果 A 在车机刚上电时主动连回来，本地未必已经执行了那次 connect。查看 [messageFromNative](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java#1197)，原生 StackEvent 必须带有 device，服务再按 device 查找状态机。第二个参数来自 isConnectionEvent，只有连接状态变化里的 CONNECTING 或 CONNECTED 允许沿这条入口创建状态机。

这个限制同时处理两件事。它让主动连入的设备有机会建立上下文，也防止一条旧音量通知或迟到的通话记录凭空创建一台新设备。若确实找不到状态机，当前代码会抛出 IllegalStateException。现场若看到这个异常，应先比对设备代次、服务清理时间和原生事件类型，不能一概当成手机能力不兼容。

### 手机如何把本机通话映射给车机

在手机承担 AG 的架构中，BluetoothInCallService 从手机 Telecom 获取通话，再通过 BluetoothHeadset 及网关侧服务更新免提端。车机侧则把收到的远端状态重新提供给车机自己的 Telecom。

```mermaid
flowchart TB
    subgraph AG[Android 手机]
        N[移动网络通话提供者] --> T[手机 Telecom]
        T --> I[BluetoothInCallService]
        I --> G[HeadsetService 与网关协议栈]
    end
    subgraph HF[Android 车机]
        C[HeadsetClientService 与免提协议栈] --> D[HfpClientConnectionService]
        D --> S[车机 Telecom]
        S --> U[车机 InCallService]
    end
    G -->|指标变化和通话列表| C
    C -->|查询与控制| G
```

手机端从 `android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java` 开始。[onCallAdded](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#536) 将框架 Call 包装为 BluetoothCall，结合状态变化更新面向耳机或车机的状态。查 updateHeadsetWithCallState 和 BluetoothHeadset.phoneStateChanged，观察活动数、保持数、建立状态及允许展示的号码信息。协议层接下来生成状态指示。

因此两边都出现 Telecom 日志完全合理。手机正在显示原始网络通话，车机显示的是通过免提关系建立的本地表示。设备间不能用同一个系统 Call ID 对齐，应按网络测试事件、设备、方向、协议索引和时间关联。其他手机平台只能按对外协议和其可用诊断接口验证。

先停在手机的 [updateHeadsetWithCallState](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#874)。这里分别取活动、振铃、保持对象。活动项转成 0 或 1，保持项计算数量。来电地址也要满足对象存在、号码句柄可用且没有请求静默振铃等条件才会被提取。这样做压缩了网络呼叫对象的全部细节，好处是一个状态变化只需很少的数据就能通知车机。代价是两个不同的通话集合可能压缩出相同的摘要。

举例说，A 的第 1 路活动、第 2 路保持，与第 2 路活动、第 1 路保持，活动数量和保持数量都相同。即使知道两路确实交换了，也还要知道哪一路现在可以挂断。车机接下来发出的 CLCC 正是为了重新获得逐路身份。

### 沿一次查询跨过 Java 和原生栈

从 [HeadsetClientStateMachine.queryCallsStart](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#384) 开始读。把方法缩到与数据流有关的两行，第一行交给原生栈，第二行在 Java 侧留下这次动作的记录。

```java
mNativeInterface.queryCurrentCalls(mCurrentDevice);
addQueuedAction(QUERY_CURRENT_CALLS, 0);
```

这个版本的 queryCallsStart 没有根据原生调用返回值决定是否入队。若出现“请求已排队，线上没有命令”，同时核对原生拒绝和后续动作配对。仅凭这一行代码不能断言已经发生队列错位。

把这条链再放大到参数传递。[queryCurrentCalls](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/NativeInterface.java#206) 将 BluetoothDevice 转成地址数组。[JNI 注册表](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/jni/com_android_bluetooth_hfpclient.cpp#903) 中 `([B)Z` 的左括号和右括号围住入参，`[B` 是 byte 数组，Z 是布尔返回。跳到 [queryCurrentCallsNative](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/jni/com_android_bluetooth_hfpclient.cpp#749)，地址被交给接口表的 query_current_calls，函数做完资源释放就能返回。返回类型根本装不下任何一行通话记录。

接下来由 [原生接口实现](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/btif/src/btif_hf_client.cc#613) 按地址寻找控制块，再以控制块中的 handle 发 BTA 请求。

### 一条命令怎样跨过队列并回到原设备

继续进入 [BTA_HfClientSendAT](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_api.cc#173)。这里把请求展开为一块独立的事件数据。hdr.event 选择发送 AT 的处理动作，uint8_val 说明具体是哪种命令，hdr.layer_specific 带上内部控制块句柄。可能附带的字符串会被复制到事件里。调用者返回以后，接收者无需继续借用调用者栈上的临时字符串。

到 [CLCC 分派分支](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#2266)，枚举才变成具体的组包动作。真正组装命令的 [bta_hf_client_send_at_clcc](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#1925) 在命令末尾加上回车。若把它看成十六进制字节，完整请求如下。

```text
41 54 2B 43 4C 43 43 0D
 A  T  +  C  L  C  C CR
```

对端回答时，[端口事件注册](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_rfc.cc#163) 指定了收到字节时的入口，[读取循环](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_act.cc#405) 使用 conn_handle 反复取数据，把缓冲和实际长度交给解析器。一次 read 可能停在号码中间，也可能同时读到第二条记录和最终 OK。[条目回调](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#716) 重新附上设备地址，上层于是可以回到 A 的状态机。去程用内部句柄找连接，回程用远端身份做分发，这就是同一笔查询在两层日志里长得不同的原因。

### 列表末尾消失的索引 0

把调试器换到手机端，最后一次 clccResponse 的索引竟然是 0。这个 0 是 Android 实现内部的列表结束标记。它告诉下层已经枚举完通话，不能当成新的电话条目。

HeadsetSystemInterface.listCurrentCalls 调用 [BluetoothInCallService.listCurrentCalls](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#442)。服务若还未完成 onCreate，可以返回 false。正常分支调用 sendListOfCalls，按条件对各路执行 sendClccForCall，然后 [sendClccEndMarker](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java#638) 使用索引 0 调用 clccResponse。线上应核对实际条目和最终结果，车机再以查询轮次提交。

手机端查询日志还可能根据 mHeadsetUpdatedRecently 抑制重复输出。日志里缺少一行 listcurrentCalls 不能直接证明没有查询。用手机 HCI 收到的命令、响应和车机接收记录对齐。

## 3.3 把多行响应提交成一次状态变化

### 三次查询中的两位通话者

![从来电指示到一张会变化的通话表](images/07.svg)

RING 提醒有振铃，CLIP 可补充来电号码，CLCC（List Current Calls）给出查询时各路通话的条目。维护通话列表要处理号码缺失、重复通知和一次返回多行。

下面给出三轮教学响应，号码字段省略。每一轮都由车机先发 `AT+CLCC`。

```text
第 1 轮
+CLCC: 1,1,4,0,0
OK

第 2 轮
+CLCC: 1,1,0,0,0
+CLCC: 2,1,5,0,0
OK

第 3 轮
+CLCC: 1,1,1,0,0
+CLCC: 2,1,0,0,0
OK
```

五列依次为索引、方向、状态、模式、是否多方。方向 0 呼出、1 呼入。语音模式为 0，末位 1 才表示多方成员。状态 0 活动、1 保持、2 拨号、3 对端振铃、4 来电、5 等待。第一轮是 1 号来电。为便于跟踪，记车机为这个对象保留的 UUID 为 U7。第二轮 1 号已经接通，同时 2 号等待。第三轮 1 号被保持，2 号活动。第三轮仍有两行，不能因听到另一人讲话便删掉 1 号。

### 旧表、暂存表与一次提交

以第一行 `1,1,4,0,0` 为例。[BTIF 的 CLCC 事件](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/btif/src/btif_hf_client.cc#948) 把解析后的条目交给 [current_calls_cb](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/jni/com_android_bluetooth_hfpclient.cpp#281)。这个回调把设备地址、号码和若干整型参数送回 Java。原始行里的语音模式列没有原样占用 Java 事件的一个整型位置。若按协议列号直接读 mparty，就会把多方通话看错。

| 线上字段 | [onCurrentCalls](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/NativeInterface.java#560) 中的去向 | 交给状态机时的含义 |
|---|---|---|
| 第 1 列 1 | valueInt | 当前设备上的索引 1 |
| 第 2 列 1 | valueInt2 | 呼入，转换为 outgoing 等于 false |
| 第 3 列 4 | valueInt3 | INCOMING |
| 第 5 列 0 | valueInt4 | 非多方 |
| 连接对应的地址 | device | 选择 A 的状态机 |

在 [EVENT_TYPE_CURRENT_CALLS](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#1522) 看一次重新排序。queryCallsUpdate 的第二个参数拿 valueInt3，方向被放在最后。若把第二轮的第一行也按上表展开，只有状态从 4 变为 0。车机因此有理由沿用原来那张来电卡片，更新为正在通话。

先把第三轮的响应顺序倒过来，让手机先报 2 号活动，稍后再报 1 号保持。如果第一行抵达时就用它覆盖界面，1 号会消失一次又重新出现。为避免这次闪烁，服务需要一个存放半成品的位置。

在 HeadsetClientStateMachine 中，call、callsetup、callheld、CLIP、呼叫等待等事件触发 QUERY_CURRENT_CALLS。queryCallsUpdate 将逐条结果存入 mCallsUpdate。[queryCallsDone](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#392) 比较旧表 mCalls 和本轮暂存表。

再往前走一轮。1 号已经结束，2 号仍在讲话，3 号新来电正在等待。把两轮的索引分别写在纸上，就能得到代码里三组集合的含义。

```text
旧表 O = {1:保持, 2:活动}
新表 N = {2:活动, 3:等待}
O - N = {1}    发终止并移除
N - O = {3}    新建并通知
O ∩ N = {2}    比较属性，必要时通知
```

保留项会比较号码、状态和多方标志，沿用原对象的通用唯一标识 UUID（Universally Unique Identifier）。因此晚到的号码可以刷新同一张卡片。索引只在对应手机和通话生命周期内有意义。A 的 1 和 B 的 1 必须分开，A 挂断后再次使用 1 也不能沿用旧卡片。

### 错误结果在什么条件下会触发误删除

只有可信、完整的空查询才能支持“此刻没有通话”。错误响应和超时留下的是未知状态。分析现有代码时要先检查它能否区分这三种输入。

在 Android 13 的 HeadsetClientStateMachine.Connected 分支，[EVENT_TYPE_CMD_RESULT](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#1540) 取出 mQueuedActions 队首，若动作为 QUERY_CURRENT_CALLS 就调用 queryCallsDone，这一分支没有再次判断 AT_OK。若错误结果到达此处且暂存表为空，就有将旧项当成消失项的风险。复现时必须核对原生层是否上报了该错误、队首是否真是查询、暂存表是否为空、是否有断链并发发生。

改造方案可以把每轮分为收集中、已完整、失败、已失效。失败时保留最近一次可信快照并标注失效时间，限制重查频率。超时后若底层结果没有请求号，不能只给 Java 对象添加序号就认为能区分迟到响应。还要串行化请求，等待旧事务明确结束或重建已失步的会话。设备断开时单独清理本地投影。

### 两个队列相互对应的条件

这里有两个需要对齐的队列。Java 侧 mQueuedActions 记录上层在等哪种动作的结果，原生侧保存真正正在传输的 AT 命令。它们并不要求每一条内部初始化命令都出现在 Java 队列里。[协商后的初始化](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_main.cc#775) 最后会发送 CLIP，[原生结果处理](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#260) 用 send_at_reply 控制从何时开始向上交付相关结果。

在已完成初始化、send_at_reply 为真且 current_cmd 为 CLCC 的条件下，[错误分派](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc#292) 的普通分支可以上报失败结果，随后清掉当前命令并尝试下一条。这就补上了“为什么错误也可能触发 Java 的查询收尾”中间的一步。要验证一次误删除，至少要连上四个观测点。

```text
当前原生命令 CLCC → 失败结果上报 → Java 队首 QUERY_CURRENT_CALLS
                   → 本轮没有条目 → 旧表中的 U7 被判为消失
```

把其中任何一项拿掉都会改变结论。若只是日志过滤掉了 CLCC 行，就无法确认暂存表为空。若原生根本没有接收请求，接下来要查的是动作与结果错配。作为回归对照，给同一张非空旧表各输入一次 ERROR 和一次确实没有条目的 OK，前者保留不确定性，后者才有充分理由移除对象。

## 3.4 外拨与轮询如何改变这张表

### 外拨时先给对象一个临时位置

把发起方换成车机。驾驶员点下拨号时，屏幕需要立刻显示正在呼出，此刻远端还没有分配索引。Android 先建立本地外拨对象，用临时索引 -1 表示尚未关联的通话，再在查询结果里寻找新索引。页面应依赖稳定的通话对象身份。

从 DIAL_NUMBER 附近找 [HF_ORIGINATED_CALL_ID](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java#446)。假设拨号前已有 1 号保持，拨出后手机返回 1 和 4，新增加的是 4。queryCallsDone 将临时对象从 -1 移到 4，按保留项更新。这样 Telecom 可以继续使用原来的外拨 Connection。

源码从新增集合中取首个元素。若同轮同时出现等待来电和外拨，集合遍历顺序不能证明业务归属。测试应构造两种返回顺序，核对方向、原 UUID 和后续挂断目标。未出现新增项时，这个版本在查询收尾处比较 elapsedRealtime 与创建时间，超过 10 秒会走终止和清理分支。它依赖代码执行到该处，不能理解成第 10 秒必然触发的独立定时器。

### 一轮结束后谁发起下一轮

除指标触发外，实现还可能在通话期间轮询。先核对资源配置与当前通话状态，再把每次查询归到触发原因。

查看 `hfp_clcc_poll_during_call` 和 `hfp_clcc_poll_interval_during_call`。前者启用时，有通话可按后者安排下一次查询。未启用时，该分支对持续的 INCOMING 仍可安排延时查询。将触发、入队、实际发送、最终响应分别计数。若触发很多但发送不多，重点看消息合并或原生排队。若连续发送而响应越来越慢，检查重复调度、设备响应时间及串行命令阻塞。不要仅为减少日志删掉维持状态一致性的轮询。

**本项目把通话期间的 CLCC 轮询默认打开了，周期是 2 秒。** 在 `yadi_android` 的资源默认值里可以直接查到：`packages/modules/Bluetooth/android/app/res/values/config.xml:106` 写 `<bool name="hfp_clcc_poll_during_call">true</bool>`，`:109` 写 `<integer name="hfp_clcc_poll_interval_during_call">2000</integer>`（对应 `HeadsetClientStateMachine` 里读取资源并安排下一次查询的分支，如 `yadi_android` 中 `HeadsetClientStateMachine.java:634-637` 和 `:1581-1584`；若目标车型另有 RRO 资源覆盖，以覆盖值为准）。这一点在抓包里极其重要：**一通正常通话期间，即使没有发生通话状态变化，`btsnoop` 里也会稳定出现约每 2 秒一次 `AT+CLCC`。** 新手很容易把这段周期性轮询误判成“来电/挂断指令异常重试”或“状态机死循环重查”。区分正常轮询与异常重查看两条特征：正常轮询每次都能等到 `OK` 结束、请求与 `OK` 严格交替；异常重查则常伴随大量连续 `OK`/ERROR 不匹配、队首动作错乱或 CLCC 间隔忽短忽长。

顺带提醒本地调试行号与 `r1` 的差异。在 `yadi_android` 本地源码下断点时，`HeadsetClientStateMachine.queryCallsStart` 位于 `:397`（调用 `mNativeInterface.queryCurrentCalls(mCurrentDevice)` 在 `:400`），`queryCallsDone` 位于 `:405`，`queryCallsUpdate` 位于 `:651`，`OUTGOING_TIMEOUT_MILLI`（10 秒）定义在 `:141`、判断在 `:571`。原生侧 `bta_hf_client_slc_seq` 位于 `system/bta/hf_client/bta_hf_client_main.cc:804`（`r1` 标签内函数头在 793 行）。但也要记得第 01 篇讲的构建事实：最终跑在车上的 native 栈来自预置 `Bluetooth/libs/libbluetooth.so`，用本地 `.cc` 行号去对线上 so 反汇编行表前，先确认两者同源。

---

← [02-配对与车载回连](02-配对与车载回连.md) · [系列目录](README.md) · [04-Telecom与通话控制](04-Telecom与通话控制.md) →
