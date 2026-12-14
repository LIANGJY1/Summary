# 04. Android 类加载器与 ART `ClassLinker` 底层

> 上一篇从规范与 Java 层讲清了类加载生命周期与双亲委派。本篇下潜到 **Android `dalvik.system` 加载器家族**与 **ART C++ 引擎 `ClassLinker`**，彻底讲透 `PathClassLoader` 与 `DexClassLoader` 的源码真相、`vtable` 虚方法表与动态字段偏移（如何解决脆弱基类问题）、`ClassLoaderContext` 校验降速，以及类卸载三条件与 `LinearAlloc` 原生内存泄漏。

---

## 4.1 Android `BaseDexClassLoader` 家族与 `DexPathList`

标准 JVM 使用 `URLClassLoader` 加载 `.class`/`.jar`，而 Android 执行的是多类合并、常量池去重后的 `.dex` 字节码，并需同时管理 `.so` 原生库路径，因此在 `dalvik.system` 下自建了 `BaseDexClassLoader` 体系：

```mermaid
classDiagram
    ClassLoader <|-- BootClassLoader
    ClassLoader <|-- BaseDexClassLoader
    BaseDexClassLoader <|-- PathClassLoader
    BaseDexClassLoader <|-- DexClassLoader
    BaseDexClassLoader <|-- InMemoryDexClassLoader
    PathClassLoader <|-- DelegateLastClassLoader

    class BaseDexClassLoader {
        -DexPathList pathList
        +findClass(name)
        +findLibrary(name)
    }
```

| 类加载器 | 核心用途 | 源码锚点 |
| --- | --- | --- |
| `BootClassLoader` | 进程全局单例，加载系统 Boot Classpath（`boot.art` / `framework.jar`） | `libcore/ojluni/src/main/java/java/lang/ClassLoader.java`:1352 |
| `PathClassLoader` | 系统用于加载已安装 APK 的默认应用类加载器 | `libcore/dalvik/src/main/java/dalvik/system/PathClassLoader.java`:33 |
| `DexClassLoader` | 动态加载外部 `.dex`/`.apk`/`.jar`，常用于插件化 | `libcore/dalvik/src/main/java/dalvik/system/DexClassLoader.java`:35 |
| `InMemoryDexClassLoader` | Android 8.0+ 引入，直接从内存 `ByteBuffer[]` 加载 DEX，无需落盘（适合加壳解密与 `W^X` 收紧场景） | `libcore/dalvik/src/main/java/dalvik/system/InMemoryDexClassLoader.java`:32 |
| `DelegateLastClassLoader` | Android 8.1+ 引入，先 Boot、再自身、最后 Parent 的隔离加载器 | `libcore/dalvik/src/main/java/dalvik/system/DelegateLastClassLoader.java`:45 |

### 核心引擎：`BaseDexClassLoader` → `DexPathList`

`PathClassLoader`、`DexClassLoader` 和 `InMemoryDexClassLoader` 本身几乎没有逻辑，查找全部委托给基类 `BaseDexClassLoader`（`BaseDexClassLoader.java`:245-275）：先查前置共享库 `sharedLibraryLoaders` → 再查自身 `pathList.findClass()` → 再查后置共享库 `sharedLibraryLoadersAfter`。

`DexPathList`（`DexPathList.java`:65）内部维护两张核心数组：
1. **`Element[] dexElements`**：`DexPathList.findClass()`（`:545-557`）严格从下标 `0` 顺序遍历，**先命中先返回（First-Win）**——这正是经典 Dex 插桩热修复的机制基础。
2. **`NativeLibraryElement[] nativeLibraryPathElements`**：供 `System.loadLibrary()` 通过 `findLibrary()` 定位 `.so` 文件（插件加载器若漏传 `librarySearchPath`，JNI 库将无法定位）。

### `PathClassLoader` vs `DexClassLoader`：Android 8.0+ 源码真相

- **Android 8.0 之前**：`DexClassLoader` 允许传入应用私有 `optimizedDirectory` 输出优化后的 `.odex`，因此可加载外部未安装 DEX；`PathClassLoader` 传 `null` 只能用系统目录。
- **Android 8.0（API 26）起**：`DexClassLoader` 构造函数直接**丢弃**了 `optimizedDirectory`，向父类硬编码传入 `null`（`DexClassLoader.java`:58），与 `PathClassLoader` **运行时行为完全一致**，二者均可加载外部路径的 `.dex`/`.apk`，保留两个类名仅作 API 兼容。

