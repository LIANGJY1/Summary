# 05. 跨进程 Binder 与渲染阻塞

> [上一篇：04. 进程内阻塞与主线程陷阱](04-进程内阻塞与主线程陷阱.md) · [目录总纲](README.md) · [下一篇：06. Native 锁链与内核 D 状态](06-Native锁链与内核D状态.md)
>
> Android 采用进程隔离的微内核服务架构，应用主线程发起同步进程间通信 (IPC, Inter-Process Communication) 阻塞是中大型应用及车机最复杂的 ANR 来源。本章完整拆解同步 Binder 阻塞指纹、线程池耗尽与 `binder_thread_read` 三类辨析、`system_server` 全局锁与双向回调死锁边界、多媒体共享服务级联阻塞（深度衔接主线案例），以及渲染与显示链路导致的上层 ANR。

---

## 一、同步跨进程 Binder 阻塞指纹与“无通用超时”真相

### 1.1 `IPCThreadState::waitForResponse` 与为什么同步 Binder 没有通用超时

当主线程呈 `Native` + `state=S`，栈顶出现 `IPCThreadState::waitForResponse`（Native）或 `BinderProxy.transactNative`（Java）时，即定性为**同步跨进程调用阻塞**：

```mermaid
flowchart TD
    S1["客户端代理: BpXxx::method() / IService$Stub$Proxy.method()"] --> S2["BpBinder::transact() 打包 Parcel"]
    S2 --> S3["IPCThreadState::transact() 写入 BC_TRANSACTION"]
    S3 --> S4["IPCThreadState::waitForResponse() 同步死等 BR_REPLY"]
    S4 --> S5["talkWithDriver() -> ioctl(/dev/binder | /dev/hwbinder) 陷入内核睡眠"]
```

**工程上必须认清一条底层铁律**：**Linux Binder 驱动没有为普通同步事务提供应用可配置的通用超时参数**。只要客户端未带 `FLAG_ONEWAY` 发出同步事务，调用线程就会在 `waitForResponse()` 中一直等到对端处理完成返回 `BR_REPLY`（或对端进程死亡返回 `BR_DEAD_REPLY`）。

> **常见治理误区**：在工作线程里用 `Future.get(timeout)` 或协程 `withTimeout` 包裹同步 Binder 调用，**只能让调用方提前放弃等待结果，并不会取消正在阻塞的底层 Binder 事务**——执行该调用的工作线程依然被永久占用，远端正在运行的 `onTransact()` 也不会被中止。因此必须限制此类调用的并发池上限并设计断路/降级机制。

### 1.2 四类 Binder 通道的 `Bp` → `Bn` 跨进程跳转规则

| 通信层级 | 客户端堆栈特征 | 动态库与设备 | 对端检索规则 |
| :--- | :--- | :--- | :--- |
| **Java AIDL Binder** | `BinderProxy.transactNative` 下方为 `I<服务名>$Stub$Proxy.<方法>` | `libbinder.so` / `/dev/binder` | 跳至 `system_server` 或对应服务进程，搜 `Binder:` 线程中的 `<服务实现>.<方法>` |
| **C++ 原生 Binder** | `waitForResponse` 下方为 `Bp<服务名>::<方法>`（如主线 `BpMediaPlayerService::create`） | `libbinder.so` / `/dev/binder` | 将 `Bp` 换为 `Bn` 或搜服务实现名（如 `BnMediaPlayerService` / `MediaPlayerService`） |
| **HIDL / HwBinder** | `waitForResponse` 下方为 `BpHw<接口>::_hidl_<方法>`（如主线 `BpHwOmxNode::_hidl_freeNode`） | `libhidlbase.so` / `/dev/hwbinder` | 将 `Bp` 换为 `Bn`（如 `BnHwOmxNode` / `BnHwOmx`）直达底层 HAL 进程 |
| **VndBinder** | `waitForResponse` 位于 Vendor 分区 `libbinder.so` | `/dev/vndbinder` | 追查 Vendor HAL 进程中的 `vndbinder:PID_*` 线程 |

---

## 二、Binder 线程池耗尽与 `binder_thread_read` 严格三分类

