# Android Context 机制与内存泄漏

> Context 三层类型体系（Context、ContextImpl、ContextWrapper）与创建装配链、Application 与四大组件 Context 协作、SystemServiceRegistry 与派生 Context、Context 内存泄漏本质与 ART GC Root 链路、框架兜底审计与系统服务隐蔽泄漏、经典与现代泄漏场景（协程、Fragment ViewBinding、动画、Binder Stub、Toast、WebView、车机 CarService）及 LeakCanary / StrictMode / HPROF 定位防御。参考深读资料见 `docs/others/framework/AndroidContext/`。窗口对象与 WMS 层级细节见 `05-窗口与输入/01-WMS/01-Window层级.md`，资源加载细节见 `04-应用框架/05-资源与主题/01-资源与主题.md`，通用堆内存指标与 OOM 排查见 `08-性能与诊断/01-应用性能/04-内存分配.md`。

**Q1: [learning] Context 解决了什么问题？**

Context 是 Android 应用组件访问运行时环境的抽象能力入口，也是连接应用代码与系统服务（AMS / WMS / PMS / 资源系统 / 私有存储）的统一门面。

提供两个方向的能力：

1. 向下读取环境状态：读取 APK 资源（getResources()、getAssets()）、获取类加载器与包信息（getClassLoader()、getPackageManager()）、定位私有存储目录（getFilesDir()、getSharedPreferences()）。
2. 向上发起系统操作：启动组件（startActivity()、startService()、bindService()）、发送与注册广播（sendBroadcast()、registerReceiver()）、获取系统服务代理（getSystemService()）。


Context 是组件运行环境的抽象：资源在哪、存储路径、屏幕与主题、身份令牌这些信息不属于组件业务逻辑，而属于它所处的运行环境；Android 把这份环境装成一个对象，组件持 Context 引用，向下读环境、向上发起组件操作。

1. **组件需要知道什么**：界面资源在哪个 APK、密度/语言/主题、窗口挂哪块屏；私有目录与 SharedPreferences 路径；以谁的身份向 system_server 发请求、挂哪个任务栈。
2. **两个方向**：向下读环境（资源、类加载器、包信息、存储路径），向上做操作（启动组件、注册接收器、绑定服务）；全部抽象方法归入这两向。
3. **为什么不由组件自持**：环境由系统在组件创建前装配（Application 在进程绑定阶段、Activity 在 performLaunchActivity、Service 在 handleCreateService），组件代码执行时 Context 已备好。

依据：frameworks/base/core/java/android/content/Context.java:109-120（类注释）；《Android Context》01 篇 §1.1。

**Q2: [learning] Context 机制如何运转？**

Android 应用无法直接实例化可用的 Context，所有组件拿到的上下文均由框架在进程初始化或组件创建阶段装配完成。

Context 机制的规则：组件不直接持有运行环境，而是持一个 Context 引用，一切环境读取与组件操作经它转发；实例由系统在组件创建前造好，执行时沿 mBase 逐层委托到 ContextImpl。

1. **谁在什么时机设置**：Application 的 Context 由 LoadedApk.makeApplication 在进程绑定阶段创建；Activity 的由 performLaunchActivity 里 createBaseContextForActivity 创建；Service 的在 handleCreateService 创建——都早于组件代码执行。
2. **代码里怎么执行**：组件继承 ContextWrapper，内持 mBase 指向 ContextImpl，调用沿 mBase 委托；mBase 只能设一次（attachBaseContext 时已非 null 即抛 IllegalStateException）。
3. **生效的后果**：组件无需知道资源路径、binder 句柄、任务栈令牌从何而来，Context 替它备好。
4. **不生效的后果**：attachBaseContext 之前调任何 Context 方法时 mBase 为 null，直接 NullPointerException——所以 Application 子类构造器里不能调 getSharedPreferences。

依据：frameworks/base/core/java/android/content/ContextWrapper.java:103-108；《Android Context》01 篇 §1.3。

**Q3: [learning] Context 体系架构是什么？**

Context 类型体系三层：Context 定契约（133 个抽象方法＋常量，不存状态）、ContextImpl 出实现（包级私有唯一实现，持全部真实状态）、ContextWrapper 供扩展（装饰基类，持 mBase 默认全转发、覆写即特化）。

1. **继承树**：

    ```text
    Context（抽象契约）
    ├── ContextImpl（包级私有唯一实现）
    └── ContextWrapper（装饰基类）
        ├── Application
        ├── Service
        ├── ContextThemeWrapper → Activity
        └── ReceiverRestrictedContext（包级私有）
    ```

![图片](../../../_assets/Context-%E4%BD%93%E7%B3%BB%E6%9E%B6%E6%9E%84%E6%98%AF%E4%BB%80%E4%B9%88-6d3afb08be44431697cffed9615837d10cd8b26aceb13be2d55b451fd97c1a64.png)

2. **Activity 为什么多一层**：ContextThemeWrapper 覆写 getResources/getTheme/setTheme/getSystemService，把主题与布局加载器从 base 隔离；Application/Service 不需独立主题，直接继承 ContextWrapper。
3. **Receiver/Provider 不在树上**：BroadcastReceiver 是普通抽象类、ContentProvider 实现接口；Context 以参数传入（onReceive 首参／getContext()），恰好实现能力限制（如 Receiver 不允许 bindService）。
4. **沿包装链下钻**：getImpl 循环沿 ContextWrapper.getBaseContext 下钻到链底 ContextImpl；链可多层（Dialog 的 ContextThemeWrapper→Activity→ContextImpl）。
5. **双向引用**：ContextImpl.mOuterContext 反向指向组件（setOuterContext），供系统侧识别调用者（execStartActivity 首参）；它与 mBase 构成的双向引用也是泄漏放大链。

依据：frameworks/base/core/java/android/app/ContextImpl.java:223、408-415；core/java/android/content/ContextWrapper.java:65-73；core/java/android/app/Application.java:57、Activity.java:752；《Android Context》00 篇 §0.1–0.3、01 篇 §1.2。
