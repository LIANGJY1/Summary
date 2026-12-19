# 倒车影像

> 从 CarEvsService 的触发时机分析倒车画面延迟。服务实现按题中对应平台版本理解。

**Q1: [learning] 挂 R 后倒车影像出得慢甚至黑屏——CarEvsService 的触发链有哪两条？延迟差在哪？**

既有 CarEvsService 实现有两种触发链：`EVS_SERVICE_REQUEST` 属性可直接通知 EVS 服务，另一种是通过 `GEAR_SELECTION==REVERSE` 变化间接触发。后者还经过 CarPropertyService、状态机、EvsActivity 和显示链路。路径差异会影响调度环节，但不能仅凭路径长度断定端到端时延。

这是使用 CarEvsService/EVS 的既有实现路径。AOSP 当前已给出迁移到 Camera2 的指导，并计划弃用 EVS 摄像头 API 与 CarEvsService。新平台应先查目标分支是否仍启用该可选服务，不能把下面的状态机当作所有 AAOS 倒车影像的必经路径。

1. **状态机**：UNAVAILABLE → INACTIVE → REQUESTED → ACTIVE。客户端拿到 REQUESTED 后必须在限时内发起视频流，超时回到 INACTIVE。
2. **触发选择**：目标分支启用 `EVS_SERVICE_REQUEST` 时核对它与挡位订阅的选择逻辑。传统挡位链可能根据时间戳丢弃过期事件。比较速度应实测从挂 R 信号到首帧的完整时长。
3. **停帧根因**：EVS 帧必须逐帧归还（doneWithFrame），buffer 不归还是丢帧/停帧的常见原因。
4. **诊断**：`logcat -s CAR.EVS` 中 `-s` 用于只显示 CAR.EVS 标签的日志，将其时间戳与 VHAL 事件对齐以测量“挂 R 到首帧”的时长。`dumpsys car_service --services CarEvsService` 中 `--services` 将输出限制到指定的 CarService 服务，可检查 CarEvsService 状态机停留位置。
