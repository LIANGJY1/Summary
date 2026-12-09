# Android 窗口、弹窗与通知

> 面向熟悉 Android 应用开发、希望系统贯通界面显示底层链路与弹窗选型本质的工程师。全书围绕**“窗口所有权与控制权的光谱”**，以一条**高优先级提醒（导航低电量 / 紧急来电）**在八种形态下的演化为贯穿线索，采用 **问题驱动 + Mermaid 图解 + 原理与关键源码融合 + 实战排查** 的结构组织为五卷：先夯实 `WindowManager` / WMS / 输入焦点底座，再分两条路径深入“应用内自建弹窗（`Dialog`、`DialogFragment`、`PopupWindow`）”与“跨进程系统托管（`Toast`、`Notification`、横幅通知 `HUN` 与车机 `CarNotification`）”，随后在第四卷完成七维本质对照与工程选型收敛，最后通过第五卷 `dumpsys` 实战手册完成在线验证闭环。

## 全书知识地图

```mermaid
flowchart TB
    subgraph V1["第一卷：窗口底座篇 (第 1-3 章) · 一切可见形态的共同地基"]
        direction LR
        C1["1. 窗口抽象与跨进程契约<br/>Window / PhoneWindow / ViewRootImpl / IWindow / Token"]
        C2["2. 窗口类型、层级树与权限门禁<br/>应用·子·系统窗口 / WindowContainer / Overlay / BadToken"]
        C3["3. addWindow 上屏与输入焦点闭环<br/>relayout / Surface 挂树 / InputWindowHandle / WindowLeaked"]
        C1 --> C2 --> C3
    end

    subgraph Mid["两条分支路径：应用自建窗口 vs 跨进程系统托管"]
        direction LR
        subgraph V2["第二卷：应用内弹窗篇 (第 4-6 章)"]
            direction TB
            C4["4. Dialog 与 AlertDialog<br/>复用 PhoneWindow 与 Activity Token"]
            C5["5. DialogFragment<br/>Fragment 托管与配置变更重建"]
            C6["6. PopupWindow<br/>无 PhoneWindow 的 SubWindow 锚定"]
            C4 --> C5 --> C6
        end
        subgraph V3["第三卷：跨进程系统托管篇 (第 7-10 章)"]
            direction TB
            C7["7. Toast：NMS × WM 混血机制<br/>排队节流 / TextToast 转 SystemUI"]
            C8["8. Notification 投递与服务端裁决<br/>NMS 校验 / Channel / 11 路提取与排序"]
            C9["9. Notification 渲染与交互闭环<br/>SystemUI / RemoteViews / PendingIntent"]
            C10["10. 横幅通知 (HUN) 与车机 AAOS<br/>HeadsUpManager vs CarNotification / UXR"]
            C7 --> C8 --> C9 --> C10
        end
    end

    subgraph V4["第四卷：辨析与选型篇 (第 11-12 章)"]
        direction LR
        C11["11. 八大形态七维本质全景对比"]
        C12["12. 工程选型决策树与高频坑位总图"]
        C11 --> C12
    end

    subgraph V5["第五卷：实践与附录"]
        direction LR
        P1["端到端排查与验证手册<br/>dumpsys window / notification / input"]
        P2["附录 A/B：全书术语表 × 排障命令速查"]
        P3["题库沉淀计划<br/>对接 knowledge-base/"]
    end

    V1 ==>|"应用进程直连 WMS 建窗"| V2
    V1 ==>|"SystemUI 持系统窗口代画"| V3
    V2 --> V4
    V3 --> V4
    V4 -.->|"用 dumpsys 与日志闭环验证"| V5
```

## 阅读路径

1. **建立全局坐标**：先读 [00-全书导读.md](00-全书导读.md)，理解“窗口控制权光谱”与本地源码树引文口径（AAOS 13、`X:` AndroidX、`A14:` 演进对照）。
2. **打牢底座再看上层**：从 **第一卷 窗口底座篇** 顺序读起，重点吃透 `WindowToken`、`WindowContainer` 层级树以及 `LayoutParams.flags` 如何经 `InputWindowHandle` 控制焦点与触摸穿透；再分别通读 **第二卷 应用内弹窗篇** 与 **第三卷 系统托管篇**。
3. **横向收敛与选型**：读完前三卷后，用 **第四卷 辨析与选型篇** 将八大形态收拢为七维对照表与工程选型决策树。
4. **现场排查与回查**：遇到 `BadTokenException`、`WindowLeaked`、焦点劫持、Toast 被拦截或通知不弹横幅时，直接翻阅 [端到端排查与验证手册](05-实践与附录/01-端到端排查与验证手册.md) 与 [附录 B：高频排障命令速查](05-实践与附录/03-附录B-高频dumpsys与排障命令速查.md)；核心概念回查 [附录 A：全书术语表](05-实践与附录/02-附录A-全书术语表.md)。

---

## 全书目录

### 序言与导读

- [00 全书导读：窗口控制权光谱与八种提醒的归宿](00-全书导读.md) — 八大形态全景光谱、贯穿业务场景、本地源码口径与 `dumpsys` 实测约定

