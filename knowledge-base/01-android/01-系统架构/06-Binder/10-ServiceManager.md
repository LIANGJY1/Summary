# 第 36 章　ServiceManager

[上一章](09-AIDL.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](11-线程调度.md)

当前实现以 Android 13 的 frameworks/native/cmds/servicemanager 为主。第二章回看 Android 10 的 C 示例和 Goldfish 4.14 图解，旧管理协议仅用于对照。

## 第1节　管理者入口与服务类型

**Q1: [learning] servicemanager 如何取得管理权？**

servicemanager 先打开目标 Binder 设备并向驱动登记该域的上下文管理节点，再通过主线程事件循环处理注册和查询。前一步让其他进程能找到它，后一步让它能回答请求。

1. init 启动管理进程。main 创建 ServiceManager 实现，把它以 manager 为名加入注册表，并设置本地上下文对象。
2. ProcessState::becomeContextManager 请求驱动建立特殊节点。驱动检查该域是否已有管理者、调用凭证是否允许以及管理者用户标识等条件，再保存管理节点。
3. 主线程进入事件循环后，才持续读取和处理注册、查询、死亡通知。成功登记节点不意味着此时已经能及时处理任意查询。

依据：Android 13 的 frameworks/native/cmds/servicemanager/main.cpp、ProcessState::becomeContextManager，Linux 5.15 的 binder_ioctl_set_ctx_mgr。

**Q2: [learning] 句柄 0 如何变成管理者代理？**

Binder 驱动为每个通信域约定了特殊入口 0。客户端可以先为这个入口取得代理，再用服务名查询其他对象，因而不需要预先知道服务管理器的进程号或地址。

1. **建立入口**：servicemanager 将本地对象作为上下文管理者交给驱动。Android 13 的 ProcessState::becomeContextManager 先尝试 BINDER_SET_CONTEXT_MGR_EXT，兼容路径可退回 BINDER_SET_CONTEXT_MGR。
2. **取得引用**：Java ServiceManager.getIServiceManager 经 BinderInternal.getContextObject 进入原生层。ProcessState::getContextObject 请求 getStrongProxyForHandle(0)。该版本在需要新建句柄 0 的代理时先发送 PING_TRANSACTION 探测管理者。
3. **包装接口**：Java 侧用 ServiceManagerNative.asInterface 得到可发起查询的接口。之后查 activity 得到另一个引用，向它发事务时驱动按该引用寻址，不用再走句柄 0。

在不同 Binder 上下文里，0 可以指向不同管理者。把 hwbinder 域里的服务名交给普通 Binder 的管理器，名称相同也不会使两个注册表互通。

依据：Android 13 的 ServiceManager.java、android_util_Binder.cpp、ProcessState.cpp，Linux 5.15 的 binder_ioctl_set_ctx_mgr 与 binder_transaction。

**Q3: [learning] 线程上限为 0 为何还能接请求？**

servicemanager 的主线程通过 Looper 监听 Binder 文件描述符，有工作时主动读取并分派事务。上限为 0 限制的是驱动请求新增线程的数量，主线程仍可接收同步查询。

1. setupPolling 准备 Binder 轮询，BinderCallback 在描述符可读时调用 handlePolledCommands。若当前处理函数阻塞，后续注册和查询也会排队。
2. FATAL_IF_NOT_ONEWAY 限制本进程通过相应 libbinder 路径主动发起同步远程调用，降低主循环等待其他服务的风险。回复已有请求仍能正常发送。
3. 同一 Looper 还监听周期为 5 秒的 timerfd，触发 handleClientCallbacks 检查客户端引用变化，供按需服务判断空闲。该周期不决定查询超时或服务退出时刻。

依据：Android 13 的 frameworks/native/cmds/servicemanager/main.cpp、ServiceManager.cpp 和 IPCThreadState.cpp。

**Q4: [learning] Android 的三种服务管理器如何分工？**

ServiceManager 按名称发布和查询 Binder 服务，SystemServiceManager 管理系统服务生命周期，LocalServices 让同一进程的代码直接共享 Java 实现。启动了服务并不代表这三个入口都能找到它。

- **SystemServiceManager**：在 system_server 内创建 SystemService、调用 onStart 并分发启动阶段。完成 onStart 不表示服务已发布所有对外接口。
- **ServiceManager**：Java 框架通过它把名称和 IBinder 注册到对应管理者，其他有权进程可以按名取得引用。普通应用的 bound Service 走组件绑定路径。
- **LocalServices**：以类型为键在本进程保存对象。调用者直接执行实现，可能继承当前线程的来访身份，也可能在持锁状态下重入。

