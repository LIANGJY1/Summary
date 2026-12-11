# 03. Android 类加载器家族：Boot、Path、Dex 与 InMemoryDexClassLoader

> 本篇从 Android 特有的类加载器继承树出发，拆解 `BaseDexClassLoader` 与 `DexPathList` 的内部构造，阐明 `PathClassLoader` 与 `DexClassLoader` 在 Android 8.0+ 趋同的源码真相，并梳理 App 启动时 `LoadedApk` 装配应用类加载器链的完整过程。

---

## 3.1 是什么：Android 为什么不用 `URLClassLoader`，而要自建 `BaseDexClassLoader` 体系

在标准 JVM 中，应用层普遍使用 `URLClassLoader` 从 `.jar` 或 `.class` 目录加载字节码；而 Android 运行在 ART/Dalvik 虚拟机上，执行的是将多类合并、常量池去重后的 **`.dex` 字节码**（打包在 `.apk` 或 `.jar` 内），同时还需要统一管理原生动态库（`.so`）的搜索路径。因此 Android 在 `dalvik.system` 包下构建了一套独立的 `BaseDexClassLoader` 家族：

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

| 类加载器 | 父类 | 核心用途 | 源码锚点 |
| --- | --- | --- | --- |
| `BootClassLoader` | `ClassLoader` | 进程全局单例，加载系统 Boot Classpath（`framework.jar` 等） | `libcore/ojluni/src/main/java/java/lang/ClassLoader.java`:1352 |
| `PathClassLoader` | `BaseDexClassLoader` | Android 系统用于加载**已安装 APK** 的默认应用类加载器 | `libcore/dalvik/src/main/java/dalvik/system/PathClassLoader.java`:33 |
| `DexClassLoader` | `BaseDexClassLoader` | 支持从外部路径（`.dex`/`.apk`/`.jar`）动态加载代码，常用于插件化 | `libcore/dalvik/src/main/java/dalvik/system/DexClassLoader.java`:35 |
| `InMemoryDexClassLoader` | `BaseDexClassLoader` | Android 8.0+ 引入，直接从内存 `ByteBuffer[]` 加载 DEX，无需落盘 | `libcore/dalvik/src/main/java/dalvik/system/InMemoryDexClassLoader.java`:32 |
| `DelegateLastClassLoader` | `PathClassLoader` | Android 8.1+ 引入，先 Boot、再自身、最后 Parent 的隔离加载器 | `libcore/dalvik/src/main/java/dalvik/system/DelegateLastClassLoader.java`:45 |

---

## 3.2 核心引擎：`BaseDexClassLoader` 与 `DexPathList`

`PathClassLoader`、`DexClassLoader` 和 `InMemoryDexClassLoader` 本身几乎没有业务逻辑，所有的类查找、DEX 映射与原生库检索全部委托给基类 `BaseDexClassLoader`（`libcore/dalvik/src/main/java/dalvik/system/BaseDexClassLoader.java`:51）持有的核心成员 **`DexPathList pathList`**：

```mermaid
flowchart LR
    BD["BaseDexClassLoader<br/>findClass(name)"] --> S1["1. sharedLibraryLoaders<br/>前置共享库加载器"]
    S1 --> PL["2. pathList.findClass(name)"]
    PL --> E["遍历 Element[] dexElements"]
    E --> DF["Element.findClass()<br/>调用 DexFile.loadClassBinaryName()"]
    PL --> S2["3. sharedLibraryLoadersAfter<br/>后置共享库加载器"]
```

### `BaseDexClassLoader.findClass()` 查找顺序

