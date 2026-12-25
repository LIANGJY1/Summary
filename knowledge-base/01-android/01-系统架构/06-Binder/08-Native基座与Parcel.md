# Native 基座与 Parcel 传输

**Q1: [done] ProcessState 是什么？**

ProcessState 是 libbinder 在用户态维护的进程级 Binder 状态对象，为进程连接 Binder 驱动、管理代理和线程池提供入口。Android 13 中，它由 ProcessState::self 等入口按需创建并在进程内复用。

ProcessState 可以直接理解成当前进程在用户态管理 Binder 的总入口对象。它做的第一件事，就是替当前进程打开 Binder 驱动，拿到后续 ioctl()、mmap()、close() 都要使用的那个 fd。

1. **连接驱动**：初始化时打开 Binder 设备，保存文件描述符，并通过 ioctl 检查协议版本和配置驱动。
2. **映射接收区**：通过 mmap 建立 Binder 事务接收缓冲区的用户态映射。
3. **管理代理**：按 handle 查找或创建 BpBinder，让进程引用远端 Binder 对象。
4. **管理线程池**：提供启动和配置 Binder 线程池的入口，服务端线程通过它参与处理事务。

```text
用户态 ProcessState → open 设备 → 内核 binder_open → 创建 binder_proc
                   → mmap → 建立事务接收区映射
```

ProcessState 保存用户态的进程级状态。驱动为这次设备打开创建的 binder_proc 保存内核侧状态，线程级事务收发由 IPCThreadState 处理。

依据：Android 13 frameworks/native/libs/binder/ProcessState.cpp、IPCThreadState.cpp，Linux drivers/android/binder.c 的 binder_open。

**Q2: [learning] RefBase 报 Double owned 时如何定位所有权冲突？**

Double owned 表示 RefBase 对象进入析构时仍有强引用。应先找出谁触发析构，再判断哪个持有者仍未释放。

1. **定位**。根据 tombstone 的 Abort message 核对对象地址和强引用计数，沿析构堆栈查找显式 delete 或包装层释放逻辑。
2. **核对所有权**。检查对象是否已由 sp 管理，又被裸指针或另一套智能指针销毁。Java 包装对象被回收只是可能的触发时机。
3. **修复**。明确唯一的生命周期管理机制，按持有关系释放强引用。竞态问题可在调试构建启用引用跟踪后复现。

**Q3: [learning] Parcel 底层是什么形态的容器？**

普通内核 Binder 的 Parcel 包含顺序数据缓冲区和特殊对象的偏移信息。不同类型不能都当作普通字节原样传递。

1. **普通字段**。Java 层的 writeInt 等经原生方法写入缓冲区，读写位置随操作推进。接收方按相同编码恢复。
2. **特殊对象**。IBinder 引用、文件描述符等还需要对象偏移信息。驱动据此转换接收进程可用的引用或描述符。
3. **格式边界**。平台实现和进程相关对象参与编码，单独保存一段原始字节不能可靠恢复这些资源。Parcel 不适合作为长期持久化协议。

**Q4: [learning] Java 对象在 Android 进程间传递时，Parcelable 与 Serializable 应怎样选择？**

Android 组件传参通常优先选 Parcelable。还要按数据量、生命周期和接收端能力判断。

1. **Android 组件或 Binder IPC：**通常优先使用 `Parcelable`。类型按明确字段顺序写入 Parcel，避免 Java 原生序列化的通用对象图编码与反射成本。实际开销仍取决于载荷结构和读写实现。
2. **实现简单的小型数据**：`Serializable` 使用方便，但通常有更高的反射和编码开销。自定义类型还要管理 `serialVersionUID` 与兼容策略。
3. **较大载荷**：两种格式都不能绕过 Binder 事务缓冲区限制。传 URI、数据库键或文件描述符等间接引用，让接收方按需读取数据。
4. **持久化或网络传输**：用有版本管理能力、适合目标语言与存储介质的格式，例如 JSON 或 Protobuf。不要把 Parcel 或默认 Java 序列化格式直接当成稳定协议。

**Q5: [learning] Parcelable 对象如何通过 Parcel 写入并恢复？**

Parcelable 的写入和恢复依赖同一份字段契约。写入端与读取端必须约定顺序、类型及可空值表示。

