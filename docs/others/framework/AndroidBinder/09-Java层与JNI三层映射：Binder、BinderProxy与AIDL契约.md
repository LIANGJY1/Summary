# 09. Java 层与 JNI 三层映射：`Binder`、`BinderProxy` 与 AIDL 契约

> **开篇定位**：Android Framework 的绝大部分系统服务（AMS、WMS、PMS）与应用多进程业务都用 Java/Kotlin 编写，但它们并没有在 Java 层重造一套 Binder 驱动协议，而是通过 JNI 桥接文件 `android_util_Binder.cpp` 完整复用 Native 层 `libbinder`。本篇结合本地 **AAOS 13** 源码（`frameworks/base/core/jni/android_util_Binder.cpp`、`Binder.java`、`BinderProxy.java`），彻底打通 Java/JNI/Native 三层对象映射，并逐行解剖 `IUserManager` 与 `IActivityManager` 两份经典 AIDL 生成代码。

![Java / JNI / Native 三层映射与 AIDL Stub/Proxy 桥接架构](images/09-java-jni-native-bridge.png)

---

## 9.1 Java / JNI / Native 三层对象映射全景

为了对上层开发者保持完全透明，Google 在 Java、JNI、Native 三个层面设计了高度镜像的类映射体系：

| 维度 | Client 侧（调用方 / 代理） | Server 侧（提供方 / 实体） |
| --- | --- | --- |
| **Java 业务接口层** | AIDL `Stub.Proxy`（实现业务接口，持有 `IBinder mRemote`） | AIDL `Stub` 子类（如 `ActivityManagerService`） |
| **Java 通信载体层** | **`android.os.BinderProxy`**（实现 `IBinder`） | **`android.os.Binder`**（实现 `IBinder`） |
| **JNI 桥接层** | `android_util_Binder.cpp`（`javaObjectForIBinder` / `transactNative`） | **`JavaBBinderHolder`**（弱持有）→ **`JavaBBinder`**（继承 `BBinder`） |
| **Native 引擎层** | **`BpBinder`**（持有驱动分配的 `handle`） | **`BBinder`**（`JavaBBinder` 父类，地址作为驱动 `node->ptr/cookie`） |
| **内核驱动层** | **`binder_ref`**（挂载于 Client `refs_by_desc`） | **`binder_node`**（挂载于 Server `nodes`） |

一句话牢记对应关系：
- **服务端**：Java `Binder` 是 Native `BBinder`（经 `JavaBBinder`）的上层封装。
- **客户端**：Java `BinderProxy` 是 Native `BpBinder` 的上层封装。

---

## 9.2 JNI 核心桥接源码：`JavaBBinderHolder` 与 `JavaBBinder`

打开本地 `AAOS13_study/frameworks/base/core/jni/android_util_Binder.cpp`，最核心的精妙设计在于**为什么服务端要拆成 `JavaBBinderHolder` 和 `JavaBBinder` 两层，而不是让 Java `Binder` 直接强持一个 `JavaBBinder`？**

### 1. 防止跨语言循环引用泄漏的双层生命周期设计

```cpp
/* AAOS13_study/frameworks/base/core/jni/android_util_Binder.cpp:342, 472 */
class JavaBBinder : public BBinder {
    JavaVM* const mVM;
    jobject const mObject;  // ★ 持有指向 Java Binder 对象的 JNI GlobalRef（强引用）
public:
    JavaBBinder(JNIEnv* env, jobject object)
        : mVM(jnienv_to_javavm(env)), mObject(env->NewGlobalRef(object)) {}

protected:
    virtual ~JavaBBinder() {
        JNIEnv* env = javavm_to_jnienv(mVM);
        env->DeleteGlobalRef(mObject); // 析构时释放 GlobalRef，允许 ART GC 回收 Java Binder
    }

    /* 驱动事务进入 Java 世界的唯一桥梁 */
    status_t onTransact(uint32_t code, const Parcel& data, Parcel* reply, uint32_t flags) override {
        JNIEnv* env = javavm_to_jnienv(mVM);
        /* 回调 Java 层 android.os.Binder.execTransact(code, dataObj, replyObj, flags) */
        jboolean res = env->CallBooleanMethod(mObject, gBinderOffsets.mExecTransact,
            code, reinterpret_cast<jlong>(&data), reinterpret_cast<jlong>(reply), flags);
        ...
    }
};

class JavaBBinderHolder {
    Mutex mLock;
    wp<JavaBBinder> mBinder; // ★ 仅保留 wp 弱引用！
public:
    sp<JavaBBinder> get(JNIEnv* env, jobject obj) {
        AutoMutex _l(mLock);
        sp<JavaBBinder> b = mBinder.promote();
        if (b == NULL) {
            b = new JavaBBinder(env, obj); // 懒创建，直到首次跨进程发送或有事务时才生成
            mBinder = b;
        }
        return b;
    }
};
```

