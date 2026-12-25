# Binder 架构与 IPC 选型

**Q1: [done] Binder 是什么？**

Binder 是 Android 的进程间通信（Inter-Process Communication，IPC）机制。它支持跨进程传递对象引用，配合上层接口实现远程方法调用。

以 Java 远程调用为例，四层各负责一部分工作。

1. **Java 接口**：IBinder 表示 Binder 引用，本地实现通常为 Binder，远端引用通常由 BinderProxy 表示。
2. **调用协议**：Android 接口定义语言（Android Interface Definition Language，AIDL）生成 Proxy 和 Stub，双方据此约定方法编号与参数格式。
3. **原生库**：libbinder 管理驱动连接、接收映射和线程命令收发。
4. **内核驱动**：驱动定位目标引用、传递事务并唤醒接收线程。服务端仍需检查业务权限。

**Q2: [done] libbinder 是什么？**

libbinder 是 Android 用户态的原生 Binder 通信库，封装连接驱动、传递数据和调用远端对象的操作，供原生代码及 Java Binder 桥接层使用。

1. **连接驱动**：ProcessState 打开 Binder 设备并建立接收缓冲区映射，管理进程级状态。
2. **传递数据**：Parcel 编码参数和返回值，IPCThreadState 通过 ioctl 与驱动收发事务。
3. **表示对象**：BpBinder 代表远端 Binder 对象，BBinder 表示本地 Binder 对象。
4. **管理线程**：提供 Binder 线程池相关能力，让服务端线程接收并处理事务。

```text
应用 / 系统服务 → libbinder → Binder 驱动 → 对端 libbinder → 服务对象
```

libbinder 在各进程的用户态运行，Binder 驱动在内核中负责跨进程路由和事务传递。Java Binder 通过 JNI 与原生 Binder 对接。

依据：Android 13 frameworks/native/libs/binder 的 ProcessState.cpp、IPCThreadState.cpp、BpBinder.cpp 和 Parcel.cpp。

**Q3: [done] 具名服务和匿名服务有什么区别？**

两者都是 Binder 对象，区别在于引用如何交给调用方。

1. **具名服务**：用于让其他进程按名称查找系统能力。AMS（ActivityManagerService）注册 activity 服务，客户端可向 ServiceManager 查询。

    ```text
    AMS → 注册 "activity" → ServiceManager
    客户端 → 查询 "activity" → 获得 AMS 引用
    ```

2. **匿名对象**：用于向已联系的进程提供专属接口。应用把 IApplicationThread 引用传给 AMS，AMS 可通过它通知应用执行操作。

    ```text
    应用 → 传入 IApplicationThread 引用 → AMS
    AMS → 调用引用 → 应用处理 Activity 启动事务
    ```

AMS 已拿到应用引用，无须再按名称查询。两种方式都通过 Binder 驱动传递事务。

**Q4: [done] Android Treble 架构下的三套 Binder 域是什么？**

Treble 将 Android 框架与厂商实现分开升级。为划清各方的服务发现和通信边界，传统架构用三套 Binder 域分别承载框架通信、厂商内部通信和 HIDL HAL 通信。

各域有独立的上下文、服务管理入口和句柄空间。相同的 handle 数值不能跨域复用。

| 设备节点 | 对应服务管家 | 所属通信域 | 典型用途 |
| --- | --- | --- | --- |
| `/dev/binder` | servicemanager | Framework 域 | App 与 system_server 系统服务通信，及现代 Stable AIDL HAL |
| `/dev/vndbinder` | vndservicemanager | Vendor 域 | 厂商（Vendor）进程间内部 IPC，与 Framework 隔离 |
| `/dev/hwbinder` | hwservicemanager | Hardware / HIDL 域 | Framework 与传统 HIDL HAL 跨分区通信（新 HAL 逐步迁移至 Stable AIDL） |

这是 Treble 引入的传统划分。Android 11 起 vndservicemanager 已弃用，新出厂设备需要显式选用。Stable AIDL HAL 使用 /dev/binder，因此实际设备不一定同时运行三套服务。

依据：AOSP《Use Binder IPC》。

**Q5: [done] Binder 通信模型是什么？**

Binder 采用客户端与服务端模型。客户端取得服务引用后发送事务，服务端线程接收事务并执行方法。

![Binder 客户端、服务端与驱动的通信模型](assets/Binder通信模型.png)

1. **客户端**：查询服务，持有引用后发送请求。
2. **服务端**：注册具名服务，接收请求并执行方法。
3. **ServiceManager**：保存服务名与 Binder 引用，供客户端查询。
4. **Binder 驱动**：在内核中定位目标、传递请求和同步回复，唤醒接收线程。

