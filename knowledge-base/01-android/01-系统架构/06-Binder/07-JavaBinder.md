# 第 33 章　JavaBinder

[上一章](06-libbinder.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](08-Parcel.md)

对照 Android 13 的 Binder.java、BinderProxy.java 与 frameworks/base/core/jni/android_util_Binder.cpp，分别追踪对象转换和事务分派。

## 第1节　虚拟机与原生入口

**Q1: [learning] 没有 Activity 能调用 Binder 吗？**

Binder 依赖进程完成运行时初始化并拿到目标引用，调用者不必是 Android 组件。平台调试程序可以通过 app_process 加载包含 DEX 的类路径，执行指定类的 main 方法。

一次性客户端查到服务、调用并读取回复后即可退出。若要发布对象或接收后续回调，还要让进程存活并有线程处理来件。app_process 的独立程序路径与 Zygote 派生应用的路径不同，不能把应用主线程的消息循环当作 Binder 线程池。

依据 `frameworks/base/cmds/app_process/app_main.cpp` 中的 AppRuntime 和 `frameworks/base/core/jni/AndroidRuntime.cpp`。

**Q2: [learning] app_process 在哪里启动线程池？**

独立程序路径中，AppRuntime::onStarted 在调用目标 Java main 前启动原生 Binder 线程池。Java 示例无需再次手动启动同一个池。

对照 app_main.cpp 中 onStarted 和 onZygoteInit。前者服务独立程序，后者参与 Zygote 子进程初始化。若 main 很快退出，线程池不能替代进程生命周期管理。

**Q3: [learning] JNI 已注册为何还要查服务？**

JNI 注册解决当前进程如何执行 Java 声明的 native 方法，服务查找解决这次请求要发给哪个远端对象。两步使用的名称和作用范围都不同。

AndroidRuntime 的 startReg 通过注册表调用 register_android_os_Binder，建立 Binder、BinderInternal、BinderProxy 等类与原生函数的对应关系。以 transactNative 为例，注册后系统知道如何发事务，但目标仍由代理持有的原生对象决定。

若报 UnsatisfiedLinkError，查类、方法签名和本地注册。若查找返回空，查服务是否发布、名称是否一致以及查找权限。

**Q4: [learning] JNI 为何缓存类、字段和方法？**

Java 调原生代码需要已注册的入口，原生代码回调 Java 或访问对象还需要类引用及相应字段、方法标识。初始化阶段集中解析这些信息。

例如从 Java 对象取得原生指针要用字段标识，分派来件要用 execTransact 的方法标识。字段名匹配但签名变化时仍会解析失败，应核对 Java 和 JNI 是否来自同一构建。

**Q5: [learning] JNIEnv 为何不能跨线程复用？**

类对象要跨越单次本地调用继续使用，局部引用的生命周期不足。JNIEnv 则与当前线程关联，不能直接在另一条 Binder 线程上复用。

查看 android_util_Binder.cpp 中类引用的初始化及 JavaBBinder::onTransact 获取线程环境的位置。跨线程保存业务对象也要有对应的引用释放策略。

## 第2节　本地对象与远程代理

**Q6: [learning] Binder 和 BinderProxy 对应哪些原生对象？**

Java Binder 对象导出时通常由 JavaBBinder 包装，Java BinderProxy 在内核 Binder 的远程路径上通常持有 BpBinder。JNI（Java Native Interface）在同一进程里衔接这两层，跨进程传递事务由驱动完成。

1. **服务端导出**：Java Stub 继承 Binder。ibinderForJavaObject 通过 JavaBBinderHolder 取得原生 JavaBBinder，后者持有 Java 对象的全局引用。
2. **客户端接收**：远端对象在本进程可表示为持有 handle 的 BpBinder，javaObjectForIBinder 为其取得 Java BinderProxy。生成的接口 Proxy 再包装这个 IBinder。
3. **发起调用**：Proxy 写入 Parcel → BinderProxy.transactNative → BpBinder::transact → IPCThreadState 提交事务。驱动按客户端的 handle 定位服务端节点。
4. **分派调用**：接收线程先用 target.ptr 对应的弱引用控制块尝试取得强引用，再通过 cookie 找到本进程的 BBinder。JavaBBinder::onTransact 经 JNI 进入 Binder.execTransact，由 Stub.onTransact 解码并调用实现。

