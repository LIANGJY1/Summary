# 第 32 章　libbinder

[上一章](05-Binder事务.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](07-JavaBinder.md)

平台实现见 Android 13 的 frameworks/native/libs/binder。原生开发套件（NDK）接口按 ndk/include_ndk 和 ndk/include_platform 区分，平台专用入口不等于普通应用公开 API。

## 第1节　进程与线程对象

**Q1: [done] ProcessState 是什么？**

ProcessState 是 libbinder 在用户态维护的进程级 Binder 状态对象，为进程连接 Binder 驱动、管理代理和线程池提供入口。Android 13 中，它由 ProcessState::self 等入口按需创建并在进程内复用。

ProcessState 可以直接理解成当前进程在用户态管理 Binder 的总入口对象。它做的第一件事，就是替当前进程打开 Binder 驱动，拿到后续 ioctl()、mmap()、close() 都要使用的那个 fd。

1. **连接驱动**：初始化时打开 Binder 设备，保存文件描述符，并通过 ioctl 检查协议版本和配置驱动。
2. **映射接收区**：通过 mmap 建立 Binder 事务接收缓冲区的用户态映射。
3. **管理代理**：按 handle 查找或创建 BpBinder，让进程引用远端 Binder 对象。
4. **管理线程池**：提供启动和配置 Binder 线程池的入口，服务端线程通过它参与处理事务。

```text
用户态 ProcessState → open 设备 → 内核 binder_open → 创建 binder_proc
                   → mmap → 建立事务接收区映射
```

ProcessState 保存用户态的进程级状态。驱动为这次设备打开创建的 binder_proc 保存内核侧状态，线程级事务收发由 IPCThreadState 处理。

依据：Android 13 frameworks/native/libs/binder/ProcessState.cpp、IPCThreadState.cpp，Linux drivers/android/binder.c 的 binder_open。

**Q2: [learning] 进程和线程为何各有一份状态？**

ProcessState 管理进程共用的设备和接收映射，IPCThreadState 管理每个线程自己的收发缓冲区、调用身份和等待状态。两个线程可以共用一个 fd，却不能互相读取对方尚未处理的命令。

1. 同一进程的两个线程各自调用 self，分别向自己的 mOut 写命令，从各自的 mIn 取返回命令。两个线程同时发起同步请求时可以独立等待。
2. 一个线程在等待回复时又收到嵌套事务，executeCommand 保存原调用上下文，装入新请求的身份，处理完恢复。换到普通工作线程后不能靠 self 找回原始来访者。
3. mIn 存放返回命令及描述信息。事务载荷可指向进程共用的接收映射，增加线程不会按线程增加映射容量。

依据：Android 13 的 ProcessState.cpp、IPCThreadState.cpp。

**Q3: [learning] fork 后能复用 ProcessState 吗？**

Android 13 的 libbinder 拒绝子进程继续使用继承的 ProcessState。文件描述符可以继承，但接收映射与线程池状态无法照搬。

1. fork 复制用户空间状态，子进程只保留调用 fork 的线程。继承的描述符仍关联父进程打开的文件，Binder 接收区又带 VM_DONTCOPY，子进程缺少匹配的接收环境。
2. libbinder 注册的 childPostFork 标记已有实例，后续经过 verifyNotForked 的入口会触发致命错误。O_CLOEXEC 在执行新程序时生效，无法解决单独 fork 的问题。
3. 若崩溃信息包含 ProcessState can not be used after fork，回查父进程首次初始化位置。可把初始化放在派生完成后，或让子进程执行新程序再独立初始化。

依据：Android 13 的 ProcessState.cpp 中 childPostFork、verifyNotForked 和 Linux 5.15 的 binder_mmap。

**Q4: [learning] C++ 的 Bp、Bn 和底层对象如何分工？**

BpInterface 和 BnInterface 把业务接口接到通用 Binder 对象上。客户端业务代理通过 BpBinder 发事务，服务端业务桩继承 BBinder 接收事务。

以传统 C++ libbinder 的 IFoo 接口为例，假设服务端实现名为 FooService。

