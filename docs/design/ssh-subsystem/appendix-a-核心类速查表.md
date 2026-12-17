# 附录 A：核心类速查表

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[十三、验证手段](13-验证手段.md) ｜ 下一章：[附录 B：相关文档](appendix-b-相关文档.md)

| 层 | 类 | 职责 |
|---|---|---|
| Domain/entity | `SshConnectionEntity` | 连接信息聚合 + `validate()` |
| Domain/entity | `SshConnectionConfigEntity` | 高级配置 + `withDefaults()` |
| Domain/entity | `TerminalSessionEntity` | 终端会话聚合根 + `isActive()`/`touch()` |
| Domain/entity | `TerminalExecResult` | exec 结果值对象 + `getOutput()`/`isSuccess()` |
| Domain/entity | `DangerCheckResult` | 安全检测结果 |
| Domain/entity | `ParsedCommand` / `ParsedScript` | 解析值对象（不可变） |
| Domain/valobj | `AuthTypeEnum` / `ConnectionStatusEnum` / `DangerRiskLevel` | 枚举 |
| Domain/adapter | `ISshSessionPort` / `ITerminalSessionPort` / `ISshConnectionRepository` | 端口与仓储契约 |
| Domain/service | `SshConnectionService` | 连接生命周期编排 |
| Domain/service | `SshTerminalService` | 终端会话生命周期编排 |
| Domain/service | `DangerousCommandDetector` | 安全检测门面（8 阶段流程） |
| Domain/parser | `CommandNormalizer` / `ShellCommandParser` | 归一化与 Shell 解析 |
| Domain/policy | `SensitivePathPolicy` | 敏感路径/服务/权限位策略 |
| Domain/rule | `DangerRule` / `CommandRule` / `TextRule` | 规则抽象与两种形态 |
| Domain/rules | `DangerRuleRegistry` + 8 个 `*DangerRules` | 70 条规则 |
| Domain/tool | `SshExecuteAdkTool` | ADK 工具 + 安全闸门 + 输出处理 |
| Infra/port | `SshSessionPort` | JSch Session 注册表与认证 |
| Infra/port | `TerminalSessionPort` | ChannelShell / ChannelExec 生命周期 |
| Infra/repository | `SshConnectionRepository` | Entity ↔ PO + 幂等加解密 |
| Infra/security | `PasswordEncryptor` | AES-256-GCM 加解密 |
| Infra/dao | `ISshConnectionDAO` / `ISshConnectionConfigDAO` + PO | MyBatis 持久化 |
| API | `Response<T>` + 16 个 DTO | 前后端契约 |
| Trigger | `SshConnectionController` / `SshTerminalController` / `AgentServiceController` | HTTP 适配 |
| Case | `RootNode` / `AiCallNode` / `ToolCallNode` / `LoopDecisionNode` / `UserFeedbackNode` | ReAct 编排 |

---

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[十三、验证手段](13-验证手段.md) ｜ 下一章：[附录 B：相关文档](appendix-b-相关文档.md)
