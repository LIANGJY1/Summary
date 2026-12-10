# Context 与资源系统

# 1. 三层资源架构

## 1.1 Resources、ResourcesImpl、AssetManager

资源系统由三层对象构成，轻重分离：

- Resources：轻量包装器，每个 Context 各持一份，持有 mResourcesImpl 引用，对外提供 getString、getDrawable、getDimension 等取值 API。
- ResourcesImpl：重量级实现，持有 AssetManager、DisplayMetrics、Configuration，负责实际的资源解析与缓存。多个 Resources 可共享同一个 ResourcesImpl。
- AssetManager：native 层 APK 资产加载器，持有已打开的 APK 文件句柄与资源表，提供按 ID 取原始值的能力。

Resources 的类声明：

```java
public class Resources {
```

`core/java/android/content/res/Resources.java`:140。

ResourcesImpl 的核心字段：

```java
@UnsupportedAppUsage
final AssetManager mAssets;
private final DisplayMetrics mMetrics = new DisplayMetrics();
private final DisplayAdjustments mDisplayAdjustments;
...
@UnsupportedAppUsage(maxTargetSdk = Build.VERSION_CODES.R, trackingBug = 170729553)
private final Configuration mConfiguration = new Configuration();
```

`core/java/android/content/res/ResourcesImpl.java`:163-171。

mAssets：AssetManager，APK 资产的唯一持有者。mMetrics：显示度量（密度、宽高像素）。mConfiguration：当前配置（语言、屏幕尺寸、方向等）。资源取值时按 mConfiguration 选择匹配的资源限定符（如 values-zh、drawable-xhdpi），按 mMetrics 做密度换算。

Resources 到 AssetManager 的委托：

```java
public final AssetManager getAssets() {
    return mResourcesImpl.getAssets();
}
```

`core/java/android/content/res/Resources.java`:2863-2865。

final 禁止子类覆写。ContextImpl 的 getAssets 再委托给 Resources：

```java
@Override
public AssetManager getAssets() {
    return getResources().getAssets();
}
```

`core/java/android/app/ContextImpl.java`:420-422。

完整链：Context.getAssets → ContextImpl.getResources().getAssets() → Resources.mResourcesImpl.getAssets() → AssetManager。

## 1.2 为什么轻重分离

ResourcesImpl 是重量级对象：打开 APK、解析资源表、缓存 Drawable 与 XML 块，创建成本高。若每个 Context 各造一份，同一应用的 Application、多个 Activity、多个 Service 会重复加载同一套 APK，内存与启动时间都不可接受。

轻重分离后：ResourcesImpl 按 ResourcesKey（APK 路径 + overlay + 配置 + 兼容性信息）缓存于 ResourcesManager，相同参数组合共享同一份；Resources 是轻量门面对象，各 Context 各持一份但指向共享的 impl。配置变化时只需更新 impl，所有指向它的 Resources 自动看到新值。

## 1.3 Resources.getSystem：系统资源

```java
public static Resources getSystem() {
    synchronized (sSync) {
        Resources ret = mSystem;
        if (ret == null) {
            ret = new Resources();
            mSystem = ret;
        }
        return ret;
    }
}
```

`core/java/android/content/res/Resources.java`:265-274。

进程级唯一系统资源实例，加载 framework-res.apk。系统上下文（createSystemContext）与系统包 LoadedApk 用它。应用代码不应使用：它不随应用配置变化，取到的值可能与当前屏幕密度、语言不匹配。

# 2. ResourcesManager：全局单例与缓存池

## 2.1 单例

```java
public static ResourcesManager getInstance() {
    synchronized (ResourcesManager.class) {
        if (sResourcesManager == null) {
            sResourcesManager = new ResourcesManager();
        }
        return sResourcesManager;
    }
}
```

`core/java/android/app/ResourcesManager.java`:316-323。

锁内懒建，全进程一份。ActivityThread 构造时取它（`core/java/android/app/ActivityThread.java`:3010-3012），ContextImpl 构造时也取它（`core/java/android/app/ContextImpl.java`:3637）。

## 2.2 缓存池

