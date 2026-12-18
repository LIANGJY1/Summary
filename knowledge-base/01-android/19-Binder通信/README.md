# Binder 通信

> Android Binder 全栈知识体系（共 9 册、50 题，与《Android Binder 全链路深度剖析》1:1 对齐，按“架构选型 → 驱动与一次拷贝 → 内核对象 → ServiceManager → Native/JNI 映射 → AIDL/Proxy-Stub → Parcel 与大数据 → 事务调度与异步 → 异常稳定性与诊断”逐层递进）。

## 边界（视角分工）

- 进程隔离、虚拟地址空间、用户态/内核态、传统 IPC 与 RPC 概念 → [02-os](../../02-os/README.md)
- 系统平台分层、SystemServer、HAL 与 SELinux 权限策略 → [01-系统架构](../01-系统架构/README.md)
- 通用共享内存（ashmem / ION / DMA-BUF）与原生层基础 → [04-原生层](../04-原生层/README.md)
- ContentProvider 组件契约与线程/多进程稳定性 → [06-应用框架](../06-应用框架/README.md)
- 同步 Binder 导致的启动/帧率性能归因与 ANR 治理 → [16-性能优化](../16-性能优化/README.md)
- Perfetto Flow 等通用观测工具用法 → [17-诊断与监控](../17-诊断与监控/README.md)

## 目录

1. [架构与 IPC 选型](01-架构与IPC选型.md)（3 题）
2. [驱动与一次拷贝](02-驱动与一次拷贝.md)（9 题）
3. [内核对象与生命周期](03-内核对象与生命周期.md)（3 题）
4. [ServiceManager 与服务发现](04-ServiceManager与服务发现.md)（4 题）
5. [Native 层与 JNI 映射](05-Native与JNI映射.md)（2 题）
6. [AIDL 与 Proxy/Stub](06-AIDL与ProxyStub.md)（5 题）
7. [Parcel 与大数据传输](07-Parcel与大数据传输.md)（8 题）
8. [事务调度与异步通信](08-事务调度与异步通信.md)（5 题）
9. [异常、稳定性与诊断](09-异常稳定性与诊断.md)（11 题）

共 9 册、50 题。
