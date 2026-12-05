# aconfig 特性开关（构建期与运行期）

> 统一汇总 aconfig 构建期声明、代码生成与运行期存储。

## 第一章 构建期声明与代码生成

**Q1: [learning] aconfig 是什么，它和以前用 Build.IS_BOARD_* 之类的宏有什么本质不同？**

aconfig 是 Android 特性发布流程使用的开关基础设施，贯穿 flag 声明、构建期代码生成、版本配置和运行期取值。它与 `Build.IS_BOARD_*`、`PRODUCT_*` 等构建期配置的差异是：声明为 `READ_WRITE` 的 aconfig 标志可在运行期覆盖，构建期值则随构建确定。不是所有 aconfig 标志都能运行期修改，`READ_ONLY` 标志不可改。

```text
某一 Android 17 源码快照的 aconfig 声明文件统计：接近 500 个。
该数值随分支和统计范围变化，不是平台能力要求。
```

官方将 aconfig 用于隔离尚未发布或仍需验证的代码路径。选择机制时先判断需求：

1. 若要在测试或发布流程中控制新功能开关，评估 aconfig，并按发布阶段选择 `READ_WRITE` 或 `READ_ONLY`。
2. 若值必须在构建系统运行前可用、需要控制依赖/代码体积，或作用于预编译组件，评估 build flag。
3. 若值只表示构建目标或设备配置，且不需要功能发布流程，不要仅因它是布尔值就改成 aconfig。

所有特性发布 flag 默认 `READ_WRITE` 且 `DISABLED`。具体 release config 可以覆盖状态与权限。

**Q2: [learning] 声明一个 aconfig 标志需要哪几个必填字段，container 与 package 分别管什么？**

声明文件以 `package` 和 `container` 设定声明范围，每个 `flag` 提供 `name`、`namespace`、`description` 和 `bug`。`package` 与 `name` 组合成 flag 唯一键。AOSP 贡献规范要求这些字段按文档给出。自建镜像可按官方说明使用自己的 bug 编号或 `<none>`。

```text
有效 container：system、vendor、system_ext、product、name.of.apex、name.of.apk
```

`package` 的作用是标识 flag 并参与生成访问器。Java 侧设为 `foo.bar` 会生成 `foo.bar.Flags` 类。C++ 访问器位于对应的 `foo::bar` 命名空间。多个声明文件可以向同一 package 贡献标志。`container` 定义一起构建和交付的代码集合。是否允许所属 container 之外访问由导出属性等规则控制，不能把 `container` 本身说成完整的可见性规则。

其余字段按用途区分如下：

1. `is_fixed_read_only`：声明标志固定为只读，不允许运行期改值。
2. `is_exported`：允许访问超出其默认 container 边界的 flag 使用场景，仍须满足构建和代码生成规则。
3. `metadata.purpose`：描述功能开关或 bug 修复用途，供评审、策略或测试流程参考，不会自动改变运行期值或权限。
4. `metadata.storage`：描述运行时值后端选择。运行期读取细节见配套运行时文档。
5. `type`：目标分支支持时描述 flag 值类型。Android 17 AOSP 开始出现布尔与整数类型 schema，但这不代表整数访问器链路已完整支持。

`description` 用于说明 flag 控制的功能或变更。`bug` 用于关联代码贡献或本地跟踪事项。对自建镜像而言，关联项关闭是重新评估 flag 生命周期的信号，不等于 flag 会自动删除。

**Q3: [learning] 构建期生成了什么代码，Java 侧的入口是什么样的？**

构建期由 `aconfig` 工具按语言生成访问器库。Java 侧通常从生成的 `Flags` 类调用静态 getter，具体实现由 codegen 生成的实现类和当前存储后端承接。

```java
// 生成的 Flags.java 是标志检查的主要入口
public static boolean isMyStaticFlagEnabled() { return FlagsImpl.isMyStaticFlagEnabled(); }
```

生成代码和读取 API 会因语言、container、版本及后端而异。不要把某个 Android 版本的 Java 内部类或存储路径写成全部容器通用规则。常见 Soong 模块职责如下：

