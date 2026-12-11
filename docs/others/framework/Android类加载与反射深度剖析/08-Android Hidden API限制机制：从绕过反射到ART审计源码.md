# 08. Android Hidden API 限制机制：从绕过反射到 ART 审计源码

> 在 [00 篇](../AndroidContext/00-ContextImpl包级私有实现与真实状态.md) 中我们提到：普通应用即使使用 `Class.forName("android.app.ContextImpl")` + `setAccessible(true)`，也往往在访问内部成员时被系统拦截。本篇从构建期注解标记、ART 运行时裁决源码、系统应用豁免条件，到历史“元反射绕过”及 Android 11+ 收紧演进，彻底讲透 Hidden API 审计机制。

---

## 8.1 是什么：为什么有了 `android.jar` 桩和 Java 访问控制，还要加 Hidden API 审计

1. **Java 访问控制的局限**：很多内部类（如 `ActivityThread`）或内部方法为了给同框架的其他系统包调用，在 AOSP 源码中不得不声明为 `public`（仅用 Javadoc `@hide` 隐藏，未进入 `android.jar`）。应用一旦通过反射或 JNI 获取它们，`setAccessible(true)` 就能直接绕过 Java 语言可见性。
2. **跨版本稳定性与安全边界**：为了防止三方 App 依赖内部实现细节导致系统升级后大面积崩溃（或越权获取系统隐私能力），Android 9（API 28）起在 ART 运行时层面正式落地 **Hidden API 限制（Non-SDK Interface Restrictions）**。

---

## 8.2 名单分档与构建期标记：`@hide` 与 `@UnsupportedAppUsage`

在 AOSP 构建系统生成系统 DEX（如 `framework.jar`）时，构建工具会扫描源码注解并把成员所属的名单级别编码写入 DEX 文件的 **`hiddenapi_class_data`** 区段，运行期由 ART 直接读取为 `ApiList`：

| 名单分类 | 源码标注特征 | 运行期裁决规则（以高 `targetSdkVersion` 为例） |
| --- | --- | --- |
| **SDK 公开接口** | 正常公开 API（无 `@hide`） | **无条件放行** |
| **Unsupported（灰名单）** | `@UnsupportedAppUsage` | 允许早期应用兼容；若标注了 `maxTargetSdk = Build.VERSION_CODES.P`（如 `ContextImpl.mSharedPrefsPaths`，`ContextImpl.java`:241-242），当应用 `targetSdkVersion` 高于该阈值时**拒绝访问** |
| **Blocked（黑名单）** | `@hide` 且未入灰名单 | **直接拒绝**，反射抛出 `NoSuchMethodException` / `NoSuchFieldException` 或 `IllegalAccessException`（链接解析抛出 `NoSuchFieldError` / `NoSuchMethodError`） |

---

## 8.3 ART 运行时审计源码：`ShouldDenyAccessToMemberImpl()`

无论应用代码是通过 **Java 反射**、**JNI（`GetMethodID` / `GetFieldID`）**，还是**字节码静态链接解析**访问系统成员，ART 都会统一进入 `art/runtime/hidden_api.cc`:572 的 **`ShouldDenyAccessToMemberImpl()`** 进行裁决：

```mermaid
flowchart LR
    Acc["反射 / JNI / 链接解析访问系统成员"] --> Pol{"HiddenApiEnforcementPolicy<br/>是否 kDisabled？"}
    Pol -- "是 (如平台签名)" --> Allow["直接放行"]
    Pol -- "否" --> Dom{"调用方是否属于平台 Domain？"}
    Dom -- "非平台调用平台成员" --> Ex{"是否匹配<br/>HiddenApiExemptions？"}
    Ex -- "命中豁免前缀" --> Allow
    Ex -- "未命中" --> Ver{"比对 maxTargetSdk<br/>与当前 App targetSdk"}
    Ver -- "超出允许版本" --> Deny["拒绝访问 + WarnAboutAccess + StrictMode"]
    Ver -- "在允许版本内" --> Allow
```

### 核心裁决源码解读（`art/runtime/hidden_api.cc`:572-626）

```cpp
// art/runtime/hidden_api.cc:572-615 (节选)
template<typename T>
bool ShouldDenyAccessToMemberImpl(T* member, ApiList api_list, AccessMethod access_method) {
  Runtime* runtime = Runtime::Current();
  CompatFramework& compatFramework = runtime->GetCompatFramework();
  EnforcementPolicy hiddenApiPolicy = runtime->GetHiddenApiEnforcementPolicy();

  MemberSignature member_signature(member);

  // 1. 优先检查豁免前缀列表（HiddenApiExemptions）；命中则直接打标 kAccPublicApi 并放行
  if (member_signature.DoesPrefixMatchAny(runtime->GetHiddenApiExemptions())) {
    MaybeUpdateAccessFlags(runtime, member, kAccPublicApi);
    return false;
  }

  // 2. 根据应用 targetSdkVersion 与 CompatFramework 变更开关，判定是否超过 maxTargetSdk
  bool deny_access = false;
  if (hiddenApiPolicy == EnforcementPolicy::kEnabled) {
    ...
    switch (api_list.GetMaxAllowedSdkVersion()) {
      case SdkVersion::kP:
        deny_access = compatFramework.IsChangeEnabled(kHideMaxtargetsdkPHiddenApis);
        break;
      case SdkVersion::kQ:
        deny_access = compatFramework.IsChangeEnabled(kHideMaxtargetsdkQHiddenApis);
        break;
      default:
        deny_access = IsSdkVersionSetAndMoreThan(runtime->GetTargetSdkVersion(),
                                                 api_list.GetMaxAllowedSdkVersion());
    }
  }
  // 3. 记录警告日志并通知 StrictMode.onNonSdkApiUsage()
  ...
  return deny_access;
}
```

