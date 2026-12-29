# 应用框架

8 篇、35 章、446 题。从组件和消息循环出发，解释异步结果如何变成页面状态，并处理页面重建与进程恢复。

[从第一章开始](01-应用组件/01-四大组件.md) · [章节目录](#章节目录) · [全书目录](../README.md)

## 应用侧源码

| 现象 | 源码入口 | 阅读重点 |
|---|---|---|
| 两个页面拿到不同的 Manager | [Context](01-应用组件/02-Context.md) Q6–Q9 | 从 ContextImpl 追到 SystemServiceRegistry，区分包装对象与远端服务 |
| 切换主题后页面丢状态 | [Activity 生命周期](01-应用组件/03-Activity生命周期.md) Q13–Q18 | 从 ActivityThread 找到新旧实例的交接点，再看 SavedStateRegistry 如何按键恢复 |
| 返回页面后收到旧结果 | [Fragment 与 ViewModel](01-应用组件/04-Fragment与ViewModel.md) Q4–Q5、Q9–Q13 | 分别确认结果接收者、视图生命周期和 ViewModelStore 的所有者 |
| 主线程有消息却先绘制 | [Handler 与 Looper](02-消息与线程/01-Handler与Looper.md) Q7–Q9 → [View 绘制](03-View/01-View绘制.md) Q11–Q17 | 对照 MessageQueue 的同步屏障与 Choreographer 的帧回调顺序 |
| 重组后计时器重新开始 | [组合与状态](04-Compose/01-组合与状态.md) Q9–Q10 | 区分决定任务重启的键和执行时读取的最新回调 |
| 写入成功后列表没更新 | [ContentProvider](01-应用组件/05-ContentProvider.md) Q11–Q12 | 从 notifyChange 查到观察者，再确认新查询是否更新了界面 |

**车机练习**　切换驾驶员后，旧回调改写了新页面的温区。先按[用户会话](../07-AAOS/03-车机用户/02-初始用户与会话.md)标出切换时刻，再查[状态归约](08-应用架构/06-状态归约.md) Q4–Q5。用[属性回放](../08-性能与诊断/07-车载测试/03-属性回放.md)让旧回调晚到，验证新页面保留当前会话的值，重新订阅也不会重发控制命令。

## 本卷结构

| 篇 | 章 | 题数 | 索引 |
|---|---:|---:|---|
| [第 1 篇　应用组件](01-应用组件/README.md) | 1–6 | 76 | [逐题目录](01-应用组件/README.md#逐题目录) |
| [第 2 篇　消息与线程](02-消息与线程/README.md) | 7–10 | 67 | [逐题目录](02-消息与线程/README.md#逐题目录) |
| [第 3 篇　View](03-View/README.md) | 11–13 | 58 | [逐题目录](03-View/README.md#逐题目录) |
| [第 4 篇　Compose](04-Compose/README.md) | 14–16 | 39 | [逐题目录](04-Compose/README.md#逐题目录) |
| [第 5 篇　资源与主题](05-资源与主题/README.md) | 17–18 | 52 | [逐题目录](05-资源与主题/README.md#逐题目录) |
| [第 6 篇　Bitmap](06-Bitmap/README.md) | 19–22 | 68 | [逐题目录](06-Bitmap/README.md#逐题目录) |
| [第 7 篇　应用库](07-应用库/README.md) | 23–28 | 53 | [逐题目录](07-应用库/README.md#逐题目录) |
| [第 8 篇　应用架构](08-应用架构/README.md) | 29–35 | 33 | [逐题目录](08-应用架构/README.md#逐题目录) |

## 章节目录

### [第 1 篇　应用组件](01-应用组件/README.md)

- [第 1 章　四大组件](01-应用组件/01-四大组件.md)（12 题）
- [第 2 章　Context](01-应用组件/02-Context.md)（9 题）
- [第 3 章　Activity生命周期](01-应用组件/03-Activity生命周期.md)（25 题）
- [第 4 章　Fragment与ViewModel](01-应用组件/04-Fragment与ViewModel.md)（13 题）
- [第 5 章　ContentProvider](01-应用组件/05-ContentProvider.md)（12 题）
- [第 6 章　PendingIntent](01-应用组件/06-PendingIntent.md)（5 题）

### [第 2 篇　消息与线程](02-消息与线程/README.md)

- [第 7 章　Handler与Looper](02-消息与线程/01-Handler与Looper.md)（20 题）
- [第 8 章　异步任务](02-消息与线程/02-异步任务.md)（14 题）
- [第 9 章　线程与多进程](02-消息与线程/03-线程与多进程.md)（12 题）
- [第 10 章　远程调用与状态同步](02-消息与线程/04-远程调用与状态同步.md)（21 题）

### [第 3 篇　View](03-View/README.md)

- [第 11 章　View绘制](03-View/01-View绘制.md)（31 题）
- [第 12 章　SurfaceView与TextureView](03-View/02-SurfaceView与TextureView.md)（7 题）
- [第 13 章　界面与无障碍](03-View/03-界面与无障碍.md)（20 题）

### [第 4 篇　Compose](04-Compose/README.md)

- [第 14 章　组合与状态](04-Compose/01-组合与状态.md)（17 题）
- [第 15 章　布局与动画](04-Compose/02-布局与动画.md)（14 题）
- [第 16 章　View互操作](04-Compose/03-View互操作.md)（8 题）

### [第 5 篇　资源与主题](05-资源与主题/README.md)

- [第 17 章　资源与主题](05-资源与主题/01-资源与主题.md)（26 题）
- [第 18 章　主题适配](05-资源与主题/02-主题适配.md)（26 题）

### [第 6 篇　Bitmap](06-Bitmap/README.md)

- [第 19 章　图片格式](06-Bitmap/01-图片格式.md)（16 题）
- [第 20 章　Bitmap解码](06-Bitmap/02-Bitmap解码.md)（24 题）
- [第 21 章　图片加载](06-Bitmap/03-图片加载.md)（16 题）
- [第 22 章　图片渲染](06-Bitmap/04-图片渲染.md)（12 题）

### [第 7 篇　应用库](07-应用库/README.md)

- [第 23 章　SparseArray与注解](07-应用库/01-SparseArray与注解.md)（9 题）
- [第 24 章　Glide](07-应用库/02-Glide.md)（11 题）
- [第 25 章　RecyclerView](07-应用库/03-RecyclerView.md)（13 题）
- [第 26 章　Retrofit](07-应用库/04-Retrofit.md)（7 题）
- [第 27 章　Room](07-应用库/05-Room.md)（4 题）
- [第 28 章　AppCompat与ViewBinding](07-应用库/06-AppCompat与ViewBinding.md)（9 题）

### [第 8 篇　应用架构](08-应用架构/README.md)

- [第 29 章　应用分层](08-应用架构/00-应用分层.md)（4 题）
- [第 30 章　MVP](08-应用架构/01-MVP.md)（6 题）
- [第 31 章　应用架构](08-应用架构/02-应用架构.md)（6 题）
- [第 32 章　模块与依赖](08-应用架构/03-模块与依赖.md)（4 题）
- [第 33 章　数据一致性](08-应用架构/04-数据一致性.md)（4 题）
- [第 34 章　应用进程设计](08-应用架构/05-应用进程设计.md)（4 题）
- [第 35 章　状态归约](08-应用架构/06-状态归约.md)（5 题）

## 卷末练习

[把单页应用改成多入口应用](08-应用架构/00-应用分层.md)

- **面试追问**：画出状态所有者、数据流与操作结果，解释哪些对象应随用户释放。
- **工作验证**：重放乱序回调和页面重建，检查写入次数与最终状态。
