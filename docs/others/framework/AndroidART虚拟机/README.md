# Android ART 虚拟机深度剖析：从运行时、类加载到反射与线上排障

> **面向 Android 开发者的 ART 虚拟机一体化专业教程（16 篇正文 `00`–`15`，平铺目录，由浅入深）**
> 本系列整合了 **Android Runtime（ART）核心机制** 与 **类加载、反射、动态代理、Hidden API 及工程实战** 两条完整技术线，严格按 **“OS/内存地基 → 静态产物与进程孵化 → 类加载与 `ClassLinker` → 内存模型与 GC → 执行引擎与并发锁 → JNI/反射/动态代理/安全审计 → 工程实战与线上排障”** 逐层递进；对照本地 **AAOS 13** 与 **OpenJDK (Corretto 17)** 源码锚点，并附 **16 张高清 PNG 原理图**。

![系列联动路线图](images/00-series-roadmap.png)

---

## 目录（`00`–`15`）

### 模块一：地基、静态产物与进程孵化（`00`–`02`）

0. [00. 前置地基：读懂 ART 必知的 6 个 Linux 与内存常识](00-前置地基：读懂ART必知的Linux与内存常识.md)
   - 虚拟内存与页表/COW、`mmap` vs `read`、动态共享库 `.so`、栈/堆/内存偏移、CAS 与锁、CPU 多级缓存与指令重排。
1. [01. 编译管线与 DEX 产物](01-编译管线与DEX产物.md)
   - Process VM 定位与为何选择 ART；`.java`/`.kt` → `.class` → `.dex`（常量池去重、虚拟寄存器、MultiDex）；`.vdex`/`.odex` 与 `boot.art`/`boot.oat`。
2. [02. Zygote 与 ART 进程孵化](02-Zygote与ART进程孵化.md)
   - `libart.so` 与进程 1:1 绑定；`mmap boot.art`、`ZygoteInit.preload()` 与 `gcAndFinalize()`；Unix Socket vs Binder、`fork()` COW 页表图解；`MethodAndArgsCaller` 清栈进 `ActivityThread.main()`。

### 模块二：类加载全链路与 ART `ClassLinker`（`03`–`04`）

3. [03. 类加载生命周期与双亲委派模型](03-类加载生命周期与双亲委派模型.md)
   - 加载、验证、准备、解析、初始化（`<clinit>`）五阶段；主动引用 vs 被动引用（常量折叠、数组、继承字段）；`android.jar` 编译期桩与运行期真身；**JVM 规范 §5.3 运行期类/包身份铁律**；Corretto 17 与 AAOS 13 双亲委派对照及 4 种破局机制（TCCL/SPI、容器隔离、`DelegateLastClassLoader`、Dex 插桩）。
4. [04. Android 类加载器与 ART ClassLinker 底层](04-Android类加载器与ART-ClassLinker底层.md)
   - `Boot`/`Path`/`Dex`/`InMemoryDex`/`DelegateLastClassLoader` 与 `BaseDexClassLoader` → `DexPathList`、`LoadedApk.getClassLoader()`；`ClassLinker::FindClass` 快路径与 `LinkClass`（`vtable`/IMT、动态算字段偏移解决脆弱基类、`kRetired`）；`ClassLoaderContext` 降速、类卸载三条件与 `LinearAlloc` 原生内存泄漏。

### 模块三：运行时内存、垃圾回收与执行并发（`05`–`09`）

5. [05. 运行时内存与对象模型](05-运行时内存与对象模型.md)
   - 线程私有栈 vs ART 堆四大 Space（`ImageSpace`/`ZygoteSpace`/`AllocSpace`/`LOS`）；TLAB 无锁分配；8 字节对象头；四大引用与 `finalize()` 10 秒超时崩溃真相。
6. [06. 垃圾回收核心原理](06-垃圾回收核心原理.md)
   - 可达性分析 vs 引用计数、6 类 GC Roots、STW 与安全点/OopMap、三大算法与分代假说、三色标记漏标与 SATB 写屏障。
