# 02. Zygote 与 ART 进程孵化：从开机到点开微信的全过程

> 上一篇讲清了 `.dex` 和 `boot.art`/`boot.oat` 这些躺在磁盘上的静态文件。按下手机电源键之后，**第一个 ART 虚拟机是怎么诞生的？你点开微信图标那一瞬间，系统为什么能几百毫秒就把进程拉起来，而几十个 App 同时开着内存却没爆？**（如对“虚拟内存、页表、`mmap`、COW、`.so`”还不熟，建议先花 3 分钟扫一眼 [00-前置地基](00-前置地基：读懂ART必知的Linux与内存常识.md)）。

---

## 2.0 先看全局画面：从按下电源键到点开微信（零源码版）

把手机开机到点开微信想象成**“开一家连锁快餐店”**：

1. **开机只从零建 1 个“样板间”（Zygote 进程）**：开机后，系统只从零启动一次 ART 虚拟机（加载 `libart.so`），把全机所有 App 都要用的公共餐具——几千个系统类（`String`、`Activity`、`View`）、系统图片资源、常用 `.so` 库——一次性全部装进这个“样板间”（Zygote 进程），再顺手打扫干净垃圾（GC）。
2. **点开微信 = 1 毫秒克隆“样板间”（Linux `fork()` + COW）**：当你点击微信图标，系统并不重新装修一个新店，而是直接用 Linux `fork()` 把 Zygote 瞬间复制一份给微信。得益于写时复制（COW），微信直接白嫖样板间里的所有系统类和资源，**连物理内存都不用多抄一份**。
3. **微信进场贴自己的招牌**：克隆出来的新进程扔掉 Zygote 的旧工作流，启动自己的主线程消息循环（`ActivityThread.main()`），再去加载微信自己 APK 里的代码。

![从 init 到 Zygote 孵化 App 执行第一行代码的 ART 启动全链路](images/01-zygote-boot-pipeline.png)

下面我们把这幅画面拆成 5 个容易理解的环节，每节先讲透原理，文末附 AOSP 源码锚点供查阅。

---

## 2.1 整机形态：ART 是动态库 `libart.so`，与进程 1:1 绑定

先纠正一个最常见的误区：**Android 里并没有一个“总管 ART 大进程”包办所有 App**。

1. **每个托管进程各自加载一份 `libart.so`**：微信、支付宝、`system_server` 各自在自己的进程空间里加载 `libart.so`，拥有彼此独立的 Java 堆和 GC。
   - **正例**：微信发生 OOM 崩溃时，只死微信自己，桌面和通话毫发无伤；
   - **反例**：如果全机共用一个虚拟机和大堆，任一第三方 App 崩溃或内存泄漏都会拖垮整部手机。
2. **整机分两大阵营**：开机进程 `init`（PID 1）分化出两个阵营——
   - **Native 原生阵营**（无 `libart.so`，纯 C/C++ 运行）：`init`、`servicemanager`、`SurfaceFlinger`（合成画面）、`audioserver`、`lmkd`、硬件 HAL；
   - **ART 托管阵营**（加载 `libart.so`，跑 Java/Kotlin）：`Zygote`、`system_server`、`SystemUI`、桌面、所有第三方 App。
   - **为什么 `SurfaceFlinger` 不放进 ART？** 120Hz 屏幕每帧只有 8.3ms，哪怕一次 5ms 的 GC 停顿都会让全机画面同时掉帧。两大阵营之间，进程内靠 **JNI**、跨进程靠 **Binder** 沟通。

![Android 整机 Native 阵营与 ART 托管阵营架构图](images/00-android-vm-architecture.png)

**真机 `adb shell` 验证**（眼见为实：`surfaceflinger` 无 `libart.so`，`system_server` 加载了 `libart.so` 与 `boot.art`）：

```bash
adb shell cat /proc/$(pidof surfaceflinger)/maps | grep libart
adb shell cat /proc/$(pidof system_server)/maps | grep -E "libart|boot\.art"
```

---

## 2.2 阶段一：第一个 ART 虚拟机是如何从 C++ 跨进 Java 世界的？

手机刚开机时全是 C/C++ 程序，还没有任何 Java 环境。`init` 启动了一个叫 `app_process` 的 C++ 程序（把它改名叫 `zygote`），干了三件按顺序衔接的事：

