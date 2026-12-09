# 第 2 章 共享内存与同步原语：`Gralloc`、`dma_buf` 与 `Sync Fence`

算一笔简单的账：一块 `2560×1440` 的 `RGBA_8888` 画面大约占 `14.7 MB`，在 120Hz 刷新率下，每秒需要搬运超过 `1.7 GB` 的像素数据。如果应用画完一帧需要 `memcpy` 给 `SurfaceFlinger`，`SurfaceFlinger` 再拷贝给硬件合成器，CPU 和内存总线早就瘫痪了。

**Android 图形栈是怎么做到一块图形内存从 App 诞生、交给 SF、再直通显示硬件全程零拷贝（Zero-Copy）的？CPU、GPU 和显示控制器同时盯着同一块内存，又靠什么机制保证“没画完不准读、还在显示不准覆写”？** 本章穿过用户态 `GraphicBuffer` 与 `Fence`，直抵 Linux 内核 `dma_buf` 与 `dma_fence` 源码。

---

## 2.1 `GraphicBuffer` 与 `Gralloc`：跨进程零拷贝的载体

**`GraphicBuffer` 是 Android 图形缓冲区的统一抽象，它通过 `Gralloc` HAL 从内核 `dma-heap` 分配物理或 IOMMU 连续内存，并以 `native_handle_t` 封装文件描述符（fd）实现跨 Binder 零拷贝传递。**

当应用渲染引擎（如 HWUI）或 `BLASTBufferQueue` 需要一块新画布时，最终调用 `GraphicBufferAllocator::allocate()`（`frameworks/native/libs/ui/GraphicBufferAllocator.cpp:176-182`）：

```cpp
status_t GraphicBufferAllocator::allocate(uint32_t width, uint32_t height, PixelFormat format,
                                          uint32_t layerCount, uint64_t usage,
                                          buffer_handle_t* handle, uint32_t* stride,
                                          std::string requestorName) {
    return allocateHelper(width, height, format, layerCount, usage, handle, stride, requestorName,
                          true);
}
```

这里最关键的参数不是宽高，而是 **`usage` 标志位**（例如 `GRALLOC_USAGE_HW_RENDER | GRALLOC_USAGE_HW_COMPOSER`）：
- `Gralloc` 分配器必须同时看懂“谁要写（GPU/CPU/Camera）”和“谁要读（GPU/HWC-DPU）”，从而决定内存从哪块内存池分配（连续物理内存 CMA 还是带页表的 System Heap）、要不要支持硬件压缩（如 AFBC/UBWC）、以及采用哪种 CPU Cache 策略；
- 分配成功后，返回的 `buffer_handle_t`（`native_handle_t`）里装着对应内核 **`dma_buf` 的文件描述符 `fd`** 以及元数据（宽、高、stride、format）；
- 当 `GraphicBuffer` 通过 Binder 跨进程从 App 传给 `SurfaceFlinger` 时，Binder 驱动在内核里把 `fd` 复制一份映射到 SF 进程的文件描述符表中，并通过 `Gralloc Mapper` 的 `importBuffer()` 映射到 SF 或 HWC 的地址空间——**几十兆字节的像素数据自始至终稳稳躺在原处，零次内存拷贝！**

---

## 2.2 内核 `dma_buf` 与 Cache 一致性：脏块花屏的隐形推手

**`dma_buf` 是 Linux 内核用于跨驱动、跨进程共享缓冲区的通用框架；但因为 CPU 有多级高速缓存（L1/L2/L3 Cache），CPU 写完内存如果没刷回主存，GPU 或 DPU 读到的就是“半新半旧的残缺马赛克”。**

在内核 `K:drivers/dma-buf/dma-buf.c:397-428` 中，用户态通过 `ioctl(fd, DMA_BUF_IOCTL_SYNC, &sync)` 控制 CPU 与硬件设备之间的缓存一致性：

```c
if (sync.flags & DMA_BUF_SYNC_END)
    ret = dma_buf_end_cpu_access(dmabuf, direction);
else
    ret = dma_buf_begin_cpu_access(dmabuf, direction);
```

