# 第 11 章　Task复用

[上一章](01-Activity启动.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](../04-PMS/01-PMS.md)

## 第1节　启动标志与亲和性

**Q1: [learning] NEW_TASK、SINGLE_TOP 和 CLEAR_TOP 如何影响页面复用？**

这三个 Intent flag 分别影响目标任务选择与目标实例所在栈的处理，效果还要和目标 Activity 的 launchMode、启动方及现有任务一起判断。

1. `FLAG_ACTIVITY_NEW_TASK`：要求系统在任务上下文中启动 Activity。系统会尝试选择合适的已有任务。没有可复用任务时才创建新任务。
2. `FLAG_ACTIVITY_SINGLE_TOP`：目标实例已位于所选任务栈顶时复用它，并向 `onNewIntent()` 交付新 Intent。目标实例不在栈顶时通常创建新实例。
3. `FLAG_ACTIVITY_CLEAR_TOP`：在目标实例所在任务中清除它上方的 Activity。目标实例是否复用、收到 `onNewIntent()` 还是重新创建，还取决于 launchMode 及是否同时使用 `SINGLE_TOP`。对 `standard` 目标且未加 `SINGLE_TOP` 时，目标实例自身也随上方页面一起出栈销毁并重建新实例。加上 `SINGLE_TOP` 才改为通过 `onNewIntent()` 复用现有实例。

判断结果时分别确认所选任务、目标实例在栈中的位置和最终回调。不能只依据单个 flag 名称推断完整返回栈。

**Q2: [learning] taskAffinity 如何影响跨应用任务归属？**

`taskAffinity` 表达 Activity 倾向加入哪个任务，`allowTaskReparenting` 允许系统在相应任务再次到前台时，把 Activity 从启动它的任务迁到 affinity 匹配的任务。两项都不能单独决定完整启动结果。

1. **默认 affinity**：Activity 未设置 `taskAffinity` 时继承 `<application>` 的值。应用也未设置时，默认使用应用的包名。设为空字符串表示不偏好任何任务。
2. **默认 reparenting**：`allowTaskReparenting` 的默认值为 `false`，此时 Activity 留在启动它的任务。只有属性设置为 `true` 且出现适用任务切换时，才可能迁移。
3. **适用模式**：官方清单语义将重新归属限制在 `standard` 与 `singleTop` 模式。`singleTask` 和 `singleInstance` Activity 作为任务根，不按该方式 reparent。
4. **运行时核对**：检查启动方、`NEW_TASK` 等 flags、目标 launchMode、两侧 affinity 和当前任务栈。记录实际 task 归属，不依赖固定 `taskId` 或唯一返回路径。

**Q3: [learning] NEW_TASK 一定会新建任务吗？**

不一定。该 flag 要求 Activity 在任务上下文中启动，但系统仍会匹配可复用的任务。只有没有合适的已有任务时，才会创建新任务。

判断时按启动过程区分三个层次：

1. **启动语义**：Launcher 从自身任务启动目标 Activity 时设置 `FLAG_ACTIVITY_NEW_TASK`，让系统按任务栈规则处理目标 Activity。
2. **任务匹配**：system_server 结合目标组件、`taskAffinity`、`launchMode`、已有任务和其他 Intent flag 查找可复用任务。找到匹配任务时，系统可能将其带到前台并复用其中的 Activity。
3. **实际结果**：任务复用不代表目标 Activity 实例一定复用。是否创建新实例或通过 `onNewIntent()` 接收请求，还要看任务栈状态、启动模式和具体 flag。

所以 `NEW_TASK` 不能解释为“每次都创建一个全新任务”，也不能单凭它推断应用进程会重启。

车机桌面连续启动两次同一入口，分别记录 taskId、实例标识、目标屏和 onNewIntent。复用任务和复用 Activity 实例要分开判断。

**Q4: [learning] 为什么非 Activity 上下文启动页面通常需要 NEW_TASK？**

非 Activity 上下文不属于任何任务，框架无法决定新 Activity 的落点，因此要求 Intent 显式携带 `FLAG_ACTIVITY_NEW_TASK`，让系统按 taskAffinity 选择目标任务，找不到再新建。

