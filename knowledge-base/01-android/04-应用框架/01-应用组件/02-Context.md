# 第 2 章　Context

[上一章](01-四大组件.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-Activity生命周期.md)

## 第1节　运行环境与职责

**Q1: [done] Context 是什么？**

Context 是 Android 提供的抽象类，组件通过它访问当前环境的资源、存储和系统服务，也用它启动或绑定组件。

Activity、Service 和 Application 都通过 ContextWrapper 继承 Context。BroadcastReceiver 从 onReceive 参数取得上下文，ContentProvider 在附加到宿主后通过 getContext 获取上下文。组件能使用 Context，不代表它本身继承了 Context。

依据为 Android 13 的 Context、ContextWrapper、BroadcastReceiver 和 ContentProvider。

**Q2: [done] 应用的运行时环境怎么理解？**

应用的运行环境决定这次操作使用哪个包、用户、显示配置和存储目录。同一进程中的两个组件可能使用不同的环境。

在 Android 13 的 ContextImpl 中，mPackageInfo 指向包的加载记录 LoadedApk，mUser 表示关联用户，mResources 提供资源，mServiceCache 缓存部分服务的客户端对象。不能按进程推断这些对象都相同。

例如主屏和副屏使用同一份应用代码，但密度可能不同。分别从两个窗口的 Context 读取显示标识和 resources.configuration.densityDpi，再对照实际布局。只比较进程号无法发现取错显示配置。

**Q3: [learning] 什么时候应使用 Activity 的 Context？**

操作依赖当前窗口的主题、显示配置或令牌时，优先使用该窗口的 Activity 或带相应主题的视图上下文。只需应用级环境的长生命周期对象可使用 applicationContext。

例如长期缓存一个使用 Activity 创建的布局加载器，可能让旧页面在重建后仍被引用。按实际显示位置获取加载器，随视图释放引用。

## 第2节　上下文类型与作用域

**Q4: [learning] ContextWrapper 如何把调用交给 ContextImpl？**

ContextWrapper 把未覆写的操作委托给基础 Context。包装可以有多层，沿 getBaseContext 查找才能确认某次调用的实际接收者。

Android 13 的 Activity 继承 ContextThemeWrapper。后者对布局加载器有自己的处理，其他服务请求可继续委托给基础上下文。排查主题不一致时，同时核对包装层和基础环境。

![Context 接口、框架实现和组件包装关系](../../../_assets/Context-%E4%BD%93%E7%B3%BB%E6%9E%B6%E6%9E%84%E6%98%AF%E4%BB%80%E4%B9%88-6d3afb08be44431697cffed9615837d10cd8b26aceb13be2d55b451fd97c1a64.png)

例如 Dialog 可使用带主题的包装上下文，沿基础上下文仍能找到宿主。ContextImpl 还可通过 mOuterContext 指向外层组件。仅有双向引用不能证明泄漏，必须找到存活对象到已销毁页面的强引用路径。

**Q5: [learning] Application 构造时为何还没有基础 Context？**

Application 等组件先构造，再由框架附加基础上下文。构造期间调用依赖 mBase 的方法，可能因尚未绑定而失败。

1. **创建** → 应用进程绑定或组件启动时，框架准备相应的 ContextImpl。
2. **附加** → Application、Activity、Service 分别在框架创建流程中完成 attachBaseContext。ContextWrapper 已有非空基础上下文时不能重复附加。
3. **委托** → 默认方法沿包装链转交给基础上下文。依赖 getSharedPreferences 等方法的初始化应放到附加完成之后。

把同一项资源读取分别放在构造阶段和完成 attachBaseContext 后，比较调用栈。若前者失败，先核对基础上下文是否已挂接。

依据为 ContextWrapper.attachBaseContext 与 ActivityThread 的组件创建逻辑。

## 第3节　包加载与服务缓存

**Q6: [learning] LoadedApk 已存在，为什么 Application 还没初始化？**

LoadedApk 表示应用包在当前进程中的加载记录，持有代码、资源和类加载相关信息。取得这份记录不要求 Application 已经执行 onCreate。

Android 13 的 ActivityThread.handleBindApplication 先取得包信息，随后通过 LoadedApk.makeApplicationInner 创建或复用 Application。首次创建时，Instrumentation.newApplication 负责实例化并附加上下文，应用的 onCreate 由后续流程调用。

例如内容提供者初始化时可以访问应用上下文，却可能读不到应用在 onCreate 中设置的字段。具体顺序见[提供者安装](05-ContentProvider.md)。

**Q7: [learning] Application 和 Activity 的实例究竟由谁创建？**

Android 13 的默认 Instrumentation 把实例化委托给目标包的 AppComponentFactory。框架随后才为新对象附加上下文并分发生命周期。

1. **应用实例**：LoadedApk.makeApplicationInner 进入 Instrumentation.newApplication，再由 instantiateApplication 创建对象。
2. **页面实例**：ActivityThread.performLaunchActivity 进入 Instrumentation.newActivity，再由 instantiateActivity 创建对象。

若自定义工厂参与依赖注入，在工厂入口、构造函数和 attachBaseContext 分别记录类名与对象身份。构造阶段已有注入对象，仍不能假定基础上下文已挂接。

**Q8: [learning] 两个 Context 调用 getSystemService 会得到同一对象吗？**

取决于包装层和服务注册时选用的缓存方式。访问同一个远端服务的两个客户端管理器也可以是不同对象。

1. **按上下文缓存**：Android 13 的 SystemServiceRegistry.CachedServiceFetcher 从 ctx.mServiceCache 取值。两个包装对象若委托给同一 ContextImpl，可以命中同一项。
2. **由获取器缓存**：StaticServiceFetcher 将实例保存在获取器中。例如 InputManager 的注册使用这种方式。
3. **包装层覆写**：ContextThemeWrapper 可为当前主题单独创建 LayoutInflater。比较实例前先确认调用是否到达基础上下文。

在同一进程分别记录两次调用的服务名、基础上下文和对象引用。引用相等只能说明这两次返回了同一对象。

首次创建同一个管理器时还要协调并发访问。若服务端是单例，是否适合跨显示共享客户端对象见 [ServiceManager](../../01-系统架构/06-Binder/10-ServiceManager.md)。

**Q9: [learning] 两个线程首次获取同一系统服务时，谁负责初始化？**

对同一个 ContextImpl 的同一缓存项，Android 13 的 CachedServiceFetcher 通过初始化状态选出一个创建线程，其他线程等待这次创建结束。

1. 在缓存锁内查找已有对象。缓存为空且状态允许初始化时，当前线程把该项标为 STATE_INITIALIZING。
2. 创建线程在锁外执行 createService，结束后回到锁内更新缓存和状态，再唤醒等待者。
3. 等待者重新检查缓存。若创建失败且仍无对象，后续获取可能再次尝试。

因此主线程停在 SystemServiceRegistry 的 wait 时，要找正在创建该项的线程，不能只查远端 Binder。依据为 SystemServiceRegistry.CachedServiceFetcher.getService。
