# 第 7 章　Service管理

[上一章](01-进程创建.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-Provider管理.md)

服务端实现以 Android 13 为例。应用侧用法见 [四大组件](../../04-应用框架/01-应用组件/01-四大组件.md)。

## 第1节　服务记录与生命周期

**Q1: [learning] AMS 用什么记录区分服务实例和客户端连接？**

Android 13 的 ActiveServices 在目标用户的 ServiceMap 中按实例名查找 ServiceRecord。一个服务实例可以同时处理多个启动请求，也可以对应多条客户端连接。

ServiceRecord 用 startRequested 记录启动需求，用 bindings 按绑定意图组织接口，用 connections 按客户端连接对象记录绑定关系。排查 stopService 后服务仍存活时，用 `adb shell dumpsys activity services` 核对目标用户、实例名、启动状态和带 BIND_AUTO_CREATE 的连接。只看宿主进程的 PID 无法确定哪个服务还在使用。

**Q2: [learning] 两个客户端绑定同一服务，为什么只调用一次 onBind？**

Android 13 在同一服务实例内按 Intent.FilterComparison 复用已发布的绑定接口。两个客户端的绑定意图如果仅 extras 不同，通常会共享同一个接口。

首次绑定时，ActiveServices 请求宿主执行 onBind。publishServiceLocked 收到结果后，将接口保存在 IntentBindRecord 中并通知等待的客户端。第二个客户端在第一个仍绑定时接入，可以直接取得已发布的接口。需要按客户端区分会话时，应在接口调用中核验调用方并建立独立会话。

## 第2节　启动限制与故障

**Q3: [learning] 前台服务启动被拒与启动后超时怎样区分？**

先看系统在哪一步报错。后台启动资格检查失败时，请求可能当场被拒。系统已接受请求后，服务仍要在规定时间内调用 startForeground 完成前台提升。

在 Android 12 及以上，目标 API 级别至少为 31 的应用从后台启动前台服务时，通常需要满足豁免条件。遇到 ForegroundServiceStartNotAllowedException，核对调用时的应用状态与豁免。若日志提示未及时调用 startForeground，按时间对齐进程创建、服务回调与通知准备，检查前台提升前是否有主线程阻塞。

**Q4: [learning] 服务进程被杀后，AMS 怎样决定是否重建服务？**

Android 13 的 ActiveServices 分别检查启动请求的重启语义和仍然有效的自动创建绑定。服务进程异常退出后，即使需要重建，系统也可能延迟执行。

例如，服务返回 START_NOT_STICKY，已没有待投递的启动请求，也没有维持服务的绑定时，系统通常无需为这次启动重建它。若另一个进程仍持有 BIND_AUTO_CREATE 连接，就要继续检查绑定需求。排查时对照服务记录、客户端存活状态与重启调度日志，强行停止应用不能模拟普通进程回收。
