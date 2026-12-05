# Fragment、ViewModel 与页面架构

> 合并 Fragment/ViewModel 与 MVP 架构模式。

## 第一章 Fragment 与 ViewModel

**Q1: [learning] Fragment 是什么，静态添加与动态添加各怎样把 Fragment 装入 Activity？**

Fragment 是可嵌入 Activity 的模块化 UI 片段，不能独立存在，生命周期受宿主 Activity 制约。它把界面拆成可独立定义布局与行为、可复用的部分，便于在大屏上组合多窗格、在不同屏幕尺寸间复用。装入 Activity 有静态声明和动态事务两种方式：

1. **静态添加**：在 Activity 布局里用 `<fragment>` 标签，`android:name` 必须写 Fragment 类的全限定名。系统在 inflate 布局时创建该 Fragment，并把它 onCreateView 返回的视图挂到标签所在位置，适合固定不变的面板。
2. **动态添加**：按五步执行——创建 Fragment 实例 → 用 getSupportFragmentManager 取得 FragmentManager → beginTransaction 开启事务 → 用 add 或 replace 指定容器 id 与 Fragment → commit 提交。容器通常是一个 FrameLayout，运行时可据此替换不同 Fragment。
3. **事务语义**：FragmentTransaction 把一组 add、remove、replace 操作封装成一个执行单元，提交后按指定顺序更新 Fragment 状态。replace 等于先移除容器内旧 Fragment 再加入新实例。
4. **返回栈**：提交前调用 addToBackStack(name) 把这次事务入栈，按返回键会回退到上一个 Fragment 状态而不是直接结束 Activity。name 可传 null（系统自动分配标识），也可传字符串便于调试或按名弹栈。

**Q2: [learning] Fragment 与 Activity 怎样互相取得实例并传递数据？**

双方可经 FragmentManager 或 getActivity 取得对方实例；传数据按方向选方案——Activity 向 Fragment 用 arguments Bundle，Fragment 向 Activity 用回调接口或观察者数据：

1. **取得实例**：Activity 用 getSupportFragmentManager().findFragmentById(id) 拿到 Fragment；Fragment 用 getActivity() 拿到宿主 Activity，需要 Context 时也可用它。
2. **Activity 向 Fragment 传 Bundle**：创建 Fragment 后 setArguments(Bundle) 放入数据，Fragment 在 onCreate 或 onCreateView 用 getArguments 读取。arguments 随 Fragment 保存状态，重建后仍可取回，因此优于给 Fragment 加字段或用带参构造传参（系统重建要求空构造）。
3. **Fragment 向 Activity 传接口回调**：Fragment 定义回调接口并持有引用，Activity 实现该接口并在创建 Fragment 时注入；Fragment 在按钮点击等事件时调用接口方法，把数据交回 Activity。
4. **观察者方案**：也可用 LiveData、EventBus 等观察者机制解耦双向通信，本质是发布-订阅，适合一对多或跨页面通知。

**Q3: [learning] Fragment 的实例生命周期与视图生命周期为什么分成两段？onCreateView 与 onViewCreated 的职责应怎样划分？**

Fragment 与 Activity 的关键差异是“实例存活”与“视图存在”属于两个独立区间：完整回调序列为 onAttach → onCreate → onCreateView → onViewCreated → onViewStateRestored → onStart → onResume → onPause → onStop → onDestroyView → onDestroy → onDetach，其中视图只在 onCreateView 创建、在 onDestroyView 销毁，而实例可以活得比视图久——返回栈回退、ViewPager 换页、放入 back stack 后被系统回收视图等场景都只走 onDestroyView 而不销毁实例。一切 View 相关工作都要以这个两段式为准：

