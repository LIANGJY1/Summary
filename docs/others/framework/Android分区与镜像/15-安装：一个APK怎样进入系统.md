# 第 15 章 安装：一个 APK 怎样进入系统

> **本章回答**：adb install 之后，APK 字节怎样变成 /data/app 里的最终代码路径？PMS 怎样登记它？应用数据目录谁来建？
>
> **需要的基础**：读过第 14 章（扫描与登记、包记录文件）、第 13 章（CE/DE）。不需要读过 PackageInstaller 或 installd 源码。
>
> **怎么读**：15.1–15.7 是主线，不碰源码，建议按顺序读完；15.10 起是“深入”，首读可以跳过。

第 14 章的预置应用不需要安装——APK 已在分区里，扫描登记即可。用户安装则相反：**代码文件还不存在，要先写入，再登记**。应用开发者最常用的入口是 `adb install`；系统侧用 PackageInstaller 的**安装会话**管理写入中的文件、安装参数和提交结果，一套 split APK 可以在同一个会话里写入后一起提交。

本章跟踪普通内部卷安装（非增量、非 staged），从暂存目录走到最终代码路径。

沿用全书路径变量：

```bash
P=/home/liang/Project/AAOS13/out/target/product/emulator_car_x86_64   # 构建产物
H=/home/liang/Project/AAOS13/out/host/linux-x86/bin                    # 构建出的主机工具
```

源码引用相对 `/home/liang/Project/AAOS13`。

## 15.1 四次状态变化

普通安装可以按四次状态变化阅读：

1. **暂存代码**：会话接收 APK 字节，写进暂存目录。
2. **形成最终代码路径**：校验解析后，把暂存目录改名到 `/data/app/~~随机A/包名-随机B/`，应用新路径的 SELinux 标签。
3. **登记已安装包**：PMS 扫描、调和、提交包记录——与第 14 章的登记是同一套机制。
4. **准备应用数据**：提交后通知 installd 按用户状态建 CE/DE 数据目录。

与第 14 章对照：预置扫描从已有代码路径开始，这里额外跟踪新代码的写入和激活。

## 15.2 会话与暂存目录

普通会话的暂存目录是 `/data/app/vmdl<会话ID>.tmp`。两个设计要点：

- **暂存与最终路径在同一文件系统**（都在 /data/app）。这样最后一步可以用 rename——第 2 章讲过，rename 是原子操作，要么整个目录出现在新名字下，要么完全不动。跨文件系统就只能复制，没有原子性。
- **暂存名可识别**：`vmdl*.tmp` 这类名字被开机扫描显式过滤（第 14 章），未完成安装的目录不会被当成已安装包。

staged 安装（重启后才生效的安装，APEX 更新常用）另放 `/data/app-staging/session_<id>`——不能混在 /data/app 里被开机扫描提前看到。

暂存名识别与目录构造在 15.10 节深入。

## 15.3 复制 APK

提交后，PMS 把安装请求投递到自己的 Handler 队列排队执行。复制分支由输入是否已暂存决定：

- **会话式安装**：字节已经在暂存目录里，跳过复制，直接复用。
- **非暂存来源**（如从 /data/local/tmp 路径安装）：先分配暂存目录、复制字节过去。

复制之后还有一步：**抽取 native 库**——按设备 ABI 把 APK 里的 `.so` 抽到代码目录的 `lib/` 下。`adb install --abi` 可以覆盖 ABI 选择。

`adb install` 默认流式传输 APK 字节；`--no-streaming` 时先推送到 `/data/local/tmp` 再让设备读取。排查安装慢时，传输与设备侧处理要分开看。

排队、复制与 Trace 分段在 15.11、15.12 节深入。

## 15.4 改名到最终代码路径

校验解析通过后，暂存目录改名到最终路径 `/data/app/~~随机A/包名-随机B/`。两层随机各有目的：

- **第一层 `~~随机A`**：SecureRandom 生成，路径不可预测是安全属性，防止其他应用猜测或抢占；每个包独占一个。
- **第二层 `包名-随机B`**：带包名便于肉眼识别（`ls /data/app/~~*/` 时能识别是哪个包），也便于从目录名反解包名。

改名后必须 **restorecon**：暂存路径匹配 SELinux 标签 `apk_tmp_file`，最终路径匹配 `apk_data_file`，标签不重打，系统服务就读不了这份 APK。解析发生在改名之前，所以 base 与 split APK 的路径也要同步改写。

改名实现、标签规则与随机路径生成在 15.13 节深入。

## 15.5 四阶段提交

登记分四阶段，支持多包原子安装：

| 阶段 | 做什么 | 失败后果 |
| --- | --- | --- |
| prepare | 校验安装请求、解析暂存包 | 该请求失败 |
| scan | 扫描包、分配 appId | 该请求失败 |
| reconcile | 与当前包状态调和：签名、共享库、权限、版本 | **所有**请求失败 |
| commit | 提交内存包表与磁盘包记录文件 | 安装失败 |

reconcile 就是第 14 章登记时的调和机制：更新系统应用要签名一致，共享 UID 要匹配，版本降级要处理。多包安装（split APK）一个失败全部失败——原子性。

提交后在锁外执行收尾：建数据目录、dexopt、发安装广播。

四阶段实现与锁策略在 15.14 节深入。

## 15.6 数据目录：installd 按用户状态建

代码提交后，PMS 通知 **installd**（负责底层文件操作的系统守护进程）准备数据目录。建哪些，由用户状态决定：

- 用户密钥已解锁且 CE 存储已准备：CE、DE 两套都建。
- 用户在运行但未解锁：只建 DE——CE 目录建了也读不了，等解锁后再补。
- 用户没运行：什么都不建。

installd 建目录时设置：属主为应用 UID（userId 与 appId 合成）、home 权限 0700（目标 SDK ≥ 24）、cache/code_cache 权限 02771（setgid 让系统清理进程能删缓存）、SELinux 标签、配额项目 ID——“设置 → 存储 → 应用占用”的数字就来自内核按项目 ID 的统计，不必遍历目录。

第 17 章从应用进程视角看这些目录怎样变成可见的存储。

installd 侧实现与目录结构在 15.15 节深入。

## 15.7 对应用开发者意味着什么

