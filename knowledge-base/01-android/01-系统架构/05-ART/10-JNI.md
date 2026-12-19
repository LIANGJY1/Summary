# JNI 与原生交互

> 学习资料（文章模式沉淀）。主线：JNI 边界与注册、Native 崩溃符号化、JNI 引用与数组释放、FastNative/CriticalNative、跨线程规则、Native 与 ABI 概念。Q 序列即结构，供 Atlas 同源直读。

**Q1: [learning] JNI 的作用是什么，ART 调用 native 方法时做什么？**

JNI（Java Native Interface）是 Java/Kotlin 托管代码与 C/C++ 原生实现之间的互操作接口；调用 `native` 方法时，ART 负责定位已绑定的 C/C++ 函数指针并完成托管态与原生态的边界转换。

1. **典型调用边界**：Framework 调用 Skia 图形绘制、libbinder 通信等底层库时均经 JNI 进入原生实现。
2. **职责边界**：JNI 仅提供跨语言调用协议，不自动管理原生内存释放、线程附着分离或跨线程对象生命周期，这些必须由原生代码显式维护。

**Q2: [learning] JNI 静态注册与动态注册有何区别？**

静态注册依赖导出函数名与 Java 签名的命名约定，动态注册则在库加载时通过 `RegisterNatives` 显式建立映射表；性能敏感或需隐藏内部符号的项目优先选动态注册。

1. **静态注册**：函数按 `Java_包名_类名_方法名` 导出，首次调用由 ART 按约定符号查找；Java 类名或签名变动时 C++ 函数名必须同步修改，易受混淆影响。
2. **动态注册**：在 `JNI_OnLoad` 中调用 `RegisterNatives` 集中绑定方法名、签名与函数指针；实现函数可保持内部符号不对外导出，避免首次按名称检索符号表。

**Q3: [learning] 仅见 pc 偏移与 so 名时如何符号化 Native 崩溃？**

定位源码行必须使用与崩溃版本构建 ID 完全匹配的**未 strip 动态库**，并输入崩溃回溯中的**库内相对偏移**（而非进程绝对 PC 地址）。

1. **获取匹配符号库**：从同次构建产物中保留未 strip 的 `.so`（ndk-build 在 `obj/local/<abi>/`，CMake/AGP 在 `build/intermediates/cxx/<build-type>/<hash>/obj/<abi>`）。
2. **批量与单点符号化**：整份日志用 `adb logcat | ndk-stack -sym <目录>` 或 `ndk-stack -sym <目录> -dump <tombstone>`；单条偏移用 `llvm-symbolizer --obj=<未 strip 库> 0x<相对偏移>`。
3. **线上无 tombstone 取证**：Android 12（API 31）起可通过 `ApplicationExitInfo.getTraceInputStream()` 读取本应用 native crash 的 tombstone protobuf（受循环缓冲区覆盖与空值限制）；旧版本或备选采集可接入 Crashpad/Breakpad 上报 minidump 离线符号化。

**Q4: [learning] JNI 字符串或数组访问导致 Native Heap 增长如何排查？**

`GetStringUTFChars`、`GetByteArrayElements` 等接口可能返回堆副本或 VM 锁定指针，无论 `isCopy` 取何值，每次 Get 都必须在所有返回路径上配对调用 Release，否则会导致 Native Heap 线性泄漏。

1. **确认增长归属**：用 `dumpsys meminfo` 确认 Native Heap/PSS 随操作次数线性增长而 Java Heap 无同趋势。
2. **排查漏释放路径**：用 C++ RAII 包装 Get/Release，确保异常、早退分支均自动释放，切忌根据 `isCopy` 跳过 Release。
3. **工具定位**：调试环境开启 CheckJNI（`android:debuggable` 或 `debug.checkjni=1`）捕获契约违规，配合 `heapprofd` 关联具体 Native 分配调用栈。

**Q5: [learning] @FastNative 与 @CriticalNative 减少什么开销及有何限制？**

两者均针对短小高频 JNI 调用，通过跳过常规线程挂起检查来压缩跨界开销；代价是执行期间会延迟 GC 挂起，因此严禁耗时或阻塞。

