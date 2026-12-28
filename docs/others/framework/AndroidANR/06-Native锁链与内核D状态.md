# 06. Native 锁链与内核 D 状态

> [上一篇：05. 跨进程 Binder 与渲染阻塞](05-跨进程Binder与渲染阻塞.md) · [目录总纲](README.md) · [下一篇：07. AAOS 整车 ANR 场景](07-AAOS整车ANR场景.md)
>
> 当阻塞链穿透到 C/C++ Native 服务、HAL 进程乃至 Linux 内核驱动时，Java 层熟悉的 `waiting to lock <0x...> held by thread N` 彻底消失，真正卡死的内核线程甚至会在用户态堆栈里完全“隐身”。本章承接主线案例后半程，提炼 **Native 下游出口检索、指令字节偏移（`+offset`）互斥锁链推导、`Waiting Channels` 差集检出内核 `D` 状态、以及多源日志时间线闭环** 四大底层排障技法。

---

## 一、从百余条 Native 线程中快速锁定下游出口

进入 `/system/bin/mediaserver`（主线 PID 731）后，进程内常驻与动态线程常超百条。按 **3 步过滤法** 可在 1 分钟内精准收敛：

### 1.1 第一步：确认上游入口阻塞点并建立内部线程模型

主线 PID 731 中，全部 16 个常规 Binder 线程（`mediaserver` 731 与 `binder:731_*`）均停在：

```text
#02 libc.so (pthread_cond_wait+72)
#03 libmediaplayerservice.so (android::NuPlayerDriver::reset()+612)
#04 libmediaplayerservice.so (android::MediaPlayerService::Client::disconnect()+476)
#05 libmedia.so (android::BnMediaPlayer::onTransact(...)+172)
```

对照 AOSP 架构：`NuPlayerDriver::reset()` 向该播放实例的内部 `ALooper` 线程组投递 `kWhatReset` 消息后，在 `mCondition.wait(mLock)` 上同步等待关闭完成。每个 `NuPlayer` 实例创建时会连续派生一组工作线程：`MediaClock` → `NuPlayerDriver` → `generic` → `NuPlayerRendere` → **`NPDecoder`** → `NPDecoder-CL` → **`CodecLooper`**（运行 `ACodec`，经 HIDL 调用底层 OMX）。

### 1.2 第二步：区间搜索 `waitForResponse`，秒筛全部对外阻塞出口

在 PID 731 区块内（主线 `L28990–L30990`）直接搜索 **`waitForResponse`**，跳过 90% 停在 `ALooper::loop()` 空闲等待的线程，搜索结果全部命中 `CodecLooper` 且呈现鲜明的结构分化：

- **批量同构阻塞（十余路）**：`sysTid=31059`、`31655`、`31772`、`32710` 等全部阻塞于 **`BpHwOmx::_hidl_allocateNode`**（申请新建解码器）。
- **唯一异构阻塞（仅 1 路）**：**`sysTid=31406`**（`L30572–L30588`），阻塞于 **`BpHwOmxNode::_hidl_freeNode`**（释放销毁解码器）：

```text
#02 libhidlbase.so (android::hardware::IPCThreadState::talkWithDriver(bool)+204)
#03 libhidlbase.so (android::hardware::IPCThreadState::waitForResponse(...)+124)
#05 libhidlbase.so (android::hardware::BpHwBinder::transact(...)+76)
#06 android.hardware.media.omx@1.0.so (BpHwOmxNode::_hidl_freeNode(...)+232)
#07 libmedia_omx.so (LWOmxNode::freeNode()+104)
#08 libstagefright.so (ACodec::BaseState::onMessageReceived(...)+920)
```

> **核心直觉（多数从属、唯一疑源）**：同一服务出现十余路齐刷刷阻塞在新建操作（`allocateNode`），而唯一一路阻塞在销毁临界区（`freeNode`）时，后者极大概率正在对端进程持有共享全局锁，其余十余路皆为锁外次生受害者。

### 1.3 第三步：利用连续 `sysTid` 归属关系还原完整线程组

Linux 内核全局单调递增分配 `sysTid`。核查 `31406` 紧邻的连续编号（`L30510–L30588`），完整还原同一播放实例内的传导链：

| 线程名与 `sysTid` | 当前栈顶行为 | 阻塞关系 |
| :--- | :--- | :--- |
| `"MediaClock"` (`31399`) ~ `"NuPlayerRendere"` (`31403`) | `ALooper::loop()` | 同实例辅助循环线程 |
| **`"NPDecoder"` (`31404`)** | `NuPlayer::Decoder::onShutdown()` → `MediaCodec::release()` → `AMessage::postAndAwaitResponse()` | 同步等待 `CodecLooper`（`31406`）释放完成 |
| **`"CodecLooper"` (`31406`)** | `LWOmxNode::freeNode()` → `BpHwOmxNode::_hidl_freeNode()` → `waitForResponse()` | 跨进程同步等待 `media.codec`（PID 777）返回 |

将 `BpHwOmx` 替换为 `BnHwOmx` 搜索，完成第二跳直达 `media.codec`（PID 777，`L31577`）。

