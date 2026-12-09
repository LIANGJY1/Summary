# `AndroidContext` 系列深度优化与内存泄漏专项增强计划

> **目标目录**：`docs/others/framework/AndroidContext/`  
> **参考体例**：[Android分区与镜像/README.md](../../others/framework/Android分区与镜像/README.md)、[Android窗口弹窗与通知/README.md](../../others/framework/Android窗口弹窗与通知/README.md)、[Android显示与渲染全链路/README.md](../../others/framework/Android显示与渲染全链路/README.md)  
> **状态**：待审阅（计划阶段，尚未修改正文）  
> **创建日期**：2026-12-09

---

## 1. 现状深度审计：现有 11 篇（5955 行）的强项与四大核心短板

逐篇通读并统计 [AndroidContext/](../../others/framework/AndroidContext) 现有 11 篇文档后，现状非常清晰：

### 1.1 存量优势（优化时必须完整保留）
- **源码考据极为扎实**：00–08 篇覆盖 25 个核心 Framework 文件、244 处引文，已全过 `AAOS13_study/scripts/check_doc_paths.py` 机械门校验；
- **机制主线完整**：从类型体系（00）、创建流程（01）、Application（02）、四大组件（03）、PMS（04）、SystemServiceRegistry（05）、资源系统（06）、存储（07）到组件启动 IPC 与 `LoadedApk` 弱引用桩审计（08），底层源码逻辑非常连贯。

### 1.2 四大核心短板（本次优化的主攻靶点）

| 短板维度 | 实测现状 | 具体问题 |
| --- | --- | --- |
| **1. 内存泄漏篇严重头重脚轻、内容偏浅** | `01`（822 行）、`08`（734 行），而 **`09-Context实战与内存泄漏.md` 仅 271 行**（全场倒数第二短） | 4.4–4.6 节（单例/Handler/注册未注销）仅几行八股文泛谈，**无 GC Root 引用链剖析、无源码级证据**；6.1 节排查方法仅一句话带过 LeakCanary |
| **2. 大量高发与隐蔽泄漏场景完全空白，且存在版本滞后** | 缺少框架隐蔽泄漏 + 现代 Kotlin/Jetpack + 车机 AAOS 泄漏；`Toast` 章节滞后 | ① `05` 篇（`SystemServiceRegistry`）`leak_hits = 0`，未讲 `StaticServiceFetcher` 反持 `Activity` 与 `InputMethodManager` 泄漏；② 缺失 **Kotlin 协程/Flow、ViewModel/Fragment ViewBinding、属性动画 `ThreadLocal`、AIDL Binder Stub 内核强引用、`SP WeakHashMap` 双向坑、派生 `WindowContext` 未销毁、车机 `CarService`/`CarPropertyManager` 回调泄漏**；③ `09` 篇 4.1 节将 `Toast` 描述为“统一把 `TN` 交 `NMS`”，漏掉了 Android 11+ `TextToast` 转 `SystemUI` 代画的分叉真相 |
| **3. 存量各篇与内存泄漏割裂，缺少跨篇线索串联** | 只有 `08` 篇与 `09` 篇有系统级泄漏审计 | `02`（Application 回调）、`03`（四大组件）、`05`（系统服务缓存）、`06`（派生 Context 与资源）、`07`（SP 与 ContentObserver）均未交代对应模块的泄漏风险与引用链 |
| **4. 缺乏可视化、总入口与跨书联动** | 全系列 11 篇 **`mermaid = 0`**，无 `README.md`，无篇末上下导航 | 纯文字 + 长代码走读阅读门槛高；未与新完成的《Android 窗口、弹窗与通知》《Android 显示与渲染全链路》建立互链与边界分工 |

---

## 2. 优化总体策略与目标架构

