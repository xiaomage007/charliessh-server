# 十、Prompt 缓存与推理强度

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[九、长期记忆与召回](09-长期记忆与召回.md) ｜ 下一章：[十一、子智能体派发](11-子智能体派发.md)

> 本章对应架构图 **2-9-ai-api-cache.png**：Prompt Cache 命中链路 + `reasoning_effort` 配置链路。

## 10.1 Prompt Cache：稳定前缀 + 动态后缀

```
   稳定前缀                        动态后缀                    拼接规则
   system / tools / history   →   环境 / 任务 / 记忆 / 意图  →   只后置，不插前缀中间
        │                              │                           │
        └──────────────┬───────────────┘                           ▼
                       ▼                                   Prompt Cache
              前缀稳定更容易命中                          命中缓存 → 成本↓ 延迟↓
                                                                 │
                                                                 ▼
                                                          输出效果
                                                       响应更稳、成本更低
```

**四个缓存设计要点**：

| # | 要点 | 说明 |
|---|---|---|
| 1 | **system prompt 尽量不变** | `instruction` 在 `ssh-agent.yml` 中静态配置，装配期固定 |
| 2 | **工具说明固定格式** | `FunctionTool.declaration()` 生成的 schema 在装配期固定 |
| 3 | **动态内容只后置** | 环境/任务/记忆/意图全部拼在**用户消息末尾**，不插在 system 与 history 之间 |
| 4 | **输出顺序固定** | 前缀 → 历史 → 用户原始消息 → 动态后缀，顺序稳定 |

## 10.2 为什么「只后置」是关键

Prompt Cache 的命中粒度是**前缀**（prefix caching）：
只要前缀逐字节一致，就能复用已缓存的 KV Cache。

```
❌ 错误做法：动态内容插在中间
   [system][动态环境][history][用户消息]
              ▲
              └─ 每轮都变 → 后面全部失效 → 缓存命中率≈0

✅ 正确做法：动态内容后置
   [system][tools][history][用户原始消息][动态环境/任务/记忆/意图]
   └────────────── 完全稳定 ──────────────┘└─ 只有末尾变 ─┘
```

**本项目的落地**（`PromptService.buildEnrichedMessage`）：

```java
// 动态上下文放到用户消息后面，保证 system + 历史消息 + 用户原始消息这个前缀序列稳定，
// 使 LLM Prompt Cache 能命中前面的稳定部分。动态后缀只影响末尾，不影响前缀 hash。
return userMessage + "\n---\n" + suffix;
```

> ⚠️ 注意：`userMessage` 放在**动态后缀之前**——
> 如果把动态后缀放在 `userMessage` 前面，用户消息本身也会被推到不稳定区，
> 缓存同样失效。这也是为什么 `AiCallNode` 要用 `originalUserTask` 保存首轮最干净的用户输入。

### 10.2.1 缓存友好的前提条件

| 条件 | 本项目是否满足 | 说明 |
|---|---|---|
| system prompt 稳定 | ✅ | `ssh-agent.yml` 的 `instruction` 静态配置 |
| 工具列表稳定 | ✅ | `FunctionTool` 在装配期创建，schema 不变 |
| 历史消息前缀稳定 | ⚠️ **部分** | `HybridReducer` 裁剪后，历史内容会随轮次变化——这是**必要代价**（上下文必须更新） |
| 动态内容后置 | ✅ | `DynamicPromptBuilder.buildMessageSuffix()` |
| 消息顺序固定 | ✅ | system → tools → history → user → suffix |

> **务实判断**：多轮对话中 history 必然变化，因此**第一轮之后缓存命中率必然下降**。
> 本设计的目标不是「每轮都命中」，而是**保证不因为动态上下文而额外失效**——
> 即在 history 相同的前提下（如同一轮的工具重试、同一会话的短追问），命中不受动态后缀影响。

### 10.2.2 `streamUsage(true)`：让缓存命中可见

```java
OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder()
        .model(chatModelConfig.getModel())
        .toolCallbacks(toolCallbackList)
        // 开启流式 usage 统计：OpenAI 协议要求 stream_options.include_usage=true，
        // 末块才返回完整 usage（含 prompt_tokens_details.cached_tokens 缓存命中）。
        .streamUsage(true);
```

> **没有这个开关就看不到缓存效果**：OpenAI 协议要求 `stream_options.include_usage=true`，
> 末块才返回完整 `usage`，其中 `prompt_tokens_details.cached_tokens` 才是缓存命中 token 数。
> 没有它，连「到底命中了多少」都无从判断。

