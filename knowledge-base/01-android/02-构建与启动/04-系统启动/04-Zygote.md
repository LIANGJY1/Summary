# Zygote 与进程启动

> Zygote 创建、预加载、进程派生、USAP 与特殊进程。 各题的平台版本与证据范围以题内说明为准。boot image 产物格式与编译管线见 [DEX与产物](../../01-系统架构/05-ART/02-DEX.md)。

**Q1: [learning] Android 进程与线程有什么区别，同一应用为什么会使用多个进程？**

进程拥有独立的虚拟地址空间和进程级资源；线程是进程内的执行流，共享进程地址空间和大部分进程资源，但有各自的栈、寄存器状态和调度状态。应用组件默认运行在应用主进程，也可通过 `android:process` 等配置运行在其他进程。

1. **隔离：**进程边界可隔离崩溃、权限和部分资源回收影响，但不意味着进程一定独立于应用生命周期或拥有更高优先级。
2. **状态：**静态字段、单例和普通对象缓存只存在于各自进程，不能跨进程共享；通信需要 IPC 或其他跨进程数据机制。
3. **成本：**每个进程都要维护地址空间、运行时和线程等状态，通常增加内存与启动成本。多进程本身不会把主线程工作自动变成后台任务。
4. **命名：**以冒号开头的 `android:process` 值表示应用私有进程名，系统会把它与应用包名组合。进程名不能用于推断线程数、调度优先级或隔离强度。

只有在隔离边界、组件部署或系统约束确有需要时才采用多进程，并为跨进程状态、生命周期和错误恢复设计明确协议。

**Q2: [learning] [tags:系统启动] Zygote 在 Android 进程模型里扮演什么角色？**

Zygote 是已初始化 Android 运行时 ART（Android Runtime）的模板进程。通过派生子进程，系统可以复用运行时和预加载内容。

1. **主 Zygote**。启动期间直接派生 system_server，随后处理普通应用进程创建请求。
2. **应用子进程**。继承初始化状态，再设置用户身份、安全域等进程专属信息并进入应用入口。
3. **成本**。写时复制允许共享未修改的内存页，子进程写入和业务初始化仍会产生私有内存。

**Q3: [learning] [tags:系统启动] Zygote 是如何被拉起的？**

Zygote 由 init 按服务配置启动，随后在自身启动流程中预加载运行环境、创建 `system_server` 并开始接收应用进程请求。Android 17 的主线如下：

1. `init.zygote64.rc` 声明 Zygote 服务，`zygote-start` 触发器执行 `start zygote`。
2. init fork/exec `/system/bin/app_process64`，并传入 `--zygote`、`--start-system-server` 等参数。具体参数以设备选用的 zygote rc 文件为准。
3. app_process 初始化 ART 并进入 `ZygoteInit.main()`。未启用延迟预加载时，先加载常用类、资源与共享库。
4. Zygote 创建 `ZygoteServer`，使用 init 传入的 Zygote socket 与可选的 USAP 池 socket。
5. 主 Zygote 根据 `--start-system-server` 调用 `forkSystemServer()` 创建 `system_server`。
6. 父 Zygote 进入 `runSelectLoop()`，等待后续应用进程创建请求。

`system_server` 是主 Zygote 启动流程直接 fork 的子进程，不是 init 通过应用请求 socket 创建的服务。init 监督 Zygote 服务。system_server 的崩溃恢复由 Zygote 与 init 的上层恢复链处理。

**Q4: [learning] [tags:系统启动] app_process 的 Native 入口怎样把 Zygote 带进 Java 层？**

zygote 服务的可执行文件是 app_process64，它的 main 在 app_main.cpp 中创建 AppRuntime（AndroidRuntime 的子类），识别 --zygote 参数后调用 runtime.start("com.android.internal.os.ZygoteInit", ...)。AndroidRuntime::start 完成启动虚拟机、注册 JNI、经 JNI 反射调用 ZygoteInit.main 三步，进程由此从 Native 层进入 Java 层。

