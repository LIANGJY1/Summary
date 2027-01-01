# 07 车辆怎样把位置和乘员声音送到接警端？

把手机留在车外。在隔离台架上，模拟接警员说“请报告你的位置”，车内能清楚听见。乘员回答后，接警员却听不见。与此同时，屏幕显示“数据已发送”。这三个现象可以同时成立吗？

先把一次车辆紧急呼叫拆开。**呼叫信令**负责建立、修改和结束会话。**车辆数据**描述事件、车辆和位置等信息。**语音媒体**承载乘员与接警员的对话。三者有各自的结果，即使部分过程共用同一条传输通道，也要分别验证。

本篇用 E7 标记一次模拟紧急会话，用 D1 标记第一次生成的数据，D2 标记后续更新。这些都是教学代号。沿 E7 查通话是否建立、麦克风和扬声器归谁使用。沿 D1 查哪一份数据送到了哪个接收方、对方确认了什么。全篇测试只在隔离环境和模拟端点之间进行。

### 车辆数据走哪条路？

**最小数据集（Minimum Set of Data，MSD）**描述紧急事件所需的一组数据。数据包含哪些字段、如何编码，与编码后的字节如何到达接收方，是两个层次的问题。欧洲 eCall 的 EN 15722 规定 MSD 的内容和表示。下表前两行是标准传输方案，第三行是本项目应用代码中可见的路径。

