# 五、ReAct 动态 Prompt 上下文增强

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[四、ReAct Case 编排层](04-ReAct-Case编排层.md) ｜ 下一章：[六、上下文治理与消息裁剪](06-上下文治理与消息裁剪.md)

> 本章对应架构图 **2-4-ai-case-ReAct-Prompt.png**：ReAct 动态 Prompt 上下文增强设计图。
> 阅读顺序：① 痛点 → ② 三件套 → ③ 注入点 → ④ 反馈回路 → ⑤ 危险命令拦截。

## 5.1 问题：AI 是「盲人 + 失忆」

| 病症 | 表现 |
|---|---|
| **没有环境感知** | 不知道是 Ubuntu 还是 CentOS；不知道当前在哪个目录；只能「瞎猜命令发下去」 |
| **没有历史记忆** | 上一轮执行过的命令会重复执行；用户纠偏「不对，换个方式」转头就忘；踩过的坑（报错）还会再踩 |

**解法**：每轮对话前，把「**环境信息 + 最近命令 + 里程碑事件**」注入到用户消息中，让 AI 越聊越聪明。

## 5.2 Prompt 增强三件套

```
┌─────────────────────────────────────────────────────────────┐
│  domain/agent/service/promote                               │
│                                                              │
│  ┌────────────────────────────────────────────────────┐     │
│  │ IPromptService（领域服务接口）                       │     │
│  │  detectAndRecordMilestone(sessionId, role, content)│     │
│  │  buildEnrichedMessage(userMessage, sessionId, …)   │     │
│  │  clearMilestones(sessionId)                        │     │
│  └───────────────────┬────────────────────────────────┘     │
│                      ▼                                      │
│  ┌────────────────────────────────────────────────────┐     │
│  │ PromptService（实现：环境采集 + 组装）               │     │
│  │  ├─ IChatContextService.buildPromptContext()        │     │
│  │  │    └─ Provider 链：TerminalState / Task /         │     │
│  │  │       Milestone / ToolResult / LongTermMemory    │     │
│  │  └─ DynamicPromptBuilder.buildMessageSuffix()      │     │
│  └────────────────────────────────────────────────────┘     │
│                                                              │
│  ┌────────────────────────────────────────────────────┐     │
│  │ DynamicPromptBuilder（前缀/后缀拼装）                │     │
│  │  build(baseInstruction, ctx)      → 追加到 system    │     │
│  │  buildMessageSuffix(ctx)          → 追加到用户消息后 │     │
│  └────────────────────────────────────────────────────┘     │
│                                                              │
│  ┌────────────────────────────────────────────────────┐     │
│  │ MilestoneTracker（里程碑追踪）                       │     │
│  │  detectAndRecord(sessionId, role, content)           │     │
│  │  getRecent(sessionId, limit)                        │     │
│  │  clear(sessionId)                                   │     │
│  └────────────────────────────────────────────────────┘     │
└─────────────────────────────────────────────────────────────┘
```

## 5.3 `IPromptService` 契约

```java
public interface IPromptService {
    /** 检测并记录里程碑事件（用户纠偏 / 任务完成 / 工具报错） */
    void detectAndRecordMilestone(String sessionId, String role, String content);

    /** 构建注入了动态上下文的用户消息 */
    String buildEnrichedMessage(String userMessage, String sessionId, String userId,
                                String terminalSessionId, List<String> recentCommands,
                                List<Map<String, Object>> messageHistory, String intentLabel);

    /** 清理会话里程碑 */
    void clearMilestones(String sessionId);
}
```

> **分层约束**：`IPromptService` 是**领域服务接口**，实现位于 domain 层，
> **用例层（case 模块）只依赖接口**，不直接依赖 `PromptService` / `DynamicPromptBuilder` / `MilestoneTracker`。

## 5.4 `PromptService`：环境采集 + 组装

