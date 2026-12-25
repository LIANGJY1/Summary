# AGENTS.md — Summary 个人知识库

本仓库维护 Android/车载开发相关的学习资料、可迁移经验、项目档案和工具。人读入口见 [README.md](README.md)；本文说明 agent 的查阅、写入和保护规则。本仓库知识内容生成与修订的写作规范唯一来源是 [`knowledge-base/WRITING-GUIDE.md`](knowledge-base/WRITING-GUIDE.md)；其他文档可以定义主题边界、路由、术语和事实索引，不维护独立写作规则。

## 知识地图

| 路径 | 用途与查阅入口 | 写入规则 |
|---|---|---|
| `knowledge-base/` | 跨会话知识入口。检索先读 `ROUTING.md` | 内容生成和修订完整遵守 `WRITING-GUIDE.md`。写入路由按主题内核与 `ROUTING.md` 处理 |
| `knowledge-base/01-android/`、`02-os/`、`03-network/`、`04-language/`、`05-design/`、`06-testing/`、`07-devtools/`、`08-项目经验/` | 学习资料目录（Q&A 或语言散文）；查阅前先读对应 README | 遵守目录边界和 `WRITING-GUIDE.md`；可迁移结论按 `ROUTING.md` 归档 |
| `knowledge-base/01-android/` | Android 与车载平台机制、实现和实践 | Android 实现归此；通用操作系统和网络协议分别归 `knowledge-base/02-os/`、`knowledge-base/03-network/` |
| `knowledge-base/01-android/04-应用框架/07-应用库/` | Android 应用侧常用库与组件，如 Glide、RecyclerView | 库与组件机制按主题分别记录；性能分析和优化内容归 `01-android/08-性能与诊断/`；遵守 `knowledge-base/WRITING-GUIDE.md` |
| `knowledge-base/02-os/`、`03-network/`、`04-language/` | 通用操作系统、网络协议、编程语言知识 | 按各目录 README 与 `WRITING-GUIDE.md` 维护；平台专属实现归 `knowledge-base/01-android/` |
| `knowledge-base/02-os/06-Linux内核/`、`08-输入输出管理/` | Linux 系统与内核数据结构归前者，设备驱动与中断归后者 | Android 设备接入归 `knowledge-base/01-android/01-系统架构/02-内核与驱动/` |
| `knowledge-base/06-testing/`、`07-devtools/` | 测试基础、策略、用例、自动化，以及 Git 等通用开发工具 | 按目录 README 组织；Android 测试机制归 `knowledge-base/01-android/`，项目治理经验归 `knowledge-base/08-项目经验/` |
| `knowledge-base/08-项目经验/` | 跨项目非技术经验：阶段定位、质量投入、度量、流程和协作，Q 序列供 atlas 直读 | 技术根因归 `knowledge-base/01-android/` 等主题目录。项目事实归 `project/project-architecture/` 或对应项目目录。单次事件归 `issue/`。项目名按“某车机项目”惯例脱敏 |
| `knowledge-base/09-安全/` | 平台无关的密码学与安全：《图解密码技术》原语与组合协议 | 遵守 `WRITING-GUIDE.md`；Android 实现归 `01-android/`，TLS 网络行为归 `03-network/`，操作系统访问控制归 `02-os/07-保护与安全/` |
| `knowledge-base/10-数据结构与算法/` | 平台与语言无关的复杂度、线性结构、哈希表、树与红黑树、堆图及经典算法 | 遵守 `WRITING-GUIDE.md`；Linux 内核容器归 `02-os/06-Linux内核/`，语言标准库归 `04-language/`，Android/Binder 应用归 `01-android/` |
| `knowledge-base/atlas/` | Atlas 配置协作目录，内容不入索引 | `config/settings.properties` 可手动修改并重启生效；本机配置和 PIN 位于 `~/.local/share/atlas/`；不得写入凭据 |
| `knowledge-base/03-network/` | 平台无关的分层、DNS、TLS、TCP、NAT 等网络知识 | 车载网络与车云通信归 `01-android/07-AAOS/05-车载网络/`，Android 通用网络归 `01-android/03-系统服务/09-网络/` |
| `project/project-architecture/` | 带 commit 锚点的项目架构解码 | 解读前阅读对应项目文档；使用 project-decoder 增量更新 |
| `issue/` | 问题复盘与交接 | 排查前查找同类问题；解决后归档复盘 |
| `research/` | 仓库级通用主题调研归档，如 `skill-research/` | 新主题建立子目录并登记；Atlas 调研归 `atlas/research/` |
| `atlas/` | Atlas 产品项目；先读 `PRD.md`。产品调研在 `research/`，桌面端代码在 `app/`，Android 端在 `app-android/` | 需求与变更日志写入 `PRD.md`；代码按工程流程维护；共享代码的平台差异收敛到 `atlas.platform` |
| `skills/`、`tools/`、`ai/` | Skills 镜像、自用工具、AI 工具手册与工作流 | `tools/skills/` **禁止手改**；修改 `~/.agents/skills` 后同步镜像。其他内容遵守各自规则 |
| `excerpts/`、`juejin-articles-index.md` | 读书摘录、文章索引 | 索引由用户维护。`excerpts/` 遵守其 `CONTEXT.md` |
| `trading/` | 个人股票交易体系、复盘与记录；**`trading/交易体系框架.md` 为第一可信文档** | 规则与执行标准以 `trading/交易体系框架.md` 为唯一事实源；其余文档可能未同步校对，冲突时一律以框架为准 |
| `project/hc`、`yadi`、`WMS Viewer`、`honda27m-appstore-tools` | 项目资料、设计文档与工具链 | 按项目内规则维护 |
| `/home/liang/Project/MyProject/AAOS13_study` | AAOS 13 源码学习副本 | **允许修改**；不得将学习副本改动描述为量产项目成果 |
| `/home/liang/Project/MyProject/AndroidLibs` | Glide、Retrofit、AndroidX、Corretto 17 源码学习仓库 | **允许修改**。遵守其 `CONTEXT.md`。可迁移结论沉淀到 knowledge-base，架构解读写入 `project/project-architecture/` |
| `/home/liang/Project/Reachauto/YaDi/yadi_android`、`yadea_master` | Android/车载实际项目经验源 | **只读**；禁止修改源码、配置、构建脚本、生成物和提交历史。成果写回 Summary 或独立 Demo |

## 写入与保护规则

1. **按边界路由**：知识按 `knowledge-base/ROUTING.md` 分流。项目事实与架构解读写入 `project/project-architecture/` 或对应项目目录。skill 先改 `~/.agents/skills` 再同步。路由不明确时先确认，不猜测。
2. **保护文件**：不得修改 `tools/skills/`、`.gitignore` 排除的本地状态或生成物、`LICENSE`，以及明确标为只读的外部项目。
3. **脱敏**：不得写入密钥、凭据或内网地址原文；项目名称按目录惯例脱敏。
4. **单一事实源**：不复制子目录规则；需要细则时先读对应 `CONTEXT.md`、`ROUTING.md` 或 README。

## 常见工作路径

- **学习与源码研读**：查 `knowledge-base/` → 使用 source-annotator → 按路由沉淀结论。
- **写作**：查 `juejin-articles-index.md`，再从笔记和知识库整理素材。
- **排查与复盘**：先查 `knowledge-base/` 和 `issue/`；解决后沉淀复盘。
- **项目工作**：先查 `ai/` 与对应 `project/` 资料，再按项目规则维护代码和文档。

## 维护

新子库启用前先登记于本文件；目录职责变化时同步更新。保持本文少于 200 行，优先精简重复说明。
