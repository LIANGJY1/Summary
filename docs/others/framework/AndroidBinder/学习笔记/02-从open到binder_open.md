# 02 从 open 到系统调用：Bionic 如何进入内核？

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

### 2.1 编译器知道 __openat 是系统调用吗？

**不知道，也不需要知道。** 编译 `open.cpp` 时，Clang 看到的只是一个普通的 C 函数声明。它不知道 `__openat` 内部有 `syscall` 指令，也不会为它生成特殊代码。**“系统调用桩”说的是这个函数体内部做了什么，不是说调用它的方式特殊。** 只要双方遵守同一套函数调用约定（C ABI），编译器就把 `__openat` 当成和 `strlen` 一样的普通函数，生成一条普通的 `call`。

名字开头的 `__` 也只是 Bionic 内部符号的命名习惯，编译器不会根据双下划线推断“这是系统调用”。

#### 谁需要知道“这是系统调用”？

把一次调用拆给四个角色看，答案就清楚了。

| 角色 | 它看到的是什么 | 需要区分系统调用和普通函数吗 |
|---|---|---|
| 调用方编译器（Clang 编译 `open.cpp`） | 函数原型和调用约定 | **不需要**。只检查参数类型，按 C 约定摆好参数，再生成 `call` |
| 链接器（ld.lld） | 未解析的符号名 `__openat` | **不需要**。只把 `call` 的目标填成汇编提供的同名入口，不关心里面有什么指令 |
| 桩的生成者（[x86_64_genstub](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L298)） | 内核系统调用约定 | **必须知道**。它负责写调用号、换寄存器、写 `syscall`、转换错误码 |
| CPU（运行时执行机器码） | 一条条具体指令 | **按指令区分**。执行 `call` 留在用户态；执行到 `syscall` 才进入内核态 |

换句话说，**“怎么进内核”被完整封装在 `__openat` 的函数体里，对调用方透明。** 这也是 `open.cpp` 只写一行 `extern "C"` 声明就能调用它的原因。

#### 用真实机器码看：一条 `call` 和一条 `syscall` 差在哪？

反汇编本机 `libc.so` 中的 `__open_2` 和 `__openat`（地址与本节一致，`__openat` 入口在 `0xb7c00`），把两段拼在一起看。源码分别对应 [open.cpp 第 72 行](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L72) 的调用和 [syscalls-x86_64.S 第 1090 行](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090) 的桩（右边 `#` 后列出了关键指令的机器码）。

```asm
# ① __open_2 中：编译器按 C 约定摆放参数（第3个参数 flags 已在 edx），再发普通调用
   6ae97:  mov    %rdi,%rsi                        # 参数2 path → rsi
   6ae9a:  mov    $0xffffff9c,%edi                 # 参数1 AT_FDCWD(-100) → edi
   6ae9f:  xor    %ecx,%ecx                        # 参数4 mode=0 → ecx
   6aea1:  call   b7c00 <__openat>   # e8 5a cd 04 00  # 普通 call：用户态 → 用户态

# ② __openat 中：普通函数的外壳，里面包了一条进入内核的指令
   b7c00:  mov    %rcx,%r10          # 49 89 ca        # 参数4 从 rcx 换到内核要求的 r10
   b7c03:  mov    $0x101,%eax        # b8 01 01 00 00  # 0x101 = 257，调用号写入 eax
   b7c08:  syscall                   # 0f 05           # 只有执行到这里，CPU 才进入内核态
   ...
   b7c16:  call   b71e0 <__set_errno_internal>         # 普通 call：出错时写 errno，仍在用户态
   b7c1b:  ret                     # c3                # 普通返回：弹栈回到 __open_2
```

看这两段就能回答“差在哪”：

