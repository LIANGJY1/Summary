# APM 选型与端侧监控工具

> 合并 APM 选型与 Matrix/TraceCanary/Btrace/LeakCanary/KOOM/DoKit 等工具。

## 第一章 APM 选型与商业方案

### 第一章 APM 工具选型

**Q1: [learning] 上线性能问题排查中四类工具如何分工？**

四类能力按采集位置、运行阶段和证据深度互补：客户端 APM 覆盖大量真实设备但受权限与采样预算限制，官方信号口径稳定但服从版本与数据可见性限制，线下诊断证据深但只覆盖可复现场景，Benchmark 擅长改动前后对比但不能代表线上分布。选型的分类依据是这四项差异，不能按“都能看性能”合并。

1. **客户端 APM**：Matrix、KOOM、Measure、自研 SDK 等，运行在 Release 与灰度设备上，输出聚合指标、异常样本、堆栈与 trace。代价是包体、CPU/内存、hook 与插桩的兼容风险和上传平台建设。
2. **官方信号与 SDK**：Android vitals、JankStats、FrameMetrics、`ApplicationExitInfo`、`ProfilingManager`、Tracing，来自系统、Play 或应用进程，指标定义由平台固定。代价是最低 API 版本与回调开销限制。
3. **线下诊断**：Perfetto、Android Studio Profiler、simpleperf、LeakCanary 等，运行在 Debug/QA/实验室，输出完整 trace、调用栈与 heap。代价是需要设备、复现和人工分析。
4. **Benchmark/CI**：Macrobenchmark、Microbenchmark 等，输出可比较的耗时、帧与吞吐。代价是环境控制（编译模式、设备、温度）。

典型协作链路是：线上指标发现“哪个版本、页面、设备群在变差”并筛出样本，线下工具把一个样本展开到线程、调用栈与系统时间线定位原因，Benchmark 用同一实验验证修复，最后回到线上指标确认真实用户分布改善。两个常被忽略的边界：Android vitals 只覆盖 Play 认证设备上从 Play 安装且同意共享数据的用户。设备上的 Android 平台版本与应用内 APM SDK 版本要分别记录，升级 SDK 不会改变 framework 与内核实现，反之亦然。

**Q2: [learning] 三方 APM 的兼容声明应如何验证？**

把兼容声明拆成构建、运行和采集三项，按 SDK 的具体版本和模块验收。

1. 在目标 AGP、Gradle、JDK 和 R8 组合下打出发布包，核查字节码、原生库与合并后的清单。
2. 在目标系统版本、ABI 与页大小下验证初始化。涉及 ART 私有符号的模块要覆盖不同系统实现。
3. 用可控故障核查原始事件、附件和还原后的栈。初始化成功只说明 SDK 能启动，不能证明各模块都在工作。

### 第二章 Firebase Performance

**Q3: [learning] Firebase _app_start 测量什么？**

`_app_start` 的起点是 Firebase 首个类的早期 class-load（类加载）近似时间，终点是第一个 Activity 的 `onResume()`。SDK 内部把这条 trace 记为 `_as`，计时使用单调时钟 `elapsedRealtime`（按设备启动后经过时间递增，不受修改系统时间影响）。它是“SDK 可见的启动区间”，不是进程启动或首屏耗时。

它漏掉的时间有两段：Firebase 初始化之前的全部进程时间（从 Zygote fork 到 SDK 早期初始化之间的工作）没有进入起点。第一帧和首屏内容可用也不在终点里——`onResume()` 之后页面可能还在加载数据。两个版本相关的边界：API 24 起源码会读取 `Process.getStartElapsedRealtime()`（AAOS13 的 `Process.java` 中存在该 API），但它只用于实验性 TTID trace 和 `process start → class load` 子区间，不是稳定 `_app_start` 的起点。SDK 会过滤后台触发的进程启动，`22.0.6` 起在 Android 14+ 通过 `ActivityManager.getMyMemoryState()`（AAOS13 同样存在）判断只有前台重要性才生成 `_app_start`。

因此 `_app_start` 适合比较版本趋势，不能回答“首屏何时可交互”。若启动完成的定义是骨架绘制、首批数据展示或可交互，需要另建 custom trace 覆盖该区间，并用 Macrobenchmark 或 Perfetto 校验各阶段。

<!-- 来源：05-observability/03-apm-platforms.md · Q3 -->

**Q4: [learning] Firebase 自动 screen trace 怎样统计卡帧？**

