# Android Binder 全链路

**先分清两次通信。** 第一次，客户端向 ServiceManager 查询服务，拿到指向目标服务的引用。第二次，客户端通过这个引用直接向目标服务发起事务。两次通信都经过 Binder 驱动。

## 从哪里开始读？

- **先看一次调用**，读 [01 角色](01-Binder全景架构.md) → [10 查服务](10-AMS注册与获取.md) → [11 发请求与收回复](11-远程调用闭环.md)。后两篇分别用 AMS 和 ATMS 演示，两者都运行在 `system_server`。
- **跟着启动源码走**，从 [07 的 main](07-ServiceManager启动.md) 进入 `ProcessState`，按运行顺序读 [04 打开设备](04-open全链路.md) → [06 配置驱动](06-ioctl全链路.md) → [05 映射接收区](05-mmap与一次拷贝.md)，再回到 07 看句柄 0 如何生效。
- **跟着 AAOS 13 构建产物走**，先读 [从 servicemanager 找到 open](学习笔记/01-从servicemanager到binder_open.md)，再读 [从 open 到系统调用](学习笔记/02-从open到binder_open.md)，接着读 [从系统调用到 binder_open](学习笔记/03-从系统调用到binder_open.md)。笔记用 x86_64，正文 04 用 ARM64。遇到模块依赖再查 [libbinder 的 Android.bp](学习笔记/androidbp.md)。

![Binder 系列路线图](images/00-series-roadmap.png)

## 分章阅读


### 一、进程与寻址

- [00 进程为什么需要内核传递数据？](00-Linux与内核地基.md)
- [01 谁负责找服务，谁负责调用？](01-Binder全景架构.md)
- [02 驱动如何用句柄找到服务？](02-内核结构与寻址.md)

### 二、驱动与系统调用

- [03 谁让 /dev/binder 可以被打开？](03-驱动初始化.md)
- [04 打开 /dev/binder 后，fd 指向什么？](04-open全链路.md)
- [05 接收方如何读到一次拷贝的数据？](05-mmap与一次拷贝.md)
- [06 同一个 fd 怎样处理不同命令？](06-ioctl全链路.md)

### 三、服务管理与语言接口

- [07 为什么客户端能用句柄 0 找到服务管理器？](07-ServiceManager启动.md)
- [08 Native 层如何组织一次事务？](08-Native基座与Parcel.md)
- [09 Java 方法怎样变成 Binder 事务？](09-Java与JNI映射.md)

### 四、服务查询与远程调用

- [10 客户端怎样拿到 AMS 的代理？](10-AMS注册与获取.md)
- [11 一次 startActivity 如何往返两个进程？](11-远程调用闭环.md)

### 五、排障与复习

- [12 Binder 调用失败或卡住，先查什么？](12-Binder线上排障.md)
- [13 如何复述一次完整的 Binder 调用？](13-图谱与面试题库.md)

## 源码基准与关联系列

- **用户态 / Framework 源码基准**：本地 **AAOS 13**（`/home/liang/Project/MyProject/AAOS13_study/`：`frameworks/native/libs/binder/`、`frameworks/native/cmds/servicemanager/`、`frameworks/base/core/java/android/os/`、`frameworks/base/core/jni/android_util_Binder.cpp`、`bionic/libc/`）。
- **内核驱动源码基准**：本地 **Linux 5.15 AAOS 13 内核**（`/home/liang/Project/AAOS13_kernel/common/`：`drivers/android/binder.c`、`drivers/android/binder_alloc.c`、`drivers/android/binder_internal.h`、`drivers/char/misc.c`、`arch/arm64/kernel/entry.S`、`arch/arm64/kernel/syscall.c`、`fs/open.c`、`fs/ioctl.c`、`mm/mmap.c`）。
- **C 语言最小实战参考**：`/home/liang/Project/binder/`（`binder.c`、`binder_client.c`、`binder_server.c`）。
- **关联系列**：
  - [Android ART 虚拟机深度剖析](../AndroidART虚拟机/README.md)（衔接 JNI 边界、线程状态与内存治理）
  - [AndroidContext 全链路系列](../AndroidContext/README.md)（衔接 `SystemServiceRegistry` 与组件启动 IPC）
  - 知识库题库沉淀：[Binder 通信](../../../../knowledge-base/01-android/01-系统架构/06-Binder/README.md)
