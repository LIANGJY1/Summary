# VHAL 集成与车控信号

> 合并 VHAL 集成与车控信号语义。

## 第一章 VHAL 集成与契约

**Q1: [learning] CarPropertyService 为什么会对属性读写抛出 not writable at areaId 或 SecurityException？属性访问要通过哪些检查？**

一次属性访问必须同时满足属性配置允许该读写、目标区域有效，以及调用方具有框架权限。异常文字通常能定位失败层。应用查询属性列表时还可能因为权限不足而看不到 vendor 属性。

1. **VHAL 配置校验**：`VehiclePropConfig.access` 必须包含请求的操作，取值语义为 `READ`、`WRITE` 或 `READ_WRITE`。请求的 `areaId` 必须是该属性配置支持的区域。不支持的区域可能抛出 `IllegalArgumentException`，错误信息包含 `not writable at areaId` 等内容。
2. **框架权限校验**：CarPropertyService 经 `PropertyHalService` 检查 Android 权限。vendor 属性通过 `VehicleVendorPermission` 映射权限。未配置专用权限时通常使用 `Car.PERMISSION_VENDOR_EXTENSION`。映射为 `NOT_ACCESSIBLE` 的属性不能通过该机制访问。权限不足通常表现为 `SecurityException`，而不是 VHAL 返回属性值。
3. **属性可见性**：调用方没有 vendor 属性所需权限时，属性可能从其可见属性集合中被过滤，因此查询不到属性不等于 VHAL 没有实现它。排查前先核对调用方权限和该属性的权限映射。
4. **区域与范围元数据**：global 属性使用 `areaId = 0`。范围查询能力取决于接口版本和属性是否提供相应元数据。AIDL VHAL V4（Android 16 起）增加了 supported values、最小值和最大值的查询能力。旧接口或未提供对应数据时不能假定这些查询可用。
5. **定位方法**：用 `dumpsys car_service --services CarPropertyService` 检查服务侧属性配置与 listener 状态，并在 logcat 中核对异常类型、属性 ID、areaId 和调用方权限。不要把权限拒绝直接归因于 VHAL 实现缺失。

**Q2: [learning] VHAL 进程死亡后 CarService 为什么会重启？重启期间哪些状态会丢失，如何排查反复重启？**

CarService 持有 VHAL Binder 连接。连接死亡后继续使用旧句柄无法提供可信的属性服务。AOSP 的死亡处理会记录 VHAL death 并触发 CarService 进程重启，系统再按 sticky service 语义拉起服务。客户端连接和进程内订阅随旧进程结束而失效。

1. **后端选择**：AOSP `VehicleStub` 在设备声明 AIDL VHAL（`IVehicle/default`）时优先连接 AIDL。未找到时可回退到 HIDL 实现。具体可用后端受设备配置和 Android 分支影响。支持该测试配置的 userdebug 构建还可使用 `FakeVehicleStub`，在没有真实车辆 HAL 的环境中提供对照数据。
2. **死亡与重启**：`VehicleDeathRecipient` 收到 Binder death 后记录类似 `car_service_vhal_died` 的 EventLog，并触发 CarService 自身退出。CarService 服务以 `START_STICKY` 方式恢复。该路径的目标是丢弃失效 VHAL 句柄，避免以过期状态继续服务。
3. **客户端恢复**：CarService 重启会使客户端 Binder 连接断开。新进程中的 property listener 也不会保留。客户端应处理服务断连、重新获取 Car 服务并重新注册所需 listener，不能把重连理解为订阅状态已自动恢复。
4. **调用重试**：同步 get/set 的超时值、`TRY_AGAIN` 和远端异常重试策略属于具体 AOSP 分支实现，常见实现包含约 10 秒的同步等待上限及以约 100 毫秒间隔、最多约 2 秒的重试窗口。这些数字不是跨版本的 VHAL 接口保证。排查时应以设备分支源码和实际日志为准。
5. **诊断与处理**：在 logcat 中查找 `Vehicle HAL died`、`Car service will restart` 一类消息，并关联 EventLog 的 `car_service_vhal_died` 记录。如果重复出现，先定位 VHAL 崩溃、Binder 服务反复退出或启动失败的原因。CarService 的重启只是恢复机制，不会修复 VHAL 故障。

