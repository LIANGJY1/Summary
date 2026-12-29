# Android Binder 全链路深度剖析：从 Linux 地基、系统调用到驱动源码与工程排障

> **面向 Android / AAOS 系统与应用开发者的 Binder 一体化深度教程（14 篇正文 `00`–`13`，平铺目录，由浅入深）**
> 本系列整合了 **Linux 内核前置地基、Binder 四层架构、驱动初始化与 `open`/`mmap`/`ioctl` ARM64 全链路汇编-内核剖析、`ServiceManager` 守护进程、`libbinder`/JNI/AIDL 跨层映射、AMS 注册/获取与 `startActivity` 完整 RPC 闭环、以及线上排障与面试题库**，全部对照本地 **AAOS 13**（`AAOS13_study`）与 **Linux 5.15 内核**（`AAOS13_kernel`）及 `/home/liang/Project/binder` 源码核验，并附 **14 张高清 PNG 原理图**。

![Android Binder 系列五模块演进路线图](images/00-series-roadmap.png)

---

**学习笔记（`学习笔记/`）**

- [01 从 servicemanager 到 binder_open](<学习笔记/01-从servicemanager到binder_open.md>)：从 C++ 头文件、Soong 依赖和 ELF 反汇编入手，跟踪一次打开 Binder 设备的全过程。建议搭配主线第 04 篇阅读。
- [读懂 libbinder 的 Android.bp：Soong 语法与全文件逐块拆解](<学习笔记/androidbp.md>)：以 `frameworks/native/libs/binder/Android.bp` 为例，讲透模块类型、`srcs` 冒号引用、`target` 分层覆盖、头文件与链接依赖、AIDL、`cc_defaults` 与可见性。

## 目录（`00`–`13`）

### 模块一：地基、全景与核心抽象（`00`–`02`）

0. [00. 前置地基：读懂 Binder 必知的 Linux 与内核常识](00-Linux与内核地基.md)
   - 进程隔离与虚拟地址空间（3G/1G、物理内存 vs 虚拟内存）、用户态/内核态（EL0/EL1 与 Ring0/Ring3）、系统调用与 `copy_from_user`/`copy_to_user`、传统 IPC 两次拷贝、VFS 文件接口（`open`/`read`/`write`/`ioctl`/`close`）、字符驱动 vs 块驱动、LKM（动态内核可加载模块）与 Binder Driver 身份辨析、IPC 与 RPC 语义对照。
1. [01. Binder 全景架构：四层身份、角色模型与直觉建立](01-Binder全景架构.md)
   - Binder 四层身份（Driver / IPC / RPC / Java `Binder` 类）、四类核心角色（Client / Server / ServiceManager / Driver）、Android 三套隔离 Binder 域（`/dev/binder`、`/dev/vndbinder`、`/dev/hwbinder`）、Binder 实体/引用/远程服务直觉、为什么 ServiceManager 返回的是 `handle` 而非对象、`Proxy(Bp)`/`Stub(Bn)` 为何存在及能否去掉、Android 为什么选择 Binder（C/S 架构、一次拷贝、UID/PID 安全性）、五组最易混淆概念与常见原始疑问解答。
2. [02. 内核核心数据结构与跨进程寻址机制](02-内核结构与寻址.md)
   - 内核三大核心结构完整字段源码剖析：`binder_proc`（`nodes` / `refs_by_desc` / `refs_by_node` / `threads` 四棵红黑树与 `todo`/`alloc`）、`binder_node`（实体与引用计数/优先级/异步队列）、`binder_ref`（双红黑树索引与死亡通知）；ServiceManager 寻址（`binder_context_mgr_node` 与固定 0 号句柄）；Server 寻址两阶段（服务注册建 node/ref → 服务获取查表返 desc/handle）；用户态-内核态三层通信数据格式（`binder_write_read` → `BC_`/`BR_` + `binder_transaction_data` → 业务有效载荷）。

### 模块二：驱动初始化与系统调用深潜（`03`–`06`）

3. [03. Binder 驱动初始化：从 device_initcall 到 misc_register 与 binderfs](03-驱动初始化.md)
   - 虚拟字符驱动本质与 Linux `initcall` 启动时机；`binder_init()` 全流程（`binder_alloc_shrinker_init`、事务日志、debugfs 调试节点、`CONFIG_ANDROID_BINDER_DEVICES=binder,hwbinder,vndbinder`）；`init_binder_device()` 与 `binder_fops` 完整函数映射表；`misc_register()` 动态次设备号分配源码走读；现代内核 `init_binderfs()` 动态设备文件系统演进。
