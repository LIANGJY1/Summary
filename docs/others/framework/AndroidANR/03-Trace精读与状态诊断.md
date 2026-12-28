# 03. Trace 精读与状态诊断

> [上一篇：02. Trace 捕获与现场结构](02-Trace捕获与现场结构.md) · [目录总纲](README.md) · [下一篇：04. 进程内阻塞与主线程陷阱](04-进程内阻塞与主线程陷阱.md)
>
> 面对四万余行的 ANR Trace，能否在 3 分钟内排除干扰项、精准判读主线程状态与系统负载指标，决定了后续排查是否走弯路。本章以主线案例 `anr_2026-12-25-08-03-10-297` 为实证蓝本，建立从 `Subject` 体检、线程字段解码、栈帧语法到 `CPU usage` / `Load` / `PSI` 联合诊断的系统化精读方法论。

---

## 一、第一步：精读 `Subject` 与 `CriticalEventLog`

### 1.1 解读 `Subject` 三要素与典型误读排除

打开 ANR Trace 第 1 行（主线 `L1`）：

```text
Subject: Input dispatching timed out (5319163 com.yadea.launcher/com.yadea.launcher.function.main.view.MainActivity (server) is not responding. Waited 13000ms for MotionEvent(..., source=TOUCHSCREEN, ..., action=DOWN, ..., pointers=[0: (923.0, 577.0)]))
```

提取 3 个核心锚点：

1. **ANR 类型**：`Input dispatching timed out`（路径 A：窗口未回执 `FINISHED`；若含 `does not have a focused window` 则是路径 B 无焦点窗口）。
2. **受害组件**：`com.yadea.launcher/.function.main.view.MainActivity`。
   - **关键排误**：括号里的 **`(server)`** 仅代表 `InputChannel` 通信通道的服务端点名称（与客户端点 `(client)` 相对），**绝不表示责任在 `system_server`**！
3. **阻塞起始时刻反推**：`Waited 13000ms`，结合受害进程抓拍时间戳 `08:03:10.315`（主线 `L208`），倒推主线程约在 **`08:02:57`** 进入阻塞态——这是后续查阅 `logcat` 切分时间窗口的基准锚点。

### 1.2 理性评估 `CriticalEventLog`

主线 `L3–L205` 的 `CriticalEventLog` 记录了案发前 5 分钟（`window_ms: 300000`）内全系统最近 20 条严重事件（本案被 `com.adayo.fotaapp` 连续 20 次 `ClassNotFoundException` 填满）。

- **工程原则**：`CriticalEventLog` 反映的是**整机环境背景**，**不可直接当成本次 ANR 根因**。后台崩溃循环是否真正拖垮了目标进程，必须用受害主线程的 `state`、`schedstat` 与调用栈验证（本案主线程 `state=S` 且停在同步 Binder，说明崩溃循环是并存噪音而非直接触发链）。

---

## 二、第二步：受害进程头部“基础体检”

定位到受害进程起始行 `----- pid 4772 at 2026-12-25 08:03:10.315...`（主线 `L208–L354`），快速提取 **4 组关键体检指标**：

| 指标项 | 主线实测值 | 异常警戒线 | 诊断结论 |
| :--- | :--- | :--- | :--- |
| **存活时长** `timestamp_since_start_ms` | `42290`（约 42 s） | 仅数百 ms ~ 数 s | 判断是否处于冷启动初始化阶段 |
| **堆内存占用** `Heap:` / `Max memory` | `53% free, 12MB/27MB`；上限 `192MB` | 已用逼近上限且 `free < 10%` | 排除内存泄漏导致的 OOM 临界抖动 |
| **阻塞式 GC** `Total blocking GC count` / `Total mutator paused time` | 阻塞 GC `0` 次；暂停累计 `251 us` | 阻塞 GC 频繁或 STW 达秒级 | 一秒排除 ART 垃圾回收暂停主线程引发的 ANR |
| **动态库清单** `Libraries:`（`L225`） | 含 `libkanzi.so` 等 14 个 `.so` | **不可作定责依据** | **高频误判重灾区**：仅为进程启动以来 `loadLibrary()` 的历史加载清单，必须核查对应库线程的实际栈（本案 Kanzi 线程均停在 `pthread_cond_wait` 空闲休眠） |

