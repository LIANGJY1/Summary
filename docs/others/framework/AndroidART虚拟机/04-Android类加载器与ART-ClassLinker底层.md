# 04. Android 类加载器与 ART `ClassLinker` 底层

> 上一篇讲清了类加载五阶段与双亲委派。本篇回答两个问题：**你平时拿到的那些类加载器（`PathClassLoader`、`DexClassLoader`…）各自用在什么具体场景、你的应用的加载器是谁创建的**；以及找到类之后，**ART 的 C++ 层（`ClassLinker`）怎么把一条 dex 记录变成可运行的类**——这也是"跨进程为何缺类""热修复为什么改完变慢""系统升级为什么不会弄崩旧 App""插件化为什么泄漏原生内存"的底层答案。

---

## 4.0 先看全局：两层职责

- **类加载器（Java 层）**：只回答"从哪些 dex 里找、父加载器先找还是自己先找"。它不解析字节码。
- **`ClassLinker`（ART 的 C++ 单例）**：拿到 dex 里的一条类记录后，负责把它加工成可运行的类——建 Class 对象、搬入字段与方法、排内存布局、校验、按需初始化。

```text
new User()
   │ 需要一个 User 的 Class 对象
   ▼
类加载器：按委派规则找到那条 dex 记录
   ▼
ClassLinker：① 查缓存（这个加载器定义过它吗）
             ② 建 Class 对象，把记录里的字段与方法元数据载入
             ③ 排内存布局：建虚方法表、算字段偏移
             ④ 校验 + 按需初始化
```

---

## 4.1 加载器家族：每个类加载器对应一个具体场景

| 类加载器 | 具体使用实例 | 源码锚点 |
| --- | --- | --- |
| `BootClassLoader` | 加载 `java.lang.String`、`android.app.Activity` 等系统核心类，全进程单例 | `libcore/ojluni/src/main/java/java/lang/ClassLoader.java`:1352 |
| `PathClassLoader` | 系统为**你的 App** 自动创建，加载 `/data/app/.../base.apk` 中的业务类 | `libcore/dalvik/src/main/java/dalvik/system/PathClassLoader.java`:33 |
| `DexClassLoader` | 加载下载到应用私有目录的未安装 `plugin_pay.apk` / `patch.dex`（插件化、热修复载体） | `libcore/dalvik/src/main/java/dalvik/system/DexClassLoader.java`:35 |
| `InMemoryDexClassLoader` | 加固壳在内存 `ByteBuffer` 中解密出明文 `classes.dex` 后直接加载，全程不落盘防逆向抓取 | `libcore/dalvik/src/main/java/dalvik/system/InMemoryDexClassLoader.java`:32 |
| `DelegateLastClassLoader` | 支付插件自带 OkHttp 4.12、宿主是 3.12：先 Boot 守底线 → 再插件自身 → 最后宿主 | `libcore/dalvik/src/main/java/dalvik/system/DelegateLastClassLoader.java`:45 |

### 你的 `PathClassLoader` 是谁创建的？

不是你 `new` 的。App 进程 `fork` 出来、AMS 回调 `bindApplication` 时，框架替你装配：

```text
LoadedApk.createOrUpdateClassLoaderLocked()                    LoadedApk.java:945
  → ApplicationLoaders.getDefault().getClassLoader(...)         LoadedApk.java:1083
  → ClassLoaderFactory.createClassLoader(...)                   ClassLoaderFactory.java:92
      → new PathClassLoader(dexPath, librarySearchPath, parent, ...)
  → new DexPathList(...)：把 base.apk、Split APK 拆成条目，并打开其中的 dex
```

之后 `context.getClassLoader()` 拿到的就是它（`LoadedApk.java`:1240），parent 是 `BootClassLoader`。**这就是"本进程能看到哪些 dex"的边界清单**。

**回扣 03 篇车机事故实例**：为什么车机应用商店服务广播 `DownloadTaskBean` 时，外部系统进程一定报 `ClassNotFoundException`？因为外部进程启动时，它的 `LoadedApk` 创建的 `PathClassLoader` 里，`DexPathList` 只打开了**外部进程自己的 `base.apk`**，`dexElements` 里压根没有应用商店的 dex——跨进程后类加载器视角完全隔离。

### dex 是什么时候被读进内存的？

在类加载器创建的那一步，而不是第一次 `loadClass` 时。`DexPathList` 构造时就把 APK 里的 dex 打开并 `mmap()` 进内存（优先复用旁边安装期生成的 `.oat`/`.vdex`）。所以"通过类名获取字节流"在 Android 上没有读文件的动作——**运行时只是在已映射的内存里按类名定位一条记录**。

### `DexPathList` 的两个数组：两个典型实战场景

