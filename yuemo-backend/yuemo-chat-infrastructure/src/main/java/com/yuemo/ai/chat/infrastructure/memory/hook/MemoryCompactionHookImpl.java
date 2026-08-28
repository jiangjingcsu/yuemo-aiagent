package com.yuemo.ai.chat.infrastructure.memory.hook;

import java.util.List;

import org.springframework.stereotype.Component;

import com.yuemo.ai.chat.domain.constants.CompactionConstants;
import com.yuemo.ai.chat.domain.enums.MemoryScope;
import com.yuemo.ai.chat.domain.enums.MemoryType;
import com.yuemo.ai.chat.domain.model.session.identity.SessionId;
import com.yuemo.ai.chat.domain.port.gateway.BusinessConfigPort;
import com.yuemo.ai.chat.domain.port.memory.MemoryCompactionHook;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveRequest;
import com.yuemo.ai.chat.domain.port.memory.MemoryOperations.SaveResult;

import lombok.extern.slf4j.Slf4j;

/**
 * 记忆压缩钩子实现 —— 将压缩摘要保存为 SESSION_SUMMARY 类型记忆。
 * <p>
 * 由 CompactionEngine 在压缩完成后调用，确保对话摘要不会丢失，可通过 RecallMemory 工具语义检索。
 * </p>
 * <p>
 * <b>长度治理</b>：压缩摘要为结构化 Markdown（目标/约束/决策/关键上下文等），随 previous-summary 只增不减，可能相当长。 保存前按配置项
 * {@code memory.compaction-summary-max-chars} 截断（超限附截断标记），防止「摘要整段入库」撑爆记忆库；
 * 压缩摘要原文不受影响，仍完整保留在消息历史中。
 * </p>
 */
@Component
@Slf4j
public class MemoryCompactionHookImpl implements MemoryCompactionHook {

	/** 截断方法：超限截断并附共享截断标记（对齐 CompactionConstants.SUMMARY_TRUNCATE_SUFFIX） */
	private static final String TRUNCATE_SUFFIX = CompactionConstants.SUMMARY_TRUNCATE_SUFFIX;

	private final MemoryOperations memoryOps;

	private final BusinessConfigPort configPort;

	public MemoryCompactionHookImpl(MemoryOperations memoryOps, BusinessConfigPort configPort) {
		this.memoryOps = memoryOps;
		this.configPort = configPort;
	}

	@Override
	public void onCompacted(String sessionId, String summary, String compactionId, String turnId) {
		if (summary == null || summary.isBlank()) {
			return;
		}

		try {
			// 构造摘要记忆内容（带压缩 ID 指针，用于下次压缩判断）；先截断摘要正文再拼指针，指针不受截断影响
			StringBuilder content = new StringBuilder();
			content.append(CompactionConstants.COMPACTION_SUMMARY_PREFIX).append(truncateSummary(summary));
			if (compactionId != null) {
				content.append(CompactionConstants.COMPACTION_ID_POINTER_OPEN).append(compactionId).append("]");
			}

			// SESSION 作用域记忆以 sessionId 为作用域键，不绑定工作区（workspaceId 传 null）
			// 标签固定为 "compaction"（compactionId 已内联进 content，避免 List.of(null) NPE）
			SaveRequest request = new SaveRequest(content.toString(), MemoryType.SESSION_SUMMARY, MemoryScope.SESSION,
					null, SessionId.of(sessionId), List.of("compaction"), "COMPACTION_HOOK");

			SaveResult result = memoryOps.save(request);
			log.info("[MEMORY] 压缩摘要已入库: compactionId={}, action={}", compactionId, result.action());
		}
		catch (Exception e) {
			log.warn("[MEMORY] 压缩摘要入库失败: compactionId={}, error={}", compactionId, e.getMessage());
		}
	}

	/**
	 * 摘要正文截断：超过 {@code memory.compaction-summary-max-chars} 时保留前缀并附截断标记；
	 * 配置缺失或未超限时原样返回（不修改业务行为）。
	 */
	private String truncateSummary(String summary) {
		Integer maxChars = configPort.current().memory().compactionSummaryMaxChars();
		if (maxChars == null || maxChars <= 0 || summary.length() <= maxChars) {
			return summary;
		}
		return summary.substring(0, maxChars) + TRUNCATE_SUFFIX;
	}

}