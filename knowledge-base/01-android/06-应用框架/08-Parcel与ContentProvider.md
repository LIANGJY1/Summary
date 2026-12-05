# Parcel 与 ContentProvider

> 合并跨进程序列化 Parcel 与 ContentProvider。

## 第一章 Parcel 序列化

**Q1: [learning] Java 对象在 Android 进程间传递时，Parcelable 与 Serializable 应怎样选择？**

选择取决于调用场景、实现成本和载荷大小：

1. **Android 组件或 Binder IPC：**通常优先使用 `Parcelable`。类型按明确字段顺序写入 Parcel，避免 Java 原生序列化的通用对象图编码与反射成本。实际开销仍取决于载荷结构和读写实现。
2. **实现简单的小型数据**：`Serializable` 使用方便，但通常有更高的反射和编码开销。自定义类型还要管理 `serialVersionUID` 与兼容策略。
3. **较大载荷**：两种格式都不能绕过 Binder 事务缓冲区限制。传 URI、数据库键或文件描述符等间接引用，让接收方按需读取数据。
4. **长期持久化**：不要把 Parcel 或默认 Java 序列化格式直接当成稳定存储协议。持久化数据应定义格式版本与迁移策略。

**Q2: [learning] Parcelable 对象如何通过 Parcel 写入并恢复？**

实现与恢复遵循一份固定字段契约：

1. **写入**：`writeToParcel()` 按约定顺序和类型写出每个字段。
2. **恢复**：`Parcelable.Creator` 的 `createFromParcel()` 按完全相同的顺序和类型读取字段并构造对象。顺序或类型不匹配会造成字段错乱或反序列化失败。Creator 还须实现 `newArray(int size)` 创建指定长度的对象数组，供反序列化数组使用；常见写法是把读 Parcel 的逻辑放进一个接收 Parcel 的构造器，由 createFromParcel 调用它。
3. **描述特殊内容：**`describeContents()` 通常返回 `0`。对象携带文件描述符时返回 `CONTENTS_FILE_DESCRIPTOR`（值为 1），并聚合嵌套对象的标志。
4. **限定用途**：`Parcel` 是 Binder 或组件传递使用的暂存序列化容器，不是供应用长期保存的稳定文件格式。不要把其内部编码跨版本或跨平台当成持久化协议。

**Q3: [learning] 什么场景需要把对象序列化？Android 有哪几类序列化方案？**

序列化把内存中的对象转换成可存储或可传输的形式，反序列化再把它还原成对象。凡是“对象要离开当前进程内存”的场合都需要它。典型场景有三类：

1. **进程内组件传递与跨进程通信**：通过 Intent 携带 extras、经 Binder 传递参数与返回值，接收方拿到的是重组后的新对象。
2. **持久化**：把对象状态写入磁盘或数据库，进程结束、设备重启后仍可恢复。
3. **网络传输与远程调用**：把对象编码后发给其他客户端或服务端。

方案按机制分三类：

1. **Java 标准序列化：**`Serializable` 通用但开销较高。
2. **Android 定制方案：**`Parcelable` 按字段顺序写入 Parcel 缓冲区，服务 Binder 与组件传递。
3. **JSON、XML、Protobuf 等格式**：面向文本可读性或跨语言互操作，多用于持久化与网络。日常选型的基线是：组件与 Binder 传参优先 `Parcelable`，持久化与网络选带版本管理能力的格式，小体量数据用 `Serializable` 换实现便利。

**Q4: [learning] Serializable 是一个没有任何成员的标记接口，对象的序列化与反序列化实际由谁完成？**

`Serializable` 只声明“这个类的对象允许被序列化”，真正的编码与解码由 Java 序列化基础设施完成：`ObjectOutputStream.writeObject()` 通过反射读取对象的类元数据与字段值写成字节流，`ObjectInputStream.readObject()` 按同一份流描述符还原对象。没有实现该接口的类会被 `writeObject()` 直接抛出 `NotSerializableException`。

最小用法如下，`readObject()` 返回 `Object`，需要按实际类型强转：

```java
class Student implements Serializable {
    private static final long serialVersionUID = 1L;
    String name;
}

try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream("student.bin"))) {
    oos.writeObject(new Student());
}
try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream("student.bin"))) {
    Student s = (Student) ois.readObject();
}
```