**Q3: [learning] 连续属性上报频率与订阅结果为什么可能和应用请求不同？VHAL 对订阅、VUR 和可用性恢复有什么契约？**

订阅频率是 VHAL 可执行范围内的请求，不是对每个采样时刻的硬实时承诺。相同 callback 对同一属性再次订阅会更新该订阅。事件是否重复上报还取决于属性变化语义、VUR 支持情况和所用 Car API。

1. **采样率范围**：连续属性配置中的 `minSampleRate` 和 `maxSampleRate` 描述该 VHAL 支持的采样范围。客户端请求超出范围时，Car 服务可将速率限制到配置范围。配置范围不代表 VHAL 必须支持区间内任意精确频率，也不保证每个时间窗口严格等间隔。上报过慢时，应先核对属性配置和 VHAL 实际事件节奏。
2. **同一 callback 的更新**：同一个 callback 对同一属性只有一个有效订阅。再次订阅会更新其采样率等订阅参数，而不是新增一份并行订阅。不同 callback 可以分别订阅同一属性。客户端若更改订阅速率，应确认更新作用于预期 callback。
3. **VUR（Variable Update Rate）**：VUR 只对支持它的连续属性/API 生效。当前 `subscribePropertyEvents` 的订阅配置默认对连续属性启用 VUR。未显式关闭且属性支持时，值未变化的重复事件可被抑制。旧 `registerCallback` 等接口的默认行为不同，不能概括成“服务端始终默认开启”。使用 VUR 的应用在值不变时不应期待周期性重复回调。`ON_CHANGE` 属性本身按变化上报，不应把连续属性的速率语义套用到它。
4. **不可用状态恢复**：属性状态从 `NOT_AVAILABLE` 恢复为 `AVAILABLE` 时，VHAL 应通过状态变化事件通知客户端。区域属性要分别报告恢复的 area。若值已恢复但状态事件缺失，客户端可能继续把该区域视为不可用。
5. **诊断方法**：检查 `dumpsys car_service --services CarPropertyService` 中的属性配置、listener 和采样率。再对比 VHAL 侧事件日志、属性状态与客户端 callback。先区分“数值没变化而被 VUR 抑制”“属性仍不可用”和“VHAL 没有发事件”，再判断是否为断流。

**Q4: [learning] HIDL VHAL 迁移到 AIDL VHAL 后，批量 get/set、大数据传输和错误处理要适配哪些接口契约？**

AIDL VHAL 将属性读写改为按请求列表异步处理：一次调用可以通过多次 callback 返回部分结果，且结果顺序不保证与请求顺序一致。迁移代码必须以 request ID 和每项结果关联请求，不能沿用 HIDL 逐项同步返回的假设。

1. **批量和回调**：`getValues`、`setValues` 可接受一批请求。结果 callback 可能多次到达，每次只含当前完成的子集，顺序不保证。调用函数的返回状态表示本次调用是否被接受或整体是否成功，单个属性操作的成功与否还要检查对应 `GetValueResult` 或 `SetValueResult` 的状态。不得假定一次 callback 就包含整批结果。
2. **状态码与请求校验**：尚无初始值时应按契约返回 `TRY_AGAIN`。属性因车辆电源状态等原因不可用时使用 `NOT_AVAILABLE`。重复 request ID，或同一批次包含重复的 `(propId, areaId)` 请求，属于无效参数，应报告 `INVALID_ARG`。状态码要按请求/结果粒度处理，不能把一项失败当成整批全部失败。
3. **大型 payload**：AIDL 使用 `LargeParcelable` 支持大型列表和共享内存传输。生产者与消费者必须使用相匹配的序列化/反序列化辅助库，按该接口版本处理 inline payload 或共享内存文件描述符，并遵守文件描述符生命周期及平台限制。不能把共享内存 fd 当普通对象直接解析，也不应假定所有版本都要求相同的显式归还调用。
4. **能力查询与订阅**：supported values、最小值和最大值等查询由 AIDL VHAL V4（Android 16 起）提供。迁移到较早的 AIDL 版本时不能假设这些接口存在。采样率范围和同一 callback 重订阅更新仍按 AIDL VHAL 的属性订阅契约处理。
5. **兼容性回归**：使用目标分支 VHAL AIDL 接口仓库提供的 AIDL 测试和设备侧属性测试，核对迁移覆盖的属性、状态码、异步 callback 和大 payload 路径。同时检查 `aidl_api` 冻结快照中的接口版本与签名。具体测试目标名称随仓库分支变化，不应把某一分支的 `aidl_test` 命令当作通用接口保证。