4. [04. open 全链路源码剖析：从 ProcessState 到 binder_open](04-open全链路.md)
   - `ProcessState::open_driver()` 入参与后续三步；`bionic/libc/bionic/open.cpp` 预处理、`SYSCALLS.TXT` + `gensyscalls.py` 构建期生成 `.hidden __openat` 汇编 stub；AAPCS64 寄存器传参（`x0`–`x3`、`x8=56`）与 `svc #0`；ARM64 `entry.S` 硬件跃迁（`vbar_el1+0x400`、`vectors` 2KB 对齐、`kernel_ventry`/`entry_handler`/`kernel_entry` 压栈 `pt_regs`）；内核 syscall 路由（`el0t_64_sync_handler` → `el0_svc` → `do_el0_svc` → `el0_svc_common` → `invoke_syscall` + `array_index_nospec` 防 Spectre）；VFS 打开（`SYSCALL_DEFINE4(openat)` 三层宏 → `do_sys_openat2` 预留 fd 与 `getname` → `path_openat` → `do_dentry_open`）；`misc_open` 主设备号 10 二级路由劫持；`binder_open()` 建档 `binder_proc` 绑定 `filp->private_data` 与 `fd_install` 闭环。
5. [05. mmap 与一次拷贝全链路：从 VMA 建档到双重映射真相](05-mmap与一次拷贝.md)
   - `ProcessState` 发起 `mmap` 的六大参数硬核解析（`BINDER_VM_SIZE = 1MB - 2*PAGE_SIZE`、Guard Page、`PROT_READ` 防 TOCTOU、`MAP_PRIVATE | MAP_NORESERVE` 内存超分）；`bionic` lp64 `mmap` vs lp32 `__mmap2` 汇编 stub 与 `SYSCALL_DEFINE6(mmap)`；MM 子系统 `vm_area_struct`/`mm_struct` 双索引、`ksys_mmap_pgoff` → `vm_mmap_pgoff` → `do_mmap` → `unmapped_area` → `mmap_region` → `call_mmap`；`binder_mmap()` 权限收权（`FORBIDDEN_MMAP_FLAGS`、`VM_DONTCOPY | VM_MIXEDMAP`、`~VM_MAYWRITE` 封死 `mprotect`）与 `binder_vm_ops` 三回调（`binder_vm_fault` 恒返 `VM_FAULT_SIGBUS`）；`binder_alloc_mmap_handler()`、无锁 `set_vma`/`get_vma` 屏障、`binder_alloc_new_buf_locked()` best-fit 切割、`binder_update_page_range()` 按需铺页与 LRU/shrinker 延迟回收；`kmap` 临时内核映射 + `vm_insert_page` 持久用户只读映射的“一次拷贝”终极真相；`TransactionTooLargeException`、`oneway spam` 检测与跨进程传 fd 共享大数据。
6. [06. ioctl 全链路源码剖析：初始化三命令与内核分发中心](06-ioctl全链路.md)
   - `open_driver()` 三次初始化 `ioctl` 的职责边界、错误处理分级与时序；`bionic/ioctl.cpp` `va_list` 规整与 `__ioctl`（`x8=29`）→ `SYSCALL_DEFINE3(ioctl)` → `do_vfs_ioctl` → `vfs_ioctl` → `unlocked_ioctl`/`compat_ioctl` 双轨制；`binder_ioctl()` 核心分发中心与 `_IOC` 32 位命令码编码规范；`BINDER_VERSION`（`put_user` 轻量写回）、`BINDER_SET_MAX_THREADS`（默认 15 vs SM 覆写 0）、`BINDER_ENABLE_ONEWAY_SPAM_DETECTION` 三大内联实现逐行解析；常用 Binder `ioctl` 命令全景表与 `copy_from_user` 内核安全搬运机制（`access_ok` / PAN / 异常修复表）。

### 模块三：服务大管家与 Native/JNI/Java 架构（`07`–`09`）

