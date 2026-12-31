# 08 从广播中的设备名到 GATT 通知和 LE Audio

模拟设备 CAR1 广播电池服务，车机连接后要看到电量从 75% 降到 74%。这一个字节会经过广播过滤、连接注册、属性发现、订阅和回调。掌握了这些层次，再把应用数据换成低功耗音频的控制信息，观察声音为何还要单独的等时通道。

## 8.1 找到设备并建立可用的连接

### 谁广播，谁发起，谁提供数据

把“谁发起连接”和“谁保存数据”分别写在两张纸上。同一个设备可以在两张纸上占据不同位置。通用访问规范 GAP（Generic Access Profile）描述发现和连接角色，GATT 描述谁提供属性、谁访问属性。车机可以在一条连接上做中心设备兼属性客户端，在其他场景又提供自己的服务。

以轮胎状态模拟器为例，它只广播压力值时，车机做观察者即可。若还需读取历史或配置上报周期，模拟器可使用可连接广播，车机作为中心设备发起连接，随后以 GATT 客户端访问模拟器的属性表。连接由谁发起并不强制决定谁能提供属性。

蓝牙低功耗 BLE（Bluetooth Low Energy）不要求每次交换都连接。选择时问数据是否面向多个观察者、是否需要确认和访问控制、能否承受丢失一次更新。公开广播不适合承载敏感身份或授权指令。

### 逐字节拆开一条广播

逐个读取长度、类型和值。长度包含类型和数据，不包含长度字节自身。先确认服务标识是否真的出现在扫描能拿到的记录中。

```text
02 01 06 | 03 03 0F 18 | 05 09 43 41 52 31
```

第一项长度 2，类型 01 为标志，06 表示通用可发现及不支持 BR/EDR 两个位。第二项长度 3，类型 03 为完整的 16 位服务 UUID 列表，小端 `0F 18` 表示电池服务 `0x180F`。第三项长度 5，类型 09 是完整本地名称，四字节是 CAR1。若最后一项长度写为 6 而不足 6 字节，应把它记为截断或格式异常，不能越界读取。

传统广播的广播数据和扫描响应各有最多 31 字节的空间。名称可能放在扫描响应里，只有主动扫描并收到响应才有机会补全。扩展广播要看主广播指向的次级数据、控制器能力与扫描设置。连接后发现电池服务，也不保证广播里列出了它。先在授权测试环境用宽过滤对照原始记录，再逐项恢复过滤条件。

### 扫描结果穿过系统过滤器

按硬件接收、系统分发、应用过滤和进程存活四层排查。不同扫描器的权限、物理层、主动扫描和批处理设置必须对齐。

