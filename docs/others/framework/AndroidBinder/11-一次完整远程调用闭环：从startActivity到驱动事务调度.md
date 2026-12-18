# 11. 一次完整远程调用闭环：从 `startActivity` 到驱动事务调度

> **开篇定位**：完成服务注册与获取后，Binder 终于进入每天发生数百万次的主战场——**业务方法远程调用**。本篇首先定格经典的 Client/Server **11 步交互状态机**，再以 `activityManager.startActivity()` 为线索走完 Java → JNI → Native → 内核 `binder_transaction()` 完整闭环，同时补齐**优先级继承、oneway 串行队列、死亡通知与进程退出回收**四大关键运行时机制，最后以本地 `/home/liang/Project/binder/` 纯 C Demo 做“去框架化”极简印证。

![一次完整同步远程调用闭环：startActivity() 与 11 步事务状态机](images/11-full-rpc-sequence.png)

---

## 11.1 Client / Server 11 步完整交互状态机

无论上层业务多么复杂，任意一次同步 Binder RPC 调用在驱动视角下都严格遵循这 **11 个动作**：

1. **Server 休眠就绪**：Server 启动并进入 `joinThreadPool()` 后，Binder 线程在 `binder_thread_read()` 中进入可中断休眠，等待请求。
2. **Client 发送请求**：Client 将打包好的 `BC_TRANSACTION` 经 `ioctl(BINDER_WRITE_READ)` 发送给 Binder 驱动。
3. **驱动唤醒 Server**：驱动完成寻址与一次拷贝后，把事务挂入 Server 队列并唤醒空闲的 Server Binder 线程。
4. **驱动回执 Client**：驱动同时向 Client 写入 `BR_TRANSACTION_COMPLETE`，告知“请求已安全接单”。
5. **Client 进入休眠等待**：Client 消费完回执，再次发起读 `ioctl` 在 `binder_thread_read()` 中挂起，等待 Server 回复。
6. **驱动投递事务给 Server**：被唤醒的 Server 线程读取到 `BR_TRANSACTION`（数据指针直指只读映射物理页）。
7. **Server 执行并回复**：Server 解包调用真实业务方法，将返回值写入 `reply`，连同释放缓冲指令发出 `BC_REPLY`。
8. **驱动唤醒 Client**：驱动收到 `BC_REPLY`，沿 `transaction_stack` 找回原 Client 线程，拷贝结果并唤醒 Client。
9. **驱动回执 Server**：驱动向 Server 写入 `BR_TRANSACTION_COMPLETE`，告知“回复已安全接单”。
10. **Server 回到休眠**：Server 线程处理完毕，继续在 `binder_thread_read()` 中休眠等待下一笔请求。
11. **驱动投递回复给 Client**：被唤醒的 Client 读出 `BR_REPLY`，解包返回值并归还缓冲，上层方法如本地调用般返回。

---

## 11.2 端到端源码走读：一次 `startActivity()` 如何穿透四层？

### 1. Client 侧（Java → JNI → Native）

1. **AIDL Proxy 组包**：App 调用 `ActivityManager.getService().startActivity(...)`，实际落入 `IActivityManager.Stub.Proxy.startActivity()`：
   - `Parcel.obtain()` 准备 `_data` 与 `_reply`；
   - `_data.writeInterfaceToken("android.app.IActivityManager")`；
   - 依次序列化 `IApplicationThread`（匿名 Binder）、`callingPackage`、`Intent`、`Bundle` 等参数；
   - 调用 `mRemote.transact(Stub.TRANSACTION_startActivity, _data, _reply, 0)`。
2. **Java → JNI → Native**：
   `BinderProxy.transact()` → `transactNative()` → `android_os_BinderProxy_transact()`（`android_util_Binder.cpp:1445`）取出底层 `BpBinder(7)` → `BpBinder::transact()` → `IPCThreadState::transact(7, code, data, reply, 0)`。
3. **陷入内核**：`IPCThreadState::talkWithDriver()` 填充 `binder_write_read`，调用 `ioctl(mDriverFD, BINDER_WRITE_READ, &bwr)`。

### 2. 内核驱动核心调度：`binder_transaction()`（`AAOS13_kernel/common/drivers/android/binder.c:2774`）

驱动收到 `BC_TRANSACTION` 后进入最核心的 `binder_transaction()`，关键步骤如下：

```c
/* AAOS13_kernel/common/drivers/android/binder.c:2873（handle 反查段） */
if (tr->target.handle) {
    struct binder_ref *ref;
    binder_proc_lock(proc);
    ref = binder_get_ref_olocked(proc, tr->target.handle, true); // ① 查 Client refs_by_desc
    target_node = ref->node;                                      // ② 找到 AMS binder_node
    target_proc = target_node->proc;                              // ③ 找到 SystemServer binder_proc
    ...
} else {
    target_node = context->binder_context_mgr_node;               // handle == 0 才走 ServiceManager
    target_proc = target_node->proc;
}
```

