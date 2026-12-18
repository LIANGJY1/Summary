# 01. Binder 全景架构：四层身份、角色模型与直觉建立

> **开篇定位**：初学 Binder 最大的困惑往往来自“各说各话”——有人说 Binder 是驱动，有人说它是 IPC，有人说它是 RPC，还有人说它是一个 Java 类；又或者搞不清 ServiceManager 到底返回了什么、为什么非要包一层 `Proxy` 和 `Stub`。本篇在进入内核结构体与源码前，先把 Binder 的四层身份、四类角色、三套隔离域和核心设计直觉彻底立住。

![Binder 四层身份与 C/S/ServiceManager/Driver 通信模型](images/01-binder-four-layers.png)

---

## 1.1 为什么深入学习 Binder？

从字面上看，“Binder”意为**胶水、粘合剂**——它把相互隔离的 Android 进程粘合在一起：

- **理解 Android 系统架构的钥匙**：AMS（`ActivityManagerService`）、WMS（`WindowManagerService`）、PMS（`PackageManagerService`）等所有核心系统服务都构建在 Binder 之上；`startActivity()`、`bindService()`、广播、ContentProvider 四大组件的底层通信全都离不开 Binder。
- **应对复杂工程与性能问题**：多进程应用通信、AIDL 接口设计、`TransactionTooLargeException`、Binder 线程池饥饿导致的 ANR、车机 AAOS 跨 system/vendor HAL 通信，都需要透彻理解 Binder 的底层边界。

学习 Binder 通常经历四个递进阶段：
1. **会用**：能编写 AIDL、理解 `bindService`，能添加 Java / Native 系统服务。
2. **读懂应用层与 Framework 源码**：吃透 `ServiceManager`、`BinderProxy`、`ProcessState`、`IPCThreadState`、`Parcel`。
3. **读懂内核数据结构与驱动流程**：吃透 `binder_proc` / `binder_node` / `binder_ref` 与 `open` / `mmap` / `ioctl` / `binder_transaction`。
4. **工程实战排障**：能利用内核日志、Perfetto 与源码定位各种疑难 IPC 故障。

---

## 1.2 Binder 到底是什么？——四个层次的统一视角

不同资料对 Binder 的定义之所以不同，不是因为矛盾，而是它们分别站在 Android 系统的**四个不同层次**上观察同一套系统：

```text
Java Framework
──────────────────────────────────────────
第 4 层：Binder 类（public class Binder implements IBinder）
          │  面向对象封装，供 Java/Kotlin 开发者使用
          ▼
第 3 层：Binder RPC 编程模型
          │  像调用本地对象一样调用远程服务（Proxy / Stub / AIDL）
          ▼
第 2 层：Binder IPC 通信机制
          │  完整跨进程数据传输方案（ProcessState / mmap 一次拷贝）
          ▼
第 1 层：Binder Driver（Linux 内核字符设备驱动）
          └─ 暴露 /dev/binder、/dev/vndbinder、/dev/hwbinder
```

| 层次 | 身份 | 核心代表 | 职责 |
| --- | --- | --- | --- |
| **第一层（内核层）** | **Binder Driver**（字符设备驱动） | `drivers/android/binder.c`、`/dev/binder` | 管理 `binder_proc`/`binder_node`/`binder_ref`，负责事务路由、线程唤醒与协议处理 |
| **第二层（通信层）** | **Binder IPC**（进程间通信机制） | `open`/`mmap`/`ioctl`、`libbinder` | 建立跨进程连接、通过 `mmap` 实现业务载荷一次拷贝 |
| **第三层（协议/模型层）** | **Binder RPC**（远程过程调用框架） | `handle` + `code` + `Parcel` + `Proxy`/`Stub` | 隐藏底层序列化与 `ioctl`，让 `camera.open()` 像调本地方法一样自然 |
| **第四层（Framework 层）** | **`android.os.Binder` 类** | `IBinder`、`Binder`、`BinderProxy` | Java 层服务端基类与客户端代理句柄封装 |

---

## 1.3 Binder 通信模型的四类角色与三套隔离域

### 1. 四类核心角色（C/S + 服务管家架构）

Binder 在整体上采用 **Client / Server** 架构，并引入一个全局“服务大管家” `ServiceManager`：