1. **接口**：IFoo 继承 IInterface，声明业务方法。interface_cast 进入对应接口的 asInterface，先尝试查找本地接口，远端路径才需要业务代理。
2. **发送侧**：BpFoo 继承 `BpInterface<IFoo>`，把参数写进 Parcel，调用 remote()->transact。remote() 返回持有的 IBinder，内核远端路径通常是 BpBinder。后者持有句柄并转交 IPCThreadState。
3. **接收侧**：BnFoo 继承 `BnInterface<IFoo>`，因而也具备 BBinder 的事务入口。FooService 实现业务方法，BnFoo.onTransact 负责从事务码和参数恢复调用。二者不要求是两个独立服务对象。
4. **定位问题**：方法编号或读写顺序错，优先看 BpFoo 与 BnFoo。句柄失效、原生返回状态或驱动等待问题，继续看 BpBinder、IPCThreadState 和驱动。

这里描述传统 C++ 后端。使用 NDK 后端时生成类、持有类型和 API 不同，不能用找不到某个 C++ 宏来否定底层使用了 Binder。

阅读调用栈时可以用方法名区分两层。能看到 FooService 的业务方法说明已经到服务实现，只看到 BpBinder::transact 只能说明客户端进入了通用事务入口，还不能证明服务已经收到请求。

依据：Android 13 的 frameworks/native/libs/binder/include/binder/IInterface.h、Binder.cpp、BpBinder.cpp。

**Q5: [learning] IPCThreadState 如何收发同步事务？**

IPCThreadState 将事务命令写进当前线程的 mOut，通过 talkWithDriver 调用 ioctl，再从 mIn 读取驱动返回的命令。同步调用要等业务回复，远程 oneway 通常只等待驱动确认提交。

```text
BpBinder::transact → IPCThreadState::transact
  → writeTransactionData（把 BC_TRANSACTION 写入 mOut）
  → waitForResponse → talkWithDriver（ioctl BINDER_WRITE_READ）
  → 读取 mIn 中的 BR_REPLY（同步）或 BR_TRANSACTION_COMPLETE（oneway）
```

1. **写入发送缓冲**：`writeTransactionData` 将目标 `handle`、方法码 `code`、`flags`（默认附带 `TF_ACCEPT_FDS`）与载荷指针组装为 `binder_transaction_data`，连同 `BC_TRANSACTION` 命令写入 `mOut`。
2. **区分同步与异步等待**：非 `TF_ONE_WAY` 调用先校验进程调用限制（如 `servicemanager` 禁止同步外呼），随后进入 `waitForResponse` 阻塞等待 `BR_REPLY`（期间若收到对端回调 `BR_TRANSACTION` 会就地递归执行）。这也是在主线程做同步 Binder 调用会阻塞 UI 的根因。
3. **驱动交互细节**：`talkWithDriver` 仅在 `mIn` 已有命令全部消费完毕（`needRead`）时才向驱动请求读入新命令，避免覆盖未处理数据。若 Bionic 的 ioctl 返回 −1 且 errno 为 EINTR，talkWithDriver 会重试。

依据：Android 13 `frameworks/native/libs/binder/IPCThreadState.cpp` 的 `transact`、`waitForResponse`、`talkWithDriver`。

**Q6: [learning] 原生服务如何选择接收方式？**

startThreadPool 新建后台线程接收事务，joinThreadPool 让当前线程进入接收循环，setupPolling 让已有的事件循环监听 Binder 文件描述符。选择的关键是哪个线程负责接收请求。

1. **startThreadPool**：ProcessState 首次启动线程池时会创建 PoolThread，让它执行 joinThreadPool(true)。调用者返回后仍可继续启动服务。
2. **joinThreadPool**：当前线程循环执行 getAndExecuteCommand。主动加入的线程用 BC_ENTER_LOOPER 登记，响应驱动扩容的线程用 BC_REGISTER_LOOPER 登记。后者若收到 TIMED_OUT 可退出，不能据此假定每个空闲线程都会定时销毁。
3. **setupPolling**：当前线程登记后取出设备 fd，交给 Looper 监听。收到事件时调用 handlePolledCommands 处理命令，适合 servicemanager 这类需要在同一事件循环处理多种事件的进程。

例如服务主线程还要处理定时器时，直接调用 joinThreadPool 会让它长期停在收发循环。可以让后台池处理 Binder，或把 Binder fd 接到已有事件循环，后者要求回调及时返回。

依据：Android 13 `frameworks/native/libs/binder/ProcessState.cpp`、`IPCThreadState.cpp`。

