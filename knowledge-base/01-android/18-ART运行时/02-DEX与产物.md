# DEX 与产物

> 学习资料（文章模式沉淀）。主线：从字节码基础（.class、字面量/符号引用、常量池、栈式 vs 寄存器指令集）出发，逐步过渡到 .dex 与 D8/R8 脱糖，最后讲清设备端 AOT/JIT、dex2oat、.vdex/.odex 与 boot.art 全链路产物。产物与指令集按本机 javac/javap/d8/dexdump 及 Android 13 模拟器实测核对。编译策略见 [07-编译与执行.md](07-编译与执行.md)；包体与 MultiDex 边界见 [../16-性能优化/09-应用包体与交付.md](../16-性能优化/09-应用包体与交付.md)；Zygote 映射见 [../02-系统启动/04-Zygote与进程.md](../02-系统启动/04-Zygote与进程.md)。Q 序列即结构，供 atlas 同源直读。

**Q1: [done] 字节码是什么，为何不直接编译成 CPU 机器码？**

字节码（Bytecode）是面向虚拟机而非特定物理 CPU 的中间指令集；不直接编译成 CPU 机器码，是为了用一份平台无关产物覆盖多架构设备并支持运行时安全校验。

1. **执行方式**：物理 CPU 只认识对应架构的机器码（如 ARM64 或 x86_64）；字节码由虚拟机在设备上通过解释执行或编译为本地机器码后运行。
2. **跨架构分发**：C/C++ 编译的机器码强绑定 CPU 指令集，跨架构须分别编译分发；字节码屏蔽芯片差异，只需构建分发一份产物。
3. **安全与动态性**：字节码保留完整类型与结构元数据，便于虚拟机在运行前做安全校验，并支撑动态链接与反射。

**Q2: [done] 字节码文件与机器码文件的本质区别及原理是什么？**

两者在磁盘上都是二进制字节流，但区别不只是“编码规则不同”，而是**服务对象与执行层级不同**：机器码是直接驱动特定物理 CPU 硬件电路的原生指令，字节码是面向软件虚拟机的平台无关中间指令与元数据集合（因操作码固定占 1 字节而得名 Bytecode）。

1. **编码归属与执行主体**：机器码的编码规则由芯片厂商（ARM、Intel）固化在 CPU 硬件逻辑门译码电路中，OS 加载进内存后 CPU 直接取指执行；字节码的编码规则由虚拟机软件（JVM、ART）自行定义，任何物理 CPU 都不认识它，必须由虚拟机解释执行或经 JIT/AOT 转译为机器码后才能运行。
2. **命名由来（为何叫字节码）**：虚拟机将每条指令的操作码（Opcode）宽度定为 1 字节（8 bit，最多编码 256 种基础操作码，如 JVM 中 `iadd` 为 `0x60`、`ireturn` 为 `0xAC`），历史上以 Bytecode 命名以区别于硬件 Machine Code；Android `.dex` 操作码同样为 1 字节（因携带寄存器编号以 2 字节 `code_unit` 对齐存储），沿用“字节码”统称。
3. **硬件耦合度**：机器码强绑定特定 CPU 指令集（ISA）、物理寄存器布局与 ABI（ARM64 编出的 `.so` 无法在 x86_64 上运行）；字节码定义在统一抽象机之上，屏蔽芯片差异，支持单一产物跨架构分发。
4. **元数据与安全边界**：机器码通常已把字段固化为静态偏移且符号可 strip，越界读写或野指针直接触发硬件段错误（`SIGSEGV`）；字节码必须保留常量池、类名与方法签名以支撑动态链接、反射与跨版本兼容，并在执行前校验类型与栈平衡、运行期强制检查越界与空指针。
5. **Android 对应载体**：机器码封装为 ELF 格式（应用 `.so`、Native 服务及 `dex2oat` 产出的 `.odex` 机器码段）；字节码封装为 `.class`（构建中间产物）与 `.dex`（打入 APK 的平台无关分发物）。

**Q3: [done] 逻辑门是什么，为什么要命名为门？**

