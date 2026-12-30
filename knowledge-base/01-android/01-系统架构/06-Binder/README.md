# Binder

15 册，484 题。以 Android 13 和内核 5.15 为主。旧版示例单独标明。

[逐题目录](#逐题目录) · [整车场景](#整车场景) · [调用流程](#用一次调用串起整条链路) · [源码入口](#按调用阶段读源码) · [开发任务](#按开发任务查题) · [原文与配图](#学穿-binder-逐篇索引) · [系列题库重构方法](#系列题库重构方法)

## 从 servicemanager 到 binder_open

从启动到请求处理，按职责依次阅读：

1. [ServiceManager Q45](10-ServiceManager.md#第7节　框架服务接入与发布)：程序构建、启动和进入 main。
2. [Binder 驱动 Q12–Q20](02-Binder驱动.md#第3节　进程初始化与设备打开)：设备选择、打开和驱动状态。
3. [FORTIFY](../04-Native/02-Bionic/07-安全与诊断.md#第1节　FORTIFY 参数检查) → [Bionic 系统调用](../04-Native/02-Bionic/03-系统调用.md)：open 的参数检查及系统调用封装。
4. [Linux 系统调用](../../../02-os/06-Linux内核/03-ARM64与系统调用基础.md)：内核入口、文件打开和返回。
5. [Binder 驱动 Q26–Q28](02-Binder驱动.md#第5节　协议配置与接收映射)：协议、映射及失败定位。
6. [ServiceManager Q46](10-ServiceManager.md#第8节　请求接收流程)：管理者登记和请求处理。
7. [Binder 驱动 Q34–Q36](02-Binder驱动.md#第7节　接入链路验证)：ioctl、映射和接入顺序验证。

构建细节可对照[头文件依赖 Q4–Q7](../../02-构建与启动/07-Android.bp/03-依赖与配置机制.md#第2节-原生头文件与链接)和[产物路径 Q8](../../02-构建与启动/01-系统编译/00-构建体系.md#第2节　第一次构建)。

来源：仓库 `docs/others/framework/AndroidBinder/学习笔记/` 下的《01 从 servicemanager 到 binder_open》和《02 从 open 到 binder_open》。

## 学习顺序

| 章节 | 考点 | 题数 |
|---|---|---:|
| [01 Binder架构](01-Binder架构.md) | 通信角色、调用链路、整车通信 | 21 |
| [02 Binder驱动](02-Binder驱动.md) | 设备与初始化、open 与进程接入、驱动配置与退出 | 36 |
| [03 Binder对象](03-Binder对象.md) | 内核对象、身份与生命周期、索引与锁 | 30 |
| [04 Binder内存](04-Binder内存.md) | 映射与一次拷贝、缓冲分配 | 24 |
| [05 Binder事务](05-Binder事务.md) | 命令与事务栈、对象与文件传递、C 示例与失败清理 | 41 |
| [06 libbinder](06-libbinder.md) | 进程与线程、代理与分派、NDK Binder、模块结构与构建 | 37 |
| [07 JavaBinder](07-JavaBinder.md) | 运行时与 JNI、对象映射与调用、本地接口与框架事务 | 23 |
| [08 Parcel](08-Parcel.md) | 数据布局、对象与生命周期、大数据传输 | 26 |
| [09 AIDL](09-AIDL.md) | 接口与参数、Java 与 C++ 互调、稳定接口与版本 | 38 |
| [10 ServiceManager](10-ServiceManager.md) | 服务发现、C 版服务目录、系统服务开发 | 46 |
| [11 线程调度](11-线程调度.md) | 线程池与唤醒、同步重入与优先级、单向调度与回调 | 36 |
| [12 安全机制](12-安全机制.md) | 身份与授权、访问控制、多用户与车控 | 26 |
| [13 跨域通信](13-跨域通信.md) | 通信域与稳定性、车辆接口、Binder RPC 与跨系统通信 | 20 |
| [14 稳定性治理](14-稳定性治理.md) | 死亡与重连、失败与重试、座舱状态与过载保护 | 39 |
| [15 性能与诊断](15-性能与诊断.md) | 驱动状态与调用统计、线程与耗时分析、整车性能验证 | 41 |

## 整车场景

| 现场问题 | 先区分什么 | 对应题目 |
|---|---|---|
| 空调设置超时，能否重发 | 受理、执行和状态回读 | [01 册 Q19](01-Binder架构.md)、[14 册 Q32–Q33](14-稳定性治理.md) |
| VHAL 返回后界面还在等 | 同步提交和异步结果 | [13 册 Q11](13-跨域通信.md)、[15 册 Q39](15-性能与诊断.md) |
| 副驾能否控制主驾设备 | 调用用户、乘员区域与属性授权 | [12 册 Q24–Q26](12-安全机制.md) |
| 系统升级后找不到车辆接口 | 清单、实例与后端选择 | [10 册 Q17](10-ServiceManager.md)、[13 册 Q5、Q9–Q10](13-跨域通信.md) |
| 车速更新延迟 | 数据采样、订阅分发和显示 | [13 册 Q13](13-跨域通信.md)、[14 册 Q38](14-稳定性治理.md)、[15 册 Q40](15-性能与诊断.md) |
| 休眠唤醒后出现旧数据 | 会话代次、时钟和数据有效期 | [14 册 Q17、Q35–Q36](14-稳定性治理.md) |
| 服务重启后出现注册风暴 | 连接共享、恢复节奏与重复订阅 | [14 册 Q16、Q18–Q19](14-稳定性治理.md) |
| 开机状态栏卡顿 | 启动依赖、排队和线程阻塞 | [11 册 Q12](11-线程调度.md)、[15 册 Q34、Q38](15-性能与诊断.md) |
| 跨虚拟机回调丢失 | 会话连接、根对象与反向来件 | [13 册 Q16–Q18](13-跨域通信.md) |

## 用一次调用串起整条链路

以 Android 13 的应用绑定独立进程计数服务为例。服务初始值为 5，客户端调用 add(2)。先顺着下表回答每一步由谁执行，再看条件改变后结论是否成立。驱动细节以 Android Common Kernel 5.15 为例。

| 阶段 | 主问题 | 面试追问 |
|---|---|---|
| 进程接入 | [02 册 Q12、Q19–Q22、Q26–Q27](02-Binder驱动.md)、[03 册 Q21](03-Binder对象.md) 从设备 fd 到接收映射 | 有了设备文件描述符，为什么还不能调用计数器 |
| 获得引用 | [07 册 Q17–Q18](07-JavaBinder.md)、[10 册 Q6](10-ServiceManager.md) 系统怎样交付 onBind 的结果 | 为什么 service list 里没有这个服务 |
| 对象寻址 | [03 册 Q8–Q12](03-Binder对象.md) 谁把引用转换成本地句柄 | 同一个对象传回原进程会得到什么 |
| 编码请求 | [09 册 Q1、Q3–Q8](09-AIDL.md) add 和参数 2 各写在哪里 | 去掉独立进程配置，哪些步骤会消失 |
| 驱动投递 | [02 册 Q29](02-Binder驱动.md)、[05 册 Q2–Q5](05-Binder事务.md) 与 [04 册 Q4–Q6、Q11](04-Binder内存.md) 数据写到哪一端 | 为什么还有 copy_to_user |
| 线程执行 | [11 册 Q2–Q6、Q14–Q16](11-线程调度.md) 谁进入 Stub 并把 5 改成 7 | 若服务同步回调，原线程还能执行代码吗 |
| 返回与释放 | [05 册 Q5–Q7](05-Binder事务.md) 和 [04 册 Q11](04-Binder内存.md) 何时拿到 7 | 回复和缓冲区归还是同一件事吗 |
| 故障恢复 | [14 册 Q1、Q4–Q5、Q13、Q15、Q20–Q23、Q28](14-稳定性治理.md) 写入后没收到结果怎么办 | 怎样避免重试后变成 9 |

把完整过程复述一遍，再用 [01 册 Q9](01-Binder架构.md) 核对。若改成单向清零后立即读取，先判断可能的结果，再对照 [11 册 Q27–Q29](11-线程调度.md)。

## 按调用阶段读源码

| 想回答的问题 | Android 13 或内核 5.15 的入口 | 对应题目 |
|---|---|---|
| 客户端为什么拿到接口却没有拿到服务实现 | Stub.asInterface、Binder.queryLocalInterface | [07 册 Q6、Q8](07-JavaBinder.md)、[09 册 Q1](09-AIDL.md) |
| 服务管理器和驱动如何分工 | servicemanager 的 main、ServiceManager::addService | [01 册 Q12](01-Binder架构.md)、[10 册 Q1–Q5](10-ServiceManager.md) |
| 设备存在但当前进程无法通信 | binder_init、binderfs_fill_super、open_driver | [02 册 Q2–Q6、Q28](02-Binder驱动.md)、[13 册 Q1](13-跨域通信.md) |
| 客户端发出请求后，哪一层在等待 | IPCThreadState::waitForResponse、binder_ioctl_write_read | [02 册 Q29–Q30](02-Binder驱动.md)、[05 册 Q1–Q7](05-Binder事务.md)、[06 册 Q2–Q6](06-libbinder.md) |
| 发送成功后谁释放数据，内存为何仍然占用 | binder_free_buf、binder_alloc_free_buf | [04 册 Q11–Q16](04-Binder内存.md) |
| 服务重启后代理和订阅还能不能复用 | ServiceManager::binderDied、DeathRecipient | [10 册 Q10](10-ServiceManager.md)、[14 册 Q1、Q4–Q5、Q13、Q15](14-稳定性治理.md)、[15 册 Q32](15-性能与诊断.md) |

## 按开发任务查题

| 要解决的问题 | 从哪里开始 | 继续追问 |
|---|---|---|
| 编写和升级双进程服务 | [09 册 Q3–Q8、Q32–Q33](09-AIDL.md) | [09 册 Q15](09-AIDL.md) 手写协议 |
| 系统服务注册成功，应用拿不到 | [10 册 Q4–Q9](10-ServiceManager.md)、[12 册 Q12](12-安全机制.md) | [10 册 Q10、Q30–Q31](10-ServiceManager.md)、[12 册 Q13](12-安全机制.md) 对照身份和设备证据 |
| 同进程正常，跨进程后状态丢失 | [09 册 Q7–Q8、Q32–Q33](09-AIDL.md)、[11 册 Q26](11-线程调度.md) | [08 册 Q12–Q16](08-Parcel.md) 核对编解码和持有期限 |
| 鉴权、回调乱序和断线恢复 | [11 册 Q21–Q22、Q24](11-线程调度.md)、[12 册 Q1–Q4](12-安全机制.md) | [14 册 Q1、Q4–Q5、Q13、Q15](14-稳定性治理.md)、[15 册 Q32](15-性能与诊断.md) 定位失效和积压 |
| 页面停止时事务过大 | [14 册 Q28–Q29、Q31](14-稳定性治理.md) | [08 册 Q2–Q3、Q21–Q25](08-Parcel.md) 估算载荷和分页 |
| 死锁、线程池饥饿或单向积压 | [11 册 Q4–Q6、Q14–Q16、Q27–Q33](11-线程调度.md) | [15 册 Q3–Q5、Q21–Q23](15-性能与诊断.md) 对照日志和等待关系 |
| 主线程卡在 transactNative | [15 册 Q25–Q31](15-性能与诊断.md) | [15 册 Q34–Q36](15-性能与诊断.md) 对照车机上电、设备切换和批量查询 |

## 按面试追问复习

[教程第十三章的 20 道面试题](../../../../docs/others/framework/AndroidBinder/13-图谱与面试题库.md)可按下列路径复习。左列为教程题号，右列为本专题各册题号。

| 教程题号 | 追问方向 | 题库位置 |
|---|---|---|
| 1–4 | 驱动、选型、代理和注册表 | [01 册 Q7–Q12](01-Binder架构.md)、[02 册 Q1–Q4](02-Binder驱动.md)、[10 册 Q5](10-ServiceManager.md) |
| 5 | 打开设备与驱动建档 | [02 册 Q12–Q22、Q28](02-Binder驱动.md)、[03 册 Q21、Q29](03-Binder对象.md) |
| 6–9 | 映射保护、装页与复制次数 | [04 册 Q1–Q6、Q11–Q12、Q16](04-Binder内存.md)、[08 册 Q21](08-Parcel.md) |
| 10–11 | 初始化命令与服务管理器主循环 | [02 册 Q26–Q27、Q29–Q30](02-Binder驱动.md)、[05 册 Q1](05-Binder事务.md)、[10 册 Q3](10-ServiceManager.md) |
| 12–15 | 双索引、对象转换、弱引用与本地直调 | [03 册 Q7–Q9](03-Binder对象.md)、[07 册 Q6–Q8](07-JavaBinder.md)、[08 册 Q1](08-Parcel.md)、[09 册 Q1、Q4–Q7](09-AIDL.md) |
| 16–17 | 同步重入与异步排队 | [11 册 Q14–Q16、Q27–Q31](11-线程调度.md) |
| 18–20 | 小请求失败、主线程阻塞与死亡清理 | [03 册 Q13–Q16](03-Binder对象.md)、[14 册 Q28、Q31](14-稳定性治理.md)、[15 册 Q27–Q31](15-性能与诊断.md) |

## 学穿 Binder 逐篇索引

原文与原图出自阿豪整理的[学穿 Binder 系列](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/)，图中原署名和出处保留。本表关联 190 道不同的题，包含原有题目与源码延伸。题目按阅读任务组织，原文编号与本地题号独立。建议先看 [05 册 Q26–Q39](05-Binder事务.md)、[10 册 Q24–Q29](10-ServiceManager.md) 的注册和调用，再用 [09 册 Q16](09-AIDL.md) 生成两种语言的代码，最后对照 [09 册 Q24–Q25](09-AIDL.md) 解读回复。

全系列共 83 处技术配图。82 处取得原图，按文件内容去重为 63 张。下表按原文顺序链接本地图，重复图片共用文件。011 取自站点发布的页面摘要。014 的[原始日志截图](https://gitee.com/stingerzou/pic-bed/raw/master/img/20230608172053.png)未能取得，另绘求和流程示意图。LocalService 补充页仅有标题，对应题目依据 Android 13 源码编写。参考资料页按延伸阅读列出。

| 系列原文 | 本地题目 | 本地配图 |
|---|---|---|
| [000.Binder 专题导学 —— 如何深入掌握 Binder](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/000.Binder%20%E4%B8%93%E9%A2%98%E5%AF%BC%E5%AD%A6%20%E2%80%94%E2%80%94%20%E5%A6%82%E4%BD%95%E6%B7%B1%E5%85%A5%E6%8E%8C%E6%8F%A1%20Binder.html) | [01 册 Q13–Q14](01-Binder架构.md)、[04 册 Q8](04-Binder内存.md)、[05 册 Q23](05-Binder事务.md) | [图1](assets/ahao/00-01.png) [图2](assets/ahao/00-02.png) [图3](assets/ahao/00-03.png) |
| [001.学习 Binder 的预备知识](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/001.%E5%AD%A6%E4%B9%A0%20Binder%20%E7%9A%84%E9%A2%84%E5%A4%87%E7%9F%A5%E8%AF%86.html) | [01 册 Q13](01-Binder架构.md)、[02 册 Q7–Q9、Q23](02-Binder驱动.md)、[03 册 Q26–Q28](03-Binder对象.md)、[04 册 Q7](04-Binder内存.md) | [图1](assets/ahao/01-01.png) [图2](assets/ahao/01-02.png) [图3](assets/ahao/01-03.png) [图4](assets/ahao/01-04.png) [图5](assets/ahao/01-05.png) [图6](assets/ahao/01-06.png) [图7](assets/ahao/01-07.png) [图8](assets/ahao/01-08.png) [图9](assets/ahao/01-09.png) [图10](assets/ahao/01-10.png) [图11](assets/ahao/01-11.png) [图12](assets/ahao/01-12.png) [图13](assets/ahao/01-13.png) [图14](assets/ahao/01-14.png) [图15](assets/ahao/01-15.png) [图16](assets/ahao/01-16.png) [图17](assets/ahao/01-17.png) [图18](assets/ahao/01-18.png) |
| [002.Binder 基本原理](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/002.Binder%20%E5%9F%BA%E6%9C%AC%E5%8E%9F%E7%90%86.html) | [01 册 Q14–Q17](01-Binder架构.md)、[04 册 Q7–Q9](04-Binder内存.md)、[05 册 Q23](05-Binder事务.md)、[10 册 Q20](10-ServiceManager.md) | [图1](assets/ahao/02-01.png) [图2](assets/ahao/02-02.png) [图3](assets/ahao/02-03.png) [图4](assets/ahao/00-02.png) [图5](assets/ahao/02-05.png) [图6](assets/ahao/02-06.png) |
| [003.Binder 程序示例之 C 语言篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/003.Binder%20%E7%A8%8B%E5%BA%8F%E7%A4%BA%E4%BE%8B%E4%B9%8BC%E8%AF%AD%E8%A8%80%E7%AF%87.html) | [01 册 Q16](01-Binder架构.md)、[02 册 Q8、Q24](02-Binder驱动.md)、[05 册 Q8、Q23–Q25、Q39](05-Binder事务.md)、[10 册 Q20、Q22–Q23](10-ServiceManager.md) | [图1](assets/ahao/02-05.png) [图2](assets/ahao/02-06.png) |
| [004.Binder 服务注册过程情景分析之 C 语言篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/004.Binder%20%E6%9C%8D%E5%8A%A1%E6%B3%A8%E5%86%8C%E8%BF%87%E7%A8%8B%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8BC%E8%AF%AD%E8%A8%80%E7%AF%87.html) | [02 册 Q24–Q25](02-Binder驱动.md)、[04 册 Q10](04-Binder内存.md)、[05 册 Q8、Q26–Q31、Q36](05-Binder事务.md)、[10 册 Q21、Q23–Q26](10-ServiceManager.md)、[11 册 Q11](11-线程调度.md) | [图1](assets/ahao/04-01.png) [图2](assets/ahao/04-02.png) [图3](assets/ahao/04-03.png) [图4](assets/ahao/04-04.png) [图5](assets/ahao/04-05.png) [图6](assets/ahao/04-06.png) [图7](assets/ahao/04-07.png) [图8](assets/ahao/04-08.png) [图9](assets/ahao/04-09.png) [图10](assets/ahao/04-10.png) |
| [005.Binder 服务获取与使用过程情景分析之C语言篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/005.Binder%20%E6%9C%8D%E5%8A%A1%E8%8E%B7%E5%8F%96%E4%B8%8E%E4%BD%BF%E7%94%A8%E8%BF%87%E7%A8%8B%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8BC%E8%AF%AD%E8%A8%80%E7%AF%87.html) | [05 册 Q39](05-Binder事务.md)、[10 册 Q27–Q29](10-ServiceManager.md) | [图1](assets/ahao/05-01.png) |
| [006.Android Binder 驱动框架设计与分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/006.Android%20Binder%20%E9%A9%B1%E5%8A%A8%E6%A1%86%E6%9E%B6%E8%AE%BE%E8%AE%A1%E5%88%86%E6%9E%90.html) | [01 册 Q15、Q17](01-Binder架构.md)、[03 册 Q17–Q18、Q20、Q26–Q28](03-Binder对象.md)、[04 册 Q8–Q9](04-Binder内存.md)、[05 册 Q23](05-Binder事务.md)、[10 册 Q20、Q27](10-ServiceManager.md) | [图1](assets/ahao/06-01.png) [图2](assets/ahao/01-17.png) [图3](assets/ahao/02-02.png) [图4](assets/ahao/02-03.png) [图5](assets/ahao/00-02.png) [图6](assets/ahao/02-05.png) [图7](assets/ahao/06-07.jpg) [图8](assets/ahao/06-08.png) [图9](assets/ahao/06-09.png) [图10](assets/ahao/06-10.png) |
| [007.Binder 驱动情景分析之 ServiceManager 启动过程](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/007.Binder%20%E9%A9%B1%E5%8A%A8%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8B%20ServiceManager%20%E5%90%AF%E5%8A%A8%E8%BF%87%E7%A8%8B.html) | [02 册 Q7–Q10、Q23、Q25](02-Binder驱动.md)、[04 册 Q10](04-Binder内存.md)、[05 册 Q32、Q36](05-Binder事务.md)、[10 册 Q12、Q21–Q22](10-ServiceManager.md)、[11 册 Q11](11-线程调度.md)、[13 册 Q2](13-跨域通信.md) | [图1](assets/ahao/07-01.png) [图2](assets/ahao/07-02.png) [图3](assets/ahao/01-18.png) |
| [008.Binder 驱动情景分析之服务注册过程](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/008.Binder%20%E9%A9%B1%E5%8A%A8%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8B%E6%9C%8D%E5%8A%A1%E6%B3%A8%E5%86%8C%E8%BF%87%E7%A8%8B.html) | [03 册 Q17、Q19](03-Binder对象.md)、[04 册 Q17–Q18](04-Binder内存.md)、[05 册 Q9–Q11、Q26、Q28–Q37](05-Binder事务.md)、[10 册 Q24–Q26](10-ServiceManager.md) | [图1](assets/ahao/04-07.png) [图2](assets/ahao/04-03.png) [图3](assets/ahao/04-04.png) [图4](assets/ahao/04-05.png) [图5](assets/ahao/08-05.png) [图6](assets/ahao/08-06.png) |
| [009.Binder 驱动情景分析之服务获取与使用过程](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/009.Binder%20%E9%A9%B1%E5%8A%A8%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8B%E6%9C%8D%E5%8A%A1%E8%8E%B7%E5%8F%96%E4%B8%8E%E4%BD%BF%E7%94%A8%E8%BF%87%E7%A8%8B.html) | [03 册 Q18–Q19](03-Binder对象.md)、[04 册 Q17、Q19](04-Binder内存.md)、[05 册 Q9–Q11、Q37–Q38](05-Binder事务.md)、[10 册 Q27–Q29](10-ServiceManager.md) | [图1](assets/ahao/06-10.png) [图2](assets/ahao/05-01.png) [图3](assets/ahao/06-10.png) |
| [010.Binder 程序示例之 C++ 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/010.Binder%20%E7%A8%8B%E5%BA%8F%E7%A4%BA%E4%BE%8B%E4%B9%8BC__%E7%AF%87.html) | [06 册 Q19、Q23–Q26](06-libbinder.md) | [图1](assets/ahao/10-01.png) |
| [011.Binder C++ 程序分析之主要类解析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/011.Binder%20C__%20%E7%A8%8B%E5%BA%8F%E5%88%86%E6%9E%90%E4%B9%8B%E4%B8%BB%E8%A6%81%E7%B1%BB%E8%A7%A3%E6%9E%90.html) | [06 册 Q19–Q21、Q23–Q24](06-libbinder.md) | [图1](assets/ahao/11-01.png) [图2](assets/ahao/11-02.png) [图3](assets/ahao/11-03.png) |
| [012.Binder 服务注册过程情景分析之 C++ 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/012.Binder%20%E6%9C%8D%E5%8A%A1%E6%B3%A8%E5%86%8C%E8%BF%87%E7%A8%8B%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8BC__%E7%AF%87.html) | [06 册 Q10–Q13、Q15–Q17、Q20、Q22、Q27](06-libbinder.md)、[10 册 Q13、Q33](10-ServiceManager.md) | — |
| [013.Binder 服务获取与使用过程情景分析之C++篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/013.Binder%20%E6%9C%8D%E5%8A%A1%E8%8E%B7%E5%8F%96%E4%B8%8E%E4%BD%BF%E7%94%A8%E8%BF%87%E7%A8%8B%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90%E4%B9%8BC__%E7%AF%87.html) | [06 册 Q10–Q12、Q14–Q18、Q21–Q22、Q25–Q27](06-libbinder.md) | — |
| [014.Binder 程序示例之 aidl-cpp 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/014.Binder%20%E7%A8%8B%E5%BA%8F%E7%A4%BA%E4%BE%8B%E4%B9%8B%20aidl-cpp%20%E7%AF%87.html) | [09 册 Q16–Q18](09-AIDL.md) | [示意图](assets/ahao/14-sum.png) |
| [015.添加 Android Native 系统服务](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/015.%E6%B7%BB%E5%8A%A0%20Native%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1.html) | [10 册 Q32、Q34–Q36](10-ServiceManager.md)、[12 册 Q15–Q16](12-安全机制.md) | — |
| [016.添加 Native 系统服务回调](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/016.%E6%B7%BB%E5%8A%A0%20Native%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1%E5%9B%9E%E8%B0%83.html) | [05 册 Q17–Q18、Q20](05-Binder事务.md)、[10 册 Q33](10-ServiceManager.md)、[11 册 Q20、Q23](11-线程调度.md)、[14 册 Q14](14-稳定性治理.md) | [图1](assets/ahao/16-01.png) |
| [017.Binder 程序示例之 Java 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/017.Binder%20%E7%A8%8B%E5%BA%8F%E7%A4%BA%E4%BE%8B%E4%B9%8B%20Java%20%E7%AF%87.html) | [07 册 Q1–Q2](07-JavaBinder.md) | — |
| [018.Binder Java 层初始化](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/018.Binder%20Java%20%E5%B1%82%E5%88%9D%E5%A7%8B%E5%8C%96.html) | [07 册 Q1–Q5](07-JavaBinder.md) | — |
| [019.Binder Java 层服务注册过程分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/019.Binder%20Java%20%E5%B1%82%E6%9C%8D%E5%8A%A1%E6%B3%A8%E5%86%8C%E8%BF%87%E7%A8%8B%E5%88%86%E6%9E%90.html) | [07 册 Q7、Q9、Q12–Q13、Q16](07-JavaBinder.md)、[10 册 Q14](10-ServiceManager.md)、[12 册 Q14](12-安全机制.md) | [图1](assets/ahao/19-01.png) [图2](assets/ahao/19-02.png) |
| [020.Binder Java 层服务获取与使用过程分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/020.Binder%20Java%20%E5%B1%82%E6%9C%8D%E5%8A%A1%E8%8E%B7%E5%8F%96%E4%B8%8E%E4%BD%BF%E7%94%A8%E8%BF%87%E7%A8%8B%E5%88%86%E6%9E%90.html) | [07 册 Q10–Q11、Q13–Q15](07-JavaBinder.md)、[10 册 Q15–Q16](10-ServiceManager.md)、[12 册 Q14](12-安全机制.md) | [图1](assets/ahao/19-02.png) |
| [021.添加 Java 系统服务](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/021.%E6%B7%BB%E5%8A%A0%20Java%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1.html) | [10 册 Q37、Q40–Q42](10-ServiceManager.md)、[12 册 Q15–Q16](12-安全机制.md) | [图1](assets/ahao/21-01.png) |
| [022.Android Java 系统服务框架与第三方 App 使用自定义 Java 系统服务](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/022.Android%20Java%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1%E6%A1%86%E6%9E%B6%E4%B8%8E%E7%AC%AC%E4%B8%89%E6%96%B9%20App%20%E4%BD%BF%E7%94%A8%E8%87%AA%E5%AE%9A%E4%B9%89%20Java%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1.html) | [10 册 Q38–Q39、Q42–Q44](10-ServiceManager.md) | [图1](assets/ahao/22-01.png) |
| [023.添加 Java 系统服务回调](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/023.%E6%B7%BB%E5%8A%A0%20Java%20%E7%B3%BB%E7%BB%9F%E6%9C%8D%E5%8A%A1%E5%9B%9E%E8%B0%83.html) | [05 册 Q21](05-Binder事务.md)、[11 册 Q20、Q22–Q23、Q25](11-线程调度.md)、[14 册 Q14](14-稳定性治理.md) | [图1](assets/ahao/23-01.png) |
| [024.AIDL 数据类型详解之 Java 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/024.AIDL%20%E6%95%B0%E6%8D%AE%E7%B1%BB%E5%9E%8B%E8%AF%A6%E8%A7%A3%E4%B9%8B%20Java%20%E7%AF%87.html) | [09 册 Q9–Q14、Q19–Q20、Q22、Q30](09-AIDL.md) | [图1](assets/ahao/24-01.png) |
| [025.AIDL 数据类型详解之 C++ 篇](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/025.AIDL%20%E6%95%B0%E6%8D%AE%E7%B1%BB%E5%9E%8B%E8%AF%A6%E8%A7%A3%E4%B9%8B%20C__%20%E7%AF%87.html) | [09 册 Q12、Q19–Q23、Q30](09-AIDL.md) | [图1](assets/ahao/24-01.png) |
| [026.Java 调用 Native 服务](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/026.Java%20%E8%B0%83%E7%94%A8%20Native%20%E6%9C%8D%E5%8A%A1.html) | [09 册 Q17、Q24、Q26–Q29、Q31](09-AIDL.md) | [图1](assets/ahao/26-01.png) |
| [027.Native 调用 Java Binder 服务](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/027.Native%20%E8%B0%83%E7%94%A8%20Java%20%E6%9C%8D%E5%8A%A1.html) | [09 册 Q17、Q25–Q29、Q31](09-AIDL.md) | [图1](assets/ahao/27-01.png) |
| [028.AIDL 关键字 in out inout oneway 解析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/028.AIDL%20%E5%85%B3%E9%94%AE%E5%AD%97%20in%20out%20inout%20oneway%20%E8%A7%A3%E6%9E%90.html) | [09 册 Q8–Q10、Q14、Q16、Q23、Q30](09-AIDL.md) | — |
| [029.Binder 驱动 Debug 入门指南](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/029.Binder%20%E9%A9%B1%E5%8A%A8%20Debug%20%E5%85%A5%E9%97%A8%E6%8C%87%E5%8D%97.html) | [15 册 Q1–Q2、Q7–Q13](15-性能与诊断.md) | — |
| [030.Binder 匿名服务源码分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/030.Binder%20%E5%8C%BF%E5%90%8D%E6%9C%8D%E5%8A%A1%E6%BA%90%E7%A0%81%E5%88%86%E6%9E%90.html) | [05 册 Q17–Q21](05-Binder事务.md)、[06 册 Q14](06-libbinder.md)、[08 册 Q11](08-Parcel.md)、[14 册 Q2](14-稳定性治理.md) | — |
| [031.Binder 中的 Parcel 数据结构分析（C++）](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/031.Binder%20%E4%B8%AD%E7%9A%84%20Parcel%20%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84%E5%88%86%E6%9E%90%EF%BC%88C__%EF%BC%89.html) | [04 册 Q18](04-Binder内存.md)、[08 册 Q4–Q9](08-Parcel.md) | [图1](assets/ahao/31-01.png) |
| [032.Binder 中的 Parcel 数据结构分析（Java）](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/032.Binder%20%E4%B8%AD%E7%9A%84%20Parcel%20%E6%95%B0%E6%8D%AE%E7%BB%93%E6%9E%84%E5%88%86%E6%9E%90%EF%BC%88Java%EF%BC%89.html) | [07 册 Q15](07-JavaBinder.md)、[08 册 Q9–Q11、Q16](08-Parcel.md) | [图1](assets/ahao/19-01.png) |
| [033.Binder 多线程情景分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/033.Binder%20%E5%A4%9A%E7%BA%BF%E7%A8%8B%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90.html) | [03 册 Q26](03-Binder对象.md)、[06 册 Q13](06-libbinder.md)、[10 册 Q33](10-ServiceManager.md)、[11 册 Q7–Q10、Q34](11-线程调度.md)、[15 册 Q20](15-性能与诊断.md) | — |
| [034.Binder 线程池溢出问题](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/034.Binder%20%E7%BA%BF%E7%A8%8B%E6%B1%A0%E6%BA%A2%E5%87%BA%E9%97%AE%E9%A2%98.html) | [11 册 Q9–Q10、Q34–Q35](11-线程调度.md)、[15 册 Q12、Q19、Q21](15-性能与诊断.md) | — |
| [035.Binder 代理对象泄露问题分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/035.Binder%20%E4%BB%A3%E7%90%86%E5%AF%B9%E8%B1%A1%E6%B3%84%E9%9C%B2%E9%97%AE%E9%A2%98%E5%88%86%E6%9E%90.html) | [14 册 Q10–Q12](14-稳定性治理.md)、[15 册 Q13](15-性能与诊断.md) | — |
| [036.Binder 死亡通知情景分析](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/036.Binder%20%E6%AD%BB%E4%BA%A1%E9%80%9A%E7%9F%A5%E6%83%85%E6%99%AF%E5%88%86%E6%9E%90.html) | [03 册 Q20](03-Binder对象.md)、[14 册 Q2–Q3、Q6–Q10](14-稳定性治理.md) | [图1](assets/ahao/36-01.png) [图2](assets/ahao/36-02.png) |
| [037.Binder 异常处理机制](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/037.Binder%20%E5%BC%82%E5%B8%B8%E5%A4%84%E7%90%86%E6%9C%BA%E5%88%B6.html) | [06 册 Q18](06-libbinder.md)、[07 册 Q16](07-JavaBinder.md)、[14 册 Q23–Q27](14-稳定性治理.md) | [图1](assets/ahao/37-01.png) |
| [038.Binder 系统源码演进](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/038.Binder%20%E7%B3%BB%E7%BB%9F%E6%BA%90%E7%A0%81%E6%BC%94%E8%BF%9B.html) | [10 册 Q11–Q16、Q36](10-ServiceManager.md) | — |
| [039.Binder 面试题汇总](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/039.Binder%20%E9%9D%A2%E8%AF%95%E9%A2%98%E6%B1%87%E6%80%BB.html) | [07 册 Q17](07-JavaBinder.md)、[08 册 Q26](08-Parcel.md)、[11 册 Q35](11-线程调度.md)、[14 册 Q9、Q27](14-稳定性治理.md)、[15 册 Q19、Q24](15-性能与诊断.md) | — |
| [补充——LocalService](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/040.%E8%A1%A5%E5%85%85%E2%80%94%E2%80%94LocalService.html) | [10 册 Q39、Q44](10-ServiceManager.md) | — |
| [参考资料](http://ahaoframework.tech/Framework/003.%E5%AD%A6%E7%A9%BFBinder%E7%AF%87/%E5%8F%82%E8%80%83%E8%B5%84%E6%96%99.html) | [15 册 Q24](15-性能与诊断.md) | — |

### 第 039 篇面试题如何用已有题库复习

第 039 篇把同一个考点换成多种问法。下表把相近问题放到同一条追问路径，便于从原理讲到现场证据。

| 起问 | 继续追问 | 对应题目 |
|---|---|---|
| Android 选用 Binder 的理由 | 一次拷贝省在哪，缓冲区谁归还 | [01 册 Q7–Q12](01-Binder架构.md)、[04 册 Q3–Q6、Q11–Q12](04-Binder内存.md) |
| 驱动怎样接入系统 | 设备如何创建，应用为什么已有接收线程 | [02 册 Q1–Q5](02-Binder驱动.md)、[11 册 Q1](11-线程调度.md) |
| 查找服务后如何寻址 | 两棵引用树怎么用，如何唤醒目标线程 | [03 册 Q7–Q9](03-Binder对象.md)、[11 册 Q2](11-线程调度.md) |
| 绑定组件和发布服务有何区别 | 匿名回调怎样传递，谁能感知另一端死亡 | [05 册 Q17](05-Binder事务.md)、[07 册 Q17–Q18](07-JavaBinder.md)、[14 册 Q2–Q3](14-稳定性治理.md) |
| Proxy 和 Stub 各做什么 | 参数方向、单向调用和驱动命令怎样对应 | [02 册 Q29–Q30](02-Binder驱动.md)、[05 册 Q1–Q5](05-Binder事务.md)、[07 册 Q6、Q8](07-JavaBinder.md)、[09 册 Q1–Q8](09-AIDL.md) |
| Intent 和 Binder 能传多大 | 为什么小事务也会失败，位图为什么例外 | [08 册 Q26](08-Parcel.md)、[14 册 Q28–Q29](14-稳定性治理.md) |
| 服务端抛异常或死亡怎么办 | 收不到结果时能否重试，如何恢复订阅 | [14 册 Q1、Q4–Q5、Q13、Q15、Q20–Q23、Q28](14-稳定性治理.md)、[15 册 Q32](15-性能与诊断.md) |
| 线上遇到过哪些 Binder 问题 | 线程池上限、锁等待和代理泄漏分别用什么证据验证 | [11 册 Q5–Q6、Q14–Q15](11-线程调度.md)、[14 册 Q11–Q12](14-稳定性治理.md)、[15 册 Q1–Q2、Q20–Q21](15-性能与诊断.md) |

## 平台资料

- [AIDL 生成后端](https://source.android.com/docs/core/architecture/aidl/aidl-backends) · [Stable AIDL](https://source.android.com/docs/core/architecture/aidl/stable-aidl) · [AIDL HAL](https://source.android.com/docs/core/architecture/aidl/aidl-hals)
- [Binder 线程模型](https://source.android.com/docs/core/architecture/ipc/binder-threading) · [Java Binder API](https://developer.android.com/reference/android/os/Binder) · [AIDL VHAL 接口](https://source.android.com/docs/automotive/vhal/vhal-interface)

## 相关主题

- 代理对象数量持续增长 → [内存故障](../../03-系统服务/06-内存管理/04-内存故障.md)
- Messenger 与 AIDL 选型 → [Handler 与 Looper](../../04-应用框架/02-消息与线程/01-Handler与Looper.md)
- 进程隔离、虚拟地址空间、用户态/内核态、传统 IPC 与 RPC 概念 → [02-os](../../../02-os/README.md)
- 红黑树、哈希表等通用数据结构原理与选型 → [10-数据结构与算法](../../../10-数据结构与算法/README.md)
- 平台分层与 HAL → [系统架构](../01-Android分层/README.md)
- 跨进程数据共享 → [共享内存](../04-Native/07-共享内存.md)
- ContentProvider 组件契约 → [组件与生命周期](../../04-应用框架/01-应用组件/README.md)
- 同步 Binder 导致的启动/帧率性能归因与 ANR 治理 → [性能优化](../../08-性能与诊断/02-应用性能/README.md)
- Perfetto Flow 等通用观测工具用法 → [诊断工具](../../08-性能与诊断/01-调试工具/README.md)

## 系列题库重构方法

这套方法面向[题库的成长目标](../../../README.md)，即成为 **Android 整车资深系统专家（AAOS System Expert）**。学完一个专题，应该能独立画出关键链路，解释设计取舍，拿证据区分故障原因，并设计能在整车上验证的改进方案。

这里记录 Binder 的重构案例和迁移步骤。知识归属查[知识路由](../../../ROUTING.md)，写作与逐题验收统一按[写作规范](../../../WRITING-GUIDE.md)执行。其他专题可以沿用分析过程，册数、题量和技术分层由专题本身决定。

### 可直接复制的任务模板

**日常简版**

参照 [Binder 系列题库重构方法](#系列题库重构方法)，围绕 Android 整车系统开发逐题审查目标专题。按[写作规范](../../../WRITING-GUIDE.md)核对题目边界、源码依据、学习状态和索引，说明尚未验证的结论。

**指定源码或文章时的完整版**

将目标目录替换成实际路径。没有指定资料时，先从仓库现有内容和对应版本的源码入手。

```text
请参考 knowledge-base/01-android/01-系统架构/06-Binder/README.md 中的「系列题库重构方法」，
以 Android 整车资深系统专家和面试官的视角，直接优化〈目标目录〉。
目标版本为〈平台与版本〉，优先参考〈源码、文章、笔记或项目资料〉。

先读 AGENTS.md、knowledge-base/ROUTING.md、knowledge-base/WRITING-GUIDE.md 和相关 README。
盘点全部题目、学习状态、配图和引用，逐题读完答案，再对照相邻专题找遗漏与重复。
选一条真实业务链路，检查正常流程、关键分支、失败恢复、系统边界和整车验证。
按知识归属重排为少量平铺文件，短文件名、短题干、少层级，保留必要的源码与追问深度。
保留 [done] 题干、答案、状态及标签。新增题标为 [learning]。合并前保留独有例证和资料来源。
逐篇处理指定资料，逐图核对，区分版本差异、源码推导、教学示例与实测结果。
同步专题和上级索引、跨目录链接及图文引用。逐题复核并检查迁移前后差异。
最后报告实际变更、仍缺的资料、未验证的结论和可直接打开的学习入口。
```

### 第一步　先画主线，再查遗漏

先挑一个开发者会遇到的动作，沿调用方向画到最终可观察结果。Binder 可以从[应用调用计数服务](#用一次调用串起整条链路)开始，再换成空调设温，观察增加车辆接口后，哪一步才算完成。

| 检查角度 | 要回答的问题 | Binder 案例 |
|---|---|---|
| 架构与选型 | 为什么需要它，什么场景应换方案 | 控制命令、批量快照、连续采样各用什么传输 |
| 对象与生命周期 | 谁创建、持有、释放，何时失效 | Stub、代理、节点和句柄分别归谁 |
| 调用与数据 | 哪一层改变了数据表示或执行位置 | Java、JNI、原生库、驱动如何交接 |
| 并发与时序 | 谁在等待，谁能重入，顺序在哪里改变 | 同步回调、单向排队、并行执行器 |
| 身份与边界 | 谁能请求，谁负责授权，跨域后还信任什么 | 调用 UID、目标用户、乘员区域、虚拟机 |
| 版本与兼容 | 两端独立升级时，旧端如何处理新能力 | 稳定 AIDL、接口版本、设备清单 |
| 故障与恢复 | 哪些动作已生效，哪些可以安全重试 | 写入超时、服务重启、迟到回执 |
| 观测与验证 | 哪条证据能排除另一个解释 | 比较事务投递、服务入口、回调和绘制时间 |

对每一项标记 **已讲透、仅提及、缺失、相邻专题负责、不适用**。已讲透的项填上册号和题号，缺失项写出读者仍无法回答的具体问题。例如只列出 NDK 后端名称，仍无法解释原生服务如何发布、谁接收请求、引用何时释放。只有查到对应答案，才能把这些能力标为已覆盖。

复用时可以用下面的两张表做工作记录。第一张查知识缺口，第二张防止迁移中丢题。表内示例取自 Binder。

| 能力 | 已有证据 | 判断 | 下一步 |
|---|---|---|---|
| 判断远端操作何时完成 | [13 册 Q11](13-跨域通信.md)解释请求返回与结果回调 | 接口语义已覆盖 | 用[15 册 Q39](15-性能与诊断.md)追问实际等待位置 |

| 原位置 | 动作 | 新位置 | 核验要点 |
|---|---|---|---|
| 原 04 册 Q1，打开驱动的完整流程 | 合册并重编号 | [02 册 Q12](02-Binder驱动.md) | 题干、答案和已掌握状态逐项一致 |

### 第二步　用查找习惯决定目录

同时试两种找法。初学者按顺序能否走完整条链路？遇到故障的人只看文件树，能否猜到第一处该打开哪里？Binder 的平铺目录保留了这两条路径，文件名给出技术对象，[整车场景](#整车场景)按现象串起多册。

| Binder 的归属判断 | 为什么这样分 | 迁移到其他专题时怎么判断 |
|---|---|---|
| 驱动、内存、事务分开 | 打开设备、分配缓冲和投递请求各有不同的关键证据 | 同一入口下有几种能独立复习的机制 |
| Parcel 独立于 mmap | 字段编码错误与接收区分配失败的排查入口不同 | 数据格式与底层资源是否各有独立问题 |
| JavaBinder、libbinder、AIDL 分开 | 运行时桥接、原生收发、接口生成各自承担不同职责 | 语言层次是否真的改变执行机制或开发决策 |
| 稳定性治理与性能诊断分开 | 前者决定如何恢复，后者用证据定位等待位置 | 设计方案和现场定位是否值得分别查阅 |

文件优先采用两位序号和可搜索的技术名。只有出现稳定、独立的复习目标，且现有文件难以容纳时才增册。历史示例、面试追问和整车案例可放回所解释的机制。跨主题问题只保留一个主讲位置，其他地方给出必要结论和链接。

例如同一个车辆属性问题，Binder 负责解释请求和回调如何往返，[车控](../../07-AAOS/01-车控/README.md)负责属性和区域语义，[HAL](../03-HAL/01-HAL.md)负责接口接入与设备验证。真实项目事实保留在项目资料中，题库只提炼脱敏后可迁移的判断。

### 第三步　把资料拆成可验证的考点

整理长系列时，可先在工作草稿中建立一张对照表。原文按篇登记，代码按分支核对，图与日志逐个检查。用它同时回答“这篇内容去了哪里”和“这道题凭什么这样答”。

| 资料或证据 | 可独立判断的问题 | 处理结果 |
|---|---|---|
| 《学穿 Binder》024、025 的 Student | 字段一样为何跨语言读取失败 | [09 册 Q20](09-AIDL.md)对照两端写入顺序，保留反例 |
| IVehicle 与 IVehicleCallback 的声明 | getValues 返回时是否已有结果 | [13 册 Q11](13-跨域通信.md)说明接口承诺 |
| AidlVehicleStub 的等待路径 | 接口已返回，调用线程为何仍在等 | [15 册 Q39](15-性能与诊断.md)定位等待区间 |
| 014 的日志图无法取得 | 根据示例能推导出什么 | [原文索引](#学穿-binder-逐篇索引)保留缺口，另标流程示意图 |

- **读源码**时，从业务入口追到调用者、执行线程、数据归属和返回点。对默认值、开关和阈值，再找实际配置及覆盖路径。把 Android 10 的 C 示例、Android 13 平台实现和厂商差异标清。
- **读图**时，按箭头复述一次数据或控制流。对截图核对进程、线程、时间、返回值和单位。正文写清图片能支持的结论，原图按内容去重，重复出现的位置保留来源映射。
- **做验证**时，说明证据能证明到哪一步。生成代码可以核对签名，编译通过可以证明构建条件满足，双端互通还需运行验证。无法取得的正文、看不清的图、未上车复测的结论分别记录。

### 第四步　逐题决定保留、合并、拆分或新增

先遮住标题，比较两道题的首要结论、成立条件和验证证据。再遮住答案，检查标题是否让人知道要判断什么。下表给出实际决策例子。

| 情况 | 操作 | 例子 |
|---|---|---|
| 考点已完整，检索词不同 | 保留原题，在索引增加入口 | 从“线程池耗尽”和“请求排队”都能进入同一组诊断题 |
| 问法不同，结论和证据相同 | 合并并留下独有的图、反例和源码入口 | 两端日志都在解释同一种注册回调时序 |
| 同一问题随条件变化而反转 | 在一题内对照关键变量 | 同一份 AIDL 分别在同进程、独立进程执行 |
| 追问需要另一条证据链 | 独立成题并相邻安排或交叉引用 | 服务是否受理、控制器是否执行、超时后能否补发 |
| 新资料只补了旧题的一处细节 | 补入可编辑的主讲题 | 增加生成代码里对数组长度的处理 |
| 资料和已掌握答案冲突 | 保护原题，记录具体分歧和版本证据 | 先核对旧实现是否仍适用于目标版本，再由用户决定是否改写 |

题干压缩时保留决定答案的条件。比如“客户端在完成监听注册流程之前为什么就能接收到服务端发出的通知”可改为[“回调为何早于注册返回？”](11-线程调度.md)若风险在单向调用，则保留 oneway。对象不明确时补主语，避免只问“为什么失败”。

答案深度用追问检验。以[14 册 Q32 车控写入超时](14-稳定性治理.md)为例，首段先判断能否重发，再比较“设为 22 ℃”和“增加 1 ℃”，继续追问用户已改为 24 ℃ 时旧请求还能不能补发。能解释去重、时效和结果回读，才足以支持工程决策。

### 第五步　用整车场景反查薄弱环节

从专题中挑出有实际影响的场景，每次固定输入，只改变一个条件。以下是验证设计，实际结果需以目标设备记录为准。

| 场景 | 改变的条件 | 应检查的结果 |
|---|---|---|
| 冷启动 | 车辆接口晚于界面就绪 | 首帧和首份有效数据各等了谁 |
| 休眠唤醒 | 进程仍在，旧事件延迟到达 | 过期状态是否覆盖新快照 |
| 多用户与多屏 | 旧用户请求尚未完成时切换用户 | 回调、缓存和展示是否仍属于正确用户与区域 |
| 服务重启 | 分别在注册前、注册中和回调中退出 | 是否漏订阅、重复登记或误清新连接 |
| 高负载 | 固定请求频率，分别增加慢消费者和慢下游 | 延迟、完成率、丢弃量和资源占用如何变化 |
| 独立升级 | 固定一端版本，只更换另一端 | 新旧能力怎样协商，失败能否降级 |

讲清现象后，至少给出能区分两种解释的证据。比如“界面没更新”可能是车辆数据未到，也可能是主线程来不及展示。用同一用户、区域和样本关联接收时间与提交时间，才能判断下一步查哪里。复测同时观察正确性、耗时与资源占用。

### 第六步　迁移并验收

1. **保存基线**。以当前工作区为准，记录原文件、题号、题干、答案、状态、标签、源码引用和配图。先识别用户尚未提交的修改，避免用旧提交覆盖现状。
2. **建立迁移表**。记录原册与题号、处理动作、新册与题号、保留材料和理由。合并允许多对一，拆分允许一对多。先完成归属，再统一编号。
3. **保护学习进度**。按[状态规则](../../../WRITING-GUIDE.md#1-文件名与基础格式)逐题比对。Binder 合册时两道原 Q1 进入同一册，只有编号需要协调。检查时分别比较题干、答案、标签和编号，不能仅核对总数。
4. **修复导航**。检查正文、自引用、外部目录引用、历史教程、逐篇索引和图片路径。按新位置逐条映射旧题号，拆散的连续区间要重新分组。同步专题及各级 README 的实际统计。
5. **做双向抽查**。从一篇原文找到新题和配图，再从一道题反查依据。另选几个业务问题，只看文件名和索引定位答案。自动检查编号、链接和资源后，仍需逐题通读，核对问题与答案的范围。
6. **报告差异**。列出实际保留、新增、合并、拆分、移出及未覆盖项。题量变化应能用迁移表解释，完成度以能否回答和验证关键问题判断。

### 用 Handler 与 Looper 验证迁移思路

对照[消息与线程题库](../../04-应用框架/02-消息与线程/01-Handler与Looper.md)，可以从“车速已回调，为什么界面仍显示旧值？”开始。先沿回调线程、消息入队、主线程取出、业务处理和画面提交找时间点。

- 若关注机制，问“延迟消息到期为何还没执行？”重点看入队、到期与实际分发的区别。
- 若关注正确性，问“用户切换后如何丢弃旧消息？”重点看消息归属和生效时的会话校验。
- 若关注诊断，问“车速更新慢在回调还是主线程？”把上游交付与下游处理时间分开测量。

消息队列的机制归 Handler，远端何时交付归 Binder，画面何时呈现归渲染专题。沿同一个用户现象建立入口，就能把这些知识连起来，又避免在三处重复整段答案。

## 逐题目录

### [第 27 章　Binder架构](01-Binder架构.md)

#### 27.1　通信角色与进程边界

- [Q1　Binder 是什么？](01-Binder架构.md#第1节　通信角色与进程边界)
- [Q2　libbinder 是什么？](01-Binder架构.md#第1节　通信角色与进程边界)
- [Q3　具名服务和匿名服务有什么区别？](01-Binder架构.md#第1节　通信角色与进程边界)
- [Q4　Android Treble 架构下的三套 Binder 域是什么？](01-Binder架构.md#第1节　通信角色与进程边界)

#### 27.2　服务发现与代理

- [Q5　Binder 通信模型是什么？](01-Binder架构.md#第2节　服务发现与代理)
- [Q6　Binder 整个链路中的基础概念有哪些？](01-Binder架构.md#第2节　服务发现与代理)
- [Q7　ServiceManager 返回的为什么是 handle 而不是对象？](01-Binder架构.md#第2节　服务发现与代理)
- [Q8　Stub、Proxy 和 BinderProxy 如何分工？](01-Binder架构.md#第2节　服务发现与代理)

#### 27.3　同步调用与接口选择

- [Q9　同步 AIDL 调用经过哪些步骤？](01-Binder架构.md#第3节　同步调用与接口选择)
- [Q10　不用 AIDL 能跨进程调用吗？](01-Binder架构.md#第3节　同步调用与接口选择)
- [Q11　系统服务为什么选 Binder？](01-Binder架构.md#第3节　同步调用与接口选择)
- [Q12　ServiceManager 和驱动如何分工？](01-Binder架构.md#第3节　同步调用与接口选择)

#### 27.4　调用栈与远程语义

- [Q13　如何沿调用栈读 Binder 源码？](01-Binder架构.md#第4节　调用栈与远程语义)
- [Q14　如何判断接口调用是否跨进程？](01-Binder架构.md#第4节　调用栈与远程语义)
- [Q15　远程调用有哪些本地调用没有的风险？](01-Binder架构.md#第4节　调用栈与远程语义)
- [Q16　不同接口的事务码为何能相同？](01-Binder架构.md#第4节　调用栈与远程语义)
- [Q17　一个进程能同时收发请求吗？](01-Binder架构.md#第4节　调用栈与远程语义)

#### 27.5　车载通信设计

- [Q18　车控链路哪些步骤经过 Binder？](01-Binder架构.md#第5节　车载通信设计)
- [Q19　Binder 调用成功等于车控生效吗？](01-Binder架构.md#第5节　车载通信设计)
- [Q20　何时应拆分车载服务进程？](01-Binder架构.md#第5节　车载通信设计)
- [Q21　高频车速适合逐次查询吗？](01-Binder架构.md#第5节　车载通信设计)

### [第 28 章　Binder驱动](02-Binder驱动.md)

#### 28.1　驱动入口与设备节点

- [Q1　Binder 驱动是什么？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q2　lsmod 为什么看不到 Binder？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q3　谁创建 /dev/binder？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q4　open、mmap、ioctl、poll 和 close 在 Binder 驱动中各做什么？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q5　servicemanager 如何用 poll 接收请求？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q6　找不到 /dev/binder 怎么查？](02-Binder驱动.md#第1节　驱动入口与设备节点)
- [Q7　如何确认模拟器加载了新驱动？](02-Binder驱动.md#第1节　驱动入口与设备节点)

#### 28.2　设备隔离与调试接口

- [Q8　Binder 为什么用 ioctl 收发数据？](02-Binder驱动.md#第2节　设备隔离与调试接口)
- [Q9　Binder 驱动如何编译和初始化？](02-Binder驱动.md#第2节　设备隔离与调试接口)
- [Q10　调试节点缺失影响通信吗？](02-Binder驱动.md#第2节　设备隔离与调试接口)
- [Q11　binderfs 挂载后怎样创建设备？](02-Binder驱动.md#第2节　设备隔离与调试接口)

#### 28.3　进程初始化与设备打开

- [Q12　Android 进程打开 Binder 驱动的完整流程是什么？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q13　ProcessState 如何选择设备？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q14　ProcessState 如何完成首次构造？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q15　打开设备为何用 O_RDWR 和 O_CLOEXEC？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q16　openat 如何选中 Binder 驱动？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q17　inode 和 struct file 如何关联？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q18　两类 Binder 设备如何进入 binder_open？](02-Binder驱动.md#第3节　进程初始化与设备打开)
- [Q19　binder_open 如何创建进程上下文？](02-Binder驱动.md#第3节　进程初始化与设备打开)

#### 28.4　文件描述符与进程对象

- [Q20　驱动返回 0，进程为何拿到 fd？](02-Binder驱动.md#第4节　文件描述符与进程对象)
- [Q21　后续调用如何复用打开时的状态？](02-Binder驱动.md#第4节　文件描述符与进程对象)
- [Q22　重复 open 与 dup 有何区别？](02-Binder驱动.md#第4节　文件描述符与进程对象)
- [Q23　驱动如何区分多次打开？](02-Binder驱动.md#第4节　文件描述符与进程对象)
- [Q24　不同版本中的 binder_open 分别做什么？](02-Binder驱动.md#第4节　文件描述符与进程对象)
- [Q25　Binder 接入后要保存哪些资源？](02-Binder驱动.md#第4节　文件描述符与进程对象)

#### 28.5　协议配置与接收映射

- [Q26　打开设备后的三条配置命令有何用？](02-Binder驱动.md#第5节　协议配置与接收映射)
- [Q27　打开设备后为什么还要 mmap？](02-Binder驱动.md#第5节　协议配置与接收映射)
- [Q28　如何定位 Binder 初始化失败？](02-Binder驱动.md#第5节　协议配置与接收映射)

#### 28.6　命令分派与线程退出

- [Q29　驱动如何通过 ioctl 收发命令？](02-Binder驱动.md#第6节　命令分派与线程退出)
- [Q30　驱动如何解析 BINDER_VERSION？](02-Binder驱动.md#第6节　命令分派与线程退出)
- [Q31　Binder 设备为何能被 poll 监听？](02-Binder驱动.md#第6节　命令分派与线程退出)
- [Q32　驱动何时处理线程退出？](02-Binder驱动.md#第6节　命令分派与线程退出)
- [Q33　为什么 Binder 要延后释放进程资源？](02-Binder驱动.md#第6节　命令分派与线程退出)

#### 28.7　接入链路验证

- [Q34　ioctl 如何通过 fd 调用驱动？](02-Binder驱动.md#第7节　接入链路验证)
- [Q35　mmap 如何建立 Binder 接收区？](02-Binder驱动.md#第7节　接入链路验证)
- [Q36　如何验证完整的驱动接入顺序？](02-Binder驱动.md#第7节　接入链路验证)

### [第 29 章　Binder对象](03-Binder对象.md)

#### 29.1　内核对象与寻址

- [Q1　Binder 内核中的核心结构有哪些？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q2　binder_proc 管理什么？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q3　binder_node 表示什么？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q4　binder_ref 如何引用远端对象？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q5　binder_thread 管理什么？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q6　binder_work 如何表示待办任务？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q7　binder_ref 为何需要两棵红黑树？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q8　Binder 寻址机制是什么？](03-Binder对象.md#第1节　内核对象与寻址)
- [Q9　驱动如何转换对象和句柄？](03-Binder对象.md#第1节　内核对象与寻址)

#### 29.2　引用复用与死亡通知

- [Q10　重复查服务会复用代理吗？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q11　空 Binder 为什么能当令牌？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q12　如何区分 PID、句柄、节点号和事务号？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q13　linkToDeath 如何通知客户端？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q14　服务死亡后代理为何还在？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q15　binder_flush 和 binder_release 有何区别？](03-Binder对象.md#第2节　引用复用与死亡通知)
- [Q16　线程退出等于服务死亡吗？](03-Binder对象.md#第2节　引用复用与死亡通知)

#### 29.3　注册身份与退出清理

- [Q17　同一对象注册两个名称会创建几个节点？](03-Binder对象.md#第3节　注册身份与退出清理)
- [Q18　为何不能用 PID 代替节点？](03-Binder对象.md#第3节　注册身份与退出清理)
- [Q19　客户端能直接用 ptr 和 cookie 吗？](03-Binder对象.md#第3节　注册身份与退出清理)
- [Q20　进程退出后为何还保留死节点？](03-Binder对象.md#第3节　注册身份与退出清理)
- [Q21　线程、节点和缓冲区何时创建？](03-Binder对象.md#第3节　注册身份与退出清理)

#### 29.4　引用计数与节点生命周期

- [Q22　驱动如何同步强弱引用？](03-Binder对象.md#第4节　引用计数与节点生命周期)
- [Q23　驱动为什么要给节点加临时引用？](03-Binder对象.md#第4节　引用计数与节点生命周期)
- [Q24　binder_ref 与代理是一一对应吗？](03-Binder对象.md#第4节　引用计数与节点生命周期)
- [Q25　驱动如何为新引用分配句柄？](03-Binder对象.md#第4节　引用计数与节点生命周期)

#### 29.5　等待队列与锁

- [Q26　驱动如何管理等待线程？](03-Binder对象.md#第5节　等待队列与锁)
- [Q27　有了进程表为何还要引用树？](03-Binder对象.md#第5节　等待队列与锁)
- [Q28　线程、节点和待办任务如何索引？](03-Binder对象.md#第5节　等待队列与锁)
- [Q29　进程锁和节点锁各保护什么？](03-Binder对象.md#第5节　等待队列与锁)
- [Q30　Binder 三类自旋锁按什么顺序获取？](03-Binder对象.md#第5节　等待队列与锁)

### [第 30 章　Binder内存](04-Binder内存.md)

#### 30.1　接收映射与数据复制

- [Q1　copy_from_user 和 copy_to_user 有何区别？](04-Binder内存.md#第1节　接收映射与数据复制)
- [Q2　mmap 会一次分配全部物理页吗？](04-Binder内存.md#第1节　接收映射与数据复制)
- [Q3　驱动如何写入只读接收区？](04-Binder内存.md#第1节　接收映射与数据复制)
- [Q4　Binder 如何实现一次拷贝？](04-Binder内存.md#第1节　接收映射与数据复制)
- [Q5　一次拷贝为何多次访问用户内存？](04-Binder内存.md#第1节　接收映射与数据复制)

#### 30.2　地址空间与映射成本

- [Q6　为何不直接共享发送方的 Parcel？](04-Binder内存.md#第2节　地址空间与映射成本)
- [Q7　相同虚拟地址为何不能跨进程传对象？](04-Binder内存.md#第2节　地址空间与映射成本)
- [Q8　Binder 映射图中的两条地址线代表两次复制吗？](04-Binder内存.md#第2节　地址空间与映射成本)
- [Q9　为何由接收方预留映射？](04-Binder内存.md#第2节　地址空间与映射成本)
- [Q10　旧版服务管理器为何只需较小接收区？](04-Binder内存.md#第2节　地址空间与映射成本)

#### 30.3　缓冲区分配与归还

- [Q11　请求和回复缓冲区由谁释放？](04-Binder内存.md#第3节　缓冲区分配与归还)
- [Q12　Binder 的 1 MiB、512 KiB 和 64 KiB 各指什么？](04-Binder内存.md#第3节　缓冲区分配与归还)
- [Q13　接收区有空闲为何仍分配失败？](04-Binder内存.md#第3节　缓冲区分配与归还)
- [Q14　归还缓冲区为何不立即释放物理页？](04-Binder内存.md#第3节　缓冲区分配与归还)
- [Q15　如何区分缓冲区、异步额度和物理内存不足？](04-Binder内存.md#第3节　缓冲区分配与归还)
- [Q16　重复 mmap 能扩大接收区吗？](04-Binder内存.md#第3节　缓冲区分配与归还)

#### 30.4　内存复用与空闲区间

- [Q17　分配缓冲后为何不能立即交付？](04-Binder内存.md#第4节　内存复用与空闲区间)
- [Q18　释放缓冲后内存占用会同步下降吗？](04-Binder内存.md#第4节　内存复用与空闲区间)
- [Q19　释放回复后远端接口为何仍有效？](04-Binder内存.md#第4节　内存复用与空闲区间)
- [Q20　Binder 如何选择空闲区间？](04-Binder内存.md#第4节　内存复用与空闲区间)
- [Q21　Binder 如何合并空闲缓冲区？](04-Binder内存.md#第4节　内存复用与空闲区间)
- [Q22　Binder 空闲页如何被系统回收？](04-Binder内存.md#第4节　内存复用与空闲区间)

#### 30.5　小事务的固定成本

- [Q23　小事务为何也会消耗异步额度？](04-Binder内存.md#第5节　小事务的固定成本)
- [Q24　空参数调用需要接收缓冲吗？](04-Binder内存.md#第5节　小事务的固定成本)

### [第 31 章　Binder事务](05-Binder事务.md)

#### 31.1　驱动命令与请求回复

- [Q1　ioctl、BC/BR 和事务码有何区别？](05-Binder事务.md#第1节　驱动命令与请求回复)
- [Q2　一次调用为何触发多次 ioctl？](05-Binder事务.md#第1节　驱动命令与请求回复)
- [Q3　binder_transaction_data 包含哪些信息？](05-Binder事务.md#第1节　驱动命令与请求回复)
- [Q4　驱动如何识别 Parcel 中的对象？](05-Binder事务.md#第1节　驱动命令与请求回复)
- [Q5　同步回复如何找到原线程？](05-Binder事务.md#第1节　驱动命令与请求回复)
- [Q6　事务提交完成等于业务执行完吗？](05-Binder事务.md#第1节　驱动命令与请求回复)

#### 31.2　同步事务栈与单向调用

- [Q7　等待回复时如何处理其他命令？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q8　一次 ioctl 能同时收发吗？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q9　事务确认和回复为何能分批到达？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q10　BC_REPLY 为何不需要客户端句柄？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q11　驱动如何区分两次相同调用？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q12　同步事务栈如何记录双向调用？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q13　单向调用为何不能沿原栈回复？](05-Binder事务.md#第2节　同步事务栈与单向调用)
- [Q14　服务能委托其他线程发送同步回复吗？](05-Binder事务.md#第2节　同步事务栈与单向调用)

#### 31.3　对象与描述符传递

- [Q15　分散聚集能让字节数组零拷贝吗？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q16　跨进程传 fd 会共享文件偏移吗？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q17　writeStrongBinder 如何传回调？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q18　注册回调为何调用 asBinder？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q19　flattenBinder 如何区分对象和句柄？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q20　C++ 如何从句柄恢复回调接口？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q21　回调转交后还要经过原服务吗？](05-Binder事务.md#第3节　对象与描述符传递)
- [Q22　文件描述符何时装入目标进程？](05-Binder事务.md#第3节　对象与描述符传递)

#### 31.4　示例协议与缓冲区

- [Q23　驱动和服务端如何定位目标方法？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q24　C 服务如何区分两个方法？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q25　C 服务为何分两层分派？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q26　binder_io 为何要有偏移区？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q27　预留四个偏移后还能写多少数据？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q28　bio_alloc 写 5 字节为何占 8 字节？](05-Binder事务.md#第4节　示例协议与缓冲区)
- [Q29　bio_put_obj 为何推进两个游标？](05-Binder事务.md#第4节　示例协议与缓冲区)

#### 31.5　注册与投递

- [Q30　binder_call 如何计算有效长度？](05-Binder事务.md#第5节　注册与投递)
- [Q31　驱动命令和事务描述如何嵌套？](05-Binder事务.md#第5节　注册与投递)
- [Q32　读写命令的用户指针指向什么？](05-Binder事务.md#第5节　注册与投递)
- [Q33　驱动如何投递注册请求？](05-Binder事务.md#第5节　注册与投递)
- [Q34　本地对象如何变成管理者的句柄？](05-Binder事务.md#第5节　注册与投递)
- [Q35　注册参数在何时完成句柄转换？](05-Binder事务.md#第5节　注册与投递)
- [Q36　binder_loop 如何识别业务请求？](05-Binder事务.md#第5节　注册与投递)

#### 31.6　引用转交与异常清理

- [Q37　释放请求和提交回复能否合并写入？](05-Binder事务.md#第6节　引用转交与异常清理)
- [Q38　句柄转交第三方和传回原进程有何区别？](05-Binder事务.md#第6节　引用转交与异常清理)
- [Q39　sayhello_to 的首个整数为何不是计数？](05-Binder事务.md#第6节　引用转交与异常清理)
- [Q40　对象转换中途失败如何回滚？](05-Binder事务.md#第6节　引用转交与异常清理)
- [Q41　服务在事务交付前退出怎么办？](05-Binder事务.md#第6节　引用转交与异常清理)

### [第 32 章　libbinder](06-libbinder.md)

#### 32.1　进程与线程对象

- [Q1　ProcessState 是什么？](06-libbinder.md#第1节　进程与线程对象)
- [Q2　进程和线程为何各有一份状态？](06-libbinder.md#第1节　进程与线程对象)
- [Q3　fork 后能复用 ProcessState 吗？](06-libbinder.md#第1节　进程与线程对象)
- [Q4　C++ 的 Bp、Bn 和底层对象如何分工？](06-libbinder.md#第1节　进程与线程对象)
- [Q5　IPCThreadState 如何收发同步事务？](06-libbinder.md#第1节　进程与线程对象)
- [Q6　原生服务如何选择接收方式？](06-libbinder.md#第1节　进程与线程对象)

#### 32.2　引用管理与代理缓存

- [Q7　sp 和 wp 如何管理 Binder 生命周期？](06-libbinder.md#第2节　引用管理与代理缓存)
- [Q8　如何排查 RefBase 的 Double owned？](06-libbinder.md#第2节　引用管理与代理缓存)
- [Q9　libbinder 属于 Android 哪一层，随谁编译，哪些组件会用到它？](06-libbinder.md#第2节　引用管理与代理缓存)
- [Q10　ProcessState 如何复用 BpBinder？](06-libbinder.md#第2节　引用管理与代理缓存)
- [Q11　首次访问句柄 0 为何先探测？](06-libbinder.md#第2节　引用管理与代理缓存)

#### 32.3　命令缓冲与回复

- [Q12　mOut、mIn 与业务 Parcel 有何区别？](06-libbinder.md#第3节　命令缓冲与回复)
- [Q13　talkWithDriver 何时跳过读取？](06-libbinder.md#第3节　命令缓冲与回复)
- [Q14　回复 Parcel 为何能直接引用映射区？](06-libbinder.md#第3节　命令缓冲与回复)
- [Q15　BpBinder 如何处理事务前后的状态？](06-libbinder.md#第3节　命令缓冲与回复)
- [Q16　mOut 为何只存参数位置？](06-libbinder.md#第3节　命令缓冲与回复)
- [Q17　等待回复时为何还能执行业务？](06-libbinder.md#第3节　命令缓冲与回复)

#### 32.4　原生接口分派

- [Q18　BBinder 分派前后为何重置游标？](06-libbinder.md#第4节　原生接口分派)
- [Q19　手写 C++ 接口要约定什么？](06-libbinder.md#第4节　原生接口分派)
- [Q20　BnInterface 为何需要多继承？](06-libbinder.md#第4节　原生接口分派)
- [Q21　业务代理为何还要持有 BpBinder？](06-libbinder.md#第4节　原生接口分派)
- [Q22　C++ 客户端如何完成两次接口转换？](06-libbinder.md#第4节　原生接口分派)
- [Q23　C++ 接口声明宏和实现宏各做什么？](06-libbinder.md#第4节　原生接口分派)

#### 32.5　代理、回退与本地调用

- [Q24　业务代理的 remote() 来自哪里？](06-libbinder.md#第5节　代理、回退与本地调用)
- [Q25　未知事务为何交给 BBinder？](06-libbinder.md#第5节　代理、回退与本地调用)
- [Q26　本地调用为何跳过 onTransact？](06-libbinder.md#第5节　代理、回退与本地调用)
- [Q27　管理者代理和业务代理有何区别？](06-libbinder.md#第5节　代理、回退与本地调用)

#### 32.6　原生开发套件接口

- [Q28　libbinder_ndk 和 libbinder 怎么选？](06-libbinder.md#第6节　原生开发套件接口)
- [Q29　AIBinder 和 SpAIBinder 有何区别？](06-libbinder.md#第6节　原生开发套件接口)
- [Q30　NDK 服务怎样发布和接收请求？](06-libbinder.md#第6节　原生开发套件接口)
- [Q31　NDK 如何区分传输失败和业务失败？](06-libbinder.md#第6节　原生开发套件接口)
- [Q32　NDK 死亡监听的 cookie 何时释放？](06-libbinder.md#第6节　原生开发套件接口)
- [Q33　Java 和 NDK 如何共享同一 Binder？](06-libbinder.md#第6节　原生开发套件接口)

#### 32.7　源码组织与构建依赖

- [Q34　libbinder 的源码如何分工？](06-libbinder.md#第7节　源码组织与构建依赖)
- [Q35　libbinder.so 如何构建和安装？](06-libbinder.md#第7节　源码组织与构建依赖)
- [Q36　libbinder 如何公开接口并引入依赖？](06-libbinder.md#第7节　源码组织与构建依赖)
- [Q37　如何从头文件追到 C++ 实现？](06-libbinder.md#第7节　源码组织与构建依赖)

### [第 33 章　JavaBinder](07-JavaBinder.md)

#### 33.1　虚拟机与原生入口

- [Q1　没有 Activity 能调用 Binder 吗？](07-JavaBinder.md#第1节　虚拟机与原生入口)
- [Q2　app_process 在哪里启动线程池？](07-JavaBinder.md#第1节　虚拟机与原生入口)
- [Q3　JNI 已注册为何还要查服务？](07-JavaBinder.md#第1节　虚拟机与原生入口)
- [Q4　JNI 为何缓存类、字段和方法？](07-JavaBinder.md#第1节　虚拟机与原生入口)
- [Q5　JNIEnv 为何不能跨线程复用？](07-JavaBinder.md#第1节　虚拟机与原生入口)

#### 33.2　本地对象与远程代理

- [Q6　Binder 和 BinderProxy 对应哪些原生对象？](07-JavaBinder.md#第2节　本地对象与远程代理)
- [Q7　Java Binder 为何先创建 Holder？](07-JavaBinder.md#第2节　本地对象与远程代理)
- [Q8　Holder 如何避免循环引用？](07-JavaBinder.md#第2节　本地对象与远程代理)
- [Q9　原生层如何持有 Java Stub？](07-JavaBinder.md#第2节　本地对象与远程代理)
- [Q10　谁把 Java 方法映射为事务码？](07-JavaBinder.md#第2节　本地对象与远程代理)
- [Q11　BinderProxy 为何需要两个原生指针？](07-JavaBinder.md#第2节　本地对象与远程代理)

#### 33.3　服务查询与分派

- [Q12　Java 如何取得首个远程对象？](07-JavaBinder.md#第3节　服务查询与分派)
- [Q13　allowBlocking 能把同步变异步吗？](07-JavaBinder.md#第3节　服务查询与分派)
- [Q14　getService 会缓存每次查询结果吗？](07-JavaBinder.md#第3节　服务查询与分派)
- [Q15　transactNative 如何把参数交给 BpBinder？](07-JavaBinder.md#第3节　服务查询与分派)
- [Q16　驱动如何触发 Stub.onTransact？](07-JavaBinder.md#第3节　服务查询与分派)

#### 33.4　组件调用与线程身份

- [Q17　启动 Activity 经过哪些 Binder 调用？](07-JavaBinder.md#第4节　组件调用与线程身份)
- [Q18　bindService 如何交付 IBinder？](07-JavaBinder.md#第4节　组件调用与线程身份)
- [Q19　attachInterface 为什么要传描述符？](07-JavaBinder.md#第4节　组件调用与线程身份)
- [Q20　getCallingUidOrThrow 何时抛异常？](07-JavaBinder.md#第4节　组件调用与线程身份)

#### 33.5　生命周期与异步任务

- [Q21　Java Binder 如何处理系统保留事务？](07-JavaBinder.md#第5节　生命周期与异步任务)
- [Q22　BinderProxy 何时释放原生资源？](07-JavaBinder.md#第5节　生命周期与异步任务)
- [Q23　Java 异步任务能保留 Binder 调用上下文吗？](07-JavaBinder.md#第5节　生命周期与异步任务)

### [第 34 章　Parcel](08-Parcel.md)

#### 34.1　数据布局与容量

- [Q1　Parcel 为什么不适合持久化？](08-Parcel.md#第1节　数据布局与容量)
- [Q2　Parcel 的长度、位置和容量有何区别？](08-Parcel.md#第1节　数据布局与容量)
- [Q3　如何测量 Intent 和 Bundle 大小？](08-Parcel.md#第1节　数据布局与容量)
- [Q4　写入整数后容量为何大于数据长度？](08-Parcel.md#第1节　数据布局与容量)
- [Q5　Parcel 写两个字符为何占 12 字节？](08-Parcel.md#第1节　数据布局与容量)
- [Q6　整数和字符串如何写入 Parcel？](08-Parcel.md#第1节　数据布局与容量)
- [Q7　readInt32 返回 0 就是成功吗？](08-Parcel.md#第1节　数据布局与容量)

#### 34.2　对象、描述符与回收

- [Q8　读取对象为何要核对偏移表？](08-Parcel.md#第2节　对象、描述符与回收)
- [Q9　Java 和 C++ 是否共用 Parcel 游标？](08-Parcel.md#第2节　对象、描述符与回收)
- [Q10　recycle 会销毁底层内存吗？](08-Parcel.md#第2节　对象、描述符与回收)
- [Q11　传 IBinder 和传数据对象有何区别？](08-Parcel.md#第2节　对象、描述符与回收)

#### 34.3　序列化与读取错误

- [Q12　Parcelable 和 Serializable 怎么选？](08-Parcel.md#第3节　序列化与读取错误)
- [Q13　字段读写顺序不一致会怎样？](08-Parcel.md#第3节　序列化与读取错误)
- [Q14　写 Parcelable 时何时用类型化接口？](08-Parcel.md#第3节　序列化与读取错误)
- [Q15　如何排查 BadParcelableException？](08-Parcel.md#第3节　序列化与读取错误)
- [Q16　入站 Parcel 为何不能异步读取？](08-Parcel.md#第3节　序列化与读取错误)
- [Q17　Parcelable 怎样传递可空对象？](08-Parcel.md#第3节　序列化与读取错误)

#### 34.4　结构化数据与编码边界

- [Q18　结构化 Parcelable 如何跳过新字段？](08-Parcel.md#第4节　结构化数据与编码边界)
- [Q19　Parcel 中的 fd 需要谁关闭？](08-Parcel.md#第4节　结构化数据与编码边界)
- [Q20　Parcel.marshall 能保存远端回调吗？](08-Parcel.md#第4节　结构化数据与编码边界)

#### 34.5　大数据传输设计

- [Q21　Binder 日志的大小阈值各指什么？](08-Parcel.md#第5节　大数据传输设计)
- [Q22　字节数组和共享内存有何区别？](08-Parcel.md#第5节　大数据传输设计)
- [Q23　ParceledListSlice 如何分批传输？](08-Parcel.md#第5节　大数据传输设计)
- [Q24　文件、快照和数据流如何跨进程传输？](08-Parcel.md#第5节　大数据传输设计)
- [Q25　分页查询如何避免重漏和超限？](08-Parcel.md#第5节　大数据传输设计)
- [Q26　大图为何用广播发送失败，用 AIDL 却能成功？](08-Parcel.md#第5节　大数据传输设计)

### [第 35 章　AIDL](09-AIDL.md)

#### 35.1　生成代码与调用方式

- [Q1　asInterface 如何选择本地或远端实现？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q2　AIDL、Stable AIDL 和 HIDL 有何区别？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q3　如何验证 AIDL 是否跨进程？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q4　Proxy 和 Stub 如何完成同步调用？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q5　transact 返回 false 表示业务失败吗？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q6　void 和 oneway 有何区别？](09-AIDL.md#第1节　生成代码与调用方式)
- [Q7　本地和远程调用的线程与参数有何不同？](09-AIDL.md#第1节　生成代码与调用方式)

#### 35.2　参数方向与集合

- [Q8　in、out 和 inout 有何区别？](09-AIDL.md#第2节　参数方向与集合)
- [Q9　out 数组为何要传长度？](09-AIDL.md#第2节　参数方向与集合)
- [Q10　inout 数组为何不能靠重新赋值扩容？](09-AIDL.md#第2节　参数方向与集合)
- [Q11　跨进程传 List 会保留集合类型吗？](09-AIDL.md#第2节　参数方向与集合)
- [Q12　AIDL 为何不宜用 Map 代替业务对象？](09-AIDL.md#第2节　参数方向与集合)
- [Q13　AIDL 为何找不到自定义 Parcelable？](09-AIDL.md#第2节　参数方向与集合)
- [Q14　读取 out 参数前为何先读异常？](09-AIDL.md#第2节　参数方向与集合)
- [Q15　不用 AIDL 如何手写 Binder 调用？](09-AIDL.md#第2节　参数方向与集合)

#### 35.3　原生接口生成

- [Q16　AIDL 会生成哪些 C++ 文件？](09-AIDL.md#第3节　原生接口生成)
- [Q17　C++ 求和为何同时返回状态和结果？](09-AIDL.md#第3节　原生接口生成)
- [Q18　生成的 BnCalculator 还缺什么？](09-AIDL.md#第3节　原生接口生成)
- [Q19　AIDL 如何统一跨语言编码？](09-AIDL.md#第3节　原生接口生成)
- [Q20　两端 Student 字段相同为何仍解码失败？](09-AIDL.md#第3节　原生接口生成)

#### 35.4　参数与错误传播

- [Q21　C++ 参数为何用引用或指针？](09-AIDL.md#第4节　参数与错误传播)
- [Q22　C++ 如何区分空串和 null？](09-AIDL.md#第4节　参数与错误传播)
- [Q23　C++ 如何区分 out 和 inout 指针？](09-AIDL.md#第4节　参数与错误传播)
- [Q24　Java 调 C++ 的 void 方法为何读到 0？](09-AIDL.md#第4节　参数与错误传播)
- [Q25　C++ 如何区分通信状态、异常和返回值？](09-AIDL.md#第4节　参数与错误传播)

#### 35.5　方法标识与互操作

- [Q26　如何确定首个方法的事务码？](09-AIDL.md#第5节　方法标识与互操作)
- [Q27　普通字符串能代替接口令牌吗？](09-AIDL.md#第5节　方法标识与互操作)
- [Q28　如何定位服务名、令牌和事务码错误？](09-AIDL.md#第5节　方法标识与互操作)
- [Q29　Java 和 C++ 互调必须手写事务吗？](09-AIDL.md#第5节　方法标识与互操作)
- [Q30　如何验证双端 AIDL 生成代码？](09-AIDL.md#第5节　方法标识与互操作)
- [Q31　无参调用成功能证明类型兼容吗？](09-AIDL.md#第5节　方法标识与互操作)

#### 35.6　接口演进与版本兼容

- [Q32　调整方法顺序为何会调错接口？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q33　新增方法和字段如何兼容旧版？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q34　Stable AIDL 如何冻结接口？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q35　接口版本和哈希分别验证什么？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q36　Stable AIDL 如何升级枚举？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q37　AIDL 如何表达互斥的数据类型？](09-AIDL.md#第6节　接口演进与版本兼容)
- [Q38　AIDL 默认实现能替代版本协商吗？](09-AIDL.md#第6节　接口演进与版本兼容)

### [第 36 章　ServiceManager](10-ServiceManager.md)

#### 36.1　管理者入口与服务类型

- [Q1　servicemanager 如何取得管理权？](10-ServiceManager.md#第1节　管理者入口与服务类型)
- [Q2　句柄 0 如何变成管理者代理？](10-ServiceManager.md#第1节　管理者入口与服务类型)
- [Q3　线程上限为 0 为何还能接请求？](10-ServiceManager.md#第1节　管理者入口与服务类型)
- [Q4　Android 的三种服务管理器如何分工？](10-ServiceManager.md#第1节　管理者入口与服务类型)
- [Q5　AMS 如何注册服务？](10-ServiceManager.md#第1节　管理者入口与服务类型)
- [Q6　获取系统服务与绑定组件有何区别？](10-ServiceManager.md#第1节　管理者入口与服务类型)

#### 36.2　查询与按需启动

- [Q7　getSystemService 每次都会跨进程吗？](10-ServiceManager.md#第2节　查询与按需启动)
- [Q8　三种服务查询接口如何选？](10-ServiceManager.md#第2节　查询与按需启动)
- [Q9　按需服务何时启动和退出？](10-ServiceManager.md#第2节　查询与按需启动)
- [Q10　同名服务重注册会替换旧代理吗？](10-ServiceManager.md#第2节　查询与按需启动)
- [Q11　Android 13 如何替代 binder_loop？](10-ServiceManager.md#第2节　查询与按需启动)

#### 36.3　注册、通知与实例

- [Q12　servicemanager 为何登记自己？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q13　servicemanager 如何读取驱动命令？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q14　addService 登记前检查什么？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q15　服务缺失时何时触发启动？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q16　订阅时服务已发布还能收到通知吗？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q17　服务已声明为何仍查不到实例？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q18　服务注册通知和客户端通知有何不同？](10-ServiceManager.md#第3节　注册、通知与实例)
- [Q19　多实例服务为何要用完整实例名？](10-ServiceManager.md#第3节　注册、通知与实例)

#### 36.4　旧版服务管理器

- [Q20　C 示例为何启动三个进程？](10-ServiceManager.md#第4节　旧版服务管理器)
- [Q21　C 版服务管理器如何取得句柄 0？](10-ServiceManager.md#第4节　旧版服务管理器)
- [Q22　同一设备能有两个服务管理器吗？](10-ServiceManager.md#第4节　旧版服务管理器)
- [Q23　调用前为何先查服务？](10-ServiceManager.md#第4节　旧版服务管理器)
- [Q24　注册时为何既传名称又传对象？](10-ServiceManager.md#第4节　旧版服务管理器)
- [Q25　旧版服务管理器如何审核注册？](10-ServiceManager.md#第4节　旧版服务管理器)

#### 36.5　引用、句柄与寻址

- [Q26　注册服务为何既持有引用又监听死亡？](10-ServiceManager.md#第5节　引用、句柄与寻址)
- [Q27　同一服务为何有不同句柄？](10-ServiceManager.md#第5节　引用、句柄与寻址)
- [Q28　查询服务后为何先持有引用再释放缓冲？](10-ServiceManager.md#第5节　引用、句柄与寻址)
- [Q29　拿到句柄后还要经过管理者吗？](10-ServiceManager.md#第5节　引用、句柄与寻址)

#### 36.6　原生服务接入与验证

- [Q30　服务已注册为何取不到 Manager？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q31　如何验证服务已注册且可调用？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q32　原生服务如何随系统启动？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q33　服务注册成功就能处理请求吗？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q34　编译成功为何镜像里没有服务？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q35　init 服务名与 Binder 服务名有何区别？](10-ServiceManager.md#第6节　原生服务接入与验证)
- [Q36　进程已启动为何首次查询为空？](10-ServiceManager.md#第6节　原生服务接入与验证)

#### 36.7　框架服务接入与发布

- [Q37　Java 服务已启动为何不在服务列表？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q38　新服务如何接入 getSystemService？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q39　本地服务和远程服务如何选？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q40　SystemServer 为何找不到生成的 Stub？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q41　onStart 和 onBootPhase 如何分工？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q42　更新 API 清单后应用就能调用吗？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q43　服务端只有一个实例，客户端能否共用一个 Manager？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q44　已有本地接口为何还要提供 Stub？](10-ServiceManager.md#第7节　框架服务接入与发布)
- [Q45　servicemanager 如何从构建进入 main？](10-ServiceManager.md#第7节　框架服务接入与发布)

#### 36.8　请求接收流程

- [Q46　servicemanager 如何接收请求？](10-ServiceManager.md#第8节　请求接收流程)

### [第 37 章　线程调度](11-线程调度.md)

#### 37.1　线程选择与扩容

- [Q1　应用的 Binder 线程从哪里来？](11-线程调度.md#第1节　线程选择与扩容)
- [Q2　驱动如何选择接收线程？](11-线程调度.md#第1节　线程选择与扩容)
- [Q3　主线程调用 AIDL，服务在哪个线程执行？](11-线程调度.md#第1节　线程选择与扩容)
- [Q4　单例 Stub 能保证线程安全吗？](11-线程调度.md#第1节　线程选择与扩容)
- [Q5　Binder 线程池默认有多大？](11-线程调度.md#第1节　线程选择与扩容)
- [Q6　驱动如何通知线程池扩容？](11-线程调度.md#第1节　线程选择与扩容)

#### 37.2　等待与线程池容量

- [Q7　普通线程为何也在驱动线程树中？](11-线程调度.md#第2节　等待与线程池容量)
- [Q8　线程休眠时如何避免错过唤醒？](11-线程调度.md#第2节　等待与线程池容量)
- [Q9　线程池已满会立即报错吗？](11-线程调度.md#第2节　等待与线程池容量)
- [Q10　扩容为何区分已请求和已启动线程？](11-线程调度.md#第2节　等待与线程池容量)
- [Q11　主线程和扩容线程如何登记？](11-线程调度.md#第2节　等待与线程池容量)
- [Q12　共用进程的服务会争用线程吗？](11-线程调度.md#第2节　等待与线程池容量)
- [Q13　线程池大小如何按负载估算？](11-线程调度.md#第2节　等待与线程池容量)

#### 37.3　嵌套调用与优先级

- [Q14　同步回调为何能重入原线程？](11-线程调度.md#第3节　嵌套调用与优先级)
- [Q15　持锁跨进程调用有何风险？](11-线程调度.md#第3节　嵌套调用与优先级)
- [Q16　同步事务如何继承优先级？](11-线程调度.md#第3节　嵌套调用与优先级)
- [Q17　服务节点的最低调度策略有什么用？](11-线程调度.md#第3节　嵌套调用与优先级)
- [Q18　setInheritRt 会让所有线程实时运行吗？](11-线程调度.md#第3节　嵌套调用与优先级)
- [Q19　嵌套调用返回后谁恢复优先级？](11-线程调度.md#第3节　嵌套调用与优先级)

#### 37.4　回调与监听器

- [Q20　客户端退出后为何收不到回调？](11-线程调度.md#第4节　回调与监听器)
- [Q21　AIDL 如何反向回调客户端？](11-线程调度.md#第4节　回调与监听器)
- [Q22　回调为何早于注册返回？](11-线程调度.md#第4节　回调与监听器)
- [Q23　注册返回代表单向回调已完成吗？](11-线程调度.md#第4节　回调与监听器)
- [Q24　RemoteCallbackList 如何管理回调？](11-线程调度.md#第4节　回调与监听器)
- [Q25　如何避免一个失效回调中断广播？](11-线程调度.md#第4节　回调与监听器)
- [Q26　静态单例能跨进程共享监听器吗？](11-线程调度.md#第4节　回调与监听器)

#### 37.5　单向排队与冻结

- [Q27　oneway 为何仍会阻塞？](11-线程调度.md#第5节　单向排队与冻结)
- [Q28　同一节点的单向事务如何保序？](11-线程调度.md#第5节　单向排队与冻结)
- [Q29　单向写入后为何可能读到旧值？](11-线程调度.md#第5节　单向排队与冻结)
- [Q30　慢回调何时阻塞其他监听器？](11-线程调度.md#第5节　单向排队与冻结)
- [Q31　驱动何时报告单向事务过多？](11-线程调度.md#第5节　单向排队与冻结)
- [Q32　进程冻结后如何处理同步和单向事务？](11-线程调度.md#第5节　单向排队与冻结)

#### 37.6　超时与性能验证

- [Q33　客户端超时会取消事务吗？](11-线程调度.md#第6节　超时与性能验证)
- [Q34　增加线程为何没提高单向调用吞吐量？](11-线程调度.md#第6节　超时与性能验证)
- [Q35　如何区分排队和执行耗时？](11-线程调度.md#第6节　超时与性能验证)
- [Q36　异步转发后还能保证事件顺序吗？](11-线程调度.md#第6节　超时与性能验证)

### [第 38 章　安全机制](12-安全机制.md)

#### 38.1　身份传递与恢复

- [Q1　oneway 为何能取 UID 却取不到 PID？](12-安全机制.md#第1节　身份传递与恢复)
- [Q2　多级调用中服务端看到谁的 UID？](12-安全机制.md#第1节　身份传递与恢复)
- [Q3　何时清除和恢复调用身份？](12-安全机制.md#第1节　身份传递与恢复)
- [Q4　只在绑定或分派时鉴权够吗？](12-安全机制.md#第1节　身份传递与恢复)
- [Q5　Binder 服务能相信请求里的 UID 吗？](12-安全机制.md#第1节　身份传递与恢复)
- [Q6　UID、PID 和 SID 分别说明什么？](12-安全机制.md#第1节　身份传递与恢复)

#### 38.2　调用方核验

- [Q7　Native 服务如何读取调用方安全上下文？](12-安全机制.md#第2节　调用方核验)
- [Q8　为什么不能用 WorkSource 做鉴权？](12-安全机制.md#第2节　调用方核验)
- [Q9　调用方包名怎样核验？](12-安全机制.md#第2节　调用方核验)
- [Q10　调用权限检查何时会检查自身？](12-安全机制.md#第2节　调用方核验)
- [Q11　嵌套清除调用身份如何恢复？](12-安全机制.md#第2节　调用方核验)

#### 38.3　服务注册与访问控制

- [Q12　普通应用为何不能直接发布系统服务？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q13　为何 shell 能查到服务而应用不能？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q14　allowIsolated 允许谁访问？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q15　为何终端能注册而 init 启动失败？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q16　为何还要配置 service_contexts？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q17　能找到服务为何仍无法调用？](12-安全机制.md#第3节　服务注册与访问控制)
- [Q18　SELinux 如何区分调用和转交引用？](12-安全机制.md#第3节　服务注册与访问控制)

#### 38.4　数据与诊断权限

- [Q19　传递文件描述符要检查什么？](12-安全机制.md#第4节　数据与诊断权限)
- [Q20　接口令牌能代替权限吗？](12-安全机制.md#第4节　数据与诊断权限)
- [Q21　enforceNoDataAvail 能发现什么？](12-安全机制.md#第4节　数据与诊断权限)
- [Q22　如何减少敏感 Parcel 的内存残留？](12-安全机制.md#第4节　数据与诊断权限)
- [Q23　诊断接口需要单独鉴权吗？](12-安全机制.md#第4节　数据与诊断权限)

#### 38.5　用户、显示与车辆权限

- [Q24　跨用户调用如何判断权限？](12-安全机制.md#第5节　用户、显示与车辆权限)
- [Q25　座舱显示屏能代表调用者身份吗？](12-安全机制.md#第5节　用户、显示与车辆权限)
- [Q26　车辆属性读写为何要分别授权？](12-安全机制.md#第5节　用户、显示与车辆权限)

### [第 39 章　跨域通信](13-跨域通信.md)

#### 39.1　通信域与容器边界

- [Q1　同用 /dev/binder 为何查不到服务？](13-跨域通信.md#第1节　通信域与容器边界)
- [Q2　容器与宿主机共享服务表吗？](13-跨域通信.md#第1节　通信域与容器边界)
- [Q3　跨分区和跨虚拟机有何区别？](13-跨域通信.md#第1节　通信域与容器边界)

#### 39.2　稳定接口与分区

- [Q4　AIDL HAL 为何能使用框架 Binder？](13-跨域通信.md#第2节　稳定接口与分区)
- [Q5　VINTF 声明了 HAL 实例，为什么客户端仍拿不到服务？](13-跨域通信.md#第2节　稳定接口与分区)
- [Q6　@VintfStability 单独使用够吗？](13-跨域通信.md#第2节　稳定接口与分区)
- [Q7　为何厂商原生服务优先用 NDK 后端？](13-跨域通信.md#第2节　稳定接口与分区)
- [Q8　BpBinder 为何拒绝稳定性不匹配的调用？](13-跨域通信.md#第2节　稳定接口与分区)

#### 39.3　车辆接口与数据通道

- [Q9　CarService 如何选择车辆接口后端？](13-跨域通信.md#第3节　车辆接口与数据通道)
- [Q10　迁移 AIDL VHAL 要回归哪些行为？](13-跨域通信.md#第3节　车辆接口与数据通道)
- [Q11　IVehicle.getValues 返回时已有结果吗？](13-跨域通信.md#第3节　车辆接口与数据通道)
- [Q12　VHAL 为何还要传共享内存描述符？](13-跨域通信.md#第3节　车辆接口与数据通道)
- [Q13　VHAL 的采样率等于界面刷新率吗？](13-跨域通信.md#第3节　车辆接口与数据通道)
- [Q14　FMQ、共享内存和 Binder 怎么选？](13-跨域通信.md#第3节　车辆接口与数据通道)

#### 39.4　虚拟机与远程调用

- [Q15　Binder RPC 与内核 Binder 有何区别？](13-跨域通信.md#第4节　虚拟机与远程调用)
- [Q16　RpcServer 和 RpcSession 如何分工？](13-跨域通信.md#第4节　虚拟机与远程调用)
- [Q17　Binder RPC 怎样跨虚拟机连接？](13-跨域通信.md#第4节　虚拟机与远程调用)
- [Q18　RPC 调用成功为何收不到异步回调？](13-跨域通信.md#第4节　虚拟机与远程调用)
- [Q19　跨虚拟机能直接沿用 Android UID 吗？](13-跨域通信.md#第4节　虚拟机与远程调用)
- [Q20　Binder 能直接把句柄发给 MCU 吗？](13-跨域通信.md#第4节　虚拟机与远程调用)

### [第 40 章　稳定性治理](14-稳定性治理.md)

#### 40.1　对象存活与死亡事件

- [Q1　存活检查、探测和死亡监听有何区别？](14-稳定性治理.md#第1节　对象存活与死亡事件)
- [Q2　AMS 为什么监听应用死亡？](14-稳定性治理.md#第1节　对象存活与死亡事件)
- [Q3　死亡事件如何到达 binderDied？](14-稳定性治理.md#第1节　对象存活与死亡事件)
- [Q4　死亡通知与重连冲突怎么办？](14-稳定性治理.md#第1节　对象存活与死亡事件)
- [Q5　绑定服务后还要监听死亡吗？](14-稳定性治理.md#第1节　对象存活与死亡事件)
- [Q6　驱动会保存 Java 死亡接收器吗？](14-稳定性治理.md#第1节　对象存活与死亡事件)

#### 40.2　监听与代理生命周期

- [Q7　多个监听器共用一次死亡通知吗？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q8　收到死亡通知为何还要确认？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q9　客户端和服务端如何互相监听死亡？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q10　死亡监听为何防不住页面订阅泄漏？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q11　频繁注册为何增加系统进程代理数？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q12　代理计数为何有两组阈值？](14-稳定性治理.md#第2节　监听与代理生命周期)
- [Q13　页面退出时注销失败怎么办？](14-稳定性治理.md#第2节　监听与代理生命周期)

#### 40.3　断连恢复与订阅

- [Q14　注销后如何丢弃旧事件？](14-稳定性治理.md#第3节　断连恢复与订阅)
- [Q15　服务重启后为何能查询却无回调？](14-稳定性治理.md#第3节　断连恢复与订阅)
- [Q16　CarService 重启后如何恢复订阅？](14-稳定性治理.md#第3节　断连恢复与订阅)
- [Q17　VHAL 失联时能继续显示旧值吗？](14-稳定性治理.md#第3节　断连恢复与订阅)
- [Q18　如何避免服务恢复时集中重连？](14-稳定性治理.md#第3节　断连恢复与订阅)
- [Q19　怎样验证重连逻辑没有泄漏？](14-稳定性治理.md#第3节　断连恢复与订阅)

#### 40.4　请求重试与异常传播

- [Q20　同步写失败能直接重试吗？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q21　如何用请求 ID 防止重复写入？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q22　系统服务的 RemoteException 如何传给调用方？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q23　服务异常能传回客户端吗？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q24　服务中途抛异常会返回半份结果吗？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q25　自定义异常能像参数异常一样传递吗？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q26　为何捕获不到单向调用的远端异常？](14-稳定性治理.md#第4节　请求重试与异常传播)
- [Q27　用默认值掩盖异常有何风险？](14-稳定性治理.md#第4节　请求重试与异常传播)

#### 40.5　事务错误与版本兼容

- [Q28　对象死亡和事务过大如何区分？](14-稳定性治理.md#第5节　事务错误与版本兼容)
- [Q29　按 Home 键为何触发事务过大异常？](14-稳定性治理.md#第5节　事务错误与版本兼容)
- [Q30　AIDL 升级后如何排查解码错误？](14-稳定性治理.md#第5节　事务错误与版本兼容)
- [Q31　小请求失败是回复过大还是并发占满？](14-稳定性治理.md#第5节　事务错误与版本兼容)

#### 40.6　车辆请求与部分失败

- [Q32　车控写入超时后能否自动补发？](14-稳定性治理.md#第6节　车辆请求与部分失败)
- [Q33　如何处理 VHAL 的迟到结果？](14-稳定性治理.md#第6节　车辆请求与部分失败)
- [Q34　批量车控部分失败怎么办？](14-稳定性治理.md#第6节　车辆请求与部分失败)

#### 40.7　跨会话恢复与过载保护

- [Q35　休眠唤醒后如何处理旧事务？](14-稳定性治理.md#第7节　跨会话恢复与过载保护)
- [Q36　切换用户时如何隔离旧回调？](14-稳定性治理.md#第7节　跨会话恢复与过载保护)
- [Q37　慢客户端如何避免拖垮分发服务？](14-稳定性治理.md#第7节　跨会话恢复与过载保护)
- [Q38　大量客户端如何共享车辆订阅？](14-稳定性治理.md#第7节　跨会话恢复与过载保护)
- [Q39　下游服务反复超时如何保护上游？](14-稳定性治理.md#第7节　跨会话恢复与过载保护)

### [第 41 章　性能与诊断](15-性能与诊断.md)

#### 41.1　诊断入口与事务记录

- [Q1　没有 debugfs 如何查驱动状态？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q2　如何区分未完成事务和历史失败？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q3　如何从快照看等待和积压？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q4　如何区分请求失败和回复失败？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q5　冻结状态中的 sync_recv 为 3 表示什么？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q6　事务码能还原方法和参数吗？](15-性能与诊断.md#第1节　诊断入口与事务记录)
- [Q7　debug_mask 和 stats 有何区别？](15-性能与诊断.md#第1节　诊断入口与事务记录)

#### 41.2　引用关系与线程快照

- [Q8　Binder 对象创建量增长就是泄漏吗？](15-性能与诊断.md#第2节　引用关系与线程快照)
- [Q9　如何从 ref 找到目标 node？](15-性能与诊断.md#第2节　引用关系与线程快照)
- [Q10　节点的引用标志和计数能相加吗？](15-性能与诊断.md#第2节　引用关系与线程快照)
- [Q11　事务日志中的 size 100:0 表示什么？](15-性能与诊断.md#第2节　引用关系与线程快照)
- [Q12　目标线程号为 0 说明进程已退出吗？](15-性能与诊断.md#第2节　引用关系与线程快照)
- [Q13　如何从引用快照追查监听器泄漏？](15-性能与诊断.md#第2节　引用关系与线程快照)

#### 41.3　服务诊断与调用统计

- [Q14　dumpsys 如何进入服务的 dump 方法？](15-性能与诊断.md#第3节　服务诊断与调用统计)
- [Q15　dump 和 onShellCommand 如何选？](15-性能与诊断.md#第3节　服务诊断与调用统计)
- [Q16　BinderCallsStats 能解释单次卡顿吗？](15-性能与诊断.md#第3节　服务诊断与调用统计)
- [Q17　如何分别观测 Java 出站和入站事务？](15-性能与诊断.md#第3节　服务诊断与调用统计)
- [Q18　StrictMode 能发现所有慢 IPC 吗？](15-性能与诊断.md#第3节　服务诊断与调用统计)

#### 41.4　排队、饥饿与调度

- [Q19　服务线程在运行，请求为何还在排队？](15-性能与诊断.md#第4节　排队、饥饿与调度)
- [Q20　线程记录很多为何仍无空闲线程？](15-性能与诊断.md#第4节　排队、饥饿与调度)
- [Q21　如何区分线程池饥饿、锁竞争和死锁？](15-性能与诊断.md#第4节　排队、饥饿与调度)
- [Q22　线程池饥饿日志中的 350 毫秒指什么？](15-性能与诊断.md#第4节　排队、饥饿与调度)
- [Q23　Watchdog 卡在 BinderThreadMonitor 说明什么？](15-性能与诊断.md#第4节　排队、饥饿与调度)
- [Q24　如何验证优先级继承生效？](15-性能与诊断.md#第4节　排队、饥饿与调度)

#### 41.5　耗时分解与追踪

- [Q25　同步调用耗时包括哪些阶段？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q26　FLAG_ONEWAY 警告表示请求被拒吗？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q27　主线程卡在 transactNative 怎么查？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q28　Perfetto 如何记录事务和调度？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q29　调用 120 毫秒，服务只跑 8 毫秒，慢在哪？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q30　如何用 SQL 找最慢的主线程同步调用？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q31　如何关联请求、接收和回复事件？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q32　回调慢在排队还是处理？](15-性能与诊断.md#第5节　耗时分解与追踪)
- [Q33　如何测 Binder 的固定开销？](15-性能与诊断.md#第5节　耗时分解与追踪)

#### 41.6　车载链路优化与验证

- [Q34　后台连接服务为何卡住车机状态栏？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q35　切换蓝牙设备如何避免超时和误清数据？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q36　高频查询何时改用批量接口？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q37　多屏共享数据能省多少次 IPC？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q38　车机开机慢如何定位跨服务依赖？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q39　getValues 已返回为何仍在等？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q40　如何定位车辆信号显示滞后？](15-性能与诊断.md#第6节　车载链路优化与验证)
- [Q41　如何判断 Binder 调优是否引入退化？](15-性能与诊断.md#第6节　车载链路优化与验证)
