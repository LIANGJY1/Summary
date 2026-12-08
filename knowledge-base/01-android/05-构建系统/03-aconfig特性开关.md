# aconfig 特性开关（构建期与运行期）

> Android aconfig 特性开关体系：声明字段、Soong 代码生成与只读优化、release config、端到端链路、运行时存储与 `aconfigd`、`aflags` 调试、跨版本演进与自建镜像治理。

## 第一章 构建期声明、代码生成与版本配置

**Q1: [learning] aconfig 是什么，与构建期宏或 build flag 有何本质区别？**

aconfig 是 Android 14 起引入的特性发布开关基础设施，贯穿声明、构建期代码生成、版本配置与运行期读取。核心差异在于：声明为 `READ_WRITE` 的 aconfig 标志**可在运行期动态覆盖**，而 `Build.IS_BOARD_*`、`PRODUCT_*` 等构建期宏在编译后即固定（`READ_ONLY` 的 aconfig 标志同样不可在运行期修改）。

按场景选型：

1. **特性发布与灰度验证：**选用 aconfig，开发测试期用 `READ_WRITE`，正式发布收敛为 `READ_ONLY`。
2. **构建前裁剪或控制依赖体积：**选用 build flag（决定编译输入、依赖关系或预编译组件开关）。
3. **纯硬件或目标配置：**沿用原有设备/产品配置变量，不要仅因它是布尔值就改造成 aconfig。

特性发布 flag 默认为 `READ_WRITE` 且 `DISABLED`，由具体的 release config 覆盖状态与权限。

**Q2: [learning] 声明一个 aconfig 标志需要哪些字段，package、container 和 namespace 分别管什么？**

`.aconfig` 文件在顶层定义 `package` 与 `container`，每个 `flag` 必填 `name`、`namespace`、`description` 和 `bug`，其中 `package` 与 `name` 组合构成全局唯一键。

1. **核心作用域字段：**
    1. `package`：标识 flag 归属并决定生成访问器的命名空间（如 `foo.bar` 生成 Java 的 `foo.bar.Flags` 与 C++ 的 `foo::bar`），多个文件可向同一 `package` 贡献标志。
    2. `container`：标识随哪个代码集合一起构建与交付（如 `system`、`vendor`、`system_ext`、`product`、指定 APEX 或 APK）。跨 container 访问还受导出规则约束。
    3. `namespace`：用于组织 AOSP 贡献的审核命名空间，自建镜像可自定义。
2. **命名与元数据字段：**
    1. `name`：仅允许小写字母、下划线与数字（不用驼峰或连字符），参与生成访问器方法名。
    2. `description` 与 `bug`：说明用途并关联跟踪单号（自建镜像可填本地单号或 `<none>`，单号关闭不会自动删除 flag）。
3. **常用扩展属性：**
    1. `is_fixed_read_only`：固定为只读，禁止运行期改值。
    2. `is_exported`：允许在默认 `container` 边界外访问（需满足构建导出规则）。
    3. `metadata.purpose` 与 `metadata.storage`：分别标注用途分类（功能开关/bug 修复）与运行时后端提示。

**Q3: [learning] aconfig 构建期如何接入 Soong 并生成各语言访问器？**

构建期由 `aconfig` 工具根据 `.aconfig` 声明生成语言对应的访问器库，业务代码统一调用生成的 getter（如 Java 的 `Flags.isMyFlagEnabled()`），不自行解析底层存储文件。

```bp
aconfig_declarations {
    name: "example_flags",
    package: "com.example.flags",
    container: "system",
    srcs: ["flags.aconfig"],
}

cc_aconfig_library {
    name: "libexample_flags",
    aconfig_declarations: "example_flags",
}
```

1. **声明接入：**`aconfig_declarations` 通过 `srcs` 收录 `.aconfig` 文件，并绑定 `package` 与 `container`。
2. **语言访问器模块：**C/C++ 使用 `cc_aconfig_library`，Rust 使用 `rust_aconfig_library`，Java 使用对应 Java aconfig 库模块暴露 `Flags` 类。
3. **消费方链接与变体：**消费模块将访问器加入依赖（如 C/C++ 的 `static_libs` 及分支要求的运行时 `shared_libs`）。若消费方属于 `vendor` 或 `product` 变体，生成库需配置 `vendor_available` 或 `product_available`。

