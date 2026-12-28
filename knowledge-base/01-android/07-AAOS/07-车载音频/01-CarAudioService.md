# 第 30 章　CarAudioService

[上一章](../06-座舱多屏/03-导航焦点.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-音频联调.md)

## 第1节　音区、上下文与设备

**Q1: [learning] CarAudioService 在 Android 音频链路中负责什么？**

CarAudioService 把车辆的音区、用途和音量组转换成 Android 音频策略。常规混音播放仍由 AudioFlinger 处理音频数据，AudioPolicyService 负责选择输出。

1. audio_policy_configuration.xml 定义音频设备端口、格式和可用路由。
2. car_audio_configuration.xml 描述各音区的用途如何分配到音量组和 bus。AAOS 13 优先读 /vendor/etc 下的配置，再查 /system/etc。
3. AudioControl HAL 连接车辆侧控制，例如外部焦点、设备衰减、静音和增益变化。它与承载音频流的 Audio HAL 分工不同。

bus 是软件可见的输出端点。要确认实际扬声器，还要查车型的 HAL、功放与声道映射。

**Q2: [learning] 如何按 AudioControl HAL 版本判断车载控制能力？**

先确认 CarService 实际使用的接口与版本。HIDL 2.0 和 AIDL 2.0 的版本号相同，支持的控制能力不同。

1. **HIDL 1.0**：提供 fade 与 balance 控制。它没有 HIDL 2.0 新增的车外焦点请求接口。
2. **HIDL 2.0**：提供 HAL 发起焦点请求的 IFocusListener 和焦点状态通知。它不提供 Android 13 CarService 可用的设备 duck/mute 通知。AudioControlWrapperV2 对这两个调用抛出 UnsupportedOperationException。
3. **AIDL 1.0**：承接 HIDL 2.0 的焦点接口，并提供 AIDL 形式的设备 duck/mute 通知。要启用车载 duck 或音量组 mute，除资源开关外，AIDL HAL 还必须实现相应回调。
4. **AIDL 2.0（Android 13）**：增加带 PlaybackTrackMetadata 的焦点请求，以及音频设备增益变化回调。未实现新方法的 HAL 不能提供这些新增信息或增益同步能力。

接口存在只表明系统可以发送相应请求。还要检查车型 HAL 是否实现回调，以及 DSP 或功放是否实际执行。依据为 AOSP《Audio control HAL》和 AAOS 13 AudioControlWrapperV2。

**Q3: [learning] 如何读懂 AAOS 13 的车载音频配置？**

按音区 → 音量组 → 输出设备 → 音频用途读取 car_audio_configuration.xml。先确定在哪个音区播放，再查哪组音量控制目标设备。

1. **音区**：isPrimary 标记主音区，版本 2 可用 audioZoneId 和 occupantZoneId 建立音区与乘员区的对应关系。
2. **音量组**：每组包含一台或多台设备。用户调节组音量时，组内设备共同接收增益调整。
3. **设备**：address 对应音频策略中声明的 bus，设备下的 context 决定它承载的声音用途。

例如导航和媒体可以分组独立调节，也可以共享一组。组数由车型决定。AAOS 13 的 CarAudioZonesHelper 支持配置版本 1 和 2，不能直接加载版本 3。

**Q4: [learning] CarAudioContext 如何将 usage 归类？**

AAOS 13 的 CarAudioContext.getContextForUsage() 把播放器声明的用途归为车机策略使用的类别。INVALID 是无效值，不能把它算作一种正常播放用途。

1. `USAGE_MEDIA`、`USAGE_GAME`、`USAGE_UNKNOWN` → `MUSIC`。
2. `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` → `NAVIGATION`。
3. `USAGE_ASSISTANCE_SONIFICATION` → `SYSTEM_SOUND`。
4. `USAGE_NOTIFICATION` 及部分通知子类型 → `NOTIFICATION`。
5. `USAGE_VOICE_COMMUNICATION` → `CALL`。

路由按音区和类别选择 bus，音量由设备所在组控制，焦点由持有者与请求者的类别共同决定。导航误用 USAGE_MEDIA 可能被当作音乐处理。两类声音能否独立调音量，还取决于是否分组。