逻辑门（Logic Gate）是数字电路与 CPU 芯片中最基本的物理计算单元，由若干晶体管组成，用于对输入的二进制高低电平（0 和 1）执行布尔逻辑运算并输出确定的高低电平；命名为“门（Gate）”，是因为它的行为就像受输入信号控制的电信号开关——满足条件则导通放行（开门），不满足则阻断截止（关门）。

1. **物理本质**：硬件电路里不存在抽象数字，而是用低电压代表 `0`、高电压代表 `1`；把多个充当微型电子开关的晶体管按特定方式连接，即可构成基础逻辑门（如 AND 与门、OR 或门、NOT 非门、NAND 与非门）。
2. **命名由来（双层含义）**：功能上，输入条件像门禁一样决定信号能否通过（例如与门只有在两路输入同时为 `1` 时才输出 `1`）；器件物理上，现代芯片核心器件场效应晶体管（MOSFET）的控制电极本身就称为栅极（Gate），负责控制电流沟道的开与关。
3. **从逻辑门到 CPU**：单个逻辑门只能做极简判断，但将数十亿个逻辑门级联组合，就能构成算术逻辑单元（ALU）、寄存器与指令译码器——机器码的 0/1 位模式正是直接送入这套逻辑门译码电路驱动 CPU 执行运算的。
4. **与字节码的关系**：机器码可直接驱动硬件逻辑门；字节码则是软件层抽象，必须经虚拟机解释或编译转为机器码后，最终才落到硬件逻辑门上运行。

**Q4: [done] .class 文件是什么？**

.class 是 Java 编译器（javac）或 Kotlin 编译器（kotlinc）产出的标准 JVM 字节码文件，采用“单类单文件”组织，在 Android 构建管线中仅作中间产物，不会直接打入 APK。

1. **核心组成**：以魔数 `0xCAFEBABE` 开头，内部包含本类独立的常量池、访问标志、类/父类/接口索引、字段表、方法表（含栈式字节码）与属性表。
2. **在 Android 中的角色**：D8 或 R8 读取所有 .class 文件并将其合并转换为 .dex，最终打包进 APK 的是 .dex 而非 .class。

**Q5: [done] .class 文件内部由哪些结构组成，各自起什么作用？**

.class 文件不是自由排版的文本，而是一段严格按固定字节顺序排列的二进制结构体流（无分隔符，靠固定字段宽度与计数表逐段解析）；虚拟机按 JVM 规范从头读到尾，就能完整还原类的身份、继承关系、数据布局、执行指令与附加元数据。

1. **魔数与版本号（magic / version）**：前 4 字节固定为 `0xCAFEBABE` 用于快速校验是否为合法 .class；后 4 字节记录编译 JDK 的次主版本号，低版本 JVM 加载高版本编出的 .class 时在此直接抛出 `UnsupportedClassVersionError`。
2. **常量池（constant_pool）**：集中存放本类用到的字面量（字符串、数字）与符号引用（类名、字段名、方法签名）；后续所有区段都只保存指向这里的短编号索引，避免重复存储长字符串。
3. **访问标志（access_flags）**：2 字节位掩码，标识本类是 `public`、`final`、`abstract`、`interface` 还是注解/枚举；类加载器与反射据此裁决该类能否被继承、实例化或跨包访问。
4. **类、父类与接口索引（this_class / super_class / interfaces）**：一组指向常量池的索引，声明“我是谁、父类是谁、实现了哪些接口”，供虚拟机在链接期建立继承链与多态派发表。
5. **字段表（fields）**：列出本类自身声明的所有实例字段与静态字段（修饰符如 `private`/`volatile`、名称索引、类型描述符），供虚拟机计算对象内存布局以及反射 `getDeclaredFields` 读取。
6. **方法表（methods）**：列出本类声明的所有方法（含构造 `<init>` 与静态块 `<clinit>`）的修饰符、名称与签名；方法体真正的栈式字节码指令不直接写在方法头里，而是存放在该方法附带的 `Code` 属性中。
7. **属性表（attributes）**：可扩展的元数据区，支撑多种关键运行时能力——`Code` 存字节码与异常表、`LineNumberTable` 支撑崩溃堆栈行号、`Signature` 保留泛型实参（Gson TypeToken 反射还原依据）、`RuntimeVisibleAnnotations` 保存注解（Retrofit 运行时解析依据）。

