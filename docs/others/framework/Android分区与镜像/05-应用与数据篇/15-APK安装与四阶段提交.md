# 第 15 章 APK 安装与四阶段提交：一个 APK 怎样进入系统

你在终端敲下 `adb install nav.apk`（假设包名 `com.demo.nav`，内置一个原生库 `libmap.so`）。哪怕传到一半数据线松了、甚至车机突然断电，重启后系统里既不会多出一个打不开的半残图标，也不会把旧版导航弄崩。

这一章全程追踪 **`nav.apk` 从字节流变成可运行应用** 的完整轨迹，拆解四个环环相扣的工程设计：**为什么写一半断电不留垃圾？改名激活后为什么必须重打 SELinux 标签？为什么提交要拆成“锁外两步 + 锁内两步”？`installd` 建数据目录时埋了哪四项底层属性？**

---

## 15.1 全局轨迹：`nav.apk` 的四次状态跃迁

与第 14 章“已在只读分区、开机直接登记”不同，运行期安装面对的是**尚不存在的文件**（无论是第三方 App，还是第 16 章的系统应用更新包）。`nav.apk` 必须依次跨过四道关卡：

```mermaid
flowchart LR
    S0["adb install nav.apk"] --> S1["① 暂存代码\n/data/app/vmdl1024.tmp/\n(落盘 APK + 抽 libmap.so)"]
    S1 -->|"Os.rename (同文件系统原子操作)\n+ restorecon"| S2["② 改名激活\n/data/app/~~随机A/com.demo.nav-随机B/"]
    S2 -->|"prepare → scan (锁外)\nreconcile → commit (mLock 内)"| S3["③ 四阶段提交\n原子写内存包表 + packages.xml"]
    S3 -->|"释放 mLock 后收尾"| S4["④ 准备数据\ninstalld 按用户状态建 CE/DE 目录"]
```

可以看到，第 ③ 步开始与第 14 章的预置扫描汇入同一套调和与提交引擎；运行期安装多出来的，就是前面保证“文件安全落地”的 ①② 两步，以及最后“补齐数据目录”的第 ④ 步。

---

## 15.2 第一步（暂存）：为什么半成品目录必须建在 `/data/app` 下

`adb install` 默认通过 `PackageInstaller` 创建安装会话（Session，假设 `sessionId = 1024`），把 `nav.apk` 写入暂存目录 **`/data/app/vmdl1024.tmp/`**（`PackageInstallerService.java:984-1020`；采纳式存储卷则落向 `/mnt/expand/<uuid>/app/`）。

**具体实例：为什么不先暂存在 `/data/local/tmp/`，装完再拷进 `/data/app/`？**
两个决定性的原因：
1. **同文件系统才能原子 `rename`**：`/data/app/vmdl1024.tmp` 与最终目录同在 `/data` 文件系统下。正如第 2–3 章所述，同一文件系统内的 `Os.rename()` 只原子修改目录项，**绝不会出现“搬到一半断电”的中间态**；跨文件系统只能复制，原子性立刻失效。
2. **开机扫描天然免疫半成品**：`PackageInstallerService.isStageName()` 显式识别 `vmdl*.tmp`、`smdl*.tmp` 与 `smdl2tmp*`。哪怕 `nav.apk` 写到一半整机掉电，重启后第 14 章的 `installPackagesFromDir()` 会直接跳过所有暂存目录，不会把残缺的 `vmdl1024.tmp` 当成已安装包。

> **对比两种特殊情况**：
> - **需要重启才生效的 staged 安装**（如 APEX 更新）：放在 `/data/app-staging/session_<id>`，与 `/data/app` 彻底物理隔离；
> - **是否复制 APK 字节**（`FileInstallArgs.doCopyApk()`，`FileInstallArgs.java:89-137`）：默认流式 `adb install` 已直接写进暂存目录（`mStaged == true`），PMS 直接复用跳过复制；若用 `adb install --no-streaming` 先推到 `/data/local/tmp`，PMS 才会分配 `vmdl*.tmp` 执行拷贝，并由 `NativeLibraryHelper` 按设备 ABI 把 `libmap.so` 抽到 `lib/` 目录。

会话提交后，`InstallParams.installStage()`（`InstallParams.java:320-331`）把 `INIT_COPY` 投递进 `PackageHandler`（`PackageHandler.java:82-95`），同时打下 `queueInstall`（排队耗时）与 `startCopy`（拷贝/解析耗时）两段 Perfetto Trace。

---

## 15.3 第二步（改名激活）：两层随机路径与 SELinux 重打标

校验与初步解析通过后，`FileInstallArgs.doRename()`（`FileInstallArgs.java:146-196`）执行原子改名：
`/data/app/vmdl1024.tmp/` → `/data/app/~~随机A/com.demo.nav-随机B/`

