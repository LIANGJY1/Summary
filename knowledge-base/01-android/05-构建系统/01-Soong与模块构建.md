# Android Soong 模块构建

> Android/AAOS 中 Soong 构建体系、C/C++ 与 Java/Android 模块配置、预编译导入、构建验证及 AutoFDO 优化。

## 第一章 Soong 架构与语法基础

**Q1: [done] [tags:Soong] AAOS 构建中的 Soong 和 Soong 模块分别是什么？**

**Soong 是 Android 的构建系统；Soong 模块是在 Android.bp 中声明的一个构建单元。** 模块告诉 Soong 要用哪些文件构建什么，Soong 生成规则，再由 Ninja 执行编译。

例如，目录中有一个 C++ 程序 `main.cpp`，在同一目录的 `Android.bp` 中声明：

```bp
cc_binary {
    name: "car_demo",
    srcs: ["main.cpp"],
}
```

上面整个 `cc_binary { ... }` 声明就是一个 **Soong 模块**，`car_demo` 是它的模块名。各部分分别表示：

1. **`cc_binary`：**模块类型，表示构建 C/C++ 可执行文件。
2. **`name`：**模块名为 `car_demo`，供构建系统和其他模块引用。
3. **`srcs`：**输入源码为同目录下的 `main.cpp`。

选好 AAOS 构建目标后，执行 `m car_demo`，Soong 根据模块声明生成规则，Ninja 执行编译，得到名为 `car_demo` 的可执行文件。**构建成功不等于进入产品镜像**：是否随产品交付，还要看产品配置和安装规则。

**Q2: [learning] Android 构建中 Soong、Kati、Ninja、Android.bp 和 m 各自承担什么角色？**

AOSP 构建采用“声明解析 → 生成构建图 → 并行执行”的分层流水线，各组件职责不同：

1. **Android.bp 与 Android.mk：**构建描述文件。`Android.bp` 声明 Soong 模块的类型、源码、依赖与属性，`Android.mk` 和产品 `.mk` 使用 Make 语法描述旧式模块与产品配置。
2. **Blueprint 与 Soong：**Blueprint 提供通用解析框架，Soong 基于它实现 Android 模块类型与依赖解析，将 `Android.bp` 转为 Ninja 规则。
3. **Kati：**Make 兼容解析器，将产品 Makefile 与旧式 `Android.mk` 转为 Ninja 规则，不直接调用编译器。非全局 Soong namespace 需通过 `PRODUCT_SOONG_NAMESPACES` 暴露给 Make 侧。
4. **Ninja：**底层构建执行器，合并 Soong 与 Kati 生成的规则并按依赖调度编译、链接与打包命令。
5. **m：**加载 `build/envsetup.sh` 后的 Shell 前端，调用 `soong_ui` 统一编排上述阶段。

排障可按阶段定位：Soong 报错查模块名、属性、依赖或可见性，Kati 报错查 `.mk` 语法与变量，Ninja 报错查具体编译或链接命令。修改构建描述后可用 `m nothing` 快速校验构建图（不执行编译）。

**Q3: [learning] Android.mk 与 Android.bp 的语法和条件配置有什么区别？**

`Android.mk` 基于 GNU Make，支持过程式条件判断与延迟变量展开。`Android.bp` 是声明式配置，不支持 `if/ifdef`，条件差异交给模块属性或 Go 构建逻辑处理。

1. **Make 变量与条件：**
    1. `=` 延迟展开（使用时求值），`:=` 立即展开（赋值时求值），`+=` 追加，`$(NAME)` 引用变量。
    2. 支持 `ifeq`、`ifndef` 等条件分支，按文件书写顺序就地求值。
2. **Android.bp 变量与模块：**
    1. 变量用 `=` 定义（立即求值）、`+=` 追加，直接按变量名引用，不使用 `:=` 或 `$(NAME)`。
    2. 模块采用 `模块类型 { 键: 值, }` 声明，例如 `cc_binary { name: "demo", srcs: ["main.cpp"], }`。
3. **Android.bp 条件处理：**不写流程控制语句，按架构、平台或产品开关变化时使用 `arch`、`target`、`defaults` 或 `soong_config_variables`，复杂逻辑由 Soong 的 Go 代码实现。