- 当应用使用软件绘制（`Canvas.lockCanvas`）或 JNI 用 CPU 直接修改 `GraphicBuffer` 时，`Gralloc::lock()` 会触发 `DMA_BUF_SYNC_START`（若之前被 GPU 写过则使 CPU Cache 失效，防止读到旧缓存）；
- CPU 写完调用 `unlockAndPost()` 时，触发 `DMA_BUF_SYNC_END` 执行 Cache Clean，把 CPU Cache 里还没落盘的像素行全部刷进主存 DDR，确保后续 DPU/GPU 能读到完整的新画面。一旦某家驱动或自定义 Native 代码绕过了标准 `lock/unlock` 流程而漏掉 `SYNC`，屏幕上就会出现规律性的**64 字节条块状脏数据花屏**。

---

## 2.3 同步栅栏 `Sync Fence` 与内核 `dma_fence`：异步并发的红绿灯

**为了不让 CPU 死等 GPU 画完再提交帧，Android 用文件描述符封装内核 `dma_fence` 信号量，让 `GraphicBuffer` 带着“未完待续的凭证”提前流转，消费者真正要读像素之前再按需等待。**

整个显示全链路共有三类核心 Fence 在接力跑：

| Fence 类型 | 谁签发（Signaler） | 谁等待（Waiter） | 核心语义 |
| --- | --- | --- | --- |
| **`AcquireFence`** | **生产者**（App GPU / 视频解码器） | **消费者**（SF `RenderEngine` 或 HWC-DPU） | “Buffer 我先交给你，但 GPU 还没画完；等这个绿灯亮了你才能读像素！” |
| **`ReleaseFence`** | **消费者**（SF / HWC-DPU 上一轮展示结束） | **生产者**（App `dequeueBuffer` 复用画布） | “上一帧显示完毕，Buffer 退还给你；等这个绿灯亮了你才能往里画新帧！” |
| **`PresentFence`** | **显示硬件**（DRM/KMS 在 VBlank 原子切换完成） | **`SurfaceFlinger` (`VSyncReactor` / `FrameTimeline`)** | “这一整批图层已经真正在屏幕物理刷新生效了，记录精确上屏时间戳！” |

在用户态 `frameworks/native/libs/ui/Fence.cpp:48-55` 中，`Fence::wait()` 本质上只是对内核 `sync_file`（`K:drivers/dma-buf/sync_file.c`）包装的 `dma_fence` fd 调用 `sync_wait(mFenceFd, timeout)`；而在内核 `K:drivers/dma-buf/dma-fence.c` 中，当 GPU 渲染完成中断或显示硬件 VBlank 中断触发时，驱动调用 `dma_fence_signal(fence)` 将状态置为已触发并唤醒阻塞线程。

```mermaid
sequenceDiagram
    participant CPU as "App RenderThread"
    participant GPU as "GPU 硬件队列"
    participant SF as "SurfaceFlinger / HWC"
    participant DPU as "DPU 显示控制器"

    CPU->>GPU: "1. 提交绘制命令 (异步立刻返回, 生成 AcquireFence_N)"
    CPU->>SF: "2. Transaction::setBuffer(Buffer_N, AcquireFence_N)"
    Note over GPU,SF: "CPU 已经去忙下一帧，GPU 仍在画 Buffer_N"
    SF->>DPU: "3. presentDisplay() 把 Buffer_N + AcquireFence_N 交给内核 DRM"
    DPU-->>DPU: "4. 等待 AcquireFence_N 亮绿灯后开始扫描上屏"
    DPU-->>SF: "5. VBlank 生效: 签发 PresentFence_N & 上一帧 ReleaseFence_{N-1}"
    SF-->>CPU: "6. 通过 TransactionCompletedListener 归还 Buffer_{N-1} + ReleaseFence_{N-1}"
```

