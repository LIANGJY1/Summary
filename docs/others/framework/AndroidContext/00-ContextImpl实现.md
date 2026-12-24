# 00. ContextImpl：包级私有的唯一实现与真实状态

---

> 本篇是系列的前置篇，开篇先用一道面试题回答「Context 是什么」，再回答三个问题：`ContextImpl` 这个类**是什么**、"包级私有、应用看不见"**封死了什么**、"全部真实状态、干所有活"**具体指什么**。创建与装配的完整时序见 [01 篇](01-ContextImpl创建.md)，四大能力域的展开见 04–08 篇。全系列引文路径相对 `frameworks/base/`，源码取自 `AAOS13_study`。

## 0.0 开篇面试题：Context 是什么？

**一句话回答：`Context` 是应用组件访问运行时环境的统一入口——组件类本身不持有资源句柄、进程身份、私有目录和系统服务代理，这些环境能力全部经 `Context` 读取与发起。**

分层展开，就是面试官想听的完整答案：

1. **身份与形态**：`android.content.Context` 是 `public abstract class`（`Context.java`:120），全类声明 133 个 `public abstract` 方法、0 个实例字段。官方 javadoc 第一句写的是 "Interface to global information about an application environment"（`:70-71`）——那是历史措辞遗留，它是抽象类，不是 Java `interface`。
2. **能力分两个方向**：
   - **向下读取环境状态**：读 APK 资源（`getResources()`）、定位私有目录（`getFilesDir()`、`getSharedPreferences()`）、取包信息（`getPackageManager()`、`getClassLoader()`）；
   - **向上发起系统操作**：启动组件（`startActivity()`、`startService()`）、收发广播（`sendBroadcast()`、`registerReceiver()`）、拿系统服务代理（`getSystemService()`）。
3. **实现是谁**：唯一实现体是 `android.app` 包级私有的 `ContextImpl`，持有全部真实状态、干所有活；组件类经 `ContextWrapper` 的 `mBase` 接上它——这正是本篇 §0.1 起的主题。
4. **你手上有哪些 Context**：`Activity`、`Service`、`Application` 都继承自 `ContextWrapper`（`Activity` 多一层 `ContextThemeWrapper` 以隔离主题），一个进程的 Context 数量 ≈ Activity 数 + Service 数 + 1（`Application`）；`BroadcastReceiver` 与 `ContentProvider` 不继承 `Context`，只由系统传入并消费（[03 篇](03-四大组件协作.md)）。

答到这里通常的追问链，与对应章节：ApplicationContext 与 Activity 的 Context 差什么 → [02 篇](02-Application生命周期.md)；一个进程到底几个 Context、为什么这样设计 → [01 篇](01-ContextImpl创建.md)与 [03 篇](03-四大组件协作.md)；为什么设计成抽象类而不是接口 → [01 篇 §1.1](01-ContextImpl创建.md)；Context 为什么会内存泄漏 → [09 篇](09-内存泄漏原理.md)。

「Context 是什么」的完整展开见 [01 篇 §1.1「Context 是什么：本质定位与核心职责」](01-ContextImpl创建.md)。

---

## 0.1 ContextImpl 是什么：契约的唯一兑现者

**`ContextImpl` 是 Android 框架中 `Context` 契约的唯一具体实现类，位于 `android.app` 包、声明为包级私有；应用通过 `Context` 发起的一切环境读取与组件操作，最终都由它执行。**

先看类声明本身（`core/java/android/app/ContextImpl.java`:223）：

```java
class ContextImpl extends Context {
```

注意行首**没有 `public` 修饰符**——这一个词的缺席，就是本篇 §0.2 要展开的全部隔离机制。

三个类的分工如下：