1. `aconfig_declarations`：通过 `srcs`、`package` 和 `container` 把 `.aconfig` 声明接入构建。
2. `cc_aconfig_library`：生成供 C/C++ 目标链接的 flag 访问器库。
3. `rust_aconfig_library`：生成供 Rust 目标使用的访问器库。
4. Java flag 库：由对应 Soong 模块暴露生成的 `Flags` 类，应用代码调用 accessor，而不是自行解析存储文件。

```text
Android.bp 结构示意，属性值需按模块和目标分区配置：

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

cc_library {
    name: "example_service",
    static_libs: ["libexample_flags"],
    shared_libs: ["server_configurable_flags"],
}
```

示例中的每个构建属性承担不同职责：

1. `name`：Soong 模块标识，依赖方使用这个名字引用模块。
2. `package`：声明所属 package，必须与访问器生成所依据的声明一致。
3. `container`：标记这些声明随哪个代码集合构建和交付，示例设为 `system`。
4. `srcs`：输入声明文件路径，示例用 `flags.aconfig`。省略所需输入会导致声明未参与生成。
5. `aconfig_declarations`：访问器库引用的声明模块名，示例连接 `libexample_flags` 与 `example_flags`。
6. `static_libs`：将生成的 C/C++ 访问器库静态链接进使用方。
7. `shared_libs`：示例列出 `server_configurable_flags` 运行时依赖。目标分区及分支需要哪些依赖应按当前 codegen 和 Soong 规则核实。
8. `vendor_available`、`product_available`：当父目标需要对应变体时，生成库也需满足变体可用规则，否则可能构建失败。未显式设置时取决于模块类型默认值及分支规则。

声明写对但构建找不到生成符号时，先核对输入文件是否被 `srcs` 收录、`package` 是否匹配访问器，以及目标库是否声明了生成库和所需运行时依赖。

**Q4: [learning] 代码生成有几种模板，分别在什么条件下选用？**

Java codegen 的实现取决于只读 getter 优化、是否导出和存储后端。Android 17 AOSP 的选择逻辑可在 `codegen/java.rs` 中追踪。概念上要区分优化模式与实现模板：

1. 只读 getter 优化：开启 `optimize_read_only_getter` 时，符合条件的 getter 可内联为构建期确定的值。这是代码生成优化模式，不是第四种存储后端。
2. 导出实现：`exported` 标志在 Android 17 源码中使用 `FeatureFlagsImpl.exported.java.template`。生成器对该路径可用的后端有限制，不应将这个版本分支外推到所有版本。
3. 遗留 DeviceConfig 实现：非导出标志可在支持的配置中使用 `FeatureFlagsImpl.legacy_flag.internal.java.template` 读取 `DeviceConfig`。读取频率和缓存行为由具体模板决定，应查看目标分支生成代码后再判断性能。
4. aconfig 存储实现：新存储路径使用 `FeatureFlagsImpl.new_storage.java.template` 及容器读取 API。具体 Java 内部类、文件位置和模板名称随版本可能变化。

Android 17 源码删除了独立的 `FeatureFlagsImpl.deviceConfig.java.template`，将相关 legacy 读取逻辑并入 `legacy_flag.internal` 模板。`build/make/tools/aconfig/aconfig/templates/` 在该源码快照中有 13 个模板文件，这个文件数只代表该目录快照。若某标志读取慢，应先确认后端、生成出的 getter、缓存策略与实际调用频率，再决定改后端还是由调用方合理缓存，不能仅凭 metadata 名称断定每次读取都访问 Settings。

**Q5: [learning] 只读标志的优化是怎么做到的，为什么它对包体和性能有影响？**

对满足条件的只读标志，codegen 可生成基于构建期值的 getter。配合 `@AssumeTrueForR8` 和 release 构建中的 R8 优化，未采用的分支可能被移除，减少运行期开销和保留代码。优化充分时，`FeatureFlags`、`FeatureFlagsImpl`、`CustomFeatureFlags` 或 `FakeFeatureFlagsImpl` 等实现类可能不再保留。实际类集合取决于目标模板、优化配置和消费者，不能保证所有构建最终只留下一个 `Flags` 类。

