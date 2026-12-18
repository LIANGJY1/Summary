# 10. 端到端实战：AMS 服务注册与客户端获取全链路

> **开篇定位**：前 10 篇我们把驱动、系统调用、ServiceManager、`libbinder` 和 Java/JNI 逐个拆透。本篇用 Android 最核心的系统服务 **`ActivityManagerService`（AMS）** 做端到端实景串联：上半场看 `SystemServer` 开机如何把 AMS 注册进 `ServiceManager`（`addService`），下半场看普通 App 如何从 `ServiceManager` 查到 AMS 并构造出 `IActivityManager` 代理（`getService`），把 Java、JNI、Native、内核驱动四层彻底缝合成一条直线。

![端到端实战：AMS 注册服务（addService）与 Client 获取服务（getService）](images/10-ams-add-get-service.png)

---

## 10.1 上半场：AMS 启动并向 ServiceManager 注册（`addService`）

### 1. `SystemServer` 创建 AMS 并调用 `setSystemProcess()`

开机阶段 `SystemServer.run()` 依次启动引导服务、核心服务和其他服务（`AAOS13_study/frameworks/base/services/java/com/android/server/SystemServer.java`）：

```java
/* frameworks/base/services/java/com/android/server/SystemServer.java */
private void run() {
    try {
        t.traceBegin("StartServices");
        startBootstrapServices(t);   // 引导服务：AMS 就在这里诞生
        startCoreServices(t);
        startOtherServices(t);
    } finally {
        t.traceEnd();
    }
}
```

在 `startBootstrapServices()` 中，先通过 `SystemServiceManager.startService(ActivityManagerService.Lifecycle.class)` 反射构造出 AMS 实例，紧接着调用 `mActivityManagerService.setSystemProcess()`（`AAOS13_study/frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:2097`）：

```java
/* frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java:2097 */
public class ActivityManagerService extends IActivityManager.Stub {
    public void setSystemProcess() {
        ...
        ServiceManager.addService(Context.ACTIVITY_SERVICE, this,
                /* allowIsolated= */ true,
                DUMP_FLAG_PRIORITY_CRITICAL | DUMP_FLAG_PRIORITY_NORMAL | DUMP_FLAG_PROTO);
        ...
    }
}
```

这里再次印证面向对象的多态之美：`ActivityManagerService` 继承 `IActivityManager.Stub` → 继承 `android.os.Binder` → 实现 `android.os.IBinder`。因此 `this` 可以作为一个通用的 `IBinder` 被任意注册进 `ServiceManager`。

### 2. AMS 作为 Client，如何先拿到 `ServiceManager` 的代理？

这是一个经典的“先有鸡还是先有蛋”问题：`addService()` 要发给 ServiceManager，那 AMS 怎么找到 ServiceManager？查看本地源码 `AAOS13_study/frameworks/base/core/java/android/os/ServiceManager.java:147`：

```java
/* AAOS13_study/frameworks/base/core/java/android/os/ServiceManager.java:147 */
private static IServiceManager getIServiceManager() {
    if (sServiceManager != null) {
        return sServiceManager;
    }
    /* ★ 一切名字查询的唯一 bootstrap 起点：handle = 0 */
    sServiceManager = ServiceManagerNative
            .asInterface(Binder.allowBlocking(BinderInternal.getContextObject()));
    return sServiceManager;
}
```

逐层穿透调用链：
1. **`BinderInternal.getContextObject()`** → 经 JNI 调 `ProcessState::self()->getContextObject(nullptr)` → 调 `getStrongProxyForHandle(0)`，创建一个 **`handle = 0` 的 `BpBinder(0)`**。
2. JNI 的 **`javaObjectForIBinder()`** 将这个 `BpBinder(0)` 包装为 Java **`BinderProxy`** 对象返回。
3. **`ServiceManagerNative.asInterface()`** 将该 `BinderProxy` 包装为 **`ServiceManagerProxy`**（实现 `IServiceManager` 接口，内部持有的就是这个指向 0 号句柄的 `BinderProxy`）。

### 3. Client 端打包与发送 `addService()`

执行 `getIServiceManager().addService("activity", this, true, dumpPriority)` 后：
1. `ServiceManagerProxy.addService()` 将服务名 `"activity"`、AMS 本体 `this`、`allowIsolated`、`dumpPriority` 依次写入请求 `Parcel _data`。
2. 写入 `this` 时触发 `Parcel.writeStrongBinder(this)` → JNI `ibinderForJavaObject()` 从 `AMS.mObject`（`JavaBBinderHolder`）取出懒创建的 **`JavaBBinder`**（继承 `BBinder`）→ 调用 Native `Parcel::flattenBinder()`：
   - 因为 `localBinder()` 非空，**`flat_binder_object.hdr.type = BINDER_TYPE_BINDER`**；
   - `obj.binder` 填 `JavaBBinder` 的弱引用计数指针，`obj.cookie` 填 `JavaBBinder*` 指针；
   - 将该结构体在 `mData` 中的偏移位置记入 `mObjects` 数组！