```java
// libcore/dalvik/src/main/java/dalvik/system/BaseDexClassLoader.java:245-275 (节选)
@Override
protected Class<?> findClass(String name) throws ClassNotFoundException {
    // 1. 优先检查前置共享库（如 <uses-library> 声明的共享库）
    if (sharedLibraryLoaders != null) {
        for (ClassLoader loader : sharedLibraryLoaders) {
            try {
                return loader.loadClass(name);
            } catch (ClassNotFoundException ignored) {}
        }
    }
    // 2. 在自身 pathList 的 dexElements 中按顺序查找
    List<Throwable> suppressedExceptions = new ArrayList<Throwable>();
    Class c = pathList.findClass(name, suppressedExceptions);
    if (c != null) {
        return c;
    }
    // 3. 检查后置共享库
    if (sharedLibraryLoadersAfter != null) {
        for (ClassLoader loader : sharedLibraryLoadersAfter) {
            try {
                return loader.loadClass(name);
            } catch (ClassNotFoundException ignored) {}
        }
    }
    // 4. 全部未命中，抛出携带 suppressedExceptions 的 ClassNotFoundException
    ClassNotFoundException cnfe = new ClassNotFoundException(
            "Didn't find class \"" + name + "\" on path: " + pathList);
    ...
    throw cnfe;
}
```

### `DexPathList` 内部的两张核心数组

在 `DexPathList`（`libcore/dalvik/src/main/java/dalvik/system/DexPathList.java`:65）中，分别管理 Java 类与 Native SO 库：
1. **`Element[] dexElements`**：构造时将传入的 `dexPath`（以 `:` 分隔的多条路径）拆解并打开对应的 `DexFile`，按顺序封装进 `Element` 数组。`DexPathList.findClass()`（`:545-557`）严格按数组下标从 `0` 开始遍历：
   ```java
   public Class<?> findClass(String name, List<Throwable> suppressed) {
       for (Element element : dexElements) {
           Class<?> clazz = element.findClass(name, definingContext, suppressed);
           if (clazz != null) {
               return clazz;
           }
       }
       ...
       return null;
   }
   ```
   **先命中先返回（First-Win）**：正是这一顺序遍历特性，构成了 Android 经典 Dex 插桩热修复的机制基础。
2. **`NativeLibraryElement[] nativeLibraryPathElements`**：对应 `librarySearchPath`（以及系统库目录），供 `System.loadLibrary("foo")` 通过 `findLibrary()` 定位 `.so` 文件。如果加载器只传了 `dexPath` 而漏传 `librarySearchPath`，插件中的 JNI 库将无法被定位。

---

## 3.3 `PathClassLoader` vs `DexClassLoader`：Android 8.0 前后的源码真相

很多旧资料仍称“只能用 `DexClassLoader` 加载外部 APK，因为 `PathClassLoader` 不能指定优化目录”。这一结论在 **Android 8.0（API 26）之后已完全过时**：

1. **Android 8.0 之前**：Dalvik/早期 ART 需要通过 `optimizedDirectory` 指定将 `.dex` 翻译优化为 `.odex` 的输出路径。`PathClassLoader` 默认传 `null`（使用系统固定的 dalvik-cache 目录，普通应用无写入权限，因此只能加载已安装 APK）；`DexClassLoader` 允许传入应用私有目录作为 `optimizedDirectory`，因此能加载外部未安装路径的 DEX。
2. **Android 8.0（API 26）及以后**：`DexClassLoader` 构造方法直接**丢弃**了 `optimizedDirectory` 参数，向父类 `BaseDexClassLoader` 硬编码传入 `null`：

```java
// libcore/dalvik/src/main/java/dalvik/system/DexClassLoader.java:56-59
public DexClassLoader(String dexPath, String optimizedDirectory,
        String librarySearchPath, ClassLoader parent) {
    super(dexPath, null, librarySearchPath, parent);
}
```

而在 `PathClassLoader`（`libcore/dalvik/src/main/java/dalvik/system/PathClassLoader.java`:46-48）中，调用的也是完全相同的 `super(dexPath, null, librarySearchPath, parent)`。

**结论**：在 Android 8.0+ 上，`PathClassLoader` 与 `DexClassLoader` 的**运行时行为完全一致**，二者都可以直接加载未安装的外部 `.apk`/`.jar`/`.dex`（由 ART 后台/按需管理 `oat` 产物并配合 `InMemoryDexClassLoader` 覆盖纯内存场景）。仅保留两个类名是为了向后兼容既有 API。