```java
// isOptimizationEnabled() 的方法体由模板字面量决定
// {optimize_read_only_getter}：关闭时为 false，开启时为 true
// @AssumeTrueForR8 让 R8 在 release 构建里假设它返回 true，
// 于是对只读标志的那些 isFlagReadOnlyOptimized 检查可被消除
```

该优化由构建标志 `RELEASE_ACONFIG_OPTIMIZE_READ_ONLY_JAVA` 控制。需要检查其目标分支的声明、默认值和作用范围，不能假设所有产品都开启。只读适合发布版本中已确定的路径。需要运行期切换的标志若被设为只读，运行期修改命令不会改变它的值。

**Q6: [learning] 版本配置（release config）是什么，trunk_staging 与正式发布的区别？**

版本配置是一个目录，包含特定 Android build 的所有标志值文件（启用或禁用哪些特性）。AOSP 自带若干版本配置，位于 `WORKING_DIRECTORY/build/release/aconfig/` 下，例如 `trunk_staging`。

两者的差别主要在标志值和权限配置上：`trunk_staging` 是开发版本配置，主要使用 `READ_WRITE` 标志，让功能可在启用与禁用状态下测试。正式发布配置主要使用 `READ_ONLY` 标志，反映该发布版本采用的功能状态。

官方示例中的 `flag_value` 用 package 和 flag 名定位声明，再用 state 和 permission 指定发布值与运行期权限：

```text
flag_value {
  package: "com.example.android.aconfig.demo.flags"
  name: "my_static_flag"
  state: DISABLED
  permission: READ_WRITE
}
```

1. `package`：必须与声明文件中的 package 一致。
2. `name`：必须与声明中的 flag 名一致。
3. `state`：示例值 `DISABLED` 表示此 release config 默认关闭该 flag，可按目标配置设为 `ENABLED`。
4. `permission`：示例值 `READ_WRITE` 表示运行期允许覆盖，或按发布阶段配置为 `READ_ONLY`。

向 `trunk_staging` 加值时，还要把 package 对应的值文件接入 `Android.bp` 中的 `aconfig_values` 模块。下面结构里的 `name` 是 Soong 模块名，`package` 选择收集哪个 package 的值，`srcs` 选择输入 textproto 文件。模块名和属性写法需符合目标分支的 Soong 定义。

```text
aconfig_values {
  name: "aconfig_values_example",
  package: "com.example.android.aconfig.demo.flags",
  srcs: [ "*_flag_values.textproto" ],
}
```

示例中 `srcs` 的通配符匹配当前目录下的 flag value textproto 文件。若值文件未纳入 `srcs`，构建不会把它作为该模块的输入。

未提供覆盖值时，特性发布 flag 默认是 `DISABLED` 和 `READ_WRITE`。调试“声明后没有启用”时，分别检查是否有值文件、该文件是否在模块 `srcs` 中，以及目标构建实际选择了哪个 release config。AOSP 内置配置由 Google 维护，官方不接受通过贡献修改其特性 flag 值。自建镜像应定义自己的 release config。

**Q7: [learning] 声明里 namespace 字段的约束是什么，自建镜像该怎么处理？**

`namespace` 用于组织 AOSP 贡献的审核命名空间。上游贡献者需与指定的 Google reviewer 协作确定它。维护自建 AOSP 镜像时可自行选择 namespace。

字段约束按官方声明规则理解：

1. `name`：仅含小写字母、下划线和数字，不使用驼峰或连字符。
2. `namespace`：AOSP 贡献使用经审核确定的命名空间。自建镜像可自定。
3. `description`：简要说明被标记的功能或变更。
4. `bug`：关联新代码贡献的 bug。自建镜像可使用自己的跟踪号或 `<none>`。

`name` 会参与生成访问器名称，拼写不符合字符限制会造成声明或生成失败。自建镜像中的 bug 编号是否仍有效需要自行治理，关联事项关闭不会自动清理 flag。

