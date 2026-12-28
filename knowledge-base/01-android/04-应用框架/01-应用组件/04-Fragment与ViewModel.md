# 第 4 章　Fragment与ViewModel

[上一章](03-Activity生命周期.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-ContentProvider.md)

## 第1节　页面与视图的生命周期

**Q1: [learning] Fragment 怎样通过布局或事务加入 Activity？**

Fragment 是由 FragmentManager 管理的可复用界面或行为单元。固定内容可随布局创建，运行时变化的内容可使用事务。

1. **布局声明** → AndroidX 推荐使用 FragmentContainerView 指定 Fragment 类。容器膨胀时由 FragmentManager 创建或恢复对应实例。
2. **动态添加** → 通过宿主的 FragmentManager 开启事务，调用 add 或 replace 指定容器，再用 commit 提交。重建后先检查已有实例，避免重复添加。
3. **返回栈** → 提交前调用 addToBackStack 可记录本次操作，弹栈时反向执行。未加入返回栈的替换不自动保留前一页面。

**Q2: [learning] Activity 与 Fragment 怎样传递参数、结果和共享状态？**

按数据的有效期选择通道，避免重建后仍依赖旧宿主引用。

1. **创建参数** → 加入 FragmentManager 前写入 arguments，用于页面标识等小型参数，重建时由框架恢复。
2. **一次性结果** → 在同一 FragmentManager 上用相同请求键注册 Fragment Result 监听并发送结果。接收方活跃时交付，不适合保存连续业务状态。
3. **共享状态** → 多个页面可使用同一 Activity 或导航图作用域的 ViewModel。更新 Fragment 视图时，观察者仍绑定视图生命周期。

**Q3: [learning] Fragment 的视图观察者为什么应绑定 viewLifecycleOwner？**

Fragment 实例可比当前视图活得更久。例如替换操作加入返回栈后，旧实例可能保留，但旧视图已销毁。

1. **onCreateView** → 创建本轮视图，返回的根视图决定是否存在视图生命周期。
2. **onViewCreated** → 初始化控件并用 viewLifecycleOwner 观察界面状态，避免旧观察者在下次创建视图时重复更新。
3. **onDestroyView** → 移除视图回调并清空绑定引用。实例级任务可继续保存数据，但不能再写旧视图。

## 第2节　事务与状态共享

**Q4: [learning] 切换 Fragment 的方式如何影响状态与内存？**

三种方式在视图保留、Fragment 实例保留和回退语义上不同，选型应看返回时是否要保留现有 View 树，以及可接受的内存成本。

1. `show()` / `hide()`：只改变已添加 Fragment View 的可见性，不触发 Fragment 生命周期回调。页面切换快且状态保留，但隐藏页的 View 树通常仍占内存。
2. `replace()`：移除容器中的旧 Fragment 并加入新实例。不加入回退栈时，旧 Fragment 会按移除路径销毁。加入回退栈时，旧视图销毁而实例状态可随 back stack 保留，弹栈时再恢复。
3. ViewPager2 + `FragmentStateAdapter`：Adapter 管理 Fragment 实例与保存状态。离当前页面较远的项可被销毁并保存状态，回到该项时再创建 Fragment。近邻页面的保留受 offscreen page limit 和 RecyclerView 回收行为影响，不能断言所有离屏页都立即销毁 View。
4. **选择**：高频平级切换可用 `show/hide`（接受多份 View 常驻）或 ViewPager2。需要明确导航返回语义时使用 `replace` 与 back stack。切回来状态缺失时，检查是否错误销毁了本应保留的视图或业务状态。

**Q5: [learning] 保存状态后提交 Fragment 事务为何会失败？**

FragmentManager 已保存状态时，新事务无法进入原快照。为避免恢复后界面与操作记录不一致，普通提交可能抛出 IllegalStateException。

1. **commit** → 异步加入主线程队列，支持返回栈。
2. **commitNow** → 同步推进事务，不允许加入返回栈，也不能绕过已保存状态检查。
3. **commitAllowingStateLoss** → 允许已保存状态后提交，但恢复时可能丢失这次变更，只适用于可丢弃的界面变化。

异步结果到达时检查宿主生命周期与 isStateSaved。必要时先保存业务状态，等宿主重新活跃再更新页面。

**Q6: [learning] 共享 ViewModel 时谁负责观察视图状态？**

ViewModel 的 `ViewModelStoreOwner` 决定数据实例存活与共享范围，观察者的 LifecycleOwner 决定何时接收更新。两者应分别选择，不能把数据共享范围误当成 View 生命周期。

1. **Fragment 作用域**：`viewModels()` / `by viewModels()` 以 Fragment 为 owner。实例随该 Fragment 的 ViewModelStore 清理而清除，不会因为单次 `onDestroyView()` 自动清除。
2. **Activity 作用域**：`activityViewModels()` 使用宿主 Activity 作为 owner，适合多个 Fragment 共享。Activity 被永久销毁并清理 ViewModelStore 后，实例才清除。
3. **导航图作用域**：`navGraphViewModels()` 以导航图对应的 back stack entry 为 owner。图对应的回退栈 entry 移除后清理实例。
4. **观察视图状态**：只要观察结果会更新 Fragment 的 View，就绑定 `viewLifecycleOwner`。视图重建后，新 owner 重新观察共享 ViewModel。不要把观察者绑在 Fragment 实例生命周期上。
5. **避免泄漏**：ViewModel 不持有 Fragment、Activity、View 或 ViewBinding 引用。ViewModel 可能比单个视图活得更久，直接引用会把已销毁的视图树留在内存中。

保留 Fragment 实例并反复重建其 View。每次只应有当前视图接收一次更新，旧绑定应随 onDestroyView 释放。
