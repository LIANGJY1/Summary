# 第 7 章　HAL

[上一章](../02-内核与驱动/03-板级联调.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-HAL交付.md)

> 主线：HAL 的运行形态、system/vendor 兼容边界、服务启动与注册链路、稳定 AIDL 接口版本冻结、设备排查入口与服务崩溃处理。车机 VHAL 的接口与实现细节另见 AAOS 对应主题册。本文件描述通用 Android 机制，具体行为以目标设备的平台版本、VINTF 声明和产品实现为准。

## 第1节　接口边界与运行方式

**Q1: [learning] Android HAL 有哪些运行形态？**

HAL（Hardware Abstraction Layer，硬件抽象层）为上层提供统一的硬件访问接口。排查时先确认实现与调用者是否在同一进程。

1. **稳定 AIDL 服务**：跨 system/vendor 边界时使用稳定的 Android 接口定义语言（Android Interface Definition Language，AIDL）契约，经普通 Binder 通信。
2. **独立 HIDL 服务**：存量硬件接口定义语言（HAL Interface Definition Language，HIDL）服务可通过 hwbinder 通信，故障定位要看服务端进程。
3. **直通 HIDL 实现**：客户端加载共享库并在本进程执行，库崩溃会影响调用进程，不能只查独立服务列表。

Android 8.0 起 Project Treble 明确了框架与厂商接口边界。厂商接口（Vendor Interface，VINTF）清单声明设备提供的接口，框架兼容矩阵描述所需接口，匹配通过仍需验证实际运行行为。

**Q2: [learning] JNI 为什么不能替代跨进程 HAL 调用？**

JNI（Java Native Interface）连接同一进程内的托管代码和原生实现。独立 HAL 位于另一进程，即便双方都用 C++，仍需进程间通信。

1. **语言边界**：HAL 常用 C 或 C++ 对接驱动与厂商库，AIDL 也有其他语言后端。调用方可先经 JNI 进入本地原生库，再由它发起 Binder 事务。
2. **分区边界**：跨 system/vendor 的 AIDL 接口须满足稳定性要求。厂商侧原生实现使用稳定的 libbinder_ndk 接口，不能依赖平台私有 C++ 接口。
3. **数据边界**：Binder 可传递控制命令、元数据和缓冲区句柄。图像或音频大块数据可经共享缓冲区传递，并另行协调读写时序。

例如 Java 进入本进程的原生客户端后，断开独立 HAL 服务。若本地符号仍能加载但远端调用失败，就能区分语言边界与进程边界。

依据：AOSP《AIDL for HALs》《AIDL backends》《HAL overview》。

## 第2节　服务启动与实例查询

**Q3: [learning] 独立 HAL 服务从 init 启动到可被调用要经过哪些步骤？**

独立服务需要进程启动、实例注册和线程处理请求三个条件。直通实现由调用方加载，不走这条路径。

1. **启动**：init 按 .rc 中的服务声明和触发条件启动可执行文件。按需服务可能到客户端发起查询后才启动。
2. **注册**：AAOS 13 默认 AIDL 车辆服务构造实现后，用 AServiceManager_addService 向 servicemanager 注册 `android.hardware.automotive.vehicle.IVehicle/default`。独立 HIDL 服务通过 registerAsService 向 hwservicemanager 注册。
3. **处理请求**：服务端要有线程处理对应 Binder 域的事务。即使注册成功，线程池耗尽或持锁等待仍可能使客户端阻塞。

依据：AAOS 13 的 hardware/interfaces/automotive/vehicle/aidl/impl/vhal/src/VehicleService.cpp、vhal-default-service.rc。

**Q4: [learning] 如何确认设备上的 HIDL 或 AIDL HAL 是否运行并注册？**

对照设备合并后的 VINTF 清单和运行时服务列表。清单描述预期提供的版本与实例，运行时查询反映当前调用者能看到的注册状态。

1. **HIDL**：运行 `adb shell lshal`，按完整接口和实例名查询。区分已注册服务与扫描到的直通实现库。
2. **AIDL**：运行 `adb shell service list`，核对普通 Binder 服务名。服务实现了 dump 且权限允许时，可用 `adb shell dumpsys <服务名>` 查看内部状态。
3. **声明存在却查不到**：先检查访问权限和按需启动策略，再核对 init 日志、进程状态、实例名与注册失败信息。

## 第3节　兼容与故障恢复

**Q5: [learning] 稳定 AIDL HAL 接口如何冻结版本？**

稳定 AIDL 通过版本化的接口快照检查兼容性。以名为 foo 的 aidl_interface 模块为例，开发中的变更和对外发布的版本分开管理。

1. **更新开发快照**：修改接口后执行 `m foo-update-api`，更新 `aidl_api/foo/current/`，检查它与已冻结版本是否兼容。
2. **冻结版本**：执行 `m foo-freeze-api` 生成新的编号目录、哈希和版本信息。已发布的版本目录不应手改。
3. **兼容演进**：可在结构化 parcelable 末尾追加带默认值的字段。新端读取旧数据时保留默认值，旧端读取新数据时跳过超出已知结构的尾部。
4. **设备声明**：核对 VINTF 清单中的版本与实例名，以及框架矩阵的要求。源码冻结不会自动证明设备已部署对应服务。

依据：AOSP《Stable AIDL》《AIDL for HALs》，AAOS 13 的 hardware/interfaces/automotive/vehicle/aidl/aidl_api。

**Q6: [learning] HAL 服务反复崩溃时如何定位？**

先确认哪个进程退出，再区分崩溃、服务重新注册和客户端恢复。服务名重新出现不代表硬件状态已经重建。

1. **建立时间线**：对照进程标识、init 日志和服务列表，核对 .rc 中的重启策略。设备级动作取决于服务配置。
2. **定位首个故障**：结合 tombstone、服务线程栈、事务时间和驱动返回值，区分服务自身错误、异常输入及下游故障。
3. **验证恢复**：确认客户端收到死亡通知后清理旧代理，重新获取服务并恢复订阅。死亡通知可能早于服务恢复，非幂等请求不能盲目重放。
