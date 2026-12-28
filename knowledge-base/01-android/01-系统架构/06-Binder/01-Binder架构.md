# 第 27 章　Binder架构

[上一章](../05-ART/10-JNI.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-Binder驱动.md)

从一次调用判断进程边界，再区分车控受理、执行和状态反馈。整车业务见[车控](../../07-AAOS/01-车控/README.md)。

## 第1节　通信角色与进程边界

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

## 第2节　服务发现与代理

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

**Q8: [learning] Stub、Proxy 和 BinderProxy 如何分工？**

Stub 把收到的事务分派给服务实现，AIDL 生成的 Proxy 把业务方法编码成事务，BinderProxy 负责把事务交给原生 Binder。一次远程调用通常同时用到后两种代理。

以 Java 生成的 ICounter 为例，客户端调用的是 ICounter.add，框架传递的是 IBinder。两者之间有两个不同方向的转换。

- **服务端**：ICounter.Stub 继承 Binder 并实现 ICounter。业务类继承 Stub 实现 add。Stub.asBinder 返回自己，因此 onBind 可以直接返回这个对象。
- **客户端**：ICounter.Stub.Proxy 实现 ICounter，持有一个 IBinder。它知道 add 要写几个整数、怎样读取结果。远端场景中这个 IBinder 通常是 BinderProxy，它知道怎样进入原生事务路径，无须知道加法语义。
- **两个方向**：asBinder 从业务接口取得传输引用。Stub.asInterface 从传输引用取得可调用的业务接口，可能返回本地实现、代理或 null。

同一远端引用可以被多次 asInterface 包装。用业务 Proxy 的 Java 引用相等判断是否为同一订阅者可能失败，维护回调表时应比较同一进程中的 asBinder 结果。

例如两次从同一个远端 IBinder 构造 ICounter，业务代理可以是两个对象。要注销监听器，应保留注册时那一个回调 Stub 或它对应的 Binder 身份，重新创建一个实现相同的 Stub 并不会指向原来的节点。

观察一次跨进程调用，接口 Proxy 负责按接口契约编码，BinderProxy 承接通用事务。改为同进程本地接口后，再看这两个对象是否仍参与。

依据：Android 13 的 IBinder.java、IInterface.java、Binder.java、BinderProxy.java 和 AIDL Java 生成器 generate_java_binder.cpp。

## 第3节　同步调用与接口选择

**Q9: [learning] 同步 AIDL 调用经过哪些步骤？**

客户端通过业务代理把方法编号和参数交给 Binder 驱动，服务进程的 Stub 解码并调用实现。同步调用方要等到收到回复或遇到错误才结束等待。

假设计数服务初值为 5，客户端第一次调用 add(2)，服务与客户端在不同进程，调用期间没有其他写入。

1. **取得接口**：应用绑定成功时收到 IBinder。ICounter.Stub.asInterface 查不到本地实现，于是创建业务代理。若服务已绑定，后续每次加法不需要再向系统查询服务。
2. **编码请求**：业务代理写入接口描述符和整数 2，调用 transact，传入 add 的事务码、请求和回复 Parcel，标志为 0。目标由代理持有的引用决定，方法由事务码决定。
3. **穿过驱动**：BinderProxy 经本地桥进入 BpBinder 和 IPCThreadState。驱动在调用进程查句柄，找到服务节点，在服务进程的接收窗口分配空间并复制载荷。
4. **服务执行**：服务端线程读到 BR_TRANSACTION，JavaBBinder 回到 Java Binder，Stub.onTransact 校验接口、读取整数，调用服务实现。实现把值从 5 改为 7，Stub 写入成功状态和 7。
5. **交还结果**：驱动为回复在客户端分配空间，原线程收到 BR_REPLY。代理先读异常状态，再读整数，回收 Parcel 后调用者才拿到 7。

若第 4 步已经修改状态而第 5 步失败，客户端看不到 7。用相同参数直接重试一次，值可能变成 9。若两端在同一进程且取得本地实现，则整段编解码和驱动往返都可以省去。

