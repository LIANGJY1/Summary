# 07. AAOS 整车 ANR 场景

> [上一篇：06. Native 锁链与内核 D 状态](06-Native锁链与内核D状态.md) · [目录总纲](README.md) · [下一篇：08. 工程治理与监控工具链](08-工程治理与监控工具链.md)
>
> 智能座舱 (AAOS, Android Automotive OS) 具备**多域总线交互（VHAL / CAN / 以太网）、多音区与倒车高优硬件抢占、一芯多屏 + 3D 渲染引擎、长待机电源状态机（STR / Deep Sleep / Garage Mode）、以及严苛的车规硬件与温控约束**。本章系统梳理 AAOS 整车特有的 6 大类 ANR 场景，并给出跨团队、跨设备（应用 vs 平台/OEM）的科学定责方法。

---

## 一、`CarService` 与 VHAL 同步读写阻塞

座舱应用（空调、车控、仪表、语音、桌面卡片）经 `CarPropertyManager`、`CarHvacManager`、`CarAudioManager` 调用常驻进程 **`com.android.car`（`CarService`）**，`CarService` 再经 AIDL/HIDL 访问底层 **车辆硬件抽象层 (VHAL, Vehicle Hardware Abstraction Layer)** 与微控制单元 (MCU, Microcontroller Unit) / CAN 总线：

```mermaid
flowchart LR
    A["座舱应用主线程 CarPropertyManager.getProperty()"] -->|"同步 Binder (/dev/binder)"| B["com.android.car (CarService)"]
    B -->|"同步 AIDL/HIDL (/dev/hwbinder)"| C["VHAL 进程"]
    C -->|"SPI / UART / SOME-IP / CAN"| D["MCU / 车身域控制器"]
```

### 1.1 高频车机触发点

1. **主线程调用废弃同步重载 `Car.createCar(context)`**：开机期 `CarService` 未就绪或重连 VHAL 时直接卡死主线程。
2. **主线程同步 `getProperty()` / `setProperty()`**：不少车厂 VHAL 对 `get()` 采用**透传同步等 MCU 回包**策略（非读本地缓存）。一旦 CAN 繁忙、MCU 升级/重启或 ECU 节点掉线，单次阻塞达 5–10 s 直接击穿 Input ANR 红线。
3. **`CarService` 共享池连坐雪崩**：全车十余个座舱应用共用 `com.android.car`；VHAL 变慢时多应用并发调用瞬间耗尽 `CarService` Binder 线程池，引发**整车座舱应用集体 ANR**（与主线 `mediaserver` 连坐 Launcher 同构）。

### 1.2 指纹与治理

- **Trace 指纹**：应用主线程卡在 `ICarProperty$Stub$Proxy.getProperty` → `com.android.car` 大量 Binder 线程卡在 `VehicleStub` / `BpHwVehicle::_hidl_get` → VHAL 卡在串口/SPI 读或内部锁。
- **治理**：① 强制使用异步 `Car.createCar(context, handler, waitTimeoutMs, statusChangeListener)`；② 车控状态统一走 `registerCallback()` 订阅推送 + 本地内存缓存，严禁在 UI 绘制或主线程初始化同步 `getProperty()`；③ `setProperty()` 下沉至单线程串行队列。

---

## 二、多音区音频路由、共享媒体与倒车/AVM 硬件抢占

1. **共享媒体与硬件 VPU 抢占（主线案例归属类）**：
   - 座舱同时运行导航、音乐、视频、桌面 3D 萌宠音效、语音、行车记录仪 (DVR) 与 360 环视 (AVM)。车机 SoC（如 UNISOC `uis7870`、高通 `SA8155P`/`SA8295P`）硬件 VPU 实例紧缺，高频切换或倒车打断易触发 V4L2 驱动缓冲区泄漏（主线 `sysTid=31421` `vb2_wait_for_all_buffers`），经 `media.codec` → `mediaserver` 拖垮全车在主线程同步调 `MediaPlayer` 的应用。
