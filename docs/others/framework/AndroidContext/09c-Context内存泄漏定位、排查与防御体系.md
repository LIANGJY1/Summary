# 09c. Context 内存泄漏定位、排查与防御体系

> 本篇是「Context 内存泄漏深度三部曲」的收官篇，打通从**开发期预防（选型矩阵 + StrictMode）→ 测试期自动化捕获（LeakCanary 原理）→ 离线 HPROF/MAT 实战定位 → 线上与车机老化监控**的完整闭环。

---

## 1. 六类 Context 终极选型矩阵与 10 秒决策树

选对 Context，就能从源头消灭 80% 的泄漏与 `BadTokenException`：

```mermaid
flowchart TD
    Start["某个类或方法需要传入 Context"] --> Q1{"它的生命周期是否可能<br/>超过单个 Activity / Service?"}
    Q1 -->|"是 (单例 / 全局SDK / 后台线程 / Toast)"| App["用 ApplicationContext<br/>(context.getApplicationContext())"]
    Q1 -->|"否 (随界面或组件销毁)"| Q2{"是否涉及 UI 主题、inflate<br/>或需要窗口令牌 (Dialog/Popup/WebView)?"}
    Q2 -->|"是"| Q3{"属于哪个窗口宿主?"}
    Q3 -->|"常规页面内"| Act["用 Activity Context<br/>(严禁被长生命周期对象缓存)"]
    Q3 -->|"多屏或脱离 Activity 的悬浮窗"| Win["用 createDisplayContext + createWindowContext<br/>(销毁时务必调 destroy/release)"]
    Q2 -->|"否 (纯读取文件/SP/PM)"| App
```

| 常见场景 | 唯一推荐 Context | 底层原因与依据 |
| --- | --- | --- |
| 静态单例、工具类、第三方 SDK 初始化 | **`Application`** | 与进程同寿，绝不拖死短命 `Activity`（02 篇） |
| 纯文本 `Toast` | **`Application`** | A11+ 由 SystemUI 代画，无需 `Activity` 令牌（09b 篇 7 节） |
| `Dialog` / `AlertDialog` / `PopupWindow` | **`Activity`** | 必须依赖 `Activity` 的 `mAppToken` 或父窗口 `IWindow`（09 篇 3 节） |
| `WebView` | **`Activity`**（或复位版 `MutableContextWrapper`） | 内置文件选择/全屏等子弹窗需窗口令牌，销毁须走五步清理（09b 篇 8 节） |
| `LayoutInflater.from(...)` 渲染界面 | **`Activity`** | 需要当前页面主题（`ContextThemeWrapper`）与正确屏幕尺寸配置（06 篇） |
| 悬浮窗（`TYPE_APPLICATION_OVERLAY`） | **`WindowContext`**（或 `Application`） | 绑紧目标 Display 拓扑，释放时需调 `destroy()`（06、09 篇） |
| `SharedPreferences` / 数据库 / 私有文件 | **`Application`** | 目录与进程/用户绑定，若需加密前访问改用 `createDeviceProtectedStorageContext`（07 篇） |
| 非 `Activity` 处 `startActivity()` | **`Application` + `FLAG_ACTIVITY_NEW_TASK`** | 无源任务栈令牌，必须由 `ContextImpl` 检查 `NEW_TASK`（08 篇 2.1 节） |
| 车机 `Car.createCar(...)` 长连接 | **`Application`**（或全局管理层） | 避免页面频繁切换重复绑定 `CarService` 引发 `ServiceConnectionLeaked`（09b 篇 12 节） |

---

## 2. LeakCanary 底层原理：如何自动捕获“本该死却没死”的对象？

**LeakCanary 并不依赖魔法，它的核心原理是：`ActivityLifecycleCallbacks` 监听销毁 + `WeakReference` 配合 `ReferenceQueue` 探测 GC 结果 + 触发强制 GC 二次确认 + `Shark` 离线图搜索最短强引用链。**

```mermaid
flowchart LR
    A["1. Application.ActivityLifecycleCallbacks<br/>监听 onActivityDestroyed()"] --> B["2. ObjectWatcher 包装成<br/>KeyedWeakReference(key, refQueue)"]
    B --> C["3. 后台线程延时 5 秒检查:<br/>key 是否进入 refQueue?"]
    C -->|"已入队 (已被 GC 回收)"| Ok["正常无泄漏，移除观察"]
    C -->|"未入队"| D["4. 手动调用 GcTrigger.runGc()<br/>再等一次确认是否仍未入队"]
    D -->|"仍未回收 → 确认保留对象"| E["5. Debug.dumpHprofData() 导出堆快照<br/>Shark 引擎 BFS 排除弱/软引用 → 输出最短 GC Root 链"]
```

