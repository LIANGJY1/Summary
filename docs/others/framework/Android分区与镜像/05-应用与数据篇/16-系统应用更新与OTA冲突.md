# 第 16 章 系统应用更新与 OTA 冲突：更新版怎样生效

车机量产测试中经常出现一桩令人抓狂的怪事：OTA 升级明明已经把 `/system/priv-app` 里的新版应用刷进了分区，开机一看版本却还是之前测试人员手动 `adb install` 装过的旧包；或者反过来，OTA 之后原本生效的更新版突然消失、被强行回退到了分区原版，日志里还留下一行神秘的警告：`Expecting better updated system app`。

**为什么 OTA 后系统应用的更新会突然失效、回退，甚至反向压制分区新版？只读分区改不了，系统应用“卸载更新”为什么能一键还原，却又永远无法真正卸载？**

到这里，第 14 章的伏笔（先扫只读分区、再扫 `/data/app`）与第 15 章的安装通道（落盘 `/data/app/~~随机A/包名-随机B/`）正式交汇。当一台设备同时存在“只读分区里的预置原版”与“`/data/app` 里的更新版”，且随后又叠加一次 OTA 分区替换（第 9 章）时，PMS 必须用一套严密的状态机完成仲裁。

---

## 16.1 系统应用更新的三态模型：原版没有删，只是被隐藏

只读分区（`system`/`product`/`vendor` 等）受 `dm-verity` 保护、运行期不可写。当预置系统应用（如车机导航、设置或 `CarService` 相关组件）通过第 15 章的流程安装更新包时，新 APK 会落盘到 `/data/app/~~随机A/包名-随机B/`，而**只读分区里的原版 APK 纹丝不动**。

更新包通过签名一致性与版本校验并生效后，PMS 在 `packages.xml` 中同步维护三个状态（三态模型）：

1. **代码路径改指新版**：生效的 `PackageSetting` 代码路径从只读分区切换为 `/data/app` 里的更新目录。
2. **保留系统身份并打标**：保留 `FLAG_SYSTEM`（及原有的特权/分区标志），同时置位 **`ApplicationInfo.FLAG_UPDATED_SYSTEM_APP`**（在 `dumpsys package` 中显示为 `UPDATED_SYSTEM_APP`）。
3. **隐藏原分区版本**：调用 `Settings.disableSystemPackageLPw()`（`Settings.java:848-874`），把原分区版本的 `PackageSetting` 迁入**禁用系统包列表**（`disabledSystemPackages`，供 `getDisabledSystemPkgLPr()` 查询）。

第 3 条是整个回退与 OTA 冲突仲裁的支点：原版并未被物理抹除，而是被**登记在册并隐藏起来**。正是因为手里攥着这份“原版档案”，PMS 才能在用户点击“卸载更新”时精准还原，也能在 OTA 重启扫描时一眼认出“这个系统包曾经被用户更新过”。

---

## 16.2 `/data/app` 扫描的铁门：`SCAN_REQUIRE_KNOWN` 与唯一例外

开机第二步调用 `InitAppsHelper.initNonSystemApps()`（`InitAppsHelper.java:242-264`）扫描 `/data/app` 时，与第一步扫只读分区有两个本质区别：不带 `SCAN_AS_SYSTEM`，但**强制附带 `SCAN_REQUIRE_KNOWN`**。

这道铁门定义在 `frameworks/base/services/core/java/com/android/server/pm/InstallPackageHelper.java:4150-4182`：

```java
if ((scanFlags & SCAN_REQUIRE_KNOWN) != 0) {
    if (mPm.isExpectingBetter(pkg.getPackageName())) {
        Slog.w(TAG, "Relax SCAN_REQUIRE_KNOWN requirement for package "
                + pkg.getPackageName());
    } else {
        PackageSetting known = mPm.mSettings.getPackageLPr(pkg.getPackageName());
        if (known != null) {
            if (!pkg.getPath().equals(known.getPathString())) {
                throw new PackageManagerException(INSTALL_FAILED_PACKAGE_CHANGED,
                        "Application package " + pkg.getPackageName()
                                + " found at " + pkg.getPath()
                                + " but expected at " + known.getPathString()
                                + "; ignoring.");
            }
        } else {
            throw new PackageManagerException(INSTALL_FAILED_INVALID_INSTALL_LOCATION,
                    "Application package " + pkg.getPackageName()
                            + " not found; ignoring.");
        }
    }
}
```

