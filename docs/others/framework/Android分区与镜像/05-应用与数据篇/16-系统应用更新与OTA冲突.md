# 第 16 章 系统应用更新与 OTA 冲突：更新版怎样生效

车机量产测试中经常冒出两桩看似矛盾的怪事：
- **怪事 A**：OTA 升级明明把新版预置应用刷进了 `/system/priv-app`，开机一看版本号却还是之前测试同学手动 `adb install` 装的那个包；
- **怪事 B**：反过来，OTA 升级后原本好好的更新版突然“消失”，被强行退回到了分区版，logcat 里留下一句警告：`Expecting better updated system app`。

这一章全程用**车机预置导航 `CarNav` 的版本号演进**（出厂 **v10** → 安装更新 **v12** → 分别遭遇 OTA **v15** / OTA **v11** / OTA 移除）一步步推演，彻底讲透：**只读分区改不了，系统应用更新落哪儿？OTA 与旧更新狭路相逢究竟谁赢？“卸载更新”为什么能还原，系统应用却永远卸不掉？**

---

## 16.1 第一幕：安装更新 v12——原版 v10 没有删，只是被隐藏

只读分区（`system`/`product`/`vendor`）受 `dm-verity` 保护、运行期不可写。出厂时 `CarNav` **v10** 躺在 `/system/priv-app/CarNav/`。某天用户通过应用商店（或测试同学通过 `adb install`）安装了 **v12**，它走第 15 章的流程落盘到 `/data/app/~~随机A/com.demo.carnav-随机B/`，而**只读分区里的 v10 纹丝不动**。

签名和版本校验通过后，PMS 在 `packages.xml` 中为 `CarNav` 切入**三态模型**：
1. **生效路径改指 v12**：当前活跃的 `PackageSetting` 指向 `/data/app/~~随机A/com.demo.carnav-随机B/`；
2. **保留系统身份并打标**：继承原有 `FLAG_SYSTEM` 与特权标志，同时置位 **`FLAG_UPDATED_SYSTEM_APP`**（`dumpsys package` 中显示为 `UPDATED_SYSTEM_APP`）；
3. **隐藏分区原版 v10**：调用 `Settings.disableSystemPackageLPw()`（`Settings.java:848-874`），把原分区 v10 的记录迁入**禁用系统包列表**（`disabledSystemPackages`，即 `dumpsys` 里的 `Hidden system packages`）。

**记住这个支点**：手里攥着 `disabledSystemPackages` 这份原版档案，PMS 既能在用户点“卸载更新”时一键还原 v10，也能在下次 OTA 重启时一眼认出“这个系统应用曾经被更新过”。

---

## 16.2 第二幕：`/data/app` 的铁门 `SCAN_REQUIRE_KNOWN`

开机第二步 `initNonSystemApps()`（`InitAppsHelper.java:242-264`）扫描 `/data/app` 时，强制附带标志 **`SCAN_REQUIRE_KNOWN`**（`InstallPackageHelper.java:4150-4182`）：
- **硬规矩**：`/data/app` 里扫到的每个 APK，必须已在 `packages.xml` 中登记，且磁盘路径与登记的 `codePath` 完全一致。
- **直接效果**：手动 `adb push` 进 `/data/app` 的野目录会抛 `INSTALL_FAILED_INVALID_INSTALL_LOCATION` 被拒；恢复出厂后即使 `/data/app` 有残留目录，因 `packages.xml` 已清零也进不了包表。
- **唯一例外开口 `mExpectingBetter`**：当 OTA 替换了只读分区里的系统应用时，PMS 主动把该包放进 `mExpectingBetter` 名单，**放宽路径校验**，允许它在第二步扫描时合法匹配 `/data/app` 里的更新目录。

---

## 16.3 第三幕：OTA 冲突仲裁——用 `CarNav` 的 3 个真实剧本推演

现在，装有 **分区 v10 + `/data/app` 更新版 v12** 的车机收到了一次 OTA 升级并重启。开机扫描分为连续四步：`initSystemApps()` 扫只读分区 → `prepareSystemPackageCleanUp()` 分类标记 → `initNonSystemApps()` 扫 `/data/app` → `fixSystemPackages()` 三步收尾。

直接看三种真实剧本怎么走完这套状态机：

