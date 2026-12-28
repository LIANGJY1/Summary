# 第 33 章　Fastboot 诊断

[上一章](01-刷机与OTA.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](03-整机线刷.md)

## 第1节　连接与分区命名

**Q1: [learning] 如何确认 fastboot 设备和运行环境？**

先确认主机看到的设备序列号，再向指定设备查询产品和执行环境。主机工具名称相同，设备端可能运行引导程序实现或用户空间 fastbootd。

在测试台架只执行查询，以下用 `SERIAL` 代替首条命令列出的目标序列号。

```bash
fastboot devices
fastboot -s SERIAL getvar product
fastboot -s SERIAL getvar is-userspace
```

`-s` 指定目标设备，`product` 返回产品标识，`is-userspace` 返回 `yes` 表示用户空间实现。若变量不受支持，保留原始失败响应，再查设备界面和进入路径。产品标识也未必区分同一平台的全部车型配置。

依据为 Android 13 `system/core/fastboot/fastboot.cpp` 和 `device/variables.cpp`。

**Q2: [learning] has-slot 成功为何仍查不到逻辑分区？**

Android 13 的 fastbootd 在 GetHasSlot 中给基础分区名附加当前槽后缀，GetPartitionIsLogical 则按传入的具体名称查找。两次查询的输入含义不同。

假设当前槽为 a，目标布局使用 `system_a`。依次执行以下只读查询，示例假设只连接一台设备。

```bash
fastboot getvar current-slot
fastboot getvar has-slot:system
fastboot getvar is-logical:system_a
```

第一条确认当前槽，第二条检查基础名是否存在对应带槽分区，第三条检查指定实例是否为逻辑分区。若实际槽为 b 或设备不使用后缀，要按真实布局替换名称。找不到分区与明确返回物理分区是不同结果。

## 第2节　槽位与快照容量

**Q3: [learning] 新槽未标成功也能启动吗？**

可以。某槽尚未获得启动成功标记，同时也尚未被标记为不可启动。仅凭这两个值不能判断它是否为下次优先目标。

例如新写入的 b 槽，分别查询 `fastboot getvar slot-successful:b` 和 `fastboot getvar slot-unbootable:b`。前者描述成功确认，后者描述不可启动状态。两项都必须先确认查询成功。

再核对当前槽、引导程序的选择记录和更新客户端的激活意图。若新槽已被尝试多次，继续查剩余次数和首次失败原因。依据为 Android 13 fastbootd 的 GetSlotSuccessful 与 GetSlotUnbootable。

**Q4: [learning] 快照状态为 none 就是合并完成吗？**

不能。Android 13 的 GetSnapshotUpdateStatus 只把启动控制接口中的部分枚举映射为独立文本，其他返回值可能都显示为 `none`。

在支持的设备上，`fastboot getvar snapshot-update-status` 返回 `snapshotted` 或 `merging` 时，分别表明接口报告快照状态或合并中。若接口不可用，查询本身会失败，这与成功返回 `none` 也不同。

要确认清理完成，继续核对[升级故障](07-升级故障.md) Q3、资源回收和后续更新预检。仅凭一条简化状态不能决定是否可以切槽或清理数据。

**Q5: [learning] 分区能装下镜像就能用吗？**

容量只回答目标能否容纳对应的写入范围。还要核对目标分区身份、镜像格式、硬件组合和启动验证关系。

例如对 `system_a` 执行 `fastboot getvar partition-size:system_a`，先确认返回值的数制和单位，再与稀疏镜像展开后的逻辑长度比较。把压缩包字节数直接与分区大小比较没有意义。

若大小满足要求，继续核对当前设备的动态分区元数据、产品版本及与验证元数据的配套关系。离线检查见[系统镜像](../03-分区与镜像/02-系统镜像.md) Q6、Q13。
