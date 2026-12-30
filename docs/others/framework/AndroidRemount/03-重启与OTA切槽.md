# 03　OTA 已切到 B 槽，为什么还看得到 A 槽调试时推送的文件？

**切槽改变系统镜像的来源。旧调试文件能否继续生效，还取决于保存它的空间是否保留、开机时是否重新挂载。** 现场记录能证明抓取时存在覆盖层，无法单独证明文件来自哪一次调试。

## 1. 同一个文件，两次开机

假设 A 槽的配置值为 `v1`，B 槽已升级到 `v2`，工程师在 A 槽调试时推送了 `debug`。

| 时刻 | 当前下层 | 生效的上层同名文件 | 重新打开路径读到 |
| --- | --- | --- | --- |
| A 槽出厂 | v1 | 无 | v1 |
| A 槽推送后 | v1 | debug | debug |
| B 槽启动，原上层被重新挂载 | v2 | debug | debug |
| B 槽启动，上层已清理或未挂载 | v2 | 无 | v2 |

第三行最容易误判。此时没有被覆盖的其他文件已经来自 B 槽，只有命中上层的路径仍显示调试内容。即使 B 槽镜像删除了这个配置，上层独立存在的同名文件也可能继续可见。

## 2. 启动时，槽位与上层目录分别怎么选？

1. **选下层**。[fs_mgr_update_for_slotselect](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_slotselect.cpp#L56) 给带 `slotselect` 的 fstab 条目追加当前槽位后缀。例如 `vendor` 对应 `vendor_b`。Virtual A/B 更新期间，实际读块还可能经过快照映射。
2. **找回存储**。[第一阶段 init](/home/liang/Project/AAOS13/system/core/init/first_stage_mount.cpp#L595) 在基础挂载完成后调用 [MapScratchPartitionIfNeeded](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L1577)。若后端是数据分区上的镜像，启动阶段可通过保存的映射信息重新访问它。
3. **判断是否叠加**。[fs_mgr_overlayfs_mount_all](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L1329) 遍历候选挂载点，跳过已启用 verity 的条目，尝试挂载 scratch 和对应的 overlay。
4. **寻找上层目录**。[fs_mgr_get_overlayfs_candidate](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L312) 取挂载点末级名称 `vendor`，查找 `overlay/vendor/upper` 和 `work`。这里没有拼接 `_a` 或 `_b`。

因此，**同一个目录名只说明有机会复用**。如果新槽启用了校验、后端被重建、映射失败或目录不可用，旧上层就不会通过这条路径生效。

## 3. OTA 会自动保留调试修改吗？

AAOS 13 的 [PreparePartitionsForUpdate](/home/liang/Project/AAOS13/system/update_engine/aosp/dynamic_partition_control_android.cc#L455) 检测到覆盖层时打印警告，提示它可能与更新争用资源，并建议必要时执行 `adb enable-verity`。这个判断本身既没有清理覆盖层，也没有直接终止升级。

后续结果取决于可用空间、更新方式、目标槽校验状态和产品定制。**不能把跨槽残留当成 OTA 对调试文件的保留承诺。** Virtual A/B 的快照用于交付和合并新版本的块数据，OverlayFS 则按路径覆盖文件。快照合并完成也不能证明调试文件已消失。

## 4. 为什么恢复出厂设置后消失了？

[Recovery 的 WipeData](/home/liang/Project/AAOS13/bootable/recovery/install/wipe_data.cpp#L81) 会擦除数据分区，并按设备配置处理 cache、metadata 和厂商钩子。若 scratch 依赖数据分区的镜像或映射信息，擦除后可能无法再挂载原上层。若 scratch 位于 super，则还要查设备实际清理逻辑。

恢复出厂同时可能删除 `/data/app` 中的应用更新和应用配置。仅凭“恢复后正常”无法区分这些原因。**先保存挂载记录、文件摘要和包路径，才有机会还原现场。**

[文件读写与覆盖](./02-文件读写与覆盖.md) · [系列目录](./README.md) · [现场排查与恢复](./04-现场排查与恢复.md)
