# Android 与 AAOS

8 个目录，62 个专题，209 册、3400 题。通用机制按 Android 子系统查找，车辆专属行为与整车验收分别见 AAOS 和性能与诊断。

## 按目录查找

1. [系统架构](01-系统架构/README.md)（36 册、756 题）。Android 分层、内核与驱动、HAL、Native、ART、Binder。
2. [构建与启动](02-构建与启动/README.md)（38 册、418 题）。系统编译、应用构建、分区与镜像、系统启动、OTA。
3. [系统服务](03-系统服务/README.md)（27 册、479 题）。SystemServer、AMS、ATMS、PMS、权限与安全、内存管理、存储管理、电源管理、网络、蓝牙、设备接入、用户与账号。
4. [应用框架](04-应用框架/README.md)（24 册、391 题）。应用组件、消息与线程、View、Compose、资源与主题、Bitmap、应用库、应用架构。
5. [窗口与输入](05-窗口与输入/README.md)（14 册、280 题）。WMS、WM-Shell、Input、IME。
6. [图形与多媒体](06-图形与多媒体/README.md)（18 册、312 题）。图形渲染、SurfaceFlinger、显示、Camera、视频编解码、Audio、媒体播放。
7. [AAOS](07-AAOS/README.md)（21 册、208 题）。车控、车辆电源、车机用户、车机应用、车载网络、座舱多屏、车载音频、倒车与环视、SDV、整车集成、CarSystemUI、CarLauncher、CarSettings。
8. [性能与诊断](08-性能与诊断/README.md)（31 册、556 题）。应用性能、系统性能、调试工具、APM、兼容性测试、车载测试、应用测试。

## 整车面试与故障定位

| 场景 | 先确认 | 继续追问 |
|---|---|---|
| 关机准备后又上电 | [车辆电源握手](07-AAOS/02-车辆电源/01-车辆电源.md) Q5–Q7 | [灭屏与挂起](03-系统服务/08-电源管理/01-系统电源.md) 如何区分未入睡和刚睡就醒？ |
| 切换驾驶员后显示旧数据 | [用户切换](07-AAOS/03-车机用户/01-CarUser.md) Q5–Q7 | [应用架构](04-应用框架/08-应用架构/01-应用架构.md) 如何避免旧请求覆盖新状态？ |
| 副屏画面和触摸目标不一致 | [显示与乘员区](07-AAOS/06-座舱多屏/01-座舱多屏.md) Q5–Q7 | [任务嵌入](05-窗口与输入/02-WM-Shell/01-WM-Shell.md) 如何区分任务存在与画面可见？ |
| 倒车首帧正常但随后冻结 | [EVS 帧归还](07-AAOS/08-倒车与环视/01-EVS.md) Q3–Q5 | [台架验收](08-性能与诊断/06-车载测试/01-车载测试.md) 怎样排除上一轮残帧？ |
| 发布版独有的启动崩溃 | [应用构建](02-构建与启动/02-应用构建/01-应用构建.md) Q3、Q5–Q6、Q9 | [反射与审计](01-系统架构/05-ART/09-反射与审计.md) 类缺失、签名丢失和访问被拒如何区分？ |
| 车控服务可用但状态停更 | [整车集成](07-AAOS/10-整车集成/01-整车集成.md) Q7–Q9 | [跨域故障](07-AAOS/09-SDV/01-SDV.md) 心跳、业务数据和屏幕分别怎么验证？ |

## 车机系统应用

[CarLauncher 桌面](07-AAOS/12-CarLauncher/01-CarLauncher.md) · [CarSystemUI 系统界面](07-AAOS/11-CarSystemUI/01-CarSystemUI.md) · [CarSettings 设置](07-AAOS/13-CarSettings/01-CarSettings.md)

Launcher3、SystemUI 和 Settings 的通用机制随车载场景讲解。

## 常用入口

1. **AMS**　[广播投递](03-系统服务/02-AMS/01-广播投递.md) · [进程启动与 attach](03-系统服务/03-ATMS/01-Activity启动与Task.md) · [ANR](08-性能与诊断/02-系统性能/04-ANR诊断.md)
2. **ATMS**　[Activity 启动与 Task 复用](03-系统服务/03-ATMS/01-Activity启动与Task.md) · [多窗口与 TaskSnapshot](05-窗口与输入/01-WMS/03-多窗口与快照.md)
3. **PMS**　[应用安装与校验](03-系统服务/04-PMS/01-PMS.md) · [权限检查](03-系统服务/05-权限与安全/02-Permission.md)
4. **WMS**　[窗口布局](05-窗口与输入/01-WMS/02-WMS布局.md) · [输入焦点](05-窗口与输入/03-Input/06-窗口与焦点.md) · [SurfaceFlinger 合成](06-图形与多媒体/02-SurfaceFlinger/01-合成与HWC.md)
5. **AAOS**　[CarService](07-AAOS/01-车控/02-CarService.md) · [VHAL](07-AAOS/01-车控/03-VHAL.md) · [CarLauncher](07-AAOS/12-CarLauncher/01-CarLauncher.md) · [CarAudioService](07-AAOS/07-车载音频/01-CarAudioService.md)

## 学习路径

1. **应用冷启动**　[Zygote](02-构建与启动/04-系统启动/04-Zygote.md) → [AMS 与 ATMS](03-系统服务/03-ATMS/01-Activity启动与Task.md) → [Activity 生命周期](04-应用框架/01-应用组件/03-Activity生命周期.md) → [View 绘制](04-应用框架/03-View/01-View绘制.md)
2. **触摸到显示**　[InputReader](05-窗口与输入/03-Input/04-InputReader.md) → [InputDispatcher](05-窗口与输入/03-Input/05-InputDispatcher.md) → [应用事件分发](05-窗口与输入/03-Input/07-应用事件分发.md) → [VSync](06-图形与多媒体/01-图形渲染/01-VSync.md) → [SurfaceFlinger](06-图形与多媒体/02-SurfaceFlinger/01-合成与HWC.md)
3. **车辆信号**　[整车架构](07-AAOS/01-车控/01-整车架构.md) → [VHAL](07-AAOS/01-车控/03-VHAL.md) → [CarService](07-AAOS/01-车控/02-CarService.md) → [车机界面](07-AAOS/04-车机应用/02-车机UI.md)
