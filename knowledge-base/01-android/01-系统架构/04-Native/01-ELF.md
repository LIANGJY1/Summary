# 第 9 章　ELF

[上一章](../03-HAL/02-HAL交付.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-Bionic/01-体系架构.md)

> 静态/动态链接、动态链接器、ELF 格式与魔数、内核装载机制、`ldd`/`readelf` 依赖分析及设备侧运行排查。

## 第1节　链接方式与产物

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

## 第2节　可执行格式与装载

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

## 第3节　符号解析与导出

**Q8: [learning] C++ 的声明和定义如何关联？**

声明告诉编译器如何调用函数，定义提供实现，链接器将两者关联。以普通非内联函数为例：

```cpp
// Math.h：声明
int add(int a, int b);
// Math.cpp：定义
#include "Math.h"
int add(int a, int b) { return a + b; }
// main.cpp：调用
#include "Math.h"
int main() { return add(2, 3) == 5 ? 0 : 1; }
```

1. **声明与调用**：main.cpp 包含头文件，编译器据此检查参数和返回值，生成 main.o；此时无需看到函数体。
2. **编译定义**：Math.cpp 编译为 Math.o，提供 add 的实现。
3. **链接**：`clang++ main.o Math.o -o demo` 将调用与定义关联；缺少 Math.o 会报未定义符号。若实现位于共享库，动态链接器还须在运行时解析引用。

`#include` 引入头文件内容；`using android::ProcessState;` 只允许在当前作用域使用短名。两者都不能替代链接。

**Q9: [learning] extern "C" 如何影响符号名？**

链接器按符号名关联调用与实现。`extern "C"` 让 C++ 按 C 语言链接约定引用函数，使名字与汇编入口匹配。

以 Android 13 的 `open.cpp` 为例：

```cpp
extern "C" int __openat(int, const char*, int, int);
```

1. **声明**：分号表示这里没有函数体；编译器据此检查四个参数，并在目标文件中记录要查找的符号。
2. **对齐名字**：普通 C++ 声明在该 Clang 示例中产生 `_Z8__openatiPKcii`；加 `extern "C"` 后引用 `__openat`，与汇编的 `ENTRY(__openat)` 一致。
3. **链接验证**：用 `nm -u` 查看原始未定义符号，`nm -uC` 查看还原后的 C++ 名称。符号名匹配之外，参数类型和顺序也须与实现一致。

依据：Android 13 `bionic/libc/tools/gensyscalls.py`、Itanium C++ ABI。

**Q10: [done] call 执行是什么？**

`call` 是函数调用指令，用来跳转到目标函数并保存返回位置。在 x86_64 中，它将下一条指令的地址压入栈；目标函数执行 `ret` 时取出该地址，回到调用处继续执行。

以本机 libc.so 调用 `__openat` 为例：

```text
6aea1:  e8 5a cd 04 00   call b7c00 <__openat>
6aea6:  89 c3            mov %eax,%ebx
```

1. **编译与链接**：编译 `open.o` 时，`__openat` 的位置尚未确定，编译器留下重定位记录。链接器确定目标后，填入相对偏移 `0x4cd5a`。
2. **调用**：CPU 执行 `call`，把下一条指令地址 `0x6aea6` 压栈，再按“下一条指令地址 + 偏移”跳到 `0xb7c00`。
3. **返回**：`__openat` 执行完后，`ret` 从栈中取出 `0x6aea6`，回到调用方继续执行。相比之下，`jmp` 只跳转，不保存返回地址。

本例的 `call` 在用户态跳转。进入内核的是 `__openat` 中的 `syscall` 指令。跨共享库调用还可能经过 PLT 和 GOT。

依据：本机 `open.o` 重定位记录、`libc.so` 反汇编及 x86-64 System V ABI。

**Q11: [learning] 共享库如何控制符号导出？**

跨库按名称链接函数时，提供方须在动态符号表中提供可见定义；普通符号表存在该函数并不等于对外导出。

1. **公开接口**：Android 13 的 libc.so 在动态符号表中提供 open；`__open_2` 也供启用检查的调用者引用。
2. **内部入口**：`__openat` 的生成汇编含 `.hidden __openat`，仍可在 libc 内部调用，但不作为公开动态符号导出。
3. **验证**：`readelf --dyn-syms -W libc.so` 查看符号名和节索引；`UND` 表示外部引用。最终导出还受符号绑定与版本脚本控制。