```java
/**
 * A mapping of ResourceImpls and their configurations. These are heavy weight objects
 * which should be reused as much as possible.
 */
@UnsupportedAppUsage
private final ArrayMap<ResourcesKey, WeakReference<ResourcesImpl>> mResourceImpls =
        new ArrayMap<>();

/**
 * A list of Resource references that can be reused.
 */
@UnsupportedAppUsage
private final ArrayList<WeakReference<Resources>> mResourceReferences = new ArrayList<>();
private final ReferenceQueue<Resources> mResourcesReferencesQueue = new ReferenceQueue<>();
```

`core/java/android/app/ResourcesManager.java`:116-132。

mResourceImpls：ResourcesKey → 弱引用 ResourcesImpl。注释 These are heavy weight objects which should be reused as much as possible：重量级对象尽量复用。弱引用意味着 impl 的生死由使用它的 Resources 决定：无强引用时 GC 可回收，管理器不阻止回收。mResourceReferences：弱引用 Resources 列表，供配置变化时遍历通知。

## 2.3 getResources：键构造与分支

```java
public Resources getResources(
        @Nullable IBinder activityToken,
        @Nullable String resDir,
        @Nullable String[] splitResDirs,
        @Nullable String[] legacyOverlayDirs,
        @Nullable String[] overlayPaths,
        @Nullable String[] libDirs,
        @Nullable Integer overrideDisplayId,
        @Nullable Configuration overrideConfig,
        @NonNull CompatibilityInfo compatInfo,
        @Nullable ClassLoader classLoader,
        @Nullable List<ResourcesLoader> loaders) {
    try {
        Trace.traceBegin(Trace.TRACE_TAG_RESOURCES, "ResourcesManager#getResources");
        final ResourcesKey key = new ResourcesKey(
                resDir,
                splitResDirs,
                combinedOverlayPaths(legacyOverlayDirs, overlayPaths),
                libDirs,
                overrideDisplayId != null ? overrideDisplayId : INVALID_DISPLAY,
                overrideConfig,
                compatInfo,
                loaders == null ? null : loaders.toArray(new ResourcesLoader[0]));
        classLoader = classLoader != null ? classLoader : ClassLoader.getSystemClassLoader();

        // Preload the ApkAssets required by the key to prevent performing heavy I/O while the
        // ResourcesManager lock is held.
        final ApkAssetsSupplier assetsSupplier = createApkAssetsSupplierNotLocked(key);

        if (overrideDisplayId != null) {
            rebaseKeyForDisplay(key, overrideDisplayId);
        }

        Resources resources;
        if (activityToken != null) {
            Configuration initialOverrideConfig = new Configuration(key.mOverrideConfiguration);
            rebaseKeyForActivity(activityToken, key, overrideDisplayId != null);
            resources = createResourcesForActivity(activityToken, key, initialOverrideConfig,
                    overrideDisplayId, classLoader, assetsSupplier);
        } else {
            resources = createResources(key, classLoader, assetsSupplier);
        }
        return resources;
    } finally {
        Trace.traceEnd(Trace.TRACE_TAG_RESOURCES);
    }
}
```

`core/java/android/app/ResourcesManager.java`:1221-1267。

ResourcesKey 由 APK 路径、split 路径、overlay 路径、共享库、displayId、覆写配置、兼容性信息、ResourcesLoader 构成，是缓存池的键。createApkAssetsSupplierNotLocked 在锁外预加载 ApkAssets：注释说明原因，防止持锁期间做重 I/O 阻塞其他线程。activityToken 非 null 走 Activity 分支（rebaseKeyForActivity 把键叠到 Activity 基准配置上），null 走普通分支。

## 2.4 createBaseTokenResources：Activity 基础资源

