package com.charlie.ai.domain.agent.service.event;

import com.charlie.ai.domain.agent.service.IAgentEventPublisher;
import com.google.adk.events.Event;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 将嵌套 Agent Runner 产生的事件转发到发起当前对话的事件流。
 *
 * @author Charlie
 * @since 2026/12/20
 */
@Slf4j
@Component
public class AgentEventPublisher implements IAgentEventPublisher {

    /**
     * 按父 invocation 路由事件；适用于能够从 ToolContext 获取父调用链的子 Agent。
     */
    private final Map<String, Consumer<PublishedEvent>> listeners = new ConcurrentHashMap<>();

    /**
     * 按 ADK 业务会话路由事件；当子调用的 invocation 尚未登记或无法准确获取时使用。
     */
    private final Map<String, Consumer<PublishedEvent>> sessionListeners = new ConcurrentHashMap<>();

    /**
     * 按 SSH 终端会话路由事件，用于 executeCommand 这类工具直接产生的事件。
     */
    private final Map<String, Consumer<PublishedEvent>> terminalListeners = new ConcurrentHashMap<>();


    @Override
    public void register(String invocationId, Consumer<PublishedEvent> listener) {

    }

    @Override
    public void unregister(String invocationId) {

    }

    @Override
    public void registerSession(String sessionId, Consumer<PublishedEvent> listener) {

    }

    @Override
    public void unregisterSession(String sessionId) {

    }

    @Override
    public void registerTerminal(String terminalSessionId, Consumer<PublishedEvent> listener) {

    }

    @Override
    public void unregisterTerminal(String terminalSessionId) {

    }

    @Override
    public void publish(String invocationId, Event event, boolean nested) {

    }

    @Override
    public void publish(String invocationId, String sessionId, Event event, boolean nested) {

    }

    @Override
    public void publishToOnlyActiveSession(Event event, boolean nested) {

    }

    @Override
    public void publishToTerminal(String terminalSessionId, Event event, boolean nested) {

    }

    @Override
    public void publish(Consumer<PublishedEvent> listener, Event event, boolean nested, String routingKey) {
        IAgentEventPublisher.super.publish(listener, event, nested, routingKey);
    }

    /**
     * 对外发布的不可变事件包装，携带是否来自嵌套 Agent 的标记。
     */
    public record PublishedEvent(Event event, boolean nested) {
    }

}