依据：Android 13 `bionic/libc/libc.map.txt`、`bionic/libc/tools/gensyscalls.py`。

**Q12: [learning] 跨库调用如何找到函数地址？（PLT、GOT）**

以 AAOS 13 的 x86_64 产物为例，调用方先跳到本模块的过程链接表（Procedure Linkage Table，PLT），再按全局偏移表（Global Offset Table，GOT）中的地址进入目标库。

1. **链接时**：libbinder.so 中的调用指令指向本模块的 `__open_2@plt`。重定位记录指定需要为哪个符号填写哪个地址槽。
2. **装载时**：Android 动态链接器在依赖库中找到该符号，把 libc.so 中的实际函数地址写入对应槽位。重定位完成后，`PT_GNU_RELRO` 覆盖的范围会受到只读保护。
3. **执行时**：处理器执行 call，PLT 入口经 GOT 间接跳转到 libc 的 `__open_2`。此时仍在用户态。

在产物目录执行 `llvm-objdump -d libbinder.so | grep __open_2@plt` 查指令，再用 `llvm-readelf -rW libbinder.so | grep __open_2` 查 JUMP_SLOT 重定位。内联或库内直接绑定的函数可能没有对应跳转。

依据：Android 13 `bionic/linker/linker_relocate.cpp` 和 `linker_phdr.cpp`。

## 第4节　运行版本验证

**Q13: [learning] readelf 和 ldd 看到的依赖有何区别？**

readelf 静态查看动态段，ldd 展示当前环境中加载器解析的依赖树。分析 Android 产物时要明确运行工具的环境。

1. **查看声明**：`readelf -d` 列出直接 NEEDED 名称，适合跨架构初查，不会执行目标程序。
2. **解析依赖**：glibc 的 ldd 借助动态链接器解析依赖，结果受当前系统环境影响。对不可信文件应使用静态检查。
3. **目标设备**：在 Android 上可对可信程序使用 `/system/bin/linker64 --list <程序>` 查看 64 位加载器的解析结果。--list 请求列出依赖，省略后可能启动目标程序。

依据：man-pages ldd(1)、Android 13 的 Bionic linker。

**Q14: [learning] nm 是什么？**

`nm` 是查看目标文件符号表的命令行工具，可检查 `.o`、`.a`、`.so` 中有哪些符号，以及它们是已定义还是等待其他文件提供。LLVM 的对应工具是 `llvm-nm`。

以本机的 `open.o` 和 `libc.so` 为例：

```text
$ nm open.o
                 U __openat
0000000000000000 T __open_2

$ nm libc.so | grep -w __openat
00000000000b7c00 t __openat

$ nm -D libc.so | grep -w __openat
# 无输出
```

1. **看输出**：每行通常是符号值、类型字母和名称。`U` 表示未定义，`T` 表示已定义的全局代码符号，`t` 表示局部代码符号。其他常见类型有数据符号 `D`、`B`、`R` 和弱符号 `W`。
2. **看符号表**：默认查看普通符号表 `.symtab`，`-D` 查看动态符号表 `.dynsym`。本例中 `__openat` 在 libc 内部可见，但不在动态符号表中。动态符号表也可能包含未定义的外部引用，判断导出还要看符号状态和可见性。
3. **按需筛选**：`-u` 只列未定义符号，`-C` 将 C++ 修饰名还原为可读形式，`-A` 为每行添加文件名。普通符号表被 strip 移除后，可用 `-D` 查看保留的动态符号。

依据：本机 GNU nm 对 `open.o`、`libc.so` 的输出及 System V ELF 符号表规范。

**Q15: [learning] 如何查 ELF 依赖和符号归属？（readelf、nm）**

先查动态依赖确定需要哪些库，再查动态符号区分引用方和定义方。一个库出现在依赖表中，无法单独证明某个调用点使用了它的哪个函数。

在 AAOS 13 源码根目录检查同一份 x86_64 产品的三个产物。

```bash
p=out/target/product/generic_car_x86_64
sm=$p/system/bin/servicemanager
binder=$p/system/lib64/libbinder.so
libc=$p/apex/com.android.runtime/lib64/bionic/libc.so
readelf -d "$sm" | grep NEEDED
readelf -d "$binder" | grep NEEDED
nm -ADC "$sm" "$binder" | grep initWithDriver
nm -AD "$binder" "$libc" | grep -E ' (__open_2|open)(@|$)'
```