自动 screen trace 的单帧分类是固定 60 Hz 阈值：slow frame 耗时大于 16 ms，frozen frame 大于 700 ms（SDK `22.0.6` 的常量）。控制台的汇总百分比也不是“慢帧数除以总帧数”，而是 screen instance 占比——slow frame 超过该 screen instance 总帧数 50% 的 screen instance 占比，frozen frame 超过 0.1% 的占比。screen instance 指一次 Activity 或 Fragment 展示区间，不是一帧。

高刷新率设备被低估的原因在阈值本身：60 Hz 的刷新周期约 16.67 ms，90/120 Hz 缩短为约 11.11/8.33 ms。一帧即使错过了设备的真实刷新周期，也可能没有超过 16 ms，于是不被计入 slow frame。官方文档明确这是固定 60 Hz 口径，发布前应在真实 90/120 Hz 设备上评估偏差。

采集方式上还有两个边界：Activity 的窗口是 `onActivityStarted()` 到 `onActivityStopped()`，Fragment（SDK 20.1.0+）是 `onFragmentResumed()` 到 `onFragmentPaused()`，Fragment 不独立读取一条 FrameMetrics 流，而是从宿主 Activity 的 `Window` 收集后按生命周期区间取差值——Fragment 重叠或单 Activity + Compose 导航会让页面级结果难解释。自动 screen trace 不能附加 custom metric 与 attribute，需要按 route、滚动阶段归因时应改用 JankStats 记录状态。

<!-- 来源：05-observability/03-apm-platforms.md · Q4 -->

**Q5: [learning] Firebase Performance 的构建插桩与运行采集如何分别开关？**

构建期与运行期是两套独立开关：Gradle 插件在构建期对受支持的网络库和 `@AddTrace` 做字节码插桩，运行时 SDK 在进程中记录、采样、暂存并上传——只关闭其中一套，另一套照常工作。经常出现的误会是用 Manifest 元数据关了采集，却让 debug 构建继续插桩。

- **构建期插桩**：`FirebasePerfExtension.setInstrumentationEnabled(false)` 关闭指定 variant（如 debug）的自动网络与 `@AddTrace` 插桩。Gradle property `firebasePerformanceInstrumentationEnabled=false` 对整次构建全局关闭，适合 CI 参数。
- **运行期采集**：Manifest 元数据 `firebase_performance_collection_enabled=false` 使应用默认不采集，之后可调 `setPerformanceCollectionEnabled(true)` 动态开启（例如用户同意隐私政策后）。`firebase_performance_collection_deactivated=true` 强制停用并覆盖 enabled，只有删除该元数据并重新发版才能恢复。

若只想停止采集与上传，无需关闭插桩。若 debug variant 不想携带插桩产物，才需要前者。多进程应用还有一条官方边界：只支持主进程中的 Performance Monitoring，独立 `:remote`、`:push` 等远程进程不会自动获得同等采集能力，需要观察这些进程时仍要保留应用自己的监控。接入清单还应覆盖插件分工——`com.google.gms.google-services` 处理 `google-services.json`，BoM 只管理 Firebase 库版本、不管理 Gradle plugin 版本。

<!-- 来源：05-observability/03-apm-platforms.md · Q5 -->

**Q6: [learning] Firebase Performance 为什么会漏报或延迟显示？**

端侧采样、设备限流、批量上传和服务端处理都会减少最终样本，控制台分布只代表“被捕获并被接受的事件”。官方 troubleshooting 的限流口径是：code trace 与 network request trace 合计每台设备每 10 分钟最多发送 300 个事件。SDK 还会通过 Remote Config 获取动态采样率随机选择设备。启用 BigQuery 集成会提高 network trace 上限，但仍不是全量。

各环节的口径：

1. **时效**：SDK `19.0.10+`（BoM `26.1.0+`）约每 30 秒批量发送，控制台通常几分钟内可见——“几分钟”不是严格实时 SLA，离线、初始化失败和服务端处理都会继续推迟。旧 SDK 约 36 小时延迟。
2. **告警门槛**：App start、custom trace、network 与 screen rendering 告警需要过去一小时至少 100 个样本，低流量版本“没有告警”不等于“没有问题”。
3. **BigQuery**：导出对象是 captured events（已被采集并接受的事件），首次启用传播最多 48 小时。它补分析能力，不取消端侧采样。

落地判断：高频轮询和图片请求不会保证逐条保留。小流量分阶段发布可能因样本不足看不出变化。看板结论要同时携带采样率与限流规则。排查采集是否生效时，可在测试构建临时设置 `firebase_performance_logcat_enabled=true` 看 Logcat 的 `FirebasePerformance` 日志，验证后移除。

<!-- 来源：04-reliability/02-stability-and-crash.md · Q4 -->