1. **onCreateView**：只负责构建并返回视图层次。把数据加载、监听注册等逻辑塞进这里，会在“视图刚创建、尚未完成绑定”的时点执行复杂 UI 操作，是空指针与状态不生效的常见来源。
2. **onViewCreated**：视图已完整构建，是 findViewById、绑定点击事件、初始化列表和开始观察数据的正确位置。
3. **onDestroyView**：解除对视图及其内部对象的引用（清空 binding、移除回调）。跨越视图销毁持有旧视图引用，是 Fragment 内存泄漏的主要来源，因为宿主实例可能被容器复用而重建视图。

观察数据的边界随之确定：订阅应挂在视图生命周期的所有者（viewLifecycleOwner）上，而不是实例的生命周期所有者——挂在实例上的观察在视图销毁后仍会回调，更新的是一个已不存在的视图。

**Q4: [learning] Fragment 返回后旧 View 仍被观察者更新，视图生命周期该怎么绑定？**

Fragment 实例可能比它创建的 View 树活得更久，因此视图观察者必须绑定到 `viewLifecycleOwner`，并在视图销毁时解除直接的 View 引用。将观察者绑定到 Fragment 自身会让旧视图在 `onDestroyView()` 后继续被引用。

1. **生命周期边界**：AndroidX Fragment 1.2.0 起提供独立的视图生命周期。常见显示路径包含 `onAttach()`、`onCreate()`、`onCreateView()`、`onViewCreated()`、`onStart()` 和 `onResume()`。退出时视图先在 `onDestroyView()` 销毁，Fragment 实例可能随后才 `onDestroy()`、`onDetach()`。
2. **视图初始化**：在 `onViewCreated()` 绑定 View、初始化仅属于视图的观察者。观察 LiveData 等生命周期数据时使用 `getViewLifecycleOwner()`。
3. **清理旧引用**：在 `onDestroyView()` 清空 ViewBinding 和其他 View 引用。视图重建后重新绑定新 View，避免旧观察者泄漏并让新视图收不到数据更新。

回退栈和 ViewPager2 等场景可能保留 Fragment 实例而销毁 View。具体回调取决于导航和宿主状态，不应把示例顺序当成每条路径都必须完整经过的固定序列。

**Q5: [learning] 切换 Fragment 页面后状态与内存表现不同，show/hide、replace、ViewPager2 有什么差别？**

三种方式在视图保留、Fragment 实例保留和回退语义上不同，选型应看返回时是否要保留现有 View 树，以及可接受的内存成本。

1. `show()` / `hide()`：只改变已添加 Fragment View 的可见性，不触发 Fragment 生命周期回调。页面切换快且状态保留，但隐藏页的 View 树通常仍占内存。
2. `replace()`：移除容器中的旧 Fragment 并加入新实例。不加入回退栈时，旧 Fragment 会按移除路径销毁。加入回退栈时，旧视图销毁而实例状态可随 back stack 保留，弹栈时再恢复。
3. ViewPager2 + `FragmentStateAdapter`：Adapter 管理 Fragment 实例与保存状态。离当前页面较远的项可被销毁并保存状态，回到该项时再创建 Fragment。近邻页面的保留受 offscreen page limit 和 RecyclerView 回收行为影响，不能断言所有离屏页都立即销毁 View。
4. **选择**：高频平级切换可用 `show/hide`（接受多份 View 常驻）或 ViewPager2。需要明确导航返回语义时使用 `replace` 与 back stack。切回来状态缺失时，检查是否错误销毁了本应保留的视图或业务状态。

**Q6: [learning] 网络回调在 onSaveInstanceState() 后提交 Fragment 事务导致崩溃，三个 commit 方法有何边界？**

`commit()` 异步排队执行，`commitNow()` 在当前调用点同步执行，`commitAllowingStateLoss()` 允许在状态已保存后提交但可能让界面状态在恢复时丢失。网络回调不应通过 allowing-state-loss 来掩盖生命周期竞态。

