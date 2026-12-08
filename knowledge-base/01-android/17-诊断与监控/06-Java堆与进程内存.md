# Java 堆转储与进程内存概要

> 合并 Java 堆转储与进程内存概要。

## 第一章 Java 堆转储

**Q1: [learning] ART 生成 HPROF 时为何暂停托管线程？裁剪堆空间记录有什么风险？**

`art/runtime/hprof/hprof.cc` 的 `DumpHeap()` 先进入与 GC 互斥的 `ScopedGCCriticalSection`，再创建 `ScopedSuspendAll(..., true /* long suspend */)` 停止其他托管线程，使对象和引用在遍历期间保持一致。`Hprof::Dump()` 在这个暂停范围内执行两遍——第一遍用计数输出器计算整体大小和最大 record 大小，第二遍写正式数据，停顿覆盖计数遍历、正式遍历和文件输出（AAOS13 源码核对）。

所以代价远不止“扫一遍对象”，耗时随对象数、字段与数组数据量、存储速度和 Bitmap 内容变化，没有一组“每 100 MB 几秒”的数字能跨设备成立。文件头 magic 是 `JAVA PROFILE 1.0.3`，对象 ID 宽度为 4 字节（AAOS13 源码核对，注释明确 hprof-conv 按 4 硬编码）。`HEAP_DUMP_INFO` record 把对象归入 `HPROF_HEAP_APP`（含 app image）、`HPROF_HEAP_ZYGOTE`、`HPROF_HEAP_IMAGE` 三个空间。

zygote 和 boot image 对象通常不是应用泄漏的分配主体，但会出现在 GC Root 路径中、其类与字符串 record 也可能被其他对象引用，直接删除这些二进制区段会得到引用断裂、无法解析的文件——KOOM 一类工具用配套的裁剪器和补全器维护引用关系，手工裁剪前必须理解这一点。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q14 -->

**Q2: [learning] Perfetto android.java_hprof 与完整 ART HPROF 有何区别？**

两者都来自 ART 托管堆，但产物和停顿边界不同：完整 HPROF（`am dumpheap`、`Debug.dumpHprofData()`）保存类、对象、字段、数组、字符串与 GC Root，能回答“某个字段保存了什么”。`android.java_hprof`（Android 11+ 数据源）只记录类型、对象大小、GC Root 与引用关系，直接写成 protobuf `HeapGraph` 包，不保存实例基本类型字段值、字符串内容、基本类型数组字节和 Bitmap 像素，因此文件更小、隐私面也更小，且能与同一 trace 里的 GC、调度事件做时间对齐。

管线（AAOS13 源码核对关键点）：Perfetto 的 `JavaHprofProducer` 找到目标并授权后发送 `__SIGRTMIN + 6` 信号（`art/perfetto_hprof/perfetto_hprof.cc` 中 `kJavaHeapprofdSignal`），ART 插件的信号处理器只向 pipe 写通知，专用监听线程再进入 GC 临界区、执行 fork——父进程随后尽快恢复托管线程，派生出的子进程遍历 fork 时刻的堆副本并输出 `HeapGraph`。fork 采用写时复制：采集仍有 fork、页表、页面复制、子进程内存与序列化开销，不能描述成零成本。

数据里的 `native_size` 只覆盖 `NativeAllocationRegistry` 为部分 Java 对象登记的原生内存，不能替代 heapprofd 的 native 分配采样。能否采集由 Perfetto 侧的 `CanProfile()` 按 build type、UID 与 manifest 属性判定，与 `am dumpheap` 的权限模型不是同一套。

<!-- 来源：03-resource-domains/01-memory-performance.md · Q2 -->

**Q3: [learning] Shallow Size、Retained Size 与 GC Root path 分别说明什么？**

三个概念分工明确：

1. **Shallow Size：**对象自身在托管堆占用的字节，受对象头、对齐和压缩引用影响，不能按字段数硬算。
2. **Retained Size：**该对象不可达后预计可一并回收的受支配对象总量。
3. **GC Root path：**对象通向 GC Root（活跃线程、JNI global reference、类对象等）的引用链。

泄漏归因主要看 Retained Size 和 GC Root path；单看 Shallow Size 会低估像素位于 native 堆的图片对象。

可复现检查按以下顺序执行：

1. 固定初始页面与进程状态，并执行同一生命周期动作多轮。
2. 等待异步任务与动画结束，再采集 heap dump。
3. 查找应已销毁的 Activity、Fragment View、listener 或缓存条目。
4. 沿 GC Root path 找生命周期更长的持有者。
5. 修复后重复同一脚本，比较实例数与保留图。

单个实例存活不一定是泄漏，系统、输入法或动画可能短期持有。证据要同时满足“越过预期生命周期”与“稳定引用链”。缓存、积压与泄漏要用释放动作后的回落区分；关闭页面或裁剪缓存后仍不降，才支持持有问题。



**Q4: [learning] allocation tracking 与 heap dump 分别回答什么问题？**

