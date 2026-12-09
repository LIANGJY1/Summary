# Android Context 全链路与内存泄漏实战

> 基于 **AOSP / AAOS 13（`AAOS13_study` 基线）** 源码深度剖析 `Context` 的类型体系、组件装配、系统服务与资源存储、跨进程 IPC，以及最核心的 **Context 内存泄漏原理、12 大现代与框架级泄漏场景、定位排查与工程防御体系**。全系列共 14 篇，全部核心源码引文通过 `check_doc_paths.py` 机械门校验。

## 全系列知识地图

```mermaid
flowchart TB
    subgraph Core["第一部分：类型体系与创建装配 (00-03)"]
        direction LR
        P0["00. 总纲<br/>Context / ContextImpl / Wrapper<br/>mOuterContext 与五档类型"]
        P1["01. ContextImpl 创建<br/>ActivityThread / LoadedApk<br/>四静态工厂"]
        P2["02. ApplicationContext<br/>生命周期与全局回调"]
        P3["03. 四大组件协作<br/>Activity / Service / Receiver / Provider"]
        P0 --> P1 --> P2 --> P3
    end

    subgraph Cap["第二部分：四大能力域与隐蔽风险 (04-08)"]
        direction LR
        P4["04. PackageManager<br/>进程级 Binder 缓存"]
        P5["05. SystemServiceRegistry<br/>Static vs Cached 与 IMM 陷阱"]
        P6["06. 资源与派生 Context<br/>WindowContext 销毁边界"]
        P7["07. 存储与观察者<br/>SP WeakHashMap / ContentObserver"]
        P8["08. 组件启动 IPC<br/>InnerConnection / LoadedApk 审计"]
    end

    subgraph Leak["第三部分：Context 内存泄漏深度三部曲 (09-09c) · 重点专题"]
        direction TB
        L1["09. 泄漏本质与框架审计<br/>6 类 GC Root / mOuterContext 爆炸链<br/>三道兜底与盲区 / IMM·StaticService 泄漏"]
        L2["09b. 12 大高频与现代泄漏全景<br/>单例/Handler/Kotlin协程/Fragment/动画<br/>Binder Stub/A11+Toast/WebView复用池/AAOS"]
        L3["09c. 定位、排查与防御体系<br/>选型决策树 / LeakCanary / StrictMode<br/>HPROF+MAT 实战 / 线上与车机压测"]
        L1 --> L2 --> L3
    end

    P10["10. 面试题与实战场景全集 (含 15+ 泄漏高阶追问)"]

    Core ==> Cap
    Cap ==> Leak
    Leak ==> P10
```

## 两条推荐阅读路径

- **路线 A · 系统通读（建立全貌）**：`00` → `01` → `02` → `03` → `04~08`（按需）→ `09` → `09b` → `09c` → `10`
- **路线 B · 内存泄漏专攻（直击工程排障）**：先读 `00`（2.7–2.8 节看清 `mOuterContext` 与五档 Context），再直接通读 **`09` → `09b` → `09c`**，最后用 **`10`（第 6 组）** 自测巩固

---

## 全系列目录

| 篇 | 文档 | 核心内容 |
| --- | --- | --- |
| **00** | [总纲：Context 类型体系与设计原理](00-总纲：Context类型体系与设计原理.md) | 三层类型体系、五档 `CONTEXT_TYPE`、双包名、`mOuterContext` 双向环伏笔、四大能力域 |
| **01** | [ContextImpl 创建全流程](01-ContextImpl创建全流程.md) | `handleBindApplication`、`LoadedApk`、四静态工厂、构造器逐字段装配 |
| **02** | [ApplicationContext 与 Application 生命周期](02-ApplicationContext与Application生命周期.md) | `getApplicationContext` 返回链、`makeApplicationInner`、全局回调注册与泄漏风险 |
| **03** | [Context 与四大组件协作](03-Context与四大组件协作.md) | `Activity.attach`、`Service` 上下文、`ReceiverRestrictedContext`、四大组件泄漏画像 |
| **04** | [Context 与 PackageManager](04-Context与PackageManager.md) | `ApplicationPackageManager`、进程级 Binder 缓存、`PropertyInvalidatedCache` |
| **05** | [Context 与系统服务 SystemServiceRegistry](05-Context与系统服务SystemServiceRegistry.md) | 三张表、四态闸门、`StaticServiceFetcher` vs `CachedServiceFetcher` 与系统服务泄漏陷阱 |
| **06** | [Context 与资源系统](06-Context与资源系统.md) | `Resources`/`ResourcesImpl`/`AssetManager`、派生 Context 与 `WindowContext` 销毁防漏 |
| **07** | [Context 与存储](07-Context与存储.md) | 目录懒建、SP 双跳缓存与 `WeakHashMap` 监听器陷阱、`ContentObserver` 跨进程泄漏 |
| **08** | [Context 与组件启动 IPC](08-Context与组件启动IPC.md) | `execStartActivity`、`ServiceConnection`/`Receiver` 弱引用桩、`removeContextRegistrations` |
| **09** | [Context 内存泄漏本质与框架审计机制](09-Context内存泄漏本质与框架审计机制.md) | **三部曲之一**：ART 6 类 GC Root、`mOuterContext` 引用爆炸链、三道兜底盲区与框架隐蔽泄漏 |
| **09b** | [高频与现代 Context 泄漏全景解剖](09b-高频与现代Context泄漏全景解剖.md) | **三部曲之二**：12 大经典与现代泄漏场景（含协程/Fragment/动画/Binder/Toast/WebView/车机） |
| **09c** | [Context 内存泄漏定位、排查与防御体系](09c-Context内存泄漏定位、排查与防御体系.md) | **三部曲之三**：六类选型矩阵、LeakCanary/StrictMode 源码、HPROF+MAT 实战与线上/车机监控 |
| **10** | [面试题与实战场景全集](10-面试题与实战场景全集.md) | 七组 60+ 面试题与实战追问（第 6 组含 15+ 内存泄漏高阶题）与高频速查表 |

---

## 源码口径与相关系列

- **源码口径**：本系列 `00–10` 篇以 `/home/liang/Project/MyProject/AAOS13_study` 批注学习树为基准（引文只取 AOSP 原始行，剥离批注），路径相对 `frameworks/base/`；车机 `Car` / `CarPropertyManager` 标明取自 `/home/liang/Project/AAOS13`。
- **相关专题**：
  - [Android 窗口、弹窗与通知](../Android窗口弹窗与通知/README.md)：深入 `Dialog`、`PopupWindow`、`Toast`、`WindowLeaked` 与 `BadTokenException` 的 WMS 底层原理。
  - [Android 显示与渲染全链路](../Android显示与渲染全链路/README.md)：从 UI 渲染到 DRM/KMS 的全栈显示链路。