**Q5: [learning] VehiclePropConfig 的每个字段控制什么？为新属性写配置时省略字段会有什么后果？**

VehiclePropConfig 是 VHAL 向 CarService 声明每个属性能力的元数据载体，字段决定读写方向、上报方式、区域划分与采样范围。以下按字段覆盖 Android 13 AIDL VHAL 的全部配置项，省略后果均以接口注释为准。

1. **prop**：属性标识符，按位域组成：唯一 id（0x0100 至 0xffff）+ VehiclePropertyType + VehicleArea + VehiclePropertyGroup 四段按位或，例如 INFO_VIN = 0x0100 + 0x10000000 + 0x01000000 + 0x00100000。必填，没有缺省语义。
2. **access**：读写方向，取 `READ`、`WRITE`、`READ_WRITE` 或 `NONE`。源码显式赋默认值 `NONE`，保持 `NONE` 的属性实际上不可读写，框架侧访问校验会直接拒绝。
3. **changeMode**：上报方式，取 `STATIC`、`ON_CHANGE` 或 `CONTINUOUS`，语义各不相同：

    1. `STATIC`：属性永不变化，不支持订阅。
    2. `ON_CHANGE`：属性状态变化时必须上报，get 必须返回当前值，set 按异步处理，状态变更后要发出变化事件。
    3. `CONTINUOUS`：属性连续变化，需要按固定采样率读取，实现方可选择在显著变化时补充通知。

4. **areaConfigs**：逐区域配置数组。全局属性只有一个区域，区域属性每个 areaId 一条 `VehicleAreaConfig`。`VehicleAreaConfig` 内含 `areaId` 与 Int32、Int64、Float 三组 min/max 范围字段，带 `@data_enum` 的属性范围留零，且类型不是 INT32、INT64、FLOAT 或 min 与 max 同时为零时范围被忽略。
5. **configArray**：附加配置参数数组，默认为空即可。语义由具体属性定义，例如 SUPPORT_CUSTOMIZE_VENDOR_PERMISSION 用它声明 vendor 属性的权限映射，缺省时依赖该数组的属性功能不完整。
6. **configString**：个别属性需要的附加字符串信息。注释明确“大多数属性不需要设置”，留空是常态。
7. **minSampleRate 与 maxSampleRate**：`CONTINUOUS` 属性必须定义（注释原文注明对 CONTINUOUS 必填），其他 changeMode 不使用。订阅速率超出范围时由 Car 服务限制到该范围内。

依据：Android 13 的 hardware/interfaces/automotive/vehicle/aidl/android/hardware/automotive/vehicle/ 下 VehiclePropConfig.aidl、VehicleAreaConfig.aidl、VehiclePropertyAccess.aidl 与 VehiclePropertyChangeMode.aidl 注释。

**Q6: [learning] 新增 vendor 属性时属性 ID 怎么组成？Android 侧权限如何映射？**

vendor 属性的 propId 用 `VehiclePropertyGroup.VENDOR`（0x20000000）与唯一 id、数据类型、区域位按位或组成。Android 侧默认权限回落到 `android.car.permission.CAR_VENDOR_EXTENSION`，需要细粒度控制时用 SUPPORT_CUSTOMIZE_VENDOR_PERMISSION 的 configArray 把属性映射到 VehicleVendorPermission 类别权限，映射为 `PERMISSION_NOT_ACCESSIBLE` 的属性 Android 侧完全不可访问。

