# 第 19 章　ART启动

[上一章](02-DEX.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-类加载.md)

> 以 Android 13 的常规应用派生路径为例。系统启动编排见 [Zygote 与进程](../../02-构建与启动/04-系统启动/04-Zygote.md)。

## 第1节　预加载与启动镜像

**Q1: [learning] Zygote 怎样减少应用进程初始化成本？**

Zygote 提前初始化 ART（Android Runtime），应用通过 fork 继承已有状态，省去重复创建运行时和加载公共类的开销。

1. **启动运行时**：app_process 进入 AndroidRuntime，startVm 创建虚拟机，startReg 注册框架原生方法。
2. **准备公共状态**：ZygoteInit 加载常用类与资源。子进程可复用初始化结果，并共享未写入的内存页。
3. **保留应用差异**：子进程仍要设置身份、恢复运行时线程并绑定自己的应用。预加载过多还会增加开机时间和常驻内存。

依据：Android 13 的 app_main.cpp、AndroidRuntime.cpp、ZygoteInit.java。

**Q2: [learning] boot.art 已有类镜像，Zygote 为什么还要执行 preload？**

启动镜像复用构建时能保存的状态，preload 补充设备启动后才准备的公共状态。

1. **映射镜像**：ART 加载 boot.art 中的对象和元数据，复用配套的编译代码。镜像覆盖范围有限，类在镜像中也可能尚未初始化。
2. **运行期预加载**：preloadClasses 按列表加载并初始化常用类，其他预加载步骤还准备资源和共享库。以 root 启动时，加载类前会临时降低有效用户和组权限，减少静态初始化代码的权限。
3. **清理临时对象**：常规预加载后调用 gcAndFinalize，减少后续子进程继承的垃圾对象。它不保证所有垃圾都消失或堆已完全压实。

依据：Android 13 的 ZygoteInit.java 中 preloadClasses、preload、gcAndFinalize。

## 第2节　进程派生与写时复制

**Q3: [learning] Zygote 调用 fork 后，父子进程怎样分流？**

一次成功的 fork 在父子进程各返回一次。调用点后的代码依据返回值分流，父子进程谁先继续由调度器决定。

1. **调用前**：ZygoteHooks.preFork 停止守护线程，协调运行时进入适合派生的状态。
2. **父进程**得到子进程标识，向请求方回报结果并继续监听。
3. **子进程**得到 0，保留调用 fork 的线程，关闭不应继承的描述符，设置身份并恢复自身运行时。
4. **失败时**只有父进程收到负返回值，没有可继续初始化的子进程。

依据：Android 13 的 Zygote.java、com_android_internal_os_Zygote.cpp、ZygoteHooks.java。

**Q4: [learning] Zygote 的写时复制如何影响应用内存占用？**

写时复制（Copy-on-Write，COW）让父子进程先共享私有映射的物理页。某一方写入仍共享的页时，内核才为它建立私有副本。

1. **只读访问**：多个进程的驻留集都可能统计同一页，直接相加会重复计数。
2. **首次写入**：在使用 4 KiB 普通页的设备上，即使只改一个字段，也可能使整页私有化。
3. **ART 的配合**：共享对象的部分标记信息可放在独立位图中，减少因标记而改写对象页的机会。对象字段或对象头仍可能被其他操作写入。

依据：Android 13 的 art/runtime/gc/accounting/heap_bitmap-inl.h、concurrent_copying.cc。

## 第3节　启动请求与应用入口

**Q5: [learning] Zygote 为什么用 Unix 域套接字接收孵化请求？**

Zygote 用单线程事件循环串行处理孵化请求，便于在 fork 前控制线程和锁的状态。Unix 域套接字本身并不要求单线程。

1. **风险**：fork 后只有调用线程留在子进程。如果另一个线程持有未被重置的用户态锁，子进程再次取锁时可能永远等不到释放。
2. **取舍**：常规 Binder 服务引入线程池和并发回调，会增加派生前需要协调的状态。Zygote 把常规 Binder 线程池启动放在派生后的子进程中。
3. **限制**：串行接收请求仍需配合 preFork 停止运行时后台活动，仅更换通信方式无法保证安全。

依据：Android 13 的 app_main.cpp 中 onZygoteInit、ZygoteHooks.java 中 preFork 和 postForkCommon。

**Q6: [learning] Zygote 子进程如何进入 ActivityThread.main？**

应用主循环通常长期不返回。先退出孵化调用链，可避免让创建进程时的临时栈帧和其中仍存活的引用长期留在主线程上。

1. **查入口**：RuntimeInit.findStaticMain 找到目标 main 方法，返回封装方法和参数的 MethodAndArgsCaller。
2. **退栈**：子进程将这个 Runnable 沿调用链逐层返回，退出处理孵化请求的栈帧。
3. **调用**：ZygoteInit.main 执行 caller.run，才进入 ActivityThread.main。这里用的是正常返回，ZygoteInit.main 自己仍在栈上。

在一次应用启动中按 PID 区分父子进程。子进程退出孵化循环并执行入口，父进程仍要接收下一次创建请求。

依据：Android 13 的 RuntimeInit.java、ZygoteConnection.java、ZygoteInit.java。