## 第2节　引用管理与代理缓存

**Q7: [learning] sp 和 wp 如何管理 Binder 生命周期？**

`sp<T>` 持有强引用，`wp<T>` 保存可尝试提升的弱引用。RefBase 在本进程管理对象生命期，跨进程的引用变化还要经 BpBinder、IPCThreadState 和驱动传递，两个进程不会直接共享同一个计数器。

1. **强引用 sp**：持有对象强引用计数（调用 `incStrong`/`decStrong`），同时隐式增加一次弱引用计数。默认生命周期策略（`OBJECT_LIFETIME_STRONG`）下，强引用计数归零即销毁对象本体。
2. **弱引用 wp 与 promote**：仅增加独立引用计数块 `weakref_impl` 的弱引用计数，默认策略下不阻止对象销毁，用于打破循环引用或缓存 `BpBinder` 代理。使用前必须调用 `wp.promote()` 原子尝试升级为 `sp<T>`，升级失败返回空指针。
3. **弱生命周期模式**：通过 `extendObjectLifetime(OBJECT_LIFETIME_WEAK)` 可将对象销毁推迟到弱引用计数也归零时（`BpBinder` 常借此支持弱 Binder 引用与延迟清理）。

依据：Android 13 `system/core/libutils/include/utils/RefBase.h`、`StrongPointer.h`、`frameworks/native/libs/binder/BpBinder.cpp`。

**Q8: [learning] 如何排查 RefBase 的 Double owned？**

Double owned 表示 RefBase 对象进入析构时仍有强引用。应先找出谁触发析构，再判断哪个持有者仍未释放。

1. **定位**：根据 tombstone 的 Abort message 核对对象地址和强引用计数，沿析构堆栈查找显式 delete 或包装层释放逻辑。
2. **核对所有权**：检查对象是否已由 sp 管理，又被裸指针或另一套智能指针销毁。Java 包装对象被回收只是可能的触发时机。
3. **修复**：明确唯一的生命周期管理机制，按持有关系释放强引用。竞态问题可在调试构建启用引用跟踪后复现。

依据：Android 13 的 `system/core/libutils/RefBase.cpp` 和 `system/core/libutils/include/utils/RefBase.h`。

**Q9: [done] libbinder 属于 Android 哪一层，随谁编译，哪些组件会用到它？**

libbinder 是 Android 原生框架层的 C++ 通信库，源码位于 `frameworks/native/libs/binder/`。编译 Android 13 系统时，构建工具 Soong 将它作为独立模块生成共享库 `libbinder.so`。

1. **编译产物**：该目录的 `Android.bp` 用 cc_library 声明 libbinder，将 ProcessState.cpp、IPCThreadState.cpp、Parcel.cpp 等编译并链接到一起。Android 设备端配置禁用了这个模块的静态库版本。
2. **系统组件**：libandroid_runtime 和 servicemanager 都在构建配置的 shared_libs 中声明了对 libbinder 的依赖。它们动态链接 `libbinder.so`，各自的产物中无须再编入一份 libbinder 源码。
3. **普通应用**：Java 或 Kotlin 代码通过系统 Binder 接口发起跨进程调用时，框架通过 Java 本地接口（JNI）调用 libbinder。应用开发者无须把 `libbinder.so` 打进安装包。

以打开 `/dev/binder` 为例，libbinder 调用 Bionic 的 `libc.so` 提供的 open，内核再调用 Binder 驱动的 binder_open。这里涉及两个用户态共享库和一个内核驱动，三者分别构建。

依据：Android 13 的 `frameworks/native/libs/binder/Android.bp`、`frameworks/base/core/jni/Android.bp`、`frameworks/native/cmds/servicemanager/Android.bp`。

**Q10: [learning] ProcessState 如何复用 BpBinder？**

它按句柄查找代理表，在锁保护下尝试保活已有代理。若旧代理已不能取得有效引用，再为当前句柄创建代理。

缓存不能永久强持有所有远端对象，否则应用释放接口后代理也不会退出。排查时区分业务接口包装对象数量、底层 BpBinder 数量和驱动引用数。

**Q11: [learning] 首次访问句柄 0 为何先探测？**

上下文管理者没有通过普通回复交付给调用进程。Android 13 的 ProcessState 在首次建立这一路径的代理时探测目标，避免为已知死亡的管理者构造代理。

