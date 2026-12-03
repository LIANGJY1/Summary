# APM 选型与商业方案

> 合并 APM 工具选型、Firebase Performance 与商业 APM 方案。

## APM 工具选型

**Q1: [learning] 应用上线后的性能问题由哪四类工具能力分层处理？为什么客户端 APM、官方信号、线下诊断和 Benchmark 不能互相替代？**

四类能力按采集位置、运行阶段和证据深度互补：客户端 APM 覆盖大量真实设备但受权限与采样预算限制，官方信号口径稳定但服从版本与数据可见性限制，线下诊断证据深但只覆盖可复现场景，Benchmark 擅长改动前后对比但不能代表线上分布。选型的分类依据是这四项差异，不能按“都能看性能”合并。

1. **客户端 APM**：Matrix、KOOM、Measure、自研 SDK 等，运行在 Release 与灰度设备上，输出聚合指标、异常样本、堆栈与 trace。代价是包体、CPU/内存、hook 与插桩的兼容风险和上传平台建设。
2. **官方信号与 SDK**：Android vitals、JankStats、FrameMetrics、`ApplicationExitInfo`、`ProfilingManager`、Tracing，来自系统、Play 或应用进程，指标定义由平台固定。代价是最低 API 版本与回调开销限制。
3. **线下诊断**：Perfetto、Android Studio Profiler、simpleperf、LeakCanary 等，运行在 Debug/QA/实验室，输出完整 trace、调用栈与 heap。代价是需要设备、复现和人工分析。
4. **Benchmark/CI**：Macrobenchmark、Microbenchmark 等，输出可比较的耗时、帧与吞吐。代价是环境控制（编译模式、设备、温度）。

典型协作链路是：线上指标发现“哪个版本、页面、设备群在变差”并筛出样本，线下工具把一个样本展开到线程、调用栈与系统时间线定位原因，Benchmark 用同一实验验证修复，最后回到线上指标确认真实用户分布改善。两个常被忽略的边界：Android vitals 只覆盖 Play 认证设备上从 Play 安装且同意共享数据的用户。设备上的 Android 平台版本与应用内 APM SDK 版本要分别记录，升级 SDK 不会改变 framework 与内核实现，反之亦然。

**Q2: [learning] Matrix、KOOM、Booster、LeakCanary 这类三方库应该按什么维度选型？“README 写支持某 API 级别”能证明什么？**

选型维度是采集位置：它在哪个层面拿到信号，决定了能看到什么、风险在哪里。“支持 API 37”这类声明只证明框架维护者覆盖了其公开测试范围，不能推导出上层工具的某个具体能力在目标 ROM 上可用。

按采集位置分四类：

- **进程内探针**：Matrix、KOOM、LeakCanary、btrace 在 App 进程内拿方法、Looper、堆、线程、I/O 线索，看不到系统全局因果。
- **构建期改写**：Booster 与 Matrix 的 Gradle 插件在编译期检查或改写字节码，回答“代码里存在什么调用”，回答不了“线上执行了多少次、多慢”。
- **研发侧工具箱**：DoKit、BlockCanary 一类适合开发测试现场，不做生产采样与聚合。
- **可观测性平台**：Firebase Performance、Measure 负责上传、聚合与会话关联，不替代本地源码级定位。

版本声明要拆开读。Matrix 的 Gradle 插件 README 仍声明支持 AGP 3.5/4.0/4.1，而旧 Transform API 自 AGP 8.0 起已移除（材料口径），用 AGP 8/9 的项目要选已迁移的 fork 或自行迁移到 Instrumentation/Scoped Artifacts API。KOOM 的 Java 模块声明 API 21+，Native/Thread 模块限 API 24+ 与 arm64-v8a，其 fork dump（暂停 VM、fork 子进程 dump 后恢复父进程）把冻结缩到 20 ms 量级是项目测量结果而非设备保证。KOOM Native 用“分配元数据 + 保守扫描”找不可达分配块，漏报由形似指针的值造成，它不能替代检测越界和 use-after-free 的 ASan/HWASan。组合使用还要防四件事：开销叠加（探针、Hook、unwind、dump 各自耗资源）、Hook 链冲突（两个库改写同一符号时链顺序与递归保护互相破坏）、数据缺共同主键（session 与时间源不统一就无法关联）、监控不可关闭。接入前把远程开关、采样率和失败降级写进清单，用目标低端机实测开销，不引用上游百分比。

## Firebase Performance

**Q3: [learning] Firebase Performance 的 _app_start 从什么时刻计到什么时刻？为什么它不能当进程启动或首屏完整耗时用？**

`_app_start` 的起点是 Firebase 首个类的早期 class-load（类加载）近似时间，终点是第一个 Activity 的 `onResume()`。SDK 内部把这条 trace 记为 `_as`，计时使用单调时钟 `elapsedRealtime`（按设备启动后经过时间递增，不受修改系统时间影响）。它是“SDK 可见的启动区间”，不是进程启动或首屏耗时。