---

## 二、Native 互斥锁链推导术：指令字节偏移量（`+offset`）比对法

进入 `media.codec`（PID 777）后，几乎所有活跃线程都卡在 `libc.so (pthread_mutex_lock+58)`。由于 `pthread_mutex_t` 基于用户态原子变量 + `futex` 实现，`debuggerd` 不会打印锁地址与持锁者 ID。

### 2.1 推导数学原理

在同一份 `.so` 二进制镜像中，函数内部的指令字节偏移（符号后 `+数字`）是唯一且固定的。对于不可重入的 `android::Mutex` / `std::mutex`（RAII 封装 `Mutex::Autolock` 在入口加锁、函数返回解锁）：

- **线程 A** 阻塞于 `Func + 38` → `pthread_mutex_lock`，说明 `Func` 在偏移 `+38` 处请求互斥锁 `L`。
- **线程 B** 的调用栈包含 `Func + 324` 且已进入深层子函数，说明线程 B **已越过 `+38` 的加锁点且尚未退出 `Func`**，由此严格推导出：**线程 B 必然正持有互斥锁 `L`**。

### 2.2 主线案例 `media.codec`（PID 777）三层锁链严密闭环

1. **第 1 层等待者（17 个 `HwBinder:777_*` 线程）**：
   - 栈顶：`pthread_mutex_lock+58` ← `Omx::allocateNode+38` ← `BnHwOmx::_hidl_allocateNode`。
   - **结论**：进入 `allocateNode` 仅 `+38` 字节即卡住，全部等待第 1 把全局锁 **`Omx::mLock`**。
2. **第 2 层（持锁 1、等锁 2）：主线程 `"omx@1.0-service" sysTid=777`**（`L31582–L31597`）：
   - 栈顶：`pthread_mutex_lock+58` ← `OMXStore::makeComponentInstance+50` ← **`Omx::allocateNode+324`**。
   - **结论**：已越过 `+38` 到达 `+324`，证明 **`sysTid=777` 持有 `Omx::mLock`**；并在 `makeComponentInstance + 50` 处等待第 2 把全局锁 **`OMXStore::mLock`**。
3. **第 3 层（持锁 2、等锁 3）：`"HwBinder:777_4" sysTid=21480`**（`L31691–L31715`）：
   - 栈顶：`pthread_mutex_lock+58` ← `/vendor/lib/libomxvcodec.so (vda_component_Destructor+118)` ← `OMX_FreeHandle+42` ← **`OMXStore::destroyComponentInstance+78`** ← `Omx::freeNode+420` ← `BnHwOmxNode::_hidl_freeNode`。
   - **结论**：正在处理 `mediaserver`（`31406`）的 `freeNode`；`makeComponentInstance` 与 `destroyComponentInstance` 共用 `OMXStore::mLock`，其已深入 `+78` 调用至厂商解码库，证明 **`sysTid=21480` 持有 `OMXStore::mLock`**；它在 `vda_component_Destructor + 118` 等待第 3 把锁——**该视频解码器组件实例的内部互斥锁**。

```mermaid
flowchart LR
    L1["17 个 HwBinder:777_* (Omx::allocateNode +38)"] -->|"等 Omx::mLock"| L2["主线程 777 (持 Omx::mLock +324, 等 makeComponentInstance +50)"]
    L2 -->|"等 OMXStore::mLock"| L3["HwBinder:777_4 / 21480 (持 OMXStore::mLock, 等 vda_component_Destructor +118)"]
    L3 -->|"等组件实例锁"| L4["用户态堆栈断头 -> 核对 Waiting Channels 差集"]
```

---

## 三、`Waiting Channels` 差集检出内核 `D` 状态元凶

当 Native 锁链追到最内层却在用户态堆栈“断头”找不到持锁线程时，**立刻比对用户态堆栈清单与进程底部 `Waiting Channels` 清单的 `sysTid` 差集**。

### 3.1 主线案例差集实证（`L32068–L32070`）

按 `sysTid` 升序对照 `pid 777` 两份清单：

- **用户态堆栈区**：`sysTid=21480`（`HwBinder:777_4`）之后直接跳到 `sysTid=31422`（`OMXCallbackDisp`）。
- **`Waiting Channels: pid 777`**：

```text
sysTid=21480     futex_wait_queue_me          // 对应 pthread_mutex_lock，等组件实例锁
sysTid=31421     vb2_wait_for_all_buffers     // ★ 差集检出的内核 D 状态死等线程
sysTid=31422     futex_wait_queue_me          // 同组件配套的 OMXCallbackDisp 线程
```

### 3.2 底层机理与跨进程 `sysTid` 时序双重印证