检查 getStrongProxyForHandle 中 handle 为 0 且没有可复用代理的分支。探测只说明当时可达，无法保证下一次服务查找一定成功。

## 第3节　命令缓冲与回复

**Q12: [learning] mOut、mIn 与业务 Parcel 有何区别？**

mOut、mIn 是线程与驱动交换命令的缓冲。data、reply 是一次业务事务的参数和返回数据。

mOut 中可以同时有引用操作和描述业务数据位置的事务命令。mIn 也可能先带回其他请求，再出现当前等待的回复。排查时应先识别命令类型。

**Q13: [learning] talkWithDriver 何时跳过读取？**

线程的输入缓冲中可能还有上次读取但尚未分派的命令。正常接收路径要先消费这些命令，再让驱动填充新内容。

检查 mIn 的当前位置与有效长度，并结合 doReceive 分支。短时间没有新的 ioctl，可能是线程正在执行已有命令或业务回调。

**Q14: [learning] 回复 Parcel 为何能直接引用映射区？**

原生收发层可以把已映射的数据、偏移表和释放回调交给 Parcel 管理，避免再复制整块回复。

查看 ipcSetDataReference 和释放路径。若要在回复对象销毁后继续使用某段数据，应在有效期内读出独立值，不能直接保留内部指针。

**Q15: [learning] BpBinder 如何处理事务前后的状态？**

普通内核 Binder 路径中，代理先检查目标状态，再把句柄、方法码、标志和数据交给当前线程。如果底层返回 DEAD_OBJECT，代理会记住死亡状态。

同一个代理后续可能直接返回死亡错误。即便目录已经发布新服务，也要重新取得代理。对照 Android 13 的 BpBinder.cpp 时注意区分内核路径与 RPC 传输路径。

**Q16: [learning] mOut 为何只存参数位置？**

内核事务协议接收数据地址和长度，用户空间只需在命令缓冲内放入驱动所需的描述信息。实际参数仍由原 Parcel 提供。

查看 ipcData、ipcDataSize 与 ipcObjects 对应的字段。提交命令前原数据必须保持有效，内核从这些地址读取后才会把内容交给目标进程。

**Q17: [learning] 等待回复时为何还能执行业务？**

等待循环会处理需要当前线程分派的其他命令。同步嵌套回调到来时，原调用线程可以先执行回调，随后继续等外层回复。

例如 A 调 B，B 再同步调 A。A 的等待栈里可能出现 executeCommand 和自身服务入口。检查锁时必须把这段嵌套执行也画进调用链。

## 第4节　原生接口分派

**Q18: [learning] BBinder 分派前后为何重置游标？**

调用者刚写完参数时游标通常在末尾，接收者要从头解释请求。回复生成完成后，调用方也需要从正确的起点读取。

在本地显式 transact 时尤其容易观察这一点。对照 Binder.cpp 的 setDataPosition 和 onTransact。直接取得本地接口执行普通方法则不会经历这段 Parcel 分派。

**Q19: [learning] 手写 C++ 接口要约定什么？**

两端必须约定接口描述符、事务码、参数顺序和回复格式。共享同一个头文件只能统一函数声明，跨进程后实际传输的仍是按顺序编码的字段。

![IHelloService 继承 IInterface，声明业务方法和接口转换入口](assets/ahao/11-01.png)

*阿豪《学穿 Binder》011 图 1（页面摘要）。IHelloService 继承 IInterface，声明业务方法和接口转换入口。*

例如 sayHelloTo 接收一个姓名。客户端写入接口令牌和姓名，服务端按相同规则读出并处理。若服务端先写执行状态再写计数，客户端就要按同一顺序检查状态和读取计数。

![作者手写 C++ 示例中两个业务方法的服务端日志](assets/ahao/10-01.png)

*阿豪《学穿 Binder》010 图 1。作者手写 C++ 示例中两个业务方法的服务端日志。*

不同方法都出现日志能证明分派到了对应实现。要证明回复解码正确，还应在客户端核对收到的结果，尤其要覆盖非零返回值和失败分支。

**Q20: [learning] BnInterface 为何需要多继承？**

业务接口定义能调用的方法，BBinder 提供本地 Binder 实体的事务入口。BnInterface 把两者结合起来，让一个服务实现既能被本地代码直接调用，也能接收远程事务。

