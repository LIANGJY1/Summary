# Android 可执行文件

> 静态/动态链接、动态链接器、ELF 格式与魔数、内核装载机制、`ldd`/`readelf` 依赖分析及设备侧运行排查。

## 第一章 静态链接、动态链接与链接器

**Q1: [done] 静态链接与动态链接有什么区别？**

区别在库代码何时并入程序，以及运行时依赖什么：

1. **静态链接：**构建时把静态库（`.a`）的代码复制进可执行文件。库成员在链接时并入产物，启动通常不需要动态链接器解析这些依赖；若程序显式使用运行时装载等能力，仍可能依赖外部文件。
2. **动态链接：**构建时只记录依赖的共享库（`.so`）名单和待解析符号，库代码留在各 `.so` 里。启动时动态链接器先加载这些 `.so` 并解析符号，程序才进入入口。链接器和 `.so` 都是设备上独立的文件，缺一就无法启动。

AAOS 13 的 `init_first_stage` 静态链接、`init_second_stage` 动态链接，依据是启动时系统分区是否可用：

1. **首阶段静态：**动态链接器（`/system/bin/linker64`）和共享库都在系统分区，首阶段运行时 `/system` 尚未挂载，程序必须自包含。`init_first_stage` 设 `static_executable: true`（省略时 Soong 默认动态）。静态链接不意味着不依赖内核，也不妨碍主动加载共享库。
2. **系统阶段动态：**`init_second_stage` 未设 `static_executable: true`，Soong 按动态构建为 `/system/bin/init`。系统分区挂载后，动态链接器加载 Bionic 共享库，C 运行时再从 ELF 入口 `_start` 调用 `main()`。它也可链接静态库，`libinit` 即此例。

源码依据：AAOS 13 的 `system/core/init/Android.bp`、Soong `cc` 模块实现和 Bionic 启动代码。

**Q2: [done] .a 和 .so 有什么区别？**

两者都是供程序复用的现成代码（库）。打个比方：`.a`（静态库）像复印进自己的笔记本，自带内容、每人各一份。`.so`（共享库）像图书馆的书，大家共用、馆里必须有。

生成方式（都先把源码编译成 `.o`）：

- `.a`：`ar rcs libmath.a math.o` → 把 `.o` 打包成归档，不链接。
- `.so`：`gcc -shared -fPIC math.c -o libmath.so` → 链接成 ELF 共享库，`-fPIC` 让代码位置无关、可加载到任意地址。

进程序与存放：

- `.a`：构建时把代码复制进程序 → 设备上不需要 `.a`，每个程序各存一份。
- `.so`：运行时由动态链接器加载 → 设备上必须保留，一份供多程序共用，缺了程序起不来。

Android 里由 Soong 模块生成：

- `cc_library_static` → 产 `.a`
- `cc_library_shared` → 产 `.so`
- `cc_library` → 两种都产

首阶段 init 用 `.a`（系统分区未挂载，无 `.so` 可加载），系统阶段用 `.so`。

**Q3: [done] Android 中的动态链接器是什么，算程序还是库？**

是程序，不是库：内核装载动态可执行文件时按 `PT_INTERP` 先装入它并开始执行，由它加载依赖的共享库、解析符号，之后才进入主程序入口。Android 上它是 `/system/bin/linker64`（32 位设备为 `/system/bin/linker`），位于系统分区。

1. **它本身可以运行：**命令行接口为 `/system/bin/linker64 [--list] PROGRAM [ARGS...]`，`--list` 等价于 ldd。
2. **它不是链接期的库：**程序构建时链接的是 libc、libdl 等，从来不会链接 linker。它只在运行期负责加载共享库，dlopen、dlsym 等接口的底层逻辑也在它内部（libdl 只是转发）。
3. **共享库从哪加载：**按库名在搜索路径中查找，默认是 `/system/lib64`（32 位为 `/system/lib`），`/vendor/lib64`、`/odm/lib64` 等分区目录也在其中。
4. **文件形态是共享对象：**依赖全部静态并入，启动时不依赖任何外部库。
5. **位置：**Android 的 Bionic 动态链接器作为系统 ELF 解释器提供；系统分区不可用时，首阶段 init 不能依赖该解释器与系统共享库，因此使用静态链接产物。

依据：AAOS 13 的 `bionic/linker/`（`Android.bp`、`linker_main.cpp`）与构建系统。

**Q4: [learning] 如何用同一份源码对比静态链接与动态链接的 ELF 产物？**

用同一份源码分别动态和静态链接，再检查 ELF 程序头、动态段和依赖。不要预设文件大小或节大小；结果取决于编译器、C 库、优化和链接参数。

