# 01. 从字节码到 Class 对象：类加载的完整生命周期

> 本篇解决一个核心问题：**我们写的 `.java` 源码，究竟经历了哪些步骤，才变成虚拟机内存里一个可以 `new`、可以调方法的 `Class` 对象？** 同时解释为什么有些写法会触发静态代码块 `<clinit>`，而有些写法不会，以及 Android 编译期的 `android.jar` 与运行期真身是如何衔接的。

---

## 1.1 是什么：类加载的本质

**类加载（Class Loading）是虚拟机在运行期按需将类的二进制描述（JVM 的 `.class` 字节码或 ART 的 `.dex` 字节码）读入内存，完成校验、内存布局规划、符号引用替换与静态初始化，最终在堆/方法区中生成一个代表该类的 `java.lang.Class` 运行时对象的全过程。**

与 C/C++ 在编译链接阶段就把所有函数地址和结构体偏移量写死在可执行文件中不同，Java 与 Android 采用**运行期动态加载与动态链接**：
- **按需加载**：程序启动时不会把成千上万个类一次性全部加载进内存，而是在第一次真正用到某个类时才由类加载器读入。
- **跨平台与二进制兼容**：只要类结构保持向后兼容，父类新增非私有方法或调整字段内部顺序时，子类字节码无需重新编译，运行期由虚拟机重新计算字段偏移与虚方法表（vtable）即可。

---

## 1.2 为什么类加载不能“一步到位”，而要拆成 5 个阶段

一个类从磁盘文件变成可运行的 `Class` 对象，必须严格经历 **加载（Loading）→ 链接（Linking：验证、准备、解析）→ 初始化（Initialization）** 三个大阶段、五个子步骤：

```mermaid
flowchart LR
    L["1. 加载 Loading<br/>读字节流 → 生成 Class 对象"] --> V["2. 验证 Verification<br/>格式/字节码/符号安全校验"]
    V --> P["3. 准备 Preparation<br/>为 static 变量分配内存并赋零值"]
    P --> R["4. 解析 Resolution<br/>符号引用 → 直接引用（可延迟）"]
    R --> I["5. 初始化 Initialization<br/>执行 <clinit> 赋真实初值与静态块"]
```

之所以拆解得如此细致，是出于以下三项工程考量：
1. **安全性边界（验证阶段独立）**：字节码可能来自网络下载的插件或被篡改的 DEX 文件，必须在分配静态内存和执行任何代码之前完成魔数、栈帧深度、类型转换合法性检查。
2. **解决循环依赖与零值语义（准备与初始化分离）**：假设类 A 的静态变量依赖类 B，类 B 又依赖类 A。先在**准备阶段**统一分配内存并清零（`int` 为 `0`、`boolean` 为 `false`、引用为 `null`），再在**初始化阶段**执行赋值逻辑，保证任何字段在赋值代码执行前绝不会读到未定义的随机脏内存。
3. **支持按需延迟解析（解析阶段可后置）**：方法体内引用了一个罕见异常类，在类加载时无需立即把那个异常类也递归加载进来，可以等到真正执行到那条字节码指令时再触发解析（Lazy Resolution），大幅降低冷启动耗时。

---

## 1.3 五阶段底层原理逐层剖析

### 阶段 1：加载（Loading）

虚拟机在此阶段完成三件事：
1. 通过类的全限定名（如 `android.app.ContextImpl`）获取定义此类的二进制字节流（来源可以是本地 `.class` / `.dex`、APK 压缩包、网络流、甚至运行时动态生成的字节数组）；
2. 将字节流所代表的静态存储结构转化为虚拟机内部的数据结构（JVM 写入**元空间 Metaspace**，ART 在堆中构建 `mirror::Class` 与 `ArtMethod`/`ArtField` 数组）；
3. 在堆中生成一个代表该类的 `java.lang.Class` 对象，作为程序访问这些元数据的唯一入口。

### 阶段 2：验证（Verification）

确保输入的字节码符合虚拟机规范且不会危害进程安全，涵盖四个维度：
- **文件格式验证**：校验 JVM 魔数 `0xCAFEBABE` 或 DEX 魔数 `dex\n035\0`、版本号及校验和；
- **元数据验证**：检查是否有父类（除 `Object` 外）、是否继承了 `final` 类、是否覆写了 `final` 方法；
- **字节码验证**：通过数据流与控制流分析，确保操作数栈不会下溢/上溢、类型转换合法、跳转指令不会跳出方法体；
- **符号引用验证**：确保引用的类、字段、方法存在且当前类具备访问权限（否则抛出 `NoSuchFieldError` / `IllegalAccessError`）。

