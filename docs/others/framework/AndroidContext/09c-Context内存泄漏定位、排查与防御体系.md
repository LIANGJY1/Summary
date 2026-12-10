# 09c. Context 选型规范、检测原理与排查体系

## 1. 六类 Context 选型决策树与规范矩阵

```mermaid
flowchart TD
    Start["调用方需要 Context 参数"] --> Q1{"引用方生命周期是否可能长于<br/>单个 Activity / Service?"}
    Q1 -->|"是 (单例 / 全局 SDK / 后台任务 / Toast)"| App["使用 ApplicationContext<br/>(context.getApplicationContext())"]
    Q1 -->|"否 (随组件同步销毁)"| Q2{"是否涉及 UI 主题、inflate<br/>或窗口令牌 (Dialog / PopupWindow / WebView)?"}
    Q2 -->|"是"| Q3{"目标窗口宿主类型?"}
    Q3 -->|"常规 Activity 页面"| Act["使用 Activity Context<br/>(禁止缓存至长生命周期对象)"]
    Q3 -->|"多屏或脱离 Activity 的系统悬浮窗"| Win["使用 createDisplayContext + createWindowContext<br/>(释放时显式调用 release / destroy)"]
    Q2 -->|"否 (存储 / SP / PackageManager)"| App
```

| 应用场景 | 推荐 Context | 技术依据 |
| --- | --- | --- |
| 静态单例、工具类、全局 SDK 初始化 | `Application` | 生命周期与进程一致，无短生命周期泄漏风险（[02 篇](02-ApplicationContext与Application生命周期.md)） |
| 纯文本 `Toast` | `Application` | Android 11+ 由 SystemUI 代画，无需 `Activity` 令牌（[09b 篇第 7 节](09b-高频与现代Context泄漏全景解剖.md)） |
| `Dialog` / `AlertDialog` / `PopupWindow` | `Activity` | 依赖 `Activity` 窗口令牌（`mAppToken`）或父窗口 `IWindow`（[09 篇第 3 节](09-Context内存泄漏本质与框架审计机制.md)） |
| `WebView` | `Activity`（或复位版 `MutableContextWrapper`） | 内置文件选择与全屏弹窗依赖窗口令牌，销毁须遵循五步顺序（[09b 篇第 8 节](09b-高频与现代Context泄漏全景解剖.md)） |
| `LayoutInflater.from(...)` 加载 UI | `Activity` | 依赖 `ContextThemeWrapper` 主题与当前窗口配置（[06 篇](06-Context与资源系统.md)） |
| 悬浮窗（`TYPE_APPLICATION_OVERLAY`） | `WindowContext`（或 `Application`） | 绑定目标 `Display` 配置拓扑，释放须显式调用 `destroy()`（[06 篇](06-Context与资源系统.md)） |
| `SharedPreferences` / 数据库 / 私有目录 | `Application` | 存储目录归属包与用户；解锁前访问需改用 `createDeviceProtectedStorageContext`（[07 篇](07-Context与存储.md)） |
| 非 `Activity` 处调用 `startActivity()` | `Application` + `FLAG_ACTIVITY_NEW_TASK` | 无源任务栈归属，须显式声明新建或复用任务栈（[08 篇 2.1 节](08-Context与组件启动IPC.md)） |
| AAOS `Car.createCar(...)` 长连接 | `Application` | 避免页面切换频繁绑定解绑 `CarService` 触发连接泄漏（[09b 篇第 12 节](09b-高频与现代Context泄漏全景解剖.md)） |

---

## 2. LeakCanary 检测原理

LeakCanary 的核心工作流由 **`ActivityLifecycleCallbacks` 监听 + `WeakReference` / `ReferenceQueue` 可达性探测 + 主动 GC 二次确认 + `Shark` 堆图分析** 构成：