1. **ID 组成**：VehicleProperty 的注释要求每个属性由唯一 id（0x0100 至 0xffff）、数据类型（VehiclePropertyType）、组（VehiclePropertyGroup）与区域（VehicleArea）四段组成，厂商扩展属性必须使用 VENDOR 标志。Android 13 的 `VehiclePropertyGroup` 只有 `SYSTEM`（0x10000000）与 `VENDOR`（0x20000000）。
2. **默认权限**：`PropertyHalServiceIds` 对未登记的 vendor 属性回落返回 `Car.PERMISSION_VENDOR_EXTENSION`，字符串为 `android.car.permission.CAR_VENDOR_EXTENSION`。调用方持有该权限即可读写所有未细分的 vendor 属性。
3. **细粒度映射**：SUPPORT_CUSTOMIZE_VENDOR_PERMISSION 是一个系统属性，其 configArray 按“propId、GET 权限枚举、SET 权限枚举”的序列登记 vendor 属性。未登记的属性走默认权限，选择 `PERMISSION_NOT_ACCESSIBLE`（0xF0000000）时 Android 侧无权访问该属性。
4. **权限字符串落地**：HAL 侧 `VehicleVendorPermission.aidl` 定义 PERMISSION_DEFAULT 与按类别编号的 GET、SET 权限枚举。Car 侧 `VehicleVendorPermission.java` 把枚举翻译成 `android.car.permission.GET_CAR_VENDOR_CATEGORY_*` 与 `SET_CAR_VENDOR_CATEGORY_*` 形式的 Android 权限字符串，应用按这些权限声明与请求。
5. **版本边界**：以上为 Android 13 形态。AIDL VHAL 后续版本继续扩展属性能力（如 V4 的取值范围查询），迁移实现时应以目标版本的 aidl_api 冻结接口为准。

依据：Android 13 的 VehiclePropertyGroup.aidl、VehicleProperty.aidl（SUPPORT_CUSTOMIZE_VENDOR_PERMISSION 注释）、VehicleVendorPermission.aidl，packages/services/Car 的 PropertyHalServiceIds.java 与 car-lib 的 VehicleVendorPermission.java。

## 第二章 车控信号语义

**Q7: [learning] 车辆属性为什么不能只保存一个数值？**

车辆属性至少要同时处理值、状态、采样时间和区域。数值相同，不代表它在不同时间或区域仍是当前事实。AOSP VHAL 的 VehiclePropValue 包含 timestamp、areaId、status 和 value。当 status 不是 AVAILABLE 时，value 必须被忽略。

应用建立内部状态时要保留以下信息：

1. **值与单位：**先按信号矩阵或 VHAL 属性定义完成解码和量纲转换，再交给业务判断。
2. **状态：**区分 AVAILABLE、UNAVAILABLE、ERROR，以及应用额外定义的超时。不能让 0、全 1 位模式或任意合法数值兼任“无数据”。
3. **时间：**使用采样时间判断新鲜度，记录接收时间以诊断传输和排队延迟。回调到达时间不能替代采样时间。
4. **区域：**座椅、车窗、车门等区域属性要按 areaId 独立保存状态和超时，不可把某一区域的失效扩散到全部区域。

“最后一次有效值”可以另存为历史快照，但它不是当前值。项目中曾因超时或故障值覆盖该快照，恢复后继续向 3D 车模发送错误状态。保留快照时要同时记录其时间和失效原因。

**Q8: [learning] 信号超时后，界面何时保留旧值、显示占位符或显示故障？**

超时只证明当前观测失效，界面策略必须按信号的安全含义和用户可能作出的判断决定。将旧值画成当前值，或把超时画成合法的 0，都可能误导驾驶员。

决策按下列边界展开：

1. **允许短暂保留：**对低风险的历史或舒适功能，可保留最后值，但要明确标示数据已过期，并设定过期后清除或降级的条件。
2. **需要占位：**当前值不可确定、旧值会误导操作时，显示“--”或产品定义的未知态。例如未收到有效充电功率时，0 kW 会被误读为已确认没有充电。
3. **需要告警或禁用：**信号失效本身触发整车诊断或安全要求时，按已批准的故障策略显示并限制操作。不能由某个 UI 分支自行把所有超时定义为“车辆故障”。

控件的显示值与可操作性分开维护。置灰不应顺手重置用户设置，恢复可用也不等于旧值重新成为当前值。项目中的 SOC 清零、慢充滑条回默认值和充电状态误显示，都来自把这几种语义写在同一分支。

**Q9: [learning] 车控请求值与状态反馈值编码不同，应怎样避免混用？**

请求域和反馈域可能使用不同枚举、偏移和无动作码。业务层应先把两者分别转换成同一个语义状态，再做比较。不能用原始 int 跨方向直接相等判断。

转换边界包括：

1. **请求编码：**把语义操作转换为目标信号的命令值，并显式处理 NoAction、无效值和不支持的档位。
2. **反馈解码：**把状态信号的原始值转换为语义状态，遇到未知枚举要返回无效状态，不要默认选中某一档。
3. **协议改版：**检查发送映射、反馈解码、循环切换和显示映射是否都使用新版本的值域。只有代码同时适配两个方向，升级才算完成。