三个关键细节决定了它的准确性：
1. **为什么要结合 `ReferenceQueue`？** 当系统 GC 准备回收一个只有弱引用的 `Activity` 时，会在回收前把对应的 `KeyedWeakReference` 放进关联的 `ReferenceQueue` 中。只要检查队列里有没有出现这个 `key`，就能 100% 确定对象有没有被真正回收；
2. **为什么要延时 5 秒 + 手动 `runGc()`？** 刚走完 `onDestroy()` 时可能还没触发 GC，先等 5 秒给正常回收留窗口；如果还没收掉，主动执行一次 `Runtime.getRuntime().gc()` 排除“只是还没来得及 GC”的假阳性；
3. **Shark 解析器如何区分“业务泄漏”与“系统库已知 Bug”？** Shark 使用广度优先搜索（BFS）找从 GC Root 到泄漏 `Activity` 的最短强引用路径，并内置了一张 Android 厂商/AOSP 历史库已知泄漏签名表（例如旧版 `InputMethodManager`），把锅准确分给应用业务还是系统库。

---

## 3. 零成本开发期防线：`StrictMode` VM 泄漏审计

不用引入任何第三方库，在调试版 `Application.onCreate()` 开启 `StrictMode.VmPolicy`，即可让 Android 框架亲自帮你抓 4 类 Context 泄漏（`core/java/android/os/StrictMode.java`:924、2436、2485）：

| StrictMode API | 底层监控位置与捕获的泄漏类型 |
| --- | --- |
| **`detectActivityLeaks()`** | 监控内存中同时存在的同款 `Activity` 实例数量异常（如旋转后旧实例长期不降），直接打日志/崩溃 |
| **`detectLeakedRegistrationObjects()`** | 联动 `LoadedApk.removeContextRegistrations()`（`08` 篇 6.2 节），在捕获到 `IntentReceiverLeaked` / `ServiceConnectionLeaked` 时立刻按 `StrictMode` 惩罚策略上报 |
| **`detectLeakedClosableObjects()`** | 监控未正常 `close()` 的 `Cursor`、`FileInputStream`、SQLite 对象，防止隐式连带句柄泄漏 |
| **`detectIncorrectContextUse()`** | 联动 `ContextImpl.getSystemService`（`05` 篇第 2 节），只要用非 UI 上下文获取 `WINDOW_SERVICE` 或 `LayoutInflater`，立刻抓现行并报 `IllegalAccessException` |

---

## 4. 线下 HPROF / MAT 实战定位 SOP（四步抓凶手）

当怀疑某个复杂页面存在内存泄漏、或者不方便集成 LeakCanary 时，按以下标准四步用系统工具拿铁证：

### 第 1 步：快速复现确认数量只增不减
反复打开并关闭疑似泄漏的 `TargetActivity` 5 次，然后触发一次 GC 并用 `adb` 观察存活对象数：

```bash
adb shell dumpsys meminfo <package_name> | grep -A 15 "Objects"
```

重点盯紧 **`Views:`、`ViewRootImpl:`、`AppContexts:`、`Activities:`** 四项数字——如果页面明明全关光了，`Activities:` 却还稳稳停在 `5` 或 `6`，100% 实锤存在 `Activity` 泄漏！

### 第 2 步：导出堆转储快照（HPROF）

```bash
adb shell am dumpheap <package_name> /data/local/tmp/leak.hprof
adb pull /data/local/tmp/leak.hprof .
# 若使用 Eclipse MAT 而非 Android Studio Profiler，需先转换格式：
hprof-conv leak.hprof leak_mat.hprof
```

### 第 3 步：三步锁定最短 GC Root 链
在 **Android Studio Memory Profiler** 或 **Eclipse MAT** 中打开快照：
1. 在类搜索框过滤你的 `TargetActivity` 类名，确认实例数 > 0（按 `Retained Size` 保留大小排序，一眼看到它拖死了多少 MB）；
2. 右键该已销毁的实例 → 选择 **`Merge Shortest Paths to GC Roots` → `exclude all phantom/weak/soft etc. references`**（必须排除弱/软/虚引用，只看强引用链！）；
3. 沿着展开的引用树从下往上（或从上往下）找第一个跳出框架的业务字段名。

