# 知识路由

> 新增或修订知识前，先按知识内核选择唯一主题。内容结构与质量验收统一遵守 [WRITING-GUIDE.md](./WRITING-GUIDE.md)。

## 路由表

1. **[Android 与 AAOS](01-android/README.md)** 按组件职责选择一级目录和二级专题。Activity 生命周期归[应用组件](01-android/04-应用框架/01-应用组件/README.md)，启动与 Task 复用归 [ATMS](01-android/03-系统服务/03-ATMS/README.md)，窗口布局归 [WMS](01-android/05-窗口与输入/01-WMS/README.md)，事件分发归 [Input](01-android/05-窗口与输入/03-Input/README.md)。车辆专属机制归 [AAOS](01-android/07-AAOS/README.md)。多系统协作的设计取舍、故障推演和技术答辩归[整车系统设计](01-android/09-整车系统设计/README.md)，单个机制仍归对应子系统。桌面、系统界面和设置分别归 [CarLauncher](01-android/07-AAOS/10-CarLauncher/README.md)、[CarSystemUI](01-android/07-AAOS/09-CarSystemUI/README.md)、[CarSettings](01-android/07-AAOS/11-CarSettings/README.md)，通用实现随对应车机主题对照。未成册的内容在专题索引登记。
2. **操作系统：**平台无关的文件系统、内存、进程和虚拟化进入 [02-os/](02-os)。内核配置、镜像和通用 Linux 启动进入 [Linux 构建与启动](02-os/05-Linux构建与启动/README.md)。Linux 系统与内核数据结构进入 [Linux 内核](02-os/06-Linux内核/README.md)。通用设备驱动、串口与中断进入[输入输出管理](02-os/08-输入输出管理/README.md)。通用套接字接口与 Unix 域套接字同归 [03-进程与通信/](02-os/03-进程与通信/README.md)。Android 的具体实现仍进入 `01-android/`。
3. **网络协议：**平台无关的分层、DNS、TLS、TCP/IP、NAT 等进入 [03-network/](03-network)。TLS 的密码学构成与攻击史进入 [09-安全/](09-安全)。Android 蓝牙连接与电话簿同步归[蓝牙](01-android/03-系统服务/10-蓝牙/README.md)。Android 网络栈与通用连接实现进入 [网络与连接](01-android/03-系统服务/09-网络/README.md)。
4. **编程语言：**语言语法、类型系统、集合、并发、反射与标准库进入 [04-language/](04-language)，再按该目录 README 分发到具体语言。
5. **设计：**语言和平台无关的心智模型、设计模式与设计原则进入 [05-design/](05-design)。平台专属设计进入对应平台主题册。
6. **测试：**跨平台测试概念、策略与方法进入 [06-testing/](06-testing)。Android 专属测试机制进入 `01-android/` 的对应主题册。
7. **开发工具：**跨项目复用的工具语义与使用方法进入 [07-devtools/](07-devtools)。
8. **项目经验：**跨项目仍成立的阶段判断、度量、流程和协作规则进入 [08-项目经验/](08-项目经验/)。技术机制进入相应技术主题，单次排查过程进入仓库根目录 `issue/`。
9. **密码与安全：**平台无关的密码学原语（对称与公钥密码及模式、单向散列函数、消息认证码、数字签名、证书、密钥、随机数）与组合协议（PGP、SSL/TLS 的密码学视角）进入 [09-安全/](09-安全)。Keystore、证书锁定、AVB 等 Android 实现进入 `01-android/` 对应目录；操作系统访问控制与程序威胁进入 `02-os/07-保护与安全/`。
10. **数据结构与算法：**平台与语言无关的复杂度分析、线性结构、哈希表、树与红黑树、堆与图、排序及经典算法思想进入 [10-数据结构与算法/](10-数据结构与算法/README.md)。Linux 内核侵入式容器接口进入 `02-os/06-Linux内核/`；Java/C++ 标准库容器实现进入 `04-language/`；Android 与 Binder 中的具体应用进入 `01-android/`。

## 裁决规则

1. **按知识内核路由：**示例使用某个平台或语言，不代表知识属于该平台或语言。
2. **优先归并：**先检查候选主题册的边界和已有问题。能并入已有问题时不新建重复题目或文件。
3. **只保留一个正文：**相邻主题需要不同视角时使用交叉引用，不复制同一答案。
4. **边界仍不明确时暂停写入：**列出候选主题及差异，由用户决定唯一落点。