这套机制一旦打破，哪怕只差几百微秒，都会立即引发灾难：
- 如果消费者**漏等 `AcquireFence`**：DPU 直接开始扫描 GPU 还没画完的缓冲，画面上半截是上一轮残留或黑块、下半截是新内容，或者出现花屏碎片；
- 如果生产者**漏等 `ReleaseFence`**：App 往正在被屏幕扫描的 Front Buffer 里疯狂写新像素，屏幕瞬间撕裂甚至花屏。

> **车机差异提示**：在 AAOS 车机多路摄像头环视（AVM）或高负载多屏并行时，最怕某路硬件驱动忘记调用 `dma_fence_signal()`。在 `Fence.cpp:61-65` 中，`waitForever()` 每隔 `3000ms` 会打印 `ALOGE("waitForever: ... fence didn't signal in 3000 ms")` 并附带 `sync_file` 里的驱动名与时间线名，这是排查 GPU Hang 或显示驱动死锁的黄金线索。

---

## 2.4 实战排查与避坑指南

### 场景 1：画面突然完全卡死不动，logcat 周期性刷出 `fence didn't signal in 3000 ms`
- **现象**：整个界面或某路视频画面彻底冻结，每隔 3 秒 logcat 打印一次 `Fence::waitForever` 超时告警。
- **根因**：上游硬件（GPU、Video Decoder 或 HWC）承诺在某条时间线上触发 `dma_fence_signal()`，但因为 GPU Hang、驱动中断丢失或死锁，该 Fence 永远处于未激活（`status=0`）状态，导致消费者或生产者线程死等。
- **排查命令**：
  ```bash
  adb logcat | grep -E "didn't signal|sync point: timeline"
  adb shell cat /sys/kernel/debug/sync/info   # 视内核调试开关查看未触发的 sync_fence
  ```
- **结论**：根据日志中的 `timeline(<name>) drv(<driver_name>)` 直接锁定是 GPU 驱动、编解码器还是 Display DPU 未能按时发信号。

### 场景 2：图形内存（DMA-BUF）持续上涨，最终整机 OOM 或黑屏崩溃
- **现象**：切换页面或视频播放几十分钟后，`Native` 内存看似不高，整机可用内存却耗尽报错 `GraphicBufferAllocator::allocate failed`。
- **根因**：`GraphicBuffer` / `Image` / `SurfaceControl` 持有底层的 `dma_buf` fd 未及时 `close()` 或 `release()`，导致内核 `dma_buf` 引用计数无法归零释放。
- **排查命令**：
  ```bash
  adb shell cat /sys/kernel/debug/dma_buf/bufinfo
  adb shell dumpsys SurfaceFlinger --allocated_buffers
  ```
- **结论**：对照 `bufinfo` 中 `exp_name` 与进程占用大小，定位未释放 `HardwareBuffer` / `ImageReader` / `SurfaceControl` 的泄漏点。

---

## 2.5 本章核心要点

1. **`Gralloc` + `dma_buf` 零拷贝**：`GraphicBuffer` 按 `usage` 分配物理/IOMMU 内存，只通过 Binder 传递 `fd` 句柄实现跨进程共享。
2. **Cache 一致性不可绕过**：CPU 读写 `dma_buf` 必须配合 `DMA_BUF_IOCTL_SYNC`，否则极易产生块状脏数据花屏。
3. **三类 Fence 各司其职**：`AcquireFence`（写完再读）、`ReleaseFence`（读完再写）、`PresentFence`（真实上屏），是全链路无锁高并发的基石。

有了零拷贝的画布和红绿灯同步机制，谁来喊出每一帧“开始画”和“开始合成”的口令？下一章，我们沿 `VSync` 的脚步，从物理面板晶振一直追到 Android 13 的软件锁相环。

---

[← 上一章：第 1 章 像素、色彩空间与移动 GPU 管线基础](01-像素色彩空间与移动GPU管线基础.md) | [返回总目录](../README.md) | [下一章：第 3 章 VSync 全链路：从面板晶振到双相位软件时钟 →](03-VSync全链路从面板晶振到双相位软件时钟.md)
