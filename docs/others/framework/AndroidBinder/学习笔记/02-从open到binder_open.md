# 02 从 open 到 binder_open：进程怎样拿到 Binder 的 fd？

[上一篇 · 从 servicemanager 找到 open](01-从servicemanager到binder_open.md) · [Binder 总目录](../README.md)

`servicemanager` 启动时，`main()` 调用 `ProcessState::initWithDriver("/dev/binder")`。首次创建 `ProcessState` 时，构造函数调用 `open_driver()`，执行到 [ProcessState.cpp 第 453 行](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L453)。

```cpp
int fd = open(driver, O_RDWR | O_CLOEXEC);
```

**传进去的是路径 `/dev/binder`，拿回来的是一个整数 `fd`。** 中间发生了两次选择。内核先根据**系统调用号**找到通用的文件打开流程，再根据**设备路径**找到 Binder 驱动。驱动初始化成功后，内核把这次打开的文件登记到进程的文件描述符表里，返回表中的编号。

```text
① 用户空间    open_driver → __open_2 → __openat
                  ↓ syscall
② 内核入口    调用号 257 → openat → do_sys_open → do_sys_openat2
                  ↓
③ 文件系统    预留 fd → 解析 /dev/binder → 找到 binder_fops.open
                  ↓
④ Binder 驱动 binder_open → 把 binder_proc 关联到文件对象 → 返回 0
                  ↓
⑤ 返回进程    fd_install → 系统调用返回 fd → open_driver 拿到 fd
```

上图画的是 AAOS 13 x86_64 产物的**运行路径**。源码里还有两个疑问需要在构建时找答案。编译 `libbinder.so` 时，谁把 `open` 变成了对 `__open_2` 的调用？构建 `libc.so` 时，谁生成了 `__openat` 的函数体？

## 一、从 libbinder 到 libc：open 为什么调用 __open_2？

### 1.1 两份 fcntl.h 分别负责什么？

[ProcessState.cpp 第 37 行](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L37) 只写了 `#include <fcntl.h>`。顺着这个文件读到末尾，就能看到第二份同名头文件是怎样进来的。

| 文件 | 职责 | 读 open 时看哪里 |
|---|---|---|
| [bionic/libc/include/fcntl.h](/home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L136) | 对外的文件操作接口 | 声明普通的 `open`、`openat` 等函数，并提供打开标志 |
| [bionic/libc/include/bits/fortify/fcntl.h](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L29) | Bionic 内部的参数检查逻辑 | 声明 `__open_2` 等辅助函数，按条件定义带检查的内联包装。文件开头明确禁止直接包含它 |

[外层头文件第 250 行](/home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L250) 用下面三条预处理指令决定是否引入内部头文件。

```cpp
#if defined(__BIONIC_INCLUDE_FORTIFY_HEADERS)
#include <bits/fortify/fcntl.h>
#endif
```

行首的 `#` 表示这行交给预处理器处理。整段可以读成“如果已经定义了这个宏，就把内部头文件的内容引入这里”。

| 语法 | 预处理器做什么 |
|---|---|
| `#if defined(__BIONIC_INCLUDE_FORTIFY_HEADERS)` | `#if` 开始条件判断。`defined(宏名)` 在宏已定义时返回 1，未定义时返回 0。这里等价于 `#ifdef __BIONIC_INCLUDE_FORTIFY_HEADERS` |
| `#include <bits/fortify/fcntl.h>` | 条件成立时，按尖括号形式的头文件搜索路径查找该文件，在当前位置展开其内容。条件不成立就跳过这一行 |
| `#endif` | 结束这段条件判断，继续处理后面的内容 |

注意 `defined(X)` 只问“有没有定义”。即使写的是 `#define X 0`，`#if defined(X)` 仍成立，而 `#if X` 不成立。这一区别在下文判断运行时检查是否开启时会用到。

