# ADB 与常规调试工具

> 合并 ADB/am/dumpsys 诊断命令与源码检索/Logcat/Layout Inspector/GAPS。

## 第一章 ADB 与 dumpsys 诊断命令

**Q1: [learning] 如何用 ADB 查看 Android 设备上某个应用的进程？**

先用 `adb shell pidof <进程名>` 查询正在运行的 PID。需要查看完整进程列表或进程名时，可用 `adb shell ps -A`，再按包名或进程名过滤。应用配置了 `android:process` 时可能有多个进程，主进程名通常与包名相同，私有子进程名通常形如 `包名:后缀`。

没有结果只表示查询时该进程不存在或过滤条件未匹配，不证明应用未安装。先检查设备连接、当前用户和实际 Manifest 进程名，再结合 `dumpsys activity processes` 查看系统记录。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q12 -->

**Q2: [learning] adb shell am dumpheap 从 shell 到 ART 经过哪些层？为什么 user 构建上对普通发布应用执行会失败？**

链路分四层（AAOS13 源码核对）：

1. `ActivityManagerShellCommand.runDumpHeap()` 解析参数并创建输出文件描述符。输出路径省略时落到 `/data/local/tmp/heapdump-<时间>.prof`。
2. `ActivityManagerService.dumpHeap()` 检查调用方持有 `android.permission.SET_ACTIVITY_WATCHER`，调用 `enforceDebuggable()` 检查目标进程，并临时调用 `enableFreezer(false)` 关闭缓存应用冻结器。
3. 请求经 Binder 到达应用进程的 `ActivityThread.handleDumpHeap()`。在 `-g` 时执行 `System.gc()`、`System.runFinalization()`、`System.gc()` 序列后按分支选择托管堆、native heap 或 malloc info。
4. 最后由 ART 停止托管线程并写文件。

user 构建上失败的原因是 `enforceDebuggable()` 的实现（AAOS13 核对）：`!Build.IS_DEBUGGABLE && !proc.isDebuggable()` 即抛 SecurityException——user 构建只能转储 debuggable 应用，`profileable` 声明不开放 HPROF。userdebug/eng 构建才允许转储其他目标。Android 13 的选项是 `--user`、`-n`（native heap dump）、`-g`、`-m`（malloc info）。

Android 17 材料口径另有 `-b <png|jpg|webp>` 把 Bitmap 像素写进托管堆转储，属版本差异。`-n` 和 `-m` 的产物不是 HPROF，不能交给 HPROF 分析器。应用在自己进程内调用 `Debug.dumpHprofData()` 不经过 AMS 这组跨进程检查。Freezer 临时关闭的目的是防止目标进程被冻结后无法处理 Binder 请求，托管线程的暂停由 ART 负责，两者是两件事。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q16 -->

**Q3: [learning] dumpsys 输出的是哪种证据？为什么 dumpsys cpuinfo 的结果不能叫“瞬时 CPU”？**

`dumpsys` 通过 ServiceManager 找到目标 Binder 服务并调用它的 dump 接口，拿到的是该服务在采集时刻愿意公开的内部状态——或是即时快照，或是某段累计统计窗口，不是时间线。事件先后要靠 Perfetto、Winscope 或日志补足。AAOS13 的 `dumpsys.cpp` 核对：无参数全量模式按服务名排序逐项 dump，单个服务默认等待 10 秒。常用全局参数（写在服务名之前）包括：

- `-t`：超时单位为秒。
- `-T`：超时单位为毫秒，默认 10 秒。
- `-l`：列出注册且可见的服务。
- `--pid`：只打印服务所在进程 PID。
- `--priority`：按 CRITICAL 等优先级筛选。