规则极其严苛：凡是在 `/data/app` 里扫到的 APK，必须**同时满足**“已在 `packages.xml` 中登记”且“实际目录与记录中的 `codePath` 完全一致”。这直接封死了两条旁门左道：
- 手动 `adb push` 进 `/data/app` 的 APK 目录会被抛出 `INSTALL_FAILED_INVALID_INSTALL_LOCATION` 直接忽略。
- 恢复出厂后即使 `/data/app` 存在未擦净的残留目录，因 `packages.xml` 已清零，同样进不了包表。

**唯一的例外开口就是 `mPm.isExpectingBetter(pkgName)`**：当 OTA 替换了只读分区里的系统应用时，PMS 主动放宽路径校验，允许该包的代码路径从只读分区位置变更为 `/data/app` 中的用户更新位置——否则任何已安装的用户更新版都会被 `SCAN_REQUIRE_KNOWN` 拒之门外。

---

## 16.3 OTA 冲突仲裁：三集合与 `scannedPkg × disabledPs` 2×2 决策矩阵

一次 OTA 升级可能对只读分区里的预置应用做任何改动：升级版本、原封不动、改包名，或者干脆从镜像中删掉。为了在“第一步扫完只读分区”与“第二步开扫 `/data/app`”之间安全消解冲突，`InitAppsHelper` 维护了三个临时集合（`InitAppsHelper.java:85-95`）：

- **`mExpectingBetter`**（`ArrayMap<String, File>`）：期待在 `/data/app` 中扫到更优用户更新版的系统包，值保存分区路径作为**回退备份**。
- **`mPossiblyDeletedUpdatedSystemApps`**（`List<String>`）：分区原版已消失、需要在收尾时清理或降权的更新系统包。
- **`mStubSystemApps`**（`List<String>`）：只读分区里的 stub 占位包，收尾时若未被 `/data` 完整版取代，则解压展开或禁用。

在 `initSystemApps()` 尾部，`InstallPackageHelper.prepareSystemPackageCleanUp()`（`InstallPackageHelper.java:3275-3343`）**倒序遍历** `packages.xml` 中的所有系统包（倒序是为了安全支持遍历中删除元素），按“本次只读分区是否扫到（`scannedPkg`）× 是否存在禁用原版记录（`disabledPs`）”构成一张严谨的 **2×2 决策矩阵**：

| 本次分区扫到 (`scannedPkg`) | 存在禁用记录 (`disabledPs`) | 场景含义 | PMS 动作与关键日志 |
| :---: | :---: | --- | --- |
| **有** | **无** | 正常预置系统应用 | 保持登记，不做冲突处理 |
| **有** | **有** | **核心 OTA 冲突**：曾被更新版取代，OTA 后分区又扫出新版 | 移除刚扫到的分区版 `removePackageLI(scannedPkg, true)`，路径存入 `mExpectingBetter`，打印 `WARN: Expecting better updated system app ...` |
| **无** | **无** | OTA 已彻底移除该预置系统应用 | 调用 `removePackageDataLIF()` 直接清数据，打印 `WARN: System package ... no longer exists; its data will be wiped` |
| **无** | **有** | 分区原版可能消失（或 OTA 同路径改了包名） | 若 `disabledPs` 路径不存在或包为空 → 加入 `mPossiblyDeletedUpdatedSystemApps`；否则 → 加入 `mExpectingBetter` 作回退备份 |

这段 2×2 仲裁逻辑的核心源码位于 `frameworks/base/services/core/java/com/android/server/pm/InstallPackageHelper.java:3275-3343`：

```java
for (int index = packageSettings.size() - 1; index >= 0; index--) {
    final PackageSetting ps = packageSettings.valueAt(index);
    if (!ps.isSystem()) continue;

    final String packageName = ps.getPackageName();
    final AndroidPackage scannedPkg = mPm.mPackages.get(packageName);
    final PackageSetting disabledPs = mPm.mSettings.getDisabledSystemPkgLPr(packageName);
    if (scannedPkg != null) {
        if (disabledPs != null) {
            // OTA 带入了曾被更新版取代的系统包：先移出分区版，为 /data 更新版让位
            logCriticalInfo(Log.WARN, "Expecting better updated system app for " + packageName
                    + "; removing system app. Last known codePath=" + ps.getPathString()
                    + ", versionCode=" + ps.getVersionCode()
                    + "; scanned versionCode=" + scannedPkg.getLongVersionCode());
            mRemovePackageHelper.removePackageLI(scannedPkg, true);
            expectingBetter.put(ps.getPackageName(), ps.getPath());
        }
        continue;
    }

    if (disabledPs == null) {
        logCriticalInfo(Log.WARN, "System package " + packageName
                + " no longer exists; its data will be wiped");
        mRemovePackageHelper.removePackageDataLIF(ps, userIds, null, 0, false);
    } else if (disabledPs.getPath() == null || !disabledPs.getPath().exists()
            || disabledPs.getPkg() == null) {
        possiblyDeletedUpdatedSystemApps.add(packageName);
    } else {
        expectingBetter.put(disabledPs.getPackageName(), disabledPs.getPath());
    }
}
```

