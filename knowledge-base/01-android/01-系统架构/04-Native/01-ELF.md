# Android 可执行文件

> 静态/动态链接、动态链接器、ELF 格式与魔数、内核装载机制、`ldd`/`readelf` 依赖分析及设备侧运行排查。

## 第一章 静态链接、动态链接与链接器

**Q1: [done] 静态链接与动态链接有什么区别？**

静态链接在构建时把所需目标代码并入产物，动态链接则保留对共享库的依赖，运行时再解析。同一可执行程序可以同时使用两种库。

1. **静态链接**。产物运行时无需原静态库文件，但多个产物可能各自包含相同代码，更新这部分代码需要重新链接。
2. **动态链接**。多个程序可共享同一库的只读代码页，启动时必须能找到兼容的直接和间接依赖。
3. **启动阶段的取舍**。AAOS 13 首阶段 init 不能依赖尚未挂载的系统分区，因此构建为静态可执行程序。第二阶段 init 可使用动态链接器，同时仍静态链接 libinit。

依据：AAOS 13 的 system/core/init/Android.bp。

**Q2: [done] .a 和 .so 有什么区别？**

.a 是目标文件归档，.so 是可供动态链接器加载的共享对象。两者都能复用代码，但构建系统和设备端所需的文件不同。

1. **.a**。归档工具将多个 .o 收入一个文件，链接器通常按需抽取成员。设备运行程序时不需要原归档。
2. **.so**。库本身已完成链接，带有动态符号和重定位等信息。依赖它的程序运行时仍需能找到兼容实现。
3. **Soong 模块**。cc_library_static 生成静态库，cc_library_shared 生成共享库，cc_library 可按变体生成两者。

**Q3: [done] Android 中的动态链接器是什么，算程序还是库？**

Android 的 Bionic 动态链接器承担可执行文件解释器的角色。即使文件头类型是 ET_DYN，也不能据此把它当作普通业务共享库。

1. **启动时**。内核按 PT_INTERP 指定的路径映射链接器，例如 64 位程序常用 `/system/bin/linker64`。链接器自举后加载依赖、解析符号并把控制权交给程序入口。
2. **运行中**。程序通过 libdl 暴露的 dlopen、dlsym 等接口请求装载和查找，底层由链接器实现。
3. **路径边界**。库搜索受调用方命名空间限制。系统、厂商和应用程序未必能访问同一组目录。

依据：AAOS 13 的 bionic/linker/linker_main.cpp、bionic/libdl/。

**Q4: [done] 同一份源码的静态和动态链接产物怎样对比？**

固定源码、工具链、架构和优化级别，仅改变链接方式。以支持静态运行库的 Linux 宿主为例，同一源文件分别构建两个产物。

```bash
g++ init.cpp -o init-dyn
g++ -static init.cpp -o init-static
```

1. **控制变量**。-o 分别指定输出文件，避免默认输出互相覆盖。第二条额外的 -static 请求静态链接，缺少对应静态库时会失败。
2. **程序头**。对两份文件分别用 `readelf -l` 查看装载段。动态可执行文件通常有 INTERP，普通静态版没有。
3. **动态段**。`readelf -d` 显示直接依赖的 NEEDED 条目。静态位置无关程序也可能含动态段，不能仅按段是否存在或文件大小分类。

## 第二章 ELF 格式与内核装载

**Q5: [done] ELF 是什么，怎样查看它的类型和装载信息？**

ELF（Executable and Linkable Format）是目标文件、共享库、可执行程序和部分转储文件使用的二进制格式。开头四字节 `7f 45 4c 46` 只能识别格式，无法证明可执行。

