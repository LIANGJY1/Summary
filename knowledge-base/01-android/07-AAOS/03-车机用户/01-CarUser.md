# 车机用户

> 驾驶员切换、服务作用域、用户数据隔离与开机广播。

**Q1: [learning] AAOS headless system user 如何工作？驾驶员切换、初始用户选择和失败状态分别是什么？**

Headless system user 模式下，user 0 是没有交互 UI 的系统用户，实际驾驶员界面由非系统前台用户承载。CarUserService 与 User HAL 的 `SWITCH_USER` 流程共同完成切换，HAL 返回成功不等于 Android 用户切换最终成功。

1. **系统用户模式：**`isHeadlessSystemUserMode()` 查询设备是否采用 headless system user 模式。User 0 保持系统服务运行但不作为正常驾驶员会话。平台可同时运行 user 0、一个前台用户和受配置限制的后台用户，具体数量由系统配置决定。
2. **仿真入口：**在 userdebug 构建上，`cmd user set-system-user-mode-emulation headless` 可用于切换仿真模式。其中 `set-system-user-mode-emulation` 指定用户模式仿真命令，`headless` 是目标模式值。不要直接改写 persist 仿真属性，系统源码警告这可能损坏设备状态。
3. **HAL 与 Android 切换结果：**`SWITCH_USER` 支持由 Android 发起或由 HAL 请求的用户切换。HAL 明确失败时 Android 不执行该用户切换。HAL 成功但 Android 的用户切换失败时，服务会发送 `POST_SWITCH` 请求以报告实际结果。应用不能把收到 HAL 成功响应当成前台用户已切换的最终凭证。
4. **并发目标相同：**目标用户已经是前台用户时返回 `STATUS_OK_USER_ALREADY_IN_FOREGROUND`。同一目标用户已有切换正在进行时，新请求返回 `STATUS_TARGET_USER_ALREADY_BEING_SWITCHED_TO`。
5. **并发目标不同：**切换进行中收到另一个不同目标用户的请求时，旧请求会被放弃并开始处理新目标。旧请求会以 `STATUS_TARGET_USER_ABANDONED_DUE_TO_A_NEW_REQUEST` 结束，且不发送 `POST_SWITCH`。调用方应根据新请求的结果刷新界面状态。
6. **初始前台用户：**InitialUserSetter 可执行默认行为、切换到指定用户、创建用户或替换 guest。默认行为通常在首次启动创建并切换到新用户，后续启动回到最近活动用户，产品也可配置启动用户覆盖。User HAL 的 InitialUserInfoResponse 可返回切换、创建或采用默认行为的决策，并可覆盖默认选择。
7. **选择时机：**初始用户请求可因 `ON_BOOT`、`ON_RESUME` 或 `ON_SUSPEND` 发生。它们分别对应设备启动、从挂起恢复和进入挂起相关流程。目标版本中可用的时机与具体决策以 User HAL 和 CarUserService 实现为准。
8. **默认锁屏与诊断：**AAOS 的默认产品体验通常不要求像手机那样设置锁屏，但 OEM 可定制用户解锁策略。`dumpsys car_service --services CarUserService` 中 `--services` 用于筛选指定 CarService 服务，可查看初始用户与切换状态。切换失败时同时检查结果状态码、目标用户可切换状态和 VHAL 的 `SWITCH_USER` 支持。

**Q2: [learning] AAOS 多用户下，OEM 早启动服务应选 system、foreground 还是 visible 用户作用域？如何判断服务实例消失或重复？**

OEM 可通过 `config_earlyStartupServices` 为 CarService 托管的服务声明用户作用域、启动方式和启动时机。服务需要跨用户保持单实例时可选 system user，需要随驾驶员切换时选 foreground，面向所有可见座舱用户的组件则按 visible 范围设计。

