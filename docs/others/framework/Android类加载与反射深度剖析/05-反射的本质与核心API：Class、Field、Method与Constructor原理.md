# 05. 反射的本质与核心 API：Class、Field、Method 与 Constructor 原理

> 本篇解决一个核心问题：**Java 是静态强类型语言，编译期就确定了调用目标；反射到底是如何绕过编译期限制，在运行期动态访问私有字段、调用未知方法并还原泛型信息的？** 并结合 Android 四大组件的无参反射实例化源码，看清框架是如何使用反射的。

---

## 5.1 是什么：反射的本质与运行期元数据寻址

**反射（Reflection）是虚拟机把“编译期静态符号绑定”推迟到“运行期元数据检索与动态派发”的能力。**

- **正常调用**：源码写下 `user.getName()` 时，编译器直接在常量池生成确定符号引用，运行时虚拟机直接按已知的偏移量或虚方法表（vtable）下标执行，不需要查找名称。
- **反射调用**：通过 `java.lang.Class` 对象获取描述类成员的元数据句柄（`Field`、`Method`、`Constructor`），在运行期通过字符串匹配或数组检索定位目标成员，再通过底层运行时（JVM `MethodAccessor` 或 ART `ArtMethod::Invoke`）完成读写或调用。

---

## 5.2 获取 `Class` 对象的 3 种方式与 `<clinit>` 初始化差异

拿到类的唯一运行时入口 `Class<?>` 有三种途径，它们在**类加载生命周期**上存在本质差异：

| 获取方式 | 执行阶段 | 是否触发 `<clinit>` 静态初始化 | 适用场景 |
| --- | --- | --- | --- |
| `Foo.class`（类字面量） | 编译期生成 `ldc` 指令 | **不触发** | 已知类型，如 `Retrofit.create(Api.class)` |
| `obj.getClass()` | 对象已存在 | 对象创建前必然已触发 | 已知实例，反查运行时真实子类 |
| `Class.forName("com.pkg.Foo")` | 运行期动态加载 | **默认触发**（等价于 `initialize = true`） | 按类名字符串加载驱动（如 JDBC）或插件入口 |

> **关键细节**：如果只想加载类元数据而推迟 `<clinit>` 执行，应调用三参重载 `Class.forName(name, false, loader)`，或直接调用 `loader.loadClass(name)`。

---

## 5.3 核心句柄与访问边界：`getXxx` vs `getDeclaredXxx` 与 `setAccessible`

### 1. 两组 API 的精确边界

| API 组 | 查找范围 | 访问权限限制 | 常见误区 |
| --- | --- | --- | --- |
| `getFields()` / `getMethods()` / `getConstructors()` | **仅限 `public`**，但**包含从父类继承的 `public` 成员** | 无需 `setAccessible(true)` | 找不到当前类的 `private` 或包级私有成员 |
| `getDeclaredFields()` / `getDeclaredMethods()` / `getDeclaredConstructors()` | **仅限当前类自身声明的成员（含 `private`、`protected`、包级私有）** | **不包含父类成员** | 需要沿 `clazz.getSuperclass()` 向上递归查找父类私有字段 |

### 2. `setAccessible(true)` 究竟改了什么

`Field`、`Method`、`Constructor` 均继承自 `AccessibleObject`。调用 `setAccessible(true)` 并**不会修改原类的字节码访问修饰符**，而只是将当前反射句柄对象内部的 **`override` 布尔标志**设为 `true`。

当后续执行 `field.get()` 或 `method.invoke()` 时：
- 若 `override == true`，虚拟机直接跳过 Java 语言层面的 `public` / `private` / 包级私有访问权限校验（Corretto 17 AccessibleObject.java:209、`libcore/ojluni/src/main/java/java/lang/reflect/AccessibleObject.java`:137、以及 ART 源码 `art/runtime/reflection.cc`:752 `if (!accessible && !VerifyAccess(...))`）；
- **安全边界（双端收紧）**：
  - 在 **JDK 9–17（Corretto 17）** 中，跨模块访问非 `opens` 的内部类（如 `java.base` 内部实现），`setAccessible(true)` 会直接抛出 `InaccessibleObjectException`；
  - 在 **Android 9+（ART）** 中，即使 `setAccessible(true)` 绕过了语言级可见性，依然会经过 **Hidden API 审计**（详见 [08 篇](08-Android Hidden API限制机制：从绕过反射到ART审计源码.md)）。

---

## 5.4 常见面试深坑：泛型擦除后，为什么反射还能拿到泛型真实类型？

Java 泛型在编译期确实会发生**类型擦除（Type Erasure）**：`new ArrayList<String>()` 在字节码里退化为裸类型 `ArrayList`，因此直接对实例调用 `list.getClass().getTypeParameters()` 只能拿到占位符 `E`，无法还原 `String`。

