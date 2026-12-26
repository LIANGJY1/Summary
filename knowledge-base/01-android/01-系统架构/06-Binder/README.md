# Binder

> 共 11 册、119 题。按「全景与内核对象 → 驱动初始化与三大系统调用 → 服务发现与跨层架构 → 事务调度 → 异常与诊断」五条主线组织，与教程系列 [AndroidBinder](../../../../docs/others/framework/AndroidBinder/README.md) 逐模块对应。

## 一、全景架构与内核对象

1. [Binder 与 IPC](01-Binder与IPC.md)（10 题）。Binder 架构、libbinder、具名与匿名服务、三套通信域、通信模型、handle/Proxy/Stub 直觉与 IPC 选型。
2. [Binder 对象](02-Binder对象.md)（10 题）。内核四大核心结构（binder_proc、binder_node、binder_ref、binder_thread、binder_work）、红黑树索引、寻址机制、死亡句柄与资源清理。

## 二、驱动初始化与系统调用链路

3. [驱动与初始化](03-驱动与初始化.md)（6 题）。Binder 虚拟字符驱动定位、LKM 与内建差异、驱动初始化全链路（misc_register / binderfs）与 binder_fops 系统调用映射。
4. [open 链路](04-open链路.md)（50 题）。从 ProcessState::open_driver、Bionic `__openat` 与 ARM64 `svc`/`entry.S`，到内核 syscall 路由、VFS、`misc_open`/binderfs、`binder_open` 建档与 `fd_install`/后续闭环。
5. [mmap 与一次拷贝](05-mmap与一次拷贝.md)（5 题）。copy_from_user/copy_to_user、传统管道两次拷贝、接收映射一次拷贝、buffer 分配归还与分配失败诊断。
6. [ioctl 与协议](06-ioctl与协议.md)（2 题）。BINDER_WRITE_READ 读写复用与用户态/内核态三层通信数据协议。

## 三、服务发现与跨层架构

7. [ServiceManager](07-ServiceManager.md)（3 题）。Context Manager（handle = 0）入口、应用与系统服务获取路径、设备侧服务可用性核验。
8. [Native 基座与 Parcel](08-Native基座与Parcel.md)（10 题）。ProcessState 进程入口、RefBase 所有权冲突、Parcel 容器与 Parcelable 序列化、1 MiB 接收窗口与大数据传输设计。
9. [JNI 与 AIDL](09-JNI与AIDL.md)（7 题）。Java/JNI/Native 桥接、AIDL/Stable AIDL/HIDL 选型、Stub/Proxy 机制、in/out/inout 参数方向、服务端回调客户端与手写 IPC。

## 四、事务调度与异步机制

10. [事务调度](10-事务调度.md)（5 题）。服务端线程派发、线程池默认上限 15、oneway 确认与排队语义、进程冻结下的同步与异步行为。

## 五、异常、稳定性与诊断

11. [Binder 异常](11-Binder异常.md)（11 题）。同步失败语义、RemoteException 与 FAILED_TRANSACTION、linkToDeath 竞态、客户端计时、ANR 与 Perfetto 耗时归因、失败事务与驱动观测工具。

## 后续扩充落点

1. `05-mmap与一次拷贝.md`：VMA 建档、Guard Page、PROT_READ 防 TOCTOU、`binder_vm_fault` 与 `kmap` 双重映射。
2. `06-ioctl与协议.md`：`open_driver` 初始化三命令（`BINDER_VERSION` / `SET_MAX_THREADS` / `ONEWAY_SPAM`）与 `_IOC` 编码。
3. `07-ServiceManager.md`：`main.cpp` 单线程 Looper、5 秒 `timerfd` lazy service 监控与 SELinux `Access` 权限校验。
4. `10-事务调度.md`：AMS 注册/获取与 `startActivity` 11 步调用闭环、优先级继承与嵌套同步回环。

## 相关主题

- 进程隔离、虚拟地址空间、用户态/内核态、传统 IPC 与 RPC 概念 → [02-os](../../../02-os/README.md)
- 红黑树、哈希表等通用数据结构原理与选型 → [10-数据结构与算法](../../../10-数据结构与算法/README.md)
- 平台分层与 HAL → [系统架构](../01-Android分层/README.md)
- 跨进程数据共享 → [共享内存](../04-Native/06-共享内存.md)
- ContentProvider 组件契约 → [组件与生命周期](../../04-应用框架/01-应用组件/README.md)
- 同步 Binder 导致的启动/帧率性能归因与 ANR 治理 → [性能优化](../../08-性能与诊断/01-应用性能/README.md)
- Perfetto Flow 等通用观测工具用法 → [诊断工具](../../08-性能与诊断/03-调试工具/README.md)
