# 28 从 cout 到 logcat

> 回答：真机日志谁收集、怎么归属、怎么读出来；Mini 现在到哪一步、差哪几步；「服务→socket→统一收集者」骨架的完整对照。
> 对照：学习记录 05 §1（sendto 版 logserv）、05 阶段剩余实装（logd 雏形）。
> 止步线：讲到「收集与读取的最小闭环」为止。LogBuffer 的裁剪策略、logcat 的过滤语法不讲。

## 一句话结论

真机日志链是五跳：应用调 `__android_log_write` → liblog 组包发往 logdw socket → logd 的 LogListener recvmsg 收下并凭内核凭据归属进程 → LogBuffer 环形存储 → logcat 经 logdr 读走。Mini 已打通前三跳的骨架（服务直连 socket 发、logserv 认领 fd），缺的是「独立收集者 + 凭据 + 环形存储 + 读口」。用六十行就能把缺的部分拼出一个能跑的雏形——本篇实验就是那个雏形。

## 类比

Mini 现状像「每个服务自己往公告栏贴纸条」（cout 直写 console）——能看，但乱、无归属。目标是「前台统一收信」（logd）：信封上盖着邮局章（内核凭据）知道是谁写的，登记造册（LogBuffer），想查的人按需调阅（logcat）。05 阶段剩下的实装就是雇这个前台。

## 机制分步

1. 应用侧：`__android_log_write(prio, tag, msg)` → `__android_log_buf_write` → `LogdWrite`。
2. liblog 按「android_log_header_t + 载荷」组包，sendto logdw。
3. logd 侧：init 交付的 logdw fd + SO_PASSCRED，recvmsg 收包、验凭据。
4. LogBuffer 按 logId 存环形队列（大小上限，满了裁最旧）。
5. logcat 连 logdr（seqpacket），按命令拉取/跟踪。
6. logd 自己的日志写 /dev/kmsg——收集者自己不走收集。

## 源码作证

应用侧入口与转发：

```cpp
int __android_log_write(int prio, const char* tag, const char* msg) {
  return __android_log_buf_write(LOG_ID_MAIN, prio, tag, msg);
}
```

`A:system/logging/liblog/logger_write.cpp`:293-295。

写入路径的起点（组包在后面几十行，止于函数头）：

```cpp
int LogdWrite(log_id_t logId, struct timespec* ts, struct iovec* vec, size_t nr) {
  ssize_t ret;
  static const unsigned headerLength = 1;
  struct iovec newVec[nr + headerLength];
  android_log_header_t header;
  size_t i, payloadSize;
```

`A:system/logging/liblog/logd_writer.cpp`:119-124。

logd 侧的归属与入库（27 篇已引 recvmsg 部分，这里是入库那一跳）：

```cpp
    logbuf_->Log(logId, header->realtime, cred->uid, cred->pid, header->tid, msg,
                 ((size_t)n <= UINT16_MAX) ? (uint16_t)n : UINT16_MAX);
}
```

`A:system/logging/logd/LogListener.cpp`:121-123。

## 对照你做过的实验

六十行 mini logd + 两个并发发送方：

```bash
cd /tmp/article_exp/exp28
./minilogd > logd.out 2>&1 &
sleep 0.3
./sender quickdie 2 &
./sender logserv 4 &
sleep 2; cat logd.out
```

```text
[logd] 就绪, 等服务写日志...
[logd 收到] "quickdie: tick 1, pid=249674"
[logd 收到] "logserv: tick 1, pid=249675"
[logd 收到] "quickdie: tick 2, pid=249674"
[logd 收到] "logserv: tick 2, pid=249675"
[logd 收到] "logserv: tick 3, pid=249675"
[logd 收到] "logserv: tick 4, pid=249675"
```

三个观察对应真 logd 的三个设计决定：

1. **交错但完整**：两个发送方的行互相穿插，但没有一行被劈开——dgram 保留边界（25 篇），单条 sendto 是原子单位。这就是「写口用 dgram」的又一实证。
2. **顺序即到达序**：logd 收到什么打印什么——真 LogBuffer 用时间戳排序，雏形用到达序，差异在「多个写者、一个读者」时的展示层。
3. **统一收集者**：发送方互相不知道对方存在——解耦就是目的本身。

## 对照 Mini 的差距清单

| 环节 | 真 logd | Mini 现状 | 05 阶段剩余实装 |
| --- | --- | --- | --- |
| 应用侧入口 | liblog 组包 | logserv 直发字符串 | logserv 改 recvfrom 前先做发送侧 |
| 交付 | init 交付 + ANDROID_SOCKET_logdw | 已完成（05 记录 §3） | — |
| 凭据 | SO_PASSCRED + SCM_CREDENTIALS | 未开 | 建议作为第二个小步 |
| 收集者 | 独立 logd 进程 + LogBuffer | 无（logserv 兼任雏形） | 新建 logd.cpp |
| 读口 | logdr (seqpacket) + logcat | 无 | 可选终点 |

「服务→socket→统一收集者」的骨架 Mini 已具备（05 记录 §3 的交付链）；剩余实装是把收集者从「验证用的 logserv」升级成「专职 logd」。

## 反过来会怎样

- 不建独立收集者，服务直接写 console：日志交错且无归属——本篇实验去掉 logd 就是这个形态（05 记录 §4 的「logserv 直连 cout 也可，改 socket 是设计选择」）。
- 收集者不验凭据：任何进程可冒充他人写日志——logd 的 cred 检查（`LogListener.cpp:87-91`）是日志可信度的根。
- 收集者死了：socket 地址消失，所有服务 sendto 报 ECONNREFUSED——liblog 的处理是降级直写 /dev/kmsg；Mini 的 logserv 会安静丢日志，这是 05 阶段实装时要补的错误路径。

## 自测

1. 真机日志五跳是什么？Mini 已通哪几跳？
2. 实验输出里「交错但完整」对应哪种 socket 特性？
3. logd 自己的日志写到哪里？为什么收集者不走收集？
4. Mini 差距表里哪一项的缺失最影响「日志可信度」？
5. 收集者死了会发生什么？liblog 怎么降级？

## 延伸

AAOS 的 logd 全貌（含 logd.auditctl、reinit）在 `system/logging/logd/`；《Android分区与镜像》[第 14 章 14.10 节](../Android分区与镜像/05-应用与数据篇/14-预置应用包扫描.md)讲 zygote/SystemServer，[第 18 章 18.3.2 节](../Android分区与镜像/06-实践与附录/01-端到端验证手册.md)展示启动期的 boot_progress 事件时间线。
