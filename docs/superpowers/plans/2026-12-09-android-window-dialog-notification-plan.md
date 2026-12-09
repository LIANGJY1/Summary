# 《Android 窗口、弹窗与通知》系列写作计划

> **状态**：待评审（计划阶段，尚未开始正文写作）  
> **参考样板**：[Android分区与镜像/README.md](../../others/framework/Android分区与镜像/README.md)  
> **目标目录**：`docs/others/framework/Android窗口弹窗与通知/`  
> **创建日期**：2026-12-09

---

## 1. 系列定位与已达成共识

本系列仿照《Android 分区与镜像》的**“问题驱动 + Mermaid 图解 + 原理与关键源码融合 + 实战排查闭环”**教学书体例，从底层窗口底座出发，系统打通 Android **弹窗与提示全家族**（WindowManager/WMS、System Overlay、Dialog/AlertDialog、DialogFragment、PopupWindow、Toast、Notification、Heads-Up 横幅通知）的底层源码原理、演化光谱与工程选型。

| 决策项 | 已敲定结论 |
| --- | --- |
| **体量与结构** | 按主题自然分卷、精悍不注水：**5 卷 12 章正文 + 2 篇导读/总目录 + 4 篇实践与附录 = 共 18 个文档** |
| **覆盖范围** | **全弹窗与提示家族**：WindowManager/WMS、Overlay、Dialog/AlertDialog、DialogFragment、PopupWindow、Toast、Notification、HUN 横幅 |
| **本地源码基准** | 无前缀默认 `/home/liang/Project/AAOS13`（原始无批注 AAOS 13 树，行号稳定，与《分区与镜像》一致）；AndroidX 引文前缀 `X:`（`/home/liang/Project/MyProject/AndroidLibs/androidx`）；Android 14 差异注记前缀 `A14:`（`/home/liang/Project/MyProject/Android_14.0.0_r9`） |
| **平台视角** | **通用 AOSP Android 13 为主线 + 车机 AAOS 差异提示**（正文穿插「车机差异提示」callout，第 10 章专门对照车机 `CarNotificationLibrary` 与驾驶限制 UXR） |
| **与存量文档分工** | **独立自洽成书 + 复用已验证源码线索 + 外链超深专题**（不破坏、不取代现有专项报告） |
| **源码下钻边界** | 严守主干，**适度加深窗口输入与焦点分发**（`LayoutParams.flags` → `InputWindowHandle` 同步到 `InputDispatcher` 的焦点/触摸裁决）；SurfaceFlinger 合成细节与 InputDispatcher C++ 全链点到接口契约并外链；Material/BottomSheet/Compose Dialog 与 Bubbles/MediaStyle 仅归类点明，不单开重章 |
| **叙事框架** | **统一业务场景贯穿 + 每章真实工程故障开篇**：导读与对比卷以同一条「高优先级提醒（导航低电量/来电提示）」在八大形态下的路径演化串起光谱；不单设 `0xb` 独立前置篇，基础概念融入卷首自然铺垫 |
| **末卷配置** | 端到端排查与验证手册（`dumpsys window/notification/input`）+ 全书术语表 + 高频命令速查 + 题库沉淀计划（复用《分区与镜像》模板，不另建独立 Demo APK） |
| **本轮交付边界** | 先交付本详细写作计划文档，经审阅拍板后再按阶段开写 |

---

## 2. 全书知识地图与核心主线

《Android 分区与镜像》以“空间轴 × 时间轴”立住全书骨架；本系列则以**“窗口所有权与控制权的光谱”**立住骨架——从左到右，应用对屏幕像素与生命周期的控制权逐步让渡给系统，换取更强的跨页面、跨进程与后台触达能力：

```
控制权完全在应用进程 ◄──────────────────────────────────────────► 控制权完全托管给系统
WindowManager(裸窗口/Overlay) ─► PopupWindow ─► Dialog ─► DialogFragment ─► Toast(自定义→文本) ─► Notification / HUN
```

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
            C8["8. Notification 投递与服务端裁决<br/>NMS 校验 / Channel / 排序与打扰策略"]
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

### 贯穿业务场景：「同一条高优先级提醒的八种归宿」

假设用户在车机或手机上使用导航时，系统需要发出一条**“电量低于 10% / 紧急来电”**提醒：
1. 用 **Dialog** 弹在当前导航页上：复用 Activity Token，页面退后台或销毁即失效，甚至漏 `dismiss()` 触发 `WindowLeaked`；
2. 用 **DialogFragment** 托管：横竖屏切换或车机分屏配置变更后自动恢复，但仍强绑宿主 Activity/Fragment 生命周期；
3. 用 **PopupWindow** 锚定在顶部电量图标下方：无 `PhoneWindow`、以父窗口 `IBinder` 为子窗口令牌，天然跟随父窗口附着与裁切，但焦点与返回键行为极易踩坑；
4. 用 **WindowManager + `TYPE_APPLICATION_OVERLAY`** 直接挂系统悬浮窗：脱离 Activity 生命周期跨页常驻，但需特殊权限且需自行处理输入法、焦点穿透与车机多屏/UXR 限制；
5. 用 **Toast** 轻提示：发往 NMS 排队节流，Android 11+ 纯文本转由 SystemUI 代画且后台自定义 View 被拦截；
6. 用 **Notification + HUN（横幅）**：应用彻底不碰 WindowManager，只递交数据模板与 `PendingIntent`，经 NMS 11 路信号裁决后由 SystemUI（或车机 `CarNotification`）在系统最高层级通知窗口渲染与收回。

通过这一条统一案例，全书在导读（第 00 篇）建立直觉坐标，在第一至三卷逐层拆解源码，在第四卷（第 11–12 章）完成七维本质收敛。

---

## 3. 目标目录结构与文件清单（共 18 个文档）

```text
docs/others/framework/Android窗口弹窗与通知/
├── README.md                                        # 全书总目录、知识地图、阅读路径与相关文档外链
├── 00-全书导读.md                                    # 控制权光谱、统一场景全景、本地源码口径与实测约定
├── 01-窗口底座篇/
│   ├── 01-窗口抽象与跨进程契约.md                    # 第 1 章
│   ├── 02-窗口类型层级树与权限门禁.md                # 第 2 章
│   └── 03-addWindow上屏与输入焦点闭环.md             # 第 3 章
├── 02-应用内弹窗篇/
│   ├── 04-Dialog与AlertDialog原理.md                 # 第 4 章
│   ├── 05-DialogFragment托管与重建机制.md            # 第 5 章
│   └── 06-PopupWindow子窗口与定位机制.md             # 第 6 章
├── 03-系统托管篇/
│   ├── 07-Toast跨NMS与WindowManager混血机制.md       # 第 7 章
│   ├── 08-Notification投递与NMS裁决链路.md           # 第 8 章
│   ├── 09-Notification系统渲染与交互闭环.md          # 第 9 章
│   └── 10-横幅通知HUN与车机AAOS通知架构.md           # 第 10 章
├── 04-辨析与选型篇/
│   ├── 11-八大形态本质全景对比.md                    # 第 11 章
│   └── 12-工程选型决策树与高频坑位总图.md            # 第 12 章
└── 05-实践与附录/
    ├── 01-端到端排查与验证手册.md                    # 场景驱动 dumpsys 实战手册
    ├── 02-附录A-全书术语表.md                        # 分组术语表（直链章节）
    ├── 03-附录B-高频dumpsys与排障命令速查.md         # 按故障场景编排的命令速查
    └── 04-题库沉淀计划.md                            # 对接 knowledge-base/ 的出题与验收规范
```

