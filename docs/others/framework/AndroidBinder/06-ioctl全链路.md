# 06 同一个 `fd` 怎样处理不同命令？

`ioctl` 的命令码决定驱动执行哪项操作。初始化时先核对协议版本、设置线程上限和单向事务检测，再执行 `mmap`。收发事务时使用 `BINDER_WRITE_READ`。

![Binder ioctl 全链路与 open_driver 三大初始化命令分发](images/06-ioctl-dispatch.png)

## 6.1 从一次版本查询看 ioctl

[open_driver](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L452) 拿到 fd 后，先问驱动支持哪个协议版本。

```cpp
int vers = 0;
status_t result = ioctl(fd, BINDER_VERSION, &vers);
```

`fd` 选中设备，`BINDER_VERSION` 选中操作，`&vers` 告诉驱动把结果写到哪里。`result` 表示操作是否成功，`vers` 才是读回的版本号。

## 6.2 同一个系统调用怎样分派不同命令？

```text
用户态 ioctl(fd, cmd, arg)
  → Linux ioctl → fdget(fd) → struct file
  → do_vfs_ioctl → vfs_ioctl → file->f_op->unlocked_ioctl
  → binder_ioctl → 按 cmd 分支
```

[Bionic 的 ioctl](/home/liang/Project/AAOS13/bionic/libc/bionic/ioctl.cpp#L34) 从可变参数中取出第三个参数，交给固定三参数的 [__ioctl](/home/liang/Project/AAOS13/bionic/libc/SYSCALLS.TXT#L124)。ARM64 的系统调用号 `29` 选择 Linux 的 `ioctl`，而 `BINDER_VERSION` 是传给驱动的命令码。两者由不同层解释。

[通用入口](/home/liang/Project/AAOS13_kernel/common/fs/ioctl.c#L860) 先处理文件通用命令，未处理的设备命令再转交驱动。这里追踪原生 64 位路径。兼容进程可能经 `compat_ioctl` 处理参数。

[binder_ioctl](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5141) 用 `filp->private_data` 找回进程状态，用 `binder_get_thread` 获取当前线程状态。命令码编码方向、类型、编号和参数大小。方向从用户态看，读表示内核写回，写表示内核接收。

## 6.3 初始化为什么连续发三条命令？

| 命令 | 驱动如何处理 | 用户态失败策略 |
|---|---|---|
| [BINDER_VERSION](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5208) | `put_user` 把单个协议版本值写回 | 调用失败或版本不匹配，关闭 fd 并返回错误 |
| [BINDER_SET_MAX_THREADS](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5172) | `copy_from_user` 读入上限，保存到 `proc->max_threads` | 记录错误，继续初始化 |
| [BINDER_ENABLE_ONEWAY_SPAM_DETECTION](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L5337) | 设置本进程是否接收异步滥发提示 | 按特性支持情况记录日志，继续初始化 |

`put_user` 适合写单个标量，`copy_from_user` 按指定长度从用户地址取数据。二者都能报告访问失败。这里的版本是 Binder 通信协议版本，与 Android 发布版本无关。

**默认值 15 怎么理解？** [驱动请求增员](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L4585)时会判断已经按请求加入的线程数是否低于上限，再决定是否发 `BR_SPAWN_LOOPER`。进程主动加入的线程另计，因此不能直接用 15 推断进程总线程数。

## 6.4 运行时怎样用一条命令完成收发？

初始化结束后，事务主要使用 `BINDER_WRITE_READ`。[talkWithDriver](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L997) 把输出与输入缓冲区地址放入 `binder_write_read`，驱动进入 [binder_ioctl_write_read](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L4871)。

1. **有内容要写**。`binder_thread_write` 逐条解析 `BC_*`，例如 `BC_TRANSACTION` 发请求，`BC_REPLY` 回结果。
2. **有空间可读**。`binder_thread_read` 取出待办工作，返回 `BR_TRANSACTION` 或 `BR_REPLY` 等命令。阻塞读取在没有工作时可以等待。
3. **回到用户态**。`write_consumed` 和 `read_consumed` 告诉调用方分别处理了多少字节。读写任一侧长度可以为零。

`ioctl` 是系统调用，`BINDER_WRITE_READ` 是选择的驱动操作，`BC_TRANSACTION` 才是缓冲区里的一条事务命令。下一篇用这个区分解释服务管理器怎样在一个线程上等待和处理请求。

---

← [05-mmap与一次拷贝](05-mmap与一次拷贝.md) · [系列目录](README.md) · [07-ServiceManager启动](07-ServiceManager启动.md) →
