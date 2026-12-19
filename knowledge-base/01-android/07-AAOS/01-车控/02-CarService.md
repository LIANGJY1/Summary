# CarService

> CarService 启动、VHAL 就绪、客户端接入与车辆诊断。服务概览依据 Android 14 的 packages/services/Car，启动过程以题中标出的分支为准。

**Q1: [learning] AAOS CarService 除车辆属性、电源和音频外，还包含哪些服务，怎样按职责建立全景？**

可从 CarFeatureController 建立服务目录：它按 mandatory、optional 和 experimental 等类别组织服务，optional 服务是否实例化受特性开关影响。核心服务以外的服务可按以下职责查找：

1. **输入与驾驶状态**：`CarInputService`（VHAL 硬键/旋钮统一处理）、`CarDrivingStateService`（parked/idling/moving 推导）。
2. **媒体与互联**：`CarMediaService`（管理当前活跃媒体源）、`CarProjectionService`（为投影应用提供宿主能力）。
3. **设备管理面**：`CarBluetoothService`（蓝牙设备和连接策略）、`CarDevicePolicyService`（车机设备策略）、`CarBugreportManagerService`（车机 bugreport）、`CarTelemetryService`（OEM 遥测）、`CarDiagnosticService`（OBD 诊断数据）、`CarStorageMonitoringService`（存储 I/O 监控）。
4. **环境与位置**：`CarLocationService`（关机前存最后位置、开机恢复）、`GarageModeService`（停车期后台维护窗口）、`CarNightService`（日夜切换）。
5. **多屏多用户底座**：`CarOccupantZoneService`（座位↔屏幕↔音频区↔用户映射）、`CarActivityService`（任务栈监控与 setPersistentActivity）。
6. **实验与代理**：`CarExperimentalFeatureServiceController`（绑定 ExperimentalCarService 的实验特性框架）、`CarOemProxyService`（OEM 定制逻辑代理）。

**Q2: [learning] CarDiagnosticService 暴露什么数据？为什么“实现了也不一定有”？**

它把 VHAL 里的 OBD-II 式诊断数据（live frame 实时帧 / freeze frame 冻结帧）以统一 API 暴露给特权应用——能力完全取决于 VHAL 是否实现了 OBD2_LIVE_FRAME/OBD2_FREEZE_FRAME 等属性，很多参考 VHAL 只给最小实现。

1. **权限分级**：读取（注册监听/取帧）要 `CAR_DIAGNOSTIC_READ_ALL`。清除冻结帧是破坏性操作、单独要 `CAR_DIAGNOSTIC_CLEAR`——普通应用拿不到这两个特权权限。
2. **可选特性**：诊断服务是 `@OptionalFeature`，OEM 可整体关闭——排查“接口不存在”先确认特性开关。
3. **应用侧**：CarDiagnosticManager 为 `@hide`，提供实时帧监听、冻结帧时间戳枚举/读取/清除——OBD2 帧内容是 sensor 索引值对，不通过公开 SDK API 暴露。

**Q3: [learning] CarDevicePolicyService 管什么？“驾驶中限制拨出电话”是它做的吗？**

CarDevicePolicyService 是 DevicePolicyManager 在车机上的受限子集（创建/移除用户走 CarUserService 且强制 caller restrictions），外加车机特有的“新用户设备管理免责声明”转发——每个新用户要看一次通知。

1. **驾驶中限拨的责任边界：**拨号限制不能笼统归到 CarDevicePolicyService。车辆行驶状态对应的 UX 限制可让拨号界面禁用受限操作，CarInputService 根据产品配置处理 CALL 键，拨号应用还需遵守车载 UX 策略。实际行为由平台配置和应用实现共同决定。
2. **权限**：用户管理接口要 `MANAGE_USERS` 或 `INTERACT_ACROSS_USERS`——同样是特权面。
3. **边界**：guest/ephemeral 等用户限制逻辑实际在 CarUserService，admin 包只是门面。

**Q4: [learning] AAOS 的 CarService APK 启动后怎样连接 VHAL、初始化车机服务并注册 Binder 接口？**

