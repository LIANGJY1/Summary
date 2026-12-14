# 11. 反射机制与性能真相：JVM Inflation 与 ART 调用链

> 上一篇讲清了 JNI 跨界调用的开销。本篇切入 Java/Android 中最常被滥用也最常被问到的机制——**反射（Reflection）**：从核心 API、`setAccessible(true)`、泛型擦除后的 `Signature` 与 `TypeToken`，直达底层性能真相——**OpenJDK（Corretto 17）的 15 次 Inflation 字节码生成 vs Android ART 无 Inflation 全程走 JNI `art/runtime/reflection.cc`**。

---

## 11.1 反射的本质与核心 API 边界

**反射是虚拟机把“编译期静态符号绑定”推迟到“运行期元数据检索与动态派发”的能力。**
- **正常调用**：`user.getName()` 在编译期确定符号，运行时按固定 `vtable` 下标直接跳转，热点可被 JIT/AOT 内联。
- **反射调用**：经 `java.lang.Class` 获取 `Field`、`Method`、`Constructor` 元数据句柄，在运行期检索匹配后经运行时底层（JVM `MethodAccessor` 或 ART `ArtMethod::Invoke`）派发。

### 1. 获取 `Class` 的三种方式与 `<clinit>` 差异

| 获取方式 | 执行阶段 | 是否触发 `<clinit>` | 适用场景 |
| --- | --- | --- | --- |
| `Foo.class` | 编译期 `ldc` 指令 | **不触发** | 已知类型（如 `Retrofit.create(Api.class)`） |
| `obj.getClass()` | 对象已存在 | 创建前已触发 | 已知实例反查真实子类 |
| `Class.forName("com.pkg.Foo")` | 运行期动态加载 | **默认触发**（`initialize = true`） | 按类名加载驱动或插件入口 |

> 若只想加载元数据而延迟 `<clinit>`，使用 `Class.forName(name, false, loader)` 或 `loader.loadClass(name)`。

### 2. `getXxx` vs `getDeclaredXxx` 与 `setAccessible(true)`

- `getFields()` / `getMethods()` / `getConstructors()`：**仅限 `public`**，但**包含父类继承的 `public` 成员**。
- `getDeclaredFields()` / `getDeclaredMethods()` / `getDeclaredConstructors()`：**仅限当前类自身声明的所有成员（含 `private`/包级私有）**，**不包含父类**（查父类私有字段需沿 `getSuperclass()` 逐级向上遍历）。
- **`setAccessible(true)` 的真相**：它**不会修改原类字节码修饰符**，仅将反射句柄对象内部的 **`override` 布尔标志**置为 `true`，使调用时跳过 Java 语言级可见性校验（`art/runtime/reflection.cc`:752 `if (!accessible && !VerifyAccess(...))`）。但在 JDK 9+ 下仍受模块 `opens` 限制（抛 `InaccessibleObjectException`），在 Android 9+ 下仍受 ART Hidden API 审计拦截（详见 [12 篇](12-动态代理与Hidden-API安全审计.md)）。

---

## 11.2 泛型擦除后，为什么 Gson `TypeToken` 还能还原 `List<String>`？

Java 泛型擦除只发生在方法体指令执行层面（如 `new ArrayList<String>()` 的局部变量退化为裸 `ArrayList`）；而**类继承声明、字段声明、方法参数与返回值**上的泛型实参会保留在 `.class`/`.dex` 的 **`Signature` 元数据属性**中。

```java
abstract class TypeRef<T> {
    final Type type = ((ParameterizedType) getClass().getGenericSuperclass()).getActualTypeArguments()[0];
}
// 末尾 {} 创建匿名子类，把泛型实参固化在子类 Signature: LTypeRef<Ljava/util/List<Ljava/lang/String;>;>;
TypeRef<List<String>> ref = new TypeRef<List<String>>() {};
```

运行时调用 `getGenericSuperclass()`（或 Retrofit 调用 `Method.getGenericReturnType()`）即可无损提取 `ParameterizedType`。

> **Android 四大组件的无参反射创建**：`ActivityThread.performLaunchActivity()` 经 `Instrumentation.newActivity()`（`Instrumentation.java`:1492）调用 `cl.loadClass(className).getDeclaredConstructor().newInstance()` 先造出空壳组件，再调 `attach()` 注入 `ContextImpl`。因此 `Activity`/`Service`/`Fragment`/`BroadcastReceiver` 必须保留 `public` 无参构造，且构造中不可访问 `getResources()`。

---

## 11.3 性能真相：OpenJDK Inflation vs Android ART 全程 JNI