allocation tracking 记录"时间窗内的分配事件"，回答谁在持续分配、分配多少次多少字节（churn 与 GC 压力来源）。heap dump 记录"某一瞬的活对象快照"，回答内存现在被谁持有（驻留与泄漏）。两种口径互不替代。调用栈视图里若大量分配集中在 binder 线程、栈链为 execTransact → onTransact → dumpMemInfo，那是剖析工具自己在查询进程内存信息，属观察者效应，应整棵子树排除后再分析业务代码。

两种口径的分工与各自关键读数：

1. **allocation tracking（事件口径）：**表格按类或调用栈分组，列为 Allocations（窗内分配次数）、Deallocations（窗内已回收次数）、Total Count（窗末仍活着）与 Shallow Size（窗内分配字节数）。Allocations 与 Deallocations 接近说明是随生随灭的临时对象，压力在 GC。Total Count 跨多次采集单调上升才是泄漏嫌疑。调用栈分组首层是线程，逐层展开是栈帧，行上数字含其子树；沿 Shallow Size 最大的子节点下钻到自己包名的帧，即业务分配热点。
2. **heap dump（快照口径）：**类表按尺寸定位大头，实例列表加引用面板回答"谁持有这个对象"，结合 GC root 回答"为什么收不掉"。它与事件口径的差别：不告诉分配点，只给当前持有链。

观察者效应的识别特征与处理：

1. **来源：**剖析工具在录制期间经 IPC 周期性查询进程内存信息，应用的 binder 线程执行 dumpMemInfo 生成报告，报告格式化产生大量 Formatter 内部类、char[]、String 的临时分配。
2. **特征：**调用栈链固定为 Binder.execTransact → 应用线程 stub 的 onTransact → dumpMemInfo。分配与回收几乎相等。类视图同时出现大量 Formatter 族内部类。
3. **处理：**整棵子树排除后再分析主线程等业务线程；这部分分配不计入业务缺陷，也不代表业务内存占用。

边界：

1. 录制模式需 Full 才有完整调用栈，采样模式只抽样。
2. 时间轴选区必须只覆盖录制区间，选入未录制区间会使调用栈数据不全，工具会明确警告数据可能不准。
3. 事件口径的"仍活着"只是窗末状态，跨窗驻留结论要以 heap dump 与 meminfo 为准。

依据：Android Studio Memory Profiler（Full 录制模式）实测与官方文档口径。

**Q5: [learning] 对象不可达后为何仍占堆？如何区分待回收对象与仍被持有对象？**

释放最后引用只让对象变得可回收，真正回收发生在 GC 的 sweep 阶段；"释放"与"sweep"之间对象不可达但字节仍占堆，meminfo 的 Alloc 与未先 GC 的 heap dump 都会计入它。判定方法是看 heap dump 里该对象的 GC root 与入边引用：两者皆无即待回收垃圾，任一存在即仍被持有。

从可达性到回收的机制链：

1. **可达性判定：**GC 以对象能否从根集合（线程栈、静态字段、JNI 引用等）到达决定可回收性；不可达对象不会立即 freeing，要等 sweep 阶段。
2. **触发条件：**ART 并发 GC 主要由分配压力与空闲维护触发；无新分配的闲置进程可能较长时间没有触发 GC。不要据固定等待时长判断对象是否泄漏。
3. **记账口径：**分配器在 sweep 时才递减 Alloc，所以回收前 meminfo 的 Dalvik Alloc 仍包含这批垃圾，showmap 中对应的大对象空间映射也仍驻留。

不同采集入口是否在 dump 前请求 GC 取决于工具和版本；比较结果时先核对采集流程与 GC 状态，不能仅凭两个 dump 的差异推断对象仍被持有。

实操判定步骤：

1. 抓 heap dump，查目标对象的 root 类型与入边引用：全为零即待回收垃圾。
2. 与 meminfo 时间线对账：Alloc 含未回收垃圾，会高于真实活对象值。
3. 切回前台或等待一次 GC 后再抓：目标消失即确认垃圾；仍在且带 root 则转持有链分析。
4. 内存统计还要区分对象回收与进程向系统归还物理页；即使对象已不可达，堆或分配器也可能暂不缩小。



**Q6: [learning] 手写 HPROF 解析时怎样定位持有者并校准失步？**

HPROF 是带长度字段的二进制记录流，文件头声明对象标识符宽度；堆段记录包含 root、实例、对象数组与基本类型数组。解析器应按格式规范和文件声明的宽度读取记录，不能硬编码某种 ART 版本的 ID 长度、字段偏移或对齐方式。

持有者分析通常分两步：先建立字符串、类与对象索引，再从 root 和对象引用中追踪目标 ID 的可达路径。校准时用成熟解析器核对记录数、类名与对象数，并检查每条记录的长度是否正好消费到边界；偏移不一致时回看出错位置附近的 tag、长度和载荷，不要猜测未知子记录的固定大小。

原始 HPROF 可用于理解格式或构建专用离线工具。若目标只是分析引用链，优先使用 Android Studio 或成熟 HPROF 解析库；底层 root 类型和 ART 私有记录可能随运行时版本变化。

