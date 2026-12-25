# Java、JNI 映射与 AIDL 契约

**Q1: [learning] Java 的 BinderProxy 和 Stub 如何经 JNI 对接原生 Binder？**

JNI（Java Native Interface）负责同一进程中 Java 对象与原生 Binder 对象的衔接。真正跨进程的是驱动路由的事务。

1. **服务端导出**。Java Stub 继承 Binder。ibinderForJavaObject 通过 JavaBBinderHolder 取得原生 JavaBBinder，后者持有 Java 对象的全局引用。
2. **客户端接收**。远端对象在本进程可表示为持有 handle 的 BpBinder，javaObjectForIBinder 为其取得 Java BinderProxy。生成的接口 Proxy 再包装这个 IBinder。
3. **发起调用**。Proxy 写入 Parcel → BinderProxy.transactNative → BpBinder::transact → IPCThreadState 提交事务。驱动按客户端的 handle 定位服务端节点。
4. **分派调用**。服务端 JavaBBinder::onTransact 经 JNI 进入 Binder.execTransact，再交给 Stub.onTransact 解码和调用实现。

依据：Android 13 的 frameworks/base/core/jni/android_util_Binder.cpp、frameworks/native/libs/binder/BpBinder.cpp。

**Q2: [learning] 普通 AIDL、Stable AIDL 与 HIDL 在接口稳定性和传输模型上有什么区别？**

AIDL（Android Interface Definition Language）描述调用契约，Stable AIDL 增加版本和兼容性管理。HIDL（HAL Interface Definition Language）主要用于存量硬件接口。

1. **普通 AIDL** 适合应用或框架内部共同演进的接口。远端调用常走普通 Binder，本地实现也可直接调用。
2. **Stable AIDL** 通过快照和兼容性检查支持独立升级。跨 system/vendor 的 AIDL HAL 还需满足 VINTF 稳定性要求，不能把所有稳定 AIDL 都等同于 HAL。
3. **HIDL** 服务化实现常走 hwbinder，直通实现则在调用方进程加载共享库。选型应核对实际设备的接口与传输方式。

依据：AOSP《Stable AIDL》《AIDL for HALs》。

**Q3: [learning] Android 应用如何配置并声明 AIDL 接口？**

应用模块需要启用 AIDL 生成，并让通信双方共享一致的接口和数据类型声明。

1. **构建**。Android Gradle Plugin 8.0 默认关闭 AIDL，在使用它的模块中将 android.buildFeatures.aidl 设为 true，源文件按包名放在 `src/main/aidl/` 下。未开启时不会自动生成所需接口。
2. **类型**。可使用基本类型、String、Binder 接口和支持的容器。手写 Java Parcelable 时需提供对应的 parcelable 声明，结构化 parcelable 则可直接由工具生成。
3. **方法**。需要方向标记的参数按数据流声明 in、out 或 inout。基本类型、String 和生成的接口等默认按输入传递。
4. **演进**。默认事务编号依赖方法声明顺序，随意重排可能让不同版本调用错位。双方应共享接口定义并验证版本兼容性。

依据：Android Developers《Android Interface Definition Language》《Android Gradle plugin 8.0 release notes》。

**Q4: [learning] AIDL 生成的 Stub、Proxy 与 Binder 事务如何连接客户端和服务端？**

Java AIDL 生成的接口用描述符标识接口，用事务码区分方法。以一次同步调用为例，先判断是否能直接调用本地实现。

1. **选择实现**。Stub.asInterface 通过 queryLocalInterface 查找匹配的本地实现。命中就直接调用，否则创建包装远端 IBinder 的 Proxy。
2. **客户端封送**。Proxy 写入接口标识和参数，以方法对应的事务码调用 transact，并等待回复。
3. **服务端分派**。Stub.onTransact 检查接口标识，按事务码读取参数、执行实现，再写回异常状态和结果。接口标识校验不能替代调用方权限检查。
4. **客户端解包**。Proxy 先读取异常状态，再恢复返回值，最终回收 Parcel。onTransact 返回 false 通常表示未处理该事务码，与业务方法返回 false 含义不同。

**Q5: [learning] AIDL 的 in、out、inout 参数方向怎样影响传输成本，什么时候该避免 inout？**

参数方向决定对象在哪一侧编组和回传。`inout` 要双向传输同一对象，通常比单向参数有更高的编组成本，因此只在接口语义确实需要双向修改时使用。

1. `in`：客户端把对象发送给服务端。原语类型默认是 `in`。
2. `out`：客户端提供待填充对象，服务端写入后把结果回传。它不是“可选返回值”的通用替代方案。
3. `inout`：对象先发送到服务端，服务端修改后再回传。Stable AIDL 指南建议尽量避免，因为要承担来回封送成本。
4. **替代方式**：能拆成明确返回值或单向请求/响应接口时，优先选这种方式，让调用方知道哪些字段跨进程、在哪个方向更新。

方向标记只适用于需要标记方向的非原语参数。设计时同时检查 AIDL 版本、生成后类型与对象复制成本。

**Q6: [learning] Binder 如何支持服务端回调客户端？**

客户端把回调接口作为 Binder 对象传给服务端。服务端保存该接口后，可以反向发起 Binder 事务，调用方向因此从原来的“客户端到服务端”变成“服务端到客户端”。

1. **远端回调**：通常由客户端 Binder 线程池中的线程执行，不保证回到主线程。需要更新 UI 时，应显式切换到主线程或指定执行器。
2. **同进程调用**：本地 Binder 可能直接调用实现，不经过驱动，也不一定切换线程。
3. **生命周期**：客户端死亡、注销竞态、并发和重入都需处理。回调接口本身不保证必达或业务顺序，必要时应设计确认与序列号。

**Q7: [learning] 不使用 AIDL 时，手写 Binder IPC 需要自行维护什么？**

AIDL 生成代理与分派样板代码。手写 Binder IPC 时，调用方和服务端必须独立遵守同一套事务契约。

1. **编码契约**：约定事务码、Parcel 字段顺序与类型、返回值和异常格式。
2. **演进契约**：维护接口版本、兼容规则和权限检查，避免一端升级后另一端误解数据。
3. **运行边界**：自行处理线程模型、阻塞、服务死亡和调用失败。AIDL 能减少重复编码，但不替代接口设计。
