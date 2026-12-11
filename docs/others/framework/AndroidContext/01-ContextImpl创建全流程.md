# 01. Context 类型体系与 ContextImpl 创建全流程

---

## 1.1 Context 是什么：本质定位与核心职责

**`Context` 是 Android 应用组件访问运行时环境的抽象能力入口，也是连接应用代码与系统服务（AMS / WMS / PMS / 资源系统 / 私有存储）的统一门面。**

一个 Android 组件（`Activity`、`Service` 等）本身只负责业务界面与逻辑调度，它并不直接持有进程身份、APK 资源句柄、私有文件目录或系统服务 Binder 代理。这些运行期环境能力统一收敛在 `android.content.Context` 中，提供两个方向的能力：
1. **向下读取环境状态**：读取 APK 资源（`getResources()`、`getAssets()`）、获取类加载器与包信息（`getClassLoader()`、`getPackageManager()`）、定位私有存储目录（`getFilesDir()`、`getSharedPreferences()`）。
2. **向上发起系统操作**：启动组件（`startActivity()`、`startService()`、`bindService()`）、发送与注册广播（`sendBroadcast()`、`registerReceiver()`）、获取系统服务代理（`getSystemService()`）。

### 为什么 `Context` 设计为抽象类而不是接口？

| 设计原因 | 源码依据 | 实际意义 |
| --- | --- | --- |
| **1. 携带契约常量** | 定义 `MODE_PRIVATE`、`BIND_AUTO_CREATE`、`RECEIVER_EXPORTED` 等数十个静态常量（`core/java/android/content/Context.java`:176、`:311`、`:601`、`:615`） | 常量与抽象方法共存于同一命名空间，Java 8 之前的接口无法提供等价能力 |
| **2. 提供非抽象公共委托逻辑** | `getSystemService(Class<T>)` 为 `final` 方法，内部先调用 `getSystemServiceName(serviceClass)` 再委托 `getSystemService(String)`（`Context.java`:4279-4285） | 保证所有子类在按类型获取服务时，依然能触发各自覆写的 `getSystemService(String)` |
| **3. 强制单继承收敛模型** | 全类声明 133 个 `public abstract` 方法（`Context.java`:109-120） | 限制组件必须通过标准继承体系（`ContextWrapper`）接入，禁止普通业务类随意实现接口伪造上下文 |

---

## 1.2 三层类型体系与装饰模式设计思想

**`Context` 采用“抽象契约（`Context`）+ 包级私有唯一实现（`ContextImpl`）+ 装饰器基类（`ContextWrapper`）”的三层结构，兼顾能力复用、实现封闭与行为定制。**

![Context 关联类与装饰器结构图](images/context-class-hierarchy.png)

### 为什么不设计成一个 `Context` 类包含所有，而要拆分为 `Context` + `ContextImpl`？

如果把 `Context` 和 `ContextImpl` 合并成单一的 `public class Context`，在 **Java 访问控制、组件反射创建、轻量能力裁剪以及 SDK 演进**四个层面都会直接出问题：

1. **Java 访问控制与 SDK 隔离：防止应用层触碰或伪造系统核心状态**
   - **背景**：应用开发中使用的 `android.jar`（公开 SDK）只包含公开 API，而真正驱动组件运行的 `ActivityThread`（进程主线程调度器）、`LoadedApk`（APK 类加载器与组件注册表）、`IBinder mToken`（WMS/AMS 识别窗口与任务栈的身份凭证）等都是**系统内部类，不应该暴露给第三方 App**。
   - **如果合并成一个 `public class Context`**：既然 `Activity` 要继承它、且所有方法要在它内部实现，它就必须在类体里直接持有 `mMainThread`、`mPackageInfo`、`mToken` 等字段，并提供初始化方法。这会导致两个后果：
     - **编译与封装破坏**：公开父类依赖了大量内部类，开发者在子类的作用域或反射下极易触碰到这些状态，甚至可能自己 `new Context()` 伪造上下文或篡改 `mToken`；
     - **权限与能力越界**：第三方代码一旦能直接继承或修改核心实现，框架对包名归因（`AttributionSource`）、多用户隔离与窗口令牌的校验就形同虚设。
   - **拆分后的解法**：
     - `Context` 放在 `android.content` 包下作为 **`public abstract` 纯契约类**，内部**没有任何运行时状态字段**，SDK 边界非常干净；
     - `ContextImpl` 放在 `android.app` 包下，且声明为 **`class ContextImpl extends Context`**（注意没有 `public`，是**包级私有 / package-private**，`core/java/android/app/ContextImpl.java`:223）。Java 编译器与 JVM 保证：只有同在 `android.app` 包下的系统类（如 `ActivityThread`、`LoadedApk`）才能看见并实例化 `ContextImpl`；包外的所有 App 代码（如 `MainActivity`）**既不能 `import ContextImpl`，也不能 `new` 或 `extends` 它**，从语言层面彻底封死了篡改与伪造路径。

