# 第 15 章 APK 安装与四阶段提交：一个 APK 怎样进入系统

在车机或手机上执行 `adb install app.apk` 时，哪怕数据线在中途突然松动、甚至整机意外断电，重启后系统里既不会出现一个打不开的半残图标，也不会让原来的旧版 App 崩溃失效。

**为什么安装中途断电不会留下半残 APK？一个 APK 从字节流变成 `/data/app/~~随机A/包名-随机B/base.apk`，再到私有数据目录就绪，中间究竟经历了怎样的原子性保障？**

与第 14 章“已在只读分区、开机直接登记”的预置扫描不同，运行期安装面对的是**尚不存在的文件**：无论第三方应用，还是第 16 章中 `CarService` 这类系统应用的更新包，都必须先由 `PackageInstaller` 将字节安全写入 `/data/app`，再汇入 PMS 的包登记流水线。本章以普通内部卷安装（非增量、非 staged）为主线，拆解从会话暂存、原子改名、四阶段提交到 `installd` 创建数据目录的完整工程设计。

---

## 15.1 四次状态跃迁与原子性设计全景

一次运行期安装本质上是四次清晰的状态跃迁，每一步都围绕“失败可清理、提交必原子”展开：

```mermaid
flowchart LR
    S0["APK 字节流 (adb / 应用商店)"] --> S1["① 暂存代码\n/data/app/vmdl<id>.tmp/\n(写 APK + 抽 .so)"]
    S1 -->|"Os.rename (同文件系统原子操作)\n+ restorecon"| S2["② 改名激活\n/data/app/~~随机A/包名-随机B/"]
    S2 -->|"prepare → scan (锁外)\nreconcile → commit (mLock内)"| S3["③ 四阶段提交\n更新内存包表 + packages.xml"]
    S3 -->|"释放 mLock 后异步/收尾"| S4["④ 准备数据\ninstalld 按用户状态建 CE/DE 目录"]
```

对比第 14 章，预置扫描从只读分区已有路径直接跳进第 ③ 步；而运行期安装必须先走完 ①② 两步把代码落地并激活，再共用同一套调和与提交引擎，最后由 `installd` 补齐第 ④ 步的应用数据目录。

---

## 15.2 会话暂存与复制：为什么暂存目录必须留在 `/data/app`

普通安装由 `PackageInstaller` 创建**安装会话（Session）**统一管理，一套多 split APK 可以在同一个会话里分批写入、最后一次提交。暂存目录的命名和位置（`PackageInstallerService.java:984-1020`、`Environment.java:533-541`）暗藏两处精妙的防呆设计：

1. **同文件系统保证原子 `rename`**：普通内部卷的暂存目录是 `/data/app/vmdl<sessionId>.tmp`，与最终代码路径同在 `/data` 文件系统下。正如第 2–3 章所述，**同一文件系统内的 `rename` 只需原子修改目录项，不存在“搬了一半断电”的中间态**；若跨文件系统，则只能复制，原子性荡然无存。
2. **开机扫描自动免疫半成品**：`PackageInstallerService.isStageName()` 显式识别 `vmdl*.tmp`、`smdl*.tmp` 与 `smdl2tmp*` 三类暂存名。第 14 章的 `installPackagesFromDir()` 会过滤掉所有暂存名——即使写入 APK 字节到一半整机掉电，重启后 PMS 绝不会把半残的 `vmdl*.tmp` 当成已安装包。

> **staged 安装的独立隔离**：需要重启后才生效的 staged 安装（如 APEX 更新）不会放在 `/data/app`，而是由 `buildSessionDir()` 放到 `/data/app-staging/session_<id>`，防止开机扫描提前撞见尚未激活的包。

这两处防呆机制在 `frameworks/base/services/core/java/com/android/server/pm/PackageInstallerService.java:984-1020` 中一览无余：