---

## 三、第三步：线程头部属性与跨工具 ID 解码

定位到受害进程 `"main"` 线程块（主线 `L377–L407`）：

```text
"main" prio=5 tid=1 Native
  | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72b44728 self=0xb400006ecec917b0
  | sysTid=4772 nice=0 cgrp=foreground sched=0/0 handle=0x701b0994f8
  | state=S schedstat=( 3046824631 4463828482 5297 ) utm=175 stm=128 core=5 HZ=100
  | stack=0x7fc9164000-0x7fc9166000 stackSize=8188KB
  | held mutexes=
```

### 3.1 ART 线程状态（第 1 行末尾）

ART 状态是虚拟机在 suspend point 观察到的分类，单看它不能直接定因：

| ART 状态 | 底层含义 | 常见 ANR 指向 |
| :--- | :--- | :--- |
| **`Runnable`** | 正在执行 Java 字节码或等待分配 CPU | 配合高 `utm` → 死循环/重计算；配合高 `schedstat` 排队 → CPU 饥饿 |
| **`Blocked`** | 阻塞于进入 Java `synchronized` 同步块（`MonitorEnter`） | 进程内 Java 锁竞争或死锁，栈顶带 `waiting to lock <0x...> held by thread N` |
| **`Waiting` / `TimedWaiting`** | 阻塞于 `Object.wait()`、`LockSupport.park()`、`Thread.join()`、`CountDownLatch.await()` | 主线程同步等待后台结果或 `SharedPreferences` `QueuedWork` |
| **`Native`** | 正在执行 JNI / C++ 原生代码或系统调用，**不区分是否消耗 CPU** | 需看栈顶细分：空闲（`nativePollOnce`）、同步 IPC（`waitForResponse`）、本地锁（`pthread_mutex_lock`）或 Native 重计算 |
| **`Suspended`** | 被 ART 挂起（如触发 GC 检查点） | 结合 `Total blocking GC count` 核查是否由 GC 停顿所致 |

### 3.2 Linux 内核态与调度字段精解

| 字段 | 本案值 | 精确含义与常见误区纠正 |
| :--- | :--- | :--- |
| **`tid` vs `sysTid`** | `tid=1` / `sysTid=4772` | **切勿混用！** `tid` 是 ART 内部线程编号（用于同进程 Java 锁 `held by thread N` 查找）；`sysTid` 是 Linux 内核线程 ID（主线程 `sysTid == pid`，用于关联 `Waiting Channels`、`logcat` 与 Perfetto 中的 `TID`） |
| **`sCount`** | `1` | 当前挂起（suspend）请求计数（如抓栈瞬间被 `Signal Catcher` 暂停时为 `1`），**不是历史被暂停总次数** |
| **`nice` / `cgrp`** | `0` / `foreground` | 静态优先级（`-20`~`+19`）与 cgroup CPU 调度组（`top-app`/`foreground`/`background`）。前台进程主线程若误落入 `background` 会遭严重限流 |
| **`state`** | `S` | Linux 内核任务状态：`R`（运行或排队）、`S`（可中断睡眠，等锁/IPC/消息）、`D`（不可中断睡眠，常见于存储 I/O、direct reclaim 或驱动等待，但字母本身不含原因）、`T`（停止）、`Z`（僵尸）。注：进程冻结对应独立内核态 `TASK_FROZEN`，需结合主日志 `Frozen: true/false` 与 `cgroup.events` 确认 |
| **`schedstat=(A B C)`** | `(3046824631 4463828482 5297)` | 取自 `/proc/<pid>/task/<tid>/schedstat`：`A` = 累计运行 CPU 时间（ns，3.04 s）；`B` = 在内核就绪队列排队等待 CPU 时间（ns，4.46 s）；`C` = 上核调度次数（5297）。若 `state=R` 且 `B >> A`，指向 CPU 饥饿 |
| **`utm` / `stm` (`HZ=100`)** | `175` / `128` | 用户态/内核态 CPU 节拍（`HZ=100` 时每单位 10 ms）。本案运行 42 s 仅消耗 1.75 s 用户态 + 1.28 s 内核态 CPU，铁证非密集计算 |
| **`core`** | `5` | 最后运行的 CPU 核心号（可用于排查是否被绑死在低频小核） |
| **`held mutexes=`** | 空 | 持有的 ART 内部锁（如 `mutator lock`），不含业务层 Java `synchronized` 锁（后者印在栈中 `- locked <0x...>`） |