## 10.3 `reasoning_effort` 配置链路

```
配置层
   ssh-agent.yml
       chat-model:
         model: MiniMax-M3
         reasoning-effort: medium
              │
              ▼
配置对象层
   AiAgentConfigTableVO.Module.ChatModel.reasoningEffort   （String）
              │
              ▼
装配层
   ChatModelNode.doApply()
       String reasoningEffort = chatModelConfig.getReasoningEffort();
       if (StringUtils.isNotBlank(reasoningEffort)) {
           optionsBuilder.reasoningEffort(reasoningEffort);
       }
              │
              ▼
运行时层
   OpenAIChatOptions.reasoningEffort(x)
              │
              ▼
   OpenAI Chat API（标准协议调用）
              │
              ▼
   模型输出：答案 / 计划 / 工具决策
```

### 10.3.1 装配代码

```java
// ChatModelNode.doApply()
OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder()
        .model(chatModelConfig.getModel())
        .toolCallbacks(toolCallbackList)
        .streamUsage(true);

// 推理强度（仅推理模型生效，非推理模型忽略）
String reasoningEffort = chatModelConfig.getReasoningEffort();
if (StringUtils.isNotBlank(reasoningEffort)) {
    optionsBuilder.reasoningEffort(reasoningEffort);
}

ChatModel chatModel = OpenAiChatModel.builder()
        .openAiApi(openAiApi)
        .defaultOptions(optionsBuilder.build())
        .build();
```

| 环节 | 实现 | 说明 |
|---|---|---|
| 配置读取 | `AiAgentConfigTableVO.Module.ChatModel.reasoningEffort`（`String`） | 空串 / null 时**不设置**，走模型默认 |
| 装配注入 | `optionsBuilder.reasoningEffort(x)` | Spring AI 的 `OpenAIChatOptions` 字段 |
| 协议透传 | `OpenAI Chat API` 标准协议 | 由 `OpenAiApi` 序列化到请求体 |

> **空值保护**：`StringUtils.isNotBlank` 判断——不设时不会给网关传空字符串，
> 避免部分兼容网关因 `reasoning_effort: ""` 报错。

### 10.3.2 推理强度的取值与适用

| 档位 | 适用场景 | 本项目对应任务 |
|---|---|---|
| **高推理** | 排障、分析、规划、比较 | 复杂故障定位、多步骤诊断、任务规划（Planner） |
| **低推理** | 问答、摘要、分类、检索 | 意图分类（`LLMIntentClassifier`）、关键词提取、简单查询 |

### 10.3.3 三条使用要点

| # | 要点 | 说明 |
|---|---|---|
| 1 | **`reasoning_effort` 是模型推理强度旋钮**，只对支持的模型/网关生效 | 非推理模型会**静默忽略**该参数 |
| 2 | **仅对支持的模型/网关生效** | 当前网关 `https://api.nengpa.com` 需确认是否透传该参数，否则设了也无效 |
| 3 | **复杂问题开高，简单问题开低** | 高推理会显著增加延迟与 token 消耗 |

> ⚠️ **当前实现的粒度问题**：`reasoning_effort` 是**应用级**配置（写在 `ssh-agent.yml` 的 `chat-model` 下），
> **一个应用内所有请求共用一个档位**，无法按「简单问句 / 复杂排障」自动分流。
> 若要精细化，需要把 `reasoningEffort` 下沉到 `RunConfig` / `LlmRequest` 级别做**逐请求覆盖**——
> 见[第十二章](12-风险点与验证手段.md) R-B6。

## 10.4 与其他设计的联动

| 联动点 | 说明 |
|---|---|
| **动态 Prompt 后置**（第五章） | 是缓存命中率的前提 |
| **历史裁剪**（第六章） | 裁剪策略稳定 → history 前缀稳定 → 缓存命中 |
| **`streamUsage(true)`** | 让 `cached_tokens` 可见，缓存效果可观测 |
| **意图分类器**（第八章） | 意图分类走 `chatModel.call(prompt)`，**独立于**主对话的 options，因此不受 `reasoningEffort` 影响——这正是想要的（分类要快、要确定） |

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[九、长期记忆与召回](09-长期记忆与召回.md) ｜ 下一章：[十一、子智能体派发](11-子智能体派发.md)
