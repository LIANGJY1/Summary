# 第 34 章　Parcel

[上一章](07-JavaBinder.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](09-AIDL.md)

数据布局以 Android 13 的 Parcel.java 和 frameworks/native/libs/binder/Parcel.cpp 为准。区分数据副本、对象引用与文件描述符。

## 第1节　数据布局与容量

**Q1: [learning] Parcel 为什么不适合持久化？**

Parcel 保存按顺序编码的字节、读写位置和特殊对象偏移表。Binder 引用和文件描述符只有在相应进程环境中才有效，保存字节无法在重启后恢复这些资源。

以注册回调的请求为例。整数订阅号写在数据区，回调对象也有一段扁平表示，但它的起始位置还要记入偏移表。驱动按表找到回调，接收方才能取得对自己有效的引用。dataSize 只描述数据区大小，不能代表全部驱动开销。

Android 13 的 android_os_Parcel_marshall 检查 objectsCount，遇到此类特殊对象会拒绝导出。即使只含普通值，Parcel 也不承诺跨版本持久化兼容。重启恢复应保存有版本的业务参数与标识，重新取得服务和注册回调。

依据：Android 13 的 Parcel::writeObject、ipcObjects、ipcDataSize 及 android_os_Parcel.cpp。

**Q2: [learning] Parcel 的长度、位置和容量有何区别？**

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

**Q3: [learning] 如何测量 Intent 和 Bundle 大小？**

把目标对象按实际传输方式写入临时 Parcel，读取 dataSize 可以估算数据区大小。它适合比较删掉某个字段前后的变化，不能单独预测整笔事务能否成功。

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

**Q4: [learning] 写入整数后容量为何大于数据长度？**

dataSize 表示已有的有效字节数，dataCapacity 表示当前存储空间能容纳多少字节。向空 Parcel 写入 123 只增加 4 字节有效数据，分配器可以一次预留更多空间。

![用一个整数区分有效数据与预留空间，图中容量用于演示](assets/ahao/31-01.png)

*阿豪《学穿 Binder》031 图 1。用一个整数区分有效数据与预留空间，图中容量用于演示。*

Android 13 的 Parcel::growData 在普通首次扩容时至少申请 128 字节。把 dataPosition 移回 0 再写另一个 int 会覆盖原值，不能把每次写入都算成追加。排查传输量看有效数据和对象偏移等开销，排查堆占用才要看容量。

**Q5: [learning] Parcel 写两个字符为何占 12 字节？**

以 writeString16 写入 A中 为例，长度字段占 4 字节，两个 UTF-16 码元和结尾零共占 6 字节，补齐到 4 字节边界后合计 12 字节。

空串仍有长度和结尾零，null 则用负长度表示。包含辅助平面字符时，一个可见字符可能对应两个码元。验证时在写入前后各读一次 dataPosition，比较差值，避免把其他字段算进去。

依据 `frameworks/native/libs/binder/Parcel.cpp` 的 writeString16 和 writeInplace。

**Q6: [learning] 整数和字符串如何写入 Parcel？**

整数长度固定，能按固定宽度写入。字符串需要表达空值、长度、内容与对齐，申请的空间取决于实际输入。

在 Parcel.cpp 中先看 writeAligned 对容量的判断，再对照 writeString16 和 writeInplace。两者都会移动游标，但不能用字符个数预测全部字节数。

**Q7: [learning] readInt32 返回 0 就是成功吗？**

平台 C++ 可以调用带输出指针的重载并检查 status_t。只取便利重载的整数结果，容易把某些读取错误误认为业务零值。

准备一份写入 0 后回到起点的 Parcel，再准备一份空 Parcel。两次都记录返回状态和游标变化，前者应成功消费 4 字节，后者没有足够数据。

## 第2节　对象、描述符与回收

**Q8: [learning] 读取对象为何要核对偏移表？**