7. [07. ServiceManager 全链路源码剖析：handle=0 守护进程的诞生与运转](07-ServiceManager启动.md)
   - ServiceManager 定位与五大职责、`init.rc` / `servicemanager.rc` 级联重启配置；`main.cpp` 14 步源码全拆解（三套驱动域、`ProcessState::initWithDriver`、单线程 `maxThreads=0`、`FATAL_IF_NOT_ONEWAY`、`Access` SELinux 初始化、自注册 `"manager"`、`setTheContextObject`、`becomeContextManager` 的 `BINDER_SET_CONTEXT_MGR_EXT` 回退链与内核 `binder_ioctl_set_ctx_mgr`、`Looper::prepare`、`BinderCallback` + `setupPolling(BC_ENTER_LOOPER)`、`ClientCallbackCallback` 5 秒 `timerfd` lazy service 强引用计数监控、`pollAll(-1)`）；`Service`/`ServiceMap`/`ServiceCallbackMap`/`ClientCallbackMap` 数据结构；`addService` 9 步校验、`getService`/`checkService`/`tryGetService`/`tryStartService(ctl.interface_start)`、`binderDied` 清理、`Access` SELinux 校验链；客户端 `defaultServiceManager()` 与 `ServiceManagerShim`。
8. [08. Native 层基座：ProcessState、IPCThreadState 与 Parcel 对象扁平化](08-Native基座与Parcel.md)
   - `ProcessState` 进程级单例全职责（驱动会话、`mHandleToObject` 句柄代理缓存、`startThreadPool`/`spawnPooledThread` 线程池孵化）；`IPCThreadState` 线程级 TLS 单例（`mIn`/`mOut`、`transact`、`talkWithDriver`、`waitForResponse`、`executeCommand`、`joinThreadPool`）；`IBinder` / `BBinder` / `BpBinder` 与 `IInterface` / `BnInterface` / `BpInterface` 模板双轨体系；`Parcel` 双区结构（数据区 + `mObjects` 偏移表）与对象扁平化（`writeStrongBinder` → `flattenBinder`、`readNullableStrongBinder` → `unflattenBinder`、`flat_binder_object` 的 `BINDER_TYPE_BINDER` ↔ `BINDER_TYPE_HANDLE` 驱动翻译机制）。
9. [09. Java 层与 JNI 三层映射：Binder、BinderProxy 与 AIDL 契约](09-Java与JNI映射.md)
   - Java / JNI / Native 三层映射全景（服务端 `Binder` ↔ `JavaBBinderHolder` ↔ `JavaBBinder`(`BBinder`)；客户端 `BinderProxy` ↔ `BpBinder`）；`android_util_Binder.cpp` 核心桥接源码（`javaObjectForIBinder`、`ibinderForJavaObject`、`JavaBBinder::onTransact` 回调 `Binder.execTransact`、弱持有防循环引用设计）；AIDL 生成代码双实例深度逐行拆解（`IUserManager` 与 `IActivityManager`：`DESCRIPTOR`、`Stub`、`Proxy`、`asInterface` 的 `queryLocalInterface` 同进程短路、`onTransact` 分发、`sDefaultImpl`、参数方向 `in`/`out`/`inout` 与 `oneway`）；具名 vs 匿名 Binder 服务与服务端回调客户端。

### 模块四：端到端实战链路（`10`–`11`）

10. [10. 端到端实战：AMS 服务注册与客户端获取全链路](10-AMS注册与获取.md)
    - `SystemServer.run()` → `startBootstrapServices()` → `SystemServiceManager.startService()` → `ActivityManagerService.setSystemProcess()` → `ServiceManager.addService()`；Client 获取 ServiceManager 入口（0 号引用 → `BinderInternal.getContextObject()` → `ServiceManagerProxy`/`BpServiceManager` → `BinderProxy`/`BpBinder`）；`addService()` 跨层全链路（`flattenBinder` 写 `BINDER_TYPE_BINDER` → `JavaBBinder` 进驱动 → `copy_from_user` → `binder_init_node_ilocked` 建 `binder_node` → 为 SM 建 `binder_ref` → `binder_proc_transaction` 唤醒 SM → 写入 `mNameToService`）；`getService()`/`checkService()` 三阶段全链路（Client 发送请求与 `BR_NOOP`/`BR_TRANSACTION_COMPLETE` → SM 查表 `BC_REPLY` → 驱动为 Client 建新 `binder_ref` 分配 `desc`/`handle` → `ipcSetDataReference` 解析出 `BinderProxy` → `asInterface()`）。
