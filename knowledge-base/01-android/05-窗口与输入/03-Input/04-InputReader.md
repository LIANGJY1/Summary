# 事件读取与转换

> 按“基础概念与主线 → 进阶机制与源码排查”组织。

## 第一章 基础机制

**Q1: [done] Android 的 EventHub 是什么，在输入链中负责什么？**

EventHub 是 Android 输入系统中的原生组件，负责发现输入设备并读取内核上报的事件，为 InputReader 提供原始输入数据；InputReader 再按设备类别解释事件并生成 Android 输入事件。

以 Android 13 的触摸输入为例，数据按以下步骤传递：

1. **内核提供设备：**触摸驱动上报事件，Linux 输入子系统通过 evdev 暴露 `/dev/input/eventX` 设备节点。
2. **EventHub 读取：**EventHub 打开输入设备、查询设备能力，并使用 epoll 等待设备就绪；读取到 `input_event` 后，将类型、代码、值和时间等信息整理为 RawEvent。
3. **InputReader 处理：**InputReader 调用 EventHub 的 getEvents 获取 RawEvent，再根据设备类型转换为 Android 输入事件参数。
4. **InputDispatcher 分发：**InputReader 后续将事件交给监听器链，InputDispatcher 决定目标窗口并分发。EventHub 本身不负责选择目标窗口或将 MotionEvent 直接发送给应用。

EventHub 是 InputReader 使用的组件，不应把它直接等同于一条独立线程。设备是否发现、节点能否打开，以及后续事件能否转换和分发，需要分别检查。依据：Android 13 `EventHub.cpp`、`InputReader.cpp` 和 `EventHub.h`。

**Q2: [learning] Android 如何识别输入设备及其能力？**

EventHub 查询设备报告的能力，InputReader 结合设备类型、映射器和配置解释它们。设备名称只是线索，分类还取决于按键、轴和属性等能力。

配置文件可调整设备行为。实际生效结果受设备报告、配置匹配和 Android 版本共同影响。

**Q3: [learning] 阅读 EventHub 与 InputReader 源码从哪里开始？**

Android 13 可从 `frameworks/native/services/inputflinger/reader/` 下的 EventHub.cpp 和 InputReader.cpp 入手。先看设备发现、读取与事件转换，再按设备类型查看 mapper。

具体实现可能随 Android 版本和厂商分支变化，分析时应以目标设备源码及实际配置为准。

**Q4: [learning] RawEvent 中的事件时间和读取时间有什么区别？**

事件时间描述输入事件记录携带的时间，读取时间描述 EventHub 读取该记录的时间。二者之差可用于观察两次取时之间的等待，但不是完整的物理触摸延迟。

1. 输入记录的时钟和取时位置取决于设备路径与配置。
2. EventHub 填充 RawEvent 时保留事件时间，并另记读取时间。
3. 比较 trace 或其他工具的时间前，应确认时钟域和换算关系。

在 Android 13 的目标输入路径可查看 EventHub.cpp 的时间转换和 RawEvent 填充。

**Q5: [learning] EventHub 等待输入时，怎样同时发现设备变化和响应唤醒？**

Android 13 的 EventHub 使用一个 epoll 实例同时监听输入设备、设备目录变化和内部唤醒通道。

1. **设备节点：**有输入数据时通知 EventHub 读取。
2. **inotify：**观察输入设备目录的增删。
3. **唤醒管道：**让其他系统操作能够打断等待，例如请求线程退出。

设备可读只是就绪信号，InputReader 线程真正开始运行还取决于调度。依据：Android 13 EventHub.cpp。

**Q6: [learning] InputReader 怎样把多条原始触摸记录转换成 Android 触摸事件？**

InputReader 让触摸映射器先积累一组设备状态，再根据前后触点变化生成 Android 动作。

1. 原始记录更新触点槽位、坐标或接触状态；同步标记到达后，映射器形成当前设备状态。
2. 映射器按设备模式、显示关联与标定配置转换坐标，再比较前后状态，生成按下、移动、抬起或取消等事件。

一组内核记录不等于一条固定的 Android 事件，具体结果取决于触点变化、设备模式和过滤条件。依据：Android 13 MultiTouchInputMapper 与 TouchInputMapper。

## 第二章 进阶源码与排查

**Q7: [learning] EventHub 怎么发现和增删设备？热插拔标记与内核事件有什么区别？**