---

## 4. 本地源码口径、下钻边界与存量文档分工

### 4.1 源码树前缀约定（全书统一声明于 `00-全书导读.md`）

| 前缀 | 本地源码树路径 | 覆盖范围 |
| --- | --- | --- |
| 无前缀 | `/home/liang/Project/AAOS13` | `frameworks/base`（App/View/WMS/NMS/SystemUI）、`packages/apps/Car/Notification`、`packages/apps/Car/SystemUI` |
| `X:` | `/home/liang/Project/MyProject/AndroidLibs/androidx` | AndroidX `fragment`（`DialogFragment`）、`appcompat`（`AppCompatDialog` 参照） |
| `A14:` | `/home/liang/Project/MyProject/Android_14.0.0_r9` | Android 14 关键演进对照（如后台弹窗/通知权限/全屏 Intent 限制等差异注记） |

**源码引文铁律（对标《Android 分区与镜像》）**：
1. 正式写作时，每一处 `file:line` 必须实读本地源码树核验，禁止凭记忆估算行号；
2. 正文只截取最能证明核心判断的精炼片段（单段一般 8–25 行，省略处用 `...` 标注），严禁大段贴代码墙；
3. 行号写在反引号内文件末尾（如 `` `frameworks/base/core/java/android/app/Dialog.java:320-356` ``）并与上下文逐段融合讲解。

### 4.2 源码下钻红线（防膨胀契约）

| 旁支领域 | 本书讲到哪里为止 | 止步后的处理 |
| --- | --- | --- |
| **图形合成管线** | `ViewRootImpl.relayoutWindow()` 拿到 `SurfaceControl` 并在 WMS 挂到 `WindowState` 的 `WindowContainer` 树节点 | SurfaceFlinger 图层合并、`BLASTBufferQueue` 缓冲轮转、透明混合算法外链至 [Android13窗口透明与合成全链路解剖.md](../../others/framework/Android窗口与合成/Android13窗口透明与合成全链路解剖.md) |
| **输入系统底层** | **适度加深**：`LayoutParams.flags`（`FLAG_NOT_FOCUSABLE` / `FLAG_NOT_TOUCH_MODAL` / `FLAG_WATCH_OUTSIDE_TOUCH` / `FLAG_ALT_FOCUSABLE_IM`）→ `InputMonitor` / `WindowState.fillInputWindowHandle()` 同步到 `InputWindowHandle` → `InputDispatcher` 焦点窗口与触摸命中裁决结论 | InputReader 事件读取、epoll/socketpair 传输细节与 C++ 全流程外链至 `knowledge-base/01-android/10-输入系统/` |
| **Dialog 派生变体** | 深挖 AOSP `Dialog` / `AlertDialog` / `AlertController` + AndroidX `DialogFragment` | `MaterialAlertDialog`、`BottomSheetDialog`、`Compose Dialog` 仅在第 11 章对比表中一行点明底层载体，不单开源码节 |
| **Notification 边缘特性** | 深挖普通通知 + Channel/Importance + 信号提取与排序 + `RemoteViews` + `PendingIntent`/Action + HUN + AAOS `CarNotification` | `Bubbles`（气泡）、`MediaStyle`、第三方 `NotificationListenerService` 仅在第 8–9 章架构表中点明挂接点 |

### 4.3 与仓内已有深度文档的分工

| 存量文档 | 复用策略 |
| --- | --- |
| [AAOS13-addWindow全链路分析.md](../../others/framework/Android窗口与合成/AAOS13-addWindow全链路分析.md) | 复用其已核验的 A13 `IWindow` / `WindowToken` / `ActivityRecord` / `BLAST` 架构结论，按教学书节奏重写精炼到第 1–3 章，章末外链原报告 |
| [Android13横幅通知全链路解剖.md](../../others/framework/Android通知/Android13横幅通知全链路解剖.md) | 复用其已核验的 NMS 八道拒绝点、11 路提取器、SystemUI `HeadsUpCoordinator` 与 `CarHeadsUpNotificationManager` 源码路径，拆解并重编进第 8、9、10 章；雅迪项目审计不入正文，仅外链 |
| [AndroidContext/09-Context实战与内存泄漏.md](../../others/framework/AndroidContext/09-Context实战与内存泄漏.md) | 第 3、4、7 章讲解 `Context` 错用、`WindowLeaked`、Toast/Dialog 持有链时保持口径一致，并在「相关文档」互链 |
| [Android13窗口透明与合成全链路解剖.md](../../others/framework/Android窗口与合成/Android13窗口透明与合成全链路解剖.md) | 作为第 3 章上屏与透明背景（dim / translucent）的延伸阅读外链 |

---

## 5. 逐章详细写作蓝图

### 序言与导读

#### `README.md`
- **职责**：全书入口（完全对标 [Android分区与镜像/README.md](../../others/framework/Android分区与镜像/README.md)）：一句话定位、Mermaid 全书知识地图、4 步阅读路径、五卷 12 章核心问题目录表、末卷实践与附录表、相关文档外链。

#### `00-全书导读.md`
- **职责**：
  1. 提出贯穿全书的三个本质问题：**谁拥有窗口（进程与 Token）？谁管生命周期？谁负责绘制与裁决输入？**
  2. 画出「控制权光谱」与「高优先级提醒八种实现路径」全景 Mermaid 图；
  3. 简要串讲第一至五卷的逻辑递进；
  4. 集中声明全书源码树前缀（无前缀 / `X:` / `A14:`）与设备 `adb shell dumpsys` 实测口径。

---

### 第一卷：窗口底座篇（WindowManager 与 WMS）

> 目标：立住所有可见 UI 的共同地基——不理解 `WindowManager`、`ViewRootImpl`、`WindowToken`、`WindowContainer` 与 `InputWindowHandle`，就无法真正看清 Dialog、PopupWindow、Overlay、Toast 与 Notification 的本质分水岭。

#### 第 1 章：窗口抽象与跨进程契约
- **开篇工程问题**：我们在代码里写 `dialog.show()`、`windowManager.addView()`、`setContentView()`，屏幕里到底多出了什么？为什么 `View` 不是窗口，`Window` 也不是 WMS 里的窗口？
- **小节拆解**：
  - `1.1` 五个核心对象的真实分工：`Window`（抽象外观）、`PhoneWindow`（DecorView 宿主）、`WindowManagerImpl`（带 Token 上下文的局部代理）、`WindowManagerGlobal`（进程唯一管家）、`ViewRootImpl`（窗口运行引擎）
  - `1.2` 跨进程双身份：`IWindow`（`ViewRootImpl.W` 客户端端点）与 `IWindowSession`（进程复用通道），为什么不是直接把 `View` 传给 WMS
  - `1.3` 归属证明 `WindowToken`：为什么需要独立的 `IBinder` 令牌证明“窗口属于谁”，以及进程死亡时的 Binder 死亡代理回收链
  - `1.4` `Activity`、`Dialog`、`PopupWindow` 获取 `WindowManager` 的第一处分叉（`mParentWindow` 与 `adjustLayoutParamsForSubWindow` 埋下伏笔）
