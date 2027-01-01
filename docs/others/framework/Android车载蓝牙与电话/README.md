# Android 车载蓝牙全链路

小林打来电话。你在车机上点了「接听」，屏幕开始计时，第一声“喂”却从手机听筒里传出来。要解释这件事，先把一通电话拆成三个可以分别验证的问题。

1. **谁在通话？** 手机接入移动网络，车机怎样知道哪一路来电属于它？从[免提端和音频网关](00-蓝牙全景与无线承载.md#hfp-规定了什么ag-和-hf-各负责什么)读到[通话列表](03-HFP与通话状态.md#三次查询中的两位通话者)。
2. **谁执行了接听？** 按钮在车机上，电话在手机上。沿[控制信令](00-蓝牙全景与无线承载.md#控制和语音分别传送什么)看[接听请求怎样往返两套 Telecom](04-Telecom与通话控制.md#43-一次接听的去程与回程)。
3. **谁能听见谁？** 先确定[上行和下行的参照](00-蓝牙全景与无线承载.md#上行和下行以谁为参照)，再顺着[采集和播放路径](05-免提语音与蓝牙音乐.md#画出上行和下行两条线)找声音停在哪里。

第一次读可以从[第 00 篇](00-蓝牙全景与无线承载.md)顺读。先只看手机 A 和车机。下图把后面几篇的情形也画了进来。手机 B 播歌的例子假设车机支持双手机并发，本项目主蓝牙配置只允许一部手机。独立通信盒负责另一类呼叫，即使没有手机也能工作。

![普通电话和独立紧急语音的资源交接](images/00.svg)

## 从哪里开始读？

- **系统服务开发**从 [开关的接收者](01-系统启动与硬件.md#沿进程边界找到开关的接收者) 读到 [芯片的第一条往返](01-系统启动与硬件.md#读懂控制器复位的一问一答)，再跟着 [首次配对](02-配对与车载回连.md#第一次找设备第二次找已知地址) 和 [点火回连](02-配对与车载回连.md#触发策略与当前用户的优先级) 走完第二天的启动。
- **蓝牙电话开发**先看 [HFP 协商](03-HFP与通话状态.md#先选对免提端和网关端) 和 [三轮查询](03-HFP与通话状态.md#三次查询中的两位通话者)，接着从 [车机来电](04-Telecom与通话控制.md#同一通电话在四处的表示) 走到 [手机真正接听](04-Telecom与通话控制.md#ata-抵达手机之后接通又怎样传回车机)，最后追 [两端的声音](05-免提语音与蓝牙音乐.md#画出上行和下行两条线)。
- **eCall 联调**先画 [整车边界](07-eCall整车链路.md#从通信端点识别呼叫类型)，再分别跟踪 [数据对象 D1](07-eCall整车链路.md#从车辆信号生成最小数据集) 和 [语音会话 E7](07-eCall整车链路.md#逐项确定共享的物理资源)。只用离线回放或获准的隔离台架。
- **车载主副蓝牙开发**从 [板级拓扑](10-车载主副蓝牙.md#101-从接线图辨认主副蓝牙) 读到 [两种服务实现](10-车载主副蓝牙.md#103-一次连接怎样跨过系统服务)，再跟踪 [前后排换位](10-车载主副蓝牙.md#一次换位为什么会连错两次) 和 [电话双向桥接](10-车载主副蓝牙.md#两路-hfp-之间需要一座明确的桥)。
- **拿到故障记录**先看 [采集与对时](09-现场诊断与回归.md#冻结初始状态与复现条件)，然后对照 [六份现场推演](09-现场诊断与回归.md#音乐可播电话入口消失)，用 [回归实验](09-现场诊断与回归.md#运行离线事件回放) 重放边界条件。

正文以 AOSP `android-13.0.0_r1` 为源码样本。点方法名可以跳转到该标签的源文件和行号。协议示例与台架事件均为构造数据。供应商芯片、音频接线和紧急控制器的责任划分需要按车型核实。

## 全书目录

### [00　一通电话如何穿过车机、手机和蓝牙控制器？](00-蓝牙全景与无线承载.md)

[从驾驶员听到的声音倒推](00-蓝牙全景与无线承载.md#01-从驾驶员听到的声音倒推) · [从程序和硬件两侧划分责任](00-蓝牙全景与无线承载.md#02-从程序和硬件两侧划分责任) · [沿接听命令穿过无线链路](00-蓝牙全景与无线承载.md#03-沿接听命令穿过无线链路) · [把链路重新放回整辆车](00-蓝牙全景与无线承载.md#04-把链路重新放回整辆车)

### [01　从 system_server 发布服务到控制器就绪](01-系统启动与硬件.md)

[系统发布与客户端查找](01-系统启动与硬件.md#11-系统发布与客户端查找) · [从绑定回调到控制器往返](01-系统启动与硬件.md#12-从绑定回调到控制器往返) · [沿相反方向看失败与恢复](01-系统启动与硬件.md#13-沿相反方向看失败与恢复)

### [02　一部手机怎样从扫描结果变成点火后的首选设备？](02-配对与车载回连.md)

[第一次相遇时，系统知道了什么](02-配对与车载回连.md#21-第一次相遇时系统知道了什么) · [一次配对请求的 Java 与原生往返](02-配对与车载回连.md#22-一次配对请求的-java-与原生往返) · [第二次上车，换成策略发起连接](02-配对与车载回连.md#23-第二次上车换成策略发起连接) · [车内再加入一个用户或一部手机](02-配对与车载回连.md#24-车内再加入一个用户或一部手机)

### [03　从第一条 AT 命令到手机与车机的两张通话表](03-HFP与通话状态.md)

[打开控制通道，协商字段含义](03-HFP与通话状态.md#31-打开控制通道协商字段含义) · [手机发出变化，车机请求明细](03-HFP与通话状态.md#32-手机发出变化车机请求明细) · [把多行响应提交成一次状态变化](03-HFP与通话状态.md#33-把多行响应提交成一次状态变化) · [外拨与轮询如何改变这张表](03-HFP与通话状态.md#34-外拨与轮询如何改变这张表)

### [04　让一次接听往返两套 Telecom](04-Telecom与通话控制.md)

[来电怎样进入车机 Telecom](04-Telecom与通话控制.md#41-来电怎样进入车机-telecom) · [界面和方向盘怎样选中同一个对象](04-Telecom与通话控制.md#42-界面和方向盘怎样选中同一个对象) · [一次接听的去程与回程](04-Telecom与通话控制.md#43-一次接听的去程与回程) · [把一通电话变成两通](04-Telecom与通话控制.md#44-把一通电话变成两通) · [声音移走与真正挂断](04-Telecom与通话控制.md#45-声音移走与真正挂断)

### [05　从麦克风到扬声器，电话和音乐怎样交接？](05-免提语音与蓝牙音乐.md)

[电话到来之前，一帧音乐在哪里](05-免提语音与蓝牙音乐.md#51-电话到来之前一帧音乐在哪里) · [来电改变了座舱中的播放关系](05-免提语音与蓝牙音乐.md#52-来电改变了座舱中的播放关系) · [从手机选定编码到车内采集和播放](05-免提语音与蓝牙音乐.md#53-从手机选定编码到车内采集和播放) · [让两端轮流说话，找出声音消失的位置](05-免提语音与蓝牙音乐.md#54-让两端轮流说话找出声音消失的位置) · [挂断后重新决定谁可以播放](05-免提语音与蓝牙音乐.md#55-挂断后重新决定谁可以播放)

### [06　一张名片怎样跨过蓝牙、数据库和来电界面？](06-通讯录消息与外设.md)

[从远端电话簿到本地联系人](06-通讯录消息与外设.md#61-从远端电话簿到本地联系人) · [同一套对象交换机制还能传什么](06-通讯录消息与外设.md#62-同一套对象交换机制还能传什么) · [退回字节流，自己划分消息边界](06-通讯录消息与外设.md#63-退回字节流自己划分消息边界) · [当接收者换成网络与输入系统](06-通讯录消息与外设.md#64-当接收者换成网络与输入系统)

### [07　车辆怎样把位置和乘员声音送到接警端？](07-eCall整车链路.md)

[确认谁持有紧急会话](07-eCall整车链路.md#71-确认谁持有紧急会话) · [跟踪 D1 从生成到确认](07-eCall整车链路.md#72-跟踪-d1-从生成到确认) · [跟踪 E7 获得语音与释放资源](07-eCall整车链路.md#73-跟踪-e7-获得语音与释放资源) · [在隔离台架上检验两个方向](07-eCall整车链路.md#74-在隔离台架上检验两个方向)

### [08　从广播中的设备名到 GATT 通知和 LE Audio](08-BLE与低功耗音频.md)

[找到设备并建立可用的连接](08-BLE与低功耗音频.md#81-找到设备并建立可用的连接) · [从属性地址找到电量变化](08-BLE与低功耗音频.md#82-从属性地址找到电量变化) · [让读写跨过长包、超时和升级](08-BLE与低功耗音频.md#83-让读写跨过长包超时和升级) · [从属性控制过渡到等时音频](08-BLE与低功耗音频.md#84-从属性控制过渡到等时音频) · [改变设备之间的关系](08-BLE与低功耗音频.md#85-改变设备之间的关系)

### [09　从一次故障的时间线到可重复的回归实验](09-现场诊断与回归.md)

[建立可以比较的现场记录](09-现场诊断与回归.md#91-建立可以比较的现场记录) · [从第一处不符合预期的交接开始](09-现场诊断与回归.md#92-从第一处不符合预期的交接开始) · [将偶发顺序固定成回归实验](09-现场诊断与回归.md#93-将偶发顺序固定成回归实验)

### [10　车载主副蓝牙，从两块板上的信号到前后排耳机](10-车载主副蓝牙.md)

[从接线图辨认主副蓝牙](10-车载主副蓝牙.md#101-从接线图辨认主副蓝牙) · [字节怎样穿过主机与模块](10-车载主副蓝牙.md#102-字节怎样穿过主机与模块) · [一次连接怎样跨过系统服务](10-车载主副蓝牙.md#103-一次连接怎样跨过系统服务) · [开关与前后排换位的状态机](10-车载主副蓝牙.md#104-开关与前后排换位的状态机) · [从手机的媒体帧追到耳机振膜](10-车载主副蓝牙.md#105-从手机的媒体帧追到耳机振膜) · [电话与投屏怎样交接共享资源](10-车载主副蓝牙.md#106-电话与投屏怎样交接共享资源) · [休眠恢复与可复现的现场诊断](10-车载主副蓝牙.md#107-休眠恢复与可复现的现场诊断)

## 白板蓝字与技术分支

下图按技术职责重绘，连线表示本书的学习关系。浅色笔画不能用于认定具体项目的芯片、组件名称、版本或接口。

```mermaid
flowchart LR
    UI[车机界面与方向盘] --> TEL[Telecom]
    TEL --> HF[HFP Client]
    HF <-->|AT 控制| AG[手机网关]
    HF --> VOICE[同步语音与车载音频]
    AG --> MEDIA[A2DP 与 AVRCP]
    MEDIA --> VOICE
    AG --> DATA[PBAP 与 MAP]
    SYS[系统蓝牙服务] --> HF
    SYS --> CHIP[原生栈与芯片]
    CHIP --> LE[BLE 与 LE Audio]
    BOX[独立 eCall 示例] --> VOICE
```

| 照片区域 | 辨读情况 | 对应内容 |
|---|---|---|
| 左中圈内、下方 | Telecom、HFP 较清楚，框内小字不完整 | [系统与通话对象](04-Telecom与通话控制.md#同一通电话在四处的表示)、[手机端](03-HFP与通话状态.md#手机如何把本机通话映射给车机)、[电话控制](04-Telecom与通话控制.md#只有一路来电时的-ata) |
| 中间连线 | 可辨 AT，旁边笔画可能是 Wi-Fi | [协议逐行解读](03-HFP与通话状态.md#先选对免提端和网关端)、[模块 AT 与手机 AT](00-蓝牙全景与无线承载.md#在供应商平台上找到实际实现)、[投屏共存](06-通讯录消息与外设.md#无线投屏与有线接管) |
| 中上大字与数字 | 疑似平台名及一对多关系，无法确定型号或数量 | [主副蓝牙及平台差异](00-蓝牙全景与无线承载.md#从主副称谓还原物理拓扑)、[主副蓝牙专篇](10-车载主副蓝牙.md)、[回连](02-配对与车载回连.md#触发策略与当前用户的优先级) |
| 右上 | 疑似 A2DP、AV 开头的缩写与 SD，末尾字母不清 | [音乐、AVRCP 与 AVDTP](05-免提语音与蓝牙音乐.md#控制信令和媒体分别走哪条路)、[SDP](00-蓝牙全景与无线承载.md#从设备地址追到串口通道)、[SD 存储](05-免提语音与蓝牙音乐.md#蓝牙usbsd-与收音机的交接) |
| 中下到右下的分叉 | 字形可能涉及音频、按键、设备或应用，无法逐字还原 | [免提音频](05-免提语音与蓝牙音乐.md#画出上行和下行两条线)、[音区与助手](05-免提语音与蓝牙音乐.md#从焦点请求走到指定音区)、[输入设备](06-通讯录消息与外设.md#从输入报告走到媒体命令)、[通讯录与消息](06-通讯录消息与外设.md#从独立授权进入对象交换会话) |
| 底部与左上 | 下部疑似 USB 或 user，左上被裁切，数字及其单位不可确认 | [USB 与多音源](05-免提语音与蓝牙音乐.md#蓝牙usbsd-与收音机的交接)、[多用户](02-配对与车载回连.md#切用户和休眠改变了哪些前提)、[延迟测量](09-现场诊断与回归.md#将接听延迟切成可以测量的区间) |

eCall 是本书独立主线。照片未能确认通信控制器的归属。正文采用独立 T-Box 示例，并说明集成式平台应重新验证的边界。红色笔迹未作为蓝牙需求。

## 按现象定位

| 现场描述 | 先确认 | 再追踪 |
|---|---|---|
| 副蓝牙切回前排却连了后排 | [目标和观测](10-车载主副蓝牙.md#把用户选择和硬件观测分开) | [换位回放](10-车载主副蓝牙.md#把乱序事件变成离线实验) |
| 手机音乐在扬声器有声，耳机无声 | [两段媒体流](10-车载主副蓝牙.md#两次协商之间隔着一段-pcm) | [对照实验](10-车载主副蓝牙.md#重建开篇的无声现场) |
| 蓝牙开关反复回退 | [服务启动集合](01-系统启动与硬件.md#从低功耗阶段进入完整开启状态) | [控制器首条往返](01-系统启动与硬件.md#读懂控制器复位的一问一答) |
| 点火后第二台手机很晚才连 | [回连超时](02-配对与车载回连.md#队首设备不在场的八秒钟) | [业务终态](02-配对与车载回连.md#读懂调度器的完成条件) |
| 已配对却没有电话 | [角色与服务发现](02-配对与车载回连.md#从已绑定记录走到免提入口) | [SLC 后主动断开](03-HFP与通话状态.md#服务级连接后的能力检查) |
| 来电没有界面 | [通话表](03-HFP与通话状态.md#旧表暂存表与一次提交) | [账户、创建连接与界面分发](04-Telecom与通话控制.md#从新来电上报到-oncalladded) |
| 接了 B 却挂掉 A | [跨设备策略](04-Telecom与通话控制.md#把第二路放到另一部手机上) | [竞争时序](09-现场诊断与回归.md#接听-b-失败a-也挂断) |
| 已接通却无声 | [同步链路与编码](05-免提语音与蓝牙音乐.md#从编解码协商算到板上的时钟) | [分方向测量](05-免提语音与蓝牙音乐.md#沿信号消失的位置定位单通和回声) |
| 电话结束后音乐不恢复 | [谁发过 Pause](05-免提语音与蓝牙音乐.md#电话结束后由谁发-play) | [用户是否换源](05-免提语音与蓝牙音乐.md#蓝牙usbsd-与收音机的交接) |
| 5000 个联系人只见 4999 个 | [机主名片、分页](06-通讯录消息与外设.md#手算五千条记录的分页边界) | [已有同步专项笔记](../../../../knowledge-base/01-android/03-系统服务/10-蓝牙/01-蓝牙同步.md) |
| eCall 有语音没数据 | [实际传输制式](07-eCall整车链路.md#传统-ecall-在语音信道上传数据) | [回执归属](07-eCall整车链路.md#按对象编号追踪确认) |
| eCall 有数据却单通 | [资源所有者](07-eCall整车链路.md#从切换请求走到硬件确认) | [上行逐点验证](09-现场诊断与回归.md#紧急会话只有下行) |
| BLE 连接后无通知 | [本地注册和远端配置](08-BLE与低功耗音频.md#同时建立本地和远端订阅) | [ATT 原始字节](08-BLE与低功耗音频.md#用三个-att-包验证一次变化) |

## 源码和标准阅读入口

代码以 AOSP `android-13.0.0_r1` 为观察样本。Android 版本、蓝牙模块版本、目标 SDK、资源覆盖、手机实现和板级路径分别核对。命令输出、设备 A 与 B、事件时间和实验故障均为教学示例。Kotlin 片段注明了调用前提，不构成可安装应用。

- 系统与回连可对照 [BluetoothManagerService](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/service/java/com/android/server/bluetooth/BluetoothManagerService.java)、[AdapterService](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/btservice/AdapterService.java)、[BluetoothDeviceManager](https://android.googlesource.com/platform/packages/services/Car/+/refs/tags/android-13.0.0_r1/service/src/com/android/car/bluetooth/BluetoothDeviceManager.java) 和 [AAOS 蓝牙架构](https://source.android.com/docs/automotive/ivi_connectivity)。
- 双端电话可并排读 [车机状态机](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientStateMachine.java)、[车机服务](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java)、[设备与账户](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientDeviceBlock.java)、[CallsManager](https://android.googlesource.com/platform/packages/services/Telecomm/+/refs/tags/android-13.0.0_r1/src/com/android/server/telecom/CallsManager.java) 和 [手机网关](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/telephony/BluetoothInCallService.java)。
- 协议对照 [HFP 1.8](https://www.bluetooth.com/specifications/specs/hands-free-profile-1-8/)、[AT 原生实现](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/bta/hf_client/bta_hf_client_at.cc)、[L2CAP](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/Core-54/out/en/host/logical-link-control-and-adaptation-protocol-specification.html)、[ATT](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/Core-54/out/en/host/attribute-protocol--att-.html) 和 [LE Audio 规范族](https://www.bluetooth.com/learn-about-bluetooth/feature-enhancements/le-audio/le-audio-specifications/)。
- 应用接口见 [蓝牙权限](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)、[BluetoothAdapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter)、[BluetoothGatt](https://developer.android.com/reference/android/bluetooth/BluetoothGatt)、[后台连接](https://developer.android.com/develop/connectivity/bluetooth/ble/background) 与 [InCallService](https://developer.android.com/reference/android/telecom/InCallService)。
- 车载音频和取证见 [焦点交互](https://source.android.com/docs/automotive/audio/audio-focus)、[AudioControl HAL](https://source.android.com/docs/automotive/audio/audio-control-hal) 与 [蓝牙验证与调试](https://source.android.com/docs/core/connect/bluetooth/verifying_debugging)。
- 欧洲 eCall 的概念与隐私见 [欧盟条例 2015/758 的 2024 年合并文本](https://eur-lex.europa.eu/eli/reg/2015/758/2024-05-09/eng)，传统带内机制见 [3GPP TS 26.267 V18.0.0](https://www.etsi.org/deliver/etsi_ts/126200_126299/126267/18.00.00_60/ts_126267v180000p.pdf)，下一代信令见 [RFC 8147](https://www.rfc-editor.org/rfc/rfc8147.html)。这些资料用于解释机制，量产需核定适用市场及现行法规与标准。所有紧急场景练习限离线回放或批准的隔离台架。
- 延伸阅读见[蓝牙连接与同步](../../../../knowledge-base/01-android/03-系统服务/10-蓝牙/README.md)和[蓝牙音频专题](../../../../knowledge-base/01-android/06-图形与多媒体/06-Audio/04-蓝牙音频.md)。