`--proto` 筛选声明 `DUMP_FLAG_PROTO` 的服务。cpuinfo 正是“累计窗口”的例子：它输出 ActivityManager 后台 `ProcessCpuTracker` 最近两个采样点之间的增量（来自 `/proc/stat` 与 `/proc/<pid>/stat`，AAOS13 存在该类），调用命令的时刻不一定触发新的测量窗口，“瞬时 CPU”的说法高估了时间精度。进程行的 `user`/`kernel` 分列自该进程的两种态 CPU 时间，`iowait`、`irq`、`softirq` 只在 TOTAL 行传入，多线程进程能并行占用多个 CPU、百分比可能超过 100%。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q17 -->

**Q4: [learning] dumpsys activity oom 里的 cur、set、curRaw、setRaw 和 adjType 各代表什么？OOM adjustment 数值高就代表进程会被杀吗？**

OOM adjustment 是系统交给 lmkd 的进程保护分数，数值越大在内存压力下通常越早进入回收候选，但它不表示进程已经发生 OOM。基准值在 AAOS13 的 `ProcessList.java` 核对：`FOREGROUND_APP_ADJ = 0`、`VISIBLE_APP_ADJ = 100`、`PERCEPTIBLE_APP_ADJ = 200`、cached 区间从 900 开始（材料按 Android 17 引用的 `psc/Constants.java` 是新版本文件名，数值一致）。

字段要分开读：`curRaw` 是本轮计算中尚未施加部分修正的 raw adj，`setRaw` 是上次写入记录的 raw adj，`cur` 是本轮计算后的目标值，`set` 是已提交给进程/lmkd 路径的值。`adjType`、`adjSource`、`adjTarget` 说明哪个组件关系（绑定服务、ContentProvider、前台服务、显示器可见性等）抬升或降低了保护级别。发现 `set` 与界面状态不符时，应连同这些归因字段一起核对，不能只用一个数字判定 OOM 计算错误。LMK 的最终归因还要对照 lmkd 日志、PSI 与 `exit-info` 退出原因。

可见进程还可能受 laddering 影响、被分配到 100–199 之间的细分值（材料口径，具体行为受设备配置控制）。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q18 -->

**Q5: [learning] dumpsys gfxinfo 的 reset、framestats 与聚合统计各承担什么？"Number Slow bitmap uploads" 高就是图片解码慢吗？**

`reset` 清空进程内保存的 HWUI 帧数据以划出可重复的测试窗口。无参数输出 since-reset 的聚合统计。`framestats` 输出环形缓冲区里的逐帧列，解析时读取 `---PROFILEDATA---` 之后的 header 按列名建索引——不同版本会增加字段，按固定列号解析会把后续时间戳整体错位，未填充字段可能用 0、负值或哨兵值，计算差值前要过滤。

AAOS13 的 HWUI 源码核对：`JankTracker` 使用固定 120 项的环形缓冲（写满覆盖最早记录），`ProfileData` 同时输出 deadline-aware 与 legacy 两组统计（`Janky frames` 与 `Janky frames (legacy)`）及 90/95/99 分位，deadline 口径按 `GpuCompleted` 是否越过 `FrameDeadline` 判定，`FrameInfo.h` 中存在 `FrameDeadline`、`SyncStart`、`IssueDrawCommandsStart`、`GpuCompleted` 等字段。

分类名是 trace 入口不是根因：`Slow bitmap uploads` 是保留的历史输出名（对应 `SyncStart → IssueDrawCommandsStart` 超阈值），不能凭名称认定发生了图片解码。`Slow issue draw commands` 也不区分 CPU、GPU、队列或 fence 等待。方法级归因回到 Perfetto 的 FrameTimeline、UI Thread、RenderThread 与 GPU 证据。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q19 -->

**Q6: [learning] 排查图层缺失或晚呈现时，Android 13 上 dumpsys SurfaceFlinger 的 --list 与 --latency 怎么用？--frontend 为什么是无效参数？**

Android 13 的 `--list` 用于查找层名称，`--latency` 用于查看指定层的历史帧时间。层名存在不等于该层当前可见或参与了合成。

