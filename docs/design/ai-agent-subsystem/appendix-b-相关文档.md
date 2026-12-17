# 附录 B：相关文档

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[附录 A：核心类速查表](appendix-a-核心类速查表.md)

## B.1 同级文档

| 文档 | 内容 |
|---|---|
| [`../ssh-subsystem-detailed-design.md`](../ssh-subsystem-detailed-design.md) | 《CharlieSSH SSH 子系统 详细设计说明书》—— SSH 侧：连接管理、终端会话、命令执行、安全检测、接口契约（图 1-1 ~ 1-5） |
| [`../react-command-approval.md`](../react-command-approval.md) | ReAct 高危命令安全检查与人工审批（二期设计） |

## B.2 架构图与对应章节

| 文件 | 主题 | 对应章节 |
|---|---|---|
| `docs/picture/2-1-ai-tool.png` | AI 工具链：装配流程 + ReAct 循环 + SSH 工具链 | [第二章](02-AI工具链总览.md) |
| `docs/picture/2-2-ai-tool-ui.png` | 前后端对接整体架构总览 | [第三章](03-前后端对接整体架构.md) |
| `docs/picture/2-3-ai-case-ReAct.png` | ReAct Case 节点链架构 | [第四章](04-ReAct-Case编排层.md) |
| `docs/picture/2-4-ai-case-ReAct-Prompt.png` | ReAct 动态 Prompt 上下文增强 | [第五章](05-动态Prompt上下文增强.md) |
| `docs/picture/2-5-ai-case-ReAct-Context.png` | ReAct 智能架构图（上下文管理 / Prompt 增强 / 军械装配） | [第六章](06-上下文治理与消息裁剪.md) |
| `docs/picture/2-6-ai-case-ReAct-adk-session-context-reactor.png` | 智能体工程整体架构（启动装配层 + 运行时执行层） | [第七章](07-ADK工程化集成.md) |
| `docs/picture/2-7-ai-case-ReAct-enhance.png` | 意图识别运行流程图 | [第八章](08-意图识别与反馈回路.md) |
| `docs/picture/2-8-ai-case-ReAct-db-memory.png` | 长期记忆写入 / 存储 / 召回全链路 | [第九章](09-长期记忆与召回.md) |
| `docs/picture/2-9-ai-api-cache.png` | Prompt Cache 命中链路 + reasoning_effort 配置链路 | [第十章](10-Prompt缓存与推理强度.md) |
| `docs/picture/2-10-ai-api-subagent.png` | 子智能体派发完整架构（装配期 × 运行期） | [第十一章](11-子智能体派发.md) |

## B.3 Prompt 与部署

| 文档 | 内容 |
|---|---|
| `docs/prompt/chat-prompt.md` | 对话 Prompt 模板 |
| `docs/prompt/login-prompt.md` | 登录 Prompt 模板 |
| `docs/dev-ops/mysql/sql/charliessh.sql` | 建表脚本（**含敏感样例数据，需清理**） |
| `docs/dev-ops/app/start.sh` | 容器部署脚本 |
| `docs/dev-ops/docker-compose-environment.yml` | MySQL / Redis / phpMyAdmin 环境编排 |

## B.4 关键数据表

| 表 | 用途 | 相关章节 |
|---|---|---|
| `long_term_memory` | 长期记忆（唯一键 `uk_user_type_key`：user_id + memory_type + memory_key） | [第九章](09-长期记忆与召回.md) |
| `chat_message` | 消息落库（冷启动恢复最近 50 条） | [第四章](04-ReAct-Case编排层.md) |
| `chat_milestone` | 里程碑持久化（DB 优先，失败降级内存） | [第五章](05-动态Prompt上下文增强.md) |

---

> 📖 [← 返回文档索引](../ai-agent-react-architecture.md) ｜ 上一章：[附录 A：核心类速查表](appendix-a-核心类速查表.md)