采取 **“保底升级、重点爆破、体系闭环”** 策略：
- **不推倒重来**：保留 `00–08` 篇原有编号、扎实主线与已过机械门的 244 处引文；
- **重点爆破内存泄漏**：将原 271 行的 `09` 篇扩写拆分为 **“内存泄漏深度三部曲”（`09a` 原理与框架审计、`09b` 12 大经典与现代场景全景解剖、`09c` 定位排查与工程防御体系）**；
- **全系列体验升级**：新增总入口 `README.md`，为全系列补齐 **20+ 张高信息密度 Mermaid 图**（重点是各类内存泄漏的 **GC Root 引用链图**）、各篇增补「内存泄漏风险联动」小节与上下篇导航，并同步升级 `10` 篇面试全集。

### 优化后文件结构（11 篇 → 14 篇）

```text
docs/others/framework/AndroidContext/
├── README.md                                        # [新增] 全书总目录、知识地图、双阅读路径（机制通读 vs 泄漏专攻）与跨书外链
├── 00-总纲：Context类型体系与设计原理.md             # [增强] 补 Mermaid 体系图 + mOuterContext 双向环泄漏伏笔 + 导航
├── 01-ContextImpl创建全流程.md                       # [增强] 补创建时序 Mermaid 图 + 导航
├── 02-ApplicationContext与Application生命周期.md     # [增强] 补生命周期图 + 新增「回调注册（ActivityLifecycle/ComponentCallbacks）泄漏分析」
├── 03-Context与四大组件协作.md                       # [增强] 补四大组件 Context 形态图 + 新增「四大组件生命周期与泄漏画像对比表」
├── 04-Context与PackageManager.md                     # [增强] 补缓存链路图 + 导航
├── 05-Context与系统服务SystemServiceRegistry.md      # [重点增强] 补四态闸门图 + 新增「第 6 节：系统服务缓存与 Context 泄漏陷阱（Static vs Cached、IMM 泄漏）」
├── 06-Context与资源系统.md                           # [增强] 补三层资源图 + 新增「派生 Context / WindowContext 生命周期与 ResourcesManager 弱引用防漏机制」
├── 07-Context与存储.md                               # [增强] 补存储视图图 + 新增「SP WeakHashMap 双向陷阱与 ContentObserver 跨进程泄漏」
├── 08-Context与组件启动IPC.md                        # [增强] 补 InnerConnection/InnerReceiver 弱引用桩 Mermaid 图，与 09a 精准互链
├── 09-Context内存泄漏本质与框架审计机制.md           # [重度重构] 内存泄漏三部曲之一：ART GC Root、mOuterContext 爆炸链、框架三道兜底与系统服务隐蔽泄漏
├── 09b-高频与现代Context泄漏全景解剖.md              # [新增] 内存泄漏三部曲之二：12 大场景（含 Kotlin 协程/ViewModel/Fragment/动画/Binder Stub/A11+ Toast/WebView/AAOS 车机）
├── 09c-Context内存泄漏定位、排查与防御体系.md        # [新增] 内存泄漏三部曲之三：Context 选型决策树、LeakCanary 源码原理、StrictMode、HPROF/MAT 实战与线上监控
└── 10-面试题与实战场景全集.md                        # [大幅升级] 第 6 组内存泄漏面试题扩充至 15+ 道高阶追问并同步更新速查表
```

---

## 3. 核心重点：内存泄漏深度三部曲详细蓝图（`09` / `09b` / `09c`）

### 3.1 `09-Context内存泄漏本质与框架审计机制.md`（原理 × 框架层 × 隐蔽系统泄漏）

