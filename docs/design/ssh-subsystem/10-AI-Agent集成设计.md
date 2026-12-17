# 十、AI Agent 集成设计

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[九、SSH 安全命令检测体系](09-SSH安全命令检测体系.md) ｜ 下一章：[十一、非功能性设计](11-非功能性设计.md)

> 📚 本章描述 AI Agent 与 SSH 的**接入契约**。AI 侧的完整设计（Agent 装配全流程、ADK 框架映射、
> ReAct 节点链、动态 Prompt 上下文增强、前后端对接）详见上位文档
> **[《CharlieSSH AI Agent 与 ReAct 编排 架构设计说明书》](../ai-agent-react-architecture.md)**（对应图 2-1 ~ 2-4）。

## 10.1 智能体装配链路

```
application.yml (profiles: dev)
   └─ application-dev.yml: spring.config.import: classpath:agent/ssh-agent.yml
         └─ AiAgentAutoConfigProperties (@ConfigurationProperties("ai.agent.config"))
               └─ AiAgentAutoConfig.onApplicationEvent(ApplicationReadyEvent)
                     └─ armoryService.acceptArmoryAgents(tables.values())
                           └─ AgentNode  → LlmAgent.builder()
                                                 .name("sshOperator")
                                                 .instruction(...)
                                                 .outputKey("ssh_result")
                                                 .tools([FunctionTool.executeCommand])
                                                 .maxSteps(20)
                           └─ RunnerNode → InMemoryRunner
```

**`ssh-agent.yml` 关键配置**

| 配置项 | 值 | 说明 |
|---|---|---|
| `agent-id` | `100000` | 字符串型智能体 ID |
| `ai-api.base-url` | `https://api.nengpa.com` | OpenAI 兼容网关 |
| `chat-model.model` | `MiniMax-M3` | — |
| `chat-model.max-steps` | `20` | **单轮对话内**模型推理 + 工具调用循环上限 |
| `tool-mcp-list` | **全部注释** | MCP 工具未启用 → 当前 Agent **只有 `executeCommand` 一个工具** |
| `tool-skills-list` | **全部注释** | `resources/agent/skills/` 下的 pdf、battle-plan 未挂载 |
| `agents[0].name` | `sshOperator` | — |
| `agents[0].output-key` | `ssh_result` | ADK 把工具结果写入 `stateDelta["ssh_result"]` |
| `runner.plugin-name-list` | `[myTestPlugin]` | 指向 `MyTestPlugin` |

## 10.2 `executeCommand` 工具定义

```java
// 注册（AgentNode）
FunctionTool sshTool = FunctionTool.create(sshExecuteAdkTool, "executeCommand");
builder.tools(adkTools);

// 工具方法签名
public Map<String, Object> executeCommand(
        @Annotations.Schema(name = "command",
            description = "要执行的 Shell 命令，如: ls -la, apt install docker.io, docker --version")
        String command);
```

| 项 | 值 |
|---|---|
| 工具名 | `executeCommand` |
| 参数 schema | 单个 string 型参数 `command`（由 `@Annotations.Schema` 反射生成） |
| 返回类型 | `Map<String, Object>`（结构化） |
| 输出键 | `ssh_result`（ADK `outputKey`） |

## 10.3 工具执行流程（8 步）

```
① 取 terminalSessionId
     getCurrentSession()  ← InheritableThreadLocal
     ↓ 为空则回退
     sessionTerminalSessionId  ← 会话级 volatile 变量（线程池场景兜底）
     ↓ 仍为空
     return {success:false, output:"未绑定 SSH 终端会话。请先打开 SSH 终端连接。"}

② 危险命令检测
     dangerCheck = dangerousCommandDetector.detect(command)
     if blocked → return 结构化拦截响应（不下发命令）

③ 风险告警判定
     dangerWarned = riskLevel.weight >= MEDIUM.weight
     → 放行执行，响应追加 warning 字段

④ 会话存在性检查
     if (!sessionExists(id)) → return {success:false, output:"SSH 终端会话不存在或已关闭: "+id}

⑤ 执行（exec 通道）
     result = sshTerminalService.executeCommand(id, command, execTimeoutSeconds)   // 默认 60s

⑥ 输出截断
     truncateOutput()：上限 maxOutputLength(4000，下限 500)，保留头 70% + 尾 30%

⑦ 成功判定
     success = result.isSuccess()
     if (exitCode < 0 && !timeout) → success = isExecutionSuccessful(rawOutput, command)   // 关键词兜底

⑧ 组装响应
```

