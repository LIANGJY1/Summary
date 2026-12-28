# 第 30 章　MVP

[上一章](00-应用分层.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-应用架构.md)

## 第1节　页面与逻辑分离

**Q1: [learning] Android MVP 中 Model、View 和 Presenter 如何分工？**

MVP（Model-View-Presenter）按职责拆分界面、业务协调和数据操作：View 展示界面并转发动作，Presenter 协调页面流程，Model 提供业务数据与操作。Presenter 通过 View 接口呈现状态，因此业务流程不必依赖具体 Activity 或 Fragment。

三部分的职责边界如下：

1. **View**：展示界面并转发用户动作，不承载跨页面复用的业务规则。
2. **Presenter**：接收 View 转发的动作，协调业务流程并把结果整理为界面状态。它依赖 View 契约，不直接查找或持有具体控件。
3. **Model**：提供业务数据与数据操作。较大的业务逻辑可再由用例或 Repository 承接，避免 Presenter 成为新的“全能类”。

**Q2: [learning] MVP 中 Presenter 如何通过接口解耦 View 与 Model？**

页面用 View 接口约定渲染能力，用 Presenter 接口约定页面动作。Activity 或 Fragment 实现 View 接口并将用户事件交给 Presenter。Presenter 调用数据层，再通过 View 契约呈现结果。

实现时按调用方向划分接口：

1. **View 契约**：只声明页面需要的读取、渲染和交互结果方法，不复制整套 Activity API。
2. **Presenter 契约**：只暴露页面动作入口，例如提交、刷新或重试。
3. **Presenter 实现**：依赖数据层接口，处理动作并通过 View 接口发布结果。
4. **测试替身**：用假 View 和假数据源实现这些接口，即可单独验证 Presenter 的输入、数据调用和结果分支。

这样，页面仍可使用 Android 控件展示界面，但 Presenter 不需要知道具体 View 类或 Retrofit 实现。

**Q3: [learning] 多个界面模块何时应拆分 Presenter？**

共享同一状态并一起销毁的模块可以由同一个 Presenter 协调。能单独复用、独立加载或提前退出的模块更适合拆分。

1. **共享状态** → 搜索框、筛选栏和结果列表共同决定同一次查询，可由一个 Presenter 协调，避免多个模块互相覆盖结果。
2. **独立生命周期** → 可单独复用或移除的播放器面板若有独立订阅、重试和释放逻辑，适合单独管理。

## 第2节　登录流程与测试

**Q4: [learning] 登录模块的 MVP 契约怎样表达输入和结果？**

登录页面的 View 提供读取用户名和密码以及呈现结果的能力。Presenter 接收提交动作、校验输入并调用登录用例，再把结果转换成 View 能显示的状态。

登录契约可以按输入、动作和结果组织：

1. **输入**：View 暴露用户名和密码读取入口。密码不得写入日志或长期保存在 Presenter 字段中。
2. **动作**：Presenter 接收提交请求，完成必要的输入校验，再调用登录用例。
3. **结果**：View 提供加载状态、登录成功、验证失败和网络错误等呈现方法。
4. **依赖**：Presenter 依赖登录用例或数据接口，不直接依赖特定 Retrofit 实现。测试可用假数据源覆盖成功、失败和空输入路径。

**Q5: [learning] MVP 如何在页面销毁时解除 View 引用并收尾异步任务？**

Presenter 应在 View 可用期间接收与发布页面状态，解绑时释放 View 引用与视图拥有的异步任务。若长寿命仓库、单例或未完成任务仍持有 Presenter，未解除的间接引用可能留住整个 Activity 或 Fragment 视图树。

1. **Activity**：在 onDestroy 解除 View 绑定，并取消随 Activity 实例结束的任务。
2. **Fragment**：在 onViewCreated 建立绑定，在 onDestroyView 解除。只服务旧视图的观察与任务随视图一起结束。Fragment 实例拥有的工作可延续至 onDestroy，重建后的视图从当前状态恢复。
3. **数据与任务所有权**：数据层执行 I/O，通过回调、流或挂起函数返回结果。Presenter 只向当前绑定的 View 发布。应跨页面或进程持续的业务操作交给相应 owner，由页面取消观察。
4. **清理方式**：RxJava 可用 CompositeDisposable 管理视图订阅，协程可使用归属明确的 CoroutineScope。显式解绑仍然负责清理回调和 View 引用。弱引用的回收时机不确定，无法表达页面是否仍允许更新。

**Q6: [learning] 怎样在单元测试中验证 Presenter？**

用假 View 记录呈现结果，用可控数据源返回指定结果，独立验证动作、数据调用和状态顺序，无需启动 Activity。

1. **输入无效** → 验证显示校验错误，且没有调用登录用例。
2. **提交成功或失败** → 验证请求只发起一次，加载状态结束，并呈现对应结果。
3. **异步返回** → 先解绑 View 再完成请求，验证不会更新旧页面。