```java
static boolean isStageName(String name) {
    final boolean isFile = name.startsWith("vmdl") && name.endsWith(".tmp");
    final boolean isContainer = name.startsWith("smdl") && name.endsWith(".tmp");
    final boolean isLegacyContainer = name.startsWith("smdl2tmp");
    return isFile || isContainer || isLegacyContainer;
}

private File buildSessionDir(int sessionId, SessionParams params) {
    if (params.isStaged || (params.installFlags & PackageManager.INSTALL_APEX) != 0) {
        final File sessionStagingDir = Environment.getDataStagingDirectory(params.volumeUuid);
        return new File(sessionStagingDir, "session_" + sessionId);
    }
    return buildTmpSessionDir(sessionId, params.volumeUuid); // /data/app/vmdl<sessionId>.tmp
}
```

其中 `Environment.getDataAppDirectory(volumeUuid)` 与 `getDataStagingDirectory(volumeUuid)`（`Environment.java:533-541`）在内部卷（`volumeUuid == null`）下分别落向 `/data/app` 与 `/data/app-staging`，在采纳式存储卷下则落向 `/mnt/expand/<uuid>/app` 与 `/mnt/expand/<uuid>/app-staging`。

会话提交后，`InstallParams.installStage()`（`InstallParams.java:320-331`）将 `INIT_COPY` 消息投递到 `PackageHandler`（`PackageHandler.java:82-95`），并同时埋下两段极具排查价值的异步 Trace：
- **`queueInstall`**：记录消息在 Handler 队列中的排队等待时间。
- **`startCopy`**：消息出队后，经模板方法 `HandlerParams.startCopy()`（`HandlerParams.java:56-63`）调用 `handleStartCopy()` 与 `handleReturnCode()` 的实际处理时间。

进入 `FileInstallArgs.doCopyApk()`（`FileInstallArgs.java:89-137`）后，是否真正执行字节复制取决于输入来源：

- **会话式安装（`mOriginInfo.mStaged == true`）**：`adb install` 默认采用流式传输，设备侧命令直接创建会话并将 APK 写入暂存目录；此时 `doCopyApk()` 直接复用 `mOriginInfo.mFile` 并跳过复制（DEBUG 日志输出 `already staged; skipping copy`）。
- **非暂存来源**（如 `adb install --no-streaming` 先推送到 `/data/local/tmp` 再安装）：先调用 `allocateStageDirLegacy()` 分配 `vmdl<id>.tmp`（`IOException` 时返回 `INSTALL_FAILED_INSUFFICIENT_STORAGE`），再调用 `copyPackage()` 拷贝字节，最后通过 `NativeLibraryHelper.copyNativeBinariesWithOverride()` 按设备 ABI（或 `--abi` 覆盖参数）将 `.so` 抽取到暂存目录的 `lib/` 下。

---

## 15.3 改名激活：两层随机路径与 SELinux 重打标

APK 校验与初步解析通过后，`FileInstallArgs.doRename()`（`FileInstallArgs.java:146-196`）执行真正的“激活”动作：将暂存目录原子改名到最终代码路径 `/data/app/~~随机A/包名-随机B/`。

为什么非要套两层随机字符串？看 `PackageManagerServiceUtils.getNextCodePath()`（`PackageManagerServiceUtils.java:1199-1229`）：

- **第一层 `~~随机A`**：使用加密级 **`SecureRandom`** 生成 16 字节随机数并进行 `URL_SAFE | NO_WRAP` 的 Base64 编码，循环直至目录不冲突。路径不可预测是关键安全边界，防止恶意应用提前猜测或抢占其他应用的代码目录。
- **第二层 `包名-随机B`**：保留包名前缀，既方便开发者在 `adb shell ls /data/app/~~*/` 时肉眼定位，也让系统能通过 `tryParsePackageName()` 从目录名反解包名。

改名完成瞬间，必须紧跟两项不可省略的同步操作（`FileInstallArgs.java:162-194`）：