例如一个服务同时发布面向应用的受限接口和供系统内部使用的管理接口。只允许同进程访问的管理方法应留在内部接口，不能因为两个接口由同一个类实现就默认它们拥有相同调用者。

依据：Android 13 的 SystemServiceManager.startService、SystemService.java、LocalServices.java 与 ServiceManager.java。

**Q5: [learning] AMS 如何注册服务？**

ActivityManagerService（AMS）在 system_server 中通过 ServiceManager.addService 发布名为 activity 的 Binder 接口。原生 servicemanager 保存名称与引用的对应关系，并监听远端服务死亡。

1. system_server 在 setSystemProcess 中调用 ServiceManager.addService。驱动将本地 Binder 对象转换成接收方可用的引用。
2. ServiceManager.h 中 mNameToService 使用 std::map，键为名称，值包含 Binder 引用与注册信息。内核的句柄索引解决引用寻址，无须理解 activity 字符串。
3. 对远端对象，注册时调用 linkToDeath。binderDied 按死亡对象匹配并清理记录，若同名项已指向其他对象，旧通知不能删除新对象。客户端已持有的旧代理也不会自动指向新实例。

例如应用拿到 activity 服务后连续调用两次，只有按名查询阶段需要查注册表。随后的业务调用由驱动按应用的句柄表寻址。

依据：Android 13 的 ActivityManagerService.setSystemProcess、ServiceManager.h、ServiceManager.cpp。

**Q6: [learning] 获取系统服务与绑定组件有何区别？**

getSystemService 通常直接返回框架提供的管理类对象。bindService 请求系统建立组件连接，客户端要等到 onServiceConnected 收到 IBinder，才能把它转换成业务接口。

- **系统服务**：应用按公开接口调用管理类。管理类可能缓存代理、做参数检查、处理异常或从本地缓存读结果。拿到管理类不能说明刚刚发生了跨进程事务。
- **绑定服务**：客户端用双方约定的 Stub.asInterface 转换 IBinder。若服务只返回暴露 getService 方法的自定义本地 Binder，直接强转只适合同进程实现。移到独立进程后拿到的是代理，不能再强转为原实现类。

判断一次调用是否越过进程边界时，把注册或绑定阶段与实际方法调用分开追踪。可对照两端进程号、生成的 asInterface 分支及本次调用的事务轨迹。

依据：Android 13 的 ContextImpl、SystemServiceRegistry、LoadedApk.ServiceDispatcher 与 BinderProxy.queryLocalInterface。

## 第2节　查询与按需启动

**Q7: [learning] getSystemService 每次都会跨进程吗？**

不一定。框架可能复用管理类对象或已查到的 IBinder。即使取对象时没有跨进程，调用这个对象的业务方法仍可能每次都发起 Binder 事务。

1. **管理类**：Android 13 的 CachedServiceFetcher 使用 ContextImpl 的服务缓存，StaticServiceFetcher 在获取器中保存实例。更换 Context 后对象是否相同取决于对应获取器。
2. **Binder 引用**：ServiceManager 的 sCache 保存预填充的部分服务。某些管理类另有静态接口缓存，例如 ActivityManager.getService 使用 Singleton。管理类对象相同与代理存活是两件事。
3. **业务数据**：连续调用同一个 getter，可能读本地字段、命中数据缓存，也可能每次都 transact。需要跟到这个方法的实际实现。

验证时把首次获取、再次获取、连续两次业务调用标成四个独立区间。若后两段都出现发往同一业务服务的事务，继续缓存 manager 对这两次往返没有帮助。

依据：Android 13 的 SystemServiceRegistry、ServiceManager.getService、ActivityManager.IActivityManagerSingleton。

**Q8: [learning] 三种服务查询接口如何选？**

checkService 探测当前是否可见，waitForService 适合允许阻塞且必须等服务注册的系统线程。getService 是否重试或触发启动取决于调用入口。

1. **服务端接口**：checkService 与 getService 分别传入 false 和 true 给 tryGetService。后者在允许查找且缺失时可请求 init 按接口启动服务，本次仍可返回空。
2. **Java 框架**：ServiceManager.getService 先查启动时填充的 sCache，未命中才调用 rawGetService。在 Android 13 的远程路径，ServiceManagerNative.asInterface 创建 ServiceManagerProxy，后者的 getService 实际转给 mServiceManager.checkService。不能根据 Java 方法名推断会拉起按需服务。
3. **原生包装**：ServiceManagerShim 的 getService 会限时重试 checkService。waitForService 先请求服务，未取得时注册通知并再次尝试。若服务永远无法注册，等待可能持续下去。

