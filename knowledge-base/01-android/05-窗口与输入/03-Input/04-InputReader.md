# 第 10 章　InputReader

[上一章](03-Linux输入.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](05-InputDispatcher.md)

## 第1节　设备发现与热插拔

**Q1: [done] Android 的 EventHub 是什么，在输入链中负责什么？**

EventHub 是 Android 输入系统中的原生组件，负责发现输入设备并读取内核上报的事件，为 InputReader 提供原始输入数据。InputReader 再按设备类别解释事件并生成 Android 输入事件。

以 Android 13 的触摸输入为例，数据按以下步骤传递：

1. **内核提供设备：**触摸驱动上报事件，Linux 输入子系统通过 evdev 暴露 `/dev/input/eventX` 设备节点。
2. **EventHub 读取：**EventHub 打开输入设备、查询设备能力，并使用 epoll 等待设备就绪。读取到 `input_event` 后，将类型、代码、值和时间等信息整理为 RawEvent。
3. **InputReader 处理：**InputReader 调用 EventHub 的 getEvents 获取 RawEvent，再根据设备类型转换为 Android 输入事件参数。
4. **InputDispatcher 分发：**InputReader 后续将事件交给监听器链，InputDispatcher 决定目标窗口并分发。EventHub 本身不负责选择目标窗口或将 MotionEvent 直接发送给应用。

EventHub 是 InputReader 使用的组件，不应把它直接等同于一条独立线程。设备是否发现、节点能否打开，以及后续事件能否转换和分发，需要分别检查。依据：Android 13 `EventHub.cpp`、`InputReader.cpp` 和 `EventHub.h`。

**Q2: [learning] Android 13 的 EventHub 如何读取设备事件？**

从 `frameworks/native/services/inputflinger/reader/` 的 InputReader.cpp 入手，先看调用者，再跟到具体设备。

1. **loopOnce** → 通过 EventHub.getEvents 取得一批原始记录，检查返回数量与等待时间。
2. **processEventsLocked** → 区分设备增删通知与普通记录，按设备交给 InputDevice 处理。
3. **InputDevice.process** → 追到具体映射器，比较原始记录和输出通知，最后查看监听链的 flush 时机。

**Q3: [learning] EventHub 等待输入时，怎样同时发现设备变化和响应唤醒？**

Android 13 的 EventHub 使用一个 epoll 实例同时监听输入设备、设备目录变化和内部唤醒通道。

1. **设备节点**：有输入数据时通知 EventHub 读取。
2. **inotify**：观察输入设备目录的增删。
3. **唤醒管道**：让其他系统操作能够打断等待，例如请求线程退出。

设备可读只是就绪信号，InputReader 线程真正开始运行还取决于调度。依据：Android 13 EventHub.cpp。

**Q4: [learning] 热插拔如何改变 InputReader 的设备列表？**

Android 13 中，EventHub 将节点变化转换成管理事件，InputReader 据此更新设备和映射器。

1. **接入** → 启动扫描或目录变更发现节点，打开并查询身份与能力，成功后产生 DEVICE_ADDED。
2. **移除** → 关闭节点并产生 DEVICE_REMOVED，InputReader 清理对应设备状态。
3. **排查** → 对照 `getevent -il` 与 `dumpsys input` 的 EventHub 段。若内核有设备但 Android 没有，检查节点打开和分类日志。

这些通知由 EventHub 生成，无法在驱动上报的 input_event 流中找到。

## 第2节　能力识别与原始事件

**Q5: [learning] 设备声明了某个轴，为什么应用未必收到相应事件？**

内核能力只说明设备可以上报该轴。能否成为应用可用的轴，还取决于分类、映射与工作模式。

1. 用 `getevent -lp` 确认轴和范围，再观察操作时是否实际变化。
2. 用 `dumpsys input` 检查设备分类、映射器和显示关联。例如手柄与触摸设备可能使用重叠的轴代码。
3. 对照应用端 InputDevice 的运动范围与事件来源，确认该轴是否被转换成其他操作。

**Q6: [learning] EventHub 怎样区分触摸设备、键盘和旋钮？**

Android 13 的 EventHub.cpp 综合按键、坐标轴、设备属性和配置分类。同一节点可拥有多个类别。

1. **键盘** → 检查普通按键和手柄按钮等能力位，不能仅凭 EV_KEY 判断，触摸接触状态也使用该类型。
2. **多点触摸** → 同时有 ABS_MT_POSITION_X 和 Y，还需具备 BTN_TOUCH 或没有手柄按钮，以减少轴代码重叠造成的误判。
3. **单点触摸** → 没有上述多点坐标组合时，检查 BTN_TOUCH 与 ABS_X、ABS_Y。
4. **旋钮** → 要在匹配的 `.idc` 中声明 `device.type = rotaryEncoder`，只有滚轮相对轴不会自动取得旋钮类别。

触摸类别还不能确定是触摸屏还是触控板，具体模式由 TouchInputMapper 解析。

**Q7: [learning] 同一设备为什么可以有多个 InputMapper？**

Android 13 的 InputDevice.cpp 按设备类别挂载映射器，各自解释相关记录或控制设备输出。以带振动的游戏手柄为例。