### 阶段 3：准备（Preparation）

**核心规则**：为**类变量（`static` 变量）**分配内存并设置**类型零值**，实例变量随对象在堆中分配，不在此阶段处理。

```java
public static int count = 123;          // 准备阶段后 count = 0；初始化阶段才变为 123
public static final int MAX = 100;      // 编译期 ConstantValue 属性，准备阶段直接赋值为 100
```

注意第二行：被 `static final` 修饰的基本类型或字符串字面量在编译期会生成 `ConstantValue` 属性，准备阶段即可直接赋为真实值，无需等待 `<clinit>`。

### 阶段 4：解析（Resolution）

将常量池中的**符号引用（Symbolic References）**替换为**直接引用（Direct References）**：
- **符号引用**：一组用来描述目标的字面量（如 `"java.lang.String"`、`getResources()` 的方法描述符），与内存布局无关；
- **直接引用**：直接指向目标的内存指针、`ArtMethod*` 地址或偏移量，必须保证目标已经加载到内存中。

### 阶段 5：初始化（Initialization）

这是真正开始执行类中 Java 静态代码的阶段——虚拟机执行由编译器自动收集类变量赋值语句与 `static {}` 静态代码块合并而成的 **`<clinit>()`** 方法：
- **收集顺序**：严格按源码中语句出现的先后顺序合并。
- **父子顺序**：虚拟机保证在执行子类的 `<clinit>()` 之前，父类的 `<clinit>()` 已经执行完毕（`Object` 最先）。
- **线程安全锁**：虚拟机会对 `<clinit>()` 的执行加锁。多线程同时初始化同一个类时，只有一个线程执行 `<clinit>()`，其余线程阻塞等待；如果 `<clinit>()` 中存在耗时操作或死锁，会导致所有调用线程卡死，这也是经典单例静态内部类写法（Initialization-on-demand holder）天然线程安全的底层原因。

---

## 1.4 主动引用 vs 被动引用：什么时候才触发 `<clinit>`？

JVM 规范严格规定了**有且仅有 6 种“主动引用”场景**会立即触发类的初始化阶段：
1. 遇到 `new`、`getstatic`、`putstatic`、`invokestatic` 这四条字节码指令时（注意：读取 `static final` 常量在编译期已被折叠，不产生 `getstatic`）；
2. 使用 `java.lang.reflect` 包对类进行反射调用（如 `Class.forName("...")` 默认 `initialize = true`）；
3. 初始化一个类时，发现其父类尚未初始化，先触发父类初始化；
4. 虚拟机启动时，包含 `main()` 方法的主类；
5. JDK 7+ 动态语言支持中，`MethodHandle` 解析结果为静态方法/字段且对应类未初始化时；
6. JDK 8+ 接口中定义了 `default` 默认方法，其实现类初始化时先触发接口初始化。

除此之外的所有引用方式均为**被动引用**，**不会触发 `<clinit>`**。

### 本机实测：常量折叠、数组与子类访问父类静态字段

我们在本机使用 `javac` 与 `javap` 实测以下 3 种常见被动引用场景：

```java
// InitLab.java
class Parent {
    static int parentVal = 10;
    static { System.out.println("Parent <clinit>"); }
}
class Child extends Parent {
    static final int CONST = 100;
    static { System.out.println("Child <clinit>"); }
}
public class InitLab {
    public static void main(String[] args) {
        System.out.println("--- 1. constant ---");
        System.out.println(Child.CONST);
        System.out.println("--- 2. array ---");
        Child[] arr = new Child[4];
        System.out.println("--- 3. child access parent static ---");
        System.out.println(Child.parentVal);
    }
}
```

本机编译运行输出（OpenJDK 11）：

```text
--- 1. constant ---
100
--- 2. array ---
--- 3. child access parent static ---
Parent <clinit>
10
```

再通过 `javap -c -p InitLab` 查看 `main()` 字节码，真相一目了然：

```text
  11: bipush        100          // 场景1：Child.CONST 在编译期已被常量折叠为直接压栈 100，字节码里根本没有 Child
  ...
  24: iconst_4
  25: anewarray     #5           // 场景2：创建的是数组类型 "[LChild;"，不触发元素类 Child 的初始化
  ...
  40: getstatic     #9           // 场景3：Field Child.parentVal:I，字段直接定义在 Parent，只初始化 Parent
```