- **本地源码核验锚点**（待写作阶段逐行核验精确行号）：
  - `frameworks/base/core/java/android/view/Window.java`
  - `frameworks/base/core/java/com/android/internal/policy/PhoneWindow.java`
  - `frameworks/base/core/java/android/view/WindowManager.java`
  - `frameworks/base/core/java/android/view/WindowManagerImpl.java`（`createLocalWindowManager`、`addView`）
  - `frameworks/base/core/java/android/view/WindowManagerGlobal.java`（`addView`、`mViews`/`mRoots`/`mParams` 三数组）
  - `frameworks/base/core/java/android/view/ViewRootImpl.java`（`W` 内部类、`setView`）
- **Mermaid 图**：App 进程内五对象协作类图/对象关系图 + App ↔ WMS 跨进程双身份（`IWindow` / `IWindowSession` / `WindowToken`）交互图
- **车机差异提示**：AAOS 多 Display 场景下 `WindowManagerImpl` 绑定 `Context.getDisplayId()` 与 `DisplayContent` 路由。
- **实战排查与避坑**：① 误把 `ApplicationContext` 拿到的 `WindowManager` 当作 Activity 局部 `WindowManager`；② 在非主线程调用 `addView` / 更新视图触发 `CalledFromWrongThreadException` 的检查时机。

#### 第 2 章：窗口类型、层级树与权限门禁
- **开篇工程问题**：为什么用 `ApplicationContext` 弹 `Dialog` 会立刻抛 `BadTokenException`，而加了 `TYPE_APPLICATION_OVERLAY` 却能盖在所有 App 之上？为什么车机顶部状态栏和横幅通知永远能压住普通悬浮窗？
- **小节拆解**：
  - `2.1` 三大窗口家族与数值区间：应用窗口（1–99）、子窗口（1000–1999）、系统窗口（2000–2999）的语义差异与历史废弃类型（`TYPE_PHONE`/`TYPE_SYSTEM_ALERT` → `TYPE_APPLICATION_OVERLAY`）
  - `2.2` Android 13 的 `WindowContainer` 层级树：纠正过时的“扁平 `Z-Order` 数字排序”误解，讲清 `RootWindowContainer → DisplayContent → DisplayArea(Tokens/TaskDisplayArea) → WindowToken/ActivityRecord → WindowState` 如何决定最终 Z 轴先后
  - `2.3` `WMS.addWindow()` 的权限与令牌门禁：`mPolicy.checkAddPermission()`（`SYSTEM_ALERT_WINDOW` / `INTERNAL_SYSTEM_WINDOW`）与 `WindowToken` 查找校验，完整还原 `BadTokenException` 的五种典型诱因
  - `2.4` 系统悬浮窗 `TYPE_APPLICATION_OVERLAY` 专题：从 `Settings.canDrawOverlays()` 到隐式创建 `WindowToken`、前台服务/后台权限收紧（含 A14 演进注记）
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/view/WindowManager.java`（`LayoutParams` 类型常量区与 `FLAG_*`）
  - `frameworks/base/services/core/java/com/android/server/wm/WindowManagerService.java`（`addWindow` 权限与 token 校验段）
  - `frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java`（`checkAddPermission`、`getWindowLayerFromTypeLw`）
  - `frameworks/base/services/core/java/com/android/server/wm/WindowContainer.java`、`DisplayContent.java`、`DisplayAreaPolicyBuilder.java`
- **Mermaid 图**：Android 13 `WindowContainer` 树与三类窗口挂树位置图 + `addWindow` 权限/Token 校验裁决流程图
- **车机差异提示**：AAOS `CarSystemUI` 与车机 `DisplayArea` 策略（如安全告警/倒车影像/车控面板如何抢占高于 `TYPE_APPLICATION_OVERLAY` 的系统层）。
- **实战排查与避坑**：① `BadTokenException: Unable to add window -- token null is not valid` 逐因定位；② 悬浮窗设了 `TYPE_APPLICATION_OVERLAY` 却依然被状态栏/通知横幅/系统弹窗遮挡的层级真相；③ `SYSTEM_ALERT_WINDOW` 在 Android 12+ 非信任触控（untrusted touch）拦截。

#### 第 3 章：`addWindow` 上屏与输入焦点闭环
- **开篇工程问题**：窗口加入 WMS 后，怎么变成屏幕上的像素？为什么有的弹窗一弹出就把后面页面的返回键和触摸全拦截了，有的却能让底层页面继续滑动？为什么 Activity 关闭时忘记关 Dialog 会报 `WindowLeaked`？
- **小节拆解**：
  - `3.1` `addWindow` 到首次绘制：`ViewRootImpl.setView()` → `requestLayout()` 抢先占坑 → `mWindowSession.addToDisplayAsUser()` → 首次 `performTraversals()` 中的 `relayoutWindow()` 获取 `SurfaceControl` 并绑定 BLAST（止步于 Surface 挂树契约，SF 内部细节外链）
  - `3.2` 窗口标志与输入焦点闭环（适度加深）：`LayoutParams.flags`（`FLAG_NOT_FOCUSABLE`、`FLAG_NOT_TOUCH_MODAL`、`FLAG_WATCH_OUTSIDE_TOUCH`、`FLAG_NOT_TOUCHABLE`、`FLAG_DIM_BEHIND`、`FLAG_ALT_FOCUSABLE_IM`）如何经 `WindowState` / `InputMonitor` 填充进 `InputWindowHandle` 同步给 `InputDispatcher`，从而精确决定**谁拿按键焦点、谁收窗外点击、谁穿透触摸**
  - `3.3` 窗口销毁与 `WindowLeaked` 审计：`removeView` / `removeViewImmediate` 差异、`ActivityThread.handleDestroyActivity()` 调用 `WindowManagerGlobal.closeAll()` 扫描残留 `ViewRootImpl` 并打印 `WindowLeaked` 的真实源码链
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/view/ViewRootImpl.java`（`setView`、`performTraversals`、`relayoutWindow`、`die`/`doDie`）
  - `frameworks/base/services/core/java/com/android/server/wm/WindowManagerService.java`（`addWindow`、`relayoutWindow`、`removeWindow`）
  - `frameworks/base/services/core/java/com/android/server/wm/InputMonitor.java`（`populateInputWindowHandle`、`updateInputWindows`）
  - `frameworks/base/services/core/java/com/android/server/wm/WindowState.java`（`canReceiveKeys`、`getTouchableRegion`）
  - `frameworks/base/core/java/android/view/WindowManagerGlobal.java`（`removeView`、`closeAll`）
