# ART

> 学习资料（文章模式沉淀）。主线：ART 运行时职责、执行方式演进（AOT/JIT/profile 指导）、GC 演进与 Mainline 化。堆空间与 GC 机制深挖见 [../07-内存与存储/01-内存管理.md](../08-内存与存储/01-内存管理.md)；类加载与 JNI 链接由本册对应主题覆盖，实用调试题按 AOSP 近版源码镜像核对。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] Android 中的 ART 如何理解？**

ART（Android Runtime）是 Android 的应用运行时：负责 dex 字节码的解释与编译执行、内存管理与 GC、线程管理，以及 JNI 调用支持。Android 5.0 起全面取代 Dalvik，每个应用进程都从 Zygote fork 继承一份 ART 实例，在架构分层中属“原生库与 ART”层。Dalvik 为 32 位 CPU 设计，ART 支持 64 位并兼容 32 位。

理解它的三个关键演进：

1. **执行方式从 JIT 到混合编译**：Dalvik 只边解释边 JIT。ART 早期（Android 5.0/6.0）改为安装期全量 AOT，安装慢、占空间。Android 7.0 起转为 JIT + 基于 profile 的后台 AOT，兼顾安装速度与运行性能。
2. **GC 持续演进**：Dalvik 用 Mark-Sweep；早期 ART 改进回收把 GC 暂停次数由 2 次减到 1 次，再到并发复制（CC）回收把暂停降到毫秒级，但 GC 仍是掉帧与内存抖动分析的常客。
3. **ART 本身可更新**：Android 12 起 ART 作为 Mainline 模块（APEX）可独立于整机 OTA 更新，同版本号设备的 ART 行为可能不同，分析运行时问题要同时记录模块版本。

对开发的落点：启动与卡顿优化常落在 ART 上——baseline profile 让关键路径提前 AOT 化，GC 抖动要查对象分配与内存泄漏。

**Q2: [learning] Dalvik 与 JVM 有什么区别，为什么专为移动设备设计？**

Dalvik（DVM）是 Google 为 Android 专门实现的 Java 语言虚拟机，不按 JVM 规范实现：类文件格式与指令集都不同，针对嵌入式设备低速 CPU、内存受限的特点专门优化。每个应用对应一个独立的 DVM 实例（独立进程空间），由 Zygote fork 快速提供并共享只读系统库内存。

1. **输入与转换**：Java 源码先由标准编译器编成 .class，再由 dx 工具解析、合并多个 .class，转换为基于寄存器的字节码并优化，生成 .dex（Dalvik Executable）。
2. **.dex 与 .class**：一个 .class 只含一个类，一个 .dex 可含若干个类，各类重复的字符串与常量只保存一次，节省空间——包含相同类的未压缩 dex 通常比已压缩的 jar 还小。
3. **寄存器与栈**：JVM 基于操作数栈，出入栈指令多、指令紧凑；DVM 基于虚拟寄存器，显式指定操作数，单条指令更大但指令数量更少。虚拟寄存器存放在运行时栈中，本质是一个数组；每个线程仍有自己的 PC 与调用栈，方法调用以帧为单位保存。
4. **执行方式**：解释器按取指—解码—执行的循环逐条解释字节码，有 Portable（C）与 Fast（汇编）两种实现；JIT 把热代码编译为 Native Code 安装到内存区，再次执行直接跳转机器码。
5. **内存与本地交互**：内存分配基于 dlmalloc，GC 用 Mark-Sweep；经 JNI 与 C/C++ 本地代码互调，复用既有本地库并控制硬件。

边界：DVM 自 Android 5.0 起被 ART 取代，上述机制是理解 ART 演进（安装期 AOT → JIT+profile 混合编译）的历史基线。

**Q3: [learning] 类加载的 define、verify、initialize 三步各做什么？loadClass 与 Class.forName 的差别落在哪一步？**

define/link 把字节流变成运行时 Class 结构并完成验证与链接，initialize 执行 `<clinit>`。`ClassLoader.loadClass` 只做到 define/link、不触发初始化，`Class.forName(name)` 默认 initialize=true 会执行 `<clinit>`。

前提：`<clinit>` 有副作用（静态块、静态字段赋值），触发时机影响行为。机制：ART 的类状态沿 loaded→resolved→verified→initialized 推进，验证失败可软回退解释器。要“只加载不初始化”时用 `Class.forName(name, false, loader)`。结果：反射工具选 API 要明确目的——拿 Class 对象用 loadClass，需要静态初始化副作用才用 forName(true)。