| 角色 | 所在空间 | 提供者 | 核心职责 |
| --- | --- | --- | --- |
| **Binder 驱动（Binder Driver）** | 内核空间 | 系统内核 | 充当“路由器”：维护进程、实体、引用映射，完成一次拷贝数据搬运、线程池唤醒与身份鉴权 |
| **ServiceManager** | 用户空间（守护进程） | Android 系统 | 充当“DNS / 通讯录”：通过 `handle = 0` 接收服务注册（`addService`）与查询（`getService`） |
| **Server（服务端）** | 用户空间 | 系统服务 / 应用 | 提供实际业务能力；具名服务向 ServiceManager 注册，随后进入消息循环等待请求 |
| **Client（客户端）** | 用户空间 | 应用 / 其他服务 | 向 ServiceManager 查询目标服务拿到 `handle`，构造代理对象并发起远程调用 |

> **具名服务 vs 匿名服务**：能够通过 `ServiceManager.addService(name, binder)` 注册、并被其他进程按名字查到的服务端称为**具名 Binder Server**（如 AMS、WMS）；不经过 ServiceManager、而是作为参数/返回值在已有 Binder 事务中直接传递的 `IBinder` 对象（如应用传给 AMS 的 `IApplicationThread`、`bindService` 回调的自定义 `Binder`、客户端传给服务端的回调监听器）称为**匿名 Binder Server**。

### 2. Android Treble 架构下的三套 Binder 域

从 Android 8.0（Project Treble）开始，内核通过 `CONFIG_ANDROID_BINDER_DEVICES=binder,hwbinder,vndbinder`（或现代 `binderfs`）创建了三套完全隔离的 Binder 通信域：

| 设备节点 | 对应服务管家 | 所属通信域 | 典型用途 |
| --- | --- | --- | --- |
| **`/dev/binder`** | `servicemanager` | Framework 域 | App 与 `system_server` 系统服务之间，以及现代 Stable AIDL HAL 通信 |
| **`/dev/vndbinder`** | `vndservicemanager` | Vendor 域 | 厂商（Vendor）进程之间的内部 IPC，与 Framework 隔离 |
| **`/dev/hwbinder`** | `hwservicemanager` | Hardware / HIDL 域 | Framework 与传统 HIDL HAL 跨分区通信（新 HAL 逐步向 Stable AIDL 演进） |

三套域在内核中拥有各自独立的 `binder_context` 与 `binder_context_mgr_node`，配合 SELinux 强制划清模块与安全边界，支撑系统框架（system）与厂商实现（vendor）独立升级。

---

## 1.4 建立直觉：Binder 实体、Binder 引用、handle、Proxy 与 Stub

在看任何 C/C++ 代码之前，先用最直观的模型把 5 个核心问题彻底打通。

### 1. 三个基础概念：Binder 实体、Binder 引用与远程服务

- **Binder 实体（`binder_node`）**：每个 Server 以及 ServiceManager 在内核中的化身。它保存在服务端进程的 `binder_proc` 中，记录了用户空间真实服务对象的地址（`ptr` / `cookie`）与所属进程指针。
- **Binder 引用（`binder_ref`）**：客户端进程在内核中持有的“指向某个 `binder_node` 的凭证”。每个 `binder_ref` 对应唯一一个 `binder_node`；而一个 `binder_node` 可以被多个进程的 `binder_ref` 同时指向。
- **远程服务（代理）**：Server 本身是“本地服务”，Client 拿到的是它的代理对象（远程服务）。Client 调用代理接口，实际请求经驱动路由到 Server 执行。

### 2. ServiceManager 返回的不是对象，而是 `handle`

很多人初学时容易误以为 `getService("camera")` 会把 `CameraService` 对象本身返回给 Client。**这是绝对不可能的**——由于进程隔离，A 进程的虚拟内存地址传给 B 进程毫无意义。

ServiceManager 通过驱动真正返回给 Client 的，只是一个**整型编号 `handle`**（例如 `handle = 8`，在内核中是 Client 进程 `refs_by_desc` 树中对应 `binder_ref` 的描述符 `desc`）。

> 唯一特例是 **`handle = 0`**：它是 Binder 驱动硬编码保留给当前域 `ServiceManager`（`binder_context_mgr_node`）的全局固定句柄。任何进程无需查询，直接对 `handle = 0` 发起事务就能找到 ServiceManager。