2. **组件“先无参构造，后异步注入”的反射创建模型**
   - **背景**：开发者编写 `MainActivity extends Activity` 时写的是**无参构造方法**，系统在 `Instrumentation.newActivity()` 中也是通过 `cl.loadClass(className).newInstance()` 反射无参构造出 `Activity` 实例的。此时系统还没有把 `mToken`、`LoadedApk`、`Resources` 传给这个新对象。
   - **如果合并成一个 `Context` 具体类**：在 Java 中，子类构造器的第一行必须先调用父类构造器 `super(...)`。如果 `MainActivity` 的父类本身就是带全套运行态的 `Context` 实体，那么 `super()` 时就必须把 `ActivityThread`、`LoadedApk`、`mToken` 等十几个系统内部参数全初始化好——但此时反射无参构造根本传不进这些参数，总不能要求开发者手写带十几个系统参数的构造方法。
   - **拆分后的解法**：`Activity` 先无参构造出一个空壳实例（此时内部的 `mBase` 为 `null`）；随后 `ActivityThread` 再根据场景调用 `ContextImpl.createActivityContext(...)` 造出携带完整状态的 `ContextImpl`，最后通过 `activity.attach(...)` -> `attachBaseContext(appContext)` 将其装配进 `Activity` 的 `mBase` 字段。

3. **支持轻量级派生与能力裁剪（无需每次背负完整状态）**
   - 实际运行中很多上下文并不需要一套完整的 `ContextImpl`：
     - `ContextThemeWrapper`：只想在现有 `Activity` 基础上局部换一套 `Theme`（例如 `Dialog` 主题），自身只需多存一个 `mTheme` 和 `mInflater`，其余 130 多个方法直接通过 `mBase` 委托给底层的 `ContextImpl`；
     - `ReceiverRestrictedContext`：静态广播 `onReceive(context, intent)` 收到的 `context` 是一个受限包装类，专门覆写了 `registerReceiver()` 和 `bindService()` 让它们直接抛异常，防止生命周期极短的静态接收器绑定异步服务；
     - 单元测试中的 `MockContext`：只需继承 `Context` 覆写测试用到的 1~2 个方法即可，无需启动真实的 `ActivityThread` 与 `LoadedApk`。
   - 如果只有一个重型具体类 `Context`，这些轻量包装或能力裁剪根本无法低成本实现。

4. **避免 11,000 行的“上帝类”并保持跨版本二进制兼容**
   - 在 AOSP 源码中，`Context.java` 本身已有 7000+ 行（133 个抽象方法、常量与文档），`ContextImpl.java` 也接近 4000 行（聚合了存储、SP、PackageManager、SystemServiceRegistry、四大组件 IPC、WindowContext 等全部实现）。合并后就是一个超过 11,000 行的巨型类，职责极度混杂。
   - 拆分为“稳定的公开契约（`Context`）+ 可演进的内部实现（`ContextImpl`）”后，Android 每个大版本对 `ContextImpl` 内部缓存或字段的重构（例如 Android 11 引入 `WindowTokenClient`、Android 12 引入 `AttributionSource`）都完全对应用层透明，不会破坏老 APK 的二进制兼容性。

