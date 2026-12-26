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

**Q2: [learning] 多个线程共用 Binder 设备，为什么每个线程还需要 IPCThreadState？**

ProcessState 共享设备和接收映射，IPCThreadState 通过线程局部存储隔离命令缓冲区和当前调用身份。驱动另用 binder_thread 记录各线程的等待关系。

1. 同一进程的两个线程各自调用 self，分别向自己的 mOut 写命令，从各自的 mIn 取返回命令。两个线程同时发起同步请求时可以独立等待。
2. 一个线程在等待回复时又收到嵌套事务，executeCommand 保存原调用上下文，装入新请求的身份，处理完恢复。换到普通工作线程后不能靠 self 找回原始来访者。
3. mIn 存放返回命令及描述信息。事务载荷可指向进程共用的接收映射，增加线程不会按线程增加映射容量。

依据：Android 13 的 ProcessState.cpp、IPCThreadState.cpp。

**Q3: [learning] 父进程已初始化 Binder，fork 后子进程能直接复用吗？**

Android 13 的 libbinder 拒绝子进程继续使用继承的 ProcessState。文件描述符可以继承，但接收映射与线程池状态无法照搬。

1. fork 复制用户空间状态，子进程只保留调用 fork 的线程。继承的描述符仍关联父进程打开的文件，Binder 接收区又带 VM_DONTCOPY，子进程缺少匹配的接收环境。
2. libbinder 注册的 childPostFork 标记已有实例，后续经过 verifyNotForked 的入口会触发致命错误。O_CLOEXEC 在执行新程序时生效，无法解决单独 fork 的问题。
3. 若崩溃信息包含 ProcessState can not be used after fork，回查父进程首次初始化位置。可把初始化放在派生完成后，或让子进程执行新程序再独立初始化。

依据：Android 13 的 ProcessState.cpp 中 childPostFork、verifyNotForked 和 Linux 5.15 的 binder_mmap。

**Q4: [learning] Native Binder 里的 BpInterface、BnInterface、BpBinder 和 BBinder 怎么分工？**

BpInterface 和 BnInterface 把业务接口接到通用 Binder 对象上。客户端业务代理通过 BpBinder 发事务，服务端业务桩继承 BBinder 接收事务。

以传统 C++ libbinder 的 IFoo 接口为例，假设服务端实现名为 FooService。

1. **接口**：IFoo 继承 IInterface，声明业务方法。interface_cast 进入对应接口的 asInterface，先尝试查找本地接口，远端路径才需要业务代理。
2. **发送侧**：BpFoo 继承 `BpInterface<IFoo>`，把参数写进 Parcel，调用 remote()->transact。remote() 返回持有的 IBinder，内核远端路径通常是 BpBinder。后者持有句柄并转交 IPCThreadState。
3. **接收侧**：BnFoo 继承 `BnInterface<IFoo>`，因而也具备 BBinder 的事务入口。FooService 实现业务方法，BnFoo.onTransact 负责从事务码和参数恢复调用。二者不要求是两个独立服务对象。
4. **定位问题**：方法编号或读写顺序错，优先看 BpFoo 与 BnFoo。句柄失效、原生返回状态或驱动等待问题，继续看 BpBinder、IPCThreadState 和驱动。

这里描述传统 C++ 后端。使用 NDK 后端时生成类、持有类型和 API 不同，不能用找不到某个 C++ 宏来否定底层使用了 Binder。

依据：Android 13 的 frameworks/native/libs/binder/include/binder/IInterface.h、Binder.cpp、BpBinder.cpp。

**Q5: [learning] RefBase 报 Double owned 时如何定位所有权冲突？**

Double owned 表示 RefBase 对象进入析构时仍有强引用。应先找出谁触发析构，再判断哪个持有者仍未释放。

