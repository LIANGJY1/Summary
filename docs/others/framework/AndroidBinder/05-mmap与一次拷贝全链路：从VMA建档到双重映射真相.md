# 05. `mmap` 与一次拷贝全链路：从 VMA 建档到双重映射真相

> **开篇定位**：几乎所有 Android 资料都会说“Binder 通过 `mmap` 实现了只需要一次拷贝”，但绝大多数文章只停留在概念图上，甚至误传“驱动在 `binder_mmap` 时用 `vmap` 映射了一段常驻内核区”或“靠缺页异常按需分配物理页”。本篇顺着 `ProcessState` 构造函数发起的 `mmap()`，对照本地 **AAOS 13 + Linux 5.15 内核源码**（`mm/mmap.c`、`drivers/android/binder.c`、`drivers/android/binder_alloc.c`），从 6 个入参到 VMA 建档、从 best-fit 切割到 `kmap` + `vm_insert_page` 双重映射，完整揭开“一次拷贝”的终极真相。

![Binder mmap 双重映射与“一次拷贝”终极真相](images/05-mmap-one-copy.png)

---

## 5.1 全链路总览与四个核心结论

```text
用户态 (EL0)
  ProcessState::ProcessState()
    -> mmap(nullptr, BINDER_VM_SIZE, PROT_READ, MAP_PRIVATE | MAP_NORESERVE, fd, 0)
    -> bionic::mmap()                     // lp64 编译期生成汇编 stub（__NR_mmap = 222）
    -> mov x8, #222; svc #0

内核态（ARM64 异常路由 → MM 内存管理子系统）
  el0t_64_sync_handler() -> el0_svc() -> do_el0_svc() -> invoke_syscall()
    -> sys_call_table[222] -> __arm64_sys_mmap() -> SYSCALL_DEFINE6(mmap, ...)
    -> ksys_mmap_pgoff()                  // mm/mmap.c：fget(fd) 转出 struct file
    -> vm_mmap_pgoff()                    // mm/util.c：SELinux 检查 + mmap_write_lock
    -> do_mmap()                          // 参数页对齐 + get_unmapped_area() 寻空洞
    -> mmap_region()                      // vm_area_alloc() 建 VMA + call_mmap()
    -> file->f_op->mmap()                 // 命中 binder_fops.mmap = binder_mmap

内核态（Binder 驱动与分配器）
    -> binder_mmap()                      // drivers/android/binder.c:5399 权限收权 + 挂 binder_vm_ops
    -> binder_alloc_mmap_handler()        // drivers/android/binder_alloc.c:752 初始化分配器账本
    ...（真实 IPC 事务到来时）
    -> binder_alloc_new_buf_locked()      // free_buffers 红黑树 best-fit 挑选并切割空闲块
    -> binder_update_page_range()         // LRU 复用 或 alloc_page(__GFP_ZERO) + vm_insert_page()
    -> binder_alloc_copy_user_to_buffer() // kmap() + copy_from_user() + kunmap()：唯一的一次拷贝
```

**四个颠覆常见误解的底层事实**：
1. **`open` 建容器，`mmap` 建接收窗口**：二者经 `fd` → `filp->private_data`（`binder_proc`）强耦合。
2. **只读保护的是“接收方”自身，与发送方无关**：这块 `mmap` 映射区属于**接收方**专属接收缓冲区；发送方根本没有它的虚拟地址映射。用户态 `PROT_READ` + 驱动 `FORBIDDEN_MMAP_FLAGS` + 清除 `VM_MAYWRITE` 彻底封死了接收方篡改报文（TOCTOU）的可能。
3. **一次拷贝的本质是“临时内核映射 + 持久用户只读映射”**：Linux 5.15 Binder **不使用 `vmap()` 建立常驻内核映射**，而是由 `vm_insert_page()` 把物理页永久挂进接收方页表，发送写入时按页用 `kmap()` 临时映射内核虚拟地址执行 `copy_from_user()`，写完即 `kunmap()`。
4. **按需铺页由驱动主动驱动，绝不靠缺页异常**：`binder_vm_fault()` 的完整实现就是无条件返回 `VM_FAULT_SIGBUS`——用户态乱踩尚未被驱动主动铺页的区间不会触发缺页分配，只会直接 `SIGBUS` 崩溃。