下图左侧从上往下跟踪客户端请求，右侧从下往上跟踪服务端分派。图中的 Holder 管理包装对象，实际收到事务并调用 Java 实现的是 JavaBBinder。

![客户端 Proxy 经 BinderProxy 和 BpBinder 发起请求，服务端 JavaBBinder 回到 Stub](assets/09-java-jni-native-bridge.png)

图源：[AndroidBinder 第九章](../../../../docs/others/framework/AndroidBinder/09-Java与JNI映射.md)。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp、frameworks/native/libs/binder/BpBinder.cpp。

**Q7: [learning] Java Binder 为何先创建 Holder？**

Holder 给 Java 对象提供稳定的原生关联位置。真正需要把该对象交给原生层时，才按需取得或创建 JavaBBinder。

对比 Binder 构造函数、getNativeBBinderHolder 和 ibinderForJavaObject。仅执行 new Stub 还不能证明驱动中已经出现服务节点，更不能证明它已注册。

**Q8: [learning] Holder 如何避免循环引用？**

JavaBBinderHolder 只用弱引用保存 JavaBBinder。因为 JavaBBinder 已经通过全局引用持有 Java Binder，若 Holder 再强持有 JavaBBinder，即使外部不再使用它们，这个引用环也可能让对象无法释放。

1. 导出时 Holder 在锁内尝试把弱引用提升为强引用。成功就复用原包装对象，失败才根据 Java 对象重新创建。
2. 原生侧仍有强引用时，JavaBBinder 能把请求派发给有效的 Java 实现。最后的强引用释放后，包装对象析构并删除全局引用。
3. Java 业务代码若仍持有 Stub，下一次导出可以重新创建包装对象。弱引用解决这一处持有环，不能自动释放业务注册表保存的监听器。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp。

**Q9: [learning] 原生层如何持有 Java Stub？**

JNI 为本地 Java Binder 获取或创建 JavaBBinder，后者持有 Java 实现的全局引用。跨进程交给服务管理器的是 Binder 引用，业务代码留在发布进程。

![Java 服务端的 Stub、JNI 桥接对象与远端代理之间的调用关系](assets/ahao/19-01.png)

*阿豪《学穿 Binder》019 图 1。Java 服务端的 Stub、JNI 桥接对象与远端代理之间的调用关系。*

1. 服务通过 addService 提交服务名和 Stub，写入 Parcel 时会走 ibinderForJavaObject。
2. 对本地 Binder，JavaBBinderHolder 负责取得桥接对象。若传入已有的 BinderProxy，则取出其原生引用继续传递。
3. 请求回到发布进程后，JavaBBinder::onTransact 调回 Java 的 execTransact，最终交给 Stub 分派。

依据 `frameworks/base/core/jni/android_util_Binder.cpp`。

**Q10: [learning] 谁把 Java 方法映射为事务码？**

BinderProxy 封装远端对象的通信能力，具体方法由业务接口的 Proxy 编码。客户端调用 Stub.asInterface 时选择接口实现，调用 hello 时才写入该方法的事务码。

![BinderProxy 通过 mNativeData 找到原生结构，再经 mObject 持有远端对象](assets/ahao/19-02.png)

*阿豪《学穿 Binder》019 图 2。BinderProxy 通过 mNativeData 找到原生结构，再经 mObject 持有远端对象。*

getService 返回的 IBinder 可能来自缓存，也可能来自远端查找。图中 mNativeData 是当前进程的本地地址，跨进程调用由 BpBinder 使用本进程的句柄发起。即使查找成功，接口描述符或事务码不一致仍会在后续调用中暴露。