7. [07. 并发复制 GC 与读屏障](07-并发复制GC与读屏障.md)
   - CMS 碎片 OOM 之痛 → ART `ConcurrentCopying` 并发复制；Baker 读屏障原理；服务端 G1/ZGC 对照；内存抖动与 `GC_FOR_ALLOC` 掉帧根因。
8. [08. 混合执行引擎与 dexopt 编译](08-混合执行引擎与dexopt编译.md)
   - 解释执行（`ShadowFrame`）/ JIT / AOT 权衡；安装 `base.apk` 到夜间 `bg-dexopt` 与 Baseline Profiles；`.vdex` 与 `.odex` 拆分理由；方法内联与逃逸分析。
9. [09. 并发内存模型与 Monitor 锁](09-并发内存模型与Monitor锁.md)
   - ARM64 弱内存序、缓存可见性、指令重排与 `volatile` 内存屏障；`synchronized` 异常兜底与 ART 32 位 `LockWord` 两级锁（`ThinLock` → `FatLock`）膨胀。

### 模块四：跨界机制——JNI、反射、动态代理与安全审计（`10`–`12`）

10. [10. JNI 与 Native 边界](10-JNI与Native边界.md)
    - JNI 三条保命红线：`JNIEnv*` 线程私有、为何不能存裸指针（GC 搬家）与 Local/Global 引用泄漏、`kRunnable`↔`kNative` 与 `MutatorLock` 卡死全进程。
11. [11. 反射机制与性能真相：JVM Inflation 与 ART 调用链](11-反射机制与性能真相：JVM-Inflation与ART调用链.md)
    - 静态绑定 vs 动态寻址、`Class.forName()` vs `loadClass()`、`setAccessible(true)`、泛型擦除后的 `Signature` 与 `TypeToken`、`Instrumentation.newActivity()`；OpenJDK 15 次阈值 Inflation 字节码生成 vs Android ART 无 Inflation 全程 JNI `art/runtime/reflection.cc`；五大开销与 APT/KSP 替代方案。
12. [12. 动态代理与 Hidden API 安全审计](12-动态代理与Hidden-API安全审计.md)
    - 反编译 `$Proxy0` 实证为何只能代理接口；JVM `ProxyGenerator` 拼装 `.class` vs ART `ClassLinker::CreateProxyClass` 内存合成 `ArtMethod`；Retrofit 实战；Android Hidden API 名单、`ShouldDenyAccessToMemberImpl()` 裁决源码、平台签名豁免与元反射收紧演进。

### 模块五：工程实战、线上排障与面试闭环（`13`–`15`）

13. [13. 类加载与反射工程实战：热修复、插件化与 R8 混淆](13-类加载与反射工程实战：热修复、插件化与R8混淆.md)
    - Dex 插桩热修复与 ART AOT/内联/CLC 陷阱；插件化隔离与组件 Hook；R8 混淆与 `-keep` 策略；`Context.createPackageContext()` 跨包加载。
14. [14. 内存与 GC 线上排障](14-内存与GC线上排障.md)
    - 线上现象 → 原理章节速查地图；Shallow vs Retained Size、4 类 OOM 精准辨因（Java 堆 / `pthread_create` / Native Bitmap / FD）、ART GC 日志与内存抖动/泄漏曲线辨析。
15. [15. 知识图谱与面试题库全集](15-知识图谱与面试题库全集.md)
    - ART vs OpenJDK 核心机制一页速查总表 + 18 道按模块分组的高频面试深挖连环问。

---

## 源码约定与关联系列

- **源码基准**：Android 虚拟机与运行库源码引自本地 **AAOS 13**（`art/runtime`、`libcore`、`frameworks/base`）；OpenJDK 对照引自本地 **Corretto 17**（`corretto-17/src/java.base`）。
- **关联系列**：[AndroidContext 全链路系列](../AndroidContext/README.md)（衔接本系列第 `02`、`03`、`05`、`11`、`14` 篇的组件生命周期与泄漏分析）。