![BnInterface 同时连接业务接口继承链与 BBinder 继承链](assets/ahao/11-02.png)

*阿豪《学穿 Binder》011 图 2（页面摘要）。BnInterface 同时连接业务接口继承链与 BBinder 继承链。*

1. 服务实现重写业务方法，例如 sum。直接持有该对象的本地代码可以调用它。
2. 远程请求经 BBinder::transact 进入 onTransact，手写的 Bn 类或生成的分派代码根据 code 读取参数。
3. 分派代码调用业务实现并把结果写回回复 Parcel。注册时 onAsBinder 提供的是本地 Binder 身份，业务实现的机器码没有离开服务进程。

依据 Android 13 `frameworks/native/libs/binder/include/binder/IInterface.h` 和 `Binder.cpp`。

**Q21: [learning] 业务代理为何还要持有 BpBinder？**

业务代理知道怎么编码 hello 接口，BpBinder 知道把事务发给哪个 Binder 对象。把两层分开后，不同接口都能使用相同的驱动收发逻辑。

![业务代理经 BpInterface 和 BpRefBase 持有远端 IBinder，与 Bn 端按契约对应](assets/ahao/11-03.png)

*阿豪《学穿 Binder》011 图 3（页面摘要）。业务代理经 BpInterface 和 BpRefBase 持有远端 IBinder，与 Bn 端按契约对应。*

BpHelloService 继承 BpInterface，后者借助 BpRefBase 保存远端 IBinder。调用 remote() 取得该对象后，再调用 transact。对普通内核远端对象，实际执行通用发送逻辑的是 BpBinder。

看图时区分继承和持有。业务代理可以有多个包装实例，它们仍可能指向同一个 BpBinder。服务端也不需要为每个客户端单独创建一份服务实现。

**Q22: [learning] C++ 客户端如何完成两次接口转换？**

通常需要区分两次。先取得能按名称查服务的 IServiceManager，再把查到的 IBinder 转成业务接口。已经缓存了其中某个接口时，可以复用它。

1. 获取管理器时，libbinder 通过上下文入口取得管理者引用。Android 13 还会经过 IServiceManager.cpp 的包装层。
2. 获取业务对象时，getService 或 checkService 返回通用的 IBinder。客户端要先检查空值，再用对应的 interface_cast 把引用包装为业务接口。
3. 调用时，业务代理选择事务码，底层 BpBinder 使用业务对象的句柄。把管理器的引用误当作业务引用，即使能构造代理，也不会把调用送到目标服务。

interface_cast 构造成功不能证明对端实现了预期版本。协议错误还可能在第一次事务的接口检查、方法分派或回复解码时出现。

**Q23: [learning] C++ 接口声明宏和实现宏各做什么？**

前者在接口类中声明描述符、接口转换等成员，后者在实现文件中定义相应逻辑并关联具体代理类。

阅读旧例时可以先找 IHelloService，再找 BpHelloService 和描述符。新平台对手写接口可能有构建限制，新增接口优先查看同版本 AIDL 生成结果。

## 第5节　代理、回退与本地调用

**Q24: [learning] 业务代理的 remote() 来自哪里？**

业务代理通过 BpInterface 继承 BpRefBase 的远端引用管理能力。remote() 返回其包装的 IBinder，真正的传输由该对象执行。

调用 sayHelloTo 时，业务代理知道姓名怎么写以及使用哪个方法码。BpBinder 只接收目标相关的通用事务信息，不依赖业务方法的 C++ 名称。

**Q25: [learning] 未知事务为何交给 BBinder？**

基类负责部分框架通用事务。业务层只处理自己的方法码，其余请求应给基类继续识别。

若默认分支直接返回成功，客户端可能把未知方法当成已执行。验证时分别调用已实现方法、查询接口描述符和请求未知方法，检查状态及回复内容。

**Q26: [learning] 本地调用为何跳过 onTransact？**

接口转换若通过 queryLocalInterface 获得本地实现，后续是普通虚函数调用。只有走 transact 分派时才会进入相应的 onTransact。

分别在业务实现、业务代理和 onTransact 设断点，并核对双方 PID。直接手动调用本地 BBinder 的 transact 仍可能触发本地分派，不能仅由进程相同推出断点必然跳过。

