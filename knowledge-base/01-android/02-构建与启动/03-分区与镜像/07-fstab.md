# 第 20 章　fstab

[上一章](06-设备树装配.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../04-系统启动/01-启动链.md)

## 第1节　配置来源

**Q1: [learning] 首阶段 init 从哪里读取 fstab？**

Android 13 的 ReadFirstStageFstab 优先尝试设备树中的文件系统表（file system table，fstab）。读取失败后才走默认表路径，并在该分支筛选标记了 `first_stage_mount` 的条目。

这两条路径会改变排查结论。修改厂商目录中的表却看不到变化时，先确认本轮是否已经从设备树取得配置，再检查该文件在首阶段是否可见。

依据为 `system/core/init/first_stage_mount.cpp`。第二阶段脚本还可给 mount_all 指定另一份表，应分开核对。

**Q2: [learning] 多份 fstab 如何选取？**

Android 13 的 GetFstabPath 先按启动配置选择后缀，再按路径顺序找当前可见的候选文件。优先级是先比较后缀，再比较目录。

`fs_mgr_fstab.cpp` 依次尝试 `fstab_suffix`、`hardware` 和 `hardware.platform`。对于同一后缀，先查 odm、vendor 和 system 的配置目录，再查首阶段内存盘及根目录等位置。

例如专用后缀为甲，硬件名为乙。即使 vendor 中存在 `fstab.乙`，只要更早一轮在可见位置找到 `fstab.甲`，就不会按目录顺序优先选乙。记录本次启动参数和当时已挂载的目录，不能只在开机后列文件。

## 第2节　条目解析与选槽

**Q3: [learning] 如何读懂动态分区的 fstab 条目？**

先区分传给文件系统的挂载选项和由 Android 文件系统管理器解释的标志。后者决定挂载之前怎样找到、映射和验证设备。

下面用一条简化的只读 vendor 配置演示字段。假设设备采用双槽动态分区，底层名称和验证元数据已配套。

```text
vendor /vendor ext4 ro wait,logical,slotselect,avb,first_stage_mount
```

1. `vendor` 是逻辑分区基础名，`/vendor` 是挂载点，`ext4` 是预期文件系统，`ro` 请求只读挂载。
2. `wait` 要求在相应处理路径等待设备就绪。等待无法补齐缺失的驱动。
3. `logical` 声明需要逻辑设备映射。`slotselect` 使设备名称随本次启动槽位变化。
4. `avb` 请求按 Android 验证启动（Android Verified Boot，AVB）配置建立验证路径。实际产品可能显式指定验证元数据来源。
5. `first_stage_mount` 使该条目进入默认表的首阶段筛选范围。省略后不能依赖这条筛选路径完成早期挂载。

现场应以目标产品文件为准。解析入口为 Android 13 `system/core/fs_mgr/fs_mgr_fstab.cpp`。

**Q4: [learning] fstab 的 slotselect 如何选槽？**

`slotselect` 使用本次启动的槽位后缀，`slotselect_other` 使用相对的另一槽。两者影响设备选择，不改变挂载点。

例如本次后缀为 `_b`，基础名为 `vendor`。前者选择 `vendor_b`，后者选择 `vendor_a`。若基础名已经带后缀，再追加可能得到不存在的名称。

核对引导传入的后缀、fs_mgr 处理后的设备名和实际映射。升级程序设置的下次启动目标不能替代本次后缀。依据为 Android 13 `system/core/fs_mgr/fs_mgr_slotselect.cpp`。

## 第3节　挂载时机与故障

**Q5: [learning] 首阶段挂载和晚挂载有何区别？**

前者用于首阶段选择早期必需条目，后者用于 mount_all 区分早挂载和晚挂载。它们由不同的调用点检查。

Android 13 的 `fs_mgr_mount_all` 在早期模式跳过晚挂载项，晚期模式只处理标有 `latemount` 的项，还会检查其他跳过条件。把依赖未就绪的条目改成晚挂载前，必须确认下游服务没有更早读取它。

例如服务在早期向空目录写入配置，随后该位置被另一个文件系统覆盖，用户会看到文件消失。应对照写入时间、挂载时间以及该进程的挂载视图，确认读写是否落在同一文件系统。

**Q6: [learning] 节点已出现，分区为何仍未挂载？**

设备节点只能证明有可寻址的设备。挂载还取决于本轮是否选择该条目、映射与验证是否成功，以及文件系统是否能识别目标数据。

1. **没有挂载尝试**：对照实际 fstab、触发动作和 mount_all 模式。查是否被阶段条件过滤。
2. **挂载前失败**：沿逻辑设备到校验设备的创建记录找首次错误。不要把底层 super 节点当成最终挂载源。
3. **挂载调用失败**：保留文件系统类型、挂载参数、返回错误和同一时刻的内核记录。单个错误码未必能区分格式不匹配和底层读错。

若挂载已成功但应用仍看不到文件，下一步检查[进程挂载视图](04-AVB与挂载.md) Q25。
