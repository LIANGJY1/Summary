# Context 与资源系统：`Resources`、`ResourcesManager` 与派生上下文

## 1. 是什么：资源访问的三层解耦架构

Android 应用的每一个 `Context` 都通过 `getResources()`、`getAssets()` 与 `getTheme()` 访问资源。为了兼顾**"不同页面独立配置/主题"**与**"重型 APK 资源索引全局复用"**，Framework 将资源系统拆解为三层：

```mermaid
flowchart LR
    C["ContextImpl / ContextThemeWrapper<br/>独立 Theme 与 mResources 引用"] --> R["Resources<br/>轻量 Java 门面 (可多实例)"]
    R --> RI["ResourcesImpl<br/>持有 Configuration + DisplayMetrics"]
    RI --> AM["AssetManager + ApkAssets<br/>Native C++ 层只读资源表 (跨实例共享)"]
    RM["ResourcesManager<br/>进程级单例 (WeakReference 缓存池)"] -. "按 ResourcesKey 复用" .-> RI
```

| 层级 | 核心类 | 内存开销与共享粒度 | 核心职责 |
|---|---|---|---|
| **上下文主题层** | `ContextThemeWrapper` (`mTheme`) | 每个 `Activity` / 主题包装器独享 | 维护独立的 `Resources.Theme`，并拦截 `LAYOUT_INFLATER_SERVICE` |
| **资源门面层** | `Resources` | 轻量级 Java 对象，按需创建 | 提供 `getString()` / `getDrawable()` API，通过 `ResourcesImpl` 委派实际加载 |
| **配置与资产层** | `ResourcesImpl` + `AssetManager` | 重型 Native 映射，由 `ResourcesManager` 按 `ResourcesKey` 复用 | 维护当前 `Configuration`、`DisplayMetrics` 与 APK 压缩包只读索引 |

---

## 2. 为什么这样设计

### 2.1 为什么把 `Resources` 和 `ResourcesImpl` 拆成两层

在分屏、多窗口、车载多屏或应用内局部切换语言/夜间模式时，同一个进程中可能同时存在多个不同配置（`dpi`、`locale`、`uiMode`、窗口尺寸）的 `Context`：
- 如果每次配置变化都重新打开 APK 解析 `resources.arsc`（即重建 `AssetManager`），不仅耗时而且会造成成倍的 Native 内存浪费。
- 拆分之后，**同一份 APK 路径与 Overlay 组合对应同一个 `ResourcesKey`**。`ResourcesManager` 将重型的 `ResourcesImpl` 与 `AssetManager` 缓存在全局映射中复用；上层的 `Resources` 仅是一个薄门面，且允许多个 `Resources` 实例指向同一个 `ResourcesImpl`，从而在配置刷新或热更新时可以整体替换 `ResourcesImpl` 指针而无需销毁业务持有的 `Resources` 引用。

### 2.2 为什么 `ResourcesManager` 用 `WeakReference<Resources>` 管理实例

`ResourcesManager` 是全局单例，进程生命周期内永不销毁：
- 如果它对所有创建过的 `Resources` 保持强引用，那么每次调用 `createConfigurationContext()` 或销毁 `Activity` 时，对应的 `Resources` 及其内部回调、加载器引用将永远无法释放。
- 因此 `ResourcesManager` 使用 `WeakReference<Resources>`（`core/java/android/app/ResourcesManager.java`:116-132）登记资源实例，并在全局配置变更（`applyConfigurationToResources()`）或 `Activity` 配置变更（`updateResourcesForActivity()`）时顺便清理已被 GC 回收的弱引用槽位。

### 2.3 为什么 `Activity` 继承 `ContextThemeWrapper` 而 `Service` 继承 `ContextWrapper`

`Service` 运行在后台，没有 UI 视图树，不需要解析 `Theme` 属性；而 `Activity` 需要加载 XML 布局、渲染 `View` 与弹窗，必须拥有独立的主题覆盖能力。将 `Theme` 隔离在 `ContextThemeWrapper` 中，既避免了非 UI 组件承担主题对象与 `LayoutInflater` 克隆的内存开销，又允许 `Activity` 在不污染 `Application` 全局主题的前提下调用 `setTheme()`。

---

## 3. 实现原理与核心源码

### 3.1 `ContextThemeWrapper` 的主题覆盖与 `LayoutInflater` 绑定

