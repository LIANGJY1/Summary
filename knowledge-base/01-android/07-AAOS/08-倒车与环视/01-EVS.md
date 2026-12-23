# 倒车影像

**Q1: [learning] AAOS 13 如何选择倒车影像的触发信号？**

CarEvsService 优先监听 EVS_SERVICE_REQUEST。属性不支持或监听注册失败时，才尝试订阅 GEAR_SELECTION。两条路径通常不会同时生效。

1. **专用请求**。EvsHalService 支持专用属性且监听注册成功后，服务关闭挡位监听，由请求事件指示是否启动对应视图。
2. **挡位回退**。服务通过 CarPropertyService 确认挡位属性可用，再监听倒挡变化。若挡位也不可用，初始化会停止，不能继续等待挡位事件。

依据为 AAOS 13 CarEvsService.init()。采用 Camera2 的产品还需确认倒挡监听与拉起界面的职责是否已移交 OEM 应用，参见 AOSP《Migrate to Camera2》。

**Q2: [learning] 挂倒挡后黑屏，如何判断延迟发生在哪一段？**

按同一时间基准对齐倒挡事件、服务请求、客户端开流和首帧呈现。服务已开始推流，只能证明上游在工作。

1. **没有请求**。核对 VHAL 事件与服务实际订阅的属性。用 `logcat -s CAR.EVS` 筛选服务日志，检查对应事件是否到达。
2. **停在 REQUESTED**。用 `dumpsys car_service --services CarEvsService` 查看服务状态。AAOS 13 的开流等待为 3 秒。到期后若仍需启动界面，服务可再次请求。否则仍处于 REQUESTED 才转回 INACTIVE。
3. **已进入 ACTIVE**。分别检查客户端收帧、提交缓冲和显示呈现。若首帧后停住，核对每帧是否调用 doneWithFrame 归还缓冲，避免耗尽可用缓冲区。

依据为 AAOS 13 CarEvsService 的 STREAM_START_REQUEST_TIMEOUT_MS 和 handleActivityRequestTimeout()。3 秒是等待开流响应的时间，不能用作倒车首帧延迟指标。