| 场景 | 车辆数据如何传送 | 怎样理解“收到” |
|---|---|---|
| 传统 eCall | 按 [3GPP TS 26.267](https://www.etsi.org/deliver/etsi_ts/126200_126299/126267/18.00.00_60/ts_126267v180000p.pdf) 将数据调制成信号，通过语音通道传送 | 查看接警端解调、校验及相应反馈，区分传数据和可讲话的阶段 |
| 下一代 eCall | 按 [RFC 8147](https://www.rfc-editor.org/rfc/rfc8147.html) 在会话初始协议（SIP）消息中携带 MSD 数据体 | 核对确认对象引用的数据及处理结果 |
| 本项目应用 | 预置 `Ecall.apk` 经 `TelephonyDialHelper` 和 Telecom 选定电话账户发起蜂窝语音呼叫，另将自定义的 128 字节数据包经 HTTP 上报云平台 | 依据平台接口约定核对业务回执。平台收包与接警员听见乘员分开取证 |

这里有两个容易混淆的“带内”。第 05 篇的带内铃声是把铃声放进免提音频路径。传统 eCall 的带内调制解调是把车辆数据转换成能经语音通道传输的信号。两者共用的概念是借用已有音频路径，接收端要做的处理却不同。

本项目 `tbox_ecall.h` 声明了 `makeEcallSetup` 等接口。头文件能证明接口被声明，不能单独证明目标固件实现了哪些功能或本次呼叫实际调用了它们。下文将应用代码、标准时序和台架预期分开讨论。

## 7.1 确认谁持有紧急会话

### 从通信端点识别呼叫类型

先问谁接收触发、谁建立蜂窝会话、谁生成车辆数据、谁接收数据、谁负责双向语音。只有这五项明确，才知道 Android 是通话提供者、控制端还是显示端。

本篇以欧洲基于 112 的 eCall（车载紧急呼叫）为参照。车载系统 IVS（In-Vehicle System）可由车辆传感器自动触发或由人手动触发，向公共安全应答点 PSAP（Public Safety Answering Point）送达最小数据集 MSD（Minimum Set of Data）并建立音频通道。依据为[欧盟条例 2015/758 第 3 条](https://eur-lex.europa.eu/eli/reg/2015/758/2024-05-09/eng)。其他市场、第三方服务和厂商救援热线需要另查适用要求。

表中前三行按负责通信的设备来区分，最后一行关注由谁接收救援请求。两种分类可以重叠，例如厂商救援服务也可以通过独立通信盒联系呼叫中心。

| 场景 | 主要通信端点 | 从哪里确认 |
|---|---|---|
| 车机借手机拨打电话 | 手机移动网络 | HFP 账户、手机呼叫状态 |
| 车机本地蜂窝紧急拨号 | 本地通信栈或厂商服务 | 实际账户、调制解调器和网络记录 |
| 独立通信盒执行 eCall | 车辆 IVS 中的通信单元 | 会话、车辆数据、接警端回执、语音 |
| 厂商救援服务 | 厂商定义的平台或呼叫中心 | 服务合同、数据协议和转接设计 |

Android 13 的 [HfpClientConnectionService.createAccount](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/hfpclient/connserv/HfpClientConnectionService.java#357) 会按 `hfp_client_connection_service_support_emergency_call` 决定是否添加 CAPABILITY_PLACE_EMERGENCY_CALLS。它描述账户能力。由这个标志无法推出存在碰撞信号、MSD 编码器、接警中心数据回执或整车认证。

### 沿独立通信盒画出整车链路

车载通信盒 T-Box（Telematics Box）在这个示例中掌握呼叫会话。车机需要能恢复的会话快照、状态变化原因和音频资源需求。具体接口由整车设计决定。

```mermaid
flowchart TB
    K[手动按钮] --> V[车辆触发与判定]
    C[碰撞信号] --> V
    V --> T[IVS 会话控制器]
    G[定位与车辆数据] --> T
    T --> M[蜂窝通信模块]
    M <-->|语音与数据| P[模拟接警端]
    T <-->|状态与控制回执| S[车机厂商服务]
    S --> H[车机提示与交互]
    S <-->|焦点与资源协调| A[音频控制器]
    T <-->|独立或共享语音通道| A
    A <--> D[麦克风与扬声器]
```

先用电气图确认按钮、备用供电和语音线束，再用接口定义核对触发是否经车辆总线、车辆 HAL 或专用进程。车机可能仅订阅结果。不要在没有接口证据时虚构标准 VHAL（Vehicle Hardware Abstraction Layer）属性或默认存在名为 ECallService 的 Android 系统服务。

如果集成式平台由车机主处理器承担部分控制，沿实际服务、通信模块和看门狗重新划分边界。用三个问题复核架构。蓝牙关闭后谁还可拨出？Android 重启时谁保留会话？主音频路径不可用时谁检测并报告故障？回答必须落到具体硬件和软件责任人。

### 本车真实的进程拓扑与组件边界

把上面的通用 mermaid 图替换成本项目的实际进程和组件，链路会具体得多。以下全部来自 `yadi_android` 的构建脚本、`init rc`、VINTF 清单、`inc/` 头文件，以及预置 `Ecall.apk` 的 Manifest 与字节码静态核验（非实机抓包推断）。

**第一层：蜂窝与 T-Box 原生进程组（Unisoc T-Box 协议栈部署在座舱系统侧）。** 在 `adayo/middleware/native/tbox/` 中，原生可执行文件、库和配置通过 `Android.mk` 拷入设备 `/vendor/tbox/` 目录（`inc/` 头文件也会拷进 `/vendor/tbox/inc/`），并通过以下机制启动：

- `config/tboxap.rc` 在 `post-fs-data` 阶段创建 `/data/vendor/tbox`（含 `tmp/`、`ipc/`），权限 `0770 system system` 并递归恢复 SELinux 标签。
- 启动顺序有严格依赖：先起 `vendor.log_daemon`（执行 `/vendor/tbox/bin/log_daemon`，读 `log.conf`）；`tboxd`（执行 `/vendor/tbox/bin/tboxd /vendor/tbox/config/proc_config_tbox.json`）和 `tboxservice_ap`（执行 `/vendor/tbox/bin/tboxservice_ap`）在 rc 里都标了 **`disabled`**，靠触发器 **`on property:init.svc.vendor.log_daemon=running`** 在日志守护进程进入 running 后才启动。
- `tboxd` 是子进程守护器。`config/proc_config_tbox.json` 规定：`check_interval = 3`（每 3 秒巡检一次），监管两个子进程 **`tboxmids_ap`**（`/vendor/tbox/bin/tboxmids_ap`，中间件）与 **`tbox_ap`**（`/vendor/tbox/bin/tbox_ap`），两者均 `auto_restart: 1`、`max_restarts: 5`（异常退出自动拉起、上限 5 次）。所以看到 `tbox_ap` 崩了又被拉起来，先看是不是 `tboxd` 的监督重启，且注意重启计数到 5 次后守护行为的变化。
- 对外接口是 **AIDL HAL**：`config/manifest_tbox.xml` 声明 `vendor.hardware.tbox` 版本 `1`、接口 `ITboxService`、实例名 `default`（即 `vendor.hardware.tbox.ITboxService/default`），并安装到 `/vendor/etc/vintf/manifest/`。`compatibility_matrix_tbox.xml` 在框架兼容矩阵里把该 HAL 标为 `optional="true"`。此外还有特权预置应用 **`TboxGatewayProxy.apk`**（包名 `com.adayo.tbox.gateway`，服务 `.TboxGatewayService` 暴露 action `com.adayo.tbox.gateway.ITboxGatewayService`，访问权限 `com.adayo.permission.ACCESS_TBOX_GATEWAY`），装在 `system_ext` 特权分区（见 `tbox/Android.mk:55-68` 段）。

**第二层：Android 应用侧的 eCall 主体 `Ecall.apk`。** 它由 `adayo/application/ECALL/Android.mk` 以模块名 `Ecall` 预置进产品（`adayo_packages.mk:46`），包名 **`com.adayo.app.ecall`**，`minSdkVersion 31`、`targetSdkVersion 34`（编译基线为 Android 14 SDK 34 的预编译包，运行在 Android 13 车机镜像上）。Manifest 里的组件清单直接说明了它的职责分工：

| 组件 | 类型 | 关键 Manifest 声明与职责证据 |
|---|---|---|
| `EcallMonitorService` | `service` | 常驻监控服务（内部持有 `EcallFlowManager`、`EcallReportService`、`EcallMcuFrameParser`、位置与状态广播器） |
| `dial.EcallInCallService` | `service` | 同时带 intent action `android.telecom.InCallService` 和 meta-data **`android.telecom.IN_CALL_SERVICE_UI`**，即 eCall 专用的通话中界面服务 |
| `EcallTriggerReceiver` | `receiver` | 监听 action **`com.adayo.app.ecall.action.TRIGGER`**（外部 SOS 触发入口） |
| `EcallBootReceiver` | `receiver` | 监听 **5 种启动相关广播**：`BOOT_COMPLETED`、**`LOCKED_BOOT_COMPLETED`（Direct Boot 解锁前）**、`MY_PACKAGE_REPLACED`、**`USER_PRESENT`** 和 **`QUICKBOOT_POWERON`（快速开机）**——普通桌面解锁前、异常断电后快启都要能把 eCall 监控拉起 |
| `dial.IncomingCallActionReceiver` | `receiver` | 处理来电/回呼操作 action（`com.adayo.app.ecall.action.ANSWER_CALLBACK`、`DECLINE_CALLBACK`、`CANCEL_OUTBOUND` 等） |

权限列表也透露出它不只是个 UI：它有 `CONTROL_INCALL_EXPERIENCE`、`FOREGROUND_SERVICE_PHONE_CALL`、`MODIFY_PHONE_STATE`、`MODIFY_AUDIO_ROUTING`、`READ_PRECISE_PHONE_STATE`（用于监听精确通话状态 `TelephonyCallback`，比粗粒度 `CALL_STATE_OFFHOOK` 更能区分振铃与远端接听）、`USE_FULL_SCREEN_INTENT`、`SYSTEM_ALERT_WINDOW` 和 `CAR_VENDOR_EXTENSION`。

**第三层：模组 C 头文件给出的底层 eCall 能力（与上层 Java 主链区分）。** `adayo/middleware/native/tbox/inc/` 下的 Unisoc 头文件（`SPDX-FileCopyrightText: Unisoc`，保护宏名前缀 `MYRILD_`）揭示了蜂窝侧支持的原生协议能力：

- `tbox_voice.h`：`emergencyDial(int32_t phoneId, char number[16], Tbox_Category categories, int32_t clir)` 与普通 `Dial(...)`、`callAnswer`、`callHangup`、`callHangupAll`。其中 `Tbox_Category` 枚举的位定义直接对应 3GPP TS 22.101/24.008 紧急业务类别：`CATEGORY_POLICE = 1<<0`、救护车 `1<<1`、消防 `1<<2` 等，以及 **`CATEGORY_MIEC = 1<<5`（Manually Initiated eCall，手动 eCall）** 和 **`CATEGORY_AIEC = 1<<6`（Automatically Initiated eCall，自动 eCall）**；`Tbox_Call.numberType` 注释指向 TS 24.008，`clir` 参数注释指向 TS 27.007 `+CLIR`。`phoneId` 为 `0`（sim1）或 `1`（sim2），支持双卡槽寻址；普通通话状态 `Tbox_CallState` 取 `TBOX_CALL_ACTIVE=0` 到 `TBOX_CALL_STOP=6`。
- `tbox_ecall.h`：`ECALL_MSD_MAX_LEN = 140*2 = 280` 字节缓冲；`Tbox_EcallType` 四种类型——**`ECALL_TYPE_TEST=0`（测试呼叫）、`ECALL_TYPE_RECFG=1`（重配置呼叫）、`ECALL_TYPE_MANU=2`（手动）、`ECALL_TYPE_AUTO=3`（自动）**，正是 3GPP/EN 标准分类；`Tbox_IvsSendMode` 支持 `ECALL_IVS_PULL_MODE=0`（PSAP 拉取模式）和 `ECALL_IVS_PUSH_MODE=1`（IVS 推送模式）；`Tbox_EcallSpec` 支持 **`ECALL_PAN_EUROPE=0`（欧洲泛欧）** 和 **`ECALL_ERA_GLONASS=1`（俄系 ERA-GLONASS）** 双规范；接口含 `makeEcallSetup(phoneId, param)`（入参 `Tbox_EcallParam` 直接带 `{ecallType, format, msdLen, msd}`）、`updateMsd`、`setIvsSendMode`、`setEcallTimers`、`setEcallCCFTVal`、`setMsdUpdateSwitch`；事件回调 `Tbox_EcallEventType` 有 12 个值（含 `ECALL_EVENT_MSD_UPDATE_REQ`、`MSD_SEND_RESULT`、`SETUP_RETRY_SUCESS`（头文件原拼写如此）、`CCFT_TIMEOUT`、`T9_TIMEOUT`、`AUDIO_STATE_CHANGED` 等）——**CCFT 与 T9 定时器正是 3GPP 带内 eCall 建立与确认阶段的协议定时器**。错误码枚举在 `tbox_common.h`（类型名拼写为 `TBOX_RETURE`），除了通用的 `ERROR_SIM_ABSENT=13`、`ERROR_MODEM_NOT_ALIVE=15`，还有 eCall 专用的 `ERROR_ECALL_RETRY_PROCESSING=19`、`ERROR_ECALL_RETRY_FAIL=20`、`ERROR_ECALL_ALREADY_EXIST=21`、`ERROR_ECALL_FUNC_DISABLED=22`。

读到这里你会看到一条清晰的分工事实：**模组 RIL 层提供了完整的 3GPP 带内 eCall C API（含 pull/push 模式、CCFT/T9 定时器、ERA-GLONASS），而车机 `Ecall.apk` 应用层目前走的是 Telecom SIM 语音外拨 + HTTP 上报自有 128 字节数据的业务链**（下文 7.2 详证）。两者不要混为一谈：联调时若你要验证的是法规 26.267 带内测试，需要走模组 eCall 测试模式与专门测试台，而不是只看 `Ecall.apk` 的 SOS 按钮流程；若验证的是车联网 SOS 业务流程，则要看 `Ecall.apk` 的平台上传、中心通话与回呼。

### 把一次会话拆成可以验证的状态

触发、网络、数据、语音和硬件健康可以独立推进。把它们压进一个“已接通”状态会让缺失的确认消失。

下面是一份供模拟器使用的快照，字段为教学设计。时间使用控制器本次启动内的相对时间。

```json
{
  "boot": "T2",
  "session": "E7",
  "revision": 18,
  "trigger": "automatic",
  "network": "established",
  "data": "awaiting_confirmation",
  "voice": {"uplink": "unknown", "downlink": "verified"},
  "audioOwner": "E7",
  "health": {"position": "stale", "power": "backup"}
}
```

boot 用来识别控制器重启，session 区分不同事件，revision 在同一会话内排序。trigger 保留来源，network 只描述网络阶段，data 记录数据处理进度，voice 分方向记录验证程度。audioOwner 表示当前资源归属，health 独立记录定位和供电状态。若设备没有方向验证能力，应保留 unknown，不能凭一个路由回执填 verified。

从这份快照能得出的结论是网络会话已建立、数据在等待确认、下行有验证记录。仍需独立检查上行。若界面只展示一个主状态，至少应让诊断记录保留这些差异。面向乘员的提示语和声光指示由适用要求及车型设计决定。

沿着这份快照进入一次完整的台架记录。下面的编号由模拟器提供，连续两行之间只增加一种可观察事实。它们没有规定某车型必须按这个顺序执行。

```text
T2 / E7 / 14   收到自动触发，建立本次事件
T2 / E7 / 15   形成数据对象 D1，位置质量为 stale
T2 / E7 / 16   通信端报告网络已建立
T2 / E7 / 17   音频控制器报告当前所有者为 E7
T2 / E7 / 18   车内听到接警端测试音，D1 尚无确认
```

让显示进程恰好在收到版本 16 后退出。重启后，如果车辆服务只推送“发生变化的字段”，新进程可能只得到版本 18 的下行结果，完全不知道这是哪一次自动触发。上面的快照正是为这次重建准备的。接口实现时，可以先注册增量监听、临时缓存更新，再读取快照，随后仅应用同一代次同一会话中更新的事件。若存在编号缺口，重新对账。这个设计依赖控制器提供一致的版本语义。

接下来暂时把两条支线分开。D1 交给 [本篇的数据传输部分](07-eCall整车链路.md#从车辆信号生成最小数据集) 的接警模拟器，资源所有者 E7 则交给 [紧急音频仲裁](07-eCall整车链路.md#逐项确定共享的物理资源) 的硬件测试。

### 两种触发落在同一次事件上

由拥有触发判定权的控制器执行关联和去重。车机保留两条来源证据，并以控制器返回的会话身份更新显示。不能用界面按钮防抖替代车辆事件判定。

例子中，先收到手动请求的本地受理，随后收到自动触发的 E7 快照，最后才收到手动请求被关联到 E7 的回执。此时可以记录两种触发来源，但只展示一个会话。若回执丢失，先向权威端查询已有会话。是否允许重试、取消、结束及如何处理再触发，都要读取对应市场、车辆安全设计和控制器契约，不能照搬普通电话的超时挂断。

### 位置、供电与个人数据的边界

把位置质量、数据新鲜度、电源与通信可用性作为独立诊断量，按适用规范编码和降级。示例不规定车辆真实触发阈值、等待时限或备用电源指标。

定位测试至少区分有效新定位、陈旧定位、完全无定位和时间基准异常。记录采样时刻、生成时刻和质量标志，避免把最后已知值标成实时。供电测试在隔离台架用模拟信号检查切换后会话是否可查询、音频是否保留、故障是否被报告。黑屏与通信单元掉电需要不同证据。

欧盟条例 2015/758 第 6 条包含隐私和数据保护要求。排障样本使用合成车辆标识和位置，保留字段有效性、编码长度、会话代号与回执结果。普通蓝牙通讯录、用户账户和完整旅行轨迹不能因调试便利就并入紧急数据。适用车型、市场、生效时间及标准版本需由合规负责人核定。

## 7.2 跟踪 D1 从生成到确认

### 从车辆信号生成最小数据集

分别验证车辆信号的语义、编码后的数据对象和接警端实际解码值。编码成功只能证明编码器接受了输入。

以合成定位为例。模拟器提供带方向的经纬度、采样时间与质量。适配层按采用的 EN 15722 版本映射单位、符号、范围和缺失值，组合触发方式、车辆标识、时间等字段。编码层按对应结构生成数据，接警模拟器独立解码后逐字段比较。这里列举字段用途，不代替标准中的必选项和取值表。

设计四组边界样本。经纬度符号相反用于发现方向或轴交换，接近零的有效位置用于区分零与无效，跨日时间用于检查时区和单位，过期位置用于检查质量标记。编码器与解码器若共用同一错误转换，回环也会通过，因此再用独立实现或已批准的参考向量交叉验证。

### 本项目 D1 的真实编码：128 字节大端定长包逐字节拆解

`Ecall.apk` 内部有一个完整的本地编码包 `com.adayo.app.ecall.msd`：`MsdBinaryBuilder`（编码器）、`MsdBinaryLayout`（偏移常量）、`MsdBinaryParser` / `MsdBinaryResponseParser`（解包与响应回执解析）、`EcallMsdPayload`（数据类）。下面这张表直接来自对 `MsdBinaryBuilder.build` 方法字节码中逐条 `iget` 字段读取顺序与 `ByteBuffer` 写入指令的核对，**总长固定 128 字节，字节序 `ByteOrder.BIG_ENDIAN`**，每个偏移都能精确算通（合计 `1+1+1+1+1 + 17 + 1 + 4 + 4 + 4 + 72 + 9 + 11 + 1 = 128`）：

| 字节偏移（含两端） | 长度 | 字段（`EcallMsdPayload` 字段名 / 常量） | 编码规则与核验细节 |
|---|---|---|---|
| 0 | 1 | `versionInfo` | 单字节（`put(B)`） |
| 1 | 1 | `identifier` | 单字节（`put(B)`） |
| 2 | 1 | `automaticTrigger` | 布尔写入字节（自动触发为真，手动 SOS 为假） |
| 3 | 1 | `testCall` | 布尔写入字节（是否测试呼叫） |
| 4 | 1 | `vehicleType` | 单字节（车辆类型） |
| 5–21 | 17 | `vin` | `padVin` 转 `US_ASCII`；`validate` 强校验 `vin.length() == 17`，否则抛 `"VIN 必须为 17 位"` |
| 22 | 1 | `powerType` | 单字节（动力类型） |
| 23–26 | 4 | `triggerTimeUtcSeconds` | 字段为 `long`，写入用 `ByteBuffer.putInt`——**取低 32 位大端整数**，单位秒（注意 32 位秒时间戳范围与符号） |
| 27–30 | 4 | **`accidentLongitude`（经度！）** | `toMilliArcSecond`：`Math.round(度 × 3_600_000)`，单位**毫角秒（mAS）**，32 位大端 int；方法内先判 `Double.isNaN` / `isInfinite` 走兜底值 |
| 31–34 | 4 | **`accidentLatitude`（纬度！）** | 同上，毫角秒 32 位大端 int——**注意先经度后纬度**，与常见“先纬后经”习惯相反 |
| 35–106 | 72 | `previousNinePoints`（前 9 组历史轨迹经纬度） | 循环 9 次（`i = 0` 至 `9`），每轮从子数组下标 0 和下标 1 各取一个 double 做 `toMilliArcSecond` 转 4 字节大端 int，每点 8 字节 × 9 = 72 字节；`validate` 强校验必须恰好 9 组（否则抛 `"previousNinePoints 必须为 9 组经纬度"`） |
| 107 | 1 | `longitudinalSpeedDelta` | 单字节（纵向速度变化量；对应 `MsdBinaryLayout.LONGITUDINAL_SPEED_DELTA = 107`） |
| 108 | 1 | `lateralSpeedDelta` | 单字节（横向速度变化量；`LATERAL_SPEED_DELTA = 108`） |
| 109 | 1 | `occupantCount` | 单字节（乘员数；`OCCUPANT_COUNT = 109`） |
| 110 | 1 | `rolloverAccident` | 单字节（翻车事故标志；`ROLLOVER_ACCIDENT = 110`） |
| 111 | 1 | `postCollisionDangerCheck` | 单字节（碰撞后二次危险检查结果；`POST_COLLISION_DANGER_CHECK = 111`） |
| 112 | 1 | `collisionType` | 单字节（碰撞类型；`COLLISION_TYPE = 112`） |
| 113 | 1 | `postCollisionAttitude` | 单字节（碰撞后车身姿态；`POST_COLLISION_ATTITUDE = 113`） |
| 114 | 1 | `vehicleSpeed` | 单字节（车速；`VEHICLE_SPEED = 114`，注意单字节只能装 0–255） |
| 115 | 1 | `airbagStatus` | 单字节（气囊状态；`AIRBAG_STATUS = 115`） |
| 116–126 | 11 | `alertPhoneNo` | `formatPhone11`：正则 `\\D` 删除全部非数字字符；长度 > 11 取 `substring(length - 11)` 保留末 11 位，不足 11 位在左侧补字符 `'0'`；按 `US_ASCII` 写入 11 字节（`ALERT_PHONE_START = 116`，`ALERT_PHONE_LENGTH = 11`） |
| 127 | 1 | `coordinateSystemType` | 单字节（坐标系类型标识；`COORDINATE_SYSTEM_TYPE = 127`；总长常量 `MSD_LENGTH = 128`） |

这个结构给现场解析和联调带来五个直接要点：

1. **它和 EN 15722 标准 MSD 不是同一份格式。** 它不走 RFC 8147 的 ASN.1 PER 编码，也不等同于 26.267 空口传输的标准 MSD 结构——它是项目自定义的**固定 128 字节大端二进制业务载荷**（自带版本字节 `versionInfo` 与标识 `identifier`，含 9 组历史轨迹和 11 字节电话号码）。协议栈/模组头文件里 `ECALL_MSD_MAX_LEN = 280` 是模组缓冲容量上限，而这个应用层结构体长度是精确 128 字节（`MsdBinaryLayout.MSD_LENGTH = 128`）。
2. **经纬度顺序与单位最容易手工解错。** 第 27–30 字节先放的是**经度**、31–34 才放**纬度**，单位是毫角秒（`1 度 = 3,600,000 mAS`）。手算样例：若某点纬度为 `41.8°`，`41.8 × 3600000 = 150,480,000`，十六进制为 `0x08F7_...`（用工具验算，不要心算）。用经纬度画点验证时，若把 27–30 当纬度解出来超出 ±90，就证明字节序或经纬顺序读错了。
3. **32 位大端截断与时间单位。** `triggerTimeUtcSeconds` 用 `putInt` 写 32 位秒时间戳，还原时用无符号 32 位解释并核对与接收平台本地时间的偏差（不能拿 64 位 `long` 长度去对齐后续字节，后面紧随的就是经度 4 字节）。
4. **历史轨迹与报警电话都在包里，隐私脱敏要按真实内容做。** 7.1 节说过隐私原则——本包确实包含 `vin`（17B）、`previousNinePoints`（9 组历史轨迹，72B）和 `alertPhoneNo`（11B 电话号码）。联调记录里如果要脱敏，不能只遮经纬度当前点而漏掉 `previousNinePoints`（同样能还原行车轨迹）和 116–126 的电话号，也不能把 VIN 留在样本里。
5. **坐标系转换有独立环节。** 字节 127 专门传 `coordinateSystemType`，且应用代码里存在 `Gcj02Converter`（经纬度坐标转换类）与 `YadiCoordinateFormat` / `AccidentCoordinateFormat` 等格式化类。上传数据前应确认平台收到的是哪种坐标基准（原始 GNSS 坐标还是转换后坐标），并与 `coordinateSystemType` 字节值对应，不要看到坐标和地图偏了就直接改偏移量。

**这份 128 字节包是怎么送达对端的？** 通过 `EcallFlowManager` → `EcallReportService`（方法名 `reportMsdToPlatforms`）→ `YuanmengMsdClient` / `YadiEventUploadClient` 等 **HTTP 上报客户端**（`net/EcallHttpClientFactory`），并行还有认证客户端 `auth/YuanmengAuthClient`（带 `KeystoreCallback` 密钥签名接口）做请求鉴权。`EcallUiContract` 里专门定义了 `EVENT_UPLOAD_PROGRESS`、`EVENT_UPLOAD_COMPLETE` 和 `EVENT_MSD_MERGED` 事件及 `EXTRA_UPLOAD` 进度提示；字节码日志里也能看到 `"MSD 上报失败: "` 和 `"MSD upload failed after dial started"`——**注意日志原话：“拨号已经开始后 MSD 上传失败”**。这说明 D1 数据上传与蜂窝语音拨号不是“先发完带内数据才能说话”的串行阻塞关系：语音和平台数据上报是解耦并推进的，平台确认走 HTTP 上传结果与 `MsdBinaryResponse` 回执解析，而非 26.267 带内的 START/ACK/NACK 调制信号。

### 传统 eCall 在语音信道上传数据

传统带内调制解调器用同一条语音信道交换 MSD，传输阶段会协调切换人声与数据信号。判定异常要看是否处于预期的数据阶段，以及结束后双向讲话是否恢复。

按 [3GPP TS 26.267 第 18 版](https://www.etsi.org/deliver/etsi_ts/126200_126299/126267/18.00.00_60/ts_126267v180000p.pdf)理解下图。它只画一次成功交互的逻辑阶段，省略调制波形、重传和定时器。

```mermaid
sequenceDiagram
    participant V as 车载系统
    participant N as 蜂窝语音承载
    participant P as 接警模拟器
    V->>N: 建立语音呼叫
    N->>P: 呼叫到达
    P-->>V: 经语音承载请求数据
    V->>V: 切换到带内调制路径
    V->>P: 经语音承载传送编码数据
    P-->>V: 接收反馈
    V->>V: 按协议恢复讲话路径
    V->>P: 乘员测试语句
    P-->>V: 接警端测试语句
```

语音编码器按人声特性工作，非语音波形可能被失真处理。若普通讲话清楚、带内数据却反复失败，先查请求信号是否到达车载解调器、发端是否切到正确输入、信号是否被语音增强或门控改变、接收端是否能同步和解码。只有确认信号经过某个音频处理模块，才有依据怀疑那个模块。蓝牙 SCO 通常不在独立 IVS 的这条数据路径上。

区分调制层接收反馈、上层对数据的处理结果和最后恢复讲话。只看到调制开始不能推断接收成功，看到确认也还需要验证车内麦克风已经切回。具体交互与时序按适用的高层应用协议和调制规范验证。

### 从一段连续反馈判断数据卡在何处

把接警模拟器返回的声音拆成反馈符号。按 [3GPP TS 26.267 第 24 页图 16](https://www.etsi.org/deliver/etsi_ts/126200_126299/126267/18.00.00_60/ts_126267v180000p.pdf#page=24) 的带内路径，接警端先要求车端开始传送，接收机还需要在上行中找到同步。没有取得上行同步时，接警端可以继续发 START。取得同步后，解码尚未通过校验期间会出现 NACK。成功后才转向链路层确认，还可能看到高层确认。

| 同一份 D1 的模拟观察 | 能够支持的判断 | 下一处测点 |
|---|---|---|
| 接警端重复 START，车端收不到 | 发端已经请求，反馈尚未被车端识别 | 下行音频与车端解调输入 |
| 车端发出同步信号，接警端仍重复 START | 接警端未确认上行同步 | 上行选择、波形到达与接收同步 |
| 接警端进入 NACK 序列 | 已能进入反馈过程，数据尚未成功交付 | 接收解码、校验与后续冗余传输 |
| 车端收到链路层确认，却没有乘员回答 | 数据阶段已有进展，讲话尚未验证 | 退出调制路径、恢复语音与话筒 |

单个 NACK 可以是正常接收过程的一部分。把所有 NACK 都记成一次失败，会让一通最后成功的呼叫产生多条误报。诊断时按同一轮传输归并反馈，并保留最后到达的阶段。反馈的次数、时限与重试由适用版本和受测实现决定。

### 从代码读取触发源、倒计时与碰撞判定条件

标准里区分自动 eCall 与手动 eCall 两个大类，本车在此基础上进一步细分了触发枚举与倒计时策略（从 `Ecall.apk` 的 `TriggerCause`、`EcallScenario`、`PrdTriggerConstants`、`ImuPeakGDetector`、`EcallAutoTriggerDetector` 等类的字段值和字节码核验）：

**四种触发源 `TriggerCause` 与倒计时规则：**

| 枚举常量 | 所属 `EcallScenario` | `countdownSeconds` | 显示文案（`label`） | `needsCountdown()` 结果 |
|---|---|---|---|---|
| `IMU_COLLISION_L1` | `COLLISION`（`automaticTrigger=true`） | **10 秒** | 中度碰撞（5–10g） | **true（要倒计时）** |
| `IMU_COLLISION_L2` | `COLLISION` | **0** | 重度碰撞（10–15g） | false（立即拨） |
| `IMU_COLLISION_L3` | `COLLISION` | **0** | 严重碰撞（>15g） | false（立即拨） |
| `SOS_BLUETOOTH` | `SOS_MANUAL`（`automaticTrigger=false`） | **0** | 蓝牙电话 SOS | false（立即拨） |

`needsCountdown()` 的字节码逻辑等价于 `scenario.automaticTrigger && countdownSeconds > 0`。所以**只有中度碰撞（5–10g）给驾驶员留 10 秒倒计时窗口用于误报取消（`CountdownPopupController` / `CountdownOverlayWindow` 倒计时弹窗，对应 `EVENT_COUNTDOWN_REQUIRED` 与 `EXTRA_COUNTDOWN_SECONDS`），重度、严重碰撞和手动 SOS 全部跳过倒计时直接拨号**。倒计时取消与结束分别走 `EcallFlowManager.onCountdownCancelled` 和 `onCountdownFinished`，取消时发出 `EVENT_FLOW_CANCELLED`。

`EcallScenario` 还决定了**哪些触发源需要生成并上传 128 字节事故 MSD 包**：方法 `usesMsdPayload()` 只在 `this == COLLISION` 时返回 true，`SOS_MANUAL` 返回 false；同时场景自带的 `collisionType` 与 `rolloverAccident` 两个字符串码也不同（`COLLISION` 分别为 `"0"` 与 `"1"`，`SOS_MANUAL` 均为 `"0"`——编码进 128 字节包对应字段）。也就是说，手动按 SOS 走 `uploadMsdOnly` 以外的分支（不依赖碰撞 MSD 载荷，日志里另有 `EVENT_EMERGENCY_DIAL` / `uploadMsdOnly` 区分），碰撞场景才带完整事故字段载荷。

**自动碰撞检测不是只看一个“气囊炸了”开关，而是本地多信号融合判定：**

- **数据来源两路**：一路通过 `ContentObserver` 监听系统设置键 **`com.adayo.IMU_G`** 与 **`com.adayo.IMU_Speed_xyz`**（`ImuPeakGDetector` 读取下划线 `"_"` 分隔的浮点字符串，解析线加速度 `ax/ay` 等计算峰值 G，日志 `onLinearAcceleration g=... ax=... ay=...`）；另一路来自车身信号与倾角数据（`TriggerData` 单例持有 `tiltAngle`、`preTiltAngle`、`tiltRate`、`preTiltRate`、`isBrake`、`timestamp`，以及 `EcallMcuFrameParser`/`EcallMcuImuAngleSender` 与 MCU 的 IMU 角度数据包交换，`EcallMcuConstants` 定义 `MCU_CMD_SYS_SETTING`、`MCU_SUBCMD_IMU_DATA`、`IMU_PACKET_LEN` 等协议常量，并有倾角范围 `IMU_ANGLE_MAX_DEG` 和 MCU 发送间隔配置）。
- **滤波与采样参数（`PrdTriggerConstants` 静态配置值）**：低通滤波截止频率 `IMU_FILTER_CUTOFF_HZ = 5` Hz、采样率 `IMU_SAMPLE_HZ = 50` Hz；G 分级阈值 `IMU_G_L1 = 5`、`IMU_G_L2 = 10`、`IMU_G_L3 = 15`（对应上表 5–10g / 10–15g / >15g 三档），横向 G 参考 `IMU_G_Y = 2`。
- **事件关联窗口与特征阈值**：`MERGE_WINDOW_MS = 30000`（**30 秒合并窗口**——短时间内多源碰撞信号归并到同一次事件，防止一次撞击被拆成多次紧急呼叫）；倾角相关阈值 `TILT_ANGLE_DEG = 60`（度）与最小车速条件 `TILT_SPEED_MIN_KMH = 5`（km/h），另有多组角度判定常量（5、15、20、40、45、65、75、90、120 度）与倾角速率阈值（0.5、1、5、10、30、60、90）；**车速骤降判据**：`SPEED_BOUNDARY_KMH = 60` km/h 为分界，高速侧阈值 `SPEED_DROP_DELTA_HIGH_KMH = 50` km/h、低速侧阈值 `SPEED_DROP_DELTA_LOW_KMH = 30` km/h，时间窗口 `SPEED_DROP_WINDOW_MS = 500` ms（即**在 500ms 内发生超过 30 或 50 km/h 的车速骤降**可作为碰撞判据之一）。
- **判定函数族**：`EcallAutoTriggerDetector` 中能看到 `classifyImuCollision`（碰撞分级）、`isSideCollision`（侧碰，日志打印 `curPeakGy`）、`isHeadCollision`（前碰）、`isRearCollision`（后碰）、`isThreeCollisionSame`（多源信号一致性判断，日志打印 `curTiltRate`、`curTiltAngle`、`mayTriggerImuCollision`、`isBrake`），最终 `fire` 触发。这些细节解释了为什么台架只晃一下 IMU 而不改变模拟车速/刹车信号时，部分自动碰撞用例不触发——**很多分支是峰值 G 与倾角变化、刹车或速度条件共同成立的组合判定**。测试时应使用仓库认可的 `peakGTest` 测试入口或批准的台架注入信号，不要凭手摇设备去碰阈值。

### 本车语音拨号链：中心号优先、重拨节奏与 120/110 兜底

上面标准章节讲了 PSAP 直接接听模型，而本车 `Ecall.apk` 默认的呼叫目标不是直接拨 112，而是**先拨企业 SOS 救援中心号码，重拨不成再回退公共紧急号码**。完整调度器在 `com.adayo.app.ecall.dial.EcallDialCoordinator`，底层拨号客户端是 `NativeEcallDialClient`（名字虽然带 `Native`，当前字节码里它并不直接调 `tbox_ecall.h` C 函数，而是封装了 Telecom 外拨与通话跟踪）。

**拨号顺序与回退链（静态常量与字节码核验）：**

1. 进入 `startOutboundDial`：先取消挂起任务，状态置 `Phase.DIALING_CENTER`，发 `EVENT_DIALING_CENTER` 通知界面，调用 `dialSosCenter()`。
2. **SOS 中心号码来源 `SosCenterNumberResolver.resolve`**（按优先级覆盖）：优先读 `Settings.Global` 键 **`ecall_sos_center_number`**；再读系统属性 **`persist.adayo.ecall.sos_number`**；再读运行时属性 **`adayo.ecall.sos_number`**（反射 `android.os.SystemProperties.get`）；最后回退到 `BuildConfig` 内置默认号码。应用还提供运行时修改入口（action `com.adayo.app.ecall.action.SET_SOS_NUMBER` 或 `setOverride` 写回 `Settings.Global`，并处理 `Settings.Global write denied` 异常）。联调时如果不知道这台车拨的是哪个中心号，按这个优先级依次查，别再只看 AOSP 紧急号码表。（内置默认号码原文在此脱敏不展开，属具体项目配置，现场用属性值为准。）
3. **中心号失败重拨**：`onCenterFailed` 中，若当前阶段是 `DIALING_CENTER` 且失败原因**不是** `DialFailureReason.USER_CANCELLED`（用户主动取消会立即 `cancelPending`、回到 `IDLE` 并发取消事件，绝不重拨），检查 `completedRedials` 是否达到 **`MAX_REDIAL_ATTEMPTS = 3`**。未达 3 次时：
   - 先展示重拨前失败提示 UI，默认展示时长 **`PRE_REDIAL_FAIL_UI_MS = 1000` ms**（发 `EVENT_DIAL_FAILED_BEFORE_REDIAL`）；
   - 再按 `PrdDialConstants.REDIAL_DELAY_MS` 数组等待下一次重拨，数组中定义的三个元素为 **`[10000, 20000, 30000]` 毫秒（10 秒、20 秒、30 秒）**，对应阶段 `Phase.WAITING_REDIAL`，发出 `EVENT_REDIAL_SCHEDULED`（带 `EXTRA_REDIAL_INDEX`、`EXTRA_DELAY_MS`）和 `EVENT_REDIALING`。
4. **3 次重拨仍失败后的公共紧急号兜底**：进入 `startEmergencyFallback`（阶段 `DIALING_EMERGENCY`），调用 `dialNextEmergency` 按 `emergencyStep` 顺序尝试两个写死的紧急号码常量——**`emergencyStep == 0` 时拨 `EMERGENCY_NUMBER_PRIMARY = "120"`（急救），下一个 step 拨 `EMERGENCY_NUMBER_SECONDARY = "110"`（报警）**。两步都失败后报最终失败（代码中拼好的提示串以 `"呼叫中心重拨3次仍失败("` 与 `"紧急号码亦未接通("` 开头，发出 `EVENT_ECALL_DIAL_FAILED`）。

这条回退链是联调最容易误判的地方。在隔离台架上，如果你只模拟了一个“模拟 PSAP”而不配置 `SosCenterNumberResolver` 指向的救援中心号码能打通，车机的行为会是：**先尝试拨企业中心号 → 等重拨（10s/20s/30s 节奏）→ 重拨 3 次后转而尝试拨 120 → 再尝试 110**。如果不了解这段代码，很容易把“车机怎么在拨 120”当成程序 bug 上报，或者在不具备公共网络隔离的环境酿成误拨公共紧急号码的风险。**第 7.4 节的隔离要求在这里有具体的代码意义：任何触发 SOS 的实验都必须确认回退号码路径（120/110）处于无公共网络路由的隔离环境，或使用批准的测试拨号客户端。**

**单次拨号内部做了什么（`NativeEcallDialClient.placeCall` 与 `TelephonyDialHelper.placeCall` 字节码核验）：**

- **拨前门禁**：先调 `TelephonyDialHelper.checkDialAvailability`：检查 `CALL_PHONE` 权限是否授予、**飞行模式是否打开**（读 `airplane_mode_on` 设置，开着直接返回失败原因并打 `"checkDialAvailability: airplane mode is on"` 日志，拨号前被拦并回调 `onDialFailed`）、`TelephonyManager` 是否可用，并打印 SIM 状态、语音能力、通话状态等诊断信息。
- **音频预切换**：真正发起呼叫前先调 `TboxAudioXcallManager.getInstance().prepareForOutboundDial()`（见 7.3 节的语音通道切换），再交给 `TelephonyDialHelper.placeCall`。
- **强制指定 SIM PhoneAccount，拒绝蓝牙兜底**：`TelephonyDialHelper.placeCall` 规范化号码后构造 `tel:` URI，调用 `resolveSimOutgoingPhoneAccount` 遍历账户挑选 **SIM 电话账户**（内部判断 `isSimPhoneAccount`，日志打印候选账户 `component=`、`caps=0x`、`bluetooth=`、`simCandidate=` 属性）。找到 SIM 账户时调 `tryTelecomPlaceCall` 携带 `android.telecom.extra.PHONE_ACCOUNT_HANDLE`（即 `TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE`）走 `TelecomManager` 拨出；若找不到 SIM PhoneAccount，会打错误日志 **`"placeCall: no SIM PhoneAccount; refuse Bluetooth default fallback"`** 明确拒绝回退到手机蓝牙账户，随后尝试显式携带该账户信息的 `ACTION_CALL` Intent（`launchActionCall`）作为补充路径。**这从代码层保证了紧急呼叫永远不会“打不出去就偷偷借手机蓝牙拨号”，因此把手机 A、B 全部拿走不会影响本车 eCall 拨号通道，但也意味着 T-Box SIM 卡状态（无 SIM、飞行模式、无语音能力）是 eCall 能否呼出的硬前提。**
- **接通判定与超时保护**：`placeCall` 成功后启动 `scheduleAnswerTimeout`，超时值 **`ANSWER_TIMEOUT_MS = 60000`（60 秒）**——60 秒内未确认远端接听就打日志 `"answer timeout after 60000ms, destination=..."` 并按拨号失败交给上层重拨状态机。它并不只看本地拨号状态进入 `OFFHOOK` 就宣布接通，而是通过 `OutboundActiveCallTracker` 与 Telecom 通话回调确认**远端进入 `ACTIVE`**（`onRemoteActiveDetected` 打 `"call connected (remote ACTIVE): ... elapsedMs=..."`），并且会校验号码匹配（`matchesPendingDestination`）和呼叫来源：日志里专门有一句 `"ignore ACTIVE from unrelated call source="`——如果 eCall 等接通期间恰好有其他来源（比如普通电话）变成活动状态，不会把那个 ACTIVE 错认成 eCall 已接通。用户在 ACTIVE 前主动挂断也会单独识别（`onUserDisconnectedDuringDial`：`"user disconnected before ACTIVE"`）。

`EcallFlowManager` 在更高一层还提供会话代次保护：内部维护 `AtomicInteger sessionGeneration`，异步任务回来先调 `isSessionCurrent(int)` 判断代次是否仍是当前会话。比如在 `uploadMsdThenDial` 的异步回调里，若发现 `!isSessionCurrent(session)`，会直接打日志 `"uploadMsdThenDial: stale session, skip MSD upload"` 跳过一次过期的 MSD 上传——防止用户已经取消或开启新一轮呼叫后，上一轮迟到完成的上传回调把旧数据又发一遍。这与第 06 篇 PBAP 的 `generation` 校验是同一个工程模式。

### 下一代 eCall 在信令中传数据

下一代 NG-eCall（Next-Generation eCall）可将 MSD 作为会话初始协议 SIP（Session Initiation Protocol）消息中的数据体传递。数据走信令，语音走协商的媒体路径，因此应分开取证。

按 [RFC 8147 第 5、6、9 节](https://www.rfc-editor.org/rfc/rfc8147.html#section-6)读取一份脱敏实验记录。先确定初始 INVITE 对应的会话和触发类型。再找 `application/EmergencyCallData.eCall.MSD` 数据体，核对引用与 Content-ID 是否对应，并让接警模拟器解析二进制对象。该文档采用 ASN.1（Abstract Syntax Notation One）及 PER（Packed Encoding Rules）编码描述，不能把正文当作可直接读取的 JSON。

接着查控制对象中的 ack 及其引用。`received=false` 表示接警端未能正确解码或处理对应数据。SIP 请求成功不等于 MSD 业务成功。后续需要更新时，还要检查会话内 INFO 交互及新对象对应的确认。若收到旧对象的成功回执，不能把新对象标为已确认。

最后看语音媒体协商、两端收发统计和声学结果。信令已建立而上行无声，优先核对媒体方向、车内输入路由和远端接收。不要在 SIP 记录里寻找传统带内调制波形。实际网络选择、回退和互操作规则随部署与适用标准变化。

把上文的 E7 放到分组网络模拟器里。下面是已经解码并简化的事件记录，省略真实号码、车辆字段和网络地址。D1 与 D2 是对象代号，均属于同一次呼叫。

```text
车端       E7   初始请求携带 D1
接警端     E7   解析 D1，报告该对象未成功处理
车端       E7   收到 D1 的否定确认
接警端     E7   在既有会话内请求更新
车端       E7   在会话内提交新对象 D2
接警端     E7   处理 D2，回传该对象的肯定确认
```

把数据处理结果只保存在一个布尔变量里，很难解释到底是哪一份位置被接警端接受。更可靠的记录是保存每次提交的对象引用、生成时刻、位置质量和最近一次确认。收到 D2 的肯定确认可以说明这份数据完成了对应处理。若 D2 仍然携带陈旧位置，这份确认并不会把定位变新。定位质量应当与传输结果分别保留。

同一段记录若换成传统带内系统，应改查调制器何时接入、接收端何时请求数据以及何时恢复讲话。把两种系统写进同一套台架报告时，可以共用“生成、发送、接收、确认、讲话”这些观测列，各列的证据来源则要按承载填写。

### 给两个数据对象各找一份确认

在 [RFC 8147 的控制对象示例](https://www.rfc-editor.org/rfc/rfc8147.html#section-9) 里，ack 的 ref 引用被确认数据对象的 Content-ID。为练习关联，下面把 SIP 与消息体解析后的字段写成一张表。行号只表示模拟器收到记录的顺序。

```text
1   E7   提交     Content-ID=d1@example.invalid
2   E7   提交     Content-ID=d2@example.invalid
3   E7   ack      ref=d1@example.invalid    received=true
4   E7   ack      ref=d2@example.invalid    received=false
```

这与前面先失败后更新的例子是两组独立输入。读完第 3 行，D1 成功，D2 仍在等待。读完第 4 行，D2 未能被正确解码或处理。即使会话 E7 的语音已经通了，最新数据也没有得到肯定确认。这里不能让最后一个成功回执覆盖整条会话，更不能从链路建立时刻推算接警人员看到了哪版位置。

把回执顺序反过来再算一次。只要按对象引用查找，最终的两份结果不会改变。这个顺序无关的性质可以直接用来写离线测试。模拟器里的 E7 还需要在实际通信接口中找到权威的会话对应关系，不能把本地会话别名直接当成 SIP 协议字段。

### 按对象编号追踪确认

把数据对象编号与会话编号分开，再把发端提交、接收端解码和回执到达按同一对象关联。单端超时无法区分对端未收到与回程异常。

| 车端记录 | 模拟接警端记录 | 结论与下一步 |
|---|---|---|
| 只有生成 D1 | 无 | 查是否提交给传输层 |
| 已提交 D1 | 收到但解码失败 | 比对结构版本、长度与字段约束 |
| 等待 D1 确认 | D1 已处理且发回成功 | 查回程及关联逻辑 |
| D2 等待中 | D1 确认到达 | 保持 D2 未确认 |
| 收到正确确认 | 接警员听不到乘员 | 转查上行语音 |

例如车端记录 E7 的 D1 超时，接警端记录 D1 在超时前解码成功，但时间来自两只未经校准的时钟。先用共同事件估算偏差和不确定性。即使无法判断先后，也能由对象标识证明它曾经到达。重试策略必须遵守控制端协议，不能因界面超时另起真实紧急呼叫。

## 7.3 跟踪 E7 获得语音与释放资源

回到开头的台架。这里以车载通信单元为本端。模拟接警端发声，车内扬声器播放，验证的是**下行**。乘员回答，车载麦克风采集，模拟接警端收到并能辨认，验证的是**上行**。如果上行失败，应先确认系统已进入允许讲话的阶段，再沿车内麦克风、通信单元输入和模拟端接收依次检查。普通蓝牙电话里的手机并不在这条路径上。

“数据已发送”还缺少接收方和处理阶段。即使后来补到 D1 的成功回执，也只能更新 D1 的记录，E7 的上行语音仍然待验证。

### 逐项确定共享的物理资源

![当 eCall 接管蓝牙通话的麦克风](images/16.svg)

屏幕、蜂窝会话、音频焦点、麦克风和功放可以分别由不同控制者管理。必须验证紧急会话实际获得所需硬件，同时普通电话不再接收车内不应外传的声音。

假设 A1 正通过车机讲话，B 播放器已因电话暂停，独立通信盒发来 E7。先画出资源矩阵。下表是一个共享硬件设计的验证目标，不能直接作为量产动作表。

| 资源 | E7 前 | E7 需要语音时 | 验证方法 |
|---|---|---|---|
| 手机 A 的蜂窝通话 | 活动 | 由产品策略决定 | 在手机侧查真实状态 |
| 车内麦克风 | A1 | E7 独占测试路径 | E7 收到测试音，A1 未收到 |
| 主驾扬声器 | A1 | E7 | 车内听到接警模拟器测试音 |
| 媒体 B | 暂停 | 不得抢占 E7 | 观察迟到播放与真实输出 |
| 方向盘挂断键 | 绑定 A1 | 按紧急交互契约处理 | 旧事件不控制新会话 |

有的车有独立紧急麦克风和扬声器，此时矩阵要拆成两组物理设备。即使无需抢占同一麦克风，也要验证声学串音、普通通话的隐私及座舱提示是否冲突。

### 从切换请求走到硬件确认

以权威会话为依据建立资源请求，分别记录期望所有者与已确认所有者。安全路径按车辆设计独立推进，界面刷新或普通应用回调不能成为紧急通信的前置条件。

1. 车辆控制器报告 E7。车机记录控制器代次和事件版本，冻结会把普通音频拉回的旧任务。
2. 协调者按设计让普通通话释放共享资源。释放 SCO、让手机自行继续通话、保持网络通话与挂断是四种不同动作，必须明确选择及失败语义。
3. 音频控制器执行输入、输出与静音矩阵切换。收到指令受理后仍保持“切换中”，直至对应硬件状态确认。若确认缺失，按已批准的故障处置或独立备份路径处理。
4. 用双端合成语句验证 E7 上下行，并在普通电话测试端验证隔离。若走传统带内数据，先区分传输阶段和可讲话阶段。

若 A1 的旧断开回调在第 3 步之后到达，全局执行“关闭通话音频”可能把 E7 也关掉。应把释放操作限定在原所有者和对应资源版本，并在硬件侧检查实际效果。

现在把前面 E7 快照的 v17 放到硬件时间线上。假设资源管理器为麦克风的每次授权分配递增序号，A1 曾经拿到 41，E7 刚刚拿到 42。这里的 41、42 是麦克风的授权序号，与车辆控制器发布的会话版本 v17、v18 没有数值关系。

```text
时刻       事件                         硬件观察
t0         A1 使用授权 41               普通电话测试端听得到车内
t1         E7 获得授权 42               普通电话测试端不再收到车内信号
t2         A1 的释放 41 迟到             比对授权，不能关闭 42
t3         车内播放测试端下行语句         对应会话 v18 的下行结果
t4         乘员回答另一段测试语句         接警模拟器验证上行，同时检查 A1 隔离
```

做一个反向实验，在纯软件模拟器里把 t2 改成无条件关闭麦克风。t3 仍然通过，t4 才失败。若验收只要求“车内能听见接警人员”，这个缺陷就会被漏掉。[离线实验](09-现场诊断与回归.md#运行离线事件回放) 中的 test_stale_release 把 t2 固定下来。它验证授权比较，真正的 t3 和 t4 仍然需要音频台架。

### 本项目 E7 的音频切换与蓝牙电话抢占实证

把上面的通用“授权序号 41/42”模型放到本项目，你会看到具体的硬件与协议栈动作分别是怎样落地、又有哪些已经用真实事故验证过的边界。下面分音频通路、蓝牙硬隔离、应用层防重入与头盔桥隐患四块说明。

**第一块：eCall 语音通路的实际切换实现（`Ecall.apk` 音频包）。** 它没有只依赖普通的蓝牙 SCO 参数，而是分三个角色协同：

| 类（包 `com.adayo.app.ecall.audio`） | 主要职责与字节码证据 |
|---|---|
| `TboxAudioXcallManager` | 管理 T-Box 跨模组语音会话（Xcall）。`prepareForOutboundDial()`（日志 `"before outbound dial"`）与 `prepareForInboundCallback()`（回呼振铃时，日志 `"inbound callback ringing"`）都会调内部 `invokeStartEcall` 启动语音；通话状态回调 `onVoiceCallActive`、`onVoiceCallStop`、`onEcallCallStop` 驱动停止与复位（`audio_xcall_stop_voice`）。日志里明确出现 `"audio_xcall_start_voice via HAL ecall_enable fallback"`——表明它调用的底层目标是 **`audio_xcall_start_voice`** 这条音频链路动作 |
| `UnisocEcallAudioFallback` | 当常规 Xcall 启动未就绪时的 HAL 兜底。核心是 `setEcallEnabled(context, true/false)`：调 **`AudioManager.setParameters`** 写 eCall 开关参数，而且一次性尝试多个候选键名以兼容不同版本的底层音频 HAL——开启时试写 **`"ecall_enable=1"`、`"ecall_enable=true"`、`"EcallEnable=1"`、`"xcall_ecall_enable=1"`、`"vendor.ecall.enable=1"`**，关闭时对应写 `"ecall_enable=0"`、`"ecall_enable=false"`、`"EcallEnable=0"`、`"xcall_ecall_enable=0"`、`"vendor.ecall.enable=0"`；失败日志 `"setParameters failed: "` |
| `EcallInCallAudioManager` | 通话中（InCall）音频管理与保持。使用 **`AudioManager.setCommunicationDevice`** 设置通信设备（日志 `"setCommunicationDevice type="`、`"setCommunicationDevice ok="`），免提切换 `toggleSpeaker`（未激活时忽略，日志 `"toggleSpeaker: ignored, inactive"`），通话音量被压得过低时主动上调（日志 `"voice call volume raised ... -> ..."`），并确保麦克风未静音（日志 `"microphone unmuted"`） |

这正好印证了 05 篇的结论：`AudioManager.setParameters` 是异步控制字符串，各键名能否生效取决于底层音频 HAL 和 DSP 驱动是否实现了对应 key——`UnisocEcallAudioFallback` 之所以一次试 5 种键名，就是现场不同构建的 HAL 键名不一致的直接证据。结合前面 `car_audio_configuration.xml` 的映射（`emergency` 与普通 `call` 都在 `bus6_phone_out` 总线与通话音量组），排查 eCall 无声时建议按四步顺序看：先看 `TboxAudioXcall` 日志确认 `prepareForOutboundDial` / `invokeStartEcall` 是否走到；再看 `setParameters` 是否报失败、`setCommunicationDevice` 返回的 `ok=` 是否为 true；然后查 `bus6_phone_out` 音量组当前增益与静音状态；最后核对 T-Box 模组侧到车机音频输入口的模拟/数字物理通路是否真正切开（模组侧 `Tbox_EcallEventType` 里也有 `ECALL_EVENT_AUDIO_STATE_CHANGED` 事件可对照）。蓝牙 SCO 根本不在这条模组语音通路上。

**第二块：与手机蓝牙电话的硬隔离（事故复盘 SIR-21207，提交 `8d1ee4e`）。** 这是把“eCall 抢占资源”和“蓝牙电话”真正连起来的一条实证链，建议每个做蓝牙电话或 eCall 联调的工程师都记住：

- **事故现场**：手机通过蓝牙连在车机上，接通 SOS（eCall）后，手机又来了一通蓝牙电话，**车机喇叭直接爆出全噪音**。根因：eCall 启动时断开了蓝牙，但随后手机/系统又把蓝牙重新连上了，新连上的蓝牙通话音频流混进了正在进行的 eCall 语音通道，两路不同源/采样率的信号叠加在输出上形成噪音。
- **修复后的硬拦截位置**：在 Profile 服务层的连接入口检查系统属性 `persist.ecall.active`，只要值为 `"true"` 就直接 `return false` 拒绝连接——
  - HFP Client（蓝牙电话）：`yadi_android` `packages/modules/Bluetooth/android/app/src/com/android/bluetooth/hfpclient/HeadsetClientService.java:750`（读取属性，`:751` 判断，`:753` `return false`）；
  - A2DP Sink（蓝牙音乐接收）：`packages/modules/Bluetooth/android/app/src/com/android/bluetooth/a2dpsink/A2dpSinkService.java:408`（同属性读取与拒绝）。
  - 也就是说 eCall 期间**不仅新来电被挡，连蓝牙手机尝试重连 HFP 免提或 A2DP 音乐都被协议栈拒之门外**。
  - **排障必知的一个日志坑**：`HeadsetClientService.java:752` 这行拒绝日志的文案是从 A2DP 复制过来忘了改的——它打印的是 `"persist.ecall.active is true, reject A2dpSink connect: "`（前面写的是 `A2dpSink`，但它位于 `HeadsetClientService` 里！）。如果你在 logcat 里按 `HFP` 或 `HeadsetClient` 过滤找拒绝原因，会完全错过这条日志。**统一用 `adb logcat | grep -E "persist\.ecall\.active|ecall"`（或过滤 `Ecall`、`TboxAudioXcall`、`Ecall_` 系列 TAG）查。**
- **属性与广播同步**：`Ecall.apk` 里的 `EcallStateBroadcaster` / `EcallStateContract` 负责发布状态，包含动作 `com.adayo.app.ecall.action.STATE_CHANGED`（布尔 extra `"active"`，以及时间戳 `EXTRA_TIMESTAMP_MS`），并维护 `persist.ecall.active` 属性。`EcallStateContract` 还定义了 `INTERCONNECT_PACKAGES` 与对应的包名集合（`PACKAGE_BLUETOOTH`、`PACKAGE_BT`、`PACKAGE_CARPLAY`、`PACKAGE_HICAR`、`PACKAGE_CARLINK`、`PACKAGE_SPEECH`），用来把 eCall 会话状态同步给蓝牙电话、CarPlay、HiCar、CarLink 和语音等互联方，避免其他应用继续拉起普通通话或语音抢占。

**第三块：应用侧的防重复触发——以及一个真实的“只有一个 SOS 按钮生效”代码审查发现。** 这一点直接修正了按界面直觉推测行为的误区：

- **`DialSosButton`（拨号盘 SOS 按钮控件）**：位于 `yadea_master` 的 `application/BTPhone/src/main/java/com/yadea/btphone/view/DialSosButton.java`。它本身不做拨号，只画红色的 `SOS` 文字和按压缩放动画；它在 `onAttachedToWindow`（`:152-161`）里读取 `persist.ecall.active` 并注册广播 `com.adayo.app.ecall.action.STATE_CHANGED`（常量 `ACTION_ECALL_STATE_CHANGED` 在 `:27`，属性名 `PROPERTY_ECALL_ACTIVE = "persist.ecall.active"` 在 `:29`，`onDetachedFromWindow` 里对应注销广播）。收到激活状态时调 `updateECallState(true)`（`:176-181`）：执行 `setEnabled(false)` 并把透明度设为 `0.3f`（`DISABLED_ALPHA = 0.3f` 在 `:30`），挂断后恢复可点击和 `1.0f`——避免 eCall 通话期间用户在拨号盘上重复按 SOS。
- **点击后到底谁发触发广播？** 按钮点击回调是 `DialPadView` / `FloatDialPadView` 的监听接口 `onSosClick()`（`DialPadView.java:156-159` 中点击时打埋点 `BtPhoneAnalytics.INSTANCE.callAction("SOS")` 再回调 `listener.onSosClick()`）。我们逐一核对了四个实现该回调的页面，结果差异很大：

  | 页面文件与行号 | `onSosClick()` 实际代码 | 点击结果 |
  |---|---|---|
  | `btphone/MainActivity.java:317`（`application/BTPhone/src/main/java/com/yadea/btphone/`） | 构造 `Intent(Constants.CLASS_ECALL)`，即 action `com.adayo.app.ecall.action.TRIGGER`；`setPackage("com.adayo.app.ecall")`（`btphone/Constants.java:139`）；`putExtra("trigger_type", "bluetooth_sos")`；`sendBroadcast(intent, Constants.PERMISSION_ECALL)`（权限 `com.adayo.permission.ECALL`，`btphone/Constants.java:141`）；然后 `finish()` | **真正触发 eCall 应用**，`EcallTriggerReceiver` 收到后由 `EcallLaunchContract.parseTriggerCause` 解析 `"bluetooth_sos"` 对应 `SOS_BLUETOOTH`（手动 SOS 分支，无倒计时、跳过事故 MSD 载荷） |
  | `btphone/CallCenterActivity.java:493` | 只有 `LogUtils.d(TAG, "[Call]SOS");` | **空操作**——只打一行日志，不发广播也不拨号 |
  | `btphone/CallingActivity.java:692` | 只有 `LogUtils.d(TAG, "[Call]SOS###");` | **空操作**——日志末尾带 `###` |
  | `btphone/ThreeWayCallingActivity.java:819` | 只有 `LogUtils.d(TAG, "[Call]SOS~~~");` | **空操作**——日志末尾带 `~~~` |

  这条审查结论对一线排障价值极高：如果测试同事在通话中界面、三方通话界面或对应通话中心页面看到 SOS 键并点了没反应，请先抓 logcat 看是否只出现了 `[Call]SOS###` 或 `[Call]SOS~~~`。如果是，**问题在应用层回调尚未接线（只有一行占位日志），不在蓝牙、也不在 T-Box 模组**，不要按协议栈故障去抓空口包。（对比之下，真发出去的那条广播使用 `sendBroadcast(intent, permission)` 指定了接收方权限 `com.adayo.permission.ECALL` 且 `setPackage` 限定到 eCall 应用包，普通无权限应用既不能接收也不能冒充发送方触发 `EcallTriggerReceiver`，权限保护链路是对的。）

**第四块：头盔副蓝牙桥的间接影响（交叉提醒）。** 4.6 节讲过 APF Vehicle Service 的 `AssiBluetoothTelecomService`（`INCLUDE_EXTERNAL_CALLS=true` 的非 UI `InCallService`）：它目前映射 Telecom 通话时**不检查 `PhoneAccount` 来源**。如果 eCall 语音经 Telecom SIM 通话产生 `Call` 对象并分发到这个 `InCallService`，它会把 eCall 通话也映射进 `mCallInfoList`（状态映射成 `CALL_STATE_DIALING`/`CALL_STATE_ACTIVE`）。当前因为下游 `AnwBluetoothAdapter.updateHfpAgCallInfo` 的真实 RPC 被注释（只 `return 0`）且主蓝牙 `persist.ecall.active` 拦截已经生效，它没有直接抢麦的后果；但一旦后续工程把头盔通话列表 RPC 恢复启用，**务必先给 `AssiBluetoothTelecomService` 补上账户来源过滤**，否则 eCall 语音状态可能被当成普通电话状态推给副蓝牙头盔 HFP AG，干扰 eCall 的独占音频设计。这也解释了为什么头盔侧“模式判断”把 `USAGE_EMERGENCY` 单独列进了电话类 usage（第 05/10 篇 `AssiBluetoothMode` 详述）——音频焦点系统层面确实需要知道 eCall 正在进行，而不是让头盔把它当成可以抢占的普通音乐。

### 重启以后重建权威状态

重新订阅并取得权威快照，按控制器代次、会话和版本处理增量。旧进程消失不能被解释为车辆紧急会话结束。

```text
收到 T2/E7/v18  语音使用中
收到 T2/E7/v17  较早的建立中事件
收到 T2/E7/v18  重复推送
车机界面重启
读取 T2/E7/v21  仍在进行
收到 T2/E6/v99  上一会话迟到的结束通知
```

最终仍应显示 E7。v17 不覆盖 v18，重复 v18 不产生第二次切换。E6 的 99 与 E7 的 21 不在同一编号空间。若 T2 自己重启为 T3，旧版本比较也失效，重新读取权威会话和硬件状态。若接口没有快照或身份字段，需要在接口设计阶段解决歧义。

### 结束时按当前意图恢复

先确认权威控制器已经允许释放、硬件已归还资源，再按当前用户和当前业务重算。进入 E7 前的快照只能解释历史。

假设 E7 期间 A1 已在手机端结束，用户又主动暂停 B。结束后既不应重新拉起 A1 的 SCO，也不应给 B 发 Play。若仍有受保护的回呼等待阶段，要按实际控制器契约限制资源恢复。不能把一次网络断开当成全部保护期结束。回呼也不能仅凭陌生来电号码判定。

## 7.4 在隔离台架上检验两个方向

### 在隔离环境中验证两端

使用批准的隔离网络、车辆信号模拟器、通信单元测试模式和接警模拟器，先核实测试环境没有通往公共紧急服务的路由。没有这些条件时使用离线报文和状态回放。

每个用例保存触发输入、控制器会话、数据对象、模拟接警端解码、确认、两端测试音及释放记录。分别覆盖自动与手动触发、过期位置、数据失败而语音成立、语音失败而数据成功及重新请求。课堂回放能验证状态处理，无法代替射频、车辆碰撞后存活性、法规符合性或整车认证测试。

### 把故障放在所有权变化的两侧

把故障注入放在所有权变化前后各一次，并同时观察正向可用和反向隔离。下面各例都只用于隔离台架。

- A1 正在建立 SCO 时触发 E7，随后才收到 A1 连接成功。验证旧成功不能重新抢麦。
- E7 切换期间 B 来电，用户按下旧页面接听键。验证不出现未经允许的跨设备终止或错误接听。
- E7 活动时 Android 音频服务重启。验证权威会话不丢、路由恢复遵守实际硬件状态。
- 仅下行正常，上行被模拟静音。验证诊断不会把焦点成功当作双向成功。
- E7 结束回执延迟到 E8 之后。验证 E8 资源仍被保护，旧媒体任务不会恢复。

每条都要留存输入、权威状态、资源命令、硬件确认和两端听感。通过这些用例只能说明相应场景的观察结果，不能外推成全市场符合性结论。

---

← [06-通讯录消息与外设](06-通讯录消息与外设.md) · [系列目录](README.md) · [08-BLE与低功耗音频](08-BLE与低功耗音频.md) →