**为什么必须这样做（经典高频面试深挖）？**
- 当 Java 侧 `new Binder()` 时，底层先创建一个轻量的 `JavaBBinderHolder`，把它的指针存进 Java `Binder.mObject`（并由 `NativeAllocationRegistry` 托管释放）。此时**还没有创建 `JavaBBinder`**，也没有任何 JNI `GlobalRef`。
- 只有当这个 Java `Binder` 通过 `Parcel.writeStrongBinder()` 跨进程传出去时，`ibinderForJavaObject()` 调用 `holder->get(env, obj)` 懒创建 `JavaBBinder`（构造时给 Java 对象建 `GlobalRef`，确保只要驱动和远端客户端还引用着这个服务，ART GC 就绝不会误回收 Java 服务端对象！）。
- 一旦所有远端客户端断开引用、内核发回 `BR_RELEASE` 释放最后一个强引用，因为 `JavaBBinderHolder` 对 `JavaBBinder` 只持有 **`wp` 弱引用**，`JavaBBinder` 强引用归零立刻析构并调用 `DeleteGlobalRef(mObject)`——Java `Binder` 对象即可顺利被 ART GC 回收！**如果 `Holder` 用 `sp` 强持有 `JavaBBinder`，就会形成 `Java Binder → Holder → JavaBBinder → GlobalRef → Java Binder` 永不释放的跨语言死循环泄漏！**

### 2. 双向翻译函数：`ibinderForJavaObject` 与 `javaObjectForIBinder`

- **Java → Native（发送对象时）**：`ibinderForJavaObject(env, obj)`（`android_util_Binder.cpp:832`）
  - 若 `obj` 是 Java `Binder` 实例：取出 `mObject` 里的 `JavaBBinderHolder*`，调用 `holder->get(env, obj)` 返回 `sp<JavaBBinder>`（`BBinder` 子类）；
  - 若 `obj` 是 Java `BinderProxy` 实例：直接取出其 `mNativeData->mObject` 返回 `sp<BpBinder>`。
- **Native → Java（接收对象时）**：`javaObjectForIBinder(env, val)`（`android_util_Binder.cpp:784`）
  - 若 `val` 是本地 `JavaBBinder`（说明跨了一圈传回了本进程）：`checkSubclass(&gBinderOffsets)` 命中，直接返回 `static_cast<JavaBBinder*>(val.get())->object()`——**原封不动还回原来的 Java `Binder` 对象本身！**
  - 若 `val` 是远端 `BpBinder`：通过 `BinderProxy.getInstance(nativeData, bpBinder)` 查表复用或新建 Java **`BinderProxy`** 实例返回。

---

## 9.3 AIDL 生成代码逐行深拆（业务示例 `IUserManager` + 系统示例 `IActivityManager`）

开发者写一个 `.aidl` 文件后，构建工具 `aidl` 在编译期自动生成对应的 `.java` 接口文件，其核心就是 **`Stub`（服务端骨架）** 与 **`Stub.Proxy`（客户端代理）**。

### 1. 业务示例：`IUserManager.aidl` 生成代码剖析