构建报找不到生成符号时，依次核对 `srcs` 是否收录声明文件、`package` 是否匹配以及消费方是否声明了访问器与运行时依赖。

**Q4: [learning] aconfig 代码生成模板有哪些，只读标志优化如何减小包体并提升性能？**

Java codegen 的实现取决于“是否导出”、“选用的存储后端”以及“是否开启只读 getter 优化”。

1. **三类实现模板（以 Android 17 codegen/java.rs 为例）：**
    1. **导出路径：**`exported` 标志使用 `FeatureFlagsImpl.exported.java.template`。
    2. **aconfig 新存储路径：**使用 `FeatureFlagsImpl.new_storage.java.template` 与容器读取 API。
    3. **遗留 DeviceConfig 路径：**使用 `FeatureFlagsImpl.legacy_flag.internal.java.template`（Android 17 已将旧 `deviceConfig` 模板合并至此）。
2. **只读标志优化机制：**当构建开关 `RELEASE_ACONFIG_OPTIMIZE_READ_ONLY_JAVA` 开启时，符合条件的只读标志会生成返回构建期常量的 getter，并结合 `@AssumeTrueForR8` 提示 R8 在 release 构建中内联常量并裁剪未命中分支与冗余实现类，从而减小 DEX 体积并消除运行期查表开销。
3. **使用边界：**只读优化仅适用于发布态已确定不再切换的标志。设为只读后，运行期命令无法再覆盖其值。

**Q5: [learning] aconfig 的 release config 是什么，trunk_staging 与正式发布有何区别？**

release config 是位于 `build/release/aconfig/` 下的一组标志值配置目录，用来决定某个构建版本中各 flag 的默认开关状态（`ENABLED`/`DISABLED`）和运行期权限（`READ_WRITE`/`READ_ONLY`）。

1. **trunk_staging 与正式发布的区别：**`trunk_staging` 面向开发集成，主要采用 `READ_WRITE` 以便在启/禁两种状态下测试。正式发布配置主要收敛为 `READ_ONLY`，锁定该版本采用的功能集。
2. **配置方式：**在 `*_flag_values.textproto` 中按 `package` 和 `name` 设定 `state` 与 `permission`，再通过 `Android.bp` 的 `aconfig_values` 模块（`package`、`srcs`）将值文件接入构建。
3. **排障与自建边界：**未提供值文件或未纳入 `aconfig_values.srcs` 时，flag 静默保持 `DISABLED` 而不会编译报错。AOSP 内置配置由 Google 维护，自建镜像应定义独立的 release config。

**Q6: [learning] 一个 aconfig 标志从声明到运行生效经过哪几步，如何逐层排查？**

端到端链路共 8 步，任一环缺失都会导致 flag 不生效或构建失败：

1. **声明：**在 `.aconfig` 写入 `package`、`container` 与 `flag` 字段。
2. **注册声明：**用 `aconfig_declarations` 通过 `srcs` 收录声明文件。
3. **配置值：**在目标 release config 的 textproto 中设定 `state` 与 `permission`。
4. **注册值文件：**用 `aconfig_values` 收录对应 textproto。
5. **代码生成：**codegen 生成 Java、C/C++ 或 Rust 访问器库。
6. **模块依赖：**消费方在 `Android.bp` 依赖访问器库与所需运行时库。
7. **生成存储产物：**构建系统按分区/container 打包 aconfig 存储文件进镜像。
8. **设备装载与读取：**开机时 `aconfigd` 装载存储，业务代码经访问器读取生效值。

排查分工：访问器缺失通常在构建期报错，值文件遗漏或选错 release config 则常表现为静默 `DISABLED`。现场定位应依次核对 release config、生成代码、镜像内存储文件以及设备端 `aflags list` 输出。

## 第二章 运行期存储、aflags 与版本治理

**Q7: [learning] aconfig 标志运行时从哪里读取值，storage 与 purpose 有何区别？**

运行时读取路径由构建选定的存储后端决定，`purpose` 仅作元数据分类，不决定值来源，也不改变开关行为。

1. **storage（值后端）：**AOSP 存在新式 aconfig 存储文件路径与遗留 `DeviceConfig` 路径。新存储由构建生成只读存储文件并由运行时读取库访问，避免每次查询都走 Settings/`DeviceConfig` 跨进程调用。实际走哪条路径以分支配置和生成代码为准。
2. **purpose（用途元数据）：**标注 flag 属于功能开关还是 bug 修复，用于评审风险和流程治理，本身不会阻止标志被关闭。强约束只读须使用 `is_fixed_read_only`。