实战用法：在终端执行 `javap -v Foo.class` 即可把上述二进制区段反汇编为可读文本，常用于排查 JDK 版本不兼容、泛型擦除、Lambda 脱糖、异常行号丢失或 R8 混淆裁掉注解与 `Signature` 属性等问题。

**Q6: [done] 字面量与符号引用是什么？**

字面量是常量值本身，符号引用是对类、字段或方法的名称描述；前者查表即可直接使用，后者须在运行期解析为真实内存实体。

1. **字面量（Literal）**：具体的数据值，如字符串 `"hello"`、整数 `42` 或 `final` 常量值，编译期已确定。
2. **符号引用（Symbolic Reference）**：用字符串描述的目标身份（如类名、字段名、方法签名），与内存地址无关。
3. **动态链接作用**：符号引用允许编译期只记录目标名字，运行期类加载的解析（resolution）阶段再绑定实际内存偏移与方法入口，这是跨 Android 版本二进制兼容的基础。

**Q7: [done] 常量池是什么？**

常量池（Constant Pool）是字节码文件中集中存放字面量与符号引用的索引表；字节码指令不直接携带长字符串，而是携带短编号（常量池索引）按号查表。

1. **核心作用**：一是去重（同一字符串或方法签名全文件只存一份），二是压缩指令长度（短索引远短于完整名称）。
2. **.class 与 .dex 的区别**：.class 每个类各自维护一套独立常量池，跨类存在大量重复；.dex 将整个工程合并去重为 `string_ids`、`type_ids`、`proto_ids`、`field_ids`、`method_ids` 等全局索引表。

**Q8: [done] 栈式指令集是什么？**

栈式指令集（JVM .class 采用）的操作数隐式存放在方法栈帧的操作数栈上，指令通过压栈、弹栈完成计算。

1. **执行过程**：以 `a + b` 为例，须依次执行 `iload_0`（a 入栈）→ `iload_1`（b 入栈）→ `iadd`（弹出两数相加并压回栈顶）→ `ireturn`（弹栈返回），共 4 条指令。
2. **优缺点**：单条指令极短（无需显式编码操作数编号），编译器实现与跨平台移植简单；但同等计算所需指令条数多，数据在局部变量表与操作数栈之间频繁搬运。
3. **典型应用场景**：适合强调**跨平台可移植性、代码体积紧凑与编译器极简**的虚拟机或中间格式，如 JVM（.class）、.NET CLR、Python（CPython）与 WebAssembly（Wasm）。

**Q9: [done] 虚拟寄存器指令集是什么？**

虚拟寄存器指令集（Android .dex 采用）的操作数存放在方法栈帧的一组编号槽位（虚拟寄存器）中，每条指令显式指定源寄存器与目标寄存器编号直接运算；相比栈式指令集，完成同等语义所需指令条数与内存搬运更少。

同一个 `static int add(int a, int b) { return a + b; }` 的本机实测对照（javac+javap 对 d8+dexdump，build-tools 35.0.0）：

```text
JVM .class（4 条指令）                DEX（2 条指令，registers size 2）
0: iload_0   // a 压栈                0000: add-int/2addr v0, v1  // v0 = v0 + v1
1: iload_1   // b 压栈                0001: return v0
2: iadd      // 弹栈相加压回
3: ireturn   // 弹栈返回
```

1. **执行过程**：参数直接落在 `v0`、`v1`，一条 `add-int/2addr v0, v1` 完成相加并覆写 `v0`，再 `return v0` 返回（仅 2 条指令；`v` 为统一编号，`p` 为指向方法入参区的别名）。
2. **优缺点**：单条指令更长（须携带寄存器编号），编译器需做寄存器分配；但总指令条数与内存读写显著减少，契合 ARM64 多物理寄存器架构，更省 CPU 周期与电量。
3. **典型应用场景**：适合资源受限、对指令派发开销与功耗敏感的运行环境（Android `.dex`、Lua 5.0+）及物理 CPU 硬件架构（ARM64、RISC-V、x86_64）。

