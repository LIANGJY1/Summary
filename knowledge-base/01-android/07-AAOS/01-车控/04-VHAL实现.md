# 第 4 章　VHAL实现

[上一章](03-VHAL.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-CarService.md)

以下调用关系来自 Android 13 的 `hardware/interfaces/automotive/vehicle/aidl/impl/`。厂商可采用不同的硬件适配结构。

## 第1节　接口实现与硬件适配

**Q1: [learning] 参考 VHAL 怎样接入真实车辆数据源？**

在 Android 13 的参考实现中，DefaultVehicleHal 处理车辆硬件抽象层（VHAL）的服务接口，IVehicleHardware 定义接入具体硬件的边界。移植时可保留前者，用车型适配实现替换模拟后端。

`vhal/src/VehicleService.cpp` 创建 FakeVehicleHardware 并传给 DefaultVehicleHal。判断目标设备是否走真实链路时，先查产品选中的可执行文件，再查它实际构造的后端。最后用台架改变一个输入，核对该后端的接收记录和属性变化。

**Q2: [learning] 后端已经收到报文，为什么属性列表里没有对应项？**

Android 13 的 DefaultVehicleHal 初始化时通过 getAllPropertyConfigs 获取属性配置。收到数据与声明属性能力是两条路径，新增报文解析逻辑不会自动补齐配置。

先核对后端导出的属性编号、区域和访问方向，再比较服务端配置与调用方可见列表。前者缺项时查车型配置和加载时机。只有调用方缺项时，再查上层过滤和权限。

## 第2节　请求完成与主动上报

**Q3: [learning] 读取结果和属性变化应走同一条回调吗？**

在 Android 13 的 IVehicleHardware 接口中，getValues 的结果用于结束具体读请求，主动变化则交给预先注册的属性变化回调。两者可以来自同一次采样，但承担不同职责。

例如，收到一条新温度报文时，适配层可以更新缓存并通知订阅者。若还有等待读取的请求，须按请求标识返回对应结果。只推送变化事件可能让读取方一直等到超时。

**Q4: [learning] 硬件写入函数已返回，后台线程还能交付结果吗？**

Android 13 的 `hardware/include/IVehicleHardware.h` 允许 setValues 返回后再调用结果回调。实现需要保留回调和后续处理所需的数据，并区分函数返回与单项请求结束。

用两个不同区域的请求做测试，让第二个先结束，再让第一个失败。逐项检查结果标识、状态以及待处理记录是否释放。若完成回调与超时同时到达，应保证同一请求只结束一次。

**Q5: [learning] 为什么 VHAL 心跳正常，某一类属性却不更新？**

Android 13 参考实现通过后端的 checkHealth 生成健康检查结果。单个属性的数据源、映射和订阅分发仍可能独立失效。

从 `vhal/src/DefaultVehicleHal.cpp` 的 onPropertyChangeEvent 向两端核对。入口无事件时查后端是否收到有效变化，入口有事件时查目标属性与区域是否命中订阅。用同一后端的另一属性作对照，可缩小到单条映射或共享通道。