序列化是通用对象图编码：流里携带类描述与字段元数据，遍历可达对象逐个写出。这正是它在 Android 上比 `Parcelable` 慢的根源——反射查找与元数据编码对每个类、每个对象都要发生一遍，而 Parcelable 的读写是按既定字段顺序的直线存取。

**Q5: [learning] 使用 Serializable 时，不显式声明 serialVersionUID 为什么可能导致类变更后反序列化失败？**

反序列化前，运行时会比对“写入流的类版本号”与“本地类派生出的版本号”，不一致直接抛 `InvalidClassException`。若类没有显式声明 serialVersionUID，序列化与反序列化两侧各自按当时的类定义（类名、接口、字段、方法签名等结构信息）派生一个默认版本号：类结构一变，派生值就可能改变，新旧两侧比对失败，曾经成功写出的数据再也读不回来。

显式声明 `private static final long serialVersionUID = 1L;` 把版本号固定下来：两侧都用声明值比对，字段增删走序列化规范定义的兼容规则（新增字段反序列化时取默认值，删除字段的数据被忽略），跨版本读取因此可控。所以显式声明的意义不是“让序列化成功”，而是把版本演化策略从“结构派生、不可控”换成“自行声明、可控”。

**Q6: [learning] 为什么静态字段和 transient 字段不会随 Serializable 序列化？**

序列化的对象是对象状态，而静态字段属于类、所有实例共享一份，把它写进某个对象的流里既无意义也会在还原时产生归属歧义，因此序列化运行时只处理实例字段。`transient` 是显式的排除声明：被它标记的字段在序列化时被跳过，反序列化后取类型默认值，适合承载缓存、连接句柄这类不能或不必跨持久化的状态。

顺带澄清一个常见误解：serialVersionUID 虽然按静态字段的形式声明，但它本身并没有被“序列化进对象数据”——运行时只是把它的值作为流描述符里的类版本号写入。未显式声明时改用按类定义派生的值，类结构变化会连带改变派生结果。

**Q7: [learning] Externalizable 与 Serializable 有什么差别？完全自控的序列化格式要付出什么？**

`Externalizable` 继承自 `Serializable`，把“由基础设施反射编码”换成“由类自己编码”：实现类必须提供 `writeExternal()` 与 `readExternal()` 两个方法，自行决定哪些字段按什么格式写出与读回，并且必须带一个 public 无参构造器——反序列化时运行时先调用它构造空对象，再由 `readExternal()` 填充状态。

代价与收益都来自这份自控：可以精确裁剪字段与格式，省掉反射与元数据开销。但读写顺序、类型与版本兼容全部由自己维护，出错时不会有基础设施兜底。除非有明确的性能或自定义格式诉求，日常代码默认用 `Serializable` 加 `transient` 排除即可，`Externalizable` 更多是理解序列化机制分层的一把钥匙。

**Q8: [learning] Parcel 底层是什么形态的容器？writeInt 这类调用到 native 层经历了什么路径？**

Parcel 本质是一段顺序字节缓冲区：Java 层的 `writeInt()`、`writeString()` 等方法把值按类型编码后依次写入缓冲区，读取侧按相同顺序解码。`Parcel.java` 的写入方法最终落到 native 方法（如 `nativeWriteInt()`），在 C++ 层把值写进底层 Parcel 对象管理的内存缓冲区。读取路径对称，由 native 层直接从缓冲区取字节再封装回 Java 数据结构。直接操作内存缓冲区、不经过中间格式，是 Parcel 编解码开销低的机制基础。

它能承载的内容包括基本类型、`Parcelable` 对象、`IBinder` 引用以及由这些组成的容器与 Bundle。缓冲区里的数据由 Binder 事务投递到接收进程的映射缓冲区后，接收方拿到的是另一段内容相同的缓冲区，再走同样的 native 读取路径还原——这也是 Parcel 只适合暂存传输、不适合当持久化格式的机制侧原因：它的编码绑定当前平台的内存布局与版本实现。

**Q9: [learning] Serializable 提供了哪些私有定制钩子？单例对象反序列化为什么会变成两份，readResolve 怎样修复？**