普通字节恰好符合对象结构的布局，并不代表驱动处理过该引用。读取逻辑需要验证当前位置是否允许按对象解释。

在 Android 13 的 Parcel::readObject 中对照偏移查找和空对象处理。只有经过相应协议的引用才能交给后续对象恢复逻辑，简单复制整数无法构造有效代理。

**Q9: [learning] Java 和 C++ 是否共用 Parcel 游标？**

同一 Java Parcel 包装的原生 Parcel 维护实际字节位置。Java 的基本读写和位置查询都通过原生入口操作该对象。

写入两个整数后回到偏移 4，下一次读取应得到第二个整数。若同时把该包装交给两个解析者，先读取的一方会改变后一方看到的位置。

**Q10: [learning] recycle 会销毁底层内存吗？**

不一定。recycle 表示调用方结束使用，框架可以清理数据并把包装放回对象池。拥有原生对象和借用原生对象的包装走不同路径。

沿 Parcel.obtain、recycle 和 destroy 对照 mOwnsNativeParcelObject。即使调试器还能看到 Java 实例，也不能再使用旧引用，下一次借用者可能已写入其他数据。

**Q11: [learning] 传 IBinder 和传数据对象有何区别？**

写入 IBinder 保留调用目标的身份，写入普通 Parcelable 通常重建数据副本。一个 Parcelable 内也可以包含 Binder 引用。

例如把学生姓名和监听器一起传给远端，修改接收侧姓名不会自动改变发送端字段，调用监听器却能再次进入发送进程。两种语义可以同时存在。

## 第3节　序列化与读取错误

**Q12: [learning] Parcelable 和 Serializable 怎么选？**

Android 组件之间频繁传输自定义对象，通常优先选择 Parcelable。已有的 Serializable 小对象可用于低频场景，但要确认接收端能加载对应类，并评估序列化成本。

1. **组件传参**：通常优先使用 `Parcelable`。类型按明确字段顺序写入 Parcel，避免 Java 原生序列化的通用对象图编码与反射成本。实际开销仍取决于载荷结构和读写实现。
2. **实现简单的小型数据**：`Serializable` 使用方便，但通常有更高的反射和编码开销。自定义类型还要管理 `serialVersionUID` 与兼容策略。
3. **较大载荷**：两种格式都不能绕过 Binder 事务缓冲区限制。传 URI、数据库键或文件描述符等间接引用，让接收方按需读取数据。
4. **持久化或网络传输**：用有版本管理能力、适合目标语言与存储介质的格式，例如 JSON 或 Protobuf。不要把 Parcel 或默认 Java 序列化格式直接当成稳定协议。

在车机列表页用同样条目数测序列化时间与 Parcel 大小。改用 Parcelable 仍可能超过事务预算，大列表还要分页或改传数据引用。

**Q13: [learning] 字段读写顺序不一致会怎样？**

Parcelable 按约定的位置和类型恢复字段，普通字段没有可用来纠正顺序的名称。两个同类型值交换时，读取可能完全成功而含义已改变。

例如发送端表示一个区间，先写起点 10，再写终点 20。接收端若先给终点赋值，再给起点赋值，会得到起点 20、终点 10。读写字节总数相同，检查是否还有未读数据也发现不了这个错误。

1. 对照 writeToParcel 与 CREATOR.createFromParcel，逐项核对顺序、类型和可空值表示。CREATOR.newArray 负责构造对应类型的数组。
2. 用不同的非默认值做往返测试，同时验证每个字段和起点不大于终点等业务约束。两个字段都填零无法暴露错位。
3. 含文件描述符时还要在 describeContents 汇总 CONTENTS_FILE_DESCRIPTOR，包括嵌套对象。测试应覆盖空对象、嵌套对象和独立进程传输。

依据：Android 13 的 Parcelable.java、Parcel.java 及 android.graphics.Rect 的读写实现。

**Q14: [learning] 写 Parcelable 时何时用类型化接口？**

