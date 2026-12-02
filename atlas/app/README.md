# Atlas — AI 成长工作站（零模型 · 零网络）

> Linux 桌面应用，提供 Markdown 知识检索、同源题库、计划、Bug 跟踪和开发工具。产品需求见 [Atlas PRD](../PRD.md)。

## 快速开始

```bash
# 依赖：JDK 17+（构建与运行）
JAVA_HOME=$HOME/jdk/jdk-17 ~/10-tools/gradle-8.14.3/bin/gradle run      # 开发运行
JAVA_HOME=$HOME/jdk/jdk-17 ~/10-tools/gradle-8.14.3/bin/gradle packageReleaseDeb   # 产出 deb

# 一键更新（编译→测试→打包→安装本机）：./update.sh
# 自动优先检测 Android Studio JBR 和 ~/.jdks/jbr-*；需要指定时设置 ATLAS_JBR（必须含 XIM spotLocation 补丁）
# sudo 密码来源：环境变量 ATLAS_SUDO_PASS > ~/.atlas-sudo-pass > 交互式输入（均不写入仓库）
echo '你的sudo密码' > ~/.atlas-sudo-pass && chmod 600 ~/.atlas-sudo-pass
./update.sh
```

1. 启动后在向导里选择一个 markdown 目录（例如你的知识库）；
2. Atlas 会创建 `<库根>/atlas/` 协作目录并在**三档隐私边界**下建立全文索引（FTS5 trigram）；
3. 建议把 `<库根>/atlas/` 登记进你知识库的 AGENTS.md 知识地图。

## 功能

- **题库**默认打开上次选中的源文档。配置题目源文件或目录后，Atlas 读取其中的 `**Qn: 问题**` 与答案，支持搜索、新建、编辑、排序和状态标记。题目改动写回 Markdown 原文。
- **计划、Bug**分别保存任务清单和工单笔记，使用知识库内的 `atlas/plan.md`、`atlas/bugs.md`。
- **工具**按资料处理、设备调试、自动化与修复分组。点击工具打开详情，使用「返回工具」回到目录。
- **搜索**通过顶栏按钮或 `Ctrl+K` 打开，支持原文预览和复制上下文包。

外部工具可直接编辑同源题目 Markdown。旧版的题库和协作文件可继续用普通编辑器查阅。

## 与 PRD 的已知偏差（ADR 简记）

1. PRD NFR-6 写 SQLDelight，MVP 改用 **xerial sqlite-jdbc 直连**（省代码生成层，后续可换回）；
2. PRD 写 mikepenz markdown 渲染库，MVP 改用**内置轻量渲染器**（零依赖，支持标题/列表/引用/代码块/行内标记；复杂 GFM 用「系统编辑器打开」）；
3. PRD FR-A3 语义型检索为 P2（引入内置嵌入时启用），当前 FTS 关键词型达标即放行；
4. 打包运行时须显式声明 `modules("java.sql", "java.sql.rowset", "jdk.unsupported")`——sqlite-jdbc 反射加载驱动，CMP 的 jdeps 分析会漏掉 java.sql（漏配症状：安装版点"打开这个库"报 `java/sql/DriverManager`）。

## License

AGPL-3.0