---

## 1.5 JVM 与 Android ART 内部表示对照

虽然外在语义完全遵守 Java 规范，但 JVM（HotSpot / Corretto 17）与 Android ART 在内存结构与状态机上存在显著差异：

| 对比维度 | JVM (HotSpot / Corretto 17) | Android ART (AAOS 13) |
| --- | --- | --- |
| **字节码载体** | `.class` 文件（每个类一个独立文件，栈式指令集） | `.dex` 文件（多类合并、常量池去重、寄存器指令集）与 `.oat`/`.vdex` |
| **元数据存储位置** | **Metaspace（元空间，本地内存）** 存储 `InstanceKlass`，Java 堆仅存 `java.lang.Class` 镜像 | `mirror::Class`（`art/runtime/mirror/class.h`:87）直接作为托管对象分配在 **ART 堆**中，关联 `ArtField` 与 `ArtMethod` |
| **状态机细粒度** | 加载 → 验证 → 准备 → 解析 → 初始化 | 在 `ClassStatus`（`art/runtime/class_status.h`:29-80）中细化为 `kNotReady` → `kIdx` → `kLoaded` → `kResolving` → `kResolved` → `kVerified` → `kInitialized` 等十余个状态 |
| **Boot 类预加载** | 运行时按需加载或通过 AppCDS 共享归档 | 系统开机直接将 `boot.art`（内存映射镜像）mmap 进 Zygote 进程，所有 App fork 后**零加载开销直接共享** |

### 衔接 `00` 篇：为什么编译期 `android.jar` 没有实现，运行期却能跑通？

在开发 Android 应用时：
1. **编译阶段**：`javac` 面向的是 SDK 目录下的 `android.jar`。这是一个**签名桩（Stub）Jar**，只保留了公开类的签名（方法体全为 `throw new RuntimeException("Stub!")`），包级私有类如 `ContextImpl` 甚至根本未被收录。此时编译器只做**语法与类型检查**，记录下符号引用（例如调用 `ContextWrapper.getResources()`）。
2. **打包阶段**：`android.jar` **不会**被打进 APK 的 `classes.dex` 中。
3. **运行阶段**：App 在设备 ART 虚拟机启动后，引用 `Context`、`ContextWrapper` 或 `Activity` 时，类加载器向上委派给 `BootClassLoader`，由后者从系统固件的 `framework.jar`（及其对应的 `boot.art` / `boot.oat`）中加载真正的实现类与 `ContextImpl` 真身，完成符号引用解析并执行真实代码。

---

## 1.6 面试高频追问

1. **Q：静态内部类单例模式为什么既能延迟加载，又天然线程安全？**
   - **答**：外部类加载时并不会主动引用静态内部类 `Holder`，因此不会触发 `Holder` 的类加载与初始化；直到第一次调用 `getInstance()` 访问 `Holder.INSTANCE`（`getstatic` 主动引用）时，才触发 `Holder` 的加载与 `<clinit>()` 执行。而虚拟机规范强制保证 `<clinit>()` 在多线程环境下由虚拟机内部加锁同步执行且仅执行一次，因此无需额外写 `synchronized` 即可保证线程安全。
2. **Q：`Class.forName("com.example.Foo")` 和 `classLoader.loadClass("com.example.Foo")` 在类加载阶段有什么区别？**
   - **答**：`Class.forName(name)` 默认等价于 `Class.forName(name, true, currentLoader)`，会把类的生命周期一直推进到**初始化阶段（执行 `<clinit>()`）**，例如 JDBC 驱动注册就是利用这一点；而 `ClassLoader.loadClass(name)` 默认 `resolve = false`，仅完成**加载阶段**生成 `Class` 对象，不会执行 `<clinit>()`，直到真正 `newInstance()` 或首次主动引用时才触发初始化。
3. **Q：如果类的 `<clinit>()` 静态代码块抛出未捕获异常，会发生什么？**
   - **答**：初始化阶段会失败并向调用方抛出 `ExceptionInInitializerError`；同时虚拟机将该类的状态标记为错误态（ART 中为 `kErrorResolved` / `kErrorUnresolved`，`art/runtime/class_status.h`:35-40），后续任何线程再次尝试使用该类时，不会重新执行 `<clinit>()`，而是直接抛出 `NoClassDefFoundError`。
