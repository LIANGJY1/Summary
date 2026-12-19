# 编译与执行

> 学习资料（文章模式沉淀）。主线：编译过滤器与 pm.dexopt 默认值、编译策略演进与 Cloud Profile、AOT 产物失效与反优化、Profile/DM/SDM/SDC 交付产物、车机 preopt。版本边界按 AOSP 文档与 AAOS13 源码逐题核对。产物格式见 [DEX与产物](02-DEX.md)；安装期调度见 [应用包管理](../../03-系统服务/04-PMS/01-PMS.md)；编译验证工具见 [交付与功耗测量](../../08-性能与诊断/03-调试工具/08-包体与功耗.md)。Q 序列即结构，供 atlas 同源直读。

**Q1: [learning] 应用侧编译过滤器有哪些，无 profile 时 speed-profile 如何回退？**

ART Service（Android 14 起管理应用 dexopt）对应用侧仅暴露 `verify`、`speed-profile` 与 `speed` 三种过滤器；当 `speed-profile` 缺少可用 profile 时，实际生效过滤器会自动回退为 `verify`（仅校验不编译）。

1. **三档分工**：`verify` 仅做 DEX 验证不生成 AOT 机器码；`speed-profile` 仅编译 profile 覆盖的热点方法；`speed` 执行全量 AOT 编译。
2. **回退机制**：新装应用尚无运行期 profile 且未携带 Baseline Profile 时，回退 `verify` 属于预期设计而非故障。
3. **验证与对策**：可用 `adb shell cmd package art dump` 查询实际生效过滤器；若希望安装后首启即命中 AOT，必须在安装包中随附 Baseline Profile。

依据：source.android.com《ART Service》。

**Q2: [learning] pm.dexopt.* 默认过滤器是什么，为何安装后首启偏慢？**

Android 14+ 的 ART Service 按触发场景选择默认 compiler filter；新安装应用通常先以 `verify` 验证，首次启动缺乏 AOT 机器码，因此首启偏慢。

1. `pm.dexopt.first-boot=verify`、`boot-after-ota=verify`、`boot-after-mainline-update=verify`：系统首启、OTA 与 Mainline 更新后仅做验证，缩短开机耗时。
2. `pm.dexopt.bg-dexopt=speed-profile`：设备空闲充电时按已采集的 profile 对热点方法后台 AOT 编译（无 profile 时回退 `verify`）。
3. `pm.dexopt.inactive=verify`、`cmdline=verify`：不活跃应用降级与命令行未指定过滤器时默认 `verify`。
4. `pm.dexopt.shared=speed`：为被其他应用共享加载、通常无法复用本地 profile 的包提供全量编译回退。
5. **首启偏慢链路**：安装期按 `verify` 验证 → 首启走解释与 JIT 采集热点 → 待空闲后台任务完成 `speed-profile` 编译后才进入峰值性能；优化首启须随包提供 Baseline Profile。

版本边界：ART Service 自 Android 14 起可用，Android 13 及以前须核对 Package Manager 对应分支配置。

**Q3: [learning] Cloud Profile 是否等于云端编译，Android 编译策略如何演进？**

不等于。Cloud Profile 是 Google Play 向设备分发的聚合热点 profile 数据，用于指导设备端本机 dexopt，并不在云端直接生成机器码（云端机器码属于 Android 16 引入的 SDM）。

1. **演进主线**：Android 4.4 ART 预览 → Android 5.0 安装期全量 AOT（安装慢、占空间）→ Android 7.0 解释 + JIT 采样 + Profile 驱动后台 AOT 混合模式 → Android 12 ART APEX 模块化。
2. **Profile 来源**：既可来自本机运行期 JIT 采集，也可由应用商店下发 Cloud Profile 或 APK 内置 Baseline Profile；若三者均缺失，`speed-profile` 会回退 `verify`。

**Q4: [learning] AOT 产物何时失效，为何存在旧 oat/vdex 不能证明生效？**

AOT 产物强依赖 boot classpath（BCP）构成、boot image 校验和与类加载器上下文（CLC），任一变化均导致产物失效；因此磁盘上存在旧 oat 或 vdex 文件，绝不代表 ART 正在执行其中的机器码。

1. **失效原因**：AOT 机器码可能内联 BCP 方法，一旦系统 OTA、ART APEX 模块更新或动态插桩改变 CLC，原有内联假设失真，OatFileAssistant 校验不通过即放弃该产物。
2. **vdex 验证复用**：当仅 CLC 变化而 DEX 验证前提未破坏时，dexopt 可复用 `.vdex` 中缓存的校验结果，只重编机器码。
3. **排障铁律**：判断产物是否真正生效必须结合 `pm art dump`、ART 日志与产物元数据，不能仅凭文件存在或“删除后异常消失”下结论。

**Q5: [learning] ART 反优化有哪些触发场景，如何判断其健康度？**