**Q7: [learning] Crash-Free Users 和 Sessions 如何区分？**

Crashlytics 官方《Understand crash-free metrics》把 user 定义为设备上的单个应用安装，把 session 定义为连续使用时段。两个指标只纳入 fatal 事件。Crash-Free Users 为观察期内未发生 fatal 的安装实例比例，Crash-Free Sessions 为未以 fatal 结束的会话比例。它们分别回答“用户观察期内是否遇到崩溃”与“一次会话能否完成”。

解读陷阱：

1. **实体定义**：一个人在两台设备安装应用计为两个 user。按业务账号去重的自建系统与 Crashlytics 的“用户”不是同一实体，不能互相比对。
2. **观察期**：观察期越长，同一实例遇到至少一次崩溃的机会越大，1 天与 28 天的数值不能直接比较。
3. **事件范围**：non-fatal（已捕获并主动上报的错误）与 ANR 过滤条件不进入 Crash-Free 图表，只看这张图会低估整体故障。
4. **会话边界**：Crashlytics 当前把冷启动视为新会话、应用进入后台至少 30 分钟后回前台也开始新会话。这是产品规则，自建指标可以采用别的边界，但要在名字中标明内部口径。
5. **公式不能改写**：Crash-Free Sessions 不能写成 `1 - 崩溃事件数 ÷ 会话数`——同一受影响会话内多条 fatal 记录只计一次。
6. **不能由 Play 阈值反推**：Play 全机型 user-perceived crash rate 阈值为 1.09%，但两边故障范围、用户定义与聚合方式均不同，`100% − 1.09%` 推不出 Crashlytics 的发布线。

假设两名用户各启动五次，仅一名用户的一次会话崩溃。在两人十次会话均纳入同一统计窗口时，无崩溃用户占 50%，无崩溃会话占 90%。

### 第三章 商业 APM 选型

**Q8: [learning] 商业 APM 选型应怎样做验收？**

用同一测试包、设备组和故障集做试点，再根据采集质量、成本和数据治理选型。

1. 制造可复现的卡顿、崩溃与网络失败，统计正确归因、漏报、重复和上报延迟，检查是否能追到具体构建。
2. 对比接入前后的启动分位数、内存、流量和包体，验证断网积压、限额、远程关闭和卸载后的表现。
3. 核查采集字段、授权、留存与删除能力，按真实采样率和日活估算费用。

## 第二章 卡顿与 Trace 监控工具

### 第一章 Matrix

**Q9: [learning] Matrix 2.1.0 插件为何不能用于 AGP 8+？**

AGP 8.0 删除了 Transform API，Matrix 2.1.0 构建插件仍继承 `Transform`，还依赖旧版扩展和内部任务。切换任务注入模式解决不了类加载和接口兼容问题。

1. 需要方法插桩时，可迁移到 Instrumentation API，验证过滤规则、方法 ID 分配和映射文件产出。
2. 独立使用运行时模块时，分别验证 hook 覆盖、原生库对齐和实际报告。构建插件不兼容不代表所有运行时模块都不可用。

### 第二章 TraceCanary

**Q10: [learning] Trace Canary 如何用映射文件还原方法树？**

构建期给选中方法分配 ID，运行时按进入、退出和相对时间重建嵌套关系，再把 ID 还原为方法签名。

1. `AppMethodBeat.i(id)` 和 `o(id)` 将记录写入环形缓冲区，按 Looper 消息的起止点截取分析窗口。
2. 按构建匹配 `methodMapping.txt`。映射结果若仍含混淆名，再用同次构建的 R8 mapping 还原。
3. 有卡顿事件却缺方法树时，先查插桩是否生效、记录是否被覆盖和映射是否匹配。

### 第三章 Btrace

**Q11: [learning] btrace 3.0 的 -sampleInterval 和 -m 分别是什么？**

btrace 3.0 已删除 2.0 的编译期全量插桩，改为 ShadowHook 与 JNI Hook 拦截一批高频或可能阻塞的 ART 路径（对象分配、JNI 调用、Monitor 锁、GC、`Object.wait()`、`Unsafe.park()`），Hook 点在目标线程上同步抓栈、只保存 `ArtMethod*` 与轻量信息——样本只在经过 Hook 点时产生。因此 `-sampleInterval`（默认 1,000,000 ns，即 1 ms）是同一线程两次同步抓栈之间的最小间隔，不会启动严格每 1 ms 唤醒的定时采样器。线程在两次 Hook 之间执行的短方法不会被记录，长期阻塞在未覆盖入口的线程也可能没有样本。最终 Perfetto 里的 slice 由样本与 Hook 上下文重建，不能当每个方法精确的 enter/exit 计时。

