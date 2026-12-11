# 04. ART 虚拟机类链接底层：ClassLinker、OAT 与类卸载条件

> 上一篇停留在 Java 层的 `BaseDexClassLoader` 与 `DexPathList`。本篇继续下潜进入 ART C++ 虚拟机层，剖析 **`ClassLinker` 如何完成类查找快路径、内存结构分配、字段偏移计算、虚方法表构建**，解释 OAT/VDEX 与 `ClassLoaderContext` 如何影响类加载速度，并讲透 **Class Unloading（类卸载）**的苛刻条件。

---

## 4.1 是什么：ART `ClassLinker` 的角色与定位

在 Android 运行时（ART）中，Java 层的 `ClassLoader.loadClass()` 和 `BaseDexClassLoader.findClass()` 只是外层调度入口，真正把 `.dex` 中的类元数据翻译成可执行内存结构的引擎是 C++ 单例 **`art::ClassLinker`**（`art/runtime/class_linker.cc`）。

当应用执行字节码指令触发类解析或调用 `Class.forName()` 时，最终都会进入 `ClassLinker` 的核心状态机：

```mermaid
flowchart LR
    FC["ClassLinker::FindClass<br/>查 ClassTable / BootPath / BaseDex 快路径"] --> DC["ClassLinker::DefineClass<br/>AllocClass + LoadClass 读 DEX 元数据"]
    DC --> LC["ClassLinker::LinkClass<br/>计算字段偏移 + 构建 vtable / imt"]
    LC --> VF["VerifyClass<br/>字节码校验（或读取 VDEX 预校验）"]
    VF --> EI["ClassLinker::EnsureInitialized<br/>加锁执行 <clinit> 推进至 kInitialized"]
```

---

## 4.2 核心源码链路：从 `FindClass` 到 `LinkClass`

### 1. `ClassLinker::FindClass()`：绕过 Java 反射的原生快路径

在 `art/runtime/class_linker.cc`:2923-2985 中，`FindClass()` 执行非常精准的分层查找：
1. **基本类型快速返回**：若描述符长度为 1（如 `'I'`、`'Z'`），直接返回 `FindPrimitiveClass()`；
2. **查已加载表（`LookupClass`）**：在对应 `ClassLoader` 关联的 `ClassTable` 中按哈希查找。命中则直接推进至 `EnsureResolved()` 返回，保证同一加载器内类唯一；
3. **Boot ClassPath 直查**：若 `class_loader == nullptr`（即 `BootClassLoader`），直接在 `boot_class_path_` 中搜索并调用 `DefineClass()`；
4. **数组类型动态合成**：若描述符以 `'['` 开头（如 `String[]` 数组描述符），直接调用 `CreateArrayClass()` 在内存中合成数组类（数组类不来自任何 `.dex` 文件）；
5. **标准 `BaseDexClassLoader` 原生快路径**：若当前加载器是标准的 `PathClassLoader` / `DexClassLoader`（未覆写 `loadClass()` 破坏委派），ART 直接在 C++ 层调用 **`FindClassInBaseDexClassLoader()`**（`:2972`），沿 Java 层的 `parent` 链与 `dexElements` 数组等价查找，**避免反复通过 JNI 回调 Java 层的 `loadClass()`**，大幅降低类查找开销。

### 2. `ClassLinker::DefineClass()` 与 `LoadClass()`：构建 `mirror::Class` 骨架

找到目标类所在的 `DexFile` 与 `ClassDef` 后，ART 分配一个临时的 `mirror::Class` 对象（此时状态为 `kNotReady` → `kIdx`），从 DEX 文件中读取：
- 类访问标志（`public`、`final`、`abstract` 等）；
- 父类与接口列表索引；
- 静态字段与实例字段列表（生成 `ArtField` 数组）；
- 直接方法与虚方法列表（生成 `ArtMethod` 数组，指向 DEX 字节码或 OAT 本地机器码入口）。

### 3. `ClassLinker::LinkClass()`：内存排布与虚方法表构建

当父类与所有接口都解析完成后，进入核心的 **`LinkClass()`**（`art/runtime/class_linker.cc`:5946-6005）：

```cpp
// art/runtime/class_linker.cc:5951-5970 (核心步骤节选)
CHECK_EQ(ClassStatus::kLoaded, klass->GetStatus());

if (!LinkSuperClass(klass)) return false;           // 1. 检查父类合法性（非 final/接口）
// ...
if (!LinkMethods(self, klass, interfaces, &new_conflict, imt_data)) return false; // 2. 构建 vtable 与 iftable
if (!LinkInstanceFields(self, klass)) return false; // 3. 计算实例字段内存偏移（紧缩对齐）
size_t class_size;
if (!LinkStaticFields(self, klass, &class_size)) return false; // 4. 计算静态字段偏移与类总大小
CreateReferenceInstanceOffsets(klass);              // 5. 生成 GC 扫描引用字段的位图掩码
```

- **虚方法表（vtable）与接口方法表（IMT）**：子类复制父类的 vtable，若覆写了父类虚方法则替换对应槽位上的 `ArtMethod*` 指针；新增虚方法追加到末尾。多态调用 `invoke-virtual` 时直接按固定下标查表，无需再做名称匹配。
- **字段偏移重排（Field Packing）**：`LinkInstanceFields` 按照对齐要求与引用集中原则重排字段偏移，并生成 `CreateReferenceInstanceOffsets`，使 GC 扫描对象时只需按位图读取引用字段，不必遍历全部基本类型字段。
- **临时类退役（`kRetired`）**：由于在 `LinkClass` 完成前无法预知静态字段和嵌入式虚方法表到底占多大内存，ART 先用占位大小的临时 `mirror::Class` 执行链接，算准 `class_size` 后再克隆一份准确大小的正式 `Class` 对象，并将旧的临时对象状态设为 `kRetired`（`art/runtime/class_status.h`:29-33）等待 GC 回收。

