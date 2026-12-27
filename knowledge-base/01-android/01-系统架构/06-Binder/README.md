# Binder

15 册，478 题。以 Android 13 和内核 5.15 为主。旧版示例单独标明。

[整车场景](#整车场景) · [调用流程](#用一次调用串起整条链路) · [源码入口](#按调用阶段读源码) · [开发任务](#按开发任务查题) · [原文与配图](#学穿-binder-逐篇索引) · [系列题库重构方法](#系列题库重构方法)

## 学习顺序

| 章节 | 考点 | 题数 |
|---|---|---:|
| [01 Binder架构](01-Binder架构.md) | 通信角色、调用链路、整车通信 | 21 |
| [02 Binder驱动](02-Binder驱动.md) | 设备与初始化、open 与进程接入、驱动配置与退出 | 33 |
| [03 Binder对象](03-Binder对象.md) | 内核对象、身份与生命周期、索引与锁 | 30 |
| [04 Binder内存](04-Binder内存.md) | 映射与一次拷贝、缓冲分配 | 24 |
| [05 Binder事务](05-Binder事务.md) | 命令与事务栈、对象与文件传递、C 示例与失败清理 | 41 |
| [06 libbinder](06-libbinder.md) | 进程与线程、代理与分派、NDK Binder、模块结构与构建 | 35 |
| [07 JavaBinder](07-JavaBinder.md) | 运行时与 JNI、对象映射与调用、本地接口与框架事务 | 23 |
| [08 Parcel](08-Parcel.md) | 数据布局、对象与生命周期、大数据传输 | 26 |
| [09 AIDL](09-AIDL.md) | 接口与参数、Java 与 C++ 互调、稳定接口与版本 | 38 |
| [10 ServiceManager](10-ServiceManager.md) | 服务发现、C 版服务目录、系统服务开发 | 45 |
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

- 代理对象数量持续增长 → [内存故障](../../03-系统服务/06-内存管理/03-内存故障.md)
- Messenger 与 AIDL 选型 → [Handler 与 Looper](../../04-应用框架/02-消息与线程/01-Handler与Looper.md)
- 进程隔离、虚拟地址空间、用户态/内核态、传统 IPC 与 RPC 概念 → [02-os](../../../02-os/README.md)
- 红黑树、哈希表等通用数据结构原理与选型 → [10-数据结构与算法](../../../10-数据结构与算法/README.md)
- 平台分层与 HAL → [系统架构](../01-Android分层/README.md)
- 跨进程数据共享 → [共享内存](../04-Native/07-共享内存.md)
- ContentProvider 组件契约 → [组件与生命周期](../../04-应用框架/01-应用组件/README.md)
- 同步 Binder 导致的启动/帧率性能归因与 ANR 治理 → [性能优化](../../08-性能与诊断/01-应用性能/README.md)
- Perfetto Flow 等通用观测工具用法 → [诊断工具](../../08-性能与诊断/03-调试工具/README.md)

## 系列题库重构方法

这套方法面向[题库的成长目标](../../../README.md)，即成为 **Android 整车资深系统专家（AAOS System Expert）**。学完一个专题，应该能独立画出关键链路，解释设计取舍，拿证据区分故障原因，并设计能在整车上验证的改进方案。

这里记录 Binder 的重构案例和迁移步骤。知识归属查[知识路由](../../../ROUTING.md)，写作与逐题验收统一按[写作规范](../../../WRITING-GUIDE.md)执行。其他专题可以沿用分析过程，册数、题量和技术分层由专题本身决定。

### 可直接复制的任务模板

**日常简版**

> 参照 [Binder 系列题库重构方法](#系列题库重构方法)，从 Android 整车资深系统专家的角度，逐题审查并直接优化〈目录〉。保持平铺、少章节、短题干，保护已掌握题，补齐机制、源码、实战和验证，最后同步索引并报告缺口。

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