### 2.1 `DEFAULT_MAX_BINDER_THREADS = 15` 的精确含义

对照 AAOS 13 `frameworks/native/libs/binder/ProcessState.cpp:51`，`DEFAULT_MAX_BINDER_THREADS = 15` 指的是 **Binder 驱动按需请求派生工作线程的默认上限**：

- 加上主线程若显式调用 `joinThreadPool()` 加入线程池，普通原生服务（如 `/system/bin/mediaserver`）常规 `/dev/binder` 线程池通常为 **15 + 1 = 16 个线程**（`mediaserver` + `binder:731_1` ~ `binder:731_F`）。
- 进程可以通过 `setThreadPoolMaxThreadCount()` 覆写上限（例如 `system_server` 默认扩容至 **31 + 1 = 32 个线程**）。
- **严谨判据**：单凭“看到 15 条 Binder 线程栈”不足以直接断言线程池已耗尽；必须核查该进程全部常规 Binder 线程中，处于空闲待命状态的线程数是否为 **0**。

### 2.2 严防 `Waiting Channels` 中 `binder_thread_read` 的三类混淆

当对端进程常规 Binder 线程池彻底耗尽时，进程底部 `Waiting Channels` 里仍常出现十余条 `binder_thread_read`。**绝不可据此误判“还有空闲 Binder 线程”！** 必须按 `sysTid` 回到用户态堆栈严格区分三类角色（以主线 `mediaserver` PID 731 为实证）：

| 线程角色（主线实证） | 通道与库 | 用户态栈关键帧 | 能否接待上层 App 请求？ |
| :--- | :--- | :--- | :---: |
| **1. 常规 Binder 服务端空闲线程**<br/>（如 Launcher `"binder:4772_1"`） | `/dev/binder`<br/>`libbinder.so` | `talkWithDriver` ← **`getAndExecuteCommand`** | **能（真正空闲）**（主线 PID 731 中该类为 **0**） |
| **2. HIDL 服务端空闲线程**<br/>（如 `mediaserver` `"HwBinder:731_1"`） | `/dev/hwbinder`<br/>`libhidlbase.so` | `talkWithDriver` ← `getAndExecuteCommand` | **不能**（仅监听 HAL 通道回调） |
| **3. 客户端同步等待线程**<br/>（如 `CodecLooper`、Launcher `"main"`） | `/dev/binder` 或 `/dev/hwbinder` | `talkWithDriver` ← **`waitForResponse`** | **不能（阻塞等待回复中）** |

> **铁律**：判定“可接待上层 App 的空闲 Binder 线程”，必须同时满足：**常规 `binder:PID_*`（或已入池主线程） + `libbinder.so` + `getAndExecuteCommand`**。

---

## 三、`system_server` 锁竞争、通知陷阱与双向回调死锁边界

### 3.1 `system_server` 核心全局锁与 `NotificationManager.notify()` 同步陷阱

1. **高频同步查询触发全局锁碰撞**：主线程在 `onBindViewHolder`、`onDraw` 或高频回调中反复调用 `PackageManager.getPackageInfo()`、`ActivityManager.getRunningAppProcesses()`、`Settings.Global.getString()`、`ConnectivityManager` 时，一旦 `system_server` 正在进行包扫描、权限更新或窗口动画并持有 AMS / WMS / PMS 全局锁，主线程立刻挂死。
2. **`NotificationManager.notify()` 不是异步调用！**（AAOS 13 接口核对）：
   - `notify()` 底层调用的 `INotificationManager.enqueueNotificationWithTag()` **未声明 `oneway`，是同步 Binder 调用**（只有下游 `INotificationListener.aidl` 声明为 `oneway`）。
   - 调用线程必须同步等待 `NotificationManagerService` 完成 UID/渠道/前台服务策略校验、构造 `StatusBarNotification` 与 `NotificationRecord`、限流检查、PendingIntent 临时白名单设置并投递内部 Handler 后才返回。
   - 因此在主线程构造大图通知或高频调用 `notify()`，完全可能拖过 5 s 引发发布方自己的 Input ANR。排查时应用自定义 trace section 把“构造通知”与“调用 `notify()`”分段计时。