1. `readelf -d` 显示动态段。两次输出中的 `DT_NEEDED` 分别包含 libbinder.so 和 libc.so，确认两条直接依赖。
2. `nm -D` 查动态符号，`-A` 在每行标明文件名，`-C` 还原 C++ 名字。initWithDriver 在 servicemanager 中标为 `U`，表示引用外部定义，在 libbinder.so 中标为 `T`，表示代码段有定义。
3. libbinder.so 同时引用 open 和 __open_2，libc.so 提供相应实现。要定位某一行调用，还需结合反汇编和调试信息，方法见 [调用目标验证](#第5节　调用目标验证)。

这些命令检查磁盘上的产物。运行中的进程加载了哪一版，还要核对进程映射和构建标识。

**Q16: [learning] Android 可执行文件存在，为什么仍启动失败？**

沿着内核 exec 装载和动态链接器解析两阶段检查。先看失败系统调用的 errno 与 linker 日志，再核对对应条件。

1. **文件和执行条件**：检查路径、文件类型、执行权限、所在文件系统的挂载选项及 SELinux 拒绝记录。`chmod +x` 不能绕过 `noexec` 或 SELinux 策略。
2. **ELF 兼容性**：用 `readelf -h` 检查 ELF 类型、机器架构和位数是否适配设备。格式损坏或架构不匹配会在内核装载阶段失败。
3. **解释器**：用 `readelf -l` 检查 `PT_INTERP` 路径是否存在于设备。解释器缺失时，文件本身存在仍可能由 `execve` 返回 `ENOENT`。
4. **共享库**：用 `readelf -d` 检查 `NEEDED`，再用目标设备的 Bionic linker `--list` 和 linker 日志确认依赖是否可解析。分区 linker namespace 会影响共享库可见性。

`PT_INTERP` 不存在/不可访问与共享库 namespace 不可见属于不同阶段，按对应错误分别定位。不要只凭“not found”推断目标 ELF 文件缺失。

**Q17: [learning] 如何确认设备进程加载了哪一版共享库？**

先确认实际映射，再比对 Build ID。同名文件可能分别来自系统分区、APEX、应用包或更新目录。

以 `servicemanager` 为例，`readelf -d system/bin/servicemanager` 中的 `NEEDED` 能证明它声明依赖 `libbinder.so`。在有权限的调试机上读 `/proc/<pid>/maps`，核对路径、设备号和 inode。若显示 `(deleted)`，当前路径可能已经指向新文件。

用 `readelf -n` 比对实际装载版本与 `symbols/system/lib64/libbinder.so` 的 Build ID。无 ID 时回查该构建的制品清单。剥离调试信息会改变文件内容，两份文件的整体哈希可以不同。

## 第5节　调用目标验证

**Q18: [learning] 如何验证 open 的实际调用目标？**

先用反汇编确认调用指令跳到哪个符号，再用同一构建的调试信息把指令地址映射到源码行。若 open 已内联，还可以展开内联栈查看包装函数。

在 AAOS 13 源码根目录，以本地 x86_64 样本为例。

```bash
p=out/target/product/generic_car_x86_64
tools=prebuilts/clang/host/linux-x86/llvm-binutils-stable
objdump -d "$p/system/lib64/libbinder.so" | grep 'call.*<__open_2@plt>'
"$tools/llvm-addr2line" -C -i -f -e "$p/symbols/system/lib64/libbinder.so" 0x92910
```

1. `objdump -d` 反汇编。取 call 指令左侧的地址，右侧的 `__open_2@plt` 是多个调用点可以共用的跳转入口。若没有匹配项，继续查普通 open 或目标函数的反汇编。
2. `-e` 指定同版带调试信息的库，`-f` 显示函数名，`-C` 还原 C++ 名字，`-i` 展开内联调用层次。
3. 此样本的 `0x92910` 同时对应 `bits/fortify/fcntl.h:63` 和 `ProcessState.cpp:453` 的 open_driver。另一处 `0x9210f` 属于驱动特性查询，不能替代目标调用点。

这里用的是文件反汇编地址，无需加进程加载基址。换构建后重新选地址。该结果证明这份代码如何编译，实际是否执行还要看运行记录。
