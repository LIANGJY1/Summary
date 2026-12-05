# Java 堆转储与进程内存概要

> 合并 Java 堆转储与进程内存概要。

## 第一章 Java 堆转储

**Q1: [learning] ART 生成 HPROF 时为什么整个采集期间都处于停顿？"app/zygote/image"堆空间归类对裁剪文件有什么约束？**

`art/runtime/hprof/hprof.cc` 的 `DumpHeap()` 先进入与 GC 互斥的 `ScopedGCCriticalSection`，再创建 `ScopedSuspendAll(..., true /* long suspend */)` 停止其他托管线程，使对象和引用在遍历期间保持一致。`Hprof::Dump()` 在这个暂停范围内执行两遍——第一遍用计数输出器计算整体大小和最大 record 大小，第二遍写正式数据，停顿覆盖计数遍历、正式遍历和文件输出（AAOS13 源码核对）。

所以代价远不止“扫一遍对象”，耗时随对象数、字段与数组数据量、存储速度和 Bitmap 内容变化，没有一组“每 100 MB 几秒”的数字能跨设备成立。文件头 magic 是 `JAVA PROFILE 1.0.3`，对象 ID 宽度为 4 字节（AAOS13 源码核对，注释明确 hprof-conv 按 4 硬编码）。`HEAP_DUMP_INFO` record 把对象归入 `HPROF_HEAP_APP`（含 app image）、`HPROF_HEAP_ZYGOTE`、`HPROF_HEAP_IMAGE` 三个空间。

zygote 和 boot image 对象通常不是应用泄漏的分配主体，但会出现在 GC Root 路径中、其类与字符串 record 也可能被其他对象引用，直接删除这些二进制区段会得到引用断裂、无法解析的文件——KOOM 一类工具用配套的裁剪器和补全器维护引用关系，手工裁剪前必须理解这一点。

<!-- 来源：00-methods-and-tools/02-profiling-tools.md · Q14 -->

**Q2: [learning] Perfetto 的 android.java_hprof 与完整 ART HPROF 差在哪？它的 fork 管线为什么停顿更短但仍不是零成本？**

两者都来自 ART 托管堆，但产物和停顿边界不同：完整 HPROF（`am dumpheap`、`Debug.dumpHprofData()`）保存类、对象、字段、数组、字符串与 GC Root，能回答“某个字段保存了什么”。`android.java_hprof`（Android 11+ 数据源）只记录类型、对象大小、GC Root 与引用关系，直接写成 protobuf `HeapGraph` 包，不保存实例基本类型字段值、字符串内容、基本类型数组字节和 Bitmap 像素，因此文件更小、隐私面也更小，且能与同一 trace 里的 GC、调度事件做时间对齐。

管线（AAOS13 源码核对关键点）：Perfetto 的 `JavaHprofProducer` 找到目标并授权后发送 `__SIGRTMIN + 6` 信号（`art/perfetto_hprof/perfetto_hprof.cc` 中 `kJavaHeapprofdSignal`），ART 插件的信号处理器只向 pipe 写通知，专用监听线程再进入 GC 临界区、执行 fork——父进程随后尽快恢复托管线程，派生出的子进程遍历 fork 时刻的堆副本并输出 `HeapGraph`。fork 采用写时复制：采集仍有 fork、页表、页面复制、子进程内存与序列化开销，不能描述成零成本。

数据里的 `native_size` 只覆盖 `NativeAllocationRegistry` 为部分 Java 对象登记的原生内存，不能替代 heapprofd 的 native 分配采样。能否采集由 Perfetto 侧的 `CanProfile()` 按 build type、UID 与 manifest 属性判定，与 `am dumpheap` 的权限模型不是同一套。

<!-- 来源：03-resource-domains/01-memory-performance.md · Q2 -->

**Q3: [learning] heap dump 的 Shallow Size、Retained Size、GC Root path 各回答什么？怎样做一次可复现的泄漏检查？**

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

