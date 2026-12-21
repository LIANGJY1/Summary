# Binder 内核对象与生命周期

**Q1: [learning] Binder 驱动如何关联进程、线程、节点与引用？**

客户端通过进程内的引用描述符定位服务端对象。路由时要区分四类内核结构。

1. **binder_proc** 对应一次 Binder 设备打开建立的上下文，维护线程、节点、引用和进程级待处理队列。
2. **binder_thread** 记录参与通信的线程和线程级队列，支持嵌套同步调用的定向分派。
3. **binder_node** 表示某个进程导出的本地 Binder 实体，记录所属进程及用户态对象标识。
4. **binder_ref** 表示引用方对节点的引用。非零 handle 在调用方的 refs_by_desc 中查找，多个进程的引用可指向同一节点。

handle 为 0 时，驱动走当前 Binder 上下文的管理节点。不同上下文的管理节点彼此独立。

**Q2: [learning] 为什么服务进程已死，客户端还持有 Binder 句柄？**

句柄代表本地引用，不能保证远端进程仍然存活。强引用能维持对象生命周期，却无法阻止进程崩溃或被终止。

1. **正常释放**。驱动跟踪引用方的强弱计数及节点的本地、内部和临时引用，条件满足后才能回收节点。释放最后一个客户端强引用不等于服务进程死亡。
2. **远端退出**。节点失去所属进程后仍可能被本地引用指向。已登记死亡通知的客户端可收到 BR_DEAD_BINDER，同步事务也可能收到 BR_DEAD_REPLY。
3. **服务恢复**。同名服务重新注册会产生新的对象引用。客户端需要重新获取代理，旧句柄不会自动改指新服务。

依据：drivers/android/binder.c 的 binder_node_release、binder_transaction、binder_thread_read。

**Q3: [learning] binder_flush 与 binder_release 如何清理 Binder 资源？**

flush 负责通知等待线程返回，release 在文件对象最后一个引用释放后安排上下文清理。关闭一个描述符未必触发最终释放。

1. **binder_flush** 安排延迟刷新，标记相关线程需要返回并唤醒等待者。
2. **binder_release** 安排延迟释放，清理线程、待处理工作、节点和引用。仍有外部引用的节点可以暂时保留为失效节点。
3. **业务边界**。进程异常退出也会触发内核资源清理，但业务注销代码未必运行。跨进程会话应能通过死亡通知等机制清理。

依据：drivers/android/binder.c 的 binder_fops、binder_deferred_flush、binder_deferred_release。