依据：Android 13 的 BinderProxy.transact、android_util_Binder.cpp、IPCThreadState::transact 与 executeCommand、Linux 5.15 的 binder_transaction。

**Q10: [learning] 不用 AIDL 能跨进程调用吗？**

可以。AIDL（Android Interface Definition Language，Android 接口定义语言）替开发者生成编解码和分派代码，双方也能手写相同的协议。调用是否跨进程取决于目标对象在哪里。

1. **生成接口，本地对象**：asInterface 命中本地实现，直接执行 Java 方法。这里不会自动执行写在 onTransact 里的检查。
2. **手写协议，远端对象**：客户端手动写 Parcel，服务端自己解释 code。仍由 BinderProxy 和驱动完成传输。双方还要共同维护异常头、对象所有权、兼容性和未识别事务的处理。
3. **手写协议，本地对象**：对 Java Binder 直接调用 transact，会调整 Parcel 读写位置并在当前线程调用 onTransact。可以验证读写顺序，却测不到跨进程身份、驱动窗口和远端死亡。

因此测试协议时至少保留一组真实的独立进程调用。只用本地 Stub 做单元测试，漏写 Parcelable 字段也可能全部通过。

依据：Android 13 的 Binder.transact、BinderProxy.transact 与 Binder.onTransact。

**Q11: [learning] 系统服务为什么选 Binder？**

Binder 能把远端服务表示为可调用的对象，还能传递回调、识别调用者并通知对端死亡。应用若只需要传输字节流或持续共享大块数据，管道、Socket 或共享内存可能更合适。

以播放器提供播放、进度订阅和音频数据为例。

- **Binder**：播放命令带会话引用，订阅请求带回调对象。服务可以按调用身份检查权限、按回调对象注销、在客户端死亡后释放会话。代价包括编解码、调度和接收窗口占用。
- **管道**：生产者持续写入、消费者顺序读取时，传一对读写端即可。管道有容量和阻塞行为，应用要约定记录边界，双向请求还需安排返回通道。
- **Socket**：已有流协议、需要双向字节流或跨设备时更自然。Unix 域套接字也能传凭据和文件描述符，但业务对象编号、请求关联和回调分派仍需约定。
- **共享内存**：连续音频样本适合复用共享区域。双方要协调读写位置、数据就绪、消费者落后和关闭时机。可用 Binder 交付描述符和控制命令。

普通读写的载荷复制次数不能单独预测延迟。例如每帧同步查询 100 个属性，即使每次只传一个整数，100 次调度和等待仍可能远慢于一次批量快照。

依据：AOSP《Binder overview》《Handle threads》、Linux pipe(7)、unix(7) 与 Android SharedMemory。

**Q12: [learning] ServiceManager 和驱动如何分工？**

ServiceManager 参与服务注册和按名查找。客户端取得引用后，普通远程调用直接由 Binder 驱动送到服务进程，无须 ServiceManager 转发。

以应用首次查找并调用 ActivityManagerService（AMS）为例，假设没有命中本地缓存。

```text
注册    system_server → Binder 驱动 → servicemanager
查找    应用进程       → Binder 驱动 → servicemanager
调用    应用进程       → Binder 驱动 → system_server
```

图中每行只画出请求方向。两端是用户进程，驱动运行在内核中。进程通过系统调用进入驱动，驱动再把工作投递给目标进程。

若应用命中了已缓存的引用，本次甚至看不到查找事务。分析调用轨迹时要区分“进程进入内核”和“驱动把工作交给另一个进程”这两个事件。

依据：Android 13 的 ServiceManager.java、ActivityManager.java、原生 ServiceManager.cpp，Linux 5.15 的 binder_transaction。

## 第4节　调用栈与远程语义

**Q13: [learning] 如何沿调用栈读 Binder 源码？**

先确定目标是本地实现还是远端代理。跨进程时，沿业务代理、原生收发、驱动投递、服务分派四处分别找证据，比从驱动入口猜业务方法更直接。