1. **查找层**：`dumpsys SurfaceFlinger --list` 遍历当前层树并输出名称。隐藏但尚未销毁的层也可能出现在列表中，不能单靠名称判断合成状态。
2. **检查状态**：将目标层的隐藏状态、可见区域与窗口状态对照。要判断动画期间的变化，应采集连续图层 trace，不能用单次 dump 代替全过程。
3. **分析时间**：用精确层名查询 `--latency`。首行提供刷新周期，后续各行包含帧时间戳。需按当前版本核对列语义并过滤 0、负值和未完成哨兵。晚呈现只能说明时间偏差，不能单独定位到生产、fence 或合成阶段。
4. **核对版本**：本树 Android 13 的 dumper 不支持 `--frontend`。诊断参数应以设备版本和实际命令输出为准，不能直接套用较新版本的命令。

依据：Android 13 的 SurfaceFlinger.listLayersLocked 和 dump 参数处理。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q34 -->

**Q7: [learning] 一次 ANR 排查里，statsd、Perfetto、logcat、dumpsys 各能提供什么？为什么缺一类证据结论就会偏窄？**

四类证据回答不同问题：statsd 的 `ANROccurred` 报告回答哪个 UID/进程发生 ANR、reason 字段是什么、处理各阶段耗时是否异常。Perfetto 还原 ANR 前主线程处于 runnable、blocked 还是 Binder 等待、谁持有锁。logcat 还原 ActivityManager 的 ANR 判定路径。

`dumpsys activity exit-info`（`ApplicationExitInfo`，Android 11+）区分 ANR、Java/native crash、low-memory kill、用户请求等退出原因，`lastanr` 保存最近一次 ANR 状态。缺任何一类结论都会偏窄：statsd 只有聚合事实没有时序，Perfetto 不知道平台统计口径，dumpsys 快照只证明当前状态，ANR trace 的线程栈要靠系统保存。LMK 同理——`LmkKillOccurred` 只记录哪个进程被杀，内存压力为什么升高要查 lmkd 日志、PSI、PSS/zRAM 与前后台状态。

工程上的分工原则：线上 APM 负责应用内会话与业务维度，statsd 负责系统侧平台事件维度，后端按时间、版本、设备关联两者。只有系统侧才知道、App 无权限拿到的事件才值得引入 statsd，APM 能稳定采到的不必重复采集。

<!-- 来源：00-methods-and-tools/01-performance-workflow.md · Q34 -->

**Q8: [learning] adb shell am start -W 的输出应该怎么读？“冷启动”与“清缓存”为什么不是一回事？**

`-S` 会在启动前 force-stop Intent 匹配的包，`-W` 等待启动结果。Android 13 与 17 的输出都是 Status、LaunchState、TotalTime、WaitTime 四项（AAOS13 的 `ActivityManagerShellCommand` 与 `WaitResult` 源码核对。旧版本的 ThisTime 已不再打印）。读法：

1. **LaunchState**：`WaitResult` 区分 COLD、WARM、HOT、RELAUNCH，按进程是否运行、Activity 是否新建分类。报告必须保存该字段，预期 COLD 却得到其他状态时该轮无效。一个竞品可能通过透明 Activity、deep link 或多进程策略进入首页，TotalTime 覆盖到哪个 Activity 取决于本次实际启动链。
2. **TotalTime**：Activity 启动跟踪开始到目标窗口完成首轮绘制的延迟，接近 TTID 的系统口径，不表示网络数据齐备或页面可完成业务操作。
3. **WaitTime**：shell 在调用前后用 uptime 计算的阻塞时间，包含命令发起与返回路径，适合诊断命令等待，不替代 TotalTime。

“冷”只描述进程在启动前不存在：`-S` 不清空文件页缓存、应用数据或服务端缓存。要求首次安装、首次登录或冷数据的场景必须另设，不能借 `-S` 推断。编译状态也要选一种协议并声明：保留各 App 经商店分发和正常使用形成的编译状态（回答用户现实体验），或对所有包执行同一安装与编译流程（如 `cmd package compile -m speed -f`，回答固定 ART 条件下的差异，但不能称为商店体验）。`speed-profile` 在未核验各 App profile 是否存在且质量相近时，会引入新的不一致。Android 12 起的系统 SplashScreen 早于应用首帧出现，但 TotalTime 的完成点仍是目标 Activity 窗口绘制，不表示数据可用。

