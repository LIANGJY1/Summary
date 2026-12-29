# 第 1 篇　应用组件

6 章、76 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

## 本篇章节

- [第 1 章　四大组件](01-四大组件.md)（12 题）　组件与启动入口、服务启动与绑定、广播注册与投递范围、数据共享
- [第 2 章　Context](02-Context.md)（9 题）　运行环境与职责、上下文类型与作用域、包加载与服务缓存
- [第 3 章　Activity生命周期](03-Activity生命周期.md)（25 题）　可见性与页面切换、窗口挂接与首帧、切换、重建与实例替换、实例状态与视图恢复、AndroidX 宿主与状态恢复、系统栏与返回、AndroidX 结果回调与生命周期
- [第 4 章　Fragment与ViewModel](04-Fragment与ViewModel.md)（13 题）　页面创建、结果与视图生命周期、事务与状态共享、实例复用与状态恢复
- [第 5 章　ContentProvider](05-ContentProvider.md)（12 题）　安装与发现、引用与跨进程读取、批处理与等待边界、变更通知与重新查询
- [第 6 章　PendingIntent](06-PendingIntent.md)（5 题）　创建者与操作身份、参数更新与过期操作

## 逐题目录

### [第 1 章　四大组件](01-四大组件.md)

#### 1.1　组件与启动入口

