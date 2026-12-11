# 01. 编译管线与 DEX 产物

> **开篇定位**：Android Runtime（ART）不是 VMware 那种模拟整台硬件的**系统虚拟机（System VM）**，而是运行在单个 Linux 进程内的**进程级托管运行时（Process VM）**。在看 ART 如何启动和执行代码之前，必须先搞清：**Android 为什么不像纯 C/C++ 或 iOS（LLVM+ARC）那样直接分发原生机器码？以及我们的 `.java` / `.kt` 源码究竟变成了哪几种 ART 产物文件？**

---

## 1.0 背景：为什么 Android 选择托管运行时与 `.dex` 中间格式？

| 架构维度 | 纯 C/C++ 原生方案 | iOS (LLVM + ARC) | Android ART 托管运行时 |
| --- | --- | --- | --- |
| **硬件指令集生态** | 强绑定 CPU 架构（ARM64/x86 须多套编译） | 苹果全系自研 ARM64，硬件高度统一 | **芯片高度碎片化**（ARM64/ARMv7/x86_64/车机异构），靠平台无关 `.dex` 实现单一 APK 分发 |
| **内存安全与回收** | 手动 `malloc`/`free`，野指针越界直接 `SIGSEGV` | 编译期 **ARC（引用计数）**，无 GC 停顿但须手动用 `weak` 破循环引用 | **屏蔽裸指针 + 可达性追踪 GC**，可自动回收不可达循环引用环，守住百万级生态的稳定性底线 |
| **语言无关性** | C/C++ ABI | Swift / Objective-C | Java 与 Kotlin 经 `javac`/`kotlinc` 与 D8/R8 均统一输出 `.dex`，对 ART 完全透明 |

---

## 1.1 编译管线全景：从 `.java` / `.kt` 到 ART 产物全家桶

Android 应用代码在到达手机 CPU 执行之前，依次经历两段转换：**构建期（开发机/CI）**与**设备端（安装/空闲期 `dex2oat`）**：

| 产物文件 | 生成时机 | 内部存放内容 | 核心作用 |
| --- | --- | --- | --- |
| **`.class`** | 开发机 `javac` / `kotlinc` | 单类字节码与单类独立常量池（基于操作数栈） | 编译中间产物，**不会直接打入 APK** |
| **`.dex`** | 开发机 `D8` / `R8` | 工程多类合并后的寄存器字节码 + **全局去重常量池** | 打入 APK（`classes.dex`、`classes2.dex`），平台无关分发格式 |
| **`.vdex`** | 设备端 `dex2oat` | 原始未压缩 DEX 字节码 + **类安全校验结果缓存** | 运行时跳过昂贵的字节码控制流/数据流校验（Verify） |
| **`.odex` (`.oat`)** | 设备端 `dex2oat` | 热点或全量方法经 AOT 编译后的 **ARM64/x86 本地机器码** + 快速类查找表 | 直接被 CPU 执行以获得原生峰值性能 |
| **`boot.art` / `boot.oat`** | 系统固件构建期 | 核心系统类（`java.*`/`android.*`）的**堆内存快照**与本地机器码 | 开机由 Zygote `mmap` 零解析直接映射，全机进程只读共享 |

---

## 1.2 为什么 Android 必须用 `.dex` 替代 `.class`？

### 1. 常量池全局去重：解决移动端的体积与内存瓶颈

无论是 `.class` 还是 `.dex`，都用**常量池（Constant Pool）**集中存放字面量（字符串、整数）与符号引用（类名、字段名、方法签名），字节码指令只引用短编号（如 `#2`、`#5`）。
- **JVM `.class`（反例）**：每个类一个独立 `.class` 文件，各自带一套独立常量池。一个包含 5000 个类的中型应用，每个类都重复存储 java.lang.String、android.content.Context 等高频符号，造成数倍存储冗余与海量小文件随机 I/O。
- **Android `.dex`（正例）**：`D8`/`R8` 将所有 `.class` 合并为单一 `classes.dex`，把字符串池、类型池、方法原型池（Proto）**全局去重合并**，大幅压缩 APK 体积与加载时的内存映射页数。
- **工程边界（MultiDex 反例）**：单个 `.dex` 的方法引用索引采用 16 位无符号整数，上限为 **65536**。若大型工程引入过多 SDK 且未启用 **MultiDex**（拆分为 `classes.dex`、`classes2.dex`），构建阶段会直接报错 `DexIndexOverflowException`。

