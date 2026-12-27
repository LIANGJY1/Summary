# CarService

> CarService 启动、VHAL 就绪、客户端接入与车辆诊断。服务概览依据 Android 14 的 packages/services/Car，启动过程以题中标出的分支为准。

**Q1: [learning] AAOS 13 读取属性时 car-lib 与 CarService 如何分工？**

car-lib 提供应用进程内的管理器和通信契约，CarService 在独立的 com.android.car 进程中执行服务逻辑。

1. **应用入口**：应用通过 car-lib 的 CarPropertyManager 请求属性，管理器经 Binder 调用服务端。
2. **服务实现**：CarService 内的 CarPropertyService 检查访问权限，协调读写与监听分发。
3. **车辆接入**：车辆硬件抽象层 VHAL（Vehicle Hardware Abstraction Layer）把车辆接口转换为属性，具体通信方式由厂商实现。

记录调用进程、目标属性、区域和结果状态。对照本地参数异常、服务端权限拒绝和 VHAL 返回不可用，三者需要检查不同位置。

**Q2: [learning] AAOS 13 如何启动 CarService 并发布 Binder 接口？**

system_server 中的 CarServiceHelperService 绑定 CarService。按 Android 13 的 CarServiceImpl 和 ICarImpl 实现，服务端依次完成连接、初始化和发布。

1. **连接车辆接口**：CarServiceImpl.onCreate 调用 VehicleStub.newVehicleStub，根据设备声明连接 VHAL。
2. **初始化车机服务**：ICarImpl 构造子服务并加入 mAllServices，初始化车辆接口后按服务表顺序初始化各子服务。
3. **发布入口**：CarService 向 ServiceManager 注册 car_service 并设置启动标志。此时客户端可以连接，具体车辆属性仍可能没有初始值。

**Q3: [learning] [tags:车机] [系统启动] 开机早期应用拿不到 Car 服务，怎样处理？**

开机广播无法保证 CarService 已连接。应用应以 CarServiceLifecycleListener 的就绪回调管理连接。

1. **尚未连接**：界面显示占位并暂停车控，等待超时则记录连接状态与时间。
2. **已就绪**：获取管理器并注册监听，核对需要的可选服务是否启用。
3. **断连后**：废弃旧管理器和待处理请求，重新就绪后重建订阅。避免把断连前的车控命令自动重发。

**Q4: [learning] [tags:车机] [系统启动] 开机后怎样区分 VHAL 未连接和属性未就绪？**

先确认 CarService 已连到车辆服务，再单独验证目标属性。一个属性可读只能证明该属性的路径已通。

1. **接口连接**：检查设备声明的 IVehicle 实例是否注册、CarService 是否连接成功以及是否反复收到死亡通知。
2. **属性支持**：核对服务侧配置、区域和调用权限。应用查不到属性时，先排除权限过滤。
3. **数据就绪**：检查首次读取结果或事件的状态和时间戳。若仍不可用，对照车辆侧供电、首帧和 VHAL 上报记录，避免把首次回调直接当成有效值。

**Q5: [learning] 如何按职责查找 CarService 子服务？**

Android 14 可从 CarFeatureController 核对特性开关，再到 ICarImpl 确认子服务是否创建。除属性、电源和音频外，常见入口包括以下几类。

1. **输入与驾驶**：CarInputService 处理车辆按键和旋钮，CarDrivingStateService 推导停车、怠速和行驶状态。
2. **媒体与互联**：CarMediaService 管理媒体源，CarProjectionService 协调投影，CarBluetoothService 管理蓝牙连接策略。
3. **设备与诊断**：CarDevicePolicyService 提供车机管理接口，CarDiagnosticService 提供诊断帧，CarTelemetryService 负责遥测。
4. **环境与维护**：CarNightService 处理日夜切换，GarageModeService 协调停车维护窗口。
5. **多屏与用户**：CarOccupantZoneService 管理乘员区、显示和用户映射，CarActivityService 监控任务。

**Q6: [learning] CarDiagnosticService 暴露什么数据？**

它把 VHAL 里的 OBD-II 式诊断数据（live frame 实时帧 / freeze frame 冻结帧）以统一 API 暴露给特权应用——能力完全取决于 VHAL 是否实现了 OBD2_LIVE_FRAME/OBD2_FREEZE_FRAME 等属性，很多参考 VHAL 只给最小实现。

1. **权限分级**：读取（注册监听/取帧）要 `CAR_DIAGNOSTIC_READ_ALL`。清除冻结帧是破坏性操作、单独要 `CAR_DIAGNOSTIC_CLEAR`——普通应用拿不到这两个特权权限。
2. **可选特性**：诊断服务是 `@OptionalFeature`，OEM 可整体关闭——排查“接口不存在”先确认特性开关。
3. **应用侧**：CarDiagnosticManager 为 `@hide`，提供实时帧监听、冻结帧时间戳枚举/读取/清除——OBD2 帧内容是 sensor 索引值对，不通过公开 SDK API 暴露。

**Q7: [learning] CarDevicePolicyService 负责哪些车机管理操作？**

它向具备权限的管理应用提供车机用户管理与设备管理免责声明接口。具体用户操作仍由 CarUserService 执行。

1. **创建和移除用户**：服务检查调用方资格，再委托 CarUserService 按用户类型、限制和当前状态执行。
2. **管理声明**：设备受管理时，服务协调新用户的管理免责声明展示和确认流程。
3. **驾驶限制**：行驶中能否操作拨号界面，要查驾驶限制策略和拨号应用的处理。设备管理权限不能直接说明驾驶限制是否生效。
