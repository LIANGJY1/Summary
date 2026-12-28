# 第 6 章　Java堆

[上一章](05-Profiler与Simpleperf.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](07-Native内存.md)

## 第1节　快照与对象大小

**Q1: [learning] ART 生成 HPROF 时为何暂停托管线程？**

`art/runtime/hprof/hprof.cc` 的 `DumpHeap()` 先进入与 GC 互斥的 `ScopedGCCriticalSection`，再创建 `ScopedSuspendAll(..., true /* long suspend */)` 停止其他托管线程，使对象和引用在遍历期间保持一致。`Hprof::Dump()` 在这个暂停范围内执行两遍——第一遍用计数输出器计算整体大小和最大 record 大小，第二遍写正式数据，停顿覆盖计数遍历、正式遍历和文件输出（AAOS13 源码核对）。

所以代价远不止“扫一遍对象”，耗时随对象数、字段与数组数据量、存储速度和 Bitmap 内容变化，没有一组“每 100 MB 几秒”的数字能跨设备成立。文件头 magic 是 `JAVA PROFILE 1.0.3`，对象 ID 宽度为 4 字节（AAOS13 源码核对，注释明确 hprof-conv 按 4 硬编码）。`HEAP_DUMP_INFO` record 把对象归入 `HPROF_HEAP_APP`（含 app image）、`HPROF_HEAP_ZYGOTE`、`HPROF_HEAP_IMAGE` 三个空间。

zygote 和 boot image 对象通常不是应用泄漏的分配主体，但会出现在 GC Root 路径中、其类与字符串 record 也可能被其他对象引用，直接删除这些二进制区段会得到引用断裂、无法解析的文件——KOOM 一类工具用配套的裁剪器和补全器维护引用关系，手工裁剪前必须理解这一点。

**Q2: [learning] Perfetto 堆快照与 ART HPROF 有何区别？**

两者都来自 ART 托管堆，但产物和停顿边界不同：完整 HPROF（`am dumpheap`、`Debug.dumpHprofData()`）保存类、对象、字段、数组、字符串与 GC Root，能回答“某个字段保存了什么”。`android.java_hprof`（Android 11+ 数据源）只记录类型、对象大小、GC Root 与引用关系，直接写成 protobuf `HeapGraph` 包，不保存实例基本类型字段值、字符串内容、基本类型数组字节和 Bitmap 像素，因此文件更小、隐私面也更小，且能与同一 trace 里的 GC、调度事件做时间对齐。

管线（AAOS13 源码核对关键点）：Perfetto 的 `JavaHprofProducer` 找到目标并授权后发送 `__SIGRTMIN + 6` 信号（`art/perfetto_hprof/perfetto_hprof.cc` 中 `kJavaHeapprofdSignal`），ART 插件的信号处理器只向 pipe 写通知，专用监听线程再进入 GC 临界区、执行 fork——父进程随后尽快恢复托管线程，派生出的子进程遍历 fork 时刻的堆副本并输出 `HeapGraph`。fork 采用写时复制：采集仍有 fork、页表、页面复制、子进程内存与序列化开销，不能描述成零成本。

数据里的 `native_size` 只覆盖 `NativeAllocationRegistry` 为部分 Java 对象登记的原生内存，不能替代 heapprofd 的 native 分配采样。能否采集由 Perfetto 侧的 `CanProfile()` 按 build type、UID 与 manifest 属性判定，与 `am dumpheap` 的权限模型不是同一套。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q14 -->

**Q3: [learning] 如何读对象大小、保留大小与根引用路径？**

对象自身大小只计算该对象，保留大小估计它失去可达性后可一并释放的内存，根引用路径解释它为何仍然存活。

1. **Shallow Size**：对象自身在托管堆占用的字节，受对象头、对齐和压缩引用影响，不能按字段数硬算。
2. **Retained Size**：该对象不可达后预计可一并回收的受支配对象总量。
3. **GC Root path**：从 GC Root（活跃线程、JNI 全局引用等）到对象的引用链。

泄漏归因主要看 Retained Size 和 GC Root path。单看 Shallow Size 会低估像素位于 native 堆的图片对象。

可复现检查按以下顺序执行：

1. 固定初始页面与进程状态，并执行同一生命周期动作多轮。
2. 等待异步任务与动画结束，再采集 heap dump。
3. 查找应已销毁的 Activity、Fragment View、listener 或缓存条目。
4. 沿 GC Root path 找生命周期更长的持有者。
5. 修复后重复同一脚本，比较实例数与保留图。

单个实例存活不一定是泄漏，系统、输入法或动画可能短期持有。证据要同时满足“越过预期生命周期”与“稳定引用链”。缓存、积压与泄漏要用释放动作后的回落区分。关闭页面或裁剪缓存后仍不降，才支持持有问题。

<!-- 来源：03-resource-domains/01-memory-performance.md · Q2 -->

**Q4: [learning] allocation tracking 与 heap dump 分别回答什么问题？**

allocation tracking 回答一段时间内谁在分配，heap dump 回答采集时谁还持有对象。

1. 排查频繁 GC，按类和调用栈比较分配次数、字节数和回收次数。大量快速回收的对象提示分配压力，采样模式可能漏掉短命对象。
2. 排查页面退出后内存不降，重复操作后查看堆快照，结合保留大小与从 GC Root 到目标的引用链查持有者。
3. 若分配集中在 Binder 的 `execTransact → onTransact → dumpMemInfo`，先核对是否来自工具查询。将这类开销单列，避免当作业务热点。