| 章节 | 核心剖析内容 | 本地源码锚点（写作阶段实读核验） | Mermaid 图 |
| --- | --- | --- | --- |
| **1. 本质与引用爆炸链** | 讲透为何泄漏一个 `Context` 等价于锁死几十 MB：`GC Root → 长寿命对象 → ContextThemeWrapper / View → Activity ↔ ContextImpl (mOuterContext) → PhoneWindow → DecorView → 整棵 ViewTree + Bitmap`；明确区分**真泄漏、短期延迟回收（Delayed Release）与合法常驻** | `ContextImpl.java`（`mOuterContext`、`setOuterContext`）、`View.java`（`mContext`）、`PhoneWindow.java` | **图 1**：`Activity ↔ ContextImpl` 双向环引发的引用爆炸拓扑图 |
| **2. ART GC 与 6 类真实 GC Root** | 打破“只有静态变量才是 GC Root”的狭隘认知，系统梳理 ART 下引发 Context 泄漏的 **6 类 GC Root**：① Static 字段；② 活跃线程栈帧与 `ThreadLocal`；③ JNI Global Reference；④ **Binder 内核态 `binder_ref` 持有的 `Stub`**；⑤ 主线程 `Looper`/`MessageQueue`；⑥ 系统级进程表（`WindowManagerGlobal`、`LoadedApk`、`SystemServiceRegistry`、`InputMethodManager`） | `Looper.java`、`MessageQueue.java`、`Binder.java` | **图 2**：6 类 GC Root 到 `Activity` 的可达路径分类图 |
| **3. 框架三道兜底审计与盲区真相** | 完整串通 `ActivityThread.handleDestroyActivity()` / `handleStopService()` 的销毁清理链：① `WindowManagerGlobal.closeAllExceptView()`（`WindowLeaked`）；② `ContextImpl.scheduleFinalCleanup()` → `LoadedApk.removeContextRegistrations()`（`IntentReceiverLeaked` / `ServiceConnectionLeaked`）；③ `ContextImpl.destroy()`（`WindowContext` 必须手动清理）。**重点讲清为什么“框架报警补清了，但内存泄漏仍未消除”**（系统只断系统侧账本，断不了业务侧强引用！） | `ActivityThread.java`、`ContextImpl.java`、`WindowManagerGlobal.java`、`LoadedApk.java` | **图 3**：Activity 销毁时的三道清理时序与兜底盲区图 |
| **4. Framework 隐蔽系统级泄漏专题** | 深挖三类最容易被忽视的框架级泄漏：① **`SystemServiceRegistry` 中 `StaticServiceFetcher` 与 `CachedServiceFetcher` 的泄漏分水岭**（将 `Activity` 传给内部静态缓存的系统管理器等于永久钉死 `Activity`）；② **经典系统 Bug：`InputMethodManager`（`mCurRootView`/`mServedView`/`mNextServedView`）反持已销毁 Activity 的 `DecorView`** 及 Android 版本演进修复（`ImeFocusController`）与低版本反射兜底原理；③ **`ResourcesManager` 与 `ContextThemeWrapper` 主题链**（为何内部使用 `WeakReference<Resources>` 防漏，但强持衍生 `Context` 仍拖死 `Activity`） | `SystemServiceRegistry.java`、`InputMethodManager.java`、`ImeFocusController.java`、`ResourcesManager.java` | **图 4**：`InputMethodManager` 反持 `DecorView → Activity` 引用链图 |

---

### 3.2 `09b-高频与现代Context泄漏全景解剖.md`（12 大工程场景逐一源码拆解）

每个场景严格按 **「反模式代码 → GC Root 真实引用链（Mermaid/路径）→ 底层源码机理 → 正确改法与边界陷阱」** 四步展开：

1. **静态单例 / 全局工具类 / 第三方 SDK 初始化**
   - 揭秘隐蔽变体：传入 `view.getContext()`（以为只是个普通 Context，实际是 `Activity` 或包着 `Activity` 的 `TintContextWrapper`）或 `Dialog.getContext()`！
2. **非静态内部类 `Handler` / 匿名 `Runnable` / 未停止后台线程**
   - 完整追踪 `sThreadLocal → Looper → MessageQueue → Message.target(Handler) → this$0(Activity)`；拆解 `postDelayed`、`IdleHandler` 与 `ExecutorService` 持有链。