```java
public static abstract class Stub extends android.os.Binder implements com.example.test.IUserManager {
    /* 1. 接口唯一标识，默认使用包名 + 接口名 */
    private static final java.lang.String DESCRIPTOR = "com.example.test.IUserManager";

    /* 2. 方法事务码：从 IBinder.FIRST_CALL_TRANSACTION (1) 起递增编号 */
    static final int TRANSACTION_getUserList = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
    static final int TRANSACTION_addUser     = (android.os.IBinder.FIRST_CALL_TRANSACTION + 1);

    public Stub() {
        /* 将自身登记为本 Binder 对应的本地接口实现，供同进程 queryLocalInterface 短路命中 */
        this.attachInterface(this, DESCRIPTOR);
    }

    /* 3. ★ 区分同进程与跨进程的分水岭 */
    public static com.example.test.IUserManager asInterface(android.os.IBinder obj) {
        if (obj == null) return null;
        android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
        if (iin != null && (iin instanceof com.example.test.IUserManager)) {
            return (com.example.test.IUserManager) iin; // 同进程：直返 Stub 本尊，零 Binder 驱动开销！
        }
        return new com.example.test.IUserManager.Stub.Proxy(obj); // 跨进程：包装为 Proxy
    }

    @Override public android.os.IBinder asBinder() { return this; }

    /* 4. ★ 服务端分发入口（运行在服务端 Binder 线程池中！） */
    @Override public boolean onTransact(int code, android.os.Parcel data,
                                        android.os.Parcel reply, int flags) throws android.os.RemoteException {
        java.lang.String descriptor = DESCRIPTOR;
        switch (code) {
            case INTERFACE_TRANSACTION: {
                reply.writeString(descriptor);
                return true;
            }
            case TRANSACTION_getUserList: {
                data.enforceInterface(descriptor); // 校验接口 token，防错调
                java.util.List<com.example.test.User> _result = this.getUserList();
                reply.writeNoException();          // 写入无异常标记（0）
                reply.writeTypedList(_result);
                return true;
            }
            case TRANSACTION_addUser: {
                data.enforceInterface(descriptor);
                com.example.test.User _arg0 = (0 != data.readInt())
                        ? com.example.test.User.CREATOR.createFromParcel(data) : null;
                this.addUser(_arg0);
                reply.writeNoException();
                return true;
            }
            default:
                return super.onTransact(code, data, reply, flags);
        }
    }

    /* 5. ★ 客户端代理类（运行在客户端调用线程中） */
    private static class Proxy implements com.example.test.IUserManager {
        private android.os.IBinder mRemote; // 底层即为 BinderProxy
        Proxy(android.os.IBinder remote) { mRemote = remote; }
        @Override public android.os.IBinder asBinder() { return mRemote; }

        @Override public java.util.List<com.example.test.User> getUserList() throws android.os.RemoteException {
            android.os.Parcel _data = android.os.Parcel.obtain();
            android.os.Parcel _reply = android.os.Parcel.obtain();
            java.util.List<com.example.test.User> _result;
            try {
                _data.writeInterfaceToken(DESCRIPTOR);
                boolean _status = mRemote.transact(Stub.TRANSACTION_getUserList, _data, _reply, 0);
                if (!_status && getDefaultImpl() != null) {
                    return getDefaultImpl().getUserList();
                }
                _reply.readException(); // 若服务端抛了支持跨进程的异常，在此客户端重新抛出！
                _result = _reply.createTypedArrayList(com.example.test.User.CREATOR);
            } finally {
                _reply.recycle();
                _data.recycle();
            }
            return _result;
        }

        @Override public void addUser(com.example.test.User user) throws android.os.RemoteException {
            android.os.Parcel _data = android.os.Parcel.obtain();
            android.os.Parcel _reply = android.os.Parcel.obtain();
            try {
                _data.writeInterfaceToken(DESCRIPTOR);
                if (user != null) {
                    _data.writeInt(1);         // 可空标记：1 表示非空
                    user.writeToParcel(_data, 0);
                } else {
                    _data.writeInt(0);         // 可空标记：0 表示 null
                }
                boolean _status = mRemote.transact(Stub.TRANSACTION_addUser, _data, _reply, 0);
                if (!_status && getDefaultImpl() != null) {
                    getDefaultImpl().addUser(user);
                    return;
                }
                _reply.readException();
            } finally {
                _reply.recycle();
                _data.recycle();
            }
        }
        public static com.example.test.IUserManager sDefaultImpl;
    }
}
```

### 2. Framework 系统服务印证：`ActivityManagerService` 与 `IActivityManager`

系统核心服务 AMS 与普通应用 AIDL 走的**完全是同一套机制**（`AAOS13_study/frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:561`）：

```java
public class ActivityManagerService extends IActivityManager.Stub { ... }
```

