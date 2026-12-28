# 第 17 章　ART架构

[上一章](../04-Native/08-BPF与调度.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-DEX.md)

> 从托管运行时到 Android 进程模型。相关主题见 [DEX](02-DEX.md)、[ART 启动](03-ART启动.md)、[对象与内存](05-对象与内存.md)和 [GC](06-GC.md)。

## 第1节　运行时的职责与演进

**Q1: [done] 托管运行时是什么，Android 为何采用它？**

托管运行时是进程内负责执行程序、管理对象和检查访问合法性的环境。Android 用 ART（Android Runtime）统一承载 Java 和 Kotlin 代码。

1. **跨架构分发**。同一份 DEX（Dalvik Executable）字节码可在不同处理器上解释或编译执行。应用自带的原生库仍需匹配目标架构。
2. **内存管理**。垃圾回收（Garbage Collection，GC）按可达性回收对象，能处理脱离根引用的循环引用。
3. **运行时检查**。托管代码的数组越界、空引用访问会触发异常。原生代码越界仍可能破坏同一进程的内存。

依据：《Android ART 虚拟机》01 篇 §1.0。

**Q2: [learning] Dalvik 针对早期移动设备做了哪些取舍？**

Dalvik 把多个类合并到 DEX 中，并采用虚拟寄存器指令，主要针对存储和解释开销。

1. **文件组织**：同一 DEX 的类共享字符串、类型和方法索引，减少按类重复保存的元数据。
2. **解释执行**：指令显式编码寄存器编号，单条指令可能更长，但同一计算往往需要更少的指令派发。
3. **运行期优化**：后期 Dalvik 用 Trace JIT 编译频繁执行的指令路径。标记清除回收后对象不移动，空闲空间可能碎片化。

**Q3: [learning] ART 取代 Dalvik 后，编译和交付方式如何演进？**

Android 5.0 起 ART 成为默认运行时。编译策略逐步从安装期集中编译转向按实际使用情况选择方法。

1. **Android 5.0–6.0** 以提前编译（Ahead-of-Time，AOT）为主，减少运行期解释开销，代价是安装时间和磁盘占用增加。
2. **Android 7.0 起**结合解释、即时编译（Just-in-Time，JIT）与后台 AOT。运行期采集的热点记录（Profile）指导后续编译。
3. **Android 12 起** ART 可作为 Mainline 模块独立更新。分析同一系统版本的运行时差异，还要核对模块版本。

依据：AOSP《JIT compiler》《ART 模块》。

**Q4: [learning] JVM 和 ART 哪些结论可以共用？**

JVM（Java Virtual Machine）规范定义虚拟机行为，HotSpot 是其实现之一。ART 承载 Java 语言语义，但使用自己的字节码和运行时结构。

1. **语言语义可对照**：例如类初始化的同步要求、volatile 的可见性约束，都可以从 Java 语言规范理解。
2. **输入格式要区分**：JVM 定义 .class 与操作数栈，ART 加载 DEX 并执行虚拟寄存器指令。向类加载器提供 .class 字节数组的方案无法直接照搬。
3. **实现细节需另查**：例如 HotSpot 的 Metaspace 用于类元数据，ART 则把类对象放在托管堆，部分字段和方法元数据由堆外 LinearAlloc 管理。

## 第2节　代码执行与进程边界

**Q5: [learning] ART 的核心组件怎样协作执行一次方法调用？**

以普通应用首次调用某个类的静态方法为例，ART 要确定目标、准备执行状态，再进入对应代码。

1. **类加载与链接**：ClassLoader 决定可见范围，ClassLinker 根据 DEX 定义建立运行时类，解析方法并按需初始化声明类。
2. **执行引擎**：目标已有可用编译代码时可直接进入机器码，否则可由解释器执行。
3. **运行时内存**：线程栈保存调用状态，托管堆存放对象，GC 借助栈中活跃引用等追踪存活对象。
4. **原生调用**：若目标声明为 native，ART 通过 JNI（Java Native Interface）调用绑定的原生函数。