**Q4: [learning] ART 怎么加速跨 ClassLoader 的类查找？DelegateLastClassLoader 的查找顺序特殊在哪？自定义加载器会失去什么？**

API 37 上 ART 的 `FindClassInBaseDexClassLoader` 对“已知形状”的加载器走原生快路径，直接在 boot classpath 与 dex 数组上查找，省去 Java 层委派递归。但只识别精确类型：PathClassLoader/DexClassLoader、InMemoryDexClassLoader、DelegateLastClassLoader。DelegateLastClassLoader 的特殊点是 boot classpath 仍最先查，其次自身 dex，最后才父委派——child-first 只对非 boot 类生效。

机制：快路径按精确类型匹配，避免对未知加载器结构做错误假设，包装器或自定义加载器回退 Java 路径。结果：自定义 ClassLoader 失去快路径。需要 child-first 语义（类隔离、热修复场景）选 DelegateLastClassLoader，但 boot 类永远不可被覆盖。

**Q5: [learning] Android 的系统 ClassLoader 有哪几种，PathClassLoader 与 DexClassLoader 有什么区别？**

Android 的 ClassLoader 加载的是 dex 文件。系统类加载器主要有 BootClassLoader、PathClassLoader、DexClassLoader 三种，后两者都继承 BaseDexClassLoader；ART 下两者能力已无实质区别。

1. **BootClassLoader**：ClassLoader.java 内的包级类（单例），加载 Android Framework 层类，应用无法直接访问。它是 PathClassLoader 等的父加载器，位于委派链顶端。
2. **PathClassLoader**：应用默认类加载器，加载已安装 APK 中的 classes.dex。
3. **DexClassLoader**：历史上用于加载任意指定 dex 及 jar/zip/apk 中的 classes.dex，构造需传 optimizedDirectory（dexopt 产出目录）。
4. **历史差异的由来**：Dalvik 时代 optimizedDirectory 为 null 时默认用 /data/dalvik-cache，应用对该目录无写权限，所以 PathClassLoader 只能加载已安装 APK 的 dex；DexClassLoader 可指定可写目录释放 odex。ART 改为安装期 dex2oat 生成 OAT，加载不到 oat 时回退原 dex，两者都能加载任意 dex。
5. **差异消失**：optimizedDirectory 自 API 26（Android 8.0）起废弃无效，A13 的 DexClassLoader 构造直接把该参数丢弃、硬编码传 null（按 AAOS13 libcore 源码核对）——两者没有任何区别，新代码不必纠结选型。

**Q6: [learning] 双亲委派模型怎样工作，BaseDexClassLoader 怎样从 dex 中找到类？**

双亲委派：加载类时先查已加载缓存，未命中不自己找，而是递归委托父加载器，直到顶层；顶层找不到再逐级向下，最后才由自己的 findClass 查找。优点是避免重复加载（父加载器已加载的类子加载器不必再加载），以及安全性——防止核心 API 库被自定义加载器篡改。

1. **loadClass 流程**（按 AAOS13 libcore ClassLoader.java 核对）：`findLoadedClass(name)` 查缓存（native 方法）→ 有父加载器则 `parent.loadClass(name, false)`，无父则 `findBootstrapClassOrNull(name)` → 向上委托全部未命中（c == null）才调自己的 `findClass(name)`。应用自定义类在 APK 的 dex 里，父加载器找不到，最终由 PathClassLoader 的 findClass 命中。
2. **findClass 落点**：PathClassLoader 未重写 findClass，实现在 BaseDexClassLoader：`pathList.findClass(name, suppressedExceptions)`，pathList 是构造时创建的 DexPathList。
3. **DexPathList 结构**：构造时 `splitDexPath` 把可能多个的 dex 路径拆成 List<File>，`makeDexElements` 生成 Element[]——一个 dex 文件对应一个 Element。
4. **查找循环**：DexPathList.findClass 遍历 dexElements，取 `element.dexFile` 在具体 dex 中找类，找到返回、找不到返回 null。

边界：ART 对已知形状的加载器（PathClassLoader/DexClassLoader 等）有原生快路径，直接在 boot classpath 与 dex 数组上查找、省去 Java 层委派递归；自定义加载器回退上述 Java 路径。