`ContextThemeWrapper` 通过懒加载构建独立的 `Resources.Theme`，并先以 `baseContext` 的主题打底，再强制叠加自身样式：

```java
// core/java/android/view/ContextThemeWrapper.java:201-216
public Resources.Theme getTheme() {
    if (mTheme != null) {
        return mTheme;
    }

    mThemeResource = Resources.selectDefaultTheme(mThemeResource,
            getApplicationInfo().targetSdkVersion);
    initializeTheme();

    return mTheme;
}
```

```java
// core/java/android/view/ContextThemeWrapper.java:255-265
private void initializeTheme() {
    final boolean first = mTheme == null;
    if (first) {
        mTheme = getResources().newTheme();
        final Resources.Theme theme = getBaseContext().getTheme();
        if (theme != null) {
            mTheme.setTo(theme);
        }
    }
    onApplyThemeResource(mTheme, mThemeResource, first);
}
```

更关键的是，`ContextThemeWrapper` 拦截了 `getSystemService(LAYOUT_INFLATER_SERVICE)`：

```java
// core/java/android/view/ContextThemeWrapper.java:221-232
@Override
public Object getSystemService(String name) {
    if (LAYOUT_INFLATER_SERVICE.equals(name)) {
        if (mInflater == null) {
            mInflater = LayoutInflater.from(getBaseContext()).cloneInContext(this);
        }
        return mInflater;
    }
    return getBaseContext().getSystemService(name);
}
```

**核心逻辑**：`LayoutInflater` 内部持有的 `mContext` 决定了 XML 中 `?attr` 主题属性（如 colorPrimary）的解析来源。`cloneInContext(this)` 将 `LayoutInflater` 的上下文替换为当前的 `ContextThemeWrapper`，从而使当前 `Activity` 或局部包装类的主题真正生效。

### 3.2 `ResourcesManager` 的全局缓存与动态更新

`ResourcesManager`（`core/java/android/app/ResourcesManager.java`:316-323）是进程级单例，内部维护两类核心索引：
1. **进程级资源池**：以 `ResourcesKey`（包含 `mResDir`、Split APK、Overlay 路径、`mDisplayId`、`mOverrideConfiguration` 等）为键缓存 `WeakReference<ResourcesImpl>`，命中相同配置时直接复用 `ResourcesImpl`。
2. **Activity 级资源分组**：通过 `mActivityResourceReferences`（以 `IBinder activityToken` 为键）记录每个 `Activity` 关联的所有 `Resources` 弱引用。当 `Activity` 在多窗口间拖拽或屏幕旋转时，系统触发 `updateResourcesForActivity(activityToken, overrideConfig, displayId)`（`core/java/android/app/ResourcesManager.java`:1284-1335），精准重算该 `Activity` 及其派生 `Resources` 的配置，而不影响其他组件。

系统级静态资源（如 `android.R.*` 框架默认资源）则由 `Resources.getSystem()`（`core/java/android/content/res/Resources.java`:265-274）返回全局只读实例 `mSystem`，仅包含系统框架资源，无法解析应用自身包内的资源 ID。

### 3.3 四种派生 `Context` 的语义与差异

`ContextImpl` 提供了四种创建派生上下文的方法，各自拥有明确的边界与生命周期约束：

| 创建方法 | 源码锚点 | `mContextType` | 是否随全局配置自动更新 | 核心用途与约束 |
|---|---|---|---|---|
| `createConfigurationContext(config)` | `ContextImpl.java`:3019-3047 | 继承调用方（若由 DisplayContext 派生则保留 Display 校准） | **否**（独立覆写 `overrideConfiguration`） | 应用内局部切换语言、字号或固定横竖屏资源读取 |
| `createDisplayContext(display)` | `ContextImpl.java`:3052-3086 | `CONTEXT_TYPE_DISPLAY_CONTEXT`（非 UI） | **否**（`mIsConfigurationBasedContext = false`） | 针对副屏/车载多屏加载对应 `DisplayMetrics` 资源；**不能用于弹窗** |
| `createWindowContext(type, options)` | `ContextImpl.java`:3092-3101 | `CONTEXT_TYPE_WINDOW_CONTEXT`（**UI Context**） | **是**（注册窗口令牌监听，随窗口边界变化） | Android 11+ 在 `Service` 中安全获取 `WindowManager` 弹窗；用完建议销毁或绑定生命周期 |
| `createPackageContext(pkg, flags)` | `ContextImpl.java`:2940-2973 | `CONTEXT_TYPE_NON_UI` | 取决于基础配置 | 跨包加载其他已安装应用的资源或类（如插件化/系统设置读三方图标） |