- `pm path <包名>` 给出已生效的 APK 路径；用户安装的包在 `/data/app/~~随机/包名-随机/`。
- 安装失败错误码有明确含义：`INSTALL_FAILED_INSUFFICIENT_STORAGE`（暂存分配失败，通常空间不足）、`INSTALL_FAILED_DUPLICATE_PACKAGE`（多包请求重复）、`INSTALL_FAILED_UPDATE_INCOMPATIBLE`（签名或关键属性不兼容）。
- 安装 Trace 分段：`queueInstall`（排队）与 `startCopy`（实际处理）分开，先排除排队延迟再定位复制。
- 手动向 /data/app 放置 APK 目录不会被识别——第 14 章的包记录校验（SCAN_REQUIRE_KNOWN）要求路径已知。

## 15.8 本章小结

- 四次状态变化：暂存代码、改名到最终路径、登记包记录、准备数据目录。
- 暂存与最终路径同文件系统，rename 原子激活；vmdl*.tmp 被开机扫描过滤。
- 会话式安装跳过复制；native 库按 ABI 抽取到 lib/。
- 两层随机路径：第一层不可预测（安全），第二层带包名（可识别）；改名后 restorecon。
- 四阶段 prepare/scan/reconcile/commit；reconcile 失败全部失败。
- installd 按用户解锁状态建 CE/DE；0700 home、02771 cache、配额项目 ID。

## 15.9 读完应能回答

- 安装与预置扫描的根本差别是什么？（15.1 节）
- 暂存目录为什么和最终路径在同一文件系统？（15.2 节）
- 两层随机目录各为什么存在？（15.4 节）
- 四阶段里哪一步失败会让多包安装全部失败？（15.5 节）
- 用户未解锁时 installd 建哪些目录？为什么？（15.6 节）

## 15.10 深入：会话与暂存目录

> 进入源码，首读可跳过。主线 15.2 节讲暂存设计；本节看暂存名识别、会话目录构造与 app/app-staging 定义。

```java
    static boolean isStageName(String name) {
        final boolean isFile = name.startsWith("vmdl") && name.endsWith(".tmp");
        final boolean isContainer = name.startsWith("smdl") && name.endsWith(".tmp");
        final boolean isLegacyContainer = name.startsWith("smdl2tmp");
        return isFile || isContainer || isLegacyContainer;
    }

    static int tryParseSessionId(@NonNull String tmpSessionDir)
            throws IllegalArgumentException {
        if (!tmpSessionDir.startsWith("vmdl") || !tmpSessionDir.endsWith(".tmp")) {
            throw new IllegalArgumentException("Not a temporary session directory");
        }
        String sessionId = tmpSessionDir.substring("vmdl".length(),
                tmpSessionDir.length() - ".tmp".length());
        return Integer.parseInt(sessionId);
    }
```

`frameworks/base/services/core/java/com/android/server/pm/PackageInstallerService.java`:984-999。

走读。`isStageName` 认三种名字：

1. `vmdl` 开头、`.tmp` 结尾，用于文件形式的暂存目录。
2. `smdl` 开头、`.tmp` 结尾，用于容器形式的暂存名。
3. `smdl2tmp` 开头，用于遗留容器形式。

`tryParseSessionId` 从 `vmdl<id>.tmp` 里反解出会话 ID：掐掉前缀 `vmdl` 与后缀 `.tmp`，剩下的 `Integer.parseInt`。不是这个形式就抛 `IllegalArgumentException`。

第 14 章里 `installPackagesFromDir` 用 `isStageName` 过滤，就是为了不让这些未完成安装的目录被当成已安装包。

```java
    private File getTmpSessionDir(String volumeUuid) {
        return Environment.getDataAppDirectory(volumeUuid);
    }

    private File buildTmpSessionDir(int sessionId, String volumeUuid) {
        final File sessionStagingDir = getTmpSessionDir(volumeUuid);
        return new File(sessionStagingDir, "vmdl" + sessionId + ".tmp");
    }

    private File buildSessionDir(int sessionId, SessionParams params) {
        if (params.isStaged || (params.installFlags & PackageManager.INSTALL_APEX) != 0) {
            final File sessionStagingDir = Environment.getDataStagingDirectory(params.volumeUuid);
            return new File(sessionStagingDir, "session_" + sessionId);
        }
        final File result = buildTmpSessionDir(sessionId, params.volumeUuid);
        if (DEBUG && !Objects.equals(tryParseSessionId(result.getName()), sessionId)) {
            throw new RuntimeException(
                    "session folder format is off: " + result.getName() + " (" + sessionId + ")");
        }
        return result;
```

`frameworks/base/services/core/java/com/android/server/pm/PackageInstallerService.java`:1001-1020。

走读。

1. `getTmpSessionDir(volumeUuid)` 返回 `Environment.getDataAppDirectory(volumeUuid)`，内部卷上是 `/data/app`。普通安装暂存目录与最终代码路径在同一文件系统，满足 `Os.rename` 的要求。
2. `buildTmpSessionDir` 拼出 `/data/app/vmdl<sessionId>.tmp`。
3. `buildSessionDir` 分两种：
    1.  staged 安装（`params.isStaged`）或 APEX 安装（`INSTALL_APEX`）：用 `Environment.getDataStagingDirectory(volumeUuid)`，即 `/data/app-staging/session_<id>`。
    2. 普通安装：用 `buildTmpSessionDir`。DEBUG 模式下校验目录名能反解出同一个 sessionId，否则抛 `RuntimeException`。

staged 安装单独放 `/data/app-staging` 的原因：它要等重启后才生效，不能混在 `/data/app` 里被开机扫描看到。

```java
    /** {@hide} */
    public static File getDataAppDirectory(String volumeUuid) {
        return new File(getDataDirectory(volumeUuid), "app");
    }

    /** {@hide} */
    public static File getDataStagingDirectory(String volumeUuid) {
        return new File(getDataDirectory(volumeUuid), "app-staging");
    }
```

`frameworks/base/core/java/android/os/Environment.java`:533-541。

走读。两个目录的定义：`getDataAppDirectory` 是 `getDataDirectory(volumeUuid)/app`，`getDataStagingDirectory` 是 `getDataDirectory(volumeUuid)/app-staging`。`volumeUuid` 为 null 时 `getDataDirectory` 返回 `/data`，否则返回 `/mnt/expand/<uuid>`（采纳式存储，即作为内部存储扩展使用的卷，见第 17 章）。

## 15.11 深入：installStage 到 startCopy

> 进入源码，首读可跳过。主线 15.3 节讲排队；本节看 adb 传输路径、installStage 投递、INIT_COPY 处理与模板方法框架。

普通会话提交后，PMS 将安装请求投递到自己的 Handler 队列。`queueInstall` 计入排队时间，`startCopy` 记录请求出队后的该段处理时间。