### 剧本 A：OTA 把只读分区升到了 v15（比 `/data/app` 的 v12 更高）
1. **扫只读分区**：PMS 扫到分区新版 **v15**。
2. **冲突标记**：`prepareSystemPackageCleanUp()`（`InstallPackageHelper.java:3275-3343`）发现 `CarNav` 在 `disabledSystemPackages` 里有隐藏记录，于是**先移出刚扫到的分区版 v15**，把分区路径备份进 `mExpectingBetter`（打印 `WARN: Expecting better updated system app ...`），给即将扫描的 `/data/app` 让出舞台。
3. **扫 `/data/app`**：凭 `mExpectingBetter` 放宽铁门，扫到用户更新版 **v12**，比对发现 `v12 < v15`。
4. **收尾裁决**：`checkExistingBetterPackages()` 淘汰低版本 **v12**，用 `mExpectingBetter` 里备份的分区路径重新扫描并启用 **分区新版 v15**！

### 剧本 B：OTA 只把只读分区升到了 v11（比 `/data/app` 的 v12 更低）
- 前两步完全相同：扫到 v11 → 暂移入 `mExpectingBetter`。
- 第三步扫 `/data/app` 时，发现 **v12 > v11** 且签名合法，于是 **v12 胜出继续生效**！
- **这就解开了开篇的怪事 A**：如果 OTA 刷进去的版本号没有严格高于之前测试装的 `/data/app` 更新版，开机看到的依然是旧更新版！
- **反例（OTA 换了签名）**：若研发误用另一套密钥编了 OTA 里的 v11，扫描 `/data/app` 里的 v12 时会因签名不兼容校验失败，最终在 `checkExistingBetterPackages()` 中被淘汰并**强制回退到分区版 v11**（开篇怪事 B）。

### 剧本 C：OTA 直接从系统镜像里删掉了预置 `CarNav`
- 第一步扫只读分区：`scannedPkg == null`（分区里已查无此包）。
- **分支 1（此前没装过更新版，`disabledPs == null`）**：直接调 `removePackageDataLIF()` 彻底清除该包数据（打印 `no longer exists; its data will be wiped`）。
- **分支 2（此前在 `/data/app` 装过 v12，`disabledPs != null`）**：记入 `mPossiblyDeletedUpdatedSystemApps`；收尾时 `cleanupDisabledPackageSettings()` 检查若 `/data` 版还在，则**剥夺其系统特权，降级为普通用户应用**；若不在了则彻底清理。

### 状态机全景图与 2×2 速查表

```mermaid
flowchart TD
    A["1. initSystemApps(): 扫只读分区与 APEX"] --> B["2. prepareSystemPackageCleanUp()\n按 scannedPkg × disabledPs 分流"]
    B -->|"有 × 有 (剧本 A/B)"| C1["暂移分区版，路径备份入 mExpectingBetter"]
    B -->|"无 × 无 (剧本 C 分支 1)"| C2["removePackageDataLIF() 立即清数据"]
    B -->|"无 × 有 (剧本 C 分支 2)"| C3["入 mPossiblyDeletedUpdatedSystemApps\n或入 mExpectingBetter 兜底"]
    C1 & C3 --> D["3. initNonSystemApps(): 扫 /data/app\n(带 SCAN_REQUIRE_KNOWN, mExpectingBetter 放宽)"]
    D --> E["4. fixSystemPackages() 固定三步收尾"]
    E --> E1["① cleanupDisabledPackageSettings()\n原版消失的更新包：不在则删，在则降权"]
    E1 --> E2["② checkExistingBetterPackages()\n/data 版扫失败或版本更低 → 回退分区备份版"]
    E2 --> E3["③ installSystemStubPackages()\n最后解压并安装剩余 stub 占位包"]
```

| 分区扫到 (`scannedPkg`) | 有禁用原版 (`disabledPs`) | 对应场景 | PMS 动作 |
| :---: | :---: | --- | --- |
| **有** | **无** | 正常预置系统应用 | 保持登记 |
| **有** | **有** | **OTA 冲突（剧本 A/B）** | 暂移分区版、路径入 `mExpectingBetter`，由 `/data/app` 扫描与收尾决胜负 |
| **无** | **无** | **OTA 移除（剧本 C1）** | 立即清除应用数据 |
| **无** | **有** | **原版失踪（剧本 C2）** | 路径失效入 `mPossiblyDeletedUpdatedSystemApps`，收尾清理或剥夺系统特权 |

> **为什么 `installSystemStubPackages()` 必须在收尾最后一步？**（`InitAppsHelper.java:266-280`）只读分区有时为了省空间只放一个极小的 stub 占位 APK + 压缩包（`.apk.gz`）。放到最后，是为了确保所有已被 `/data` 完整更新版取代或被禁用的 stub 都已尘埃落定，只对真正需要的 stub 执行解压安装。

