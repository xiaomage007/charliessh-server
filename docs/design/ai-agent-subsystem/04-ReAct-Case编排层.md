# 四、ReAct Case 编排层

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[三、前后端对接整体架构](03-前后端对接整体架构.md) ｜ 下一章：[五、ReAct 动态 Prompt 上下文增强](05-动态Prompt上下文增强.md)

> 本章对应架构图 **2-3-ai-case-ReAct.png**：ReAct Case 架构设计图。
> 面向新手的阅读顺序：① 入口层 → ② ServiceCase → ③ 节点链 → ④ 支撑基类 → ⑤ 共享上下文 → ⑥ 输出层。

## 4.1 入层：请求进入 ReAct Case

```
ChatRequestDTO（请求载体）
  ├─ agentId          智能体 ID（字符串）
  ├─ userId           用户 ID
  ├─ sessionId        会话 ID
  ├─ message          消息内容
  └─ terminalSessionId SSH 终端会话 ID（可空）
        │
        ▼
IAIAgentReActServiceCase（对外接口）
  ├─ chat(request)      → 同步执行，返回最终结果对象
  └─ chatStream(request)→ SSE 流式输出
        │
        ▼
AIAgentReActServiceCase（实现）
  ├─ chat(): 构建同步 emitter（内部收集，不走 SSE）→ rootNode.apply()
  └─ chatStream(): 创建 emitter（3 分钟超时）→ 构建 DynamicContext
                   → 起守护线程 "react-stream-{sessionId}" → rootNode.apply()
```

**为什么要单独起线程**：`ResponseBodyEmitter` 是**异步**写入的，若在 HTTP 线程里同步跑完整个 ReAct 循环，
会长时间占用 Tomcat 线程；异步线程让 HTTP 请求立即返回，SSE 通道保持打开。

## 4.2 节点链（五个节点）

```
RootNode ──► AiCallNode ──┬──► ToolCallNode ──► LoopDecisionNode
              ▲            │                          │
              │            └──────────────────────────┤
              │                                       ▼
              └────（循环，无终止条件）──── UserFeedbackNode（收尾）
```

| 节点 | Bean 名 | 核心职责 |
|---|---|---|
| `RootNode` | `reactRootNode` | 提取会话参数 → **终端会话双重绑定**（ThreadLocal + 会话映射）→ 初始化 `DynamicContext` → 冷启动从 DB 恢复最近 50 条历史 → 记录原始任务 `originalUserTask` → 路由 |
| `AiCallNode` | `reactAiCallNode` | **意图识别** → 历史裁剪（8000 token 预算）→ **动态 Prompt 注入** → 调用 ADK `Runner` → 事件处理与 `stateDelta` 提取 → **意图反馈回路** → 里程碑记录 |
| `ToolCallNode` | `reactToolCallNode` | **观测与整理**：补全 ADK 自动执行模式下缺失的 `messageHistory` 写入 → 长期记忆提取（`recordToolObservation`）→ 路由 |
| `LoopDecisionNode` | `reactLoopDecisionNode` | 终止条件判定（7 条，按优先级）→ 继续循环 or 收尾 |
| `UserFeedbackNode` | `reactUserFeedbackNode` | 组装 `ReActResultDTO` → **清理会话级资源**（解绑终端会话 / 清上下文缓存 / 清里程碑） |

> **关键设计**：`ToolCallNode` 在当前 ADK 自动执行模式下**不承担真实执行职责**——
> 工具已由 ADK 内部（`BaseLlmFlow`）执行完毕，该节点只做**日志、事件补偿与记忆提取**。
> 手动执行分支（`handleManualToolExecution`）保留为未来扩展点。

## 4.3 节点间路由机制

所有节点继承 `AbstractAIAgentReActSupport`（extends `AbstractMultiThreadStrategyRouter`），
通过 `get(requestParameter, dynamicContext)` 返回**下一个节点 Bean**：

```java
// AiCallNode.get()
if (toolCalls != null && !toolCalls.isEmpty()) {
    return getBean("reactToolCallNode");   // 有工具调用 → 观测节点
}
return getBean("reactLoopDecisionNode");   // 无工具调用 → 判定收尾

// LoopDecisionNode.get()
if (stopReason != null) {
    return getBean("reactUserFeedbackNode");  // 有终止原因 → 收尾
}
return getBean("reactAiCallNode");            // 无终止原因 → 继续循环
```

**路由表**（`getBean(name)` 从 Spring 容器按 Bean 名取）：

| 节点 | Bean 名 | 路由目标 |
|---|---|---|
| `RootNode` | `reactRootNode` | `reactAiCallNode` |
| `AiCallNode` | `reactAiCallNode` | `reactToolCallNode` / `reactLoopDecisionNode` |
| `ToolCallNode` | `reactToolCallNode` | `reactLoopDecisionNode` |
| `LoopDecisionNode` | `reactLoopDecisionNode` | `reactUserFeedbackNode` / `reactAiCallNode` |
| `UserFeedbackNode` | `reactUserFeedbackNode` | `defaultStrategyHandler`（链路终点） |