writeParcelable 记录类名，接收端据此查找 CREATOR。writeTypedObject 由接收端预先指定 CREATOR，非空对象的编码不同，两组接口不能随意交叉使用。

假设两种方法都要传一个非空的 android.graphics.Rect，内容为左上角 (1, 2)、右下角 (3, 4)。

1. **显式类型**：调用 `p.writeTypedObject(rect, 0)`，读取时使用 `p.readTypedObject(Rect.CREATOR)`。接收者读存在标志后直接调用约定的创建器。传 null 时只需按该格式表达缺失。
2. **运行时类型**：调用 `p.writeParcelable(rect, 0)`，Android 13 可用 `p.readParcelable(Rect.class.getClassLoader(), Rect.class)`。接收者依赖类名、加载器和类型检查找到创建器。
3. **错配**：把类名长度当存在标志，后续整数可能取自字符串内容。错位有时直到下一个字段才暴露，不能只检查最终抛异常的位置。

读取失败时先对齐写法，再查类型是否在接收端可见。手写 Parcelable 的字段仍由 writeToParcel 与 CREATOR 共同约定，框架不会自动按属性名匹配。

依据：Android 13 的 Parcel.writeTypedObject、readTypedObject、writeParcelableCreator 与 readParcelableCreatorInternal。

**Q15: [learning] 如何排查 BadParcelableException？**

BadParcelableException 表示对象恢复失败，常见原因包括类加载器找不到类型、两端类定义不兼容或编码损坏。Bundle 可以延迟解包，所以异常位置可能在首次取值时。

1. **查定义**：核对实际写入的类名、两端依赖版本和混淆结果。接收进程未包含目标类型时，仅更换加载器无效。
2. **查加载器**：若目标类由插件或专用加载器定义，读取前应给 Bundle 设置可访问该类的加载器。
3. **区分格式错误**：类能够加载后仍失败，再检查 CREATOR 和字段顺序，避免把解析异常误判为事务投递失败。

**Q16: [learning] 入站 Parcel 为何不能异步读取？**

入站 Parcel 由事务分派路径管理，onTransact 返回后包装对象和底层缓冲区都可能被释放或复用。异步任务应持有已经解码且拥有明确生命周期的数据。

1. 进入方法时先校验接口、参数和调用身份，提取业务值。对可能在本地调用中共享的可变对象，根据异步任务需要创建独立快照。
2. 若携带文件描述符，区分借用描述符和自己拥有的 ParcelFileDescriptor。对借用对象在仍有效时复制，并安排消费端关闭。不能把一个短期有效的整数当作长期资源。
3. 若原方法承诺同步返回结果，单纯 post 后返回会改变契约。需要异步完成时，用请求标识和回调交付结果，不要等后台线程再写原 reply。

验证时延迟执行后台任务，并让同一服务期间连续接收不同数据。偶尔还能读到旧内容不构成生命周期保证。测试应断言任务消费的是入口捕获的独立值。

依据：Android 13 的 Binder.execTransact、Parcel.recycle、IPCThreadState::executeCommand 与 freeBuffer。

从 execTransact 取得的包装可能借用原生 Parcel。mOwnsNativeParcelObject 区分包装是否拥有原生对象，保留 Java 引用不能延长借用期限。

**Q17: [learning] Parcelable 怎样传递可空对象？**

类型化写入通常先记录对象是否存在，再由对象写入字段。读取方必须使用匹配的读取协议和 Creator。

空对象、存在但字段为空的对象是两种输入。用这两种值分别往返测试，并在对象后追加一个整数，检查读完后游标是否仍对齐到该整数。

## 第4节　结构化数据与编码边界

**Q18: [learning] 结构化 Parcelable 如何跳过新字段？**

生成代码在对象边界记录长度。旧读者完成已知字段后，可以根据声明的边界跳过尾部未知内容，继续读取下一项。

