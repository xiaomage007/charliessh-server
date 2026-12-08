package com.charlie.ai.domain.agent.service.armory.matter.tools;

import com.charlie.ai.domain.agent.service.armory.matter.session.factory.CustomRunnerFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.xml.catalog.Catalog;
import java.util.concurrent.Executor;

/**
 * 子 Agent 派发服务 - 动态编排体系中实际执行单个任务的 Spring 服务。
 * <p>
 * 与 {@link SubAgentDispatchTool}（包装固定子 Agent 给 LLM 调用）不同，
 * 本服务面向运行期规划出的任务列表：从 AgentCatalog 查找任务指定的子 Agent，
 * 透传父会话绑定的 SSH 终端会话（ThreadLocal），带超时执行并回写任务状态。
 * 编排器（DynamicAgentOrchestrator）通过本服务完成每个 DynamicTask 的执行。
 *
 * @author Charlie
 * @since 2026/12/8
 */
@Slf4j
@Component
public class SubAgentDispatchService {

    private final Catalog catalog;
    private final CustomRunnerFactory runnerFactory;
    private final Executor executor;

    public SubAgentDispatchService(Catalog catalog, CustomRunnerFactory runnerFactory, Executor executor) {
        this.catalog = catalog;
        this.runnerFactory = runnerFactory;
        this.executor = executor;
    }

    /**
     * 重试退避间隔上限（秒），指数退避 2^n 到此封顶
     */
    private static final long MAX_BACKOFF_SECONDS = 30;



}