---

## 5.2 用户态入口：`ProcessState` 发起 `mmap` 的六大参数硬核解析

在 `AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp:823` 中，拿到 `open_driver()` 返回的 `fd` 后立刻发起 `mmap`：

```cpp
/* AAOS13_study/frameworks/native/libs/binder/ProcessState.cpp:47, 823 */
#define BINDER_VM_SIZE ((1 * 1024 * 1024) - sysconf(_SC_PAGE_SIZE) * 2)

mVMStart = mmap(nullptr, BINDER_VM_SIZE, PROT_READ,
                MAP_PRIVATE | MAP_NORESERVE, opened.value(), 0);
```

六个参数每一个背后都有严密的工程与安全考量：

| 参数 | 实参值 | 深层语义与防坑要点 |
| --- | --- | --- |
| `addr` | `nullptr` | 由内核在进程内存映射段（Memory Mapping Segment）中经 `get_unmapped_area()` 自动挑选合适空洞。 |
| `length` | `1MB - 2*PAGE_SIZE`（4KB 页为 `1016KB`，16KB 页为 `992KB`） | 故意减去的 **2 页（8KB）为 Guard Page（保护页）**，永不映射物理页；一旦指针越界访问立刻触发异常击杀进程，阻止溢出扩散。 |
| `prot` | `PROT_READ` | **严禁用户态写入**。接收方仅能读出内核写入的 IPC 报文；反例：若允许 `PROT_WRITE`，接收方恶意线程可在内核刚校验完报文里的 `fd=10`（Check）到主线程消费前（Use）把内存篡改为高权限 `fd=0`，构成致命 **TOCTOU 漏洞**。 |
| `flags` | `MAP_PRIVATE \| MAP_NORESERVE` | `MAP_PRIVATE` 划清进程边界（且 `/dev/binder` 是内存伪设备，绝不会触发磁盘 write-back 回写）；`MAP_NORESERVE` 启用 **Overcommit（内存超分）**，跳过 `mmap` 阶段对物理内存/Swap 的预记账扣款，避免系统几十个不活跃进程白白锁死几十 MB 物理配额。 |
| `fd` | `opened.value()` | `open_driver()` 返回的驱动句柄，供内核反查 `binder_proc`。 |
| `offset` | `0` | 虚拟字符设备无磁盘文件偏移概念，必须传 `0`（内核 `offset_in_page(off)` 校验非页对齐会返 `-EINVAL`）。 |

---

## 5.3 `bionic` 汇编 Stub 与 `SYSCALL_DEFINE6(mmap)`

### 1. 为什么 64 位走 `mmap` 而 32 位走 `__mmap2`？

查阅 `bionic/libc/SYSCALLS.TXT`：
```text
void* __mmap2:mmap2(void*, size_t, int, int, int, long)   lp32   # 32 位（ARMv7 / x86）
void* mmap|mmap64(void*, size_t, int, int, int, off_t)    lp64   # 64 位（ARM64 / x86_64）
```
- **32 位**：传统 `mmap` 的偏移量只有 32 位无法寻址超 4 GB 文件，因此 `bionic/libc/bionic/mmap.cpp`（`Android.bp` 仅在 `lib32` 编译）把字节偏移右移 12 位转为页偏移后调用 `__mmap2`。
- **64 位（ARM64）**：`off_t` 原生 64 位，直接由 `gensyscalls.py` 生成汇编 stub `ENTRY(mmap)`（不经 `mmap.cpp`），把 6 个参数装入 `x0`–`x5`，把 **`__NR_mmap = 222`** 装入 `x8`，执行 `svc #0` 陷入内核。

### 2. 经 ARM64 异常路由到达 `SYSCALL_DEFINE6(mmap)`

经由与 `open` 完全相同的 `vectors+0x400` → `el0t_64_sync` → `el0t_64_sync_handler` → `el0_svc` → `do_el0_svc` → `invoke_syscall`（`array_index_nospec` 查 `sys_call_table[222]`），最终命中 `arch/arm64/kernel/sys.c`：