1. **定位**：根据 tombstone 的 Abort message 核对对象地址和强引用计数，沿析构堆栈查找显式 delete 或包装层释放逻辑。
2. **核对所有权**：检查对象是否已由 sp 管理，又被裸指针或另一套智能指针销毁。Java 包装对象被回收只是可能的触发时机。
3. **修复**：明确唯一的生命周期管理机制，按持有关系释放强引用。竞态问题可在调试构建启用引用跟踪后复现。

**Q6: [learning] Parcel 有哪些数据？为什么不能把它当普通字节数组长期保存？**

内核 Binder 的原生 Parcel 同时维护数据区、读写位置和特殊对象偏移表。业务字段按约定顺序编码，Binder 引用与文件描述符还需要驱动按接收方转换。

以注册回调的请求为例。整数订阅号写在数据区，回调对象也有一段扁平表示，但它的起始位置还要记入偏移表。驱动按表找到回调，接收方才能取得对自己有效的引用。dataSize 只描述数据区大小，不能代表全部驱动开销。

Android 13 的 android_os_Parcel_marshall 检查 objectsCount，遇到此类特殊对象会拒绝导出。即使只含普通值，Parcel 也不承诺跨版本持久化兼容。重启恢复应保存有版本的业务参数与标识，重新取得服务和注册回调。

依据：Android 13 的 Parcel::writeObject、ipcObjects、ipcDataSize 及 android_os_Parcel.cpp。

**Q7: [learning] Parcel 的 dataSize、dataPosition、dataCapacity 和 dataAvail 为什么不相等？**

dataSize 是有效数据长度，dataPosition 是当前读写位置，dataCapacity 是已分配容量，dataAvail 表示当前位置之后还可读取的字节数。读过字段会移动位置，不会把已读内容从有效数据中删除。

下列 Java 方法只写两个整数，用于观察位置变化。可在 Android 测试进程中直接调用 probeParcel()。

```java
static int[] probeParcel() {
    android.os.Parcel p = android.os.Parcel.obtain();
    try {
        p.writeInt(7);
        p.writeInt(9);
        int size = p.dataSize();
        p.setDataPosition(0);
        int first = p.readInt();
        return new int[] {size, first, p.dataPosition(),
                p.dataAvail(), p.dataCapacity()};
    } finally {
        p.recycle();
    }
}
```

在 Android 13 中，前四项应为 8、7、4、4。最后一项至少为 8，具体扩容量不属于业务协议。若没有把位置调回开头就直接读，位置已在写入末尾，不能得到第一个值。

setDataPosition(0) 只移动游标。若改写第一个整数，旧的第二个整数仍在。自行复用缓冲区时要考虑有效长度，不能把移动游标当成清空内容。

依据：Android 13 的 Parcel.java、frameworks/native/libs/binder/Parcel.cpp 中 dataSize、dataAvail、setDataPosition。

**Q8: [learning] 怎样量出一个 Bundle 或 Intent 到底占多少 Binder 载荷？**

在 Android 进程中按实际使用的写入方法把对象写入临时 Parcel，再读取 dataSize。这个值适合比较字段对载荷的贡献，不能作为剩余驱动容量或必然成功的证明。

下例估算把 Bundle 作为一个字段写入时的字节数。必须在同一设备、相同写法下比较。

```java
static int bundleBytes(android.os.Bundle state) {
    android.os.Parcel p = android.os.Parcel.obtain();
    try {
        p.writeBundle(state);
        return p.dataSize();
    } finally {
        p.recycle();
    }
}

static int payloadCost() {
    android.os.Bundle state = new android.os.Bundle();
    state.putLong("id", 42L);
    int before = bundleBytes(state);
    state.putByteArray("raw", new byte[128 * 1024]);
    return bundleBytes(state) - before;
}
```

payloadCost() 的增量约为 128 KiB 加上键、类型、长度和对齐开销。若测 Intent 本体，改用实际的 Intent.writeToParcel。若测生成接口，尽量在测试构建中对照 Proxy 写完全部字段后的大小，避免漏掉其他参数。

测量时用专门构造的可重复写入对象。包含文件描述符、一次性列表或有副作用的自定义 Parcelable 时，额外序列化本身可能改变行为。驱动对象偏移表、其他在途事务、回复方向和共享区域的实际内容还需另算。

