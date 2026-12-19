# 架构与演进

> 学习资料（文章模式沉淀）。主线：托管运行时选型、ART 物理形态与演进、应用级故障隔离、Dalvik 历史基线、运行时属性。机制按 AAOS13 本地源码与模拟器实测核对。产物格式见 [DEX与产物](02-DEX.md)；Zygote 孵化见 [Zygote与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)；ART 堆与 GC 见 [内存管理](../../03-系统服务/06-内存管理/01-lmkd.md)。JVM 规范与 HotSpot 的通用语义（类加载五阶段、四种引用、GC 算法取舍等）是本目录的前置，见 [JVM 运行时](../../../04-language/java/09-JVM运行时.md)；本目录每道题以 ART 的实现为对象，题末“JVM 对照”一行说明该点在 JVM 侧的对应做法与差异。Q 序列即结构，供 atlas 同源直读。

**Q1: [done] 托管运行时是什么，Android 为何采用它？**

托管运行时（Managed Runtime）是在进程内统一接管代码执行、自动内存管理与安全检查的执行环境（如 HotSpot JVM、Android ART、.NET CLR）。Android 采用它，是为了同时满足芯片碎片化下的单一分发、百万级生态的内存安全底线与多语言统一接入。

1. **三项托管职责**：负责字节码解释/编译执行、可达性 GC 自动回收内存，以及数组越界、空指针与类加载安全校验。
2. **屏蔽硬件碎片化**：ARM64、ARMv7、x86_64 与车机异构芯片并存；通过平台无关的 .dex 中间表示与设备端按需编译，单一 APK 即可跨架构分发（对照 iOS：硬件高度统一，可直接分发目标机器码）。
3. **守住内存安全底线**：屏蔽裸指针并强制越界检查，可达性 GC 可自动回收不可达的循环引用环（对照 C/C++ 野指针越界直接 SIGSEGV，以及 iOS ARC 须手动 weak 破环）。
4. **上层语言无关**：Java 与 Kotlin 分别编成 .class 后经 D8/R8 统一输出 .dex，ART 只面向 .dex 规范。

依据：《Android ART 虚拟机》01 篇 §1.0。

**Q2: [learning] ART 的物理形态与核心演进是什么？**

ART（Android Runtime）是 Android 的进程级托管运行时，Android 5.0 起取代 Dalvik，支持 64 位并兼容 32 位。它既不是模拟整台硬件的系统虚拟机（如 KVM/QEMU），也不是独立的常驻总控进程。

1. **物理载体**：ART 是随 ART APEX 模块交付的共享库 libart.so。每个托管进程（第三方应用与 system_server）启动时各自加载 libart.so，实例化进程内唯一的 art::Runtime（独立 Java 堆、GC、类加载器与线程表）。
2. **执行引擎演进**：Dalvik 为解释加局部 JIT；Android 5.0/6.0 改为安装期全量 AOT（安装慢、占空间）；Android 7.0 起转为“解释 + JIT 采样 + Profile 驱动后台 AOT”混合模式，辅以 Baseline Profile 加速冷启动。
3. **GC 演进**：从 Dalvik Mark-Sweep 演进至 ART 并发复制（CC）收集器，消除老年代碎片并将 STW 停顿压缩至毫秒级。
4. **模块化交付**：Android 12 起 ART 作为 Mainline APEX 模块可独立于整机 OTA 更新（12 模块名为 com.android.runtime，13 起为 com.android.art），分析运行时问题须同步记录模块版本。

实测（Android 13 模拟器）：system_server 与 SystemUI 的 maps 均含 `/apex/com.android.art/lib64/libart.so`，Native 进程 surfaceflinger 无 libart 映射。

依据：《Android ART 虚拟机》02 篇 §2.0；frameworks/base/cmds/app_process/app_main.cpp:367；art/runtime/runtime.cc:822。

**Q3: [learning] ART 的主要组成部分是什么，与 JVM 的四大组成如何对应？**

典型 JVM 由四大部分组成——类加载器（ClassLoader）、运行时数据区（Runtime Data Area）、执行引擎（Execution Engine）、本地方法接口（Native Interface）；ART 承载同一套 Java 语义，组成部分一一对应，只是每部分换成自己的实现，并多出 JVM 没有的孵化底座与预置镜像。

