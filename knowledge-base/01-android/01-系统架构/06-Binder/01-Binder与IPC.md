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

**Q8: [learning] Binder、IBinder、IInterface、Stub、Proxy 和 BinderProxy 分别解决什么问题？**

IBinder 统一了本地对象和远端引用的事务入口，IInterface 让业务接口能交出对应的 IBinder。Stub 和 Proxy 知道业务方法，Binder 和 BinderProxy 提供底层事务能力。

以 Java 生成的 ICounter 为例，客户端调用的是 ICounter.add，框架传递的是 IBinder。两者之间有两个不同方向的转换。

- **服务端**：ICounter.Stub 继承 Binder 并实现 ICounter。业务类继承 Stub 实现 add。Stub.asBinder 返回自己，因此 onBind 可以直接返回这个对象。
- **客户端**：ICounter.Stub.Proxy 实现 ICounter，持有一个 IBinder。它知道 add 要写几个整数、怎样读取结果。远端场景中这个 IBinder 通常是 BinderProxy，它知道怎样进入原生事务路径，无须知道加法语义。
- **两个方向**：asBinder 从业务接口取得传输引用。Stub.asInterface 从传输引用取得可调用的业务接口，可能返回本地实现、代理或 null。

同一远端引用可以被多次 asInterface 包装。用业务 Proxy 的 Java 引用相等判断是否为同一订阅者可能失败，维护回调表时应比较同一进程中的 asBinder 结果。

依据：Android 13 的 IBinder.java、IInterface.java、Binder.java、BinderProxy.java 和 AIDL Java 生成器 generate_java_binder.cpp。

**Q9: [learning] 一次同步 AIDL 调用怎样从 Proxy 到 Stub 再返回？**

先取得代表服务的引用，再由客户端代理把方法和参数写成事务。驱动把请求送给目标进程，服务端解码执行，回复沿同步调用链回到原线程。

假设计数服务初值为 5，客户端第一次调用 add(2)，服务与客户端在不同进程，调用期间没有其他写入。

1. **取得接口**：应用绑定成功时收到 IBinder。ICounter.Stub.asInterface 查不到本地实现，于是创建业务代理。若服务已绑定，后续每次加法不需要再向系统查询服务。
2. **编码请求**：业务代理写入接口描述符和整数 2，调用 transact，传入 add 的事务码、请求和回复 Parcel，标志为 0。目标由代理持有的引用决定，方法由事务码决定。
3. **穿过驱动**：BinderProxy 经本地桥进入 BpBinder 和 IPCThreadState。驱动在调用进程查句柄，找到服务节点，在服务进程的接收窗口分配空间并复制载荷。
4. **服务执行**：接单线程读到 BR_TRANSACTION，JavaBBinder 回到 Java Binder，Stub.onTransact 校验接口、读取整数，调用服务实现。实现把值从 5 改为 7，Stub 写入成功状态和 7。
5. **交还结果**：驱动为回复在客户端分配空间，原线程收到 BR_REPLY。代理先读异常状态，再读整数，回收 Parcel 后调用者才拿到 7。

若第 4 步已经修改状态而第 5 步失败，客户端看不到 7。用相同参数直接重试一次，值可能变成 9。若两端在同一进程且取得本地实现，则整段编解码和驱动往返都可以省去。

依据：Android 13 的 BinderProxy.transact、android_util_Binder.cpp、IPCThreadState::transact 与 executeCommand、Linux 5.15 的 binder_transaction。

**Q10: [learning] 不用 AIDL 能不能跨进程？不用驱动还能不能调用 Binder 接口？**

可以手写 transact 和 onTransact 完成内核 Binder 通信，也可以对本地对象直接调用接口。是否使用生成器和是否跨进程是两个独立判断。

1. **生成接口，本地对象**：asInterface 命中本地实现，直接执行 Java 方法。这里不会自动执行写在 onTransact 里的检查。
2. **手写协议，远端对象**：客户端手动写 Parcel，服务端自己解释 code。仍由 BinderProxy 和驱动完成传输。双方还要共同维护异常头、对象所有权、兼容性和未识别事务的处理。
3. **手写协议，本地对象**：对 Java Binder 直接调用 transact，会调整 Parcel 读写位置并在当前线程调用 onTransact。可以验证读写顺序，却测不到跨进程身份、驱动窗口和远端死亡。

因此测试协议时至少保留一组真实的独立进程调用。只用本地 Stub 做单元测试，漏写 Parcelable 字段也可能全部通过。

依据：Android 13 的 Binder.transact、BinderProxy.transact 与 Binder.onTransact。

**Q11: [learning] Android 为什么用 Binder 调系统服务，Socket、管道和共享内存什么时候更合适？**

系统服务需要传递可调用对象、识别调用者、分派请求和监听进程死亡，Binder 同时提供这些能力。连续字节流可优先考虑管道或 Socket，大块数据反复读写可考虑共享内存。

以播放器提供播放、进度订阅和音频数据为例。

- **Binder**：播放命令带会话引用，订阅请求带回调对象。服务可以按调用身份检查权限、按回调对象注销、在客户端死亡后释放会话。代价包括编解码、调度和接收窗口占用。
- **管道**：生产者持续写入、消费者顺序读取时，传一对读写端即可。管道有容量和阻塞行为，应用要约定记录边界，双向请求还需安排返回通道。
- **Socket**：已有流协议、需要双向字节流或跨设备时更自然。Unix 域套接字也能传凭据和文件描述符，但业务对象编号、请求关联和回调分派仍需约定。
- **共享内存**：连续音频样本适合复用共享区域。双方要协调读写位置、数据就绪、消费者落后和关闭时机。可用 Binder 交付描述符和控制命令。

普通读写的载荷复制次数不能单独预测延迟。例如每帧同步查询 100 个属性，即使每次只传一个整数，100 次调度和等待仍可能远慢于一次批量快照。

依据：AOSP《Binder overview》《Handle threads》、Linux pipe(7)、unix(7) 与 Android SharedMemory。