---

## 4.3 Boot Image、OAT/VDEX 与 `ClassLoaderContext`

为什么系统开机和 App 冷启动不必把所有类从头解析校验一遍？核心在于 ART 的三类持久化产物：

| 文件类型 | 核心内容 | 对类加载的加速作用 |
| --- | --- | --- |
| **Boot Image (`boot.art` / `boot.oat`)** | 预初始化的系统核心 `mirror::Class` 堆快照与本地机器码 | 开机时一次性 `mmap` 到 Zygote 地址空间，App fork 后**零加载、零解析直接使用** |
| **`.vdex` 文件** | 原始 DEX 字节码 + `dex2oat` 预校验生成的类校验状态缓存 | 安装或编译期已完成字节码安全校验，运行时跳过昂贵的控制流/数据流验证 |
| **`.odex` (`.oat`) 文件** | AOT 编译生成的原生机器码与方法查找索引表（TypeLookupTable） | 快速定位类名对应的 `ClassDef`（$O(1)$ 哈希查找），且热点方法直接执行机器码 |

### `ClassLoaderContext`（CLC）：为什么插桩热修复有时会失效或变慢

`dex2oat` 在编译期做跨类内联与虚方法优化时，强依赖**"某一个类在运行时到底由哪个 `ClassLoader` 加载"**的假设。为此 ART 在 `.oat` 文件头中记录了 **`ClassLoaderContext`**（`art/runtime/class_loader_context.cc`），描述编译时的类加载器层级与 DEX 校验和列表：
- 如果 App 运行时通过反射修改了 `dexElements`（插入热修复补丁 DEX），实际的类加载器上下文与 `.oat` 记录的 `ClassLoaderContext` 不一致；
- ART 检测到校验和不匹配后，会拒绝使用原 `.odex` 中的 AOT 机器码与内联优化，退化为重新校验或解释/JIT 执行，从而导致冷启动变慢（这也是 Tinker 采用全量合成新 DEX 并交由系统重新编译的重要原因）。

---

## 4.4 类卸载（Class Unloading）：类加载器泄漏是如何发生的

一个被加载进内存的 `Class` 对象并不是永久不可回收的，但虚拟机对**类卸载**设置了极其苛刻的条件——**必须同时满足以下全部 3 个条件，且发生 Full GC**：
1. **该类的所有实例对象都已被 GC 回收**（堆中不存在该类及其子类的任何存活实例）；
2. **加载该类的 `ClassLoader` 实例本身已被 GC 回收**（没有任何外部对象或线程持有该 `ClassLoader` 的强引用）；
3. **该类的 `java.lang.Class` 对象没有任何地方被强引用**（无法再通过反射或静态缓存访问该类）。

### 为什么插件化/热修复极易发生“方法区/Metaspace 内存泄漏”

- 在 ART 中，每个非 Boot 的 `ClassLoader` 都关联着独立的 **`LinearAlloc` 线性内存分配器**（`art/runtime/class_linker.cc`:5993），用于存放该加载器定义的所有类的 `ArtMethod`、`ArtField`、vtable、IMT 等 C++ 元数据。
- 只要插件内部启动了一个未退出的后台线程（线程的 `contextClassLoader` 或执行栈帧引用插件类）、或者在宿主单例中缓存了一个插件 `Class` / 插件对象实例，第 2 或第 3 条就永远无法满足。结果就是：**整个插件 `ClassLoader` 加载的上千个类及其关联的 `LinearAlloc` 原生内存永远无法卸载**，多次动态加载插件后直接触发原生内存耗尽（Native OOM）。

---

## 4.5 面试高频追问

1. **Q：ART 下 `ClassLinker` 的 `LinkClass` 阶段主要做什么？为什么会出现 `kRetired` 状态？**
   - **答**：`LinkClass` 主要负责链接父类、合并构建虚方法表（vtable）与接口方法表（IMT）、计算实例字段与静态字段的内存偏移并生成 GC 引用位图。因为在静态字段与嵌入式方法表大小算出之前，ART 无法确定 `mirror::Class` 对象所需的精确字节数，所以先分配一个临时占位 `Class` 执行链接，算准大小后再克隆出最终尺寸的 `Class` 实例，并把旧占位对象标记为 `kRetired` 等待 GC 回收。
2. **Q：Java 类在什么情况下会被卸载？如何避免动态加载导致的类卸载失败？**
   - **答**：必须同时满足三个条件：堆中无该类存活实例、对应的 `Class` 对象无强引用、定义它的 `ClassLoader` 实例已被 GC 回收。工程中要避免宿主的静态单例、未注销监听器或长生命周期线程（包括 `ThreadLocal` 和 TCCL）持有插件类实例或插件 `ClassLoader` 的引用。
3. **Q：为什么 Android 进程启动后，访问 `String`、`Activity` 等系统类几乎不需要耗费类加载时间？**
   - **答**：因为系统框架核心类在设备启动阶段已被预加载并固化为 Boot Image（`boot.art` / `boot.oat`），直接通过 `mmap` 映射到 Zygote 进程的内存空间中。所有应用进程由 Zygote `fork` 产生，通过写时复制（Copy-on-Write）直接共享这些已经处于初始化/链接完成状态的 `mirror::Class` 镜像，无需重复解析 DEX。
