# 启动与孵化

> 学习资料（文章模式沉淀）。主线：`app_process` 拉起 `art::Runtime`、`AndroidRuntime::startVm()` 与 `startReg()`、`boot.art` `mmap` 零解析映射、`ZygoteInit.preload()` 安全降权与 `gcAndFinalize()`、单线程 Unix Socket 与 Linux `fork()` 写时复制（COW）、`ZygoteHooks` 与 `MethodAndArgsCaller` 清栈进入 `ActivityThread.main()`。系统启动侧视角见 [Zygote与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] Android 为什么必须引入 Zygote 进程？**

Zygote 是完成了 ART 初始化与公共预加载的模板进程；Android 引入它，是因为 ART 冷启动成本太高——开机只付一次，此后每个应用进程经 fork 继承，不必每进程重付。

1. **ART 冷启动贵在哪**：构造进程内唯一的 art::Runtime（读取 dalvik.vm.heapgrowthlimit 等堆上限属性，初始化堆、ClassLinker 与线程列表）；执行数千个高频系统类的 <clinit> 静态初始化；预加载系统资源、图形驱动与公共 .so；批量注册上百张系统 JNI 映射表（startReg，Binder/MessageQueue/Surface/Canvas 的 Java↔C++ 桥）。boot.art/boot.oat 经 mmap 零解析映射省去逐字节解析，但其余步骤每个新进程都得重做。
2. **一次热身，处处继承**：Zygote 开机完成上述全部工作，先 fork 出 system_server，再单线程守在 Unix Socket 上；点开应用时 AMS 经 Socket 下达请求，Zygote fork 出子进程，子进程出生即持有热身完毕的运行时与预加载资产。
3. **省的两样东西**：时间——不必每进程重新初始化 ART、重加载数千个类，进程创建压到毫秒级；内存——预加载页与未写脏页经 COW 被所有应用进程物理共享。
4. **边界**：COW 不等于零成本，业务写入与应用初始化会逐步产生私有页；fork 后的 specialize 降权（UID/SELinux/seccomp）与进程编排属系统启动视角，见 [Zygote与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)。

依据：《Android ART 虚拟机》02 篇 §2.0–§2.3；frameworks/base/cmds/app_process/app_main.cpp:367；core/jni/AndroidRuntime.cpp:1257、660、1208、1324；core/java/com/android/internal/os/ZygoteInit.java:149、277、892。

**Q2: [learning] boot.art 与 preload() 是如何让全机共享系统资产的？**

boot.art 让 Zygote 启动时免解析就拿到核心系统类，preload() 再把全机通用的类、资源与共享库装进 Zygote——两者合力做出一份“共享母本”，之后每个应用进程经 fork 直接继承。

1. **boot.art 的 mmap 加载**：出厂编译期已把 String、Activity、View 等核心类做成堆快照（boot.art）与机器码（boot.oat）；Zygote 启动时用 mmap 把文件页直接挂进地址空间，访问哪页才加载哪页。
2. **对照普通 read()**：磁盘 → 内核页缓存 → 用户态缓冲区要拷贝两次，再逐字节解析与校验，且每个进程各存一份、无法跨进程共享；mmap 零拷贝，多个进程共享同一批文件页。
3. **preload() 制作共享母本**：进入 ZygoteInit.main 后预加载数千个高频类（执行其 <clinit> 静态初始化）、系统 Drawable/颜色/字体、图形驱动与公共 .so——这些是全机应用几乎都会用到的资产。
4. **细节一：加载类前先降权**：Zygote 此刻是 root，而 <clinit> 是任意静态代码；preloadClasses 在循环前用 Os.setreuid 临时降为无特权用户、加载完在 finally 恢复，防止静态代码以 root 身份执行造成提权。
5. **细节二：fork 前先 GC**：预加载产生大量临时对象，preload 之后、fork 之前执行 gcAndFinalize() 清理并压实堆，子进程继承到的才是干净母本——否则每个 App 都继承垃圾页，首次 GC 清理时触发大面积 COW 拷贝。

依据：《Android ART 虚拟机》02 篇 §2.3；frameworks/base/core/java/com/android/internal/os/ZygoteInit.java:149（preload）、277（preloadClasses）、303-304（setreuid 降权）、530 与 985（gcAndFinalize 定义与调用点）。

**Q3: [learning] fork 的工作流程是怎样的？**

fork() 是 Linux 创建进程的系统调用：把当前进程复制成子进程，一次调用、两次返回——父进程拿到子进程 pid，子进程拿到 0，父子从 fork 的下一行同时往下执行。

```text
Zygote.forkAndSpecialize()        Java 入口，先 ZygoteHooks.preFork() 停后台线程
  → nativeForkAndSpecialize()
    → fork()                       一次调用，两次返回
        ├─ 父进程（Zygote）：返回 pid > 0 → 把 pid 回报 AMS → 回到 Socket 循环等下一个请求
        └─ 子进程（新 App）：返回 0    → 关闭继承来的 Socket → specialize 降权 → 走自己的初始化
```

1. **内核做了什么**：复制进程描述符、文件描述符表与页表——页表项先全部指向 Zygote 的同一批物理页并标记只读，不拷贝物理内存。
2. **为什么是两次返回**：fork 在内核里把子进程也排到同一条返回路径上，只是返回值不同；代码用 pid == 0 分流父子。
3. **只保留调用线程**：fork 只复制发起调用的那一条线程，Zygote 的其余线程不会出现在子进程里——这是 fork 前必须先停后台线程的原因。
4. **随后的写入**：子进程首次写某页时内核才复制该页（COW），父进程的数据不受影响。

依据：《Android ART 虚拟机》02 篇 §2.4；frameworks/base/core/java/com/android/internal/os/Zygote.java:359-384；frameworks/base/core/jni/com_android_internal_os_Zygote.cpp:2465。

