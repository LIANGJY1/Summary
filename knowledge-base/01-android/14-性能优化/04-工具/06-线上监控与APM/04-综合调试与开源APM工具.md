# 综合调试与开源 APM 工具

> 合并 DoKit、Measure APM、Collie 与 GodEye/Rabbit。

## DoKit

**Q1: [learning] DoKit 的“断网”“超时”与 Mock 模式为什么都会先发出真实请求？哪些接口绝对不能用它们测试？**

因为它们的实现位置在 OkHttp network interceptor：`DokitWeakNetworkInterceptor` 的断网与超时模式都先执行 `chain.proceed(chain.request())` 让真实请求出网，真实请求成功后才丢弃响应内容、构造 HTTP 400 返回给应用（超时模式先 sleep 再发真实请求）。`DokitMockInterceptor` 同样先执行原请求，命中本地规则后再向 Mock 平台发第二个请求、用平台数据替换应用最终收到的响应。Mock 发生在真实请求之后，不是请求发出前的短路。

由此产生的风险是服务端状态已被改变而界面显示失败：支付、下单、创建、删除、上传、埋点等会改变服务端状态的接口绝对不能用这两个模式测试——用户看到失败后重试，还会再提交一次。另外若底层真实请求本身抛出异常，异常会直接向上返回，DoKit 不会生成 400，所以要验证 `IOException`、`UnknownHostException`、`SocketTimeoutException` 分支，必须用受控测试服务器、MockWebServer 或代理按目标异常构造真实失败。

适用范围因此收窄：断网/超时模式只用于安全、幂等的接口（幂等指同一请求重复执行不产生额外业务结果），观察 UI 收到 400 后的状态与重试入口。Mock 用于无副作用查询接口上的空列表、字段缺失、超大列表与错误码页面。限速模式适合观察大 Body 慢速读写下的 UI 表现。对状态修改接口，改用测试环境服务端 Mock 或依赖注入替换数据层。DoKit 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q19 -->

**Q2: [learning] DoKit 性能浮窗的 FPS、CPU、内存、卡顿读数各来自什么数据源？为什么浮窗数值不能当版本级性能结论？**

四个读数的来源与缺陷各不相同，共同点是“线索级精度”：FPS 统计的是每秒收到的 `Choreographer.FrameCallback` 回调数，主线程上的 Handler 任务每 1000 ms 读取并清零计数，上限取屏幕刷新率——而统计任务也在主线程，主线程堵塞时“一秒窗口”会延后且代码不按真实经过时间归一化，内置健康体检路径还会把上限压到 60，丢失高刷信息。CPU 每 500 ms 执行一次 `top -n 1` 再把 `%CPU` 除以核数，`top` 输出格式不属于 SDK 兼容契约且算法与其他工具未必一致。内存每 500 ms 读 `Debug.getMemoryInfo()` 的 totalPss，PSS 是采样时刻的驻留值，不指向具体对象。卡顿监控阈值固定 200 ms、堆栈从 300 ms 后开始按 300 ms 间隔采样——200–300 ms 已越阈值但没采到栈的事件会被丢弃，一份堆栈只代表某个采样时刻。

卡顿模块还有一个结构性冲突：它依赖 `Looper.setMessageLogging()`，而一个 Looper 只有一个 `mLogging` Printer 槽位（AAOS13 的 `Looper.java` 同为单字段）。DoKit 的卡顿与 TimeCounter 模块会互相停用、停止时把 logger 置 null，应用内其他使用同一接口的监控器也会被覆盖——现场没有记录不能证明没有卡顿。

所以浮窗的用途是发现“哪个页面、哪个操作值得继续查”。版本级帧结论用 JankStats/FrameMetrics，启动与交互结论用 Macrobenchmark，网络阶段拆分用 OkHttp `EventListener` 或系统 trace。DoKit 为第三方 SDK，未本地核对。

<!-- 来源：05-observability/03-apm-platforms.md · Q20 -->

