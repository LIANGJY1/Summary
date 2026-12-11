# Android ART 虚拟机

> **面向 Android 开发者的 ART 虚拟机体系化教程（12 篇正文，平铺目录，由浅入深）**
> 本系列以 **Android Runtime（ART）** 为主线，严格按 **“OS/内存地基 → 静态产物 → 进程孵化 → 类加载 → 内存与 GC → 执行与并发 → JNI 跨界 → 线上排障”** 逐层递进；每篇均采用 **“真实痛点 → 大白话与实例 → 正反对比与配图 → 底层源码映射”** 四步渐进结构，附本地 **AAOS 13 源码锚点**与 **16 张高清 PNG 原理图**。

![系列联动路线图](images/00-series-roadmap.png)

---

## 目录（`00`–`11`）

0. [00. 前置地基：读懂 ART 必知的 6 个 Linux 与内存常识](00-前置地基：读懂ART必知的Linux与内存常识.md)
   - 零源码人话速通：虚拟内存与页表/COW、`mmap` vs `read`、动态共享库 `.so`、栈/堆/内存偏移、CAS 与锁、CPU 多级缓存与指令重排。
1. [01. 编译管线与 DEX 产物](01-编译管线与DEX产物.md)
   - Process VM 定位与为何选择 ART；`.java` / `.kt` → `.class` → `.dex`（常量池去重、虚拟寄存器、MultiDex）；`.vdex`、`.odex` 与 `boot.art`/`boot.oat`。
2. [02. Zygote 与 ART 进程孵化](02-Zygote与ART进程孵化.md)
   - 从按下电源键到点开微信的全局画面；`libart.so` 与进程 1:1 绑定；`mmap boot.art`、`ZygoteInit.preload()` 降权与 `gcAndFinalize()`；Unix Socket vs Binder、Linux `fork()` COW 页表图解；`MethodAndArgsCaller` 清栈进 `ActivityThread.main()`。
3. [03. 类加载与链接机制](03-类加载与链接机制.md)
   - 以 `MainActivity extends Activity` 为主线：双亲委派防伪造与热修复插桩；`ClassLinker` 构建 `vtable` 虚表、动态算字段偏移解决脆弱基类问题；`ClassLoaderContext` 降速与 `LinearAlloc` 泄漏。
4. [04. 运行时内存与对象模型](04-运行时内存与对象模型.md)
   - 跟踪 `User u = new User("Tom", 18)`：线程私有栈 vs ART 堆四大 Space（`ImageSpace`/`ZygoteSpace`/`AllocSpace`/`LOS`）；TLAB 无锁“发草稿纸”；8 字节对象头；四大引用与 `finalize()` 10 秒超时崩溃真相。
5. [05. 垃圾回收核心原理](05-垃圾回收核心原理.md)
   - 顺藤摸瓜可达性分析 vs 引用计数、6 类真实 GC Roots、STW 与安全点/OopMap、三大算法与分代假说、Glide 搬运 `Bitmap` 案例讲透三色标记漏标与 SATB 写屏障。
6. [06. 并发复制 GC 与读屏障](06-并发复制GC与读屏障.md)
   - CMS 碎片 OOM 之痛 → ART `ConcurrentCopying` 并发复制；用“UI 读 `user.name`”场景拆解 Baker 读屏障原理；内存抖动与 `GC_FOR_ALLOC` 掉帧根因。
7. [07. 混合执行引擎与 dexopt 编译](07-混合执行引擎与dexopt编译.md)
   - 解释执行（`ShadowFrame`）/ JIT / AOT 权衡；安装 `base.apk` 到夜间 `bg-dexopt` 完整故事；`.vdex` 与 `.odex` 拆分理由及原始 `.dex` 的作用；方法内联与逃逸分析实例。
8. [08. 并发内存模型与 Monitor 锁](08-并发内存模型与Monitor锁.md)
   - 用 2 个 5 行代码 Bug 看懂 ARM64 缓存、重排与 `volatile` 内存屏障；`synchronized` 异常兜底与 ART 32 位 `LockWord` 两级锁（`ThinLock` → `FatLock`）膨胀实例。
9. [09. JNI 与 Native 边界](09-JNI与Native边界.md)
   - JNI 三条保命红线：`JNIEnv*` 线程私有、为何不能存裸指针（GC 搬家）与 Local/Global 引用泄漏、`kRunnable`↔`kNative` 与 `MutatorLock` 卡死全进程；ART 无 Inflation 反射与 Hidden API 审计。
10. [10. 内存与 GC 线上排障](10-内存与GC线上排障.md)
    - 线上现象 → 原理章节速查表；Shallow vs Retained Size、4 类 OOM 精准辨因（Java 堆 / `pthread_create` / Native Bitmap / FD）、ART GC 日志解读与内存抖动/泄漏曲线辨析。
11. [11. 知识图谱与面试题库](11-知识图谱与面试题库.md)
    - ART 核心机制一页速查总表 + 10 组面试高频深挖连环问。

---

## 源码约定与姊妹系列

- **源码基准**：Android 虚拟机与运行库源码引自本地 **AAOS 13**（路径相对源码根目录，如 art/runtime、libcore、frameworks/base 目录）；JVM 对照参考本地 **Corretto 17**。
- **姊妹系列**：
  - [Android 类加载与反射深度剖析](../Android类加载与反射深度剖析/README.md)（对本系列第 `03`、`09` 篇的专题深挖）
  - [AndroidContext 全链路系列](../AndroidContext/README.md)（衔接本系列第 `02`、`04`、`10` 篇的组件生命周期与泄漏分析）