3. 调用 `mRemote.transact(ADD_SERVICE_TRANSACTION, ...)` → `BinderProxy.transactNative()` → `BpBinder(0)::transact()` → `IPCThreadState::transact(0, ...)` 封装为 `BC_TRANSACTION` 经 `ioctl(BINDER_WRITE_READ)` 陷入内核驱动。

### 4. Binder 驱动处理 `addService()`（建 `binder_node` 与 SM 侧 `binder_ref`）

内核 `binder_ioctl_write_read()` → `binder_thread_write()` → `binder_transaction()` 按四步精准处理：
1. **0 号寻址**：见 `tr->target.handle == 0`，直接命中 `proc->context->binder_context_mgr_node`，定位到 ServiceManager 的 `binder_proc`。
2. **一次拷贝搬运载荷**：在 ServiceManager 的 `binder_alloc` 中分配目标 buffer，调用 `copy_from_user()`（经 `binder_alloc_copy_user_to_buffer`）将 `SystemServer` 的 `Parcel` 载荷拷贝至 SM 映射物理页。
3. **扫描 `offsets` 翻译 `JavaBBinder`**：
   - 读到 `BINDER_TYPE_BINDER`，在 `SystemServer` 的 `proc->nodes` 中尚未存在，于是调用 **`binder_init_node_ilocked()`** 新建代表 AMS 的 **`binder_node`**（`proc = SystemServer`，`ptr/cookie = JavaBBinder`）挂入 `SystemServer->nodes`；
   - 调用 `binder_inc_ref_for_node()` 在 **ServiceManager** 的 `refs_by_desc` / `refs_by_node` 中为该 `binder_node` 新建一个 **`binder_ref`** 并分配 SM 进程内唯一的 `desc`（例如 `desc = 12`）；
   - 将 SM 接收缓冲区里该 `flat_binder_object` 的类型**原地改写**为 `BINDER_TYPE_HANDLE`，`handle = 12`。
4. **投递并唤醒**：调用 `binder_proc_transaction()` 将事务挂入 ServiceManager 队列并唤醒正在 `epoll_wait` 休眠的 ServiceManager 主线程！

### 5. ServiceManager 完成登记

ServiceManager 被唤醒后：`BinderCallback::handleEvent()` → `handlePolledCommands()` → `ServiceManager::onTransact()` → `ServiceManager::addService()`：
- 经 `unflattenBinder()` 读出 `BINDER_TYPE_HANDLE(12)`，由 `ProcessState` 构造出 `BpBinder(12)`；
- 校验 UID（非普通 App）、SELinux `canAdd`、VINTF 声明，并调用 `linkToDeath(this)`；
- 最终存入 **`mNameToService["activity"] = Service { .binder = BpBinder(12), ... }`**，通过 `BC_REPLY` 向 `SystemServer` 回复 `Status::ok()`。

至此，AMS 注册大功告成！

---

## 10.2 下半场：App 客户端获取 AMS 服务（`getService`）

当你的 App 调用 `ActivityManager.getService()` 时，底层调用 `ServiceManager.getService(Context.ACTIVITY_SERVICE)`（`AAOS13_study/frameworks/base/core/java/android/os/ServiceManager.java:173`）：

```java
/* AAOS13_study/frameworks/base/core/java/android/os/ServiceManager.java:173 */
public static IBinder getService(String name) {
    try {
        /* 1. 先查进程内静态缓存 sCache（注意：AAOS 13 中 sCache 仅在进程启动期由 initServiceCache 灌入著名服务，运行期未命中不回填） */
        IBinder service = sCache.get(name);
        if (service != null) {
            return service;
        } else {
            /* 2. 未命中则走 rawGetService() 跨进程向 ServiceManager 查询 */
            return Binder.allowBlocking(rawGetService(name));
        }
    } catch (RemoteException e) {
        Log.e(TAG, "error in getService", e);
    }
    return null;
}
```

当 `sCache` 未命中、走跨进程查询时，整个过程清晰地分为**三个阶段**：

### 阶段 1：Client 端发送请求并进入休眠等待

1. ServiceManager 平时在内核 `binder_poll` / `epoll_wait` 中处于休眠等待状态。
2. Client 调用 `getIServiceManager().getService("activity")`（内部对应 `checkService`/`getService` 事务码），通过 `ioctl(BINDER_WRITE_READ)` 发送包含 `BC_TRANSACTION`（`target.handle = 0`，参数 `"activity"`）的写命令。
3. 驱动通过 `binder_context_mgr_node` 找到 ServiceManager，将请求拷入 SM 接收缓冲并**唤醒 SM 线程**。
4. 驱动先向 Client 写入状态命令 **`BR_NOOP`** 和 **`BR_TRANSACTION_COMPLETE`**，经 `copy_to_user()` 返回给 Client（告知“驱动已接单，SM 正在处理”）。
5. Client 在 `IPCThreadState::waitForResponse()` 中读完 `BR_TRANSACTION_COMPLETE`，因为是同步调用尚未拿到结果，于是再次发起 `ioctl(BINDER_WRITE_READ)`（此时只读不写），进入内核 `binder_thread_read()` **休眠等待回复**。