1. **报错条件**：Android 13 的 `ContextImpl.startActivity()` 在 Intent 未带 `FLAG_ACTIVITY_NEW_TASK`、`ActivityOptions` 也未指定目标任务 id 时抛出 `AndroidRuntimeException`，文案即 "Calling startActivity() from outside of an Activity context requires the FLAG_ACTIVITY_NEW_TASK flag"。
2. **版本豁免**：targetSdk 介于 Android N 与 O MR1 之间时不抛出，源码注释说明这是为兼容该区间已存在的历史 bug 而保留。其余 targetSdk 均受此检查约束。
3. **加上 flag 后的行为**：系统按目标 Activity 的 taskAffinity 查找可复用任务，复用规则与从 Activity 发起时相同。但新页面不在调用方的返回栈里，评估按返回的行为时要按任务归属单独判断。
4. **Activity 为何不受限**：Activity 重写了 `startActivity()`，经 `Instrumentation` 发起启动并携带自身所属任务信息，不需要额外 flag。

**Q5: [learning] launchMode 与 Intent 标志如何共同决定启动行为？**

两种方式可以并用，系统解析启动请求时把清单的静态声明与本次 Intent 携带的 flag 一起判断：launchMode 描述该 Activity 的固定归属规则，flag 描述这一次启动的动态行为。

1. 清单 `android:launchMode`：取值覆盖 `standard`、`singleTop`、`singleTask`、`singleInstance`，API 31 起增加 `singleInstancePerTask`，作用于该 Activity 的每一次启动。它表达不了 `FLAG_ACTIVITY_CLEAR_TOP` 这类清栈动作，没有对应的取值。
2. **Intent flag**：如 `FLAG_ACTIVITY_NEW_TASK`、`FLAG_ACTIVITY_SINGLE_TOP`、`FLAG_ACTIVITY_CLEAR_TOP`，只在本次启动生效，可以组合。它表达不了 `singleInstance` 这类模式，没有对应的 flag。
3. **同时设置的生效方式**：两者叠加解析而非二选一，清单为 `standard` 的 Activity 加上 `FLAG_ACTIVITY_SINGLE_TOP` 同样获得栈顶复用。“flag 优先级更高”的常见说法应理解为动态行为叠加在静态模式之上，但 flag 改变不了 `singleInstance` 的独占任务语义。
4. **选择**：要求所有入口都遵循同一模式时写清单。只想对特定路径（如通知跳转）改变行为时用 flag。

## 第2节　页面复用与返回顺序

**Q6: [learning] 进程已存活为何还会新建 Activity？**

冷启动通常需要创建目标进程，热启动通常复用进程和已有 Activity。暖启动覆盖进程仍在但 Activity 需要重建等情况。Activity 是否复用则是另一个由任务栈和启动规则决定的问题。进程热启动不保证复用某个 Activity 实例。

分析时分别检查两个状态：

1. **进程状态**：目标进程不存在时，系统需要启动进程并初始化 `Application`。目标进程仍存活时，可以复用该进程。
2. **Activity 状态**：系统依据目标任务、Activity 实例、`launchMode` 和 Intent flag 决定复用现有实例、调用 `onNewIntent()`，或创建新的 Activity 实例。

AAOS 13 的 `ActivityTaskSupervisor.startSpecificActivity()` 体现了进程分支：目标进程可用时调用 `realStartActivityLocked()`。否则走异步进程启动路径。排查启动后“回到旧页面”“新建了 Activity”或“没有看到新进程”时，应把任务复用、Activity 实例复用和进程启动分开判断。

**Q7: [learning] Activity 复用后为何仍拿到旧 Intent？**

当启动规则复用已有 Activity 实例时，系统通过 `onNewIntent()` 交付新 Intent，但不会自动替应用更新 Activity 保存的 Intent 字段，因此 `getIntent()` 仍可能返回最初启动时的 Intent。

1. **复用条件**：例如 `singleTop` 命中栈顶实例、`singleTask` 复用任务中的目标实例，或 flags 使目标实例被复用。具体是否复用还取决于任务与栈状态。
2. **回调差异**：复用实例时调用 `onNewIntent()`，不会重新调用该实例的 `onCreate()`。若系统创建新实例，则走新的创建生命周期。
3. **同步业务输入**：把回调参数作为新的业务输入处理。需要后续 `getIntent()` 返回新值时，在回调里显式调用 `setIntent(intent)`。否则 Activity 自身仍保存旧 Intent。

**Q8: [learning] 详情页返回后直接退出应用，是否由 singleTask 清理了返回栈？**

`singleTask` 会让目标 Activity 在匹配的任务中以根 Activity 形式复用。系统清除其上方页面后，按返回可能直接离开该任务。先检查目标 launchMode 和任务栈，再判断是否是该行为导致。