### 1. OpenJDK（Corretto 17）：15 次阈值触发 Inflation 字节码生成

```mermaid
flowchart LR
    Call["Method.invoke(obj, args)"] --> Del["DelegatingMethodAccessorImpl"]
    Del --> Check{"numInvocations <= 15 ?"}
    Check -- "前 15 次" --> JNI["NativeMethodAccessorImpl.invoke0()<br/>走 C++ JNI 慢路径"]
    Check -- "第 16 次起" --> Gen["MethodAccessorGenerator<br/>动态生成字节码 GeneratedMethodAccessor"]
    Gen --> Fast["纯 Java invokevirtual，可被 JIT 深度内联"]
```

在 Corretto 17 `NativeMethodAccessorImpl.java`:50-78 中，前 15 次（`ReflectionFactory.inflationThreshold() = 15`）走 C++ JNI；第 16 次起在内存中生成纯 Java 字节码代理类直接调用目标方法，摆脱 JNI 并享受 JIT 内联。

### 2. Android ART：没有 Inflation，每次必经 JNI `art/runtime/reflection.cc`

因移动端内存受限与运行时动态代码安全收紧，**Android ART 没有采用 Inflation 字节码生成机制**。`Method.invoke()` 直接是 `native` 方法，**每一次调用**都必须跨越 JNI 进入 `art::InvokeMethod()`（`art/runtime/reflection.cc`:696-768）：
1. 栈溢出保护检查与 `mirror::Executable` 解码；
2. 若目标类未初始化，加锁推进 `<clinit>()`；
3. 非静态方法在 `vtable`/IMT 中动态查找真实覆写实现；
4. 校验参数数组长度、类型并执行基本类型自动拆箱；
5. 权限校验与 Hidden API 审计；
6. 压栈调用 `ArtMethod::Invoke()` 切回托管代码，返回值再装箱返回。

### 3. 反射慢的 5 大根源与现代替代方案

| 开销来源 | 具体损耗 | 是否可通过缓存消除 |
| --- | --- | --- |
| **1. 元数据检索** | `getDeclaredMethod()` 遍历方法表与字符串比对 | **可消除**：静态缓存 `Method`/`Field` |
| **2. 参数数组与拆装箱** | `invoke(obj, 1, true)` 隐式分配 `Object[]` 及装箱对象，增加 GC 压力 | 难以完全消除（无参可复用 `emptyArgs`） |
| **3. 跨 JNI 与状态校验** | ART 每次必经 JNI 边界、类型/权限/Hidden API 校验 | **不可消除** |
| **4. 异常包装** | 目标抛异常时额外构造 `InvocationTargetException` | 异常路径开销 |
| **5. 阻断编译器优化** | 目标不透明，**彻底阻断 JIT/AOT 方法内联与逃逸分析** | **不可消除** |

**工程演进三阶梯**：
1. **缓存 + `setAccessible(true)`**：严禁在 `onBindViewHolder` 或循环中查 `Method`/`Field`，应像 Retrofit 一样缓存在 `ConcurrentHashMap` 中；
2. **`MethodHandle` / `VarHandle`**：查找阶段一次性完成权限检查，强类型签名；
3. **编译期代码生成（APT / KSP）**：ViewBinding、Room、Moshi、Hilt/Dagger2 在编译期直接生成普通 `new` 与方法调用代码，零反射开销、零 R8 混淆坑、编译期 Fail-Fast。

---

## 11.4 面试高频追问

1. **Q：反射在 JVM 和 Android ART 上的底层优化有什么本质区别？**
   - **答**：OpenJDK 有 **Inflation** 机制，调用超 15 次后动态生成字节码代理并交由 JIT 内联；Android ART **没有 Inflation**，每次 `Method.invoke()` 都走 JNI 进入 `art/runtime/reflection.cc` 的 `InvokeMethod()` 执行，因此 Android 高频路径更忌讳滥用反射。
2. **Q：把 `Method` 缓存起来并调了 `setAccessible(true)`，为什么还是比直接调用慢？**
   - **答**：缓存与 `setAccessible(true)` 只消除了元数据查找和语言级权限检查，但可变参数 `Object[]` 分配与拆装箱、ART 必经的 JNI 跨界校验，以及**阻断编译器方法内联与逃逸分析**这三项损耗依然无法消除。

---

[← 上一篇：10-JNI与Native边界](10-JNI与Native边界.md) | [返回总目录](README.md) | [下一篇：12-动态代理与Hidden-API安全审计 →](12-动态代理与Hidden-API安全审计.md)