```java
public @Nullable Resources createBaseTokenResources(@NonNull IBinder token,
        @Nullable String resDir,
        @Nullable String[] splitResDirs,
        @Nullable String[] legacyOverlayDirs,
        @Nullable String[] overlayPaths,
        @Nullable String[] libDirs,
        int displayId,
        @Nullable Configuration overrideConfig,
        @NonNull CompatibilityInfo compatInfo,
        @Nullable ClassLoader classLoader,
        @Nullable List<ResourcesLoader> loaders) {
    try {
        ...
        final ResourcesKey key = new ResourcesKey(...);
        ...
        synchronized (mLock) {
            // Force the creation of an ActivityResourcesStruct.
            getOrCreateActivityResourcesStructLocked(token);
        }

        // Update any existing Activity Resources references.
        updateResourcesForActivity(token, overrideConfig, displayId);

        synchronized (mLock) {
            Resources resources = findResourcesForActivityLocked(token, key,
                    classLoader);
            if (resources != null) {
                return resources;
            }
        }

        // Now request an actual Resources object.
        return createResourcesForActivity(token, key,
                /* initialOverrideConfig */ Configuration.EMPTY, /* overrideDisplayId */ null,
                classLoader, /* apkSupplier */ null);
    } finally {
        ...
    }
}
```

`core/java/android/app/ResourcesManager.java`:942-995。

getOrCreateActivityResourcesStructLocked 按令牌创建 ActivityResources 结构，记录该 Activity 的基准覆写配置与 displayId。updateResourcesForActivity 更新已有 Resources 引用。findResourcesForActivityLocked 查缓存，命中直接返回。未命中则 createResourcesForActivity 新建。Activity 的所有配置派生上下文（createConfigurationContext）都基于这份基础资源重建。

# 3. ContextImpl 的资源装配

## 3.1 createResources 辅助方法

```java
private static Resources createResources(IBinder activityToken, LoadedApk pi, String splitName,
        @Nullable Integer overrideDisplayId, Configuration overrideConfig,
        CompatibilityInfo compatInfo, List<ResourcesLoader> resourcesLoader) {
    final String[] splitResDirs;
    final ClassLoader classLoader;
    try {
        splitResDirs = pi.getSplitPaths(splitName);
        classLoader = pi.getSplitClassLoader(splitName);
    } catch (NameNotFoundException e) {
        throw new RuntimeException(e);
    }
    return ResourcesManager.getInstance().getResources(activityToken,
            pi.getResDir(),
            splitResDirs,
            pi.getOverlayDirs(),
            pi.getOverlayPaths(),
            pi.getApplicationInfo().sharedLibraryFiles,
            overrideDisplayId,
            overrideConfig,
            compatInfo,
            classLoader,
            resourcesLoader);
}
```

`core/java/android/app/ContextImpl.java`:2875-2897。

从 LoadedApk 取全部路径参数，委托 ResourcesManager.getResources。派生上下文工厂（createPackageContext、createConfigurationContext 等）都经它。

## 3.2 两种装配路径

应用上下文（createAppContext）：资源取 packageInfo.getResources()（LoadedApk 懒创建，见 01 篇 3.3 节），activityToken 为 null，走普通分支。同包所有应用级 Context 共享同一份 Resources（LoadedApk 缓存）。

Activity 上下文（createActivityContext）：资源取 resourcesManager.createBaseTokenResources(activityToken, ...)，按令牌关联，走 Activity 分支。每个 Activity 各一份基础 Resources，配置变化时按令牌独立更新。

## 3.3 setResources

```java
void setResources(Resources r) {
    if (r instanceof CompatResources) {
        ((CompatResources) r).setContext(this);
    }
    mResources = r;
}
```

`core/java/android/app/ContextImpl.java`:3688-3693。

CompatResources 是兼容包装器，需要反向持有 Context。普通 Resources 直接赋值。

# 4. 主题装配

## 4.1 ContextImpl 的主题

```java
@Override
public void setTheme(int resId) {
    synchronized (mSync) {
        if (mThemeResource != resId) {
            mThemeResource = resId;
            initializeTheme();
        }
    }
}
...
@Override
public Resources.Theme getTheme() {
    synchronized (mSync) {
        if (mTheme != null) {
            return mTheme;
        }

        mThemeResource = Resources.selectDefaultTheme(mThemeResource,
                getOuterContext().getApplicationInfo().targetSdkVersion);
        initializeTheme();

        return mTheme;
    }
}

private void initializeTheme() {
    if (mTheme == null) {
        mTheme = mResources.newTheme();
    }
    mTheme.applyStyle(mThemeResource, true);
}
```