序列化基础设施在默认反射编码之外预留了一组按方法名约定的钩子：类声明 private void writeObject(ObjectOutputStream) 与 private void readObject(ObjectInputStream) 时，ObjectOutputStream/ObjectInputStream 会在默认读写过程中回调它们，用于字段加密、瞬态字段重建这类字段级定制。声明 readResolve() 与 writeReplace() 则可以在对象还原或写出时整体替换实例。

readResolve 的经典用途是保护单例。默认反序列化不经过构造器，而是按流中数据直接在内存重建一份实例：单例类即使构造器私有，反序列化也会得到第二个实例，单例契约被绕过。声明 private Object readResolve() { return getInstance(); } 后，readObject 返回前会用该方法的结果替换新造的实例，调用方始终拿回同一个对象。

1. **钩子必须声明为 private**：基础设施按约定反射查找这些方法，private 防止子类意外继承或覆盖这套定制。
2. **枚举单例无需修补**：枚举实例的唯一性由语言层面保证，反序列化不会产生新实例。

选择规则：字段级定制用 writeObject/readObject，实例级替换（单例、对象规范化）用 readResolve。定制越深与字段结构耦合越紧，能靠 transient 加显式重建解决的就不要手写完整读写。

## 第二章 ContentProvider

**Q10: [learning] 进程启动时 ContentProvider 为什么早于 Application.onCreate() 初始化？initOrder 能保证什么？**

应用进程绑定时，Android 会先创建并附加 `Application`，再安装、发布清单中的 ContentProvider，最后调用 `Application.onCreate()`。因此 Provider 的 `onCreate()` 会阻塞同进程后续 Provider 安装和 `Application.onCreate()`。若它做磁盘扫描、数据库迁移或同步网络等待，远程调用方也可能同时等待该进程发布 Provider。

AOSP `ActivityThread.handleBindApplication()` 的关键顺序如下：

1. `makeApplicationInner()` 创建应用对象，并通过 `Application.attach()` 执行 `attachBaseContext()`。
2. `installContentProviders()` 逐个调用 `installProvider()`，进而调用 `ContentProvider.attachInfo()` 和 Provider 的 `onCreate()`。
3. `publishContentProviders()` 将已创建的 Provider 发布给 `system_server`。
4. `Instrumentation.callApplicationOnCreate()` 调用 `Application.onCreate()`。

`initOrder` 只为同一进程中数值不同的 Provider 提供降序安装顺序。AOSP 比较器对相同值返回相等，因此同值 Provider 的相对顺序没有保证。

Provider 发布和应用初始化也不是一个原子阶段：

1. Provider 的 `onCreate()` 在应用主线程执行。
2. Provider 发布后，远程 Binder 请求可能与提供方主线程执行 `Application.onCreate()` 并发。
3. 两条路径若争用同一数据库锁或 I/O，首次 `query()` 仍可能被间接拖慢。
4. 有初始化依赖时应显式声明依赖或由应用统一组织，不能依赖多个库碰巧设置了不同的 `initOrder`。

**Q11: [learning] 跨进程查询如何返回 Cursor？为什么 moveToNext() 仍可能走 Binder？大结果集该怎样分页？**

跨进程 Cursor 通过 `CursorWindow` 分批提供行数据。Binder 传递窗口文件描述符和控制元数据，而不是一次性传输整个结果集。客户端访问当前有效窗口中的列值通常不需要远程取数，但换窗或需要 Provider 响应移动事件时仍会发生 Binder 往返。

理解数据路径时要区分窗口、游标和数据库分页：

1. **窗口大小：**AOSP Android 17 的 `config_cursorWindowSize` 默认值为 2048 KiB，产品可覆盖。公开构造函数 `CursorWindow(String, long)` 也允许指定容量。
2. **窗口内读取：**当前窗口覆盖目标行时，读取列值通常在本地完成。
3. **窗口外移动：**窗口失效或访问越界位置时，`BulkCursorToCursorAdaptor` 可调用远端 `getWindow(newPosition)` 获取新窗口。若 Provider 要求接收每次移动事件，还会调用远端 `onMove()`。
4. **分页责任：**框架不会自动把 SQL 改写成 keyset 分页。直接访问很深的结果位置仍可能遍历大量前序结果。需要分页的 Provider 应自行提供分页条件，例如 `WHERE _id > ? ORDER BY _id LIMIT ?`，并为查询条件和排序设计索引。

