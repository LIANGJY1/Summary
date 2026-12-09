# 第 8 章 渲染层级与透明度真相：从 WMS 到 SF 图层树

在《Android 窗口、弹窗与通知》中我们看到，WMS 在 `system_server` 里维护着一棵严密的 `WindowContainer` 树；但跨过进程边界来到 `SurfaceFlinger`，SF 根本不懂什么是 `Activity`、`Dialog` 或 `Task`，它眼里只有一棵 **`Layer` 树**。

**WMS 的窗口层级是怎么一比一镜像成 SF 的 `Layer` 树的？为什么我们在应用窗口上加了一层全屏半透明蒙层、或者一个带圆角的悬浮卡片，整台设备的 GPU 负载和掉帧率就会瞬间翻倍？** 本章从跨进程树映射讲到 `VisibleRegion` 遮挡剔除，还原渲染层级与透明度的底层代价。

---

## 8.1 跨进程树镜像：WMS `WindowContainer` ⇄ SF `Layer` 树

**WMS 中的每一个 `WindowContainer` 节点（`DisplayArea`、`Task`、`ActivityRecord`、`WindowState`）在创建时，都会同步向 `SurfaceFlinger` 申请一个对应的 `SurfaceControl`（容器 Layer 或画布 Layer），并通过 `Transaction` 保持完全一致的父子拓扑。**

在 `frameworks/base/services/core/java/com/android/server/wm/WindowStateAnimator.java:291` 与 `435` 中，每个 `WindowState` 通过 `createSurfaceLocked()` 创建自己的 `WindowSurfaceController`（对应 SF 里的 `BufferStateLayer`）；而上层的 `Task`、`ActivityRecord`、`DisplayArea` 则各自持有一个只管分组、不带像素缓冲的 **Container Layer**。

```mermaid
flowchart LR
    subgraph WMS["system_server: WMS WindowContainer 树"]
        W_DC["DisplayContent"] --> W_DA["DisplayArea (Tokens/Task)"]
        W_DA --> W_Task["Task"]
        W_Task --> W_AR["ActivityRecord"]
        W_AR --> W_Act["WindowState (Activity)"]
        W_AR --> W_Dlg["WindowState (Dialog)"]
    end

    subgraph SF["SurfaceFlinger: Layer 树"]
        S_DC["Container Layer: DisplayContent"] --> S_DA["Container Layer: DisplayArea"]
        S_DA --> S_Task["Container Layer: Task"]
        S_Task --> S_AR["Container Layer: ActivityRecord"]
        S_AR --> S_Act["BufferStateLayer: Activity"]
        S_Act --> S_SV["BufferStateLayer: SurfaceView (Z=-2)"]
        S_AR --> S_Dlg["BufferStateLayer: Dialog (Z higher)"]
    end

    W_Act -.->|"WindowSurfaceController + Transaction"| S_Act
    W_Task -.->|"SurfaceControl reparent / setLayer"| S_Task
```

这套镜像树带来了极高的管理效率：
- **Z-Order 相对排序**：WMS 只需通过 `Transaction.setLayer()`（相对兄弟节点的整数序号）和 `setRelativeLayer()`（锚定到某个特定 Layer 之上/之下），SF 在 `SurfaceFlinger::composite()` 中调用 `mDrawingState.traverseInZOrder()`（`SurfaceFlinger.cpp:2198`）深度优先遍历即可直接得出全屏从底到顶的唯一绘制顺序；
- **动画与分屏“一动全动”**：当 `Task` 执行分屏缩放、圆角裁剪或整体平移动画时，WMS 只需通过 `SurfaceAnimator` 修改 `Task` 这个父 Container Layer 的 Matrix、Crop 和 CornerRadius，旗下所有子 Layer（包括 `Activity`、`Dialog` 以及 `SurfaceView`）在 `Layer::computeBounds()`（`Layer.cpp:337`）中自动继承父节点变换，无需逐个通知应用重绘！

---

## 8.2 透明度、遮挡剔除（Occlusion Culling）与 `VisibleRegion`

**`SurfaceFlinger` 合成性能的第一道防线不是 GPU 有多快，而是“能不画的层坚决不画”——通过从顶层向底层扫描不透明区域，被上层不透明窗口完全遮盖的底层窗口，其 `VisibleRegion` 为空，会被彻底剔除出本帧合成！**

看 `frameworks/native/services/surfaceflinger/Layer.cpp:408` 与 `488`：

```cpp
const bool opaque = isOpaque(drawingState);
...
// 只有像素格式不透明、未使用圆角裁剪且 alpha == 1.0 时，图层才具备完整遮挡能力
isOpaque(drawingState) && !usesRoundedCorners && getAlpha() == 1.0_hf;
```

