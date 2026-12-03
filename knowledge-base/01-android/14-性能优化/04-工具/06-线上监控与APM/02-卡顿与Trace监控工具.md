# 卡顿与 Trace 监控工具

> 合并 Matrix、TraceCanary、Btrace 与 BlockCanary。

## Matrix

**Q1: [learning] Matrix 2.1.0 的 Gradle 插件为什么在 AGP 8+ 工程无法工作？评估 Matrix 时运行时模块和构建插件为什么要拆开？**

AGP 8.0 删除了整个 `com.android.build.api.transform` 包，而 Matrix 2.1.0 的构建插件仍继承 `Transform`、把 `android` extension 强转为旧 `AppExtension`，并依赖 `BaseVariant`、`DexArchiveBuilderTask` 等未承诺兼容的内部 API——切换到 task injection 也不足以支持 AGP 8，官方仓库没有迁移到新 Instrumentation API 的实现。官方 README 只声明插件可配合 AGP 3.5.0/4.0.0/4.1.0。Maven Central 的 `matrix-android-lib` 最新正式版停在 2.1.0（2023-03），公开维护明显放缓。

运行时模块与构建插件拆开评估的原因是它们的风险面不同：IO Canary、Resource Canary 等运行时模块不经过 Transform，可以在现代工程中单独引入，但要逐项核对——IO Canary 通过 PLT hook 代理指定 Java 运行库的 `open/read/write/close` 且只在主线程进入收集器，覆盖范围小于“全进程 I/O 审计”。Resource Canary 以 Activity 弱引用重检为中心，Fragment/View 引用要靠 LeakCanary 补足。所有带 native 代码的模块都要检查 2023 年预编译 `.so` 的 16 KB ELF 对齐。构建插件则要自行移植到 Instrumentation API 或采用持续维护的 fork，移植时必须保留类过滤、方法 ID 分配与 `methodMapping.txt` 的写入语义——方法 ID 不天然跨构建稳定，未正确使用 `baseMethodMapFile` 时同一方法下次构建可能换 ID。

运行时接入顺序本身简单但有序：`Matrix.Builder` 上 `plugin()` 注册插件、`pluginListener()` 接收 `Issue`，`Matrix.init()` 安装进程内单例后 `startAllPlugins()`。未注册的插件实例不会进入插件集合，`getPluginByClass()` 也找不到它。多进程应用不要在每个进程照搬同一配置，还要分别记录“未安装、安装失败、已停止”三种状态。Matrix 为第三方 SDK，未本地核对。

## TraceCanary

**Q2: [learning] Trace Canary 的方法调用树报告依赖哪两份映射文件？插桩失效时报告会出现什么“假象”？**

依赖两份职责不同的文件：构建期 `MethodCollector` 为选中方法分配整数 ID 并写出 `methodMapping.txt`（方法 ID 到方法签名的映射），服务端还需要 R8 mapping（混淆前后名称映射）才能还原最终符号。缺任一份，整数方法栈就还原不成可读调用树。mapping 与 APK 构建不匹配时会还原成错误的方法名。

运行时机制是：修改后的字节码在方法进入和退出处调用 `AppMethodBeat.i(id)` / `AppMethodBeat.o(id)`，`AppMethodBeat` 用 ring buffer 记录 ID、进出标志与相对时间。主线程 Looper 每次 dispatch 消息的开始与结束界定一条消息的分析窗口，超时窗口内整理出调用树、耗时与场景再经 `PluginListener.onReportIssue(Issue)` 上报。这里有两个必须知道的假象：其一是插桩器失效后，Looper/FPS 信号可能仍然存在而方法树缺失——不能据此下结论“主线程没有执行过业务方法”。其二是没有保存与该构建一一对应的 `methodMapping.txt` 时，服务端会把整数栈还原成不可靠的名称。

使用边界：阈值应按场景配置（卡顿窗口、冷启动、FPS 分桶使用不同信号），没有通用固定毫秒数。方法插桩无法替代逐帧指标——jank 判定与界面状态交给 JankStats/FrameMetrics，调度、锁、Binder 等系统原因转到 Perfetto。CI 中应让插桩失败显式使构建失败，而不是静默发布空方法栈。Trace Canary 为第三方 SDK，未本地核对。

## Btrace

**Q3: [learning] btrace 3.0 用“运行时 Hook + 同步抓栈”采集方法栈——为什么调小 -sampleInterval 也不能保证固定周期采样？-m 参数最常见的误解是什么？**

btrace 3.0 已删除 2.0 的编译期全量插桩，改为 ShadowHook 与 JNI Hook 拦截一批高频或可能阻塞的 ART 路径（对象分配、JNI 调用、Monitor 锁、GC、`Object.wait()`、`Unsafe.park()`），Hook 点在目标线程上同步抓栈、只保存 `ArtMethod*` 与轻量信息——样本只在经过 Hook 点时产生。因此 `-sampleInterval`（默认 1,000,000 ns，即 1 ms）是同一线程两次同步抓栈之间的最小间隔，不会启动严格每 1 ms 唤醒的定时采样器。线程在两次 Hook 之间执行的短方法不会被记录，长期阻塞在未覆盖入口的线程也可能没有样本。最终 Perfetto 里的 slice 由样本与 Hook 上下文重建，不能当每个方法精确的 enter/exit 计时。

