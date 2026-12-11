# 06. 反射为什么慢？JVM Inflation 与 ART C++ 调用链路对比

> 本篇彻底拆解“反射为什么比直接调用慢”的底层真相，并重点指出大多数网文忽略的**平台核心差异**：OpenJDK (Corretto 17) 拥有基于字节码生成的 **Inflation 优化**，而 Android ART **没有**该机制，每次 `Method.invoke()` 都必须走 JNI 跨边界进入 C++ 执行。

---

## 6.1 是什么：直接调用 vs 反射调用的路径鸿沟

- **直接方法调用（`user.getName()`）**：在 JVM/ART 中只需一条 `invokevirtual` 指令，由 JIT/AOT 编译器通过固定虚方法表偏移直接跳转，高频热点甚至会被**直接内联（Inlining）**成零函数调用开销。
- **反射调用（`method.invoke(user)`）**：不仅要经过方法签名/参数合法性校验、可变参数数组 `Object[]` 拆装、基本类型自动拆装箱，还要跨越虚拟机边界执行动态派发。

---

## 6.2 OpenJDK (Corretto 17) 的核心加速机制：Inflation 机制

在 HotSpot / Corretto 17 中，如果一个 `Method` 只被反射调用一两次，生成字节码得不偿失；但如果在一个循环里被高频调用成千上万次，一直走 C++ JNI 反射就会极其缓慢。为此 JDK 设计了 **Inflation（膨胀/动态字节码生成）机制**：

```mermaid
flowchart LR
    Call["Method.invoke(obj, args)"] --> Del["DelegatingMethodAccessorImpl"]
    Del --> Check{"numInvocations <= 15 ?<br/>(inflationThreshold = 15)"}
    Check -- "前 15 次" --> JNI["NativeMethodAccessorImpl.invoke0()<br/>走 C++ JNI 慢路径"]
    Check -- "第 16 次起" --> Gen["MethodAccessorGenerator.generateMethod()<br/>动态生成字节码 GeneratedMethodAccessor1"]
    Gen --> Swap["parent.setDelegate(acc)<br/>替换底层代理实现"]
    Swap --> Fast["后续调用纯 Java 直接 invokevirtual<br/>可被 JIT 深度内联"]
```

### Corretto 17 源码实证

```java
// corretto-17/src/java.base/share/classes/jdk/internal/reflect/NativeMethodAccessorImpl.java:50-78
public Object invoke(Object obj, Object[] args)
    throws IllegalArgumentException, InvocationTargetException
{
    if (++numInvocations > ReflectionFactory.inflationThreshold()
            && !method.getDeclaringClass().isHidden()
            && generated == 0
            && U.compareAndSetInt(this, GENERATED_OFFSET, 0, 1)) {
        try {
            MethodAccessorImpl acc = (MethodAccessorImpl)
                new MethodAccessorGenerator().
                    generateMethod(method.getDeclaringClass(),
                                   method.getName(),
                                   method.getParameterTypes(),
                                   method.getReturnType(),
                                   method.getExceptionTypes(),
                                   method.getModifiers());
            parent.setDelegate(acc);
        } catch (Throwable t) {
            generated = 0;
            throw t;
        }
    }

    return invoke0(method, obj, args);
}
```

其中阈值 `inflationThreshold` 在 `ReflectionFactory.java`:87 定义为 **`15`**（可通过 `-Dsun.reflect.inflationThreshold` 调整）。第 16 次调用时，`MethodAccessorGenerator` 会在内存中动态拼装出一个继承自 `MethodAccessorImpl` 的 Java 类，里面直接硬编码调用目标方法（如 `((User) obj).getName()`），从而彻底摆脱 JNI 开销并享受 JIT 内联。

---

## 6.3 Android ART 的真实路径：没有 Inflation，全程 C++ `reflection.cc`

与桌面端 OpenJDK 不同，Android 设备内存受限且早期/现代安全策略严禁随便在运行期动态加载未签名的临时字节码，因此 **Android ART 并没有采用 JVM 的 Inflation 字节码生成机制**。

在 Android 上，`Method.invoke()` 直接是一个 `native` 方法，**每一次调用**都会跨过 JNI 边界进入 ART C++ 层的 `art::InvokeMethod()`（`art/runtime/reflection.cc`:696）：

```cpp
// art/runtime/reflection.cc:696-768 (核心主链路节选)
template <PointerSize kPointerSize>
jobject InvokeMethod(const ScopedObjectAccessAlreadyRunnable& soa, jobject javaMethod,
                     jobject javaReceiver, jobject javaArgs, size_t num_frames) {
  // 1. 栈溢出保护检查
  if (UNLIKELY(__builtin_frame_address(0) < soa.Self()->GetStackEndForInterpreter(true))) { ... }

  ObjPtr<mirror::Executable> executable = soa.Decode<mirror::Executable>(javaMethod);
  const bool accessible = executable->IsAccessible();
  ArtMethod* m = executable->GetArtMethod();

  // 2. 若目标类尚未初始化，加锁推进类初始化 (<clinit>)
  if (UNLIKELY(!declaring_class->IsVisiblyInitialized())) { ... }

  // 3. 非静态方法：校验 receiver 非空且类型匹配，并在虚方法表解析真实覆写实现
  if (!m->IsStatic()) {
    ...
    m = receiver->GetClass()->FindVirtualMethodForVirtualOrInterface(m, kPointerSize);
  }

  // 4. 校验参数数组长度、类型匹配并执行自动拆箱
  if (!CheckArgsForInvokeMethod(np_method, objects)) {
    return nullptr;
  }

  // 5. 访问权限与 Hidden API 校验
  if (!accessible && !VerifyAccess(...)) {
    ThrowIllegalAccessException(...);
    return nullptr;
  }

  // 6. 组装参数压栈，调用 ArtMethod::Invoke 切回托管代码执行，返回值再装箱返回
  ...
}
```

