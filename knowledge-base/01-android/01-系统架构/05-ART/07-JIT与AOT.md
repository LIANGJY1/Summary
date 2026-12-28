# 第 23 章　JIT与AOT

[上一章](06-GC.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](08-并发与锁.md)

> 应用编译策略、预编译产物的使用条件和运行期反优化。格式见 [DEX](02-DEX.md)，安装调度见 [PMS](../../03-系统服务/04-PMS/01-PMS.md)。

## 第1节　编译策略与配置文件

**Q1: [learning] speed-profile 没有可用 Profile 时会怎样？**

Android 14 起，ART Service 管理应用的设备端优化。普通应用请求 speed-profile 却没有可用热点记录时，通常回退到 verify。

1. **verify** 验证 DEX，不为应用方法生成提前编译（Ahead-of-Time，AOT）代码。
2. **speed-profile** 根据 Profile 选择方法编译。新装应用也可能从安装渠道取得有效 Profile。
3. **speed** 尽量编译所有可编译方法，不依赖热点记录。被其他应用加载的代码因隐私限制不能直接使用本地 Profile，可能走专门的共享回退策略。

区分没有采集到热点、已有文件但与当前 DEX 不匹配、编译任务尚未执行。分别核对包版本、配置文件接受情况和最终编译记录。

依据：AOSP《ART Service configuration》《Configure ART》。

**Q2: [learning] pm.dexopt.* 怎样按场景选择默认编译过滤器？**

Android 14 起 ART Service 根据编译原因选择默认过滤器。下列是 AOSP 的标准配置，设备可覆盖，不能从开机配置推断某次应用安装的实际结果。

1. **系统启动**：first-boot、boot-after-ota 和 boot-after-mainline-update 默认使用 verify，控制启动阶段工作量。
2. **后台优化**：bg-dexopt 默认使用 speed-profile，在满足调度条件时按已积累的热点编译。
3. **降级和手动触发**：inactive 和 cmdline 默认使用 verify，显式指定过滤器时需核对实际请求。
4. **共享代码**：shared 的标准回退值为 speed，在无法使用合适的外部 Profile 时生效。

依据：AOSP《ART Service configuration》中 pm.dexopt.<reason> 与 pm.dexopt.shared。

**Q3: [learning] Cloud Profile 会让首启直接执行云端机器码吗？**

不会。Cloud Profile 提供聚合的使用热点，设备仍需按目标架构和本地环境编译。首启能否用上 AOT 取决于编译是否已完成并覆盖启动路径。

1. **Cloud Profile** 由分发渠道根据真实使用情况聚合，新版本发布初期可能尚未积累足够数据。
2. **Baseline Profile** 由开发者预先描述关键路径，安装渠道和设备支持时可提前用于优化。
3. **本地 Profile** 在设备运行应用后逐渐形成，可指导后续后台优化，无法追溯改善已经发生的首次启动。

## 第2节　预编译产物与失效

**Q4: [learning] 预装应用目录中 oat/arm64 下的 odex 与 vdex 有何作用？**

预装应用的 oat/arm64 目录通常存放系统制作镜像时经 dexpreopt 生成的 64 位 ARM 产物，目的是减少设备上的重复验证与编译。

1. **分工**：.odex 可包含已编译方法和元数据，.vdex 保存验证依赖等信息。
2. **替换 APK**：直接替换文件不会同步生成新产物。若旧代码与当前 DEX 不匹配，ART 需要选择其他可用产物或回退执行。
3. **缺失边界**：APK 保留可用 DEX 时，仍可能通过解释或即时编译运行。对构建时已移除 DEX 的预装包，不能直接套用此结论。

依据：Android 13 的 build/soong/dexpreopt/dexpreopt.go、art/runtime/oat_file_assistant.cc。

**Q5: [learning] AOT 产物何时失效，为什么仅看文件存在不够？**

ART 需要校验产物依赖并确认目标方法有可用代码。文件仍在磁盘上，只能证明发生过某次生成或安装。

1. **检查输入**：APK 更新可能改变 DEX 校验值，系统更新可能改变启动类路径或启动镜像，类加载器上下文变化也可能改变同名类的解析结果。
2. **判断复用范围**：OatFileAssistant 检查相关依赖。机器码不可复用时，验证数据若仍满足条件，可以单独复用。
3. **核实实际执行**：结合优化状态、产物位置和加载日志判断选择了哪个文件。部分编译时还要确认目标方法是否被覆盖。

依据：Android 13 的 art/runtime/oat_file_assistant.cc、oat_file_manager.cc。

**Q6: [learning] Profile、DM、SDM 与 SDC 分别交付什么？**

Profile 描述应优化哪些代码，另外三类产物分别承担元数据传递、预编代码交付和本机匹配记录。

1. **Profile** 记录类与方法信息。专门供构建工具重排 DEX 的 Startup Profile 不承担设备端编译任务。
2. **DM（Dex Metadata）** 是与 APK 配套的归档，可包含 primary.prof 或 primary.vdex 等数据。
3. **SDM（Secure Dex Metadata）** 可携带目标指令集的 primary.odex，供支持该路径的 ART 选择。
4. **SDC** 是设备生成的匹配缓存，可记录 SDM 时间戳等上下文，不能代替安装期的签名验证。

依据：AOSP ART 主干 runtime/dex2oat_environment_test.h、oat_file_assistant.cc。Android 13 本地分支不含这条 SDM 路径。

## 第3节　执行验证与反优化

**Q7: [learning] 如何判断 ART 是否真的采用了 SDM 预编译代码？**

支持 SDM 的实现中，安装接受文件、运行时选中产物和目标方法执行机器码是三个不同结论。

1. **安装**：核对签名和指令集对应关系，检查本机是否仍执行了 dex2oat。仅见文件存在不能证明跳过本地编译。
2. **加载**：核对 SDM 内的 primary.odex、配套 DM 的 primary.vdex，以及 DEX、启动类路径和加载上下文匹配情况。
3. **验证**：检查产物位置与加载日志，确认选中 SDM 内的代码。测量时固定设备和 APK，分别比较仅 APK、附 DM、再附 SDM 的安装与首启耗时。

依据：AOSP ART 主干 runtime/oat_file.cc、oat_file_assistant.cc。

**Q8: [learning] ART 反优化有哪些触发场景，如何判断其健康度？**

反优化是将编译执行状态恢复为可继续解释执行的状态。它可能只涉及当前编译帧，也可能涉及更多帧。

1. **触发**：例如实际接收者不符合内联假设、循环边界检查优化的保护条件失败，或调试器请求恢复解释执行。
2. **恢复**：ART 利用编译期保留的映射重建方法、指令位置和虚拟寄存器值，内联调用也可能恢复成多个逻辑帧。
3. **判断影响**：在相同构建类型和负载下检查同一热点是否反复反优化，并对照耗时。调试介入本身会改变执行路径。

依据：Android 13 的 art/runtime/deoptimization_kind.h、quick_exception_handler.cc。
