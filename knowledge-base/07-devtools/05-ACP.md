# ACP（Agent Client Protocol）

> 学习资料。讨论编辑器与编码代理之间的标准化协议 ACP：定位与 LSP/MCP 的分工、JSON-RPC 通信模型、初始化与回合流程、能力协商，以及生态现状。事实依据为 agentclientprotocol.com 官方文档与 Zed 官方博客（2025-08-27 公告），协议稳定版 v1。

**Q1: [learning] ACP（Agent Client Protocol）是什么？**

ACP 是标准化"代码编辑器/IDE 与编码代理（coding agent）之间通信"的开放协议，由 Zed 团队于 2025 年 8 月发起，Gemini CLI 是首个参考实现。它要解决的问题与 LSP（Language Server Protocol）同构：没有协议时，每个编辑器与每个代理都要单独做集成，代理只能进入部分编辑器，用户选定代理就被锁定在它的接口上；有了 ACP，一个代理实现可以在任何兼容编辑器中使用，一个编辑器可以接入整个兼容代理池。定位类比：LSP 之于语言服务器，ACP 之于编码代理。

通信模型与关键机制：

1. **传输**：本地代理作为编辑器的子进程运行，走 JSON-RPC 2.0 over stdio；远程代理走 HTTP 或 WebSocket（官方文档注明远程支持仍在完善中）。消息分两类——方法（请求/响应，期待 result 或 error）与通知（单向，不期待响应）。
2. **版本协商**：客户端第一条调用是 initialize，携带自己支持的最新 protocolVersion（单个整数，只在破坏性变更时递增，当前稳定版为 1）。代理支持该版本就原样返回，否则返回自己支持的最新版本；客户端无法接受时断开连接并告知用户。
3. **能力协商**：可选功能全部通过 capabilities 声明，未声明即视为不支持。例如会话恢复需要 loadSession 能力，文件读写需要 fs.readTextFile/fs.writeTextFile 能力。新增功能走能力扩展而不是升版本号。
4. **会话与回合**：session/new 建立新会话（或 session/load 恢复旧会话）；每轮对话客户端发 session/prompt，代理以 session/update 通知流式回报消息块、工具调用、计划等进展，期间可反向调用客户端的文件、终端方法，最终在 session/prompt 的响应中给出 stop reason 结束回合。客户端可用 session/cancel 通知中断。
5. **权限与客户端资源**：代理执行工具前可通过 session/request_permission 请求用户授权；文件方法（fs/read_text_file、fs/write_text_file）和终端方法（terminal/create、terminal/output、terminal/wait_for_exit、terminal/kill、terminal/release）由客户端实现，让代理复用编辑器的环境与权限边界。

与相邻协议的分工：

- **LSP** → 编辑器与语言服务器之间，提供补全、诊断、跳转等语言能力。
- **MCP** → 代理与外部工具/数据源之间，提供工具调用能力；ACP 复用 MCP 的 JSON 表示，另加编码专属类型（如 diff 展示）。
- **ACP** → 编辑器与代理之间，提供会话、流式输出、工具调用 UI、权限请求等交互能力。

三者互补而非竞争：一个典型链路是编辑器经 ACP 驱动代理，代理经 MCP 调用工具，编辑器同时经 LSP 获得语言服务。

生态现状（据官方文档 Agents/Clients 页）：代理侧包括 Gemini CLI、Claude Agent（经 Zed 的 SDK 适配器）、Codex CLI（经适配器）、Goose、OpenCode、Qwen Code、Kimi CLI、GitHub Copilot（公开预览）等；编辑器侧包括 Zed、Neovim（CodeCompanion 等插件）、Emacs（agent-shell.el）、JetBrains AI Assistant、VS Code（多个扩展）、marimo 笔记本等。官方提供 Kotlin、Java、Python、Rust、TypeScript SDK，协议以 Apache-2.0 开源。

判断边界：ACP 只管"编辑器怎样驱动和呈现代理"，不规定代理内部怎样调用模型、怎样组织上下文——那是代理自己的实现自由，也是它与 MCP 的分界。