**为什么要套两层随机字符串？**（`PackageManagerServiceUtils.getNextCodePath()`，`:1199-1229`）
- **外层 `~~随机A`**：用加密级 `SecureRandom` 生成 16 字节 Base64 随机数，防止恶意应用提前猜测或抢占其他应用的代码目录；
- **内层 `com.demo.nav-随机B`**：保留包名前缀，既方便工程师 `adb shell ls /data/app/~~*/` 肉眼定位，也让系统能直接反解包名。

**具体踩坑实例：为什么 `Os.rename()` 成功后，立刻还要递归重打 SELinux 标签？**
看 `system/sepolicy/private/file_contexts:550-556` 的安全上下文规则：
- 暂存目录 `/data/app/vmdl1024.tmp` 对应标签 **`apk_tmp_file`**；
- 最终目录 `/data/app/~~随机A/com.demo.nav-随机B` 对应标签 **`apk_data_file`**（`oat/` 对应 `dalvikcache_data_file`）。

Linux `rename` 只改目录项、**不会更新文件扩展属性（xattr）**！如果改名后不立刻执行 `SELinux.restoreconRecursive(afterCodeFile)`，APK 身上还贴着 `apk_tmp_file` 标签，启动应用时 ART 和系统服务会直接被 SELinux 拒绝读取。同时，因为解析发生在改名之前，PMS 还会顺手用 `FileUtils.rewriteAfterRename()` 把内存里的 `baseApkPath`/`splitCodePaths` 全部改写为新路径。

---

## 15.4 第三步（四阶段提交）：为什么拆成“锁外两步 + 锁内两步”

路径激活后，进入核心提交引擎 `InstallPackageHelper.installPackagesLI(List<InstallRequest>)`（`InstallPackageHelper.java:911-1007`）。注意入参是 **`List`**——系统原生支持多包（如基包 + 多个 Split APK）原子安装。

**为什么不能把整个安装都锁在全局大锁 `mPm.mLock` 里？**
假设解析一个 150MB 的大型车机地图 APK 要花 600ms，如果全程持着 `mPm.mLock`，这 600ms 内整个系统的 Launcher、AMS、权限校验只要调 `PackageManager` 查询就会全被卡住。因此 PMS 用外层 `mInstallLock` 串行化安装写操作，而把内层 `mLock` 压缩到仅包裹毫秒级的第 ③④ 两步：

```mermaid
sequenceDiagram
    participant Caller as InstallPackageHelper (持 mInstallLock)
    participant Parser as PackageParser / Scan
    participant Lock as PMS mLock (全局包表锁)
    participant Post as installd / ART / AMS

    rect rgb(240, 248, 255)
        Note over Caller,Parser: 锁外阶段（耗时解析在此完成，不阻塞全机包查询）
        Caller->>Parser: 1. preparePackageLI() 校验请求、解析 APK、改名激活
        Caller->>Parser: 2. scanPackageTracedLI() 查重名、预分配 appId
    end

    rect rgb(255, 245, 238)
        Note over Caller,Lock: 锁内临界区（保证包表一致视图与多包原子性）
        Caller->>Lock: synchronized (mPm.mLock)
        Lock->>Lock: 3. reconcilePackages() 核对签名/共享库/版本降级
        Lock->>Lock: 4. commitPackagesLocked() 写入内存包表与 packages.xml
        Caller->>Lock: 释放 mPm.mLock
    end

    rect rgb(240, 255, 240)
        Note over Caller,Post: 锁外收尾（避免持 mLock 调 installd 死锁）
        Caller->>Post: executePostCommitSteps() 建 CE/DE 目录 → dexopt → 发广播
    end
```

**具体实例（多包原子回滚）**：假设一次 `adb install-multiple` 同时安装 `base.apk` 和 `split_map.apk`，其中 `split_map.apk` 用错了测试签名。前两步在锁外分别解析完成，进入第 ③ 步 `reconcilePackages()`（`InstallPackageHelper.java:978-1007`）时抛出 `ReconcileFailure`——`catch` 块会遍历整批 `requests` **把所有包统一置为失败并回滚**，绝不会出现“装上了 `base.apk` 却缺了 `split_map.apk`”的半残状态。

---

## 15.5 第四步（锁外收尾）：`installd` 按用户状态建目录的 4 项底层属性

释放 `mPm.mLock` 后，`executePostCommitSteps()` 调用 `AppDataHelper.prepareAppDataAfterInstallLIF()`（`AppDataHelper.java:85-126`，源码特别警告严禁持 `mLock` 调用以防与底层 Binder 死锁）。

