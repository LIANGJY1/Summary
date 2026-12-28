# 第 23 章　SparseArray与注解

[上一章](../06-Bitmap/04-图片渲染.md) · [本篇目录](README.md) · [本卷目录](../README.md) · [下一章](02-Glide.md)

> 应用框架 API 契约。边界：本文回答 `SparseArray` 的结构、读写删除原理与适用取舍，以及 Android 资源和值域注解能提供的静态检查保证。SparseArray 源码按本地 AAOS13（Android 13）frameworks/base/core/java/android/util/SparseArray.java 核对。Q 序列即结构，供 Atlas 同源直读。

## 第1节　稀疏数组与查找

**Q1: [learning] SparseArray 为何比整数键 HashMap 省空间？**

SparseArray<E> 是 Android 为 int → Object 映射设计的轻量级容器，目标不是在所有场景替代 HashMap，而是在中小规模整数键场景里用更低的内存成本换取足够好的读写性能。

1. **HashMap 的两个天然问题**：int 键要装箱成 Integer；HashMap 还要维护 bucket 数组、链表/红黑树节点与冲突处理。对象更多、内存更碎、GC 压力更大。
2. **Android 的场景契合**：Framework 里大量存在 viewId → state、resourceId → cache、pid → process、displayId → context 这类整数键状态表，数据量通常不大，查询多、写入不是超高频乱序，比极致查找速度更在意对象数量与内存占用。
3. **折中方案**：放弃哈希结构改用有序数组存储，放弃 O(1) 理论查找改用 O(log n) 二分查找。设计思想四件套：有序 int[]、对应 Object[]、二分查找、延迟删除。
4. **定位**：面向 int 键、中小规模、内存效率优先。它解决的不是“更快的 Map”，而是“内存/对象/GC 敏感环境里怎样承载整数键状态表”。

**Q2: [learning] SparseArray 的基本结构是什么，五个核心字段各管什么？**

SparseArray 用两个平行数组加三个状态量承载全部数据：mKeys 有序存键，mValues 按下标对应存值，mSize 记逻辑范围，DELETED 与 mGarbage 支撑延迟删除。

1. **mKeys**：int[]，始终升序排列，是二分查找成立的前提。
2. **mValues**：Object[]，下标与 mKeys 一一对应，mKeys[i] 对应 mValues[i]。
3. **mSize**：当前逻辑使用的数组范围；存在删除墓碑时不一定等于真实有效元素个数。
4. **DELETED**：删除标记对象。不能用 null 替代，因为 SparseArray 合法支持 value 为 null，删除也用 null 就无法区分“值就是 null”与“槽位已删除”。
5. **mGarbage**：标记数组里是否存在 DELETED 槽位，为 true 时某些操作前需要先压缩回收。
6. **初始化与辅助类**：容量 0 时复用 EmptyArray.INT/OBJECT 静态空单例，空表零分配；需要分配时用 ArrayUtils.newUnpaddedObjectArray() 做更紧凑的数组分配。ContainerHelpers 提供无参数校验的二分查找，GrowingArrayUtils 负责 append/insert 与容量增长——优化从数组分配层就开始，不只停留在算法层。

**Q3: [learning] SparseArray 的 get() 怎样查找，为什么不需要先 gc()？**

get() 使用 ContainerHelpers.binarySearch() 在有序 mKeys 中查找下标，再返回对应值。键不存在或槽位已删除时返回默认值。墓碑不打乱键的有序性，所以查找前不必压缩。

1. **返回值语义**：找到时返回命中下标（≥0）；找不到时返回负数，且 ~result 就是应插入位置。同一套返回值既服务 get() 也服务 put()——put 发现结果小于 0 时取 ~result 立即得到插入位置。
2. **为什么不用先 gc()**：delete 只把 mValues[i] 改成 DELETED，mKeys 不动，键依然有序；get 命中后再判断 mValues[i] == DELETED 即可。这是延迟删除能够成立的根本原因。
3. **取舍**：用 O(log n) 查找换更低内存开销，是 Android 场景下的综合平衡，不是纯性能导向。