它漏掉的时间有两段：Firebase 初始化之前的全部进程时间（从 Zygote fork 到 SDK 早期初始化之间的工作）没有进入起点。第一帧和首屏内容可用也不在终点里——`onResume()` 之后页面可能还在加载数据。两个版本相关的边界：API 24 起源码会读取 `Process.getStartElapsedRealtime()`（AAOS13 的 `Process.java` 中存在该 API），但它只用于实验性 TTID trace 和 `process start → class load` 子区间，不是稳定 `_app_start` 的起点。SDK 会过滤后台触发的进程启动，`22.0.6` 起在 Android 14+ 通过 `ActivityManager.getMyMemoryState()`（AAOS13 同样存在）判断只有前台重要性才生成 `_app_start`。

因此 `_app_start` 适合比较版本趋势，不能回答“首屏何时可交互”。若启动完成的定义是骨架绘制、首批数据展示或可交互，需要另建 custom trace 覆盖该区间，并用 Macrobenchmark 或 Perfetto 校验各阶段。

<!-- 来源：05-observability/03-apm-platforms.md · Q3 -->

**Q4: [learning] Firebase 自动 screen trace 的 slow/frozen frame 阈值和汇总口径是什么？为什么 120 Hz 设备上的卡顿可能被低估？**

自动 screen trace 的单帧分类是固定 60 Hz 阈值：slow frame 耗时大于 16 ms，frozen frame 大于 700 ms（SDK `22.0.6` 的常量）。控制台的汇总百分比也不是“慢帧数除以总帧数”，而是 screen instance 占比——slow frame 超过该 screen instance 总帧数 50% 的 screen instance 占比，frozen frame 超过 0.1% 的占比。screen instance 指一次 Activity 或 Fragment 展示区间，不是一帧。

高刷新率设备被低估的原因在阈值本身：60 Hz 的刷新周期约 16.67 ms，90/120 Hz 缩短为约 11.11/8.33 ms。一帧即使错过了设备的真实刷新周期，也可能没有超过 16 ms，于是不被计入 slow frame。官方文档明确这是固定 60 Hz 口径，发布前应在真实 90/120 Hz 设备上评估偏差。

采集方式上还有两个边界：Activity 的窗口是 `onActivityStarted()` 到 `onActivityStopped()`，Fragment（SDK 20.1.0+）是 `onFragmentResumed()` 到 `onFragmentPaused()`，Fragment 不独立读取一条 FrameMetrics 流，而是从宿主 Activity 的 `Window` 收集后按生命周期区间取差值——Fragment 重叠或单 Activity + Compose 导航会让页面级结果难解释。自动 screen trace 不能附加 custom metric 与 attribute，需要按 route、滚动阶段归因时应改用 JankStats 记录状态。

<!-- 来源：05-observability/03-apm-platforms.md · Q4 -->

**Q5: [learning] 接入 Firebase Performance 时，为什么关掉运行时采集仍可能继续执行构建期插桩？两套开关分别怎么配？**

构建期与运行期是两套独立开关：Gradle 插件在构建期对受支持的网络库和 `@AddTrace` 做字节码插桩，运行时 SDK 在进程中记录、采样、暂存并上传——只关闭其中一套，另一套照常工作。经常出现的误会是用 Manifest 元数据关了采集，却让 debug 构建继续插桩。

- **构建期插桩**：`FirebasePerfExtension.setInstrumentationEnabled(false)` 关闭指定 variant（如 debug）的自动网络与 `@AddTrace` 插桩。Gradle property `firebasePerformanceInstrumentationEnabled=false` 对整次构建全局关闭，适合 CI 参数。
- **运行期采集**：Manifest 元数据 `firebase_performance_collection_enabled=false` 使应用默认不采集，之后可调 `setPerformanceCollectionEnabled(true)` 动态开启（例如用户同意隐私政策后）。`firebase_performance_collection_deactivated=true` 强制停用并覆盖 enabled，只有删除该元数据并重新发版才能恢复。

若只想停止采集与上传，无需关闭插桩。若 debug variant 不想携带插桩产物，才需要前者。多进程应用还有一条官方边界：只支持主进程中的 Performance Monitoring，独立 `:remote`、`:push` 等远程进程不会自动获得同等采集能力，需要观察这些进程时仍要保留应用自己的监控。接入清单还应覆盖插件分工——`com.google.gms.google-services` 处理 `google-services.json`，BoM 只管理 Firebase 库版本、不管理 Gradle plugin 版本。

<!-- 来源：05-observability/03-apm-platforms.md · Q5 -->

**Q6: [learning] Firebase Performance 记录到的事件为什么不一定出现在控制台？采样、限流、时效与告警门槛各怎么影响解读？**

端侧采样、设备限流、批量上传和服务端处理都会减少最终样本，控制台分布只代表“被捕获并被接受的事件”。官方 troubleshooting 的限流口径是：code trace 与 network request trace 合计每台设备每 10 分钟最多发送 300 个事件。SDK 还会通过 Remote Config 获取动态采样率随机选择设备。启用 BigQuery 集成会提高 network trace 上限，但仍不是全量。

各环节的口径：

