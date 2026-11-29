# 附录 B 术语表

按英文名称或标识符的字母顺序查阅，忽略大小写。定义以本书的 Android 13 语境为准。展开实现或判断产品差异时，打开右侧的机制章节。看到命令输出中的字段时，从第 18 章寻找对应样例。

| 术语 | 含义 | 机制说明 |
| --- | --- | --- |
| A/B 槽位 | 带槽位的分区有 `_a`、`_b` 两套名称。更新准备目标槽位，重启尝试目标槽位，未达到启动条件时可回退。 | [8.6](08-线刷：fastboot怎样把镜像写进分区.md#86-ab-槽位与-misc-分区) |
| ABX | Android Binary XML，Android 的二进制 XML 格式。Android 13 的包记录文件默认以这种格式写入，可用 abx2xml 解码。 | [18.3.5](18-验证手册.md#1835-包记录文件) |
| APEX | Android Pony Express，Android 原生组件的封装格式，由 apexd 验证并挂载，运行时通常出现在 `/apex`。 | [3.7](03-分区与块设备：存储空间怎样划分.md#37-apex既是文件又是分区) |
| AVB | Android Verified Boot，Android 的验证启动机制。用签名、哈希和回滚索引建立验证链。 | [7.1](07-校验与签名：镜像怎样获得设备信任.md#71-要解决的问题与-avb-的思路) |
| BCB | Bootloader Control Block，位于 `misc` 开头的引导通信区。bootloader、recovery 和系统用它传递启动与恢复信息。 | [8.13](08-线刷：fastboot怎样把镜像写进分区.md#813-深入misc-分区与-bcb-布局) |
| bootconfig | 内核支持的启动配置形式，可用键值传递部分原由 kernel cmdline 传递的启动参数。 | [11.17](11-init第一阶段：先让系统分区可读.md#1117-深入fstab挂载分区与切换根) |
| bootloader_control | A/B 槽位控制结构，存放在 `bootloader_message_ab` 的 `slot_suffix` 区域。 | [9.9](09-OTA：不接线怎样换掉整个系统.md#99-深入bootloader_control-与-slot_metadata) |
| CE | Credential Encrypted，凭证加密存储。对应用户解锁后可访问。 | [17.1](17-应用数据与存储视图：同一个包为什么有多个路径.md#171-路径是怎么拼出来的) |
| chain partition | 链式分区描述符，给出另一分区的名称、预期公钥和回滚索引位置。 | [7.11](07-校验与签名：镜像怎样获得设备信任.md#711-深入vbmeta-头与描述符结构) |
| COW | Copy-On-Write，写时复制。Virtual A/B 用快照保存变化的块，重启后再合并。 | [9.4](09-OTA：不接线怎样换掉整个系统.md#94-virtual-ab-快照生命周期) |
| DE | Device Encrypted，设备加密存储。用户凭证解锁前也可在 Direct Boot 期间访问。 | [17.1](17-应用数据与存储视图：同一个包为什么有多个路径.md#171-路径是怎么拼出来的) |
| DeltaPerformer | `update_engine` 中按顺序应用 payload 操作的类。 | [9.10](09-OTA：不接线怎样换掉整个系统.md#910-深入deltaperformer) |
| device-mapper | Linux 块设备映射框架。一个虚拟块设备可以用多个目标描述如何处理其扇区。 | [3.14](03-分区与块设备：存储空间怎样划分.md#314-深入device-mapper-与-dm-linear) |
| Direct Boot | Android 启动后、用户凭证解锁前支持部分应用组件运行的机制。该阶段可使用 DE 存储。 | [17.1](17-应用数据与存储视图：同一个包为什么有多个路径.md#171-路径是怎么拼出来的) |
| dm-linear | device-mapper 的线性目标，把逻辑设备的一段扇区映射到底层设备的连续扇区。 | [3.14.1](03-分区与块设备：存储空间怎样划分.md#3141-dm-linear) |
| dm-snapshot | device-mapper 的快照目标，用原设备及 COW 设备提供快照视图。 | [9.4](09-OTA：不接线怎样换掉整个系统.md#94-virtual-ab-快照生命周期) |
| dm-verity | device-mapper 的完整性校验目标，按哈希树校验读取数据。 | [11.16](11-init第一阶段：先让系统分区可读.md#1116-深入android-侧验签与-dm-verity-建立) |
| dtbo | Device Tree Blob Overlay，设备树覆盖数据，用来给基础设备树应用特定硬件配置。 | [7.9](07-校验与签名：镜像怎样获得设备信任.md#79-深入引导分区分工与构建判定) |
| extent | liblp 逻辑分区元数据中描述一段逻辑扇区的记录，类型包括 linear 和 zero。 | [3.13.2](03-分区与块设备：存储空间怎样划分.md#3132-元数据头分区项与-extent) |
| fastboot | 主机工具名，也是主机与设备间的烧录协议名。设备端可由 bootloader 或 fastbootd 实现。 | [8.9](08-线刷：fastboot怎样把镜像写进分区.md#89-深入协议报文与驱动) |
| fastbootd | 运行在 recovery 用户空间的 fastboot 服务端，支持操作动态分区。 | [8.12](08-线刷：fastboot怎样把镜像写进分区.md#812-深入fastbootd-判定与进入) |
| FBE | File-Based Encryption，文件级加密。Android 以此提供 CE 和 DE 等不同的密钥访问窗口。 | [13.2](13-数据分区就绪：挂载与加密.md#132-fstab-的-data-行两层加密) |
| FEC | Forward Error Correction，前向纠错数据。dm-verity 在配置了 FEC 时可尝试修复部分损坏。 | [11.16](11-init第一阶段：先让系统分区可读.md#1116-深入android-侧验签与-dm-verity-建立) |
| first_stage_mount | fstab 的 fs_mgr 标志，指定首阶段 init 要处理的条目。 | [11.17](11-init第一阶段：先让系统分区可读.md#1117-深入fstab挂载分区与切换根) |
| fs_mgr | Android 管理 fstab、分区映射、挂载和加密接入的库。 | [11.17](11-init第一阶段：先让系统分区可读.md#1117-深入fstab挂载分区与切换根) |
| fscrypt | Linux 内核的文件系统加密框架。Android 的用户 CE 和 DE 策略可通过它施加。 | [13.10](13-数据分区就绪：挂载与加密.md#1310-深入post-fs-data-的-rc-动作) |
| fstab | 描述挂载源、挂载点、文件系统类型和标志的配置表。 | [11.17](11-init第一阶段：先让系统分区可读.md#1117-深入fstab挂载分区与切换根) |
| GKI | Generic Kernel Image，通用内核镜像。内核与通用 ramdisk 在哪些镜像中取决于启动镜像版本和产品配置。 | [7.9](07-校验与签名：镜像怎样获得设备信任.md#79-深入引导分区分工与构建判定) |
| GPT | GUID Partition Table，物理块设备上的一种磁盘分区表格式。 | [3.2](03-分区与块设备：存储空间怎样划分.md#32-分区表给一段存储起名字) |
| HAL | Hardware Abstraction Layer，硬件抽象层。厂商侧的硬件服务实现放在 vendor 分区，通过稳定接口与框架通信。 | [3.4](03-分区与块设备：存储空间怎样划分.md#34-为什么系统被切成五份) |
| hash descriptor | AVB 描述符类型，保存对指定镜像范围计算出的整体哈希。 | [7.11](07-校验与签名：镜像怎样获得设备信任.md#711-深入vbmeta-头与描述符结构) |
| hashtree descriptor | AVB 描述符类型，记录哈希树的位置、块大小、算法和根哈希等参数。 | [7.11](07-校验与签名：镜像怎样获得设备信任.md#711-深入vbmeta-头与描述符结构) |
| init_boot | Android 13 引入的引导分区，支持把通用 ramdisk 单独放置。 | [7.9](07-校验与签名：镜像怎样获得设备信任.md#79-深入引导分区分工与构建判定) |
| initramfs | 供内核解包到 rootfs 的初始根文件系统归档，常用 cpio newc，可带压缩。 | [11.11](11-init第一阶段：先让系统分区可读.md#1111-深入内核解包-initramfs-与启动-init) |
| installd | Android 原生守护进程，执行应用数据目录准备、删除、迁移等文件操作。 | [15.15](15-安装：一个APK怎样进入系统.md#1515-深入数据目录的创建) |
| latemount | fstab 的 fs_mgr 标志，供 `mount_all` 把条目留到 late 阶段处理。 | [13.8](13-数据分区就绪：挂载与加密.md#138-深入mount_all-实现与结果处理) |
| liblp | Android 逻辑分区管理库，负责读取和写入 super 的布局元数据。 | [3.5](03-分区与块设备：存储空间怎样划分.md#35-动态分区在-super-里再切一次) |
| libsnapshot | Android 快照管理库，负责 Virtual A/B 的快照建立、加载及合并状态。 | [9.4](09-OTA：不接线怎样换掉整个系统.md#94-virtual-ab-快照生命周期) |
| misc | bootloader、recovery 和 Android 系统共享的分区，按约定偏移存放引导和恢复信息。 | [8.13](08-线刷：fastboot怎样把镜像写进分区.md#813-深入misc-分区与-bcb-布局) |
| mount_all | init 内建命令，调用 fs_mgr 按 fstab 和 early、late 参数处理挂载。 | [13.8](13-数据分区就绪：挂载与加密.md#138-深入mount_all-实现与结果处理) |
| OTA | Over-the-Air，设备侧交付和应用系统更新的方式。 | [9.3](09-OTA：不接线怎样换掉整个系统.md#93-update_engine-与-payload-操作) |
| PMS | PackageManagerService，Android 框架中负责包扫描、登记及协调安装和卸载的系统服务。 | [14.1](14-包扫描：系统怎样认出预置应用.md#141-从-zygote-到-pms) |
| ramdisk | 在引导镜像语境下，指内核启动时接收的初始根内容载荷。启动后可由内核展开成内存目录树。 | [11.11](11-init第一阶段：先让系统分区可读.md#1111-深入内核解包-initramfs-与启动-init) |
| rollback index | AVB 回滚索引，验证阶段与设备保存的索引比较，以限制回退到较旧版本。 | [7.11](07-校验与签名：镜像怎样获得设备信任.md#711-深入vbmeta-头与描述符结构) |
| RRO | Runtime Resource Overlay，运行时资源覆盖。以独立模块参与构建和预置，为目标包提供资源覆盖。 | [5.4](05-构建期：模块怎样进入分区.md#54-产品配置哪些模块参与构建) |
| slot_metadata | bootloader 控制结构中的每槽位元数据，包含优先级、剩余尝试次数和启动成功位。 | [9.9](09-OTA：不接线怎样换掉整个系统.md#99-深入bootloader_control-与-slot_metadata) |
| snapuserd | Virtual A/B 快照 I/O 和合并路径使用的用户态守护进程。 | [9.5](09-OTA：不接线怎样换掉整个系统.md#95-合并与-snapuserd) |
| sparse | Android 稀疏镜像格式，用 chunk 表示原始块、填充数据、可跳过范围及校验和，以减少存储或传输量。 | [6.6](06-打包镜像：暂存目录怎样变成镜像文件.md#66-稀疏镜像一种传输编码) |
| super | 给动态分区提供空间和布局元数据的容器。常见设备使用一个名为 super 的物理分区。 | [3.5](03-分区与块设备：存储空间怎样划分.md#35-动态分区在-super-里再切一次) |
| super_empty.img | 只有布局元数据的 super 镜像模板，可用于初始化空的动态分区布局。 | [8.11](08-线刷：fastboot怎样把镜像写进分区.md#811-深入设备侧写入与-update-super) |
| system-as-root | system 文件系统提供设备运行期根目录的布局。`/system` 可以是该文件系统里的子目录。 | [6.2](06-打包镜像：暂存目录怎样变成镜像文件.md#62-根目录合并system-as-root) |
| target_files | 构建生成的 ZIP 归档，包含分区文件、镜像与元数据，供签名与生成 OTA 等后续工具使用。 | [6.7](06-打包镜像：暂存目录怎样变成镜像文件.md#67-清单文件排查落点与发布) |
| Treble | Android 8 引入的框架和厂商实现解耦架构，通过稳定接口允许两侧独立升级。 | [3.4](03-分区与块设备：存储空间怎样划分.md#34-为什么系统被切成五份) |
| update_engine | 执行 A/B OTA 的设备侧组件，负责应用 payload 等更新工作。 | [9.10](09-OTA：不接线怎样换掉整个系统.md#910-深入deltaperformer) |
| vbmeta | AVB 的已签名验证元数据，包含算法、回滚索引和描述符。可以独立存放，也可以嵌入分区镜像，其位置可由 footer 指示。 | [7.11](07-校验与签名：镜像怎样获得设备信任.md#711-深入vbmeta-头与描述符结构) |
| vendor_boot | 引导分区，提供厂商 ramdisk 和设备树等厂商侧启动数据。 | [7.9](07-校验与签名：镜像怎样获得设备信任.md#79-深入引导分区分工与构建判定) |
| VINTF | Vendor Interface，厂商接口清单。记录 vendor 侧提供的 HAL 接口版本，供框架侧判断兼容性。 | [3.4](03-分区与块设备：存储空间怎样划分.md#34-为什么系统被切成五份) |
| Virtual A/B | 采用快照承接动态分区更新的 A/B OTA 机制。设备试启动更新后的系统，满足条件后合并快照。 | [9.4](09-OTA：不接线怎样换掉整个系统.md#94-virtual-ab-快照生命周期) |
| zygote | 预加载部分框架内容，并通过 fork 派生应用等进程的系统进程。 | [14.10](14-包扫描：系统怎样认出预置应用.md#1410-深入zygote-到-system_server) |