1. **拉起 ART 虚拟机**：读取系统属性里的堆大小限制（比如普通 App 的 OOM 红线 `dalvik.vm.heapgrowthlimit`、`largeHeap` 上限 `dalvik.vm.heapsize`），在当前进程中构造出唯一的虚拟机实例，顺带通过 `mmap()` 把 `boot.art` 和 `boot.oat` 映射进内存（详见下一节）。
2. **一次性批量注册系统 JNI**：Android 框架的 `Binder`、`MessageQueue`、`Surface`、`Canvas` 底层全是 C++。Zygote 启动时一次性把这上百张 Java ↔ C++ 映射表注册好，后面所有 `fork()` 出来的 App 直接继承复用，不用每个 App 启动时再一个个去 `.so` 里找函数名。
3. **跨进 Java 主入口**：ART 就绪后，C++ 代码通过反射调用 Java 世界的第一个入口——`ZygoteInit.main()`，从此主线程进入 Java 世界。

> **底层源码映射（可按需深挖）**
> - **C++ 入口**：`frameworks/base/cmds/app_process/app_main.cpp`:360-370 改进程名为 `zygote`，调用 `AndroidRuntime::start("com.android.internal.os.ZygoteInit", ...)`。
> - **创建虚拟机**：`frameworks/base/core/jni/AndroidRuntime.cpp`:1257 → `startVm()`（`:660`）→ `JNI_CreateJavaVM()`（`:1208`）→ `art::Runtime::Create()`（`art/runtime/runtime.cc`:822）。
> - **批量注册 JNI**：`AndroidRuntime.cpp`:1324 `startReg()` 调用 `RegisterNatives()`。
> - **进入 Java**：`FindClass("com/android/internal/os/ZygoteInit")` + `CallStaticVoidMethod()` 调用 `ZygoteInit.main()`（`frameworks/base/core/java/com/android/internal/os/ZygoteInit.java`:892）。

---

## 2.3 阶段二：为什么 `boot.art` + `preload()` 能让全机省出几百 MB 内存？

### 1. `boot.art` / `boot.oat` 的 `mmap()` 零解析加载

在 ROM 出厂编译时，系统已提前把 `String`、`Activity`、`View` 等核心类做成了堆内存快照（`boot.art`）和 ARM64 机器码（`boot.oat`）。Zygote 启动 ART 时直接用 Linux `mmap()` 把它们挂进虚拟地址空间：
- **普通 `read()`（反例）**：磁盘 → 内核缓存 → 用户堆内存（拷贝两次）→ 逐字节解析 DEX 与校验，慢且无法跨进程共享。
- **`mmap()`（正例）**：零拷贝直接把虚拟地址挂到文件页缓存上，访问哪一页才按需加载哪一页，且 `boot.art` 本身就是现成的内存对象，映射完立刻就能用。

### 2. `ZygoteInit.preload()` 制作“共享母本”

进入 `ZygoteInit.main()` 后，系统把全机 App 几乎都会用到的公共资产提前装进 Zygote：
- 预加载数千个高频核心类（执行它们的 `<clinit>` 静态初始化）；
- 预加载系统通用 Drawable / 颜色 / 字体资源、图形驱动（OpenGL/Vulkan）与公共 `.so` 库。

### 3. 两个极易被忽略、但面试高频的工程细节

1. **加载类前为什么要“临时降权”？**
   - Zygote 此时是 `root` 身份，而 `preloadClasses()` 会执行几千个类的静态代码块 `<clinit>`。为防止任意静态代码拿到 `root` 权限导致提权风险，源码在循环前显式调用 `Os.setreuid` 临时降为无特权用户，加载完再在 `finally` 里恢复。
2. **`preload()` 之后、`fork()` 之前，为什么要立刻做一次 `gcAndFinalize()`？**
   - **正例**：预加载几千个类和 XML 资源会产生大量临时垃圾对象。在 `fork()` 前先 GC 清理并整理紧实，保证给所有子进程继承的是一份干干净净的共享堆。
   - **反例（如果不先 GC 就直接 `fork()`）**：几十个 App 出生时都会把这份垃圾原样继承下来；等各 App 触发首次 GC 清理这些垃圾页时，会立刻触发大面积写时复制（COW）页拷贝，白白吃掉大量物理内存。

