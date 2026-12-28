# 第 26 章　APEX 更新

[上一章](05-系统服务启动.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](07-关机与重启.md)

Android Pony EXpress（APEX）用于交付可独立更新的系统模块。以下以 Android 13 支持更新的 APEX 和需要重启的暂存安装为例，基础挂载流程见[引导与挂载](../03-分区与镜像/03-引导与挂载.md) Q12。

## 第1节　模块版本与进程视图

**Q1: [learning] 系统版本相同，运行的 APEX 也相同吗？**

不一定。两台设备可能使用同一系统镜像，却激活了不同的模块更新。复现故障时要保存所涉模块的活动版本和来源。

在允许调试的设备上，第一条命令只列出 APEX 并显示版本号，第二条读取模块清单。

```bash
adb shell pm list packages --apex-only --show-versioncode
adb shell cat /apex/apex-info-list.xml
```

按模块名查找 `isActive="true"` 的记录，比较 `versionCode`、当前路径 `modulePath` 和预装路径 `preinstalledModulePath`。同一模块出现多个条目时，以活动记录判断当前选择。若清单不可读，保留包管理输出和模块激活日志，注明缺失的来源信息。

命令见 PackageManagerShellCommand，按活动标记筛选的例子见 OverlayConfig 的 getActiveApexes。

**Q2: [learning] 早启动服务为何看不到已挂载的 APEX？**

Android 13 可为启动早期和常规进程建立不同的挂载命名空间。早期服务可能只看到基础模块，稍后启动的终端已能看到完整集合。

先核对 `system/core/init/mount_namespace.cpp` 的 NeedsTwoMountNamespaces 分支。若启用了两套视图，在有权限的调试环境中比较服务与终端进程各自的 `/proc/<pid>/ns/mnt` 和 `/proc/<pid>/mountinfo`，其中 `<pid>` 替换为实际进程号。

命名空间不同还要确认目标挂载确实缺失。若两边都能看到库文件，继续核对动态链接器允许的搜索和访问范围。若仅早期视图缺失，重新评估服务启动时机或拆分早期最小依赖。

**Q3: [learning] apexd 已运行，init 为何还在等？**

进程启动只表示守护进程已经运行。Android 13 的启动脚本还会等待模块激活信号，之后才执行依赖激活结果的配置。

在 `system/core/rootdir/init.rc` 中，数据目录准备后会清空 `apexd.status` 并重启 apexd。后续 `wait_for_prop apexd.status activated` 等待激活，随后运行 `perform_apex_config`。

若日志停在等待处，先找同一次启动中数据目录准备、守护进程退出和首个模块错误。若已执行后续配置，再查其返回结果和下游进程。稍后读到 `ready` 不能反推前面各阶段耗时。

## 第2节　重启安装与恢复

**Q4: [learning] 暂存会话已就绪，模块为何仍是旧版？**

暂存会话就绪表示已为后续重启安装做好准备。判定安装结果还要核对重启后会话是否应用，以及实际激活的模块版本。

在重启前后分别执行 `adb shell pm list staged-sessions`，按同一父会话编号关联。Android 13 的 PackageManagerShellCommand 会输出以下状态。

- `isReady` → 会话已准备好，继续记录预期重启和目标版本。
- `isApplied` → 会话报告已应用，再按 Q1 核对目标模块。
- `isFailed` → 先保存 `errorMsg`，再追溯启动阶段的第一处错误。

若重启后列表已无该会话，不能从空列表判定成功。需结合重启前的编号、历史安装日志和当前活动版本。

**Q5: [learning] APEX 已激活，整组更新为何还会失败？**

一个暂存父会话可以同时包含 APEX 和应用包。Android 13 的 StagingManager 确认 APEX 激活后，还要安装本组应用，后一步仍可能失败。

例如模块激活后，配套应用因签名不兼容被拒绝。先用父子会话编号确认两者属于同一组，再对照 APEX 激活、应用安装错误和恢复请求的时间。只看最后的回退日志，容易漏掉最先失败的应用。

支持文件系统检查点的设备还可能把模块成功确认推迟到启动完成。检查点允许恢复到此前的数据状态。是否实际采用该路径，需结合 StagingManager 的检查点分支和本次恢复记录。

**Q6: [learning] 重启后版本回旧，如何确认发生过回退？**

要证明回退，需找到新版本曾经激活的证据，再把撤销记录与恢复后的旧版本对应起来。只看到旧版本也可能是新版本从未激活。

Android 13 的 StagingManager 恢复会话时会对照 apexd 的会话记录。若记录缺失、状态未知或启动后仍停在暂存状态，框架可将安装判为失败。此时应先查为什么没有激活。

若有新版本激活记录，按会话号查撤销原因、相关进程异常和下一次启动的模块清单。再核对系统槽位，区分模块恢复与[整机切槽](../05-OTA/01-刷机与OTA.md) Q18。两者可以在同一轮排障中出现。