1. **时效：**SDK `19.0.10+`（BoM `26.1.0+`）约每 30 秒批量发送，控制台通常几分钟内可见——“几分钟”不是严格实时 SLA，离线、初始化失败和服务端处理都会继续推迟。旧 SDK 约 36 小时延迟。
2. **告警门槛：**App start、custom trace、network 与 screen rendering 告警需要过去一小时至少 100 个样本，低流量版本“没有告警”不等于“没有问题”。
3. **BigQuery：**导出对象是 captured events（已被采集并接受的事件），首次启用传播最多 48 小时。它补分析能力，不取消端侧采样。

落地判断：高频轮询和图片请求不会保证逐条保留。小流量分阶段发布可能因样本不足看不出变化。看板结论要同时携带采样率与限流规则。排查采集是否生效时，可在测试构建临时设置 `firebase_performance_logcat_enabled=true` 看 Logcat 的 `FirebasePerformance` 日志，验证后移除。

<!-- 来源：04-reliability/02-stability-and-crash.md · Q4 -->

**Q7: [learning] Crashlytics 的 Crash-Free Users 与 Crash-Free Sessions 怎么定义？解读时有哪些陷阱？**

Crashlytics 官方《Understand crash-free metrics》把 user 定义为设备上的单个应用安装，把 session 定义为连续使用时段；两个指标只纳入 fatal 事件。Crash-Free Users 为观察期内未发生 fatal 的安装实例比例，Crash-Free Sessions 为未以 fatal 结束的会话比例。它们分别回答“用户观察期内是否遇到崩溃”与“一次会话能否完成”。

解读陷阱：

1. **实体定义**：一个人在两台设备安装应用计为两个 user。按业务账号去重的自建系统与 Crashlytics 的“用户”不是同一实体，不能互相比对。
2. **观察期**：观察期越长，同一实例遇到至少一次崩溃的机会越大，1 天与 28 天的数值不能直接比较。
3. **事件范围**：non-fatal（已捕获并主动上报的错误）与 ANR 过滤条件不进入 Crash-Free 图表，只看这张图会低估整体故障。
4. **会话边界**：Crashlytics 当前把冷启动视为新会话、应用进入后台至少 30 分钟后回前台也开始新会话。这是产品规则，自建指标可以采用别的边界，但要在名字中标明内部口径。
5. **公式不能改写**：Crash-Free Sessions 不能写成 `1 - 崩溃事件数 ÷ 会话数`——同一受影响会话内多条 fatal 记录只计一次。
6. **不能由 Play 阈值反推**：Play 全机型 user-perceived crash rate 阈值为 1.09%，但两边故障范围、用户定义与聚合方式均不同，`100% − 1.09%` 推不出 Crashlytics 的发布线。

## 商业 APM 选型

**Q8: [learning] 选型 Sentry、APMPlus、Bugly 这类商业 APM 时，为什么功能清单不足以形成验收结论？以 Sentry 的 UI profiling 为例说明版本分支风险。**

商业平台的能力随版本、合同与部署形态变化，同一产品不同制品线的边界也不同——功能清单是供应商承诺，验收要用项目实际拿到的 artifact 和构造样本做 PoC。通用评审维度至少包括：SDK 覆盖（Android 版本、targetSdk、ABI、主流网络库）、SDK 自身开销（crash、启动、线程、包体）、符号化与样本还原率、远程采样与 kill switch、数据所有权与删除 SLA、16 KB ELF/ZIP 对齐、退出导出成本。

Sentry 的 UI profiling 说明了版本分支的必要性：SDK `8.51.0` 起按系统版本走两条路径——Android 15（API 35）及以上调用系统 `ProfilingManager`，结果是 Perfetto trace，但系统对请求限流、不保证每次都有 profile、且该后端不支持 app-start profiling。API 34 及以下回退到 legacy ART runtime tracer，存在 Sentry 文档列出的 runtime crash 风险。若 API 34 及以下新增 crash 集中在 `libart.so`、`art::Trace::StopTracing` 附近，应先关闭 legacy profiling 或降低采样率再分组复现，不能全部归因给业务 native 代码。Session Replay 默认遮盖文本与图片也不等于满足合规——PixelCopy 策略与 View hierarchy 时序不一致时可能错位，涉及支付、身份的页面要逐屏检查录制结果。

Bugly 的教训是制品线要拆开：普通版 Android changelog 停在 `3.4.4`（2021 年），不能推断 Pro `4.4.x` 的能力。Pro 的 Maven 最新是 `4.4.7.16` 而公开 changelog 只到 `4.4.7.8`，这之间的版本不能按号猜行为。crash、ANR、OOM 默认 100% 上报且不支持采样，其他监控项才支持采样，直接影响事件费用与流量估算。16 KB 适配必须使用 `com.tencent.bugly_16kb` 的 groupId，只升版本号不换 groupId 不算选择了 16 KB 制品。APMPlus 则要核对国内与海外制品的上报地域差异，PoC 设备需加入白名单强制进入采集，否则“没有数据”可能只是没命中采样。以上均为第三方商业 SDK，未本地核对。