给整数常量加 `REQ_`、`STS_` 前缀有助于阅读，但两套常量仍同为 int，编译器不会阻止混用。若要在编译期隔离，需要不同类型或封装的转换接口。项目中的驾驶模式与座椅加热缺陷说明了方向和版本混用的后果，具体编码只对对应车型有效。

**Q10: [learning] UI 单位与车辆协议单位不同，收发两端怎样保证换算正确？**

每条边界只使用一种明确单位，并在接入层集中换算。先换算和验证原始数据，再钳制显示范围。先钳制会把量纲错误掩盖成看似合法的最大值。

收发路径分别核对：

1. **接收：**检查原始值的状态和无效码，按协议缩放系数转换为内部单位，验证目标值域，再交给 UI。不能把无效码钳成一个合法数字。
2. **发送：**把 UI 的语义目标转换为协议单位，检查舍入、溢出、步长和允许档位，再调用车控接口。协议入参名称或类型应显式表达单位。
3. **联调：**同一日志记录属性 ID、areaId、状态、采样时间、原始值及单位、归一化值及单位和请求关联标识。这样才能区分发送错误、回读错误与显示错误。

例如 UI 以 0.1 kW 为一档、协议以 W 为单位时，显示档位 33 对应 3300 W。项目中下发与回显曾分别遗漏换算，因此两个方向都要独立核对，不能因为一个方向正确就推断另一个方向正确。

**Q11: [learning] 超时标志与数据信号来自不同帧时，恢复阶段应立即读取缓存吗？**

不能一概立即读取，也不能一概等待下一个回调。两个帧有各自的采样周期和传输延迟，超时标志恢复只说明通信状态改变，不证明关联数据已经刷新。如果本地缓存曾被异常分支覆盖，单纯清除标志又可能一直保留错误状态。

恢复逻辑应按时间和来源裁决：

1. 标记超时状态已解除，但在收到新鲜的关联数据前继续把当前值视为待确认。
2. 比较关联数据的采样时间与恢复时间。只有数据时间满足接口定义的新鲜度条件，才发布为当前状态。
3. 若接口支持可靠的主动读取，可在后台读取权威源，并对返回值再次检查状态、时间和区域。若读取只会返回旧缓存，就等待该数据自己的下一次有效事件。
4. 设置有限等待超时。关联数据持续不到时维持未知态或进入产品定义的降级态，不能无限展示旧值。

项目中两个案例分别出现“过早读到旧缓存”和“恢复时未重取而持续显示旧状态”。它们对应不同的数据源条件，不能抽象成相反的两条通用指令。

**Q12: [learning] 车控 Set 返回成功后，应用需要怎样确认实际状态？**

先查接口对“成功”的定义。AOSP CarPropertyManager 的异步 Set 可选择是否等待属性更新。等待时，成功条件包含命令送达车辆总线及目标值被确认。不等待时，成功只表示送达总线。即使已看到属性更新，执行器是否完成动作仍取决于车辆接口契约。

按属性能力设计闭环：

1. **可读写状态：**订阅反馈并在进入页面时读取一次当前值，避免漏掉注册前的变化。关联本次请求、目标值、区域和超时，收到新状态后再清除 pending。
2. **只写命令或动作：**没有对应可读反馈时，不能强行要求每个 Set 都配套 Feed。按接口约定使用不等待属性更新的 Set 语义，并通过单独的结果事件、诊断状态或有限超时表达不确定性。
3. **其他入口修改：**车辆按键、另一屏幕或其他服务可能改同一状态。UI 的当前值应来自权威状态流，不能只在本页点击后更新。

项目中的充电上限遗漏 Feed 监听，使外部变更无法刷新 UI。这证明该属性需要反馈订阅，不构成“所有车控 Set 属性都必须有 Feed”的平台规则。

**Q13: [learning] 车控界面采用乐观更新时，怎样防止旧回调覆盖新请求？**

乐观更新只适合接口和安全策略允许先显示目标状态的场景。界面应区分目标值、待确认状态和权威反馈值，并用请求序号或会话代际识别每次操作，避免旧校验任务回写新请求。

一次操作按状态机处理：