```c
/* arch/arm64/kernel/sys.c */
SYSCALL_DEFINE6(mmap, unsigned long, addr, unsigned long, len,
                unsigned long, prot, unsigned long, flags,
                unsigned long, fd, unsigned long, off)
{
    if (offset_in_page(off) != 0)
        return -EINVAL;
    /* 右移 PAGE_SHIFT(12) 将字节偏移转为页帧号 PFN（Binder 恒为 0） */
    return ksys_mmap_pgoff(addr, len, prot, flags, fd, off >> PAGE_SHIFT);
}
```

同样通过三层宏展开（`__arm64_sys_mmap` → `__se_sys_mmap` → `__do_sys_mmap`）完成类型防污染保护。

---

## 5.4 内核 MM 子系统：VMA 概念与四级调用链

### 1. 什么是 `vm_area_struct`（VMA）？它如何由 `mm_struct` 管理？

**VMA 不是 `mmap` 专属的**，而是进程虚拟地址空间中所有**已映射（已预约）连续虚拟区间**的统一抽象——`mmap()`、`brk()` 扩堆、`exec()` 建栈与加载 ELF 段都会调用 `vm_area_alloc()` 创建 VMA。牢记三个本质：
1. **大小不固定**：由 `[vm_start, vm_end)` 决定，Binder VMA 约 1 MB。
2. **只描述“已映射”区间，不描述空闲区间**：相邻两个 VMA 之间的空白（Hole）没有节点，正是 `get_unmapped_area()` 搜索的目标。
3. **只代表虚拟地址“领地权”，不等于物理页已分配**。

在 ARM64 中，`current` 宏通过一条 `mrs %0, sp_el0` 指令极速读取当前线程 `task_struct`，`current->mm` 指向进程地址空间总管 `struct mm_struct`。`mm_struct` 同时用**两套结构**管理同一批 VMA 节点：
- **红黑树 `mm_rb`（含 `rb_subtree_gap` 子树最大空隙缓存）**：$O(\log N)$ 按地址定位 VMA 与快速找空闲洞（缺页、`mprotect`、`munmap`、寻址热路径）。
- **双向链表 `mmap`（`vm_next`/`vm_prev`）**：$O(N)$ 按地址顺序遍历全部 VMA（`/proc/pid/maps`、`exit_mmap` 销毁全部映射）。

### 2. 四级源码链路：`ksys_mmap_pgoff` → `vm_mmap_pgoff` → `do_mmap` → `mmap_region`

1. **`ksys_mmap_pgoff()`（`mm/mmap.c`）**：因为未携带 `MAP_ANONYMOUS`，调用 **`fget(fd)`** 将用户态整数 `fd` 转为内核 `struct file`，最后 `fput(file)` 归还引用计数。
2. **`vm_mmap_pgoff()`（`mm/util.c`）**：调用 **`security_mmap_file(file, prot, flag)`** 触发 SELinux LSM 权限校验；通过后获取进程地址空间写锁 `mmap_write_lock_killable(mm)` 再进入 `do_mmap()`。
3. **`do_mmap()`（`mm/mmap.c`）**：对 `len` 做 `PAGE_ALIGN(len)` 页对齐、检查 `sysctl_max_map_count` 上限，随后调用 `get_unmapped_area()` → `unmapped_area()` 利用 `rb_subtree_gap` 在 `mm->mm_rb` 红黑树中扫描相邻 VMA 缝隙（`gap_end - gap_start >= length`），找到第一个能容纳约 1 MB 的空洞起始地址 `addr`。
4. **`mmap_region()`（`mm/mmap.c`）**：
   - 从专属 slab 缓存 `vm_area_cachep` 调用 `vm_area_alloc(mm)` 分配 VMA，填好 `vm_start`、`vm_end`、`vm_flags`、`vm_page_prot`、`vm_file = get_file(file)`。
   - 调用 **`call_mmap(file, vma)`** → `file->f_op->mmap(file, vma)`，精准跃迁到 `binder_mmap()`。
   - 返回成功后调用 `vma_link()` 将该 VMA 同步插入 `mm_rb` 红黑树与 `mmap` 双向链表。

---

## 5.5 驱动收权与生命周期契约：`binder_mmap()` 与 `binder_vm_ops`

