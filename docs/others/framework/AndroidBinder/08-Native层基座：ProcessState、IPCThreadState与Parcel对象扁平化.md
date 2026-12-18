# 08. Native 层基座：`ProcessState`、`IPCThreadState` 与 `Parcel` 对象扁平化

> **开篇定位**：如果直接让每个服务和 App 自己拼装 `binder_write_read` 和调 `ioctl`，整个 Android 生态将寸步难行。Google 在驱动之上构建了 C++ 核心库 **`libbinder`**（`frameworks/native/libs/binder/`），将进程连接、线程通信、代理/实体抽象与跨进程对象序列化封装为四大支柱：`ProcessState`、`IPCThreadState`、`BpBinder`/`BBinder` 与 `Parcel`。本篇结合本地 **AAOS 13** 源码逐层拆解。

![Native 层 libbinder 核心类体系与 Parcel 双区对象扁平化](images/08-native-binder-classes.png)

---

## 8.1 用户态三层封装格局：C 层、C++ 层与 Java 层

在进入 `libbinder` 之前，先明确用户态的三层代码分布：
1. **C 封装层（薄封装）**：如 `/home/liang/Project/binder/binder.c` 或早期 AOSP `servicemanager/binder.c`，直接对 `open`/`mmap`/`ioctl` 与 `binder_io` 做极简 C 函数封装，主要用于底层教学或极简守护进程。
2. **C++ / Native 层（`libbinder.so`）**：Android 跨进程通信的真正引擎！提供 `ProcessState`、`IPCThreadState`、`IBinder`/`BpBinder`/`BBinder`、`IInterface`/`BpInterface`/`BnInterface` 与 `Parcel`。所有 Native 服务与 Java 服务的底层都落在这一层。
3. **Java 层（`android.os.*` + JNI）**：通过 `android_util_Binder.cpp` 经 JNI 桥接复用 `libbinder`（详见 [09 篇](09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约.md)）。

---

## 8.2 `ProcessState`：进程级 Binder 总管（单例）

每个使用 Binder 的进程内有且仅有一个 `ProcessState` 实例（通过 `ProcessState::self()` 或 `initWithDriver()` 单例创建），它是内核 `binder_proc` 在用户空间的镜像。

**四大核心职责**（`AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp`）：

1. **驱动会话与接收区建立**：构造函数调用 `open_driver()`（`open` + 3 次 `ioctl`）和 `mmap(BINDER_VM_SIZE)`，把结果保存在 `mDriverFD` 与 `mVMStart`。
2. **`handle → BpBinder` 代理缓存表（`mHandleToObject`）**：
   当本进程收到一个远端句柄 `handle` 时，调用 `getStrongProxyForHandle(int32_t handle)`（`ProcessState.cpp:441`）：
   - 先查进程级向量表 `mHandleToObject`（受 `mLock` 保护）；
   - 若该 `handle` 尚未创建代理，则 `BpBinder::PrivateAccessor::create(handle)` 创建新的 `BpBinder` 并存入弱引用（对于 `handle = 0` 会先发 `PING_TRANSACTION` 探活 ServiceManager）；
   - 若已存在则直接复用，确保同一进程对同一远端句柄的代理对象唯一且引用计数一致。
3. **获取 Context Manager 入口**：`getContextObject(nullptr)` 直接调用 `getStrongProxyForHandle(0)`，返回指向 ServiceManager 的 `BpBinder(0)`。
4. **Binder 线程池孵化（`startThreadPool()` / `spawnPooledThread()`）**：
   - `startThreadPool()`（`ProcessState.cpp:319`）在进程首次需要接收远端调用时主动创建 **1 条** 主工作线程（`PoolThread(isMain = true)`），线程入口调用 `IPCThreadState::self()->joinThreadPool(mIsMain)` 发送 `BC_ENTER_LOOPER` 进入驱动等待循环。
   - 当并发事务涌入且无空闲线程时，内核在 `binder_thread_read()` 中检查已派生线程数低于 `proc->max_threads`（默认 15），便向用户态下发 **`BR_SPAWN_LOOPER`**；用户态收到后调用 `spawnPooledThread(false)` 再按需派生新的 `PoolThread`（发送 `BC_REGISTER_LOOPER`）加入线程池。