1. **为什么抓得出来**：如 [02 章](02-Trace捕获与现场结构.md) 核验 `debuggerd_client.cpp:314`，`get_wchan_data()` 先于发信号直接读取 `/proc/777/task/31421/wchan`，不受 `D` 状态（`TASK_UNINTERRUPTIBLE`）屏蔽信号的影响；而后续 `debuggerd` 信号抓栈因 `31421` 拒绝响应信号只能超时跳过。
2. **内核函数语义**：`vb2_wait_for_all_buffers` 位于 Linux V4L2 `videobuf2` 子系统。解码器停流或销毁缓冲区队列（`VIDIOC_STREAMOFF` / `vb2_queue_release`）时，内核死等 VPU 硬件驱动通过 `vb2_buffer_done()` 归还全部已入队缓冲区；只要驱动或硬件漏还任意 1 帧，线程永久卡死。
3. **跨进程 `sysTid` 创建时序锁死因果**：
   - `mediaserver`（PID 731）创建该异常播放实例：`31399` ~ **`31404`（`NPDecoder`）** → **`31406`（`CodecLooper`）**；
   - 数毫秒后 `media.codec`（PID 777）为同一实例创建：**`31421`（V4L2 解码线程）** → `31422`（`OMXCallbackDisp`）。
   - 至此 100% 证据闭环：`31421` 持组件锁陷入 V4L2 停流死等 → 锁死析构线程 `21480` → 锁死 `media.codec` 全局锁 → 耗尽 `mediaserver` 常规 Binder 池 → 锁死主线程调 `MediaPlayer.create()` 的 `com.yadea.launcher`。

---

## 四、Linux 内核 `Waiting Channels` (`wchan`) 速查字典

| 内核 `wchan` 函数 | 所属子系统 | 精确含义与排查指向 |
| :--- | :--- | :--- |
| **`ep_poll`** / **`do_epoll_wait`** | `epoll` 事件循环 | 正常空闲待命（如 `Looper.nativePollOnce` 等消息） |
| **`binder_thread_read`** | Binder 驱动 | Binder 读等待；**必须回用户态栈区分** `getAndExecuteCommand`（空闲）与 `waitForResponse`（同步阻塞） |
| **`futex_wait_queue_me`** / **`futex_wait`** | 用户态同步原语 | `pthread_mutex_lock` / `pthread_cond_wait` / Java `synchronized` / `Unsafe.park` |
| **`vb2_wait_for_all_buffers`** | V4L2 `videobuf2` | 视频编解码器或摄像头停流死等硬件还 buffer（`D` 状态，主线根因，归属 VPU/ISP BSP 驱动） |
| **`dma_fence_default_wait`** / **`i915_request_wait`** | DRM / GPU 同步 | 等待 GPU 渲染或显示合成 `Fence` 信号超时，归属 GPU / Display 驱动或 `SurfaceFlinger` |
| **`blk_mq_get_tag`** / **`io_schedule`** / **`wait_on_page_bit`** | 块设备与存储 I/O | 阻塞在 eMMC / UFS 块队列或页缓存回写（`D` 状态），常见于高 `iowait` 或存储拥塞 |
| **`ext4_sync_file`** / **`jbd2_log_wait_commit`** | ext4 / f2fs 文件系统 | 阻塞在日志提交或 `fsync()`，常见于主线程 SP / SQLite 落盘撞上存储写放大 |
| **`shrink_node`** / **`balance_dirty_pages`** / **`direct_reclaim`** | 内存直接回收 | 低内存触发同步页面回收或脏页回写节流（`D` 状态），伴随 PSI memory/io 飙升 |
| **`__mutex_lock.isra`** / **`rwsem_down_write_slowpath`** | 内核互斥锁 / 读写信号量 | 争抢驱动内核锁或 `mmap_lock`，需结合 `dmesg` / SysRq-W 查看内核调用栈 |
| **`pipe_read`** / **`unix_stream_read_generic`** | 管道 / Unix Socket | 等待管道或本地 Socket 对端写入（如 `InputChannel` 或自建 Socket） |

---

## 五、结合 `logcat`、`events` 与 `dmesg` 补齐触发时间线

当 Trace 锁定根因节点后，向 BSP 或上游团队交单还需补齐“**谁在何时做了什么操作触发该故障**”：

1. **计算精确时间锚点**：主线 `08:03:10.315 - 13000 ms` → 锁定 Launcher 阻塞起点 **`08:02:57`**。
2. **查 `events` 日志对齐系统时间线**：关键词 `am_anr`、`am_proc_start`、`am_proc_died`、`binder_sample`、`dvm_lock_sample`。
3. **查 `main` / `system` 日志双向验证**：
   - 验证应用侧：在 `08:02:50 ~ 08:03:15` 检索 `Pet_SoundPlayer`，确认调用 `MediaPlayer.create()` 后无返回。
   - 溯源底层触发者：往前检索 `31404`、`31421`、`NuPlayerDriver`、`omxvcodec`，还原创建 `31421` 时刻播放的视频源、封装格式与发起进程。
4. **查内核 `dmesg` 提取驱动原始证据**：关键词 `vb2`、`vpu`、`vdec`、`hung_task`（Linux 内核线程处于 `D` 状态超 120 s 会自动打印 `INFO: task ... blocked for more than 120 seconds` 完整内核栈）、`mmc`/`ufs`、`thermal`。调试版本上若现场可复现，可执行 `echo w > /proc/sysrq-trigger` 直接在 `dmesg` 打印全部阻塞任务的内核栈。