这项检查由构建配置控制。AAOS 13 的 [Soong 设备端默认编译参数](/home/liang/Project/AAOS13/build/soong/cc/config/global.go#L127) 包含 `-D_FORTIFY_SOURCE=2`。[sys/cdefs.h](/home/liang/Project/AAOS13/bionic/libc/include/sys/cdefs.h#L246) 在该值大于 0 且未运行 Clang 静态分析器时定义 `__BIONIC_FORTIFY`，进而[启用内部头文件](/home/liang/Project/AAOS13/bionic/libc/include/sys/cdefs.h#L324)。仅需辅助函数声明时也能包含它，所以判断包装是否生效要看 `__BIONIC_FORTIFY`。

### 1.2 FORTIFY 怎样发现参数错误？

**FORTIFY 是编译器与 Bionic 配合提供的 libc 调用检查机制。** 编译器能确定的错误，尽量在编译时指出。必须等到运行时才能判断的条件，由 libc 的辅助函数检查。不同接口检查的内容不同，`open` 这里检查的是创建文件时有没有传权限参数 `mode`。

先看普通声明 `int open(const char* path, int flags, ...)`。末尾的 `...` 允许第三个参数缺省。[普通实现](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L56) 看到创建标志就会读取第三个参数，却无法从 `...` 获知调用者究竟传了几个。FORTIFY 利用了编译器在调用处能看到的参数个数。

| 调用写法 | 编译器能确定什么 | 启用本次检查配置后的结果 |
|---|---|---|
| `open(path, O_CREAT)` | 明确要求创建文件，却只传了两个参数 | 编译时报缺少 `mode` |
| `open(path, flags)` | 只传了两个参数，标志可能到运行时才确定 | 交给 `__open_2` 检查实际标志 |
| `open(path, O_CREAT, 0600)` | 已提供第三个参数 | 三参数包装通过 `__open_real` 转给普通 `open` |

### 1.3 两个参数能匹配多个 open，Clang 怎么选？

读这行代码时要分清两个问题。**选中哪个 `open`，看实参和函数声明。选中的 `open` 把调用交给谁，看它函数体里的 `return`。** 这两件事在生成机器码之前就已确定。

**第一步，数实参，核对类型。** 在 `open(driver, O_RDWR | O_CLOEXEC)` 中，`driver` 是 `const char*`。`O_RDWR` 表示读写打开，`O_CLOEXEC` 表示成功执行 `exec` 后自动关闭 fd。中间的 `|` 是按位或，整个表达式只产生一个 `int`。所以 Clang 要匹配的是 `open(const char*, int)`。

**第二步，比较同名候选函数。** 多个函数同名时，编译器根据实参选择最合适的版本，这叫重载决议。把[普通声明](/home/liang/Project/AAOS13/bionic/libc/include/fcntl.h#L136)和 [FORTIFY 声明](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L47)放在一起看，下面只保留与本次选择有关的部分。

```cpp
int open(const char* path, int flags, ...);                        // A 普通版本
int open(const char* const __pass_object_size path, int flags);    // B 两参数包装
int open(const char* const __pass_object_size path, int flags,
         mode_t mode);                                            // C 三参数包装
```

- **先排除 C。** 它必须收到第三个参数 `mode`。头文件中用于报告参数过多的版本也至少需要三个参数。
- **A 和 B 都能匹配。** A 的 `...` 可以接收零个额外参数，所以两者的前两个参数都能直接匹配。单靠参数个数还无法选出 B。
- **最终选 B。** Bionic 用 `__overloadable` 声明这些重载，并在 B 的路径参数上加了 `__pass_object_size`。[源码第 52–56 行](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L52) 明确说明，这个属性让 Clang 在本次匹配中优先选择 B。这里没有用它检查路径长度。

**第三步，读 B 的函数体。** [两参数包装第 62–66 行](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L62) 决定接下来调用哪个函数。

```cpp
#if __ANDROID_API__ >= 17 && __BIONIC_FORTIFY_RUNTIME_CHECKS_ENABLED
    return __open_2(pathname, flags);
#else
    return __open_real(pathname, flags);
#endif
```

这里的 `&&` 要求两个条件同时成立。预处理器早在 Clang 比较重载之前，就已根据构建配置保留其中一个分支。

- **本次构建**的目标 API 至少为 17，运行时检查宏的值为 1，因此 B 的函数体里只留下 `return __open_2(...)`。
- 若目标 API 低于 17，或运行时检查宏值为 0，就只留下 `return __open_real(...)`。[__RENAME(open)](/home/liang/Project/AAOS13/bionic/libc/include/bits/fortify/fcntl.h#L38) 让这个名字链接到 libc 的普通 `open`，避免再次选中包装。

最后，编译器把 B 的函数体[内联到调用处](/home/liang/Project/AAOS13/bionic/libc/include/sys/cdefs.h#L288)，省去单独调用 B 的一步。这就是上一篇第 9.5 节能直接看到 `call __open_2@plt` 的原因。

```cpp
// ProcessState.cpp 中的源码
int fd = open(driver, O_RDWR | O_CLOEXEC);

// 本次编译后，跨库调用的效果相当于
int fd = __open_2(driver, O_RDWR | O_CLOEXEC);
```

### 1.4 __open_2 检查通过后，为什么改调 __openat？

执行到 [libc 的 __open_2](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L70) 时，函数入口本身已经说明调用者没有传 `mode`。它只需判断当前标志是否要求提供权限。以下省略文件描述符跟踪逻辑。

```cpp
int __open_2(const char* pathname, int flags) {
    if (needs_mode(flags))
        __fortify_fatal("open: called with O_CREAT/O_TMPFILE but no mode");
    return __openat(AT_FDCWD, pathname, force_O_LARGEFILE(flags), 0);
}
```

如果 [needs_mode](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L47) 检测到 `O_CREAT` 或完整的 `O_TMPFILE`，FORTIFY 会终止进程。本次打开的是已有设备，检查通过。64 位构建保留原来的标志，最后一行等价于下面的调用。

```cpp
return __openat(AT_FDCWD, "/dev/binder", O_RDWR | O_CLOEXEC, 0);
```

`openat` 还能相对于指定目录打开文件，所以第一个参数用来指定起点。Bionic 补入 `AT_FDCWD`，表示从当前工作目录开始。本次路径以 `/` 开头，内核忽略起点。末尾的 `0` 占据 `mode` 的位置，本次不创建文件，内核也用不到它。

## 二、从 libc 到内核：__openat 如何发起系统调用？

**`__openat` 是 libc 内部的系统调用桩（syscall stub）。** 这是一小段与 CPU 架构有关的汇编代码。它按内核约定摆放参数、写入系统调用号、执行进入内核的指令，并在返回时处理错误码。

```text
构建 libc.so 时   SYSCALLS.TXT → gensyscalls.py → 汇编文件 → libc.so 中的 __openat
运行进程时        __open_2 → __openat → syscall → 内核按调用号分发 → openat
```

### 2.1 构建期：open.cpp 只有声明，__openat 的函数体从哪里来？

在 [open.cpp 第 37 行](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L37) 可以看到下面这行代码。

```cpp
extern "C" int __openat(int, const char*, int, int);
```

给四个参数补上名字，再和上一节的调用对照着看。

```cpp
// 声明：告诉编译器，这个函数怎么用
extern "C" int __openat(int dirfd, const char* path, int flags, int mode);

// 调用：在 __open_2 里，把这次打开设备的具体参数传进去
__openat(AT_FDCWD, "/dev/binder", O_RDWR | O_CLOEXEC, 0);
```

**声明只说“怎么调用”。** 函数名前的 `int` 表示返回一个整数，括号里依次是起始目录、路径、打开标志和权限。读到下一行调用时，编译器就能按位置检查四个参数的类型，并生成调用指令。至于函数内部怎么打开文件，要看带有实际执行指令的**函数体**。

**还没看到函数体，调用指令往哪里跳？** 编译 `open.cpp` 时，编译器可以先把目标地址留给链接器填写，并记下要找的函数名 `__openat`。等汇编代码也编译好，链接器就能按这个名字找到函数入口，确定跳转位置。

**为什么还要写 `extern "C"`？** 源码里写的函数名，和编译后交给链接器查找的名字，可能不一样。后者叫**符号名**。

[汇编文件第 1090 行](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090) 写的是 `ENTRY(__openat)`，它提供的入口名就是 `__openat`。调用方能找到它吗？用 AAOS 13 的 Clang 编译一段最小示例，保持调用写法不变，只改声明的开头，结果如下。

| C++ 里的声明 | 编译后要找的符号名 | 能找到这个汇编入口吗？ |
|---|---|---|
| `int __openat(int, const char*, int, int);` | `_Z8__openatiPKcii` | 不能，名字不同 |
| `extern "C" int __openat(int, const char*, int, int);` | `__openat` | 能，名字完全一致 |

第一行为什么多出一串字符？C++ 允许多个函数同名，例如 `f(int)` 和 `f(double)`。为了让链接器分得清，编译器会把参数类型也编码进符号名。这里加上 `extern "C"`，就是告诉编译器“这个函数按 C 的规则命名，直接去找 `__openat`”。**调用时仍然传原来的四个参数，函数体仍然用汇编实现。**

**调用者和函数体分开编译，链接时才接到一起。** 以 x86_64 为例，构建 `libc.so` 时有两条路径。

```text
open.cpp          → C++ 编译 → 目标文件里有一处对 __openat 的调用 ─┐
                                                                ├→ 链接成 libc.so
SYSCALLS.TXT → 生成 .S → 汇编 → 目标文件里有 __openat 的实现 ──────┘
```

第一条路径就是上一节的 `__open_2`。沿第二条路径看，关键是弄清一行文本怎样变成能执行的指令。

#### 第一步，读懂描述表里的两个名字

[Bionic 的 SYSCALLS.TXT 第 147 行](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L147) 给出了这条记录。

```text
int __openat:openat(int, const char*, int, mode_t) all
```

这是构建工具读取的一条记录。冒号把**给 libc 调用的函数名**和**向 Linux 请求的服务名**分开了。

| 描述表中的内容 | 生成时的用途 | 在本例中能看到什么 |
|---|---|---|
| `int __openat` | 描述返回类型，指定汇编函数名 | `ENTRY(__openat)`，与 `open.cpp` 中的名字一致 |
| `:openat` | 根据 Linux 系统调用名拼出调用号宏 | `__NR_openat`，在 x86_64 上展开为 257 |
| `(int, const char*, int, mode_t)` | 描述四个参数，供脚本判断如何传参 | 第四个参数 `mode` 需要换一个寄存器 |
| `all` | 这条记录适用于脚本支持的所有架构 | 构建 x86_64 和 ARM64 时都使用这条记录，各自生成对应汇编 |

为什么要生成？许多系统调用都要准备参数、写入调用号、执行进入内核的指令，再检查返回值。同一架构下这些步骤大多相同。Bionic 把共用步骤写成模板，每个系统调用只需在表里列出自己的名字和参数。

#### 第二步，Android.bp 让脚本生成汇编文件

[Android.bp 的 genrule](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1334) 定义了生成文件的规则。下面只保留与输入、工具和输出有关的属性。

```bp
genrule {
    name: "syscalls-x86_64.S",
    srcs: ["SYSCALLS.TXT"],
    tool_files: [":bionic-gensyscalls"],
    cmd: "$(location :bionic-gensyscalls) x86_64 $(in) > $(out)",
    out: ["syscalls-x86_64.S"],
}
```

读 `cmd` 时，把 `$(location :bionic-gensyscalls)` 换成[脚本路径](/home/liang/Project/AAOS13/bionic/libc/tools/Android.bp#L12)，把 `$(in)` 和 `$(out)` 换成输入、输出文件。省略构建目录后，可以把它读成下面这条命令。

```bash
python3 tools/gensyscalls.py x86_64 SYSCALLS.TXT > syscalls-x86_64.S
```

`x86_64` 指定要生成哪种架构的指令，`>` 把脚本打印的内容写入文件。**一个 `.S` 文件包含该架构的许多系统调用入口。** 要找我们的函数，打开本机生成的 [syscalls-x86_64.S](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090)，搜索 `ENTRY(__openat)`。

#### 第三步，对照脚本看 __openat 怎样生成

[gensyscalls.py](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L385) 把冒号左边的名字存为 `func`，右边的名字存为 `name`，参数列表存为 `params`。[x86_64 生成函数](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L300) 用这三项拼出函数体。

| 脚本读到的值 | 生成的汇编 | 这一步解决什么问题 |
|---|---|---|
| `func = "__openat"` | `ENTRY(__openat)` | 给调用者提供同名函数入口 |
| `params` 中有四个参数 | `movq %rcx, %r10` | 普通函数用 `rcx` 传第四个参数，内核要求用 `r10` |
| `name = "openat"` | `movl $__NR_openat, %eax` | 让内核知道请求的是哪项服务 |

随后脚本补上 [x86_64 共用模板](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L121) 中的 `syscall`、错误处理和返回指令。到这里得到的还是汇编源文件。汇编前，预处理器根据 [x86_64 头文件](/home/liang/Project/AAOS13/bionic/libc/kernel/uapi/asm-x86/asm/unistd_64.h#L278) 把 `__NR_openat` 展开为 257，汇编器再将指令转换成机器码。

#### 第四步，链接器把调用和实现接起来

[libc_syscalls](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1346) 是一个静态库模块。它在 x86_64 分支写了 `srcs: [":syscalls-x86_64.S"]`。这里开头的 `:` 表示引用第二步那个生成模块的输出。因此 Soong 会先生成 `.S` 文件，再将它汇编成目标文件，收进静态库。

沿 `whole_static_libs` 可以追踪这份目标代码怎样进入共享库。下面的箭头表示右侧模块纳入左侧的目标代码。

[libc_syscalls](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1363) → [libc_nopthread](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1480) → [libc_common](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1501) → [libc_common_shared](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1572) → [libc.so](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1683)

链接器现在能把 `open.cpp` 对 `__openat` 的引用和汇编提供的同名入口对应起来。查看本机 `generic_car_x86_64` 的 `libc.so`，在 `__open_2` 中能看到下面这条指令。

```asm
6aea1: callq 0xb7c00 <__openat>
```

这就回到了运行时。CPU 从 `__open_2` 直接跳到同一个 `libc.so` 里的 `__openat`。此时仍在用户态。下一节从地址 `0xb7c00` 开始，看哪条指令真正进入内核。

### 2.2 运行期：执行 __openat，切换到内核态

当 `__open_2` 调用 `__openat` 时，CPU 直接执行已经编进 libc 的机器指令。对照本机生成的 [syscalls-x86_64.S 第 1090 行](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090)，进入内核前只有三条指令。

```asm
ENTRY(__openat)
    movq    %rcx, %r10            # 第四个参数 mode 放到内核约定的位置
    movl    $__NR_openat, %eax    # 写入 openat 的系统调用号 257
    syscall                       # CPU 切换到内核态
```

本机 `generic_car_x86_64` 的 `libc.so` 反汇编中，第二条指令已变成 `movl $257, %eax`，紧接着就是 `syscall`。

前三个参数已经在正确的寄存器里。第四个参数原来在 `rcx`，但 `syscall` 要用它保存返回地址，所以先把参数移到 `r10`。[__NR_openat](/home/liang/Project/AAOS13/bionic/libc/kernel/uapi/asm-x86/asm/unistd_64.h#L278) 的值告诉内核这次要做什么。

### 2.3 内核分发：从调用号 257 找到 openat

**CPU 怎么知道跳到哪里？** Linux 在 [初始化 CPU](/home/liang/Project/AAOS13_kernel/common/arch/x86/kernel/cpu/common.c#L1791) 时，已将统一入口 `entry_SYSCALL_64` 的地址写入专用寄存器 `MSR_LSTAR`。执行 `syscall` 时，CPU 先跳到这个入口。

**统一入口怎么知道要打开文件？** [入口汇编](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/entry_64.S#L87) 保存用户态寄存器，把调用号交给 [内核分发函数](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/common.c#L40)。本地 Linux 5.15 的调用顺序如下。

```text
entry_SYSCALL_64
  → do_syscall_64 → do_syscall_x64     检查调用号范围
  → sys_call_table[257]                查出函数地址
  → __x64_sys_openat                   取出四个参数
  → do_sys_open → do_sys_openat2       执行通用打开流程
```

[系统调用表](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/syscalls/syscall_64.tbl#L268) 把 257 对应到 `sys_openat`，[建表代码](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/syscall_64.c#L14) 加上 `__x64_` 前缀。在 [fs/open.c](/home/liang/Project/AAOS13_kernel/common/fs/open.c#L1262) 搜索 `SYSCALL_DEFINE4(openat, ...)` 就能看到处理逻辑。这里的 4 表示四个参数。

**两张表通过系统调用号对应起来。** Bionic 的 `SYSCALLS.TXT` 在构建时决定生成什么代码，内核的 `sys_call_table` 在运行时按编号选择处理函数。这里内核收到的是 257 和四个参数，无需读取 `SYSCALLS.TXT`。

到这里，打开普通文件和打开 Binder 设备走的还是同一条路。**接下来才轮到路径 `/dev/binder` 决定调用哪个驱动。**

## 三、文件系统：路径怎样选中 binder_open？

### 3.1 先预留 fd，再查找设备

[do_sys_openat2](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L1233) 先做两件事。以下只列成功路径。

```c
fd = get_unused_fd_flags(how->flags);         // 假设预留到编号 7
struct file *f = do_filp_open(dfd, tmp, &op); // 打开文件，成功后得到文件对象
```

`fd` 是当前进程文件描述符表的下标。此时编号 7 已预留，文件还没打开。第二行调用 Linux 的虚拟文件系统（VFS），这里要分清已有的设备节点和本次新建的文件对象。

- **设备节点 `inode`** 代表路径指向的设备，记录这个设备支持哪些操作。
- **文件对象 `struct file`** 代表本次打开，保存这次打开使用的操作表和驱动状态。

沿 [do_filp_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/namei.c#L3580) 继续追，`path_openat → do_open` 解析路径并检查访问权限，随后 [vfs_open → do_dentry_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L956) 取出设备节点上的操作表。

### 3.2 沿操作表找到驱动函数

为什么这个节点的打开函数恰好是 `binder_open`？在进程打开设备之前，系统已经建立了以下关系。

```text
/dev/binder
  → /dev/binderfs/binder       init 创建的符号链接指向这里
  → inode->i_fop               节点保存的操作表地址
  → binder_fops.open           表中负责“打开”的函数
  → binder_open
```

[init.rc](/home/liang/Project/AAOS13/system/core/rootdir/init.rc#L268) 挂载 binderfs 并创建符号链接。[binderfs 创建节点时](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binderfs.c#L158) 写入 `inode->i_fop = &binder_fops`，而 [binder_fops](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L6446) 中的 `.open = binder_open` 保存了函数地址。

现在回到 [do_dentry_open](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L804)。把这张表代入，下面三行就能解释 VFS 如何调用驱动。

```c
f->f_op = fops_get(inode->i_fop);  // 取得 binder_fops
open = f->f_op->open;              // 取出 binder_open 的函数地址
error = open(inode, f);            // 相当于 binder_open(inode, f)
```

这里的 `open` 是内核里的局部函数指针。它与文章开头的 libc 函数同名，但这一次调用已经进入 Binder 驱动。

## 四、Binder 驱动：binder_open 为这次打开保存了什么？

[驱动的 binder_open](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5558) 收到两个对象。设备节点告诉它打开了哪个 Binder 设备，文件对象让它有地方保存本次打开的状态。

驱动分配一个 `binder_proc`，记录进程信息，关联设备所属的 Binder 通信域，并初始化接收缓冲区分配器。驱动通过[这行赋值](/home/liang/Project/MyProject/AAOS13_study/common/drivers/android/binder.c#L5611)把状态关联到文件对象。

```c
filp->private_data = proc;
```

`filp` 就是 VFS 传进来的文件对象 `f`，`proc` 指向新建的 `binder_proc`。从此，只要找到这个文件对象，驱动就能取回本次打开建立的状态。

**驱动完成初始化后返回 0，表示成功。** 它不用分配 fd，内核在调用驱动之前已经预留了编号 7。

## 五、返回进程：驱动返回 0，为什么 open 得到 7？

沿原路返回时，每一层交给上层的结果不同。

| 返回位置 | 返回什么 | 接下来发生什么 |
|---|---|---|
| `binder_open → do_dentry_open` | 状态码 `0` | VFS 确认驱动初始化成功 |
| `do_filp_open → do_sys_openat2` | 文件对象 `f` | [fd_install(fd, f)](/home/liang/Project/MyProject/AAOS13_study/common/fs/open.c#L1241) 把它放进进程文件描述符表的第 7 项 |
| 内核 → `__openat → __open_2 → open_driver` | 文件描述符 `7` | CPU 返回用户态，最初那行代码得到 `fd = 7` |

如果 `do_filp_open` 失败，内核释放预留的编号。libc 把内核返回的负错误码转换为 `-1`，并设置 `errno`。

成功时，最初的路径已经换成了进程可以反复使用的编号。看 [open_driver 的下一次操作](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L458) 就能理解这次打开的意义。

```cpp
ioctl(fd, BINDER_VERSION, &vers);
```

这里无需再传 `/dev/binder`。内核用 fd 取出文件对象，就能同时找到**处理命令的函数**和**处理命令所需的状态**。

```text
fd 7 → struct file
       ├─ f_op → binder_fops.unlocked_ioctl → binder_ioctl
       └─ private_data → binder_proc
```

到这里，`open` 已经完成。接下来可以沿 [ioctl](../06-ioctl全链路.md) 看驱动如何返回协议版本，或沿 [mmap](../05-mmap与一次拷贝.md) 看进程如何建立事务接收区。

---

## 架构对照：换到 ARM64 车机，哪一段会变？

在同样使用 binderfs 的前提下，主要变化集中在第二节。[Bionic 的 ARM64 模板](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L69) 把四个参数保留在 `x0～x3`，将 [openat 的调用号 56](/home/liang/Project/MyProject/AAOS13_study/common/include/uapi/asm-generic/unistd.h#L183) 放入 `x8`，执行 `svc #0` 进入内核。[异常入口](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/entry-common.c#L615) 识别系统调用后，[do_el0_svc](/home/liang/Project/MyProject/AAOS13_study/common/arch/arm64/kernel/syscall.c#L178) 读取 `x8` 并按号分发。随后同样进入 `do_sys_open`。

> 本文对照 AAOS 13 的 `generic_car_x86_64` 产物。x86_64 入口取自 `AAOS13_kernel/common`，ARM64 入口及 binderfs 流程取自 `AAOS13_study/common` 学习副本，未核对运行中设备的内核版本。