11. [11. 一次完整远程调用闭环：从 startActivity 到驱动事务调度](11-远程调用闭环.md)
    - Client / Server 11 步交互状态机；以 `activityManager.startActivity()` 为例打通四层完整调用栈（`Proxy` 组 `Parcel` → `BinderProxy.transactNative` → `BpBinder::transact` → `IPCThreadState::transact`/`talkWithDriver` → `ioctl(BINDER_WRITE_READ)` → `binder_ioctl_write_read` → `binder_thread_write` → `binder_transaction` handle 反查 `refs_by_desc` → `binder_ref` → `binder_node` → `target_proc` → 分配目标 buffer + 对象翻译 + 投递 `todo` 队列唤醒服务端线程 → `binder_thread_read` 投递 `BR_TRANSACTION` → `JavaBBinder` → `Stub.onTransact` → `AMS.startActivity()` → `BC_REPLY` 反向回传 `BR_REPLY` 唤醒 Client + `BC_FREE_BUFFER` 归还缓冲）；同步优先级继承 vs `oneway` 串行队列（`async_todo`）；死亡通知（`linkToDeath`/`BR_DEAD_BINDER`）与进程退出回收（`binder_flush`/`binder_release`）；本地最小 C Binder 程序剖析（`/home/liang/Project/binder/`）。

### 模块五：工程治理、线上排障与面试闭环（`12`–`13`）

12. [12. 工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链](12-Binder线上排障.md)
    - 五个核心容量与诊断数字精准辨析（约 1 MiB / 4 MiB / 300 KiB / 16 KiB / 1000 ms）；`TransactionTooLargeException` 与 `-ENOSPC` 排查；`oneway` 积压与 `BR_ONEWAY_SPAM_SUSPECT` 治理；Binder 线程池上限（默认 15+1 vs `system_server` 31+1）与饥饿/ANR（主线程卡 `BinderProxy.transactNative`、持锁跨进程死锁）定位；Freezer 进程冻结下的同步/异步事务行为；`RefBase Double owned` 崩溃根因；排查工具箱（`/dev/binderfs/binder_logs`、Perfetto Binder 事件、`service list/check/call`、`dumpsys binder_calls_stats`）与 AAOS 车机多域/Stable AIDL/FMQ 选型实践。
13. [13. 知识图谱与高频面试题库全集](13-图谱与面试题库.md)
    - Binder 全栈知识图谱一页速查总表（四层身份、三大内核结构、三大系统调用、核心 `ioctl`/`BC_`/`BR_` 命令字、IPC 选型矩阵）；20 道按模块分组的高频面试深挖连环问（完整覆盖全部原始阅读疑问与资深源码追问）。

---

## 源码基准与关联系列

- **用户态 / Framework 源码基准**：本地 **AAOS 13**（`/home/liang/Project/MyProject/AAOS13_study/`：`frameworks/native/libs/binder/`、`frameworks/native/cmds/servicemanager/`、`frameworks/base/core/java/android/os/`、`frameworks/base/core/jni/android_util_Binder.cpp`、`bionic/libc/`）。
- **内核驱动源码基准**：本地 **Linux 5.15 AAOS 13 内核**（`/home/liang/Project/AAOS13_kernel/common/`：`drivers/android/binder.c`、`drivers/android/binder_alloc.c`、`drivers/android/binder_internal.h`、`drivers/char/misc.c`、`arch/arm64/kernel/entry.S`、`arch/arm64/kernel/syscall.c`、`fs/open.c`、`fs/ioctl.c`、`mm/mmap.c`）。
- **C 语言最小实战参考**：`/home/liang/Project/binder/`（`binder.c`、`binder_client.c`、`binder_server.c`）。
- **关联系列**：
  - [Android ART 虚拟机深度剖析](../AndroidART虚拟机/README.md)（衔接 JNI 边界、线程状态与内存治理）
  - [AndroidContext 全链路系列](../AndroidContext/README.md)（衔接 `SystemServiceRegistry` 与组件启动 IPC）
  - 知识库题库沉淀：[Binder 通信](../../../../knowledge-base/01-android/01-系统架构/06-Binder/README.md)（15 册、475 题）
