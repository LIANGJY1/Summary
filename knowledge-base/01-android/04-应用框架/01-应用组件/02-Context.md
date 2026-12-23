# Android Context 机制与内存泄漏

**Q1: [learning] Context 解决什么问题？**

Context 封装组件所处的运行环境，使业务代码能访问资源、存储与系统服务。选择上下文时要同时考虑展示环境和持有时长。

1. **读取环境** → 取得当前配置下的资源、主题、包信息和私有目录。加载界面时优先使用对应窗口的上下文。
2. **发起操作** → 通过上下文启动组件、绑定服务或注册接收器。应用级上下文不能替代 Activity 的窗口令牌。
3. **管理引用** → 长期对象若只需应用资源，可持有 applicationContext。若持续持有已销毁 Activity，可能连带保留整棵界面树。

**Q2: [learning] Context 体系架构是什么？**

Context 定义环境访问契约，ContextImpl 是框架常用的具体实现，ContextWrapper 通过委托与覆写扩展行为。

1. **继承树**：

    ```text
    Context（抽象契约）
    ├── ContextImpl（框架实现）
    └── ContextWrapper（装饰基类）
        ├── Application
        ├── Service
        ├── ContextThemeWrapper → Activity
        └── ReceiverRestrictedContext（包级私有）
    ```

![Context 接口、框架实现和组件包装关系](../../../_assets/Context-%E4%BD%93%E7%B3%BB%E6%9E%B6%E6%9E%84%E6%98%AF%E4%BB%80%E4%B9%88-6d3afb08be44431697cffed9615837d10cd8b26aceb13be2d55b451fd97c1a64.png)

2. **Activity 为什么多一层**：ContextThemeWrapper 覆写 getResources/getTheme/setTheme/getSystemService，把主题与布局加载器从 base 隔离。Application/Service 不需独立主题，直接继承 ContextWrapper。
3. **Receiver/Provider 不在树上**：BroadcastReceiver 是普通抽象类、ContentProvider 实现接口。Context 以参数传入（onReceive 首参／getContext()），恰好实现能力限制（如 Receiver 不允许 bindService）。
4. **沿包装链下钻**：getImpl 循环沿 ContextWrapper.getBaseContext 下钻到链底 ContextImpl。链可多层（Dialog 的 ContextThemeWrapper→Activity→ContextImpl）。
5. **双向引用**：ContextImpl.mOuterContext 反向指向组件（setOuterContext），供系统侧识别调用者（execStartActivity 首参）。双向引用本身不会导致泄漏，只有仍能从存活对象到达时才会阻止回收。

依据：frameworks/base/core/java/android/app/ContextImpl.java:223、408-415。core/java/android/content/ContextWrapper.java:65-73。core/java/android/app/Application.java:57、Activity.java:752。《Android Context》00 篇 §0.1–0.3、01 篇 §1.2。

**Q3: [learning] 为什么 Application 构造时不能直接使用基础 Context？**

Application 等组件先构造，再由框架附加基础上下文。构造期间调用依赖 mBase 的方法，可能因尚未绑定而失败。

1. **创建** → 应用进程绑定或组件启动时，框架准备相应的 ContextImpl。
2. **附加** → Application、Activity、Service 分别在框架创建流程中完成 attachBaseContext。ContextWrapper 已有非空基础上下文时不能重复附加。
3. **委托** → 默认方法沿包装链转交给基础上下文。依赖 getSharedPreferences 等方法的初始化应放到附加完成之后。

依据为 ContextWrapper.attachBaseContext 与 ActivityThread 的组件创建逻辑。
