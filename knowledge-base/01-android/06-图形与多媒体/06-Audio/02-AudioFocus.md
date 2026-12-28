# 第 17 章　AudioFocus

[上一章](01-音频策略.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-播放延迟.md)

应用焦点申请、回调与系统调用链。车机焦点矩阵见 [CarAudioService](../../07-AAOS/07-车载音频/01-CarAudioService.md)。

## 第1节　焦点请求与播放状态

**Q1: [learning] 播放前如何构建 AudioFocusRequest？**

AudioManager 是应用申请/放弃焦点的公开入口，AudioAttributes 表明声音用途，AudioFocusRequest 把用途、预期时长/让位方式和回调绑定成一次请求。焦点请求的 AudioAttributes 要与实际播放器使用的一致，否则车机焦点按一个 context 裁决，路由/音量却按另一个 context 执行。

1. **AudioAttributes.usage**：决定 AAOS 中的 CarAudioContext、路由及音量组候选。点击音用 `USAGE_ASSISTANCE_SONIFICATION`，媒体用 `USAGE_MEDIA`，导航用 `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`。
2. **gain hint**：持续媒体用 `AUDIOFOCUS_GAIN`。短声希望旧声音暂停用 `AUDIOFOCUS_GAIN_TRANSIENT`。允许旧声音继续但可 duck 用 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`。短时排他可用 `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`，不可拿来给普通点击声抬优先级。
3. **请求结果**：`GRANTED` 后才按协议播放。`FAILED` 时不播。`DELAYED` 时等回调授予再播。一次很短的点击通常没有等数秒再播的价值，所以通常不启用延迟焦点。
4. **放弃时机**：逻辑声音结束或用户取消时调用 `abandonAudioFocusRequest()`。暂停期间是否保留取决于会话意图。永久 loss 后不能继续当自己持焦。

来源：[管理音频焦点](https://developer.android.com/media/optimize/audio-focus)、[AudioFocusRequest API](https://developer.android.com/reference/android/media/AudioFocusRequest)、[AAOS 焦点文档](https://source.android.com/docs/automotive/audio/audio-focus)。

**Q2: [learning] 调用 requestAudioFocus() 之后，系统里发生了什么？**

焦点裁决发生在 system_server，而不是应用之间。`AudioManager.requestAudioFocus()` 经过 Binder 到 AudioService，再由 MediaFocusControl 根据 gain 类型与当前 `mFocusStack` 逐项仲裁。

1. **请求结果**：调用返回 `AUDIOFOCUS_REQUEST_GRANTED`、`FAILED` 或 `DELAYED`，应用据此决定能否立即播放或等待。
2. **旧持有者**：成功请求可能让栈中旧持有者收到 `AUDIOFOCUS_LOSS` 或 `AUDIOFOCUS_LOSS_TRANSIENT`。收到永久 loss 的条目会出栈。
3. **放弃与恢复**：调用 `abandonAudioFocus()` 移除自己的条目。若之前的持有者仍有效，系统可向其发送恢复回调。

即时返回值描述本次申请结果，后续焦点变化则通过监听器回调报告。不能用音量变化或播放器状态代替这两类信号。

**Q3: [learning] 音频焦点暂失且允许降音量时怎么办？**

收到 loss 后按持续时间和是否允许 ducking 处理：

1. `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`：短时让位时可降低音量继续播放，也可暂停。播客、有声书等语音内容可通过 `setWillPauseWhenDucked(true)` 请求回调并暂停，避免遗漏内容。Android 8.0（API 26）起，符合自动 duck 条件的非语音内容可能被系统压低而不收到该回调。
2. `AUDIOFOCUS_LOSS_TRANSIENT`：短时独占，暂停播放并保留可恢复状态。
3. `AUDIOFOCUS_LOSS`：永久失焦，停止播放并释放不再需要的资源，不应假设系统稍后会恢复焦点。

对暂时失焦的会话，只有收到 `AUDIOFOCUS_GAIN` 才考虑恢复。还要检查用户是否已主动暂停。延迟请求也必须等授予通知，不能轮询音量或定时重播。多线程应用应同步回调与 UI 播放状态，避免界面和播放器状态分叉。

用音乐和有声书分别测试导航插播，核对回调、实际音量与焦点恢复。若系统已自动压低音量，应避免客户端再次衰减。

**Q4: [learning] 如何写一个与播放器解耦、能用于短时音效的焦点控制器？**

`AudioFocusRequest` 与本例用到的 Builder API 自 API 26 起可用，因此下面的 Java 类要求运行在 API 26 及以上。类只负责焦点：宿主把实际开始和停止播放接到两个回调，并在音效真正结束时调用 `finish()`。这样代码不假装 SoundPool 提供了播放完成回调。SoundPool 只有加载完成回调，具体音效结束需要宿主按播放器能力管理。该实现不接受延迟焦点，失败时返回 false。

```java
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