1. `@FastNative`：保留标准 `JNIEnv*` 与 Java 对象参数能力，仅延迟调用期挂起检查；禁止在内部执行阻塞 I/O、长时间等待或回调 Java。
2. `@CriticalNative`：仅限静态方法，参数与返回值不得含任何 Java 对象，ABI 直接省略 `JNIEnv*` 与 `jclass` 参数，原生签名必须严格对齐。
3. **版本兼容边界**：Android 8 起平台内部实现，Android 8–11 必须用 `RegisterNatives` 显式注册，Android 14（API 34）起成为 CTS 公开 API；Android 7 及以下会忽略注解，对 `@CriticalNative` 可能因 ABI 不匹配直接崩溃。

**Q6: [learning] Native 自建线程调用 FindClass 为何找不到应用类？**

Native 自建线程经 `AttachCurrentThread` 附着到 ART 后，缺乏原始 Java 调用栈的应用类加载器上下文，`FindClass` 会退回系统类加载器，因此能找到系统类却找不到应用类。

1. **预缓存类与 ID**：在 `JNI_OnLoad` 或有正确上下文的 Java 入口中提前 `FindClass` 并转为全局引用（`NewGlobalRef`），一并缓存 `jmethodID`/`jfieldID` 供后台线程复用。
2. **指针与线程规则**：`JavaVM*` 进程共享，`JNIEnv*` 线程私有严禁跨线程传递；自建线程回调前须 `AttachCurrentThread`，退出前须 `DetachCurrentThread`。
3. **引用释放规则**：自建线程的局部引用在 `Detach` 前不会自动清空，长循环必须显式 `DeleteLocalRef`；全局引用用完必须 `DeleteGlobalRef`。

**Q7: [learning] GetStringCritical 返回的指针为何不能跨区保存？**

`GetStringCritical` 可能直接暴露 VM 内部字符数组并临时抑制 GC 移动，只能作为短时借用指针使用，严禁保存到配对 `ReleaseStringCritical` 之后。

1. **临界区约束**：Get 与 Release 之间必须极短，禁止阻塞、等待锁或调用其他 JNI 函数，否则会拖延 GC 与线程挂起。
2. **配对铁律**：无论 `isCopy` 为何值，每次成功 Get 均须严格配对 `ReleaseStringCritical`，不可缓存到全局变量或异步任务。

**Q8: [learning] Release<Type>ArrayElements 的三种模式如何选择？**

`Release<Type>ArrayElements` 通过模式参数控制是否将副本修改写回 Java 数组以及是否释放访问资源：

1. `0`：提交修改并释放资源，适用于常规读写完成后的结束释放。
2. `JNI_ABORT`：不回写副本修改并直接释放资源，适用于只读访问（注意：若 VM 返回的是直接数组指针，原地修改已生效，不能靠它回滚数据）。
3. `JNI_COMMIT`：将副本修改写回 Java 数组但不释放资源，后续仍须再调用一次 `0` 或 `JNI_ABORT` 结束访问。

**Q9: [done] Android 中 Native 代码、库与服务如何区分？**

在 Android 语境中，Java/Kotlin 属托管代码（managed code，即便经 ART 编译为机器码归属不变），C/C++ 编译的原生实现属 Native，按载体与运行边界分为三类：

1. **应用 Native 库**：随 APK 打包的 `.so`（按 ABI 存放），加载进应用进程经 JNI 与 Java/Kotlin 互调。
2. **平台 Native 库**：Bionic、Skia、SQLite 等系统共享库，映射到使用它们的进程空间。
3. **Native 服务**：如 SurfaceFlinger、HAL 服务，作为独立可执行程序与独立进程运行（Linux 内核代码运行在内核态，不属于用户态 Native 库）。

依据：Android Developers《Android NDK: Concepts》《JNI tips》；AOSP《Architecture overview》。

**Q10: [learning] ABI 与 API 有何区别？**

API（Application Programming Interface，应用程序接口）约束源码级“调用什么、如何传参”；ABI（Application Binary Interface，应用二进制接口）约束编译后的二进制“如何在底层衔接”。

1. **API 维度**：面向开发者约定函数/方法签名、返回值或 HTTP 协议（如 `UserRepository.findById(id)`），屏蔽内部实现。
2. **ABI 维度**：面向机器码与链接器约定 CPU 指令集、调用约定、符号规则与数据结构内存布局（如 `lib/arm64-v8a/libfoo.so`）。
3. **独立性**：API 兼容不等于 ABI 兼容——若 Native 库函数名未变但更改了调用约定或结构体对齐布局，已编译的调用方依然会加载失败或崩溃。

依据：Android Developers《Android NDK: Concepts》《Android ABIs》。