EventHub 用 epoll 等待 evdev 设备、目录变化和内部唤醒。Android 13 的实现还会监听设备目录变化：发现新节点后读取能力、加载配置并通知 InputReader 添加设备；节点移除时通知其清理设备。普通输入记录来自内核设备，设备添加、移除和扫描完成标记则由 EventHub 生成，用于管理设备生命周期，两者不是同一种事件。

这套机制的效果是：蓝牙键盘连接、USB 触控板插入、虚拟设备（uinput）注册，都在下一轮 epoll 唤醒中被捕获，无需 Android 侧轮询。设备添加时机也解释了一个现象：开机瞬间显示器信息可能尚未就绪，触摸设备的视口解析会失败，InputReader 此时把设备置为禁用、等信息齐了再自动复活，这不是故障。

排查热插拔问题时，`dumpsys input` 的 EventHub 段列出当前全部设备与身份信息（bus/vendor/product/version/name），对照 `getevent -il` 可以确认“系统看到的设备”与“内核暴露的设备”是否一致——不一致通常是 SELinux 或权限导致 EventHub 打不开节点。

**Q8: [learning] Android 怎么判断一个 /dev/input 设备是触摸屏、键盘还是旋钮？**

全部靠能力位推断，不依赖驱动自报类型（按 AAOS13 源码核对，`EventHub.cpp` 用 `EVIOCGBIT` 系列读事件能力位、`EVIOCGPROP` 读设备属性位）。主要判定规则：

1. **键盘类**：按键位命中 0 至 `BTN_MISC` 或 `BTN_WHEEL` 至 `KEY_MAX` 区间视为键盘。`BTN_MISC..BTN_MOUSE`、`BTN_JOYSTICK..BTN_DIGI` 归为手柄/鼠标键。
2. **触摸屏三岔**：有 `ABS_MT_POSITION_X/Y` 且带 `BTN_TOUCH`（或无游戏手柄键）判为多点触摸屏。只有 `BTN_TOUCH + ABS_X + ABS_Y` 判为旧式单点触摸屏。只有压力/`BTN_TOUCH` 而无坐标判为外部触笔，且会从该设备上摘掉键盘分类（按键位留给触笔融合用）。
3. **旋钮类**：事件位判断不了，唯一的依据是 `.idc` 里 `device.type = rotaryEncoder`。
4. **其他**：有力反馈位判为振动器，有开关位判为 Switch 设备，带加速度计属性位判为传感器。加载了虚拟按键定义的触摸屏会被追加键盘类（虚拟键要以按键事件交付）。

分类错了后续全错：旋钮没配 `.idc` 就不会产生旋钮事件。触控固件升级后能力位变化可能导致设备被重新分类。排查设备识别问题的入口就是 `dumpsys input` 的 `Events`/`Input props` 段——它打印的就是这套能力位。

**Q9: [learning] 设备分类之后由谁来处理？mapper 族是怎么对应的？**

InputReader 为每个设备按分类挂一组 `InputMapper`，各管一类事件（对应关系按 AAOS13 源码核对，`InputDevice.cpp` 的创建逻辑）：多点触摸屏由 `MultiTouchInputMapper`、单点触摸屏由 `SingleTouchInputMapper` 处理（两者共享 `TouchInputMapper` 的坐标变换与视口逻辑）。`EV_KEY` 按键设备由 `KeyboardInputMapper` 处理。相对位移设备（鼠标/滚轮）由 `CursorInputMapper` 处理。开关设备、力反馈设备、传感器设备、外接触笔、摇杆分别有专用 mapper。旋钮编码器由 `RotaryEncoderInputMapper` 处理。

mapper 的产物是统一的 `NotifyArgs`（`NotifyKeyArgs`、`NotifyMotionArgs` 等），经监听链（Android 13 为 `InputReader → UnwantedInteractionBlocker → InputClassifier → InputDispatcher`）交给分发器（InputDispatcher）。同一设备可以挂多个 mapper（如带滚轮的键盘既是 Keyboard 又是 Cursor），事件按能力分流。游戏手柄是“一设备多 mapper”的典型——按钮走 `KeyboardInputMapper`（合成 `KEYCODE_BUTTON_*`）、摇杆与扳机走 `JoystickInputMapper`（轴值归一化加死区）、震动效果经 `VibratorInputMapper` 写回设备，三路事件并行产生。

这个分层意味着：触摸问题的责任面是 `TouchInputMapper` 及其上游能力位，按键问题的责任面是 `KeyboardInputMapper` 加 `.kl` 映射——“触摸坏了改键盘配置”这类无效操作源于没分清 mapper 边界。

**Q10: [learning] 触摸屏怎么绑定到具体哪块屏幕？车机仪表屏/副驾屏的触控为什么不能接反？**

