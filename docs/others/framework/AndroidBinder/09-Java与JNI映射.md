# 09 Java 方法怎样变成 Binder 事务？

跨进程时，AIDL 生成的 `Proxy` 把参数写进 `Parcel`，`BinderProxy` 通过 JNI 交给 Native 层。服务端的 `Stub` 根据事务码分派到具体方法。

![Java / JNI / Native 三层映射与 AIDL Stub/Proxy 桥接架构](images/09-java-jni-native-bridge.png)

## 9.1 从 asInterface 的两个返回值看起

客户端通常先取得 `IBinder`，再调用生成的 `Stub.asInterface` 得到业务接口。下面用 `IFoo` 表示任意接口，省略空值处理。

```java
IInterface local = obj.queryLocalInterface(DESCRIPTOR);
if (local instanceof IFoo) return (IFoo) local;
return new Proxy(obj);
```

- **本地接口匹配**。直接返回实现对象，后续调用在当前线程执行，没有 Parcel 往返。
- **拿到远端引用**。生成的 Proxy 持有 `IBinder`，通过 `transact` 调用远端。此时通常能看到两个代理。

## 9.2 为什么有 Proxy 和 BinderProxy 两层？

| 对象 | 知道什么 | 下一步 |
|---|---|---|
| AIDL 生成的 `IFoo.Stub.Proxy` | 方法对应哪个事务码，参数按什么顺序写 | 调用 `mRemote.transact` |
| Java `BinderProxy` | 如何进入 Native 层 | 调用 `transactNative` |
| Native `BpBinder` | 目标句柄 | 交给 `IPCThreadState` |

[JNI 入口](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L1387) 取得 Native Binder 对象和两个 Parcel，调用其 `transact`。JNI 负责把 Java 和 C++ 对象对应起来，跨进程传输发生在后面的驱动调用中。

## 9.3 Java 服务对象怎样接到 Native 请求？

**先在注册时建立关联。** [ibinderForJavaObject](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L793) 遇到 Java 本地 Binder 时，通过 [JavaBBinderHolder](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L462) 取得或创建 `JavaBBinder`。后者继承 `BBinder`，持有 Java 服务对象的全局引用。Holder 对它保留弱引用，避免双方长期互相强持有。

**再在调用时沿关联返回 Java。**

```text
IPCThreadState::executeCommand
  → BBinder::transact → JavaBBinder::onTransact
  → Binder.execTransact → execTransactInternal
  → Stub.onTransact → 服务实现
```

[JavaBBinder](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L340) 把事务交给 [Binder.execTransact](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/Binder.java#L1237)。Stub 校验接口标识，按事务码选择方法，按写入顺序读取参数。接口标识防止按错误协议解包，业务权限仍由服务端检查。

反方向从 Native 转成 Java 时，[javaObjectForIBinder](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L749) 能取回原 Java 本地对象，否则会为远端引用取得 `BinderProxy`。

## 9.4 读 AIDL 时先判断数据方向

下一篇会用到 [IServiceManager.aidl](/home/liang/Project/AAOS13/frameworks/native/libs/binder/aidl/android/os/IServiceManager.aidl#L71)。对照两个方法就能看出对象传递的方向。

| 方法 | 请求里有什么 | 回复里有什么 |
|---|---|---|
| `addService` | 名称、待注册的 Binder 和注册选项 | 同步完成状态，无业务返回值 |
| `checkService` | 要查询的名称 | 可为空的 Binder 引用 |

`void` 只说明没有业务返回值。是否需要等待远端处理，要看有没有 `oneway`。

以同步调用为例，Proxy 写入接口标识和参数，Stub 解包并执行，将异常状态与返回值写回。Proxy 先读异常状态，再按约定读取结果。

| 方向 | 请求携带 | 回复携带 |
|---|---|---|
| `in` | 输入值 | 无需回写该参数 |
| `out` | 创建输出所需的信息，视类型而定 | 填充后的值 |
| `inout` | 输入值 | 修改后的值 |

跨进程 `oneway` 不等待业务回复，不能靠返回值或输出参数取结果。需要异步结果时，可以把另一个 Binder 接口作为参数传入，让服务稍后反向调用。若 `asInterface` 返回本地对象，普通方法调用仍在当前线程执行。

---

← [08-Native基座与Parcel](08-Native基座与Parcel.md) · [系列目录](README.md) · [10-AMS注册与获取](10-AMS注册与获取.md) →
