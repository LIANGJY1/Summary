# 01　adb remount 怎样让只读路径可写？

假设要把调试配置推到 `/vendor/etc/demo.conf`。`adb root` 让支持调试的设备以 root 身份运行 adbd，但内核仍会拒绝向只读挂载写入。`adb remount` 解决的是下一步，**给目标路径提供可写的文件系统视图**。

## 1. 一条命令经过谁？

[ADB 客户端](/home/liang/Project/AAOS13/packages/modules/adb/client/commandline.cpp#L1479)先协商设备能力。支持 `remount_shell` 时通过 shell 执行命令，兼容路径发送 `remount:`，由 [adbd](/home/liang/Project/AAOS13/packages/modules/adb/daemon/services.cpp#L274) 启动 `/system/bin/remount`。设备端的关键决策集中在 `fs_mgr_remount.cpp`。

| 顺序 | 设备端的判断 | 对本次写入的影响 |
| --- | --- | --- |
| 1 | [检查构建与权限](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L156)，再按 [fstab 筛选挂载点](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L244) | 只有允许调试、权限足够且符合条件的目标才继续 |
| 2 | [检查目标的 verity 状态](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L307) | dm-verity 按哈希树校验底层块。若刚修改校验状态，需要重启让新的设备映射生效 |
| 3 | [准备覆盖层](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L337) | 对需要覆盖的目标分配空间并建立目录 |
| 4 | [挂载覆盖层](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L399)，再以 [MS_REMOUNT](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_remount.cpp#L454) 更新挂载标志 | 目标路径最上面的文件系统决定这次写入落在哪里 |

`adb remount -R` 允许工具在需要时重启。看到重启提示应先等设备启动，再执行 `adb root` 和 `adb remount`，确认目标挂载为 `rw` 后再推送。

## 2. 为什么有时直接写，有时要加一层？

动态分区解决的是如何从 `super` 分配块空间。能否直接写，还取决于这些块上放的文件系统。[fs_mgr_overlayfs_enabled](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L238) 会检查剩余空间、块设备信息及共享块等条件。

- **直接重挂载**。例如支持写入、有可用空间且允许改为读写的 ext4。成功后修改落在原文件系统，后续清理 OverlayFS 无法撤销。
- **叠加挂载**。EROFS 只支持读取，部分 ext4 镜像也因共享块或空间不足而不适合直接写。此时可保留原文件系统，把新增和修改放到另一个可写文件系统。
- **准备失败**。内核缺少支持、空间不足或校验状态不允许时，目标可能仍是只读。要逐个检查 `/system`、`/vendor` 的结果。

## 3. 可写空间从哪里来？

`scratch` 是调试覆盖使用的存储空间。以常见动态分区设备为例，[创建逻辑](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L1203)先检查可复用的设备。在可使用 super 的分支中，Virtual A/B 设备若能可靠地固定 `/data` 文件占用的块，可[创建后备镜像](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L1146)。另一条路径是[在 super 中分配逻辑分区](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L1032)。

两种后端都可能映射为 `/dev/block/dm-N` 并挂到 `/mnt/scratch`。编号只在当前映射中有意义。看到 `dm-0` 或 `f2fs` 仍无法断定存储来自哪里。

```text
/mnt/scratch/overlay/
├── system/   → upper/ 和 work/
└── vendor/   → upper/ 和 work/
```

[fs_mgr_get_overlayfs_options](/home/liang/Project/AAOS13/system/core/fs_mgr/fs_mgr_overlayfs.cpp#L342) 把原目录与对应的 upper、work 交给内核。此后程序仍然打开 `/vendor/etc/demo.conf`，文件查找交给 OverlayFS。

[系列目录](./README.md) · [文件读写与覆盖](./02-文件读写与覆盖.md)