**Q10: [done] 虚拟寄存器运行时存在内存还是物理寄存器？**

取决于当前方法走的是解释执行还是编译执行；现代 Android（7.0 及以上）采用混合模式，同一个 App 运行时既有大量未编译的冷门方法，也有已编译的热点方法，两条路径长期并存。

1. **未编译（解释执行）→ 存在内存栈帧数组**：新装 App 默认只做 `verify` 校验不编译机器码，冷门页面（如“关于我们”）也永远不被编译；ART 解释器在内存栈帧中分配定长数组（`ShadowFrame` 的 `vregs_[]`），`v0`/`v1` 就是该内存数组槽位，每次运算须读写内存。
2. **已编译（JIT/AOT 机器码）→ 映射到 CPU 物理寄存器**：热点方法经运行期 JIT 或空闲后台 `dex2oat` 编译为 ARM64 机器码后，不再使用栈帧数组；编译器直接把 `v0`/`v1` 映射到 CPU 真实物理寄存器（如 ARM64 的 `w0`/`w1`）高速运算，仅当同时存活变量超过物理寄存器数量（ARM64 通用寄存器 31 个）时，才将多余变量溢回栈内存（Register Spilling）。

**Q11: [done] 栈式和寄存器式为何叫指令集而非执行方式？**

因为“栈式”与“寄存器式”决定的是编译期固化在文件中的**指令编码格式与操作数寻址约定**，属于指令集架构（ISA）维度；而解释、JIT、AOT 才属于运行期的**执行方式**，两个维度相互正交。

1. **指令集（静态格式）**：栈式指令（如 `iadd`）隐式操作栈顶、不带操作数编号；寄存器指令（如 `add-int v0, p0, p1`）必须显式携带寄存器编号。两者写入 `.class` 与 `.dex` 的二进制格式截然不同。
2. **执行方式（运行策略）**：同一种栈式指令集（JVM）既可解释执行也可 JIT/AOT 编译执行；同一种寄存器指令集（ART）同样支持解释、JIT 与 AOT 混合执行。

**Q12: [learning] 五大方法调用指令如何区分静态绑定与动态派发？**

字节码用五条调用指令把方法调用分成两类：`invokestatic` 与 `invokespecial` 的目标在编译期定死（静态绑定），`invokevirtual` 与 `invokeinterface` 在运行期查表确定实际目标（动态派发，多态的机制基础）；`invokedynamic` 在 JVM 上运行期动态引导，在 Android 上由 D8 构建期脱糖。

1. **invokestatic**：静态方法，编译期确定目标，零虚表开销（工具类静态调用）。
2. **invokespecial**：构造方法 `<init>`、`private`、`super` 方法，编译期确定——`private` 不可能被子类覆写，无需查表。
3. **invokevirtual**：普通实例方法，运行期按对象实际类型查虚方法表（vtable）。正例：`ViewGroup.dispatchDraw()` 持基类 `View` 引用调 `draw()`，路由到各自定义 View 的实现；反事实：若全用静态绑定，自定义控件的多态体系直接失效。
4. **invokeinterface**：接口方法，运行期查接口方法表（IMT），如 `Runnable.run()`、`OnClickListener.onClick()`。
5. **invokedynamic**：Lambda/方法引用，JVM 靠运行期引导方法动态确定目标；DEX 指令集没有对应指令，D8 在构建期脱糖成普通类与方法调用。

Android 侧的对应与实测：

1. **DEX 指令族**：`invoke-virtual`/`invoke-super`/`invoke-direct`/`invoke-static`/`invoke-interface`（`art/libdexfile/dex/dex_instruction_list.h`:134-138）；`invokespecial` 的语义对应 `invoke-direct`，super 调用对应 `invoke-super`；另有 `invoke-polymorphic`/`invoke-custom`（:274-276）供方法句柄使用。vtable 与 IMT 内嵌在 `mirror::Class` 中（`art/runtime/mirror/class.h`、`art/runtime/imtable.h`）。
2. **脱糖实测**（本机 d8，build-tools 35.0.0）：两个无状态 lambda 被脱糖为两个独立合成类（`$$ExternalSyntheticLambda0/1`），每个调用点都是 `new-instance`——D8 默认不做单例复用。
3. **对照匿名内部类**：手写匿名内部类同样每处一个类，膨胀方法数，且隐式捕获外部实例（`this$0`）——捕获 Activity 即引发泄漏；无状态 lambda 脱糖后不捕获外部实例，这是它相对匿名内部类的关键收益。

