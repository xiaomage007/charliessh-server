# CharlieSSH AI Agent 与 ReAct 编排 架构设计说明书

> **文档类型**：架构设计说明书（Architecture Design Document）
> **适用版本**：charliessh-server 1.0（分支 `2-10-ai-api-subagent`）
> **编写依据**：`docs/picture/` 下的架构图 2-1 ~ 2-10 与仓库代码实况
> **状态**：与当前代码实现一致（已实现部分标注实现要点，规划部分标注「设计预留」）

> 📚 **本文是 AI 侧文档**。SSH 连接管理、终端会话、命令执行、安全检测等「SSH 侧」内容请见同级文档
> [《CharlieSSH SSH 子系统 详细设计说明书》](ssh-subsystem-detailed-design.md)（对应图 1-1 ~ 1-5）。

---

> 📚 **本文档已按章节拆分**：正文按 12 章 + 2 附录拆分为独立文件，便于按需阅读与并行维护。
> 本文件为**总索引页**，与各章节文件共同构成同一份文档。

## 目录

| 章节 | 标题 | 对应架构图 | 文件 |
|---|---|---|---|
| 一 | [一、文档说明](ai-agent-subsystem/01-文档说明.md) | — | `ai-agent-subsystem/01-文档说明.md` |
| 二 | [二、AI 工具链总览](ai-agent-subsystem/02-AI工具链总览.md) | 图 2-1 | `ai-agent-subsystem/02-AI工具链总览.md` |
| 三 | [三、前后端对接整体架构](ai-agent-subsystem/03-前后端对接整体架构.md) | 图 2-2 | `ai-agent-subsystem/03-前后端对接整体架构.md` |
| 四 | [四、ReAct Case 编排层](ai-agent-subsystem/04-ReAct-Case编排层.md) | 图 2-3 | `ai-agent-subsystem/04-ReAct-Case编排层.md` |
| 五 | [五、ReAct 动态 Prompt 上下文增强](ai-agent-subsystem/05-动态Prompt上下文增强.md) | 图 2-4 | `ai-agent-subsystem/05-动态Prompt上下文增强.md` |
| 六 | [六、上下文治理与消息裁剪](ai-agent-subsystem/06-上下文治理与消息裁剪.md) | 图 2-5 | `ai-agent-subsystem/06-上下文治理与消息裁剪.md` |
| 七 | [七、ADK 工程化集成](ai-agent-subsystem/07-ADK工程化集成.md) | 图 2-6 | `ai-agent-subsystem/07-ADK工程化集成.md` |
| 八 | [八、意图识别与反馈回路](ai-agent-subsystem/08-意图识别与反馈回路.md) | 图 2-7 | `ai-agent-subsystem/08-意图识别与反馈回路.md` |
| 九 | [九、长期记忆与召回](ai-agent-subsystem/09-长期记忆与召回.md) | 图 2-8 | `ai-agent-subsystem/09-长期记忆与召回.md` |
| 十 | [十、Prompt 缓存与推理强度](ai-agent-subsystem/10-Prompt缓存与推理强度.md) | 图 2-9 | `ai-agent-subsystem/10-Prompt缓存与推理强度.md` |
| 十一 | [十一、子智能体派发](ai-agent-subsystem/11-子智能体派发.md) | 图 2-10 | `ai-agent-subsystem/11-子智能体派发.md` |
| 十二 | [十二、风险点与验证手段](ai-agent-subsystem/12-风险点与验证手段.md) | — | `ai-agent-subsystem/12-风险点与验证手段.md` |
| 附录 A | [附录 A：核心类速查表](ai-agent-subsystem/appendix-a-核心类速查表.md) | — | `ai-agent-subsystem/appendix-a-核心类速查表.md` |
| 附录 B | [附录 B：相关文档](ai-agent-subsystem/appendix-b-相关文档.md) | — | `ai-agent-subsystem/appendix-b-相关文档.md` |

### 下位文档

| 文档 | 内容 | 对应架构图 |
|---|---|---|
| [《CharlieSSH SSH 子系统 详细设计说明书》](ssh-subsystem-detailed-design.md) | **SSH 侧**：连接管理、终端会话、命令执行、危险命令检测、接口契约 | 图 1-1 ~ 1-5 |

### 阅读指引

| 读者角色 | 建议路径 |
|---|---|
| 新人上手（AI 侧） | [二、AI 工具链总览](ai-agent-subsystem/02-AI工具链总览.md) → [四、ReAct Case 编排层](ai-agent-subsystem/04-ReAct-Case编排层.md) → [七、ADK 工程化集成](ai-agent-subsystem/07-ADK工程化集成.md) |
| 接口开发（前后端联调） | [三、前后端对接整体架构](ai-agent-subsystem/03-前后端对接整体架构.md) → [四.6 SSE 事件契约](ai-agent-subsystem/04-ReAct-Case编排层.md#46-sse-事件契约) |
| Prompt / 上下文开发 | [五、ReAct 动态 Prompt 上下文增强](ai-agent-subsystem/05-动态Prompt上下文增强.md) → [六、上下文治理与消息裁剪](ai-agent-subsystem/06-上下文治理与消息裁剪.md) → [十、Prompt 缓存与推理强度](ai-agent-subsystem/10-Prompt缓存与推理强度.md) |
| 意图 / 记忆开发 | [八、意图识别与反馈回路](ai-agent-subsystem/08-意图识别与反馈回路.md) → [九、长期记忆与召回](ai-agent-subsystem/09-长期记忆与召回.md) |
| 多智能体开发 | [十一、子智能体派发](ai-agent-subsystem/11-子智能体派发.md) |
| 安全 / 代码走查 | [二.7 危险命令服务端强校验](ai-agent-subsystem/02-AI工具链总览.md#27-危险命令服务端强校验) → [五.9 危险命令服务端强校验](ai-agent-subsystem/05-动态Prompt上下文增强.md#59-危险命令服务端强校验) → [《SSH 文档》第九章](ssh-subsystem/09-SSH安全命令检测体系.md) |
| 排障 / 验证 | [十二、风险点与验证手段](ai-agent-subsystem/12-风险点与验证手段.md) → [附录 A：核心类速查表](ai-agent-subsystem/appendix-a-核心类速查表.md) |

---

**文档结束**