绑定发生在 InputReader 的视口解析，有三个来源（按 AAOS13 源码核对，`TouchInputMapper.cpp`）：设备分类内建判定（触摸屏/指针设备且 `orientationAware`）、`.idc` 的 `touch.displayId` 显式指定显示唯一标识、设备节点的物理位置（location/port）命中显示端口关联表——第三条是车机多屏的关键，仪表屏与中控屏的触摸设备靠端口名绑到各自视口。查找视口时按四级优先：设备已关联的视口 → 指针设备用 WMS 建议的屏 → idc 唯一标识精确查 → 内建/外置类型查，命中即用。

绑错的直接后果是“在这块屏上按，那块屏响应”：InputReader 把坐标映射到错误视口后，事件带着错误 displayId 走完全相同的分发链路，没有任何一层会纠正。接反的根因通常在配置：显示端口的顺序依赖、`touch.displayId` 写死成另一块屏的 uniqueId。

还有一个容错机制要知道：视口解析失败（如开机时显示信息未就绪）时设备被置为 DISABLED，等下一轮 configure 自动恢复，不算永久故障。但按唯一标识查屏失败不会回落到类型匹配，会持续禁用——所以 idc 里的 uniqueId 写错比不写更糟，症状是“这块屏永远没触摸”且重启无效。

**Q11: [learning] 触摸坐标从驱动原始值到应用屏幕坐标经过哪些变换？**

变换链固定为两步：先做厂商仿射校准，再做屏幕旋转变换（按 AAOS13 源码核对，`TouchInputMapper.cpp`，顺序由源码注释明确——反过来会把旋转变形混进校准矩阵，畸变参数再也调不准）。仿射校准的六参数（`x_scale/x_ymix/x_offset/y_xmix/y_scale/y_offset`）由框架策略按设备描述符与当前朝向查询，Java 侧入口是 `InputManagerService.setTouchAffineTransformation`，`dumpsys input` 的 Affine Transformation 段可直接看到当前矩阵。

旋转变换随显示方向走：90° 时新 X 由旧 Y 换算、新 Y 由旧 X 翻转换算（180°/270° 类推），保证应用收到的坐标恒在当前显示坐标系。设备自身贴装方向与显示不一致时用 `.idc` 的 `touch.orientation = ORIENTATION_90/180/270` 先声明设备朝向。`touch.orientationAware` 决定屏幕旋转时输入是否跟随旋转（触摸屏默认开启）——车机仪表屏“竖屏面板横屏用”就是靠这两个配置组合适配。

排查“触摸偏了/转屏后触摸错位”时按链定位：`getevent` 原始值正确而应用坐标错，问题在变换链——先检查屏幕旋转状态下的表现，再看仿射矩阵是否为出厂校准值，最后怀疑面板装反（用 `touch.orientation` 修正而不是改驱动坐标）。

**Q12: [learning] InputReader 为什么要使用 QueuedInputListener 转交事件？**

QueuedInputListener 暂存上游生成的通知，再通过 flush 按顺序交给下游监听器。Android 13 的 InputReader 在处理设备事件后执行 flush，把生成的通知继续送入输入监听链。

队列转交和应用侧 MotionEvent 合批不是同一机制：前者用于传递监听通知，后者可能将多个兼容的移动样本放入一个 MotionEvent。依据：InputReader.cpp 与 InputListener.cpp。

**Q13: [learning] InputReader 中的事件 ID 能否与触点 ID 或通道序号混用？**

不能。这些标识处于不同层次，用途不同。

1. **事件 ID：**用于标识输入事件并辅助跨处理阶段关联。
2. **触点 ID：**用于区分一次触摸手势中的多个触点。
3. **通道序号：**用于匹配特定输入通道上的发送和完成回执。

关联 trace 时要先确认字段来源和作用范围，同一个数值偶然相同并不表示同一个对象。依据：Android 13 Input.h、InputTransport 与 InputEventReceiver。

**Q14: [learning] trace 中同一事件 ID 出现多次 notifyMotion，是否代表设备重复上报？**

不一定。同一个输入事件经过多个监听器时，每层都可能记录同名处理片段，因此相同 ID 的多个片段可能表示同一事件被逐层传递。

应结合线程、调用嵌套、监听器链和上下游时间判断：

1. 确认各片段对应的组件及先后顺序。
2. 结合设备原始报点和后续分发记录核对事件数。
3. 只有出现独立的上报或事件身份等证据，才能进一步判断是否重复。

依据：Android 13 输入监听链与《全链路解剖》04 篇。