---

## 四、第四步：Java / Native 栈帧语法与主线贯通示范

调用栈遵循**倒序阅读法则**：越靠下越早调用（业务入口），越靠上越接近此刻真正停住的指令（最终阻塞点）。

### 4.1 Native 单行栈帧 6 段语法

```text
native: #03 pc 000000000005e5f8 /system/lib64/libbinder.so (android::IPCThreadState::waitForResponse(android::Parcel*, int*)+72) (BuildId: 5342...)
```

| 段位 | 示例 | 用途 |
| :--- | :--- | :--- |
| **1. 栈类型** | `native:` | 标明原生 C/C++ 栈帧（区别于 Java 帧 `at ...`） |
| **2. 帧序号** | `#03` | `#00` 为栈顶停驻点，执行序为 `#08 → #07 → ... → #00` |
| **3. 相对指令地址** | `pc 000000000005e5f8` | ELF 镜像内相对偏移（rel_pc），离线用 `llvm-symbolizer` / `ndk-stack` 还原行号时**无需再减 ASLR 基址** |
| **4. 动态库路径** | `/system/lib64/libbinder.so` | 判定代码归属层级（App `.so` / Framework / `libbinder` / `libhidlbase` / `/vendor/lib` HAL / `libc`） |
| **5. 符号与函数内偏移** | `(...::waitForResponse(...)+72)` | C++ 符号及距离函数入口的字节偏移量（`+offset`），是 [06 章](06-Native锁链与内核D状态.md) 推导 Native 互斥锁链的关键依据 |
| **6. 构建指纹** | `(BuildId: 5342...)` | 核对离线符号表与车机镜像版本是否严格一致 |

### 4.2 主线案例 `pid 4772` 全栈贯通示范

按真实执行顺序自底向上还原主线主线程栈（`L383–L407`）：

| 层级 | 关键栈帧 | 所属模块 | 阻塞语义 |
| :--- | :--- | :--- | :--- |
| **Java 入口** | `Looper.loop()` → `PetCore.dispatch(PetCore.kt:155)` | 应用业务层 | 状态机将 `PlaySound` 投递到 UI 主线程执行 |
| **SDK 调用** | `PetSoundPlayer.play(PetSoundPlayer.kt:49)` → `MediaPlayer.create(MediaPlayer.java:997)` → `_setDataSource` | Android SDK | 主线程同步创建 `MediaPlayer` 切入 JNI |
| **JNI / Native** | `#08 android_media_MediaPlayer_setDataSourceFD` → `#07 MediaPlayer::setDataSource` | `libmedia_jni.so` / `libmedia.so` | 请求远端 `MediaPlayerService` 创建播放实例 |
| **Binder 代理 (`#06`) ★** | `android::BpMediaPlayerService::create` | `libmedia.so` | `Bp`（客户端代理）发往 `/system/bin/mediaserver` |
| **同步等待 (`#03`) ★** | `android::IPCThreadState::waitForResponse` | `libbinder.so` | 未带 `FLAG_ONEWAY`，死等内核返回 `BR_REPLY` |
| **系统调用 (`#00`) ★** | `talkWithDriver` → `ioctl` → `__ioctl+8` | `libbinder.so` / `libc.so` | 陷入 `/dev/binder` 内核态睡眠（`state=S`，`wchan=binder_thread_read`） |