**Q4: [learning] 如何通过 version_defaults.mk 与 version_util.mk 判断 AOSP 平台版本？**

AOSP 由 `build/make/core/version_defaults.mk` 提供版本默认值，并在文件末尾 `include` `version_util.mk` 完成校验、推导与只读锁定。

1. **关键字段含义：**以 Android 13 为例，`DEFAULT_PLATFORM_VERSION := TP1A` 是平台版本键，`PLATFORM_VERSION_CODENAME.TP1A := REL` 表示正式发布构建（开发态为甜点代号如 `Tiramisu`），`PLATFORM_VERSION_LAST_STABLE := 13` 与 `PLATFORM_SDK_VERSION := 33` 分别提供发布版本号与 API Level。
2. **末尾 include 的原因：**Make 按书写顺序求值，必须先由 `version_defaults.mk` 给出默认输入（且用 `ifndef` 保留上游预设），再由 `version_util.mk` 校验目标版本合法性、推导 `PLATFORM_VERSION`，并用 `.KATI_READONLY` 锁定结果防止下游篡改。
3. **构建 ID 与补丁日期边界：**构建 ID 由 `build_id.mk` 单独声明，`PLATFORM_SECURITY_PATCH` 只是源码默认补丁日期，不代表对应补丁已实际合入。
4. **以设备实测为准：**源码默认值可能被产品覆盖，最终核对设备属性 `ro.build.version.release`、`ro.build.version.sdk`、`ro.build.version.security_patch` 与 `ro.build.fingerprint`。

依据：Android 13 `build/make/core/version_defaults.mk`、`build/make/core/version_util.mk`。

## 第二章 C/C++ 与 Java/Android 模块配置

**Q5: [learning] 什么时候需要修改 Android.bp，模块声明与产品打包如何区分？**

`Android.bp` 定义“有什么可以构建、如何构建”，产品 `.mk` 中的 `PRODUCT_PACKAGES` 决定“当前产品要不要打进镜像”，两者分工独立。

1. **新增构建目标：**把新源码或预编译文件纳入构建图时，在对应目录的 `Android.bp` 声明模块（源码用 `cc_*`/`java_*`/`android_app`，预编译用 `cc_prebuilt_*`/`java_import`/`prebuilt_etc`）。
2. **调整已有目标：**需要增减源码、依赖、编译选项或分区属性时修改现有模块定义。仅改产物文件名优先使用 `stem`，避免复制整份模块。
3. **控制产品交付：**模块已定义且只需纳入或移出镜像时，直接修改产品配置的 `PRODUCT_PACKAGES`，不要重复声明 `Android.bp`。

**Q6: [learning] Soong 中 cc_binary 与 cc_library 的依赖声明和安装闭包如何工作？**

`cc_binary` 构建本机可执行文件，`cc_library_shared` 构建 `.so` 共享库，`cc_library_static` 构建 `.a` 静态库。消费者通过 `shared_libs` 或 `static_libs` 引用的是 **Soong 模块名**（而非文件路径），构建系统据此编排编译顺序与安装闭包。

```bp
cc_library_shared {
    name: "libvehicle_util",
    srcs: ["vehicle_util.cpp"],
    export_include_dirs: ["include"],
    product_specific: true,
}

cc_binary {
    name: "vehicle_diag",
    srcs: ["main.cpp"],
    shared_libs: ["libvehicle_util"],
    product_specific: true,
}
```

1. **头文件导出：**库模块通过 `export_include_dirs` 暴露公开头文件目录，依赖方无需手动硬编码头文件路径。
2. **静态与共享差异：**`static_libs` 在链接期将代码并入消费者，设备端无需单独存放 `.a`。`shared_libs` 依赖运行期加载 `.so`。
3. **安装闭包与 PRODUCT_PACKAGES：**入口可执行文件加入 `PRODUCT_PACKAGES` 后，其通过 `shared_libs` 声明的共享库通常会自动随安装闭包进入镜像，一般无需重复列入 `PRODUCT_PACKAGES`。若库被跨分区隔离、裁剪或未正确声明依赖，仍需通过 `installed-files.txt` 核实镜像内是否存在。