`adb install` 的传输路径与 PMS 内部的暂存状态可以分别判断：

1. 普通流式安装由 adb 向设备的包管理命令传输 APK 字节。指定 `--no-streaming` 时，adb 先把 APK 推送到 `/data/local/tmp`，再让设备从该路径读取。
2. 设备侧普通 `install` 命令会创建会话、写入 APK 并提交。进入后文的 `FileInstallArgs.doCopyApk()` 时，已放入会话暂存目录的 APK 可以直接复用。

见 `packages/modules/adb/client/adb_install.cpp` 第 207–244、253–291、423–440 行和 `frameworks/base/services/core/java/com/android/server/pm/PackageManagerShellCommand.java` 第 1446–1465 行。

```java
    public void installStage() {
        final Message msg = mPm.mHandler.obtainMessage(INIT_COPY);
        setTraceMethod("installStage").setTraceCookie(System.identityHashCode(this));
        msg.obj = this;

        Trace.asyncTraceBegin(TRACE_TAG_PACKAGE_MANAGER, "installStage",
                System.identityHashCode(msg.obj));
        Trace.asyncTraceBegin(TRACE_TAG_PACKAGE_MANAGER, "queueInstall",
                System.identityHashCode(msg.obj));

        mPm.mHandler.sendMessage(msg);
    }
```

`frameworks/base/services/core/java/com/android/server/pm/InstallParams.java`:320-331。

走读。`installStage()`：

1. `mPm.mHandler.obtainMessage(INIT_COPY)` 取一个消息。
2. 设 Trace 方法名与 cookie（用 `System.identityHashCode(this)` 做异步 Trace 的关联键）。
3. `msg.obj = this`：把自己作为载荷。
4. 开两段异步 Trace：`installStage` 与 `queueInstall`。
5. `sendMessage(msg)` 投递。

`installStage()` 在这里完成任务排队。会话写入、队列等待和必要时补做的文件复制各有自己的执行时点。

```java
    void doHandleMessage(Message msg) {
        switch (msg.what) {
            case INIT_COPY: {
                HandlerParams params = (HandlerParams) msg.obj;
                if (params != null) {
                    if (DEBUG_INSTALL) Slog.i(TAG, "init_copy: " + params);
                    Trace.asyncTraceEnd(TRACE_TAG_PACKAGE_MANAGER, "queueInstall",
                            System.identityHashCode(params));
                    Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "startCopy");
                    params.startCopy();
                    Trace.traceEnd(TRACE_TAG_PACKAGE_MANAGER);
                }
                break;
            }
```

`frameworks/base/services/core/java/com/android/server/pm/PackageHandler.java`:82-95。

走读。`doHandleMessage` 的 `INIT_COPY` 分支：

1. 取出 `HandlerParams`。
2. `DEBUG_INSTALL` 打开时记「init_copy: ...」。
3. `asyncTraceEnd("queueInstall")`：排队结束。
4. `traceBegin("startCopy")` → `params.startCopy()` → `traceEnd`。

查看安装 Trace 时，可以先用 `queueInstall` 排除排队延迟，再在 `startCopy` 范围内定位实际执行的复制或其他处理。

```java
    final void startCopy() {
        if (DEBUG_INSTALL) Slog.i(TAG, "startCopy " + mUser + ": " + this);
        handleStartCopy();
        handleReturnCode();
    }

    abstract void handleStartCopy();
    abstract void handleReturnCode();
```

`frameworks/base/services/core/java/com/android/server/pm/HandlerParams.java`:56-63。

走读。`startCopy` 是 `final` 方法，只做两件事：`handleStartCopy()` 与 `handleReturnCode()`，两者都是抽象方法由子类实现。这是模板方法模式：排队与 Trace 的流程固定，具体复制与结果处理交给 `InstallParams` / `MultiPackageInstallParams` / `VerificationParams` 等子类。

## 15.12 深入：复制 APK

> 进入源码，首读可跳过。主线 15.3 节讲复制分支；本节看 doCopyApk 的已暂存跳过、遗留暂存分配与 native 库抽取。

复制分支由输入是否已暂存决定。已经写入安装会话的 APK 可以沿用原暂存目录。

```java
    int copyApk() {
        Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "copyApk");
        try {
            return doCopyApk();
        } finally {
            Trace.traceEnd(TRACE_TAG_PACKAGE_MANAGER);
        }
    }

    private int doCopyApk() {
        if (mOriginInfo.mStaged) {
            if (DEBUG_INSTALL) Slog.d(TAG, mOriginInfo.mFile + " already staged; skipping copy");
            mCodeFile = mOriginInfo.mFile;
            return PackageManager.INSTALL_SUCCEEDED;
        }

        try {
            final boolean isEphemeral = (mInstallFlags & PackageManager.INSTALL_INSTANT_APP) != 0;
            final File tempDir =
                    mPm.mInstallerService.allocateStageDirLegacy(mVolumeUuid, isEphemeral);
            mCodeFile = tempDir;
        } catch (IOException e) {
            Slog.w(TAG, "Failed to create copy file: " + e);
            return PackageManager.INSTALL_FAILED_INSUFFICIENT_STORAGE;
        }

        int ret = PackageManagerServiceUtils.copyPackage(
                mOriginInfo.mFile.getAbsolutePath(), mCodeFile);
        if (ret != PackageManager.INSTALL_SUCCEEDED) {
            Slog.e(TAG, "Failed to copy package");
            return ret;
        }

        final boolean isIncremental = isIncrementalPath(mCodeFile.getAbsolutePath());
        final File libraryRoot = new File(mCodeFile, LIB_DIR_NAME);
        NativeLibraryHelper.Handle handle = null;
        try {
            handle = NativeLibraryHelper.Handle.create(mCodeFile);
            ret = NativeLibraryHelper.copyNativeBinariesWithOverride(handle, libraryRoot,
                    mAbiOverride, isIncremental);
        } catch (IOException e) {
            Slog.e(TAG, "Copying native libraries failed", e);
            ret = PackageManager.INSTALL_FAILED_INTERNAL_ERROR;
        } finally {
            IoUtils.closeQuietly(handle);
        }

        return ret;
    }
```

`frameworks/base/services/core/java/com/android/server/pm/FileInstallArgs.java`:89-137。

走读。`copyApk` 包一层 Trace 后调 `doCopyApk`：

