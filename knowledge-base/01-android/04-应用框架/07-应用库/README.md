# 第 7 篇　应用库

6 章、53 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

## 本篇章节

- [第 23 章　SparseArray与注解](01-SparseArray与注解.md)（9 题）　稀疏数组与查找、删除与空间复用、注解与静态检查
- [第 24 章　Glide](02-Glide.md)（11 题）　请求与生命周期、缓存、复用与转码、请求协调与网络恢复
- [第 25 章　RecyclerView](03-RecyclerView.md)（13 题）　绑定与标识、差量更新与动画、布局、复用与预取
- [第 26 章　Retrofit](04-Retrofit.md)（7 题）　接口与请求生成、协程、回调与转换
- [第 27 章　Room](05-Room.md)（4 题）　数据库与变更通知、异步访问与迁移
- [第 28 章　AppCompat与ViewBinding](06-AppCompat与ViewBinding.md)（9 题）　控件替换与主题、视图绑定与释放

## 逐题目录

### [第 23 章　SparseArray与注解](01-SparseArray与注解.md)

#### 23.1　稀疏数组与查找

- [Q1　SparseArray 为何比整数键 HashMap 省空间？](01-SparseArray与注解.md#第1节　稀疏数组与查找)
- [Q2　SparseArray 的基本结构是什么，五个核心字段各管什么？](01-SparseArray与注解.md#第1节　稀疏数组与查找)
- [Q3　SparseArray 的 get() 怎样查找，为什么不需要先 gc()？](01-SparseArray与注解.md#第1节　稀疏数组与查找)
- [Q4　SparseArray 的索引访问为什么可能触发整理？](01-SparseArray与注解.md#第1节　稀疏数组与查找)

#### 23.2　删除与空间复用

- [Q5　SparseArray 的延迟删除怎样工作，gc() 何时触发、做什么？](01-SparseArray与注解.md#第2节　删除与空间复用)
- [Q6　put() 怎样复用墓碑与克制扩容，append() 为什么更快？](01-SparseArray与注解.md#第2节　删除与空间复用)
- [Q7　SparseArray、ArrayMap 和 SparseIntArray 怎么选？](01-SparseArray与注解.md#第2节　删除与空间复用)

#### 23.3　注解与静态检查

- [Q8　IDE 语法检查是什么，@DrawableRes 等资源注解会在运行时验证资源类型吗？](01-SparseArray与注解.md#第3节　注解与静态检查)
- [Q9　@IntDef 怎样表达一组允许的整数值，为什么能替代枚举？](01-SparseArray与注解.md#第3节　注解与静态检查)

### [第 24 章　Glide](02-Glide.md)

#### 24.1　请求与生命周期

- [Q1　Glide 图片请求从创建到显示经过哪些阶段？](02-Glide.md#第1节　请求与生命周期)
- [Q2　Glide.with() 的不同入口如何决定请求绑定到哪个生命周期？](02-Glide.md#第1节　请求与生命周期)

#### 24.2　缓存、复用与转码

- [Q3　Glide 的活跃资源、内存缓存与进行中任务三级查找如何协同？](02-Glide.md#第2节　缓存、复用与转码)
- [Q4　内存缓存未命中后，DecodeJob 如何依次查找磁盘缓存和原始来源？](02-Glide.md#第2节　缓存、复用与转码)
- [Q5　Glide 何时复用同一目标的旧请求？](02-Glide.md#第2节　缓存、复用与转码)
- [Q6　Glide 的转码类型怎样影响 Target 选择？](02-Glide.md#第2节　缓存、复用与转码)

#### 24.3　请求协调与网络恢复

- [Q7　thumbnail() 与 error() 如何与主请求组成请求树？](02-Glide.md#第3节　请求协调与网络恢复)
- [Q8　Glide 的 placeholder、error 和 fallback 何时显示？](02-Glide.md#第3节　请求协调与网络恢复)
- [Q9　Glide 如何发现并初始化应用模块？](02-Glide.md#第3节　请求协调与网络恢复)
- [Q10　网络断开又恢复后，Glide 如何自动重试失败请求？](02-Glide.md#第3节　请求协调与网络恢复)
- [Q11　Glide 的内存缓存与 Bitmap 池默认预算如何按设备计算？](02-Glide.md#第3节　请求协调与网络恢复)

### [第 25 章　RecyclerView](03-RecyclerView.md)

#### 25.1　绑定与标识

- [Q1　RecyclerView 为什么能多次绑定同一个 ViewHolder？](03-RecyclerView.md#第1节　绑定与标识)
- [Q2　ViewHolder 离开屏幕或在布局中被临时移除后进入哪一级缓存？](03-RecyclerView.md#第1节　绑定与标识)
- [Q3　滑动中调用 onBindViewHolder 是否表示复用失效？](03-RecyclerView.md#第1节　绑定与标识)
- [Q4　onBindViewHolder 中为什么不能缓存 position 参数？](03-RecyclerView.md#第1节　绑定与标识)
- [Q5　hasStableIds 为 true 时复用与动画行为有什么变化？](03-RecyclerView.md#第1节　绑定与标识)

#### 25.2　差量更新与动画

- [Q6　DiffUtil 如何计算最小变更集并识别移动？](03-RecyclerView.md#第2节　差量更新与动画)
- [Q7　ItemDecoration 如何分配间距并控制绘制层次？](03-RecyclerView.md#第2节　差量更新与动画)
- [Q8　ItemAnimator 的四类动画分别在何时触发？](03-RecyclerView.md#第2节　差量更新与动画)

#### 25.3　布局、复用与预取

- [Q9　自定义 LayoutManager 的最小契约是什么？](03-RecyclerView.md#第3节　布局、复用与预取)
- [Q10　ConcatAdapter 如何隔离类型和稳定 ID？](03-RecyclerView.md#第3节　布局、复用与预取)
- [Q11　共享 RecycledViewPool 时怎样分配 viewType？](03-RecyclerView.md#第3节　布局、复用与预取)
- [Q12　GapWorker 如何判断是否还有时间预取？](03-RecyclerView.md#第3节　布局、复用与预取)
- [Q13　嵌套 RecyclerView 如何配置固定尺寸？](03-RecyclerView.md#第3节　布局、复用与预取)

### [第 26 章　Retrofit](04-Retrofit.md)

#### 26.1　接口与请求生成

- [Q1　Retrofit 是什么，与 OkHttp 怎样分工，基本使用流程是什么？](04-Retrofit.md#第1节　接口与请求生成)
- [Q2　Retrofit 如何把接口调用转换为 HTTP 请求？](04-Retrofit.md#第1节　接口与请求生成)
- [Q3　Retrofit 如何把注解转为 OkHttp 请求？](04-Retrofit.md#第1节　接口与请求生成)

#### 26.2　协程、回调与转换

- [Q4　suspend 函数没有独立的请求体系吗？](04-Retrofit.md#第2节　协程、回调与转换)
- [Q5　异步回调默认切回主线程是谁决定的？](04-Retrofit.md#第2节　协程、回调与转换)
- [Q6　一个 Call 只能执行一次如何回事？](04-Retrofit.md#第2节　协程、回调与转换)
- [Q7　Converter 与 CallAdapter 两条工厂链的顺序为什么重要？](04-Retrofit.md#第2节　协程、回调与转换)

### [第 27 章　Room](05-Room.md)

#### 27.1　数据库与变更通知

- [Q1　@Database 与 @Dao 的实现代码从哪里来？](05-Room.md#第1节　数据库与变更通知)
- [Q2　Room 如何通知 LiveData 和 Flow 数据变化？](05-Room.md#第1节　数据库与变更通知)

#### 27.2　异步访问与迁移

- [Q3　suspend DAO 方法在哪个线程执行？](05-Room.md#第2节　异步访问与迁移)
- [Q4　迁移在机制层怎么被校验和执行？](05-Room.md#第2节　异步访问与迁移)

### [第 28 章　AppCompat与ViewBinding](06-AppCompat与ViewBinding.md)

#### 28.1　控件替换与主题

- [Q1　AppCompatActivity 如何接管 setContentView？](06-AppCompat与ViewBinding.md#第1节　控件替换与主题)
- [Q2　XML 中的 TextView 为何被替换？](06-AppCompat与ViewBinding.md#第1节　控件替换与主题)
- [Q3　设置夜间模式后界面如何更新？](06-AppCompat与ViewBinding.md#第1节　控件替换与主题)
- [Q4　AppCompat 如何统一处理着色？](06-AppCompat与ViewBinding.md#第1节　控件替换与主题)
- [Q5　Toolbar 与传统 ActionBar 是什么关系？](06-AppCompat与ViewBinding.md#第1节　控件替换与主题)

#### 28.2　视图绑定与释放

- [Q6　ViewBinding 是什么，怎样启用并生成绑定类？](06-AppCompat与ViewBinding.md#第2节　视图绑定与释放)
- [Q7　Fragment 为什么要在视图销毁时清空 ViewBinding？](06-AppCompat与ViewBinding.md#第2节　视图绑定与释放)
- [Q8　大屏布局的 ViewBinding 字段为何为空？](06-AppCompat与ViewBinding.md#第2节　视图绑定与释放)
- [Q9　ViewBinding 如何处理不同布局中同一 ID 的类型差异？](06-AppCompat与ViewBinding.md#第2节　视图绑定与释放)