### 为什么不让 `Activity`、`Service` 直接继承 `ContextImpl`，而要多加一层 `ContextWrapper`？

1. **封闭核心实现（安全与解耦）**：`ContextImpl` 声明为包级私有（`class ContextImpl extends Context`，`core/java/android/app/ContextImpl.java`:223），`android.app` 包外的任何应用代码均无法继承或直接构造它。所有环境状态（`mMainThread`、`mPackageInfo`、`mToken`、`mServiceCache` 等，`ContextImpl.java`:244-274）被严格收敛在系统内部。
2. **运行时动态装配与能力隔离（装饰器模式优势）**：
   - `Application`、`Service`、`Activity` 在创建时先由反射无参构造出空壳实例，随后再通过 `ContextWrapper.attachBaseContext(Context base)` 注入各自定制的 `ContextImpl`（`core/java/android/content/ContextWrapper.java`:65-108）；
   - 通过组合而非硬编码继承，不同组件可以在不改动 `ContextImpl` 的前提下按需覆写局部方法：例如 `Activity` 经 `ContextThemeWrapper` 覆写 `getTheme()`/`getResources()` 实现独立主题隔离；`BroadcastReceiver` 经 `ReceiverRestrictedContext` 覆写 `registerReceiver()`/`bindService()` 禁用危险操作；
   - `ContextImpl` 内部重构或升级时，`ContextWrapper` 及其所有组件子类无需改动。
3. **一次性绑定约束**：`ContextWrapper.attachBaseContext()` 强制检查 `if (mBase != null) throw new IllegalStateException("Base context already set")`（`ContextWrapper.java`:103-108），确保组件一旦绑定上下文，运行期不可被恶意替换。

### 包装链解包：`ContextImpl.getImpl()`

当装饰器多层嵌套时（如 `Dialog` 的上下文链为 `ContextThemeWrapper → Activity → ContextImpl`），框架内部通过 `ContextImpl.getImpl()` 沿 `getBaseContext()` 迭代下钻取得最底层的 `ContextImpl`：

```java
static ContextImpl getImpl(Context context) {
    Context nextContext;
    while ((context instanceof ContextWrapper) &&
            (nextContext=((ContextWrapper)context).getBaseContext()) != null) {
        context = nextContext;
    }
    return (ContextImpl)context;
}
```
*源码：`core/java/android/app/ContextImpl.java`:408-415*

---

## 1.3 进程启动到 `ContextImpl` 创建全链路

**应用进程由 Zygote fork 启动后，`ActivityThread.main()` 建立主线程 Looper 并向 AMS 注册，AMS 回调 `bindApplication()` 触发 `handleBindApplication()`，依次装配 `LoadedApk`、应用级 `ContextImpl`、`Application` 与 `ContentProvider`。**

```mermaid
sequenceDiagram
    participant AT as ActivityThread
    participant AMS as AMS (system_server)
    participant LA as LoadedApk
    participant CI as ContextImpl
    participant App as Application

    AT->>AT: 1. main() 初始化用户环境与主线程 Looper
    AT->>AMS: 2. attach() 注册 ApplicationThread 代理
    AMS-->>AT: 3. bindApplication() → 投递 H.BIND_APPLICATION
    AT->>LA: 4. getPackageInfoNoCheck() 缓存或创建 LoadedApk
    AT->>LA: 5. makeApplicationInner()
    LA->>CI: 6. createAppContext() 创建应用 ContextImpl
    LA->>App: 7. newApplication() + attachBaseContext()
    AT->>AT: 8. installContentProviders() (早于 Application.onCreate)
    AT->>App: 9. callApplicationOnCreate()
```

### 各阶段核心源码与初始化时序铁律