```bash
g++ -std=c++17 init.cpp -o init-dyn
g++ -std=c++17 -static init.cpp -o init-static
```

从三个方面对比：

1. **程序头：**`readelf -l` 查看动态可执行文件的 `INTERP`；静态链接产物通常没有该解释器段。
2. **动态依赖：**`readelf -d` 查看是否有 `NEEDED` 项。静态产物通常没有动态依赖段。
3. **符号：**用 `nm` 对比未定义引用与已定义符号；须注意符号可能被剥离、内联或优化，不能只凭单个符号下结论。

把实际命令、工具链版本和输出一并记录，才构成可复现实测。静态和动态链接的细节受平台 C 库与构建参数影响。

## 第二章 ELF 格式与内核装载

**Q5: [done] ELF 是什么，怎样查看它的类型和装载信息？**

ELF（Executable and Linkable Format，可执行与可链接格式）是 Linux 和 Android 装机器码的二进制文件格式。可执行程序、`.so` 共享库、`.o` 目标文件都是 ELF，你 JNI 用的 `libxxx.so` 就是。判断一个文件是否符合 ELF 格式，可检查开头 4 字节魔数 `7f 45 4c 46`；魔数只标识格式，不能证明文件可执行。紧随魔数的 `e_ident` 第 5 字节标识 32/64 位，第 6 字节标识字节序，第 7 字节标识 ELF 版本。

是 ELF 与不是 ELF：

- 可执行程序、`.so`、`.o`、`vmlinux`、core dump → 是 ELF（机器码）
- 文本（`.txt`、`.c`、`.java`、`.xml`）→ 不是
- 压缩包与容器（`.zip`、`.apk`、`.jar`、`.a`、`boot.img`）→ 不是
- 图片音视频、`.dex` 与 `.class` 字节码 → 不是

名字里“可执行”与“可链接”对应两套目录，这是理解 ELF 结构的关键：

- 节（section）→ 按内容分（代码、数据、符号），给链接器拼文件用
- 段（segment）→ 按装载分（搬哪些进内存、给什么权限），给内核装载用

一个段可打包多个节。常见节：`.text` 机器指令、`.data` 已初始化数据、`.bss` 未初始化数据、符号表。

文件头的类型字段（实测 `/bin/ls` 与 `libc.so` 均为 `DYN`）：

- `ET_REL` → `.o` 半成品，待链接
- `ET_EXEC` → 传统可执行文件（装载地址固定）
- `ET_DYN` → 共享库 `.so` 或 PIE（Position-Independent Executable，位置无关可执行文件），地址不固定
- `ET_CORE` → 进程崩溃转储

装载流程：内核读取程序头，把可加载段（`PT_LOAD`）映射进进程地址空间。动态可执行文件由 `PT_INTERP` 指定动态链接器，内核先启动它加载共享库、完成重定位，再进入程序入口。静态可执行文件没有解释器，由内核直接进入入口。

查看分两步，先判是不是 ELF，再看内部结构：

- `file 文件` → 快速判定，输出以 `ELF` 开头即是，还报架构（如 `ARM aarch64`）。设备侧 toybox 无 `file`，先 `adb pull` 到宿主再查。
- `readelf -h 文件` → 文件头（类型、架构、入口）
- `readelf -S 文件` → 节（链接视角）
- `readelf -l 文件` → 段（装载视角，含解释器）
- `readelf -d 文件` → 动态依赖（NEEDED 清单）

依据：ELF gABI、Linux `fs/binfmt_elf.c`、GNU Binutils readelf 文档；魔数与类型经宿主及 Android arm64 产物实测。

**Q6: [done] 为什么两种链接产物都能被内核直接执行，文件名为什么没有后缀，执行过程有什么区别？**

内核判断能否执行看文件内容与权限位，不看文件名：execve 认出文件头的 ELF 魔数、文件又带执行位，就进入装载，因此两个产物都能直接执行，也都不需要后缀。二者共用的校验相同，区别在内核接手后由谁完成装载。

1. **认内容不认名字：**ELF 文件开头是固定四字节魔数，内核据此和 program header 决定装载方式。后缀只是人类的阅读约定：Windows 用 `.exe` 标记可执行程序，Linux 与 Android 无此要求，平台二进制惯例不带后缀，改名不影响 execve 识别。
2. **共同的执行校验：**两个产物都经过 execve 的同一组检查——魔数有效、CPU 架构与宿主匹配、带执行位，任一不满足就拒绝装载。
3. **执行路径的区别：**

    1. **动态版：**内核先移交 PT_INTERP 记录的解释器（宿主为 `/lib64/ld-linux-x86-64.so.2`），由它加载各 NEEDED 共享库并解析符号后才进入程序入口；宿主缺其中任何文件就启动失败。
    2. **静态版：**内核直接映射它自身的可加载段并进入入口，全程不读外部库文件，因而能在系统分区尚未挂载的早期启动环境运行。

