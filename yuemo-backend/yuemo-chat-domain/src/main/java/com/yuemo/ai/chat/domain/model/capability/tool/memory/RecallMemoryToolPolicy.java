package com.yuemo.ai.chat.domain.model.capability.tool.memory;

import com.yuemo.ai.chat.domain.model.capability.tool.Decision;
import com.yuemo.ai.chat.domain.model.capability.tool.Reject;
import com.yuemo.ai.chat.domain.model.capability.tool.Tool;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolCallRequest;
import com.yuemo.ai.chat.domain.model.capability.tool.ToolPolicy;

/**
 * RecallMemory 工具决策策略 —— 主动查询记忆前的参数校验。
 * <p>
 * 校验规则：
 * </p>
 * <ul>
 * <li>query 不能为空</li>
 * <li>maxResults 默认 5，范围 1~20</li>
 * <li>scope 可选，仅接受 "memory"（语义记忆库，默认）或 "session"（当前会话历史）；其他值拒收</li>
 * </ul>
 */
public class RecallMemoryToolPolicy implements ToolPolicy<RecallMemoryInput, RecallMemoryDecision> {

	/** 默认最大返回条数 */
	private static final int DEFAULT_MAX_RESULTS = 5;

	/** 最大允许返回条数 */
	private static final int ABSOLUTE_MAX_RESULTS = 20;

	/** 语义记忆库检索（默认） */
	private static final String SCOPE_MEMORY = "memory";

	/** 当前会话历史原文检索 */
	private static final String SCOPE_SESSION = "session";

	@Override
	public Decision decide(Tool tool, ToolCallRequest<RecallMemoryInput> req) {
		RecallMemoryInput in = req.input();

		if (in.query() == null || in.query().isBlank()) {
			return new Reject("错误: 查询文本不能为空");
		}

		int maxResults = in.maxResults() != null ? in.maxResults() : DEFAULT_MAX_RESULTS;
		maxResults = Math.min(Math.max(1, maxResults), ABSOLUTE_MAX_RESULTS);

		String scope = in.scope() == null || in.scope().isBlank() ? SCOPE_MEMORY : in.scope();
		if (!scope.equals(SCOPE_MEMORY) && !scope.equals(SCOPE_SESSION)) {
			return new Reject("错误: scope 仅支持 " + SCOPE_MEMORY + " 或 " + SCOPE_SESSION);
		}

		return new RecallMemoryDecision(in.query(), maxResults, scope);
	}

	@Override
	public String extractPermissionInput(RecallMemoryInput input) {
		return input == null ? null : input.query();
	}

}