**Q11: [learning] BinderProxy 为何需要两个原生指针？**

前者关联 Java 包装所持的原生数据，后者用于按原生 Binder 对象身份查找已有包装。两个值的用途和生命周期不同。

Android 13 的 sProxyMap 使用弱引用，已有包装仍存活时可以复用。若旧 Java 包装已被回收，重新创建包装不表示远端服务已重启。

## 第3节　服务查询与分派

**Q12: [learning] Java 如何取得首个远程对象？**

JNI 经 ProcessState 的上下文对象入口取到句柄 0 的原生代理，再经 javaObjectForIBinder 转回 Java 可用的 IBinder。

继续沿 ServiceManager.getIServiceManager 看 ServiceManagerNative.asInterface。第一步获得通用通信对象，第二步才建立可以执行 addService、getService 的目录接口。

**Q13: [learning] allowBlocking 能把同步变异步吗？**

不会。它调整特定远程代理的阻塞调用警告行为，事务是否单向仍由 flags 和接口定义决定。

ServiceManager 初始化时允许对目录代理阻塞，并不为耗时设置上限。验证时看 transact 的标志、是否需要 reply 和线程栈，不能用没有警告推断没有等待。

**Q14: [learning] getService 会缓存每次查询结果吗？**

Android 13 的常用服务缓存由初始化路径填入。getService 未命中时走 rawGetService，正常返回并不意味着把每个新名称写进该缓存。

对照 initServiceCache、getService 和 rawGetService。即使连续两次返回同一 BinderProxy，也可能发生了两次目录查询，因为代理复用还有独立的机制。

**Q15: [learning] transactNative 如何把参数交给 BpBinder？**

JNI 取得代理持有的原生 IBinder，再从 Java Parcel 取出对应原生 Parcel，传递方法码、数据、回复和标志。

在 android_util_Binder.cpp 里沿 android_os_BinderProxy_transact 查看原生返回状态怎样转换。出现未知事务与出现传输错误时，Java 层观察到的现象可能分别是 false 和异常。

**Q16: [learning] 驱动如何触发 Stub.onTransact？**

驱动向接收线程交付事务。原生线程分派到 JavaBBinder 后，经 JNI 调用 Java Binder 的 execTransact，再进入 Stub.onTransact。

若只命中 JavaBBinder 断点，继续检查事务码、Java 侧入口及接口校验。若只命中业务实现而没有跨层调用栈，先确认调用是否在同一进程内完成。

## 第4节　组件调用与线程身份

**Q17: [learning] 启动 Activity 经过哪些 Binder 调用？**

启动方先同步请求系统的 ActivityTaskManagerService，系统再通过目标进程的 IApplicationThread 下发生命周期事务。是否需要新建进程、获取服务和创建 Activity 实例，决定了实际的 Binder 往返次数。

1. **请求**：Instrumentation.execStartActivity 通过 ActivityTaskManager.getService 取得 IActivityTaskManager，调用 startActivity。它使用 activity_task 对应的服务，应用绑定 Service 则走 IActivityManager。
2. **准备目标**：若需要新建应用进程，还涉及启动与 attach。目标应用向系统提交 IApplicationThread 引用，后续系统可直接用它向应用发事务。已有可用进程时不必重做这些步骤。
3. **下发生命周期**：需要创建 Activity 时，系统可在 ClientTransaction 中放入 LaunchActivityItem，经单向 IApplicationThread.scheduleTransaction 下发。应用的 ApplicationThread 接收后转交主线程执行，最终进入 onCreate。
4. **确认边界**：发起端收到启动结果，不代表目标已执行 onCreate，更不能证明首帧可见。若目标实例复用，还可能走新 Intent 分派而不新建实例。

定位启动慢时分别量发起线程同步等待、目标进程接收与主线程执行的间隔。任务复用规则见[ATMS](../../03-系统服务/03-ATMS/README.md)。

依据：Android 13 的 Instrumentation.execStartActivity、ActivityTaskSupervisor.realStartActivityLocked、IApplicationThread.aidl、ClientTransactionHandler.scheduleTransaction、LaunchActivityItem.execute。