窗口减少的是大结果集的单次复制，不意味着结果零成本或整个结果零拷贝：

1. 列值填充、窗口构建和共享区域初始化仍有成本。
2. CursorWindow 的行数据不直接占用 Binder 事务缓冲区，但 URI、projection、selection、`ContentValues` 和 `applyBatch()` 的操作数组等参数仍通过 Parcel 传输，受进程级共享缓冲区约束。
3. 调大窗口不能替代 SQL 分页和索引。分页优化数据库查询计划，窗口优化结果传输批次。

**Q12: [learning] ContentProvider 的 10 秒、20 秒和 3 秒分别计什么？所有 Provider 操作都有 10 秒超时吗？**

没有统一的“所有操作 10 秒超时”。AOSP Android 17 的这三个名义值分别对应 Provider 发布等待、调用方等待新进程就绪和少数异步回调等待，并会乘以 `HW_TIMEOUT_MULTIPLIER`。普通同步 CRUD Binder 调用不受同一个 Provider 计时器覆盖。

三个框架等待点分别是：

1. **10 秒发布窗口：**已 attach 的进程发布 Provider 的等待窗口，对应 `CONTENT_PROVIDER_PUBLISH_TIMEOUT_MILLIS`。超时后 `system_server` 会把提供方进程作为初始化失败移除。
2. **20 秒就绪窗口：**调用方等待新进程发布 Provider 的窗口，对应 `CONTENT_PROVIDER_READY_TIMEOUT_MILLIS`。等待结束仍未就绪时，调用失败。
3. **3 秒异步回调：**取得 Provider 后，`getTypeAsync()` 等少数异步回调的等待窗口，对应私有常量 `CONTENT_PROVIDER_TIMEOUT_MILLIS`。

普通 `query()`、`insert()`、`update()` 和 `delete()` 是同步 Binder 调用，没有统一的 Provider 超时计时器。相关系统机制也不等于普通应用会自动收到 `TimeoutException`：

1. `setDetectNotResponding()` 是 `@SystemApi`/`@hide` 接口，并要求 `REMOVE_TASKS` 权限。
2. Android 17 还提供受功能开关保护的取消无响应监测，包括 `setDetectNotRespondingOnCancel()` 和 `setCallNotCancelledTimeout()`。
3. 应用应把同步 ContentResolver 调用放在工作线程，为业务请求设置自己的截止时间，并在支持的 `query()` 中传递 `CancellationSignal`。截止时间到达后调用 `cancel()` 并丢弃迟到结果。
4. 取消是协作式的。Provider 和数据库执行路径主动检查取消信号时，工作才会及时停止。
5. Provider 通常在应用主线程初始化。因此，即使最终报告为输入、广播或 Service ANR，启动阶段 Provider 执行迁移或同步 I/O 仍可能是根因。

**Q13: [learning] applyBatch() 天然是事务吗？ContentProvider 的 Binder 线程池怎样会被拖垮？**

`applyBatch()` 默认不是事务。AOSP Android 17 的默认实现逐个调用 `ContentProviderOperation.apply()`，不会自动开启 SQLite 事务，也不保证失败时回滚。若接口要求整批“全部成功或全部回滚”，Provider 必须在存储层显式用 `beginTransaction()`、`setTransactionSuccessful()` 和 `endTransaction()` 包住整批操作。

并发 CRUD 可能让提供方 Binder 线程池耗尽：

1. 多个跨进程调用并发进入 Provider 的 Binder 线程。
2. 若这些线程都阻塞在同一数据库写锁或 I/O 上，可用线程逐渐耗尽。
3. 后续请求排队，调用方同步等待，最终可能触发调用场景对应的 ANR。

批量和进程隔离都各有边界：

1. **批次大小：**批量操作减少往返，但会扩大单个 Parcel，可能触发 `TransactionTooLargeException`。应按真实数据分布确定批次大小。
2. **独立进程收益：**`android:process=":provider"` 提供独立堆、GC、Binder 线程池和崩溃隔离。
3. **独立进程代价：**首次访问需要完整冷启动，SDK 可能在该进程重复初始化，所有调用都会变成跨进程调用。
4. **选型边界：**独立进程适合需要故障或内存隔离的数据组件。若根因是共享数据库锁，换进程不会消除锁竞争，只会改变隔离范围，因此它不是常规数据库性能优化手段。