新读者面对旧数据时要保留缺失字段的默认值。只有双方遵守这种编码约定才能这样演进，手写无长度边界的 Parcelable 不能自动获得该能力。

**Q19: [learning] Parcel 中的 fd 需要谁关闭？**

先区分借用、复制与所有权转移。调用方要按照具体 API 的约定关闭自己拥有的描述符，不能关闭仅在 Parcel 生命周期内借用的句柄。

例如原生读取后还要交给异步任务，可以先取得独立描述符并让任务负责关闭。对照 Parcel::readFileDescriptor 和 ParcelFileDescriptor 的关闭约定，覆盖取消和提交失败路径。

**Q20: [learning] Parcel.marshall 能保存远端回调吗？**

不能把含 Binder 引用或文件描述符的 Parcel 当成自足的字节流持久化。对象身份和描述符依赖当前进程及驱动状态。

需要恢复订阅时，保存服务名称、订阅条件和必要版本号。进程重新启动后重新获取接口并注册新回调，再用快照补齐停机期间的状态。

## 第5节　大数据传输设计

**Q21: [learning] Binder 日志的大小阈值各指什么？**

各个阈值分别约束映射长度、接口设计或错误分类。先确认数值来自哪段代码，再判断它能否解释当前失败。

| 观察值 | 对应来源 | 能判断什么 |
|---|---|---|
| 4 MiB | Linux 5.15 的 binder_alloc_mmap_handler | 该驱动接受的映射长度上限 |
| 1 MiB 减两页 | Android 13 的 ProcessState | 请求的进程接收窗口大小 |
| 64 KiB | IBinder.getSuggestedMaxIpcSizeBytes | 接口设计建议 |
| 200 KiB | signalExceptionForError | 特定传输失败后的异常选择 |
| 100000 字节 | RpcState.cpp 的 kMaxTransactionAllocation | 基于套接字的 Binder RPC 相关分配检查 |

例如 201 KiB 的普通内核 Binder 请求有可能成功，两个较小请求也可能因并发占用失败。先确认传输实现和失败方向，再查接收方最大空闲块、对象元数据和在途占用。慢事务日志衡量时间，不能用来推算载荷大小。

映射和异步预算的计算见[mmap 与一次拷贝](04-Binder内存.md)，异常映射见[Binder 异常](14-稳定性治理.md)。

**Q22: [learning] 字节数组和共享内存有何区别？**

普通 byte[] 的内容会写入 Parcel 并随事务传输。共享内存方案通过 Binder 传递文件描述符和元数据，接收方映射同一批数据页，主体无需作为普通 Parcel 字节再次传输。

1. **普通 byte[]**：调用方把数组写入 Parcel → 驱动将载荷复制到接收映射 → 接收方解码成数组。两端编解码仍可能发生额外复制。
2. **共享内存**：Binder 传递描述符和元数据，双方映射同一批数据页。大块内容不占用普通事务载荷，但生产、读取和同步仍有成本。
3. **特定分流**：Android 13 的 C++ Parcel::writeBlob 在超过 16 KiB 且允许传文件描述符时可走共享区域。普通字节数组并不会自动使用该接口。

**Q23: [learning] ParceledListSlice 如何分批传输？**

Android 13 的 BaseParceledListSlice 把先装得下的一部分写入首包，剩余内容通过一个 Binder 检索对象继续获取。它以元素为单位分段，不能自动切开一个巨大的元素。

1. 写入端记录总数和类型信息，循环前检查当前 Parcel 大小与内联数量限制。每个元素前写存在标记。达到停止条件还有剩余项时，写结束标记和检索对象。
2. 读取端先消费首包，若数量不足，用当前下标发同步请求。检索对象从该位置继续写元素，接收者重复直到拿完或出现异常。
3. 大小检查发生在写下一个元素之前。若下一项本身包含超大数组，写后仍可能超出可用窗口。追加读取还会增加同步往返，列表返回并非恒定开销。