---

## 3.4 `InMemoryDexClassLoader`：不落盘的内存 DEX 加载

从 Android 8.0 开始提供的 `InMemoryDexClassLoader`（`libcore/dalvik/src/main/java/dalvik/system/InMemoryDexClassLoader.java`:32-69）直接接收 `ByteBuffer` 或 `ByteBuffer[]`：
- **为什么需要它**：在加壳保护（动态解密 DEX）或网络下发轻量脚本场景下，如果将解密后的明文 DEX 写入磁盘再由 `DexClassLoader` 加载，容易被逆向工具从临时目录直接抓取；且在 Android 10+ 分区存储与可执行路径收紧（`W^X` 限制）下，落盘写可执行文件受限。
- **实现要点**：直接将内存中的 `ByteBuffer` 通过 `BaseDexClassLoader(dexBuffers, ...)` 传给底层，在内存中构建 `DexFile` 与 `Element[]`，全程无需生成本地明文文件（Android 10+ 会由 ART 在后台异步编译优化）。

---

## 3.5 App 启动时系统如何装配 `LoadedApk` 的类加载器链

当应用冷启动创建组件时，`LoadedApk.getClassLoader()`（`frameworks/base/core/java/android/app/LoadedApk.java`:1240-1247）会调用 `createOrUpdateClassLoaderLocked()` 完成应用类加载器装配：

1. **构建路径集合**：收集基础 APK 路径（`mAppDir`）、Split APK 路径（Dynamic Feature）、以及 `mLibDir` 原生库目录；
2. **处理共享库依赖**：将清单中 `<uses-library>` 声明的共享库装配为前置 `sharedLibraryLoaders`；
3. **经 `ApplicationLoaders` 创建并缓存**：默认由 `PathClassLoaderFactory` 创建 `PathClassLoader`（若清单配置了 `android:classLoader` 指定了 `DelegateLastClassLoader` 则按配置创建），其 `parent` 指向 `BootClassLoader`；
4. **通知 ART 登记应用档案**：随后 `registerAppInfoToArt()`（`LoadedApk.java`:1252）将代码路径上报给 ART 运行时，用于 JIT/AOT 热点采样（Profile）与启动加速。

---

## 3.6 面试高频追问

1. **Q：在 Android 13 上，`PathClassLoader` 和 `DexClassLoader` 到底还有什么区别？**
   - **答**：在运行时行为上已经**没有任何区别**。自 Android 8.0（API 26）起，`DexClassLoader` 构造函数中的 `optimizedDirectory` 参数已被废弃并硬编码传 `null` 给 `BaseDexClassLoader`（`DexClassLoader.java`:58），两者最终调用完全相同的父类逻辑，都可以加载已安装 APK 或外部路径的 `.dex`/`.apk`。
2. **Q：为什么热修复框架只需要替换或修改 `dexElements` 数组，而不用自己写一个新的 `ClassLoader`？**
   - **答**：因为 `Activity`、`Service` 等系统组件都是由 `LoadedApk` 持有的主 `PathClassLoader` 加载的。如果新建一个孤立的 `ClassLoader` 来加载补丁类，根据 `(类名, 定义类加载器)` 唯一性规则，它和宿主中的旧类属于不同身份，无法互相强转或替换已加载类。通过反射将补丁 DEX 插入宿主 `PathClassLoader.pathList.dexElements` 的第 0 位，可以在不破坏类身份体系的前提下，让首次查找优先命中补丁类。
3. **Q：Android 应用进程中存在哪些类加载器？它们的父子关系是什么？**
   - **答**：最顶层是 `BootClassLoader`（加载系统框架与核心 Java 类，parent 为 `null`）；其下是应用主类加载器 `PathClassLoader`（加载 APK 自身与依赖库代码，parent 指向 `BootClassLoader`）；若应用使用了 `<uses-library>` 共享库或动态加载插件，还会挂载独立的共享库 `PathClassLoader` 或插件 `DexClassLoader`/`DelegateLastClassLoader`。