| 阶段 | 执行入口 | 关键机制与设计意图 | 源码锚点 |
| --- | --- | --- | --- |
| **1. 进程主入口** | `ActivityThread.main()` | 调用 `Environment.initForCurrentUser()` 初始化当前用户存储路径前缀，准备主线程 `Looper` 后进入消息循环 | `ActivityThread.java`:7862-7875 |
| **2. 身份登记** | `ActivityThread.attach()` | 存入静态字段 `sCurrentActivityThread`（`currentActivityThread()` 来源），向 AMS 移交 `ApplicationThread` Binder 代理（系统进程走 `systemMain`） | `ActivityThread.java`:7673-7689 |
| **3. 接收装配原料** | `ApplicationThread.bindApplication()` | 在 Binder 线程接收系统服务缓存（`ServiceManager.initServiceCache`）、`ApplicationInfo`、`ProviderInfo` 与 `Configuration`，打包 `AppBindData` 发送 `H.BIND_APPLICATION` 切至主线程 | `ActivityThread.java`:6732-6910 |
| **4. 构造 `Application`** | `LoadedApk.makeApplicationInner()` | 调用 `ContextImpl.createAppContext()`，反射实例化 `Application` 并调用 `app.attach(appContext)` 触发 `attachBaseContext()` | `LoadedApk.java`:1627-1633 |
| **5. 安装 `Provider`** | `installContentProviders()` | 遍历清单声明的 `ContentProvider`，逐一调用 `attachInfo()` 与 `onCreate()` | `ActivityThread.java`:7421 |
| **6. 回调 `onCreate`** | `Instrumentation.callApplicationOnCreate()` | 正式回调 `Application.onCreate()`；此后主线程才开始处理 `LAUNCH_ACTIVITY` 消息 | `ActivityThread.java`:7439 |

> **关键初始化时序结论**：`Application.attachBaseContext()`（阶段 4）→ `ContentProvider.onCreate()`（阶段 5）→ `Application.onCreate()`（阶段 6）→ `Activity.onCreate()`。`ContentProvider` 作为对外数据端点必须先于 `Application.onCreate()` 就绪；而在 `Application` 构造器执行时 `attachBaseContext()` 尚未发生，`mBase` 为 `null`，此时调用 `getSharedPreferences()` 等方法必抛 `NullPointerException`。

---

## 1.4 包载体 `LoadedApk` 的缓存与共享

`LoadedApk` 是 APK 在应用进程内的运行时描述体，统一持有 `ApplicationInfo`、`ClassLoader`、`Resources` 与 `Application` 引用：
- **双缓存弱引用池**：`ActivityThread.getPackageInfo()` 按包名分别缓存于 `mPackages`（含代码包）与 `mResourcePackages`（仅资源包），采用 `WeakReference<LoadedApk>` 避免跨包加载资源后长期滞留内存；
- **同进程共享**：同一进程内同包名的所有组件共享同一个 `LoadedApk` 实例；
- **系统包占位**：`system_server` 启动初期通过 `LoadedApk(ActivityThread)` 无参构造器创建占位载体（包名为 `"android"`，使用 `Resources.getSystem()`），待后续按真实系统包装配。

*源码：`core/java/android/app/LoadedApk.java`:218-245、`core/java/android/app/ActivityThread.java`:2601-2639*

---

## 1.5 `ContextImpl` 四大静态工厂与 `Activity` 上下文创建

`ContextImpl` 构造器私有，框架严格通过四个静态工厂按运行场景创建不同权限与能力等级的上下文：

| 静态工厂 | 调用场景 | `LoadedApk` 来源 | 窗口令牌（`mToken`） | `mContextType` | 源码锚点 |
| --- | --- | --- | --- | --- | --- |
| `createSystemContext` | 系统进程启动 | 无路径占位（`android`） | `null` | `SYSTEM_OR_SYSTEM_UI` | `ContextImpl.java`:3013-3025 |
| `createAppContext` | `Application`、`Service` | 应用真实 `LoadedApk` | `null` | `NON_UI`（系统进程除外） | `ContextImpl.java`:3036-3052 |
| `createActivityContext` | `Activity` 启动 | 应用真实 `LoadedApk` | `ActivityRecord` Token | `ACTIVITY` | `ContextImpl.java`:3068-3101 |
| `createSystemUiContext` | `SystemUI` 进程 | 继承或新建 | `WindowTokenClient` | `SYSTEM_OR_SYSTEM_UI` | `ContextImpl.java`:3108-3142 |

