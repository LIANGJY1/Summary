# 第 3 章　VHAL

[上一章](02-车辆信号.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](04-VHAL实现.md)

## 第1节　属性配置与访问条件

**Q1: [learning] VehiclePropConfig 的每个字段控制什么？**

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

**Q2: [learning] Android 13 如何定义厂商属性并区分读写权限？**

厂商属性通过 VENDOR 组标识身份，CarService 按读写方向分别映射权限。

1. **标识**：将唯一编号（0x0100 至 0xffff）、数据类型、区域类别与 VehiclePropertyGroup.VENDOR（0x20000000）按位或组成 propId。具体座位另由 areaId 表示。
2. **默认权限**：未细分的厂商属性通常要求 Car.PERMISSION_VENDOR_EXTENSION，属性本身仍须支持相应访问方向。
3. **自定义权限**：SUPPORT_CUSTOMIZE_VENDOR_PERMISSION 的 configArray 按属性标识、读取权限枚举、写入权限枚举登记。某方向指定 PERMISSION_NOT_ACCESSIBLE 时，不能通过该接口执行该方向的操作。
4. **框架映射**：PropertyHalServiceIds 和 VehicleVendorPermission 将枚举映射为 Android 权限，应用需要获授相应权限。

**Q3: [learning] CarPropertyService 为什么会拒绝车辆属性读写？**

属性支持、访问方向、区域和调用权限必须同时满足。先看服务侧配置，再与应用可见范围比较。

1. **方向**：VehiclePropConfig.access 必须允许本次操作。取得权限也不能写只读属性。
2. **区域**：全局属性使用 areaId 0，分区属性应使用已配置的区域组合。
3. **权限**：按读写方向核对授权，权限不足可能触发 SecurityException，也可能让调用方查不到属性。
4. **取证**：用 `dumpsys car_service --services CarPropertyService` 查看属性配置和监听记录，按属性、区域和调用方关联异常日志。

**Q4: [learning] 左右座椅共用一个温区时，车控请求该传哪个区域？**

应传该属性配置中覆盖目标座椅的完整区域标识。左右座椅若被配置成一个联合温区，单独传左座位的位标志可能找不到对应的属性实例。

在 AAOS 13 的 CarPropertyManager.getAreaId 中，全局属性返回 0，分区属性从配置中查找包含请求区域的区域标识。联调时分别查询左右座位对应的区域，并核对读、写和回调中的属性编号与区域标识。两边映射到同一区域时，界面也应按同一份反馈更新。

## 第2节　接口迁移与回调频率

**Q5: [learning] 迁移到 AIDL VHAL 后如何处理批量读写？**

按 AIDL VHAL 的 IVehicle 契约，getValues 和 setValues 可异步分批返回。客户端要按请求标识关联结果，不能按列表顺序配对。

1. **提交**：同一批中避免重复请求标识或重复的属性与区域组合。整批参数无效时，先处理调用级错误。
2. **收集结果**：一次回调可能只包含部分结果，按标识逐项移出等待集合，未完成项单独跟踪超时。
3. **判断失败**：逐项检查 GetValueResult 或 SetValueResult。尚无初值时可收到 TRY_AGAIN，车辆条件不满足时可能返回 NOT_AVAILABLE。
4. **大列表**：按 LargeParcelable 契约处理内联数据或共享内存文件描述符，收发端使用匹配的序列化辅助库并按约定释放资源。

测试一次提交三个请求，先完成第三个，再让第一个失败、第二个超时。按请求号分别完成并清理，不能按数组顺序匹配，也不能整批重试已成功的项。

**Q6: [learning] 应用如何避免车辆属性读取和回调阻塞主线程？**

同步读取放到工作线程，订阅回调只做必要的状态检查和快照交接。读取线程与回调线程要分别确认。

1. **读取**：按 CarPropertyManager 文档，getProperty 可能耗时数秒。支持异步读取的版本也可按请求标识处理结果和超时。
2. **订阅**：Android 13 使用 registerCallback，支持 subscribePropertyEvents 的版本可按接口选择执行器。未指定执行器时，核对创建 Car 时的事件 Handler，默认可能在主线程接收。
3. **消费**：将耗时解析或上传移交有界队列。只展示当前值时可按属性和区域合并快照，需要保留每次变化的业务则应监控积压和丢失。

**Q7: [learning] 连续属性的回调频率为什么与请求值不同？**

请求频率表达采样需求，应用实际收到的事件还受配置、重复值过滤和回调调度影响。

1. **范围**：服务可按 minSampleRate 和 maxSampleRate 限制请求。ON_CHANGE 属性按变化上报，指定频率不起作用。
2. **重复注册**：按 CarPropertyManager.registerCallback 契约，同一回调再次注册同一属性会更新频率，不会产生两份订阅。
3. **重复值**：按 CarPropertyManager API 文档，连续属性的 subscribePropertyEvents 默认开启可变更新率 VUR（Variable Update Rate），旧 registerCallback 默认关闭。启用且支持时，值不变可不重复回调。
4. **调度**：对照 VHAL 事件、服务侧订阅和客户端收件时间。若采样时间均匀而回调集中到达，检查回调线程积压。

## 第3节　断连与重新订阅

**Q8: [learning] VHAL 进程死亡后 CarService 为什么会重启？**

按 Android 13 CarServiceImpl 的实现，VHAL 的 Binder 连接失效后，CarService 会终止自身进程，以便重建连接和依赖它的子服务。

1. **检测**：VehicleDeathRecipient 收到死亡通知，记录 car_service_vhal_died 并触发进程退出。
2. **重建**：系统重新拉起 CarService，新进程重新连接 VHAL。客户端也需要重新获取管理器和注册监听。
3. **反复重启**：对齐 VHAL 退出、死亡通知与 CarService 启动时间，先检查最先退出的进程，区分底层故障和连带重启。

**Q9: [learning] CarService 重连后，怎样避免旧订阅污染新界面？**

把订阅绑定到本次连接和当前用户。连接失效时立即作废旧回调，重新就绪后再获取 CarPropertyManager、核对属性配置并恢复订阅。

例如，主驾温度回调已进入应用队列，此时服务断开并切换了用户。即使旧监听已注销，队列中的任务仍可能执行。更新界面前再检查连接代次、用户和区域，只接收本次订阅的有效值。测试时延迟投递旧回调，验证新用户不会看到上一位驾驶员的温度。
