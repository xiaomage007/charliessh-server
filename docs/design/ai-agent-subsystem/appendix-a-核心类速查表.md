# 附录 A：核心类速查表

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[十二、风险点与验证手段](12-风险点与验证手段.md) ｜ 下一章：[附录 B：相关文档](appendix-b-相关文档.md)

## A.1 装配与工具链

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `ChatService` | domain | AI 对话编排、消息处理、事件流 | `handleMessageStream(...)` |
| `DefaultArmoryFactory` | domain | Agent 装配工厂 + `DynamicContext` | `getAiAgentRegisterVO(agentId)` |
| `AiAgentRegisterVO` | domain | 装配产物（Bean 名 = agentId） | `getRunner()` / `getOpenAiApi()` / `getChatModelName()` |
| `RootNode`（armory） | domain | 装配策略树入口 | `doApply()` |
| `AiApiNode` / `ChatModelNode` | domain | 构建 `OpenAiApi` / `ChatModel`（含 `reasoningEffort`） | `doApply()` |
| `AgentNode` | domain | 构建 `LlmAgent` + 注册工具 + **两段循环装配派发工具** | `doApply()` / `buildAgentTools()` |
| `AgentWorkflowNode` | domain | loop/parallel/sequential 路由 | `get()` |
| `RunnerNode` | domain | 构建 `Runner` + 注册 `AgentCatalog` | `doApply()` |
| `CustomRunnerFactory` | domain | 接管 Runner 装配入口 | `create(baseAgent, appName, plugins)` |
| `CustomAdkSessionService` | domain | ADK Session 净化器 + 限流器 + 修剪器 | `appendEvent(...)` / `closeSession(...)` |
| `CustomAdkMemoryService` | domain | ADK Memory **空实现**（职责边界收口） | `addSessionToMemory` / `searchMemory` |
| `SshExecuteAdkTool` | domain | **SSH 命令执行 ADK 工具** | `executeCommand(command)` / `setCurrentTerminalSession` / `getCurrentSession` / `clearCurrentTerminalSession` |
| `DangerousCommandDetector` | domain | 危险命令规则引擎 | `detect(command)` |
| `MyTestPlugin` | domain | ADK 插件：全链路可观测日志 | `beforeToolCallback` / `afterModelCallback` |

## A.2 ReAct 编排层

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `IAIAgentReActServiceCase` | case | ReAct 用例层对外接口 | `chat(...)` / `chatStream(...)` |
| `AIAgentReActServiceCase` | case | ReAct 用例层实现 | `chat(...)` / `chatStream(...)` |
| `DefaultReActFactory.DynamicContext` | case | ReAct 循环状态容器 | `incrementStep()` / `resetRoundBuffers()` / `addRecentCommand()` |
| `AbstractAIAgentReActSupport` | case | 节点基类：路由 / SSE / 终端绑定 | `getBean(...)` / `sendTextEvent(...)` / `sendRoundEndEvent(...)` |
| `RootNode`（case） | case | ReAct 链起点 | `doApply()` |
| `AiCallNode` | case | **ReAct 循环核心** | `doApply()` / `buildEnrichedMessage(...)` / `handleIntentFeedback(...)` |
| `ToolCallNode` | case | 工具结果观测与记忆提取 | `doApply()` / `handleAdkToolResults(...)` |
| `LoopDecisionNode` | case | 终止条件判定与路由 | `doApply()` / `get()` |
| `UserFeedbackNode` | case | 结果组装与资源清理 | `doApply()` |

## A.3 上下文与 Prompt

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `IChatContextService` / `ChatContextService` | domain | 上下文聚合核心 | `buildPromptContext(...)` / `trimHistory(...)` / `pushToolResult(...)` / `clearSessionContext(...)` |
| `IContextProvider` | domain | 上下文采集 Provider 契约 | `provide(...)` / `getOrder()` / `enabled()` |
| `TerminalStateProvider` | domain | 环境采集（order 10；产出 osInfo/currentUser/currentDirectory/uptime） | `provide(...)` |
| `TaskProvider` | domain | 任务态采集（order 20） | `provide(...)` |
| `LongTermMemoryProvider` | domain | 长期记忆召回（order 25） | `provide(...)` / `buildQuery(...)` |
| `MilestoneProvider` | domain | 里程碑采集（order 30） | `provide(...)` |
| `ToolResultProvider` | domain | 工具结果缓存（order 40） | `pushResult(...)` / `clear(...)` |
| `IMessageReducer` / `HybridReducer` | domain | 混合裁剪（交集 + 保底 2 组） | `reduce(messages, tokenBudget)` |
| `PriorityReducer` | domain | 重要性优先裁剪 | `reduce(...)` / `inferPriority(...)` |
| `SlidingWindowReducer` | domain | 时效性优先裁剪（窗口 20 组） | `reduce(...)` |
| `IPromptService` / `PromptService` | domain | 动态 Prompt 领域能力 | `buildEnrichedMessage(...)` / `detectAndRecordMilestone(...)` |
| `DynamicPromptBuilder` | domain | 上下文 → 文本拼装 | `buildMessageSuffix(ctx)` / `build(base, ctx)` |
| `MilestoneTracker` | domain | 里程碑识别与存储 | `detectAndRecord(...)` / `getRecent(...)` |
| `PromptContextVO` / `MilestoneVO` | domain | 上下文 / 里程碑 值对象 | — |

