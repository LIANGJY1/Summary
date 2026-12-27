# AVF 虚拟化与平台 AI 服务

> 聚焦 AVF（Android Virtualization Framework）组件边界、Microdroid 能力、pKVM 内存保护、虚拟化性能诊断，以及 Android 平台 AI 分层、NNAPI、ML Kit GenAI 与 AppFunctions。

## 第一章 AVF 虚拟化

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

## 第二章 平台 AI 服务

**Q5: [learning] 端侧模型和云端推理怎么选？**

先确定数据能否离开设备、是否必须离线运行，再看模型定制需求与目标设备覆盖。芯片有 NPU 并不意味着应用能直接使用它。

1. **系统共享模型**：任务与机型受支持时，可通过 ML Kit GenAI 使用 AICore 管理的模型。部署前核对语言、模型可用性与配额，不能假定 AOSP 车机预装了 Google 组件。
2. **应用自带运行时**：需要控制模型版本或离线部署时，可选 LiteRT 或厂商 SDK。delegate 把支持的算子交给硬件后端，其余算子可能回退 CPU，应在目标设备验证精度、延迟和功耗。
3. **云端推理**：适用于端上资源不足且允许联网处理的任务。要评估网络时延、隐私要求及断网时能保留哪些功能。

例如车机离线语音入口需要在弱网时可用，应先验证本地能力，将依赖网络的扩展功能单独降级。

以离线语音为例，先断网验证核心指令能否完成，再对比首次加载、连续推理的耗时与热机内存。只测模型文件大小会漏掉运行时和中间张量。

**Q6: [learning] NNAPI 弃用后如何判断现有模型能否继续加速？**

NNAPI（Neural Networks API）在支持它的设备上仍可运行，但自 Android 15 起已弃用，不应作为新应用的推荐接口。源码或设备上存在 Neural Networks HAL，也不代表应用模型实际运行在 NPU 上。

1. **应用 API 已弃用**：`ANeuralNetworks*` 仅用于兼容存量应用，Android 官方预期未来多数设备可能仅保留 CPU 后端；性能敏感的新需求应迁移至 LiteRT 及其 GPU runtime 等官方路径。
2. **HAL 面向系统实现方**：Android 17 AOSP 仍保留 Neural Networks AIDL HAL 定义，但它是平台与驱动间的系统接口，普通应用不应直接绑定 HAL AIDL 作为跨设备方案。
3. **算子回退与拆分损耗**：HAL 存在不代表驱动支持当前模型的全部算子 → 不支持的算子会回退到 CPU，计算图在 CPU 与加速器之间拆分产生的数据拷贝与同步也可能抵消加速收益。

接入与验证方式：通过 LiteRT、ML Kit 或厂商公开支持的 SDK 接入，并在目标设备上确认算子的实际执行后端，实测端到端延迟、吞吐与功耗，不能以“API 存在”或“HAL 存在”推断 NPU 加速成立。

依据为 Android Developers《NNAPI migration guide》。

**Q7: [learning] 调用 ML Kit GenAI 前如何检查运行条件？**

应用在调用前须先检查设备与模型可用状态，并为模型未就绪、前台限制、配额耗尽及模型版本差异设计可恢复的降级路径。

1. **功能与交付边界**：ML Kit GenAI 提供摘要、校对、改写、图像描述、语音识别和 Prompt 等高层 API，仅覆盖部分兼容设备与语言；AICore 是 Google 提供的系统组件，不属于 AOSP 强制要求，也不同于平台侧 `android.app.ondeviceintelligence` 系统 API。
2. **模型就绪状态**：调用前按具体 API 查询状态（不可用、可下载、下载中、已可用），未就绪时提供下载进度、失败重试或降级方案，避免界面无限等待。
3. **仅限最前台执行**：推理只允许在应用处于最前台时运行；退到后台（含通过前台服务调用）可能收到 `BACKGROUND_USE_BLOCKED`。
4. **单应用配额限制**：AICore 按应用限制频率与电量配额，超限可能返回 `BUSY` 或 `PER_APP_BATTERY_USE_QUOTA_EXCEEDED` → 对可重试错误做退避重试并提供取消与失败提示，增加线程池无法绕开配额。
5. **模型版本差异**：不同设备上的 Gemini Nano 基础模型版本可能不同，同一提示的输出存在差异，质量评估须覆盖目标机型与模型版本。
6. **流式输出收益边界**：流式接口可提前返回首段内容、改善首字响应时间，但不会减少总计算量或保证总耗时更短。

**Q8: [learning] AppFunctions 如何限制函数调用与执行线程？**

AppFunctions（Android 16/API 36 引入，Android 17/API 37 新增运行时注册，目前标注为实验预览）是受权限与包可见性约束的受控功能发现与调用机制，而非任意应用间的通用 RPC 注册表。由于 manifest 服务回调固定运行在主线程、运行时注册回调使用自定义 Executor，线程安排错误会直接导致主线程卡顿或违反回调契约。

权限与能力边界：

1. **权限与可见性隔离**：声明 AppFunctionService 时必须要求 `BIND_APP_FUNCTION_SERVICE`（限制仅系统可绑定），跨包发现与执行另受 `DISCOVER_APP_FUNCTIONS`、`EXECUTE_APP_FUNCTIONS` 或 `EXECUTE_APP_FUNCTIONS_SYSTEM` 及包可见性约束。
2. **仅负责调度不管模型**：AppFunctions 只处理功能声明、发现与受控调用，不负责动态模型加载、版本回滚或推理调度；函数内部若调用 AICore、自带模型或云端，由提供方自行处理可用性与异常。
3. **系统服务启用前提**：AOSP android16-qpr2-release 的 SystemServer 根据 `AppFunctionManagerConfiguration.isSupported(context)` 决定是否启动 AppFunctionManagerService，接入前须确认目标构建已启用。

两类实现入口的线程与生命周期约定：

1. **Manifest 服务入口**：`AppFunctionService.onExecuteFunction()` 由系统在**主线程**调用 → 耗时 I/O、数据库访问与模型推理必须切到工作线程，并捕获异常确保回调完成。
2. **运行时注册入口**：Android 17/API 37 的 `AppFunctionManager.registerAppFunction()` 仍须在 `android.app.appfunctions` 指向的 XML 中声明函数，回调按传入的 `Executor` 执行，不再固定于主线程。
3. **取消与结果契约**：运行时 `AppFunction.onExecuteAppFunction()` 须响应 `CancellationSignal`，并通过 `OutcomeReceiver` 恰好返回一次成功或错误，不可与服务入口的 callback 契约混用。
4. **注册生命周期**：运行时注册绑定进程与 Context 生命周期（进程被冻结时不执行），提供方须持有 `AppFunctionRegistration` 并在组件销毁或功能失效时调用 `unregister()`，防止泄漏与意外触发。

依据：Android Developers 的 AppFunctions 指南、`AppFunctionManager` API 参考与 AOSP android16-qpr2-release 的 SystemServer。