`-m` 的误解源于版本差异：它接收的是 ProGuard/R8 mapping（混淆名到原始名的映射，用于反混淆），不是 btrace 2.0 的方法 include/exclude 插桩表——3.0 已不存在那种配置。其他边界：`RheaTrace3.init()` 会直接跳过非主进程，官方 3.0 不能采集 remote 进程的 Service。冷启动采集靠 PC 端写入系统属性再重启应用。README 把 `perfetto` 模式的默认边界写成 Android 8.1，但实现按 `SDK_INT >= 28`（Android 9）选择，文档与实现冲突时应以所用 commit 的代码为准。btrace 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q10 -->

**Q12: [learning] 维护 btrace fork 要验收哪些兼容性？**

因为它 Hook 并解析 ART 私有实现且没有公开 ABI 承诺，预编译产物也不满足 16 KB 对齐。落到具体机制：核心方法采样解析旧的 `art::StackVisitor::WalkStack<CountTransitions::kNo>(bool)` C++ 符号。AAOS13 的 `art/runtime/stack.h` 中该成员模板已是"单模板参数 `CountTransitions` + bool 参数"的形态，材料称 Android 17 又给 `WalkStack` 增加了第二个模板参数、新旧 mangled symbol 不同——符号解析失败时 `StackVisitor::init()` 返回 false，方法采样整体失效。随包 `librheatrace.so` 与 `libc++_shared.so` 的 ELF LOAD 段对齐为 4 KB（`2^12`），不满足 16 KB 环境要求的 `2^14`。

结果上的陷阱：Android 17 设备上可能仍产出一份只有系统轨道的 `.pb`，文件存在不能证明方法采样成功。维护 fork 的验收至少包括：

1. 更新 `WalkStack` 的函数类型与 mangled symbol，并在量产 user/release 构建上验证（不能只在 AOSP 调试构建搜索同名函数）。
2. 用 NDK r28+ 重编 native 库，`mmap` 偏移改按运行时 page size（`getpagesize()`）计算，移除写死的 4 KB 常量。
3. 对最终 APK 执行 16 KB ELF 与 ZIP 对齐检查（`llvm-objdump -p ... | grep LOAD` 与 `zipalign -c -P 16 -v 4`）。
4. 以“采样记录数大于零、方法能正确符号化”为自动验收条件，解析失败要显式报错。
5. 量化开启/关闭采集时的启动、帧、CPU、内存与包体开销。

没有私有 ART Hook 维护能力时，替代方案是 Perfetto、`androidx.tracing`、simpleperf 或 Profiler。btrace 为第三方 SDK，未本地核对。ART 符号存在性按 AAOS13 核对。

### 第四章 BlockCanary

**Q13: [learning] BlockCanary 如何采样主线程卡顿？**

采样不是从 dispatch 开始就固定间隔抓栈：第一次 Printer 回调记录 wall time 与主线程 CPU time 并启动 sampler，首次采样被安排在 `threshold × 0.8` 时刻，之后按 dump interval（默认等于阈值）重复抓栈，dispatch 结束时按 wall time 判定是否超阈值。举例：阈值 1000 ms、自定义间隔 300 ms 时，一次持续 1200 ms 的 dispatch 只在约 800 ms 和 1100 ms 两个时间点采样——前 200 ms 的真实热点可能完全错过。若时间窗内没有栈样本，原实现不会生成 `BlockInfo`。

它测到的是一次 message dispatch 的 wall time，不包含消息在队列里的等待（delivery delay），也不覆盖输入处理、RenderThread、GPU 到 present 的完整帧流水线。采样栈只说明取样瞬间主线程所在位置——wall time 长而 thread CPU time 短时，要用 Perfetto 区分 Runnable 饥饿、Binder、锁等待或 I/O。

共享冲突与现代替代：BlockCanary 用公开的 `Looper.setMessageLogging()` 安装 Printer，而一个 Looper 只有一个 message logger 槽位（AAOS13 的 `Looper.mLogging` 为单字段），后安装的 SDK 会覆盖先安装者，BlockCanary 停止时还会把 logger 置 null——自研方案可装统一分发器转发回调，但无法阻止其他 SDK 后续覆盖。现代 Android 上帧体验交给 JankStats 与 FrameMetrics，系统已判定的 ANR 用 `ApplicationExitInfo` 与系统 trace，BlockCanary 只借鉴 Looper 长消息原理。BlockCanary 为第三方 SDK，未本地核对。

## 第三章 内存泄漏监控工具

### 第一章 LeakCanary

**Q14: [learning] LeakCanary 如何判定对象被保留？**