依据：《JVM 与 ART 虚拟机深度剖析》01 篇 §1.3；art/libdexfile/dex/dex_instruction_list.h:134-138、274-276；art/runtime/imtable.h、mirror/class.h；本机 d8/dexdump 实测。

**Q13: [done] .dex 文件是什么？**

.dex（Dalvik Executable）是面向 Android 运行时（Dalvik 与 ART）设计的二进制字节码格式，由构建工具将多个 .class 合并转换而成，直接打包在 APK 根目录（如 `classes.dex`）。

1. **多类合并与去重**：一个 .dex 文件可容纳成千上万个类，所有类共享同一套全局去重的字符串、类型与方法索引表。
2. **虚拟寄存器指令集**：内部方法体采用面向移动终端内存与功耗优化的虚拟寄存器字节码。
3. **仍是字节码而非机器码**：开发机经 `javac`/`kotlinc` 与 D8/R8 编译生成的 .dex 仍是字节码，物理 ARM64 CPU 无法直接执行；未编译方法由手机端 ART 解释器在内存栈帧数组（`ShadowFrame`）中逐条执行，热点方法经运行期 JIT 或后台 `dex2oat`（AOT）进一步编译为原生机器码后才映射到物理寄存器运行。
4. **65536 方法数上限**：DEX 的 `invoke-virtual`、`invoke-static` 等调用指令（`35c`/`3rc` 格式）将目标方法索引（`method_idx`）固定为 16 位无符号整数（$2^{16} = 65536$，即 64K；字段与类型索引同理），源于早期移动设备为压缩包体与内存所做的位宽权衡。
5. **MultiDex 拆分而非改 32 位**：16 位索引已固化在 DEX 指令格式中，改为 32 位会破坏旧系统向下兼容；超限时拆分为 `classes.dex`、`classes2.dex` 等多文件，每个文件独立享有 65536 索引空间（Android 5.0+ ART 原生支持加载多 DEX）。

**Q14: [done] Android 为什么用 .dex 替代 .class？**

.dex 针对移动设备解决了 .class 常量池冗余与栈式指令过多两大瓶颈，使 APK 更小、内存映射更省、执行更省电。

1. **压缩体积与内存**：5000 个类的工程若保留独立 .class，每个类都重复存有 `java.lang.String` 等高频符号；合并为 .dex 全局去重后，APK 体积与加载时的内存映射页数大幅下降。
2. **降低执行开销**：虚拟寄存器指令集大幅减少出入栈指令与内存读写，契合移动端 ARM 处理器特性。
3. **统一平台无关分发**：Java 与 Kotlin 均统一转为 .dex 打入 APK，设备端再按本机架构编译优化。

**Q15: [done] D8 是什么，与 R8、dx 有何关系？**

D8 是 Android 默认的 .dex 编译器，负责将 .class 转换为 .dex；R8 在 D8 之上叠加代码裁剪、优化与混淆，是 AGP Release 构建的默认工具；dx 是已被 D8 取代的早期工具。

1. **D8 三项职责**：多类合并与常量池全局去重、栈式字节码转虚拟寄存器字节码、Java 8+ 语法脱糖。
2. **R8 增量能力**：在完成 dexing 的同时执行 Tree Shaking（删除无用类与方法）、方法内联优化与类名/成员重命名混淆。

**Q16: [learning] 语法脱糖（Desugaring）是什么？**

脱糖是 D8/R8 在构建期把高版本语言语法糖翻译为低版本 ART 也能直接执行的常规字节码的过程。