依据：Android 13 的 ServiceManager.java、ServiceManagerNative.java、frameworks/native/libs/binder/IServiceManager.cpp 与 cmds/servicemanager/ServiceManager.cpp。

**Q9: [learning] 按需服务何时启动和退出？**

允许触发启动的查询可以请求 init 拉起服务，但服务要完成注册后才能被查到。按需服务是否退出取决于客户端引用和退出策略，关闭最后一个界面并不等于释放最后一个引用。

1. **检查查询入口**：Android 13 的 Java ServiceManagerProxy.getService 转发为 checkService。只执行这种探测不会触发原生管理器的缺失启动分支。系统原生侧需要等待的场景可沿 waitForService 追踪。
2. **检查启动**：有权限的启动型查询未找到服务时，tryStartService 请求 init 按接口名称启动。核对 init 服务声明中的接口名、实例名、可执行程序是否启动以及注册时的拒绝日志。启动请求返回与服务完成 addService 之间存在时间差。
3. **检查退出**：服务需接入 LazyServiceRegistrar 等相应机制。关闭界面后，单例、其他客户端和同进程托管的其他服务仍可能留下引用。管理者周期性检查客户端变化，注册器还要确认能安全注销。
4. **验证竞态**：在最后一个客户端释放时立即让另一个客户端查询，检查注销失败后的恢复和服务重新取得过程。不能用固定休眠代替注册通知，也不能用单次进程仍在断定泄漏。

依据：Android 13 的 ServiceManagerNative.java、ServiceManager::tryStartService、handleClientCallbacks 和 LazyServiceRegistrar.cpp 中 onClients、tryUnregisterLocked。

**Q10: [learning] 同名服务重注册会替换旧代理吗？**

不会。服务名用于查找，代理持有的是上一次查到的 Binder 引用。更新注册表只影响后续真正查询该表的调用。

假设平台服务有权以相同名称重新注册，旧实例 A 和新实例 B 是不同的 Binder 对象。

1. 客户端先查到 A。服务端随后把同一个名称重新注册为 B。若 A 仍存活，原代理上的方法仍可能在 A 执行。
2. 若 A 死亡，原引用会失效。Android 13 的 servicemanager 按死亡对象清理记录，当前同名项已经指向 B 时，不应被 A 的死亡通知删除。
3. 客户端要按接口约定重新获取服务，检查管理类是否仍缓存旧代理，再为新引用恢复死亡监听和订阅。仅凭服务名出现在列表里，无法证明当前客户端正在使用 B。

验证时让两个实例分别返回不同的实例标识，对比旧代理、重新查询的结果和服务端日志。即使两个实例在同一进程，进程号也无法区分它们。

依据：Android 13 `frameworks/native/cmds/servicemanager/ServiceManager.cpp` 的 addService、tryGetService、binderDied，以及 ServiceManager.java 的 sCache。

**Q11: [learning] Android 13 如何替代 binder_loop？**

接收和分派请求的实现变了，服务名映射和上下文管理者的职责仍然存在。旧版直接读写驱动协议，新版把大量工作交给 libbinder 和 AIDL。

| 阅读目标 | Android 10 C 示例 | Android 13 平台实现 |
|---|---|---|
| 取得管理者身份 | binder_become_context_manager | ProcessState::becomeContextManager 优先尝试 BINDER_SET_CONTEXT_MGR_EXT |
| 等待驱动事件 | binder_loop | BinderCallback 配合 Looper 和 IPCThreadState |
| 处理发布请求 | svcmgr_handler 按事务码分支 | AIDL 分派到 ServiceManager::addService |

对照 `frameworks/native/cmds/servicemanager/main.cpp` 和同目录 ServiceManager.cpp。旧代码里手写的命令解析今天仍能在 libbinder 找到相应职责。

## 第3节　注册、通知与实例

**Q12: [learning] servicemanager 为何登记自己？**

句柄 0 解决如何先找到管理者，按名称登记则让管理者也能被常规目录操作识别。两者的入口不同。

在 main.cpp 中对照创建 ServiceManager、登记 manager、设置上下文管理者及启动事件循环的顺序。客户端第一次建立目录代理仍然有独立入口，避免先查目录才能找到目录的循环依赖。

**Q13: [learning] servicemanager 如何读取驱动命令？**

Android 13 通过 BinderCallback 把 Binder 设备描述符接入 Looper。可读事件触发回调，再由 IPCThreadState 读取并分派命令。

从 BinderCallback::setupTo 的 setupPolling 和 addFd，跟到 handleEvent 中的 handlePolledCommands。等待事件和执行注册逻辑可以在同一主线程完成，因此耗时任务会阻塞后续目录请求。