> **底层源码映射**
> - `ZygoteInit.preload()`：`frameworks/base/core/java/com/android/internal/os/ZygoteInit.java`:149-179；
> - 降权保护：`preloadClasses()`（`ZygoteInit.java`:277-310，第 303-304 行 `Os.setreuid(ROOT_UID, UNPRIVILEGED_UID)`）；
> - 预清理：`gcAndFinalize()`（`ZygoteInit.java`:985）。

---

## 2.4 阶段三：Linux `fork()`、写时复制（COW）与“为什么不用 Binder”

预加载完成后，Zygote 先孵化出系统大管家 **`system_server`**（AMS、WMS、PMS、`CarService` 都在里面），接着自己就在一个单线程循环里守着一根 **Unix Domain Socket** 管道，静静等待 AMS 喊它“开一个新 App”。

### 1. `fork()` 是怎么一瞬间克隆出新 App 的？

当你点击微信图标，AMS 通过 Socket 给 Zygote 发一条启动消息，Zygote 调用 Linux 的 `fork()`。`fork()` 最神奇的地方叫**“一次调用，两次返回”**：
- 调用瞬间，Linux 内核把 Zygote 分裂成**父进程（Zygote）**和**子进程（微信）**，两者从 `fork()` 下一行同时往下跑；
- 在父进程里，`fork()` 返回新进程的编号 `pid > 0`（Zygote 把 pid 报给 AMS 后，继续回头等下一个 App）；
- 在子进程里，`fork()` 返回 `pid == 0`（微信关掉继承来的 Socket 监听，走向自己的初始化流程）。

![Linux fork 虚拟页表共享与写时复制 COW 触发 4KB 拷贝原理图](images/01-cow-page-table.png)

结合 [00-前置地基](00-前置地基：读懂ART必知的Linux与内存常识.md) 讲过的页表原理：
- **`fork()` 瞬间**：内核**不拷贝任何物理内存**，只是让微信的页表和 Zygote 的页表指向同一批物理页，并标为只读——所以几十个 App 共用同一份 `boot.art` 和预加载资源；
- **发生写入时**：只有微信真正修改了某一页数据，内核才临时新分一块 **4KB** 物理页拷贝过去。
- **ART 的精妙配合**：如果 GC 标记存活对象时直接去改对象头里的标记位，就会把共享的系统对象页写脏，瞬间破坏 COW。因此 ART 故意把 GC 标记位放在对象外部的 **`mark_bitmap` 位图**里，防止扫描共享页时触发多余拷贝。

### 2. 为什么 AMS 通知 Zygote 必须用 Unix Socket，而不能用 Binder？

这是 Android 架构面试最高频的问题，核心只是一条 Linux 铁律：**多线程进程严禁 `fork()`**。

- **规则**：如果一个进程里有 5 条线程，调用 `fork()` 后，子进程**只会保留调用 `fork()` 的那 1 条线程**，其余 4 条线程在子进程里凭空蒸发。
- **反例（如果 Zygote 用 Binder）**：Binder 服务端默认开多线程池。万一线程 A 正在 `fork()`，同一微秒内另一条 Binder 线程 B 正拿着 `malloc` 内存分配锁——子进程诞生后线程 B 消失了，锁却永远没人释放，新 App 只要一申请内存就会**永久死锁**！
- **正例（单线程 Socket + 前后钩子）**：
  1. Zygote 用单线程监听 Unix Socket，杜绝 Binder 线程池；
  2. `fork()` 前先把 ART 后台的 GC/JIT 线程全部暂停（保证绝对单线程安全态）；
  3. `fork()` 后在子进程里重新拉起微信自己专属的 **JIT 线程池、后台 GC 线程与 `FinalizerDaemon`**。

> **底层源码映射**
> - `fork` 分支：`frameworks/base/core/java/com/android/internal/os/ZygoteConnection.java`:272-299（`Zygote.forkAndSpecialize()`，`pid == 0` 走 `handleChildProc`）；
> - `fork` 前停线程：`art/runtime/native/dalvik_system_ZygoteHooks.cc`:254 `ZygoteHooks_nativePreFork()` → `runtime->PreZygoteFork()`；
> - `fork` 后重启守护线程：`dalvik_system_ZygoteHooks.cc`:293 `ZygoteHooks_nativePostForkChild()` → `Runtime::StartDaemonThreads()`（`art/runtime/runtime.cc`:1244）。

---

## 2.5 阶段四：子进程“清栈”并进入 `ActivityThread.main()`