### 3. Client 为什么需要 `Proxy`？它如何与 Server 对应？

拿到 `handle = 8` 后，如果不做封装，Client 每次调用远端方法都得手写：
```cpp
Parcel data, reply;
data.writeInt32(...);
ioctl(fd, BINDER_WRITE_READ, &bwr);
reply.readInt32();
```

为了提供“像调用本地对象一样调用远端服务”的编程体验，Android 引入经典的**代理模式（Proxy / Stub）**：

- **Client 侧 `Proxy`（Native 称 `BpXXX`，Java 称 `Stub.Proxy` + `BinderProxy`）**：内部只保存了远端引用 `mRemote`（底层就是 `handle = 8`），不包含任何业务数据。当你写 `camera->openCamera()` 时，实际执行的是 `BpCameraService::openCamera()`——把参数写入 `Parcel`，调用 `transact()` 陷入内核。
- **Binder 驱动寻址链**：`handle = 8` → Client 的 `binder_ref` → Server 的 `binder_node` → Server 进程。
- **Server 侧 `Stub`（Native 称 `BnXXX`，Java 称 `Stub` 继承 `Binder`）**：驱动唤醒 Server 的 Binder 线程后，分发到 `Stub.onTransact(code, data, reply, flags)`，按 `code` 解包参数，最终调用真正的 `CameraService::openCamera()` 并回写结果。

```text
Client 业务代码: camera->openCamera()
        │
        ▼
Proxy (BpXXX / Stub.Proxy) ── 持有 handle=8，打包 Parcel，调用 transact()
        │
        ▼
Binder Driver (/dev/binder) ── handle=8 → binder_ref → binder_node → Server 进程
        │
        ▼
Stub (BnXXX / Stub) ────────── onTransact() 按 code 解包并分发
        │
        ▼
真正的 Server 实现: CameraService::openCamera()
```

### 4. 能不能不要 `Proxy` / `Stub`？

**理论上完全可以。** Client 完全可以直接手写 `Parcel` + `ioctl`（事实上 `/home/liang/Project/binder/` 中的纯 C 示例程序 `binder_client.c` 就是直接用 `handle` + `code` 调用 `binder_call`，没有任何 Proxy 类）。

因此请牢记一个架构本质：**`Proxy` / `Stub` 不是 Binder 驱动协议本身的强制要求，而是 Android Framework 为了隐藏 IPC 序列化与 `ioctl` 细节、提供面向对象 RPC 体验而设计的上层封装。**

---

## 1.5 Android 为什么选择 Binder，而不是 Socket 或共享内存？

结合前文机制，Android 选择 Binder 作为系统级默认 IPC 绝非偶然，而是**架构契合度、性能效率与安全性**三方综合取舍的结果：

| 对比维度 | 传统管道 / 消息队列 | Socket（Unix 域 / TCP） | 共享内存（Ashmem / Memfd） | **Binder** |
| --- | --- | --- | --- | --- |
| **数据拷贝次数** | 2 次 | 2 次 | 0 次（端到端读写仍需同步） | **1 次**（接收端 `mmap` 映射） |
| **C/S 架构与 RPC 语义** | 弱（纯字节流/消息） | 适合 C/S，但需自建协议、边界与对象模型 | 无（裸内存块，同步/锁极其复杂） | **原生 C/S + 服务发现 + 对象引用 + 面向对象 RPC** |
| **调用方身份安全性** | 弱（依赖上层自报身份，易伪造） | 需显式配 `SCM_CREDENTIALS` 等机制 | 无内置调用鉴权 | **极高**：驱动在内核自动附带不可伪造的调用方 `UID` / `PID`（`Binder.getCallingUid()` / `getCallingPid()`） |
| **最适用场景** | 简单父子/单向通知（如 `Looper` 唤醒） | 网络通信、流式高吞吐事件（如 `InputChannel` 匿名 `SOCK_SEQPACKET`） | 大图像、音频帧、模型权重等持续大数据面 | **系统服务 RPC、控制面指令、跨进程传递句柄/fd** |

> **工程补充**：Android 并非所有地方都只用 Binder。实际链路常常**分层组合**——例如输入系统用 Binder 把 `InputChannel` 的 fd 交给应用，后续高频触摸事件走 Unix 域套接字；图形/音频/大文件用 Binder 传递 `SharedMemory` 或 `DMA-BUF` 的 fd，大块数据走共享内存零拷贝。没有哪一种机制在所有负载下都是最优的。