### App 启动时 `LoadedApk.getClassLoader()` 全链路

应用冷启动时，`LoadedApk.getClassLoader()`（`frameworks/base/core/java/android/app/LoadedApk.java`:1240-1252）收集基础 APK、Split APK 与 `mLibDir`，挂载 `<uses-library>` 前置共享库，经 `ApplicationLoaders` 创建主 `PathClassLoader`（`parent` 指向 `BootClassLoader`），最后调 `registerAppInfoToArt()` 向 ART 上报代码路径用于 JIT/AOT 热点采样。

---

## 4.2 ART C++ `ClassLinker` 底层：把静态 `.dex` 变成活的内存布局

找到 `.dex` 里的类字节码后，CPU 还不能直接用它——`.dex` 里只声明了“继承自 `Activity`、有字段 `int count`、方法 `onCreate()`”，**并未写死内存偏移与跳转地址**。真正把字节码装配成可执行内存结构的是 C++ 单例 **`art::ClassLinker`**（`art/runtime/class_linker.cc`）：

![PathClassLoader 与 ART ClassLinker 构建 vtable 和动态字段偏移原理图](images/03-classlinker-vtable.png)

```mermaid
flowchart LR
    FC["ClassLinker::FindClass<br/>查 ClassTable / Boot / BaseDex 快路径"] --> DC["ClassLinker::DefineClass<br/>AllocClass + LoadClass 读 DEX 元数据"]
    DC --> LC["ClassLinker::LinkClass<br/>建 vtable/IMT + 动态算字段偏移"]
    LC --> VF["VerifyClass<br/>校验（或直接复用 VDEX 缓存）"]
    VF --> EI["ClassLinker::EnsureInitialized<br/>加锁执行 <clinit> → kInitialized"]
```

### 1. `FindClass()` 原生快路径（`art/runtime/class_linker.cc`:2923-2985）

分层查找：基本类型直返 → 查 `ClassTable` 缓存（`LookupClass`）→ `BootClassLoader` 直查 `boot_class_path_` → `'['` 开头数组类内存中动态合成（`CreateArrayClass`）→ **标准 `BaseDexClassLoader` 原生快路径**：若加载器未覆写 `loadClass()`，ART 直接在 C++ 层执行 **`FindClassInBaseDexClassLoader()`**（`:2972`），沿 `parent` 与 `dexElements` 等价查找，**免去反复经 JNI 回调 Java 层 `loadClass()`**。

### 2. `LinkClass()` 三大装配工作（`art/runtime/class_linker.cc`:5946-6005）

1. **构建虚方法表（`vtable`）与接口方法表（IMT）**：
   - 父类 `Activity` 的 `vtable[5]` 存 `Activity.onCreate()` 地址；子类 `MainActivity` 复制父类表并把 `vtable[5]` 替换为 `MainActivity.onCreate()`。
   - 运行期执行 `act.onCreate()` 时，机器码直接按固定下标 `vtable[5]` $O(1)$ 跳转，无需查字符串。
2. **动态算字段偏移（Field Packing）解决“脆弱基类问题”**：
   - 若像 C++ 在编译期写死“父类占 256B，子类 `count` 在 `+256`”，手机升级 Android 新版给 `Activity` 新增字段后，旧 APK 就会把父类内存写穿。
   - ART 在加载期根据当前系统父类真实大小动态排布子类字段、按对齐压缩内存空洞，并调 `CreateReferenceInstanceOffsets()` 生成 **GC 引用位图**（GC 扫描时跳过 `int`/`long` 只扫引用字段）。
3. **临时占位类退役（`kRetired`）**：
   - 链接前无法预知静态字段和嵌入式 `vtable` 的最终尺寸，ART 先分配临时占位 `mirror::Class` 执行链接，算准 `class_size` 后克隆出正式 `Class` 对象，把旧占位对象标记为 `kRetired`（`art/runtime/class_status.h`:29-33）交给 GC 回收。