```mermaid
flowchart LR
    A["1. ActivityLifecycleCallbacks<br/>监听 onActivityDestroyed()"] --> B["2. ObjectWatcher 封装为<br/>KeyedWeakReference(key, refQueue)"]
    B --> C["3. 后台线程延时 5s 检查:<br/>key 是否已进入 refQueue?"]
    C -->|"已入队 (已被 GC 回收)"| Ok["确认已回收，移出监控"]
    C -->|"未入队"| D["4. 调用 GcTrigger.runGc()<br/>二次验证是否仍未入队"]
    D -->|"仍存活 → 判定 Retained Object"| E["5. Debug.dumpHprofData() 导出堆快照<br/>Shark BFS 搜索最短非弱引用 GC Root 路径"]
```

1. **`ReferenceQueue` 回收信号**：当对象仅剩弱引用时，GC 回收前会将对应的 `KeyedWeakReference` 放入关联的 `ReferenceQueue`。检测该队列是否包含对应 `key` 即可确定对象是否已完成回收；
2. **延时 + 手动 GC 降噪**：5 秒延迟规避正常延迟 GC，二次 `Runtime.getRuntime().gc()` 排除尚未触发垃圾回收带来的误报；
3. **`Shark` 最短路径搜索**：解析 HPROF 对象引用图，以广度优先搜索（BFS）排除弱/软/虚引用后输出最短强引用路径，并依据内置特征规则区分应用层泄漏与 AOSP/厂商已知框架库泄漏。

---

## 3. 开发期低开销审计：`StrictMode` VM 策略

在 Debug 构建的 `Application.onCreate()` 中配置 `StrictMode.VmPolicy`，可在运行时直接捕获四类 Context 违规（`core/java/android/os/StrictMode.java`:924、`:2436`、`:2485`）：

| `StrictMode.VmPolicy.Builder` 方法 | 底层触发点与检测范围 |
| --- | --- |
| `detectActivityLeaks()` | 监控同类型 `Activity` 存活实例计数异常增长 |
| `detectLeakedRegistrationObjects()` | 联动 `LoadedApk.removeContextRegistrations()`（[08 篇 6.2 节](08-Context与组件启动IPC.md)），触发 `onIntentReceiverLeaked` / `onServiceConnectionLeaked` 回调 |
| `detectLeakedClosableObjects()` | 审计未显式调用 `close()` 的 `Cursor`、`Closeable` 与数据库句柄 |
| `detectIncorrectContextUse()` | 联动 `ContextImpl.getSystemService()`（[05 篇第 2 节](05-Context与系统服务SystemServiceRegistry.md)），对非 UI 上下文获取 `WINDOW_SERVICE` / `LayoutInflater` 输出诊断异常 |

---

## 4. 离线 HPROF / MAT 定位流程

### 步骤 1：验证存活组件计数单调递增
反复打开并退出目标 `Activity` 5 次后，执行：

```bash
adb shell dumpsys meminfo <package_name> | grep -A 15 "Objects"
```

核对 `Objects` 段中的 `Views`、`ViewRootImpl`、`AppContexts`、`Activities`。若退出后 `Activities` 计数未回落，即可确认存在 `Activity` 泄漏。

### 步骤 2：导出与转换堆快照

```bash
adb shell am dumpheap <package_name> /data/local/tmp/leak.hprof
adb pull /data/local/tmp/leak.hprof .
# Eclipse MAT 需经 Android SDK 工具转换 HPROF 格式（Android Studio Profiler 可直接打开）：
hprof-conv leak.hprof leak_mat.hprof
```

### 步骤 3：定位最短 GC Root 强引用链
在 Android Studio Memory Profiler 或 Eclipse MAT 中：
1. 过滤目标 `Activity` / `Fragment` 类名，按 **Retained Size**（保留内存大小）排序；
2. 选中已销毁实例，执行 **`Merge Shortest Paths to GC Roots` → `exclude all phantom/weak/soft etc. references`**；
3. 沿路径定位首个业务层持有字段。

### 步骤 4：常见 HPROF 引用链符号释义