| 类 | 角色 | 声明 | 实例字段 |
| --- | --- | --- | --- |
| `Context` | 契约：133 个抽象方法＋常量 | `public abstract class`（`android.content` 包） | **0 个**（全类只有静态常量） |
| `ContextWrapper` | 插座：持 `mBase`，默认全转发 | `public class`（`android.content` 包，`ContextWrapper.java`:71） | **1 个**：`mBase`（`:73`） |
| `ContextImpl` | 实现：干所有活 | **包级私有** `class`（`android.app` 包，`:223`） | 全部真实状态（§0.3） |

一次真实调用的执行路径——你在 `MainActivity` 里调 `getResources()`：

```text
MainActivity.getResources()          你写的类，没有实现任何 Context 方法
→ ContextThemeWrapper                未覆写 getResources 时继续转发
→ ContextWrapper.getResources()      return mBase.getResources();（ContextWrapper.java:126-128）
→ ContextImpl.getResources()         return mResources;（ContextImpl.java:427-429）
```

包装层没有任何资源逻辑，只是把调用递下去；**真正持有 `Resources` 对象并返回它的，是链底的 `ContextImpl`**。这就是"干所有活"的字面含义，§0.4 用三个实现验证。

---

## 0.2 "包级私有、应用看不见"封死了什么

**包级私有（package-private）是 Java 四级访问控制中"不写任何修饰符"的那一级：只有同包的类能看见它；`ContextImpl` 借此把"构造和持有系统状态的资格"整个收进 `android.app` 包，应用代码在编译期和运行期两道门上都进不来。**

### Java 四级可见性：不写修饰符是一级，不是遗漏

| 修饰符 | 谁能访问 | 本体系中的实例 |
| --- | --- | --- |
| `public` | 任何类 | `Context`、`ContextWrapper`、`Activity` |
| `protected` | 同包＋子类 | `ContextWrapper.attachBaseContext()`（`:103`） |
| **不写（包级私有）** | **仅同包** | **`ContextImpl`（`:223`）、`ReceiverRestrictedContext`（`:125`）** |
| `private` | 仅本类 | `ContextImpl.mToken`（`:257`）、构造器（`:3606`） |

"同包"的判定依据是源码里的 `package` 声明（编译期）与"包名＋定义类加载器"（运行期），**不是目录结构，也不是 jar 归属**。`ContextImpl` 声明在 `android.app` 包，所以只有同在 `android.app` 包的系统类——`ActivityThread`、`LoadedApk`、`Instrumentation`——能构造它。

### android.jar 是什么：编译期的桩，不是运行期的真身

先补一个地基事实：**应用编译时对着的 `android.jar`，和运行时真正执行的框架代码，是两份东西。**

- `android.jar` 是 SDK 桩（stub）jar：只保留公开 API 的**签名**，每个具体方法的方法体都被替换成同一句 `throw new RuntimeException("Stub!")`。它只够 javac 做类型检查，绝不能执行。
- 运行期的真身在设备的 boot classpath（`framework.jar` 等）里，由 `BootClassLoader` 加载，方法体是真实实现。

本机实测（android-35 SDK）——用 `javap` 反编译桩 jar 里的 `ContextWrapper.getResources()`：

```bash
javap -c -cp /home/liang/Android/Sdk/platforms/android-35/android.jar android.content.ContextWrapper
```

输出（节选该方法）：

```text
  public android.content.res.Resources getResources();
    Code:
       0: new           #7                  // class java/lang/RuntimeException
       3: dup
       4: ldc           #9                  // String Stub!
       6: invokespecial #11                 // Method java/lang/RuntimeException."<init>":(Ljava/lang/String;)V
       9: athrow
```

方法体只有"new 一个 RuntimeException("Stub!") 然后抛出"——对照 §0.4 里真身的 `return mResources;`，一目了然：**桩负责"让你编译通过"，真身负责"让代码跑起来"。**

桩 jar 的内容由构建系统从源码提取**公开 API 面**生成：只收录 public 类及其 public/protected 成员。包级私有类不属于公开 API 面，所以 `ContextImpl` 根本不进 `android.jar`——这不是"藏起来了"，而是"从未被收录"。