1. **已 staged 则跳过复制**：`mOriginInfo.mStaged` 为真时直接 `mCodeFile = mOriginInfo.mFile`，返回 `INSTALL_SUCCEEDED`，DEBUG 日志「already staged; skipping copy」。会话式安装（`PackageInstaller`）的字节已在暂存目录中，不需要再次复制。
2. 否则 `allocateStageDirLegacy(mVolumeUuid, isEphemeral)` 分配一个遗留暂存目录（`vmdl<id>.tmp` 形式），赋给 `mCodeFile`。`IOException` 时返回 `INSTALL_FAILED_INSUFFICIENT_STORAGE`——分配失败通常意味着空间不足。
3. `PackageManagerServiceUtils.copyPackage(源路径, mCodeFile)` 真正复制字节。失败记 ERROR「Failed to copy package」并返回错误码。
4. 复制 native 库：
    1. `libraryRoot = new File(mCodeFile, LIB_DIR_NAME)`，即代码目录下的 `lib`。
    2. `NativeLibraryHelper.Handle.create(mCodeFile)` 打开 APK。
    3. `copyNativeBinariesWithOverride(handle, libraryRoot, mAbiOverride, isIncremental)` 按 ABI 抽取 `.so`。`mAbiOverride` 来自 `--abi` 参数或 `installFlags`。
    4. `IOException` 时返回 `INSTALL_FAILED_INTERNAL_ERROR`，`finally` 里 `IoUtils.closeQuietly(handle)`。

`isIncremental` 由 `isIncrementalPath(mCodeFile.getAbsolutePath())` 判定，影响 native 库的抽取方式（增量安装下文件可能尚未下载完）。

普通预置扫描直接使用构建产物，其中原生库的放置由应用打包方式和构建配置决定。第 5 章说明预置 APK 怎样进入镜像。

## 15.13 深入：改名到最终代码路径

> 进入源码，首读可跳过。主线 15.4 节讲改名与随机路径；本节看 doRename、SELinux 标签规则、目标目录解析与 getNextCodePath。

非增量安装把暂存目录改为最终代码路径，并根据新路径更新 SELinux 文件标签和已解析的 APK 路径。

```java
    @Override
    boolean doRename(int status, ParsedPackage parsedPackage) {
        if (status != PackageManager.INSTALL_SUCCEEDED) {
            cleanUp();
            return false;
        }

        final File targetDir = resolveTargetDir();
        final File beforeCodeFile = mCodeFile;
        final File afterCodeFile = PackageManagerServiceUtils.getNextCodePath(targetDir,
                parsedPackage.getPackageName());

        if (DEBUG_INSTALL) Slog.d(TAG, "Renaming " + beforeCodeFile + " to " + afterCodeFile);
        final boolean onIncremental = mPm.mIncrementalManager != null
                && isIncrementalPath(beforeCodeFile.getAbsolutePath());
        try {
            makeDirRecursive(afterCodeFile.getParentFile(), 0775);
            if (onIncremental) {
                // Just link files here. The stage dir will be removed when the installation
                // session is completed.
                mPm.mIncrementalManager.linkCodePath(beforeCodeFile, afterCodeFile);
            } else {
                Os.rename(beforeCodeFile.getAbsolutePath(), afterCodeFile.getAbsolutePath());
            }
        } catch (IOException | ErrnoException e) {
            Slog.w(TAG, "Failed to rename", e);
            return false;
        }

        if (!onIncremental && !SELinux.restoreconRecursive(afterCodeFile)) {
            Slog.w(TAG, "Failed to restorecon");
            return false;
        }

        // Reflect the rename internally
        mCodeFile = afterCodeFile;

        // Reflect the rename in scanned details
        try {
            parsedPackage.setPath(afterCodeFile.getCanonicalPath());
        } catch (IOException e) {
            Slog.e(TAG, "Failed to get path: " + afterCodeFile, e);
            return false;
        }
        parsedPackage.setBaseApkPath(FileUtils.rewriteAfterRename(beforeCodeFile,
                afterCodeFile, parsedPackage.getBaseApkPath()));
        parsedPackage.setSplitCodePaths(FileUtils.rewriteAfterRename(beforeCodeFile,
                afterCodeFile, parsedPackage.getSplitCodePaths()));

        return true;
    }
```

`frameworks/base/services/core/java/com/android/server/pm/FileInstallArgs.java`:146-196。

走读。`doRename`：

1. 前置状态不是 `INSTALL_SUCCEEDED` 就 `cleanUp()` 并返回 false——失败时不留垃圾。
2. `resolveTargetDir()` 取目标父目录，`getNextCodePath(targetDir, 包名)` 算出最终路径 `afterCodeFile`。
3. `makeDirRecursive(afterCodeFile.getParentFile(), 0775)` 建 `~~随机A` 这一层，权限 0775。
4. 改名：
    1. 增量安装时 `mIncrementalManager.linkCodePath(before, after)`，注释说明只做链接，暂存目录会在会话完成时移除。
    2. 否则 `Os.rename(before, after)`。这是**原子操作**，要么整个目录出现在新名字下，要么完全不动。
5. `IOException | ErrnoException` 记 WARN「Failed to rename」返回 false。
6. 非增量安装时调用 `SELinux.restoreconRecursive(afterCodeFile)`，按最终路径重新应用标签，失败记录「Failed to restorecon」并让本次改名阶段失败。内部卷普通暂存目录匹配 `apk_tmp_file`，最终 APK 路径匹配 `apk_data_file`。
7. 内部状态同步：`mCodeFile = afterCodeFile`。
8. 解析结果同步：`setPath(afterCodeFile.getCanonicalPath())`，再用 `FileUtils.rewriteAfterRename` 把 `baseApkPath` 与 `splitCodePaths` 里的旧前缀换成新前缀。

改名后要同步 base 和 split APK 路径，因为解析发生在改名之前。下面是内部卷普通暂存与最终路径所匹配的标签规则。两处 `oat` 例外规则将优化产物标为 `dalvikcache_data_file`。

```text
/data/app(/.*)?                       u:object_r:apk_data_file:s0
# Traditional /data/app/[packageName]-[randomString]/base.apk location
/data/app/[^/]+/oat(/.*)?                u:object_r:dalvikcache_data_file:s0
# /data/app/[randomStringA]/[packageName]-[randomStringB]/base.apk layout
/data/app/[^/]+/[^/]+/oat(/.*)?                u:object_r:dalvikcache_data_file:s0
/data/app/vmdl[^/]+\.tmp(/.*)?           u:object_r:apk_tmp_file:s0
/data/app/vmdl[^/]+\.tmp/oat(/.*)?           u:object_r:dalvikcache_data_file:s0
```