```java
makeDirRecursive(afterCodeFile.getParentFile(), 0775);
if (onIncremental) {
    mPm.mIncrementalManager.linkCodePath(beforeCodeFile, afterCodeFile);
} else {
    Os.rename(beforeCodeFile.getAbsolutePath(), afterCodeFile.getAbsolutePath());
}
if (!onIncremental && !SELinux.restoreconRecursive(afterCodeFile)) {
    Slog.w(TAG, "Failed to restorecon");
    return false;
}
mCodeFile = afterCodeFile;
parsedPackage.setPath(afterCodeFile.getCanonicalPath());
parsedPackage.setBaseApkPath(FileUtils.rewriteAfterRename(
        beforeCodeFile, afterCodeFile, parsedPackage.getBaseApkPath()));
parsedPackage.setSplitCodePaths(FileUtils.rewriteAfterRename(
        beforeCodeFile, afterCodeFile, parsedPackage.getSplitCodePaths()));
```

1. **递归重打 SELinux 标签（`restoreconRecursive`）**：查看 `system/sepolicy/private/file_contexts:550-556` 的匹配规则即可看清原因：

```text
/data/app(/.*)?                             u:object_r:apk_data_file:s0
/data/app/[^/]+/[^/]+/oat(/.*)?             u:object_r:dalvikcache_data_file:s0
/data/app/vmdl[^/]+\.tmp(/.*)?              u:object_r:apk_tmp_file:s0
/data/app/vmdl[^/]+\.tmp/oat(/.*)?          u:object_r:dalvikcache_data_file:s0
```

暂存路径匹配 `apk_tmp_file`，最终路径匹配 `apk_data_file`（`oat/` 目录匹配 `dalvikcache_data_file`）。Linux `rename` 只改目录项、**不会自动更新文件的扩展属性（xattr）**；若不重打标签，应用与系统服务将因 SELinux 拒绝访问而根本无法加载该 APK。
2. **改写已解析路径**：因为 APK 解析发生在改名之前，`baseApkPath` 和 `splitCodePaths` 里存的还是旧暂存路径，必须用 `FileUtils.rewriteAfterRename()` 统一替换为新前缀。

---

## 15.4 四阶段提交与 `mLock` 锁粒度设计

代码路径激活后，安装进入核心引擎 `InstallPackageHelper.installPackagesLI(List<InstallRequest> requests)`（`InstallPackageHelper.java:911-1007`）。注意它的入参是 `List`——Android 原生支持多包（如多模块或 split 组合）的原子安装。

如果把整个安装过程都塞进 PMS 全局大锁 `mPm.mLock` 里，一次耗时数百毫秒的 APK 解析就会把整个系统的 `PackageManager` 查询（包括 Launcher、AMS、权限校验）全部卡死。因此，PMS 将提交拆成**锁外两阶段 + 锁内两阶段**：

```mermaid
sequenceDiagram
    participant Caller as InstallPackageHelper (持 mInstallLock)
    participant Parser as PackageParser / Scan
    participant Lock as PMS mLock (全局包表锁)
    participant Post as installd / ART / AMS

    rect rgb(240, 248, 255)
        Note over Caller,Parser: 锁外阶段（允许并发查询包表，耗时操作在此完成）
        loop 遍历每个 InstallRequest
            Caller->>Parser: 1. preparePackageLI() 校验请求、解析暂存包
            Caller->>Parser: 2. scanPackageTracedLI() 扫描、查重复包名、预分配 appId
        end
    end

    rect rgb(255, 245, 238)
        Note over Caller,Lock: 锁内临界区（保证包表一致视图与多包原子性）
        Caller->>Lock: synchronized (mPm.mLock)
        Lock->>Lock: 3. reconcilePackages() 校验签名/共享库/权限/版本
        Note right of Lock: 任一包 ReconcileFailure → 整批请求全部失败！
        Lock->>Lock: 4. commitPackagesLocked() 写入内存包表与 packages.xml
        Caller->>Lock: 释放 mPm.mLock
    end

    rect rgb(240, 255, 240)
        Note over Caller,Post: 锁外收尾（避免与 installd/vold 死锁）
        Caller->>Post: executePostCommitSteps(): 建 CE/DE 目录 → dexopt → 发广播
    end
```