应用线程收到 ClientTransaction 后可再把生命周期工作交给主线程，不能用生命周期回调的线程反推最初接收事务的线程。

**Q18: [learning] bindService 如何交付 IBinder？**

系统记录客户端的连接，把服务端 onBind 返回的 IBinder 通过连接回调交给客户端。后续调用可以直接发往服务进程，无须系统逐次转发。同一绑定记录也可以复用已发布的引用。

1. ContextImpl.bindServiceCommon 让 LoadedApk 为 ServiceConnection 创建分派器，以 IServiceConnection 形式交给 AMS。客户端回调本身也是一个可跨进程传递的 Binder。
2. ActiveServices 根据服务和绑定 Intent 查找记录。需要首次绑定时，目标 ApplicationThread 接收 scheduleBindService，再切到目标应用主线程执行 Service.onBind。
3. ActivityThread.handleBindService 通过 publishService 提交结果。ActiveServices.publishServiceLocked 保存 Binder 并通知连接。客户端 LoadedApk.ServiceDispatcher 按指定 Handler 或执行器分派 onServiceConnected。
4. 后续匹配同一记录的客户端可以收到同一个服务端对象。Intent.FilterComparison 比较时不以 extras 作为区分依据，不能靠 extras 中的账号为每个客户端保证新建一个 Stub。

如果每个客户端必须有独立状态，可以在共享入口上显式申请会话，返回独立 Binder，并绑定调用身份与释放条件。不要把“最后一个绑定者”保存在共享 Stub 的单个字段里。

依据：Android 13 的 ActiveServices.bindServiceLocked、publishServiceLocked、IntentBindRecord、Intent.filterEquals、ActivityThread 与 LoadedApk.ServiceDispatcher。

**Q19: [learning] attachInterface 为什么要传描述符？**

本地 Binder 保存接口实现及其描述符。queryLocalInterface 根据描述符决定是否返回已挂接的本地实现。

比较同一对象传入正确和错误描述符的查询结果。未命中会影响接口转换路径，不能仅据此证明目标位于其他进程。描述符也不能代替权限校验。

**Q20: [learning] getCallingUidOrThrow 何时抛异常？**

Android 13 在当前线程没有直接处理入站 Binder 事务时抛出 IllegalStateException。它能暴露误在普通工作线程上读取请求身份的问题。

如果入口把任务交给线程池，先在入口确认身份，传递任务实际需要的上下文。纯本地调用未必有入站事务，需要单独定义可信入口。

把鉴权从 Binder 入口移到普通工作线程会丢失当前事务上下文。应在入口完成身份校验，向异步任务传递已验证的操作范围。

## 第5节　生命周期与异步任务

**Q21: [learning] Java Binder 如何处理系统保留事务？**

生成的 Stub 负责业务方法和部分接口协商，其余通用请求可交给 Binder.onTransact。基类处理的请求包括诊断转储和 shell 命令。

手写分派时对未知事务转交父类。若业务功能正常但 dumpsys 没有输出，检查默认分支、转储权限和输出描述符，再判断请求是否到达。

**Q22: [learning] BinderProxy 何时释放原生资源？**

Java 包装的可达性和原生强引用分别影响清理时机。包装被回收后，已登记的原生清理逻辑释放相关资源，其他原生持有者仍可能保留目标。

在 BinderProxy.java 对照 getInstance 与 NativeAllocationRegistry。业务上仍应及时解除订阅，不能依赖下一次垃圾回收完成注销。

**Q23: [learning] Java 异步任务能保留 Binder 调用上下文吗？**

线程切换不会自动携带当前 Binder 事务栈。新线程接收的是应用显式传递的数据，原线程上的调用身份和回复关系不会跟着迁移。

例如接收端把车控请求投给 Handler 后立即返回，应明确返回仅表示受理。需要传回执行结果时，另行使用回调或查询，不能延迟操作原来的 reply。