### `Activity` 上下文的创建流程
在 `performLaunchActivity()` 中，系统依次执行：
1. 调用 `createBaseContextForActivity(r)` 向 `ActivityClient` 查询 `r.token` 关联的 `displayId`，并调用 `ContextImpl.createActivityContext()` 造出绑定特定屏幕与任务令牌的 `ContextImpl`；
2. 反射实例化 `Activity`；
3. 调用 `appContext.setOuterContext(activity)` 建立反向引用；
4. 调用 `activity.attach(...)` 绑定 `mBase`、装配 `PhoneWindow` 与 `WindowManagerImpl`，之后才回调 `Activity.onCreate()`。

*源码：`core/java/android/app/ActivityThread.java`:3952-4046、`:5860-5869`*

---

## 1.6 核心字段设计深意：`mOuterContext` 与双包名

```java
mOuterContext = this;
...
mBasePackageName = packageInfo.mPackageName;
ApplicationInfo ainfo = packageInfo.getApplicationInfo();
if (ainfo.uid == Process.SYSTEM_UID && ainfo.uid != Process.myUid()) {
    opPackageName = ActivityThread.currentPackageName();
} else {
    opPackageName = mBasePackageName;
}
mOpPackageName = overrideOpPackageName != null ? overrideOpPackageName : opPackageName;
mContentResolver = new ApplicationContentResolver(this, mainThread);
```
*源码：`core/java/android/app/ContextImpl.java`:3606-3670*

1. **为什么需要 `mOuterContext` 反向引用？**
   - `ContextImpl` 只是底层实现体，当它向上发起系统操作（如 `execStartActivity()` 传参 `getOuterContext()`，`ContextImpl.java`:1278-1280）或进行权限归因时，系统侧需要识别真正的组件身份（`Activity` / `Application` / `Service`），而不是内部的 `ContextImpl`。
   - **副作用**：`ContextWrapper.mBase` 指向 `ContextImpl`，而 `ContextImpl.mOuterContext` 又指回 `Activity`（`ContextImpl.java`:3730-3738），形成双向强引用。因此一旦任何长生命周期对象意外持有 `ContextImpl` 或页面 `View`，都将顺着 `mOuterContext` 阻止整个 `Activity` 及其视图树回收（见 [09 篇](09-Context内存泄漏本质与框架审计机制.md)）。
2. **为什么需要区分 `mBasePackageName` 与 `mOpPackageName`？**
   - `mBasePackageName` 记录上下文所属包名（`getPackageName()` 返回值）；`mOpPackageName` 用于 AppOps（应用操作权限记账系统）的调用归因。
   - 当系统组件（`SYSTEM_UID`）被跨进程加载进普通应用进程（如系统共享库运行在应用 UID 下）时，若仍上报 `"android"` 包名，AppOps 校验 `(package, uid)` 一致性将直接失败，因此构造器将其修正为当前宿主进程包名 `ActivityThread.currentPackageName()`。
3. **构造期懒初始化边界**：构造器仅装配不可变基础字段与 `ApplicationContentResolver`；主题、`PackageManager`、私有目录及 `mServiceCache` 均延迟至首次访问时创建，以控制组件冷启动开销。

---

## 1.7 面试高频追问直答

- **问：为什么不能直接 `new Activity()` 后就调用 `getSharedPreferences()`？**
  答：因为反射或手动 `new` 只执行了 Java 构造器，框架尚未调用 `attach()` 与 `attachBaseContext()`，`ContextWrapper.mBase` 仍为 `null`，任何依赖 `Context` 的调用都会抛出 `NullPointerException`。
- **问：为什么 `ContextImpl` 要做成包级私有？**
  答：防止应用层直接继承或篡改 `mToken`、`mOpPackageName`、`mPackageInfo` 等受信任的系统身份字段，确保所有上下文只能由框架工厂按安全边界统一构造。

---

[返回总目录](README.md) | [下一篇：02 ApplicationContext 与 Application 生命周期 →](02-ApplicationContext与Application生命周期.md)