第 488 行的判断条件直接点破了“为什么透明与圆角会拖垮性能”的真相：
1. **不透明图层触发遮挡剔除**：假设顶层弹了一个全屏不透明的设置页（`opaque == true` 且 `alpha == 1.0` 且无圆角），SF 从上往下遍历计算可见区域时，会发现下方的主桌面、底层视频 `SurfaceView` 和壁纸被它严严实实盖住了——于是这些底层图层的 `VisibleRegion` 直接算作空集，**既不送给 HWC，也不送给 GPU，零功耗跳过**；
2. **一旦变为半透明或带圆角/阴影**：只要顶层窗口设为 `PixelFormat.TRANSLUCENT`、`alpha < 1.0`、甚至只是加了全屏圆角（`usesRoundedCorners`），`isOpaque` 瞬间判假！SF 认为“透过这个半透明层能看见下面”，被迫把下面原本该被剔除的 3–4 个图层**全部重新拉入本帧合成栈**做 Alpha 混合（Porter-Duff SrcOver）；
3. **透明通道的隐性传染**：许多应用为了方便做过渡动画，在 `AndroidManifest.xml` 里给全屏 `Activity` 配了 `android:windowIsTranslucent="true"`，虽然肉眼看起来页面背景是纯白的，但因为窗口 `PixelFormat` 被设成了 `TRANSLUCENT`，SF 依然无法信任它是不透明的，导致背后被盖住的 Launcher 桌面和壁纸每帧都在陪跑合成！

> **车机差异提示**：车机 HMI 界面极度热衷于全屏半透明磨砂面板、带实时背景高斯模糊（`setBackgroundBlurRadius`）的空调控制条以及全局悬浮球。在车机上，**每一层全屏半透明或实时模糊不仅破坏了底层导航 `SurfaceView` 的遮挡剔除，还会迫使 SF 降级到 GPU `RenderEngine`（见第 9 章）执行多轮采样模糊**，是车机滑屏掉帧与发热的头号设计诱因。

---

## 8.3 实战排查与避坑指南

### 场景 1：新页面盖住了旧页面，但旧页面的 `SurfaceView` 或壁纸依然每帧出现在合成列表里
- **现象**：打开一个看起来全屏纯黑或纯白的新页面，帧率却比平时低，功耗偏高。
- **根因**：新页面的窗口主题错误开启了 `windowIsTranslucent="true"` 或窗口 `format` 为 `TRANSLUCENT`（含 Alpha），导致 `Layer::isOpaque()` 返回 `false`，遮挡剔除失效，底层页面与壁纸持续参与合成。
- **排查命令**：
  ```bash
  adb shell dumpsys SurfaceFlinger | grep -E "Layer |isOpaque|visibleRegion|format="
  ```
  观察顶层页面 `Layer` 的 `isOpaque` 是否为 `false`，以及底层本该被遮住的图层 `visibleRegion` 是否依然非空。
- **结论**：非必要绝不给全屏 `Activity` 开启 `windowIsTranslucent`；确保全屏不透明窗口声明不透明格式（`OPAQUE`），让 SF 正常触发遮挡剔除。

### 场景 2：窗口切换或分屏动画瞬间出现层级闪烁穿帮
- **现象**：关闭 `Dialog` 或做页面跳转动画时，某帧突然闪烁露出底下的桌面或错位的子窗口。
- **根因**：WMS 在动画期间会通过 `SurfaceAnimator` 创建临时父层 `Leash` 来挂接动画图层，动画结束 `finishAnimation` 摘除 `Leash` 并 `reparent` 回原父节点时，若与应用侧新提交的 `Transaction` 相对层级设置未对齐，会导致一帧内 Z-Order 翻转。
- **排查命令**：`adb shell dumpsys SurfaceFlinger --layers` 检查动画期间是否存在残留的 `Surface(name=...) Leash` 节点及各层 `z` 值。
- **结论**：排查自定义窗口动画或分屏 `TaskOrganizer` 事务提交时序，确保 `reparent` 与 `setRelativeLayer` 原子化成对执行。

---

## 8.4 本章核心要点

1. **WMS 与 SF 树形同步**：`WindowContainer` 节点镜像为 SF Container/BufferState Layer，几何裁剪与动画沿树向下继承。
2. **Z-Order 由树遍历决定**：`traverseInZOrder()` 按父子关系与相对层号决定合成先后。
3. **遮挡剔除是合成省电第一防线**：只有同时满足不透明格式、`alpha == 1.0` 且无圆角，才能剔除下方图层；滥用 `TRANSLUCENT` 或全屏半透明模糊会瞬间拖垮全屏合成效率。

*(注：关于窗口透明混合逐帧与逐句级的底层取证，可延伸参阅 [Android 13 窗口透明与合成全链路解剖](../../Android窗口与合成/Android13窗口透明与合成全链路解剖.md)。)*

经过遮挡剔除，真正需要显示在当前屏幕上的可见图层终于筛选完毕。接下来，`VSync-sf` 到来时，`SurfaceFlinger` 面临最终抉择：哪些图层交给硬件 HWC 直接叠上去，哪些图层必须喊 GPU 出来救火？第 9 章深入 `SurfaceFlinger` 与 `CompositionEngine`。

---

[← 上一章：第 7 章 BLASTBufferQueue 与原子 Transaction](07-BLASTBufferQueue与原子Transaction.md) | [返回总目录](../README.md) | [下一章：第 9 章 SurfaceFlinger 合成引擎：HWC 与 RenderEngine →](09-SurfaceFlinger合成引擎HWC与RenderEngine.md)