**Q4: [learning] 没有 MAT 时，如何用脚本从 hprof 统计各尺寸 Bitmap？**

root 设备上 am dumpheap 对非 debuggable 应用同样可用，产物经 hprof-conv 转换后可脚本解析；当全流式解析被格式变体卡住时，按实例记录的固定布局做字节模式扫描是更抗造的捷径。

1. 抓取与转换：导出后用 SDK 自带的 hprof-conv 转换，消除 ART 与标准格式的差异（如标识符宽度）。
2. 类型表是第一坑：HPROF 基本类型号为 4=boolean、5=char（2 字节）、6=float、7=double、8=byte、9=short、10=int、11=long；把类型号直接当尺寸用、或把 5 号 char 当 double 按 8 字节跳过，解析流会整体失步——这是手写解析最常见的错误。
3. 布局差异：不同设备的 hprof-conv 对基本类型数组的字段顺序存在差异（实测某车机为"元素数在前、类型在后"）；解析前取小样本人工核对字节，不要假设单一规范布局。
4. 模式扫描法：实例记录布局固定为"标签 0x21 + 对象 id + 栈序号 + 类 id + 字节长 + 字段区"。先由 LOAD_CLASS 记录建立类 id 与类名映射，再把目标类 id 连同前置标签字节做全文搜索，命中处按布局读出字段区，即可绕过全流解析直接统计。
5. 字段定位：不同版本 Bitmap 的字段偏移有差异，用统计法定位——把全部实例的字段区并排打印，取值恒为 160 的字是密度，在合理值域（如 24/130/720）内变化的两处即高与宽，再用已知布局尺寸交叉验证。
6. 适用边界：手写解析是黑盒环境的退路，有 Android Studio 时优先用其 heap dump 界面，读数等价且零实现成本；脚本的价值在于可批量执行、可自动化对比前后两个状态。

依据：Android 14 模拟器与某车机真机（Android 13）实测。

**Q5: [learning] allocation tracking 与 heap dump 各回答什么问题，调用栈视图里怎么识别剖析工具自身的测量开销？**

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

**Q6: [learning] 对象已经不可达，为什么 heap dump 和 meminfo 里仍占内存，怎么判定是"待回收垃圾"还是"仍被持有"？**

释放最后引用只让对象变得可回收，真正回收发生在 GC 的 sweep 阶段；"释放"与"sweep"之间对象不可达但字节仍占堆，meminfo 的 Alloc 与未先 GC 的 heap dump 都会计入它。判定方法是看 heap dump 里该对象的 GC root 与入边引用：两者皆无即待回收垃圾，任一存在即仍被持有。

从可达性到回收的机制链：

1. **可达性判定：**GC 以对象能否从根集合（线程栈、静态字段、JNI 引用等）到达决定可回收性；不可达对象不会立即 freeing，要等 sweep 阶段。
2. **触发条件：**ART 并发 GC 主要由分配压力与空闲维护触发；实测某进程退后台后不再有新分配，9 个共 59 MB 的大数组在释放后超过 7 分钟仍未被回收——无分配的闲置进程可以长时间等不到回收触发。
3. **记账口径：**分配器在 sweep 时才递减 Alloc，所以回收前 meminfo 的 Dalvik Alloc 仍包含这批垃圾，showmap 中对应的大对象空间映射也仍驻留。

同一时点两种抓取工具结论不同的原因：

1. **命令行 am dumpheap：**不先触发 GC，dump 包含不可达尸首，适合观察"刚被释放还没回收"的状态。
2. **Android Studio 的 heap dump：**抓取流程会先 GC；实测同一时点界面显示对象仍被引用持有、同进程命令行 dump 显示无任何 root，差异正来自是否先 GC。它给出的是活视图。
3. **两者不矛盾：**分别是"回收前"与"回收后"的快照；读数冲突时先问是否先 GC，再比较。

实操判定步骤：

