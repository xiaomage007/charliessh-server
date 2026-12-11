package com.charlie.ai.domain.agent.service.armory.matter.tools;

import com.charlie.ai.domain.agent.model.valobj.dynamic.DynamicTaskPlan;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 任务计划解析器 - 把规划器输出的文本解析为 {@link DynamicTaskPlan}。
 * <p>
 * 规划器输出可能夹杂说明文字，本类会截取首个 '{' 到最后一个 '}' 之间的 JSON 片段，
 * 逐项转换并补全缺失的 taskId（自动生成 task-{uuid}），
 * 同时在解析阶段就校验 Agent 白名单和请求非空，不合法直接抛出 IllegalArgumentException。
 *
 * @author Charlie
 * @since 2026/12/11
 */
@Service
public class PlanParser {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 解析规划器输出的 JSON 任务计划。
     *
     * @param content       规划器原始输出（可能包含 JSON 之外的文字）
     * @param allowedAgents 允许派发的子 Agent 名称白名单
     * @return 结构化任务计划（maxConcurrency 默认 4）
     * @throws IllegalArgumentException JSON 缺失、格式错误、tasks 为空、Agent 不在白名单或 request 为空
     */
    public DynamicTaskPlan parse(String content, List<String> allowedAgents) {

    }

    private String extractJson(String content) {
        int start = content.indexOf('{');
        int end = content.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("plan json not foud");
        }
        return content.substring(start, end + 1);
    }

}