### 1. `binder_mmap()` 六步逐行拆解

```c
/* AAOS13_kernel/common/drivers/android/binder.c:5399 */
#define FORBIDDEN_MMAP_FLAGS (VM_WRITE)

static int binder_mmap(struct file *filp, struct vm_area_struct *vma)
{
    struct binder_proc *proc = filp->private_data;

    /* 1. 归属校验：严防 fd 经 SCM_RIGHTS 传给其他进程后被跨进程滥用 mmap */
    if (proc->tsk != current->group_leader)
        return -EINVAL;

    /* 2. 硬性拒绝任何带写权限的映射请求（主动报错 -EPERM，绝不静默降级） */
    if (vma->vm_flags & FORBIDDEN_MMAP_FLAGS) {
        pr_err("%s: %d %lx-%lx %s failed %d\n", __func__,
               proc->pid, vma->vm_start, vma->vm_end, "bad vm_flags", -EPERM);
        return -EPERM;
    }

    /* 3. VM_DONTCOPY 禁止 fork() 子进程继承父进程 Binder 映射；
     *    VM_MIXEDMAP 允许后续按页粒度非连续调用 vm_insert_page() 插页 */
    vma->vm_flags |= VM_DONTCOPY | VM_MIXEDMAP;

    /* 4. ★ 彻底收回“未来通过 mprotect 升级为可写”的资格（堵死先只读后提权漏洞） */
    vma->vm_flags &= ~VM_MAYWRITE;

    /* 5. 挂载 VMA 生命周期回调与进程上下文 */
    vma->vm_ops = &binder_vm_ops;
    vma->vm_private_data = proc;

    /* 6. 职责解耦：交给独立模块 binder_alloc.c 初始化接收分配器 */
    return binder_alloc_mmap_handler(&proc->alloc, vma);
}
```

### 2. `binder_vm_ops` 三个回调的完整实现

```c
/* drivers/android/binder.c */
static const struct vm_operations_struct binder_vm_ops = {
    .open  = binder_vma_open,   // 仅打印 debug 日志（VM_DONTCOPY 已禁 fork 复制）
    .close = binder_vma_close,  // 调 binder_alloc_vma_close() 将 alloc->vma 置 NULL，断绝后续分配
    .fault = binder_vm_fault,   // 无条件返回 VM_FAULT_SIGBUS！
};

static vm_fault_t binder_vm_fault(struct vm_fault *vmf)
{
    return VM_FAULT_SIGBUS;
}
```

> **核心设计哲学**：`binder_vm_fault()` 只有一行 `return VM_FAULT_SIGBUS;`。这证明 Binder **彻底放弃了传统文件的缺页异常按需加载**——物理页何时分配完全由驱动在收到事务时主动掌控，用户态无权靠“乱踩虚拟地址”诱使内核分配内存；而进程退出或 `munmap` 触发 `.close` 时仅切断 `alloc->vma`，残留物理页留到 `binder_release` → `binder_alloc_deferred_release()` 统一清算。

---

## 5.6 `binder_alloc_mmap_handler()`：分配器账本初始化与无锁屏障

深入 `AAOS13_kernel/common/drivers/android/binder_alloc.c:752`：

