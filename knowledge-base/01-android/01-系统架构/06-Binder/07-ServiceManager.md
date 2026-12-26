# ServiceManager 与服务发现

**Q1: [learning] servicemanager 怎样成为服务发现入口？注册 manager 就够了吗？**

Android 13 的原生 servicemanager 必须向驱动登记上下文管理节点，客户端才能通过目标句柄 0 找到它。注册字符串 manager 只会在自己的名称表中加入一项。

1. init 启动管理进程。main 创建 ServiceManager 实现，把它以 manager 为名加入注册表，并设置本地上下文对象。
2. ProcessState::becomeContextManager 请求驱动建立特殊节点。驱动检查该域是否已有管理者、调用凭证是否允许以及管理者用户标识等条件，再保存管理节点。
3. 主线程进入事件循环后，才持续读取和处理注册、查询、死亡通知。成功登记节点不意味着此时已经能及时处理任意查询。

依据：Android 13 的 frameworks/native/cmds/servicemanager/main.cpp、ProcessState::becomeContextManager，Linux 5.15 的 binder_ioctl_set_ctx_mgr。

**Q2: [learning] 还没有任何服务引用时，进程怎么拿到第一个 ServiceManager 代理？**

内核 Binder 为每个上下文保留管理节点入口，客户端可以从特殊句柄 0 开始。服务名到对象的查找发生在此后，启动时不需要先查询一个名为 servicemanager 的业务服务。

1. **建立入口**：servicemanager 将本地对象作为上下文管理者交给驱动。Android 13 的 ProcessState::becomeContextManager 先尝试 BINDER_SET_CONTEXT_MGR_EXT，兼容路径可退回 BINDER_SET_CONTEXT_MGR。
2. **取得引用**：Java ServiceManager.getIServiceManager 经 BinderInternal.getContextObject 进入原生层。ProcessState::getContextObject 请求 getStrongProxyForHandle(0)。该版本在需要新建句柄 0 的代理时先发送 PING_TRANSACTION 探测管理者。
3. **包装接口**：Java 侧用 ServiceManagerNative.asInterface 得到可发起查询的接口。之后查 activity 得到另一个引用，向它发事务时驱动按该引用寻址，不用再走句柄 0。

在不同 Binder 上下文里，0 可以指向不同管理者。把 hwbinder 域里的服务名交给普通 Binder 的管理器，名称相同也不会使两个注册表互通。

依据：Android 13 的 ServiceManager.java、android_util_Binder.cpp、ProcessState.cpp，Linux 5.15 的 binder_ioctl_set_ctx_mgr 与 binder_transaction。

**Q3: [learning] servicemanager 把线程上限设为零，谁来处理同步查询？**

主线程通过 Looper 监听 Binder 文件描述符，有工作时主动读取并分派事务。零限制驱动请求扩容，客户端仍能发来同步查询。

1. setupPolling 准备 Binder 轮询，BinderCallback 在描述符可读时调用 handlePolledCommands。若当前处理函数阻塞，后续注册和查询也会排队。
2. FATAL_IF_NOT_ONEWAY 限制本进程通过相应 libbinder 路径主动发起同步远程调用，降低主循环等待其他服务的风险。回复已有请求仍能正常发送。
3. 同一 Looper 还监听周期为 5 秒的 timerfd，触发 handleClientCallbacks 检查客户端引用变化，供按需服务判断空闲。该周期不决定查询超时或服务退出时刻。

依据：Android 13 的 frameworks/native/cmds/servicemanager/main.cpp、ServiceManager.cpp 和 IPCThreadState.cpp。

**Q4: [learning] ServiceManager、SystemServiceManager 和 LocalServices 为什么不能相互替代？**

三者分别承担按名访问 Binder、管理系统服务生命周期和进程内共享 Java 实现。选错入口会让服务已经启动却无法被预期调用者取得。

- **SystemServiceManager**：在 system_server 内创建 SystemService、调用 onStart 并分发启动阶段。完成 onStart 不表示服务已发布所有对外接口。
- **ServiceManager**：Java 框架通过它把名称和 IBinder 注册到对应管理者，其他有权进程可以按名取得引用。普通应用的 bound Service 走组件绑定路径。
- **LocalServices**：以类型为键在本进程保存对象。调用者直接执行实现，可能继承当前线程的来访身份，也可能在持锁状态下重入。

例如一个服务同时发布面向应用的受限接口和供系统内部使用的管理接口。只允许同进程访问的管理方法应留在内部接口，不能因为两个接口由同一个类实现就默认它们拥有相同调用者。

