# 第 1 章　SystemServer

[本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-通知服务.md)

## 第1节　进程边界与服务定位

**Q1: [learning] 哪些系统服务运行在 system_server 中？**

system_server 是 AMS、ATMS、WMS、PMS 等框架服务的宿主。服务所属层级和实现语言都不能单独决定进程归属。

1. **进程内**：Java 服务、ART、框架 JNI 库和部分原生组件共享地址空间。同进程服务可以通过 LocalServices 获取内部接口。
2. **跨进程**：应用通常通过 ServiceManager 取得服务的 Binder 引用。将原本使用 LocalServices 的服务拆到独立进程时，需要重新定义 IPC 和断连恢复契约。
3. **独立宿主**：SurfaceFlinger 等守护进程由 init 单独启动。HAL 是否独立运行，要核对目标实现及其服务声明。

同进程调用能减少 IPC，但一个致命原生错误也可能让整组服务退出。APEX 改变模块交付方式，并不自动带来进程隔离。

**Q2: [learning] 启动 Activity 时 ATMS、AMS 和 WMS 如何分工？**

ATMS 决定目标页面和任务，AMS 在需要时创建应用进程，WMS 管理窗口与焦点。三者同在 system_server，职责和执行线程各不相同。

1. **页面与任务**：Instrumentation.execStartActivity() 将请求交给 ATMS，ActivityStarter 选择目标任务并决定复用还是新建。
2. **进程**：若没有可用的应用进程，ATMS 经 ActivityManagerInternal 请求 AMS 和 ProcessList 启动进程，实际 fork 由 Zygote 完成。
3. **窗口**：应用创建并提交窗口后，WMS 协调窗口层级、布局、可见性和输入焦点。

因此，看到进程已创建但页面没有出现时，还需核对 Activity 事务与窗口状态。

**Q3: [learning] WMS 和 SurfaceFlinger 如何分工？**

WMS 负责窗口策略，SurfaceFlinger 负责图层合成。它们通过接口协作，但运行在不同进程，排障时要沿各自职责找证据：

1. **WMS**：运行在 `system_server`，管理窗口容器、层级、焦点与配置，并把窗口状态转换为 SurfaceControl 图层操作。
2. **SurfaceFlinger**：init 启动的独立原生服务进程，收集图层与缓冲区，借助 CompositionEngine、RenderEngine 和 Composer HAL 合成帧并提交显示。

排查“界面没动”时分别检查两侧：WMS 可能没有产生布局或层级变化，SurfaceFlinger 可能没有合成新帧，或者提交被栅栏卡住。两者通过接口协作，但属于不同进程与崩溃域。一方卡顿或崩溃不自动意味着另一方也失效。

窗口状态正确但屏幕内容异常时，按同一显示和时间点对照窗口边界、图层裁剪及实际缓冲。窗口已可见不等于新缓冲已被合成。

**Q4: [learning] 为什么 Native 输入线程也在 system_server 内运行？**

InputManagerService 通过 JNI 在当前进程创建原生输入管理组件。独立线程只改变调度单位，仍与 Java 系统服务共享地址空间和进程故障边界。

1. **JNI 胶水**：`frameworks/base/services/core/jni/` 中的实现为部分 Java 系统服务接入 Native 库和系统能力。
2. **Native 子系统**：例如 InputManagerService 通过 JNI 创建 Native 输入管理组件，InputReader 和 InputDispatcher 在独立 Native 线程中处理输入；SensorService 在相应 AOSP 配置下可由 SystemServer 的 Native 初始化路径启动。
3. **服务边界**：Native 组件在 `system_server` 内运行时，与该进程中的 Java 服务共享地址空间和崩溃域；独立 Native 守护进程则有自己的进程边界。

排查时要核对该版本的 JNI 注册、加载入口和实际进程归属。

依据：对应版本 AOSP `frameworks/base/services/core/jni/`、InputFlinger 和 SensorService 实现。

**Q5: [learning] 如何查看 system_server 当前映射的原生库？**

`system_server` 的映射会随 Android 版本、产品配置、启动阶段和按需加载行为变化，因此不存在适用于所有设备的固定 `.so` 清单。`/proc/<pid>/maps` 只能显示采样时刻已映射的对象，适合作为设备现场证据。

在允许读取目标进程 maps 的开发设备上，可用以下命令列出映射路径中包含 `.so` 的条目：

