# 24 Unix 域套接字的地址

> 回答：`sun_path[0]` 为什么留 `\0`；抽象名字什么时候出现、什么时候消失；真机为什么用 `/dev/socket/` 路径名。
> 对照：学习记录 05 §2（抽象命名空间地址）、`service.cpp` 的地址拼接。
> 止步线：讲到「两种地址形态与生命周期」为止。哈希查找的桶结构不讲。

## 一句话结论

Unix 域套接字的地址有两种形态：路径名（`sun_path` 存真实路径，内核在文件系统里建一个 socket 类型节点）与抽象名（首字节 `\0`，名字只活在内核哈希表里，随最后一个持有 fd 的进程消失而消失）。Mini 选抽象名是因为它的 initramfs 没有可写的 /dev；真 Android 用 `/dev/socket/<name>` 路径名——init 建好节点、配好 SELinux 标签，任何进程都能按路径找到它，权限由文件权限位管。

## 类比

抽象名像局域网内的设备名（mDNS）：不用登记文件，进程活着就能被找到，进程死了自动消失；路径名像 DNS + 固定 IP：需要管理员建一条记录，但任何进程都能查，且记录持久存在。Mini 选前者是因为「没有管理员服务」（没有挂 /dev 的写权限与节点管理）。

## 机制分步

1. bind 的地址校验：长度必须覆盖 sun_family，family 必须是 AF_UNIX。
2. `sun_path[0] != '\0'` → 路径名地址：内核检查路径、建 socket 节点、注册进哈希表。
3. `sun_path[0] == '\0'` → 抽象地址：跳过文件系统，只把（命名空间，名字，长度）注册进哈希表。
4. 发送方按地址查表找对端：路径名走 `kern_path`（VFS 查找），抽象名走哈希查找。
5. 对端不存在 → ECONNREFUSED（数据报模式下发送时立即知道）。
6. 生命周期：路径名节点要显式 unlink；抽象名随最后持有者消失自动注销。

## 源码作证

bind 的两形态分叉就在这里——`sun_path` 首字节决定走不走文件系统：

```c
static int unix_bind(struct socket *sock, struct sockaddr *uaddr, int addr_len)
{
	struct sock *sk = sock->sk;
	struct sockaddr_un *sunaddr = (struct sockaddr_un *)uaddr;
	char *sun_path = sunaddr->sun_path;
	int err;
	unsigned int hash;
	struct unix_address *addr;

	if (addr_len < offsetofend(struct sockaddr_un, sun_family) ||
	    sunaddr->sun_family != AF_UNIX)
	if (sunname->sun_path[0]) {
		struct inode *inode;
		err = kern_path(sunname->sun_path, LOOKUP_FOLLOW, &path);
```

`K:net/unix/af_unix.c`:1150-1160,1020-1022。

发送时的对端查找。`sun_path[0]` 非 0 → `kern_path`（VFS）；为 0 → 哈希查找（`unix_find_other` 的另一分支）。找不到就返回错误——这是 ECONNREFUSED 的上游：

```c
static struct sock *unix_find_other(struct net *net,
				    struct sockaddr_un *sunname, int len,
				    int type, unsigned int hash, int *error)
{
	struct sock *u;
	struct path path;
	int err = 0;

	if (sunname->sun_path[0]) {
		struct inode *inode;
		err = kern_path(sunname->sun_path, LOOKUP_FOLLOW, &path);
```

`K:net/unix/af_unix.c`:1012-1022。

AAOS init 建的是路径名地址。`CreateSocket` 先 `unlink` 旧节点（上一次崩溃留下的），再 bind 到 `/dev/socket/<name>`——这条 unlink 是「路径名需要显式清理」的实物证据：

```cpp
    snprintf(addr.sun_path, sizeof(addr.sun_path), ANDROID_SOCKET_DIR "/%s", name.c_str());

    if ((unlink(addr.sun_path) != 0) && (errno != ENOENT)) {
        return ErrnoError() << "Failed to unlink old socket '" << name << "'";
    }

    std::string secontext;
    if (SelabelLookupFileContext(addr.sun_path, S_IFSOCK, &secontext) && !secontext.empty()) {
        setfscreatecon(secontext.c_str());
...

    int ret = bind(fd, (struct sockaddr *) &addr, sizeof (addr));
    int savederrno = errno;
```

`A:system/core/init/util.cpp`:107-115,124-126。

## 对照你做过的实验

实验一：收发与对端地址。接收方绑 `@minidemo`，发送方不 bind 直发：

```text
[recv] 绑定 @minidemo, 等待...
[B] 发送 #1 成功 / #2 成功 / #3 成功
[recv] #0 "msg-1-from-B"  发送方=(匿名)
```

发送方没 bind，接收方看到匿名地址——「有 fd 但没有地址」的 socket 发数据报时对端拿不到回信地址（想回信就得自己先 bind）。

实验二：接收方退出后再发。同一个发送程序重跑：

```text
[B] 发送 #1 失败 errno=111 (Connection refused)
[B] 发送 #2 失败 errno=111 (Connection refused)
[B] 发送 #3 失败 errno=111 (Connection refused)
```

`@minidemo` 随接收方进程死亡自动注销——抽象名生命周期就是「持有者的 fd 生命周期」。这就是 init 重启服务时要重建 socket 的原因（AAOS `Reap` 里 unlink 旧 socket 文件、`Service::Start` 里重建），也是抽象名的「免清理」优势。

实验三：路径名的冲突检测。第二次 bind 同一路径：

```text
第一次 bind 成功, 节点已创建
第二次 bind 失败 errno=98 (Address already in use)
srwxrwxr-x 1 liang liang 0 … path.sock
```

路径名地址对应一个真实的 socket 类型文件节点（权限位 `srwxrwxr-x` 首位 `s`），重复 bind 报 EADDRINUSE——与抽象名的「无痕」形成对照。

## 对照 Mini

Mini 的地址拼接（05 记录 §3）：`sun_path[0]` 保持 `\0`，名字从第 1 字节写入，长度按 `offsetof + 1 + 名字长` 计算——长度少算一个字节都找不到。设计差异已声明：rc 里的 `0666` 权限字段暂不生效（抽象地址没有文件节点可 chmod），切到 `/dev/socket/` 路径形态后它才有意义——这正是真 init 用路径名的第二个理由：权限与 SELinux 标签都长在节点上。

## 反过来会怎样

- 抽象名超长（>108-2 字节）：bind 报 EINVAL——`sun_path` 只有 108 字节，名字长度写死在结构里。
- 路径名地址不 unlink 旧节点：bind 报 EADDRINUSE，服务永远起不来——AAOS 的 unlink-on-create 与 Reap 的 unlink-on-death 是一对清理。
- 长度参数传 `sizeof(sockaddr_un)` 发抽象地址：把尾部零字节也算进名字，对端注册的名字带尾巴，查不到——Mini 的 `addr_len` 精确计算就是在防这个。

## 自测

1. 两种地址形态在 bind 与「对端查找」上各走哪条路？
2. 抽象名什么时候消失？路径名节点呢？
3. AAOS 建路径名 socket 前为什么先 unlink？
4. Mini 的 `addr_len` 为什么是 `offsetof + 1 + 名字长`？多传会怎样？
5. 实验二里 ECONNREFUSED 说明内核在哪一步失败？

## 延伸

《Android分区与镜像》[第 11 章 11.12 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)和[第 11 章 11.14 节](../Android分区与镜像/04-开机与挂载篇/11-init第一阶段与逻辑分区挂载.md)解释了 /dev 的两种做法与 ueventd 的权限模型——路径名 socket 的权限背景。