依据：Android 13 的 SystemServiceManager.startService、SystemService.java、LocalServices.java 与 ServiceManager.java。

**Q5: [learning] ActivityManagerService 注册到哪里，服务进程退出后谁清理名称？**

ActivityManagerService（AMS）把自身的 Binder 接口以 activity 为名交给 servicemanager。后者在用户态保存名称与引用的对应关系，并通过死亡通知清理匹配项。

1. system_server 在 setSystemProcess 中调用 ServiceManager.addService。驱动将本地 Binder 对象转换成接收方可用的引用。
2. ServiceManager.h 中 mNameToService 使用 std::map，键为名称，值包含 Binder 引用与注册信息。内核的句柄索引解决引用寻址，无须理解 activity 字符串。
3. 对远端对象，注册时调用 linkToDeath。binderDied 按死亡对象匹配并清理记录，若同名项已指向其他对象，旧通知不能删除新对象。客户端已持有的旧代理也不会自动指向新实例。

依据：Android 13 的 ActivityManagerService.setSystemProcess、ServiceManager.h、ServiceManager.cpp。

**Q6: [learning] 为什么普通应用不能仿照系统服务直接 addService？预装应用一定可以吗？**

Android 13 的原生 servicemanager 会检查调用者应用标识和安全策略。预装位置、能编译隐藏接口、拥有平台签名，单独任一项都不能推出注册一定成功。

1. ServiceManager::addService 先检查从 UID 取出的应用标识。达到 AID_APP 范围的调用者被拒绝。只看完整 UID 是否大于某个数会误判多用户场景。
2. 通过身份检查后，还要通过 canAdd、对象非空和服务名合法性检查。要求供应商接口声明的稳定对象还会核对设备清单。
3. 对外提供应用服务时，使用显式组件绑定并按需要限制调用方。定制 Framework 时，在服务发布处记录具体状态，对照服务标签和访问拒绝记录，区分未执行、注册被拒和注册后不可见。

依据：Android 13 的 frameworks/native/cmds/servicemanager/ServiceManager.cpp 中 addService、isValidServiceName、meetsDeclarationRequirements 及 Access.cpp。

**Q7: [learning] 应用获取系统服务和绑定业务 Service，分别拿到什么？**

Context.getSystemService 通常交付面向应用的管理类。bindService 先建立组件连接，随后从 onServiceConnected 取得服务发布的 IBinder。

- **系统服务**：应用按公开接口调用管理类。管理类可能缓存代理、做参数检查、处理异常或从本地缓存读结果。拿到管理类不能说明刚刚发生了跨进程事务。
- **绑定服务**：客户端用双方约定的 Stub.asInterface 转换 IBinder。若服务只返回暴露 getService 方法的自定义本地 Binder，直接强转只适合同进程实现。移到独立进程后拿到的是代理，不能再强转为原实现类。

判断一次调用是否越过进程边界时，把注册或绑定阶段与实际方法调用分开追踪。可对照两端进程号、生成的 asInterface 分支及本次调用的事务轨迹。

依据：Android 13 的 ContextImpl、SystemServiceRegistry、LoadedApk.ServiceDispatcher 与 BinderProxy.queryLocalInterface。

**Q8: [learning] 重复调用 getSystemService 会反复跨进程吗？缓存到底在哪一层？**

要分别查看管理类对象、按名取得的 IBinder 和业务数据。命中前两层缓存，只能说明少做了部分对象创建或查找，具体业务方法仍可能同步访问远端。

1. **管理类**：Android 13 的 CachedServiceFetcher 使用 ContextImpl 的服务缓存，StaticServiceFetcher 在获取器中保存实例。更换 Context 后对象是否相同取决于对应获取器。
2. **Binder 引用**：ServiceManager 的 sCache 保存预填充的部分服务。某些管理类另有静态接口缓存，例如 ActivityManager.getService 使用 Singleton。管理类对象相同与代理存活是两件事。
3. **业务数据**：连续调用同一个 getter，可能读本地字段、命中数据缓存，也可能每次都 transact。需要跟到这个方法的实际实现。

验证时把首次获取、再次获取、连续两次业务调用标成四个独立区间。若后两段都出现发往同一业务服务的事务，继续缓存 manager 对这两次往返没有帮助。

依据：Android 13 的 SystemServiceRegistry、ServiceManager.getService、ActivityManager.IActivityManagerSingleton。

**Q9: [learning] checkService、getService 和 waitForService 在服务尚未注册时有什么区别？**

checkService 探测当前是否可见，waitForService 适合允许阻塞且必须等服务注册的系统线程。getService 是否重试或触发启动取决于调用入口。