1. **类加载子系统**：Java 层 BootClassLoader/PathClassLoader 家族按双亲委派定位 dex 记录；C++ 层 ClassLinker 把记录装配成 mirror::Class（对应 JVM 的 ClassLoader＋defineClass 能力，ART 不接受 .class 字节数组）。
2. **运行时数据区**：托管堆（各 space 组成）、线程栈、程序计数器、运行时常量池；堆由内建的 GC 子系统管理——JVM 中 GC 通常属执行引擎外围，ART 把 CC/CMC 收集器内建进运行时本体。
3. **执行引擎**：解释器＋JIT＋AOT（dex2oat 产物直接执行）的混合模式，Profile 驱动编译策略。
4. **本地方法接口**：JNI 与 Native 边界（JNIEnv、引用表、MutatorLock），应用经它调用 Android 框架的 C++ 实现。
5. **ART 特有**：Zygote 孵化底座（应用进程经 fork 继承已初始化的运行时，而非各自冷启动）与 Boot Image（核心类堆快照＋机器码，开机映射、全机共享）——标准 JVM 每个进程独立启动，没有对应物。

依据：《Android ART 虚拟机》00/02 篇 §JVM 组成对照；art/runtime/runtime.cc、class_linker.cc。

**Q4: [learning] Android 如何实现应用级故障隔离？**

Android 通过“独立 Linux 进程 + 独立 ART 实例”1:1 绑定实现应用级故障隔离，将崩溃半径限制在单个应用内部。

1. **进程级隔离机制**：每个托管进程拥有独立的虚拟地址空间、art::Runtime 与 Java 堆。应用触发 OutOfMemoryError 或未捕获异常时，仅终止自身进程并由内核回收地址空间，不影响桌面或其他应用。
2. **反事实边界**：若所有应用共享同一虚拟机与堆，任一第三方应用的溢出或崩溃都将拖垮通话、状态栏与桌面。
3. **隔离边界**：进程隔离只隔离崩溃，不隔离整机资源竞争——耗尽内存或 CPU 的进程仍会拖慢系统，需依赖 lmkd 查杀与 ANR 治理；此外 system_server 自身也是托管进程，其崩溃会引发整机软重启。

实测（Android 13 模拟器）：SystemUI 与 system_server 的 dalvik-main space 起始虚拟地址相同（继承自 Zygote fork），但容量独立（384MB 对 1GB），堆页写时复制后各自私有。

依据：《Android ART 虚拟机》02 篇 §2.0；art/runtime/runtime.cc:822。

**Q5: [learning] Dalvik 与标准 JVM 的核心区别是什么？**

Dalvik（DVM）是 Google 专为早期低速 CPU、小内存移动设备设计的 Java 虚拟机，未遵循 JVM 规范，在字节码格式、指令集与进程启动方式上均有专门改造。

1. **文件格式**：JVM 使用单类单文件的 .class；Dalvik 通过 dx 将多类合并为单一 .dex，全局去重字符串与常量表。
2. **指令集架构**：JVM 基于操作数栈，指令紧凑但条数多；Dalvik 基于虚拟寄存器（本质为栈帧数组），指令条数更少，减少内存搬运。
3. **进程孵化**：每个应用进程拥有独立 DVM 实例，由 Zygote fork 快速派生并只读共享系统类内存。
4. **执行与回收**：早期依赖解释器与 Trace JIT，内存分配基于 dlmalloc、GC 采用 Mark-Sweep（无整理易产生碎片）。

边界：Dalvik 自 Android 5.0 起已被 ART 取代，仅作为理解 ART 演进的历史基线。

**Q6: [learning] 常用 dalvik.vm.* 属性有哪些，为何修改后须重启生效？**

`dalvik.vm.*` 属性由 Zygote 创建新 ART 实例时经 AndroidRuntime 一次性读取并转换为启动选项，不会追溯更新已运行的虚拟机；因此修改后必须重启对应进程（通常重启 Zygote 或整机）才能生效。

1. `dalvik.vm.checkjni`：设为 true/1 时为新建运行时启用 CheckJNI，JNI 契约误用会触发 abort 并输出 `JNI DETECTED ERROR IN APPLICATION`（默认值依构建类型而定）。
2. **堆上限属性**：`dalvik.vm.heapstartsize`、`dalvik.vm.heapgrowthlimit`、`dalvik.vm.heapsize` 分别控制初始堆、普通应用上限与 largeHeap 上限；增大可缓解单进程 OOM，但会推高整机内存压力。
3. **JIT 与 Profile 属性**：`dalvik.vm.usejit` 控制 JIT 开关，`dalvik.vm.jitthreshold` 控制热点编译阈值；Android 13 及以前可用 `dalvik.vm.usejitprofiles` 控制 profile，Android 14 起 profile 始终启用。
4. **查询现状**：`getprop | grep dalvik.vm` 可查看当前已设置的属性值，但不代表现存进程已加载新值，也不会显示未显式配置的默认值。

