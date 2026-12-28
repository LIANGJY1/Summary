# 第 2 章　Soong

[上一章](00-构建体系.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-产品配置.md)

## 第1节　模块声明

**Q1: [done] [tags:Soong] AAOS 构建中的 Soong 和 Soong 模块分别是什么？**

Soong 是 Android 的构建系统。Soong 模块是在 Android.bp 中声明的构建单元。 模块告诉 Soong 要用哪些文件构建什么，Soong 生成规则，再由 Ninja 执行编译。

例如，目录中有一个 C++ 程序 `main.cpp`，在同一目录的 `Android.bp` 中声明：

```bp
cc_binary {
    name: "car_demo",
    srcs: ["main.cpp"],
}
```

上面整个 `cc_binary { ... }` 声明就是一个 **Soong 模块**，`car_demo` 是它的模块名。各部分分别表示：

1. cc_binary 是模块类型，表示构建 C/C++ 可执行文件。
2. name 指定模块名 `car_demo`，供构建系统和其他模块引用，普通具名模块不能省略。
3. srcs 指定同目录下的 `main.cpp`，省略后本例将缺少程序入口。

选好 AAOS 构建目标后，执行 `m car_demo`，Soong 根据模块声明生成规则，Ninja 执行编译，得到名为 `car_demo` 的可执行文件。**构建成功不等于进入产品镜像**：是否随产品交付，还要看产品配置和安装规则。

**Q2: [learning] 主机工具和设备程序如何分开构建？**

先确定程序在哪里执行。在 Android 13 的 Soong 中，`cc_binary_host` 用来构建运行在构建主机上的工具，普通 `cc_binary` 默认面向设备。两端即使处理器架构相同，运行库和装载环境也可能不同。

例如配置检查器在构建期间读取配置，设备服务在开机时读取同一份配置。可以共享解析源码，分别声明主机检查器和设备服务。运行检查器的规则必须依赖主机工具，产品安装清单则应核对设备服务。

沿 `build/soong/cc/binary.go` 的模块注册和工厂函数核对类型，再用 `file` 加实际输出路径检查程序格式与架构。架构相同还需对照链接命令、解释器和目标系统库。

**Q3: [learning] Android.bp 如何表达条件配置？**

`Android.mk` 基于 GNU Make，支持过程式条件判断与延迟变量展开。`Android.bp` 是声明式配置，不支持 `if/ifdef`，条件差异交给模块属性或 Go 构建逻辑处理。

1. **Make 变量与条件**：`=` 是递归展开赋值，`:=` 是立即展开赋值，`+=` 追加。用 `$(NAME)` 引用变量，并可用 `ifeq`、`ifndef` 等条件分支。
2. **Android.bp 变量与模块**：顶层变量用 `=` 定义且只能首次赋值，`+=` 只能在变量首次被引用前追加。引用时直接写变量名，不使用 Make 的 `$(NAME)`。模块采用 `模块类型 { 键: 值, }` 声明，例如 `cc_binary { name: "demo", srcs: ["main.cpp"], }`。
3. **Android.bp 条件处理**：不写流程控制语句，按架构、平台或产品开关变化时使用 `arch`、`target`、`defaults` 或 `soong_config_variables`，复杂逻辑由 Soong 的 Go 代码实现。

## 第2节　模块查找与可见性

**Q4: [learning] Soong 如何查找模块并限制依赖？**

包确定模块所在的源码范围，命名空间决定按名称能找到哪个模块，可见性决定找到后是否允许依赖。三者可以有不同的边界。

例如 `device/demo` 定义了 `soong_namespace`，其下 `display/Android.bp` 声明 `libpanel`，中间没有更近的命名空间。该模块属于 display 目录对应的包，完整模块名是 `//device/demo:libpanel`。

省略命名空间时，名称解析还受调用方所在命名空间及导入关系影响。改用完整名称可以检验查找范围，不能绕过 `visibility`。若报缺少架构或分区变体，说明还要检查[目标变体](01-Soong.md)。

依据为 Android 13 `build/soong/README.md` 与 `android/namespace.go` 的 ModuleFromName。

**Q5: [learning] 同名模块为何在 Make 侧冲突？**

Soong 可以在不同命名空间中区分同名模块。Make 侧没有相同的限定机制，把两套定义同时导出可能产生重复目标。

