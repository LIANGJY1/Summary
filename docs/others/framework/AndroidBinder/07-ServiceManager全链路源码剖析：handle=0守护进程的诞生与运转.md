# 07. `ServiceManager` 全链路源码剖析：`handle = 0` 守护进程的诞生与运转

> **开篇定位**：`ServiceManager` 是 Android Binder IPC 生态里最先苏醒的“总管家”——它是用户空间的常驻守护进程，本身也是一个 Binder 服务（实现 `IServiceManager` AIDL 接口），同时独占驱动层唯一的 `Context Manager`（`handle = 0`）。本篇对照本地 **AAOS 13**（`frameworks/native/cmds/servicemanager/`）与 **Linux 5.15 内核**源码，逐一拆解 `init` 拉起、`main()` 14 步初始化、`becomeContextManager()` 内核登基、核心数据结构与函数、`Access` SELinux 权限体系、`Looper` 双事件源以及客户端 `defaultServiceManager()` 接入链。

![ServiceManager 启动全链路与 Looper 双事件源运转机制](images/07-servicemanager-boot-loop.png)

---

## 7.1 ServiceManager 的定位、源码结构与五大核心职责

**核心定位**：守护进程（Daemon），由 `init` 进程（PID 1）直接拉起，早于 `Zygote` 与 `SystemServer` 启动，为全系统所有**具名 Binder 服务**提供统一注册与发现中心。

**五大核心职责**：
1. **服务注册**：响应各系统服务的 `addService()`，将服务存入 `mNameToService` 全局映射表。
2. **服务查询**：响应客户端的 `getService()` / `checkService()`，通过驱动向调用方返回服务代理（`BpBinder` / `BinderProxy`）。
3. **服务生命周期管理**：对远端服务注册死亡通知（`linkToDeath`），服务进程崩溃退出时在 `binderDied()` 自动摘除失效条目与回调。
4. **客户端引用计数回调（Lazy Service）**：通过 `registerClientCallback()` + 5 秒定时器轮询内核节点强引用计数，驱动按需启停的懒加载服务。
5. **安全权限控制**：依托 `Access` 类结合调用方 UID/PID 与 SELinux `service_contexts` 策略校验服务注册、查询与列举权限。

**源码目录**（`AAOS13_study/frameworks/native/cmds/servicemanager/`）：
```text
frameworks/native/cmds/servicemanager/
├── main.cpp              # 入口函数、BinderCallback、ClientCallbackCallback
├── ServiceManager.cpp    # 核心注册/查询/死亡清理/客户端回调实现
├── ServiceManager.h      # Service 结构体与三张核心映射表定义
├── Access.cpp / Access.h # SELinux 权限控制实现
├── servicemanager.rc     # init 启动与级联重启配置
└── Android.bp            # 编译配置（依赖 libbinder / libbinder_aidl）
```

---

## 7.2 `init` 进程启动与 `.rc` 关键配置

在 `system/core/rootdir/init.rc` 的 `on init` 早期阶段，同时拉起三套通信域的服务管家：

```rc
on init
    ...
    # Start essential services.
    start servicemanager        # /dev/binder（Framework 域）
    start hwservicemanager      # /dev/hwbinder（HIDL HAL 域）
    start vndservicemanager     # /dev/vndbinder（Vendor 域）
```

查看 `frameworks/native/cmds/servicemanager/servicemanager.rc`：

```rc
service servicemanager /system/bin/servicemanager
    class core animation
    user system
    group system readproc
    critical
    file /dev/kmsg w
    onrestart setprop servicemanager.ready false
    onrestart restart --only-if-running apexd
    onrestart restart audioserver
    onrestart restart gatekeeperd
    onrestart class_restart --only-enabled main
    onrestart class_restart --only-enabled hal
    onrestart class_restart --only-enabled early_hal
    task_profiles ProcessCapacityHigh
    shutdown critical
```

- **`critical`**：若短时间内反复崩溃，系统将重启进入 recovery。
- **`onrestart class_restart main/hal/early_hal`**：由于所有系统服务的注册表保存在 `servicemanager` 进程内存中，一旦它重启，原有句柄与注册表全部失效，必须级联重启所有依赖它的服务让它们重新 `addService()`。