依据：Android 13 的 Parcel.writeBundle、BaseBundle.writeToParcelInner、Intent.writeToParcel、binder_alloc_new_buf。

**Q9: [learning] 通过 Binder 传文件描述符后，两端能否独立关闭和移动文件偏移？**

接收方取得自己描述符表中的条目，两端可以独立关闭，但它们引用同一个打开文件对象。对可定位的普通文件，使用当前偏移的读写会相互影响。

1. 驱动检查事务是否允许传递文件描述符以及传递权限，取得文件引用，在接收进程安装描述符并修正数据。只传一个整数不会建立这个引用。
2. 假设普通文件内容为 ABCD，初始位置为零。发送方读走 A 后，接收方再顺序读一个字节会得到 B。若按独立位置读取，可在支持的文件上用 pread 指定偏移。
3. 需要跨越 Parcel 生命周期保存资源时，先明确接口返回的是借用还是自有描述符。借用时先复制，自有的 ParcelFileDescriptor 用完关闭。复制描述符仍共享文件偏移。

依据：Android 13 的 Parcel.cpp、ParcelFileDescriptor.java 和 Linux 5.15 的 binder_translate_fd、binder_apply_fd_fixups。

**Q10: [learning] Java 对象在 Android 进程间传递时，Parcelable 与 Serializable 应怎样选择？**

Android 组件传参通常优先选 Parcelable。还要按数据量、生命周期和接收端能力判断。

1. **组件传参**：通常优先使用 `Parcelable`。类型按明确字段顺序写入 Parcel，避免 Java 原生序列化的通用对象图编码与反射成本。实际开销仍取决于载荷结构和读写实现。
2. **实现简单的小型数据**：`Serializable` 使用方便，但通常有更高的反射和编码开销。自定义类型还要管理 `serialVersionUID` 与兼容策略。
3. **较大载荷**：两种格式都不能绕过 Binder 事务缓冲区限制。传 URI、数据库键或文件描述符等间接引用，让接收方按需读取数据。
4. **持久化或网络传输**：用有版本管理能力、适合目标语言与存储介质的格式，例如 JSON 或 Protobuf。不要把 Parcel 或默认 Java 序列化格式直接当成稳定协议。

**Q11: [learning] Parcelable 写错字段顺序为什么不一定崩溃？**

Parcelable 按约定的位置和类型恢复字段，普通字段没有可用来纠正顺序的名称。两个同类型值交换时，读取可能完全成功而含义已改变。

例如发送端表示一个区间，先写起点 10，再写终点 20。接收端若先给终点赋值，再给起点赋值，会得到起点 20、终点 10。读写字节总数相同，检查是否还有未读数据也发现不了这个错误。

1. 对照 writeToParcel 与 CREATOR.createFromParcel，逐项核对顺序、类型和可空值表示。CREATOR.newArray 负责构造对应类型的数组。
2. 用不同的非默认值做往返测试，同时验证每个字段和起点不大于终点等业务约束。两个字段都填零无法暴露错位。
3. 含文件描述符时还要在 describeContents 汇总 CONTENTS_FILE_DESCRIPTOR，包括嵌套对象。测试应覆盖空对象、嵌套对象和独立进程传输。

依据：Android 13 的 Parcelable.java、Parcel.java 及 android.graphics.Rect 的读写实现。

**Q12: [learning] writeParcelable 和 writeTypedObject 能交叉读取吗？CREATOR 是怎样选出来的？**

不能随意混用。writeParcelable 会记录可用于恢复类型的类名，writeTypedObject 依赖接收端事先知道类型，先写空值标志，再由对象写字段。

假设两种方法都要传一个非空的 android.graphics.Rect，内容为左上角 (1, 2)、右下角 (3, 4)。