依据：AOSP《Configure ART》；frameworks/base/core/jni/AndroidRuntime.cpp。

**Q7: [learning] Java 源文件从编译到 ART 执行要经过什么过程？**

Android 上一个 Java/Kotlin 源文件要经过两段编译才到 CPU：构建期 javac/kotlinc 编成 .class，再由 D8/R8 合并转成 .dex 打入 APK；运行期 ART 先解释执行 dex 字节码，热点方法再由 JIT 或 dex2oat（AOT）编译成本机机器码。

```text
源码            .java / .kt
构建期          javac / kotlinc  →  .class  →  D8/R8（合并、去重、脱糖）→  classes.dex
安装期/空闲期   dex2oat（verify / speed-profile / speed）→  .vdex + .odex
运行期          ART：解释器执行 ←→ JIT 编译热点 ←→ 直接执行 AOT 机器码
```

1. **两次编译的原因**：dex 是平台无关的寄存器字节码，一份 APK 可跨 ARM64/ARMv7/x86_64 分发；本机指令在设备上按需生成。
2. **运行入口不是 JVM 启动器**：承载进程由 Zygote fork 而来，出生即带有已初始化的 art::Runtime 与预加载的系统类（见 [启动与孵化](03-ART启动.md)）。
3. **三种执行方式并存**：未编译的方法走解释器（方法状态在栈帧 ShadowFrame 的寄存器数组里）；执行次数达到阈值的方法由 JIT 编译并缓存（/memfd:jit-cache）；安装期已 AOT 的方法直接跑机器码。

实测（Android 13 模拟器，dalvikvm 启动的最小进程）：maps 中可见 /memfd:jit-cache 映射 3 段共 128MB 虚拟预留，即 JIT 代码缓存的独立可执行区。

JVM 对照：HotSpot 只有 javac → .class 一段编译，运行期解释＋JIT，没有安装期 AOT；进程由 java 启动器独立冷启动。

**Q8: [learning] ART 是独立常驻进程，还是随应用进程存在？**

ART 不是独立的常驻总管进程，而是每个托管进程各自加载的运行时库：物理载体是随 ART APEX 模块交付的 libart.so，每个进程在启动时加载它并实例化进程内唯一的 art::Runtime，与进程 1:1 绑定。

1. **每进程一份**：第三方应用、system_server、SystemUI 各自持有独立的 Java 堆、GC、类加载器与线程表——微信 OOM 只死微信，桌面与通话不受影响。
2. **没有“ART 大进程”**：开机后进程分为 Native 阵营（init、servicemanager、SurfaceFlinger、audioserver、lmkd、HAL，不加载 libart.so）与 ART 托管阵营（Zygote、system_server、应用）。
3. **为什么 SurfaceFlinger 不放进 ART**：120Hz 屏每帧 8.3ms，一次 5ms 的 GC 停顿就会造成全机掉帧；实时性要求高的组件留在 Native。

实测（Android 13 模拟器，需 adb root 后读 /proc/<pid>/maps）：

```text
system_server  /apex/com.android.art/lib64/libart.so  ✓
SystemUI       /apex/com.android.art/lib64/libart.so  ✓
surfaceflinger 无任何 libart 映射
```

JVM 对照：HotSpot 同样随 Java 程序启动、运行在承载它的进程里，但每个进程都要从零初始化运行时并加载全部类；ART 的应用进程由 Zygote fork 继承预热结果。

**Q9: [learning] ART 的运行时内存区域与 Java 内存模型有什么区别？**

运行时数据区回答“内存按用途分成哪些区域、哪些线程共享”；Java 内存模型（JMM）回答“多线程读写共享变量时，什么时候能看到对方的修改”——两者不是同一层次，JMM 的主内存/工作内存是语义抽象，不对应物理区域。

1. **ART 的数据区**：线程私有的有线程栈（原生栈，执行解释器/编译码）与 ShadowFrame（解释执行时的方法栈帧）；线程共享的有托管堆（main space、non-moving space、large object space 等）、LinearAlloc（类元数据）、DexCache（解析结果缓存）。
2. **JMM 约束的对象**：实例字段、静态字段、数组元素这类共享变量；局部变量与方法参数线程私有，不存在竞争。
3. **ART 如何落实 JMM**：volatile 读写与 synchronized 边界由编译器插入内存屏障；多核可见性依赖 ARM64 的 acquire/release 语义指令（见 [并发与锁](08-并发与锁.md)）。

实测（Android 13 模拟器，一个最小 ART 进程的 /proc/<pid>/maps 节选）：

