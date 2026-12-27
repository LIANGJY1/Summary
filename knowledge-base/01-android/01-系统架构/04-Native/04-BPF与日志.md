# BPF 与日志服务

> 先确认内核能否采集事件，再核对日志如何写入和保留。Arena 与 sched_ext 属于较新内核专题，不能由 Android 13 版本号推断设备支持。

## 第一章 BPF 可观测与可编程边界

**Q1: [learning] 内核支持 BPF，为什么普通应用未必能用？**

BPF（Berkeley Packet Filter）由内核提供程序加载和事件处理机制。目标功能存在、通过校验、获得操作权限是不同条件。

1. **内核能力**：核对对应分支是否支持所需的程序类型、映射、辅助函数和附着点。启用 BPF 系统调用只说明存在相关入口。
2. **程序校验**：验证器通过只说明当前程序满足装载检查。若依赖即时编译或特定架构扩展，还要确认设备实现。
3. **访问权限**：加载、附着和读取结果分别受进程权限、SELinux 和节点访问规则约束。普通应用应优先使用 Perfetto 等平台开放的观测入口。

**Q2: [learning] 镜像已有 BPF 对象，为什么观测结果仍为空？**

镜像只提供待装载对象。应按装载、附着、触发和消费四个阶段逐一核实。

1. **装载**：检查目标对象是否匹配内核版本、架构和构建类型，再看加载器日志。平台加载完成标志不能证明每个可选程序都已加载。
2. **附着**：程序被固定在 bpffs 不代表已关联目标事件。AAOS 13 的 GpuMem 会对延迟注册的驱动跟踪点进行重试。
3. **触发**：确认事件存在且测试负载真的触发它，区分没有活跃数据、程序未执行与缓冲区丢失。
4. **消费**：核对用户态读取权限和采集服务。网络统计可能由独立的网络组件管理，不能只查平台加载器。

依据：AAOS 13 的 init.rc、GpuMem 实现。具体对象筛选规则以目标分支加载器为准。

**Q3: [learning] Perfetto 会自动展示 BPF 的聚合结果吗？**

不会。共用跟踪点只意味着两个消费者观察相同事件，不会让它们自动共享输出。

1. **ftrace 路径**：Perfetto 的 ftrace 数据源读取被启用的内核事件，得到逐条记录。
2. **BPF 路径**：程序把聚合值保存到 map 或环形缓冲区。用户态消费者必须读取这些结果并写入轨迹，才能在 Perfetto 中展示聚合数据。

**Q4: [learning] BPF Arena 与普通键值 map 有何不同？**

BPF Arena 是 BPF 程序与用户进程共享的稀疏内存区域，不是按 key 查询和更新 value 的普通 map。它适合在两侧共享含指针的数据结构，但创建 Arena 需要当前架构的 BPF JIT 支持，并遵守映射 flag、虚拟范围大小和地址边界限制。

1. **map 类型**：`BPF_MAP_TYPE_ARENA` 声明 Arena map 类型。它为 BPF 与用户空间提供共享地址区域，不提供常规键值语义，因此不能把 `lookup`、`update` 或 `delete` 当成哈希表操作使用。
2. **mmap 标志**：`BPF_F_MMAPABLE` 必须设置，表示该区域可通过 `mmap()` 映射到用户空间。缺少该标志时，Arena map 创建会失败。
3. **最大条目**：`max_entries` 表示 Arena 虚拟范围包含的页数。`max_entries × PAGE_SIZE` 最大为 4 GiB。该上限描述可寻址虚拟范围，不代表所有页面都会立即分配物理内存。
4. **地址边界**：若通过 `map_extra` 指定用户空间 VMA 起始地址，起始地址必须页对齐，整个 VMA 不能跨越一个 32 位地址边界。未固定地址时也要由内核选择满足边界条件的区域。
5. **架构支持**：当前 BPF JIT 必须支持 Arena。即使内核源码包含 Arena 实现，架构 JIT 不支持时 map 创建仍会返回不支持错误。
6. **运行时取舍**：Arena 让 BPF 与用户态可使用共享指针组织数据，但页面按访问或 BPF 分配路径建立，需由程序管理并发、对象生命周期和空间回收。它不会自动让应用的其他分配变少，也不会自动附着到任何事件。