LeakCanary 2.14 用弱引用观察应当释放的对象，再用堆转储解释哪些强引用使其存活。

1. `ObjectWatcher` 默认延迟约 5 秒检查弱引用。仍未入引用队列的对象会被标记为保留候选。
2. 达到转储条件后触发 GC 并复查，仍满足条件才转储。Shark 从 GC Root 搜索引用路径，按泄漏签名聚类。
3. 暂未结束的动画或消息也会延长对象寿命。修复前先找路径上第一条超出预期生命周期的强引用。

<!-- 来源：05-observability/03-apm-platforms.md · Q13 -->

**Q15: [learning] LeakCanary 默认观察哪些对象？**

`AppWatcher.appDefaultWatchers()` 默认安装四组 watcher：Activity（`onDestroy()` 完成）、Fragment 与 ViewModel（`onDestroy()`、fragment view 的 `onDestroyView()`、`onCleared()`）、root view（从 WindowManager 脱离）、Service（`onDestroy()` 后 system_server 收到 `serviceDoneExecuting()`）。“默认观察 View”不能推广成“所有 detached View 都会被扫一遍”——Fragment view 来自 Fragment 生命周期，root view 来自对 WindowManager 根 View 的监听，普通子 View 没有统一生命周期，业务仍要在明确终点自行调用 `expectWeaklyReachable()`。

Service watcher 是重点，因为它依赖 framework 私有实现：反射 `ActivityThread.mH`、`mServices`、`Handler.mCallback`、`IActivityManagerSingleton` 并识别消息号 `STOP_SERVICE = 116`。AAOS13 源码中这些成员与消息号同样存在（`ActivityThread.java` 的 `mServices` 与 `H.STOP_SERVICE`、`Handler.java` 的 `mCallback`），但它们不属于公开 SDK 兼容契约——hidden API 策略、OEM 修改或平台演进都可能让反射失败，而 watcher 失败是静默的（记日志并放弃 Service 自动观察）。做法：测试包启动后检查 Logcat 是否出现 `Could not watch destroyed services`，关键 Service 在 `onDestroy()` 末尾再做一次业务侧观察。自定义观察放在不可逆的资源清理终点，不观察 Application、全局 cache 等设计上常驻的对象。LeakCanary 为第三方 SDK，未本地核对。反射目标存在性按 AAOS13 核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q14 -->

**Q16: [learning] LeakCanary 的 matcher 如何影响泄漏分类与测试？**

依据是 `ReferenceMatcher`：命中已知系统或第三方依赖引用模式的是 Library Leak（应用按正常 API 使用时仍受系统/依赖 bug 影响，修复权可能不在应用侧，但内存仍被占用），没有命中的按 Application Leak 报告——多数 suspect reference 可由应用控制。matcher 是“某条引用在指定版本与设备条件下如何分类”的规则，不删除 heap 中的对象，但会改变分类结果和路径搜索。

后果来自默认断言行为：instrumentation 测试的默认 reporter 只对 Application Leak 抛 `NoLeakAssertionFailedError`——如果把自家 singleton、listener 或 adapter 的泄漏挂成 Library Leak matcher，CI 会误判为通过，而泄漏继续占内存。例外规则因此要守纪律：matcher 精确到 class、field、依赖版本，不用宽泛包名前缀。description 关联上游 issue、内部 owner、加入日期与删除条件。升级 SDK 或 Android 版本后重跑一遍不带自定义 matcher 的对照测试，删除不再命中的规则。`@SkipLeakDetection` 也要写明原因并设到期检查。

对 Library Leak 本身的处置是按影响管理：记录 signature、系统版本、依赖版本与 retained size，查上游修复版本并用升级/降级对照验证。高流量页面或大 retained size 即使来自系统，也要评估生命周期顺序或隔离方案。CI 可以暂不为团队无法修复的问题失败，但要保留报告和趋势。LeakCanary 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q15 -->

**Q17: [learning] LeakCanary 的生产环境 heap 分析有哪些边界？**

官方要求 `leakcanary-android` 用于 debuggable 构建，非 debuggable 进程初始化默认抛错，以便尽早暴露误接入。完整能力的成本是结构性的：heap dump 会暂停被测进程并把当时 Java 堆写入文件，文件可能包含字符串、URL、token、业务对象，体积可达数十到数百 MB。Shark 分析还要消耗 CPU、内存、I/O 与电量。`stripHeapDump` 把 primitive array 内容归零，能降低字符串暴露，但不等于文件已匿名化。