---

## 7.3 `main.cpp` 完整 14 步源码拆解

打开 `AAOS13_study/frameworks/native/cmds/servicemanager/main.cpp:235`：

```cpp
/* AAOS13_study/frameworks/native/cmds/servicemanager/main.cpp:235 */
int main(int argc, char** argv) {
    android::base::InitLogging(argv, android::base::KernelLogger);

    if (argc > 2) {
        LOG(FATAL) << "usage: " << argv[0] << " [binder driver]";
    }

    /* 1. 确定 Binder 驱动路径（默认 /dev/binder，vndservicemanager 经 argv[1] 传 /dev/vndbinder） */
    const char* driver = argc == 2 ? argv[1] : "/dev/binder";

    /* 2. 初始化进程级 ProcessState 单例：open_driver() + 3×ioctl + mmap(1MB-8KB) */
    sp<ProcessState> ps = ProcessState::initWithDriver(driver);

    /* 3. 覆盖线程池最大线程数为 0：ServiceManager 采用单线程 Looper 轮询，拒绝多线程并发复杂性 */
    ps->setThreadPoolMaxThreadCount(0);

    /* 4. 设置调用限制：只允许发出 oneway 异步调用，若对外同步调其他服务直接 FATAL 崩溃，防中心节点死锁 */
    ps->setCallRestriction(ProcessState::CallRestriction::FATAL_IF_NOT_ONEWAY);

    /* 5. 禁用后台调度降权，保障核心服务发现响应优先级 */
    IPCThreadState::self()->disableBackgroundScheduling(true);

    /* 6. 创建 ServiceManager 对象与 Access SELinux 权限校验器 */
    sp<ServiceManager> manager = sp<ServiceManager>::make(std::make_unique<Access>());

    /* 7. 自注册为 "manager" 服务，写入自身的 mNameToService */
    if (!manager->addService("manager", manager, false /*allowIsolated*/,
                             IServiceManager::DUMP_FLAG_PRIORITY_DEFAULT).isOk()) {
        LOG(ERROR) << "Could not self register servicemanager";
    }

    /* 8. 将 manager 设为本线程 IPCThreadState 的上下文对象（收到 handle=0 事务时由此对象承接） */
    IPCThreadState::self()->setTheContextObject(manager);

    /* 9. 通知内核成为 Context Manager（独占 handle = 0） */
    if (!ps->becomeContextManager()) {
        LOG(FATAL) << "Could not become context manager";
    }

    /* 10. 创建单线程 epoll 事件循环 Looper */
    sp<Looper> looper = Looper::prepare(false /*allowNonCallbacks*/);

    /* 11. 注册事件源 A：BinderCallback（将 binder_fd 挂入 epoll） */
    sp<BinderCallback> binderCallback = BinderCallback::setupTo(looper);

    /* 12. 注册事件源 B：ClientCallbackCallback（将 5 秒 timerfd 挂入 epoll） */
    ClientCallbackCallback::setupTo(looper, manager, binderCallback);

    /* 13. 置系统属性 servicemanager.ready = true，通知 init 继续后续启动流 */
#ifndef VENDORSERVICEMANAGER
    if (!SetProperty("servicemanager.ready", "true")) {
        LOG(ERROR) << "Failed to set servicemanager ready property";
    }
#endif

    /* 14. 永不退出的事件主循环 */
    while (true) {
        looper->pollAll(-1);
    }
    return EXIT_FAILURE;
}
```

### 重点深挖 A：`ProcessState::initWithDriver()` vs `ProcessState::self()`

`initWithDriver(driver)` 内部调用 `init(driver, true /*requireDefault*/)`，通过 `std::call_once` 保证单例创建：它允许在**运行期**根据命令行参数 `argv[1]` 选定驱动域（`/dev/binder` 或 `/dev/vndbinder`），并强制同一进程终身只能绑定一套驱动域，构成 Treble 域隔离的客户端执行点。

### 重点深挖 B：`becomeContextManager()` 到内核 `binder_ioctl_set_ctx_mgr()`