**Q14: [learning] acquireContentProviderClient 与 acquireUnstableContentProviderClient 的契约差在哪里？provider 进程死亡时各发生什么？**

stable 客户端让平台把调用方进程与 provider 生命周期绑定：provider 进程退出时，AMS 会清理依赖它的客户端进程。unstable 客户端显式关闭这套机制，调用方要自己捕获 DeadObjectException、释放旧客户端并重新获取。两个方法在 provider 不存在时都返回 null。

两条路径的差异由客户端进程内的引用计数与死亡通知机制支撑：

1. **引用计数：**`ActivityThread` 按 authority 维护 `ProviderRefCount` 双计数（stableCount/unstableCount）。`installProvider` 按 stable 标志初始化为 stable(1,0) 或 unstable(0,1)。系统自有且 `noReleaseNeeded` 的 provider 用 1000/1000 的大计数占位，正常使用不会把它减到零。
2. **stable 释放的延迟回收：**释放最后一根 stable 引用时，`releaseProvider` 先把它转换为 unstable 引用（向 AMS 调用 `refContentProvider(connection, -1, 1)`），再延迟 `CONTENT_PROVIDER_RETAIN_TIME` 投递移除消息。移除前再次 acquire 会撤销待移除状态，因此短间隔重复获取不产生跨进程往返。
3. **死亡路径：**本地缓存命中但 Binder 已死时，`acquireExistingProvider` 调用 `handleUnstableProviderDiedLocked` 清理引用账目并通知 `AMS.unstableProviderDied`。`ContentResolver.query()` 在远端进程死亡时也走 `unstableProviderDied` 再重新获取引用的恢复路径。检测 provider 线程无响应另有 `ContentProviderClient.setDetectNotResponding`，触发 `appNotRespondingViaProvider` 通知 AMS。

选型按 provider 的可信程度决定：

1. **系统内置、稳定的 provider**：使用 stable 客户端，直接获得生命周期保障。
2. **第三方或不稳定的 provider**：使用 unstable 客户端，避免因 provider 死亡被连坐清理，同时自行处理失败重试与状态重建。

依据：Android 13 的 ActivityThread.acquireProvider/installProvider/releaseProvider 与 ProviderRefCount、ContentResolver.acquireUnstableContentProviderClient javadoc 及 query 死亡恢复路径。

**Q15: [learning] Android 11 的包可见性如何影响解析其他应用的 ContentProvider authority？**

包可见性（package visibility，Android 11/API 30 起）让 authority 解析经过可见性过滤：AMS 取 provider 前先用 PackageManager 解析 authority，解析端对目标组件执行可见性判断，调用方不可见目标应用时直接按“不存在该 provider”返回 null，而不是报告权限错误。因此调用方表现为 `acquireContentProviderClient` 拿到 null 或按 authority 查询失败，容易误判为目标 provider 未实现。

1. **过滤位置：**`ContentProviderHelper.getContentProviderImpl` 在 provider 已运行与冷启动两条分支上都先 `resolveContentProvider(name, 0, userId)` 探测，返回 null 即放弃，注释写明目的是不在普通应用与 instant 应用间暴露 provider。PMS 侧 `ComputerEngine.resolveContentProvider` 在返回前对目标组件调用 `shouldFilterApplication`，命中过滤即返回 null。
2. **可见性规则的来源：**调用方 manifest 的 `<queries>` 提供三类声明：`<intent>`（对 provider 场景按 content scheme 加通配 authority 匹配）、`<package>`（按包名）、`<provider>`（按 authorities 列表，多个以分号分隔）。此外持有 `QUERY_ALL_PACKAGES` 权限、目标应用 forceQueryable、可持久化的 uri 授权等任一规则命中即可见。
3. **豁免边界：**系统 uid 与同一应用（同 uid）之间不过滤。instant 应用之间的暴露规则单独处理。
4. **排查衔接：**权限检查通过但解析不到 authority 时，先核对调用方是否声明了 `<queries>`、目标 authorities 拼写是否一致，再区分“被可见性过滤”与“目标确实未发布 provider”。

依据：Android 13 的 ContentProviderHelper.getContentProviderImpl、ComputerEngine.resolveContentProvider 与 shouldFilterApplication、ParsingPackageUtils.parseQueries。