线上路径的三个 artifact 边界不同：`leakcanary-object-watcher-android` 只提供候选计数（`retainedObjectCount`），没有引用链，5 秒观察窗口与生命周期噪声不能换算成线上泄漏发生率。`leakcanary-android-release` 提供生产环境 heap analysis API，但官方标为 experimental，触发、取消、脱敏、存储与上报都要自行设计。若确要上线，至少要有：服务端开关、低比例采样与单设备上限。只在后台或用户同意时触发。使用应用私有且不备份的临时目录、分析后删除 Hprof。优先上传分析结果而非原始 Hprof。dump 时长、失败率、文件大小超限时自动熔断停用。

因此默认策略应是分工：线上信号交给 KOOM、自研 APM 或 Android Vitals 回答“影响多大、在哪里发生”，LeakCanary 在可控的 Debug/QA 包里回答“哪条 Java 强引用需要修改”。LeakCanary 为第三方 SDK，未本地核对。

### 第二章 KOOM

**Q18: [learning] KOOM 的 Java、Native 与 Thread leak 模块分别检测什么？**

三个模块的判定口径不同：

1. **Java leak**：轮询主进程前台状态，命中 heap 使用率、线程数或 FD 数阈值后用 `fork()` 派生子进程生成 Hprof，再由 Shark 生成引用链 JSON。
2. **Native leak**：用 PLT hook 记录目标 `.so` 的活跃分配，与 `libmemunreachable` 的不可达内存结果求交集，产出候选。
3. **Thread leak**：只识别 joinable 线程已退出、但没有被 `pthread_detach` 或 `pthread_join` 回收的情况。运行中的匿名线程、无界线程池 worker 和长期 WAITING 的业务线程不属于它的判定对象，需要另一套观测。

门槛直接写在源码里（KOOM 为第三方 SDK，未本地核对。涉及的平台符号按 AAOS13 核对）：`DefaultInitTask` 与 `ForkJvmHeapDumper` 限 API 21–36，Android 17 / API 37 会被拒绝。native leak 限 API 24+ 且仅 arm64。thread leak 限 API 28–34 且仅 arm64。Maven Central 最新正式版 `2.2.2`（2024-04）不含上游后来合入的 Android 15 fast dump 与 16 KB 修改。因此 Android 17 项目不能把 `2.2.2` 当生产依赖，需要维护 fork 并逐符号验证。

fork 依赖的私有符号在平台侧确实存在：KOOM fast dump 解析 `libart.so` 的 `art::hprof::DumpHeap`、`art::ScopedSuspendAll`、`art::gc::ScopedGCCriticalSection` 等——AAOS13 的 `art/runtime/hprof/hprof.h`、`art/runtime/thread_list.h`、`art/runtime/gc/scoped_gc_critical_section.h` 中都能找到对应声明，native leak 依赖的 `libmemunreachable` 及其 `GetUnreachableMemoryString(bool, size_t)` 接口也在 `system/memory/libmemunreachable/` 中存在。但“源码里有”不构成应用可依赖的 ABI 承诺，平台版本升级需逐符号重新验证。

<!-- 来源：05-observability/03-apm-platforms.md · Q17 -->

**Q19: [learning] KOOM fork dump 会带来哪些资源与隐私风险？**

fork dump 的顺序是暂停 ART、调用 `fork()`、恢复父进程、由子进程写 Hprof。copy-on-write 让子进程创建时不复制整块堆，主进程停顿因此缩短。但父子进程随后修改的页面仍会各自增加物理内存，子进程还要消耗 CPU、文件 I/O 与磁盘——在可用内存已经很低的场景（正是触发 dump 的场景），诊断动作本身可能失败或加快进程退出。这是“降低停顿”与“消除资源风险”的区别，接入方要为 dump 失败、子进程被杀、磁盘不足设计降级。

触发与额度边界：`OOMMonitor` 只在主进程前台轮询（默认 15 秒），heap 使用率连续 3 次超过阈值（大堆 80%、中堆 85%、小堆 90%）或线程数超 750、FD 数超 1000 会触发 dump，heap 超 90% 或单间隔增长超 350000 KB 立即触发。每个进程生命周期最多自动 dump 一次，非 debug 构建还有“每版本 5 次、首个 15 天内”的额度。这些默认值是上游策略而非通用安全值，业务还要叠加远程开关、采样与冷却时间。

自动监控路径调用 `ForkJvmHeapDumper`，产出原始 Hprof——源码虽有 `ForkStripHeapDumper`，但自动监控不使用它。文件可能包含字符串、账号数据、图片字节与业务对象，生产环境应在设备内完成分析、只上传引用链 JSON 摘要。确需保留 Hprof 要单独授权并用私有目录、短保留期与加密传输。另一个坑是 `isSpaceEnough()` 只检查约 1.2 MB 可用空间，远低于真实 Hprof 需求，磁盘配额要自己算。KOOM 为第三方 SDK，未本地核对。