**Q14: [learning] addService 登记前检查什么？**

它检查调用者是否有发布资格、访问策略是否允许、对象和名称是否合法。针对声明式接口还可能检查设备清单。

沿 ServiceManager.cpp 的 addService 区分权限拒绝、非法参数和远端死亡监听建立失败。仅看到客户端发出 BC_TRANSACTION，无法说明管理者已更新服务表。

**Q15: [learning] 服务缺失时何时触发启动？**

原生管理者的 getService 与 checkService 分别把不同的 startIfNotFound 值传给 tryGetService。允许启动的路径在查找不到时可以触发按需启动。

沿服务端 tryStartService 再检查 init 的接口声明和启动日志。发出启动请求与服务完成发布有时间差，首次查询可能仍为空。不同语言封装的同名方法还需核对最终调用了哪个入口。

**Q16: [learning] 订阅时服务已发布还能收到通知吗？**

Android 13 的 registerForNotifications 在登记回调后还会检查现有服务，已登记的服务可以直接触发通知。

这能覆盖先查询为空、随后服务发布、最后注册回调的窗口。客户端仍要处理通知与本地查询结果重复的情况，按实际 Binder 身份更新连接，并在结束等待后注销。

**Q17: [learning] 服务已声明为何仍查不到实例？**

声明描述设备应提供的接口实例，运行时目录记录已经发布的对象。进程未启动、初始化失败或名称不匹配时，两者可以不一致。

依次核对设备清单、完整实例名、init 状态和 addService 结果。针对同一调用身份比较 isDeclared 和 checkService，避免用一个查询结果推断所有阶段都正常。

**Q18: [learning] 服务注册通知和客户端通知有何不同？**

注册通知回答某个服务何时可用，客户端通知回答该服务当前是否还有外部使用者。两种通知的接收方和决策不同。

等待车辆接口的消费者关心 onRegistration，按需服务的生命周期管理者关心 onClients。后者只提供引用使用情况，不能代表当前业务任务全部完成。

**Q19: [learning] 多实例服务为何要用完整实例名？**

接口描述符说明协议，实例名选择具体实现。同一接口的多个实例可以具有不同资源、权限或可用状态。

例如某平台为同一接口发布两个实例，调用端要与服务端和清单共同约定名称。不能靠修改事务码选择另一实例，也不能把 default 理解成自动探测任意实例。

## 第4节　旧版服务管理器

**Q20: [learning] C 示例为何启动三个进程？**

服务管理器提供按名查找入口，服务端发布可调用对象，客户端先得到引用再发请求。三者都在用户态执行，内核驱动负责它们之间的传输。

![客户端、服务端和服务管理器位于用户态，驱动位于内核态](assets/ahao/06-01.png)

*阿豪《学穿 Binder》006 图 1。客户端、服务端和服务管理器位于用户态，驱动位于内核态。*

![定义接口、注册服务、查询服务和发起业务请求四个阶段](assets/ahao/02-06.png)

*阿豪《学穿 Binder》002 图 6。定义接口、注册服务、查询服务和发起业务请求四个阶段。*

在作者的 hello 示例中，服务端用 svcmgr_publish 发布，客户端用 svcmgr_lookup 查询。若查询已经成功而方法没有执行，先看服务端是否进入接收循环，再看 handler 是否识别该 code。重查服务名不能代替处理事务。

**Q21: [learning] C 版服务管理器如何取得句柄 0？**

它先接入驱动，再请求成为当前设备的上下文管理者，最后进入接收循环。句柄 0 是客户端访问该域管理者的特殊入口，普通进程只打开设备不会自动成为管理者。

![C 版管理进程从打开设备到登记上下文管理者再进入循环](assets/ahao/04-01.png)

*阿豪《学穿 Binder》004 图 1。C 版管理进程从打开设备到登记上下文管理者再进入循环。*

![内核驱动初始化与用户态 ServiceManager 启动的执行时序](assets/ahao/07-01.png)

*阿豪《学穿 Binder》007 图 1。内核驱动初始化与用户态 ServiceManager 启动的执行时序。*

![上下文管理节点与 binder_context 之间的联系](assets/ahao/06-08.png)

*阿豪《学穿 Binder》006 图 8。上下文管理节点与 binder_context 之间的联系。*

注意 C 示例中用户态辅助函数也叫 binder_open。它封装打开设备、检查协议和建立映射。内核同名函数只负责这次设备打开的驱动状态。看调用栈时先确认代码属于哪个文件。

