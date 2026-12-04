# 18 fork：一个进程怎么变成两个

> 回答：fork 返回两次是怎么回事；子进程复制了什么、共享了什么；Mini 的 `StartService` 里 fork 前后各做了什么。
> 对照：学习记录 04 §3（fork/exec 拉起服务）。
> 止步线：讲到「复制任务结构、共享打开文件」为止。写时复制的缺页处理、调度器初始化不讲。

## 一句话结论

fork 在内核里复制的是「任务的管理结构」：地址空间（写时复制，先共享页表）、fd 表（指向同一批打开文件）、信号处置表。所以 fork 之后父子内存各自一份、文件偏移却是共享的——谁写谁推进公共偏移。`fork()` 返回两次是因为它确实「返回了两次」：一次在父亲（拿到孩子 PID），一次在刚造好的孩子里（返回 0）。

## 类比

像 Git 的 fork：仓库（地址空间）瞬间复制一份，此后各自提交互不影响；但远程存储（打开文件）还是同一个——两边 push 都推进同一条历史（文件偏移）。`getpid()` 不同是唯一可靠的分辨方法，返回值只是「快捷方式」。

## 机制分步

1. `fork()` 系统调用 → `kernel_clone`，带 `exit_signal = SIGCHLD`。
2. `copy_process` 逐项复制任务结构：mm、files、sighand……
3. `copy_mm`：标记地址空间复制（写时复制），孩子还没有自己的页表项时与父亲共享物理页。
4. `copy_files`：共享 `files_struct` 还是复制，由标志决定——fork 是复制引用、共享底层文件。
5. 孩子被放入运行队列，从 fork 调用点继续执行（返回 0）。
6. 父亲拿到孩子的 PID（返回值 > 0）。

## 源码作证

fork 系统调用。`exit_signal = SIGCHLD` 一行预告了 19 篇：孩子退出时内核会向父亲发 SIGCHLD：

```c
SYSCALL_DEFINE0(fork)
{
#ifdef CONFIG_MMU
	struct kernel_clone_args args = {
		.exit_signal = SIGCHLD,
	};

	return kernel_clone(&args);
#else
```

`K:kernel/fork.c`:2712-2720。

任务复制的总入口：

```c
pid_t kernel_clone(struct kernel_clone_args *args)
{
	u64 clone_flags = args->flags;
	struct completion vfork;
	struct pid *pid;
	struct task_struct *p;
	int trace = 0;
	pid_t nr;

```

`K:kernel/fork.c`:2606-2614。

地址空间复制。fork 走 `CLONE_VM` 之外的路，`oldmm` 的引用计数被增加——这就是「先共享」：

```c
static int copy_mm(unsigned long clone_flags, struct task_struct *tsk)
{
	struct mm_struct *mm, *oldmm;

	tsk->min_flt = tsk->maj_flt = 0;
	tsk->nvcsw = tsk->nivcsw = 0;
#ifdef CONFIG_DETECT_HUNG_TASK
	tsk->last_switch_count = tsk->nvcsw + tsk->nivcsw;
	tsk->last_switch_time = 0;
```

`K:kernel/fork.c`:1525-1533。

fd 表复制。fork 不带 CLONE_FILES 时走到这里复制表结构——表是新的，表里的文件指针与父亲相同：

```c
static int copy_files(unsigned long clone_flags, struct task_struct *tsk)
{
	struct files_struct *oldf, *newf;
	int error = 0;

	/*
	 * A background process may not have any files ...
	 */
	oldf = current->files;
	if (!oldf)
		goto out;

```

`K:kernel/fork.c`:1585-1596。

## 对照你做过的实验

实验：内存分开、偏移共享，一次验证：

```bash
cd /tmp/article_exp/exp17
./exp18
```

```text
child: local=8 (私有副本)
parent: parent_local=7 (不受子进程影响)
文件内容 = "AAAACCBB" (BB/CC 顺序续写 -> 偏移共享)
```

三个观察：孩子把 local 改成 8，父亲还是 7（地址空间分开）；文件内容是 `AAAA` + `CC` + `BB` 而不是谁覆盖谁（共享偏移，各自续写）；`CC` 竟然排在 `BB` 前面——父子谁先执行到 write 是竞争的，谁先到谁占前段。这个「顺序不定」本身就是 fork 语义的一部分：调度器不保证谁先跑。

