# 09c. Context 选型规范、检测原理与排查体系

## 1. 六类 Context 选型决策树与规范矩阵

```mermaid
flowchart TD
    Start["调用方需要 Context"] --> Q1{"寿命是否长于单个组件?"}
    Q1 -->|"是 (单例/全局SDK/Toast)"| App["ApplicationContext"]
    Q1 -->|"否 (随界面同步销毁)"| Q2{"是否涉及 UI 主题或窗口令牌?"}
    Q2 -->|"是 (Dialog/WebView/inflate)"| Act["Activity Context"]
    Q2 -->|"是 (脱离 Activity 的悬浮窗)"| Win["WindowContext (需手动 destroy)"]
    Q2 -->|"否 (文件/SP/PM)"| App
```

| 应用场景 | 推荐 Context | 技术依据 |
| --- | --- | --- |
| 静态单例、工具类、全局 SDK 初始化 | `Application` | 生命周期与进程一致，无短生命周期泄漏风险（[02 篇](02-ApplicationContext与Application生命周期.md)） |
| 纯文本 `Toast` | `Application` | Android 11+ 由 SystemUI 代画，无需 `Activity` 令牌（[09b 篇第 7 节](09b-高频与现代Context泄漏全景解剖.md)） |
| `Dialog` / `AlertDialog` / `PopupWindow` | `Activity` | 依赖 `Activity` 窗口令牌或父窗口 `IWindow`（[09 篇 9.3 节](09-Context内存泄漏本质与框架审计机制.md)） |
| `WebView` | `Activity`（或复位版 `MutableContextWrapper`） | 内置弹窗依赖窗口令牌，销毁须遵循五步顺序（[09b 篇第 8 节](09b-高频与现代Context泄漏全景解剖.md)） |
| `LayoutInflater.from(...)` 加载 UI | `Activity` | 依赖 `ContextThemeWrapper` 主题与当前窗口配置（[06 篇](06-Context与资源系统.md)） |
| 悬浮窗（`TYPE_APPLICATION_OVERLAY`） | `WindowContext`（或 `Application`） | 绑定目标 `Display` 拓扑，释放须显式调用 `destroy()`（[06 篇](06-Context与资源系统.md)） |
| `SharedPreferences` / 数据库 / 私有目录 | `Application` | 存储目录归属包与用户；解锁前访问用 `createDeviceProtectedStorageContext`（[07 篇](07-Context与存储.md)） |
| 非 `Activity` 处调用 `startActivity()` | `Application` + `FLAG_ACTIVITY_NEW_TASK` | 无源任务栈归属，须显式声明新建或复用任务栈（[08 篇 8.1 节](08-Context与组件启动IPC.md)） |
| AAOS `Car.createCar(...)` 长连接 | `Application` | 避免页面切换频繁绑定解绑 `CarService`（[09b 篇第 12 节](09b-高频与现代Context泄漏全景解剖.md)） |

---

## 2. LeakCanary 检测原理

```mermaid
flowchart LR
    A["onActivityDestroyed()"] --> B["KeyedWeakReference<br/>+ ReferenceQueue"]
    B --> C["延时 5s 检查是否入队"]
    C -->|"已入队"| Ok["已回收"]
    C -->|"未入队"| D["GcTrigger.runGc()<br/>二次确认"]
    D -->|"仍未入队"| E["dumpHprofData()<br/>+ Shark BFS 最短路径"]
```

1. **`ReferenceQueue` 回收信号**：当对象仅剩弱引用时，GC 回收前会将 `KeyedWeakReference` 放入 `ReferenceQueue`，检查队列是否包含目标 `key` 即可判断是否已回收；
2. **延时 + 手动 GC 降噪**：5 秒延迟加上主动 `Runtime.getRuntime().gc()`，排除尚未触发 GC 带来的误报；
3. **`Shark` 堆分析**：对 HPROF 图执行广度优先搜索（BFS），排除弱/软/虚引用后输出最短强引用 GC Root 链，并结合内置规则库区分应用泄漏与系统已知框架库泄漏。

---

## 3. 开发期低开销审计：`StrictMode` VM 策略

在 Debug 版 `Application.onCreate()` 开启 `StrictMode.VmPolicy`，可由框架自动捕获四类违规（`core/java/android/os/StrictMode.java`:924、`2436`、`2485`）：