2. **多音区 `CarAudioService` 与外置功放 DSP 阻塞**：
   - 相比手机，车机增加了主/副驾/后排多音区、外置功放 DSP 路由、倒车雷达/安全提示音及 eCall 强抢占。若应用在主线程同步调用 `requestAudioFocus()` / `abandonAudioFocusRequest()` / `setStreamVolume()`，当 Audio HAL 与外置 DSP 的 I2C/SPI 通信抖动或阻塞时，经 `CarAudioService` → `audioserver` → Audio HAL 逐层挂死应用主线程。

---

## 三、3D 座舱引擎（Kanzi / Unity / Unreal）与一芯多屏合成

### 3.1 常见真实根因

1. **主线程同步加载 3D 资产或持引擎全局锁**：主线程经 JNI 同步加载 `.kzb` 资产包、高精度车模网格或未压缩纹理，或在主线程等待 3D 渲染线程释放帧锁（`pthread_cond_wait` / `std::mutex`）。
2. **一芯多屏 `SurfaceView` / `TextureView` 生命周期互锁**：倒车切屏、熄屏唤醒或分屏变更触发 `surfaceChanged` / `surfaceDestroyed` 时，主线程等待 3D 线程销毁 EGL 上下文，而 3D 线程卡在 `eglSwapBuffers`（`dequeueBuffer` 无缓冲）或同步回查主线程，立即互锁。
3. **共享 `SurfaceFlinger` / HWC 跨屏连坐**：未做 Hypervisor 隔离的一芯多屏架构中，中控与仪表共用同一个 `SurfaceFlinger`；任一屏幕显示驱动或 HWC 原子提交卡死，会拖垮多块屏上所有应用的 `RenderThread` → UI 主线程。

### 3.2 科学排除 3D 引擎误判（回扣主线 `libkanzi.so`）

切忌看到 Trace 头部 `Libraries:` 含 `libkanzi.so` / `libunity.so` 就归咎 3D 引擎：
1. 忽略 `Libraries:`（仅为历史加载清单）；
2. 查 `"main"` 栈顶是否真停在 3D 引擎 JNI 帧或其锁上；
3. 核查 3D 引擎全部工作线程栈（如主线 `L1405–L1638` 显示所有 Kanzi 线程均停在 `pthread_cond_wait` 空闲态），给出无可辩驳的排除证据。

---

## 四、车机电源状态机（STR / Deep Sleep / Garage Mode）与开机风暴

1. **点火 / STR 唤醒并发洪峰**：
   - 唤醒瞬间集中派发 `BOOT_COMPLETED`、电源状态、蓝牙重连、4G/5G、USB 挂载等广播，同时拉起十余个车厂预置服务。CPU 与存储 I/O 瞬时满载，导致：① 静态广播队列积压触碰 10 s / 60 s 广播 ANR；② 应用 `ContentProvider.onCreate()` / `Application.onCreate()` 耗时被放大 3–5 倍，击穿 10 s 发布超时或 `startForegroundService()` 期限。
2. **休眠切换期 Freezer、外设挂起与时钟跳变**：
   - 进入 `SHUTDOWN_PREPARE` / `SUSPEND_ENTER` 时，外设驱动陆续挂起且非白名单应用被 Freezer 冻结；核心应用此时在主线程向即将挂起的底层服务发起同步 IPC 或 `fsync` 极易卡死。
   - **时钟源坑**：STR 唤醒后系统墙钟（`System.currentTimeMillis()`）常因 RTC/NTP/GNSS 对时发生跳变；业务超时与防抖必须基于单调时钟 **`SystemClock.uptimeMillis()`** 或 `elapsedRealtime()`。

---

## 五、车规存储磨损、高温降频、崩溃风暴与 `Watchdog` 整机重启