```java
@Override
public String buildEnrichedMessage(String userMessage, String sessionId, String userId, String terminalSessionId,
        List<String> recentCommands, List<Map<String, Object>> messageHistory, String intentLabel) {
    // 意图标签流转：intentLabel → PromptContextVO.intentLabel → DynamicPromptBuilder 后缀
    PromptContextVO promptContextVO = chatContextService.buildPromptContext(sessionId, userId, terminalSessionId,
            messageHistory);
    promptContextVO.setRecentCommands(recentCommands);
    promptContextVO.setIntentLabel(intentLabel);

    String suffix = dynamicPromptBuilder.buildMessageSuffix(promptContextVO);
    if (suffix.isEmpty()) {
        return userMessage;
    }

    // 动态上下文放到用户消息后面，保证 system + 历史消息 + 用户原始消息这个前缀序列稳定，
    // 使 LLM Prompt Cache 能命中前面的稳定部分。动态后缀只影响末尾，不影响前缀 hash。
    return userMessage + "\n---\n" + suffix;
}
```

**两个关键设计**：

| # | 设计 | 理由 |
|---|---|---|
| 1 | **后缀而非前缀** | ADK `Runner` 的 system instruction 在**装配期就固定了**，运行期改不了；把动态上下文拼在**用户消息末尾**，保证 `system + 历史消息 + 用户原始消息` 这个前缀序列**逐字节稳定**，使 LLM Prompt Cache 能命中前面的稳定部分 |
| 2 | **有才拼、没有不拼** | 第一轮无历史时返回空串（`userMessage` 原样返回），不塞空标题浪费 token |

## 5.5 `DynamicPromptBuilder`：后缀拼装（缓存友好）

### 5.5.1 输出格式

`buildMessageSuffix(PromptContextVO ctx)` 的实际输出（`[系统环境]` 段仅在有值时出现）：

```
[系统环境]
服务器: {serverInfo}
系统: {osInfo}
用户: {currentUser}
目录: {currentDirectory}

[最近执行的命令]
- cmd1
- cmd2

[关键事件]
- [TYPE] content

[当前任务]
{taskDescription}

[工具执行摘要]
{toolResultSummary}

[长期记忆]
{longTermMemorySummary}

[用户意图]
{intentLabel}
```

**七类段落的「有才拼」规则**：

| 段落 | 来源字段 | 渲染条件 |
|---|---|---|
| `[系统环境]` | `serverInfo` / `osInfo` / `currentUser` / `currentDirectory` | 四者**任一**非空 |
| `[最近执行的命令]` | `recentCommands` | 列表非空 |
| `[关键事件]` | `milestoneVOS` | 列表非空 |
| `[当前任务]` | `taskDescription` | 非空 |
| `[工具执行摘要]` | `toolResultSummary` | 非空 |
| `[长期记忆]` | `longTermMemorySummary` | 非空 |
| `[用户意图]` | `intentLabel` | 非空 |

全部为空 → 返回 `""` → `buildEnrichedMessage` 原样返回 `userMessage`。

> ⚠️ **`serverInfo` 当前为空**：`PromptContextVO.serverInfo` 没有对应的 Provider 产出，
> 因此「服务器: xxx」行**实际不会渲染**。详见[第六章](06-上下文治理与消息裁剪.md) 与 R-B12。

### 5.5.2 两种拼装方式

| 方法 | 目标位置 | 适用场景 | 当前使用 |
|---|---|---|---|
| `build(baseInstruction, ctx)` | 追加到 **system instruction** 末尾 | 运行期可修改 system instruction 的场景 | 未使用（ADK 装配期固定） |
| `buildMessageSuffix(ctx)` | 构建为**用户消息后缀** | 无法修改 system instruction 时 | ✅ **当前使用** |

> ⚠️ **图 2-4 与实现的差异**：图上标注的 `buildMessagePrefix()`（前缀）在当前代码中已不存在，
> 实际方法名为 `buildMessageSuffix()`，且是**后缀**——这是为 Prompt Cache 做的刻意设计。

### 5.5.3 `build()` 的 Markdown 风格（与 `buildMessageSuffix()` 并存的另一套渲染）