业务调用无需经过 ServiceManager。

依据为 AOSP libbinder 的 IPCThreadState、AIDL 生成代码。

**Q6: [done] Binder 整个链路中的基础概念有哪些？**

先看对象在哪一层。应用和 libbinder 在用户态运行，Binder 驱动在内核态维护进程、实体和引用。

**一、用户态**

1. **Proxy**：客户端进程持有的接口代理。AIDL 生成的 Proxy 编码参数并调用 transact，Java 远端调用还会经过 BinderProxy。
2. **Stub**：服务端进程持有的接口实现基类。收到事务后按方法编号解包，调用服务的业务实现。
3. **Parcel**：调用双方各自在用户态创建的数据容器，保存参数、返回值和 Binder 引用信息。
4. **code**：调用方随事务传入的方法编号，服务端用它选择要执行的方法。
5. **Binder 线程池**：服务进程中的用户态线程集合，负责接收入站事务并执行分派。

**二、内核态**

1. **binder_proc**：驱动在进程打开 Binder 设备时创建的记录，保存该次打开对应的线程、实体和引用。其 context 字段指向所属域的 binder_context。
2. **binder_node**：驱动维护的实体记录，关联服务所在的 binder_proc 和本地对象标识。
3. **binder_ref**：驱动维护的引用记录，归引用方的 binder_proc 管理，指向目标 binder_node。
4. **handle**：引用方上下文中的编号，驱动用它查找 binder_ref。不同进程的同一编号可以指向不同实体。
5. **binder_thread**：驱动为参与 Binder 通信的线程维护的状态，记录等待和事务处理信息。

```text
用户态客户端  Proxy → handle、code、Parcel
                      ↓ ioctl
内核态驱动    binder_proc → binder_ref → binder_node → 服务端 binder_proc
                      ↓ 传递事务
用户态服务端  Binder 线程 → Stub → 业务方法
```

依据为 Linux drivers/android/binder.c、Binder UAPI 和 AOSP libbinder、AIDL 生成代码。

**Q7: [done] ServiceManager 返回的为什么是 handle 而不是对象？**

服务对象位于服务端进程，客户端无法直接使用其内存地址。驱动为客户端建立 Binder 引用，用 handle 编号标识该引用。

以应用查询 AMS 为例。

1. **注册**：AMS 向 ServiceManager 注册 Binder 引用。
2. **查询**：应用查询 activity，驱动为应用建立或复用 binder_ref，将其编号作为 handle 返回。
3. **调用**：客户端的 BpBinder 保存 handle。驱动收到调用后，按 handle 查找 binder_ref，再定位 AMS 的 binder_node。

```text
客户端 BpBinder.handle → 内核 binder_ref.desc → AMS 的 binder_node
```

客户端无法访问内核中的 binder_node，因此用 handle 让驱动在该客户端的引用表中查找目标。handle 仅在对应进程的 Binder 上下文中有效。

依据为 Linux drivers/android/binder.c、AOSP libbinder 的 BpBinder。

**Q8: [learning] Client 为什么需要 Proxy？**

Proxy 实现客户端看到的业务接口，把方法调用转换为 Binder 事务。它保存远端引用，并负责参数编码和同步回复解码。

例如调用 getName()，Proxy 写入接口标识，使用对应的方法编号调用 transact。服务端 Stub 按编号分派，Proxy 从回复中读取名称。

依据为 AOSP AIDL 生成代码、libbinder。

**Q9: [learning] Binder 能不能不要 Proxy 和 Stub？**

可以不用生成的 Proxy 和 Stub。驱动只处理事务协议，调用方和接收方可以自行编码、提交和分派。

手写时，双方必须约定方法编号、参数格式、错误与回复处理。接口较多时，AIDL 可减少两端协议不一致的风险。同进程调用若取得本地接口，也可直接调用实现。

依据为 AOSP IBinder、BBinder 和 AIDL 生成代码。

**Q10: [learning] Android 为什么选择 Binder，而不是 Socket 或共享内存？**

Binder 为本机服务调用提供对象引用传递、调用方身份和事务机制，适合系统服务的控制请求。Socket 和共享内存也可实现通信，但调用协议和对象管理通常需要额外设计。

- **Socket** 适合流或数据报通信。Unix 域套接字也支持凭据和文件描述符传递。
- **共享内存** 适合大块数据，双方可直接访问映射页。应用需协调访问和生命周期。
- **Binder** 适合短请求与回复。大数据可通过 Binder 传递共享内存句柄，再通过映射访问。

依据为 AOSP Binder IPC 文档、Linux unix(7)。