---

## 1.6 五组最容易混淆的概念与原始疑问一次厘清

在深入内核源码前，先把最容易混淆的 5 组概念与初学者高频疑问彻底对齐：

| 容易混淆的概念对 | 精准辨析 |
| --- | --- |
| **IPC vs RPC** | IPC 解决“跨进程怎么传数据”；RPC 解决“跨进程怎么像调函数一样用远端能力”。Binder 同时具备二者。 |
| **Binder 驱动 vs `Binder` 类** | Binder 驱动是内核里的字符设备驱动代码；`android.os.Binder` 是 Java 层的服务端抽象基类（底层封装 `BBinder`）。 |
| **`handle` vs 远端对象地址** | `handle` 绝不是远端对象的内存指针，而是当前进程 `refs_by_desc` 红黑树里某个 `binder_ref` 的整型编号（`desc`）。 |
| **`Proxy`/`Stub` vs Binder 协议** | `Proxy`/`Stub` 是上层面向对象的编程便利封装，驱动协议层只认 `handle`、`code` 与 `binder_transaction_data`。 |
| **“一次拷贝” vs “全程零 `copy_from_user`”** | “一次拷贝”指的是**单次通信中业务载荷从发送方到接收方的主路径**（发→驱动拷贝 1 次，驱动→收靠页表映射 0 次）；与驱动交互的 `binder_write_read` 控制头、命令字等元数据仍需少量 `copy_from_user`/`copy_to_user`。 |

**高频原始疑问速答**：
1. **ServiceManager 和 Binder 驱动之间是跨进程通信吗？**
   不是。Linux 内核不是进程，ServiceManager 是用户空间守护进程，它通过系统调用陷入内核态执行 Binder 驱动代码，完成后返回用户态。
2. **Server 注册成功后进入的“消息循环”到底是什么？**
   在普通服务端是 `IPCThreadState::joinThreadPool()` 不断通过 `ioctl(BINDER_WRITE_READ)` 读驱动、无请求时休眠；在 ServiceManager 中则是 `Looper::pollAll(-1)` 通过 `epoll` 监听 `binder_fd`，有事件时回调 `IPCThreadState::handlePolledCommands()` 执行命令（详见 [07 篇](07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转.md)）。
3. **为什么有些文章说 ServiceManager 用链表存服务，有些说是 `map`？**
   早期 Android（Android 10 及之前的 C 语言版 `service_manager.c`）确实用单链表 `svclist` 保存服务；从 Android 11 起 ServiceManager 用 C++ + AIDL 重写（`frameworks/native/cmds/servicemanager/ServiceManager.cpp`），改用 `std::map<std::string, Service> mNameToService` 存储。本系列基于本地 AAOS 13 源码，以 C++ `ServiceMap` 为准。
4. **为什么 Client 查服务拿到的直接是业务接口类型（如 `IActivityManager`）？**
   驱动返回的本质是 `handle` → Native 层构造 `BpBinder(handle)` → JNI 包装为 Java `BinderProxy` → 最终调用 AIDL 生成的 `Stub.asInterface(binder)` 包装成实现业务接口的 `Stub.Proxy` 返回给调用方。

---

## 1.7 本章小结与衔接

现在，Binder 的宏观蓝图与表层直觉已经完全建立：四层身份各司其职，四类角色协同运转，三套通信域互不干扰，`Proxy`/`Stub` 与 `handle` 把跨进程调用伪装成了本地调用。

下一篇（[02. 内核核心数据结构与跨进程寻址机制](02-内核核心数据结构与跨进程寻址机制.md)）将直接揭开内核盖子：逐字段拆解 `binder_proc`、`binder_node`、`binder_ref` 三个核心结构体，看驱动究竟是如何把 `handle` 一步步翻译到目标 Server 进程的，以及用户态与内核态交互的三层协议数据包长什么样。

---

[← 上一篇：00-前置地基：读懂Binder必知的Linux与内核常识](00-前置地基：读懂Binder必知的Linux与内核常识.md) | [返回总目录](README.md) | [下一篇：02-内核核心数据结构与跨进程寻址机制 →](02-内核核心数据结构与跨进程寻址机制.md)