### 第 4 步：秒懂引用链里的“黑话密码”

| 链条中出现的字段/类名 | 真实含义与对应凶手 |
| --- | --- |
| **`this$0`** | 非静态内部类（`Handler` / `Runnable` / `Callback` / `Stub`）隐式持有了外部 `Activity` |
| **`val$...` / `f$0` / `$this$...`** | 匿名内部类或 Kotlin Lambda / 协程 `Continuation` 捕获了外部变量或 `this@Activity` |
| **`mOuterContext`** | 某人持有了 `ContextImpl`，顺藤摸瓜锁死了它的外部 `Activity` |
| **`mContext` / `mParent`** | 某人持有了页面里的一个 `View`（或 `ViewBinding`），顺着 `View.mContext` 锁死了 `Activity` |
| **`ThreadLocal$ThreadLocalMap`** | 动画 `sAnimatorHandler` 或业务自定义 `ThreadLocal` 未清理 |
| **`FinalizerReference` / `BinderProxy` / `JNI Global`** | 跨进程 Binder `Stub` 或 Native 层（如 `WebView`）仍未释放 |

---

## 5. 线上与车机 72 小时老化监控方案

1. **线上 OOM 兜底（KOOM 思路）**：无法在用户手机上跑 LeakCanary 频繁阻塞 `dumpHprofData()`（主进程会被冻结几秒引发 ANR）。线上通用解法是后台轮询 `Java Heap` 占用率（例如 > 80%）或 `Activities` 计数超阈值，触发后通过 Linux **`fork()` 子进程**（利用内核 Copy-On-Write 写时复制机制冻结瞬间内存页）在子进程里安全执行 `Debug.dumpHprofData()`，主进程零卡顿继续运行，随后异步裁剪大数组上传解析。
2. **车机 AAOS 长跑老化测试脚本**：车机系统常需 72 小时连续休眠/唤醒压测，最怕慢速渐进式泄漏。测试台架可每隔 10 分钟定时采样并记录：
   ```bash
   adb shell dumpsys meminfo <car_app_pkg> | grep -E "TOTAL PSS:|Activities:|Views:|AppContexts:"
   ```
   将 `Activities` 与 `TOTAL PSS` 绘制成时间序列曲线，若呈现持续单调上升台阶，直接抓 `dumpheap` 对比第 1 小时与第 24 小时快照（MAT Compare Basket）即可一击命中慢泄漏源。

---

## 6. Code Review 防 Context 泄漏 10 条硬性清单

1. 单例、静态工具类、全局管理器是否一律使用 `context.getApplicationContext()`？
2. 是否把 `View`、`ViewBinding`、`Adapter`、`Drawable` 或 `Dialog` 传给了 `ViewModel` 或静态集合？
3. `Fragment` 的 `ViewBinding` / `Adapter` 是否在 `onDestroyView()` 中显式置 `null`？
4. 非静态 `Handler` / `Runnable` 是否已改为 `static` + `WeakReference` 并在 `onDestroy()` 调用 `removeCallbacksAndMessages(null)`？
5. Kotlin 协程与 `Flow` 收集是否全部绑定 `viewLifecycleOwner.lifecycleScope` + `repeatOnLifecycle`？
6. `ValueAnimator` / `ObjectAnimator` / Lottie 无限动画是否在 `onDestroy()` / `onDetachedFromWindow()` 调了 `cancel()`？
7. 跨进程 AIDL `Stub`、`ContentObserver` 与车机 `CarPropertyManager` 回调是否做到“静态类 + 弱引用 + 对称反注册”？
8. `BroadcastReceiver`、`ServiceConnection` 与 `WindowContext` 是否在宿主销毁时对称反注册 / `destroy()`？
9. `Dialog` 是否优先使用 `DialogFragment` 托管，或确保在 `onDestroy()` 前 `dismiss()`？
10. `WebView` 销毁前是否先从父容器移除再 `destroy()`，复用池 `MutableContextWrapper` 归还时是否重置回 `ApplicationContext`？

---

[← 上一篇：09b 高频与现代 Context 泄漏全景解剖](09b-高频与现代Context泄漏全景解剖.md) | [返回总目录](README.md) | [下一篇：10 面试题与实战场景全集 →](10-面试题与实战场景全集.md)
