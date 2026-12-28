# 第 24 章　Zygote

[上一章](03-init配置.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-系统服务启动.md)

> Zygote 创建、预加载、进程派生、USAP 与特殊进程。boot image 产物格式与编译管线见 [DEX与产物](../../01-系统架构/05-ART/02-DEX.md)。

## 第1节　进程模型与启动入口

**Q1: [learning] Android 应用为什么要使用多个进程？**

应用可以把需要独立地址空间或故障隔离的组件放进单独进程。若只想避免主线程阻塞，先评估工作线程，额外进程还会增加通信和内存成本。

1. **隔离**：进程边界能限制部分崩溃的影响。普通同应用多进程通常仍共享用户标识，仅分进程不能建立权限隔离。
2. **状态**：静态字段、单例和普通对象缓存只存在于各自进程，进程间通信（Inter-Process Communication，IPC）需要显式传递或共享数据。
3. **成本**：每个进程都要维护地址空间、运行时和线程等状态，通常增加内存与启动成本。多进程本身不会把主线程工作自动变成后台任务。
4. **命名**：以冒号开头的 `android:process` 值表示应用私有进程名，系统会把它与应用包名组合。进程名不能用于推断线程数、调度优先级或隔离强度。

只有在隔离边界、组件部署或系统约束确有需要时才采用多进程，并为跨进程状态、生命周期和错误恢复设计明确协议。

**Q2: [learning] [tags:系统启动] Zygote 在进程创建中做什么？**

Zygote 是已初始化 Android 运行时 ART（Android Runtime）的模板进程。通过派生子进程，系统可以复用运行时和预加载内容。

1. **主 Zygote**：启动期间直接派生 system_server，随后处理普通应用进程创建请求。
2. **应用子进程**：继承初始化状态，再设置用户身份、安全域等进程专属信息并进入应用入口。
3. **成本**：写时复制允许共享未修改的内存页，子进程写入和业务初始化仍会产生私有内存。

**Q3: [learning] [tags:系统启动] 谁负责启动 Zygote？**

Android 13 由 init 启动 Zygote。`system/core/rootdir/init.rc` 根据 `ro.zygote` 导入对应的服务配置，正常启动时在 `late-init` 中排入 `zygote-start`，再按加密状态执行相应动作。

以 `zygote64_32` 为例，`init.zygote64_32.rc` 定义主、次两个服务。主进程执行 `app_process64`，参数包含 `--start-system-server`。次进程负责另一种 ABI 的请求，不再创建一份 system_server。

排查时先看 `getprop ro.zygote` 和实际导入的 rc，再看 `getprop init.svc.zygote`、进程参数和 ART 初始化日志。只有服务定义，没有对应事件或属性条件，进程仍可能没有启动。

**Q4: [learning] [tags:系统启动] app_process 如何进入 Zygote？**

app_process 识别到 `--zygote` 后，通过 AndroidRuntime::start 启动虚拟机、注册原生方法，再调用 ZygoteInit.main。实际使用 32 位还是 64 位程序由生效的 rc 决定。