1. **eMMC 写入放大与高 `iowait`**：车机长期持续落盘行车日志、全量 `logcat`（如主线 `vstgloballogcontrol`）、DVR 与离线地图，易使 eMMC 进入频繁 GC 与写入放大，单次 `fsync()` 从几毫秒飙至数秒，令主线程轻微的 SP/SQLite 写盘瞬间变 `D` 状态 I/O ANR（`ext4_sync_file` / `blk_mq_get_tag`）。
2. **高温热降频（Thermal Throttling）**：夏季座舱暴晒触发温控关大核、压低频，原本常温 1.5 s 的冷启动或复杂布局膨胀至 6 s 直接触发 ANR。Trace 呈 `state=R`、`core` 集中在小核、`utm` 异常拉长，须结合 `dmesg` 热控日志和 Perfetto `CPU Frequency` 交叉确认。
3. **后台缺陷服务循环崩溃（回扣主线 `com.adayo.fotaapp`）**：每 150 ms 崩溃重启一次虽非主线直接根因，但每次崩溃均占用 AMS 全局锁（`handleAppCrashLocked`）、写 DropBox 并重复 `fork` Zygote，长期消耗 15%–30% CPU，极易在低端车机芯片上诱发前台应用 CPU 饥饿或 AMS 锁等待 ANR，必须同步提单清零。
4. **`system_server` `Watchdog` 60 s 整机软重启**：底层 HAL（Audio / Display / VHAL / Sensor）卡死且被 `system_server` 持全局锁同步调用时，30 s 写 `pre_watchdog`，60 s 强杀 `system_server` 引发中控黑屏重进开机动画。按 `Blocked in monitor/handler` → 持锁线程 → `waitForResponse` → `Bp`→`Bn` → `Waiting Channels` 同样一追到底。

---

## 六、整车跨团队定责与“应用 vs 平台”判别规范

整车项目最常见的内耗是应用团队、Framework 团队与 BSP 团队互相“甩锅”。定责必须坚持**证据先于立场**：

1. **区分应用缺陷与平台/BSP 缺陷**：
   - 同机多个无关应用在同一公共路径（如 `mediaserver`、`SurfaceFlinger`、VHAL、块存储）出现相同阻塞 → 指向平台/BSP 公共问题；
   - 单应用独有的 View 遍历、主线程解析、本地锁死锁 → 指向应用自身问题。
   - **重要原则**：像主线案例一样，应用侧通过隔离线程规避了桌面 ANR，只能标为**应用侧防御性隔离/规避**，不能把应用改动当作底层驱动根因已修复——BSP 的 VPU 驱动死等仍须独立闭环！
2. **跨版本与跨设备固定环境变量**：提交平台侧分析时必须附带 `build fingerprint`、内核版本、ART/APEX 版本、温度/频率状态与同设备对照样本。
3. **整车场景定责速查表**：

| 整车特色场景 | 应用主线程指纹 | 下游核查链路 | 双线定责与治理 |
| :--- | :--- | :--- | :--- |
| **车控属性阻塞** | `ICarProperty$Stub$Proxy.getProperty` | `com.android.car` → VHAL | 应用改异步订阅缓存 + VHAL 消除同步等 MCU |
| **媒体与多音区级联** | `BpMediaPlayerService` / `BpAudioPolicyService` | `mediaserver`/`audioserver` → `media.codec`/Audio HAL | 应用音视频全生命周期离主线程 + BSP 修 VPU/DSP 驱动 |
| **3D 引擎与多屏合成** | `nSyncAndDrawFrame` / `surfaceDestroyed` / 3D JNI | 渲染线程 → `surfaceflinger` → HWC | 应用解耦主线程渲染锁 + 图形团队修 HWC/DRM |
| **STR 唤醒与开机风暴** | `onReceive` / `Application.onCreate` | `BroadcastQueue` + `CPU usage` + `PSI` | 控开机自启白名单、分级延迟初始化与异步广播 |
| **eMMC 写放大与高温降频** | `QueuedWork` / SQLite / `state=R` 小核 | `Waiting Channels` (`ext4_sync_file`) + `dmesg` | 清理主线程 I/O + 系统控日志写盘频次与热策略 |
