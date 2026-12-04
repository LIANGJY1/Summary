# 13 execv 做了什么

> 回答：PID 没变、程序变了——内核具体替换了什么；为什么 execv 成功不返回、失败却返回 -1；三种失败各自的 errno。
> 对照：学习记录 03（execv 阶段接力）、05（`execv` 后 `_exit(127)`）。
> 止步线：讲到地址空间替换完成、跳新入口为止。`de_thread` 的线程组交接、内存管理细节不讲。

## 一句话结论

execve 的全部工作是「换内容、留外壳」：PID、打开的文件描述符、信号处置表保留，地址空间、程序计数器、栈、堆全部换成新程序的。内核把新程序装载完毕后直接跳进它的入口——原调用点从此不存在了，所以「成功不返回」；装载失败则一步都没换，回到调用点报 errno，所以「失败返回 -1」。

## 类比

像 App 的「热重载」：进程是壳（Activity 容器），程序是内容（Fragment）。execve 成功 = 整个 Fragment 栈被替换，onCreate 重新开始走；失败 = 什么都没动，回到原界面弹个 Toast（errno）。壳的 ID（PID）与已申请的资源句柄（fd）不动。

## 机制分步

1. glibc 的 `execv` 只是个薄封装：`execve(name, argv, environ)`。
2. 系统调用入口：拷贝路径、argv、envp 进内核空间。
3. `bprm_execve` 打开文件、读开头 256 字节准备判定格式。
4. `search_binary_handler` 按格式找处理器（ELF、脚本……）。
5. ELF 处理器装载段、必要时装解释器（05 篇）。
6. `exec_mmap` 换地址空间——旧代码从这一刻起失效。
7. 跳新入口；失败则沿错误路径返回，errno 写好。

## 源码作证

bionic 的薄封装（Mini 用的是 glibc，封装形态相同）：

```cpp
int execv(const char* name, char* const* argv) {
  return execve(name, argv, environ);
```

`A:bionic/libc/bionic/exec.cpp`:100-101。

系统调用入口与装载主链：

```c
SYSCALL_DEFINE3(execve,
		const char __user *, filename,
		const char __user *const __user *, argv,
		const char __user *const __user *, envp)
{
static int bprm_execve(struct linux_binprm *bprm,
		       int fd, struct filename *filename, int flags)
{
	struct file *file;
	int retval;

```

`K:fs/exec.c`:2092-2096,1808-1813。

格式搜索与最后换血：

```c
static int search_binary_handler(struct linux_binprm *bprm)
{
	bool need_retry = IS_ENABLED(CONFIG_MODULES);
	struct linux_binfmt *fmt;
	int retval;

```

`K:fs/exec.c`:1714-1719。

```c
static int exec_binprm(struct linux_binprm *bprm)
{
	pid_t old_pid, old_vpid;
	int ret, depth;
```

`K:fs/exec.c`:1760-1763。

地址空间切换——「旧程序失效」的精确时刻在这里：

```c
static int exec_mmap(struct mm_struct *mm)
{
	struct task_struct *tsk;
	struct mm_struct *old_mm, *active_mm;
	int ret;

	/* Notify parent that we're no longer interested in the old VM */
	tsk = current;
	old_mm = current->mm;
	exec_mm_release(tsk, old_mm);
	if (old_mm)
		sync_mm_rss(old_mm);
```

`K:fs/exec.c`:980-991。

## 对照你做过的实验

实验一：同一 PID 先后跑两个程序。strace 抓到的两行 `execve` PID 相同，argv 已经换过：

```bash
cd /tmp/article_exp/exp13
strace -f -e trace=execve ./prog1
```

```text
execve("./prog1", ["./prog1"], 0x7ffcc89d9cc8 /* 89 vars */) = 0
prog1: pid=217269 即将 execv prog2
execve("/tmp/article_exp/exp13/prog2", ["/tmp/article_exp/exp13/prog2", "arg-from-prog1"], 0x7ffed292bc58 /* 89 vars */) = 0
prog2: pid=217269 argv[0]=/tmp/article_exp/exp13/prog2
```

`prog1` 与 `prog2` 报同一个 pid=217269——「换内容、留外壳」的直接证据。argv 数组整体换成 prog2 的，`argv[0]` 也按惯例变成了新程序路径。

实验二：三种失败。写一个只做 execv 并打印 errno 的小程序，分别喂它三种文件：

```text
execv(/tmp/article_exp/exp13/nonexistent) 失败 errno=2 (No such file or directory)
execv(/tmp/article_exp/exp13/noexec.bin) 失败 errno=13 (Permission denied)
execv(textfile.txt chmod +x 后)          失败 errno=8 (Exec format error)
```

三个 errno 分别对应：路径解析失败（还没读到文件）、权限位拦下（没进入装载）、格式全不匹配（`search_binary_handler` 找遍处理器后放弃——05 篇的三连校验）。三种都「一步没换」，所以 errno 都能带回来。

## 对照 Mini

Mini 的两次接力正是这套机制：`first_stage_init.cpp` 末尾把 PID 1 的映像换成 second ELF（argv 里带 `selinux_setup`），`selinux.cpp` 再换成 `second_stage`：

```cpp
    char* next_argv[] = {(char*)"/system/bin/init", (char*)"selinux_setup", nullptr};
    execv("/system/bin/init", next_argv);

    std::cerr << "execv failed, errno = " << errno << std::endl;
    return 1;
```

`M:src/first_stage_init.cpp`:35-39。

```cpp
    
    char* next_argv[] = {argv[0], (char*)"second_stage", nullptr};
    execv(argv[0], next_argv);

    std::cerr << "execv failed, errno = " << errno << std::endl;
    return 1;
```

`M:src/selinux.cpp`:9-14。

你在 03 记录里验证过的「两次 argv 打印、PID 始终是 1」，就是实验一在 QEMU 里的重演。

## 反过来会怎样

- execv 失败后不处理直接往下跑：原程序继续执行，出现了「半新半旧」的假象——所以 Mini 的模板是失败即 `_exit(127)`（127 是「程序没起来」的 shell 惯例码），宁可死也不带病运行。
- 若 exec 成功后还有代码（Mini 曾把 `pause()` 留在 execv 后面）：那是死代码——因为那条赋值语句所在的世界已经被整个替换掉了。识别死代码的能力来自「成功不返回」这条语义。

## 自测

1. execve 保留什么、替换什么？各举两例。
2. 「成功不返回」的机制原因是什么？
3. errno 2、13、8 分别在哪一步产生？分别挡住了什么错误？
4. 为什么失败路径必须 `_exit` 而不是 return？

## 延伸

AAOS 用两次 `execv` 完成三阶段接力，依次经过 `first_stage`、`selinux_setup` 和 `second_stage`。见《Android 分区与镜像》的[第 11 章 11.1 节与第 12 章](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)。