```bash
adb shell 'pid=$(pidof system_server) && cat /proc/$pid/maps' \
  | sed -n 's/^[^ ]* [^ ]* [^ ]* [^ ]* [^ ]* //p' \
  | grep '\.so' \
  | sort -u
```

1. **远端采样**：`pidof system_server` 获取设备端 PID（Process Identifier，进程标识符），`cat` 读取该进程 maps。生产设备可能因权限和 SELinux（Security-Enhanced Linux，安全增强型 Linux）限制拒绝读取；仅在获准 root 的 userdebug/eng 等开发环境使用特权方式。
2. **提取路径**：maps 每行前五项是地址范围、权限、偏移、设备号和 inode；`sed` 去掉这些字段并保留其余路径，避免用固定列号截断带空格的路径。
3. **筛选去重**：`grep` 只保留路径文本包含 `.so` 的映射，`sort -u` 去重。该筛选是便于阅读的近似清单，不包含所有匿名映射或无 `.so` 路径的 Native 映射。
4. **解释来源**：把现场路径与该设备版本的 `SystemServer` 显式加载点、`libandroid_servers` 等构建依赖及动态链接关系对照。按需加载库可能尚未出现，库也可能随后卸载。

## 第2节　职责划分与变更验证

**Q6: [learning] 如何判断 system_server 中一段代码运行在哪个线程？**

从调用入口追到最近一次线程切换。服务对象属于 system_server，不能由此推断它的方法都在主线程执行。

1. **启动调用**：SystemServer 同步初始化的代码通常运行在启动线程，显式提交到线程池的部分另查执行器。
2. **Binder 请求**：远程事务通常由 Binder 线程池接收。同进程直接调用则沿用调用方线程，除非方法内部切换线程。
3. **消息处理**：找到 Handler 绑定的 Looper，确认目标是主线程、共享系统线程还是独立 HandlerThread。

发现耗时操作时，继续核对持锁范围和调用者是否同步等待。把工作投递到后台后立即等待结果，仍会阻塞原线程。

**Q7: [learning] AMS 同时访问组件与进程状态时如何加锁？**

AAOS 13 中 AMS 的全局锁 mGlobalLock 就是 AMS 实例。启用独立进程锁后，同时访问两类受保护状态必须先取全局锁，再取 mProcLock。

1. **保护范围**：全局锁覆盖 Service、Provider、广播等组件关系。进程锁保护已迁入的进程状态。关闭 ENABLE_PROC_LOCK 时，两者指向同一对象。
2. **读写约束**：标注 `@CompositeRWLock({"this", "mProcLock"})` 的状态允许持任一锁读取，写入要求两把锁。注解描述契约，运行时仍靠实际加锁保证。
3. **调用示例**：更新 OOM 优先级时既要读组件依赖，又要改进程状态。updateOomAdjLocked() 在全局锁内取得进程锁，再进入 updateOomAdjLSP()。反向拿锁可能产生循环等待。

阅读 ActivityManagerService.java 时，先看注解和调用点。LOSP、LSP、Locked、LPr 分别提示任一锁、两把锁、全局锁和进程锁，不能仅靠后缀推断。

**Q8: [learning] 如何验证 AMS 拆分进程锁后是否减少等待？**

先比较同一负载下两把锁的等待时间与持有时间。只有读写集合能分开、调用路径确实只取一把锁时，拆锁才会增加并行机会。

1. **并发边界**：双锁允许只访问进程状态的操作单独持有 `mProcLock`，而仍涉及 AMS 全局关系的操作继续遵循对应锁契约。它扩大并发空间，不代表所有方法都能拆锁，也不保证消除长临界区。
2. **优先级提升**：AAOS 13 的 `ThreadPriorityBooster` 在锁保护区内把持锁线程的 nice 提升到 `THREAD_PRIORITY_FOREGROUND`，并在退出最外层临界区时恢复原优先级。这不是把线程切换到 `SCHED_FIFO` 实时调度，也不会解除锁等待。
3. **锁竞争观测**：Android 17 在 `big_locks` 类别定义 `ams_lock_acquire/held` 与 `proc_lock_acquire/held` 事件。是否可用取决于 `perfettoSdkTracingV3()` 特性。通用锁竞争可从 Perfetto 的 `android.monitor_contention` 轨道检查，具体事件名与采集配置要按目标分支核对。

## 第3节　看门狗与故障归因

**Q9: [learning] system_server 卡死后 Watchdog 和 init 分别做什么？**