**Q7: [learning] DEX 文件里如何定位一个类？Startup Profile 的 DEX 布局优化为什么能加快启动、从哪个 AGP 版本默认开启？**

先按类描述符在 TypeLookupTable 里哈希定位 class_def，未命中再从 type_id 起顺序扫描（不是二分查找）。Startup Profile 是 Baseline Profile 的子集，构建期按它重排 DEX 类布局、把启动路径聚拢，官方口径比只用 Baseline Profile 启动再快 15%–30%。DEX 布局优化从 AGP 8.1 起可用（dexLayoutOptimization）、8.3 起默认开启（已与 developer.android.com 核对）。

DEX 查找成本受目标类在文件中的位置影响，顺序扫描尤其受布局影响。Startup Profile 只能由启动测试生成，库不能直接贡献。启动代码集中在首个 `classes.dex` 时，布局优化更容易影响启动期读取。Baseline Profile 提供 AOT 编译输入，Startup Profile 调整构建期 DEX 布局，两者解决不同问题，可以同时使用。

**Q8: [learning] 应用侧可用哪几种编译过滤器？speed-profile 没有 profile 时会发生什么？**

ART Service（Android 14 起管理应用 dexopt）只对应用暴露 verify、speed-profile、speed 三种。speed-profile 依赖 profile 指导，没有可用 profile 时实际生效的过滤器回退为 verify——只验证不编译（已与 source.android.com 的 ART Service 文档核对）。

前提：过滤器决定验证与编译的范围，speed-profile 只编 profile 覆盖的方法。机制：新装应用无 profile、baseline profile 未就位时无热点可依，回退 verify 是官方设计而非异常。查询实际生效值用 `adb shell cmd package art dump`。结果：安装后首启走解释与 JIT 不代表配置错误。要首启即有 AOT，必须让安装时就有 profile 可用（Baseline Profile 途径）。

**Q9: [learning] pm.dexopt.* 各场景的默认过滤器是什么？“安装后第一次启动慢”的完整链路怎么解释？**

Android 14 及以上的 ART Service 按 dexopt reason 选择默认 compiler filter。标准默认值如下，产品可以按设备策略覆盖：

1. `pm.dexopt.first-boot=verify`：首次启动后的 dexopt 只验证 DEX，不生成常规 AOT 机器码。
2. `pm.dexopt.boot-after-ota=verify`：整机 OTA 后按 verify 处理应用代码。
3. `pm.dexopt.boot-after-mainline-update=verify`：Mainline 模块更新后按 verify 处理应用代码。
4. `pm.dexopt.bg-dexopt=speed-profile`：后台 dexopt 根据可用 profile 编译热点方法。profile 不可用时回退 verify。
5. `pm.dexopt.inactive=verify`：对不活跃应用执行降级时采用 verify。
6. `pm.dexopt.cmdline=verify`：命令行请求未显式指定其他 filter 时采用 verify。
7. `pm.dexopt.shared=speed`：为被其他应用共享使用、通常不能使用本地 profile 的应用提供回退 filter。

安装后首次启动偏慢的一条常见链路是：安装期按 verify 验证，运行时 JIT 采集热点，之后后台任务才按可用 profile 做 speed-profile 编译。A/B OTA 设备还可在重启前对新系统中的应用执行编译，让结果在切换系统槽位后可用。这取决于设备是否启用相应后台 OTA dexopt 流程。

因此首启优化不能只等待后台 dexopt。要让安装期有热点编译输入，需要在安装时提供 Baseline Profile，并确认设备实际编译记录。后台优化是否完成则查该 job 的执行结果和 dexopt 记录。以上默认值见 AOSP《ART Service configuration》，ART Service 自 Android 14 起可用，Android 13 及以前应查 Package Manager 对应版本的配置。

**Q10: [learning] AOT 编译产物何时失效？vdex 记录的验证信息怎么被复用？**

失效依赖是 boot classpath 构成、boot image 校验和与 classpath context（CLC）——任一变化都会让已编译码的假设失效。vdex 保存验证结果与原始 dex，CLC 变化但验证前提未破坏时，dexopt 可复用验证、只重编代码。

前提：AOT 码可能内联 BCP 方法，BCP 变化即内联假设失真。机制：依赖检查按（BCP 指纹、boot image checksum、CLC）比对，通过则直接复用旧产物。结果：ART 模块是 BCP 的一部分，模块更新会触发大面积后台重编。排查设备“突然大量 dexopt”先看是否刚发生过模块更新。