![作者的 Binder 学习导图，按预备知识、示例、源码和实践定位学习阶段](assets/ahao/00-01.png)

*阿豪《学穿 Binder》000 图 1。作者的 Binder 学习导图，按预备知识、示例、源码和实践定位学习阶段。*

例如客户端调用 hello，先在生成的 Proxy 查事务码，再在 IPCThreadState 看目标句柄，最后从接收线程回到 Stub。若调用栈里已经直接出现服务实现，先检查是否走了本地接口。

![Java、JNI、原生库、系统调用与 Binder 驱动之间的层次关系](assets/ahao/01-01.png)

*阿豪《学穿 Binder》001 图 1。Java、JNI、原生库、系统调用与 Binder 驱动之间的层次关系。*

图里 C 示例能直接和驱动交换命令，Java 代码通常经 Java 本地接口（JNI）进入 libbinder。它们共享内核协议，调用栈不必相同。

**Q14: [learning] 如何判断接口调用是否跨进程？**

在调用点和实现入口分别记录进程号、线程号及一次请求的业务标识。不同进程号能证实跨进程，单凭线程变化无法判断。

让同一份 Service 分别在默认进程和独立进程运行，比较 asInterface 的返回类型、实现线程和可变参数。即便跨进程，进程号相同的两次日志也可能来自不同请求，因此要按请求标识配对。

**Q15: [learning] 远程调用有哪些本地调用没有的风险？**

远程参数通常按值重建，调用会经历排队，对端可能在任意一步退出。接口的类型检查无法消除这些行为差异。

例如远端已完成扣减却在回复前退出，客户端只能确认未得到结果。对有副作用的调用，协议要能查询执行状态或按请求标识去重。

**Q16: [learning] 不同接口的事务码为何能相同？**

事务码只在目标接口约定的范围内解释。驱动先根据目标引用确定对象，服务端再决定由哪个方法处理。

若把 A 的参数发到 B，B 的接口令牌校验通常先拒绝。即使令牌相同，双方方法顺序不一致仍可能错误分派，因而发布后的编号需要保持兼容。

**Q17: [learning] 一个进程能同时收发请求吗？**

能。角色取决于当前事务的发起方向，一个进程可以持有远端代理，也可以向外提供本地对象。

应用向系统注册监听时是调用方，系统随后调用该监听时应用变成接收方。分析线程和内存时要跟着每一跳的方向重新确定接收端。

## 第5节　车载通信设计

**Q18: [learning] 车控链路哪些步骤经过 Binder？**

看每一步的进程边界和实际传输接口。应用调用 CarService、CarService 调用独立进程的 AIDL 车辆硬件抽象层（Vehicle HAL，VHAL），都可能产生 Binder 事务。

例如空调设温，应用侧先经 Manager 发请求，系统服务完成权限和参数检查后再访问车辆接口。VHAL 到网关或控制器走什么传输由车型实现决定。画图时给每一跳标出进程、调用方向和完成条件。

**Q19: [learning] Binder 调用成功等于车控生效吗？**

只能按接口承诺判断。请求送达、服务受理、控制器执行和状态回读是不同的确认点。

以调节温度为例，区分目标温度与实际舱温。即使目标设定已确认，也不能说舱温已经达到目标。排查时关联请求编号、区域、受理结果和对应属性的新鲜回读。

**Q20: [learning] 何时应拆分车载服务进程？**

优先考虑权限边界、故障影响和资源隔离，再评估新增跨进程调用的成本。

例如高负载媒体分析不应长期占用车控入口的工作线程。拆进程后还要检查双方是否仍依赖同一个阻塞下游，比较峰值延迟、内存开销和单边重启后的恢复时间。

**Q21: [learning] 高频车速适合逐次查询吗？**

连续展示更适合订阅更新并读取最新快照。逐帧同步查询会把渲染线程的时限交给远端服务。

区分采样频率、推送频率和绘制频率。仪表显示可以按约定合并旧样本，记录或告警链路可能需要保留每个事件。先定义允许丢失的内容，再决定通信方式。
