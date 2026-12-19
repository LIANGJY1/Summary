# 车机音频、路由与音源决策

> 合并车机音频、路由与音量组及音效与音源决策。

## 第一章 车机音频架构

**Q1: [learning] 车机音频架构比手机多了哪些车载层？AudioControl HAL 和 car_audio_configuration.xml 各负责什么？**

Android 仍由 AudioFlinger 承载播放数据、AudioPolicyService 选择路由。车机再加入车载音区和设备拓扑配置，以及承接车辆控制信号的 AudioControl HAL。具体音区、功放和音源组合因车型而异，不适合写死在通用框架代码中。

1. `car_audio_configuration.xml`：描述音区、音量组、音频 context 与 bus 设备的关系，由 CarAudioService 解析。Android 优先从 `/vendor/etc/car_audio_configuration.xml` 加载，找不到时再回退 `/system/etc/car_audio_configuration.xml`。
2. `audio_policy_configuration.xml`：声明 Audio HAL 提供的端口与路由，包括 BUS 设备地址、mix port、route 和受支持的音频格式。CarAudioService 引用的 bus 地址必须能在这里找到对应设备，HAL 也须实现该输出。
3. **AudioControl HAL**：承接车辆侧音频控制接口，例如外部焦点请求、设备 duck/mute 通知、设备增益变化回调、fade 与 balance。具体能力取决于接口版本：Android 13 的 HIDL 2.0 封装不支持设备 duck/mute 通知，相关能力需要 AIDL AudioControl HAL。它不代替 AudioPolicyService 选择播放路由。
4. **bus 的边界**：audio bus 是软件可见的虚拟设备端点。HAL/厂商实现负责把 bus 映射到实际功放和声道，具体映射因车型而异。

**Q2: [learning] car_audio_configuration.xml 的结构如何组织？Android 13 能解析哪些版本？**

Android 13 的配置以音区为顶层，再在每个音区内定义音量组和设备/context 归属。其解析器支持 version 1 和 version 2。把 version 3 特有字段写入 Android 13 配置会在解析时失败。

1. **音区**：`zones` 定义 primary 与 passenger audio zones。primary zone 用 `isPrimary="true"` 标记。version 2 可提供 audioZoneId 与 occupantZoneId 的映射。
2. **音量组**：每个 zone 可定义一个或多个 `volumeGroups`，同组设备由 CarAudioService 作为一个音量控制单元管理。
3. **设备与 context**：组内的 `device` 用 bus address 标识输出端点，再用 context 条目声明该设备承载的音频用途分类。
4. **示例边界**：Android emulator 样例展示主区把媒体/公告、导航/语音、电话/振铃、闹钟/系统音分配到不同组。副区 bus100/bus200 的组划分是样例选择，不是 schema 固定要求。
5. **版本边界**：Android 13 CarAudioZonesHelper 接受 version 1/2。version 3 从 Android 14 引入 OEM-defined contexts 与动态音区配置等结构，不能用于 Android 13。

这份文件承担音区、音量组和 context-to-bus 归属配置。新增或调整设备时还要同步检查 audio_policy_configuration.xml 中的 bus 声明。

**Q3: [learning] CarAudioContext 为什么把几十种 usage 归并成 13 个 context？哪些子系统以它为键？**

AudioAttributes 的 usage 有几十种，但车的路由、音量、焦点只需要粗粒度分类：CarAudioContext 把它们归并为 `INVALID`(0) 到 `ANNOUNCEMENT`(12) 共 13 个语境，数值与 AudioControl HAL 的 ContextNumber 对齐（依据 CarAudioContext.java 与 AudioControl HAL ContextNumber 定义）。三个子系统都以 context 为键，Usage 到 context 的换算入口是 `getContextForUsage`：

1. **动态路由**：context 映射到 bus 设备。
2. **音量组**：context 映射到音量组。
3. **焦点矩阵**：持焦 context 与请求 context 组成有序对，再映射到裁决结果。