各阶段职责与失败语义一目了然：

| 阶段 | 核心方法 | 锁范围 | 关键检查与失败后果 |
| --- | --- | --- | --- |
| **1. prepare** | `preparePackageLI` | `mLock` 外 | 校验安装请求、解析 APK、改名激活；`PrepareFailure` 记录冲突包/权限并中止 |
| **2. scan** | `scanPackageTracedLI` | `mLock` 外 | 扫描属性、拦截多包重复包名（`INSTALL_FAILED_DUPLICATE_PACKAGE`）、校验 `PROPERTY_NO_APP_DATA_STORAGE` 一致性、`optimisticallyRegisterAppId` 预分配 `appId` |
| **3. reconcile** | `ReconcilePackageUtils.reconcilePackages` | **`mLock` 内** | 与当前包表不可变视图调和签名、共享 UID、共享库与版本降级；抛出 `ReconcileFailure` 时**整批所有请求全部置失败** |
| **4. commit** | `commitPackagesLocked` | **`mLock` 内** | 原子更新内存包表与 `packages.xml`，置 `success = true` |

外层的 `mInstallLock` 负责串行化所有安装/卸载/扫描写操作，而内层的 `mLock` 仅在毫秒级的 `reconcile` 与 `commit` 临界区内持有——既保证了多包原子性，又避免了长时间阻塞 `system_server` 的高频包查询。看 `frameworks/base/services/core/java/com/android/server/pm/InstallPackageHelper.java:978-1007` 的锁边界划分：

```java
ReconcileRequest reconcileRequest = new ReconcileRequest(preparedScans, installArgs,
        installResults, prepareResults,
        Collections.unmodifiableMap(mPm.mPackages), versionInfos);
CommitRequest commitRequest = null;
synchronized (mPm.mLock) {
    Map<String, ReconciledPackage> reconciledPackages;
    try {
        reconciledPackages = ReconcilePackageUtils.reconcilePackages(
                reconcileRequest, mSharedLibraries,
                mPm.mSettings.getKeySetManagerService(), mPm.mSettings);
    } catch (ReconcileFailure e) {
        for (InstallRequest request : requests) {
            request.mInstallResult.setError("Reconciliation failed...", e);
        }
        return;
    }
    commitRequest = new CommitRequest(reconciledPackages,
            mPm.mUserManager.getUserIds());
    commitPackagesLocked(commitRequest);
    success = true;
}
executePostCommitSteps(commitRequest);
```

注意 `catch (ReconcileFailure e)` 中的 `for` 循环：哪怕一次多包安装里只有其中一个包签名或版本调和失败，**整批所有请求都会被统一标记失败并回滚**，不会留下半拉子状态。

---

## 15.5 锁外收尾：`installd` 如何按用户解锁状态建数据目录

释放 `mPm.mLock` 后，`executePostCommitSteps()` 触发 `AppDataHelper.prepareAppDataAfterInstallLIF()`（`AppDataHelper.java:85-126`，源码注释特别警告：**严禁持 `mLock` 调用，否则会与底层 Binder 调用发生死锁**）。

这里直接衔接第 13 章的 FBE 加密边界：PMS 遍历所有用户，严格按各用户的运行与密钥解锁状态决定向 `installd` 下发什么标志：

| 用户当前状态 | PMS 下发标志 | `installd` 创建的目录 | 设计原因 |
| --- | --- | --- | --- |
| 密钥已解锁且 CE 存储已准备 | `FLAG_STORAGE_DE \| FLAG_STORAGE_CE` | **CE + DE 两套目录** | 两层密钥均已到位，可完整创建 |
| 用户正在运行但尚未解锁 | `FLAG_STORAGE_DE` | **仅 DE 目录** | CE 密钥未解密，等用户解锁后再补齐 |
| 用户未运行 | 跳过（`continue`） | **暂不创建** | 延迟到该用户启动时按需补齐 |

核心判定分支见 `frameworks/base/services/core/java/com/android/server/pm/AppDataHelper.java:114-126`：