`system/sepolicy/private/file_contexts`:550-556。

```java
    private File resolveTargetDir() {
        boolean isStagedInstall = (mInstallFlags & INSTALL_STAGED) != 0;
        if (isStagedInstall) {
            return Environment.getDataAppDirectory(null);
        } else {
            return mCodeFile.getParentFile();
        }
    }
```

`frameworks/base/services/core/java/com/android/server/pm/FileInstallArgs.java`:200-207。

走读。staged 安装（`INSTALL_STAGED`）用 `Environment.getDataAppDirectory(null)`，即内部卷的 `/data/app`。普通安装用 `mCodeFile.getParentFile()`，即暂存目录所在卷的 app 目录。

```java
    /**
     * Given {@code targetDir}, returns {@code targetDir/~~[randomStrA]/[packageName]-[randomStrB].}
     * Makes sure that {@code targetDir/~~[randomStrA]} directory doesn't exist.
     * Notice that this method doesn't actually create any directory.
     *
     * @param targetDir Directory that is two-levels up from the result directory.
     * @param packageName Name of the package whose code files are to be installed under the result
     *                    directory.
     * @return File object for the directory that should hold the code files of {@code packageName}.
     */
    public static File getNextCodePath(File targetDir, String packageName) {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[16];
        File firstLevelDir;
        do {
            random.nextBytes(bytes);
            String firstLevelDirName = RANDOM_DIR_PREFIX
                    + Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_WRAP);
            firstLevelDir = new File(targetDir, firstLevelDirName);
        } while (firstLevelDir.exists());

        random.nextBytes(bytes);
        String dirName = packageName + RANDOM_CODEPATH_PREFIX + Base64.encodeToString(bytes,
                Base64.URL_SAFE | Base64.NO_WRAP);
        final File result = new File(firstLevelDir, dirName);
        if (DEBUG && !Objects.equals(tryParsePackageName(result.getName()), packageName)) {
            throw new RuntimeException(
                    "codepath is off: " + result.getName() + " (" + packageName + ")");
        }
        return result;
    }
```

`frameworks/base/services/core/java/com/android/server/pm/PackageManagerServiceUtils.java`:1199-1229。

走读。方法返回形如 `targetDir/~~[randomStrA]/[packageName]-[randomStrB]` 的路径，并检查 `~~[randomStrA]` 目前可用。目录由后续的改名阶段创建。

实现：

1. `SecureRandom` + 16 字节随机数。
2. `do-while` 循环：第一层目录名 = `RANDOM_DIR_PREFIX`（`~~`）+ `Base64.encodeToString(bytes, URL_SAFE | NO_WRAP)`，直到该目录不存在为止。
3. 再取 16 字节随机数，第二层目录名 = `包名 + RANDOM_CODEPATH_PREFIX + Base64(...)`。
4. DEBUG 模式下用 `tryParsePackageName` 校验能从目录名反解出包名，否则抛 `RuntimeException`。

两层随机的目的：

1. 第一层随机保证每个包各得一个唯一的 `~~` 目录（`do-while(firstLevelDir.exists())` 循环直到不冲突），路径不可预测是安全属性。
2. 第二层带包名，便于 `adb shell ls /data/app/~~*/` 时肉眼识别，也便于 `tryParsePackageName` 反解。
3. `URL_SAFE` 保证 Base64 里不出现 `/` 与 `+`，可以安全做目录名。

用 `SecureRandom` 而非 `Random`：路径不可预测是安全属性，防止其他应用猜测或抢占路径。

## 15.14 深入：四阶段提交

> 进入源码，首读可跳过。主线 15.5 节讲四阶段；本节看 installPackagesLI 的 prepare/scan 循环与 reconcile/commit 锁内执行。

安装入口先准备和扫描请求，再把候选包与当前系统状态调和，校验通过后统一提交。

```java
    private void installPackagesLI(List<InstallRequest> requests) {
        final Map<String, ScanResult> preparedScans = new ArrayMap<>(requests.size());
        final Map<String, InstallArgs> installArgs = new ArrayMap<>(requests.size());
        final Map<String, PackageInstalledInfo> installResults = new ArrayMap<>(requests.size());
        final Map<String, PrepareResult> prepareResults = new ArrayMap<>(requests.size());
        final Map<String, Settings.VersionInfo> versionInfos = new ArrayMap<>(requests.size());
        final Map<String, Boolean> createdAppId = new ArrayMap<>(requests.size());
        boolean success = false;
        try {
            Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "installPackagesLI");
            for (InstallRequest request : requests) {
                // TODO(b/109941548): remove this once we've pulled everything from it and into
                //                    scan, reconcile or commit.
                final PrepareResult prepareResult;
                try {
                    Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "preparePackage");
                    prepareResult =
                            preparePackageLI(request.mArgs, request.mInstallResult);
                } catch (PrepareFailure prepareFailure) {
                    request.mInstallResult.setError(prepareFailure.error,
                            prepareFailure.getMessage());
                    request.mInstallResult.mOrigPackage = prepareFailure.mConflictingPackage;
                    request.mInstallResult.mOrigPermission = prepareFailure.mConflictingPermission;
                    return;
                } finally {
                    Trace.traceEnd(TRACE_TAG_PACKAGE_MANAGER);
                }
                request.mInstallResult.setReturnCode(PackageManager.INSTALL_SUCCEEDED);
                request.mInstallResult.mInstallerPackageName =
                        request.mArgs.mInstallSource.installerPackageName;

                final String packageName = prepareResult.mPackageToScan.getPackageName();
                prepareResults.put(packageName, prepareResult);
                installResults.put(packageName, request.mInstallResult);
                installArgs.put(packageName, request.mArgs);
                try {
                    final ScanResult result = scanPackageTracedLI(
                            prepareResult.mPackageToScan, prepareResult.mParseFlags,
                            prepareResult.mScanFlags, System.currentTimeMillis(),
                            request.mArgs.mUser, request.mArgs.mAbiOverride);
                    if (null != preparedScans.put(result.mPkgSetting.getPkg().getPackageName(),
                            result)) {
                        request.mInstallResult.setError(
                                PackageManager.INSTALL_FAILED_DUPLICATE_PACKAGE,
                                "Duplicate package "
                                        + result.mPkgSetting.getPkg().getPackageName()
                                        + " in multi-package install request.");
                        return;
                    }
                    if (!checkNoAppStorageIsConsistent(
                            result.mRequest.mOldPkg, result.mPkgSetting.getPkg())) {
                        // TODO: INSTALL_FAILED_UPDATE_INCOMPATIBLE is about incomptabible
                        //  signatures. Is there a better error code?
                        request.mInstallResult.setError(
                                INSTALL_FAILED_UPDATE_INCOMPATIBLE,
                                "Update attempted to change value of "
                                        + PackageManager.PROPERTY_NO_APP_DATA_STORAGE);
                        return;
                    }
                    createdAppId.put(packageName, optimisticallyRegisterAppId(result));
                    versionInfos.put(result.mPkgSetting.getPkg().getPackageName(),
                            mPm.getSettingsVersionForPackage(result.mPkgSetting.getPkg()));
                } catch (PackageManagerException e) {
                    request.mInstallResult.setError("Scanning Failed.", e);
                    return;
                }
            }
```