假设供应商甲和乙都声明了 `libpanel`。在每个车型的最终 `PRODUCT_SOONG_NAMESPACES` 中检查实际导出的命名空间。未导出时，Make 可能找不到模块。两者都导出时，检查生成规则中是否存在同名目标。

若车型只需其中一个实现，收窄该产品的导出集合。若同一产品确实需要两套实现，还应分别核对模块名、输出文件名和安装路径。依据为 Android 13 `build/soong/README.md` 的 Make 互操作说明。

## 第3节　变体与安装

**Q6: [learning] 同一个模块为什么会编译多次？**

Soong 会根据目标环境、处理器架构、链接方式等条件为同一模块生成不同的构建变体。每个消费者需要与自身条件匹配的那一份输出。

例如设备上同时有 32 位和 64 位进程依赖同一原生库。若该库支持并被请求构建两种架构，编译命令中的目标架构和输出目录会不同。只看模块名会把它们误认成重复编译。

核对 `out/soong/.intermediates/` 下的变体目录以及实际编译、链接命令。若消费者请求的架构没有对应输出，先查模块支持范围和依赖条件。

**Q7: [learning] 声明 Soong 模块就会入镜吗？**

仅声明模块不能保证入镜。模块还需要可安装的目标变体，并由产品直接选中或通过其他模块的安装依赖引入。

1. **新增构建目标**：把新源码或预编译文件纳入构建图时，在对应目录的 `Android.bp` 声明模块（源码用 `cc_*`/`java_*`/`android_app`，预编译用 `cc_prebuilt_*`/`java_import`/`prebuilt_etc`）。
2. **调整已有目标**：需要增减源码、依赖、编译选项或分区属性时修改现有模块定义。仅改产物文件名优先使用 `stem`，避免复制整份模块。
3. **控制产品交付**：先查 `PRODUCT_PACKAGES`，再查替换关系、位数和必需模块。Android 13 的 `build/make/core/main.mk` 在 product-installed-files 中展开选择，再把模块转换成安装文件。

## 第4节　原生程序与库

**Q8: [learning] 原生库的链接方式如何影响安装？**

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

1. **头文件导出**：库模块通过 `export_include_dirs` 暴露公开头文件目录，依赖方无需手动硬编码头文件路径。
2. **静态与共享差异**：`static_libs` 在链接期将代码并入消费者，设备端无需单独存放 `.a`。`shared_libs` 依赖运行期加载 `.so`。
3. **安装闭包与 PRODUCT_PACKAGES**：入口可执行文件加入 `PRODUCT_PACKAGES` 后，其通过 `shared_libs` 声明的共享库通常会自动随安装闭包进入镜像，一般无需重复列入 `PRODUCT_PACKAGES`。若库被跨分区隔离、裁剪或未正确声明依赖，仍需通过 `installed-files.txt` 核实镜像内是否存在。

**Q9: [learning] servicemanager 如何找到 Binder 头文件？**

servicemanager 依赖 libbinder，后者向使用者导出公共头文件目录。沿下面的声明检查头文件库、重新导出与实际依赖三者是否连通。

```bp
// frameworks/native/libs/binder/Android.bp（摘录）
cc_library_headers {
    name: "libbinder_headers",
    export_include_dirs: ["include"],
}

cc_library {
    name: "libbinder",
    header_libs: ["libbinder_headers"],
    export_header_lib_headers: ["libbinder_headers"],
}
```

1. **声明公开目录**：`libbinder_headers` 通过 `export_include_dirs: ["include"]` 暴露当前目录下的 `include`。
2. **自用与透传分离**：`libbinder` 用 `header_libs` 供自身编译，再用 `export_header_lib_headers` 将其透传给下游。若省略后者，消费方无法从这条依赖获得头文件目录。只有其他路径也未提供该目录时，编译器才会报找不到头文件。
3. **消费方自动生效**：`servicemanager` 在 `shared_libs` 声明 `"libbinder"` 后，Soong 自动追加 `-I` 参数，使 `#include <binder/ProcessState.h>` 命中 `frameworks/native/libs/binder/include/binder/ProcessState.h`。

依据：Android 13 `frameworks/native/libs/binder/Android.bp`、`frameworks/native/cmds/servicemanager/Android.bp`。