`core/java/android/app/ContextImpl.java`:480-487、500-512、516-521。

setTheme 值变化才重建，mSync 锁内成对更新 mThemeResource 与 mTheme。getTheme 懒初始化：首次索取时 selectDefaultTheme 按 targetSdk 选默认主题（未显式设置时），然后 initializeTheme。initializeTheme：mTheme 为 null 则 newTheme，applyStyle(mThemeResource, true) 强制叠加样式。force=true 意味着换肤重入时旧属性被新样式覆盖。

## 4.2 ContextThemeWrapper 的主题隔离

Activity 继承 ContextThemeWrapper，主题行为与 ContextImpl 不同：

```java
@Override
public Resources.Theme getTheme() {
    if (mTheme != null) {
        return mTheme;
    }

    mThemeResource = Resources.selectDefaultTheme(mThemeResource,
            getApplicationInfo().targetSdkVersion);
    initializeTheme();

    return mTheme;
}
...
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

protected void onApplyThemeResource(Resources.Theme theme, int resId, boolean first) {
    theme.applyStyle(resId, true);
}
```

`core/java/android/view/ContextThemeWrapper.java`:201-216、255-265、247-249。

首次初始化时先 newTheme，再 getBaseContext().getTheme() 取 base 主题并 setTo 复制为底，最后 onApplyThemeResource 把自己的样式叠加上去。所以 ContextThemeWrapper 的主题 = base 主题打底 + 自己的样式覆盖，未覆盖的属性保持 base 值。ContextImpl 的 initializeTheme 没有 setTo 步骤，直接从空主题开始。

这个差异的实际意义：Activity 的主题继承 Application 的主题（base 链），再叠加清单声明的 Activity 主题。Dialog 用 ContextThemeWrapper 包 Activity 时，Dialog 主题继承 Activity 主题再叠加 Dialog 样式。

## 4.3 LayoutInflater 的主题来源

ContextThemeWrapper 覆写 getSystemService 拦截 LAYOUT_INFLATER_SERVICE：