**但编译期并非擦除所有泛型信息**——对于**类声明继承（`class MyList extends ArrayList<String>`）、字段声明（`List<String> items;`）以及方法参数与返回值**，编译器会把完整泛型信息写入 `.class` / `.dex` 的 **`Signature` 元数据属性**中，供反射 API（`ParameterizedType`、`GenericArrayType`、`WildcardType`）读取。

### 本机实测：Gson `TypeToken` 捕获泛型的底层真相

```java
// TypeTokenLab.java
abstract class TypeRef<T> {
    final Type type;
    TypeRef() {
        Type superClass = getClass().getGenericSuperclass();
        this.type = ((ParameterizedType) superClass).getActualTypeArguments()[0];
    }
}
public class TypeTokenLab {
    public static void main(String[] args) {
        List<String> list = new ArrayList<String>();
        System.out.println("Direct erasure: " + list.getClass().getTypeParameters()[0]);
        TypeRef<List<String>> ref = new TypeRef<List<String>>() {};
        System.out.println("Anonymous subclass captured: " + ref.type);
    }
}
```

本机运行输出与 `javap -v` 查看匿名内部类 `TypeTokenLab$1` 的 `Signature` 属性：

```text
Direct erasure: E
Anonymous subclass captured: java.util.List<java.lang.String>
Signature: #9                           // LTypeRef<Ljava/util/List<Ljava/lang/String;>;>;
```

**原理总结**：`new TypeRef<List<String>>() {}` 末尾的花括号 `{}` 创建了一个**匿名子类**，从而把泛型实参固化到了子类的 `Signature` 元数据中；运行时调用 `getGenericSuperclass()` 即可无损还原 `java.util.List<java.lang.String>`。

---

## 5.5 联动实战：Android 四大组件的无参反射创建链路

在 [01 篇](../AndroidContext/01-ContextImpl创建全流程.md) 中我们提到“系统先无参反射构造出空壳 `Activity`，再调用 `attach()` 注入 `ContextImpl`”。这正是通过 `Instrumentation.newActivity()`（`frameworks/base/core/java/android/app/Instrumentation.java`:1492）完成的：

1. `ActivityThread.performLaunchActivity()` 从 `ActivityInfo` 中取出清单文件声明的完整类名字符串（如 `com.example.MainActivity`）和 `LoadedApk` 提供的应用 `PathClassLoader`；
2. 经 `AppComponentFactory.instantiateActivity()` 最终调用 **`cl.loadClass(className).newInstance()`**（Android P+ 内部使用 `getDeclaredConstructor().newInstance()`）；
3. 此时 `MainActivity` 无参构造方法执行完毕（`mBase` 仍为 `null`），系统随后再调用 `activity.attach(...)` 注入真实的 `ContextImpl`、`Window` 与 `IBinder mToken`。

> **工程铁律**：为什么自定义 `Activity`、`Service`、`Fragment`、`BroadcastReceiver` 都**必须保留 `public` 无参构造方法**（且不应在构造方法中访问 `getResources()` 或 `getSystemService()`）？正是因为它们全部由系统在 `attachBaseContext()` 之前通过无参反射实例化。

---

## 5.6 面试高频追问

1. **Q：`Class.forName()` 与 `ClassLoader.loadClass()` 反射加载类时有什么关键区别？**
   - **答**：`Class.forName(name)` 默认将 `initialize` 设为 `true`，在加载链接完成后会**立即执行类的 `<clinit>()` 静态初始化块**；而 `ClassLoader.loadClass(name)` 默认只完成加载阶段生成 `Class` 对象，不触发 `<clinit>()`，直到第一次 `newInstance()` 或访问静态成员时才初始化。
2. **Q：如何通过反射读取一个对象从父类继承来的 `private` 字段？**
   - **答**：`getField()` 只返回 `public` 字段，`getDeclaredField()` 只查当前类自身声明的字段。正确做法是编写循环沿 `Class<?> cur = obj.getClass()` 逐级调用 `cur = cur.getSuperclass()` 向上遍历，在每一层尝试 `getDeclaredField(name)`，找到后调用 `setAccessible(true)` 再调用 `field.get(obj)`。
3. **Q：为什么说“Java 泛型被擦除了”，但 Retrofit 和 Gson 却能在运行时知道接口返回值是 `List<User>`？**
   - **答**：泛型擦除发生在方法体字节码的执行指令层面（如 `new ArrayList<String>()` 的局部实例类型信息丢失），但**类签名、父类继承、字段声明、方法签名**上的泛型实参会以 `Signature` 属性保留在 `.class` / `.dex` 元数据中。Retrofit 通过 `Method.getGenericReturnType()`、Gson `TypeToken` 通过匿名子类 `getGenericSuperclass()` 读取 `ParameterizedType` 来恢复完整泛型树。
