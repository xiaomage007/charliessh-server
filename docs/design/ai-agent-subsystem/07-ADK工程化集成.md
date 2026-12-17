# 七、ADK 工程化集成

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[六、上下文治理与消息裁剪](06-上下文治理与消息裁剪.md) ｜ 下一章：[八、意图识别与反馈回路](08-意图识别与反馈回路.md)

> 本章对应架构图 **2-6-ai-case-ReAct-adk-session-context-reactor.png**：
> 「CharlieSSH 智能体工程整体架构图」——启动装配层 + 运行时执行层。

## 7.1 目标与职责边界

> **图上原话**：让 ADK 专注模型推理和工具自动执行，让业务层专注上下文、会话、SSE 事件和渲染。

```
┌──────────────────────────────────────────────────────────────────────┐
│  职责边界（工程化的核心）                                              │
│                                                                      │
│  ADK 框架负责           │  业务层负责                                │
│  ─────────────────────  │  ─────────────────────                     │
│  模型推理（LLM 调用）    │  上下文（环境/任务/记忆/里程碑）              │
│  工具自动执行（Function）│  会话治理（净化、限流、修剪）                │
│  Agent 编排（Agent 图）  │  SSE 事件与渲染                            │
│                        │  意图识别与反馈回路                          │
│                                                                      │
│  ⚠️ Case 层【不自己做 LLM 推理】，只负责上下文、事件、结果编排         │
└──────────────────────────────────────────────────────────────────────┘
```

**三条边界原则**：

| # | 原则 | 落地 |
|---|---|---|
| 1 | **装配期负责「把 Agent 和 Runner 准备好」，运行期不重复创建** | `AiAgentRegisterVO` 以 `agentId` 为 Bean 名常驻容器 |
| 2 | **Case 层不自己发 LLM 请求** | `AiCallNode` 只调 `runner.runAsync()`，LLM 调用由 ADK `SpringAI(ChatModel)` 发起 |
| 3 | **ADK 在一次 `runAsync()` 中会自动完成「模型判断 → 工具调用 → 结果反馈 → 再判断」** | ReAct 编排层**不接管** ADK 内部循环，只做编排、采集、渲染 |

## 7.2 启动装配层（应用启动时一次性完成）

```
agent/*.yml
   │  定义 agent、model、instruction、tools、workflow
   ▼
DefaultArmoryFactory
   │  负责按配置触发装配链
   ▼
Armory Node 链
   RootNode → AiApiNode → ChatModelNode → AgentNode → AgentWorkflowNode → RunnerNode
   ▼
CustomRunnerFactory
   │  创建自定义 Runner，替换默认 InMemoryRunner 三大模式
   ▼
AiAgentRegisterVO
   │  持有 appName、agentId、Runner，按 agentId 注册为 Spring Bean
   ▼
最终装配产物：Runner = BaseAgent + Plugins + Custom Session + Custom Memory
```

### 7.2.1 `CustomRunnerFactory`：Runner 的接管点

```java
@Component
public class CustomRunnerFactory {

    @Resource private CustomAdkSessionService customAdkSessionService;
    @Resource private CustomAdkMemoryService customAdkMemoryService;

    public Runner create(BaseAgent baseAgent, String appName, List<BasePlugin> plugins) {
        return Runner.builder()
                .agent(baseAgent)
                .appName(appName)
                .artifactService(new InMemoryArtifactService())
                .sessionService(customAdkSessionService)   // ← 接管 Session
                .memoryService(customAdkMemoryService)     // ← 接管 Memory
                .plugins(plugins)
                .build();
    }
}
```

> **关键**：`Runner.builder()` 是**唯一**的 Runner 创建入口。
> 接管 Session / Memory 后，ADK 内部的一切会话读写都走本项目的实现。

### 7.2.2 `AiAgentRegisterVO` 字段

| 字段 | 说明 |
|---|---|
| `appName` | 应用名（`sshAgent`） |
| `agentId` | 智能体 ID（`100000`），同时是 **Spring Bean 名** |
| `agentGroup` | `Map<agentName, BaseAgent>`，含父/子 Agent |
| `runner` | `Runner`（基类类型） |
| `openAiApi` | `OpenAiApi`，供意图分类器、规划器复用同一渠道 |
| `chatModelName` | 模型名（`MiniMax-M3`） |

## 7.3 `CustomAdkSessionService`：会话「净化器 + 限流器 + 修剪器」

### 7.3.1 为什么自己接管 Session

> 类注释原文要点：业务层已经做了动态 Prompt 上下文增强，例如
> ```
> [系统环境]
> [最近执行的命令]
> [关键事件]
> ---
> 用户原始问题
> ```
> 这类「富化消息」适合发给模型做推理，但**并不适合再被 ADK 原样存回 Session**。

直接回灌会带来 4 个典型问题：

| # | 问题 | 后果 |
|---|---|---|
| 1 | 用户原始问题被动态后缀污染 | 下一轮取历史时，用户输入带着上一次的 `[系统环境]`，语义失真 |
| 2 | 相同上下文在业务层和框架层**重复保存** | 内存翻倍 |
| 3 | tool / assistant 长文本让 Session 持续膨胀 | 内存与取历史成本持续上升 |
| 4 | 对话轮次越来越长 | 后续取历史成本越来越高 |

### 7.3.2 六项有意识的简化

