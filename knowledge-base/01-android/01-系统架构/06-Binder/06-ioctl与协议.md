# Binder ioctl 与通信协议

**Q1: [learning] 系统调用号、Binder 命令和 AIDL 事务码分别由谁解释？**

内核入口选择系统调用，设备驱动解释控制命令，目标 Stub 解释事务码。以 ARM64 为例，x8 选择 ioctl，x0 指定设备描述符，x1 选择 BINDER_WRITE_READ，x2 指向收发结构。

| 观察位置 | 例子 | 解释者 |
|---|---|---|
| ioctl 请求号 | BINDER_WRITE_READ | binder_ioctl |
| 写命令流 | BC_TRANSACTION、BC_FREE_BUFFER | binder_thread_write |
| 读命令流 | BR_TRANSACTION、BR_REPLY | IPCThreadState |
| 事务描述的 code | TRANSACTION_add | ICounter.Stub.onTransact |

BC（Binder Command）是用户态发给驱动的命令，BR（Binder Return）是驱动返回的命令。一段命令流可以包含多项工作，例如引用管理和提交事务。

从追踪事件拿到 code 为 1 时，先确定目标接口、版本以及事件是请求还是回复。不同服务都可以把首个方法编号设为 1，驱动的节点调试编号也不等于调用进程中的句柄。

依据：Linux 5.15 的 include/uapi/linux/android/binder.h、binder_trace.h 和 Android 13 的 IPCThreadState::talkWithDriver。

**Q2: [learning] BINDER_VERSION 用 _IOWR 编码，为什么驱动只用 put_user 写回版本？**

_IOWR 允许双向传参，实际方向由命令实现决定。版本号由内核提供，只需向调用者的 protocol_version 字段写一个整数。

1. 在 `_IOWR('b', 9, struct binder_version)` 中，方向、类型、序号和结构大小共同决定命令号。大小只描述直接参数。
2. binder_ioctl 校验大小后用 put_user 写单个值。地址不可写可返回 EFAULT，写回成功后由 libbinder 比较版本。访问失败和版本不匹配应分开定位。
3. BINDER_SET_MAX_THREADS 和 BINDER_ENABLE_ONEWAY_SPAM_DETECTION 用 _IOW 编码，由用户态向驱动提供配置值。编码中的读写以用户态为参照。

依据：Linux 5.15 的 fs/ioctl.c、drivers/android/binder.c 和 include/uapi/linux/android/binder.h。

**Q3: [learning] 为什么一次 transact 不等于一次 BINDER_WRITE_READ？**

一次 ioctl 可以批量提交和接收多条命令，也可以只读或只写。同步调用必须等到对应回复或失败，因此可能跨越多次 ioctl。

1. **写出**：writeTransactionData 把 BC_TRANSACTION 和事务描述写入线程的 mOut。描述中保存出站数据与对象偏移表的地址和长度，普通载荷无须再整体塞进命令流。
2. **交换**：talkWithDriver 用 binder_write_read 包装写缓冲区与读缓冲区。write_size 表示可提交字节数，read_size 表示接收容量。两个 consumed 字段表示实际处理的字节数，不是事务条数。
3. **读取**：mIn 尚有未消费命令时，普通接收路径先处理已有内容。需要读取时，驱动可以先交付引用通知或嵌套请求。waitForResponse 分派后继续等待原回复。
4. **只写**：刷新待发命令时可以把 read_size 设为零，例如送出归还缓冲区的命令而不等待新的业务请求。

观察一次同步事务应关联调用线程、请求目标、接收和回复事件。用 ioctl 次数推算业务调用次数会同时遇到批处理与拆分两种误差。

依据：Android 13 的 IPCThreadState::writeTransactionData、talkWithDriver、waitForResponse，Linux 5.15 的 binder_ioctl_write_read。

**Q4: [learning] binder_transaction_data 里的 handle、ptr、cookie、code 和 offsets 各由谁使用？**

客户端用 handle 指定目标，驱动在接收端填入本地标识 ptr 和 cookie。code 指定方法，offsets 标出载荷内需要驱动转换的对象。