```java
for (UserInfo user : umInternal.getUsers(false /*excludeDying*/)) {
    final int flags;
    if (StorageManager.isUserKeyUnlocked(user.id)
            && smInternal.isCeStoragePrepared(user.id)) {
        flags = StorageManager.FLAG_STORAGE_DE | StorageManager.FLAG_STORAGE_CE;
    } else if (umInternal.isUserRunning(user.id)) {
        flags = StorageManager.FLAG_STORAGE_DE;
    } else {
        continue;
    }
    if (ps.getInstalled(user.id)) {
        prepareAppData(batch, pkg, previousAppId, user.id, flags);
    }
}
```

随后 `InstalldNativeService::createAppDataLocked()`（`frameworks/native/cmds/installd/InstalldNativeService.cpp:685-772`）与 `createAppDataDirs()`（同文件 `637-683`）落地目录（仅允许 `AID_SYSTEM` 调用），并一并固化四项关键底层属性：

```cpp
int32_t uid = multiuser_get_uid(userId, appId);
int32_t cacheGid = multiuser_get_cache_gid(userId, appId);
mode_t targetMode = targetSdkVersion >= MIN_RESTRICTED_HOME_SDK_VERSION ? 0700 : 0751;
long projectIdApp = get_project_id(uid, PROJECT_ID_APP_START);
long projectIdCache = get_project_id(uid, PROJECT_ID_APP_CACHE_START);

if (flags & FLAG_STORAGE_CE) {
    auto path = create_data_user_ce_package_path(uuid_, userId, pkgname);
    createAppDataDirs(path, uid, uid, previousUid, cacheGid, seInfo, targetMode,
                      projectIdApp, projectIdCache);
    // 记录 cache / code_cache 的 inode 到 xattr，以便 CE 锁定时仍可按 inode 清缓存
    write_path_inode(path, "cache", kXattrInodeCache);
    write_path_inode(path, "code_cache", kXattrInodeCodeCache);
}
```

1. **UID 属主**：通过 `multiuser_get_uid(userId, appId)` 合成真实 UID（如 user 0 的 `10123`、user 10 的 `1010123`）；若更新导致 `appId` 变更（`previousUid > 0 && previousUid != uid`），还会递归 `chown_app_dir()` 与 `chown_app_profile_dir()`。
2. **精细权限位**：
   - 应用 home 目录：`targetSdkVersion >= 24` 时为 **`0700`**（仅属主可访问），老应用兼容为 `0751`。
   - `cache` 与 `code_cache` 目录：统一设为 **`02771`**——其中 `02000` 是 **`setgid` 位**，确保目录内新建的文件自动继承 `cacheGid`，这样系统空间清理服务与应用自身都能合法删除缓存，而其他应用仅有执行位（无法列目录）。
3. **SELinux 标签与锁态 inode 锚点**：调用 `restorecon_app_data_lazy()` 按 `seInfo` 与 UID 递归打标；对 CE 侧还会调用 `write_path_inode()` 将 `cache`/`code_cache` 的 inode 号写入扩展属性（`kXattrInodeCache`），并将顶层 CE 目录 inode 返回给 PMS——**这样即使 CE 存储处于锁定态（文件名已加密不可读），系统仍可按 inode 定位并清理缓存**。
4. **磁盘配额项目 ID**：调用 `set_quota_project_id()`（`InstalldNativeService.cpp:482-502`）为 home 和 cache 分别打上 `projectIdApp` 与 `projectIdCache`。Linux 内核直接按 project ID 统计块占用，“设置 → 存储 → 应用占用”里的毫秒级统计数字正来源于此，完全无需遍历海量小文件。

---

## 15.6 实战排查与避坑指南

### 场景 1：`adb install` 报错 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 或 `INSTALL_FAILED_VERSION_DOWNGRADE`