1. **用户作用域：**`all` 表示 system 和所有可见用户，`system` 表示只在 user 0，`foreground` 表示当前前台用户，`visible` 表示所有可见用户，`backgroundVisible` 只表示可见的后台用户。`visible` 和 `backgroundVisible` 作用域从 Android 14 起受支持，较旧平台可能忽略配置。默认 user scope 是 `all`。前台用户切换时，foreground 服务会停止或解绑旧用户实例，再为新前台用户启动或绑定。
2. **启动方式：**配置项 `bind` 可选 `bind`、`start` 或 `startForeground`。`bind` 通过 `Context.bindService()` 绑定，CarService 持有连接。`start` 通过 `Context.startService()` 启动。`startForeground` 通过 `Context.startForegroundService()` 启动，服务应按 Android 前台服务规则及时调用 `startForeground()`。未声明时默认使用 `start`。
3. **生命周期与进程优先级：**被 CarService 绑定的 OEM 服务仍运行在其自身配置的进程中，不会因 bind 自动进入 CarService 进程。绑定关系可提高服务进程的重要性，但不赋予它 CarService 的 UID、权限或持久进程身份。服务仍受用户作用域约束，foreground/visible 用户失去对应状态后可能被停止。
4. **启动时机：**`trigger` 可选 `asap`、`resume`、`userUnlocked` 或 `userPostUnlocked`。`asap` 可在用户完全加载前启动，服务需支持 direct boot。`resume` 在设备从挂起恢复时启动。`userUnlocked` 在用户解锁时启动，是默认值。`userPostUnlocked` 在解锁后再启动，适用于非紧急服务。`maxRetries` 控制断连后的重启/重绑定尝试次数，参考源码默认值为 6，重试延迟从 4 秒起逐步加倍。
5. **组件选型：**需要一份跨驾驶员共享并绑定 HAL 的进程内状态时，system user 作用域更合适。需要访问当前驾驶员应用数据或 UI 时，使用 foreground user。需要为同时可见的乘客区域分别提供服务时，考虑 visible 或 backgroundVisible，并确保服务代码正确处理每个 userId 的独立实例。
6. **排查“消失/重复”：**先核对配置的 user scope 和 bind 方式，再用 `dumpsys activity services` 查看实际服务实例。命令输出按 userId 识别实例：只有一个 userId 记录通常表示单用户范围，同一组件出现在多个 userId 下可能是 `all` 或 visible 作用域的预期行为。最后确认调用方是否用正确的 UserHandle 重新绑定，以及目标用户是否仍在运行或可见。
7. **任务与 Recents：**Recents 按 user 和 task 管理。切换用户后 TaskView 嵌入应用白屏时，应确认目标任务仍属于预期 user。不要假设进程或任务跨用户存活，切换后用目标用户对应的 UserHandle 重新绑定服务和任务。

**Q3: [learning] 后排操作影响了驾驶员的数据，车机多用户下哪些状态必须隔离？**

多用户 AAOS 中，Android 当前前台用户、headless system user、以及分配给 occupant zone 的可见用户是不同概念。座位区不是 Android User 本身，只有系统将用户登录/分配到该区后才形成映射。

1. **用户类型**：CarUserManager 管理 Android 用户和车辆用户切换。系统用户可在 headless system user 模式下无显示运行，不能把它当作驾驶员用户。
2. **区域映射**：每个配置好的 occupant zone 可关联登录用户与一组 Display。zone 表示一组显示的抽象，不保证一人一个 zone。是否为每个座位创建独立用户取决于系统配置和并发多用户能力。
3. **数据隔离**：应用按 Android 用户存储的数据由平台用户隔离规则决定。不要自行把不同用户的私有数据放进共享文件或静态进程状态。
4. **驾驶身份**：当前登录/前台用户不必然等于驾驶员身份。判断驾驶相关行为应结合车辆/占用区信息，而不是仅检查当前 UserHandle。

**Q4: [learning] [tags:车机] [系统启动] 多用户车机开机时，各用户的 BOOT_COMPLETED 按什么顺序发出？**

用户启动由系统按设备策略调度。每个用户在自己的解锁和启动条件满足后接收对应的 `BOOT_COMPLETED`；不同用户可能在不同时间启动或并发推进，不能假定各用户广播存在固定全局顺序。

1. **应用影响**：把“开机即同步”的假设建立在 user 0 时刻的广播上，在其他用户空间会失效。应依赖各自用户空间的广播与就绪信号。
2. **排障**：某乘客屏应用“没收到开机广播”，先确认其所在用户是否已启动、广播是否已发到该用户，而不是断言广播丢失。