微信子进程孵化出来后，需要反射调用 `ActivityThread.main()` 正式启动 App。但源码里有一个看似绕弯的设计：**它没有在 `handleChildProc()` 里当场反射调用 `ActivityThread.main()`，而是把这个方法打包成一个 `Runnable`（`MethodAndArgsCaller`），一路 `return` 退回到最外层的 `ZygoteInit.main()` 才执行 `caller.run()`**。

**为什么要多此一举？**
- **正例（层层返回清空调用栈）**：从 `ZygoteInit.main()` 一路调用到 `findStaticMain()` 已经压了近 10 层 Zygote 内部栈帧。先 `return` 退回最顶层，就把这 10 层废弃栈帧全部弹出释放了——此后整个微信存活期间，主线程栈底干干净净，Crash 日志里也不会混进一堆莫名其妙的 `ZygoteConnection` 堆栈。
- **反例（就地直接调用）**：这 10 层 Zygote 栈帧会一辈子挂在 App 主线程栈底，既浪费栈空间，又可能让栈帧里的局部变量一直拽着 Zygote 临时对象不让 GC 回收。

至此，子进程正式进入 **`ActivityThread.main()`**：创建主线程 `Looper`、向 AMS 报到，接着进入 `BIND_APPLICATION` 创建 `LoadedApk`、`ContextImpl` 与 `Application`——无缝衔接 [AndroidContext 01 篇](../AndroidContext/01-ContextImpl创建全流程.md)。

> **底层源码映射**
> - `frameworks/base/core/java/com/android/internal/os/RuntimeInit.java`:337-373 `findStaticMain()` 返回 `new MethodAndArgsCaller(m, argv)`，最终在 `ZygoteInit.java`:1024 执行 `caller.run()`。

---

## 2.6 冷启动优化的工程正反对照

Zygote 费尽心思帮你省下了几百毫秒，但下面两种业务写法会瞬间把红利挥霍光：

| 优化维度 | 正例（顺应 Zygote/ART 机制） | 反例（破坏启动红利的典型写法） |
| --- | --- | --- |
| **`Application.onCreate()` 治理** | 主线程只初始化首屏强依赖组件，其余 SDK 用 Jetpack `App Startup` 延后到 `IdleHandler` 或子线程 | 在 `Application.onCreate()` 里同步初始化 20~30 个第三方 SDK，瞬间触发数千业务类加载与 `<clinit>` 卡死主线程 |
| **首次安装编译优化** | APK 打包 **Baseline Profiles**，安装期由 `dex2oat` 提前把启动与首页滑动关键路径编成 `.odex` 机器码（实测提速 15%~30%） | 不配 Baseline Profiles，首次安装打开时所有业务类全走解释器，首帧与首页滑动明显掉帧 |

---

## 2.7 面试高频追问

1. **Q：为什么 AMS 通知 Zygote 孵化新 App 要用 Unix Domain Socket，而不是 Binder？**
   - **答**：Linux 下多线程进程严禁 `fork()`（子进程只保留当前线程，其他持有 `malloc` 或虚拟机锁的线程消失会导致永久死锁）。Binder 默认开启多线程池，因此 Zygote 用单线程监听 Unix Socket，并在 `fork()` 前暂停 ART 后台线程，确保在绝对单线程安全态下 `fork()`。
2. **Q：`ZygoteInit.preload()` 之后、`fork()` 之前为什么要 `gcAndFinalize()`？`preloadClasses()` 为什么要降权？**
   - **答**：预加载会产生大量临时对象，提前 GC 清理可避免子进程继承垃圾页并在首次 GC 时触发多余的 COW 拷贝；降权（`Os.setreuid`）是为了防止数千个类的 `<clinit>` 静态块以 `root` 身份执行带来提权风险。
3. **Q：子进程为什么不就地调用 `ActivityThread.main()`，而要返回 `MethodAndArgsCaller` 到 `ZygoteInit.main()`？**
   - **答**：为了弹出并清空 Zygote 引导阶段的近 10 层调用栈帧，既节省主线程栈内存、避免局部变量阻止 GC，又让 App 崩溃堆栈更干净。

---

[← 上一篇：01-编译管线与DEX产物](01-编译管线与DEX产物.md) | [返回总目录](README.md) | [下一篇：03-类加载生命周期与双亲委派模型 →](03-类加载生命周期与双亲委派模型.md)
