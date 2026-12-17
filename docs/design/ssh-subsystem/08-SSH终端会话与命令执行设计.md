# 八、SSH 终端会话与命令执行设计

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[七、接口层设计](07-接口层设计.md) ｜ 下一章：[九、SSH 安全命令检测体系](09-SSH安全命令检测体系.md)

## 8.1 交互模型（对应图 1-5）

图 1-5 描绘了「前端 TerminalPanel ↔ HTTP REST API ↔ SshTerminalController ↔ 领域层 ↔ Infrastructure ↔ 远程 Linux 服务器」的完整链路。核心是**六个 REST 接口 + 一个长驻 shell 通道 + 50ms 轮询**的组合。

```
前端 TerminalPanel                        后端                                        远程 Linux
─────────────────────                    ──────────                                ─────────────
xterm.js Terminal
  ├ onData(按键) ──────────────────────► POST /write ──► writeTerminal ─────────► ChannelShell.stdin
  │                                        (原始字节，不加 \n)                    (PTY canonical)
  │                                                                                ↓
  │                                                                            Shell 执行
  │                                                                                ↓
  │                                                                        stdout/stderr
  └ setInterval(50ms) ─► GET /read ─────► readTerminal ─────────────────────────► stdout
                             ▲             (非阻塞快照，读后清空)
                             │
  └ ResizeObserver ──────► POST /resize ─► resizeTerminal ────────────────────► setPtySize
```

## 8.2 六个接口的语义与关键约定

| 接口 | 请求 | 响应 | 关键约定 |
|---|---|---|---|
| `POST /open` | `{connectionId, cols?, rows?}` | `{sessionId, connectionId, initialOutput}` | cols 默认 120、rows 默认 24；`initialOutput` 已含 MOTD 与提示符 |
| `POST /write` | `{sessionId, input}` | `{code:"0000"}` | **原始字节，不追加 `\n`**；服务端 2 次重试（间隔 50ms） |
| `GET /read` | `?sessionId=` | `{output}` | **非阻塞快照，读后清空**；无数据返回 `""`；断连返回 ANSI 提示串 |
| `POST /resize` | `{sessionId, cols, rows}` | `{code:"0000"}` | 仅影响 shell 通道的 PTY 尺寸 |
| `POST /exec` | `{sessionId, command}` | `{output, exitCode, success}` | **走 exec 通道**，阻塞至命令结束；超时 60s |
| `POST /close` | `?sessionId=` | `{code:"0000"}` | 幂等；先删域层缓存再关通道 |

## 8.3 shell 通道与 exec 通道的对比

这是图 1-5 中最重要的设计区分：

| 维度 | **shell 通道**（`ChannelShell` + PTY） | **exec 通道**（`ChannelExec`） |
|---|---|---|
| 用途 | 人机交互终端（前端 xterm.js） | AI 工具 / REST exec 接口 |
| 分配方式 | `setPty(true)` + `setPtySize(cols,rows,480,640)` | `setCommand(cmd)`，**不分配 PTY** |
| 输入语义 | **canonical 模式**：必须收到 `\n` 才提交 | 命令一次性提交给服务端 |
| 输出语义 | 流式快照，**混有回显/提示符/ANSI** | stdout / stderr **分离**，无回显无提示符 |
| 结果判定 | 只能靠关键字启发式 | **真实 exitCode** |
| 结束判定 | 靠用户输入 | 轮询 `channel.isClosed()` |
| 输出对应关系 | 滞后一拍（读到的是上条命令的残留） | **严格一一对应** |
| 通道复用 | 长驻，直到 close | 一次性，`finally` 中 disconnect |
| 输出缓冲 | `outputBuffers`（无上限） | 独立 `StringBuilder`，与 shell 缓冲隔离 |