<!-- 来源：00-methods-and-tools/01-performance-workflow.md · Q30 -->

**Q9: [learning] 性能回归测试的环境标准化有哪些关键约束？为什么 cmd thermalservice override-status 不能用来制造“未降频”基准？**

数值判定用专用真机：模拟器结果受宿主机、虚拟化、GPU 和存储影响，官方不建议用于性能判定，只适合安装、导航、断言与产物产出的冒烟检查。参考设备要固定序列号、build fingerprint、安全补丁、vendor 镜像、ART Mainline 版本、电池健康与实验室散热方式。目标应用应接近 release：`debuggable=false`、启用 `profileable`（允许 shell 在不打开调试时采集）、与发布一致的 R8 配置、包含 ProfileInstaller。eng 构建、debuggable 目标包和 method tracing 都会改变执行路径。显示模式与亮度保持一致或记录每帧实际 deadline，测动画时保留发布配置的 animation scale。`adb shell am kill-all` 只清理符合条件的后台进程，不能当作“设备已经干净”的证明，串行运行并禁止同设备并行测试。

温度用状态门控而不是统一摄氏度：不同设备的 thermal zone、传感器位置和厂商策略不同，`/sys/class/thermal/thermal_zone*/temp` 在量产设备上可能不可读。做法是为参考机建立冷机基线（记录室温与散热配置、从 `dumpsys thermalservice` 与 Perfetto 记录热状态、试运行确定降频前的状态范围），超出门控就暂停冷却并把样本标记为环境无效，保存每轮起止热状态。

`cmd thermalservice override-status` 只覆盖 `ThermalManagerService` 向 Framework 暴露的状态等级，不会关闭 Thermal HAL、内核 cpufreq、GPU 降频或厂商 thermal engine——它适合测试应用的 thermal callback，不能用来伪造“未降频”的测量环境。短路径（启动、短滑动）关心冷机状态。游戏、直播等持续负载要测热稳定态，预热数据单独保存、不混入稳态统计，稳态区间由预先定义的滑动窗口条件判定而不是看曲线后现选。

**Q10: [learning] 如何确认 system_ext 的 OverlayFS 后端与 verity 状态，并恢复推送的 APK？**

先只读采集目标进程看到的挂载、upper 所在文件系统和设备映射，再判断校验状态。确认设备允许且已备份调试修改后，才执行恢复。`dm-0`、`orange` 或 `/mnt/scratch` 单独出现都不能证明完整的后端链路或 verity 状态。

以下以支持 root 的 Android 13 调试设备及 `/system_ext/priv-app/Launcher/Launcher.apk` 为例。设备名、进程和路径需替换成实际值：