## 4.4 `DynamicContext` 共享上下文

定义于 `DefaultReActFactory.DynamicContext`（`charliessh-server-case`），
参照 `DefaultArmoryFactory.DynamicContext` 的设计，为 ReAct 执行链路提供状态存储。

| 分组 | 字段 | 说明 |
|---|---|---|
| **会话基本信息** | `sessionId` / `userId` / `agentId` / `terminalSessionId` | — |
| | `emitter` | `ResponseBodyEmitter`，SSE 事件出口 |
| **消息历史** | `originalUserTask` | 首轮最干净的原始任务（防前缀污染） |
| | `messageHistory` | `List<Map<String,Object>>`，格式 `{role, content, tool_call_id?}` |
| | `currentToolCalls` / `currentToolResults` | 当前轮次缓冲（每轮 `resetRoundBuffers()` 清空） |
| | `executedToolCalls` | 整个会话的工具调用记录，供最终结果展示 |
| **循环状态** | `currentStep` | `AtomicInteger`，当前步数 |
| | `maxSteps` / `maxToolCalls` / `maxToolCallsPerRound` | 三级闸门 |
| | `totalToolCallCount` / `roundToolCallCount` | 工具调用计数（**真值源** = `totalToolCallCount`） |
| **AI 响应缓冲** | `assistantContent` / `assistantReasoning` | `StringBuilder`，流式累积 |
| | `lastReasoningContent` | 上一轮 reasoning，回传给 API |
| **中断与结果** | `stopReason` / `errorMessage` | `user_stop` / `idle_timeout` / `max_steps` / `error` / `completed` / `finish` |
| | `result` | `ReActResultDTO` |
| | `toolCallbacks` / `useAnthropicFormat` | 工具定义与协议格式标记 |
| **上下文记忆** | `recentCommands` | 最近执行的命令，**上限 20 条**（超出淘汰最老） |
| **意图状态** | `currentIntent` / `currentIntentResult` | 意图名与完整识别结果 |

**辅助方法**：`incrementStep()`、`incrementTotalToolCalls()`、`incrementRoundToolCalls()`、
`resetRoundToolCalls()`、`resetRoundBuffers()`、`appendUserMessage()`、`appendAssistantMessage()`、
`appendToolMessage()`、`addRecentCommand()`。

## 4.5 `AbstractAIAgentReActSupport` 支撑能力

| 能力 | 说明 |
|---|---|
| **Bean 路由** | `getBean(name)` 从 `ApplicationContext` 按名取节点 |
| **终端会话绑定** | `setCurrentTerminalSession` / `getCurrentTerminalSession` / `clearCurrentTerminalSession`（`InheritableThreadLocal`） |
| **会话 ↔ 终端映射** | `bindTerminalSession` / `getTerminalSession` / `unbindTerminalSession`（`ConcurrentHashMap`，静态） |
| **SSE 事件发射** | `sendTextEvent` / `sendToolCallEvent` / `sendToolResultEvent` / `sendRoundEndEvent` / `sendDoneEvent` |
| **JSON 序列化** | `protected final ObjectMapper objectMapper` |

## 4.6 SSE 事件契约

事件载体：`ReActEventDTO`，序列化后以 `JSON + "\n"` 逐行推送（**非标准 `data:` 帧**）。

| `event` | 触发时机 | 关键字段 |
|---|---|---|
| `text` | 模型输出文本片断 | `content`（增量）、`fullText`（累积） |
| `tool_call` | 工具开始执行 | `toolCallId`、`toolName`、`status`（`executing`） |
| `tool_result` | 工具执行完成 | `toolCallId`、`content`（输出）、`status`（`success`） |
| `round_end` | 一轮 ReAct 结束 | `stepInfo{currentStep, maxSteps, shouldContinue, totalToolCalls}` |
| `done` | 全部完成 | `content`（序列化后的 `ReActResultDTO`） |
| `error` | 异常 | `content`（错误信息） |

**前端消费**：`EventSource` / `fetch` 流 → 按事件类型渲染：
文本输出、工具开始、工具结果、轮次结束、最终结果。每个事件都携带类型字段，**渲染逻辑可完全由事件类型驱动**。

