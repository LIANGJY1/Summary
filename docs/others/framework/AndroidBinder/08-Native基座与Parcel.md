# 08 Native 层如何组织一次事务？

`ProcessState` 管理进程与驱动的连接，`IPCThreadState` 负责当前线程的命令收发，`Parcel` 保存参数和对象位置。沿一次 `transact` 看三者如何配合。

![Native 层 libbinder 核心类体系与 Parcel 双区对象扁平化](images/08-native-binder-classes.png)

## 8.1 一个进程共用连接，多个线程如何各自收发？

假设线程甲正在等 AMS 回复，线程乙同时发起另一次查询。两者使用同一份驱动连接，但待发送命令和正在等待的回复各自独立。

| 对象 | 生命周期 | 保存什么 |
|---|---|---|
| `ProcessState` | 通常进程内一份 | 驱动 fd、接收区、按句柄查找的代理 |
| `IPCThreadState` | 每个参与 Binder 的线程一份 | 命令缓冲 `mOut`、`mIn` 和当前调用者身份 |
| `Parcel` | 随请求或回复使用 | 方法参数与特殊对象的偏移表 |

[ProcessState::getStrongProxyForHandle](/home/liang/Project/AAOS13/frameworks/native/libs/binder/ProcessState.cpp#L293) 尝试复用仍存活的代理。真正发起事务时，[BpBinder::transact](/home/liang/Project/AAOS13/frameworks/native/libs/binder/BpBinder.cpp#L275) 再取当前线程的 `IPCThreadState`。

## 8.2 谁知道业务方法，谁知道句柄？

```text
客户端  业务代理 BpInterface → BpBinder(handle) → 驱动
服务端  驱动 → BBinder::transact → 业务 Stub 的 onTransact
```

Native 接口层约定方法及参数。`IBinder` 提供统一的 `transact` 能力，远端对象用 `BpBinder` 表示，本地实现以 `BBinder` 为基础。换一个接口时，参数读写方式改变，驱动协议仍能复用。

## 8.3 Parcel 为什么要另存一张偏移表？

假设一个请求依次写入整数、回调 Binder 和字符串。驱动需要转换中间的回调对象，却不知道业务参数的布局。

```text
mData      [整数][flat_binder_object][字符串…]
                 ↑
mObjects   [这个对象在 mData 中的起始偏移]
```

1. [flattenBinder](/home/liang/Project/AAOS13/frameworks/native/libs/binder/Parcel.cpp#L180) 把本地对象编码为 `BINDER_TYPE_BINDER`，把已有的远端代理编码为 `BINDER_TYPE_HANDLE`。对象记录在数据区，位置记入偏移表。
2. [驱动](/home/liang/Project/AAOS13_kernel/common/drivers/android/binder.c#L3231) 根据偏移定位并校验对象，按接收方视角转换引用。普通整数即便恰好等于某个句柄，也不会被当成引用。
3. [unflattenBinder](/home/liang/Project/AAOS13/frameworks/native/libs/binder/Parcel.cpp#L260) 读取转换后的类型，恢复本地对象或按接收方句柄取得代理。

这也解释了为什么回调可以跨进程。接收方拿到了能反向调用的引用，发送方仍持有回调实现。

## 8.4 一次同步 transact 在哪里等待？

| 调用点 | 当前线程做什么 |
|---|---|
| [transact](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L706) | 选择同步或单向模式，准备发送请求 |
| [writeTransactionData](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L1104) | 把 `BC_TRANSACTION` 和事务描述写入 `mOut`，描述中引用 Parcel 的地址和长度 |
| [waitForResponse](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L897) | 循环调用 `talkWithDriver`，按收到的命令决定继续等待、处理工作或返回 |
| [talkWithDriver](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L997) | 通过 `ioctl` 提交待发命令，按需读取新命令到 `mIn` |

**命令缓冲和事务接收区分工不同。** `mIn` 里读到的是命令和描述。收到 `BR_TRANSACTION` 时，[executeCommand](/home/liang/Project/AAOS13/frameworks/native/libs/binder/IPCThreadState.cpp#L1244) 通过 `ipcSetDataReference` 让 Parcel 引用已映射的数据，并登记释放回调。

同步调用收到 `BR_TRANSACTION_COMPLETE` 仍要等待 `BR_REPLY`。等待中也可能收到嵌套请求，当前线程可以临时转为服务端，处理完再继续等待。

---

← [07-ServiceManager启动](07-ServiceManager启动.md) · [系列目录](README.md) · [09-Java与JNI映射](09-Java与JNI映射.md) →
