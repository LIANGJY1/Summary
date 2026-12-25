# Binder ioctl 与通信协议

**Q1: [learning] BINDER_WRITE_READ 为什么同时提供读写缓冲区？**

一次 ioctl 可以提交命令并读取驱动返回的工作，减少用户态和内核态切换。一次调用不保证收到所提交事务的最终回复。

1. **写侧**。write_buffer 指向命令和参数流，例如 BC_TRANSACTION 或 BC_REPLY。write_size 指明待提交字节数，write_consumed 记录实际消费量。
2. **读侧**。read_buffer 接收 BR_TRANSACTION、BR_REPLY 等命令及参数。read_size 是容量，read_consumed 表示实际返回量。业务数据还可通过接收映射访问。
3. **等待**。任一侧长度可为零。同步请求可能先收到提交完成通知，随后还需继续读取，甚至先处理嵌套回调。

依据：Android 13 的 frameworks/native/libs/binder/IPCThreadState.cpp 中 talkWithDriver、waitForResponse，驱动 binder_ioctl_write_read。

**Q2: [learning] Binder 用户空间与内核空间的三层通信数据协议是什么？**

以 ioctl 的 BINDER_WRITE_READ 为例，用户态提交命令并读取驱动返回的命令。数据分为收发容器、事务描述和业务载荷三层。

1. **binder_write_read**：ioctl 参数包含读写缓冲区地址、大小和已消费长度。读写任一侧可为空。
2. **命令与事务描述**：命令流包含 BC_TRANSACTION、BC_REPLY 等命令，事务命令携带 binder_transaction_data。它描述目标、code、flags 和数据地址等。
3. **Parcel 载荷**：业务参数或返回值编码在数据缓冲区中。对象偏移表标出 Binder 引用等特殊对象的位置，供驱动转换。

```text
ioctl → binder_write_read → 命令 + binder_transaction_data
                              → 数据缓冲区与对象偏移表
```

驱动向用户态返回 BR_TRANSACTION、BR_REPLY 等命令。事务结构通过地址引用载荷，具体字段见 Binder UAPI。

依据：Linux include/uapi/linux/android/binder.h、AOSP libbinder 的 IPCThreadState。
