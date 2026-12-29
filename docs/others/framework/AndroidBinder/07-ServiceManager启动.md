# 07 为什么客户端能用句柄 0 找到服务管理器？

`servicemanager` 启动时向驱动登记为当前 Binder 域的上下文管理器。驱动据此处理目标句柄为 0 的请求，服务管理器再按名称查找服务。

![ServiceManager 启动全链路与 Looper 双事件源运转机制](images/07-servicemanager-boot-loop.png)

## 7.1 服务管理器怎样解决第一次寻址？

查服务需要先找到服务管理器。如果也要按名字查询服务管理器，就得再找一个查询入口。Binder 为每个设备域保留了一个约定目标 **handle 0**。服务管理器负责登记这个目标，客户端按约定访问它。

[servicemanager.rc](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/servicemanager.rc#L1) 声明由 init 启动 `/system/bin/servicemanager`。进入 [main](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/main.cpp#L113) 后，默认用 `/dev/binder` 初始化 `ProcessState`，完成前几篇的打开、配置和映射。

## 7.2 为什么连续登记三次？

下面摘出 `main` 中的关键操作，省略次要参数。三次操作分别作用于不同的数据结构。

| 操作 | 状态保存在哪里 | 后面谁使用 |
|---|---|---|
| `manager->addService("manager", …)` | 用户态服务表 | 按字符串 `manager` 查询的客户端 |
| `setTheContextObject(manager)` | 本进程的 libbinder | 收到没有普通对象指针的事务时，分派给这个对象 |
| `becomeContextManager()` | 内核设备上下文 | 收到目标为 0 的事务时，找到这个进程 |

第三步最关键。[ProcessState](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L191) 先发 `BINDER_SET_CONTEXT_MGR_EXT`，携带请求调用者安全上下文的标志，失败后尝试旧命令。[驱动](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L4938) 检查是否已经有管理器以及调用者权限，创建节点并保存到 `binder_context_mgr_node`。

客户端调用 [getContextObject](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L144) 时直接取 `getStrongProxyForHandle(0)`。此时即使客户端还不知道任何服务名，也有了第一笔查询的目标。

## 7.3 线程上限设为 0，谁来收请求？

`main` 把驱动按需增员的上限改为 0，主线程自己运行 Looper。[两个回调](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/main.cpp#L45) 分别监听两种事件。

```text
pollAll(-1)
  ├─ Binder fd 可读 → handlePolledCommands → executeCommand → 服务方法
  └─ timerfd 到期   → 检查客户端持有情况 → 通知按需服务
```

[setupPolling](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L671) 向驱动发送 `BC_ENTER_LOOPER`，取得要监听的 fd。主线程空闲时休眠，有事件才处理。若该线程同步调用其他远端服务并等待回复，新的查询就可能被拖住。因此 [FATAL_IF_NOT_ONEWAY](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L738) 限制的是该进程**主动发出**的同步 Binder 调用，客户端仍能同步查询它。

## 7.4 收到服务名以后做什么？

服务表是 [std::map<std::string, Service>](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.h#L79)。名称是键，值包含 Binder 引用、隔离进程访问策略等信息。

- **注册**。[addService](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.cpp#L295) 检查调用方、名称和服务对象，为远端对象登记死亡通知，再写入 `mNameToService`。
- **查询**。[tryGetService](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.cpp#L244) 查表，并检查隔离进程限制及查找权限。Native 服务端的 `getService` 允许未命中时尝试启动服务，`checkService` 仅查询。尝试启动不保证本次立即得到对象。
- **退出**。[binderDied](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/ServiceManager.cpp#L525) 按死亡对象清理相应记录，避免继续分发失效引用。

**能注册和能查询是两项权限。** [Access.cpp](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/Access.cpp#L113) 根据服务名查找目标安全上下文，分别检查 SELinux 的 `add` 和 `find` 权限。因此，服务已注册、shell 能查到、应用能查到是三个需要分别验证的结论。

服务管理器保存的是可调用的引用。下一篇看 libbinder 怎样把引用和普通参数装进同一个请求。

---

← [06-ioctl全链路](06-ioctl全链路.md) · [系列目录](README.md) · [08-Native基座与Parcel](08-Native基座与Parcel.md) →