### 2. 栈式指令集（JVM）vs 虚拟寄存器指令集（ART DEX）

![JVM 栈式指令集与 Android DEX 虚拟寄存器指令集对比](images/03-stack-vs-register-isa.png)

用本机 `javap -v` 反编译极简方法 `static int add(int a, int b) { return a + b; }`，观察 JVM `.class` 字节码：

```text
  static int add(int, int);
    Code:
      stack=2, locals=2, args_size=2
         0: iload_0      // 从局部变量槽 0 压入参数 a 到操作数栈
         1: iload_1      // 从局部变量槽 1 压入参数 b 到操作数栈
         2: iadd         // 弹出栈顶两数相加，结果压回栈顶
         3: ireturn      // 弹出栈顶结果返回
```

而在 **Android `.dex` 的虚拟寄存器指令集**中，等价操作仅需两条指令：

```text
add-int v0, p0, p1   // 直接对参数寄存器 p0 与 p1 相加，结果写入虚拟寄存器 v0
return v0            // 返回 v0
```

| 对比维度 | JVM `.class` 栈式指令集 | Android `.dex` 虚拟寄存器指令集 |
| --- | --- | --- |
| **指令条数与内存读写** | 指令短但条数多，频繁在局部变量表与操作数栈间搬运 | 指令条数大幅减少，直接操作虚拟寄存器 |
| **移动端功耗与硬件亲和度** | 面向跨平台可移植性设计，不假设物理寄存器数量 | 高度契合移动端 ARM64 多物理寄存器架构，**更省 CPU 周期与电量** |

---

## 1.3 五大方法调用指令：多态、构造与 Lambda 脱糖

字节码通过 5 条指令区分“编译期静态绑定”与“运行期动态派发”：

| 指令 | 目标方法 | 解析时机 | Android 实例与反例 |
| --- | --- | --- | --- |
| `invokestatic` | 静态方法 | 编译期确定 | 工具类静态调用，零虚表开销 |
| `invokespecial` | 构造方法 `<init>`、`private`、`super` | 编译期确定 | `private` 方法绝不可能被子类覆写，无需查虚表 |
| `invokevirtual` | 普通实例方法 | 运行期查虚方法表（vtable） | **正例**：`ViewGroup.dispatchDraw()` 持基类 `View` 调 `draw()` 路由到各自定义 `View.onDraw()`；**反例**：若全用静态绑定，整个 Android 自定义控件多态体系将直接失效 |
| `invokeinterface` | 接口方法 | 运行期查接口方法表（IMT） | `Runnable.run()`、`OnClickListener.onClick()` |
| `invokedynamic` | Lambda / 方法引用 | JVM 运行期动态引导；**Android 构建期 D8 脱糖（Desugaring）** | **正例**：无状态 Lambda 经 D8 脱糖可复用静态单例；**反例**：传统手写大量匿名内部类不仅膨胀方法数，还会隐式捕获外部 `Activity`（`this$0`）引发泄漏 |

---

## 1.4 本章小结与衔接

至此，你已经看清了 ART 世界里全部静态产物的来龙去脉：开发者交付的是平台无关的 **`.dex`**，设备系统预置的是已经完成内存布局固化与 AOT 编译的 **`boot.art` / `boot.oat`**。

下一篇（[02. ART 的诞生与孵化：init、Zygote、Fork 与 COW](02-Zygote与ART进程孵化.md)）将进入动态运行世界：看设备开机后，`init` 和 `Zygote` 如何用 `mmap()` 把 `boot.art` 变成鲜活的内存空间，并孵化出 `system_server` 与你的 App 进程。

---

[返回总目录](README.md) | [下一篇：02-Zygote与ART进程孵化 →](02-Zygote与ART进程孵化.md)