1. **确认设备和进程**：用 `adb devices -l` 查看连接及设备信息，其中 `-l` 显示详细信息。多设备时使用 `adb -s 序列号` 指定目标，省略 `-s` 则由 ADB 选择唯一可用设备。用 `adb shell pidof 进程名` 获取目标 PID。进程未运行时不能读取它的挂载视图。
2. **检查目标进程的挂载**：用 `adb shell cat /proc/PID/mountinfo` 查看该 PID 的挂载信息，在输出中找到 `/system_ext` 对应行。文件系统类型为 `overlay` 时，检查 super options 中的 `lowerdir`、`upperdir` 和 `workdir`。实际记录可能经过转义。直接查看 `/proc/mounts` 只能反映执行命令的 shell 所在命名空间，不能保证与目标进程相同。
3. **从 upper 追到设备**：记录上一步实际显示的 upper 路径，在同一份 mountinfo 中找覆盖该路径的最长匹配挂载点。例如 upper 位于 `/mnt/scratch/overlay/...`，再看 `/mnt/scratch` 的文件系统类型和来源。来源若是 `/dev/block/dm-0`，它只是设备映射节点，不是最终物理位置。
4. **继续追踪映射**：若设备提供 `dmctl`，先用 `adb shell dmctl list devices` 列出映射设备，再按实际名称运行 `adb shell dmctl table 设备名` 查看映射表。命令可用性和输出因设备而异。结合 `adb shell lpdump` 中 super 元数据里的逻辑分区和 extent 信息，确认它是否映射到 super。如果涉及镜像文件，还需检查设备的 image manager 和实际文件映射。没有完整映射证据时，结论应是“后端未确认”，不能从 dm 编号猜测。
5. **检查 verity 线索**：verity 指受验证启动链保护的块设备完整性校验，dm-verity 在读取数据时检查其是否与可信哈希树一致。`adb shell getprop ro.boot.verifiedbootstate` 反映启动验证状态，`adb shell getprop ro.boot.veritymode` 反映相关启动参数。空值或 `orange` 都不能单独证明 system_ext 的 dm-verity 是否启用。应结合设备映射表中是否有对应 verity target、启动日志与设备实现判断。
6. **恢复并验证**：确认 system_ext 使用 OverlayFS，且接受清理其他调试覆盖后，在支持的 userdebug/eng 设备执行 `adb root`、`adb enable-verity`，检查每一步输出并按提示重启。该操作可能影响整个调试覆盖工作区，不是只删除一个 APK。恢复后重新采集目标进程 mountinfo，核对合并路径 APK 的哈希及 `adb shell pm path 包名` 输出。`pm path` 显示包管理器使用的路径，不能单靠它证明 APK 内容。应用更新版本也可能位于 `/data`。

如果 `adb root`、`dmctl`、`lpdump` 或目标进程访问不可用，应记录受限项并由平台维护者提供设备配置和只读采集结果。不要在覆盖层挂载期间直接改 upper/work，也不要通过删除合并路径假定 lower 文件一定恢复。直接重挂载可写分区时，上述 OverlayFS 清理流程不能恢复已改写的底层文件。

## 第二章 常规调试与源码检索工具

### 第一章 Android 源码检索

**Q11: [learning] Android Code Search 怎么用才有效？为什么“搜索命中”不等于“执行证据”？**

先固定版本再打开文件：引用时复制“当前 revision + 行号”的链接（行号会随提交漂移，tag 和路径才是长期复核凭证），`HEAD` 链接只用于跟进开发中代码。搜索用官方过滤器：

- `file:` 限定文件；
- `content:` 搜内容（日志反查入口，双引号表示逐字匹配）；
- `function:` 与 `symbol:` 缩小到函数与符号；
- `usage:` 排除注释与字符串；
- `lang:` 限定语言。

快捷键 `x` 打开交叉引用查看定义与引用。

交叉引用只提供候选调用关系，需要人工判断：虚方法调用指向静态类型，运行时对象可能是子类。反射、JNI、Binder、消息分发和回调会中断普通调用层次。宏展开、生成代码、条件编译和产品变体可能改变入口。引用列表表达语法关系，不代表设备运行时一定执行。文件存在也不等于编进产品：`Android.bp`（Soong 模块配置）根据模块、依赖、产品变量和 feature flag 选择源文件，要确认模块编进哪个分区、APK、JAR 或 APEX，以及 AIDL、proto、aconfig、sysprop 等生成代码的来源。遇到公开 API 只剩转发逻辑时，按 import 与 Binder 接口 → 模块的 `Android.bp` → `packages/modules/`（Mainline 模块源码）→ APEX 或 APK 的进程归属继续追。分工是：Code Search 与文本搜索定位候选，构建图确认“编了谁”，trace 与调试确认“跑了谁”。

<!-- 来源：00-methods-and-tools/01-performance-workflow.md · Q2 -->

