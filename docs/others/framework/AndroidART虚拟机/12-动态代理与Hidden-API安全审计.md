# 12. 动态代理与 Hidden API 安全审计

> 本篇承接反射机制，深入两个在 Android 框架与安全边界中最关键的衍生主题：**一是 `Proxy.newProxyInstance()` 在 JVM 字节码生成与 ART 内存合成上的底层差异及 Retrofit 实战；二是 Android 9+ 的 Hidden API 审计如何通过 ART C++ 源码彻底封堵非法反射。**

---

## 12.1 动态代理底层：反编译 `$Proxy0` 与 JVM vs ART 实现差异

**动态代理（`java.lang.reflect.Proxy`）**无需手写代理源码，在运行期动态合成实现了目标接口列表的代理类（如 `$Proxy0`），将所有方法调用统一收口到 **`InvocationHandler.invoke(proxy, method, args)`**。

### 1. 反编译 `$Proxy0` 的三条硬核结论

通过 `-Djdk.proxy.ProxyGenerator.saveGeneratedFiles=true` 导出并 `javap -p -c` 反编译真实代理类：
```text
final class $Proxy0 extends java.lang.reflect.Proxy implements ApiService {
  private static Method m0, m1, m2, m3; // hashCode, equals, toString, fetchUser
  public $Proxy0(InvocationHandler h) { super(h); }
  // 所有接口方法统一回调 super.h.invoke(this, mX, args)
}
```
1. **为什么 JDK 动态代理只能代理接口？** 因为 `$Proxy0` 已固定 `extends java.lang.reflect.Proxy`（存放 `protected InvocationHandler h`），受 Java 单继承限制无法再继承普通类，只能 `implements` 接口（服务端若需代理普通类则用 CGLIB/ByteBuddy 生成子类，但无法代理 `final` 类/方法）。
2. **为什么默认拦截 `equals`/`hashCode`/`toString`？** 静态块预缓存了 `Object` 这三个方法，因此业务回调常需判断 `method.getDeclaringClass() == Object.class`。
3. **为什么不能在回调中写 `method.invoke(proxy, args)`？** `proxy` 即 `$Proxy0` 自身，会无限递归导致 `StackOverflowError`。

### 2. 底层生成对比：JVM 拼装 `.class` vs Android ART 内存合成

| 对比维度 | OpenJDK / Corretto 17 | Android ART (AAOS 13) |
| --- | --- | --- |
| **入口** | `ProxyGenerator.generateProxyClass()` | `Proxy.generateProxy()`（`native` 方法，`Proxy.java`:692, `:802`） |
| **底层机制** | Java 层拼装完整 `.class` 字节码数组再 `defineClass0` | 直接进入 ART C++ **`ClassLinker::CreateProxyClass()`** |
| **产物** | 标准 `.class` 字节码流 | 内存中直接合成 `mirror::Class` 与 `ArtMethod` 数组（指向跳板 `art_quick_proxy_invoke_handler`），**绝不生成 `.dex` 文件** |

### 3. 工业级范式：`Retrofit.create()`（`Retrofit.java`:199-230）

Retrofit 规避反射性能陷阱的四项设计：
1. **前置接口校验（`validateServiceInterface`）**：强校验必须为接口且不带类级泛型；
2. **复用 `emptyArgs = new Object[0]`**：避免无参 API 调用重复分配空数组；
3. **过滤 `Object` 方法与支持接口 `default` 方法**；
4. **`serviceMethodCache`（`ConcurrentHashMap`）**：昂贵的 `@GET`/`@Query` 注解解析与 `ParameterizedType` 提取仅在首次调用时执行一次，后续 $O(1)$ 查表复用 `ServiceMethod`。

---

## 12.2 Android Hidden API 限制机制与 ART 审计源码

即便 `android.jar` 不含 `@hide` 类、Java 有 `private` 修饰符，应用仍可通过反射 + `setAccessible(true)` 或 JNI 访问系统内部成员。为防止 App 依赖内部实现导致系统升级崩溃，**Android 9（API 28）起在 ART 运行时落地了 Hidden API 限制**。