3. **Kotlin 协程（Coroutines）与 `Flow` 隐蔽泄漏**
   - `GlobalScope.launch` / 自定义未绑生命周期的 `CoroutineScope` 中，挂起函数 Lambda 隐式捕获 `this@Activity` 或控件引用，网络请求挂起期间 `Continuation` 挂在调度器/IO 回调上死锁 Activity；`lifecycleScope.launch` 直接 `collect` 热流（`StateFlow`/`SharedFlow`）在后台持续活跃；正确方案：`viewLifecycleOwner.lifecycleScope` + `repeatOnLifecycle`。
4. **Jetpack `ViewModel` / `LiveData` / `Fragment` 视图泄漏**
   - `ViewModel` 生命周期跨配置变更长于 `Activity`，误持 `Activity Context` / `View` / `Dialog` 必漏；
   - **最高频现代泄漏：`Fragment` 进入回退栈（BackStack）后只走 `onDestroyView()` 不走 `onDestroy()`**，此时若 `Fragment` 成员变量仍强持 `ViewBinding`、`RecyclerView.Adapter` 或 `TabLayoutMediator`，整棵已销毁视图树（连同 `Activity` 关联资源）全部泄漏！
5. **属性动画（`ValueAnimator` / `ObjectAnimator` / Lottie）未取消泄漏**
   - 源码追踪 `ValueAnimator.start()` → `AnimationHandler.getInstance()`（`ThreadLocal` 进程/线程级静态缓存）→ `mAnimationCallbacks` → `ObjectAnimator.mTarget (View)` → `View.mContext (Activity)`！无限循环动画（`INFINITE`）在 `onDestroy` 未 `cancel()` 必永久泄漏。
6. **AIDL Binder `Stub` 跨进程内核级泄漏（极易忽略的高阶难题）**
   - 剖析非静态匿名内部类 `new IMyCallback.Stub() { ... }`：即使本地 `Activity` 销毁且取消了引用，**Binder 驱动内核态只要对端进程还持有该 Binder 的 `BpBinder` 代理句柄，内核通过 `JNI Global Ref` 强引 Java 层 `Stub` 对象**，进而顺着 `this$0` 永久攥死 `Activity`！给出“静态内部类 + `WeakReference` + 显式 `unregister`”铁律。
7. **`Dialog`、`PopupWindow` 与 `Toast`（重点勘误 Android 11+ `Toast` 双轨机制）**
   - 联动《Android 窗口、弹窗与通知》第 4–7 章：`Dialog` 借用 `Activity` Token、`PopupWindow` 绑定父窗口 `IWindow`；
   - **修正原 09 篇对 `Toast` 的过时描述**：Android 11+ 纯文本 `TextToast` 走 `enqueueTextToast` 交 `SystemUI` `ToastUI` 代画（不再把 `TN` 持有的 `View` 送进 `NMS`，但 `CallbackBinder` 仍持 `Handler`）；而自定义 `CustomToast` 仍通过 `TN` 持有自定义 `View → Activity`，泄露链更长；统一建议用 `ApplicationContext`。
8. **`WebView` 重量级泄漏与 `MutableContextWrapper` 预热复用池双坑**
   - `WebView` 关联 Native Chromium 渲染器、JS 引擎与 `Activity` Token；给出标准五步安全销毁流程（先从父容器 `removeView` → `stopLoading` → `clearHistory` → `removeAllViews` → `destroy()`）；
   - 深度剖析大厂常用的 **WebView 预热池 + `MutableContextWrapper`** 方案：初始化时用 `MutableContextWrapper(appContext)`，绑定页面时 `setBaseContext(activity)`，**释放回池时若忘记重置回 `appContext` 立刻触发全屏级 Activity 泄漏**！
