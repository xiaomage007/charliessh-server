package com.charlie.ai.domain.agent.service.armory.matter.tools;

import com.charlie.ai.domain.agent.service.armory.matter.session.factory.CustomRunnerFactory;
import com.google.adk.agents.BaseAgent;
import com.google.adk.tools.BaseTool;
import com.google.adk.tools.ToolContext;
import com.google.genai.types.FunctionDeclaration;
import io.reactivex.rxjava3.core.Single;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.Optional;

/**
 * 子 Agent 派发工具（单个） - 把一个子 Agent 包装成 ADK FunctionTool 供父 Agent 调用。
 * <p>
 * 配置了 subAgents 的父 Agent 装配时，每个子 Agent 都会被包装为本工具
 * （工具名/描述即子 Agent 的 name/description，LLM 通过函数调用触发派发）。
 * 派发过程：为子 Agent 创建独立 Runner 与会话，同步收集全部事件，
 * 取最后一个事件的文本作为执行结果返回给父 Agent。
 * <p>
 * 注：本工具在装配阶段创建（非 Spring 管理），需传入 runnerFactory 手工构造 Runner。
 *
 * @author Charlie
 * @since 2026/12/6
 */
@Slf4j
public class SubAgentDispatchTool extends BaseTool {

    /**
     * 被包装、派发的子 Agent
     */
    private final BaseAgent subAgent;

    /**
     * Runner 工厂，为子 Agent 构建独立执行器
     */
    private final CustomRunnerFactory runnerFactory;

    public SubAgentDispatchTool(BaseAgent subAgent, CustomRunnerFactory runnerFactory) {
        super(subAgent.name(), subAgent.description());
        this.subAgent = subAgent;
        this.runnerFactory = runnerFactory;
    }

    @Override
    public Optional<FunctionDeclaration> declaration() {
        return super.declaration();
    }

    @Override
    public Single<Map<String, Object>> runAsync(Map<String, Object> args, ToolContext toolContext) {
        return super.runAsync(args, toolContext);
    }
}