头文件可见只解决声明。遇到 `undefined reference`，再核对实际链接命令与该变体的动态导出表。只依赖 `libbinder_headers` 不会自动引入 `ProcessState::initWithDriver` 的实现。

**Q10: [learning] Soong 如何接入预编译的原生模块？**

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

1. **运行时兼容**：不能将宿主机 Linux 二进制直接导入 Android。宿主机程序通常依赖 glibc，而 Android 使用 Bionic，即使同架构也无法运行。有源码时应优先用 `cc_binary`/`cc_library_shared` 重编。
2. **架构与命名对齐**：`arch`（或 `target`）分支必须指向仓库中对应 ABI 的真实文件，模块名 `name` 供 Soong 依赖引用，`stem` 控制最终安装文件名，避免与同名源码库重名冲突。
3. **谨慎关闭校验**：`check_elf_files: false` 会跳过 ELF 的 ABI、依赖与符号版本检查，不能解决运行时库缺失或 ABI 不兼容问题。

**Q11: [learning] Native 服务如何随附 rc 文件？**

在可执行模块上用 `init_rc` 关联服务声明，让安装规则同时处理二者。产品选包使用模块名，init 启动进程使用设备上的可执行文件路径。

假设同目录已有实现入口的 `main.cpp` 和服务声明 `vehicle_statusd.rc`。以下是 Android 13 系统分区示例的完整模块声明。启动脚本见 [init 配置](../04-系统启动/03-init配置.md) Q18。

```bp
cc_binary {
    name: "vehicle_statusd",
    srcs: ["main.cpp"],
    init_rc: ["vehicle_statusd.rc"],
}
```

1. `name` 供产品选包。这里未指定 `stem`，可执行文件沿用模块名。
2. `srcs` 指定编译输入。示例假设入口只需默认依赖，实际使用 Binder 时还要声明所用后端的库。
3. `init_rc` 指定随模块安装的脚本。省略后，这条规则不会替服务安装脚本。

在目标产品的 Make 文件中加入 `PRODUCT_PACKAGES += vehicle_statusd`。按本例普通 system 安装布局，核对镜像里的 `/system/bin/vehicle_statusd` 和 `/system/etc/init/vehicle_statusd.rc`，再对照脚本里的绝对路径。两份文件齐全仍需验证执行域和启动条件。

依据为 Android 13 的 `build/soong/android/androidmk.go` 和 `build/make/core/base_rules.mk` 中的 `LOCAL_FULL_INIT_RC` 与 `my_init_rc_pairs`。

## 第5节　应用与预编译模块

**Q12: [learning] Java 源码和预编译件各用哪种模块？**

按产物形态和输入来源选择 Java/Android 模块类型，并区分“构建期依赖”与“设备侧安装运行”：

1. **模块类型选型**：
    1. 需要 Manifest、Android 资源并安装为应用：源码用 `android_app`，已有 APK 用 `android_app_import`。
    2. 供应用合并代码、资源与 Manifest 的 Android 库：源码用 `android_library`，已有 AAR 用 `android_library_import`。
    3. 纯 Java 依赖库：源码用 `java_library`，已有 JAR 用 `java_import`（消费者通过 `static_libs` 或 `libs` 引用其 `name`，而非 `.jar` 文件名）。
2. **可执行设备侧 JAR**：`java_library` 默认仅作构建依赖，设置 `installable: true` 才会生成可安装的设备侧 DEX JAR，再由 `PRODUCT_PACKAGES` 选入镜像、由分区属性（如 `product_specific: true`）决定落点。
3. **设备运行方式**：Android 不能直接把普通 JAR 当 shell 命令执行，需指定实际安装路径为 `CLASSPATH` 并通过 `app_process` 启动主类（如 `CLASSPATH=/product/framework/demo.jar app_process /system/bin com.example.Main`）。

**Q13: [learning] android_app 的依赖、签名和分区怎么配？**

用依赖属性说明代码由谁提供，用证书配置确定签名身份，用分区属性决定安装位置。编译时能调用某个接口，运行时仍要通过权限检查。