**Q11: [learning] ART 的反优化有哪些触发场景？单帧反优化如何执行、怎么判断健康度？**

典型触发有 inline cache 失效（新类型到达单态调用点）、边界检查消除的假设被破坏、CHA 类层次变化、调试介入（kDebugging）、方法句柄类型不匹配等。执行时编译码在守卫点插入 HDeoptimize，命中后把当前帧重建为解释器 ShadowFrame、从该帧继续解释。

前提：优化基于假设，假设破坏要有受控回退通道。机制：单帧反优化只回退当前帧，外层编译帧不动。观测用 Perfetto 的 `Deoptimizing <方法>: <原因>` 切片与 SIGQUIT 里的 deopt 计数，GC 段的 RemoveUnmarkedCode 属于 JIT 缓存清理（kMaxCapacity 64 MB 上限）。结果：反优化是正确性机制而非故障——健康度看“反优化后是否收敛（profile 更新、重编译）”，而不是追求零反优化。另注意 debuggable 构建会额外触发 kDebugging 反优化与解释器插桩，其数据不能与 release 直接对比。

**Q12: [learning] “云端下发 profile”等于“云端编译”吗？Android 编译策略的演进主线是什么？**

不等。Cloud Profile 是 Google Play 向设备分发的聚合使用 profile，指导的是设备端 dexopt，编译产物并不在云端生成。演进主线是 Android 4.4 ART 预览 → 5.0 安装期全量 AOT → 7.0 JIT 与 profile 驱动的混合 → 12 起 ART 模块化。

全量 AOT 会增加安装耗时和存储占用，纯 JIT 则可能让首次运行承担更多编译成本。混合策略在安装时验证，在运行时用 JIT 采集热点，再按 profile 在后台 AOT 编译。profile 可以来自本机使用，也可以由 Google Play 分发 Cloud Profile。Play 分发的是 profile 数据，不是云端生成的 odex。若没有可用 profile，speed-profile 会退回 verify，因此要核对编译时 profile 是否已安装。

**Q13: [learning] Android 17 ART 的分代 Concurrent Mark-Compact 与 userfaultfd 是什么关系？启用条件是什么，为什么不能承诺所有应用都降低暂停时间？**

userfaultfd 与分代回收属于不同层面。userfaultfd 是 Linux 提供的用户态缺页处理接口，可作为 ART Concurrent Mark-Compact（CMC）的一种实现路径。分代则是按对象年龄缩小常规回收范围的策略。Android 10 起，并发复制（CC）回收器已有分代能力。Android 17 增加的是 CMC 的分代能力，并非 Android 17 才首次出现分代 GC。

Android 17 `mark_compact.cc` 中的对象代际大致按以下过程推进：

1. 上次 GC 后新分配的对象进入 young 区。
2. young 对象存活后进入 mid 区。
3. 下一次 young GC 同时处理 young 与 mid，并通过 card table 追踪 old 对象指向年轻代的引用。young GC 因而仍能正确处理跨代可达性。
4. 存活的 mid 对象压缩后晋升到 old 区。full GC 覆盖整个堆并重置代际边界。

功能是否启用需同时核实实现路径、运行时选项和设备策略：

1. ART 必须走兼容的 read barrier 或 userfaultfd 实现路径。
2. 运行时 GC 选项必须启用 `generational_gc`。
3. `ShouldUseGenerationalGC()` 必须判定当前设备可使用该策略。
4. 相关 device-config 属性的默认值在对应实现中为 true。查询结果为空只表示未显式设置，不能据此判断功能关闭。

该改进可通过 Google Play 系统更新提供给 Android 12 及以上设备，因此不能仅凭系统版本低于 Android 17 就断定功能不存在。其收益也不是所有应用都相同：年轻代对象回收更频繁、单次成本可能更低，但对象存活率高、跨代引用多或堆压力大时效果会变化。验证时观察目标进程 GC 事件，对比 young/full collection 次数、暂停分布、GC CPU 时间和峰值 RSS，不要只检查属性或总 GC 次数。

**Q14: [learning] Profile、DM、SDM、SDC 四类文件分别解决什么问题？各自的版本边界是什么？**

四类文件分别承载 profile 输入、Dex Metadata、Secure Dex Metadata 和设备侧匹配信息：