**Q12: [learning] Android 性能分析为什么需要分别固定平台和内核源码版本？**

平台与内核分属不同仓库、演进节奏不同；只记录“Android 版本”不足以复核调度、Binder、回收或文件系统路径。分析时分别固定 AOSP tag（例如 `android-17.0.0_r1`）与 ACK（Android Common Kernel）tag，进入相应机制后只引用对应 tag 的实现。旧文章的操作步骤、阈值和工具界面需先与目标版本对照，长期有效的观测思路才可迁移。

商用设备还要记录 build fingerprint、API level、内核版本、SoC、刷新率、电源模式与温控状态。厂商可能修改 Framework、HAL、内核配置和性能策略，因此 AOSP 是公共机制参照系，目标设备上的 trace、配置和符号才是执行证据。

<!-- 来源：00-methods-and-tools/01-performance-workflow.md · Q36 -->

**Q13: [learning] 阅读 AOSP 源码前要固定哪三个坐标？为什么“我看了 AOSP 最新代码”无法复核？**

三个坐标是：

1. **平台版本：**发布 tag，如材料使用的 `android-17.0.0_r1`。
2. **Git 项目：**如 `platform/frameworks/base` 或 `platform/frameworks/native`。
3. **项目内路径：**如 `core/java/android/view/Choreographer.java`。

AOSP checkout 由 Repo 管理的多个 Git 项目组成，manifest 记录项目、路径和 revision。`main`、`android-latest-release`、发布 tag 和厂商分支早已分叉，只写“最新代码”无法定位到任何一份可复核的源码。

阅读时还要保留一份运行现场：build fingerprint、`ro.build.version.sdk` 与厂商版本、进程线程与时间窗、logcat 或 Perfetto trace、复现条件、源码坐标。这份记录防止两类误判：用新版源码解释旧设备行为，或用 AOSP 行为代替厂商实现——厂商可以修改 Framework、SurfaceFlinger、HAL 和内核，AOSP 只是参照系，设备证据决定现场是否走了同一条路径。源码阅读由具体运行证据驱动（日志、trace 或 Binder 调用先于代码搜索），一次分析的完成条件是证据能解释当前行为并明确仍未确认的边界，不要求预先通读整个 AOSP。

### 第二章 Logcat

**Q14: [learning] 只有一条 Logcat 日志（例如 Choreographer 的跳帧警告）时，怎样反查到源码并追到引入版本？**

按六步从设备现场追到源码再返回现场：

1. 保留原始时间戳、priority、tag、pid、tid 和进程名。
2. 去掉数字、地址和对象 ID 等动态字段；例如 `Skipped 42 frames` 中的 42 不是稳定搜索词。
3. 用有区分度的稳定文本执行 `content:"..."` 搜索。
4. 固定源码 tag，查看日志调用周围的条件分支与参数来源。
5. 追调用者，记录 debug flag、系统属性或 build type 是否控制该日志。
6. 返回设备证据，核对进程、线程、版本与触发条件。

以跳帧日志为例：AAOS13 源码核对，`"The application may be doing too much work on its main thread"` 位于 `frameworks/base/core/java/android/view/Choreographer.java`，触发条件是 `skippedFrames >= SKIPPED_FRAME_WARNING_LIMIT`，默认阈值 30、来自系统属性 `debug.choreographer.skipwarning`。这条日志只说明主线程进入 `doFrame()` 时已比预期回调时间晚了若干帧间隔，不能证明耗时发生在某个业务方法，也不能逐条对应 42 个已提交的坏帧。字面量搜不到时依次尝试：tag 常量与日志方法、字符串稳定片段、error code 或 stats atom、调用栈里的类与方法、生成源的输入文件、厂商仓库。