1. **核心动因**：标准 JVM 用 `invokedynamic` 指令在运行期动态支持 Lambda 表达式与方法引用，但 DEX 指令集及旧版 Android 系统并不原生支持这些特性。
2. **转换方式**：构建期将 Lambda、方法引用、接口 `default`/`static` 方法等改写为普通的合成类与静态方法调用写入 .dex，使应用无需升级目标设备的系统版本即可使用新语法。

**Q17: [done] AOT 与 JIT 编译是什么？**

AOT（Ahead-Of-Time）是在程序运行前把字节码提前编译为本机机器码并落盘；JIT（Just-In-Time）是在程序运行期监控热点方法并即时编译进内存。

1. **AOT 权衡**：打开应用即可直接执行机器码、启动与峰值性能好，但全量 AOT 会导致安装耗时长且占用大量存储空间。
2. **JIT 权衡**：安装零编译耗时、不额外占磁盘，但每次冷启动需重新解释预热并消耗运行期 CPU 与电量。
3. **ART 演进方向**：Android 7.0 起采用“解释 + JIT 热点采样 + 空闲后台 AOT”混合模式，兼顾安装速度、存储占用与峰值性能。

**Q18: [done] dex2oat 是什么，为什么需要 .vdex 和 .odex 两个文件？**

dex2oat 是 ART 的设备端 AOT 编译器，基于 APK 里的 .dex 派生生成 .vdex 与 .odex 两个本地缓存文件（原始 .dex 仍保留在 APK 中作为真源），避免每次启动 App 都重复“解压 → 安全校验 → 慢速解释”。拆成两个文件，是因为**“安全校验结果”和“本机机器码”的失效频率不同**。

1. **为什么只靠 APK 里的 .dex 不够**：APK 是 ZIP 包，里面的 `classes.dex` 是跨平台字节码。若无本地缓存，每次冷启动都要重复做三件慢事：①（压缩包时）解压 DEX；② 逐类做字节码安全校验（Verify，检查类型与跳转合法性，开销极高）；③ 解释器逐条翻译执行。没有 `.vdex`/`.odex` 也能靠解释 APK 勉强运行，但冷启动与流畅度会严重退化。
2. **两个文件各自是什么、解决什么问题**：
   - **.vdex（安检缓存 / 免解压 DEX）**：保存类字节码安全校验（Verify）结果，启动加载类时直接跳过重复 Verify；若 APK 里的 `.dex` 为压缩存放，`.vdex` 会顺带存一份未压缩 DEX 副本；Android 10+ 默认将 APK 中 `.dex` 不压缩（`STORE`）存放，ART 直接 `mmap` APK 里的 `.dex`，`.vdex` 仅存校验元数据以省存储。
   - **.odex / .oat（本机机器码 + 类查找表）**：本质是 ELF 文件，保存 `dex2oat` 编译出的当前芯片（如 ARM64）原生机器码与快速类查找表（`TypeLookupTable`）。作用是命中热点方法时 CPU 直接执行机器码，无需解释器翻译。
3. **为什么偏偏拆成两个（Android 8.0 之前其实是一个）**：
   - Android 7.0 及以前，原始 DEX、校验结果和机器码全塞在单个 `.odex` 里；但**机器码很“娇气”**——只要夜间 `bg-dexopt` 升级编译级别、系统 OTA 或 ART APEX 更新，`.odex` 就会失效重编。
   - Android 8.0 将稳定的校验数据拆成 `.vdex`、易变的机器码留在 `.odex`：后续重编 `.odex` 时，只需扔掉重写 `.odex`，直接复用 `.vdex` 的校验结果，既省重编时间，也让安装期“只校验不编机器码”更轻量。
