# 原生内存诊断与符号化

> 合并 heapprofd、原生内存诊断与符号化。

## 第一章 heapprofd

**Q1: [learning] 量产 user build 上谁可以采集 Native 堆？普通应用线上如何申请？**

权限判断同时看会话发起者与目标应用属性（材料按 Android 17 的 `CanProfileAndroid()` 核对。heapprofd 自 Android 10 引入，本地 AAOS13 树无 `external/perfetto`，bionic 侧已核对）：

1. **Shell 或未指定发起者：**目标应用须声明 `profileable_from_shell`（`<profileable android:shell="true" />`）或 `debuggable`。
2. **Trusted-system 发起者：**由 `traced` 赋予受信系统会话身份，普通 App 写入自己的配置也不会获得；目标只需 `profileable` 或 `debuggable`。
3. **平台 UID：**user build 上小于 `AID_APP_START` 的 UID 只允许 trusted-system 发起；isolated process 的判定更严格。
4. **Installer 过滤：**`target_installed_by` 只会缩小目标集合，不会授予权限。AAOS13 已核对 bionic 的 `malloc_heapprofd.cpp`：安装是多步流程，且已有不兼容 malloc hook（如 GWP-ASan/malloc debug 占用 dispatch）时 heapprofd 会拒绝安装。

普通 App 的线上路径是 Android 15+ 的 `ProfilingManager` 请求自己的 heap profile：系统核对 Binder 调用 UID 与包名、配置目标固定为调用方包名、受单应用与全系统限流，请求被接受只表示开始尝试、不保证生成结果文件（`ERROR_FAILED_RATE_LIMIT_PROCESS`/`_SYSTEM`/`_INVALID_REQUEST` 等错误码要分别记录）。`:remote` 等次要进程不会自动加入。AAOS13（Android 13）没有 `ProfilingManager`。QA 复现走另一条路：release APK 声明 `android:shell="true"` 后在 user build 上由 shell 侧 Perfetto/`tools/heap_profile` 采集——它依赖本地调试通道，不代表 App 能在用户手机上自行启动系统采集。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q6 -->

**Q2: [learning] heapprofd 能回答什么？如何用连续 profile 判断 Native 泄漏？**

heapprofd 对采集开始后的受支持 native 分配进行抽样，不是完整堆快照。`Total` 汇总窗口内分配事件，包含已释放分配；`Unreleased` 估计窗口结束时仍未释放的采样分配。首次 dump 不含采集前分配的历史，不能代表进程完整基线。

判断泄漏时，在稳定场景中重复操作并连续采集；若相同调用栈的未释放量持续上升、场景结束后不回落且结果可复现，才构成泄漏线索。默认 heapprofd 不覆盖直接 `mmap`、图形缓冲或 GPU 分配，采样也可能漏掉小分配；Java heap dump 可补充对象引用关系。目标 user build 应确认应用满足 profileable/debuggable 条件，并检查 trace 中确有有效样本。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q6；03-resource-domains/01-memory-performance.md · Q3/Q4 -->

**Q3: [learning] “Native Heap RSS 减 heapprofd unreleased 等于碎片”为什么不成立？**

因为三个数字的范围逐步扩大，不是同一口径的差值关系：

1. heapprofd 记录采样到的 malloc/new 请求与 free。
2. malloc_info 与 allocator 统计覆盖分配器管理的 arena、cache 与仍持有的页面。
3. Native Heap RSS/PSS 是已驻留页，还受 page size、共享、swap 与采样时刻影响。

差值可能来自多种口径差异，不能直接命名为“碎片”：

1. 未采样到的分配或采集开始前的历史分配。
2. allocator cache、对齐与页内空洞。
3. 直接 mmap、统计分类差异或 ZRAM 换出。
4. 两个工具采样时刻不同。

判断碎片时，先确认 live allocation（未释放分配）确实已下降，再看 allocator 统计与 smaps 匿名驻留页是否同步回落。RSS 滞后回落本身不能单独命名为泄漏或碎片。

**Q4: [learning] 正式包无法采集 Native 堆调用栈时，怎样缩小内存增长范围？**

没有可靠调用栈时，只能用同一发布构建、同一进程和可重复场景做前后差分，不能把映射增长直接归给某个库。

1. 先确认目标是否满足 heapprofd 的 profileable 条件，并检查 trace 是否包含有效分配样本。
2. 同步记录 `dumpsys meminfo`，在有权限的环境对比匿名映射、Native Heap 与图形内存的变化。
3. 保持场景与采集窗口一致，重复结果后再选择对应分配域继续调查；缺少调用栈时将结论标为候选范围。

malloc debug 是否可用取决于构建与系统调试配置，应先在受控设备验证。userdebug 可以开放更多诊断能力，但不能代替量产构建上的复核。

依据：Perfetto Callstack-based Allocation Profiling 文档。

**Q5: [learning] malloc debug、HWASan 与 MTE 应如何选择？**

按检出目标与运行前提选择：

1. **malloc debug（API 24+）：**在分配器前加入 shim，用 `guard`/`front_guard`/`rear_guard` 检测越界写、`free_track` 提高 use-after-free 检出机会、`backtrace` 记录分配栈，适合错误在分配器检查点才显现的场景；它会改变被测进程的时序与内存行为，不能开在生产或性能基准里。
2. **HWASan：**由编译器插桩并用影子内存保存地址标记，要求 ARM64、重编译目标 native 代码，且使用 libc++ 时必须选 `c++_shared`。Android 10 至 Android 13 上应用运行依赖 HWASan 系统镜像，Android 14 起普通系统才能用 `wrap.sh`（`LD_HWASAN=1`）启动 debuggable 应用（材料口径，AAOS13 属于前一档）。
3. **MTE：**由 Arm CPU 比较指针标记与内存标记，需要 SoC、内核与系统支持，应用通过 `android:memtagMode`（API 31+）请求；`sync` 在出错指令处触发信号、精度高，`async` 精度低。

