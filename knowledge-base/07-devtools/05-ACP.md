# ACP（Agent Client Protocol）

> 学习资料。说明 ACP 如何连接代码编辑器与编码代理，以及它和 LSP、MCP 的分工。

**Q1: [learning] ACP（Agent Client Protocol）是什么，客户端与代理如何通过它协作？**

ACP 是编辑器等客户端与编码代理之间的开放协议。它用 JSON-RPC 2.0 定义请求、响应和通知，使客户端能创建代理会话、展示执行进度并控制代理访问编辑器资源；Zed 于 2025 年 8 月与 Google 合作发布 ACP，并将 Gemini CLI 作为首个参考实现。

一次典型交互按以下顺序进行：

1. **初始化：**客户端发送 `initialize`，声明支持的协议主版本和能力；代理返回双方可用的版本及能力。协议 v1 规定缺省能力视为不支持，新增非破坏性功能通过能力协商提供。当前官方文档将 v1 标为 Latest、v2 标为 Preview。
2. **建立会话：**客户端用 `session/new` 新建会话；仅当代理声明支持恢复会话时，客户端才能用 `session/load` 加载已有会话。
3. **发送提示并接收进度：**客户端发送 `session/prompt`；代理通过 `session/update` 通知回报文本、工具调用或计划等更新，回合结束时响应提示请求并给出停止原因。客户端可用 `session/cancel` 请求取消。
4. **访问客户端资源：**客户端按能力提供文件系统或终端方法。代理需要用户授权时可调用 `session/request_permission`；具体可用方法由能力协商决定。

ACP v1 当前定义的标准传输是 stdio：客户端启动代理子进程，通过标准输入输出交换逐行 JSON-RPC 消息。基于 Streamable HTTP 的远程传输仍在规范制定中；实现可以支持自定义传输，但需保留 ACP 消息和生命周期语义。

与相邻协议的分工如下：

- LSP → 编辑器与语言服务器之间，提供补全、诊断和跳转等语言功能。
- MCP → 代理与工具、资源和提示之间；ACP 可复用 MCP 的内容块表示，但两者解决不同连接问题。
- ACP → 客户端与编码代理之间，定义交互会话、状态更新和权限请求。

因此，ACP 与 MCP 通常配合使用：客户端通过 ACP 驱动代理，代理可以通过 MCP 接入工具；LSP 同时为编辑器提供语言服务。ACP 不规定代理内部如何调用模型或组织上下文。

依据：Agent Client Protocol v1 文档（Overview、Initialization、Transports、ACP and other protocols）；Zed，Bring Your Own Agent to Zed（2025-08-27）。
