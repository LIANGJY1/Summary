# 第 7 章　Service管理

[上一章](01-进程创建.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-Provider管理.md)

服务端实现以 Android 13 为例。应用侧用法见 [四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。

## 第1节　服务记录与生命周期

**Q1: [learning] AMS 用什么记录区分服务实例和客户端连接？**

Android 13 的 ActiveServices 在目标用户的 ServiceMap 中按实例名查找 ServiceRecord。一个服务实例可以同时处理多个启动请求，也可以对应多条客户端连接。

ServiceRecord 用 startRequested 记录启动需求，用 bindings 按绑定意图组织接口，用 connections 按客户端连接对象记录绑定关系。排查 stopService 后服务仍存活时，用 `adb shell dumpsys activity services` 核对目标用户、实例名、启动状态和带 BIND_AUTO_CREATE 的连接。只看宿主进程的 PID 无法确定哪个服务还在使用。

**Q2: [learning] 启动和绑定请求怎样进入同一个 Service 实例？**

系统为同一服务实例安排创建与后续操作，应用进程按服务令牌查找对象。后续启动和绑定可以命中同一对象，但走不同回调。

1. **创建**：Android 13 的 ActivityThread.handleCreateService 通过应用的组件工厂实例化服务，完成 attach 和 onCreate，再把对象登记到 mServices。
2. **启动**：handleServiceArgs 按令牌取得对象，把本次参数和 startId 交给 onStartCommand，随后向系统报告回调结果。
3. **绑定**：首次绑定某个接口时，handleBindService 调用 onBind，再经 publishService 把返回的 Binder 交给系统。符合重新绑定条件时可改走 onRebind。

同一个服务先启动再绑定时，比较实例标识与回调顺序。若中途宿主已经退出，不能再按同一个实例分析。

**Q3: [learning] 两个客户端绑定同一服务，为什么只调用一次 onBind？**

Android 13 在同一服务实例内按 Intent.FilterComparison 复用已发布的绑定接口。两个客户端的绑定意图如果仅 extras 不同，通常会共享同一个接口。

首次绑定时，ActiveServices 请求宿主执行 onBind。publishServiceLocked 收到结果后，将接口保存在 IntentBindRecord 中并通知等待的客户端。第二个客户端在第一个仍绑定时接入，可以直接取得已发布的接口。需要按客户端区分会话时，应在接口调用中核验调用方并建立独立会话。

**Q4: [learning] 服务端已发布接口，客户端为什么还没收到连接回调？**

系统还要把接口交给客户端的连接分发器，随后由客户端指定的线程执行回调。发布时刻与回调开始时刻可以相差很大。

Android 13 的 LoadedApk.ServiceDispatcher.connected 将 RunConnection 投递给指定的执行器或 Handler。doConnected 执行时还会检查绑定是否已被遗忘。正常解绑后，排队中的旧通知可能被忽略。

对齐服务端 publishService、客户端任务入队、执行和解绑四个时刻。若任务迟迟未执行，先查客户端线程。若执行前已经解绑，不要把缺少回调判断为远端故障。

## 第2节　解绑与停止

**Q5: [learning] 最后一个客户端解绑后，AMS 何时请求销毁服务？**

Android 13 的 ActiveServices 先判断是否还需要该服务，再检查是否仍在等待启动。满足拆除条件后才向存活的宿主进程调度停止操作。

1. **仍有需求**：isServiceNeededLocked 检查 startRequested 和自动创建连接。解绑只移除相应连接。
2. **正在启动**：即使已经没有需求，bringDownServiceIfNeededLocked 发现服务仍在 mPendingServices 中也会暂缓拆除。
3. **请求停止**：在宿主已连接的正常路径上，bringDownServiceLocked 记录正在销毁的服务，并通过 scheduleStopService 通知宿主。应用主线程执行 onDestroy 还需要时间。

对照服务记录、宿主启动状态和回调时间。进程仍在缓存中不能证明服务尚未销毁。应用如何管理启动与绑定见[四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。

**Q6: [learning] stopSelfResult 能保证并行任务全部完成吗？**

不能。它核对的是启动编号，无法跟踪应用自己派发的工作。

假设服务依次收到编号 1 和 2，两个任务并行运行。任务 1 先完成时，传入 1 不能停止较新的启动请求。若任务 2 先完成，传入 2 可能清除启动需求，即使任务 1 仍未结束。

需要等所有任务完成时，串行处理请求，或在同一同步边界内维护未完成工作和最新启动编号。另有自动创建绑定时，清除启动需求也不表示立即销毁。依据为 Android 13 的 Service.stopSelfResult 与 ActiveServices.stopServiceTokenLocked。

## 第3节　启动限制与故障

**Q7: [learning] 前台服务启动被拒与启动后超时怎样区分？**

先看系统在哪一步报错。后台启动资格检查失败时，请求可能当场被拒。系统已接受请求后，服务仍要在规定时间内调用 startForeground 完成前台提升。

在 Android 12 及以上，目标 API 级别至少为 31 的应用从后台启动前台服务时，通常需要满足豁免条件。遇到 ForegroundServiceStartNotAllowedException，核对调用时的应用状态与豁免。若日志提示未及时调用 startForeground，按时间对齐进程创建、服务回调与通知准备，检查前台提升前是否有主线程阻塞。

**Q8: [learning] 服务进程被杀后，AMS 怎样决定是否重建服务？**

Android 13 的 ActiveServices 分别检查启动请求的重启语义和仍然有效的自动创建绑定。服务进程异常退出后，即使需要重建，系统也可能延迟执行。

例如，服务返回 START_NOT_STICKY，已没有待投递的启动请求，也没有维持服务的绑定时，系统通常无需为这次启动重建它。若另一个进程仍持有 BIND_AUTO_CREATE 连接，就要继续检查绑定需求。排查时对照服务记录、客户端存活状态与重启调度日志，强行停止应用不能模拟普通进程回收。
