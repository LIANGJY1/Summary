# Binder

Binder 与 IPC、Binder 驱动、Binder 对象、ServiceManager、JNI 映射、AIDL、Parcel、事务调度、Binder 异常。

1. [Binder 与 IPC](01-Binder与IPC.md)（9 题）。Binder 架构、通信模型、通信域、引用、代理与 IPC 选型。
2. [Binder 驱动](02-Binder驱动.md)（12 题）。驱动、一次拷贝与通信协议。
3. [Binder 对象](03-Binder对象.md)（6 题）。核心结构、binder_proc、红黑树、寻址与对象生命周期。
4. [ServiceManager](04-ServiceManager.md)（4 题）。ServiceManager 与服务发现。
5. [JNI 映射](05-JNI映射.md)（2 题）。Native 层与 JNI 映射。
6. [AIDL](06-AIDL.md)（5 题）。AIDL 与 Proxy/Stub。
7. [Parcel](07-Parcel.md)（8 题）。Parcel 与大数据传输。
8. [事务调度](08-事务调度.md)（5 题）。事务调度与异步通信。
9. [Binder 异常](09-Binder异常.md)（11 题）。异常、稳定性与诊断。

## 后续主题

1. Binder 权限、Binder 线程池。

## 相关主题

- 进程隔离、虚拟地址空间、用户态/内核态、传统 IPC 与 RPC 概念 → [02-os](../../../02-os/README.md)
- 红黑树、哈希表等通用数据结构原理与选型 → [10-数据结构与算法](../../../10-数据结构与算法/README.md)
- 平台分层与 HAL → [系统架构](../01-Android分层/README.md)
- 跨进程数据共享 → [共享内存](../04-Native/06-共享内存.md)
- ContentProvider 组件契约 → [组件与生命周期](../../04-应用框架/01-应用组件/README.md)
- 同步 Binder 导致的启动/帧率性能归因与 ANR 治理 → [性能优化](../../08-性能与诊断/01-应用性能/README.md)
- Perfetto Flow 等通用观测工具用法 → [诊断工具](../../08-性能与诊断/03-调试工具/README.md)