1. 用户操作后记录请求 ID、目标值和截止时间，显示明确的 pending 状态。只有可乐观显示的控件才先展示目标值。
2. 反馈到达时先验证 area、采样时间和请求关联。确认对应本次请求后，按权威反馈更新状态并撤销该请求的延迟校验。
3. 反馈值与目标不同或超时后，按车辆实际有效状态与产品策略收敛。不能无条件回滚到点击前缓存，因为它也可能已经过期。
4. 新请求覆盖旧请求时，旧请求的定时任务和迟到回调不得修改当前 UI。服务断连后要清除 pending，并显式进入未知或失败态。

项目里曾出现重复点击事件与旧延迟任务共同改变把手加热档位。固定的 600 ms 时间窗只能处理当时量到的一类重复，可能吞掉合法连点。优先让事件携带按下/抬起、序号或会话身份。只能做时间去重时，应在目标设备上量化噪声和用户操作分布。

**Q14: [learning] 多个车辆信号合成一个 UI 状态时，谁负责仲裁？**

合成状态应由一个明确的 reducer 根据所有输入和时间条件计算。让每条信号回调直接写同一个渲染属性，会使最后到达者无条件覆盖其他输入，即使两个信号并不同步。

仲裁器至少处理：

1. **输入身份：**记录每个信号的状态、时间戳、区域及协议版本。未更新的输入不能被当成与新输入同时采样。
2. **业务不变量：**明确哪些组合合法、哪个输入更权威，以及冲突或缺失时如何降级。例如“充电结束”不等于“充电枪已拔出”。
3. **输出单点：**只有 reducer 计算并发布目标状态，所有输入回调只更新自己的输入快照。输出给 UI、Kanzi 或日志时使用同一结果。

项目中充电状态与充电枪连接状态曾相互覆写。修复重点是明确组合规则和单一输出入口，不能只在其中一个回调里增加临时条件。

**Q15: [learning] AAOS 应用读取和订阅 VHAL 属性时，怎样处理同步调用、更新率和 Android 版本差异？**

应用通过 CarPropertyManager 访问 VHAL 暴露的车辆属性，并接受 CarService 的属性级权限检查。同步读取可能阻塞数秒，属性订阅的回调线程和重复值策略则受 API 版本与订阅参数影响，不能在所有 AAOS 版本上假设同一行为。

1. **数据路径：**VHAL 以平台定义的 IVehicle 接口暴露车速、挡位等属性。AAOS 13 参考实现使用 AIDL VHAL v1。应用通过 CarPropertyManager 读取或订阅属性，不能绕过 CarService 直接向车内总线发命令。
2. **安全边界：**属性权限、支持的读写模式、areaId 和可用状态均由属性配置与系统授权决定。ADAS 等安全控制不能依赖信息娱乐应用的回调时序。显示车辆数据时应使用属性时间戳和过期判断，避免把旧值当作当前状态。
3. **同步读取：**`getProperty()` 可能耗时数秒，官方 API 明确要求在非主线程调用。短路径可使用工作线程，支持目标版本时也可使用异步属性读取 API。查询失败时要区分属性不支持、当前不可用、权限拒绝和车辆服务内部错误。
4. **订阅 API 版本：**AAOS 13 的 CarPropertyManager 提供 `registerCallback()`，源码没有将该接口标记为弃用。较新的 Android API 已转向 `subscribePropertyEvents()`，并将旧注册/注销接口标为弃用。跨版本应用应按编译 API 和目标运行 host 保留兼容实现。
5. **更新率和可变更新率：**较新的 `subscribePropertyEvents()` 对连续属性可以指定更新率。默认可变更新率启用且属性/area 支持时，底层仍可按订阅率采样，但相同值的重复事件可以不再回调。若明确关闭该选项，订阅方会按配置频率收到相同值事件。按变化更新适合 UI 和状态显示，持续心跳等确实依赖每次采样的客户端才应请求固定重复回调。
6. **回调线程：**若订阅没有显式提供 Executor，回调会投递到创建 Car 时设置的事件 Handler，未配置时可能落到主线程。回调应快速复制属性快照并入队，把解析、聚合和上传交给有界后台队列，避免阻塞属性事件通道。
7. **采样治理：**订阅更新率要与业务刷新需要相符。OEM 自定义属性更新过频或一次事件数据过大都可能挤占车辆属性通道，因此应同时观察硬件采样率、回调频率、队列积压和属性时间戳。
