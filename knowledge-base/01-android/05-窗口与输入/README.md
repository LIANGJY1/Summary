# 窗口与输入

4 篇、18 章、290 题。先确定窗口属于哪块屏，再跟踪触摸、按键、旋钮和文字输入最终交给谁。

[从第一章开始](01-WMS/01-Window层级.md) · [章节目录](#章节目录) · [全书目录](../README.md)

## 本卷结构

| 篇 | 章 | 题数 | 索引 |
|---|---:|---:|---|
| [第 1 篇　WMS](01-WMS/README.md) | 1–5 | 84 | [逐题目录](01-WMS/README.md#逐题目录) |
| [第 2 篇　WM-Shell](02-WM-Shell/README.md) | 6 | 6 | [逐题目录](02-WM-Shell/README.md#逐题目录) |
| [第 3 篇　Input](03-Input/README.md) | 7–17 | 192 | [逐题目录](03-Input/README.md#逐题目录) |
| [第 4 篇　IME](04-IME/README.md) | 18 | 8 | [逐题目录](04-IME/README.md#逐题目录) |

## 章节目录

### [第 1 篇　WMS](01-WMS/README.md)

- [第 1 章　Window层级](01-WMS/01-Window层级.md)（30 题）
- [第 2 章　WMS布局](01-WMS/02-WMS布局.md)（27 题）
- [第 3 章　多窗口与快照](01-WMS/03-多窗口与快照.md)（18 题）
- [第 4 章　系统窗口设计](01-WMS/04-系统窗口设计.md)（4 题）
- [第 5 章　锁屏窗口](01-WMS/05-锁屏窗口.md)（5 题）

### [第 2 篇　WM-Shell](02-WM-Shell/README.md)

- [第 6 章　WM-Shell](02-WM-Shell/01-WM-Shell.md)（6 题）

### [第 3 篇　Input](03-Input/README.md)

- [第 7 章　输入链路](03-Input/01-输入链路.md)（9 题）
- [第 8 章　输入设备](03-Input/02-输入设备.md)（19 题）
- [第 9 章　Linux输入](03-Input/03-Linux输入.md)（25 题）
- [第 10 章　InputReader](03-Input/04-InputReader.md)（14 题）
- [第 11 章　InputDispatcher](03-Input/05-InputDispatcher.md)（24 题）
- [第 12 章　窗口与焦点](03-Input/06-窗口与焦点.md)（15 题）
- [第 13 章　应用事件分发](03-Input/07-应用事件分发.md)（26 题）
- [第 14 章　手势与返回](03-Input/08-手势与返回.md)（15 题）
- [第 15 章　按键映射](03-Input/09-按键映射.md)（21 题）
- [第 16 章　车机按键与旋钮](03-Input/10-车机按键与旋钮.md)（13 题）
- [第 17 章　输入延迟](03-Input/11-输入延迟.md)（11 题）

### [第 4 篇　IME](04-IME/README.md)

- [第 18 章　输入法](04-IME/01-输入法.md)（8 题）

## 卷末练习

[副屏提示遮挡下方按钮](01-WMS/04-系统窗口设计.md)

- **面试追问**：分别解释显示归属、按键焦点和触摸命中。
- **工作验证**：对照窗口边界、可触区域和实际按下事件的目标。