**响应 Map schema**

| 场景 | 字段 |
|---|---|
| 成功 | `command`, `output`, `success`, `exitCode`（+ `warning` 若告警放行） |
| 超时 | 追加 `timeout=true` + `suggestion`（提示命令可能阻塞，建议后台化或调大超时） |
| 失败 | 追加 `suggestion`（`analyzeError` 生成的 14 级优先级诊断建议） |
| 被拦截 | `success=false`, `blocked=true`, `command`, `riskLevel`, `ruleId`, `category`, `output`, `suggestion` |
| 异常 | `success=false`, `output="命令执行异常: "+msg`, `command` |

## 10.4 输出截断策略

```java
int limit = Math.max(maxOutputLength, 500);   // 上限可配，下限 500
int headLength = (int) (limit * 0.7);          // 头 70%
int tailLength = limit - headLength;           // 尾 30%
return output.substring(0, headLength)
     + "\n...[输出过长，中间 " + (output.length() - limit) + " 字符已省略]...\n"
     + output.substring(output.length() - tailLength);
```

**保头保尾的理由**：头部通常是命令的正常输出，尾部通常是真正的报错原因，中间部分用省略号标记——既不撑爆模型上下文，又不丢掉关键信息。

## 10.5 成功判定的两级机制

**第一级：退出码优先**（`TerminalExecResult.isSuccess()`）

```
timeout=true            → 失败
exitCode >= 0           → exitCode == 0
exitCode < 0（未知）    → stderr 为空才算成功
```

**第二级：关键词兜底**（仅当 `exitCode < 0 && !timeout` 时启用）

归一化三步：
1. 去掉 ANSI 控制序列；
2. **去掉命令回显**（仅当命令后面紧跟 `\r`/`\n` 时才认定为回显，避免误删真实输出）；
3. 转小写。

然后：
- **退出码正则优先**（`exit code|exit status|exited with code|return code` + 数字），命中非 0 立即判失败（避免 `exit code: 0` 被误判）；
- **约 200 个错误特征词**，分 8 类：① 命令/文件/资源不存在 ② 权限/认证 ③ 参数/用法/语法 ④ 资源/容量/存储 ⑤ 网络/连接 ⑥ 进程/崩溃/退出码 ⑦ 通用错误 ⑧ **中文输出**（错误、失败、异常、超时、找不到、权限不足……）。

**回显剔除的必要性**（代码注释原文要点）：执行 `grep error a.txt` 时输出里含 "error"，执行 `cat makefile` 时输出里含 "makefile"，不剔除就会把「命令自身携带的关键词」误判成错误。

## 10.6 错误诊断建议生成器（`analyzeError`）

14 级优先级，**越具体越优先**：