紧接着驱动在同一次调用里一气呵成完成 6 件事：
1. **记录调用方真实身份**：`t->sender_euid = task_euid(proc->tsk)` 与 `sender_pid` 由内核自动填入，服务端调用 `Binder.getCallingUid()/Pid()` 读到的正是这里，完全不可伪造。
2. **检测同步调用嵌套（防死锁回环）**：若 B 正在处理 A 的同步事务期间反向同步调用 A，驱动沿 `thread->transaction_stack` 查到原 A 线程，直接把回调事务投递给**原 A 线程**而不是随机挑新线程，避免单线程互等死锁！
3. **目标进程分配接收缓冲**：调用 `binder_alloc_new_buf(&target_proc->alloc, data_size, offsets_size, ...)` 在 `SystemServer` 的 1 MB 映射区中 best-fit 切块并按需铺页。
4. **一次拷贝与对象翻译**：调 `binder_alloc_copy_user_to_buffer()` 把 `_data` 拷入目标物理页，再遍历 `offsets` 把参数里的 `IApplicationThread` 翻译为 `SystemServer` 侧的 `BINDER_TYPE_HANDLE`。
5. **压入事务栈与优先级继承**：
   - 将当前事务 `t` 压入 Client 的 `thread->transaction_stack`；
   - 对同步事务（非 `TF_ONE_WAY`），执行 **`binder_transaction_priority()`** 将被唤醒的 Server 线程临时提权至与 Client 相当的调度优先级（防止高优 UI 线程被低优后台 Binder 线程阻塞产生**优先级反转**），事务结束后恢复为 `binder_open` 记录的 `default_priority`。
6. **选队列唤醒 Server**：优先从 `target_proc->waiting_threads` 摘出一个空闲 `binder_thread`（否则挂入 `target_proc->todo`；若无空闲线程且 `requested_threads + started < max_threads`，下发 `BR_SPAWN_LOOPER`），调用 `wake_up_interruptible()` 唤醒 Server！

### 3. Server 侧执行与回传

1. `SystemServer` 的空闲 Binder 线程在 `binder_thread_read()` 被唤醒，向用户态写入 `BR_TRANSACTION`（`target.ptr = node->ptr`，`cookie = node->cookie`，`data.ptr.buffer = 映射只读地址`）。
2. `IPCThreadState::executeCommand()` 取出 `BBinder* b = reinterpret_cast<BBinder*>(tr.cookie)`（即 AMS 的 `JavaBBinder`），调 `b->transact()` → `JavaBBinder::onTransact()` → JNI 回调 Java `Binder.execTransact()` → `IActivityManager.Stub.onTransact()`。
3. `onTransact()` 校验 `enforceInterface` → `switch (TRANSACTION_startActivity)` → 反序列化参数并真正执行 `AMS.startActivity()` → 把 `int _result` 写入 `reply`。
4. 返回 `IPCThreadState` 后：
   - 发送 **`BC_FREE_BUFFER`** 归还刚才读完的请求缓冲区（物理页退回 `binder_alloc_lru`）；
   - 发送 **`BC_REPLY`** 把 `_reply` 交回驱动；
   - 驱动沿 `in_reply_to->from` 找到正在休眠的 App 主线程，在 App 的 `binder_alloc` 分配回复缓冲并一次拷贝写入，唤醒 App 线程！
5. App 主线程醒来读出 `BR_REPLY` 中的 `_result`，发 `BC_FREE_BUFFER` 归还回复缓冲，`startActivity()` 调用圆满结束！

---

## 11.3 四大关键运行时机制补充

### 1. 同步调用 vs `oneway` 异步事务调度差异

| 维度 | 同步事务（默认） | `oneway` 异步事务（`TF_ONE_WAY`） |
| --- | --- | --- |
| **Client 阻塞边界** | 阻塞至服务端完成并收到 `BR_REPLY` | 收到 `BR_TRANSACTION_COMPLETE` 即返回（**仅代表驱动接单，不代表服务端已执行！**） |
| **排队与并发** | 只要有空闲 Binder 线程即可并发执行 | **同一 `binder_node` 严格串行**：第一笔执行时后续挂入 `node->async_todo`，释放 buffer 才派下一笔；不同 node 可并行 |
| **优先级继承** | 支持（继承调用方线程优先级） | **不继承**调用方优先级（仅受 `node->min_priority` 约束） |
| **缓冲区配额** | 共享总窗口（约 1 MB） | 受 `free_async_space` 限制（最多总窗口一半，约 508 KB） |

