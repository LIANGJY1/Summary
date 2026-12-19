# Binder Native 层与 JNI 映射

**Q1: [learning] Binder 实体、Binder 引用、handle、Proxy 与 Stub 如何串联，能不能不要 Proxy 和 Stub？**

进程隔离导致 A 进程的内存地址对 B 进程无效，因此跨进程调用通过 **Proxy → handle → binder_ref → binder_node → Stub** 串联：

```text
Client 业务代码: camera.openCamera()
  ▼
Proxy（BpXXX / Stub.Proxy + BinderProxy）── 持有 handle = 8，打包 Parcel，调 transact()
  ▼
Binder Driver（/dev/binder）────────────── handle = 8 → Client 的 binder_ref → Server 的 binder_node
  ▼
Stub（BnXXX / 继承 android.os.Binder）───── 驱动唤醒 Server 线程，onTransact() 按 code 解包分发
  ▼
Server 真实实现: CameraService.openCamera()
```

5 个核心概念与底层数据结构：

1. **Binder 实体（binder_node）**：Server 在内核中的化身，挂在服务端进程的 `binder_proc` 中，记录用户空间真实对象地址（`ptr` / `cookie`）与所属进程。
2. **Binder 引用（binder_ref）**：Client 在内核中持有的远端凭证，每个 `binder_ref` 指向唯一一个 `binder_node`，而一个 `binder_node` 可被多个进程的 `binder_ref` 指向。
3. **handle（整型编号）**：ServiceManager 返回给 Client 的不是对象指针，而是 Client 进程内核 `refs_by_desc` 红黑树中对应 `binder_ref` 的描述符 `desc`。唯一特例是 `handle = 0`，由驱动硬编码保留给当前域的 ServiceManager，无需查询即可直接访问。
4. **Proxy（客户端代理）**：Native 称 `BpXXX`、Java 称 `Stub.Proxy`（封装 `BinderProxy`），仅持有远端句柄 `mRemote`，负责将参数写入 Parcel 并调用 `transact()` 陷入内核。
5. **Stub（服务端存根）**：Native 称 `BnXXX`、Java 称 `Stub`（继承 Binder），在 `onTransact(code, data, reply, flags)` 中按事务码解包并分发至真实业务方法。

架构本质边界：**理论上完全可以不要 Proxy 与 Stub**（纯 C 客户端可直接手写 Parcel + `ioctl` 传 `handle` 与 `code`）。Proxy / Stub 并非驱动协议的强制要求，而是 Framework 为隐藏序列化与 `ioctl` 细节、提供面向对象 RPC 体验而设计的上层封装。

**Q2: [learning] tombstone 里 "RefBase: object ... with strong count 1 deleted. Double owned?" 是什么错？**

这个 `RefBase` fatal 表示对象被显式析构时仍有强引用计数，日志中的 `strong count 1` 说明至少还有一个强引用。常见原因是手动 `delete` 了仍由 `sp<>` 持有的对象，或在 Java/native 包装层让显式销毁与 native 强引用生命周期失配。不能只凭文案认定 GC/finalize 是根因，必须从实际析构调用栈确认所有权冲突。

1. **定位**：tombstone 的 `Abort message:` 给出断言和对象地址。backtrace 指向触发显式析构的调用路径，沿其调用方检查对象所有权。
2. **相关断言**：把栈上对象交给 `sp` 会因引用计数无处存放而触发拦截。弱计数下溢、显式析构后使用弱引用也可能触发其他专门断言，应以实际 message 和栈为准。
3. **调试与修复**：竞态类问题可启用 libutils 引用计数调试构建后重现。修复时收敛所有权，让对象只由一种生命周期机制负责释放。