## A.4 意图识别

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `IIntentService` / `IntentService` | domain | 意图识别编排（缓存 / 降级 / 裁决） | `classify(...)` / `reportFeedback(...)` / `getTaskState(...)` |
| `IIntentClassifier` | domain | 分类器契约 | `classify(message, context)` |
| `RuleIntentClassifier` | domain | 规则分类器（< 1ms，8 条规则） | `classify(...)` |
| `LLMIntentClassifier` | domain | LLM 分类器（100~500ms） | `classify(...)` / `parseResponse(...)` |
| `ContextTracker` | domain | 会话上下文（窗口 10 / TTL / 惰性创建） | `getContext(...)` / `recordFeedback(...)` / `updateContext(...)` |
| `IntentTypeEnumVO` | domain | 13 种意图枚举 | — |
| `IntentRuleVO` | domain | 意图规则（关键词 + 正则） | — |
| `IntentResultVO` / `ConversationContextVO` / `TaskStateVO` | domain | 意图结果 / 会话上下文 / 任务态 | — |

## A.5 长期记忆

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `ILongTermMemoryService` / `LongTermMemoryService` | domain | 记忆写入 / 召回 / 摘要 | `recordUserMessage(...)` / `recordToolObservation(...)` / `recordAssistantConclusion(...)` / `queryRelevantMemories(...)` / `buildMemorySummary(...)` |
| `ILongTermMemoryRepository` | domain | 记忆仓储抽象 | `saveOrUpdate(...)` / `queryRecentByUserId(...)` |
| `LongTermMemoryEntity` | domain | 记忆实体（4 种类型） | — |
| `IChatHistoryRepository` | domain | 消息 / 里程碑持久化 | `saveMessage(...)` / `saveMilestone(...)` / `getRecentMilestones(...)` |

## A.6 子智能体派发

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `SubAgentDispatchTool` | domain | 单 Agent 派发工具（工具名 = 子 Agent 名） | `runAsync(args, toolContext)` |
| `BatchSubAgentDispatchTool` | domain | 批量派发工具（DAG + 并发 + failFast） | `runAsync(...)` |
| `DynamicPlanDispatchTool` | domain | 动态规划派发工具（先规划后派发） | `runAsync(...)` |
| `PlannerAgentBuilder` | domain | STEP1 规划器（独立 LLM，60s 超时） | `plan(openAiApi, modelName, request, allowedAgents)` |
| `PlanParser` | domain | STEP2 解析（白名单 / 非空校验） | `parse(content, allowedAgents)` |
| `PlanValidator` | domain | STEP3 校验（数量 / 重复 / 依赖 / 环） | `validate(plan, maxTasks)` |
| `DynamicAgentOrchestrator` | domain | STEP4 DAG 编排（信号量 + 状态机） | `execute(context, plan)` |
| `SubAgentDispatchService` | domain | 子 Agent 执行（超时 + 重试 + 退避） | `execute(context, task)` |
| `AgentCatalog` | domain | 子 Agent 注册中心 | `register(...)` / `find(...)` / `findByName(...)` |
| `AgentExecutionContext` / `DynamicTask` / `DynamicTaskPlan` / `TaskStatus` | domain | 派发上下文 / 任务 / 计划 / 状态机 | — |

## A.7 触发器与契约

| 类 | 模块 | 职责 | 关键方法 |
|---|---|---|---|
| `AgentServiceController` | trigger | AI 对话 HTTP 入口 | `chatStream(...)` / `chat(...)` / `createSession(...)` |
| `SshTerminalController` | trigger | 终端会话 HTTP 入口 | `open/exec/write/read/resize/close` |
| `ReActEventDTO` / `ReActResultDTO` / `ChatRequestDTO` | api | SSE 事件 / 最终结果 / 请求契约 | — |
| `AiAgentAutoConfig` | app | 启动时装配 Agent | `onApplicationEvent(ApplicationReadyEvent)` |
| `AiAgentAutoConfigProperties` | domain | 绑定 `ai.agent.config` 配置 | `getTables()` |

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[十二、风险点与验证手段](12-风险点与验证手段.md) ｜ 下一章：[附录 B：相关文档](appendix-b-相关文档.md)