1. **服务端接口**：checkService 与 getService 分别传入 false 和 true 给 tryGetService。后者在允许查找且缺失时可请求 init 按接口启动服务，本次仍可返回空。
2. **Java 框架**：ServiceManager.getService 先查启动时填充的 sCache，未命中才调用 rawGetService。在 Android 13 的远程路径，ServiceManagerNative.asInterface 创建 ServiceManagerProxy，后者的 getService 实际转给 mServiceManager.checkService。不能根据 Java 方法名推断会拉起按需服务。
3. **原生包装**：ServiceManagerShim 的 getService 会限时重试 checkService。waitForService 先请求服务，未取得时注册通知并再次尝试。若服务永远无法注册，等待可能持续下去。

依据：Android 13 的 ServiceManager.java、ServiceManagerNative.java、frameworks/native/libs/binder/IServiceManager.cpp 与 cmds/servicemanager/ServiceManager.cpp。

**Q10: [learning] 按需启动的原生服务为什么第一次查不到，退出所有界面后又迟迟不退出？**

启动请求与服务完成注册之间有时间差，首次查询可能返回空。退出取决于客户端引用和服务退出策略，页面关闭本身不会释放所有引用。

1. **检查查询入口**：Android 13 的 Java ServiceManagerProxy.getService 转发为 checkService。只执行这种探测不会触发原生管理器的缺失启动分支。系统原生侧需要等待的场景可沿 waitForService 追踪。
2. **检查启动**：有权限的启动型查询未找到服务时，tryStartService 请求 init 按接口名称启动。核对 init 服务声明中的接口名、实例名、可执行程序是否启动以及注册时的拒绝日志。启动请求返回与服务完成 addService 之间存在时间差。
3. **检查退出**：服务需接入 LazyServiceRegistrar 等相应机制。关闭界面后，单例、其他客户端和同进程托管的其他服务仍可能留下引用。管理者周期性检查客户端变化，注册器还要确认能安全注销。
4. **验证竞态**：在最后一个客户端释放时立即让另一个客户端查询，检查注销失败后的恢复和服务重新取得过程。不能用固定休眠代替注册通知，也不能用单次进程仍在断定泄漏。

依据：Android 13 的 ServiceManagerNative.java、ServiceManager::tryStartService、handleClientCallbacks 和 LazyServiceRegistrar.cpp 中 onClients、tryUnregisterLocked。

**Q11: [learning] 调用 startActivity 到目标 Activity.onCreate 之间有几次 Binder 调用？**

没有固定次数，取决于进程是否已启动、实例是否复用及缓存是否命中。Android 13 的典型跨进程启动要区分应用发给系统的同步请求和系统下发给目标应用的生命周期事务。

1. **请求**：Instrumentation.execStartActivity 通过 ActivityTaskManager.getService 取得 IActivityTaskManager，调用 startActivity。它使用 activity_task 对应的服务，应用绑定 Service 则走 IActivityManager。
2. **准备目标**：若需要新建应用进程，还涉及启动与 attach。目标应用向系统提交 IApplicationThread 引用，后续系统可直接用它向应用发事务。已有可用进程时不必重做这些步骤。
3. **下发生命周期**：需要创建 Activity 时，系统可在 ClientTransaction 中放入 LaunchActivityItem，经单向 IApplicationThread.scheduleTransaction 下发。应用的 ApplicationThread 接收后转交主线程执行，最终进入 onCreate。
4. **确认边界**：发起端收到启动结果，不代表目标已执行 onCreate，更不能证明首帧可见。若目标实例复用，还可能走新 Intent 分派而不新建实例。

定位启动慢时分别量发起线程同步等待、目标进程接收与主线程执行的间隔。任务复用规则见[ATMS](../../03-系统服务/03-ATMS/README.md)。

依据：Android 13 的 Instrumentation.execStartActivity、ActivityTaskSupervisor.realStartActivityLocked、IApplicationThread.aidl、ClientTransactionHandler.scheduleTransaction、LaunchActivityItem.execute。

**Q12: [learning] 服务端 onBind 返回的 Binder 怎样到达另一个应用？为什么绑定多个客户端不一定多次 onBind？**

系统把客户端连接对象和服务发布的 IBinder 关联起来，再经连接回调把引用交给客户端。对于已经发布的同一绑定记录，系统可直接交付已有对象。

