# 第 30 章　AndroidVitals

[上一章](01-StrictMode与遥测.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-APM选型.md)

## 第1节　平台指标与统计范围

**Q1: [learning] Google Play 核心稳定性与电量指标的口径和阈值是什么？**

Crash 与 user-perceived ANR rate 的分母都是单设备、单日活跃用户；分子统计当天至少一次符合口径的用户。Crash 的活跃使用指 Activity 正在显示或应用正在执行前台服务；Wear OS 对 user-perceived crash 另有前后台都纳入的规则。user-perceived ANR 目前只计 `Input dispatching timed out`。

当前 Google Play 文档列出的稳定性 bad-behavior 阈值如下。越线表示可能影响发现性，不是必然处罚或团队 SLO：

1. **User-perceived crash rate**：整体 1.09%，单手机型号 8%，单手表型号 4%。
2. **User-perceived ANR rate**：整体 0.47%，单手机型号 8%，单手表型号 5%。

Play 以最近 28 天数据评估。Excessive partial wake locks 的 Android Developers 指标页当前定义为单次电池会话后台 partial wake lock 总时长超过 3 小时，影响会话阈值为 5%。

Play Console Help 页面仍标为 beta，并说明 beta 期间不影响发现性。Play 技术质量要求页另列 5% 总体阈值。指标定义与政策页面口径未完全同步，发布决策应核对当前 Play 技术质量要求，不能引用旧资料里的 2 小时或自行推断生效日期。Wear OS 表盘按每小时耗电超过 4.44% 判定过量耗电，整体不良行为阈值为 1%。

<!-- 来源：04-reliability/02-stability-and-crash.md · Q5；05-observability/02-online-diagnostics.md · Q1、Q3 -->
<!-- 官方核验：https://developer.android.com/google/play/vitals · https://support.google.com/googleplay/android-developer/answer/17492799 -->

**Q2: [learning] Android Vitals 与内部 APM 的数据为何不能直接比较？**

两边纳入的用户、事件和分母可能都不同。Vitals 覆盖通过 Play 安装且同意共享诊断数据的认证设备用户。内部 APM 可能覆盖更多渠道并按会话计数，同一设备一天启动十次就可能贡献十个会话。

1. 先对齐版本、时间、设备和事件定义，再看同一错误聚类的趋势。Vitals 有展示门槛与更新延迟，APM 受采样和上传成功率影响。
2. 两者缺少共用的事件 ID。定位单个问题需回到退出记录、系统 trace 和业务路径，不能用相近的曲线认定是同一批事件。

<!-- 来源：05-observability/02-online-diagnostics.md · Q2 -->

**Q3: [learning] Play 的启动、卡帧与低内存指标怎样解释？**

Slow startup 按 TTID（首帧显示耗时）统计：冷启动 ≥ 5 秒、温启动 ≥ 2 秒、热启动 ≥ 1.5 秒为 excessive。未越线仍可能是回归，比较时应固定启动类型与设备档。Slow/frozen rendering 只覆盖 View UI toolkit 路径。Vulkan、OpenGL 与游戏引擎应用可能没有对应报表。Frozen frame 超过 700 ms 表示严重卡顿，但不能单凭这一帧判定发生 ANR。ANR 还取决于系统等待的输入或组件工作是否超时。

user-perceived LMK 统计用户活跃期间的低内存终止，可作为设备内存压力线索；它不是对象泄漏的直接证据。应结合 `ApplicationExitInfo`、进程内存、系统压力与 Perfetto 等证据判断，不把内部警戒比例写成 Play 的通用发版门槛。游戏的 Slow Sessions 是另一套帧节奏指标，不等同于单个 CPU 阶段耗时。

<!-- 来源：05-observability/02-online-diagnostics.md · Q4 -->

<!-- 官方核验：https://developer.android.com/google/play/vitals/launch-time · https://developer.android.com/google/play/vitals/render -->

## 第2节　数据查询与发布观察

**Q4: [learning] 用 Developer Reporting API 入仓时哪些聚合口径会失真？**

入仓前要固定数据的新鲜度、统计时区、分母和滚动窗口，保留指标版本。重叠窗口不能作为独立样本直接相加。

1. **数据新鲜度**：先读 metric set 的 `freshnessInfo`，只拉取已推进的数据区间，并同时保存服务端更新时间与抓取时间。
2. **时区**：DAILY 按 `America/Los_Angeles` 聚合，HOURLY 按 UTC 聚合；换算时要保留原始时间窗。
3. **近似用户数**：rate metric 的 `distinctUsers` 可能按数量级取整；不要把不同维度行相加，整体值应单独查询。其他 metric set 的字段精度依各自 schema。
4. **滚动 rate**：7 天/28 天 user-weighted rate 已按每日 `distinctUsers` 加权，不能再对日率做简单平均。
5. **量纲与分页**：rate 是用户比例，`errorReportCount` 是报告条数；不能合并计算。分页请求除 `pageToken` 外须保持查询参数一致。

API 的 metric set 在 `v1alpha1` 与 `v1beta1` 下都有资源；按当前官方 schema 选择版本、字段与聚合粒度，不把某个版本号写成不变承诺。`stuckBackgroundWakelockRate` 与 excessive partial wake locks 是不同指标，按各自 metric set 定义保存，不能把一方的时长阈值套给另一方。发布决策需同时看 Play 与内部采集覆盖：前者异常而后者无变化时，先查渠道、分母与上传成功率。

<!-- 来源：05-observability/02-online-diagnostics.md · Q5 -->
<!-- 官方核验：https://developers.google.com/play/developer/reporting/reference/rest -->

**Q5: [learning] Play 分阶段发布如何暂停和回退？**

`userFraction` 指有资格接收该版本的用户比例，适用于 `inProgress` 和 `halted`，取值严格介于 0 和 1 之间。实际安装占比还受用户更新行为影响。

1. 暂停发布可阻止继续扩量，已安装用户仍在新版本。配置问题可回退服务端开关，代码问题通常要发布更高 `versionCode` 的修复包。
2. 小流量阶段先核对内部 APM 的采集覆盖、延迟和故障率，数据异常时暂缓扩量。Vitals 用于随后复核。灰度人群缺少稳定对照，版本差异本身无法证明因果。

<!-- 来源：05-observability/01-observability-governance.md · Q17 -->

<!-- 官方核验：https://developer.android.com/topic/performance/app-score -->

暂停扩量后分别统计仍在旧版和已经升级的用户。已安装新版本的设备不会因暂停自动回到旧版本，修复还要覆盖其数据迁移状态。

<!-- 来源：05-observability/01-observability-governance.md · Q16 -->

**Q6: [learning] App Performance Score 的静态分与动态分怎样使用？**

App Performance Score 当前仍是 Preview。官方说明分数为 0–100，分数越低表示改进空间越大。静态评估检查 AGP、R8、Baseline/Startup Profile、Compose 与 `reportFullyDrawn()` 等配置；动态评估在实体设备测 TTFD 与慢帧/冻结帧比例。动态分数受设备与运行条件影响，应用间不宜直接排名；分数用于发现改进项，不能替代线上质量指标或根因分析。评分规则会迭代，比较分数时记录评估日期与规则版本。