## 第四章 综合调试与开源 APM

### 第一章 DoKit

**Q20: [learning] DoKit 的网络故障与 Mock 模式是否会发送真实请求？**

因为它们的实现位置在 OkHttp network interceptor：`DokitWeakNetworkInterceptor` 的断网与超时模式都先执行 `chain.proceed(chain.request())` 让真实请求出网，真实请求成功后才丢弃响应内容、构造 HTTP 400 返回给应用（超时模式先 sleep 再发真实请求）。`DokitMockInterceptor` 同样先执行原请求，命中本地规则后再向 Mock 平台发第二个请求、用平台数据替换应用最终收到的响应。Mock 发生在真实请求之后，不是请求发出前的短路。

由此产生的风险是服务端状态已被改变而界面显示失败：支付、下单、创建、删除、上传、埋点等会改变服务端状态的接口绝对不能用这两个模式测试——用户看到失败后重试，还会再提交一次。另外若底层真实请求本身抛出异常，异常会直接向上返回，DoKit 不会生成 400，所以要验证 `IOException`、`UnknownHostException`、`SocketTimeoutException` 分支，必须用受控测试服务器、MockWebServer 或代理按目标异常构造真实失败。

适用范围因此收窄：断网/超时模式只用于安全、幂等的接口（幂等指同一请求重复执行不产生额外业务结果），观察 UI 收到 400 后的状态与重试入口。Mock 用于无副作用查询接口上的空列表、字段缺失、超大列表与错误码页面。限速模式适合观察大 Body 慢速读写下的 UI 表现。对状态修改接口，改用测试环境服务端 Mock 或依赖注入替换数据层。DoKit 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q19 -->

**Q21: [learning] DoKit 性能浮窗的数据为何只能作线索？**

浮窗适合选出值得复现的页面和操作。解释读数时先看它实际采集了什么。

1. FPS 统计 Choreographer 回调，主线程阻塞时计数窗口也会延后。实际呈现情况要看帧指标。
2. CPU 来自 top 输出并按核数换算，比较前要统一分母。PSS 只能反映采样时的内存占用。
3. 卡顿阈值是 200 ms，首次采栈约在 300 ms，较短事件可能漏报。Looper 只有一个日志 Printer，其他监控器覆盖它也会中断采集。

<!-- 来源：05-observability/03-apm-platforms.md · Q20 -->

**Q22: [learning] DoKit 3.7.11 接入与 Release 隔离如何验收？**

3.7.11 公开维护停在 2023 年，接入 API 37 工程前要先接受四条硬边界：其一，`dokitx-plugin` 在 `DoKitPlugin.kt` 里走 AGP 8.0 已移除的 Transform API（`registerTransform()`），AGP 8+ 不能加载，且它只按顶层 task 名判断 release 变体、聚合构建时可能误判。其二，运行时 `HandlerHooker` 反射 `ActivityThread.currentActivityThread`、`mH`、`Handler.mCallback`（AAOS13 源码同样存在这些成员，但无兼容承诺），并在 Android 12+ 跳过 SandHook 全局 hook（源码注明会崩溃）——hook 失败是静默的，只打日志。其三，库 manifest 声明 targetSdk 31 与悬浮窗、存储、电话、相机、前台服务等权限，合并进宿主后要按 target 37 重审（Android 14 起录屏前台服务需要 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 权限而库未声明）。其四，运行时默认 `ENABLE_UPLOAD=true` 会出站上传应用信息，必须显式 `disableUpload()` 并抓包核对测试包流量，可选模块 `dokitx-pthread-hook` 还传递 Matrix 2.0.2 的 4 KB 对齐 `.so`，不满足 16 KB。

Release 隔离分两层验收。依赖层：`dokitx-no-op` 只提供空实现 API，能降低误引用成本但不能阻止误加完整运行时，CI 要检查 `releaseRuntimeClasspath` 只允许 no-op。产物层：解开最终签名的 APK/AAB，确认没有 DoKit 类与面板资源、没有多余权限与宽路径 FileProvider、没有统计与健康检查出站请求、没有测试账号入口与调试 deep link——依赖声明只是证据之一，签名产物才是验收对象。DoKit 为第三方 SDK，未本地核对。

### 第二章 Measure APM

**Q23: [learning] Measure APM 的 Android 端能力有哪些版本边界？**

Measure Android 0.19.0 的采集能力取决于平台 API 和 SDK 实际注册的触发器。