```cpp
/* AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp:336 */
bool ProcessState::becomeContextManager() {
    AutoMutex _l(mLock);
    flat_binder_object obj {
        .flags = FLAT_BINDER_FLAG_TXN_SECURITY_CTX, // 要求驱动在每笔事务附带调用方 SELinux 安全上下文
    };
    int result = ioctl(mDriverFD, BINDER_SET_CONTEXT_MGR_EXT, &obj);
    if (result != 0) { // 旧内核不支持扩展版时，优雅回退到传统命令
        int unused = 0;
        result = ioctl(mDriverFD, BINDER_SET_CONTEXT_MGR, &unused);
    }
    return result == 0;
}
```

陷入内核 `AAOS13_kernel/common/drivers/android/binder.c:4938` 的 `binder_ioctl_set_ctx_mgr()`：

```c
/* AAOS13_kernel/common/drivers/android/binder.c:4938 */
static int binder_ioctl_set_ctx_mgr(struct file *filp,
                                    struct flat_binder_object *fbo)
{
    struct binder_proc *proc = filp->private_data;
    struct binder_context *context = proc->context;
    struct binder_node *new_node;
    kuid_t curr_euid = current_euid();

    mutex_lock(&context->context_mgr_node_lock);
    /* 1. 唯一性防线：同一 Binder 域内只允许存在一个 Context Manager，重复注册返 -EBUSY */
    if (context->binder_context_mgr_node) {
        ret = -EBUSY;
        goto out;
    }
    /* 2. SELinux 校验：确认当前进程有权成为 Context Manager */
    ret = security_binder_set_context_mgr(proc->cred);
    if (ret < 0)
        goto out;
    /* 3. UID 一致性锁定：若重启再注册，必须仍是首次注册的同一 EUID，防恶意进程劫持 */
    if (uid_valid(context->binder_context_mgr_uid)) {
        if (!uid_eq(context->binder_context_mgr_uid, curr_euid)) {
            ret = -EPERM;
            goto out;
        }
    } else {
        context->binder_context_mgr_uid = curr_euid;
    }
    /* 4. 为 ServiceManager 创建专属 binder_node，并写入全局 context->binder_context_mgr_node */
    new_node = binder_new_node(proc, fbo);
    binder_node_lock(new_node);
    new_node->local_weak_refs++;
    new_node->local_strong_refs++;
    new_node->has_strong_ref = 1;
    new_node->has_weak_ref = 1;
    context->binder_context_mgr_node = new_node;
    binder_node_unlock(new_node);
    ...
}
```

至此，驱动为当前域完成了“登基”——后续任何进程访问 `handle = 0`，驱动直接命中 `context->binder_context_mgr_node`，顺着 `node->proc` 投递给 `ServiceManager`；`IPCThreadState` 收到后见目标指针为空，就交给步骤 8 设置好的 `the_context_object`（即 `manager` 实例）执行 `onTransact()`！

---

## 7.4 双事件源事件循环：`BinderCallback` 与 `ClientCallbackCallback`

ServiceManager 没有调用 `joinThreadPool()` 死等驱动，而是用一个基于 **`epoll`** 的 `Looper` 同时驱动两个事件源：

### 事件源 1：`BinderCallback`（处理 Binder 事务）

```cpp
/* frameworks/native/cmds/servicemanager/main.cpp */
class BinderCallback : public LooperCallback {
public:
    static sp<BinderCallback> setupTo(const sp<Looper>& looper) {
        sp<BinderCallback> cb = sp<BinderCallback>::make();
        int binder_fd = -1;
        IPCThreadState::self()->setupPolling(&binder_fd); // 写入 BC_ENTER_LOOPER + flushCommands()，返回 mDriverFD
        looper->addFd(binder_fd, Looper::POLL_CALLBACK, Looper::EVENT_INPUT, cb, nullptr);
        return cb;
    }
    int handleEvent(int, int, void*) override {
        IPCThreadState::self()->handlePolledCommands(); // 循环调用 getAndExecuteCommand() → executeCommand()
        return 1; // 继续监听
    }
};
```

当有进程发来 `addService` / `getService` 时，`binder_poll()` 返回可读，`epoll_wait()` 唤醒 `Looper` → 触发 `handleEvent()` → `handlePolledCommands()` 循环消费 `mIn` 中所有待办命令，最后 `processPendingDerefs()` + `flushCommands()` 刷回驱动。