- **Mermaid 图**：`addView → addWindow → relayoutWindow → 上屏` 时序图 + `LayoutParams.flags → InputWindowHandle → InputDispatcher` 焦点与触摸路由判定图
- **车机差异提示**：车机多 Display 焦点（per-display focus）与旋钮/方向盘硬按键焦点路由对弹窗 `FLAG_NOT_FOCUSABLE` 的敏感性。
- **实战排查与避坑**：① 弹窗弹出后点击外部既不关闭也无法穿透操作底层页面；② `Activity has leaked window DecorView` 日志定位与 `removeViewImmediate` 竞态崩溃；③ 弹窗里 `EditText` 弹不出软键盘（`FLAG_NOT_FOCUSABLE` / `FLAG_ALT_FOCUSABLE_IM` 踩坑）。

---

### 第二卷：应用内弹窗篇（Dialog / DialogFragment / PopupWindow）

> 目标：在第一卷的窗口底座之上，看清应用进程内部三种最常用弹窗是如何分别复用或绕开 `PhoneWindow`、如何锚定 Token 与生命周期、以及为什么交互表现大相径庭。

#### 第 4 章：`Dialog` 与 `AlertDialog` 原理
- **开篇工程问题**：`Dialog` 为什么不能传入 `ApplicationContext`，但传入 `Activity` 却不需要手动设置 `LayoutParams.token`？`Dialog` 看起来像个小号 `Activity`，它底层到底和 `Activity` 共用了多少东西？
- **小节拆解**：
  - `4.1` 构造期装配：为何 `Dialog` 内部自己 `new PhoneWindow(context)`，却从 `context.getSystemService(WINDOW_SERVICE)` 拿到 **Activity 的 `WindowManagerImpl`**（自带 `mParentWindow` → 自动借用 Activity 的 `appToken`）
  - `4.2` `show()` 全链路：`dispatchOnCreate` → `onStart` → 懒构建 `DecorView` → `mWindowManager.addView(mDecor, l)` → 窗口类型为 `TYPE_APPLICATION`（默认 2），与 Activity 共享同一个 `ActivityRecord` 容器但高于其主窗口
  - `4.3` 交互与关闭闭环：`Dialog` 实现 `Window.Callback` 接管返回键与窗外点击（`shouldCloseOnTouch`）、`dismiss()` 与异步 `mDismissAction` / `cancel()` 差异、以及 `Activity.finish()` 时为何会触发 `WindowLeaked`
  - `4.4` `AlertDialog` 与 `AlertController` 架构：Builder 模式如何把参数缓存在 `AlertParams`，延迟到 `create()/show()` 时通过 `AlertController.installContent()` 装配布局、按钮与列表
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/app/Dialog.java`（构造器、`show`、`dismiss`、`dismissDialog`、`onTouchEvent`、`onBackPressed`）
  - `frameworks/base/core/java/android/app/AlertDialog.java`（`Builder`、`onCreate`）
  - `frameworks/base/core/java/com/android/internal/app/AlertController.java`（`AlertParams.apply`、`installContent`、`setupView`）
  - `frameworks/base/core/java/android/view/WindowManagerImpl.java`（`mParentWindow.adjustLayoutParamsForSubWindow` 联动回顾）
- **Mermaid 图**：`Dialog` 借用 Activity `WindowManagerImpl` 与 Token 的对象链路图 + `Dialog.show()` 到 `dismiss()` 生命周期状态机
- **车机差异提示**：车机主题与圆角/暗黑模式覆盖对 `Dialog` 默认 `ContextThemeWrapper` 包装的影响；车机驾驶态下系统策略对普通应用弹窗的遮挡/限制。
- **实战排查与避坑**：① `Activity` 销毁后异步回调 `dialog.show()` 抛 `BadTokenException: is your activity running?`；② `dialog.dismiss()` 报 `View not attached to window manager`；③ 自定义 Dialog 宽度永远填不满屏幕（`DecorView` padding 与 `Window.setBackgroundDrawable` 根因）。

#### 第 5 章：`DialogFragment` 托管与重建机制
- **开篇工程问题**：Google 为什么强烈推荐用 `DialogFragment` 替代裸 `Dialog`？屏幕旋转或车机分屏尺寸变化时，`Dialog` 会直接消失甚至泄漏，而 `DialogFragment` 是怎么做到自动重建并恢复状态的？
- **小节拆解**：
  - `5.1` 本质定位：`DialogFragment` 不是新的窗口类型，而是用 **Fragment 生命周期与事务系统** 托管一个 `Dialog` 实例（组合优于继承）
  - `5.2` 双路径视图装载：`onCreateDialog()`（定制 `Dialog`/`AlertDialog`）与 `onCreateView()`（把自定义 View 塞进默认 `Dialog.setContentView()`）的源码分支与混用陷阱（为什么同时覆写两者容易崩溃或丢失标题栏）
  - `5.3` `show()` 与配置变更重建：`show()` 本质是提交 `FragmentTransaction.add()`；宿主重建时 `FragmentManager` 恢复 `DialogFragment`，在 `onGetLayoutInflater` → `prepareDialog` 重新 `onCreateDialog` 并通过 `onSaveInstanceState` 恢复 `mDialog.onSaveInstanceState()`
  - `5.4` 销毁与防泄漏：`onDestroyView()` 自动解除 `Dialog` 并置空引用，彻底规避 `WindowLeaked`；以及经典的 `Can not perform this action after onSaveInstanceState` 异常根因（`commit` vs `commitAllowingStateLoss`）
- **本地源码核验锚点**：
  - `X:fragment/fragment/src/main/java/androidx/fragment/app/DialogFragment.java`（`show`、`onCreate`、`onGetLayoutInflater`、`prepareDialog`、`onStart`、`onSaveInstanceState`、`onDestroyView`、`dismissInternal`）
  - `X:fragment/fragment/src/main/java/androidx/fragment/app/FragmentManager.java`（`checkStateLoss`、`enqueueAction` 关键判断）
  - （参照对比）`frameworks/base/core/java/android/app/DialogFragment.java`（已废弃框架版，简要说明为何迁移 AndroidX）
- **Mermaid 图**：`DialogFragment` 生命周期与内部 `Dialog` 生命周期双轨对齐时序图（含配置变更重建分支）
- **车机差异提示**：车机多屏切换、昼夜模式切换（`uiMode` 配置变更）与分屏动态调整触发 `DialogFragment` 重建时，若把不可序列化回调（Lambda/Listener）直接塞给 `DialogFragment` 成员变量的常见空指针坑。
- **实战排查与避坑**：① 后台回调里调用 `dialogFragment.show()` 触发 `IllegalStateException: Can not perform this action after onSaveInstanceState`；② `onCreateDialog()` 里重复调用 `getView()` 或把 `Dialog` 内部 listener 绑定丢失导致旋转后按钮无响应；③ `mShowsDialog = false` 嵌入模式与弹窗模式混用。

#### 第 6 章：`PopupWindow` 子窗口与定位机制
- **开篇工程问题**：同样是在页面上“弹出一块区域”，为什么 `PopupWindow` 既不继承 `Dialog` 也不创建 `PhoneWindow`？为什么有时按返回键关不掉 `PopupWindow`，有时点外部又能穿透到下层？
- **小节拆解**：
  - `6.1` 轻量容器结构：不走 `PhoneWindow` 与 `Window.Callback`，直接组装 `PopupDecorView` +（可选）`PopupBackgroundView`，由 `WindowManager.addView()` 直接挂入 WMS
  - `6.2` SubWindow 令牌本质：窗口类型默认为 `TYPE_APPLICATION_PANEL`（`1000`），`LayoutParams.token` **必须取自锚点 View 所在父窗口的 `View.getWindowToken()`**（而不是 Activity 的 `appToken`！）——彻底解释为何在 `onCreate()` 里直接 `showAtLocation()` 会报 `BadTokenException`
  - `6.3` 锚定定位与屏幕边界裁切：`showAsDropDown()` 与 `showAtLocation()` 的坐标换算（`findDropDownPosition`、自动上下翻转 `tryFitVertical`、水平纠偏 `tryFitHorizontal`、`isClippingEnabled`）
  - `6.4` 焦点、背景与返回键行为解密：结合第 3 章 `InputWindowHandle` 知识，逐行拆解 `computeFlags()` 中 `mFocusable`、`mTouchable`、`mOutsideTouchable`、`mBackground` 如何组合出 `FLAG_NOT_FOCUSABLE` / `FLAG_WATCH_OUTSIDE_TOUCH`，解释“Android 6.0 前后为何是否设置 background 会影响返回键与外部点击”
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/widget/PopupWindow.java`（`showAtLocation`、`showAsDropDown`、`preparePopup`、`invokePopup`、`createPopupLayoutParams`、`computeFlags`、`findDropDownPosition`、`PopupDecorView`、`dismiss`）
  - `frameworks/base/services/core/java/com/android/server/wm/WindowManagerService.java`（`addWindow` 中 SubWindow 查找父 `WindowState` 的校验分支）
