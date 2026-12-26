# Summary — 个人技术笔记库

以 Android 系统/车载开发为主的技术学习笔记、项目资料与自用工具。

## Android 与整车开发

- [Android 系统架构](knowledge-base/01-android/01-系统架构/README.md) · [AAOS 车载开发](knowledge-base/01-android/07-AAOS/README.md)
- [Binder 题库](knowledge-base/01-android/01-系统架构/06-Binder/README.md)（15 册、475 题）。以 Android 13 和 Linux 5.15 为主，从[一次跨进程调用](knowledge-base/01-android/01-系统架构/06-Binder/README.md#用一次调用串起整条链路)入门，或按[《学穿 Binder》原文与配图](knowledge-base/01-android/01-系统架构/06-Binder/README.md#学穿-binder-逐篇索引)逐篇复习。
- [Binder 整车场景](knowledge-base/01-android/01-系统架构/06-Binder/README.md#整车场景)涵盖车控超时、VHAL 回调、跨用户鉴权、休眠唤醒和开机卡顿。

## 目录结构

| 目录 | 内容 |
| --- | --- |
| [knowledge-base/](knowledge-base/README.md) | 按知识域查阅题库与学习资料，归档时参考[知识路由](knowledge-base/ROUTING.md) |
| `research/` | 技术调研与专题对照资料，包括 [Android Agent Harness](research/android-agent-harness/AOHP原型评估.md) 原型评估 |
| `ai/` | AI 工具与工作流：OpenCode 使用手册、Agent/Harness、skills 管理器、车载 K 歌 SRS 工作流总结 |
| `project/` | 项目资料：`hc/`（车机 CloudOS/SDK 分析、问题解析流程框架）、`yadi/`（桌宠需求与设计）、`WMS Viewer/`（窗口树可视化工具）、`honda27m-appstore-tools/`（Honda 27M AppStore UI 走查工具链） |
| `tools/` | 自用工具：`launcher_tool/`（ADB 脚本启动器 + 飞书签到）、`uicheck/`（UI 检查服务） |
| `skills/` | Agent skills 备份镜像（与 `~/.agents/skills` 保持一致） |
| `trading/` | 个人交易体系与复盘（以 `交易体系框架.md` 为第一可信文档） |

## 根目录文件

- `juejin-articles-index.md` — 掘金博客文章总索引（106 篇）

## 约定

- 编译产物（`__pycache__/`、`*.pyc`、`a.out` 等）与 AI 工具本地状态（`.qoder/`、`.sisyphus/`）不入库，见 `.gitignore`。