1. **文件头**。`readelf -h` 显示位数、字节序、架构、入口和类型。ET_REL 常见于 .o，ET_EXEC 表示传统可执行文件，ET_DYN 可表示共享库或位置无关可执行文件，ET_CORE 表示转储。
2. **节**。`readelf -S` 展示链接视角的内容分类，如 .text、.data 和 .bss。
3. **段**。`readelf -l` 展示装载视角的映射和权限。一个 PT_LOAD 段可包含多个节，PT_INTERP 指定解释器。
4. **动态信息**。`readelf -d` 展示动态段，包括依赖库名等信息。它不负责在目标设备上解析实际路径。

依据：ELF gABI、Linux 的 fs/binfmt_elf.c、GNU Binutils 的 readelf 文档。

**Q6: [done] 静态和动态可执行文件为何都不需要后缀，内核如何启动它们？**

Linux 的 execve 按文件内容和执行条件选择装载方式。文件名后缀不参与 ELF 识别。

1. **共同检查**。核对执行权限、挂载限制、安全策略、文件格式及架构。内核按程序头映射可装载段。
2. **动态程序**。存在 PT_INTERP 时，内核先将控制权交给指定解释器，后者加载依赖、完成重定位，再进入主程序入口。
3. **静态程序**。没有解释器的常规静态程序直接进入自身入口。启动成功不保证后续操作成功，例如普通用户进程仍可能缺少挂载文件系统的权限。

**Q7: [done] Android 本机可执行文件、ELF、Soong 模块名和设备路径分别是什么？**

本机可执行文件是内核可装载的程序，ELF 是常见文件格式。构建模块名和设备路径还要分别从构建图和安装规则确认。

1. **执行方式**。普通原生程序可由 execve 启动。APK 是归档，应用通常由 Zygote 派生进程并经 ART 加载其中的代码。
2. **模块名**。例如 AAOS 13 的 init_second_stage 标识构建目标，不要求设备上存在同名文件。
3. **产物与路径**。该模块的输出名为 init，安装在 `/system/bin/init`。早期启动使用的 /init 来自不同构建目标。

## 第三章 符号表、可见性与 PLT/GOT

**Q8: [learning] C/C++ 源码编译链接生成 ELF 时，符号表、Name Mangling 与 extern "C" 如何工作？**

编译期每个源文件独立生成目标文件（`.o`），其中用符号表记录本文件定义的函数/变量地址（已定义符号）以及引用外部的符号（未定义符号），链接器随后按符号名把引用与定义绑定在一起。

1. **C++ 名称修饰（Name Mangling）**：C 语言不支持函数重载，符号名与源码名一致（如 `open`）。C++ 允许同名不同参的函数重载，编译器会按作用域与参数类型把函数名编码成唯一修饰名（如 `void foo(int)` 变为 `_Z3fooi`）。
2. **extern "C" 的作用**：在 C++ 文件中声明 `extern "C" int __openat(...)` 时，编译器对该符号禁用名称修饰，强制按未修饰的 C 符号名 `__openat` 生成引用或导出，使其能与纯 C 或汇编生成的标号精确匹配。
3. **验证方式**：使用 `nm -C` 或 `readelf -s` 可分别查看解码前后与原始的 ELF 符号名。

依据：Itanium C++ ABI、ELF 规范（System V ABI）。

**Q9: [learning] ELF 的符号可见性（default 与 hidden）和动态符号表 .dynsym 有什么关系？**

ELF 动态库对外暴露的接口存放在动态符号表 `.dynsym` 中，符号可见性（Visibility）决定一个符号是否导出到 `.dynsym` 并允许其他共享库在运行期解析。

1. **default 可见性**：符号写入 `.dynsym` 并对外可见，其他 `.so` 或可执行文件可通过动态链接或 `dlsym` 解析它（例如 `libc.so` 导出的公开函数 `open`）。
2. **hidden 可见性**：在源码用 `__attribute__((visibility("hidden")))` 或在汇编用 `.hidden <符号>` 标记。该符号在构建单个 `.so` 的静态合并阶段内部可见，但不会进入 `.dynsym` 对外导出，外部模块无法通过动态链接引用它。
3. **工程价值**：隐藏内部实现符号可缩小 `.dynsym` 体积、加快动态链接器启动解析速度，并防止外部绕过公开封装直接调用私有桩函数（如 Bionic 的 `.hidden __openat`）。

