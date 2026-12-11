# 07. 动态代理与字节码增强：Proxy、InvocationHandler 与 Retrofit 实战

> 本篇解决动态代理的三个核心疑问：**代理类 `$Proxy0` 到底长什么样？为什么 JDK 动态代理只能代理接口而不能代理普通类？JVM 和 Android ART 在生成 `$Proxy0` 时底层究竟有何不同？** 最后通过本地 `Retrofit` 源码，看清“动态代理 + 反射注解 + 缓存”的工业级范式。

---

## 7.1 是什么：静态代理痛点与动态代理的本质

- **静态代理**：需要为每个业务接口手写一个代理类（如 `UserApiProxy implements UserApi`），接口有 50 个方法就得手写 50 个转发方法，接口一改全部代理类都要跟着改。
- **动态代理（`java.lang.reflect.Proxy`）**：无需手写任何 `.java` 源码，而是在**运行期动态合成一个实现了目标接口列表的新类（如 `$Proxy0`）**，并把所有接口方法的调用统一收口转发给同一个回调接口 **`InvocationHandler.invoke(proxy, method, args)`**。

---

## 7.2 反编译 `$Proxy0` 实证：为什么 JDK 动态代理只能代理接口？

我们在本机运行 `Proxy.newProxyInstance()` 并开启 `-Djdk.proxy.ProxyGenerator.saveGeneratedFiles=true`，将运行时生成的 `$Proxy0.class` 导出并用 `javap -p -c` 反编译，得到如下真实结构：

```text
final class $Proxy0 extends java.lang.reflect.Proxy implements ApiService {
  private static java.lang.reflect.Method m1;  // Object.equals
  private static java.lang.reflect.Method m2;  // Object.toString
  private static java.lang.reflect.Method m3;  // ApiService.fetchUser
  private static java.lang.reflect.Method m0;  // Object.hashCode

  public $Proxy0(java.lang.reflect.InvocationHandler) throws ;
    Code:
       0: aload_0
       1: aload_1
       2: invokespecial #8    // super(h) -> 存入 Proxy.h 字段
       5: return

  public final java.lang.String toString() throws ;
    Code:
       0: aload_0
       1: getfield      #16   // 取 Proxy.h
       4: aload_0             // 传入 proxy 自身
       5: getstatic     #50   // 传入 m2 (Method 对象)
       8: aconst_null         // 无参传 null
       9: invokeinterface #28, 4 // 统一回调 InvocationHandler.invoke(proxy, method, args)
      14: checkcast     #52   // 强转返回值类型
      17: areturn
```

从反编译字节码可以直接得出三个硬核结论：
1. **为什么 JDK 动态代理只能代理接口，不能代理普通类**：因为生成的 `$Proxy0` **已经固定继承了 `java.lang.reflect.Proxy`**（用来存放核心字段 `protected InvocationHandler h`）。Java 是**单继承**语言，`$Proxy0` 不可能同时再 `extends` 你的普通业务类，只能通过 `implements` 实现一个或多个接口。
2. **为什么默认也会拦截 `equals`、`hashCode`、`toString`**：`$Proxy0` 静态初始化块会预缓存 `Object` 这三个方法以及目标接口的所有 `Method` 对象（`m0`、`m1`、`m2`、`m3`...），调用它们同样会进入 `InvocationHandler.invoke()`，这也是为什么业务回调中通常需要判断 `method.getDeclaringClass() == Object.class`。
3. **为什么不能在 `InvocationHandler.invoke(proxy, method, args)` 中直接写 `method.invoke(proxy, args)`**：因为 `proxy` 就是 `$Proxy0` 实例本身，再次调用会重新路由回 `InvocationHandler.invoke()`，导致**无限递归直至 `StackOverflowError`**。

---

## 7.3 实现原理对比：JVM 字节码拼装 vs Android ART 内存合成

虽然上层都调用 `Proxy.newProxyInstance(loader, interfaces, h)`，但 JVM 与 Android ART 在“如何造出 `$Proxy0`”这一步走了两条完全不同的路径：

| 对比维度 | OpenJDK / Corretto 17 | Android ART (AAOS 13) |
| --- | --- | --- |
| **Java 入口** | `Proxy.ProxyBuilder` → `ProxyGenerator.generateProxyClass()`（Corretto 17 ProxyGenerator.java） | `Proxy.getProxyClass0()` → `generateProxy(name, interfaces, loader, ...)`（`libcore/ojluni/src/main/java/java/lang/reflect/Proxy.java`:692, `:802`） |
| **生成方式** | 在 Java 层用字节流**直接拼装完整的 `.class` 字节码数组**，再调用 `defineClass0` 注册进虚拟机 | `generateProxy` 是 **`native` 方法**，直接进入 ART C++ 层 **`ClassLinker::CreateProxyClass()`** |
| **底层产物** | 真正的标准 `.class` 字节码流，有完整方法体字节码 | ART 在内存中**直接合成 `mirror::Class` 与 `ArtMethod` 数组**（所有代理方法统一指向全局跳板函数 `art_quick_proxy_invoke_handler`），**根本不生成 `.dex` 字节码文件** |

