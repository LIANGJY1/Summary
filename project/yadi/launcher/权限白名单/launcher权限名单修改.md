# 通过 ADB 修改 Launcher 权限白名单

## 背景

Launcher 包名为 `com.yadea.launcher`。端级埋点需要监听任务切换、查询前台任务，应用清单声明了以下权限：

```xml
<!-- 端级埋点 -->
<permission name="android.permission.MANAGE_ACTIVITY_TASKS" />
<permission name="android.permission.REAL_GET_TASKS" />
```

车机上的特权应用白名单缺少这两项时，可能导致系统启动异常。实测设备为 Android 13、`userdebug` 版本，Launcher 安装在 `/system_ext/priv-app/NsrLauncher`，对应白名单为 `/system_ext/etc/permissions/com.yadea.launcher.xml`。其他设备应先确认实际分区与文件位置。

## 1. 确认设备和现状

列出设备；多台设备连接时，后续命令使用 `-s` 指定目标序列号。

```bash
adb devices -l
adb -s <设备序列号> shell 'getprop ro.build.type; pm path com.yadea.launcher'
adb -s <设备序列号> shell 'ls -l /system_ext/etc/permissions/com.yadea.launcher.xml; grep -E "MANAGE_ACTIVITY_TASKS|REAL_GET_TASKS" /system_ext/etc/permissions/com.yadea.launcher.xml'
```

如果系统尚未完成启动，`pm` 可能提示找不到 `package` 服务；仍可先检查白名单文件。若不在上述路径，检查 Launcher 所在分区的 `etc/permissions` 目录，避免修改错误分区。

## 2. 备份并修改白名单

先拉取**当前设备的文件**作为备份，保留设备原有权限：

```bash
adb -s <设备序列号> pull /system_ext/etc/permissions/com.yadea.launcher.xml ./com.yadea.launcher.xml.backup
cp ./com.yadea.launcher.xml.backup ./com.yadea.launcher.xml
```

编辑 `com.yadea.launcher.xml`，在 `<privapp-permissions package="com.yadea.launcher">` 内加入缺失项；已存在的项不要重复添加：

```xml
<!-- 端级埋点 -->
<permission name="android.permission.MANAGE_ACTIVITY_TASKS" />
<permission name="android.permission.REAL_GET_TASKS" />
```

保存后检查 XML 格式及与备份的差异：

```bash
python3 -c 'import xml.etree.ElementTree as ET; ET.parse("com.yadea.launcher.xml"); print("XML 格式正确")'
diff -u com.yadea.launcher.xml.backup com.yadea.launcher.xml
```

`diff` 在文件有差异时返回状态码 1，属正常情况。确认差异只包含预期修改。

## 3. 写入设备

以下操作要求设备允许 `adb root` 和 `adb remount`。若命令失败，应先解决设备的 root 或分区写入条件，不要继续覆盖文件。

```bash
adb -s <设备序列号> root
adb -s <设备序列号> wait-for-device
adb -s <设备序列号> remount
adb -s <设备序列号> push ./com.yadea.launcher.xml /system_ext/etc/permissions/com.yadea.launcher.xml
adb -s <设备序列号> shell 'chown root:root /system_ext/etc/permissions/com.yadea.launcher.xml; chmod 0644 /system_ext/etc/permissions/com.yadea.launcher.xml; restorecon /system_ext/etc/permissions/com.yadea.launcher.xml; ls -lZ /system_ext/etc/permissions/com.yadea.launcher.xml; grep -E "MANAGE_ACTIVITY_TASKS|REAL_GET_TASKS" /system_ext/etc/permissions/com.yadea.launcher.xml'
```

实测文件所有者为 `root:root`，权限为 `0644`，SELinux 标签为 `u:object_r:system_file:s0`。`restorecon` 按设备策略恢复标签。

## 4. 重启并验证

系统启动时读取特权权限白名单，因此写入后重启：

```bash
adb -s <设备序列号> reboot
adb -s <设备序列号> wait-for-device
adb -s <设备序列号> shell 'getprop sys.boot_completed; service check package'
```

等待 `sys.boot_completed` 返回 `1` 且 `package` 服务可用，再检查授权及前台 Activity：

```bash
adb -s <设备序列号> shell 'dumpsys package com.yadea.launcher | grep -E "android.permission.(MANAGE_ACTIVITY_TASKS|REAL_GET_TASKS)"'
adb -s <设备序列号> shell 'dumpsys activity activities | grep -E "topResumedActivity|ResumedActivity"'
```

两项权限应显示 `granted=true`；Launcher 正常进入主界面时，前台 Activity 可见 `com.yadea.launcher/.function.main.view.MainActivity`。实测两项均已授予，Launcher 主界面处于前台。

## 5. 回退与持久化

需要回退时，重复 root、remount 操作，将备份文件推回原路径，恢复所有者、权限与 SELinux 标签，然后重启。设备使用 overlay 挂载时，修改能否跨刷机或清除 overlay 保留取决于设备配置；长期修复应同步设备系统镜像中的白名单。项目内对应文件为 `whitelist/com.yadea.launcher.xml`。