整个“系统扫描 → 冲突仲裁 → `/data/app` 扫描 → 三步收尾”的状态流转如下：

```mermaid
flowchart TD
    A["1. initSystemApps(): 扫只读分区与 APEX"] --> B["2. prepareSystemPackageCleanUp()\n按 scannedPkg × disabledPs 分流"]
    B -->|"有 × 有 (OTA冲突)"| C1["removePackageLI(分区版)\n路径备份入 mExpectingBetter"]
    B -->|"无 × 无 (OTA删除)"| C2["removePackageDataLIF()\n立即清除该包数据"]
    B -->|"无 × 有 (原版失踪)"| C3["入 mPossiblyDeletedUpdatedSystemApps\n或入 mExpectingBetter 兜底"]
    C1 & C3 --> D["3. initNonSystemApps(): 扫 /data/app\n(带 SCAN_REQUIRE_KNOWN, mExpectingBetter 放宽)"]
    D --> E["4. fixSystemPackages() 三步收尾"]
    E --> E1["① cleanupDisabledPackageSettings()\n更新版不在则删包, 还在则撤销系统特权"]
    E1 --> E2["② checkExistingBetterPackages()\n/data 版扫失败或版本更低 → 用备份路径回退分区版"]
    E2 --> E3["③ installSystemStubPackages()\n解压并安装剩余 stub (必须最后执行)"]
```

把这张图读透，开篇的困惑就迎刃而解了：

- **为什么 OTA 后分区新版有时会被旧更新“暂时让位”？** 在 2×2 矩阵的“有 × 有”分支中，PMS 发现一个已被用户更新取代的包在只读分区又被扫到了，立刻主动把刚扫进内存的分区版先挪出来，塞进 `mExpectingBetter` 留作备份，把舞台让给紧接着扫描的 `/data/app` 更新版。
- **那最终到底谁赢？** 取决于紧接着的 `/data/app` 扫描与收尾第 ② 步 `checkExistingBetterPackages()`（`InitAppsHelper.java:266-280`）：如果 `/data/app` 里的更新版版本号更高且签名合法，它就继续胜出；**如果 OTA 带来的分区新版版本号高于 `/data/app` 里的更新版，或者 `/data/app` 里的更新版签名不兼容、文件损坏扫不进来**，PMS 就会在收尾阶段清理掉低版本/失效的更新版，并用 `mExpectingBetter` 中备份的路径重新扫描并回退到只读分区新版！

收尾函数 `InitAppsHelper.fixSystemPackages()` 的三步顺序同样不可打乱（`frameworks/base/services/core/java/com/android/server/pm/InitAppsHelper.java:266-280`）：

```java
@GuardedBy({"mPm.mInstallLock", "mPm.mLock"})
private void fixSystemPackages(@NonNull int[] userIds) {
    mInstallPackageHelper.cleanupDisabledPackageSettings(mPossiblyDeletedUpdatedSystemApps,
            userIds, mScanFlags);
    mInstallPackageHelper.checkExistingBetterPackages(mExpectingBetter,
            mStubSystemApps, mSystemScanFlags, mSystemParseFlags);

    // Uncompress and install any stubbed system applications.
    // This must be done last to ensure all stubs are replaced or disabled.
    mInstallPackageHelper.installSystemStubPackages(mStubSystemApps, mScanFlags);
}
```