**Q7: [learning] Soong 导入预编译二进制和共享库（cc_prebuilt_*）有哪些注意事项？**

导入已有 ELF（Executable and Linkable Format）可执行文件或 `.so` 共享库时，使用 `cc_prebuilt_binary` 或 `cc_prebuilt_library_shared`。预编译模块跳过源码编译，但仍参与依赖、ABI（Application Binary Interface）检查与分区安装。

```bp
cc_prebuilt_library_shared {
    name: "libdemo_prebuilt",
    stem: "libdemo",
    arch: {
        arm64: { srcs: ["lib/arm64/libdemo.so"] },
        x86_64: { srcs: ["lib/x86_64/libdemo.so"] },
    },
    export_include_dirs: ["include"],
    product_specific: true,
}
```

1. **运行时兼容：**不能将宿主机 Linux 二进制直接导入 Android。宿主机程序通常依赖 glibc，而 Android 使用 Bionic，即使同架构也无法运行。有源码时应优先用 `cc_binary`/`cc_library_shared` 重编。
2. **架构与命名对齐：**`arch`（或 `target`）分支必须指向仓库中对应 ABI 的真实文件，模块名 `name` 供 Soong 依赖引用，`stem` 控制最终安装文件名，避免与同名源码库重名冲突。
3. **谨慎关闭校验：**`check_elf_files: false` 会跳过 ELF 的 ABI、依赖与符号版本检查，不能解决运行时库缺失或 ABI 不兼容问题。

**Q8: [learning] android_app 的核心属性（依赖、API、签名、特权与分区）如何配置？**

配置 `android_app` 需按“源码与资源 → 依赖 → API 与签名 → 特权与分区”逐项核对，每项属性只管单一职责，不能互相推导或盲目照抄其他应用。

1. **源码与 AIDL（Android Interface Definition Language）：**`srcs` 选择参与编译的 Java/AIDL 文件，`aidl.local_include_dirs`（相对模块目录）和 `aidl.include_dirs`（相对源码根目录）仅提供 `import` 搜索根，不负责选择编译文件。非默认路径的清单与资源需显式指定 `manifest` 与 `resource_dirs`。
2. **三类依赖分工：**
    1. `libs`：仅参与编译（类似 Gradle `compileOnly`），如 `android.car`，不打入 APK，运行时由系统提供。
    2. `static_libs`：将代码、资源与 Manifest 静态合并进 APK（类似 Gradle `implementation`）。
    3. `jni_libs`：声明随 APK 打包的原生 `.so` 模块。`use_embedded_native_libs: true` 会将 `.so` 不压缩地嵌入 APK 以省去解压副本，默认通常为 `false`。
3. **编译 API 与签名证书：**
    1. 仅用公开或 System API 时配置对应 `sdk_version`（如 `current`、`system_current`）。确需调用未公开平台 API 时才设 `platform_apis: true` 且省略 `sdk_version`，它不授予运行时权限。
    2. 仅当需要匹配平台签名权限（`protectionLevel` 含 `signature`）时才设 `certificate: "platform"`，否则使用默认签名。
4. **特权身份与分区对齐：**需要 `privileged` 级权限时设 `privileged: true`，并通过 `required` 关联一个 `prebuilt_etc` 模块（`sub_dir: "permissions"`）安装 `privapp-permissions-*.xml` 白名单。白名单必须与 APK 声明相同的分区属性（如同时设 `system_ext_specific: true`），跨分区白名单不生效。
5. **优化开关：**`optimize.enabled` 控制 R8 压缩混淆，`dex_preopt.enabled` 控制构建期 DEX 预优化，两者相互独立。

核对权限定义与白名单规则见 [权限系统](../01-系统架构/09-权限系统.md)。

**Q9: [learning] android_library、java_library 与预编译 import 模块如何选型，可执行 JAR 如何运行？**

按产物形态和输入来源选择 Java/Android 模块类型，并区分“构建期依赖”与“设备侧安装运行”：