**Q8: [learning] 这套体系跨版本会变吗，迁移时必须重新核对什么？**

会。本文核对的版本节点及变更如下，版本号用于定位行为，不表示每个产品分支同时启用了相关能力。

1. Android 14（API 34）：AOSP 开始引入 aconfig 特性 flag 流程。
2. Android 15（API 35）：AOSP 中 aconfig 流程进一步发展。具体成熟度要按分支功能核对，不作为统一能力承诺。
3. Android 17（API 37）源码快照：flag schema 开始出现 `FLAG_TYPE_BOOLEAN` 与 `FLAG_TYPE_INTEGER` 区分，整数值经 `flag_value.value_int`（proto field 5）及解析结构中的 `parsed_flag`（field 14）传递。完整整数访问器仍须按目标分支核实。
4. Android 17 源码快照：存储格式 v4 增加 `ReadWriteInt64`、`ReadOnlyInt64`、`FixedReadOnlyInt64` 三个存储类型变体，并增加 `FlagValueType` 的 `Boolean` 与 `Int64` 枚举。system 侧 `aconfigd` 实现、legacy DeviceConfig 模板也有变更。逐项核查服务实现、模板路径、文件版本及对应构建门控，而不要只依据旧分支结论。
5. `RELEASE_ACONFIG_ENABLE_INT_FLAG` 与 `RELEASE_ACONFIG_OPTIMIZE_READ_ONLY_JAVA`：这是构建配置项。存在于源码不等于产品构建已启用，默认值和生效条件都须在目标分支确认。

迁移时先核对目标分支是否有声明字段、构建门控、codegen 模板和存储格式支持。Android 17 代码中出现整数 schema，不代表旧版本接受该字段，也不代表使用方已有整数访问器。模板文件名或数量也可能变化。

**Q9: [learning] 一个标志从声明到生效，完整链路经过哪几步，哪一步最容易断？**

端到端链路可拆成八步。每一步都要在目标构建中成立，后续环节不能补偿前面缺失的声明或配置。

1. `.aconfig` 文件声明 package、container 和 flag 字段。
2. `aconfig_declarations` 模块通过 `srcs` 纳入声明，并绑定对应的 `package` 与 `container`。
3. release config 中的 flag value 文件设定 flag 状态和权限。
4. `aconfig_values` 或目标分支对应的值模块通过 `srcs` 收录这些值文件。
5. codegen 按语言生成 Java、C/C++ 或 Rust 访问器库。
6. 消费方 Soong 模块依照语言、container 和链接方式依赖相应访问器及所需运行时库。
7. 构建系统生成并安装目标设备布局所需的 aconfig 存储产物。实际文件名和目标路径由分区、container 与版本决定。
8. 设备启动时运行时服务装载相应存储，访问器再通过对应读取 API 获取有效值。

在 Android 17 的特定源码路径中，服务名可见 `aconfigd-system`，Java 访问实现可见 `AconfigPackageInternal` 或 `PlatformAconfigPackageInternal`。不要据此断言所有 Android 分支都使用相同进程、实现类或设备路径。

值文件缺失或未纳入模块时，flag 可能保留 `DISABLED` 默认值，通常不会造成编译错误。访问器库未生成或未链接时，常会在构建期暴露符号或依赖错误。排查时应按可观察边界逐层核对：目标 release config、生成访问器、链接依赖、设备实际 flag 状态和运行时存储初始化。`aflags list` 只能显示设备工具当前可见的信息，不能单独证明构建输入、代码生成和业务 getter 全部正确。

设备侧加载、取值与 aflags 的诊断边界见 [aconfig 运行时](05-aconfig.md)。

## 第二章 运行期存储与 aflags

**Q10: [learning] aconfig 标志运行时从哪里读取值，purpose 与 storage 分别代表什么？**

运行时读取路径取决于标志生成时选定的存储后端。`purpose` 描述标志的用途，不负责选择后端，也不直接改变运行时的开关逻辑。