4. **执行成功不等于运行正确：**静态链接的首阶段 init 在宿主上能启动并打印日志，随后连续报 mount /proc、/sys、/dev 失败——宿主不是 initramfs 那种挂载点尚未建立的早期环境，普通进程也无 mount 权限。Mini_Android 的 `build/init` 是最小程序的旧产物，与 `build/init-static` 不同源，输出差异由源码决定，不由链接方式决定。

依据：宿主 Linux 的 execve 装载机制与 Mini_Android 项目实测输出。

**Q7: [done] Android 本机可执行文件、ELF、Soong 模块名和设备路径分别是什么？**

这里的“本机可执行文件”指可由 Linux 内核按 `exec` 机制启动的本机程序，Android 平台二进制常见为 ELF。普通进程通常通过 `execve` 或 `execveat` 请求内核装载。启动时内核也可用内部的 `kernel_execve` 启动 `/init`。APK 是应用包，不是本机可执行映像。系统创建或复用应用进程后，由 ART 加载并执行其中的 DEX。共享库虽常为 ELF，仍需动态链接器加载，不能独立启动。ELF 是文件格式，不等于可执行程序。Soong 模块名用于构建依赖，产物文件名和设备安装路径由构建配置决定。

1. **ELF：**描述二进制文件的格式。可执行程序和 `.so` 共享库都可能是 ELF，能否启动还取决于文件类型、CPU 架构、动态链接器及依赖库。
2. **Soong 模块名：**构建图中的名称，例如 `init_second_stage`。它不一定是最终文件名。
3. **产物名与路径：**`stem` 可将产物命名为 `init`，安装规则再决定它位于 ramdisk 还是 `/system/bin/init`。AAOS 13 的 `init` 就由不同模块生成并安装到不同位置。

## 第三章 依赖分析与运行排查

**Q8: [learning] ldd 的工作原理是什么，与 readelf -d 有什么区别？**

`ldd` 是 glibc 随附脚本，通过让动态链接器真正执行一次依赖解析，打印 ELF 在**当前宿主环境**实际会加载的共享库路径。`readelf -d` 则静态读取 ELF 动态段中的 `NEEDED` 名称，不执行任何代码。

1. **工作原理：**glibc 的 `ldd` 通过动态链接器解析并显示当前宿主环境下的依赖树。具体实现随 glibc 版本而异；不可把其内部环境变量或执行方式当成所有系统的统一接口。
2. **核心区别：**
    1. `readelf -d`：静态读取直接 `NEEDED` 名称，不解析完整依赖树；适合检查其他架构的 ELF。对不可信文件优先使用静态分析工具。
    2. `ldd`：显示当前宿主环境解析出的依赖树。Linux man-pages 警告不要对不可信可执行文件运行 `ldd`，部分实现可能执行其中代码。
3. **Android 场景：**Bionic linker 提供 `--list` 模式显示其解析结果，例如 `/system/bin/linker64 --list <程序>`。输出依赖目标设备的链接器配置和 namespace；跨设备时不等同于目标设备实测。

依据：glibc `ldd` 脚本源码、man-pages `ldd(1)`、Android Bionic `linker64`。

**Q9: [learning] Android ELF 文件存在但启动失败，应检查哪些条件？**

沿着内核 exec 装载和动态链接器解析两阶段检查；先看失败系统调用的 errno 与 linker 日志，再核对对应条件。

1. **文件和执行条件：**检查路径、文件类型、执行权限、所在文件系统的挂载选项及 SELinux 拒绝记录。`chmod +x` 不能绕过 `noexec` 或 SELinux 策略。
2. **ELF 兼容性：**用 `readelf -h` 检查 ELF 类型、机器架构和位数是否适配设备。格式损坏或架构不匹配会在内核装载阶段失败。
3. **解释器：**用 `readelf -l` 检查 `PT_INTERP` 路径是否存在于设备。解释器缺失时，文件本身存在仍可能由 `execve` 返回 `ENOENT`。
4. **共享库：**用 `readelf -d` 检查 `NEEDED`，再用目标设备的 Bionic linker `--list` 和 linker 日志确认依赖是否可解析。分区 linker namespace 会影响共享库可见性。

`PT_INTERP` 不存在/不可访问与共享库 namespace 不可见属于不同阶段，按对应错误分别定位；不要只凭“not found”推断目标 ELF 文件缺失。