## 对照 Mini

Mini 的 `StartService` 里 fork 前后的事，逐条对上机制：

```cpp
pid_t StartService(Service &svc) {
    std::vector<int> socket_fds;

    for (const SocketDescriptor &socket_desc : svc.sockets) {
        int fd = CreateServiceSocket(socket_desc);
        if (fd == -1) {
            std::cerr << "Failed to create socket "
                      << socket_desc.name
                      << " for service " << svc.name << std::endl;

            for (int created_fd : socket_fds) {
                close(created_fd);
            }
            return -1;
        }

        socket_fds.push_back(fd);
        std::cout << "Created socket " << socket_desc.name
                  << " for service " << svc.name
                  << ", fd = " << fd << std::endl;
    }

    std::vector<char*> exec_argv;
    exec_argv.push_back((char*)svc.path.c_str());
    for (size_t j = 0; j < svc.args.size(); j++) {
        exec_argv.push_back((char*)svc.args[j].c_str());
    }
    exec_argv.push_back(nullptr);

    pid_t pid = fork();
    if (pid == -1) {
        std::cerr << "fork failed, errno = " << errno << std::endl;

        for (int fd : socket_fds) {
            close(fd);
        }
        return -1;
    }

    if (pid == 0) {
        for (size_t i = 0; i < socket_fds.size(); i++) {
            if (!PublishSocket(svc.sockets[i], socket_fds[i])) {
                std::cerr << "Failed to publish socket for service "
                        << svc.name << std::endl;
                _exit(127);
            }
        }

        execv(svc.path.c_str(), exec_argv.data());
        std::cerr << "execv " << svc.path << " failed, errno = " << errno << std::endl;
        _exit(127);
    }

    for (int fd : socket_fds) {
        close(fd);
    }

    std::cout << "Started service " << svc.name << " (pid " << pid << ")" << std::endl;
    return pid;
}
```

`M:src/service.cpp`:87-146。

1. fork 前：init 逐个建 socket（交付给孩子的「行李」要在 fork 前放进 fd 表）。
2. `pid == 0` 分支：孩子在 fork 调用点复活，摘 CLOEXEC、写环境变量、`execv`。
3. `pid == -1`：fork 失败（资源不足），清理已建的 fd 返回 -1。
4. `pid > 0`：父亲关掉自己那份 fd 副本，登记孩子的 pid。

第 4 步的「父亲关副本」对照 16 篇的独占性讨论：socket 的抽象命名空间地址随最后一个持有者消失，父子各留一份会让重启逻辑变得含糊。

## 反过来会怎样

- fork 后不加 exec：Mini 若只 fork 不 exec，会得到一个「第二个 init」——两个 PID 1 语义的进程互相抢孩子。服务进程必须 exec 的根本原因在此。
- fork 大进程的代价：地址空间复制在 fork 那一刻几乎免费（写时复制），但 exec 立刻把整份页表作废重建——「fork+exec」的实际开销集中在 exec。这就是为什么有 posix_spawn 这类「一步到位」的接口，而内核里 vfork 有存在的理由。
- 忽略 fork 返回值的第三种情况（-1）：Mini 的错误分支演示了正确姿势；漏掉它会让 -1 被误当成孩子的 PID。

## 自测

1. fork 复制了哪三类结构？哪一类「复制了但底层共享」？
2. 「返回两次」发生在哪两个进程的哪一行代码？
3. 实验 18 的文件内容为什么是 `AAAACCBB`？这个顺序有保证吗？
4. Mini 的 `StartService` 里，为什么 socket 要在 fork 前建？

## 延伸

wait 收割与退出状态见 19 篇；AAOS init 的 fork 前准备（namespace、uid/gid、capabilities）在 `SetProcessAttributesAndCaps`（`system/core/init/service.cpp:221`）——《Android分区与镜像》[附录 A 的 A.4 节](../Android分区与镜像/06-实践与附录/02-附录A-MiniAndroid对照.md)对照服务监管。