以向服务注册一个监听器为例，一笔请求里有两个作用完全不同的 Binder。

1. **发往谁**：target.handle 是客户端已持有的服务引用。驱动在客户端 binder_proc 中查找它，确定服务节点和进程。
2. **传递谁**：监听器作为参数放在数据区。data_size 是数据区字节数，offsets_size 是偏移表字节数。每个偏移以数据区开头为基准，指向一个特殊对象。
3. **谁来执行**：接收端 BR_TRANSACTION 的 target.ptr 和 cookie 对应目标本地实体。Android 13 的 IPCThreadState::executeCommand 用它们取得可调用对象，随后传入 code、数据和 flags。
4. **回调谁**：监听器已转换成服务端可用的引用。服务以后回调时，这个引用才成为新事务的目标。原注册请求的目标并没有因此改变。

不能把发送端结构中的地址直接用于接收者。驱动改写事务描述中的载荷地址，也转换其中标出的特殊对象。

依据：Linux 5.15 的 binder_transaction_data、binder_transaction、binder_thread_read，Android 13 的 IPCThreadState::executeCommand。

**Q5: [learning] 为什么驱动能翻译 Binder 引用，却不需要理解 Parcelable 的字段定义？**

发送端把需要特殊处理的对象位置单独列在偏移表中。驱动按位置和对象类型转换引用或文件描述符，普通字段按字节交付，业务类型由两端代码解释。

假设请求依次写入一个整数、一条回调 Binder 和一个字符串。

1. writeStrongBinder 在数据区写入扁平对象，并记录它相对于数据区起点的偏移。整数即使恰好等于某个有效句柄，也不会被当成引用。
2. 驱动检查偏移表长度、对象边界、对齐和排列顺序。binder_get_object 识别对象类型，off_min 防止后一个对象与前一个重叠。无效描述可能在抵达 Stub 前失败。
3. 对本地回调，binder_translate_binder 为接收方生成可用引用。服务端仍须按约定依次读出整数、回调和字符串。若交换两个同类型普通字段，驱动并不能发现业务语义错位。

因此排查“方法没有进入”和“进入了但字段错误”时，应分别检查投递与对象转换、两端字段契约。

依据：Android 13 的 Parcel::flattenBinder、writeObject，Linux 5.15 的 binder_transaction 和 binder_get_object。

**Q6: [learning] 同步事务从 BC_TRANSACTION 走到 BR_REPLY，回复怎么找到原线程？**

客户端提交 BC_TRANSACTION，服务端收到 BR_TRANSACTION 并用 BC_REPLY 应答，原调用线程收到 BR_REPLY。驱动按同步事务栈匹配等待者。

1. 驱动记录发起线程及其上一层事务。服务线程读出请求时，驱动把请求关联到该线程的事务栈顶。
2. 服务线程提交回复时，驱动从栈顶找到原请求，检查发起线程是否仍等待这笔事务，再向它投递回复。改由无关工作线程直接发送 BC_REPLY 会缺少匹配的栈帧。
3. 客户端等待期间可以处理嵌套请求。BR_TRANSACTION_COMPLETE 只确认提交阶段完成，正常同步结果要从 BR_REPLY 的 Parcel 读取，目标死亡则可能提前以错误结束。

依据：Android 13 的 IPCThreadState.cpp 中 waitForResponse、executeCommand 和 Linux 5.15 的 binder_transaction。

**Q7: [learning] BR_TRANSACTION_COMPLETE 为什么有时和 BR_REPLY 一起到达？**

Linux 5.15 的同步请求会把提交完成通知放入发送线程的延迟工作队列，避免仅为这条通知立即返回用户态。等到有回复或其他可处理的工作时，客户端可能在同一批读结果中看到多条命令。

1. **同步请求**：binder_transaction 使用 binder_enqueue_deferred_thread_work_ilocked，并把请求压入线程事务栈。客户端需要业务回复，单独收到提交完成仍要继续等待。
2. **单向请求**：提交完成工作通过普通线程队列投递。客户端不等业务结果，因此收到完成通知后即可结束这次提交等待。
3. **服务端应答**：服务端提交 BC_REPLY 后也有自己的完成通知。原调用线程接收的是 BR_REPLY，不能把两端日志中的 COMPLETE 当成同一笔业务确认。

