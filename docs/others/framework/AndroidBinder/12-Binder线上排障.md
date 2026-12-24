# 12. 工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链

> **开篇定位**：学透源码的终极价值在于面对线上崩溃、卡顿 ANR、车机跨分区通信异常时能一针见血定位根因。本篇围绕四大高频线上故障（`TransactionTooLargeException`、`oneway` 积压、线程池饥饿 ANR、进程冻结与死亡竞态），给出精准阈值辨析、完整排查工具链以及 AAOS 车机多域架构的工程铁律。

![Binder 线上高频故障归因与诊断工具链全景地图](images/12-binder-troubleshooting-map.png)

---

## 12.1 六个核心数字精准辨析（绝不混用！）

工程排查中最常见的误判就是把不同路径的容量限制和日志阈值混为一谈：

| 关键数字 | 准确归属与源码含义 | 常见误解纠正 |
| --- | --- | --- |
| **约 `1 MiB`**（4KB 页 `1016 KiB` / 16KB 页 `992 KiB`） | `ProcessState` 申请的**单进程总接收映射窗口**（`1 MiB - 2*PAGE_SIZE`） | **不是**“单次调用可安全传 1 MB”！进程内所有并发请求、回复、oneway 与元数据共享这块窗口 |
| **`4 MiB`** | 内核 `binder_alloc_mmap_handler()` 的保护性裁剪上限（`SZ_4M`） | 仅作内核兜底上限，不代表 AOSP 进程默认分配 4 MB |
| **约 `508 KiB`**（总窗口的 `1/2`） | `free_async_space` 异步配额上限 | 与同步事务共用同一棵空闲红黑树，只是额外扣减异步记账预算，不是独立物理内存池 |
| **`300 KiB`** | `kLogTransactionsOverBytes` 大事务告警日志门槛 | 不是硬上限，仅在 `BpBinder`/`BBinder` 打 `Large outgoing/data/reply transaction` 提醒整改 |
| **`16 KiB`** | C++ `Parcel::writeBlob()` 内联 vs 匿名共享内存 fd 分界线 | 仅作用于二进制块 `writeBlob` 路径，普通 `byte[]` 与 `List` 仍内联写入 Parcel |
| **`1000 ms`** | `BBinder` 慢事务日志观察区间（仅含服务端 `onTransact()` 执行耗时） | **不含**到达前的线程排队与编组耗时，不能等同于客户端端到端延迟 |
| **`600 KiB`**（Android 16+，此前 `100 KiB`） | Socket/vsock 上 **RPC Binder** 单包协议上限 | 仅作用于 RPC Binder，不影响普通 `/dev/binder` 内核事务 |

---

## 12.2 故障一：`TransactionTooLargeException` 与 `-ENOSPC`

### 1. 根因拆解
Java 层抛出 `TransactionTooLargeException` 本质上是对底层分配失败（`-ENOSPC`）的上下文推断，常见诱因有三类：
1. **单笔载荷过大**：通过 `Intent` / `Bundle` / `onSaveInstanceState()` 传未压缩 `Bitmap`、巨型 JSON 或无界列表。
2. **并发在途事务叠加 / 内存碎片**：目标进程并发涌入多笔中等事务，或者回复包过大撑爆调用方自己的接收窗口（注意：A 调 B，请求占 B 的窗口，**B 回复 A 占 A 的窗口**）。
3. **高频 `oneway` 占满异步预算**：由于 `oneway` 没有 `reply` 触发立即释放，buffer 必须等服务端处理完发 `BC_FREE_BUFFER` 才归还，高频异步调用极易耗尽 `50%` 异步配额。

> **重要排查边界**：`TransactionTooLargeException` 无法区分是“请求根本没发出去”还是“服务端已执行完毕但回复包过大”，业务侧只能按**“远端状态可能已部分变更”**做幂等补偿！