依据：ELF gABI（Symbol Visibility）、Android 13 `bionic/libc/tools/gensyscalls.py`。

**Q10: [learning] 什么是 PLT、GOT、重定位与 RELRO，调用共享库函数时如何跳转？**

共享库在运行期加载的虚拟地址因 ASLR 随机化而变化，代码段（`.text`）本身只读且须在多进程间共享，不能直接修改代码指令填入绝对地址。ELF 通过「重定位 + GOT + PLT」把可变地址集中隔离到独立数据表，实现位置无关代码（PIC）调用外部函数。

```text
业务代码 bl open@PLT → PLT 跳板段（读取 GOT 槽位地址并跳转）
                     → GOT 表项（动态链接器重定位后填入 libc.so 中 open 的真实运行地址）
                     → libc.so 的 open()
```

1. **GOT（Global Offset Table，全局偏移表）**：存放外部函数与全局变量真实运行地址的指针数组。动态链接器装载完共享库后执行重定位（Relocation），将目标符号的实际地址写入对应 GOT 槽位。
2. **PLT（Procedure Linkage Table，过程链接表）**：代码段中的短小跳板指令块，外部函数调用指令先跳到 PLT，再由 PLT 间接读取 GOT 槽位跳转到目标共享库。
3. **RELRO（Relocation Read-Only）**：安全加固机制。Android 上动态链接器默认在加载期即完成重定位，并将 GOT 等重定位区域经 `mprotect` 设为只读（Full RELRO），防止攻击者运行期篡改 GOT 劫持控制流。

依据：System V ABI（ELF Relocation / PLT / GOT），Android 13 `bionic/linker/linker.cpp`。

## 第四章 依赖分析与运行排查

**Q11: [learning] ldd 的工作原理是什么，与 readelf -d 有什么区别？**

readelf 静态查看动态段，ldd 展示当前环境中加载器解析的依赖树。分析 Android 产物时要明确运行工具的环境。

1. **查看声明**。`readelf -d` 列出直接 NEEDED 名称，适合跨架构初查，不会执行目标程序。
2. **解析依赖**。glibc 的 ldd 借助动态链接器解析依赖，结果受当前系统环境影响。对不可信文件应使用静态检查。
3. **目标设备**。在 Android 上可对可信程序使用 `/system/bin/linker64 --list <程序>` 查看 64 位加载器的解析结果。--list 请求列出依赖，省略后可能启动目标程序。

依据：man-pages ldd(1)、Android 13 的 Bionic linker。

**Q12: [learning] Android ELF 文件存在但启动失败，应检查哪些条件？**

沿着内核 exec 装载和动态链接器解析两阶段检查。先看失败系统调用的 errno 与 linker 日志，再核对对应条件。

1. **文件和执行条件：**检查路径、文件类型、执行权限、所在文件系统的挂载选项及 SELinux 拒绝记录。`chmod +x` 不能绕过 `noexec` 或 SELinux 策略。
2. **ELF 兼容性：**用 `readelf -h` 检查 ELF 类型、机器架构和位数是否适配设备。格式损坏或架构不匹配会在内核装载阶段失败。
3. **解释器：**用 `readelf -l` 检查 `PT_INTERP` 路径是否存在于设备。解释器缺失时，文件本身存在仍可能由 `execve` 返回 `ENOENT`。
4. **共享库：**用 `readelf -d` 检查 `NEEDED`，再用目标设备的 Bionic linker `--list` 和 linker 日志确认依赖是否可解析。分区 linker namespace 会影响共享库可见性。

`PT_INTERP` 不存在/不可访问与共享库 namespace 不可见属于不同阶段，按对应错误分别定位。不要只凭“not found”推断目标 ELF 文件缺失。