Android 13 改由原生 servicemanager 的 ProcessState 和 Looper 完成对应工作。旧图可用来理解职责，当前入口见 [ServiceManager](10-ServiceManager.md) Q1–Q3。

**Q22: [learning] 同一设备能有两个服务管理器吗？**

一个 Binder 上下文同时只能有一个上下文管理者。系统服务管理器占据该位置时，第二个实例无法接管同一设备。

调试业务服务可以使用系统支持的注册接口并满足平台策略。验证旧管理者本身则需要独立的实验上下文，确保测试三方连接同一设备。旧 C 管理协议与新平台也要分别核对。

**Q23: [learning] 调用前为何先查服务？**

前一次按名字向管理者索取业务引用，后一次用该引用执行具体业务。查找本身也需要一次 Binder 事务。

记录两次事务的目标和方法码。查找的目标是 0，载荷包含名称。业务请求改用查询结果，载荷按 hello 接口编码。拿到有效引用后可以复用，目标死亡后要重新查找。

**Q24: [learning] 注册时为何既传名称又传对象？**

名称让管理器以后能按字符串检索，Binder 对象让驱动能建立可调用的引用。只发字符串，客户端即使知道名字也得不到服务端对象。

![服务进程把注册请求发给管理器，注册后进入接收循环](assets/ahao/04-07.png)

*阿豪《学穿 Binder》004 图 7。服务进程把注册请求发给管理器，注册后进入接收循环。*

![注册请求数据区中的接口标识、名称和本地 Binder 对象](assets/ahao/08-05.png)

*阿豪《学穿 Binder》008 图 5。注册请求数据区中的接口标识、名称和本地 Binder 对象。*

1. 请求的目标是管理者，业务操作是添加服务。待注册的 hello 对象位于参数中。
2. 驱动识别本地对象，为其建立或复用节点，交给管理器一份在管理器进程有效的引用。示例里标识本地处理函数的地址只在所属进程有意义。
3. 管理器确认调用者有权注册后保存名称与引用，并把结果回复给发布方。客户端查找时才会取得自己的引用。

图中头部顺序来自旧版 C 示例。新版本接口可能新增头字段，正式代码应使用对应版本的生成代码和接口令牌写入方法。

**Q25: [learning] 旧版服务管理器如何审核注册？**

先解析目标接口和操作，再检查名称、传入对象、调用身份及发布策略。管理者有权拒绝驱动已经送达的请求。

观察 binder_call 的通信结果与回复内的登记结果。通信成功且服务表中没有名称时，要继续看管理者的返回状态和访问控制日志。

## 第5节　引用、句柄与寻址

**Q26: [learning] 注册服务为何既持有引用又监听死亡？**

前者维持服务引用，后者在服务进程消失时通知管理者清理登记。引用的存在无法阻止远端进程退出。

注册请求缓冲随后要归还，管理者仍需为后续查询保存独立引用。进程死亡时还应检查被清理的是否仍为当前登记对象，避免误删新实例。

**Q27: [learning] 同一服务为何有不同句柄？**

句柄属于持有引用的一方。注册时管理器获得自己的引用，查询时驱动再把同一个目标转换成客户端可用的句柄。三方靠节点身份关联。

![多个进程各自的引用通过驱动关联到相同服务节点](assets/ahao/06-07.jpg)

*阿豪《学穿 Binder》006 图 7。多个进程各自的引用通过驱动关联到相同服务节点。*

![注册阶段服务进程的节点与管理器引用表之间的对应关系](assets/ahao/06-09.png)

*阿豪《学穿 Binder》006 图 9。注册阶段服务进程的节点与管理器引用表之间的对应关系。*

![查找请求通过管理者入口发送，数据区中携带待查服务名](assets/ahao/05-01.png)

*阿豪《学穿 Binder》005 图 1。查找请求通过管理者入口发送，数据区中携带待查服务名。*

![查询回复把管理器持有的引用转换为客户端句柄](assets/ahao/06-10.png)

*阿豪《学穿 Binder》006 图 10。查询回复把管理器持有的引用转换为客户端句柄。*

例如管理器用句柄 5 指向 hello，客户端收到的可能是 8。下一次客户端要把 8 放到目标字段，并填写 hello 接口的方法码。若仍把 0 作为目标，请求就会再次发给服务管理器。

可以先查 hello 再查 calculator，随后分别使用两个引用交错调用。目标由每次事务的句柄决定，与最后一次查询哪个服务无关。

**Q28: [learning] 查询服务后为何先持有引用再释放缓冲？**

查询回复缓冲临时承载了对象引用。客户端要在归还缓冲后继续使用该对象，就需要先声明自己继续持有引用。