- **Mermaid 图**：`PopupWindow` 与 `Dialog` 窗口挂树层级对比图（SubWindow 挂父 `WindowState` vs AppWindow 挂 `ActivityRecord`）+ `computeFlags()` 标志位组合真值/状态流图
- **车机差异提示**：车机旋钮焦点导航（D-Pad/Rotary）下 `PopupWindow` 设 `focusable=false` 导致无法聚焦、或锚点位于沉浸式系统栏边缘时的裁切问题。
- **实战排查与避坑**：① 在 `Activity.onCreate()` 调用 `showAtLocation` 报 `BadTokenException: token null is not valid`（父窗口尚未 `attach` 完成）；② `PopupWindow` 弹出后点返回键直接退出了 `Activity` 而不是关闭弹窗；③ 列表滚动或锚点 View 移除后 `PopupWindow` 悬空残留。

---

### 第三卷：跨进程系统托管篇（Toast 与 Notification）

> 目标：跨出应用进程边界，看清系统是如何用 `NotificationManagerService`（NMS）统一接管调度、节流、鉴权，并把“屏幕渲染权”转移给 `SystemUI`（及车机 `CarNotification`）系统窗口的。

#### 第 7 章：`Toast`：横跨 NMS 与 WindowManager 的混血机制
- **开篇工程问题**：`Toast` 看起来像个迷你无焦点弹窗，为什么调用 `Toast.makeText(...).show()` 时应用没有直接调 `WindowManager.addView()`，反而跨进程找了 `NotificationManagerService`？为什么 Android 11 以后在后台弹自定义 View `Toast` 突然不显示了？
- **小节拆解**：
  - `7.1` 双重身份架构：应用端 `Toast` + 回调桩 `TN`（`ITransientNotification.Stub`）负责请求入队；`NMS` 维护全局 `mToastQueue` 统一排队、去重、速率限制与超时调度（`SHORT` 2s / `LONG` 3.5s）
  - `7.2` Android 11+ 的架构大裂变：**TextToast（纯文本）与 CustomToast（自定义 View）分道扬镳**
    - 纯文本 Toast：应用不再在本进程建窗，NMS 直接通过 `StatusBarManagerInternal.showToast()` 交由 **SystemUI 的 `ToastUI` + `ToastPresenter`** 在系统进程用 `TYPE_TOAST` 代画；
    - 自定义 View Toast：仍回调应用进程 `TN.handleShow()` → 本进程 `WindowManager.addView()`（携带 NMS 下发的 `Binder` windowToken）——但被 Android 11+ 严格禁止在后台弹出
  - `7.3` 令牌授权与生命周期安全：为什么裸写 `TYPE_TOAST` 会被 WMS 拒绝，而经 NMS 走一圈就能通过 `WMS.addWindowToken()` 合法上屏；超时后 NMS 自动 `cancelToastLocked` 并 `removeWindowToken()`，天然杜绝流氓常驻
  - `7.4` 经典误区拆解：子线程弹 Toast 为什么需要 `Looper.prepare()`（TextToast vs CustomToast 在 A11+ 的行为变化）、关闭应用通知权限为何连 Toast 一起被屏蔽
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/widget/Toast.java`（`show`、`TN`、`makeText`）
  - `frameworks/base/core/java/android/widget/ToastPresenter.java`（`createLayoutParams`、`show`、`hide`）
  - `frameworks/base/services/core/java/com/android/server/notification/NotificationManagerService.java`（`enqueueTextToast`、`enqueueToast`、`showNextToastLocked`、`scheduleDurationReachedLocked`、`ToastRecord` / `TextToastRecord` / `CustomToastRecord`）
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/toast/ToastUI.java`（`showToast`、`hideToast`）
- **Mermaid 图**：TextToast（SystemUI 代画）vs CustomToast（应用进程 `TN` 回弹）双轨时序对比图
- **车机差异提示**：AAOS `CarSystemUI` 对 Toast 展示位置、字体字号与驾驶态可见性的定制覆盖。
- **实战排查与避坑**：① 关掉通知权限后应用内所有 Toast 静默消失（NMS `areNotificationsEnabledForPackage` 拦截）；② 后台 Service 弹自定义 Toast 无报错却静默丢弃（logcat `Blocking custom toast from package ... due to package not in the foreground`）；③ 连续高频 `toast.show()` 被 NMS 速率限制（`mToastRateLimiter`）或排队延迟数十秒。