```c
/* AAOS13_kernel/common/drivers/android/binder_alloc.c:752 */
int binder_alloc_mmap_handler(struct binder_alloc *alloc,
                              struct vm_area_struct *vma)
{
    int ret;
    const char *failure_string;
    struct binder_buffer *buffer;

    /* 1. 全局锁防重入：一个 binder_proc 终身只允许 mmap 一次，重复返回 -EBUSY */
    mutex_lock(&binder_alloc_mmap_lock);
    if (alloc->buffer_size) {
        ret = -EBUSY;
        failure_string = "already mapped";
        goto err_already_mapped;
    }

    /* 2. 内核硬上限保护：单进程映射上限裁剪至 4MB（SZ_4M） */
    alloc->buffer_size = min_t(unsigned long, vma->vm_end - vma->vm_start, SZ_4M);
    mutex_unlock(&binder_alloc_mmap_lock);

    /* 3. 锚定用户态虚拟地址基址（所有页下标与偏移的绝对零点） */
    alloc->buffer = (void __user *)vma->vm_start;

    /* 4. 仅分配清零的页元数据数组 binder_lru_page[]（此时 page_ptr 全为 NULL，无真实物理页！） */
    alloc->pages = kcalloc(alloc->buffer_size / PAGE_SIZE,
                           sizeof(alloc->pages[0]), GFP_KERNEL);
    if (alloc->pages == NULL) { ... goto err_alloc_pages_failed; }

    /* 5. 初始化唯一一个覆盖全区的巨型空闲 binder_buffer，挂入地址链表与空闲红黑树 */
    buffer = kzalloc(sizeof(*buffer), GFP_KERNEL);
    if (!buffer) { ... goto err_alloc_buf_struct_failed; }
    buffer->user_data = alloc->buffer;
    list_add(&buffer->entry, &alloc->buffers);
    buffer->free = 1;
    binder_insert_free_buffer(alloc, buffer);

    /* 6. ★ oneway 异步事务专用预算：固定为总容量的一半（防止异步洪峰饿死同步事务） */
    alloc->free_async_space = alloc->buffer_size / 2;

    /* 7. 无锁发布 vma，并调用 mmgrab() 持有 mm_struct 结构体引用计数（防 UAF） */
    binder_alloc_set_vma(alloc, vma);
    mmgrab(alloc->vma_vm_mm);
    return 0;
    /* 三个 goto 错误标签按资源申请逆序逐级回滚释放 */
}
```

**无锁发布-订阅屏障（`binder_alloc_set_vma` / `binder_alloc_get_vma`）**：
写端先赋 `alloc->vma_vm_mm = vma->vm_mm`，插入 **`smp_wmb()`** 写屏障，再赋 `alloc->vma = vma`；读端先判断 `if (alloc->vma)`，非空后插入 **`smp_rmb()`** 读屏障再返回。屏障配对保证并发到达的事务线程只要看见非空 `alloc->vma`，前面初始化好的 `pages`、红黑树和 `vma_vm_mm` 必然全部全局可见。

---

## 5.7 事务到来：best-fit 切割、按需铺页与 LRU 延迟回收

`mmap()` 结束时还没消耗哪怕 1 页真实物理内存。真正动用物理内存发生在 `binder_transaction()` 调用 `binder_alloc_new_buf_locked()`（`binder_alloc.c:425`）时，全过程严格分 **7 个阶段**：

1. **存活检查**：`binder_alloc_get_vma(alloc)` 为空直接返 `-ESRCH`（目标进程已退出或 `munmap`）。
2. **尺寸对齐与整数溢出防御**：把 `data_size`、`offsets_size`、`extra_buffers_size` 分别按指针宽度（`sizeof(void *)`）对齐求和；若无符号加法回绕导致结果小于任一加数，直接返 `-EINVAL` 识破恶意超大长度攻击。
3. **异步配额检查**：若 `is_async` 为真，检查 `free_async_space < size + sizeof(struct binder_buffer)`（把元数据头开销也算进去），不足返 **`-ENOSPC`**。
4. **best-fit 搜索 `free_buffers` 红黑树**：红黑树按块大小排序，寻找能容纳 `size` 的**最小**空闲块（`size < buffer_size` 记候选并向左找更小的；`size > buffer_size` 向右找更大的；相等立即命中），最大限度抑制 1 MB 小空间碎片化。找不到时遍历两棵树打印 `no address space` 诊断统计并返回 `-ENOSPC`。
5. **边界页共享裁剪 + 主动铺页**：起点向上取页对齐 `PAGE_ALIGN(buffer->user_data)`，终点不超过当前块尾所在页首 `has_page_addr`——**只为本次独占的新整页铺页，与相邻 buffer 共享的边界页绝不重复铺设**，随后调用 `binder_update_page_range(alloc, 1, ...)`。
6. **尾部分裂切割**：若命中块大于所需 `size`，切出剩余部分构造 `new_buffer` 插回 `alloc->buffers` 地址链表与 `free_buffers` 红黑树（`binder_buffer` 不存自身大小，靠地址链表中“下一块起点减本块起点”实时算出）。
7. **登记与 `oneway spam` 触发**：从空闲树摘除插入 `allocated_buffers`；若异步扣减后 `free_async_space < buffer_size / 10`（已消耗超 80% 异步预算），触发 `debug_low_async_space_locked(alloc, pid)` 现场清点该发送方 pid。