1. **显式类型**：调用 `p.writeTypedObject(rect, 0)`，读取时使用 `p.readTypedObject(Rect.CREATOR)`。接收者读存在标志后直接调用约定的创建器。传 null 时只需按该格式表达缺失。
2. **运行时类型**：调用 `p.writeParcelable(rect, 0)`，Android 13 可用 `p.readParcelable(Rect.class.getClassLoader(), Rect.class)`。接收者依赖类名、加载器和类型检查找到创建器。
3. **错配**：把类名长度当存在标志，后续整数可能取自字符串内容。错位有时直到下一个字段才暴露，不能只检查最终抛异常的位置。

读取失败时先对齐写法，再查类型是否在接收端可见。手写 Parcelable 的字段仍由 writeToParcel 与 CREATOR 共同约定，框架不会自动按属性名匹配。

依据：Android 13 的 Parcel.writeTypedObject、readTypedObject、writeParcelableCreator 与 readParcelableCreatorInternal。

**Q13: [learning] 跨进程读取 Parcelable 为什么找不到类？**

Bundle 可延迟解包。发送端成功投递后，接收端首次取值才可能发现加载器看不到该类，进而出现 BadParcelableException 等错误。

1. **查定义**：核对实际写入的类名、两端依赖版本和混淆结果。接收进程未包含目标类型时，仅更换加载器无效。
2. **查加载器**：若目标类由插件或专用加载器定义，读取前应给 Bundle 设置可访问该类的加载器。
3. **区分格式错误**：类能够加载后仍失败，再检查 CREATOR 和字段顺序，避免把解析异常误判为事务投递失败。

**Q14: [learning] 为什么不能把 onTransact 收到的 Parcel 直接 post 给工作线程慢慢读？**

入站 Parcel 由事务分派路径管理，onTransact 返回后包装对象和底层缓冲区都可能被释放或复用。异步任务应持有已经解码且拥有明确生命周期的数据。

1. 进入方法时先校验接口、参数和调用身份，提取业务值。对可能在本地调用中共享的可变对象，根据异步任务需要创建独立快照。
2. 若携带文件描述符，区分借用描述符和自己拥有的 ParcelFileDescriptor。对借用对象在仍有效时复制，并安排消费端关闭。不能把一个短期有效的整数当作长期资源。
3. 若原方法承诺同步返回结果，单纯 post 后返回会改变契约。需要异步完成时，用请求标识和回调交付结果，不要等后台线程再写原 reply。

验证时延迟执行后台任务，并让同一服务期间连续接收不同数据。偶尔还能读到旧内容不构成生命周期保证。测试应断言任务消费的是入口捕获的独立值。

依据：Android 13 的 Binder.execTransact、Parcel.recycle、IPCThreadState::executeCommand 与 freeBuffer。

**Q15: [learning] Binder 日志里的大小阈值都能当成单次事务上限吗？**

不能。要区分内核映射上限、用户态请求长度、接口建议、异常分类和另一种传输实现的分配限制。

| 观察值 | 对应来源 | 能判断什么 |
|---|---|---|
| 4 MiB | Linux 5.15 的 binder_alloc_mmap_handler | 该驱动接受的映射长度上限 |
| 1 MiB 减两页 | Android 13 的 ProcessState | 请求的进程接收窗口大小 |
| 64 KiB | IBinder.getSuggestedMaxIpcSizeBytes | 接口设计建议 |
| 200 KiB | signalExceptionForError | 特定传输失败后的异常选择 |
| 100000 字节 | RpcState.cpp 的 kMaxTransactionAllocation | 基于套接字的 Binder RPC 相关分配检查 |

例如 201 KiB 的普通内核 Binder 请求有可能成功，两个较小请求也可能因并发占用失败。先确认传输实现和失败方向，再查接收方最大空闲块、对象元数据和在途占用。慢事务日志衡量时间，不能用来推算载荷大小。

映射和异步预算的计算见[mmap 与一次拷贝](05-mmap与一次拷贝.md)，异常映射见[Binder 异常](11-Binder异常.md)。

**Q16: [learning] Parcel 传字节数组和共享内存时，哪些数据会被复制？**