Watchdog 判断关键线程是否长期无进展，必要时终止 system_server。init 监管的是 Zygote 服务，后者退出后才进入 init 的重启策略。

1. **单次故障**：Watchdog 采集阻塞证据，按调试器状态和重启策略决定是否终止进程。Zygote 检测到 system_server 死亡后退出，init 再按服务配置重启 Zygote。
2. **连续超时**：Android 13 非 user 构建可配置 framework_watchdog.fatal_count 和 framework_watchdog.fatal_window.second。前者指定次数，后者指定秒数，两者均非零才启用这项循环保护。
3. **服务连续退出**：init 对标为 critical 的服务另行计数。Android 13 默认窗口为 4 分钟，开机完成前或窗口内异常退出超过 4 次可触发致命故障处理。实际目标由服务配置决定。

两套计数的对象不同。排查设备重启时，要关联 Watchdog 记录和 init 的服务退出日志。依据为 AAOS 13 Watchdog.java 与 system/core/init/service.cpp。

**Q10: [learning] 如何从 Watchdog 记录定位阻塞线程？**

先从阻塞描述区分 Handler 检查未完成与同步 monitor 卡住，再沿线程栈追到锁持有者或外部等待点。

1. **核对时限**：AAOS 13 Watchdog.java 的 DB 常量默认是 false，对应 60 秒。源码中的 10 秒只在 DB 为 true 时选用，不能由 userdebug 构建直接推断。设备设置和检查器配置还会影响实际时限。
2. **比较现场**：达到半程时可生成 pre_watchdog 记录。完整超时后再对比 watchdog 栈，确认同一线程是否持续停在相同调用点。
3. **定位等待**：Blocked in handler 表示检查任务未完成，检查线程当前消息及同步调用。Blocked in monitor 表示监控回调未完成，沿 waiting to lock 和 held by thread 找到持锁方。
4. **核对启动阶段**：Android 13 的 SystemServer 在部分 PMS 初始化期间会暂停当前线程检查。先确认实际受监控区间，再把阻塞时长与阈值比较。

预警不等于进程已退出，是否重启应以进程记录为准。

**Q11: [learning] 如何确认 system_server 发生了框架重启？**

把 system_server 和父进程 Zygote 的新旧 PID 与内核启动时间放在一起看。框架重建会替换进程，但不要求内核重新启动。

1. Zygote 的 SIGCHLD 处理路径通过 waitpid() 回收子进程，匹配到 gSystemServerPid 后终止自身。init 重启 Zygote，新进程再通过 forkSystemServer() 重建框架。
2. 用 `ps -A -o PID,PPID,NAME` 对照故障前后的进程号、父进程号与名称，结合系统运行时长和退出日志区分框架重启与整机重启。
3. Android 13 的 SystemServer 根据 sys.boot_completed 判断运行期重启。首次开机完成前发生过崩溃时，mRuntimeRestart 仍可能为 false。

恢复后原进程内状态和旧 Binder 连接可能失效。应分别验证服务重建、客户端重连与界面恢复。

## 第4节　启动阶段与用户生命周期

**Q12: [learning] 晚启动的系统服务会补收已经结束的启动阶段吗？**

Android 13 的 SystemServiceManager 不会在启动新服务时重放已经结束的阶段。只把初始化写在一个过去的阶段里，服务可能一直等不到这次回调。

startService 登记服务并调用 onStart。startBootPhase 要求阶段值递增，按该轮开始时的服务集合分发 onBootPhase。在仍允许注册的阶段，新加入的服务只参加后续阶段。调用 sealStartedServices 后，服务列表不再允许新增。

核对服务的创建时间、实际收到的阶段和依赖就绪时间。需要支持晚启动时，应让服务主动检查当前依赖，并保证重复检查不会重复初始化。

**Q13: [learning] 系统已经完成启动，为什么还要处理用户解锁？**

系统启动阶段描述整机进度，用户生命周期描述特定用户的运行和数据可用状态。整机就绪后仍可能有新用户启动或切换。

Android 13 的 SystemServiceManager 分别向支持相应用户的服务分发 onUserStarting、onUserUnlocking、onUserUnlocked、onUserSwitching 和停止相关回调。前台用户变化不能代替目标用户完成解锁的证据。

例如驾驶员切换时，先按目标用户隔离缓存和订阅，再在该用户具备访问条件后读取凭据加密数据。验证时分别记录用户编号、切换和解锁时刻，避免把前一用户的配置当作兜底值。