1. **Profile**：Baseline、Startup 和 Cloud Profile 为构建或 ART 提供热点选择信息，三者生成方和生效阶段不同。
2. `.dm`：Dex Metadata 是 ZIP 文件，与 APK 同基名，例如 `base.apk` 对应 `base.dm`。它可携带供 speed-profile AOT 使用的 `primary.prof`，也可携带可选的 `primary.vdex` 验证数据。
3. `.sdm`：Secure Dex Metadata 携带面向特定 ISA 的云端 AOT 产物，至少含 `primary.odex`。文件名带 ISA 段，例如 `base.arm64.sdm`。SDM 使用与 APK 相同 signer 的 v3 签名。安装阶段验证该签名。
4. `.sdc`：设备端 artd 生成的 Secure Dex Metadata Cache，记录 SDM 时间戳和设备 ART APEX 版本等匹配信息。它不是签名文件，不能替代安装阶段对 SDM 的验证。

版本边界：SDM/SDC 在 Android 16 引入，Android 17 延续。AAOS 13 源码中没有 ArtManagedInstallFileHelper，因此 Android 13 不具备这一 SDM 路径。DM 更早就存在，但行为会变化：AAOS 13 的 DexMetadataHelper 会用 ZIP 内 `manifest.json` 校验包名和版本号，并提供 `pm.dexopt.dm.require_manifest` 属性。Android 17 实现已移除 manifest 读取和相关属性。不能把一版行为直接套用到另一版。

范围边界：SDM 只覆盖随 APK 打包的 primary dex，运行时动态生成或自定义 ClassLoader 加载的 secondary dex 不在支持范围。同一 APK 覆盖两种 ISA 需要两个 SDM，arm64 产物不能供 arm 进程使用。三类 Profile 也职责不同：

1. **Baseline Profile**：面向 Day-0、随 APK 发布。
2. **Startup Profile**：只影响构建期 DEX 布局，安装后的文件系统里没有 startup.prof 可查。
3. **Cloud Profile**：由分发侧生成，设备仍可能要跑 dex2oat。

**Q15: [learning] 安装一个带 SDM 的应用时，系统怎样决定跳过本机 dex2oat？SDM 无效或缺失会怎样？**

决策链是：Package Manager 完成安装事务并发起安装 dexopt，ART Service 选择 primary dex、ABI、compiler filter、Profile 与优先级，artd 作为特权辅助进程校验路径、检查现有产物并启动编译器。artd.getDexoptNeeded() 结合 APK、boot classpath、现有本地产物与 SDM 组合判断目标是否已满足：现有产物（含 SDM 产物）满足目标则无需本机 dexopt，缺失或过期才启动 dex2oat。SDM 只是 OatFileAssistant 可选择的产物位置之一，没有取代 dexopt 调度器。

安装会话先用文件名映射（去掉 .arm64.sdm 补回 .apk）与 APK v3 签名校验 SDM：文件名无受支持 ISA 后缀、找不到同基名 APK、任一侧签名无法验证或 signer 集合不同都判为无效。A17 的新验证分支将其标为删除无效文件、记 warning 后继续安装，旧分支可能直接拒绝安装——分析日志要先确认设备走哪条分支。SDM 缺失是常态：dexopt 开始前 PrimaryDexopter 会按每个 primary dex 与 ABI 调用 artd.maybeCreateSdc()，SDM 不存在时 artd 返回成功，不构成安装错误。本机编译执行后，PrimaryDexopter 会尽早删除对应 SDM 与 SDC 释放空间——这正说明 SDM 是可被本机编译结果替代的产物，即使未删，ART 的产物垃圾回收也会清理。

版本口径：材料把“应用 dexopt 调度入口迁到 ART Service”记为 Android 14 起。按 AAOS13 源码核对，本地树已有 art/libartservice（ArtManagerLocal 在 SystemServer 经 LocalManagerRegistry 注册）与 art/artd，同时 frameworks 的 DexOptHelper.java 仍在 PMS 侧——Android 13 处于过渡期，分析安装编译链路要按具体版本定位入口。

**Q16: [learning] 运行时怎么使用 SDM 里的云端 AOT 代码？为什么“SDM 文件存在”不能证明应用在执行其中的机器码？**

运行时不会在安装阶段把 SDM 解包到应用的 oat 目录：OatFileBase::OpenOatFileFromSdm() 把 ZIP 内部条目拼成 <sdm>!/primary.odex 直接加载——ODEX 来自 SDM，VDEX 来自同 APK 配套 DM 的 primary.vdex，缺少可用 DM/VDEX 时仅有 SDM 无法组成这条加载路径。抓启动 trace 时，Open sdm file <path> 这个 slice 比“oat 目录里有没有 .odex”更能说明 SDM 被运行时打开。

