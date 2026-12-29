# 第 4 章　Fragment与ViewModel

[上一章](03-Activity生命周期.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-ContentProvider.md)

## 第1节　页面创建、结果与视图生命周期

**Q1: [learning] Fragment 怎样通过布局或事务加入 Activity？**

Fragment 是由 FragmentManager 管理的可复用界面或行为单元。固定内容可随布局创建，运行时变化的内容可使用事务。

1. **布局声明** → AndroidX 推荐使用 FragmentContainerView 指定 Fragment 类。容器膨胀时由 FragmentManager 创建或恢复对应实例。
2. **动态添加** → 通过宿主的 FragmentManager 开启事务，调用 add 或 replace 指定容器，再用 commit 提交。重建后先检查已有实例，避免重复添加。
3. **返回栈** → 提交前调用 addToBackStack 可记录本次操作，弹栈时反向执行。未加入返回栈的替换不自动保留前一页面。

**Q2: [learning] 首次能打开的 Fragment 为什么在页面重建时实例化失败？**

首次展示可能直接使用业务创建的对象，重建时 FragmentManager 需要通过 FragmentFactory 重新实例化。默认工厂找不到可用的公开无参构造函数时，恢复就可能失败。

静态页面参数放入 arguments。必须使用带依赖的构造函数时，为负责恢复的 FragmentManager 安装自定义工厂。宿主 Activity 中要在 super.onCreate 前完成设置，避免恢复先发生。

对照直接打开和系统恢复原页面两条路径，在工厂记录目标类名与创建次数。依据为 Android Developers《Fragment manager》的 FragmentFactory 说明。

**Q3: [learning] Activity 与 Fragment 怎样传递参数、结果和共享状态？**

按数据的有效期选择通道，避免重建后仍依赖旧宿主引用。

1. **创建参数** → 加入 FragmentManager 前写入 arguments，用于页面标识等小型参数，重建时由框架恢复。
2. **一次性结果** → 在同一 FragmentManager 上用相同请求键注册 Fragment Result 监听并发送结果。接收方活跃时交付，不适合保存连续业务状态。
3. **共享状态** → 多个页面可使用同一 Activity 或导航图作用域的 ViewModel。更新 Fragment 视图时，观察者仍绑定视图生命周期。

**Q4: [learning] 页面尚未启动时连续发送两次 Fragment Result，会收到几次？**

同一个 FragmentManager 和请求键下，监听者未达到 STARTED 时只保留待交付的最新结果。若两个结果都在此期间到达，后一个会覆盖前一个。

例如选择器先返回左区再返回右区，目标页恢复活跃后收到右区。若监听者一直活跃，两次发送可分别交付。必须保留每次操作时，把记录写入独立的数据源。依据为 Android Developers《Communicate with fragments》。

**Q5: [learning] Fragment 的视图观察者为什么应绑定 viewLifecycleOwner？**

Fragment 进入返回栈后可以保留实例并销毁视图。若每次创建视图都把新的观察者绑定到 Fragment 实例，旧观察者会跟着实例存活，下次返回时可能重复更新。

在 onViewCreated 中把界面用的 LiveData 观察者绑定到 viewLifecycleOwner。本轮视图生命周期进入 DESTROYED 后，LiveData 自动移除对应观察者。下一轮视图有自己的生命周期和观察者。

手动注册的监听器和[视图绑定引用](../07-应用库/06-AppCompat与ViewBinding.md)仍需单独释放。

## 第2节　事务与状态共享

**Q6: [learning] 切换 Fragment 的方式如何影响状态与内存？**

三种方式在视图保留、Fragment 实例保留和回退语义上不同，选型应看返回时是否要保留现有 View 树，以及可接受的内存成本。

1. `show()` / `hide()`：只改变已添加 Fragment View 的可见性，不触发 Fragment 生命周期回调。页面切换快且状态保留，但隐藏页的 View 树通常仍占内存。
2. `replace()`：移除容器中的旧 Fragment 并加入新实例。不加入回退栈时，旧 Fragment 会按移除路径销毁。加入回退栈时，旧视图销毁而实例状态可随 back stack 保留，弹栈时再恢复。
3. ViewPager2 + `FragmentStateAdapter`：Adapter 管理 Fragment 实例与保存状态。离当前页面较远的项可被销毁并保存状态，回到该项时再创建 Fragment。近邻页面的保留受 offscreen page limit 和 RecyclerView 回收行为影响，不能断言所有离屏页都立即销毁 View。
4. **选择**：高频平级切换可用 `show/hide`（接受多份 View 常驻）或 ViewPager2。需要明确导航返回语义时使用 `replace` 与 back stack。切回来状态缺失时，检查是否错误销毁了本应保留的视图或业务状态。