**关键机制**：ART 不仅在运行时阻塞违规访问，还会通过 `StrictMode` 上报 `NonSdkApiUsedViolation`，方便开发者在测试期提前发现对非公开接口的依赖。

---

## 8.4 谁能合法豁免？系统安装与签名裁决源码

在设备安装或加载应用时，PackageManager 会调用 `AndroidPackageUtils.getHiddenApiEnforcementPolicy()`（`frameworks/base/services/core/java/com/android/server/pm/parsing/pkg/AndroidPackageUtils.java`:289-304）决定该进程的审计策略：

```java
// frameworks/base/services/core/java/com/android/server/pm/parsing/pkg/AndroidPackageUtils.java:289-304
public static int getHiddenApiEnforcementPolicy(AndroidPackage pkg,
        @NonNull PackageStateInternal pkgSetting) {
    boolean isAllowedToUseHiddenApis;
    if (pkg.isSignedWithPlatformKey()) {
        isAllowedToUseHiddenApis = true;
    } else if (pkg.isSystem() || pkgSetting.getTransientState().isUpdatedSystemApp()) {
        isAllowedToUseHiddenApis = pkg.isUsesNonSdkApi()
                || SystemConfig.getInstance().getHiddenApiWhitelistedApps().contains(
                pkg.getPackageName());
    } else {
        isAllowedToUseHiddenApis = false;
    }

    if (isAllowedToUseHiddenApis) {
        return ApplicationInfo.HIDDEN_API_ENFORCEMENT_DISABLED;
    }
    ...
}
```

1. **平台签名（Platform Key）**：直接返回 `HIDDEN_API_ENFORCEMENT_DISABLED`，完全关闭 ART Hidden API 检查；
2. **系统预置应用**：在 `AndroidManifest.xml` 中声明 `usesNonSdkApi`，或包名存在于系统 `SystemConfig` 白名单中，同样豁免；
3. **普通三方应用**：强制开启 `HIDDEN_API_ENFORCEMENT_ENABLED`，无签名豁免途径。

---

## 8.5 历史“元反射绕过”原理与 Android 11+ 收紧演进

在 Android 9–10 期间，社区曾流行用**双层反射（元反射 / Meta-Reflection）**调用 `VMRuntime.getRuntime().setHiddenApiExemptions(new String[]{"L"})` 来全局关闭进程内的 Hidden API 拦截（利用前文 `ShouldDenyAccessToMemberImpl()` 第 584 行只要前缀匹配 `"L"` 即全部放行的逻辑）：

1. **为什么早期有效**：直接通过 `Class.forName("dalvik.system.VMRuntime")` 反射会被 ART 拦截（因为调用栈帧来自应用包域）；但通过 `Class.class.getDeclaredMethod("getDeclaredMethod", ...)` 再次反射调用反射 API 本身时，**内层反射的调用栈帧落在系统 `BootClassLoader` 域（`java.lang.Class`）**，ART 误判为“系统类自己调用自己”，从而放行了 `setHiddenApiExemptions`。
2. **Android 11+ 的收紧与封堵**：谷歌在后续版本将 `Class.getDeclaredMethod` 等元反射关键路径也纳入 Hidden API 审计检查或追踪真实外部调用栈；同时 Google Play 严格审查非 SDK 接口绕过行为。
3. **现代合规演进**：在车载系统/系统 App 开发中，应通过正式的 `@SystemApi`、车机 `CarPropertyManager` 等公开系统服务接入，或使用平台签名；普通应用则应迁移至官方公开 Jetpack / SDK 替代接口（如使用 `WindowMetrics` 替代反射 `Display` 私有方法）。

---

## 8.6 面试高频追问

1. **Q：为什么我在应用里通过 `Class.forName("android.app.ActivityThread")` 能拿到 `Class` 对象，却在调用内部方法时抛出 `NoSuchMethodException`？**
   - **答**：ART 对 Hidden API 的审计粒度是**成员级（Method / Field）**而非类级加载。`Class.forName()` 能从 `BootClassLoader` 找到并加载 `ActivityThread` 类本身；但调用 `getDeclaredMethod()` 或 `invoke()` 时，ART 的 `ShouldDenyAccessToMemberImpl()` 会检查调用方域与目标成员的 `ApiList` 名单，命中黑名单或超出 `maxTargetSdk` 限制的成员会被直接过滤隐藏，对外表现就是抛出 `NoSuchMethodException`。
2. **Q：为什么系统应用或车机预置应用可以使用 `@hide` API，而普通 App 不行？**
   - **答**：`PackageManager` 在 `AndroidPackageUtils.getHiddenApiEnforcementPolicy()` 中根据应用签名和安装位置下发策略：具备平台签名（`isSignedWithPlatformKey()`）或在系统白名单内的系统应用，其进程的 `HiddenApiEnforcementPolicy` 被设为 `DISABLED`，ART 运行时直接跳过限制；普通三方应用强制开启限制。
3. **Q：作为应用开发者，如何定位自己的 App 或三方 SDK 是否误用了 Hidden API？**
   - **答**：可以在测试环境开启 `StrictMode.VmPolicy.Builder().detectNonSdkApiUsage()`，或使用官方 `veridex` 静态扫描工具检查 APK 字节码与反射调用链，并在 Logcat 中过滤 `Accessing hidden method/field` 告警。