1. 抓 heap dump，查目标对象的 root 类型与入边引用：全为零即待回收垃圾。
2. 与 meminfo 时间线对账：Alloc 含未回收垃圾，会高于真实活对象值。
3. 切回前台或等待一次 GC 后再抓：目标消失即确认垃圾；仍在且带 root 则转持有链分析。
4. 物理页视角：Java 大对象独立 mmap，sweep 后 munmap 立即归还系统，所以这类占用会自愈；真正要回答的是峰值为什么这么大、为什么分配这么多份。

依据：Android 14 模拟器与某车机真机（Android 13）实测。

**Q7: [learning] 手写解析 heap dump 做持有者归因时，记录结构与 root 类型是什么，解析失步怎么校准？**

hprof 是"字符串表 + 类表 + 堆指针图"的二进制快照：顶层为 tag-长度-body 的记录流，堆内容集中在堆段记录内，段内子记录分 root 与对象定义两类；持有者归因就是对目标对象做两遍扫描重建入边。该格式无校验和，错一个字节后面全部雪崩，且常常不报错、只安静地输出空结果，所以失步必须靠失败点 hexdump 的步长校准，不能猜。

三层结构：

1. **文件头：**格式串（如 `JAVA PROFILE 1.0.3`）、标识符宽度、时间戳；记录流从头部之后开始，不是偏移 0。
2. **顶层记录流：**`0x01` 字符串表（id 到文本，所有名字都经它间接引用）、`0x02` 类登记（类对象 id 绑定名字 id）、`0x0C` 与 `0x1C` 堆段记录。
3. **段内子记录：**root 类有 `0x01` JNI 全局引用（id 加引用 id）、`0x02` JNI 局部与 `0x03` Java 栈帧（均 id 加线程号加帧号）、`0x05` sticky class（id）、`0x08` 线程对象（id 加线程号加序号），以及 `0x8D` 等只带 id 的老规格扩展子类型；对象定义类有 `0x20` 类字段表、`0x21` 实例（类 id 加字段原始字节）、`0x22` 对象数组（元素 id 序列）、`0x23` 基本类型数组（长度加数据）。

两遍扫描法：

1. **第一遍建目标：**字符串表、类表；把超过尺寸阈值的基本类型数组与目标类实例记入目标 id 集合。
2. **第二遍收入边证据：**带目标重扫全堆，记录四类证据：root 命中（带 root 类型与线程号）、实例 object 型字段命中（持有者类与字段名）、对象数组元素命中、静态字段命中；四类全零即该对象不可达。
3. **字段切分：**实例字段字节按类字段表切槽：祖先类在前、声明顺序、宽度按类型（对象引用等于标识符宽度、int 4 字节、long 8 字节、boolean 1 字节，并按对齐）；object 型槽位的值即指向其他对象的指针。

失步校准与常见坑：

1. **校准方法：**报未知子标签时，hexdump 失败点前后 64 字节，按记录步长反推真实布局；实测 9 字节步长（1 标签加 4 id 加 4 引用）证明那段记录是 JNI 全局 root，据此确定该子标签的载荷字节数。
2. **坑一，起始偏移：**记录流从偏移 0 读会把格式串首字节当第一条 tag，其"长度"吞掉整个文件，表现为"全文件只有一条记录、统计全零"的安静错误。
3. **坑二，段标签：**堆段 tag 是 `0x1C`，写成 `0x0D` 会让堆内容整体不可见，而字符串表与类表看似正常。
4. **坑三，表外子标签：**`0x8D` 一类老规格扩展 root 子类型不在表里，直接崩溃或失步。
5. **坑四，root 载荷字节数：**JNI 局部与 Java 栈帧为 id 加线程号加帧号共 12 字节，线程对象为 id 加线程号加序号共 12 字节；少算 4 字节会在记录串中段失步，把数据字节当 tag 报错。

root 类型的含义（决定"谁算活着"的起点）：

