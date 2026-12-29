# 12 Binder 调用失败或卡住，先查什么？

先区分事务提交失败、调用线程等待回复和远端进程退出。再对照事务大小、双方线程栈和进程状态，判断问题发生在哪一端。

![Binder 线上高频故障归因与诊断工具链全景地图](images/12-binder-troubleshooting-map.png)

## 12.1 先判断请求停在哪一步

| 看到的现象 | 先查什么 | 要区分的情况 |
|---|---|---|
| 服务查不到 | 服务名、设备域、注册和访问日志 | 尚未注册、查询被拒、进程已退出 |
| 调用立即抛异常 | 异常类型、请求大小、同一时刻驱动日志 | 传输失败、目标死亡、服务主动抛错 |
| 线程长时间停在 `transactNative` | 同一次事务的发送、接收和回复时间 | 目标排队、服务执行慢、嵌套等待 |
| 单向消息延迟持续增长 | 同一节点积压、处理耗时、异步额度 | 生产过快、接收方阻塞或冻结 |

先记录时间、客户端 PID/TID、服务名和目标 PID。没有时间与线程对应关系，两个进程的栈很难证明属于同一次调用。

## 12.2 为什么不能按异常名反推包大小？

先看 [IPCThreadState::waitForResponse](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L925)。`BR_DEAD_REPLY` 映射为 `DEAD_OBJECT`，而 `BR_FAILED_REPLY` 和 `BR_FROZEN_REPLY` 都可以映射为 `FAILED_TRANSACTION`。再看 [JNI 异常分支](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L874)，它会结合请求 Parcel 大小选择异常类型。

| 数字 | 在 AAOS 13 中表示什么 |
|---|---|
| [64 KiB](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/IBinder.java#L191) | Framework 建议的 IPC 大小，供接口设计参考 |
| [200 KiB](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L885) | 允许抛远程异常且发生 `FAILED_TRANSACTION` 时，请求大小超过此值会走 `TransactionTooLargeException` 分支 |
| [1 MiB 减两页](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L47) | libbinder 为一次连接申请的接收区长度，多笔事务共享 |
| [接收区的一半](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L791) | 异步事务初始额度，随分配与释放变化 |

**小请求也可能失败。** 例如请求很小，回复却携带大列表，耗尽的是客户端接收区。该 JNI 分支依据请求大小判断，可能抛出 `DeadObjectException`。先核对目标是否真的死亡，再检查两端缓冲和并发量。

[分配器](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L427) 报 `no async space left` 时检查异步额度，报 `no address space` 时检查是否还有足够大的连续空闲地址块。可分别尝试合并通知、分页返回、缩短缓冲持有时间，观察相同负载下的变化。

## 12.3 主线程卡在 Binder，怎样区分排队与执行慢？

用 Perfetto 采集 Binder 驱动事件和线程调度。先找客户端发出的 [binder_transaction](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L3089)，再按事务标识对照服务端 [binder_transaction_received](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L4550)。回复是另一笔传输，应沿对应线程和回复关系继续追踪。

1. **发送到接收间隔长**。查看目标进程是否有可用 Binder 线程。若所有线程都在等同一把锁，继续找持锁者。还要区分线程已经就绪却迟迟未获 CPU 的情况。
2. **接收到发回复间隔长**。查看具体服务线程的调用栈，区分磁盘访问、锁竞争和下一笔同步 Binder 调用。遇到嵌套调用就沿下一个目标继续追。
3. **回复已到，调用方仍慢**。查看调用线程被唤醒后的调度延迟、反序列化及后续主线程工作。

只有调用方栈时，能确认的是该线程正处在 Binder 调用中，尚无法定位耗时归属。

## 12.4 单向调用为什么也会积压？

[驱动](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L2654) 对同一节点的单向请求串行交付。发送方可以很快继续提交，而服务端尚未释放上一笔缓冲。此时增加线程未必能提高这个节点的吞吐量。

本版驱动在[异步余额偏低](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L542)时进一步统计发送方占用，[判断条件](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder_alloc.c#L370)包括持有的异步缓冲数量和总大小。看到 `BR_ONEWAY_SPAM_SUSPECT` 时，先定位高频发送端，再判断业务是否允许只保留最新状态。需要逐条处理的事件应限制发送速率并监控积压。

## 12.5 进程退出与冻结怎样区分？

[冻结检查](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L2662)会拒绝发向冻结进程的同步请求。死亡通知则来自对象失效。客户端可通过 `linkToDeath` 监听，收到通知后清掉旧代理，重新查服务并恢复必要的订阅。对扣款、写入等有副作用的请求，重试前要确认上次是否已执行。

## 12.6 现场采集哪些证据？

```sh
adb shell service check activity_task
adb shell pidof system_server
adb shell dumpsys binder_calls_stats
adb shell ls /dev/binderfs/binder_logs
adb shell cat /dev/binderfs/binder_logs/transactions
adb shell cat /dev/binderfs/binder_logs/failed_transaction_log
```

`service check` 反映 shell 身份的查询结果。`binder_calls_stats` 的内容取决于采样配置。[binder_logs](/home/liang/Project/AAOS13_kernel/common/drivers/android/binderfs.c#L621) 的可用性取决于挂载参数和权限，能访问时再查 `proc/<pid>`。日志缺失时保留异常、双方线程栈和调度轨迹，避免用空日志断定没有发生事务。

---

← [11-远程调用闭环](11-远程调用闭环.md) · [系列目录](README.md) · [13-图谱与面试题库](13-图谱与面试题库.md) →