在 Android 13 查 BluetoothLeScanner、GattService 和 ScanManager。记录 startScan 使用的回调实例、过滤项、扫描模式、报告延迟和 onScanFailed。系统侧看客户端是否注册、控制器是否配置扫描以及 [GattService.onScanResult](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#1758) 是否收到对应地址类型和数据。系统收到后仍要经过权限、过滤与回调分发。

扫描窗口 30 毫秒、周期 100 毫秒，理论监听占空比是 30%。它不等于一次广播被发现的概率，还取决于信道轮转、时序、碰撞与控制器调度。若仅锁屏后失效，检查是否无过滤扫描、进程是否存活以及是否需要基于 PendingIntent 的发现。找到目标后停止本次扫描，设置总时限，避免页面每次恢复都叠加扫描。

### 从扫描注册号到应用主线程

在使用 ScanCallback 的这条路径上，[onScannerRegistered](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/le/BluetoothLeScanner.java#498) 先拿到 scannerId，再将编号、设置与过滤条件一起交给服务端。[系统扫描入口](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#1758) 把地址类型、物理层和原始数据组合成结果，检查各客户端的可见范围。结果回到 [应用侧包装对象](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/le/BluetoothLeScanner.java#535) 后，代码再次检查扫描编号是否还有效，然后才通过 Handler 调用业务回调。

设页面离开时停止第 1 次扫描，立刻进入页面开始第 2 次。第 1 次已经投递到 Handler 的结果可能比第 2 次注册更晚执行。此时仅按 MAC 地址去重仍会把旧结果画进新列表。把本轮 UI 请求标识和扫描包装对象绑定，能在消费结果时识别这类迟到任务。这个编号只约束应用展示，不会改变系统已经安排的无线扫描。

### 从注册客户端到发现服务

返回 BluetoothGatt 只代表获得客户端对象。随后等待连接成功、服务发现成功、目标属性与权限匹配，必要时再完成订阅和业务握手。

```text
注册客户端 → onClientRegistered(clientIf)
 → clientConnect → onConnected(clientIf, connId, status, address)
 → 应用 onConnectionStateChange
 → discoverServices → onSearchCompleted → 应用 onServicesDiscovered
 → 读取或订阅 → 首个有效业务样本
```

clientIf 标识注册客户端，connId 标识具体连接上下文，两者都不能替代控制器连接句柄。检查回调 status 以及 newState。仅凭 STATE_CONNECTED 之外的单一字段推进流程会掩盖错误。若同一设备还有其他客户端，共享底层链路时关闭一个客户端未必对应立即发生的空口断开。

autoConnect 为 false 表达直接连接意图，true 用于设备可用时自动连接的场景。它无法保证进程死亡后对象仍存活。生命周期结束时取消业务任务、按需 disconnect 并 close，旧 BluetoothGatt 回调与当前实例不符应丢弃。进程重建后按业务需要重新发现和连接。

在 [应用侧注册回调](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#185) 看 clientIf 被保存的位置。之前传给 connectGatt 的意图要到注册回调才继续交给服务。再打开 [系统侧 onConnected](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#2003)，服务把 connId 和设备记录联系起来，应用收到的 [onClientConnectionState](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#282) 仍然按客户端和地址交付。一旦把客户端号误当成连接句柄，越过这一层后就再也对不上 HCI 抓包。

### 连接参数如何影响第一笔读数

连接间隔决定常规交换机会，外围设备延迟允许在一定条件下跳过连接事件，监督超时限制长期未收到有效包的等待。实际参数由双方和控制器共同决定。

以不使用连接子速率的常规 LE 链路为例，最大间隔 50 毫秒，外围延迟 4，监督超时需大于 `2 × (4 + 1) × 50 = 500` 毫秒，还要满足规范范围。若设为 500 毫秒，恰好相等仍不满足严格大于条件。允许跳过事件不代表每次有数据也必须等待五个周期。

比较请求值与连接更新完成事件。再记录首次读请求真正发送的时间，若请求在应用队列中等了 2 秒，缩短连接间隔无法解决这 2 秒。若已发而长时间无有效链路包，再查距离、共存、设备休眠与监督超时。

## 8.2 从属性地址找到电量变化

### 从电池服务找到值句柄

属性协议 ATT（Attribute Protocol）按句柄访问服务器的属性表，GATT 规定服务和特征如何组织。UUID 说明类型，句柄定位当前数据库里的具体属性。

| 句柄 | 属性类型 | 教学值 |
|---|---|---|
| `0x0010` | `0x2800` 主服务声明 | `0x180F` 电池服务 |
| `0x0011` | `0x2803` 特征声明 | 可读、可通知，值句柄 `0x0012` |
| `0x0012` | `0x2A19` 电量值 | `0x4B` 即 75% |
| `0x0013` | `0x2902` 客户端特征配置 | `00 00` 未订阅 |

读取 0x0011 得到的是声明，真正电量在 0x0012。服务器可以有多个同类型服务实例。仅按 UUID 取第一个特征在多传感器设备上可能连错实例。定位时记录服务实例、特征实例和属性句柄。属性声明可写也仍可能要求加密、鉴权或业务授权。

### 同时建立本地和远端订阅

Android 客户端需要建立本地回调关联，远端还需要启用当前客户端的通知或指示。两处都成功后仍要有触发数据变化的条件。

按上表，先请求本地通知路由，再向客户端特征配置描述符 CCCD（Client Characteristic Configuration Descriptor）写入小端 `01 00` 开启通知，支持指示时可用 `02 00` 开启指示。下列是 Android 13 接口级别 33 的提交函数，调用者已取得连接权限并完成发现。

```kotlin
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import java.util.UUID

fun startBatteryUpdates(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
    val notify = BluetoothGattCharacteristic.PROPERTY_NOTIFY
    if ((c.properties and notify) == 0) return false
    val id = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    val d = c.getDescriptor(id) ?: return false
    if (!g.setCharacteristicNotification(c, true)) return false
    val result = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
    if (result == BluetoothStatusCodes.SUCCESS) return true
    g.setCharacteristicNotification(c, false)
    return false
}
```

该函数返回 true 只表示提交。调用方还要核对同一会话的 onDescriptorWrite 和 GATT_SUCCESS，失败时撤销本地注册并处理重试。最后改变模拟电量，观察 onCharacteristicChanged。Notification 没有 ATT 层确认，Indication 需要确认。两者都无法证明应用已持久化样本。

### 用三个 ATT 包验证一次变化

先核对写入句柄和配置值，再追远端返回与特征值句柄。以下从 ATT 操作码开始，不含 L2CAP 头。

```text
客户端 → 服务端   12 13 00 01 00
服务端 → 客户端   13
服务端 → 客户端   1B 12 00 4A
```

第一行 12 是写请求，13 00 指向描述符，01 00 表示通知。第二行 13 是写响应。第三行 1B 是通知，12 00 指向值句柄，4A 是 74%。同样的字节 13 在不同位置分别表示句柄低字节和操作码。若线上已见第三行而应用没有回调，查 [GattService.onNotify](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#2308)、本地注册、权限和对象代次。若远端回了错误响应，先解码失败请求、句柄及错误原因。

### 追踪同一个 0x0012，直到应用读到 74

先看发出去的配置。[setCharacteristicNotification](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#1690) 交给系统的是特征实例对应的值句柄 0x0012。[writeDescriptor](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#1539) 传的是描述符实例 0x0013。两个调用参数不同，因为本机要订阅未来从哪一个值句柄到来的数据，远端要知道写入哪一个配置项。把两者写成同一个 handle，抓包仍可能有写操作，却永远等不到目标通知。

[服务端 writeDescriptor](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#3698) 用 clientIf 和设备地址找到 connId，再检查句柄与权限。找不到连接时可立即返回 ERROR_DEVICE_NOT_CONNECTED。找到以后调用 gattClientWriteDescriptorNative，接下来的 SUCCESS 只确认本次提交。对端的写响应回来，框架还要在 [onDescriptorWrite](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#594) 核对地址、解除忙状态，并根据结果判断是否涉及更高的鉴权要求。只有完成这次配置，模拟电量变化才是一次有效的订阅测试。

现在进入返回方向。[原生通知解析](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/system/stack/gatt/gatt_cl.cc#628) 先检查长度，再从小端数据中取出两字节属性句柄。[GattService.onNotify](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java#2308) 按连接上下文找到应用回调并检查权限。进入 [应用进程的 onNotify](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java#507) 时，框架再次核对设备地址，再用句柄反查本轮发现得到的特征对象。这个对象不存在时会直接返回，应用甚至收不到一次“通知失败”的回调。

```text
1B 12 00 4A → 操作码 1B、值句柄 0012、值数组 [4A]
            → 本次连接的特征对象 2A19
            → onCharacteristicChanged(gatt, characteristic, value)
            → value[0] 转成无符号整数 74
```

若连续两次回调之间应用把工作交给另一线程，保留这次回调携带的值快照。稍后再读共享特征对象的当前值，可能已经是下一次变化。用 74、73 两次相邻更新，就能检验记录系统是否把两次样本都写成了 73。

## 8.3 让读写跨过长包、超时和升级

### 从单字节读数扩展到长数据

最大传输单元 MTU（Maximum Transmission Unit）限制单个 ATT 协议数据单元大小。链路层数据长度、物理层速率、连接事件预算、确认方式和应用流控还在影响实际吞吐。

普通写请求、写命令或通知的头包含 1 字节操作码和 2 字节句柄。ATT MTU 为 23 时，单次常见可用值为 20 字节。为 247 时是 244 字节。传 500 字节的自定义分片流，不计业务头时分别至少 25 片和 3 片。读响应和准备写的头长度不同，不能统一减三。属性值还受协议长度上限及服务定义约束。

Android 14 起，BluetoothGatt.requestMtu 文档说明栈在首个 GATT 客户端发起请求时请求 517，并忽略后续相应请求。最终以协商结果和 onMtuChanged 为准。即使 MTU 达到 517，单一属性值仍受 512 字节上限约束。用实际传输的有效字节除以首发到业务确认的时间，注明是否包含重传与队列等待。

### 给异步操作安排顺序

许多 Android GATT 操作是异步的，前一操作未结束时后一操作可能立即被拒。用每个会话的串行队列记录提交结果和预期回调，可以区分未发出与发出后未完成。

```text
队首 read(X) → 提交成功 → 等 onCharacteristicRead(X)
收到 notify(Y) → 分发样本，队首不动
收到 read(X) 成功 → 出队 → 提交 write(Z)
write(Z) 立即失败 → 本地处理，不能等待不存在的回调
```

每项保存会话代次、操作类型、属性实例、截止时间和幂等性。超时时先判断能否区分同一属性的迟到回调。无法区分就使旧会话失效，再按设计恢复。无响应写没有 ATT 写响应，关键控制动作要由业务协议提供序号和回执。增强属性协议 EATT 可支持多个承载，但不能据此假设应用接口允许任意并发。

### 固件升级后重新识别属性

先确定失败回调和阶段。通用状态值无法直接定位根因。升级后重点比较数据库变化、服务发现结果与实际访问句柄。

若连接尚未完成，先看 LE 连接完成事件、状态和断开原因。若已连接但服务发现失败，查 ATT 请求和安全状态。若发现完成后持续访问失效句柄，检查服务端 Service Changed 指示、数据库哈希支持及客户端 onServiceChanged 处理。停止旧队列，重新发现并重新绑定属性。不要把反射调用隐藏缓存接口作为通用修复。

做两组对照。保持固件不变，仅重连，判断是否连接生命周期问题。保持配对关系不变，升级模拟器并移动值句柄，确认旧句柄不再被写入。每轮记录失败位置，禁止用无限循环重连覆盖首个错误。

### 把车机换到服务器一侧

服务端要按请求类型验证属性、权限、偏移和长度，必要时发送响应。分阶段准备写应当在执行确认前保持暂存。

用 BluetoothManager.openGattServer 建立服务端，addService 后等待 onServiceAdded，再按产品条件开始可连接广播。读取时依据 offset 返回剩余数据或相应错误。onCharacteristicWriteRequest 中区分 preparedWrite 与 responseNeeded。需要响应时用同一设备和 requestId 调用 sendResponse，不能无条件给无响应写补一个响应。

准备写按客户端隔离片段，检查范围和冲突，onExecuteWrite 决定提交或取消。CCCD 也要按客户端维护。用 A 订阅、B 未订阅做对照，再令 A 写到一半断开，确认 B 无法提交 A 的暂存内容。发送通知还要观察 onNotificationSent，避免无界排队。

## 8.4 从属性控制过渡到等时音频

### 从能力服务发现音频端点

LE Audio 把能力、流配置、通话控制、音量和等时音频拆到多项规范。经典 HFP 的 AT 与 SCO 诊断路径无法解释所有 LE 音频故障。

从基本音频规范 BAP（Basic Audio Profile）入手。已发布音频能力服务 PACS（Published Audio Capabilities Service）告诉对端有哪些能力和上下文。音频流控制服务 ASCS（Audio Stream Control Service）管理音频流端点 ASE（Audio Stream Endpoint）。音频载荷使用等时通道，常用低复杂度通信编解码器 LC3（Low Complexity Communication Codec）。

先确认车机和对端的真实角色、控制器等时能力、系统 Profile 开关和音频 HAL 支持。手机支持 LE 耳机不意味着车机具备作为手机通话接收端的完整能力。仅有 BLE 扫描能力更无法证明支持 LE Audio。

### 两只耳机接收一组单播音频

普通 LE 连接能承载控制交互，单播媒体还需要端点配置、等时流建立和正确的声道分配。左右两侧应分别验证。

沿成功路径找能力读取、Codec Configured、QoS Configured、Enabling 和 Streaming。服务质量 QoS（Quality of Service）配置涉及传输间隔、延迟和重传等约束。继续检查连接等时组 CIG（Connected Isochronous Group）与连接等时流 CIS（Connected Isochronous Stream）的建立事件、数据路径设置和两侧呈现延迟。

若两侧均到 Streaming 而只有左声，先核对左右位置标识、通道映射、对应流的数据计数和右侧实际播放。若只有左侧进入组，查协调设备集识别服务 CSIS（Coordinated Set Identification Service）及集合成员可用性。不要预设一只耳机一定对应一条固定方向的流。

### 一个组变成两条不同的音频路径

以 Android 13 的 LeAudioService 为例。[音频配置事件](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/le_audio/LeAudioService.java#1200) 携带组相关上下文，[组状态事件](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/le_audio/LeAudioService.java#1232) 报告当前组是否活动。沿 [updateActiveDevices](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/tags/android-13.0.0_r1/android/app/src/com/android/bluetooth/le_audio/LeAudioService.java#919) 往下读，服务用组中的设备作为代表，分别执行 updateActiveOutDevice 和 updateActiveInDevice。组是协调单位，输入和输出仍然有各自的切换条件。

尤其注意尾部的两个字段。任一路发生替换时都可能触发活动设备广播，广播附带的是 mActiveAudioOutDevice，方法最后返回的判断也只看活动输出是否为空。于是“收到活动设备广播且有输出设备”并不能替代麦克风验证。切换到通话时要再查输入上下文与输入端点。这里描述的是这个版本的组管理代码，具体车机是否提供相应角色仍应看实际构建。

### 多个听众同步到同一广播

广播接收端需要先发现广播、同步周期广播、解析广播配置，再同步目标等时流。它通常无需与每个听众建立点对点音频连接。

广播等时组 BIG（Broadcast Isochronous Group）容纳广播等时流 BIS（Broadcast Isochronous Stream）。例如多语言广播有两个子组，发现广播名称只能说明第一步成功。继续查接收端拿到的基础音频公告 BASE、目标语言子组、BIS 选择、同步状态和解码参数。受保护的广播还需合法取得相应广播码。

广播音频扫描服务 BASS（Broadcast Audio Scan Service）可让助手协助接收设备发现和选择来源。助手能列出节目、接收设备同步成功、扬声器实际有声是三个不同验收点。

### 通话状态和双向媒体的交点

通话控制规范 CCP（Call Control Profile）与电话承载服务 TBS（Telephone Bearer Service）负责呼叫相关控制，媒体控制和音量还有各自服务。语音仍要核对实际启用的输入输出端点。

用一次接听分三栏记录。控制栏写目标承载、通话索引、控制结果和状态变化。流栏写会话上下文、源与接收端点、CIS 和数据路径。音频栏写麦克风、音区、焦点与硬件电平。若只有下行，确认对端视角的源与接收方向是否读反，再查麦克风控制和本地静音。若设备实际回落到经典免提，应回到第 03 至 05 篇，不能用缺少 TBS 解释已经走 HFP 的电话。

依据见 Bluetooth SIG 的 LE Audio Specifications、BAP、PACS、ASCS、CCP 与 TBS。章节描述协议模型，不宣称 Android 13 车机已启用上述全部角色。

## 8.5 改变设备之间的关系

### 信标、数字钥匙与 Mesh 的边界

三类业务的目标分别涉及授权与接近性、广播观测和多节点消息转发。电话回连的“已连接”无法作为它们的完成条件。

信标看广播格式、过滤和观测时效。接收信号强度 RSSI（Received Signal Strength Indicator）会受遮挡、多径和天线方向影响，不能单独证明距离或身份。数字钥匙按授权方案分别核对设备注册、凭据有效性、受信测距和车辆决策，离线测试用模拟凭据与车辆状态。蓝牙 Mesh 则按节点入网、元素、模型绑定、发布订阅、转发与消息确认排查。普通 GATT 客户端能连代理节点也不代表目标模型已处理消息。

---

← [07-eCall整车链路](07-eCall整车链路.md) · [系列目录](README.md) · [09-现场诊断与回归](09-现场诊断与回归.md) →
