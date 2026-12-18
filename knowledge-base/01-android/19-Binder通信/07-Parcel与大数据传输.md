# Parcel 与大数据传输

**Q1: [learning] Java 对象在 Android 进程间传递时，Parcelable 与 Serializable 应怎样选择？**

Android 组件与 Binder 传参通常选 Parcelable；Serializable 适合优先考虑实现便利的小型数据。先判断对象是临时传递、持久化还是网络传输，再选择格式：

1. **Android 组件或 Binder IPC：**通常优先使用 `Parcelable`。类型按明确字段顺序写入 Parcel，避免 Java 原生序列化的通用对象图编码与反射成本。实际开销仍取决于载荷结构和读写实现。
2. **实现简单的小型数据**：`Serializable` 使用方便，但通常有更高的反射和编码开销。自定义类型还要管理 `serialVersionUID` 与兼容策略。
3. **较大载荷**：两种格式都不能绕过 Binder 事务缓冲区限制。传 URI、数据库键或文件描述符等间接引用，让接收方按需读取数据。
4. **持久化或网络传输**：用有版本管理能力、适合目标语言与存储介质的格式，例如 JSON 或 Protobuf；不要把 Parcel 或默认 Java 序列化格式直接当成稳定协议。

**Q2: [learning] Parcelable 对象如何通过 Parcel 写入并恢复？**

实现与恢复遵循一份固定字段契约：

1. **写入**：`writeToParcel()` 按约定顺序和类型写出每个字段。
2. **恢复**：`Parcelable.Creator` 的 `createFromParcel()` 按完全相同的顺序和类型读取字段并构造对象。顺序或类型不匹配会造成字段错乱或反序列化失败。Creator 还须实现 `newArray(int size)` 创建指定长度的对象数组，供反序列化数组使用；常见写法是把读 Parcel 的逻辑放进一个接收 Parcel 的构造器，由 createFromParcel 调用它。
3. **描述特殊内容：**`describeContents()` 通常返回 `0`。对象携带文件描述符时返回 `CONTENTS_FILE_DESCRIPTOR`（值为 1），并聚合嵌套对象的标志。
4. **限定用途**：`Parcel` 是 Binder 或组件传递使用的暂存序列化容器，不是供应用长期保存的稳定文件格式。不要把其内部编码跨版本或跨平台当成持久化协议。

**Q3: [learning] Parcel 底层是什么形态的容器？writeInt 这类调用到 native 层经历了什么路径？**

Parcel 本质是一段顺序字节缓冲区：Java 层的 `writeInt()`、`writeString()` 等方法把值按类型编码后依次写入缓冲区，读取侧按相同顺序解码。`Parcel.java` 的写入方法最终落到 native 方法（如 `nativeWriteInt()`），在 C++ 层把值写进底层 Parcel 对象管理的内存缓冲区。读取路径对称，由 native 层直接从缓冲区取字节再封装回 Java 数据结构。直接操作内存缓冲区、不经过中间格式，是 Parcel 编解码开销低的机制基础。

它能承载的内容包括基本类型、`Parcelable` 对象、`IBinder` 引用以及由这些组成的容器与 Bundle。缓冲区里的数据由 Binder 事务投递到接收进程的映射缓冲区后，接收方拿到的是另一段内容相同的缓冲区，再走同样的 native 读取路径还原——这也是 Parcel 只适合暂存传输、不适合当持久化格式的机制侧原因：它的编码绑定当前平台的内存布局与版本实现。

## 第二章 ContentProvider

**Q4: [learning] 跨进程 Bundle 中的自定义 Parcelable 为什么会在读取时抛 ClassNotFoundException，怎样避免相关 Parcel 错误？**

Bundle 可以先保存尚未解包的 Parcel 数据，直到接收端首次读取 Parcelable 才执行反序列化。因此发送调用成功并不证明接收端类加载器能解析该对象。若自定义类不在接收端 classpath 或加载器不正确，异常会出现在读取位置。

1. **确认读写两端类型一致**：检查发送端放入 Bundle 的 Parcelable 实际类、接收进程依赖与类加载器。接收端应在读取前设置适当的 class loader。
2. **区分异常位置**：首次 `getParcelable` 才 `unparcel()` 时出现的 `ClassNotFoundException` 或 `BadParcelableException` 属于接收端解析问题，不一定是 Binder 事务发送失败。
3. **自写 Parcelable**：对象包含文件描述符时，`describeContents()` 必须返回 `CONTENTS_FILE_DESCRIPTOR`，并聚合嵌套对象的标志。`writeToParcel` 与 `CREATOR` 的字段读写顺序必须严格一致。
4. **定位方向**：记录发送端写入的键和值类型，并在接收端记录读取时使用的 class loader，先确认双方使用相同定义再追查 Parcel 格式。

**Q5: [learning] 为什么“Binder 单次调用可以安全传接近 1MB”是错误结论？**

因为约 1MB 是一个进程的接收映射区总大小，不是单笔事务的配额：精确值为 `1 MiB − 2×页大小`（4KiB 页设备约 1016KiB，16KiB 页设备约 992KiB），进程内所有在途事务——并发请求、回复、oneway、对象元数据——共享这块空间。`TransactionTooLargeException` 也无法区分是请求没有发出还是回复过大，只能按“操作可能部分完成”处理。