1. `storage`：标识值来源。AOSP 存在基于 aconfig 存储文件的路径和遗留的 `DeviceConfig` 路径。前者通过生成代码和运行时读取库访问存储文件。后者由生成代码读取 `DeviceConfig` 中对应 namespace 的值。具体采用哪条路径由构建配置、生成代码和 Android 版本共同决定，不能只凭 flag 声明推断。
2. aconfig 存储：生成的代码读取构建产物中的标志存储文件，并由运行时组件提供对应访问能力。新存储设计避免把每次 flag 查询都变成一次 Settings/`DeviceConfig` 查询。旧实现是否有缓存，取决于具体版本和生成代码，不能概括成所有旧路径都逐次发起无缓存查询。
3. `purpose`：元数据中的用途分类，例如功能开关或 bug 修复开关。它帮助评审者判断关闭开关的风险，并可供策略或测试流程使用。它本身不保证 bug 修复 flag 不会被关闭。`is_fixed_read_only` 等独立属性才表达相应的只读约束，具体声明规则见构建期文档。

排查读值与预期不一致时，先确认实际生成的 flag 后端和默认值，再检查设备侧覆盖值及存储是否已初始化。不要把 `purpose` 当成值来源，也不要把声明中的默认值直接等同于设备当前值。

**Q11: [learning] 设备端 aconfig 存储由谁初始化，Android 17 的文件格式有什么变化？**

设备启动时，`aconfigd` 相关服务负责装载和维护运行时存储。Android 17 引入的 system 版本以 Rust 实现。构建系统先生成存储文件，启动阶段再将相应存储接入设备运行时。

1. 构建产物：`aconfig create-storage` 按容器生成存储数据。Android 17 AOSP 的文件集合包括 `package.map`、`flag.map`、`flag.val` 和 `flag.info`，分别承载包索引、标志索引、标志值及额外标志信息。不要将这组构建产物与设备上运行时使用的映射文件或配置描述文件混为一谈。
2. 初始化：`aconfigd` 读取设备配置并装载对应存储。Android 17 源码中存在 system 侧的 `aconfigd-system` Rust 服务。不同分支可能仍保留旧实现或迁移开关，因此“服务已纯 Rust”只适用于已切换到该版本的分支，不能推广到所有 Android 设备。
3. 文件版本：Android 17 的存储格式版本 4 扩展了 flag 类型信息，以支持整数值相关的类型枚举。只有生产者和读取端都支持相应格式时，才能使用这些新增字段。文件版本不匹配时，不能仅凭枚举已出现就断定设备运行时能够读取整数 flag。
4. 初始化时序：读值发生在服务完成装载之前时，读者可能只看到默认值或读失败，具体表现由访问 API 与版本决定。排查时应同时核对启动阶段、生成文件是否随镜像安装、容器是否匹配及读取端是否支持文件版本，避免把初始化问题误判为 flag 被关闭。

Android 17 的具体服务模块、文件路径和格式以目标分支源码为准。`/metadata/aconfig/` 是某些设备存储布局的一部分，不应被写成所有设备共用的固定路径。

**Q12: [learning] Android 17 的整数型 aconfig flag 处于什么阶段，应用代码能否直接读取？**

整数 flag 的存储和解析基础已经开始建设，但不能据此认为普通应用已能像读取布尔 flag 一样通过生成访问器直接读取整数值。

1. 类型描述：相关 schema 加入了布尔与整数类型区分，存储格式也预留了整数值类型及对应状态。这解决的是协议、解析和存储表达问题。
2. 构建门控：AOSP 源码中出现 `RELEASE_ACONFIG_ENABLE_INT_FLAG` 这一构建门控。该门控是否存在、默认值是什么以及作用范围如何，要以目标分支的 build 配置为准。不能把实验性门控当成所有产品都开启的能力。
3. 代码访问：截至本文依据的 Android 17 AOSP 源码，整数 flag 的普通代码生成访问器链路尚未完整接通。因此，即使声明、解析或存储层支持整数，也不代表 Java/C++ 调用方已有受支持的直接读取接口。
4. 使用判断：产品代码应只依赖目标分支实际生成并受支持的 API。`aflags` 是设备端查看和覆盖工具，不是应用代码访问整数值的替代 API。调试命令能显示某类数据，也不等于运行时业务代码可读取它。