```bash
# 1. 检查设备上已装版本的路径、版本号与签名摘要
adb shell dumpsys package com.example.app | grep -E "codePath=|versionCode=|signatures=|pkgFlags="

# 2. 对比待装 APK 的签名证书（$ANDROID_HOST_OUT 为主机工具目录）
"$ANDROID_HOST_OUT/apksigner" verify --print-certs app.apk
```

- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`**：发生在 `reconcile` 阶段，绝大多数情况是待装 APK 的签名与已装版本不一致（或升级试图修改 `PROPERTY_NO_APP_DATA_STORAGE`）。若为调试构建，可先 `adb uninstall` 旧版再装；若是预置系统应用，必须使用与系统镜像相同的签名密钥（如 `CarService` 的 `platform` 密钥）。
- **`INSTALL_FAILED_VERSION_DOWNGRADE`**：目标 `versionCode` 低于已装版本。仅 `debuggable` 应用在调试构建上可用 `adb install -d` 强制降级，正式签名包不允许降级安装。

### 场景 2：安装耗时异常慢，怎么区分是“传得慢”还是“装得慢”？

用 Perfetto / systrace 抓取 `pm` 标签（`TRACE_TAG_PACKAGE_MANAGER`），直接对照 `InstallParams` 与 `PackageHandler` 的四段边界：
- **`adb` 阶段长**：对比默认流式安装与 `adb install --no-streaming` 的耗时，排除 USB/网络传输瓶颈。
- **`queueInstall` 长**：说明 PMS 的 `PackageHandler` 队列正被前序安装或卸载任务堵住。
- **`startCopy` / `copyApk` 长**：检查 APK 体积与 `.so` 抽取耗时（是否未开启 `extractNativeLibs="false"`）。
- **`executePostCommitSteps` 长**：通常卡在 `dexopt`（ART 编译），可在 logcat 中过滤 `dex2oat` 确认。

### 场景 3：手动把 APK 推进 `/data/app/` 目录并重启，为什么系统不认？

千万不要尝试直接 `adb push` 到 `/data/app/` 来“免安装”。如第 16 章将详细剖析的，开机扫描 `/data/app` 强制携带 `SCAN_REQUIRE_KNOWN` 标志：任何在 `packages.xml` 中查无记录、或路径与记录不匹配的目录，都会被 PMS 直接忽略并抛出 `INSTALL_FAILED_INVALID_INSTALL_LOCATION`。

---

## 15.7 本章核心要点

- **四次状态跃迁**：普通安装依次经历暂存代码（`vmdl<id>.tmp`）→ 原子改名（`~~随机A/包名-随机B`）→ 四阶段提交 → `installd` 建数据目录。
- **断电安全的基石**：暂存目录与最终路径同在 `/data/app` 文件系统，保证 `Os.rename` 原子生效；且 `vmdl*.tmp` 被开机扫描显式过滤，半成品永不会被误认。
- **激活后双同步**：改名后必须 `SELinux.restoreconRecursive()` 将标签从 `apk_tmp_file` 切为 `apk_data_file`，并同步改写已解析的 `baseApkPath`/`splitCodePaths`。
- **锁粒度与多包原子性**：`prepare`/`scan` 在 `mLock` 外执行减少阻塞，`reconcile`/`commit` 在 `mLock` 内完成一致视图校验；`reconcile` 失败会让整批多包安装全部回滚。
- **`installd` 建目录四属性**：按用户解锁状态决定建 CE+DE 还是仅 DE，同时固化 UID 属主、`0700`/`02771` 权限、SELinux 标签、锁态 inode xattr 与磁盘配额项目 ID。

如果走完本章流程安装的不是普通第三方应用，而是 `CarService` 这类预置系统应用的**更新版**，只读分区里的原版怎么办？当设备随后又收到一次 OTA 升级，只读分区也换成了新版，两个版本狭路相逢究竟谁生效？第 16 章揭晓完整的冲突仲裁机制。

---

[← 上一章：第 14 章 预置应用包扫描](14-预置应用包扫描.md) | [返回总目录](../README.md) | [下一章：第 16 章 系统应用更新与 OTA 冲突 →](16-系统应用更新与OTA冲突.md)