**Q4: [learning] SparseArray 的索引访问为什么可能触发整理？**

size()、keyAt()、valueAt() 要给出“逻辑干净视图”，可能先触发 gc()。keyAt/valueAt 的语义是按 key 升序的逻辑序号访问，不是物理数组下标访问。

1. **size() 不是纯 O(1)**：mGarbage 为 true 时会顺手触发一次压缩，可能带 O(n) 成本。
2. **keyAt/valueAt**：先必要时 gc()，保证 keyAt(0) 是最小 key、keyAt(size-1) 是最大 key、valueAt(i) 与 keyAt(i) 对应。
3. **indexOfKey**：先必要时 gc() 再二分，返回值语义与 get() 内部一致（≥0 找到，<0 编码插入位置）。
4. **indexOfValue**：线性扫描——键数组有序而值数组无序，值查找不可能二分；且用 == 比较引用相等，不是 equals() 语义相等。
5. **indexOfValueByValue**：隐藏 API，走 equals() 比较，补足 indexOfValue 的语义不足。

## 第2节　删除与空间复用

**Q5: [learning] SparseArray 的延迟删除怎样工作，gc() 何时触发、做什么？**

delete() 只做两件事：把对应 value 标成 DELETED、把 mGarbage 置 true，不立即搬移数组。真正的物理清理在 gc() 的双指针压缩里统一完成。

1. **为什么延迟**：每次删除都搬移是单次 O(n)、连续删除更差；先打墓碑、需要干净视图时再统一压缩，把多次删除的代价合并处理，适合状态表偶发删改、整体规模不大的场景。
2. **gc() 做什么**：双指针压缩，i 扫描旧数组、o 写入新位置，非 DELETED 元素前移成连续有效区间；完成后 mGarbage = false、mSize 修正为真实个数；旧位置 values[i] = null 断开引用让 GC 回收对象。
3. **触发时机**：size()、keyAt()、valueAt()、setValueAt()、indexOfKey()、indexOfValue()，以及 put()/append() 空间不足且存在垃圾时。原则：只有必须得到逻辑干净视图或必须腾空间时才 gc()。
4. **remove 族**：remove(key) 是 delete 的别名；removeAt(index) 按索引打 DELETED 标记；removeAtRange 循环调 removeAt。removeAt 也不立即压缩——这点与 SparseIntArray 不同，后者删除直接搬移数组。
5. **相关边界**：clone() 只是结构浅拷贝，value 指向的对象仍共享；clear() 清空逻辑数据与引用但不主动缩容。

**Q6: [learning] put() 怎样复用墓碑与克制扩容，append() 为什么更快？**

put() 先二分判断键是否存在：存在直接覆盖。不存在按 ~i 算插入位置，优先复用墓碑位，空间不足时先 gc() 再扩容，最后才真正插入。append() 只适合键严格递增的尾插，跳过查找与搬移。

1. **复用墓碑**：目标插入位置刚好是 DELETED 时直接复用该槽位，减少数组搬移、扩容机会与无意义重排。
2. **先回收再扩容**：数组满但 mGarbage 为 true 时不立刻扩容，先 gc() 再重算插入位置——扩容策略非常克制。
3. **真正插入**：GrowingArrayUtils.insert()，容量够做数组搬移，不够先分配更大数组再复制。因此 get() 是 O(log n)，put() 最坏 O(n)。
4. **append() 快路径**：新 key 严格大于当前最后一个 key 时只做尾插，不找中间位置、不搬移后半段数组。键天然递增时优先用 append()，比微观优化更直接有效。
5. **扩容规则**：GrowingArrayUtils.growSize() 小数组快速拉到可用规模，之后按约 2 倍增长。

**Q7: [learning] SparseArray、ArrayMap 和 SparseIntArray 怎么选？**