**选择 exec 通道作为 AI 链路的三个必然理由**（与 [§2.4](02-系统总体架构.md#24-两条并行主链路) 呼应，此处给出基础设施层证据）：

1. **PTY canonical 模式**：`write("df -h")` 不带 `\n` 时，命令根本不执行，终端只回显字符；
2. **非阻塞快照滞后一拍**：write 后立刻 read 拿到的是上一条命令的残留输出；
3. **输出污染**：回显 + 提示符 + ANSI 混在一起，无法可靠判断成功与否。

## 8.4 前端轮询策略与生命周期

**输入处理**（图 1-5 左下 `onData`）：

```
① xterm.onData 监听按键
② 输入缓冲 10ms 攒批        ← 减少网络往返次数
③ 批量 writeInput() 发送
```

**输出轮询**（`setInterval`）：

```
① 50ms 间隔 readOutput()
② terminal.write(output)
③ 断连检测：output 含 "[连接已断开]" → 标记连接已断开
④ 连续 3 次错误 → 断开
```

**生命周期管理**：

| 事件 | 动作 |
|---|---|
| 连接状态 → 创建/销毁终端 | `openTerminal` / `closeTerminal` |
| 切换连接 → visibility 切换 | `openTerminal`（新连接）+ `closeTerminal`（旧连接） |
| 断开连接 → 观察者切换 | `openTerminal` + 新建 |
| 组件卸载 | 清理所有终端 |

**尺寸同步**（`ResizeObserver`）：

```
监听服务器尺寸变化 → 300ms 防抖 → 去掉 cols/rows 未受测跳过 → resizeTerminal() 通知后端
```

## 8.5 典型时序

**时序 A：打开终端**

```
前端                          后端                                       远程
 │                             │                                          │
 │ POST /open {connId}        │                                          │
 ├────────────────────────────►│ openTerminal(connId,120,24)             │
 │                             ├─ isConnected? 否 → 0002「SSH连接未建立」   │
 │                             │                                          │
 │                             ├─ 清理同 connId 旧会话                     │
 │                             ├─ openChannel("shell") + setPty           │
 │                             ├─ getInputStream/getOutputStream ★先取流  │
 │                             ├─ channel.connect(5000)                   │
 │                             ├─ 启动 daemon reader 线程 ───────────────►│
 │                             ├─ 等首数据 ≤3s + 200ms ──────────────────►│
 │                             │◄──────────── MOTD / prompt ─────────────│
 │                             ├─ drain 缓冲区 ×2                        │
 │◄──── {sessionId, initialOutput} ─┤                                    │
```

**时序 B：AI 执行一条命令**

```
LLM                SshExecuteAdkTool        Domain            Infra         远程
 │                        │                    │                │             │
 │ tool_call             │                    │                │             │
 │ executeCommand        │                    │                │             │
 │ {command:"df -h"}     │                    │                │             │
 ├───────────────────────►│                    │                │             │
 │                        ├─ 取 terminalSessionId (ThreadLocal)   │             │
 │                        ├─ detect(command) ──► SAFE           │             │
 │                        ├─ sessionExists() ──► true            │             │
 │                        ├─ executeCommand(sessionId, cmd, 60) ─────────────►│
 │                        │                    ├─ execCommand(connId, cmd) ──►│
 │                        │                    │                ├─ openChannel("exec")
 │                        │                    │                ├─ setCommand
 │                        │                    │                ├─ ★先取流再 connect
 │                        │                    │                ├─ 双线程消费 stdout/stderr
 │                        │                    │                ├─ 轮询 isClosed()
 │                        │                    │                │◄──── 输出 + 退出码
 │                        │◄─ {output, exitCode, success, suggestion} ─┤
 │◄──── tool_result ──────┤                    │                │             │
 │      （写入 stateDelta["ssh_result"]）        │                │             │
```

## 8.6 会话与连接的关系

```
SSH 连接（connectionId）              终端会话（sessionId）
─────────────────────────────        ──────────────────────────────
1 个 JSch Session                     1 个 ChannelShell（PTY）
  ↕ 1 : N                             ↕ 1 : 1（当前实现）
可被多个 exec 通道复用                  与 connectionId 强绑定
                                      openTerminal 时同 connId 的旧会话被自动关闭
```

> **设计约束**：当前实现「一个 connectionId 同时只允许一个终端会话」，因为 `activeConnectionSession` 是 `connectionId → sessionId` 的一对一映射。若未来需要多标签页终端，需把该映射改为 `connectionId → Set<sessionId>`。

---

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[七、接口层设计](07-接口层设计.md) ｜ 下一章：[九、SSH 安全命令检测体系](09-SSH安全命令检测体系.md)