`frameworks/base/services/core/java/com/android/server/pm/InstallPackageHelper.java`:911-977。

走读。`installPackagesLI` 接收 `List<InstallRequest>`（支持多包原子安装）。开头建六个 Map：`preparedScans`、`installArgs`、`installResults`、`prepareResults`、`versionInfos`、`createdAppId`，都以包名为键。

**阶段一 prepare**（921-945 行）：对每个请求调 `preparePackageLI(request.mArgs, request.mInstallResult)`。TODO 注释说明等把其中的逻辑全部移入 scan/reconcile/commit 后就删掉这一步。`PrepareFailure` 时设置错误码、冲突包、冲突权限并直接 return。成功后设 `INSTALL_SUCCEEDED` 与 `mInstallerPackageName`，把结果存进各 Map。

**阶段二 scan**（946-976 行）：

1. `scanPackageTracedLI(...)` 解析并扫描，传入 prepare 阶段算出的 parseFlags/scanFlags、当前时间、用户、ABI 覆盖。
2. `preparedScans.put(...)` 返回非 null 说明多包请求里有重复包名，设 `INSTALL_FAILED_DUPLICATE_PACKAGE` 并 return。
3. `checkNoAppStorageIsConsistent` 校验 `PROPERTY_NO_APP_DATA_STORAGE` 属性没被更新改变，否则设 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。TODO 注释吐槽这个错误码本来是讲签名不兼容的。
4. `optimisticallyRegisterAppId(result)` 分配 appId，记入 `createdAppId`。
5. `versionInfos` 记录版本信息。
6. `PackageManagerException` 时设「Scanning Failed.」并 return。

```java
            ReconcileRequest reconcileRequest = new ReconcileRequest(preparedScans, installArgs,
                    installResults, prepareResults,
                    Collections.unmodifiableMap(mPm.mPackages), versionInfos);
            CommitRequest commitRequest = null;
            synchronized (mPm.mLock) {
                Map<String, ReconciledPackage> reconciledPackages;
                try {
                    Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "reconcilePackages");
                    reconciledPackages = ReconcilePackageUtils.reconcilePackages(
                            reconcileRequest, mSharedLibraries,
                            mPm.mSettings.getKeySetManagerService(), mPm.mSettings);
                } catch (ReconcileFailure e) {
                    for (InstallRequest request : requests) {
                        request.mInstallResult.setError("Reconciliation failed...", e);
                    }
                    return;
                } finally {
                    Trace.traceEnd(TRACE_TAG_PACKAGE_MANAGER);
                }
                try {
                    Trace.traceBegin(TRACE_TAG_PACKAGE_MANAGER, "commitPackages");
                    commitRequest = new CommitRequest(reconciledPackages,
                            mPm.mUserManager.getUserIds());
                    commitPackagesLocked(commitRequest);
                    success = true;
                } finally {
                    Trace.traceEnd(TRACE_TAG_PACKAGE_MANAGER);
                }
            }
            executePostCommitSteps(commitRequest);
```

`frameworks/base/services/core/java/com/android/server/pm/InstallPackageHelper.java`:978-1007。

走读。

**阶段三 reconcile**（978-996 行）：构造 `ReconcileRequest`（含全部扫描结果、installArgs、installResults、prepareResults、当前包表的不可变视图、版本信息），在 `mPm.mLock` 内调 `ReconcilePackageUtils.reconcilePackages`。`ReconcileFailure` 时给**每个**请求都设「Reconciliation failed...」——多包安装是原子的，一个失败全部失败。

**阶段四 commit**（997-1005 行）：构造 `CommitRequest`（含调和结果与 `mUserManager.getUserIds()`），调 `commitPackagesLocked`，置 `success = true`。

**提交后**（1007 行）：`executePostCommitSteps(commitRequest)` 在锁外执行，包括创建数据目录、dexopt、发广播。

prepare 与 scan 在这一层的请求循环中逐个执行，循环位于合并状态的 `mLock` 外。reconcile 与 commit 在随后取得的 `mLock` 内进行，使用一致的现有包状态完成调和和登记。外层的 `mInstallLock` 负责串行化安装操作。

## 15.15 深入：数据目录的创建

> 进入源码，首读可跳过。主线 15.6 节讲 installd 建目录；本节看 PMS 侧的用户状态判定、installd 的 createAppDataLocked 与目录内部结构。

```java
     * Verifies that directories exist and that ownership and labeling is
     * correct for all installed apps. If there is an ownership mismatch, it
     * will wipe and recreate the data.
     * <p>
     * <em>Note: To avoid a deadlock, do not call this method with {@code mLock} lock held</em>
     */
    public void prepareAppDataAfterInstallLIF(AndroidPackage pkg) {
        prepareAppDataPostCommitLIF(pkg, 0 /* previousAppId */);
    }

    /**
     * For more details about data verification and previousAppId, check
     * {@link #prepareAppData(Installer.Batch, AndroidPackage, int, int, int)}
     * @see #prepareAppDataAfterInstallLIF(AndroidPackage)
     */
    public void prepareAppDataPostCommitLIF(AndroidPackage pkg, int previousAppId) {
        final PackageSetting ps;
        synchronized (mPm.mLock) {
            ps = mPm.mSettings.getPackageLPr(pkg.getPackageName());
            mPm.mSettings.writeKernelMappingLPr(ps);
        }

        // TODO(b/211761016): should we still create the profile dirs?
        if (!shouldHaveAppStorage(pkg)) {
            Slog.w(TAG, "Skipping preparing app data for " + pkg.getPackageName());
            return;
        }

        Installer.Batch batch = new Installer.Batch();
        UserManagerInternal umInternal = mInjector.getUserManagerInternal();
        StorageManagerInternal smInternal = mInjector.getLocalService(
                StorageManagerInternal.class);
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
```