### 1. 构建期名单分档（DEX `hiddenapi_class_data`）

| 名单分类 | 源码标注 | 运行期裁决规则 |
| --- | --- | --- |
| **SDK 公开接口** | 无 `@hide` | 无条件放行 |
| **Unsupported（灰名单）** | `@UnsupportedAppUsage` | 若标注 `maxTargetSdk`（如 `ContextImpl.mSharedPrefsPaths` 标为 `P`），应用 `targetSdkVersion` 超出阈值即**拒绝** |
| **Blocked（黑名单）** | `@hide` 且未入灰名单 | **直接拒绝**，反射抛 `NoSuchMethodException`/`NoSuchFieldException` |

### 2. ART 统一裁决源码：`ShouldDenyAccessToMemberImpl()`

无论通过 **Java 反射**、**JNI（`GetMethodID`/`GetFieldID`）** 还是**静态链接解析**访问系统成员，ART 均统一进入 `art/runtime/hidden_api.cc`:572-626 裁决：

```mermaid
flowchart LR
    Acc["反射 / JNI / 链接访问系统成员"] --> Pol{"HiddenApiEnforcementPolicy<br/>== kDisabled ?"}
    Pol -- "是 (平台签名等)" --> Allow["直接放行"]
    Pol -- "否" --> Ex{"匹配 HiddenApiExemptions<br/>豁免前缀？"}
    Ex -- "命中" --> Allow
    Ex -- "未命中" --> Ver{"比对 maxTargetSdk 与<br/>当前 App targetSdk"}
    Ver -- "超出阈值/黑名单" --> Deny["拒绝 + 告警 + StrictMode"]
    Ver -- "在允许版本内" --> Allow
```

### 3. 谁能合法豁免？与历史“元反射绕过”的终结

- **合法豁免（`AndroidPackageUtils.java`:289-304）**：具备**平台签名**（`isSignedWithPlatformKey()`），或在清单声明 `usesNonSdkApi`/位于 `SystemConfig` 白名单的系统预置应用，其 `HiddenApiEnforcementPolicy` 设为 `DISABLED`；普通三方 App 强制开启。
- **元反射绕过原理与 Android 11+ 收紧**：Android 9–10 时期社区通过 `Class.class.getDeclaredMethod("getDeclaredMethod", ...)` 双层反射让内层调用栈帧落入系统 `BootClassLoader` 域，诱使 ART 放行 `VMRuntime.setHiddenApiExemptions(new String[]{"L"})`。Android 11+ 已封堵元反射关键路径并追溯真实调用栈；现代开发应通过 `@SystemApi`、车机 `CarPropertyManager` 或 Jetpack 公开接口合规替代，测试期可用 `StrictMode.detectNonSdkApiUsage()` 与 `veridex` 提前排查。

---

## 12.3 面试高频追问

1. **Q：Android 上 `Proxy.newProxyInstance()` 会生成临时 `.dex` 文件吗？**
   - **答**：不会。`Proxy.generateProxy()` 是 `native` 方法，由 ART `ClassLinker::CreateProxyClass()` 直接在内存中合成 `mirror::Class` 与 `ArtMethod` 跳板指针，全程不产生 `.dex` 文件。
2. **Q：为什么 `Class.forName("android.app.ActivityThread")` 能拿到 `Class` 对象，调内部方法却报 `NoSuchMethodException`？**
   - **答**：ART Hidden API 审计粒度是**成员级（Method/Field）**而非类加载级；命中黑名单或超出 `maxTargetSdk` 的成员会在 `ShouldDenyAccessToMemberImpl()` 中被直接隐藏过滤，对外表现为找不到该方法。

---

[← 上一篇：11-反射机制与性能真相：JVM-Inflation与ART调用链](11-反射机制与性能真相：JVM-Inflation与ART调用链.md) | [返回总目录](README.md) | [下一篇：13-类加载与反射工程实战：热修复、插件化与R8混淆 →](13-类加载与反射工程实战：热修复、插件化与R8混淆.md)