云端产物没有绕过兼容性检查：OatFileAssistant 仍核对 APK dex checksum、boot classpath 与 class loader context、compiler filter 是否满足请求、OAT/VDEX 状态、SDM 与 SDC 的时间戳关系（st_mtim 不一致说明 SDM 被替换过）、以及 SDC 记录的 ART APEX 版本上下文——samegrade placebo（版本号不变换入另一版 ART APEX）就靠它识别。任一条件不满足时，系统可选择较低编译级别的产物、解释执行、JIT 或安排本机 dexopt。

因此文件存在只证明安装器接收过它。确证要组合三类证据：

1. `pm art dump <package>` 的 filter/reason/location：location 指向 SDM 内 primary.odex 时证据强于 reason 字符串，但它是调试字符串、格式不保证稳定。
2. trace 中有无 dex2oat 与 Open sdm file。
3. 安装日志的 validation warning 与 artd 错误。带 -dm 后缀的 reason 也不够——源码注释明确它只表示本次调用传入过 DM，空 DM 也可能出现。

**Q17: [learning] SDM 能省掉安装期的哪些工作？为什么不能照搬“安装时间减少 40%–60%”这类百分比？**

只有 SDM/DM/SDC 与当前 APK、ISA、boot classpath 和编译目标兼容，并且满足安装目标时，系统才可能省掉本地 dex2oat。它省下的是编译工作，不是整段安装流程。

1. **可省的工作**：dex2oat wall time 和 CPU 时间、编译临时内存峰值、生成 ODEX/VDEX 的写入量，以及安装期编译消耗的热量与功耗。
2. **仍要执行的工作**：下载和安装会话写盘、APK/SDM v3 签名解析与 signer 比较、包扫描和权限更新、原生库提取或映射、fsync、SELinux 操作、SDC 创建与兼容性检查仍会发生。
3. **运行时未省的工作**：未被 AOT 覆盖的方法仍需解释或 JIT，应用本身的初始化也照常执行。因此“携带 SDM 后安装近似零成本”不成立。若安装总耗时主要在下载或包扫描，减少 dex2oat 对总时间影响有限。

不能照搬“安装时间减少 40%–60%”一类百分比。AOSP 没有定义能推出这些数字的统一基准，收益受 DEX 规模、目标 filter、CPU、存储、温控和产品安装策略影响。原本使用 verify 的设备本地编译较少，可节省的工作自然有限。冷启动变化还可能与安装耗时方向不同，因为 SDM 映射、ZIP 访问和页缺失特征可能不同于本地产物。因此要分开测量安装 wall time、首次启动和后续启动。

可用三组冷安装比较实际收益：

1. 仅安装 APK。
2. 安装 APK 与 DM。
3. 安装 APK、DM，以及 ISA 匹配的 SDM。

固定设备构建、ART APEX 版本、温度和存储余量，每组多轮并报告 P50/P90 与失败回退次数。用 `pm art dump`、`ART_DEX2OAT_REPORTED` 统计和 trace 分别确认“SDM 被接收”与“SDM 被运行时采用”，这两个检查点不能混为一谈。

**Q18: [learning] 常用的 dalvik.vm.* 调试属性有哪些？为什么改了不重启就不生效？**

ART 运行时属性由 Zygote 创建新虚拟机时读取。AndroidRuntime 会把部分属性转换为 ART 运行选项，其他属性则作为特定运行时策略输入。修改属性不会追溯改变已创建的 ART 实例，因此要让新值生效，必须重启读取它的进程，通常需要按设备策略重启 Zygote 或重启设备。

常用属性及其值如何影响运行时：