| 优先级 | 依据 | 建议要点 |
|---|---|---|
| 0 | `exitCode == 127` | 命令不存在：核对拼写 / `which` / 安装 / 绝对路径 |
| 0 | `exitCode == 126` | 存在但不可执行：查权限 / `chmod +x` / `sudo` |
| 0 | `exitCode > 128` | 被信号 N 终止：查 OOM / 是否需要 tty / 是否被 Ctrl+C |
| 0 | `exitCode > 0` | 通用非 0：看输出最后几行 / 加调试参数 |
| 1 | SSH 认证/免密 | 用户名认证方式 / `authorized_keys` 600 / `ssh-keygen -R` / 封禁等待 |
| 2 | 命令不存在 | 拼写 / 包管理器 / `echo $PATH` / 容器内绝对路径 |
| 3 | 文件目录不存在 | `ls`/`pwd` / 大小写 / 绝对路径 |
| 4 | 权限不足 | `sudo` / `ls -l` / 用户组 / 容器内 root ≠ 宿主 root |
| 5 | 参数用法错误 | `--help` / 参数顺序 / 版本支持 |
| 6 | 语法解析错误 | 引号配对 / 管道重定向 / 拆步执行 / 转义 |
| 7 | 网络连接失败 | 服务状态 / `ss -lntp` / 防火墙 / `ping`/`nc` / `/etc/resolv.conf` |
| 8 | 资源磁盘占用 | `df -h` / `free -h` / `lsof` / 只读挂载 |
| 9 | 进程崩溃 | `echo $?` / `dmesg` / `gdb` / Ctrl+C |
| 10 | 容器/Docker | `systemctl status docker` / `docker images` / `docker login` |
| 11 | systemd 服务 | `list-unit-files` / `status` / `journalctl -u` |
| 12 | 通用失败 | 看最后几行 / 服务是否启动 / 详细日志 |
| 13 | 兜底 | `lastMeaningfulLine(output)`（去 ANSI、空行，长度上限 300） |

## 10.7 终端会话的跨线程传递

**问题**：`terminalSessionId` 在 HTTP/Agent 入口线程确定，而 ADK 的 Runner、LLM 调用、工具执行可能在**它自己创建的线程**里跑，工具方法拿不到入口的局部变量。

**方案**：`InheritableThreadLocal` + 会话级 volatile 兜底。

```java
private static final InheritableThreadLocal<String> currentTerminalSession = new InheritableThreadLocal<>();
private static volatile String sessionTerminalSessionId;
```

| 方法 | 行为 |
|---|---|
| `setCurrentTerminalSession(id)` | `currentTerminalLocal.set(id)` + `sessionTerminalSessionId = id` |
| `getCurrentSession()` | `currentTerminalLocal.get()` |
| `clearCurrentTerminalSession()` | `remove()` + `sessionTerminalSessionId = null` |

**三条必须记住的结论**（源自类注释）：

| # | 结论 | 本项目的应对 |
|---|---|---|
| ① | 继承只发生**一次**，时点是子线程 `new` 的瞬间 | `set` 必须早于线程创建 → Controller 在 HTTP 线程中 set，ADK 侧在 `Flowable.defer` 中再 set 一次 |
| ② | **线程池场景完全失效**（worker 提前创建并复用，读到的是上一个任务残留） | 用 `sessionTerminalSessionId`（会话级 volatile）兜底；或改用 TTL / `TaskDecorator`；最稳妥是显式传参 |
| ③ | **必须 `remove()`** | 否则线程复用会让下一个请求读到上一个请求的 sessionId，**命令发到别人的服务器上执行——这是安全问题** |

> 代码注释明确写出：不清理会导致「命令被发到【别人的服务器】上执行」。

## 10.8 ReAct 编排层（用例层）

**节点链**

```
RootNode ──► AiCallNode ──┬──► ToolCallNode ──► LoopDecisionNode
                ▲          │                          │
                │          └──────────────────────────┤
                │                                     ▼
                └────（循环，无终止条件）──── UserFeedbackNode（收尾）
```

| 节点 | Bean 名 | 职责 |
|---|---|---|
| `RootNode` | `reactRootNode` | 终端会话双重绑定（ThreadLocal + 会话映射）、初始化上下文、重置历史、记录原始任务 |
| `AiCallNode` | `reactAiCallNode` | 意图识别 → 历史裁剪 → 动态 Prompt → 调用 ADK Runner → 事件处理 → 反馈回路 |
| `ToolCallNode` | `reactToolCallNode` | **观测与整理**：补全 ADK 自动执行模式下缺失的 `messageHistory` 写入 |
| `LoopDecisionNode` | `reactLoopDecisionNode` | 终止条件判定 + 循环路由 |
| `UserFeedbackNode` | `reactUserFeedbackNode` | 组装最终结果 + 清理会话级资源（解绑终端会话、清上下文、清里程碑） |