1. ContextImpl.bindServiceCommon 让 LoadedApk 为 ServiceConnection 创建分派器，以 IServiceConnection 形式交给 AMS。客户端回调本身也是一个可跨进程传递的 Binder。
2. ActiveServices 根据服务和绑定 Intent 查找记录。需要首次绑定时，目标 ApplicationThread 接收 scheduleBindService，再切到目标应用主线程执行 Service.onBind。
3. ActivityThread.handleBindService 通过 publishService 提交结果。ActiveServices.publishServiceLocked 保存 Binder 并通知连接。客户端 LoadedApk.ServiceDispatcher 按指定 Handler 或执行器分派 onServiceConnected。
4. 后续匹配同一记录的客户端可以收到同一个服务端对象。Intent.FilterComparison 比较时不以 extras 作为区分依据，不能靠 extras 中的账号为每个客户端保证新建一个 Stub。

如果每个客户端必须有独立状态，可以在共享入口上显式申请会话，返回独立 Binder，并绑定调用身份与释放条件。不要把“最后一个绑定者”保存在共享 Stub 的单个字段里。

依据：Android 13 的 ActiveServices.bindServiceLocked、publishServiceLocked、IntentBindRecord、Intent.filterEquals、ActivityThread 与 LoadedApk.ServiceDispatcher。

**Q13: [learning] Framework 新增一个系统服务，为什么 service list 能看到，getSystemService 却拿不到？**

注册表里有 Binder 名称，只说明该域发布了服务。Context.getSystemService 还依赖框架侧的名称或类型映射、获取器和管理类构造逻辑，调用身份也可能影响查找。

假设系统镜像新增示例服务 sample_counter，使用字符串和管理类两种入口检查。

1. **服务进程**：核对 SystemService.onStart 是否经 publishBinderService 发布正确名称和 Stub。只调用 publishLocalService 会进入同进程 LocalServices，外部进程无法从 servicemanager 查到。
2. **框架入口**：从 ContextImpl.getSystemService 跟进 SystemServiceRegistry，查同名 ServiceFetcher 是否注册。字符串入口成功而类入口失败，再查管理类到名称的映射。
3. **实例构造**：记录创建管理类时使用的名称、用户和异常。shell 看得见而目标进程查不到，要检查后者的查找权限和隔离状态。获取器也可能因设备不支持该功能返回空。
4. **业务验证**：在目标进程执行一个只读方法。管理类已经创建，但首次方法调用才取得代理的实现，仍可能在调用时失败。

依据：Android 13 的 SystemService.publishBinderService、publishLocalService、ContextImpl.getSystemService 和 SystemServiceRegistry。

**Q14: [learning] 服务已经注册，为什么 shell 查得到而应用查不到？**

注册、查找和业务调用分别受限。shell 查到只证明该身份当时能在所查域看到这个名称。

1. 对齐两次查询的时间、设备节点、名称和实例后缀，先排除重启、查错域或查错实例。
2. 对照 Access.cpp 的 canAdd 和 canFind，检查安全增强型 Linux（SELinux）中服务名对应的标签和拒绝日志。tryGetService 还检查隔离进程是否被允许访问。
3. 在实际调用进程分别记录获取接口和执行只读方法的结果。拿到接口后才抛 SecurityException，应核对方法权限和用户范围。仅凭返回空无法确定缺少哪项权限。

依据：Android 13 的 frameworks/native/cmds/servicemanager/Access.cpp 和 ServiceManager.cpp。

**Q15: [learning] service check、dumpsys 和真实方法调用的结果冲突时，怎样逐层排除？**

用同一台设备和相邻时间的证据区分服务名、诊断入口、调用权限和业务依赖。任意一层成功都不能替下一层作保证。

以 Android 13 普通 Binder 域的 activity 为例，在已授权的调试设备上逐步执行。

1. `adb shell service check activity` 按名称检查 shell 此时能否取得引用。若未找到，先核对时间、域和实际注册名。
2. `adb shell service list` 列出 shell 可见名称与可取得的接口描述符。用 activity 对应的 IActivityManager 确认对象类型，避免把 activity_task 当成同一个接口。
3. `adb shell dumpsys -t 5 activity activities` 让 dumpsys 为服务转储设置 5 秒等待，activities 是传给目标服务的子命令。超时只说明转储没有及时完成，不能直接判定整个进程死亡。
4. 在出现问题的应用中调用允许使用的只读接口，记录调用前后、实际身份和异常。转储被拒而业务正常时先查转储权限。转储成功但应用长时间等待时，继续跟踪具体方法的锁和下游依赖。

若目标是普通应用通过 onBind 发布的接口，用 `adb shell dumpsys activity services` 查看组件与连接记录。它无须出现在全局 service list 中。

依据：Android 13 的 frameworks/native/cmds/service/service.cpp、cmds/dumpsys/dumpsys.cpp 与 ActivityManagerService.dump。
