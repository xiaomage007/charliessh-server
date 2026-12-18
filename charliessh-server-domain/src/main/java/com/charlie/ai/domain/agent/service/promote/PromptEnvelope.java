package com.charlie.ai.domain.agent.service.promote;

/**
 * Prompt 信封工具类：用 XML 风格标签将一段完整 Prompt 切分为三个语义层，
 * 保证「稳定前缀 → 用户原文 → 动态后缀」的结构不因用户消息内容而断裂。
 *
 * <p>解决的问题：
 * <ul>
 *   <li>旧实现用 {@code \n---\n} 做分隔符，用户消息中包含 Markdown 分割线时会被误切；</li>
 *   <li>动态上下文（环境快照、工具摘要）被拼进用户消息后写入 Session，跨轮重复累积导致上下文膨胀；</li>
 *   <li>Session 无法区分「用户原文」与「动态后缀」，TaskProvider 取到的任务描述是拼接结果。</li>
 * </ul>
 *
 * <p>组合后的 Prompt 结构示例：
 * <pre>{@code
 * <charliessh-stable-context>
 * [当前任务] 排查 nginx 502
 * [用户偏好] 回复用中文
 * </charliessh-stable-context>
 *
 * <charliessh-user-message>
 * 帮我看下 nginx 为什么 502，检查配置和日志
 * </charliessh-user-message>
 *
 * <charliessh-dynamic-context>
 * [系统环境] Ubuntu 22.04 / root / /etc/nginx
 * [意图提示] 诊断(DIAGNOSE, 置信度 0.87)
 * [工具摘要] cat /var/log/nginx/error.log → upstream timed out
 * </charliessh-dynamic-context>
 * }</pre>
 *
 * <p>数据流向：
 * <ol>
 *   <li>{@link #compose} 在每次调用模型前执行，将 Provider 分层结果组装为上述结构，送入 ADK Runner；</li>
 *   <li>{@link #extractUserMessage} 在 Session 持久化前调用，只提取用户原文（不包含 stable / dynamic 段），
 *       因此下一轮 {@code TaskProvider} 从 Session 读取历史消息时拿到的是干净的用户原文；</li>
 *   <li>如果 stable 和 dynamic 均为空，{@code compose} 直接返回用户原文，不额外增加标签开销。</li>
 * </ol>
 *
 * @author Charlie
 * @since 2026/12/18
 */
public final class PromptEnvelope {
    
    public static final String USER_MESSAGE_START = "<charliessh-user-message>";
    public static final String USER_MESSAGE_END = "</charliessh-user-message>";

    private static final String STABLE_START = "<charliessh-stable-context>";
    private static final String STABLE_END = "</charliessh-stable-context>";
    private static final String DYNAMIC_START = "<charliessh-dynamic-context>";
    private static final String DYNAMIC_END = "</charliessh-dynamic-context>";

    private PromptEnvelope() {
    }



}