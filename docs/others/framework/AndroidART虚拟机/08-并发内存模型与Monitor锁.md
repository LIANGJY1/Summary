# 08. 并发内存模型与 Monitor 锁：为什么多线程会出诡异 Bug

> 你有没有遇到过这种诡异 Bug：单线程跑得好好的代码，放到多线程里突然“后台循环停不下来”，或者全局单例莫名其妙抛出 `NullPointerException`？这背后不是 Java 出了错，而是**手机里的 ARM64 多核芯片有私有高速缓存和指令重排**。本章先用 2 段 5 行代码看懂 JMM 与 `volatile`，再把 `synchronized` 底层怎么靠对象头 4 字节实现“轻量锁 → 重量锁”彻底讲透。

---

## 8.1 两个 5 行代码 Bug：看懂 ARM64 缓存、重排与 `volatile`

### Bug 1：后台任务死循环停不下来（可见性问题）

```java
// 反例：漏写 volatile
boolean isCancelled = false;

// 子线程：一直轮询直到取消
void runTask() {
    while (!isCancelled) { /* 干活 */ }
}
// 主线程点击取消按钮：isCancelled = true;
```

**为什么子线程死活停不下来？**
- 手机 CPU 有 8 个核心，每个核心有自己的高速小仓库（L1/L2 缓存）。
- 主线程在核心 1 上把 `isCancelled` 改成了 `true`，可能只写进了核心 1 的私有缓存，还没刷回主内存（RAM）；同时 JIT 优化看到子线程在核心 2 里从没改过 `isCancelled`，干脆把它读进寄存器再也不去主内存看了——于是后台线程死循环白白耗电！

### Bug 2：单例对象莫名空指针（指令重排问题）

```java
// 反例：DCL 单例漏写 volatile
private static Repo instance;
public static Repo getInstance() {
    if (instance == null) {
        synchronized (Repo.class) {
            if (instance == null) {
                instance = new Repo(); // 隐患就在这一行！
            }
        }
    }
    return instance;
}
```

**为什么另一条线程可能拿到“半成品”崩溃？**
- `instance = new Repo();` 在底层其实是三步：① 分配内存；② 执行构造方法初始化字段；③ 把内存地址赋给 `instance`。
- 手机普遍使用 **ARM64 弱内存序芯片**，为了跑得更快，CPU 可能把顺序重排成 **① → ③ → ②**（先把地址赋给 `instance`，再慢慢初始化字段）。如果就在 ③ 和 ② 之间，另一条线程进来看到 `instance != null` 直接拿去用，读到的字段全是 `null` 或 `0`，立刻抛出 **`NullPointerException`**！

![JMM 主内存、工作内存与 volatile 内存屏障模型](images/08-jmm-memory-model.png)

### 解法：JMM 规范与 `volatile` 内存屏障

**JMM（Java Memory Model）** 把硬件细节抽象成统一契约（Happens-Before 规则）。给变量加上 **`volatile`** 后，ART 在生成 ARM64 机器码时会自动插入**内存屏障指令**（`dmb` 或 `ldar`/`stlr`）：
1. **保证可见性**：`volatile` 写强制把数据刷回主内存，`volatile` 读强制从主内存拉取最新值（治好 Bug 1）；
2. **禁止指令重排**：屏障前后的读写不准互相插队（治好 Bug 2）；
3. **唯一边界（不保证复合操作原子性）**：`count++` 底层是“读 → 加 1 → 写”三步，两条线程同时读到 `10` 再各自写回 `11` 仍会丢一次计数——多线程累加必须用 **`AtomicInteger`** 或加锁。

---

## 8.2 `synchronized` 的幕后：ART 对象头 4 字节的“两级锁”

### 1. 为什么同步块里抛异常不会导致死锁？

当你写下 `synchronized (lock) { doSomething(); }`，编译器在字节码里会自动插**两份解锁指令（`monitorexit`）**：一份放在正常结束处，另一份放在异常表兜底路径。哪怕 `doSomething()` 抛出 `NullPointerException` 提前跳出，虚拟机也会自动走异常路径释放锁，避免后续线程（含 UI 主线程）永久死锁引发 ANR。

### 2. ART 的轻量锁（`ThinLock`）→ 重量锁（`FatLock`）

还记得第 04 篇讲的 8 字节对象头吗？里面有 **4 字节（32 位）的 `LockWord`**。和桌面 HotSpot（无锁 → 偏向锁 → 轻量锁 → 重量锁，且 JDK 15 已废弃偏向锁）不同，**ART 从一开始就没有偏向锁，直接做了极其紧凑的“两级锁”**：

![HotSpot 锁升级路径与 Android ART LockWord 两级模型对比](images/09-lock-escalation-compare.png)

1. **绝大多数无竞争场景 → `ThinLock`（轻量锁，用户态极速完成）**：
   - 只有线程 A 来加锁时，ART 不找操作系统内核，也不 `new` 任何额外锁对象，直接用一条原子 **CAS 指令**把对象头 `LockWord` 里的“持有者线程 ID”改成线程 A（同一线程重复进锁就把重入计数 `+1`），几纳秒搞定。
2. **出现抢锁 / 调用 `wait()` / 算过 `hashCode` → 膨胀为 `FatLock`（重量锁）**：
   - 假如线程 A 还没放锁，线程 B 也来抢这把锁；或者代码里调用了 `obj.wait()`；或者对象头里之前已经缓存了 `identityHashCode` 腾不出地方放线程 ID——ART 就会从锁池里分配一个真正的重量级监视器对象 `art::Monitor`，把它的编号塞进 `LockWord`，并让抢锁失败的线程**进入内核态挂起睡觉**，等释放后再唤醒。

| `LockWord` 高 2 位 | 其余 30 位存什么 | 代表状态 |
| --- | --- | --- |
| **`00`** | 12 位重入计数 + 16 位持有线程 ID | 未锁定（owner=0）或 **ThinLock（轻量锁）** |
| **`01`** | 28 位 `MonitorId`（指向 `art::Monitor`） | **FatLock（重量锁）** |
| **`10`** | 28 位 `HashCode` | 已缓存 `identityHashCode`（再加锁直接膨胀） |
| **`11`** | 29 位 `ForwardingAddress` | 第 06 篇讲的 GC 并发搬家转发地址 |

### 3. Android 工程正反对照：为什么不能在锁里做耗时操作？

- **正例（锁粒度收敛在微秒级，保住 `ThinLock`）**：如系统 `SystemServiceRegistry`，只在读写缓存数组的几微秒内加锁，**释放锁之后**再去创建重型服务实例，几乎不触发竞争。
- **反例（粗粒度大锁把主线程挂死 ANR）**：后台线程用 `synchronized (this)` 包住耗时 3 秒的读写文件或网络请求，此时主线程在 `onResume()` 里调了另一个 `synchronized` 方法读配置——锁瞬间膨胀为 `FatLock`，主线程被内核挂起超过 3 秒直接触发 **输入超时 ANR**！

> **底层源码映射（可按需深挖）**
> - 32 位 `LockWord` 编码：`art/runtime/lock_word.h`:37-68；
> - 加锁与膨胀逻辑：`Monitor::MonitorEnter()` 与 `Monitor::Inflate()`（`art/runtime/monitor.cc`:1037、`:1104`）。

---

[← 上一篇：07-混合执行引擎与dexopt编译](07-混合执行引擎与dexopt编译.md) | [返回总目录](README.md) | [下一篇：09-JNI与Native边界 →](09-JNI与Native边界.md)