这是框架实现，普通应用不应依赖隐藏类。自有接口可公开分页游标并限制单项大小，把图片等主体单独交付。测量时同时记录返回总量、最大单项和额外请求次数。

依据：Android 13 的 frameworks/base/core/java/android/content/pm/BaseParceledListSlice.java 中 writeToParcel 与读取构造函数。

**Q24: [learning] 文件、快照和数据流如何跨进程传输？**

Binder 适合传控制参数和引用。大文件可交付文件描述符，图片等大块快照可使用共享内存，连续数据流可复用共享缓冲区。

1. **文件或按需读取**：传递有访问权限的资源标识或文件描述符，约定读取范围和关闭责任。
2. **大块快照**：用 SharedMemory 写入后解除可写映射，收紧为只读再交给对端。setProtect 不能恢复已移除的权限，也不会追溯撤销已有可写映射。
3. **高频固定布局数据流**：快速消息队列（Fast Message Queue，FMQ）使用共享内存。同步队列单写单读，非同步队列可多读但落后读者可能丢数据。
4. **协议边界**：共享区域应明确版本、有效长度、同步方式和生命周期，不能仅靠传递句柄保证数据已经完整可读。

**Q25: [learning] 分页查询如何避免重漏和超限？**

每页同时限制记录数和编码字节数，查询过程使用稳定排序和游标。要求完整一致的数据集时，还要让后续页面读同一份快照。

假设按时间倒序，首页取 A、B。此时在最前面插入 X，第二页按偏移 2 开始就会再次读到 B。反过来，若删除 A，按偏移 2 开始会跳过原本的 C。

1. **需要一致快照**：首包带快照版本，后续携带版本与游标。版本过期时明确要求重新开始，不能悄悄拼接另一批数据。服务端需要为快照设置生命周期。
2. **允许实时变化**：使用稳定排序键和唯一标识共同定位下一页，约定更新、删除和重名排序的处理。客户端按标识去重，并明确这并不保证读到同一时刻的数据。
3. **限制载荷**：同时设置数量和字节预算。单项已经大于预算时，返回摘要和资源引用，或明确报单项过大，避免持续返回空页和同一个游标。
4. **验证**：在两次请求之间插入、删除、更新排序字段，加入一条极大记录并在中途重启服务。检查唯一性、终止条件、快照失效和恢复行为。

依据：Android Developers《TransactionTooLargeException》与 Android 13 的 BaseParceledListSlice。游标和快照是应用层设计选择。

**Q26: [learning] 大图为何用广播发送失败，用 AIDL 却能成功？**

广播 Intent 离开进程时会限制文件描述符。允许携带文件描述符的 AIDL 事务可以把较大的像素数据放在共享内存中，只传描述信息和文件描述符。差别取决于 Bitmap 的序列化路径。

以 Android 13 的普通软件位图为例，比较的是像素数据量，不能拿压缩图片文件大小代替。

| 传输条件 | Bitmap 写入方式 | 2 MiB 像素的结果 |
|---|---|---|
| 不允许文件描述符 | 走内联写入，超过 1 MiB 会拒绝 | 可能在序列化时就失败 |
| 允许文件描述符 | 超过 12 KiB 可走共享内存，合适的不可变位图还可复用已有描述符 | 有机会成功，仍受资源和接收方限制 |
| 改传普通 byte 数组 | 数组内容通常直接进入事务 | 不能套用 Bitmap 的阈值 |

这两个阈值属于该版本的 Bitmap 实现。排查时先看异常栈落在写入还是 transact，再检查实际载荷。跨应用分发大图通常使用带读取授权的内容 URI。

依据 `frameworks/base/core/java/android/content/Intent.java` 的 prepareToLeaveProcess 和 `frameworks/base/libs/hwui/jni/Bitmap.cpp` 的 writeBlob。