### 第一道门实测：import、extends 全部"找不到符号"

实测 android-35 的 `android.jar` 内容：

```text
android/content/Context.class         存在
android/content/ContextWrapper.class  存在
android/app/Activity.class            存在
android/app/ContextImpl.class         不存在
android/app/ActivityThread.class      不存在
android/app/LoadedApk.class           不存在
```

写两个演示类对着桩 jar 编译：

```java
// DemoImport.java
import android.app.ContextImpl;
public class DemoImport { ContextImpl c; }

// DemoExtends.java
public class DemoExtends extends android.app.ContextImpl {}
```

```bash
javac -cp /home/liang/Android/Sdk/platforms/android-35/android.jar DemoImport.java
```

本机实测报错（两个演示类报错相同）：

```text
DemoImport.java:1: error: cannot find symbol
import android.app.ContextImpl;
                  ^
  symbol:   class ContextImpl
  location: package android.app
```

注意报错措辞：不是"访问被拒绝"（那需要类先存在），而是 **`cannot find symbol`——编译视野里压根没有这个类**。`import`、`new`、`extends` 三条正常路径在编译期就全部断掉。

### 第二道门：运行期包身份＝包名＋定义类加载器

即使绕过编译期（例如反射 `Class.forName("android.app.ContextImpl")`——该类确实在 boot classpath 上，类加载本身不受包级私有限制），运行期还有一道门。

先补类加载全景。Android 应用进程里有两个关键类加载器，按**双亲委派**协作：

| 类加载器 | 加载什么 | 源码锚点 |
| --- | --- | --- |
| `BootClassLoader` | boot classpath 上的框架类（`Context`、`ContextImpl`、`ActivityThread`…） | `libcore/ojluni/src/main/java/java/lang/ClassLoader.java`:1352 |
| `PathClassLoader` | 应用 APK 里的类（`MainActivity`…），parent 指向 `BootClassLoader` | `libcore/dalvik/src/main/java/dalvik/system/PathClassLoader.java` |

（libcore/art 引文相对源码根目录，其余相对 `frameworks/base/`。）

应用代码引用 `android.content.Context` 时，`PathClassLoader` 先委派给 parent，最终由 `BootClassLoader` 提供真身（委派逻辑入口 `ClassLoader.loadClass()`，`ClassLoader.java`:364）。所以**应用用的 `Context` 和系统用的 `ContextImpl` 出自同一个类加载器**，类型系统才成立。

关键规则（JVM 规范 §5.3）：**运行期的"包"由"包名＋定义类加载器"共同决定**，二者任一不同就不是同一个包。由此推出伪造包名的结局：

1. 应用在自己代码里声明 `package android.app;`，编译期可以骗过 javac（如果对着完整源码编译）。
2. 运行期这些类由 `PathClassLoader` 定义，而框架的 `android.app` 由 `BootClassLoader` 定义——**包名相同，运行期包不同**。
3. 访问 `ContextImpl` 的包级私有成员时，ART 判定跨包访问，抛 `IllegalAccessError`。

### 反射路径：绕得过语言可见性，绕不过 hidden API 审计

反射配合 `setAccessible(true)` 确实能绕过 Java 语言级可见性检查——这是反射的设计能力，平台自身也在用。但 Android 9 起对非公开 API 成员加了第三层审计：

1. **审计入口**：ART 在反射/JNI/链接解析访问成员时检查 hidden API 标志（`art/runtime/hidden_api.cc`:572 `ShouldDenyAccessToMemberImpl`，按 `AccessMethod` 区分访问途径）。
2. **名单分档**：公开 SDK 面直接放行；`@UnsupportedAppUsage` 标注的成员进灰名单（按 `maxTargetSdk` 分档收紧，如 `ContextImpl.mSharedPrefsPaths` 的标注 `maxTargetSdk = P`，`ContextImpl.java`:241-242）；**未列入任何名单的非公开成员默认拒绝**。
3. **豁免条件**：平台签名应用直接关闭审计（`pkg.isSignedWithPlatformKey()` → `HIDDEN_API_ENFORCEMENT_DISABLED`，`services/core/java/com/android/server/pm/parsing/pkg/AndroidPackageUtils.java`:289-303）；系统应用需 `usesNonSdkApi` 声明或白名单。这解释了"为什么系统 App 能用内部 API 而普通 App 不能"——豁免来自签名与安装身份，不是代码写法。

