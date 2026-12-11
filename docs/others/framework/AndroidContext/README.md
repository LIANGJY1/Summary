# Android Context 源码机制与内存泄漏分析

> 基于 AOSP / AAOS 13（`AAOS13_study`）源码，系统解析 `Context` 的类型体系、进程与组件装配、系统服务与资源存储、跨进程 IPC，以及 **Context 内存泄漏原理、典型场景与定位防御体系**。全系列所有引文路径均相对 `frameworks/base/`（车机接口取自 `AAOS13`）。

## 知识全景

```mermaid
flowchart LR
    A["1. 类型体系与创建<br/>00 · 01 · 02 · 03"] --> B["2. 四大能力域<br/>04 · 05 · 06 · 07 · 08"]
    B --> C["3. 内存泄漏专题<br/>09 · 09b · 09c"]
    C --> D["4. 工程问答速查<br/>10"]
```

## 目录

### 第一部分：类型体系与组件装配

| 篇 | 标题 | 核心机制 |
| --- | --- | --- |
| **00** | [ContextImpl：包级私有的唯一实现与真实状态](00-ContextImpl包级私有实现与真实状态.md) | Java 四级可见性与 `android.jar` 实测、状态字段清单、三个真实实现、装配与调用全景（01 篇前置） |
| **01** | [Context 类型体系与 ContextImpl 创建全流程](01-ContextImpl创建全流程.md) | 三层装饰架构、`getImpl` 解包、双包名与 `mOuterContext`、`ActivityThread` 到 `LoadedApk` 创建链 |
| **02** | [ApplicationContext 与 Application 生命周期](02-ApplicationContext与Application生命周期.md) | `getApplicationContext` 委托链、`makeApplicationInner` 单例防重、多进程隔离与回调泄漏 |
| **03** | [Context 与四大组件协作](03-Context与四大组件协作.md) | 类继承树、`Activity`/`Service`/`ReceiverRestrictedContext`/`ContentProvider` 装配与泄漏特征 |

### 第二部分：四大能力域与框架边界

| 篇 | 标题 | 核心机制 |
| --- | --- | --- |
| **04** | [Context 与 PackageManager](04-Context与PackageManager.md) | `ApplicationPackageManager` 懒创建、进程级 `IPackageManager` 代理与 `PropertyInvalidatedCache` |
| **05** | [Context 与系统服务 SystemServiceRegistry](05-Context与系统服务SystemServiceRegistry.md) | 五档 `CONTEXT_TYPE` 与 `isUiContext`、并发状态机、`Cached` vs `Static` 服务缓存泄漏 |
| **06** | [Context 与资源系统](06-Context与资源系统.md) | `Resources`/`ResourcesImpl`/`AssetManager` 三层架构、`ResourcesManager` 弱引用与派生 Context |
| **07** | [Context 与存储](07-Context与存储.md) | 私有目录懒创建、`SharedPreferencesImpl` 写盘与 ANR 链路、`WeakHashMap` 与 `ContentObserver` |
| **08** | [Context 与组件启动 IPC](08-Context与组件启动IPC.md) | `startActivity`/`startService`/`bindService`/`registerReceiver` 跨进程代理与销毁期泄漏审计 |

### 第三部分：Context 内存泄漏深度专题

| 篇 | 标题 | 核心机制 |
| --- | --- | --- |
| **09** | [Context 内存泄漏原理与框架清理机制](09-Context内存泄漏本质与框架审计机制.md) | ART 6 类 GC Root、`mOuterContext` Retained Set、框架清理边界与系统服务隐蔽泄漏 |
| **09b** | [高频与现代 Context 泄漏场景剖析](09b-高频与现代Context泄漏全景解剖.md) | 12 类工程泄漏场景（单例/`Handler`/协程/`Fragment`/动画/Binder `Stub`/`Toast`/`WebView`/AAOS） |
| **09c** | [Context 选型规范、检测原理与排查体系](09c-Context内存泄漏定位、排查与防御体系.md) | 六类 Context 选型矩阵、LeakCanary/`StrictMode` 原理、HPROF+MAT 定位与车机老化监控 |
| **10** | [高频工程问题与面试专题](10-面试题与实战场景全集.md) | 按模块整理的工程问答与源码结论索引（含 15 道内存泄漏专题问答） |

## 关联系列

- [Android 窗口、弹窗与通知](../Android窗口弹窗与通知/README.md)：WMS `WindowContainer`、`Dialog`、`PopupWindow`、`Toast` 与 `WindowLeaked` 底层实现。
- [Android 显示与渲染全链路](../Android显示与渲染全链路/README.md)：`ViewRootImpl`、HWUI、`BLAST`、`SurfaceFlinger` 与内核 DRM/KMS 全链路。