**Q7: [learning] 引用链止于 native root 时如何判断匿名数组内容？**

Java 引用链在 JNI global 或运行时内部 root 处中断时，heap dump 不能指出哪段 native 代码创建了数组。可以把基本类型数组内容导出后离线识别，但结果只能说明内容与资源的关系，不能定位分配调用点。

1. 用支持目标 HPROF 版本的解析器导出数组字节，并核对记录长度和对象 ID。
2. 检查明确的文件格式标记并验证完整结构；魔数、字符串或熵值单独都不足以证明来源。
3. 与候选资源做字节级比对；比较同尺寸数组的哈希可识别重复副本。
4. 若需找分配位置，使用运行时分配栈采样，而不是从内容推断代码路径。

**Q8: [learning] 如何用 Native Size 核对 Bitmap 解码尺寸？**

Bitmap 的 Java 对象可能很小，像素数据却占用 native memory。用 Native Size 筛出大对象，再按宽、高、像素格式估算字节数；ARGB_8888 的紧密像素数据约为 `width × height × 4`，行步长和分配对齐可能造成差异。

1. 比较解码尺寸与目标 View 的显示尺寸，确认是否解码过大。
2. 对多张同尺寸实例分别检查引用链，区分当前页面、缓存与预加载对象。
3. 需要脚本批量统计时，使用能解析目标 ART HPROF 版本的格式解析器，先经 `hprof-conv` 转换，并与 Android Studio 界面交叉验证。不要硬编码 Bitmap 字段偏移或依靠字节模式搜索推导对象布局。

Native Size 适合核对 Bitmap 像素内存，不能据此归因其他 native 或图形分配。

**Q9: [learning] Debug.MemoryInfo 的 App Summary 口径是什么？为什么 getProcessMemoryInfo() 不能高频调用？**

App Summary 是 dumpsys meminfo 的应用摘要口径。常用值回答不同问题：

1. `getMemoryStats()`：返回 `summary.java-heap`、`summary.native-heap`、`summary.graphics` 等域摘要键（AAOS13 `Debug.java` 核对）。
2. `getTotalPss()`：按比例分摊共享页，并包含已换出页的 SwapPss。
3. `getTotalUss()`：各域 Private Clean 与 Private Dirty 的总和。
4. `getMemoryClass()`：返回 MB 为单位的 ART 托管堆近似预算；它与 PSS 不是同一口径，不能相除得到使用率。

getProcessMemoryInfo() 只面向调试或进程管理 UI：官方文档明确 Android Q 起普通应用只返回调用 UID 进程的信息（其余为 0），且采样被显著限频——调用快于限频会返回上一次的数据。AAOS13 AMS 实现为按 MEMORY_INFO_THROTTLE_TIME 节流加缓存。因此它适合放在实验步骤边界或低频诊断任务中，不能放进每帧回调、紧循环或高频定时器。更短的采样周期未必产生新数据。

**Q10: [learning] dumpsys meminfo 中 PSS、RSS、Private Pages 与 SwapPss 如何解读？**

按问题选择口径。比较进程总体驻留量时先看 PSS，排查可疑增长时再看分类和私有页。

1. **PSS** 将私有驻留页全额计入，共享页按共享进程数分摊。
2. **RSS** 统计进程映射的全部驻留页，共享页会在多个进程中重复计入。
3. **Private Dirty / Private Clean** 分别统计已修改和未修改的独占页。检查脏页的增长来自 Java 堆、Native 堆还是匿名映射。
4. **SwapPss** 统计分摊到进程的换出页。后台驻留量下降时，同时核对 PSS 与 SwapPss。

先读汇总区的 TOTAL PSS，再看 Java Heap、Native Heap、Graphics 等分类，最后查详细映射和对象计数。Graphics 为 0 也可能是设备未提供有效统计。对象计数反复上涨是追查引用链的线索。

依据：Android Developers dumpsys 文档。

**Q11: [learning] 如何从 dumpsys meminfo 可靠提取总 PSS？**

输出中可能同时有摘要文本和详细表格的 TOTAL 行。固定列位或只匹配 TOTAL 容易读错；应检查字段结构。对于第二字段为数字的详细数据行，可用：

```bash
awk '$1=="TOTAL" && $2 ~ /^[0-9]+$/ {print $2}'
```

第一个条件排除文本行（其第二字段是 PSS： 而非数字），正则再排除异常行。配套纪律：序列采样按固定间隔使用同一解析式；每个检查点把完整输出落盘，后续的分类对账与 Objects 区分析都要用原始文件，不能只存提取后的数字。



**Q12: [learning] 后台进程 PSS 回落能证明内存已释放吗？**

后台进程的 PSS 下降可能来自换出。启用压缩交换时，部分匿名页可能进入 zram，进程驻留页因此下降。

1. 同时记录 PSS 和 SwapPss。前者反映驻留量，后者反映进程分摊的换出量。两者可辅助观察驻留与换出规模；不等于实际物理占用，因为压缩率和共享页分摊另有影响。
2. 核对进程状态与各内存分类。zram 实际消耗还受压缩率与元数据影响。
