# ServiceManager 与服务发现

**Q1: [learning] servicemanager（ServiceManager）本身是怎么启动和承载的，它和普通服务有什么不同？**

AOSP `servicemanager` 是由 init 启动的原生进程，作为 framework Binder context 的 manager。普通服务通过 `addService` 把名字与 Binder 对象注册到它；客户端查询时经该 context 的 manager node 发起事务。

它的特殊之处在于**它是对应 Binder context 的服务寻址入口**：没有该 context manager，客户端无法按名称查询其中注册的远端服务。启动方式和所用 Binder context 由系统配置决定；AOSP 的 `servicemanager` 通过 `BINDER_SET_CONTEXT_MGR` 注册为 framework Binder 的 context manager：

```c
// drivers/android/binder.c，binder_ioctl_set_ctx_mgr 要点
/* 校验调用方；创建 binder_node 并保存到 context->binder_context_mgr_node */
```

context manager 是驱动为该 Binder context 维护的节点，并对应注册它的服务进程。Android 还可用独立 Binder context 承载其他服务域，例如 HIDL 使用的 `hwservicemanager`；查询接口和注册服务的 context 必须匹配。设备“服务查不到”时，应先确认服务注册到哪个 manager/context，再核对客户端使用的接口。

**Q2: [learning] 应用如何取得应用服务或系统服务的 Binder 接口？服务名由谁注册和查询？**

应用应通过公开组件或系统 API 获取接口。Binder 服务名的注册与查询由 ServiceManager 协调，普通应用不应直接依赖隐藏的 ServiceManager API。

1. **应用服务**：客户端调用 `bindService()`。服务的 `onBind()` 返回 `IBinder`，系统再通过 `ServiceConnection.onServiceConnected()` 交给客户端。AIDL 的 `Stub.asInterface()` 会按 Binder 是否本地选择本地实现或远端代理。
2. **系统服务**：应用通过公开管理类获取能力，例如用 `Context.getSystemService()` 获取对应 manager。Framework 内部再查询相应 Binder 服务名。具体服务是否公开由 Android API 与权限决定。
3. **服务发现**：服务进程向 ServiceManager 注册名称和 Binder 对象，客户端查询后取得 Binder 引用。ServiceManager 负责发现服务，后续业务事务由 Binder 驱动路由到目标进程。

**Q3: [learning] Binder 如何支持服务端回调客户端？回调会在哪个线程执行？**

客户端把回调接口作为 Binder 对象传给服务端。服务端保存该接口后，可以反向发起 Binder 事务，调用方向因此从原来的“客户端到服务端”变成“服务端到客户端”。

1. **远端回调**：通常由客户端 Binder 线程池中的线程执行，不保证回到主线程。需要更新 UI 时，应显式切换到主线程或指定执行器。
2. **同进程调用**：本地 Binder 可能直接调用实现，不经过驱动，也不一定切换线程。
3. **生命周期**：客户端死亡、注销竞态、并发和重入都需处理。回调接口本身不保证必达或业务顺序，必要时应设计确认与序列号。

**Q4: [learning] 怎么确认某个 Binder/AIDL 服务在设备上注册了？service call 能做什么？**

确认注册有两类入口：枚举类命令看全局注册表，service call 按接口描述直接发一次事务。常用手段如下：

1. **列服务**：`dumpsys -l` 或 `service list` 可列出当前注册的服务名，不会自动 dump 每个服务的详细内容。`service check <名>` 可检查指定名称是否注册。
2. **探活**：`service call <名> <事务码>` 手动发送一笔事务。事务码通常对应生成接口的方法编号，但编号与参数编码受接口版本影响，不应当作稳定 shell API。只有正确构造参数并选择无副作用的方法时，响应结果才适合作为探活证据。
3. **版本差异**：Android 11 及更新版本的 AIDL servicemanager 统一注册 Binder 服务，因此 AIDL HAL 也会出现在 `dumpsys -l` 中，服务名形如 `android.hardware.xxx.IXxx/default`。`lshal` 用于发现 HIDL 服务，不能用它代替 AIDL 服务列表。