依据：Android 13 的 art/runtime/runtime.cc、class_linker.cc。

**Q6: [learning] Java 或 Kotlin 源码如何在 ART 上执行？**

构建工具先生成 DEX，运行时按方法选择执行路径。同一进程可以同时执行解释代码和编译代码。

1. **构建**：javac 或 kotlinc 生成 .class → D8 或 R8 转为 DEX → 打入 APK。
2. **首次调用**：若有匹配的 AOT 机器码，方法可直接执行。没有匹配代码时可从解释执行开始。
3. **后续调用**：JIT 将热点方法编译到进程内代码缓存。后台 dex2oat 可依据持久化的 Profile 生成供后续进程使用的机器码。

**Q7: [learning] ART 是独立进程吗，怎样确认某个进程加载了它？**

ART 以运行时库的形式存在于托管进程中。常规应用通过 Zygote 派生，直接继承已加载的 libart.so 和初始化过的 Runtime。

1. **查映射**：在有读取权限时查看 `/proc/<pid>/maps`。原有 Android 13 模拟器记录中，system_server 与 SystemUI 均映射了 `/apex/com.android.art/lib64/libart.so`，SurfaceFlinger 未见该映射。
2. **区分共享与独立**：库的只读代码页可以共享，各进程仍独立维护线程表、堆和回收状态。仅见库映射也不能证明某段业务代码正在运行。

依据：Android 13 的 app_process/app_main.cpp、art/runtime/runtime.cc。

**Q8: [learning] Android 的进程隔离能限制哪些应用故障？**

故障隔离的基本单位是 Linux 进程。同一进程中的组件共享地址空间和 ART 实例，应用与进程未必一一对应。

1. **进程内**：未捕获异常经 Android 默认处理器处理后通常终止整个进程。OutOfMemoryError 若被捕获，并不必然立刻退出。
2. **进程间**：一个进程退出不会直接销毁另一进程的 Java 堆，但依赖它的客户端可能收到 Binder 死亡通知或调用失败。
3. **整机资源**：各进程仍竞争内存和处理器。系统服务崩溃或内存压力上升都可能波及其他进程。

## 第3节　内存与配置

**Q9: [learning] ART 运行时数据区与 Java 内存模型有何区别？**

运行时数据区描述数据存放位置，Java 内存模型（Java Memory Model，JMM）规定跨线程读写允许观察到哪些结果。

1. **存储位置**：线程栈上的局部引用各自私有，仍可指向同一个堆对象。
2. **可见性**：两个线程都能访问该对象，不代表一个线程必然及时看到另一个线程的写入。
3. **同步条件**：写线程先更新数据再写 volatile 标志，读线程读到该次标志写入后再读取数据，前面的数据写入对它可见。

**Q10: [learning] 修改 ART 属性为何重启应用无效？**

Android 13 中，AndroidRuntime 在创建虚拟机前将部分系统属性转换成启动参数。应用从 Zygote 继承已初始化的运行时，仅重启应用通常不会重读这些参数。

1. **堆大小**：`dalvik.vm.heapstartsize` 控制初始堆大小，`dalvik.vm.heapgrowthlimit` 限制普通应用的堆增长，`dalvik.vm.heapsize` 给出解除增长限制后的上限。
2. **即时编译**：`dalvik.vm.usejit` 控制是否使用 JIT，`dalvik.vm.jitthreshold` 影响触发热点编译的阈值。
3. **生效验证**：getprop 只能显示当前属性。对仅在创建虚拟机时读取的选项，须让对应 Zygote 在新配置下重新创建运行时，再检查新进程。

记录属性读取方与读取时刻。若值在 Zygote 初始化时被消费，新应用仍从原来的 Zygote 派生，必须核对派生来源和实际运行参数。

依据：Android 13 的 frameworks/base/core/jni/AndroidRuntime.cpp，AOSP《Configure ART》。