**Q4: [learning] Zygote 和 COW 是如何协同工作的？**

fork 瞬间内核不拷贝物理内存，只让子进程页表与 Zygote 指向同一批物理页并标为只读，首次写入才按页拷贝；ART 用两处配合让共享页尽量不被写脏、私有页尽量晚产生。

1. **fork 时共享**：父子页表指向同一批物理页（boot.art、预加载类与资源），标记只读——几十个 App 共用一份系统资产，物理内存不随进程数翻倍。
2. **写入时拷贝**：子进程首次写某页触发缺页中断，内核新分一页拷贝过去；拷贝粒度是页——4KB 页设备拷 4KB，16KB 页设备一次小写入可能私有化 16KB。
3. **ART 协同一：GC 标记位放对象外**：若 GC 标记存活对象时直接改对象头里的标记位，会把共享的系统对象页写脏、触发大面积 COW；ART 把标记位放在对象外部的 mark_bitmap（heap_bitmap，CC 收集器经 GetMarkBitmap 引用），扫描共享页不写共享页。
4. **ART 协同二：fork 前先 gcAndFinalize**：预加载数千类与资源产生大量临时垃圾；若不清理就 fork，每个子进程都继承垃圾页，各 App 首次 GC 清理时立刻触发大面积 COW 拷贝。Zygote 在 preload 之后、fork 之前做一次 GC 清理与紧实，子进程继承的是干净的共享堆。

依据：《Android ART 虚拟机》02 篇 §2.3–§2.4；core/java/com/android/internal/os/ZygoteInit.java:530、985；art/runtime/gc/accounting/heap_bitmap-inl.h、gc/collector/concurrent_copying.cc:139。

**Q5: [learning] 为什么 AMS 通知 Zygote 必须用 Unix Socket 而不能用 Binder？**

因为 Linux 的 fork() 只保留发起调用的那一条线程；Binder 服务端默认开多线程池，一旦持锁线程在 fork 瞬间消失，子进程会永久死锁——所以 Zygote 只用单线程监听 Unix Socket，不接入 Binder。

```text
反例（假设 Zygote 用 Binder）：
线程 A 正在 fork() ‖ 线程 B（Binder 线程）拿着 malloc 堆锁
→ 子进程里只剩 A，B 消失、锁永远没人释放
→ 新 App 第一次申请内存即永久死锁
```

1. **铁律**：多线程进程调用 fork()，子进程只继承调用线程，其余线程全部消失；消失线程持有的锁（malloc 堆锁、虚拟机内部锁）在子进程里保持“已上锁”。
2. **Binder 为什么踩雷**：Binder 服务端为并发处理请求会启动线程池，Zygote 接入后不再是单线程进程。实际代码里 Binder 线程池是在 fork 之后的子进程里才启动的（app_main.cpp:101-105 的 onZygoteInit → startThreadPool），Zygote 本体从不启动。
3. **正例：单线程 Socket＋前后钩子**：fork 前 ZygoteHooks.preFork() 先 Daemons.stop() 停 FinalizerDaemon 等守护线程，再经 Runtime::PreZygoteFork() 暂停 JIT；fork 后子进程经 nativePostForkChild → InitNonZygoteOrPostFork → StartDaemonThreads() 重新拉起自己的 JIT 线程池、后台 GC 与 FinalizerDaemon。
4. **代价**：Socket 的请求—应答在这里够用且天然串行；换来的是 Zygote 同一时刻只处理一个孵化请求。

依据：《Android ART 虚拟机》02 篇 §2.4、§2.7；libcore/dalvik/src/main/java/dalvik/system/ZygoteHooks.java:166、232；art/runtime/native/dalvik_system_ZygoteHooks.cc:254-258、293、422；art/runtime/runtime.cc:737、1021、1244；frameworks/base/cmds/app_process/app_main.cpp:101-105。

**Q6: [learning] 子进程为什么要“清栈”后再进入 ActivityThread.main()？**

子进程不就地调用 ActivityThread.main()，而是把它包成 Runnable 一路 return 退回最外层的 ZygoteInit.main() 再执行——目的是弹出孵化阶段压入的近十层栈帧，让应用的主线程栈从干净状态开始。

```text
ZygoteInit.main
  → runSelectLoop → ZygoteConnection.processCommand → handleChildProc
    → ZygoteInit.zygoteInit → RuntimeInit.applicationInit → findStaticMain
        return new MethodAndArgsCaller(m, argv)     ← 只返回，不调用
  ← 逐层 return，孵化阶段的栈帧全部弹出
ZygoteInit.main：caller.run()                       ← 在干净的栈上进入 ActivityThread.main()
```

1. **机制**：findStaticMain 找到目标 main 方法后返回 Runnable（RuntimeInit.java:337），各层原样向上返回，最后在 ZygoteInit.main 里执行 caller.run()（ZygoteInit.java:1024）。
2. **就地调用的三重代价**：近十层 Zygote 栈帧永久挂在应用主线程栈底，白占栈空间；帧内局部变量引用的临时对象无法被 GC 回收；崩溃堆栈里混入一堆 ZygoteConnection 等无关帧，干扰排查。
3. **实现说明**：现行代码用普通 return 逐层退栈，不是早期资料说的抛异常回卷（AAOS13 学习副本批注已勘误）。
4. **进入之后**：ActivityThread.main() 创建主线程 Looper、向 AMS 报到，再经 bindApplication 创建 LoadedApk、ContextImpl 与 Application。

依据：《Android ART 虚拟机》02 篇 §2.5；frameworks/base/core/java/com/android/internal/os/RuntimeInit.java:337；ZygoteConnection.java:552、576；ZygoteInit.java:1024、1076、1088。