**Q5: [learning] 如何确认 sched_ext 正在调度任务？**

`CONFIG_SCHED_CLASS_EXT=y` 只表示内核编译了 sched_ext 框架，不能证明某个 BPF 调度器已加载或正在调度任务。确认运行状态要查看当前状态、活动 ops 名称和启用历史，再结合调度器的 full/partial 配置判断目标线程是否由它接管。

```bash
adb shell 'cat /sys/kernel/sched_ext/state 2>/dev/null'
adb shell 'cat /sys/kernel/sched_ext/root/ops 2>/dev/null'
adb shell 'cat /sys/kernel/sched_ext/enable_seq 2>/dev/null'
```

1. **state**：`adb shell` 在设备上执行命令，`cat` 读取 `/sys/kernel/sched_ext/state`。当前值为 `enabled` 才表示 sched_ext 正在启用。`2>/dev/null` 将错误输出丢弃，方便兼容节点不存在的设备，但也会隐藏权限或节点错误，排障时应去掉后查看错误。
2. **root/ops**：`/sys/kernel/sched_ext/root/ops` 显示当前 root scheduler 的 ops 名称。它可确认哪份调度器处于活动状态，不证明它对所有任务生效。
3. **enable_seq**：这是本次开机以来单调递增的启用次数。非零只证明曾有 sched_ext 成功启用，不证明当前仍处于 enabled 状态。
4. **full 模式**：未设置 `SCX_OPS_SWITCH_PARTIAL` 时，sched_ext 接管 `SCHED_NORMAL`、`SCHED_BATCH`、`SCHED_IDLE` 和 `SCHED_EXT` 任务。因此普通应用线程的 policy 字段仍可能显示 `SCHED_NORMAL`，不能只在 `/proc/<pid>/sched` 中搜索 `SCHED_EXT` 来判断是否由 sched_ext 调度。
5. **partial 模式**：设置 `SCX_OPS_SWITCH_PARTIAL` 后，只有显式设为 `SCHED_EXT` 的任务进入 sched_ext。`SCHED_NORMAL`、`SCHED_BATCH` 和 `SCHED_IDLE` 仍由优先级更高的 fair-class 调度器处理。
6. **回退路径**：调度器主动退出、BPF 内部错误、runnable task 长时间停滞或触发 SysRq-S 时，内核会停用 BPF 调度器并将受管任务交回 fair-class。若调度器退出、接口报错或 watchdog 告警，应同时检查 sched_ext sysfs 状态和内核日志。

**Q6: [learning] sched_ext 如何选核、入队和派发？**

sched_ext 的调度回调把 CPU 选择、入队和分发拆成不同阶段。`select_cpu()` 提供唤醒时的 CPU 选择提示，`enqueue()` 决定任务排入哪条队列，`dispatch()` 在本地和全局队列都没有可运行任务时补充任务。

1. `select_cpu()`：在唤醒阶段给出 CPU 选择提示，可省略并使用默认实现。返回值不是绑定关系，核心调度器仍可按任务亲和性等条件修正选择。
2. `enqueue()`：决定唤醒任务进入 全局分发队列（Dispatch Queue，DSQ）、某 CPU 的 local DSQ，或由调度器暂存在自定义队列。默认实现可把任务放入 global DSQ。
3. `dispatch()`：当当前 CPU 的 local DSQ 和 global DSQ 都没有可运行任务时调用，用于从 BPF 自定义队列取任务并移入可执行队列。只使用内建 DSQ 的调度器通常不需要实现它。
4. **DSQ 执行**：每个 CPU 只从自己的 local DSQ 选择当前任务。调度器可以建立自定义 DSQ，并按 FIFO 或虚拟时间顺序管理其中的任务，再把它们分发到 local DSQ。

先确认目标内核确实启用了对应调度器。对同一线程分别记录唤醒选核、排队和实际开始运行的 CPU，迁移会让三个位置不同。

**Q7: [learning] sched_ext 的性能目标如何影响 CPU 调频？**

在支持该机制的内核中，sched_ext 可向 schedutil 提供相对性能目标。该目标是调频输入，不能直接当作实际频率。