驱动的“一次拷贝”只描述内核 Binder 的普通载荷路径。端到端成本取决于传入 Parcel 的究竟是内容还是句柄。

1. **普通 byte[]**：调用方把数组写入 Parcel → 驱动将载荷复制到接收映射 → 接收方解码成数组。两端编解码仍可能发生额外复制。
2. **共享内存**：Binder 传递描述符和元数据，双方映射同一批数据页。大块内容不占用普通事务载荷，但生产、读取和同步仍有成本。
3. **特定分流**：Android 13 的 C++ Parcel::writeBlob 在超过 16 KiB 且允许传文件描述符时可走共享区域。普通字节数组并不会自动使用该接口。

**Q17: [learning] 系统怎样通过 ParceledListSlice 传长列表，为什么一条记录特别大时仍可能失败？**

Android 13 的 BaseParceledListSlice 把先装得下的一部分写入首包，剩余内容通过一个 Binder 检索对象继续获取。它以元素为单位分段，不能自动切开一个巨大的元素。

1. 写入端记录总数和类型信息，循环前检查当前 Parcel 大小与内联数量限制。每个元素前写存在标记。达到停止条件还有剩余项时，写结束标记和检索对象。
2. 读取端先消费首包，若数量不足，用当前下标发同步请求。检索对象从该位置继续写元素，接收者重复直到拿完或出现异常。
3. 大小检查发生在写下一个元素之前。若下一项本身包含超大数组，写后仍可能超出可用窗口。追加读取还会增加同步往返，列表返回并非恒定开销。

这是框架实现，普通应用不应依赖隐藏类。自有接口可公开分页游标并限制单项大小，把图片等主体单独交付。测量时同时记录返回总量、最大单项和额外请求次数。

依据：Android 13 的 frameworks/base/core/java/android/content/pm/BaseParceledListSlice.java 中 writeToParcel 与读取构造函数。

**Q18: [learning] 大数据跨进程传输应该如何设计？**

让 Binder 传递控制信息和句柄，再根据访问模式选择数据通道。

1. **文件或按需读取**：传递有访问权限的资源标识或文件描述符，约定读取范围和关闭责任。
2. **大块快照**：用 SharedMemory 写入后解除可写映射，收紧为只读再交给对端。setProtect 不能恢复已移除的权限，也不会追溯撤销已有可写映射。
3. **高频固定布局数据流**：快速消息队列（Fast Message Queue，FMQ）使用共享内存。同步队列单写单读，非同步队列可多读但落后读者可能丢数据。
4. **协议边界**：共享区域应明确版本、有效长度、同步方式和生命周期，不能仅靠传递句柄保证数据已经完整可读。

**Q19: [learning] 把一万条记录拆成每页一百条，为什么仍会漏数据、重复或超出 Binder 限制？**

页数限制控制的是条目数量。记录大小可变时还要控制编码字节数，数据集变化时还要固定查询视图或定义一致的游标规则。

假设按时间倒序，首页取 A、B。此时在最前面插入 X，第二页按偏移 2 开始就会再次读到 B。反过来，若删除 A，按偏移 2 开始会跳过原本的 C。

1. **需要一致快照**：首包带快照版本，后续携带版本与游标。版本过期时明确要求重新开始，不能悄悄拼接另一批数据。服务端需要为快照设置生命周期。
2. **允许实时变化**：使用稳定排序键和唯一标识共同定位下一页，约定更新、删除和重名排序的处理。客户端按标识去重，并明确这并不保证读到同一时刻的数据。
3. **限制载荷**：同时设置数量和字节预算。单项已经大于预算时，返回摘要和资源引用，或明确报单项过大，避免持续返回空页和同一个游标。
4. **验证**：在两次请求之间插入、删除、更新排序字段，加入一条极大记录并在中途重启服务。检查唯一性、终止条件、快照失效和恢复行为。

依据：Android Developers《TransactionTooLargeException》与 Android 13 的 BaseParceledListSlice。游标和快照是应用层设计选择。
