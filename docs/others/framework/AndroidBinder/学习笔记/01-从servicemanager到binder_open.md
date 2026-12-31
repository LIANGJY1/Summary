# 01 从 servicemanager 到 binder_open：读懂 Android Native 的编译、链接与调用

[返回 Binder 总目录](../README.md) · [下篇 · 从 open 到 binder_open](02-从open到binder_open.md) · [继续阅读 ARM64 系统调用与 VFS](../04-open全链路.md) · [下一步学习 mmap](../05-mmap与一次拷贝.md)

在 [ProcessState.cpp 第 453 行](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L453)，没有对象前缀的 `open()` 怎么就能打开 Binder 驱动？跟着这行代码，先找声明和实现，再用编译产物确认调用目标，最后追到内核返回的文件描述符。

| 想解决的问题 | 阅读顺序 | 动手验证 |
|---|---|---|
| 为什么只引入头文件就能调用另一个库？ | 第一至五节 | 从 main 找到 initWithDriver 的函数体 |
| 为什么写的是 open，二进制里却出现 `__open_2`？ | 第六至十节及下篇第一节 | 用 nm、objdump 和 llvm-addr2line 交叉验证 |
| open 如何进入 Linux 内核？ | 下篇第二节 | 区分 libc 的 __openat 和内核的 openat |
| 内核如何选中 binder_open，谁把 fd 交给进程？ | 下篇第三至五节 | 沿操作表找到 binder_open，再追踪 fd 返回 |

> 本篇以 AAOS 13 的 `emulator_car_x86_64` 为路径示例。第九节用 `generic_car_x86_64` 产物复核调用指令。ARM64 部分用于架构对照。内核代码引用 `AAOS13_study/common` 学习副本，用于说明实现流程，未核对运行中模拟器的内核版本。源码链接指向本机绝对路径。

## 一、从一行 open 看完整调用链

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

执行到这行代码时，**已经在 libbinder 中了**。

`ProcessState.cpp` 本身就是 `libbinder.so` 的组成部分，而 `open()` 属于 Bionic 的 `libc.so`。

完整调用关系如下：

```text
Android 用户空间
│
├── servicemanager              可执行程序
│   └── main()
│       └── ProcessState::initWithDriver()
│                    │
│                    ▼
├── libbinder.so                Binder 用户空间库
│   └── ProcessState.cpp
│       ├── initWithDriver()
│       ├── init()
│       ├── ProcessState()
│       └── open_driver()
│           └── open("/dev/binder", ...)
│                    │
│                    ▼
├── libc.so                     Bionic C 标准库
│   ├── open() / __open_2()
│   └── __openat()
│           └── 系统调用指令
│                    │
═════════════════════╪════════════════════
                     ▼
Linux 内核空间
│
├── 系统调用层
│   └── openat
│
├── VFS 虚拟文件系统
│   ├── do_sys_openat2()
│   ├── do_filp_open()
│   └── do_dentry_open()
│                    │
│                    ▼
└── Binder 驱动
    └── binder_open()
        └── 创建 binder_proc
```

理解这张图后，接下来分别解决**编译时怎么引入、运行时怎么调用、内核如何接收**这三个问题。

---

## 二、先理解 C++ 中的头文件、源文件和库

你是 Android 开发人员，可以先借助 Java 的概念理解。

### 2.1 Java 和 C++ 的对照关系

| Java / Android | C / C++ | 作用 |
|---|---|---|
| `.java` | `.cpp` | 编写实现代码 |
| 类、方法声明 | `.h` | 暴露接口和类型 |
| `import` | `#include` | 让当前代码能够识别相关声明，机制不同 |
| `package` | `namespace` | 组织命名空间 |
| `build.gradle` | `Android.bp` | 定义构建方式和依赖 |
| `implementation` | `shared_libs` | 声明库依赖 |
| `.jar` | `.so` | 可复用代码的载体，加载机制不同 |
| 类加载器 | linker64 | 运行时加载机制的类比 |

其中最重要的是理解三个概念：

```text
.h      声明有什么
.cpp    实现怎么做
.so     编译链接后的动态库
```

### 2.2 先看一个简单的 C++ 示例

假设我自己写一个数学库。

#### 第一步：创建头文件 Math.h

```cpp
#pragma once

int add(int a, int b);
```

它告诉编译器存在一个 `add` 函数。

- 返回类型为 int。
- 接收两个 int 参数。
- 具体实现可以在其他文件中。

#### 第二步：创建实现文件 Math.cpp

```cpp
#include "Math.h"

int add(int a, int b) {
    return a + b;
}
```

这里才是真正的函数实现。

#### 第三步：在 main.cpp 中使用

```cpp
#include "Math.h"

int main() {
    int result = add(1, 2);
    return result;
}
```

这里有一个关键问题。

**main.cpp 只引入了 Math.h，为什么能调用 Math.cpp 中的函数？**

因为编译和链接是两个阶段。

```text
Math.h
  │
  │ 提供函数声明
  ▼
main.cpp ────编译────► main.o
                           │
                           ├── 链接 ──► 可执行程序
                           │
Math.cpp ────编译────► Math.o
```

编译器通过头文件知道这个函数存在，链接器负责找到函数实现。

如果使用动态库，则可以先把 `Math.cpp` 编译成 `libmath.so`，再让 main 链接这个库。

Binder 使用的也是这个原理。

---

## 三、ProcessState.cpp 是如何成为 libbinder 的？

### 3.1 查看源码目录

你当前阅读的文件位于：

[ProcessState.cpp](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp>)

对应的目录结构如下：

```text
frameworks/native/libs/binder/
├── Android.bp
├── ProcessState.cpp
├── IPCThreadState.cpp
├── Binder.cpp
├── BpBinder.cpp
├── Parcel.cpp
├── IServiceManager.cpp
│
└── include/
    └── binder/
        ├── ProcessState.h
        ├── IPCThreadState.h
        ├── Binder.h
        ├── BpBinder.h
        ├── Parcel.h
        └── IServiceManager.h
```