```java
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

`core/java/android/view/ContextThemeWrapper.java`:221-232。

LayoutInflater.from(getBaseContext()) 取 base 的 inflater，cloneInContext(this) 克隆并换成本 wrapper。此后 inflate 的 View 解析 ?attr 属性时用本 wrapper 的主题，而非 base 的。这就是为什么 new ContextThemeWrapper(activity, R.style.MyDialogTheme) 后 LayoutInflater.from(themedContext) inflate 的布局能拿到 Dialog 主题：inflater 的 context 已换成 themedContext。

绕过这里拿 inflater（例如直接用 activity.getSystemService 而非 themedContext 的）是样式没生效类 bug 的常见根源。

# 5. 配置变化传导

## 5.1 applyConfigurationToResources

全局配置变化（转屏、语言切换、密度变化）由 ActivityThread 收到后调 ResourcesManager.applyConfigurationToResources：

```java
public final boolean applyConfigurationToResources(@NonNull Configuration config,
        @Nullable CompatibilityInfo compat) {
    synchronized (mLock) {
        try {
            ...
            if (!mResConfiguration.isOtherSeqNewer(config) && compat == null) {
                ...
                return false;
            }

            int changes = mResConfiguration.updateFrom(config);
            ...
            final DisplayMetrics displayMetrics = getDisplayMetrics(config);
            Resources.updateSystemConfiguration(config, displayMetrics, compat);

            ApplicationPackageManager.configurationChanged();

            Configuration tmpConfig = new Configuration();

            for (int i = mResourceImpls.size() - 1; i >= 0; i--) {
                ResourcesKey key = mResourceImpls.keyAt(i);
                WeakReference<ResourcesImpl> weakImplRef = mResourceImpls.valueAt(i);
                ResourcesImpl r = weakImplRef != null ? weakImplRef.get() : null;
                if (r != null) {
                    applyConfigurationToResourcesLocked(config, compat, tmpConfig, key, r);
                } else {
                    mResourceImpls.removeAt(i);
                }
            }

            return changes != 0;
        } finally {
            ...
        }
    }
}
```

`core/java/android/app/ResourcesManager.java`:1477-1531。

seq 检查：新配置的序列号不比当前新则跳过，防乱序。updateFrom 合并新配置，返回变化位掩码。遍历 mResourceImpls 全部缓存条目：弱引用存活则调 applyConfigurationToResourcesLocked 更新，已回收则 removeAt 惰性清除。这就是弱引用缓存的淘汰策略：不需要显式 LRU，GC 回收后遍历清除。

## 5.2 单 impl 的配置灌注

```java
private void applyConfigurationToResourcesLocked(@NonNull Configuration config,
        @Nullable CompatibilityInfo compat, Configuration tmpConfig,
        ResourcesKey key, ResourcesImpl resourcesImpl) {
    ...
    tmpConfig.setTo(config);
    if (key.hasOverrideConfiguration()) {
        tmpConfig.updateFrom(key.mOverrideConfiguration);
    }
    ...
    resourcesImpl.updateConfiguration(tmpConfig, dm, compat);
}
```

`core/java/android/app/ResourcesManager.java`:1535-1560。

全局配置叠 key 的覆写配置得 tmpConfig，再调 impl.updateConfiguration 原地更新。impl 对象不换，内部配置与度量刷新，所有指向它的 Resources 自动看到新值。

## 5.3 Activity 级配置变化

分屏尺寸变化、Activity 移屏等场景走 updateResourcesForActivity：

```java
public void updateResourcesForActivity(@NonNull IBinder activityToken,
        @Nullable Configuration overrideConfig, int displayId) {
    ...
    synchronized (mLock) {
        final ActivityResources activityResources =
                getOrCreateActivityResourcesStructLocked(activityToken);

        boolean movedToDifferentDisplay = activityResources.overrideDisplayId != displayId;
        if (Objects.equals(activityResources.overrideConfig, overrideConfig)
                && !movedToDifferentDisplay) {
            // They are the same and no change of display id, no work to do.
            return;
        }
        ...
        // Rebase each Resources associated with this Activity.
        ...
    }
}
```

`core/java/android/app/ResourcesManager.java`:1284-1335。

按令牌找到该 Activity 的全部 Resources，按新覆写配置推导新 ResourcesKey，findOrCreate 新 impl，与当前 impl 不同才 setImpl 原地换绑。Activity 持有的 Resources 引用始终不变，变的只是内部 impl，View 层无感。

# 6. 派生上下文族

## 6.1 createConfigurationContext

```java
@Override
public Context createConfigurationContext(Configuration overrideConfiguration) {
    if (overrideConfiguration == null) {
        throw new IllegalArgumentException("overrideConfiguration must not be null");
    }
    ...
    ContextImpl context = new ContextImpl(this, mMainThread, mPackageInfo, mParams,
            mAttributionSource.getAttributionTag(),
            mAttributionSource.getNext(),
            mSplitName, mToken, mUser, mFlags, mClassLoader, null);
    context.mIsConfigurationBasedContext = true;

    final int displayId = getDisplayId();
    final Integer overrideDisplayId = mForceDisplayOverrideInResources
            ? displayId : null;
    context.setResources(createResources(mToken, mPackageInfo, mSplitName, overrideDisplayId,
            overrideConfiguration, getDisplayAdjustments(displayId).getCompatibilityInfo(),
            mResources.getLoaders()));
    return context;
}
```

`core/java/android/app/ContextImpl.java`:3019-3047。

container 传 this：继承当前上下文的全部基础字段。mIsConfigurationBasedContext = true：标记为配置上下文。资源带覆写配置创建，此后不再随全局配置变化（覆写配置固定了语言、密度等维度）。典型用途：用指定语言取资源（如应用内语言切换不影响系统语言）。

## 6.2 createDisplayContext

```java
@Override
public Context createDisplayContext(Display display) {
    if (display == null) {
        throw new IllegalArgumentException("display must not be null");
    }

    ContextImpl context = new ContextImpl(this, mMainThread, mPackageInfo, mParams,
            ...);

    final int displayId = display.getDisplayId();

    // Ensure the resources display metrics are adjusted to match the provided display.
    Configuration overrideConfig = new Configuration();
    overrideConfig.setTo(display.getDisplayAdjustments().getConfiguration(),
            ActivityInfo.CONFIG_WINDOW_CONFIGURATION, 1);

    context.setResources(createResources(mToken, mPackageInfo, mSplitName, displayId,
            overrideConfig, display.getDisplayAdjustments().getCompatibilityInfo(),
            mResources.getLoaders()));
    context.mDisplay = display;
    // Inherit context type if the container is from System or System UI context to bypass
    // UI context check.
    context.mContextType = mContextType == CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI
            ? CONTEXT_TYPE_SYSTEM_OR_SYSTEM_UI : CONTEXT_TYPE_DISPLAY_CONTEXT;
    // Display contexts and any context derived from a display context should always override
    // the display that would otherwise be inherited from mToken (or the global configuration if
    // mToken is null).
    context.mForceDisplayOverrideInResources = true;
    // The configuration is overridden by display adjustments' configuration and won't receive
    // configuration changes. This context won't be regarded as having the proper configuration
    // anymore.
    context.mIsConfigurationBasedContext = false;
    return context;
}
```

`core/java/android/app/ContextImpl.java`:3052-3086。

资源按指定 Display 的度量校准。mContextType 降为 DISPLAY_CONTEXT（系统上下文派生除外）：不算 UI 上下文（isUiContext 返回 false），因为配置被覆写后不再随屏幕变化更新。mForceDisplayOverrideInResources = true：后续派生始终强制按此 Display 校准。mIsConfigurationBasedContext = false：不算配置上下文。典型用途：向副屏投放内容（车机多屏、Presentation）。

## 6.3 createWindowContext

```java
@NonNull
@Override
public WindowContext createWindowContext(@WindowType int type,
        @Nullable Bundle options) {
    if (getDisplay() == null) {
        throw new UnsupportedOperationException("Please call this API with context associated"
                + " with a display instance, such as Activity or context created via"
                + " Context#createDisplayContext(Display), or try to invoke"
                + " Context#createWindowContext(Display, int, Bundle)");
    }
    return createWindowContextInternal(getDisplay(), type, options);
}
```

`core/java/android/app/ContextImpl.java`:3092-3101。

要求上下文已关联 Display，否则抛 UnsupportedOperationException 并给出正确做法。WindowContext 类型为 WINDOW_CONTEXT，算 UI 上下文，可获取 WindowManager 并添加指定类型的窗口。典型用途：Service 里添加悬浮窗（配合 SYSTEM_ALERT_WINDOW 权限）。

## 6.4 createPackageContext

```java
@Override
public Context createPackageContextAsUser(String packageName, int flags, UserHandle user)
        throws NameNotFoundException {
    if (packageName.equals("system") || packageName.equals("android")) {
        // The system resources are loaded in every application, so we can safely copy
        // the context without reloading Resources.
        return new ContextImpl(this, mMainThread, mPackageInfo, mParams,
                ...);
    }

    LoadedApk pi = mMainThread.getPackageInfo(packageName, mResources.getCompatibilityInfo(),
            flags | CONTEXT_REGISTER_PACKAGE, user.getIdentifier());
    if (pi != null) {
        ContextImpl c = new ContextImpl(this, mMainThread, pi, mParams,
                ...);
        ...
        c.setResources(createResources(mToken, pi, null, overrideDisplayId, null,
                getDisplayAdjustments(displayId).getCompatibilityInfo(), null));
        if (c.mResources != null) {
            return c;
        }
    }

    // Should be a better exception.
    throw new PackageManager.NameNotFoundException(
            "Application package " + packageName + " not found");
}
```

`core/java/android/app/ContextImpl.java`:2940-2973。

系统包（android/system）直接克隆当前上下文共享资源，因为系统资源每个进程都已加载。其余包经 getPackageInfo 取目标包的 LoadedApk（可能触发跨进程查 PMS），新建 ContextImpl 并配目标包的资源。CONTEXT_INCLUDE_CODE 标志允许加载目标包的代码（getClassLoader 返回目标包的加载器）。典型用途：访问其他应用的资源（如插件化、动态加载）。

## 6.5 派生族对比

| 工厂 | 资源变化 | 上下文类型 | 随全局配置变化 | 典型用途 |
| --- | --- | --- | --- | --- |
| createConfigurationContext | 覆写配置 | 继承容器 | 否（覆写固定） | 应用内语言切换 |
| createDisplayContext | 按 Display 校准 | DISPLAY_CONTEXT | 否 | 副屏投放 |
| createWindowContext | 按 Display 校准 | WINDOW_CONTEXT | 是 | Service 悬浮窗 |
| createPackageContext | 目标包资源 | 继承容器 | 是 | 跨包资源访问 |

# 7. 实战问题

## 7.1 为什么不应静态缓存 Resources

Resources 的配置随全局变化更新（第 5 节），但 createConfigurationContext 派生的 Resources 配置固定。静态缓存 Activity 的 Resources 本身不会泄漏（Resources 不持 Activity 引用），但若缓存的是 Context 则构成泄漏（见 09 篇）。正确做法：每次用时从当前 Context 取 getResources，不跨配置变化缓存取值结果（如 getString 的返回字符串在语言切换后陈旧）。

## 7.2 Dialog 为什么用 Activity 而非 Application 作 Context

Dialog 需要窗口令牌与主题。Application 上下文无令牌（NON_UI），WindowManager 无法正确放置窗口；主题也不对（Application 主题是应用级，Dialog 需要对话框主题）。用 Activity 作 Context 并包 ContextThemeWrapper 换对话框主题，是标准做法。

## 7.3 getIdentifier 为什么不推荐

Resources.getIdentifier 按名字查资源 ID，需要遍历资源表字符串匹配，性能远低于编译期常量 R.xxx。且混淆后资源名可能变化，运行时查名不可靠。仅在动态加载外部资源（无编译期 R 类）时使用。

## 7.4 派生 Context 与 `ResourcesManager` 弱引用缓存机制

```mermaid
flowchart LR
    RM["ResourcesManager (进程单例)"] -->|"WeakReference<Resources>"| Res["Resources (轻量门面)"]
    Res -->|"mResourcesImpl"| Impl["ResourcesImpl (按 ResourcesKey 共享)"]
    WinCtx["createWindowContext()"] -.->|"无组件生命周期, 释放时须显式调用 destroy()"| Clean["清理 WindowTokenClient 与注册表项"]