### 第一卷：窗口底座篇（一切可见形态的共同地基）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 1 章 | [窗口抽象与跨进程契约](01-窗口底座篇/01-窗口抽象与跨进程契约.md) | `Window`、`PhoneWindow`、`WindowManagerGlobal` 与 `ViewRootImpl` 如何分工？`IWindow` 与 `WindowToken` 在跨进程时各自证明什么？ |
| 第 2 章 | [窗口类型、层级树与权限门禁](01-窗口底座篇/02-窗口类型层级树与权限门禁.md) | 三大窗口类型区间如何映射到 `WindowContainer` 树？`TYPE_APPLICATION_OVERLAY` 与 `BadTokenException` 的门禁规则是什么？ |
| 第 3 章 | [addWindow 上屏与输入焦点闭环](01-窗口底座篇/03-addWindow上屏与输入焦点闭环.md) | `addWindow` 到 `relayoutWindow` 如何挂出 `SurfaceControl`？`flags` 怎样经 `InputWindowHandle` 裁决焦点与穿透？`WindowLeaked` 如何产生？ |

### 第二卷：应用内弹窗篇（应用进程自建窗口的三条路）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 4 章 | [Dialog 与 AlertDialog 原理](02-应用内弹窗篇/04-Dialog与AlertDialog原理.md) | `Dialog` 为何能免配 `token` 借用 Activity 窗口？`AlertController` 如何装配视图？返回键与窗外点击如何接管？ |
| 第 5 章 | [DialogFragment 托管与重建机制](02-应用内弹窗篇/05-DialogFragment托管与重建机制.md) | `DialogFragment` 如何用 Fragment 事务托管 `Dialog`？配置变更后怎样自动重建并恢复状态？`onSaveInstanceState` 异常从何而来？ |
| 第 6 章 | [PopupWindow 子窗口与定位机制](02-应用内弹窗篇/06-PopupWindow子窗口与定位机制.md) | 为何 `PopupWindow` 不走 `PhoneWindow` 而用 `TYPE_APPLICATION_PANEL`？锚定定位与 `computeFlags()` 如何决定返回键与外部点击？ |

### 第三卷：跨进程系统托管篇（系统服务调度与代画）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 7 章 | [Toast：跨 NMS 与 WindowManager 的混血机制](03-系统托管篇/07-Toast跨NMS与WindowManager混血机制.md) | 为何弹 `Toast` 要找 `NMS` 排队？Android 11+ 纯文本 `TextToast` 如何转由 SystemUI 代画，而后台自定义 `Toast` 为何被拦截？ |
| 第 8 章 | [Notification 投递与 NMS 裁决链路](03-系统托管篇/08-Notification投递与NMS裁决链路.md) | `notify()` 后 `NMS` 同步八道闸门与异步管道如何裁决拦截？Channel 重要性、11 路信号提取与前台服务约束怎样生效？ |
| 第 9 章 | [Notification 系统渲染与交互闭环](03-系统托管篇/09-Notification系统渲染与交互闭环.md) | `RemoteViews` 如何靠序列化指令跨进程渲染？通知卡片怎样寄生在 `TYPE_NOTIFICATION_SHADE` 单一系统窗口？`PendingIntent` 如何回传点击？ |
| 第 10 章 | [横幅通知（HUN）与车机 AAOS 通知架构](03-系统托管篇/10-横幅通知HUN与车机AAOS通知架构.md) | 手机 HUN 如何靠 `TouchableRegion` 实现“局部拦截、下方穿透”？车机 `CarNotificationLibrary` 为何另起独立系统窗口并叠加 UXR 策略？ |

### 第四卷：辨析与选型篇（收敛本质与工程决策）

| 章 | 标题 | 核心问题 |
| --- | --- | --- |
| 第 11 章 | [八大形态本质全景对比](04-辨析与选型篇/11-八大形态本质全景对比.md) | 八大形态在进程归属、Token、窗口类型、绘制载体、生命周期、焦点输入、后台能力七个维度上有何源码级本质区别？ |
| 第 12 章 | [工程选型决策树与高频坑位总图](04-辨析与选型篇/12-工程选型决策树与高频坑位总图.md) | 面对后台触达、多弹窗叠层、IME 输入法联动、内存泄漏与车机驾驶安全约束，如何 10 秒做出正确选型与避坑？ |

### 第五卷：实践与附录

| 文档 | 内容 |
| --- | --- |
| [端到端排查与验证手册](05-实践与附录/01-端到端排查与验证手册.md) | 按五大现场故障场景组织的 `dumpsys window / notification / input` 验证链路与高频误判纠偏 |
| [附录 A：全书术语表](05-实践与附录/02-附录A-全书术语表.md) | 按逻辑主题分组的核心术语定义，直链对应章节 |
| [附录 B：高频排障命令速查](05-实践与附录/03-附录B-高频dumpsys与排障命令速查.md) | 按排查场景编排的 `adb shell dumpsys` 与 logcat 速查命令表 |
| [题库沉淀计划](05-实践与附录/04-题库沉淀计划.md) | 将全书知识点覆盖式沉淀至 `knowledge-base/` 题库的落点、标准与进度 |

---

## 相关文档

- [AAOS13 addWindow 全链路分析](../Android窗口与合成/AAOS13-addWindow全链路分析.md)：聚焦 `addWindow` 早期细节与 A13 `BLAST` / `ActivityRecord` 架构勘误。
- [Android 13 窗口透明与合成全链路解剖](../Android窗口与合成/Android13窗口透明与合成全链路解剖.md)：SurfaceFlinger 图层合并、`BLASTBufferQueue` 与透明窗口合成的底层延伸阅读。
- [Android 13 横幅通知全链路解剖](../Android通知/Android13横幅通知全链路解剖.md)：横幅通知与车机 `CarNotification` 逐行级超深取证报告。
- [Context 内存泄漏深度三部曲](../AndroidContext/09-Context内存泄漏本质与框架审计机制.md)：从 `Context` 持有链、`mOuterContext`、`Dialog`、`Toast` 与 `WindowLeaked` 切入的互证资料。