```text
12c00000-32c00000 rw-p dalvik-main space (region space)      512MB 虚拟预留，应用对象主分配区
........-........ rw-p dalvik-non moving space               64MB，Class/ArtMethod 等地址稳定对象
........-........ rw-p dalvik-LinearAlloc                    类元数据，按类加载器分块
........-........ rw-p dalvik-thread ×40                    各线程栈
........-........ rw-p /system/framework/boot.art           系统类堆快照，Zygote 继承
```

JVM 对照：规范层一致（数据区 vs JMM）；实现层 HotSpot 的类元数据在堆外 Metaspace，ART 分散在 mirror::Class（托管堆）与 LinearAlloc。

**Q10: [learning] JVM 与 ART 有什么区别？学习时如何区分？**

JVM 是一套规范（HotSpot、J9 是其实现），ART 是 Android 自研的另一套托管运行时——两者语义相通（类加载、自动内存管理、字节码执行、JNI），但 ART 不遵循 JVM 规范：输入是 DEX 而非 .class，实现与进程模型全部为移动端重写。

逐维度对照：

| 维度 | JVM（规范 / HotSpot） | ART |
| --- | --- | --- |
| 输入字节码 | `.class`，栈式指令集 | `.dex`，寄存器指令集（D8 转换，常量池全局去重） |
| 类加载 | `URLClassLoader` 读 `byte[]` → `defineClass` | dex 已 `mmap`，`ClassLinker` 按 class_def 装配；`defineClass(byte[])` 抛异常 |
| 类元数据 | Metaspace（JDK 8 前 PermGen） | `mirror::Class`（托管堆）＋`LinearAlloc`（堆外） |
| 对象头 | Mark Word＋类型指针 | 32 位 `LockWord`＋类型指针 |
| 堆划分 | Eden / Survivor / 老年代 | `ImageSpace` / `ZygoteSpace` / `AllocSpace` / `LargeObjectSpace` |
| 垃圾回收 | 插件式：G1（JDK 9+ 默认）/ ZGC / Shenandoah，按版本选配 | 内建：并发复制 CC（分代能力自 Android 10），不可插拔 |
| 执行引擎 | 解释器＋JIT | 解释器＋JIT＋AOT（`dex2oat`），Profile 与编译过滤器决定编译范围 |
| 进程模型 | 每个 Java 进程独立冷启动 | Zygote 开机预热一次，应用 `fork()`＋COW 继承 |
| 运行时形态 | 随 Java 程序启动的进程内运行时 | `libart.so`（ART APEX 模块），每进程一个 `art::Runtime`，可独立于 OTA 更新 |

如何区分（三个判别问）：

1. **看输入**：代码以 `.class` 进入虚拟机就是 JVM 链路；以 `.dex` 进入就是 ART 链路。桌面 Java 与 Android 的分水岭就在 D8 这一步。
2. **看词表**：出现 Metaspace、PermGen、G1/ZGC/CMS、`-Xmx`、Eden/Survivor，说的是 JVM；出现 `LinearAlloc`、`boot.art`、CC/CMC、`dalvik.vm.*`、`dex2oat`、Zygote，说的是 ART。
3. **看规范归属**：讲“规范要求 / 可观察行为”的内容两边通用（类加载五阶段、双亲委派、四种引用、`<clinit>` 只执行一次）；讲“某个实现怎么做”的内容只属于该实现（收集器参数、对象头位布局、编译策略）——读到实现细节时先问“这是谁的实现”。

如何学习（主线 ART，JVM 作前置）：

1. **先通用后专属**：通用语义（加载、链接、初始化、可达性、引用类型）先在 [JVM 运行时](../../../04-language/java/09-JVM运行时.md) 学——教材口径最成熟；再读本目录各题末尾的“JVM 对照”行，看 ART 在同一点上怎么做。
2. **按目录顺序读**：01 架构与演进 → 02 DEX 与产物 → 03 启动与孵化 → 04 类加载与链接 → 05 内存与对象 → 06 垃圾回收 → 07 编译与执行 → 08 并发与锁 → 09 反射与审计 → 10 JNI。
3. **JVM 史料只需认得**：CMS、ParNew、Serial/Parallel、PermGen 等属历史收集器与旧实现，理解取舍即可，不背参数；ART 的对应物是 CC/CMC 与 `LinearAlloc`。
4. **以源码与实测收口**：ART 侧结论按 AAOS13 源码行号或模拟器实测核对；JVM 侧区分“规范保证”与“HotSpot 做法”。

依据：本册 Q3、Q5、Q8、Q9 与 05/06 册各题 JVM 对照。