## 第2节　不可达对象与原生引用

**Q5: [learning] 对象不可达后为何仍占堆？**

对象失去最后一条强可达路径后，回收器仍要完成相应的回收工作。不同 GC 算法回收空间的方式不同，分配量也不会随引用断开立即下降。

1. 看从 GC Root 到对象的完整路径，区分强弱引用。两个不可达对象可以互相引用，存在入边无法证明仍然可达。
2. 核对采集入口是否先触发 GC。等待业务清理和一次有效 GC 后再对比实例数与引用链，不能只看等待时长。
3. 对象空间可复用后，分配器仍可能保留对应页面，RSS 未必立即回落。

**Q6: [learning] 手写 HPROF 解析时怎样定位持有者并校准失步？**

HPROF 是带长度字段的二进制记录流，文件头声明对象标识符宽度。堆段记录包含 root、实例、对象数组与基本类型数组。解析器应按格式规范和文件声明的宽度读取记录，不能硬编码某种 ART 版本的 ID 长度、字段偏移或对齐方式。

持有者分析通常分两步：先建立字符串、类与对象索引，再从 root 和对象引用中追踪目标 ID 的可达路径。校准时用成熟解析器核对记录数、类名与对象数，并检查每条记录的长度是否正好消费到边界。偏移不一致时回看出错位置附近的 tag、长度和载荷，不要猜测未知子记录的固定大小。

原始 HPROF 可用于理解格式或构建专用离线工具。若目标只是分析引用链，优先使用 Android Studio 或成熟 HPROF 解析库。底层 root 类型和 ART 私有记录可能随运行时版本变化。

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
3. 需要脚本批量统计时，使用能解析目标 ART HPROF 版本的格式解析器，仅在工具要求标准 Java 格式时经 `hprof-conv` 转换，并与 Android Studio 界面交叉验证。不要硬编码 Bitmap 字段偏移或依靠字节模式搜索推导对象布局。

Native Size 适合核对 Bitmap 像素内存，不能据此归因其他 native 或图形分配。

## 第3节　进程内存与回落

**Q9: [learning] Debug.MemoryInfo 的 App Summary 口径是什么？**

App Summary 按 Java 堆、Native 堆、图形等类别汇总内存。AAOS 13 中 `Debug.MemoryInfo.getMemoryStats()` 可读取相应的 `summary.*` 指标。

1. 各分类并非简单相加的堆分配字节数。例如 Native Heap 摘要取 native 私有脏页，不能据此计算未释放的 malloc 请求量。
2. `ActivityManager.getMemoryClass()` 给出应用堆预算的近似值，单位 MB。它与进程总 PSS 的范围不同，不能相除计算堆使用率。
3. Android 10 起普通应用用 `ActivityManager.getProcessMemoryInfo()` 只能取得本 UID 的有效数据，频繁查询可能返回缓存值。

**Q10: [learning] dumpsys meminfo 的几种内存指标如何区分？**

按问题选择口径。比较进程总体驻留量时先看 PSS，排查可疑增长时再看分类和私有页。

1. **PSS** 将私有驻留页全额计入，共享页按共享进程数分摊。
2. **RSS** 统计进程映射的全部驻留页，共享页会在多个进程中重复计入。
3. **Private Dirty / Private Clean** 分别统计已修改和未修改的独占页。检查脏页的增长来自 Java 堆、Native 堆还是匿名映射。
4. **SwapPss** 统计分摊到进程的换出页。后台驻留量下降时，同时核对 PSS 与 SwapPss。

上述 PSS 指驻留部分。AAOS 13 的 `ActivityThread` 打印 TOTAL 时调用 `Debug.MemoryInfo.getTotalPss()`，已加上 SwapPss，不能重复相加。先读汇总区的 TOTAL PSS，再看 Java Heap、Native Heap、Graphics 等分类，最后查详细映射和对象计数。Graphics 为 0 也可能是设备未提供有效统计。对象计数反复上涨是追查引用链的线索。

共享库被另一个进程映射后，本进程分摊的 PSS 可能下降，即便自己的对象没有减少。比较前后要同时记录共享进程与私有页变化。

依据：Android Developers dumpsys 文档。

**Q11: [learning] 如何从 dumpsys meminfo 可靠提取总 PSS？**

输出中可能同时有摘要文本和详细表格的 TOTAL 行。固定列位或只匹配 TOTAL 容易读错。应检查字段结构。对于第二字段为数字的详细数据行，可用：

```bash
awk '$1=="TOTAL" && $2 ~ /^[0-9]+$/ {print $2}'
```

第一个条件限定行首为 TOTAL，第二个条件排除 `TOTAL PSS:` 等第二字段非数字的行。配套纪律：序列采样按固定间隔使用同一解析式。每个检查点把完整输出落盘，后续的分类对账与 Objects 区分析都要用原始文件，不能只存提取后的数字。

**Q12: [learning] 后台进程 PSS 回落能证明内存已释放吗？**

不能。页面换出、共享页分摊变化和对象回收都可能改变统计值。

1. 先核对 PSS 字段口径。AAOS 13 的 TOTAL PSS 已含 SwapPss，分析驻留变化时要扣除可用的 SwapPss，再与 RSS 和私有页交叉验证。
2. 若驻留部分下降而 SwapPss 上升，优先检查换出。zram 实际物理占用还受压缩率与元数据影响。
3. 判断业务内存是否释放，还需在恢复相同前台场景后比较存活对象、引用链或未释放的原生分配。