public final class ShortSoundFocus implements AutoCloseable {
    private final AudioManager audioManager;
    private final AudioFocusRequest request;
    private final Runnable startPlayback;
    private final Runnable stopPlayback;
    private boolean requested;

    public ShortSoundFocus(Context context, Runnable startPlayback,
            Runnable stopPlayback) {
        this.audioManager = context.getSystemService(AudioManager.class);
        this.startPlayback = startPlayback;
        this.stopPlayback = stopPlayback;
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .build();
        this.request = new AudioFocusRequest.Builder(
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) {
                        finish();
                    }
                }, new Handler(Looper.getMainLooper()))
                .build();
    }

    public boolean play() {
        if (requested) {
            return false;
        }
        int result = audioManager.requestAudioFocus(request);
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false;
        }
        requested = true;
        try {
            startPlayback.run();
        } catch (RuntimeException e) {
            finish();
            throw e;
        }
        return true;
    }

    public void finish() {
        stopPlayback.run();
        if (requested) {
            audioManager.abandonAudioFocusRequest(request);
            requested = false;
        }
    }

    @Override public void close() {
        finish();
    }
}
```

配置项及省略后果必须逐项核对：

1. `setUsage(USAGE_ASSISTANCE_SONIFICATION)`：明确普通 UI 音效，使 AAOS 13 映射到 `SYSTEM_SOUND`。省略时 Builder 默认 usage 为 `USAGE_UNKNOWN`，车机通常映射到 `MUSIC`，会改变焦点矩阵和路由。
2. `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`：表明短时声音容许旧持焦者继续。Builder 必须给 gain 类型。换成 `AUDIOFOCUS_GAIN_TRANSIENT` 将使并发矩阵即使允许共存也可能让旧持有者丢焦。
3. `setAudioAttributes(attributes)`：让焦点与播放器用同一用途。省略时 AudioFocusRequest 默认 `USAGE_MEDIA`。若播放器仍按 UI 音效播放，就会出现焦点/路由语义错位。
4. `setOnAudioFocusChangeListener(..., Handler(Looper.getMainLooper()))`：失焦时在主线程结束该短音并放弃请求，避免已停止播放却继续占着焦点。显式主线程 Handler 是为了让本例的 `play()`/`finish()` 与回调共享线程。省略监听器时，在未要求延迟焦点的条件下 Builder 可创建请求，但应用收不到后续变化。省略 Handler 的重载会使用 AudioManager 创建时关联的 Looper，不能假定始终是主线程。
5. 未调用 `setAcceptsDelayedFocusGain(true)`：默认为 false，焦点暂不可用时本例立即失败。若要延迟播放，必须显式打开、保持回调，并在收到 `AUDIOFOCUS_GAIN` 后启动。对点击反馈通常不合适。
6. 未调用 `setWillPauseWhenDucked(true)`：默认 false。此参数表达“本应用持焦时，别人请求 MAY_DUCK，本应用希望暂停”。它不控制本次请求能否并发。短音若被其他声音打断，本例在 loss 回调停止。

本类要求宿主在主线程串行调用 `play()`/`finish()`。若跨线程使用，要通过 Handler 串行派发或同步状态。`stopPlayback` 应允许重复调用，因为失焦回调和宿主结束动作可能先后到达。它不支持多个音效实例重叠持焦。`startPlayback` 应异步或快速返回。实际播放器的 AudioAttributes 也必须设为相同 usage。来源：[AudioFocusRequest API 与默认值](https://developer.android.com/reference/android/media/AudioFocusRequest)、[AudioAttributes.Builder](https://developer.android.com/reference/android/media/AudioAttributes.Builder)、[AAOS 13 CarAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)。

## 第2节　系统仲裁与车载差异

**Q5: [learning] 应用调用 requestAudioFocus 后，谁真正管理焦点？**

AudioManager 是应用侧代理。system_server 的 AudioService/MediaFocusControl 是通用焦点入口与回调枢纽。启用 AAOS 动态音频策略后，CarAudioService 注册外部 AudioPolicy 焦点监听器，由 CarZonesAudioFocus 和各区 CarAudioFocus 执行车机矩阵裁决。AudioFlinger 不裁决焦点，它负责拿到可播流后的音频处理。

1. 应用创建 AudioFocusRequest，AudioManager 通过 IAudioService Binder 调用 AudioService。
2. AudioService 把请求交给 MediaFocusControl。若注册了车机外部焦点策略，它把 AudioFocusInfo 通知该策略并等待结果，而不是直接用普通手机焦点栈裁决。
3. CarZonesAudioFocus 根据请求者的 user/UID 或指定 zone 找到目标 CarAudioFocus。
4. CarAudioFocus 按音区内持焦者、失焦待恢复者及矩阵决定结果，经 AudioManager 的策略接口把 `GRANTED`、`FAILED` 或 `DELAYED` 送回原请求，并向旧持有者分发 loss。
5. 应用收到结果后决定是否启动播放器。之后的路由、混音和 bus 增益另由音频策略、AudioFlinger 与 HAL 执行。

若 AAOS 动态路由/焦点策略未启用或注册失败，不能套用上述车机矩阵结论，应先确认实际加载的是哪种策略。来源：[AAOS 13 CarAudioService 注册策略](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioService.java)、[AAOS 13 MediaFocusControl 外部策略分支](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/services/core/java/com/android/server/audio/MediaFocusControl.java)、[AAOS 13 CarZonesAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarZonesAudioFocus.java)。

**Q6: [learning] 系统如何识别跨进程音频焦点请求？**

它们服务于不同判断：clientId 标识一项焦点请求，监听器接收变化，UID/user 决定应用身份及默认音区，package 用于归因，AudioAttributes 决定音频语义。不能用“应用包名相同”推断两次请求能共享一个监听器。

1. **clientId/监听器**：CarAudioFocus 用 clientId 识别同一请求。相同 clientId 与相同 context 的新请求可替换旧请求。换成不同 context 通常被拒，因为后续回调无法说明对应哪段声音。
2. **UID 与 user**：CarZonesAudioFocus 用身份信息确定目标 zone。共享 UID、多用户和乘员区绑定会改变落区，不能只看 Activity 所在显示屏。
3. **package**：用于日志、归因和焦点观察。不等同于唯一的音源识别键，尤其在共享 UID 的车机环境中。
4. **AudioAttributes**：CarAudioContext 从 usage 得到 context。焦点请求与实际播放不一致时，系统可出现“焦点显示系统音、流却走媒体 bus”的错位。

来源：[AAOS 13 CarAudioFocus 请求替换逻辑](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)、[AAOS 13 CarZonesAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarZonesAudioFocus.java)、[AAOS 多音区焦点](https://source.android.com/docs/automotive/audio/audio-focus)。

**Q7: [learning] 为什么不能把手机焦点栈与 AAOS 焦点矩阵混为一谈？**

普通 Android 的 MediaFocusControl 使用焦点栈处理默认策略。AAOS 13 在动态车机音频模式中通过外部 AudioPolicy 把裁决交给 CarAudioFocus。二者共用 AudioManager 申请 API 和 AudioService 通道，仲裁规则却不同。

1. **手机默认策略**：新请求通常改变栈顶持有者状态，旧持有者收到相应 loss 或被系统 duck。
2. **AAOS 车机策略**：按音区维护持焦者集合，可同时有多名持有者。矩阵对“当前 context × 新 context”给出拒绝、独占或并发，再受 gain hint 与持有者设置影响。
3. **调试判据**：先查 CarAudioService 是否成功注册 `setIsAudioFocusPolicy(true)` 的 AudioPolicy，再查当前音区的 CarAudioFocus dump。仅看到 MediaFocusControl 的通用栈字段不足以解释车机并发。

通话期间是否拒绝导航还可由 `KEY_AUDIO_FOCUS_NAVIGATION_REJECTED_DURING_CALL` 对应的用户设置影响，排查时要同时检查矩阵和设置。

来源：[AAOS 音频焦点](https://source.android.com/docs/automotive/audio/audio-focus)、[AAOS 13 CarAudioService](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioService.java)、[Android 13 MediaFocusControl](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android13-release/services/core/java/com/android/server/audio/MediaFocusControl.java)。

**Q8: [learning] 车机焦点被拒或延迟时，应用界面应如何呈现？**

把焦点结果当状态转换，而非一次“播放命令”的附属返回值。拒绝表示当前不可播，延迟表示未来可能可播，两者都不能立即向音频输出写数据。

1. **拒绝**：保持停止状态，可在界面说明“通话或系统声音正在使用音频”。是否提示由产品体验决定。普通点击音可直接省略，不应把一次点击排队到通话后。
2. **延迟**：只用于确有等待价值的长内容。`setAcceptsDelayedFocusGain(true)` 配监听器，收到 `AUDIOFOCUS_GAIN` 后再次检查用户意图和界面/生命周期，再开始播放。等待中的请求可能被另一请求替换。
3. **用户取消**：在等待中也要调用 `abandonAudioFocusRequest()`。否则稍后回调到达可能突然播放。

AAOS 13 的 CarAudioFocus 只允许 `AUDIOFOCUS_GAIN` 且带延迟标志的请求被延迟。同一 client/listener 的不同 usage 并发请求会被拒绝，且实现仅保存一个延迟请求。来源：[AAOS 13 CarAudioFocus 源码](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)、[AudioFocusRequest 延迟焦点说明](https://developer.android.com/reference/android/media/AudioFocusRequest)。

AAOS 13 另有通知的特殊拒绝规则：请求 NOTIFICATION 时，若已有持焦者使用 `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE`，CarAudioFocus 会直接拒绝，不依赖矩阵单元格。

**Q9: [learning] 一次短音效先返回 GRANTED，随后媒体没有停，是谁“没处理焦点”？**

不能仅凭“音乐没停”判定有一方没有处理焦点。AAOS 13 默认矩阵允许 `MUSIC → SYSTEM_SOUND` 并发。实际车型可改音频配置，因此应先确认该设备的矩阵。

根据请求和旧持有者状态，可能出现不同结果：

1. **矩阵允许并发**：CarAudioFocus 同时保留两项焦点，媒体不会收到要求停止的 loss。实际是否降低媒体音量由 CarDucking 与 HAL 的配置和策略决定。
2. **交互要求旧媒体让位**：新请求的 gain 类型和旧媒体的 duck 行为会影响仲裁。若旧媒体配置为 duck 时暂停，或交互是 transient/exclusive，CarAudioFocus 可将媒体移入失焦者并分发相应 loss。
3. **结果与预期不符**：依次核对两项请求的 gain、AudioAttributes/context、所属音区、旧媒体是否仍持焦，以及车机外部 AudioPolicy 是否已注册。否则单看应用包名或“播放中”状态不足以定位仲裁结果。

焦点裁决和实际衰减是两件事：双方仍持焦时，应用不一定收到要求暂停的回调。应另查 CarDucking 与 HAL 的设备级 duck 决策。来源：[AAOS 13 FocusInteraction.evaluateRequest](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/FocusInteraction.java)、[AAOS 13 CarAudioFocus](https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android13-release/service/src/com/android/car/audio/CarAudioFocus.java)。