三者按值类型与通用性分工：SparseArray 面向 int 键对象值、延迟删除。ArrayMap 面向任意对象键、结构更复杂。SparseIntArray 面向 int 键原始 int 值、删除直接搬移。

1. **与 ArrayMap 对比**：ArrayMap 要处理对象 key，内部是 hash 数组 + 键值交错数组，先按 hash 二分再处理冲突区间；SparseArray 键直接是 int，直接对 key 二分，路径更短、语义更清晰。
2. **与 SparseIntArray 对比**：SparseIntArray 没有 DELETED 墓碑机制，删除直接搬移数组——对象场景侧重延迟回收，原始类型场景侧重直接的结构维护。
3. **Framework 典型场景**：View/ViewGroup/Fragment 的 SparseArray<Parcelable> 状态保存、Activity 对话框表、FragmentManager 缓存、resourceId → WeakReference 资源缓存、系统服务的 pid → ProcessRecord 等，都是小到中等规模整数主键状态表。
4. **适合**：int 键、数据量不大、内存效率优先、读多写少、可利用递增键 append() 快路径。
5. **不适合**：数据量很大、随机插入删除频繁、需要标准 Map 接口能力、需要线程安全——它不是并发容器。
6. **使用建议与误区**：已知规模传 initialCapacity；删除密集阶段避免频繁 size()/keyAt()/valueAt()；“一定比 HashMap 快”“delete 就是真删”“size 永远 O(1)”“indexOfValue 用 equals”“clone 是深拷贝”“clear 会缩容”都是误读。

先看键和值能否用原始整数表示，再用实际元素数量测查找与插删。小型稀疏映射节省装箱开销，不代表频繁中间插入也便宜。

## 第3节　注解与静态检查

**Q8: [learning] IDE 语法检查是什么，@DrawableRes 等资源注解会在运行时验证资源类型吗？**

IDE 和 Lint 可结合资源注解做静态检查，提示资源类型不匹配。@DrawableRes 等注解本身不会在运行时验证资源类型。

1. **静态检查**：资源 ID 是 int，直接传任意数字编译不报错；参数标 @DrawableRes 后，IDE 对传入非 drawable 资源 ID 的已知调用位置给出提示。它是 androidx 定义好的语法检测规则。
2. **检查边界**：结果取决于注解保留、工具是否识别调用路径、分析是否启用；动态数据、反射或跨模块输入可能无法在静态阶段确认。
3. **运行时边界**：注解不把整数变成新的运行时类型。处理外部输入或动态资源 ID 时仍要靠实际加载结果、异常处理或业务校验，不能把注解提示当运行时防线。
4. **自定义规则**：用元注解 @IntDef、@StringDef 可以定义自己的语法检测规则。

**Q9: [learning] @IntDef 怎样表达一组允许的整数值，为什么能替代枚举？**

@IntDef 用源代码级注解声明整数 API 的允许值集合，供 IDE、Lint 发现不匹配的常量。它替代枚举的动机是内存：枚举每个元素都是一个对象，占用较大；用 int 常量加 @IntDef 限定范围，既保留编译期提示又避免枚举的对象开销。

1. **替代枚举的用法**：定义 YELLOW/RED/GREEN 等 int 常量，再定义 @Status 注解并用 @IntDef 限定取值范围；输入不是集合内的常量时 IDE 给出提示。
2. **允许值集合**：value 列出允许的整型常量，静态工具据此提示集合外的已知值。
3. **位标志模式**：flag 默认 false，值视作互斥选项；设为 true 才表示可按位组合的标志。省略时不能把组合值当已声明的合法值。
4. **开放值模式**：open 默认 false，按封闭集合检查；设为 true 后集合外值也可接受，已知值主要用于提示和补全。
5. **保留范围与边界**：AndroidX IntDef 用 SOURCE 保留，供源码分析，不作为运行时契约保存在 class 文件。它不是运行时枚举，不会自行拒绝非法输入；非法整数会影响安全或状态一致性时，被调用方必须在运行时验证。
