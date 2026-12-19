# Binder 架构与 IPC 选型

**Q1: [learning] Binder 到底是什么，如何从四个层次统一理解？**

Binder 不是单一概念，而是从内核字符驱动到 Java 面向对象 API 逐层封装的同一套跨进程通信体系，站在 4 个层次看分别对应 4 种身份：

```text
第 4 层：Java Framework（android.os.Binder / IBinder / BinderProxy）
   │ 面向对象封装，供 Java/Kotlin 开发者使用
   ▼
第 3 层：Binder RPC 编程模型（handle + code + Parcel + Proxy/Stub/AIDL）
   │ 隐藏底层序列化与 ioctl，使远程调用形如本地方法调用
   ▼
第 2 层：Binder IPC 通信机制（open / mmap / ioctl + libbinder）
   │ 建立跨进程通道，通过接收端 mmap 实现业务载荷一次拷贝
   ▼
第 1 层：Binder Driver（Linux 内核字符设备驱动：drivers/android/binder.c）
   └─ 暴露 /dev/binder、/dev/vndbinder、/dev/hwbinder，负责路由与调度
```

4 层核心分工：

1. **内核层（Binder Driver）**：维护 `binder_proc`、`binder_node`、`binder_ref`，负责事务路由、线程唤醒与调用方 UID/PID 鉴权。
2. **通信层（Binder IPC）**：由 libbinder（ProcessState / IPCThreadState）封装系统调用与 `mmap` 映射，完成跨进程一次拷贝数据搬运。
3. **协议模型层（Binder RPC）**：以 `handle + code + Parcel` 为传输契约，借助 AIDL 生成的 Proxy / Stub 屏蔽序列化与内核交互细节。
4. **Framework 层（android.os.Binder 类）**：提供 Java 层服务端基类（Binder）与客户端代理句柄（BinderProxy）的统一接口（IBinder）。

**Q2: [learning] Binder 通信模型包含哪四类核心角色，具名服务与匿名服务有何区别？**

Binder 采用 **Client / Server + 全局服务管家（ServiceManager）** 架构，所有跨进程交互均经内核 **Binder Driver** 中转，核心流程按 4 步运转：

```text
1. Server ── addService(name, binder) ──▶ ServiceManager（handle = 0，经驱动转发）
2. Client ── getService(name) ──────────▶ ServiceManager ──▶ 返回目标 handle = N
3. Client ── transact(handle = N) ──────▶ Binder Driver（handle → binder_ref → binder_node）
4. Binder Driver ── onTransact(code) ───▶ Server 线程池执行真实实现并回写 reply
```

4 类核心角色职责：

1. **Binder Driver（内核空间）**：充当事务路由器，维护进程/实体/引用映射，完成一次拷贝搬运、线程池唤醒与调用方身份注入。
2. **ServiceManager（用户空间守护进程）**：充当服务注册表，固定占用 `handle = 0`，处理服务注册（`addService`）与查询（`getService`）。Android 11 起由 C++ 重写，底层以 `std::map` 存储服务表。
3. **Server（用户空间）**：提供业务能力，具名服务向 ServiceManager 注册后进入消息循环（`IPCThreadState::joinThreadPool()`）等待请求。
4. **Client（用户空间）**：向 ServiceManager 查得目标服务 `handle`，构造代理对象并发起跨进程事务。

两类服务端边界：

1. **具名 Binder Server**：通过 `ServiceManager.addService(name, binder)` 注册，供任意有权限进程按名查询（如 AMS、WMS、PMS）。
2. **匿名 Binder Server**：不经 ServiceManager，而是作为参数或返回值在已有 Binder 事务中直接传递的 IBinder 对象（如应用传给 AMS 的 `IApplicationThread`、`bindService` 返回的自定义 Binder 或回调监听器）。

**Q3: [learning] Android Treble 架构下的三套 Binder 域是什么，为何必须隔离？**

自 Android 8.0（Project Treble）起，内核通过 `CONFIG_ANDROID_BINDER_DEVICES`（或现代 `binderfs`）创建三套完全隔离的 Binder 通信域，各自拥有独立的设备节点、服务管家与内核上下文（`binder_context`）：

| 设备节点 | 对应服务管家 | 所属通信域 | 典型用途 |
| --- | --- | --- | --- |
| `/dev/binder` | servicemanager | Framework 域 | App 与 system_server 系统服务通信，及现代 Stable AIDL HAL |
| `/dev/vndbinder` | vndservicemanager | Vendor 域 | 厂商（Vendor）进程间内部 IPC，与 Framework 隔离 |
| `/dev/hwbinder` | hwservicemanager | Hardware / HIDL 域 | Framework 与传统 HIDL HAL 跨分区通信（新 HAL 逐步迁移至 Stable AIDL） |

隔离设计核心目的：

1. **内核域隔离**：三套域在驱动层维护各自独立的 `binder_context` 与 `binder_context_mgr_node`（各自拥有独立的 `handle = 0`），句柄与服务表互不可见。
2. **安全与升级解耦**：配合 SELinux 策略强制划清 system 与 vendor 分区通信边界，禁止厂商私有服务直接暴露给应用，支撑系统框架（system）与厂商实现（vendor）独立 OTA 升级。
