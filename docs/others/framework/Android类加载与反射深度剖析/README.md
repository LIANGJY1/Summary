# 深入理解类加载与反射：从 JVM 规范到 Android ART 源码

> 本系列从零基础直觉出发，打通 **Java 语言规范 / OpenJDK (Corretto 17)** 与 **Android 13 ART / libcore / Framework** 两条技术线，彻底讲透“类是如何被加载进虚拟机”、“双亲委派与运行期包身份如何裁决权限”、“反射与动态代理为何有效又为何变慢”，以及 **Hidden API 审计、热修复插桩、R8 混淆排查**等工程实战难题。

---

## 阅读路线与模块目录

### 模块一：类加载地基——把“类如何变成内存里的 Class 对象”讲透
- [01. 从字节码到 Class 对象：类加载的完整生命周期](01-从字节码到Class对象：类加载的完整生命周期.md)
  - 加载、验证、准备、解析、初始化（`<clinit>`）五阶段；主动引用 vs 被动引用（常量折叠、数组、继承字段）；JVM Metaspace vs ART `mirror::Class`；编译期 `android.jar` 桩与运行期真身对照。
- [02. 类加载器与双亲委派模型：谁在加载、为何委派、如何破坏](02-类加载器与双亲委派模型：谁在加载、为何委派、如何破坏.md)
  - `loadClass()` / `findClass()` / `defineClass()` 模板职责；**JVM 规范 §5.3 运行期类身份与运行期包身份**；双亲委派源码对照；破坏双亲委派的 4 种标准机制（TCCL、SPI、容器隔离、`DelegateLastClassLoader`）。

### 模块二：Android ART 类加载架构——从 Java 包装层直达 C++ `ClassLinker`
- [03. Android 类加载器家族：Boot、Path、Dex 与 InMemoryDexClassLoader](03-Android类加载器家族：Boot、Path、Dex与InMemoryDexClassLoader.md)
  - `BaseDexClassLoader` → `DexPathList` → `Element[] dexElements` 与 `nativeLibraryPathElements`；`PathClassLoader` 与 `DexClassLoader` 演进；`InMemoryDexClassLoader`；`LoadedApk.getClassLoader()` 装配全链路。
- [04. ART 虚拟机类链接底层：ClassLinker、OAT 与类卸载条件](04-ART虚拟机类链接底层：ClassLinker、OAT与类卸载条件.md)
  - `ClassLinker::FindClass` → `DefineClass` → `LinkClass`（字段偏移排布、vtable/iftable）→ `EnsureInitialized`；Boot Image / VDEX / ODEX 与 `ClassLoaderContext`；类卸载条件与动态加载内存泄漏。

### 模块三：反射机制与动态代理——原理、性能真相与工程范式
- [05. 反射的本质与核心 API：Class、Field、Method 与 Constructor 原理](05-反射的本质与核心API：Class、Field、Method与Constructor原理.md)
  - 静态绑定 vs 运行期动态寻址；`Class.forName()` 与 `ClassLoader.loadClass()` 差异；`setAccessible(true)` 与修饰符绕过；泛型擦除后的 `Signature` 属性与 `TypeToken` 原理；`Instrumentation.newActivity()` 源码联动。
- [06. 反射为什么慢？JVM Inflation 与 ART C++ 调用链路对比](06-反射为什么慢？JVM Inflation与ART C++调用链路对比.md)
  - JVM 15 次阈值 Inflation 字节码生成 vs ART 无 Inflation 全程 JNI 进入 `art/runtime/reflection.cc`；五大性能开销拆解；缓存、`MethodHandle` 与 APT 编译期生成替代方案。
- [07. 动态代理与字节码增强：Proxy、InvocationHandler 与 Retrofit 实战](07-动态代理与字节码增强：Proxy、InvocationHandler与Retrofit实战.md)
  - `Proxy.newProxyInstance()` 在 JVM（`ProxyGenerator` 字节码生成）与 ART（`ClassLinker::CreateProxyClass` 内存合成）下的实现差异；反编译 `$Proxy0` 实证为何只能代理接口；`Retrofit` 动态代理 + 反射注解 + 缓存源码拆解。

### 模块四：Android 安全审计、高阶工程实战与面试闭环
- [08. Android Hidden API 限制机制：从绕过反射到 ART 审计源码](08-Android Hidden API限制机制：从绕过反射到ART审计源码.md)
  - `@hide` 与 `@UnsupportedAppUsage`；ART `ShouldDenyAccessToMemberImpl()` 裁决源码；平台签名豁免机制；元反射绕过原理及 Android 11+ 收紧。
- [09. 类加载与反射的工程实战：热修复、插件化与 R8 混淆坑点](09-类加载与反射的工程实战：热修复、插件化与R8混淆坑点.md)
  - Dex 插桩热修复与 ART AOT/内联陷阱；插件化核心 Hook 与限制；R8 重命名/Tree Shaking 导致的反射崩溃与 `-keep` 策略；`createPackageContext()` 跨包加载代码。
- [10. 类加载与反射高频面试题与原理速查全集](10-类加载与反射高频面试题与原理速查全集.md)
  - 20+ 道高频深挖题、连续追问链路与核心机制速查表。

---

## 源码约定

- OpenJDK 通用源码引自本地 **Corretto 17**（`corretto-17` 仓库的 java.base 模块）。
- Android 虚拟机与运行库引自本地 **AAOS 13**，路径相对源码根目录（如 libcore、art、frameworks/base 目录）。
- 相关前置阅读：[00. ContextImpl：包级私有的唯一实现与真实状态](../AndroidContext/00-ContextImpl包级私有实现与真实状态.md)。
