# 第 4 篇　APM

5 章、81 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

## 本篇章节

- [第 29 章　StrictMode与遥测](01-StrictMode与遥测.md)（16 题）　违规检测、进程退出记录、退出原因与证据限制、系统统计与验证
- [第 30 章　AndroidVitals](02-AndroidVitals.md)（6 题）　平台指标与统计范围、数据查询与发布观察
- [第 31 章　APM选型](03-APM选型.md)（25 题）　选型与平台兼容、线上采集与指标、卡顿与方法追踪、泄漏与内存溢出、调试工具与构建适配
- [第 32 章　APM采集器](04-APM采集器.md)（17 题）　采集、排队与落盘、网络阶段与样本、崩溃与内存异常
- [第 33 章　专项采集与归因](05-专项采集与归因.md)（17 题）　功耗与温控、网页与跨平台界面、关联、采样与排障

## 逐题目录

### [第 29 章　StrictMode与遥测](01-StrictMode与遥测.md)

#### 29.1　违规检测

- [Q1　StrictMode 的线程策略和虚拟机策略有何区别？](01-StrictMode与遥测.md#第1节　违规检测)
- [Q2　StrictMode 的磁盘与网络检测点在哪里？](01-StrictMode与遥测.md#第1节　违规检测)
- [Q3　StrictMode 的 penalty 各是什么语义？](01-StrictMode与遥测.md#第1节　违规检测)
- [Q4　应用为什么会收到 system_server 的 DiskReadViolation？](01-StrictMode与遥测.md#第1节　违规检测)
- [Q5　StrictMode 能否量化主线程磁盘 I/O 耗时？](01-StrictMode与遥测.md#第1节　违规检测)

#### 29.2　进程退出记录

- [Q6　API 30 的 ApplicationExitInfo 能回答什么、不能回答什么？](01-StrictMode与遥测.md#第2节　进程退出记录)
- [Q7　ApplicationExitInfo 的 reason 与 status 怎么解释？](01-StrictMode与遥测.md#第2节　进程退出记录)
- [Q8　ApplicationExitInfo 的 trace 格式、读取与归属有哪些边界？](01-StrictMode与遥测.md#第2节　进程退出记录)
- [Q9　用 ApplicationExitInfo 补偿崩溃采集时，怎么去重？](01-StrictMode与遥测.md#第2节　进程退出记录)

#### 29.3　退出原因与证据限制

- [Q10　如何查询历史进程退出原因？](01-StrictMode与遥测.md#第3节　退出原因与证据限制)
- [Q11　进程消失了，怎么判断是应用崩溃还是被外部杀死？](01-StrictMode与遥测.md#第3节　退出原因与证据限制)
- [Q12　ApplicationStartInfo 提供什么启动信息？](01-StrictMode与遥测.md#第3节　退出原因与证据限制)
- [Q13　ApplicationStartInfo 为何先看启动状态？](01-StrictMode与遥测.md#第3节　退出原因与证据限制)

#### 29.4　系统统计与验证

- [Q14　statsd 在系统观测里处在什么位置？](01-StrictMode与遥测.md#第4节　系统统计与验证)
- [Q15　statsd 如何匹配事件、筛选条件和统计指标？](01-StrictMode与遥测.md#第4节　系统统计与验证)
- [Q16　本地用 cmd stats 验证 statsd 配置的流程是什么？](01-StrictMode与遥测.md#第4节　系统统计与验证)

### [第 30 章　AndroidVitals](02-AndroidVitals.md)

#### 30.1　平台指标与统计范围

- [Q1　Google Play 核心稳定性与电量指标的口径和阈值是什么？](02-AndroidVitals.md#第1节　平台指标与统计范围)
- [Q2　Android Vitals 与内部 APM 的数据为何不能直接比较？](02-AndroidVitals.md#第1节　平台指标与统计范围)
- [Q3　Play 的启动、卡帧与低内存指标怎样解释？](02-AndroidVitals.md#第1节　平台指标与统计范围)

#### 30.2　数据查询与发布观察

- [Q4　用 Developer Reporting API 入仓时哪些聚合口径会失真？](02-AndroidVitals.md#第2节　数据查询与发布观察)
- [Q5　Play 分阶段发布如何暂停和回退？](02-AndroidVitals.md#第2节　数据查询与发布观察)
- [Q6　App Performance Score 的静态分与动态分怎样使用？](02-AndroidVitals.md#第2节　数据查询与发布观察)

### [第 31 章　APM选型](03-APM选型.md)

#### 31.1　选型与平台兼容

- [Q1　上线性能问题排查中四类工具如何分工？](03-APM选型.md#第1节　选型与平台兼容)
- [Q2　三方 APM 的兼容声明应如何验证？](03-APM选型.md#第1节　选型与平台兼容)
- [Q3　Firebase _app_start 测量什么？](03-APM选型.md#第1节　选型与平台兼容)

#### 31.2　线上采集与指标

- [Q4　Firebase 自动 screen trace 怎样统计卡帧？](03-APM选型.md#第2节　线上采集与指标)
- [Q5　Firebase Performance 的构建插桩与运行采集如何分别开关？](03-APM选型.md#第2节　线上采集与指标)
- [Q6　Firebase Performance 为什么会漏报或延迟显示？](03-APM选型.md#第2节　线上采集与指标)
- [Q7　Crash-Free Users 和 Sessions 如何区分？](03-APM选型.md#第2节　线上采集与指标)
- [Q8　商业 APM 选型应怎样做验收？](03-APM选型.md#第2节　线上采集与指标)

#### 31.3　卡顿与方法追踪

- [Q9　Matrix 2.1.0 插件为何不能用于 AGP 8+？](03-APM选型.md#第3节　卡顿与方法追踪)
- [Q10　Trace Canary 如何用映射文件还原方法树？](03-APM选型.md#第3节　卡顿与方法追踪)
- [Q11　btrace 3.0 的 -sampleInterval 和 -m 分别是什么？](03-APM选型.md#第3节　卡顿与方法追踪)
- [Q12　维护 btrace fork 要验收哪些兼容性？](03-APM选型.md#第3节　卡顿与方法追踪)
- [Q13　BlockCanary 如何采样主线程卡顿？](03-APM选型.md#第3节　卡顿与方法追踪)

#### 31.4　泄漏与内存溢出

- [Q14　LeakCanary 如何判定对象被保留？](03-APM选型.md#第4节　泄漏与内存溢出)
- [Q15　LeakCanary 默认观察哪些对象？](03-APM选型.md#第4节　泄漏与内存溢出)
- [Q16　LeakCanary 的 matcher 如何影响泄漏分类与测试？](03-APM选型.md#第4节　泄漏与内存溢出)
- [Q17　LeakCanary 的生产环境 heap 分析有哪些边界？](03-APM选型.md#第4节　泄漏与内存溢出)
- [Q18　KOOM 的 Java、Native 与 Thread leak 模块分别检测什么？](03-APM选型.md#第4节　泄漏与内存溢出)
- [Q19　KOOM fork dump 会带来哪些资源与隐私风险？](03-APM选型.md#第4节　泄漏与内存溢出)

#### 31.5　调试工具与构建适配

- [Q20　DoKit 的网络故障与 Mock 模式是否会发送真实请求？](03-APM选型.md#第5节　调试工具与构建适配)
- [Q21　DoKit 性能浮窗的数据为何只能作线索？](03-APM选型.md#第5节　调试工具与构建适配)
- [Q22　DoKit 3.7.11 接入与 Release 隔离如何验收？](03-APM选型.md#第5节　调试工具与构建适配)
- [Q23　Measure APM 的 Android 端能力有哪些版本边界？](03-APM选型.md#第5节　调试工具与构建适配)
- [Q24　Collie 的性能监控实现有哪些口径陷阱？](03-APM选型.md#第5节　调试工具与构建适配)
- [Q25　迁移 AndroidGodEye、Rabbit 等旧 APM 应检查什么？](03-APM选型.md#第5节　调试工具与构建适配)

### [第 32 章　APM采集器](04-APM采集器.md)

#### 32.1　采集、排队与落盘

- [Q1　大规模 APM SDK 的端侧设计应守住哪些边界？](04-APM采集器.md#第1节　采集、排队与落盘)
- [Q2　trySend 代表无锁吗？](04-APM采集器.md#第1节　采集、排队与落盘)
- [Q3　本地 spool 为什么要单写者并只上传 sealed 文件？](04-APM采集器.md#第1节　采集、排队与落盘)
- [Q4　mmap 日志如何处理崩溃、一致性与 SIGBUS？](04-APM采集器.md#第1节　采集、排队与落盘)
- [Q5　普通应用远程采集 trace 或 heap dump 有哪些边界？](04-APM采集器.md#第1节　采集、排队与落盘)

#### 32.2　网络阶段与样本

- [Q6　网络 APM 如何建模重试与 HTTP/2 事件？](04-APM采集器.md#第2节　网络阶段与样本)
- [Q7　OkHttp EventListener 有哪些事件序列例外？](04-APM采集器.md#第2节　网络阶段与样本)
- [Q8　网络阶段时延怎样计算？](04-APM采集器.md#第2节　网络阶段与样本)
- [Q9　不同 Android 网络栈的 APM 覆盖有何边界？](04-APM采集器.md#第2节　网络阶段与样本)
- [Q10　网络 APM 如何在样本创建前脱敏？](04-APM采集器.md#第2节　网络阶段与样本)

#### 32.3　崩溃与内存异常

- [Q11　崩溃 SDK 如何兼容默认异常处理器？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q12　Native crash signal handler 里允许做哪些操作？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q13　普通 App 如何获取系统 ANR 证据？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q14　GWP-ASan 检测什么？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q15　OOM 监控如何区分耗尽资源并预采样证据？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q16　Crash SDK 怎样拆分捕获、存储与上报？](04-APM采集器.md#第3节　崩溃与内存异常)
- [Q17　多进程 Crash 如何归集？](04-APM采集器.md#第3节　崩溃与内存异常)

### [第 33 章　专项采集与归因](05-专项采集与归因.md)

#### 33.1　功耗与温控

- [Q1　功耗 APM 为何不能按方法时长分摊 mAh？](05-专项采集与归因.md#第1节　功耗与温控)
- [Q2　WakeLock 监控要记录哪些状态和对象语义？](05-专项采集与归因.md#第1节　功耗与温控)
- [Q3　Alarm 监控应如何建模？](05-专项采集与归因.md#第1节　功耗与温控)
- [Q4　BatteryManager 提供哪些量测？](05-专项采集与归因.md#第1节　功耗与温控)
- [Q5　Thermal status 与 headroom 分别适合什么决策？](05-专项采集与归因.md#第1节　功耗与温控)

#### 33.2　网页与跨平台界面

- [Q6　WebView 的加载完成与可交互指标有何区别？](05-专项采集与归因.md#第2节　网页与跨平台界面)
- [Q7　WebView 与 Flutter 时间戳怎样对齐？](05-专项采集与归因.md#第2节　网页与跨平台界面)
- [Q8　H5 白屏如何融合生命周期、DOM 与像素信号？](05-专项采集与归因.md#第2节　网页与跨平台界面)
- [Q9　如何区分 WebView renderer 崩溃与无响应？](05-专项采集与归因.md#第2节　网页与跨平台界面)
- [Q10　Android JS bridge 的选择与安全边界是什么？](05-专项采集与归因.md#第2节　网页与跨平台界面)
- [Q11　Flutter 卡顿诊断为何需要 Dart 层观测？](05-专项采集与归因.md#第2节　网页与跨平台界面)

#### 33.3　关联、采样与排障

- [Q12　指标、日志、追踪分别适合回答什么问题？](05-专项采集与归因.md#第3节　关联、采样与排障)
- [Q13　事件为何要同时记录墙钟与单调时钟？](05-专项采集与归因.md#第3节　关联、采样与排障)
- [Q14　高频事件为何用确定性采样并记录采样率？](05-专项采集与归因.md#第3节　关联、采样与排障)
- [Q15　线上 ANR 证据如何区分疑似与平台确认？](05-专项采集与归因.md#第3节　关联、采样与排障)
- [Q16　线上排障应如何按证据推进？](05-专项采集与归因.md#第3节　关联、采样与排障)
- [Q17　非 Play 与国产 ROM 的观测缺口如何补齐？](05-专项采集与归因.md#第3节　关联、采样与排障)