1. **模块类型选型：**
    1. 需要 Manifest、Android 资源并安装为应用：源码用 `android_app`，已有 APK 用 `android_app_import`。
    2. 供应用合并代码、资源与 Manifest 的 Android 库：源码用 `android_library`，已有 AAR 用 `android_library_import`。
    3. 纯 Java 依赖库：源码用 `java_library`，已有 JAR 用 `java_import`（消费者通过 `static_libs` 或 `libs` 引用其 `name`，而非 `.jar` 文件名）。
2. **可执行设备侧 JAR：**`java_library` 默认仅作构建依赖，设置 `installable: true` 才会生成可安装的设备侧 DEX JAR，再由 `PRODUCT_PACKAGES` 选入镜像、由分区属性（如 `product_specific: true`）决定落点。
3. **设备运行方式：**Android 不能直接把普通 JAR 当 shell 命令执行，需指定实际安装路径为 `CLASSPATH` 并通过 `app_process` 启动主类（如 `CLASSPATH=/product/framework/demo.jar app_process /system/bin com.example.Main`）。

## 第三章 构建验证与编译优化

**Q10: [learning] 修改或新增 Soong 模块后，如何构建、同步到设备并验证生效？**

端到端验证需依次确认“可编译 → 已进产品与分区 → 已同步到设备 → 进程已加载新产物”，不能以单次编译通过代替生效验证。

1. **构建与核对落点：**执行 `m <模块名>` 验证编译，若需进镜像确认已加入 `PRODUCT_PACKAGES`，通过 `$ANDROID_PRODUCT_OUT/module-info.json` 与 `installed-files.txt` 确认目标分区与文件路径。
2. **同步到开发设备：**在支持调试的 `userdebug`/`eng` 设备上执行 `adb root && adb remount`（首次可能需关闭 verity 并重启），再按实际分区执行 `adb sync <分区名>`（如 `system`、`system_ext`、`product`、`vendor`，参数是分区名而非模块名）。
3. **重启与生效确认：**普通 framework Java 服务可用 `adb shell stop && adb shell start` 重启用户空间。修改 APEX、boot 镜像、early-boot 组件或测量冷启动耗时时必须整机重启。
4. **行为无变化排查：**依次核对设备端文件哈希、实际安装分区、ABI/动态库依赖以及 SELinux 拒绝日志。

**Q11: [learning] AutoFDO 与 PGO、Baseline Profile 有何区别，Soong 模块如何接入与验证？**

AutoFDO（Automatic Feedback-Directed Optimization）是在**研发构建期**将真实工作负载的硬件采样 Profile 反馈给 LLVM 编译器，以优化热点内联、基本块布局和分支权重。用户设备运行的是已编译好的产物，不会在手机运行时“自动优化”。

1. **与 PGO、Baseline Profile 对比：**
    1. **对比插桩 PGO（Profile-Guided Optimization）：**AutoFDO 不插入计数器、不改源码，适合接近生产的负载，代价是采样可能丢失或偏斜、地址还原与负载代表性更难保证。
    2. **对比 Baseline Profile：**AutoFDO 作用于 C/C++ 原生二进制与内核（Clang/LLVM，构建期生效），Baseline Profile 指导 ART（Android Runtime）/`dex2oat` 提前编译应用 DEX 热点方法，两者互补、不可互换。
2. **Soong 接入与验证：**在 `Android.bp` 中声明 `afdo: true` 仅打开构建接入（如 Android 13 中 `libhwui`、`libart` 已接入，`build/soong/cc/afdo.go` 通过 `-fprofile-sample-use=%s` 传入 Profile）。是否真正生效需检查构建日志中的 `-fprofile-sample-use=` 参数，并在相同条件下做 A/B 对比（代码段大小、基准性能与稳定性），Perfetto 中不会出现名为 AutoFDO 的专用轨道。
3. **Profile 维护边界：**Profile 必须与目标二进制版本接近（源码与布局变化后需定期刷新），`vmlinux`、内核模块与用户空间库须各自保留未剥离 ELF 并分别生成 Profile，不能复用同一份 `kernel.afdo`。

依据：Android 13 `build/soong/cc/afdo.go`、`frameworks/base/libs/hwui/Android.bp`、`art/runtime/Android.bp`。
