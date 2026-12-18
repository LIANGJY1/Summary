# AIDL 与 Proxy/Stub 机制

**Q1: [learning] 普通 AIDL、Stable AIDL 与 HIDL 在接口稳定性和传输模型上有什么区别？**

AIDL 是接口描述语言，Stable AIDL 是带跨版本兼容契约的 AIDL 用法，HIDL 是 Treble 引入的上一代 HAL 接口语言与运行时。跨 system/vendor 边界时应使用 Stable AIDL，维护现有 HIDL HAL 时才沿用 HIDL。

1. **传输与进程**：普通 AIDL 与 Stable AIDL 跨进程调用时使用 `/dev/binder` 和 libbinder。AIDL 本身不强制必须拆成独立服务进程。HIDL 的服务化实现使用 `/dev/hwbinder` 和 libhwbinder。passthrough 实现可作为共享库加载进调用方进程。
2. **稳定性契约**：Stable AIDL 使用 `@VintfStability`、版本化接口和 VINTF 清单约束跨分区兼容。接口可以通过新增方法或枚举值演进，但不能任意改变既有定义。普通 AIDL 不承诺独立于系统镜像的跨版本兼容，不能拿它代替跨 system/vendor 的稳定接口。HIDL 使用 `@1.0`、`@1.1` 等版本继承规则维持兼容。
3. **语言后端**：Stable AIDL 支持 Java、NDK C++ 和 Rust 后端。HIDL 生成 C++ 与 Java 后端。
4. **平台演进**：Android 11 起支持用 AIDL 实现 HAL，并要求跨 framework/vendor 的 AIDL HAL 使用稳定契约。Android 17 语境下，新 HAL 通常优先 Stable AIDL，存量 HIDL 仍可能因厂商实现与兼容性继续存在。不能仅凭系统版本推断设备上的 HAL 已全部迁移。
5. **选型**：应用或框架内部跨进程接口可使用普通 AIDL。新写或跨 system/vendor 的 HAL 使用 Stable AIDL，并按要求声明稳定性及加入 VINTF 清单。存量 HIDL 实现按既有版本维护。

**Q2: [learning] 定义 AIDL 文件需要哪些构建配置与语法规则？**

AIDL 文件描述跨进程接口，构建时由 AIDL 工具生成对应 Java 接口。定义阶段要开启生成、声明自定义类型并标注参数方向，方法签名与常量也受 AIDL 语言约束：

1. **开启构建特性**：在模块 build.gradle 的 android.buildFeatures 中设 `aidl true`（AGP 8.0 起默认关闭，旧版本默认开启）。.aidl 文件放在 src/main/aidl 下与包名一致的目录，编译后在 build/generated 生成 Java 接口。
2. **支持类型与自定义 Parcelable**：可用原语、String、CharSequence、Parcelable、IBinder 及受工具链约束的 List/Map。自定义 Parcelable 要 import 其全限定名，并另建同名 .aidl 用 `parcelable User;` 声明（对应 Java 类实现 Parcelable）。
3. **方向标记**：方法可带零或多个参数、有返回值或 void。非原语参数须标 `in`、`out` 或 `inout`；原语、String、IBinder 和 AIDL 生成的接口默认 `in`，且不能改为其他方向。
4. **常量与事务码**：可定义 const int 或 String 常量。方法默认按声明顺序分配事务码，可用 `void addUser(in User user) = 1;` 显式固定事务码，降低接口演进时的版本错位风险。
5. **可空注解**：可空参数与返回类型用 `@nullable` 标注；原语类型不能标 nullable。
6. **注释传递**：接口内的代码注释会带入生成的 IBinder 接口，import 与 package 语句之前的注释除外。

**Q3: [learning] AIDL 生成的 Stub、Proxy 与 Binder 事务如何连接客户端和服务端？**

一次 AIDL 调用按客户端封送、Binder 传输、服务端分发和结果返回完成。生成文件用 IInterface、DESCRIPTOR 和事务码把接口契约固化下来，Stub 与 Proxy 分别承担服务端分发和客户端封送：

