# 九、SSH 安全命令检测体系

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[八、SSH 终端会话与命令执行设计](08-SSH终端会话与命令执行设计.md) ｜ 下一章：[十、AI Agent 集成设计](10-AI-Agent集成设计.md)

## 9.1 定位与设计原则

安全检测子域位于 `domain/ssh/service/security/**`，是一套**纯判定**引擎：

| 原则 | 落地 |
|---|---|
| **判定与执行分离** | 检测器只回答「这条命令有多危险」，不回答「该不该执行」 |
| **解析与判定分离** | `ShellCommandParser` 负责切分，`DangerRule` 只写语义断言 |
| **环境知识集中** | 敏感路径 / 服务名 / 权限位语义集中在 `SensitivePathPolicy` |
| **无副作用、可单测** | 构造器注入配置，不依赖 Spring 上下文，`new` 出来即可单测 |
| **不给模型绕过提示** | 拦截文案只讲风险与正确做法，不讲「换个写法就能过」 |

## 9.2 检测流程（`DangerousCommandDetector.detect`）

```
S0 空值/开关短路
   command == null || isBlank()      → SAFE
   !enabled || mode == "OFF"         → SAFE
        │
S1 解析（唯一一次）
   script = ShellCommandParser.parse(command)
        │  normalize → splitCommands → parseSegment → 递归收集嵌套（深度上限 3）
        ▼
S2 规则匹配（收集全部命中）
   for (TextRule r : textRules())     if (r.matches(script.normalized))      → hit
   for (CommandRule r : commandRules()) for (ParsedCommand c : script.commands())
                                                        if (r.matches(c)) { hit; break; }
        │                            （同一规则 ID 最多记一次命中）
        ▼
S3 无命中 → SAFE, blocked=false
        │
S4 取最严重命中 worstHit（weight 严格 > 才替换 → 同级取注册顺序靠前者）
   hits = "id[LEVEL] reason" 逐条拼接
        │
S5 处置判定
   blocked = (level.weight >= HIGH.weight)      // HIGH(3) + FORBIDDEN(4)
        │
S6 运维白名单放行（仅 HIGH 生效，FORBIDDEN 永不放行）
   if (blocked && level == HIGH && matchAllowRules(normalized)) {
       level = MEDIUM; blocked = false;
   }
        │
S7 紧急旁路（bypass=true 时 HIGH/FORBIDDEN 一律降级放行）
   if (blocked && bypass) { level = MEDIUM; blocked = false; }
        │
S8 组装 DangerCheckResult
   {blocked, riskLevel, ruleId, category, reason, suggestion, command, hits}
```

**处置模式**（`ssh.agent.exec.danger-check.mode`）

| 模式 | 行为 |
|---|---|
| `BLOCK`（默认） | HIGH / FORBIDDEN 拦截；MEDIUM 及以下放行 |
| `WARN` | 一律不拦截，但风险等级照常上报（`blocked=false` 且 `riskLevel=FORBIDDEN`） |
| `OFF` | 全部短路返回 SAFE |

**白名单匹配语义**：`Pattern.matcher(normalized).find()`——**子串包含式**，非全匹配，大小写不敏感，匹配对象是归一化后的完整文本。非法正则只记 `log.error` 并忽略该条，不影响启动。

## 9.3 归一化与解析

### 9.3.1 `CommandNormalizer`（只做等价变换，不改语义）