### `binder_update_page_range()`：铺页（`allocate=1`）与退页（`allocate=0`）

```c
/* AAOS13_kernel/common/drivers/android/binder_alloc.c:199（核心逻辑节选） */
static int binder_update_page_range(struct binder_alloc *alloc, int allocate,
                                    void __user *start, void __user *end)
{
    if (allocate == 0)
        goto free_range;

    /* 1. 快路径预检：若区间内 page_ptr 全非空（都在 LRU 缓存里），连 mm 锁都不用拿！ */
    for (page_addr = start; page_addr < end; page_addr += PAGE_SIZE)
        if (!alloc->pages[(page_addr - alloc->buffer) / PAGE_SIZE].page_ptr)
            { need_mm = true; break; }

    if (need_mm && mmget_not_zero(alloc->vma_vm_mm)) {
        mm = alloc->vma_vm_mm;
        mmap_read_lock(mm);
        vma = alloc->vma;
    }

    for (page_addr = start; page_addr < end; page_addr += PAGE_SIZE) {
        page = &alloc->pages[(page_addr - alloc->buffer) / PAGE_SIZE];
        if (page->page_ptr) {
            /* 2. 一级页缓存命中：直接从全局 binder_alloc_lru 摘回复用（零分配、零插页） */
            list_lru_del(&binder_alloc_lru, &page->lru);
            continue;
        }
        /* 3. 向伙伴系统申请清零物理页（__GFP_ZERO 严防跨进程残留内存泄漏） */
        page->page_ptr = alloc_page(GFP_KERNEL | __GFP_HIGHMEM | __GFP_ZERO);
        /* 4. ★ 一次拷贝的下半场：将该物理页直接写入接收方 VMA 页表 PTE */
        ret = vm_insert_page(vma, (uintptr_t)page_addr, page->page_ptr);
        ...
    }
    return 0;

free_range:
    /* 5. 归还缓冲（BC_FREE_BUFFER）时并不真释放物理页，只反向挂入全局 LRU，
     *    待系统内存紧张时由 binder_alloc_shrinker 延迟回收 */
    for (page_addr = end - PAGE_SIZE; ; page_addr -= PAGE_SIZE) {
        page = &alloc->pages[(page_addr - alloc->buffer) / PAGE_SIZE];
        list_lru_add(&binder_alloc_lru, &page->lru);
        if (page_addr == start) break;
    }
}
```

> **两级 `mm` 引用防护**：`binder_alloc_mmap_handler` 调 `mmgrab()` 持有 `mm_count` 保证 `mm_struct` 结构体不被释放；`binder_update_page_range` 调 `mmget_not_zero()` 检查 `mm_users > 0` 并加 `mmap_read_lock(mm)`，确保跨进程操作接收方地址空间时安全无 UAF。

---

## 5.8 “一次拷贝”的终极真相：双重映射与 `kmap`

拿到物理页并经 `vm_insert_page()` 挂入接收方用户页表后，驱动调用 `binder_alloc_copy_user_to_buffer()`（`binder_alloc.c:1210`）将发送方用户态载荷拷入该物理页：

```c
/* AAOS13_kernel/common/drivers/android/binder_alloc.c:1210 */
unsigned long binder_alloc_copy_user_to_buffer(struct binder_alloc *alloc,
                                               struct binder_buffer *buffer,
                                               binder_size_t buffer_offset,
                                               const void __user *from,
                                               size_t bytes)
{
    if (!check_buffer(alloc, buffer, buffer_offset, bytes))
        return bytes;

    while (bytes) {
        page = binder_alloc_get_page(alloc, buffer, buffer_offset, &pgoff);
        size = min_t(size_t, bytes, PAGE_SIZE - pgoff); // 按 4KB 页边界分段推进
        kptr = kmap(page) + pgoff;                      // ① 为物理页建立临时内核虚拟地址
        ret = copy_from_user(kptr, from, size);         // ② ★ 唯一的一次业务数据拷贝！
        kunmap(page);                                   // ③ 立即拆除临时内核映射
        if (ret)
            return bytes - size + ret;
        bytes -= size;
        from += size;
        buffer_offset += size;
    }
    return 0;
}
```