#### 第 8 章：`Notification` 投递与 NMS 裁决链路
- **开篇工程问题**：同样调用 `NotificationManager.notify()`，为什么有的通知石沉大海、有的只安静躺在下拉栏、有的却能响铃震动甚至弹横幅？从 `notify()` 到真正获准发布，服务端 `NMS` 到底做了哪些铁面无私的裁决？
- **小节拆解**：
  - `8.1` 应用端准备与体检：`Notification.Builder` 构造不可变数据载荷（非 View 树！）→ `NotificationManager.notify()` 三跳转发 + `fixNotification()` 自动修正图标/时间/小图尺寸与 Android 13 `POST_NOTIFICATIONS` 运行时权限门禁
  - `8.2` NMS 同步段入口与八道拒绝闸门：`enqueueNotificationInternal()` 校验调用者身份、应用通知总开关、Channel 合法性、同包配额上限与频率限流
  - `8.3` NMS 异步段处理：`EnqueueNotificationRunnable` → `PostNotificationRunnable` 串行管道，**11 路 `NotificationSignalExtractor`**（Channel 重要性、勿扰 DND、优先级、分组等）综合算出最终 `importance` 与打扰决策 `buzzBeepBlinkLocked()`
  - `8.4` 特殊契约：通知组（Summary/Child 归并）、前台服务通知（`Service.startForeground()` 与 `FLAG_FOREGROUND_SERVICE` 的绑定关系及 Android 13+ 允许用户滑动清除的变化）
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/app/Notification.java`（`Builder`、模板结构、`FLAG_*`）
  - `frameworks/base/core/java/android/app/NotificationManager.java`（`notify`、`notifyAsUser`、`fixNotification`）
  - `frameworks/base/services/core/java/com/android/server/notification/NotificationManagerService.java`（`enqueueNotificationWithTag`、`enqueueNotificationInternal`、`EnqueueNotificationRunnable`、`PostNotificationRunnable`、`buzzBeepBlinkLocked`）
  - `frameworks/base/services/core/java/com/android/server/notification/NotificationRecord.java`、`RankingHelper.java`、`PreferencesHelper.java`
- **Mermaid 图**：`notify()` 跨 Binder 进入 NMS 同步八道闸门 → 异步管道（11 路提取器 + 排序 + 声光裁决）完整流程图
- **车机差异提示**：AAOS Headless System User（user 0 vs 前台驾驶用户 user 10+）场景下 `notifyAsUser` 的跨用户可见性陷阱；车机音频焦点与蜂鸣路由差异。
- **实战排查与避坑**：① Android 8+ 忘记创建 `NotificationChannel` 或 Channel 一旦创建后代码里修改 `IMPORTANCE` 不生效（被 `PreferencesHelper` 持久化锁定）；② Android 13 targetSdk=33 未申请 `POST_NOTIFICATIONS` 静默被拒；③ 高频刷新下载进度条触发 NMS 限流或把 SystemUI 卡顿。

#### 第 9 章：`Notification` 系统渲染与交互闭环
- **开篇工程问题**：应用明明只传了一个 `Notification` Parcelable 数据对象，SystemUI 是怎么把它变成下拉栏里精美卡片的？应用传入的自定义布局 `RemoteViews` 明明是个跨进程对象，为什么既能渲染又不能在里面写任意自定义 View？点击通知按钮怎么又回调回了应用进程？
- **小节拆解**：
  - `9.1` 从 NMS 到 SystemUI 的跨进程分发：`ManagedServices` 广播给已注册的 `NotificationListener`（`SystemUI` 也是特权 Listener 之一！）→ `GroupCoalescer` → `NotifCollection` 生成 `NotificationEntry` 并驱动 Android 13 新版 `NotifPipeline` 协调器管线
  - `9.2` `RemoteViews` 跨进程绘制的本质：不是传 `View`，而是录制**序列化操作指令列表（`Action`：`ReflectionAction` / `SetOnClickResponse` 等）**；SystemUI 在自己进程里 `apply()` 回放指令并执行 `@RemoteView` 白名单校验与安全资源加载（防范跨进程注入与 OOM）
  - `9.3` 承载通知的系统窗口：`NotificationShadeWindowControllerImpl` 通过 `WindowManager.addView()` 创建 `TYPE_NOTIFICATION_SHADE`（2040）常驻系统窗口，通知卡片本质是这个**单一系统窗口内 RecyclerView/Stack 里的子 View**（而非每条通知一个独立 WMS 窗口！）
  - `9.4` 交互回环：`NotificationClicker` / `NotificationRemoteInputManager` 触发 `PendingIntent.send()`，由 AMS/ATMS 以**原发送应用的 UID/权限身份**跨进程唤起 Activity/Service/Broadcast 或回传直接回复（Direct Reply），再通知 NMS 清理 `FLAG_AUTO_CANCEL` 通知
- **本地源码核验锚点**：
  - `frameworks/base/core/java/android/widget/RemoteViews.java`（`Action` 录制、`apply`、`inflateView`、`@RemoteView` 校验）
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/NotificationListener.java`
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/notification/collection/NotifCollection.java`、`NotifPipeline.java`
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/shade/NotificationShadeWindowControllerImpl.java`（`TYPE_NOTIFICATION_SHADE` 窗口参数）
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/notification/NotificationClicker.java`、`StatusBarNotificationActivityStarter.java`
- **Mermaid 图**：NMS → SystemUI `NotifPipeline` → `RemoteViews.apply()` → `TYPE_NOTIFICATION_SHADE` 窗口渲染 + `PendingIntent` 点击回环时序图
- **车机差异提示**：AAOS 通知中心面板（`CarNotificationViewAdapter`）模板化约束远强于手机，禁止第三方随意塞复杂 `RemoteViews` 以防驾驶分心。
- **实战排查与避坑**：① `RemoteViews` 塞入自定义 View 或超大 Bitmap 导致 `Bad notification posted` / `TransactionTooLargeException`；② `PendingIntent` 在 Android 12+ 漏配 `FLAG_IMMUTABLE` / `FLAG_MUTABLE` 崩溃，或多条通知复用相同 `requestCode` 导致点击全部跳到最后一条的 Extras 覆盖坑。

#### 第 10 章：横幅通知（HUN）与车机 AAOS 通知架构
- **开篇工程问题**：用户没下拉通知栏时，横幅通知（Heads-Up Notification）直接盖在当前应用顶部几秒后自动收回——它和悬浮窗 `Dialog` / `Overlay` 有什么区别？而在 AAOS 车机上，为什么手机那套 `HeadsUpCoordinator` 源码完全没走，车机却另起炉灶用独立窗口弹横幅？
- **小节拆解**：
  - `10.1` 手机 AOSP 横幅触发裁决：`NotificationInterruptStateProviderImpl.shouldHeadsUp()` 的严苛条件链（Channel `IMPORTANCE_HIGH` + 亮屏未锁屏 + 非 DND 抑制 + 非刚收回冷却）
  - `10.2` 手机 HUN 的窗口精巧设计：**依然复用 `NotificationShadeWindow` 这一张系统窗口**，靠 `StatusBarHeadsUpChangeListener` 切换可见性与 `StatusBarTouchableRegionManager` 动态收窄可触摸区域（`TOUCHABLE_INSETS_REGION`），让卡片区域响应点击滑动、下方空白完全穿透给底层 App！随后由 `AlertingNotificationManager` / `HeadsUpManagerPhone` 计时收回
  - `10.3` 车机 AAOS 第二套实现（`CarNotificationLibrary`）：`CarNotificationListener` → `PreprocessingManager`（分组、驾驶限制裁剪）→ `CarHeadsUpNotificationManager` → `CarHeadsUpNotificationContainer` **直接调用 `WindowManager.addView()` 创建独立车机横幅系统窗口**，并配合 `Beeper` 发声与车机 UXR（驾驶分心优化策略）裁决
  - `10.4` 手机 SystemUI HUN vs 车机 CarNotification HUN 逐项对照表（窗口形态、触控穿透方式、声音触发者、生命周期与驾驶安全策略）
- **本地源码核验锚点**：
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/notification/interruption/NotificationInterruptStateProviderImpl.java`
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/notification/collection/coordinator/HeadsUpCoordinator.kt`
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/policy/HeadsUpManager.java`、`AlertingNotificationManager.java`
  - `frameworks/base/packages/SystemUI/src/com/android/systemui/statusbar/phone/StatusBarTouchableRegionManager.java`
  - `packages/apps/Car/Notification/src/com/android/car/notification/CarHeadsUpNotificationManager.java`、`CarNotificationListener.java`、`PreprocessingManager.java`、`Beeper.java`
  - `packages/apps/Car/Notification/src/com/android/car/notification/headsup/CarHeadsUpNotificationContainer.java`