### 阶段 2：ServiceManager 查表并通过 `BC_REPLY` 返回

1. ServiceManager 主线程从 `epoll_wait()` 被唤醒，经 `talkWithDriver()` 读出 `BR_TRANSACTION`。
2. 执行 `ServiceManager::tryGetService("activity", true)`：在 `mNameToService` 命中 `"activity"`，通过隔离进程与 SELinux `canFind` 校验，置 `guaranteeClient = true`，返回内部持有的 `BpBinder(12)`。
3. `flattenBinder()` 将 `BpBinder(12)` 打包为 **`BINDER_TYPE_HANDLE`（`handle = 12`）** 写入回复 `Parcel`，调用 `sendReply()` 发送 **`BC_REPLY`** 陷入内核。
4. **驱动跨进程引用中转（最关键的一步！）**：
   - 驱动在 `binder_transaction()` 的 reply 分支中，按 `thread->transaction_stack` 精准找回正在休眠等待的 **Client 线程**。
   - 扫描 reply 里的 `BINDER_TYPE_HANDLE(12)`：先在 **ServiceManager** 的 `refs_by_desc` 查 `12` 找到 SM 的 `binder_ref`，顺着 `ref->node` 取出真正的 **AMS `binder_node`**！
   - 转而在 **Client 进程**的 `refs_by_desc` / `refs_by_node` 中为这个 AMS `binder_node` 创建一个全新的 **`binder_ref`**，分配一个属于 **Client 进程自己的 `desc`**（比如 `desc = 7`）！
   - 把 Client 接收缓冲区里的 `flat_binder_object.handle` 改写为 **`7`**。
5. 驱动向 SM 回发 `BR_TRANSACTION_COMPLETE`（SM 消费完后再次回到 `epoll_wait` 休眠），同时**唤醒等待中的 Client 线程**！

### 阶段 3：Client 收到 `BR_REPLY` 并封装业务代理

1. Client 线程从 `binder_thread_read()` 中苏醒，内核经 `copy_to_user()` 把 `BR_REPLY` 头（含映射数据指针）写回 `mIn`。
2. `IPCThreadState::waitForResponse()` 调用 **`reply->ipcSetDataReference(...)`**，将映射到 Client 用户空间的回复载荷零拷贝挂到 `_reply` 对象（关联 `freeBuffer` 释放回调）。
3. Client 调用 `_reply.readStrongBinder()`：
   - Native `unflattenBinder()` 读到 `BINDER_TYPE_HANDLE(7)` → 调用 `ProcessState::self()->getStrongProxyForHandle(7)` 得到 **`BpBinder(7)`**；
   - JNI `javaObjectForIBinder()` 将 `BpBinder(7)` 包装为 Java **`BinderProxy`** 返回。
4. 上层 `ActivityManager` 调用 **`IActivityManager.Stub.asInterface(b)`**：
   - `queryLocalInterface()` 跨进程返回 `null`；
   - 构造返回 **`new IActivityManager.Stub.Proxy(binderProxy)`**。
5. `_reply.recycle()` 时通过 `BC_FREE_BUFFER` 归还驱动接收缓冲。

---

## 10.3 本章小结与衔接

至此，一场横跨 `SystemServer`、Linux 内核驱动、`ServiceManager` 和普通 App 进程的“注册 + 寻址 + 获取”大闭环已经严丝合缝地跑完：
- 注册的本质是：**在 Server 建 `binder_node`，在 SM 建 `binder_ref` 并存入 `mNameToService`**。
- 获取的本质是：**SM 交出自己的 `handle`，驱动反查到真身 `binder_node`，再为 Client 现造一个 Client 专属的 `binder_ref` 和新 `handle`**。

拿到 `IActivityManager.Stub.Proxy` 之后，当你真正写下 `startActivity(intent)` 时，一场完整的远程方法调用又是如何在四层间来回穿梭的？下一篇（[11. 一次完整远程调用闭环：从 startActivity 到驱动事务调度](11-一次完整远程调用闭环：从startActivity到驱动事务调度.md)）将给出最终闭环！

---

[← 上一篇：09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约](09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约.md) | [返回总目录](README.md) | [下一篇：11-一次完整远程调用闭环：从startActivity到驱动事务调度 →](11-一次完整远程调用闭环：从startActivity到驱动事务调度.md)