| 引用链标识 | 对应语言与框架成因 |
| --- | --- |
| `this$0` | Java 非静态内部类（`Handler` / `Runnable` / 回调 / `Stub`）持有的外层类合成引用 |
| `val$...` / `f$0` / `$this$...` | 匿名类、Lambda 或 Kotlin 协程 `Continuation` 捕获的外部局部变量或接收者 |
| `mOuterContext` | `ContextImpl` 指向外层 `Activity` 的反向强引用 |
| `mContext` / `mParent` | `View` 或 `ViewBinding` 指向宿主 `Activity` 的强引用 |
| `ThreadLocal$ThreadLocalMap` | `AnimationHandler.sAnimatorHandler` 或业务自定义 `ThreadLocal` 未移除项 |
| `JNI Global` / `BinderProxy` | Native 层（如 `WebView`）或跨进程 Binder 驱动维持的强引用 |

---

## 5. 线上监控与车机老化压测方案

1. **线上低卡顿堆快照采集（KOOM 架构思路）**：直接在生产进程主线程执行 `Debug.dumpHprofData()` 会暂停应用线程数秒并引发 ANR。线上方案通过后台轮询 Java Heap 占比（如超过 80%）或 `Activity` 实例阈值，触发 Linux `fork()` 创建子进程——利用操作系统写时复制（Copy-On-Write）隔离内存页，在子进程中异步 dump 并裁剪大数组后上报，主进程零停顿继续运行。
2. **车机 AAOS 72 小时老化压测采样**：针对车机休眠唤醒长周期运行特性，测试脚本定时采集关键计数器生成趋势曲线：
   ```bash
   adb shell dumpsys meminfo <car_app_pkg> | grep -E "TOTAL PSS:|Activities:|Views:|AppContexts:"
   ```
   当 `Activities` 与 `TOTAL PSS` 呈持续阶梯上升时，分别在第 1 小时与第 24 小时抓取 HPROF 并通过 MAT **Compare Basket** 对比增量对象，快速定位慢泄漏源。

---

## 6. Code Review 防泄漏检查清单

1. 单例、静态工具类与全局管理器是否强制调用 `context.getApplicationContext()`？
2. `ViewModel` 与静态容器中是否完全避免持有 `Activity`、`View`、`ViewBinding`、`Adapter` 或 `Dialog`？
3. `Fragment` 的 `ViewBinding`、`Adapter` 与 `TabLayoutMediator` 是否在 `onDestroyView()` 中显式解绑并置 `null`？
4. 非静态 `Handler` / `Runnable` 是否改造为 `static` + `WeakReference`，并在 `onDestroy()` 中调用 `removeCallbacksAndMessages(null)`？
5. Kotlin 协程与热流收集是否绑定 `viewLifecycleOwner.lifecycleScope` + `repeatOnLifecycle`？
6. `ValueAnimator` / `ObjectAnimator` 无限循环动画是否在 `onDestroy()` / `onDetachedFromWindow()` 中调用 `cancel()`？
7. 跨进程 AIDL `Stub`、`ContentObserver` 与车机 `CarPropertyManager` 监听是否采用“静态类 + `WeakReference` + 显式反注册”？
8. `BroadcastReceiver`、`ServiceConnection` 与 `WindowContext` 是否在宿主销毁时对称反注册或调用 `destroy()`？
9. `Dialog` 是否优先使用 `DialogFragment` 托管，或在宿主 `onDestroy()` 前确保 `dismiss()`？
10. `WebView` 是否先从父容器移除再调用 `destroy()`，复用池中的 `MutableContextWrapper` 归还时是否重置回 `ApplicationContext`？

---

[← 上一篇：09b 高频与现代 Context 泄漏场景剖析](09b-高频与现代Context泄漏全景解剖.md) | [返回总目录](README.md) | [下一篇：10 高频工程问题与面试专题 →](10-面试题与实战场景全集.md)