9. **`Application` 与系统服务监听器未注销**
   - `Application.registerActivityLifecycleCallbacks`、`registerComponentCallbacks`、`DisplayManager.registerDisplayListener`、`SensorManager`、`LocationManager`、`AudioManager`（早期版本 `AudioManager` 内部持有传入的 `Context`）未在 `onDestroy` 对称反注册。
10. **存储与观察者双向陷阱：`SharedPreferences` 与 `ContentObserver`**
    - **`SharedPreferencesImpl` 源码级反常识陷阱**：`mListeners` 是 **`WeakHashMap<OnSharedPreferenceChangeListener, Object>`**！用局部匿名内部类注册会被 GC 提前回收导致回调莫名失效；改存为成员字段后，若传给全局单例或忘记 `unregisterOnSharedPreferenceChangeListener` 又会引发反向引用错乱；
    - **`ContentResolver.registerContentObserver()`**：跨进程交给 `ContentService` 持有 `Transport` Binder 强引用，忘记 `unregisterContentObserver()` 等同于 Binder Stub 泄漏！
11. **派生 Context 泄漏：`WindowContext` 与 `DisplayContext`**
    - `createWindowContext()` 关联 `WindowTokenClient` 且无组件生命周期，忘记调 `ContextImpl.destroy()` 导致系统侧令牌与广播注册悬挂（联动 `06` 篇）。
12. **车机 AAOS 专属 Context 泄漏专题**
    - `Car.createCar(activity)` 未在 `onDestroy` 调 `car.disconnect()`；
    - `CarPropertyManager.registerCallback()`、`CarUxRestrictionsManager.registerListener()`、`CarAudioManager` 回调对象作为跨进程 Binder 监听被 `CarService` 持有，若捕获 `Activity`/`Fragment` 且未对称注销，车机 7×24 小时不重启运行场景下极易累积 OOM！

---

### 3.3 `09c-Context内存泄漏定位、排查与防御体系.md`（选型 × 检测原理 × 线上/线下实操）

1. **终极选型矩阵与 10 秒决策树（Mermaid）**
   - 覆盖 `ApplicationContext`、`ActivityContext`、`ServiceContext`、`DisplayContext`、`WindowContext`、`createDeviceProtectedStorageContext` 六类上下文在 15 种常见场景中的精确选型与底层依据。
2. **LeakCanary 底层源码工作原理（全链路 Mermaid 流程图）**
   - 拆解五步闭环：`ActivityLifecycleCallbacks.onActivityDestroyed()` 钩子 → `ObjectWatcher` 用带 `key` 的 `KeyedWeakReference` + `ReferenceQueue` 登记对象 → 延时 5 秒检查是否在队列中 → 若未回收则手动 `GcTrigger.runGc()` 二次验证 → 确认泄漏后 `Debug.dumpHprofData()` 并由 **`Shark`** 离线解析 HPROF 对象图（BFS 排除弱/软/虚引用，输出最短 GC Root 强引用链 + 区分应用泄漏与 Android 已知系统库泄漏）。
3. **零成本开发期防线：`StrictMode` VM 泄漏审计**
   - 源码解析四大 VM 策略开关及精确触发点：
     - `detectActivityLeaks()`（监控 `Activity` 实例计数异常）
     - `detectLeakedRegistrationObjects()`（触发 `LoadedApk.removeContextRegistrations` 的 `StrictMode.onIntentReceiverLeaked` / `onServiceConnectionLeaked`）
     - `detectLeakedClosableObjects()`（未关闭的 `Cursor` / 文件流）
     - `detectIncorrectContextUse()`（触发 `ContextImpl.getSystemService` 中非 UI 上下文取 `WINDOW_SERVICE` 的违规告警，联动 `05` 篇）