因此应用选错 usage 的后果在车机上被放大：`USAGE_MEDIA` 与 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` 落不同 context，会走不同 bus、受不同音量组控制、在焦点矩阵里有不同裁决——手机上“usage 只影响策略细节”的直觉在车机不成立。

**Q4: [learning] CarAudioService 怎样把 context 路由到 bus？静态 XML 与动态 AudioMix 各负责什么？**

路由分成端点声明和运行时匹配两步。XML 声明哪些 bus 存在，CarAudioService 再为每台 bus 创建 AudioMix 规则。

1. **声明 bus**：audio_policy_configuration.xml 将 bus 声明为 BUS 类型 devicePort，使其成为 AudioPolicy 可选择的端点。car_audio_configuration.xml 再把 context 归属到该 bus。
2. **构造 AudioMix**：CarAudioDynamicRouting 将 bus 承载的各 context 对应 usage 加入 `RULE_MATCH_ATTRIBUTE_USAGE` 规则，设置 `ROUTE_FLAG_RENDER`，并把 AudioMix 注册到 AudioPolicy。
3. **运行时匹配**：AudioPolicyService 根据流的 AudioAttributes 匹配规则，再把流路由到对应 bus。

某用途未走预期 bus 时，分别核对 context-to-bus 配置、bus 是否在 Audio HAL 配置中声明且连接，以及 CarAudioService 实际加载的是哪份配置。路径查找优先 `/vendor`，之后才回退到 `/system`。

例如 AAOS 13 默认将 `USAGE_ASSISTANCE_SONIFICATION` 映射为 `SYSTEM_SOUND`，再按该区的配置选 bus。若焦点显示系统音却从媒体 bus 出声，还要比较焦点请求和播放器实际使用的 AudioAttributes。

**Q5: [learning] 多音区下应用的播放路由和焦点分别怎样归属？落错区怎么查？**

CarAudioService 为各音区分别建立焦点与路由状态。焦点请求的 zoneId 与播放器的实际输出路由相关但不同：为焦点请求指定 zone 不会自动把播放流移到该区。

1. **播放路由默认映射**：系统可按调用方的 display/occupant zone 将 UID 映射到 audio zone。显示区到 occupant zone 的配置错误会令应用声音落到非预期音区。
2. **系统 UID 绑定**：CarAudioService 可按 UID 设置目标 audio zone，内部通过 `mUidToZoneMap` 管理。该绑定会影响应用流的路由归属。
3. **焦点请求 zone**：`AUDIOFOCUS_EXTRA_REQUEST_ZONE_ID` 用于给焦点请求指定目标区。它选择该区的焦点管理器，不等价于设置播放器的输出设备或 UID 路由。
4. **Android 13 焦点隔离**：CarZonesAudioFocus 为各 zone 建立独立焦点管理器。各区使用同一套 context 矩阵逻辑，焦点竞争不跨 zone。
5. **版本差异**：主音区媒体焦点唯一持有者限制是 Android 14 新增行为，Android 13 没有这项限制。

排查落错区时，先确认 display/occupant zone 与 UID-to-zone 映射，再分别检查焦点条目的 zoneId 和播放流最终路由。`dumpsys audio` 可查看焦点请求及其 zoneId。

**Q6: [learning] 音量组增益经过哪条调用链？它与 AudioFlinger 流音量有什么区别？**

CarAudioService 按（音区，音量组）维护当前增益索引，并把索引转换成组内设备端口的 AudioGain 值。这个路径不是直接改 AudioFlinger 的 stream volume。

1. **设置索引**：应用或系统界面调用 `CarAudioManager.setGroupVolume()`，CarAudioService 更新 CarVolumeGroup 的当前 gain index。
2. **换算设备增益**：CarVolumeGroup 根据每台 bus 设备声明的 AudioGain min/max/step 换算 gain 值，单位为毫贝。同组设备按各自声明应用对应增益。
3. **下发设备端口**：AudioManagerHelper 通过音频设备端口配置接口（包括 createAudioPatch 路径）设置设备增益。
4. **外部变化回调**：支持 AudioControl 增益回调的 HAL 可通过 `onAudioDeviceGainsChanged` 通知 CarAudioService 更新车外改变的音量状态。

该接口把组增益设置到音频设备端口，再由 HAL/车型实现决定最终执行位置，常见为 DSP 或功放。不能仅凭 car audio 配置断言必然是纯硬件衰减，也不能推断一定保持 bit-perfect。音量键无效或滑条跳变时，先查设备 AudioGain 范围/步进与 HAL 支持，再查 gain 回调联动。

**Q7: [learning] 物理音量键怎么知道该调哪个区、哪个组？**

CarAudioService 注册 CarAudioPolicyVolumeCallback（继承 `AudioPolicy.AudioPolicyVolumeCallback`），物理音量键经 `onVolumeAdjustment` 回调进来。Android 13 实现固定调主音区，zone id 为 `PRIMARY_AUDIO_ZONE`。系统根据当前主区活动声音的建议 context 找到对应音量组，再按 `ADJUST_RAISE`、`ADJUST_LOWER` 或 mute 动作调整组增益索引。源码线索：`getSuggestedAudioContextForPrimaryZone` 选择建议 context，`getVolumeGroupIdForAudioContext` 查找组 id。

1. **只作用于主区**：副驾、后排的音量不受物理音量键影响。
2. **组随播报状态切换**：主区同时有导航和媒体出声时，键调的是建议 context 对应的组，因此音量键有时调媒体组，有时调导航组。

**Q8: [learning] ducking 由谁执行？被压低的是哪些设备？**

焦点变化后，CarDucking 按音区重新计算 DuckingInfo，再根据 HAL 信号配置决定是否把设备 duck 指令发送给 AudioControl HAL。设备选择与发送过程包含以下边界：

1. **设备列表**：DuckingInfo 为每个 zone 记录需要 duck 的 bus 地址及其承载 context。
2. **发送条件**：`audioUseHalDuckingSignals` 控制 CarService 是否尝试通过 `onDevicesToDuckChange` 通知 AudioControl HAL。Android 13 AOSP 默认值是 `true`，省略 OEM overlay 时采用该默认值。设为 `false` 时不调用此通知。设为 `true` 仍要求 AIDL HAL 实现回调。HIDL 2.0 封装不支持此通知，调用对应方法会抛出 UnsupportedOperationException。
3. **duck 规则**：CarDuckingUtils 按持焦 context 可压制的目标 context 选择设备。`MUSIC` 与 `ANNOUNCEMENT` 持焦时不主动 duck 其他 context。
4. **共享设备**：若同一 bus 上仍有未被 duck 的持焦 context，该设备会从 duck 列表移除，避免连带压低不该被压制的声音。
5. **执行边界**：AudioControl HAL/车型实现负责执行设备 duck。应用无需自行调低播放器音量。应用侧可在收到焦点或状态变化时调整界面呈现。

指令已发出但媒体未变小时，依次核对双持焦及待 duck 地址、资源开关、HAL 实际接口与回调、bus 地址和 DSP/功放增益。AIDL 2.0 新增播放元数据不是启用设备 ducking 的必要条件。

**Q9: [learning] 车机的 mute 与“音量调零”、AudioFlinger master mute 差在哪？**

车机组 mute 是按区、按音量组计算的静音状态，再经 AIDL AudioControl HAL 的 `onDevicesToMuteChange` 通知 HAL。Android 13 AOSP 默认关闭 `audioUseCarVolumeGroupMuting`，省略 OEM overlay 时使用 master mute。启用组 mute 需将该资源设为 `true`，并由 AIDL HAL 实现通知回调。它与组增益置零及 AudioFlinger master mute 的差别如下：

1. **mute 与组增益置零**：mute 保留增益上下文，取消后可恢复原音量。将组增益设为零会改变当前增益值。
2. **mute 与 master mute**：master mute 是 audioserver 内的全局软静音，不分区不分设备。
3. **走哪条由配置决定**：开启 `audioUseCarVolumeGroupMuting` 时，Android 13 要求 `audioVolumeAdjustmentContextsVersion` 显式解析为 2，否则 CarAudioService 构造时抛出 IllegalArgumentException。AAOS 13 AOSP 该版本资源默认值为 2。OEM overlay 若改成 1，启用组 mute 就会启动失败。关闭组 mute 时使用 `audioPersistMasterMuteState` 控制是否在启动时恢复全局 master mute。AAOS 13 AOSP 默认开启该持久化资源。

排查“某区突然全静”按链路顺序查：组 mute 状态 → HAL mute 指令 → master mute。

**Q10: [learning] 车外系统（雷达、ECU）的声音怎样进入 Android 焦点裁决？**

HalAudioFocus 将车外声音源的焦点请求转换为 Android AudioManager 请求，CarAudioFocus 因而可以用与应用相同的 context 矩阵裁决。车外请求也带 zoneId，所以会受音区隔离约束。

1. **请求入口**：AudioControl HAL 通过 IFocusListener 回调 `requestAudioFocus(usage, zoneId, focusGain)`，表达车外声音的用途、目标 zone 和焦点类型。
2. **Android 侧记账**：CarService 的 HalAudioFocus 按 zone 与 usage 跟踪 HAL 请求，并用 AudioFocusRequest 向 AudioManager 发起请求。
3. **结果回传**：裁决变化经 `onAudioFocusChange(usage, zoneId, status)` 通知 AudioControl HAL。
4. **排查含义**：倒车提示、转向灯音等车外声音可能成为应用失焦的来源。检查请求是否使用正确 zoneId，避免车外音源抢占错误音区。

**Q11: [learning] CarAudioZonesValidator 会拒绝哪些非法配置？多音区无声怎样排查？**

CarAudioZonesValidator 在 CarAudioService 设置音区时校验配置，结构错误会抛异常并阻止该服务正常初始化。服务启动失败先看 validator 报错。服务启动后再按数据面逐层定位无声。

Android 13 校验的主要约束包括：

1. 配置至少包含一个 audio zone。
2. 每个 audio zone 至少包含一个 volume group。
3. device address 在所有音区中全局唯一。
4. primary zone 必须声明输入设备，例如麦克风。

CarAudioService 正常启动后按以下顺序排查：

1. **看 CarAudioService 状态**：`dumpsys car_service --services CarAudioService` 查区/音量组/occupant 映射与 duck/mute 状态。
2. **看策略面**：`dumpsys audio` 查 AudioPolicy 侧 bus 设备连接、mix 命中与焦点条目的 zoneId。
3. **回配置核对一致性**：car_audio_configuration.xml 的 context-to-bus 映射与 audio_policy_configuration.xml 的 bus 声明必须一致。文件位置优先 `/vendor`，再回退 `/system`。改动不生效时先确认服务加载了哪一份配置。

**Q12: [learning] Android 13 的 AudioControl HAL 版本分别提供什么能力？哪些功能受接口版本限制？**

Android 13 的能力边界要按 HIDL 与 AIDL 两条接口演进线区分。Audio HAL 承载设备和音频流接口，AudioControl HAL 承载车载专用控制；后者不替代 CarAudioFocus 裁决焦点。HIDL 2.0 增加车外焦点请求，但 Android 13 的 HIDL 2.0 CarService 封装明确不支持设备 duck/mute 通知。AIDL 提供这些通知，AIDL 2.0 再增加播放 metadata 和设备增益回调。

1. **HIDL 1.0**：提供 fade 与 balance 控制。它没有 HIDL 2.0 新增的车外焦点请求接口。
2. **HIDL 2.0**：提供 HAL 发起焦点请求的 IFocusListener 和焦点状态通知。它不提供 Android 13 CarService 可用的设备 duck/mute 通知。AudioControlWrapperV2 对这两个调用抛出 UnsupportedOperationException。
3. **AIDL 1.0**：承接 HIDL 2.0 的焦点接口，并提供 AIDL 形式的设备 duck/mute 通知。要启用车载 duck 或音量组 mute，除资源开关外，AIDL HAL 还必须实现相应回调。
4. **AIDL 2.0（Android 13）**：增加带 PlaybackTrackMetadata 的焦点请求，以及音频设备增益变化回调。未实现新方法的 HAL 不能提供这些新增信息或增益同步能力。

版本号只表明接口契约，不证明厂商实现已经正确接通 DSP、功放或整车控制链路。排查 duck/mute 未生效、HAL 焦点未进入 Android、车外音量变化未同步时，依次核对 CarService 选中的接口封装、资源开关、HAL 声明和实现、车辆侧执行结果。能力演进依据 Android Automotive Audio control HAL 文档及 Android 13 `AudioControlWrapperV2` 实现。

**Q13: [learning] Android 13 的车机音频有哪些“还做不到”？哪些要等 14+？**

Android 13 的 car audio 框架不支持以下 Android 14 能力：

1. **version 3 配置**：Android 14 的 car_audio_configuration.xml version 3 支持 OEM-defined contexts 与非主音区动态配置。
2. **音频镜像**：Android 14 加入 audio mirroring 配置和 API，可按支持的车载路由把一个区域的音频复制到其他设备/区域。
3. **主区媒体焦点唯一持有者**：该限制从 Android 14 起提供。Android 13 可出现多个主区媒体持焦者，不能把这种差异直接判成缺陷。

因此在 Android 13 上镜像不可用或多个应用同时持有主区媒体焦点属于版本能力边界。升级评估时应把这些能力列入需求，并核实目标车型的 HAL 支持。

## 第二章 路由与音量组

**Q14: [learning] 车机的“媒体音量”到底调什么，为什么同一只扬声器上的两种声不一定能单独 duck？**

AAOS 的音量组由 zone 中一组 bus 设备组成，组音量最终配置为这些设备的 gain，由车辆功放/DSP 执行。焦点是逻辑许可，音量组是用户控制的增益维度，duck 是并发播放期间的临时相对衰减。三者不能混用。

1. **组增益**：CarAudioService 根据目标 zone/group 设置相关设备 AudioGain，并保存用户音量索引。物理音量键通常先选当前应调的 context 对应组。
2. **硬件 duck**：CarDucking 根据持焦 usage 算应降低的 bus 地址，AudioControl HAL 决定实际衰减。同一普通 AudioFlinger 输出通常在 Android 内混成一路，HAL 无法仅凭该路 PCM 把音乐降低而保留导航原幅度；不同 bus 则可在下游分别调增益或分配到不同扬声器。
3. **同 bus 保护**：AAOS 13 的 CarDuckingUtils 在 bus 上还有未被 duck 的持焦 context 时，从待 duck 地址列表移除该 bus，避免把需要清晰的声音一起压低。
4. **路由设计**：若产品要求导航提示时媒体降低而提示不降低，应给两类声音可分别控制的 bus 或采用明确的上游混音控制方案，并在整机测量最终听感。

来源：[AAOS 音量组与 duck](https://source.android.com/docs/automotive/audio/volume-management)、[AAOS 13 CarDuckingUtils](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarDuckingUtils.java)、[车机音频配置](https://source.android.com/docs/automotive/audio/audio-policy-configuration)。

**Q15: [learning] “音源在副驾屏，却从主驾扬声器出声”应按什么顺序查？**

先验证流到底进了哪个音区和 bus，再查物理扬声器映射。显示屏位置只是线索，不是路由证据。

1. **应用层**：记录播放器 AudioAttributes、调用进程 UID/user、焦点请求 zone、播放器创建与开始时间。
2. **CarService**：确认 occupant zone 到 audio zone 的绑定、UID/user affinity、该区的 context→bus 与音量组。
3. **AudioPolicy**：确认活动 playback 的 usage、命中的 AudioMix、选中的 bus 地址。
4. **AudioFlinger/HAL**：确认对应输出线程在写数据、HAL 打开的 bus 与实际功放通道一致。
5. **实车**：按车上声道逐个试听或测量。错误可能是功放通道线束/映射，而非 Android 焦点。

来源：[AAOS 多音区路由](https://source.android.com/docs/automotive/audio/audio-multizone-routing)、[车机音频配置](https://source.android.com/docs/automotive/audio/audio-policy-configuration)。

## 第三章 音效与音源决策

**Q16: [learning] 用户点击车机按钮播放 100 ms 音效，为什么不能先问“该用哪个播放器”？**

先确定这段声音的语义、目标音区及它对正在播放的声音的影响。播放器只决定怎样提交采样数据。AudioAttributes 决定系统怎样识别声音，焦点决定逻辑播放权，音频策略决定去哪个设备，硬件决定最终如何混合或降音量。同样是 100 ms，普通触摸反馈、导航提醒、告警会走不同规则。

1. **普通 UI 触摸反馈**：用 `USAGE_ASSISTANCE_SONIFICATION`，在 AAOS 13 默认 CarAudioContext 中归为 `SYSTEM_SOUND`。优先考虑系统已有的 `AudioManager.playSoundEffect()` 或 View 的系统反馈能力，尊重用户的音效设置。自定义音效才另选 SoundPool 等播放器。
2. **导航语音或路线提示**：用 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`，归为 `NAVIGATION`。它要和媒体并发还是让媒体暂停，取决于焦点请求、媒体持有者的选择和车机策略。
3. **媒体内容或音乐**：用 `USAGE_MEDIA`，归为 `MUSIC`，通常为持续播放申请 `AUDIOFOCUS_GAIN`。
4. **安全、紧急声音**：须由有权限的系统/车厂组件按对应 system usage 与产品安全设计接入。不能把普通点击声伪装成高优先级音频来抢占。

