# CharlieSSH SSH 子系统 详细设计说明书

> **文档类型**：详细设计说明书（Detailed Design Document）
> **适用版本**：charliessh-server 1.0（分支 `2-10-ai-api-subagent`）
> **编写依据**：`docs/picture/` 下的架构图 1-1 ~ 1-5 与仓库代码实况
> **状态**：与当前代码实现一致（已实现部分标注实现要点，规划部分标注「设计预留」）

> 📚 **本文是 SSH 侧文档**。AI 侧（Agent 装配 / AI 工具链 / ReAct 编排 / 动态 Prompt / 前后端对接）
> 详见上位文档 **[《CharlieSSH AI Agent 与 ReAct 编排 架构设计说明书》](ai-agent-react-architecture.md)**（对应图 2-1 ~ 2-4）。

> ✅ **构建状态：已恢复**
>
> | 位置 | 原问题 | 现状 |
> |---|---|---|
> | `charliessh-server-domain/.../chat/ChatService.java`（5 处） | `AiAgentRegisterVO.runner` 已由 `InMemoryRunner` 改为基类 `Runner`，此处仍向下转型赋值 → domain 模块编译失败 | **已修复**：统一改为 `Runner runner = aiAgentRegisterVO.getRunner();` |
> | `charliessh-server-case/.../AIAgentReActServiceCase.java:46` | 调用 `result.getContent()`，但 `ReActResultDTO.content` 已改名为 `finalResponse` → case 模块编译失败 | **已修复**：改为 `result.getFinalResponse()` |
>
> `mvn compile -DskipTests` 已验证通过（**不要**执行 `mvn test`：app 模块的 `@SpringBootTest` 会直连远程生产库）。

---

> 📚 **本文档已按章节拆分**：正文按 13 章 + 2 附录拆分为独立文件，便于按需阅读与并行维护。
> 本文件为**总索引页**，与各章节文件共同构成同一份文档。

## 目录

| 章节 | 标题 | 对应架构图 | 文件 |
|---|---|---|---|
| 一 | [一、文档说明](ssh-subsystem/01-文档说明.md) | — | `ssh-subsystem/01-文档说明.md` |
| 二 | [二、系统总体架构](ssh-subsystem/02-系统总体架构.md) | 图 1-1 | `ssh-subsystem/02-系统总体架构.md` |
| 三 | [三、工程结构与模块依赖](ssh-subsystem/03-工程结构与模块依赖.md) | — | `ssh-subsystem/03-工程结构与模块依赖.md` |
| 四 | [四、数据模型与存储设计](ssh-subsystem/04-数据模型与存储设计.md) | 图 1-2 | `ssh-subsystem/04-数据模型与存储设计.md` |
| 五 | [五、领域层设计](ssh-subsystem/05-领域层设计.md) | 图 1-3 | `ssh-subsystem/05-领域层设计.md` |
| 六 | [六、基础设施层技术实现](ssh-subsystem/06-基础设施层技术实现.md) | 图 1-1 | `ssh-subsystem/06-基础设施层技术实现.md` |
| 七 | [七、接口层设计](ssh-subsystem/07-接口层设计.md) | 图 1-4 | `ssh-subsystem/07-接口层设计.md` |
| 八 | [八、SSH 终端会话与命令执行设计](ssh-subsystem/08-SSH终端会话与命令执行设计.md) | 图 1-5 | `ssh-subsystem/08-SSH终端会话与命令执行设计.md` |
| 九 | [九、SSH 安全命令检测体系](ssh-subsystem/09-SSH安全命令检测体系.md) | — | `ssh-subsystem/09-SSH安全命令检测体系.md` |
| 十 | [十、AI Agent 集成设计](ssh-subsystem/10-AI-Agent集成设计.md) | 图 2-1 ~ 2-4 | `ssh-subsystem/10-AI-Agent集成设计.md` |
| 十一 | [十一、非功能性设计](ssh-subsystem/11-非功能性设计.md) | — | `ssh-subsystem/11-非功能性设计.md` |
| 十二 | [十二、风险点与改进建议](ssh-subsystem/12-风险点与改进建议.md) | — | `ssh-subsystem/12-风险点与改进建议.md` |
| 十三 | [十三、验证手段](ssh-subsystem/13-验证手段.md) | — | `ssh-subsystem/13-验证手段.md` |
| 附录 A | [附录 A：核心类速查表](ssh-subsystem/appendix-a-核心类速查表.md) | — | `ssh-subsystem/appendix-a-核心类速查表.md` |
| 附录 B | [附录 B：相关文档](ssh-subsystem/appendix-b-相关文档.md) | — | `ssh-subsystem/appendix-b-相关文档.md` |

### 上位文档

| 文档 | 内容 | 对应架构图 |
|---|---|---|
| [《CharlieSSH AI Agent 与 ReAct 编排 架构设计说明书》](ai-agent-react-architecture.md) | **AI 侧**：Agent 装配链路、AI 工具链、ReAct 节点链编排、动态 Prompt 上下文增强、前后端对接契约 | 图 2-1 ~ 2-4 |

### 阅读指引

| 读者角色 | 建议路径 |
|---|---|
| 新人上手 | [《AI 文档》第二章 AI 工具链](ai-agent-subsystem/02-AI工具链总览.md) → [二、系统总体架构](ssh-subsystem/02-系统总体架构.md) → [三、工程结构与模块依赖](ssh-subsystem/03-工程结构与模块依赖.md) → [五、领域层设计](ssh-subsystem/05-领域层设计.md) |
| 接口开发（前后端联调） | [《AI 文档》第三章 前后端对接](ai-agent-subsystem/03-前后端对接整体架构.md) → [七、接口层设计](ssh-subsystem/07-接口层设计.md) → [八、SSH 终端会话与命令执行设计](ssh-subsystem/08-SSH终端会话与命令执行设计.md) |
| AI 链路开发 | [《AI 文档》第二章 AI 工具链](ai-agent-subsystem/02-AI工具链总览.md) → [《AI 文档》第四章 ReAct 编排](ai-agent-subsystem/04-ReAct-Case编排层.md) → [十、AI Agent 集成设计](ssh-subsystem/10-AI-Agent集成设计.md) → [十一、非功能性设计](ssh-subsystem/11-非功能性设计.md) |
| 安全 / 代码走查 | [九、SSH 安全命令检测体系](ssh-subsystem/09-SSH安全命令检测体系.md) → [《AI 文档》第二章 §2.7 危险命令强校验](ai-agent-subsystem/02-AI工具链总览.md#27-危险命令服务端强校验) → [十二、风险点与改进建议](ssh-subsystem/12-风险点与改进建议.md) |
| 排障 / 验证 | [十三、验证手段](ssh-subsystem/13-验证手段.md) → [《AI 文档》第十二章 验证手段](ai-agent-subsystem/12-风险点与验证手段.md#124-验证手段) → [附录 A：核心类速查表](ssh-subsystem/appendix-a-核心类速查表.md) |

---

**文档结束**
