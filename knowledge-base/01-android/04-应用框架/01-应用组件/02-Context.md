# 第 2 章　Context

[上一章](01-四大组件.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-Activity生命周期.md)

## 第1节　运行环境与职责

**Q1: [done] Context 是什么？**

Context 是应用组件访问运行时环境的统一入口：组件类本身不持有资源句柄、进程身份、私有目录和系统服务代理，这些环境能力统一收敛在 Context 里读取与发起。

1. **形态** → `android.content.Context` 是 public abstract class（Context.java:120），声明 133 个 public abstract 方法、0 个实例字段。官方 javadoc 首句仍写 "Interface to global information about an application environment"（:70-71）——历史措辞遗留，它是抽象类，不是 interface。
2. **能力两方向** → 向下读取环境状态：getResources()、getFilesDir()、getPackageManager()；向上发起系统操作：startActivity()、startService()、sendBroadcast()、getSystemService()。
3. **谁实现、你手上几个** → 唯一实现体是 android.app 包级私有的 ContextImpl，组件经 ContextWrapper 的 mBase 接上它（体系树见 Q4）；进程内 Context 数 ≈ Activity 数 + Service 数 + 1（Application），createConfigurationContext 等派生上下文另计。
4. **谁只消费不继承** → BroadcastReceiver 与 ContentProvider 不是 Context：系统以参数传入（onReceive 首参／getContext()），借参数实现能力裁剪。

依据：frameworks/base/core/java/android/content/Context.java:70-71（javadoc 首句）、:120（类声明），133 个 abstract 方法为 AAOS13_study 源码计数；数量口径见《Android Context》10 篇 §1.7。

**Q2: [done] 应用的运行时环境怎么理解？**

运行时环境是系统在进程内装配好的一组状态与能力，Context 是读取它的统一入口。

1. **环境回答六类问题** → 哪个进程、哪个 APK、以谁的身份、读哪套资源、文件写哪、能调哪些服务。
2. **载体是 ContextImpl 字段** → 进程身份 mMainThread/mPackageInfo/mUser、资源 mResources/mTheme、服务缓存 mServiceCache、窗口令牌 mToken——环境不是抽象说法，就是这张字段清单。
3. **进程级一份，组件级是差异** → LoadedApk、资源、服务缓存全进程共享；Activity 多窗口令牌与主题，两类 Context 的差别就在这里。
4. **系统装配，应用不可手改** → attachBaseContext 一次性注入；换环境只能用 createConfigurationContext 等派生 API。

依据：frameworks/base/core/java/android/app/ContextImpl.java:245、:247、:257、:273、:380；注入一次性见 ContextWrapper.java:103-108。

**Q3: [learning] Context 解决什么问题？**

Context 封装组件所处的运行环境，使业务代码能访问资源、存储与系统服务。选择上下文时要同时考虑展示环境和持有时长。

1. **读取环境** → 取得当前配置下的资源、主题、包信息和私有目录。加载界面时优先使用对应窗口的上下文。
2. **发起操作** → 通过上下文启动组件、绑定服务或注册接收器。应用级上下文不能替代 Activity 的窗口令牌。
3. **管理引用** → 长期对象若只需应用资源，可持有 applicationContext。若持续持有已销毁 Activity，可能连带保留整棵界面树。

## 第2节　上下文类型与作用域

**Q4: [learning] Context 体系架构是什么？**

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

**Q5: [learning] Application 构造时为何还没有基础 Context？**

Application 等组件先构造，再由框架附加基础上下文。构造期间调用依赖 mBase 的方法，可能因尚未绑定而失败。

1. **创建** → 应用进程绑定或组件启动时，框架准备相应的 ContextImpl。
2. **附加** → Application、Activity、Service 分别在框架创建流程中完成 attachBaseContext。ContextWrapper 已有非空基础上下文时不能重复附加。
3. **委托** → 默认方法沿包装链转交给基础上下文。依赖 getSharedPreferences 等方法的初始化应放到附加完成之后。

把同一项资源读取分别放在构造阶段和完成 attachBaseContext 后，比较调用栈。若前者失败，先核对基础上下文是否已挂接。

依据为 ContextWrapper.attachBaseContext 与 ActivityThread 的组件创建逻辑。