---

## 4.3 Boot Image、`.vdex`/`.odex` 与 `ClassLoaderContext` 降速陷阱

| 产物类型 | 核心内容 | 对类加载的加速作用 |
| --- | --- | --- |
| **Boot Image (`boot.art` / `boot.oat`)** | 预初始化的系统核心 `mirror::Class` 堆快照与机器码 | 开机一次性 `mmap` 到 Zygote，App `fork` 后 COW 零加载共享 |
| **`.vdex`** | 原始 DEX + 预校验状态缓存 | 运行时跳过昂贵的字节码数据流/控制流验证 |
| **`.odex` (`.oat`)** | AOT 原生机器码 + `TypeLookupTable` | $O(1)$ 哈希定位 `ClassDef`，热点方法直跑机器码 |

**热修复插桩后冷启动为什么会变慢？（`ClassLoaderContext` 校验失败）**
`dex2oat` 编译 `.odex` 做跨类内联时，会在 `.oat` 头中盖戳记录编译期的类加载器结构与 DEX 校验和——**`ClassLoaderContext`（CLC，`art/runtime/class_loader_context.cc`）**。若热修复在运行期通过反射向 `dexElements` 首位强塞 `patch.dex`，ART 发现运行期结构与 `.oat` 记录不符，会直接**拒用原有 `.odex` 机器码**，退化为重新校验或解释/JIT 执行，拖慢冷启动。

---

## 4.4 类卸载（Class Unloading）与 `LinearAlloc` 原生内存泄漏

已加载的类只有在 **Full GC 且同时满足以下 3 个条件**时才能被卸载：
1. 堆中无该类及其子类的任何存活实例；
2. 该 `java.lang.Class` 对象没有任何强引用；
3. **定义该类的 `ClassLoader` 实例本身已被 GC 回收**。

**插件化 Native OOM 根因**：ART 为每个非 Boot `ClassLoader` 分配独立的堆外原生内存 **`LinearAlloc`**（`art/runtime/class_linker.cc`:5993），存放其加载的所有类的 `ArtMethod`、`ArtField` 与 `vtable`。
- **正例**：插件页面退出时停止所有插件后台线程、清空宿主单例对插件对象/回调的引用，Full GC 顺利回收插件 `ClassLoader` 并整块归还 `LinearAlloc`。
- **反例**：插件残留未关闭后台线程（线程栈或 TCCL 持有插件类）或宿主单例缓存插件 `Callback`，导致插件 `ClassLoader` 永不卸载，反复动态加载后 Java 堆未满却触发 **Native OOM**。

---

## 4.5 面试高频追问

1. **Q：Android 13 上 `PathClassLoader` 和 `DexClassLoader` 还有区别吗？**
   - **答**：运行时行为已无任何区别。Android 8.0 起 `DexClassLoader` 废弃并丢弃了 `optimizedDirectory` 参数，向 `BaseDexClassLoader` 硬编码传 `null`，二者均可加载外部路径的 `.dex`/`.apk`。
2. **Q：ART `ClassLinker` 的 `LinkClass` 做了什么？为什么会有 `kRetired` 状态？**
   - **答**：负责校验父类、构建 `vtable`/IMT、动态计算字段对齐偏移（避免系统升级引发脆弱基类崩溃）并生成 GC 引用位图。因链接前无法预知包含静态字段和嵌入式方法表的最终字节数，ART 先用占位 `Class` 链接，算准尺寸后克隆正式对象，旧占位对象标为 `kRetired` 交由 GC 回收。
3. **Q：插件化反复加载为什么会报 Native OOM？**
   - **答**：每个插件 `ClassLoader` 绑定独立的堆外 `LinearAlloc` 原生内存存放元数据，只有整个 `ClassLoader` 被 GC 回收（类卸载）才归还；若宿主单例或残留线程拽住插件对象/加载器，会导致 `LinearAlloc` 持续泄漏直至 Native OOM。

---

[← 上一篇：03-类加载生命周期与双亲委派模型](03-类加载生命周期与双亲委派模型.md) | [返回总目录](README.md) | [下一篇：05-运行时内存与对象模型 →](05-运行时内存与对象模型.md)