`-m` 的误解源于版本差异：它接收的是 ProGuard/R8 mapping（混淆名到原始名的映射，用于反混淆），不是 btrace 2.0 的方法 include/exclude 插桩表——3.0 已不存在那种配置。其他边界：`RheaTrace3.init()` 会直接跳过非主进程，官方 3.0 不能采集 remote 进程的 Service。冷启动采集靠 PC 端写入系统属性再重启应用。README 把 `perfetto` 模式的默认边界写成 Android 8.1，但实现按 `SDK_INT >= 28`（Android 9）选择，文档与实现冲突时应以所用 commit 的代码为准。btrace 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q10 -->

**Q4: [learning] btrace 的开源 Android 产物为什么不能直接接入 Android 17 / API 37 生产项目？维护 source fork 至少要验收什么？**

因为它 Hook 并解析 ART 私有实现且没有公开 ABI 承诺，预编译产物也不满足 16 KB 对齐。落到具体机制：核心方法采样解析旧的 `art::StackVisitor::WalkStack<CountTransitions::kNo>(bool)` C++ 符号。AAOS13 的 `art/runtime/stack.h` 中该成员模板已是"单模板参数 `CountTransitions` + bool 参数"的形态，材料称 Android 17 又给 `WalkStack` 增加了第二个模板参数、新旧 mangled symbol 不同——符号解析失败时 `StackVisitor::init()` 返回 false，方法采样整体失效。随包 `librheatrace.so` 与 `libc++_shared.so` 的 ELF LOAD 段对齐为 4 KB（`212`），不满足 16 KB 环境要求的 `214`。

结果上的陷阱：Android 17 设备上可能仍产出一份只有系统轨道的 `.pb`，文件存在不能证明方法采样成功。维护 fork 的验收至少包括：

1. 更新 `WalkStack` 的函数类型与 mangled symbol，并在量产 user/release 构建上验证（不能只在 AOSP 调试构建搜索同名函数）。
2. 用 NDK r28+ 重编 native 库，`mmap` 偏移改按运行时 page size（`getpagesize()`）计算，移除写死的 4 KB 常量。
3. 对最终 APK 执行 16 KB ELF 与 ZIP 对齐检查（`llvm-objdump -p ... | grep LOAD` 与 `zipalign -c -P 16 -v 4`）。
4. 以“采样记录数大于零、方法能正确符号化”为自动验收条件，解析失败要显式报错。
5. 量化开启/关闭采集时的启动、帧、CPU、内存与包体开销。

没有私有 ART Hook 维护能力时，替代方案是 Perfetto、`androidx.tracing`、simpleperf 或 Profiler。btrace 为第三方 SDK，未本地核对。ART 符号存在性按 AAOS13 核对。

## BlockCanary

**Q5: [learning] BlockCanary 检测主线程卡顿的采样窗口是怎么安排的？为什么阈值内前段的热点可能完全错过？**

采样不是从 dispatch 开始就固定间隔抓栈：第一次 Printer 回调记录 wall time 与主线程 CPU time 并启动 sampler，首次采样被安排在 `threshold × 0.8` 时刻，之后按 dump interval（默认等于阈值）重复抓栈，dispatch 结束时按 wall time 判定是否超阈值。举例：阈值 1000 ms、自定义间隔 300 ms 时，一次持续 1200 ms 的 dispatch 只在约 800 ms 和 1100 ms 两个时间点采样——前 200 ms 的真实热点可能完全错过。若时间窗内没有栈样本，原实现不会生成 `BlockInfo`。

它测到的是一次 message dispatch 的 wall time，不包含消息在队列里的等待（delivery delay），也不覆盖输入处理、RenderThread、GPU 到 present 的完整帧流水线。采样栈只说明取样瞬间主线程所在位置——wall time 长而 thread CPU time 短时，要用 Perfetto 区分 Runnable 饥饿、Binder、锁等待或 I/O。

共享冲突与现代替代：BlockCanary 用公开的 `Looper.setMessageLogging()` 安装 Printer，而一个 Looper 只有一个 message logger 槽位（AAOS13 的 `Looper.mLogging` 为单字段），后安装的 SDK 会覆盖先安装者，BlockCanary 停止时还会把 logger 置 null——自研方案可装统一分发器转发回调，但无法阻止其他 SDK 后续覆盖。现代 Android 上帧体验交给 JankStats 与 FrameMetrics，系统已判定的 ANR 用 `ApplicationExitInfo` 与系统 trace，BlockCanary 只借鉴 Looper 长消息原理。BlockCanary 为第三方 SDK，未本地核对。