决定这些文件最终编译成什么库的是 `Android.bp`。

### 3.2 查看 libbinder 的 Android.bp

源码位置：

[frameworks/native/libs/binder/Android.bp:70](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp#L70>)

关键配置摘录：

```bp
cc_library {
    name: "libbinder",

    srcs: [
        // 省略其他源文件
        "Binder.cpp",
        "BpBinder.cpp",
        "IPCThreadState.cpp",
        "Parcel.cpp",
        "ProcessState.cpp",
    ],

    header_libs: [
        "libbinder_headers",
        "libandroid_runtime_vm_headers",
    ],

    export_header_lib_headers: [
        "libbinder_headers",
    ],

    // 省略其他配置
}
```

逐项理解：

| 配置 | 含义 |
|---|---|
| `cc_library` | 定义 C/C++ 库模块 |
| `name` | 模块名称 |
| `srcs` | 参与编译的源文件 |
| `header_libs` | 当前模块使用的头文件库 |
| `export_header_lib_headers` | 将指定头文件依赖继续暴露给使用者 |
| `shared_libs` | 依赖的动态库 |
| `static_libs` | 依赖的静态库 |

其中 `ProcessState.cpp` 在第 118 行被加入 `srcs`。

实际构建过程可以简化成：

```text
ProcessState.cpp   ──► ProcessState.o
IPCThreadState.cpp ──► IPCThreadState.o
Binder.cpp         ──► Binder.o
BpBinder.cpp       ──► BpBinder.o
Parcel.cpp         ──► Parcel.o
                              │
                              ▼
                           链接器
                              │
                              ▼
                         libbinder.so
```

这就是为什么说 `ProcessState` 属于 libbinder。

### 3.3 本地已经有编译好的 libbinder.so

本机模拟器的构建产物位于：

```text
/home/liang/Project/AAOS13/out/target/product/
    emulator_car_x86_64/
        system/lib64/libbinder.so
```

运行在 Android 系统中时，平台版本通常位于：

```text
/system/lib64/libbinder.so
```

#### 这些路径在哪里定义的？为什么宿主路径和设备路径能对应上？

这两个路径**没有哪一个文件把它完整写成一行字符串**，而是 **Make 路径公式 + Soong 安装器 + 模块属性** 共同算出来的。把宿主路径逐段切开看就清楚了：

```text
/home/liang/Project/AAOS13   /out   /target/product   /emulator_car_x86_64   /system   /lib64   /libbinder.so
① 源码树根                  ② OUT_DIR ③ 固定目录前缀   ④ 产品设备名              ⑤ 分区名   ⑥ 位数目录 ⑦ 库文件名
```

| 段 | 在哪里定义（源码位置） | 为什么是现在这个值 |
|---|---|---|
| ① 源码树根 `/home/liang/Project/AAOS13` | 环境决定（你执行 `source build/envsetup.sh` 所在的工作区根目录） | 构建脚本从不写死用户名路径，全部相对 `$TOP`（树根）计算；换一台机器拷源码，这一段自动变 |
| ② `out`（`OUT_DIR`） | [envsetup.mk:6](</home/liang/Project/AAOS13/build/make/core/envsetup.mk#L6>) 顶部注释规定默认值："OUT_DIR is also set to 'out' if it's not already set"；未设 `OUT_DIR`/`OUT_DIR_COMMON_BASE` 时默认 `out`（同理见 [envsetup.sh:1946](</home/liang/Project/AAOS13/build/envsetup.sh#L1946>)） | 默认输出根目录叫 `out`，可用环境变量 `OUT_DIR` 改到别的盘/路径，改后下面所有宿主产物路径整体搬迁 |
| ③ `target/product` | Make 侧 [envsetup.mk:366–368](</home/liang/Project/AAOS13/build/make/core/envsetup.mk#L366>)：`TARGET_OUT_ROOT := $(OUT_DIR)/target`、`TARGET_PRODUCT_OUT_ROOT := $(TARGET_OUT_ROOT)/product`；Soong 侧 [paths.go:1737](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1737>)：`partionPaths = []string{"target", "product", ctx.Config().DeviceName(), partition}` | Make 与 Soong **各自用同一套字面规则拼前缀**，因此 Make 产物和 Soong 产物都落进同一个产品目录，互不打架 |
| ④ `emulator_car_x86_64`（设备名） | 来自 **`PRODUCT_DEVICE`**，不是 `PRODUCT_NAME`！`product_config.mk:283` `TARGET_DEVICE := $(PRODUCT_DEVICE)`；`soong_config.mk:49` 把它传给 Soong 的 `DeviceName`；Soong [config.go:723](</home/liang/Project/AAOS13/build/soong/android/config.go#L723>) `DeviceName()` 返回它 | 本产品 [sdk_car_x86_64.mk:22–23](</home/liang/Project/AAOS13/device/generic/goldfish/car/sdk_car_x86_64.mk#L22>) 写的是 `PRODUCT_NAME := sdk_car_x86_64`、`PRODUCT_DEVICE := emulator_car_x86_64`——`PRODUCT_NAME` 是你 lunch 时敲的名字，输出目录却按 `PRODUCT_DEVICE`（板级设备代号）命名，所以目录叫 `emulator_car_x86_64` 而不是 `sdk_car_x86_64` |
| ⑤ `system`（分区名） | Soong [paths.go:1801](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1801>) `modulePartition()`：依次判断 data、ramdisk、vendor_ramdisk、debug_ramdisk、recovery、vendor（`SocSpecific`）、odm（`DeviceSpecific`）、product（`ProductSpecific`）、system_ext，全不中走到最后的兜底 `else { partition = "system" }`（L1850–1851） | `libbinder` 的 core（核心/平台）变体没有 vendor/product/odm 等标记，落进默认分区 **`system`**，即系统分区暂存树 |
| ⑥ `lib64`（位数目录） | 库构造器 [library.go:2145](</home/liang/Project/AAOS13/build/soong/cc/library.go#L2145>)：`NewBaseInstaller("lib", "lib64", InstallInSystem)`（给普通 32 位目录 `lib`、64 位目录 `lib64`）；[installer.go:73–75](</home/liang/Project/AAOS13/build/soong/cc/installer.go#L73>)：`if ctx.toolchain().Is64Bit() && installer.dir64 != "" { dir = installer.dir64 }` | `lunch` 的模拟器主架构是 **x86_64（64 位）**，`Is64Bit()` 为真，选 `dir64`＝`lib64`；同一产品若编 32 位伴生变体（multilib），那份进 `lib/` |
| ⑦ `libbinder.so`（文件名） | 共享库输出名组装在 [library.go:1452](</home/liang/Project/AAOS13/build/soong/cc/library.go#L1452>)：`library.getLibName(ctx) + flags.Toolchain.ShlibSuffix()`；`getLibName` 内部（`library.go:1157–1162`）优先取 `stem` 属性，未设取模块 `name`；`ShlibSuffix()`（[toolchain.go:152](</home/liang/Project/AAOS13/build/soong/cc/config/toolchain.go#L152>)）返回 `.so` | Android.bp 里 `name: "libbinder"`（Android.bp:70），`stem` 未设 → 名字就是 `libbinder`（模块名本身已带 `lib` 前缀，不会叠成 `liblibbinder`）；`.so` 后缀表示动态共享库（对比静态库在 `library.go:1359` 用 `.a` 后缀，macOS 主机 `ShlibSuffix()` 才返回 `.dylib`） |

**链接出来的文件和安装目录是两步，不是同一个地方。** Soong 链接器先把 `libbinder.so` 产到中间目录 `out/soong/.intermediates/frameworks/native/libs/binder/libbinder/...`（`PathForModuleOut`），再由安装器 `baseInstaller.install()`（[installer.go:100](</home/liang/Project/AAOS13/build/soong/cc/installer.go#L100>)：`ctx.InstallFile(installer.installDir(ctx), file.Base(), file)`）把它复制/链接进 `$(PRODUCT_OUT)/system/lib64/` 暂存目录。

顺带解释一个细节：为什么这个暂存路径是 `out/target/product/...`，而不是 `out/soong/target/product/...`？看 Soong [paths.go:1651–1657](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1651>) `InstallPath.String()` 的实现就懂了：

```go
if p.makePath {
    // Make path starts with out/ instead of out/soong.
    return filepath.Join(p.soongOutDir, "../", p.path)
}
return filepath.Join(p.soongOutDir, p.path)
```

当 `makePath` 为真（默认 Kati 构建开启）时，Soong 拿 `out/soong` 拼上 `"../target/product/..."`，**回退上一级目录**，最终规整成 `out/target/product/...`——专门与 Make 的 `PRODUCT_OUT` 对齐到同一个目录。

##### 为什么去掉宿主前缀后就是设备上的 `/system/...`？

有两层互相印证的解释：

1. **Soong 自己有现成的"安装路径 → 设备路径"换算函数** `InstallPathToOnDevicePath()`（[paths.go:1796–1798](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1796>)）：

    ```go
    func InstallPathToOnDevicePath(ctx PathContext, path InstallPath) string {
        rel := Rel(ctx, strings.TrimSuffix(path.PartitionDir(), path.partition), path.String())
        return "/" + rel
    }
    ```

    `path.PartitionDir()` 是 `.../target/product/<设备>/system`，`strings.TrimSuffix(..., path.partition)` 把末尾的 `"system"` 削掉，剩下的基准目录正好是 **`.../target/product/<设备>/`**。`Rel(...)` 再拿完整路径相对于这个根算相对路径，得到 `system/lib64/libbinder.so`，前面补上 `"/"`，结果就是 **`/system/lib64/libbinder.so`**。

2. **打包与挂载视角**：`PRODUCT_OUT/system/`（Make 里 `TARGET_OUT := $(PRODUCT_OUT)/$(TARGET_COPY_OUT_SYSTEM)`，[envsetup.mk:518](</home/liang/Project/AAOS13/build/make/core/envsetup.mk#L518>)、[envsetup.mk:261](</home/liang/Project/AAOS13/build/make/core/envsetup.mk#L261>) `TARGET_COPY_OUT_SYSTEM := system`）就是 system 分区的暂存树，Makefile 从 `$(TARGET_OUT)/` 收集文件打进 system 镜像（[Makefile:3080](</home/liang/Project/AAOS13/build/make/core/Makefile#L3080>) `INTERNAL_SYSTEMIMAGE_FILES`）。设备启动后 system 分区挂到标准挂载点 `/system`（System-as-Root 设备根 `/` 就是 system 镜像内容，`/system` 通过兼容链接/挂载指向同一处），因此设备上的绝对路径与暂存树相对 `PRODUCT_OUT` 的路径一致。

一句话总结：**`<TOP>/out/target/product/<PRODUCT_DEVICE>` 这一段是"电脑上的打包暂存根"，不属于设备文件系统；去掉它，剩下的 `system/lib64/libbinder.so` 就是镜像里的相对布局，挂到设备上就是 `/system/lib64/libbinder.so`。**

##### 补充：`libbinder` 还会另装一份到 `/vendor/lib64/`（为什么叫"通常位于"）

`libbinder` 在 [Android.bp:75](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp#L75>) 写了 `vendor_available: true`（上一行 L74 注释 `// for vndbinder`），所以 Soong 的 `imageMutator`（[android/image.go:73](</home/liang/Project/AAOS13/build/soong/android/image.go#L73>)）不只生成进 system 的 core 变体，还会额外生成 **vendor 变体**：

1. 算 vendor 变体安装路径时，`cc` 的 `SocSpecific()` 会走 `socSpecificModuleContext()`（[cc/image.go:90–95](</home/liang/Project/AAOS13/build/soong/cc/image.go#L90>)）：

    ```go
    func (c *Module) socSpecificModuleContext() bool {
        return c.HasVendorVariant() && c.InVendor() && !c.VendorVariantToOdm()
    }
    ```

    `HasVendorVariant()`（`cc/image.go:103`）检查的就是 `vendor_available` 属性，官方注释原文："vendor variants must be installed to /vendor unless they have odm_available: true"（vendor 变体必须装进 /vendor，除非声明了 odm_available）。这解释了为什么只写 `vendor_available: true` 的库也会落进 `vendor` 分区。

2. 于是 `modulePartition` 走到 `ctx.SocSpecific()` 分支（[paths.go:1844–1845](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1844>)）返回 `ctx.DeviceConfig().VendorPath()`（默认值就是 `"vendor"`，见 [config.go:1170–1174](</home/liang/Project/AAOS13/build/soong/android/config.go#L1170>)）。

3. 两份 `libbinder.so` 各落各的分区、各对应设备上的两条绝对路径：

| 变体 | 宿主机路径 | 设备运行时路径 | 服务的通信域 |
|---|---|---|---|
| core（平台）变体 | `.../out/target/product/<DEV>/system/lib64/libbinder.so` | `/system/lib64/libbinder.so` | `/dev/binder`（应用/框架 ↔ 系统服务） |
| vendor 变体 | `.../out/target/product/<DEV>/vendor/lib64/libbinder.so` | `/vendor/lib64/libbinder.so` | `/dev/vndbinder`（HAL/vendor ↔ 系统） |

这也是 3.3 那句"平台版本通常位于 `/system/...`"里 **"平台版本"** 四个字的用意：系统侧说的是 `/system/lib64` 那一份，vendor/HAL 进程链接和加载的是 `/vendor/lib64` 那一份（由 `vndk.enabled: true` 配合生成）。想读 `vendor_available` 和 `target` 分层裁剪的配合细节，见 [androidbp 精读](<androidbp.md>)。

因此，`ProcessState.cpp` 不需要再引入 `libbinder.so`，它自身就是构建该库的源文件之一。

---

## 四、servicemanager 是怎么引入 libbinder 的？

接下来从调用方开始分析。

### 4.1 init 启动 servicemanager

源码位置：

[servicemanager.rc](</home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/servicemanager.rc#L1>)

```rc
service servicemanager /system/bin/servicemanager
```

Android 启动过程中，init 根据服务配置启动：

```text
/system/bin/servicemanager
```

这是一个 C++ 编写的可执行程序。

### 4.2 在 Android.bp 中声明 libbinder 依赖

源码位置：

[servicemanager/Android.bp:10](</home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/Android.bp#L10>)

关键配置：

```bp
cc_defaults {
    name: "servicemanager_defaults",

    shared_libs: [
        "libbase",
        "libbinder",
        "libvintf",
        "libcutils",
        "liblog",
        "libutils",
        "libselinux",
    ],

    // 省略
}

cc_binary {
    name: "servicemanager",

    defaults: [
        "servicemanager_defaults",
    ],

    init_rc: [
        "servicemanager.rc",
    ],

    srcs: [
        "main.cpp",
    ],
}
```

这里可以理解为 Android 项目中的：

```gradle
dependencies {
    implementation project(":libbinder")
}
```

只是用于帮助理解构建依赖，两者的实现机制不同。

真正引入 libbinder 动态库依赖的是：

```bp
shared_libs: [
    "libbinder",
]
```

`cc_defaults` 用来提取公共构建配置，`servicemanager` 通过 `defaults` 使用这些配置。

### 4.3 在 main.cpp 中引入头文件

源码位置：

[servicemanager/main.cpp:19](</home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/main.cpp#L19>)

```cpp
#include <binder/ProcessState.h>
```

这行代码让编译器能够看到 `ProcessState` 的类声明。对应的实际文件是：

```text
frameworks/native/libs/binder/include/binder/ProcessState.h
```

你可能会继续问：为什么只写 `<binder/ProcessState.h>`，不用写完整路径？

#### 编译器怎么找头文件：`-I` 目录 + `#include` 相对路径

编译器按 `#include <...>` 里写的相对路径，到每一个 `-I` 指定的搜索目录下逐个拼接查找：

```text
-I 目录        frameworks/native/libs/binder/include
#include 路径  binder/ProcessState.h
拼出的路径     frameworks/native/libs/binder/include/binder/ProcessState.h   ← 命中真实文件
```

所以关键问题是：`servicemanager` 的编译命令里，怎么会出现 `-Iframeworks/native/libs/binder/include` 这一条？答案不在 `servicemanager/Android.bp` 里，而在 `libbinder` 的两个属性上，分两跳完成。

#### 第一跳：`export_include_dirs` 交出自己目录下的头文件

[libbinder/Android.bp:24](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp#L24>)

```bp
cc_library_headers {
    name: "libbinder_headers",

    export_include_dirs: [
        "include",
    ],

    // 省略
}
```

- `export_include_dirs: ["include"]` 里的 `"include"` 相对当前 `Android.bp` 所在目录解析，展开为 `frameworks/native/libs/binder/include`。
- 属性名里的 **export** 是“对外导出”的意思：任何通过 `header_libs` 依赖 `libbinder_headers` 的模块，编译命令里都会多出 `-Iframeworks/native/libs/binder/include`。

#### 第二跳：`header_libs` 给自己用，`export_header_lib_headers` 转发给下游

[libbinder/Android.bp:193–200](</home/liang/Project/AAOS13/frameworks/native/libs/binder/Android.bp#L193>)

```bp
cc_library {
    name: "libbinder",
    // 省略其他属性

    header_libs: [
        "libbinder_headers",
        "libandroid_runtime_vm_headers",
    ],
    export_header_lib_headers: [
        "libbinder_headers",
    ],
}
```

这两个属性解决的是不同层的问题：

| 属性 | 作用 | 填什么 | 谁拿到 `-I` |
|---|---|---|---|
| `header_libs` | 本模块自己编译时要用对方的头文件 | 模块名 `libbinder_headers` | 只有 `libbinder` 自己 |
| `export_header_lib_headers` | 把已依赖的头文件库的 `-I` 再转发出去 | 必须是 `header_libs` 里已有的模块名 | 所有依赖 `libbinder` 的模块 |

也就是说：`header_libs` 让 `libbinder` 自己编得过；`export_header_lib_headers` 让“依赖 `libbinder` 的 `servicemanager`”也拿到同一份 `-I`。

#### servicemanager 怎么接上：它只写了 `shared_libs: ["libbinder"]`

回头看 §4.2，`servicemanager` 的 `Android.bp` 里并没有任何头文件路径，只写了：

```bp
shared_libs: [
    "libbinder",
]
```

因为 `libbinder` 做了上面的第二跳转发，构建系统在给 `servicemanager` 生成编译命令时，自动带上：

```bash
-Iframeworks/native/libs/binder/include
```

于是：

```cpp
#include <binder/ProcessState.h>
```

就能按 `-I` 目录拼出真实文件路径：

```text
frameworks/native/libs/binder/include/
                                 +
                         binder/ProcessState.h
```

#### 反面对照：删掉 `export_header_lib_headers` 会怎样？

```text
保留 export_header_lib_headers：libbinder 有 -I，转发给 servicemanager → servicemanager 也有 -I → 找到 ProcessState.h
删掉 export_header_lib_headers：libbinder 靠 header_libs 仍有 -I → libbinder.so 照样能编出来；
                              但 servicemanager 拿不到 -I → 编译报 fatal error: 'binder/ProcessState.h' file not found
```

这条对照能直接看出两个属性的分工：**`export_include_dirs` 决定“哪个目录能被导出”，`export_header_lib_headers` 决定“这份导出要不要再传给下游”。**

#### 三条边界规则

1. **`export_include_dirs` 不能写 `../` 跨出本目录**：Soong 解析路径时会经过 `validateSafePath` 检查（[paths.go:1384](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1384>)、[1888–1895](</home/liang/Project/AAOS13/build/soong/android/paths.go#L1888>)），凡 `..` 开头或 `/` 开头的绝对路径都直接报 `Path is outside directory`。别人的头文件只能通过 `header_libs` / `export_header_lib_headers` 引用其模块名来拿。
2. **`export_header_lib_headers` 的条目必须先在 `header_libs` 中出现**：官方注释原文 “Entries must be present in `header_libs`”（[linker.go:81–83](</home/liang/Project/AAOS13/build/soong/cc/linker.go#L81>)），这就是上面 `libbinder` 要把 `libbinder_headers` 写两遍的原因。
3. **只影响头文件搜索，不负责链接实现**：这两个属性只管 `-I`。`servicemanager` 之所以还要写 `shared_libs: ["libbinder"]`，是因为它既要用 `ProcessState` 的类声明，也要链接 `ProcessState` 的函数实现；若转交的是普通链接库的头目录，对应属性是 `export_static_lib_headers` 和 `export_shared_lib_headers`。

更系统的 `Android.bp` 语法见 [androidbp 精读](<androidbp.md>)。

### 4.4 为什么可以直接使用 ProcessState？

main.cpp 还有一行：

```cpp
using ::android::ProcessState;
```

因为 `ProcessState` 定义在 Android 命名空间下。

类似：

```cpp
namespace android {

class ProcessState {
    // ...
};

}
```

如果没有 `using`，需要写成：

```cpp
android::ProcessState::initWithDriver(driver);
```

引入之后可以直接写：

```cpp
ProcessState::initWithDriver(driver);
```

这里的 `::` 是 C++ 的作用域解析运算符。

---

## 五、servicemanager 如何调用 ProcessState？

### 5.1 main 函数入口

源码位置：

[main.cpp:113](</home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/main.cpp#L113>)

```cpp
int main(int argc, char** argv) {

    // 省略

    const char* driver =
            argc == 2 ? argv[1] : "/dev/binder";

    sp<ProcessState> ps =
            ProcessState::initWithDriver(driver);

    ps->setThreadPoolMaxThreadCount(0);

    // 省略
}
```

先分析这几行 C++ 代码。

#### const char* driver

```cpp
const char* driver = "/dev/binder";
```

可以先类比 Java：

```java
String driver = "/dev/binder";
```

这里保存的是指向 C 风格字符串的指针。

#### `sp<ProcessState>`

```cpp
sp<ProcessState> ps;
```

`sp` 是 Android 自己实现的强引用智能指针，用于管理 Native 对象生命周期。

可以暂时类比：

```java
ProcessState ps;
```

只是 Java 对象主要由 GC 管理，Android Native 的 `sp` 通过引用计数管理对象。

#### ProcessState::initWithDriver()

```cpp
ProcessState::initWithDriver(driver);
```

它是一个静态成员函数。

类似 Java：

```java
ProcessState.initWithDriver(driver);
```

#### ps->setThreadPoolMaxThreadCount(0)

这是通过智能指针调用对象的成员函数。

类似 Java：

```java
ps.setThreadPoolMaxThreadCount(0);
```

### 5.2 查看 ProcessState.h

源码位置：

[ProcessState.h:45](</home/liang/Project/AAOS13/frameworks/native/libs/binder/include/binder/ProcessState.h#L45>)

```cpp
static sp<ProcessState> initWithDriver(
        const char* driver);
```

这里只是函数声明。

真正的实现位于：

[ProcessState.cpp:84](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L84>)

```cpp
sp<ProcessState> ProcessState::initWithDriver(
        const char* driver)
{
    return init(driver, true /*requireDefault*/);
}
```

因此，调用关系为：

```text
main.cpp
    │
    │ 通过 ProcessState.h 获得声明
    │ 通过 libbinder.so 找到实现
    ▼
ProcessState.cpp
    └── initWithDriver()
            └── init()
```

#### 实操：点击函数只跳到头文件怎么办？

在 [main.cpp:124](/home/liang/Project/AAOS13/frameworks/native/cmds/servicemanager/main.cpp#L124) 对函数名执行“转到定义或实现”（常见键位 `Ctrl + Alt + B`）。如果 IDE 只找到声明，先看行尾。这里的分号说明声明已经结束，函数体要去别处找。类外定义带有 `ProcessState::`，因此可以在 AAOS13 根目录执行：

```bash
rg -n 'ProcessState::initWithDriver\s*\(' frameworks/native/libs/binder
```

结果指向 `libs/binder/ProcessState.cpp:84`。同名文件也存在于 `libs/libhwbinder`，可以用调用方的头文件路径和 `shared_libs` 确认所属模块。这里的 `static` 表示可以通过类名调用，类外定义无需再写一次。它也没有需要查找的子类重写。

如果 `sp`、`RefBase` 同时标红，先检查 IDE 读到的头文件搜索路径。下面的命令只检查 Soong 是否生成了这两个源文件的编译记录，IDE 是否加载了这些记录需要单独确认。

```bash
rg -o 'frameworks/native/(cmds/servicemanager/main|libs/binder/ProcessState)\.cpp' \
    out/soong/development/ide/compdb/compile_commands.json | sort -u
```

### 5.3 ProcessState::init()

源码位置：

[ProcessState.cpp:101](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L101>)

核心代码：

```cpp
static std::once_flag gProcessOnce;

std::call_once(gProcessOnce, [&]() {

    if (access(driver, R_OK) == -1) {
        driver = "/dev/binder";
    }

    // 省略 fork 处理

    std::lock_guard<std::mutex> l(gProcessMutex);

    gProcess = sp<ProcessState>::make(driver);
});
```

这里重点理解两个地方。

#### std::call_once

保证初始化逻辑成功执行一次。

可以类比 Java 中的线程安全单例。

即使多个线程同时获取 `ProcessState`，正常情况下也只创建一个进程级实例。

#### `sp<ProcessState>::make(driver)`

作用是创建一个 `ProcessState` 对象，交给智能指针管理。

源码位置：

[StrongPointer.h:218](</home/liang/Project/AAOS13/system/core/libutils/include/utils/StrongPointer.h#L218>)

```cpp
sp<T> sp<T>::make(Args&&... args) {
    T* t = new T(std::forward<Args>(args)...);

    // 省略引用计数处理
}
```

把模板参数代入后，核心效果相当于：

```cpp
new ProcessState(driver);
```

这就会调用 `ProcessState` 的构造函数。

#### 第二次传入另一个设备路径会怎样？

`initWithDriver` 传入的 `true` 对应 `requireDefault`。首次传入非空路径时，初始化代码会检查可读性，必要时回退到 `/dev/binder`。之后再显式指定不同路径，会触发一致性检查，不能用它给现有单例换驱动。传入空指针则提前返回已有实例，尚未初始化时可能为空。

## 六、ProcessState 构造函数如何调用 open？

源码位置：

[ProcessState.cpp:485](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L485>)

```cpp
ProcessState::ProcessState(const char* driver)
      : mDriverName(String8(driver)),
        mDriverFD(-1),
        mVMStart(MAP_FAILED),
        // 省略其他成员初始化
        mThreadPoolStarted(false) {

    base::Result<int> opened = open_driver(driver);

    if (opened.ok()) {

        mVMStart = mmap(
                nullptr,
                BINDER_VM_SIZE,
                PROT_READ,
                MAP_PRIVATE | MAP_NORESERVE,
                opened.value(),
                0);

        // 省略错误处理
    }

    if (opened.ok()) {
        mDriverFD = opened.value();
    }
}
```

这里的语法：

```cpp
: mDriverName(String8(driver)),
  mDriverFD(-1),
  mVMStart(MAP_FAILED)
```

叫作 **C++ 构造函数成员初始化列表**。

从 Java 开发人员的视角，可以近似理解为：

```java
public ProcessState(String driver) {
    mDriverName = driver;
    mDriverFD = -1;
    mVMStart = MAP_FAILED;

    // 打开驱动
    int fd = openDriver(driver);

    // 建立内存映射
    // ...

    mDriverFD = fd;
}
```

沿着构造函数中的 `open_driver(driver)` 继续追踪。

### 6.1 open_driver() 是什么？

源码位置：

[ProcessState.cpp:452](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L452>)

```cpp
static base::Result<int> open_driver(const char* driver) {

    int fd = open(driver, O_RDWR | O_CLOEXEC);

    if (fd < 0) {
        return base::ErrnoError()
                << "Opening '" << driver << "' failed";
    }

    // 省略

    return fd;
}
```

注意一个容易忽略的细节。

**open_driver() 是 ProcessState.cpp 中定义的文件内部辅助函数。**

它不是 `ProcessState` 类的成员函数。

严格来说，其名称是：

```cpp
android::open_driver()
```

而不是：

```cpp
ProcessState::open_driver()
```

因为它定义在 `namespace android` 中，且这里的 `static` 使其具有内部链接属性。

现在到了最核心的问题。

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

这个 `open()` 到底从哪里来的？

---

## 七、open() 是如何引入的？

### 7.1 查看 ProcessState.cpp 顶部

源码位置：

[ProcessState.cpp:36](</home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L36>)

```cpp
#include <errno.h>
#include <fcntl.h>
#include <mutex>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
```

重点看下面几个头文件。

| 头文件 | 提供的接口 |
|---|---|
| `<fcntl.h>` | open、O_RDWR、O_CLOEXEC |
| `<unistd.h>` | close、read、write、access |
| `<sys/ioctl.h>` | ioctl |
| `<sys/mman.h>` | mmap、munmap |
| `<errno.h>` | errno 及错误码 |

所以，`open()` 的声明来自：

```cpp
#include <fcntl.h>
```

### 7.2 fcntl.h 在哪里？

本地的源码位置：

[bionic/libc/include/fcntl.h:136](</home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L136>)

```cpp
int open(const char* __path, int __flags, ...);
```

这就是 `open()` 的函数声明。

可以看到有三个部分：

```cpp
int open(
    const char* __path,
    int __flags,
    ...
);
```

| 参数 | 含义 |
|---|---|
| `__path` | 要打开的文件或设备路径 |
| `__flags` | 打开方式 |
| `...` | 可变参数，特定场景用于指定文件权限 |
| 返回值 | 文件描述符，失败返回 -1 |

因此，编译器看到下面的调用时，先检查参数和返回类型，再结合启用的声明决定具体调用哪个版本。

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

**两个参数为什么会选中 FORTIFY 的 open？** 沿头文件和本机编译结果看这四步。

1. [fcntl.h:136](</home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L136>) 声明了普通的 `open(path, flags, ...)`。省略号表示还可以传可变参数，因此普通声明也接受两个参数。
2. 启用 Bionic FORTIFY 时，[fcntl.h:250](</home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L250>) 会引入 [bits/fortify/fcntl.h:59](</home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L59>) 中专门接收 `pathname` 和 `flags` 的内联包装。这个包装用 `__overloadable` 参与 Clang 的重载选择。
3. 两个实参分别匹配包装的 `pathname` 和 `flags`。包装上的 `__pass_object_size` 让 Clang 优先选择这个两参数版本，而非普通的可变参数版本。Bionic 源码在 [fcntl.h:52](</home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L52>) 的注释中明确说明了这一目的。
4. 本机 `libbinder.so` 的反汇编在该调用点显示 `call __open_2@plt`，地址映射同时指向 FORTIFY 包装和 `open_driver`。这说明本次编译选中了包装，并走到了 `__open_2`。验证方法见第 9.5 节。

被选中的包装在目标 API 不低于 17 且 FORTIFY 运行期检查开启时调用 `__open_2`。后者检查 `flags` 是否要求额外的 `mode`，然后调用 `__openat`。这里的 `O_RDWR | O_CLOEXEC` 不要求 `mode`，因此可以继续打开设备。

两个参数只能说明两种声明都能接受该调用，**还要结合 FORTIFY 是否启用及编译条件**判断实际路径。未启用包装或不满足运行期检查分支时，调用目标可能不同。

### 7.3 为什么不需要通过对象调用？

因为 `open()` 是一个全局 C 函数。

它不是某个 C++ 类的方法。

```cpp
open(...);
```

也可以明确写成：

```cpp
::open(...);
```

后者表示从全局作用域查找。

Java 开发人员习惯于所有方法都属于某个类，而 C/C++ 允许函数独立存在。

### 7.4 O_RDWR 和 O_CLOEXEC 是什么？

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

在当前的 x86_64 编译目标中：

| 标志 | 值 | 作用 |
|---|---:|---|
| O_RDWR | `0x00002` | 以可读写方式打开 |
| O_CLOEXEC | `0x80000` | 成功执行 exec 时自动关闭描述符 |

两者通过按位或 `|` 组合：

```text
  0x00002
| 0x80000
─────────
  0x80002
```

因此，这段代码在该架构上等价于：

```cpp
int fd = open("/dev/binder", 0x80002);
```

注意，`O_CLOEXEC` 不会阻止 fork 时继承描述符，它作用于后续成功执行的 exec。

---

## 八、libbinder 为什么可以调用 libc 中的 open？

现在你已经知道了函数声明来自哪里。

但还有一个更深的问题。

**头文件只有声明，函数实现如何引入？**

### 8.1 open() 属于 Bionic

Android 使用自己的 C 标准库实现 Bionic。

其源码结构如下：

```text
bionic/
├── libc/
│   ├── include/
│   │   ├── fcntl.h
│   │   └── unistd.h
│   │
│   ├── bionic/
│   │   └── open.cpp
│   │
│   ├── SYSCALLS.TXT
│   └── Android.bp
│
├── libm/
├── libdl/
└── linker/
```

对应关系：

| 文件 | 作用 |
|---|---|
| `fcntl.h` | open 函数声明 |
| `open.cpp` | open 函数实现 |
| `Android.bp` | libc 构建配置 |
| `libc.so` | 编译生成的动态库 |

源码位置：

[bionic/libc/Android.bp:1127](</home/liang/Project/AAOS13/bionic/libc/Android.bp#L1127>)

可以找到：

```bp
"bionic/open.cpp",
```

最终参与 `libc.so` 的构建。

### 8.2 为什么 libbinder 的 Android.bp 没有显式声明 libc？

这是一个非常值得深入理解的问题。

因为 Android 的 Soong 构建系统会为普通 Android Native 动态库提供默认系统库依赖。

可以从 Soong 的两处配置追踪默认值。

[build/soong/cc/config/bionic.go:21](</home/liang/Project/AAOS13/build/soong/cc/config/bionic.go#L21>)

```go
bionicDefaultSharedLibraries = []string{
    "libc",
    "libm",
    "libdl",
}
```

以及：

[build/soong/cc/linker.go:391](</home/liang/Project/AAOS13/build/soong/cc/linker.go#L391>)

```go
if deps.SystemSharedLibs == nil &&
        !ctx.BazelConversionMode() {

    deps.SystemSharedLibs = append(
        deps.SystemSharedLibs,
        ctx.toolchain().DefaultSharedLibraries()...)
}
```

也就是说，在当前 Android 13 的常规 Bionic 构建配置下，即便没有手动写出：

```bp
shared_libs: [
    "libc",
]
```

Soong 也会按默认系统库配置引入 libc。

因此形成以下依赖关系：

```text
servicemanager
    │
    │ Android.bp 显式依赖
    ▼
libbinder.so
    │
    │ Soong 默认系统库依赖
    ▼
libc.so
    │
    ▼
Linux 系统调用
```

这就是为什么 `ProcessState.cpp` 能直接使用 `open()`。

---

## 九、用 ELF 产物验证库依赖与函数归属

上面是源码分析，下面看真实的二进制编译结果。

本文使用的 x86_64 模拟器产物位于：

```text
out/target/product/generic_car_x86_64/
```

### 9.1 验证 servicemanager 依赖 libbinder

在你的源码根目录执行：

```bash
cd /home/liang/Project/AAOS13

PRODUCT=out/target/product/generic_car_x86_64

readelf -d "$PRODUCT/system/bin/servicemanager" \
    | grep libbinder
```

实际结果：

```text
(NEEDED) Shared library: [libbinder.so]
```

说明 servicemanager 的 ELF 动态依赖中确实包含 libbinder。

### 9.2 验证 libbinder 依赖 libc

```bash
readelf -d "$PRODUCT/system/lib64/libbinder.so" \
    | grep libc.so
```

实际结果：

```text
(NEEDED) Shared library: [libc.so]
```

这就证明了：

```text
servicemanager → libbinder.so → libc.so
```

### 9.3 验证 ProcessState 函数在哪里实现

执行：

```bash
nm -DC "$PRODUCT/system/bin/servicemanager" \
    | grep initWithDriver
```

实际结果：

```text
U android::ProcessState::initWithDriver(char const*)@LIBBINDER
```

再执行：

```bash
nm -DC "$PRODUCT/system/lib64/libbinder.so" \
    | grep initWithDriver
```

实际结果：

```text
0000000000091480 T android::ProcessState::initWithDriver(char const*)@@LIBBINDER
```

这里有两个重要的符号：

| 标识 | 含义 |
|---|---|
| `U` | Undefined，当前模块引用了该函数，实现由其他模块提供 |
| `T` | Text，该函数实现在当前模块的代码段中 |

所以：

```text
servicemanager
    U ProcessState::initWithDriver
                  │
                  ▼
libbinder.so
    T ProcessState::initWithDriver
```

### 9.4 验证 open 函数在哪里实现

执行：

```bash
nm -DC "$PRODUCT/system/lib64/libbinder.so" \
    | grep -E ' (open|__open_2)@'
```

实际结果：

```text
U __open_2@LIBC
U open@LIBC
```

再查看 libc：

```bash
nm -DC "$PRODUCT/apex/com.android.runtime/lib64/bionic/libc.so" \
    | grep -E ' (open|__open_2)@'
```

对应结果：

```text
000000000006ae60 T __open_2@@LIBC
000000000006ac90 T open@@LIBC
```

由此可以确认：

```text
libbinder.so
    U open
    U __open_2
        │
        ▼
libc.so
    T open
    T __open_2
```

### 9.5 如何证明第 453 行具体调用了哪个符号？

`nm` 同时列出了 `open` 和 `__open_2`，只能说明整个库用到了它们。要判断某一行，先找调用指令，再用带调试信息的同版产物反查源码。沿用 9.1 的 `PRODUCT` 变量。

```bash
TOOLS=prebuilts/clang/host/linux-x86/llvm-binutils-stable
objdump -d "$PRODUCT/system/lib64/libbinder.so" | grep -B 2 'call.*<__open_2@plt>'
"$TOOLS/llvm-addr2line" -C -i -f -e "$PRODUCT/symbols/system/lib64/libbinder.so" 0x92910
```

`-C` 还原 C++ 函数名，`-i` 展开内联调用，`-f` 显示函数名。同一地址可以同时对应头文件里的内联函数和 `.cpp` 里的调用位置。重新编译后地址可能变化，要用当前产物中的 `call` 地址。这里使用 ELF 中的地址，无需设备运行时的加载基址。

## 十、运行时是怎么找到这些函数的？

这就涉及 Android 动态链接器。

Android 64 位进程使用的动态链接器通常称为 `linker64`。

源码目录：

[bionic/linker](</home/liang/Project/AAOS13/bionic/linker>)

当 init 启动 servicemanager 时，动态加载过程可以简化为：

```text
init
  │
  └── execve("/system/bin/servicemanager")
           │
           ▼
       Linux Kernel
           │
           ▼
        linker64
           │
           ├── 读取 ELF 动态依赖
           ├── 加载 libbinder.so
           ├── 加载 libc.so
           ├── 加载 libutils.so
           ├── 加载其他依赖库
           ├── 符号解析
           └── 重定位
                   │
                   ▼
           servicemanager main()
```

加载完成后，这些动态库都映射在 servicemanager 进程的虚拟地址空间中。

```text
servicemanager 进程
┌──────────────────────────────────┐
│                                  │
│  servicemanager 可执行代码        │
│      main()                      │
│           │                      │
│           ▼                      │
│  libbinder.so                    │
│      ProcessState()              │
│      open_driver()               │
│           │                      │
│           ▼                      │
│  libc.so                         │
│      __open_2()                  │
│      __openat()                  │
│                                  │
│  Heap / Stack                    │
└──────────────────────────────────┘
```

这里尤其要注意：

**servicemanager 调用 libbinder，libbinder 调用 libc，全部是同一个进程内的函数调用。**

这期间没有发生 Binder 跨进程通信。

---

继续阅读[下篇 · 从 open 到系统调用](02-从open到binder_open.md)，了解 Bionic 如何进入内核；再沿[内核处理](03-从系统调用到binder_open.md)追到 binder_open 和 fd 返回。