1. **写入**。writeToParcel 按顺序写出字段。若包含文件描述符，describeContents 应返回包含 CONTENTS_FILE_DESCRIPTOR 的标志，并汇总嵌套对象的标志。
2. **恢复**。CREATOR 的 createFromParcel 按相同顺序读取并构造对象。两个同类型字段颠倒时可能静默读错，类型不同还可能导致后续解包失败。
3. **数组**。CREATOR 的 newArray 创建指定长度的对象数组，供数组恢复使用。

**Q6: [learning] 跨进程读取 Parcelable 为什么找不到类？**

Bundle 可延迟解包。发送端成功投递后，接收端首次取值才可能发现加载器看不到该类，进而出现 BadParcelableException 等错误。

1. **查定义**。核对实际写入的类名、两端依赖版本和混淆结果。接收进程未包含目标类型时，仅更换加载器无效。
2. **查加载器**。若目标类由插件或专用加载器定义，读取前应给 Bundle 设置可访问该类的加载器。
3. **区分格式错误**。类能够加载后仍失败，再检查 CREATOR 和字段顺序，避免把解析异常误判为事务投递失败。

**Q7: [learning] 为什么不能把 1 MiB 当作 Binder 单次事务的可用容量？**

约 1 MiB 描述进程接收映射的规模，多笔在途事务共享它。有效容量还要扣除并发占用、对象元数据和对齐开销。

1. **映射长度**。Android 13 的 libbinder 请求 1 MiB 减去两倍页大小。按 4 KiB 页计算为 1,016 KiB，这只是理论映射长度。
2. **方向与并发**。请求占服务端窗口，回复占客户端窗口。多个中等请求同时到达也可能耗尽空间，oneway 另受异步预算约束。
3. **接口设计**。单次请求和回复都应设置更小的业务预算。无界列表采用分页，大块内容传递文件描述符或资源标识。

依据：Android 13 的 ProcessState.cpp 中 BINDER_VM_SIZE，Android Developers《TransactionTooLargeException》。

**Q8: [learning] Binder 的大小限制、建议值和慢事务告警怎样区分？**

先确认走的是内核 Binder 还是基于套接字的 Binder RPC，再区分硬限制、设计建议与日志触发条件。

1. **内核映射限制**。android14-6.1 驱动对单个接收映射设有 4 MiB 上限，实际窗口还取决于用户态请求，并非单笔事务配额。
2. **接口建议值**。Android 13 的 IBinder.getSuggestedMaxIpcSizeBytes 返回 64 KiB，给并发和其他开销留余量，超过不必然失败。
3. **套接字协议限制**。Android 13 的 RpcState.cpp 对相关事务分配设置 100,000 字节上限，不能套用到内核 Binder。
4. **日志门槛**。大事务告警关注数据量，慢事务告警关注特定执行区间。服务端 onTransact 耗时不包含到达前的排队时间，具体阈值要查对应版本的日志实现。

**Q9: [learning] Parcel 传字节数组和共享内存时，哪些数据会被复制？**

驱动的“一次拷贝”只描述内核 Binder 的普通载荷路径。端到端成本取决于传入 Parcel 的究竟是内容还是句柄。

1. **普通 byte[]**。调用方把数组写入 Parcel → 驱动将载荷复制到接收映射 → 接收方解码成数组。两端编解码仍可能发生额外复制。
2. **共享内存**。Binder 传递描述符和元数据，双方映射同一批数据页。大块内容不占用普通事务载荷，但生产、读取和同步仍有成本。
3. **特定分流**。Android 13 的 C++ Parcel::writeBlob 在超过 16 KiB 且允许传文件描述符时可走共享区域。普通字节数组并不会自动使用该接口。

**Q10: [learning] 大数据跨进程传输应该如何设计？**

让 Binder 传递控制信息和句柄，再根据访问模式选择数据通道。

1. **文件或按需读取**。传递有访问权限的资源标识或文件描述符，约定读取范围和关闭责任。
2. **大块快照**。用 SharedMemory 写入后解除可写映射，收紧为只读再交给对端。setProtect 不能恢复已移除的权限，也不会追溯撤销已有可写映射。
3. **高频固定布局数据流**。快速消息队列（Fast Message Queue，FMQ）使用共享内存。同步队列单写单读，非同步队列可多读但落后读者可能丢数据。
4. **协议边界**。共享区域应明确版本、有效长度、同步方式和生命周期，不能仅靠传递句柄保证数据已经完整可读。