**Q3: [learning] 在 API 37 工程里接入 DoKit 3.7.11 有哪些硬边界？Release 隔离最终以什么为准？**

3.7.11 公开维护停在 2023 年，接入 API 37 工程前要先接受四条硬边界：其一，`dokitx-plugin` 在 `DoKitPlugin.kt` 里走 AGP 8.0 已移除的 Transform API（`registerTransform()`），AGP 8+ 不能加载，且它只按顶层 task 名判断 release 变体、聚合构建时可能误判。其二，运行时 `HandlerHooker` 反射 `ActivityThread.currentActivityThread`、`mH`、`Handler.mCallback`（AAOS13 源码同样存在这些成员，但无兼容承诺），并在 Android 12+ 跳过 SandHook 全局 hook（源码注明会崩溃）——hook 失败是静默的，只打日志。其三，库 manifest 声明 targetSdk 31 与悬浮窗、存储、电话、相机、前台服务等权限，合并进宿主后要按 target 37 重审（Android 14 起录屏前台服务需要 `FOREGROUND_SERVICE_MEDIA_PROJECTION` 权限而库未声明）。其四，运行时默认 `ENABLE_UPLOAD=true` 会出站上传应用信息，必须显式 `disableUpload()` 并抓包核对测试包流量，可选模块 `dokitx-pthread-hook` 还传递 Matrix 2.0.2 的 4 KB 对齐 `.so`，不满足 16 KB。

Release 隔离分两层验收。依赖层：`dokitx-no-op` 只提供空实现 API，能降低误引用成本但不能阻止误加完整运行时，CI 要检查 `releaseRuntimeClasspath` 只允许 no-op。产物层：解开最终签名的 APK/AAB，确认没有 DoKit 类与面板资源、没有多余权限与宽路径 FileProvider、没有统计与健康检查出站请求、没有测试账号入口与调试 deep link——依赖声明只是证据之一，签名产物才是验收对象。DoKit 为第三方 SDK，未本地核对。

## Measure APM

**Q4: [learning] Measure APM 在 Android 17 上支持 OOM 自动 heap dump 吗？它的会话与采集模型有哪些边界？**

不支持。稳定版 `0.19.0` 仍以 compileSdk 36 构建，`ProfileCollector` 只注册 `TRIGGER_TYPE_APP_FULLY_DRAWN` 与 `TRIGGER_TYPE_ANR` 两种 `ProfilingTrigger`。Android 17 新增的 OOM、冷启动等 trigger 尚未接入 SDK，看板出现 `profile` 附件不能宣传为“已支持 OOM 自动 heap dump”。平台侧背景：`ProfilingManager` 是 API 35 引入、trigger 从 API 36 起可注册，AAOS13（API 33）的源码树中不存在这套 API。

其他能力边界：Android 端尚无 C/C++ native crash 上报——`app_exit: CRASH_NATIVE` 只是退出原因分类，不代表具备 native 崩溃堆栈采集。ANR 由 native `SIGQUIT` 处理器把信号让渡回 ART Signal Catcher 采集，保存主线程栈和有上限的其他线程栈（`MAX_THREADS_IN_EXCEPTION = 16`）。session 在应用后台超过 30 秒后再回前台即新开。CPU/内存默认 5 秒采样是曲线不是火焰图，上涨不能直接判泄漏。span 名称上限 64 字符，动态值放受控属性，`traceparent`（W3C Trace Context）可把移动 span 关联到服务端 trace。事件先写本地 SQLite（默认 50 MB 上限）再批量上传，远端 Adaptive Capture 修改后通常到下一次启动才生效。数据面是完整平台：self-host 由 ClickHouse、PostgreSQL、MinIO、Apache Iggy 等服务组成，需要持续运维。Measure 为第三方开源 SDK，未本地核对。

## Collie

**Q5: [learning] Collie 的 FPS、"ANR"、启动与泄漏监控里有哪些口径陷阱？为什么这些实现只能当反例教学？**