对普通应用，反射路径的结局是：类能加载，成员访问大概率被审计拒绝；即使个别灰名单成员放行，也**无跨版本兼容保证**，框架随时可改。包级私有封死的是正常编译路径与公开契约面，这正是设计目标：应用面向 `Context` 契约编程，实现细节不对应用作任何承诺。

### 就算进了门，也造不出实例：私有构造器＋包级私有工厂

可见性之外还有第三重收敛——`ContextImpl` 的创建入口本身就不开放：

```java
    private ContextImpl(@Nullable ContextImpl container, @NonNull ActivityThread mainThread,
            @NonNull LoadedApk packageInfo, @NonNull ContextParams params,
            @Nullable String attributionTag, @Nullable AttributionSource nextAttributionSource,
            ...
```
*源码：`core/java/android/app/ContextImpl.java`:3606-3609*

1. **构造器是 `private`**：连 `android.app` 包内的其他类都不能直接 `new`，只能走本类的静态工厂。
2. **工厂是包级私有 static**：`createSystemContext()`（`:3490`）、`createAppContext()`（`:3524`）、`createActivityContext()`（`:3543`）——包外不可见，包内也只有系统装配链在调。
3. **参数全是系统内部对象**：`ActivityThread`、`LoadedApk`、`AttributionSource`……应用即使绕过前两层，也拿不出合法实参。

三层收敛叠加：**包级私有封住类，私有构造器封住 new，参数类型封住伪造**——"构造资格"被完整收进系统装配链。

### 为什么偏偏放在 android.app 包

构造 `ContextImpl` 需要 `ActivityThread`（进程主线程调度器）、`LoadedApk`（APK 加载信息）等系统内部对象，这些类都在 `android.app` 包。把唯一实现放进同一个包，恰好让"需要构造它的系统类"全部落在可见范围内，而所有应用代码天然落在范围外——**可见性边界与构造需求边界重合**，不需要任何额外的权限检查代码。

### 两道门分工小结

| 门 | 机制 | 挡住什么 | 挡不住什么 |
| --- | --- | --- | --- |
| 编译期 | 包级私有类不进 `android.jar` | import / new / extends 全部正常路径 | 对着完整源码编译的系统模块 |
| 运行期 | 运行期包＝包名＋定义类加载器 | 伪造包名的应用类 | 反射加载类本身 |
| 审计层 | hidden API 名单＋平台签名豁免 | 普通应用反射访问非公开成员 | 平台签名应用、灰名单成员 |
| 构造层 | private 构造器＋包级私有工厂＋系统参数 | 一切包外实例化 | 包内系统装配链 |

---

## 0.3 "全部真实状态"指什么：字段清单

**"状态"就是环境问题的答案：资源在哪个 APK、以谁的身份发请求、窗口挂哪个令牌、SP 文件放在哪——这些答案全部以字段形式存在 `ContextImpl` 里；`Context` 一个实例字段都没有，`ContextWrapper` 只有一个 `mBase`。**

`ContextImpl` 的核心字段按能力域分组（行号取自 `core/java/android/app/ContextImpl.java`）：