对照 svcmgr_lookup 的操作顺序，先解码并检查句柄，再取得引用，最后释放本次回复。使用结束时还要与相应释放动作配对。

**Q29: [learning] 拿到句柄后还要经过管理者吗？**

不需要。客户端用已获得的业务句柄直接发起事务，驱动找到对应服务节点，服务进程按事务码执行 sayHello。

1. binder_call 提交同步请求并等候回复。即使先收到 BR_TRANSACTION_COMPLETE，也只能确认提交阶段完成。
2. 服务端从 binder_loop 收到 BR_TRANSACTION，test_server_handler 把业务请求交给 hello_service_handler，后者按方法码调用实现。
3. binder_send_reply 提交 BC_REPLY。驱动根据同步事务关系定位原等待线程，客户端收到 BR_REPLY 后才解析结果。

最后检查协议层次。旧 C 示例的业务处理函数可以先写异常状态、再写业务结果。客户端只读取第一个整数得到 0 时，要对照写入顺序判断它是状态还是结果。

## 第6节　原生服务接入与验证

**Q30: [learning] 服务已注册为何取不到 Manager？**

注册表里有 Binder 名称，只说明该域发布了服务。Context.getSystemService 还依赖框架侧的名称或类型映射、获取器和管理类构造逻辑，调用身份也可能影响查找。

假设系统镜像新增示例服务 sample_counter，使用字符串和管理类两种入口检查。

1. **服务进程**：核对 SystemService.onStart 是否经 publishBinderService 发布正确名称和 Stub。只调用 publishLocalService 会进入同进程 LocalServices，外部进程无法从 servicemanager 查到。
2. **框架入口**：从 ContextImpl.getSystemService 跟进 SystemServiceRegistry，查同名 ServiceFetcher 是否注册。字符串入口成功而类入口失败，再查管理类到名称的映射。
3. **实例构造**：记录创建管理类时使用的名称、用户和异常。shell 看得见而目标进程查不到，要检查后者的查找权限和隔离状态。获取器也可能因设备不支持该功能返回空。
4. **业务验证**：在目标进程执行一个只读方法。管理类已经创建，但首次方法调用才取得代理的实现，仍可能在调用时失败。

依据：Android 13 的 SystemService.publishBinderService、publishLocalService、ContextImpl.getSystemService 和 SystemServiceRegistry。

**Q31: [learning] 如何验证服务已注册且可调用？**

分别验证服务名、诊断入口和目标应用的真实方法调用。service check 能查到名称，dumpsys 能返回诊断信息，都不能证明目标应用有权执行某个业务方法。

以 Android 13 普通 Binder 域的 activity 为例，在已授权的调试设备上逐步执行。

1. `adb shell service check activity` 按名称检查 shell 此时能否取得引用。若未找到，先核对时间、域和实际注册名。
2. `adb shell service list` 列出 shell 可见名称与可取得的接口描述符。用 activity 对应的 IActivityManager 确认对象类型，避免把 activity_task 当成同一个接口。
3. `adb shell dumpsys -t 5 activity activities` 让 dumpsys 为服务转储设置 5 秒等待，activities 是传给目标服务的子命令。超时只说明转储没有及时完成，不能直接判定整个进程死亡。
4. 在出现问题的应用中调用允许使用的只读接口，记录调用前后、实际身份和异常。转储被拒而业务正常时先查转储权限。转储成功但应用长时间等待时，继续跟踪具体方法的锁和下游依赖。

若目标是普通应用通过 onBind 发布的接口，用 `adb shell dumpsys activity services` 查看组件与连接记录。它无须出现在全局 service list 中。

依据：Android 13 的 frameworks/native/cmds/service/service.cpp、cmds/dumpsys/dumpsys.cpp 与 ActivityManagerService.dump。

**Q32: [learning] 原生服务如何随系统启动？**

构建系统要把可执行文件和启动配置装入产品镜像，init 要能启动进程，进程还要完成 Binder 注册并持续处理请求。任何一项缺失，都可能表现为客户端查不到服务。

| 观察到的现象 | 优先检查 | 这一步能证明什么 |
|---|---|---|
| 源码可编译，设备上没有文件 | Android.bp 的模块名、产品选择和实际安装分区 | 产物是否进入当前镜像 |
| 文件存在，进程未启动 | init 服务声明、路径、触发条件及启动日志 | init 是否尝试执行它 |
| 进程存活，服务名不存在 | addService 返回状态、设备域、服务名和拒绝日志 | 是否完成发布 |
| 服务名存在，请求不返回 | 线程是否进入接收循环、是否在等锁或下游 | 是否具备处理能力 |