对于驱动内部读写 `flat_binder_object` 等小对象，则走 `binder_alloc_do_buffer_copy()`，使用更轻量且禁止睡眠的 `kmap_atomic()` / `kunmap_atomic()` + `memcpy()`（且在 VIVT Cache 架构上自动刷新缓存）。

**收网总结——一次拷贝到底是什么意思？**
1. **发送方 → 物理页（1 次拷贝）**：内核通过 `kmap(page)` 临时映射出内核写地址，调 `copy_from_user()` 把发送方用户空间数据写入该物理页（跨多页时可能分多轮调用，但逻辑上对每个业务字节仅拷贝 1 次）。
2. **物理页 → 接收方（0 次拷贝）**：由于此前 `vm_insert_page()` 已把这枚物理页写入接收方 VMA 页表，写完瞬间接收方用户态虚拟地址直接可见最新数据，无需再执行 `copy_to_user()`。
3. **准确边界**：一次拷贝说的是**业务载荷（Parcel 数据区）跨进程传输主路径**；与驱动交互的 `binder_write_read` 控制头、命令字等极小元数据仍需要 `copy_from_user()`/`copy_to_user()`。

---

## 5.9 工程启示：`TransactionTooLargeException`、`oneway spam` 与大数据正解

1. **`TransactionTooLargeException` 的双道红线**：
   整个进程所有并发在途事务（同步请求、同步回复、oneway、对象元数据）共享约 **1 MB（1016 KB / 992 KB）** 接收窗口；其中 oneway 事务只享有一半配额（约 **508 KB**）。一旦单笔过大或并发叠加导致 `binder_alloc_new_buf_locked` 返回 `-ENOSPC`，Java 层即抛出 `TransactionTooLargeException`。
2. **`oneway spam` 现场抓捕（`debug_low_async_space_locked`）**：
   驱动不为每个 pid 维护常驻统计表，而是当剩余异步空间跌破总量的 **10%**（已用超 80% 异步配额）时，现场遍历 `allocated_buffers` 按发送方 `pid` 统计——若单个 pid 持有**超过 50 笔异步事务**或占用**超过总映射的 1/4（异步空间的一半）**，立即标记 `oneway_spam_suspect` 并回发 `BR_ONEWAY_SPAM_SUSPECT` 供用户态打印肇事调用栈。
3. **跨进程共享大数据的唯一正解（Binder 做“传钥人”）**：
   绝不用 Intent/Binder 直接塞 Bitmap 或大列表。正确做法是通过 **Ashmem / Memfd（`SharedMemory` / `MemoryFile`）** 或 `ContentProvider.openFileDescriptor()` 分配远大于 1 MB 的内存或文件，再用 Binder 只传递轻量的 **文件描述符（`fd`）**，对端拿到 `fd` 后自行 `mmap` 实现大对象零拷贝共享。

---

## 5.10 本章小结与衔接

至此，Binder 最具传奇色彩的 `mmap` 与“一次拷贝”已从第一行用户态代码一路穿透到 `alloc_page`、`vm_insert_page` 与 `kmap`。

而在 `open()` 返回与 `mmap()` 之间，还有三位不可或缺的“守门员”——`open_driver()` 连续发出的三个初始化 `ioctl`。下一篇（[06. ioctl 全链路源码剖析：初始化三命令与内核分发中心](06-ioctl全链路源码剖析：初始化三命令与内核分发中心.md)）将打通 `ioctl` 的系统调用链路、命令码编码规范、`binder_ioctl` 内核分发中心以及 `copy_from_user` 底层安全机制。

---

[← 上一篇：04-open全链路源码剖析：从ProcessState到binder_open](04-open全链路源码剖析：从ProcessState到binder_open.md) | [返回总目录](README.md) | [下一篇：06-ioctl全链路源码剖析：初始化三命令与内核分发中心 →](06-ioctl全链路源码剖析：初始化三命令与内核分发中心.md)
