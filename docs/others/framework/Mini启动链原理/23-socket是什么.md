# 23 socket 是什么

> 回答：「socket 就是一个 fd」在内核里对应什么对象；socketpair 的一对是什么关系；`/proc` 里怎么认出它。
> 对照：学习记录 05 §2（创建并绑定 socket）。
> 止步线：讲到「内核对象与 fd 的对应」为止。sk_buff 内存管理、协议栈分层不讲。

## 一句话结论

socket fd 背后是内核里的一个双向管道端点对象：它有自己的接收队列、地址与状态机。`socket()` 创建对象并返回 fd；`socketpair()` 一次造两个并把它们直接接通——不经过任何「地址」，就像管道，只是两端都在同一个进程里也能用。`/proc/<pid>/fd` 里它显示为 `socket:[inode号]`，inode 号是内核对象的唯一身份证。

## 类比

socket fd 像 `ParcelFileDescriptor`：应用层只是一个句柄，真正的东西（文件或管道）在系统层。socketpair 像 `Pipe.create()`——一次拿一对，读写两端即可通信，不需要先「注册地址」。

## 机制分步

1. `socket(AF_UNIX, type, 0)`：入口薄封装，直接进 `__sys_socket`。
2. 按 family 找协议族处理器（AF_UNIX → af_unix.c），按 type 分派构造。
3. `unix_create1` 分配 `unix_sock` 内核对象：含接收队列 `sk_receive_queue` 与地址槽。
4. 对象挂进当前进程的 fd 表 → 返回 fd。
5. `socketpair` 造两个对象后直接互相挂接，跳过地址绑定。
6. 写入的数据被挂进对端的接收队列，`read` 时取走。

## 源码作证

系统调用与入口——`SOCK_CLOEXEC != O_CLOEXEC` 的编译期断言说明 socket 的 CLOEXEC 语义刻意与 open 对齐（16 篇）：

```c
int __sys_socket(int family, int type, int protocol)
{
	int retval;
	struct socket *sock;
	int flags;

	/* Check the SOCK_* constants for consistency.  */
	BUILD_BUG_ON(SOCK_CLOEXEC != O_CLOEXEC);
	BUILD_BUG_ON((SOCK_MAX | SOCK_TYPE_MASK) != SOCK_TYPE_MASK);
...

SYSCALL_DEFINE3(socket, int, family, int, type, int, protocol)
{
	return __sys_socket(family, type, protocol);
}
```

`K:net/socket.c`:1540-1548,1566-1570。

AF_UNIX 对象的构造：先数总量防耗尽，再分配 sock 结构——你绑定的「名字」此刻还不存在，它属于后面的 bind：

```c
static struct sock *unix_create1(struct net *net, struct socket *sock, int kern, int type)
{
	struct unix_sock *u;
	struct sock *sk;
	int err;

	atomic_long_inc(&unix_nr_socks);
	if (atomic_long_read(&unix_nr_socks) > 2 * get_max_files()) {
		err = -ENFILE;
		goto err;
```

`K:net/unix/af_unix.c`:851-860。

## 对照你做过的实验

实验：socketpair 的两端与收发：

```bash
cd /tmp/article_exp/exp23
./exp23
```

```text
fd 0 (stdin)     -> /dev/null
socket fd 3      -> socket:[1759266]
socket fd 4      -> socket:[1759267]
sv[1] 收到: "ping" (4 字节)
```

两个 socket fd 在 `/proc/self/fd` 里以 `socket:[inode]` 出现——与普通文件的 fd（指向路径）不同类，linkread 读到的不是路径而是内核对象的 inode 标识。sv[0] 写、sv[1] 读，4 字节原样到达：这就是「fd 背后是内核对象」的最小实证。

## 对照 Mini

Mini 的 `CreateServiceSocket` 第一步就是 `socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0)`（05 记录 §3）——`SOCK_CLOEXEC` 与上面源码里的断言呼应：这个标志位在 type 参数的低字节里，与 open 的 O_CLOEXEC 共享语义，exec 时统一处理（16 篇 `do_close_on_exec`）。AAOS 的 `SocketDescriptor::Create` 同样是 `type | SOCK_CLOEXEC`——init 建的一切 fd 默认「exec 时关闭」，交付时才显式摘除（26 篇）。

## 反过来会怎样

- 拿 socket fd 去 `readlink` 想找「文件路径」：得到的是 `socket:[inode]`——socket 没有路径（除非 bind 过路径名地址，那是另一回事）。
- `socket()` 返回的两个 fd 从未 bind/connect：sendto 任何地址都会失败——「对象存在」与「有地址」是两件事，24 篇拆地址。
- fd 数量耗尽（`unix_nr_socks > 2*get_max_files()`）：ENFILE——源码里的限量检查就是防这个。

## 自测

1. socket fd 与普通文件 fd 在 `/proc/self/fd` 里的显示差在哪？
2. socketpair 与「socket+bind+connect」的区别是什么？
3. `SOCK_CLOEXEC` 写在哪一个参数里？它与 `O_CLOEXEC` 什么关系？
4. 内核对象的名字（地址）是在 `socket()` 这一步就有的吗？

## 延伸

24 篇拆地址形态；AAOS logd 的三个 socket 见 25 篇。