| # | 简化策略 |
|---|---|
| 1 | 只保留**运行期轻量 Session**，**不做持久化落库** |
| 2 | 不保存完整原文历史，只保存「够用」的**净化后历史** |
| 3 | **不把动态 Prompt 后缀原样写回 Session**，避免上下文重复 |
| 4 | 按类型**截断** tool / assistant 文本 |
| 5 | 只保留最近 `MAX_TURNS` 轮、最多 `MAX_EVENTS` 条 |
| 6 | 只同步 event 中真正有价值的 `stateDelta`，维持最新运行态 state |

### 7.3.3 关键限额

| 常量 | 值 | 作用对象 |
|---|---|---|
| `MAX_EVENTS` | 20 | Session 内最多保留的 event 条数，防止框架层历史无限膨胀 |
| `MAX_ASSISTANT_TEXT` | 2000 | assistant / model 文本最大保留长度 |
| `MAX_TOOL_TEXT` | 1000 | tool 结果文本最大保留长度 |
| `MAX_TURNS` | 见源码 | 最多保留的用户轮次数（**轮次**比「消息条数」更自然的对话单位） |

> 🔑 **一句话**：它不是「1:1 复刻 ADK 原生 Session 语义」，
> 而是放在 ADK Session 前面的**一道净化器 + 限流器 + 修剪器**——
> 目标是让框架层会话**干净、轻量、可控**，避免与业务侧上下文管理重复打架。

## 7.4 `CustomAdkMemoryService`：职责边界收口

**空实现**（有意为之）：

```java
@Component
public class CustomAdkMemoryService implements BaseMemoryService {

    @Override
    public Completable addSessionToMemory(Session session) {
        return Completable.complete();     // 不写入
    }

    @Override
    public Single<SearchMemoryResponse> searchMemory(String appName, String userId, String query) {
        return Single.just(SearchMemoryResponse.builder()
                                               .memories(ImmutableList.of())   // 恒为空
                                               .build());
    }
}
```

> 类注释原文：*「Memory 先空实现，把长期记忆能力留给后续专门设计。」*

**为什么不开启 ADK Memory**：

| # | 问题 | 说明 |
|---|---|---|
| 1 | **边界不清** | 到底是业务层上下文说了算，还是 ADK Memory 说了算？ |
| 2 | **重复污染** | 动态 Prompt、工具结果、模型回答可能被 Memory 再次召回，形成**隐式回灌** |

> 本项目的长期记忆**全部由业务层 `LongTermMemoryService` 承担**（见[第九章](09-长期记忆与召回.md)），
> ADK Memory 只作为占位实现存在，未来若要接入向量检索，需重新划清边界。

## 7.5 运行时执行层（每个用户请求都会经过）

```
前端 / 控制台
   │  发送 chat_stream / chat 请求，接收 SSE 文本、工具事件、最终结果
   ▼
Trigger 层 ── AgentServiceController
   │  负责 HTTP 入参、SSE 发射器、异常封装
   ▼
Case 层 ── AIAgentReActServiceCase
   │  创建 DynamicContext 和 SSE 线程，启动 ReAct 编排链
   ▼
Domain 装配产物读取
   │  DefaultArmoryFactory.getAiAgentRegisterVO(agentId)
   │  Case 层按 agentId 取 Runner
   ▼
┌───────────────────────────────────────────────────────┐
│  ADK 运行时（模型推理 + 工具自动执行）                  │
│                                                       │
│  Runner ──► LlmAgent ──► SpringAI ChatModel           │
│  接收 userId / sessionId / userContent                │
│  向外发出 Event 流                                    │
│                                                       │
│            工具声明                                   │
│               │                                       │
│               ▼                                       │
│        FunctionTool(SSH)  把 executeCommand 暴露给模型 │
└───────────────────────────────────────────────────────┘
        │ Event / stateDelta
        ▼
┌───────────────────────────────────────────────────────┐
│  ReAct 编排链（业务侧负责编排、采集、渲染，              │
│               不接管 ADK 内部工具自动循环）              │
│  RootNode → AiCallNode → ToolCallNode →               │
│  LoopDecisionNode → UserFeedbackNode                 │
└───────────────────────────────────────────────────────┘
        │
        ▼
SSH 工具执行链
  SshExecuteAdkTool → ISshTerminalService → 远程 SSH 主机
  读取 terminalSessionId、执行命令、返回 output / error
```

### 7.5.1 数据回流的三个通道

| 通道 | 方向 | 用途 |
|---|---|---|
| `Event` 流 | ADK → Case 层 | 文本增量、工具执行痕迹 |
| `stateDelta` | ADK → Case 层 | **工具执行结果**（`outputKey` 对应的值） |
| `命令输出 / 错误建议` | SSH 主机 → Case 层 | 写入 `DynamicContext`，供下一轮 Prompt 与记忆提取 |

## 7.6 设计要点小结

| # | 要点 |
|---|---|
| 1 | **Prompt / Context / Session 的收口，是为了避免「重复回灌」**——动态后缀进 Prompt 但不回灌 Session，长期记忆只由业务层管 |
| 2 | **装配期必须做对，运行期只做编排**——Agent/Runner 一次装配好，运行期不重建 |
| 3 | **ADK 内部自动执行工具，是 Case 层不能重复执行工具的原因**——`ToolCallNode` 只做观测与补偿 |
| 4 | **工具只能通过 FunctionTool 间接调用**——`SshExecuteAdkTool` 的 SSH 能力由 ADK 的 FunctionTool 声明暴露，模型通过函数调用触达 |

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[六、上下文治理与消息裁剪](06-上下文治理与消息裁剪.md) ｜ 下一章：[八、意图识别与反馈回路](08-意图识别与反馈回路.md)
