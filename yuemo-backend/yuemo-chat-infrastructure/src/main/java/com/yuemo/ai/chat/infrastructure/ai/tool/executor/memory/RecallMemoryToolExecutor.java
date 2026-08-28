package com.yuemo.ai.chat.infrastructure.ai.tool.executor.memory;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.enums.ToolResultCode;
import com.yuemo.ai.chat.domain.enums.ToolType;
import com.yuemo.ai.chat.domain.model.capability.tool.memory.RecallMemoryDecision;
import com.yuemo.ai.chat.domain.model.memory.Memory;
import com.yuemo.ai.chat.domain.model.memory.MemoryRecallResult;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SessionHit;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionContext;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutionResult;
import com.yuemo.ai.chat.infrastructure.ai.tool.executor.ToolExecutor;

import lombok.extern.slf4j.Slf4j;

/**
 * RecallMemory 工具执行器 —— 主动查询记忆库。
 * <p>
 * 支持两种检索范围：
 * <ul>
 * <li>{@code scope=memory}（默认）：语义记忆库召回（含会话历史类记忆）</li>
 * <li>{@code scope=session}：从当前会话 jsonl 事件流重建对话原文并按关键词检索（L2 情景记忆）</li>
 * </ul>
 * </p>
 */
@Component
@Slf4j
public class RecallMemoryToolExecutor implements ToolExecutor<RecallMemoryDecision> {

	/** 语义记忆库检索 */
	private static final String SCOPE_MEMORY = "memory";

	/** 当前会话历史原文检索 */
	private static final String SCOPE_SESSION = "session";

	private final MemoryOperations memoryOps;

	public RecallMemoryToolExecutor(MemoryOperations memoryOps) {
		this.memoryOps = memoryOps;
	}

	@Override
	public ToolType supportType() {
		return ToolType.RECALL_MEMORY;
	}

	@Override
	public ToolExecutionResult execute(RecallMemoryDecision decision, ToolExecutionContext ctx) {
		try {
			if (SCOPE_SESSION.equals(decision.scope())) {
				return searchSessionHistory(decision, ctx);
			}
			return searchSemanticMemory(decision, ctx);
		}
		catch (Exception e) {
			log.warn("[MEMORY] RecallMemory 执行失败: {}", e.getMessage());
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "记忆召回失败: " + e.getMessage());
		}
	}

	/** 语义记忆库检索（默认路径，含对话历史类记忆）—— 召回范围限定为 GLOBAL + 当前工作区，防跨项目泄漏 */
	private ToolExecutionResult searchSemanticMemory(RecallMemoryDecision decision, ToolExecutionContext ctx) {
		var workspace = ctx.request().workspace();
		var workspaceId = workspace == null ? null : workspace.id();
		MemoryRecallResult result = memoryOps.recallForAgent(decision.query(), workspaceId, decision.maxResults());

		if (result.memories() == null || result.memories().isEmpty()) {
			return ToolExecutionResult.successText("未找到相关记忆");
		}

		StringBuilder sb = new StringBuilder();
		sb.append("找到 ").append(result.memories().size()).append(" 条相关记忆：\n\n");
		int i = 1;
		for (Memory memory : result.memories()) {
			// 携带 ID，供 delete_memory/后续操作直接引用，避免模型编造 ID
			sb.append(i++)
				.append(". [ID: ")
				.append(memory.id().value())
				.append("] [")
				.append(memory.type().name())
				.append("] ")
				.append(memory.content())
				.append("\n");
		}

		log.info("[MEMORY] RecallMemory 执行: query='{}', 找到 {} 条", decision.query(), result.memories().size());
		return ToolExecutionResult.successText(sb.toString());
	}

	/** 当前会话历史原文检索（L2 情景记忆 / scope=session） */
	private ToolExecutionResult searchSessionHistory(RecallMemoryDecision decision, ToolExecutionContext ctx) {
		SessionId current = ctx.callbacks().currentSessionId();
		if (current == null) {
			return ToolExecutionResult.failure(ToolResultCode.EXECUTION_FAILED, "无法获取当前会话，无法检索会话历史");
		}

		var hits = memoryOps.searchSessionHistory(decision.query(), current, decision.maxResults());
		if (hits.isEmpty()) {
			return ToolExecutionResult.successText("未在当前会话历史中找到相关内容");
		}

		StringBuilder sb = new StringBuilder();
		sb.append("在当前会话历史中找到 ").append(hits.size()).append(" 条相关内容（已按相关度排序）：\n\n");
		int i = 1;
		for (SessionHit hit : hits) {
			sb.append(i++).append(". [").append(hit.role()).append("] ").append(hit.content()).append("\n");
		}
		sb.append("\n以上为会话历史原文片段，引用前请结合上下文核实其是否仍然有效。");

		log.info("[MEMORY] RecallMemory(scope=session) 执行: query='{}', 找到 {} 条", decision.query(), hits.size());
		return ToolExecutionResult.successText(sb.toString());
	}

}