> **关键认知**：这就是为什么一个普通进程默认 Binder 线程上界是 `15 + 1 = 16`（1 个 `startThreadPool` 主动创建的主线程 + 最多 15 个驱动经 `BR_SPAWN_LOOPER` 按需派生的线程；若业务线程还显式调了 `joinThreadPool()` 则继续叠加）。

---

## 8.3 `IPCThreadState`：线程级通信引擎（TLS 单例）

如果说 `ProcessState` 是“进程的身份证”，那么 **`IPCThreadState` 就是“每个线程手里真正与驱动对话的话筒”**。它通过 POSIX 线程局部存储（`pthread_key_t gTLS`）实现**每线程单例**（`IPCThreadState::self()`），保证多线程并发读写 `mOut`/`mIn` 缓冲区互不干扰。

**四大核心方法全解析**（`AAOS13_study/frameworks/native/libs/binder/IPCThreadState.cpp`）：

1. **`transact(handle, code, data, reply, flags)`（`IPCThreadState.cpp:797`）**：
   - 调用 `writeTransactionData(BC_TRANSACTION, flags, handle, code, data)` 把 `BC_TRANSACTION` 命令字和 `binder_transaction_data` 写入线程私有的 `mOut` 缓冲区。
   - 若未设置 `TF_ONE_WAY`（同步调用）：调用 `waitForResponse(reply)` 循环等待最终 `BR_REPLY`；
   - 若设置了 `TF_ONE_WAY`（异步调用）：同样调用 `waitForResponse(nullptr)`，但只要收到驱动的 `BR_TRANSACTION_COMPLETE`（表示驱动已接单入队）便立刻返回！
2. **`talkWithDriver(bool doReceive)`（`IPCThreadState.cpp:1119`）**：
   - 构造 `struct binder_write_read bwr`，把 `mOut` 挂到 `write_buffer`，把 `mIn` 挂到 `read_buffer`，执行 **`ioctl(mProcess->mDriverFD, BINDER_WRITE_READ, &bwr)`**。
   - 一次系统调用同时完成“冲刷待发命令”和“拉取驱动回执/新事务”，并将未消费数据按 `write_consumed` / `read_consumed` 维护游标。
3. **`waitForResponse(Parcel *reply)`（`IPCThreadState.cpp:1010`）**：
   - 在 `while (1)` 中反复调 `getAndExecuteCommand()`：
     - 遇到 `BR_TRANSACTION_COMPLETE`：oneway 直接退出，同步调用则继续循环等 `BR_REPLY`；
     - 遇到 `BR_DEAD_REPLY` / `BR_FAILED_REPLY` / `BR_FROZEN_REPLY`：翻译为对应错误码（`DEAD_OBJECT`、`FAILED_TRANSACTION` 等）结束等待；
     - 遇到 `BR_REPLY`：把内核映射到本进程接收区的 `tr.data.ptr.buffer` 与 `offsets` 通过 **`reply->ipcSetDataReference(..., freeBuffer)`** 零拷贝挂载到 `reply` 对象（析构时自动触发 `BC_FREE_BUFFER` 归还驱动缓冲），同步调用圆满返回！