1. **提出目标**：调度器通过 scx_bpf_cpuperf_set 指定目标处理器和性能比例，数值范围从 0 到 SCX_CPUPERF_ONE。
2. **硬件响应**：实际频率还受频率表、策略组、温控和驱动限制。请求成功不保证立刻达到目标频点。
3. **验证收益**：固定负载，关联任务唤醒、调度等待、实际频率和完成时间。只有频率变化时，不能直接推断端到端延迟改善。

## 第二章 Android 日志服务

**Q8: [learning] Android 日志写入、保存和读取如何分工？**

logd 独立维护日志缓冲区。写入和读取使用不同的套接字，因此应用退出后，尚未被淘汰的记录仍可能可读。

![日志服务架构：写入端进程内的 Log/Slog/EventLog 经 JNI 与 liblog 写入 logdw socket，logd 的 LogListener 接收后存入 LogBuffer，读取端经 logdr 订阅](assets/日志服务架构.png)

1. **写入**：liblog 通过 logdw 发送消息，内核提供发送进程的身份信息。
2. **保存**：LogListener 把记录交给 LogBuffer，按缓冲区类别和容量管理。
3. **读取**：logcat 等读取端通过 logdr 请求记录，实际可读范围受身份、权限和查询条件约束。

**Q9: [learning] 一条 Log.d 如何写入 logd，过滤能省掉哪些成本？**

Log.d 经 Java 原生桥和 liblog 发往 logd。原生层过滤可以避免后续写入，却无法撤销调用前的字符串构造。

1. **求值**：Java 调用前就会计算参数，包括字符串拼接和对象格式化。高频路径可在格式化之前先检查 Log.isLoggable。
2. **跨语言转换**：println_native 取得标签和消息，转换为原生接口需要的字符串。
3. **级别判断**：liblog 按标签和优先级判断是否写入。被过滤的消息不再进入发送路径。
4. **发送与接收**：放行的消息由 LogdWrite 组织日志头和载荷，经 logdw 发给 logd。LogListener 结合内核提供的发送方凭据处理记录。

**Q10: [learning] 普通日志写入遇到 logd 背压会阻塞调用线程吗？**

常规 AOSP liblog 的普通日志采用非阻塞数据报套接字。缓冲区满时可能丢弃当前消息，不能把这一结论推广到所有日志类型。

1. **写入端**：出现 EAGAIN 时，liblog 可记录丢弃计数。反复重试会增加负担，格式化与系统调用本身也有成本。
2. **服务端**：已经进入 logd 的记录仍可能因容量限制被淘汰。`adb logcat -g` 可查看缓冲区容量，不能据此确定某条记录在哪一步丢失。
3. **特殊路径**：security 日志使用独立的阻塞套接字，应按实际构建和日志类型判断。

**Q11: [learning] logcat 的标签和正则过滤在哪里生效？**

标签、级别和正则表达式由 logcat 客户端过滤，主要减少显示内容。要减少从 logd 读取的记录，应先缩小读取范围。

1. **读取范围**：-b main 选择主日志缓冲区，--pid 限定进程。省略这些条件时，读取范围取决于默认缓冲区、权限和其他选项。
2. **客户端过滤**：`MyApp:V` 保留 MyApp 的 Verbose 及以上消息，`*:S` 静默其余标签。省略后者可能仍有其他标签输出，--regex 则进一步筛选消息文本。
3. **显示格式**：-v threadtime 选择包含线程和时间的输出格式，不改变读取或筛选范围。

**Q12: [learning] 故障日志缺失，如何区分没写入和被覆盖？**

沿生成、写入、保留和读取四步缩小范围。重启后才抓到的空日志，无法单独证明故障分支没执行。

1. 检查构建是否裁剪日志、标签级别和进程内限流。给同一操作记录请求号与低频计数，避免靠加大打印量验证。
2. 复现前就从有权限的端点持续采集对应 buffer。对照 `logcat -g` 的容量和 `logcat -b all -d` 的事后快照。实时流有记录而事后快照缺失，优先看轮转、清空和重启。
3. 两处都缺时，核对读取 UID、buffer、标签及写入失败计数。系统跨重启问题还需对齐启动批次，按设备能力补查 pstore。

依据为 Android 13 `system/logging/liblog/logd_writer.cpp` 与 `system/logging/logd`。