| `StrictMode.VmPolicy.Builder` 方法 | 底层触发点与检测范围 |
| --- | --- |
| `detectActivityLeaks()` | 监控同类型 `Activity` 存活实例计数异常增长 |
| `detectLeakedRegistrationObjects()` | 联动 `LoadedApk.removeContextRegistrations()`，捕获 `IntentReceiverLeaked` / `ServiceConnectionLeaked` |
| `detectLeakedClosableObjects()` | 审计未显式调用 `close()` 的 `Cursor`、`Closeable` 与数据库句柄 |
| `detectIncorrectContextUse()` | 联动 `ContextImpl.getSystemService()`，对非 UI 上下文获取 `WINDOW_SERVICE` 输出违规报告 |

---

## 4. 离线 HPROF / MAT 定位流程

### 1. 复现并确认对象计数递增
反复打开并退出目标 `Activity` 5 次后，观察 `Objects` 计数（若退出后 `Activities` 未回落即确认泄漏）：

```bash
adb shell dumpsys meminfo <package_name> | grep -A 15 "Objects"
```

### 2. 导出并转换堆快照

```bash
adb shell am dumpheap <package_name> /data/local/tmp/leak.hprof
adb pull /data/local/tmp/leak.hprof .
hprof-conv leak.hprof leak_mat.hprof   # Eclipse MAT 需转换，AS Profiler 可直开
```

### 3. 定位最短 GC Root 链与常见引用符号
在 Profiler 或 MAT 中过滤目标 `Activity`，按 **Retained Size** 排序后执行 **`Merge Shortest Paths to GC Roots` → `exclude all phantom/weak/soft etc. references`**：

| 引用链标识 | 对应成因 |
| --- | --- |
| `this$0` | 非静态内部类（`Handler` / `Runnable` / `Stub`）持有的外层类引用 |
| `val$...` / `f$0` / `$this$...` | 匿名类、Lambda 或 Kotlin 协程 `Continuation` 捕获的外部接收者 |
| `mOuterContext` | `ContextImpl` 指向外层 `Activity` 的反向强引用 |
| `mContext` / `mParent` | `View` 或 `ViewBinding` 指向宿主 `Activity` 的强引用 |
| `ThreadLocal$ThreadLocalMap` | `AnimationHandler.sAnimatorHandler` 或业务自定义 `ThreadLocal` |
| `JNI Global` / `BinderProxy` | Native 层（如 `WebView`）或跨进程 Binder 驱动维持的强引用 |

---

## 5. 线上监控与车机老化压测方案

1. **线上低卡顿采集（KOOM 架构思路）**：后台轮询 Java Heap 占比（如 >80%）或实例阈值，触发后通过 Linux `fork()` 创建子进程利用写时复制（COW）隔离内存页，在子进程安全执行 `dumpHprofData()` 避免阻塞主进程导致 ANR。
2. **车机 AAOS 72 小时老化压测**：定时采样 `adb shell dumpsys meminfo <pkg> | grep -E "TOTAL PSS:|Activities:|Views:|AppContexts:"` 绘制趋势曲线，发现阶梯上升时对比第 1 小时与第 24 小时 HPROF 快照定位慢泄漏源。

---

## 6. Code Review 防泄漏检查清单

1. 单例与全局工具类是否强制调用 `context.getApplicationContext()`？
2. `ViewModel` 与静态容器中是否完全避免持有 `Activity`、`View`、`ViewBinding`、`Adapter` 或 `Dialog`？
3. `Fragment` 的 `ViewBinding` 与 `Adapter` 是否在 `onDestroyView()` 中显式置 `null`？
4. 非静态 `Handler` 是否改为 `static` + `WeakReference` 并在 `onDestroy()` 清空消息队列？
5. Kotlin 协程与热流收集是否绑定 `viewLifecycleOwner.lifecycleScope` + `repeatOnLifecycle`？
6. `INFINITE` 属性动画是否在 `onDestroy()` / `onDetachedFromWindow()` 调用 `cancel()`？
7. 跨进程 AIDL `Stub`、`ContentObserver` 与车机 `CarPropertyManager` 回调是否采用“静态类 + `WeakReference` + 显式反注册”？
8. `BroadcastReceiver`、`ServiceConnection` 与 `WindowContext` 是否在宿主销毁时对称反注册或调用 `destroy()`？
9. `Dialog` 是否优先使用 `DialogFragment` 托管，或确保在 `onDestroy()` 前 `dismiss()`？
10. `WebView` 是否先从父容器移除再 `destroy()`，复用池 `MutableContextWrapper` 归还时是否重置回 `ApplicationContext`？

---

[← 上一篇：09b 高频与现代 Context 泄漏全景解剖](09b-高频与现代Context泄漏全景解剖.md) | [返回总目录](README.md) | [下一篇：10 高频工程问题与面试专题 →](10-面试题与实战场景全集.md)