来源：[AAOS 13 CarAudioContext](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioContext.java)、[车机音频配置](https://source.android.com/docs/automotive/audio/audio-policy-configuration)。

## 第2节　配置校验与版本迁移

**Q5: [learning] 哪些配置错误会导致 AAOS 13 音区校验失败？**

CarAudioZonesValidator 先检查音区与组内用途，再检查跨区设备地址和主音区输入。任一检查失败都可能阻止车载音频服务完成初始化。

1. 至少定义一个音区，并能找到主音区。
2. 每区音量组要覆盖全部要求的 context。同一 context 或设备地址不能重复分配给多个组。
3. 输出设备地址不能在多个音区重复出现。
4. 主音区必须包含至少一个 TYPE_BUILTIN_MIC 输入，仅配置其他类型的输入设备不够。

依据为 AAOS 13 CarAudioZonesValidator.validate() 和 CarAudioZone.validateVolumeGroups()。通过校验只证明配置结构满足要求，仍需确认设备实际可用。

**Q6: [learning] 从 AAOS 13 升级到 14 时要核对哪些音区能力？**

重点检查音区配置、跨区镜像和主音区媒体焦点限制。系统版本支持某项能力，不代表目标车型已启用。

1. **version 3 配置**：Android 14 的 car_audio_configuration.xml version 3 支持 OEM-defined contexts 与非主音区动态配置。
2. **音频镜像**：Android 14 加入 audio mirroring 配置和 API，可按支持的车载路由把一个区域的音频复制到其他设备/区域。
3. **主区媒体焦点唯一持有者**：该限制从 Android 14 起提供。Android 13 可出现多个主区媒体持焦者，不能把这种差异直接判成缺陷。

升级前后应对比实际加载的车载音频配置与焦点记录，并验证 HAL 是否支持目标路由。依据为 AOSP《Car audio configuration》《Audio focus》和《Multi-zone audio routing》。

## 第3节　路由与乘员映射

**Q7: [learning] CarAudioService 怎样把 context 路由到 bus？**

路由分成端点声明和运行时匹配两步。XML 声明哪些 bus 存在，CarAudioService 再为每台 bus 创建 AudioMix 规则。

1. **声明 bus**：audio_policy_configuration.xml 将 bus 声明为 BUS 类型 devicePort，使其成为 AudioPolicy 可选择的端点。car_audio_configuration.xml 再把 context 归属到该 bus。
2. **构造 AudioMix**：CarAudioDynamicRouting 将 bus 承载的各 context 对应 usage 加入 `RULE_MATCH_ATTRIBUTE_USAGE` 规则，设置 `ROUTE_FLAG_RENDER`，并把 AudioMix 注册到 AudioPolicy。
3. **运行时匹配**：AudioPolicyService 根据流的 AudioAttributes 匹配规则，再把流路由到对应 bus。

某用途未走预期 bus 时，分别核对 context-to-bus 配置、bus 是否在 Audio HAL 配置中声明且连接，以及 CarAudioService 实际加载的是哪份配置。路径查找优先 `/vendor`，之后才回退到 `/system`。

例如 AAOS 13 默认将 `USAGE_ASSISTANCE_SONIFICATION` 映射为 `SYSTEM_SOUND`，再按该区的配置选 bus。若焦点显示系统音却从媒体 bus 出声，还要比较焦点请求和播放器实际使用的 AudioAttributes。

**Q8: [learning] 指定焦点音区后，播放流会自动切换音区吗？**

不会。AAOS 13 的 CarZonesAudioFocus 按音区独立裁决，播放器的实际输出由音频策略及用户或 UID 的路由归属决定。

1. **焦点**：请求可通过 AUDIOFOCUS_EXTRA_REQUEST_ZONE_ID 选择目标音区的焦点管理器。不同区的请求通常不相互争抢。
2. **播放**：CarAudioService 可以通过乘员区映射或 UID 绑定影响播放归属。焦点请求中的音区参数不会改写这些绑定。

例如副驾视频可以在副驾区获焦，但若播放 UID 仍关联主区，声音仍可能从主区输出。同一应用跨区播放时要分别处理焦点和路由。

来源：[AAOS 多区焦点](https://source.android.com/docs/automotive/audio/audio-focus)、[多区路由](https://source.android.com/docs/automotive/audio/audio-multizone-routing)、[AAOS 13 CarZonesAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarZonesAudioFocus.java)。

**Q9: [learning] “音源在副驾屏，却从主驾扬声器出声”应按什么顺序查？**

先验证流到底进了哪个音区和 bus，再查物理扬声器映射。显示屏位置只是线索，不是路由证据。

1. **应用层**：记录播放器 AudioAttributes、调用进程 UID/user、焦点请求 zone、播放器创建与开始时间。
2. **CarService**：确认 occupant zone 到 audio zone 的绑定、UID/user affinity、该区的 context→bus 与音量组。
3. **AudioPolicy**：确认活动 playback 的 usage、命中的 AudioMix、选中的 bus 地址。
4. **AudioFlinger/HAL**：确认对应输出线程在写数据、HAL 打开的 bus 与实际功放通道一致。
5. **实车**：按车上声道逐个试听或测量。错误可能是功放通道线束/映射，而非 Android 焦点。

来源：[AAOS 多音区路由](https://source.android.com/docs/automotive/audio/audio-multizone-routing)、[车机音频配置](https://source.android.com/docs/automotive/audio/audio-policy-configuration)。

## 第4节　音量组与按键

**Q10: [learning] 音量组索引如何换算成设备增益？**

AAOS 13 先用音量组的最小增益和步长计算目标增益，再由组内每台设备按自身范围限幅。索引 0 对应组的最小增益，不等于 0 毫贝。

1. CarAudioManager.setGroupVolume() 指定音区、组和索引。CarVolumeGroup 要求同组设备的步长一致。
2. getGainForIndex() 计算目标增益，单位为毫贝。若组最小增益为 −6000、步长为 100，索引 20 对应 −4000。
3. CarAudioDeviceInfo.setCurrentGain() 将结果限制在设备最小值与最大值之间，再调用 AudioManagerHelper.setAudioDeviceGain() 设置端口增益。

例如某设备最低只支持 −3000 毫贝，收到 −4000 的目标值时实际下发 −3000。滑条变化但响度不变时，应核对端口范围、限幅和 HAL 执行结果。

**Q11: [learning] AAOS 13 的物理音量键如何选择音量组？**

AOSP 参考实现的 CarAudioPolicyVolumeCallback 处理主音区的调节请求。目标组取决于当前建议调节的音频用途，并非固定为媒体组。

1. onVolumeAdjustment() 收到增大、减小或静音操作。
2. getSuggestedAudioContextForPrimaryZone() 根据主音区活动声音选择用途。
3. getVolumeGroupIdForAudioContext() 找到目标组，再执行相应操作。

导航播报期间若按键改了导航音量，先查当时选中的用途。副驾独立按键是否采用相同路径，需核对车型实现。

**Q12: [learning] 音量组静音、调到最低与全局静音有何区别？**

三者分别改变组静音状态、组增益索引和全局静音状态。判断恢复时能否回到原响度，先看改变的是哪一项。

1. **音量组静音**：保留原索引，通过 AudioControl HAL 的 onDevicesToMuteChange 通知对应设备。解除静音后可以恢复原增益。
2. **调到最低**：把组索引改为 0，对应设备配置的最小增益。恢复原音量需要重新调节索引。
3. **全局静音**：master mute 不按音区分组，排查整车无声时要单独检查。

AAOS 13 默认关闭 audioUseCarVolumeGroupMuting，使用全局静音。启用组静音需支持设备静音通知的 AIDL HAL，且 audioVolumeAdjustmentContextsVersion 必须为 2。AOSP 默认值为 2，若改为 1 并开启组静音，CarAudioService 会拒绝该配置。

## 第5节　焦点并发与压低

**Q13: [learning] CONCURRENT 为何仍可能让原持焦者失焦？**

矩阵值只给出 context 之间允许的基本关系，CarAudioFocus 还要读新请求的 gain hint 和旧持有者的 duck 偏好。AAOS 13 的 FocusInteraction 在 `CONCURRENT` 单元格中，只有新请求 MAY_DUCK、旧持有者未设置“duck 时暂停”、也未要求车机 duck 事件时才保持双持焦。否则把旧持有者列入 losers，后续按新请求类型分发 loss。

1. **新请求 MAY_DUCK，旧媒体允许系统 duck**：双方持焦。媒体可能没有焦点回调，HAL 可单独降低媒体 bus。
2. **新请求 TRANSIENT**：虽然矩阵容许并发，但它不允许旧声音以 duck 形式继续，旧持有者会暂时失焦。
3. **新请求 GAIN**：旧持有者可能永久失焦。长媒体之间相互取代通常需要这种语义。
4. **旧媒体选择 duck 时暂停或收 duck 事件**：它会收到 loss，不应再推断为“同时持焦”。

来源：[AAOS 13 FocusInteraction](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)、[AAOS 焦点并发条件](https://source.android.com/docs/automotive/audio/audio-focus)。

**Q14: [learning] 多个持焦者同时存在时如何裁决新请求？**

CarAudioFocus 汇总同一音区内的交互结果。只与其中一个持焦者兼容，不能保证新请求获准。

1. 先确认新请求的 context、gain 和是否允许延迟，识别相同 clientId 的替换请求。
2. 以现有持焦者为行、新请求为列逐一查矩阵。AAOS 13 还会检查暂时失焦、等待恢复的请求。
3. 出现不可延迟的拒绝时返回失败。符合延迟条件时请求可进入等待，收到授予前不能按已获焦开始播放。
4. 授予时根据独占或并发关系及各方的 duck 选项，确定哪些旧持焦者需要接收失焦通知。

例如音乐允许点击声并发，通话却可能拒绝它。仅查看音乐与点击声的矩阵项会漏掉通话限制。

来源：[AAOS 焦点说明](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 13 CarAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)。

**Q15: [learning] 车外系统（雷达、ECU）的声音怎样进入 Android 焦点裁决？**

HalAudioFocus 将车外声音源的焦点请求转换为 Android AudioManager 请求，CarAudioFocus 因而可以用与应用相同的 context 矩阵裁决。车外请求也带 zoneId，所以会受音区隔离约束。

1. **请求入口**：AudioControl HAL 通过 IFocusListener 回调 `requestAudioFocus(usage, zoneId, focusGain)`，表达车外声音的用途、目标 zone 和焦点类型。
2. **Android 侧记账**：CarService 的 HalAudioFocus 按 zone 与 usage 跟踪 HAL 请求，并用 AudioFocusRequest 向 AudioManager 发起请求。
3. **结果回传**：裁决变化经 `onAudioFocusChange(usage, zoneId, status)` 通知 AudioControl HAL。
4. **排查含义**：倒车提示、转向灯音等车外声音可能成为应用失焦的来源。检查请求是否使用正确 zoneId，避免车外音源抢占错误音区。

**Q16: [learning] CarDucking 如何选择需要临时降低音量的设备？**

AAOS 13 的 CarDucking 在焦点变化后按音区计算需要临时衰减和恢复的设备地址。AudioControl HAL 将这些请求交给车型音频系统执行。

1. CarDuckingUtils 根据当前持焦用途计算应受压低的用途。MUSIC 和 ANNOUNCEMENT 默认不主动压低其他用途。
2. 将用途映射到 bus。若某个 bus 上还有必须保持原音量的持焦用途，应从衰减集合中排除该地址。
3. audioUseHalDuckingSignals 在 AOSP 参考配置中默认开启。关闭时不发送 onDevicesToDuckChange，开启后仍需支持该回调的 AIDL HAL。

排查时分别检查持焦集合、DuckingInfo 的目标地址和功放的实际增益。设备衰减与应用收到焦点回调后自行暂停是两条路径。

**Q17: [learning] 导航和音乐共用扬声器时，怎样只压低音乐？**

关键是两路信号在施加衰减时能否分开控制。即使最终使用同一只扬声器，在混合前保留独立增益也可以只压低音乐。

1. **共用混合输出**：AudioFlinger 已把两路信号混成一路 PCM 时，降低整条 bus 会同时影响导航。此时应在混合之前调节媒体增益。
2. **独立 bus**：让媒体与导航先分别到达 HAL 或 DSP，单独降低媒体增益后再混合。需要确认设备地址确实对应可独立控制的通道。

验收时同时播放稳定的媒体与导航提示，分别测量两者的电平变化。仅确认焦点授予或设备地址不同，无法证明衰减效果。

来源：[AAOS 音量组与 duck](https://source.android.com/docs/automotive/audio/volume-management)、[AAOS 13 CarDuckingUtils](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarDuckingUtils.java)、[车机音频配置](https://source.android.com/docs/automotive/audio/audio-policy-configuration)。

## 第6节　短音效与混音

**Q18: [learning] 车机短音效如何选择 AudioAttributes 用途？**

按声音的业务含义选择 usage，再决定焦点策略与播放器。即便时长同为 100 毫秒，触摸反馈和导航提示也可能走不同的路由与音量组。

1. **普通 UI 触摸反馈**：用 `USAGE_ASSISTANCE_SONIFICATION`，在 AAOS 13 默认 CarAudioContext 中归为 `SYSTEM_SOUND`。优先考虑系统已有的 `AudioManager.playSoundEffect()` 或 View 的系统反馈能力，尊重用户的音效设置。自定义音效才另选 SoundPool 等播放器。
2. **导航语音或路线提示**：用 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`，归为 `NAVIGATION`。它要和媒体并发还是让媒体暂停，取决于焦点请求、媒体持有者的选择和车机策略。
3. **媒体内容或音乐**：用 `USAGE_MEDIA`，归为 `MUSIC`，通常为持续播放申请 `AUDIOFOCUS_GAIN`。
4. **安全、紧急声音**：须由有权限的系统/车厂组件按对应 system usage 与产品安全设计接入。不能把普通点击声伪装成高优先级音频来抢占。

来源：[AudioAttributes API](https://developer.android.com/reference/android/media/AudioAttributes)、[AAOS 音频配置中的 usage→context 表](https://source.android.com/docs/automotive/audio/audio-policy-configuration)、[AAOS 13 CarAudioContext 源码](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioContext.java)。

**Q19: [learning] 点击音效与音乐“混声、压低、暂停、拒绝”分别是哪层决定的？**

四个结果是不同阶段的判断，不能只凭一个 focus 返回值推断最终听感。

1. **焦点裁决**：如果音效申请焦点，CarAudioFocus 在目标音区以当前持焦 context 为行、音效 context 为列查 FocusInteraction 矩阵。它可授予并发、使旧持有者丢焦、拒绝请求或延迟授予。没申请焦点的声音不参加这次裁决。焦点并非阻止 PCM 出声的硬门禁。
2. **应用响应**：旧持有者收到 loss 后应暂停、停止或按规则降音量。`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` 仅表达允许对方继续以较低音量播放，不保证车机一定混声。
3. **路由与混音**：两条流若去同一个 Android 输出，由 AudioFlinger 混合成一条输出。若去不同 bus，可由 HAL/DSP 在混音前分别控制增益，也可能分配到不同扬声器。
4. **设备增益**：AAOS 可把待 duck 的 bus 地址交给 AudioControl HAL。HAL 的实际衰减量、渐变和扬声器布局由车型实现决定。只看焦点成功无法证明用户听到了音效。

来源：[AAOS 焦点交互与并发条件](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 音量与 ducking](https://source.android.com/docs/automotive/audio/volume-management)、[AAOS 13 焦点矩阵源码](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)。

**Q20: [learning] 系统点击音为什么通常不会抢走音乐焦点？**

AAOS 13 的 AudioManager.playSoundEffect() 经 AudioService 交给 SoundEffectsHelper 播放。该路径不会为每次点击单独申请焦点，因此通常不会触发新的焦点裁决。

1. **系统反馈**使用 USAGE_ASSISTANCE_SONIFICATION，受系统音效设置、路由和音量影响。听到点击声不代表 SYSTEM_SOUND 获得了焦点。
2. **自定义点击声**若主动申请焦点，才要检查 MUSIC → SYSTEM_SOUND 的交互。默认矩阵允许并发，但还要看新请求是否允许 duck、媒体的失焦偏好和同区其他持焦者。
3. **实际衰减**取决于持焦集合和设备映射。普通系统点击声不会仅凭这次播放就触发焦点驱动的设备衰减。

来源：[AAOS 13 FocusInteraction](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)、[AAOS 13 CarAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)、[Android 13 SoundEffectsHelper](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/services/core/java/com/android/server/audio/SoundEffectsHelper.java)、[AAOS 13 CarDuckingUtils](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarDuckingUtils.java)、[音量与 ducking 建议](https://source.android.com/docs/automotive/audio/volume-management)。

**Q21: [learning] 为什么“焦点授予”仍可能无声，“焦点失败”却可能听见声？**

焦点是协作式控制协议，不是音频数据的硬开关。授予表示系统允许逻辑声音开始，但播放器可能未加载、数据未写入、路由落错音区、音量组静音、HAL 未输出。失败后若应用违约继续调用 play，也可能有 PCM 送进混音器。车机应以焦点结果控制应用行为，但安全关键的声音不能仅靠其他应用自觉遵守焦点来保证可听。

定位时沿信号链逐层取证：

1. **焦点状态**：记录请求结果、当前持焦者和失焦回调，确认应用是否遵守裁决。
2. **播放器状态**：确认音源已加载、播放器处于播放态，并实际提交了 PCM 或外部音频数据。
3. **路由状态**：确认策略把流送到预期音区、bus 和输出设备。
4. **设备增益**：核对音量组、静音状态、ducking 增益和 HAL/DSP 控制结果。
5. **声学结果**：在最终扬声器侧测量输出，确认故障是否发生在软件路径之后。

来源：[AAOS 音频焦点文档的非强制边界](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 音频概览](https://source.android.com/docs/automotive/audio)。

## 第7节　音源识别与收音机

**Q22: [learning] 当前音源为何不等于焦点持有者？**

界面音源通常指用户选中的媒体内容提供者，例如蓝牙音乐、广播、USB 音乐或在线播放应用。焦点持有者指此刻获准主导某段声音的逻辑请求。导航、通话、点击音可临时持焦，却不应改写用户选中的媒体来源。媒体应用还可能已被选中但暂停或因通话未获焦点。

1. **媒体源选择**：由车机媒体体验层及 MediaSession/媒体应用管理“当前浏览/播放哪个来源”，用于媒体界面与媒体按键目标。
2. **音频焦点**：由 AudioManager 请求、CarAudioFocus 裁决“谁可在何时发声”，可能同区多名并发持焦。
3. **活动播放**：由播放器状态与实际 PCM 数据决定。已持焦不等于正在输出。无焦点的违约应用也可能仍有音轨。

排查“音源显示蓝牙，喇叭却在播导航”时应分别记录媒体源、焦点持有者与活动 playback，不要把三种状态压成一个布尔。来源：[AAOS 音频概览](https://source.android.com/docs/automotive/audio)、[AAOS 媒体命令与 CarMediaService](https://source.android.com/docs/automotive/voice/voice_interaction_guide/fulfilling_commands)、[AAOS 音频焦点](https://source.android.com/docs/automotive/audio/audio-focus)。

让导航短暂插播并保持媒体会话。分别记录界面选中的媒体源、该音区焦点栈和当前活跃播放器，检查导航结束后媒体是否按策略恢复。

**Q23: [learning] FM 收音机如何在硬件混音时参与 Android 音频焦点？**

外部媒体可以在车载硬件中直接混音，由 Android 应用代表它申请焦点、提供媒体会话并响应媒体键。音频样本无需为了申请焦点而进入 AudioFlinger。

1. **系统路由**：调谐器输入可通过 HwAudioSource 或音频 patch 连接到输出，前提是音频策略和 HAL 支持该连接。
2. **硬件混音**：应用应把焦点变化传递给实际控制调谐器的组件，验证暂停或衰减真正生效。只更新界面状态不会改变硬件声音。
3. **请求归属**：若车辆侧已有独立的 HAL 焦点请求机制，应明确每个音源由谁申请和释放，避免同一音源重复持焦。

来源：[AAOS 音频概览的外部媒体源建议](https://source.android.com/docs/automotive/audio)、[AAOS 连接输入设备与 HwAudioSource](https://source.android.com/docs/automotive/audio/optional-player)、[AudioControl HAL 外部焦点](https://source.android.com/docs/automotive/audio/audio-control-hal)。