| 能力域 | 字段 | 回答的环境问题 | 锚点 |
| --- | --- | --- | --- |
| 进程身份 | `mMainThread` | 我在哪个进程主线程上 | :245 |
| 进程身份 | `mPackageInfo`（`LoadedApk`） | 我属于哪个 APK、数据目录在哪 | :247 |
| 进程身份 | `mUser` | 我以哪个用户身份运行 | :259 |
| 权限归因 | `mBasePackageName` / `mOpPackageName` | 请求记在哪个包名下（双包名） | :265 / :267 |
| 权限归因 | `mAttributionSource` | 跨进程调用的归因链 | :269 |
| 窗口归属 | `mToken` | 我挂哪个窗口／任务栈令牌 | :257 |
| 资源 | `mResources` / `mResourcesManager` | 资源表与资源管理器 | :273 / :271 |
| 资源 | `mDisplay` / `mThemeResource` / `mTheme` | 哪块屏、哪套主题 | :274 / :294 / :296 |
| 系统服务 | `mServiceCache` | 已获取服务的进程内缓存 | :380 |
| 系统服务 | `mPackageManager` | PMS 代理（懒创建） | :298 |
| 存储 | `mSharedPrefsPaths` / `sSharedPrefsCache` | SP 名→文件映射／全进程 SP 单例缓存 | :242 / :235（static） |
| 数据端点 | `mContentResolver` | ContentProvider 访问入口 | :262 |
| 反向引用 | `mOuterContext` | 包装链外层是哪个组件 | :292 |

三个对照结论：

1. **`Context` 零状态**：全类只有静态常量（`MODE_PRIVATE`、`BIND_AUTO_CREATE` 等）与抽象方法，没有任何实例字段——契约身上没有可伪造、可篡改的东西。
2. **`ContextWrapper` 单状态**：只有 `mBase` 一个字段（`:73`），它不回答任何环境问题，只回答"往下递给谁"。
3. **状态与可见性同址**：上表所有字段都声明在包级私有类内部，其中敏感字段（`mToken`、`mUser` 等）再叠加 `private`／`final`——**包级私有封住类的入口，`private final` 封住字段的入口**，两层防线。

`mOuterContext` 是唯一的反向指针：系统通过 `setOuterContext()`（`:3730-3732`）把外层组件（如 `Activity`）记回实现体，供 `execStartActivity` 等系统侧逻辑识别"调用者是谁"。它与 `mBase` 构成双向引用，也是内存泄漏的放大链（详见 [09 篇](09-内存泄漏原理.md)）。

---

## 0.4 "干所有活"指什么：三个真实实现

**包装层的方法体只有一行转发；真正的逻辑——查缓存、拼路径、校验标志位、跨进程调用——全部写在 `ContextImpl` 里。**

### 例一：getResources()——一行返回字段

```java
    public Resources getResources() {
        return mResources;
    }
```
*源码：`core/java/android/app/ContextImpl.java`:427-429*

对照包装层（`ContextWrapper.java`:126-128）：`return mBase.getResources();`。资源对象本身由 `ResourcesManager` 装配（见 [06 篇](06-资源系统.md)），`ContextImpl` 是持有并交付它的那一层。

### 例二：getSharedPreferences()——两跳缓存＋文件 IO

第一跳（`:615-643`）：名字→文件。查 `mSharedPrefsPaths` 缓存，未命中则 `getSharedPreferencesPath(name)` 拼出私有目录下的文件路径：

```java
            file = mSharedPrefsPaths.get(name);
            if (file == null) {
                file = getSharedPreferencesPath(name);
                mSharedPrefsPaths.put(name, file);
            }
```
*源码：`core/java/android/app/ContextImpl.java`:633-637*

第二跳（`:645-678`）：文件→全进程单例。查静态缓存 `sSharedPrefsCache`，未命中则真正创建实现对象：

```java
                sp = new SharedPreferencesImpl(file, mode);
                cache.put(file, sp);
```
*源码：`core/java/android/app/ContextImpl.java`:665-666*

包装层对应方法（`ContextWrapper.java`:240-242）仍然只有一行 `return mBase.getSharedPreferences(name, mode);`。**路径怎么拼、单例怎么保、解锁状态怎么查，全在 `ContextImpl`**（写盘与 ANR 链路见 [07 篇](07-存储机制.md)）。

