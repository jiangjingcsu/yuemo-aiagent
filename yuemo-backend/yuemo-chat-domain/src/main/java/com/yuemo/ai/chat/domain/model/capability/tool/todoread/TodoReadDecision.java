package com.yuemo.ai.chat.domain.model.capability.tool.todoread;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;

/**
 * TodoRead 工具决策（sealed interface，携带执行器所需的结构化参数）。
 *
 * <p>
 * 由 {@link TodoReadToolPolicy#decide} 在领域校验通过后返回， {@code TodoReadToolExecutor} 通过
 * {@code switch} 穷尽匹配 {@link ReadTodos} 子类型， 调用 {@code TodoRepository.load} 执行实际查询。
 * </p>
 *
 * <p>
 * <b>无字段 Decision</b>：TodoRead 无参数，执行所需状态（workspace + sessionId）从
 * {@link com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest} 取用， Decision
 * 仅作「允许执行」信号。
 * </p>
 */
public sealed interface TodoReadDecision extends Decision permits TodoReadDecision.ReadTodos {

	/**
	 * 读取任务清单决策（无字段，仅作执行信号）。
	 */
	record ReadTodos() implements TodoReadDecision {

	}

}