4. **线下 HPROF 实战定位 SOP（可直接照抄执行）**
   - 步骤 1：用 `adb shell dumpsys meminfo <pkg>` 反复进出目标页面 5 次，盯紧 `Objects` 区的 **`Activities` 与 `Views` 数量** 是否阶梯式只增不减；
   - 步骤 2：强制触发 GC 后抓取堆快照：`adb shell am dumpheap <pkg> /data/local/tmp/leak.hprof` → `adb pull` →（如用 MAT）`hprof-conv` 转换；
   - 步骤 3：在 Android Studio Memory Profiler / Eclipse MAT 中按类名搜 `Activity` / `Fragment` → 看 `Retained Size`（保留大小，揭示拖死了多少 MB）→ `Merge Shortest Paths to GC Roots (exclude weak/soft/phantom references)` 一眼锁定凶手；
   - 步骤 4：看懂 MAT / LeakCanary 引用链中常见关键字（`this$0`、`val$...`、`mOuterContext`、`mContext`、`mBase`、`BinderProxy`/`Stub`、`ThreadLocalMap`）。
5. **线上与车机长跑监控体系**
   - 线上监控（KOOM 思路）：监控 Java Heap 占比（如 >80%）或 PSS 阈值 → Linux `fork()` 子进程利用 COW 机制异步 dump HPROF（不冻结主进程导致 ANR）→ 裁剪上传解析；
   - 车机 72 小时老化压测脚本思路：定时采样 `dumpsys meminfo <pkg>` 的 `Activities`、`Views`、`AppContexts`、`Total PSS` 绘制趋势曲线自动告警。
6. **Code Review 防 Context 泄漏 10 条硬性检查清单**。

---

## 4. 存量篇（`00–08` & `10`）的精准增强清单

在不破坏原有 244 处已过机械门引文的基础上，逐篇做高性价比补强：

| 文档 | 增强内容 |
| --- | --- |
| **`README.md`（新增）** | 全系列 Mermaid 知识地图、两条阅读路径（机制通读路线 vs 内存泄漏专攻路线）、14 篇总目录表、源码口径声明（`AAOS13_study` + 新增核验口径）及跨书外链（《窗口、弹窗与通知》《显示与渲染全链路》） |
| **`00-总纲`** | 增补「三层类型体系 + `mOuterContext` 双向环」Mermaid 图；在 2.8 节补注 `mOuterContext` 如何成为内存泄漏放大器并指向 `09` 篇；补篇末导航 |
| **`01-创建全流程`** | 增补 `ActivityThread.main → bindApplication → performLaunchActivity` 创建时序 Mermaid 图；补篇末导航 |
| **`02-ApplicationContext`** | 增补 `Application` 回调注册 Mermaid 图；在 3.4 / 4 节新增「`registerComponentCallbacks` 与 `registerActivityLifecycleCallbacks` 未注销引发的 Activity 泄漏」分析并指向 `09b` |
| **`03-四大组件协作`** | 增补四大组件 Context 装配对照 Mermaid 图；新增「四大组件 Context 寿命与泄漏风险画像总表」（解释为何 Activity 最易漏、Service 靠自管、Receiver 借壳短命、Provider 同进程） |
| **`04-PackageManager`** | 补缓存查询链路 Mermaid 图；补篇末导航 |
| **`05-SystemServiceRegistry`** | 补 `getSystemService` 四态闸门流程图；**新增核心小节「系统服务缓存与 Context 泄漏风险」**（深入分析 `StaticServiceFetcher` vs `CachedServiceFetcher`、`mServiceCache` 随 `ContextImpl` 同生共死 vs 静态单例反持 `Activity` 的致命差异，衔接 `09` 篇） |
| **`06-资源系统`** | 补三层资源架构 Mermaid 图；在 6.5 节增补「派生 Context（尤其 `WindowContext`）未调 `destroy()` 的泄漏隐患」与 `ResourcesManager` 弱引用防漏解析 |
| **`07-存储`** | 补 SP 异步写盘/ANR 链路图；新增「`SharedPreferencesImpl` `WeakHashMap` 监听器双向陷阱」与「`ContentObserver` 跨进程注册泄漏」分析并指向 `09b` |
| **`08-组件启动IPC`** | 补 `LoadedApk` 二级账本 + `InnerConnection`/`InnerReceiver` 弱引用桩 Mermaid 图；与 `09` 篇框架兜底清理建立精准双向互链 |
| **`10-面试题与实战全集`** | 第 6 组「内存泄漏与实战」由 7 题扩充至 **15+ 道深度面试题**（覆盖 GC Root、Binder Stub、协程/ViewModel/Fragment、`IMM`、A11+ Toast、WebView 复用池、LeakCanary、StrictMode、车机 CarService 与 HPROF 实战）；同步扩充第 8 节高频速查表 |