1. **源码与资源**：`srcs` 选择 Java 和接口定义文件。`aidl.local_include_dirs` 相对模块目录，`aidl.include_dirs` 相对源码根目录，两者只提供导入搜索路径。非默认清单与资源目录分别用 `manifest` 与 `resource_dirs` 指定。
2. **Java 依赖**：`libs` 提供编译依赖，例如运行时由系统提供的 `android.car`。`static_libs` 将依赖实现并入应用，含资源的库还要检查最终资源与清单。
3. **原生库**：`jni_libs` 声明原生库依赖。Android 13 的 `build/soong/java/app.go` 用 `shouldEmbedJnis` 决定是否打入 APK，再用 `useEmbeddedNativeLibs` 决定是否按未压缩方式嵌入。普通平台应用将 `use_embedded_native_libs` 设为 `true` 时会打包这些库，最低接口级别达到 23 时可采用未压缩方式。省略时还要检查独立构建和强制打包条件。
4. **接口与签名**：`sdk_version` 选择编译接口。使用私有平台接口时按平台构建要求设置 `platform_apis: true` 并省略 `sdk_version`。`certificate` 选择签名证书，按发布身份和升级兼容要求配置。
5. **特权与分区**：例如 `system_ext_specific: true` 选择 system_ext，`privileged: true` 选择特权应用目录。需要特权权限许可清单时，确保 XML 随应用进入同一分区的 `etc/permissions`，可用 `required` 带入对应配置模块。

验收时分别核对最终 APK、分区内的文件和目标用户下实际授予的权限。若只在发布版失败，再区分 `optimize.enabled` 控制的代码优化和 `dex_preopt.enabled` 控制的构建期预编译。

## 第6节　启动程序的编译过程

**Q14: [learning] m init 会构建哪些模块？**

按 Android 13 的 system/core/init/Android.bp，依赖主线是 init → init_second_stage → libinit。每段关系由不同属性表达。

1. **目标关联**：init 是 phony 目标，通过 required 关联 init_second_stage，自身不编译源码。
2. **链接关系**：init_second_stage 编译 main.cpp，通过 static_libs 链接 libinit。安装时将文件命名为 init，并创建 ueventd 符号链接。
3. **源码来源**：libinit 的 srcs 拼接 init_common_sources 和 init_device_sources，generated_sources 再引入生成源码。源码列表是变量，不能单独作为模块构建。
4. **继承配置**：继续检查 init_defaults 和 selinux_policy_version，确认公共编译选项与目标变体的增删项。

**Q15: [learning] [tags:Android.bp] init 如何复用和选择编译参数？**

Android 13 的 system/core/init/Android.bp 用 defaults 复用配置，通过 product_variables 和 soong_config_variables 选择不同编译参数。

1. **定义类型**：libinit_cc_defaults 包装 cc_defaults，仅向 ANDROID 命名空间的指定布尔变量开放 cflags。定义类型本身不会产生二进制。
2. **复用配置**：init_defaults 集中维护警告、安全检查、宏和依赖。消费模块需要在 defaults 中引用该实例才会继承。
3. **构建变体**：debuggable 分支允许首阶段控制台，eng 分支启用零超时关机宏。先用 -U 撤销旧宏，再用 -D 设置新值，改变的是编译结果。
4. **产品开关**：PRODUCT_INSTALL_DEBUG_POLICY_TO_SYSTEM_EXT 为真时，将对应宏从默认的 0 改为 1，未命中该分支时保留默认值。
5. **安装条件**：另一组 init_first_stage_defaults 控制是否安装首阶段程序。系统作为根目录或以 recovery 启动等配置可关闭安装，避免覆盖既有入口。

**Q16: [learning] 两阶段 init 如何分别构建？**

Android 13 的 system/core/init/Android.bp 分别声明 init_first_stage 和 init_second_stage。两者都通过 stem 使用文件名 init，链接方式和安装位置不同。

1. **首阶段**：首阶段程序在系统库可用前就要运行，因而采用静态链接，并清空默认系统共享库列表。允许安装时，ramdisk 与 install_in_root 将它放到初始内存盘根目录。
2. **第二阶段**：main.cpp 提供入口，静态链接 libinit 获得服务管理等实现。普通系统变体安装到系统分区，配套 init.rc 与设备事件配置。
3. **恢复环境**：recovery_available 允许构建恢复变体，target.recovery 调整宏和依赖，改用恢复环境的脚本及文件系统工具。是否生成变体与是否装进目标镜像需分别确认。