1. `dalvik.vm.checkjni`：值为 true/1 时为新建运行时启用 CheckJNI，值为 false/0 时关闭该属性控制的检查。启用后 JNI 误用可能导致进程 abort，并输出 `JNI DETECTED ERROR IN APPLICATION`。默认值受构建类型和产品配置影响，先读设备实际值，不要假定量产与 userdebug 相同。
2. **堆大小属性**：`dalvik.vm.heapstartsize` 控制初始堆大小，`dalvik.vm.heapsize` 控制堆上限，`dalvik.vm.heapgrowthlimit` 控制普通应用堆增长上限。它们的值是设备构建配置的大小值。未设置时 ART 使用目标版本与设备配置对应的默认值，不存在适用于所有设备的单一数值。增大值可能提高单进程可用堆空间，也会影响整机内存压力。
3. **JIT 属性**：在 ART JIT 可用的版本中，`dalvik.vm.usejit` 控制 JIT 是否启用，`dalvik.vm.jitthreshold` 指定方法热度计数触发 JIT 编译的阈值。阈值越低通常越早尝试编译，但增加编译工作。未设置时使用对应运行时版本的默认值。Android 14 起 profile 始终启用，Android 13 及以前的 `dalvik.vm.usejitprofiles` 才能控制 JIT profile 是否使用。
4. **Profile 属性**：`dalvik.vm.profilebootclasspath` 控制是否采集 boot classpath profile。`dalvik.vm.hot-startup-method-samples` 设置启动热点方法采样数量。前者取布尔类值，后者取数值。省略值时走对应分支默认配置，需从设备属性和 AndroidRuntime 实现确认。
5. **执行模式**：`dalvik.vm.execution-mode` 可在目标分支支持的模式中选择执行方式，常用于对照解释执行与编译行为。合法取值和默认值会随版本变化，修改前应查设备分支解析逻辑，不能把未核实的值写入设备。
6. **读取当前值**：`getprop | grep dalvik.vm` 中 `getprop` 输出系统属性，管道把结果交给 `grep`，后者筛选名字含 `dalvik.vm` 的行。该命令显示当前属性值，不证明每个值已被现存进程读取，也不会列出未设置的属性及其隐含默认值。

属性定义与版本边界见 AOSP《Configure ART》及目标分支的 frameworks/base/core/jni/AndroidRuntime.cpp。常见属性按启动时读取的机制修改后要重启相应运行时进程。不应在关键系统服务运行期间随意 stop/start Zygote。

**Q19: [learning] 怎么在设备上验证/触发 AOT 编译？“装了 baseline profile”如何确认真的生效？**

编译请求、编译结果与运行时行为要分别验证。对目标应用发起编译后，再查看 dexopt 记录，确认系统实际采用的 compiler filter 和 reason。若要确认单个方法有无机器码，还需查 OAT 内容。

1. **手动编译**：`cmd package compile -m speed-profile -f <包名>` 中 `cmd package` 调用 Package Manager shell 命令，`-m` 指定 `speed-profile` 过滤器，`-f` 要求强制重新编译，`<包名>` 替换成设备上真实安装的包名。省略 `-m` 会采用该命令/版本默认过滤器，省略 `-f` 时是否跳过已有满足目标的产物由编译器判定。
2. **查看记录**：`dumpsys package dexopt` 输出 Package Manager 记录的 dexopt 信息，可按包、ABI 查看 compilerFilter 与 compilationReason。filter 表示目标编译策略，不保证每个方法都生成了机器码。reason 需要结合设备版本解释。
3. **后台任务**：`cmd package bg-dexopt-job` 请求执行后台 dexopt job，结果受设备 idle、充电和系统调度条件影响。Android 14 起 ART Service 接管设备端应用 dexopt 的多数场景，但安装期编译仍由 Package Manager 发起调用。
4. **profile 文件**：`cmd package dump-profiles <包名>` 导出指定包的 profile。Android 14 及以上还可用对应 ART Service 提供的 `cmd art` 子命令查看或清理 profile。实际支持的子命令按设备版本查询。
5. **验证边界**：`speed-profile` 或 `speed` 只说明编译过滤器。要确认单个方法有无 AOT 机器码，应在 oatdump 输出中检查该方法，或用运行时/性能证据验证。

**Q20: [learning] oatdump 和 dexlist 是干什么的？**

两者是构建侧（宿主机）工具：oatdump 检查 OAT/boot 镜像内容——`--oat-file=app.odex` dump 应用编译产物、`--symbolize` 从 oat 提取符号表供 perfetto/simpleperf 符号化、`--dump-imt` 看接口方法表冲突。dexlist 按 `class.method` 列出 dex 中的方法。验证“某方法是否真的被 AOT 编译”，就是在 oatdump 输出里查该方法的 dex_pc → oat code 映射。

**Q21: [learning] ART 的崩溃在 tombstone 里长什么样？Perfetto 里 GC/JIT 线程的轨道怎么读？**