---

## 5. 源码口径与机械门保护规范

> [!IMPORTANT]
> 根据 [docs/本地源码与资料索引.md](../../本地源码与资料索引.md) 第 6 节，`AndroidContext` 既有 11 篇的 244 处引文以 `/home/liang/Project/MyProject/AAOS13_study`（带中文批注树）为基准，并全过 `AAOS13_study/scripts/check_doc_paths.py` 机械门。

本次优化严格执行以下口径，避免破坏存量资产：
1. **既有引文零破坏**：修改 `00–08` 篇时保留原有引文与行号不动；
2. **新增引文实读核验**：`09` / `09b` / `09c` 及新增小节涉及的所有新文件（如 `InputMethodManager.java`、`ValueAnimator.java`、`AnimationHandler.java`、`SharedPreferencesImpl.java`、`Toast.java`、`ContentResolver.java`、AAOS `Car.java` / `CarPropertyManager.java`）均从 `/home/liang/Project/MyProject/AAOS13_study`（若缺失车机类则标注取自 `/home/liang/Project/AAOS13`）实读拿到精确 `file:line`；
3. **机械门与链接双验**：优化完成后运行 `check_doc_paths.py`（检查全部源码路径）与 Python 相对链接/Mermaid 语法校验脚本。

---

## 6. 分阶段执行计划与验收门禁

本计划获批后，按 5 个阶段有序推进：

| 阶段 | 执行内容 | 验收门禁 |
| --- | --- | --- |
| **Phase 1：源码核验与入口骨架** | 实读 `AAOS13_study`（及 AAOS13 车机接口）核验全部新增泄漏源码锚点；新建 `README.md` | 核验 `InputMethodManager`、`ValueAnimator`、`AnimationHandler`、`Toast`（A11+ 分叉）、`SharedPreferencesImpl`、`StrictMode`、`Car.java` 精确行号 |
| **Phase 2：内存泄漏三部曲核心爆破** | 重构 `09-Context内存泄漏本质与框架审计机制.md`，新建 `09b-高频与现代Context泄漏全景解剖.md` 与 `09c-Context内存泄漏定位、排查与防御体系.md` | 12 大场景全带 GC Root 链路与正确改法；Toast 勘误完毕；LeakCanary/StrictMode/HPROF/车机监控闭环落地 |
| **Phase 3：存量 `00–08` 篇精准增强** | 为 `00–08` 篇补齐 Mermaid 图、上下导航，并在 `00`/`02`/`03`/`05`/`06`/`07`/`08` 植入泄漏风险联动小节 | 原有 244 处源码引文零损坏；`05` 篇系统服务缓存泄漏分析完整落地 |
| **Phase 4：面试全集与索引同步** | 升级 `10-面试题与实战场景全集.md`（内存泄漏组扩至 15+ 题）；同步更新 [docs/本地源码与资料索引.md](../../本地源码与资料索引.md) 第 2、3 节 | 面试题与 `09`/`09b`/`09c` 章节跳转 100% 一致 |
| **Phase 5：全系列自动化体检** | 跑 `AAOS13_study/scripts/check_doc_paths.py`、相对链接检查脚本与 Mermaid 语法检查 | `0` 断链、`0` 失效源码路径、全系列 14 篇结构与口径完全统一 |