1. **入口与模式判别**：app_main.cpp 的 main 先构造 AppRuntime，再解析参数：--zygote 置 zygote 模式并设进程 nice 名（zygote64 或 zygote）。带 --zygote 走 runtime.start(ZygoteInit)。否则把首个非选项参数当入口类走 RuntimeInit 路径——同一个二进制服务 zygote 与普通 app_process 两种用途。
2. **启动虚拟机**：JniInvocation.Init 选定 JNI 实现，startVm 调 JNI_CreateJavaVM 启动 ART，VM 参数来自系统属性与命令行透传。onVmCreated 做子类创建后处理。
3. **注册 JNI**：startReg 按 gRegJNI 函数表批量注册 framework 的 JNI 方法，此后 Java 侧 native 方法才能找到 native 实现。
4. **反射进入 Java main**：类名转斜杠形式后 FindClass，GetStaticMethodID 找 main([Ljava/lang/String;)V，CallStaticVoidMethod 以组装好的 String[] 参数调用 ZygoteInit.main。该线程从此成为 VM 主线程，main 不返回则进程不退出。

ZygoteInit.main 的 preload、forkSystemServer 和 runSelectLoop 都在这条入口链上。Android 也可通过其他 app_process 路径启动运行时，不能断言所有 Java 进程都由 Zygote 派生。以上按 AAOS 13 app_main.cpp 与 AndroidRuntime.cpp 核对。

**Q5: [learning] [tags:系统启动] 主 Zygote 和次 Zygote 怎么分工？**

双架构设备依据应用二进制接口 ABI（Application Binary Interface）选择 Zygote 实例。实例数量和主次顺序取决于产品配置。

1. **主实例**。由启动脚本传入 --start-system-server，负责创建 system_server，并处理自身支持架构的应用请求。
2. **次实例**。服务另一种架构，不再创建 system_server。是否延迟预加载取决于启动参数。
3. **验证**。对照 ro.zygote、实际启动脚本和目标进程架构。双实例配置下，system_server 的启动路径还可能等待次实例就绪。

**Q6: [learning] 怎样判断 Zygote 的 ART 启动镜像是否被子进程共享？**

结合映射类型、共享页与私有脏页判断。单个进程的常驻集大小包含共享页，直接相加会高估物理占用。

1. 区分预初始化对象镜像 .art、可能包含预编译代码的 .oat 和保存验证信息的 .vdex，各区域的映射方式可能不同。
2. 对照父子进程的 smaps，按相同映射比较 PSS 和 Private_Dirty。写时复制可能使共享页转为私有页。
3. 控制设备页大小、应用负载和启动阶段再比较。私有页增长是写入或初始化的线索，需要结合映射来源确认。

**Q7: [learning] 设备如何选择 boot image 的位置？**

优先用 APEX 数据目录中经 odsign 验证的镜像：`odsign.verification.success=true` 且 `/data/misc/apexdata/com.android.art/dalvik-cache` 下镜像完整时使用。否则回退 `boot_minimal.art` 或 `/system/framework/<isa>/boot.art`，且 odsign 未验证时以 `deny_art_apex_data_files` 拒用 APEX 数据文件。

机制：ART 模块更新或 BCP 构成变化会让现镜像失效，odrefresh 校验当前镜像的组件校验和与依赖（含 dirty-image-objects），不满足就重建。boot image 编译过滤器用 speed-profile（Android 12 起官方配置）。结果：ART 模块更新后的首次开机可能明显变慢，要区分“镜像回退到最小镜像”与“odrefresh 重建进行中”两种慢。

**Q8: [learning] [tags:系统启动] Zygote preload 用开机成本换取什么？**

预加载把一部分应用启动工作转移到 Zygote 启动阶段，并让 fork 后代通过 COW 共享相应内存。调优时要同时衡量开机成本、共享内存收益和首启延迟。

1. **预加载范围**：主 Zygote 在 fork `system_server` 前加载 Framework 常用类、资源、安全 Provider、app-process HAL 与图形驱动、共享库和字体缓存等。预加载清单随源码分支变化。
2. **扩展清单的代价**：增加预加载项可能减少应用启动期类加载，却会增加 Zygote 启动工作、共享页占用和脏页风险。
3. **删减清单的代价**：移除预加载项可减少启动工作，但使用这些类的应用可能在首次加载时承担额外成本。
4. **评估方法**：在干净开机和多应用场景记录 Zygote 预加载时长、`system_server` ready 时间、Zygote PSS、代表应用 TTID/TTFD，以及低内存设备上的重启与 swap。Boot image profile 调优会同时考虑 boot classpath Profile、system_server Profile 与预加载清单，数据应来自真实 CUJ 并随系统镜像发布。
5. **lazy preload 的边界**：`--enable-lazy-preload` 跳过启动时的 preload，但首次收到 preload 请求时，`ZygoteInit.lazyPreload()` 仍执行同一套完整预加载。因此它改变支付时间，不是增量拆分。AAOS 13 材料中的主 64 位 Zygote 不传该参数，32 位 secondary Zygote 传入。验证时分别记录 primary 的 ZygotePreload、secondary 的 ZygoteInitTiming_lazy，以及首个 32 位进程请求前后的延迟。
6. **应用专属类**：业务应用自己的类通常不属于系统 Zygote 的通用预加载集合，不应通过扩展系统预加载解决单个应用的启动问题。

**Q9: [learning] Zygote 的 preloadAppProcessHALs 会预加载缓冲区分配器吗？**

不是。Android 17 的 `ZygoteInit.preload()` 中有两类相关预热：

1. `nativePreloadAppProcessHALs()` 调用 `GraphicBufferMapper::preloadHal()`，预热 gralloc mapper HAL。
2. `maybePreloadGraphicsDriver()` 预热 EGL 或 Vulkan 驱动。

mapper 负责 buffer 元数据查询、导入和映射，allocator 才负责创建/分配 buffer，因此 mapper 预热不等于 allocator 预热。

这种预热发生在 fork 前，使子进程可继承已加载的映射代码和部分初始化状态。它不创建应用所需的具体图形 buffer，也不执行 allocator 的分配请求。因此，首个 buffer 分配慢仍要分别检查 allocator、buffer usage 和驱动路径，不能只凭 mapper 已预热就认定分配器也已就绪。

**Q10: [learning] Android 17 的 mapper 预加载为什么跳过 Gralloc 2/3？**

Android 17 的 `GraphicBufferMapper::preloadHal()` 按 `requireMapper4()` 裁剪：当设备 API level ≥ 36 且 `require_gralloc4_or_newer` 平台 flag 生效时，跳过 Gralloc 2/3，只预热 Gralloc 4/5。随后 mapper 选择也不再回退到 Gralloc 2/3。若 4/5 都不可用，构造 mapper 时会以 `LOG_ALWAYS_FATAL` 终止进程。

API level 和 flag 共同限定兼容性门槛，避免新设备继续依赖旧 mapper 接口。若必需 mapper 缺失，故障发生在请求构造 mapper 的进程中。是否表现为开机故障取决于哪个系统进程最先触发它，不能笼统说一定发生在开机阶段或与 app 无关。

**Q11: [learning] maybePreloadGraphicsDriver 把图形驱动预热到什么程度？**

Android 17 的 `zygote_preload_graphics()` 按 HWUI 后端做轻量调用：

1. SkiaGL 路径调用 `eglGetDisplay(EGL_DEFAULT_DISPLAY)`。
2. Vulkan 路径调用 `vkEnumerateInstanceVersion()`。

这两步都不创建 EGLContext、VkInstance 或 VkDevice。

`ro.zygote.disable_gl_preload` 为 `true` 时跳过这步图形驱动预热。省略时默认 `false`，即执行预热。该属性只控制图形驱动预热，不关闭 `nativePreloadAppProcessHALs()` 的 mapper HAL 预热。Zygote 预热因此只让一部分驱动加载成本可由 fork 子进程共享，应用上下文、设备对象、shader 和窗口 swapchain 等初始化仍属于应用/窗口阶段。

**Q12: [learning] 哪些首帧工作无法由 Zygote 预加载完成？**

依赖应用进程、窗口或本次画面内容的工作，仍须在派生子进程后完成。

1. **应用进程**。Android 17 的 HardwareRenderer.preload 可提前启动 RenderThread、预热渲染上下文和初始化位图上传组件。
2. **窗口创建**。窗口尺寸和显示目标确定后，才能准备具体的缓冲区、队列和交换链。
3. **实际绘制**。首次使用的着色器、图层提交和 SurfaceFlinger 合成仍可能占用首帧时间，需要分别查看应用和系统侧记录。

**Q13: [learning] [tags:系统启动] Zygote 为什么要限制 fork 前的线程和文件描述符？**

fork 后子进程只保留发起调用的线程，但会继承地址空间里的锁状态和打开的文件描述符。未经处理的共享状态可能使子进程死锁或持有不应保留的资源。

1. **线程**。预加载阶段限制线程创建，在 fork 前协调运行时线程暂停，完成后分别恢复父子进程所需的运行时状态。
2. **Binder**。子进程初始化时再启动 Binder 线程池，避免在模板进程中提前建立线程和锁依赖。
3. **描述符**。子进程按用途关闭或调整继承的描述符，例如普通应用不需要保留 Zygote 的服务端监听入口。

**Q14: [learning] [tags:系统启动] fork 派生模型的内核成本省在哪？**

fork 后可写私有映射通过 COW（写时复制）共享尚未修改的物理页，写入时再按内核实现处理缺页和复制。fork 还需复制进程和内存管理结构，映射类型、页状态和后续写入都会影响实际成本。

16 KB 页改变了普通基页的粒度：一次触及少量字节也可能使更大的页面变为私有页。缺页次数和内存开销还受访问分布、页复用和映射类型影响，不能只凭页大小推断。应在目标设备比较共享页、PSS 和 Private_Dirty，并注明页大小与工作负载。

**Q15: [learning] [tags:系统启动] ZygoteServer 怎样把 init 代建的 socket 变成 Java 层的服务端 Socket？**

init 在 fork 前按 rc 的 socket 声明创建 Unix 域 socket，并经环境变量 ANDROID_SOCKET_<名字> 传递 fd 编号。ZygoteServer 构造函数不自己建 socket，而是经 Zygote.createManagedSocketFromInitSocket 读该环境变量、还原 fd 并包装成 LocalServerSocket，Java 层由此获得接收 AMS 进程创建请求的服务端入口。

1. **名称拼接**：ANDROID_SOCKET_ 前缀加 socket 名——主 Zygote 为 zygote，次 Zygote 为 zygote_secondary，USAP 池 socket 同理（usap_pool_primary 等），与 init 侧声明一一对应。
2. **fd 还原**：System.getenv 取字符串形式的 fd 编号，Integer.parseInt 转换后写入 FileDescriptor，再 new LocalServerSocket(fd) 包装成服务端 socket。socket 实体由 init 创建，Java 侧只是"认领"，权限与生命周期因此归 init 控制。
3. **主次与子类差异**：ZygoteServer(isPrimaryZygote) 按参数选主或次 socket 名，并读取 USAP 池策略属性。无参构造供 AppZygoteServer、WebViewZygoteServer 等子类使用，不认领 init socket，也不启用 USAP 池。
4. **为什么由 init 代建**：socket 的权限（如 660 root system）由 rc 声明，SELinux 域转换发生在 exec 时刻。init 在自己的域里建好入口再传 fd，避免各服务在自身域里重复创建同一入口。fd 经 fork 继承，环境变量只传编号。

排查"AMS 连不上 zygote"时按三层查：init 是否按 rc 建了 socket、环境变量与 fd 是否继承完整、ZygoteServer 是否包装成功。socket 存在但连接被拒，多是服务尚未进入监听循环。以上按 AAOS 13 Zygote.java 与 ZygoteServer.java 核对，文章（android-14.0.0_r9）机制一致。

**Q16: [learning] [tags:系统启动] runSelectLoop 怎样用 poll 管理连接？**

AAOS 13 的 ZygoteServer 用 poll 同时等待监听套接字、现有会话和进程池相关事件。父进程持续接收请求，普通派生路径中的子进程退出循环。

1. **建立会话**。下标 0 是监听描述符，可读时调用 acceptCommandPeer，将新连接和描述符分别加入 peers 与 socketFDs。
2. **处理命令**。会话可读时调用 processCommand 解析命令，需要创建进程时才执行派生。连接关闭后移除对应条目。
3. **父子分流**。父进程回传子进程编号并继续等待。子进程由 handleChildProc 返回目标入口的 Runnable，逐层退栈到 ZygoteInit.main 后执行。

**Q17: [learning] [tags:系统启动] 普通应用进程如何从启动请求进入 ActivityThread.main？**

以目标进程不存在且走普通 Zygote 路径为例，system_server 请求创建，Zygote 派生进程，子进程再向框架报到。

1. ProcessList 准备身份、架构、数据目录和入口类。Process.start 经 ZygoteProcess 将参数发送给匹配的 Zygote。
2. Zygote 校验调用方和命令参数，派生子进程并设置应用身份、安全域与资源限制。
3. 父进程负责回传进程编号。子进程进入 ActivityThread.main，准备主线程消息循环并调用 attach 回连框架。两条路径可并行，返回编号无法证明应用已完成绑定。
4. 框架核对进程记录后安排 bindApplication，随后才进入应用初始化和组件生命周期。

**Q18: [learning] [tags:系统启动] 没有看到 fork，怎样区分 USAP 池命中与厂商预启动？**

USAP（Unspecialized App Process）池提前创建未绑定目标应用身份的进程。缺少点击后的 fork 记录，也可能是已有进程复用或采集过晚。

1. **核对进程**。比较点击前后的进程编号、创建时间和父进程，先排除已经存在的缓存进程。
2. **核对 USAP**。在 AAOS 13 中检查 shouldAttemptUsapLaunch 的条件及填池记录。命中时可观察到早于请求的派生和请求到达后的身份设置。
3. **核对应用绑定**。将 specialize、bindApplication 与用户操作对齐。若应用绑定已在点击前完成，再追查触发来源，区分预测启动和其他组件提前拉起。

**Q19: [learning] [tags:系统启动] AAOS 13 如何确认 USAP 开关并评估启用收益？**

AAOS 13 的代码默认值为关闭，设备配置可以覆盖。启用前要核实属性优先级、池配置、请求覆盖范围和目标 Zygote 类型。开启后仍可用 PostFork trace 分析 specialize 与类加载耗时。

1. **默认值来源**：AAOS 13 源码中的 `ZygoteConfig.USAP_POOL_ENABLED_DEFAULT` 为 false。实际开关依次读取 `persist.device_config.runtime_native.usap_pool_enabled`、`dalvik.vm.usap_pool_enabled`，再回退到内置默认值。具体优先级应以目标分支为准。
2. **启用前检查**：进程创建密集的场景才可能从预 fork 获益。还要核对池大小等参数和目标 Zygote 是否支持。该分支 child Zygote 的 `mUsapPoolSupported` 为 false。
3. **PostFork 诊断**：USAP 被取用后仍会执行 PostFork 相关处理、specialize 和后续类加载，因此 trace 可继续观察这些阶段。应先确认 trace 标记的进程创建来源，避免把填池 fork 与请求命中的 specialize 混为一谈。
4. **收益判断**：USAP 预先支付的是空壳 fork 成本。如果 PostFork 之后的 specialize 或类加载占主要耗时，开启 USAP 对该部分帮助有限。这是由它提前 fork、但仍需 specialize 的机制推导出的判断，需用目标设备数据验证。

**Q20: [learning] [tags:系统启动] App Zygote（ZygotePreload）适合什么场景？**

App Zygote 适合多个隔离服务进程反复加载相同应用资源的场景。它把应用专属初始化集中到独立模板进程，子进程通过写时复制共享未修改的页。

1. **接入**。API 29 起，隔离服务可通过 android:useAppZygote 请求此路径，未声明则不主动请求。应用可用 android:zygotePreloadName 指定实现 ZygotePreload 的预加载类，省略时没有这项自定义预加载。
2. **代价**。若只有一个短生命周期子进程，或共享数据很快被改写，模板常驻成本和私有页增长可能抵消收益。
3. **边界**。WebView 渲染进程有独立孵化路径，不能仅凭进程隔离就归入 App Zygote。

**Q21: [learning] [tags:系统启动] WebView 渲染进程与普通隔离服务如何选择 Zygote？**

webview_zygote 是供 WebView 渲染进程使用的专用 Zygote。应用声明 `android:isolatedProcess="true"` 的服务则使用隔离 UID 和对应 SELinux 域。二者都涉及隔离进程，但普通 isolated service 不因此变成 WebView renderer，也不必由 webview_zygote 孵化。

1. **webview_zygote**：它按目标 ABI 预载 WebView provider 代码并孵化 renderer 进程。provider 更换时系统会按其更新流程重建相应孵化器。`ps -A | grep zygote` 可检查相关进程，`dumpsys webviewupdate` 可查看 provider 与 zygote 状态。
2. **isolatedProcess**：`android:isolatedProcess="true"` 请求系统把 Service 放入隔离 UID 和相应 SELinux 域，限制其权限与资源访问。省略或设为 false 时，服务不会因该属性获得隔离进程。是否仍因其他组件规则分进程需另行判断。WebView renderer 也受隔离策略约束，但启动用途不同。
3. **进程孵化器选择**：主/次 Zygote 由 `ro.zygote` 与设备 ABI 配置决定。应用可用 `android:useAppZygote="true"` 请求应用专属 Zygote，该属性省略时不请求此路径。不能仅凭 `isolatedProcess="true"` 推断服务来自 webview_zygote。