- **Mermaid 图**：手机 HUN（复用 Shade 窗口 + 动态 `TouchableRegion` 穿透）vs 车机 HUN（独立 `CarHeadsUpNotificationContainer` 系统窗口）双架构对照图
- **车机差异提示**：本章核心即车机与手机对照，同时补充车机 `fullScreenIntent`（如来电）与普通 HUN 在行车态（Moving）与驻车态（Parked）的差异表现（含 A14 `USE_FULL_SCREEN_INTENT` 权限收紧注记）。
- **实战排查与避坑**：① 配了 `IMPORTANCE_HIGH` 仍不弹横幅（锁屏、DND、车机 `PreprocessingManager` 过滤、缺声音/震动或应用在前台抑制）；② HUN 弹出后底层画面无法滑动（车机定制窗口漏配 `FLAG_NOT_TOUCH_MODAL` / `TouchableRegion` 异常）；③ 横幅不自动消失或驻留时长不符预期（`CAR_HUN` 类别配置与 `fullScreenIntent` 延长机制）。

---

### 第四卷：辨析与选型篇

> 目标：把前三卷拆散在十个章节里的源码真相，收敛为一张可背、可查、可直接指导架构设计的七维矩阵与决策树。

#### 第 11 章：八大形态本质全景对比
- **开篇工程问题**：面试官或架构评审最常追问——“同样是在屏幕上盖出一块内容，WindowManager 悬浮窗、Dialog、DialogFragment、PopupWindow、Toast、Notification、HUN 到底本质区别是什么？”
- **小节拆解**：
  - `11.1` **终极七维对照总表**：横向对比 **WindowManager 裸应用窗口 / System Overlay / Dialog / DialogFragment / PopupWindow / Toast(Text vs Custom) / Notification(栏内) / HUN(手机 vs 车机)** 在七个底层维度上的源码级差异：
    1. 所在进程与绘制者（App 进程 vs SystemUI 进程）
    2. `Window` / `PhoneWindow` 有无与根视图结构
    3. `WindowToken` 来源与归属校验（`ActivityRecord` / 父 `WindowState` / 隐式 Token / NMS 下发 Token / 系统常驻 Token）
    4. 窗口类型区间与最终 Z-Order 层级位置
    5. 生命周期宿主与配置变更存活性
    6. 焦点、返回键、触摸穿透与软键盘（IME）交互机制
    7. 后台弹出能力、权限门禁与系统管控程度
  - `11.2` 三条核心分水岭提炼：
    - 分水岭一：**是否走 `WindowManager.addView()` 由本进程自建窗口**（应用自画 vs Notification/TextToast 系统代画）
    - 分水岭二：**Token 绑在谁身上**（绑 `Activity` / 绑父窗口 / 脱离 Activity 由系统发证）
    - 分水岭三：**独立 WMS 窗口 vs 共享系统窗口的子 View**（Overlay/Dialog/车机 HUN vs 通知栏卡片/手机 HUN）
  - `11.3` 延伸家族一句话归位：`AlertDialog`、`AppCompatDialog`、`MaterialAlertDialog`、`BottomSheetDialog`、`Snackbar`（纯父布局 View 树注入，根本不是新窗口！）、`Dialog 主题 Activity`（独立 `ActivityRecord` + 应用窗口）、`Compose Dialog/Popup`、`Bubbles` 在光谱中的精确落点。
- **Mermaid 图**：八大形态 + 延伸家族的“进程归属 × 窗口独立性”四象限落位图
- **实战排查与避坑**：破除 5 个高频错误直觉（如“Notification 每条都是一个 Window”、“Snackbar 是强化版 Toast”、“Dialog 比 Activity 层级高是因为它是系统窗口”、“DialogFragment 用了新窗口类型”）。

#### 第 12 章：工程选型决策树与高频坑位总图
- **开篇工程问题**：回到全书开篇的「高优先级提醒」需求——在手机端和车机端，面对“需要强打断 / 需要跟随锚点 / 后台可触达 / 跨页面常驻 / 必须可输入 / 满足车机驾驶安全”不同约束时，如何 10 秒做出零返工的选型？
- **小节拆解**：
  - `12.1` 工程选型决策树（Mermaid 完整决策流）：按「是否允许后台/跨应用 → 是否需强交互/阻塞 → 是否需锚定局部控件 → 是否需跨配置变更存活」四问直达最优解
  - `12.2` 五大跨组件工程难题专题：
    1. **后台弹出与跨页常驻**（Android 10+ 后台启动 Activity 限制、A11+ 后台 CustomToast 拦截、Overlay 权限成本、Notification + HUN / FSI 正道）
    2. **多弹窗叠加与层级打架**（Dialog 盖 PopupWindow、系统弹窗盖 Overlay、多 Dialog 叠罗汉时的返回键顺序）
    3. **软键盘（IME）联动避坑**（Dialog / PopupWindow / Overlay 内嵌 `EditText` 无法拉起 IME 或被键盘遮挡的 `flags` 组合配方）
    4. **内存泄漏与 `WindowLeaked` 全景审计**（匿名 Listener、异步回调未判 `isFinishing/isDestroyed`、全局单例持 Activity Context）
    5. **车机 AAOS 专项设计准则**（驾驶态 UXR 约束、多屏 Display 指定、Headless User 通知路由、系统级安全告警层级规划）
- **Mermaid 图**：端到端工程选型决策树流程图 + 弹窗/通知高频崩溃与无响应故障归因总图

---

### 第五卷：实践与附录