**具体实例（车机多用户场景）**：安装 `com.demo.nav` 时，车机上同时存在两个用户——主驾 user 10（已输 PIN 解锁）和后台 user 0（正在运行但未解锁锁屏），还有一个未登录的副驾 user 11：
- **user 10（已解锁且 CE 就绪）**：下发 `FLAG_STORAGE_DE | FLAG_STORAGE_CE`，**CE + DE 两套目录一起建好**；
- **user 0（运行中但未解锁）**：只下发 `FLAG_STORAGE_DE`，**仅建 DE 目录**，CE 等解锁再补；
- **user 11（未运行）**：直接跳过，延迟到该用户下次登录时再建。

底层 `InstalldNativeService::createAppDataLocked()`（`InstalldNativeService.cpp:685-772`）落地目录时，顺手固化了四项关键属性：
1. **多用户 UID 属主**：用 `multiuser_get_uid(userId, appId)` 合成真实 UID（例如 `appId = 123` 时，user 0 为 `10123`，user 10 为 `1010123`）。
2. **精细目录权限**：
   - 应用 home 目录：`targetSdkVersion >= 24` 设为 **`0700`**（仅属主可进）；
   - `cache` 与 `code_cache`：设为 **`02771`**——其中 `02000` 是 **`setgid` 位**，确保里面新建的缓存文件自动继承 `cacheGid`，这样系统清理空间服务也能合法删缓存，而其他 App 无法列目录。
3. **SELinux 标签与锁态 inode 锚点**：递归打标后，把 `cache`/`code_cache` 的 inode 号写进 CE 目录的扩展属性（`kXattrInodeCache`）——**即使手机锁屏、CE 文件名全部加密成乱码，系统仍能按 inode 精准清理缓存**。
4. **磁盘配额项目 ID**：为 home 与 cache 分别打上 `projectIdApp` / `projectIdCache`（`InstalldNativeService.cpp:482-502`），Linux 内核直接按项目 ID 实时统计块占用，“设置 → 存储”里毫秒级刷出 App 占用大小靠的就是它，无需遍历海量小文件。

---

## 15.6 实战排查速查

| 现象 / 报错 | 排查命令 / 抓点 | 根因与解法 |
| --- | --- | --- |
| **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`** | `adb shell dumpsys package <pkg> \| grep signatures=` 对比 `apksigner verify --print-certs app.apk` | `reconcile` 阶段签名不一致（如 debug 包覆盖 release 包）；调试包先卸载旧版，系统应用更新须用同款平台密钥 |
| **`INSTALL_FAILED_VERSION_DOWNGRADE`** | `adb shell dumpsys package <pkg> \| grep versionCode=` | 目标 `versionCode` 低于已装版本；仅 `debuggable` 包可用 `adb install -d` 降级 |
| **安装耗时特别慢，不知卡在哪** | Perfetto 抓 `pm` 标签对照四段：`adb` 传输 → `queueInstall` 排队 → `startCopy` 抽 `.so` → `executePostCommitSteps`（看 logcat `dex2oat`） | 分别对应 USB 传输慢、安装队列堵塞、未配 `extractNativeLibs="false"`、或 ART 编译耗时 |
| **直接 `adb push` APK 到 `/data/app/` 重启不认** | `adb logcat \| grep SCAN_REQUIRE_KNOWN` | `/data/app` 开机扫描强制携带 `SCAN_REQUIRE_KNOWN`，`packages.xml` 里无登记记录的目录会被直接拒绝（第 16 章详述） |

---

## 15.7 本章核心要点

- **断电安全基石**：暂存目录 `vmdl<id>.tmp` 与最终路径同在 `/data/app` 文件系统，保证 `Os.rename` 原子生效；开机扫描显式跳过 `vmdl*.tmp`，断电不留半残应用。
- **激活后双同步**：改名到 `~~随机A/包名-随机B/` 后，必须 `SELinux.restoreconRecursive()` 将标签从 `apk_tmp_file` 转为 `apk_data_file`，并同步改写已解析路径。
- **锁粒度与原子性**：`prepare`/`scan` 在 `mLock` 外执行不卡全机包查询，`reconcile`/`commit` 在 `mLock` 内保证多包原子提交或整批回滚。
- **`installd` 四项底层属性**：按用户解锁状态建 CE/DE 目录，并固化多用户 UID、`0700`/`02771` 权限、锁态清理 inode 与配额项目 ID。

如果走完本章流程安装的不是普通第三方 App，而是车机预置应用 `CarNav` 的**更新版**，只读分区里的原版怎么办？之后设备又收到 OTA 升级把只读分区也换了新版，两个版本狭路相逢究竟谁赢？第 16 章用版本号演进案例彻底讲透。

---

[← 上一章：第 14 章 预置应用包扫描](14-预置应用包扫描.md) | [返回总目录](../README.md) | [下一章：第 16 章 系统应用更新与 OTA 冲突 →](16-系统应用更新与OTA冲突.md)
