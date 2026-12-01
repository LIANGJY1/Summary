# zcode 接入阿里百炼 Token Plan

> 整理日期：2026-12-01（基于 ZCode Desktop 3.17.2 / revision 43 实测）
> 适用场景：在 ZCode 中通过百炼 Token Plan（sk-sp 专属 key）接入千问及第三方模型

## 一、背景与鉴权

- Token Plan 是阿里云百炼的订阅套餐（[个人版](https://help.aliyun.com/zh/model-studio/token-plan-personal-overview) / [团队版](https://help.aliyun.com/zh/model-studio/token-plan-team-overview)），提供**专属 API Key**（`sk-sp-` 开头）和**专属 Base URL**。
- `sk-sp-` key **只在 token-plan 网关有效**。ZCode 内置的「阿里云百炼」模板默认指向 dashscope 直连地址（`https://dashscope.aliyuncs.com/apps/anthropic`），直连会返回 `403 invalid api-key`，必须覆盖 baseUrl。
- 计费按 **Credits** 计量（非裸 token），服务端按各模型固定系数折算扣减，ZCode 侧无需处理计费。

## 二、接口全称（本机实际生效端点）

网关主机：`https://token-plan.cn-beijing.maas.aliyuncs.com`（仅华北2·北京）

| 用途 | 接口全称 | 认证方式 |
|---|---|---|
| 模型目录 | `GET https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/models` | `Authorization: Bearer sk-sp-xxx` |
| 对话（OpenAI 格式） | `POST .../compatible-mode/v1/chat/completions` | 同上 |
| 对话（Anthropic 格式） | `POST .../apps/anthropic/v1/messages` | `x-api-key: sk-sp-xxx` + `anthropic-version: 2023-06-01` |

- `GET /models` 返回当前 key 可用的全部模型目录（含图片/音视频生成类），是接入新模型的权威来源。
- Anthropic 端点不实现 `/v1/models`（404），列模型只能走 OpenAI 端点。
- 两种格式端点接受同一个 key，行为一致性已实测。

## 三、ZCode 配置分层

```
/opt/ZCode/resources/config/provider/zcode-builtin.json   ← 模板层（随应用分发，勿改）
    ├── templateRules       provider 模板（默认 baseUrl、API 格式、builtinModelIds）
    ├── modelRules          按正则匹配模型 ID 提供能力元数据（读图/上下文窗口/思考档位）
    └── templateModelRules  模型默认开关
                    ↓ 叠加覆盖（生效优先级：用户层 > 模板层）
~/.zcode/v2/provider_config.json                          ← 用户层（接入改造对象）
    ├── providerRules[].config.api.baseUrl        → 覆盖为 token-plan 网关
    ├── personalModelIds + modelOrder             → 手动新增的模型及排序
    └── modelConfigRules.manualProviderModelRules → 每模型规则（enabled/能力/思考参数）
```

生效开关优先级：`manualProviderModelRules` > `templateModelRules`（builtin）> 模板默认。

## 四、用户层配置要点

### 1. Provider 双实例

| Provider | templateId | API 格式 | baseUrl 覆盖 |
|---|---|---|---|
| Alibaba Cloud (China) | `qwen-alibaba-model-studio-cn` | `anthropic-messages` | `.../apps/anthropic` |
| Alibaba Cloud (Global) | `qwen-alibaba-model-studio-intl` | `openai-chat-completions` | `.../compatible-mode/v1` |

用户层只覆写 `api.baseUrl`，API 格式沿用模板。

### 2. 手动新增模型（三处同步）

1. provider 条目的 `personalModelIds` 加入模型 ID；
2. `modelOrder` 决定列表排序；
3. `manualProviderModelRules` 中新增一条规则。

**v3 严格 schema**（所有字段必填、strict 模式、多一个键都失败）：

```json
{
  "providerId": "qwen-alibaba-model-studio-intl",
  "modelId": "glm-5.3",
  "config": {
    "enabled": true,
    "properties": {
      "contextWindow": 200000,
      "supportsJsonSchemaOutput": false,
      "supportsNativeWebSearch": false,
      "supportsMidConversationSystem": false,
      "inputFormat": { "supportsImage": false, "supportsVideo": false, "supportsPdf": false }
    },
    "optionSpecs": {
      "reasoningLevel": { "values": ["disabled", "enabled"], "map": "{}" },
      "maxOutputTokens": { "max": 64000 }
    }
  }
}
```

注意：
- `reasoningLevel.map` 是必填表达式字符串，`"{}"` 合法（= 不附加思考参数）；完整思考控制表达式参考 builtin 的 `modelApiRules` 中 `anthropic-messages` / `openai-chat-completions` 通配规则。
- `maxOutputTokens` 只允许 `max` 键（不能带 map）。
- `reasoningLevel.values` 至少 1 个、不可重复。

## 五、思考参数映射（双端点差异，易踩 400）

`reasoningLevel.map` 表达式在运行时求值并注入请求体，**两种端点格式要求的参数不同**：

| 端点 | 思考参数格式 |
|---|---|
| Anthropic（China） | `{"thinking": {"type": "adaptive"}, "output_config": {"effort": <low/medium/xhigh>}}`，disabled 时 `{"thinking": {"type": "disabled"}}` |
| OpenAI（Global） | `{"thinking": {"type": "enabled"}, "enable_thinking": true, "output_config": {"effort": ...}}`，disabled 时 `type: "disabled" + enable_thinking: false` |

⚠️ OpenAI 端点**拒绝 `thinking.type: "adaptive"`**（`'type' must be in ["enabled","disabled","auto"]`）——qwen3.8/qwen4 系列在 Global 上必须用 OpenAI 格式 map，否则 400 `invalid_parameter_error`。

## 六、已接入模型清单（截至 2026-12-01，21 个对话模型）

| 系列 | 模型 | 读图 |
|---|---|---|
| Qwen | qwen4-max（正式版，替代已下架的 qwen4-max-preview）、qwen3.8-max/flash、qwen3.7-max/plus、qwen3.6-plus/flash | qwen4-max / 3.8 全系 / 3.7-plus / 3.6-plus/flash ✅；qwen3.7-max ❌ |
| DeepSeek | v4.1-flash、v4.1-flash-1017、v4-flash-0731、v4-pro、v4-pro-0813 | 仅 v4.1-flash 两个 ✅ |
| GLM | glm-5 / 5.1 / 5.2 / 5.3 | ❌ |
| Kimi | k2.5 / k2.6 / k2.7-code | 全系 ✅（官方文档明确，实测确认） |
| 其他 | MiniMax-M2.5、auto（智能路由） | 未启用 |

⚠️ 不支持读图的模型收到图片**不报错**，只是回答"看不到图"。
图片/音视频生成类模型（qwen-image、wan2.7/3.0、qwen-audio、happyhorse）不适用于编程对话，未接入。
下架清理：qwen3.5 系列、qwen3-max、qwen-plus/flash、qwen3.7-flash、qwen3-vl-plus、qwen3.8-omni-flash、qwen4-max-preview 已从网关移除，配置中死条目应删除。

## 七、Credits 计费速览

- 唯一公开锚点（qwen3.6-plus）：输入 ≈ 200 token/Credit，输出 ≈ 830 token/Credit（约输入 4 倍价），缓存命中 ≈ 50,000 token/Credit（约输入 0.4 折）。
- 思考（reasoning）token 计入输出侧，各模型默认思考量差异巨大（实测同题：kimi-k2.5 为 0，qwen3.6-plus 达 3000+）。
- 夜间 22:00–08:00：qwen3.8-max/flash 4 折，deepseek-v4 系列 5 折。
- 精确消耗以百炼控制台「Token Plan → 我的订阅 → 用量详情」为准。

## 八、踩坑记录（重要）

| 坑 | 现象 | 处置 |
|---|---|---|
| dashscope 直连 | 403 invalid api-key | baseUrl 必须覆盖为 token-plan 网关 |
| 规则缺 properties/optionSpecs | 启动时「Personal Provider Config 加载失败」，**整个自定义 provider 降级丢弃**（UI 全消失，磁盘文件保留） | 按 v3 schema 补全全部字段；日志见 `~/.zcode/v2/logs/*.log` |
| 规则字段不全/多余键 | 同上，Zod 严格校验逐字段报错 | 严格按第四节 JSON 形状 |
| OpenAI 端点发 adaptive | 400 invalid_parameter_error | Global 用 OpenAI 格式 map，China 用 adaptive 格式 |
| 改配置不生效 | 应用启动时读取，内存态不自动刷新 | **完全退出并重启**；降级状态下勿在设置页改动（会用空配置覆盖磁盘） |
| 备份 | — | 改前备份 `provider_config.json.bak-20261110`（同目录） |

## 九、参考

- [Token Plan 个人版文档](https://help.aliyun.com/zh/model-studio/token-plan-personal-overview)
- [Token Plan 团队版文档](https://help.aliyun.com/zh/model-studio/token-plan-team-overview)
- [Token Plan 个人版 FAQ](https://help.aliyun.com/zh/model-studio/token-plan-personal-faq)
- [百炼模型价格](https://help.aliyun.com/zh/model-studio/model-pricing)
- 本机配置：`~/.zcode/v2/provider_config.json`；模板：`/opt/ZCode/resources/config/provider/zcode-builtin.json`