### 事件源 2：`ClientCallbackCallback`（5 秒定时器监控 Lazy Service）

1. 调用 `timerfd_create(CLOCK_MONOTONIC, 0)` 创建不受系统改表影响的单调时钟定时器，通过 `timerfd_settime()` 配置 **首次 5 秒、周期 5 秒** 触发，并 `addFd` 挂入同一个 `Looper`。
2. 每 5 秒触发一次 `handleEvent()` → `read(fd)` 消费计数 → 调用 `mManager->handleClientCallbacks()`。
3. 遍历所有已注册服务，经 `Service::getNodeStrongRefCount()` → `ProcessState::getStrongRefCountForNode()`（底层发 `BINDER_GET_NODE_INFO_FOR_REF` ioctl）向驱动查询该服务 `binder_node` 的强引用计数：
   - **强引用计数 > 1**（1 个是 ServiceManager 自己持有的）→ 判定**有客户端在使用**；
   - 状态由“有客户端 → 无客户端”翻转时，经 `IClientCallback` 回调通知服务端，Lazy Service 即可主动注销退出以节省内存！

---

## 7.5 核心数据结构与五大核心函数剖析

### 1. `Service` 结构体与三张核心映射表（`ServiceManager.h`）

```cpp
/* frameworks/native/cmds/servicemanager/ServiceManager.h */
struct Service {
    sp<IBinder> binder;           // 服务的 IBinder 对象（非空）
    bool allowIsolated;           // 是否允许隔离进程（Isolated Process，如 WebView 沙箱）访问
    int32_t dumpPriority;         // dumpsys 优先级（CRITICAL / HIGH / NORMAL / DEFAULT）
    bool hasClients = false;      // 当前是否有客户端连接
    bool guaranteeClient = false; // 临时防竞态标志：刚把服务返给客户端但对方尚未增引用时强制视作有客户端
    pid_t debugPid = 0;           // 服务所属进程 PID

    ssize_t getNodeStrongRefCount();
};

using ServiceMap         = std::map<std::string, Service>;                          // 服务注册总表
using ServiceCallbackMap = std::map<std::string, std::vector<sp<IServiceCallback>>>;// 服务上线注册通知表
using ClientCallbackMap  = std::map<std::string, std::vector<sp<IClientCallback>>>; // Lazy 客户端状态回调表
```

### 2. `addService()` 9 步校验与注册链（`ServiceManager.cpp:488`）

1. 获取调用方上下文 `ctx`（`debugPid`、`uid`、SELinux `sid`）。
2. **UID 拦截**：`multiuser_get_app_id(ctx.uid) >= AID_APP` 直接拒之门外（普通 App 禁止向 ServiceManager 注册系统服务）。
3. **SELinux 校验**：`mAccess->canAdd(ctx, name)` 查 `service_contexts` 确认授权。
4. 判空校验：`binder != nullptr`。
5. 服务名合法性校验：`isValidServiceName(name)`（长度 1–127，仅允许字母、数字与 `_-./`）。
6. **VINTF 声明校验**（非 `VENDORSERVICEMANAGER` 时）：核对跨分区声明契约。
7. **绑定死亡通知**：若 `binder->remoteBinder() != nullptr`，调用 `binder->linkToDeath(this)`。
8. 存入 `mNameToService[name]`。
9. 遍历 `mNameToRegistrationCallback[name]`，置 `guaranteeClient = true` 并回调 `cb->onRegistration(name, binder)` 唤醒正在等待该服务上线的客户端。

### 3. `getService()` / `checkService()` / `tryGetService()` 与 Lazy 服务拉起

- **`getService(name)`** 调用 `tryGetService(name, true /*startIfNotFound*/)`；
- **`checkService(name)`** 调用 `tryGetService(name, false)`，服务不存在时不触发拉起。

