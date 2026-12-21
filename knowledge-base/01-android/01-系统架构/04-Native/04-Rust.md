# 平台 Rust 与 FFI

> 边界：本文回答 Android 平台引入 Rust 的安全动机、Rust Binder 服务调用链、设备端编译配置、分配器与 panic 边界，以及系统服务性能测量方法。平台语言全景归 [分层与演进](../01-Android分层/01-Android分层.md)。源码版本分别注明。Q 序列供 atlas 同源直读。

**Q1: [learning] Android 平台为什么引入 Rust？**

Android 引入 Rust 主要为了降低新增原生代码的内存安全风险。Google 2021 年公布的历史数据中，约七成 Android 高严重性漏洞涉及内存安全，不能把该比例当作当前统计。

1. **机制**。所有权、借用检查和类型约束能在编译期排除许多悬垂引用及数据竞争，安全索引还会检查越界。
2. **边界**。unsafe 代码、外部函数接口（Foreign Function Interface，FFI）和第三方依赖仍需审查。语言机制也不能自动消除业务逻辑错误。
3. **落地**。先覆盖新增代码和可独立替换的组件，保留明确的跨语言所有权契约，避免一次性重写成熟系统。

**Q2: [learning] Keystore2 这样的 Rust Binder 服务会先经 JNI 和 C++ AIDL 中转吗？**

Rust 服务可以直接使用 Rust AIDL 后端处理 Binder 请求，无需先实现一套 C++ 服务。客户端自己的 Java 到原生桥接则是另一层。

1. **客户端**。Java 代理封送请求，经 BinderProxy 的 Java 原生接口（Java Native Interface，JNI）进入原生 Binder 栈。
2. **跨进程**。Binder 传递事务码和按契约编码的数据，双方无需使用同一种语言。
3. **服务端**。Keystore2 的 Rust 入口注册服务，Rust 生成代码分派给实现。判断其他组件时应核对目标版本的入口和生成后端。

依据：AOSP android-17.0.0_r1 的 system/security/keystore2 服务入口。

**Q3: [learning] AAOS 13 的 Soong 为设备端 Rust 设置了哪些编译参数？**

AAOS 13 的 Soong 显式配置了优化、整数溢出检查、栈展开表和 panic 策略。最终链接还须看产物类型及模块配置。

1. `-C opt-level=3` 请求高等级常规优化，省略时 rustc 默认为 0。实际提速要用目标负载验证。
2. `-C overflow-checks=on` 开启整数溢出检查，检测到溢出会触发 panic。省略时取决于调试断言，优化构建也不能据此推定关闭。
3. `-C force-unwind-tables=yes` 强制生成栈展开表，便于诊断，省略时由目标平台决定。保留展开表不等于允许从 panic 恢复。
4. `-C panic=abort` 指定 panic 时终止进程。省略时由目标决定，许多目标默认选择 unwind。
5. `lto.thin` 默认开启，适用的最终链接会加入 `-C lto=thin` 做跨 crate 优化。显式关闭会跳过该分支，rlib 等中间产物不按最终链接处理。

依据：AAOS 13 的 build/soong/rust/config/global.go、builder.go、compiler.go 和 rustc 的 Codegen Options。

**Q4: [learning] Rust Android 代码的堆分配怎样关联到 native allocator？**

Rust 的 String、Vec 等通过当前程序选定的分配器取得堆存储。只有请求最终转到平台分配入口时，Bionic 的分配器选择才与这些内存直接相关。

1. **查 Rust 侧**。检查是否声明全局分配器、目标标准库的默认实现和最终符号绑定。没有显式声明并不能单独证明使用了哪一种分配器。
2. **查设备侧**。Android 11 起多数设备采用 Scudo，部分低内存产品仍使用 jemalloc。用实际分配调用栈核对。
3. **查释放边界**。跨语言传递缓冲区时，要约定由谁释放及使用哪套分配接口。平台使用同一底层分配器也不保证两侧容器布局和析构规则兼容。

**Q5: [learning] Android 设备构建使用 panic=abort 时，catch_unwind 为什么不能恢复 FFI 调用？**

`catch_unwind` 只能捕获通过栈展开传播的 Rust panic。Android 设备构建使用 `panic=abort` 时，panic 直接终止进程，所以它不能在 FFI 入口恢复调用。跨语言边界的可预期失败应使用显式错误结果，而不是把 panic 当作常规控制流。

1. **策略决定行为：**`unwind` 会展开 Rust 栈，`catch_unwind` 才可能在同一线程捕获这类 panic。`abort` 直接终止进程，不执行可恢复的展开流程。
2. **FFI ABI 限制：**普通 `extern "C"` 是不允许 unwind 穿越的 ABI。即使其他构建采用 `unwind`，也不能默认让 panic 越过 C ABI 或 C++ 异常越过不支持 unwind 的边界。跨语言展开必须使用明确支持它的 ABI，并遵守各语言运行时限制。
3. **错误表达：**参数校验、资源不可用和服务调用失败等预期情况应由 Rust API 返回 `Result`，再映射为 C 错误码、AIDL `Status` 或协议状态。内部不变量被破坏时可以 panic，但设备端会按 abort 策略终止进程，不能承诺局部恢复。
4. **诊断能力：**`force-unwind-tables=yes` 只强制保留 unwind tables，不会把 `panic=abort` 改成可恢复展开。崩溃诊断信息与进程内异常恢复是两种不同能力。

**Q6: [learning] 评估 Android Rust 服务性能时，怎样拆分 Binder、FFI、JNI 和业务成本？**

按调用边界测量，不用语言标签或空函数微基准推断服务性能。Perfetto 用于观察端到端时间线，simpleperf 用于采样 CPU 热点。先定位排队、复制、锁、分配或硬件调用，再决定优化位置。

1. **Binder：**区分调用方等待、服务端排队与执行、序列化、内核事务和回复时间。只在服务函数内计时会漏掉排队和调度延迟。
2. **FFI/JNI：**分别记录桥接调用、字符串/数组转换、分配与复制。检查对象所有权和线程附着成本。只比较跨边界空调用不足以代表真实负载。
3. **服务工作：**观察数据库、锁等待、HAL/TEE 等业务阶段，避免把它们的时间归因给语言边界。
4. **产物与内存：**用 ELF/size 工具查看二进制构成，用堆采样和进程内存指标检查分配与驻留内存。确保符号和 build ID 匹配后再解读采样。

比较前固定设备、构建、负载和采样条件，并用同一指标重复测量。只有剖析数据指出 bridge 或 linkage 是主要成本时，才优先改这些边界。