所以即使两条命令出现在同一次读取里，完成通知的语义也没有升级成“服务执行成功”。分析日志时必须保留线程和调用方向。

依据：Linux 5.15 的 binder_transaction 三个入队分支，Android 13 的 IPCThreadState::sendReply 和 waitForResponse。

**Q8: [learning] 同步调用在 waitForResponse 里读到不同的 BR 命令，会继续等还是结束？**

要看当前等的是业务回复还是一次提交完成。同步调用通常在读到 BR_REPLY 或错误时退出，等待期间还能处理新的入站事务。

| 返回命令 | Android 13 的 IPCThreadState 处理 | 能否证明业务成功 |
|---|---|---|
| BR_TRANSACTION_COMPLETE | 等同步回复时继续，单向提交可结束 | 否 |
| BR_TRANSACTION | 进入 executeCommand，处理后继续等 | 否 |
| BR_REPLY | 接收回复 Parcel 或读取状态码 | 还要检查异常和业务结果 |
| BR_DEAD_REPLY | 返回 DEAD_OBJECT | 否 |
| BR_FAILED_REPLY | 返回 FAILED_TRANSACTION | 否 |
| BR_FROZEN_REPLY | 该版本返回 FAILED_TRANSACTION | 否 |
| BR_ONEWAY_SPAM_SUSPECT | 记录告警后进入提交完成分支 | 否 |

例如同样看到 FAILED_TRANSACTION，底层可能走失败回复，也可能走冻结拒绝。反过来，BR_REPLY 中可以携带由服务写入的 SecurityException，传输已经结束但权限检查没有通过。

依据：Android 13 的 frameworks/native/libs/binder/IPCThreadState.cpp 中 transact、waitForResponse 与 executeCommand。

**Q9: [learning] 跨进程强弱引用如何传到对象所有者，为什么两端计数不相等？**

驱动汇总各进程对节点的引用需求，在节点需要取得或释放相应引用时通知所有者。一个进程内复制多个指向同一代理的智能指针，无须逐次通知远端。

1. 代理侧通过 BC_INCREFS 和 BC_ACQUIRE 管理弱引用和强引用。前者维持引用关系，后者使本地实体在远程强持有期间保持可用。
2. 所有者侧收到 BR_INCREFS、BR_ACQUIRE 后操作本地引用，并用 BC_INCREFS_DONE、BC_ACQUIRE_DONE 确认接管。驱动在交接期间保留相应状态。
3. 代理侧通过 BC_RELEASE、BC_DECREFS 交还引用。其他客户端仍持有时，节点可能继续存活。即便所有者收到 BR_RELEASE，本地业务强引用也可能阻止析构。

依据：Android 13 的 IPCThreadState.cpp、BpBinder.cpp 和 Linux 5.15 的 binder.c。

**Q10: [learning] Binder 的 scatter-gather 能让 Java 的 byte 数组自动变成零拷贝吗？**

不能，普通 Java 字节数组不会因长度增加自动改用分散聚集传输。该协议要求发送者显式描述多段缓冲区，由驱动在目标区安排数据并修正引用。

以原生结构包含指向另一段数据的指针为例，发送进程的裸指针对接收方没有意义。

1. 发送端通过 BC_TRANSACTION_SG 提供附加缓冲区大小，并用 BINDER_TYPE_PTR 描述数据段及必要的父对象位置。普通事务中的任意整数不会被当成指针自动跟踪。
2. 驱动检查对象边界和修正顺序，把各段复制到目标缓冲区，在父对象指定位置填入目标地址。文件描述符数组还有 BINDER_TYPE_FDA 对应的处理。
3. 这样可以省去某些手工打平和恢复结构的中间复制。跨进程载荷仍有复制，目标窗口仍有占用。需要重复访问大块数据时应另评估共享内存。

依据：Linux 5.15 的 binder_transaction_data_sg、binder_validate_fixup、binder_transaction 与 Android 13 的 Parcel.writeByteArray。