常见 launchMode 的差异如下：

1. `standard`：默认模式，每次启动通常创建新实例。
2. `singleTop`：目标实例已在栈顶时复用，否则创建新实例。
3. `singleTask`：在匹配任务中复用根 Activity，并清除其上方页面。
4. `singleInstance`：Activity 独占自己的任务，任务栈中不放入其他 Activity，整个系统只有一个实例，典型场景如来电界面、闹钟响铃。
5. `singleInstancePerTask`：API 31 起提供。实例作为任务根页面，一个任务至多一个该模式实例，但可在满足 `NEW_DOCUMENT` 或 `MULTIPLE_TASK` 等条件时存在于不同任务。

Intent flags 也会影响启动结果。若页面需要普通的页面内返回栈，不要只为复用实例而随意设置 `singleTask`。

**Q9: [learning] 复用后台 singleTask 后，返回行为如何判断？**

先记录目标 Activity 所属任务、它在任务中的位置，以及启动前后的任务顺序。复用已有 singleTask 实例会清除该实例上方的 Activity，并通过 onNewIntent 交付新请求。

例如后台任务的根 Activity 为 D，D 上方为 E。从前台任务启动 D 后，系统可把后台任务移到前台，E 被移除。用户返回时离开 D 所在任务，之后显示哪个任务取决于当时的任务历史和系统导航策略。

**Q10: [learning] 重复启动 singleTask 为什么会清除上方页面？**

匹配到已有 singleTask 实例时，系统会移除同一任务中该实例上方的 Activity，然后向它交付新的 Intent。页面实际变化取决于启动时任务内的实例和最终启动参数。

例如已有任务从栈底到栈顶为 B、C、D，B 是 singleTask。再次启动 B 后，C 和 D 被移除，已有 B 收到 onNewIntent。若没有匹配的 B 实例，系统需要按任务选择结果创建实例，不能预先假定同一条返回路径。

## 第3节　重复请求与幂等

**Q11: [learning] 同一入口被快速重复触发时，怎样避免重复页面或弹窗？**

先明确“只能有一个”的对象范围：是一个 Activity 任务、一个流程会话，还是跨多个宿主共享的同一弹窗。不同范围需要不同的 owner，单个 View 的点击防抖不一定覆盖其他入口。

实现时分别处理：

1. **请求入口**：使用业务会话状态或一次性导航事件，在发起请求时原子地标记进行中。请求被拒、成功、取消或宿主退出时都要释放该状态。
2. **任务语义**：按目标 Activity 的任务与 back stack 要求选择 Intent flags 和 launchMode。它们决定任务复用行为，但不自动阻止同一个业务流程被多个入口重复发起。
3. **多个宿主**：若设置页和控制中心都能打开同一弹窗，防重状态应放在共同 owner。只检查各自 FragmentManager 看不到另一宿主。
4. **恢复**：进程重建时恢复流程状态或从权威数据源重建，不能让“进行中”标志永远锁住入口。

固定时间锁可能吞掉合法的再次点击。“跳转锁 + launchMode”也不是所有页面都必须同时采用的规则，选择由业务唯一性与任务栈契约决定。

**Q12: [learning] 怎样保证入口 Activity 每次启动都位于任务栈底？**

入口 Activity 从通知、第三方应用等路径进入时，可能被叠在别的页面之上而不是栈底。若业务明确要求丢弃目标任务的既有页面，可以用 `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK` 启动入口。系统会清空关联任务，再将新实例作为根。该操作会销毁原有返回栈，必须符合导航需求。

1. **自检分支**：`isTaskRoot()` 为 false 时构造指向自身的新 Intent，加 `NEW_TASK | CLEAR_TASK` 后 `startActivity()`，随即 `finish()` 并 return，不再执行后续初始化；为 true 时正常走 `setContentView()` 等流程。
2. **CLEAR_TASK 语义**：启动前清空与该 Activity 关联的现有任务，新实例成为空任务的根，旧页面全部结束。它必须与 `NEW_TASK` 联用。
3. **重新进入**：清空后的新实例位于所选任务的根部。不同显示区域和任务选择策略仍需在目标设备验证。
4. **边界**：该模式只处理“入口必须是栈底”的诉求；若产品要求保留用户已有页面，应改用 `singleTask` 复用或 `CLEAR_TOP` 等更温和的规则，而不是无条件清栈。