**Q27: [learning] 管理者代理和业务代理有何区别？**

前者调用服务目录的注册、查找等方法，后者调用具体服务。即使最后都经 libbinder 发送，二者的描述符和目标也不同。

Android 13 还要区分兼容层 ServiceManagerShim 和底层 AIDL 管理接口。追踪 getService 时先找到查找结果的 IBinder，再沿 interface_cast 进入业务侧。

## 第6节　原生开发套件接口

**Q28: [learning] libbinder_ndk 和 libbinder 怎么选？**

平台内部组件可使用平台 C++ 接口。需要稳定原生接口的场景优先评估 NDK 后端，跨 system/vendor 的原生 AIDL HAL 应采用稳定后端。

对照生成代码，平台后端常见 android::sp 和 android::binder::Status，NDK 后端常见 ndk::SpAIBinder 与 ndk::ScopedAStatus。选择后端还要检查目标分区、最低平台版本与依赖。

判断能否独立升级时，同时检查生成接口的稳定性、后端选择与实际链接依赖。仅替换链接库名称不会自动让原有接口兼容旧客户端。

**Q29: [learning] AIBinder 和 SpAIBinder 有何区别？**

AIBinder 是 NDK 层的不透明 Binder 对象，SpAIBinder 是用 C++ 对其强引用进行自动管理的包装。

先看接口交付的是借用指针还是已有强引用。用包装接管已有强引用后，不再手动重复释放。对照 binder_ibinder.h 和 binder_auto_utils.h 中的所有权约定。

**Q30: [learning] NDK 服务怎样发布和接收请求？**

具备平台权限的独立服务可用 AServiceManager_addService 发布对象，安排 Binder 线程池接收调用。客户端按同一实例名获取对象，再转换为生成的接口。

例如 AIDL HAL 常用接口描述符加 /default。分别检查发布返回状态、AServiceManager_waitForService 的等待位置和 ABinderProcess_joinThreadPool 的执行线程。Android 13 中管理者和进程控制头位于 include_platform，不能假定普通应用 SDK 都能使用。

**Q31: [learning] NDK 如何区分传输失败和业务失败？**

先检查 ScopedAStatus 是否成功。失败时分别检查异常类别、底层事务状态或服务特定错误码，成功后再读取输出参数。

例如车控服务主动拒绝当前模式下的请求，与传输过程中对端死亡，恢复策略不同。前者按业务条件处理，后者先重建连接并核对请求结果。

**Q32: [learning] NDK 死亡监听的 cookie 何时释放？**

cookie 关联本次监听的上下文。解除登记可能与死亡回调并发，不能只依据发出注销的时刻释放仍可能被访问的内存。

Android 13 的 AIBinder_DeathRecipient_setOnUnlinked 可用于安排每次登记对应的收尾。按登记次数管理所有权，并检查链接失败和主动注销分支，避免同一上下文被释放两次。

**Q33: [learning] Java 和 NDK 如何共享同一 Binder？**

在 JNI 中可用 AIBinder_fromJavaBinder 和 AIBinder_toJavaBinder 转换引用。转换保留目标身份，不会自动复制业务实现或改变接口协议。

检查空值、原生强引用与 Java 局部引用的释放范围。若需要在原生线程池中长期保存，保留受管理的原生引用，避免跨线程使用局部 Java 引用。

## 第7节　源码组织与构建依赖

**Q34: [learning] libbinder 的源码如何分工？**

按接入设备、线程收发和对象调用的顺序查找 Android 13 的 `frameworks/native/libs/binder/`：

1. **构建与声明**：Android.bp 定义模块和依赖，`include/binder/` 提供头文件。
2. **接入与收发**：ProcessState.cpp 打开设备、保存 fd 并建立映射；IPCThreadState.cpp 用 ioctl 收发驱动命令。
3. **调用与数据**：BpBinder.cpp、Binder.cpp 分别处理远端代理和本地对象；Parcel.cpp 表示参数，IServiceManager.cpp 负责服务目录接口。

ProcessState.h 的静态成员 initWithDriver 可通过类名调用；ProcessState.cpp 的 static 自由函数 open_driver 只在该编译单元内使用。

依据：Android 13 `frameworks/native/libs/binder/Android.bp`、`include/binder/ProcessState.h`、`ProcessState.cpp`。