1. **`cleanupDisabledPackageSettings()`**：处理 `mPossiblyDeletedUpdatedSystemApps`——既然只读分区里原版已经没了，若 `/data` 更新版也不在了就彻底删除；若 `/data` 版还在，则剥夺其系统特权（降级为普通用户应用）。
2. **`checkExistingBetterPackages()`**：校验 `mExpectingBetter`，凡是 `/data` 版没能成功上位或版本落后的，立刻用备份的分区路径恢复只读分区版本。
3. **`installSystemStubPackages()`**：**必须放在最后一步**。所谓 stub 机制，是指只读分区里只放一个极小的占位 APK 和压缩包（如 `.apk.gz`）以节省分区空间（第 14 章 `applyPolicy` 检测到同名压缩文件即标记 `setStub(true)`）。放到最后，是为了确保所有已被 `/data` 完整更新版取代或被禁用的 stub 都已尘埃落定，只对真正需要的 stub 执行解压安装。收尾完成后，`initNonSystemApps()` 随即清空 `mExpectingBetter` 并调用 `pruneRenamedPackagesLPw()` 清理改名记录。

---

## 16.4 “卸载更新”与系统应用为什么不能真正卸载

当你在系统设置里对一个更新过的系统应用点击“卸载更新”时，PMS 按四步执行还原：

1. **物理删除更新目录**：调用 `RemovePackageHelper.removeCodePathLI()`（`frameworks/base/services/core/java/com/android/server/pm/RemovePackageHelper.java:82-108`），经 `installd` 的 `rmPackageDir()` 删除 `/data/app/~~随机A/包名-随机B/`；若父目录以 `~~`（`RANDOM_DIR_PREFIX`）开头，连同这个独占的随机父目录及其解析缓存一并删掉，不留空壳垃圾：

```java
final File codePathParent = codePath.getParentFile();
final boolean needRemoveParent = codePathParent.getName().startsWith(RANDOM_DIR_PREFIX);
final String packageName = codePath.getName(); // 实际为 "包名-Base64随机" 目录名
mInstaller.rmPackageDir(packageName, codePath.getAbsolutePath());
if (needRemoveParent) {
    mInstaller.rmPackageDir(packageName, codePathParent.getAbsolutePath());
    removeCachedResult(codePathParent);
}
```

2. **清除更新状态**：删除 `disabledSystemPackages` 中的隐藏记录，并清除 `FLAG_UPDATED_SYSTEM_APP` 标志。
3. **代码路径回指原版**：重新扫描只读分区中的原版 APK，恢复其包表登记。
4. **按条件决定是否清数据**：查看 `DeletePackageHelper.java:631-640` 可知，只有当回退造成**版本号降低**或 **`appId` 变更**时，PMS 才会清除应用数据；否则保留数据。

**为什么系统应用永远无法真正卸载？** 根本原因在于物理载体：原版 APK 固化在只读镜像里，运行期无法删除。开发者在车机上常用的 `pm disable-user` 或 `pm uninstall --user <id>`，操作的全部是**用户级状态**（写入 `/data/system/users/<id>/package-restrictions.xml`）：

- **停用（`pm disable-user` / 设置“停用”）**：将该用户的组件启用状态置为禁用，代码文件不动。
- **按用户卸载（`pm uninstall --user <id>`）**：在权限允许时将该用户的 `installed` 标志置为 `false`，并按标志决定是否删除该用户的私有数据目录（`DeletePackageHelper.java:416-425, 568-589`）。在 AAOS 多用户车机上，主驾用户“卸载”某个系统应用时，副驾用户依然可以正常使用，只读分区里的 APK 始终原封不动。

---

## 16.5 系统应用预置与用户安装全景对照

把第 14、15、16 章的完整机制收束到同一张对照表里，两类包的生命周期差异一目了然：

| 维度 | 系统应用预置（第 14 章） | 用户安装 / 系统应用更新（第 15–16 章） |
| --- | --- | --- |
| APK 来源 | 构建期放入只读分区镜像 | 运行期经 `PackageInstaller` 会话写入 |
| 代码路径 | `/system/priv-app/...` 等只读路径 | `/data/app/~~随机A/包名-随机B/` |
| 是否复制文件 | 否（直接扫描登记） | 是（暂存 `vmdl*.tmp` → 原子 `rename`） |
| 系统身份 | 目录扫描赋予 `SCAN_AS_SYSTEM` | 普通应用无；系统应用更新继承并加 `UPDATED_SYSTEM_APP` |
| 开机路径校验 | 按预置分区表扫描 | 强制 `SCAN_REQUIRE_KNOWN`（仅 `mExpectingBetter` 放宽） |
| 物理删除能力 | 不可删除（只读分区，仅可按用户停用/隐藏） | 可物理删除（含 `~~随机A` 父目录） |
| 数据目录准备 | 开机扫描后 `fixAppsDataOnBoot()` 补齐 | 安装提交后 `executePostCommitSteps()` 锁外准备 |
| 持久化账本 | `/data/system/packages.xml` | `/data/system/packages.xml` |