Framework 通过 CarServiceHelperService 绑定 CarService APK。CarService 建立 VHAL 客户端和车机子服务后，注册 `car_service` Binder 实例。具体绑定实现受产品版本影响。

1. **启动与连接**：Android 13 源码路径从 `CarServiceImpl.onCreate()` 进入 `VehicleStub.newVehicleStub()` 并连接设备 VHAL。实现依据设备声明的服务选择 AIDL 或 HIDL backend，不能只按系统版本推断设备实际使用哪一种。
2. **构造与初始化**：`ICarImpl` 构造车机子服务并放入 `mAllServices`。该源码分支约有 30 个服务。`init()` 先初始化 VHAL，再按服务表顺序初始化依赖服务。
3. **发布服务**：CarService 经 ServiceManager 注册 `car_service`，并置 `boot.car_service_created=1`。CarServiceHelperService 持有服务端 Binder 连接，CarService 持有 framework 侧接口，以便双方调用。
4. **VHAL 死亡恢复**：Android 13 实现中的 `VehicleDeathRecipient` 检测到 VHAL Binder 死亡后会终止 CarService 进程，再由绑定路径重建。该故障策略是该源码分支的实现，不应推广为普通应用服务的通用生命周期规则。
5. **版本边界**：服务表内容、AIDL/HIDL backend 选择和 CarServiceHelperService 重试细节可能随分支和产品配置变化。核对设备分支源码与实际 Binder 服务状态。

**Q5: [learning] [tags:车机] [系统启动] 车机应用开机早期调用 Car API 拿不到服务而异常，根因和正确姿势是什么？**

CarService 尚未连接或服务重启时，应用可能暂时无法取得可用的车载管理器。应使用目标版本 Car API 的生命周期监听或连接回调，在服务就绪后取得 manager，断连后清理旧引用并按契约重建。

1. **根因链**：应用收到 BOOT_COMPLETED（甚至更早的自启动）→ 框架服务尚未完成 CarService 装配 → 调用失败。这不是 CarService 的 bug，而是启动时序的固有窗口。
2. **实战**：早期只允许“读缓存/显示占位”，一切车辆操作挂起至就绪回调。超时未就绪要有可观测日志而不是静默失败。

**Q6: [learning] [tags:车机] [系统启动] VHAL 什么时候就绪？“开机前几秒读车辆信号失败”该怎么解释与处理？**

车辆属性通常沿应用 → CarService → VHAL → 车辆系统的链路获取。开机早期，服务连接或底层属性可能尚未就绪，也可能存在配置、权限、VHAL 或总线故障；仅读取发生在前几秒不能区分这些原因。

1. **应用侧处理**：与 Car API 就绪回调合并处理——就绪前显示默认态或占位，注册监听后以第一次回调刷新真实值。
2. **定位原因**：结合服务连接、属性状态、权限、VHAL 和车辆侧日志确认。持续时间有助于排序线索，但不是判断故障的唯一依据。
3. **边界**：VHAL 的属性语义与订阅契约归 VHAL 专题册。

**Q7: [learning] 应用需要读取车辆状态时，CarService 与 car-lib 分别承担什么角色？**

CarService 在 AAOS 13 中作为高权限 `com.android.car` 进程运行，由 system_server 中的 CarServiceHelperService 协调启动，不是 system_server 进程内部的一组服务。它通过 CarServiceImpl/ICarImpl 向 Car API 暴露多个领域服务。car-lib 则是应用侧 `android.car.*` 管理器、Java API 与 Binder/AIDL 契约所在层。

1. **客户端入口**：应用从 car-lib 管理器取得 API，并经 Binder 调用 CarService。
2. **服务实现**：CarService 服务代码位于 `packages/services/Car/service/`，按音频、电源、occupant zone、UX 限制、投影等职责组织。
3. **车辆接口**：VHAL 接口定义位于 `hardware/interfaces/automotive/`，具体硬件适配由车辆集成方实现。
4. **调试入口**：`dumpsys car_service --services <CLASS_NAME>` 查看指定服务状态。`adb shell cmd car_service` 调用 CarService shell 命令。

修改前先从 car-lib 确认公开契约，再追到对应 service 实现。如果涉及车辆属性，再向下核对 VHAL 属性与车辆端实现。