> ⚠️ 当前是「每行一个 JSON」的裸协议，**不是** `data: {...}\n\n` 标准 SSE 帧，
> 前端不能用原生 `EventSource` 直接消费，需用 `fetch` + `ReadableStream` 手动解析。
> 统一方案见 [§12.1 R-A4](12-风险点与验证手段.md#121-风险清单-a装配与工具链侧)。

## 4.7 终止条件与循环闸门

`LoopDecisionNode` 按**固定优先级**判定（任一命中即终止）：

| # | 条件 | `stopReason` | 结果标志 |
|---|---|---|---|
| 1 | 已有 `stopReason`（外部中断） | 保持原值 | `userStopped` / `idleTimeout` |
| 2 | `step >= maxSteps(50)` | `max_step` | `maxStepsReached = true` |
| 3 | `totalToolCalls >= maxToolCalls(200)` | `max_tool_calls` | — |
| 4 | assistant 内容含 finish 指令 | `finish` | — |
| 5 | `errorMessage != null` | `error` | — |
| 6 | 本轮有工具调用 | — | **继续循环** → 回到 `AiCallNode` |
| 7 | 无工具调用且无终止指令 | `completed` | — |

**finish 指令的三种识别风格**（`containsFinishCommand`）：

| 风格 | 判据 |
|---|---|
| DSL | `finish(` 或 `finish (` |
| JSON | 同时含 `"action"` 与 `"finish"` |
| 标签 | 同时含 `<answer>` 与 `finish` |

**三级闸门**：

| 闸门 | 值 | 位置 | 作用范围 |
|---|---|---|---|
| `maxSteps` | 50 | `RootNode.DEFAULT_MAX_STEPS` | ReAct 循环总步数 |
| `maxToolCalls` | 200 | `RootNode.DEFAULT_MAX_TOOL_CALLS` | 整个会话工具调用总数 |
| `maxToolCallsPerRound` | 10 | `RootNode.DEFAULT_MAX_TOOL_CALLS_PER_ROUND` | 单轮工具调用数 |
| ADK `maxSteps` | 20 | `ssh-agent.yml` `chat-model.max-steps` | ADK 单 Agent 内部循环 |

> ⚠️ **两套独立闸门未对齐**（50 vs 20），见 [§12.1 R-A3](12-风险点与验证手段.md#121-风险清单-a装配与工具链侧)。

## 4.8 Domain 层依赖

| 依赖 | 用途 |
|---|---|
| `DefaultArmoryFactory` | 取 `AiAgentRegisterVO`（含 `Runner`、`OpenAiApi`、`ChatModelName`） |
| `IPromptService` | 里程碑检测 + 动态 Prompt 构建（第五章） |
| `IChatContextService` | 历史裁剪（`trimHistory`）+ 工具结果摘要（`pushToolResult`）+ 上下文清理 |
| `IIntentService` | 意图识别（`classify`）+ 反馈回路（`reportFeedback`）+ 任务态维护 |
| `ILongTermMemoryService` | 消息落库 + 长期记忆提取（用户偏好 / 环境事实 / 排查经验） |
| `SshExecuteAdkTool` | 手动执行分支的工具调用 + ThreadLocal 终端会话绑定 |
| `DefaultReActFactory.DynamicContext` | 循环状态容器 |

## 4.9 `AiCallNode` 的完整执行序

```
1.  取 AiAgentRegisterVO（agentId → Runner）
2.  取最新用户消息（首轮用 request.message，后续从 history 倒序找 user 消息）
3.  【意图识别】configure(OpenAiApi) → classify() → 写回 currentIntent/currentIntentResult
               → syncTaskStateAfterClassification()（CONTINUE 续接 / 新任务创建 / 覆盖）
4.  重置本轮缓冲（resetRoundBuffers + resetRoundToolCalls）
5.  【历史裁剪】trimHistory(messageHistory, 8000) → 回写
6.  【终端会话绑定】显式 terminalSessionId 优先，否则回退会话绑定
7.  【动态 Prompt】buildEnrichedMessage() → detectAndRecordMilestone(user)
8.  【落库】longTermMemoryService.saveUserMessage()（仅首轮，避免循环重复写入）
9.  构建 Content(role=user, parts=[enrichedMessage])
10. 重置 stopReason / errorMessage
11. 【调用 ADK Runner】runAsync(...).blockingIterable().iterator()  ← 事件流在此展开
      11.1 文本事件：event.stringifyContent() → sendTextEvent → 累积 assistantContent
      11.2 stateDelta 检测：跳过 "REMOVED" → resolveToolName → formatStateValue
           → 记录 toolCall/toolResult → sendToolCallEvent + sendToolResultEvent
           → 计数 → recordExecutedCommand → detectAndRecordMilestone(tool)
           → pushToolResult → handleIntentFeedback（意图重分类）
      11.3 assistant 内容追加到 messageHistory
    finally: clearCurrentTerminalSession()
12. 步数统计（incrementStep → result.setTotalSteps）
13. 助手回复落库（saveAssistantMessage）
14. 发送 round_end 事件
15. 路由（本轮有工具调用 → ToolCallNode；否则 → LoopDecisionNode）
```

> 🔑 **最核心的工程细节**：ADK 的 `SpringAI(ChatModel).call()` **会自动执行工具**，
> 导致 `event.functionCalls()` 永远为空。**必须**从 `event.actions().stateDelta()` 检测工具执行结果——
> 这是 ADK 自动执行模式下的唯一可行的结果提取路径。

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[三、前后端对接整体架构](03-前后端对接整体架构.md) ｜ 下一章：[五、ReAct 动态 Prompt 上下文增强](05-动态Prompt上下文增强.md)