---

## 16.4 第四幕：“卸载更新”与为什么系统应用永远卸不掉

在设置里对更新到 **v12** 的 `CarNav` 点“卸载更新”，PMS 依次做四件事：
1. **物理删除 `/data/app` 更新目录**：经 `RemovePackageHelper.removeCodePathLI()`（`:82-108`）调用 `installd` 删掉 `/data/app/~~随机A/com.demo.carnav-随机B/`，同时把独占的 `~~随机A` 父目录及其解析缓存一并清干净；
2. **清除更新状态**：删掉 `disabledSystemPackages` 中的 v10 隐藏记录，清除 `FLAG_UPDATED_SYSTEM_APP`；
3. **回指只读分区原版**：重新扫描 `/system/priv-app/CarNav/` 里的 **v10** 恢复登记；
4. **按条件决定是否清数据**（`DeletePackageHelper.java:631-640`）：由于 v12 回退到 v10 属于**版本号降低**（或 `appId` 变更），PMS 会清空应用数据避免旧版读新版数据库崩溃；若版本未降且 `appId` 未变则保留数据。

**为什么系统应用永远无法真正卸载？** 因为物理 APK 固化在只读分区里删不掉。你在车机上执行的 `pm disable-user` 或 `pm uninstall --user 10` 操作的都是 `/data/system/users/10/package-restrictions.xml` 里的**用户级状态**——主驾 user 10“卸载”了 `CarNav`，副驾 user 11 依然照常使用，只读分区里的 APK 纹丝不动。

---

## 16.5 第 14–16 章全景对照与排查速查

| 维度 | 系统应用预置（第 14 章） | 用户安装 / 系统应用更新（第 15–16 章） |
| --- | --- | --- |
| 代码路径 | `/system/priv-app/...` 等只读路径 | `/data/app/~~随机A/包名-随机B/` |
| 是否复制文件 | 否（开机直接扫描登记） | 是（暂存 `vmdl*.tmp` → 原子 `rename`） |
| 开机校验 | 按六大预置分区表扫描 | 强制 `SCAN_REQUIRE_KNOWN`（仅 `mExpectingBetter` 放宽） |
| 物理删除能力 | 不可删除（仅按用户停用/隐藏） | 可物理删除（含 `~~随机A` 父目录） |

**高频排查命令**：
```bash
# 1. 同时看当前生效版与被隐藏的分区原版
adb shell dumpsys package com.demo.carnav | grep -E "codePath=|versionCode=|pkgFlags=|Hidden system packages" -A 4

# 2. 查 OTA 冲突仲裁日志
adb logcat -b main -d | grep -E "Expecting better|Relax SCAN_REQUIRE_KNOWN|no longer exists"

# 3. 多用户车机按用户隐藏/恢复系统应用（普通 pm uninstall 会报 DELETE_FAILED_INTERNAL_ERROR）
adb shell pm uninstall -k --user 10 com.demo.carnav
adb shell cmd package install-existing --user 10 com.demo.carnav
```

---

## 16.6 本章核心要点

- **三态模型**：系统应用更新落盘 `/data/app` 并获 `FLAG_UPDATED_SYSTEM_APP`，只读原版转入 `disabledSystemPackages` 隐藏，成为还原与 OTA 仲裁的锚点。
- **OTA 决胜法则**：冲突包先暂移入 `mExpectingBetter` 放宽 `/data/app` 校验；最终谁版本号高且签名合法谁胜出——因此 OTA 想强制覆盖线上更新版，**`versionCode` 必须严格高于线上版且签名一致**。
- **卸载边界**：“卸载更新”删 `/data/app` 目录并回指原版（版本降级会清数据）；系统应用不可物理卸载，停用与按用户卸载只改用户级状态。

至此，APK 代码从构建、烧录、扫描、安装到更新冲突的全路径全部贯通。最后一块拼图进入应用运行期内部：为什么同一个 `com.demo.nav` 会出现 `/data/data`、`/data/user/0`、`/data/user_de/0` 多个路径？为什么 `adb shell` 看到的目录和 App 代码看到的不一样？第 17 章收官揭晓。

---

[← 上一章：第 15 章 APK 安装与四阶段提交](15-APK安装与四阶段提交.md) | [返回总目录](../README.md) | [下一章：第 17 章 应用数据目录与存储视图 →](17-应用数据目录与存储视图.md)