### 3.2 辨析：“A 调 B、B 回调 A”为什么不一定死锁？

很多文章笼统地写“跨进程双向调用就会死锁”，这并不准确——**Binder 驱动原生支持嵌套同步事务与重入**，回调可由目标进程线程池中的其他空闲线程执行。真正构成跨进程死锁必须满足 **形成循环等待环**，常见有两种形态：

1. **锁闭环（AB-BA 跨进程环）**：
   - 进程 A 线程持本地锁 `LockA` 发起同步调用到 B → B 处理时持 `LockB` 同步回调 A → A 的 Binder 线程执行回调时需要获取 `LockA`（或同步 `runOnUiThread` 切回已被 B 阻塞的 A 主线程）→ 形成 `A 主线程 → B → A Binder 线程 → LockA` 永久闭环。
2. **线程池槽位耗尽环**：
   - 两端有限的 Binder 线程池被相互嵌套的同步事务全部占满，即使没有任何 Java 锁环，双方也因找不到空闲线程处理回调而永久互等。

**规避铁律**：① 严禁持本地锁发起跨进程同步 Binder 调用；② 服务端回推客户端的 Callback AIDL 应优先声明 **`oneway`**，或由独立工作线程异步派发；③ 服务端 `onTransact()` 严禁同步切主线程等待返回或持锁执行磁盘/网络 I/O。

### 3.3 `oneway` 异步背压与进程 Freezer（冻结）陷阱

- **`oneway` 并非无限容量通道**：进程 Binder `mmap` 空间约 `1 MiB`（`1024 KB - 8 KB`），其中 `oneway` 异步事务最多只能占用一半（约 `508 KB`）。高频推送大 Parcel 异步回调会迅速触发 `TransactionTooLargeException` / `-ENOSPC` 或内核 `BR_ONEWAY_SPAM_SUSPECT` 告警并拖垮对端消费。
- **进程 Freezer（cgroup v2 冻结）**：Android 11+ 引入 Cached Apps Freezer（AAOS 13 `CachedAppOptimizer` 默认开启 Freezer）。若前台进程向已被冻结的后台进程发同步 Binder，或后台进程积压大量 `oneway` 事务，会造成阻塞延迟或 `DEAD_OBJECT`；主日志中的 `Frozen: true/false` 字段可直接用于核查案发瞬间目标进程是否处于冻结态。

---

## 四、多媒体共享服务阻塞（主线案例中游实证）

Android 中所有应用对音视频与相机硬件的访问都经 Binder 汇聚至全机共享的系统守护进程：

- `MediaPlayer` → `/system/bin/mediaserver`（`MediaPlayerService`）
- `AudioManager` / `AudioTrack` / `SoundPool` → `/system/bin/audioserver`（`AudioFlinger` / `AudioPolicyService`）
- `Camera2` → `/system/bin/cameraserver`
- 硬件编解码 → `media.codec`（OMX / Codec2 HAL）

### 4.1 高频踩坑点

- **主线程调用 `MediaPlayer.create()` / `prepare()` / `stop()` / `release()`**：`create()` 内部连续触发同步 `setDataSource()` 与同步 `prepare()`，全程走同步 IPC。
- **主线程调用 `AudioManager.requestAudioFocus()` / `setParameters()`**：遇上蓝牙切换、车机倒车混音或 Audio HAL 阻塞直接卡死。
- **主线程调用 `CameraManager.openCamera()` / `CameraDevice.close()`**：释放底层 ISP/V4L2 管道极易耗时数秒。

### 4.2 主线案例 `com.yadea.launcher` → `mediaserver`（PID 731）全景串联