ART 侧 fatal 统一走 Runtime::Abort，tombstone 呈 `Abort message: 'Check failed: …'`。高频类别：CheckJNI 误用（`JNI DETECTED ERROR IN APPLICATION`，如使用已删除的全局引用）、boot 镜像/oat 版本不匹配的 CHECK（换 boot-image 或 APEX 升级残留时）、编译器/JIT 缺陷形态的 `SIGSEGV in art::…`。

1. **Perfetto 判读**：`HeapTaskDaemon` 线程上每个 slice 是一次 GC 任务，slice 密集 = 频繁 GC/内存抖动。`Jit thread pool` 空闲时长期睡在任务队列是正常态，长 slice 才是在编译热点方法。
2. **因果纪律**：判“GC 导致掉帧”要看 GC slice 与主线程 SuspendAll/慢帧是否重叠。时间相近本身不能证明因果。

**Q22: [learning] 发现旧 oat 或 vdex 文件，为什么不能断定 ART 正在使用它？**

文件存在只说明该路径有产物，不证明运行时选中并使用了它。ART 是否采用某个产物取决于对应代码、依赖、校验信息、类加载上下文和版本等条件，具体决策依实现而变化。

应保全对应 APK、split 和产物，结合 ART 日志及产物元数据核对选择过程。删除产物后异常消失也不能单独证明它是根因，因为重启、重扫或其他状态可能同时改变；删除后 ART 的行为也不必然是立即重新编译，可能采用其他执行方式。

**Q23: [learning] 车机 Launcher 目录中的 oat 产物有什么作用？**

`oat/arm64/` 存放供 ART（Android Runtime，Android 运行时）使用的应用代码优化产物。对于预装 Launcher，这些文件通常在制作系统镜像时由平台构建系统提前生成，用于减少设备运行时的部分编译和验证工作。

以本地保存的车机 Launcher 目录副本为例，按设备路径展示如下：

```text
/system_ext/priv-app/NsrLauncher/
├── NsrLauncher.apk
└── oat/
    └── arm64/
        ├── NsrLauncher.odex
        └── NsrLauncher.vdex
```

目录和文件分别承担以下职责：

1. **应用目录**：`/system_ext/priv-app/NsrLauncher/` 是示例中的预装特权应用目录。特权权限能否授予还受应用声明、授权清单和系统策略约束。
2. **APK**：`NsrLauncher.apk` 是应用包。本地副本包含清单、资源、`classes.dex`、`classes2.dex` 和 `arm64-v8a` 原生库。DEX（Dalvik Executable）是 Android 应用字节码格式。
3. **oat 目录**：`oat/arm64/` 中的 `arm64` 表示产物面向 64 位 ARM 指令集。
4. **odex**：`NsrLauncher.odex` 可包含预先编译的机器码及相关信息，供 ART 在条件匹配时使用，减少部分运行时编译工作。本地文件可识别为 AArch64 ELF，但这不能证明哪些方法已编译或正在执行。
5. **vdex**：`NsrLauncher.vdex` 保存 DEX 验证相关信息，可帮助 ART 减少重复验证，也可能包含 DEX 数据。具体内容取决于版本和构建配置。

这些产物的生成和使用过程如下：

1. **生成**：平台构建系统可在制作镜像时执行 dexpreopt（DEX 预优化），调用 dex2oat 生成产物并随镜像放入设备。安装、更新后或运行期间，系统也可能按策略在可写位置生成产物，并非每次启动都重新生成。
2. **启动**：ART 检查产物与当前 APK、运行环境等是否匹配，再决定是否使用。本地副本只能证明文件存在，不能确定它们在本项目中的生成时间或当前是否生效。
3. **缺失**：若 APK 中有可用 DEX，ART 通常仍可验证并解释执行，或使用即时编译（JIT）及其他有效产物，系统也可能按策略重新优化。因此，缺少此目录不一定导致 Launcher 无法启动，但运行耗时可能变化。
4. **替换 APK**：通过 adb push 替换 APK 不会自动更新旧产物。ART 会检查匹配情况，不匹配时可回退到其他执行方式。旧文件仍在不代表旧代码仍在运行，需结合设备上的 dexopt 状态和 ART 日志判断。

Android 13 的预优化流程可查看平台源码 `build/soong/dexpreopt/dexpreopt.go`。设备上的具体行为仍取决于项目构建配置和运行状态。