1. `BINDER_VM_SIZE = (1×1024×1024) − sysconf(_SC_PAGE_SIZE)×2` 是 libbinder 请求的映射长度。内核驱动另有 mmap 上限 `min(请求长度, 4 MiB)`，它是保护性上限，不代表默认分配 4 MB。
2. 请求 buffer 分配在目标进程的 `binder_alloc` 中。B 回复 A 时占用 A 的映射空间。多个中等事务并发也可能共同耗尽缓冲区。
3. 内核把一半映射作为异步事务初始预算（`free_async_space = buffer_size/2`），大量 oneway 事务也会触发分配失败。
4. Binder 事务应保持小。大数据改用文件描述符、分页或流式传递，不要把“单次不到 1 MB”当作安全线。

**Q6: [learning] Binder 相关的约 1 MiB、4 MiB、600 KiB、300 KiB 和 1000 ms 分别是什么限制或诊断值？**

这些数字分别描述不同路径和观察指标，不能相互替代。普通内核 Binder 的接收映射、RPC Binder 的包上限和用户态日志门槛不是同一个 buffer 限制。

1. **约 1 MiB**：AOSP libbinder 为每个进程请求的接收映射长度是 `1 MiB − 2×页大小`。实际 buffer 在 4 KiB 页设备约为 1016 KiB，在 16 KiB 页设备约为 992 KiB。
2. **4 MiB**：内核驱动对单次 Binder mmap 的保护上限是 `min(请求长度, 4 MiB)`。AOSP 进程请求约 1 MiB，因此该上限不表示默认分配 4 MiB。
3. **600 KiB**：RPC Binder 单条命令或回复包的协议上限。Android 15（V）及以前为 100 KiB，Android 16（Baklava）起提高到 600 KiB。它只作用于 socket/vsock 上的 RPC Binder，普通系统服务调用走内核 Binder，不受这个数字约束。Parcel 可用空间还要扣除 RPC 协议头与对象表。
4. **300 KiB**：`kLogTransactionsOverBytes` 是大事务告警线，不是硬上限。`BpBinder` 可记录 `Large outgoing transaction`，`BBinder` 可记录 `Large data transaction` 或 `Large reply transaction`。出现告警应检查是否把大块数据、无界列表或图片直接塞进 Parcel。
5. **1000 ms**：`BBinder` 慢事务日志观察服务端 `onTransact()` 执行区间，不含到达前的排队，因此不是端到端耗时。

**Q7: [learning] 从“一次拷贝”的角度看，Parcel 里传大对象时的拷贝次数会怎么变？**

取决于应用如何表示数据。普通 `byte[]` 等对象会被序列化进 Parcel 并占用 Binder 事务缓冲区；Binder 不会自动把超大对象转换成共享内存 fd。应用需要大块数据时，应显式选择共享内存或文件描述符等方案。

普通 Parcel 数据：调用方对象序列化进 `Parcel` → 用户态缓冲区 → 一次 `copy_from_user` 到接收者映射区 → 接收方从本进程地址空间读取。驱动载荷路径通常称为一次拷贝；序列化和反序列化本身仍可能复制数据。

共享内存方案：发送方显式创建共享内存并通过 `ParcelFileDescriptor` 或对应 API 传递 fd；Binder 传递的是 fd 引用，数据页不作为 Parcel 载荷复制。两端映射同一对象可避免在 Binder 缓冲区中复制大块内容，但仍有序列化、映射和同步等成本。`SharedMemory` 等 API 使用此类路径；其他图形对象的传输要按各自接口实现确认，不能一概归为 fd。

选择原则：只有当协议和 API 明确使用共享内存或 fd 时，才可按共享数据路径分析；直接把大字节数组写进 Parcel 仍可能超过事务缓冲区限制并失败。

**Q8: [learning] 大数据跨进程传输应该如何设计？writeBlob 的 16KiB 分界、SharedMemory.setProtect() 和 FMQ 各自的边界是什么？**

原则是 Binder 只传控制信息与句柄，持续数据走共享内存、文件描述符或专用队列。C++ `Parcel::writeBlob()` 以 16KiB 为分界：不超过 16KiB 直接内联写入 Parcel。超过且允许传 fd 时改走兼容 ashmem 区域并用 fd 传递。Java `SharedMemory.setProtect()` 只能移除权限不能加回，应按“写入 → 解除映射 → 降为只读 → 交给对端”的最小权限顺序使用。FMQ 是共享内存上的有界单向队列，单个队列只有一个写入方。双向协议要建两条方向相反的队列。

1. `writeBlob` 分流只作用于二进制块路径。普通字节数组和集合仍会被内联编组，因此不是所有大 `byte[]` 都自动走共享内存。
2. 共享内存不是端到端零拷贝。生产方写入、缺页与缓存同步、消费方读取复制仍可能发生。共享页也没有消息边界与顺序，需要自行定义版本、长度、状态和校验规则。
3. FMQ synchronized 队列是单读单写且不允许覆盖。Unsynchronized 队列可有多个读者，但新写入可覆盖旧数据，落后的读者会丢数据。FMQ 适合固定布局、高频、小单元数据流，不适合可变长复杂对象或需要逐条权限检查的协议。
4. socket/vsock 上的 Binder RPC（例如 Microdroid pVM 场景）不使用内核 Binder 的接收映射，因此不受“1 MB 接收映射”结论约束。