```mermaid
sequenceDiagram
    participant L as com.yadea.launcher (PID 4772) UI 主线程
    participant K as Linux Binder 驱动 (/dev/binder)
    participant M as /system/bin/mediaserver (PID 731) 共享服务
    participant C as media.codec (PID 777) 硬件编解码 HAL

    Note over M,C: 此前视频播放触发 media.codec 驱动死等<br/>mediaserver 全部 16 个常规 Binder 线程耗尽于 NuPlayerDriver::reset()
    L->>K: 1. PetSoundPlayer.play -> MediaPlayer.create() (BpMediaPlayerService::create)
    K-->>M: 2. 投递至 mediaserver todo 队列 (常规空闲线程数为 0，无法调度)
    Note over L: 3. Launcher 主线程阻塞于 waitForResponse() 13 s -> Input ANR
```

- **因果隔离核心教训**：Launcher 只是播放本地极短的提示音，从未触发视频解码故障；但因 `mediaserver` 全机共享，系统内任意其他视频模块把 `media.codec` 和 `mediaserver` 拖垮后，只要 Launcher 在主线程发起一次同步 `MediaPlayer` 调用就会被立刻连坐卡死。

---

## 五、渲染与显示链路引发的上层 ANR

UI 主线程与渲染管线的强同步同样高频制造 ANR（底层机制可衔接 [Android 显示与渲染全链路](../Android显示与渲染全链路/README.md)）：

### 5.1 UI 主线程与 `RenderThread` 同步阻塞（`syncFrameState`）

硬件加速渲染每帧需在主线程调用 `HardwareRenderer.nSyncAndDrawFrame()` 与 `RenderThread` 同步绘制状态，未完成前主线程卡在 `libhwui.so (DrawFrameTask::postAndWait)` → `pthread_cond_wait`。

**排查动作**：见到 `nSyncAndDrawFrame`，**立刻在同一进程区块内查找 `"RenderThread"`**！常见根因：
1. `RenderThread` 卡在 `BLASTBufferQueue` / `SurfaceFlinger` 的 **`dequeueBuffer()`**（GPU 积压或合成器停滞导致无空闲 `GraphicBuffer` 归还）。
2. `RenderThread` 卡在超大纹理上传、Shader 同步编译或 GPU 内核 `Fence` 等待（`dma_fence_default_wait`）。

### 5.2 `SurfaceView` 生命周期互锁与 `SurfaceFlinger` 同步阻塞

- **`SurfaceView.surfaceDestroyed()` 互锁**：系统在主线程要求销毁 `Surface` 前独立绘制线程必须停手；若主线程在 `surfaceDestroyed()` 中 `join()` / 持锁等绘制线程退出，而绘制线程正卡在 `lockCanvas()` 或同步切主线程查状态，立刻形成双线程死锁。
- **`SurfaceFlinger` 合成阻塞**：窗口布局 `WMS.relayoutWindow` 或同步提交 `SurfaceControl.Transaction.apply(true)` 时，若 `SurfaceFlinger` 因 HWC / DRM 驱动卡死，主线程卡在 `BpSurfaceComposer` / `BpSurfaceComposerClient` 的 `waitForResponse`，引发黑屏或大面积窗口 ANR。

---

## 六、本章小结

| 主线程阻塞特征 | 第一跳追踪目标 | 核心核查项 |
| :--- | :--- | :--- |
| `waitForResponse` / `transactNative` + `BpXxx` | 对端进程（`system_server` / `mediaserver` / `audioserver` / `SurfaceFlinger`） | 核查常规空闲 Binder 线程数 → 查全局锁 / 双向锁环 / 下游 `waitForResponse` |
| `nSyncAndDrawFrame` → `DrawFrameTask::postAndWait` | 同进程 `"RenderThread"` | 查 `dequeueBuffer`、Shader/纹理上传、GPU Fence 或 `SurfaceFlinger` |
| `surfaceDestroyed` → `pthread_mutex_lock` / `Object.wait` | 同进程自定义渲染线程（GLThread / 3D 引擎线程） | 检查是否与主线程存在双向同步等待环 |

在主线案例中，我们已从 Launcher 跳进 `/system/bin/mediaserver`（PID 731）并证实其常规 Binder 池耗尽。下一章 [06. Native 锁链与内核 D 状态](06-Native锁链与内核D状态.md) 将继续穿透 `mediaserver`、`media.codec` 三层 C++ 互斥锁，直抵 Linux 内核 V4L2 驱动完成终极闭环。