读值与预期不符时，应核对实际生成的后端、存储初始化状态与设备本地覆盖值，不要把源码默认值当成运行态值。

**Q8: [learning] 设备端 aconfig 存储如何生成与初始化？**

构建期由 `aconfig create-storage` 按容器生成二进制存储产物，设备启动期由 `aconfigd` 相关服务负责装载和维护运行时视图。

1. **构建产物集合：**以 Android 17 AOSP 为例，每个容器生成 `package.map`（包索引）、`flag.map`（标志索引）、`flag.val`（标志值）和 `flag.info`（附加信息）。
2. **启动装载：**开机时 `aconfigd` 读取镜像与持久化目录配置并装载存储（Android 17 源码已引入 Rust 实现的 `aconfigd-system`，不同分支仍可能有迁移差异）。
3. **初始化时序边界：**若业务代码在 `aconfigd` 完成装载前读取标志，可能读到默认值或失败。排查时需同时核对启动阶段、镜像是否包含存储文件、container 是否匹配以及生产端与读取端的文件版本是否一致。

**Q9: [learning] aflags 是什么，如何在设备上查看或修改标志值？**

`aflags` 是设备端列举 aconfig flag 及管理可写覆盖值的命令行工具（Android 17 中系统入口转发至 ConfigInfrastructure APEX 实现）。

```bash
adb shell aflags list
adb shell aflags enable <package>.<flag_name>
adb shell aflags disable <package>.<flag_name>
adb shell aflags unset <package>.<flag_name>
```

1. **list：**列出设备当前可见的 flag 及其生效状态（包含本地覆盖，不等同于源码默认值）。
2. **enable / disable：**将指定完整限定名的可写（`READ_WRITE`）flag 在设备侧覆盖为启用或禁用，不修改源码或镜像默认值，对 `READ_ONLY` 标志无效。
3. **unset：**清除本地覆盖，恢复由镜像存储与系统配置决定的生效值。
4. **立即生效选项：**Android 17 的 `aflags` 默认要求重启后生效；支持 `-i`/`--immediate` 的 enable/disable/unset 命令可要求立即应用覆盖。旧分支的参数与默认行为以设备端 `aflags <子命令> --help` 为准。

**Q10: [learning] aconfig 跨版本演进（Android 14–17）与整数型 flag 支持现状是什么？**

aconfig 的 schema、模板与存储格式随 Android 版本快速演进，跨分支迁移不可照搬旧版假设。

1. **版本演进节点：**
    1. **Android 14（API 34）：**AOSP 引入 aconfig 特性发布基础设施。
    2. **Android 15（API 35）：**持续完善新存储与工具链，具体能力按目标分支核对。
    3. **Android 17（API 37）源码快照：**存储格式升级至 v4，新增 `ReadWriteInt64`、`ReadOnlyInt64`、`FixedReadOnlyInt64` 类型与 `FlagValueType` 枚举，同时将 system 侧 `aconfigd` 演进为 Rust 实现并合并 legacy DeviceConfig 模板。
2. **整数型 flag 现状：**Android 17 源码快照已出现整数型 schema/存储类型和 `RELEASE_ACONFIG_ENABLE_INT_FLAG` 门控。它们是否能从业务模块声明、经 Soong 生成并由目标语言访问器读取，取决于目标分支完整工具链；不能仅凭 schema、存储格式或 `aflags` 可见性推断业务 API 已可用。

**Q11: [learning] 自建 Android 镜像维护 aconfig flag 时，有哪些运行期治理风险？**

`READ_WRITE` 标志会让同一份镜像在不同设备上走向不同代码路径，自建镜像需建立独立于上游的生命周期治理流程：

1. **清理责任落位：**将上游或临时跟踪号映射到本地需求，明确移除条件与责任人。上游 bug 关闭不会自动清理本地分支中的声明。
2. **现场复现记录：**问题复现必须记录设备版本、完整 flag 名、`aflags list` 输出及最近覆盖操作，避免把本地覆盖误判为镜像默认行为。
3. **双路径与切换安全：**功能 flag 在启用、禁用两条路径上均需通过验证，若涉及共享状态或副作用，还需验证反复切换与回滚时的状态收敛。
4. **及时收敛：**特性全量发布后及时转为 `READ_ONLY` 或删除临时开关，防止长期配置漂移。
