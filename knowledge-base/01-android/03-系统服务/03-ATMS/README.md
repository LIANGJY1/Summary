# 第 3 篇　ATMS

2 章、33 题。[逐题目录](#逐题目录) · [本卷目录](../README.md) · [全书目录](../../README.md)

先跟踪一次页面启动，再推演任务复用和返回顺序。需要新进程时，转到 [AMS](../02-AMS/01-进程创建.md)。

## 本篇章节

- [第 10 章　Activity启动](01-Activity启动.md)（21 题）　页面、任务与入口、意图匹配与目标选择、调用入口与服务端校验、启动决策准备、任务选择与栈顶恢复、客户端事务与页面创建
- [第 11 章　Task复用](02-Task复用.md)（12 题）　启动标志与亲和性、页面复用与返回顺序、重复请求与幂等

## 逐题目录

### [第 10 章　Activity启动](01-Activity启动.md)

#### 10.1　页面、任务与入口

- [Q1　Activity、ActivityRecord 和 Task 分别表示什么？](01-Activity启动.md#第1节　页面、任务与入口)
- [Q2　Launcher 怎样把图标点击收口到统一分发点？](01-Activity启动.md#第1节　页面、任务与入口)
- [Q3　启动意图怎样准备，把“点图标”转换成“启动请求”？](01-Activity启动.md#第1节　页面、任务与入口)

#### 10.2　意图匹配与目标选择

- [Q4　Launcher Activity 的 Intent Filter 应声明什么？](01-Activity启动.md#第2节　意图匹配与目标选择)
- [Q5　Intent Filter 如何匹配请求？](01-Activity启动.md#第2节　意图匹配与目标选择)
- [Q6　隐式 Intent 如何找到目标 Activity？](01-Activity启动.md#第2节　意图匹配与目标选择)

#### 10.3　调用入口与服务端校验

- [Q7　startActivitySafely 在调用框架前补齐哪些启动条件？](01-Activity启动.md#第3节　调用入口与服务端校验)
- [Q8　启动请求怎样从 Launcher 进入通用启动链路并跨进程交给 ATMS？](01-Activity启动.md#第3节　调用入口与服务端校验)
- [Q9　startActivityAsUser 在 ATMS 入口做什么？](01-Activity启动.md#第3节　调用入口与服务端校验)
- [Q10　executeRequest 怎样创建 ActivityRecord？](01-Activity启动.md#第3节　调用入口与服务端校验)

#### 10.4　启动决策准备

- [Q11　startActivityInner 的主框架是什么，八个阶段各决定什么？](01-Activity启动.md#第4节　启动决策准备)
- [Q12　startActivityInner 怎样初始化启动状态并统一修正最终 Flag？](01-Activity启动.md#第4节　启动决策准备)
- [Q13　为什么要记录启动前现场，可复用任务怎样查找？](01-Activity启动.md#第4节　启动决策准备)

#### 10.5　任务选择与栈顶恢复

- [Q14　最终目标 Task 怎样决定，启动参数与准入校验检查什么？](01-Activity启动.md#第5节　任务选择与栈顶恢复)
- [Q15　复用旧页面还是创建新实例怎样决定？](01-Activity启动.md#第5节　任务选择与栈顶恢复)
- [Q16　入栈与前台切换怎样完成，怎样移交给 resume 恢复链？](01-Activity启动.md#第5节　任务选择与栈顶恢复)
- [Q17　恢复栈顶 Activity 时何时需要启动进程？](01-Activity启动.md#第5节　任务选择与栈顶恢复)

#### 10.6　客户端事务与页面创建

- [Q18　ATMS 如何打包启动与恢复事务？](01-Activity启动.md#第6节　客户端事务与页面创建)
- [Q19　ClientTransaction 如何到达应用主线程？](01-Activity启动.md#第6节　客户端事务与页面创建)
- [Q20　performLaunchActivity 如何走到 onCreate？](01-Activity启动.md#第6节　客户端事务与页面创建)
- [Q21　ActivityThread 如何将 Activity 推进到前台？](01-Activity启动.md#第6节　客户端事务与页面创建)

### [第 11 章　Task复用](02-Task复用.md)

#### 11.1　启动标志与亲和性

- [Q1　NEW_TASK、SINGLE_TOP 和 CLEAR_TOP 如何影响页面复用？](02-Task复用.md#第1节　启动标志与亲和性)
- [Q2　taskAffinity 如何影响跨应用任务归属？](02-Task复用.md#第1节　启动标志与亲和性)
- [Q3　NEW_TASK 一定会新建任务吗？](02-Task复用.md#第1节　启动标志与亲和性)
- [Q4　为什么非 Activity 上下文启动页面通常需要 NEW_TASK？](02-Task复用.md#第1节　启动标志与亲和性)
- [Q5　launchMode 与 Intent 标志如何共同决定启动行为？](02-Task复用.md#第1节　启动标志与亲和性)

#### 11.2　页面复用与返回顺序

- [Q6　进程已存活为何还会新建 Activity？](02-Task复用.md#第2节　页面复用与返回顺序)
- [Q7　Activity 复用后为何仍拿到旧 Intent？](02-Task复用.md#第2节　页面复用与返回顺序)
- [Q8　详情页返回后直接退出应用，是否由 singleTask 清理了返回栈？](02-Task复用.md#第2节　页面复用与返回顺序)
- [Q9　复用后台 singleTask 后，返回行为如何判断？](02-Task复用.md#第2节　页面复用与返回顺序)
- [Q10　重复启动 singleTask 为什么会清除上方页面？](02-Task复用.md#第2节　页面复用与返回顺序)

#### 11.3　重复请求与幂等

- [Q11　同一入口被快速重复触发时，怎样避免重复页面或弹窗？](02-Task复用.md#第3节　重复请求与幂等)
- [Q12　怎样保证入口 Activity 每次启动都位于任务栈底？](02-Task复用.md#第3节　重复请求与幂等)