**Q7: [learning] FragmentTransaction.commit 返回后为什么还找不到新视图？**

commit 将事务交给 FragmentManager 排队，返回时事务可能尚未执行。即使已添加 Fragment，视图是否创建仍取决于宿主状态和 Fragment 的生命周期。

在 onViewCreated 处理依赖视图的操作。若确需同步执行单个事务，可评估 commitNow，但不能将该事务加入返回栈。用 FragmentLifecycleCallbacks 对齐提交、添加与视图创建。依据为 Android Developers《Fragment transactions》。

**Q8: [learning] 保存状态后提交 Fragment 事务为何会失败？**

FragmentManager 已保存状态时，新事务无法进入原快照。为避免恢复后界面与操作记录不一致，普通提交可能抛出 IllegalStateException。

1. **commit** → 异步加入主线程队列，支持返回栈。
2. **commitNow** → 同步推进事务，不允许加入返回栈，也不能绕过已保存状态检查。
3. **commitAllowingStateLoss** → 允许已保存状态后提交，但恢复时可能丢失这次变更，只适用于可丢弃的界面变化。

异步结果到达时检查宿主生命周期与 isStateSaved。必要时先保存业务状态，等宿主重新活跃再更新页面。

**Q9: [learning] 共享 ViewModel 时怎样选择作用域？**

按状态应在何时失效选择 ViewModelStoreOwner。只有一个 Fragment 需要就选该 Fragment，同一导航流程的多个页面共享就选父导航图，整个 Activity 都需要才选 Activity。

例如左右温区页面共享车辆状态，但只在各自页面保存尚未提交的输入。把两份草稿放入没有区分温区的宿主状态会导致互相覆盖。共享数据的范围与视图观察者的生命周期要分别确定。

在 Fragment 中，viewModels() 使用自身作用域，activityViewModels() 使用宿主作用域，navGraphViewModels() 使用指定导航图的返回栈条目。ViewModel 不应持有生命周期更短的 ViewBinding。

## 第3节　实例复用与状态恢复

**Q10: [learning] 同一个 Activity 内何时会得到两个同类 ViewModel？**

ViewModelProvider 按 ViewModelStore 和键查找兼容实例。两个 Fragment 各自使用自己的存储，即使类型相同也会分别创建。共用存储但使用不同键也能保存多个实例。

排查时记录所有者、存储、键和工厂创建次数。配置变化后宿主对象可以改变，只要存储得到保留，仍可能取回原实例。依据为 AndroidX ViewModelProvider 与 ViewModelStore。

**Q11: [learning] 旋转、进程重建和结束任务后，哪些状态可以恢复？**

配置变化可保留原 ViewModel。进程死亡后必须创建新实例，只有系统恢复原任务且此前保存过相应状态时，SavedStateHandle 才能提供那份快照。主动移除任务后不能依赖它恢复页面。

例如把选中温区放入 SavedStateHandle，把用户长期偏好放入持久存储，当前温度重新订阅。比较旋转、后台进程回收后从最近任务返回、移除任务后重开三种结果。依据为 Android Developers《Saved State module for ViewModel》。

**Q12: [learning] 同一路由入栈两次，Navigation 如何区分页面状态？**

每次实际新增的返回栈条目都有自己的 NavBackStackEntry。目的地相同也可以对应不同的保存状态和 ViewModelStore。

例如先打开左区详情，再压入同一路由的右区详情。检查页面使用的是当前条目还是父导航图的条目。若误用父图作用域，两页可能写入同一份选择。返回时再核对是否启用了保存和恢复返回栈。依据为 AndroidX Navigation 的 NavBackStackEntry 与 NavController。

**Q13: [learning] LiveData 在页面恢复时会补发所有变化吗？**

不会。生命周期观察者重新活跃时，若有尚未接收的新版本，LiveData 分发当前值。中间变化不会排队逐条重放。

例如同一个观察者停止活跃后，主线程先后写入 21 和 23。恢复活跃时只需展示 23。若每条车控命令都必须跟踪，应另存带标识的操作记录。依据为 AndroidX LiveData.considerNotify 对观察者版本与当前版本的比较。