---

## 16.6 实战排查与避坑指南

### 场景 1：OTA 升级后，系统应用版本号却“退回”或没变成 OTA 新版

先查 `dumpsys package` 中的两个关键块——`Packages:`（当前生效版）与 `Hidden system packages:`（被隐藏的分区原版）：

```bash
adb shell dumpsys package com.example.sysapp | grep -E "codePath=|versionCode=|pkgFlags=|Hidden system packages" -A 4
adb logcat -b main -d | grep -E "Expecting better|Relax SCAN_REQUIRE_KNOWN|no longer exists"
```

- 如果 `codePath` 仍在 `/data/app/...` 且 `versionCode` 高于或等于 OTA 分区版，说明之前测试装的更新版版本号更高，按策略优先保留了用户更新版；执行 `adb shell pm uninstall --user 0` 或在设置中“卸载更新”即可切回 OTA 分区版。
- 如果 OTA 升级想强制覆盖线上已存在的 `/data/app` 更新版，**必须保证 OTA 镜像中的 `versionCode` 严格高于线上已发布的更新版，且签名证书一致**。

### 场景 2：系统应用更新安装后，OTA 换了签名导致更新版神秘消失

如果研发测试环境误用了不同密钥（例如 debug 密钥 vs release 密钥）构建 OTA 镜像，重启扫描 `/data/app` 时，旧更新版会因签名不匹配无法通过 `reconcile`，最终在 `checkExistingBetterPackages()` 阶段被淘汰并强制回退到只读分区版本。排查时直接比对 `dumpsys package` 与 OTA 镜像内 APK 的签名摘要即可定案。

### 场景 3：用 `pm uninstall` 卸载系统应用失败，报 `DELETE_FAILED_INTERNAL_ERROR`

系统应用不能做整包物理卸载。调试阶段若想针对当前用户隐藏它，需显式指定用户号：

```bash
# 对 user 10（AAOS 常见副用户）卸载/隐藏系统应用
adb shell pm uninstall -k --user 10 com.example.sysapp
# 如需恢复该用户的系统应用
adb shell cmd package install-existing --user 10 com.example.sysapp
```

---

## 16.7 本章核心要点

- **三态模型**：系统应用更新版落盘 `/data/app`，只读分区原版不被删除，而是转入 `disabledSystemPackages` 隐藏，同时置位 `FLAG_UPDATED_SYSTEM_APP`。
- **`SCAN_REQUIRE_KNOWN` 铁门**：开机扫描 `/data/app` 要求包已在 `packages.xml` 登记且路径完全匹配；仅 `mExpectingBetter` 中的 OTA 冲突包允许放宽路径校验。
- **2×2 OTA 冲突仲裁**：`prepareSystemPackageCleanUp()` 按 `scannedPkg × disabledPs` 分流；分区版与禁用记录同时存在时，先移出分区版让位并备份路径到 `mExpectingBetter`，再由 `/data/app` 扫描与 `fixSystemPackages()` 决定最终胜者。
- **收尾三步顺序固定**：清理已消失的更新包 → 回退未生效的期待包 → 解压展开 stub 包（必须最后）。
- **还原与用户级卸载**：“卸载更新”删除 `/data/app` 更新目录（含 `~~随机A` 父目录）并回指原版，仅版本降级或 `appId` 变更时清数据；系统应用不可物理卸载，停用与按用户卸载只修改用户级状态。

至此，APK 代码从构建、烧录、开机扫描、运行期安装到更新冲突的全部路径都已贯通。最后一块拼图回到运行期进程自身：当 `CarService` 或普通应用真正跑起来读写数据时，为什么同一个包会出现 `/data/data`、`/data/user/0`、`/data/user_de/0` 多个路径？为什么 `adb shell` 看到的目录树和应用进程看到的不一样？第 17 章为全书正文收官。

---

[← 上一章：第 15 章 APK 安装与四阶段提交](15-APK安装与四阶段提交.md) | [返回总目录](../README.md) | [下一章：第 17 章 应用数据目录与存储视图 →](17-应用数据目录与存储视图.md)
