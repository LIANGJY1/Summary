# ServiceManager 与服务发现

**Q1: [learning] servicemanager 如何成为当前 Binder 域的服务发现入口？**

init 启动的原生 servicemanager 通过驱动登记为当前 Binder 上下文的管理者。客户端因此能先访问它，再查询其他具名服务。

1. **登记管理者**。ProcessState 请求驱动设置上下文管理节点。驱动检查权限和是否已有管理者，通过后将其关联到当前域的特殊句柄 0。
2. **处理查询**。servicemanager 在事件循环中处理服务注册与查询请求，维护名称到 Binder 引用的映射。
3. **区分入口**。Java 的 ServiceManager 是访问服务管理器的框架接口。普通业务服务向对应域登记名称，无须成为上下文管理者。

依据：Android 13 的 frameworks/native/cmds/servicemanager/main.cpp、ProcessState::becomeContextManager。

**Q2: [learning] 应用如何取得应用服务或系统服务的 Binder 接口？**

应用应通过公开组件或系统 API 获取接口。Binder 服务名的注册与查询由 ServiceManager 协调，普通应用不应直接依赖隐藏的 ServiceManager API。

1. **应用服务**：客户端调用 `bindService()`。服务的 `onBind()` 返回 `IBinder`，系统再通过 `ServiceConnection.onServiceConnected()` 交给客户端。AIDL 的 `Stub.asInterface()` 会按 Binder 是否本地选择本地实现或远端代理。
2. **系统服务**：应用通过公开管理类获取能力，例如用 `Context.getSystemService()` 获取对应 manager。Framework 内部再查询相应 Binder 服务名。具体服务是否公开由 Android API 与权限决定。

**Q3: [learning] 怎样确认设备上的 Binder 服务已注册且可用？**

先查对应域的注册表，再验证服务是否能响应。二者只能说明检查当时的状态。

1. **按名称查找**。普通 Binder 服务可用 `adb shell service check <名>` 查询。`adb shell service list` 列出可见服务，HIDL 服务另查 lshal。
2. **确认响应**。服务支持且有权限时，用 `adb shell dumpsys <名>` 请求状态。能注册却长期无响应时，应检查线程池和锁等待。
3. **确认业务**。用匹配版本的公开接口做无副作用查询。服务能输出诊断信息不保证底层硬件可用，也不保证业务调用者拥有权限。