**循环上限**

| 闸门 | 值 | 位置 |
|---|---|---|
| `maxSteps` | 50 | `RootNode.DEFAULT_MAX_STEPS` |
| `maxToolCalls` | 200 | `RootNode.DEFAULT_MAX_TOOL_CALLS` |
| `maxToolCallsPerRound` | 10 | `RootNode.DEFAULT_MAX_TOOL_CALLS_PER_ROUND` |
| ADK `maxSteps` | 20 | `ssh-agent.yml` `chat-model.max-steps` |

> ⚠️ **两套独立闸门未对齐**，见 [§12](12-风险点与改进建议.md) 风险 R24。

**ReAct 状态容器**：`DefaultReActFactory.DynamicContext`，承载会话信息、消息历史（`messageHistory` / `currentToolCalls` / `currentToolResults` / `executedToolCalls`）、循环状态（`currentStep` / `totalToolCallCount` / `roundToolCallCount`）、AI 响应缓冲（`assistantContent` / `assistantReasoning`）、中断与结果（`stopReason` / `errorMessage` / `result`）、以及 `recentCommands`（上限 20）、`currentIntent` / `currentIntentResult`。

> 📚 节点链的完整设计（路由机制、`DynamicContext` 字段全表、SSE 事件契约、`AiCallNode` 完整执行序）
> 见[《AI 文档》第四章](../ai-agent-subsystem/04-ReAct-Case编排层.md)。

**关键机制：工具结果从 `stateDelta` 提取**

> 类注释原文：*「SpringAI 的 ChatModel.call() 自动执行工具，导致 `event.functionCalls()` 永远为空。修复方案：从 `event.actions().stateDelta()` 检测工具执行结果。」*

```java
private static final Map<String, String> STATE_DELTA_TOOL_MAPPING = Map.of("ssh_result", "executeCommand");
```

**终止条件**（`LoopDecisionNode`，按判定顺序）

| # | 条件 | stopReason |
|---|---|---|
| 1 | 已有 stopReason | 保持原值 |
| 2 | `step >= maxSteps(50)` | `max_step` |
| 3 | `totalToolCalls >= maxToolCalls(200)` | `max_tool_calls` |
| 4 | assistant 内容含 finish 指令 | `finish` |
| 5 | `errorMessage != null` | `error` |
| 6 | 本轮有工具调用 | — → 回到 `AiCallNode` 循环 |
| 7 | 无工具调用且无终止指令 | `completed` |

## 10.9 意图识别与反馈回路

**两级分类器 + LRU 缓存**

```
classify(sessionId, userId, message)
  ├─ 缓存命中（TTL 5min，LRU 200 条，键 = sessionId + message.hashCode）→ 直接返回
  ├─ 连续失败 ≥ 2 → 跳过规则层，直接 LLM
  └─ 否则：
       ① RuleIntentClassifier（<1ms）→ conf ≥ 0.8 采用
       ② 否则 LLMIntentClassifier（100~500ms）→ conf ≥ 0.5 采用，否则回退规则结果
```

**规则分类器打分公式**

```
关键词命中（hits>0）: + min(0.7, 0.5 + (hits-1)*0.1)
正则命中:              +0.2
上下文加权（最近意图含同意图）: +0.1
总分封顶 1.0
```

`COMPOUND_THRESHOLD = 0.5`：≥2 个意图得分 ≥0.5 → `COMPOUND`。

**8 条规则意图**

