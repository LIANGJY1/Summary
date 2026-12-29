# 读懂 libbinder 的 Android.bp：Soong 语法与全文件逐块拆解

[返回 Binder 总目录](../README.md) · [上一篇：01 从 servicemanager 到 binder_open](<01-从servicemanager到binder_open.md>)

本篇精读的源文件是 [frameworks/native/libs/binder/Android.bp](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp>)（429 行，共 18 个模块定义块）。下文写 `Lxx` 都指这份文件的行号，例如 L69 即 [Android.bp#L69](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp#L69>)。`cc_library`、`srcs`、`shared_libs` 等最基础的入门概念在 [01 篇 §3.2](<01-从servicemanager到binder_open.md>) 已讲过，本篇不再重复，专门解决**语法细节和剩下所有看不懂的属性**。

## 阅读路线

| 想解决的问题 | 看哪节 | 本文件对应行号 |
|---|---|---|
| 文件里一共有几种写法，为什么有的带引号有的不带 | 一、二 | 全文骨架、L63、L133 |
| 某个块编译出来到底是什么（.so / .a / 可执行 / 不产文件） | 三 | 全部模块类型（§11.1 有全文件 18 块总表） |
| 同一个模块在 Android、vendor、主机上为什么不一样 | 四（target） | L51、L131–157 |
| 头文件属性为什么要把同一个名字写两遍、路径相对谁 | 五（头文件与链接） | L26、L33–44、L86、L193–200 |
| 一份属性怎么复用到好几个模块上 | 六（cc_defaults） | L235–282 |
| 编译宏、AIDL、可见性、APEX 限制在哪控制 | 七～十 | L128、L159–232、L279–356 |
| 拿到一份陌生的 Android.bp，60 秒怎么读 | 十一、十二 | 全文件速查表＋验证命令＋排雷清单 |

---

## 一、先认骨架：除注释外，全文件只有四种语法

Android.bp 由 **Soong** 读取，语言是 Starlark 的子集（Blueprint 语法）。它没有 Makefile 的 `ifeq` 条件和函数调用，绝大部分内容是**声明式配置**。去掉注释后，L1–429 里只有下面四种写法：

### 1.1 模块块：`模块类型 { 属性 }`

占全文件约 95%，例如 L69 起：

```bp
cc_library {
    name: "libbinder",
    version_script: "libbinder.map",
    srcs: [
        "Binder.cpp",
        ":libbinder_aidl",
    ],
    vndk: {
        enabled: true,
    },
}
```

语法规则只有五条，全是硬规矩：

| 语法点 | 规则 | 易错提醒 |
|---|---|---|
| 注释 | 只认 `//`（L1–13 许可证头、L58 说明都是 `//`） | **没有 `#` 注释**；`#` 是 Makefile 和 Python 的写法，写在 `.bp` 里会解析失败 |
| 赋值符 | 属性用**冒号** `name: "..."` | 只有顶层变量用等号 `=`（见 1.3），混用直接报错 |
| 字符串 | 双引号 `"..."` | 不支持单引号 |
| 列表与逗号 | 方括号 `[...]`，**每项后面都要跟逗号**，最后一项也不例外 | 例如 L128 `":libbinder_aidl",` 的尾逗号不能省 |
| 嵌套对象 | 属性值也可以是一个 `{ ... }` 块 | 如 `vndk: { enabled: true }`、`target: { android: { ... } }` |

### 1.2 `package` 块（L15–22）：给本目录所有模块塞默认值

```bp
package {
    default_applicable_licenses: ["frameworks_native_license"],
}
```

`package` **不是模块、不产出任何文件**。它里面的属性会作为默认值注入到本目录定义的每一个模块上。这里的 `default_applicable_licenses` 让本目录所有库/可执行文件默认适用 `frameworks_native_license` 声明的 Apache-2.0 许可证（L16–20 注释说明了来源）。

### 1.3 顶层列表变量与 `=` 赋值（L63–67）：不带引号的变量引用

L63 写了一个不在 `{}` 块里的赋值：

```bp
libbinder_device_interface_sources = [
    "IPermissionController.cpp",
    "PermissionCache.cpp",
    "PermissionController.cpp",
]
```

- **这不是模块**：没有类型名、没有 `{}`，只是给三个文件路径起了一个列表别名。
- 引用它时**不加双引号**，见 L133 `srcs: libbinder_device_interface_sources,`。
- **对比记忆**：`srcs: "Binder.cpp"`（或列表里 `"Binder.cpp"`）带引号是文件路径；`srcs: libbinder_device_interface_sources` 不带引号是变量列表。
- 为什么要抽成变量？因为 L133（Android 目标加进来）和 L141（vendor 目标用 `exclude_srcs` 排除掉）都要引用**同一份列表**。如果各写各的字面量，以后增删一个文件就要改两处、容易漏改。这种顶层变量**只能赋值字符串、字符串列表或另一变量引用**，不能写条件分支或函数逻辑。

---

## 二、最关键的一课：冒号 `:` 和引号决定一个字符串是什么

初学者看 L128、L403、L46 最容易晕的地方，就是这些冒号开头、斜杠开头的字符串。它们分属于两类完全不同的属性，规则不同。

### 2.1 `srcs`（路径类属性）：`:` 是“模块引用”开关，不是“本目录”限定

在 Soong 源码里，`srcs` 字段的类型标签是 `android:"path"`（见 [library.go](</home/liang/Project/AAOS13/build/soong/cc/library.go#L148>)）。Soong 的 `path_deps` 会扫描所有带这个标签的属性，用 `SrcIsModuleWithTag()` 判断一个字符串是不是模块引用（见 [path_properties.go](</home/liang/Project/AAOS13/build/soong/android/path_properties.go#L31>) 与 [module.go:3365](</home/liang/Project/AAOS13/build/soong/android/module.go#L3365>)）：

| `srcs` 里的写法 | 被当成什么 | 本文件实例与真实指向 |
|---|---|---|
| `"Binder.cpp"`（无 `:` 前缀） | **文件路径**：相对当前 Android.bp 所在目录 | L99 → 编译 `frameworks/native/libs/binder/Binder.cpp` |
| `"aidl/android/os/IServiceManager.aidl"`（无 `:`） | **文件路径**：也是相对当前目录 | L288–292（在 filegroup 内） |
| `":libbinder_aidl"`（有 `:`） | **模块引用**：去掉 `:` 后按模块 `name` 查找（当前 Soong 命名空间内） | L128、L324 → 指向 L285 定义的 `filegroup { name: "libbinder_aidl" ... }`，其文件被并入 `srcs` |
| `":activity_manager_procstate_aidl"`（有 `:`） | **同样是模块引用**：不是本目录文件，甚至不必在本目录！ | L403 → 实际定义在 [frameworks/base/core/java/Android.bp#L286](</home/liang/Project/AAOS13/frameworks/base/core/java/Android.bp#L286>)，按 `name` 找到模块后，把它生成的源码/输出文件加进 `srcs` |

**L403 这个例子直接推翻“冒号限定同目录”的直觉**：它写在 `frameworks/native/libs/binder/Android.bp` 里，指向的模块却在 `frameworks/base/core/java/Android.bp`。原因是 Soong 处理 `srcs` 中的 `:name` 时，传给依赖解析器的是去掉冒号的模块名 `name`（见 [path_properties.go 的 SrcIsModuleWithTag 处理](</home/liang/Project/AAOS13/build/soong/android/path_properties.go#L59>)），按模块 `name` 在 Soong 命名空间内查找，而不是在本地目录找同名文件。官方文档写作 Bazel 风格的“`:local_name` 表示本包、`//dir:name` 表示别的包”，在 `srcs` 这个属性上记住实践规则即可：**带 `:` 就是找 `name` 等于后面这段字符串的模块，找到它的产物（或 filegroup 文件列表）当作源码加入编译。**

被引用的模块可以是两种角色：
- `filegroup`：只是文件路径打包（L128 → L285 的 5 个 `.aidl` 文件被并进 `libbinder` 的源码）。
- 源码生成器模块（如 `aidl_interface`、`genrule`）：把它们**生成好的源码文件**加进当前 `srcs`（L403 的 `activity_manager_procstate_aidl` 属于这一类）。

### 2.2 依赖类属性（`shared_libs`、`header_libs`、`defaults`）：直接写 `name`，永不加冒号

`libbinder` 想链接别的库时，写法是（L183–196）：

```bp
shared_libs: [
    "liblog",
    "libcutils",
],
header_libs: [
    "libbinder_headers",
],
```

注意这里写的是 `"liblog"` 而不是 `":liblog"`。原因：

- `shared_libs` 这类属性的类型**本来就是“模块名列表”**，Soong 默认其中每个字符串就是另一个模块的 `name`，跟写不写 `:` 无关。
- 你在 `"libbinder"` 前面多打一个冒号写成 `":libbinder"`，Soong 会去找一个 `name` 就叫 `":libbinder"` 的模块——找不到，报错。

### 2.3 依赖与可见性里的标签（`//`、`__subpackages__`）

少数地方确实会出现 `//`，例如 L45 和 L354：

- `"//apex_available:platform"`（L46）：`apex_available` 的取值约定为“允许进入的 APEX 模块名或 `//apex_available:platform` 特殊标签”，后者表示允许打进平台（platform）私有的 APEX。
- `":__subpackages__"`（L280）与 `"//packages/modules/Virtualization:__subpackages__"`（L354）：只出现在 `visibility` 属性里，这是可见性专用标签，意思分别是**“仅本目录及子目录可见”**与**“仅指定目录及子目录可见”**，详见 §10.2。

**一句话速记**：在 `srcs` 里看到 `:` 开头，脑子里立刻翻译成“把那个模块产出的文件放进源码列表”；在其他属性里看到字符串，先按“它是模块名（`name`）还是文件路径”来判断。

---

## 三、模块类型：第一眼决定产物是什么

拿到任何一个 `{ ... }` 块，先看开头那个词。本文件出现了 9 种模块关键字（外加 `package`），按产出物分成六类：

| 关键字 | 行号与 `name` | 构建后产出什么 | 放在哪里引用它 |
|---|---|---|---|
| `cc_library` | L69 `libbinder`；L334 `libbinder_rpc_unstable`；L371 等三个外迁接口库 | **默认同时产共享库 `.so` 和静态库 `.a`**（可被 `static.enabled` / `shared.enabled` 关闭某一种） | `shared_libs`（链 `.so`）或 `static_libs`（链 `.a`） |
| `cc_library_headers` | L24 `libbinder_headers` | **不产库文件**。只提供头文件搜索路径（`-I`）与头文件依赖 | 只能放 `header_libs` / `export_header_lib_headers` |
| `cc_library_shared` | L270 `libbinder_tls` | **只产共享库 `.so`** | 只能放 `shared_libs`（放进 `static_libs` 会报类型不匹配） |
| `cc_library_static` | L276 `libbinder_tls_static` | **只产静态库 `.a`** | 只能放 `static_libs` |
| `cc_defaults` | L235、L246 | **零产物**。纯属性模板 | 只能放 `defaults: [...]`，**绝不能放进 `shared_libs`** |
| `filegroup` | L285 `libbinder_aidl`；L358 `libbinder_rpc_unstable_header` | **零产物、零编译**。只是文件路径集合 | 在 `srcs` 里用 `:名字` 引用（见 §2.1） |
| `aidl_interface` | L297 `packagemanager_aidl`；L320 `libbinder_aidl_test_stub` | 按 `backend` 生成多种语言的绑定库，形成一组子模块（如 C++ 后端模块名 `<name>-cpp`） | 用 `<name>-cpp` 等子模块名放进 `shared_libs`；若被直接引用进 `srcs`，则取它生成的源文件（见 §2.1 L403 例） |
| `cc_binary` | L416 `servicedispatcher` | 可执行程序 | 不链入库，由 `PRODUCT_PACKAGES` 等打包进系统镜像（或 `required` 引用） |

### 3.1 `cc_library` 的双形态：`static.enabled: false` 意味着什么

L69 `libbinder` 的类型是 `cc_library`，按理说既产 `libbinder.so` 又产 `libbinder.a`。但看 L131–139 的 `target.android` 块：

```bp
android: {
    srcs: libbinder_device_interface_sources,

    // NOT static to keep the wire protocol unfrozen
    static: {
        enabled: false,
    },
},
```

- 在 Android 设备目标下，`static.enabled: false` **把静态库关掉了**，只产共享库 `libbinder.so`。
- L135 注释给出了原因：**NOT static to keep the wire protocol unfrozen**（不要静态库，以保持线协议不冻结）。如果允许各模块把 `libbinder` 静态链进自己的 `.so` 或可执行文件，每个模块内部都会固化一份当时版本的 Binder 实现与序列化逻辑，跨进程双方代码版本不一致时反而更容易出现线协议（wire protocol）行为分裂；统一链接系统里的共享 `libbinder.so` 才能保持 Binder 传输实现只有一份权威来源。
- 对比 L91–93 的另一段注释（讲 `apex_available` 为什么只允许 platform）：逻辑一脉相承——`libbinder` 不承诺稳定线协议，所以既不让第三方 APEX 各自打一份，也不鼓励静态多份副本，跨 APEX 边界应使用有稳定承诺的 `libbinder_ndk`。

### 3.2 非 C++ 模块名的产物对应关系

- `cc_library` 的 `name` 是 `libbinder`：产出的文件叫 `libbinder.so` / `libbinder.a`，但**别人引用它写 `"libbinder"`**，不写 `.so`。
- `cc_binary` 的 `name` 是 `servicedispatcher`（L417）：产出的可执行文件名就是 `servicedispatcher`。

---

## 四、`target` 块：一份定义，多种平台/形态的不同配置

这是本文件最值得学透的语法。普通属性对整个模块生效，`target` 里的子块**只对指定变体（variant）生效**。

### 4.1 三组最容易混淆的“开关对”

| 顶层布尔开关（总闸门） | `target` 子块（细化规则） | 区别 |
|---|---|---|
| `host_supported: true`（L81） | `target.host { ... }`（L146） | 前者决定**允不允许编主机（Linux/macOS 电脑）变体**；后者规定**所有主机变体通用什么属性**（`target.host` 对 Linux 和 macOS 主机都生效） |
| `vendor_available: true`（L75） | `target.vendor { ... }`（L140） | 前者决定**允不允许编 vendor 分区变体**；后者规定 **vendor 变体额外加/减什么属性** |
| （Android OS 目标默认存在） | `target.android { ... }`（L132） | **按 OS 匹配**：只要目标 OS 是 Android（`CompileOS == Android`）就生效——不只 system 分区，vendor、product、recovery 这些 Android 镜像分区变体的 OS 也是 Android，都会命中它！ |
| 特定分区或系统 | `target.recovery { ... }`（L152）、`target.darwin { ... }`（L51、L143） | `recovery` 只在 Recovery 恢复镜像变体生效（`ctx.inRecovery()`）；`darwin` 是 **macOS 这个 OS 本身**（优先级高于同级的 `target.host`，排在它后面合并） |

**L75 与 L141 连起来读的妙处**：

```text
vendor_available: true          → 允许编译 vendor 版 libbinder（没有它根本不会给 vendor 编译，见 L74 // for vndbinder）
target.vendor.exclude_srcs      → 在 vendor 分区变体里，把特定源文件列表从最终 srcs 中减掉
```

### 4.2 `target` 的三层来源与合并规则（读懂本文件的钥匙）

为什么 `libbinder` 偏偏要用 `exclude_srcs` 而不是让 vendor 另写一份 `srcs`？把 `target` 拆开看它的三层来源（以下全部在 Soong 源码核实）：

| 层 | 包含的子块 | 何时命中 | 合并方式 |
|---|---|---|---|
| 第一层：通用属性 | 顶层所有直接属性 | 所有启用的变体 | 基准值 |
| 第二层：OS / 主机轴（`setArchProperties` 合并进模块属性，[arch.go:1140–1235](</home/liang/Project/AAOS13/build/soong/android/arch.go#L1140>)） | `target.host`（所有主机）、`target.linux`、`target.bionic`、**`target.android`（所有 Android OS 目标）**、`target.darwin`、`target.android64`/`android32` 等 | 按 **OS / Host 类别**匹配，与 vendor/recovery 分区无关；`target.host` 先合并，`target.darwin` 这类具体 OS 后合并（可覆盖前者） | 列表属性默认追加（`mergePropertyStruct` 用 `proptools.ExtendMatchingProperties`）；标量/布尔指针如 `enabled` 由后者覆盖前者 |
| 第三层：镜像分区变体层（Soong 在生成变体时调用 `SetImageVariation` → `squashVendorSrcs`/`squashRecoverySrcs` 等，[image.go:636–700](</home/liang/Project/AAOS13/build/soong/cc/image.go#L636>)） | `target.vendor`、`target.product`、`target.recovery`、`target.vendor_ramdisk` 等 | 按分区条件 `ctx.inVendor()`、`ctx.inProduct()`、`ctx.inRecovery()` 命中，彼此互斥 | `srcs` 追加进 `Srcs`，`exclude_srcs` 追加进 `Exclude_srcs`（`image.go:638–643`）；链接依赖同样追加与排除 |

随后真正决定编译哪些源文件的是 `PathsForModuleSrcExcludes`（[paths.go:432](</home/liang/Project/AAOS13/build/soong/android/paths.go#L432>) 注释原文）：

> `PathsForModuleSrcExcludes` returns a Paths{} containing the resolved references in `paths`, **minus those listed in `excludes`**.

即 **`Exclude_srcs` 是最后统一做减法的差集**，跟 `srcs` 列表拼接先后无关——只要某个文件出现在最终的 `Exclude_srcs` 里，就算之前被加进 `Srcs` 三次，也照样被剔除！

于是本文件三层套在一起的设计意图就非常清晰了：

1. **第二层（`target.android`）做“Android 系统共性”**：凡是跑在 Android OS 上的 libbinder（无论进 system、vendor 还是 recovery），都加上那 3 个权限接口源文件（L133），并且**统一关掉静态库 `.a`**（`static.enabled: false`，L137，`Static` 属性带 `arch_variant` 标签，会被合进所有 Android OS 变体）。
2. **第三层（`target.vendor`）做“vendor 特殊裁剪”**：vendor 变体虽然也被 `target.android` 加了那 3 个源文件，但 L141 用同一个顶层变量名写进 `exclude_srcs`，统一差集减除时**精准把这 3 个文件减掉**（呼应 L58–61 注释：这些接口只放 system android，不进 vendor）。
3. **`target.recovery` 做“Recovery 特有点名裁剪”**：L153 只排 `libandroid_runtime_vm_headers`（Recovery 无 Android Java Runtime；且 `linker.go:355–357` 同时从 `HeaderLibs` 和再导出列表里移除）。它没有写 `target.recovery.exclude_srcs`，所以 3 个权限源文件在 recovery 下**保留**。
4. **主机走另一条路（`os.Class == Host`）**：根本不命中 `target.android`，改由 `target.host`（L147）追加主机专用源文件；`static.enabled` 没被关，所以主机版产 `.a`；`target.darwin`（L144）再对 macOS 特地点 `enabled: false` 整个关掉。

### 4.3 `libbinder` 在各变体下的真实结果矩阵（按上述源码规则推导）

公共 `srcs` 指 L98–129 的 30 项（29 个 `.cpp` 路径＋末尾 1 个模块引用 `":libbinder_aidl"`）。外层公共属性不在下表重复列出。

| 变体 | 命中的 `target` 子块（合并顺序） | 最终源文件结果 | 静态库 `.a` | 头文件/其他差异 |
|---|---|---|---|---|
| **system/core Android** | `target.android` | 公共 30 项＋3 个权限接口 `.cpp` | **不产**（L137 关掉） | 正常用 `libbinder_headers` 与 `libandroid_runtime_vm_headers` |
| **vendor（vndbinder）** | `target.android` → 分区层 `target.vendor` | `target.android` 加的 3 个 `.cpp` 被 `exclude_srcs` 统一差集扣掉 → **仅公共 30 项** | **也不产**（同样命中 `target.android` 的 `static.enabled: false`） | 正常保留头文件依赖 |
| **product 分区**（若构建） | `target.android`（本文件未写 `target.product`） | 公共 30 项＋3 个权限接口 `.cpp`（无 product 裁剪） | **不产** | 同 core Android |
| **recovery** | `target.android` → 分区层 `target.recovery` | 公共 30 项＋3 个权限接口 `.cpp`（`target.recovery` 未写 `exclude_srcs`） | **不产**（同命中 `target.android`） | `exclude_header_libs` 排除 `libandroid_runtime_vm_headers` |
| **Linux 主机** | `target.host` | 公共 30 项＋`ServiceManagerHost.cpp`＋`UtilsHost.cpp`（L148–149） | **产**（未命中 `target.android`） | 保留全部 `header_libs` |
| **macOS 主机（darwin）** | `target.host` → `target.darwin` | 不编译 | 不产 | `target.darwin.enabled: false`（L144）使该变体整体禁用 |

**`enabled` 类型的两个层级要分清**：顶层 `enabled: false`（如 `target.darwin.enabled`）是**整个模块变体不生成**；而 `static: { enabled: false }` 是 `static` 子对象里的开关，**只关静态库形态**，共享库照常编译。两者层级不同，效果天差地别。

### 4.4 `target` 块能放哪些属性

凡是标量或列表属性（`srcs`、`cflags`、`enabled`、`header_libs`、`static`、`shared` 等）都能放进 `target.<变体>`；而且 `target` 块里还能继续嵌套属性对象（如 L136 的 `static: { enabled: false }`）。反过来，**`name` 不能放进 `target` 改**——同一个模块在不同变体下的 `name` 是同一个。

---

## 五、头文件与链接依赖：为什么同一个名字要写两遍

这是本文件最容易被读漏逻辑的地方。把 L24–44、L193–200、L250–259 放在一起看就通了。

### 5.1 三组头文件属性：相对谁、给谁用

Soong 对三个 include 路径属性的官方说明（[compiler.go](</home/liang/Project/AAOS13/build/soong/cc/compiler.go#L80>)、[library.go](</home/liang/Project/AAOS13/build/soong/cc/library.go#L192>)）写得很清楚：

| 属性 | 路径相对谁 | 谁受益 | 本文件实例 |
|---|---|---|---|
| `include_dirs` | **源码树根目录**（`PathsForSource`） | **仅本模块**自己编译时加 `-I`，不导出 | L86 `"bionic/libc/kernel/android/uapi/"` → 拼成 `<树根>/bionic/libc/...`，不是本目录下的 bionic！ |
| `export_include_dirs` | **当前 Android.bp 所在目录**（模块目录） | **本模块＋所有链接/依赖本模块的模块**都加 `-I` | L26 `"include"` → 实际是 `frameworks/native/libs/binder/include` |
| `local_include_dirs`（本文件未用） | 当前 Android.bp 所在目录 | **仅本模块** | 见 compiler.go:85 注释 "relative to the Blueprints file" |

**L26 的一个隐藏福利**：`export_include_dirs` 的官方注释明确写着——`Directories listed in export_include_dirs do not need to be listed in local_include_dirs`（写在 `export_include_dirs` 里的目录，本模块自己也会加进 include 路径，不用再写一遍 `local_include_dirs`）。所以 `libbinder_headers` 只有一行 `export_include_dirs: ["include"]`（L26）就够了，本模块和外部使用者都能 `#include <binder/Parcel.h>`。

### 5.2 `header_libs` 与 `export_header_lib_headers` 为什么要配对写两遍

看 L33–44：

```bp
header_libs: [
    "libbase_headers",
    ...
],
export_header_lib_headers: [
    "libbase_headers",
    ...
],
```

两个属性的差别：

| 属性 | 作用范围 | 不导出的后果 |
|---|---|---|
| `header_libs` | 把指定 `cc_library_headers` 模块的头文件目录加进**当前模块**的编译参数 | 不导出：链接你的下游模块拿不到这些头文件搜索路径，若下游 `#include` 了你的头文件里引用的 `android-base/...`，下游会报头文件找不到 |
| `export_header_lib_headers` | 把你已经在 `header_libs` 里的某些模块，**再导出给所有依赖你的模块** | 下游自动获得这些头文件搜索路径，不用自己手写 `header_libs` |

**为什么必须写两遍、不能合并成一个属性？** Soong 源码里写死了规则（[linker.go:81](</home/liang/Project/AAOS13/build/soong/cc/linker.go#L81>)）：

> `Export_header_lib_headers`：list of header libraries to re-export include directories from. **Entries must be present in `header_libs`.**

翻译成人话：`export_header_lib_headers` 是“从 `header_libs` 清单里挑一部分转发出去”，**先声明我自己要用（`header_libs`），再声明哪些转发给别人（`export_header_lib_headers`）**。所以你会看到 L39–44 的四项与 L33–38 完全相同；而 L193–196 有两项、L198–200 只挑了 `libbinder_headers` 一项导出——意思是：

- `libbinder` 编译时要用 `libbinder_headers` 和 `libandroid_runtime_vm_headers`（L193–196）；
- 下游链接 `libbinder` 时，只需要传 `libbinder_headers` 的头路径（L198–200），`libandroid_runtime_vm_headers` 是内部实现细节、不外传（这也呼应了 recovery 变体 L153 把它排除掉）。

### 5.3 `export_shared_lib_headers`：同一条规则用在动态库上

L257 的写法：

```bp
export_shared_lib_headers: [
    "libssl",
],
```

官方说明（[linker.go:73](</home/liang/Project/AAOS13/build/soong/cc/linker.go#L73>)）同样要求：**Entries must be present in `shared_libs`**。

`libssl` 在哪里？在 `libbinder_tls_defaults` 继承的 `libbinder_tls_shared_deps`（L235–244）里：`shared_libs` 已经列了 `libbinder`、`libcrypto`、`liblog`、`libssl`、`libutils`。因为 `libssl` 在合并后的 `shared_libs` 中，这里再写 `export_shared_lib_headers: ["libssl"]` 就是**把 `libssl` 的头文件目录导出给下游**，让包含 TLS 头文件的下游源码能编译通过。

### 5.4 链接三兄弟与符号表：`shared_libs`、`static_libs`、`stubs`

| 属性 | 链接阶段干什么 | 运行期表现 | 本文件实例 |
|---|---|---|---|
| `shared_libs` | 链接 `.so` 并记录依赖 | ELF 里多出 `DT_NEEDED` 条目，运行时动态加载器加载它 | `libbinder` 链 `liblog`、`libcutils`、`libutils`（L183–187） |
| `static_libs` | 把静态库 `.o` 合并进当前库/可执行文件 | **不产生 `DT_NEEDED`**，符号直接嵌进本产物 | `libbinder` 链 `libbase`（L189–191），所以 libbinder.so 内嵌了 `libbase` 的对象代码 |
| `header_libs` | 只给头文件路径 | **完全不参与链接** | `libbinder_headers`（L193） |

补充两个特殊链接控制属性：

1. **`version_script: "libbinder.map"`（L72）**：给链接器传 `--version-script` 脚本。看本仓库实际的 [libbinder.map](</home/liang/Project/AAOS13/frameworks/native/libs/binder/libbinder.map>)，内容只有四行：

    ```ld
    LIBBINDER {
      global:
        *;
    };
    ```

    **不要凭 `version_script` 这个名字猜成“只导出部分隐藏符号”**：当前文件是 `*;`，即把全部符号都标上 `LIBBINDER` 版本标签导出（首行 `# TODO` 注释写着“Populate with correct list of ABI symbols”，说明精确收敛导出列表是未完成事项）。构建出来用 `objdump -T libbinder.so` 能看到符号后面带 `(LIBBINDER)` 版本后缀，这就是它的作用。
2. **`stubs: { symbol_file: "libbinder_rpc_unstable.map.txt" }`（L347–349）**：官方注释是“Generate stubs to make this library accessible to APEXes”。意思是额外生成一个**桩共享库（stub）**专供 APEX 模块在**编译/链接期**使用；`symbol_file`（`library.go:66` 注释为 "the list of symbols that are exported for stubs variant"）指定桩库暴露哪些符号。对照 L346 注释 `// enumerate stable entry points, for apex use`：APEX 里的 Virtualization 模块编译时只允许链到 `.map.txt` 里枚举的这几个稳定入口，而不是 `libbinder_rpc_unstable` 的全部内部符号。配合 L353–355 的 `visibility` 限定，实现“只给 Virtualization 用、只暴露指定入口”双重收口。

---

## 六、`cc_defaults`：属性模板怎么搭积木

L235–282 连续定义了四个块，只有把它们连起来看才懂为什么这么写：

```text
cc_defaults { name: "libbinder_tls_shared_deps" }          L235 只声明 5 个 shared_libs
        ▲ 被 defaults 继承
cc_defaults { name: "libbinder_tls_defaults", defaults: ["libbinder_tls_shared_deps"], ... }  L246 加头文件导出、srcs、static_libs
        ▲ 被 defaults 继承
        ├─ cc_library_shared { name: "libbinder_tls", defaults: ["libbinder_tls_defaults"] }         L270 只 3 行就出共享库
        └─ cc_library_static { name: "libbinder_tls_static", defaults: ["libbinder_tls_defaults"],   L276 复用同一套 srcs/头文件
                               visibility: [":__subpackages__"] }                                    另产静态库给本目录测试用
```

三个要点：

1. **`cc_defaults` 本身不编译任何 `.cpp`**。你可以给它写 `srcs`、`cflags`、`shared_libs`——它只是把这些配置存起来，等真正的模块用 `defaults: ["..."]` 引用时再合并进去。
2. **`defaults: [...]` 按列表顺序合并属性**。例如 `libbinder_tls_defaults` 先通过 `defaults` 拿到 `libbinder_tls_shared_deps` 的 5 个 `shared_libs`，再叠加上自己写的 `header_libs`、`srcs` 等。合并规则与 `target` 块一致：列表拼接，标量后写的覆盖先写的。
3. **为什么不能把 `libbinder_tls_defaults` 放进 `shared_libs`**：它不是库，没有 `.so` 文件，放进 `shared_libs` 会报 `module "..." variant ... not a shared library`。同一个源码列表想同时出 `.so` 和 `.a` 用于测试（L275 注释 `// For testing`），最干净的办法就是抽成 `cc_defaults` 共享配置。

`libbinder_tls_defaults` 里还有两个值得认识的导出写法：

- `export_include_dirs: ["include_tls"]`（L260）：把 `include_tls` 目录导出给下游（该目录下放的是 `binder_rpc_tls` 等头文件）。
- `static_libs: ["libbase"]`（L261）＋ `srcs`（L264）：只要引用这个 defaults 的模块（无论是 `libbinder_tls` 还是 `libbinder_tls_static`），都会自动编译 `RpcTransportTls.cpp` 和 `RpcTlsUtils.cpp` 并静态链接 `libbase`。

---

## 七、`product_variables` 与 `cflags`：从构建配置找到源码里的宏

### 7.1 `cflags`（L163–172）：所有变体都加的编译参数

`cflags` 里的每一项最终变成 clang++ 命令行参数。本文件这组分两类：

- **编译告警开关**（L164–169）：`-Wall`、`-Wextra`、`-Werror`（警告当错误处理）、`-Wextra-semi`、`-Wzero-as-null-pointer-constant`、`-Wreorder-init-list`。读到 `-Werror` 就知道：这个库改代码只要引出一个警告就编不过。
- **两个 `-D` 宏定义**（L170–171）——这是最值得连到 C++ 源码看的例子：

| `-D` 宏 | 作用 | 源码对应位置 |
|---|---|---|
| `-DANDROID_BASE_UNIQUE_FD_DISABLE_IMPLICIT_CONVERSION` | 关闭 `unique_fd` 向裸 `int` fd 的隐式转换，强制显式 `.get()` 或 `release()`，防止误关闭 fd | `system/core/libbase/include/android-base/unique_fd.h` |
| `-DANDROID_UTILS_REF_BASE_DISABLE_IMPLICIT_CONSTRUCTION` | 关闭 `sp<T>` 从裸指针隐式构造 `sp` 的便利写法，避免临时对象生命周期误用 | [RefBase.h#L415](</home/liang/Project/AAOS13/system/core/libutils/include/utils/RefBase.h#L415>)（`#if defined(...)` 包住隐式构造函数） |

**读法**：以后看到 `cflags` 里 `-DXXX_DISABLE_...` 宏，直接拿宏名去代码库里 `grep`，就能找到它改变了哪些类的默认行为。

### 7.2 `product_variables`（L173–181）：按产品配置动态加宏

普通 `cflags` 写死，所有产品都一样；`product_variables` 则是“产品配置变量满足条件时才生效的属性块”：

```bp
product_variables: {
    binder32bit: {
        cflags: ["-DBINDER_IPC_32BIT=1"],
    },
    debuggable: {
        cflags: ["-DBINDER_RPC_DEV_SERVERS"],
    },
},
```

- `debuggable`：对应 Soong 内置产品变量 `ProductVariables.Debuggable`。它不是直接读 `PRODUCT_DEBUGGABLE`，而是在 `build/make/core/soong_config.mk:46` 里计算的：

    ```makefile
    $(call add_json_bool, Debuggable, $(filter userdebug eng,$(TARGET_BUILD_VARIANT)))
    ```

    即 **`TARGET_BUILD_VARIANT` 为 `userdebug` 或 `eng` 时开启，`user` 固件关闭**（与 [variable.go:107](</home/liang/Project/AAOS13/build/soong/android/variable.go#L107>) 官方注释 "true for eng and userdebug builds" 一致）。开启时 libbinder 多编译一个 `-DBINDER_RPC_DEV_SERVERS`。
  - 去源码验证：[Binder.cpp#L52](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Binder.cpp#L52>) 里写着 `#ifdef BINDER_RPC_DEV_SERVERS` → `constexpr const bool kEnableRpcDevServers = true;`（开启调试 RPC 服务端能力）。
- `binder32bit`：同样是 Soong 内置 `ProductVariables` 字段 `Binder32bit`（[variable.go:88](</home/liang/Project/AAOS13/build/soong/android/variable.go#L88>)），在 `build/make/core/soong_config.mk:131` 由 Make 变量 `$(BINDER32BIT)` 传入（BoardConfig 里可设 `BINDER32BIT := true`）。开启时编译参数多 `-DBINDER_IPC_32BIT=1`。
  - 去源码验证：[include/binder/Parcel.h#L36](</home/liang/Project/AAOS13/frameworks/native/libs/binder/include/binder/Parcel.h#L36>) 中 `#ifdef BINDER_IPC_32BIT` 切换 32 位 Binder 线协议布局（兼容开了 `CONFIG_ANDROID_BINDER_IPC_32BIT` 内核的老 32 位 ABI 设备，测试配置见 `tests/Android.bp:45`）。

**通用读法**：`product_variables` 里 `cflags` 等子属性允许按产品变量名（`ProductVariables` 结构体的 JSON 键名，见 `build/soong/android/variable.go` 中的 `ProductVariables` struct）写开关块；想知道某个产品变量对应哪个 Makefile 变量，去 `build/make/core/soong_config.mk` 查 `add_json_bool`/`add_json_str` 行最快。想验证当前构建命令里有没有某个 `-D` 宏，最准的办法是看 ninja 实际生成的编译命令（见 §11.3）。

---

## 八、`aidl` 块与 `aidl_interface`：AIDL 的三种集成方式

本文件把 Soong 中三种处理 `.aidl` 的方式全用上了，正好对比：

| 方式 | 本文件位置 | 干什么 | 产出 |
|---|---|---|---|
| 方式一：`cc_library` 的 `srcs` 里引用 AIDL `filegroup` + `aidl` 块 | L128 `":libbinder_aidl"`＋L159 `aidl` 块 | 把 `.aidl` 文件交给 AIDL 编译器生成 C++ 代码，直接编进当前库 | `.o` 直接属于 `libbinder.so`，不生成独立库 |
| 方式二：纯 `filegroup` 打包 `.aidl` | L285 `libbinder_aidl` | 只把 5 个 `.aidl` 路径打成一个可复用标签 | 本身不编译任何东西 |
| 方式三：独立 `aidl_interface` 模块 | L297 `packagemanager_aidl`、L320 `libbinder_aidl_test_stub` | 把一组接口定义成独立可版本管理/可生成多语言绑定的接口模块 | 按 `backend` 生成 `<name>-cpp`、`<name>-rust` 等子库 |

### 8.1 方式一：`aidl: { export_aidl_headers: true }`（L159–161）

`cc_library` 里的 `aidl` 子块专门配置 AIDL 编译。`export_aidl_headers: true` 的官方说明只有一句（[library.go:48](</home/liang/Project/AAOS13/build/soong/cc/library.go#L48>)）：`export headers generated from .aidl sources`。

意思是：`.aidl` 编译后会生成对应的 `.h` 头文件（例如 `IServiceManager.aidl` 生成 `IServiceManager.h`），`true` 会把这些**生成目录**里的头文件路径也导出给链接 `libbinder` 的下游模块。没有这个设置，下游即使链接了 `libbinder.so`，也找不到 `#include <android/os/IServiceManager.h>` 这类由 AIDL 生成的头文件。L411 的 `libactivitymanager_aidl` 同理。

### 8.2 方式二：`filegroup` 的 `path` 属性为什么不能漏（L285–295）

```bp
filegroup {
    name: "libbinder_aidl",
    srcs: [
        "aidl/android/os/ConnectionInfo.aidl",
        ...
        "aidl/android/os/IServiceManager.aidl",
    ],
    path: "aidl",
}
```

五个文件的物理路径前缀都是 `aidl/`，而后面的目录结构是 `android/os/`。打开 [IServiceManager.aidl](</home/liang/Project/AAOS13/frameworks/native/libs/binder/aidl/android/os/IServiceManager.aidl>) 第一行会看到 `package android.os;`。

AIDL 编译器要求：**`.aidl` 文件的相对目录路径必须等于它的 Java 包名**（`package android.os` → 相对路径必须是 `android/os/IServiceManager.aidl`）。如果拿整个 `frameworks/native/libs/binder/` 当根去找，相对路径会变成 `aidl/android/os/...`，多出一层 `aidl/`，AIDL 编译器会报包名与路径不匹配。

`path: "aidl"` 的作用就是告诉使用这个 filegroup 的工具**把 `aidl` 这一层剥掉，作为 include 根（`-I`）**。这一点在 Soong AIDL 模块自己的单元测试里有直接断言（[aidl_test.go:1273–1324](</home/liang/Project/AAOS13/system/tools/aidl/build/aidl_test.go#L1273>)）：测试里 `path: "filegroup/sub"`、源文件 `filegroup/sub/pkg/Bar.aidl`，断言传给 AIDL 编译器的参数里出现 `-Ifoo/filegroup/sub`。

同样道理用于方式三的 `local_include_dir: "aidl"`（L300、L323）——它指定 AIDL 编译时以 `aidl` 子目录作为 include 相对根，从而直接写 `android/content/pm/IPackageManagerNative.aidl` 对应 `package android.content.pm`（[aidl_interface.go:311](</home/liang/Project/AAOS13/system/tools/aidl/build/aidl_interface.go#L311>) 注释："Relative path for includes. By default assumes AIDL path is relative to current directory."）。

### 8.3 方式三：`aidl_interface` 逐块读

**L297 `packagemanager_aidl`**：

| 属性 | 读法 |
|---|---|
| `unstable: true`（L299） | 这是**非冻结接口**，构建系统不要求生成 API dump 和做接口兼容性检查（[aidl_interface.go:400](</home/liang/Project/AAOS13/system/tools/aidl/build/aidl_interface.go#L400>) 注释："doesn't create the API dump and require it to be updated"）。接口变更可自由改，代价是没有跨版本稳定承诺。 |
| `local_include_dir: "aidl"`（L300） | 以 `aidl/` 为 include 根，对应 `aidl/android/content/pm/*.aidl`。 |
| `srcs`（L302–309） | 6 个 AIDL 文件（`IPackageManagerNative` 等），不在 libbinder 目录下用 `:name` 引用，而是**直接写相对本目录的文件路径**（它们物理上就放在 `frameworks/native/libs/binder/aidl/` 下）。 |
| `backend`（L310–317） | 按语言指定生成哪种绑定。默认情况下 `cpp`、`java`、`ndk`、`rust` 等后端按规则启用；这里显式写 `rust: { enabled: true, apex_available: ["com.android.virt"] }`，意思是**额外打开 Rust 绑定**，且 Rust 生成的模块只允许被打进 `com.android.virt` 这一个 APEX（虚拟化专用 APEX）。 |

**L320 `libbinder_aidl_test_stub`**：

- `srcs: [":libbinder_aidl"]`（L324）：直接复用方式二的文件组——**连 `path: "aidl"` 也一起继承复用**（filegroup 的路径属性由 filegroup 自己携带）。
- `local_include_dir: "aidl"`（L323）：同样以 `aidl` 为 include 相对根。
- `backend: { java: { enabled: false } }`（L326–330）：**显式关闭 Java 后端**，只保留 C++ 后端生成测试用的 Native 桩代码。这也演示了 `backend` 块通用的开关模式：`enabled: false` 关语言、`enabled: true` 开语言。

---

## 九、编译与静态检查旋钮：`tidy`、`sanitize`、`afdo`、`header_abi_checker`

L202–232 这块平时很少改，但读别人库时经常看到，认识一遍就能跳过干扰项抓主线：

| 属性（行号） | 真实含义 | 读代码时的关注级别 |
|---|---|---|
| `clang: true`（L202） | 强制使用 Clang 编译（Android 早已全面 Clang，属于历史显式声明） | 了解即可 |
| `sanitize: { misc_undefined: ["integer"] }`（L203–205） | 打开 UBSan 的整数未定义行为检查（有符号溢出、移位越界等），运行时会报 sanitizer 错误 | 与调试/线上崩溃日志有关 |
| `tidy: true`（L207） | 对模块跑 **clang-tidy** 静态代码检查 | 知道它多一道静态检查即可 |
| `tidy_flags`（L208–211） | 原样传给 clang-tidy 的命令行参数。这里的 `--header-filter=^.*frameworks/native/libs/binder/.*.h$` 是正则过滤：**只报告本库头文件里的告警**，避免依赖库头文件的问题刷屏 | 想调检查范围时看这里 |
| `tidy_checks`（L212–214） | 生成 `-checks=` 参数。**列表里的 `-` 前缀代表“关闭”这项检查**：`"-performance-no-int-to-ptr"` 表示**关闭**“禁止把整数强转成指针”这条检查（加负号是禁用，不加是启用） | 极易看反，注意负号 |
| `tidy_checks_as_errors`（L215–226） | 把这些检查组（`bugprone-*`、`performance*` 等）加入 `-warnings-as-errors=`：一旦触发就升级为**编译错误**，构建失败（与 `tidy_checks` 配合决定启用哪些检查项） | 改代码触发 tidy 报错时查这里 |
| `afdo: true`（L228） | 报名参加 **AFDO（自动反馈导向优化）**：用真实运行采样的 `.afdo` profile 指导编译器把热代码排得更紧凑。注意 Soong 源码 [afdo.go:65](</home/liang/Project/AAOS13/build/soong/cc/afdo.go#L65>) 要求 `Afdo` 为 true **且产品侧配置了 `AfdoTarget`** 才真正启用 | 性能优化配置，了解即可 |
| `header_abi_checker`（L230–232） | 开启头文件 ABI 检查；`diff_flags: ["-allow-adding-removing-weak-symbols"]` 放行弱符号的新增/删除差异 | 改头文件 ABI 报错时看这里 |

---

## 十、`apex_available` 与 `visibility`：谁能在哪里用这些模块

### 10.1 `apex_available`（谁能打包进哪个 APEX）

| 位置 | 写法 | 含义 |
|---|---|---|
| L45–49（`libbinder_headers`） | `["//apex_available:platform", "com.android.media", "com.android.media.swcodec"]` | 这套头文件允许被平台自身、以及 `com.android.media` 与 `com.android.media.swcodec` 两个媒体 APEX 使用（因为媒体编解码 APEX 内部要用 Binder） |
| L94–96（`libbinder`） | `["//apex_available:platform"]` | **严格限制**：只允许进平台私有 APEX，不允许任何普通可升级 Mainline APEX 链接这份 `libbinder` |
| L312–314（`packagemanager_aidl` 的 Rust 后端） | `["com.android.virt"]` | 生成的 Rust 接口库只允许被打包进 `com.android.virt` APEX |

L91–93 的注释直接给出了 `libbinder` 这么严格的原因，值得原文记住意思：

> `libbinder` does not offer a stable wire protocol. If a second copy of it is installed, then it may break after security or dessert updates. Instead, apex users should use `libbinder_ndk`.

翻译：libbinder 不保证稳定的跨版本线协议。一旦第三方 APEX 各自塞了一份 `libbinder.so` 进系统，系统大版本（dessert 代号版本）或安全更新后，新旧副本之间通信就可能出问题。所以普通 APEX 必须用走稳定 C 接口/NDK 契约的 `libbinder_ndk`。

### 10.2 `visibility`（源码编译期谁能依赖谁）

`apex_available` 管的是“打包进哪个 APEX 产物”，`visibility` 管的是“源码树里哪个模块能在 `shared_libs`/`srcs` 里引用我”。本文件有两处实例：

| 行号 | 写法 | 谁可以引用该模块 |
|---|---|---|
| L279–281（`libbinder_tls_static`） | `[":__subpackages__"]` | **只允许本包（当前目录）及子目录包里的模块**引用；外部目录的模块在 `shared_libs` 里写它，Soong 直接报 `not visible` 错误 |
| L353–355（`libbinder_rpc_unstable`） | `["//packages/modules/Virtualization:__subpackages__"]` | **只允许 `packages/modules/Virtualization` 目录树下**的模块引用 |

为什么 L351–352 注释特意写 `This library is intentionally limited to these targets... Do not expand the visibility`（故意限定目标，不要扩大可见性）？因为它叫 `_unstable`（非稳定 RPC 库），作者希望只在 Virtualization 内部临时使用、等着以后 Rust API 做好后删掉（L333 TODO 注释）；一旦放开可见性，别的模块纷纷链接上来，想删就删不动了。**所以 `visibility` 常用于给“内部/临时接口”画硬边界。**

顺便解释可见性标签语法：`visibility` 列表里 `//` 后面是源码包路径（目录），`:` 后面是特殊关键字 `__subpackages__`（含子包）；如果写具体模块名如 `":libfoo"` 或 `"//a/b:libfoo"` 则表示允许单个模块，写 `":__pkg__"` 表示只允许当前包（不含子包）。

---

## 十一、全文件地图与 60 秒读陌生 Android.bp 的方法

### 11.1 本文件 18 个模块块总览（一屏带走）

按行号顺序排，方便对照原文件上下翻阅：

| 行号 | 模块类型 | `name` | 一句话职责 |
|---|---|---|---|
| L15 | `package`（非模块） | — | 给本目录模块注入默认许可证 `frameworks_native_license` |
| L24 | `cc_library_headers` | `libbinder_headers` | 导出 `include/` 目录，让全系统 `#include <binder/...>` 找得到头文件 |
| L63 | 顶层变量（非模块） | `libbinder_device_interface_sources` | 3 个权限相关 `.cpp` 路径列表，供 android 加、vendor 减 |
| L69 | `cc_library` | `libbinder` | **核心主角**：Binder 用户空间库（`.so`），按平台裁剪源文件与链接依赖 |
| L235 | `cc_defaults` | `libbinder_tls_shared_deps` | TLS 版 Binder 的公共链接依赖（ssl/crypto/binder 等） |
| L246 | `cc_defaults` | `libbinder_tls_defaults` | 继承上一块，加 TLS 的 2 个源文件和头文件导出 |
| L270 | `cc_library_shared` | `libbinder_tls` | 产 `libbinder_tls.so`（生产用共享库，只 3 行） |
| L276 | `cc_library_static` | `libbinder_tls_static` | 复用同一套 defaults 产静态库，仅限本目录及子目录测试用 |
| L285 | `filegroup` | `libbinder_aidl` | 打包 `aidl/` 下 5 个核心接口定义（以 `aidl` 为根），供多处复用 |
| L297 | `aidl_interface` | `packagemanager_aidl` | 包管理 Native AIDL 接口（非冻结），额外开 Rust 版给 `com.android.virt` |
| L320 | `aidl_interface` | `libbinder_aidl_test_stub` | 复用 `libbinder_aidl` 生成 C++ 测试桩（关掉 Java 后端） |
| L334 | `cc_library` | `libbinder_rpc_unstable` | 非稳定 RPC 接口库，仅 Virtualization 可用，导出符号用 `stubs` 限定 |
| L358 | `filegroup` | `libbinder_rpc_unstable_header` | 单独打包一个 `binder_rpc_unstable.hpp` 头文件供 `srcs`/工具引用 |
| L371 | `cc_library` | `libbatterystats_aidl` | 从 libbinder 外迁出来的电量统计接口库（L363–369 注释解释迁移原因） |
| L383 | `cc_library` | `libprocessinfoservice_aidl` | 从 libbinder 外迁出来的进程信息接口库 |
| L397 | `cc_library` | `libactivitymanager_aidl` | 从 libbinder 外迁出来的 ActivityManager 相关接口库（源码含跨目录 AIDL 模块标签） |
| L416 | `cc_binary` | `servicedispatcher` | 产可执行程序 `servicedispatcher`，只编 Android 目标、不编主机版 |

> L363–369 那段注释顺带解释了三个 `_aidl` 外迁库存在的原因：libbinder 历史上塞进过一些和 Binder 传输本身无关的平台接口，为了**避免为它们增加无用的虚表（vtable）开销**被搬出去独立成库；作者建议这些接口新找归属、并把老的手写 parcel 代码改成 AIDL。读源码时看到库名带 `_aidl` 的边角模块，多半属于这类拆分产物。

### 11.2 通用四步读任何 Android.bp

以后打开任何陌生目录下的 `Android.bp`（如 `frameworks/native/cmds/servicemanager/Android.bp`），固定按这个顺序看，不看漏也不迷路：

1. **扫模块关键字与 `name`**：先列出有哪几块、每块是库、可执行文件、模板还是文件组；记住哪些产出 `.so`（`cc_library` / `cc_library_shared`）能被 `shared_libs` 引用。
2. **读 `srcs`**：先找 `.cpp` 文件确定核心代码位置；见到 `":xxx"` 就翻译成“引用模块 xxx 产出的源文件”，去搜 `name: "xxx"` 看它是 filegroup 还是 AIDL/genrule；顺带看顶层变量 `xxx = [...]` 被谁加减。
3. **读链接与头文件**：`shared_libs` 对运行依赖、`static_libs` 对静态合并、`header_libs`/`export_*` 对头文件传递；遇到同一名字写两遍，就想到“`export_*` 要求必须先在对应非 export 列表里”。
4. **读 `target`、`product_variables` 和边界属性**：先确认你关心的变体是什么 OS、什么分区（例如“vendor 版”同时命中 `target.android` 与 `target.vendor`），按 §4.2 三层叠加与 `exclude_*` 差集规则算出最终结果，再看 `visibility` 和 `apex_available` 有没有限制谁能用。

### 11.3 把配置和真实产物对上（验证命令）

只看不练记不住，下面命令能把 Android.bp 里的声明和构建结果一一对应。在本机源码根 `/home/liang/Project/AAOS13` 下执行，环境需已 `source build/envsetup.sh` 并 `lunch`（示例产品目录按你 `lunch` 的产品替换，例如 `emulator_car_x86_64`）：

```bash
cd /home/liang/Project/AAOS13
DEV=emulator_car_x86_64   # 改成你 lunch 的产品目录名（out/target/product/ 下的名字）

# 1. 只编本模块：产物落在 out/target/product/<DEV>/system/lib64/libbinder.so
m libbinder

# 2. 验证 shared_libs vs static_libs：看 libbinder.so 的动态依赖表
#    预期看到 liblog/libcutils/libutils（来自 shared_libs，L183–187），
#    而看不到 libbase.so（libbase 写在 static_libs，L189–191，代码已合并进本库）
readelf -d out/target/product/$DEV/system/lib64/libbinder.so | grep NEEDED

# 3. 验证 version_script：符号带 LIBBINDER 版本标签（对应 libbinder.map）
objdump -T out/target/product/$DEV/system/lib64/libbinder.so | head -20

# 4. 看真实编译命令里的 -I 与 -D：从 Soong 生成的 ninja 图里提取编译命令
#    （本机已确认 prebuilts/build-tools/linux-x86/bin/ninja 与 out/soong/build.ninja 存在）
prebuilts/build-tools/linux-x86/bin/ninja -f out/soong/build.ninja -t commands \
    | grep -m 2 "frameworks/native/libs/binder/Parcel.cpp"
```

第 4 步输出的是完整的 `clang++` 命令，里面每一项参数都能在本文找到出处：`-Iframeworks/native/libs/binder/include` 来自 `export_include_dirs`（L26），`-Ibionic/...` 来自 `include_dirs`（L86），`-DANDROID_UTILS_REF_BASE_DISABLE_IMPLICIT_CONSTRUCTION` 来自 `cflags`（L171）；如果命令里出现 `-DBINDER_IPC_32BIT=1` 或 `-DBINDER_RPC_DEV_SERVERS`，就说明当前产品配置打开了对应的 `product_variables`（§7.2）。

---

## 十二、常见误读对照清单（排雷速查）

| 直觉写法/想法 | 真实情况 | 回查 |
|---|---|---|
| `srcs: [":xxx"]` 里的冒号表示“当前目录下的文件 xxx” | `:` 是“模块引用”标志，按 `name` 查模块，可跨目录 | §2.1 |
| 链接库写 `shared_libs: [":libbinder"]` 才正式 | 依赖类属性直接写 `name`（`"libbinder"`），带冒号会报错 | §2.2 |
| `cc_defaults` 也是库，可以放进 `shared_libs` | `cc_defaults` 零产物，只能被 `defaults:` 引用 | §六 |
| `filegroup` 会把文件编译一遍生成库 | `filegroup` 只打包文件路径，被引用到 `srcs` 才参与编译 | §3、§8 |
| 同一名字在 `header_libs` 和 `export_header_lib_headers` 写两遍是冗余 | Soong 强制要求 `export_header_lib_headers` 的项必须在 `header_libs` 中 | §5.2 |
| `include_dirs` 相对模块目录 | `include_dirs` 相对**源码树根**；`export_include_dirs` / `local_include_dirs` 才相对模块目录 | §5.1 |
| `tidy_checks: ["-xxx"]` 是开启 xxx 检查 | `-` 前缀在 clang-tidy 里表示**关闭**该项检查 | §九 |
| `version_script` 一定用来隐藏内部符号 | 本文件的 `libbinder.map` 内容是 `global: *;`，全量符号打 `LIBBINDER` 版本标签导出 | §5.4 |
| `unstable: true` 是“代码质量不稳定/测试版” | 特指 **AIDL 接口非冻结**，不做 API dump 检查与兼容性约束 | §8.3 |