在 `IActivityManager.Stub.onTransact()` 中处理 `TRANSACTION_startActivity` 时，甚至能看到**匿名 Binder 参数传递**的经典一幕：
```java
case TRANSACTION_startActivity: {
    data.enforceInterface(descriptor);
    // ★ 客户端把自己进程的 IApplicationThread (匿名 Binder) 传给了 AMS，供 AMS 反向调度 App 生命周期！
    android.app.IApplicationThread _arg0 =
            android.app.IApplicationThread.Stub.asInterface(data.readStrongBinder());
    java.lang.String _arg1 = data.readString();
    ...
    int _result = this.startActivity(_arg0, _arg1, ...);
    reply.writeNoException();
    reply.writeInt(_result);
    return true;
}
```

---

## 9.4 AIDL 工程关键规则：方向修饰符、异常传播与服务端回调

1. **参数方向修饰符（`in` / `out` / `inout`）与性能代价**：
   - 基本类型、`String`、`IBinder` 与 AIDL 接口默认 `in` 且不可修改；自定义 `Parcelable` 必须显式标注方向。
   - **`in`**：客户端序列化写入 `_data`，服务端反序列化读出；服务端修改不影响客户端。
   - **`out`**：客户端不传数据，服务端创建空对象填充后经 `_reply` 回写给客户端（要求 `Parcelable` 提供 `readFromParcel()`）。
   - **`inout`**：**双向两次序列化/反序列化**，传输成本翻倍，非必要切勿滥用。
2. **`oneway` 语义与线程约束**：
   - 同步方法在客户端线程**阻塞等待 `_reply`**，耗时远程调用切勿放在 UI 主线程；服务端 `onTransact()` 运行在 **Binder 线程池**，多个客户端并发调用同一方法时，服务端必须保证共享状态的线程安全。
   - `oneway` 方法调用 `mRemote.transact(..., IBinder.FLAG_ONEWAY)`，驱动入队后即返，不传 `reply`，且服务端异常**无法**回传给客户端。
3. **服务端如何安全回调客户端（匿名 Binder）？**
   - 客户端定义一个继承 `ICallback.Stub` 的本地 `Binder` 对象，作为参数通过 AIDL 方法传给服务端；
   - 驱动自动在客户端建 `binder_node`、在服务端建 `binder_ref`，服务端拿到 `ICallback.Stub.Proxy` 即可反向调用客户端；
   - **线程归属**：服务端回调客户端时，客户端 `ICallback.Stub.onTransact()` 运行在**客户端进程的 Binder 线程池**，而不是客户端主线程——若要更新 UI 必须切回主线程 `Handler`；同时服务端应使用 `RemoteCallbackList` 管理回调，自动借 `linkToDeath` 清理已死客户端避免内存泄漏。
4. **安全身份校验（`onTransact` 权限拦截）**：
   - 在 `onTransact()` 或业务方法内可通过 `Binder.getCallingUid()` / `Binder.getCallingPid()` 获取内核注入的真实调用方身份；校验不通过时返回 `false` 或抛出 `SecurityException`（`Parcel.writeException()` 支持跨进程传播 `SecurityException`、`IllegalArgumentException`、`IllegalStateException`、`NullPointerException` 等标准异常）。

---

## 9.5 本章小结与衔接

至此，**模块三（ServiceManager + Native `libbinder` + Java/JNI/AIDL）**全部打通：Java 与 Native 通过 `JavaBBinderHolder`/`JavaBBinder` 和 `BinderProxy`/`BpBinder` 严丝合缝地拧成了一股绳，AIDL 用 `asInterface()`、`Proxy`、`Stub` 把冷冰冰的 `transact(code, data, reply)` 包装成了自然的面向对象方法调用。

现在，所有零件都已经就位！接下来进入**模块四（端到端实战链路）**——在 [10. 端到端实战：AMS 服务注册与客户端获取全链路](10-端到端实战：AMS服务注册与客户端获取全链路.md) 中，我们将以 Android 最核心的服务 `ActivityManagerService` 为主角，把前面 10 篇的全部组件串联成一场完整的开机注册与 App 获取实景大戏！

---

[← 上一篇：08-Native层基座：ProcessState、IPCThreadState与Parcel对象扁平化](08-Native层基座：ProcessState、IPCThreadState与Parcel对象扁平化.md) | [返回总目录](README.md) | [下一篇：10-端到端实战：AMS服务注册与客户端获取全链路 →](10-端到端实战：AMS服务注册与客户端获取全链路.md)