1. **入口与模式判别**：app_main.cpp 的 main 先构造 AppRuntime，再解析参数：--zygote 置 zygote 模式并设进程 nice 名（zygote64 或 zygote）。带 --zygote 走 runtime.start(ZygoteInit)。否则把首个非选项参数当入口类走 RuntimeInit 路径——同一个二进制服务 zygote 与普通 app_process 两种用途。
2. **启动虚拟机**：JniInvocation.Init 选定 JNI 实现，startVm 调 JNI_CreateJavaVM 启动 ART，VM 参数来自系统属性与命令行透传。onVmCreated 做子类创建后处理。
3. **注册 JNI**：startReg 按 gRegJNI 函数表批量注册 framework 的 JNI 方法，此后 Java 侧 native 方法才能找到 native 实现。
4. **调用 Java main**：类名转斜杠形式后 FindClass，GetStaticMethodID 找 main([Ljava/lang/String;)V，CallStaticVoidMethod 以组装好的 String[] 参数调用 ZygoteInit.main。该线程从此成为 VM 主线程，main 不返回则进程不退出。

ZygoteInit.main 的 preload、forkSystemServer 和 runSelectLoop 都在这条入口链上。Android 也可通过其他 app_process 路径启动运行时，不能断言所有 Java 进程都由 Zygote 派生。以上按 AAOS 13 app_main.cpp 与 AndroidRuntime.cpp 核对。

**Q5: [learning] [tags:系统启动] 主 Zygote 和次 Zygote 怎么分工？**

双架构设备依据应用二进制接口 ABI（Application Binary Interface）选择 Zygote 实例。实例数量和主次顺序取决于产品配置。

1. **主实例**：由启动脚本传入 --start-system-server，负责创建 system_server，并处理自身支持架构的应用请求。
2. **次实例**：服务另一种架构，不再创建 system_server。是否延迟预加载取决于启动参数。
3. **验证**：对照 ro.zygote、实际启动脚本和目标进程架构。双实例配置下，system_server 的启动路径还可能等待次实例就绪。

## 第2节　进程派生与共享

**Q6: [learning] [tags:系统启动] fork 如何降低应用进程创建成本？**

fork 后可写私有映射通过 COW（写时复制）共享尚未修改的物理页，写入时再按内核实现处理缺页和复制。fork 还需复制进程和内存管理结构，映射类型、页状态和后续写入都会影响实际成本。

16 KB 页改变了普通基页的粒度：一次触及少量字节也可能使更大的页面变为私有页。缺页次数和内存开销还受访问分布、页复用和映射类型影响，不能只凭页大小推断。应在目标设备比较共享页、PSS 和 Private_Dirty，并注明页大小与工作负载。

**Q7: [learning] [tags:系统启动] Zygote 为何限制线程和文件描述符？**

fork 后子进程只保留发起调用的线程，但会继承地址空间里的锁状态和打开的文件描述符。未经处理的共享状态可能使子进程死锁或持有不应保留的资源。

1. **线程**：预加载阶段限制线程创建，在 fork 前协调运行时线程暂停，完成后分别恢复父子进程所需的运行时状态。
2. **Binder**：子进程初始化时再启动 Binder 线程池，避免在模板进程中提前建立线程和锁依赖。
3. **描述符**：子进程按用途关闭或调整继承的描述符，例如普通应用不需要保留 Zygote 的服务端监听入口。

## 第3节　运行时镜像与预加载

**Q8: [learning] ART 如何选择启动镜像？**

Android 13 的 GetDefaultBootImageLocation 在允许使用 ART 模块数据时，先找当前指令集的完整启动镜像，再尝试最小镜像。禁止使用该目录或两者都不存在时，回到系统预置镜像路径。

1. **完整镜像**：检查 `/data/misc/apexdata/com.android.art/dalvik-cache` 下与指令集匹配的 `boot.art`。路径选择只说明找到了候选文件。
2. **最小镜像**：odrefresh 未能生成覆盖完整启动类路径的镜像时，可能只生成覆盖 ART 模块部分的 `boot_minimal.art`。
3. **预置路径**：传入 `deny_art_apex_data_files` 为真时跳过上面两项。检查运行时参数与 odsign 验证结果，不能仅凭文件存在推断已使用。

升级后首次启动慢时，对照 odrefresh 的重建区间和 Zygote 的实际文件映射，区分生成成本与最终使用的镜像。依据为 Android 13 `art/libartbase/base/file_utils.cc`。

**Q9: [learning] [tags:系统启动] Zygote 预加载为什么能加快应用启动？**

预加载把一部分应用启动工作转移到 Zygote 启动阶段，并让 fork 后代通过 COW 共享相应内存。调优时要同时衡量开机成本、共享内存收益和首启延迟。

1. **预加载范围**：主 Zygote 在 fork `system_server` 前加载 Framework 常用类、资源、安全 Provider、app-process HAL 与图形驱动、共享库和字体缓存等。预加载清单随源码分支变化。
2. **扩展清单的代价**：增加预加载项可能减少应用启动期类加载，却会增加 Zygote 启动工作、共享页占用和脏页风险。
3. **删减清单的代价**：移除预加载项可减少启动工作，但使用这些类的应用可能在首次加载时承担额外成本。
4. **评估方法**：在干净开机和多应用场景记录 Zygote 预加载时长、`system_server` ready 时间、Zygote PSS、代表应用 TTID/TTFD，以及低内存设备上的重启与 swap。Boot image profile 调优会同时考虑 boot classpath Profile、system_server Profile 与预加载清单，数据应来自真实 CUJ 并随系统镜像发布。
5. **lazy preload 的边界**：`--enable-lazy-preload` 跳过启动时的 preload，但首次收到 preload 请求时，`ZygoteInit.lazyPreload()` 仍执行同一套完整预加载。因此它改变支付时间，不是增量拆分。AAOS 13 材料中的主 64 位 Zygote 不传该参数，32 位 secondary Zygote 传入。验证时分别记录 primary 的 ZygotePreload、secondary 的 ZygoteInitTiming_lazy，以及首个 32 位进程请求前后的延迟。
6. **应用专属类**：业务应用自己的类通常不属于系统 Zygote 的通用预加载集合，不应通过扩展系统预加载解决单个应用的启动问题。

**Q10: [learning] 如何验证父子进程共享 ART 镜像？**

结合映射类型、共享页与私有脏页判断。单个进程的常驻集大小包含共享页，直接相加会高估物理占用。

1. 区分预初始化对象镜像 .art、可能包含预编译代码的 .oat 和保存验证信息的 .vdex，各区域的映射方式可能不同。
2. 对照父子进程的 smaps，按相同映射比较 PSS 和 Private_Dirty。写时复制可能使共享页转为私有页。
3. 控制设备页大小、应用负载和启动阶段再比较。私有页增长是写入或初始化的线索，需要结合映射来源确认。

## 第4节　图形预热与首帧

**Q11: [learning] 预热 mapper 就能保证首次分配成功吗？**

不能。mapper 负责映射图形缓冲区，allocator 负责分配，两者的初始化和故障点不同。

Android 13 的 `ZygoteInit.preload` 经 `nativePreloadAppProcessHALs` 调用图形映射器的预加载路径。子进程可以继承部分映射和初始化状态，但此时尚无目标应用窗口的具体缓冲区请求。

若首帧仍卡在分配，按目标窗口的尺寸、格式和用途核对申请、驱动返回与后续映射耗时。预加载日志只能证明走过相应入口。

**Q12: [learning] mapper 预加载受哪些条件限制？**

能预加载哪些 mapper 取决于目标分支尝试的接口版本与设备实际提供的实现。预加载顺序和正式构造时的选择顺序可能不同。

Android 13 的 `frameworks/native/libs/ui/GraphicBufferMapper.cpp` 中，`preloadHal` 依次尝试版本 2、3、4 的预加载，构造映射器时则优先尝试版本 4，再向旧版本回退。

若其他分支出现 `requireMapper4` 等条件，同时检查预加载和构造两条路径是否都受约束，再核对设备接口及实际加载日志。只看到旧实现的源码无法证明本机允许回退。

**Q13: [learning] Zygote 能把图形驱动预热到哪一步？**

Android 13 的 Zygote 可以提前触发图形驱动加载，应用仍要为自己的窗口准备渲染环境。

`ZygoteInit.maybePreloadGraphicsDriver` 读取 `ro.zygote.disable_gl_preload`，默认值为 `false`。设为 `true` 会跳过这次驱动预热，映射器的预加载另走 Q11 的路径。

沿 `frameworks/base/libs/hwui/apex/jni_runtime.cpp` 的 `zygote_preload_graphics` 看，SkiaGL 路径调用 `eglGetDisplay` 获取显示连接句柄，另一条路径调用 `vkEnumerateInstanceVersion` 查询 Vulkan 实例版本。两处都没有创建应用的渲染上下文或交换链。

**Q14: [learning] 哪些首帧工作无法由 Zygote 预加载完成？**

依赖目标应用、实际窗口或首屏内容的工作，需要在进程派生后完成。定位时按首帧第一次停滞的位置区分。

- 还未提交绘制 → 检查应用初始化、主线程布局和渲染线程准备。
- 等待图形缓冲区 → 检查窗口尺寸、格式、缓冲区分配和队列等待。
- 已提交但还未显示 → 对齐渲染完成、SurfaceFlinger 合成和目标屏呈现时间。

## 第5节　应用进程创建

**Q15: [learning] [tags:系统启动] Zygote 如何接管 init 的套接字？**

init 建好套接字后让子进程继承文件描述符，再用环境变量传递编号。ZygoteServer 通过 Zygote.createManagedSocketFromInitSocket 取出编号，将描述符包装为 LocalServerSocket。

1. **名称拼接**：ANDROID_SOCKET_ 前缀加 socket 名——主 Zygote 为 zygote，次 Zygote 为 zygote_secondary，USAP 池 socket 同理（usap_pool_primary 等），与 init 侧声明一一对应。
2. **fd 还原**：System.getenv 取字符串形式的 fd 编号，Integer.parseInt 转换后写入 FileDescriptor，再 new LocalServerSocket(fd) 包装成服务端 socket。init 设置套接字入口的权限，接管后的进程负责使用和关闭自己的描述符。
3. **主次与子类差异**：ZygoteServer(isPrimaryZygote) 按参数选主或次 socket 名，并读取 USAP 池策略属性。无参构造供 AppZygoteServer、WebViewZygoteServer 等子类使用，不认领 init socket，也不启用 USAP 池。
4. **为什么由 init 代建**：socket 的权限（如 660 root system）由 rc 声明，SELinux 域转换发生在 exec 时刻。init 在自己的域里建好入口再传 fd，避免各服务在自身域里重复创建同一入口。fd 经 fork 继承，环境变量只传编号。

排查"AMS 连不上 zygote"时按三层查：init 是否按 rc 建了 socket、环境变量与 fd 是否继承完整、ZygoteServer 是否包装成功。路径存在但连接被拒时，还要确认是否有进程正在监听，以及服务是否刚退出。以上按 AAOS 13 Zygote.java 与 ZygoteServer.java 核对，文章（android-14.0.0_r9）机制一致。

沿套接字名、继承的文件描述符与 Java 包装对象追踪。看到 Java 层创建 ServerSocket 对象，不等于重新执行了底层 bind。

**Q16: [learning] [tags:系统启动] Zygote 如何用 poll 管理连接？**

AAOS 13 的 ZygoteServer 用 poll 同时等待监听套接字、现有会话和进程池相关事件。父进程持续接收请求，普通派生路径中的子进程退出循环。

1. **建立会话**：下标 0 是监听描述符，可读时调用 acceptCommandPeer，将新连接和描述符分别加入 peers 与 socketFDs。
2. **处理命令**：会话可读时调用 processCommand 解析命令，需要创建进程时才执行派生。连接关闭后移除对应条目。
3. **父子分流**：父进程回传子进程编号并继续等待。子进程由 handleChildProc 返回目标入口的 Runnable，逐层退栈到 ZygoteInit.main 后执行。

**Q17: [learning] [tags:系统启动] 应用进程如何进入 ActivityThread.main？**

以目标进程不存在且走普通 Zygote 路径为例，system_server 请求创建，Zygote 派生进程，子进程再向框架报到。

1. ProcessList 准备身份、架构、数据目录和入口类。Process.start 经 ZygoteProcess 将参数发送给匹配的 Zygote。
2. Zygote 校验调用方和命令参数，派生子进程并设置应用身份、安全域与资源限制。
3. 父进程负责回传进程编号。子进程进入 ActivityThread.main，准备主线程消息循环并调用 attach 回连框架。两条路径可并行，返回编号无法证明应用已完成绑定。
4. 框架核对进程记录后安排 bindApplication，随后才进入应用初始化和组件生命周期。

## 第6节　进程池与特殊进程

**Q18: [learning] USAP 如何缩短应用进程创建时间？**

未特化应用进程（Unspecialized App Process，USAP）是 Zygote 预先派生、尚未绑定具体应用身份的进程。匹配的启动请求可以直接使用池内进程，把一部分派生成本移到请求之前。

普通路径收到请求后再派生子进程。使用进程池时，系统从已有进程中选择一个，设置应用身份和运行环境，再进入应用入口。后续应用初始化与首帧绘制仍然需要执行。

池内进程会提前占用资源，取用后还要补充。Android 13 可从 ZygoteServer 的进程池维护逻辑和 ZygoteProcess 的请求选择逻辑入手，分别确认是否启用、请求是否适用以及是否真的命中。

**Q19: [learning] [tags:系统启动] 没看到 fork 就是命中 USAP 吗？**

不能。应用复用已有进程、采集开始过晚和使用预派生进程，都会让点击后的记录中缺少新建进程事件。

1. 对比点击前后的进程号、创建时间和父进程，判断是否复用了已绑定该应用的进程。
2. 在 Android 13 中核对 shouldAttemptUsapLaunch 的选择条件与进程池记录。命中时应能关联请求前的派生与请求后的身份设置。
3. 对齐应用绑定和用户操作。若 bindApplication 在点击前已经发生，继续追踪是谁提前启动了应用。

**Q20: [learning] [tags:系统启动] 怎样评估 AAOS 13 的 USAP 收益？**

固定目标架构和启动请求，先确认请求确实命中未特化应用进程池，再比较请求到首帧的耗时和空闲内存占用。把填池、进程特化与类加载分开计时。

1. **默认值来源**：AAOS 13 源码中的 `ZygoteConfig.USAP_POOL_ENABLED_DEFAULT` 为 false。实际开关依次读取 `persist.device_config.runtime_native.usap_pool_enabled`、`dalvik.vm.usap_pool_enabled`，再回退到内置默认值。具体优先级应以目标分支为准。
2. **启用前检查**：进程创建密集的场景才可能从预 fork 获益。还要核对池大小等参数和目标 Zygote 是否支持。该分支 child Zygote 的 `mUsapPoolSupported` 为 false。
3. **PostFork 诊断**：USAP 被取用后仍会执行 PostFork 相关处理、specialize 和后续类加载，因此 trace 可继续观察这些阶段。应先确认 trace 标记的进程创建来源，避免把填池 fork 与请求命中的 specialize 混为一谈。
4. **收益判断**：USAP 预先支付的是空壳 fork 成本。如果 PostFork 之后的 specialize 或类加载占主要耗时，开启 USAP 对该部分帮助有限。这是由它提前 fork、但仍需 specialize 的机制推导出的判断，需用目标设备数据验证。

**Q21: [learning] [tags:系统启动] 什么时候用 App Zygote？**

App Zygote 适合多个隔离服务进程反复加载相同应用资源的场景。它把应用专属初始化集中到独立模板进程，子进程通过写时复制共享未修改的页。

1. **接入**：API 29 起，隔离服务可通过 android:useAppZygote 请求此路径，未声明则不主动请求。应用可用 android:zygotePreloadName 指定实现 ZygotePreload 的预加载类，省略时没有这项自定义预加载。
2. **代价**：若只有一个短生命周期子进程，或共享数据很快被改写，模板常驻成本和私有页增长可能抵消收益。
3. **边界**：WebView 渲染进程有独立孵化路径，不能仅凭进程隔离就归入 App Zygote。

**Q22: [learning] [tags:系统启动] 隔离服务都由 WebView Zygote 创建吗？**

WebView 渲染进程可由专用的 webview_zygote 派生。普通服务声明 `android:isolatedProcess="true"` 选择隔离身份，不能据此推断它会由 WebView 的 Zygote 派生。

1. **webview_zygote**：它按目标 ABI 预载 WebView provider 代码并孵化 renderer 进程。provider 更换时系统会按其更新流程重建相应孵化器。`ps -A | grep zygote` 可检查相关进程，`dumpsys webviewupdate` 可查看 provider 与 zygote 状态。
2. **isolatedProcess**：`android:isolatedProcess="true"` 请求系统把 Service 放入隔离 UID 和相应 SELinux 域，限制其权限与资源访问。省略或设为 false 时，服务不会因该属性获得隔离进程。是否仍因其他组件规则分进程需另行判断。WebView renderer 也受隔离策略约束，但启动用途不同。
3. **进程孵化器选择**：主/次 Zygote 由 `ro.zygote` 与设备 ABI 配置决定。应用可用 `android:useAppZygote="true"` 请求应用专属 Zygote，该属性省略时不请求此路径。不能仅凭 `isolatedProcess="true"` 推断服务来自 webview_zygote。

## 第7节　框架异常传播

**Q23: [learning] system_server 崩溃为何牵连 Zygote？**

Android 13 的主 Zygote 在回收子进程时发现死亡进程与 `gSystemServerPid` 匹配，就结束自身。init 随后按 rc 策略恢复 Zygote，由新实例重新派生 system_server。

所以日志中后出现的 Zygote 被杀可能是恢复动作。沿时间线向前查 system_server 的 Java 致命异常、Watchdog、Native tombstone 或进程被杀记录，再对照 init 的退出和重启日志。

普通应用子进程退出不会因此触发整条恢复链。若内核 boot_id 没变且 PID 1 持续运行，应将此次框架重启与整机重启分别统计。