4. **原始 .dex 并未失效（为何仍不可或缺）**：`.vdex`/`.odex` 只是可重建的派生缓存，APK 里的 `.dex` 仍是母本——① 未压缩 APK 下运行时直接 `mmap` 读取它；② `speed-profile` 下大部分冷方法未编进 `.odex`，解释执行与 JIT 仍需读取 `.dex`；③ 系统 OTA 或缓存损坏后必须以它重编；④ APK 签名校验覆盖原始 `.dex`。
5. **实例（安装到后台优化的配合过程）**：
   - **安装期（verify）**：安装 `base.apk` 时 `dex2oat` 只做安全校验，产出 `base.vdex`（主角）和几乎不含机器码的极小 `base.odex`，保证安装极快。
   - **首次运行**：加载类时读 `base.vdex` 跳过重复 Verify；方法先解释执行，高频热点方法由 JIT 编译并记入 profile。
   - **夜间充电（bg-dexopt / speed-profile）**：后台再次调 `dex2oat`，直接复用 `base.vdex`，仅把热点方法编成 ARM64 机器码写入 `base.odex`；次日打开 App 命中热点直跑机器码。系统 OTA 后旧 `base.odex` 失效重编，同样复用校验前提。

依据：art/dex2oat/dex2oat.cc。

**Q19: [done] boot.art 与 boot.oat 是什么，如何生成和使用？**

boot.art 是核心系统类（`java.*`、`android.*`）预初始化后的“堆内存对象快照”，boot.oat 是这些系统类方法对应的 AOT 原生机器码；两者成对配合，让全机进程启动时“零解析、零编译、共享一份物理内存”地直接使用系统类。

1. **为什么需要它（解决什么痛点）**：每个 App 启动都要用到 `Object`、`String`、`Activity`、`View` 等数千个系统核心类。如果每个 App 进程启动时都从 `core-oj.jar`、`framework.jar` 重新解压 DEX、做安全校验、在自己堆里创建 `Class` 对象并跑 `<clinit>`，既严重拖慢冷启动，又会让几十个进程在内存里存几十份完全相同的系统类数据。
2. **两者分别存什么（对象快照 vs 机器码）**：
   - **boot.art（堆内存快照）**：按 ART 运行时堆内存的真实布局，提前把核心系统类的 `Class` 对象、`ArtMethod`/`ArtField` 结构、部分静态字段与常用 `String` 常量冻存成二进制镜像文件（相当于把系统类对象提前 `new` 好并拍成内存快照）。
   - **boot.oat（AOT 机器码）**：本质是 ELF 文件，存放上述系统类方法编译好的 ARM64/x86 原生机器码；`boot.art` 里每个 `ArtMethod` 的执行入口指针直接指向 `boot.oat` 中的机器码地址（另配套 `boot.vdex` 存原始 DEX 与校验信息）。
3. **怎么生成的（构建期固化 + APEX 更新重编）**：
   - **ROM 构建期**：编译系统镜像时（`dexpreopt`），工具链运行 `dex2oat` 读取 `BOOTCLASSPATH` 中的核心 jar 与预置类列表/profile，在编译期完成类加载、校验与预初始化，把堆对象序列化为 `boot.art`，把热点方法编为原生机器码写入 `boot.oat`，打包进 `/system/framework/<abi>/`（Android 10+ 拆分为 ART 模块主镜像 `boot.art` 与框架扩展镜像 `boot-framework.art`）。
   - **运行期更新**：若 ART APEX 在线升级导致版本签名不匹配，开机阶段由 `odrefresh` 在 `/data/misc/apexdata/com.android.art/dalvik-cache/` 自动重新编译生成。
4. **怎么用的（开机 Zygote 映射到全机 App 共享）**：
   - **Zygote 启动映射**：系统开机拉起 Zygote 初始化 ART 时，直接通过 `mmap` 将 `boot.art` 映射进进程虚拟地址空间作为堆中的 `ImageSpace`（跳过 DEX 解析与 `<clinit>`），并将 `boot.oat` 以只读可执行（`r-xp`）方式 `mmap` 进内存。
   - **fork 写时复制共享**：用户启动任意 App 时，Zygote `fork()` 出新进程，子进程直接继承这份 `boot.art` 与 `boot.oat` 映射；未修改的页面由内核通过写时复制（COW）让所有 App 与 `system_server` 共享同一批物理内存页。
   - **运行期直接执行**：App 调用 `String.length()`、`View.invalidate()` 等系统方法时，ART 直接在已映射的 `ImageSpace` 中取到 `ArtMethod`，跳转执行 `boot.oat` 里的原生机器码。