---

## 6.4 反射性能开销的 5 大核心来源

| 开销来源 | 具体损耗 | 是否可通过缓存消除 |
| --- | --- | --- |
| **1. 元数据字符串检索** | `getDeclaredMethod("foo", ...)` 遍历类方法表与字符串比对 | **可消除**：静态缓存 `Method` / `Field` 对象 |
| **2. 参数数组与自动拆装箱** | `invoke(obj, 1, true)` 每次隐式 `new Object[]{Integer.valueOf(1), Boolean.TRUE}`，触发堆分配与 GC 压力 | **难以完全消除**（无参或全引用参数可复用空数组 `emptyArgs`） |
| **3. 跨虚拟机边界与状态校验** | ART 每次必须进入 JNI，执行类初始化状态检查、Receiver 类型校验、权限校验与 Hidden API 审计 | **不可消除**（ART 原生路径固有的开销） |
| **4. 动态异常处理包装** | 目标方法抛出异常时需额外构建 `InvocationTargetException` 包装异常栈 | 异常路径开销 |
| **5. 阻断 JIT/AOT 优化** | 反射调用点对编译器而言目标不透明，**无法触发方法内联（Inlining）和逃逸分析（Escape Analysis）** | **不可消除** |

---

## 6.5 工程优化与现代替代方案

1. **一级优化：缓存反射元数据 + `setAccessible(true)`**
   - 绝对不要在 `RecyclerView.onBindViewHolder()` 或循环中调用 `Class.forName()` / `getDeclaredMethod()`；应像 Retrofit 的 `serviceMethodCache` 一样将 `Method`、`Field` 缓存在 `ConcurrentHashMap` 中，并提前调用一次 `setAccessible(true)` 跳过 `VerifyAccess` 校验。
2. **二级替代：Java 7+ `MethodHandle` / `VarHandle`**
   - `MethodHandles.lookup()` 在**查找阶段**一次性完成权限校验（而非每次调用都校验），配合 `invokeExact()` 在 JVM 上更容易被内联；但在 Android ART 上 `MethodHandle` 仍需遵循版本兼容与自身调用链开销，主要优势在于强签名校验与模块化支持。
3. **终极方案：编译期代码生成（APT / KSP / AGP Transform）**
   - **这正是现代 Android 主流框架淘汰反射的演进方向**：
     - ButterKnife / ViewBinding：编译期生成直接 `findViewById` 绑定类，零反射；
     - Room / Moshi / Kotlinx.serialization：编译期生成 `TypeAdapter` 与 SQL 映射代码，替代运行期反射字段赋值；
     - ARouter / Hilt / Dagger2：编译期收集路由表与依赖注入工厂，启动期直接 `new` 调用。

---

## 6.6 面试高频追问

1. **Q：反射调用在 JVM 和 Android ART 上的底层实现有什么核心区别？**
   - **答**：OpenJDK（如 Corretto 17）采用了 **Inflation 优化**：前 15 次调用走 JNI `NativeMethodAccessorImpl`，第 16 次起由 `MethodAccessorGenerator` 动态生成纯粹的 Java 字节码代理类（`GeneratedMethodAccessor`），后续直接执行普通字节码调用并可被 JIT 内联；而 Android ART **没有 Inflation 机制**，为了内存与安全考虑，每次 `Method.invoke()` 都走 JNI 进入 `art/runtime/reflection.cc` 的 `InvokeMethod()` 完成参数拆箱、权限检查与 `ArtMethod::Invoke` 转发。
2. **Q：为什么把 `Method` 对象缓存起来并调用 `setAccessible(true)`，反射还是比直接调用慢？**
   - **答**：缓存与 `setAccessible(true)` 消除了元数据查找和访问权限检查开销，但仍然存在三项无法消除的损耗：可变参数 `Object[]` 包装与基本类型拆装箱造成的临时堆对象分配、ART 下每次必经的 JNI 切换与类型校验开销、以及最重要的——**编译器无法对反射调用点执行内联优化与逃逸分析**。
3. **Q：为什么 Android 现代主流库（如 ViewBinding、Room、Hilt）普遍用 APT/KSP 替代了早期基于反射的框架？**
   - **答**：一方面，APT/KSP 在编译期生成直接调用代码，彻底消除运行期反射性能损耗、Hidden API 风险与 R8 混淆崩溃问题；另一方面，编译期即可暴露配置错误（Fail-Fast），不必等到线上运行才崩溃。