| 意图 | 关键词（节选） | 正则（节选） |
|---|---|---|
| DIAGNOSE 诊断问题 | 挂了、宕机、502、OOM、报错、超时、crash | `为什么.*(挂\|报错\|失败)`、`排查.*问题` |
| CONFIGURE 配置修改 | 配置、参数、调优 | `修改.*(conf\|cfg\|yml\|xml)` |
| DEPLOY 部署操作 | 部署、发布、回滚、上线 | `(发布\|部署).*版本` |
| MONITOR 监控查看 | 查看、日志、cpu、内存、磁盘、top | `tail.*log` |
| SECURITY 安全相关 | 防火墙、iptables、权限、ssh、密钥、证书 | `(开放\|关闭).*端口` |
| BACKUP 备份恢复 | 备份、恢复、导出、迁移 | `备份.*(数据库\|文件\|配置)` |
| EXPLAIN 解释说明 | 什么意思、怎么理解、解释 | `这个命令.*(意思\|作用)` |
| SEARCH 搜索查找 | 找、搜索、grep、find、占用、ls、ps | `(找\|搜索).*(文件\|进程\|端口)` |

**反馈回路**（`reportFeedback`）

```
success=false                       → contextTracker.recordFeedback(false)
success=true                        → return null
lastIntent.conf >= 0.7              → return null（高置信度不轻易改判）
!looksLikeIntentMismatch(toolResult) → return null
有候选 → conf = 原conf * 0.8, reclassified = true, 候选递补
无候选 → UNKNOWN(conf=0, reclassified=true)
```

`looksLikeIntentMismatch` 的特征词：`not found`、`未找到`、`不存在`、`No such`、`command not found`、`Permission denied`、`Connection refused`。

## 10.10 上下文治理与动态 Prompt

**Context Provider 链**（按 `@Order`，新增 Provider 只需加 `@Component`，`ChatContextService` 零改动）

| Order | Provider | 产出键 | 内容 |
|---|---|---|---|
| 10 | `TerminalStateProvider` | `osInfo`, `currentUser`, `currentDirectory`, `uptime` | 通过 exec 通道执行 `uname -srm` / `whoami` / `pwd` / `uptime` |
| 20 | `TaskProvider` | `taskDescription` | 当前任务态 |
| 25 | `LongTermMemoryProvider` | `longTermMemorySummary` | 长期记忆召回摘要 |
| 30 | `MilestoneProvider` | `milestoneVOS` | 关键事件里程碑 |
| 40 | `ToolResultProvider` | `toolResultSummary` | 工具执行摘要（≤5 条全列，>5 条取最近 5 条） |

> `TerminalStateProvider.safeExec` 对单条命令的异常**只留空该字段，绝不阻断主流程**。

**历史裁剪**：`HybridReducer` = `PriorityReducer`（重要性）∪ `SlidingWindowReducer`（时效性），再强制保底「最近 2 个完整消息组」（按 `tool_call_id` 分组，避免截断工具调用链）。默认预算 8000 tokens。

**动态 Prompt 后缀**（`DynamicPromptBuilder.buildMessageSuffix()`）：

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

[工具执行摘要]
...

[当前任务]
...

[长期记忆]
...

[用户意图]
...
```

「有才拼、没有不拼」，全空返回 `""`；最终以 `userMessage + "\n---\n" + suffix` 拼在用户消息**后面**（因 ADK Runner 的 system instruction 在装配期固定，运行期无法修改）。

> 🔑 **为什么是「后缀」而不是「前缀」**：动态上下文拼在用户消息**末尾**，
> 可保证 `system instruction + 历史消息 + 用户原始消息` 这个前缀序列**逐字节稳定**，
> 使 LLM Prompt Cache 能命中前面的稳定部分；动态内容只影响末尾，不影响前缀 hash。
>
> ✅ **`[用户意图] xxx` 段落现已实现**：`buildMessageSuffix()` 读取 `PromptContextVO.getIntentLabel()`，
> 输出 `[用户意图]` 段落，让主模型感知当前意图但不强制路由。
> 旧版本记录的 R23 缺陷已修复（详见[《AI 文档》第五章](../ai-agent-subsystem/05-动态Prompt上下文增强.md)）。

---

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[九、SSH 安全命令检测体系](09-SSH安全命令检测体系.md) ｜ 下一章：[十一、非功能性设计](11-非功能性设计.md)