`tryGetService()` 执行五步：
1. 在 `mNameToService` 查找服务。
2. **隔离进程检查**：若 `!service->allowIsolated` 且调用方 UID 落在 `[AID_ISOLATED_START, AID_ISOLATED_END]`，直接返回 `nullptr`。
3. **SELinux 权限检查**：`!mAccess->canFind(ctx, name)` 返回 `nullptr`。
4. **Lazy Service 按需拉起**：若未找到且 `startIfNotFound == true`，调用 `tryStartService(name)`——启动一个 `detach` 线程设置系统属性 `ctl.interface_start = "aidl/" + name`，由 `init` 进程匹配对应 `.rc` 中的 `interface` 声明拉起服务。
5. 若查到服务，将 `service->guaranteeClient = true` 后返回 `out`（`sp<IBinder>`）。

### 4. `binderDied()` 死亡自动清理（`ServiceManager.cpp:851`）

当已注册的服务进程异常崩溃，内核驱动向 ServiceManager 投递 `BR_DEAD_BINDER` 回调 `binderDied(const wp<IBinder>& who)`，顺次将 `who` 从 `mNameToService`、`mNameToRegistrationCallback` 与 `mNameToClientCallback` 三张表中彻底清除，防止残留僵尸条目。

---

## 7.6 `Access` 类：SELinux 权限控制链路

`Access` 构造函数初始化 SELinux 审计/日志回调并读取本进程上下文。每次 `canAdd` / `canFind` 都经由 `actionAllowedFromLookup()` 完成两步：
1. **`selabel_lookup()`**：在 `service_contexts` 中将服务名映射为目标 SELinux 标签（例如 `"window"` → `"u:object_r:window_service:s0"`）。
2. **`selinux_check_access(sctx.sid, tctx, "service_manager", perm, &data)`**：查询内核 SELinux 策略库，裁决源安全上下文（由驱动通过 `FLAT_BINDER_FLAG_TXN_SECURITY_CTX` 附带，绝不信任用户态自报）是否有权对目标标签执行 `add` / `find` / `list` 操作。

---

## 7.7 客户端如何连接 ServiceManager：`defaultServiceManager()` 与 `ServiceManagerShim`

Native 客户端通过 `defaultServiceManager()`（`frameworks/native/libs/binder/IServiceManager.cpp`）首次接入：

```cpp
sp<IServiceManager> defaultServiceManager() {
    std::call_once(gSmOnce, []() {
        sp<AidlServiceManager> sm = nullptr;
        while (sm == nullptr) {
            /* 1. 向 ProcessState 要 handle=0 的代理对象（BpBinder(0)）
             *    内部 getStrongProxyForHandle(0) 会先发 PING_TRANSACTION 探测 SM 是否就绪 */
            sm = interface_cast<AidlServiceManager>(
                ProcessState::self()->getContextObject(nullptr));
            if (sm == nullptr) {
                sleep(1); // ServiceManager 尚未就绪则等 1 秒重试
            }
        }
        /* 2. 用 ServiceManagerShim 适配器包装新版 AIDL 代理，向下兼容旧版 String16 ABI */
        gDefaultServiceManager = sp<ServiceManagerShim>::make(sm);
    });
    return gDefaultServiceManager;
}
```

---

## 7.8 本章小结与衔接

至此，`handle = 0` 大管家从出生到稳定运转的全部细节——`init` 级联重启、单线程 Looper、仅允许 oneway 调用、`BINDER_SET_CONTEXT_MGR_EXT` 登基、三张核心表、5 秒 lazy service 监控、SELinux 鉴权与客户端 `ServiceManagerShim`——全部水落石出。

接下来，在 [08. Native 层基座：ProcessState、IPCThreadState 与 Parcel 对象扁平化](08-Native层基座：ProcessState、IPCThreadState与Parcel对象扁平化.md) 中，我们将把视线转向所有 Native 与 Java 进程共享的底座 `libbinder`，看 `ProcessState`、`IPCThreadState`、`BpBinder`/`BBinder` 以及 `Parcel` 是如何撑起整个跨进程面向对象体系的。

---

[← 上一篇：06-ioctl全链路源码剖析：初始化三命令与内核分发中心](06-ioctl全链路源码剖析：初始化三命令与内核分发中心.md) | [返回总目录](README.md) | [下一篇：08-Native层基座：ProcessState、IPCThreadState与Parcel对象扁平化 →](08-Native层基座：ProcessState、IPCThreadState与Parcel对象扁平化.md)