```java
// core/java/android/app/ContextImpl.java:3057-3085 (createDisplayContext 关键状态设置)
context.setResources(createResources(mToken, mPackageInfo, mSplitName, displayId,
        overrideConfig, display.getDisplayAdjustments().getCompatibilityInfo(),
        mResources.getLoaders()));
context.mDisplay = display;
context.mContextType = mContextType == CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
        ? CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI : CONTEXT_TYPE_DISPLAY_CONTEXT;
context.mForceDisplayOverrideInResources = true;
context.mIsConfigurationBasedContext = false;
```

特别注意：`WindowContext` 内部向系统窗口管理器注册了 `WindowTokenClient` 监听以实时接收配置与边界变化，因此不再使用时必须释放引用，避免长期滞留服务端回调。

---

## 4. 有什么用、常见陷阱与面试追问

### 4.1 常见工程陷阱

1. **用 `ApplicationContext.getResources()` 读取横竖屏或暗黑模式适配值**：`Activity` 可能处于分屏模式或覆盖了局部 `uiMode` / `smallestScreenWidthDp`，此时 `Application` 的 `Resources` 仅反映全局配置，会导致尺寸或颜色判断与当前页面实际布局不一致。**原则**：UI 相关的 dp 与 sp 换算、主题色与屏幕尺寸读取必须使用 `Activity` 或 `WindowContext`。
2. **`Resources.getSystem()` 误区**：`Resources.getSystem()` 只能读取系统框架资源（如状态栏高度 `status_bar_height`），传入应用自身的 `R.string.*` 会直接抛出 `Resources.NotFoundException`。
3. **`ContextThemeWrapper` 套壳后忘记通过 `getSystemService(LAYOUT_INFLATER_SERVICE)` 获取 Inflater**：在自定义弹窗或局部换肤时，如果用 `new ContextThemeWrapper(context, R.style.MyTheme)` 包裹后，仍使用旧 `Activity` 的 `LayoutInflater` 加载布局，新主题将完全不生效。必须调用 `LayoutInflater.from(wrappedContext)`。

### 4.2 面试高频追问

1. **Q：为什么用 `Application` 的 `Context` 加载布局（`LayoutInflater.from(app)`）会丢失主题样式？**
   - **答**：`Application` 继承自 `ContextWrapper` 而非 `ContextThemeWrapper`，没有独立的 `mTheme` 覆写流程，也未覆写 `getSystemService(LAYOUT_INFLATER_SERVICE)`。使用 `Application` 构造的 `LayoutInflater` 在解析 XML 中的 `?attr` 主题属性时，使用的是系统默认基础主题而非 `Activity` 在 `AndroidManifest.xml` 或 `setTheme()` 中指定的主题，导致样式错乱或 AppCompat 组件校验异常。
2. **Q：`createDisplayContext` 和 `createWindowContext` 都能绑定屏幕，为什么在 `Service` 里弹窗必须用 `createWindowContext`？**
   - **答**：`createDisplayContext` 仅将 `Resources` 的 `DisplayMetrics` 校准到指定屏幕，其 `mContextType` 是 `CONTEXT_TYPE_DISPLAY_CONTEXT`（`isUiContext()` 返回 `false`），没有向 `WindowManagerService` 申请窗口令牌，也无法感知分屏/自由窗口下的真实区域变化；而 `createWindowContext`（API 30+）会创建 `WindowTokenClient` 并向服务端注册窗口区域监听，`isUiContext()` 返回 `true`，既能合法获取 `WindowManager` 添加悬浮窗，也能实时接收窗口配置变更。
3. **Q：Android 如何在不重启进程的情况下，支持多个 `Activity` 拥有不同的语言或夜间模式？**
   - **答**：依托 `Resources` 与 `ResourcesImpl` 的分离以及 `ResourcesManager` 的 `ResourcesKey` 机制。每个 `Activity` 可以通过 `applyOverrideConfiguration()` 或 `AppCompatDelegate` 生成带有独立 `overrideConfiguration` 的 `ResourcesKey`，`ResourcesManager` 为其匹配或新建对应的 `ResourcesImpl`，而底层的 `ApkAssets` / `AssetManager` 只读资源表仍在进程内共享，避免重复加载 APK。