`frameworks/base/services/core/java/com/android/server/pm/AppDataHelper.java`:85-126。

走读。方法按用户准备包的数据目录及其归属和标签。调用方在 `mLock` 外进入，方法内部短暂加锁读取包设置。

1. `prepareAppDataAfterInstallLIF(pkg)` 转调 `prepareAppDataPostCommitLIF(pkg, 0)`，`previousAppId` 传 0 表示不是 appId 变更。
2. 持锁取 `PackageSetting`，`writeKernelMappingLPr(ps)` 写内核映射到 `/config/sdcardfs`（供 sdcardfs 内核模块推导模拟存储权限）。这属于 sdcardfs 兼容路径。本书取证的 5.15 内核采用 FUSE 存储方案。
3. `!shouldHaveAppStorage(pkg)` 时记 WARN「Skipping preparing app data for ...」并返回——声明了 `PROPERTY_NO_APP_DATA_STORAGE` 的包没有数据目录。
4. 建 `Installer.Batch`，遍历所有用户（`excludeDying=false`），按存储状态决定 flags：
    1. 用户密钥已解锁 **且** CE 存储已准备：`FLAG_STORAGE_DE | FLAG_STORAGE_CE`，两套都建。
    2. 仅用户正在运行：`FLAG_STORAGE_DE`，只建设备加密侧。
    3. 否则 `continue`，这个用户什么都不建。
5. `ps.getInstalled(user.id)` 为真才 `prepareAppData(batch, pkg, previousAppId, user.id, flags)`。

正在运行的用户尚未解锁时，这个分支只准备 DE。先前创建的 CE 目录仍可能留在磁盘上，读取内容仍依赖该用户的密钥。因此 `directBootAware` 组件会把解锁前用到的数据放在 DE。

```cpp
binder::Status InstalldNativeService::createAppDataLocked(
        const std::optional<std::string>& uuid, const std::string& packageName, int32_t userId,
        int32_t flags, int32_t appId, int32_t previousAppId, const std::string& seInfo,
        int32_t targetSdkVersion, int64_t* _aidl_return) {
    ENFORCE_UID(AID_SYSTEM);
    CHECK_ARGUMENT_UUID(uuid);
    CHECK_ARGUMENT_PACKAGE_NAME(packageName);

    const char* uuid_ = uuid ? uuid->c_str() : nullptr;
    const char* pkgname = packageName.c_str();

    // Assume invalid inode unless filled in below
    if (_aidl_return != nullptr) *_aidl_return = -1;

    int32_t uid = multiuser_get_uid(userId, appId);

    // If previousAppId > 0, an app is changing its app ID
    int32_t previousUid =
            previousAppId > 0 ? (int32_t)multiuser_get_uid(userId, previousAppId) : -1;

    int32_t cacheGid = multiuser_get_cache_gid(userId, appId);
    mode_t targetMode = targetSdkVersion >= MIN_RESTRICTED_HOME_SDK_VERSION ? 0700 : 0751;

    // If UID doesn't have a specific cache GID, use UID value
    if (cacheGid == -1) {
        cacheGid = uid;
    }

    long projectIdApp = get_project_id(uid, PROJECT_ID_APP_START);
    long projectIdCache = get_project_id(uid, PROJECT_ID_APP_CACHE_START);

    if (flags & FLAG_STORAGE_CE) {
        auto path = create_data_user_ce_package_path(uuid_, userId, pkgname);

        auto status = createAppDataDirs(path, uid, uid, previousUid, cacheGid, seInfo, targetMode,
                                        projectIdApp, projectIdCache);
        if (!status.isOk()) {
            return status;
        }

        // Remember inode numbers of cache directories so that we can clear
        // contents while CE storage is locked
        if (write_path_inode(path, "cache", kXattrInodeCache) ||
                write_path_inode(path, "code_cache", kXattrInodeCodeCache)) {
            return error("Failed to write_path_inode for " + path);
        }

        // And return the CE inode of the top-level data directory so we can
        // clear contents while CE storage is locked
        if (_aidl_return != nullptr) {
            ino_t result;
            if (get_path_inode(path, &result) != 0) {
                return error("Failed to get_path_inode for " + path);
            }
            *_aidl_return = static_cast<uint64_t>(result);
        }
    }
    if (flags & FLAG_STORAGE_DE) {
        auto path = create_data_user_de_package_path(uuid_, userId, pkgname);

        auto status = createAppDataDirs(path, uid, uid, previousUid, cacheGid, seInfo, targetMode,
                                        projectIdApp, projectIdCache);
        if (!status.isOk()) {
            return status;
        }
        if (previousUid > 0 && previousUid != uid) {
            chown_app_profile_dir(packageName, appId, userId);
        }

        if (!prepare_app_profile_dir(packageName, appId, userId)) {
            return error("Failed to prepare profiles for " + packageName);
        }
    }

    if (flags & FLAG_STORAGE_SDK) {
        // Safe to ignore status since we can retry creating this by calling reconcileSdkData
        auto ignore = createSdkSandboxDataPackageDirectory(uuid, packageName, userId, appId, flags);
        if (!ignore.isOk()) {
            PLOG(WARNING) << "Failed to create sdk data package directory for " << packageName;
        }

    } else {
        // Package does not need sdk storage. Remove it.
        destroySdkSandboxDataPackageDirectory(uuid, packageName, userId, flags);
    }

    return ok();
}
```

`frameworks/native/cmds/installd/InstalldNativeService.cpp`:685-772。

走读。`createAppDataLocked`：

1. `ENFORCE_UID(AID_SYSTEM)`：只允许 system 调用。`CHECK_ARGUMENT_UUID` / `CHECK_ARGUMENT_PACKAGE_NAME` 校验参数。
2. 返回值先置 -1（无效 inode），后面填。
3. `uid = multiuser_get_uid(userId, appId)`：用户 ID 与 appId 合成真实 UID。
4. `previousUid`：`previousAppId > 0` 时合成旧 UID，否则 -1。
5. `cacheGid = multiuser_get_cache_gid(userId, appId)`，为 -1 时退回用 uid。
6. `targetMode` 取决于目标 SDK。`MIN_RESTRICTED_HOME_SDK_VERSION` 为 24（同文件第 106 行）。目标 SDK 至少为 24 时用 0700，更低时用 0751。0751 在传统 Unix 权限中允许同组读和遍历、其他用户遍历，实际访问还会经过 SELinux 与进程存储视图限制。
7. `projectIdApp` / `projectIdCache`：配额项目 ID，用于按应用统计磁盘占用。
8. `FLAG_STORAGE_CE` 置位时：
    1. `create_data_user_ce_package_path(uuid_, userId, pkgname)` 拼路径。
    2. `createAppDataDirs(...)` 建目录。
    3. `write_path_inode(path, "cache", kXattrInodeCache)` 与 `code_cache` 同理：把 cache 目录的 inode 号写进 xattr。注释说明目的是**CE 存储锁定时也能清缓存内容**——那时无法按路径访问，只能按 inode。
    4. 取顶层数据目录的 inode 作为返回值，同样为了锁定时清内容。