5. **实例（以 String 类与同时打开两个 App 为例）**：
   - **反例（若没有它俩）**：同时打开微信和支付宝时，两个进程都要各自从 `core-oj.jar` 解压解析 `String`、做校验、在各自堆里建 `String` 的 `Class` 对象并编译 `String.length()`，花双倍启动时间、占双倍物理内存。
   - **出厂固化**：厂商编译 ROM 时，已提前把 `String` 的 `Class` 对象与 `ArtMethod` 拍成堆快照写进 `boot.art`，把 `String.length()` 编成 ARM64 机器码写进 `boot.oat`，并把 `boot.art` 里的函数指针直接指向 `boot.oat` 的机器码入口。
   - **开机与运行**：开机启动 Zygote 时，直接 `mmap` 映射 `boot.art` 与 `boot.oat`；之后 `fork()` 出的微信、支付宝进程通过 COW 共享同一份物理内存页，微信执行 `"hello".length()` 时顺着 `boot.art` 的指针直接跳进 `boot.oat` 跑 ARM64 机器码。

实测（Android 13 模拟器）：位于 `/system/framework/<abi>/boot*.art` 与 `boot*.oat`，`/proc/<pid>/maps` 中 `system_server` 与 `SystemUI` 共享同虚拟地址的 `boot.oat` 只读可执行映射，`boot.art` 经重定位后挂载为镜像内存区。

**Q20: [done] Android 编译管线依次产出哪五类产物？**

Android 代码依次经过“开发机构建期（平台无关）→ 设备端编译期（绑定本机 ISA 与 boot image）”两段管线，形成完整的五类产物链：

1. **.class**：开发机 javac/kotlinc 生成的单类栈式字节码，仅作中间产物，不打入 APK。
2. **.dex**：开发机 D8/R8 合并去重与脱糖生成的寄存器字节码，打入 APK 供跨架构分发。
3. **.vdex**：设备端 dex2oat 生成的 DEX 验证缓存，避免启动期重复校验。
4. **.odex（.oat）**：设备端 dex2oat 生成的本机 AOT 机器码与类查找表，供 CPU 直接执行。
5. **boot.art / boot.oat**：系统固件预置的核心系统类堆快照与机器码，由 Zygote `mmap` 映射并供全机共享。

依据：《Android ART 虚拟机》01 篇 §1.1。

**Q21: [learning] APK 里的资源 XML 是文本还是二进制？**

是二进制。APK 内 `res/` 下的所有 XML 都经 AAPT2 编译：标签与属性名进字符串池、属性值写成 resource id＋类型值，文件头为 `03 00 08 00`（RES_XML_TYPE chunk）；Android Studio APK Analyzer 显示的文本是它**解码后的视图**，不是文件本体。

实测（本机 aapt2 构建最小 APK）：

```text
源码 res/layout/demo.xml    344 B，开头 3C 3F 78 6D（<?xm）
APK 内同名条目              312 B，开头 03 00 08 00（RES_XML_TYPE chunk）
人读还原                    aapt2 dump xmltree / Studio APK Analyzer
```

1. **解码视图的标志**：属性值出现 `@ref/0x7f0a001d`、`?ref/0x7f0403b2` 这类 resource id 数字写法——纯文本源码写的是 `@anim/xxx` 名字；`<?xml` 头也是分析器合成的。
2. **资源混淆的舞台在编译之后**：AndResGuard/AGP shrinker 改的正是二进制的路径表与资源名，所以混淆产物里是 `Lw.xml`、`OX.xml` 这类两字母名——名字能被改，反证资源早已编译。
3. **存储形态**：APK 内条目独立 deflate 压缩，小文件压缩后可能反而变大（317B → 335B 属正常）。
4. **边界**：`res/raw/` 与 `assets/` 下的文件不经 AAPT2 编译、原样存储；系统持久化文件 packages.xml 是另一种二进制 XML（ABX 魔数，见应用包管理册）——资源编译格式与 ABX 互不通用，解析器也各自独立。

依据：本机 aapt2 compile/link＋xxd 实测（build-tools 35.0.0）；AndResGuard/AGP resource shrinker 机制。