1. `ProfilingManager` 从 API 35 提供，系统触发器从 API 36 提供。该版 SDK 只注册应用完全绘制与 ANR 两类触发器，出现 profile 附件不能证明支持 OOM 自动堆转储。
2. `app_exit: CRASH_NATIVE` 记录退出原因，不能据此认定 SDK 已采集 C/C++ 崩溃栈。
3. CPU 和内存定期采样可看趋势，定位方法热点或对象泄漏仍需对应的方法或堆分析证据。

### 第三章 Collie

**Q24: [learning] Collie 的性能监控实现有哪些口径陷阱？**

Collie 用很少的代码拼出第一批信号，但它的信号是 SDK 自定规则推断的近似值，不是系统定义的指标，反例集中在口径命名与实现方式两类：

- **FPS 按 60 Hz 假设**：把 dispatch 耗时按 16 ms 分桶、用 `cost / 16 - 1` 推掉帧数并把平均 FPS 封顶 60——在 90/120 Hz 与动态刷新率设备上系统性误差。
- **5 秒 dispatch 预警命名成 ANR**：Looper dispatch 超过 5 秒只是“单次主线程停顿”预警，系统 ANR 有 input、Broadcast、Service、Provider 等多类型且超时不统一，事件应命名 `main_dispatch_stall`。
- **启动与页面可见**：用透明 View 的 `onDraw()` 与 window focus 估算——`onDraw()` 只证明该 View 进入绘制，window focus 受启动窗口、弹窗与多窗口影响，都不能命名成系统 TTID/TTFD（TTFD 需要应用调用 `reportFullyDrawn()`）。
- **流量只有 RX**：只读 `TrafficStats.getUidRxBytes()`，没有 TX、URL、请求阶段与错误类型，同 UID 多进程共用计数。
- **泄漏检测主动制造内存压力**：Activity 销毁后放入 `WeakHashMap`，退后台时两次分配约 4 MiB 数组并请求 GC——GC 后仍存活只是“值得检查”的候选信号，主动分配与 GC 还会扰动被测应用。
- **无界队列**：部分事件经无容量上限的 `LinkedBlockingQueue` 转交，消费跟不上生产时把流量高峰转成内存增长——没有处理背压。

可借鉴的是“少量公开入口快速验证信号”的思路。采集器本身应按系统语义重写与命名。Collie 为第三方 SDK，未本地核对。

### 第四章 GodEye 与 Rabbit

**Q25: [learning] 迁移 AndroidGodEye、Rabbit 等旧 APM 应检查什么？**

四个维度决定“仓库里有这个功能”是否等于“能在现代工程里用”：信号语义（采到的是系统定义指标还是 SDK 自推近似值）、运行开销（是否在主线程反射、抓栈、主动 GC）、构建兼容性（Gradle 插件是否依赖已删除的 Transform API 或 AGP 内部类）、维护证据（固定 commit、compileSdk/targetSdk 与发布记录）。AndroidGodEye 的分层与浏览器看板值得借鉴但其构建链停在 AGP 3.2.1。Rabbit 的统一研发入口有价值，但它的插件直接调用 `registerTransform()` 与 `com.android.build.api.transform.*`——AGP 8.0 删除该 API 后没有兼容入口。

迁移映射按能力对号入座：

1. **固定 16 ms 的 FPS/掉帧** → JankStats 或 FrameMetrics，处理可变刷新率与回调复用。
2. **window focus 启动耗时** → `ApplicationStartInfo`（API 35+，AAOS13 无此 API）与应用主动调用 `reportFullyDrawn()`，区分 TTID 与 TTFD。
3. **5 秒 Looper "ANR"** → 命名为主线程 stall 并配 `ApplicationExitInfo`（API 30+，AAOS13 已核对该 API 与 reason 常量。API 34 新增 `REASON_PACKAGE_STATE_CHANGE/UPDATED` 不在 AAOS13，API 37 的 ANR warning 需用 `SDK_INT_FULL` 区分次版本）。
4. **UID RX 流量** → 网络层 interceptor，补 TX、阶段耗时与脱敏。
5. **主动 GC 的泄漏提示** → LeakCanary 对象可达性分析或受控 heap dump。
6. **旧 Transform 插桩** → Instrumentation API（逐类改写）或 ScopedArtifacts（需读全工程 class 时），回归插桩范围、增量构建与 R8 mapping 关联。

默认动作是阅读和移植需要的设计，而不是把旧 artifact 一次接入——旧项目没有现代验证报告时，接入决定必须由自己的回归测试支撑。以上项目均为第三方 SDK，未本地核对。