1. `commit()`：将事务安排到主线程执行，支持加入 back stack。FragmentManager 已保存宿主状态后仍调用，通常抛出 `IllegalStateException`，因为新事务不在已保存快照中。
2. `commitNow()`：在当前调用点同步执行事务，方法返回前完成相应 Fragment 生命周期推进。不能对已调用 `addToBackStack()` 的事务使用，因为同步执行无法按异步回退栈事务保存。
3. `commitAllowingStateLoss()`：语义接近异步 `commit()`，但允许状态已保存后执行。若 Activity 随后按旧快照恢复，这次 UI 事务可能丢失，因此只适用于丢失该 UI 变化可接受的场景。
4. **回调处理**：网络结果返回时先确认宿主与当前视图仍处于允许事务的生命周期状态，再提交必要变更。使用该方法的理由是避免把异步竞态误当作可忽略的状态差异。

`onSaveInstanceState()` 之后 FragmentManager 可能已禁止普通事务。具体异常时点与生命周期实现应按 AndroidX 版本核对。

**Q7: [learning] 共享 ViewModel 后页面重建却不刷新或旧 View 泄漏，作用域与观察者应绑定谁？**

ViewModel 的 `ViewModelStoreOwner` 决定数据实例存活与共享范围，观察者的 LifecycleOwner 决定何时接收更新。两者应分别选择，不能把数据共享范围误当成 View 生命周期。

1. **Fragment 作用域**：`viewModels()` / `by viewModels()` 以 Fragment 为 owner。实例随该 Fragment 的 ViewModelStore 清理而清除，不会因为单次 `onDestroyView()` 自动清除。
2. **Activity 作用域**：`activityViewModels()` 使用宿主 Activity 作为 owner，适合多个 Fragment 共享。Activity 被永久销毁并清理 ViewModelStore 后，实例才清除。
3. **导航图作用域**：`navGraphViewModels()` 以导航图对应的 back stack entry 为 owner。图对应的回退栈 entry 移除后清理实例。
4. **观察视图状态**：只要观察结果会更新 Fragment 的 View，就绑定 `viewLifecycleOwner`。视图重建后，新 owner 重新观察共享 ViewModel。不要把观察者绑在 Fragment 实例生命周期上。
5. **避免泄漏**：ViewModel 不持有 Fragment、Activity、View 或 ViewBinding 引用。ViewModel 可能比单个视图活得更久，直接引用会把已销毁的视图树留在内存中。

## 第二章 MVP 架构

**Q8: [learning] Android MVP 中 Model、View 和 Presenter 各自负责什么？**

MVP 按职责拆分界面、业务协调和数据操作：View 展示界面并转发动作，Presenter 协调页面流程，Model 提供业务数据与操作。Presenter 通过 View 接口呈现状态，因此业务流程不必依赖具体 Activity 或 Fragment。

三部分的职责边界如下：

1. **View：**展示界面并转发用户动作，不承载跨页面复用的业务规则。
2. **Presenter：**接收 View 转发的动作，协调业务流程并把结果整理为界面状态。它依赖 View 契约，不直接查找或持有具体控件。
3. **Model：**提供业务数据与数据操作。较大的业务逻辑可再由用例或 Repository 承接，避免 Presenter 成为新的“全能类”。

**Q9: [learning] MVP 中 Presenter 如何通过接口解耦 View 与 Model？**

页面用 View 接口约定渲染能力，用 Presenter 接口约定页面动作。Activity 或 Fragment 实现 View 接口并将用户事件交给 Presenter。Presenter 调用数据层，再通过 View 契约呈现结果。

实现时按调用方向划分接口：

1. **View 契约：**只声明页面需要的读取、渲染和交互结果方法，不复制整套 Activity API。
2. **Presenter 契约：**只暴露页面动作入口，例如提交、刷新或重试。
3. **Presenter 实现：**依赖数据层接口，处理动作并通过 View 接口发布结果。
4. **测试替身：**用假 View 和假数据源实现这些接口，即可单独验证 Presenter 的输入、数据调用和结果分支。

这样，页面仍可使用 Android 控件展示界面，但 Presenter 不需要知道具体 View 类或 Retrofit 实现。