**Q17: [learning] init 测试与主机校验器如何复用源码？**

Android 13 的 system/core/init/Android.bp 将设备测试链接到 libinit，主机校验器则复用解析代码并生成内建命令校验表，无需在主机执行设备动作。

1. **设备测试**：CtsInitTestCases 继承 init_defaults 并链接 libinit，在支持的目标上构建带不同后缀的 32 位和 64 位测试。init_benchmarks 用于性能测量。
2. **生成校验表**：generated_stub_builtin_function_map 运行 host_builtin_map.py，读取 builtins.cpp 和 check_builtins.cpp，生成命令与检查函数的映射头文件。
3. **主机消费**：init_host_defaults 通过 generated_headers 引入映射表和 Android 身份标识头文件。host_init_verifier 组合通用源码与主机校验源码，只检查支持的配置约束。

## 第7节　编译与链接诊断

**Q18: [learning] Soong 报 missing variant 怎么查？**

Soong 在构建图里找不到满足依赖条件的目标版本，此时编译器还没开始搜索头文件。先对照报错里的请求变体和可选变体，找到第一处不同。

例如车载 vendor 服务请求 Android、arm64、vendor、shared 版本，而库只有 core 版本。先判断分区边界是否允许依赖。适合跨分区共享的库再核对 `vendor_available` 和传递依赖，平台私有实现应考虑稳定接口。若差异是 static 与 shared，检查依赖类型和模块定义。

验证时重建消费者，查看 `out/soong/.intermediates` 下所选变体，再查最终 ELF 的 `NEEDED`。运行期的命名空间可见性还需独立验证。

**Q19: [learning] 如何查单个 C++ 文件的编译参数？**

用 Soong 生成的编译数据库查看该翻译单元的真实配置。先选定产品，在源码根目录执行 `SOONG_GEN_COMPDB=1 SOONG_GEN_COMPDB_DEBUG=1 m nothing`，检查 `out/soong/development/ide/compdb/compile_commands.json`。

搜索 `frameworks/native/libs/binder/ProcessState.cpp`，核对工作目录、目标架构、宏、头文件目录与生成头。若数据库只保留一种配置，按实际目标的 Ninja 命令复核，避免把 host 参数套到设备端。

数据库能帮助 clangd 在声明与实现间跳转，不能证明库已被链接或打入产品。依据为 Android 13 `build/soong/docs/compdb.md`。

**Q20: [learning] Soong 如何接入和验证 AutoFDO？**

AutoFDO（Automatic Feedback-Directed Optimization）是在**研发构建期**将真实工作负载的硬件采样 Profile 反馈给 LLVM 编译器，以优化热点内联、基本块布局和分支权重。用户设备运行的是已编译好的产物，不会在手机运行时“自动优化”。

1. **与 PGO、Baseline Profile 对比**：
    1. **对比插桩 PGO（Profile-Guided Optimization）**：AutoFDO 不插入计数器、不改源码，适合接近生产的负载，代价是采样可能丢失或偏斜、地址还原与负载代表性更难保证。
    2. **对比 Baseline Profile**：AutoFDO 作用于 C/C++ 原生二进制与内核（Clang/LLVM，构建期生效），Baseline Profile 指导 ART（Android Runtime）/`dex2oat` 提前编译应用 DEX 热点方法，两者互补、不可互换。
2. **Soong 接入与验证**：在 `Android.bp` 中声明 `afdo: true` 仅打开构建接入（如 Android 13 中 `libhwui`、`libart` 已接入，`build/soong/cc/afdo.go` 通过 `-fprofile-sample-use=%s` 传入 Profile）。是否真正生效需检查构建日志中的 `-fprofile-sample-use=` 参数，并在相同条件下做 A/B 对比（代码段大小、基准性能与稳定性），Perfetto 中不会出现名为 AutoFDO 的专用轨道。
3. **Profile 维护边界**：Profile 必须与目标二进制版本接近（源码与布局变化后需定期刷新），`vmlinux`、内核模块与用户空间库须各自保留未剥离 ELF 并分别生成 Profile，不能复用同一份 `kernel.afdo`。

依据：Android 13 `build/soong/cc/afdo.go`、`frameworks/base/libs/hwui/Android.bp`、`art/runtime/Android.bp`。