1. **接口与标识**：生成接口扩展 IInterface，其 asBinder() 返回跨进程通信载体——同进程返回 Binder 实例，跨进程返回 BinderProxy。DESCRIPTOR 用包名加接口名唯一标识接口。每个方法分配一个事务码 TRANSACTION_xxx = FIRST_CALL_TRANSACTION + 序号，FIRST_CALL_TRANSACTION 为 1。
2. **Stub 与 asInterface**：Stub 是继承 Binder 并实现接口的抽象类，构造时 attachInterface(this, DESCRIPTOR) 把自身标记为该接口的本地实现。asInterface(IBinder) 先 queryLocalInterface(DESCRIPTOR)：命中则直接返回 Stub 本身（同进程调用不走驱动），否则 new Proxy(obj) 返回远端代理。
3. **onTransact 分发**：运行在服务端 Binder 线程池。先 enforceInterface 校验 Parcel 中的接口描述符，再按 code 分发：从 data 读出参数、调用目标方法、向 reply 写入返回值；INTERFACE_TRANSACTION 这个特殊 code 用于回写描述符。方法返回 false 会使客户端请求失败，可据此做权限校验。
4. **Proxy 封送**：Proxy 在客户端进程持有 mRemote（BinderProxy）。每个方法 obtain 请求与回复两个 Parcel，writeInterfaceToken(DESCRIPTOR) 写接口标识并序列化参数，mRemote.transact(事务码, data, reply, 0) 提交事务，readException 检查服务端异常，finally 中 recycle 释放两个 Parcel。
5. **_Parcel 辅助**：writeTypedObject 先写 0/1 标记再写对象本身（null 写 0），readTypedObject 读到非 0 才 createFromParcel；writeTypedList 对 null 写 -1，否则先写 size 再逐元素 writeTypedObject。这套标记让可空对象与列表能在 Parcel 中无歧义还原。
6. **同步与异步**：同步方法阻塞客户端线程直到读取 reply，耗时远程方法不要在主线程发起；oneway 方法不等待业务返回值，适合无结果通知，但仍受排队、线程池和事务大小约束。服务端方法已在 Binder 线程池执行，应同步实现并对共享状态加锁；客户端须捕获 RemoteException。
7. **生成代码版本**：部分旧版生成器输出 Default 空实现作占位。生成类名和辅助方法随 AIDL 工具版本变化，应用应依赖接口契约，不要手改生成文件。

**Q4: [learning] AIDL 的 in、out、inout 参数方向怎样影响传输成本，什么时候该避免 inout？**

参数方向决定对象在哪一侧编组和回传。`inout` 要双向传输同一对象，通常比单向参数有更高的编组成本，因此只在接口语义确实需要双向修改时使用。

1. `in`：客户端把对象发送给服务端。原语类型默认是 `in`。
2. `out`：客户端提供待填充对象，服务端写入后把结果回传。它不是“可选返回值”的通用替代方案。
3. `inout`：对象先发送到服务端，服务端修改后再回传。Stable AIDL 指南建议尽量避免，因为要承担来回封送成本。
4. **替代方式**：能拆成明确返回值或单向请求/响应接口时，优先选这种方式，让调用方知道哪些字段跨进程、在哪个方向更新。

方向标记只适用于需要标记方向的非原语参数。设计时同时检查 AIDL 版本、生成后类型与对象复制成本。

**Q5: [learning] 不使用 AIDL 时，手写 Binder IPC 需要自行维护什么？**

AIDL 生成代理与分派样板代码。手写 Binder IPC 时，调用方和服务端必须独立遵守同一套事务契约。

1. **编码契约**：约定事务码、Parcel 字段顺序与类型、返回值和异常格式。
2. **演进契约**：维护接口版本、兼容规则和权限检查，避免一端升级后另一端误解数据。
3. **运行边界**：自行处理线程模型、阻塞、服务死亡和调用失败。AIDL 能减少重复编码，但不替代接口设计。