**Q10: [learning] 多个 UI 模块应共用一个 Presenter，还是拆成多个 MVP 组合？**

按共享的业务状态和用例拆分，而不是按控件数量机械拆分。共享同一页面状态且需要紧密协作的控件可以由页面 Presenter 统一协调，生命周期或业务状态独立的区域则适合拆成可单独测试的组件或 Presenter。

常见组织方式有两个判断维度：

1. **状态边界：**多个区域若必须共同更新同一页面状态，可由同一页面 Presenter 协调。独立状态不应为了减少类数量而强行合并。
2. **生命周期边界：**生命周期独立的区域应能独立订阅、取消和测试，不要依赖页面整体的隐式时序。
3. **目录边界：**可以按 feature 或页面组织，将 Contract、Presenter、View 和该功能的数据入口放在相邻位置。统一包结构提高可发现性，但不是所有项目必须采用的固定模板。

**Q11: [learning] 登录模块的 MVP 契约怎样表达输入和结果？**

登录页面的 View 提供读取用户名和密码以及呈现结果的能力。Presenter 接收提交动作、校验输入并调用登录用例，再把结果转换成 View 能显示的状态。

登录契约可以按输入、动作和结果组织：

1. **输入：**View 暴露用户名和密码读取入口。密码不得写入日志或长期保存在 Presenter 字段中。
2. **动作：**Presenter 接收提交请求，完成必要的输入校验，再调用登录用例。
3. **结果：**View 提供加载状态、登录成功、验证失败和网络错误等呈现方法。
4. **依赖：**Presenter 依赖登录用例或数据接口，不直接依赖特定 Retrofit 实现。测试可用假数据源覆盖成功、失败和空输入路径。

**Q12: [learning] MVP 如何在页面销毁时解除 View 引用并收尾异步任务？**

Presenter 应在 View 可用期间接收与发布页面状态，解绑时释放 View 引用与视图拥有的异步任务。若长寿命仓库、单例或未完成任务仍持有 Presenter，未解除的间接引用可能留住整个 Activity 或 Fragment 视图树。

1. **Activity：**在 onDestroy 解除 View 绑定，并取消随 Activity 实例结束的任务。
2. **Fragment：**在 onViewCreated 建立绑定，在 onDestroyView 解除。只服务旧视图的观察与任务随视图一起结束。Fragment 实例拥有的工作可延续至 onDestroy，重建后的视图从当前状态恢复。
3. **数据与任务所有权：**数据层执行 I/O，通过回调、流或挂起函数返回结果。Presenter 只向当前绑定的 View 发布。应跨页面或进程持续的业务操作交给相应 owner，由页面取消观察。
4. **清理方式：**RxJava 可用 CompositeDisposable 管理视图订阅，协程可使用归属明确的 CoroutineScope。显式解绑仍然负责清理回调和 View 引用。弱引用的回收时机不确定，无法表达页面是否仍允许更新。

Fragment 的视图与实例生命周期见 [Fragment 与 ViewModel](04-Fragment与页面架构.md) Q3、Q4。

**Q13: [learning] MVP 是否更容易单元测试？BaseActivity 和 BasePresenter 有什么取舍？**

当 Presenter 依赖接口而不依赖 Android View 实现时，可以在普通 JVM 测试中注入假数据源和假 View，验证“输入动作—数据调用—状态呈现”链路：用 Mockito 之类框架 mock View 接口、stub 数据层返回值，再验证登录成功路径调用了 showSuccess()、失败路径调用了 showError()。测试性来自清晰的依赖边界，不是来自 MVP 这个名称。

是否抽基类取决于共享规则是否稳定：

1. **适合抽基类：**多个模块确实共享稳定的生命周期或辅助逻辑，且基类不会隐藏页面差异。
2. **不适合抽基类：**重复较少、页面变化快或抽象会增加继承耦合时，基类会使行为难以发现和修改。
3. **组合替代：**变化快或职责窄的共享行为，可组合小型协作者，通常比增加继承层级更容易维护。