4. **`joinThreadPool()` 与 `executeCommand(int32_t cmd)`（`IPCThreadState.cpp:715, 1283`）**：
   - 服务端 Binder 线程常驻 `joinThreadPool()`：写 `BC_ENTER_LOOPER` / `BC_REGISTER_LOOPER` → 循环 `getAndExecuteCommand()` → 在 `executeCommand()` 中 `switch (cmd)` 分发所有 `BR_*` 指令：
     - `BR_TRANSACTION`：用 `tr.data.ptr.buffer` 构造只读 `Parcel buffer`，根据 `tr.target.ptr` 定位 `BBinder* b = reinterpret_cast<BBinder*>(tr.cookie)`（若 `tr.target.ptr == 0` 则使用 ServiceManager 设置的 `the_context_object`），调用 **`b->transact(tr.code, buffer, &reply, tr.flags)`**，非 oneway 时再调用 `sendReply(reply)` 写入 `BC_REPLY` 发回驱动！
     - `BR_INCREFS` / `BR_ACQUIRE` / `BR_RELEASE` / `BR_DECREFS`：同步维护本地 `BBinder` 强弱引用计数。
     - `BR_SPAWN_LOOPER`：回调 `mProcess->spawnPooledThread(false)` 扩容线程池。
     - `BR_DEAD_BINDER`：派发 `BpBinder::sendObituary()` 触发客户端 `DeathRecipient::binderDied()`。
   - 线程退出时，TLS 析构函数 `threadDestructor()` 向驱动发 `BINDER_THREAD_EXIT` 回收内核 `binder_thread`。

---

## 8.4 `IBinder`、`BpBinder`、`BBinder` 与 `IInterface` 双轨体系

`libbinder` 用一套极度对称的双轨继承体系把“通用通信”与“具体业务接口”解耦：

| 抽象角色 | 客户端（Proxy 侧） | 服务端（Stub 侧） |
| --- | --- | --- |
| **通用通信载体（继承 `IBinder`）** | **`BpBinder`**（持有 `mHandle`，`transact()` 交给 `IPCThreadState`） | **`BBinder`**（本地实体，`transact()` 调虚函数 `onTransact()`） |
| **业务接口契约（继承 `IInterface`）** | **`BpInterface<IXXX>`**（实现业务接口，内部 `remote()` 指向 `BpBinder`） | **`BnInterface<IXXX>`**（多继承 `IXXX` + `BBinder`，重写 `onTransact()`） |
| **具体服务示例（`MediaPlayerService`）** | `BpMediaPlayerService`（远程服务） | `MediaPlayerService`（本地服务） |

三者的交互非常优雅：业务层只面对公共接口 `IMediaPlayerService`；同进程拿到本地 `Bn` 实例直接虚函数调用；跨进程拿到 `Bp` 代理，经 `BpBinder` → `IPCThreadState` → 驱动 → 服务端 `BBinder::onTransact()` 还原回真实业务方法。

---

## 8.5 `Parcel`：双区内存布局与 Binder 对象扁平化（Flatten / Unflatten）

同进程传对象只需传内存地址指针；但跨进程时地址空间彼此隔离，必须把对象序列化成连续字节流——Android 专为高频 Binder 通信打造的序列化容器就是 **`Parcel`**（相比 Java `Serializable` 反射开销低得多，直接操作内存块）。

### 1. 为什么 `Parcel` 要拆成“数据区 `mData` + 偏移表 `mObjects`”双区结构？

想象一下：如果发送方把一个 `IBinder` 对象混在 10 KB 的普通字符串、整数中间传进驱动，驱动为了把里面的 `IBinder` 翻译成目标进程的 `binder_ref`/`handle`，难道要把整块 10 KB 业务字节流逐字节反序列化一遍吗？当然不行——驱动根本不懂业务数据结构！

`Parcel` 的精妙设计在于**双区分离**：
- **数据区（`mData`）**：按顺序紧凑存放接口描述符、标量数据、以及“拍扁”成定长结构体 `struct flat_binder_object` 的 Binder 对象。
- **对象偏移表（`mObjects`）**：专门记录数据区中**每一个 `flat_binder_object` 所在的字节偏移量**。

发起事务时，`binder_transaction_data` 把 `data_size` 和 `offsets_size` 一并交给内核。驱动无需解析任何业务字段，只需按 `offsets` 数组里的偏移位置精准跳过去，把每个 `flat_binder_object` 逐个翻译即可！

### 2. 扁平化（`flattenBinder`）与反扁平化（`unflattenBinder`）

