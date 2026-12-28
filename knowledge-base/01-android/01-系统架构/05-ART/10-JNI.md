# 第 26 章　JNI

[上一章](09-反射与审计.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../06-Binder/01-Binder架构.md)

> 从原生库和调用约定到 JNI 注册、跨线程引用及资源释放。以 Android Developers《JNI tips》《Android ABIs》为基础。

## 第1节　接口边界与方法注册

**Q1: [done] Android 中 Native 代码、库与服务如何区分？**

在 Android 语境中，Java/Kotlin 属托管代码（managed code，即便经 ART 编译为机器码归属不变），C/C++ 编译的原生实现属 Native，按载体与运行边界分为三类：

1. **应用 Native 库**：随 APK 打包的 `.so`（按目标架构存放），加载进应用进程经 JNI 与 Java/Kotlin 互调。
2. **平台 Native 库**：Bionic、Skia、SQLite 等系统共享库，映射到使用它们的进程空间。
3. **Native 服务**：如 SurfaceFlinger、HAL 服务，作为独立可执行程序与独立进程运行（Linux 内核代码运行在内核态，不属于用户态 Native 库）。

依据：Android Developers《Android NDK: Concepts》《JNI tips》；AOSP《Architecture overview》。

**Q2: [learning] ABI 与 API 有何区别？**

API（Application Programming Interface）约定源码如何调用，ABI（Application Binary Interface）约定已编译代码如何衔接。

1. **API** 规定函数名、参数类型、返回值和行为。调用者需要按声明编写源码。
2. **ABI** 规定目标指令集、调用约定、符号和数据布局。例如 arm64-v8a 的库不能直接加载到 32 位 ARM 进程中。
3. **兼容性**：即使函数声明未变，改变跨库传递的结构体布局也可能使旧调用方读错字段。

依据：Android Developers《Android ABIs》。

**Q3: [learning] JNI 的作用是什么，ART 调用 native 方法时做什么？**

JNI（Java Native Interface）是 Java/Kotlin 托管代码与 C/C++ 原生实现之间的互操作接口。调用 `native` 方法时，ART 负责定位已绑定的 C/C++ 函数指针并完成托管态与原生态的边界转换。

1. **典型调用边界**：Framework 调用 Skia 图形绘制、libbinder 通信等底层库时均经 JNI 进入原生实现。
2. **职责边界**：JNI 仅提供跨语言调用协议，不自动管理原生内存释放、线程附着分离或跨线程对象生命周期，这些必须由原生代码显式维护。

**Q4: [learning] JNI 静态注册与动态注册有何区别？**

静态注册依靠约定的导出符号，动态注册通过 RegisterNatives 显式绑定方法名、签名和函数指针。两者都必须保持托管声明与原生签名一致。

1. **按名称查找**：常见短名按 Java、包、类和方法名编码，重载时可能需要带参数描述符的长名。映射失败通常在首次调用时暴露。
2. **显式注册**：在 JNI_OnLoad 中集中注册并检查结果，可提前暴露名称或签名错误，原生实现函数也无需逐个导出。
3. **混淆边界**：显式注册仍可能依赖字符串形式的类名和方法名，需确保构建后名称与注册表一致。

## 第2节　线程与数据访问

**Q5: [learning] Native 自建线程调用 FindClass 为何找不到应用类？**

原生自建线程附着后通常没有应用 Java 调用栈，FindClass 无法据此选择应用类加载器。退回系统类加载器后，系统类可见，应用类却可能不可见。

1. **准备类信息**：在 JNI_OnLoad 或带正确加载上下文的入口查找类，将 jclass 转为强全局引用，并按需缓存方法和字段标识。查找失败时先处理待决异常。
2. **准备线程**：JavaVM 可跨线程共享，JNIEnv 仅供所属线程使用。原生自建线程按需调用 AttachCurrentThread，并在退出前分离。
3. **管理引用**：长循环及时删除局部引用，停止使用缓存后删除全局引用。强全局类引用也可能延长定义加载器的生命周期。

**Q6: [learning] JNI 字符串或数组访问导致 Native Heap 增长如何排查？**

优先检查每次成功取得的指针是否都配对释放。漏释放可能保留原生副本，也可能使托管数组长期无法移动。

1. **核对路径**：逐一检查 GetStringUTFChars 与 ReleaseStringUTFChars、GetByteArrayElements 与 ReleaseByteArrayElements 的对应关系，覆盖异常和提前返回。
2. **避免误判**：isCopy 为假也要释放。可用 C++ 作用域对象在析构时归还指针。
3. **验证归因**：重复触发相同操作并观察原生分配栈与存活量。CheckJNI 可辅助发现接口误用，仅凭内存总量上升不能证明泄漏。

**Q7: [learning] GetStringCritical 返回的指针为何不能跨区保存？**

GetStringCritical 可能返回直接指向托管存储的指针，也可能返回副本。指针只在本次借用期间有效。

1. **借用期间**：只做短时计算，避免阻塞或调用其他 JNI 接口，防止长时间妨碍垃圾回收。
2. **归还之后**：每次成功获取都要配对 ReleaseStringCritical。若异步任务还需要内容，应在归还前复制到自己管理的内存中。

**Q8: [learning] JNI 释放数组时如何选择写回模式？**

`Release<Type>ArrayElements` 通过模式参数控制是否将副本修改写回 Java 数组以及是否释放访问资源：

1. `0`：提交修改并释放资源，适用于常规读写完成后的结束释放。
2. `JNI_ABORT`：不回写副本修改并直接释放资源，适用于只读访问（注意：若 VM 返回的是直接数组指针，原地修改已生效，不能靠它回滚数据）。
3. `JNI_COMMIT`：将副本修改写回 Java 数组但不释放资源，后续仍须再调用一次 `0` 或 `JNI_ABORT` 结束访问。

## 第3节　调用优化与崩溃定位

**Q9: [learning] FastNative 和 CriticalNative 省了什么？**

两者通过减少常规 JNI 线程状态切换降低高频短调用开销。执行期间可能延迟垃圾回收需要的线程挂起，不能长时间等待锁或执行阻塞操作。

1. **@FastNative** 保留 JNIEnv 和对象参数，原生函数沿用常规 JNI 签名。
2. **@CriticalNative** 仅适用于无对象参数和对象返回值的静态方法，原生签名省去 JNIEnv 和 jclass。签名写错可能导致崩溃。
3. **兼容性**：Android 8–11 需显式注册，Android 14 起纳入公开兼容性测试范围。更早的 Android 7 及以下会忽略注解，不能直接使用省略参数的签名。

用相同输入分别测空调用与真实任务。若主要时间消耗在锁、文件读取或驱动等待，缩短跨语言入口并不能解决长尾阻塞。

依据：Android Developers《JNI tips》中的 Faster native calls。

**Q10: [learning] 只有回溯中的 so 名和 pc 偏移，能定位 JNI 崩溃源码行吗？**

还需要匹配该架构和构建的调试信息。JNI 调用附近的崩溃也可能发生在下游库，不能只凭方法名归因。

1. **匹配构建**：用回溯的 Build ID 核对同次构建保留的未剥离库或独立调试符号。只有同名文件无法保证地址一致。
2. **确认地址**：Android 原生回溯中已换算的库内相对 pc 可以用于符号化。若只有进程绝对地址，还需要对应映射和加载偏移。
3. **还原调用点**：用 llvm-symbolizer 解析单个相对地址，或用 ndk-stack 处理整段回溯。缺少行号信息时，可能只能恢复函数名。
