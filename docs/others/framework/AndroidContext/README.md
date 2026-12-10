# Android Context 源码机制与内存泄漏分析

> 基线源码：AOSP / AAOS 13（`AAOS13_study`）。正文中未标注前缀的源码路径均相对 `frameworks/base/`，引文仅保留 AOSP 原始代码行，省略处以 `...` 标记；车机 `Car` 相关引文取自 `/home/liang/Project/AAOS13`。

## 知识结构

```mermaid
flowchart TB
    subgraph Core["类型体系与创建装配 (01-03)"]
        direction LR
        P1["01. 类型体系与 ContextImpl 创建<br/>Context / ContextImpl / ContextWrapper<br/>ActivityThread / LoadedApk / mOuterContext"]
        P2["02. ApplicationContext 与生命周期<br/>getApplicationContext 委托链 / 全局回调"]
        P3["03. 四大组件 Context 协作<br/>类继承树 / Activity·Service·Receiver·Provider"]
        P1 --> P2 --> P3
    end

    subgraph Cap["系统能力与引用边界 (04-08)"]
        direction LR
        P4["04. PackageManager<br/>进程级 Binder 缓存 / PropertyInvalidatedCache"]
        P5["05. SystemServiceRegistry<br/>五档 CONTEXT_TYPE / Cached vs Static 缓存"]
        P6["06. 资源系统与派生 Context<br/>ResourcesManager 弱引用 / WindowContext"]
        P7["07. 存储与数据观察<br/>SharedPreferences / ContentResolver"]
        P8["08. 组件启动与跨进程 IPC<br/>Instrumentation / LoadedApk 注册表与审计"]
    end

    subgraph Leak["Context 内存泄漏专题 (09-09c)"]
        direction TB
        L1["09. 泄漏原理与框架清理机制<br/>ART 6 类 GC Root / Retained Set / 框架强制清理与局限 / 系统服务泄漏"]
        L2["09b. 12 类高频与现代泄漏场景<br/>单例/Handler/协程/Fragment/动画/Binder Stub/Toast/WebView/AAOS"]
        L3["09c. 选型规范、检测原理与排查体系<br/>选型矩阵 / LeakCanary / StrictMode / HPROF+MAT / 线上与车机监控"]
        L1 --> L2 --> L3
    end

    P10["10. 高频工程问题与面试专题"]

    Core ==> Cap ==> Leak ==> P10
```

## 目录

| 编号 | 文档 | 核心内容 |
| --- | --- | --- |
| **01** | [Context 类型体系与 ContextImpl 创建全流程](01-ContextImpl创建全流程.md) | `Context` / `ContextImpl` / `ContextWrapper` 三层架构、`getImpl` 解包、双包名归因、`mOuterContext`、`ActivityThread` 与 `LoadedApk` 创建流程 |
| **02** | [ApplicationContext 与 Application 生命周期](02-ApplicationContext与Application生命周期.md) | `getApplicationContext` 委托链、`makeApplicationInner` 单例防重、`attachBaseContext` 与 `onCreate` 时序、多进程隔离与回调泄漏 |
| **03** | [Context 与四大组件协作](03-Context与四大组件协作.md) | 完整类继承树、`Activity`/`Service`/`ReceiverRestrictedContext`/`ContentProvider` 装配差异与生命周期引用风险 |
| **04** | [Context 与 PackageManager](04-Context与PackageManager.md) | `ApplicationPackageManager` 懒初始化、进程级 `IPackageManager` 代理缓存、`PropertyInvalidatedCache` 与多 ABI 修正 |
| **05** | [Context 与系统服务 SystemServiceRegistry](05-Context与系统服务SystemServiceRegistry.md) | 五档 `CONTEXT_TYPE` 与 `isUiContext`、`SystemServiceRegistry` 映射表、`CachedServiceFetcher` 并发状态机、`StaticServiceFetcher` 引用风险 |
| **06** | [Context 与资源系统](06-Context与资源系统.md) | `Resources`/`ResourcesImpl`/`AssetManager` 分层、`ResourcesManager` 弱引用缓存、`ContextThemeWrapper` 主题隔离与派生 Context |
| **07** | [Context 与存储](07-Context与存储.md) | 私有目录懒创建、`SharedPreferencesImpl` 缓存与同步落盘（ANR 链路）、`WeakHashMap` 监听器、`ContentObserver` 与加密存储 |
| **08** | [Context 与组件启动 IPC](08-Context与组件启动IPC.md) | `startActivity`、`startService`、`bindService` 与 `registerReceiver` 的 Binder 代理封装、`LoadedApk` 注册表与销毁期泄漏审计 |
| **09** | [Context 内存泄漏原理与框架清理机制](09-Context内存泄漏本质与框架审计机制.md) | ART 6 类 GC Root、`mOuterContext` 可达引用链、框架销毁期强制清理机制与局限、`StaticServiceFetcher`/`InputMethodManager` 系统级泄漏 |
| **09b** | [高频与现代 Context 泄漏场景剖析](09b-高频与现代Context泄漏全景解剖.md) | 12 类工程泄漏场景（单例、`Handler`、Kotlin 协程、`Fragment` `ViewBinding`、属性动画、Binder `Stub`、`Toast`、`WebView`、观察者、AAOS `CarService`） |
| **09c** | [Context 选型规范、检测原理与排查体系](09c-Context内存泄漏定位、排查与防御体系.md) | 六类 Context 选型矩阵、LeakCanary 源码机制、`StrictMode` VM 审计、`dumpsys meminfo` + HPROF/MAT 排查步骤与线上/车机监控 |
| **10** | [高频工程问题与面试专题](10-面试题与实战场景全集.md) | 按模块整理的工程问答与源码结论索引（含 15 道内存泄漏专题问答） |

## 关联资料

- [Android 窗口、弹窗与通知](../Android窗口弹窗与通知/README.md)：WMS `WindowContainer`、`Dialog`、`PopupWindow`、`Toast` 与 `WindowLeaked` 底层实现。
- [Android 显示与渲染全链路](../Android显示与渲染全链路/README.md)：`ViewRootImpl`、HWUI、`BLAST`、`SurfaceFlinger` 与内核 DRM/KMS 全链路。
