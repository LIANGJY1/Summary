# Binder 架构与 IPC 选型

**Q1: [learning] Binder 的四层分别负责什么？**

Binder 是 Android 的进程间通信（Inter-Process Communication，IPC）机制。以 Java 远程调用为例，从调用端到内核可分四层。

1. **框架接口**。IBinder 统一表示本地 Binder 实体和远端 BinderProxy。
2. **调用协议**。Android 接口定义语言（Android Interface Definition Language，AIDL）生成的 Proxy 与 Stub 约定方法编号、Parcel 字段和返回值格式。
3. **原生库**。libbinder 中 ProcessState 管理设备和接收映射，IPCThreadState 负责线程的命令收发。
4. **内核驱动**。驱动解析目标引用、搬运事务数据并调度接收线程。驱动提供调用身份，具体业务权限仍需服务端检查。

**Q2: [learning] 具名与匿名 Binder 服务如何被客户端发现？**

区别在于客户端最初怎样获得对象引用。得到远端引用后，业务事务都可由驱动直接路由到目标进程。

1. **具名服务**。服务端向 ServiceManager 注册名称和 Binder 对象，具备权限的客户端按名称取得引用。ServiceManager 不转发后续业务调用。
2. **匿名对象**。在已有 Binder 事务中直接传递引用，例如应用向系统服务注册回调，或通过绑定流程获得应用服务的 IBinder。匿名对象无须单独登记全局名称。
3. **句柄作用域**。驱动为接收方建立本地有效的句柄。把句柄数值当普通整数发给第三个进程，不能传递同一个 Binder 引用。

**Q3: [learning] Treble 的三种 Binder 设备节点如何划分通信域？**

不同 Binder 设备具有各自的上下文、注册表入口和句柄空间。同一个句柄数值不能跨域直接复用。

| 设备节点 | 对应服务管家 | 所属通信域 | 典型用途 |
| --- | --- | --- | --- |
| `/dev/binder` | servicemanager | Framework 域 | App 与 system_server 系统服务通信，及现代 Stable AIDL HAL |
| `/dev/vndbinder` | vndservicemanager | Vendor 域 | 厂商（Vendor）进程间内部 IPC，与 Framework 隔离 |
| `/dev/hwbinder` | hwservicemanager | Hardware / HIDL 域 | Framework 与传统 HIDL HAL 跨分区通信（新 HAL 逐步迁移至 Stable AIDL） |

Android 11 起 vndservicemanager 已弃用，新出厂设备需要显式选用。排查时应先核对实际设备节点和服务管理器，再检查 SELinux 授权，不能假定三套服务同时运行。

依据：AOSP《Use Binder IPC》。