手工启动适合隔离业务代码问题。要验收开机路径，还需冷启动后按相同顺序核对，并用预期客户端身份发起一次只读调用。

**Q33: [learning] 服务注册成功就能处理请求吗？**

注册成功意味着客户端可能已经查到引用。若依赖尚未准备好或没有线程接收请求，第一次调用仍可能阻塞或失败。

假设服务发布后才同步加载配置，而负责初始化的线程又在等待某个客户端回调。客户端拿到引用后立即查询配置，两边可能互相等待。将关键依赖准备好再发布，或显式返回未就绪并提供就绪通知，都比让调用方盲等更容易验证。

对照测试应覆盖刚注册时立即查询、服务重启后重新获取、回调到达时客户端已退出三种情况。分别核对可见时间、首个方法进入时间和第一笔有效结果的时间。

**Q34: [learning] 编译成功为何镜像里没有服务？**

定义构建模块和把模块选入产品是两步。单独构建能生成产物，整机镜像还要包含对应模块及其安装目标。

从 Android.bp 的 cc_binary 名称查到产品配置，再核对输出分区、设备实际文件和运行镜像版本。若模块由其他模块依赖带入，也要验证最终安装清单。

**Q35: [learning] init 服务名与 Binder 服务名有何区别？**

init 根据服务声明和启动触发条件拉起进程。进程执行 addService 时另行提供 Binder 服务名，客户端查找使用后者。

例如可执行文件叫 hellod，init 服务叫 hello_daemon，目录登记名叫 hello。查进程、查 init 状态和查 Binder 服务时分别使用三个名字，它们不需要相同。

**Q36: [learning] 进程已启动为何首次查询为空？**

进程创建后还要初始化依赖、连接驱动并完成发布。init 看到运行中的进程时，服务目录可能尚未更新。

比较进程启动时间、addService 返回时间和查询时间。需要等待的系统客户端可以在合适的工作线程使用注册通知或等待接口，并处理永久失败，避免在主线程循环查询。

## 第7节　框架服务接入与发布

**Q37: [learning] Java 服务已启动为何不在服务列表？**

创建服务实例只说明对象存在。要让同一通信域内有权限的进程按名称查到它，服务还要向 ServiceManager 发布一个 IBinder。

以继承 SystemService 的服务为例，SystemServiceManager 启动服务后调用 onStart，服务可在其中调用 publishBinderService。依赖其他服务的工作可以留到相应启动阶段，提前收到的请求要有明确的未就绪处理。

![作者示例中 SystemServer 的启动记录和 Java 服务收到方法调用的日志](assets/ahao/21-01.png)

*阿豪《学穿 Binder》021 图 1。作者示例中 SystemServer 的启动记录和 Java 服务收到方法调用的日志。*

核对时分别找构造和 onStart 日志、发布结果、调用方查询结果、方法入口日志。前两项正常而应用查不到时，再比较 shell 与应用的身份及访问策略。

**Q38: [learning] 新服务如何接入 getSystemService？**

Context 需要知道服务名或管理类对应哪个工厂。仅在 ServiceManager 中发布 Stub，并不会自动给应用增加一个框架 API。

在平台代码中，SystemServiceRegistry 关联名称、管理类和创建逻辑。工厂拿到 IBinder 后转换成业务接口，再包装成应用使用的 Manager。对第三方应用，还要明确 SDK 可见性、调用权限及服务端身份校验。

![示例应用调用自定义服务时的日志，留意非 SDK 接口警告与业务输出的区别](assets/ahao/22-01.png)

*阿豪《学穿 Binder》022 图 1。示例应用调用自定义服务时的日志，留意非 SDK 接口警告与业务输出的区别。*

示例设备能执行隐藏接口不代表 SDK 承诺兼容。若只是两个应用互通，通常使用显式绑定的 Service 暴露 AIDL 接口，避免依赖平台私有注册表。

**Q39: [learning] 本地服务和远程服务如何选？**

同一进程内共享内部能力，可以向 LocalServices 登记一个接口实现。其他进程需要访问时，才需要可跨进程传递的入口，例如向 ServiceManager 发布 Binder。

同一个服务可以同时发布两种接口。内部调用按 Class 取对象，直接在调用线程执行，没有新的 Binder 身份切换。如果入口本来就在处理外部事务，调用内部方法时仍可能带着外部调用者身份，必须明确鉴权位置。

本题依据 Android 13 的 `frameworks/base/core/java/com/android/server/LocalServices.java` 和 SystemService 的 publishLocalService 补充。原系列补充页只有标题。

**Q40: [learning] SystemServer 为何找不到生成的 Stub？**