| 对比项 | `call __openat`（普通函数调用） | `syscall`（系统调用指令） |
|---|---|---|
| 机器码 | `e8` 开头，后 4 字节是目标偏移 | `0f 05`，两个字节 |
| CPU 权限 | 不变，用户态跳到用户态 | 从用户态切到内核态 |
| 跳转目标由谁决定 | 链接器填进 `call` 的目标地址，即 `__openat` 入口 | 硬件固定跳到内核写进 `MSR_LSTAR` 的统一入口 `entry_SYSCALL_64`（见 2.4 节） |
| 参数放哪 | C 约定：前 4 个整数参数放 `rdi`、`rsi`、`rdx`、`rcx` | 内核约定：前 3 个参数放 `rdi`、`rsi`、`rdx`，第 4 个放 `r10`，调用号放 `rax` |
| 怎么返回 | 执行 `ret`，从栈上弹回调用方下一条指令的地址 | 内核收尾执行 `sysretq`（[entry_64.S 第 217 行](/home/liang/Project/AAOS13_kernel/common/arch/x86/entry/entry_64.S#L217)），回到 `syscall` 的下一条指令 |

注意一个最有说服力的细节：**在 `__openat` 自己的函数体里，既有 `syscall`（进内核），也有 `call __set_errno_internal`（普通函数调用，留在用户态）。** 说明进不进内核跟“你在哪个函数里”无关，只跟你执行到哪条机器指令有关。

#### 为什么 Bionic 要包成函数，不让编译器直接生成 syscall？

1. **跨架构代码只写一遍**：`open.cpp` 不用关心当前 CPU 是 `syscall` 还是 ARM64 的 `svc #0`，也不用关心调用号放 `eax` 还是 `x8`。换架构时换一套生成的汇编桩即可（对照文末“架构对照”）。
2. **寄存器差异在桩里消化**：C 约定第 4 个参数放 `rcx`，但 `syscall` 要用 `rcx` 保存返回地址，所以内核要求第 4 个参数放 `r10`（[gensyscalls.py 第 304 行](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L304) 的注释写明了这一点）。桩用一条 `movq %rcx, %r10` 解决，调用方无感。
3. **负错误码统一转成 `errno`**：内核失败时返回的是负错误码（例如 `-2` 表示 `ENOENT`），不是 `-1`。桩用 `cmpq $-MAX_ERRNO, %rax` 检查 `rax` 是否落在 `[-4095, -1]`（`MAX_ERRNO` 为 `4095`，见 [bionic_asm.h 第 35 行](/home/liang/Project/AAOS13/bionic/libc/private/bionic_asm.h#L35)）；若失败就取负并调用 [`__set_errno_internal`](/home/liang/Project/AAOS13/bionic/libc/bionic/__set_errno.cpp#L45)，它只做 `errno = n; return -1;` 两件事。
4. **符号本身没有任何特殊标记**：`ENTRY(__openat)` 展开后只是 `.text`、`.globl`、函数标签 `__openat:` 等汇编伪指令（[bionic_asm.h 第 60 行](/home/liang/Project/AAOS13/bionic/libc/private/bionic_asm.h#L60)）。ELF 里它就是一个普通函数符号，链接器看不出它是“系统调用”。

那编译器什么时候才需要接触 `syscall`？只有当这条指令直接出现在当前编译单元里时——比如手写内联汇编或 `.S` 汇编文件。这时写代码的人必须自己按内核约定摆参数，并告诉编译器 `rcx`、`r11` 等寄存器会被 `syscall` 覆盖。Bionic 把这件事放进独立的汇编桩，就是为了不让每个 `.cpp` 文件都承担这些细节。

**一句话记住：调用 `__openat` 是普通的 `call`，发生在用户态；进入内核是 `__openat` 函数体里的 `syscall`，CPU 执行到这条指令才切态。** 下面 2.2 节回到构建期，看这段汇编函数体怎样生成并链接进 `libc.so`。

### 2.2 构建期：open.cpp 只有声明，__openat 的函数体从哪里来？

本节只解决一件事：链接器最后凭什么能把 `__openat` 的调用地址填出来。按因果顺序分四步：**先弄清生成的 `.S` 文件从哪来、什么时候生成 → 再看脚本怎样把清单变成函数体 → 然后看调用方 `open.cpp` 怎么找它 → 最后看链接器怎样把两边接上**。

先看总图，两条生产线在链接 `libc.so` 时汇合（以 x86_64 为例，左线为调用方，右线为系统调用桩）：

![__openat 构建与链接简图：左列 open.cpp 经 extern "C" 声明编译出含未定义符号 U __openat 的 open.o，右列清单经脚本生成汇编出已定义 __openat 的目标文件，两份目标文件由链接器按 __openat 符号名配对链接进 libc.so 并回填 call 地址](../../../../../knowledge-base/01-android/01-系统架构/04-Native/02-Bionic/assets/系统调用桩构建与链接.png)




#### 第一步：弄清这个 .S 文件从哪来、什么时候生成？

上一版引用了一个路径很深的“汇编文件第 1090 行”，但没交代它的身份。先把这个疑问说清：

**这份 `syscalls-x86_64.S` 不在 AOSP 源码树里，也不是手写的。它是电脑编译 `libc` 时由 Python 脚本自动生成的中间文件。** 源码树里只有它的“原料”和“配方”：

| 文件 | 位置 | 角色 |
|---|---|---|
| 描述清单 `SYSCALLS.TXT` | [源码树内 bionic/libc/SYSCALLS.TXT](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L147) | 人手维护的文本表，列出要生成哪些系统调用入口、各有什么参数 |
| 生成脚本 `gensyscalls.py` | [源码树内 bionic/libc/tools/gensyscalls.py](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L300) | 人手维护的 Python 脚本，按固定模板把清单逐行翻译成汇编文本 |
| 生成的汇编 `syscalls-x86_64.S` | `out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S` | 编译产物，只在宿主机硬盘上，用来汇编出 `.o`；不会拷进手机或模拟器 |

回答“**什么时候生成**”要分三个要点：

1. **时机在宿主机编译期**：你在电脑上执行 `m`、`m libc` 或整机编译时，Soong/Ninja 执行 `libc` 相关的构建任务，在电脑上运行脚本生成这份文件。**设备开机和运行 `open` 时都不会生成 `.S`**，设备上只有早已编译好的 `libc.so` 机器码。
2. **不是每次编译都重新生成**：Ninja 按时间戳判断是否需要重跑。只要产物不存在，或者 `srcs`（`SYSCALLS.TXT`）和 `tool_files`（`gensyscalls.py`）比产物更新，才重新生成；否则直接复用上次结果。
3. **本机文件时间戳就是活例子**：用 `stat` 查看本机这三份文件，能看到真实的先后关系。

```text
2026-03-19 14:01:57.806   syscalls-x86_64.S   生成完成（Modify 时间）
2026-03-19 14:01:57.825   syscalls-x86_64.o   紧接着汇编完成（只晚 19 毫秒）
2026-07-03 14:57:39       libc.so             最近一次重新链接的时间
```

可以看到，`libc.so` 最近一次链接是在 7 月 3 日，但里面 `__openat` 的汇编是在 **3 月 19 日**生成的。因为这两个多月里清单和脚本没变，7 月 3 日构建直接复用了旧的 `.S` 和 `.o`，只重跑了链接。想强制重新生成，删掉 `out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/` 目录或在 `SYSCALLS.TXT` 里加一行注释，再执行 `m libc` 即可。

再看 `out/` 里这串路径为什么长这样（对应 [genrule 模块 `syscalls-x86_64.S`](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1335)）：

| 路径段 | 含义 |
|---|---|
| `out/` | 构建输出总目录（环境变量 `OUT_DIR` 可改） |
| `soong/.intermediates/` | Soong 各模块的中间产物目录，区别于最终安装树 `out/target/product/<设备>/` |
| `bionic/libc/` | 模块所在的源码目录相对路径 |
| `syscalls-x86_64.S/` | 定义它的 `genrule` 模块的 `name` |
| `gen/` | Soong 存放 `genrule` 生成源码的固定子目录 |
| `syscalls-x86_64.S` | `out` 属性指定的输出文件名 |

这个 `genrule` 定义了生成规则（[Android.bp 第 1335 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1335)，省略无关的 bazel 配置）：

```bp
genrule {
    name: "syscalls-x86_64.S",
    out: ["syscalls-x86_64.S"],
    srcs: ["SYSCALLS.TXT"],
    tool_files: [":bionic-gensyscalls"],
    cmd: "$(location :bionic-gensyscalls) x86_64 $(in) > $(out)",
}
```

把 `cmd` 里的变量逐个还原成真实含义：

- **`$(location :bionic-gensyscalls)`**：`:bionic-gensyscalls` 引用了一个 `filegroup` 模块（[tools/Android.bp 第 11 行](/home/liang/Project/AAOS13/bionic/libc/tools/Android.bp#L11)），它的 `srcs` 只有 `["gensyscalls.py"]`，所以 `$(location ...)` 展开为脚本 `bionic/libc/tools/gensyscalls.py` 的路径。
- **`x86_64`**：位置参数，告诉脚本按 x86_64 架构的寄存器和模板生成汇编。
- **`$(in)`**：替换为 `srcs` 里的 `SYSCALLS.TXT` 路径。
- **`> $(out)`**：`>` 是 shell 重定向，把脚本打印出来的文本写入 `$(out)` 指向的文件，即上表那个 `gen/syscalls-x86_64.S`。
- **`tool_files` 的作用**：声明生成要用的工具文件，同时让 Ninja 把它们计入依赖——脚本本身一改，也会触发重新生成。

为什么 `cmd` 没写 `python3` 也能运行？因为 [gensyscalls.py 第 1 行](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L1) 有 `#!/usr/bin/env python3`（shebang），文件本身带可执行权限。Linux 执行它时会自动启动 Python 3，所以上面这条命令等价于：

```bash
python3 bionic/libc/tools/gensyscalls.py x86_64 bionic/libc/SYSCALLS.TXT \
  > out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S
```

#### 第二步：生成过程——清单里一行文本怎样变成 __openat 函数体？

先看输入。[SYSCALLS.TXT 第 5 行](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L5) 的注释写明了一行的格式，其中第 [147 行](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L147) 就是我们这条记录：

```text
int __openat:openat(int, const char*, int, mode_t) all
```

一行里冒号分开了“libc 函数名”和“内核服务名”，各部分在生成时的用途如下。

| 文本片段 | 名称 | 脚本拿它做什么 |
|---|---|---|
| `int` | 返回值类型 | 函数对外返回整数 fd 或 `-1`（C 声明用） |
| `__openat`（冒号前） | libc 函数名 `func` | 用作汇编函数标签，生成 `ENTRY(__openat)` |
| `:openat`（冒号后） | 内核调用名 `name` | 拼出调用号宏 `__NR_openat`，展开后为 257 |
| `(int, const char*, int, mode_t)` | 参数列表 `params` | 脚本数出共 4 个参数，决定第 4 个参数需要换寄存器 |
| `all` | 适用架构 `arch_list` | 对 `arm`、`arm64`、`x86`、`x86_64` 全生成；若写 `lp32` 则跳过 64 位 |

为什么要把两个名字分开写？因为 libc 函数名和内核系统调用名不一定相同。紧挨着上面的 [SYSCALLS.TXT 第 31–32 行](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L31) 就有一对例子：`getuid:getuid32() lp32` 和 `getuid:getuid() lp64`——libc 函数都叫 `getuid`，32 位下调内核的 `getuid32`，64 位下调内核的 `getuid`。清单末尾的 `arch_list` 也决定了 [SYSCALLS.TXT](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT) 的两百多行记录筛到 x86_64 后，会生成 **215 个 `ENTRY` 入口，共 2956 行**。

接着看脚本怎么拼汇编。`gensyscalls.py` 把上面四项解析出来，交给 [x86_64_genstub（第 300 行）](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L300) 处理：名字和参数个数决定函数头和换寄存器指令，再套上 [x86_64 共用模板（第 121 行）](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L121)。最后生成的那 2956 行文件里，`__openat` 只是排在第 1090 行的一段——这就是为什么链接指向的是“第 1090 行”，它不是一个单独文件的第 1 行。

打开本机生成的 [syscalls-x86_64.S 第 1090 行](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090)，能看到下面这整段汇编：

```asm
ENTRY(__openat)               # 第 1090 行
    movq    %rcx, %r10        # 第 1091 行：第 4 个参数 mode 从 C 约定的 rcx 换到内核要求的 r10
    movl    $__NR_openat, %eax # 第 1092 行：写入系统调用号宏 __NR_openat
    syscall                   # 第 1093 行：进入内核态
    cmpq    $-MAX_ERRNO, %rax # 第 1094 行：检查内核返回值是否落在负错误码范围 [-4095, -1]
    jb      1f                # 第 1095 行：不在错误范围就跳过错误处理
    negl    %eax              # 第 1096 行：错误码取反成正整数 errno（如 -2 变 2）
    movl    %eax, %edi        # 第 1097 行：把 errno 值作为参数准备给下一个调用
    call    __set_errno_internal # 第 1098 行：调用普通 C 函数写 errno，它内部返回 -1
1:
    ret                       # 第 1100 行：返回给调用者（成功时 rax 里是 fd，失败时返回 -1）
END(__openat)
.hidden __openat              # 第 1102 行：标记符号可见性为 hidden
```

每一行的来源都能对应回脚本，没有神秘之处：

| 生成的汇编 | 脚本里的出处 | 这一步解决什么问题 |
|---|---|---|
| `ENTRY(__openat)` | 头部模板 [syscall_stub_header](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L20) | 展开后只是 `.text`、`.globl`、`__openat:` 等汇编伪指令与标签（见 2.1 节），给函数提供名为 `__openat` 的符号 |
| `movq %rcx, %r10` | [x86_64_genstub](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L302) 判断 `num_regs > 3` | C 调用约定第 4 个参数在 `rcx`，内核要求放 `r10` |
| `movl $__NR_openat, %eax` | 模板填入拼出的宏名 `__NR_` + `name` | 让内核知道要调 `openat` |
| `syscall` 到 `ret` | 共用模板 [x86_64_call](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L121) | 进内核、把内核负错误码转成“设 `errno` 并返回 `-1`”的 C 约定 |
| `.hidden __openat` | [add_footer 第 213–215 行](/home/liang/Project/AAOS13/bionic/libc/tools/gensyscalls.py#L213) | 规则是“64 位架构下，函数名以 `__` 开头就加 `.hidden`”。所以同一文件里 `execve` 不带 `.hidden`，`__openat` 带 |

为什么生成时写的是 `__NR_openat`，反汇编出来却是 `$0x101`（257）？因为 `.S` 后缀是大写的，Soong 用 Clang 处理它时先过一遍 C 预处理器：文件第 3 行有 `#include <private/bionic_asm.h>`，由此引入 `MAX_ERRNO = 4095`（[bionic_asm.h 第 35 行](/home/liang/Project/AAOS13/bionic/libc/private/bionic_asm.h#L35)）和系统调用号头文件，把 `__NR_openat` 展开成 [`unistd_64.h` 里定义的 257](/home/liang/Project/AAOS13/bionic/libc/kernel/uapi/asm-x86/asm/unistd_64.h#L278)。预处理器跑完后，汇编器再把文本指令转成机器码，存进 `syscalls-x86_64.o`。

#### 第三步：调用方编译——open.cpp 只有声明，怎么保证找到的是这段函数体？

现在回到调用方。在 [open.cpp 第 37 行](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L37) 只有一行声明，在 `__open_2` 里使用它（[open.cpp 第 72 行](/home/liang/Project/AAOS13/bionic/libc/bionic/open.cpp#L72)）：

```cpp
// 声明：告诉编译器参数与返回值的类型，没有函数体
extern "C" int __openat(int dirfd, const char* path, int flags, int mode);

// 调用：在 __open_2 里发起调用
__openat(AT_FDCWD, "/dev/binder", O_RDWR | O_CLOEXEC, 0);
```

**声明只解决“怎么调用”，不解决“跳到哪个地址”。** Clang 读到声明时做两件事：

1. 在编译期按位置检查四个实参的类型，并按 C 调用约定把参数放进寄存器（如上一节看到的 `rdi`、`rsi`、`edx`、`ecx`）。
2. 生成 `call` 指令，但此时不知道 `__openat` 在哪里，于是把目标地址先留空（填 0 偏移），并在 `open.o` 的符号表里记一笔：**我需要符号 `__openat`**。

本机 `open.o` 的真实 `nm` 输出正好能证明这一点：

```text
0000000000000000 T __open_2     # T = 函数体已在本文件的代码段里定义，当前相对地址为 0（链接后再重排）
                 U __openat     # U = Undefined 未定义，本文件只引用它，函数体在别的文件里
```

**编译器已经按 `open.cpp` 的要求生成了 `call`，接下来要警惕符号名对不上。** 汇编里的 `ENTRY(__openat)` 标签是裸名，汇编器原封不动地把符号名记为 `__openat`。但如果 `open.cpp` 不写 `extern "C"`，C++ 编译器默认会把函数名和参数类型一起编码，交给链接器找的就不是 `__openat` 了。

用 AAOS 13 的 Clang 编一段最小示例，保持函数名和四个参数不变，只改声明开头，结果如下：

| C++ 里的声明 | 编译后要找的符号名 | 能匹配汇编的 `__openat` 吗？ |
|---|---|---|
| `int __openat(int, const char*, int, int);` | `_Z8__openatiPKcii` | 不能，字符串不同，链接报 `undefined reference` |
| `extern "C" int __openat(int, const char*, int, int);` | `__openat` | 能，字符串完全一致 |

第一行为什么多出一串字符？C++ 允许函数重载，比如 `f(int)` 和 `f(double)` 必须有不同的链接符号，编译器因此把参数类型编码进符号名。`extern "C"` 是 C++ 的语法，**它加在调用方 `open.cpp` 的声明上**，意思是“这个声明按 C 的规则命名符号，直接叫 `__openat`”。汇编那一侧本来就没有 C++ 修饰，不需要也不能写 `extern "C"`。它不改变参数类型检查，也不改变 `open.cpp` 用 C++ 编写的事实。

#### 第四步：链接收拢——两份 .o 怎样汇进同一个 libc.so？

两个 `.o` 分别来自两个 Soong 模块，最终通过静态库包含链汇入同一个 `libc.so`。

- **调用方 `.o` 的来源**：`bionic/open.cpp` 写在 `libc_bionic_ndk` 模块的 `srcs` 里（[Android.bp 第 1127 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1127)），编译出 `open.o`。
- **被调方 `.o` 的来源**：`libc_syscalls` 是静态库模块（[Android.bp 第 1346 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1346)），它的 `x86_64` 分支写了 `srcs: [":syscalls-x86_64.S"]`（[第 1359–1361 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1359)）。开头的 `:` 表示引用前面那个 `genrule` 的输出文件，因此 Soong 先生成 `.S`，再把它汇编成 `syscalls-x86_64.o`。

两者在 `libc_nopthread` 的 `whole_static_libs` 里首次汇合，再往 `libc.so` 传递。下面的箭头表示右侧模块的目标文件并入左侧模块（行号均已核对）。

- [`libc_nopthread`](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1465) 的 `whole_static_libs` 同时包含 [`"libc_bionic_ndk"`（第 1469 行）](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1469) 和 [`"libc_syscalls"`（第 1480 行）](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1480)。
- [`libc_common`](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1498) 包含 `"libc_nopthread"`（[第 1501 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1501)）。
- [`libc_common_shared`](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1569) 包含 `"libc_common"`（[第 1572 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1572)）。
- [`libc`](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1661) 的 `shared` 分支包含 `"libc_common_shared"`（[第 1683 行](/home/liang/Project/AAOS13/bionic/libc/Android.bp#L1683)），最终链接成共享库 `libc.so`。

链接器干活时只看符号名字符串和重定位记录。`__openat` 在本机三个构建阶段的身份变化如下（每一行都能用 `nm` 或 `readelf` 在本机文件上复现）：

| 阶段与文件 | `__openat` 符号的状态（本机实测） | 说明 |
|---|---|---|
| `open.o`（`open.cpp` 编译后） | `U __openat`（`UND`，地址 `0`） | 调用处地址还是占位，`__open_2` 已经生成 `call` 指令 |
| `syscalls-x86_64.o`（`.S` 汇编后） | 地址偏移 `0xa00`，`FUNC`，大小 `28` 字节，`HIDDEN` | 函数体机器码已生成，准备进链接器 |
| `libc.so`（链接完成后） | 符号表地址 `0xb7c00`，`LOCAL HIDDEN`，大小仍为 `28` 字节 | 链接器把 `open.o` 里 `call` 的目标填成 `0xb7c00`，于是 `__open_2` 里出现 `6aea1: call b7c00 <__openat>` |

注意最后一步的两个细节，它们正好呼应前面的源码：

1. **大小 28 字节前后一致**：汇编出的 `__openat` 是 28 字节机器码，链接后 `0xb7c00` 到 `ret`（`0xb7c1b`）正好相差 `0x1c`（28）字节，一字未改。链接器只把它整段搬进 `libc.so` 并回填调用地址。
2. **`.hidden` 让它只在库内部可用**：链接前符号是 `GLOBAL HIDDEN`，链接后变成 `LOCAL HIDDEN`，只出现在普通符号表 `.symtab` 中，而**不出现在动态符号表 `.dynsym`** 里。这意味着 `libbinder.so` 等外部库在链接期查不到 `__openat`，而同一个 `libc.so` 里的 `__open_2` 可以直接 `call` 它——既复用了实现，又不把内部入口暴露给外部。后续面向外部调用的入口仍是公开的 `open`。

下面这组命令可在本机直接运行，亲手核对上面三个阶段的符号（`readelf` 末尾的 `2>/dev/null` 只是屏蔽本机 GNU 工具读新版调试信息的提示）。

```bash
B=/home/liang/Project/AAOS13/out/soong/.intermediates/bionic
OPEN_O=$B/libc/libc_bionic_ndk/android_x86_64_static_apex10000/obj/bionic/libc/bionic/open.o
ST_O=$B/libc/libc_syscalls/android_x86_64_static/obj/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.o
LIBC=$B/apex/com.android.runtime/android_common_com.android.runtime_image/image.apex/lib64/bionic/libc.so

nm "$OPEN_O" | grep -w __openat                   # 期望：U __openat
readelf -sW "$ST_O" 2>/dev/null | grep -w __openat # 期望：GLOBAL HIDDEN，地址 0xa00
readelf -sW "$LIBC" 2>/dev/null | grep -w __openat # 期望：LOCAL HIDDEN，地址 0xb7c00
readelf --dyn-syms -W "$LIBC" 2>/dev/null | grep -w __openat  # 期望：无输出（未导出到 .dynsym）
```

到这里，构建期的来龙去脉就完整了：`open.o` 的 `call` 和汇编生成的 `__openat` 函数体已经被链接器装进同一个 `libc.so`，调用目标地址确定为 `0xb7c00`。下一节进入运行期，看 CPU 从 `0xb7c00` 开始执行哪几条指令、执行到哪条才真正进入内核。

### 2.3 运行期：执行 __openat，切换到内核态

当 `__open_2` 调用 `__openat` 时，CPU 直接执行已经编进 libc 的机器指令。对照本机生成的 [syscalls-x86_64.S 第 1090 行](/home/liang/Project/AAOS13/out/soong/.intermediates/bionic/libc/syscalls-x86_64.S/gen/syscalls-x86_64.S#L1090)，进入内核前只有三条指令。

```asm
ENTRY(__openat)
    movq    %rcx, %r10            # 第四个参数 mode 放到内核约定的位置
    movl    $__NR_openat, %eax    # 写入 openat 的系统调用号 257
    syscall                       # CPU 切换到内核态
```

本机 `generic_car_x86_64` 的 `libc.so` 反汇编中，第二条指令已变成 `movl $257, %eax`，紧接着就是 `syscall`。

前三个参数已经在正确的寄存器里。第四个参数原来在 `rcx`，但 `syscall` 要用它保存返回地址，所以先把参数移到 `r10`。[__NR_openat](/home/liang/Project/AAOS13/bionic/libc/kernel/uapi/asm-x86/asm/unistd_64.h#L278) 的值告诉内核这次要做什么。

执行 `syscall` 后，CPU 进入内核。内核怎样根据调用号找到 openat，再根据 `/dev/binder` 找到驱动，并把文件描述符交还给进程，见[下一篇：从系统调用到 binder_open](03-从系统调用到binder_open.md)。