反优化（Deoptimization）是编译码优化假设被运行期事实打破时的受控回退机制：在守卫点命中 `HDeoptimize` 后，单帧反优化仅将当前栈帧重建为解释器 `ShadowFrame` 继续执行，外层编译帧不受影响。

1. **典型触发场景**：inline cache 失效（新子类到达单态调用点）、边界检查消除假设被打破、CHA 类层次变化、调试介入（`kDebugging`）与方法句柄类型不匹配。
2. **观测手段**：通过 Perfetto 中的 `Deoptimizing <方法>: <原因>` 切片与 SIGQUIT 中的 deopt 计数观测（注意 debuggable 包会额外触发 `kDebugging` 反优化，不可与 release 直接对比）。
3. **健康度判据**：反优化本身保障正确性而非故障，健康度看“反优化后是否随 profile 更新与重编译迅速收敛”，而非追求零反优化。

**Q6: [learning] Profile、DM、SDM 与 SDC 四类文件各承担什么职责？**

四类文件分别承载热点清单、Dex 元数据、云端 AOT 机器码与设备侧匹配缓存，版本边界差异明显：

1. **Profile**：含 Baseline Profile（随 APK 发布、面向首启）、Startup Profile（仅构建期优化 DEX 布局，安装后不落盘）与 Cloud Profile（分发侧提供）。
2. **.dm（Dex Metadata）**：与 APK 同基名的 ZIP，携带供 `speed-profile` 使用的 `primary.prof` 及可选 `primary.vdex` 验证数据（Android 13 的 `DexMetadataHelper` 会校验 `manifest.json`，Android 17 已移除）。
3. **.sdm（Secure Dex Metadata）**：Android 16 起引入，文件名带 ISA（如 `base.arm64.sdm`），携带云端预编的 `primary.odex`，须与 APK 具有相同 signer 的 v3 签名，仅覆盖 primary dex。
4. **.sdc（Secure Dex Metadata Cache）**：设备端 `artd` 生成的匹配缓存，记录 SDM 时间戳与本机 ART APEX 版本上下文，不能替代安装期签名校验。

版本边界：AAOS 13 不包含 SDM/SDC 路径（Android 16 引入）。

**Q7: [learning] SDM 云端 AOT 产物如何校验、加载与确证生效？**

SDM 只是 `OatFileAssistant` 的候选产物位置之一，并未取代 dexopt 调度器；安装与运行期均须通过严格校验才能跳过本机 `dex2oat`。

1. **安装期校验与决策**：安装器校验 SDM 的 ISA 文件名映射与 APK v3 签名一致性；`artd.getDexoptNeeded()` 综合 APK、BCP 与现有产物决定是否跳过本机编译，若执行了本机编译则尽早清理对应 SDM/SDC。
2. **运行期直接加载**：运行时不解包 SDM，而是经 `OatFileBase::OpenOatFileFromSdm()` 直接加载 `<sdm>!/primary.odex`，并配对同 APK 配套 DM 中的 `primary.vdex`；缺一不可。
3. **兼容性门槛**：运行时仍核对 DEX checksum、BCP/CLC、filter、SDM/SDC 时间戳（防替换）及 ART APEX 版本（防 samegrade placebo）；任一失败即回退解释、JIT 或本机重编。
4. **确证与收益评估**：不能仅凭文件存在或外部“安装提速 40%–60%”口径判断，须组合 `pm art dump` 的 location（指向 SDM 内 `primary.odex`）、trace 中的 `Open sdm file` 与 `ART_DEX2OAT_REPORTED`，并在“仅 APK / APK+DM / APK+DM+SDM”三组冷安装中分测安装耗时与首启耗时。

**Q8: [learning] 预装应用目录中 oat/arm64 下的 odex 与 vdex 有何作用？**

预装应用（如车机特权应用 `/system_ext/priv-app/NsrLauncher/`）同级的 `oat/arm64/` 目录存放平台制作镜像时经 `dexpreopt` 预生成的 AOT 产物，用于减少设备运行时的编译与校验开销。

1. **文件分工**：`arm64` 标识 64 位 ARM 指令集；`.odex` 存放预编译机器码与查找表；`.vdex` 存放 DEX 验证结果及相关数据。
2. **启动与缺失行为**：ART 启动前会核对产物与当前 APK 及运行环境的匹配度；若目录缺失但 APK 内含可用 DEX，应用仍可回退验证、解释或 JIT 正常运行，但启动与运行耗时可能变化。
3. **替换 APK 边界**：通过 `adb push` 替换预装 APK 不会自动更新旧 `oat` 产物；不匹配时 ART 会放弃旧产物并回退其他执行方式，须结合 `dexopt` 状态与日志确认实际执行路径。

依据：Android 13 平台源码 `build/soong/dexpreopt/dexpreopt.go`。