9. `FLAG_STORAGE_DE` 置位时：
    1. `create_data_user_de_package_path(...)` 拼路径，`createAppDataDirs(...)` 建目录。
    2. appId 变更时 `chown_app_profile_dir`。
    3. `prepare_app_profile_dir(packageName, appId, userId)` 建 JIT profile 目录。
10. `FLAG_STORAGE_SDK` 置位时准备 SDK sandbox 数据目录。失败会记录 WARNING，`reconcileSdkData` 可重试。标志未置位时用 `destroySdkSandboxDataPackageDirectory` 清理。

```cpp
static binder::Status createAppDataDirs(const std::string& path, int32_t uid, int32_t gid,
                                        int32_t previousUid, int32_t cacheGid,
                                        const std::string& seInfo, mode_t targetMode,
                                        long projectIdApp, long projectIdCache) {
    struct stat st{};
    bool parent_dir_exists = (stat(path.c_str(), &st) == 0);

    auto cache_path = StringPrintf("%s/%s", path.c_str(), "cache");
    auto code_cache_path = StringPrintf("%s/%s", path.c_str(), "code_cache");
    bool cache_exists = (access(cache_path.c_str(), F_OK) == 0);
    bool code_cache_exists = (access(code_cache_path.c_str(), F_OK) == 0);

    if (parent_dir_exists) {
        if (previousUid > 0 && previousUid != uid) {
            if (!chown_app_dir(path, uid, previousUid, cacheGid)) {
                return error("Failed to chown " + path);
            }
        }
    }

    // Prepare only the parent app directory
    if (prepare_app_dir(path, targetMode, uid, gid, projectIdApp) ||
        prepare_app_cache_dir(path, "cache", 02771, uid, cacheGid, projectIdCache) ||
        prepare_app_cache_dir(path, "code_cache", 02771, uid, cacheGid, projectIdCache)) {
        return error("Failed to prepare " + path);
    }

    // Consider restorecon over contents if label changed
    if (restorecon_app_data_lazy(path, seInfo, uid, parent_dir_exists)) {
        return error("Failed to restorecon " + path);
    }

    // If the parent dir exists, the restorecon would already have been done
    // as a part of the recursive restorecon above
    if (parent_dir_exists && !cache_exists
            && restorecon_app_data_lazy(cache_path, seInfo, uid, false)) {
        return error("Failed to restorecon " + cache_path);
    }

    // If the parent dir exists, the restorecon would already have been done
    // as a part of the recursive restorecon above
    if (parent_dir_exists && !code_cache_exists
            && restorecon_app_data_lazy(code_cache_path, seInfo, uid, false)) {
        return error("Failed to restorecon " + code_cache_path);
    }
    return ok();
}
```

`frameworks/native/cmds/installd/InstalldNativeService.cpp`:637-683。

走读。`createAppDataDirs`：

1. `stat(path)` 判断父目录是否已存在，记为 `parent_dir_exists`。
2. 拼出 `cache` 与 `code_cache` 两个子路径，`access(F_OK)` 判断各自是否已存在。
3. 父目录已存在且 `previousUid > 0 && previousUid != uid` 时 `chown_app_dir`——appId 变更要把整棵树的归属改过来。
4. 注释「Prepare only the parent app directory」：
    1. `prepare_app_dir(path, targetMode, uid, gid, projectIdApp)` 建应用 home。
    2. `prepare_app_cache_dir(path, "cache", 02771, uid, cacheGid, projectIdCache)` 建缓存。
    3. `prepare_app_cache_dir(path, "code_cache", 02771, ...)` 建代码缓存。
    4. 任一失败返回 error。
5. `restorecon_app_data_lazy(path, seInfo, uid, parent_dir_exists)` 重打标签。
6. 父目录已存在但 cache/code_cache 原先不存在时，分别再 restorecon 一次。注释说明父目录存在时上面的递归 restorecon 已经覆盖了内容，所以只对新建的子目录补做。

cache 目录权限 02771 的含义：setgid 位（02000）+ 属主 rwx（0700）+ 组 rwx（070）+ 其他 x（01）。setgid 让里面新建的文件继承 `cacheGid`，这样系统清理缓存的进程（属于该组）能删，而应用自己也能删。其他用户只有执行位（能穿过目录但不能列内容）。

```cpp
static int prepare_app_dir(const std::string& path, mode_t target_mode, uid_t uid, gid_t gid,
                           long project_id) {
    if (fs_prepare_dir_strict(path.c_str(), target_mode, uid, gid) != 0) {
        PLOG(ERROR) << "Failed to prepare " << path;
        return -1;
    }
    if (internal_storage_has_project_id()) {
        return set_quota_project_id(path, project_id, true);
    }
    return 0;
}

static int prepare_app_cache_dir(const std::string& parent, const char* name, mode_t target_mode,
                                 uid_t uid, gid_t gid, long project_id) {
    auto path = StringPrintf("%s/%s", parent.c_str(), name);
    int ret = prepare_app_cache_dir(parent, name, target_mode, uid, gid);
    if (ret == 0 && internal_storage_has_project_id()) {
        return set_quota_project_id(path, project_id, true);
    }
    return ret;
}
```

`frameworks/native/cmds/installd/InstalldNativeService.cpp`:482-502。

走读。

1. `prepare_app_dir` 用 `fs_prepare_dir_strict(path, target_mode, uid, gid)` 建目录并严格校验归属。内部存储支持项目配额时，用 `set_quota_project_id(path, project_id, true)` 设置项目 ID。
2. `prepare_app_cache_dir`：拼子路径，调不带 project_id 的重载建目录，成功后同样设配额。

配额项目 ID 是「设置 → 存储 → 应用占用」数字的来源：内核按 project ID 统计块数，不需要遍历目录。