```
## 当前环境信息
- 服务器: …
- 操作系统: …
- 当前用户: …
- 工作目录: …

## 当前任务
…

## 最近操作记录
- …

## 关键事件
- [TYPE] content

## 工具执行摘要
…

## 长期记忆
…

## 用户意图
…
```

## 5.6 `MilestoneTracker`：里程碑追踪

### 5.6.1 识别规则（按角色分开）

> **同一个词在不同角色含义不同**：用户说「错了」是纠偏，工具输出「error」是执行失败，因此必须按角色分开识别。

| 角色 | 匹配正则 | 里程碑类型 | 语义 |
|---|---|---|---|
| `user` | `不对\|不是这样\|改一下\|换个思路\|换种方式\|错了` | `TASK_CHANGE` | 用户纠偏 / 换思路 |
| `user` | `完成了\|搞定\|结束\|好了` | `TASK_COMPLETE` | 任务完成 |
| `user` | `不要\|停\|别` | `USER_CORRECTION` | 用户制止 |
| `tool` | `(?i)error\|failed\|exception\|permission denied\|not found\|refused` | `ERROR` | 工具执行报错 |

**识别方式**：确定性正则（`.*(regex).*` 全文匹配），**不调用模型**做事件识别——毫秒级、零成本、可预期。

### 5.6.2 存储策略

| 层 | 介质 | 上限 | 用途 |
|---|---|---|---|
| 内存 | `ConcurrentHashMap<sessionId, LinkedList<MilestoneVO>>` | 每会话 **50** 条，超出淘汰最老 | 高频读 |
| 数据库 | `chatHistoryRepository.saveMilestone()` | — | 重启后恢复，**DB 优先**，失败降级到内存 |

> **旁路写入原则**：记忆持久化是「锦上添花」而非「生死攸关」，
> DB 异常只 `log.error`，**绝不影响主流程**。

## 5.7 值对象

### 5.7.1 `PromptContextVO`（上下文载体）

| 字段 | 来源 | 说明 |
|---|---|---|
| `serverInfo` | `TerminalStateProvider` | 服务器标识 |
| `osInfo` | `TerminalStateProvider` | 操作系统 |
| `currentUser` | `TerminalStateProvider` | 当前用户 |
| `currentDirectory` | `TerminalStateProvider` | 当前工作目录 |
| `uptime` | `TerminalStateProvider` | 运行时长 |
| `taskDescription` | `TaskProvider` | 当前任务态描述 |
| `milestoneVOS` | `MilestoneProvider` | 关键事件列表 |
| `toolResultSummary` | `ToolResultProvider` | 工具执行摘要（≤5 条全列，>5 条取最近 5 条） |
| `longTermMemorySummary` | `LongTermMemoryProvider` | 长期记忆摘要 |
| `recentCommands` | `AiCallNode` 直接赋值 | 最近 20 条命令 |
| `intentLabel` | `AiCallNode` 直接赋值 | 当前意图名 |

> **VO 的设计意图**：使用 VO 而非 Map，让**字段调用方无感**——
> 新增上下文维度只需在 VO 加字段 + 在 Provider 赋值，`DynamicPromptBuilder` 按需读取。

### 5.7.2 `MilestoneVO`（里程碑）

| 字段 | 说明 |
|---|---|
| `type` | `TASK_CHANGE` / `TASK_COMPLETE` / `USER_CORRECTION` / `ERROR`（6 种类型定义，实际使用 4 种） |
| `content` | 事件内容，**截断 200 字符** |
| `timestamp` | 事件时间戳 |

## 5.8 `AiCallNode` 注入点与反馈回路

### 5.8.1 每轮调用前的三步（对应图 2-4 ③）

```
1. promptService.detectAndRecordMilestone(sessionId, "user", userMessage)
       └─ 先记录里程碑，再富化消息
2. promptService.buildEnrichedMessage(userMessage, sessionId, userId,
                                       terminalSessionId, recentCommands,
                                       messageHistory, currentIntent)
       └─ 采集环境 + 组装后缀 + 拼接到用户消息
3. 富化消息交给 ADK Runner 推理
       └─ 本轮即偏差生效，不用等下一轮
```