三者都是测试变体工具。只是想找“哪些调用栈在持续分配”，默认选择仍是 heapprofd 而不是它们。

**Q6: [learning] Native 分配归因何时使用 Hook？它能覆盖全部 malloc 吗？**

优先使用 heapprofd 等受支持的分配采样工具。只有需要观察特定调用路径、且目标构建无法提供所需分配栈时，才考虑 Hook；结果必须注明覆盖范围与运行时扰动。

PLT/GOT Hook 只能捕获经目标 ELF 动态重定位槽发出的调用；内联、静态调用、直接绑定、`dlsym()` 后直接调用或未纳入扫描的 ELF 都可能绕过。Inline Hook 改写函数入口，但要处理指令搬迁、并发与指令缓存，也不能保证所有分配都经过该入口。普通应用的可执行内存权限取决于映射类型、SELinux 与设备策略，不能简单断言一律禁止或一律允许。实现机制与风险见[原生层稳定性治理](../../01-系统架构/04-Native/05-Native稳定性.md)。

<!-- 来源：02-tracing/03-runtime-profiling.md · Q7/Q8/Q9 -->

**Q7: [learning] RWX 策略能否判定普通应用的 Inline Hook 一定失败？**

没有。AAOS13 的 `system/sepolicy/private/app.te` 第 192 行仍写着 `allow appdomain self:process execmem;`（本地源码核对），材料按 Android 17 核对的结果同样是 appdomain 保留 `execmem` 许可，源码注释给出的用途包括 WebView 和应用自带的 JIT 编译器。“普通应用禁止所有 RWX”的统一规则并不存在。

要把边界说准，需要区分几层：`execmem` 管理匿名可执行内存的映射（Inline Hook 分配 trampoline 页走的就是它），`execmod` 管理文件映射改写后继续执行，两者是不同权限。`mprotect()` 只能改变当前进程有权操作的映射。APEX 只读文件系统阻止的是磁盘文件改写，进程内已映射页能否临时修改还要看 VMA 属性与策略。量产环境还可能启用 CFI、BTI/PAC 或 MTE，SELinux 通过只是前提之一。所以正确结论是：execmem 许可让 Inline Hook 在普通应用里“可行”，但不保证每一次 `mmap`/`mprotect` 成功——文件类型、厂商 SELinux 策略和加固机制都可能拒绝。工程做法是记录框架返回的每个错误码，Hook 安装失败时降级关闭该项观测并继续运行业务，而不是把 Hook 成功当作启动条件。

## 第三章 原生符号化

**Q8: [learning] Native 栈回溯与符号化有什么区别？**

unwind 用崩溃现场（寄存器、栈内存、映射）按回溯规则恢复调用帧，symbolication 用匹配构建的符号文件把地址还原为函数与行号。两者依赖的证据不同，任何一环版本不匹配都会产出可读但错误的堆栈。AAOS13 的 `crash_dump` 使用 `libunwindstack`，它能读取 DWARF CFI、32 位 ARM 的 `.ARM.exidx`、frame pointer，并识别 ART 的 JIT 与 Dex 虚拟帧。

回溯信息来源的取舍：DWARF CFI（`.eh_frame`/`.debug_frame`）在优化构建下也能描述寄存器恢复规则，但元数据可能被裁剪。frame pointer 读取简单、适合高频采样，但任何一层省略 FP、尾调用或栈破坏都会截断（arm64 默认保留 FP、arm32 默认不保留）。启发式栈扫描只能提供候选地址，误报高。错误符号“看起来对”的原因是：错误 ELF 也可能在相同偏移附近存在函数并输出语法完整的函数名，所以服务端校验不能只看“是否输出函数名”，而要核对 Build ID 完全匹配、地址落在可执行 `PT_LOAD` 范围、函数范围覆盖输入地址、同一事件同模块帧使用同一 Build ID，不匹配时明确标记缺失或错误，不能回退到同名最新版符号。

<!-- 来源：04-reliability/02-stability-and-crash.md · Q19 -->

**Q9: [learning] ART 的崩溃在 tombstone 里长什么样？**

ART 的主动 fatal 检查可能经 Runtime::Abort 留下 `Abort message: 'Check failed: …'`。其他原生故障也可能直接产生信号，例如 `SIGSEGV in art::…`，不能一概归为主动 abort。排查时区分 CheckJNI 误用、boot 镜像或 oat 不匹配，以及编译器/JIT 等原生崩溃，再结合实际栈确认。

**Q10: [learning] Native 与 R8 符号产物怎样按构建归档并验证？**

符号必须与发布二进制一一对应。归档最终 APK/AAB、构建变体、ABI、每个 native 库的 Build ID、未剥离 ELF 或 debug symbols，以及同次构建的 R8 `mapping.txt`。仅有版本号或 `.so` 文件名不足以选中正确符号；同版本重新构建也可能产生不同地址布局。

AGP 4.1+ 的 `debugSymbolLevel` 中，`SYMBOL_TABLE` 可恢复函数名，`FULL` 还包含文件与行号。第三方库进入构建前若已剥离调试信息，AGP 无法补回。发布前核对 stripped 与 unstripped ELF 的 Build ID，并用已知栈验证符号化；启用 R8 或包含 native 库却缺少对应映射/符号时，应阻止发布或记录明确豁免。符号化后再生成跨版本问题签名，保留原始事件以便重聚类。

<!-- 来源：05-observability/01-observability-governance.md · Q5；02-tracing/03-runtime-profiling.md · Q11/Q12 -->
