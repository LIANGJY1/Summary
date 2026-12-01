# Codex 本地会话存储与保留方案

调研日期：2026-12-01。测量环境为 Linux 上的 Codex Desktop，附带 CLI 版本为 `0.169.0-alpha.11.1`。容量来自本地只读盘点，单位以 `du` 的磁盘占用为准，运行中的会话会让数字变化。

## 本机现状

| 路径 | 占用 | 处理顺序 |
|---|---:|---|
| `~/.codex/sessions/` | 约 450 MiB | 优先保留正在使用的会话 |
| `~/.codex/archived_sessions/` | 约 618 MiB | 优先核对最大的归档会话 |
| `~/.codex/visualizations/` | 约 1.1 GiB | 单独检查哪些产物仍有价值 |
| `~/.codex/` 总计 | 约 3.1 GiB | 还包含数据库、插件和其他数据 |

根分区显示使用率 99%，可用约 19 GiB。两个会话目录合计约 1.04 GiB，且已同时存在普通 JSONL 和 zstd 压缩文件。盘点中最大的归档文件约 141 MiB。若目标是缓解分区压力，回收整个会话存储的理论上限也只有约 1 GiB，实际应按保留政策回收更少。可同时用 `du -xhd1 /home/liang` 检查同分区上更大的目录。

## 作出保留决策前要知道的产品行为

- **归档与续聊。** 本地会话由 rollout 历史与 SQLite 元数据等共同支撑。归档会移动会话日志，并尝试归档派生子会话，适合整理列表。两个目录在同一分区，移动本身几乎没有空间收益。恢复归档会话使用 Codex 的取消归档入口。 [App Server 会话接口](https://learn.chatgpt.com/docs/app-server#threads) · [本地线程存储实现](https://github.com/openai/codex/blob/main/codex-rs/thread-store/README.md)
- **永久删除。** 当前本机 `codex delete --help` 确认支持按名称或 UUID 删除。官方接口会删除目标会话及其派生子会话的 rollout 与相关元数据。处理前核对整个会话树是否可丢弃，按 UUID 逐条确认。直接移动或清除 JSONL 可能使索引和文件位置不一致。 [App Server 删除接口](https://learn.chatgpt.com/docs/app-server#threads) · [上游索引不一致报告](https://github.com/openai/codex/issues/31074)
- **压缩与输入历史。** 本机 `codex features list` 把 `local_thread_store_compression` 列为开发中、默认关闭。上游提供对冷会话的实验性压缩，要求共享同一 Codex 目录的客户端均能读取压缩格式。实测磁盘已经有压缩文件，仅凭这个现象无法确定这些文件由哪个客户端或版本创建。配置 `history.max_bytes` 管的是 `history.jsonl`，会话目录需独立管理。 [压缩实现](https://github.com/openai/codex/blob/main/codex-rs/rollout/src/compression.rs) · [App Server 压缩说明](https://github.com/openai/codex/blob/main/codex-rs/app-server/README.md#local-rollout-compression) · [配置参考](https://learn.chatgpt.com/docs/config-file/config-reference)

## 社区实践与适用边界

公开案例属于用户实测，不能据此推断多数人如何管理会话。有人按项目归档已完成的会话，以保持列表整洁。也有人在高频使用截图、长会话或子代理后遇到明显膨胀，提出冷压缩、保留期限和磁盘预算。手动移动历史或按文件年龄删除的案例有空间收益，但也引入续聊、索引和派生历史依赖问题。个人长期使用更适合把空间盘点自动化，把删除决策留在 Codex 的支持入口。 [按项目归档的实测](https://github.com/openai/codex/issues/22991) · [会话增长案例](https://github.com/openai/codex/issues/34337) · [子代理开销案例](https://github.com/openai/codex/issues/34061)

## 推荐保留政策

1. **在线保留。** 保留进行中的任务和近期仍需续聊的会话，初始复查窗口设为 30 天。已完成但值得回看的任务在应用内归档。长期有价值的决策、提交和交接信息同时沉淀到项目文档或 Git。
2. **加密冷备。** 先退出 Desktop 并结束使用同一个 Codex 目录的 CLI、IDE 会话与后台进程，再把同一时间点的本地会话存储备份到另一块物理磁盘。可使用 restic 加密并做增量快照。对完整续聊恢复，同时保留活跃和归档目录、相关会话数据库与索引，以及依赖的共享历史和必要产物。优先从同一停机快照采集，安全保管备份密码。配置和认证凭据按需单独处理，恢复时使用独立测试目录与兼容客户端，核对重要会话能读、能续聊。仅保留单条文本时，可从快照恢复到临时目录供离线查阅。 [restic 快照与检查](https://restic.readthedocs.io/en/stable/045_working_with_repos.html) · [restic 恢复指南](https://restic.readthedocs.io/en/stable/050_restore.html)
3. **显式回收。** 每月先看最大的归档会话。超过 90 天且已完成、无继续价值的会话进入人工候选。确认冷备可恢复后，用 `codex delete <会话 UUID>` 逐条处理，无须使用 `--force`。保留与删除按会话及派生树判断，文件 mtime 只用于盘点。备份库可先按最近 4 周、近 6 个月保留快照，调整前用 `forget --dry-run` 看范围。快照到期回收由 restic 的 `forget` 与 `prune` 完成，并定期运行 `check` 和抽样恢复。 [restic 保留与回收](https://restic.readthedocs.io/en/stable/060_forget.html)
4. **减少新增。** 一次性且无需续聊的脚本任务用 `codex exec --ephemeral`。同一项目按交付里程碑结束长会话，在项目留简短交接与验证记录，再开新会话。控制大段工具输出和截图采集数量。 [Codex 非交互模式](https://learn.chatgpt.com/docs/non-interactive-mode) · [增长案例](https://github.com/openai/codex/issues/34337)

初始提醒阈值可设为会话两目录合计超过 2 GiB，或根分区可用空间低于 50 GiB。这两个值用于提醒检查，当前本机已触发分区提醒。每周只读盘点，每月人工确认。报告中的保留窗口和预算是建议值，未修改本地配置、会话或备份状态。

冷备验收时确认目标确实挂载在另一块盘上。备份退出码为 0 后记录快照 ID，用 `restic ls <快照 ID>` 核对范围。按该 ID 执行 `restic restore <快照 ID> --target <空目录> --verify`，再做一次 Codex 层面的续聊测试。退出码为 3 的备份可能留下不完整的快照。常规 `restic check` 检查仓库结构，需要校验全部备份数据时使用 `check --read-data`。 [备份退出码](https://restic.readthedocs.io/en/stable/040_backup.html#exit-status-codes) · [完整性检查](https://restic.readthedocs.io/en/stable/045_working_with_repos.html#checking-integrity-and-consistency)