来源：[AudioAttributes API](https://developer.android.com/reference/android/media/AudioAttributes)、[AAOS 音频配置中的 usage→context 表](https://source.android.com/docs/automotive/audio/audio-policy-configuration)、[AAOS 13 CarAudioContext 源码](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioContext.java)。

**Q17: [learning] 点击音效与音乐“混声、压低、暂停、拒绝”分别是哪层决定的？**

四个结果是不同阶段的判断，不能只凭一个 focus 返回值推断最终听感。

1. **焦点裁决**：如果音效申请焦点，CarAudioFocus 在目标音区以当前持焦 context 为行、音效 context 为列查 FocusInteraction 矩阵。它可授予并发、使旧持有者丢焦、拒绝请求或延迟授予。没申请焦点的声音不参加这次裁决。焦点并非阻止 PCM 出声的硬门禁。
2. **应用响应**：旧持有者收到 loss 后应暂停、停止或按规则降音量。`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` 仅表达允许对方继续以较低音量播放，不保证车机一定混声。
3. **路由与混音**：两条流若去同一个 Android 输出，由 AudioFlinger 混合成一条输出。若去不同 bus，可由 HAL/DSP 在混音前分别控制增益，也可能分配到不同扬声器。
4. **设备增益**：AAOS 可把待 duck 的 bus 地址交给 AudioControl HAL。HAL 的实际衰减量、渐变和扬声器布局由车型实现决定。只看焦点成功无法证明用户听到了音效。

来源：[AAOS 焦点交互与并发条件](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 音量与 ducking](https://source.android.com/docs/automotive/audio/volume-management)、[AAOS 13 焦点矩阵源码](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)。

**Q18: [learning] 媒体正在播放时，一个普通 SYSTEM_SOUND 点击音默认会抢焦还是共存？**

在 AAOS 13 默认矩阵中，当前持焦者为 `MUSIC`、新请求为 `SYSTEM_SOUND` 的单元格是 `CONCURRENT`。但要实际维持双持焦，音效新请求还须使用 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，且媒体持有者没有要求 duck 时暂停、没有要求接收车机 duck 事件。否则 CarAudioFocus 把媒体列为焦点失去者。若音效改用 `AUDIOFOCUS_GAIN`，旧媒体可能收到永久 loss，显然不适合普通点击声。目标区里还有第三个持焦者时，必须逐个比较，任何拒绝都可让请求失败。

1. **系统自带点击反馈**：Android 13 的 `AudioManager.playSoundEffect()` 经 AudioService 交给 SoundEffectsHelper，以 `USAGE_ASSISTANCE_SONIFICATION` 播放。该路径没有为每次音效显式调用 `requestAudioFocus()`，因此不会因这次点击去查焦点矩阵。它仍受音效设置与实际路由/音量影响。
2. **自定义 UI 点击声**：若产品允许与媒体共存，以 `USAGE_ASSISTANCE_SONIFICATION` 和短时 MAY_DUCK 请求表达意图。短促点击应避免每按一次就令音乐永久失焦。是否每次单独请求、或者由一个连续交互会话持焦，要按车厂策略和实际延迟测试决定。
3. **对媒体的衰减**：只有 `SYSTEM_SOUND` 确实持焦，CarDucking 才会把它纳入计算。AAOS 13 默认规则将其列为可 duck `MUSIC` 的 context，但同一 bus 上若还有未被 duck 的持焦 context，整台设备不会被 duck。普通 `playSoundEffect()` 不因一次点击触发这项焦点驱动的 duck。官方也把触摸交互提示的体验列为车型应特别考虑的例外，不能把默认规则当成最终产品规范。

来源：[AAOS 13 FocusInteraction](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)、[AAOS 13 CarAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)、[Android 13 SoundEffectsHelper](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/services/core/java/com/android/server/audio/SoundEffectsHelper.java)、[AAOS 13 CarDuckingUtils](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarDuckingUtils.java)、[音量与 ducking 建议](https://source.android.com/docs/automotive/audio/volume-management)。

**Q19: [learning] 为什么“焦点授予”仍可能无声，“焦点失败”却可能听见声？**

焦点是协作式控制协议，不是音频数据的硬开关。授予表示系统允许逻辑声音开始，但播放器可能未加载、数据未写入、路由落错音区、音量组静音、HAL 未输出。失败后若应用违约继续调用 play，也可能有 PCM 送进混音器。车机应以焦点结果控制应用行为，但安全关键的声音不能仅靠其他应用自觉遵守焦点来保证可听。

定位时沿信号链逐层取证：

1. **焦点状态：**记录请求结果、当前持焦者和失焦回调，确认应用是否遵守裁决。
2. **播放器状态：**确认音源已加载、播放器处于播放态，并实际提交了 PCM 或外部音频数据。
3. **路由状态：**确认策略把流送到预期音区、bus 和输出设备。
4. **设备增益：**核对音量组、静音状态、ducking 增益和 HAL/DSP 控制结果。
5. **声学结果：**在最终扬声器侧测量输出，确认故障是否发生在软件路径之后。

来源：[AAOS 音频焦点文档的非强制边界](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 音频概览](https://source.android.com/docs/automotive/audio)。

**Q20: [learning] 车机界面里的“当前音源”与 AudioFocusInfo 的“当前持焦者”为什么不一定相同？**

界面音源通常指用户选中的媒体内容提供者，例如蓝牙音乐、广播、USB 音乐或在线播放应用。焦点持有者指此刻获准主导某段声音的逻辑请求。导航、通话、点击音可临时持焦，却不应改写用户选中的媒体来源。媒体应用还可能已被选中但暂停或因通话未获焦点。

1. **媒体源选择**：由车机媒体体验层及 MediaSession/媒体应用管理“当前浏览/播放哪个来源”，用于媒体界面与媒体按键目标。
2. **音频焦点**：由 AudioManager 请求、CarAudioFocus 裁决“谁可在何时发声”，可能同区多名并发持焦。
3. **活动播放**：由播放器状态与实际 PCM 数据决定。已持焦不等于正在输出。无焦点的违约应用也可能仍有音轨。

排查“音源显示蓝牙，喇叭却在播导航”时应分别记录媒体源、焦点持有者与活动 playback，不要把三种状态压成一个布尔。来源：[AAOS 音频概览](https://source.android.com/docs/automotive/audio)、[AAOS 媒体命令与 CarMediaService](https://source.android.com/docs/automotive/voice/voice_interaction_guide/fulfilling_commands)、[AAOS 音频焦点](https://source.android.com/docs/automotive/audio/audio-focus)。

**Q21: [learning] FM 收音机等 Android 外部音源如何参与焦点，是否必须把模拟/数字音频送进 AudioFlinger？**

外部媒体源应由 Android 应用代表，替它申请焦点并处理媒体按键。音频样本是否经过 Android 混音取决于硬件接入方案，不改变应用需要参与焦点协作这一点。

1. **由 Android 路由外部输入：**广播调谐器等输入可通过 HwAudioSource/音频 patch 接入系统策略与输出路径。具体连接要求策略配置和 HAL 设备能力支持，音频样本可由 Android 音频链路继续处理。
2. **由车载硬件在 Android 下游混音：**外部输入样本可以不进入 AudioFlinger。Android 应用仍需提供媒体会话、报告播放状态、管理媒体键并按真实用途（如 `USAGE_MEDIA`）申请焦点。HAL 还需通过 AudioControl HAL 的外部焦点接口等机制告知系统外部源状态，避免它与 Android 媒体互相覆盖。
3. **保护安全提示：**焦点是应用和系统组件之间的协作协议，不是硬件静音开关。必须保证可听的车辆告警要由车型系统设计确定其优先级和最终输出保障。

来源：[AAOS 音频概览的外部媒体源建议](https://source.android.com/docs/automotive/audio)、[AAOS 连接输入设备与 HwAudioSource](https://source.android.com/docs/automotive/audio/optional-player)、[AudioControl HAL 外部焦点](https://source.android.com/docs/automotive/audio/audio-control-hal)。