正如用传真机寄送三维纸盒：先“拍扁”成二维平面传过去，对端再“还原”成三维纸盒。查看本地源码 `AAOS13_study/frameworks/native/libs/binder/Parcel.cpp:220, 1269, 1996`：

```cpp
/* AAOS13_study/frameworks/native/libs/binder/Parcel.cpp:1269, 1996 */
status_t Parcel::writeStrongBinder(const sp<IBinder>& val) {
    return flattenBinder(val);
}

status_t Parcel::readNullableStrongBinder(sp<IBinder>* val) const {
    return unflattenBinder(val);
}
```

**`flattenBinder(const sp<IBinder>& binder)` 三态打包逻辑（`Parcel.cpp:220`）**：

| 传入的 `IBinder` 类型 | 写入 `flat_binder_object.hdr.type` | 携带的关键载荷 | 驱动在 `binder_translate_binder` / `binder_translate_handle` 中的翻译动作 |
| --- | --- | --- | --- |
| **本地对象（`BBinder*`）** | **`BINDER_TYPE_BINDER`** | `obj.binder = local->getWeakRefs()`（`ptr`）；`obj.cookie = local` | 在发送进程建/查 `binder_node` → 在接收进程建/查 `binder_ref` 并分配 `desc` → **原地改写**为 `BINDER_TYPE_HANDLE` + `handle = desc` |
| **远端代理（`BpBinder*`）** | **`BINDER_TYPE_HANDLE`** | `obj.handle = proxy->binderHandle()` | 用 `handle` 在发送进程反查 `binder_ref` → 找到真正 `binder_node`：若接收进程正是 `node->proc` 本尊，则改回 **`BINDER_TYPE_BINDER`**（还原 `ptr`/`cookie`）；否则为接收进程建新 `binder_ref` 并改写为新 `handle` |
| **空指针（`nullptr`）** | `BINDER_TYPE_BINDER`（`binder=0, cookie=0`） | 空占位 | 接收端读出 `nullptr` |

**接收端 `unflattenBinder()` 还原逻辑**：
- 读到 `BINDER_TYPE_BINDER`：说明目标对象就在本进程内，直接把 `flat->cookie` 强转回本地 `BBinder*`（零代理开销！）。
- 读到 `BINDER_TYPE_HANDLE`：调用 `ProcessState::self()->getStrongProxyForHandle(flat->handle)` 返回对应的 `BpBinder` 代理对象！

> **一个极容易忽略的细节**：本地 `BBinder` 一旦被 `flattenBinder()` 打包过，就会调用 `local->setParceled()` 冻结其配置 setter（如 `requestingSid`、`minSchedulerPolicy`），防止跨进程发布后又篡改安全/调度属性。

---

## 8.6 本章小结与衔接

至此，Native 层 `libbinder` 的四大基石已经全线贯通：`ProcessState` 管进程会话与线程池，`IPCThreadState` 管线程级 `ioctl` 收发与命令循环，`BpBinder`/`BBinder` 分离代理与实体，`Parcel` 靠双区结构与 `flat_binder_object` 实现了 Binder 对象本身的跨进程自由传递。

但绝大多数 Android 开发者每天打交道的并不是 C++ `BpBinder`/`BBinder`，而是 Java 层的 `Binder`、`BinderProxy` 以及 `.aidl` 文件。下一篇（[09. Java 层与 JNI 三层映射：Binder、BinderProxy 与 AIDL 契约](09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约.md)）将揭开 `android_util_Binder.cpp` 的神秘面纱，看 Java 对象如何长出 Native 脚，以及 AIDL 生成的 `Stub` 和 `Proxy` 是如何逐行运转的。

---

[← 上一篇：07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转](07-ServiceManager全链路源码剖析：handle=0守护进程的诞生与运转.md) | [返回总目录](README.md) | [下一篇：09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约 →](09-Java层与JNI三层映射：Binder、BinderProxy与AIDL契约.md)