1. **按钮** → KeyboardInputMapper 根据按键布局生成按键通知。
2. **摇杆与扳机** → JoystickInputMapper 处理轴映射和归一化，生成运动通知。
3. **振动** → VibratorInputMapper 负责输出控制，无需向应用分发第三类输入事件。

因此按钮正常而摇杆异常时，先核对轴能力和摇杆映射器，不能据按钮正常推断所有映射均正确。

**Q8: [learning] RawEvent 中的事件时间和读取时间有何区别？**

RawEvent.when 是输入记录携带的事件时间，readTime 是 EventHub 读取记录时记下的时间。二者之差可用于观察两次取时之间的等待，但不是完整的物理触摸延迟。

1. 输入记录的时钟和取时位置取决于设备路径与配置。
2. EventHub 填充 RawEvent 时保留事件时间，并另记读取时间。
3. 比较 trace 或其他工具的时间前，应确认时钟域和换算关系。

在 Android 13 的目标输入路径可查看 EventHub.cpp 的时间转换和 RawEvent 填充。

**Q9: [learning] InputReader 怎样把多条原始触摸记录转换成 Android 触摸事件？**

InputReader 让触摸映射器先积累一组设备状态，再根据前后触点变化生成 Android 动作。

1. 原始记录更新触点槽位、坐标或接触状态。同步标记到达后，映射器形成当前设备状态。
2. 映射器按设备模式、显示关联与标定配置转换坐标，再比较前后状态，生成按下、移动、抬起或取消等事件。

一组内核记录不等于一条固定的 Android 事件，具体结果取决于触点变化、设备模式和过滤条件。依据：Android 13 MultiTouchInputMapper 与 TouchInputMapper。

## 第3节　显示绑定与坐标映射

**Q10: [learning] 触摸设备怎样绑定到具体屏幕？**

Android 13 的 TouchInputMapper.findViewport 为需要显示关联的设备选择视口。视口决定坐标映射范围以及事件携带的 displayId。

1. **设备关联** → 优先使用设备已有的关联视口，例如按物理端口建立的映射。已指定设备级显示唯一标识时，直接采用该关联结果。
2. **指针模式** → 尝试系统指定的默认指针显示，未找到再继续。
3. **设备配置** → `.idc` 的 touch.displayId 指定显示唯一标识，查找失败不会继续按类型匹配。
4. **默认匹配** → 未显式指定时按内置或外置类型查找，外置视口缺失时可回退到内置。

视口缺失可能暂时禁用设备。触摸错屏时先对照端口、唯一标识和实际视口，再查该屏窗口。

**Q11: [learning] 触摸原始坐标怎样转换成显示坐标？**

Android 13 的 TouchInputMapper 先对原始坐标做仿射校准，再按视口映射到显示坐标。窗口和 View 内的局部坐标还要经过后续变换。

1. **校准** → 按设备与方向应用缩放、轴间混合和平移。整体偏移时核对原始轴范围和仿射矩阵。
2. **视口映射** → 结合显示范围、缩放与方向换算坐标。转屏后才错位时，检查视口方向和设备安装方向。
3. **配置** → 触摸屏的 touch.orientation 默认无额外旋转，可补偿面板安装角度。touch.orientationAware 默认开启，决定输入是否随显示方向调整。

**Q12: [learning] InputReader 为什么使用 QueuedInputListener 转交通知？**

为了在持锁更新设备状态时暂存通知，释放锁后再按序调用下游，缩小锁的持有范围并避免下游回调重入时发生锁冲突。

Android 13 的 InputReader.loopOnce 在锁外调用 flush。这里仍可由同一线程执行下游回调，不能据队列名称推断发生了线程切换或多个移动样本合批。

## 第4节　事件通知

**Q13: [learning] InputReader 中的事件 ID 能否与触点 ID 或通道序号混用？**

不能。事件标识区分输入事件，触点标识跟踪同一次手势中的手指，通道序号用于关联投递与回执。

1. **事件 ID**：用于标识输入事件并辅助跨处理阶段关联。
2. **触点 ID**：用于区分一次触摸手势中的多个触点。
3. **通道序号**：用于匹配特定输入通道上的发送和完成回执。

关联 trace 时要先确认字段来源和作用范围，同一个数值偶然相同并不表示同一个对象。依据：Android 13 Input.h、InputTransport 与 InputEventReceiver。

**Q14: [learning] 同一事件多次 notifyMotion 就是重复上报吗？**

不一定。同一个输入事件经过多个监听器时，每层都可能记录同名处理片段，因此相同 ID 的多个片段可能表示同一事件被逐层传递。

应结合线程、调用嵌套、监听器链和上下游时间判断：

1. 确认各片段对应的组件及先后顺序。
2. 结合设备原始报点和后续分发记录核对事件数。
3. 只有出现独立的上报或事件身份等证据，才能进一步判断是否重复。

先按设备和原始同步包计数，再对照输入源、动作和目标显示。只在上层看到相似记录，不能定位为触摸控制器抖动。

依据：Android 13 输入监听链与《全链路解剖》04 篇。