- [Q1　应用组件是什么？](01-四大组件.md#第1节　组件与启动入口)
- [Q2　Android 四大组件分别承担什么职责？](01-四大组件.md#第1节　组件与启动入口)
- [Q3　首次启动 Activity 时，系统调度和应用回调怎样衔接？](01-四大组件.md#第1节　组件与启动入口)

#### 1.2　服务启动与绑定

- [Q4　Service 的 started 和 bound 状态如何共同决定存活？](01-四大组件.md#第2节　服务启动与绑定)
- [Q5　bindService 成功后何时能调用服务？](01-四大组件.md#第2节　服务启动与绑定)
- [Q6　两个应用之间启动或绑定指定的 Service 时，组件名、包可见性和权限分别检查什么？](01-四大组件.md#第2节　服务启动与绑定)
- [Q7　前台服务如何按时完成晋升？](01-四大组件.md#第2节　服务启动与绑定)
- [Q8　Service 添加悬浮窗时如何选择窗口类型？](01-四大组件.md#第2节　服务启动与绑定)

#### 1.3　广播注册与投递范围

- [Q9　BroadcastReceiver 的注册方式怎样影响接收与处理？](01-四大组件.md#第3节　广播注册与投递范围)
- [Q10　明明注册过接收器，注销时为何提示未注册？](01-四大组件.md#第3节　广播注册与投递范围)
- [Q11　自定义跨应用广播中，指定目标包和在收发两端要求权限分别限制谁？](01-四大组件.md#第3节　广播注册与投递范围)

#### 1.4　数据共享

- [Q12　ContentProvider 如何完成跨进程数据访问？](01-四大组件.md#第4节　数据共享)

### [第 2 章　Context](02-Context.md)

#### 2.1　运行环境与职责

- [Q1　Context 是什么？](02-Context.md#第1节　运行环境与职责)
- [Q2　应用的运行时环境怎么理解？](02-Context.md#第1节　运行环境与职责)
- [Q3　什么时候应使用 Activity 的 Context？](02-Context.md#第1节　运行环境与职责)

#### 2.2　上下文类型与作用域

- [Q4　ContextWrapper 如何把调用交给 ContextImpl？](02-Context.md#第2节　上下文类型与作用域)
- [Q5　Application 构造时为何还没有基础 Context？](02-Context.md#第2节　上下文类型与作用域)

#### 2.3　包加载与服务缓存

- [Q6　LoadedApk 已存在，为什么 Application 还没初始化？](02-Context.md#第3节　包加载与服务缓存)
- [Q7　Application 和 Activity 的实例究竟由谁创建？](02-Context.md#第3节　包加载与服务缓存)
- [Q8　两个 Context 调用 getSystemService 会得到同一对象吗？](02-Context.md#第3节　包加载与服务缓存)
- [Q9　两个线程首次获取同一系统服务时，谁负责初始化？](02-Context.md#第3节　包加载与服务缓存)

### [第 3 章　Activity生命周期](03-Activity生命周期.md)

#### 3.1　可见性与页面切换

- [Q1　Activity 从创建到前后台切换时，常见生命周期回调顺序是什么？](03-Activity生命周期.md#第1节　可见性与页面切换)
- [Q2　一次恢复事务为何能触发多个生命周期回调？](03-Activity生命周期.md#第1节　可见性与页面切换)
- [Q3　可见性、恢复状态与窗口焦点分别适合管理什么？](03-Activity生命周期.md#第1节　可见性与页面切换)
- [Q4　从 A 启动 B 时，A 的 onPause 为什么可能拖慢 B？](03-Activity生命周期.md#第1节　可见性与页面切换)

#### 3.2　窗口挂接与首帧

- [Q5　setContentView 后应用内容为什么不直接成为窗口根 View？](03-Activity生命周期.md#第2节　窗口挂接与首帧)
- [Q6　在 onCreate 里读取根 View 宽高得到 0，应该等到哪个时机？](03-Activity生命周期.md#第2节　窗口挂接与首帧)
- [Q7　为什么 onResume 返回时首帧还可能没出现？](03-Activity生命周期.md#第2节　窗口挂接与首帧)
- [Q8　Android 的 StartingWindow 是什么，什么时候显示与移除？](03-Activity生命周期.md#第2节　窗口挂接与首帧)
- [Q9　启动遮罩能否在窗口获焦时移除？](03-Activity生命周期.md#第2节　窗口挂接与首帧)
- [Q10　首帧很快但页面仍是骨架，reportFullyDrawn 能说明什么？](03-Activity生命周期.md#第2节　窗口挂接与首帧)

#### 3.3　切换、重建与实例替换

- [Q11　Activity 切换时短暂看到前后两个页面，窗口动画期间发生了什么？](03-Activity生命周期.md#第3节　切换、重建与实例替换)
- [Q12　Activity 生命周期回调里哪些时序操作容易造成白屏、旧界面更新或闪烁？](03-Activity生命周期.md#第3节　切换、重建与实例替换)
- [Q13　配置重建时，ActivityThread 如何替换旧 Activity？](03-Activity生命周期.md#第3节　切换、重建与实例替换)

#### 3.4　实例状态与视图恢复

- [Q14　哪些页面字段需要显式写入实例状态？](03-Activity生命周期.md#第4节　实例状态与视图恢复)
- [Q15　Activity 的实例状态保存与恢复分别发生在什么时候？](03-Activity生命周期.md#第4节　实例状态与视图恢复)
- [Q16　系统如何保存和恢复 View 层次状态？](03-Activity生命周期.md#第4节　实例状态与视图恢复)

#### 3.5　AndroidX 宿主与状态恢复

- [Q17　ComponentActivity 怎样向子组件提供生命周期和状态管理能力？](03-Activity生命周期.md#第5节　AndroidX 宿主与状态恢复)
- [Q18　重建后 SavedStateRegistry 如何把状态交还给组件？](03-Activity生命周期.md#第5节　AndroidX 宿主与状态恢复)

#### 3.6　系统栏与返回

- [Q19　enableEdgeToEdge 怎样兼容不同 Android 版本的系统栏？](03-Activity生命周期.md#第6节　系统栏与返回)
- [Q20　OnBackPressedDispatcher 怎样决定谁处理返回？](03-Activity生命周期.md#第6节　系统栏与返回)

#### 3.7　AndroidX 结果回调与生命周期

- [Q21　Activity Result 在页面重建后怎样找到对应回调？](03-Activity生命周期.md#第7节　AndroidX 结果回调与生命周期)
- [Q22　Activity 的生命周期怎样转换成 Lifecycle 事件？](03-Activity生命周期.md#第7节　AndroidX 结果回调与生命周期)
- [Q23　LifecycleRegistry 怎样让多个观察者的状态一致？](03-Activity生命周期.md#第7节　AndroidX 结果回调与生命周期)
- [Q24　中途添加的生命周期观察者为什么能立即收到事件？](03-Activity生命周期.md#第7节　AndroidX 结果回调与生命周期)
- [Q25　removeObserver 为什么不派发 ON_DESTROY？](03-Activity生命周期.md#第7节　AndroidX 结果回调与生命周期)

### [第 4 章　Fragment与ViewModel](04-Fragment与ViewModel.md)

#### 4.1　页面创建、结果与视图生命周期

- [Q1　Fragment 怎样通过布局或事务加入 Activity？](04-Fragment与ViewModel.md#第1节　页面创建、结果与视图生命周期)
- [Q2　首次能打开的 Fragment 为什么在页面重建时实例化失败？](04-Fragment与ViewModel.md#第1节　页面创建、结果与视图生命周期)
- [Q3　Activity 与 Fragment 怎样传递参数、结果和共享状态？](04-Fragment与ViewModel.md#第1节　页面创建、结果与视图生命周期)
- [Q4　页面尚未启动时连续发送两次 Fragment Result，会收到几次？](04-Fragment与ViewModel.md#第1节　页面创建、结果与视图生命周期)
- [Q5　Fragment 的视图观察者为什么应绑定 viewLifecycleOwner？](04-Fragment与ViewModel.md#第1节　页面创建、结果与视图生命周期)

#### 4.2　事务与状态共享

- [Q6　切换 Fragment 的方式如何影响状态与内存？](04-Fragment与ViewModel.md#第2节　事务与状态共享)
- [Q7　FragmentTransaction.commit 返回后为什么还找不到新视图？](04-Fragment与ViewModel.md#第2节　事务与状态共享)
- [Q8　保存状态后提交 Fragment 事务为何会失败？](04-Fragment与ViewModel.md#第2节　事务与状态共享)
- [Q9　共享 ViewModel 时怎样选择作用域？](04-Fragment与ViewModel.md#第2节　事务与状态共享)

#### 4.3　实例复用与状态恢复

- [Q10　同一个 Activity 内何时会得到两个同类 ViewModel？](04-Fragment与ViewModel.md#第3节　实例复用与状态恢复)
- [Q11　旋转、进程重建和结束任务后，哪些状态可以恢复？](04-Fragment与ViewModel.md#第3节　实例复用与状态恢复)
- [Q12　同一路由入栈两次，Navigation 如何区分页面状态？](04-Fragment与ViewModel.md#第3节　实例复用与状态恢复)
- [Q13　LiveData 在页面恢复时会补发所有变化吗？](04-Fragment与ViewModel.md#第3节　实例复用与状态恢复)

### [第 5 章　ContentProvider](05-ContentProvider.md)

#### 5.1　安装与发现

- [Q1　应用启动时系统如何安装 Provider？](05-ContentProvider.md#第1节　安装与发现)
- [Q2　包可见性怎样影响跨应用 ContentProvider 查找？](05-ContentProvider.md#第1节　安装与发现)
- [Q3　每次查询都要向 AMS 重新获取 Provider 吗？](05-ContentProvider.md#第1节　安装与发现)

#### 5.2　引用与跨进程读取

- [Q4　怎样选择稳定与非稳定的 ContentProviderClient？](05-ContentProvider.md#第2节　引用与跨进程读取)
- [Q5　ContentResolver.query 为什么先取非稳定引用，返回游标时再持有稳定引用？](05-ContentProvider.md#第2节　引用与跨进程读取)
- [Q6　跨进程 Cursor 移动时为什么仍可能调用 Binder？](05-ContentProvider.md#第2节　引用与跨进程读取)
- [Q7　关闭最后一个游标后，Provider 连接为什么还在？](05-ContentProvider.md#第2节　引用与跨进程读取)

#### 5.3　批处理与等待边界

- [Q8　applyBatch 能保证失败时整批回滚吗？](05-ContentProvider.md#第3节　批处理与等待边界)
- [Q9　Provider 的发布、就绪和回调超时分别从哪里开始计时？](05-ContentProvider.md#第3节　批处理与等待边界)
- [Q10　取消查询后，为什么仍可能收到结果？](05-ContentProvider.md#第3节　批处理与等待边界)

#### 5.4　变更通知与重新查询

- [Q11　数据库已更新，为什么 ContentObserver 没收到通知？](05-ContentProvider.md#第4节　变更通知与重新查询)
- [Q12　ContentObserver.onChange 可以直接当成新数据吗？](05-ContentProvider.md#第4节　变更通知与重新查询)

### [第 6 章　PendingIntent](06-PendingIntent.md)

#### 6.1　创建者与操作身份

- [Q1　通知按钮为什么能在原页面销毁后执行操作？](06-PendingIntent.md#第1节　创建者与操作身份)
- [Q2　两个通知编号不同，点击后为何打开同一条详情？](06-PendingIntent.md#第1节　创建者与操作身份)
- [Q3　怎样让两条通知分别打开各自的详情？](06-PendingIntent.md#第1节　创建者与操作身份)

#### 6.2　参数更新与过期操作

- [Q4　设置 FLAG_IMMUTABLE 后，为什么旧按钮的参数仍能变化？](06-PendingIntent.md#第2节　参数更新与过期操作)
- [Q5　撤销通知后，如何避免迟到的挂断操作命中新通话？](06-PendingIntent.md#第2节　参数更新与过期操作)