**Q35: [learning] libbinder.so 如何构建和安装？**

Android 13 的 `frameworks/native/libs/binder/Android.bp` 将 ProcessState.cpp 列入 libbinder 的 srcs。它提供库的部分实现，servicemanager 则是这个库的使用方。

1. **编译与链接**：Soong 按架构、分区和链接方式选择变体。编译器把各源文件编成目标文件，链接器将共享变体链接为 libbinder.so，中间产物位于 `out/soong/.intermediates/frameworks/native/libs/binder/libbinder/` 下。
2. **安装与打包**：默认输出根为 out。产品选装的 64 位核心变体通常暂存到 `out/target/product/<TARGET_DEVICE>/system/lib64/libbinder.so`。设备名取产品配置的 PRODUCT_DEVICE，可能与产品名不同。
3. **设备与进程**：system 镜像挂载后，设备路径为 `/system/lib64/libbinder.so`。32 位使用 lib。若另行选装 vendor 变体，还可能有 `/vendor/lib64/libbinder.so`。`vendor_available: true` 本身无法证明两份都已安装。

在选定产品的构建环境中用 `get_build_var PRODUCT_OUT` 核对暂存根。运行时以进程映射为准，不能凭同名文件判断使用了哪个变体。

依据：Android 13 `build/make/core/envsetup.mk`、`build/soong/android/paths.go`、`build/soong/cc/library.go` 和 `installer.go`。

**Q36: [learning] libbinder 如何公开接口并引入依赖？**

在 Android.bp 中，向下游公开头文件决定谁能看见声明，链接依赖决定哪些库提供实现。libbinder 同时扮演两种角色。

1. **向 servicemanager 提供接口**：libbinder_headers 用 `export_include_dirs: ["include"]` 导出自己的目录。libbinder 通过 header_libs 使用它，再通过 export_header_lib_headers 向下游转交。
2. **向 servicemanager 提供实现**：servicemanager 用 shared_libs 链接 libbinder。编译器因此能获得导出的目录，链接器也能找到 ProcessState 的实现。
3. **向 libc 请求实现**：ProcessState.cpp 包含 `<fcntl.h>`。Soong 默认系统库包含 libc、libm 和 libdl，未指定 system_shared_libs 时采用这组默认值，显式写 `system_shared_libs: []` 会清空它们。

如果去掉头文件转交，libbinder 自身仍能使用 header_libs。在没有其他搜索路径的前提下，下游会找不到 ProcessState.h。若保留搜索路径却缺失实现，错误会出现在链接阶段。

依据：Android 13 `frameworks/native/libs/binder/Android.bp`、`build/soong/cc/config/bionic.go` 和 `build/soong/cc/linker.go`。

**Q37: [learning] 如何从头文件追到 C++ 实现？**

先根据头文件和链接依赖确定所属库，再按类名和函数名搜索定义。Android 13 的 servicemanager 包含 `<binder/ProcessState.h>` 并链接 libbinder，应从 `frameworks/native/libs/binder` 开始查。

`#include <binder/ProcessState.h>` 与 `-Iframeworks/native/libs/binder/include` 拼接，得到 `frameworks/native/libs/binder/include/binder/ProcessState.h`。`using ::android::ProcessState;` 使 main.cpp 可以直接写类名。

在源码根目录查找定义和编译记录。

```bash
rg -n 'ProcessState::initWithDriver\s*\(' frameworks/native/libs/binder
rg -o 'frameworks/native/(cmds/servicemanager/main|libs/binder/ProcessState)\.cpp' \
    out/soong/development/ide/compdb/compile_commands.json | sort -u
```

1. 第一条定位 ProcessState.cpp 中带函数体的定义。静态成员只在类内声明时写 static，类外定义写 `ProcessState::initWithDriver`。libhwbinder 也有同名类，应以当前模块的依赖为准。
2. 第二条在已生成的编译数据库里查两个源文件。`-o` 只输出匹配路径，`sort -u` 去重。两条路径都出现仅能证明存在编译记录。若 sp 或 RefBase 仍标红，继续核对 IDE 加载的数据库、变体和头文件搜索目录。

依据：Android 13 `frameworks/native/cmds/servicemanager/Android.bp`、`frameworks/native/libs/binder/ProcessState.cpp`。