### 2. 引用计数与死亡通知（`linkToDeath` / `BR_DEAD_BINDER`）

- 驱动通过 `binder_node` 的 `local_strong_refs` / `internal_strong_refs` 与 `binder_ref` 协同维护跨进程对象生命周期：只要有任一客户端持有强引用，驱动就经 `BR_ACQUIRE` 保持服务端 `BBinder`（及 Java `GlobalRef`）存活。
- 客户端可对远端 `IBinder` 调用 `linkToDeath(recipient, 0)`，向驱动下发 `BC_REQUEST_DEATH_NOTIFICATION`，在对应 `binder_ref->death` 登记监听。
- 一旦服务端进程死亡，驱动销毁其 `binder_node` 并遍历 `node->refs` 链表，向所有登记过的客户端投递 **`BR_DEAD_BINDER`**，最终回调 `DeathRecipient.binderDied()`；同时任何发往已死对象的后续事务都会收到 `BR_DEAD_REPLY`（Java 层抛 `DeadObjectException`）。

### 3. 进程退出时的自动资源回收：`binder_flush` 与 `binder_release`

进程正常或异常退出时，Linux 内核自动关闭该进程所有已打开的 `fd`，无需应用主动注销服务：
1. **`binder_flush()`（`binder.c:5527`）**：遍历 `proc->threads`，把所有阻塞等待的线程标为 `looper_need_return = true` 并唤醒退出。
2. **`binder_release()`（`binder.c:5558`）**：最后一个文件引用关闭时触发，将繁重的清理工作推入内核工作队列 **`binder_deferred_func`** 延迟异步执行（释放所有 `binder_node` 并群发死亡通知、释放所有 `binder_ref`、调用 `binder_alloc_deferred_release()` 彻底清理映射页与 `binder_buffer`、从全局 `binder_procs` 摘除）。

---

## 11.4 “去框架化”印证：纯 C 最小 Binder 程序剖析

为了彻底破除对 AIDL/Framework 的神秘感，来看本地 `/home/liang/Project/binder/` 中的极简纯 C 服务端与客户端（不到 60 行核心代码，**没有任何 Proxy/Stub/JNI**，照样跑通完整 Binder IPC）：

**服务端 `/home/liang/Project/binder/binder_server.c` 主流程**：
```c
int main(int argc, char **argv) {
    struct binder_state *bs;
    /* 1. open("/dev/binder") + mmap(128KB) */
    bs = binder_open("/dev/binder", 128 * 1024);
    /* 2. 向 handle=0 (ServiceManager) 注册服务名 "hello"，把函数指针 hello_service_handler 作为 ptr 传进内核 */
    svcmgr_publish(bs, BINDER_SERVICE_MANAGER, "hello", hello_service_handler);
    /* 3. 进入无限 ioctl 循环：收到事务后从 txn->target.ptr 取回函数指针并按 txn->code 分发 */
    binder_loop(bs, test_server_handler);
    return 0;
}
```

**客户端 `/home/liang/Project/binder/binder_client.c` 主流程**：
```c
int main(int argc, char **argv) {
    struct binder_state *bs = binder_open("/dev/binder", 128 * 1024);
    /* 1. 向 handle=0 查询 "hello"，直接拿到整型 handle */
    g_handle = svcmgr_lookup(bs, BINDER_SERVICE_MANAGER, "hello");
    /* 2. 手工拼装 binder_io (Parcel)，按 (g_handle, HELLO_SVR_CMD_SAYHELLO) 直接发起 ioctl 调用！ */
    sayhello();
}
```

这个最小 C Demo 直观印证了全系列最核心的本质：**Binder 驱动协议只认 `open` + `mmap` + `handle` + `code` + `ioctl(BINDER_WRITE_READ)`；庞大优雅的 `libbinder`、JNI、AIDL `Proxy`/`Stub` 全部都是建立在这几条极简原语之上的工程封装。**

---

## 11.5 本章小结与衔接

至此，**模块四（端到端实战链路）**全部收官！从开机初始化、服务注册、服务查询，到一次跨四层的 `startActivity()` RPC 与极简 C Demo，整个 Binder 世界的每一块拼图都已严丝合缝。

接下来进入最后一个模块——**模块五（工程治理、线上排障与面试闭环）**。在 [12. 工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链](12-工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链.md) 中，我们将把所有底层机制转化为线上秒杀故障的实战排障手册！

---

[← 上一篇：10-端到端实战：AMS服务注册与客户端获取全链路](10-端到端实战：AMS服务注册与客户端获取全链路.md) | [返回总目录](README.md) | [下一篇：12-工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链 →](12-工程实战与线上排障：缓冲区耗尽、线程池饥饿与诊断工具链.md)
