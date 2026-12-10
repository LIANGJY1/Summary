# Android 知识目录

Android 与 AAOS 知识全库统一采用**一级专题目录直达单册（`depth = 1`，零深层嵌套）**，按“系统底座 → 应用与交互 → 媒体连接服务 → 车机性能与诊断”四大板块组织。内容维护遵守 [写作指南](../WRITING-GUIDE.md) 和 [知识路由](../ROUTING.md)。

## 写入路由规则

1. **子系统功能与机制**（原理、API 契约、常规实现与功能排障）→ 归入对应子系统目录（`01`–`15`）。
2. **性能指标、瓶颈归因与调优方法**（卡顿、启动耗时、功耗、后台治理、调度调频）→ 归入 [性能优化](16-性能优化/README.md)。
3. **观测、剖析与线上监控工具**（Perfetto、Simpleperf、Profiler、ADB、Statsd、APM 工具用法）→ 归入 [诊断与监控](17-诊断与监控/README.md)。

## 专题入口

### 第一板块：系统底座与工程

1. [系统架构](01-系统架构/README.md)（10 册、159 题）。平台分层与 AAOS 演进、Binder、SystemServer、HAL、ART、JNI 与 Native、包管理、沙箱、权限与 SELinux。
2. [系统启动](02-系统启动/README.md)（6 册、118 题）。启动链、init、Zygote 与多进程、系统服务、桌面与启动诊断。
3. [分区与镜像](03-分区与镜像/README.md)（5 册、83 题）。分区布局与动态分区、系统镜像、引导与挂载、AVB 与 remount、刷机与 OTA / Virtual A/B。
4. [原生层](04-原生层/README.md)（8 册、109 题）。内核 GKI 与驱动接入、Binder 驱动、共享内存、ELF 与 Bionic 链接器、BPF 与日志服务、平台 Rust 与稳定性。
5. [构建系统](05-构建系统/README.md)（4 册、50 题）。Soong 与模块构建、产品配置与裁剪、aconfig 特性开关、内核与模块构建。

### 第二板块：应用框架与交互

6. [应用框架](06-应用框架/README.md)（11 册、179 题）。四大组件、Activity 与 Lifecycle、Fragment、Handler、异步调度、IPC 稳定性、Parcel、Android 测试与 Context 机制与内存泄漏。
7. [应用库](07-应用库/README.md)（5 册、43 题）。Glide、RecyclerView、Retrofit、Room、AppCompat 与 ViewBinding。
8. [界面与窗口](08-界面与窗口/README.md)（10 册、257 题）。View 绘制、资源与主题、窗口对象与 WMS、多窗口、Compose、车机界面与界面排查。
9. [图形与图像](09-图形与图像/README.md)（16 册、305 题）。渲染管线与 VSync、GPU 合成、多形态显示、相机视频、图片格式解码与 YUV、花屏诊断。
10. [输入系统](10-输入系统/README.md)（10 册、201 题）。输入设备、Linux 虚拟设备、事件读取与分发、窗口焦点、手势返回、按键旋钮与输入法。

### 第三板块：媒体、资源、连接与服务

11. [音频](11-音频/README.md)（6 册、94 题）。AOSP 音频、音频焦点、车机音频与路由、播放链路与延迟、蓝牙音频与全链路排查。
12. [内存与存储](12-内存与存储/README.md)（6 册、164 题）。内存治理与回收压缩、应用内存实践、存储与 I/O 实践。
13. [网络与连接](13-网络与连接/README.md)（11 册、199 题）。网络框架、蜂窝无线、传输协议、多 APN/VPN、车载网络、蓝牙连接同步与排障。
14. [平台服务](14-平台服务/README.md)（6 册、47 题）。广播、通知、位置、生物识别、AVF 虚拟化与平台 AI、Keystore 与完整性校验。

### 第四板块：车机集成、性能优化与诊断工具

15. [AAOS 集成](15-AAOS集成/README.md)（6 册、58 题）。车机架构与整车边界、CarService、VHAL 与车控信号、车辆电源与用户、CarLauncher 与 Kanzi 同步。
16. [性能优化](16-性能优化/README.md)（15 册、288 题）。性能分析方法、应用/系统/底层性能调优（全部扁平直达，零嵌套）。
17. [诊断与监控](17-诊断与监控/README.md)（13 册、244 题）。Perfetto、ftrace、Profiler/Simpleperf、内存剖析、基准与功耗测量、ADB、遥测与线上 APM。

共 17 个专题、148 册、2582 题。