---

## 五、第五步：科学解读 ANR 主日志中的 `CPU usage`、`Load` 与 `PSI`

当主线程处于 `Runnable`（疑似 CPU 饥饿）或 `nativePollOnce`（看似空闲）时，必须结合 AMS 打印到 `logcat` / DropBox 的系统负载报告交叉验证，同时避免常见指标误读：

| 指标 | 正确读法 | 常见误读警示 |
| :--- | :--- | :--- |
| **`CPU usage from Xms to Yms ago`** | 看采样窗口内总 CPU 占比、`user`/`kernel`/`iowait` 分布以及高占比异常进程 | ① 多核环境下单进程多核合计占比可超过 `100%`（`system_server` 合计超 `100%` 不代表其主线程阻塞，须分线程核查）；② `TOTAL` 行用全部核 `/proc/stat` 增量作分母，非 `idle` 含 `iowait`，不能当纯执行利用率或与进程行直接相减；③ `faults` 是采样区间缺页事件数，不等于内存分配量或磁盘 I/O 字节数 |
| **`Load: a / b / c`** | 1 / 5 / 15 分钟指数衰减平均可运行 (`R`) 与不可中断等待 (`D`) 任务数 | 8 核设备 `Load=8` 可能是 8 个任务跑 CPU，也可能是 8 个线程陷入 `D` 状态等磁盘 I/O；且长窗口平均值会稀释 5 s 短暂 ANR，**不能单独证明 CPU 满载** |
| **PSI (`MemoryPressureUtil.currentPsiState()`)** | 查看 `cpu`、`io`、`memory` 的 `some` / `full` 以及窗口内 **`total` 增量**，衡量任务因资源不足而停顿的时间 | ① 诊断本次 ANR 须看窗口内 `total` 增量，不可直接拿开机累计值下结论；② `cpu.pressure` 的 `full` 恒为 `0`（因为内核不会让全部 CPU 同时被 CPU 饥饿停顿） |

> **核心原则**：静态堆栈只证明采样瞬间的停驻点，不能单独证明它耗尽了整个超时窗口；CPU / Load / PSI 只提供环境证据，必须与线程栈、时间窗口对齐后才能形成因果链。

---

## 六、主线程 5 种经典阻塞形态决策树

```mermaid
flowchart TD
    Start["定位受害进程 main 线程"] --> Q1{"观察 ART 状态 + Linux state + 栈顶"}
    Q1 -->|"1. Runnable + state=R + 高 utm"| P1["主线程重计算 / 死循环 -> 直接优化栈顶循环或算法"]
    Q1 -->|"2. Runnable + state=R + 低 utm + 高 schedstat 排队 / cgrp=background"| P2["CPU 饥饿或限流 -> 查 CPU usage / PSI 与 Extra PIDs"]
    Q1 -->|"3. Blocked + waiting to lock"| P3["进程内 Java 锁竞争或死锁 -> 按 tid 找 held by 画锁依赖环"]
    Q1 -->|"4. Native 或 Waiting + state=S + waitForResponse / pthread_mutex_lock / Unsafe.park"| P4["同步 IPC 或本地等待 -> IPC 按 Bp->Bn 追对端; 本地等查唤醒方/IO"]
    Q1 -->|"5. Native + MessageQueue.nativePollOnce"| P5["主线程空闲态 -> 查瞬时恢复 / CPU 饥饿 / 同步屏障 / goAsync / 无焦点"]
```

后续 [04 章](04-进程内阻塞与主线程陷阱.md) 与 [05 章](05-跨进程Binder与渲染阻塞.md) 将沿此决策树全面展开 Android 上层全部进程内与跨进程 ANR 场景。