- **`dexElements`（热修复插桩实例）**：按数组下标从 `0` 顺序遍历、**先命中先返回**。热修复启动时把 `[classes.dex, classes2.dex]` 反射替换为 `[patch.dex, classes.dex, classes2.dex]`，后续首次加载 `OrderActivity` 时就会优先命中 `patch.dex` 里的修复版本，遮住原类。
- **`nativeLibraryPathElements`（插件缺 `.so` 踩坑实例）**：`System.loadLibrary("face")` 沿着这个数组定位 `libface.so`。如果动态加载人脸识别插件时，`new DexClassLoader(pluginApk, null, /* librarySearchPath = */ null, parent)` 漏传了插件解压出来的 `.so` 目录，插件代码一调 `System.loadLibrary("face")` 就会直接抛出 `UnsatisfiedLinkError: couldn't find "libface.so"`。

### `PathClassLoader` vs `DexClassLoader`：8.0 之后没有区别

历史差异：`DexClassLoader` 曾支持传入 `optimizedDirectory` 输出优化产物，因此能加载外部 dex。**Android 8.0 起**该参数被原样丢弃（构造函数硬编码传 `null`，`DexClassLoader.java`:56-58），两者运行时行为完全一致——保留两个类名只是 API 兼容。新代码插件场景直接用 `DexClassLoader`（语义清晰）或 `PathClassLoader` 均可。

---

## 4.2 `ClassLinker`：把一条 dex 记录加工成可运行的类

找到记录后，`ClassLinker` 分四步装配（`art/runtime/class_linker.cc`）。每一步都对应一个你能亲眼观察到的现象。

![PathClassLoader 与 ART ClassLinker 构建 vtable 和动态字段偏移原理图](images/03-classlinker-vtable.png)

### ① 查缓存：同一个加载器里类只定义一次

先查该加载器的类缓存表 `ClassTable`（按"类名+加载器"索引）——已定义过就直接返回。这就是 03 篇身份铁律的实现层：**重复加载被缓存在加载器维度挡住**。

**具体实例（热修复时机不对为何无效）**：如果应用在首页 `MainActivity` 已经打开之后，才在后台下载补丁并插桩进 `dexElements[0]`，用户再次打开 `MainActivity` 时**依然跑旧代码**——因为 `(MainActivity, PathClassLoader)` 早已被记进 `ClassTable`，`ClassLinker` 第一步命中缓存直接返回，根本不会再扫描 `dexElements`。这就是热修复必须抢在 `Application.attachBaseContext()` 完成或引导冷重启的原因。

### ② 建 Class 对象、载入元数据：反射的"数据库"在这里建成

在堆上分配 `mirror::Class` 对象，记录它来自哪个 dex 的哪条记录；然后把 dex 里的字段表、方法表逐项搬进 `ArtField[]`、`ArtMethod[]` 数组。

**具体实例**：
- **Retrofit 解析注解**：首次调用 `api.fetchUser()` 时，`Method.getAnnotations()` 读取 `@GET("/user")` 的元数据就存在这一步构建的 `ArtMethod` 与 dex 关联记录里；
- **Gson 字段映射**：`User.class.getDeclaredFields()` 遍历的就是这里的 `ArtField[]`。

### ③ 排内存布局：虚方法表与字段偏移

dex 里只写了"继承自 `Activity`、有字段 `count`"，**没写内存布局**——偏移和虚方法表在加载时才算：

- **虚方法表（`vtable`）实例**：`ActivityThread` 手里拿的是父类引用 `Activity act = new MainActivity();`，执行 `act.onCreate(b)` 时，父类 `Activity` 的 `vtable[5]` 指向 `Activity.onCreate`，子类 `MainActivity` 复制该表后把第 5 号格换成了 `MainActivity.onCreate`。运行期机器码按固定下标 `vtable[5]` $O(1)$ 跳转——这就是 Java 多态的底层实现。
- **动态算字段偏移实例（解决"脆弱基类问题"）**：假设你在 Android 12 上编译了 `MainActivity extends Activity`（当时系统 `Activity` 占 256B）。如果编译期像 C++ 那样把你的 `int count` 写死在 `+256`，等手机升级 Android 13、Google 给 `Activity` 加了新字段变成 272B 时，老 APK 往 `+256` 写 `count` 就会把系统父类内存写穿崩溃。ART 每次加载时按**当前系统的真实父类大小**现场排布（把 `count` 排到 `+272` 并按对齐压缩空洞）——这就是"多年前编译的 APK 装在新系统上不崩"的原因。
- **GC 引用位图实例**：一个 `User(int age, long id, String name)` 对象，位图标出只有 `name` 偏移处是引用指针，GC 扫描时直接跳过 `age` 和 `id`。

### ④ 校验与按需初始化