1. **Java 栈帧、JNI 局部：**某线程栈还拿着它，持有者就是那段栈上代码。
2. **JNI 全局：**native 代码注册的全局引用，持有者在 native 侧。
3. **sticky class：**被静态字段钉住。
4. 运行时内部类 root（如 `0x8D`）：被运行时内部表钉住，如 direct buffer 的注册表；这类 root 的对象在 Java 代码层永远追不到所有者，只能靠运行时抓分配调用栈定位分配点。

依据：HPROF 格式规格与本机 dump 样本的字节级校准记录。

**Q8: [learning] 引用链断在 native root 时，怎么识别匿名大数组的用途与来源？**

把数组内容本身从 heap dump 抽出来做识别：头部魔数回答"是什么格式"，内嵌元数据回答"是谁的"，同尺寸数组的字节级哈希对比回答"有几份重复"。实测案例：9 个约 6.5 MB、无 root 无持有者的匿名 byte[]，据此认定为 MiSans 字族三个字体文件、各被冗余加载 3 份。

为什么看内容与怎么抽：

1. **为什么：**持有者是 native root（JNI 全局或运行时内部表）时，Java 引用链在根处即断，静态 dump 无法回答"哪段业务分配了它"；而 hprof 的基本类型数组记录带数据字节，内容是剩下的最直接证据。
2. **怎么：**按记录长度定位目标数组，把字节写出为文件离线识别。

识别三步：

1. **看头部魔数：**魔数是文件或结构头部的固定标识字节，与扩展名无关地判定格式。实测数组头部为 `OTTO` 加表标签 `CFF ` 与 `DSIG`：`OTTO` 是带 CFF（Compact Font Format）轮廓的 OpenType 字体的 4 字节版本标签，`DSIG` 是数字签名表；再从 name 表读出字族名与版权信息，直接认定文件身份。其他常见魔数：PNG 为 `89 50 4E 47`，ZIP 为 `50 4B`，gzip 为 `1F 8B`。
2. **看熵与可读字符串：**抽样熵高于 7.3 比特每字节是压缩或加密内容。熵低且可读字符串多的是结构化明文。可读字符串常自带厂商、版本等来源信息。
3. **同尺寸数组比哈希：**全同即同一文件被重复读取多份；不同即不同数据。这一步同时区分"重复加载"与"流水线缓冲"：多阶段流水线缓冲存的是不同阶段的数据，不会字节级相同。

来源认定与边界：

1. **与仓库资源比对：**数组字节与候选资源文件逐字节比对；实测数组等于 4 字节零加完整字体文件加 3 字节填充，即带预留头部的缓冲包装形态，偏移对齐后完全吻合，确认数组是该资源文件的内存副本。
2. **结合声明文件：**资源目录与字体族声明文件交叉回答"打包几个、声明几个、引用几个"：实测打包 10 个字重、声明 3 个、引用 3 个、每个 3 份副本。
3. **边界：**内容识别回答"是什么、几份重复、来自哪个资源"，不回答"哪行代码分配"；后者要靠运行时分配调用栈录制。

依据：Android 14 模拟器与某车机真机（Android 13）实测。

**Q9: [learning] Android 8.0 及以上的堆转储中，怎样用 Native Size 核对普通 Bitmap 的解码尺寸？**

普通软件 Bitmap 的 Java 对象可能很小，像素在 Native 堆。Native Size 可用于筛选像素占用较大的实例，再以 Bitmap 的尺寸和配置对账。

1. **估算像素占用。** 1280 × 720 的 ARGB_8888 约占 3.52 MiB。行步长和缓冲复用会影响占用，仅凭字节数只能估算。
2. **核对解码结果。** 查看同一实例的宽、高、像素配置及分配容量。与目标 View 的显示尺寸对比，确认是否解码了过大的图。
3. **确认持有关系。** 多张同尺寸图同时出现时，分别检查当前页、邻页与缓存的引用链。播放器缓冲等 Native 分配需要其他工具观察。

依据为 Android Developers 的 Managing Bitmap Memory 文档及原 Android 13 车机堆转储样本。

## 第二章 进程内存概要