### 2. 工程正解
- 控制面（方法号、ID、小元数据、fd）走 Binder；
- 数据面（图片、音视频帧、大批量记录、模型权重）改用 **`SharedMemory`（遵循“写入 → 解除映射 → `setProtect(PROT_READ)` 降只读 → 传 fd”最小权限顺序）**、`MemoryFile`、`ContentProvider.openFileDescriptor()`、分页查询或 **FMQ（Fast Message Queue）**。

---

## 12.3 故障二：`oneway` 积压与 `BR_ONEWAY_SPAM_SUSPECT` 治理

1. **准确语义边界**：`oneway` 收到 `BR_TRANSACTION_COMPLETE` 只表示驱动接单入队，**绝不保证服务端已执行、不保证跨 `binder_node` 有序、且服务端异常不会回传**。
2. **垃圾检测触发条件**（详见 [05 篇 5.9 节](05-mmap与一次拷贝.md)）：接收方剩余异步空间 `< 10%`，且同一发送 pid 持有 `> 50` 笔在途异步事务或占用 `> 25%` 总映射区。驱动标记 `oneway_spam_suspect` 并通知发送侧 `libbinder` 打印调用栈。
3. **治理铁律**：不要用 `oneway` 掩盖服务端处理慢（那只会把阻塞转移到内核队列并引发雪崩）；对高频状态回调（如进度条、车速/传感器信号）必须在发送侧做**状态合并覆盖、节流降频、有界队列丢弃策略**。

---

## 12.4 故障三：Binder 线程池饥饿与主线程 ANR

### 1. 准确理解线程池上限
- `DEFAULT_MAX_BINDER_THREADS = 15` 只是驱动经 `BR_SPAWN_LOOPER` 最多按需派生的 lazy 线程数，加上 `startThreadPool()` 主动创建的 1 条主线程，普通进程默认上限通常为 **`15 + 1 = 16`**。
- `system_server` 将其调高为 **`sMaxBinderThreads = 31`**（加上主动线程通常达 **`32`**）；`servicemanager` 则主动覆写为 **`0`**（单线程 Looper）。
- 线程一旦创建通常存活到进程结束，不会自动收缩。

### 2. 饥饿告警与 ANR 根因证据链
- 当进程执行中的 Binder 线程数达到上限并持续超过 `100 ms`，`libbinder` 会打印启发式告警：`binder thread pool (N threads) starved for M ms`。
- **最经典 ANR 现场**：应用主线程在 ANR trace 中停在 `android.os.BinderProxy.transactNative()`。排查必须补齐双端证据链：
  1. 看清主线程正在调**哪个系统服务的哪个方法**；
  2. 去目标进程（如 `system_server`）的 trace 中找对应正在执行该事务的 `Binder:xxx` 线程，看它是**正在等某把 Java/Native 锁**、在做**慢磁盘 I/O / 数据库长事务**，还是**所有 Binder 线程都被占满导致请求根本还在内核 `proc->todo` 排队**！
- **架构禁区**：
  1. **严禁持锁发起跨进程同步 Binder 调用**（极易引发双进程 AB-BA 死锁，或把整条服务线程池全部拖死）；
  2. **盲目调大 `max_threads` 往往无效**：如果 16 条线程全卡在同一把业务锁上，加到 64 条只会让 64 条一起等锁，还会白白放大内存与调度开销。

---

## 12.5 故障四：进程冻结（Freezer）、死亡竞态与 Native 崩溃

1. **Cached App Freezer 进程冻结下的行为**：
   - 当目标后台进程已被内核 `BINDER_FREEZE` 冻结时，向其发起的**同步事务**会直接失败（返回 `BR_FROZEN_REPLY`，不自动唤醒）；
   - 发往被冻结进程的 **`oneway` 异步事务**先暂存进队列，待后续解冻时再投递，但若异步队列堆积满或超时仍会失败并可能触发杀进程策略。因此后台保活/通信设计不能依赖同步调用后台冻结进程。