### 5.8.2 工具执行后的两步

```
- 命令 → DynamicContext.recentCommands（上限 20）
- 工具结果 → MilestoneTracker.detectAndRecord(role="tool") → 检测 ERROR 里程碑
```

### 5.8.3 反馈回路（越聊越聪明的正循环）

```
工具执行
  → 记录 recentCommands + 检测 ERROR 里程碑
  → 下一轮 buildEnrichedMessage 重新采集环境、重新拼装后缀
  → 模型拿到更全的上下文
  → 决策更准确
```

> **关键认知**：Prompt 增强**不是一次性配置**，而是**每轮动态生成**
> （目录会变、命令在累积、里程碑在增加）。

### 5.8.4 意图注入路径

```
dynamicContext.currentIntent
  → buildEnrichedMessage(intentLabel)
  → PromptContextVO.intentLabel
  → DynamicPromptBuilder 输出 "[用户意图] xxx" 段落
  → 让主模型感知当前意图，但**不强制路由**
```

> ✅ **意图注入现已实现**（`buildMessageSuffix()` 读取 `getIntentLabel()`），
> 修复了旧文档中记录的 R23 缺陷。

## 5.9 危险命令服务端强校验

见 [§2.7](02-AI工具链总览.md#27-危险命令服务端强校验)。在 Prompt 增强语境下的补充说明：

| 原则 | 落地 |
|---|---|
| **拦截必须发生在命令下发之前** | `dangerousCommandDetector.detect(command)` 在 `executeCommand` 首段 |
| **不抛异常，拦截结果本身成为模型决策上下文** | 返回结构化 Map（`blocked=true` + `ruleId` + `category` + `reason` + `suggestion`） |
| **绝不提示绕过手法** | `suggestion` 只给安全的替代建议，不给「换个写法就能过」的提示 |

> **最低成本拦截 vs 完整方案**：正则/规则拦截是**最低成本**方案；
> 完整方案（决策层 `CommandSecurityGate` + 执行点 `beforeToolCallback` 拦截 + HIGH 级人工审批）
> 见 [《SSH 文档》§12 A2](../ssh-subsystem/12-风险点与改进建议.md) 与
> [`react-command-approval.md`](../react-command-approval.md)。

## 5.10 上下文 Provider 链

**装配机制**：`@Resource List<ContextProvider>` 由 Spring 按类型自动收集，
`@PostConstruct` 时按 `getOrder()` 排序——**新增 Provider 只需加 `@Component`，`ChatContextService` 零改动**。

| Order | Provider | 产出键 | 内容 |
|---|---|---|---|
| 10 | `TerminalStateProvider` | `osInfo`, `currentUser`, `currentDirectory`, `uptime` | 通过 exec 通道执行 `uname -srm` / `whoami` / `pwd` / `uptime` |
| 20 | `TaskProvider` | `taskDescription` | 当前任务态 |
| 25 | `LongTermMemoryProvider` | `longTermMemorySummary` | 长期记忆召回摘要 |
| 30 | `MilestoneProvider` | `milestoneVOS` | 关键事件里程碑 |
| 40 | `ToolResultProvider` | `toolResultSummary` | 工具执行摘要（≤5 条） |

> `TerminalStateProvider.safeExec` 对单条命令的异常**只留空该字段，绝不阻断主流程**。

**历史裁剪**：`HybridReducer` = `PriorityReducer`（重要性）∪ `SlidingWindowReducer`（时效性），
再强制保底「最近 2 个完整消息组」（按 `tool_call_id` 分组，避免截断工具调用链）。默认预算 **8000 tokens**。

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[四、ReAct Case 编排层](04-ReAct-Case编排层.md) ｜ 下一章：[六、上下文治理与消息裁剪](06-上下文治理与消息裁剪.md)