**Q10: [learning] Debug.MemoryInfo 的 App Summary 口径是什么？为什么 getProcessMemoryInfo() 不能高频调用？**

App Summary 是 dumpsys meminfo 的应用摘要口径。常用值回答不同问题：

1. `getMemoryStats()`：返回 `summary.java-heap`、`summary.native-heap`、`summary.graphics` 等域摘要键（AAOS13 `Debug.java` 核对）。
2. `getTotalPss()`：按比例分摊共享页，并包含已换出页的 SwapPss。
3. `getTotalUss()`：各域 Private Clean 与 Private Dirty 的总和。
4. `getMemoryClass()`：返回 MB 为单位的 ART 托管堆近似预算；它与 PSS 不是同一口径，不能相除得到使用率。

getProcessMemoryInfo() 只面向调试或进程管理 UI：官方文档明确 Android Q 起普通应用只返回调用 UID 进程的信息（其余为 0），且采样被显著限频——调用快于限频会返回上一次的数据。AAOS13 AMS 实现为按 MEMORY_INFO_THROTTLE_TIME 节流加缓存。因此它适合放在实验步骤边界或低频诊断任务中，不能放进每帧回调、紧循环或高频定时器。更短的采样周期未必产生新数据。

**Q11: [learning] dumpsys meminfo 的 PSS、RSS、私有脏页与 SwapPss 应怎样解读？**

按问题选择口径。比较进程总体驻留量时先看 PSS，排查可疑增长时再看分类和私有页。

1. **PSS** 将私有驻留页全额计入，共享页按共享进程数分摊。
2. **RSS** 统计进程映射的全部驻留页，共享页会在多个进程中重复计入。同一设备快照里 PSS 为 87.5 MiB、RSS 为 172.5 MiB。
3. **Private Dirty / Private Clean** 分别统计已修改和未修改的独占页。检查脏页的增长来自 Java 堆、Native 堆还是匿名映射。
4. **SwapPss** 统计分摊到进程的换出页。后台驻留量下降时，同时核对 PSS 与 SwapPss。

先读汇总区的 TOTAL PSS，再看 Java Heap、Native Heap、Graphics 等分类，最后查详细映射和对象计数。Graphics 为 0 也可能是设备未提供有效统计。对象计数反复上涨是追查引用链的线索。

依据为 Android Developers 的 dumpsys 文档及 Android 14 模拟器、Android 13 车机样本。

**Q12: [learning] 从 dumpsys meminfo 输出提取总 PSS，直接搜 TOTAL 为什么会出错，怎么写才可靠？**

输出里有两类含 TOTAL 的行：汇总区尾部的 TOTAL PSS： 87537 是给人读的文本行，详细表尾的 TOTAL 87537 58184 ... 才是数据行，且数据行的列宽随数值位数变化，固定列位或简单匹配 TOTAL 都会拿错。可靠提取式：

```bash
awk '$1=="TOTAL" && $2 ~ /^[0-9]+$/ {print $2}'
```

第一个条件排除文本行（其第二字段是 PSS： 而非数字），正则再排除异常行。配套纪律：序列采样按固定间隔使用同一解析式；每个检查点把完整输出落盘，后续的分类对账与 Objects 区分析都要用原始文件，不能只存提取后的数字。

依据：Android 14 模拟器与某车机真机（Android 13）实测。

**Q13: [learning] 后台闲置进程的 PSS 回落，为什么不能全部当成释放？**

后台进程的 PSS 下降可能来自换出。启用压缩交换时，部分匿名页可进入 zram，而原有驻留页被释放。

1. 同时记录 PSS 和 SwapPss。前者反映驻留量，后者反映进程分摊的换出量。两者相加可辅助比较驻留与换出的逻辑规模。
2. 核对进程状态与各内存分类。某 Android 13 车机样本的 SwapPss 达 43.9 MiB，单看 PSS 会低估其保留的匿名页。zram 实际消耗还受压缩率与元数据影响。
