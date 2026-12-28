# 第 6 章　WM-Shell

[上一章](../01-WMS/05-锁屏窗口.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../03-Input/01-输入链路.md)

> 任务组织、嵌入与窗口转场。

## 第1节　任务组织与嵌入

**Q1: [learning] WM Shell 和 WMS 如何分工？**

WindowManagerService 维护系统窗口和任务层级，WindowManager Shell 通过系统提供的组织与转场接口实现分屏、嵌入等界面行为。

任务存在但宿主空白时，先从 dumpsys activity activities 确认任务归属，再核对 Shell 收到的任务回调和 SurfaceFlinger 图层。不能只根据 Activity 生命周期判断嵌入成功。

**Q2: [learning] TaskOrganizer 收到的 leash 有什么用？**

leash 是组织者用来控制受管理图层的 SurfaceControl 句柄。任务信息用于识别任务，句柄用于安排图层位置、父子关系与可见性。

Android 13 在 `frameworks/base/libs/WindowManager/Shell/src/com/android/wm/shell/ShellTaskOrganizer.java` 分派任务回调。核对监听器匹配、任务 ID 与当前句柄，任务消失后不应继续操作旧句柄。

**Q3: [learning] TaskView 已创建为什么仍是黑屏？**

宿主 Surface 就绪、任务出现和应用产出首帧是独立条件。TaskView 初始化回调不能证明三者都已满足。

Android 13 同目录的 TaskView.java 中，传统路径在 onTaskAppeared 检查 mSurfaceCreated，在 surfaceCreated 检查任务令牌。开启 Shell 转场时还要看进入转场和可见性事务。用两个回调的先后顺序、图层父节点和首帧时间区分故障。

**Q4: [learning] 宿主重建后如何恢复嵌入任务？**

先判断原任务仍在还是已经消失。仅 Surface 被销毁时可等待新宿主就绪后恢复关联，任务已消失才按产品策略重新启动。

模拟宿主销毁与任务退出两种顺序，分别核对 taskId、令牌和当前显示。若每次 surfaceCreated 都启动新实例，可能留下重复任务。旧监听器也要解除注册。

## 第2节　转场与多窗口

**Q5: [learning] Shell 转场为什么会卡在最后一帧？**

动画进度结束与系统收到转场完成通知是两个步骤。处理器接管转场后，必须让正常结束、取消和合并路径按约定完成。

沿 Android 13 的 `transition/Transitions.java` 核对令牌、哪个处理器接受 startAnimation、起始事务何时应用及完成回调是否返回。再查结束事务中的裁剪、透明度与父节点。

**Q6: [learning] 分屏和画中画为什么不能只改图层大小？**

图层变换可以改变视觉尺寸，但任务边界、应用配置、输入区域和焦点还需要窗口管理侧同步。

例如拖动分屏分隔条后，先在新旧边界之间选一个测试点，再对齐任务边界、应用配置、可见图层与触摸目标。拖动过程中允许临时缩放的方案要单独检查动画结束帧。若结束后仍按旧区域命中，再查任务事务与输入更新顺序。
