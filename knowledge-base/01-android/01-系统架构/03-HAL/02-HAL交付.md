# 第 8 章　HAL交付

[上一章](01-HAL.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../04-Native/01-ELF.md)

以 Android 13 的车辆硬件抽象层（Vehicle Hardware Abstraction Layer，VHAL）参考服务为例。源码位于 `hardware/interfaces/automotive/vehicle/aidl/impl/vhal/`。

## 第1节　构建产物与实例声明

**Q1: [learning] 一个独立的 AIDL HAL 随产品交付哪些文件？**

除了服务程序，还要核对启动配置和设备接口声明。Android 接口定义语言（AIDL）描述调用契约，产品构建决定设备上实际安装哪套实现。

Android 13 车辆服务的 Android.bp 在同一模块中指定三项产物。

1. **服务程序**：vendor 和 relative_install_path 使程序安装到 `/vendor/bin/hw/`。
2. **启动配置**：init_rc 关联 `vhal-default-service.rc`，规定 init 启动的程序及运行身份。
3. **接口声明**：vintf_fragments 关联 `vhal-default-service.xml`，声明设备提供的接口版本与实例。

验证时从目标产品的安装清单查这三项，再对照设备镜像。只编译成功一个模块，不能证明产品选中了它。

**Q2: [learning] init 服务名与 Binder 实例名必须相同吗？**

两者供不同的管理者使用。init 按服务名管理进程，客户进程按接口描述符和实例名向服务管理器查询对象。

Android 13 参考实现的启动名是 `vendor.vehicle-hal-default`。VehicleService.cpp 注册的是 `android.hardware.automotive.vehicle.IVehicle/default`，对应设备清单里的包名和 `IVehicle/default`。排查时分别核对启动配置里的可执行路径，以及清单、注册端和查询端拼出的完整实例名。

## 第2节　设备联调与兼容回归

**Q3: [learning] 为什么测试程序能读设备，换成 HAL 服务却失败？**

测试进程与硬件抽象层服务可能使用不同的用户、附加组和安全域。先确定失败发生在打开节点、执行设备命令还是等待数据的阶段。

让两端使用相同的节点、打开方式和只读请求，分别记录返回值与错误码。打开失败时对照服务运行身份、节点权限和策略拒绝记录。打开成功但设备命令失败时，继续比对参数布局、驱动版本和设备当前状态。

**Q4: [learning] 更新 HAL 后，旧客户端还能查询到实例就算兼容吗？**

实例可查询只验证了服务发现。旧客户端还依赖原有方法、参数含义、错误处理和事件回调。

在支持的版本组合上，使用同一组输入验证旧方法和异常返回。再让新客户端连接旧服务，检查它在缺少新能力时能否停用对应功能。最后重启测试服务，确认旧代理失效后可以重新建立连接并恢复订阅。