这种设计解释了 Android 上的动态代理为什么开箱即用且不依赖任何第三方字节码生成库（如 ASM/ByteBuddy）：所有核心调度直接由 ART C++ 层在运行时合成 `ArtMethod` 跳板指针完成。

---

## 7.4 工业级实战：拆解 `Retrofit.create()` 源码范式

`Retrofit` 是将**“动态代理 + 反射注解解析 + 高并发缓存”**结合得最优雅的典范。查看本地 Retrofit 源码（`Retrofit.java`:199-230）：

```java
// AndroidLibs/retrofit/retrofit/src/main/java/retrofit2/Retrofit.java:199-230 (节选)
public <T> T create(final Class<T> service) {
  validateServiceInterface(service);
  return (T)
      Proxy.newProxyInstance(
          service.getClassLoader(),
          new Class<?>[] {service},
          new InvocationHandler() {
            private final Object[] emptyArgs = new Object[0];

            @Override
            public @Nullable Object invoke(Object proxy, Method method, @Nullable Object[] args)
                throws Throwable {
              // 1. Object 基础方法（toString/equals/hashCode）转给 InvocationHandler 自身，避免递归
              if (method.getDeclaringClass() == Object.class) {
                return method.invoke(this, args);
              }
              args = args != null ? args : emptyArgs;
              Reflection reflection = Platform.reflection;
              // 2. 接口 default 方法走默认实现；业务 API 方法走缓存的 ServiceMethod
              return reflection.isDefaultMethod(method)
                  ? reflection.invokeDefaultMethod(method, service, proxy, args)
                  : loadServiceMethod(service, method).invoke(proxy, args);
            }
          });
}
```

### Retrofit 规避反射性能陷阱的 4 个关键设计

1. **三道接口前置校验（`validateServiceInterface`）**：必须是接口（`!service.isInterface()` 抛异常）、接口及其父接口不能带类级泛型参数、支持开启 `validateEagerly` 在启动期预解析全部方法注解。
2. **复用 `emptyArgs`**：预分配 `new Object[0]`，避免无参 API 调用时重复传入 `null` 触发判空或临时数组分配。
3. **`serviceMethodCache` 摊薄反射成本**：`Method` 上的注解（`@GET`、`@POST`、`@Query`）与泛型返回值解析（`ParameterizedType`）只在该方法**第一次被调用时**执行一次，解析结果封装为 `ServiceMethod` 缓存进 `ConcurrentHashMap`，后续成千上万次请求均为 $O(1)$ 查表零反射注解解析开销。
4. **若想代理普通类怎么办（CGLIB / ByteBuddy 原理对比）**：在服务端 Spring 等场景若需要代理未实现接口的普通类，会使用 CGLIB 或 ByteBuddy 通过字节码生成技术动态创建一个**继承自目标类的子类**（因此无法代理 `final` 类或 `final` 方法）；而在 Android 上由于运行期动态生成 `.dex` 字节码成本高，常规架构更推荐统一面向接口编程配合 `Proxy`。

---

## 7.5 面试高频追问

1. **Q：为什么 JDK 动态代理只能代理接口，不能代理普通类？**
   - **答**：因为 `Proxy.newProxyInstance()` 运行时生成的代理类（如 `$Proxy0`）在类定义上已经固定继承了 `java.lang.reflect.Proxy`（用于持有 `InvocationHandler h` 字段并复用代理构造逻辑）。由于 Java 不支持类的多继承，`$Proxy0` 无法再继承其他普通类，只能通过 `implements` 实现接口列表。
2. **Q：在 Android 上使用 `Proxy.newProxyInstance()` 会生成临时 `.dex` 文件吗？**
   - **答**：不会。与 OpenJDK 在 Java 层用 `ProxyGenerator` 拼装 `.class` 字节码数组不同，Android `libcore` 的 `Proxy.generateProxy()` 是 `native` 方法，直接由 ART C++ 层的 `ClassLinker::CreateProxyClass()` 在内存中合成 `mirror::Class` 与 `ArtMethod` 元数据，代理方法指向统一的 ART 跳板入口回调 `InvocationHandler.invoke()`，全程不生成 `.dex` 文件。
3. **Q：Retrofit 大量使用了动态代理和反射解析注解，为什么在实际 App 中几乎感觉不到性能卡顿？**
   - **答**：因为 Retrofit 将昂贵的反射注解解析、参数适配器匹配与泛型类型提取集中在 `loadServiceMethod()` 中执行，并通过 `ConcurrentHashMap`（`serviceMethodCache`）按 `Method` 粒度进行线程安全缓存——每个接口方法整个生命周期只解析一次，后续所有网络请求直接复用缓存的 `ServiceMethod` 构造 `OkHttpCall`，相比网络 I/O 耗时几乎可以忽略不计。