### 例三：startActivity()——校验后跨进程

`ContextImpl.startActivity()`（`:1259` 起）先做两件包装层不可能做的事：

1. `warnIfCallingFromSystemProcess()`：系统进程冒用应用身份启动时告警。
2. 非 Activity 上下文未带 `FLAG_ACTIVITY_NEW_TASK` 时抛 `AndroidRuntimeException`（`:1266-1276`，按 targetSdk 分档兼容）。

校验通过后走向跨进程出口：

```text
ContextImpl.startActivity()                              :1259
→ mMainThread.getInstrumentation().execStartActivity()   :1278（mOuterContext 作首参标识调用者）
→ ActivityTaskManager.getService().startActivityAsUser() :1290（Binder 调用进 system_server）
```

`getSystemService()` 同理：入口在 `ContextImpl.java`:2428，先做错误用法审计（非 UI 上下文取 `WINDOW_SERVICE` 直接报错），再委托 `SystemServiceRegistry` 查 `mServiceCache`（见 [05 篇](05-系统服务注册表.md)）。

---

## 0.5 三层如何协作：装配与调用全景

**系统侧构造状态齐全的 `ContextImpl`，经一次性 `attachBaseContext` 注入组件的 `mBase`；此后应用调用沿包装链下行到实现体，系统侧逻辑则经 `mOuterContext` 反向识别调用者。**

```mermaid
flowchart LR
    subgraph SYS["系统侧 android.app 包（应用不可见）"]
        AT["ActivityThread / LoadedApk"] -->|"构造（状态齐全）"| CI["ContextImpl"]
    end
    subgraph APP["组件侧（应用代码）"]
        MA["MainActivity"] --> CTW["ContextThemeWrapper"] --> CW["ContextWrapper（mBase）"]
    end
    CI -->|"attachBaseContext 一次性注入"| CW
    CW -->|"getResources / startActivity 等转发"| CI
    CI -.->|"mOuterContext 反向识别调用者"| MA
```

两条硬约束：

1. **注入一次性**：`attachBaseContext()` 发现 `mBase != null` 即抛 `IllegalStateException("Base context already set")`（`ContextWrapper.java`:103-108），运行期不可替换。
2. **装配先于业务代码**：反射无参构造时 `mBase` 为 `null`，此刻调任何 Context 方法必 NPE——完整时序（`Instrumentation.newActivity` 的 `clazz.newInstance()`，`Instrumentation.java`:1464 → `performLaunchActivity` → `activity.attach(...)`）见 [01 篇 §1.3](01-ContextImpl创建.md)。

多层包装时，框架用 `ContextImpl.getImpl()`（`:408-415`）沿 `getBaseContext()` 迭代下钻到链底实现体；为什么不合并成一个大类、为什么组件不直接继承 `ContextImpl`，四条设计理由的完整论证见 [01 篇 §1.2](01-ContextImpl创建.md)。

**一句话收束：`Context` 是给应用看的承诺（零状态契约），`ContextImpl` 是藏在系统里的兑现（包级私有＋全部状态＋全部逻辑），`ContextWrapper` 是让组件接上兑现的插座（一个 `mBase`）。**

---

## 延伸阅读

- [01 篇：Context 类型体系与 ContextImpl 创建全流程](01-ContextImpl创建.md)——拆分四理由、进程启动到组件装配全链路。
- [03 篇：Context 与四大组件协作](03-四大组件协作.md)——`ReceiverRestrictedContext` 能力裁剪与各组件装配差异。
- [05 篇：Context 与系统服务 SystemServiceRegistry](05-系统服务注册表.md)——`mServiceCache` 与五档上下文类型。
- [09 篇：Context 内存泄漏本质与框架审计机制](09-内存泄漏原理.md)——`mOuterContext` 双向引用的泄漏放大链。