```

`ResourcesManager` 在全局池中采用 `WeakReference<Resources>` 缓存资源实例，避免 `Activity` 销毁后因全局引用无法回收（详见 [09 篇 4.3 节](09-Context内存泄漏本质与框架审计机制.md)）；若应用层以静态字段强引用 `activity.getResources()` 或派生出的 `ContextThemeWrapper`，其底层引用链仍会阻止宿主 `Activity` 回收。此外，`createWindowContext()` 关联 `WindowTokenClient` 且不具备组件生命周期，释放悬浮窗时必须显式调用 `destroy()` 清理其注册项（[09b 篇第 11 节](09b-高频与现代Context泄漏全景解剖.md)）。

# 8. 本篇小结

资源系统三层架构：Resources 轻量门面对象每 Context 一份，ResourcesImpl 重量级按 ResourcesKey 缓存于 ResourcesManager 弱引用池，AssetManager 持 APK 句柄。ContextImpl 经 createResources 辅助方法委托 ResourcesManager.getResources 装配资源，应用上下文走普通分支共享 LoadedApk 资源，Activity 上下文走令牌分支独立基础资源。主题在 ContextImpl 与 ContextThemeWrapper 各有装配逻辑，后者以 base 主题打底再叠加自身样式，LayoutInflater 经 cloneInContext 换上下文保证主题生效。配置变化经 applyConfigurationToResources 遍历全部 impl 原地更新，弱引用条目惰性清除；Activity 级变化经 updateResourcesForActivity 换绑 impl 而 Resources 引用不变。派生族四种：配置覆写、Display 校准、窗口上下文、跨包访问，语义差异在资源来源与上下文类型。

---

[← 上一篇：05 Context 与系统服务 SystemServiceRegistry](05-Context与系统服务SystemServiceRegistry.md) | [返回总目录](README.md) | [下一篇：07 Context 与存储 →](07-Context与存储.md)