**Q13: [learning] aflags 是什么，如何在设备上查看或修改标志值？**

`aflags` 是 Android 设备端用于列举 aconfig flag 并管理可写覆盖值的命令行工具。Android 17 的 AOSP 实现由系统侧入口转交给 ConfigInfrastructure APEX 中可更新的实现。产品分支和功能开关可能改变实际调用路径。

```bash
adb shell aflags list
adb shell aflags enable <package>.<flag_name>
adb shell aflags disable <package>.<flag_name>
adb shell aflags unset <package>.<flag_name>
```

上述命令的参数含义和效果如下：

1. `adb shell`：通过 ADB 在设备 shell 中执行命令。省略这层时，命令会在主机环境查找，不是设备端调用。
2. `aflags list`：列出设备端可见的 flag 及其状态。它反映设备当前读取到的信息，不等于只显示源码默认值。具体列和状态格式依工具版本而异。
3. `enable <package>.<flag_name>`：将完整限定名对应的可写 flag 覆盖为启用。占位符要替换成实际 package 与 flag 名。尖括号不是要输入的字符。只读 flag 不能通过此命令任意改写。
4. `disable <package>.<flag_name>`：将对应的可写 flag 覆盖为禁用。它与 `enable` 一样作用于设备侧覆盖，不会修改源代码中的默认值或构建产物。
5. `unset <package>.<flag_name>`：清除该 flag 的本地覆盖，使其回到由设备存储和配置决定的有效值。这不等同于强制设为启用或禁用。
6. `-i` 或 `--immediate`：在支持此选项的版本中，要求立即应用覆盖值，而非按默认的暂存/重启生效路径处理。选项只适用于支持它的写入子命令。省略时遵循该版本的默认应用策略。设备实现、flag 类型或服务状态可能限制立即生效，使用前应查看设备上 `aflags <command> --help` 的说明。

Android 17 源码还增加了特定版本中的列表扩展能力，例如以 proto 格式输出以及合并某些 Mainline Beta flag。它们受相应构建能力或 flag 控制，不是所有设备 `aflags list` 都保证提供的通用参数。现场排查应记录设备版本、命令完整输出及是否存在本地覆盖，再与构建默认值对照。

**Q14: [learning] 自建 Android 镜像维护 aconfig flag 时，哪些运行期风险需要纳入流程？**

维护重点是及时清理临时 flag，并在排查记录中区分构建默认值与设备运行期覆盖。`READ_WRITE` flag 的可变性会让同一镜像在不同设备或不同时间呈现不同路径。

1. 清理责任：flag 关联的 bug 或需求跟踪项可能沿用上游编号。自建项目需要把它映射到本地需求，并设置明确的删除条件和责任人。上游任务关闭不会自动清除产品分支中的声明。
2. 运行状态：设备上的可写覆盖可能与代码默认值不同。复现问题时应采集设备版本、flag 完整名称、`aflags list` 输出和最近一次覆盖操作，不能只记录源码默认值。
3. 双路径正确性：功能 flag 在启用和关闭状态都必须满足各自预期。若 flag 切换会改变共享状态或触发副作用，反复切换还要验证状态收敛、重复执行和回滚行为。例如项目中的 `setClickFastWithRebound` 在 `thunk_staging` 上可被反复开关时，必须确认两侧逻辑及切换副作用都安全。这是该项目的维护案例，不是 AOSP 对 flag 的通用保证。
4. 生命周期治理：每个临时可写 flag 都应记录用途、默认值、目标分支、运行期修改方式、清理责任人与移除条件。特性全量或上游合入后，要确认是否应转为只读、删除 flag，或继续保留并说明理由。

这些流程约束解决的是自建镜像的配置漂移与遗留开关问题，不属于 aconfig 运行时协议本身。源码声明及构建配置细节仍由配套的构建期文档说明。