#### `01-端到端排查与验证手册.md`
- **定位**：完全对标 [Android分区与镜像/06-实践与附录/01-端到端验证手册.md](../../others/framework/Android分区与镜像/06-实践与附录/01-端到端验证手册.md)，按现场故障现象切入，提供可直接复制执行的 `adb shell dumpsys` 观测方法、关键输出字段解读与高频误判纠偏：
  - **场景一：窗口不见了 / 被遮挡 / 报 `BadTokenException`**（`dumpsys window windows`、`dumpsys window containers`、`dumpsys window tokens` 看层级树、Token、可见性与 `mViewVisibility`）
  - **场景二：弹窗抢焦点 / 点击穿透异常 / 返回键与软键盘失效**（`dumpsys input`、`dumpsys window displays` 核对 `FocusedWindow`、`TouchableRegion` 与 `InputWindowHandle.inputConfig`）
  - **场景三：Toast 不显示或严重延迟**（`dumpsys notification --noredact` 查 `ToastQueue`、应用通知总开关与 logcat 拦截关键词）
  - **场景四：通知发了看不见 / 不响 / 不弹横幅 HUN**（`dumpsys notification` 查 `NotificationRecord`、`importance`、`Channel`、`DND` 抑制原因；`dumpsys activity service com.android.systemui` / 车机 `CarNotification` 查 HUN 裁决日志）
  - **场景五：窗口泄漏与悬浮窗权限排查**（`dumpsys window windows` 查残留 `DecorView`、`appops get <pkg> SYSTEM_ALERT_WINDOW`）

#### `02-附录A-全书术语表.md`
- 按主题分组（窗口与 WMS 术语、弹窗组件术语、通知与 SystemUI 术语、车机 AAOS 术语），每条给出一句话精准定义并直链正文对应章节。

#### `03-附录B-高频dumpsys与排障命令速查.md`
- 按“查窗口树 / 查焦点与输入 / 查通知与 Channel / 查 Toast 与悬浮窗权限 / 动态调调试日志”五大场景整理的一页速查命令表。

#### `04-题库沉淀计划.md`
- 沿用 [Android分区与镜像/06-实践与附录/05-题库沉淀计划.md](../../others/framework/Android分区与镜像/06-实践与附录/05-题库沉淀计划.md) 的成熟流程与验收标准（读完一章出该章题、覆盖式对照去重、依据行落真源码），提前映射本系列各章在 `knowledge-base/` 的落点册：
  - 第 1–3 章（WM/WMS/输入焦点）→ `knowledge-base/01-android/08-界面与窗口/03-窗口对象与层级.md`、`04-WMS架构与布局.md`
  - 第 4、6 章（Dialog / PopupWindow）→ `knowledge-base/01-android/08-界面与窗口/03-窗口对象与层级.md`（或视体量独立增补）
  - 第 5 章（DialogFragment）→ `knowledge-base/01-android/06-应用框架/04-Fragment与页面架构.md`
  - 第 7–9 章（Toast / Notification）→ `knowledge-base/01-android/14-平台服务/02-通知服务.md`
  - 第 10 章（HUN & AAOS 通知）→ `knowledge-base/01-android/14-平台服务/02-通知服务.md` + `08-界面与窗口/07-车机界面.md` / `08-驾驶安全.md`
  - 第 11–12 章与排查手册 → `knowledge-base/01-android/08-界面与窗口/10-界面排查与辅助服务.md` 及对应主题册

---

## 6. 单章统一写作规范（对标《Android 分区与镜像》）

每章正文严格遵循同一节拍，目标篇幅 **250–380 行**（高密度、不灌水）：

1. **标题与开篇钩子**：`# 第 N 章 标题：副标题`，用 1–2 段真实工程现象/线上异常引出本章要回答的核心问题（加粗标出），并说明本章在全书坐标中的位置。
2. **核心原理小节（`N.1` ~ `N.4`）**：
   - 每个小节先给**粗体一句话结论**，再展开机制逻辑；
   - 原理叙述与本地源码片段自然融合（附精确 `file:line`），不搞“前半篇纯文字、后半篇贴千行源码”的割裂结构；
   - 每章配置 **1–2 张高信息密度 Mermaid 图**（优先 `flowchart`、`sequenceDiagram`、`classDiagram`，节点含特殊字符一律加双引号）；
   - 涉及车机差异时统一使用 `> **车机差异提示**：...` callout；涉及版本演进差异使用 `> **版本演进（A14）**：...`。
3. **实战排查与避坑指南（`N.5`）**：固定 2–3 个典型工程故障，统一按「**现象 → 根因 → 排查命令/日志特征 → 结论**」四行结构编写。
4. **本章核心要点（`N.6`）**：3–5 条编号总结 + 1 段向下一章的自然过渡。
5. **章末导航条**：`[← 上一章：...](...) | [返回总目录](../README.md) | [下一章：... →](...)`。

---

## 7. 分阶段执行计划与验收门禁

本计划获批后，按以下 6 个阶段逐卷交付，**每完成一个阶段即停下来过一遍验收门禁并向你汇报**，确认口径无误后再推进下一卷：

| 阶段 | 产出内容 | 关键前置与核验动作 |
| --- | --- | --- |
| **Phase 0：骨架与源码预扫** | 搭建目录树，编写初版 `README.md` 与 `00-全书导读.md` | 核对 `/home/liang/Project/AAOS13`、`AndroidLibs/androidx`、`Android_14.0.0_r9` 中全部核心类路径真实存在，建立全书源码锚点台账 |
| **Phase 1：第一卷《窗口底座篇》** | 第 1、2、3 章 | 实读 `PhoneWindow` / `WindowManagerGlobal` / `ViewRootImpl` / `WMS` / `PhoneWindowManager` / `InputMonitor` 源码拿精确行号；核对与 `AAOS13-addWindow全链路分析.md` 一致性 |
| **Phase 2：第二卷《应用内弹窗篇》** | 第 4、5、6 章 | 实读 `Dialog` / `AlertDialog` / `AlertController` / `X:DialogFragment` / `PopupWindow` 源码拿精确行号；确保三者对比口径与第一卷严格闭环 |
| **Phase 3：第三卷《系统托管篇》** | 第 7、8、9、10 章 | 实读 `Toast` / `ToastPresenter` / `ToastUI` / `NMS` / `RemoteViews` / `SystemUI` / `CarNotification` 源码拿精确行号；复用并核验 `Android13横幅通知全链路解剖.md` 线索 |
| **Phase 4：第四卷《辨析与选型篇》** | 第 11、12 章 | 反向回查第 1–10 章全部断言，确保七维对照表与决策树每一格都有前文源码佐证、零自相矛盾 |
| **Phase 5：第五卷《实践与附录》与全书收尾** | 端到端排查手册、附录 A/B、题库沉淀计划；同步更新 `README.md`、`00-全书导读.md` 与 [docs/本地源码与资料索引.md](../../本地源码与资料索引.md) | 若环境允许，连本地 AAOS 13 模拟器实抓关键 `dumpsys` 片段（或按真实 Android 13 输出格式校准）；跑全书链接、Mermaid 与 `file:line` 路径核验 |

### 每阶段硬性验收清单

- [ ] **源码真实性**：所有引用路径与行号均来自本地源码树实读（无编造行号、无剥离遗漏的批注行）；
- [ ] **边界守恒**：未越界展开 SF 合成管线 / InputDispatcher C++ 全链 / Material·Compose 细节；
- [ ] **体例对齐**：具备开篇工程问题、Mermaid 图、精炼源码融合、车机差异提示、2–3 个排查避坑场景、核心要点与上下章导航；
- [ ] **交叉一致**：前后章术语、窗口类型数值、`flags` 名称、内部相对链接全部一致且可点击。
