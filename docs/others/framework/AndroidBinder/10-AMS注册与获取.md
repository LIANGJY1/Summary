# 10 客户端怎样拿到 `AMS` 的代理？

`system_server` 以 `activity` 为名注册 `AMS`。客户端按名称查询，驱动把服务引用转换为客户端可用的句柄，`asInterface` 再把远程引用包装成 `IActivityManager` 接口。

![端到端实战：AMS 注册服务（addService）与 Client 获取服务（getService）](images/10-ams-add-get-service.png)

## 10.1 先画出注册前后的状态

```text
system_server        servicemanager                 应用
AMS 本地对象    →    "activity" → AMS 的引用    →    IActivityManager 代理
```

跨进程传递的是对同一对象的不同引用。沿这条线读代码，始终区分**这笔请求发给谁**和**参数里带了谁**。

## 10.2 system_server 怎样注册 AMS？

[SystemServer](/home/liang/Project/AAOS13/frameworks/base/services/java/com/android/server/SystemServer.java#L1285) 调用 [ActivityManagerService.setSystemProcess](/home/liang/Project/AAOS13/frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java#L1855)。摘出关键参数如下。

```java
ServiceManager.addService(Context.ACTIVITY_SERVICE, this, true, ...);
```

`Context.ACTIVITY_SERVICE` 的值是 `"activity"`。`this` 是 AMS 本地对象，`true` 表示允许隔离进程查询该项。注册成功后，服务仍在 `system_server` 里执行。

1. [Java ServiceManager](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/ServiceManager.java#L129) 通过 `BinderInternal.getContextObject()` 获取服务管理器。[JNI](/home/liang/Project/AAOS13/frameworks/base/core/jni/android_util_Binder.cpp#L1141) 转到 [ProcessState](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L144)，目标是句柄 `0`。
2. [addService](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/ServiceManager.java#L210) 发出注册请求。参数里的 AMS 经 JNI 转成 `JavaBBinder`，驱动通过 [binder_translate_binder](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L2273) 建立或复用节点，给服务管理器分配引用。
3. [Native 服务管理器](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.cpp#L330) 保存 `mNameToService["activity"]`。这张表在用户态，内核只维护对象与引用的关系。

## 10.3 应用查询时，哪些步骤可能跳过？

[ActivityManager.getService](/home/liang/Project/AAOS13/frameworks/base/core/java/android/app/ActivityManager.java#L4675) 先看接口单例。首次创建时执行的核心逻辑是下面两句。

```java
final IBinder b = ServiceManager.getService(Context.ACTIVITY_SERVICE);
final IActivityManager am = IActivityManager.Stub.asInterface(b);
```

**第一层缓存**是 `IActivityManagerSingleton`。创建成功后重复调用直接取接口。**第二层缓存**是 [ServiceManager.sCache](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/ServiceManager.java#L141)，它可能已经包含进程启动时预置的 Binder。两层都未命中，才需要远程查表。

```text
ServiceManager.rawGetService("activity")
  → ServiceManagerProxy.getService
  → IServiceManager.checkService
  → Native ServiceManager::checkService
  → tryGetService(name, false)
```

注意 [ServiceManagerNative.java](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/ServiceManagerNative.java#L61) 中的转调。这个 Java 入口实际发出 `checkService`，所以[服务端](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.cpp#L238)未命中时不会由这条路径请求启动服务。

## 10.4 返回的句柄为什么可能变了？

服务管理器把自己持有的 AMS 引用写入回复。[binder_translate_handle](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L2326) 根据这个引用找到 AMS 节点，再在应用的引用表中查找或新建条目。应用得到的是自己可用的句柄，数值与服务管理器那边无须一致。

应用侧由 `BpBinder → BinderProxy → IActivityManager.Stub.Proxy` 逐层恢复调用能力。此后调用 AMS，目标就是 AMS 的句柄。

| 查询名 | 服务实现 | 客户端接口 |
|---|---|---|
| `activity` | AMS | `IActivityManager` |
| `activity_task` | [ATMS](/home/liang/Project/AAOS13/frameworks/base/services/core/java/com/android/server/wm/ActivityTaskManagerService.java#L1179) | `IActivityTaskManager` |

下一篇的普通应用启动 Activity 走第二行。两个服务同在 `system_server`，但对应不同的 Binder 对象。

---

← [09-Java与JNI映射](09-Java与JNI映射.md) · [系列目录](README.md) · [11-远程调用闭环](11-远程调用闭环.md) →