2. **`linkToDeath()` 注册竞态与正确写法**：
   - `linkToDeath()` 可能在调用瞬间对端就已经死亡而直接抛出 `DeadObjectException`——**调用方必须 `catch` 并立即走“已死重连”分支**，不能假设注册一定成功。
   - `binderDied()` 回调运行在客户端 Binder 线程，内部只做**解绑旧代理、清理引用、触发轻量化异步重连**，绝不在死亡回调里执行阻塞 I/O 或复杂持锁操作。
3. **Native 经典崩溃 `RefBase: object ... with strong count 1 deleted. Double owned?`**：
   - 根因是把已交给 `sp<T>` 智能指针托管的 `BBinder` / `RefBase` 派生对象裸指针重复包装进另一个 `sp<T>`，或在栈上创建了继承 `RefBase` 的对象。永远使用 `sp<T>::make(...)` 在堆上构造并用 `sp<T>::fromExisting(this)`（前提已存在外部强引用）传递。

---

## 12.6 线上诊断工具箱与 AAOS 车机工程铁律

### 1. 常用诊断命令速查

```bash
# 1. 查看已注册的具名系统服务清单 / 检查单个服务 / 调试发起事务
adb shell service list
adb shell service check activity
adb shell service call <service> <code_id> ...

# 2. 查看内核 Binder 实时状态、统计与在途事务（现代内核 binderfs 路径；旧内核在 /sys/kernel/debug/binder/）
adb shell cat /dev/binderfs/binder_logs/state
adb shell cat /dev/binderfs/binder_logs/stats
adb shell cat /dev/binderfs/binder_logs/transactions
adb shell cat /dev/binderfs/binder_logs/failed_transaction_log
adb shell cat /dev/binderfs/binder_logs/proc/<pid>

# 3. 统计 system_server 中最耗时/最高频的 Binder 调用 Top 排行
adb shell dumpsys binder_calls_stats --enable
adb shell dumpsys binder_calls_stats

# 4. Perfetto 抓取跨进程 Binder 完整端到端调用链（同时追踪发送线程 → 驱动排队 → 目标服务端线程）
# 在 Perfetto 配置中开启 ftrace events: binder/binder_transaction, binder/binder_transaction_received,
# binder/binder_transaction_alloc_buf, binder/binder_lock, sched/sched_switch
```

### 2. AAOS 车机与平台开发四条工程铁律

1. **严守三域边界**：Framework 服务走 `/dev/binder`，Vendor 内部服务走 `/dev/vndbinder`，存量 HIDL HAL 走 `/dev/hwbinder`，切勿跨区混用句柄。
2. **跨分区 HAL 首选 Stable AIDL**：新写车机 HAL（如 VHAL 扩展或座舱服务）统一使用 `@VintfStability` + 版本化 Stable AIDL 并登记 VINTF 清单，保障 system 与 vendor 独立 OTA 升级兼容。
3. **控制面与数据面分离**：车机倒车影像、仪表投屏、多音区音频流、传感器高频信号，全部用 Binder 仅做控制面建链与权限校验，持续数据面走 `DMA-BUF`、`SharedMemory` 或 `FMQ`。
4. **服务端鉴权零信任**：任何敏感系统服务方法入口必须用内核注入的 `Binder.getCallingUid()` / `Binder.getCallingPid()`（并在必要时配合 `Binder.clearCallingIdentity()` / `restoreCallingIdentity()` 严控身份切换范围）校验权限，绝不信任客户端参数自报的包名或 UID。

---

## 12.7 本章小结与衔接

至此，从原理到排障的实战闭环已经铸造完成。最后一篇（[13. 知识图谱与高频面试题库全集](13-图谱与面试题库.md)）将整套 13 篇的硬核知识点浓缩为一页全景速查表，并精选 20 道按模块编排的高频面试深挖连环问，助你随时复盘、对答如流。

---

[← 上一篇：11-一次完整远程调用闭环：从startActivity到驱动事务调度](11-远程调用闭环.md) | [返回总目录](README.md) | [下一篇：13-知识图谱与高频面试题库全集 →](13-图谱与面试题库.md)