追版本历史用 Git 与 Gerrit：`git log -S'字符串'` 找该字符串出现次数变化的提交，`-G'正则'` 找 diff 行匹配的提交。`git blame` 只显示最近一次逐行修改，格式化或重构会覆盖归属，需要配合 `-S`/`-G` 与父提交阅读。提交消息里的 `Change-Id: I...` 是 Gerrit 评审的稳定标识，可到 AOSP Gerrit 查 patch set、评审意见与关联 bug。

### 第三章 Layout Inspector

**Q15: [learning] Layout Inspector 能确认什么、不能确认什么？为什么开启 View 属性检查会重启前台 Activity？**

Layout Inspector 查看运行中 debuggable 应用的 View/Compose 结构：节点是否存在、父子关系、bounds 与属性、Compose 的重组与跳过计数。它给的是组件树与当前属性快照——一个节点在 Component Tree 里存在，只证明应用进程内有这个 UI 对象，不保证它有可见像素，也不保证输入事件送达。一帧为何变慢归 Perfetto，窗口与 layer 状态归 Winscope。

重启的机制：Views 属性检查依赖全局设置 `debug_view_attributes`（AAOS13 的 `Settings.java` 核对该键），Layout Inspector 启动时自动开启它，系统会重启当前前台 Activity 使新属性生效。只要 flag 未被手动关闭，后续连接不再因此重启。这对复现的影响是真实的——重启改变冷启动路径、页面状态和只消费一次的事件，抓现场前要把它写进复现步骤。性能测量前应关闭 Inspector 并确认设置与页面状态恢复。排查点击无响应时注意：`enabled`、`clickable`、可见 bounds 都在 Inspector 范围内，但父层拦截、`TouchDelegate`、InputDispatcher 分发与窗口遮挡要转到事件 trace 或 Winscope——视觉上最上方的节点不一定收到事件。Compose 计数的读法是围绕一次受控交互：Reset 清零、执行一次动作、找计数上升的最小子树。recomposition 高表示函数频繁重执行，skipped 高表示本轮被跳过，两者都不能直接当性能评分，成本归因仍要用 Compose tracing 或 Perfetto 验证是否占用目标帧。

### 第四章 GAPS 目标方法触达

**Q16: [learning] GAPS 这类工具判定“目标方法可达”分哪两个阶段？报告里的静态命中率能当执行率用吗？触达了目标方法能证明性能问题吗？**

分静态路径重建与动态目标触达两个阶段：静态阶段从 APK/DEX 反向构建调用图，生成从 Android 入口到目标方法的路径与交互指令。动态阶段在设备上执行这些指令，用日志插桩或 Frida Hook 观察目标方法是否真的被调用。静态命中不等于设备上会执行，动态触达也只回答“方法被执行过”，不回答“它造成性能问题”。

数字要按语义读（材料论文 v3 口径）：在 56 个开源应用、每应用 50 个目标方法的基准里，GAPS 静态阶段对 88.24% 的目标至少生成一条路径——这是“路径生成占比”，不是路径精确率，更不是执行率。动态触达率从关闭 PHIL 时的 23.24% 提升到启用后的 56.93%，PHIL 是确定性步骤失败时介入的受限 LLM 组件（处理权限弹窗、动态布局等 UI 障碍），引入非确定性，模型与预算必须随实验记录。能力边界同样承重：目标只有约三分之一位于 Activity 中，浅层页面遍历覆盖不了。当前不支持 Jetpack Compose（事件经 lambda 挂接、节点随重组变化）。账号、支付、服务端配置等运行期状态会让有静态路径的执行停住。真实应用上 62.03% 的静态生成率与 54.80% 的动态触达率之间的差值主要来自这些未构造出的状态，不能叫“静态误报率”。

把 GAPS 接进性能调查时保持证据分工：GAPS 负责把目标路径执行起来，Frida/`Trace.beginSection()` 埋点提供时间锚点，Perfetto 与 simpleperf 负责同一时间窗内的线程、帧、调度与热点证据。只在 `REACHED` 样本内做性能归因，`FAILED` 样本只用于评估自动化可靠性。Frida Hook 本身有开销，可疑场景要移除探针复测。
