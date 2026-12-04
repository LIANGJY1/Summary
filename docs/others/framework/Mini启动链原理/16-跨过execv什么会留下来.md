# 16 跨过 execv 什么会留下来

> 回答：execv 之后环境变量、打开的文件描述符、信号处置各是什么状态；为什么 Mini 首阶段设置的东西能传到第二阶段；CLOEXEC 是干什么的。
> 对照：学习记录 03（接力时 argv 传参）、05（socket 交付必须摘 CLOEXEC）。
> 止步线：讲到「留与不留的清单」为止。信号继承的细节表、fd 复制语义（dup2）不讲。

## 一句话结论

execv 保留三样东西：PID、打开的 fd（除标了 close-on-exec 的）、环境变量（除非你换 envp）。清空的是地址空间与默认捕捉的信号 handler。Mini 的接力靠的就是这份保留清单：argv 传阶段名、环境变量传计时器、fd 传 console——05 篇的 socket 交付更是把「fd 跨 execv 存活」用成了机制。

## 类比

像 Activity 重建（config change）：Activity 对象销毁重建（地址空间），但 ViewModel 与 Intent 里的 extras 存活（fd 与环境变量）。CLOEXEC 则像 `onStop` 里主动清掉的监听器——默认会带着走，除非你显式标记「重建时丢弃」。

## 机制分步

1. 保留清单：PID 与父进程关系、fd 表（除 CLOEXEC 位）、signal 处置为 SIG_IGN/SIG_DFL 的项、当前目录与 umask、累计的资源用量。
2. 清空清单：地址空间与页表、地址空间内的数据（全局变量、堆、栈）、被捕捉（SIG_IGN 之外自装 handler）的信号处置、posix 定时器。
3. envp 参数传 NULL 或 `environ` → 继承；传自定义数组 → 整体替换。
4. fork 前创建的 fd，子进程继承后 exec——默认继续可用，标记 CLOEXEC 则在 exec 时自动关闭。
5. 内核在 exec 主链末尾统一扫一遍 fd 表执行 CLOEXEC 关闭。

## 源码作证

fork 时 fd 表的复制（exec 是在 fork 出的子进程里发生的，fd 表先被复制再被 exec 沿用）：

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

exec 时统一执行 CLOEXEC 关闭——注释「exec unshares first」，逐位图扫描关闭标记位：

```c
void do_close_on_exec(struct files_struct *files)
{
	unsigned i;
	struct fdtable *fdt;

	/* exec unshares first */
	spin_lock(&files->file_lock);
	for (i = 0; ; i++) {
		unsigned long set;
		unsigned fd = i * BITS_PER_LONG;
		fdt = files_fdtable(files);
		if (fd >= fdt->max_fds)
			break;
		set = fdt->close_on_exec[i];
```

`K:fs/file.c`:837-850。

## 对照你做过的实验

实验一：环境变量与 fd 同时跨 execv。A 程序设 `MINI_VAR`、以 O_RDWR 打开文件写 `AAA`，然后 exec B；B 读环境变量、对继承的 fd 3 做探测、再追加写：

```bash
cd /tmp/article_exp/exp13
./e16a 1        # 方式1: execve 时传 environ（继承）
cat /tmp/article_exp/exp16.txt
./e16a 2        # 方式2: execve 时传自定义 envp
```

```text
方式1:
B: MINI_VAR=inherited-from-A
B: exec 前文件内容 = "AAA"
B: fd 3 -> /tmp/article_exp/exp16.txt
AAABBB
方式2:
B: MINI_VAR=custom-envp
```

三个结论分别对应保留清单的三条：envp 传 `environ` 时环境变量存活；fd 3 跨过 execv 仍指向同一文件；B 的 `lseek(0,SEEK_END)` 写在 AAA 之后（文件最终 `AAABBB`）——文件偏移跟着「打开文件」走而不跟着程序走，A 与 B 共享同一偏移。方式 2 里换掉 envp，MINI_VAR 变成自定义值——环境变量的「继承」其实是「execve 的第三参数给了什么」。

实验二（CLOEXEC 的存在感，预告 26 篇）：把 A 里的 fd 标上 CLOEXEC，B 的 fd 3 立刻失效（EBADF）。Mini 的 `PublishSocket` 里 `flags & ~FD_CLOEXEC` 那一行（05 记录 §3）就是为了把交付的 socket 从清空清单里捞回来。

## 对照 Mini

Mini 首阶段能「传话」给第二阶段，全靠保留清单：

1. argv——`execv` 的第二参数（13 篇实验一）。
2. 环境变量——`first_stage_init.cpp` 里 `setenv(kEnvFirstStageStartedAt, …)` 记录首阶段耗时起点，第二阶段读取。
3. fd 0/1/2——`console_on_rootfs` dup 出来的三件套（04 篇），一路带进 logserv。
4. 共享的文件偏移——如果两个阶段写同一个文件，续写而非覆盖。

AAOS 的 socket 交付（`Descriptor::Publish`）与 Mini 的 `PublishSocket` 是同一机制的同一用法：fork 前建 socket（init 持有）→ fork 继承 → 子进程摘 CLOEXEC → 写环境变量 → exec → 服务按 `ANDROID_SOCKET_<name>` 认领。

## 反过来会怎样

- 忘记摘 CLOEXEC：服务端 `getenv` 拿到 fd 号、一调 `getsockname` 报 EBADF——错误在 exec 之后才爆，且 errno 是「坏描述符」而不是「没交付」，定位时容易误判成 setenv 失败。你 05 记录里那句「fd 默认跨 exec 继承，CLOEXEC 是主动标记让其 exec 时关闭」就是这条教训的更正版。
- 反过来，该清的不清：服务继承 init 的全部 fd（包括 rc 文件、socket_fd 的副本），泄漏的 fd 让「谁持有这个 socket」无法回答——AAOS 在 fork 后立刻让 init 关掉自己的副本（`Service::Start` 的 close 循环），正是为了独占性。

## 自测

1. 保留清单与清空清单各列三条。
2. `execve` 第三参数传 `environ` 与传自定义数组，差在哪？Mini 有用到的场景吗？
3. 文件偏移属于 fd 还是属于程序？实验里哪个输出证明了它跨 execv 共享？
4. CLOEXEC 标记由谁检查、什么时候执行？Mini 哪个函数摘掉了它？
5. AAOS 与 Mini 的 socket 交付链有哪几步是相同的？

## 延伸

《Android分区与镜像》[第 11 章 11.14 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)（ueventd）与[附录 A 的 A.4.2 节](../Android分区与镜像/06-实践与附录/02-附录A-MiniAndroid对照.md)（socket 交付）；26 篇把交付链完整拆开。