AIDL 必须进入实际编译的模块，生成接口还要对使用它的模块可见。仅在源码目录创建文件不能证明构建依赖已打通。

先检查 Android.bp 的源文件集合是否覆盖新路径，再核对包名、导入路径、生成产物与 services 模块依赖。若平台编译成功而外部应用编译失败，继续检查 SDK 暴露范围。

**Q41: [learning] onStart 和 onBootPhase 如何分工？**

在 onStart 完成可独立执行的初始化和约定的发布，在依赖就绪的阶段完成后续工作。发布时若功能未全量可用，需要为早到请求定义行为。

例如查询版本可立即回答，依赖用户解锁的数据则应按用户状态决定是否返回。把未就绪状态和权限拒绝区分开，便于调用方选择重试还是停止。

**Q42: [learning] 更新 API 清单后应用就能调用吗？**

API 清单记录平台承诺的签名。应用还需要对应 SDK 中的可见声明、设备上的真实实现和运行时访问权限。

分别在应用编译、获取 Manager、调用受限方法三个位置验证。若应用编译通过但旧系统缺少新接口，还需要版本或能力判断。

**Q43: [learning] 服务端只有一个实例，客户端能否共用一个 Manager？**

先检查 Manager 保存了哪些调用环境。远端只有一个 Binder 服务，并不意味着包装它的客户端对象可以跨用户或显示复用。

例如管理器在构造时绑定目标显示，副驾复用主驾的管理器就可能把请求发给错误显示。若需要进程共享，可以共享无会话状态的远端代理，把用户和显示信息留在各自的调用上下文中。服务端仍须验证访问资格。

客户端对象如何缓存见 [Context](../../04-应用框架/01-应用组件/02-Context.md)。

**Q44: [learning] 已有本地接口为何还要提供 Stub？**

本地接口可以直接使用进程内部类型，远程接口必须明确哪些数据允许跨进程、谁有权调用以及在哪个线程处理。两者可以共用内部实现。

例如同进程调度器可以接收内部状态对象，对外只返回经过筛选的快照。将权限检查放在外部入口，并明确内部方法接收的是调用者身份还是系统自身身份。

**Q45: [learning] servicemanager 如何从构建进入 main？**

Android.bp 定义可执行程序和启动脚本，init 根据脚本启动程序，动态链接器装载依赖后，程序启动代码调用 main。

在 Android 13 的 `frameworks/native/cmds/servicemanager/` 下按顺序读三个文件。

1. **Android.bp**：cc_binary 以 main.cpp 为输入，通过 servicemanager_defaults 的 shared_libs 引入 libbinder。init_rc 让 servicemanager.rc 随模块安装。
2. **servicemanager.rc**：`service servicemanager /system/bin/servicemanager` 指定 init 管理的服务名和可执行路径。init 启动服务时执行该路径，内核和动态链接器完成装载。
3. **main.cpp**：main 读取可选设备参数，默认选择 `/dev/binder`。`ProcessState::initWithDriver(driver)` 从可执行程序进入 libbinder，此时才开始建立本进程的驱动连接。

可以先查可执行文件的 DT_NEEDED 确认构建依赖，再查启动日志确认 init 是否拉起进程。进程存在仍不能证明它已登记为 Binder 上下文管理者。

## 第8节　请求接收流程

**Q46: [learning] servicemanager 如何接收请求？**

接入驱动后，servicemanager 还需登记接收对象并安排线程读取请求。

1. **确定接收对象**：main 创建 ServiceManager，将它以 manager 为名加入本地注册表，并调用 setTheContextObject 设置本地分派对象。
2. **登记管理者**：becomeContextManager 通过 ioctl 请求登记该通信域的管理节点。成功后，其他进程能通过特殊句柄 0 向它发送请求。
3. **监听设备**：setupPolling 用 BC_ENTER_LOOPER 声明当前线程参与处理请求，并取得 Binder fd。BinderCallback 将它加入 Looper。主线程在 pollAll 中等待可读事件。线程池上限设为 0 仍允许主线程自行处理请求。
4. **读取与分派**：回调调用 handlePolledCommands，IPCThreadState 通过 BINDER_WRITE_READ 读取驱动命令，根据通知中的地址访问映射区并分派事务。

设备 fd 7 用于本进程访问驱动。句柄 0 用于在 Binder 通信域内指定管理者。两种编号分别由文件系统和 Binder 驱动解释。

依据：Android 13 `frameworks/native/cmds/servicemanager/main.cpp`、`frameworks/native/libs/binder/IPCThreadState.cpp` 和 `ProcessState.cpp`。