`VerifyClass` 做字节码审查（`.vdex` 有缓存就跳过）；`EnsureInitialized` 只在主动引用到来时执行 `<clinit>()`（03 篇 §3.1 ⑤）。

> **源码锚点**：`FindClass` `:2923`；标准加载器 C++ 快路径 `FindClassInBaseDexClassLoader` `:2739`；`DefineClass` `:3164`；`LoadClass` `:3591`；`LinkClass` `:5946`；`EnsureInitialized` `:5815`。

---

## 4.3 三类产物：冷启动为什么越来越快

| 产物 | 内容 | 效果 |
| --- | --- | --- |
| `boot.art` / `boot.oat` | 系统核心类的堆快照 + 机器码 | 开机 mmap 一次，全机进程共享 |
| `.vdex` | 原始 dex + 预校验结果 | 跳过字节码验证 |
| `.odex` (`.oat`) | AOT 机器码 + 类查找表 | 热点方法直接跑机器码、类定位 O(1) |

**真实性能案例：热修复上线后，崩溃归零但冷启动变慢 200ms**
`dex2oat` 在夜间编译 `.odex` 时，会在文件头盖戳记录编译期的类加载器结构与 dex 校验和——**`ClassLoaderContext`（CLC）**。某次线上用 Dex 插桩热修复往 `dexElements[0]` 塞进 `patch.dex` 后，运行时结构与 `.odex` 记录的 CLC 对不上，ART 为防止旧机器码内联到错误类版本，直接**拒用原有 `.odex` 机器码**，退回解释/JIT——线上崩溃修复了，冷启动 P90 却从 480ms 涨到 700ms+。这是所有 Dex 插桩热修方案都绕不开的代价（成熟方案如 Tinker 因此选择合成全量新 dex 交给系统重新编译）。

---

## 4.4 类卸载与插件化原生内存泄漏

类被卸载要**同时**满足三个条件（Full GC 时检查）：堆里没有该类及其子类的实例；Class 对象没有强引用；**定义它的类加载器已被回收**。

注意第三个条件引出一个关键事实：ART 为每个**非 Boot** 加载器单独划一块堆外原生内存（`LinearAlloc`），存放它加载的所有类的方法/字段元数据。这块内存**不受 Java 堆管理，只有整个加载器被回收才归还**。

**具体事故实例（活动插件反复开关引发 Native OOM）**：
某 App 动态下载“促销活动插件 APK”，插件打开时起了一个 `Executors.newSingleThreadExecutor()` 轮询倒计时，或者向宿主的全局 `EventBus` / 单例 `UserManager` 注册了一个插件 `OnLoginListener`——页面关闭时**忘了 `shutdown()` 线程池或反注册监听**。
- **现象**：用户进出活动页十几次后，Android Studio Profiler 看 Java 堆才用了 80MB（远未到上限），进程却突发 Native OOM 或被系统 LMKD 直接杀掉。
- **根因**：残留线程或宿主单例死死拽住插件对象 → 插件 `Class` → 插件 `DexClassLoader`，类卸载三条件永不满足，每次加载划走的 `LinearAlloc` 原生内存只增不减。
- **解法**：插件退出时严格停止内部线程、反注册全局回调、清空宿主侧对插件实例的缓存，确保 Full GC 能回收插件 `ClassLoader`。

---

## 4.5 面试高频追问

1. **`PathClassLoader` 和 `DexClassLoader` 的区别？**——8.0 起运行时行为完全一致：`DexClassLoader` 的 `optimizedDirectory` 参数被丢弃（硬编码传 `null`）。旧差异（能否加载外部 dex）已消失。
2. **为什么热修复必须抢在 `attachBaseContext` 插桩，不能等页面打开后再插？**——同一个加载器里类一旦加载就记入 `ClassTable` 缓存，后续直接命中缓存返回旧 `Class`，不再遍历 `dexElements`。
3. **插件化为什么 Java 堆没满却报 Native OOM？**——每个插件加载器绑一块堆外 `LinearAlloc` 存类元数据；若被宿主单例或未停线程拽住导致加载器无法回收，`LinearAlloc` 永不归还，反复加载只增不减。
4. **dex 是 `loadClass` 时才读的吗？**——不是，创建加载器时就 `mmap` 了，并优先复用 `.oat`/`.vdex`；`loadClass` 只是内存内定位。
5. **类元数据放在哪里？为什么？**——堆外 `LinearAlloc`（方法/字段数组）与 `mirror::Class` 内部（vtable）；因为编译码会缓存这些入口地址，类元数据必须地址稳定，不能被 GC 搬动。

---

[← 上一篇：03-类加载生命周期与双亲委派模型](03-类加载生命周期与双亲委派模型.md) | [返回总目录](README.md) | [下一篇：05-运行时内存与对象模型 →](05-运行时内存与对象模型.md)
