# 01 谁负责找服务，谁负责调用？

客户端先向 `ServiceManager` 查询服务，再通过驱动向目标服务发请求。服务名用于查询，后续事务用句柄寻址。

![Binder 四层身份与 C/S/ServiceManager/Driver 通信模型](images/01-binder-four-layers.png)

## 1.1 先把查服务和用服务分开

以跨进程访问 AMS 为例，假设客户端还没有缓存服务引用。

```text
查询    应用 → 驱动 → servicemanager     按 "activity" 查表
返回    应用 ← 驱动 ← servicemanager     得到 AMS 在本进程的引用
调用    应用 → 驱动 → system_server      由 AMS 处理具体方法
```

第一笔请求的目标是服务管理器，第二笔的目标是 AMS。客户端拿到代理后可以重复使用，因此服务管理器不必转发每次业务请求。

## 1.2 从一行方法调用往下看

| 层次 | 它知道什么 | 交给下一层什么 |
|---|---|---|
| AIDL 接口 | 方法名、参数类型和顺序 | 生成客户端 Proxy 和服务端 Stub |
| Java 与 JNI | 哪个 Java 对象代表远端 | 把 `BinderProxy.transact` 转为 Native 调用 |
| libbinder | 目标句柄、事务码、Parcel | 通过 `BINDER_WRITE_READ` 提交命令 |
| 驱动 | 句柄指向哪个节点、由谁持有 | 将事务交给目标进程中的线程 |

服务端按相反方向解包。驱动选中对象，Stub 按事务码选中方法，服务实现执行业务。可以对照 [BpBinder::transact](/home/liang/Project/AAOS13/frameworks/native/libs/binder/BpBinder.cpp#L275) 和 [Binder.execTransact](/home/liang/Project/AAOS13/frameworks/base/core/java/android/os/Binder.java#L1237) 看两端的边界。

## 1.3 服务名、句柄和事务码各在哪一步用？

- **服务名** `activity` 是服务表的键。[ActivityManager](/home/liang/Project/AAOS13/frameworks/base/core/java/android/app/ActivityManager.java#L4687) 用它查找 AMS。
- **句柄**标识本进程引用的 Binder 对象。句柄 `0` 有特殊含义，指向当前 Binder 域的上下文管理器。
- **事务码**由接口约定。目标对象确定后，服务端才用它区分方法。不同接口可以使用相同的数字。

同一个进程可以提供许多服务，所以只知道 PID 无法选中具体对象。反过来，一次回调中原来的客户端也可以成为服务端。

## 1.4 为什么要区分设备域？

[启动脚本](/home/liang/Project/AAOS13/system/core/rootdir/init.rc#L268) 为 Binder 设备创建入口。常见用途如下。

| 设备 | 典型场景 |
|---|---|
| `/dev/binder` | Framework 服务、应用，以及使用稳定 AIDL 的跨分区通信 |
| `/dev/hwbinder` | HIDL 服务 |
| `/dev/vndbinder` | 使用独立 vendor Binder 域的旧式厂商服务 |

每个设备有自己的上下文。查不到服务时，先确认双方打开的设备，再查服务名和访问权限。设备节点存在也不能证明相应的服务管理器已经启动。

## 1.5 Binder 解决了哪些额外问题？

共享内存适合传大块数据，但双方还要约定读写时机和生命周期。Binder 同时提供对象寻址、调用方身份、请求回复配对和死亡通知。大数据场景可以组合使用两者，由 Binder 传递文件描述符和控制信息。

下一步只追一个问题：客户端拿到一个整数，内核怎么据此找到另一个进程中的对象？

---

← [00-Linux与内核地基](00-Linux与内核地基.md) · [系列目录](README.md) · [02-内核结构与寻址](02-内核结构与寻址.md) →
