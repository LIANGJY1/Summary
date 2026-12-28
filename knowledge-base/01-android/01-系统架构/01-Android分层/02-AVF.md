# 第 2 章　AVF

[上一章](01-Android分层.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-端侧AI.md)

## 第1节　虚拟化架构与负载

**Q1: [learning] Android 17 的 AVF 如何分工管理虚拟机？**

AVF 由宿主服务管理虚拟机，crosvm 运行客户机，pKVM 保护受保护虚拟机的私有内存。客户机启动与宿主服务运行是两条不同的生命周期。

1. **framework-virtualization**：宿主应用侧框架 API（如 VirtualMachineManager 与 VirtualMachine），为有权限的应用提供管理虚拟机的入口并与宿主服务通信。
2. **virtmgr**：Android 17 中的 Rust 管理进程，对外承接 VirtualizationService 接口，负责虚拟机生命周期、镜像与文件描述符准备，并拉起和监控 VMM（单个管理进程可托管多台虚拟机，拓扑以目标分支实现为准）。
3. **VirtualizationServiceInternal**：Android 17 AOSP 供宿主内部组件调用的全局服务，负责 CID（Context ID）分配、全局资源与统计等跨实例管理，独立于面向客户端的 virtmgr。
4. **crosvm**：Rust 编写的 VMM，负责分配虚拟机内存、创建 vCPU（virtual CPU）线程并实现 virtio 虚拟设备后端，通过 KVM（Kernel-based Virtual Machine）接口运行客户机。
5. **pKVM（protected KVM）**：运行在 Arm EL2 的 KVM hypervisor 扩展，执行物理页所有权管理，阻断宿主及其他虚拟机访问 pVM（protected VM，受保护虚拟机）私有内存。
6. **pvmfw**：pVM 启动后首先执行的固件，校验客户机启动镜像并派生实例专属秘密；AVF 客户机不限于 Microdroid，但均须满足启动与签名要求。
7. **Microdroid**：运行在 pVM 内的轻量客户机操作系统，提供验证启动与精简用户空间以执行 payload，不是宿主 Android 的进程或普通应用容器。

依据为 AOSP《Android Virtualization Framework》及 Android 17 的 Virtualization 模块。

**Q2: [learning] Microdroid 能运行哪些负载？**

Microdroid 提供精简的 Android 用户空间，适合运行隔离的原生负载。依赖完整应用框架、图形界面或专用加速器的程序需要另外验证运行条件。

1. **执行环境**：负载启动器可加载 APK 内的原生二进制和共享库，使用 Bionic 与部分 NDK 接口。启用 ART APEX 后可使用部分 Java 核心能力，但不能假设存在完整 android.* 框架。
2. **通信与诊断**：可用基于 vsock 的 Binder RPC 与宿主通信，文件交换需按共享及完整性要求设计。调试工具是否可用取决于镜像配置。
3. **硬件依赖**：GPU 或 NPU 直通并非默认能力。部署推理负载前需验证虚拟设备、客户机驱动与产品隔离策略。

依据为 AOSP《Microdroid》。

## 第2节　内存隔离与性能归因

**Q3: [learning] pKVM 如何保护 protected VM 的私有内存？**

pKVM 通过 hypervisor 跟踪物理页所有权并在 Stage-2 页表中强制隔离访问权限，核心保证是 pVM 私有内存的**保密性**与**完整性**，但**不保证可用性**，也不自动覆盖持久化存储完整性。

pKVM 的隔离与内存流转机制：

1. **所有权与保密性**：未获页所有者授权，宿主或其他 pVM 均无法映射其私有页；配合满足要求的平台硬件与 IOMMU，DMA 设备同样受限。
2. **状态完整性**：pVM 之间无法未经同意篡改彼此内存或 CPU 状态，宿主也无法凭旧虚拟地址映射绕过物理页所有权检查。
3. **显式共享与开销**：客户机与宿主交互（如 virtio 通信）须将页面显式共享 → 私有数据移入共享区往往伴随拷贝与缓存维护，增加 I/O 成本。
4. **受控页面回收**：pVM 私有页不能被宿主当作普通匿名页随意换出或合并；仅在 pVM 经 `relinquish` 主动归还或销毁清理后，宿主才可重新接管。

隔离范围还有两项限制。

1. **不保证可用性**：宿主仍控制物理 CPU 调度与资源分配，可以延迟调度、扣留虚拟设备、抢占或直接终止 pVM。
2. **不自动保护外部存储**：虚拟磁盘、持久化状态与外部输入仍须依赖 适合相应场景的 dm-verity、AuthFS 或认证存储机制验证完整性。

**Q4: [learning] 为什么 pVM 性能分析需要同时采集宿主与客户机轨迹？**

客户机轨迹可以显示执行间隙，但无法观察宿主调度器是否抢占了 vCPU 线程，也看不到 VMM 在宿主侧处理虚拟设备的耗时。

vCPU 与 VM exit 的主要成本来源：

1. **宿主 vCPU 调度**：每个 vCPU 对应一个 VMM 宿主线程 → 宿主调度器可随时抢占它，且受宿主侧 affinity、cpuset 与 uclamp 配置影响，客户机调度器无法保证物理 CPU 供给。
2. **虚拟机退出处理**：vCPU 触发需宿主介入的事件后会退出客户机，切入宿主内核或 VMM 用户空间完成 MMIO（Memory-Mapped I/O）仿真、虚拟设备请求或中断处理。
3. **virtio 通信开销**：数据走共享 virtqueue，控制与通知路径还涉及 MMIO、eventfd/epoll 与中断（含中断合并）→ 实际退出频率取决于批处理策略与队列深度，一次 I/O 不必然等于一次完整 VM exit。
4. **pVM 共享边界拷贝**：私有页与共享缓冲区之间的数据搬运及缓存维护会额外消耗 CPU 与内存带宽，拉高吞吐成本与尾延迟。

定位方法：将客户机 Perfetto 时间线与宿主 crosvm/vCPU 线程调度、VMM 事件和虚拟设备耗时联合对齐，统计单位业务数据对应的退出、通知与唤醒次数。脱离设备型号、频点与负载分布时，不要把固定微秒数或 syscall 倍数当作平台常数。