Collie 用很少的代码拼出第一批信号，但它的信号是 SDK 自定规则推断的近似值，不是系统定义的指标，反例集中在口径命名与实现方式两类：

- **FPS 按 60 Hz 假设**：把 dispatch 耗时按 16 ms 分桶、用 `cost / 16 - 1` 推掉帧数并把平均 FPS 封顶 60——在 90/120 Hz 与动态刷新率设备上系统性误差。
- **5 秒 dispatch 预警命名成 ANR**：Looper dispatch 超过 5 秒只是“单次主线程停顿”预警，系统 ANR 有 input、Broadcast、Service、Provider 等多类型且超时不统一，事件应命名 `main_dispatch_stall`。
- **启动与页面可见**：用透明 View 的 `onDraw()` 与 window focus 估算——`onDraw()` 只证明该 View 进入绘制，window focus 受启动窗口、弹窗与多窗口影响，都不能命名成系统 TTID/TTFD（TTFD 需要应用调用 `reportFullyDrawn()`）。
- **流量只有 RX**：只读 `TrafficStats.getUidRxBytes()`，没有 TX、URL、请求阶段与错误类型，同 UID 多进程共用计数。
- **泄漏检测主动制造内存压力**：Activity 销毁后放入 `WeakHashMap`，退后台时两次分配约 4 MiB 数组并请求 GC——GC 后仍存活只是“值得检查”的候选信号，主动分配与 GC 还会扰动被测应用。
- **无界队列**：部分事件经无容量上限的 `LinkedBlockingQueue` 转交，消费跟不上生产时把流量高峰转成内存增长——没有处理背压。

可借鉴的是“少量公开入口快速验证信号”的思路。采集器本身应按系统语义重写与命名。Collie 为第三方 SDK，未本地核对。

## GodEye 与 Rabbit

**Q6: [learning] 评估 AndroidGodEye、Rabbit 这类历史开源 APM 要看哪四个维度？把它们的旧能力迁到现代 Android 时怎么映射？**

四个维度决定“仓库里有这个功能”是否等于“能在现代工程里用”：信号语义（采到的是系统定义指标还是 SDK 自推近似值）、运行开销（是否在主线程反射、抓栈、主动 GC）、构建兼容性（Gradle 插件是否依赖已删除的 Transform API 或 AGP 内部类）、维护证据（固定 commit、compileSdk/targetSdk 与发布记录）。AndroidGodEye 的分层与浏览器看板值得借鉴但其构建链停在 AGP 3.2.1。Rabbit 的统一研发入口有价值，但它的插件直接调用 `registerTransform()` 与 `com.android.build.api.transform.*`——AGP 8.0 删除该 API 后没有兼容入口。

迁移映射按能力对号入座：

1. **固定 16 ms 的 FPS/掉帧** → JankStats 或 FrameMetrics，处理可变刷新率与回调复用。
2. **window focus 启动耗时** → `ApplicationStartInfo`（API 35+，AAOS13 无此 API）与应用主动调用 `reportFullyDrawn()`，区分 TTID 与 TTFD。
3. **5 秒 Looper "ANR"** → 命名为主线程 stall 并配 `ApplicationExitInfo`（API 30+，AAOS13 已核对该 API 与 reason 常量。API 34 新增 `REASON_PACKAGE_STATE_CHANGE/UPDATED` 不在 AAOS13，API 37 的 ANR warning 需用 `SDK_INT_FULL` 区分次版本）。
4. **UID RX 流量** → 网络层 interceptor，补 TX、阶段耗时与脱敏。
5. **主动 GC 的泄漏提示** → LeakCanary 对象可达性分析或受控 heap dump。
6. **旧 Transform 插桩** → Instrumentation API（逐类改写）或 ScopedArtifacts（需读全工程 class 时），回归插桩范围、增量构建与 R8 mapping 关联。

默认动作是阅读和移植需要的设计，而不是把旧 artifact 一次接入——旧项目没有现代验证报告时，接入决定必须由自己的回归测试支撑。以上项目均为第三方 SDK，未本地核对。