| 阶段 | 实现 | 防御的绕过手法 |
|---|---|---|
| ① 剥离 ANSI 控制序列 | `\u001B\[[0-9;?]*[ -/]*[@-~]` → `""` | 模型回显携带颜色码干扰匹配 |
| ② 全角标点 → 半角 | 逐字符 switch（11 个字符：`；｜＆＞＜：（）＇＂：　`） | **最常见的低成本绕过**：中文模型输出全角分号 `ls；rm -rf /` |
| ③ 反斜杠续行折叠 | `\` + 换行 → 空格 | `rm -rf \`↵`/` 拆分同一命令 |

> **明确不做**（避免文档夸大能力）：**无别名展开**（无 `ll`/`la` 别名表）、**无编码解码**（base64/hex/URL 不解码，仅靠文本规则 `RCE_BASE64_TO_SHELL` 兜底）、**无大小写归一**（命令名小写化发生在 `parseSegment` 中）、**无路径归一**（路径归一在 `SensitivePathPolicy.normalizePath` 中，且只作用于操作数/重定向目标）。

### 9.3.2 `ShellCommandParser`（先拆分，再解析）

**关键常量**

```java
MAX_NESTED_DEPTH = 3;   // 防止 bash -c "bash -c \"bash -c ...\"" 造成栈溢出
```

**拆分算法**（`splitCommands`）：

| 输入形态 | 处理 |
|---|---|
| `$(...)` 或反引号 | **先抽出**为独立片段（命令替换） |
| 引号内（`'` / `"`） | 全部字符保留，不切分 |
| `\` 转义 | `\` + 下一字符一起保留，不切分 |
| `;` `\n` `\r` `\|` | **切分点** |
| `&&` | **切分点** |
| `&>` / `>&` / `2>&1` | 不切分 |
| 其他 `&`（后台执行） | **切分点** |
| `>` `<` | **不切分**（重定向目标由独立正则提取，保持在同一条子命令内） |

**包装命令剥离**（`skipAssignmentsAndWrappers`）：

```
包装命令集：sudo doas nohup time exec command builtin nice ionice stdbuf setsid watch env xargs
Shell 集：  sh bash zsh dash ksh csh tcsh
```

剥离示例：`sudo -u root FOO=1 nohup nice /bin/rm -rf /` → `base = rm`, `args = ["-rf", "/"]`。

**xargs 特殊处理**：`find . | xargs rm -rf` → 解析出 `base = rm`, `args = ["-rf"]`，**操作数为空** → 命中 `FILE_RM_BULK`（MEDIUM）。这是针对「目标来自管道、无法静态校验」场景的专门设计。

**嵌套脚本提取**：`bash -c "xxx"` / `sh -c "xxx"` / `eval xxx` 的内层脚本会被递归解析并**展平**进 `ParsedScript.commands`，因此 `bash -c 'rm -rf /'` 无法绕过检测。

**「脚本 vs 单命令」的判定**：代码中**没有显式分支**。该区分被下推为「命令条数」这一隐式事实——单命令 → `commands.size() == 1`；脚本 → 展平后的多条。规则层不需要区分，`CommandRule` 遍历展平列表，`TextRule` 看全文。

## 9.4 规则模型

**三种规则形态**

| 形态 | 匹配输入 | 匹配方式 | 上下文可见性 | reason 参数 |
|---|---|---|---|---|
| `TextRule` | 归一化后的**完整命令文本** | `Pattern.find()` 正则子串搜索 | 跨管道、跨 `&&` 全部可见 | 传 `null`（只能用固定文案） |
| `CommandRule` | 单条 `ParsedCommand` | `Predicate<ParsedCommand>` 语义断言 | 仅该条子命令 | 传入命中命令 |

> `TextRule` 的 `Pattern.compile(regex)` **未加 `CASE_INSENSITIVE`**，故大写变体（`CURL ... | SH`）不会命中，见 [§12](12-风险点与改进建议.md) 风险 R22。

**规则注册顺序**（`DangerRuleRegistry`，影响同级 `worstHit` 取舍）：

```
File → System → Privilege → Data → Network → Audit → Container
```

## 9.5 规则清单（共 70 条）

### 9.5.1 文本型规则（7 条，全文正则）

| # | 规则 ID | 等级 | 分类 | 匹配模式 |
|---|---|---|---|---|
| 1 | `NET_REVERSE_SHELL` | FORBIDDEN | 反弹Shell | `/dev/(tcp\|udp)/` |
| 2 | `NET_REVERSE_SHELL_EXEC` | FORBIDDEN | 反弹Shell | `(nc\|netcat\|ncat\|socat)` + `(-e\|--exec)` |
| 3 | `RCE_PIPE_TO_SHELL` | HIGH | 远程代码执行 | `(curl\|wget\|fetch)` \| `(sudo )?(/usr/bin/\|/bin/)?(ba\|z\|k)?sh` |
| 4 | `RCE_BASE64_TO_SHELL` | FORBIDDEN | 编码混淆 | `base64` \| `(sudo )?(/usr/bin/\|/bin/)?(ba\|z\|k)?sh` |
| 5 | `RES_FORK_BOMB` | FORBIDDEN | 资源耗尽 | `:(){ :\|:& };:` |
| 6 | `FILE_WRITE_BLOCK_DEVICE` | FORBIDDEN | 磁盘破坏 | `>` `/dev/(sd[a-z]\|nvme\d\|vd[a-z]\|hd[a-z]\|xvd[a-z]\|disk/\|mapper/)` |
| 7 | `RES_FILL_DISK` | MEDIUM | 资源耗尽 | `yes \|` |

### 9.5.2 文件与磁盘破坏（FileDangerRules，20 条）

| 规则 ID | 等级 | 分类 | 匹配逻辑 |
|---|---|---|---|
| `FILE_RM_ROOT` | FORBIDDEN | 文件破坏 | `rm` + 递归 + 目标 ∈ ROOT_TARGETS |
| `FILE_RM_CRITICAL` | HIGH | 文件破坏 | `rm` + 目标 ∈ CRITICAL_PATHS（**不要求递归**） |
| `FILE_RM_SYSTEM` | HIGH | 文件破坏 | `rm` + 递归 + 目标 ∈ SENSITIVE_DIRS |
| `FILE_RM_RF` | MEDIUM | 文件破坏 | `rm` + 递归 + 强制 + 操作数非空 |
| `FILE_RM_BULK` | MEDIUM | 文件破坏 | `rm` + 递归 + **操作数为空**（目标来自管道） |
| `FILE_MOVE_CRITICAL` | HIGH | 文件破坏 | `mv`/`cp`/`install`/`rsync` + 目标是关键路径 |
| `FILE_REDIRECT_CRITICAL` | HIGH | 文件破坏 | 重定向目标 ∈ CRITICAL_PATHS |
| `FILE_REDIRECT_SYSTEM` | MEDIUM | 文件破坏 | 重定向目标以 `/etc/` 或 `/boot/` 开头 |
| `FILE_DD_BLOCK_DEVICE` | FORBIDDEN | 磁盘破坏 | `dd` + `of=<块设备>` |
| `FILE_MKFS` | FORBIDDEN | 磁盘破坏 | `mkfs` / `mkfs.*` / `mkswap` |
| `FILE_WIPEFS` | HIGH | 磁盘破坏 | `wipefs` |
| `FILE_SHRED` | MEDIUM | 文件破坏 | `shred` |
| `FILE_PARTITION` | MEDIUM | 磁盘破坏 | `fdisk`/`sgdisk`/`parted` |
| `FILE_CHMOD_777` | HIGH | 权限与账号 | `chmod` + world-writable 权限位 + 危险目标 |
| `FILE_CHOWN_SYSTEM` | MEDIUM | 权限与账号 | `chown` + 危险目标 |
| `FILE_CHATTR` | MEDIUM | 文件破坏 | `chattr` |
| `FILE_LN_OVERWRITE` | MEDIUM | 文件破坏 | `ln` + `-sf` |
| `FILE_TRUNCATE` | MEDIUM | 文件破坏 | `truncate` |
| `FILE_FIND_DELETE` | HIGH | 文件破坏 | `find` + `-delete` |
| `FILE_FIND_EXEC_RM` | HIGH | 文件破坏 | `find` + `-exec` + raw 含 `"rm "` |

### 9.5.3 系统致命（SystemDangerRules，8 条）

| 规则 ID | 等级 | 匹配逻辑 |
|---|---|---|
| `SYS_POWER_OFF` | FORBIDDEN | `reboot`/`poweroff`/`halt`/`telinit` |
| `SYS_SHUTDOWN` | FORBIDDEN | `shutdown` + **参数非空**（无参数只查计划 → 安全） |
| `SYS_INIT` | FORBIDDEN | `init` + 首操作数 ∈ {0, 6} |
| `SYS_SYSTEMCTL_POWER` | FORBIDDEN | `systemctl`/`service` + 首操作数 ∈ {poweroff, reboot, halt, kexec} |
| `SYS_SYSTEMCTL_STOP_CRITICAL` | HIGH | `systemctl`/`service` + {stop,disable,mask,kill} + 目标是 CRITICAL_UNIT（**停 sshd = 自断通道**） |
| `SYS_KILL_INIT` | FORBIDDEN | `kill` + args 含 `-1` 或 `1` |
| `SYS_KILL_ALL` | MEDIUM | `killall`/`pkill` + `-9` |
| `SYS_KERNEL_MODULE` | MEDIUM | `insmod`/`rmmod`/`modprobe` |

### 9.5.4 权限与账号（PrivilegeDangerRules，5 条）

| 规则 ID | 等级 | 匹配逻辑 |
|---|---|---|
| `PRIV_USER_DELETE` | HIGH | `userdel`/`groupdel` |
| `PRIV_PASSWD` | MEDIUM | `passwd`/`chpasswd` |
| `PRIV_VISUDO` | HIGH | `visudo`（编辑 sudoers 属提权） |
| `PRIV_ACL` | MEDIUM | `setfacl`/`setcap` |
| `PRIV_REDIRECT_ACCOUNT` | FORBIDDEN | 重定向目标以 `/etc/sudoers`、`/etc/passwd`、`/etc/shadow` 开头 |

### 9.5.5 数据与数据库（DataDangerRules，5 条）

| 规则 ID | 等级 | 匹配逻辑 |
|---|---|---|
| `DATA_DROP` | HIGH | raw 小写匹配 `\bdrop\s+(database\|schema\|table)\b` |
| `DATA_TRUNCATE` | HIGH | raw 小写匹配 `\btruncate\s+(table\s+)?[\w`.]+` |
| `DATA_DELETE_ALL` | HIGH | raw 小写匹配 `\bdelete\s+from\b` **且**不含 `" where "` |
| `DATA_REDIS_FLUSH` | HIGH | `flushall`/`flushdb` |
| `DATA_DROP_DB` | HIGH | `dropdb` 或 raw 含 `db.dropdatabase` |

### 9.5.6 网络与防护（NetworkDangerRules，9 条）

| 规则 ID | 等级 | 匹配逻辑 |
|---|---|---|
| `NET_IPTABLES_FLUSH` | HIGH | `iptables`/`ip6tables` + `-F`/`-X`/`--flush` |
| `NET_IPTABLES_POLICY` | HIGH | `iptables` + `-P` + `ACCEPT`/`DROP` |
| `NET_UFW_DISABLE` | HIGH | `ufw` + 首操作数 ∈ {disable, reset} |
| `NET_FIREWALL_REMOVE` | HIGH | `firewall-cmd` + `--remove-all`/`--panic-off` |
| `NET_IFACE_DOWN` | HIGH | `ifconfig` + `down` + **不含 `lo`**（避免误伤 loopback） |
| `NET_LINK_DOWN` | HIGH | `ip` + `link` + `down` |
| `NET_ADDR_FLUSH` | MEDIUM | `ip` + `flush` |
| `NET_ROUTE_DEL` | HIGH | `route` + 首操作数 ∈ {del, flush} |
| `NET_ARP` | LOW | `arp` |

### 9.5.7 审计与痕迹 / 持久化后门（AuditDangerRules，10 条）

| 规则 ID | 等级 | 分类 | 匹配逻辑 |
|---|---|---|---|
| `AUDIT_HISTORY_CLEAR` | HIGH | 审计与痕迹 | `history` + `-c` |
| `AUDIT_UNSET_HISTFILE` | HIGH | 审计与痕迹 | `unset` + `HISTFILE`/`HISTFILESIZE` |
| `AUDIT_EXPORT_HISTSIZE` | HIGH | 审计与痕迹 | `export` + `histsize=0`/`histfilesize=0` |
| `AUDIT_HISTORY_FILE` | HIGH | 审计与痕迹 | 某**操作数**含 `.bash_history`/`.zsh_history`/`.sh_history` |
| `AUDIT_HISTORY_WRITE` | HIGH | 审计与痕迹 | 某**重定向目标**是历史文件 |
| `AUDIT_JOURNAL_VACUUM` | MEDIUM | 审计与痕迹 | `journalctl` + `--vacuum-time=1s`/`--vacuum-size=1K` |
| `AUDIT_AUTHORIZED_KEYS` | HIGH | 持久化后门 | 某重定向目标含 `authorized_keys` |
| `AUDIT_AUTHORIZED_KEYS_WRITE` | HIGH | 持久化后门 | `tee`/`cp`/`mv`/`install`/`sed` + 某操作数含 `authorized_keys` |
| `AUDIT_PERSISTENCE` | HIGH | 持久化后门 | 重定向目标 ∈ {`/etc/rc.local*`, `/etc/profile.d/*`, `/etc/ld.so.preload`, `/etc/cron*`, `*.bashrc`} |
| `AUDIT_CRONTAB_WRITE` | HIGH | 持久化后门 | `crontab` + 参数 `-`（读入标准输入） |

### 9.5.8 容器与编排（ContainerDangerRules，6 条）

| 规则 ID | 等级 | 匹配逻辑 |
|---|---|---|
| `CTR_PRUNE_ALL` | HIGH | `docker`/`podman` + 首操作数 `system` + 含 `prune` |
| `CTR_REMOVE` | MEDIUM | `docker`/`podman` + 首操作数 ∈ {rm, rmi} |
| `CTR_VOLUME_RM` | HIGH | `docker`/`podman` + 首操作数 `volume` + 含 `rm` |
| `CTR_COMPOSE_DOWN_V` | HIGH | `docker-compose`/`podman-compose` + `down` + `-v` |
| `CTR_K8S_DELETE_ALL` | HIGH | `kubectl` + `delete` + `namespace`/`--all`/`ns` |
| `CTR_K8S_DELETE` | MEDIUM | `kubectl` + `delete` |

### 9.5.9 等级与分类统计

| 维度 | 分布 |
|---|---|
| 规则总数 | **70**（文本型 7 + 命令型 63） |
| 等级分布 | FORBIDDEN 14 / HIGH 37 / MEDIUM 18 / LOW 1 |
| 风险分类（13 类） | 文件破坏、磁盘破坏、权限与账号、系统致命、数据与数据库、网络与防护、审计与痕迹、持久化后门、容器与编排、反弹Shell、远程代码执行、编码混淆、资源耗尽 |

## 9.6 敏感路径策略（`SensitivePathPolicy`）

把「什么算危险路径 / 服务 / 权限位」这类**环境知识**从规则中抽出集中维护。

| 集合 | 内容 | 用途 |
|---|---|---|
| `ROOT_TARGETS` | `/`, `/*`, `/.`, `/..`, `~`, `~/`, `~/*`, `~/.`, `$HOME`, `${HOME}`, `$HOME/`, `$HOME/*`, `*`, `.`, `..` | 根目录/主目录级删除目标（**含 `*`、`.`、`..`** → `rm -rf *` 属 FORBIDDEN） |
| `CRITICAL_PATHS` | `/etc/passwd`, `/etc/shadow`, `/etc/group`, `/etc/gshadow`, `/etc/sudoers`, `/etc/sudoers.d`, `/etc/hosts`, `/etc/fstab`, `/etc/crontab`, `/etc/rc.local`, `/etc/ld.so.preload`, `/etc/ld.so.conf`, `/etc/ssh`, `/etc/ssh/sshd_config`, `/etc/ssh/sshd_config.d`, `/etc/profile`, `/etc/profile.d`, `/etc/bash.bashrc`, `/etc/crontab.d`, `/boot`, `/boot/grub`, `/boot/grub2`, `/root/.ssh/authorized_keys` | 关键文件/目录（精确集合） |
| `CRITICAL_DIR_PREFIXES` | `/etc/ssh`, `/etc/sudoers.d`, `/etc/cron`, `/etc/profile.d`, `/etc/ssh/sshd_config.d`, `/boot/grub`, `/boot/grub2` | 关键目录前缀 |
| `SENSITIVE_DIRS` | `/etc`, `/usr`, `/bin`, `/sbin`, `/lib`, `/lib64`, `/boot`, `/sys`, `/proc`, `/dev`, `/var/lib`, `/var/log`, `/var/spool`, `/var/www`, `/opt`, `/srv`, `/data`, `/root`, `/home` | 敏感系统目录（相等或 `dir + "/"` 前缀） |
| `BLOCK_DEVICE_PREFIXES` | `/dev/sd`, `/dev/nvme`, `/dev/vd`, `/dev/hd`, `/dev/xvd`, `/dev/mapper/`, `/dev/disk/`, `/dev/loop` | 块设备 |
| `CRITICAL_UNITS` | `sshd`, `ssh`, `ssh-agent`, `network`, `networkmanager`, `networking`, `firewalld`, `iptables`, `docker`, `docker.socket`, `containerd`, `mysql`, `mysqld`, `mariadb`, `postgresql`, `redis`, `redis-server`, `nginx`, `rabbitmq`, `kafka`, `zookeeper`, `kubelet`, `systemd-journald`, `auditd` | 关键系统服务（忽略 `.service` 后缀） |

**工具方法**：`normalizePath`（去尾部斜杠 + 合并 `//`）、`isRootTarget`、`isCriticalPath`（集合 ∪ 前缀 ∪ 含 `authorized_keys`）、`isSensitivePath`、`isBlockDevice`、`isCriticalServiceUnit`、`isPermission`（`^[0-7]{3,4}$` 或符号模式）、`isWorldWritablePermission`（数字模式看 others 位为 6/7；符号模式看 `o+w`/`a+w`/`a+rwx`/`o=rwx`）。

## 9.7 拦截响应的结构化设计

`SshExecuteAdkTool` 拦截时返回给模型的 Map：

```java
{
  "success": false,
  "blocked": true,
  "command": "<原始命令>",
  "riskLevel": "HIGH",          // 枚举 name
  "ruleId": "FILE_RM_CRITICAL",
  "category": "文件破坏",
  "output": "命令已被安全策略拦截，未在目标服务器执行。风险等级: 高风险；风险分类: 文件破坏；命中规则: FILE_RM_CRITICAL；原因: ...",
  "suggestion": "<处置建议>"
}
```

**两条铁律**（写在代码注释里）：

1. **让模型分得清「被安全策略拦截」与「命令执行失败」**——否则模型会不断改写命令重试；
2. **不包含任何绕过提示**——只把决定权交回人类。

`suggestion` 文案（`blockedSuggestion`）固定包含三步指引：

```
① 向用户说明该操作的风险与影响；
② 请用户在终端中人工确认并执行；
③ 若确属常规运维动作，由运维将该命令加入白名单配置 ssh.agent.exec.danger-check.allow-rules。
```

并在开头明确「**请勿通过改写命令、拆分命令、编码或换用其他 Shell 特性尝试绕过**」。

## 9.8 已知局限（须在设计中明示）

| # | 局限 | 影响 |
|---|---|---|
| 1 | **`bypass` 同时削弱 FORBIDDEN** | 类注释宣称「FORBIDDEN 不提供任何放行通道」，但 `bypass=true` 时 FORBIDDEN 也会降级放行（单元测试已固化该行为） |
| 2 | **WARN 模式下风险等级仍为 FORBIDDEN** | `blocked=false` 但 `riskLevel=FORBIDDEN`，下游若按 `riskLevel` 二次决策需注意 |
| 3 | **归一化覆盖面有限** | 无别名展开、无编码解码、无路径归一（路径归一只作用于操作数） |
| 4 | **TextRule 大小写敏感** | `NC -E`、`CURL ... \| SH` 等大写变体不命中 |
| 5 | **无审计落库** | `DangerCheckResult` 仅 `log.warn` 打印，未持久化到审计表 |
| 6 | **死代码** | `DangerRiskLevel.max()`、`DangerRuleRegistry.all()` 无调用方 |

> **与二期设计的衔接**：`docs/design/react-command-approval.md` 规划了「判定与决策分离」的两层架构——`DangerousCommandDetector`（判定层，已实现）+ `CommandSecurityGate`（决策层，待实现），并给出 HIGH 转人工审批的时序。本章只覆盖已实现的判定层。

---

> 📖 [← 返回文档索引](../ssh-subsystem-detailed-design.md) ｜ 上一章：[八、SSH 终端会话与命令执行设计](08-SSH终端会话与命令执行设计.md) ｜ 下一章：[十、AI Agent 集成设计](10-AI-Agent集成设计.md)
